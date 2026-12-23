package com.davidlang.wifimapper

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.SharedPreferences
import android.database.Cursor
import android.graphics.Color
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import java.io.BufferedWriter
import java.io.File
import java.util.concurrent.BlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject

private const val QA_SETTINGS = "/storage/emulated/0/Download/wifi-mapper-test/settings.json"
private const val QA_SOCKET = "wifi-mapper-qa"
private const val QA_STEPS = 1000

class QaInit : ContentProvider() {
    override fun onCreate(): Boolean {
        val harness = QaHarness()
        QaBridge.hooks = harness
        harness.startSocket()
        return true
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}

private class Work(
    val time: Long,
    val seq: Long,
    val kind: String,
    val eventKind: String?,
    val json: String?,
    val run: Runnable?,
    val main: Boolean,
)

class QaHarness : QaHooks {
    private val gate = Object()
    private val commandLock = Object()
    private val work = ArrayList<Work>()
    private var seq = 0L
    @Volatile private var mono: Long = 0L
    @Volatile private var originSet = false
    private var originMono = 0L
    private var originWall = 0L
    @Volatile private var waiting: String? = null
    @Volatile private var fatal: String? = null
    @Volatile private var clientOut: BufferedWriter? = null
    private val fatalGate = Object()
    private val wakeLock = Object()
    private val wakes = java.util.IdentityHashMap<Object, Int>()
    private var app: WifiMapperApp? = null
    private var activity: RecordingActivity? = null
    private var caps = RunInfo(
        wifi = true,
        wifi6ghz = true,
        rtt = true,
        uwb = true,
        bleScan = true,
        gnssMeasurements = true,
        barometer = true,
        stepCounter = true,
        rotationVector = true,
        arcore = "SUPPORTED_INSTALLED",
        locationServices = true,
        uwbAzimuth = true,
        uwbElevation = true,
    )
    private var association: Association? = null
    private val answers = HashMap<String, JSONObject>()
    private val settingsJson = JSONObject()
    private val settings = QaSettingsStore(settingsJson) { writeSettings() }
    private val dispatcher = HarnessDispatcher()
    private val progress = Object()
    private val executorThreads = HashSet<Thread>()
    private var executorActive = 0
    private var executorParked = 0
    @Volatile private var heldPrompt: String? = null

    fun startSocket() {
        val server = try {
            LocalServerSocket(QA_SOCKET)
        } catch (_: Throwable) {
            return
        }
        Thread({
            while (true) {
                val client = try {
                    server.accept()
                } catch (_: Throwable) {
                    return@Thread
                }
                Thread({ serve(client) }, "qa-client").start()
            }
        }, "qa-socket").start()
    }

    private fun serve(client: LocalSocket) {
        client.use { socket ->
            val reader = socket.inputStream.bufferedReader(Charsets.UTF_8)
            val writer = socket.outputStream.bufferedWriter(Charsets.UTF_8)
            val pending = synchronized(commandLock) {
                clientOut = writer
                fatal
            }
            if (pending != null) {
                writeLine(writer, pending)
                Process.killProcess(Process.myPid())
                return
            }
            while (true) {
                val line = try {
                    reader.readLine()
                } catch (_: Throwable) {
                    null
                } ?: break
                val reply = synchronized(commandLock) { command(line) }
                writeLine(writer, reply)
            }
        }
    }

    private fun writeLine(writer: BufferedWriter, line: String) {
        try {
            writer.write(line)
            writer.newLine()
            writer.flush()
        } catch (_: Throwable) {
        }
    }

    override fun onAppCreate(app: WifiMapperApp) {
        this.app = app
        loadSettings(app)
    }

    private fun loadSettings(app: WifiMapperApp) {
        val file = File(QA_SETTINGS)
        val text = try {
            if (file.isFile) file.readText(Charsets.UTF_8) else null
        } catch (_: Throwable) {
            null
        }
        if (text.isNullOrBlank()) {
            failDirectory()
            return
        }
        val parsed = try {
            JSONObject(text)
        } catch (_: Throwable) {
            failDirectory()
            return
        }
        synchronized(settingsJson) {
            val keys = settingsJson.keys().asSequence().toList()
            for (key in keys) settingsJson.remove(key)
            val incoming = parsed.keys()
            while (incoming.hasNext()) {
                val key = incoming.next()
                if (!qaSecret(key)) settingsJson.put(key, parsed.get(key))
            }
        }
        val dir = settingsJson.optString("recordingDirectory", "")
        if (dir.isBlank()) {
            failDirectory()
            return
        }
        val folder = File(dir)
        if (!folder.isDirectory && !folder.mkdirs()) {
            failDirectory()
            return
        }
        app.runs.bind(FileFolder(folder), folder)
        app.recorder.nameFormat = WalkSettings.walkNameFormat(app)
        writeSettings()
    }

