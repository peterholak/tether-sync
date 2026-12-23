import SwiftUI
import TetherSyncCore

struct MenuBarLabel: View {
    let model: AppModel

    var body: some View {
        if !model.isPhoneConnected {
            Image(systemName: "iphone.slash")
                .accessibilityLabel("Tether Sync, phone not connected")
        } else if model.recorder.quality == .down {
            Image(systemName: "wifi.exclamationmark")
                .accessibilityLabel("Tether Sync, no internet")
        } else if let signal = model.signal, !signal.inService {
            Image(systemName: "antenna.radiowaves.left.and.right.slash")
                .accessibilityLabel("Tether Sync, \(signal.label)")
        } else {
            Image(systemName: "cellularbars", variableValue: barLevel)
                .accessibilityLabel("Tether Sync, \(model.signal?.label ?? "phone connected")")
            if let network = model.signal?.networkLabel {
                Text(network)
            }
        }
    }

    private var barLevel: Double {
        guard let strength = model.signal?.strength else { return 1 }
        // From one bar at -115 dBm to four at -85 dBm
        return min(max(Double(strength + 125) / 40, 0.25), 1)
    }
}

struct MenuBarContent: View {
    @Environment(AppModel.self) private var model
    @Environment(\.openWindow) private var openWindow

    var body: some View {
        if model.isPhoneConnected {
            if let signal = model.signal {
                Text("Signal: \([signal.label, signal.networkLabel].compactMap { $0 }.joined(separator: ", "))")
            }
            if let battery = model.battery {
                Text("Phone battery: \(battery.level)%\(battery.charging ? ", charging" : "")")
            }
        } else {
            Text("Waiting for phone")
        }

        Divider()
        if model.recorder.isRecording {
            Text("Recording: \(model.recorder.quality?.label ?? "Checking…")")
            Button("Stop Recording", action: model.stopRecording)
        } else {
            Button("Start Recording") { model.startRecording() }
        }

        Divider()
        Button("Open Tether Sync") { open(TetherSyncApp.mainWindowID) }
        Button("Show Map") { open(TetherSyncApp.mapWindowID) }
        Button("Quit Tether Sync") { NSApp.terminate(nil) }
    }

    private func open(_ windowID: String) {
        openWindow(id: windowID)
        NSApp.activate()
    }
}
