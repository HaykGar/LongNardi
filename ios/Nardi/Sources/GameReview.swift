import Foundation
import SwiftUI
import UIKit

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
    let label: String           // move descriptor, e.g. "13 -> 8"
}

/// A persisted, ready-to-display game review (cached on a SavedMatch). Stores only
/// the computed bits per position (~tens of bytes each); bumping `version`
/// invalidates stale caches, e.g. after retraining the display/selection nets.
struct CachedReview: Codable {
    let version: Int
    let points: [CachedReviewPoint]
    /// Added after the first shipped review format: absent in older caches, which
    /// are topped up in place rather than recomputed wholesale.
    var counterfactual: CounterfactualOutcome? = nil
}

struct CachedReviewPoint: Codable {
    var board: [Int8]
    var sideToMove: Bool
    var mover: Bool?
    var die0: Int?
    var die1: Int?
    var moved: Bool
    var evalReview: Float?
    var blunderDelta: Float?
    var bestEval: Float?
    var playedEval: Float?
    var label: String

    init(_ p: ReviewPoint) {
        board = p.board; sideToMove = p.sideToMove; mover = p.mover
        die0 = p.dice?.0; die1 = p.dice?.1; moved = p.moved
        evalReview = p.evalReview; blunderDelta = p.blunderDelta
        bestEval = p.bestEval; playedEval = p.playedEval; label = p.label
    }
    var point: ReviewPoint {
        ReviewPoint(board: board, sideToMove: sideToMove, mover: mover,
                    dice: die0.flatMap { d0 in die1.map { (d0, $0) } },
                    moved: moved, evalReview: evalReview, blunderDelta: blunderDelta,
                    bestEval: bestEval, playedEval: playedEval, label: label)
    }
}

/// Computes a post-game review from NardiGame's recorded turns: the eval
/// trajectory from the reviewed player's perspective, and that player's biggest
/// blunder (largest best-vs-played lookahead gap). Owns its own engine.
@MainActor
final class GameReview: ObservableObject {
    nonisolated static let cols = 12
    nonisolated static let cells = Int(NARDI_BOARD_CELLS)
    /// Bump to invalidate every cached review (e.g. after retraining res2/vzg0).
    static let reviewVersion = 1

    @Published private(set) var points: [ReviewPoint] = []
    @Published private(set) var ready = false
    /// 0…1 while computing: the mean of the per-move pass and the rollout.
    @Published private(set) var progress: Double = 0
    private var computing = false
    /// The rollout's result, in place before `ready` flips. nil means it produced no
    /// outcome at all (no model / empty log), not that it's still running.
    @Published private(set) var counterfactual: CounterfactualOutcome? = nil

    let reviewSide: Bool
    let modelLoaded: Bool
    private let handle: OpaquePointer       // vzg0: blunder / best-move selection
    private let evalHandle: OpaquePointer   // res2: the displayed eval-trajectory graph
    private let log: [ReviewTurn]
    private let cached: CachedReview?                  // reuse instead of recomputing
    private let onComputed: ((CachedReview) -> Void)?  // report a freshly-computed review to cache
    /// The rollout the live game already ran for this game (usually finished before
    /// the game ended). Absent — or for a different game — means running it here.
    private let pending: CounterfactualRunner?

    init(log: [ReviewTurn], reviewSide: Bool,
         cached: CachedReview? = nil, pending: CounterfactualRunner? = nil,
         onComputed: ((CachedReview) -> Void)? = nil) {
        self.log = log
        self.reviewSide = reviewSide
        self.cached = cached
        self.onComputed = onComputed
        self.pending = pending?.covers(turnCount: log.count, reviewSide: reviewSide) == true ? pending : nil
        guard let h = nardi_create(), let e = nardi_create() else { fatalError("nardi_create failed") }
        handle = h; evalHandle = e
        // Strong vzg0 picks the best move (blunder detection); well-calibrated res2
        // produces the eval graph (vzg0 isn't antisymmetric, so its graph swings).
        let sel  = Bundle.main.path(forResource: "vzg0", ofType: "nardiw").map { nardi_load_model(h, $0) == NARDI_OK } ?? false
        let disp = Bundle.main.path(forResource: "res2", ofType: "nardiw").map { nardi_load_model(e, $0) == NARDI_OK } ?? false
        modelLoaded = sel && disp
    }
    deinit { nardi_destroy(handle); nardi_destroy(evalHandle) }

    var reviewSideName: String { reviewSide ? "Black" : "White" }

