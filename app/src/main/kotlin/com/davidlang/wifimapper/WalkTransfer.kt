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
                    row.addView(box)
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
            var unlisted = false
            var busy = false
            for (item in chosen) {
                when (library.delete(item, open)) {
                    "unlisted" -> unlisted = true
                    "busy" -> busy = true
                }
            }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                when {
                    busy -> onNote(S("Stop the run before deleting it."))
                    unlisted -> onNote(S("That file stays where it is. It was removed from this list."))
                }
                selected.clear()
                refresh(walks)
            }
        }
    }

    fun import() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        intent.type = "*/*"
        activity.startActivityForResult(intent, REQ_IMPORT)
    }

    fun chooseFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        activity.startActivityForResult(intent, REQ_TREE)
    }

    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?, walks: LinearLayout): Boolean {
        if (requestCode != REQ_IMPORT && requestCode != REQ_TREE) return false
        if (resultCode != Activity.RESULT_OK) return true
        val uri = data?.data ?: return true
        if (requestCode == REQ_TREE) {
            try {
                activity.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
            }
            WalkLibrary(activity).setTree(uri.toString())
            refresh(walks)
        } else {
            ingest(uri, walks)
        }
        return true
    }

    fun ingest(uri: Uri, walks: LinearLayout) {
        val name = displayName(uri)
        val app = activity.application as WifiMapperApp
        io.execute {
            try {
                val bytes = activity.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes == null) {
                    activity.runOnUiThread {
                        if (!activity.isDestroyed) onNote(S("Could not read that file."))
                    }
                    return@execute
                }
                WalkLibrary(activity).import(name, bytes) { dest, data ->
                    app.recorder.importFile(data, dest)
                }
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

    private fun shareName(label: String, zip: Boolean): String {
        val cleaned = label.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').ifEmpty { "walk" }
        if (zip) return "walks.zip"
        val lower = cleaned.lowercase()
        if (lower.endsWith(".wm") || lower.endsWith(".zip") || lower.endsWith(".track")) return cleaned
        return "$cleaned.wm"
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
