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
import androidx.compose.ui.graphics.drawscope.rotate
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*

private const val HOST = "https://speed.cloudflare.com"
private const val MB = 1_000_000L
private const val SECONDS = 10

/** Connections in use, so they can be cut the moment a phase ends. */
private typealias Active = MutableSet<HttpURLConnection>

private fun open(path: String, timeout: Int = 5000) = (URL(HOST + path).openConnection() as HttpURLConnection).apply {
    connectTimeout = 5000
    readTimeout = timeout
    useCaches = false
    setRequestProperty("Accept-Encoding", "identity")
}

private fun HttpURLConnection.drain() {
    if (responseCode != 200) throw IOException("Server answered $responseCode")
    inputStream.use { val b = ByteArray(1024); while (it.read(b) >= 0) Unit }
}

/** One round trip in ms. */
private fun roundTrip(active: Active? = null): Double {
    val start = System.nanoTime()
    val c = open("/__down?bytes=0")
    active?.add(c)
    try { c.drain() } finally { active?.remove(c) }
    return (System.nanoTime() - start) / 1e6
}

private fun List<Double>.median(): Int? = if (isEmpty()) null else sorted()[size / 2].roundToInt()

private suspend fun ping(): Latency = withContext(Dispatchers.IO) {
    // The first one includes connection setup.
    val times = List(9) { ensureActive(); roundTrip() }.drop(1)
    Latency(
        min = times.min().roundToInt(),
        median = times.median()!!,
        max = times.max().roundToInt(),
        jitter = times.zipWithNext { a, b -> abs(a - b) }.average().roundToInt(),
    )
}

/** Public IP and the Cloudflare location that answered. Null if it can't be read. */
private suspend fun trace(): Pair<String?, String?> = withContext(Dispatchers.IO) {
    try {
        val c = open("/cdn-cgi/trace")
        val values = c.inputStream.bufferedReader().use { r ->
            r.readLines().associate { it.substringBefore('=') to it.substringAfter('=') }
        }
        values["ip"] to values["colo"]
    } catch (e: IOException) {
        null to null
    }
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

private fun CoroutineScope.download(budget: AtomicLong, done: AtomicLong, active: Active) {
    val buffer = ByteArray(32 * 1024)
    val size = budget.take(10 * MB)
    if (size == 0L) return
    val c = open("/__down?bytes=$size")
    active.add(c)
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
        active.remove(c)
        c.disconnect()
    }
}

/** Sends one chunk and counts it only once the server accepts it. Returns false when the data share is spent. */
private fun upload(size: Long, budget: AtomicLong, done: AtomicLong, active: Active): Boolean {
    val n = budget.take(size)
    if (n == 0L) return false
    val buffer = ByteArray(16 * 1024)
    val c = open("/__up", 10_000)
    active.add(c)
    var accepted = false
    try {
        c.requestMethod = "POST"
        c.doOutput = true
        c.setFixedLengthStreamingMode(n)
        c.setRequestProperty("Content-Type", "application/octet-stream")
        c.outputStream.use { out ->
            var left = n
            while (left > 0) {
                val part = minOf(left, buffer.size.toLong()).toInt()
                out.write(buffer, 0, part)
                left -= part
            }
        }
        c.drain()
        done.addAndGet(n)
        accepted = true
    } finally {
        active.remove(c)
        // Keep a good connection open for the next chunk.
        if (!accepted) c.disconnect()
    }
    return true
}

/**
 * Runs 4 connections for 10 s, or until the data share is used. A failed request is retried.
 * Reports the recent speed, bytes so far and progress; returns the average and what led to it.
 */
