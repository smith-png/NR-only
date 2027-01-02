package com.smith.nrswitch

import androidx.compose.foundation.isSystemInDarkTheme
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import rikka.shizuku.Shizuku
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    private var tick by mutableIntStateOf(0)
    private val onGrant = Shizuku.OnRequestPermissionResultListener { _, _ -> tick++ }
    private val onBinder = Shizuku.OnBinderReceivedListener { tick++ }

    override fun onResume() {
        super.onResume()
        tick++
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(onGrant)
        Shizuku.removeBinderReceivedListener(onBinder)
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val clear = android.graphics.Color.TRANSPARENT
        val bars = SystemBarStyle.auto(clear, clear)
        enableEdgeToEdge(bars, bars)
        Shizuku.addRequestPermissionResultListener(onGrant)
        Shizuku.addBinderReceivedListenerSticky(onBinder)
        setContent {
            val dark = isSystemInDarkTheme()
            SwitchTheme(dark) {
                var page by rememberSaveable { mutableStateOf("home") }
                BackHandler(page != "home") { page = "home" }
                when (page) {
                    "setup" -> SetupPage(this@MainActivity, tick) { page = "home" }
                    "speed" -> SpeedPage { page = "home" }
                    else -> Home({ page = "speed" }) { page = "setup" }
                }
            }
        }
    }

    @Composable
    private fun Home(onSpeed: () -> Unit, onSetup: () -> Unit) {
        // Null until Shizuku can read the real mode; the panel then opens Phone info instead.
        var nr by remember { mutableStateOf<Boolean?>(null) }
        var busy by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        val colors = MaterialTheme.colorScheme
        LaunchedEffect(tick) {
            nr = withContext(Dispatchers.IO) {
                if (Toggle.await(this@MainActivity)) runCatching { Toggle.isNrOnly() }.getOrNull() else null
            }
        }
        val openInfo = { if (!openPhoneInfo(this@MainActivity)) openNetworkSettings(this@MainActivity) }
        val flip: () -> Unit = {
            if (nr == null) openInfo()
            else if (!busy) {
                busy = true
                scope.launch {
                    withContext(Dispatchers.IO) { runCatching { Toggle.flip(this@MainActivity) } }
                        .onSuccess { nr = it }
                        .onFailure {
                            Toast.makeText(this@MainActivity, "Could not switch: ${it.message}", Toast.LENGTH_LONG).show()
                        }
                    busy = false
                }
            }
        }
        val blink = com.smith.nrswitch.share.ShareActivity.supported
        BoxWithConstraints(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding()) {
            val tall = maxHeight
            Box(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
                Column(
                    Modifier.widthIn(max = 520.dp).fillMaxWidth().heightIn(min = tall).height(IntrinsicSize.Min)
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Switch", Modifier.padding(horizontal = 4.dp), color = colors.onBackground, fontSize = 26.sp,
                        fontFamily = DmSansFontFamily, fontWeight = FontWeight.Bold)
                    Column(
                        Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(32.dp))
                            .background(colors.secondaryContainer)
                            .toggleable(value = nr == true, enabled = !busy, role = Role.Switch) { flip() }
                            .padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterVertically),
                    ) {
                        BigSwitch(nr == true)
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                when (nr) { true -> "NR only"; false -> "Auto"; null -> "Network mode" },
                                color = colors.onSecondaryContainer, fontSize = if (nr == null) 30.sp else 40.sp,
                                fontFamily = DmSansFontFamily, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                            )
                            Text(
                                when (nr) {
                                    true -> "Return to Auto if calls or data drop."
                                    false -> "Tap to use NR only."
                                    null -> "Tap to choose NR only for 5G."
                                },
                                Modifier.padding(top = 8.dp), color = colors.onSecondaryContainer,
                                style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
                            )
                        }
                    }
                    Button(
                        onClick = { openInfo() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Violet, contentColor = Color.Black),
                    ) { Label("Open Phone info", 15) }
                    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Tile(R.drawable.ph_speedometer, "Speed test", "Check your 5G", true, onSpeed)
                        Tile(R.drawable.ph_arrows_left_right, "Blink",
                            if (blink) "Send files nearby" else "Needs Android 10", blink) {
                            startActivity(Intent(this@MainActivity, com.smith.nrswitch.share.ShareActivity::class.java))
                        }
                    }
                    TextButton(onClick = onSetup, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Label("Set up one-tap switching", 14)
                    }
                }
            }
        }
    }

    @Composable
    private fun RowScope.Tile(icon: Int, title: String, note: String, enabled: Boolean, onClick: () -> Unit) {
        val colors = MaterialTheme.colorScheme
        Column(
            Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(24.dp)).background(colors.surfaceContainer)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .alpha(if (enabled) 1f else 0.5f).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CompositionLocalProvider(LocalContentColor provides colors.primary) { Ph(icon) }
            Text(title, color = colors.onSurface, fontSize = 18.sp,
                fontFamily = DmSansFontFamily, fontWeight = FontWeight.Bold)
            Text(note, color = colors.onSurfaceVariant, fontSize = 13.sp, fontFamily = ManropeFontFamily)
        }
    }

    @Composable
    private fun BigSwitch(on: Boolean) {
        val x by animateDpAsState(if (on) 86.dp else 10.dp, label = "thumb")
        val colors = MaterialTheme.colorScheme
        Box(Modifier.size(176.dp, 100.dp).clip(CircleShape).background(if (on) Violet else colors.onSecondaryContainer.copy(alpha = 0.25f))) {
            Box(Modifier.offset(x = x, y = 10.dp).size(80.dp).clip(CircleShape).background(Color.White))
        }
    }

    @Composable
    private fun Label(text: String, size: Int) =
        Text(text, fontFamily = ManropeFontFamily, fontWeight = FontWeight.SemiBold, fontSize = size.sp)
}

private fun Context.tryStart(intent: Intent): Boolean =
    runCatching { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess

fun openPhoneInfo(context: Context): Boolean = listOf(
    "com.android.phone" to "com.android.phone.settings.RadioInfo",
    "com.android.settings" to "com.android.settings.RadioInfo",
).any { (pkg, cls) -> context.tryStart(Intent().setClassName(pkg, cls)) }

fun openNetworkSettings(context: Context) {
    if (!context.tryStart(Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS))) {
        context.tryStart(Intent(Settings.ACTION_WIRELESS_SETTINGS))
    }
}
