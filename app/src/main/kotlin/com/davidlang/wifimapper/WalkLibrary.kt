package com.davidlang.wifimapper

import android.content.Context
import java.io.File
import java.time.ZoneId

data class WalkItem(
    val key: String,
    val label: String,
    val appFile: File?,
    val documentUri: String?,
    val zipEntry: String?,
    val venueGroup: String = "",
    val startedMs: Long = 0L,
    val fileName: String = appFile?.name ?: label,
)

/** Walks in the folder granted on this phone. The key of a recorded walk is its run id. */
class WalkLibrary(private val context: Context) {
    private val app: WifiMapperApp
        get() = context.applicationContext as WifiMapperApp

    fun list(): List<WalkItem> {
        val rows = app.runs.listed()
        val items = rows.map { (id, row) ->
            val file = app.runs.file(id)
            val label = row.title?.takeIf { it.isNotBlank() } ?: row.file
            WalkItem(
                key = id,
                label = label,
                appFile = file,
                documentUri = null,
                zipEntry = null,
                venueGroup = row.group(),
                startedMs = row.startedMs,
                fileName = row.file,
            )
        }
        return sortWalkItems(items, WalkSettings.walkListOrder(context))
    }

    fun setTitle(key: String, title: String?) {
        if (app.recorder.writeTitle(key, title)) return
        app.runs.setTitle(key, title)
    }

    /** One combined walk, written once into the granted folder. */
    fun storeLines(displayName: String, lines: List<RecordedLine>): File {
        val file = app.runs.storeCombined(
            lines,
            WalkSettings.walkNameFormat(context),
            ZoneId.systemDefault(),
            displayName,
        )
        app.recorder.adoptLevels(lines)
        return file
    }

    /** Deletes the document in the granted folder. A recording that is open stays. */
    fun delete(item: WalkItem, openFile: File?): String {
        val openId = app.recorder.openRunId
        if (openId != null && item.key == openId) return "busy"
        if (openFile != null && item.appFile != null && item.appFile.absolutePath == openFile.absolutePath) return "busy"
        if (!app.runs.live() || !app.runs.documentExists(item.key)) return "missing"
        app.runs.deleteDocument(item.key)
        app.runs.attemptsFile(item.key).delete()
        return "deleted"
    }

    fun readTrack(item: WalkItem): ByteArray? {
        if (app.runs.live()) return app.runs.readTrackBytes(item.key)
        val file = item.appFile ?: return null
        val track = trackFileFor(file)
        return if (track.isFile) track.readBytes() else null
    }

    fun readBytes(item: WalkItem): ByteArray? {
        if (app.runs.live() && app.runs.documentExists(item.key)) return app.runs.readBytes(item.key)
        val file = item.appFile
        return if (file != null && file.isFile) file.readBytes() else null
    }
}
