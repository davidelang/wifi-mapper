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
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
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
    private lateinit var coverageBar: CoverageBar
    private lateinit var mapEmpty: TextView
    private lateinit var detail: TextView
    private var walkFilter = WalkFilter()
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
    private var span: Pair<Long, Long>? = null
    private var spanLevel: String? = null
    private var ready = false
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
    private lateinit var movingLevelPick: Spinner
    private lateinit var hideFloor: CheckBox
    private lateinit var gestureCaption: TextView
    private lateinit var walksView: LinearLayout
    private lateinit var transfer: WalkTransfer
    private lateinit var groupSsidPick: Spinner
    private lateinit var groupRolePick: Spinner
    private lateinit var groupReport: TextView
    private val ssidRoles = HashMap<String, SsidRole>()
    private var groupBind = false
    private var groupSsidKey = ""
    private lateinit var buildingSsidPick: Spinner
    private lateinit var buildingBox: CheckBox
    private lateinit var marksNote: TextView
    private lateinit var restoreRowButton: Button
    private lateinit var venuePick: Spinner
    private lateinit var venueKnown: TextView
    private var buildingBind = false
    private var venueBind = false
    private var levelBind = false
    private var levelHold = false
    private var stayLevel: String? = null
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
        otherMap.onSample = {
            detail.text = formatSample(it, WalkSettings.hiddenSsids(this), WalkSettings.hiddenBssids(this))
        }
        levelTitle = findViewById(R.id.level_title)
        levelPick = findViewById(R.id.level_pick)
        levelPick.styleSpinnerBox()
        legend = findViewById(R.id.legend)
        detail = findViewById(R.id.detail)
        map.follow = false
        map.onSample = {
            detail.text = formatSample(it, WalkSettings.hiddenSsids(this), WalkSettings.hiddenBssids(this))
        }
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
            styleMapFloating()
            setOnClickListener {
                map.fit()
                otherMap.fit()
            }
        }
        buildAlign()
        legend = findViewById(R.id.legend)
        coverageBar = findViewById(R.id.coverage_bar)
        mapEmpty = findViewById(R.id.map_empty)
        mapEmpty.text = S("Open a walk from Tools.")
        walkFilter = if (savedInstanceState != null) {
            savedInstanceState.readWalkFilter(WalkSettings.liveContentionTint(this))
        } else {
            WalkFilter(contention = WalkSettings.liveContentionTint(this))
        }
        wireDrawer()
        val toolsPanel = findViewById<View>(R.id.tools_panel)
        findViewById<Button>(R.id.tools).apply {
            text = S("Tools")
            styleTonal()
            setOnClickListener {
                toolsPanel.visibility = if (toolsPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
        }
        findViewById<Button>(R.id.tools_close).apply {
            text = S("Close")
            styleTonal()
            setOnClickListener { toolsPanel.visibility = View.GONE }
        }
        findViewById<Button>(R.id.criteria).apply {
            text = ""
            contentDescription = S("Filter")
            styleIconButton(R.drawable.ic_filter)
            setOnClickListener { openCriteria() }
        }
        walksView = findViewById(R.id.walks)
        transfer = WalkTransfer(this, io) { note -> detail.text = note }
        transfer.onOpen = { item ->
            intent.putExtra(EXTRA_KEY, item.key)
            toolsPanel.visibility = View.GONE
            loadWalk(item.key)
        }
        wireWalkButtons(transfer, walksView)
        bindWalkOrder(walksView)
        transfer.refresh(walksView)
        val shared = savedInstanceState == null &&
            (intent.action == Intent.ACTION_VIEW || intent.action == Intent.ACTION_SEND) &&
            intent.data != null
        if (shared) transfer.ingest(intent.data!!, walksView)
        val key = intent.getStringExtra(EXTRA_KEY)
        if (key.isNullOrEmpty()) {
            if (!shared) mapEmpty.visibility = View.VISIBLE
            return
        }
        mapEmpty.visibility = View.GONE
        loadWalk(key)
    }

    private fun loadWalk(key: String) {
        io.execute {
            val parsed = try {
                mappedLines(key, map = true)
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

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putWalkFilter(walkFilter)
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

    override fun onResume() {
        super.onResume()
        if (ready) render()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == PhoneFolder.REQ) {
            if (resultCode != RESULT_OK) return
            val uri = data?.data ?: return
            when (PhoneFolder.take(this, uri)) {
                FolderTake.NOT_PHONE -> detail.text = S("The folder has to be on this phone.")
                FolderTake.FAILED -> detail.text = S("Could not write that file.")
                FolderTake.OK -> if (::transfer.isInitialized) transfer.refresh(walksView)
            }
            return
        }
        if (::transfer.isInitialized && transfer.onActivityResult(requestCode, resultCode, data, walksView)) return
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
        mapEmpty.visibility = View.GONE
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
                if (ready && !levelBind) render()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        ready = true
        reloadChoices()
    }

    private fun openCriteria() {
        val hiddenSsids = WalkSettings.hiddenSsids(this)
        val hiddenBssids = WalkSettings.hiddenBssids(this)
        val heard = if (mapHandle != 0L) {
            val poses = com.davidlang.walkformat.Engine.mapPoses(mapHandle, -1)
            if (poses == null) heardChoices(lines, emptySet(), emptySet()) else heardFromPoses(decodeMappedPoses(poses), emptySet(), emptySet())
        } else {
            heardChoices(lines, emptySet(), emptySet())
        }
        showFilterSections(
            this,
            heard,
            span,
            walkFilter,
            mapLines(),
            WalkSettings.walkSpacingM(this),
            hiddenSsids,
            hiddenBssids,
            onHide = { if (ready) render() },
        ) { next ->
            walkFilter = next
            WalkSettings.setLiveContentionTint(this, next.contention)
            if (ready) onFilterChanged()
        }
    }

    private fun reloadChoices() {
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
                paintLegend(compareMode = null, tintContention = false, placing = true)
                levelTitle.text = S("Placing…")
                return
            }
        }
        syncStretches()
        val level = levelToDraw(selectedLevel())
        val thresholds = WalkSettings.thresholds(this)
        paintLegend(compareMode = null, tintContention = false, placing = false)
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
            if (switched) {
                walkFilter = walkFilter.copy(fromProgress = 0, toProgress = 1000)
                map.resetGesture()
            }
        }
        ensureFloor(level)
        ensureVenue(level)
        val filters = query()
        val compare = compareMode()
        val contention = walkFilter.contention && compare != CompareMode.DIFFERENCE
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
        val tintContention = contention && filters.ssids.isNotEmpty()
        paintLegend(compare, tintContention, placing = false)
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
        val otherYaw = besideNorthYaw()
        map.compassHeading = compassScreenHeading(
            reviewMapNeedleYaw(compare == CompareMode.OTHER, reviewNorthYaw(level), otherYaw),
        )
        otherMap.compassHeading = compassScreenHeading(otherYaw)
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
        if (
            compare != CompareMode.TOGETHER &&
            compare != CompareMode.BASE &&
            movingLines.isEmpty() &&
            !venueNoticeShowing()
        ) {
            residualView.text = S("Align another walk to compare.")
        }
        updateGroupReport()
        syncBuildingSsids()
    }

    private fun paintLegend(compareMode: CompareMode?, tintContention: Boolean, placing: Boolean) {
        if (!::legend.isInitialized) return
        if (placing) {
            legend.text = S("Placing…")
            if (::coverageBar.isInitialized) coverageBar.visibility = View.GONE
            return
        }
        legend.text = when {
            compareMode == CompareMode.DIFFERENCE -> differenceLegend(FAR_SAMPLE_M)
            tintContention -> contentionLegend()
            else -> ""
        }
        if (::coverageBar.isInitialized) {
            coverageBar.visibility = if (compareMode == CompareMode.DIFFERENCE) View.GONE else View.VISIBLE
        }
    }

    private fun query(): MapQuery {
        val (hiddenSsids, hiddenBssids) = WalkSettings.hiddenForDisplay(this)
        return walkFilter.toMapQuery(
            hiddenSsids,
            hiddenBssids,
            span,
            mapLines(),
            WalkSettings.walkSpacingM(this),
        )
    }


    private fun selectedLevel(): String? {
        if (levels.isEmpty()) return null
        if (levels.size == 1) return levels[0].id
        val pos = levelPick.selectedItemPosition
        if (pos !in levels.indices) return levels[0].id
        return levels[pos].id
    }


    private fun caption(text: String): TextView {
        val view = TextView(this)
        view.text = text
        view.styleCaption()
        return view
    }

    private fun field(hint: String): EditText {
        val edit = EditText(this)
        edit.hint = hint
        edit.setSingleLine(true)
        edit.styleInputBox()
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
        view.styleSpinnerBox()
        return view
    }

    private fun changeListener(block: () -> Unit) = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
            if (ready) block()
        }

        override fun onNothingSelected(parent: AdapterView<*>?) = Unit
    }


    private lateinit var gesturePan: Button
    private lateinit var gestureMoveWalk: Button
    private lateinit var gestureMovePlan: Button
    private lateinit var gesturePin: Button

    private fun buildAlign() {
        val parent = findViewById<LinearLayout>(R.id.filters)
        parent.addView(caption(S("Align")), 0)
        gestureCaption = caption(S("Gesture: pan the map"))
        parent.addView(gestureCaption, 1)
        gesturePan = button(S("Pan")) { setGesture(LevelMapView.Gesture.PAN) }
        parent.addView(gesturePan, 2)
        gestureMoveWalk = button(S("Move this walk")) { setGesture(LevelMapView.Gesture.MOVE_WALK) }
        parent.addView(gestureMoveWalk, 3)
        gestureMovePlan = button(S("Move the floor plan")) { setGesture(LevelMapView.Gesture.MOVE_PLAN) }
        parent.addView(gestureMovePlan, 4)
        gesturePin = button(S("Pin a point")) { setGesture(LevelMapView.Gesture.PIN) }
        parent.addView(gesturePin, 5)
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
        parent.addView(button(S("Propose from anchors")) { propose() }.apply { stylePrimary() }, 19)
        parent.addView(button(S("Save map points")) { saveMapPoints() }.apply { stylePrimary() }, 20)
        parent.addView(button(S("Import floor plan")) { importFloor() }, 21)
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
        parent.addView(hideFloor, 22)
        parent.addView(button(S("Clear pins")) {
            if (floorEditBlocked(floorWriteAllowed())) return@button
            floorPins.clear()
            saveFloor()
            render()
        }, 23)
        parent.addView(
            caption(S("The first pin is one corner. The second is the next corner. The third is optional.")),
            24,
        )
        parent.addView(caption(S("Compare")), 25)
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
        parent.addView(comparePick, 26)
        parent.addView(button(S("Same conditions")) { markSameConditions() }, 27)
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
        marksNote = caption("")
        parent.addView(marksNote)
        parent.addView(button(S("Save building radios")) { saveBuilding() }.apply { stylePrimary() })
        restoreRowButton = button(S("Restore a replaced row")) { chooseRestore() }
        restoreRowButton.visibility = View.GONE
        parent.addView(restoreRowButton)
        parent.addView(button(S("Re-solve with current settings")) { resolveWithCurrentSettings() })
        parent.addView(button(S("Save placement")) { saveOpenedPlacement() }.apply { stylePrimary() })
        setGesture(map.gesture)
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
        val contention = walkFilter.contention && compareMode() != CompareMode.DIFFERENCE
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
        val focus = filters.ssids
        val shown = if (!contention || focus.isEmpty()) {
            placed
        } else {
            highlightContention(
                placed,
                source,
                floorDbm,
                marginDb,
                null,
                filters.hiddenSsids,
                filters.hiddenBssids,
                focus,
            )
        }
        return withMappedScans(source, shown, levelId, filters, useStoredMap, stored, contention, floorDbm, marginDb, focus)
    }

    private fun withMappedScans(
        source: List<RecordedLine>,
        drawn: LevelDrawing,
        levelId: String,
        filters: MapQuery,
        useStoredMap: Boolean,
        stored: PlacementIndex?,
        contention: Boolean = false,
        floorDbm: Int = CONTENTION_FLOOR_DBM,
        marginDb: Int = CONTENTION_MARGIN_DB,
        focus: Set<String> = emptySet(),
    ): LevelDrawing {
        val handle = when {
            source === lines && mapHandle != 0L -> mapHandle
            source === movingLines && movingHandle != 0L -> movingHandle
            else -> return drawn
        }
        val limit = if (handle == mapHandle) scanGeneration else Int.MAX_VALUE
        val index = if (useStoredMap) stored ?: openedIndex else null
        val extra = mappedSamples(handle, levelId, filters, limit, index, source, contention, floorDbm, marginDb, focus)
        if (extra.isEmpty()) return drawn
        return drawn.copy(samples = extra + drawn.samples)
    }

    private fun mappedSamples(
        handle: Long,
        levelId: String,
        query: MapQuery,
        limit: Int,
        index: PlacementIndex?,
        source: List<RecordedLine> = emptyList(),
        contention: Boolean = false,
        floorDbm: Int = CONTENTION_FLOOR_DBM,
        marginDb: Int = CONTENTION_MARGIN_DB,
        focus: Set<String> = emptySet(),
    ): List<MapSample> {
        val bytes = com.davidlang.walkformat.Engine.mapPoses(handle, limit) ?: return emptyList()
        val grouped = LinkedHashMap<Int, MutableList<MappedPose>>()
        for (row in decodeMappedPoses(bytes)) {
            if (row.level != levelId || row.unplaced) continue
            if (query.fromUtcMs != null && row.utcMs < query.fromUtcMs) continue
            if (query.toUtcMs != null && row.utcMs > query.toUtcMs) continue
            grouped.getOrPut(row.seq) { ArrayList() }.add(row)
        }
        val radios = if (contention && focus.isNotEmpty()) radioIndex(source) else null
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
            val hit = if (radios != null && focus.isNotEmpty()) {
                contentionForObservations(
                    radios,
                    observations,
                    floorDbm,
                    marginDb,
                    null,
                    query.hiddenSsids,
                    query.hiddenBssids,
                    focus,
                )
            } else {
                null
            }
            val mark = hit?.let { if (it.close) CONTEND_MARGIN else CONTEND_FLOOR }
            val contenders = hit?.radios ?: emptyList()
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
                colorName = mark,
                contenders = contenders,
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
        val placed = filters.copy(hiddenSsids = emptySet(), hiddenBssids = emptySet())
        return ssidGroupFit(
            lines,
            movingLines,
            level,
            movingLevel,
            placed,
            placed.copy(fromUtcMs = null, toUtcMs = null),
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
        val names = LinkedHashSet<String>()
        names.addAll(heardChoices(lines, emptySet(), emptySet()).ssids)
        if (movingLines.isNotEmpty()) names.addAll(heardChoices(movingLines, emptySet(), emptySet()).ssids)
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
            styleTonal()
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
        val save = {
            val value = edit.text?.toString()?.trim()?.toDoubleOrNull()
            if (value != null && value.isFinite() && value > 0.0) {
                apply(value)
                if (ready) render()
            } else {
                edit.setText(trimNumber(start))
            }
        }
        edit.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) save() }
        edit.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { save(); true } else false
        }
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
        if (::gesturePan.isInitialized) {
            gesturePan.styleTonal(active = (next == LevelMapView.Gesture.PAN))
            gestureMoveWalk.styleTonal(active = (next == LevelMapView.Gesture.MOVE_WALK))
            gestureMovePlan.styleTonal(active = (next == LevelMapView.Gesture.MOVE_PLAN))
            gesturePin.styleTonal(active = (next == LevelMapView.Gesture.PIN))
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
                residualView.text = when {
                    venueMissing -> S("That venue file is missing.")
                    venueNoticeShowing() -> residualView.text
                    else -> ""
                }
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
                mappedLines(item.key, map = false)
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
            return raw.under(venueSim) to placeVenue(
                raw,
                venue,
                venueSim,
                level,
                filters.hiddenSsids,
                filters.hiddenBssids,
            )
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

    /** Yaw of the picture on the review map. Null when that drawing has no direction. */
    private fun reviewNorthYaw(level: String): Double? {
        val venue = venueByLevel[level]
        val venueYaw = if (venue != null && venue.hasPlaces()) venueSimByLevel[level]?.radians else null
        val base = baseStretch(lines, level)
        return reviewDrawingYaw(
            lines,
            level,
            venueYaw,
            base?.sourceRun,
            base?.frameKey,
            fitsOnLevel(openFits, level),
        )
    }

    /** Yaw of the beside picture. The moving walk's base stretch is that picture's north. */
    private fun besideNorthYaw(): Double? {
        val level = movingLevelId() ?: return null
        val base = baseStretch(movingLines, level)
        return besideDrawingYaw(
            movingLines,
            level,
            base?.sourceRun,
            base?.frameKey,
            fitsOnLevel(liveMovingFits(), level),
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

    private fun venueDir(): NamedDir = (application as WifiMapperApp).runs.venueDir()

    private fun mappedLines(key: String, map: Boolean): List<RecordedLine>? {
        val runs = (application as WifiMapperApp).runs
        if (!runs.documentExists(key)) return null
        val slot = if (map) mapHandle else movingHandle
        if (slot != 0L) com.davidlang.walkformat.Engine.mapClose(slot)
        val handle = runs.mapOpen(key)
        if (handle == 0L) {
            if (map) mapHandle = 0L else movingHandle = 0L
            val bytes = runs.readBytes(key)
            return if (bytes.isEmpty()) null else readWalkBytes(bytes, runs.readTrackBytes(key))
        }
        if (map) mapHandle = handle else movingHandle = handle
        val index = com.davidlang.walkformat.Engine.mapIndex(handle)
        if (index == null) {
            com.davidlang.walkformat.Engine.mapClose(handle)
            if (map) mapHandle = 0L else movingHandle = 0L
            val bytes = runs.readBytes(key)
            return if (bytes.isEmpty()) null else readWalkBytes(bytes, runs.readTrackBytes(key))
        }
        return linesFromIndex(index)
    }

    private fun bindWalkOrder(walks: android.widget.LinearLayout) {
        val caption = findViewById<android.widget.TextView>(R.id.walk_order_caption) ?: return
        val spinner = findViewById<Spinner>(R.id.walk_order) ?: return
        caption.text = S("Order")
        spinner.styleSpinnerBox()
        val orders = listOf(WalkListOrder.LOCATION, WalkListOrder.DATE, WalkListOrder.TITLE)
        val labels = listOf(S("Location"), S("Date"), S("Title"))
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinner.adapter = adapter
        val index = orders.indexOf(WalkSettings.walkListOrder(this)).let { if (it < 0) 0 else it }
        spinner.setSelection(index)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position !in orders.indices) return
                WalkSettings.setWalkListOrder(this@LevelMapActivity, orders[position])
                if (::transfer.isInitialized) transfer.refresh(walks)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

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
        if (file != null && file.isFile && file.canRead()) {
            return openWalkFile(file, trackFileFor(file), snapshot, venues, settings)
        }
        if (snapshot.isEmpty()) return null
        return openWalkLines(snapshot, snapshot, venues, settings, drawStored = true)
    }

    private fun venuesFor(snapshot: List<RecordedLine>): Map<String, VenueMap> {
        val venues = HashMap<String, VenueMap>()
        for (choice in levelsOf(snapshot)) {
            val files = VenueFiles.list(venueDir(), choice.id)
            val map = openVenue(snapshot, choice.id, files).doc?.map ?: VenueMap.empty()
            venues[choice.id] = map.projected(choice.id)
        }
        return venues
    }

    /** Today's settings, drawn only. The file stays as it is. */
    private fun resolveWithCurrentSettings() {
        if (lines.isEmpty() || openJob) return
        openJob = true
        openedReady = false
        paintLegend(compareMode = null, tintContention = false, placing = true)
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
        showVenueDuplicate(map, missing)
        refreshVenueChrome()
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
        if (unsavedVenue()) {
            warnUnsaved(
                onSave = {
                    saveBuilding { wrote ->
                        if (wrote) commitVenuePick(level, doc) else revertVenueSpinner()
                    }
                },
                onDiscard = {
                    dropUnsaved()
                    commitVenuePick(level, doc)
                },
                onCancel = { revertVenueSpinner() },
            )
            return
        }
        commitVenuePick(level, doc)
    }

    private fun commitVenuePick(level: String, doc: VenueDoc?) {
        venueMissing = false
        venuePickId = doc?.id
        val map = doc?.map ?: VenueMap.empty()
        venueByLevel[level] = map
        markedSsids.clear()
        markedSsids.addAll(map.ssids)
        buildingSsidKey = ""
        venueSimByLevel.remove(level)
        if (selectedStretch == null) similarity = Similarity.IDENTITY
        if (this::venuePick.isInitialized) {
            val index = if (doc == null) {
                venueRows.indexOfFirst { it is VenueRow.None }
            } else {
                venueRows.indexOfFirst { it is VenueRow.File && it.doc.id == doc.id }
            }
            if (index >= 0) {
                venueBind = true
                venuePick.setSelection(index)
                venueBind = false
            }
        }
        venueKnown.text = unplacedVenueNote(map.radios)
        showVenueDuplicate(map, false)
        refreshVenueChrome()
        render()
    }

    private fun revertVenueSpinner() {
        if (!this::venuePick.isInitialized) return
        val index = venueRows.indexOfFirst { it is VenueRow.File && it.doc.id == venuePickId }
            .let { found -> if (found >= 0) found else venueRows.indexOfFirst { it is VenueRow.None } }
        venueBind = true
        if (index >= 0) venuePick.setSelection(index)
        venueBind = false
    }

    override fun onBackPressed() {
        if (!unsavedVenue()) {
            super.onBackPressed()
            return
        }
        warnUnsaved(
            onSave = {
                saveBuilding { wrote ->
                    if (wrote) onBackPressed()
                }
            },
            onDiscard = {
                dropUnsaved()
                onBackPressed()
            },
            onCancel = {},
        )
    }

    private fun warnUnsaved(onSave: () -> Unit, onDiscard: () -> Unit, onCancel: () -> Unit) {
        var settled = false
        fun once(block: () -> Unit) {
            if (settled) return
            settled = true
            block()
        }
        AlertDialog.Builder(this)
            .setMessage(S("Building marks are not saved."))
            .setPositiveButton(S("Save")) { _, _ -> once(onSave) }
            .setNeutralButton(S("Discard")) { _, _ -> once(onDiscard) }
            .setNegativeButton(S("Cancel")) { _, _ -> once(onCancel) }
            .setOnCancelListener { once(onCancel) }
            .show()
    }

    private fun levelToDraw(picked: String?): String? {
        val stay = stayLevel
        if (stay != null) {
            if (picked == stay) stayLevel = null
            return stay
        }
        val open = venueLevel
        if (picked == null || open == null || picked == open || !unsavedOnLevel(open)) return picked
        if (!levelHold) {
            levelHold = true
            warnUnsaved(
                onSave = {
                    saveBuilding { wrote ->
                        levelHold = false
                        if (!wrote) {
                            stayLevel = open
                            revertLevel(open)
                        }
                        render()
                    }
                },
                onDiscard = {
                    levelHold = false
                    dropUnsaved()
                    render()
                },
                onCancel = {
                    levelHold = false
                    stayLevel = open
                    revertLevel(open)
                    render()
                },
            )
        }
        return open
    }

    private fun revertLevel(levelId: String) {
        if (!this::levelPick.isInitialized) return
        val index = levels.indexOfFirst { it.id == levelId }
        if (index < 0 || levelPick.selectedItemPosition == index) return
        levelBind = true
        levelPick.setSelection(index)
        levelBind = false
    }

    private fun storedVenueMap(): VenueMap = selectedVenueDoc()?.map ?: VenueMap.empty()

    private fun unsavedVenue(): Boolean = unsavedOnLevel(venueLevel ?: selectedLevel())

    private fun unsavedOnLevel(level: String?): Boolean {
        if (markedSsids != storedVenueMap().ssids.toSet()) return true
        if (level == null) return false
        val open = venueByLevel[level] ?: return false
        return open.entries != storedVenueMap().entries
    }

    private fun dropUnsaved() {
        val level = venueLevel ?: selectedLevel() ?: return
        val map = storedVenueMap()
        venueByLevel[level] = map
        markedSsids.clear()
        markedSsids.addAll(map.ssids)
        buildingSsidKey = ""
        refreshVenueChrome()
        syncBuildingBox()
    }

    private fun refreshVenueChrome() {
        if (this::marksNote.isInitialized) {
            marksNote.text = if (unsavedVenue()) S("Building marks are not saved.") else ""
        }
        if (!this::restoreRowButton.isInitialized) return
        val level = selectedLevel()
        val any = level?.let { venueByLevel[it] }?.entries?.any { !it.isCurrent() } == true
        restoreRowButton.visibility = if (any) View.VISIBLE else View.GONE
    }

    private fun chooseRestore() {
        val level = selectedLevel() ?: return
        val map = venueByLevel[level] ?: return
        val rows = map.entries.filter { !it.isCurrent() }
        if (rows.isEmpty()) return
        val labels = rows.map { venueEntryLabel(it) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(S("Restore a replaced row"))
            .setItems(labels) { _, which ->
                val id = rows[which].id
                val next = map.entries.map { if (it.id == id) restoreVenueEntry(it) else it }
                venueByLevel[level] = map.copy(entries = next)
                refreshVenueChrome()
                render()
            }
            .setNegativeButton(S("Cancel"), null)
            .show()
    }

    private fun venueNoticeShowing(): Boolean =
        this::residualView.isInitialized && residualView.text.toString() == venueDuplicateNotice()

    private fun showVenueDuplicate(map: VenueMap, missing: Boolean) {
        if (!this::residualView.isInitialized) return
        val notice = venueDuplicateNotice()
        val duplicate = map.duplicate || sameKindDuplicate(map.entries)
        when {
            missing -> residualView.text = S("That venue file is missing.")
            duplicate -> residualView.text = notice
            residualView.text == notice -> residualView.text = ""
        }
    }

    private fun selectedVenueDoc(): VenueDoc? {
        val id = venuePickId ?: return null
        return venueDocs.firstOrNull { it.id == id }
    }

    private fun persistMarks() {
        refreshVenueChrome()
    }

    private fun saveBuilding(after: ((Boolean) -> Unit)? = null) {
        if (!needRecordingFolder(this)) {
            after?.invoke(false)
            return
        }
        val level = venueLevel ?: selectedLevel() ?: run {
            after?.invoke(false)
            return
        }
        val saveQuery = MapQuery(mode = ShowMode.STRONGEST)
        val (plain, _) = openWalk(level, saveQuery, false, CONTENTION_FLOOR_DBM, CONTENTION_MARGIN_DB)
        val place = WalkSettings.placeSettings(this)
        val built = buildVenue(
            lines,
            level,
            saveQuery,
            markedSsids.toList(),
            plain,
            gpsLimit(),
            drawn = { screenPoint(it) },
            atApOffsetM = place.atApOffsetM,
            atApOffsetSigmaM = place.atApOffsetSigmaM,
            unknownZM = place.unknownZM,
        )
        val doc = selectedVenueDoc()
        val fileMap = doc?.map ?: VenueMap.empty()
        val openEntries = if (doc != null) venueByLevel[level]?.entries ?: fileMap.entries else fileMap.entries
        val existing = fileMap.copy(entries = openEntries)
        val kept = mergeVenueFloors(
            existing,
            keepUnplacedAnchors(keepUnplacedRadios(venueWithKeptBle(built.map, existing), existing), existing),
            level,
            WalkConstants.DISPLAY_MERGE_M,
        )
        if (doc == null) {
            val wrote = createVenueFile(level, S("Saved"), kept)
            finishVenueSave(wrote, kept, built)
            after?.invoke(wrote)
            return
        }
        val edits = venueEdits(fileMap.entries, kept.entries)
        if (edits.isEmpty()) {
            val wrote = writeVenue(doc, kept)
            finishVenueSave(wrote, kept, built)
            after?.invoke(wrote)
            return
        }
        var settled = false
        fun report(wrote: Boolean) {
            if (settled) return
            settled = true
            after?.invoke(wrote)
        }
        AlertDialog.Builder(this)
            .setTitle(S("Save building radios"))
            .setMessage(edits.joinToString("\n") { venueEditLine(it) })
            .setPositiveButton(S("Save")) { _, _ ->
                val wrote = writeVenue(doc, kept)
                finishVenueSave(wrote, kept, built)
                report(wrote)
            }
            .setNeutralButton(S("Save as new version")) { _, _ ->
                val wrote = createVenueFile(level, versionName(doc), kept)
                finishVenueSave(wrote, kept, built)
                report(wrote)
            }
            .setNegativeButton(S("Cancel")) { _, _ -> report(false) }
            .setOnCancelListener { report(false) }
            .show()
    }

    private fun versionName(doc: VenueDoc): String {
        val base = doc.name.ifEmpty { S("Saved") }
        return S("%1\$s, new version", base)
    }

    private fun createVenueFile(level: String, name: String, map: VenueMap): Boolean {
        return try {
            val created = VenueFiles.create(
                venueDir(),
                level,
                name,
                "saved",
                System.currentTimeMillis(),
                UUID.randomUUID().toString(),
                map,
            )
            rememberVenue(created)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun finishVenueSave(wrote: Boolean, kept: VenueMap, built: VenueBuilt) {
        if (!this::residualView.isInitialized) return
        if (!wrote) {
            residualView.text = S("Could not save the building radios.")
            return
        }
        refreshVenueChrome()
        residualView.text = when {
            kept.duplicate || sameKindDuplicate(kept.entries) -> venueDuplicateNotice()
            built.omitted.isEmpty() -> S("Saved for this level.")
            else -> S("These radios were left out because their pins disagree: %1\$s", built.omitted.joinToString(", "))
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
        refreshVenueChrome()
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
        if (!needRecordingFolder(this)) return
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
        val names = LinkedHashSet<String>()
        for (ssid in markedSsids) if (ssid.isNotEmpty()) names += ssid
        for (line in lines) {
            if (line.level != level) continue
            for (obs in line.bssids.orEmpty()) {
                val ssid = obs.ssid ?: continue
                if (ssid.isEmpty()) continue
                names += ssid
            }
        }
        val list = names.toList()
        val key = level + "\u0000" + list.joinToString("\u0000")
        if (key == buildingSsidKey) {
            syncBuildingBox()
            refreshVenueChrome()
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
        refreshVenueChrome()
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
            val openId = (application as WifiMapperApp).recorder.openRunId
            if (replace && openId != null && sources.any { it.key == openId }) {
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
                library.storeLines(S("Combined walk"), combined)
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
        levelBind = true
        if (choice.walk == WalkSide.MOVING) {
            val index = movingLevels.indexOfFirst { it.id == choice.key.levelId }
            if (index >= 0 && movingLevelPick.selectedItemPosition != index) movingLevelPick.setSelection(index)
        }
        if (levels.size > 1) {
            val index = levels.indexOfFirst { it.id == choice.key.levelId }
            if (index >= 0 && levelPick.selectedItemPosition != index) levelPick.setSelection(index)
        }
        levelBind = false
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
    }
}
