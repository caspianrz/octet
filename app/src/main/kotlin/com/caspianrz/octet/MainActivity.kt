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
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.caspianrz.octet.data.preferences.Appearance
import com.caspianrz.octet.model.DownloadSource
import com.caspianrz.octet.model.Protocol
import com.caspianrz.octet.ui.navigation.OctetApp
import com.caspianrz.octet.ui.navigation.OctetViewModel
import com.caspianrz.octet.ui.theme.OctetTheme

class MainActivity : ComponentActivity() {
    private val model by viewModels<OctetViewModel> {
        viewModelFactory {
            initializer { OctetViewModel((application as OctetApplication).repository) }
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
