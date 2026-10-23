package com.haykg.nardi

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.haykg.nardi.dev.DevHooks
import com.haykg.nardi.ui.AnalyzerScreen
import com.haykg.nardi.ui.ConsentNoticeScreen
import com.haykg.nardi.ui.GameScreen
import com.haykg.nardi.ui.HistoryScreen
import com.haykg.nardi.ui.HomeScreen
import com.haykg.nardi.ui.LocalBoardTheme
import com.haykg.nardi.ui.SettingsScreen
import com.haykg.nardi.ui.TourScreen
import com.haykg.nardi.ui.TutorialChooserScreen
import com.haykg.nardi.ui.NardiViewModel
import com.haykg.nardi.ui.PlaySettings
import com.haykg.nardi.ui.PlaySetupScreen
import com.haykg.nardi.ui.ReviewScreen
import com.haykg.nardi.ui.Route

class MainActivity : ComponentActivity() {
    private val viewModel: NardiViewModel by viewModels {
        viewModelFactory {
            initializer { NardiViewModel(application, DevHooks.fromIntent(intent), createSavedStateHandle()) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Full-screen landscape like iOS (no status bar); a swipe from the edge shows the bars.
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        val version = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · engine ${BuildConfig.ENGINE_VERSION}"
        setContent {
            val route by viewModel.route.collectAsStateWithLifecycle()
            val theme by viewModel.themes.theme.collectAsStateWithLifecycle()
            val sharing by viewModel.consent.sharing.collectAsStateWithLifecycle()
            val speed by viewModel.animationSpeed.collectAsStateWithLifecycle()
            val showPips by viewModel.showPips.value.collectAsStateWithLifecycle()
            val autoFlip by viewModel.autoFlip.value.collectAsStateWithLifecycle()
            // Back leaves a screen; mid-game it asks first. On Home the system handles it.
            BackHandler(enabled = route != Route.HOME && route != Route.CONSENT) { viewModel.back() }
            CompositionLocalProvider(LocalBoardTheme provides theme) {
                when (route) {
                    Route.HISTORY -> {
                        val games by viewModel.history.games.collectAsStateWithLifecycle()
                        HistoryScreen(games, onDelete = viewModel::deleteGame, onClearAll = viewModel::clearHistory,
                            onBack = viewModel::goHome, onReview = viewModel::openReview)
                    }
                    Route.REVIEW -> {
                        val review by viewModel.review.state.collectAsStateWithLifecycle()
                        val index by viewModel.reviewIndex.collectAsStateWithLifecycle()
                        ReviewScreen(review, index, onIndex = viewModel::setReviewIndex, onDone = viewModel::closeReview,
                            onAnalyze = viewModel::openReviewInAnalyzer)
                    }
                    Route.ANALYZER -> {
                        val phase by viewModel.analyzerPhase.collectAsStateWithLifecycle()
                        val editor by viewModel.editor.collectAsStateWithLifecycle()
                        val fromAnalysis by viewModel.editorFromAnalysis.collectAsStateWithLifecycle()
                        AnalyzerScreen(phase, editor, fromAnalysis, viewModel.analyzer, onEdit = viewModel::edit,
                            onAnalyze = { viewModel.startAnalysis() }, onEditPosition = viewModel::editPosition,
                            onClose = viewModel::closeAnalyzer)
                    }
                    Route.CONSENT -> ConsentNoticeScreen(onAcknowledge = viewModel::acknowledgeConsent)
                    Route.HOME -> HomeScreen(onPlay = viewModel::openPlaySetup, onAnalyze = viewModel::openAnalyzer, onHistory = viewModel::openHistory, onTutorial = viewModel::openTutorialChooser,
                        onSettings = viewModel::openSettings, versionLabel = version)
                    Route.PLAY_SETUP -> {
                        val config by viewModel.config.collectAsStateWithLifecycle()
                        PlaySetupScreen(config, viewModel::setConfig, onStart = viewModel::startGame, onBack = viewModel::goHome)
                    }
                    Route.GAME -> {
                        val abandon by viewModel.abandonPrompt.collectAsStateWithLifecycle()
                        val finished by viewModel.lastFinished.collectAsStateWithLifecycle()
                        GameScreen(
                            viewModel.session,
                            abandonPrompt = abandon,
                            onKeepPlaying = viewModel::keepPlaying,
                            onAbandon = viewModel::goHome,
                            onQuit = viewModel::goHome,
                            onNewGame = viewModel::openPlaySetup,
                            settings = PlaySettings(
                                speed = speed, onSpeed = viewModel::setAnimationSpeed,
                                showPips = showPips, onShowPips = viewModel.showPips::set,
                                autoFlip = autoFlip, onAutoFlip = viewModel.autoFlip::set,
                                sharing = sharing, onSharing = viewModel::setSharing,
                            ),
                            onReview = finished?.let { g -> { viewModel.openReview(g) } },
                        )
                    }
                    Route.SETTINGS -> SettingsScreen(theme, viewModel.themes::select, speed, viewModel::setAnimationSpeed,
                        sharing, viewModel::setSharing, onBack = viewModel::goHome)
                    Route.TUTORIAL_CHOOSER -> TutorialChooserScreen(viewModel.tutorial, onQuickTour = viewModel::openTour,
                        onBack = viewModel::goHome)
                    Route.TOUR -> {
                        TourScreen(viewModel.tutorial, viewModel.tourSession, viewModel.tourStartStep, speed,
                            onAnimationSpeed = viewModel::setAnimationSpeed, onRestartGame = viewModel::restartTourGame,
                            onSkip = viewModel::goHome, onStartPlaying = viewModel::tourStartPlaying)
                    }
                }
            }
        }
    }
}
