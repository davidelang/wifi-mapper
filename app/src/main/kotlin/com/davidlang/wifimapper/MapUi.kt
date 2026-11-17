package com.davidlang.wifimapper

import android.content.Context
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.text.DateFormat
import java.util.Date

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
