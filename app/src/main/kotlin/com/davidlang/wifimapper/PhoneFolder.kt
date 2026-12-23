package com.davidlang.wifimapper

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import com.davidlang.walkformat.Engine
import java.io.File

enum class FolderTake { OK, NOT_PHONE, FAILED }

object PhoneFolder {
    const val REQ = 47
    private const val PREFS = "walk_library"
    private const val FOLDER = "recording_folder"

    fun has(context: Context): Boolean = grantedUri(context) != null

    fun ask(activity: Activity) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        intent.addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
        )
        if (Build.VERSION.SDK_INT >= 26) {
            val documents = DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents",
                "primary:Documents",
            )
            intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, documents)
        }
        activity.startActivityForResult(intent, REQ)
    }

    fun onThisPhone(uri: Uri): Boolean {
        if (uri.authority != "com.android.externalstorage.documents") return false
        val id = try {
            DocumentsContract.getTreeDocumentId(uri)
        } catch (_: Exception) {
            return false
        }
        val volume = id.substringBefore(':')
        return volume.isNotEmpty()
    }

    fun restore(context: Context) {
        val uri = grantedUri(context) ?: return
        val app = context.applicationContext as WifiMapperApp
        bind(app, context, uri)
    }

    fun take(activity: Activity, uri: Uri): FolderTake {
        if (!onThisPhone(uri)) return FolderTake.NOT_PHONE
        return try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            activity.contentResolver.takePersistableUriPermission(uri, flags)
            prefs(activity).edit().putString(FOLDER, uri.toString()).apply()
            val app = activity.application as WifiMapperApp
            bind(app, activity, uri)
            FolderTake.OK
        } catch (_: Exception) {
            FolderTake.FAILED
        }
    }

    private fun bind(app: WifiMapperApp, context: Context, uri: Uri) {
        val folder = SafFolder(context, uri, DocumentsContract.getTreeDocumentId(uri), displayDir(uri))
        app.runs.bind(folder, folder.display)
        app.recorder.nameFormat = WalkSettings.walkNameFormat(context)
    }

    private fun grantedUri(context: Context): Uri? {
        val raw = prefs(context).getString(FOLDER, null) ?: return null
        val uri = Uri.parse(raw)
        val held = context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission && it.isWritePermission
        }
        return if (held && onThisPhone(uri)) uri else null
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun displayDir(uri: Uri): File {
        val id = DocumentsContract.getTreeDocumentId(uri)
        val volume = id.substringBefore(':')
        val rel = id.substringAfter(':', "")
        val root = when {
            volume.equals("primary", ignoreCase = true) -> Environment.getExternalStorageDirectory()
            volume.equals("home", ignoreCase = true) -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
            else -> File("/storage", volume)
        }
        return if (rel.isEmpty()) root else File(root, rel)
    }
}

fun needRecordingFolder(activity: Activity): Boolean {
    val app = activity.application as WifiMapperApp
    if (app.runs.live()) return true
    if (QaBridge.qa) return false
    PhoneFolder.ask(activity)
    return false
}