private suspend fun measure(
    limit: Long,
    sending: Boolean,
    report: (Float, Long) -> Unit,
): Phase = coroutineScope {
    val budget = AtomicLong(limit)
    val done = AtomicLong()
    val failed = AtomicInteger()
    val active: Active = ConcurrentHashMap.newKeySet()
    val loaded = Collections.synchronizedList(mutableListOf<Double>())
    var error: Exception? = null
    val stopped = AtomicBoolean()
    val start = System.nanoTime()
    val jobs = List(4) {
        launch(Dispatchers.IO) {
            var chunk = 64_000L
            var inARow = 0
            while (isActive && !stopped.get() && budget.get() > 0) {
                try {
                    if (sending) {
                        val began = System.nanoTime()
                        if (!upload(chunk, budget, done, active)) break
                        // Small chunks on slow links so they don't time out, bigger ones on fast links.
                        val took = (System.nanoTime() - began) / 1_000_000
                        if (took < 500) chunk = minOf(chunk * 2, MB) else if (took > 2000) chunk = maxOf(chunk / 2, 32_000L)
                    } else {
                        download(budget, done, active)
                    }
                    inARow = 0
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (stopped.get() || !isActive) break
                    error = e
                    failed.incrementAndGet()
                    chunk = maxOf(chunk / 2, 32_000L)
                    if (++inARow >= 5) break
                    delay(300)
                }
            }
        }
    }
    val pinger = launch(Dispatchers.IO) {
        var first = true
        while (isActive && !stopped.get()) {
            delay(500)
            try {
                val t = roundTrip(active)
                // The first one opens a new connection, so it is left out.
                if (!first && !stopped.get()) loaded.add(t)
                first = false
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }
    }
    // Upload arrives in whole chunks, so its recent speed needs a longer window.
    val window = if (sending) 2f else 1f
    val history = ArrayDeque(listOf(0f to 0L))
    val samples = mutableListOf<Float>()
    var time = 0f
    var bytes = 0L
    var warmTime = 0f
    var warmBytes = 0L
    var seenTime = 0f
    var ticks = 0
    try {
        while (time < SECONDS && !jobs.all { it.isCompleted }) {
            delay(100)
            time = (System.nanoTime() - start) / 1e9f
            val now = done.get()
            if (now > bytes) seenTime = time
            bytes = now
            // Leave the first second out of the download average while the connections speed up.
            if (warmTime == 0f && time >= 1f) { warmTime = time; warmBytes = bytes }
            history.addLast(time to bytes)
            while (history.size > 2 && time - history[1].first >= window) history.removeFirst()
            val (oldTime, oldBytes) = history.first()
            val recent = (bytes - oldBytes) * 8 / (time - oldTime) / MB
            if (++ticks % 5 == 0) samples.add(recent)
            report(recent, bytes)
        }
    } finally {
        stopped.set(true)
        jobs.forEach { it.cancel() }
        pinger.cancel()
        // Cutting a connection is network work, so it stays off the main thread.
        Dispatchers.IO.asExecutor().execute { active.toList().forEach { runCatching { it.disconnect() } } }
    }
    if (bytes == 0L) throw IOException(error?.message ?: "No data received")
    val average = when {
        sending -> bytes * 8 / seenTime / MB
        warmTime > 0f && time - warmTime > 0.5f -> (bytes - warmBytes) * 8 / (time - warmTime) / MB
        else -> bytes * 8 / time / MB
    }
    if (samples.isEmpty()) samples.add(average)
    Phase(average, samples.max(), bytes, time, failed.get(), samples, loaded.toList().median())
}

@Composable
fun SpeedPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = context.getSharedPreferences("speed", Context.MODE_PRIVATE)
    val scope = rememberCoroutineScope()
    var cap by rememberSaveable { mutableIntStateOf(200) }
    var job by remember { mutableStateOf<Job?>(null) }
    var phase by remember { mutableStateOf("Ready") }
    var live by remember { mutableFloatStateOf(0f) }
    var details by remember { mutableStateOf(Details()) }
    var inBytes by remember { mutableStateOf(prefs.getBoolean("bytes", false)) }
    var used by remember { mutableLongStateOf(0L) }
    var down by remember { mutableStateOf("–") }
    var up by remember { mutableStateOf("–") }
    var ping by remember { mutableStateOf("–") }
    var jitter by remember { mutableStateOf("–") }
    var last by remember { mutableStateOf(prefs.getString("last", null) ?: "No previous result") }
    val colors = MaterialTheme.colorScheme

    fun start() {
        down = "–"; up = "–"; ping = "–"; jitter = "–"
        live = 0f; used = 0
        val limit = cap * MB
        val mode = if (cap == 200) "Full" else "Lite"
        job = scope.launch {
            try {
                details = connection(context).copy(
                    time = SimpleDateFormat("d MMM, HH:mm", Locale.US).format(Date()), mode = mode,
                )
                phase = "Testing ping"
                val (ip, server) = trace()
                details = details.copy(ip = ip, server = server)
                val latency = ping()
                details = details.copy(latency = latency)
                ping = "${latency.median}"; jitter = "${latency.jitter}"
                phase = "Testing download"
                val d = measure(limit * 3 / 4, false) { s, bytes -> live = s; used = bytes }
                details = details.copy(down = d)
                down = speedText(d.average)
                phase = "Testing upload"
                live = 0f
                var failure: String? = null
                try {
                    val u = measure(limit / 4, true) { s, bytes -> live = s; used = d.bytes + bytes }
                    details = details.copy(up = u)
                    up = speedText(u.average)
                } catch (e: IOException) {
                    up = "Failed"
                    failure = e.message ?: e.javaClass.simpleName
                }
                live = d.average
                phase = failure?.let { "Upload failed: $it" } ?: "Results"
                last = "Last result: $down down, ${if (failure == null) "$up up" else "upload failed"}"
                prefs.edit().putString("last", last).apply()
            } catch (e: IOException) {
                live = 0f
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
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { PageHeader("Speed test", onBack) }
            UnitToggle(inBytes) { inBytes = it; prefs.edit().putBoolean("bytes", it).apply() }
        }
        Column(Modifier.padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(phase, color = if ("failed" in phase) colors.error else colors.primary,
                style = MaterialTheme.typography.labelLarge)
            Speedometer(live, inBytes)
            Text(if (used > 0) "${used / MB} of $cap MB used" else "Uses up to $cap MB of data",
                Modifier.padding(top = 8.dp), color = colors.onSurfaceVariant)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Result(R.drawable.ph_download_simple, "Download", details.down?.let { speedText(it.average, inBytes) } ?: down, Modifier.weight(1f))
            Result(R.drawable.ph_upload_simple, "Upload", details.up?.let { speedText(it.average, inBytes) } ?: up, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Result(R.drawable.ph_timer, "Ping, ms", ping, Modifier.weight(1f))
            Result(R.drawable.ph_wave_sine, "Jitter, ms", jitter, Modifier.weight(1f))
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
                if (running == null) start() else { running.cancel(); phase = "Stopped"; live = 0f }
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Violet, contentColor = Color.Black),
        ) {
            Ph(if (job == null) R.drawable.ph_play else R.drawable.ph_stop)
            Spacer(Modifier.width(8.dp))
            Text(if (job == null) "Start test" else "Stop")
        }
        Text(if (inBytes) lastInBytes(last) else last, Modifier.align(Alignment.CenterHorizontally), color = colors.onSurfaceVariant)
        DetailedResults(details, inBytes)
    }
}

/** Takes Mbps and writes it in the chosen unit: 8 megabits make 1 megabyte. */
fun speedText(mbps: Float, inBytes: Boolean = false): String {
    val value = if (inBytes) mbps / 8 else mbps
    return if (value < 10f) String.format(Locale.US, "%.1f", value) else "${value.roundToInt()}"
}

fun unitName(inBytes: Boolean) = if (inBytes) "MB/s" else "Mbps"

/** The saved line is kept in Mbps, so its numbers are converted for display. */
private fun lastInBytes(line: String) =
    Regex("""\d+(\.\d+)?""").replace(line) { speedText(it.value.toFloat(), true) }

@Composable
private fun UnitToggle(inBytes: Boolean, onChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.background(colors.surfaceContainer, RoundedCornerShape(50)).padding(2.dp)) {
        listOf(false, true).forEach { value ->
            val chosen = inBytes == value
            TextButton(
                onClick = { onChange(value) },
                contentPadding = PaddingValues(horizontal = 12.dp),
                colors = ButtonDefaults.textButtonColors(
                    containerColor = if (chosen) colors.secondaryContainer else Color.Transparent,
                    contentColor = if (chosen) colors.onSecondaryContainer else colors.onSurface,
                ),
            ) { Text(unitName(value)) }
        }
    }
}

