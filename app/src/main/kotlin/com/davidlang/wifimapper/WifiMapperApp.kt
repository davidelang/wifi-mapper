package com.davidlang.wifimapper

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.ExecutorService

class WifiMapperApp : Application() {
    lateinit var recorder: WalkRecorder
        private set
    lateinit var runs: DirectoryRuns
        private set
    var hub: SourceHub? = null
    /** The walk on screen after Stop. Continue reopens this id and file. Process memory only. */
    var shownRunId: String? = null
    var shownFileName: String? = null
    val arGeneration = ArGeneration()
    var ui: (() -> Unit)? = null
    var stopAr: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private val lifecycleIo: ExecutorService = AppClock.singleThread()
    @Volatile var stoppingRecording = false
        private set
    private val radioLock = Any()
    private var foreground = 0
    /** The one ranger for this process. A walk does not replace it. Leaving the foreground stops it. */
    private var uwbRanger: UwbRanger? = null

    override fun onCreate() {
        super.onCreate()
        AppStrings.install(this)
        val catalog = LevelCatalog(File(filesDir, "levels.json"))
        val runsDir = if (QaBridge.qa) File("/dev/null") else File(filesDir, "runs")
        runs = DirectoryRuns(runsDir, File(filesDir, "attempts"), boundInitially = false)
        recorder = WalkRecorder(runs, catalog, DeviceId.get(this))
        if (QaBridge.qa) QaBridge.hooks?.onAppCreate(this) else PhoneFolder.restore(this)
        restoreFreshAtStartup(this, claimPort = false)
        hub = SourceHub(this, recorder)
        hub?.ensureModule()
        if (TipRules.needsCheck(TipStore.get(this))) TipReconciler.run(this)
        registerActivityLifecycleCallbacks(foregroundCallbacks)
    }

    /**
     * One answerer while this app is in front and UWB ranging is allowed.
     * A walk turns probing on. No walk leaves it answering. This does not start a service or post a notification.
     */
    fun refreshUwb() {
        if (QaBridge.qa) return
        val retiring: UwbRanger?
        synchronized(radioLock) {
            val wanted = uwbReady(this)
            val visible = foreground > 0
            if (!wanted || !visible) {
                retiring = uwbRanger
                uwbRanger = null
            } else {
                retiring = null
                val probe = hub?.walkProbesUwb() == true
                val ranger = uwbRanger ?: UwbRanger(
                    context = this,
                    deviceId = recorder.deviceId,
                    onState = { ranging -> hub?.onUwbRanging(ranging) },
                    onResult = { sighting -> hub?.onUwbSighting(sighting) },
                    onProbeDone = { address -> hub?.onUwbProbeDone(address) },
                    onPeerGone = { hello -> recorder.dropAnchorPhone(hello) },
                ).also {
                    uwbRanger = it
                    it.start()
                }
                ranger.setProbing(probe)
                if (probe) hub?.attachUwb(ranger)
            }
        }
        if (retiring != null) {
            hub?.forgetUwb(retiring)
            retiring.stop()
        }
    }

    private val foregroundCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            synchronized(radioLock) { foreground += 1 }
            refreshUwb()
        }

        override fun onActivityStopped(activity: Activity) {
            synchronized(radioLock) { foreground = (foreground - 1).coerceAtLeast(0) }
            refreshUwb()
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    /** Stop flushes, closes, and ends the one open run. The screen turning off does not. */
    fun endRecording() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (stoppingRecording) return
            stoppingRecording = true
            ui?.let { AppClock.post(main, it) }
            lifecycleIo.execute {
                try {
                    endRecordingWork()
                } finally {
                    stoppingRecording = false
                    ui?.let { AppClock.post(main, it) }
                }
            }
            return
        }
        endRecordingWork()
    }

    private fun endRecordingWork() {
        val id = recorder.openRunId
        if (id != null) shownRunId = id
        stopAr?.invoke()
        hub?.stop()
        if (id != null && recorder.openRunId == id) {
            recorder.close()
            shownRunId = id
            shownFileName = runs.sessionFileName
        }
        try {
            stopService(Intent(this, RecordingService::class.java))
        } catch (_: Throwable) {
        }
    }
}
