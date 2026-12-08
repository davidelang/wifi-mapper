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
import java.time.ZoneId

enum class FolderTake { OK, NOT_PHONE, FAILED }

object PhoneFolder {
    const val REQ = 47
    private const val PREFS = "walk_library"
    private const val FOLDER = "recording_folder"
    private const val MIGRATED = "recording_migrated"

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
        if (volume.isEmpty() || volume.equals("home", ignoreCase = true)) return false
        return true
    }

    fun restore(context: Context) {
        val uri = grantedUri(context) ?: return
        val app = context.applicationContext as WifiMapperApp
        bind(app, context, uri)
        migrate(context, app)
    }

    fun take(activity: Activity, uri: Uri): FolderTake {
        if (!onThisPhone(uri)) return FolderTake.NOT_PHONE
        return try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            activity.contentResolver.takePersistableUriPermission(uri, flags)
            prefs(activity).edit().putString(FOLDER, uri.toString()).apply()
            val app = activity.application as WifiMapperApp
            bind(app, activity, uri)
            migrate(activity, app)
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

    private fun migrate(context: Context, app: WifiMapperApp) {
        if (!app.runs.live()) return
        if (app.recorder.openRunId != null) return
        if (prefs(context).getBoolean(MIGRATED, false)) return
        val landed = app.runs.importPrivate(
            File(context.filesDir, "runs"),
            File(context.filesDir, "imports"),
            File(context.filesDir, "venue"),
            File(File(context.filesDir, "imports"), "names.json"),
            WalkSettings.walkNameFormat(context),
            ZoneId.systemDefault(),
        )
        if (landed) prefs(context).edit().putBoolean(MIGRATED, true).apply()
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
        val root = if (volume.equals("primary", ignoreCase = true)) {
            Environment.getExternalStorageDirectory()
        } else {
            File("/storage", volume)
        }
        return if (rel.isEmpty()) root else File(root, rel)
    }
}

fun needRecordingFolder(activity: Activity): Boolean {
    val app = activity.application as WifiMapperApp
    if (app.runs.live()) return true
    PhoneFolder.ask(activity)
    return false
}

class SafFolder(
    private val context: Context,
    private val tree: Uri,
    private val parentId: String,
    val display: File,
) : FolderIo {
    private val resolver get() = context.contentResolver

    override fun live(): Boolean = true

    override fun file(name: String): File = File(display, name)

    override fun exists(name: String): Boolean = childUri(name) != null

    override fun list(suffix: String): List<String> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val cursor = resolver.query(
            children,
            arrayOf(
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            ),
            null,
            null,
            null,
        ) ?: return emptyList()
        val out = ArrayList<String>()
        cursor.use {
            val nameCol = it.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeCol = it.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (it.moveToNext()) {
                val mime = if (mimeCol >= 0) it.getString(mimeCol) else null
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                val name = if (nameCol >= 0) it.getString(nameCol) else continue
                if (name.isNullOrEmpty() || name.endsWith(".tmp")) continue
                if (suffix.isEmpty() || name.lowercase().endsWith(suffix.lowercase())) out.add(name)
            }
        }
        return out.sorted()
    }

    override fun readBytes(name: String): ByteArray {
        val uri = childUri(name) ?: return ByteArray(0)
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
        writeBytes(tmp, bytes)
        delete(name)
        if (!rename(tmp, name)) {
            writeBytes(name, bytes)
            delete(tmp)
        }
    }

    override fun delete(name: String) {
        val uri = childUri(name) ?: return
        try {
            DocumentsContract.deleteDocument(resolver, uri)
        } catch (_: Exception) {
        }
    }

    override fun rename(from: String, to: String): Boolean {
        val uri = childUri(from) ?: return false
        return try {
            DocumentsContract.renameDocument(resolver, uri, to) != null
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

    private fun childUri(name: String): Uri? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val cursor = resolver.query(
            children,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            ),
            null,
            null,
            null,
        ) ?: return null
        cursor.use {
            val idCol = it.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameCol = it.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            while (it.moveToNext()) {
                val found = if (nameCol >= 0) it.getString(nameCol) else null
                if (found == name && idCol >= 0) {
                    val id = it.getString(idCol) ?: continue
                    return DocumentsContract.buildDocumentUriUsingTree(tree, id)
                }
            }
        }
        return null
    }

    private fun ensure(name: String, mime: String): Uri? {
        childUri(name)?.let { return it }
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, parentId)
        return try {
            DocumentsContract.createDocument(resolver, parent, mime, name)
        } catch (_: Exception) {
            null
        }
    }
}
