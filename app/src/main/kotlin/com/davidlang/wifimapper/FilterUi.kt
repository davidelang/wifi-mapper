package com.davidlang.wifimapper

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.text.InputType
import android.util.AttributeSet
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import java.text.DateFormat
import java.util.ArrayList
import java.util.Date
import kotlin.math.roundToInt

/** Drawn coverage scale from red at -80 dBm to cyan at -30 dBm. The color names are not shown. */
class CoverageBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    private val paint = Paint()
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 12f * resources.displayMetrics.density
    }

    override fun onDraw(canvas: Canvas) {
        val top = label.textSize + 2f * resources.displayMetrics.density
        val widthPx = width.coerceAtLeast(1)
        val steps = (widthPx - 1).coerceAtLeast(1)
        val bottom = height.toFloat()
        val radius = 6f * resources.displayMetrics.density
        val path = android.graphics.Path()
        val rect = android.graphics.RectF(0f, top, widthPx.toFloat(), bottom)
        path.addRoundRect(rect, radius, radius, android.graphics.Path.Direction.CW)
        canvas.save()
        canvas.clipPath(path)
        for (x in 0 until widthPx) {
            val rssi = -80.0 + 50.0 * x / steps
            paint.color = coverageColor(rssi.roundToInt())
            canvas.drawLine(x.toFloat(), top, x.toFloat(), bottom, paint)
        }
        canvas.restore()
        canvas.drawText("-80", 0f, label.textSize, label)
        val end = "-30"
        canvas.drawText(end, widthPx - label.measureText(end), label.textSize, label)
    }
}

/**
 * Signal, Radio, and Time. Back returns to the section list. Apply writes one filter and leaves the map.
 */
fun showFilterSections(
    activity: Activity,
    heard: HeardLists,
    span: Pair<Long, Long>?,
    filter: WalkFilter,
    onApply: (WalkFilter) -> Unit,
) {
    val pad = (16 * activity.resources.displayMetrics.density).toInt()
    fun column(): LinearLayout {
        val layout = LinearLayout(activity)
        layout.orientation = LinearLayout.VERTICAL
        layout.setPadding(pad, pad, pad, pad)
        return layout
    }
    fun openList() {
        val layout = column()
        val dialog = AlertDialog.Builder(activity)
            .setTitle(S("Filter"))
            .setView(layout)
            .setNegativeButton(S("Close"), null)
            .create()
        layout.addView(sectionButton(activity, S("Signal")) {
            dialog.dismiss()
            openSignal(activity, heard, filter, onApply) { openList() }
        })
        layout.addView(sectionButton(activity, S("Radio")) {
            dialog.dismiss()
            openRadio(activity, filter, onApply) { openList() }
        })
        layout.addView(sectionButton(activity, S("Time")) {
            dialog.dismiss()
            openTime(activity, span, filter, onApply) { openList() }
        })
        dialog.show()
    }
    openList()
}

private fun openSignal(
    activity: Activity,
    heard: HeardLists,
    filter: WalkFilter,
    onApply: (WalkFilter) -> Unit,
    onBack: () -> Unit,
) {
    val layout = paddedColumn(activity)
    val modePick = spinnerOf(activity, listOf(S("All"), S("SSID"), S("BSSID"), S("Band")))
    modePick.styleSpinnerBox()
    modePick.setSelection(when (filter.mode) {
        ShowMode.SSID -> 1
        ShowMode.BSSID -> 2
        ShowMode.BAND -> 3
        else -> 0
    })
    val ssidPick = spinnerOf(activity, heard.ssids)
    ssidPick.styleSpinnerBox()
    val bssidPick = spinnerOf(activity, heard.radios.map { radioLabel(it) })
    bssidPick.styleSpinnerBox()
    val bandPick = spinnerOf(activity, listOf(S("2.4 GHz"), S("5 GHz"), S("6 GHz")))
    bandPick.styleSpinnerBox()
    val ssidAt = heard.ssids.indexOf(filter.ssid)
    if (ssidAt >= 0) ssidPick.setSelection(ssidAt)
    val bssidAt = heard.radios.indexOfFirst { it.bssid.equals(filter.bssid, ignoreCase = true) }
    if (bssidAt >= 0) bssidPick.setSelection(bssidAt)
    bandPick.setSelection(when (filter.band) {
        "5" -> 1
        "6" -> 2
        else -> 0
    })
    val spacing = EditText(activity)
    spacing.styleInputBox()
    spacing.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
    spacing.setText(trimCoverageNumber(WalkSettings.walkSpacingM(activity)))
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
    sectionDialog(activity, S("Signal"), layout, onBack) {
        val meters = spacing.text?.toString()?.trim()?.toDoubleOrNull()
        if (meters != null && meters.isFinite() && meters > 0.0) WalkSettings.setWalkSpacingM(activity, meters)
        val mode = when (modePick.selectedItemPosition) {
            1 -> ShowMode.SSID
            2 -> ShowMode.BSSID
            3 -> ShowMode.BAND
            else -> ShowMode.ALL
        }
        val ssid = heard.ssids.getOrNull(ssidPick.selectedItemPosition)
        val bssid = heard.radios.getOrNull(bssidPick.selectedItemPosition)?.bssid
        val band = when (bandPick.selectedItemPosition) {
            1 -> "5"
            2 -> "6"
            else -> "2.4"
        }
        val empty = when (mode) {
            ShowMode.SSID -> ssid.isNullOrBlank()
            ShowMode.BSSID -> bssid.isNullOrBlank()
            ShowMode.BAND -> band.isBlank()
            else -> false
        }
        onApply(filter.copy(
            mode = if (empty) ShowMode.ALL else mode,
            ssid = if (mode == ShowMode.SSID) ssid else filter.ssid,
            bssid = if (mode == ShowMode.BSSID) bssid else filter.bssid,
            band = if (mode == ShowMode.BAND) band else filter.band,
        ))
    }
}

