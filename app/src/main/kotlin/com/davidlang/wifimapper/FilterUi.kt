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
    lines: List<RecordedLine>,
    spacingM: Double,
    hiddenSsids: Set<String>,
    hiddenBssids: Set<String>,
    onHide: () -> Unit = {},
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
        val hide = CheckBox(activity)
        hide.text = S("Hide radios on the map")
        hide.isChecked = WalkSettings.hideOnMap(activity)
        hide.setOnCheckedChangeListener { _, checked ->
            WalkSettings.setHideOnMap(activity, checked)
            onHide()
        }
        layout.addView(hide)
        layout.addView(sectionButton(activity, S("Signal")) {
            dialog.dismiss()
            openSignal(activity, heard, filter, lines, spacingM, hiddenSsids, hiddenBssids, onApply) { openList() }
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
    lines: List<RecordedLine>,
    spacingM: Double,
    hiddenSsids: Set<String>,
    hiddenBssids: Set<String>,
    onApply: (WalkFilter) -> Unit,
    onBack: () -> Unit,
) {
    val layout = paddedColumn(activity)
    val applyHide = WalkSettings.hideOnMap(activity)
    val catalogSsids = if (applyHide) hiddenSsids else emptySet()
    val catalogBssids = if (applyHide) hiddenBssids else emptySet()
    val catalog = apCatalog(lines, catalogSsids, catalogBssids, spacingM)
    val names = LinkedHashSet<String>()
    names.addAll(heard.ssids)
    names.addAll(filter.ssids)
    val ssidBoxes = ArrayList<CheckBox>()
    addPicker(activity, layout, S("SSID"), ssidBoxes)
    for (name in names) {
        if (name.isBlank()) continue
        val hidden = name in hiddenSsids
        if (applyHide && hidden && name !in filter.ssids) continue
        ssidBoxes += check(activity, layout, hiddenLabel(name, hidden), name, name in filter.ssids)
    }
    val apBoxes = ArrayList<CheckBox>()
    addPicker(activity, layout, S("AP"), apBoxes)
    for (firm in catalog.firms) {
        val id = firmPickId(firm.key)
        val rep = firm.radios.firstOrNull { !it.ssid.isNullOrEmpty() } ?: firm.radios.firstOrNull()
        val base = if (rep == null) firm.key else radioLabel(rep)
        val title = if (firm.radios.size > 1) S("%1\$s (%2\$d radios)", base, firm.radios.size) else base
        val repHidden = rep != null && radioHidden(rep, hiddenSsids, hiddenBssids)
        apBoxes += check(activity, layout, hiddenLabel(title, repHidden), id, id in filter.aps)
        if (firm.radios.isEmpty()) continue
        val children = LinearLayout(activity)
        children.orientation = LinearLayout.VERTICAL
        val childBoxes = ArrayList<CheckBox>()
        var anyChild = false
        for (radio in firm.radios) {
            val mac = realMac(radio.bssid) ?: continue
            val childId = radioPickId(mac)
            val picked = childId in filter.aps
            val hidden = radioHidden(radio, hiddenSsids, hiddenBssids)
            if (applyHide && hidden && !picked) continue
            if (picked) anyChild = true
            val box = check(activity, children, hiddenLabel(radioLabel(radio), hidden), childId, picked)
            childBoxes += box
            apBoxes += box
        }
        children.visibility = if (anyChild) View.VISIBLE else View.GONE
        val expand = Button(activity)
        expand.text = S("BSSIDs")
        expand.styleTonal()
        expand.setOnClickListener {
            children.visibility = if (children.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        layout.addView(expand)
        layout.addView(children)
    }
    for (guess in catalog.guesses) {
        val left = catalog.firms.firstOrNull { it.key == guess.leftKey }
        val right = catalog.firms.firstOrNull { it.key == guess.rightKey }
        val leftText = firmText(left)
        val rightText = firmText(right)
        val pair = S("Guessed %1\$s and %2\$s", leftText, rightText)
        val label = if (guess.ready) pair else S("%1\$s, not enough data", pair)
        val box = check(activity, layout, label, guess.id, guess.ready && guess.id in filter.aps)
        if (!guess.ready) {
            box.isEnabled = false
            box.isChecked = false
        }
        apBoxes += box
    }
    val bandBoxes = ArrayList<CheckBox>()
    addPicker(activity, layout, S("Band"), bandBoxes)
    val bandChoices = listOf("2.4" to S("2.4 GHz"), "5" to S("5 GHz"), "6" to S("6 GHz"))
    for ((band, label) in bandChoices) {
        bandBoxes += check(activity, layout, label, band, band in filter.bands)
    }
    val spacing = EditText(activity)
    spacing.styleInputBox()
    spacing.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
    spacing.setText(trimCoverageNumber(WalkSettings.walkSpacingM(activity)))
    layout.addView(captionOf(activity, S("Walk spacing (m)")))
    layout.addView(spacing)
    val scroll: ScrollView = DialogScroll(activity)
    scroll.addView(layout)
    sectionDialog(activity, S("Signal"), scroll, onBack) {
        val meters = spacing.text?.toString()?.trim()?.toDoubleOrNull()
        if (meters != null && meters.isFinite() && meters > 0.0) WalkSettings.setWalkSpacingM(activity, meters)
        onApply(filter.copy(
            ssids = checkedTags(ssidBoxes),
            aps = checkedTags(apBoxes),
            bands = checkedTags(bandBoxes),
        ))
    }
}

private fun hiddenLabel(label: String, hidden: Boolean): String {
    if (!hidden) return label
    return S("%1\$s, hidden", label)
}

private fun radioHidden(radio: HeardRadio, hiddenSsids: Set<String>, hiddenBssids: Set<String>): Boolean {
    if (radio.ssid != null && radio.ssid in hiddenSsids) return true
    return hiddenBssids.any { it.equals(radio.bssid, ignoreCase = true) }
}

private fun firmText(firm: FirmAp?): String {
    val rep = firm?.radios?.firstOrNull { !it.ssid.isNullOrEmpty() } ?: firm?.radios?.firstOrNull()
    return if (rep == null) firm?.key ?: "" else radioLabel(rep)
}

private fun addPicker(activity: Activity, parent: LinearLayout, title: String, boxes: List<CheckBox>) {
    val row = LinearLayout(activity)
    row.orientation = LinearLayout.HORIZONTAL
    val caption = captionOf(activity, title)
    caption.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    row.addView(caption)
    val clear = Button(activity)
    clear.text = S("Clear")
    clear.styleTonal()
    clear.setOnClickListener {
        for (box in boxes) {
            if (box.isEnabled) box.isChecked = false
        }
    }
    row.addView(clear)
    parent.addView(row)
}

private fun check(activity: Activity, parent: LinearLayout, label: String, tag: String, picked: Boolean): CheckBox {
    val box = CheckBox(activity)
    box.text = label
    box.tag = tag
    box.isChecked = picked
    parent.addView(box)
    return box
}

private fun checkedTags(boxes: List<CheckBox>): Set<String> {
    val out = LinkedHashSet<String>()
    for (box in boxes) {
        if (!box.isEnabled || !box.isChecked) continue
        val tag = box.tag as? String ?: continue
        if (tag.isNotEmpty()) out += tag
    }
    return out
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
    putStringArrayList("filter_ssids", ArrayList(filter.ssids))
    putStringArrayList("filter_aps", ArrayList(filter.aps))
    putStringArrayList("filter_bands", ArrayList(filter.bands))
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
        ssids = getStringArrayList("filter_ssids")?.toSet() ?: emptySet(),
        aps = getStringArrayList("filter_aps")?.toSet() ?: emptySet(),
        bands = getStringArrayList("filter_bands")?.toSet() ?: emptySet(),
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
