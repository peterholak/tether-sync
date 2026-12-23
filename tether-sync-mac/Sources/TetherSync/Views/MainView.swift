import SwiftUI
import TetherSyncCore

struct MainView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        @Bindable var model = model
        ScrollView {
            VStack(spacing: 12) {
                if model.isPhoneConnected {
                    HStack(spacing: 12) {
                        SignalCard(signal: model.signal)
                        BatteryCard(battery: model.battery)
                    }
                    .fixedSize(horizontal: false, vertical: true)
                    LocationCard(location: model.location)
                } else {
                    SetupCard(problem: model.setupProblem)
                }
                RecordingCard()
            }
            .padding(20)
        }
        .frame(minWidth: 480, minHeight: 400)
        .toolbar {
            ToolbarItem {
                Label(model.isPhoneConnected ? "Phone connected" : "Waiting for phone", systemImage: "circle.fill")
                    .labelStyle(.titleAndIcon)
                    .imageScale(.small)
                    .foregroundStyle(model.isPhoneConnected ? .green : .secondary)
                    .padding(.horizontal, 8)
            }
            ToolbarItem {
                Button("Export Raw Data", systemImage: "square.and.arrow.up", action: model.exportMessages)
                    .help("Save all messages exchanged with the phone since the app was opened")
            }
        }
        .alert(
            "Something went wrong",
            isPresented: Binding { model.errorMessage != nil } set: { if !$0 { model.errorMessage = nil } }
        ) {
        } message: {
            Text(model.errorMessage ?? "")
        }
    }
}

/// A titled box that fills the available width.
private struct Card<Accessory: View, Content: View>: View {
    let title: String
    @ViewBuilder var accessory: Accessory
    @ViewBuilder let content: Content

    var body: some View {
        GroupBox {
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text(title).font(.headline)
                    Spacer()
                    accessory
                }
                content
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .padding(8)
        }
    }
}

extension Card where Accessory == EmptyView {
    init(title: String, @ViewBuilder content: () -> Content) {
        self.init(title: title, accessory: { EmptyView() }, content: content)
    }
}

private struct SetupCard: View {
    let problem: AppModel.SetupProblem?

    var body: some View {
        Card(title: "Connect your phone") {
            Text("""
            1. Turn on the hotspot on your phone.
            2. Connect this Mac to the hotspot's Wi-Fi.
            3. Open Tether Sync on the phone and tap Start.
            """)
            .lineSpacing(3)

            switch problem {
            case .portUnavailable:
                Label(
                    "Another app is using the port that phones announce themselves on. Quit any other copy of Tether Sync, then open this one again.",
                    systemImage: "exclamationmark.triangle"
                )
                .foregroundStyle(.red)
            case .localNetworkDenied:
                Label("macOS doesn't let Tether Sync use the local network.", systemImage: "exclamationmark.triangle")
                    .foregroundStyle(.red)
                localNetworkSettingsLink
            case nil:
                Text("The phone usually shows up here within 10 seconds. If it doesn't, check that Tether Sync is allowed to use the local network.")
                    .foregroundStyle(.secondary)
                localNetworkSettingsLink
            }
        }
    }

    private var localNetworkSettingsLink: some View {
        Link(
            "Open Local Network Settings",
            destination: URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_LocalNetwork")!
        )
    }
}

private struct SignalCard: View {
    let signal: Signal?

    var body: some View {
        Card(title: "Signal") {
            Text(signal?.label ?? "–")
                .font(.title2.bold())
                .foregroundStyle(signal?.quality.color ?? .secondary)
            Text(details).foregroundStyle(.secondary)
        }
    }

    private var details: String {
        guard let signal else { return "Waiting for data" }
        guard signal.inService else { return "" }
        return [signal.networkLabel ?? "Unknown network type", signal.strength.map { "\($0) dBm" }]
            .compactMap { $0 }
            .joined(separator: ", ")
    }
}

private struct BatteryCard: View {
    let battery: Battery?

    var body: some View {
        Card(title: "Phone battery") {
            Text(battery.map { "\($0.level)%" } ?? "–")
                .font(.title2.bold())
                .foregroundStyle(isLow ? .red : .primary)
            Text(battery.map { $0.charging ? "Charging" : "Not charging" } ?? "Waiting for data")
                .foregroundStyle(.secondary)
        }
    }

    private var isLow: Bool {
        battery.map { $0.level <= 20 && !$0.charging } ?? false
    }
}

