package com.haykg.nardi.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.haykg.nardi.dev.DevLaunch
import com.haykg.nardi.dev.DevPositions
import com.haykg.nardi.dev.DevScreen
import com.haykg.nardi.engine.NardiEngine
import com.haykg.nardi.game.FirstMove
import com.haykg.nardi.game.GameSession
import com.haykg.nardi.game.Opponent
import com.haykg.nardi.history.GameStore
import com.haykg.nardi.tutorial.TutorialContent
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Top-level destinations (a subset of iOS `Route`; more screens come with later tickets). */
enum class Route { HOME, PLAY_SETUP, GAME, SETTINGS, TUTORIAL_CHOOSER, TOUR, HISTORY }

/** The play setup choices (iOS `PlayConfig`, vs Computer). */
data class PlayConfig(val opponent: Opponent = Opponent.MEDIUM, val first: FirstMove = FirstMove.FIRST)

/**
 * App-level state: the route and the one game. Owns the game's [NardiEngine]
 * (closed with the ViewModel) and remembers the last setup choices, as iOS does.
 */
class NardiViewModel(app: Application, launch: DevLaunch) : AndroidViewModel(app) {
    private val engine = NardiEngine()
    private val prefs = app.getSharedPreferences("nardi", Context.MODE_PRIVATE)

    /** Finished games, kept in app-private storage. */
    val history = GameStore(File(app.filesDir, "games.json"))

    val session = GameSession(engine, viewModelScope, modelPath = { name -> modelFile(name) },
        onGameFinished = { game -> onStore { add(game) } })

    /** Store writes are file I/O: off the main thread, one at a time, in call order. */
    private val storeDispatcher = Dispatchers.IO.limitedParallelism(1)
    private fun onStore(change: GameStore.() -> Unit) {
        viewModelScope.launch(storeDispatcher) { history.change() }
    }

    fun openHistory() { _route.value = Route.HISTORY }
    fun deleteGame(id: String) = onStore { delete(id) }
    fun clearHistory() = onStore { clear() }

    private val store = object : KeyValueStore {
        override fun getString(key: String): String? = prefs.getString(key, null)
        override fun putString(key: String, value: String) { prefs.edit().putString(key, value).apply() }
    }
    /** The board theme, applied everywhere and kept across launches. */
    val themes = ThemeSettings(store)

    private val _animationSpeed = MutableStateFlow(AnimationSpeed.fromLabel(store.getString(AnimationSpeed.STORAGE_KEY)))
    val animationSpeed: StateFlow<AnimationSpeed> = _animationSpeed.asStateFlow()
    fun setAnimationSpeed(s: AnimationSpeed) {
        _animationSpeed.value = s
        store.putString(AnimationSpeed.STORAGE_KEY, s.label)
    }

    /** The shared tutorial data (assets/tutorial/tutorial.json, packaged from shared/tutorial). */
    val tutorial: TutorialContent by lazy {
        getApplication<Application>().assets.open(TutorialContent.ASSET).bufferedReader().use {
            TutorialContent.parse(it.readText())
        }
    }

    /** The quick tour plays its own game on its own engine (iOS: a tutorial-local NardiGame). */
    private val tourEngineDelegate = lazy { NardiEngine() }
    private val tourEngine by tourEngineDelegate
    val tourSession by lazy { GameSession(tourEngine, viewModelScope, modelPath = { null }) }

    /** Tour step to open at (dev hook only; players always start at 0). */
    var tourStartStep = 0
        private set

    private val _route = MutableStateFlow(Route.HOME)
    val route: StateFlow<Route> = _route.asStateFlow()

    private val _config = MutableStateFlow(
        PlayConfig(
            opponent = Opponent.entries.firstOrNull { it.name == prefs.getString(KEY_OPPONENT, null) } ?: Opponent.MEDIUM,
            first = FirstMove.entries.firstOrNull { it.name == prefs.getString(KEY_FIRST, null) } ?: FirstMove.FIRST,
        ),
    )
    val config: StateFlow<PlayConfig> = _config.asStateFlow()

    init {
        applyDevLaunch(launch)
    }

    fun openPlaySetup() { session.stop(); _route.value = Route.PLAY_SETUP }
    fun goHome() { session.stop(); stopTour(); _route.value = Route.HOME }
    fun openSettings() { _route.value = Route.SETTINGS }
    fun openTutorialChooser() { _route.value = Route.TUTORIAL_CHOOSER }

    fun openTour() {
        restartTourGame()
        _route.value = Route.TOUR
    }

    /** A fresh tutorial game from the tour position (also after a tutorial game ends). */
    fun restartTourGame() {
        val p = tutorial.quickTour.position
        tourSession.startTutorial(p.board, p.side)
    }

    /** Leave the tour for the play setup ("Start playing"). */
    fun tourStartPlaying() { stopTour(); tourStartStep = 0; _route.value = Route.PLAY_SETUP }

    private fun stopTour() { if (_route.value == Route.TOUR) tourSession.stop() }

    /** Pick a setup option; it sticks across games and restarts. */
    fun setConfig(c: PlayConfig) {
        _config.value = c
        prefs.edit().putString(KEY_OPPONENT, c.opponent.name).putString(KEY_FIRST, c.first.name).apply()
    }

    fun startGame() {
        val c = _config.value
        session.newGame(c.opponent, c.first)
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
        if (l.seedHistory) viewModelScope.launch(storeDispatcher) {
            DevPositions.seedGames(System.currentTimeMillis()).forEach(history::add)
        }
        when (l.screen) {
            DevScreen.HISTORY -> _route.value = Route.HISTORY
            null -> Unit
            DevScreen.PLAY_SETUP -> _route.value = Route.PLAY_SETUP
            DevScreen.SETTINGS -> _route.value = Route.SETTINGS
            DevScreen.TUTORIAL -> _route.value = Route.TUTORIAL_CHOOSER
            DevScreen.TOUR -> { tourStartStep = l.plies; openTour() }
            DevScreen.GAME -> {
                session.newGame(l.opponent ?: _config.value.opponent, l.first ?: _config.value.first)
                _route.value = Route.GAME
            }
            DevScreen.GAME_MID -> {
                _route.value = Route.GAME
                viewModelScope.launch {
                    session.startFromPosition(DevPositions.selfPlayBoard(l.plies), l.opponent ?: Opponent.MEDIUM)
                }
            }
            DevScreen.GAME_END_OIN, DevScreen.GAME_END_MARS -> {
                _route.value = Route.GAME
                session.startFromPosition(DevPositions.oneFromTheEnd(l.screen == DevScreen.GAME_END_MARS),
                    l.opponent ?: Opponent.EASY)
            }
        }
    }

    override fun onCleared() {
        engine.close()
        if (tourEngineDelegate.isInitialized()) tourEngine.close()
    }

    class Factory(private val app: Application, private val launch: DevLaunch) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = NardiViewModel(app, launch) as T
    }

    private companion object {
        const val KEY_OPPONENT = "nardi.opponent"
        const val KEY_FIRST = "nardi.firstMove"
    }
}
