import Foundation
#if canImport(NardiC)
import NardiC   // the Swift C-API harness (DecisionEngine/tests/native/swift); the app uses the bridging header
#endif

/// What the game would have become with vzg0 in the reviewed player's seat, playing
/// the same dice. The opponent replays their real moves for as long as the line
/// hasn't diverged; once it has, that position never occurred in the game, so vzg0
/// plays them too — this is "engine in your seat", not "you vs the same opponent".
struct CounterfactualOutcome: Codable, Equatable {
    let reviewedWon: Bool
    let mars: Bool
    let finished: Bool        // reached a terminal position (false = hit the turn cap)
}

// MARK: - Counterfactual: vzg0 in the reviewed player's seat

/// Runs the engine's counterfactual rollout (`nardi_cf_*`) for one game on its own
/// vzg0 handle. The rollout itself — the reviewed side's best move, the opponent's
/// real move while the line matches, parking for unplayed rolls, the seeded dice
/// past the game's end — lives in the engine; this keeps only the threading.
///
/// Turns are fed as the game plays them, so the live game drives the rollout while
/// it's still being played — by the time the game ends the answer is usually in
/// hand and the review opens without a wait. A finished game feeds its whole log
/// at once. Every engine call runs on one serial .utility queue (the handle is not
/// thread-safe); between feeds the rollout is parked and the queue is idle.
final class CounterfactualRunner: @unchecked Sendable {
    private let reviewSide: Bool
    private let handle: OpaquePointer?
    // .utility: this runs while the player plays, so it must never outbid the bot's
    // own move selection for CPU.
    private let queue = DispatchQueue(label: "nardi.counterfactual", qos: .utility)

    // `lock` guards the shell-side state below (read from any thread).
    private let lock = NSLock()
    private var fed = 0
    private var closed = false          // the game is over: no more turns are coming
    private var cancelled = false       // the game was abandoned: stop and discard
    private var done = false
    private var outcome: CounterfactualOutcome? = nil
    private var waiters: [CheckedContinuation<CounterfactualOutcome?, Never>] = []
    private var fraction = 0.0          // rough 0…1, from the engine

    /// Live game: turns are fed as they're played. `modelPath` is vzg0 (the app
    /// bundle's by default); without a model there is no outcome.
    init(reviewSide: Bool,
         modelPath: String? = Bundle.main.path(forResource: "vzg0", ofType: "nardiw")) {
        self.reviewSide = reviewSide
        var h = nardi_create()
        // vzg0 plays both seats in the rollout, so it ranks with the selection net.
        if let hh = h, modelPath.map({ nardi_load_model(hh, $0) != NARDI_OK }) ?? true {
            nardi_destroy(hh)
            h = nil
        }
        handle = h
        if let h {
            queue.async { _ = nardi_cf_start(h, reviewSide ? 1 : 0) }
        } else {
            finish(nil)
        }
    }

    /// Finished game: feed the whole log and let it run.
    convenience init(replaying log: [ReviewTurn], reviewSide: Bool,
                     modelPath: String? = Bundle.main.path(forResource: "vzg0", ofType: "nardiw")) {
        self.init(reviewSide: reviewSide, modelPath: modelPath)
        log.forEach(feed)
        close()
    }

    deinit { if let handle { nardi_destroy(handle) } }

    // MARK: Driving it

    /// Hand the rollout the turn the game just played.
    func feed(_ turn: ReviewTurn) {
        lock.lock()
        guard !closed, !cancelled else { lock.unlock(); return }
        fed += 1
        lock.unlock()
        guard let handle else { return }
        queue.async { [self] in
            _ = nardi_cf_feed(handle, turn.preBoard, turn.preSide ? 1 : 0,
                              Int32(turn.dice.0), Int32(turn.dice.1), turn.postBoard)
            pump(handle)
        }
    }

    /// The game is over — the log is final. The rollout plays out its own tail (its
    /// line usually outlives the real game) and finishes.
    func close() {
        lock.lock()
        guard !closed, !cancelled else { lock.unlock(); return }
        closed = true
        lock.unlock()
        guard let handle else { return }
        queue.async { [self] in
            _ = nardi_cf_close(handle)
            pump(handle)
        }
    }

    /// The game was abandoned mid-play; drop the work. A game that reached `close()`
    /// is left alone: its remaining work is finite and its answer may still be wanted.
    func cancel() {
        lock.lock()
        guard !closed, !cancelled else { lock.unlock(); return }
        cancelled = true
        lock.unlock()
        guard let handle else { return }
        queue.async { [self] in
            _ = nardi_cf_cancel(handle)
            pump(handle)
        }
    }

    /// True if this rollout is the one for `log` — a guard against showing a stale
    /// game's counterfactual (turn counts are fed one-for-one with the review log).
    func covers(turnCount: Int, reviewSide side: Bool) -> Bool {
        lock.lock(); defer { lock.unlock() }
        return side == reviewSide && closed && !cancelled && fed == turnCount
    }

    /// Rough 0…1 completion, for a progress bar.
    var progress: Double {
        lock.lock(); defer { lock.unlock() }
        return done ? 1 : fraction
    }

    /// The result, waiting for the rollout if it's still going.
    func result() async -> CounterfactualOutcome? {
        await withCheckedContinuation { cont in
            lock.lock()
            if done { lock.unlock(); cont.resume(returning: outcome) }
            else { waiters.append(cont); lock.unlock() }
        }
    }

    // MARK: The rollout (queue only)

    /// Step the engine until it parks for the game's next turn or finishes. One
    /// step is one rollout turn, so an abandon lands between steps.
    private func pump(_ handle: OpaquePointer) {
        var step = Int32(NARDI_CF_STEPPED)
        while step == NARDI_CF_STEPPED {
            lock.lock(); let abandon = cancelled; lock.unlock()
            if abandon { _ = nardi_cf_cancel(handle) }
            step = nardi_cf_step(handle)
            var p: Float = 0
            if nardi_cf_progress(handle, &p) == NARDI_OK {
                lock.lock(); fraction = Double(p); lock.unlock()
            }
        }
        guard step == NARDI_CF_DONE || step < 0 else { return }   // parked
        lock.lock(); let already = done; lock.unlock()
        guard !already else { return }
        var o = [Int32](repeating: 0, count: 3)
        let has = step == NARDI_CF_DONE && nardi_cf_result(handle, &o) == 1
        finish(has ? CounterfactualOutcome(reviewedWon: o[0] == 1, mars: o[1] == 1, finished: o[2] == 1) : nil)
    }

    private func finish(_ o: CounterfactualOutcome?) {
        lock.lock()
        outcome = o; done = true
        let pending = waiters; waiters = []
        lock.unlock()
        pending.forEach { $0.resume(returning: o) }
    }
}
