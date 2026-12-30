package com.smith.nrswitch

import android.content.Context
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
import androidx.compose.ui.geometry.CornerRadius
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

private fun CoroutineScope.upload(budget: AtomicLong, done: AtomicLong) {
    val buffer = ByteArray(16 * 1024)
    while (isActive) {
        val size = budget.take(MB)
        if (size == 0L) return
        val c = open("/__up")
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setFixedLengthStreamingMode(size)
            c.setRequestProperty("Content-Type", "application/octet-stream")
            val out = c.outputStream
            var left = size
            while (isActive && left > 0) {
                val n = minOf(left, buffer.size.toLong()).toInt()
                out.write(buffer, 0, n)
                out.flush()
                left -= n
                done.addAndGet(n.toLong())
            }
            if (left == 0L) {
                out.close()
                c.drain()
            }
        } finally {
            c.disconnect()
        }
    }
}

/** Runs 4 connections for up to 10 s. Reports Mbps, bytes so far and progress from 0 to 1. */
private suspend fun measure(
    limit: Long,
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
    while (true) {
        delay(100)
        val time = (System.nanoTime() - start) / 1e9f
        val bytes = done.get()
        // Leave the first second out of the average while the connections speed up.
        if (warmTime == 0f && time >= 1f) { warmTime = time; warmBytes = bytes }
        speed = if (warmTime > 0f && time - warmTime > 0.5f) {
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
                phase = "Checking ping"
                val (p, j) = ping()
                ping = "$p"; jitter = "$j"; progress = 0.1f
                phase = "Downloading"
                var downBytes = 0L
                val d = measure(limit * 3 / 4, { b, n -> download(b, n) }) { s, bytes, f ->
                    live = s; downBytes = bytes; used = bytes; progress = 0.1f + 0.55f * f
                }
                down = "${d.roundToInt()}"
                phase = "Uploading"
                val u = measure(limit / 4, { b, n -> upload(b, n) }) { s, bytes, f ->
                    live = s; used = downBytes + bytes; progress = 0.65f + 0.35f * f
                }
                up = "${u.roundToInt()}"
                live = d; progress = 1f; phase = "Download result"
                last = "Last result: $down down, $up up"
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
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("←", fontSize = 22.sp, color = colors.onBackground) }
            Text("Speed test", color = colors.onBackground, style = MaterialTheme.typography.headlineSmall)
        }
        Column(Modifier.padding(vertical = 40.dp)) {
            Text(phase, color = colors.onSurfaceVariant)
            Row {
                Text("${live.roundToInt()}", Modifier.alignByBaseline(), color = colors.onBackground,
                    fontSize = 80.sp, fontFamily = DmSansFontFamily, fontWeight = FontWeight.Bold)
                Text(" Mbps", Modifier.alignByBaseline(), color = colors.onSurfaceVariant)
            }
            GradientBar(progress)
            Text(if (used > 0) "${used / MB} of $cap MB used" else "Uses up to $cap MB of data",
                color = colors.onSurfaceVariant)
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

/** Lumen's seek bar look: a thin accent line fading to white at its head. */
@Composable
private fun GradientBar(progress: Float) {
    val colors = MaterialTheme.colorScheme
    val accent = colors.primary
    val head = if (colors.background.luminance() < 0.5f) Color.White else accent
    val rail = colors.onSurface.copy(alpha = 0.22f)
    Canvas(Modifier.fillMaxWidth().padding(vertical = 16.dp).height(4.dp)) {
        val corner = CornerRadius(size.height / 2)
        drawRoundRect(rail, size = size, cornerRadius = corner)
        val width = size.width * progress
        if (width > 0f) {
            drawRoundRect(Brush.horizontalGradient(listOf(accent, head), endX = width),
                Offset.Zero, Size(width, size.height), corner)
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
