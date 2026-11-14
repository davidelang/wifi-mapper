package com.davidlang.wifimapper

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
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
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenOff, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenOff, filter)
        }
    }

    /** Stop, and the screen turning off, flush, close, and end the one open run. */
    fun endRecording() {
        val id = recorder.openRunId
        stopAr?.invoke()
        hub?.stop()
        if (id != null) {
            closedFile = runs.file(id)
            recorder.close()
        }
        val refresh = ui
        if (refresh != null) main.post(refresh)
    }

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) endRecording()
        }
    }
}
