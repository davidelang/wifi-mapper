package com.davidlang.wifimapper

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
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
import java.text.DateFormat
import java.util.Date
import java.util.Locale

fun coverageLegend(): String {
    return S("Red at -80 dBm, then orange, yellow, and green, to cyan at -30 dBm.")
}

fun legendText(thresholds: RssiThresholds): String {
    return S("Green at %1\$d dBm and stronger.", thresholds.green) + " " +
        S("Yellow from %1\$d dBm.", thresholds.yellow) + " " +
        S("Orange from %1\$d dBm.", thresholds.orange) + " " +
        S("Red weaker than %1\$d dBm.", thresholds.orange)
}

fun venueRowLabel(row: VenueRow): String = when (row) {
    VenueRow.Ask -> S("Pick a venue file.")
    VenueRow.None -> S("None")
    is VenueRow.File -> {
        val whenText = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(row.doc.savedMs))
        S("%1\$s, %2\$s, %3\$s", row.doc.name, whenText, row.doc.source)
    }
}

fun unplacedVenueNote(radios: List<VenueRadio>): String {
    val macs = radios.filter { !it.placed }.map { it.bssid }
    if (macs.isEmpty()) return ""
    return S("Known and not placed: %1\$s", macs.joinToString(", "))
}

fun radioLabel(radio: HeardRadio): String {
    val ssid = radio.ssid ?: S("No SSID")
    val channel = radio.channel?.toString() ?: S("no channel")
    return S("%1\$s, channel %2\$s, %3\$s GHz, %4\$s", ssid, channel, radio.band, radio.bssid)
}

fun formatSample(
    sample: MapSample,
    hiddenSsids: Set<String> = emptySet(),
    hiddenBssids: Set<String> = emptySet(),
): String {
    val parts = ArrayList<String>()
    val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM).format(Date(sample.utcMs))
    parts += S("Time: %1\$s", time)
    parts += when (sample.frame) {
        PlaceFrame.CAMERA -> S("Placed by camera tracking")
        PlaceFrame.STEPS -> S("Placed by steps")
        PlaceFrame.GPS -> S("Placed by GPS")
        PlaceFrame.MAP -> S("Placed on the shared map")
    }
    val association = sample.association
    parts += when {
        association == null -> S("Association was not recorded.")
        !association.associated -> S("Not associated")
        association.ssidUnreadable == true -> S("Associated. The SSID could not be read.")
        association.bssid.isNullOrBlank() -> S("Associated to %1\$s", association.ssid ?: "")
        else -> S("Associated to %1\$s %2\$s", association.ssid ?: "", association.bssid)
    }
    if (sample.heard.isEmpty()) {
        parts += S("Nothing was heard there.")
    } else {
        for (ap in sample.heard) {
            parts += ""
            val hidden = sampleHidden(ap.ssid, ap.bssid, hiddenSsids, hiddenBssids)
            parts += if (ap.ssid.isNullOrEmpty()) {
                S("SSID was not reported")
            } else if (hidden) {
                S("SSID: %1\$s, hidden", ap.ssid)
            } else {
                S("SSID: %1\$s", ap.ssid)
            }
            parts += if (hidden) S("BSSID: %1\$s, hidden", ap.bssid) else S("BSSID: %1\$s", ap.bssid)
            parts += S("Band: %1\$s GHz", ap.band)
            parts += if (ap.channel == null) S("Channel was not reported") else S("Channel: %1\$d", ap.channel)
            parts += if (ap.width.isNullOrEmpty()) S("Width was not reported") else S("Width: %1\$s", ap.width)
            if (!ap.generation.isNullOrEmpty()) parts += S("Generation: %1\$s", ap.generation)
            parts += S("RSSI: %1\$d dBm", ap.rssi)
        }
    }
    if (
        sample.colorName == DIFF_NONE ||
        sample.colorName == DIFF_BETTER ||
        sample.colorName == DIFF_WORSE ||
        sample.colorName == DIFF_SAME
    ) {
        parts += if (sample.deltaDb == null) S("Not compared.") else S("Change: %1\$d dB", sample.deltaDb)
    }
    if (sample.contenders.isNotEmpty()) {
        parts += S("Contending radios")
        for (radio in sample.contenders) {
            val channel = radio.channel?.toString() ?: S("no channel")
            val name = if (radio.ssid.isNullOrEmpty()) S("SSID was not reported") else radio.ssid
            val hidden = sampleHidden(radio.ssid, radio.bssid, hiddenSsids, hiddenBssids)
            parts += if (hidden) {
                S("%1\$s, channel %2\$s, %3\$d dBm, %4\$s, hidden", name, channel, radio.rssi, radio.bssid)
            } else {
                S("%1\$s, channel %2\$s, %3\$d dBm, %4\$s", name, channel, radio.rssi, radio.bssid)
            }
        }
    }
    return parts.joinToString("\n")
}