private fun openRadio(
    activity: Activity,
    filter: WalkFilter,
    onApply: (WalkFilter) -> Unit,
    onBack: () -> Unit,
) {
    val layout = paddedColumn(activity)
    val channel = EditText(activity)
    channel.styleInputBox()
    channel.inputType = InputType.TYPE_CLASS_NUMBER
    channel.hint = S("Channel")
    channel.setText(filter.channel)
    layout.addView(captionOf(activity, S("Channel")))
    layout.addView(channel)
    layout.addView(captionOf(activity, S("Width")))
    val widths = checks(activity, layout, FILTER_WIDTHS, filter.widths)
    layout.addView(captionOf(activity, S("Generation")))
    val generations = checks(activity, layout, FILTER_GENERATIONS, filter.generations)
    val from = signedNumber(activity, filter.rssiFrom)
    from.styleInputBox()
    val to = signedNumber(activity, filter.rssiTo)
    to.styleInputBox()
    layout.addView(captionOf(activity, S("RSSI from")))
    layout.addView(from)
    layout.addView(captionOf(activity, S("RSSI to")))
    layout.addView(to)
    val contention = CheckBox(activity)
    contention.text = S("Contention")
    contention.isChecked = filter.contention
    layout.addView(contention)
    val scroll: ScrollView = DialogScroll(activity)
    scroll.addView(layout)
    sectionDialog(activity, S("Radio"), scroll, onBack) {
        onApply(filter.copy(
            channel = channel.text?.toString()?.trim().orEmpty(),
            widths = checked(widths, FILTER_WIDTHS),
            generations = checked(generations, FILTER_GENERATIONS),
            rssiFrom = from.text?.toString()?.trim().orEmpty(),
            rssiTo = to.text?.toString()?.trim().orEmpty(),
            contention = contention.isChecked,
        ))
    }
}

