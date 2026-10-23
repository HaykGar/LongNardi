import XCTest

/// Reads the shared golden fixtures (shared/fixtures/golden at the repo root) through the
/// uploader's own types: every fixture's canonical ADR-0002 string decodes into
/// `RecordedTurn`s that re-encode (sorted keys) to the very same bytes, carry the
/// fixture's per-turn dice and moves, and are what an uploaded row's `turns` holds.
final class GoldenFixtureTests: XCTestCase {
    private struct Fixture: Decodable {
        struct Turn: Decodable { let d: [Int]; let m: [[Int]] }
        let name: String
        let adr0002: String
        let turns: [Turn]
    }

    private func fixtures() throws -> [Fixture] {
        let dir = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("shared/fixtures/golden")
        let files = try FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil)
            .filter { $0.pathExtension == "json" }
        return try files.map { try JSONDecoder().decode(Fixture.self, from: Data(contentsOf: $0)) }
    }

    func testFixturesExist() throws {
        XCTAssertGreaterThanOrEqual(try fixtures().count, 3)
    }

    func testADR0002TurnsRoundTripThroughRecordedTurn() throws {
        let enc = JSONEncoder()
        enc.outputFormatting = .sortedKeys
        for f in try fixtures() {
            XCTAssertTrue(f.adr0002.hasPrefix("[{\"d\":"), f.name)
            let turns = try JSONDecoder().decode([RecordedTurn].self, from: Data(f.adr0002.utf8))
            XCTAssertEqual(String(decoding: try enc.encode(turns), as: UTF8.self), f.adr0002, f.name)
            XCTAssertEqual(turns.map(\.dice), f.turns.map(\.d), f.name)
            XCTAssertEqual(turns.map { $0.moves.map { [$0.start, $0.dieIdx] } }, f.turns.map(\.m), f.name)
        }
    }

    func testUploadedRowCarriesTheFixtureTurns() throws {
        for f in try fixtures() {
            let turns = try JSONDecoder().decode([RecordedTurn].self, from: Data(f.adr0002.utf8))
            let game = FinishedGame(id: UUID(), opponent: .bot(.hard), userFirst: true, seat1Won: true,
                                    mars: false, resigned: false, finishedAt: Date(), turns: turns)
            let payload = try GameRow(game, appVersion: "1", build: "1").payload(seat1User: "u")
            let row = try XCTUnwrap(JSONSerialization.jsonObject(with: payload) as? [String: Any])
            let sent = try JSONSerialization.data(withJSONObject: XCTUnwrap(row["turns"]))
            XCTAssertEqual(try JSONDecoder().decode([RecordedTurn].self, from: sent), turns, f.name)
        }
    }

    /// The app hands the uploader the engine's ADR-0002 string (which the native
    /// golden test proves equals `adr0002`); the row carries those exact bytes, and
    /// the same bytes as a row built from the decoded turns (an old queued game).
    func testUploadedRowCarriesTheFixtureADR0002Bytes() throws {
        for f in try fixtures() {
            var game = FinishedGame(id: UUID(), opponent: .bot(.hard), userFirst: true, seat1Won: true,
                                    mars: false, resigned: false, finishedAt: Date(), turns: [])
            game.turnsJSON = f.adr0002
            let payload = try GameRow(game, appVersion: "1", build: "1").payload(seat1User: "u")
            XCTAssertTrue(String(decoding: payload, as: UTF8.self).hasSuffix(",\"turns\":" + f.adr0002 + "}"), f.name)

            let decoded = try JSONDecoder().decode([RecordedTurn].self, from: Data(f.adr0002.utf8))
            let legacy = FinishedGame(id: game.id, opponent: .bot(.hard), userFirst: true, seat1Won: true,
                                      mars: false, resigned: false, finishedAt: game.finishedAt, turns: decoded)
            XCTAssertEqual(legacy.turnsJSON, f.adr0002, f.name)
        }
    }
}
