package com.davidlang.wifimapper

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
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

fun formatSample(sample: MapSample): String {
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
            parts += if (ap.ssid.isNullOrEmpty()) S("SSID was not reported") else S("SSID: %1\$s", ap.ssid)
            parts += S("BSSID: %1\$s", ap.bssid)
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
            parts += S("%1\$s, channel %2\$s, %3\$d dBm, %4\$s", name, channel, radio.rssi, radio.bssid)
        }
    }
    return parts.joinToString("\n")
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

/**
 * Mapping criteria. Writes the shared walk spacing. An empty SSID, BSSID, or band is reported as null
 * so the caller can keep [ShowMode.ALL] instead of [ShowMode.NONE].
 */
fun showCoverageDialog(
    activity: Activity,
    heard: HeardLists,
    mode: ShowMode,
    ssid: String?,
    bssid: String?,
    band: String?,
    onApply: (ShowMode, String?, String?, String?) -> Unit,
) {
    val pad = (16 * activity.resources.displayMetrics.density).toInt()
    val layout = LinearLayout(activity)
    layout.orientation = LinearLayout.VERTICAL
    layout.setPadding(pad, pad, pad, pad)
    val modePick = spinnerOf(activity, listOf(S("All"), S("SSID"), S("BSSID"), S("Band")))
    modePick.setSelection(when (mode) {
        ShowMode.SSID -> 1
        ShowMode.BSSID -> 2
        ShowMode.BAND -> 3
        else -> 0
    })
    val ssidPick = spinnerOf(activity, heard.ssids)
    val bssidPick = spinnerOf(activity, heard.radios.map { radioLabel(it) })
    val bandPick = spinnerOf(activity, listOf(S("2.4 GHz"), S("5 GHz"), S("6 GHz")))
    bandPick.setSelection(when (band) {
        "5" -> 1
        "6" -> 2
        else -> 0
    })
    val ssidAt = heard.ssids.indexOf(ssid)
    if (ssidAt >= 0) ssidPick.setSelection(ssidAt)
    val bssidAt = heard.radios.indexOfFirst { it.bssid.equals(bssid, ignoreCase = true) }
    if (bssidAt >= 0) bssidPick.setSelection(bssidAt)
    val spacing = EditText(activity)
    spacing.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
    spacing.setText(trimCoverageNumber(WalkSettings.walkSpacingM(activity)))
    layout.addView(captionOf(activity, S("Signal")))
    layout.addView(modePick)
    layout.addView(ssidPick)
    layout.addView(bssidPick)
    layout.addView(bandPick)
    layout.addView(captionOf(activity, S("Walk spacing (m)")))
    layout.addView(spacing)
    fun showPickers() {
        ssidPick.visibility = if (modePick.selectedItemPosition == 1) View.VISIBLE else View.GONE
        bssidPick.visibility = if (modePick.selectedItemPosition == 2) View.VISIBLE else View.GONE
        bandPick.visibility = if (modePick.selectedItemPosition == 3) View.VISIBLE else View.GONE
    }
    modePick.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = showPickers()
        override fun onNothingSelected(parent: AdapterView<*>?) = Unit
    }
    showPickers()
    AlertDialog.Builder(activity)
        .setTitle(S("Mapping criteria"))
        .setView(layout)
        .setPositiveButton(S("Use this signal")) { _, _ ->
            val meters = spacing.text?.toString()?.trim()?.toDoubleOrNull()
            if (meters != null) WalkSettings.setWalkSpacingM(activity, meters)
            val next = when (modePick.selectedItemPosition) {
                1 -> ShowMode.SSID
                2 -> ShowMode.BSSID
                3 -> ShowMode.BAND
                else -> ShowMode.ALL
            }
            val nextSsid = heard.ssids.getOrNull(ssidPick.selectedItemPosition)
            val nextBssid = heard.radios.getOrNull(bssidPick.selectedItemPosition)?.bssid
            val nextBand = when (bandPick.selectedItemPosition) {
                1 -> "5"
                2 -> "6"
                else -> "2.4"
            }
            onApply(next, nextSsid, nextBssid, if (next == ShowMode.BAND) nextBand else null)
        }
        .setNegativeButton(S("Cancel"), null)
        .show()
}

