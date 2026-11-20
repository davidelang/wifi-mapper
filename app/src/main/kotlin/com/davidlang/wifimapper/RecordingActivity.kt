package com.davidlang.wifimapper

import android.Manifest
import android.app.Activity
import android.graphics.Color
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.Settings
import android.net.wifi.WifiManager
import android.text.Editable
import android.text.TextWatcher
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
import android.util.AttributeSet
import androidx.core.content.FileProvider
import com.google.ar.core.ArCoreApk
import com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException
import java.io.File
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RecordingActivity : Activity() {
    private lateinit var app: WifiMapperApp
    private lateinit var status: TextView
    private lateinit var positionWarning: TextView
    private lateinit var recordingRoot: View
    private lateinit var counts: TextView
    private lateinit var permissionNote: TextView
    private lateinit var prompt: TextView
    private lateinit var levels: Spinner
    private lateinit var venuePick: Spinner
    private lateinit var levelLabel: EditText
    private lateinit var markLabel: EditText
    private lateinit var markBssidPick: Spinner
    private lateinit var marks: TextView
    private lateinit var walks: LinearLayout
    private lateinit var blankCover: View
    private lateinit var gpsOn: CheckBox
    private lateinit var bleOn: CheckBox
    private lateinit var stepsOn: CheckBox
    private lateinit var arcoreOn: CheckBox
    private var levelBind = false
    private var venueBind = false
    private var venueRows: List<VenueRow> = listOf(VenueRow.None)
    private var venueShownLevel: String? = null
    private var bleBind = false
    private var levelIds: List<String> = emptyList()
    private var arWalker: ArWalker? = null
    private var notice: String? = null
    private var pendingStart = false
    private var pendingAr = false
    private var cameraChecks = 0
    private val cameraDefaultRetry = Runnable { settleCameraDefault() }
    private var blanked = false
    private var walkItems: List<WalkItem> = emptyList()
    private val selected = HashSet<String>()
    private var listGen = 0
    private var mapGen = 0
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var mapView: LevelMapView
    private lateinit var mapLevel: TextView
    private lateinit var mapLegend: TextView
    private lateinit var mapDetail: TextView
    private lateinit var showMode: Spinner
    private lateinit var showPick: Spinner
    private lateinit var showSsid: EditText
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
    private var heard = HeardLists(emptyList(), emptyList())
    private var choiceKey = ""
    private var choiceMode = -1
    private var showBind = false
    private var showPickFromUser = false
    private var selectedBssid: String? = null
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
        applySystemBarInsets()
        title = S("Wi-Fi Mapper")
        status = findViewById(R.id.status)
        positionWarning = findViewById(R.id.position_warning)
        recordingRoot = findViewById(R.id.recording_root)
        counts = findViewById(R.id.counts)
        permissionNote = findViewById(R.id.permission_note)
        prompt = findViewById(R.id.prompt)
        levels = findViewById(R.id.levels)
        venuePick = findViewById(R.id.venue_files)
        levelLabel = findViewById(R.id.level_label)
        markLabel = findViewById(R.id.mark_label)
        markBssidPick = findViewById(R.id.mark_bssid)
        marks = findViewById(R.id.marks)
        markBssidPick.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (markBind) return
                chosenMarkBssid = markChoices.getOrNull(position - 1)?.bssid
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        walks = findViewById(R.id.walks)
        blankCover = findViewById(R.id.blank_cover)
        findViewById<TextView>(R.id.level_caption).text = S("Level")
        findViewById<TextView>(R.id.venue_caption).text = S("Venue file")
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
        bleOn = findViewById(R.id.ble_on)
        stepsOn = findViewById(R.id.steps_on)
        arcoreOn = findViewById(R.id.arcore_on)
        gpsOn.text = S("GPS")
        bleOn.text = S("Record Bluetooth devices we hear")
        stepsOn.text = S("Steps")
        arcoreOn.text = S("Camera tracking")
        val uwbOn = findViewById<CheckBox>(R.id.uwb_on)
        val sendPosition = findViewById<CheckBox>(R.id.send_position)
        val uwbHardware = packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_UWB)
        val uwbPerm = Build.VERSION.SDK_INT < 31 || granted(this, Manifest.permission.UWB_RANGING)
        uwbOn.text = S("UWB ranging")
        uwbOn.visibility = if (uwbHardware && uwbPerm && Build.VERSION.SDK_INT >= 31) View.VISIBLE else View.GONE
        uwbOn.isChecked = WalkSettings.uwbRanging(this)
        uwbOn.setOnCheckedChangeListener { _, checked -> WalkSettings.setUwbRanging(this, checked) }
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
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        val planCountry = findViewById<EditText>(R.id.channel_plan_country)
        planCountry.hint = S("Country")
        planCountry.setText(WalkSettings.channelPlanCountry(this))
        planCountry.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) WalkSettings.setChannelPlanCountry(this, planCountry.text?.toString().orEmpty())
        }
        val planDfs = findViewById<CheckBox>(R.id.channel_plan_dfs)
        planDfs.text = S("DFS")
        planDfs.isChecked = WalkSettings.channelPlanDfs(this)
        planDfs.setOnCheckedChangeListener { _, checked -> WalkSettings.setChannelPlanDfs(this, checked) }
        val planNonstandard = findViewById<CheckBox>(R.id.channel_plan_nonstandard)
        planNonstandard.text = S("Non-standard channels")
        planNonstandard.isChecked = WalkSettings.channelPlanNonstandard(this)
        planNonstandard.setOnCheckedChangeListener { _, checked -> WalkSettings.setChannelPlanNonstandard(this, checked) }
        gpsOn.isChecked = WalkSettings.gpsOn(this)
        stepsOn.isChecked = WalkSettings.stepsOn(this)
        arcoreOn.isChecked = WalkSettings.arcoreOn(this)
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
        bindTimeout(R.id.scan_timeout_caption, R.id.scan_timeout, S("Scan timeout"), WalkSettings.scanChoices(), WalkSettings.scanTimeoutMs(this)) {
            WalkSettings.setScanTimeoutMs(this, it)
        }
        bindTimeout(R.id.ble_window_caption, R.id.ble_window, S("Bluetooth batch"), WalkSettings.bleWindowChoices(), WalkSettings.bleWindowMs(this)) {
            WalkSettings.setBleWindowMs(this, it)
        }
        bindTimeout(R.id.rtt_timeout_caption, R.id.rtt_timeout, S("RTT timeout"), WalkSettings.rttChoices(), WalkSettings.rttTimeoutMs(this)) {
            WalkSettings.setRttTimeoutMs(this, it)
        }
        bindTimeout(R.id.pause_caption, R.id.pause, S("Pause"), WalkSettings.pauseChoices(), WalkSettings.pauseMs(this)) {
            WalkSettings.setPauseMs(this, it)
        }
        blankCover.setOnClickListener { setBlank(false) }
        bindMap(savedInstanceState)
        val throttle = findViewById<TextView>(R.id.throttle)
        val wifi = getSystemService(WifiManager::class.java)
        val showThrottle = Build.VERSION.SDK_INT >= 30 && throttleOn(wifi)
        throttle.text = throttleScreenText(Build.VERSION.SDK_INT, showThrottle)
        if (showThrottle) throttle.setOnClickListener { openDeveloperSettings() }
        findViewById<TextView>(R.id.startup_title).text = S("Some checks failed.")
        findViewById<Button>(R.id.startup_continue).apply {
            text = S("Continue")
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
        refresh()
        refreshWalks()
        if (savedInstanceState == null) takeShared(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("show_ssid", showSsid.text?.toString())
        outState.putInt("show_mode", showMode.selectedItemPosition)
        outState.putString("show_bssid", selectedBssid)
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
        arcoreOn.removeCallbacks(cameraDefaultRetry)
        cameraChecks = 0
        settleCameraDefault()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeShared(intent)
    }

    override fun onResume() {
        super.onResume()
        arWalker?.onHostResume()
        checksReady = true
        if (::venuePick.isInitialized) reloadVenueSpinner(selectedLevel(create = false))
        if (arInstallRequested) requestArcoreInstall()
        refreshStartupChecks()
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
        if (::arcoreOn.isInitialized) arcoreOn.removeCallbacks(cameraDefaultRetry)
        arWalker?.stop()
        io.shutdown()
        mapWait?.let { wait ->
            if (::mapView.isInitialized) mapView.removeCallbacks(wait)
        }
        if (atApRunning) answerAtAp(SourceHub.AtApAsk("leave"))
        if (app.ui === onRecorded) app.ui = null
        if (app.stopAr === stopThisAr) app.stopAr = null
        if (app.hub?.onLine === onRecorded) app.hub?.onLine = null
        if (app.recorder.onPlaced != null) app.recorder.onPlaced = null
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
                refresh()
            }
        }
    }

    private fun beginRecording() {
        notice = null
        if (!granted(this, Manifest.permission.ACCESS_FINE_LOCATION)) {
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
        val association = try {
            associationAtStart(sampleAssociation(this))
        } catch (_: Throwable) {
            associationAtStart(Association(associated = false))
        }
        val uwbHardware = packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_UWB)
        val uwbPerm = Build.VERSION.SDK_INT < 31 || granted(this, Manifest.permission.UWB_RANGING)
        val uwbAngles = uwbAngleSupport(this)
        val identity = readWifiIdentity(this)
        val sdkNow = Build.VERSION.SDK_INT
        val base = readCapabilities(this)
        val hub = app.hub ?: SourceHub(applicationContext, app.recorder).also { app.hub = it }
        val ntrip = WalkSettings.ntrip(this)
        val frozenPlan = freezeChannelPlan(
            this,
            WalkSettings.channelPlanMode(this),
            WalkSettings.channelPlanCountry(this),
            WalkSettings.channelPlanDfs(this),
            WalkSettings.channelPlanNonstandard(this),
        )
        val caps = base.copy(
            gnssMeasurements = hub.ensureGnss(),
            ntripHost = ntrip.host.takeIf { it.isNotBlank() },
            ntripMount = ntrip.mount.takeIf { it.isNotBlank() },
            ntripIntervalMs = ntrip.intervalMs,
            ntripMinIntervalMs = ntrip.minIntervalMs,
            versionName = versionNameOf(this),
            automaticTime = automaticTimeOn(this),
            scanTimeoutMs = WalkSettings.scanTimeoutMs(this),
            rttTimeoutMs = WalkSettings.rttTimeoutMs(this),
            pauseMs = WalkSettings.pauseMs(this),
            bleWindowMs = WalkSettings.bleWindowMs(this),
            bleExtended = leExtendedAdvertising(this),
            bleRecord = bleOnNow,
            bleAllow = if (bleOnNow) bleAllow else null,
            bleReason = bleNoListReason(bleOnNow, bleAllow),
            stepDriftM = WalkSettings.stepDriftM(this),
            moveNoticeM = WalkSettings.moveNoticeM(this),
            arcoreScaleMin = WalkSettings.arcoreScaleMin(this),
            arcoreScaleMax = WalkSettings.arcoreScaleMax(this),
            gpsPairFactor = WalkSettings.gpsPairFactor(this),
            directionDisagreeDeg = WalkSettings.directionDisagreeDeg(this),
            outlierSigma = WalkSettings.outlierSigma(this),
            venueMaxM = WalkSettings.venueMaxM(this),
            rttMaxStddevM = WalkSettings.rttMaxStddevM(this),
            rttMinSuccesses = WalkSettings.rttMinSuccesses(this),
            rttMaxM = WalkSettings.rttMaxM(this),
            fitStrongM = WalkSettings.fitStrongM(this),
            fitWeakM = WalkSettings.fitWeakM(this),
            residualSolidM = WalkSettings.residualSolidM(this),
            residualStrongM = WalkSettings.residualStrongM(this),
            residualWeakM = WalkSettings.residualWeakM(this),
            gpsResidualRms = WalkSettings.gpsResidualRms(this),
            stopCorrSource = WalkSettings.stopCorrSource(this),
            gpsCorrTimeS = WalkSettings.gpsCorrTimeS(this),
            stopCorrMinFixes = WalkSettings.stopCorrMinFixes(this),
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
            uwbMaxErrorM = WalkSettings.uwbMaxErrorM(this),
            uwbMinCount = WalkSettings.uwbMinCount(this),
            uwbOffAxisDeg = WalkSettings.uwbOffAxisDeg(this),
            uwbAngleWeight = WalkSettings.uwbAngleWeight(this),
            rssiMinAps = WalkSettings.rssiMinAps(this),
            rssiMinDbm = WalkSettings.rssiMinDbm(this),
            rssiAgreeDb = WalkSettings.rssiAgreeDb(this),
            fieldUtMin = WalkSettings.fieldUtMin(this),
            fieldUtMax = WalkSettings.fieldUtMax(this),
            wifiIface = identity.iface,
            wifiMac = identity.wifiMac,
            wifiMacSource = identity.wifiMacSource,
            wifiMacFactory = identity.wifiMacFactory,
            wifiMacUnavailable = identity.wifiMacUnavailable,
            dhcpHostname = association.dhcpHostname,
            dhcpHostnameUnavailable = association.dhcpHostnameUnavailable,
            netHostname = identity.netHostname,
            scanThrottle = if (sdkNow >= 30) throttleOn(getSystemService(WifiManager::class.java)) else null,
            checks = startupChecksOf(
                readStartupCheckInput(
                    this,
                    cameraOn = arcoreOn.isChecked,
                    cameraUnset = !WalkSettings.arcoreStored(this),
                    bluetoothRecordOn = bleOnNow,
                ),
            ),
            scanThrottleToggle = if (sdkNow >= 30) null else false,
            atApConfirm = WalkSettings.atApConfirm(this),
            atApSsidFilter = WalkSettings.atApSsidFilter(this),
            atApBands = WalkSettings.atApBands(this),
            rttAtApM = WalkSettings.rttAtApM(this),
            atApMoveM = WalkSettings.atApMoveM(this),
            lldpListen = WalkSettings.lldpListen(this),
            lldpTimeoutMs = WalkSettings.lldpTimeoutMs(this),
            venueId = if (choice.first.none) null else choice.first.id,
            venueName = if (choice.first.none) null else choice.first.name,
            venueSavedMs = if (choice.first.none) null else choice.first.savedMs,
            venueSource = if (choice.first.none) null else choice.first.source,
            venueNone = if (choice.first.none) true else null,
            gpsOff = if (gpsOn.isChecked) null else true,
            stepsOff = if (stepsOn.isChecked) null else true,
            arcoreOff = if (arcoreOn.isChecked) null else true,
            uwbRanging = if (uwbHardware && uwbPerm && Build.VERSION.SDK_INT >= 31 && WalkSettings.uwbRanging(this)) null else false,
            uwbAzimuth = uwbAngles?.first,
            uwbElevation = uwbAngles?.second,
        )
        try {
            app.recorder.start(
                id,
                caps,
                nowClocks(null),
                association,
                choice.second,
                WalkSettings.fsyncOn(this),
                WalkSettings.recordAttempts(this),
            )
        } catch (_: IllegalStateException) {
            notice = S("A run is already open.")
            refresh()
            return
        } catch (_: com.davidlang.walkformat.WalkFullException) {
            app.recorder.noteWalkFull()
            app.endRecording()
            refresh()
            return
        } catch (error: com.davidlang.walkformat.WalkEncodeException) {
            app.recorder.noteEncodeFailure(error.message)
            refresh()
            return
        }
        hub.onLine = onRecorded
        hub.start(
            SessionOptions(
                gps = gpsOn.isChecked,
                steps = stepsOn.isChecked,
                arcore = arcoreOn.isChecked,
                uwb = uwbHardware && uwbPerm && Build.VERSION.SDK_INT >= 31 && WalkSettings.uwbRanging(this),
                scanTimeoutMs = WalkSettings.scanTimeoutMs(this),
                rttTimeoutMs = WalkSettings.rttTimeoutMs(this),
                pauseMs = WalkSettings.pauseMs(this),
                bleWindowMs = caps.bleWindowMs ?: WalkConstants.BLE_WINDOW_MS,
                bleExtended = caps.bleExtended,
                association = association,
                bleRecord = bleOnNow,
                bleAllow = bleAllow,
            ),
        )
        if (arcoreOn.isChecked && granted(this, Manifest.permission.CAMERA)) ensureAr()
        if (association.associated) {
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
        app.recorder.chooseLevel(
            id,
            recording && app.recorder.promptOpen,
            clocks,
            levelLabel.text?.toString(),
            choice.second,
            choice.first,
        )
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
        runOnUiThread { showAtApCard(detail, others) }
        synchronized(atApLock) {
            while (atApAnswer == null) {
                try {
                    atApLock.wait()
                } catch (_: InterruptedException) {
                    return SourceHub.AtApAsk("leave")
                }
            }
            val answer = atApAnswer ?: SourceHub.AtApAsk("leave")
            atApAnswer = null
            return answer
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
                    val track = library.readTrack(chosen[0])
                    if (track == null) {
                        val name = shareName(chosen[0].label, zip = false)
                        val file = File(dir, name)
                        file.writeBytes(bytes)
                        file to "application/octet-stream"
                    } else {
                        val file = File(dir, "walk.zip")
                        ZipOutputStream(file.outputStream()).use { zip ->
                            val name = shareName(chosen[0].label, zip = false)
                            zip.putNextEntry(ZipEntry(name))
                            zip.write(bytes)
                            zip.closeEntry()
                            zip.putNextEntry(ZipEntry(name.removeSuffix(".wm") + ".track"))
                            zip.write(track)
                            zip.closeEntry()
                        }
                        file to "application/zip"
                    }
                } else {
                    val file = File(dir, "walks.zip")
                    ZipOutputStream(file.outputStream()).use { zip ->
                        val used = HashSet<String>()
                        for (item in chosen) {
                            val bytes = library.readBytes(item) ?: continue
                            var name = shareName(item.label, zip = false)
                            var n = 2
                            while (!used.add(name)) {
                                name = shareName(item.label, zip = false).removeSuffix(".wm") + "-$n.wm"
                                n += 1
                            }
                            zip.putNextEntry(ZipEntry(name))
                            zip.write(bytes)
                            zip.closeEntry()
                            val track = library.readTrack(item)
                            if (track != null) {
                                zip.putNextEntry(ZipEntry(name.removeSuffix(".wm") + ".track"))
                                zip.write(track)
                                zip.closeEntry()
                            }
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
                    val row = LinearLayout(this)
                    row.orientation = LinearLayout.HORIZONTAL
                    val box = CheckBox(this)
                    box.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    box.text = item.label
                    box.isChecked = item.key in selected
                    box.setOnCheckedChangeListener { _, checked ->
                        if (checked) selected.add(item.key) else selected.remove(item.key)
                    }
                    val open = Button(this)
                    open.text = S("Open")
                    open.setOnClickListener { openWalk(item) }
                    row.addView(box)
                    row.addView(open)
                    walks.addView(row)
                }
            }
        }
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

    private fun venueDir(): File = File(filesDir, "venue")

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

    private fun refreshStartupChecks() {
        if (isDestroyed || !checksReady) return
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
            StartupRowKind.THROTTLE -> openDeveloperSettings()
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
                arcoreOn.postDelayed(cameraDefaultRetry, 200)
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
        val recording = app.recorder.openRunId != null
        status.text = notice ?: when {
            recording -> S("Recording")
            walkPathUnavailable(
                arcoreOn.isChecked,
                cameraTracking(this),
                stepsOn.isChecked,
                stepCounterPresent(this),
            ) -> S("Neither camera tracking nor steps will produce a path.")
            else -> S("Not recording")
        }
        counts.text = S("Scans: %1\$d", app.recorder.scanLines) +
            "\n" + S("Timeouts: %1\$d", app.recorder.scanTimeouts) +
            "\n" + S("Refusals: %1\$d", app.recorder.scanRefusals) +
            "\n" + S("BSSID observations: %1\$d", app.recorder.observations) +
            "\n" + S("Distinct BSSIDs: %1\$d", app.recorder.distinctBssids)
        val notes = ArrayList<String>()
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
        permissionNote.text = notes.joinToString("\n")
        prompt.text = if (app.recorder.promptOpen) {
            S("The air pressure changed. Pick the level you are on. You can pick the current level.")
        } else {
            ""
        }
        refreshMarkChoices()
        atApButton.isEnabled = recording && !atApRunning
        val listed = app.recorder.marks
        marks.text = if (listed.isEmpty()) {
            S("No marks")
        } else {
            listed.mapIndexed { index, mark ->
                val name = if (mark.label.isBlank()) S("Mark %1\$d", index + 1) else mark.label
                if (mark.bssid.isNullOrBlank()) name else S("%1\$s (%2\$s)", name, mark.bssid)
            }.joinToString("\n")
        }
        applyScreen()
        paintPosition()
        refreshMap()
    }

    /** Red only when the latest position has no good source. Not a dialog or a toast. */
    private fun paintPosition() {
        val lost = app.recorder.openRunId != null && app.recorder.positionLost()
        val near = app.recorder.nearHint()
        if (lost) {
            recordingRoot.setBackgroundColor(Color.RED)
            positionWarning.visibility = View.VISIBLE
            positionWarning.text = if (near != null) {
                S("You may be near %1\$s", near)
            } else {
                S("You have no position. Go back to a good position and continue.")
            }
        } else if (near != null) {
            recordingRoot.setBackgroundColor(Color.TRANSPARENT)
            positionWarning.visibility = View.VISIBLE
            positionWarning.text = S("You may be near %1\$s", near)
        } else {
            recordingRoot.setBackgroundColor(Color.TRANSPARENT)
            positionWarning.visibility = View.GONE
            positionWarning.text = ""
        }
    }

    private fun bindMap(saved: Bundle?) {
        mapView = findViewById(R.id.level_map)
        mapLevel = findViewById(R.id.map_level)
        mapLegend = findViewById(R.id.map_legend)
        mapDetail = findViewById(R.id.map_detail)
        showMode = findViewById(R.id.show_mode)
        showPick = findViewById(R.id.show_pick)
        showSsid = findViewById(R.id.show_ssid)
        followButton = findViewById(R.id.follow_map)
        hiddenList = findViewById(R.id.hidden_list)
        thresholdGreen = findViewById(R.id.threshold_green)
        thresholdYellow = findViewById(R.id.threshold_yellow)
        thresholdOrange = findViewById(R.id.threshold_orange)
        findViewById<TextView>(R.id.thresholds_caption).text = S("Thresholds")
        findViewById<TextView>(R.id.hidden_caption).text = S("Hidden")
        showSsid.hint = S("SSID")
        if (saved != null) {
            following = saved.getBoolean("follow", true)
            selectedBssid = saved.getString("show_bssid")
            showSsid.setText(saved.getString("show_ssid").orEmpty())
        }
        val modeLabels = listOf(S("SSID"), S("BSSID"))
        val modeAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, modeLabels)
        modeAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        showBind = true
        showMode.adapter = modeAdapter
        showMode.setSelection(saved?.getInt("show_mode") ?: 0)
        showBind = false
        showMode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (showBind) return
                choiceKey = ""
                applyShowMode()
                updateChoices(heard)
                refreshMap()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        showPick.setOnTouchListener { _, _ ->
            showPickFromUser = true
            false
        }
        showPick.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                // A rebuilt adapter selects position 0 after showBind is cleared. That is not a pick.
                // A tap on the row that is already selected does not change position, so SameRowSpinner reports it.
                if (showBind) return
                val sameRow = (parent as? SameRowSpinner)?.sameRowPick == true
                if (!sameRow && !showPickFromUser) return
                showPickFromUser = false
                if (showMode.selectedItemPosition == 0) {
                    val name = heard.ssids.getOrNull(position) ?: return
                    if (showSsid.text?.toString() != name) showSsid.setText(name)
                } else {
                    selectedBssid = heard.radios.getOrNull(position)?.bssid
                    refreshMap()
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        showSsid.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (!showBind) refreshMap()
            }
        })
        atApButton = findViewById(R.id.at_ap)
        atApButton.text = S("I am at an AP")
        atApButton.setOnClickListener { atAp() }
        atApCard = findViewById(R.id.at_ap_card)
        atApFound = findViewById(R.id.at_ap_found)
        atApConfirm = findViewById(R.id.at_ap_confirm)
        atApReject = findViewById(R.id.at_ap_reject)
        atApLeave = findViewById(R.id.at_ap_leave)
        atApOthers = findViewById(R.id.at_ap_others)
        atApConfirm.text = S("Confirm")
        atApReject.text = S("Reject")
        atApLeave.text = S("Leave")
        findViewById<TextView>(R.id.lldp_note).text = if (lldpNeighborOnSdk()) {
            ""
        } else {
            S("LLDP is not available on this Android version.")
        }
        findViewById<Button>(R.id.fit_map).apply {
            text = S("Fit")
            setOnClickListener {
                following = false
                followButton.text = S("Follow")
                mapView.fit()
            }
        }
        followButton.setOnClickListener {
            following = true
            followButton.text = S("Following")
            mapView.follow = true
        }
        findViewById<Button>(R.id.hide_show).apply {
            text = S("Hide")
            setOnClickListener { hideCurrent() }
        }
        findViewById<Button>(R.id.apply_thresholds).apply {
            text = S("Use these thresholds")
            setOnClickListener {
                val next = readThresholds(thresholdGreen, thresholdYellow, thresholdOrange)
                if (next == null) {
                    writeThresholds(WalkSettings.thresholds(this@RecordingActivity), thresholdGreen, thresholdYellow, thresholdOrange)
                    return@setOnClickListener
                }
                WalkSettings.setThresholds(this@RecordingActivity, next)
                refreshMap()
            }
        }
        findViewById<CheckBox>(R.id.contention_tint).apply {
            text = S("Contention warning")
            isChecked = WalkSettings.liveContentionTint(this@RecordingActivity)
            setOnCheckedChangeListener { _, checked ->
                WalkSettings.setLiveContentionTint(this@RecordingActivity, checked)
                refreshMap()
            }
        }
        writeThresholds(WalkSettings.thresholds(this), thresholdGreen, thresholdYellow, thresholdOrange)
        mapView.follow = following
        followButton.text = if (following) S("Following") else S("Follow")
        mapView.onSample = { mapDetail.text = formatSample(it) }
        mapView.onNavigated = {
            following = false
            followButton.text = S("Follow")
        }
        applyShowMode()
        refreshHidden()
        updateLegend(WalkSettings.thresholds(this))
    }

    private fun refreshHidden() {
        fillHiddenList(this, hiddenList) {
            choiceKey = ""
            refreshHidden()
            refreshMap()
        }
    }

    private fun applyShowMode() {
        showSsid.visibility = if (showMode.selectedItemPosition == 0) View.VISIBLE else View.GONE
    }

    private fun hideCurrent() {
        if (showMode.selectedItemPosition == 0) {
            val name = showSsid.text?.toString()?.trim().orEmpty()
            if (name.isEmpty()) return
            WalkSettings.hideSsid(this, name)
            showBind = true
            showSsid.setText("")
            showBind = false
        } else {
            val bssid = selectedBssid ?: return
            WalkSettings.hideBssid(this, bssid)
            selectedBssid = null
        }
        choiceKey = ""
        refreshHidden()
        refreshMap()
    }

    private fun openWalk(item: WalkItem) {
        val intent = Intent(this, LevelMapActivity::class.java)
        intent.putExtra(LevelMapActivity.EXTRA_KEY, item.key)
        startActivity(intent)
    }

    private fun refreshMap() {
        val pose = DoubleArray(16)
        val readOk = com.davidlang.walkformat.Engine.readPosition(pose) == 1 && pose[0] == 1.0
        val phoneX = if (readOk) pose[1] else 0.0
        val phoneY = if (readOk) pose[2] else 0.0
        val phoneFrame = if (readOk) livePoseFrame(pose[4], pose[5]) else null
        if (app.recorder.suppressTrail) return
        val runId = app.recorder.openRunId
        val levelId = app.recorder.levelId
        if (runId != null) {
            val window = app.recorder.batchWindowMs.coerceAtLeast(1L)
            val now = SystemClock.elapsedRealtime()
            val levelChanged = shownLevel != levelId
            if (!levelChanged && now < nextMapDrawAt) {
                if (mapWait == null) {
                    val wait = Runnable {
                        mapWait = null
                        refreshMap()
                    }
                    mapWait = wait
                    mapView.postDelayed(wait, nextMapDrawAt - now)
                }
                return
            }
            nextMapDrawAt = now + window
        } else {
            nextMapDrawAt = 0L
        }
        val gen = ++mapGen
        val query = liveQuery()
        val thresholds = WalkSettings.thresholds(this)
        val tintOn = WalkSettings.liveContentionTint(this)
        val floorDbm = WalkSettings.contentionFloor(this)
        val marginDb = WalkSettings.contentionMargin(this)
        updateLegend(thresholds)
        if (tintOn && query.mode == ShowMode.SSID && !query.ssid.isNullOrEmpty()) {
            mapLegend.text = legendText(thresholds) + " " + contentionLegend()
        }
        mapLevel.text = levelCaption(levelId)
        if (shownLevel != levelId) {
            val switched = shownLevel != null && levelId != null
            shownLevel = levelId
            if (switched) mapView.resetGesture()
        }
        if (runId == null || levelId == null) {
            mapView.follow = following
            val here = if (phoneFrame == null) null else placedPhone(phoneX, phoneY, phoneFrame, "", "", null)
            mapView.show(LevelDrawing.EMPTY, thresholds, phone = here)
            updateChoices(HeardLists(emptyList(), emptyList()))
            return
        }
        val parsed = try {
            app.recorder.drawSnapshot()
        } catch (error: Throwable) {
            app.recorder.noteDrawFailure(error)
            positionWarning.text = S("The map hit an error. Recording continues.")
            return
        }
        val index = app.recorder.liveIndex()
        io.execute {
            try {
                val drawn = drawLevel(parsed, levelId, query, stored = index)
                val drawing = if (tintOn && query.mode == ShowMode.SSID && !query.ssid.isNullOrEmpty()) {
                    highlightContention(
                        drawn,
                        parsed,
                        floorDbm,
                        marginDb,
                        query.ssid,
                        query.hiddenSsids,
                        query.hiddenBssids,
                    )
                } else {
                    drawn
                }
                val names = heardChoices(parsed, query.hiddenSsids, query.hiddenBssids)
                val marker = if (phoneFrame == null) {
                    null
                } else {
                    placedPhone(phoneX, phoneY, phoneFrame, runId, levelId, index)
                }
                runOnUiThread {
                    if (gen != mapGen || isDestroyed) return@runOnUiThread
                    mapView.follow = following
                    mapView.show(drawing, thresholds, phone = marker)
                    updateChoices(names)
                }
            } catch (error: Throwable) {
                app.recorder.noteDrawFailure(error)
                runOnUiThread {
                    if (!isDestroyed) positionWarning.text = S("The map hit an error. Recording continues.")
                }
            }
        }
    }

    private fun liveQuery(): MapQuery {
        val hiddenSsids = WalkSettings.hiddenSsids(this)
        val hiddenBssids = WalkSettings.hiddenBssids(this)
        return if (showMode.selectedItemPosition == 0) {
            val ssid = showSsid.text?.toString()?.trim()?.ifEmpty { null }
            if (ssid == null) {
                MapQuery(mode = ShowMode.NONE, hiddenSsids = hiddenSsids, hiddenBssids = hiddenBssids)
            } else {
                MapQuery(mode = ShowMode.SSID, ssid = ssid, hiddenSsids = hiddenSsids, hiddenBssids = hiddenBssids)
            }
        } else {
            val bssid = selectedBssid
            if (bssid.isNullOrEmpty()) {
                MapQuery(mode = ShowMode.NONE, hiddenSsids = hiddenSsids, hiddenBssids = hiddenBssids)
            } else {
                MapQuery(mode = ShowMode.BSSID, bssid = bssid, hiddenSsids = hiddenSsids, hiddenBssids = hiddenBssids)
            }
        }
    }

    private fun updateChoices(next: HeardLists) {
        heard = next
        val mode = showMode.selectedItemPosition
        val key = next.ssids.joinToString("\u0000") + "\u0001" + next.radios.joinToString("\u0000") { it.bssid }
        if (key == choiceKey && mode == choiceMode) return
        choiceKey = key
        choiceMode = mode
        showPickFromUser = false
        showBind = true
        val labels = if (mode == 0) next.ssids else next.radios.map { radioLabel(it) }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        showPick.adapter = adapter
        var assigned = false
        if (mode == 0) {
            val current = showSsid.text?.toString().orEmpty()
            val keep = next.ssids.indexOf(current)
            if (keep >= 0) showPick.setSelection(keep)
        } else if (next.radios.isNotEmpty()) {
            val keep = next.radios.indexOfFirst { it.bssid.equals(selectedBssid, ignoreCase = true) }
            if (keep >= 0) {
                showPick.setSelection(keep)
            } else {
                showPick.setSelection(0)
                selectedBssid = next.radios[0].bssid
                assigned = true
            }
        }
        showBind = false
        applyShowMode()
        if (assigned) refreshMap()
    }

    private fun updateLegend(thresholds: RssiThresholds) {
        mapLegend.text = legendText(thresholds)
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
        return uri.lastPathSegment ?: "walk.wm"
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
        if (lower.endsWith(".wm") || lower.endsWith(".zip") || lower.endsWith(".track")) return cleaned
        return "$cleaned.wm"
    }

    companion object {
        private const val REQ_PERMISSIONS = 1
        private const val REQ_IMPORT = 3
        private const val REQ_CAMERA = 4
        private const val REQ_TREE = 5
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