private fun sampleHidden(ssid: String?, bssid: String, hiddenSsids: Set<String>, hiddenBssids: Set<String>): Boolean {
    if (ssid != null && ssid in hiddenSsids) return true
    return hiddenBssids.any { it.equals(bssid, ignoreCase = true) }
}

fun formatEstimate(estimate: RadioEstimate, fileRun: String? = null): String {
    val parts = ArrayList<String>()
    val name = if (estimate.ssid.isNullOrEmpty()) S("SSID was not reported") else estimate.ssid
    parts += S("%1\$s, %2\$s", name, estimate.bssid)
    parts += if (estimate.rssiOnly) S("RSSI-only estimate.") else S("Estimate using ranges.")
    parts += S("Uncertainty %1$.1f m.", estimate.radiusM)
    for (sample in estimate.samples) {
        val own = fileRun == null || sample.sourceRun.isEmpty() || sample.sourceRun == fileRun
        parts += if (own) {
            S("Sample %1\$d, RSSI %2\$d dBm.", sample.seq, sample.rssi)
        } else {
            S("Sample %1\$d from %2\$s, RSSI %3\$d dBm.", sample.seq, sample.sourceRun, sample.rssi)
        }
        for (range in sample.ranges) {
            parts += S("Range %1$.1f m, %2\$s.", range.distanceM, range.bssid)
        }
    }
    return parts.joinToString("\n")
}

fun contentionLegend(): String {
    return S("Indigo is contention above the floor.") + " " +
        S("Magenta is within the margin.")
}

fun formatGroupReport(reports: List<SsidGroupReport>): String {
    if (reports.isEmpty()) return S("No SSID to group.")
    return reports.joinToString("\n") { row ->
        val verdict = when {
            row.moved > 0 -> S("Something in this set moved.")
            row.untested > 0 -> S("This set could not be tested.")
            else -> S("Nothing in this set moved.")
        }
        S(
            "%1\$s: %2\$d agree, %3\$d look moved, %4\$d in only one walk, %5\$d untested.",
            row.ssid,
            row.agree,
            row.moved,
            row.onlyOne,
            row.untested,
        ) + " " + S("%1\$d added, %2\$d removed.", row.added, row.removed) + " " + verdict
    }
}

fun differenceLegend(farM: Double): String {
    return S("Blue is stronger on the other walk, in dB.") + " " +
        S("Red is weaker on the other walk, in dB.") + " " +
        S("Gray is unchanged.") + " " +
        S("An open circle is not compared. It is farther than %1\$.0f m from a walk.", farM)
}

fun readThresholds(green: EditText, yellow: EditText, orange: EditText): RssiThresholds? {
    val g = green.text?.toString()?.trim()?.toIntOrNull() ?: return null
    val y = yellow.text?.toString()?.trim()?.toIntOrNull() ?: return null
    val o = orange.text?.toString()?.trim()?.toIntOrNull() ?: return null
    return RssiThresholds(g, y, o)
}