    private fun failDirectory() {
        app?.runs?.dropStore()
        val line = "error recordingDirectory"
        val out = synchronized(commandLock) {
            fatal = line
            clientOut
        }
        if (out != null) {
            writeLine(out, line)
            Process.killProcess(Process.myPid())
        }
        synchronized(fatalGate) {
            while (true) {
                try {
                    fatalGate.wait()
                } catch (_: InterruptedException) {
                }
            }
        }
    }

    private fun writeSettings() {
        val file = File(QA_SETTINGS)
        val parent = file.parentFile ?: return
        if (!parent.isDirectory && !parent.mkdirs()) return
        val text = synchronized(settingsJson) {
            val copy = JSONObject()
            val keys = settingsJson.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (!qaSecret(key)) copy.put(key, settingsJson.get(key))
            }
            copy.toString()
        }
        val tmp = File(parent, "settings.json.tmp")
        try {
            tmp.writeText(text, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(text, Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Throwable) {
        }
    }

    override fun settingsStore(): SharedPreferences = settings

    override fun wallMs(): Long = if (!originSet) 0L else originWall + (mono - originMono)
    override fun monoMs(): Long = mono
    override fun monoNs(): Long = mono * 1_000_000L
    override fun uptimeMs(): Long = mono
    override fun nanoTime(): Long = mono * 1_000_000L

    override fun post(handler: Handler, r: Runnable) {
        schedule(mono, r, handler.looper == Looper.getMainLooper())
    }

    override fun post(view: View, r: Runnable) {
        schedule(mono, r, true)
    }

    override fun postDelayed(handler: Handler, r: Runnable, delayMs: Long) {
        schedule(mono + delayMs.coerceAtLeast(0L), r, handler.looper == Looper.getMainLooper())
    }

    override fun postDelayed(view: View, r: Runnable, delayMs: Long) {
        schedule(mono + delayMs.coerceAtLeast(0L), r, true)
    }

    override fun removeCallbacks(handler: Handler, r: Runnable) {
        synchronized(gate) { work.removeAll { it.run === r } }
    }

    override fun removeCallbacks(view: View, r: Runnable) {
        synchronized(gate) { work.removeAll { it.run === r } }
    }

    override fun sleep(ms: Long) {
        if (ms <= 0L) return
        val poke = Object()
        schedule(mono + ms, Runnable { signalWake(poke) }, false)
        parkExecutor()
        try {
            synchronized(poke) {
                while (!takeWake(poke)) {
                    try {
                        poke.wait()
                    } catch (_: InterruptedException) {
                    }
                }
            }
        } finally {
            unparkExecutor()
        }
    }

    override fun wait(lock: Object) {
        parkExecutor()
        try {
            lock.wait()
        } finally {
            unparkExecutor()
        }
    }

    override fun wait(lock: Object, timeoutMs: Long) {
        if (timeoutMs <= 0L) return
        val item = schedule(mono + timeoutMs, Runnable { signalWake(lock) }, false)
        parkExecutor()
        try {
            synchronized(lock) {
                if (!takeWake(lock)) {
                    try {
                        lock.wait()
                    } catch (_: InterruptedException) {
                    }
                    takeWake(lock)
                }
            }
        } finally {
            unparkExecutor()
            synchronized(gate) { work.remove(item) }
        }
    }

    override fun wait(lock: Object, timeoutMs: Long, nanos: Int) {
        val extra = if (nanos > 0) 1L else 0L
        wait(lock, timeoutMs + extra)
    }

    override fun <T> poll(queue: BlockingQueue<T>, timeoutMs: Long): T? {
        queue.poll()?.let { return it }
        if (timeoutMs <= 0L) return null
        val deadline = mono + timeoutMs
        val poke = Object()
        val timer = schedule(deadline, Runnable { signalWake(poke) }, false)
        parkExecutor()
        try {
            synchronized(poke) {
                while (true) {
                    queue.poll()?.let { return it }
                    if (mono >= deadline) return null
                    if (takeWake(poke)) {
                        queue.poll()?.let { return it }
                        if (mono >= deadline) return null
                        continue
                    }
                    try {
                        poke.wait(50L)
                    } catch (_: InterruptedException) {
                    }
                }
            }
        } finally {
            unparkExecutor()
            synchronized(gate) { work.remove(timer) }
        }
    }

    /** A wake that arrives before [lock]'s waiter is counted under that same lock. */
    private fun signalWake(lock: Object) {
        synchronized(lock) {
            synchronized(wakeLock) {
                wakes[lock] = (wakes[lock] ?: 0) + 1
            }
            lock.notifyAll()
        }
    }

    /** Caller holds [lock]. One remembered wake is consumed, or false when none is waiting. */
    private fun takeWake(lock: Object): Boolean {
        synchronized(wakeLock) {
            val count = wakes[lock] ?: return false
            if (count <= 1) wakes.remove(lock) else wakes[lock] = count - 1
            return true
        }
    }

    override fun executor(real: ExecutorService): ExecutorService = HarnessExecutor(real)

    override fun launch(scope: CoroutineScope, block: suspend CoroutineScope.() -> Unit): Job {
        val job = SupervisorJob(scope.coroutineContext[Job])
        return CoroutineScope(job + dispatcher).launch(block = block)
    }

    override suspend fun delay(ms: Long) {
        if (ms <= 0L) return
        suspendCancellableCoroutine { cont ->
            val item = schedule(mono + ms, Runnable {
                if (cont.isActive) cont.resume(Unit)
            }, false)
            cont.invokeOnCancellation { synchronized(gate) { work.remove(item) } }
        }
    }

    override suspend fun <T> withTimeout(ms: Long, block: suspend CoroutineScope.() -> T): T {
        return coroutineScope {
            val timeout = launch {
                delay(ms)
                throw CancellationException("timeout")
            }
            try {
                block()
            } finally {
                timeout.cancel()
            }
        }
    }

    override fun showMarker(activity: Activity) {
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val label = TextView(activity)
        label.text = "TEST"
        label.setTextColor(Color.WHITE)
        label.setBackgroundColor(Color.parseColor("#E85D04"))
        label.setPadding(28, 10, 28, 10)
        val lp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END,
        )
        lp.topMargin = 8
        lp.marginEnd = 8
        root.addView(label, lp)
    }

