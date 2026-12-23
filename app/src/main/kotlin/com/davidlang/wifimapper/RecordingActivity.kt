package com.davidlang.wifimapper

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.net.wifi.WifiManager
import android.nfc.NfcAdapter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.util.AttributeSet
import com.google.ar.core.ArCoreApk
import com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException
import java.io.File
import java.util.concurrent.Executors

class RecordingActivity : Activity() {
    private lateinit var app: WifiMapperApp
    private lateinit var status: TextView
    private lateinit var moduleStatus: TextView
    private var moduleLine: String? = null
    private lateinit var scanClock: TextView
    private lateinit var recordingRoot: View
    private lateinit var startStop: Button
    private lateinit var pauseWalk: Button
    private lateinit var levels: Spinner
    private lateinit var venuePick: Spinner
    private lateinit var levelLabel: EditText
    private lateinit var markLabel: EditText
    private lateinit var markBssidPick: Spinner
    private lateinit var marks: TextView
    private lateinit var markCard: View
    private lateinit var markScanQr: Button
    private lateinit var qrScanCard: View
    private lateinit var qrScanCaption: TextView
    private lateinit var qrPreview: ImageView
    private lateinit var qrCancel: Button
    private lateinit var blankCover: View
    private lateinit var gpsOn: CheckBox
    private lateinit var bleOn: CheckBox
    private lateinit var stepsOn: CheckBox
    private lateinit var arcoreOn: CheckBox
    private lateinit var uwbOn: CheckBox
    private lateinit var nfcLocations: CheckBox
    private var nfcReaderModeActive = false
    private var isResumedActivity = false
    private val nfcDebouncer = TagTapDebouncer(3000L)
    @Volatile private var qrScanning = false
    private var qrFallback: QrCameraFallback? = null
    private var qrExecutor: java.util.concurrent.ExecutorService? = null
    private var levelBind = false
    private var venueBind = false
    private var venueRows: List<VenueRow> = listOf(VenueRow.None)
    private var venueShownLevel: String? = null
    private var bleBind = false
    private var levelIds: List<String> = emptyList()
    private var arWalker: ArWalker? = null
    private var notice: String? = null
    private var pendingStart = false
    @Volatile private var startingWalk = false
    private var pendingAr = false
    private var cameraChecks = 0
    private val cameraDefaultRetry = Runnable { settleCameraDefault() }
    private var blanked = false
    private var mapGen = 0
    private var page = "walk"
    private var positionNote = ""
    private var mapError: String? = null
    private var statusNotes: List<String> = emptyList()
    private val scanClockTick = Runnable { onScanClockTick() }
    private var walkFilter = WalkFilter(contention = false)
    private var frozenDrawing: LevelDrawing? = null
    private var pendingNewWalk = false
    private lateinit var newWalk: Button
    private lateinit var coverageBar: CoverageBar
    private lateinit var gpsIcon: ImageView
    private lateinit var gpsText: TextView
    private lateinit var arIcon: ImageView
    private lateinit var arText: TextView
    private lateinit var stepIcon: ImageView
    private lateinit var stepText: TextView
    private lateinit var calcIcon: ImageView
    private lateinit var calcText: TextView
    private lateinit var groupCalc: View
    private var lastCalcState: SourceState = SourceState.OFF
    private var lastCalcMeters: Double = Double.NaN
    private val io = AppClock.singleThread()
    private lateinit var mapView: LevelMapView
    private lateinit var mapLevel: TextView
    private lateinit var mapLegend: TextView
    private lateinit var mapDetail: TextView
    private lateinit var followButton: Button
    private lateinit var atApButton: Button
    private lateinit var atApCard: View
    private lateinit var atApFound: TextView
    private lateinit var atApConfirm: Button
    private lateinit var atApReject: Button
    private lateinit var atApLeave: Button
    private lateinit var atApOthers: LinearLayout
    private val atApLock = Object()
    private var atApAnswer: SourceHub.AtApAsk? = null
    @Volatile private var atApRunning = false
    private lateinit var hiddenList: LinearLayout
    private lateinit var thresholdGreen: EditText
    private lateinit var thresholdYellow: EditText
    private lateinit var thresholdOrange: EditText
    private lateinit var planCountry: EditText
    private lateinit var floorEdit: EditText
    private lateinit var marginEdit: EditText
    private lateinit var groupGps: View
    private lateinit var markGps: TextView
    private lateinit var wGps: TextView
    private lateinit var corrGps: TextView
    private lateinit var groupAr: View
    private lateinit var markAr: TextView
    private lateinit var groupSteps: View
    private lateinit var markSteps: TextView
    private lateinit var scanClockProgress: ProgressBar
    private var lastStatusFullText = ""
    private var lastArGen: Int? = null
    private var lastArYawRad: Double? = null
    private var arFitUnstable = false
    internal var navigatingInternal = false
    private var leaveGracePending = false
    private val leaveGraceHandler = Handler(Looper.getMainLooper())
    private val leaveGraceRunnable = Runnable {
        leaveGracePending = false
        if (app.recorder.openRunId != null) {
            app.endRecording()
        }
    }
    private var heard = HeardLists(emptyList(), emptyList())
    private var following = true
    private var shownLevel: String? = null
    private var nextMapDrawAt = 0L
    private var mapWait: Runnable? = null
    private var markChoices: List<BssidObs> = emptyList()
    private var chosenMarkBssid: String? = null
    private var markBind = false
    private var checksReady = false
    private var checksAbsent = false
    private var checksContinued = false
    private var cameraPending = false
    private var arInstallRequested = false