// Evenly spaced on the dial, so low speeds stay readable and 5G speeds still fit.
private val BIT_TICKS = listOf(0, 10, 50, 100, 250, 500, 1000)
private val BYTE_TICKS = listOf(0, 1, 5, 10, 25, 50, 125)

private fun dialFraction(speed: Float, ticks: List<Int>): Float {
    val i = ticks.indexOfLast { speed >= it }.coerceAtLeast(0)
    if (i == ticks.lastIndex) return 1f
    return (i + (speed - ticks[i]) / (ticks[i + 1] - ticks[i])) / ticks.lastIndex
}

/** Semicircular gradient dial that fills with the live speed. */
@Composable
private fun Speedometer(mbps: Float, inBytes: Boolean) {
    val ticks = if (inBytes) BYTE_TICKS else BIT_TICKS
    val colors = MaterialTheme.colorScheme
    val accent = colors.primary
    val isDark = colors.background.luminance() < 0.5f
    val tail = if (isDark) Color(0xFF3A2A6E) else Color(0xFFD9CEF5)
    val head = if (isDark) Color.White else Color(0xFF3A2A6E)
    val rail = colors.onSurface.copy(alpha = 0.22f)
    // One eased value drives both the arc and the number, so they move together.
    val shown by animateFloatAsState(mbps, spring(stiffness = 60f), label = "speed")
    val value = shown.coerceAtLeast(0f)
    val fraction = dialFraction(if (inBytes) value / 8 else value, ticks)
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
                // Turned so the gradient starts just before the arc and ends at its moving head.
                val lead = 8f
                val sweep = 180f * fraction
                val from = lead / 360f
                val to = (lead + sweep) / 360f
                val brush = Brush.sweepGradient(
                    0f to tail, from to tail, (from + to) / 2 to accent, to to head, 1f to head,
                    center = center,
                )
                rotate(180f - lead, center) {
                    drawArc(brush, lead, sweep, false, topLeft, arc, style = style)
                }
            }
            ticks.forEachIndexed { i, tick ->
                val angle = PI * (1 + i.toDouble() / ticks.lastIndex)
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
            MorphingNumber(mbps, inBytes)
            Text(unitName(inBytes), color = colors.onSurfaceVariant)
        }
    }
}

/** Each digit that changes blurs and melts into the next one. */
@Composable
private fun MorphingNumber(mbps: Float, inBytes: Boolean) {
    val latest by rememberUpdatedState(mbps)
    var shown by remember { mutableStateOf("0") }
    // Sample a few times a second so every morph has time to finish.
    // Restarts on a unit change, so the number updates at once.
    LaunchedEffect(inBytes) {
        while (true) {
            shown = if (latest < 0.05f) "0" else speedText(latest, inBytes)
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
private fun Result(icon: Int, title: String, value: String, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.background(colors.surfaceContainer, RoundedCornerShape(20.dp)).padding(16.dp, 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            CompositionLocalProvider(LocalContentColor provides colors.onSurfaceVariant) { Ph(icon) }
            Text(title, color = colors.onSurfaceVariant)
        }
        Text(value, color = colors.onSurface, style = MaterialTheme.typography.headlineSmall)
    }
}