    override fun attach(activity: RecordingActivity) {
        this.activity = activity
    }

    override fun capabilities(): RunInfo = caps
    override fun association(): Association? = association

    override fun takeAnswer(what: String): JSONObject? = synchronized(answers) { answers.remove(what) }

    override fun answerQueued(what: String): Boolean {
        synchronized(answers) { if (answers.containsKey(what)) return true }
        synchronized(gate) {
            return work.any { item ->
                if (item.kind != "event" || item.eventKind != "answer") return@any false
                try {
                    JSONObject(item.json ?: return@any false).optString("what") == what
                } catch (_: Throwable) {
                    false
                }
            }
        }
    }

    override fun noteWaiting(what: String) {
        if (waiting == null) waiting = what
    }

    override fun clearPrompt(what: String) {
        if (waiting == what) waiting = null
    }

    override fun holdPrompt(what: String) {
        heldPrompt = what
    }

    override fun releasePrompt(what: String) {
        if (heldPrompt == what) heldPrompt = null
        if (waiting == what) waiting = null
    }

    private fun schedule(time: Long, run: Runnable, main: Boolean): Work {
        val item = Work(time, nextSeq(), "timer", null, null, run, main)
        synchronized(gate) { work.add(item) }
        synchronized(progress) { progress.notifyAll() }
        return item
    }

    private fun nextSeq(): Long = synchronized(gate) { ++seq }

    private fun publish() {
        try {
            com.davidlang.walkformat.Engine.setFakeMonoMs(mono, true)
        } catch (_: Throwable) {
        }
    }

    private fun command(line: String): String {
        val pending = fatal
        if (pending != null) return pending
        val text = line.trim()
        waiting = null
        return when {
            text == "peek" -> peek()
            text == "run-idle" -> runIdle()
            text == "run-next" -> runNext()
            text.startsWith("run-until ") -> runUntil(text.removePrefix("run-until ").trim())
            text.startsWith("origin ") -> origin(text.removePrefix("origin ").trim())
            text.startsWith("queue ") -> queue(text.removePrefix("queue ").trim())
            else -> "error unknown command"
        }
    }

    private fun origin(rest: String): String {
        val parts = rest.split(Regex("\\s+"))
        if (parts.size < 2) return "error origin"
        val start = parts[0].toLongOrNull() ?: return "error origin"
        val wall = parts[1].toLongOrNull() ?: return "error origin"
        originMono = start
        originWall = wall
        mono = start
        originSet = true
        publish()
        return "ok $mono"
    }

    private fun queue(rest: String): String {
        if (!originSet) return "error no origin"
        val parts = rest.split(Regex("\\s+"), limit = 3)
        if (parts.size < 3) return "error queue"
        val time = parts[0].toLongOrNull() ?: return "error queue"
        if (time < mono) return "error event is before the clock"
        val item = Work(time, nextSeq(), "event", parts[1], parts[2], null, true)
        synchronized(gate) { work.add(item) }
        synchronized(progress) { progress.notifyAll() }
        return "ok $mono"
    }

    private fun requireOrigin(): String? = if (originSet) null else "error no origin"

    private fun runIdle(): String {
        requireOrigin()?.let { return it }
        val status = drain()
        if (status != null) return status
        val held = heldPrompt
        if (held != null && !answerDue(held)) return "waiting $mono $held"
        releaseScan()
        return "ok $mono"
    }

