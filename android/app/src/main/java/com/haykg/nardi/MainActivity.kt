package com.haykg.nardi

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.haykg.nardi.dev.DevHooks
import com.haykg.nardi.ui.StartBoardScreen
import com.haykg.nardi.ui.StartBoardViewModel

class MainActivity : ComponentActivity() {
    private val viewModel: StartBoardViewModel by viewModels {
        StartBoardViewModel.Factory(DevHooks.fromIntent(intent))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val version = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · engine ${BuildConfig.ENGINE_VERSION}"
        setContent { StartBoardScreen(viewModel, version) }
    }
}
