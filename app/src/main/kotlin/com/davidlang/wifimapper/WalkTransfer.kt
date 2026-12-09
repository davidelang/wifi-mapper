package com.davidlang.wifimapper

import android.app.Activity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import java.util.concurrent.ExecutorService

/** Delete and the walk list. Review owns these controls. */
internal class WalkTransfer(
    private val activity: Activity,
    private val io: ExecutorService,
    private val onNote: (String) -> Unit,
) {
    var items: List<WalkItem> = emptyList()
        private set
    private val selected = HashSet<String>()
    private var listGen = 0

    fun refresh(walks: LinearLayout) {
        val gen = ++listGen
        val library = WalkLibrary(activity)
        io.execute {
            val listed = try {
                library.list()
            } catch (_: Exception) {
                emptyList()
            }
            activity.runOnUiThread {
                if (gen != listGen || activity.isDestroyed) return@runOnUiThread
                items = listed
                walks.removeAllViews()
                for (item in listed) {
                    val row = LinearLayout(activity)
                    row.orientation = LinearLayout.HORIZONTAL
                    row.gravity = android.view.Gravity.CENTER_VERTICAL
                    val rowLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    rowLp.topMargin = (4 * activity.resources.displayMetrics.density).toInt()
                    rowLp.bottomMargin = (4 * activity.resources.displayMetrics.density).toInt()
                    row.layoutParams = rowLp
                    val box = CheckBox(activity)
                    box.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    box.text = item.label
                    box.textSize = 15f
                    box.setTextColor(UiColors.TEXT_PRIMARY)
                    box.isChecked = item.key in selected
                    box.setOnCheckedChangeListener { _, checked ->
                        if (checked) selected.add(item.key) else selected.remove(item.key)
                    }
                    val open = Button(activity)
                    open.text = S("Open")
                    open.stylePrimary()
                    open.setOnClickListener { onOpen?.invoke(item) }
                    val title = Button(activity)
                    title.text = S("Title")
                    title.styleTonal()
                    title.setOnClickListener { editTitle(item, walks) }
                    row.addView(box)
                    row.addView(title)
                    row.addView(open)
                    walks.addView(row)
                }
            }
        }
    }

    var onOpen: ((WalkItem) -> Unit)? = null

    fun delete(walks: LinearLayout) {
        val chosen = items.filter { it.key in selected }
        if (chosen.isEmpty()) return
        val app = activity.application as WifiMapperApp
        val open = app.recorder.openRunId?.let { app.runs.file(it) }
        val library = WalkLibrary(activity)
        io.execute {
            var missing = false
            var busy = false
            for (item in chosen) {
                when (library.delete(item, open)) {
                    "missing" -> missing = true
                    "busy" -> busy = true
                }
            }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                when {
                    busy -> onNote(S("Stop the run before deleting it."))
                    missing -> onNote(S("That file is missing."))
                }
                selected.clear()
                refresh(walks)
            }
        }
    }

    fun chooseFolder() {
        PhoneFolder.ask(activity)
    }

    private fun editTitle(item: WalkItem, walks: LinearLayout) {
        val input = android.widget.EditText(activity)
        input.setText(item.label)
        input.hint = S("List title")
        android.app.AlertDialog.Builder(activity)
            .setTitle(S("Title"))
            .setView(input)
            .setPositiveButton(S("Save")) { _, _ ->
                val text = input.text?.toString()
                io.execute {
                    WalkLibrary(activity).setTitle(item.key, text)
                    activity.runOnUiThread {
                        if (!activity.isDestroyed) refresh(walks)
                    }
                }
            }
            .setNegativeButton(S("Cancel"), null)
            .show()
    }
}

internal fun Activity.wireWalkButtons(transfer: WalkTransfer, walks: LinearLayout) {
    findViewById<Button>(R.id.delete_walks).apply {
        text = S("Delete")
        styleDanger()
        setOnClickListener { transfer.delete(walks) }
    }
    findViewById<Button>(R.id.choose_folder).apply {
        text = S("Choose folder")
        styleTonal()
        setOnClickListener { transfer.chooseFolder() }
    }
    findViewById<View>(R.id.walks_caption).let { caption ->
        if (caption is android.widget.TextView) caption.text = S("Walks")
    }
}
