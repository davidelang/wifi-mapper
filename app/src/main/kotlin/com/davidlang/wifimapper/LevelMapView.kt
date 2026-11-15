package com.davidlang.wifimapper

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Blank canvas. Blobs are world-sized. The path is a thin line in the same frame only. */
class LevelMapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    var follow: Boolean = false
        set(value) {
            val turnOn = value && !field
            field = value
            if (turnOn) {
                panX = 0f
                panY = 0f
            }
            invalidate()
        }

    var onSample: ((MapSample) -> Unit)? = null
    var onNavigated: (() -> Unit)? = null

    private var drawing: LevelDrawing = LevelDrawing.EMPTY
    private var thresholds: RssiThresholds = RssiThresholds()
    private var userScale = 1f
    private var panX = 0f
    private var panY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var moved = false
    private var scaled = false

    private val blob = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = Color.rgb(66, 66, 66)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(21, 101, 192)
    }
    private val scaleDetector = ScaleGestureDetector(context, ScaleListener())

    init {
        isClickable = true
    }

    fun show(next: LevelDrawing, nextThresholds: RssiThresholds) {
        drawing = next
        thresholds = nextThresholds
        invalidate()
    }

    fun fit() {
        userScale = 1f
        panX = 0f
        panY = 0f
        if (follow) follow = false else invalidate()
    }

    /** Level switches use a new frame. Keep follow as it is. */
    fun resetGesture() {
        userScale = 1f
        panX = 0f
        panY = 0f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.WHITE)
        val samples = drawing.samples
        if (samples.isEmpty() || width < 2 || height < 2) return
        val transform = transform(samples)
        for (sample in samples) {
            val rssi = sample.blobRssi ?: continue
            val (sx, sy) = transform.toScreen(sample.x, sample.y)
            blob.color = blobColor(rssiColor(rssi, thresholds))
            canvas.drawCircle(sx, sy, transform.scale * BLOB_RADIUS_M, blob)
        }
        for (path in drawing.paths) {
            if (path.size < 2) continue
            for (i in 1 until path.size) {
                val a = samples[path[i - 1]]
                val b = samples[path[i]]
                val (x1, y1) = transform.toScreen(a.x, a.y)
                val (x2, y2) = transform.toScreen(b.x, b.y)
                canvas.drawLine(x1, y1, x2, y2, line)
            }
        }
        val last = samples.last()
        val (dx, dy) = transform.toScreen(last.x, last.y)
        canvas.drawCircle(dx, dy, dp(5f), dot)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
                moved = false
                scaled = false
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!scaleDetector.isInProgress && event.pointerCount == 1) {
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    if (abs(dx) + abs(dy) > dp(4f)) moved = true
                    if (moved) {
                        stopFollowing()
                        panX += dx
                        panY += dy
                        invalidate()
                    }
                    lastX = event.x
                    lastY = event.y
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!moved && !scaled) pick(event.x, event.y)
            }
        }
        return true
    }

    private fun stopFollowing() {
        if (!follow) return
        panX = 0f
        panY = 0f
        follow = false
        onNavigated?.invoke()
    }

    private fun pick(sx: Float, sy: Float) {
        val samples = drawing.samples
        if (samples.isEmpty()) return
        val transform = transform(samples)
        var best = -1
        var bestD = Float.POSITIVE_INFINITY
        for (i in samples.indices) {
            val (x, y) = transform.toScreen(samples[i].x, samples[i].y)
            val reach = if (samples[i].blobRssi != null) {
                max(dp(28f), transform.scale * BLOB_RADIUS_M)
            } else {
                dp(28f)
            }
            val distance = hypot(x - sx, y - sy)
            if (distance <= reach && distance < bestD) {
                bestD = distance
                best = i
            }
        }
        if (best >= 0) onSample?.invoke(samples[best])
    }

    private fun transform(samples: List<MapSample>): Xform {
        var minX = samples[0].x
        var maxX = samples[0].x
        var minY = samples[0].y
        var maxY = samples[0].y
        for (sample in samples) {
            if (sample.x < minX) minX = sample.x
            if (sample.x > maxX) maxX = sample.x
            if (sample.y < minY) minY = sample.y
            if (sample.y > maxY) maxY = sample.y
        }
        val spanX = maxX - minX
        val spanY = maxY - minY
        val pad = dp(24f)
        val fit = if (spanX < 0.5 && spanY < 0.5) {
            dp(48f)
        } else {
            val sx = max(spanX, 0.5)
            val sy = max(spanY, 0.5)
            min((width - pad * 2) / sx, (height - pad * 2) / sy).toFloat()
        }
        val scale = fit * userScale
        val last = samples.last()
        return if (follow) {
            Xform(scale, last.x, last.y, width / 2f, height / 2f)
        } else {
            Xform(scale, (minX + maxX) / 2.0, (minY + maxY) / 2.0, width / 2f + panX, height / 2f + panY)
        }
    }

    private fun blobColor(name: String): Int {
        val rgb = when (name) {
            "green" -> 0x2E7D32
            "yellow" -> 0xF9A825
            "orange" -> 0xEF6C00
            else -> 0xC62828
        }
        return (0xA0 shl 24) or rgb
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private inner class ScaleListener : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            scaled = true
            stopFollowing()
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            userScale = (userScale * detector.scaleFactor).coerceIn(0.25f, 20f)
            invalidate()
            return true
        }
    }

    private class Xform(
        val scale: Float,
        val originX: Double,
        val originY: Double,
        val cx: Float,
        val cy: Float,
    ) {
        fun toScreen(x: Double, y: Double): Pair<Float, Float> {
            val sx = cx + ((x - originX) * scale).toFloat()
            val sy = cy - ((y - originY) * scale).toFloat()
            return sx to sy
        }
    }

    companion object {
        private const val BLOB_RADIUS_M = 1.2f
    }
}
