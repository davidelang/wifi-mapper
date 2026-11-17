package com.davidlang.wifimapper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class FloorMeta(
    val transform: Similarity,
    val pins: List<Pair<Double, Double>>,
    val hidden: Boolean,
    /** Run id when the pins were saved from that walk's own picture. Omitted for a venue frame. */
    val sourceRun: String? = null,
    /** `ar:<generation>`, `steps`, or `gps` for a walk save. Omitted for a venue save and for an old file. */
    val frame: String? = null,
) {
    fun toJson(): JSONObject {
        val pinsJson = JSONArray()
        for (pin in pins) {
            pinsJson.put(JSONObject().put("x", pin.first).put("y", pin.second))
        }
        val obj = JSONObject()
            .put("tx", transform.tx)
            .put("ty", transform.ty)
            .put("radians", transform.radians)
            .put("scale", transform.scale)
            .put("hidden", hidden)
            .put("pins", pinsJson)
        val run = sourceRun?.takeIf { it.isNotEmpty() }
        if (run != null) obj.put("source_run", run)
        val named = frame?.takeIf { it.isNotEmpty() }
        if (named != null) obj.put("frame", named)
        return obj
    }

    companion object {
        fun parse(text: String): FloorMeta {
            val o = JSONObject(text)
            val pins = ArrayList<Pair<Double, Double>>()
            if (o.has("pins")) {
                val arr = o.getJSONArray("pins")
                for (i in 0 until arr.length()) {
                    val pin = arr.getJSONObject(i)
                    pins += pin.getDouble("x") to pin.getDouble("y")
                }
            }
            return FloorMeta(
                transform = Similarity(
                    tx = o.optDouble("tx", 0.0),
                    ty = o.optDouble("ty", 0.0),
                    radians = o.optDouble("radians", 0.0),
                    scale = o.optDouble("scale", 1.0),
                ),
                pins = pins,
                hidden = o.optBoolean("hidden", false),
                sourceRun = o.optStringOrNull("source_run")?.takeIf { it.isNotEmpty() },
                frame = o.optStringOrNull("frame")?.takeIf { it.isNotEmpty() },
            )
        }
    }
}

/** The picture on screen. A venue similarity is the level frame. Otherwise the walk's own picture. */
enum class FloorPicture { OWN, VENUE }

/**
 * A venue similarity shows the stored transform, including a floor saved from another walk.
 * The walk's own picture shows it for the named stretch only.
 * An old file with source_run and no frame is that source's first positioned stretch.
 * The walk similarity is not applied to the image.
 */
fun floorShownInPicture(
    sourceRun: String?,
    picture: FloorPicture,
    walkRunId: String,
    frame: String? = null,
    active: StretchKey? = null,
    lines: List<RecordedLine> = emptyList(),
    levelId: String? = null,
): Boolean {
    if (picture == FloorPicture.VENUE) return true
    val saved = sourceRun?.takeIf { it.isNotEmpty() } ?: return false
    if (active == null && frame.isNullOrEmpty() && lines.isEmpty()) return saved == walkRunId
    val level = levelId ?: active?.levelId
    if (level == null) return frame.isNullOrEmpty() && saved == walkRunId
    val savedKey = if (frame.isNullOrEmpty()) {
        positionedStretches(lines).firstOrNull { it.levelId == level && it.sourceRun == saved }
    } else {
        StretchKey(saved, level, frame)
    } ?: return false
    val current = if (active != null && active.levelId == level) {
        active
    } else {
        positionedStretches(lines).firstOrNull { it.levelId == level }
    } ?: return false
    return current == savedKey
}

/** A nudge rewrites the file only when the image is already in this picture. */
fun floorNudgeWrites(
    sourceRun: String?,
    picture: FloorPicture,
    walkRunId: String,
    frame: String? = null,
    active: StretchKey? = null,
    lines: List<RecordedLine> = emptyList(),
    levelId: String? = null,
): Boolean {
    return floorShownInPicture(sourceRun, picture, walkRunId, frame, active, lines, levelId)
}

/**
 * A pin writes when the image is in this picture, or when a venue similarity
 * is on screen so the new pins are stored in that level frame.
 * Pins are not saved from another walk's own picture.
 */
fun floorPinWrites(
    sourceRun: String?,
    picture: FloorPicture,
    walkRunId: String,
    frame: String? = null,
    active: StretchKey? = null,
    lines: List<RecordedLine> = emptyList(),
    levelId: String? = null,
): Boolean {
    if (picture == FloorPicture.VENUE) return true
    return floorShownInPicture(sourceRun, picture, walkRunId, frame, active, lines, levelId)
}

/** Null omits `source_run`. A venue picture stores pins in the venue frame. */
fun floorSourceRunForPicture(picture: FloorPicture, walkRunId: String): String? {
    if (picture == FloorPicture.VENUE) return null
    return walkRunId.takeIf { it.isNotEmpty() }
}

/** The floor image stays on this phone. It is not written into the walk file. */
object FloorPlans {
    fun load(context: Context, levelId: String): Pair<Bitmap, FloorMeta>? {
        val image = imageFile(context, levelId)
        if (!image.isFile) return null
        val bytes = image.readBytes()
        val bitmap = decode(bytes) ?: return null
        val metaFile = metaFile(context, levelId)
        val meta = if (metaFile.isFile) {
            try {
                FloorMeta.parse(metaFile.readText(Charsets.UTF_8))
            } catch (_: Exception) {
                FloorMeta(initialImageSimilarity(bitmap.width), emptyList(), false)
            }
        } else {
            FloorMeta(initialImageSimilarity(bitmap.width), emptyList(), false)
        }
        return bitmap to meta
    }

    fun saveImage(context: Context, levelId: String, bytes: ByteArray): Bitmap? {
        val bitmap = decode(bytes) ?: return null
        val image = imageFile(context, levelId)
        image.parentFile?.mkdirs()
        image.writeBytes(bytes)
        return bitmap
    }

    fun saveMeta(context: Context, levelId: String, meta: FloorMeta) {
        val file = metaFile(context, levelId)
        file.parentFile?.mkdirs()
        file.writeText(meta.toJson().toString(), Charsets.UTF_8)
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > 2048 || bounds.outHeight / sample > 2048) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun imageFile(context: Context, levelId: String): File {
        return File(dir(context), safe(levelId) + ".img")
    }

    private fun metaFile(context: Context, levelId: String): File {
        return File(dir(context), safe(levelId) + ".json")
    }

    private fun dir(context: Context): File = File(context.filesDir, "floorplans")

    private fun safe(levelId: String): String = levelId.replace(Regex("[^A-Za-z0-9._-]"), "_")
}
