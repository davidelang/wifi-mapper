package com.davidlang.wifimapper

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import java.io.File
import java.util.UUID

class RecordingActivity : Activity() {
    private lateinit var app: WifiMapperApp
    private lateinit var status: TextView
    private lateinit var counts: TextView
    private lateinit var permissionNote: TextView
    private lateinit var prompt: TextView
    private lateinit var levels: Spinner
    private lateinit var levelLabel: EditText
    private lateinit var markLabel: EditText
    private lateinit var marks: TextView
    private var levelIds: List<String> = emptyList()
    private var arWalker: ArWalker? = null
    private var notice: String? = null
    private var pendingStart = false

    private val onRecorded: () -> Unit = { if (!isDestroyed) refresh() }
    private val stopThisAr: () -> Unit = { arWalker?.stop() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as WifiMapperApp
        setContentView(R.layout.recording)
        title = S("Wi-Fi Mapper")
        status = findViewById(R.id.status)
        counts = findViewById(R.id.counts)
        permissionNote = findViewById(R.id.permission_note)
        prompt = findViewById(R.id.prompt)
        levels = findViewById(R.id.levels)
        levelLabel = findViewById(R.id.level_label)
        markLabel = findViewById(R.id.mark_label)
        marks = findViewById(R.id.marks)
        findViewById<TextView>(R.id.level_caption).text = S("Level")
        findViewById<TextView>(R.id.marks_caption).text = S("Marks")
        levelLabel.hint = S("Label")
        markLabel.hint = S("Label")
        findViewById<Button>(R.id.use_level).apply {
            text = S("Use this level")
            setOnClickListener { useLevel() }
        }
        findViewById<Button>(R.id.start).apply {
            text = S("Start")
            setOnClickListener { onStartClicked() }
        }
        findViewById<Button>(R.id.stop).apply {
            text = S("Stop")
            setOnClickListener {
                notice = null
                app.endRecording()
                refresh()
            }
        }
        findViewById<Button>(R.id.mark).apply {
            text = S("Mark")
            setOnClickListener { mark() }
        }
        findViewById<Button>(R.id.export_run).apply {
            text = S("Export")
            setOnClickListener { export() }
        }
        findViewById<Button>(R.id.import_run).apply {
            text = S("Import")
            setOnClickListener { import() }
        }
        findViewById<Button>(R.id.help).apply {
            text = S("Help")
            setOnClickListener {
                startActivity(Intent(this@RecordingActivity, HelpActivity::class.java))
            }
        }
        findViewById<Button>(R.id.about).apply {
            text = S("About")
            setOnClickListener {
                startActivity(Intent(this@RecordingActivity, AboutActivity::class.java))
            }
        }
        val throttle = findViewById<TextView>(R.id.throttle)
        val cap = S("A foreground phone allows about four Wi-Fi scans in two minutes. Location services must be on, or the BSSID list is empty.")
        val how = if (Build.VERSION.SDK_INT >= 29) {
            S("To lift that cap, turn on Developer options by tapping Build number seven times. Build number is under About phone, or under Software information on phones that put it there. Then turn off Developer options → Networking → Wi-Fi scan throttling. Wording and menu depth differ by phone, and some builds omit the toggle. This app cannot read whether throttling is off, so these steps stay on screen.")
        } else {
            S("Android 8 and 9 keep that cap and have no Wi-Fi scan throttling toggle.")
        }
        throttle.text = cap + "\n" + how
        app.ui = onRecorded
        app.stopAr = stopThisAr
        app.hub?.onLine = onRecorded
        reloadLevels(app.recorder.levelId)
        if (app.recorder.openRunId != null) ensureAr()
        refresh()
    }

    override fun onResume() {
        super.onResume()
        arWalker?.onHostResume()
        refresh()
    }

    override fun onPause() {
        arWalker?.onHostPause()
        super.onPause()
    }

    override fun onDestroy() {
        arWalker?.stop()
        if (app.ui === onRecorded) app.ui = null
        if (app.stopAr === stopThisAr) app.stopAr = null
        if (app.hub?.onLine === onRecorded) app.hub?.onLine = null
        super.onDestroy()
    }

    private fun onStartClicked() {
        if (app.recorder.openRunId != null) {
            notice = S("A run is already open.")
            refresh()
            return
        }
        pendingStart = true
        val missing = wantedPermissions().filter { !granted(this, it) }
        if (missing.isEmpty()) {
            pendingStart = false
            beginRecording()
        } else {
            requestPermissions(missing.toTypedArray(), REQ_PERMISSIONS)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMISSIONS && pendingStart) {
            pendingStart = false
            beginRecording()
        }
    }

    private fun beginRecording() {
        notice = null
        if (!granted(this, Manifest.permission.ACCESS_FINE_LOCATION)) {
            refresh()
            return
        }
        val id = selectedLevel(create = true)
        if (id == null) {
            notice = S("Pick a level before starting.")
            refresh()
            return
        }
        val typed = levelLabel.text?.toString()
        if (levels.selectedItemPosition > 0) app.recorder.chooseLevel(id, false, null, typed)
        try {
            app.recorder.start(id, readCapabilities(this), nowClocks(null))
        } catch (_: IllegalStateException) {
            notice = S("A run is already open.")
            refresh()
            return
        }
        val hub = app.hub ?: SourceHub(applicationContext, app.recorder).also { app.hub = it }
        hub.onLine = onRecorded
        hub.start()
        ensureAr()
        reloadLevels(id)
        refresh()
    }

