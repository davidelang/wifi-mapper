package com.davidlang.wifimapper

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Size
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.nio.ByteBuffer

fun extractYPlane(buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): ByteArray {
    val out = ByteArray(width * height)
    val origPos = buffer.position()
    try {
        if (pixelStride == 1 && rowStride == width) {
            buffer.get(out, 0, minOf(out.size, buffer.remaining()))
        } else {
            for (row in 0 until height) {
                buffer.position(origPos + row * rowStride)
                if (pixelStride == 1) {
                    val toRead = minOf(width, buffer.remaining())
                    buffer.get(out, row * width, toRead)
                } else {
                    for (col in 0 until width) {
                        val offset = origPos + row * rowStride + col * pixelStride
                        if (offset < buffer.limit()) {
                            out[row * width + col] = buffer.get(offset)
                        }
                    }
                }
            }
        }
    } finally {
        buffer.position(origPos)
    }
    return out
}

fun decodeQrLuminance(luma: ByteArray, width: Int, height: Int): String? {
    if (luma.isEmpty() || width <= 0 || height <= 0) return null
    val reader = QRCodeReader()
    val hints = mapOf(
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
    )
    val source = PlanarYUVLuminanceSource(
        luma, width, height, 0, 0, width, height, false,
    )
    try {
        val result = reader.decode(BinaryBitmap(HybridBinarizer(source)), hints)
        val text = result.text?.trim()
        if (!text.isNullOrEmpty()) return text
    } catch (_: Exception) {
    }
    if (source.isRotateSupported) {
        try {
            val rotated = source.rotateCounterClockwise()
            val result = reader.decode(BinaryBitmap(HybridBinarizer(rotated)), hints)
            val text = result.text?.trim()
            if (!text.isNullOrEmpty()) return text
        } catch (_: Exception) {
        }
    }
    return null
}

fun previewBitmap(luma: ByteArray, width: Int, height: Int, rotationDegrees: Int = 90): Bitmap {
    val pixels = IntArray(width * height)
    for (i in pixels.indices) {
        val y = luma[i].toInt() and 0xff
        pixels[i] = (0xff shl 24) or (y shl 16) or (y shl 8) or y
    }
    val raw = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    if (rotationDegrees % 360 == 0) return raw
    val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
    val rotated = Bitmap.createBitmap(raw, 0, 0, width, height, matrix, true)
    if (rotated != raw) raw.recycle()
    return rotated
}

class QrCameraFallback(
    private val context: Context,
    private val onFrame: (ByteArray, Int, Int) -> Unit,
) {
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    @Volatile private var closed = false
    private var lastProcessMs = 0L

    fun start() {
        val t = HandlerThread("qr-fallback-camera")
        t.start()
        thread = t
        val h = Handler(t.looper)
        handler = h

        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
        val cameraId = manager.cameraIdList.firstOrNull { id ->
            val chars = manager.getCameraCharacteristics(id)
            chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: manager.cameraIdList.firstOrNull() ?: return

        val chars = manager.getCameraCharacteristics(cameraId)
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(ImageFormat.YUV_420_888) ?: emptyArray()
        val targetSize = sizes.minByOrNull {
            val area = it.width * it.height
            Math.abs(area - 640 * 480)
        } ?: Size(640, 480)

        val reader = ImageReader.newInstance(targetSize.width, targetSize.height, ImageFormat.YUV_420_888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ ir ->
            val image = try {
                ir.acquireLatestImage()
            } catch (_: Throwable) {
                null
            } ?: return@setOnImageAvailableListener
            try {
                val now = SystemClock.elapsedRealtime()
                if (now - lastProcessMs >= 160L && !closed) {
                    lastProcessMs = now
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
                        onFrame(luma, image.width, image.height)
                    }
                }
            } finally {
                image.close()
            }
        }, h)

        try {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                return
            }
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (closed) {
                        camera.close()
                        return
                    }
                    cameraDevice = camera
                    try {
                        val surface = reader.surface
                        camera.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(session: CameraCaptureSession) {
                                if (closed) return
                                captureSession = session
                                try {
                                    val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                                    builder.addTarget(surface)
                                    session.setRepeatingRequest(builder.build(), null, h)
                                } catch (_: Throwable) {
                                }
                            }
                            override fun onConfigureFailed(session: CameraCaptureSession) = Unit
                        }, h)
                    } catch (_: Throwable) {
                    }
                }
                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (cameraDevice == camera) cameraDevice = null
                }
                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (cameraDevice == camera) cameraDevice = null
                }
            }, h)
        } catch (_: Throwable) {
        }
    }

    fun close() {
        closed = true
        try {
            captureSession?.close()
        } catch (_: Throwable) {
        }
        captureSession = null
        try {
            cameraDevice?.close()
        } catch (_: Throwable) {
        }
        cameraDevice = null
        try {
            imageReader?.close()
        } catch (_: Throwable) {
        }
        imageReader = null
        thread?.quitSafely()
        thread = null
        handler = null
    }
}
