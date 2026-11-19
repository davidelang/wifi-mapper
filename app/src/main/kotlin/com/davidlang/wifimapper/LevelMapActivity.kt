package com.davidlang.wifimapper

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

/** One stored walk, one level, same drawing as the live map. */
class LevelMapActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var map: LevelMapView
    private lateinit var otherMap: LevelMapView
    private lateinit var comparePick: Spinner
    private lateinit var levelTitle: TextView
    private lateinit var levelPick: Spinner
    private lateinit var legend: TextView
    private lateinit var detail: TextView
    private lateinit var modePick: Spinner
    private lateinit var ssidEdit: EditText
    private lateinit var ssidPick: Spinner
    private lateinit var bssidPick: Spinner
    private lateinit var bandPick: Spinner
    private lateinit var channelEdit: EditText
    private lateinit var rssiMinEdit: EditText
    private lateinit var rssiMaxEdit: EditText
    private lateinit var minSamplesEdit: EditText
    private lateinit var timeFrom: SeekBar
    private lateinit var timeTo: SeekBar
    private lateinit var timeFromLabel: TextView
    private lateinit var timeToLabel: TextView
    private lateinit var greenEdit: EditText
    private lateinit var yellowEdit: EditText
    private lateinit var orangeEdit: EditText
    private lateinit var hideSsidEdit: EditText
    private lateinit var hideBssidEdit: EditText
    private lateinit var hiddenList: LinearLayout
    private lateinit var ssidBlock: View
    private lateinit var bssidBlock: View
    private var widthBoxes: List<CheckBox> = emptyList()
    private var generationBoxes: List<CheckBox> = emptyList()
    private var lines: List<RecordedLine> = emptyList()
    private var linesText: String = ""
    private var drawLines: List<RecordedLine>? = null
    private var refilterHandle = 0L
    @Volatile private var mapHandle = 0L
    @Volatile private var movingHandle = 0L
    private var scanGeneration = 0
    private var refilterSlicePosted = false
    private var nextRefilterDrawAt = 0L
    private val refilterOut = IntArray(2)
    private var openedIndex: PlacementIndex? = null
    private var openedDrawn: Map<StretchRef, StretchPlacement> = emptyMap()
    private var openSettings: PlaceSettings? = null
    private var openedReady = false
    private var openJob = false
    private var openGeneration = 0
    private var movingText: String = ""
    private var levels: List<LevelChoice> = emptyList()
    private var radios: List<HeardRadio> = emptyList()
    private var span: Pair<Long, Long>? = null
    private var spanLevel: String? = null
    private var ready = false
    private var ssidPickTouched = false
    private var movingLines: List<RecordedLine> = emptyList()
    private var movingLevels: List<LevelChoice> = emptyList()
    private var movingItem: WalkItem? = null
    private var similarity = Similarity.IDENTITY
    private val openFits = HashMap<StretchKey, Similarity>()
    private val movingFits = HashMap<StretchKey, Similarity>()
    private val rememberedFits = HashMap<String, HashMap<StretchKey, Similarity>>()
    private var stretchBind = false
    private var stretchChoices: List<StretchChoice> = emptyList()
    private var stretchListKey = ""
    private var selectedStretch: StretchChoice? = null
    private lateinit var stretchPick: Spinner
    private var alignBind = false
    private var floorBitmap: Bitmap? = null
    private var floorSim = Similarity.IDENTITY
    private var floorPins = mutableListOf<Pair<Double, Double>>()
    private var floorHidden = false
    private var floorSourceRun: String? = null
    private var floorFrame: String? = null
    private var floorLevel: String? = null
    private lateinit var residualView: TextView
    private lateinit var scaleNote: TextView
    private lateinit var moveEast: EditText
    private lateinit var moveNorth: EditText
    private lateinit var moveDegrees: EditText
    private lateinit var moveScale: EditText
    private lateinit var gpsAccuracy: EditText
    private lateinit var movingLevelPick: Spinner
    private lateinit var hideFloor: CheckBox
    private lateinit var gestureCaption: TextView
    private lateinit var floorEdit: EditText
    private lateinit var marginEdit: EditText
    private lateinit var showContention: CheckBox
    private lateinit var groupSsidPick: Spinner
    private lateinit var groupRolePick: Spinner
    private lateinit var groupReport: TextView
    private val ssidRoles = HashMap<String, SsidRole>()
    private var groupBind = false
    private var groupSsidKey = ""
    private lateinit var buildingSsidPick: Spinner
    private lateinit var buildingBox: CheckBox
    private lateinit var venuePick: Spinner
    private lateinit var venueKnown: TextView
    private var buildingBind = false
    private var venueBind = false
    private var buildingSsidKey = ""
    private val markedSsids = LinkedHashSet<String>()
    private val venueByLevel = HashMap<String, VenueMap>()
    private val venueSimByLevel = HashMap<String, Similarity>()
    private var venueLevel: String? = null
    private var venueMissing = false
    private var venueDocs: List<VenueDoc> = emptyList()
    private var venueRows: List<VenueRow> = listOf(VenueRow.None)
    private var venuePickId: String? = null
    private var pendingExport: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.level_map)
        applySystemBarInsets()
        title = S("Level map")
        map = findViewById(R.id.level_map)
        otherMap = findViewById(R.id.level_map_other)
        otherMap.follow = false
        otherMap.onSample = { detail.text = formatSample(it) }
        levelTitle = findViewById(R.id.level_title)
        levelPick = findViewById(R.id.level_pick)
        legend = findViewById(R.id.legend)
        detail = findViewById(R.id.detail)
        map.follow = false
        map.onSample = { detail.text = formatSample(it) }
        map.onEstimate = { detail.text = formatEstimate(it, walkRunId()) }
        otherMap.onEstimate = { detail.text = formatEstimate(it, walkRunId()) }
        map.onLayerNudge = { nudge ->
            when (map.gesture) {
                LevelMapView.Gesture.MOVE_WALK -> {
                    showSimilarity(similarity.nudge(rotationHeldNudge(nudge, selectedNorthAnchored())))
                }
                LevelMapView.Gesture.MOVE_PLAN -> {
                    if (!floorEditBlocked(floorWriteAllowed())) {
                        floorSim = floorSim.nudge(nudge)
                        saveFloor()
                        render()
                    }
                }
                else -> Unit
            }
        }
        map.onPin = { x, y -> pinFloor(x, y) }
        residualView = findViewById(R.id.align_residual)
        findViewById<Button>(R.id.fit).apply {
            text = S("Fit")
            setOnClickListener {
                map.fit()
                otherMap.fit()
            }
        }
        buildFilters()
        buildAlign()
        val thresholds = WalkSettings.thresholds(this)
        writeThresholds(thresholds, greenEdit, yellowEdit, orangeEdit)
        legend.text = legendText(thresholds)
        refreshHidden()
        val key = intent.getStringExtra(EXTRA_KEY)
        if (key.isNullOrEmpty()) {
            detail.text = S("Could not read that file.")
            return
        }
        io.execute {
            val parsed = try {
                val library = WalkLibrary(this)
                val item = library.list().firstOrNull { it.key == key }
                val file = item?.appFile
                if (file == null || !file.isFile) {
                    null
                } else {
                    if (mapHandle != 0L) com.davidlang.walkformat.Engine.mapClose(mapHandle)
                    val handle = com.davidlang.walkformat.Engine.mapOpen(file.absolutePath)
                    if (handle == 0L) {
                        mapHandle = 0L
                        null
                    } else {
                        mapHandle = handle
                        val index = com.davidlang.walkformat.Engine.mapIndex(handle)
                        if (index == null) {
                            com.davidlang.walkformat.Engine.mapClose(handle)
                            mapHandle = 0L
                            null
                        } else {
                            linesFromIndex(index)
                        }
                    }
                }
            } catch (_: Exception) {
                null
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (parsed == null) {
                    detail.text = S("Could not read that file.")
                    return@runOnUiThread
                }
                showLines(parsed)
            }
        }
    }

    override fun onDestroy() {
        if (mapHandle != 0L) {
            com.davidlang.walkformat.Engine.mapClose(mapHandle)
            mapHandle = 0L
        }
        if (movingHandle != 0L) {
            com.davidlang.walkformat.Engine.mapClose(movingHandle)
            movingHandle = 0L
        }
        if (refilterHandle != 0L) {
            com.davidlang.walkformat.Engine.refilterClose(refilterHandle)
            refilterHandle = 0L
        }
        io.shutdown()
        super.onDestroy()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (requestCode == REQ_VENUE_IMPORT) {
            importVenueResult(uri)
            return
        }
        if (requestCode == REQ_VENUE_EXPORT) {
            exportVenueResult(uri)
            return
        }
        if (requestCode != REQ_FLOOR) return
        val level = selectedLevel() ?: return
        io.execute {
            val bytes = try {
                contentResolver.openInputStream(uri)?.use { it.readBytes() }
            } catch (_: Exception) {
                null
            }
            val bitmap = if (bytes == null) null else FloorPlans.saveImage(this, level, bytes)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (bitmap == null) {
                    detail.text = S("Could not read that image.")
                    return@runOnUiThread
                }
                floorBitmap?.recycle()
                floorBitmap = bitmap
                floorLevel = level
                floorPins.clear()
                floorHidden = false
                floorSim = initialImageSimilarity(bitmap.width)
                hideFloor.isChecked = false
                saveFloor()
                render()
            }
        }
    }

    private fun stripScanPayload(rows: List<RecordedLine>): List<RecordedLine> {
        return rows.map { retainedForMap(it) }
    }

    private fun showLines(parsed: List<RecordedLine>) {
        lines = parsed
        linesText = if (parsed.isEmpty()) "" else "open"
        openedIndex = null
        openedDrawn = emptyMap()
        openSettings = null
        openedReady = false
        openJob = false
        openGeneration += 1
        levels = levelsOf(parsed)
        val labels = levels.map { levelCaption(it) }
        ready = false
        if (levels.size > 1) {
            levelPick.visibility = View.VISIBLE
            levelPick.adapter = spinner(labels)
            levelPick.setSelection(0)
        } else {
            levelPick.visibility = View.GONE
        }
        levelPick.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (ready) render()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        ready = true
        reloadChoices()
    }

    private fun refreshHidden() {
        fillHiddenList(this, hiddenList) { refreshHidden() }
        if (ready || lines.isNotEmpty()) reloadChoices() else if (this::hiddenList.isInitialized) Unit
    }

    private fun reloadChoices() {
        val hiddenSsids = WalkSettings.hiddenSsids(this)
        val hiddenBssids = WalkSettings.hiddenBssids(this)
        val heard = if (mapHandle != 0L) {
            val poses = com.davidlang.walkformat.Engine.mapPoses(mapHandle, -1)
            if (poses == null) heardChoices(lines, hiddenSsids, hiddenBssids) else heardFromPoses(decodeMappedPoses(poses), hiddenSsids, hiddenBssids)
        } else {
            heardChoices(lines, hiddenSsids, hiddenBssids)
        }
        radios = heard.radios
        ready = false
        ssidPick.adapter = spinner(heard.ssids)
        bssidPick.adapter = spinner(heard.radios.map { radioLabel(it) })
        ready = true
        onFilterChanged()
    }

    private fun mapLines(): List<RecordedLine> = drawLines ?: lines

    private fun onFilterChanged() {
        if (!ready) return
        beginRefilter()
    }

    private fun beginRefilter() {
        if (refilterHandle != 0L) {
            com.davidlang.walkformat.Engine.refilterClose(refilterHandle)
            refilterHandle = 0L
        }
        val count = if (mapHandle != 0L) com.davidlang.walkformat.Engine.mapScanCount(mapHandle) else lines.size
        if (count <= 0) {
            scanGeneration = 0
            render()
            return
        }
        scanGeneration = 0
        refilterHandle = com.davidlang.walkformat.Engine.refilterOpen(count)
        nextRefilterDrawAt = 0L
        postRefilterSlice()
    }

    private val refilterSlice = Runnable { runRefilterSlice() }

    private fun postRefilterSlice() {
        if (refilterSlicePosted) return
        refilterSlicePosted = true
        map.post(refilterSlice)
    }

    private fun runRefilterSlice() {
        refilterSlicePosted = false
        val handle = refilterHandle
        if (handle == 0L) return
        com.davidlang.walkformat.Engine.refilterStep(handle, 8, refilterOut)
        val generation = refilterOut[0]
        val done = refilterOut[1] != 0
        scanGeneration = generation.coerceAtLeast(0)
        val now = android.os.SystemClock.uptimeMillis()
        if (done || now >= nextRefilterDrawAt) {
            nextRefilterDrawAt = now + 1000L
            render()
        }
        if (!done) {
            postRefilterSlice()
        } else {
            com.davidlang.walkformat.Engine.refilterClose(handle)
            if (refilterHandle == handle) refilterHandle = 0L
        }
    }

    private fun render() {
        if (!ready) return
        if (lines.isNotEmpty() && !openedReady) {
            startOpenSolve()
            if (!openedReady) {
                legend.text = S("Placing…")
                levelTitle.text = S("Placing…")
                return
            }
        }
        syncStretches()
        val level = selectedLevel()
        val thresholds = WalkSettings.thresholds(this)
        legend.text = legendText(thresholds)
        if (level == null) {
            levelTitle.text = S("Level")
            otherMap.visibility = View.GONE
            map.show(LevelDrawing.EMPTY, thresholds)
            otherMap.show(LevelDrawing.EMPTY, thresholds)
            return
        }
        val choice = levels.first { it.id == level }
        levelTitle.text = levelCaption(choice)
        if (spanLevel != level) {
            val switched = spanLevel != null
            spanLevel = level
            span = if (mapHandle != 0L) poseSpan(mapHandle, level) ?: timeSpan(lines, level) else timeSpan(lines, level)
            timeFrom.progress = 0
            timeTo.progress = 1000
            if (switched) map.resetGesture()
        }
        ensureFloor(level)
        ensureVenue(level)
        val filters = query()
        val compare = compareMode()
        val contention = showContention.isChecked && compare != CompareMode.DIFFERENCE
        val floorDbm = WalkSettings.contentionFloor(this)
        val marginDb = WalkSettings.contentionMargin(this)
        val (plain, aligned) = openWalk(level, filters, contention, floorDbm, marginDb)
        // The time slider is this walk's clock. The other walk uses the same signal filter.
        val otherFilters = filters.copy(fromUtcMs = null, toUtcMs = null)
        val otherShared = otherWalk(otherFilters)
        val (overlay, overlaySim) = if (compare == CompareMode.TOGETHER) otherOverlay(otherFilters) else {
            LevelDrawing.EMPTY to Similarity.IDENTITY
        }
        val shown = when (compare) {
            CompareMode.OTHER -> otherShared
            CompareMode.DIFFERENCE -> differenceDrawing(plain, otherShared)
            else -> aligned
        }
        val tintContention = contention && filters.mode == ShowMode.SSID && !filters.ssid.isNullOrEmpty()
        legend.text = when {
            compare == CompareMode.DIFFERENCE -> differenceLegend(FAR_SAMPLE_M)
            tintContention -> legendText(thresholds) + " " + contentionLegend()
            else -> legendText(thresholds)
        }
        val bitmap = floorBitmap
        val floorOverlay = if (
            bitmap != null &&
            floorShownNow()
        ) {
            LevelMapView.FloorOverlay(bitmap, floorSim, floorPins.toList(), floorHidden)
        } else {
            null
        }
        otherMap.visibility = if (compare == CompareMode.BESIDE) View.VISIBLE else View.GONE
        map.show(
            shown,
            thresholds,
            overlay,
            overlaySim,
            floorOverlay,
            markLast = compare != CompareMode.DIFFERENCE,
        )
        if (compare == CompareMode.BESIDE) otherMap.show(otherShared, thresholds) else otherMap.show(LevelDrawing.EMPTY, thresholds)
        val movingLevel = movingLevelId()
        scaleNote.text = scaleCaption(level, movingLevel)
        refreshResidual(level, movingLevel)
        if (compare != CompareMode.TOGETHER && compare != CompareMode.BASE && movingLines.isEmpty()) {
            residualView.text = S("Align another walk to compare.")
        }
        updateGroupReport()
        syncBuildingSsids()
        timeFromLabel.text = clockLabel(timeFrom.progress)
        timeToLabel.text = clockLabel(timeTo.progress)
    }

    private fun query(): MapQuery {
        val mode = when (modePick.selectedItemPosition) {
            0 -> ShowMode.SSID
            1 -> ShowMode.BSSID
            else -> ShowMode.STRONGEST
        }
        val ssid = ssidEdit.text?.toString()?.trim()?.ifEmpty { null }
        val bssid = radios.getOrNull(bssidPick.selectedItemPosition)?.bssid
        val bands = when (bandPick.selectedItemPosition) {
            1 -> setOf("2.4")
            2 -> setOf("5")
            3 -> setOf("6")
            else -> emptySet()
        }
        val channelText = channelEdit.text?.toString()?.trim().orEmpty()
        val channels = when {
            channelText.isEmpty() -> emptySet()
            channelText.toIntOrNull() != null -> setOf(channelText.toInt())
            else -> setOf(Int.MIN_VALUE)
        }
        val (from, to) = selectedSpan()
        return MapQuery(
            mode = mode,
            ssid = if (mode == ShowMode.SSID) ssid else null,
            bssid = if (mode == ShowMode.BSSID) bssid else null,
            bands = bands,
            channels = channels,
            widths = checked(widthBoxes, WIDTHS),
            generations = checked(generationBoxes, GENERATIONS),
            rssiMin = bound(rssiMinEdit),
            rssiMax = bound(rssiMaxEdit),
            fromUtcMs = from,
            toUtcMs = to,
            hiddenSsids = WalkSettings.hiddenSsids(this),
            hiddenBssids = WalkSettings.hiddenBssids(this),
            minSamples = positiveBound(minSamplesEdit),
        )
    }

    private fun selectedLevel(): String? {
        if (levels.isEmpty()) return null
        if (levels.size == 1) return levels[0].id
        val pos = levelPick.selectedItemPosition
        if (pos !in levels.indices) return levels[0].id
        return levels[pos].id
    }

    private fun selectedSpan(): Pair<Long?, Long?> {
        val window = span ?: return null to null
        val from = lerp(window, timeFrom.progress)
        val to = lerp(window, timeTo.progress)
        return if (from <= to) from to to else to to from
    }

    private fun lerp(window: Pair<Long, Long>, progress: Int): Long {
        val (start, end) = window
        if (end <= start) return start
        return start + (end - start) * progress / 1000L
    }

    private fun clockLabel(progress: Int): String {
        val window = span ?: return ""
        val formatted = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(lerp(window, progress)))
        return formatted
    }

    private fun selectedModeVisibility() {
        val ssid = modePick.selectedItemPosition == 0
        val bssid = modePick.selectedItemPosition == 1
        ssidBlock.visibility = if (ssid) View.VISIBLE else View.GONE
        bssidBlock.visibility = if (bssid) View.VISIBLE else View.GONE
    }

    private fun buildFilters() {
        val parent = findViewById<LinearLayout>(R.id.filters)
        parent.addView(caption(S("Show")))
        modePick = spinnerView(listOf(S("SSID"), S("BSSID"), S("Strongest heard")))
        modePick.setSelection(2)
        parent.addView(modePick)
        ssidBlock = block()
        ssidEdit = field(S("SSID"))
        ssidPick = spinnerView(emptyList())
        ssidPick.setOnTouchListener { _, _ ->
            ssidPickTouched = true
            false
        }
        ssidPick.onItemSelectedListener = changeListener {
            if (!ssidPickTouched) return@changeListener
            ssidPickTouched = false
            val heard = heardChoices(lines, WalkSettings.hiddenSsids(this), WalkSettings.hiddenBssids(this))
            val name = heard.ssids.getOrNull(ssidPick.selectedItemPosition) ?: return@changeListener
            if (ssidEdit.text?.toString() != name) ssidEdit.setText(name)
        }
        ssidEdit.addTextChangedListener(redrawWatcher())
        (ssidBlock as LinearLayout).addView(caption(S("SSID")))
        (ssidBlock as LinearLayout).addView(ssidEdit)
        (ssidBlock as LinearLayout).addView(ssidPick)
        parent.addView(ssidBlock)
        bssidBlock = block()
        bssidPick = spinnerView(emptyList())
        bssidPick.onItemSelectedListener = changeListener { onFilterChanged() }
        (bssidBlock as LinearLayout).addView(caption(S("BSSID")))
        (bssidBlock as LinearLayout).addView(bssidPick)
        parent.addView(bssidBlock)
        modePick.onItemSelectedListener = changeListener {
            selectedModeVisibility()
            onFilterChanged()
        }
        selectedModeVisibility()
        parent.addView(caption(S("Band")))
        bandPick = spinnerView(listOf(S("All bands"), S("2.4 GHz"), S("5 GHz"), S("6 GHz")))
        bandPick.onItemSelectedListener = changeListener { onFilterChanged() }
        parent.addView(bandPick)
        parent.addView(caption(S("Channel")))
        channelEdit = field(S("Channel"))
        channelEdit.inputType = android.text.InputType.TYPE_CLASS_NUMBER
        channelEdit.addTextChangedListener(redrawWatcher())
        parent.addView(channelEdit)
        parent.addView(caption(S("Width")))
        val widths = block()
        widthBoxes = checks(widths, WIDTHS)
        parent.addView(widths)
        parent.addView(caption(S("Generation")))
        val generations = block()
        generationBoxes = checks(generations, GENERATIONS)
        parent.addView(generations)
        parent.addView(caption(S("RSSI from")))
        rssiMinEdit = numberField()
        rssiMinEdit.addTextChangedListener(redrawWatcher())
        parent.addView(rssiMinEdit)
        parent.addView(caption(S("RSSI to")))
        rssiMaxEdit = numberField()
        rssiMaxEdit.addTextChangedListener(redrawWatcher())
        parent.addView(rssiMaxEdit)
        parent.addView(caption(S("Minimum samples")))
        minSamplesEdit = field("")
        minSamplesEdit.inputType = android.text.InputType.TYPE_CLASS_NUMBER
        minSamplesEdit.addTextChangedListener(redrawWatcher())
        parent.addView(minSamplesEdit)
        parent.addView(caption(S("From")))
        timeFrom = SeekBar(this)
        timeFrom.max = 1000
        timeFrom.setOnSeekBarChangeListener(seekRedraw())
        parent.addView(timeFrom)
        timeFromLabel = caption("")
        parent.addView(timeFromLabel)
        parent.addView(caption(S("To")))
        timeTo = SeekBar(this)
        timeTo.max = 1000
        timeTo.progress = 1000
        timeTo.setOnSeekBarChangeListener(seekRedraw())
        parent.addView(timeTo)
        timeToLabel = caption("")
        parent.addView(timeToLabel)
        parent.addView(caption(S("Thresholds")))
        greenEdit = numberField()
        yellowEdit = numberField()
        orangeEdit = numberField()
        parent.addView(greenEdit)
        parent.addView(yellowEdit)
        parent.addView(orangeEdit)
        parent.addView(Button(this).apply {
            text = S("Use these thresholds")
            setOnClickListener {
                val next = readThresholds(greenEdit, yellowEdit, orangeEdit)
                if (next == null) {
                    writeThresholds(WalkSettings.thresholds(this@LevelMapActivity), greenEdit, yellowEdit, orangeEdit)
                    return@setOnClickListener
                }
                WalkSettings.setThresholds(this@LevelMapActivity, next)
                render()
            }
        })
        parent.addView(caption(S("Hidden")))
        hideSsidEdit = field(S("SSID"))
        parent.addView(hideSsidEdit)
        parent.addView(Button(this).apply {
            text = S("Hide SSID")
            setOnClickListener {
                WalkSettings.hideSsid(this@LevelMapActivity, hideSsidEdit.text?.toString().orEmpty())
                hideSsidEdit.setText("")
                refreshHidden()
            }
        })
        hideBssidEdit = field(S("BSSID"))
        parent.addView(hideBssidEdit)
        parent.addView(Button(this).apply {
            text = S("Hide BSSID")
            setOnClickListener {
                WalkSettings.hideBssid(this@LevelMapActivity, hideBssidEdit.text?.toString().orEmpty())
                hideBssidEdit.setText("")
                refreshHidden()
            }
        })
        hiddenList = LinearLayout(this)
        hiddenList.orientation = LinearLayout.VERTICAL
        parent.addView(hiddenList)
        parent.addView(caption(S("Contention floor")))
        floorEdit = numberField()
        floorEdit.setText(WalkSettings.contentionFloor(this).toString())
        parent.addView(floorEdit)
        parent.addView(caption(S("Contention margin")))
        marginEdit = numberField()
        marginEdit.setText(WalkSettings.contentionMargin(this).toString())
        parent.addView(marginEdit)
        parent.addView(Button(this).apply {
            text = S("Use this floor and margin")
            setOnClickListener {
                val floor = floorEdit.text?.toString()?.trim()?.toIntOrNull()
                val margin = marginEdit.text?.toString()?.trim()?.toIntOrNull()
                if (floor == null || margin == null) {
                    floorEdit.setText(WalkSettings.contentionFloor(this@LevelMapActivity).toString())
                    marginEdit.setText(WalkSettings.contentionMargin(this@LevelMapActivity).toString())
                    return@setOnClickListener
                }
                WalkSettings.setContention(this@LevelMapActivity, floor, margin)
                marginEdit.setText(WalkSettings.contentionMargin(this@LevelMapActivity).toString())
                render()
            }
        })
        showContention = CheckBox(this)
        showContention.text = S("Show contention")
        showContention.setOnCheckedChangeListener { _, _ -> if (ready) onFilterChanged() }
        parent.addView(showContention)
    }

    private fun checks(parent: LinearLayout, labels: List<String>): List<CheckBox> {
        val boxes = ArrayList<CheckBox>()
        for (label in labels) {
            val box = CheckBox(this)
            box.text = label
            box.setOnCheckedChangeListener { _, _ -> if (ready) onFilterChanged() }
            parent.addView(box)
            boxes += box
        }
        return boxes
    }

    private fun checked(boxes: List<CheckBox>, labels: List<String>): Set<String> {
        return labels.filterIndexed { index, _ -> boxes[index].isChecked }.toSet()
    }

    private fun bound(edit: EditText): Int? {
        val text = edit.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return null
        return text.toIntOrNull()
    }

    private fun positiveBound(edit: EditText): Int? {
        if (!this::minSamplesEdit.isInitialized) return null
        val text = edit.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return null
        val value = text.toIntOrNull() ?: return null
        return value.takeIf { it > 0 }
    }

    private fun caption(text: String): TextView {
        val view = TextView(this)
        view.text = text
        view.setPadding(0, dp(8), 0, 0)
        return view
    }

    private fun field(hint: String): EditText {
        val edit = EditText(this)
        edit.hint = hint
        edit.setSingleLine(true)
        return edit
    }

    private fun numberField(): EditText {
        val edit = field("")
        edit.inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
        return edit
    }

    private fun block(): LinearLayout {
        val layout = LinearLayout(this)
        layout.orientation = LinearLayout.VERTICAL
        return layout
    }

    private fun spinner(labels: List<String>): ArrayAdapter<String> {
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        return adapter
    }

    private fun spinnerView(labels: List<String>): Spinner {
        val view = Spinner(this)
        view.adapter = spinner(labels)
        return view
    }

    private fun changeListener(block: () -> Unit) = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
            if (ready) block()
        }

        override fun onNothingSelected(parent: AdapterView<*>?) = Unit
    }

    private fun redrawWatcher() = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
            if (ready) onFilterChanged()
        }
    }

    private fun seekRedraw() = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            if (ready && fromUser) onFilterChanged()
        }

        override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
        override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
    }

    private fun buildAlign() {
        val parent = findViewById<LinearLayout>(R.id.filters)
        parent.addView(caption(S("Align")), 0)
        gestureCaption = caption(S("Gesture: pan the map"))
        parent.addView(gestureCaption, 1)
        parent.addView(button(S("Pan")) { setGesture(LevelMapView.Gesture.PAN) }, 2)
        parent.addView(button(S("Move this walk")) { setGesture(LevelMapView.Gesture.MOVE_WALK) }, 3)
        parent.addView(button(S("Move the floor plan")) { setGesture(LevelMapView.Gesture.MOVE_PLAN) }, 4)
        parent.addView(button(S("Pin a point")) { setGesture(LevelMapView.Gesture.PIN) }, 5)
        parent.addView(button(S("Align another walk")) { pickWalk() }, 6)
        movingLevelPick = spinnerView(emptyList())
        movingLevelPick.onItemSelectedListener = changeListener {
            if (!stretchBind) render()
        }
        parent.addView(movingLevelPick, 7)
        parent.addView(caption(S("Stretch")), 8)
        stretchPick = spinnerView(emptyList())
        stretchPick.onItemSelectedListener = changeListener {
            if (!stretchBind) onStretchPicked()
        }
        parent.addView(stretchPick, 9)
        parent.addView(caption(S("East")), 10)
        moveEast = decimalField()
        parent.addView(moveEast, 11)
        parent.addView(caption(S("North")), 12)
        moveNorth = decimalField()
        parent.addView(moveNorth, 13)
        parent.addView(caption(S("Degrees")), 14)
        moveDegrees = decimalField()
        parent.addView(moveDegrees, 15)
        parent.addView(caption(S("Scale")), 16)
        moveScale = decimalField()
        parent.addView(moveScale, 17)
        scaleNote = caption("")
        parent.addView(scaleNote, 18)
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (!alignBind && ready) applyTypedSimilarity()
            }
        }
        moveEast.addTextChangedListener(watcher)
        moveNorth.addTextChangedListener(watcher)
        moveDegrees.addTextChangedListener(watcher)
        moveScale.addTextChangedListener(watcher)
        writeMoveFields()
        parent.addView(button(S("Propose from anchors")) { propose() }, 19)
        parent.addView(button(S("Save map points")) { saveMapPoints() }, 20)
        parent.addView(caption(S("Use a GPS fix within")), 21)
        gpsAccuracy = decimalField()
        gpsAccuracy.setText(trimNumber(WalkSettings.gpsAnchorAccuracyM(this)))
        gpsAccuracy.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val meters = s?.toString()?.trim()?.toDoubleOrNull() ?: return
                if (meters <= 0.0) return
                WalkSettings.setGpsAnchorAccuracyM(this@LevelMapActivity, meters)
                if (ready) render()
            }
        })
        parent.addView(gpsAccuracy, 22)
        parent.addView(caption(S("meters")), 23)
        val caster = WalkSettings.ntrip(this)
        parent.addView(caption(S("Caster host")), 24)
        parent.addView(savedText(caster.host) { WalkSettings.setNtripHost(this, it) }, 25)
        parent.addView(caption(S("Caster port")), 26)
        parent.addView(savedText(caster.port.toString(), number = true) { text ->
            val port = text.toIntOrNull() ?: return@savedText
            WalkSettings.setNtripPort(this, port)
        }, 27)
        parent.addView(caption(S("Mount point")), 28)
        parent.addView(savedText(caster.mount) { WalkSettings.setNtripMount(this, it) }, 29)
        parent.addView(caption(S("Caster user")), 30)
        parent.addView(savedText(caster.username) { WalkSettings.setNtripUsername(this, it) }, 31)
        parent.addView(caption(S("Caster password")), 32)
        parent.addView(savedText(caster.password, password = true) { WalkSettings.setNtripPassword(this, it) }, 33)
        parent.addView(caption(S("Correction interval (s)")), 34)
        parent.addView(savedText(trimNumber(caster.intervalMs / 1000.0), decimal = true) { text ->
            val seconds = text.toDoubleOrNull() ?: return@savedText
            if (!seconds.isFinite() || seconds <= 0.0) return@savedText
            WalkSettings.setNtripIntervalMs(this, (seconds * 1000.0).toLong())
        }, 35)
        parent.addView(caption(S("Minimum correction interval (s)")), 36)
        parent.addView(savedText(trimNumber(caster.minIntervalMs / 1000.0), decimal = true) { text ->
            val seconds = text.toDoubleOrNull() ?: return@savedText
            if (!seconds.isFinite() || seconds <= 0.0) return@savedText
            WalkSettings.setNtripMinIntervalMs(this, (seconds * 1000.0).toLong())
        }, 37)
        parent.addView(caption(S("Move notice")), 38)
        parent.addView(placeField(WalkSettings.moveNoticeM(this)) { WalkSettings.setMoveNoticeM(this, it) }, 39)
        parent.addView(caption(S("ARCore scale min")), 40)
        parent.addView(placeField(WalkSettings.arcoreScaleMin(this)) { WalkSettings.setArcoreScaleMin(this, it) }, 41)
        parent.addView(caption(S("ARCore scale max")), 42)
        parent.addView(placeField(WalkSettings.arcoreScaleMax(this)) { WalkSettings.setArcoreScaleMax(this, it) }, 43)
        parent.addView(caption(S("GPS pair factor")), 44)
        parent.addView(placeField(WalkSettings.gpsPairFactor(this)) { WalkSettings.setGpsPairFactor(this, it) }, 45)
        parent.addView(caption(S("Direction disagree")), 46)
        parent.addView(placeField(WalkSettings.directionDisagreeDeg(this)) { WalkSettings.setDirectionDisagreeDeg(this, it) }, 47)
        parent.addView(caption(S("Outlier sigma")), 48)
        parent.addView(placeField(WalkSettings.outlierSigma(this)) { WalkSettings.setOutlierSigma(this, it) }, 49)
        parent.addView(caption(S("Venue max")), 50)
        parent.addView(placeField(WalkSettings.venueMaxM(this)) { WalkSettings.setVenueMaxM(this, it) }, 51)
        parent.addView(caption(S("RTT max stddev")), 52)
        parent.addView(placeField(WalkSettings.rttMaxStddevM(this)) { WalkSettings.setRttMaxStddevM(this, it) }, 53)
        parent.addView(caption(S("RTT min successes")), 54)
        parent.addView(placeField(WalkSettings.rttMinSuccesses(this).toDouble()) { WalkSettings.setRttMinSuccesses(this, it) }, 55)
        parent.addView(caption(S("RTT max")), 56)
        parent.addView(placeField(WalkSettings.rttMaxM(this)) { WalkSettings.setRttMaxM(this, it) }, 57)
        parent.addView(caption(S("Fit strong")), 58)
        parent.addView(placeField(WalkSettings.fitStrongM(this)) { WalkSettings.setFitStrongM(this, it) }, 59)
        parent.addView(caption(S("Fit weak")), 60)
        parent.addView(placeField(WalkSettings.fitWeakM(this)) { WalkSettings.setFitWeakM(this, it) }, 61)
        parent.addView(caption(S("UWB max error")), 62)
        parent.addView(placeField(WalkSettings.uwbMaxErrorM(this)) { WalkSettings.setUwbMaxErrorM(this, it) }, 63)
        parent.addView(caption(S("UWB min count")), 64)
        parent.addView(placeField(WalkSettings.uwbMinCount(this).toDouble()) { WalkSettings.setUwbMinCount(this, it) }, 65)
        parent.addView(caption(S("UWB off axis")), 66)
        parent.addView(placeField(WalkSettings.uwbOffAxisDeg(this)) { WalkSettings.setUwbOffAxisDeg(this, it) }, 67)
        parent.addView(caption(S("UWB angle weight")), 68)
        parent.addView(placeField(WalkSettings.uwbAngleWeight(this)) { WalkSettings.setUwbAngleWeight(this, it) }, 69)
        parent.addView(caption(S("RSSI min APs")), 70)
        parent.addView(placeField(WalkSettings.rssiMinAps(this).toDouble()) { WalkSettings.setRssiMinAps(this, it) }, 71)
        parent.addView(caption(S("RSSI min")), 72)
        parent.addView(signedField(WalkSettings.rssiMinDbm(this).toDouble()) { WalkSettings.setRssiMinDbm(this, it) }, 73)
        parent.addView(caption(S("RSSI agree")), 74)
        parent.addView(placeField(WalkSettings.rssiAgreeDb(this)) { WalkSettings.setRssiAgreeDb(this, it) }, 75)
        parent.addView(button(S("Import floor plan")) { importFloor() }, 76)
        hideFloor = CheckBox(this)
        hideFloor.text = S("Hide floor plan")
        hideFloor.setOnCheckedChangeListener { _, checked ->
            if (checked == floorHidden) return@setOnCheckedChangeListener
            if (floorEditBlocked(floorWriteAllowed())) {
                hideFloor.isChecked = floorHidden
                return@setOnCheckedChangeListener
            }
            floorHidden = checked
            saveFloor()
            if (ready) render()
        }
        parent.addView(hideFloor, 77)
        parent.addView(button(S("Clear pins")) {
            if (floorEditBlocked(floorWriteAllowed())) return@button
            floorPins.clear()
            saveFloor()
            render()
        }, 78)
        parent.addView(
            caption(S("The first pin is one corner. The second is the next corner. The third is optional.")),
            79,
        )
        parent.addView(caption(S("Compare")), 80)
        comparePick = spinnerView(
            listOf(
                S("Together"),
                S("This walk"),
                S("Other walk"),
                S("Side by side"),
                S("Difference"),
            ),
        )
        comparePick.onItemSelectedListener = changeListener { render() }
        parent.addView(comparePick, 81)
        parent.addView(button(S("Same conditions")) { markSameConditions() }, 82)
        parent.addView(caption(S("SSID group")))
        groupSsidPick = spinnerView(emptyList())
        groupRolePick = spinnerView(listOf(S("Unchanged"), S("Test"), S("Exclude")))
        groupRolePick.setSelection(1)
        groupSsidPick.onItemSelectedListener = changeListener {
            if (!groupBind) syncRolePicker()
        }
        groupRolePick.onItemSelectedListener = changeListener {
            if (!groupBind) {
                val ssid = selectedGroupSsid()
                if (ssid != null) {
                    val role = selectedRole()
                    val previous = ssidRoles[ssid] ?: SsidRole.TEST
                    ssidRoles[ssid] = role
                    if (role != previous) refitGroups()
                }
            }
        }
        parent.addView(groupSsidPick)
        parent.addView(groupRolePick)
        parent.addView(button(S("Refit")) { refitGroups() })
        groupReport = caption("")
        parent.addView(groupReport)
        parent.addView(caption(S("Venue file")))
        venuePick = spinnerView(emptyList())
        venuePick.onItemSelectedListener = changeListener {
            if (!venueBind) applyVenuePick()
        }
        parent.addView(venuePick)
        venueKnown = caption("")
        parent.addView(venueKnown)
        parent.addView(button(S("Import venue")) { importVenue() })
        parent.addView(button(S("Export venue")) { exportVenue() })
        parent.addView(caption(S("Building SSID")))
        buildingSsidPick = spinnerView(emptyList())
        buildingSsidPick.onItemSelectedListener = changeListener {
            if (!buildingBind) syncBuildingBox()
        }
        parent.addView(buildingSsidPick)
        buildingBox = CheckBox(this)
        buildingBox.text = S("This SSID belongs to the building")
        buildingBox.setOnCheckedChangeListener { _, checked ->
            if (buildingBind) return@setOnCheckedChangeListener
            val ssid = selectedBuildingSsid() ?: return@setOnCheckedChangeListener
            if (checked) markedSsids.add(ssid) else markedSsids.remove(ssid)
            persistMarks()
        }
        parent.addView(buildingBox)
        parent.addView(button(S("Save building radios")) { saveBuilding() })
        parent.addView(button(S("Re-solve with current settings")) { resolveWithCurrentSettings() })
        parent.addView(button(S("Save placement")) { saveOpenedPlacement() })
    }

    private enum class CompareMode { TOGETHER, BASE, OTHER, BESIDE, DIFFERENCE }

    private fun compareMode(): CompareMode = when (comparePick.selectedItemPosition) {
        1 -> CompareMode.BASE
        2 -> CompareMode.OTHER
        3 -> CompareMode.BESIDE
        4 -> CompareMode.DIFFERENCE
        else -> CompareMode.TOGETHER
    }

    private fun otherWalk(filters: MapQuery): LevelDrawing {
        val movingLevel = movingLevelId() ?: return LevelDrawing.EMPTY
        if (movingLines.isEmpty()) return LevelDrawing.EMPTY
        val contention = showContention.isChecked && compareMode() != CompareMode.DIFFERENCE
        val floorDbm = WalkSettings.contentionFloor(this)
        val marginDb = WalkSettings.contentionMargin(this)
        val raw = presentWalk(movingLines, movingLevel, filters, contention, floorDbm, marginDb, useStoredMap = false)
        return raw.inNorthFrame(movingLines, movingLevel).underFrames(fitsOnLevel(liveMovingFits(), movingLevel))
    }

    /** Each stretch is already in the shared frame. The overlay similarity stays identity. */
    private fun otherOverlay(filters: MapQuery): Pair<LevelDrawing, Similarity> {
        if (movingLevelId() == null || movingLines.isEmpty()) return LevelDrawing.EMPTY to Similarity.IDENTITY
        return otherWalk(filters) to Similarity.IDENTITY
    }

    private fun presentWalk(
        source: List<RecordedLine>,
        levelId: String,
        filters: MapQuery,
        contention: Boolean,
        floorDbm: Int,
        marginDb: Int,
        useStoredMap: Boolean,
        stored: PlacementIndex? = null,
    ): LevelDrawing {
        val drawn = drawLevel(source, levelId, filters, useStoredMap, stored)
        val placed = drawn.copy(
            estimates = radioEstimates(
                source,
                levelId,
                filters,
                drawn.pins,
                useStoredMap,
                if (useStoredMap) stored else null,
            ),
        )
        val focus = if (filters.mode == ShowMode.SSID) filters.ssid?.takeIf { it.isNotEmpty() } else null
        val shown = if (!contention || focus == null) {
            placed
        } else {
            highlightContention(
                placed,
                source,
                floorDbm,
                marginDb,
                focus,
                filters.hiddenSsids,
                filters.hiddenBssids,
            )
        }
        return withMappedScans(source, shown, levelId, filters, useStoredMap, stored)
    }

    private fun withMappedScans(
        source: List<RecordedLine>,
        drawn: LevelDrawing,
        levelId: String,
        filters: MapQuery,
        useStoredMap: Boolean,
        stored: PlacementIndex?,
    ): LevelDrawing {
        val handle = when {
            source === lines && mapHandle != 0L -> mapHandle
            source === movingLines && movingHandle != 0L -> movingHandle
            else -> return drawn
        }
        val limit = if (handle == mapHandle) scanGeneration else Int.MAX_VALUE
        val index = if (useStoredMap) stored ?: openedIndex else null
        val extra = mappedSamples(handle, levelId, filters, limit, index)
        if (extra.isEmpty()) return drawn
        return drawn.copy(samples = extra + drawn.samples)
    }

    private fun mappedSamples(
        handle: Long,
        levelId: String,
        query: MapQuery,
        limit: Int,
        index: PlacementIndex?,
    ): List<MapSample> {
        val bytes = com.davidlang.walkformat.Engine.mapPoses(handle, limit) ?: return emptyList()
        val grouped = LinkedHashMap<Int, MutableList<MappedPose>>()
        for (row in decodeMappedPoses(bytes)) {
            if (row.level != levelId || row.unplaced) continue
            if (query.fromUtcMs != null && row.utcMs < query.fromUtcMs) continue
            if (query.toUtcMs != null && row.utcMs > query.toUtcMs) continue
            grouped.getOrPut(row.seq) { ArrayList() }.add(row)
        }
        val out = ArrayList<MapSample>()
        for ((seq, group) in grouped) {
            val head = group[0]
            val observations = group.filter { it.bssid.isNotEmpty() }.map { row ->
                BssidObs(
                    row.bssid,
                    row.rssi,
                    row.freq,
                    0L,
                    ssid = row.ssid.ifEmpty { null },
                    outOfPlan = if (row.outOfPlan) true else null,
                )
            }
            val blob = loudest(observations, query) ?: continue
            val frame = head.frame
            val placement = index?.at(head.run, levelId, frame)
            if (placement?.grade == GRADE_UNPLACED) continue
            val (x, y) = if (placement == null || index == null) {
                head.x to head.y
            } else {
                applyPlacement(placement, head.x, head.y, index.yawAt(head.run, levelId, frame, placement))
            }
            val placeFrame = when (frame) {
                "steps" -> PlaceFrame.STEPS
                "gps" -> PlaceFrame.GPS
                "map" -> PlaceFrame.MAP
                else -> PlaceFrame.CAMERA
            }
            val unanchored = placement == null || (placement.into ?: INTO_WALK) != INTO_VENUE
            out += MapSample(
                seq = seq,
                x = x,
                y = y,
                frame = placeFrame,
                frameKey = frame,
                utcMs = head.utcMs,
                blobRssi = blob.rssi,
                blobBssid = blob.bssid,
                heard = observations.map { toHeard(it) }.filter { !hiddenAp(it, query) },
                association = null,
                dashed = placement?.grade == GRADE_WEAK,
                sourceRun = head.run,
                unanchored = unanchored,
            )
        }
        return out
    }

    private fun poseSpan(handle: Long, levelId: String): Pair<Long, Long>? {
        val bytes = com.davidlang.walkformat.Engine.mapPoses(handle, -1) ?: return null
        var min = Long.MAX_VALUE
        var max = Long.MIN_VALUE
        var any = false
        for (row in decodeMappedPoses(bytes)) {
            if (row.level != levelId) continue
            any = true
            if (row.utcMs < min) min = row.utcMs
            if (row.utcMs > max) max = row.utcMs
        }
        return if (any) min to max else null
    }

    private fun updateGroupReport() {
        if (!this::groupReport.isInitialized) return
        val level = selectedLevel()
        val movingLevel = movingLevelId()
        if (level == null || movingLevel == null || movingLines.isEmpty()) {
            groupReport.text = ""
            return
        }
        syncGroupSsids()
        groupReport.text = formatGroupReport(currentGroupFit(level, movingLevel).reports)
    }

    private fun refitGroups() {
        val level = selectedLevel() ?: return
        val movingLevel = movingLevelId() ?: return
        if (movingLines.isEmpty()) return
        val fit = currentGroupFit(level, movingLevel)
        groupReport.text = formatGroupReport(fit.reports)
        val pick = selectedStretch
        if (pick == null || pick.walk != WalkSide.MOVING || pick.key.levelId != movingLevel || pick.key.levelId != level) {
            return
        }
        val next = fit.similarity ?: return
        showSimilarity(next)
    }

    private fun currentGroupFit(level: String, movingLevel: String): SsidGroupFit {
        val filters = query()
        val pick = selectedStretch
        val onThisLevel = pick != null && pick.walk == WalkSide.MOVING && pick.key.levelId == movingLevel && pick.key.levelId == level
        val anchor = if (onThisLevel) pick!!.key.frameKey else null
        val anchorSource = if (onThisLevel) pick!!.key.sourceRun else null
        val base = if (anchor != null) baseStretch(lines, level) else null
        val locked = if (anchor != null && base != null) {
            scaleStartsLocked(listOfNotNull(frameKind(base.frameKey)), listOfNotNull(frameKind(anchor)))
        } else {
            scaleStartsLocked(placedFrames(lines, level), placedFrames(movingLines, movingLevel))
        }
        return ssidGroupFit(
            lines,
            movingLines,
            level,
            movingLevel,
            filters,
            filters.copy(fromUtcMs = null, toUtcMs = null),
            ssidRoles,
            if (onThisLevel) similarity else Similarity.IDENTITY,
            locked,
            frameFits = fitsOnLevel(liveMovingFits(), movingLevel),
            anchorFrame = anchor,
            referenceFits = fitsOnLevel(openFits, level),
            referenceFrame = base?.frameKey,
            anchorSource = anchorSource,
            referenceSource = base?.sourceRun,
        )
    }

    private fun syncGroupSsids() {
        if (!this::groupSsidPick.isInitialized) return
        val hiddenSsids = WalkSettings.hiddenSsids(this)
        val hiddenBssids = WalkSettings.hiddenBssids(this)
        val names = LinkedHashSet<String>()
        names.addAll(heardChoices(lines, hiddenSsids, hiddenBssids).ssids)
        if (movingLines.isNotEmpty()) names.addAll(heardChoices(movingLines, hiddenSsids, hiddenBssids).ssids)
        val list = names.toList()
        val key = list.joinToString("\u0000")
        if (key == groupSsidKey) return
        groupSsidKey = key
        val previous = groupSsidPick.selectedItem?.toString()
        groupBind = true
        groupSsidPick.adapter = spinner(list)
        val keep = list.indexOf(previous)
        if (keep >= 0) groupSsidPick.setSelection(keep)
        groupBind = false
        syncRolePicker()
    }

    private fun syncRolePicker() {
        if (!this::groupRolePick.isInitialized) return
        val ssid = selectedGroupSsid() ?: return
        val index = when (ssidRoles[ssid] ?: SsidRole.TEST) {
            SsidRole.UNCHANGED -> 0
            SsidRole.TEST -> 1
            SsidRole.EXCLUDE -> 2
        }
        if (groupRolePick.selectedItemPosition == index) return
        groupBind = true
        groupRolePick.setSelection(index)
        groupBind = false
    }

    private fun selectedGroupSsid(): String? {
        val item = groupSsidPick.selectedItem as? String ?: return null
        return item.takeIf { it.isNotEmpty() }
    }

    private fun selectedRole(): SsidRole = when (groupRolePick.selectedItemPosition) {
        0 -> SsidRole.UNCHANGED
        2 -> SsidRole.EXCLUDE
        else -> SsidRole.TEST
    }

    private fun button(label: String, click: () -> Unit): Button {
        return Button(this).apply {
            text = label
            setOnClickListener { click() }
        }
    }

    private fun signedField(start: Double, apply: (Double) -> Unit): EditText {
        val edit = decimalField()
        edit.setText(trimNumber(start))
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val value = s?.toString()?.trim()?.toDoubleOrNull() ?: return
                if (!value.isFinite()) return
                apply(value)
                if (ready) render()
            }
        })
        return edit
    }

    private fun placeField(start: Double, apply: (Double) -> Unit): EditText {
        val edit = decimalField()
        edit.setText(trimNumber(start))
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val value = s?.toString()?.trim()?.toDoubleOrNull() ?: return
                if (!value.isFinite() || value <= 0.0) return
                apply(value)
                if (ready) render()
            }
        })
        return edit
    }

    private fun savedText(
        start: String,
        password: Boolean = false,
        number: Boolean = false,
        decimal: Boolean = false,
        apply: (String) -> Unit,
    ): EditText {
        val edit = field("")
        if (password) {
            edit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        } else if (number) {
            edit.inputType = InputType.TYPE_CLASS_NUMBER
        } else if (decimal) {
            edit.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        edit.setText(start)
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                apply(s?.toString().orEmpty())
            }
        })
        return edit
    }

    private fun decimalField(): EditText {
        val edit = field("")
        edit.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        return edit
    }

    private fun setGesture(next: LevelMapView.Gesture) {
        map.gesture = next
        gestureCaption.text = when (next) {
            LevelMapView.Gesture.PAN -> S("Gesture: pan the map")
            LevelMapView.Gesture.MOVE_WALK -> S("Gesture: move this walk")
            LevelMapView.Gesture.MOVE_PLAN -> S("Gesture: move the floor plan")
            LevelMapView.Gesture.PIN -> S("Gesture: pin a point")
        }
    }

    private fun writeMoveFields() {
        alignBind = true
        val shown = displayedSimilarity()
        moveEast.setText(trimNumber(shown.tx))
        moveNorth.setText(trimNumber(shown.ty))
        moveDegrees.setText(trimNumber(Math.toDegrees(shown.radians)))
        moveScale.setText(trimNumber(shown.scale))
        alignBind = false
    }

    private fun showSimilarity(next: Similarity) {
        val pick = selectedStretch
        if (pick != null) {
            storeFit(pick, next)
        } else {
            rememberVenueSimilarity(next)
            similarity = next
        }
        writeMoveFields()
        render()
    }

    private fun applyTypedSimilarity() {
        val tx = moveEast.text?.toString()?.trim()?.toDoubleOrNull() ?: return
        val ty = moveNorth.text?.toString()?.trim()?.toDoubleOrNull() ?: return
        val degrees = moveDegrees.text?.toString()?.trim()?.toDoubleOrNull() ?: return
        val scale = moveScale.text?.toString()?.trim()?.toDoubleOrNull() ?: return
        if (!scale.isFinite() || scale <= 0.0) return
        val next = typedStretchSimilarity(tx, ty, degrees, scale, selectedNorthAnchored())
        val pick = selectedStretch
        if (pick != null) {
            storeFit(pick, next)
        } else {
            rememberVenueSimilarity(next)
            similarity = next
        }
        render()
    }

    private fun trimNumber(value: Double): String {
        val text = String.format(Locale.US, "%.4f", value)
        return text.trimEnd('0').trimEnd('.')
    }

    private fun gpsLimit(): Double = WalkSettings.gpsAnchorAccuracyM(this)

    private fun movingLevelId(): String? {
        if (movingLevels.isEmpty()) return null
        if (movingLevels.size == 1) return movingLevels[0].id
        val pos = movingLevelPick.selectedItemPosition
        if (pos !in movingLevels.indices) return movingLevels[0].id
        return movingLevels[pos].id
    }

    private fun scaleCaption(level: String, movingLevel: String?): String {
        val pick = selectedStretch
        val scale = if (pick == null) {
            if (movingLines.isEmpty() || movingLevel == null) {
                ""
            } else {
                val locked = scaleStartsLocked(placedFrames(lines, level), placedFrames(movingLines, movingLevel))
                if (locked) S("Scale starts at 1.") else S("Scale starts free.")
            }
        } else {
            val baseKey = baseFrameKey(lines, pick.key.levelId)
            if (baseKey == null) {
                ""
            } else {
                val locked = scaleStartsLocked(listOfNotNull(frameKind(baseKey)), listOfNotNull(frameKind(pick.key.frameKey)))
                if (locked) S("Scale starts at 1.") else S("Scale starts free.")
            }
        }
        val rotation = rotationStaysNote(selectedNorthAnchored())
        return listOf(scale, rotation).filter { it.isNotEmpty() }.joinToString(" ")
    }

    private fun refreshResidual(level: String, movingLevel: String?) {
        val pick = selectedStretch
        if (pick == null) {
            if (movingLines.isEmpty() || movingLevel == null) {
                residualView.text = if (venueMissing) S("That venue file is missing.") else ""
            }
            return
        }
        val ends = stretchEnds(pick) ?: return
        val pairs = stretchAnchorPairs(ends)
        if (pairs.isEmpty()) {
            residualView.text = S("No shared anchors.")
            return
        }
        residualView.text = residualsToShow(anchorResiduals(pairs, similarity)).joinToString("\n") {
            S("%1\$s %2$.1f m", it.label, it.meters)
        }
    }

    private fun propose() {
        val pick = selectedStretch
        if (pick == null) {
            proposeVenue()
            return
        }
        val ends = stretchEnds(pick) ?: return
        val referenceKind = ends.referenceFrame?.let { frameKind(it) }
        val locked = scaleStartsLocked(
            listOfNotNull(referenceKind),
            listOfNotNull(frameKind(ends.movingFrame)),
        )
        val fit = fitMovingStretch(
            lines,
            ends.moving,
            ends.movingLevel,
            ends.movingSource,
            ends.movingFrame,
            ends.referenceSource,
            ends.referenceFrame,
            locked,
            gpsLimit(),
        )
        if (fit == null) {
            residualView.text = S("Not enough anchors.")
            return
        }
        showSimilarity(fit)
    }

    private fun pickWalk() {
        val current = intent.getStringExtra(EXTRA_KEY)
        io.execute {
            val items = try {
                WalkLibrary(this).list().filter { it.key != current }
            } catch (_: Exception) {
                emptyList()
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (items.isEmpty()) {
                    residualView.text = S("No other walk.")
                    return@runOnUiThread
                }
                val labels = items.map { it.label }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle(S("Align another walk"))
                    .setItems(labels) { _, which -> loadMoving(items[which]) }
                    .show()
            }
        }
    }

    private fun loadMoving(item: WalkItem) {
        io.execute {
            val parsed = try {
                val file = item.appFile
                if (file == null || !file.isFile) {
                    null
                } else {
                    if (movingHandle != 0L) com.davidlang.walkformat.Engine.mapClose(movingHandle)
                    val handle = com.davidlang.walkformat.Engine.mapOpen(file.absolutePath)
                    if (handle == 0L) {
                        movingHandle = 0L
                        null
                    } else {
                        movingHandle = handle
                        val index = com.davidlang.walkformat.Engine.mapIndex(handle)
                        if (index == null) {
                            com.davidlang.walkformat.Engine.mapClose(handle)
                            movingHandle = 0L
                            null
                        } else {
                            linesFromIndex(index)
                        }
                    }
                }
            } catch (_: Exception) {
                null
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (parsed.isNullOrEmpty()) {
                    detail.text = S("Could not read that file.")
                    return@runOnUiThread
                }
                movingItem = item
                movingText = "open"
                movingLines = stripScanPayload(parsed)
                movingLevels = levelsOf(parsed)
                movingFits.clear()
                rememberedFits[item.key]?.let { movingFits.putAll(it) }
                stretchListKey = ""
                selectedStretch = null
                similarity = Similarity.IDENTITY
                writeMoveFields()
                val labels = movingLevels.map { levelCaption(it) }
                val match = selectedLevel()?.let { id -> movingLevels.indexOfFirst { it.id == id } } ?: -1
                movingLevelPick.adapter = spinner(labels)
                if (match >= 0) movingLevelPick.setSelection(match)
                if (movingLevels.size > 1) movingLevelPick.visibility = View.VISIBLE else movingLevelPick.visibility = View.GONE
                render()
            }
        }
    }

    private fun saveMapPoints() {
        val pick = selectedStretch
        if (pick == null) {
            residualView.text = S("Align another walk to propose a fit.")
            return
        }
        storeFit(pick, similarity)
        residualView.text = S("Map points stay on this screen. The walk file was not changed.")
    }

    private fun importFloor() {
        if (selectedLevel() == null) return
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        intent.type = "image/*"
        startActivityForResult(intent, REQ_FLOOR)
    }

    private fun pinFloor(x: Double, y: Double) {
        val bitmap = floorBitmap ?: return
        val picture = floorPicture()
        val runId = walkRunId()
        if (!floorPinWrites(floorSourceRun, picture, runId, floorFrame, floorActive(selectedLevel()), lines, selectedLevel())) {
            tellNotLinedUp()
            return
        }
        if (!floorShownNow()) floorPins.clear()
        if (floorPins.size >= 3) return
        floorPins += x to y
        val fit = fitImageToPins(bitmap.width, bitmap.height, floorPins)
        if (fit != null) floorSim = fit
        saveFloor()
        render()
    }

    private fun openWalk(
        level: String,
        filters: MapQuery,
        contention: Boolean,
        floorDbm: Int,
        marginDb: Int,
    ): Pair<LevelDrawing, LevelDrawing> {
        val venueSim = venueSimByLevel[level]
        val venue = venueByLevel[level]
        if (venueSim != null && venue != null && venue.hasPlaces()) {
            val raw = presentWalk(mapLines(), level, filters, contention, floorDbm, marginDb, useStoredMap = false)
            return raw.under(venueSim) to placeVenue(raw, venue, venueSim)
        }
        val stored = presentWalk(
            mapLines(),
            level,
            filters,
            contention,
            floorDbm,
            marginDb,
            useStoredMap = true,
            stored = openedIndex,
        )
        val fits = fitsOnLevel(openFits, level)
        if (fits.isEmpty()) return stored to stored
        val raw = presentWalk(mapLines(), level, filters, contention, floorDbm, marginDb, useStoredMap = false)
        val placed = stored.placedByFits(raw.inNorthFrame(mapLines(), level), fits)
        return placed to placed
    }

    private fun anchorQuery(): MapQuery {
        val filters = query()
        return MapQuery(
            mode = ShowMode.STRONGEST,
            fromUtcMs = filters.fromUtcMs,
            toUtcMs = filters.toUtcMs,
            hiddenSsids = filters.hiddenSsids,
            hiddenBssids = filters.hiddenBssids,
        )
    }

    private fun screenPoint(line: RecordedLine): Pair<Double, Double>? {
        val venue = venueByLevel[line.level]
        val venueSim = venueSimByLevel[line.level]
        val showingVenue = venueSim != null && venue != null && venue.hasPlaces()
        val drawn = drawPlace(line, if (openedReady) openedIndex else placementIndexOf(lines))
        return posedScreenPoint(
            line,
            lines,
            if (showingVenue) venueSim else null,
            fitsOnLevel(openFits, line.level),
            drawn?.let { it.x to it.y },
        )
    }

    private fun displayedSimilarity(): Similarity {
        if (selectedStretch != null) return similarity
        val level = selectedLevel() ?: return similarity
        return venueSimByLevel[level] ?: similarity
    }

    private fun rememberVenueSimilarity(next: Similarity) {
        val level = selectedLevel() ?: return
        val venue = venueByLevel[level] ?: return
        if (!venue.hasPlaces()) return
        venueSimByLevel[level] = next
    }

    private fun venueDir(): File = File(filesDir, "venue")

    /** One full solve for this opened file, off the main thread. Later renders reuse it and do not write the file. */
    private fun startOpenSolve() {
        if (openedReady || openJob || lines.isEmpty()) return
        if (hasPlacementSave(lines)) {
            openedIndex = placementIndexOf(lines)
            openedDrawn = filePlacements(lines)
            openSettings = lines.lastOrNull { it.placeSave != null }?.placeSave
            openedReady = true
            return
        }
        openJob = true
        val snapshot = lines
        val generation = openGeneration
        val settings = placeSettingsFromRun(snapshot, WalkSettings.placeSettings(this))
        val key = intent.getStringExtra(EXTRA_KEY)
        io.execute {
            val result = try {
                solveOpened(key, snapshot, settings)
            } catch (_: Exception) {
                null
            }
            if (result == null) writeOpenPlacementError(key)
            runOnUiThread {
                if (isDestroyed || generation != openGeneration) return@runOnUiThread
                if (result != null) {
                    openedIndex = result.index
                    openedDrawn = result.drawn
                }
                openSettings = settings
                openedReady = true
                openJob = false
                render()
            }
        }
    }

    private fun solveOpened(key: String?, snapshot: List<RecordedLine>, settings: PlaceSettings): OpenedWalk? {
        val library = WalkLibrary(this)
        val item = if (key.isNullOrEmpty()) null else library.list().firstOrNull { it.key == key }
        val file = item?.appFile
        val venues = venuesFor(snapshot)
        if (file != null && file.isFile) {
            val track = trackFileFor(file)
            return openWalkFile(file, if (track.isFile) track else null, snapshot, venues, settings)
        }
        return openWalkResult(snapshot, venues, settings, rawFixesFor(key))
    }

    private fun rawFixesFor(key: String?): List<RecordedLine> {
        if (key.isNullOrEmpty()) return emptyList()
        return try {
            val library = WalkLibrary(this)
            val item = library.list().firstOrNull { it.key == key } ?: return emptyList()
            val track = library.readTrack(item) ?: return emptyList()
            readWalkBytes(null, track)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeOpenPlacementError(key: String?) {
        if (key.isNullOrEmpty()) return
        try {
            val library = WalkLibrary(this)
            val item = library.list().firstOrNull { it.key == key } ?: return
            val file = item.appFile ?: return
            if (!file.isFile) return
            val seq = (maxOf(lines.maxOfOrNull { it.seq } ?: 0, com.davidlang.walkformat.Engine.mapMaxSeq(mapHandle))) + 1
            val sample = lines.firstOrNull { it.run.isNotEmpty() }
            val session = WalkSession(file, trackFileFor(file))
            try {
                session.append(
                    RecordedLine(
                        seq = seq,
                        type = "placement_error",
                        device = sample?.device ?: "",
                        run = sample?.run ?: "",
                        level = sample?.level ?: "",
                        clocks = Clocks(System.currentTimeMillis(), android.os.SystemClock.elapsedRealtimeNanos() / 1000L),
                        errorClass = "open",
                        errorText = "solve",
                    ),
                )
                session.sync()
            } finally {
                session.close()
            }
        } catch (_: Exception) {
        }
    }

    private fun venuesFor(snapshot: List<RecordedLine>): Map<String, VenueMap> {
        val venues = HashMap<String, VenueMap>()
        for (choice in levelsOf(snapshot)) {
            val files = VenueFiles.list(venueDir(), choice.id)
            venues[choice.id] = openVenue(snapshot, choice.id, files).doc?.map ?: VenueMap.empty()
        }
        return venues
    }

    /** Today's settings, drawn only. The file stays as it is. */
    private fun resolveWithCurrentSettings() {
        if (lines.isEmpty() || openJob) return
        openJob = true
        openedReady = false
        legend.text = S("Placing…")
        levelTitle.text = S("Placing…")
        val snapshot = lines
        val generation = openGeneration
        val settings = WalkSettings.placeSettings(this)
        val key = intent.getStringExtra(EXTRA_KEY)
        io.execute {
            val result = try {
                solveOpened(key, snapshot, settings)
            } catch (_: Exception) {
                null
            }
            if (result == null) writeOpenPlacementError(key)
            runOnUiThread {
                if (isDestroyed || generation != openGeneration) return@runOnUiThread
                if (result != null) {
                    openedIndex = result.index
                    openedDrawn = result.drawn
                }
                openSettings = settings
                openedReady = true
                openJob = false
                render()
            }
        }
    }

    /** Appends the drawn placements and one placement_save line. Does not rewrite the run line. */
    private fun saveOpenedPlacement() {
        if (!openedReady || openJob || lines.isEmpty()) return
        val settings = openSettings ?: placeSettingsFromRun(lines, WalkSettings.placeSettings(this))
        val drawn = if (openedDrawn.isNotEmpty()) openedDrawn else filePlacements(lines)
        val clocks = Clocks(System.currentTimeMillis(), android.os.SystemClock.elapsedRealtimeNanos() / 1000L)
        val extra = placementSaveRecords(lines, drawn, settings, clocks)
        if (extra.isEmpty()) return
        val key = intent.getStringExtra(EXTRA_KEY)
        val generation = openGeneration
        io.execute {
            val file = try {
                if (key == null) null else WalkLibrary(this).list().firstOrNull { it.key == key }?.appFile
            } catch (_: Exception) {
                null
            }
            if (file != null && file.isFile) {
                val session = WalkSession(file, trackFileFor(file))
                try {
                    for (line in extra) session.append(line)
                    session.sync()
                } finally {
                    session.close()
                }
            }
            runOnUiThread {
                if (isDestroyed || generation != openGeneration) return@runOnUiThread
                lines = lines + extra
                linesText = linesText.trimEnd() + "\n" + extra.joinToString("\n") { it.text() } + "\n"
                openedIndex = placementIndexOf(lines)
                openedDrawn = filePlacements(lines)
                openedReady = true
                render()
            }
        }
    }

    private fun ensureVenue(level: String) {
        if (venueLevel == level) return
        venueLevel = level
        buildingSsidKey = ""
        val files = VenueFiles.list(venueDir(), level)
        val opened = openVenue(lines, level, files)
        showVenue(level, opened.doc, opened.missing)
    }

    private fun showVenue(level: String, doc: VenueDoc?, missing: Boolean) {
        venueDocs = VenueFiles.list(venueDir(), level)
        venueRows = venueMapRows(venueDocs)
        val current = doc?.let { picked -> venueDocs.firstOrNull { it.id == picked.id } }
        venuePickId = current?.id
        val map = current?.map ?: VenueMap.empty()
        venueByLevel[level] = map
        markedSsids.clear()
        markedSsids.addAll(map.ssids)
        if (this::venueKnown.isInitialized) venueKnown.text = unplacedVenueNote(map.radios)
        if (this::venuePick.isInitialized) {
            val labels = ArrayList(venueRows.map { venueRowLabel(it) })
            val index = if (current == null) {
                venueRows.indexOfFirst { it is VenueRow.None }
            } else {
                venueRows.indexOfFirst { it is VenueRow.File && it.doc.id == current.id }
            }
            venueBind = true
            venuePick.adapter = spinner(labels)
            venuePick.setSelection(if (index < 0) 0 else index)
            venueBind = false
        }
        venueMissing = missing
        if (missing && this::residualView.isInitialized) {
            residualView.text = S("That venue file is missing.")
        }
        if (selectedStretch == null) {
            similarity = venueSimByLevel[level] ?: Similarity.IDENTITY
            if (this::moveEast.isInitialized) writeMoveFields()
        }
    }

    private fun applyVenuePick() {
        val level = selectedLevel() ?: return
        val row = venueRows.getOrNull(venuePick.selectedItemPosition)
        val doc = (row as? VenueRow.File)?.doc
        if (doc?.id == venuePickId) return
        venueMissing = false
        venuePickId = doc?.id
        val map = doc?.map ?: VenueMap.empty()
        venueByLevel[level] = map
        markedSsids.clear()
        markedSsids.addAll(map.ssids)
        buildingSsidKey = ""
        venueSimByLevel.remove(level)
        if (selectedStretch == null) similarity = Similarity.IDENTITY
        venueKnown.text = unplacedVenueNote(map.radios)
        render()
    }

    private fun selectedVenueDoc(): VenueDoc? {
        val id = venuePickId ?: return null
        return venueDocs.firstOrNull { it.id == id }
    }

    private fun persistMarks() {
        val level = selectedLevel() ?: return
        val doc = selectedVenueDoc() ?: return
        val current = venueByLevel[level] ?: doc.map
        val next = current.copy(ssids = markedSsids.toList())
        if (!writeVenue(doc, next) && this::residualView.isInitialized) {
            residualView.text = S("Could not save the building radios.")
        }
    }

    private fun saveBuilding() {
        val level = selectedLevel() ?: return
        val filters = query()
        val contention = showContention.isChecked && compareMode() != CompareMode.DIFFERENCE
        val floorDbm = WalkSettings.contentionFloor(this)
        val marginDb = WalkSettings.contentionMargin(this)
        val (plain, _) = openWalk(level, filters, contention, floorDbm, marginDb)
        val built = buildVenue(
            lines,
            level,
            filters,
            markedSsids.toList(),
            plain,
            gpsLimit(),
        ) { screenPoint(it) }
        val doc = selectedVenueDoc()
        val existing = doc?.map ?: VenueMap.empty()
        val kept = keepUnplacedRadios(venueWithKeptBle(built.map, existing), existing)
        val wrote = if (doc == null) {
            try {
                val created = VenueFiles.create(
                    venueDir(),
                    level,
                    S("Saved"),
                    "saved",
                    System.currentTimeMillis(),
                    UUID.randomUUID().toString(),
                    kept,
                )
                rememberVenue(created)
                true
            } catch (_: Exception) {
                false
            }
        } else {
            writeVenue(doc, kept)
        }
        if (!wrote) {
            residualView.text = S("Could not save the building radios.")
            return
        }
        residualView.text = if (built.omitted.isEmpty()) {
            S("Saved for this level.")
        } else {
            S("These radios were left out because their pins disagree: %1\$s", built.omitted.joinToString(", "))
        }
    }

    private fun writeVenue(doc: VenueDoc, map: VenueMap): Boolean {
        return try {
            val saved = VenueFiles.update(venueDir(), doc, map, System.currentTimeMillis())
            rememberVenue(saved)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun rememberVenue(saved: VenueDoc) {
        venueMissing = false
        venueDocs = VenueFiles.list(venueDir(), saved.level)
        venueRows = venueMapRows(venueDocs)
        venuePickId = saved.id
        venueByLevel[saved.level] = saved.map
        if (this::venueKnown.isInitialized) venueKnown.text = unplacedVenueNote(saved.map.radios)
        if (!this::venuePick.isInitialized) return
        val labels = ArrayList(venueRows.map { venueRowLabel(it) })
        val index = venueRows.indexOfFirst { it is VenueRow.File && it.doc.id == saved.id }
        venueBind = true
        venuePick.adapter = spinner(labels)
        if (index >= 0) venuePick.setSelection(index)
        venueBind = false
    }

    private fun importVenue() {
        if (selectedLevel() == null) return
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        intent.type = "*/*"
        startActivityForResult(intent, REQ_VENUE_IMPORT)
    }

    private fun exportVenue() {
        val doc = selectedVenueDoc() ?: run {
            residualView.text = S("Pick a venue file.")
            return
        }
        pendingExport = doc.toJson().toString()
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        intent.type = "application/json"
        intent.putExtra(Intent.EXTRA_TITLE, doc.name + ".json")
        startActivityForResult(intent, REQ_VENUE_EXPORT)
    }

    private fun importVenueResult(uri: Uri) {
        val level = selectedLevel() ?: return
        val name = displayName(uri)
        io.execute {
            val text = try {
                contentResolver.openInputStream(uri)?.use { it.readBytes() }?.toString(Charsets.UTF_8)
            } catch (_: Exception) {
                null
            }
            val doc = if (text == null) {
                null
            } else {
                try {
                    VenueFiles.importDoc(venueDir(), text, name, level, System.currentTimeMillis())
                } catch (_: Exception) {
                    null
                }
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (doc == null) {
                    residualView.text = S("Could not read that file.")
                    return@runOnUiThread
                }
                if (doc.level == level) {
                    buildingSsidKey = ""
                    venueLevel = level
                    val files = VenueFiles.list(venueDir(), level)
                    showVenue(level, files.firstOrNull { it.id == doc.id }, false)
                    render()
                }
            }
        }
    }

    private fun exportVenueResult(uri: Uri) {
        val text = pendingExport ?: return
        io.execute {
            val ok = try {
                contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                true
            } catch (_: Exception) {
                false
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (!ok) residualView.text = S("Could not write that file.")
            }
        }
    }

    private fun displayName(uri: Uri): String {
        val cursor = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        cursor?.use {
            if (it.moveToFirst()) {
                val name = it.getString(0)
                if (!name.isNullOrBlank()) return name
            }
        }
        return uri.lastPathSegment ?: "import"
    }

    private fun proposeVenue() {
        val level = selectedLevel()
        val venue = level?.let { venueByLevel[it] }
        if (level == null || venue == null || !venue.hasPlaces()) {
            residualView.text = S("Align another walk to propose a fit.")
            return
        }
        val fit = venueFit(venue, lines, level, anchorQuery(), gpsLimit())
        if (fit == null) {
            residualView.text = S("Not enough anchors.")
            return
        }
        venueSimByLevel[level] = fit
        similarity = fit
        writeMoveFields()
        render()
    }

    private fun syncBuildingSsids() {
        if (!this::buildingSsidPick.isInitialized) return
        val level = selectedLevel() ?: return
        val hidden = WalkSettings.hiddenSsids(this)
        val names = LinkedHashSet<String>()
        for (ssid in markedSsids) if (ssid.isNotEmpty()) names += ssid
        for (line in lines) {
            if (line.level != level) continue
            for (obs in line.bssids.orEmpty()) {
                val ssid = obs.ssid ?: continue
                if (ssid.isEmpty() || ssid in hidden) continue
                names += ssid
            }
        }
        val list = names.toList()
        val key = level + "\u0000" + list.joinToString("\u0000")
        if (key == buildingSsidKey) {
            syncBuildingBox()
            return
        }
        buildingSsidKey = key
        val previous = buildingSsidPick.selectedItem as? String
        buildingBind = true
        buildingSsidPick.adapter = spinner(list)
        val keep = list.indexOf(previous)
        if (keep >= 0) buildingSsidPick.setSelection(keep)
        buildingBind = false
        syncBuildingBox()
    }

    private fun syncBuildingBox() {
        if (!this::buildingBox.isInitialized) return
        val ssid = selectedBuildingSsid() ?: return
        val on = ssid in markedSsids
        if (buildingBox.isChecked == on) return
        buildingBind = true
        buildingBox.isChecked = on
        buildingBind = false
    }

    private fun selectedBuildingSsid(): String? {
        if (!this::buildingSsidPick.isInitialized) return null
        val item = buildingSsidPick.selectedItem as? String ?: return null
        return item.takeIf { it.isNotEmpty() }
    }

    private fun ensureFloor(level: String) {
        if (floorLevel == level) return
        floorLevel = level
        val loaded = FloorPlans.load(this, level)
        floorBitmap?.let { if (it != loaded?.first) it.recycle() }
        if (loaded == null) {
            floorBitmap = null
            floorPins.clear()
            floorHidden = false
            floorSourceRun = null
            floorFrame = null
            floorSim = Similarity.IDENTITY
        } else {
            floorBitmap = loaded.first
            floorSim = loaded.second.transform
            floorPins = loaded.second.pins.toMutableList()
            floorHidden = loaded.second.hidden
            floorSourceRun = loaded.second.sourceRun
            floorFrame = loaded.second.frame
        }
        if (this::hideFloor.isInitialized) hideFloor.isChecked = floorHidden
    }

    private fun walkRunId(): String {
        val named = lines.firstOrNull { it.type == "run" && it.run.isNotEmpty() }
        if (named != null) return named.run
        return lines.firstOrNull { it.run.isNotEmpty() }?.run.orEmpty()
    }

    /** A venue similarity on screen is the level frame. Otherwise this walk's own picture. */
    private fun floorPicture(): FloorPicture {
        val level = selectedLevel() ?: return FloorPicture.OWN
        val venueSim = venueSimByLevel[level] ?: return FloorPicture.OWN
        val venue = venueByLevel[level] ?: return FloorPicture.OWN
        if (!venue.hasPlaces()) return FloorPicture.OWN
        return FloorPicture.VENUE
    }

    /** True when an existing image must not be rewritten. Says the walk is not lined up. */
    private fun floorEditBlocked(allowed: Boolean): Boolean {
        if (floorBitmap == null || allowed) return false
        tellNotLinedUp()
        return true
    }

    private fun tellNotLinedUp() {
        residualView.text = S("This walk is not lined up.")
    }

    private fun saveFloor() {
        val level = floorLevel ?: selectedLevel() ?: return
        if (floorBitmap == null) return
        val stretch = if (floorPicture() == FloorPicture.VENUE) null else floorActive(level)
        floorSourceRun = stretch?.sourceRun?.takeIf { it.isNotEmpty() }
        floorFrame = stretch?.frameKey?.takeIf { it.isNotEmpty() }
        FloorPlans.saveMeta(
            this,
            level,
            FloorMeta(floorSim, floorPins.toList(), floorHidden, floorSourceRun, floorFrame),
        )
    }

    private fun floorActive(level: String?): StretchKey? {
        if (level == null) return null
        val selected = selectedStretch?.key
        if (selected != null && selected.levelId == level) return selected
        return positionedStretches(lines).firstOrNull { it.levelId == level }
    }

    private fun floorShownNow(): Boolean {
        val level = selectedLevel()
        return floorShownInPicture(
            floorSourceRun,
            floorPicture(),
            walkRunId(),
            floorFrame,
            floorActive(level),
            lines,
            level,
        )
    }

    private fun floorWriteAllowed(): Boolean = floorShownNow()

    private fun markSameConditions() {
        if (selectedLevel() == null) return
        if (linesText.isBlank()) return
        val current = intent.getStringExtra(EXTRA_KEY) ?: return
        io.execute {
            val items = try {
                WalkLibrary(this).list().filter { it.key != current }
            } catch (_: Exception) {
                emptyList()
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (items.isEmpty()) {
                    residualView.text = S("No other walk.")
                    return@runOnUiThread
                }
                val labels = items.map { it.label }.toTypedArray()
                val checked = BooleanArray(items.size)
                AlertDialog.Builder(this)
                    .setTitle(S("The open walk is first. Mark the others."))
                    .setMultiChoiceItems(labels, checked) { _, which, on -> checked[which] = on }
                    .setPositiveButton(S("Continue")) { _, _ -> askKeepOrReplace(items, checked.copyOf()) }
                    .setNegativeButton(S("Cancel"), null)
                    .show()
            }
        }
    }

    private fun askKeepOrReplace(items: List<WalkItem>, checked: BooleanArray) {
        if (checked.none { it }) {
            residualView.text = S("Pick at least one other walk.")
            return
        }
        AlertDialog.Builder(this)
            .setTitle(S("Same conditions"))
            .setMessage(S("Keep the source files, or replace them with one combined walk?"))
            .setPositiveButton(S("Keep")) { _, _ -> combineMarked(items, checked, replace = false) }
            .setNegativeButton(S("Replace")) { _, _ -> confirmReplace(items, checked) }
            .show()
    }

    private fun confirmReplace(items: List<WalkItem>, checked: BooleanArray) {
        AlertDialog.Builder(this)
            .setTitle(S("Replace"))
            .setMessage(S("Replace the source files? They are removed from this list."))
            .setPositiveButton(S("Replace")) { _, _ -> combineMarked(items, checked, replace = true) }
            .setNegativeButton(S("Cancel"), null)
            .show()
    }

    private fun combineMarked(items: List<WalkItem>, checked: BooleanArray, replace: Boolean) {
        val chosen = items.filterIndexed { index, _ -> checked[index] }
        if (chosen.isEmpty()) {
            residualView.text = S("Pick at least one other walk.")
            return
        }
        val current = intent.getStringExtra(EXTRA_KEY)
        val movingKey = movingItem?.key
        val openCopy = HashMap(openFits)
        val movingCopy = HashMap(movingFits)
        val rememberedCopy = HashMap<String, Map<StretchKey, Similarity>>()
        for ((key, fits) in rememberedFits) rememberedCopy[key] = HashMap(fits)
        if (movingKey != null) rememberedCopy[movingKey] = HashMap(movingCopy)
        io.execute {
            val library = WalkLibrary(this)
            val openItem = try {
                library.list().firstOrNull { it.key == current }
            } catch (_: Exception) {
                null
            }
            val sources = ArrayList<WalkItem>()
            if (openItem != null) sources += openItem
            sources += chosen
            val openFile = (application as WifiMapperApp).recorder.openRunId?.let {
                (application as WifiMapperApp).runs.file(it).absolutePath
            }
            if (replace && sources.any { openFile != null && it.appFile?.absolutePath == openFile }) {
                runOnUiThread {
                    if (!isDestroyed) residualView.text = S("Stop the run before combining.")
                }
                return@execute
            }
            val parts = ArrayList<CombinePart>()
            val openRecords = try {
                val bytes = if (openItem == null) null else library.readBytes(openItem)
                if (bytes == null) lines else readWalkBytes(bytes, null)
            } catch (_: Exception) {
                lines
            }
            parts += CombinePart("", FrameRole.FIRST, openCopy, openRecords)
            for (item in chosen) {
                val records = if (item.key == movingKey && movingLines.isNotEmpty()) {
                    movingLines
                } else {
                    try {
                        val bytes = library.readBytes(item)
                        if (bytes == null) null else readWalkBytes(bytes, null)
                    } catch (_: Exception) {
                        null
                    }
                }
                if (records.isNullOrEmpty()) {
                    runOnUiThread {
                        if (!isDestroyed) detail.text = S("Could not read that file.")
                    }
                    return@execute
                }
                val role = if (item.key == movingKey) FrameRole.MOVING else FrameRole.MAPPED
                val fits = if (item.key == movingKey) movingCopy else rememberedCopy[item.key].orEmpty()
                parts += CombinePart("", role, fits, records)
            }
            val missing = unplacedStretches(parts)
            val missingText = if (missing.isEmpty()) {
                null
            } else {
                S("Unplaced: %1\$s", missing.joinToString(", ") { stretchName(it) })
            }
            val combined = combineRecords(parts, UUID.randomUUID().toString())
            if (combined == null) {
                runOnUiThread {
                    if (!isDestroyed) {
                        residualView.text = missingText ?: S("Align the other walks to this level before combining.")
                    }
                }
                return@execute
            }
            val wrote = try {
                val stored = library.storeLines(S("Combined walk"), combined)
                (application as WifiMapperApp).recorder.importFile(stored.readBytes(), stored)
                if (replace) {
                    for (item in sources) library.delete(item, null)
                }
                true
            } catch (_: Exception) {
                false
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val saved = if (wrote) S("Combined walk saved.") else S("Could not save the combined walk.")
                residualView.text = if (missingText == null) saved else missingText + "\n" + saved
            }
        }
    }

    private fun levelCaption(choice: LevelChoice): String {
        val name = choice.label?.takeIf { it.isNotBlank() } ?: choice.id
        return S("Level %1\$s", name)
    }

    private enum class WalkSide { OPEN, MOVING }

    private data class StretchChoice(val walk: WalkSide, val key: StretchKey, val label: String)

    private data class StretchEnds(
        val moving: List<RecordedLine>,
        val referenceLevel: String,
        val movingLevel: String,
        val movingFrame: String,
        val referenceFrame: String?,
        val movingSource: String,
        val referenceSource: String?,
    )

    private fun syncStretches() {
        if (!this::stretchPick.isInitialized) return
        val choices = stretchOptions()
        val key = choices.joinToString("\n") { "${it.walk}:${it.key.sourceRun}:${it.key.levelId}:${it.key.frameKey}" }
        if (key == stretchListKey && choices.isNotEmpty() && selectedStretch != null) return
        if (key == stretchListKey && choices.isEmpty() && selectedStretch == null && stretchPick.visibility == View.GONE) {
            return
        }
        stretchListKey = key
        stretchChoices = choices
        val previous = selectedStretch
        val keep = choices.indexOfFirst { it.walk == previous?.walk && it.key == previous.key }
        stretchBind = true
        stretchPick.adapter = spinner(choices.map { it.label })
        if (choices.isEmpty()) {
            stretchPick.visibility = View.GONE
            selectedStretch = null
            stretchBind = false
            return
        }
        stretchPick.visibility = View.VISIBLE
        val index = if (keep >= 0) keep else 0
        stretchPick.setSelection(index)
        val choice = choices[index]
        selectedStretch = choice
        loadStretchSimilarity(choice)
        showStretchLevel(choice)
        stretchBind = false
    }

    private fun onStretchPicked() {
        val choice = stretchChoices.getOrNull(stretchPick.selectedItemPosition) ?: return
        if (choice.walk == selectedStretch?.walk && choice.key == selectedStretch?.key) return
        selectedStretch = choice
        loadStretchSimilarity(choice)
        showStretchLevel(choice)
        render()
    }

    private fun loadStretchSimilarity(choice: StretchChoice) {
        similarity = fitsOf(choice)[choice.key] ?: Similarity.IDENTITY
        if (this::moveEast.isInitialized) writeMoveFields()
    }

    private fun showStretchLevel(choice: StretchChoice) {
        stretchBind = true
        if (choice.walk == WalkSide.MOVING) {
            val index = movingLevels.indexOfFirst { it.id == choice.key.levelId }
            if (index >= 0 && movingLevelPick.selectedItemPosition != index) movingLevelPick.setSelection(index)
        }
        if (levels.size > 1) {
            val index = levels.indexOfFirst { it.id == choice.key.levelId }
            if (index >= 0 && levelPick.selectedItemPosition != index) levelPick.setSelection(index)
        }
        stretchBind = false
    }

    private fun stretchOptions(): List<StretchChoice> {
        val out = ArrayList<StretchChoice>()
        for (stretch in positionedStretches(movingLines)) {
            out += StretchChoice(WalkSide.MOVING, stretch, stretchChoiceLabel(WalkSide.MOVING, stretch))
        }
        for (stretch in positionedStretches(lines)) {
            if (stretch == baseStretch(lines, stretch.levelId)) continue
            out += StretchChoice(WalkSide.OPEN, stretch, stretchChoiceLabel(WalkSide.OPEN, stretch))
        }
        return out
    }

    private fun stretchChoiceLabel(walk: WalkSide, key: StretchKey): String {
        val who = if (walk == WalkSide.OPEN) S("This walk") else S("Other walk")
        val choices = if (walk == WalkSide.OPEN) levels else movingLevels
        val fileLines = if (walk == WalkSide.OPEN) lines else movingLines
        val sources = fileLines.map { sourceRunOf(it) }.filter { it.isNotEmpty() }.toSet()
        val level = levelName(key.levelId, choices)
        val frame = frameName(key.frameKey)
        return if (sources.size > 1) {
            S("%1\$s, %2\$s, %3\$s, %4\$s", who, level, frame, key.sourceRun)
        } else {
            S("%1\$s, %2\$s, %3\$s", who, level, frame)
        }
    }

    private fun stretchName(key: StretchKey): String {
        val choices = if (movingLevels.any { it.id == key.levelId }) movingLevels else levels
        return S("%1\$s, %2\$s, %3\$s", key.sourceRun, levelName(key.levelId, choices), frameName(key.frameKey))
    }

    private fun levelName(id: String, choices: List<LevelChoice>): String {
        val choice = choices.firstOrNull { it.id == id } ?: return id
        return choice.label?.takeIf { it.isNotBlank() } ?: id
    }

    private fun frameName(frameKey: String): String {
        return when (frameKey) {
            "steps" -> S("Steps")
            "gps" -> S("GPS")
            else -> S("ARCore %1\$s", frameKey.removePrefix("ar:"))
        }
    }

    private fun frameKind(frameKey: String): PlaceFrame? = when {
        frameKey == "steps" -> PlaceFrame.STEPS
        frameKey == "gps" -> PlaceFrame.GPS
        frameKey.startsWith("ar:") -> PlaceFrame.CAMERA
        else -> null
    }

    private fun fitsOf(choice: StretchChoice): MutableMap<StretchKey, Similarity> {
        return if (choice.walk == WalkSide.OPEN) openFits else movingFits
    }

    private fun storeFit(choice: StretchChoice, sim: Similarity) {
        fitsOf(choice)[choice.key] = sim
        similarity = sim
        if (choice.walk != WalkSide.MOVING) return
        val id = movingItem?.key ?: return
        rememberedFits.getOrPut(id) { HashMap() }[choice.key] = sim
    }

    private fun liveMovingFits(): Map<StretchKey, Similarity> {
        val live = HashMap(movingFits)
        val pick = selectedStretch
        if (pick != null && pick.walk == WalkSide.MOVING) live[pick.key] = similarity
        return live
    }

    private fun fitsOnLevel(fits: Map<StretchKey, Similarity>, levelId: String): Map<FrameFit, Similarity> {
        val out = LinkedHashMap<FrameFit, Similarity>()
        for ((key, sim) in fits) {
            if (key.levelId == levelId) out[FrameFit(key.sourceRun, key.frameKey)] = sim
        }
        return out
    }

    private fun stretchEnds(choice: StretchChoice): StretchEnds? {
        val base = baseStretch(lines, choice.key.levelId)
        val moving = if (choice.walk == WalkSide.OPEN) lines else movingLines
        return StretchEnds(
            moving,
            choice.key.levelId,
            choice.key.levelId,
            choice.key.frameKey,
            base?.frameKey,
            choice.key.sourceRun,
            base?.sourceRun,
        )
    }

    private fun stretchAnchorPairs(ends: StretchEnds): List<AnchorPair> {
        return tagAnchors(
            lines,
            ends.moving,
            ends.referenceLevel,
            ends.movingLevel,
            ends.movingFrame,
            ends.referenceFrame,
            ends.movingSource,
            ends.referenceSource,
        ) + gpsAnchors(
            lines,
            ends.moving,
            ends.referenceLevel,
            ends.movingLevel,
            gpsLimit(),
            ends.movingFrame,
            ends.referenceFrame,
            ends.movingSource,
            ends.referenceSource,
        )
    }

    private fun selectedNorthAnchored(): Boolean {
        val pick = selectedStretch ?: return false
        val ends = stretchEnds(pick) ?: return false
        return stretchNorthAnchored(ends.moving, ends.movingSource, ends.movingLevel, ends.movingFrame)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_KEY = "walk_key"
        private const val REQ_FLOOR = 41
        private const val REQ_VENUE_IMPORT = 42
        private const val REQ_VENUE_EXPORT = 43
        private val WIDTHS = listOf("20", "40", "80", "160", "80+80", "320")
        private val GENERATIONS = listOf("legacy", "11n", "11ac", "11ax", "11ad", "11be")
    }
}
