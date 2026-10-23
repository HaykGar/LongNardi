// Swift driver for the plain-C API, proving the iOS integration seam: because
// nardi_c_api.h is plain C, Swift consumes it directly through a Clang module
// map -- no Objective-C++ shim required. This is exactly how the iOS app will
// talk to the engine (the SwiftUI layer will call these same functions).
//
// Usage: nardi_swift_test <model_blob_path> [shared/fixtures/golden [vzg0.nardiw]]

import NardiC
import Foundation

guard CommandLine.arguments.count > 1 else {
    FileHandle.standardError.write("usage: nardi_swift_test <model_blob>\n".data(using: .utf8)!)
    exit(2)
}
let blobPath = CommandLine.arguments[1]

guard let game = nardi_create() else { fatalError("nardi_create failed") }
defer { nardi_destroy(game) }

if nardi_load_model(game, blobPath) != NARDI_OK {
    fatalError("load_model: \(String(cString: nardi_last_error(game)))")
}

// Play one game; the human side picks a random legal option. Returns winner (1/2) or -1.
func play(_ white: NardiStrategy, _ black: NardiStrategy) -> Int32 {
    nardi_configure_players(game, white, black)
    nardi_reset(game)
    for _ in 0..<5000 {
        switch nardi_advance(game) {
        case NARDI_STEP_GAME_OVER:
            return nardi_winner_result(game)
        case NARDI_STEP_AWAITING_HUMAN:
            let n = nardi_legal_move_count(game)
            if n > 0 { _ = nardi_apply_human_move(game, Int32.random(in: 0..<n)) }
        case NARDI_STEP_ERROR:
            return -1
        default:
            break // BotMoved / TurnPassed
        }
    }
    return -1
}

var failures = 0
func check(_ cond: Bool, _ msg: String) {
    if !cond { FileHandle.standardError.write("FAIL: \(msg)\n".data(using: .utf8)!); failures += 1 }
}

// initial board has all 30 checkers
nardi_reset(game)
var board = [Int8](repeating: 0, count: Int(NARDI_BOARD_CELLS))
check(nardi_board(game, &board) == NARDI_OK, "read board")
check(board.reduce(0) { $0 + abs(Int($1)) } == 30, "initial board has 30 checkers")

check(play(NARDI_HUMAN, NARDI_GREEDY) > 0, "human vs greedy finishes")
check(play(NARDI_HUMAN, NARDI_LOOKAHEAD) > 0, "human vs lookahead finishes")
nardi_set_mcts_params(game, 20, 1.0, 0, 0.1, 0.25, 0.3, 0)
check(play(NARDI_MCTS, NARDI_HEURISTIC) > 0, "mcts vs heuristic finishes")

// Turn record: read every confirmed turn of the finished game, then replay it
// incrementally on a fresh pass & play handle and expect the same final board.
func readTurnRecord(_ h: OpaquePointer) -> [(dice: [Int32], moves: [(Int32, Int32)])] {
    var turns: [(dice: [Int32], moves: [(Int32, Int32)])] = []
    for i in 0..<max(0, nardi_turn_record_count(h)) {
        var d = [Int32](repeating: 0, count: 2)
        var m = [Int32](repeating: -1, count: 2 * Int(NARDI_MAX_TURN_MOVES))
        var n: Int32 = 0
        guard nardi_turn_record_get(h, i, &d, &m, &n) == NARDI_OK else { return [] }
        turns.append((d, (0..<Int(n)).map { (m[2 * $0], m[2 * $0 + 1]) }))
    }
    return turns
}

func replayMatchesRecord(_ white: NardiStrategy, _ black: NardiStrategy) -> Bool {
    guard play(white, black) > 0 else { return false }
    var played = [Int8](repeating: 0, count: Int(NARDI_BOARD_CELLS))
    _ = nardi_board(game, &played)
    let turns = readTurnRecord(game)
    guard !turns.isEmpty, let replay = nardi_create() else { return false }
    defer { nardi_destroy(replay) }
    nardi_configure_players(replay, NARDI_HUMAN, NARDI_HUMAN)
    nardi_reset(replay)
    for t in turns {
        guard t.dice[0] >= t.dice[1] else { return false }
        _ = nardi_set_dice(replay, t.dice[0], t.dice[1])
        for (start, die) in t.moves {
            guard (0..<24).contains(start), die == 0 || die == 1 else { return false }
            _ = nardi_human_select(replay, start / 12, start % 12)
            guard nardi_human_move_die(replay, die) == NARDI_OK else { return false }
        }
        if nardi_is_terminal(replay) != 1 { _ = nardi_confirm_turn(replay) }
    }
    var replayed = [Int8](repeating: 0, count: Int(NARDI_BOARD_CELLS))
    _ = nardi_board(replay, &replayed)
    return replayed == played && nardi_is_terminal(replay) == 1
}

