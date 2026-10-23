#if DEBUG
import Foundation

/// Dev-only writer for the golden fixtures in `shared/fixtures/golden/` (see its README):
/// recorded Games plus the outputs TODAY's iOS code computes for them, which the
/// shared C++ engine (and both app wrappers) must later reproduce.
///
/// Driven by `shared/fixtures/golden/regenerate.sh` through the `--golden-fixtures` launch
/// hook. Works in the app's Documents/golden folder (the script copies fixtures in
/// and back out):
/// - default: each existing fixture's turns (dice + moves) are replayed through the
///   C API and its expected outputs recomputed. The games themselves don't change.
/// - `--golden-record`: new games are self-played for every spec (the engine's dice
///   aren't seeded, so this produces different games each run).
///
/// The outputs come from the app's own code path: `GameReview` (evals, blunders,
/// captions, pip counts), its `CounterfactualRunner`, and the uploader's
/// `RecordedTurn` / `GameRow` encoding for the ADR-0002 turns.
@MainActor
enum GoldenFixtures {
    /// Absolute eval tolerance the C++ port must meet (same nets, same inputs; only
    /// float summation order may differ).
    static let evalTolerance = 1e-4

    struct Spec {
        let name: String
        let description: String
        let opponent: OpponentKind
        let userFirst: Bool          // seat 1 (the device's player) is White and moves first
        let white: NardiStrategy     // who plays each colour while recording
        let black: NardiStrategy
        let model: String?           // the recording handle's net (greedy / lookahead need one)
        /// What a recorded game must contain to be kept (e.g. a pass, a mars).
        let wants: (Played) -> Bool
    }

    /// One recorded or replayed game.
    struct Played {
        var turns: [RecordedTurn]
        var log: [ReviewTurn]
        var options: [Int]       // legal whole-turn options per turn (0 = pass, 1 = forced)
        var winnerWhite: Bool
        var mars: Bool
        func forced(side black: Bool) -> Bool {
            zip(log, options).contains { $0.preSide == black && $1 == 1 }
        }
    }

    static let specs: [Spec] = [
        Spec(name: "bot-hard-user-first-mars",
             description: "vs Hard bot, user plays White (random moves) and is marsed",
             opponent: .bot(.hard), userFirst: true, white: NARDI_RANDOM, black: NARDI_LOOKAHEAD,
             model: "vzg0", wants: { $0.mars && !$0.winnerWhite }),
        Spec(name: "bot-medium-user-second-pass",
             description: "vs Medium bot, user plays Black (heuristic moves); contains a pass",
             opponent: .bot(.medium), userFirst: false, white: NARDI_GREEDY, black: NARDI_HEURISTIC,
             model: "mlp", wants: { $0.options.contains(0) }),
        Spec(name: "bot-easy-user-first",
             description: "vs Easy bot, user plays White (greedy moves)",
             opponent: .bot(.easy), userFirst: true, white: NARDI_GREEDY, black: NARDI_HEURISTIC,
             model: "mlp", wants: { _ in true }),
        Spec(name: "pass-and-play-forced",
             description: "Pass & play (White reviewed); White has a forced turn",
             opponent: .localHuman, userFirst: true, white: NARDI_HEURISTIC, black: NARDI_RANDOM,
             model: nil, wants: { $0.forced(side: false) }),
    ]

    static func run(record: Bool) async {
        let dir = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("golden")
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        for spec in specs {
            let url = dir.appendingPathComponent("\(spec.name).json")
            let played: Played
            if !record, let turns = loadTurns(url) {
                guard let p = replay(turns) else { return fail("\(spec.name): replay failed") }
                played = p
            } else {
                guard let p = recordGame(spec) else { return fail("\(spec.name): no game matched") }
                played = p
            }
            let reviewSide = !spec.userFirst && !isLocal(spec)   // reviewed = the user (White in pass & play)
            let review = GameReview(log: played.log, reviewSide: reviewSide)
            guard review.modelLoaded else { return fail("models missing") }
            await review.compute()
            do {
                try fixtureJSON(spec, played, review).write(to: url, atomically: true, encoding: .utf8)
            } catch { return fail("\(spec.name): \(error)") }
            print("[golden] wrote \(spec.name) (\(played.turns.count) turns)")
        }
        devReady("golden")
    }

    private static func fail(_ msg: String) {
        print("[golden] FAILED: \(msg)")
        devReady("golden-failed")
    }

