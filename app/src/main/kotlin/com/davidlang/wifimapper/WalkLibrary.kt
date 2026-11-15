package com.davidlang.wifimapper

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.zip.ZipInputStream

data class WalkItem(
    val key: String,
    val label: String,
    val appFile: File?,
    val documentUri: String?,
    val zipEntry: String?,
)

/** Walks this app recorded or imported, plus walks in a folder the user granted. */
class WalkLibrary(private val context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val runs = File(context.filesDir, "runs")
    private val imports = File(context.filesDir, "imports")
    private val namesFile = File(imports, "names.json")

    fun treeUri(): String? = prefs.getString(TREE, null)

    fun setTree(uri: String) {
        prefs.edit().putString(TREE, uri).apply()
    }

    fun list(): List<WalkItem> {
        val hidden = hidden()
        val names = readNames()
        val out = ArrayList<WalkItem>()
        for (file in walkFiles(runs) + walkFiles(imports)) {
            val key = "file:" + file.absolutePath
            if (key in hidden) continue
            out.add(WalkItem(key, names[file.name] ?: file.name, file, null, null))
        }
        val tree = treeUri()
        if (tree != null) {
            try {
                out.addAll(listTree(Uri.parse(tree), hidden))
            } catch (_: Exception) {
            }
        }
        return out
    }

    fun import(displayName: String, bytes: ByteArray, store: (File, ByteArray) -> Unit) {
        imports.mkdirs()
        val lower = displayName.lowercase()
        if (lower.endsWith(".zip")) {
            ZipInputStream(bytes.inputStream()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val name = entry.name
                    if (!entry.isDirectory && isWalkName(name) && !name.startsWith("__MACOSX")) {
                        val body = zip.readBytes()
                        if (parseWalkText(body.toString(Charsets.UTF_8)).isNotEmpty()) {
                            val dest = File(imports, UUID.randomUUID().toString() + ".jsonl")
                            store(dest, body)
                            remember(dest.name, displayName + " / " + name.substringAfterLast('/'))
                        }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
            return
        }
        val ext = if (lower.endsWith(".json")) ".json" else ".jsonl"
        val dest = File(imports, UUID.randomUUID().toString() + ext)
        store(dest, bytes)
        remember(dest.name, displayName)
    }

    /** Deletes an app copy. A file that only lives outside the app is removed from the list only. */
    fun delete(item: WalkItem, openFile: File?): String {
        val file = item.appFile
        if (file != null) {
            if (openFile != null && file.absolutePath == openFile.absolutePath) return "busy"
            val root = context.filesDir.absolutePath
            if (!file.absolutePath.startsWith(root)) return "unlisted"
            file.delete()
            return "deleted"
        }
        val hidden = hidden().toMutableSet()
        hidden.add(item.key)
        prefs.edit().putStringSet(HIDDEN, hidden).apply()
        return "unlisted"
    }

    fun readBytes(item: WalkItem): ByteArray? {
        item.appFile?.let { return if (it.isFile) it.readBytes() else null }
        val uri = item.documentUri ?: return null
        val parsed = Uri.parse(uri)
        val entry = item.zipEntry
        val bytes = context.contentResolver.openInputStream(parsed)?.use { it.readBytes() } ?: return null
        if (entry == null) return bytes
        ZipInputStream(bytes.inputStream()).use { zip ->
            var next = zip.nextEntry
            while (next != null) {
                if (next.name == entry) return zip.readBytes()
                zip.closeEntry()
                next = zip.nextEntry
            }
        }
        return null
    }

    private fun listTree(tree: Uri, hidden: Set<String>): List<WalkItem> {
        val root = DocumentsContract.getTreeDocumentId(tree)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, root)
        val cursor = context.contentResolver.query(
            children,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            ),
            null,
            null,
            null,
        ) ?: return emptyList()
        val out = ArrayList<WalkItem>()
        cursor.use {
            val idCol = it.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameCol = it.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            while (it.moveToNext()) {
                val docId = if (idCol >= 0) it.getString(idCol) else continue
                val name = if (nameCol >= 0) it.getString(nameCol) ?: docId else docId
                val doc = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString()
                val lower = name.lowercase()
                if (isWalkName(lower)) {
                    val key = "tree:$doc"
                    if (key !in hidden) out.add(WalkItem(key, name, null, doc, null))
                } else if (lower.endsWith(".zip")) {
                    val bytes = context.contentResolver.openInputStream(Uri.parse(doc))?.use { stream -> stream.readBytes() }
                        ?: continue
                    for (entry in listWalkNames(name, bytes)) {
                        val key = "tree:$doc:$entry"
                        if (key in hidden) continue
                        out.add(WalkItem(key, name + " / " + entry.substringAfterLast('/'), null, doc, entry))
                    }
                }
            }
        }
        return out
    }

    private fun walkFiles(dir: File): List<File> {
        val found = dir.listFiles() ?: return emptyList()
        return found.filter { it.isFile && isWalkName(it.name) }.sortedBy { it.name }
    }

    private fun hidden(): Set<String> = prefs.getStringSet(HIDDEN, emptySet()) ?: emptySet()

    private fun readNames(): Map<String, String> {
        if (!namesFile.isFile) return emptyMap()
        return try {
            val o = JSONObject(namesFile.readText(Charsets.UTF_8))
            val map = linkedMapOf<String, String>()
            val keys = o.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                map[key] = o.getString(key)
            }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun remember(stored: String, display: String) {
        val map = readNames().toMutableMap()
        map[stored] = display
        val o = JSONObject()
        for ((key, value) in map) o.put(key, value)
        imports.mkdirs()
        namesFile.writeText(o.toString(), Charsets.UTF_8)
    }

    companion object {
        private const val PREFS = "walk_library"
        private const val TREE = "tree"
        private const val HIDDEN = "hidden"
    }
}