check(replayMatchesRecord(NARDI_HUMAN, NARDI_GREEDY), "turn record replays (vs bot)")
check(replayMatchesRecord(NARDI_HUMAN, NARDI_HUMAN), "turn record replays (pass & play)")

var modelWins = 0
let games = 10
for _ in 0..<games {
    let w = play(NARDI_GREEDY, NARDI_HEURISTIC)         // model is white
    if w > 0 && nardi_current_player(game) == 1 { modelWins += 1 }   // white won
}
print("Swift: greedy(model) vs heuristic: \(modelWins)/\(games) wins for model")
check(modelWins > games / 2, "model beats heuristic majority")

// Game record through the app's wrapper (ios/Nardi/Sources/GameRecord.swift):
// each golden fixture rebuilt from its ADR-0002 turns reads back the fixture's
// boards, sides, dice and moves unchanged, and serializes to the same bytes.
struct GoldenFixture: Decodable {
    struct Turn: Decodable { let side: String; let d: [Int]; let m: [[Int]]; let pre: [Int8]; let post: [Int8] }
    let name: String
    let adr0002: String
    let turns: [Turn]
}
if CommandLine.arguments.count > 2 {
    let dir = URL(fileURLWithPath: CommandLine.arguments[2])
    let files = (try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil))?
        .filter { $0.pathExtension == "json" } ?? []
    check(!files.isEmpty, "golden fixtures found")
    for file in files {
        guard let data = try? Data(contentsOf: file),
              let f = try? JSONDecoder().decode(GoldenFixture.self, from: data),
              let h = nardi_create() else { check(false, "read \(file.lastPathComponent)"); continue }
        defer { nardi_destroy(h) }
        check(GameRecord.rebuild(h, adr0002: f.adr0002, firstSideBlack: false), "\(f.name): rebuild")
        let turns = GameRecord.turns(h) ?? []
        check(turns.count == f.turns.count, "\(f.name): turn count")
        for (t, e) in zip(turns, f.turns) {
            check(t.preBoard == e.pre && t.postBoard == e.post && t.blackMoved == (e.side == "black")
                  && t.dice == e.d && t.moves == e.m, "\(f.name): turn read back unchanged")
        }
        check(GameRecord.adr0002(h) == f.adr0002, "\(f.name): ADR-0002 bytes")
    }
    check(!GameRecord.rebuild(game, adr0002: "[{\"d\":[6,5],\"m\":[]}]", firstSideBlack: false),
          "wrapper reports a rebuild error")
    print("Swift: game record wrapper checked on \(files.count) golden fixtures")

    // Counterfactual through the app's wrapper (ios/Nardi/Sources/Counterfactual.swift)
    // on vzg0: a finished game's log, and the same turns fed live then closed, both
    // hand back the engine's outcome (= the fixture's) unchanged.
    struct CFFixture: Decodable {
        struct Outcome: Decodable { let reviewed_won: Bool; let mars: Bool; let finished: Bool }
        let name: String
        let review_side: String
        let counterfactual: Outcome
    }
    if CommandLine.arguments.count > 3 {
        let vzg0 = CommandLine.arguments[3]
        for file in files {
            guard let data = try? Data(contentsOf: file),
                  let f = try? JSONDecoder().decode(GoldenFixture.self, from: data),
                  let c = try? JSONDecoder().decode(CFFixture.self, from: data),
                  let h = nardi_create(), GameRecord.rebuild(h, adr0002: f.adr0002, firstSideBlack: false)
            else { check(false, "read \(file.lastPathComponent) for the counterfactual"); continue }
            let log = (GameRecord.turns(h) ?? []).map(\.reviewTurn)
            nardi_destroy(h)
            let side = c.review_side == "black"
            let want = CounterfactualOutcome(reviewedWon: c.counterfactual.reviewed_won,
                                             mars: c.counterfactual.mars, finished: c.counterfactual.finished)
            let replayed = CounterfactualRunner(replaying: log, reviewSide: side, modelPath: vzg0)
            check(replayed.covers(turnCount: log.count, reviewSide: side), "\(f.name): replayed rollout covers its log")
            let got = await replayed.result()
            check(got == want, "\(f.name): counterfactual \(String(describing: got)) vs fixture \(want)")
            check(replayed.progress == 1, "\(f.name): progress 1 when done")

            let live = CounterfactualRunner(reviewSide: side, modelPath: vzg0)
            log.forEach(live.feed)
            check(!live.covers(turnCount: log.count, reviewSide: side), "\(f.name): an open rollout covers nothing")
            live.close()
            live.cancel()   // ignored once closed
            check(await live.result() == want, "\(f.name): live counterfactual")
        }
        let abandoned = CounterfactualRunner(reviewSide: false, modelPath: vzg0)
        abandoned.cancel()
        check(await abandoned.result() == nil, "an abandoned game has no counterfactual")
        check(await CounterfactualRunner(replaying: [], reviewSide: false, modelPath: vzg0).result() == nil,
              "an empty game has no counterfactual")
        check(await CounterfactualRunner(reviewSide: false, modelPath: nil).result() == nil,
              "no model, no counterfactual")
        print("Swift: counterfactual wrapper checked on \(files.count) golden fixtures")
    }
}

