import Foundation
#if canImport(NardiC)
import NardiC   // the Swift C-API harness (DecisionEngine/tests/native/swift); the app uses the bridging header
#endif

/// One scrubbable position in a reviewed game. Point 0 is the start; point i (>=1)
/// is the position AFTER turn i. Evals are pinned to the reviewed player's frame.
struct ReviewPoint: Identifiable {
    let id = UUID()
    let board: [Int8]
    let sideToMove: Bool        // who is on move at this position
    let mover: Bool?            // who moved to reach it (nil for the start)
    let dice: (Int, Int)?
    let moved: Bool
    let evalReview: Float?      // static eval here, reviewed-player frame
    let blunderDelta: Float?    // reviewed-player turns w/ >=2 options: best - played (>=0)
    let bestEval: Float?        // reviewed-player frame
    let playedEval: Float?
    let label: String           // move descriptor, e.g. "13 → 8"
}

/// Thin wrapper over the engine's game review on a handle (`nardi_review_*`,
/// ADR-0004): the engine computes evals, blunders, captions and pip counts; Swift
/// only marshals them. The handle's model ranks moves (vzg0); `eval` is a second
/// handle whose model draws the graph (res2).
enum GameReviewEngine {
    private static let cells = Int(NARDI_BOARD_CELLS)

    /// Start a review of `reviewSide` (true = Black) over `turns`; false on error.
    static func begin(_ h: OpaquePointer, turns: [ReviewTurn], reviewSide: Bool) -> Bool {
        guard nardi_review_begin(h, reviewSide ? 1 : 0) == NARDI_OK else { return false }
        for t in turns {
            let ok = t.preBoard.withUnsafeBufferPointer { pre in
                t.postBoard.withUnsafeBufferPointer { post in
                    nardi_review_add_turn(h, pre.baseAddress, t.preSide ? 1 : 0, Int32(t.dice.0),
                                          Int32(t.dice.1), post.baseAddress, t.moved ? 1 : 0) == NARDI_OK
                }
            }
            guard ok else { return false }
        }
        return true
    }

    /// Blocking: compute every point. true = done, false = cancelled, nil = error.
    static func compute(_ h: OpaquePointer, eval: OpaquePointer) -> Bool? {
        switch nardi_review_compute(h, eval) {
        case 1: return true
        case 0: return false
        default: return nil
        }
    }

    /// 0…1; safe to read from any thread while `compute` runs.
    static func progress(_ h: OpaquePointer) -> Double { max(0, Double(nardi_review_progress(h))) }

    /// Stop a running `compute` (any thread); the review must be begun again.
    static func cancel(_ h: OpaquePointer) { nardi_review_cancel(h) }

    static func pointCount(_ h: OpaquePointer) -> Int { max(0, Int(nardi_review_point_count(h))) }

    /// Every computed point, start first; nil until the review is computed.
    static func points(_ h: OpaquePointer) -> [ReviewPoint]? {
        guard nardi_review_ready(h) == 1 else { return nil }
        var out: [ReviewPoint] = []
        for i in 0..<pointCount(h) {
            var b = [Int8](repeating: 0, count: cells)
            var side: Int32 = 0, mover: Int32 = 0, moved: Int32 = 0, flags: Int32 = 0
            var d = [Int32](repeating: 0, count: 2)
            var ev: Float = 0, bl: Float = 0, best: Float = 0, played: Float = 0
            guard nardi_review_point(h, Int32(i), &b, &side, &mover, &d, &moved) == NARDI_OK,
                  nardi_review_values(h, Int32(i), &flags, &ev, &bl, &best, &played) == NARDI_OK,
                  let label = caption(h, i) else { return nil }
            let hasEval = flags & Int32(NARDI_REVIEW_HAS_EVAL) != 0
            let hasBlunder = flags & Int32(NARDI_REVIEW_HAS_BLUNDER) != 0
            out.append(ReviewPoint(board: b, sideToMove: side == 1, mover: mover < 0 ? nil : mover == 1,
                                   dice: mover < 0 ? nil : (Int(d[0]), Int(d[1])), moved: moved == 1,
                                   evalReview: hasEval ? ev : nil, blunderDelta: hasBlunder ? bl : nil,
                                   bestEval: hasBlunder ? best : nil, playedEval: hasBlunder ? played : nil,
                                   label: label))
        }
        return out
    }

    /// Pip counts at point `i` (available before computing).
    static func pips(_ h: OpaquePointer, _ i: Int) -> (white: Int, black: Int)? {
        var p = [Int32](repeating: 0, count: 2)
        guard nardi_review_pips(h, Int32(i), &p) == NARDI_OK else { return nil }
        return (Int(p[0]), Int(p[1]))
    }

    /// Point `i`'s caption: "Start", "pass" or the move text.
    static func caption(_ h: OpaquePointer, _ i: Int) -> String? {
        let n = nardi_review_caption(h, Int32(i), nil, 0)
        guard n >= 0 else { return nil }
        var buf = [CChar](repeating: 0, count: Int(n) + 1)
        guard nardi_review_caption(h, Int32(i), &buf, n + 1) == n else { return nil }
        return String(cString: buf)
    }

    /// The game's rolls from point `i` on (turn k's roll leaves point k).
    static func diceFrom(_ h: OpaquePointer, _ i: Int) -> [(Int, Int)] {
        let n = nardi_review_dice_from(h, Int32(i), nil, 0)
        guard n > 0 else { return [] }
        var d = [Int32](repeating: 0, count: 2 * Int(n))
        guard nardi_review_dice_from(h, Int32(i), &d, n) == n else { return [] }
        return (0..<Int(n)).map { (Int(d[2 * $0]), Int(d[2 * $0 + 1])) }
    }

    /// The game's positions from point `i` on, aligned with `diceFrom`.
    static func boardsFrom(_ h: OpaquePointer, _ i: Int) -> [[Int8]] {
        let n = nardi_review_boards_from(h, Int32(i), nil, 0)
        guard n > 0 else { return [] }
        var b = [Int8](repeating: 0, count: cells * Int(n))
        guard nardi_review_boards_from(h, Int32(i), &b, n) == n else { return [] }
        return (0..<Int(n)).map { Array(b[($0 * cells)..<(($0 + 1) * cells)]) }
    }

    /// The largest blunder's point and delta; nil when none (or not computed).
    static func biggestBlunder(_ h: OpaquePointer) -> (point: Int, delta: Float)? {
        var delta: Float = 0
        let p = nardi_review_biggest_blunder(h, &delta)
        return p > 0 ? (Int(p), delta) : nil
    }
}