    private fun runNext(): String {
        requireOrigin()?.let { return it }
        val next = synchronized(gate) { work.filter { it.time > mono }.minOfOrNull { it.time } }
        if (next == null) return runIdle()
        return runUntil(next.toString())
    }

    private fun runUntil(arg: String): String {
        requireOrigin()?.let { return it }
        val target = arg.toLongOrNull() ?: return "error run-until"
        if (target < mono) return "error time is before the clock"
        while (true) {
            val status = drain()
            if (status != null) return status
            val held = heldPrompt
            val answerAt = if (held != null) answerTime(held) else null
            if (held != null && !answerDue(held) && (answerAt == null || answerAt > target)) {
                return "waiting $mono $held"
            }
            val next = synchronized(gate) { work.filter { it.time > mono }.minOfOrNull { it.time } }
            if (next == null || next > target) {
                mono = target
                publish()
                val done = drain()
                if (done != null) return done
                val still = heldPrompt
                if (still != null && !answerDue(still)) return "waiting $mono $still"
                releaseScan()
                return "ok $mono"
            }
            mono = next
            publish()
        }
    }

    private fun peek(): String {
        requireOrigin()?.let { return it }
        val next = synchronized(gate) { work.filter { it.time >= mono }.minOfOrNull { it.time } }
        return "ok ${next ?: mono}"
    }

    private fun drain(): String? {
        var steps = 0
        var ran = false
        while (true) {
            if (executorBusy()) {
                awaitProgress()
                continue
            }
            val blocked = stopForPrompt()
            val next = dueWork()
            if (blocked != null) {
                val handoff = dueHandoff()
                if (handoff != null) {
                    if (steps >= QA_STEPS) return "not-finished $mono"
                    synchronized(gate) { work.remove(handoff) }
                    steps++
                    ran = true
                    runWork(handoff)
                    continue
                }
                if (ran) {
                    ran = false
                    if (!confirmIdle()) continue
                    continue
                }
                if (executorBusy()) continue
                return "waiting $mono $blocked"
            }
            if (next == null) {
                if (ran && !confirmIdle()) continue
                if (stopForPrompt() != null || executorBusy() || dueWork() != null) continue
                return null
            }
            if (steps >= QA_STEPS) return "not-finished $mono"
            synchronized(gate) { work.remove(next) }
            steps++
            ran = true
            runWork(next)
        }
    }

    private fun dueWork(): Work? = synchronized(gate) {
        work.filter { it.time <= mono }.minByOrNull { it.seq }
    }

    private fun dueHandoff(): Work? = synchronized(gate) {
        work.filter { it.time <= mono && it.kind != "event" }.minByOrNull { it.seq }
    }

    private fun stopForPrompt(): String? {
        val held = heldPrompt
        if (held != null && !answerQueued(held)) return held
        if (app?.recorder?.promptOpen == true && !answerQueued("level")) return "level"
        val noted = waiting
        if (!noted.isNullOrEmpty() && noted != held && !answerQueued(noted)) return noted
        return null
    }

    private fun answerWhat(item: Work): String? {
        val body = item.json ?: return null
        return try {
            JSONObject(body).optString("what").takeIf { it.isNotEmpty() }
        } catch (_: Throwable) {
            null
        }
    }

    private fun answerTime(what: String): Long? = synchronized(gate) {
        work.filter { it.kind == "event" && it.eventKind == "answer" && answerWhat(it) == what }
            .minOfOrNull { it.time }
    }

    private fun answerDue(what: String): Boolean {
        if (synchronized(answers) { answers.containsKey(what) }) return true
        return synchronized(gate) {
            work.any { it.time <= mono && it.kind == "event" && it.eventKind == "answer" && answerWhat(it) == what }
        }
    }

    private fun rttQueued(): Boolean = synchronized(gate) {
        work.any { it.kind == "event" && it.eventKind == "rtt" }
    }

    private fun releaseScan() {
        if (rttQueued()) return
        try {
            app?.hub?.finishInjectedScan()
        } catch (_: Throwable) {
        }
    }

    private fun executorBusy(): Boolean = synchronized(progress) { executorActive > executorParked }

    private fun awaitProgress() {
        synchronized(progress) {
            if (executorActive > executorParked) {
                try {
                    progress.wait(50)
                } catch (_: InterruptedException) {
                }
            }
        }
    }

    private fun confirmIdle(): Boolean {
        if (executorBusy()) return false
        if (synchronized(progress) { executorActive } == 0) return true
        synchronized(progress) {
            try {
                progress.wait(30)
            } catch (_: InterruptedException) {
            }
        }
        return !executorBusy()
    }

    private fun parkExecutor() {
        val thread = Thread.currentThread()
        synchronized(progress) {
            if (!executorThreads.contains(thread)) return
            executorParked++
            progress.notifyAll()
        }
    }

