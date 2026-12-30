package com.smith.nrswitch

import android.app.StatusBarManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import rikka.shizuku.Shizuku

@Composable
fun SetupPage(activity: MainActivity, tick: Int, onBack: () -> Unit) {
    // Reading tick redraws the status after returning from settings or a permission prompt.
    val status = tick.let {
        when {
            Build.VERSION.SDK_INT < 31 -> "One-tap switching needs Android 12 or later. Buttons open Phone info."
            !Toggle.installed(activity) -> "Shizuku is not installed. Buttons open Phone info."
            !Toggle.running() -> "Shizuku is not running. Buttons open Phone info."
            !Toggle.ready() -> "Shizuku is running. Allow Switch to use it."
            else -> "Ready. The tile and widget switch directly."
        }
    }
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()
            .verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        PageHeader("Set up", onBack)
        Card(R.drawable.ph_info, "Status", status) {
            if (Toggle.running() && !Toggle.ready()) {
                Action(R.drawable.ph_check_circle, "Allow Shizuku access") { runCatching { Shizuku.requestPermission(1) } }
            }
        }
        Card(
            R.drawable.ph_lightning,
            "1. One-tap switching (optional)",
            "Install Shizuku from the Play Store.\n" +
                "Turn on Developer options: tap Build number seven times in About phone.\n" +
                "Connect to Wi-Fi and turn on Wireless debugging.\n" +
                "In Shizuku, choose pairing, enter the code from Wireless debugging, then tap Start.\n" +
                "Come back here and allow access.\n" +
                "After every reboot, start Shizuku again.",
        ) {
            Action(R.drawable.ph_code, "Open Developer options") {
                runCatching { activity.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
            }
        }
        Card(R.drawable.ph_squares_four, "2. Quick Settings tile", "Pull down the shade, tap edit and drag in Switch.") {
            if (Build.VERSION.SDK_INT >= 33) {
                Action(R.drawable.ph_plus, "Add tile") {
                    activity.getSystemService(StatusBarManager::class.java).requestAddTileService(
                        ComponentName(activity, NrTile::class.java), "Switch",
                        Icon.createWithResource(activity, R.drawable.icon_tile), activity.mainExecutor,
                    ) {}
                }
            }
        }
        Card(R.drawable.ph_device_mobile, "3. Widget and shortcut", "Add the widget from your home screen, or long-press the app icon for the shortcut.") {
            Action(R.drawable.ph_plus, "Add widget") {
                val ok = AppWidgetManager.getInstance(activity)
                    .requestPinAppWidget(ComponentName(activity, NrWidget::class.java), null, null)
                if (!ok) Toast.makeText(activity, "Add it from the widget list", Toast.LENGTH_SHORT).show()
            }
        }
        Card(R.drawable.ph_check_circle, "Test it", "Switch once and check the mode in Phone info. Calls can fail on NR only, so switch back if they do.") {
            Action(R.drawable.ph_arrows_left_right, "Switch now") {
                activity.startActivity(Intent(activity, OpenActivity::class.java).setAction("toggle"))
            }
        }
    }
}

/** Back arrow and title, shared by the inner pages. */
@Composable
fun PageHeader(title: String, onBack: () -> Unit) {
    val color = MaterialTheme.colorScheme.onBackground
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            CompositionLocalProvider(LocalContentColor provides color) { Ph(R.drawable.ph_arrow_left, "Back", 24.dp) }
        }
        Text(title, color = color, style = MaterialTheme.typography.headlineSmall)
    }
}

@Composable
private fun Card(icon: Int, title: String, body: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(24.dp)).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) { Ph(icon) }
            Text(title, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleLarge)
        }
        Text(body, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
        content()
    }
}

@Composable
private fun Action(icon: Int, text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColors(containerColor = Violet, contentColor = Color.Black),
    ) { Ph(icon); Spacer(Modifier.width(8.dp)); Text(text) }
}
