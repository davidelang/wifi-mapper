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
) {
    fun toJson(): JSONObject {
        val pinsJson = JSONArray()
        for (pin in pins) {
            pinsJson.put(JSONObject().put("x", pin.first).put("y", pin.second))
        }
        return JSONObject()
            .put("tx", transform.tx)
            .put("ty", transform.ty)
            .put("radians", transform.radians)
            .put("scale", transform.scale)
            .put("hidden", hidden)
            .put("pins", pinsJson)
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
            )
        }
    }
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