private fun openTime(
    activity: Activity,
    span: Pair<Long, Long>?,
    filter: WalkFilter,
    onApply: (WalkFilter) -> Unit,
    onBack: () -> Unit,
) {
    val layout = paddedColumn(activity)
    var fromProgress = filter.fromProgress
    var toProgress = filter.toProgress
    if (span != null) {
        val fromLabel = captionOf(activity, spanClock(span, fromProgress))
        val toLabel = captionOf(activity, spanClock(span, toProgress))
        val from = SeekBar(activity)
        from.max = 1000
        from.progress = fromProgress.coerceIn(0, 1000)
        val to = SeekBar(activity)
        to.max = 1000
        to.progress = toProgress.coerceIn(0, 1000)
        from.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                fromProgress = progress
                fromLabel.text = spanClock(span, progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        to.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                toProgress = progress
                toLabel.text = spanClock(span, progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        layout.addView(captionOf(activity, S("From")))
        layout.addView(from)
        layout.addView(fromLabel)
        layout.addView(captionOf(activity, S("To")))
        layout.addView(to)
        layout.addView(toLabel)
    }
    val min = EditText(activity)
    min.styleInputBox()
    min.inputType = InputType.TYPE_CLASS_NUMBER
    min.hint = S("Minimum samples")
    min.setText(filter.minSamples)
    layout.addView(captionOf(activity, S("Minimum samples")))
    layout.addView(min)
    sectionDialog(activity, S("Time"), layout, onBack) {
        onApply(filter.copy(
            fromProgress = fromProgress,
            toProgress = toProgress,
            minSamples = min.text?.toString()?.trim().orEmpty(),
        ))
    }
}

private fun spanClock(span: Pair<Long, Long>, progress: Int): String {
    return DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(lerpSpan(span, progress)))
}

private fun sectionDialog(
    activity: Activity,
    title: String,
    layout: View,
    onBack: () -> Unit,
    onApply: () -> Unit,
) {
    val dialog = AlertDialog.Builder(activity)
        .setTitle(title)
        .setView(layout)
        .setNegativeButton(S("Back")) { _, _ -> onBack() }
        .setPositiveButton(S("Apply")) { _, _ -> onApply() }
        .create()
    dialog.setOnShowListener {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.stylePrimary()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.styleTonal()
    }
    dialog.show()
}

private fun sectionButton(activity: Activity, label: String, onClick: () -> Unit): Button {
    val button = Button(activity)
    button.text = label
    button.styleTonal()
    val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    lp.bottomMargin = (8 * activity.resources.displayMetrics.density).toInt()
    button.layoutParams = lp
    button.setOnClickListener { onClick() }
    return button
}

private fun paddedColumn(activity: Activity): LinearLayout {
    val pad = (16 * activity.resources.displayMetrics.density).toInt()
    val layout = LinearLayout(activity)
    layout.orientation = LinearLayout.VERTICAL
    layout.setPadding(pad, pad, pad, pad)
    return layout
}

private fun checks(activity: Activity, parent: LinearLayout, labels: List<String>, selected: Set<String>): List<CheckBox> {
    val boxes = ArrayList<CheckBox>()
    for (label in labels) {
        val box = CheckBox(activity)
        box.text = label
        box.isChecked = label in selected
        parent.addView(box)
        boxes += box
    }
    return boxes
}

private fun checked(boxes: List<CheckBox>, labels: List<String>): Set<String> {
    return labels.filterIndexed { index, _ -> boxes[index].isChecked }.toSet()
}

private fun signedNumber(activity: Activity, start: String): EditText {
    val edit = EditText(activity)
    edit.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
    edit.setText(start)
    return edit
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

internal fun Bundle.putWalkFilter(filter: WalkFilter) {
    putString("coverage_mode", when (filter.mode) {
        ShowMode.SSID -> "ssid"
        ShowMode.BSSID -> "bssid"
        ShowMode.BAND -> "band"
        else -> "all"
    })
    putString("coverage_ssid", filter.ssid)
    putString("coverage_bssid", filter.bssid)
    putString("coverage_band", filter.band)
    putString("filter_channel", filter.channel)
    putStringArrayList("filter_widths", ArrayList(filter.widths))
    putStringArrayList("filter_generations", ArrayList(filter.generations))
    putString("filter_rssi_from", filter.rssiFrom)
    putString("filter_rssi_to", filter.rssiTo)
    putInt("filter_from", filter.fromProgress)
    putInt("filter_to", filter.toProgress)
    putString("filter_min", filter.minSamples)
    putBoolean("filter_contention", filter.contention)
}

internal fun Bundle.readWalkFilter(contentionDefault: Boolean): WalkFilter {
    return WalkFilter(
        mode = when (getString("coverage_mode")) {
            "ssid" -> ShowMode.SSID
            "bssid" -> ShowMode.BSSID
            "band" -> ShowMode.BAND
            else -> ShowMode.ALL
        },
        ssid = getString("coverage_ssid"),
        bssid = getString("coverage_bssid"),
        band = getString("coverage_band"),
        channel = getString("filter_channel").orEmpty(),
        widths = getStringArrayList("filter_widths")?.toSet() ?: emptySet(),
        generations = getStringArrayList("filter_generations")?.toSet() ?: emptySet(),
        rssiFrom = getString("filter_rssi_from").orEmpty(),
        rssiTo = getString("filter_rssi_to").orEmpty(),
        fromProgress = getInt("filter_from", 0),
        toProgress = getInt("filter_to", 1000),
        minSamples = getString("filter_min").orEmpty(),
        contention = getBoolean("filter_contention", contentionDefault),
    )
}

/** Caps the radio popup so channel, width, generation, RSSI, and contention stay reachable. */
private class DialogScroll(context: Context) : ScrollView(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val max = (resources.displayMetrics.heightPixels * 0.7f).toInt().coerceAtLeast(1)
        val given = View.MeasureSpec.getSize(heightMeasureSpec)
        val mode = View.MeasureSpec.getMode(heightMeasureSpec)
        val cap = if (mode == View.MeasureSpec.UNSPECIFIED || given <= 0 || given > max) max else given
        super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(cap, View.MeasureSpec.AT_MOST))
    }
}
