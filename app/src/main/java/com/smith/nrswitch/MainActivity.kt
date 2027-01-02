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
        val prefs = getSharedPreferences("ui", Context.MODE_PRIVATE)
        setContent {
            var theme by rememberSaveable { mutableStateOf(prefs.getString("theme", null) ?: "system") }
            val dark = when (theme) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }
            // Status and navigation bar icons follow the chosen theme.
            LaunchedEffect(dark) {
                val style = SystemBarStyle.auto(clear, clear) { dark }
                enableEdgeToEdge(style, style)
            }
            SwitchTheme(dark) {
                var page by rememberSaveable { mutableStateOf("home") }
                BackHandler(page != "home") { page = "home" }
                when (page) {
                    "setup" -> SetupPage(this@MainActivity, tick) { page = "home" }
                    "speed" -> SpeedPage { page = "home" }
                    else -> Home(theme, { theme = it; prefs.edit().putString("theme", it).apply() }, { page = "speed" }) { page = "setup" }
                }
            }
        }
    }

    @Composable
    private fun Home(theme: String, onTheme: (String) -> Unit, onSpeed: () -> Unit, onSetup: () -> Unit) {
        var on by rememberSaveable { mutableStateOf(true) }
        BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
        val tall = maxHeight
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .heightIn(min = tall).height(IntrinsicSize.Min).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Switch", Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.onBackground, fontSize = 22.sp,
                    fontFamily = DmSansFontFamily, fontWeight = FontWeight.Bold)
                ThemeToggle(theme, onTheme)
            }
            Box(Modifier.weight(1f).fillMaxWidth().heightIn(min = 180.dp), contentAlignment = Alignment.Center) {
                DecorativeSwitch(on) { on = it }
            }
            Column(
                Modifier.widthIn(max = 440.dp).fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(24.dp)).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Network mode",
                    color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.headlineMedium)
                Text("Choose NR only for 5G.\nReturn to Auto if calls or data drop.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(8.dp))
                Button(
                    // If Phone info is blocked, go straight to mobile network settings.
                    onClick = { if (!openPhoneInfo(this@MainActivity)) openNetworkSettings(this@MainActivity) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Violet, contentColor = Color.Black),
                ) { Ph(R.drawable.ph_sim_card); Spacer(Modifier.width(8.dp)); Label("Open Phone info", 15) }
                FilledTonalButton(onClick = onSpeed, modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp)) {
                    Ph(R.drawable.ph_speedometer); Spacer(Modifier.width(8.dp)); Label("Speed test", 15)
                }
                FilledTonalButton(
                    onClick = { startActivity(Intent(this@MainActivity, com.smith.nrswitch.share.ShareActivity::class.java)) },
                    enabled = com.smith.nrswitch.share.ShareActivity.supported,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
                ) {
                    Ph(R.drawable.ph_arrows_left_right); Spacer(Modifier.width(8.dp))
                    Label(if (com.smith.nrswitch.share.ShareActivity.supported) "Nearby Share" else "Nearby Share needs Android 10", 15)
                }
                TextButton(onClick = onSetup, modifier = Modifier.fillMaxWidth()) {
                    Ph(R.drawable.ph_wrench); Spacer(Modifier.width(8.dp)); Label("Set up one-tap switching", 14)
                }
            }
        }
        }
    }

    @Composable
    private fun ThemeToggle(theme: String, onTheme: (String) -> Unit) {
        val colors = MaterialTheme.colorScheme
        Row(Modifier.clip(CircleShape).background(colors.surfaceContainer).padding(2.dp)) {
            listOf(
                Triple("system", R.drawable.ph_device_mobile, "System theme"),
                Triple("light", R.drawable.ph_sun, "Light theme"),
                Triple("dark", R.drawable.ph_moon, "Dark theme"),
            ).forEach { (value, icon, label) ->
                val chosen = theme == value
                IconButton(
                    onClick = { onTheme(value) },
                    modifier = Modifier.size(44.dp),
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = if (chosen) colors.secondaryContainer else Color.Transparent,
                        contentColor = if (chosen) colors.onSecondaryContainer else colors.onSurface,
                    ),
                ) { Ph(icon, label) }
            }
        }
    }

    @Composable
    private fun DecorativeSwitch(on: Boolean, onChange: (Boolean) -> Unit) {
        val x by animateDpAsState(if (on) 52.dp else 7.dp, label = "thumb")
        val colors = MaterialTheme.colorScheme
        Box(
            // No indication: nothing is drawn around the switch when it is tapped.
            Modifier.size(104.dp, 59.dp).clip(CircleShape)
                .background(if (on) colors.secondaryContainer else colors.surfaceContainer)
                .toggleable(value = on, interactionSource = null, indication = null, role = Role.Switch, onValueChange = onChange),
        ) {
            Box(Modifier.offset(x = x, y = 7.dp).size(45.dp).clip(CircleShape)
                .background(if (on) colors.primary else colors.onSurfaceVariant))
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
