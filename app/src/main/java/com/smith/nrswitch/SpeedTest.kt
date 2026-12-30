package com.smith.nrswitch

import android.content.Context
import androidx.compose.animation.*
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.*

private const val HOST = "https://speed.cloudflare.com"
private const val MB = 1_000_000L
private const val SECONDS = 10
private const val UPLOAD_CHUNK = 256_000L

private fun open(path: String) = (URL(HOST + path).openConnection() as HttpURLConnection).apply {
    connectTimeout = 5000
    readTimeout = 5000
    useCaches = false
    setRequestProperty("Accept-Encoding", "identity")
}

private fun HttpURLConnection.drain() {
    if (responseCode != 200) throw IOException("Server answered $responseCode")
    inputStream.use { val b = ByteArray(1024); while (it.read(b) >= 0) Unit }
}

/** Median round trip and average change between samples, in ms. */
private suspend fun ping(): Pair<Int, Int> = withContext(Dispatchers.IO) {
    val times = List(9) {
        ensureActive()
        val start = System.nanoTime()
        open("/__down?bytes=0").drain()
        (System.nanoTime() - start) / 1e6
    }.drop(1) // the first one includes connection setup
    val jitter = times.zipWithNext { a, b -> abs(a - b) }.average()
    times.sorted()[times.size / 2].roundToInt() to jitter.roundToInt()
}

/** Each request reserves its bytes first, so all requests together never exceed the limit. */
private fun AtomicLong.take(max: Long): Long {
    while (true) {
        val left = get()
        val n = minOf(left, max)
        if (n <= 0) return 0
        if (compareAndSet(left, left - n)) return n
    }
}

private fun CoroutineScope.download(budget: AtomicLong, done: AtomicLong) {
    val buffer = ByteArray(32 * 1024)
    while (isActive) {
        val size = budget.take(10 * MB)
        if (size == 0L) return
        val c = open("/__down?bytes=$size")
        try {
            if (c.responseCode != 200) throw IOException("Server answered ${c.responseCode}")
            c.inputStream.use {
                while (isActive) {
                    val n = it.read(buffer)
                    if (n < 0) break
                    done.addAndGet(n.toLong())
                }
            }
        } finally {
            c.disconnect()
        }
    }
}

/** Counts a chunk only once the server accepts it, so bytes still in a send buffer don't count. */
private fun CoroutineScope.upload(budget: AtomicLong, done: AtomicLong) {
    val buffer = ByteArray(16 * 1024)
    while (isActive) {
        val size = budget.take(UPLOAD_CHUNK)
        if (size == 0L) return
        val c = open("/__up")
        var accepted = false
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setFixedLengthStreamingMode(size)
            c.setRequestProperty("Content-Type", "application/octet-stream")
            c.outputStream.use { out ->
                var left = size
                while (left > 0) {
                    val n = minOf(left, buffer.size.toLong()).toInt()
                    out.write(buffer, 0, n)
                    left -= n
                }
            }
            c.drain()
            done.addAndGet(size)
            accepted = true
        } finally {
            // Keep a good connection open for the next chunk.
            if (!accepted) c.disconnect()
        }
    }
}

/** Runs 4 connections for up to 10 s. Reports Mbps, bytes so far and progress from 0 to 1. */
private suspend fun measure(
    limit: Long,
    confirmed: Boolean,
    work: CoroutineScope.(AtomicLong, AtomicLong) -> Unit,
    report: (Float, Long, Float) -> Unit,
): Float = coroutineScope {
    val budget = AtomicLong(limit)
    val done = AtomicLong()
    var error: IOException? = null
    val start = System.nanoTime()
    val jobs = List(4) {
        launch(Dispatchers.IO) {
            try { work(budget, done) } catch (e: IOException) { error = e }
        }
    }
    var speed = 0f
    var warmTime = 0f
    var warmBytes = 0L
    var seen = 0L
    var seenTime = 0f
    while (true) {
        delay(100)
        val time = (System.nanoTime() - start) / 1e9f
        val bytes = done.get()
        // Leave the first second out of the average while the connections speed up.
        if (warmTime == 0f && time >= 1f) { warmTime = time; warmBytes = bytes }
        if (bytes > seen) { seen = bytes; seenTime = time }
        speed = if (confirmed) {
            // Upload arrives in whole chunks: average up to the latest accepted one.
            if (seenTime > 0f) seen * 8 / seenTime / MB else 0f
        } else if (warmTime > 0f && time - warmTime > 0.5f) {
            (bytes - warmBytes) * 8 / (time - warmTime) / MB
        } else {
            bytes * 8 / time / MB
        }
        report(speed, bytes, maxOf(time / SECONDS, bytes.toFloat() / limit).coerceAtMost(1f))
        if (time >= SECONDS || jobs.all { it.isCompleted }) break
    }
    jobs.forEach { it.cancel() }
    if (done.get() == 0L) throw error ?: IOException("No data received")
    speed
}