    private fun unparkExecutor() {
        val thread = Thread.currentThread()
        synchronized(progress) {
            if (!executorThreads.contains(thread)) return
            if (executorParked > 0) executorParked--
            progress.notifyAll()
        }
    }

    private fun beginExecutor(real: ExecutorService, command: Runnable) {
        synchronized(progress) { executorActive++ }
        try {
            real.execute {
                val thread = Thread.currentThread()
                synchronized(progress) { executorThreads.add(thread) }
                try {
                    command.run()
                } finally {
                    synchronized(progress) {
                        executorThreads.remove(thread)
                        executorActive--
                        if (executorParked > executorActive) executorParked = executorActive.coerceAtLeast(0)
                        progress.notifyAll()
                    }
                }
            }
        } catch (_: Throwable) {
            synchronized(progress) {
                executorActive--
                progress.notifyAll()
            }
        }
    }

    private fun runWork(item: Work) {
        val body = Runnable {
            if (item.kind == "event") applyEvent(item.eventKind.orEmpty(), item.json.orEmpty())
            else item.run?.run()
        }
        if (!item.main || Looper.myLooper() == Looper.getMainLooper()) {
            body.run()
            return
        }
        val done = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                body.run()
            } finally {
                done.countDown()
            }
        }
        done.await()
    }

    private fun applyEvent(kind: String, json: String) {
        val body = try {
            JSONObject(json)
        } catch (_: Throwable) {
            JSONObject()
        }
        when (kind) {
            "answer" -> {
                val what = body.optString("what")
                if (what.isNotEmpty()) synchronized(answers) { answers[what] = body }
                activity?.runHarnessAnswer(body)
                if (what.isNotEmpty()) {
                    synchronized(answers) { answers.remove(what) }
                    clearPrompt(what)
                }
            }
            "press" -> activity?.runHarnessPress(body.optString("control"), body)
            "capabilities" -> caps = parseCaps(body)
            else -> deliver(kind, body)
        }
    }

    private fun deliver(kind: String, body: JSONObject) {
        val hub = app?.hub
        val screen = activity
        when (kind) {
            "arcore" -> hub?.let { it.ar = arFixOf(body) }
            "steps" -> hub?.deliverSteps(body.optLong("raw", body.optLong("steps", 0L)))
            "accel" -> hub?.deliverAccel(
                timeNs = body.optLongOrNull("timeNs") ?: body.optLongOrNull("time_ns") ?: AppClock.monoNs(),
                x = body.optDouble("x", 0.0),
                y = body.optDouble("y", 0.0),
                z = body.optDouble("z", 0.0),
            )
            "gyro" -> hub?.deliverGyro(
                timeNs = body.optLongOrNull("timeNs") ?: body.optLongOrNull("time_ns") ?: AppClock.monoNs(),
                x = body.optDouble("x", 0.0),
                y = body.optDouble("y", 0.0),
                z = body.optDouble("z", 0.0),
            )
            "heading", "compass" -> {
                quaternionOf(body)?.let {
                    val frame = body.optStringOrNull("orientFrame") ?: body.optStringOrNull("orient_frame") ?: "magnetic"
                    hub?.notePhoneOrientation(it, frame)
                }
                hub?.deliverHeading(
                    body.optDouble("heading", 0.0),
                    if (body.has("accuracy")) body.optDouble("accuracy") else null,
                    if (body.has("phoneTopYaw")) body.optDouble("phoneTopYaw") else null,
                    if (body.has("phoneTopUp")) body.optDouble("phoneTopUp") else null,
                )
            }
            "magnetic", "barometer_field" -> hub?.deliverField(body.optDouble("ut", body.optDouble("fieldUt", 0.0)))
            "barometer", "baro" -> hub?.deliverPressure(
                body.optDouble("tSeconds", 0.0),
                body.optDouble("hpa", body.optDouble("pressure", 0.0)),
            )
            "gps" -> hub?.deliverGps(fixOf(body))
            "gnss" -> hub?.deliverGnss(gnssOf(body))
            "correction" -> hub?.deliverCorrection(fixOf(body))
            "wifi", "scan" -> hub?.deliverWifi(body)
            "finish_scan" -> hub?.finishInjectedScan()
            "association" -> {
                val parsed = associationOf(body)
                association = parsed
                hub?.deliverAssociation(parsed)
            }
            "rtt" -> hub?.deliverRtt(body)
            "ble" -> hub?.deliverBle(bleOf(body))
            "screen" -> hub?.deliverScreen(body.optString("reason", body.optString("state", "screen_on")))
            "uwb" -> {
                quaternionOf(body)?.let {
                    val frame = body.optStringOrNull("orientFrame") ?: body.optStringOrNull("orient_frame") ?: "magnetic"
                    hub?.notePhoneOrientation(it, frame)
                }
                hub?.onUwbSighting(uwbOf(body))
            }
            "uwb_ranging" -> hub?.onUwbRanging(body.optBoolean("ranging", true))
            "uwb_probe" -> hub?.onUwbProbeDone(body.optString("address"))
            "uwb_peer" -> hub?.deliverPeer(body.optString("hello", body.optString("address")), body.optBoolean("present", true))
            "ebyte" -> hub?.deliverEbyte(ModuleRange.parse(body))
            "module" -> hub?.deliverModule(ModuleNote.parse(body), body.optStringOrNull("notice"))
            "lldp" -> hub?.deliverLldp(LldpId(body.optStringOrNull("chassis"), body.optStringOrNull("port"), body.optStringOrNull("system")))
            "dhcp" -> hub?.deliverDhcp(body)
            "nfc" -> screen?.deliverNfc(body.optString("uid"), body.optString("label", body.optString("uid")))
            "qr" -> screen?.deliverQr(body.optString("text"))
            else -> Unit
        }
    }

    private fun parseCaps(body: JSONObject): RunInfo {
        fun b(name: String, current: Boolean?) = if (body.has(name)) body.optBoolean(name) else current
        fun s(name: String, current: String?) = if (body.has(name)) body.optStringOrNull(name) else current
        return caps.copy(
            wifi = b("wifi", caps.wifi),
            wifi6ghz = b("wifi6ghz", caps.wifi6ghz),
            rtt = b("rtt", caps.rtt),
            uwb = b("uwb", caps.uwb),
            bleScan = b("bleScan", caps.bleScan),
            gnssMeasurements = b("gnssMeasurements", caps.gnssMeasurements),
            barometer = b("barometer", caps.barometer),
            stepCounter = b("stepCounter", caps.stepCounter),
            rotationVector = b("rotationVector", caps.rotationVector),
            arcore = s("arcore", caps.arcore),
            locationServices = b("locationServices", caps.locationServices),
            deviceLabel = s("deviceLabel", caps.deviceLabel),
            uwbAzimuth = b("uwbAzimuth", caps.uwbAzimuth),
            uwbElevation = b("uwbElevation", caps.uwbElevation),
        )
    }

    private inner class HarnessDispatcher : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            schedule(mono, block, false)
        }
    }

    private inner class HarnessExecutor(private val real: ExecutorService) : java.util.concurrent.AbstractExecutorService() {
        private val stopped = AtomicBoolean(false)
        override fun execute(command: Runnable) {
            val pool = real
            schedule(mono, Runnable { beginExecutor(pool, command) }, false)
        }
        override fun shutdown() {
            stopped.set(true)
        }
        override fun shutdownNow(): List<Runnable> {
            stopped.set(true)
            return emptyList()
        }
        override fun isShutdown(): Boolean = stopped.get()
        override fun isTerminated(): Boolean = false
        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
    }
}

