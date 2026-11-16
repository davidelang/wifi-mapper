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
    val arGeneration = ArGeneration()
    var ui: (() -> Unit)? = null
    var stopAr: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        AppStrings.install(this)
        val catalog = LevelCatalog(File(filesDir, "levels.json"))
        runs = DirectoryRuns(File(filesDir, "runs"))
        recorder = WalkRecorder(runs, catalog, DeviceId.get(this))
        recorder.venueForLevel = { level -> VenueFiles.load(File(filesDir, "venue"), level) }
    }

    /** Stop flushes, closes, and ends the one open run. The screen turning off does not. */
    fun endRecording() {
        val id = recorder.openRunId
        stopAr?.invoke()
        hub?.stop()
        if (id != null && recorder.openRunId == id) {
            closedFile = runs.file(id)
            recorder.close()
        }
        try {
            stopService(Intent(this, RecordingService::class.java))
        } catch (_: Throwable) {
        }
        val refresh = ui
        if (refresh != null) main.post(refresh)
    }
}