@Composable
fun SpeedPage(onBack: () -> Unit) {
    val prefs = LocalContext.current.getSharedPreferences("speed", Context.MODE_PRIVATE)
    val scope = rememberCoroutineScope()
    var cap by rememberSaveable { mutableIntStateOf(200) }
    var job by remember { mutableStateOf<Job?>(null) }
    var phase by remember { mutableStateOf("Ready") }
    var live by remember { mutableFloatStateOf(0f) }
    var progress by remember { mutableFloatStateOf(0f) }
    var used by remember { mutableLongStateOf(0L) }
    var down by remember { mutableStateOf("–") }
    var up by remember { mutableStateOf("–") }
    var ping by remember { mutableStateOf("–") }
    var jitter by remember { mutableStateOf("–") }
    var last by remember { mutableStateOf(prefs.getString("last", null) ?: "No previous result") }
    val colors = MaterialTheme.colorScheme

    fun start() {
        down = "–"; up = "–"; ping = "–"; jitter = "–"
        live = 0f; progress = 0f; used = 0
        val limit = cap * MB
        job = scope.launch {
            try {
                phase = "Testing ping"
                val (p, j) = ping()
                ping = "$p"; jitter = "$j"; progress = 0.1f
                phase = "Testing download"
                var downBytes = 0L
                val d = measure(limit * 3 / 4, false, { b, n -> download(b, n) }) { s, bytes, f ->
                    live = s; downBytes = bytes; used = bytes; progress = 0.1f + 0.55f * f
                }
                down = "${d.roundToInt()}"
                phase = "Testing upload"
                live = 0f
                var failure: String? = null
                try {
                    val u = measure(limit / 4, true, { b, n -> upload(b, n) }) { s, bytes, f ->
                        live = s; used = downBytes + bytes; progress = 0.65f + 0.35f * f
                    }
                    up = speedText(u)
                } catch (e: IOException) {
                    up = "Failed"
                    failure = e.message ?: e.javaClass.simpleName
                }
                live = d; progress = 1f
                phase = failure?.let { "Upload failed: $it" } ?: "Download result"
                last = "Last result: $down down, ${if (failure == null) "$up up" else "upload failed"}"
                prefs.edit().putString("last", last).apply()
            } catch (e: IOException) {
                phase = "Test failed. Check your connection and try again."
            } finally {
                job = null
            }
        }
    }

    Column(
        Modifier.fillMaxSize().background(colors.background).safeDrawingPadding()
            .verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        PageHeader("Speed test", onBack)
        Column(Modifier.padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(phase, color = if ("failed" in phase) colors.error else colors.primary,
                style = MaterialTheme.typography.labelLarge)
            Speedometer(live)
            Text(if (used > 0) "${used / MB} of $cap MB used" else "Uses up to $cap MB of data",
                Modifier.padding(top = 8.dp), color = colors.onSurfaceVariant)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Result("Download", down, Modifier.weight(1f))
            Result("Upload", up, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Result("Ping, ms", ping, Modifier.weight(1f))
            Result("Jitter, ms", jitter, Modifier.weight(1f))
        }
        Row(Modifier.background(colors.surfaceContainer, RoundedCornerShape(28.dp)).padding(4.dp)) {
            listOf(200 to "Full, 200 MB", 100 to "Lite, 100 MB").forEach { (value, label) ->
                TextButton(
                    onClick = { cap = value; used = 0 },
                    enabled = job == null,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColors(
                        containerColor = if (cap == value) colors.secondaryContainer else Color.Transparent,
                        contentColor = if (cap == value) colors.onSecondaryContainer else colors.onSurface,
                        disabledContentColor = colors.onSurfaceVariant,
                        disabledContainerColor = if (cap == value) colors.secondaryContainer else Color.Transparent,
                    ),
                ) { Text(label) }
            }
        }
        Button(
            onClick = {
                val running = job
                if (running == null) start() else { running.cancel(); phase = "Stopped" }
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Violet, contentColor = Color.Black),
        ) { Text(if (job == null) "Start test" else "Stop") }
        Text(last, Modifier.align(Alignment.CenterHorizontally), color = colors.onSurfaceVariant)
    }
}

private fun speedText(mbps: Float) =
    if (mbps < 10f) String.format(Locale.US, "%.1f", mbps) else "${mbps.roundToInt()}"

// Evenly spaced on the dial, so low speeds stay readable and 5G speeds still fit.
private val TICKS = listOf(0, 10, 50, 100, 250, 500, 1000)

private fun dialFraction(mbps: Float): Float {
    val i = TICKS.indexOfLast { mbps >= it }.coerceAtLeast(0)
    if (i == TICKS.lastIndex) return 1f
    return (i + (mbps - TICKS[i]) / (TICKS[i + 1] - TICKS[i])) / TICKS.lastIndex
}

/** Semicircular gradient dial that fills with the live speed. */
@Composable
private fun Speedometer(mbps: Float) {
    val colors = MaterialTheme.colorScheme
    val accent = colors.primary
    val head = if (colors.background.luminance() < 0.5f) Color.White else Color(0xFF261F3D)
    val rail = colors.onSurface.copy(alpha = 0.22f)
    // One eased value drives both the arc and the number, so they move together.
    val shown by animateFloatAsState(mbps, spring(stiffness = 60f), label = "speed")
    val value = shown.coerceAtLeast(0f)
    val fraction = dialFraction(value)
    val measurer = rememberTextMeasurer()
    val tickStyle = MaterialTheme.typography.labelMedium.copy(color = colors.onSurfaceVariant)
    Box(Modifier.widthIn(max = 360.dp).fillMaxWidth().aspectRatio(1.8f), Alignment.BottomCenter) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 3.dp.toPx()
            val radius = minOf(size.width / 2, size.height) - stroke
            val center = Offset(size.width / 2, size.height - stroke / 2)
            val topLeft = center - Offset(radius, radius)
            val arc = Size(radius * 2, radius * 2)
            val style = Stroke(stroke, cap = StrokeCap.Round)
            drawArc(rail, 180f, 180f, false, topLeft, arc, style = style)
            if (fraction > 0.001f) {
                val brush = Brush.sweepGradient(0f to head, 0.25f to head, 0.25f to accent, 0.5f to accent, 1f to head, center = center)
                drawArc(brush, 180f, 180f * fraction, false, topLeft, arc, style = style)
            }
            TICKS.forEachIndexed { i, tick ->
                val angle = PI * (1 + i.toDouble() / TICKS.lastIndex)
                val r = radius - 24.dp.toPx()
                val text = measurer.measure("$tick", tickStyle)
                drawText(text, topLeft = Offset(
                    center.x + r * cos(angle).toFloat() - text.size.width / 2,
                    (center.y + r * sin(angle).toFloat() - text.size.height / 2)
                        .coerceAtMost(size.height - text.size.height),
                ))
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            MorphingNumber(mbps)
            Text("Mbps", color = colors.onSurfaceVariant)
        }
    }
}

