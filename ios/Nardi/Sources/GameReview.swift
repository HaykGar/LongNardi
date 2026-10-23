import Foundation
import SwiftUI
import UIKit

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

/// A post-game review of NardiGame's recorded turns: the eval trajectory from the
/// reviewed player's perspective and that player's blunders (best-vs-played
/// lookahead gap). The engine computes all of it (`GameReviewEngine`, ADR-0004);
/// this class owns the two engine handles, runs the pass off the main actor,
/// publishes the result and hands it back for caching.
@MainActor
final class GameReview: ObservableObject {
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
        // The engine keeps the review: turns in now (captions, pips, game line),
        // evals and blunders once compute() runs.
        if !GameReviewEngine.begin(h, turns: log, reviewSide: reviewSide) {
            print("[review] begin failed: \(String(cString: nardi_last_error(h)))")
        }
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
    /// Shown points only (`ready`), so these never touch the handle while the
    /// off-actor pass is computing on it.
    func gameDiceFrom(_ pointIndex: Int) -> [(Int, Int)] {
        guard pointIndex >= 0, pointIndex < points.count else { return [] }
        return GameReviewEngine.diceFrom(handle, pointIndex)
    }

    /// The game's positions from review point `pointIndex` onward — the mainline the
    /// analyzer steps through (index k = k turns after the jump-in). Aligned with
    /// gameDiceFrom, so dice[k] is the roll from boards[k] to boards[k+1].
    func gameBoardsFrom(_ pointIndex: Int) -> [[Int8]] {
        guard pointIndex >= 0, pointIndex < points.count else { return [] }
        return GameReviewEngine.boardsFrom(handle, pointIndex)
    }

    /// Pip counts for the scrubbed position at `index`, from the engine's review
    /// (known from the turns alone, so a cached review has them too).
    func pipCounts(at index: Int) -> (white: Int, black: Int) {
        guard index >= 0, index < points.count else { return (0, 0) }
        return GameReviewEngine.pips(handle, index) ?? (0, 0)
    }

    /// The reviewed side's biggest blunder (largest best - played), from the
    /// engine. nil when no turn lost anything, or for a review shown from cache
    /// (the engine didn't compute it).
    var biggestBlunder: (point: Int, delta: Float)? {
        ready ? GameReviewEngine.biggestBlunder(handle) : nil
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

        let moves = Finished()
        let work = Task.detached(priority: .userInitiated) { [self] in analyzeMoves(moves) }
        while !work.isCancelled {
            let a = moves.value ? 1 : GameReviewEngine.progress(handle), b = rollout.progress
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

    /// Thread-safe "the engine pass has returned" flag (also on error, so the
    /// progress loop above always ends).
    private final class Finished: @unchecked Sendable {
        private let lock = NSLock(); private var v = false
        var value: Bool { lock.lock(); defer { lock.unlock() }; return v }
        func set() { lock.lock(); v = true; lock.unlock() }
    }

    /// The engine's review pass, off the main actor on this review's own handles.
    private nonisolated func analyzeMoves(_ finished: Finished) -> [ReviewPoint] {
        defer { finished.set() }
        _ = GameReviewEngine.compute(handle, eval: evalHandle)
        return GameReviewEngine.points(handle) ?? []
    }
}