class SafFolder(
    private val context: Context,
    private val tree: Uri,
    private val parentId: String,
    val display: File,
) : FolderIo {
    private class Child(val uri: Uri, val directory: Boolean)

    private class FolderSnap(val children: Map<String, Child>, val fresh: Boolean)

    private val resolver get() = context.contentResolver
    private val childLock = Any()
    private var cached: LinkedHashMap<String, Child>? = null

    override fun live(): Boolean = true

    override fun file(name: String): File = File(display, name)

    override fun exists(name: String): Boolean {
        if (docExists(name)) return true
        return docExists("$name.save")
    }

    override fun list(suffix: String): List<String> {
        val loaded = snapshot(reload = true).children
        val out = LinkedHashSet<String>()
        for ((name, child) in loaded) {
            if (child.directory || name.endsWith(".tmp")) continue
            if (name.endsWith(".save")) {
                val live = name.removeSuffix(".save")
                if (suffix.isEmpty() || live.lowercase().endsWith(suffix.lowercase())) {
                    if (!docExists(live)) recoverSave(live)
                    out.add(live)
                }
                continue
            }
            if (suffix.isEmpty() || name.lowercase().endsWith(suffix.lowercase())) out.add(name)
        }
        return out.sorted()
    }

    override fun readBytes(name: String): ByteArray {
        if (!docExists(name) && docExists("$name.save")) recoverSave(name)
        childUri(name)?.let { uri ->
            return resolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
        }
        val save = "$name.save"
        val uri = childUri(save) ?: return ByteArray(0)
        return resolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
    }

    override fun writeBytes(name: String, bytes: ByteArray) {
        val uri = ensure(name, "application/octet-stream") ?: return
        resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) }
    }

    override fun readText(name: String): String? {
        if (!exists(name)) return null
        return try {
            readBytes(name).toString(Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    override fun writeText(name: String, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val tmp = "$name.tmp"
        val save = "$name.save"
        if (!writeBytesChecked(tmp, bytes)) {
            delete(tmp)
            return
        }
        if (rename(tmp, name)) {
            if (docExists(save)) delete(save)
            return
        }
        if (!docExists(name)) {
            if (docExists(save)) {
                if (rename(tmp, name)) delete(save)
                else delete(tmp)
            } else {
                delete(tmp)
            }
            return
        }
        delete(save)
        if (!rename(name, save)) {
            delete(tmp)
            return
        }
        if (rename(tmp, name)) {
            delete(save)
            return
        }
        rename(save, name)
        delete(tmp)
    }

    override fun delete(name: String) {
        val uri = childUri(name) ?: return
        try {
            if (DocumentsContract.deleteDocument(resolver, uri)) {
                synchronized(childLock) { cached?.remove(name) }
            }
        } catch (_: Exception) {
        }
    }

    override fun rename(from: String, to: String): Boolean {
        val uri = childUri(from) ?: return false
        return try {
            val next = DocumentsContract.renameDocument(resolver, uri, to) ?: return false
            synchronized(childLock) {
                val directory = cached?.get(from)?.directory == true
                cached?.remove(from)
                cached?.put(to, Child(next, directory))
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    override fun subdir(name: String): FolderIo {
        val uri = ensure(name, DocumentsContract.Document.MIME_TYPE_DIR) ?: return FileFolder(File(display, name))
        val id = DocumentsContract.getDocumentId(uri)
        return SafFolder(context, tree, id, File(display, name))
    }

    override fun openSession(wmName: String): WalkSession {
        val track = trackNameOf(wmName)
        return WalkSession(
            file(wmName),
            file(track),
            openOfficial = { header, key -> openHandle(wmName, header, key) },
            openTrack = { header, key -> openHandle(track, header, key) },
            officialPrefix = readPrefix(wmName),
            trackPrefix = readPrefix(track),
        )
    }

    override fun openReadFd(name: String): Int {
        val uri = childUri(name) ?: return -1
        val pfd = resolver.openFileDescriptor(uri, "r") ?: return -1
        return pfd.detachFd()
    }

    override fun readPrefix(name: String): ByteArray? {
        val uri = childUri(name) ?: return null
        return resolver.openInputStream(uri)?.use { input ->
            val buf = ByteArray(1024 * 1024)
            var got = 0
            while (got < buf.size) {
                val r = input.read(buf, got, buf.size - got)
                if (r < 0) break
                got += r
            }
            if (got == 0) null else buf.copyOf(got)
        }
    }

    private fun openHandle(name: String, header: String, key: String): Long {
        val uri = ensure(name, "application/octet-stream") ?: return -Engine.IO.toLong()
        val pfd = resolver.openFileDescriptor(uri, "rw") ?: return -Engine.IO.toLong()
        try {
            return Engine.openFd(pfd.fd, key, header, 0)
        } finally {
            pfd.close()
        }
    }

    private fun childUri(name: String): Uri? = snapshot(reload = false).children[name]?.uri

    private fun docExists(name: String): Boolean {
        val snap = snapshot(reload = false)
        val child = snap.children[name] ?: return false
        if (snap.fresh) return true
        return nameStillThere(name, child.uri)
    }

    private fun recoverSave(live: String) {
        val save = "$live.save"
        if (docExists(live) || !docExists(save)) return
        rename(save, live)
    }

    private fun writeBytesChecked(name: String, bytes: ByteArray): Boolean {
        writeBytes(name, bytes)
        return readBytes(name).contentEquals(bytes)
    }

    private fun nameStillThere(name: String, uri: Uri): Boolean {
        val found = try {
            resolver.query(
                uri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use false
                val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                if (nameCol < 0) return@use true
                val current = cursor.getString(nameCol)
                current == null || current == name
            } ?: false
        } catch (_: Exception) {
            false
        }
        if (!found) {
            synchronized(childLock) {
                if (cached?.get(name)?.uri == uri) cached?.remove(name)
            }
        }
        return found
    }

    private fun snapshot(reload: Boolean): FolderSnap {
        synchronized(childLock) {
            if (reload) cached = null
            val held = cached
            if (held != null) return FolderSnap(LinkedHashMap(held), fresh = false)
            val loaded = queryChildren()
            cached = loaded
            return FolderSnap(LinkedHashMap(loaded), fresh = true)
        }
    }

    private fun queryChildren(): LinkedHashMap<String, Child> {
        val loaded = LinkedHashMap<String, Child>()
        val queryUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val cursor = resolver.query(
            queryUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            ),
            null,
            null,
            null,
        ) ?: return loaded
        cursor.use {
            val idCol = it.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameCol = it.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeCol = it.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (it.moveToNext()) {
                val name = if (nameCol >= 0) it.getString(nameCol) else null
                val id = if (idCol >= 0) it.getString(idCol) else null
                if (name.isNullOrEmpty() || id.isNullOrEmpty()) continue
                val mime = if (mimeCol >= 0) it.getString(mimeCol) else null
                val directory = mime == DocumentsContract.Document.MIME_TYPE_DIR
                loaded[name] = Child(DocumentsContract.buildDocumentUriUsingTree(tree, id), directory)
            }
        }
        return loaded
    }

    private fun ensure(name: String, mime: String): Uri? {
        snapshot(reload = false).children[name]?.let { return it.uri }
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, parentId)
        val created = try {
            DocumentsContract.createDocument(resolver, parent, mime, name)
        } catch (_: Exception) {
            null
        } ?: return null
        val directory = mime == DocumentsContract.Document.MIME_TYPE_DIR
        synchronized(childLock) {
            val map = cached ?: LinkedHashMap()
            map[name] = Child(created, directory)
            cached = map
        }
        return created
    }
}
