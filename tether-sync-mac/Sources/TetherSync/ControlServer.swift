#if DEBUG
import AppKit
import Network

/// Lets scripts control the app over a Unix socket, for testing. Only exists in debug builds.
///
/// Each connection sends one line with a command, and gets the state of the app or an error as JSON.
/// See `control.sh`.
@MainActor
final class ControlServer {
    static let socketURL = URL.applicationSupportDirectory.appending(path: "tether-sync-desktop/control.sock")

    private let model: AppModel
    private var listener: NWListener?

    init(model: AppModel) {
        self.model = model
    }

    func start() throws {
        let url = Self.socketURL
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        // Left over from the previous run
        try? FileManager.default.removeItem(at: url)

        let parameters = NWParameters.tcp
        parameters.requiredLocalEndpoint = .unix(path: url.path(percentEncoded: false))
        let listener = try NWListener(using: parameters)
        listener.newConnectionHandler = { [weak self] connection in
            MainActor.assumeIsolated { self?.handle(connection) }
        }
        listener.start(queue: .main)
        self.listener = listener
    }

    private func handle(_ connection: NWConnection) {
        connection.start(queue: .main)
        connection.receive(minimumIncompleteLength: 1, maximumLength: 1024) { [weak self] data, _, _, _ in
            MainActor.assumeIsolated {
                guard let self, let data else { return connection.cancel() }
                let command = String(decoding: data, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines)
                connection.send(
                    content: self.reply(to: command), contentContext: .finalMessage,
                    completion: .contentProcessed { _ in connection.cancel() }
                )
            }
        }
    }

    private func reply(to command: String) -> Data {
        let parts = command.split(separator: " ", maxSplits: 1).map(String.init)
        var error: String?
        switch parts.first {
        case "status":
            break
        case "start-recording":
            model.startRecording(name: parts.count > 1 ? parts[1] : "")
        case "stop-recording":
            model.stopRecording()
        case "update-location":
            model.updateLocation()
        case "show-window":
            showWindow(titled: "Tether Sync")
        case "show-map":
            showWindow(titled: "Tether Sync Map")
        default:
            error = "Unknown command"
        }

        let contents = error.map { ["error": $0] } ?? status
        let reply = try? JSONSerialization.data(withJSONObject: contents, options: [.prettyPrinted, .sortedKeys])
        return (reply ?? Data()) + Data("\n".utf8)
    }

    private var status: [String: Any] {
        let recorder = model.recorder
        var status: [String: Any] = [
            "phoneConnected": model.isPhoneConnected,
            "recording": recorder.isRecording,
        ]
        status["signal"] = model.signal.map { ["dbm": $0.dbm, "status": $0.status, "type": $0.type] as [String: Any] }
        status["battery"] = model.battery.map { ["level": $0.level, "charging": $0.charging] as [String: Any] }
        status["locationTime"] = model.location?.time.formatted(.iso8601)
        status["setupProblem"] = model.setupProblem.map { "\($0)" }
        status["error"] = model.errorMessage
        status["quality"] = recorder.quality?.rawValue
        status["pingMs"] = recorder.pingMs
        status["kbps"] = recorder.recentKbps
        status["file"] = recorder.currentFile?.path(percentEncoded: false)
        return status
    }

    // Only views can open SwiftUI windows, so use the menu
    private func showWindow(titled title: String) {
        guard let menu = NSApp.windowsMenu, let index = menu.items.firstIndex(where: { $0.title == title }) else { return }
        menu.performActionForItem(at: index)
        NSApp.activate()
    }
}
#endif
