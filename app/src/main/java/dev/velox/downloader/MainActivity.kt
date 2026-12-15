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
import dev.velox.downloader.ui.components.FormatUtils
import dev.velox.downloader.ui.navigation.VeloxApp
import dev.velox.downloader.ui.theme.VeloxAmoledTheme

class MainActivity : ComponentActivity() {

    private val viewModel: VeloxViewModel by viewModels {
        val app = application as VeloxApplication
        VeloxViewModel.Factory(app.repository)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        window.isNavigationBarContrastEnforced = false
        requestPeakRefreshRate()

        handleIncomingIntent(intent)

        setContent {
            VeloxAmoledTheme {
                VeloxApp(viewModel = viewModel)
            }
        }
    }

    private fun requestPeakRefreshRate() {
        runCatching {
            val activeDisplay = display ?: return
            val currentMode = activeDisplay.mode
            val bestMode = activeDisplay.supportedModes
                .filter {
                    it.physicalWidth == currentMode.physicalWidth &&
                        it.physicalHeight == currentMode.physicalHeight
                }
                .maxByOrNull { it.refreshRate }
            if (bestMode != null && bestMode.refreshRate > currentMode.refreshRate) {
                val attrs = window.attributes
                attrs.preferredDisplayModeId = bestMode.modeId
                attrs.preferredRefreshRate = bestMode.refreshRate
                window.attributes = attrs
            } else {
                val attrs = window.attributes
                attrs.preferredRefreshRate = currentMode.refreshRate
                window.attributes = attrs
            }
        }
    }

    override fun onStart() {
        super.onStart()
        (application as VeloxApplication).downloadEngine.setAppInForeground(true)
        viewModel.refreshStorageUsage()
    }

    override fun onStop() {
        val app = application as VeloxApplication
        app.downloadEngine.setAppInForeground(false)
        if (isFinishing && !isChangingConfigurations && viewModel.uiState.value.settings.ephemeralBrowserMode) {
            viewModel.purgeBrowserData(silent = true)
        }
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            val clipText = FormatUtils.readClipboardText(this)
            viewModel.inspectClipboardText(clipText)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_SEND -> {
                if (intent.type == null || intent.type?.startsWith("text/") == true) {
                    val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
                        ?: intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                    if (!sharedText.isNullOrBlank()) {
                        viewModel.pushIncomingUrl(sharedText)
                    }
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                if (intent.type == null || intent.type?.startsWith("text/") == true) {
                    val sharedList = intent.getStringArrayListExtra(Intent.EXTRA_TEXT)
                        ?.filter { it.isNotBlank() }
                        ?.joinToString("\n")
                    if (!sharedList.isNullOrBlank()) {
                        viewModel.pushIncomingUrl(sharedList)
                    }
                }
            }
            Intent.ACTION_PROCESS_TEXT -> {
                val selectedText = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
                if (!selectedText.isNullOrBlank()) {
                    viewModel.pushIncomingUrl(selectedText)
                }
            }
        }
    }
}
