package com.smith.nrswitch

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.telephony.TelephonyManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import java.util.Locale

data class Latency(val min: Int, val median: Int, val max: Int, val jitter: Int)

data class Phase(
    val average: Float,
    val peak: Float,
    val bytes: Long,
    val seconds: Float,
    val failed: Int,
    val samples: List<Float>,
    val loadedPing: Int?,
)

data class Details(
    val down: Phase? = null,
    val up: Phase? = null,
    val latency: Latency? = null,
    val network: String? = null,
    val operator: String? = null,
    val server: String? = null,
    val ip: String? = null,
    val time: String? = null,
    val mode: String? = null,
)

/** Network type and operator. Neither needs a permission prompt. */
fun connection(context: Context): Details {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val caps = manager.getNetworkCapabilities(manager.activeNetwork)
    val mobile = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
    val network = when {
        caps == null -> null
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        mobile -> "Mobile data"
        else -> "Other"
    }
    val operator = context.getSystemService(TelephonyManager::class.java)?.networkOperatorName
    return Details(network = network, operator = operator?.takeIf { mobile && it.isNotBlank() })
}

@Composable
fun DetailedResults(d: Details, inBytes: Boolean) {
    val colors = MaterialTheme.colorScheme
    var open by rememberSaveable { mutableStateOf(false) }
    var showIp by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(20.dp))) {
        Row(
            Modifier.fillMaxWidth().clickable(interactionSource = null, indication = null) { open = !open }.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Detailed results", Modifier.weight(1f), color = colors.onSurface,
                style = MaterialTheme.typography.titleMedium)
            CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
                Ph(if (open) R.drawable.ph_caret_up else R.drawable.ph_caret_down,
                    if (open) "Collapse" else "Expand")
            }
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                if (d.time == null) {
                    Text("Run a test to see details.", color = colors.onSurfaceVariant)
                    return@Column
                }
                Section("Speed over time (${unitName(inBytes)})")
                Graph(d.down?.samples.orEmpty(), d.up?.samples.orEmpty(), inBytes)
                PhaseRows("Download", d.down, inBytes)
                PhaseRows("Upload", d.up, inBytes)
                Section("Latency")
                Line("Min / median / max", d.latency?.let { "${it.min} / ${it.median} / ${it.max} ms" })
                Line("Jitter", d.latency?.let { "${it.jitter} ms" })
                Line("While downloading", d.down?.loadedPing?.let { "$it ms" })
                Line("While uploading", d.up?.loadedPing?.let { "$it ms" })
                Section("Connection")
                Line("Network", d.network)
                d.operator?.let { Line("Operator", it) }
                Line("Test server", d.server?.let { "Cloudflare, $it" })
                Line("IP address", d.ip?.let { if (showIp) it else "Tap to show" },
                    Modifier.clickable(interactionSource = null, indication = null) { showIp = !showIp })
                Line("Tested", d.time)
                Line("Mode", d.mode)
            }
        }
    }
}

@Composable
private fun Section(title: String) = Text(
    title, Modifier.padding(top = 12.dp, bottom = 4.dp),
    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
)

@Composable
private fun Line(label: String, value: String?, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Text(value ?: "–", Modifier.weight(1f), color = colors.onSurface,
            style = MaterialTheme.typography.bodyMedium, textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
}

@Composable
private fun PhaseRows(title: String, phase: Phase?, inBytes: Boolean) {
    Section(title)
    Line("Average", phase?.let { "${speedText(it.average, inBytes)} ${unitName(inBytes)}" })
    Line("Peak", phase?.let { "${speedText(it.peak, inBytes)} ${unitName(inBytes)}" })
    Line("Data used", phase?.let { String.format(Locale.US, "%.1f MB", it.bytes / 1e6) })
    Line("Duration", phase?.let { String.format(Locale.US, "%.1f s", it.seconds) })
    Line("Failed requests", phase?.let { "${it.failed}" })
}

/** Download is the solid line, upload the dashed one, on a shared scale. */
@Composable
private fun Graph(down: List<Float>, up: List<Float>, inBytes: Boolean) {
    val colors = MaterialTheme.colorScheme
    val top = maxOf((down + up).maxOrNull() ?: 0f, 1f)
    val length = maxOf(down.size, up.size, 2)
    val solid = colors.primary
    val dashed = colors.onSurfaceVariant
    Text(speedText(top, inBytes), color = dashed, style = MaterialTheme.typography.labelSmall)
    Canvas(Modifier.fillMaxWidth().height(80.dp)) {
        fun line(values: List<Float>) = Path().apply {
            values.forEachIndexed { i, v ->
                val at = Offset(size.width * i / (length - 1), size.height * (1 - v / top))
                if (i == 0) moveTo(at.x, at.y) else lineTo(at.x, at.y)
            }
        }
        drawPath(line(down), solid, style = Stroke(2.dp.toPx()))
        drawPath(line(up), dashed, style = Stroke(2.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))))
    }
    Text("Solid: download. Dashed: upload.", color = dashed, style = MaterialTheme.typography.labelSmall)
}