/** Each digit that changes blurs and melts into the next one. */
@Composable
private fun MorphingNumber(mbps: Float) {
    val latest by rememberUpdatedState(mbps)
    var shown by remember { mutableStateOf("0") }
    // Sample a few times a second so every morph has time to finish.
    LaunchedEffect(Unit) {
        while (true) {
            shown = if (latest < 0.05f) "0" else speedText(latest)
            delay(300)
        }
    }
    Row {
        shown.forEachIndexed { i, char ->
            // Keyed from the right, so units stay units when a digit is added.
            key(shown.length - i) {
                AnimatedContent(
                    targetState = char,
                    transitionSpec = {
                        (fadeIn(tween(260)) + scaleIn(tween(260), initialScale = 0.8f)) togetherWith
                            (fadeOut(tween(260)) + scaleOut(tween(260), targetScale = 1.15f)) using
                            SizeTransform(clip = false)
                    },
                    label = "digit",
                ) { digit ->
                    val blur by transition.animateDp({ tween(260) }, label = "blur") {
                        if (it == EnterExitState.Visible) 0.dp else 10.dp
                    }
                    Text("$digit", Modifier.blur(blur, BlurredEdgeTreatment.Unbounded),
                        color = MaterialTheme.colorScheme.onBackground,
                        fontSize = 56.sp, fontFamily = DmSansFontFamily, fontWeight = FontWeight.Bold,
                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"))
                }
            }
        }
    }
}

@Composable
private fun Result(title: String, value: String, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.background(colors.surfaceContainer, RoundedCornerShape(20.dp)).padding(16.dp, 12.dp)) {
        Text(title, color = colors.onSurfaceVariant)
        Text(value, color = colors.onSurface, style = MaterialTheme.typography.headlineSmall)
    }
}
