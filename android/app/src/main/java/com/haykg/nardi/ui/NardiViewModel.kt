package com.haykg.nardi.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.haykg.nardi.analyzer.AnalyzerSession
import com.haykg.nardi.analyzer.PositionEditor
import com.haykg.nardi.analyzer.ReviewOpening
import com.haykg.nardi.dev.DevHooks
import com.haykg.nardi.dev.DevHost
import com.haykg.nardi.dev.DevLaunch
import com.haykg.nardi.engine.NardiEngine
import com.haykg.nardi.game.FirstMove
import com.haykg.nardi.game.GameMode
import com.haykg.nardi.game.GameSession
import com.haykg.nardi.game.GameSnapshot
import com.haykg.nardi.game.Opponent
import com.haykg.nardi.game.Phase
import com.haykg.nardi.history.GameStore
import com.haykg.nardi.history.SavedGame
import com.haykg.nardi.review.CounterfactualRunner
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
import com.haykg.nardi.util.ensureContents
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

    /** Finished games, kept in app-private storage; loaded in the background at launch (see init). */
    val history = GameStore(File(app.filesDir, "games.json"))

    val session: GameSession = GameSession(engine, viewModelScope, modelPath = { name -> modelFile(name) },
        onGameFinished = { game ->
            _lastFinished.value = game
            finishedCounterfactual = game.id to liveCounterfactual()
            onStore { add(game) }
            uploader.submitInBackground(game) // consent is checked now, at the end of the game
        },
        counterfactual = { side -> CounterfactualRunner(side, { modelFile("vzg0") }, viewModelScope) })

    private fun liveCounterfactual(): CounterfactualRunner? = session.liveCounterfactual

    /**
     * The just-finished game's id and the counterfactual it ran while being played,
     * which its review takes instead of running the rollout again.
     */
    private var finishedCounterfactual: Pair<String, CounterfactualRunner?>? = null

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
        val pending = finishedCounterfactual?.takeIf { it.first == game.id }?.second
        GameReviewer.compute(game, ReviewModels(vzg0, res2), pending, progress)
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

    /** Show pip counts on the board (iOS `PipDisplay`, same key). */
    val showPips = BoolSetting(store, KEY_SHOW_PIPS)
    /** Pass & play: the board turns to whoever is on move (iOS `BoardFlip`, same key). */
    val autoFlip = BoolSetting(store, KEY_AUTO_FLIP)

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
            opponent = Opponent.named(prefs.getString(KEY_OPPONENT, null)) ?: Opponent.MEDIUM,
            first = FirstMove.entries.firstOrNull { it.name == prefs.getString(KEY_FIRST, null) } ?: FirstMove.FIRST,
            mode = GameMode.entries.firstOrNull { it.name == saved.get<String>(KEY_MODE) } ?: GameMode.VS_COMPUTER,
        ),
    )
    val config: StateFlow<PlayConfig> = _config.asStateFlow()

    init {
        // The history is one file that grows with every game (cached reviews included): read it
        // off the main thread, first in line on the store dispatcher, so later writes see it.
        viewModelScope.launch(storeDispatcher) { history.load() }
        // Saved state wins over a dev hook: the relaunch intent after process death still carries the hook.
        if (saved.contains(KEY_ROUTE)) restoreSaved() else {
            if (launch.resetConsent) consent.resetNotice()
            // First launch: the sharing notice, once. A dev hook still wins over it.
            if (consent.noticePending.value) _route.value = Route.CONSENT
            DevHooks.apply(launch, devHost())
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
        viewModelScope.launch { autoFlip.value.collect { session.autoFlip = it } }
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
            // The reviewed game comes from the history, once it has loaded.
            Route.REVIEW -> afterHistoryLoads {
                val id = saved.get<String>(KEY_REVIEW)
                history.games.value.firstOrNull { it.id == id }?.let(::openReview)
            }
            // The analysis itself isn't kept: back to the review it came from, or to the editor.
            Route.ANALYZER -> afterHistoryLoads {
                val id = saved.get<String>(KEY_REVIEW)
                val game = history.games.value.firstOrNull { it.id == id }
                if (saved.get<String>(KEY_ANALYZER_RETURN) == Route.REVIEW.name && game != null) openReview(game)
                else openAnalyzer()
            }
            else -> _route.value = Route.entries.first { it.name == saved.get<String>(KEY_ROUTE) }
        }
    }

    /** Run [block] on the main thread once [history] has been read (at once if it has). */
    private fun afterHistoryLoads(block: () -> Unit) {
        if (history.loaded.value) block()
        else viewModelScope.launch { history.loaded.first { it }; block() }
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

    /**
     * The model's .nardiw, copied out of the APK assets (the engine reads a file
     * path) and refreshed whenever the packaged bytes differ (a retrained net of the
     * same size included). Concurrent callers each write their own temp file.
     */
    private suspend fun modelFile(name: String): String? = withContext(Dispatchers.IO) {
        val app = getApplication<Application>()
        val out = File(app.filesDir, "models/$name.nardiw")
        runCatching {
            out.ensureContents(app.assets.open("models/$name.nardiw").use { it.readBytes() })
            out.path
        }.getOrNull()
    }

    /** What the debug-only dev launch hooks may drive (release builds ignore them). */
    private fun devHost(): DevHost = object : DevHost {
        override val scope get() = viewModelScope
        override val storeDispatcher get() = this@NardiViewModel.storeDispatcher
        override val history get() = this@NardiViewModel.history
        override val review get() = this@NardiViewModel.review
        override val session get() = this@NardiViewModel.session
        override val config get() = _config.value
        override fun go(route: Route) { _route.value = route }
        override fun openReview(game: SavedGame) = this@NardiViewModel.openReview(game)
        override fun openReviewInAnalyzer(index: Int) = this@NardiViewModel.openReviewInAnalyzer(index)
        override fun setReviewStart(index: Int) { reviewStartIndex = index }
        override fun edit(change: PositionEditor.() -> PositionEditor) = this@NardiViewModel.edit(change)
        override fun openAnalyzer() = this@NardiViewModel.openAnalyzer()
        override fun startAnalysis(dice: IntArray?) = this@NardiViewModel.startAnalysis(dice)
        override fun openTour(step: Int) { tourStartStep = step; this@NardiViewModel.openTour() }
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
        const val KEY_SHOW_PIPS = "nardi.showPipCounts"
        const val KEY_AUTO_FLIP = "nardi.autoFlip"
    }
}