// Game review through the app's wrapper (ios/Nardi/Sources/GameReviewEngine.swift):
// each golden fixture's turns reviewed on the shipped models read back the
// fixture's evals, blunders, pips, captions, biggest blunder and game line.
struct ReviewFixture: Decodable {
    struct Turn: Decodable { let side: String; let d: [Int]; let m: [[Int]]; let pre: [Int8]; let post: [Int8] }
    struct Point: Decodable {
        let eval: Float?; let blunder: Float?; let best: Float?; let played: Float?
        let pips: [Int]; let caption: String
    }
    struct Biggest: Decodable { let point: Int; let delta: Float }
    let name: String
    let review_side: String
    let eval_tolerance: Float
    let turns: [Turn]
    let points: [Point]
    let biggest_blunder: Biggest?
}
if CommandLine.arguments.count > 3 {
    let dir = URL(fileURLWithPath: CommandLine.arguments[2])
    let models = URL(fileURLWithPath: CommandLine.arguments[3]).deletingLastPathComponent()   // vzg0.nardiw's folder
    guard let sel = nardi_create(), let disp = nardi_create() else { fatalError("nardi_create failed") }
    defer { nardi_destroy(sel); nardi_destroy(disp) }
    check(nardi_load_model(sel, models.appendingPathComponent("vzg0.nardiw").path) == NARDI_OK, "load vzg0")
    check(nardi_load_model(disp, models.appendingPathComponent("res2.nardiw").path) == NARDI_OK, "load res2")
    let files = ((try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil)) ?? [])
        .filter { $0.pathExtension == "json" }
    func same(_ a: Float?, _ b: Float?, _ tol: Float) -> Bool {
        switch (a, b) { case (nil, nil): return true; case let (x?, y?): return abs(x - y) <= tol; default: return false }
    }
    for file in files {
        guard let data = try? Data(contentsOf: file),
              let f = try? JSONDecoder().decode(ReviewFixture.self, from: data) else {
            check(false, "read \(file.lastPathComponent)"); continue
        }
        let turns = f.turns.map {
            ReviewTurn(preBoard: $0.pre, preSide: $0.side == "black", dice: ($0.d[0], $0.d[1]),
                       postBoard: $0.post, moved: !$0.m.isEmpty)
        }
        check(GameReviewEngine.begin(sel, turns: turns, reviewSide: f.review_side == "black"), "\(f.name): begin")
        check(GameReviewEngine.points(sel) == nil, "\(f.name): no points before compute")
        check(GameReviewEngine.caption(sel, 1) == f.points[1].caption, "\(f.name): caption before compute")
        check(GameReviewEngine.compute(sel, eval: disp) == true, "\(f.name): compute")
        check(GameReviewEngine.progress(sel) == 1, "\(f.name): progress 1")
        let pts = GameReviewEngine.points(sel) ?? []
        check(pts.count == f.points.count, "\(f.name): point count")
        let tol = f.eval_tolerance
        for (i, (p, e)) in zip(pts, f.points).enumerated() {
            check(same(p.evalReview, e.eval, tol) && same(p.blunderDelta, e.blunder, tol)
                  && same(p.bestEval, e.best, tol) && same(p.playedEval, e.played, tol),
                  "\(f.name) point \(i): values")
            check(p.label == e.caption, "\(f.name) point \(i): caption \(p.label) vs \(e.caption)")
            let pips = GameReviewEngine.pips(sel, i)
            check(pips?.white == e.pips[0] && pips?.black == e.pips[1], "\(f.name) point \(i): pips")
            check(p.board == (i == 0 ? f.turns[0].pre : f.turns[i - 1].post), "\(f.name) point \(i): board")
            check((p.mover == nil) == (i == 0) && (p.dice == nil) == (i == 0), "\(f.name) point \(i): mover/dice")
        }
        let bb = GameReviewEngine.biggestBlunder(sel)
        check(bb?.point == f.biggest_blunder?.point && same(bb?.delta, f.biggest_blunder?.delta, tol),
              "\(f.name): biggest blunder")
        let k = f.turns.count / 2
        let dice = GameReviewEngine.diceFrom(sel, k)
        check(dice.count == f.turns.count - k && dice.first.map { [$0.0, $0.1] } == f.turns[k].d,
              "\(f.name): dice from point")
        let boards = GameReviewEngine.boardsFrom(sel, k)
        check(boards.count == f.points.count - k && boards.first == f.turns[k].pre
              && boards.last == f.turns.last?.post, "\(f.name): boards from point")
    }
    check(!files.isEmpty, "review fixtures found")
    print("Swift: game review wrapper checked on \(files.count) golden fixtures")
}

print(failures == 0 ? "SWIFT C API OK (Swift -> C engine)" : "\(failures) CHECK(S) FAILED")
exit(failures == 0 ? 0 : 1)
