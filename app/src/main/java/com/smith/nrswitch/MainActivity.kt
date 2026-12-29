package com.smith.nrswitch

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
import androidx.compose.foundation.Image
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
import androidx.compose.ui.res.painterResource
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
            SwitchTheme {
                var setup by rememberSaveable { mutableStateOf(false) }
                BackHandler(setup) { setup = false }
                if (setup) SetupPage(this@MainActivity, tick) { setup = false }
                else Home { setup = true }
            }
        }
    }

    @Composable
    private fun Home(onSetup: () -> Unit) {
        var blocked by rememberSaveable { mutableStateOf(false) }
        Column(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()
                .verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Switch", Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.onBackground, fontSize = 22.sp,
                fontFamily = DmSansFontFamily, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(64.dp))
            Image(painterResource(R.drawable.icon_fg), null, Modifier.size(200.dp))
            Spacer(Modifier.height(40.dp))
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
                    onClick = { blocked = !openPhoneInfo(this@MainActivity) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Teal, contentColor = Color.Black),
                ) { Label("Open Phone info", 17) }
                if (blocked) {
                    Text("This phone blocks Phone info. Try mobile network settings instead.",
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
                TextButton(
                    onClick = { openNetworkSettings(this@MainActivity) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Label("Mobile network settings", 14) }
                TextButton(onClick = onSetup, modifier = Modifier.fillMaxWidth()) {
                    Label("Set up one-tap switching", 14)
                }
            }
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
