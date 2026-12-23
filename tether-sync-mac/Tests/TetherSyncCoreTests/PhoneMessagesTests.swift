import Foundation
import Testing
@testable import TetherSyncCore

@Suite struct PhoneMessagesTests {
    private func decode(_ json: String) throws -> StatusUpdate {
        try JSONDecoder().decode(StatusUpdate.self, from: Data(json.utf8))
    }

    @Test func readsHello() throws {
        let hello = try #require(Hello("HELLO port=5959 secret=a=b\n"))
        #expect(hello.port == 5959)
        #expect(hello.secret == "a=b")
        #expect(Hello("HELLO port=99999 secret=x") == nil)
        #expect(Hello("HELLO secret=x") == nil)
        #expect(Hello("GOODBYE port=5959 secret=x") == nil)
    }

    @Test func readsStatusUpdates() throws {
        #expect(try decode(#"{"evt":"BATTERY","t":1,"battery":{"level":73,"charging":false}}"#)
            == .battery(Battery(level: 73, charging: false)))
        #expect(try decode(#"{"evt":"SIGNAL","t":1,"signal":{"dbm":-98,"status":"IN_SERVICE","type":"LTE"}}"#)
            == .signal(Signal(dbm: -98, status: "IN_SERVICE", type: "LTE")))
        #expect(throws: DecodingError.self) { try decode(#"{"evt":"OTHER","t":1}"#) }
    }

    @Test func readsLocations() throws {
        for (timestamp, milliseconds) in [
            ("2023-11-14T22:13:20Z", 0), ("2023-11-14T22:13:20.123Z", 123),
        ] as [(String, Int64)] {
            let json = #"{"evt":"LOC","t":1,"location":{"lat":50,"lon":14.4,"acc":8,"timestamp":"\#(timestamp)"}}"#
            guard case let .location(location?) = try decode(json) else {
                Issue.record("No location for \(timestamp)")
                continue
            }
            #expect(location.time.milliseconds == 1_700_000_000_000 + milliseconds)
        }
        #expect(try decode(#"{"evt":"LOC","t":1,"location":{"lat":0,"lon":0}}"#) == .location(nil))
    }

    @Test func describesSignal() {
        let fair = Signal(dbm: -98, status: "IN_SERVICE", type: "5G_NR")
        #expect(fair.label == "Fair")
        #expect(fair.networkLabel == "5G")
        #expect(Signal(dbm: 0, status: "ROAMING", type: "LTE").label == "Connected")
        let none = Signal(dbm: -80, status: "OUT_OF_SERVICE", type: "LTE")
        #expect(none.label == "No signal")
        #expect(none.quality == .down)
        #expect(none.strength == nil)
    }

    @Test func recognizesDNSAnswer() {
        let query = DNSQuery(id: 0x1234)
        #expect(query.packet.count == 29)
        #expect(query.isAnswered(by: Data([0x12, 0x34, 0x81, 0x80, 0, 1, 0, 1, 0, 0, 0, 0])))
        #expect(!query.isAnswered(by: Data([0x12, 0x35, 0x81, 0x80, 0, 1, 0, 1, 0, 0, 0, 0])))
        #expect(!query.isAnswered(by: Data([0x12, 0x34, 0x81, 0x82, 0, 1, 0, 0, 0, 0, 0, 0])))
        #expect(!query.isAnswered(by: query.packet))
        #expect(!query.isAnswered(by: Data()))
    }
}
