package com.haykg.nardi.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.haykg.nardi.dev.DevLaunch
import com.haykg.nardi.dev.DevPositions
import com.haykg.nardi.dev.DevScreen
import com.haykg.nardi.engine.NardiEngine
import com.haykg.nardi.game.FirstMove
import com.haykg.nardi.game.GameMode
import com.haykg.nardi.game.GameSession
import com.haykg.nardi.game.GameSnapshot
import com.haykg.nardi.game.Opponent
import com.haykg.nardi.game.Phase
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Top-level destinations (a subset of iOS `Route`; more screens come with later tickets). */
enum class Route { HOME, PLAY_SETUP, GAME }

/** The play setup choices (iOS `PlayConfig`). */
data class PlayConfig(
    val opponent: Opponent = Opponent.MEDIUM,
    val first: FirstMove = FirstMove.FIRST,
    val mode: GameMode = GameMode.VS_COMPUTER,
)

/**
 * App-level state: the route and the one game. Owns the game's [NardiEngine]
 * (closed with the ViewModel) and remembers the last setup choices, as iOS does.
 *
 * The route and the game in progress ([GameSession.snapshot]) are kept in [saved]
 * (saved instance state), so after the system kills the backgrounded process the
 * app comes back on the same screen with the game restored. Rotation and plain
 * backgrounding keep this ViewModel, and so the live game, as they are.
 */
class NardiViewModel(app: Application, launch: DevLaunch, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val engine = NardiEngine()
    private val prefs = app.getSharedPreferences("nardi", Context.MODE_PRIVATE)

    val session = GameSession(engine, viewModelScope, modelPath = { name -> modelFile(name) })

    private val _route = MutableStateFlow(Route.HOME)
    val route: StateFlow<Route> = _route.asStateFlow()

    /** The back gesture asked to leave a game in progress: confirm first. */
    private val _abandonPrompt = MutableStateFlow(false)
    val abandonPrompt: StateFlow<Boolean> = _abandonPrompt.asStateFlow()

    private val _config = MutableStateFlow(
        PlayConfig(
            opponent = Opponent.entries.firstOrNull { it.name == prefs.getString(KEY_OPPONENT, null) } ?: Opponent.MEDIUM,
            first = FirstMove.entries.firstOrNull { it.name == prefs.getString(KEY_FIRST, null) } ?: FirstMove.FIRST,
            mode = GameMode.entries.firstOrNull { it.name == saved.get<String>(KEY_MODE) } ?: GameMode.VS_COMPUTER,
        ),
    )
    val config: StateFlow<PlayConfig> = _config.asStateFlow()

    init {
        // Saved state wins over a dev hook: the relaunch intent after process death still carries the hook.
        if (saved.contains(KEY_ROUTE)) restoreSaved() else applyDevLaunch(launch)
        viewModelScope.launch { session.snapshot.collect { saved[KEY_GAME] = it?.encode() } }
        viewModelScope.launch { _route.collect { saved[KEY_ROUTE] = it.name } }
    }

    /** After process death: the same screen, and the game in progress if there was one. */
    private fun restoreSaved() {
        val route = Route.entries.firstOrNull { it.name == saved.get<String>(KEY_ROUTE) } ?: return
        if (route != Route.GAME) { _route.value = route; return }
        val game = GameSnapshot.decode(saved.get<String>(KEY_GAME)) ?: return // a finished game: back home
        session.restore(game)
        _route.value = Route.GAME
    }

    fun openPlaySetup() { leaveGame(); _route.value = Route.PLAY_SETUP }
    fun goHome() { leaveGame(); _route.value = Route.HOME }

    private fun leaveGame() {
        _abandonPrompt.value = false
        session.stop()
    }

    /**
     * The system back gesture: setup goes home; a game in progress asks first
     * (back again keeps playing); a finished game goes home. Returns false on the
     * home screen, so the system handles it (leaves the app).
     */
    fun back(): Boolean {
        when (_route.value) {
            Route.HOME -> return false
            Route.PLAY_SETUP -> goHome()
            Route.GAME -> when {
                _abandonPrompt.value -> _abandonPrompt.value = false
                gameInProgress() -> _abandonPrompt.value = true
                else -> goHome()
            }
        }
        return true
    }

    fun keepPlaying() { _abandonPrompt.value = false }

    private fun gameInProgress(): Boolean = when (session.state.value.phase) {
        Phase.BotThinking, Phase.AwaitingHuman -> true
        else -> false
    }

    /** Pick a setup option; opponent and first move stick across games and restarts. */
    fun setConfig(c: PlayConfig) {
        _config.value = c
        saved[KEY_MODE] = c.mode.name
        prefs.edit().putString(KEY_OPPONENT, c.opponent.name).putString(KEY_FIRST, c.first.name).apply()
    }

    fun startGame() {
        val c = _config.value
        session.newGame(c.opponent, c.first, c.mode)
        _route.value = Route.GAME
    }

    /** The model's .nardiw, copied out of the APK assets once (the engine reads a file path). */
    private suspend fun modelFile(name: String): String? = withContext(Dispatchers.IO) {
        val app = getApplication<Application>()
        val out = File(app.filesDir, "models/$name.nardiw")
        runCatching {
            app.assets.open("models/$name.nardiw").use { input ->
                val bytes = input.readBytes()
                if (!out.exists() || out.length() != bytes.size.toLong()) {
                    out.parentFile?.mkdirs()
                    val tmp = File(out.path + ".tmp")
                    tmp.writeBytes(bytes)
                    tmp.renameTo(out)
                }
            }
            out.path
        }.getOrNull()
    }

    private fun applyDevLaunch(l: DevLaunch) {
        val mode = l.mode ?: GameMode.VS_COMPUTER
        when (l.screen) {
            null -> Unit
            DevScreen.PLAY_SETUP -> _route.value = Route.PLAY_SETUP
            DevScreen.GAME -> {
                session.newGame(l.opponent ?: _config.value.opponent, l.first ?: _config.value.first, mode)
                _route.value = Route.GAME
            }
            DevScreen.GAME_MID -> {
                _route.value = Route.GAME
                viewModelScope.launch {
                    session.startFromPosition(DevPositions.selfPlayBoard(l.plies), l.opponent ?: Opponent.MEDIUM, mode)
                }
            }
            DevScreen.GAME_END_OIN, DevScreen.GAME_END_MARS -> {
                _route.value = Route.GAME
                session.startFromPosition(DevPositions.oneFromTheEnd(l.screen == DevScreen.GAME_END_MARS),
                    l.opponent ?: Opponent.EASY, mode)
            }
        }
    }

    override fun onCleared() {
        session.close()
        engine.close()
    }

    private companion object {
        const val KEY_OPPONENT = "nardi.opponent"
        const val KEY_FIRST = "nardi.firstMove"
        const val KEY_MODE = "nardi.mode"
        const val KEY_ROUTE = "nardi.route"
        const val KEY_GAME = "nardi.game"
    }
}
