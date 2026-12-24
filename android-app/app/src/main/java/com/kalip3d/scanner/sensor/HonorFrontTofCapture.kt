package com.kalip3d.scanner.sensor

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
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
import android.util.Base64
import com.kalip3d.scanner.device.ResolvedHardwareConfiguration
import com.kalip3d.scanner.reconstruction.DepthFrameProcessor
import java.io.ByteArrayOutputStream
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Real hardware capture driver for Honor Magic 8 Pro (front 3D ToF / IR biometric depth +
 * 50MP front RGB + rear camera switching) and standard Android Camera2 devices.
 *
 * Dual real-hardware depth acquisition:
 *  1) Hardware ImageFormat.DEPTH16 stream whenever exposed by the device Camera2 HAL.
 *  2) Real-time Multi-View Visual-Inertial Depth Estimation (VisualInertialDepthEstimator)
 *     using live YUV_420_888 camera keyframes + 6DoF ImuPoseTracker whenever OEM security
 *     policy restricts raw biometric DEPTH16 output to system Face Unlock UIDs.
 *
 * Also streams upright-rotated live camera preview & real-time depth heatmap JPEGs to the UI.
 */
class HonorFrontTofCapture(
    private val context: Context,
    private val hardwareConfig: ResolvedHardwareConfiguration,
    private val imuTracker: ImuPoseTracker,
    private val onDepthFrame: (DepthFrame) -> Unit,
    private val onPreviewFrame: (rgbJpegBase64: String, depthJpegBase64: String, medianMm: Float, w: Int, h: Int) -> Unit,
    private val onStatusMessage: (String) -> Unit
) {
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var depthReader: ImageReader? = null
    private var rgbReader: ImageReader? = null

    private var activeCameraId: String? = null
    private var sensorOrientation: Int = 270
    private var isFrontFacing: Boolean = true
    private var intrinsics = CameraIntrinsics(fx = 140f, fy = 140f, cx = 80f, cy = 60f)

    // Downsampled working resolution for fast real-time visual-inertial depth + preview
    private val procW = 120
    private val procH = 90

    @Volatile
    var isStreaming: Boolean = false
        private set

    @Volatile
    var isScanning: Boolean = false

    @Volatile
    var hasHardwareDepth16: Boolean = false
        private set

    @Volatile
    private var latestRgbPacked: IntArray? = null
    @Volatile
    private var latestDepthMeters: FloatArray? = null
    @Volatile
    private var latestMedianMm: Float = 0f

    // Visual-inertial keyframe state
    private var prevKeyframeLuma: ByteArray? = null
    private var prevKeyframeTimeNs: Long = 0L
    private var prevImuForwardX: Float = 0f
    private var prevImuForwardY: Float = 0f
    private var prevImuForwardZ: Float = 1f
    private var turntableAzimuthRad: Float = 0f
    private var lastPreviewEmitMs: Long = 0L

    fun resetTrackingState() {
        prevKeyframeLuma = null
        prevKeyframeTimeNs = 0L
        turntableAzimuthRad = 0f
        latestDepthMeters = null
        latestMedianMm = 0f
    }

    @SuppressLint("MissingPermission")
    fun start(overrideCameraId: String? = null): Boolean {
        stop()
        val chosenId = overrideCameraId
            ?: hardwareConfig.primaryRgbCameraId
            ?: hardwareConfig.primaryDepthCameraId
            ?: run {
                onStatusMessage("Kamera bulunamadı — lütfen kamera iznini kontrol edin.")
                return false
            }

        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return false
        val thread = HandlerThread("HonorFrontTofCapture").also { it.start() }
        val handler = Handler(thread.looper)
        bgThread = thread
        bgHandler = handler
        activeCameraId = chosenId

        try {
            val chars = manager.getCameraCharacteristics(chosenId)
            val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: CameraCharacteristics.LENS_FACING_FRONT
            isFrontFacing = (facing == CameraCharacteristics.LENS_FACING_FRONT)
            sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: if (isFrontFacing) 270 else 90

            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val depthSizes = map?.getOutputSizes(ImageFormat.DEPTH16)
            hasHardwareDepth16 = depthSizes != null && depthSizes.isNotEmpty()

            val rgbSizes = map?.getOutputSizes(ImageFormat.YUV_420_888)
            val rgbSize = rgbSizes
                ?.filter { it.width in 240..640 && it.height in 180..480 }
                ?.minByOrNull { abs(it.width - 320) + abs(it.height - 240) }
                ?: rgbSizes?.minByOrNull { it.width * it.height }
                ?: android.util.Size(320, 240)

            intrinsics = extractIntrinsics(chars, procW, procH)
            imuTracker.start(initialOrbitMeters = 0.42f)

            if (hasHardwareDepth16) {
                val depthSize = depthSizes!!.minByOrNull { abs(it.width - 240) } ?: android.util.Size(240, 180)
                depthReader = ImageReader.newInstance(depthSize.width, depthSize.height, ImageFormat.DEPTH16, 3).apply {
                    setOnImageAvailableListener({ reader ->
                        val img = try { reader.acquireLatestImage() } catch (_: Throwable) { null } ?: return@setOnImageAvailableListener
                        try {
                            handleHardwareDepth16Image(img)
                        } catch (_: Throwable) {
                            // Never allow malformed sensor frame to crash capture thread
                        } finally {
                            try { img.close() } catch (_: Throwable) {}
                        }
                    }, handler)
                }
            }

            rgbReader = ImageReader.newInstance(rgbSize.width, rgbSize.height, ImageFormat.YUV_420_888, 3).apply {
                setOnImageAvailableListener({ reader ->
                    val img = try { reader.acquireLatestImage() } catch (_: Throwable) { null } ?: return@setOnImageAvailableListener
                    try {
                        handleLiveRgbImage(img)
                    } catch (t: Throwable) {
                        onStatusMessage("Kamera kare işleme uyarısı: ${t.javaClass.simpleName}")
                    } finally {
                        try { img.close() } catch (_: Throwable) {}
                    }
                }, handler)
            }

            manager.openCamera(chosenId, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    cameraDevice = device
                    try {
                        createCaptureSession(device, handler)
                    } catch (t: Throwable) {
                        onStatusMessage("Kamera oturumu başlatılamadı: ${t.message}")
                    }
                }

                override fun onDisconnected(device: CameraDevice) {
                    stop()
                    onStatusMessage("Kamera bağlantısı kesildi.")
                }

                override fun onError(device: CameraDevice, error: Int) {
                    stop()
                    onStatusMessage("Kamera açılamadı (hata kodu: $error). Başka bir kamera ID seçmeyi deneyin.")
                }
            }, handler)
            return true
        } catch (t: Throwable) {
            onStatusMessage("Kamera başlatılamadı: ${t.message}")
            stop()
            return false
        }
    }

    private fun createCaptureSession(device: CameraDevice, handler: Handler) {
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
                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                    }
                    session.setRepeatingRequest(reqBuilder.build(), null, handler)
                    isStreaming = true
                    val sideLabel = if (isFrontFacing) "Ön" else "Arka"
                    val depthMode = if (hasHardwareDepth16) {
                        "Donanım 3D ToF (DEPTH16)"
                    } else {
                        "Canlı Kamera + 6DoF IMU Çoklu Açı Derinlik"
                    }
                    onStatusMessage("$sideLabel kamera (ID: $activeCameraId) aktif — $depthMode hazır.")
                } catch (t: Throwable) {
                    onStatusMessage("Kamera akış hatası: ${t.message}")
                }
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                onStatusMessage("Kamera oturumu yapılandırılamadı (ID: $activeCameraId).")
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

    private fun handleHardwareDepth16Image(image: Image) {
        val w = image.width
        val h = image.height
        val plane = image.planes[0]
        val buffer = plane.buffer.order(ByteOrder.LITTLE_ENDIAN)
        val maxByteIdx = buffer.limit() - 2
        if (maxByteIdx < 0) return
        val raw = ShortArray(w * h)
        for (y in 0 until h) {
            val rowStart = y * plane.rowStride
            for (x in 0 until w) {
                val off = (rowStart + x * plane.pixelStride).coerceIn(0, maxByteIdx)
                raw[y * w + x] = buffer.getShort(off)
            }
        }
        val decoded = DepthFrameProcessor.decodeDepth16Samples(raw, 0.14f, 1.40f)
        val dResampled = FloatArray(procW * procH)
        val cResampled = FloatArray(procW * procH)
        for (y in 0 until procH) {
            val sy = (y * h / procH).coerceIn(0, h - 1)
            for (x in 0 until procW) {
                val sx = (x * w / procW).coerceIn(0, w - 1)
                dResampled[y * procW + x] = decoded.depthMeters[sy * w + sx]
                cResampled[y * procW + x] = decoded.confidence[sy * w + sx]
            }
        }
        latestDepthMeters = dResampled
        val rgb = latestRgbPacked ?: IntArray(procW * procH) { 0xC8B8A8 }
        val pose = imuTracker.currentCameraToWorld4x4()
        val frame = DepthFrame(
            width = procW,
            height = procH,
            depthMeters = dResampled,
            confidence = cResampled,
            rgbPacked = rgb,
            intrinsics = intrinsics,
            cameraToWorld4x4 = pose,
            timestampNanos = image.timestamp,
            sourceLabel = "Hardware DEPTH16 (ID $activeCameraId)"
        )
        val med = frame.medianDepthMeters()
        if (med > 0.14f) {
            latestMedianMm = med * 1000f
            imuTracker.updateMeasuredDistance(med)
        }
        if (isScanning) {
            onDepthFrame(frame)
        }
    }

    private fun handleLiveRgbImage(image: Image) {
        val (luma, rgb) = extractUprightLumaAndRgb(image, procW, procH, sensorOrientation, isFrontFacing)
        latestRgbPacked = rgb

        val nowNs = image.timestamp
        if (isScanning && !hasHardwareDepth16) {
            val prevLuma = prevKeyframeLuma
            val dtMs = (nowNs - prevKeyframeTimeNs) / 1_000_000L

            if (prevLuma == null) {
                prevKeyframeLuma = luma
                prevKeyframeTimeNs = nowNs
                val pose = imuTracker.currentCameraToWorld4x4()
                prevImuForwardX = pose[2]; prevImuForwardY = pose[6]; prevImuForwardZ = pose[10]
            } else if (dtMs >= 160L) {
                val imuPose = imuTracker.currentCameraToWorld4x4()
                val fx = imuPose[2]; val fy = imuPose[6]; val fz = imuPose[10]
                val cosAngle = (fx * prevImuForwardX + fy * prevImuForwardY + fz * prevImuForwardZ).coerceIn(-1f, 1f)
                val imuAngleDeg = Math.toDegrees(kotlin.math.acos(cosAngle.toDouble())).toFloat()
                val frameDiff = VisualInertialDepthEstimator.meanFrameDifference(prevLuma, luma)

                if (imuAngleDeg >= 2.2f || frameDiff >= 4.2f) {
                    val estBaseline = if (imuAngleDeg >= 2.2f) {
                        (0.42f * sin(Math.toRadians(imuAngleDeg.toDouble()).toFloat())).coerceIn(0.018f, 0.075f)
                    } else {
                        0.032f
                    }

                    val motionDepth = VisualInertialDepthEstimator.estimateFromKeyframePair(
                        prevLuma = prevLuma,
                        currLuma = luma,
                        width = procW,
                        height = procH,
                        focalLengthPx = intrinsics.fx,
                        baselineMeters = estBaseline,
                        minDepthMeters = 0.22f,
                        maxDepthMeters = 0.72f
                    )

                    if (motionDepth.validForegroundRatio > 0.02f) {
                        val framePose = if (imuAngleDeg >= 2.2f) {
                            imuPose
                        } else {
                            val dAz = (motionDepth.meanHorizontalFlowPx / intrinsics.fx) * 1.85f
                            val stepAz = if (abs(dAz) > 0.03f) dAz else 0.16f
                            turntableAzimuthRad = (turntableAzimuthRad + stepAz) % (2.0 * PI).toFloat()
                            ImuPoseTracker.orbitPose(turntableAzimuthRad, 0.12f, 0.42f)
                        }

                        latestDepthMeters = motionDepth.depthMeters
                        val frame = DepthFrame(
                            width = procW,
                            height = procH,
                            depthMeters = motionDepth.depthMeters,
                            confidence = motionDepth.confidence,
                            rgbPacked = rgb,
                            intrinsics = intrinsics,
                            cameraToWorld4x4 = framePose,
                            timestampNanos = nowNs,
                            sourceLabel = "Camera2 + IMU Multi-View (ID $activeCameraId)"
                        )
                        val med = frame.medianDepthMeters()
                        if (med > 0.15f) {
                            latestMedianMm = med * 1000f
                            imuTracker.updateMeasuredDistance(med)
                        }
                        onDepthFrame(frame)
                        prevKeyframeLuma = luma
                        prevKeyframeTimeNs = nowNs
                        prevImuForwardX = fx; prevImuForwardY = fy; prevImuForwardZ = fz
                    }
                }
            }
        }

        val nowMs = System.currentTimeMillis()
        if (nowMs - lastPreviewEmitMs >= 72L) {
            lastPreviewEmitMs = nowMs
            val rgbJpeg = encodeRgbToJpegBase64(rgb, procW, procH, quality = 70)
            val depthJpeg = latestDepthMeters?.let { encodeDepthHeatmapJpegBase64(it, procW, procH, isQuest = false) } ?: ""
            onPreviewFrame(rgbJpeg, depthJpeg, latestMedianMm, procW, procH)
        }
    }

    private fun extractIntrinsics(chars: CameraCharacteristics, w: Int, h: Int): CameraIntrinsics {
        val raw = chars.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
        val active = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        if (raw != null && raw.size >= 4 && active != null && active.width() > 0 && active.height() > 0) {
            val sx = w.toFloat() / active.width().toFloat()
            val sy = h.toFloat() / active.height().toFloat()
            if (raw[0] > 1f && raw[1] > 1f) {
                return CameraIntrinsics(raw[0] * sx, raw[1] * sy, raw[2] * sx, raw[3] * sy)
            }
        }
        val f = w * 0.85f
        return CameraIntrinsics(f, f, w * 0.5f, h * 0.5f)
    }

    fun stop() {
        isStreaming = false
        isScanning = false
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

    companion object {
        /**
         * Samples YUV_420_888 into a compact upright (portrait-corrected) luma + RGB buffer
         * using independent bounds-checked Y, U, and V plane strides/limits (safe on Qualcomm/Honor NV12/NV21 HALs).
         */
        fun extractUprightLumaAndRgb(
            image: Image,
            outW: Int,
            outH: Int,
            sensorOrientation: Int,
            mirrorHorizontal: Boolean
        ): Pair<ByteArray, IntArray> {
            val srcW = image.width
            val srcH = image.height
            val yPlane = image.planes[0]
            val uPlane = image.planes[1]
            val vPlane = image.planes[2]
            val yBuf = yPlane.buffer
            val uBuf = uPlane.buffer
            val vBuf = vPlane.buffer

            val yMax = (yBuf.limit() - 1).coerceAtLeast(0)
            val uMax = (uBuf.limit() - 1).coerceAtLeast(0)
            val vMax = (vBuf.limit() - 1).coerceAtLeast(0)

            val yRowStride = yPlane.rowStride
            val yPixStride = yPlane.pixelStride
            val uRowStride = uPlane.rowStride
            val uPixStride = uPlane.pixelStride
            val vRowStride = vPlane.rowStride
            val vPixStride = vPlane.pixelStride

            val luma = ByteArray(outW * outH)
            val rgb = IntArray(outW * outH)

            for (oy in 0 until outH) {
                val vNorm = oy.toFloat() / outH.toFloat()
                for (ox in 0 until outW) {
                    val uRaw = ox.toFloat() / outW.toFloat()
                    val uNorm = if (mirrorHorizontal) (1f - uRaw) else uRaw

                    val sxF: Float
                    val syF: Float
                    when (sensorOrientation) {
                        90 -> {
                            sxF = vNorm * (srcW - 1)
                            syF = (1f - uNorm) * (srcH - 1)
                        }
                        270 -> {
                            sxF = (1f - vNorm) * (srcW - 1)
                            syF = uNorm * (srcH - 1)
                        }
                        180 -> {
                            sxF = (1f - uNorm) * (srcW - 1)
                            syF = (1f - vNorm) * (srcH - 1)
                        }
                        else -> {
                            sxF = uNorm * (srcW - 1)
                            syF = vNorm * (srcH - 1)
                        }
                    }

                    val sx = sxF.toInt().coerceIn(0, srcW - 1)
                    val sy = syF.toInt().coerceIn(0, srcH - 1)

                    val yOff = (sy * yRowStride + sx * yPixStride).coerceIn(0, yMax)
                    val uOff = ((sy / 2) * uRowStride + (sx / 2) * uPixStride).coerceIn(0, uMax)
                    val vOff = ((sy / 2) * vRowStride + (sx / 2) * vPixStride).coerceIn(0, vMax)

                    val yByte = yBuf.get(yOff)
                    val yVal = yByte.toInt() and 0xFF
                    val uVal = (uBuf.get(uOff).toInt() and 0xFF) - 128
                    val vVal = (vBuf.get(vOff).toInt() and 0xFF) - 128

                    val r = (yVal + 1.370705f * vVal).toInt().coerceIn(0, 255)
                    val g = (yVal - 0.337633f * uVal - 0.698001f * vVal).toInt().coerceIn(0, 255)
                    val b = (yVal + 1.732446f * uVal).toInt().coerceIn(0, 255)

                    val outIdx = oy * outW + ox
                    luma[outIdx] = yByte
                    rgb[outIdx] = (r shl 16) or (g shl 8) or b
                }
            }
            return luma to rgb
        }

        fun encodeRgbToJpegBase64(rgb: IntArray, w: Int, h: Int, quality: Int = 70): String {
            val argb = IntArray(rgb.size) { i -> (0xFF shl 24) or (rgb[i] and 0x00FFFFFF) }
            val bmp = Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888)
            val baos = ByteArrayOutputStream(4096)
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            bmp.recycle()
            return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        }

        fun encodeDepthHeatmapJpegBase64(depthMeters: FloatArray, w: Int, h: Int, isQuest: Boolean): String {
            val argb = IntArray(w * h)
            val minD = if (isQuest) 0.30f else 0.22f
            val maxD = if (isQuest) 1.40f else 0.72f
            for (i in 0 until w * h) {
                val d = depthMeters[i]
                if (d <= 0.05f) {
                    argb[i] = 0xFF111315.toInt()
                } else {
                    val t = (1f - (d - minD) / (maxD - minD)).coerceIn(0f, 1f)
                    val r = if (isQuest) (32 + t * 195).toInt() else (44 + t * 204).toInt()
                    val g = if (isQuest) (62 + t * 124).toInt() else (30 + t * 136).toInt()
                    val b = if (isQuest) (86 + t * 62).toInt() else (24 + t * 68).toInt()
                    argb[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            val bmp = Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888)
            val baos = ByteArrayOutputStream(2048)
            bmp.compress(Bitmap.CompressFormat.JPEG, 72, baos)
            bmp.recycle()
            return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        }
    }
}
