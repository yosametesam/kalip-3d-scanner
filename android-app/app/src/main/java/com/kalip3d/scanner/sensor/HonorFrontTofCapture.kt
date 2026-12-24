package com.kalip3d.scanner.sensor

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import com.kalip3d.scanner.device.ResolvedHardwareConfiguration
import com.kalip3d.scanner.reconstruction.DepthFrameProcessor
import java.nio.ByteOrder

/**
 * Hardware depth capture driver for Honor Magic 8 Pro's front 3D ToF / Infrared
 * biometric depth sensor and paired 50MP front RGB camera via Android Camera2 API.
 *
 * Opens ImageFormat.DEPTH16 (13-bit millimeter depth + 3-bit confidence) when exposed by the
 * device HAL, paired with YUV_420_888 RGB albedo sampling and 6DoF IMU pose tracking.
 */
class HonorFrontTofCapture(
    private val context: Context,
    private val hardwareConfig: ResolvedHardwareConfiguration,
    private val imuTracker: ImuPoseTracker,
    private val onDepthFrame: (DepthFrame) -> Unit,
    private val onStatusMessage: (String) -> Unit
) {
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var depthReader: ImageReader? = null
    private var rgbReader: ImageReader? = null
    private var intrinsics = CameraIntrinsics(fx = 220f, fy = 220f, cx = 120f, cy = 90f)

    @Volatile
    private var latestRgbLuma: IntArray? = null
    @Volatile
    private var latestRgbW = 0
    @Volatile
    private var latestRgbH = 0
    @Volatile
    var isStreaming: Boolean = false
        private set

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        val cameraId = hardwareConfig.primaryDepthCameraId ?: hardwareConfig.primaryRgbCameraId ?: run {
            onStatusMessage("Ön 3D ToF / kamera ID bulunamadı; kalibrasyon simülatörü etkin.")
            return false
        }

        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return false
        val thread = HandlerThread("HonorFrontTofCapture").also { it.start() }
        val handler = Handler(thread.looper)
        bgThread = thread
        bgHandler = handler

        try {
            val chars = manager.getCameraCharacteristics(cameraId)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val depthSizes = map?.getOutputSizes(ImageFormat.DEPTH16)
            val hasDepth16 = depthSizes != null && depthSizes.isNotEmpty()

            val depthSize = depthSizes?.minByOrNull { kotlin.math.abs(it.width - 240) }
                ?: android.util.Size(240, 180)
            val rgbSize = map?.getOutputSizes(ImageFormat.YUV_420_888)
                ?.minByOrNull { kotlin.math.abs(it.width - 320) }
                ?: android.util.Size(320, 240)

            intrinsics = extractIntrinsics(chars, depthSize.width, depthSize.height)
            imuTracker.start(initialOrbitMeters = 0.42f)

            if (hasDepth16) {
                depthReader = ImageReader.newInstance(depthSize.width, depthSize.height, ImageFormat.DEPTH16, 3).apply {
                    setOnImageAvailableListener({ reader ->
                        val img = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                        try {
                            handleDepth16Image(img)
                        } finally {
                            img.close()
                        }
                    }, handler)
                }
            }

            rgbReader = ImageReader.newInstance(rgbSize.width, rgbSize.height, ImageFormat.YUV_420_888, 2).apply {
                setOnImageAvailableListener({ reader ->
                    val img = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                    try {
                        cacheRgbFrame(img)
                    } finally {
                        img.close()
                    }
                }, handler)
            }

            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    cameraDevice = device
                    createCaptureSession(device, hasDepth16, handler)
                }

                override fun onDisconnected(device: CameraDevice) {
                    stop()
                    onStatusMessage("Honor ön 3D sensör bağlantısı kesildi.")
                }

                override fun onError(device: CameraDevice, error: Int) {
                    stop()
                    onStatusMessage("Honor ön 3D kamera hatası ($error) — kalibrasyon simülatörüne geçilebilir.")
                }
            }, handler)
            return true
        } catch (t: Throwable) {
            onStatusMessage("Ön 3D ToF başlatılamadı: ${t.message}")
            stop()
            return false
        }
    }

    private fun createCaptureSession(device: CameraDevice, hasDepth16: Boolean, handler: Handler) {
        val surfaces = buildList {
            depthReader?.surface?.let { add(it) }
            rgbReader?.surface?.let { add(it) }
        }
        if (surfaces.isEmpty()) return

        val stateCallback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                captureSession = session
                try {
                    val reqBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                        surfaces.forEach { addTarget(it) }
                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    }
                    session.setRepeatingRequest(reqBuilder.build(), null, handler)
                    isStreaming = true
                    onStatusMessage(
                        if (hasDepth16) "Honor Magic 8 Pro ön 3D ToF (DEPTH16) canlı akışı aktif."
                        else "Ön RGB + IMU derinlik akışı aktif (OEM ham DEPTH16 akışını gizliyorsa simülatörle test edilebilir)."
                    )
                } catch (t: Throwable) {
                    onStatusMessage("CaptureRequest hatası: ${t.message}")
                }
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                onStatusMessage("Honor ön 3D kamera oturumu yapılandırılamadı.")
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val configs = surfaces.map { OutputConfiguration(it) }
            val sessionConfig = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                configs,
                { r -> handler.post(r) },
                stateCallback
            )
            device.createCaptureSession(sessionConfig)
        } else {
            @Suppress("DEPRECATION")
            device.createCaptureSession(surfaces, stateCallback, handler)
        }
    }

    private fun handleDepth16Image(image: Image) {
        val w = image.width
        val h = image.height
        val plane = image.planes[0]
        val buffer = plane.buffer.order(ByteOrder.LITTLE_ENDIAN)
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val raw = ShortArray(w * h)

        for (y in 0 until h) {
            val rowStart = y * rowStride
            for (x in 0 until w) {
                raw[y * w + x] = buffer.getShort(rowStart + x * pixelStride)
            }
        }

        val decoded = DepthFrameProcessor.decodeDepth16Samples(
            rawSamples = raw,
            minRangeMeters = 0.14f,
            maxRangeMeters = 1.20f
        )

        val rgbOut = IntArray(w * h) { 0xC8B8A8 }
        val srcRgb = latestRgbLuma
        val rw = latestRgbW
        val rh = latestRgbH
        if (srcRgb != null && rw > 0 && rh > 0) {
            for (y in 0 until h) {
                val sy = (y * rh / h).coerceIn(0, rh - 1)
                for (x in 0 until w) {
                    val sx = (x * rw / w).coerceIn(0, rw - 1)
                    rgbOut[y * w + x] = srcRgb[sy * rw + sx]
                }
            }
        }

        val pose = imuTracker.currentCameraToWorld4x4()
        val frame = DepthFrame(
            width = w,
            height = h,
            depthMeters = decoded.depthMeters,
            confidence = decoded.confidence,
            rgbPacked = rgbOut,
            intrinsics = intrinsics,
            cameraToWorld4x4 = pose,
            timestampNanos = image.timestamp,
            sourceLabel = "Honor Magic 8 Pro Front 3D ToF"
        )
        val median = frame.medianDepthMeters()
        if (median > 0.14f) imuTracker.updateMeasuredDistance(median)
        onDepthFrame(frame)
    }

    private fun cacheRgbFrame(image: Image) {
        val w = image.width
        val h = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val packed = IntArray(w * h)

        for (row in 0 until h) {
            val yRow = row * yPlane.rowStride
            val uvRow = (row / 2) * uPlane.rowStride
            for (col in 0 until w) {
                val yVal = (yBuf.get(yRow + col * yPlane.pixelStride).toInt() and 0xFF)
                val uvCol = (col / 2) * uPlane.pixelStride
                val uVal = (uBuf.get(uvRow + uvCol).toInt() and 0xFF) - 128
                val vVal = (vBuf.get(uvRow + uvCol).toInt() and 0xFF) - 128

                val r = (yVal + 1.370705f * vVal).toInt().coerceIn(0, 255)
                val g = (yVal - 0.337633f * uVal - 0.698001f * vVal).toInt().coerceIn(0, 255)
                val b = (yVal + 1.732446f * uVal).toInt().coerceIn(0, 255)
                packed[row * w + col] = (r shl 16) or (g shl 8) or b
            }
        }
        latestRgbW = w
        latestRgbH = h
        latestRgbLuma = packed
    }

    private fun extractIntrinsics(chars: CameraCharacteristics, w: Int, h: Int): CameraIntrinsics {
        val raw = chars.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
        val active = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        if (raw != null && raw.size >= 4 && active != null && active.width() > 0 && active.height() > 0) {
            val scaleX = w.toFloat() / active.width().toFloat()
            val scaleY = h.toFloat() / active.height().toFloat()
            if (raw[0] > 1f && raw[1] > 1f) {
                return CameraIntrinsics(
                    fx = raw[0] * scaleX,
                    fy = raw[1] * scaleY,
                    cx = raw[2] * scaleX,
                    cy = raw[3] * scaleY
                )
            }
        }
        // Honor Magic 8 Pro front 90° FOV approximate pinhole fallback
        val f = w * 0.52f
        return CameraIntrinsics(fx = f, fy = f, cx = w * 0.5f, cy = h * 0.5f)
    }

    fun stop() {
        isStreaming = false
        imuTracker.stop()
        try { captureSession?.close() } catch (_: Throwable) {}
        try { cameraDevice?.close() } catch (_: Throwable) {}
        try { depthReader?.close() } catch (_: Throwable) {}
        try { rgbReader?.close() } catch (_: Throwable) {}
        captureSession = null
        cameraDevice = null
        depthReader = null
        rgbReader = null
        bgThread?.quitSafely()
        bgThread = null
        bgHandler = null
    }
}