/** Caster and solver numbers. Review reads the same preferences. They are not in the walk file. */
fun addSolverSettings(context: Context, parent: LinearLayout) {
    fun caption(text: String): TextView = captionOf(context, text)
    fun placeField(start: Double, apply: (Double) -> Unit): EditText {
        val edit = EditText(context)
        edit.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        edit.setText(trimCoverageNumber(start))
        edit.addTextChangedListener(after { text ->
            val value = text.toDoubleOrNull() ?: return@after
            if (!value.isFinite() || value <= 0.0) return@after
            apply(value)
        })
        return edit
    }
    fun signedField(start: Double, apply: (Double) -> Unit): EditText {
        val edit = EditText(context)
        edit.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        edit.setText(trimCoverageNumber(start))
        edit.addTextChangedListener(after { text ->
            val value = text.toDoubleOrNull() ?: return@after
            if (!value.isFinite()) return@after
            apply(value)
        })
        return edit
    }
    fun savedText(
        start: String,
        password: Boolean = false,
        number: Boolean = false,
        decimal: Boolean = false,
        apply: (String) -> Unit,
    ): EditText {
        val edit = EditText(context)
        edit.setSingleLine(true)
        edit.inputType = when {
            password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            number -> InputType.TYPE_CLASS_NUMBER
            decimal -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            else -> InputType.TYPE_CLASS_TEXT
        }
        edit.setText(start)
        edit.addTextChangedListener(after { apply(it) })
        return edit
    }
    parent.addView(caption(S("Use a GPS fix within")))
    parent.addView(placeField(WalkSettings.gpsAnchorAccuracyM(context)) { WalkSettings.setGpsAnchorAccuracyM(context, it) })
    parent.addView(caption(S("meters")))
    val caster = WalkSettings.ntrip(context)
    parent.addView(caption(S("Caster host")))
    parent.addView(savedText(caster.host) { WalkSettings.setNtripHost(context, it) })
    parent.addView(caption(S("Caster port")))
    parent.addView(savedText(caster.port.toString(), number = true) { text ->
        val port = text.toIntOrNull() ?: return@savedText
        WalkSettings.setNtripPort(context, port)
    })
    parent.addView(caption(S("Mount point")))
    parent.addView(savedText(caster.mount) { WalkSettings.setNtripMount(context, it) })
    parent.addView(caption(S("Caster user")))
    parent.addView(savedText(caster.username) { WalkSettings.setNtripUsername(context, it) })
    parent.addView(caption(S("Caster password")))
    parent.addView(savedText(caster.password, password = true) { WalkSettings.setNtripPassword(context, it) })
    parent.addView(caption(S("Correction interval (s)")))
    parent.addView(savedText(trimCoverageNumber(caster.intervalMs / 1000.0), decimal = true) { text ->
        val seconds = text.toDoubleOrNull() ?: return@savedText
        if (!seconds.isFinite() || seconds <= 0.0) return@savedText
        WalkSettings.setNtripIntervalMs(context, (seconds * 1000.0).toLong())
    })
    parent.addView(caption(S("Minimum correction interval (s)")))
    parent.addView(savedText(trimCoverageNumber(caster.minIntervalMs / 1000.0), decimal = true) { text ->
        val seconds = text.toDoubleOrNull() ?: return@savedText
        if (!seconds.isFinite() || seconds <= 0.0) return@savedText
        WalkSettings.setNtripMinIntervalMs(context, (seconds * 1000.0).toLong())
    })
    parent.addView(caption(S("Move notice")))
    parent.addView(placeField(WalkSettings.moveNoticeM(context)) { WalkSettings.setMoveNoticeM(context, it) })
    parent.addView(caption(S("ARCore scale min")))
    parent.addView(placeField(WalkSettings.arcoreScaleMin(context)) { WalkSettings.setArcoreScaleMin(context, it) })
    parent.addView(caption(S("ARCore scale max")))
    parent.addView(placeField(WalkSettings.arcoreScaleMax(context)) { WalkSettings.setArcoreScaleMax(context, it) })
    parent.addView(caption(S("GPS pair factor")))
    parent.addView(placeField(WalkSettings.gpsPairFactor(context)) { WalkSettings.setGpsPairFactor(context, it) })
    parent.addView(caption(S("Direction disagree")))
    parent.addView(placeField(WalkSettings.directionDisagreeDeg(context)) { WalkSettings.setDirectionDisagreeDeg(context, it) })
    parent.addView(caption(S("Outlier sigma")))
    parent.addView(placeField(WalkSettings.outlierSigma(context)) { WalkSettings.setOutlierSigma(context, it) })
    parent.addView(caption(S("Venue max")))
    parent.addView(placeField(WalkSettings.venueMaxM(context)) { WalkSettings.setVenueMaxM(context, it) })
    parent.addView(caption(S("RTT max stddev")))
    parent.addView(placeField(WalkSettings.rttMaxStddevM(context)) { WalkSettings.setRttMaxStddevM(context, it) })
    parent.addView(caption(S("RTT min successes")))
    parent.addView(placeField(WalkSettings.rttMinSuccesses(context).toDouble()) { WalkSettings.setRttMinSuccesses(context, it) })
    parent.addView(caption(S("RTT max")))
    parent.addView(placeField(WalkSettings.rttMaxM(context)) { WalkSettings.setRttMaxM(context, it) })
    parent.addView(caption(S("Fit strong")))
    parent.addView(placeField(WalkSettings.fitStrongM(context)) { WalkSettings.setFitStrongM(context, it) })
    parent.addView(caption(S("Fit weak")))
    parent.addView(placeField(WalkSettings.fitWeakM(context)) { WalkSettings.setFitWeakM(context, it) })
    parent.addView(caption(S("UWB max error")))
    parent.addView(placeField(WalkSettings.uwbMaxErrorM(context)) { WalkSettings.setUwbMaxErrorM(context, it) })
    parent.addView(caption(S("UWB min count")))
    parent.addView(placeField(WalkSettings.uwbMinCount(context).toDouble()) { WalkSettings.setUwbMinCount(context, it) })
    parent.addView(caption(S("UWB off axis")))
    parent.addView(placeField(WalkSettings.uwbOffAxisDeg(context)) { WalkSettings.setUwbOffAxisDeg(context, it) })
    parent.addView(caption(S("UWB angle weight")))
    parent.addView(placeField(WalkSettings.uwbAngleWeight(context)) { WalkSettings.setUwbAngleWeight(context, it) })
    parent.addView(caption(S("RSSI min APs")))
    parent.addView(placeField(WalkSettings.rssiMinAps(context).toDouble()) { WalkSettings.setRssiMinAps(context, it) })
    parent.addView(caption(S("RSSI min")))
    parent.addView(signedField(WalkSettings.rssiMinDbm(context).toDouble()) { WalkSettings.setRssiMinDbm(context, it) })
    parent.addView(caption(S("RSSI agree")))
    parent.addView(placeField(WalkSettings.rssiAgreeDb(context)) { WalkSettings.setRssiAgreeDb(context, it) })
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
    view.setPadding(0, (8 * context.resources.displayMetrics.density).toInt(), 0, 0)
    return view
}

private fun trimCoverageNumber(value: Double): String {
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
    val label = TextView(context)
    label.text = name
    label.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    val button = Button(context)
    button.text = S("Unhide")
    button.setOnClickListener { unhide() }
    row.addView(label)
    row.addView(button)
    return row
}
