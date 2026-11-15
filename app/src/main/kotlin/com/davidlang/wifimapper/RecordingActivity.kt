package com.davidlang.wifimapper

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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
    private lateinit var walks: LinearLayout
    private lateinit var blankCover: View
    private lateinit var gpsOn: CheckBox
    private lateinit var stepsOn: CheckBox
    private lateinit var arcoreOn: CheckBox
    private var levelIds: List<String> = emptyList()
    private var arWalker: ArWalker? = null
    private var notice: String? = null
    private var pendingStart = false
    private var pendingAr = false
    private var blanked = false
    private var walkItems: List<WalkItem> = emptyList()
    private val selected = HashSet<String>()
    private var listGen = 0
    private val io = Executors.newSingleThreadExecutor()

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
        walks = findViewById(R.id.walks)
        blankCover = findViewById(R.id.blank_cover)
        findViewById<TextView>(R.id.level_caption).text = S("Level")
        findViewById<TextView>(R.id.marks_caption).text = S("Marks")
        findViewById<TextView>(R.id.walks_caption).text = S("Walks")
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
                refreshWalks()
            }
        }
        findViewById<Button>(R.id.mark).apply {
            text = S("Mark")
            setOnClickListener { mark() }
        }
        findViewById<Button>(R.id.export_run).apply {
            text = S("Share")
            setOnClickListener { shareSelected() }
        }
        findViewById<Button>(R.id.delete_walks).apply {
            text = S("Delete")
            setOnClickListener { deleteSelected() }
        }
        findViewById<Button>(R.id.import_run).apply {
            text = S("Import")
            setOnClickListener { import() }
        }
        findViewById<Button>(R.id.choose_folder).apply {
            text = S("Choose folder")
            setOnClickListener { chooseFolder() }
        }
        findViewById<Button>(R.id.blank).apply {
            text = S("Blank the screen")
            setOnClickListener { setBlank(true) }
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
        gpsOn = findViewById(R.id.gps_on)
        stepsOn = findViewById(R.id.steps_on)
        arcoreOn = findViewById(R.id.arcore_on)
        gpsOn.text = S("GPS")
        stepsOn.text = S("Steps")
        arcoreOn.text = S("Camera tracking")
        gpsOn.isChecked = WalkSettings.gpsOn(this)
        stepsOn.isChecked = WalkSettings.stepsOn(this)
        arcoreOn.isChecked = WalkSettings.arcoreOn(this)
        gpsOn.setOnCheckedChangeListener { _, checked ->
            WalkSettings.setGpsOn(this, checked)
            app.hub?.setGpsEnabled(checked)
        }
        stepsOn.setOnCheckedChangeListener { _, checked ->
            WalkSettings.setStepsOn(this, checked)
            app.hub?.setStepsEnabled(checked)
        }
        wireArcore()
        bindTimeout(R.id.scan_timeout_caption, R.id.scan_timeout, S("Scan timeout"), WalkSettings.scanChoices(), WalkSettings.scanTimeoutMs(this)) {
            WalkSettings.setScanTimeoutMs(this, it)
        }
        bindTimeout(R.id.rtt_timeout_caption, R.id.rtt_timeout, S("RTT timeout"), WalkSettings.rttChoices(), WalkSettings.rttTimeoutMs(this)) {
            WalkSettings.setRttTimeoutMs(this, it)
        }
        bindTimeout(R.id.pause_caption, R.id.pause, S("Pause"), WalkSettings.pauseChoices(), WalkSettings.pauseMs(this)) {
            WalkSettings.setPauseMs(this, it)
        }
        blankCover.setOnClickListener { setBlank(false) }
        val throttle = findViewById<TextView>(R.id.throttle)
        val cap = S("A foreground phone allows about four Wi-Fi scans in two minutes. Location services must be on, or the BSSID list is empty.")
        val how = if (Build.VERSION.SDK_INT >= 29) {
            S("To lift that cap, turn on Developer options by tapping Build number seven times. Build number is under About phone, or under Software information on phones that put it there. Then turn off Developer options → Networking → Wi-Fi scan throttling. Wording and menu depth differ by phone, and some builds omit the toggle. These steps stay on screen.")
        } else {
            S("Android 8 and 9 keep that cap and have no Wi-Fi scan throttling toggle.")
        }
        throttle.text = cap + "\n" + how
        app.ui = onRecorded
        app.stopAr = stopThisAr
        app.hub?.onLine = onRecorded
        reloadLevels(app.recorder.levelId)
        if (app.recorder.openRunId != null && arcoreOn.isChecked) ensureAr()
        refresh()
        refreshWalks()
        if (savedInstanceState == null) takeShared(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeShared(intent)
    }

    override fun onResume() {
        super.onResume()
        arWalker?.onHostResume()
        applyScreen()
        refresh()
        refreshWalks()
    }

    override fun onPause() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        arWalker?.onHostPause()
        super.onPause()
    }

    override fun onDestroy() {
        arWalker?.stop()
        io.shutdown()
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
        if (requestCode == REQ_CAMERA && pendingAr) {
            pendingAr = false
            if (granted(this, Manifest.permission.CAMERA)) {
                ensureAr()
            } else {
                arcoreOn.setOnCheckedChangeListener(null)
                arcoreOn.isChecked = false
                WalkSettings.setArcoreOn(this, false)
                app.hub?.setArcoreEnabled(false)
                wireArcore()
            }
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
        val association = try {
            sampleAssociation(this)
        } catch (_: Throwable) {
            Association(associated = false)
        }
        val uwbHardware = packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_UWB)
        val uwbPerm = Build.VERSION.SDK_INT < 31 || granted(this, Manifest.permission.UWB_RANGING)
        val caps = readCapabilities(this).copy(
            versionName = versionNameOf(this),
            automaticTime = automaticTimeOn(this),
            scanTimeoutMs = WalkSettings.scanTimeoutMs(this),
            rttTimeoutMs = WalkSettings.rttTimeoutMs(this),
            pauseMs = WalkSettings.pauseMs(this),
            gpsOff = if (gpsOn.isChecked) null else true,
            stepsOff = if (stepsOn.isChecked) null else true,
            arcoreOff = if (arcoreOn.isChecked) null else true,
            uwbRanging = if (uwbHardware && uwbPerm && Build.VERSION.SDK_INT >= 31) null else false,
        )
        try {
            app.recorder.start(id, caps, nowClocks(null), association)
        } catch (_: IllegalStateException) {
            notice = S("A run is already open.")
            refresh()
            return
        }
        val hub = app.hub ?: SourceHub(applicationContext, app.recorder).also { app.hub = it }
        hub.onLine = onRecorded
        hub.start(
            SessionOptions(
                gps = gpsOn.isChecked,
                steps = stepsOn.isChecked,
                arcore = arcoreOn.isChecked,
                uwb = uwbHardware && uwbPerm && Build.VERSION.SDK_INT >= 31,
                scanTimeoutMs = WalkSettings.scanTimeoutMs(this),
                rttTimeoutMs = WalkSettings.rttTimeoutMs(this),
                pauseMs = WalkSettings.pauseMs(this),
                association = association,
            ),
        )
        if (arcoreOn.isChecked && granted(this, Manifest.permission.CAMERA)) ensureAr()
        reloadLevels(id)
        refresh()
        refreshWalks()
        applyScreen()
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

    private fun shareSelected() {
        val chosen = walkItems.filter { it.key in selected }
        if (chosen.isEmpty()) {
            notice = S("Select a walk to share.")
            refresh()
            return
        }
        val library = WalkLibrary(this)
        io.execute {
            try {
                val dir = File(cacheDir, "share")
                dir.mkdirs()
                val payload = if (chosen.size == 1) {
                    val bytes = library.readBytes(chosen[0]) ?: throw IllegalStateException("empty")
                    val name = shareName(chosen[0].label, zip = false)
                    val file = File(dir, name)
                    file.writeBytes(bytes)
                    file to "application/octet-stream"
                } else {
                    val file = File(dir, "walks.zip")
                    ZipOutputStream(file.outputStream()).use { zip ->
                        val used = HashSet<String>()
                        for (item in chosen) {
                            val bytes = library.readBytes(item) ?: continue
                            var name = shareName(item.label, zip = false)
                            var n = 2
                            while (!used.add(name)) {
                                name = shareName(item.label, zip = false).removeSuffix(".jsonl") + "-$n.jsonl"
                                n += 1
                            }
                            zip.putNextEntry(ZipEntry(name))
                            zip.write(bytes)
                            zip.closeEntry()
                        }
                    }
                    file to "application/zip"
                }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    val uri = FileProvider.getUriForFile(this, "$packageName.files", payload.first)
                    val send = Intent(Intent.ACTION_SEND)
                    send.type = payload.second
                    send.putExtra(Intent.EXTRA_STREAM, uri)
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    startActivity(Intent.createChooser(send, S("Share")))
                }
            } catch (_: Exception) {
                runOnUiThread {
                    notice = S("Could not write that file.")
                    refresh()
                }
            }
        }
    }

    private fun deleteSelected() {
        val chosen = walkItems.filter { it.key in selected }
        if (chosen.isEmpty()) return
        val open = app.recorder.openRunId?.let { app.runs.file(it) }
        val library = WalkLibrary(this)
        io.execute {
            var unlisted = false
            var busy = false
            for (item in chosen) {
                when (library.delete(item, open)) {
                    "unlisted" -> unlisted = true
                    "busy" -> busy = true
                }
            }
            runOnUiThread {
                if (busy) notice = S("Stop the run before deleting it.")
                else if (unlisted) notice = S("That file stays where it is. It was removed from this list.")
                else notice = null
                selected.clear()
                refresh()
                refreshWalks()
            }
        }
    }

    private fun import() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        intent.type = "*/*"
        startActivityForResult(intent, REQ_IMPORT)
    }

    private fun chooseFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        startActivityForResult(intent, REQ_TREE)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (requestCode == REQ_TREE) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
            }
            WalkLibrary(this).setTree(uri.toString())
            refreshWalks()
        } else if (requestCode == REQ_IMPORT) {
            ingest(uri)
        }
    }

    private fun takeShared(intent: Intent?) {
        if (intent == null) return
        if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_VIEW) return
        val uri = streamUri(intent) ?: return
        ingest(uri)
    }

    private fun ingest(uri: Uri) {
        val name = displayName(uri)
        io.execute {
            try {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes == null) {
                    runOnUiThread {
                        notice = S("Could not read that file.")
                        refresh()
                    }
                    return@execute
                }
                WalkLibrary(this).import(name, bytes) { dest, data ->
                    app.recorder.importFile(data, dest)
                }
                runOnUiThread {
                    notice = null
                    reloadLevels(app.recorder.levelId)
                    refreshWalks()
                }
            } catch (_: Exception) {
                runOnUiThread {
                    notice = S("Could not read that file.")
                    refresh()
                }
            }
        }
    }

    private fun refreshWalks() {
        val gen = ++listGen
        val library = WalkLibrary(this)
        io.execute {
            val items = try {
                library.list()
            } catch (_: Exception) {
                emptyList()
            }
            runOnUiThread {
                if (gen != listGen || isDestroyed) return@runOnUiThread
                walkItems = items
                walks.removeAllViews()
                for (item in items) {
                    val box = CheckBox(this)
                    box.text = item.label
                    box.isChecked = item.key in selected
                    box.setOnCheckedChangeListener { _, checked ->
                        if (checked) selected.add(item.key) else selected.remove(item.key)
                    }
                    walks.addView(box)
                }
            }
        }
    }

    private fun wireArcore() {
        arcoreOn.setOnCheckedChangeListener { _, checked ->
            WalkSettings.setArcoreOn(this, checked)
            app.hub?.setArcoreEnabled(checked)
            if (!checked) {
                arWalker?.stop()
            } else if (granted(this, Manifest.permission.CAMERA)) {
                ensureAr()
            } else {
                pendingAr = true
                requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
            }
        }
    }

    private fun ensureAr() {
        if (!arcoreOn.isChecked) return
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
        val selectedIndex = if (selectId == null) 0 else {
            val at = levelIds.indexOf(selectId)
            if (at < 0) 0 else at + 1
        }
        levels.setSelection(selectedIndex)
    }

    private fun refresh() {
        val recording = app.recorder.openRunId != null
        status.text = notice ?: if (recording) S("Recording") else S("Not recording")
        counts.text = S("Scans: %1\$d", app.recorder.scanLines) +
            "\n" + S("Timeouts: %1\$d", app.recorder.scanTimeouts) +
            "\n" + S("Refusals: %1\$d", app.recorder.scanRefusals) +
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
        applyScreen()
    }

    private fun applyScreen() {
        if (isFinishing) return
        if (blanked) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val attrs = window.attributes
            attrs.screenBrightness = 0f
            window.attributes = attrs
            blankCover.visibility = View.VISIBLE
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val attrs = window.attributes
            attrs.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            window.attributes = attrs
            blankCover.visibility = View.GONE
        }
    }

    private fun setBlank(blank: Boolean) {
        blanked = blank
        applyScreen()
    }

    private fun bindTimeout(captionId: Int, spinnerId: Int, caption: String, choices: List<Long>, current: Long, save: (Long) -> Unit) {
        findViewById<TextView>(captionId).text = caption
        val spinner = findViewById<Spinner>(spinnerId)
        val labels = choices.map { S("%1\$d s", (it / 1000L).toInt()) }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinner.adapter = adapter
        val index = choices.indexOf(current).let { if (it < 0) 0 else it }
        spinner.setSelection(index)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position in choices.indices) save(choices[position])
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun wantedPermissions(): List<String> {
        val names = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        if (Build.VERSION.SDK_INT >= 33) {
            names += Manifest.permission.NEARBY_WIFI_DEVICES
            names += Manifest.permission.POST_NOTIFICATIONS
        }
        if (Build.VERSION.SDK_INT >= 29) names += Manifest.permission.ACTIVITY_RECOGNITION
        if (Build.VERSION.SDK_INT >= 31) names += Manifest.permission.BLUETOOTH_SCAN
        if (Build.VERSION.SDK_INT >= 31 && packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_UWB)) {
            names += Manifest.permission.UWB_RANGING
            names += Manifest.permission.BLUETOOTH_ADVERTISE
        }
        return names
    }

    private fun displayName(uri: Uri): String {
        val cursor = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        cursor?.use {
            if (it.moveToFirst()) {
                val name = it.getString(0)
                if (!name.isNullOrBlank()) return name
            }
        }
        return uri.lastPathSegment ?: "walk.jsonl"
    }

    private fun streamUri(intent: Intent): Uri? {
        val stream = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        return stream ?: intent.data
    }

    private fun shareName(label: String, zip: Boolean): String {
        val cleaned = label.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').ifEmpty { "walk" }
        if (zip) return "walks.zip"
        val lower = cleaned.lowercase()
        if (lower.endsWith(".json") || lower.endsWith(".jsonl") || lower.endsWith(".zip")) return cleaned
        return "$cleaned.jsonl"
    }

    companion object {
        private const val REQ_PERMISSIONS = 1
        private const val REQ_IMPORT = 3
        private const val REQ_CAMERA = 4
        private const val REQ_TREE = 5
    }
}
