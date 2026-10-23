package com.haykg.nardi.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.haykg.nardi.dev.DevLaunch
import com.haykg.nardi.engine.NardiEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Everything the start screen draws, all read from the engine. */
data class StartBoardState(
    val board: IntArray? = null,
    val sideToMove: Int = 0,
    val pips: IntArray = intArrayOf(0, 0),
    val dice: IntArray? = null,
    val optionCount: Int = 0,
    val startMask: Int = 0,
    val flipped: Boolean = false,
    val error: String? = null,
)

/**
 * Tracer screen model: owns one [NardiEngine], reads the starting position from
 * it and (via the `--dice` dev hook) rolls on it. No game logic here; the values
 * shown are the engine's.
 */
class StartBoardViewModel(private val launch: DevLaunch) : ViewModel() {
    private val engine = NardiEngine()
    private val _state = MutableStateFlow(StartBoardState(flipped = launch.flipped))
    val state: StateFlow<StartBoardState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            try {
                engine.reset()
                var board = engine.board()
                var side = engine.currentPlayer()
                var dice: IntArray? = null
                var options = 0
                var mask = 0
                launch.dice?.let { (d1, d2) ->
                    engine.setPosition(board, side)
                    options = engine.setDice(d1, d2)
                    dice = engine.dice()
                    mask = engine.startsMask(0) or engine.startsMask(1)
                    board = engine.board()
                    side = engine.currentPlayer()
                }
                _state.value = _state.value.copy(
                    board = board, sideToMove = side, pips = engine.pipCounts(),
                    dice = dice, optionCount = options, startMask = mask,
                )
            } catch (e: Exception) {
                _state.value = _state.value.copy(error = e.message ?: e.toString())
            }
        }
    }

    override fun onCleared() {
        engine.close()
    }

    class Factory(private val launch: DevLaunch) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = StartBoardViewModel(launch) as T
    }
}
