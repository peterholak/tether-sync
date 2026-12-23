import Foundation
import Testing
@testable import TetherSyncCore

private let base: Milliseconds = 1_700_000_000_000

private func sample(_ seconds: Int64, _ quality: Quality) -> RecordingEvent {
    .sample(t: base + seconds * 1000, quality: quality, pingMs: quality == .down ? nil : 50)
}

private func fix(_ seconds: Int64, _ lat: Double, _ lon: Double, acc: Double = 10) -> Fix {
    Fix(t: base + seconds * 1000, lat: lat, lon: lon, acc: acc)
}

@Suite struct RecordingTests {
    @Test func classifiesByResponseTimeAndRecentSpeed() {
        #expect(classify(pingMs: 50, recentKbps: nil) == .good)
        #expect(classify(pingMs: 50, recentKbps: 5000) == .good)
        #expect(classify(pingMs: 900, recentKbps: nil) == .slow)
        #expect(classify(pingMs: 50, recentKbps: 200) == .slow)
        #expect(classify(pingMs: nil, recentKbps: 5000) == .down)
    }

    @Test func summarizesDropoutWithDurationAndPositions() throws {
        let summary = try #require(summarize([
            .start(t: base, name: "Trip"),
            .fix(fix(0, 50, 14)),
            sample(0, .good), sample(3, .good), sample(6, .down), sample(9, .down), sample(12, .good),
            .fix(fix(20, 52, 14)),
            .end(t: base + 15_000),
        ]))

        #expect(summary.totals == [.down: 6000, .good: 9000])
        let dropout = try #require(summary.dropouts.first)
        #expect(summary.dropouts.count == 1)
        #expect(abs(try #require(dropout.from).lat - 50.6) < 1e-9)
        #expect(abs(try #require(dropout.to).lat - 51.2) < 1e-9)
    }

    @Test func listsNetworksDuringDropout() {
        func signal(_ seconds: Int64, _ type: String, status: String = "IN_SERVICE") -> RecordingEvent {
            .signal(t: base + seconds * 1000, dbm: -100, status: status, network: type)
        }
        let result = segments(of: [
            signal(0, "3G"), signal(1, "5G_NR"), sample(0, .good), sample(3, .down), signal(4, "LTE"),
            signal(5, "LTE", status: "OUT_OF_SERVICE"), signal(6, "LTE"), sample(9, .good), signal(10, "3G"),
            sample(12, .good),
        ])
        #expect(result.map(\.networks) == [["3G", "5G"], ["5G", "LTE", "No signal"], ["LTE", "3G"]])
    }

    @Test func doesNotCountTimeAsleepAsDropout() {
        let result = segments(of: [sample(0, .down), sample(3, .down), sample(3600, .good), sample(3603, .good)])
        #expect(result.map(\.quality) == [.down, .unknown, .good])
        #expect(result.map(\.duration) == [3000, 3_597_000, 3000])
    }

    @Test func hasNoPositionWhenNoFixIsNear() {
        #expect(position(at: base, in: []) == nil)
        #expect(position(at: base + 3_600_000, in: [fix(0, 50, 14)]) == nil)
        #expect(position(at: base + 30_000, in: [fix(0, 50, 14)]) == Position(lat: 50, lon: 14))
    }

    @Test func buildsRouteThatJoinsUpBetweenStretches() {
        let result = route(of: [
            .fix(fix(0, 50, 14)), sample(0, .good), .fix(fix(2, 50.2, 14)), sample(4, .down), sample(7, .good),
            .fix(fix(5, 10, 10, acc: 2000)), .fix(fix(8, 50.8, 14)), sample(10, .good),
        ])
        #expect(result.map(\.quality) == [.good, .down, .good])
        #expect(result.map { $0.points.map { ($0.lat * 1000).rounded() / 1000 } } == [
            [50, 50.2, 50.4], [50.4, 50.7], [50.7, 50.8, 50.8],
        ])
    }

    @Test func leavesGapInRouteWhenPositionWasUnknownForLong() {
        let samples = (0..<400).map { sample($0 * 3, .good) }
        let fixes = [fix(0, 50, 14), fix(3, 50.1, 14), fix(1100, 51, 14), fix(1103, 51.1, 14)]
        let result = route(of: samples + fixes.map(RecordingEvent.fix))
        #expect(result.map { $0.points[0].lat } == [50, 51])
    }

    @Test func readsRecordingFromElectronAppThatWasCutShort() {
        let contents = """
        {"type":"start","version":1,"t":1700000000000,"name":"Trip"}
        {"type":"signal","t":1700000000001,"dbm":-98,"status":"IN_SERVICE","network":"5G_NR"}
        {"type":"fix","t":1700000000002,"lat":50,"lon":14.5,"acc":null}
        {"type":"sample","t":1700000000003,"quality":"down","pingMs":null}
        {"type":"speed","t":1700000000004,"kbps":5000}
        {"type":"end","t":1700000000005}
        {"type":"sam
        """
        #expect(parseRecording(Data(contents.utf8)) == [
            .start(t: base, name: "Trip"),
            .signal(t: base + 1, dbm: -98, status: "IN_SERVICE", network: "5G_NR"),
            .fix(Fix(t: base + 2, lat: 50, lon: 14.5, acc: nil)),
            .sample(t: base + 3, quality: .down, pingMs: nil),
            .speed(t: base + 4, kbps: 5000),
            .end(t: base + 5),
        ])
    }

    @Test func formatsDurations() {
        #expect(formatDuration(3_400) == "3 s")
        #expect(formatDuration(59_600) == "1 min 0 s")
        #expect(formatDuration(9_000_000) == "2 h 30 min")
    }
}
