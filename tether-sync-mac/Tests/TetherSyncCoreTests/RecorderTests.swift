import Foundation
import Testing
@testable import TetherSyncCore

@MainActor
@Suite struct RecorderTests {
    @Test(.timeLimit(.minutes(1)))
    func keepsRecordingsSeparateAndLeavesOutTimeWithoutPhone() async throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: "recorder-\(UUID())")
        defer { try? FileManager.default.removeItem(at: directory) }

        let connection = SimulatedConnection()
        let recorder = Recorder(
            store: RecordingStore(directory: directory),
            probes: .init(
                pingPhone: { connection.phoneResponds },
                pingInternet: { connection.pingMs },
                measureSpeed: { 5000 }
            ),
            sampleInterval: 0.01
        )
        func waitFor(_ quality: Quality) async throws {
            while recorder.quality != quality { try await Task.sleep(for: .milliseconds(5)) }
        }

        try recorder.start(name: " First ")
        let location = PhoneLocation(lat: 50, lon: 14, acc: 5, time: .now)
        recorder.handle(.location(nil))
        recorder.handle(.location(location))
        recorder.handle(.location(location))
        try await waitFor(.good)
        connection.pingMs = nil
        try await waitFor(.down)
        connection.phoneResponds = false
        try await waitFor(.unknown)
        recorder.stop()
        #expect(!recorder.isRecording)

        try recorder.start(name: "Second")
        recorder.stop()

        let recordings = recorder.store.list()
        #expect(recordings.map(\.summary.name) == ["Second", "First"])
        #expect(recordings.last?.summary.dropouts.count == 1)
        #expect(recordings.last?.summary.fixCount == 1)
    }
}

@MainActor
private final class SimulatedConnection {
    var phoneResponds = true
    var pingMs: Int? = 40
}
