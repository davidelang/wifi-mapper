package com.davidlang.wifimapper

import android.Manifest
import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.google.ar.core.Config
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState

/**
 * One ARCore session, pumped on an offscreen context. The 1dp view is not the pump:
 * a covered or scrolled-off surface stops drawing. Denied camera permission publishes nothing.
 * No install is requested: a missing ARCore install omits the source.
 */
class ArWalker(
    private val context: Context,
    private val generation: ArGeneration,
    private val publish: (ArFix?) -> Unit,
) {
    private val life = Any()
    private var session: Session? = null
    private var textureId = 0
    private var pumpThread: HandlerThread? = null
    @Volatile private var handler: Handler? = null
    @Volatile private var started = false
    @Volatile private var resumed = false
    @Volatile private var restartPending = false
    @Volatile private var pendingTargetGen: Int? = null
    private val egl = OffscreenEgl()
    private val pumpRunnable = Runnable { pump() }

    fun start() {
        synchronized(life) {
            if (started) return
            if (Build.VERSION.SDK_INT < 24 || !granted(context, Manifest.permission.CAMERA) || !installed()) {
                publish(null)
                return
            }
            publish(null)
            val thread = HandlerThread("ar-pump")
            thread.start()
            val created = Handler(thread.looper)
            pumpThread = thread
            handler = created
            started = true
            resumed = true
            restartPending = false
            pendingTargetGen = null
            AppClock.post(created) {
                if (!egl.start()) {
                    egl.release()
                    publish(null)
                    synchronized(life) {
                        started = false
                        resumed = false
                        handler = null
                        pumpThread?.quitSafely()
                        pumpThread = null
                    }
                    return@post
                }
                bindCameraTexture()
                openSession()
                pump()
            }
        }
    }

    fun stop() {
        val thread: HandlerThread?
        val created: Handler?
        synchronized(life) {
            restartPending = false
            pendingTargetGen = null
            if (!started && handler == null) return
            started = false
            resumed = false
            created = handler
            thread = pumpThread
            handler = null
            pumpThread = null
        }
        created?.let { handlerNow ->
            AppClock.post(handlerNow) {
                releaseSession()
                egl.release()
            }
        }
        thread?.quitSafely()
    }

    fun onHostResume() {
        synchronized(life) {
            if (!started || resumed) return
            resumed = true
            handler?.let { pumpHandler ->
                AppClock.post(pumpHandler) {
                    if (session == null) {
                        val target = pendingTargetGen
                        pendingTargetGen = null
                        if (textureId == 0) bindCameraTexture()
                        openSession(bumpGeneration = target == null, targetGeneration = target)
                    } else {
                        try {
                            session?.resume()
                        } catch (_: Throwable) {
                        }
                    }
                    pump()
                }
            }
        }
    }

    fun onHostPause() {
        synchronized(life) {
            if (!resumed) return
            resumed = false
            handler?.let { pumpHandler ->
                AppClock.post(pumpHandler) {
                    try {
                        session?.pause()
                    } catch (_: Throwable) {
                    }
                    generation.onTracking(false)
                }
            }
        }
    }

    fun isActive(): Boolean = synchronized(life) { started && resumed && session != null }

    /** Prevent in-flight frames from publishing while a level switch prepares a clean restart. */
    fun beginRestart() {
        restartPending = true
    }

    /** Close and reopen the ARCore Session on the pump thread so the new segment starts at (0, 0, 0). */
    fun restartSession(targetGeneration: Int? = null) {
        synchronized(life) {
            if (!started) {
                restartPending = false
                return
            }
            restartPending = true
            val pumpHandler = handler ?: run {
                restartPending = false
                return
            }
            AppClock.post(pumpHandler) {
                restartPending = false
                restartSessionOnPump(targetGeneration)
            }
        }
    }

    @Volatile private var qrListener: ((ByteArray, Int, Int) -> Unit)? = null
    private var lastQrMs: Long = 0L

    fun setQrFrameListener(listener: ((ByteArray, Int, Int) -> Unit)?) {
        qrListener = listener
    }

    private fun pump() {
        if (!started || !resumed) return
        drawFrame()
        val current = handler
        if (!started || !resumed || current == null) return
        try {
            AppClock.postDelayed(current, pumpRunnable, FRAME_MS)
        } catch (_: Throwable) {
        }
    }

    private fun drawFrame() {
        if (restartPending) return
        val current = session ?: return
        val frame = try {
            current.update()
        } catch (_: Throwable) {
            return
        }
        if (restartPending) return
        val camera = frame.camera
        val tracking = camera.trackingState == TrackingState.TRACKING
        val camPose = if (tracking) camera.pose else null
        val bumped = generation.onTracking(
            tracking,
            groundX = camPose?.tx()?.toDouble() ?: Double.NaN,
            groundZ = if (camPose != null) -camPose.tz().toDouble() else Double.NaN,
        )
        if (bumped) {
            restartSessionOnPump(targetGeneration = null)
            return
        }
        val frameGen = generation.value
        val listener = qrListener
        if (listener != null) {
            val now = AppClock.monoMs()
            if (now - lastQrMs >= 160L) {
                lastQrMs = now
                try {
                    val image = frame.acquireCameraImage()
                    try {
                        val planes = image.planes
                        if (planes.isNotEmpty()) {
                            val yPlane = planes[0]
                            val luma = extractYPlane(
                                yPlane.buffer,
                                image.width,
                                image.height,
                                yPlane.rowStride,
                                yPlane.pixelStride,
                            )
                            listener(luma, image.width, image.height)
                        }
                    } finally {
                        image.close()
                    }
                } catch (_: Throwable) {
                }
            }
        }
        val pose = camera.pose
        val sensorPose = frame.androidSensorPose
        val phoneTop = phoneTopInSession(
            sensorPose.qx().toDouble(),
            sensorPose.qy().toDouble(),
            sensorPose.qz().toDouble(),
            sensorPose.qw().toDouble(),
        )
        val failure = if (!tracking) {
            val reason = camera.trackingFailureReason
            if (reason != TrackingFailureReason.NONE) reason.name else null
        } else {
            null
        }
        if (restartPending) return
        publish(
            ArFix(
                tracking = camera.trackingState.name,
                generation = frameGen,
                pose = ArPose(
                    tx = pose.tx().toDouble(),
                    ty = pose.ty().toDouble(),
                    tz = pose.tz().toDouble(),
                    qx = pose.qx().toDouble(),
                    qy = pose.qy().toDouble(),
                    qz = pose.qz().toDouble(),
                    qw = pose.qw().toDouble(),
                ),
                trackingFailure = failure,
                phoneTopYaw = phoneTop?.first,
                phoneTopUp = phoneTop?.second,
            ),
        )
    }

    private fun installed(): Boolean = cameraTrackingPresent(context)

    private fun bindCameraTexture() {
        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        textureId = textures[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
    }

    private fun openSession(bumpGeneration: Boolean = true, targetGeneration: Int? = null) {
        if (session != null || textureId == 0) return
        try {
            val created = Session(context)
            val config = Config(created)
            config.setPlaneFindingMode(Config.PlaneFindingMode.DISABLED)
            config.setLightEstimationMode(Config.LightEstimationMode.DISABLED)
            config.setUpdateMode(Config.UpdateMode.LATEST_CAMERA_IMAGE)
            created.configure(config)
            created.setCameraTextureName(textureId)
            created.resume()
            try {
                created.setDisplayGeometry(0, 1, 1)
            } catch (_: Throwable) {
            }
            session = created
            when {
                targetGeneration != null -> generation.adopt(targetGeneration)
                bumpGeneration -> generation.onSessionCreated()
                else -> generation.resetTrackingState()
            }
        } catch (_: Throwable) {
            session = null
            publish(null)
        }
    }

    private fun closeSessionOnly() {
        session?.let {
            try {
                it.pause()
            } catch (_: Throwable) {
            }
            try {
                it.close()
            } catch (_: Throwable) {
            }
        }
        session = null
        if (textureId != 0) {
            try {
                GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            } catch (_: Throwable) {
            }
            textureId = 0
        }
    }

    private fun restartSessionOnPump(targetGeneration: Int?) {
        closeSessionOnly()
        if (!started) {
            pendingTargetGen = null
            publish(null)
            return
        }
        if (!resumed) {
            if (targetGeneration != null) {
                generation.adopt(targetGeneration)
                pendingTargetGen = targetGeneration
            } else {
                generation.resetTrackingState()
                pendingTargetGen = generation.value
            }
            publish(null)
            return
        }
        bindCameraTexture()
        openSession(bumpGeneration = false, targetGeneration = targetGeneration)
    }

    private fun releaseSession() {
        closeSessionOnly()
        generation.onTracking(false)
    }

    private class OffscreenEgl {
        private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var context: EGLContext = EGL14.EGL_NO_CONTEXT
        private var surface: EGLSurface = EGL14.EGL_NO_SURFACE

        fun start(): Boolean {
            val found = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (found == null || found == EGL14.EGL_NO_DISPLAY) return false
            display = found
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
                release()
                return false
            }
            val attribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 16,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0)) {
                release()
                return false
            }
            val config = configs[0]
            if (config == null || count[0] <= 0) {
                release()
                return false
            }
            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            val created = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (created == null || created == EGL14.EGL_NO_CONTEXT) {
                release()
                return false
            }
            context = created
            val surfaceAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
            val buffer = EGL14.eglCreatePbufferSurface(display, config, surfaceAttribs, 0)
            if (buffer == null || buffer == EGL14.EGL_NO_SURFACE) {
                release()
                return false
            }
            surface = buffer
            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) {
                release()
                return false
            }
            return true
        }

        fun release() {
            if (display == EGL14.EGL_NO_DISPLAY) return
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
            display = EGL14.EGL_NO_DISPLAY
            context = EGL14.EGL_NO_CONTEXT
            surface = EGL14.EGL_NO_SURFACE
        }
    }

    private companion object {
        const val FRAME_MS = 33L
    }
}
