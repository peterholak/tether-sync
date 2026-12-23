import AppKit
import Observation
import os
import TetherSyncCore

let log = Logger(subsystem: "com.minislop.tethersync.mac", category: "app")

/// The state shown in the windows and the menu bar, and the actions available in them.
@MainActor
@Observable
final class AppModel {
    private static let discoveryPort: UInt16 = 5958
    /// Has to match the secret in the phone app.
    private static let secret = "your-secret-here"

    private(set) var isPhoneConnected = false
    private(set) var signal: Signal?
    private(set) var battery: Battery?
    private(set) var location: PhoneLocation?
    /// Why the phone can't be found, if there's a problem on this Mac.
    private(set) var setupProblem: SetupProblem?
    private(set) var recordings: [SavedRecording] = []
    /// A message to show in an alert.
    var errorMessage: String?

    let recorder: Recorder
    @ObservationIgnored private let phone: PhoneConnection
    @ObservationIgnored private let messageLog = MessageLog()
    @ObservationIgnored private var discovery: DiscoveryListener?
    @ObservationIgnored private var recordingActivity: (any NSObjectProtocol)?

    enum SetupProblem {
        case portUnavailable
        case localNetworkDenied
    }

    init() {
        let phone = PhoneConnection()
        self.phone = phone
        // The folder of the earlier Electron app, so that its recordings show up here too
        let directory = URL.applicationSupportDirectory.appending(path: "tether-sync-desktop/recordings")
        recorder = Recorder(
            store: RecordingStore(directory: directory),
            probes: .init(
                pingPhone: { await phone.ping() },
                pingInternet: { await InternetPing.run() },
                measureSpeed: { await SpeedTest.run() }
            )
        )
        phone.onEvent = { [weak self] in self?.handle($0) }
        recorder.onStop = { [weak self] in self?.recordingStopped(error: $0) }
    }

    func start() {
        let discovery = DiscoveryListener(port: Self.discoveryPort, secret: Self.secret) { [phone] host, port in
            phone.connect(host: host, port: port)
        }
        do {
            try discovery.start()
            self.discovery = discovery
        } catch {
            log.error("Can't wait for phones: \(error)")
            setupProblem = .portUnavailable
        }
        Task { await refreshRecordings() }
    }

    func stop() {
        recorder.stop()
        discovery?.stop()
        phone.close()
    }

    // MARK: Phone

    func updateLocation() {
        send(.locate)
    }

    private func send(_ command: PhoneCommand) {
        if phone.send(command.json) {
            messageLog.add(.sent, json: Data(command.json.utf8))
        }
    }

    private func handle(_ event: PhoneConnection.Event) {
        switch event {
        case .connected:
            messageLog.addEvent("CONNECTION_ESTABLISHED")
            isPhoneConnected = true
            setupProblem = nil
            // The phone stops tracking when the connection closes, so ask again after a reconnect
            if recorder.isRecording { send(.trackStart) }

        case let .message(data):
            messageLog.add(.received, json: data)
            do {
                handle(try JSONDecoder().decode(StatusUpdate.self, from: data))
            } catch {
                log.warning("Ignored a message from the phone: \(error)")
            }

        case let .disconnected(reason, isLocalNetworkDenied):
            log.info("Disconnected: \(reason)")
            messageLog.addEvent("CONNECTION_CLOSED", reason: reason)
            isPhoneConnected = false
            signal = nil
            battery = nil
            location = nil
            if isLocalNetworkDenied { setupProblem = .localNetworkDenied }
        }
    }

    private func handle(_ update: StatusUpdate) {
        switch update {
        case let .battery(battery): self.battery = battery
        case let .signal(signal): self.signal = signal
        case let .location(location?): self.location = location
        case .location(nil): break
        }
        recorder.handle(update)
    }

    // MARK: Recording

    /// All recordings except the one in progress.
    var finishedRecordings: [SavedRecording] {
        recordings.filter { $0.id != recorder.currentFile?.lastPathComponent }
    }

    func startRecording(name: String = "") {
        do {
            try recorder.start(name: name)
        } catch {
            errorMessage = "The recording could not be started. \(error.localizedDescription)"
            return
        }
        // Without this, macOS slows down the checks while the app is in the background
        recordingActivity = ProcessInfo.processInfo.beginActivity(
            options: .userInitiated, reason: "Recording connection quality"
        )
        send(.trackStart)
        if let signal { recorder.handle(.signal(signal)) }
        if let location { recorder.handle(.location(location)) }
    }

    func stopRecording() {
        recorder.stop()
    }

    private func recordingStopped(error: (any Error)?) {
        if let recordingActivity { ProcessInfo.processInfo.endActivity(recordingActivity) }
        recordingActivity = nil
        send(.trackStop)
        if let error {
            errorMessage = "The recording was stopped, because it could not be saved. \(error.localizedDescription)"
        }
        Task { await refreshRecordings() }
    }

    func refreshRecordings() async {
        let store = recorder.store
        recordings = await Task.detached { store.list() }.value
    }

    func showRecordingFiles() {
        let directory = recorder.store.directory
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        NSWorkspace.shared.open(directory)
    }

    // MARK: Export

    func exportMessages() {
        let panel = NSSavePanel()
        panel.nameFieldStringValue = messageLog.suggestedFileName
        panel.allowedContentTypes = [.json]
        guard panel.runModal() == .OK, let url = panel.url else { return }
        do {
            try messageLog.export().write(to: url)
        } catch {
            errorMessage = "The data could not be exported. \(error.localizedDescription)"
        }
    }
}