fun writeThresholds(thresholds: RssiThresholds, green: EditText, yellow: EditText, orange: EditText) {
    green.setText(thresholds.green.toString())
    yellow.setText(thresholds.yellow.toString())
    orange.setText(thresholds.orange.toString())
}

fun fillHiddenList(context: Context, parent: LinearLayout, onChanged: () -> Unit) {
    parent.removeAllViews()
    for (ssid in WalkSettings.hiddenSsids(context).sorted()) {
        parent.addView(hiddenRow(context, ssid) {
            WalkSettings.unhideSsid(context, ssid)
            onChanged()
        })
    }
    for (bssid in WalkSettings.hiddenBssids(context).sorted()) {
        parent.addView(hiddenRow(context, bssid) {
            WalkSettings.unhideBssid(context, bssid)
            onChanged()
        })
    }
}

/** Helper for collapsible settings groups. State persists in prefs across restarts. */
fun collapsibleGroup(
    context: Context,
    parent: LinearLayout,
    title: String,
    prefKey: String,
    defaultOpen: Boolean = false,
    populate: (LinearLayout) -> Unit,
) {
    val prefs = context.getSharedPreferences("ui_state", Context.MODE_PRIVATE)
    var isOpen = prefs.getBoolean(prefKey, defaultOpen)

    val header = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        val padH = (8 * context.resources.displayMetrics.density).toInt()
        val padV = (8 * context.resources.displayMetrics.density).toInt()
        setPadding(padH, padV, padH, padV)
        isClickable = true
        isFocusable = true
    }

    val titleView = TextView(context).apply {
        text = title
        styleSectionTitle()
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
    }

    val arrowView = TextView(context).apply {
        text = if (isOpen) "▼" else "▶"
        textSize = 14f
        setTextColor(UiColors.TEXT_MUTED)
    }

    header.addView(titleView)
    header.addView(arrowView)
    parent.addView(header)

    val body = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        visibility = if (isOpen) View.VISIBLE else View.GONE
    }
    populate(body)
    parent.addView(body)

    header.setOnClickListener {
        isOpen = !isOpen
        prefs.edit().putBoolean(prefKey, isOpen).apply()
        body.visibility = if (isOpen) View.VISIBLE else View.GONE
        arrowView.text = if (isOpen) "▼" else "▶"
    }
}