private struct LocationCard: View {
    let location: PhoneLocation?
    @Environment(AppModel.self) private var model
    @Environment(\.openURL) private var openURL

    var body: some View {
        Card(title: "Location") {
            if let location {
                TimelineView(.everyMinute) { _ in
                    Text(age(of: location))
                        .foregroundStyle(.secondary)
                        .help(location.time.formatted())
                }
            }
        } content: {
            Text(location.map(describe) ?? "Not known yet")
                .textSelection(.enabled)
            HStack {
                Button("Update Location", action: model.updateLocation)
                if let location {
                    let coordinates = "\(location.lat),\(location.lon)"
                    Button("Open in Apple Maps") {
                        openURL(URL(string: "maps://?ll=\(coordinates)&q=\(coordinates)")!)
                    }
                    Button("Open in Google Maps") {
                        openURL(URL(string: "https://www.google.com/maps?q=\(coordinates)")!)
                    }
                }
            }
        }
    }

    private func describe(_ location: PhoneLocation) -> String {
        let coordinates = String(format: "%.4f, %.4f", location.lat, location.lon)
        return location.acc.map { "\(coordinates) (within \(Int($0.rounded())) m)" } ?? coordinates
    }

    private func age(of location: PhoneLocation) -> String {
        Date.now.timeIntervalSince(location.time) < 60 ? "Just now" : location.time.formatted(.relative(presentation: .numeric))
    }
}

private struct RecordingCard: View {
    @Environment(AppModel.self) private var model
    @Environment(\.openWindow) private var openWindow
    @State private var name = ""

    private var recorder: Recorder { model.recorder }

    var body: some View {
        Card(title: "Connection recording") {
            if recorder.isRecording {
                Text(recorder.quality?.label ?? "Checking…")
                    .foregroundStyle(recorder.quality?.color ?? .secondary)
            }
        } content: {
            HStack {
                TextField("Name (optional), e.g. the route", text: $name)
                    .textFieldStyle(.roundedBorder)
                    .disabled(recorder.isRecording)
                    .onSubmit(toggle)
                if recorder.isRecording {
                    Button("Stop Recording", action: toggle)
                } else {
                    Button("Start Recording", action: toggle)
                        .buttonStyle(.borderedProminent)
                }
            }

            if let startedAt = recorder.startedAt {
                TimelineView(.periodic(from: startedAt, by: 1)) { _ in
                    Text(status(startedAt: startedAt))
                        .monospacedDigit()
                        .foregroundStyle(.secondary)
                }
            } else {
                Text("Logs where the internet drops out or slows down. Uses about 15 MB of mobile data per hour.")
                    .foregroundStyle(.secondary)
            }

            if !model.finishedRecordings.isEmpty {
                RecordingsGrid(recordings: model.finishedRecordings)
            }

            HStack {
                Button("Show on Map") { openWindow(id: TetherSyncApp.mapWindowID) }
                Button("Show Files", action: model.showRecordingFiles)
            }
        }
        .onChange(of: recorder.isRecording) { _, isRecording in
            if !isRecording { name = "" }
        }
    }

    private func toggle() {
        if recorder.isRecording {
            model.stopRecording()
        } else {
            model.startRecording(name: name)
        }
    }

    private func status(startedAt: Date) -> String {
        [
            "Recording for \(formatDuration(Date.now.milliseconds - startedAt.milliseconds))",
            recorder.pingMs.map { "response \($0) ms" },
            recorder.recentKbps.map { String(format: "speed %.1f Mbit/s", Double($0) / 1000) },
        ]
        .compactMap { $0 }
        .joined(separator: ", ")
    }
}

private struct RecordingsGrid: View {
    let recordings: [SavedRecording]

    var body: some View {
        Grid(alignment: .topLeading, horizontalSpacing: 16, verticalSpacing: 8) {
            Divider()
            GridRow {
                Text("Recording").frame(maxWidth: .infinity, alignment: .leading)
                Text("Length")
                Text("Dropouts")
                Text("Offline")
                Text("Slow")
            }
            .foregroundStyle(.secondary)
            ForEach(recordings) { recording in
                let summary = recording.summary
                Divider()
                GridRow {
                    VStack(alignment: .leading) {
                        Text(recording.title)
                        if !summary.name.isEmpty {
                            Text(recording.formattedDate)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }
                    Text(formatDuration(summary.duration))
                    Text("\(summary.dropouts.count)")
                    Text(formatDuration(summary.totals[.down] ?? 0))
                    Text(formatDuration(summary.totals[.slow] ?? 0))
                }
            }
        }
    }
}
