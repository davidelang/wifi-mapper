package com.davidlang.wifimapper

import android.Manifest
import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import com.google.ar.core.Config
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * One ARCore session on the 1dp view. Denied camera permission publishes nothing.
 * No install is requested: a missing ARCore install omits the source.
 */
class ArWalker(
    private val context: Context,
    private val view: GLSurfaceView,
    private val generation: ArGeneration,
    private val publish: (ArFix?) -> Unit,
) : GLSurfaceView.Renderer {
    private var session: Session? = null
    private var textureId = 0
    private var rendererSet = false
    private var started = false
    private var resumed = false

    fun start() {
        if (started) return
        if (!granted(context, Manifest.permission.CAMERA) || !installed()) {
            publish(null)
            return
        }
        publish(null)
        if (!rendererSet) {
            view.setEGLContextClientVersion(2)
            view.setEGLConfigChooser(8, 8, 8, 8, 16, 0)
            view.setRenderer(this)
            view.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
            rendererSet = true
        }
        started = true
        onHostResume()
    }

    fun stop() {
        if (!started && !rendererSet) return
        started = false
        if (resumed) {
            resumed = false
            try {
                view.onPause()
            } catch (_: Throwable) {
            }
        }
        if (!rendererSet) return
        try {
            view.queueEvent {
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
                generation.onTracking(false)
            }
        } catch (_: Throwable) {
        }
    }

    fun onHostResume() {
        if (!started || resumed) return
        resumed = true
        view.onResume()
        if (!rendererSet) return
        view.queueEvent {
            if (session == null) openSession() else {
                try {
                    session?.resume()
                } catch (_: Throwable) {
                }
            }
        }
    }

    fun onHostPause() {
        if (!resumed) return
        resumed = false
        if (rendererSet) {
            try {
                view.queueEvent {
                    try {
                        session?.pause()
                    } catch (_: Throwable) {
                    }
                    generation.onTracking(false)
                }
            } catch (_: Throwable) {
            }
        }
        try {
            view.onPause()
        } catch (_: Throwable) {
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        textureId = textures[0]
        val current = session
        if (current == null) {
            if (started) openSession()
        } else {
            try {
                current.setCameraTextureName(textureId)
            } catch (_: Throwable) {
                try {
                    current.close()
                } catch (_: Throwable) {
                }
                session = null
                generation.onTracking(false)
                if (started) openSession()
            }
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        try {
            session?.setDisplayGeometry(0, width, height)
        } catch (_: Throwable) {
        }
    }

    override fun onDrawFrame(gl: GL10?) {
        val current = session ?: return
        val frame = try {
            current.update()
        } catch (_: Throwable) {
            return
        }
        val camera = frame.camera
        val tracking = camera.trackingState == TrackingState.TRACKING
        generation.onTracking(tracking)
        val pose = camera.pose
        val failure = if (!tracking) {
            val reason = camera.trackingFailureReason
            if (reason != TrackingFailureReason.NONE) reason.name else null
        } else {
            null
        }
        publish(
            ArFix(
                tracking = camera.trackingState.name,
                generation = generation.value,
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
            ),
        )
    }

    private fun installed(): Boolean = cameraTrackingPresent(context)

    private fun openSession() {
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
            session = created
            generation.onSessionCreated()
        } catch (_: Throwable) {
            session = null
            publish(null)
        }
    }
}