    /// Total pips rolled by each colour over the whole game (both dice every roll,
    /// passes included; a double counts as four dice — a 5-5 is 20 pips of possible
    /// advancement, not 10). Summed from the recorded turns — each point past the
    /// start carries that turn's dice and mover — so it also works for a cached review.
    var whiteDiceTotal: Int { diceTotal(black: false) }
    var blackDiceTotal: Int { diceTotal(black: true) }
    private func diceTotal(black: Bool) -> Int {
        points.reduce(0) { acc, p in
            guard let d = p.dice, p.mover == black else { return acc }
            // A double is four moves of that value, so it advances 4× the die.
            return acc + (d.0 == d.1 ? d.0 * 4 : d.0 + d.1)
        }
    }

    /// The game's actual dice from review point `pointIndex` onward (turn k's dice
    /// is the move out of point k), so the analyzer can lock to the game's rolls.
    func gameDiceFrom(_ pointIndex: Int) -> [(Int, Int)] {
        guard pointIndex < log.count else { return [] }
        return log[pointIndex...].map { $0.dice }
    }

    /// The game's positions from review point `pointIndex` onward — the mainline the
    /// analyzer steps through (index k = k turns after the jump-in). Aligned with
    /// gameDiceFrom, so dice[k] is the roll from boards[k] to boards[k+1].
    func gameBoardsFrom(_ pointIndex: Int) -> [[Int8]] {
        guard pointIndex < points.count else { return [] }
        return points[pointIndex...].map { $0.board }
    }

    /// Pip counts for the scrubbed position at `index`, from the engine (idle eval
    /// handle — used only during compute(), free afterward; @MainActor).
    func pipCounts(at index: Int) -> (white: Int, black: Int) {
        guard index >= 0, index < points.count else { return (0, 0) }
        let p = points[index]
        p.board.withUnsafeBufferPointer {
            _ = nardi_set_position(evalHandle, $0.baseAddress, p.sideToMove ? 1 : 0)
        }
        var pips = [Int32](repeating: 0, count: 2)
        guard nardi_pip_counts(evalHandle, &pips) == NARDI_OK else { return (0, 0) }
        return (Int(pips[0]), Int(pips[1]))
    }

    /// The per-move pass runs off the main actor on this review's own engine handles
    /// (nothing else touches them until `ready`), so the UI stays responsive. The
    /// work also outlives the Review screen: closing it doesn't cancel anything, and
    /// leaving the app asks iOS for its extra background time.
    ///
    /// Nothing is shown until BOTH halves are done — the per-move analysis here and
    /// the counterfactual rollout — so the screen never presents a half-filled review
    /// (and the analyzer can't be opened into a running rollout). They overlap rather
    /// than queue: the rollout owns its own engine handle on a background queue, so
    /// the wait is the slower of the two, not their sum.
    func compute() async {
        guard !ready, !computing, !log.isEmpty else { return }
        computing = true
        defer { computing = false }

        // A complete cached review is instant — no engine work at all.
        if let c = cached, c.version == Self.reviewVersion, let cf = c.counterfactual {
            points = c.points.map { $0.point }
            counterfactual = cf
            ready = true
            return
        }

        // Usually already done: the live game ran this alongside play. Otherwise it
        // starts here and overlaps the per-move analysis below.
        let rollout = pending ?? CounterfactualRunner(replaying: log, reviewSide: reviewSide)

        // A cache written before the counterfactual existed keeps its per-move
        // analysis; only the rollout is topped up.
        if let c = cached, c.version == Self.reviewVersion {
            let cf = await rollout.result()
            points = c.points.map { $0.point }
            counterfactual = cf
            ready = true
            onComputed?(CachedReview(version: Self.reviewVersion,
                                     points: c.points, counterfactual: cf))
            return
        }

        let bg = UIApplication.shared.beginBackgroundTask(withName: "review")
        defer { if bg != .invalid { UIApplication.shared.endBackgroundTask(bg) } }

        let moves = Progress()
        let work = Task.detached(priority: .userInitiated) { [self] in analyzeMoves(moves) }
        while !work.isCancelled {
            let a = moves.value, b = rollout.progress
            progress = (a + b) / 2
            if a >= 1 && b >= 1 { break }
            try? await Task.sleep(nanoseconds: 150_000_000)
        }
        let pts = await work.value
        let cf = await rollout.result()
        progress = 1

        points = pts
        counterfactual = cf
        ready = true
        // Hand the computed review back to be cached, so re-opening is instant.
        onComputed?(CachedReview(version: Self.reviewVersion,
                                 points: pts.map { CachedReviewPoint($0) }, counterfactual: cf))
    }

    /// Thread-safe 0…1 counter for the off-actor pass.
    private final class Progress: @unchecked Sendable {
        private let lock = NSLock(); private var v = 0.0
        var value: Double { lock.lock(); defer { lock.unlock() }; return v }
        func set(_ x: Double) { lock.lock(); v = x; lock.unlock() }
    }

