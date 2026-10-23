package com.haykg.nardi.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.haykg.nardi.analyzer.AnalyzerSession
import com.haykg.nardi.analyzer.PositionEditor
import com.haykg.nardi.analyzer.ReviewOpening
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
import com.haykg.nardi.history.GameStore
import com.haykg.nardi.history.SavedGame
import com.haykg.nardi.review.GameReviewer
import com.haykg.nardi.review.ReviewModels
import com.haykg.nardi.review.ReviewSession
import com.haykg.nardi.review.ReviewState
import com.haykg.nardi.tutorial.TutorialContent
import com.haykg.nardi.upload.GameUploader
import com.haykg.nardi.upload.NetworkWatcher
import com.haykg.nardi.upload.SharingConsent
import com.haykg.nardi.upload.SupabaseConfig
import com.haykg.nardi.upload.SupabaseTransport
import com.haykg.nardi.BuildConfig
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Top-level destinations (a subset of iOS `Route`; more screens come with later tickets). */
enum class Route { CONSENT, HOME, PLAY_SETUP, GAME, SETTINGS, TUTORIAL_CHOOSER, TOUR, HISTORY, REVIEW, ANALYZER }

/** What the analyzer screen shows: the position editor, or the analysis of a position. */
enum class AnalyzerPhase { EDITING, ANALYZING }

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

    /** Store writes are file I/O: off the main thread, one at a time, in call order. */
    private val storeDispatcher = Dispatchers.IO.limitedParallelism(1)

    /** Finished games, kept in app-private storage. */
    val history = GameStore(File(app.filesDir, "games.json"))

    val session = GameSession(engine, viewModelScope, modelPath = { name -> modelFile(name) },
        onGameFinished = { game ->
            _lastFinished.value = game
            onStore { add(game) }
            uploader.submitInBackground(game) // consent is checked now, at the end of the game
        })

    private fun onStore(change: GameStore.() -> Unit) {
        viewModelScope.launch(storeDispatcher) { history.change() }
    }

    fun openHistory() { _route.value = Route.HISTORY }

    /** The game that just ended and was saved: the game-over panel's Review opens it. */
    private val _lastFinished = MutableStateFlow<SavedGame?>(null)
    val lastFinished: StateFlow<SavedGame?> = _lastFinished.asStateFlow()

    /**
     * The open review. Computed on its own engines (vzg0 + res2) and cached on the
     * saved game; leaving the screen cancels a computation in flight.
     */
    val review = ReviewSession(history, viewModelScope, storeDispatcher) { game, progress ->
        val vzg0 = modelFile("vzg0") ?: error("vzg0 model missing")
        val res2 = modelFile("res2") ?: error("res2 model missing")
        GameReviewer.compute(game, ReviewModels(vzg0, res2), progress)
    }
    /** Where Done on the review goes back to. */
    private var reviewReturn = Route.HISTORY

    /** Scrubber position to open at (dev hook `--review-at` only). */
    var reviewStartIndex = 0
        private set

    /**
     * The review's scrubber position. Kept here, not in the screen, so a trip to the
     * analyzer ("Open in Analyzer") and back returns to the same position.
     */
    private val _reviewIndex = MutableStateFlow(0)
    val reviewIndex: StateFlow<Int> = _reviewIndex.asStateFlow()
    fun setReviewIndex(i: Int) { _reviewIndex.value = i }

    /** Open [game]'s review (its stored copy, which may hold a cached review). */
    fun openReview(game: SavedGame) {
        val stored = history.games.value.firstOrNull { it.id == game.id } ?: game
        if (_route.value != Route.REVIEW) reviewReturn = if (_route.value == Route.GAME) Route.GAME else Route.HISTORY
        saved[KEY_REVIEW] = stored.id
        _reviewIndex.value = reviewStartIndex
        review.open(stored)
        _route.value = Route.REVIEW
    }

    fun closeReview() {
        review.close()
        reviewStartIndex = 0
        _route.value = reviewReturn
    }

    // Analyzer: its own two engines (the line, and res2 for the displayed eval), made on first use.

    private val analyzerEngines = lazy { NardiEngine() to NardiEngine() }
    val analyzer: AnalyzerSession by lazy {
        AnalyzerSession(analyzerEngines.value.first, analyzerEngines.value.second, viewModelScope,
            modelPath = { name -> modelFile(name) }).also { it.pacing = it.pacing.copy(flightMs = _animationSpeed.value.flightMs) }
    }

    private val _editor = MutableStateFlow(PositionEditor())
    /** The analyzer's position editor (kept while the app runs, as on iOS). */
    val editor: StateFlow<PositionEditor> = _editor.asStateFlow()
    fun edit(change: PositionEditor.() -> PositionEditor) { _editor.value = _editor.value.change() }

    private val _analyzerPhase = MutableStateFlow(AnalyzerPhase.EDITING)
    val analyzerPhase: StateFlow<AnalyzerPhase> = _analyzerPhase.asStateFlow()
    private val _editorFromAnalysis = MutableStateFlow(false)
    /** The editor was opened with Edit from an analysis: its Back returns to that analysis. */
    val editorFromAnalysis: StateFlow<Boolean> = _editorFromAnalysis.asStateFlow()
    /** Where closing the analyzer goes: Home, or the review it was opened from. */
    private var analyzerReturn = Route.HOME

    /** Home's Analyze: the position editor. */
    fun openAnalyzer() {
        analyzerReturn = Route.HOME
        saved[KEY_ANALYZER_RETURN] = analyzerReturn.name
        _editorFromAnalysis.value = false
        _analyzerPhase.value = AnalyzerPhase.EDITING
        _route.value = Route.ANALYZER
    }

    /** Analyze the editor's position (only a valid one); [dice]: the first roll (dev hooks). */
    fun startAnalysis(dice: IntArray? = null) {
        val e = _editor.value
        if (e.validationError != null) return
        analyzer.start(e.board, e.sideToMove, dice)
        _analyzerPhase.value = AnalyzerPhase.ANALYZING
        _route.value = Route.ANALYZER
    }

    /** The analysis's Edit: back to the editor, whose Back resumes analysis. */
    fun editPosition() {
        analyzer.stop()
        _editorFromAnalysis.value = true
        _analyzerPhase.value = AnalyzerPhase.EDITING
    }

    /**
     * "Open in Analyzer" from the review at scrubber position [index]: the position
     * before that move, the eval pinned to the reviewed side, the game's dice on.
     * The review stays open behind it.
     */
    fun openReviewInAnalyzer(index: Int) {
        val r = (review.state.value as? ReviewState.Ready)?.review ?: return
        val o = ReviewOpening.of(r, index)
        _reviewIndex.value = index
        analyzerReturn = Route.REVIEW
        saved[KEY_ANALYZER_RETURN] = analyzerReturn.name
        analyzer.openForReview(o.board, o.side, o.anchor, o.gameDice, o.gameBoards)
        _analyzerPhase.value = AnalyzerPhase.ANALYZING
        _route.value = Route.ANALYZER
    }

    /** Close the analyzer: back to Home, or to the review it came from (same position). */
    fun closeAnalyzer() {
        analyzer.stop()
        _route.value = analyzerReturn
    }
    fun deleteGame(id: String) = onStore { delete(id) }
    fun clearHistory() = onStore { clear() }

    private val store = object : KeyValueStore {
        override fun getString(key: String): String? = prefs.getString(key, null)
        override fun putString(key: String, value: String) { prefs.edit().putString(key, value).apply() }
    }
    /** The board theme, applied everywhere and kept across launches. */
    val themes = ThemeSettings(store)

    /** The one-time sharing notice and the "Share anonymous game data" setting. */
    val consent = SharingConsent(store)

    /**
     * Uploads finished games (queue in app-private storage). No credentials in
     * the build means no transport: games are queued and never sent.
     */
    private val uploader: GameUploader by lazy {
        val config = SupabaseConfig.of(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_ANON_KEY)
        GameUploader(
            directory = File(app.filesDir, "GameUploads"),
            transport = config?.let { SupabaseTransport(it, store) },
            appVersion = BuildConfig.VERSION_NAME,
            build = BuildConfig.VERSION_CODE.toString(),
            sendPlatform = BuildConfig.SUPABASE_SEND_PLATFORM,
            sharingEnabled = { consent.uploadAllowed },
        )
    }
    private val network = NetworkWatcher(app) { uploader.retryInBackground() }

    fun setSharing(on: Boolean) = consent.setSharing(on)

    fun acknowledgeConsent() {
        consent.acknowledgeNotice()
        _route.value = Route.HOME
    }

    private val _animationSpeed = MutableStateFlow(AnimationSpeed.fromLabel(store.getString(AnimationSpeed.STORAGE_KEY)))
    val animationSpeed: StateFlow<AnimationSpeed> = _animationSpeed.asStateFlow()
    fun setAnimationSpeed(s: AnimationSpeed) {
        _animationSpeed.value = s
        store.putString(AnimationSpeed.STORAGE_KEY, s.label)
        if (tourEngineDelegate.isInitialized()) tourSession.pacing = tourSession.pacing.copy(flightMs = s.flightMs)
        if (analyzerEngines.isInitialized()) analyzer.pacing = analyzer.pacing.copy(flightMs = s.flightMs)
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
        if (saved.contains(KEY_ROUTE)) restoreSaved() else {
            if (launch.resetConsent) consent.resetNotice()
            // First launch: the sharing notice, once. A dev hook still wins over it.
            if (consent.noticePending.value) _route.value = Route.CONSENT
            applyDevLaunch(launch)
        }
        // Pending games: once now (launch) and whenever the network comes back.
        uploader.retryInBackground()
        network.start()
        viewModelScope.launch { session.snapshot.collect { saved[KEY_GAME] = it?.encode() } }
        viewModelScope.launch { _route.collect { saved[KEY_ROUTE] = it.name } }
        // Move animation follows the animation speed setting (the tour session picks it up when it starts).
        viewModelScope.launch {
            animationSpeed.collect { speed -> session.pacing = session.pacing.copy(flightMs = speed.flightMs) }
        }
    }

    /**
     * After process death: the same screen, and the game in progress if there was
     * one. The tour is not kept: it starts over.
     */
    private fun restoreSaved() {
        when (Route.entries.firstOrNull { it.name == saved.get<String>(KEY_ROUTE) }) {
            null, Route.HOME -> Unit
            Route.GAME -> {
                val game = GameSnapshot.decode(saved.get<String>(KEY_GAME)) ?: return // a finished game: back home
                session.restore(game)
                _route.value = Route.GAME
            }
            Route.TOUR -> openTour()
            Route.REVIEW -> {
                val id = saved.get<String>(KEY_REVIEW)
                history.games.value.firstOrNull { it.id == id }?.let(::openReview)
            }
            // The analysis itself isn't kept: back to the review it came from, or to the editor.
            Route.ANALYZER -> {
                val id = saved.get<String>(KEY_REVIEW)
                val game = history.games.value.firstOrNull { it.id == id }
                if (saved.get<String>(KEY_ANALYZER_RETURN) == Route.REVIEW.name && game != null) openReview(game)
                else openAnalyzer()
            }
            else -> _route.value = Route.entries.first { it.name == saved.get<String>(KEY_ROUTE) }
        }
    }

    fun openSettings() { _route.value = Route.SETTINGS }
    fun openTutorialChooser() { _route.value = Route.TUTORIAL_CHOOSER }

    fun openTour() {
        restartTourGame()
        _route.value = Route.TOUR
    }

    /** A fresh tutorial game from the tour position (also after a tutorial game ends). */
    fun restartTourGame() {
        val p = tutorial.quickTour.position
        tourSession.pacing = tourSession.pacing.copy(flightMs = _animationSpeed.value.flightMs)
        tourSession.startTutorial(p.board, p.side)
    }

    /** Leave the tour for the play setup ("Start playing"). */
    fun tourStartPlaying() { stopTour(); tourStartStep = 0; _route.value = Route.PLAY_SETUP }

    private fun stopTour() { if (_route.value == Route.TOUR) tourSession.stop() }

    fun openPlaySetup() { leaveGame(); _route.value = Route.PLAY_SETUP }
    fun goHome() { leaveGame(); stopTour(); _route.value = Route.HOME }

    private fun leaveGame() {
        _abandonPrompt.value = false
        _lastFinished.value = null
        session.stop()
    }

    /**
     * The system back gesture: setup goes home; a game in progress asks first
     * (back again keeps playing); a finished game goes home. Returns false on the
     * home screen, so the system handles it (leaves the app).
     */
    fun back(): Boolean {
        when (_route.value) {
            Route.HOME, Route.CONSENT -> return false
            Route.PLAY_SETUP, Route.SETTINGS, Route.TUTORIAL_CHOOSER, Route.TOUR, Route.HISTORY -> goHome()
            Route.REVIEW -> closeReview()
            Route.ANALYZER ->
                if (_analyzerPhase.value == AnalyzerPhase.EDITING && _editorFromAnalysis.value) startAnalysis()
                else closeAnalyzer()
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
        _lastFinished.value = null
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
        // Seeding suspends (self-play), so a review hook opens from the same coroutine, after it.
        val reviewHook = l.screen == DevScreen.REVIEW || l.screen == DevScreen.REVIEW_ANALYZER
        if (l.seedHistory || reviewHook) viewModelScope.launch(storeDispatcher) {
            if (l.seedHistory) DevPositions.seedGames(System.currentTimeMillis()).forEach(history::add)
            if (reviewHook) {
                val newest = history.games.value.firstOrNull()
                withContext(Dispatchers.Main) { if (newest != null) openReview(newest) else _route.value = Route.HISTORY }
                if (newest != null && l.screen == DevScreen.REVIEW_ANALYZER) {
                    review.state.first { it is ReviewState.Ready }
                    withContext(Dispatchers.Main) { openReviewInAnalyzer(l.plies) }
                }
            }
        }
        val mode = l.mode ?: GameMode.VS_COMPUTER
        when (l.screen) {
            DevScreen.HISTORY -> _route.value = Route.HISTORY
            DevScreen.REVIEW, DevScreen.REVIEW_ANALYZER -> reviewStartIndex = l.plies // opened above, after any seeding
            DevScreen.ANALYZER -> { edit { standardStart() }; openAnalyzer() }
            DevScreen.ANALYZER_RUN -> { edit { standardStart() }; openAnalyzer(); startAnalysis() }
            DevScreen.ANALYZER_POS -> {
                edit { copy(board = l.board!!.toIntArray(), sideToMove = l.side) }
                openAnalyzer()
                startAnalysis(l.dice!!.toIntArray())
            }
            DevScreen.ANALYZER_MID -> {
                openAnalyzer()
                viewModelScope.launch {
                    val board = DevPositions.selfPlayBoard(l.plies)
                    edit { copy(board = board, sideToMove = 0) }
                    startAnalysis(intArrayOf(6, 3))
                }
            }
            null -> Unit
            DevScreen.PLAY_SETUP -> _route.value = Route.PLAY_SETUP
            DevScreen.SETTINGS -> _route.value = Route.SETTINGS
            DevScreen.TUTORIAL -> _route.value = Route.TUTORIAL_CHOOSER
            DevScreen.TOUR -> { tourStartStep = l.plies; openTour() }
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
        review.close()
        network.stop()
        session.close()
        engine.close()
        if (tourEngineDelegate.isInitialized()) {
            tourSession.close()
            tourEngine.close()
        }
        if (analyzerEngines.isInitialized()) {
            analyzer.stop()
            analyzerEngines.value.first.close()
            analyzerEngines.value.second.close()
        }
    }

    private companion object {
        const val KEY_OPPONENT = "nardi.opponent"
        const val KEY_FIRST = "nardi.firstMove"
        const val KEY_MODE = "nardi.mode"
        const val KEY_ROUTE = "nardi.route"
        const val KEY_GAME = "nardi.game"
        const val KEY_REVIEW = "nardi.review"
        const val KEY_ANALYZER_RETURN = "nardi.analyzerReturn"
    }
}