    private val onRecorded: () -> Unit = { if (!isDestroyed) refresh() }
    private val stopThisAr: () -> Unit = { arWalker?.stop() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            checksAbsent = savedInstanceState.getBoolean("checks_absent")
            checksContinued = savedInstanceState.getBoolean("checks_continued")
            arInstallRequested = savedInstanceState.getBoolean("ar_install_requested")
        }
        app = application as WifiMapperApp
        setContentView(R.layout.recording)
        QaBridge.hooks?.showMarker(this)
        QaBridge.hooks?.attach(this)
        applySystemBarInsets()
        title = S("Wi-Fi Mapper")
        status = findViewById(R.id.status)
        status.setOnClickListener {
            val text = lastStatusFullText.ifBlank { status.text?.toString().orEmpty() }
            if (text.isNotBlank()) {
                AlertDialog.Builder(this)
                    .setMessage(text)
                    .setPositiveButton(S("OK"), null)
                    .show()
            }
        }
        moduleStatus = findViewById(R.id.module_status)
        moduleStatus.setOnClickListener { onModuleLineClick() }
        app.hub?.let { wireModule(it) }
        if (intent?.action == RecordingService.ACTION_EXIT) {
            requestExit()
        }
        scanClock = findViewById(R.id.scan_clock)
        recordingRoot = findViewById(R.id.recording_root)
        levels = findViewById(R.id.levels)
        venuePick = findViewById(R.id.venue_files)
        levelLabel = findViewById(R.id.level_label)
        markLabel = findViewById(R.id.mark_label)
        markBssidPick = findViewById(R.id.mark_bssid)
        marks = findViewById(R.id.marks)
        markCard = findViewById(R.id.mark_card)
        markBssidPick.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (markBind) return
                chosenMarkBssid = markChoices.getOrNull(position - 1)?.bssid
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        blankCover = findViewById(R.id.blank_cover)
        findViewById<TextView>(R.id.level_caption).text = S("Level")
        findViewById<TextView>(R.id.venue_caption).text = S("Venue file")
        findViewById<TextView>(R.id.marks_caption).text = S("Marks")
        levelLabel.hint = S("Label")
        markLabel.hint = S("Label")
        levelLabel.styleInputBox()
        markLabel.styleInputBox()
        levels.styleSpinnerBox()
        venuePick.styleSpinnerBox()
        markBssidPick.styleSpinnerBox()
        wireDrawer()
        findViewById<Button>(R.id.use_level).apply {
            text = S("Use this level")
            stylePrimary()
            setOnClickListener { useLevel() }
        }
        startStop = findViewById(R.id.start)
        startStop.stylePrimary()
        pauseWalk = findViewById(R.id.pause_walk)
        pauseWalk.styleWarning()
        newWalk = findViewById(R.id.new_walk)
        newWalk.text = S("New walk")
        newWalk.styleTonal()
        startStop.setOnClickListener {
            when {
                app.recorder.openRunId != null -> {
                    if (app.stoppingRecording) return@setOnClickListener
                    notice = null
                    refresh()
                    app.endRecording()
                    armScanClock()
                    syncNfcReaderMode()
                }
                app.shownRunId != null -> continueWalk()
                else -> onStartClicked()
            }
        }
        pauseWalk.setOnClickListener {
            app.hub?.let { it.setWalkPaused(!it.walkPaused) }
            refresh()
            armScanClock()
        }
        newWalk.setOnClickListener {
            pendingNewWalk = true
            onStartClicked()
        }
        findViewById<Button>(R.id.mark).apply {
            text = S("Mark")
            styleTonal()
            setOnClickListener {
                markCard.visibility = if (markCard.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
        }
        findViewById<Button>(R.id.mark_save).apply {
            text = S("Save mark")
            stylePrimary()
            setOnClickListener { mark() }
        }
        markScanQr = findViewById(R.id.mark_scan_qr)
        markScanQr.text = S("Scan QR")
        markScanQr.styleTonal()
        markScanQr.setOnClickListener { startQrScan() }
        qrScanCard = findViewById(R.id.qr_scan_card)
        qrScanCaption = findViewById(R.id.qr_scan_caption)
        qrScanCaption.text = S("Scanning QR code...")
        qrPreview = findViewById(R.id.qr_preview)
        qrCancel = findViewById(R.id.qr_cancel)
        qrCancel.text = S("Cancel")
        qrCancel.styleTonal()
        qrCancel.setOnClickListener { stopQrScan() }
        findViewById<Button>(R.id.blank).apply {
            text = S("Blank the screen")
            styleTonal()
            setOnClickListener { setBlank(true) }
        }
        findViewById<Button>(R.id.criteria).apply {
            text = ""
            contentDescription = S("Filter")
            styleIconButton(R.drawable.ic_filter)
            setOnClickListener { openCriteria() }
        }
        gpsOn = findViewById(R.id.gps_on)
        bleOn = findViewById(R.id.ble_on)
        stepsOn = findViewById(R.id.steps_on)
        arcoreOn = findViewById(R.id.arcore_on)
        gpsOn.text = S("GPS")
        bleOn.text = S("Record Bluetooth devices we hear")
        stepsOn.text = S("Steps")
        arcoreOn.text = S("Camera tracking")
        uwbOn = findViewById(R.id.uwb_on)
        val sendPosition = findViewById<CheckBox>(R.id.send_position)
        uwbOn.text = S("UWB ranging")
        refreshUwbCheckboxVisibility()
        uwbOn.isChecked = WalkSettings.uwbRanging(this)
        uwbOn.setOnCheckedChangeListener { _, checked ->
            WalkSettings.setUwbRanging(this, checked)
            if (app.recorder.openRunId == null) app.refreshUwb()
        }
        sendPosition.text = S("Send approximate position to the correction service")
        sendPosition.isChecked = WalkSettings.sendApproximatePosition(this)
        sendPosition.setOnCheckedChangeListener { _, checked -> WalkSettings.setSendApproximatePosition(this, checked) }
        findViewById<TextView>(R.id.arcore_notice).text = S("This application runs on Google Play Services for AR (ARCore), which is provided by Google and governed by the Google Privacy Policy")
        val attemptsBox = findViewById<CheckBox>(R.id.record_attempts)
        attemptsBox.text = S("Record scan attempts")
        attemptsBox.isChecked = WalkSettings.recordAttempts(this)
        attemptsBox.setOnCheckedChangeListener { _, checked -> WalkSettings.setRecordAttempts(this, checked) }
        findViewById<TextView>(R.id.channel_plan_caption).text = S("Channel plan")
        val planMode = findViewById<Spinner>(R.id.channel_plan_mode)
        planMode.styleSpinnerBox()
        val planAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            listOf(S("Auto"), S("Country"), S("Superset")),
        )
        planAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        planMode.adapter = planAdapter
        planMode.setSelection(when (WalkSettings.channelPlanMode(this)) {
            "country" -> 1
            "superset" -> 2
            else -> 0
        })
        planMode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val mode = when (position) {
                    1 -> "country"
                    2 -> "superset"
                    else -> "auto"
                }
                WalkSettings.setChannelPlanMode(this@RecordingActivity, mode)
                showChannelGroups()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        planCountry = findViewById<EditText>(R.id.channel_plan_country)
        planCountry.hint = S("Country")
        planCountry.styleInputBox()
        planCountry.setText(WalkSettings.channelPlanCountry(this))
        planCountry.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveCountry(showWarning = true)
        }
        planCountry.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveCountry(showWarning = true)
                true
            } else false
        }
        val planDfs = findViewById<CheckBox>(R.id.channel_plan_dfs)
        planDfs.text = S("DFS")
        planDfs.isChecked = WalkSettings.channelPlanDfs(this)
        planDfs.setOnCheckedChangeListener { _, checked -> WalkSettings.setChannelPlanDfs(this, checked) }
        val planNonstandard = findViewById<CheckBox>(R.id.channel_plan_nonstandard)
        planNonstandard.text = S("Non-standard channels")
        planNonstandard.isChecked = WalkSettings.channelPlanNonstandard(this)
        planNonstandard.setOnCheckedChangeListener { _, checked -> WalkSettings.setChannelPlanNonstandard(this, checked) }
        showChannelGroups()
        gpsOn.isChecked = WalkSettings.gpsOn(this)
        stepsOn.isChecked = WalkSettings.stepsOn(this)
        arcoreOn.isChecked = WalkSettings.arcoreOn(this)
        nfcLocations = findViewById(R.id.nfc_locations)
        nfcLocations.text = S("Support NFC tag locations")
        nfcLocations.isChecked = WalkSettings.nfcLocationsOn(this)
        nfcLocations.setOnCheckedChangeListener { _, checked ->
            WalkSettings.setNfcLocationsOn(this, checked)
            syncNfcReaderMode()
        }
        gpsOn.setOnCheckedChangeListener { _, checked ->
            WalkSettings.setGpsOn(this, checked)
            app.hub?.setGpsEnabled(checked)
        }
        wireBle()
        levels.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (levelBind) return
                reloadVenueSpinner(selectedLevel(create = false))
                refresh()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        venuePick.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (venueBind) return
                applyBleBox(selectedLevel(create = false))
                refresh()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        stepsOn.setOnCheckedChangeListener { _, checked ->
            WalkSettings.setStepsOn(this, checked)
            app.hub?.setStepsEnabled(checked)
            refresh()
        }
        wireArcore()
        settleCameraDefault()
        bindTimeout(R.id.scan_timeout_caption, R.id.scan_timeout, S("Scan timeout. How long one scan may run."), WalkSettings.scanChoices(), WalkSettings.scanTimeoutMs(this)) {
            WalkSettings.setScanTimeoutMs(this, it)
        }
        bindTimeout(R.id.ble_window_caption, R.id.ble_window, S("Bluetooth batch"), WalkSettings.bleWindowChoices(), WalkSettings.bleWindowMs(this)) {
            WalkSettings.setBleWindowMs(this, it)
        }
        bindTimeout(R.id.rtt_timeout_caption, R.id.rtt_timeout, S("RTT timeout"), WalkSettings.rttChoices(), WalkSettings.rttTimeoutMs(this)) {
            WalkSettings.setRttTimeoutMs(this, it)
        }
        bindTimeout(R.id.pause_caption, R.id.pause, S("Scan interval. The time from the end of one scan to the start of the next."), WalkSettings.pauseChoices(), WalkSettings.pauseMs(this)) {
            WalkSettings.setPauseMs(this, it)
        }
        bindWalkName()
        if (!QaBridge.qa && savedInstanceState == null && !PhoneFolder.has(this)) PhoneFolder.ask(this)
        blankCover.setOnClickListener { setBlank(false) }
        walkFilter = if (savedInstanceState != null) {
            savedInstanceState.readWalkFilter(WalkSettings.liveContentionTint(this))
        } else {
            WalkFilter(contention = WalkSettings.liveContentionTint(this))
        }
        bindMap(savedInstanceState)
        val throttle = findViewById<TextView>(R.id.throttle)
        val wifi = getSystemService(WifiManager::class.java)
        val showThrottle = Build.VERSION.SDK_INT >= 30 && throttleOn(wifi)
        throttle.text = throttleScreenText(Build.VERSION.SDK_INT, showThrottle)
        if (showThrottle) throttle.setOnClickListener { openDeveloperSettings() }
        findViewById<TextView>(R.id.contention_floor_caption).text = S("Contention floor")
        findViewById<TextView>(R.id.contention_margin_caption).text = S("Contention margin")
        floorEdit = findViewById(R.id.contention_floor)
        marginEdit = findViewById(R.id.contention_margin)
        floorEdit.styleInputBox()
        marginEdit.styleInputBox()
        floorEdit.setText(WalkSettings.contentionFloor(this).toString())
        marginEdit.setText(WalkSettings.contentionMargin(this).toString())
        val saveContentionAction = { saveContention() }
        floorEdit.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) saveContentionAction() }
        floorEdit.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { saveContentionAction(); true } else false
        }
        marginEdit.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) saveContentionAction() }
        marginEdit.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { saveContentionAction(); true } else false
        }
        findViewById<Button>(R.id.open_dgps).apply {
            text = S("DGPS/NTRIP")
            stylePrimary()
            setOnClickListener {
                navigatingInternal = true
                startActivity(Intent(this@RecordingActivity, DgpsActivity::class.java))
            }
        }
        addSolverSettings(this, findViewById(R.id.settings_solver))
        if (savedInstanceState != null) page = savedInstanceState.getString("page") ?: "walk"
        showNamedPage(page)
        findViewById<TextView>(R.id.startup_title).text = S("Some checks failed.")
        findViewById<Button>(R.id.startup_continue).apply {
            text = S("Continue")
            stylePrimary()
            setOnClickListener {
                checksContinued = true
                hideStartupChecks()
            }
        }
        app.ui = onRecorded
        app.stopAr = stopThisAr
        app.hub?.onLine = onRecorded
        app.recorder.onPlaced = {
            if (!isDestroyed) runOnUiThread { if (!isDestroyed) refresh() }
        }
        reloadLevels(app.recorder.levelId)
        if (app.recorder.openRunId != null && arcoreOn.isChecked) ensureAr()
        val opening = savedInstanceState?.getString("page") ?: intent.getStringExtra(EXTRA_PAGE)
        if (!opening.isNullOrEmpty()) showNamedPage(opening)
        showBuiltInUwb()
        refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("page", page)
        outState.putWalkFilter(walkFilter)
        outState.putBoolean("follow", following)
        outState.putBoolean("checks_absent", checksAbsent)
        outState.putBoolean("checks_continued", checksContinued)
        outState.putBoolean("ar_install_requested", arInstallRequested)
    }

    /** A restored unchecked box is the view from before ARCore answered, not a user choice. */
    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        val unset = !WalkSettings.arcoreStored(this)
        val unsetBle = WalkSettings.bleRecordStored(this) == null
        if (unset) arcoreOn.setOnCheckedChangeListener(null)
        if (unsetBle) bleOn.setOnCheckedChangeListener(null)
        super.onRestoreInstanceState(savedInstanceState)
        if (unsetBle) {
            wireBle()
            applyBleBox(selectedLevel(create = false))
        }
        if (!unset) return
        wireArcore()
        AppClock.removeCallbacks(arcoreOn, cameraDefaultRetry)
        cameraChecks = 0
        settleCameraDefault()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == RecordingService.ACTION_EXIT) {
            requestExit()
        }
        if (intent.action == android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED ||
            intent.action == android.hardware.usb.UsbManager.ACTION_USB_DEVICE_DETACHED
        ) {
            app.hub?.deliverUsb(intent)
        }
        val named = intent.getStringExtra(EXTRA_PAGE)
        if (!named.isNullOrEmpty()) showNamedPage(named)
    }

    override fun onResume() {
        super.onResume()
        isResumedActivity = true
        navigatingInternal = false
        if (leaveGracePending) {
            AppClock.removeCallbacks(leaveGraceHandler, leaveGraceRunnable)
            leaveGracePending = false
        }
        arWalker?.onHostResume()
        checksReady = true
        if (::venuePick.isInitialized) reloadVenueSpinner(selectedLevel(create = false))
        if (arInstallRequested) requestArcoreInstall()
        refreshStartupChecks()
        refreshUwbCheckboxVisibility()
        applyScreen()
        refresh()
        armScanClock()
        syncNfcReaderMode()
    }

    override fun onPause() {
        isResumedActivity = false
        stopQrScan()
        syncNfcReaderMode()
        AppClock.removeCallbacks(scanClock, scanClockTick)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        saveCountry(showWarning = false)
        saveContention()
        saveThresholds()
        val recording = app.recorder.openRunId != null
        if (!recording) {
            arWalker?.onHostPause()
        } else {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            val interactive = pm?.isInteractive != false
            if (!navigatingInternal && interactive) {
                if (!leaveGracePending) {
                    leaveGracePending = true
                    AppClock.postDelayed(leaveGraceHandler, leaveGraceRunnable, 15_000L)
                }
            }
        }
        super.onPause()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppStrings.install(this)
        reapplyStaticStrings()
        refreshMap()
        refresh()
    }

    override fun onDestroy() {
        stopQrScan()
        syncNfcReaderMode()
        if (leaveGracePending) {
            AppClock.removeCallbacks(leaveGraceHandler, leaveGraceRunnable)
            leaveGracePending = false
        }
        if (::scanClock.isInitialized) AppClock.removeCallbacks(scanClock, scanClockTick)
        if (::arcoreOn.isInitialized) AppClock.removeCallbacks(arcoreOn, cameraDefaultRetry)
        arWalker?.stop()
        io.shutdown()
        mapWait?.let { wait ->
            if (::mapView.isInitialized) AppClock.removeCallbacks(mapView, wait)
        }
        if (atApRunning) answerAtAp(SourceHub.AtApAsk("leave"))
        if (app.ui === onRecorded) app.ui = null
        if (app.stopAr === stopThisAr) app.stopAr = null
        if (app.hub?.onLine === onRecorded) app.hub?.onLine = null
        app.hub?.onModuleNotice = null
        app.hub?.onAskOwnAddress = null
        if (app.recorder.onPlaced != null) app.recorder.onPlaced = null
        super.onDestroy()
    }

    override fun onBackPressed() {
        if (qrScanning) {
            stopQrScan()
            return
        }
        if (app.recorder.openRunId != null) {
            moveTaskToBack(true)
            return
        }
        super.onBackPressed()
    }

    private fun onStartClicked() {
        if (startingWalk || app.stoppingRecording) return
        if (app.recorder.openRunId != null) {
            notice = S("A run is already open.")
            refresh()
            return
        }
        pendingStart = true
        val missing = if (QaBridge.qa) emptyList() else wantedPermissions().filter { !granted(this, it) }
        if (missing.isEmpty()) {
            pendingStart = false
            beginRecording()
        } else {
            requestPermissions(missing.toTypedArray(), REQ_PERMISSIONS)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PhoneFolder.REQ || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (PhoneFolder.take(this, uri)) {
            FolderTake.NOT_PHONE -> notice = S("The folder has to be on this phone.")
            FolderTake.FAILED -> notice = S("Could not write that file.")
            FolderTake.OK -> notice = null
        }
        if (!isDestroyed) refresh()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMISSIONS) {
            refreshUwbCheckboxVisibility()
            if (pendingStart) {
                pendingStart = false
                val fineIdx = permissions.indexOf(Manifest.permission.ACCESS_FINE_LOCATION)
                val fineOk = if (fineIdx >= 0) {
                    grantResults[fineIdx] == android.content.pm.PackageManager.PERMISSION_GRANTED
                } else {
                    granted(this, Manifest.permission.ACCESS_FINE_LOCATION)
                }
                if (!fineOk) {
                    refresh()
                    return
                }
                val denied = ArrayList<String>()
                for (i in permissions.indices) {
                    if (grantResults[i] == android.content.pm.PackageManager.PERMISSION_GRANTED) continue
                    permissionDeniedNotice(permissions[i])?.let { denied.add(it) }
                }
                val extra = denied.joinToString(" ").takeIf { it.isNotEmpty() }
                beginRecording(extra)
            }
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
                refresh()
            }
        }
        if (requestCode == REQ_QR_CAMERA) {
            if (grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                startQrScan()
            } else {
                notice = S("Camera permission is required to scan QR codes.")
                refresh()
            }
        }
    }

    private var askingAddress = false

    private fun wireModule(hub: SourceHub) {
        hub.onModuleNotice = { text ->
            moduleLine = text
            if (!isDestroyed) paintModuleLine()
        }
        hub.onAskOwnAddress = { if (!isDestroyed) askModuleAddress() }
        val live = hub.moduleLine()
        if (live.isNotBlank()) {
            moduleLine = live
            paintModuleLine()
        }
    }

    /** The module line is not the status line. Map and GPS notes do not write it. */
    private fun paintModuleLine() {
        if (!::moduleStatus.isInitialized) return
        moduleStatus.text = moduleLine.orEmpty()
    }

    private fun onModuleLineClick() {
        val before = moduleLine.orEmpty()
        if (before.isBlank()) return
        if (app.hub?.dismissModuleFailure() == true) return
        AlertDialog.Builder(this)
            .setMessage(before)
            .setPositiveButton(S("OK"), null)
            .show()
    }

    private fun askModuleAddress() {
        if (QaBridge.qa) {
            val queued = QaBridge.hooks?.takeAnswer("module_address")
            if (queued == null) {
                QaBridge.hooks?.noteWaiting("module_address")
                return
            }
            val hex = queued.optString("hex")
            if (hex.isNotEmpty()) app.hub?.saveModuleAddress(hex)
            return
        }
        if (askingAddress || isDestroyed) return
        askingAddress = true
        val input = EditText(this)
        input.hint = moduleAddressPrompt()
        val dialog = AlertDialog.Builder(this)
            .setMessage(moduleOwnAddressMessage())
            .setView(input)
            .setPositiveButton(S("Save")) { _, _ ->
                val hex = deviceHex(input.text?.toString().orEmpty())
                if (hex == null || hex in BLOCKED_ANCHOR) {
                    notice = moduleAddressPrompt()
                    refresh()
                    return@setPositiveButton
                }
                app.hub?.saveModuleAddress(hex)
            }
            .setNegativeButton(S("Cancel"), null)
            .create()
        dialog.setOnDismissListener { askingAddress = false }
        dialog.show()
    }

    private fun beginRecording(extraNotice: String? = null) {
        if (startingWalk) return
        notice = null
        if (!needRecordingFolder(this)) {
            refresh()
            return
        }
        if (!QaBridge.qa && !granted(this, Manifest.permission.ACCESS_FINE_LOCATION)) {
            refresh()
            return
        }
        if (venueRowBlocksStart(venueRows, venuePick.selectedItemPosition)) {
            notice = S("Pick a venue file.")
            refresh()
            return
        }
        val choice = venueChoice()
        val id = selectedLevel(create = true)
        if (id == null) {
            notice = S("Pick a level before starting.")
            refresh()
            return
        }
        val typed = levelLabel.text?.toString()
        if (levels.selectedItemPosition > 0) app.recorder.chooseLevel(id, false, null, typed)
        val (bleOnNow, bleAllow) = currentBle(id)
        app.recorder.setBleLive(bleOnNow, bleAllow)
        val qa = QaBridge.qa
        val hub = app.hub ?: SourceHub(applicationContext, app.recorder).also { app.hub = it }
        val association = if (qa) {
            associationAtStart(QaBridge.hooks?.association() ?: Association(associated = false))
        } else {
            try {
                associationAtStart(sampleAssociation(this))
            } catch (_: Throwable) {
                associationAtStart(Association(associated = false))
            }
        }
        val sdkNow = Build.VERSION.SDK_INT
        val base = if (qa) (QaBridge.hooks?.capabilities() ?: readCapabilities(this)) else readCapabilities(this)
        val ntrip = if (qa) NtripConfig("", 0, "", "", "", 0L, 0L) else WalkSettings.ntrip(this)
        val frozenPlan = freezeChannelPlan(
            this,
            WalkSettings.channelPlanMode(this),
            WalkSettings.channelPlanCountry(this),
            WalkSettings.channelPlanDfs(this),
            WalkSettings.channelPlanNonstandard(this),
        )
        val appContext = applicationContext
        val gpsChecked = gpsOn.isChecked
        val stepsChecked = stepsOn.isChecked
        val arcoreChecked = arcoreOn.isChecked
        val startupChecks = startupChecksOf(
            readStartupCheckInput(
                this,
                cameraOn = arcoreOn.isChecked,
                cameraUnset = !WalkSettings.arcoreStored(this),
                bluetoothRecordOn = bleOnNow,
            ),
        )
        val scanThrottle = if (sdkNow >= 30) throttleOn(getSystemService(WifiManager::class.java)) else null
        val nameFormat = WalkSettings.walkNameFormat(this)
        val fsyncOn = WalkSettings.fsyncOn(this)
        val recordAttempts = WalkSettings.recordAttempts(this)
        startingWalk = true
        refresh()
        io.execute {
            val uwbAngles = if (qa) null else uwbAngleSupport(appContext)
            val identity = if (qa) WifiMacRead(wifiMacUnavailable = true) else readWifiIdentity(appContext)
            val caps = base.copy(
            ntripHost = ntrip.host.takeIf { it.isNotBlank() },
            ntripMount = ntrip.mount.takeIf { it.isNotBlank() },
            ntripIntervalMs = ntrip.intervalMs,
            ntripMinIntervalMs = ntrip.minIntervalMs,
            versionName = versionNameOf(appContext),
            automaticTime = automaticTimeOn(appContext),
            scanTimeoutMs = WalkSettings.scanTimeoutMs(appContext),
            rttTimeoutMs = WalkSettings.rttTimeoutMs(appContext),
            pauseMs = WalkSettings.pauseMs(appContext),
            bleWindowMs = WalkSettings.bleWindowMs(appContext),
            bleExtended = if (qa) base.bleExtended else leExtendedAdvertising(appContext),
            bleRecord = bleOnNow,
            bleAllow = if (bleOnNow) bleAllow else null,
            bleReason = bleNoListReason(bleOnNow, bleAllow),
            stepDriftM = WalkSettings.stepDriftM(appContext),
            moveNoticeM = WalkSettings.moveNoticeM(appContext),
            arcoreScaleMin = WalkSettings.arcoreScaleMin(appContext),
            arcoreScaleMax = WalkSettings.arcoreScaleMax(appContext),
            gpsPairFactor = WalkSettings.gpsPairFactor(appContext),
            directionDisagreeDeg = WalkSettings.directionDisagreeDeg(appContext),
            outlierSigma = WalkSettings.outlierSigma(appContext),
            unknownZM = WalkSettings.unknownZM(appContext),
            venueMaxM = WalkSettings.venueMaxM(appContext),
            rttMaxStddevM = WalkSettings.rttMaxStddevM(appContext),
            rttMinSuccesses = WalkSettings.rttMinSuccesses(appContext),
            rttMaxM = WalkSettings.rttMaxM(appContext),
            fitStrongM = WalkSettings.fitStrongM(appContext),
            fitWeakM = WalkSettings.fitWeakM(appContext),
            residualSolidM = WalkSettings.residualSolidM(appContext),
            residualStrongM = WalkSettings.residualStrongM(appContext),
            residualWeakM = WalkSettings.residualWeakM(appContext),
            gpsResidualRms = WalkSettings.gpsResidualRms(appContext),
            stopCorrSource = WalkSettings.stopCorrSource(appContext),
            gpsCorrTimeS = WalkSettings.gpsCorrTimeS(appContext),
            stopCorrMinFixes = WalkSettings.stopCorrMinFixes(appContext),
            channelPlan = frozenPlan.mode,
            channelPlanCountry = frozenPlan.country,
            channelPlanDfs = frozenPlan.dfs,
            channelPlanNonstandard = frozenPlan.nonstandard,
            channelPlanCellularIso = frozenPlan.cellularIso,
            channelPlanSimIso = frozenPlan.simIso,
            channelPlanCountryIe = frozenPlan.countryIe,
            channelPlanCountryIeCount = frozenPlan.countryIeCount,
            channelPlanAllowed = frozenPlan.allowedText,
            channelPlanLocale = frozenPlan.localeIso,
            dwellMs = WalkSettings.dwellMs(appContext),
            rttRetryMs = WalkSettings.rttRetryMs(appContext),
            uwbTimeoutMs = WalkSettings.uwbTimeoutMs(appContext),
            regdbVersion = Regdb.VERSION,
            bleActive = !bleScanPassive(
                Build.VERSION.SDK_INT,
                if (Build.VERSION.SDK_INT >= 36) Build.VERSION.SDK_INT_FULL else 0,
            ),
            uwbMaxErrorM = WalkSettings.uwbMaxErrorM(appContext),
            uwbMinCount = WalkSettings.uwbMinCount(appContext),
            uwbOffAxisDeg = WalkSettings.uwbOffAxisDeg(appContext),
            uwbAngleWeight = WalkSettings.uwbAngleWeight(appContext),
            uwbModuleOffsetM = WalkSettings.uwbModuleOffsetM(appContext),
            uwbModuleOffsetSigmaM = WalkSettings.uwbModuleOffsetSigmaM(appContext),
            uwbPhoneOffsetM = WalkSettings.uwbPhoneOffsetM(appContext),
            uwbPhoneOffsetSigmaM = WalkSettings.uwbPhoneOffsetSigmaM(appContext),
            rttOffsetM = WalkSettings.rttOffsetM(appContext),
            rttOffsetSigmaM = WalkSettings.rttOffsetSigmaM(appContext),
            phoneHeightM = WalkSettings.phoneHeightM(appContext),
            phoneHeightSigmaM = WalkSettings.phoneHeightSigmaM(appContext),
            triDegenErrM = WalkSettings.triDegenErrM(appContext),
            uwbAngleSigmaDeg = WalkSettings.uwbAngleSigmaDeg(appContext),
            rttNoiseFloorM = WalkSettings.rttNoiseFloorM(appContext),
            uwbPhoneNoiseFloorM = WalkSettings.uwbPhoneNoiseFloorM(appContext),
            uwbModuleNoiseFloorM = WalkSettings.uwbModuleNoiseFloorM(appContext),
            triDriftSlopeSigma = WalkSettings.triDriftSlopeSigma(appContext),
            tri3dMinRanges = WalkSettings.tri3dMinRanges(appContext),
            tri3dMinZSpreadM = WalkSettings.tri3dMinZSpreadM(appContext),
            triMirrorMotionMaxM = WalkSettings.triMirrorMotionMaxM(appContext),
            rssiMinAps = WalkSettings.rssiMinAps(appContext),
            rssiMinDbm = WalkSettings.rssiMinDbm(appContext),
            rssiAgreeDb = WalkSettings.rssiAgreeDb(appContext),
            fieldUtMin = WalkSettings.fieldUtMin(appContext),
            fieldUtMax = WalkSettings.fieldUtMax(appContext),
            wifiIface = identity.iface,
            wifiMac = identity.wifiMac,
            wifiMacSource = identity.wifiMacSource,
            wifiMacFactory = identity.wifiMacFactory,
            wifiMacUnavailable = identity.wifiMacUnavailable,
            dhcpHostname = association.dhcpHostname,
            dhcpHostnameUnavailable = association.dhcpHostnameUnavailable,
            netHostname = identity.netHostname,
            scanThrottle = scanThrottle,
            checks = startupChecks,
            scanThrottleToggle = if (sdkNow >= 30) null else false,
            atApConfirm = WalkSettings.atApConfirm(appContext),
            atApSsidFilter = WalkSettings.atApSsidFilter(appContext),
            atApBands = WalkSettings.atApBands(appContext),
            rttAtApM = WalkSettings.rttAtApM(appContext),
            atApMoveM = WalkSettings.atApMoveM(appContext),
            lldpListen = WalkSettings.lldpListen(appContext),
            lldpTimeoutMs = WalkSettings.lldpTimeoutMs(appContext),
            venueId = if (choice.first.none) null else choice.first.id,
            venueName = if (choice.first.none) null else choice.first.name,
            venueSavedMs = if (choice.first.none) null else choice.first.savedMs,
            venueSource = if (choice.first.none) null else choice.first.source,
            venueNone = if (choice.first.none) true else null,
            gpsOff = if (gpsChecked) null else true,
            stepsOff = if (stepsChecked) null else true,
            arcoreOff = if (arcoreChecked) null else true,
            uwbRanging = if (qa) base.uwb else if (uwbReady(appContext)) null else false,
            uwbAzimuth = if (qa) base.uwbAzimuth else uwbAngles?.first,
            uwbElevation = if (qa) base.uwbElevation else uwbAngles?.second,
            )
            val started = try {
                app.recorder.nameFormat = nameFormat
                app.recorder.start(
                    id,
                    caps,
                    nowClocks(null),
                    association,
                    choice.second,
                    fsyncOn,
                    recordAttempts,
                )
            } catch (_: IllegalStateException) {
                false
            }
            runOnUiThread {
                startingWalk = false
                if (isDestroyed) {
                    if (started) app.endRecording()
                    return@runOnUiThread
                }
                if (!started) {
                    if (app.recorder.openRunId != null) {
                        notice = S("A run is already open.")
                    }
                    pendingNewWalk = false
                    if (app.recorder.walkFull) app.endRecording()
                    refresh()
                    return@runOnUiThread
                }
                finishOpenWalk(hub, id, association, bleOnNow, bleAllow, qa, base, caps, extraNotice)
            }
        }
    }

    private fun finishOpenWalk(
        hub: SourceHub,
        id: String,
        association: Association,
        bleOnNow: Boolean,
        bleAllow: List<String>,
        qa: Boolean,
        base: RunInfo,
        caps: RunInfo,
        extraNotice: String?,
    ) {
        val gnssRegistered = if (qa) caps.gnssMeasurements else hub.ensureGnss()
        if (!app.recorder.sealStartRun(gnssRegistered)) {
            app.endRecording()
            notice = S("Could not write that file.")
            refresh()
            return
        }
        notice = extraNotice
        pendingNewWalk = false
        app.shownRunId = app.recorder.openRunId
        app.shownFileName = app.runs.sessionFileName
        frozenDrawing = null
        hub.onLine = onRecorded
        wireModule(hub)
        hub.start(
            SessionOptions(
                gps = gpsOn.isChecked,
                steps = stepsOn.isChecked,
                arcore = arcoreOn.isChecked,
                uwb = if (qa) base.uwb == true else uwbReady(this),
                scanTimeoutMs = WalkSettings.scanTimeoutMs(this),
                rttTimeoutMs = WalkSettings.rttTimeoutMs(this),
                pauseMs = WalkSettings.pauseMs(this),
                rttRetryMs = caps.rttRetryMs ?: WalkConstants.RTT_RETRY_MS,
                uwbTimeoutMs = caps.uwbTimeoutMs ?: WalkConstants.UWB_TIMEOUT_MS,
                bleWindowMs = caps.bleWindowMs ?: WalkConstants.BLE_WINDOW_MS,
                bleExtended = caps.bleExtended,
                association = association,
                bleRecord = bleOnNow,
                bleAllow = bleAllow,
            ),
        )
        if (!qa) hub.deliverUsb(intent)
        if (!qa && arcoreOn.isChecked && granted(this, Manifest.permission.CAMERA)) ensureAr()
        if (!qa && association.associated) {
            val appContext = applicationContext
            val sampled = association
            val runAtLookup = app.recorder.openRunId
            io.execute {
                val named = try {
                    attachLinkNames(appContext, sampled)
                } catch (_: Throwable) {
                    sampled.copy(ptrOutcome = "not_available", dhcpOutcome = "not_observed", dhcpHostnameUnavailable = true)
                }
                if (runAtLookup != null && app.recorder.openRunId == runAtLookup) {
                    app.recorder.guardWrite {
                        app.recorder.addAssociation(app.hub?.clocks() ?: nowClocks(null), named)
                    }
                }
                runOnUiThread { if (!isDestroyed) refresh() }
            }
        }
        reloadLevels(id)
        refresh()
        applyScreen()
        armScanClock()
        syncNfcReaderMode()
    }

    private fun useLevel() {
        notice = null
        val recording = app.recorder.openRunId != null
        val id = selectedLevel(create = true) ?: run {
            notice = S("Pick a level before starting.")
            refresh()
            return
        }
        if (recording && venueRowBlocksStart(venueRows, venuePick.selectedItemPosition)) {
            notice = S("Pick a venue file.")
            refresh()
            return
        }
        val choice = venueChoice()
        val (bleOnNow, bleAllow) = currentBle(id)
        app.recorder.setBleLive(bleOnNow, bleAllow)
        if (recording) app.hub?.applyBle(bleOnNow, bleAllow)
        val clocks = if (recording) app.hub?.clocks() ?: nowClocks(null) else null
        val levelChanged = recording && app.recorder.levelId != null && app.recorder.levelId != id
        if (levelChanged) {
            arWalker?.beginRestart()
            app.hub?.finishLevelSegment()
        }
        val nextSegment = app.recorder.chooseLevel(
            id,
            recording && app.recorder.promptOpen,
            clocks,
            levelLabel.text?.toString(),
            choice.second,
            choice.first,
            minSegmentId = app.arGeneration.value,
        )
        if (levelChanged && nextSegment != null) {
            app.arGeneration.adopt(nextSegment)
            arWalker?.restartSession(targetGeneration = nextSegment)
        }
        if (recording) {
            app.hub?.refreshDeclination()
            app.hub?.refreshModuleDevices(levelChanged = true)
        }
        reloadLevels(id)
        refresh()
    }

    private fun mark() {
        if (app.recorder.openRunId == null) return
        notice = null
        val clocks = app.hub?.clocks() ?: nowClocks(null)
        val snap = app.hub?.snapshot()
        app.recorder.guardWrite {
            app.recorder.addMark(clocks, markLabel.text?.toString(), snap, chosenMarkBssid)
        }
        refresh()
    }

    private fun applyHarnessLevelAndVenue(body: org.json.JSONObject) {
        val label = body.optStringOrNull("label")
        if (label != null && ::levelLabel.isInitialized) levelLabel.setText(label)
        val level = body.optStringOrNull("level")
        var targetLevelId: String? = null
        if (level != null) {
            val entries = app.recorder.levels()
            val matched = entries.firstOrNull { it.id == level }
                ?: entries.firstOrNull { !it.label.isNullOrBlank() && it.label.equals(level, ignoreCase = true) }
            targetLevelId = matched?.id ?: level
            if (matched == null) app.recorder.registerLevel(targetLevelId, label)
            if (::levels.isInitialized) reloadLevels(targetLevelId)
        }
        val venue = body.optStringOrNull("venue")
        if (venue != null && ::venuePick.isInitialized) {
            val levelForVenue = targetLevelId ?: selectedLevel(create = false) ?: app.recorder.levelId
            reloadVenueSpinner(levelForVenue)
            val idx = if (venue.equals("none", ignoreCase = true)) {
                venueRows.indexOfFirst { it is VenueRow.None }
            } else {
                val byId = venueRows.indexOfFirst { it is VenueRow.File && it.doc.id == venue }
                if (byId >= 0) byId
                else venueRows.indexOfFirst { it is VenueRow.File && it.doc.name.equals(venue, ignoreCase = true) }
            }
            if (idx >= 0) {
                venueBind = true
                venuePick.setSelection(idx)
                venueBind = false
                if (::bleOn.isInitialized) applyBleBox(levelForVenue)
            }
        }
    }

    internal fun runHarnessPress(control: String, body: org.json.JSONObject) {
        when (control) {
            "start", "new" -> {
                applyHarnessLevelAndVenue(body)
                onStartClicked()
            }
            "stop" -> {
                notice = null
                app.endRecording()
                refresh()
                armScanClock()
                syncNfcReaderMode()
            }
            "mark" -> {
                val label = body.optStringOrNull("label")
                if (label != null && ::markLabel.isInitialized) markLabel.setText(label)
                mark()
            }
            "level" -> {
                applyHarnessLevelAndVenue(body)
                useLevel()
            }
            "pause" -> {
                app.hub?.let { it.setWalkPaused(!it.walkPaused) }
                refresh()
            }
            else -> QaBridge.hooks?.noteWaiting("press")
        }
    }

    internal fun runHarnessAnswer(body: org.json.JSONObject) {
        when (body.optString("what")) {
            "level" -> runHarnessPress("level", body)
            "at_ap" -> answerAtAp(SourceHub.AtApAsk(body.optString("kind", "leave"), body.optInt("index", 0)))
            "module_address" -> {
                val hex = body.optString("hex")
                if (hex.isNotEmpty()) app.hub?.saveModuleAddress(hex)
            }
        }
    }

    internal fun deliverNfc(uid: String, label: String) {
        recordCaptured("nfc", label, uid)
        if (!isDestroyed) refresh()
    }

    internal fun deliverQr(text: String) {
        recordCaptured("qr", text, null)
        if (!isDestroyed) refresh()
    }

    private fun recordCaptured(source: String, label: String, uid: String?) {
        val clocks = app.hub?.clocks() ?: nowClocks(null)
        val snap = app.hub?.snapshot()
        app.recorder.guardWrite {
            app.recorder.addMark(clocks, label, snap, markBssid = null, markSource = source, nfcUid = uid)
        }
    }

    private fun atAp() {
        if (app.recorder.openRunId == null || atApRunning) return
        val hub = app.hub ?: return
        atApRunning = true
        notice = S("Searching for AP...")
        refresh()
        val label = markLabel.text?.toString()
        io.execute {
            val done = hub.runAtAp(label, ::askAtAp)
            runOnUiThread {
                atApRunning = false
                hideAtApCard()
                notice = if (done == "none") S("There is no scan yet.") else null
                refresh()
            }
        }
    }

    private fun askAtAp(detail: String, others: List<Pair<Int, String>>): SourceHub.AtApAsk {
        if (QaBridge.qa) return askAtApQueued()
        runOnUiThread { showAtApCard(detail, others) }
        synchronized(atApLock) {
            while (atApAnswer == null) {
                try {
                    AppClock.wait(atApLock)
                } catch (_: InterruptedException) {
                    return SourceHub.AtApAsk("leave")
                }
            }
            val answer = atApAnswer ?: SourceHub.AtApAsk("leave")
            atApAnswer = null
            return answer
        }
    }

    private fun askAtApQueued(): SourceHub.AtApAsk {
        fun from(body: org.json.JSONObject) =
            SourceHub.AtApAsk(body.optString("kind", "leave"), body.optInt("index", 0))
        QaBridge.hooks?.takeAnswer("at_ap")?.let { return from(it) }
        synchronized(atApLock) {
            atApAnswer?.let {
                atApAnswer = null
                return it
            }
        }
        val hooks = QaBridge.hooks
        hooks?.holdPrompt("at_ap")
        if (hooks?.answerQueued("at_ap") != true) hooks?.noteWaiting("at_ap")
        try {
            synchronized(atApLock) {
                while (atApAnswer == null) {
                    hooks?.takeAnswer("at_ap")?.let {
                        hooks.clearPrompt("at_ap")
                        return from(it)
                    }
                    try {
                        AppClock.wait(atApLock)
                    } catch (_: InterruptedException) {
                        return SourceHub.AtApAsk("leave")
                    }
                }
                val answer = atApAnswer ?: SourceHub.AtApAsk("leave")
                atApAnswer = null
                hooks?.clearPrompt("at_ap")
                return answer
            }
        } finally {
            hooks?.releasePrompt("at_ap")
        }
    }

    private fun showAtApCard(detail: String, others: List<Pair<Int, String>>) {
        atApFound.text = S("Found %1\$s", detail)
        atApOthers.removeAllViews()
        atApConfirm.visibility = View.VISIBLE
        atApReject.visibility = View.VISIBLE
        atApConfirm.setOnClickListener { answerAtAp(SourceHub.AtApAsk("confirm")) }
        atApReject.setOnClickListener { showAtApOthers(others) }
        atApLeave.setOnClickListener { answerAtAp(SourceHub.AtApAsk("leave")) }
        atApCard.visibility = View.VISIBLE
    }

    private fun showAtApOthers(others: List<Pair<Int, String>>) {
        app.hub?.releaseApJoin()
        atApOthers.removeAllViews()
        atApConfirm.visibility = View.GONE
        atApReject.visibility = View.GONE
        for ((index, text) in others) {
            val button = Button(this)
            button.text = text
            button.setOnClickListener { answerAtAp(SourceHub.AtApAsk("pick", index)) }
            atApOthers.addView(button)
        }
    }

    private fun answerAtAp(answer: SourceHub.AtApAsk) {
        hideAtApCard()
        synchronized(atApLock) {
            atApAnswer = answer
            atApLock.notifyAll()
        }
    }

    private fun hideAtApCard() {
        if (::atApCard.isInitialized) atApCard.visibility = View.GONE
    }

    private fun wireBle() {
        bleOn.setOnCheckedChangeListener { _, checked ->
            if (bleBind) return@setOnCheckedChangeListener
            WalkSettings.setBleRecordOn(this, checked)
            val id = app.recorder.levelId ?: selectedLevel(create = false)
            val allow = if (checked) bleAllowFor(id) else emptyList()
            app.recorder.setBleLive(checked, allow)
            app.hub?.applyBle(checked, allow)
            refresh()
        }
    }

    private fun applyBleBox(levelId: String?) {
        val on = bleRecordOn(WalkSettings.bleRecordStored(this), bleAllowFor(levelId))
        if (bleOn.isChecked == on) return
        bleBind = true
        bleOn.isChecked = on
        bleBind = false
    }

    private fun currentBle(levelId: String?): Pair<Boolean, List<String>> {
        applyBleBox(levelId)
        val on = bleOn.isChecked
        val allow = if (on) bleAllowFor(levelId) else emptyList()
        return on to allow
    }

    private fun bleAllowFor(levelId: String?): List<String> {
        if (levelId.isNullOrEmpty()) return emptyList()
        val map = if (::venuePick.isInitialized && venueShownLevel == levelId) {
            val row = selectedVenueRow()
            if (row is VenueRow.File) row.doc.map else VenueMap.empty()
        } else if (app.recorder.openRunId != null && app.recorder.levelId == levelId) {
            app.recorder.venueForLevel(levelId)
        } else {
            VenueMap.empty()
        }
        return bleAllowMacs(map.ble.map { it.address })
    }

    private fun venueDir(): NamedDir = app.runs.venueDir()

    private fun selectedVenueRow(): VenueRow {
        if (!::venuePick.isInitialized) return VenueRow.None
        return venueRows.getOrNull(venuePick.selectedItemPosition) ?: VenueRow.None
    }

    private fun venueChoice(): Pair<VenueStamp, VenueMap> {
        return when (val row = selectedVenueRow()) {
            is VenueRow.File -> VenueStamp(false, row.doc.id, row.doc.name, row.doc.savedMs, row.doc.source) to row.doc.map
            else -> VenueStamp(true) to VenueMap.empty()
        }
    }

    private fun reloadVenueSpinner(levelId: String?) {
        if (!::venuePick.isInitialized) return
        val same = levelId == venueShownLevel && venuePick.adapter != null
        val previous = if (same) selectedVenueRow() else null
        venueShownLevel = levelId
        val files = if (levelId.isNullOrEmpty()) emptyList() else VenueFiles.list(venueDir(), levelId)
        venueRows = venueRowsFor(files)
        val labels = ArrayList(venueRows.map { venueRowLabel(it) })
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        val index = when (previous) {
            is VenueRow.File -> venueRows.indexOfFirst { it is VenueRow.File && it.doc.id == previous.doc.id }
            VenueRow.None -> venueRows.indexOfFirst { it is VenueRow.None }
            VenueRow.Ask -> venueRows.indexOfFirst { it is VenueRow.Ask }
            null -> 0
        }.let { if (it < 0) 0 else it }
        venueBind = true
        venuePick.adapter = adapter
        venuePick.setSelection(index)
        venueBind = false
        if (::bleOn.isInitialized) applyBleBox(levelId)
    }

    private fun showBuiltInUwb() {
        if (isDestroyed || !::arcoreOn.isInitialized) return
        val input = readStartupCheckInput(
            this,
            cameraOn = arcoreOn.isChecked,
            cameraUnset = !WalkSettings.arcoreStored(this),
            bluetoothRecordOn = bluetoothRecordWanted(),
        )
        findViewById<TextView>(R.id.built_in_uwb)?.text = builtInUwbSentence(input.builtInUwb)
    }

    private fun refreshStartupChecks() {
        if (isDestroyed || !checksReady) return
        showBuiltInUwb()
        if (checksContinued || app.recorder.openRunId != null) {
            if (app.recorder.openRunId != null) checksContinued = true
            hideStartupChecks()
            return
        }
        if (checksAbsent) return
        val input = readStartupCheckInput(
            this,
            cameraOn = arcoreOn.isChecked,
            cameraUnset = !WalkSettings.arcoreStored(this),
            bluetoothRecordOn = bluetoothRecordWanted(),
        )
        val waiting = input.arcore == ArcoreAvailability.TRANSIENT && cameraPending
        val rows = startupRows(input)
        if (waiting && rows.isEmpty()) {
            hideStartupChecks()
            return
        }
        if (!waiting) checksAbsent = rows.isEmpty()
        if (!startupScreenShown(rows.size, runOpen = false, continued = false)) {
            hideStartupChecks()
            return
        }
        val holder = findViewById<LinearLayout>(R.id.startup_rows)
        holder.removeAllViews()
        val pad = (12 * resources.displayMetrics.density).toInt()
        for (kind in rows) {
            val view = TextView(this)
            view.text = startupRowText(kind)
            view.setPadding(0, pad, 0, pad)
            view.setTextColor(0xFF1565C0.toInt())
            view.setOnClickListener { openStartupRow(kind) }
            holder.addView(
                view,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        showNamedPage("prepare")
        findViewById<View>(R.id.startup_checks).visibility = View.VISIBLE
    }

    private fun hideStartupChecks() {
        if (isDestroyed) return
        findViewById<View>(R.id.startup_checks).visibility = View.GONE
    }

    /** The box is on and the venue file shown for this level has no Bluetooth address. */
    private fun bleListMissing(): Boolean {
        if (!::bleOn.isInitialized || !bleOn.isChecked) return false
        val id = if (::levels.isInitialized) selectedLevel(create = false) else app.recorder.levelId
        return bleAllowFor(id).isEmpty()
    }

    private fun bluetoothRecordWanted(): Boolean {
        val level = if (::levels.isInitialized) selectedLevel(create = false) else null
        val allow = bleAllowFor(level)
        return bleScanWanted(bleRecordOn(WalkSettings.bleRecordStored(this), allow), allow)
    }

    private fun showChannelGroups() {
        val view = findViewById<TextView>(R.id.channel_plan_groups) ?: return
        val mode = WalkSettings.channelPlanMode(this)
        val frozen = freezeChannelPlan(
            this,
            mode,
            WalkSettings.channelPlanCountry(this),
            WalkSettings.channelPlanDfs(this),
            WalkSettings.channelPlanNonstandard(this),
        )
        val useTable = mode != "superset"
        val groups = channelGroups(if (useTable) frozen.country else null, frozen.allowedMhz.orEmpty(), useTable)
        view.text = channelGroupText(groups)
    }

    private fun startupRowText(kind: StartupRowKind): String {
        return when (kind) {
            StartupRowKind.LOCATION_PERMISSION -> S("Fine location is not allowed.")
            StartupRowKind.CAMERA_PERMISSION -> S("The camera is not allowed.")
            StartupRowKind.BLUETOOTH_PERMISSION -> S("Bluetooth scanning is not allowed.")
            StartupRowKind.NEARBY_WIFI -> S("Nearby Wi-Fi devices are not allowed.")
            StartupRowKind.ACTIVITY_RECOGNITION -> S("Activity recognition is not allowed.")
            StartupRowKind.LOCATION_SERVICES -> S("Location services are off.")
            StartupRowKind.WIFI -> S("Wi-Fi is off.")
            StartupRowKind.BLUETOOTH -> S("Bluetooth is off.")
            StartupRowKind.BATTERY -> S("Battery use is restricted.")
            StartupRowKind.THROTTLE -> throttleScreenText(Build.VERSION.SDK_INT, true)
            StartupRowKind.ARCORE_NOT_INSTALLED -> S("ARCore is not installed.")
            StartupRowKind.ARCORE_TOO_OLD -> S("ARCore is too old.")
            StartupRowKind.GNSS_FULL -> S("On Android 8 through 11, turn on Developer options, then Force full GNSS measurements. This app cannot see whether that option is on.")
            StartupRowKind.MOBILE_DATA -> S("A correction host is set. Turn on Developer options, Networking, Mobile data always active. This app does not change that setting.")
        }
    }

    private fun openStartupRow(kind: StartupRowKind) {
        when (kind) {
            StartupRowKind.LOCATION_PERMISSION,
            StartupRowKind.CAMERA_PERMISSION,
            StartupRowKind.BLUETOOTH_PERMISSION,
            StartupRowKind.NEARBY_WIFI,
            StartupRowKind.ACTIVITY_RECOGNITION,
            -> openAppDetails()
            StartupRowKind.LOCATION_SERVICES -> openSettings(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            StartupRowKind.WIFI -> openSettings(Intent(Settings.ACTION_WIFI_SETTINGS))
            StartupRowKind.BLUETOOTH -> openSettings(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            StartupRowKind.BATTERY -> openSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            StartupRowKind.THROTTLE,
            StartupRowKind.GNSS_FULL,
            StartupRowKind.MOBILE_DATA,
            -> openDeveloperSettings()
            StartupRowKind.ARCORE_NOT_INSTALLED,
            StartupRowKind.ARCORE_TOO_OLD,
            -> requestArcoreInstall()
        }
    }

    private fun openAppDetails() {
        openSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    private fun openDeveloperSettings() {
        openSettings(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
    }

    private fun openSettings(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: Throwable) {
        }
    }

    private fun requestArcoreInstall() {
        if (QaBridge.qa) return
        if (Build.VERSION.SDK_INT < 24) {
            arInstallRequested = false
            onArcoreInstallFinished(cancelled = true)
            return
        }
        val userRequested = !arInstallRequested
        try {
            when (ArCoreApk.getInstance().requestInstall(this, userRequested)) {
                ArCoreApk.InstallStatus.INSTALL_REQUESTED -> arInstallRequested = true
                ArCoreApk.InstallStatus.INSTALLED -> {
                    arInstallRequested = false
                    onArcoreInstallFinished(cancelled = false)
                }
                else -> {
                    arInstallRequested = false
                    onArcoreInstallFinished(cancelled = true)
                }
            }
        } catch (_: UnavailableUserDeclinedInstallationException) {
            arInstallRequested = false
            onArcoreInstallFinished(cancelled = true)
        } catch (_: Throwable) {
            arInstallRequested = false
            onArcoreInstallFinished(cancelled = true)
        }
    }

    /** A cancel does not write the camera off. Success settles an unset box and does not store it. */
    private fun onArcoreInstallFinished(cancelled: Boolean) {
        val wasStored = WalkSettings.arcoreStored(this)
        if (arcoreStoredAfterInstall(wasStored, cancelled) != wasStored) return
        if (!cancelled) settleCameraDefault()
    }

    private fun wireArcore() {
        arcoreOn.setOnCheckedChangeListener { _, checked ->
            WalkSettings.setArcoreOn(this, checked)
            app.hub?.setArcoreEnabled(checked)
            if (!checked) {
                arWalker?.stop()
            } else {
                followCameraOn()
            }
            refresh()
        }
    }

    /** An unset camera box waits until ARCore answers. A stored choice is not replaced. On still asks before the camera starts. */
    private fun settleCameraDefault() {
        if (isDestroyed) return
        if (!WalkSettings.arcoreStored(this)) {
            val tracking = cameraTracking(this)
            if (tracking == CameraTracking.UNKNOWN) {
                if (cameraChecks >= 10) {
                    cameraPending = false
                    refreshStartupChecks()
                    return
                }
                cameraChecks += 1
                cameraPending = true
                AppClock.postDelayed(arcoreOn, cameraDefaultRetry, 200)
                refreshStartupChecks()
                return
            }
            val on = tracking == CameraTracking.PRESENT
            if (arcoreOn.isChecked != on) {
                arcoreOn.setOnCheckedChangeListener(null)
                arcoreOn.isChecked = on
                wireArcore()
                app.hub?.setArcoreEnabled(on)
            }
        }
        cameraPending = false
        if (arcoreOn.isChecked) followCameraOn()
        if (::atApButton.isInitialized) refresh()
        refreshStartupChecks()
    }

    private fun followCameraOn() {
        if (!arcoreOn.isChecked) return
        if (granted(this, Manifest.permission.CAMERA)) {
            ensureAr()
        } else if (!pendingAr) {
            pendingAr = true
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
        }
    }

    private fun ensureAr() {
        if (QaBridge.qa) return
        if (!arcoreOn.isChecked) return
        val walker = arWalker ?: ArWalker(this, app.arGeneration) { fix ->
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
        levelBind = true
        levels.adapter = adapter
        val selectedIndex = if (selectId == null) 0 else {
            val at = levelIds.indexOf(selectId)
            if (at < 0) 0 else at + 1
        }
        levels.setSelection(selectedIndex)
        levelBind = false
        reloadVenueSpinner(selectId)
    }

    private fun refreshMarkChoices() {
        markChoices = heardForMark(app.recorder.latestScan)
        val labels = ArrayList<String>()
        labels += S("No BSSID")
        for (obs in markChoices) labels += markChoiceLabel(obs)
        markBind = true
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        markBssidPick.adapter = adapter
        val selected = markChoices.indexOfFirst { it.bssid == chosenMarkBssid }
        if (selected < 0) chosenMarkBssid = null
        markBssidPick.setSelection(if (selected < 0) 0 else selected + 1)
        markBind = false
    }

    private fun markChoiceLabel(obs: BssidObs): String {
        val name = if (obs.ssid.isNullOrEmpty()) S("No SSID") else obs.ssid
        return S("%1\$s, %2\$d dBm, %3\$s", name, obs.rssi, obs.bssid)
    }

    private fun refresh() {
        val unusedFixM = app.recorder.takeUnusedFixM()
        val shift = app.recorder.takeMapShift()
        if (unusedFixM != null) {
            notice = S("GPS fix %1$.0f m off; not used.", unusedFixM)
        } else if (shift != null) {
            notice = S(
                "Map adjusted: stretch %1\$s moved %2\$.1f m (now %3\$s)",
                shift.frame,
                shift.meters,
                shift.grade,
            )
        }
        maybeFreeze()
        val recording = app.recorder.openRunId != null
        val paused = recording && app.hub?.walkPaused == true
        val finished = !recording && app.shownRunId != null
        val busy = startingWalk || app.stoppingRecording
        startStop.isEnabled = !busy
        startStop.text = when {
            app.stoppingRecording -> S("Stopping…")
            startingWalk -> S("Starting…")
            recording -> S("Stop")
            finished -> S("Continue")
            else -> S("Start")
        }
        if (recording) {
            startStop.styleDanger()
        } else {
            startStop.stylePrimary()
        }
        pauseWalk.visibility = if (recording) View.VISIBLE else View.GONE
        pauseWalk.text = if (paused) S("Continue") else S("Pause")
        newWalk.visibility = if (finished) View.VISIBLE else View.GONE
        val notes = ArrayList<String>()
        notes += notice ?: when {
            paused -> S("Pause")
            recording -> S("Recording")
            walkPathUnavailable(
                arcoreOn.isChecked,
                cameraTracking(this),
                stepsOn.isChecked,
                stepCounterPresent(this),
            ) -> S("Neither camera tracking nor steps will produce a path.")
            else -> S("Not recording")
        }
        if (!mapError.isNullOrBlank()) notes += mapError!!
        notes += S("Scans: %1\$d", app.recorder.scanLines) +
            " " + S("Timeouts: %1\$d", app.recorder.scanTimeouts) +
            " " + S("Refusals: %1\$d", app.recorder.scanRefusals) +
            " " + S("Late ranges: %1\$d", app.recorder.lateRtt)
        if (!granted(this, Manifest.permission.ACCESS_FINE_LOCATION)) {
            notes += S("Fine location is denied, so scans cannot be recorded.")
        }
        if (bleListMissing()) notes += S("No Bluetooth list in this venue file")
        if (app.recorder.walkFull) notes += S("This walk file is full. Start a new walk.")
        if (app.hub?.ntripNeedsPosition == true) {
            notes += S("This correction stream needs a position, and none was sent.")
        }
        val planInfo = app.recorder.runInfo
        if (recording && planInfo?.channelPlan != null) {
            notes += S(
                "Channel plan: %1\$s. The phone still scanned its regulatory set.",
                channelPlanLabel(channelPlanOf(planInfo)),
            )
        }
        if (app.recorder.promptOpen) {
            notes += S("The air pressure changed. Pick the level you are on. You can pick the current level.")
        }
        statusNotes = notes
        refreshMarkChoices()
        atApButton.isEnabled = recording && !paused && !atApRunning
        if (::markScanQr.isInitialized) markScanQr.isEnabled = recording && !paused
        val listed = app.recorder.marks
        marks.text = if (listed.isEmpty()) {
            S("No marks")
        } else {
            listed.mapIndexed { index, mark ->
                val prefix = when (mark.source) {
                    "nfc" -> "[NFC] "
                    "qr" -> "[QR] "
                    else -> ""
                }
                val name = if (mark.label.isBlank()) S("Mark %1\$d", index + 1) else mark.label
                val titled = "$prefix$name"
                if (mark.bssid.isNullOrBlank()) titled else S("%1\$s (%2\$s)", titled, mark.bssid)
            }.joinToString("\n")
        }
        applyScreen()
        paintPosition()
        val lines = ArrayList<String>()
        if (positionNote.isNotBlank()) lines += positionNote
        lines += statusNotes
        val fullText = lines.filter { it.isNotBlank() }.joinToString("\n")
        lastStatusFullText = fullText
        status.text = fullText
        paintScanClock()
        refreshMap()
    }

    /** Red only when the latest position has no good source. Not a dialog or a toast. */
    private fun paintPosition() {
        val lost = app.recorder.openRunId != null && app.recorder.positionLost()
        val near = app.recorder.nearHint()
        if (lost) {
            recordingRoot.setBackgroundColor(Color.RED)
            positionNote = if (near != null) {
                S("You may be near %1\$s", near)
            } else {
                S("You have no position. Go back to a good position and continue.")
            }
        } else if (near != null) {
            recordingRoot.setBackgroundColor(Color.TRANSPARENT)
            positionNote = S("You may be near %1\$s", near)
        } else {
            recordingRoot.setBackgroundColor(Color.TRANSPARENT)
            positionNote = ""
        }
    }

    private fun bindMap(saved: Bundle?) {
        mapView = findViewById(R.id.level_map)
        mapView.gesture = LevelMapView.Gesture.PAN
        mapLevel = findViewById(R.id.map_level)
        mapLegend = findViewById(R.id.map_legend)
        mapDetail = findViewById(R.id.map_detail)
        followButton = findViewById(R.id.follow_map)
        followButton.styleMapFloating()
        hiddenList = findViewById(R.id.hidden_list)
        thresholdGreen = findViewById(R.id.threshold_green)
        thresholdYellow = findViewById(R.id.threshold_yellow)
        thresholdOrange = findViewById(R.id.threshold_orange)
        thresholdGreen.styleInputBox()
        thresholdYellow.styleInputBox()
        thresholdOrange.styleInputBox()
        findViewById<TextView>(R.id.thresholds_caption).text = S("Thresholds")
        findViewById<TextView>(R.id.hidden_caption).text = S("Hidden")
        val hideSsid = findViewById<EditText>(R.id.hide_ssid)
        hideSsid.hint = S("SSID")
        hideSsid.styleInputBox()
        findViewById<Button>(R.id.hide_ssid_button).apply {
            text = S("Hide SSID")
            styleTonal()
            setOnClickListener {
                WalkSettings.hideSsid(this@RecordingActivity, hideSsid.text?.toString().orEmpty())
                hideSsid.setText("")
                refreshHidden()
                refreshMap()
            }
        }
        val hideBssid = findViewById<EditText>(R.id.hide_bssid)
        hideBssid.hint = S("BSSID")
        hideBssid.styleInputBox()
        findViewById<Button>(R.id.hide_bssid_button).apply {
            text = S("Hide BSSID")
            styleTonal()
            setOnClickListener {
                WalkSettings.hideBssid(this@RecordingActivity, hideBssid.text?.toString().orEmpty())
                hideBssid.setText("")
                refreshHidden()
                refreshMap()
            }
        }
        if (saved != null) following = saved.getBoolean("follow", true)
        atApButton = findViewById(R.id.at_ap)
        atApButton.text = S("I am at an AP")
        atApButton.styleTonal()
        atApButton.setOnClickListener { atAp() }
        atApCard = findViewById(R.id.at_ap_card)
        atApFound = findViewById(R.id.at_ap_found)
        atApConfirm = findViewById(R.id.at_ap_confirm)
        atApReject = findViewById(R.id.at_ap_reject)
        atApLeave = findViewById(R.id.at_ap_leave)
        atApOthers = findViewById(R.id.at_ap_others)
        atApConfirm.text = S("Confirm")
        atApConfirm.stylePrimary()
        atApReject.text = S("Reject")
        atApReject.styleTonal()
        atApLeave.text = S("Leave")
        atApLeave.styleTonal()
        findViewById<TextView>(R.id.lldp_note).text = if (lldpNeighborOnSdk()) {
            ""
        } else {
            S("LLDP is not available on this Android version.")
        }
        findViewById<Button>(R.id.fit_map).apply {
            text = S("Fit")
            styleMapFloating()
            setOnClickListener {
                following = false
                followButton.text = S("Follow")
                mapWait?.let { wait -> AppClock.removeCallbacks(mapView, wait) }
                mapWait = null
                nextMapDrawAt = 0L
                mapView.fit()
                refreshMap()
            }
        }
        followButton.setOnClickListener {
            following = true
            followButton.text = S("Following")
            mapWait?.let { wait -> AppClock.removeCallbacks(mapView, wait) }
            mapWait = null
            nextMapDrawAt = 0L
            mapView.resumeFollow()
            refreshMap()
        }
        val saveThresholdsAction = { saveThresholds() }
        thresholdGreen.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) saveThresholdsAction() }
        thresholdGreen.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { saveThresholdsAction(); true } else false
        }
        thresholdYellow.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) saveThresholdsAction() }
        thresholdYellow.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { saveThresholdsAction(); true } else false
        }
        thresholdOrange.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) saveThresholdsAction() }
        thresholdOrange.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { saveThresholdsAction(); true } else false
        }
        findViewById<CheckBox>(R.id.contention_tint).apply {
            text = S("Contention warning")
            isChecked = walkFilter.contention
            setOnCheckedChangeListener { _, checked ->
                WalkSettings.setLiveContentionTint(this@RecordingActivity, checked)
                walkFilter = walkFilter.copy(contention = checked)
                if (app.recorder.openRunId == null && app.shownRunId != null) {
                    frozenDrawing = null
                    refresh()
                } else {
                    refreshMap()
                }
            }
        }
        findViewById<CheckBox>(R.id.hide_on_map).apply {
            text = S("Hide radios on the map")
            isChecked = WalkSettings.hideOnMap(this@RecordingActivity)
            setOnCheckedChangeListener { _, checked ->
                WalkSettings.setHideOnMap(this@RecordingActivity, checked)
                redrawLiveMap()
            }
        }
        coverageBar = findViewById(R.id.coverage_bar)
        gpsIcon = findViewById(R.id.source_gps_icon)
        gpsText = findViewById(R.id.source_gps)
        arIcon = findViewById(R.id.source_ar_icon)
        arText = findViewById(R.id.source_ar)
        stepIcon = findViewById(R.id.source_steps_icon)
        stepText = findViewById(R.id.source_steps)
        calcIcon = findViewById(R.id.source_calc_icon)
        calcText = findViewById(R.id.source_calc)
        groupCalc = findViewById(R.id.source_group_calc)
        groupGps = findViewById(R.id.source_group_gps)
        markGps = findViewById(R.id.source_gps_mark)
        wGps = findViewById(R.id.source_gps_w)
        corrGps = findViewById(R.id.source_gps_corr)
        groupAr = findViewById(R.id.source_group_ar)
        markAr = findViewById(R.id.source_ar_mark)
        groupSteps = findViewById(R.id.source_group_steps)
        markSteps = findViewById(R.id.source_steps_mark)
        scanClockProgress = findViewById(R.id.scan_clock_progress)

        groupGps.setOnClickListener {
            val hub = app.hub
            val gpsFix = hub?.snapshot()?.gps
            val waas = if (hub != null) {
                hub.waasState()
            } else {
                waasStateOf(granted(this, Manifest.permission.ACCESS_FINE_LOCATION), WalkSettings.gpsOn(this), false, emptyMap())
            }
            val acc = gpsFix?.accuracyM
            val limit = app.recorder.gpsAnchorLimit()
            val updating = hub?.snapshot()?.gpsUpdating != false
            val reason = gpsSourceReason(
                waasState = waas,
                gpsPresent = gpsFix != null,
                gpsUpdating = updating,
                gpsAccuracyM = acc,
                gpsLimitM = limit,
            )
            AlertDialog.Builder(this)
                .setMessage(reason)
                .setPositiveButton(S("OK"), null)
                .show()
        }

        groupAr.setOnClickListener {
            val snap = app.hub?.snapshot()
            val ar = snap?.arcore
            val place = if (ar != null) app.recorder.arPlacement(ar.generation) else null
            val limit = app.recorder.placeSettings().fitWeakM
            val placed = if (ar != null) app.recorder.placementAccuracyM(ar.generation) else Double.NaN
            val acc = if (placed.isFinite()) placed else null
            val reason = arSourceReason(
                arOn = WalkSettings.arcoreOn(this),
                arPresent = ar != null,
                arUpdating = snap?.arcoreUpdating != false,
                arTracking = ar?.tracking == "TRACKING",
                arCompassRejected = place?.compassRejected == true,
                arFitUnstable = arFitUnstable,
                arGrade = place?.grade,
                arAccuracyM = acc,
                arLimitM = limit,
            )
            AlertDialog.Builder(this)
                .setMessage(reason)
                .setPositiveButton(S("OK"), null)
                .show()
        }

        groupSteps.setOnClickListener {
            val snap = app.hub?.snapshot()
            val steps = snap?.steps
            val drift = if (steps != null) app.recorder.liveDriftM() else Double.NaN
            val reason = stepsSourceReason(
                stepsOn = WalkSettings.stepsOn(this),
                stepsPresent = steps != null,
                stepsUpdating = snap?.stepsUpdating != false,
                stepDriftM = if (steps != null && drift.isFinite()) drift else null,
                stepLimitM = app.recorder.stepDriftLimitM,
            )
            AlertDialog.Builder(this)
                .setMessage(reason)
                .setPositiveButton(S("OK"), null)
                .show()
        }

        groupCalc.setOnClickListener {
            val recording = app.recorder.openRunId != null
            val reason = calcSourceReason(recording, lastCalcState, lastCalcMeters)
            AlertDialog.Builder(this)
                .setMessage(reason)
                .setPositiveButton(S("OK"), null)
                .show()
        }
        writeThresholds(WalkSettings.thresholds(this), thresholdGreen, thresholdYellow, thresholdOrange)
        mapView.follow = following
        followButton.text = if (following) S("Following") else S("Follow")
        mapView.onSample = {
            mapDetail.visibility = View.VISIBLE
            mapDetail.text = formatSample(it, WalkSettings.hiddenSsids(this), WalkSettings.hiddenBssids(this))
        }
        mapView.onNavigated = {
            following = false
            followButton.text = S("Follow")
        }
        refreshHidden()
        updateLegend(WalkSettings.thresholds(this))
    }

    private fun refreshHidden() {
        fillHiddenList(this, hiddenList) {
            refreshHidden()
            refreshMap()
        }
    }

    private fun redrawLiveMap() {
        if (app.recorder.openRunId == null && app.shownRunId != null) {
            frozenDrawing = null
            refresh()
        } else {
            refreshMap()
        }
    }

    private fun openCriteria() {
        val lines = filterLines()
        showFilterSections(
            this,
            heardChoices(lines, emptySet(), emptySet()),
            filterSpan(),
            walkFilter,
            lines,
            WalkSettings.walkSpacingM(this),
            WalkSettings.hiddenSsids(this),
            WalkSettings.hiddenBssids(this),
            onHide = { redrawLiveMap() },
        ) { next ->
            walkFilter = next
            WalkSettings.setLiveContentionTint(this, next.contention)
            val box = findViewById<CheckBox>(R.id.contention_tint)
            if (box.isChecked != next.contention) box.isChecked = next.contention
            if (app.recorder.openRunId == null && app.shownRunId != null) frozenDrawing = null
            refresh()
        }
    }

    private fun refreshMap() {
        val pose = DoubleArray(16)
        val read = com.davidlang.walkformat.Engine.readPosition(pose)
        paintSourceRow(pose, read == 1)
        val readOk = read == 1 && pose[0] == 1.0
        val phoneX = if (readOk) pose[1] else 0.0
        val phoneY = if (readOk) pose[2] else 0.0
        val phoneFrame = if (readOk) livePoseFrame(pose[4], pose[5]) else null
        if (app.recorder.suppressTrail) return
        val runId = app.recorder.openRunId
        val levelId = app.recorder.levelId
        if (runId != null) {
            val window = app.recorder.batchWindowMs.coerceAtLeast(1L)
            val now = AppClock.monoMs()
            val levelChanged = shownLevel != levelId
            if (!levelChanged && now < nextMapDrawAt) {
                if (mapWait == null) {
                    val wait = Runnable {
                        mapWait = null
                        refreshMap()
                    }
                    mapWait = wait
                    AppClock.postDelayed(mapView, wait, nextMapDrawAt - now)
                }
                return
            }
            nextMapDrawAt = now + window
        } else {
            nextMapDrawAt = 0L
        }
        val gen = ++mapGen
        val thresholds = WalkSettings.thresholds(this)
        val tintOn = walkFilter.contention
        val floorDbm = WalkSettings.contentionFloor(this)
        val marginDb = WalkSettings.contentionMargin(this)
        val spacingM = WalkSettings.walkSpacingM(this)
        val (hiddenSsids, hiddenBssids) = WalkSettings.hiddenForDisplay(this)
        updateLegend(thresholds)
        if (tintOn && walkFilter.ssids.isNotEmpty()) {
            mapLegend.text = contentionLegend()
        }
        mapLevel.text = levelCaption(levelId)
        if (shownLevel != levelId) {
            val switched = shownLevel != null && levelId != null
            shownLevel = levelId
            if (switched) mapView.resetGesture()
        }
        if (runId == null || levelId == null) {
            showStoppedMap(thresholds)
            return
        }
        val activeRunId = app.recorder.activeRunId ?: runId
        val parsed = try {
            app.recorder.drawSnapshot()
        } catch (error: Throwable) {
            app.recorder.noteDrawFailure(error)
            mapError = S("The map hit an error. Recording continues.")
            val fullText = listOf(mapError).plus(statusNotes).filter { !it.isNullOrBlank() }.joinToString("\n")
            lastStatusFullText = fullText
            status.text = fullText
            return
        }
        val index = app.recorder.liveIndex()
        io.execute {
            try {
                val drawQuery = walkFilter.toMapQuery(
                    hiddenSsids,
                    hiddenBssids,
                    timeSpan(parsed, levelId),
                    parsed,
                    spacingM,
                )
                val drawn = drawLevel(parsed, levelId, drawQuery, stored = index)
                val drawing = if (tintOn && drawQuery.ssids.isNotEmpty()) {
                    highlightContention(
                        drawn,
                        parsed,
                        floorDbm,
                        marginDb,
                        null,
                        drawQuery.hiddenSsids,
                        drawQuery.hiddenBssids,
                        drawQuery.ssids,
                    )
                } else {
                    drawn
                }
                val names = heardChoices(parsed, hiddenSsids, hiddenBssids)
                val marker = if (phoneFrame == null) {
                    null
                } else {
                    placedPhone(phoneX, phoneY, phoneFrame, activeRunId, levelId, index)
                }
                runOnUiThread {
                    if (gen != mapGen || isDestroyed) return@runOnUiThread
                    mapView.follow = following
                    mapView.compassHeading = compassScreenHeading(recordingCompassYaw(parsed, levelId, index))
                    mapView.show(drawing, thresholds, phone = marker)
                    updateChoices(names)
                }
            } catch (error: Throwable) {
                app.recorder.noteDrawFailure(error)
                runOnUiThread {
                    if (!isDestroyed) {
                    mapError = S("The map hit an error. Recording continues.")
                    val fullText = listOf(mapError).plus(statusNotes).filter { !it.isNullOrBlank() }.joinToString("\n")
                    lastStatusFullText = fullText
                    status.text = fullText
                }
                }
            }
        }
    }

    private fun continueWalk() {
        val run = app.shownRunId ?: return
        val fileName = app.shownFileName
        if (!QaBridge.qa && !granted(this, Manifest.permission.ACCESS_FINE_LOCATION)) {
            refresh()
            return
        }
        val resumed = try {
            app.recorder.resume(run, fileName)
        } catch (_: IllegalStateException) {
            false
        }
        if (!resumed) {
            if (app.recorder.fileMissing) notice = S("That file is missing.")
            refresh()
            return
        }
        frozenDrawing = null
        val restartAr = !QaBridge.qa && arcoreOn.isChecked && granted(this, Manifest.permission.CAMERA)
        if (restartAr) arWalker?.beginRestart()
        app.arGeneration.onSessionCreated()
        val hub = app.hub ?: SourceHub(applicationContext, app.recorder).also { app.hub = it }
        hub.onLine = onRecorded
        wireModule(hub)
        hub.start(currentSession())
        if (!QaBridge.qa) hub.deliverUsb(intent)
        if (restartAr) {
            arWalker?.restartSession(targetGeneration = app.arGeneration.value)
            ensureAr()
        }
        refresh()
        armScanClock()
        syncNfcReaderMode()
    }

    private fun currentSession(): SessionOptions {
        val id = app.recorder.levelId
        val (bleOnNow, bleAllow) = if (id == null) false to emptyList() else currentBle(id)
        val association = if (QaBridge.qa) {
            associationAtStart(QaBridge.hooks?.association() ?: Association(associated = false))
        } else {
            try {
                associationAtStart(sampleAssociation(this))
            } catch (_: Throwable) {
                associationAtStart(Association(associated = false))
            }
        }
        return SessionOptions(
            gps = gpsOn.isChecked,
            steps = stepsOn.isChecked,
            arcore = arcoreOn.isChecked,
            uwb = if (QaBridge.qa) QaBridge.hooks?.capabilities()?.uwb == true else uwbReady(this),
            scanTimeoutMs = WalkSettings.scanTimeoutMs(this),
            rttTimeoutMs = WalkSettings.rttTimeoutMs(this),
            pauseMs = WalkSettings.pauseMs(this),
            rttRetryMs = WalkSettings.rttRetryMs(this),
            uwbTimeoutMs = WalkSettings.uwbTimeoutMs(this),
            bleWindowMs = WalkSettings.bleWindowMs(this),
            bleExtended = if (QaBridge.qa) QaBridge.hooks?.capabilities()?.bleExtended else leExtendedAdvertising(this),
            association = association,
            bleRecord = bleOnNow,
            bleAllow = bleAllow,
        )
    }

    /** The file this session already holds. A missing name does not list the folder. */
    private fun heldWalkName(run: String): String? {
        val session = app.runs.sessionFileName
        if (!session.isNullOrEmpty() && run == app.runs.sessionRunId) return session
        val shown = app.shownFileName
        if (!shown.isNullOrEmpty() && run == app.shownRunId) return shown
        return null
    }

    /** The walk just stopped is already in memory. A different file still reads from disk. */
    private fun linesAfterStop(run: String): List<RecordedLine>? {
        app.recorder.heldLines(run)?.let { return it }
        return readHeldWalk(run)
    }

    private fun readHeldWalk(run: String): List<RecordedLine>? {
        val name = heldWalkName(run) ?: return null
        if (!app.runs.existsName(name)) return null
        return app.runs.readNamed(name)
    }

    private fun maybeFreeze() {
        if (app.recorder.openRunId != null) return
        val run = app.shownRunId ?: return
        if (frozenDrawing != null) return
        frozenDrawing = drawFrozen(run)
    }

    private var frozenNorth: Double? = null

    private fun recordingNorthYaw(): Double? = frozenNorth

    private fun drawFrozen(run: String): LevelDrawing {
        frozenNorth = null
        val level = app.recorder.levelId ?: return LevelDrawing.EMPTY
        val lines = try {
            linesAfterStop(run) ?: return LevelDrawing.EMPTY
        } catch (_: Throwable) {
            return LevelDrawing.EMPTY
        }
        val (hiddenSsids, hiddenBssids) = WalkSettings.hiddenForDisplay(this)
        val query = walkFilter.toMapQuery(
            hiddenSsids,
            hiddenBssids,
            timeSpan(lines, level),
            lines,
            WalkSettings.walkSpacingM(this),
        )
        val drawn = try {
            drawLevel(lines, level, query)
        } catch (_: Throwable) {
            return LevelDrawing.EMPTY
        }
        frozenNorth = recordingCompassYaw(lines, level, placementIndexOf(lines))
        val tint = walkFilter.contention && query.ssids.isNotEmpty()
        return if (!tint) {
            drawn
        } else {
            highlightContention(
                drawn,
                lines,
                WalkSettings.contentionFloor(this),
                WalkSettings.contentionMargin(this),
                null,
                query.hiddenSsids,
                query.hiddenBssids,
                query.ssids,
            )
        }
    }

    private fun showStoppedMap(thresholds: RssiThresholds) {
        mapView.follow = following
        val frozen = frozenDrawing
        updateLegend(thresholds)
        mapLevel.text = levelCaption(app.recorder.levelId)
        if (frozen != null && app.shownRunId != null) {
            if (walkFilter.contention && walkFilter.ssids.isNotEmpty()) {
                mapLegend.text = contentionLegend()
            }
            mapView.compassHeading = compassScreenHeading(recordingNorthYaw())
            mapView.show(frozen, thresholds, phone = null)
            return
        }
        mapView.compassHeading = null
        mapView.show(LevelDrawing.EMPTY, thresholds, phone = null)
    }

    private fun paintSourceRow(pose: DoubleArray, hasPose: Boolean) {
        val recording = app.recorder.openRunId != null
        paintCalcSource(recording)
        if (!hasPose || !recording) {
            if (::markGps.isInitialized) markGps.visibility = View.INVISIBLE
            if (::markAr.isInitialized) markAr.visibility = View.INVISIBLE
            if (::markSteps.isInitialized) markSteps.visibility = View.INVISIBLE
            if (::wGps.isInitialized) wGps.visibility = View.GONE
            if (::corrGps.isInitialized) corrGps.visibility = View.GONE
            paintSource(gpsIcon, gpsText, Double.NaN, SourceState.OFF)
            paintSource(arIcon, arText, Double.NaN, SourceState.OFF)
            paintSource(stepIcon, stepText, Double.NaN, SourceState.OFF)
            return
        }
        val bits = pose[9].toInt()
        val hub = app.hub
        val waasState = if (hub != null) {
            hub.waasState()
        } else {
            val ord = pose[10].toInt()
            WaasState.values().getOrNull(ord) ?: WaasState.NO_STATUS
        }
        val w = waasBadge(waasState)
        if (::wGps.isInitialized) {
            if (w != null) {
                wGps.text = w.first
                wGps.setTextColor(w.second)
                wGps.visibility = View.VISIBLE
            } else {
                wGps.visibility = View.GONE
            }
        }
        val corr = hub?.correctionBadge()
        if (::corrGps.isInitialized) {
            if (!corr.isNullOrEmpty()) {
                corrGps.text = corr
                corrGps.visibility = View.VISIBLE
            } else {
                corrGps.visibility = View.GONE
            }
        }
        val markDriving = pose[4].toInt()
        if (::markGps.isInitialized) markGps.visibility = View.INVISIBLE
        if (::markAr.isInitialized) markAr.visibility = if (markDriving == 1) View.VISIBLE else View.INVISIBLE
        if (::markSteps.isInitialized) markSteps.visibility = if (markDriving == 2) View.VISIBLE else View.INVISIBLE

        val states = SourceState.values()
        val gpsState = states.getOrNull(pose[11].toInt()) ?: if (bits and SOURCE_BIT_GPS != 0) SourceState.OK else SourceState.BAD
        val arState = states.getOrNull(pose[12].toInt()) ?: if (bits and SOURCE_BIT_AR != 0) SourceState.OK else SourceState.BAD
        val stepState = states.getOrNull(pose[13].toInt()) ?: if (bits and SOURCE_BIT_STEPS != 0) SourceState.OK else SourceState.BAD
        paintSource(gpsIcon, gpsText, pose[6], gpsState)
        paintSource(arIcon, arText, pose[8], arState)
        paintSource(stepIcon, stepText, pose[7], stepState)

        val ar = hub?.snapshot()?.arcore
        if (ar != null) {
            val place = app.recorder.arPlacement(ar.generation)
            val yaw = place?.yawRad
            if (lastArGen != ar.generation) {
                lastArGen = ar.generation
                lastArYawRad = yaw
                arFitUnstable = false
            } else if (yaw != null && lastArYawRad != null) {
                var diff = Math.abs((yaw - lastArYawRad!!) % (2 * Math.PI))
                if (diff > Math.PI) diff = 2 * Math.PI - diff
                if (diff > Math.PI / 2.0) {
                    arFitUnstable = true
                }
                lastArYawRad = yaw
            } else if (yaw != null) {
                lastArYawRad = yaw
            }
        } else {
            lastArGen = null
            lastArYawRad = null
            arFitUnstable = false
        }
    }

    private fun paintCalcSource(recording: Boolean) {
        if (!::calcIcon.isInitialized || !::calcText.isInitialized) return
        if (!recording) {
            lastCalcState = SourceState.OFF
            lastCalcMeters = Double.NaN
            paintSource(calcIcon, calcText, Double.NaN, SourceState.OFF)
            return
        }
        val snap = app.recorder.triStatusSnapshot()
        val next = calcSourceState(recording, snap.state, lastCalcState, snap.calculating)
        if (!snap.calculating) {
            lastCalcState = next
            lastCalcMeters = if (next == SourceState.OK) snap.errHorizontalM else Double.NaN
        }
        paintSource(calcIcon, calcText, lastCalcMeters, lastCalcState)
    }

    private fun paintSource(icon: ImageView, text: TextView, meters: Double, state: SourceState) {
        val color = sourceStateColor(state)
        icon.setColorFilter(color)
        text.setTextColor(color)
        val badge = sourceStateBadge(state)
        text.text = sourceText(badge, meters)
    }

    private fun filterLines(): List<RecordedLine> {
        if (app.recorder.openRunId != null) {
            return try {
                app.recorder.drawSnapshot()
            } catch (_: Throwable) {
                emptyList()
            }
        }
        val run = app.shownRunId ?: return emptyList()
        return try {
            linesAfterStop(run) ?: emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun filterSpan(): Pair<Long, Long>? {
        val level = app.recorder.levelId ?: return null
        if (app.recorder.openRunId != null) {
            return try {
                timeSpan(app.recorder.drawSnapshot(), level)
            } catch (_: Throwable) {
                null
            }
        }
        val run = app.shownRunId ?: return null
        return try {
            val lines = linesAfterStop(run) ?: return null
            timeSpan(lines, level)
        } catch (_: Throwable) {
            null
        }
    }

    private fun updateChoices(next: HeardLists) {
        heard = next
    }

    private fun updateLegend(thresholds: RssiThresholds) {
        mapLegend.text = ""
        coverageBar.visibility = View.VISIBLE
    }

    private fun levelCaption(levelId: String?): String {
        if (levelId == null) return S("Level")
        val label = app.recorder.levels().firstOrNull { it.id == levelId }?.label
        val name = if (label.isNullOrBlank()) levelId else label
        return S("Level %1\$s", name)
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

    private fun bindWalkName() {
        val caption = findViewById<TextView>(R.id.walk_name_caption) ?: return
        val spinner = findViewById<Spinner>(R.id.walk_name) ?: return
        caption.text = S("Walk name")
        spinner.styleSpinnerBox()
        val presets = WalkNameFormat.PRESETS.map { WalkNameFormat.parse(it) }
        val labels = listOf(
            S("Venue, levels, date"),
            S("Venue, levels, date, device"),
            S("Date, venue, levels"),
            S("Levels, date"),
            S("Venue, date"),
            S("Device, venue, levels, date"),
        )
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinner.adapter = adapter
        val current = WalkSettings.walkNameFormat(this).encode()
        val index = presets.indexOfFirst { it.encode() == current }.let { if (it < 0) 0 else it }
        spinner.setSelection(index)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position in presets.indices) WalkSettings.setWalkNameFormat(this@RecordingActivity, presets[position])
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun bindTimeout(captionId: Int, spinnerId: Int, caption: String, choices: List<Long>, current: Long, save: (Long) -> Unit) {
        findViewById<TextView>(captionId).text = caption
        val spinner = findViewById<Spinner>(spinnerId)
        spinner.styleSpinnerBox()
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

    private fun refreshUwbCheckboxVisibility() {
        if (!::uwbOn.isInitialized) return
        val uwbHardware = packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_UWB)
        val uwbPerm = Build.VERSION.SDK_INT < 31 || granted(this, Manifest.permission.UWB_RANGING)
        uwbOn.visibility = if (uwbHardware && uwbPerm && Build.VERSION.SDK_INT >= 31) View.VISIBLE else View.GONE
    }

    private fun permissionDeniedNotice(permission: String): String? = when (permission) {
        Manifest.permission.NEARBY_WIFI_DEVICES -> startupRowText(StartupRowKind.NEARBY_WIFI)
        Manifest.permission.BLUETOOTH_SCAN -> startupRowText(StartupRowKind.BLUETOOTH_PERMISSION)
        Manifest.permission.ACTIVITY_RECOGNITION -> startupRowText(StartupRowKind.ACTIVITY_RECOGNITION)
        Manifest.permission.UWB_RANGING -> S("UWB ranging is not allowed.")
        Manifest.permission.BLUETOOTH_ADVERTISE -> S("Bluetooth advertising is not allowed.")
        Manifest.permission.POST_NOTIFICATIONS -> S("Notifications are not allowed.")
        else -> null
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

    internal fun showNamedPage(name: String?) {
        val prev = page
        val next = when (name) {
            "prepare" -> "prepare"
            "settings" -> "settings"
            else -> "walk"
        }
        if (prev == "prepare" && next != "prepare") {
            saveCountry(showWarning = true)
        }
        page = next
        findViewById<View>(R.id.page_walk).visibility = if (page == "walk") View.VISIBLE else View.GONE
        findViewById<View>(R.id.page_prepare).visibility = if (page == "prepare") View.VISIBLE else View.GONE
        findViewById<View>(R.id.page_settings).visibility = if (page == "settings") View.VISIBLE else View.GONE
        closeDrawer()
        highlightNavDrawer(page)
    }

    /** Start is already resumed, so the countdown cannot wait for the next onResume. */
    private fun armScanClock() {
        if (!::scanClock.isInitialized || isDestroyed) return
        AppClock.removeCallbacks(scanClock, scanClockTick)
        if (app.recorder.openRunId == null) {
            scanClock.text = ""
            if (::scanClockProgress.isInitialized) scanClockProgress.visibility = View.GONE
            return
        }
        paintScanClock()
        AppClock.postDelayed(scanClock, scanClockTick, 250)
    }

    private fun onScanClockTick() {
        if (isDestroyed || app.recorder.openRunId == null) {
            if (::scanClock.isInitialized) scanClock.text = ""
            if (::scanClockProgress.isInitialized) scanClockProgress.visibility = View.GONE
            return
        }
        paintScanClock()
        if (!isDestroyed && app.recorder.openRunId != null) AppClock.postDelayed(scanClock, scanClockTick, 250)
    }

    private fun paintScanClock() {
        if (!::scanClock.isInitialized) return
        val hub = app.hub
        if (app.recorder.openRunId == null || hub == null) {
            AppClock.removeCallbacks(scanClock, scanClockTick)
            scanClock.text = ""
            if (::scanClockProgress.isInitialized) scanClockProgress.visibility = View.GONE
            return
        }
        val now = AppClock.monoMs()
        val clock = hub.scanClock()
        scanClock.text = scanClockLabel(clock, now, paused = hub.walkPaused)
        if (::scanClockProgress.isInitialized) {
            if (clock.phase == ScanPhase.PAUSING && clock.pauseTotalMs > 0 && !hub.walkPaused) {
                val remaining = (clock.pauseEndsAt - now).coerceAtLeast(0L)
                val progress = ((clock.pauseTotalMs - remaining).toDouble() / clock.pauseTotalMs.toDouble() * 1000).toInt().coerceIn(0, 1000)
                scanClockProgress.progress = progress
                scanClockProgress.visibility = View.VISIBLE
            } else {
                scanClockProgress.visibility = View.GONE
            }
        }
    }

    private fun syncNfcReaderMode() {
        if (QaBridge.qa) return
        if (!packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_NFC)) return
        val adapter = try {
            NfcAdapter.getDefaultAdapter(this)
        } catch (_: Throwable) {
            null
        } ?: return
        val recording = app.recorder.openRunId != null
        val on = isResumedActivity && recording && WalkSettings.nfcLocationsOn(this) && adapter.isEnabled
        if (on) {
            if (!nfcReaderModeActive) {
                val flags = NfcAdapter.FLAG_READER_NFC_A or
                    NfcAdapter.FLAG_READER_NFC_B or
                    NfcAdapter.FLAG_READER_NFC_F or
                    NfcAdapter.FLAG_READER_NFC_V or
                    NfcAdapter.FLAG_READER_NFC_BARCODE
                try {
                    adapter.enableReaderMode(this, { tag -> handleNfcTag(tag) }, flags, null)
                    nfcReaderModeActive = true
                } catch (_: Throwable) {
                }
            }
        } else {
            if (nfcReaderModeActive) {
                try {
                    adapter.disableReaderMode(this)
                } catch (_: Throwable) {
                }
                nfcReaderModeActive = false
            }
        }
    }

    private fun handleNfcTag(tag: android.nfc.Tag) {
        val resolved = resolveNfcTag(tag)
        if (!nfcDebouncer.shouldAccept(resolved.uid, AppClock.monoMs())) return
        recordCaptured("nfc", resolved.label, resolved.uid)
        val venue = venueChoice().second
        val currentLevel = app.recorder.levelId
        val matched = matchVenueAnchor(venue, "nfc", resolved.label, resolved.uid)
        val matchedOnLevel = matched != null && isAnchorEligible(matched) && (matched.mapId.isEmpty() || matched.mapId == currentLevel)
        val anchorName = matched?.name?.takeIf { it.isNotBlank() } ?: matched?.id?.takeIf { it.isNotBlank() } ?: resolved.label
        runOnUiThread {
            if (!isDestroyed) {
                notice = if (matchedOnLevel) S("NFC anchor recorded: %1\$s", anchorName) else S("NFC mark recorded: %1\$s", resolved.label)
                refresh()
            }
        }
    }

    private fun startQrScan() {
        if (QaBridge.qa) return
        if (app.recorder.openRunId == null) return
        if (!granted(this, Manifest.permission.CAMERA)) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_QR_CAMERA)
            return
        }
        stopQrScan()
        markCard.visibility = View.GONE
        qrScanCard.visibility = View.VISIBLE
        qrScanning = true
        val worker = AppClock.singleThread()
        qrExecutor = worker
        if (arWalker?.isActive() == true) {
            arWalker?.setQrFrameListener { luma, w, h ->
                processQrFrame(luma, w, h)
            }
        } else {
            val fallback = QrCameraFallback(this) { luma, w, h ->
                processQrFrame(luma, w, h)
            }
            qrFallback = fallback
            fallback.start()
        }
    }

    private fun stopQrScan() {
        qrScanning = false
        arWalker?.setQrFrameListener(null)
        qrFallback?.close()
        qrFallback = null
        qrExecutor?.shutdown()
        qrExecutor = null
        if (::qrPreview.isInitialized) qrPreview.setImageDrawable(null)
        if (::qrScanCard.isInitialized) qrScanCard.visibility = View.GONE
    }

    private fun processQrFrame(luma: ByteArray, width: Int, height: Int) {
        if (!qrScanning) return
        val worker = qrExecutor ?: return
        worker.execute {
            if (!qrScanning) return@execute
            val text = decodeQrLuminance(luma, width, height)
            if (text != null) {
                onQrDecoded(text)
            } else {
                val bmp = previewBitmap(luma, width, height, 90)
                runOnUiThread {
                    if (qrScanning && !isDestroyed) {
                        qrPreview.setImageBitmap(bmp)
                    }
                }
            }
        }
    }

    private fun onQrDecoded(rawText: String) {
        runOnUiThread {
            if (!qrScanning || isDestroyed) return@runOnUiThread
            stopQrScan()
            recordCaptured("qr", rawText, null)
            val venue = venueChoice().second
            val currentLevel = app.recorder.levelId
            val matched = matchVenueAnchor(venue, "qr", rawText, null)
            val matchedOnLevel = matched != null && isAnchorEligible(matched) && (matched.mapId.isEmpty() || matched.mapId == currentLevel)
            val anchorName = matched?.name?.takeIf { it.isNotBlank() } ?: matched?.id?.takeIf { it.isNotBlank() } ?: rawText
            notice = if (matchedOnLevel) S("QR anchor recorded: %1\$s", anchorName) else S("QR mark recorded: %1\$s", rawText)
            refresh()
        }
    }

    private fun saveCountry(showWarning: Boolean) {
        if (!::planCountry.isInitialized) return
        val text = planCountry.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) {
            WalkSettings.setChannelPlanCountry(this, "")
            showChannelGroups()
            return
        }
        if (regdbRules(text) != null) {
            val code = text.uppercase(java.util.Locale.US)
            WalkSettings.setChannelPlanCountry(this, code)
            if (planCountry.text?.toString() != code) {
                planCountry.setText(code)
            }
            showChannelGroups()
        } else {
            val prev = WalkSettings.channelPlanCountry(this)
            planCountry.setText(prev)
            if (showWarning) {
                notice = S("Unknown country code")
                refresh()
            }
        }
    }

    private fun saveContention() {
        if (!::floorEdit.isInitialized || !::marginEdit.isInitialized) return
        val floor = floorEdit.text?.toString()?.trim()?.toIntOrNull()
        val margin = marginEdit.text?.toString()?.trim()?.toIntOrNull()
        if (floor == null || margin == null) {
            floorEdit.setText(WalkSettings.contentionFloor(this).toString())
            marginEdit.setText(WalkSettings.contentionMargin(this).toString())
            return
        }
        WalkSettings.setContention(this, floor, margin)
        refreshMap()
    }

    private fun saveThresholds() {
        if (!::thresholdGreen.isInitialized || !::thresholdYellow.isInitialized || !::thresholdOrange.isInitialized) return
        val next = readThresholds(thresholdGreen, thresholdYellow, thresholdOrange)
        if (next == null) {
            writeThresholds(WalkSettings.thresholds(this), thresholdGreen, thresholdYellow, thresholdOrange)
            return
        }
        WalkSettings.setThresholds(this, next)
        refreshMap()
    }

    internal fun requestExit() {
        if (app.recorder.openRunId != null) {
            AlertDialog.Builder(this)
                .setMessage(S("End the walk and leave?"))
                .setPositiveButton(S("Yes")) { _: DialogInterface, _: Int ->
                    app.endRecording()
                    finishAndRemoveTask()
                }
                .setNegativeButton(S("No"), null)
                .show()
        } else {
            finishAndRemoveTask()
        }
    }

    private fun reapplyStaticStrings() {
        title = S("Wi-Fi Mapper")
        findViewById<TextView>(R.id.level_caption)?.text = S("Level")
        findViewById<TextView>(R.id.venue_caption)?.text = S("Venue file")
        findViewById<TextView>(R.id.marks_caption)?.text = S("Marks")
        if (::levelLabel.isInitialized) levelLabel.hint = S("Label")
        if (::markLabel.isInitialized) markLabel.hint = S("Label")
        findViewById<Button>(R.id.use_level)?.text = S("Use this level")
        if (::newWalk.isInitialized) newWalk.text = S("New walk")
        findViewById<Button>(R.id.mark)?.text = S("Mark")
        findViewById<Button>(R.id.mark_save)?.text = S("Save mark")
        if (::markScanQr.isInitialized) markScanQr.text = S("Scan QR")
        if (::qrScanCaption.isInitialized) qrScanCaption.text = S("Scanning QR code...")
        if (::qrCancel.isInitialized) qrCancel.text = S("Cancel")
        findViewById<Button>(R.id.blank)?.text = S("Blank the screen")
        findViewById<Button>(R.id.criteria)?.contentDescription = S("Filter")
        if (::gpsOn.isInitialized) gpsOn.text = S("GPS")
        if (::bleOn.isInitialized) bleOn.text = S("Record Bluetooth devices we hear")
        if (::stepsOn.isInitialized) stepsOn.text = S("Steps")
        if (::arcoreOn.isInitialized) arcoreOn.text = S("Camera tracking")
        findViewById<CheckBox>(R.id.uwb_on)?.text = S("UWB ranging")
        findViewById<CheckBox>(R.id.send_position)?.text = S("Send approximate position to the correction service")
        findViewById<TextView>(R.id.arcore_notice)?.text = S("This application runs on Google Play Services for AR (ARCore), which is provided by Google and governed by the Google Privacy Policy")
        findViewById<CheckBox>(R.id.record_attempts)?.text = S("Record scan attempts")
        findViewById<TextView>(R.id.channel_plan_caption)?.text = S("Channel plan")
        if (::planCountry.isInitialized) planCountry.hint = S("Country")
        findViewById<CheckBox>(R.id.channel_plan_dfs)?.text = S("DFS")
        findViewById<CheckBox>(R.id.channel_plan_nonstandard)?.text = S("Non-standard channels")
        if (::nfcLocations.isInitialized) nfcLocations.text = S("Support NFC tag locations")
        findViewById<TextView>(R.id.contention_floor_caption)?.text = S("Contention floor")
        findViewById<TextView>(R.id.contention_margin_caption)?.text = S("Contention margin")
        findViewById<Button>(R.id.open_dgps)?.text = S("DGPS/NTRIP")
        showBuiltInUwb()
        findViewById<TextView>(R.id.startup_title)?.text = S("Some checks failed.")
        findViewById<Button>(R.id.startup_continue)?.text = S("Continue")
        findViewById<CheckBox>(R.id.contention_tint)?.text = S("Contention warning")
        findViewById<CheckBox>(R.id.hide_on_map)?.text = S("Hide radios on the map")
        wireDrawer()
    }

    companion object {
        const val EXTRA_PAGE = "page"
        private const val REQ_PERMISSIONS = 1
        private const val REQ_CAMERA = 4
        private const val REQ_QR_CAMERA = 5
    }
}

/** Dropdown taps call setSelection. An unchanged position does not notify, so the first row could not be chosen. */
class SameRowSpinner @JvmOverloads constructor(
    context: android.content.Context,
    attrs: AttributeSet? = null,
) : Spinner(context, attrs) {
    var sameRowPick: Boolean = false

    override fun setSelection(position: Int) {
        val same = position == selectedItemPosition
        super.setSelection(position)
        if (same && position >= 0) {
            sameRowPick = true
            onItemSelectedListener?.onItemSelected(this, selectedView, position, selectedItemId)
            sameRowPick = false
        }
    }
}
