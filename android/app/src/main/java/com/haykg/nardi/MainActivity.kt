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
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.haykg.nardi.dev.DevHooks
import com.haykg.nardi.ui.GameScreen
import com.haykg.nardi.ui.HomeScreen
import com.haykg.nardi.ui.NardiViewModel
import com.haykg.nardi.ui.PlaySetupScreen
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
            // Back leaves a screen; mid-game it asks first. On Home the system handles it.
            BackHandler(enabled = route != Route.HOME) { viewModel.back() }
            when (route) {
                Route.HOME -> HomeScreen(onPlay = viewModel::openPlaySetup, versionLabel = version)
                Route.PLAY_SETUP -> {
                    val config by viewModel.config.collectAsStateWithLifecycle()
                    PlaySetupScreen(config, viewModel::setConfig, onStart = viewModel::startGame, onBack = viewModel::goHome)
                }
                Route.GAME -> {
                    val abandon by viewModel.abandonPrompt.collectAsStateWithLifecycle()
                    GameScreen(
                        viewModel.session,
                        abandonPrompt = abandon,
                        onKeepPlaying = viewModel::keepPlaying,
                        onAbandon = viewModel::goHome,
                        onQuit = viewModel::goHome,
                        onNewGame = viewModel::openPlaySetup,
                    )
                }
            }
        }
    }
}