    private static func isLocal(_ s: Spec) -> Bool {
        if case .localHuman = s.opponent { return true }
        return false
    }

    // MARK: - Games

    private static func board(_ h: OpaquePointer) -> [Int8] {
        var b = [Int8](repeating: 0, count: NardiGame.cells)
        _ = nardi_board(h, &b)
        return b
    }

    /// Self-play games for `spec` through the orchestrator (as the dev review hooks
    /// do) until one has what the spec wants; its turns come from the engine's
    /// confirmed-turn record, like an uploaded game's.
    private static func recordGame(_ spec: Spec) -> Played? {
        guard let h = nardi_create() else { return nil }
        defer { nardi_destroy(h) }
        if let m = spec.model {
            guard let path = Bundle.main.path(forResource: m, ofType: "nardiw"),
                  nardi_load_model(h, path) == NARDI_OK else { return nil }
        }
        for _ in 0..<200 {
            nardi_configure_players(h, spec.white, spec.black)
            nardi_reset(h)
            var boards: [([Int8], [Int8])] = []
            while nardi_should_continue(h) == 1 && boards.count < 600 {
                let pre = board(h)
                let step = nardi_advance(h)
                guard step == NARDI_STEP_BOT_MOVED || step == NARDI_STEP_TURN_PASSED else { break }
                boards.append((pre, board(h)))
            }
            guard nardi_is_terminal(h) == 1, let turns = turnRecord(h), turns.count == boards.count,
                  let p = replay(turns) else { continue }
            // The replay must land on the boards the game actually reached.
            guard zip(p.log, boards).allSatisfy({ $0.preBoard == $1.0 && $0.postBoard == $1.1 }) else {
                print("[golden] replay diverged from the recorded game"); return nil
            }
            if spec.wants(p) { return p }
        }
        return nil
    }

    /// Same reading as `NardiGame.turnRecord()`.
    private static func turnRecord(_ h: OpaquePointer) -> [RecordedTurn]? {
        let count = nardi_turn_record_count(h)
        guard count >= 0 else { return nil }
        var turns: [RecordedTurn] = []
        for i in 0..<count {
            var d = [Int32](repeating: 0, count: 2)
            var m = [Int32](repeating: -1, count: 2 * Int(NARDI_MAX_TURN_MOVES))
            var n: Int32 = 0
            guard nardi_turn_record_get(h, i, &d, &m, &n) == NARDI_OK else { return nil }
            turns.append(RecordedTurn(
                dice: d.map(Int.init),
                moves: (0..<Int(n)).map { RecordedTurn.Move(start: Int(m[2 * $0]), dieIdx: Int(m[2 * $0 + 1])) }))
        }
        return turns
    }

    /// Rebuild the per-turn boards from dice + moves, White first from the opening
    /// position, by playing each move by hand through the C API.
    private static func replay(_ turns: [RecordedTurn]) -> Played? {
        guard let h = nardi_create() else { return nil }
        defer { nardi_destroy(h) }
        nardi_configure_players(h, NARDI_HUMAN, NARDI_HUMAN)
        nardi_reset(h)
        var b = board(h)
        var black = false
        var log: [ReviewTurn] = [], options: [Int] = []
        for t in turns {
            guard t.dice.count == 2 else { return nil }
            b.withUnsafeBufferPointer { _ = nardi_set_position(h, $0.baseAddress, black ? 1 : 0) }
            let n = Int(nardi_set_dice(h, Int32(t.dice[0]), Int32(t.dice[1])))
            guard n >= 0, (n == 0) == t.moves.isEmpty else { return nil }
            for m in t.moves {
                guard nardi_human_select(h, Int32(m.start / 12), Int32(m.start % 12)) == NARDI_OK,
                      nardi_human_move_die(h, Int32(m.dieIdx)) == NARDI_OK else { return nil }
            }
            let post = board(h)
            nardi_confirm_turn(h)   // an unconfirmed turn would refuse the next set_dice
            log.append(ReviewTurn(preBoard: b, preSide: black, dice: (t.dice[0], t.dice[1]),
                                  postBoard: post, moved: !t.moves.isEmpty))
            options.append(n)
            b = post
            black.toggle()
        }
        b.withUnsafeBufferPointer { _ = nardi_set_position(h, $0.baseAddress, black ? 1 : 0) }
        guard nardi_is_terminal(h) == 1 else { return nil }
        let whiteOn = b.reduce(0) { $0 + max(0, Int($1)) }
        return Played(turns: turns, log: log, options: options,
                      winnerWhite: whiteOn == 0, mars: nardi_winner_result(h) == 2)
    }