private fun qaSecret(key: String): Boolean {
    val name = key.lowercase()
    if (name.contains("password") || name.contains("credential")) return true
    if (name == "username" || name == "ntrip_username" || name == "ntrip_password") return true
    if (name.startsWith("ntrip_acct_")) return true
    return false
}

private fun arFixOf(body: JSONObject): ArFix {
    val pose = body.optJSONObject("pose") ?: body
    return ArFix(
        tracking = body.optString("tracking", "TRACKING"),
        generation = body.optInt("generation", 1),
        pose = ArPose(
            tx = pose.optDouble("tx", 0.0),
            ty = pose.optDouble("ty", 0.0),
            tz = pose.optDouble("tz", 0.0),
            qx = pose.optDouble("qx", 0.0),
            qy = pose.optDouble("qy", 0.0),
            qz = pose.optDouble("qz", 0.0),
            qw = pose.optDouble("qw", 1.0),
        ),
        trackingFailure = body.optStringOrNull("trackingFailure"),
        phoneTopYaw = if (body.has("phoneTopYaw")) body.optDouble("phoneTopYaw") else null,
        phoneTopUp = if (body.has("phoneTopUp")) body.optDouble("phoneTopUp") else null,
    )
}

private fun fixOf(body: JSONObject): Fix = Fix(
    lat = body.optDouble("lat", body.optDouble("latitude", 0.0)),
    lon = body.optDouble("lon", body.optDouble("longitude", 0.0)),
    accuracyM = body.optDoubleOrNull("accuracyM") ?: body.optDoubleOrNull("accuracy_m"),
    altitudeM = body.optDoubleOrNull("altitudeM") ?: body.optDoubleOrNull("altitude_m"),
    speedMps = body.optDoubleOrNull("speedMps") ?: body.optDoubleOrNull("speed_mps"),
    bearingDeg = body.optDoubleOrNull("bearingDeg") ?: body.optDoubleOrNull("bearing_deg"),
    timeMs = body.optLongOrNull("timeMs") ?: body.optLongOrNull("time_ms"),
    verticalAccuracyM = body.optDoubleOrNull("verticalAccuracyM") ?: body.optDoubleOrNull("vertical_accuracy_m"),
    speedAccuracyMps = body.optDoubleOrNull("speedAccuracyMps") ?: body.optDoubleOrNull("speed_accuracy_mps"),
    bearingAccuracyDeg = body.optDoubleOrNull("bearingAccuracyDeg") ?: body.optDoubleOrNull("bearing_accuracy_deg"),
    mock = body.optBoolOrNull("mock"),
    source = body.optStringOrNull("source"),
    elapsedRealtimeMs = body.optLongOrNull("elapsedRealtimeMs") ?: body.optLongOrNull("elapsed_realtime_ms"),
    rtcmShiftEastM = body.optDoubleOrNull("rtcmShiftEastM") ?: body.optDoubleOrNull("rtcm_shift_east_m"),
    rtcmShiftNorthM = body.optDoubleOrNull("rtcmShiftNorthM") ?: body.optDoubleOrNull("rtcm_shift_north_m"),
    rtcmShiftUpM = body.optDoubleOrNull("rtcmShiftUpM") ?: body.optDoubleOrNull("rtcm_shift_up_m"),
)