    private fun useLevel() {
        notice = null
        val recording = app.recorder.openRunId != null
        val id = selectedLevel(create = true) ?: run {
            notice = S("Pick a level before starting.")
            refresh()
            return
        }
        val clocks = if (recording) app.hub?.clocks() ?: nowClocks(null) else null
        app.recorder.chooseLevel(id, recording && app.recorder.promptOpen, clocks, levelLabel.text?.toString())
        reloadLevels(id)
        refresh()
    }

    private fun mark() {
        if (app.recorder.openRunId == null) return
        notice = null
        val clocks = app.hub?.clocks() ?: nowClocks(null)
        val snap = app.hub?.snapshot()
        app.recorder.addMark(clocks, markLabel.text?.toString(), snap)
        refresh()
    }

    private fun export() {
        val file = app.closedFile
        if (file == null || !file.isFile) {
            notice = S("There is no closed recording to export.")
            refresh()
            return
        }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        intent.type = "application/octet-stream"
        intent.putExtra(Intent.EXTRA_TITLE, file.name)
        startActivityForResult(intent, REQ_EXPORT)
    }

    private fun import() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        intent.type = "*/*"
        startActivityForResult(intent, REQ_IMPORT)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (requestCode == REQ_EXPORT) {
            val file = app.closedFile
            if (file == null || !file.isFile) {
                notice = S("There is no closed recording to export.")
                refresh()
                return
            }
            try {
                val out = contentResolver.openOutputStream(uri)
                if (out == null) {
                    notice = S("Could not write that file.")
                } else {
                    out.use { it.write(file.readBytes()) }
                    notice = null
                }
            } catch (_: Exception) {
                notice = S("Could not write that file.")
            }
            refresh()
        } else if (requestCode == REQ_IMPORT) {
            try {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes == null) {
                    notice = S("Could not read that file.")
                } else {
                    val dest = File(filesDir, "imports/${UUID.randomUUID()}.jsonl")
                    app.recorder.importFile(bytes, dest)
                    notice = null
                    reloadLevels(app.recorder.levelId)
                }
            } catch (_: Exception) {
                notice = S("Could not read that file.")
            }
            refresh()
        }
    }

    private fun ensureAr() {
        val view = findViewById<GLSurfaceView>(R.id.ar_view)
        val walker = arWalker ?: ArWalker(this, view, app.arGeneration) { fix ->
            app.hub?.ar = fix
        }.also { arWalker = it }
        if (granted(this, Manifest.permission.CAMERA)) walker.start() else app.hub?.ar = null
    }

    private fun selectedLevel(create: Boolean): String? {
        val typed = levelLabel.text?.toString()
        val pos = levels.selectedItemPosition
        if (pos <= 0) {
            if (!create) return null
            return app.recorder.createLevel(typed)
        }
        val index = pos - 1
        if (index >= levelIds.size) return null
        return levelIds[index]
    }

    private fun reloadLevels(selectId: String?) {
        val entries = app.recorder.levels()
        levelIds = entries.map { it.id }
        val labels = ArrayList<String>(entries.size + 1)
        labels.add(S("New level"))
        for (entry in entries) {
            val label = entry.label
            labels.add(if (label.isNullOrBlank()) entry.id else label)
        }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        levels.adapter = adapter
        val selected = if (selectId == null) 0 else {
            val at = levelIds.indexOf(selectId)
            if (at < 0) 0 else at + 1
        }
        levels.setSelection(selected)
    }

    private fun refresh() {
        val recording = app.recorder.openRunId != null
        status.text = notice ?: if (recording) S("Recording") else S("Not recording")
        counts.text = S("Scans: %1\$d", app.recorder.scanLines) +
            "\n" + S("BSSID observations: %1\$d", app.recorder.observations) +
            "\n" + S("Distinct BSSIDs: %1\$d", app.recorder.distinctBssids)
        permissionNote.text = if (granted(this, Manifest.permission.ACCESS_FINE_LOCATION)) {
            ""
        } else {
            S("Fine location is denied, so scans cannot be recorded.")
        }
        prompt.text = if (app.recorder.promptOpen) {
            S("The air pressure changed. Pick the level you are on. You can pick the current level.")
        } else {
            ""
        }
        val listed = app.recorder.marks
        marks.text = if (listed.isEmpty()) {
            S("No marks")
        } else {
            listed.mapIndexed { index, label ->
                if (label.isBlank()) S("Mark %1\$d", index + 1) else label
            }.joinToString("\n")
        }
    }

    private fun wantedPermissions(): List<String> {
        val names = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        if (Build.VERSION.SDK_INT >= 33) names += Manifest.permission.NEARBY_WIFI_DEVICES
        if (Build.VERSION.SDK_INT >= 29) names += Manifest.permission.ACTIVITY_RECOGNITION
        names += Manifest.permission.CAMERA
        if (Build.VERSION.SDK_INT >= 31) names += Manifest.permission.BLUETOOTH_SCAN
        if (Build.VERSION.SDK_INT >= 31 && packageManager.hasSystemFeature(PackageManager.FEATURE_UWB)) {
            names += Manifest.permission.UWB_RANGING
        }
        return names
    }

    companion object {
        private const val REQ_PERMISSIONS = 1
        private const val REQ_EXPORT = 2
        private const val REQ_IMPORT = 3
    }
}
