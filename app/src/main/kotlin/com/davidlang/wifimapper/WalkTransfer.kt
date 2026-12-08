package com.davidlang.wifimapper

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import androidx.core.content.FileProvider
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Share, delete, import, and the walk list. Review owns these controls. */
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

    fun share() {
        val chosen = items.filter { it.key in selected }
        if (chosen.isEmpty()) {
            onNote(S("Select a walk to share."))
            return
        }
        val library = WalkLibrary(activity)
        io.execute {
            try {
                val dir = File(activity.cacheDir, "share")
                dir.mkdirs()
                val payload = if (chosen.size == 1) {
                    val bytes = library.readBytes(chosen[0]) ?: throw IllegalStateException("empty")
                    val track = library.readTrack(chosen[0])
                    val wm = entryName(chosen[0])
                    if (track == null) {
                        val file = File(dir, wm)
                        file.writeBytes(bytes)
                        file to "application/octet-stream"
                    } else {
                        val file = File(dir, shareZipName(listOf(wm)))
                        ZipOutputStream(file.outputStream()).use { zip ->
                            zip.putNextEntry(ZipEntry(wm))
                            zip.write(bytes)
                            zip.closeEntry()
                            zip.putNextEntry(ZipEntry(trackNameOf(wm)))
                            zip.write(track)
                            zip.closeEntry()
                        }
                        file to "application/zip"
                    }
                } else {
                    val names = chosen.map { entryName(it) }
                    val file = File(dir, shareZipName(names))
                    ZipOutputStream(file.outputStream()).use { zip ->
                        val used = HashSet<String>()
                        for (item in chosen) {
                            val bytes = library.readBytes(item) ?: continue
                            var name = entryName(item)
                            var n = 2
                            while (!used.add(name)) {
                                name = entryName(item).removeSuffix(".wm") + "_$n.wm"
                                n += 1
                            }
                            zip.putNextEntry(ZipEntry(name))
                            zip.write(bytes)
                            zip.closeEntry()
                            val track = library.readTrack(item)
                            if (track != null) {
                                zip.putNextEntry(ZipEntry(trackNameOf(name)))
                                zip.write(track)
                                zip.closeEntry()
                            }
                        }
                    }
                    file to "application/zip"
                }
                activity.runOnUiThread {
                    if (activity.isDestroyed) return@runOnUiThread
                    val uri = FileProvider.getUriForFile(activity, activity.packageName + ".files", payload.first)
                    val send = Intent(Intent.ACTION_SEND)
                    send.type = payload.second
                    send.putExtra(Intent.EXTRA_STREAM, uri)
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    activity.startActivity(Intent.createChooser(send, S("Share")))
                }
            } catch (_: Exception) {
                activity.runOnUiThread {
                    if (!activity.isDestroyed) onNote(S("Could not write that file."))
                }
            }
        }
    }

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

    fun import() {
        if (!needRecordingFolder(activity)) return
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        intent.type = "*/*"
        activity.startActivityForResult(intent, REQ_IMPORT)
    }

    fun chooseFolder() {
        PhoneFolder.ask(activity)
    }

    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?, walks: LinearLayout): Boolean {
        if (requestCode != REQ_IMPORT && requestCode != REQ_TREE) return false
        if (resultCode != Activity.RESULT_OK) return true
        val uri = data?.data ?: return true
        if (requestCode == REQ_TREE) {
            refresh(walks)
        } else {
            ingest(uri, walks)
        }
        return true
    }

    fun ingest(uri: Uri, walks: LinearLayout) {
        if (!needRecordingFolder(activity)) return
        val name = displayName(uri)
        io.execute {
            try {
                val bytes = activity.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes == null) {
                    activity.runOnUiThread {
                        if (!activity.isDestroyed) onNote(S("Could not read that file."))
                    }
                    return@execute
                }
                WalkLibrary(activity).import(name, bytes)
                activity.runOnUiThread {
                    if (!activity.isDestroyed) refresh(walks)
                }
            } catch (_: Exception) {
                activity.runOnUiThread {
                    if (!activity.isDestroyed) onNote(S("Could not read that file."))
                }
            }
        }
    }

    private fun displayName(uri: Uri): String {
        val cursor = activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        cursor?.use {
            if (it.moveToFirst()) {
                val name = it.getString(0)
                if (!name.isNullOrBlank()) return name
            }
        }
        return uri.lastPathSegment ?: "walk.wm"
    }

    private fun editTitle(item: WalkItem, walks: LinearLayout) {
        val input = android.widget.EditText(activity)
        input.setText(item.label)
        input.hint = S("List title")
        android.app.AlertDialog.Builder(activity)
            .setTitle(S("Title"))
            .setView(input)
            .setPositiveButton(S("Save")) { _, _ ->
                WalkLibrary(activity).setTitle(item.key, input.text?.toString())
                refresh(walks)
            }
            .setNegativeButton(S("Cancel"), null)
            .show()
    }

    private fun entryName(item: WalkItem): String {
        val name = item.fileName.ifBlank { item.label }
        return if (name.lowercase().endsWith(".wm")) name else "$name.wm"
    }

    companion object {
        const val REQ_IMPORT = 3
        const val REQ_TREE = 5
    }
}

internal fun Activity.wireWalkButtons(transfer: WalkTransfer, walks: LinearLayout) {
    findViewById<Button>(R.id.export_run).apply {
        text = S("Share")
        styleTonal()
        setOnClickListener { transfer.share() }
    }
    findViewById<Button>(R.id.delete_walks).apply {
        text = S("Delete")
        styleDanger()
        setOnClickListener { transfer.delete(walks) }
    }
    findViewById<Button>(R.id.import_run).apply {
        text = S("Import")
        styleTonal()
        setOnClickListener { transfer.import() }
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