private fun gnssOf(body: JSONObject): GnssFix {
    val sats = LinkedHashMap<String, MutableList<GnssSat>>()
    val rows = body.optJSONArray("sats") ?: JSONArray()
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        val name = row.optString("constellation", "gps")
        sats.getOrPut(name) { ArrayList() }.add(
            GnssSat(
                svid = row.optInt("svid", i + 1),
                signalDbhz = row.optDouble("signalDbhz", row.optDouble("signal_dbhz", 0.0)),
                pseudorangeM = row.optDouble("pseudorangeM", row.optDouble("pseudorange_m", 0.0)),
                pseudorangeRateMps = row.optDouble("pseudorangeRateMps", row.optDouble("pseudorange_rate_mps", 0.0)),
                receivedSvTimeNs = row.optLong("receivedSvTimeNs", row.optLong("received_sv_time_ns", 0L)),
                receivedSvTimeUncertaintyNs = row.optLong(
                    "receivedSvTimeUncertaintyNs",
                    row.optLong("received_sv_time_uncertainty_ns", 0L),
                ),
                state = row.optInt("state", 0),
                timeOffsetNs = row.optDouble("timeOffsetNs", row.optDouble("time_offset_ns", 0.0)),
                used = if (row.has("used")) row.optBoolean("used") else null,
                adrM = row.optDoubleOrNull("adrM") ?: row.optDoubleOrNull("adr_m"),
                adrUncertaintyM = row.optDoubleOrNull("adrUncertaintyM") ?: row.optDoubleOrNull("adr_uncertainty_m"),
                carrierHz = row.optDoubleOrNull("carrierHz") ?: row.optDoubleOrNull("carrier_hz"),
                azimuthDeg = row.optDoubleOrNull("azimuthDeg") ?: row.optDoubleOrNull("azimuth_deg"),
                elevationDeg = row.optDoubleOrNull("elevationDeg") ?: row.optDoubleOrNull("elevation_deg"),
            ),
        )
    }
    return GnssFix(
        timeNanos = body.optLong("timeNanos", 0L),
        fullBiasNanos = body.optLongOrNull("fullBiasNanos"),
        biasNanos = if (body.has("biasNanos")) body.optDouble("biasNanos") else null,
        byConstellation = sats,
    )
}

private fun associationOf(body: JSONObject): Association = Association(
    associated = body.optBoolean("associated", false),
    ssid = body.optStringOrNull("ssid"),
    bssid = body.optStringOrNull("bssid"),
    rssi = body.optIntOrNull("rssi"),
    freqMhz = body.optIntOrNull("freqMhz"),
    dhcpOutcome = body.optStringOrNull("dhcpOutcome"),
    dhcpHostname = body.optStringOrNull("dhcpHostname"),
)

private fun bleOf(body: JSONObject): BleSighting = BleSighting(
    address = body.optString("address"),
    rssi = body.optInt("rssi", 0),
    txPower = body.optIntOrNull("txPower"),
    adv = body.optStringOrNull("adv"),
    eventMonoUs = body.optLongOrNull("eventMonoUs"),
)

