package com.davidlang.wifimapper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Screen heading of map north after the drawing rotation [yawRad].
 * Null when the direction is missing, which draws the slash.
 */
internal fun compassScreenHeading(yawRad: Double?): Double? {
    if (yawRad == null || !yawRad.isFinite()) return null
    return atan2(sin(-yawRad), cos(-yawRad))
}

/** Blank canvas. Blobs are world-sized. The path is a thin line in the same frame only. */
class LevelMapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    enum class Gesture { PAN, MOVE_WALK, MOVE_PLAN, PIN }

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

    var gesture: Gesture = Gesture.PAN
    var onSample: ((MapSample) -> Unit)? = null
    var onEstimate: ((RadioEstimate) -> Unit)? = null
    var onNavigated: (() -> Unit)? = null
    var onLayerNudge: ((LayerNudge) -> Unit)? = null
    var onPin: ((Double, Double) -> Unit)? = null
    var compassHeading: Double? = null

    private var drawing: LevelDrawing = LevelDrawing.EMPTY
    private var overlay: LevelDrawing = LevelDrawing.EMPTY
    private var overlayTransform: Similarity = Similarity.IDENTITY
    private var floor: FloorOverlay? = null
    private var thresholds: RssiThresholds = RssiThresholds()
    private var markLast = true
    private var phone: Pair<Double, Double>? = null
    private var userScale = 1f
    private var fitScale = 1f
    private var panX = 0f
    private var panY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastSpan = 0f
    private var lastAngle = 0f
    private var moved = false
    private var scaled = false
    private var drawn: Xform? = null

    private var surfaceGrid: CoverageGrid? = null
    private var surfaceBitmap: Bitmap? = null
    private var surfaceDrawing: LevelDrawing? = null
    private var surfaceOverlay: LevelDrawing? = null
    private var surfaceOverlayTransform: Similarity? = null
    private var surfaceRadiusM: Double = Double.NaN
    private var surfaceHasFilled: Boolean = false

    private val unanchoredText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(224, 224, 224)
        textSize = dp(11f)
    }
    private val blob = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val openCircle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = Color.rgb(224, 224, 224)
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3f)
        color = Color.rgb(250, 250, 250)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val overlayLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3f)
        color = Color.rgb(255, 128, 255)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(21, 101, 192)
    }
    private val overlayDot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(255, 128, 255)
    }
    private val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = Color.rgb(106, 27, 154)
    }
    private val pinText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(106, 27, 154)
        textSize = dp(11f)
    }
    private val estimatePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = Color.rgb(128, 222, 255)
    }
    private val estimateText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(128, 222, 255)
        textSize = dp(11f)
    }
    private val phonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(21, 101, 192)
    }
    private val compassPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = Color.rgb(250, 250, 250)
    }
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = true }
    private val scaleDetector = ScaleGestureDetector(context, ScaleListener())

    init {
        isClickable = true
        setBackgroundColor(Color.BLACK)
    }

    fun show(
        next: LevelDrawing,
        nextThresholds: RssiThresholds,
        overlayDrawing: LevelDrawing = LevelDrawing.EMPTY,
        overlaySimilarity: Similarity = Similarity.IDENTITY,
        floorOverlay: FloorOverlay? = null,
        markLast: Boolean = true,
        phone: Pair<Double, Double>? = null,
    ) {
        drawing = next
        thresholds = nextThresholds
        overlay = overlayDrawing
        overlayTransform = overlaySimilarity
        floor = floorOverlay
        this.markLast = markLast
        this.phone = phone
        invalidate()
    }

    fun fit() {
        userScale = 1f
        panX = 0f
        panY = 0f
        if (follow) follow = false
        invalidate()
    }

    /** A drag leaves the camera where the finger stopped. Follow has to draw again. */
    fun resumeFollow() {
        panX = 0f
        panY = 0f
        if (follow) invalidate() else follow = true
    }

    /** Level switches use a new frame. Keep follow as it is. */
    fun resetGesture() {
        userScale = 1f
        panX = 0f
        panY = 0f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        if (width < 2 || height < 2) return
        drawCompass(canvas)
        val points = bounds()
        if (points.isEmpty()) return
        val transform = transform(points)
        drawn = transform
        ensureSurface(coverageRadius().toDouble())
        drawFloor(canvas, transform)
        drawCoverageSurface(canvas, transform)
        drawWalk(canvas, transform, drawing, null, line, dot, lastDot = markLast)
        drawWalk(canvas, transform, overlay, overlayTransform, overlayLine, overlayDot, lastDot = true)
        drawEstimates(canvas, transform, drawing.estimates, null)
        drawEstimates(canvas, transform, overlay.estimates, overlayTransform)
        drawApPins(canvas, transform, drawing.pins, null)
        drawApPins(canvas, transform, overlay.pins, overlayTransform)
        val here = phone
        if (here != null) {
            val (sx, sy) = transform.toScreen(here.first, here.second)
            canvas.drawCircle(sx, sy, dp(6f), phonePaint)
        }
    }

    /** One icon. A slash when there is no direction. */
    private fun drawCompass(canvas: Canvas) {
        val cx = width - dp(28f)
        val cy = dp(28f)
        val radius = dp(12f)
        canvas.drawCircle(cx, cy, radius, compassPaint)
        val heading = compassHeading
        if (heading == null || !heading.isFinite()) {
            canvas.drawLine(cx - radius, cy - radius, cx + radius, cy + radius, compassPaint)
            canvas.drawLine(cx - radius, cy + radius, cx + radius, cy - radius, compassPaint)
            return
        }
        val dx = sin(heading).toFloat() * radius
        val dy = -cos(heading).toFloat() * radius
        canvas.drawLine(cx, cy, cx + dx, cy + dy, compassPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (gesture == Gesture.PAN) return panTouch(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
                moved = false
                lastSpan = 0f
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    lastSpan = span(event)
                    lastAngle = angle(event)
                    moved = true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (gesture == Gesture.PIN) return true
                if (event.pointerCount >= 2 && lastSpan > 1f) {
                    val nextSpan = span(event)
                    val nextAngle = angle(event)
                    var delta = nextAngle - lastAngle
                    while (delta > Math.PI) delta -= (2.0 * Math.PI).toFloat()
                    while (delta < -Math.PI) delta += (2.0 * Math.PI).toFloat()
                    val dScale = nextSpan / lastSpan
                    lastSpan = nextSpan
                    lastAngle = nextAngle
                    val pivot = screenToWorld(midX(event), midY(event)) ?: return true
                    emit(0.0, 0.0, (-delta).toDouble(), dScale.toDouble(), pivot)
                } else if (event.pointerCount == 1) {
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    if (abs(dx) + abs(dy) > dp(4f)) moved = true
                    lastX = event.x
                    lastY = event.y
                    val xform = drawn ?: return true
                    val pivot = screenToWorld(event.x, event.y) ?: return true
                    emit((dx / xform.scale).toDouble(), (-dy / xform.scale).toDouble(), 0.0, 1.0, pivot)
                }
            }
            MotionEvent.ACTION_UP -> {
                if (gesture == Gesture.PIN && !moved) {
                    val world = screenToWorld(event.x, event.y) ?: return true
                    onPin?.invoke(world.first, world.second)
                }
            }
        }
        return true
    }

    private fun emit(dx: Double, dy: Double, dRadians: Double, dScale: Double, pivot: Pair<Double, Double>) {
        if (gesture != Gesture.MOVE_WALK && gesture != Gesture.MOVE_PLAN) return
        onLayerNudge?.invoke(LayerNudge(dx, dy, dRadians, dScale, pivot.first, pivot.second))
    }

    private fun panTouch(event: MotionEvent): Boolean {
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

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        surfaceBitmap?.recycle()
        surfaceBitmap = null
        surfaceGrid = null
        surfaceDrawing = null
        surfaceOverlay = null
        surfaceOverlayTransform = null
        surfaceRadiusM = Double.NaN
        surfaceHasFilled = false
    }

    private fun ensureSurface(radiusM: Double) {
        if (surfaceDrawing === drawing &&
            surfaceOverlay === overlay &&
            surfaceOverlayTransform == overlayTransform &&
            surfaceRadiusM == radiusM
        ) {
            return
        }
        surfaceBitmap?.recycle()
        surfaceBitmap = null
        surfaceGrid = null

        val points = ArrayList<SurfaceSample>(drawing.samples.size + overlay.samples.size)
        for (sample in drawing.samples) {
            points.add(
                SurfaceSample(
                    x = sample.x,
                    y = sample.y,
                    blobRssi = sample.blobRssi,
                    colorName = sample.colorName,
                    deltaDb = sample.deltaDb,
                )
            )
        }
        for (sample in overlay.samples) {
            val (ox, oy) = overlayTransform.apply(sample.x, sample.y)
            points.add(
                SurfaceSample(
                    x = ox,
                    y = oy,
                    blobRssi = sample.blobRssi,
                    colorName = sample.colorName,
                    deltaDb = sample.deltaDb,
                )
            )
        }

        val grid = rasterizeCoverageSurface(points, radiusM)
        surfaceGrid = grid
        surfaceDrawing = drawing
        surfaceOverlay = overlay
        surfaceOverlayTransform = overlayTransform
        surfaceRadiusM = radiusM
        surfaceHasFilled = grid != null

        if (grid != null) {
            surfaceBitmap = Bitmap.createBitmap(
                grid.pixels,
                grid.width,
                grid.height,
                Bitmap.Config.ARGB_8888,
            )
        }
    }

    private fun drawCoverageSurface(canvas: Canvas, transform: Xform) {
        val grid = surfaceGrid ?: return
        val bitmap = surfaceBitmap ?: return
        val widthPx = grid.width.toFloat()
        val heightPx = grid.height.toFloat()
        val src = floatArrayOf(0f, 0f, widthPx, 0f, widthPx, heightPx)
        val topLeft = transform.toScreen(grid.minX, grid.maxY)
        val topRight = transform.toScreen(grid.maxX, grid.maxY)
        val bottomRight = transform.toScreen(grid.maxX, grid.minY)
        val dst = floatArrayOf(
            topLeft.first, topLeft.second,
            topRight.first, topRight.second,
            bottomRight.first, bottomRight.second,
        )
        val matrix = Matrix()
        if (matrix.setPolyToPoly(src, 0, dst, 0, 3)) {
            canvas.drawBitmap(bitmap, matrix, imagePaint)
        }
    }

    private fun drawFloor(canvas: Canvas, transform: Xform) {
        val plan = floor ?: return
        if (plan.hidden) return
        val bitmap = plan.bitmap
        val widthPx = bitmap.width
        val heightPx = bitmap.height
        if (widthPx < 1 || heightPx < 1) return
        val src = floatArrayOf(0f, 0f, widthPx.toFloat(), 0f, widthPx.toFloat(), heightPx.toFloat())
        val topLeft = transform.toScreen(plan.transform.apply(0.0, heightPx.toDouble()))
        val topRight = transform.toScreen(plan.transform.apply(widthPx.toDouble(), heightPx.toDouble()))
        val bottomRight = transform.toScreen(plan.transform.apply(widthPx.toDouble(), 0.0))
        val dst = floatArrayOf(topLeft.first, topLeft.second, topRight.first, topRight.second, bottomRight.first, bottomRight.second)
        val matrix = Matrix()
        if (matrix.setPolyToPoly(src, 0, dst, 0, 3)) {
            canvas.drawBitmap(bitmap, matrix, imagePaint)
        }
        for (pin in plan.pins) {
            val (sx, sy) = transform.toScreen(pin.first, pin.second)
            val arm = dp(8f)
            canvas.drawLine(sx - arm, sy, sx + arm, sy, pinPaint)
            canvas.drawLine(sx, sy - arm, sx, sy + arm, pinPaint)
        }
    }

    private fun drawWalk(
        canvas: Canvas,
        transform: Xform,
        level: LevelDrawing,
        sim: Similarity?,
        pathPaint: Paint,
        dotPaint: Paint,
        lastDot: Boolean,
    ) {
        val samples = level.samples
        if (samples.isEmpty()) return
        for (sample in samples) {
            if (!walkCirclePaints(sample)) continue
            val name = sample.colorName
            if (name == DIFF_NONE) {
                if (surfaceHasFilled && sample.blobRssi == null && sample.heard.isEmpty()) {
                    continue
                }
                val world = worldOf(sample, sim)
                val (sx, sy) = transform.toScreen(world.first, world.second)
                val radius = transform.scale * coverageRadius()
                canvas.drawCircle(sx, sy, radius, openCircle)
            }
        }
        val labeled = HashSet<String>()
        val word = S("unanchored")
        for (sample in samples) {
            if (!sample.unanchored) continue
            val key = sample.sourceRun + "\u0000" + sample.frameKey
            if (!labeled.add(key)) continue
            val world = worldOf(sample, sim)
            val (lx, ly) = transform.toScreen(world.first, world.second)
            canvas.drawText(word, lx + dp(6f), ly - dp(6f), unanchoredText)
        }
        drawRoute(canvas, transform, samples, sim, pathPaint)
        if (!lastDot) return
        val lastSample = pathTail(level) ?: return
        val last = worldOf(lastSample, sim)
        val (dx, dy) = transform.toScreen(last.first, last.second)
        canvas.drawCircle(dx, dy, dp(5f), dotPaint)
    }

    /**
     * A light line on top of the disks, one stretch per frame.
     * Sample-list order is not the route: review prepends mapped poses, and a live snapshot appends marks after the scans.
     */
    private fun drawRoute(
        canvas: Canvas,
        transform: Xform,
        samples: List<MapSample>,
        sim: Similarity?,
        pathPaint: Paint,
    ) {
        val groups = LinkedHashMap<String, MutableList<MapSample>>()
        for (sample in samples) {
            val key = sample.sourceRun + "\u0000" + sample.frameKey
            groups.getOrPut(key) { ArrayList() }.add(sample)
        }
        for (group in groups.values) {
            if (group.size < 2) continue
            group.sortWith(compareBy({ it.utcMs }, { it.seq }))
            for (i in 1 until group.size) {
                val prior = group[i - 1]
                val sample = group[i]
                val paint = if (prior.dashed || sample.dashed) dashed(pathPaint) else pathPaint
                val a = worldOf(prior, sim)
                val b = worldOf(sample, sim)
                val (x1, y1) = transform.toScreen(a.first, a.second)
                val (x2, y2) = transform.toScreen(b.first, b.second)
                canvas.drawLine(x1, y1, x2, y2, paint)
            }
        }
    }

    private fun dashed(base: Paint): Paint {
        return Paint(base).apply {
            pathEffect = DashPathEffect(floatArrayOf(dp(8f), dp(5f)), 0f)
        }
    }

    private fun pathTail(level: LevelDrawing): MapSample? {
        val index = level.paths.lastOrNull()?.lastOrNull()
        if (index != null) return level.samples.getOrNull(index)
        var best: MapSample? = null
        for (sample in level.samples) {
            val chosen = best
            if (chosen == null || sample.utcMs > chosen.utcMs || (sample.utcMs == chosen.utcMs && sample.seq >= chosen.seq)) {
                best = sample
            }
        }
        return best
    }

    private fun worldOf(sample: MapSample, sim: Similarity?): Pair<Double, Double> {
        return if (sim == null) sample.x to sample.y else sim.apply(sample.x, sample.y)
    }

    /** A circle and a label, not a pin. RSSI-only stays large on screen. */
    private fun drawEstimates(canvas: Canvas, transform: Xform, estimates: List<RadioEstimate>, sim: Similarity?) {
        val placedScale = abs(sim?.scale ?: 1.0).toFloat()
        for (estimate in estimates) {
            val world = if (sim == null) estimate.x to estimate.y else sim.apply(estimate.x, estimate.y)
            val (sx, sy) = transform.toScreen(world.first, world.second)
            val worldRadius = transform.scale * (estimate.radiusM * placedScale).toFloat()
            val radius = max(worldRadius, if (estimate.rssiOnly) dp(18f) else dp(10f))
            canvas.drawCircle(sx, sy, radius, estimatePaint)
            var y = sy + radius + estimateText.textSize
            if (estimate.otherFloor) {
                canvas.drawLine(sx - radius, sy - radius, sx + radius, sy + radius, estimatePaint)
                canvas.drawText(S("other floor"), sx, y, estimateText)
                y += estimateText.textSize
            }
            if (estimate.rssiOnly) {
                canvas.drawText(S("RSSI-only"), sx, y, estimateText)
                y += estimateText.textSize
            }
            canvas.drawText(estimate.bssid, sx, y, estimateText)
        }
    }

    /** A cross and the BSSID, not a coverage blob. LLDP text sits with the BSSID. */
    private fun drawApPins(canvas: Canvas, transform: Xform, pins: List<ApPin>, sim: Similarity?) {
        val arm = dp(7f)
        for (pin in pins) {
            val world = if (sim == null) pin.x to pin.y else sim.apply(pin.x, pin.y)
            val (sx, sy) = transform.toScreen(world.first, world.second)
            if (pin.otherFloor) {
                canvas.drawCircle(sx, sy, arm, pinPaint)
                canvas.drawLine(sx - arm, sy - arm, sx + arm, sy + arm, pinPaint)
                canvas.drawText(S("other floor"), sx + arm, sy, pinText)
            } else {
                canvas.drawLine(sx - arm, sy - arm, sx + arm, sy + arm, pinPaint)
                canvas.drawLine(sx - arm, sy + arm, sx + arm, sy - arm, pinPaint)
            }
            var y = sy + arm + pinText.textSize
            canvas.drawText(pin.bssid, sx + arm, y, pinText)
            val lldp = pin.lldp
            if (!lldp.isNullOrBlank()) {
                y += pinText.textSize
                canvas.drawText(lldp, sx + arm, y, pinText)
            }
        }
    }

    private fun bounds(): List<Pair<Double, Double>> {
        val points = ArrayList<Pair<Double, Double>>()
        for (sample in drawing.samples) points += sample.x to sample.y
        for (pin in drawing.pins) points += pin.x to pin.y
        addEstimates(points, drawing.estimates, null)
        for (sample in overlay.samples) points += overlayTransform.apply(sample.x, sample.y)
        for (pin in overlay.pins) points += overlayTransform.apply(pin.x, pin.y)
        addEstimates(points, overlay.estimates, overlayTransform)
        val plan = floor
        if (plan != null && !plan.hidden && plan.bitmap.width > 0 && plan.bitmap.height > 0) {
            val w = plan.bitmap.width.toDouble()
            val h = plan.bitmap.height.toDouble()
            points += plan.transform.apply(0.0, 0.0)
            points += plan.transform.apply(w, 0.0)
            points += plan.transform.apply(w, h)
            points += plan.transform.apply(0.0, h)
            for (pin in plan.pins) points += pin
        }
        val here = phone
        if (here != null) points += here
        return points
    }

    private fun stopFollowing() {
        if (!follow) return
        panX = 0f
        panY = 0f
        follow = false
        onNavigated?.invoke()
    }

    private fun pick(sx: Float, sy: Float) {
        val transform = drawn ?: return
        var best: MapSample? = null
        var bestD = Float.POSITIVE_INFINITY
        fun consider(samples: List<MapSample>, sim: Similarity?) {
            for (sample in samples) {
                val world = worldOf(sample, sim)
                val (x, y) = transform.toScreen(world.first, world.second)
                val reach = if (sample.blobRssi != null || sample.colorName != null) {
                    max(dp(28f), transform.scale * coverageRadius())
                } else {
                    dp(28f)
                }
                val distance = hypot(x - sx, y - sy)
                if (distance <= reach && distance < bestD) {
                    bestD = distance
                    best = sample
                }
            }
        }
        consider(drawing.samples, null)
        consider(overlay.samples, overlayTransform)
        var bestEstimate: RadioEstimate? = null
        fun considerEstimates(estimates: List<RadioEstimate>, sim: Similarity?) {
            val placedScale = abs(sim?.scale ?: 1.0)
            for (estimate in estimates) {
                val world = if (sim == null) estimate.x to estimate.y else sim.apply(estimate.x, estimate.y)
                val (x, y) = transform.toScreen(world.first, world.second)
                val worldRadius = transform.scale * (estimate.radiusM * placedScale).toFloat()
                val reach = max(worldRadius, if (estimate.rssiOnly) dp(18f) else dp(10f))
                val distance = hypot(x - sx, y - sy)
                if (distance <= reach && distance < bestD) {
                    bestD = distance
                    best = null
                    bestEstimate = estimate
                }
            }
        }
        considerEstimates(drawing.estimates, null)
        considerEstimates(overlay.estimates, overlayTransform)
        val chosen = bestEstimate
        if (chosen != null) onEstimate?.invoke(chosen) else best?.let { onSample?.invoke(it) }
    }

    private fun addEstimates(
        points: MutableList<Pair<Double, Double>>,
        estimates: List<RadioEstimate>,
        sim: Similarity?,
    ) {
        val placedScale = abs(sim?.scale ?: 1.0)
        for (estimate in estimates) {
            val world = if (sim == null) estimate.x to estimate.y else sim.apply(estimate.x, estimate.y)
            val radius = estimate.radiusM * placedScale
            points += world
            points += (world.first + radius) to world.second
            points += (world.first - radius) to world.second
            points += world.first to (world.second + radius)
            points += world.first to (world.second - radius)
        }
    }

    private fun screenToWorld(sx: Float, sy: Float): Pair<Double, Double>? {
        val transform = drawn ?: return null
        val x = transform.originX + (sx - transform.cx) / transform.scale
        val y = transform.originY - (sy - transform.cy) / transform.scale
        return x to y
    }

    private fun transform(points: List<Pair<Double, Double>>): Xform {
        var minX = points[0].first
        var maxX = points[0].first
        var minY = points[0].second
        var maxY = points[0].second
        for (point in points) {
            if (point.first < minX) minX = point.first
            if (point.first > maxX) maxX = point.first
            if (point.second < minY) minY = point.second
            if (point.second > maxY) maxY = point.second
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
        fitScale = fit
        val cap = maxPinchIn(min(width, height).toFloat(), fit, WalkSettings.walkSpacingM(context))
        if (userScale > cap) userScale = cap
        val scale = fit * userScale
        val last = pathTail(drawing)
        return if (follow && last != null) {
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

    private fun span(event: MotionEvent): Float {
        return hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
    }

    private fun angle(event: MotionEvent): Float {
        return atan2(event.getY(1) - event.getY(0), event.getX(1) - event.getX(0))
    }

    private fun midX(event: MotionEvent): Float = (event.getX(0) + event.getX(1)) / 2f

    private fun midY(event: MotionEvent): Float = (event.getY(0) + event.getY(1)) / 2f

    private fun coverageRadius(): Float = diskRadiusM(WalkSettings.walkSpacingM(context))

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private inner class ScaleListener : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            scaled = true
            stopFollowing()
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val cap = maxPinchIn(min(width, height).toFloat(), fitScale, WalkSettings.walkSpacingM(context))
            userScale = (userScale * detector.scaleFactor).coerceIn(0.25f, cap)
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

        fun toScreen(point: Pair<Double, Double>): Pair<Float, Float> = toScreen(point.first, point.second)
    }

    data class FloorOverlay(
        val bitmap: Bitmap,
        val transform: Similarity,
        val pins: List<Pair<Double, Double>>,
        val hidden: Boolean,
    )

}