    private nonisolated func analyzeMoves(_ progress: Progress) -> [ReviewPoint] {
        var pts: [ReviewPoint] = []

        // Point 0: the starting position (before the first recorded turn).
        let first = log[0]
        pts.append(ReviewPoint(board: first.preBoard, sideToMove: first.preSide, mover: nil,
                               dice: nil, moved: true,
                               evalReview: staticEval(first.preBoard, first.preSide),
                               blunderDelta: nil, bestEval: nil, playedEval: nil, label: "Start"))

        for (k, t) in log.enumerated() {
            let after = !t.preSide   // side to move after the turn
            var blunder: Float? = nil, best: Float? = nil, played: Float? = nil
            if t.moved && t.preSide == reviewSide {
                (blunder, best, played) = blunderFor(t)
            }
            pts.append(ReviewPoint(
                board: t.postBoard, sideToMove: after, mover: t.preSide,
                dice: t.dice, moved: t.moved,
                evalReview: staticEval(t.postBoard, after),
                blunderDelta: blunder, bestEval: best, playedEval: played,
                label: t.moved ? describe(before: t.preBoard, after: t.postBoard, moverBlack: t.preSide)
                               : "pass"))
            progress.set(Double(k + 1) / Double(log.count))
        }
        return pts
    }

    // MARK: - Engine helpers

    /// Graph eval, from the well-calibrated res2 net (on the eval handle), pinned to
    /// the reviewed-player frame with the side-to-move + sign convention.
    private nonisolated func staticEval(_ board: [Int8], _ side: Bool) -> Float? {
        guard modelLoaded else { return nil }
        board.withUnsafeBufferPointer { _ = nardi_set_position(evalHandle, $0.baseAddress, side ? 1 : 0) }
        // Terminal positions report the exact game result (+1 normal, +2 mars) in
        // the winner's frame, not a model estimate. The winner is whoever has no
        // checkers left on the board (white's are >0, black's <0).
        if nardi_is_terminal(evalHandle) == 1 {
            let whiteOn = board.reduce(0) { $0 + max(0, Int($1)) }
            let winnerIsBlack = (whiteOn != 0)
            let margin = Float(nardi_winner_result(evalHandle))
            return margin * (winnerIsBlack == reviewSide ? 1 : -1)
        }
        var v: Float = 0
        guard nardi_evaluate_position(evalHandle, &v) == NARDI_OK else { return nil }
        return v * (side == reviewSide ? 1 : -1)   // pin to reviewed-player frame
    }

    /// (delta, bestEval, playedEval) for a reviewed-player turn, all in the
    /// reviewed-player frame. nil delta when the move was forced (<=1 option).
    private nonisolated func blunderFor(_ t: ReviewTurn) -> (Float?, Float?, Float?) {
        guard modelLoaded else { return (nil, nil, nil) }
        t.preBoard.withUnsafeBufferPointer { _ = nardi_set_position(handle, $0.baseAddress, t.preSide ? 1 : 0) }
        let n = Int(nardi_analyze_dice(handle, Int32(t.dice.0), Int32(t.dice.1)))
        guard n > 1 else { return (nil, nil, nil) }   // forced / no real choice
        var best: Float = -.infinity
        var played: Float? = nil
        for i in 0..<n {
            var b = [Int8](repeating: 0, count: Self.cells)
            var v: Float = 0
            guard nardi_analyzed_move(handle, Int32(i), &b, &v) == NARDI_OK else { continue }
            best = max(best, v)               // mover == reviewSide, so already its frame
            if b == t.postBoard { played = v }
        }
        guard let p = played, best.isFinite else { return (nil, nil, nil) }
        return (max(0, best - p), best, p)
    }

    // MARK: - Move descriptor (point numbers 1..24 along the mover's path)

    private nonisolated func pointNumber(row: Int, col: Int, black: Bool) -> Int {
        let onHeadRow = (row == (black ? 1 : 0))
        return (onHeadRow ? col : Self.cols + col) + 1
    }

    private nonisolated func describe(before: [Int8], after: [Int8], moverBlack: Bool) -> String {
        let s = Int(moverBlack ? -1 : 1)
        var srcs: [Int] = [], dsts: [Int] = []
        for row in 0..<2 {
            for col in 0..<Self.cols {
                let idx = row * Self.cols + col
                let d = (Int(after[idx]) - Int(before[idx])) * s
                let pt = pointNumber(row: row, col: col, black: moverBlack)
                if d < 0 { srcs += Array(repeating: pt, count: -d) }
                if d > 0 { dsts += Array(repeating: pt, count: d) }
            }
        }
        let off = srcs.count - dsts.count
        var dest = dsts.sorted().map(String.init)
        if off > 0 { dest += Array(repeating: "off", count: off) }
        let from = srcs.sorted().map(String.init).joined(separator: ",")
        return from.isEmpty ? "—" : "\(from) → \(dest.joined(separator: ","))"
    }
}
