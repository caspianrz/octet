package com.caspianrz.octet

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.caspianrz.octet.data.preferences.Appearance
import com.caspianrz.octet.model.DownloadSource
import com.caspianrz.octet.model.Protocol
import com.caspianrz.octet.ui.navigation.OctetApp
import com.caspianrz.octet.ui.navigation.OctetViewModel
import com.caspianrz.octet.ui.theme.OctetTheme

class MainActivity : ComponentActivity() {
    private var recovery: Job? = null
    private val model by viewModels<OctetViewModel> {
        viewModelFactory {
            initializer {
                val app = application as OctetApplication
                OctetViewModel(app.repository, app.foregroundTransfers)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) present(intent)
        enableEdgeToEdge()
        setContent {
            val state by model.state.collectAsStateWithLifecycle()
            val dark = when (state.appearance) {
                Appearance.SYSTEM -> isSystemInDarkTheme()
                Appearance.LIGHT -> false
                Appearance.DARK -> true
            }
            SideEffect {
                val transparent = android.graphics.Color.TRANSPARENT
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(transparent, transparent) { dark },
                    navigationBarStyle = SystemBarStyle.auto(transparent, transparent) { dark },
                )
            }
            OctetTheme(dark) { OctetApp(state, model) }
        }
    }

    override fun onStart() {
        super.onStart()
        val app = application as OctetApplication
        val work = app.repository.foregroundWork
        app.foregroundTransfers.activityStarted(work.value)
        // Observe while visible: recover existing real work, including a
        // pending export scheduled just after repository initialization.
        // An empty app launch never creates a foreground service.
        recovery = lifecycleScope.launch {
            work.collect { app.foregroundTransfers.ensureVisibleWork(it) }
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        // The app is definitely foreground here, including on versions that
        // reject service starts during an earlier lifecycle transition.
        val app = application as OctetApplication
        app.foregroundTransfers.ensureVisibleWork(app.repository.foregroundWork.value)
    }

    override fun onStop() {
        recovery?.cancel()
        recovery = null
        (application as OctetApplication).foregroundTransfers.activityStopped()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        present(intent)
    }

    private fun present(intent: Intent) {
        if (intent.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        val source = when (uri.scheme) {
            "magnet" -> DownloadSource.fromLink(uri.toString())
            "content" -> DownloadSource(uri.toString(), "Torrent document", Protocol.BITTORRENT)
            else -> null
        }
        source?.let(model::present)
    }
}
