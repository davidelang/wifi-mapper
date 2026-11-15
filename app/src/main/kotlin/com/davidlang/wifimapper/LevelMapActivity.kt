package com.davidlang.wifimapper

import android.app.Activity
import android.os.Bundle
import android.text.Editable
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
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

/** One stored walk, one level, same drawing as the live map. */
class LevelMapActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var map: LevelMapView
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
    private var levels: List<LevelChoice> = emptyList()
    private var radios: List<HeardRadio> = emptyList()
    private var span: Pair<Long, Long>? = null
    private var spanLevel: String? = null
    private var ready = false
    private var ssidPickTouched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.level_map)
        title = S("Level map")
        map = findViewById(R.id.level_map)
        levelTitle = findViewById(R.id.level_title)
        levelPick = findViewById(R.id.level_pick)
        legend = findViewById(R.id.legend)
        detail = findViewById(R.id.detail)
        map.follow = false
        map.onSample = { detail.text = formatSample(it) }
        findViewById<Button>(R.id.fit).apply {
            text = S("Fit")
            setOnClickListener { map.fit() }
        }
        buildFilters()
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
            val bytes = try {
                val library = WalkLibrary(this)
                val item = library.list().firstOrNull { it.key == key }
                if (item == null) null else library.readBytes(item)
            } catch (_: Exception) {
                null
            }
            val parsed = if (bytes == null) null else parseWalkText(bytes.toString(Charsets.UTF_8))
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
        io.shutdown()
        super.onDestroy()
    }

    private fun showLines(parsed: List<RecordedLine>) {
        lines = parsed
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
        val heard = heardChoices(lines, WalkSettings.hiddenSsids(this), WalkSettings.hiddenBssids(this))
        radios = heard.radios
        ready = false
        ssidPick.adapter = spinner(heard.ssids)
        bssidPick.adapter = spinner(heard.radios.map { radioLabel(it) })
        ready = true
        render()
    }

    private fun render() {
        if (!ready) return
        val level = selectedLevel()
        val thresholds = WalkSettings.thresholds(this)
        legend.text = legendText(thresholds)
        if (level == null) {
            levelTitle.text = S("Level")
            map.show(LevelDrawing.EMPTY, thresholds)
            return
        }
        val choice = levels.first { it.id == level }
        levelTitle.text = levelCaption(choice)
        if (spanLevel != level) {
            val switched = spanLevel != null
            spanLevel = level
            span = timeSpan(lines, level)
            timeFrom.progress = 0
            timeTo.progress = 1000
            if (switched) map.resetGesture()
        }
        val drawing = drawLevel(lines, level, query())
        map.show(drawing, thresholds)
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
        bssidPick.onItemSelectedListener = changeListener { render() }
        (bssidBlock as LinearLayout).addView(caption(S("BSSID")))
        (bssidBlock as LinearLayout).addView(bssidPick)
        parent.addView(bssidBlock)
        modePick.onItemSelectedListener = changeListener {
            selectedModeVisibility()
            render()
        }
        selectedModeVisibility()
        parent.addView(caption(S("Band")))
        bandPick = spinnerView(listOf(S("All bands"), S("2.4 GHz"), S("5 GHz"), S("6 GHz")))
        bandPick.onItemSelectedListener = changeListener { render() }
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
    }

    private fun checks(parent: LinearLayout, labels: List<String>): List<CheckBox> {
        val boxes = ArrayList<CheckBox>()
        for (label in labels) {
            val box = CheckBox(this)
            box.text = label
            box.setOnCheckedChangeListener { _, _ -> if (ready) render() }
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
            if (ready) render()
        }
    }

    private fun seekRedraw() = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            if (ready && fromUser) render()
        }

        override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
        override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
    }

    private fun levelCaption(choice: LevelChoice): String {
        val name = choice.label?.takeIf { it.isNotBlank() } ?: choice.id
        return S("Level %1\$s", name)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_KEY = "walk_key"
        private val WIDTHS = listOf("20", "40", "80", "160", "80+80", "320")
        private val GENERATIONS = listOf("legacy", "11n", "11ac", "11ax", "11ad", "11be")
    }
}