private fun quaternionOf(body: JSONObject): PhoneQuaternion? {
    val nested = body.optJSONObject("orient") ?: body.optJSONObject("orientation")
    val src = nested ?: body
    val x = src.optDoubleOrNull("orientQx") ?: src.optDoubleOrNull("orient_qx") ?: src.optDoubleOrNull("qx") ?: if (nested != null) src.optDoubleOrNull("x") else null
    val y = src.optDoubleOrNull("orientQy") ?: src.optDoubleOrNull("orient_qy") ?: src.optDoubleOrNull("qy") ?: if (nested != null) src.optDoubleOrNull("y") else null
    val z = src.optDoubleOrNull("orientQz") ?: src.optDoubleOrNull("orient_qz") ?: src.optDoubleOrNull("qz") ?: if (nested != null) src.optDoubleOrNull("z") else null
    val w = src.optDoubleOrNull("orientQw") ?: src.optDoubleOrNull("orient_qw") ?: src.optDoubleOrNull("qw") ?: if (nested != null) src.optDoubleOrNull("w") else null
    if (x == null || y == null || z == null || w == null) return null
    return PhoneQuaternion(x, y, z, w)
}

private fun uwbOf(body: JSONObject): UwbSighting {
    val orient = quaternionOf(body)
    return UwbSighting(
        address = body.optString("address"),
        distanceM = body.optDoubleOrNull("distanceM") ?: body.optDoubleOrNull("distance_m"),
        rssi = body.optIntOrNull("rssi"),
        azimuthDeg = body.optDoubleOrNull("azimuthDeg") ?: body.optDoubleOrNull("azimuth_deg"),
        elevationDeg = body.optDoubleOrNull("elevationDeg") ?: body.optDoubleOrNull("elevation_deg"),
        heading = body.optDoubleOrNull("heading"),
        orientQx = orient?.x,
        orientQy = orient?.y,
        orientQz = orient?.z,
        orientQw = orient?.w,
        orientFrame = if (orient != null) body.optStringOrNull("orientFrame") ?: body.optStringOrNull("orient_frame") ?: "magnetic" else null,
    )
}

private class QaSettingsStore(
    private val json: JSONObject,
    private val persist: () -> Unit,
) : SharedPreferences {
    override fun getAll(): Map<String, *> = synchronized(json) {
        val out = HashMap<String, Any?>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            out[key] = json.get(key)
        }
        out
    }

    override fun getString(key: String?, def: String?): String? = synchronized(json) {
        if (key == null || !json.has(key) || json.isNull(key)) def else json.optString(key, def)
    }

    override fun getStringSet(key: String?, def: MutableSet<String>?): MutableSet<String>? = synchronized(json) {
        if (key == null || !json.has(key)) return def
        val array = json.optJSONArray(key) ?: return def
        val set = HashSet<String>()
        for (i in 0 until array.length()) set.add(array.optString(i))
        set
    }

    override fun getInt(key: String?, def: Int): Int = synchronized(json) {
        if (key == null || !json.has(key)) def else json.optInt(key, def)
    }

    override fun getLong(key: String?, def: Long): Long = synchronized(json) {
        if (key == null || !json.has(key)) def else json.optLong(key, def)
    }

    override fun getFloat(key: String?, def: Float): Float = synchronized(json) {
        if (key == null || !json.has(key)) def else json.optDouble(key, def.toDouble()).toFloat()
    }

    override fun getBoolean(key: String?, def: Boolean): Boolean = synchronized(json) {
        if (key == null || !json.has(key)) def else json.optBoolean(key, def)
    }

    override fun contains(key: String?): Boolean = synchronized(json) { key != null && json.has(key) }

    override fun edit(): SharedPreferences.Editor = Editor()

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    private inner class Editor : SharedPreferences.Editor {
        private val puts = LinkedHashMap<String, Any?>()
        private var clearAll = false

        override fun putString(key: String?, value: String?): SharedPreferences.Editor {
            if (key != null) puts[key] = value
            return this
        }
        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor {
            if (key != null) puts[key] = values
            return this
        }
        override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
            if (key != null) puts[key] = value
            return this
        }
        override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
            if (key != null) puts[key] = value
            return this
        }
        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
            if (key != null) puts[key] = value
            return this
        }
        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
            if (key != null) puts[key] = value
            return this
        }
        override fun remove(key: String?): SharedPreferences.Editor {
            if (key != null) puts[key] = null
            return this
        }
        override fun clear(): SharedPreferences.Editor {
            clearAll = true
            return this
        }
        override fun commit(): Boolean {
            apply()
            return true
        }
        override fun apply() {
            synchronized(json) {
                if (clearAll) {
                    val keep = json.optString("recordingDirectory", "")
                    val keys = json.keys().asSequence().toList()
                    for (key in keys) json.remove(key)
                    if (keep.isNotEmpty()) json.put("recordingDirectory", keep)
                }
                for ((key, value) in puts) {
                    if (qaSecret(key)) continue
                    if (value == null) {
                        json.remove(key)
                    } else if (value is Set<*>) {
                        val array = JSONArray()
                        for (item in value) array.put(item.toString())
                        json.put(key, array)
                    } else {
                        json.put(key, value)
                    }
                }
            }
            persist()
        }
    }
}
