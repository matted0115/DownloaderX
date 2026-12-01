package dev.velox.downloader

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import dev.velox.downloader.ui.VeloxViewModel
import dev.velox.downloader.ui.navigation.VeloxApp
import dev.velox.downloader.ui.theme.VeloxAmoledTheme

class MainActivity : ComponentActivity() {

    private val viewModel: VeloxViewModel by viewModels {
        val app = application as VeloxApplication
        VeloxViewModel.Factory(app.repository)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Force pure AMOLED dark edge-to-edge system bars with zero contrast scrim
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        window.isNavigationBarContrastEnforced = false

        handleIncomingIntent(intent)

        setContent {
            VeloxAmoledTheme {
                VeloxApp(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!sharedText.isNullOrBlank()) {
                viewModel.pushIncomingUrl(sharedText)
            }
        }
    }
}
