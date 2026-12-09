package com.davidlang.wifimapper

import android.app.Application
import android.content.Intent
import android.os.Handler
import android.os.Looper
import java.io.File

class WifiMapperApp : Application() {
    lateinit var recorder: WalkRecorder
        private set
    lateinit var runs: DirectoryRuns
        private set
    var hub: SourceHub? = null
    var closedFile: File? = null
    /** The walk on screen after Stop. Continue reopens this id and file. Process memory only. */
    var shownRunId: String? = null
    var shownFileName: String? = null
    val arGeneration = ArGeneration()
    var ui: (() -> Unit)? = null
    var stopAr: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        AppStrings.install(this)
        val catalog = LevelCatalog(File(filesDir, "levels.json"))
        runs = DirectoryRuns(File(filesDir, "runs"), File(filesDir, "attempts"), boundInitially = false)
        recorder = WalkRecorder(runs, catalog, DeviceId.get(this))
        PhoneFolder.restore(this)
        restoreFreshAtStartup(this)
    }

    /** Stop flushes, closes, and ends the one open run. The screen turning off does not. */
    fun endRecording() {
        val id = recorder.openRunId
        if (id != null) shownRunId = id
        stopAr?.invoke()
        hub?.stop()
        if (id != null && recorder.openRunId == id) {
            recorder.close()
            shownRunId = id
            shownFileName = runs.sessionFileName
            closedFile = runs.file(id)
        }
        try {
            stopService(Intent(this, RecordingService::class.java))
        } catch (_: Throwable) {
        }
        val refresh = ui
        if (refresh != null) main.post(refresh)
    }
}
