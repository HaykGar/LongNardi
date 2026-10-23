package com.haykg.nardi.game

import com.haykg.nardi.engine.NardiEngine

/** The bot's answer to a single (oin) resignation offer; mars offers are always accepted. */
interface ResignJudge : AutoCloseable {
    /**
     * True if the bot accepts an oin resignation on [board]. [turnComplete]: the
     * human has finished their move and only Confirm is left, so it is in effect
     * the bot's turn.
     */
    suspend fun botAccepts(board: IntArray, botWhite: Boolean, turnComplete: Boolean): Boolean
}

/**
 * iOS `botAcceptsResign`: the bot accepts an oin unless it is comfortably ahead,
 * that is max(vzg0, res2) static eval < 0.5 from its own side. The evals come from
 * the engine (each net on its own scratch [NardiEngine], loaded on first use, so
 * the game's engine is never touched). With no net available it accepts.
 */
class BotResignJudge(private val modelPath: suspend (String) -> String?) : ResignJudge {
    private val engines = mutableMapOf<String, NardiEngine?>()

    private suspend fun engineFor(model: String): NardiEngine? = engines.getOrPut(model) {
        val path = modelPath(model) ?: return@getOrPut null
        val e = NardiEngine()
        if (e.loadModel(path)) e else { e.close(); null }
    }

    override suspend fun botAccepts(board: IntArray, botWhite: Boolean, turnComplete: Boolean): Boolean {
        val botSide = if (botWhite) 0 else 1
        val values = MODELS.mapNotNull { name ->
            val e = engineFor(name) ?: return@mapNotNull null
            // Mid-turn the human is to move: score their side and negate. Once their
            // turn is complete it is in effect the bot to move: score its side.
            val side = if (turnComplete) botSide else 1 - botSide
            if (!e.setPosition(board, side)) return@mapNotNull null
            val v = e.evaluatePosition()
            if (turnComplete) v else -v
        }
        return (values.maxOrNull() ?: Float.NEGATIVE_INFINITY) < ACCEPT_BELOW
    }

    override fun close() {
        engines.values.forEach { it?.close() }
        engines.clear()
    }

    private companion object {
        val MODELS = listOf("vzg0", "res2")
        const val ACCEPT_BELOW = 0.5f
    }
}