    /// The turns and reviewed side of fixture `name` in Documents/golden, for the
    /// `--review-golden NAME` hook (screenshot a known game's review).
    static func reviewGame(named name: String) -> (log: [ReviewTurn], reviewSide: Bool)? {
        let url = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("golden/\(name).json")
        struct Stored: Decodable { let review_side: String }
        guard let turns = loadTurns(url), let played = replay(turns),
              let data = try? Data(contentsOf: url),
              let s = try? JSONDecoder().decode(Stored.self, from: data) else { return nil }
        return (played.log, s.review_side == "black")
    }

    private static func loadTurns(_ url: URL) -> [RecordedTurn]? {
        struct Stored: Decodable { let adr0002: String }
        guard let data = try? Data(contentsOf: url),
              let s = try? JSONDecoder().decode(Stored.self, from: data) else { return nil }
        return try? JSONDecoder().decode([RecordedTurn].self, from: Data(s.adr0002.utf8))
    }

    // MARK: - JSON (one turn / point per line, so diffs stay readable)

    private static func str(_ s: String) -> String {
        String(decoding: (try? JSONEncoder().encode(s)) ?? Data("\"\"".utf8), as: UTF8.self)
    }
    private static func num(_ f: Float?) -> String { f.map { "\($0)" } ?? "null" }
    private static func ints<S: Sequence>(_ a: S) -> String where S.Element: BinaryInteger {
        "[" + a.map { "\($0)" }.joined(separator: ",") + "]"
    }
    private static func side(_ black: Bool) -> String { black ? "\"black\"" : "\"white\"" }

    private static func fixtureJSON(_ spec: Spec, _ g: Played, _ r: GameReview) throws -> String {
        let row = GameRow(FinishedGame(id: UUID(), opponent: spec.opponent, userFirst: spec.userFirst,
                                       seat1Won: g.winnerWhite == spec.userFirst,
                                       mars: g.mars, resigned: false, finishedAt: Date(), turns: g.turns),
                          appVersion: "", build: "")
        // Canonical ADR-0002 bytes ({"d":…,"m":…}, sorted keys), as the row uploads them.
        let adr = row.turnsJSON

        let turnLines = zip(g.log, zip(g.turns, g.options)).map { t, x in
            let (rec, n) = x
            return "    {\"side\":\(side(t.preSide)),\"d\":\(ints(rec.dice)),"
                + "\"m\":[\(rec.moves.map { "[\($0.start),\($0.dieIdx)]" }.joined(separator: ","))],"
                + "\"options\":\(n),\"pre\":\(ints(t.preBoard)),\"post\":\(ints(t.postBoard))}"
        }
        let pointLines = r.points.enumerated().map { i, p in
            let pips = r.pipCounts(at: i)
            return "    {\"eval\":\(num(p.evalReview)),\"blunder\":\(num(p.blunderDelta)),"
                + "\"best\":\(num(p.bestEval)),\"played\":\(num(p.playedEval)),"
                + "\"pips\":[\(pips.white),\(pips.black)],\"caption\":\(str(p.label))}"
        }
        let cf = r.counterfactual.map {
            "{\"reviewed_won\":\($0.reviewedWon),\"mars\":\($0.mars),\"finished\":\($0.finished)}"
        } ?? "null"
        let bb = r.biggestBlunder.map { "{\"point\":\($0.point),\"delta\":\($0.delta)}" } ?? "null"

        return """
        {
          "schema": 1,
          "name": \(str(spec.name)),
          "description": \(str(spec.description)),
          "source": "iOS GameReview + CounterfactualRunner (reviewVersion \(GameReview.reviewVersion)), shared/fixtures/golden/regenerate.sh",
          "opponent_kind": \(str(row.opponentKind)),
          "user_first": \(spec.userFirst),
          "first_side": "white",
          "review_side": \(side(r.reviewSide)),
          "winner": \(side(!g.winnerWhite)),
          "mars": \(g.mars),
          "eval_tolerance": \(evalTolerance),
          "adr0002": \(str(adr)),
          "turns": [
        \(turnLines.joined(separator: ",\n"))
          ],
          "points": [
        \(pointLines.joined(separator: ",\n"))
          ],
          "biggest_blunder": \(bb),
          "counterfactual": \(cf)
        }

        """
    }
}
#endif
