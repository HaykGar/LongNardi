package com.haykg.nardi.review

import com.haykg.nardi.engine.CounterfactualOutcome
import com.haykg.nardi.engine.NardiEngine
import com.haykg.nardi.engine.RecordTurn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The review's "computer in your seat" rollout (`nardi_cf_*`), run DURING the game
 * (iOS `CounterfactualRunner`): it is fed each turn as the game records it and
 * closed when the game ends, so by then its answer is usually ready and Review
 * opens without running the rollout again.
 *
 * It owns one vzg0 engine on a low-priority thread, so it never outbids the bot's
 * own search for CPU. Every engine call runs in order on one coroutine on [scope];
 * between feeds the rollout is parked. The engine is closed once the rollout is
 * done (or abandoned); the outcome stays.
 */
class CounterfactualRunner(
    /** 0 white, 1 black. */
    val reviewSide: Int,
    modelPath: suspend () -> String?,
    scope: CoroutineScope,
    engineFactory: () -> NardiEngine = { NardiEngine(threadPriority = Thread.MIN_PRIORITY) },
) {
    private sealed interface Command {
        class Feed(val turn: RecordTurn) : Command
        data object Close : Command
        data object Cancel : Command
    }

    private val commands = Channel<Command>(Channel.UNLIMITED)
    private val outcome = CompletableDeferred<CounterfactualOutcome?>()
    private val lock = Any()
    private var fed = 0
    private var closed = false
    @Volatile private var cancelled = false

    /** Rough 0..1 completion, for a progress bar. */
    @Volatile var progress = 0f
        private set

    init {
        scope.launch {
            val engine = runCatching { engineFactory() }.getOrNull()
            try {
                val path = modelPath()
                if (engine == null || path == null || !engine.loadModel(path) || !engine.cfStart(reviewSide)) return@launch
                for (c in commands) {
                    when (c) {
                        is Command.Feed -> engine.cfFeed(c.turn)
                        Command.Close -> engine.cfClose()
                        Command.Cancel -> engine.cfCancel()
                    }
                    if (pump(engine)) return@launch
                }
            } finally {
                outcome.complete(null) // no-op once the rollout produced its answer
                progress = 1f
                commands.close()
                if (engine != null) withContext(NonCancellable + Dispatchers.IO) { engine.close() }
            }
        }
    }

    /** Hand the rollout the turn the game just recorded. */
    fun feed(turn: RecordTurn) {
        synchronized(lock) {
            if (closed || cancelled) return
            fed++
        }
        commands.trySend(Command.Feed(turn))
    }

    /** The game is over and its record final: the rollout plays out its own tail and finishes. */
    fun close() {
        synchronized(lock) {
            if (closed || cancelled) return
            closed = true
        }
        commands.trySend(Command.Close)
    }

    /**
     * The game was abandoned: drop the work, there is no outcome. A runner already
     * closed is left alone, since its answer may still be wanted.
     */
    fun cancel() {
        synchronized(lock) {
            if (closed || cancelled) return
            cancelled = true
        }
        commands.trySend(Command.Cancel)
    }

    /**
     * True if this is the finished rollout of a game of [turnCount] recorded turns
     * reviewed for [side]: a guard against showing another game's answer.
     */
    fun covers(turnCount: Int, side: Int): Boolean = synchronized(lock) {
        side == reviewSide && closed && !cancelled && fed == turnCount
    }

    /** The outcome, waiting for the rollout if it is still going; null when there is none. */
    suspend fun result(): CounterfactualOutcome? = outcome.await()

    /** Step until the rollout parks for the next turn (false) or finishes (true). */
    private suspend fun pump(engine: NardiEngine): Boolean {
        var step = NardiEngine.CF_STEPPED
        while (step == NardiEngine.CF_STEPPED) {
            if (cancelled) engine.cfCancel()
            step = engine.cfStep()
            progress = runCatching { engine.cfProgress() }.getOrDefault(progress)
        }
        if (step == NardiEngine.CF_NEEDS_TURN) return false
        outcome.complete(if (step == NardiEngine.CF_DONE) engine.cfResult() else null)
        return true
    }
}
