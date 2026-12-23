import SwiftUI

@main
struct TetherSyncApp: App {
    static let mainWindowID = "main"
    static let mapWindowID = "map"

    @NSApplicationDelegateAdaptor private var delegate: AppDelegate

    var body: some Scene {
        Window("Tether Sync", id: Self.mainWindowID) {
            MainView()
                .environment(delegate.model)
        }
        .defaultSize(width: 620, height: 680)

        Window("Tether Sync Map", id: Self.mapWindowID) {
            MapView()
                .environment(delegate.model)
        }
        .defaultSize(width: 1100, height: 750)

        MenuBarExtra {
            MenuBarContent()
                .environment(delegate.model)
        } label: {
            MenuBarLabel(model: delegate.model)
        }
    }
}

@MainActor
final class AppDelegate: NSObject, NSApplicationDelegate {
    let model = AppModel()
    #if DEBUG
    private lazy var controlServer = ControlServer(model: model)
    #endif

    func applicationDidFinishLaunching(_ notification: Notification) {
        model.start()
        #if DEBUG
        do {
            try controlServer.start()
        } catch {
            log.error("Can't start the control server: \(error)")
        }
        #endif
    }

    // The app stays in the menu bar
    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        false
    }

    func applicationWillTerminate(_ notification: Notification) {
        model.stop()
    }
}