/** Solver numbers under Placement. Review reads the same preferences. They are not in the walk file. */
fun addSolverSettings(context: Context, parent: LinearLayout) {
    collapsibleGroup(context, parent, S("Placement"), "collapse_placement", defaultOpen = false) { body ->
        fun caption(text: String): TextView = captionOf(context, text)
        fun placeField(
            getLatest: () -> Double,
            apply: (Double) -> Unit,
            validate: ((Double) -> Boolean)? = null,
        ): EditText {
            val edit = EditText(context)
            edit.styleInputBox()
            edit.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            edit.setText(trimCoverageNumber(getLatest()))
            val save = {
                val raw = edit.text?.toString()?.trim().orEmpty()
                val value = raw.toDoubleOrNull()
                if (value != null && value.isFinite() && value > 0.0 && (validate == null || validate(value))) {
                    apply(value)
                } else {
                    edit.setText(trimCoverageNumber(getLatest()))
                }
            }
            edit.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) save() }
            edit.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) { save(); true } else false
            }
            return edit
        }
        fun countField(getLatest: () -> Int, apply: (Int) -> Unit): EditText {
            val edit = EditText(context)
            edit.styleInputBox()
            edit.inputType = InputType.TYPE_CLASS_NUMBER
            edit.setText(getLatest().toString())
            val save = {
                val raw = edit.text?.toString()?.trim().orEmpty()
                val value = if (raw.contains('.')) null else raw.toIntOrNull()
                if (value != null && value >= 1) {
                    apply(value)
                } else {
                    edit.setText(getLatest().toString())
                }
            }
            edit.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) save() }
            edit.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) { save(); true } else false
            }
            return edit
        }
        fun signedField(getLatest: () -> Double, apply: (Double) -> Unit): EditText {
            val edit = EditText(context)
            edit.styleInputBox()
            edit.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
            edit.setText(trimCoverageNumber(getLatest()))
            val save = {
                val raw = edit.text?.toString()?.trim().orEmpty()
                val value = raw.toDoubleOrNull()
                if (value != null && value.isFinite()) {
                    apply(value)
                } else {
                    edit.setText(trimCoverageNumber(getLatest()))
                }
            }
            edit.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) save() }
            edit.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) { save(); true } else false
            }
            return edit
        }

        body.addView(caption(S("Use a GPS fix within")))
        body.addView(placeField({ WalkSettings.gpsAnchorAccuracyM(context) }, { WalkSettings.setGpsAnchorAccuracyM(context, it) }))
        body.addView(caption(S("meters")))
        body.addView(caption(S("Move notice")))
        body.addView(placeField({ WalkSettings.moveNoticeM(context) }, { WalkSettings.setMoveNoticeM(context, it) }))
        body.addView(caption(S("ARCore scale min")))
        body.addView(placeField({ WalkSettings.arcoreScaleMin(context) }, { WalkSettings.setArcoreScaleMin(context, it) }, { it <= WalkSettings.arcoreScaleMax(context) }))
        body.addView(caption(S("ARCore scale max")))
        body.addView(placeField({ WalkSettings.arcoreScaleMax(context) }, { WalkSettings.setArcoreScaleMax(context, it) }, { it >= WalkSettings.arcoreScaleMin(context) }))
        body.addView(caption(S("GPS pair factor")))
        body.addView(placeField({ WalkSettings.gpsPairFactor(context) }, { WalkSettings.setGpsPairFactor(context, it) }))
        body.addView(caption(S("Direction disagree")))
        body.addView(placeField({ WalkSettings.directionDisagreeDeg(context) }, { WalkSettings.setDirectionDisagreeDeg(context, it) }))
        body.addView(caption(S("Outlier sigma")))
        body.addView(placeField({ WalkSettings.outlierSigma(context) }, { WalkSettings.setOutlierSigma(context, it) }))
        body.addView(caption(S("Venue max")))
        body.addView(placeField({ WalkSettings.venueMaxM(context) }, { WalkSettings.setVenueMaxM(context, it) }))
        body.addView(caption(S("RTT max stddev")))
        body.addView(placeField({ WalkSettings.rttMaxStddevM(context) }, { WalkSettings.setRttMaxStddevM(context, it) }))
        body.addView(caption(S("RTT min successes")))
        body.addView(countField({ WalkSettings.rttMinSuccesses(context) }, { WalkSettings.setRttMinSuccesses(context, it.toDouble()) }))
        body.addView(caption(S("RTT max")))
        body.addView(placeField({ WalkSettings.rttMaxM(context) }, { WalkSettings.setRttMaxM(context, it) }))
        body.addView(caption(S("Fit strong")))
        body.addView(placeField({ WalkSettings.fitStrongM(context) }, { WalkSettings.setFitStrongM(context, it) }, { it <= WalkSettings.fitWeakM(context) }))
        body.addView(caption(S("Fit weak")))
        body.addView(placeField({ WalkSettings.fitWeakM(context) }, { WalkSettings.setFitWeakM(context, it) }, { it >= WalkSettings.fitStrongM(context) }))
        body.addView(caption(S("UWB max error")))
        body.addView(placeField({ WalkSettings.uwbMaxErrorM(context) }, { WalkSettings.setUwbMaxErrorM(context, it) }))
        body.addView(caption(S("UWB min count")))
        body.addView(countField({ WalkSettings.uwbMinCount(context) }, { WalkSettings.setUwbMinCount(context, it.toDouble()) }))
        body.addView(caption(S("UWB off axis")))
        body.addView(placeField({ WalkSettings.uwbOffAxisDeg(context) }, { WalkSettings.setUwbOffAxisDeg(context, it) }))
        body.addView(caption(S("UWB angle weight")))
        body.addView(placeField({ WalkSettings.uwbAngleWeight(context) }, { WalkSettings.setUwbAngleWeight(context, it) }))
        body.addView(caption(S("RSSI min APs")))
        body.addView(countField({ WalkSettings.rssiMinAps(context) }, { WalkSettings.setRssiMinAps(context, it.toDouble()) }))
        body.addView(caption(S("RSSI min")))
        body.addView(signedField({ WalkSettings.rssiMinDbm(context).toDouble() }, { WalkSettings.setRssiMinDbm(context, it) }))
        body.addView(caption(S("RSSI agree")))
        body.addView(placeField({ WalkSettings.rssiAgreeDb(context) }, { WalkSettings.setRssiAgreeDb(context, it) }))
        val everyFrame = CheckBox(context)
        everyFrame.text = S("Record every camera frame")
        everyFrame.isChecked = WalkSettings.recordEveryFrame(context)
        everyFrame.setOnCheckedChangeListener { _, checked -> WalkSettings.setRecordEveryFrame(context, checked) }
        body.addView(everyFrame)
        body.addView(caption(S("Pose distance")))
        body.addView(placeField({ WalkSettings.poseDistanceM(context) }, { WalkSettings.setPoseDistanceM(context, it) }))
        body.addView(caption(S("Pose elapsed")))
        body.addView(placeField({ WalkSettings.poseElapsedS(context) }, { WalkSettings.setPoseElapsedS(context, it) }))
        body.addView(caption(S("Heading change")))
        body.addView(placeField({ WalkSettings.poseHeadingDeg(context) }, { WalkSettings.setPoseHeadingDeg(context, it) }))
        body.addView(caption(S("Section jump")))
        body.addView(placeField({ WalkSettings.sectionJumpM(context) }, { WalkSettings.setSectionJumpM(context, it) }))
        body.addView(caption(S("Still enter")))
        body.addView(placeField({ WalkSettings.stillEnterM(context) }, { WalkSettings.setStillEnterM(context, it) }))
        body.addView(caption(S("Still window")))
        body.addView(placeField({ WalkSettings.stillWindowS(context) }, { WalkSettings.setStillWindowS(context, it) }))
        body.addView(caption(S("Still leave")))
        body.addView(placeField({ WalkSettings.stillLeaveM(context) }, { WalkSettings.setStillLeaveM(context, it) }))
        body.addView(caption(S("Still accel")))
        body.addView(placeField({ WalkSettings.stillAccelStd(context) }, { WalkSettings.setStillAccelStd(context, it) }))
        body.addView(caption(S("Uncertainty growth")))
        body.addView(placeField({ WalkSettings.uncertaintyGrowthM(context) }, { WalkSettings.setUncertaintyGrowthM(context, it) }))
    }
}

private fun spinnerOf(activity: Activity, labels: List<String>): Spinner {
    val view = Spinner(activity)
    val adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_item, labels)
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
    view.adapter = adapter
    return view
}

private fun captionOf(context: Context, text: String): TextView {
    val view = TextView(context)
    view.text = text
    view.styleCaption()
    return view
}

internal fun trimCoverageNumber(value: Double): String {
    val text = String.format(Locale.US, "%.4f", value)
    return text.trimEnd('0').trimEnd('.')
}

private fun after(apply: (String) -> Unit) = object : TextWatcher {
    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
    override fun afterTextChanged(s: Editable?) {
        apply(s?.toString()?.trim().orEmpty())
    }
}

private fun hiddenRow(context: Context, name: String, unhide: () -> Unit): LinearLayout {
    val row = LinearLayout(context)
    row.orientation = LinearLayout.HORIZONTAL
    row.gravity = android.view.Gravity.CENTER_VERTICAL
    val label = TextView(context)
    label.text = name
    label.setTextColor(UiColors.TEXT_PRIMARY)
    label.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    val button = Button(context)
    button.text = S("Unhide")
    button.styleTonal()
    button.setOnClickListener { unhide() }
    row.addView(label)
    row.addView(button)
    return row
}
