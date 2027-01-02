package com.smith.nrswitch.share

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import com.smith.nrswitch.SwitchTheme

/** The Nearby Share screen, also the target of the system share sheet. */
class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!supported) {
            finish()
            return
        }
        if (savedInstanceState == null) take(intent)
        val theme = getSharedPreferences("ui", Context.MODE_PRIVATE).getString("theme", "system")
        setContent {
            val dark = when (theme) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }
            LaunchedEffect(dark) {
                val clear = android.graphics.Color.TRANSPARENT
                val style = SystemBarStyle.auto(clear, clear) { dark }
                enableEdgeToEdge(style, style)
            }
            SwitchTheme(dark) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    if (Build.VERSION.SDK_INT >= 29) ShareScreen { finish() }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    @Suppress("DEPRECATION")
    private fun take(intent: Intent) {
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            else -> emptyList()
        }
        prepare(this, uris)
    }

    companion object {
        val supported get() = Build.VERSION.SDK_INT >= 29

        /** Starts a fresh session with these files already picked. */
        fun prepare(context: Context, uris: List<Uri>) {
            if (uris.isNotEmpty() && !ShareState.session.active) {
                ShareState.session = Session()
                ShareState.picked = emptyList()
                ShareState.add(context, uris)
            }
        }
    }
}
