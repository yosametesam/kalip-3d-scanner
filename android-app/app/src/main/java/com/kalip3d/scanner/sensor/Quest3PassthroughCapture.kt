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
import kotlin.math.sqrt

/**
 * Meta Quest 3 / 3S Sensor Capture Pipeline using official Horizon OS Passthrough Camera API
 * (Android Camera2 with horizonos.permission.HEADSET_CAMERA + com.meta.extra_metadata.*)
 * and an OpenXR XR_META_environment_depth ingestion adapter.
 *
 * Captures synchronized Left & Right forward-facing stereo RGB frames, computes exact baseline
 * from LENS_POSE_TRANSLATION extrinsics, and triangulates metric depth maps via StereoDepthEstimator.
 */
class Quest3PassthroughCapture(
    private val context: Context,
    private val hardwareConfig: ResolvedHardwareConfiguration,
    private val imuTracker: ImuPoseTracker,
    private val onDepthFrame: (DepthFrame) -> Unit,
    private val onStatusMessage: (String) -> Unit
) {
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private var leftDevice: CameraDevice? = null
    private var rightDevice: CameraDevice? = null
    private var leftSession: CameraCaptureSession? = null
    private var rightSession: CameraCaptureSession? = null
    private var leftReader: ImageReader? = null
    private var rightReader: ImageReader? = null

    private var captureW = 320
    private var captureH = 240
    private var baselineMeters = 0.064f // Quest 3 stereo RGB baseline (~64 mm)
    private var intrinsics = CameraIntrinsics(fx = 230f, fy = 230f, cx = 160f, cy = 120f)

    @Volatile
    private var lastLeftLuma: ByteArray? = null
    @Volatile
    private var lastLeftRgb: IntArray? = null
    @Volatile
    private var lastRightLuma: ByteArray? = null
    @Volatile
    private var lastStereoTsNs: Long = 0L
    @Volatile
    var isStreaming: Boolean = false
        private set

    /**
     * Optional OpenXR XR_META_environment_depth injection hook.
     * When running inside a full Horizon OS OpenXR spatial session, native C++/JNI code can push
     * linear metric depth swapchain frames directly here, bypassing stereo block matching.
     */
    fun ingestOpenXrEnvironmentDepth(
        width: Int,
        height: Int,
        depthMeters: FloatArray,
        hmdPose4x4: FloatArray,
        xrIntrinsics: CameraIntrinsics,
        timestampNanos: Long
    ) {
        val n = width * height
        val conf = FloatArray(n) { i -> if (depthMeters[i] in 0.25f..3.5f) 0.92f else 0f }
        val rgb = lastLeftRgb?.takeIf { it.size == n } ?: IntArray(n) { 0xB8C2CC }
        onDepthFrame(
            DepthFrame(
                width = width,
                height = height,
                depthMeters = depthMeters,
                confidence = conf,
                rgbPacked = rgb,
                intrinsics = xrIntrinsics,
                cameraToWorld4x4 = hmdPose4x4,
                timestampNanos = timestampNanos,
                sourceLabel = "Meta Quest 3 XR_META_environment_depth"
            )
        )
    }

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        val leftId = hardwareConfig.primaryDepthCameraId ?: run {
            onStatusMessage("Meta Quest 3 passthrough kamera ID bulunamadı.")
            return false
        }
        val rightId = hardwareConfig.secondaryStereoCameraId

        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return false
        val thread = HandlerThread("Quest3PassthroughCapture").also { it.start() }
        val handler = Handler(thread.looper)
        bgThread = thread
        bgHandler = handler

        try {
            val leftChars = manager.getCameraCharacteristics(leftId)
            val rightChars = rightId?.let { manager.getCameraCharacteristics(it) }

            val map = leftChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val chosen = map?.getOutputSizes(ImageFormat.YUV_420_888)
                ?.minByOrNull { kotlin.math.abs(it.width - 320) }
                ?: android.util.Size(320, 240)
            captureW = chosen.width
            captureH = chosen.height

            intrinsics = resolveIntrinsics(leftChars, captureW, captureH)
            baselineMeters = resolveStereoBaseline(leftChars, rightChars)
            imuTracker.start(initialOrbitMeters = 0.65f)

            leftReader = ImageReader.newInstance(captureW, captureH, ImageFormat.YUV_420_888, 2).apply {
                setOnImageAvailableListener({ r ->
                    val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                    try {
                        val (luma, rgb) = extractLumaAndRgb(img)
                        lastLeftLuma = luma
                        lastLeftRgb = rgb
                        lastStereoTsNs = img.timestamp
                        tryEmitStereoDepth()
                    } finally {
                        img.close()
                    }
                }, handler)
            }

            if (rightId != null) {
                rightReader = ImageReader.newInstance(captureW, captureH, ImageFormat.YUV_420_888, 2).apply {
                    setOnImageAvailableListener({ r ->
                        val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                        try {
                            lastRightLuma = extractLumaOnly(img)
                            tryEmitStereoDepth()
                        } finally {
                            img.close()
                        }
                    }, handler)
                }
            }

            manager.openCamera(leftId, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    leftDevice = device
                    openSession(device, leftReader!!, handler) { s ->
                        leftSession = s
                        isStreaming = true
                        onStatusMessage("Meta Quest 3 Sol/Sağ Passthrough stereo derinlik akışı aktif (baz: ${(baselineMeters * 1000).toInt()} mm).")
                    }
                }
                override fun onDisconnected(device: CameraDevice) { stop() }
                override fun onError(device: CameraDevice, error: Int) {
                    onStatusMessage("Quest 3 sol kamera hatası ($error).")
                    stop()
                }
            }, handler)

            if (rightId != null && rightReader != null) {
                manager.openCamera(rightId, object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        rightDevice = device
                        openSession(device, rightReader!!, handler) { s -> rightSession = s }
                    }
                    override fun onDisconnected(device: CameraDevice) {}
                    override fun onError(device: CameraDevice, error: Int) {
                        onStatusMessage("Quest 3 sağ stereo kamera hatası ($error).")
                    }
                }, handler)
            }

            return true
        } catch (t: Throwable) {
            onStatusMessage("Meta Quest 3 Passthrough API başlatılamadı: ${t.message}")
            stop()
            return false
        }
    }

    private fun openSession(
        device: CameraDevice,
        reader: ImageReader,
        handler: Handler,
        onReady: (CameraCaptureSession) -> Unit
    ) {
        val cb = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                val req = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(reader.surface)
                }.build()
                session.setRepeatingRequest(req, null, handler)
                onReady(session)
            }
            override fun onConfigureFailed(session: CameraCaptureSession) {
                onStatusMessage("Quest 3 kamera oturumu yapılandırılamadı.")
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            device.createCaptureSession(
                SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    listOf(OutputConfiguration(reader.surface)),
                    { r -> handler.post(r) },
                    cb
                )
            )
        } else {
            @Suppress("DEPRECATION")
            device.createCaptureSession(listOf(reader.surface), cb, handler)
        }
    }

    private fun tryEmitStereoDepth() {
        val left = lastLeftLuma ?: return
        val right = lastRightLuma ?: return
        val rgb = lastLeftRgb ?: return
        if (left.size != captureW * captureH || right.size != captureW * captureH) return

        val stereo = StereoDepthEstimator.estimateMetricDepth(
            leftLuma = left,
            rightLuma = right,
            width = captureW,
            height = captureH,
            focalLengthPx = intrinsics.fx,
            baselineMeters = baselineMeters,
            minDisparity = 4,
            maxDisparity = 52,
            windowRadius = 2,
            minDepthMeters = 0.25f,
            maxDepthMeters = 2.60f
        )

        val pose = imuTracker.currentCameraToWorld4x4()
        val frame = DepthFrame(
            width = captureW,
            height = captureH,
            depthMeters = stereo.depthMeters,
            confidence = stereo.confidence,
            rgbPacked = rgb,
            intrinsics = intrinsics,
            cameraToWorld4x4 = pose,
            timestampNanos = lastStereoTsNs,
            sourceLabel = "Meta Quest 3 Stereo Passthrough"
        )
        val median = frame.medianDepthMeters()
        if (median > 0.25f) imuTracker.updateMeasuredDistance(median)
        onDepthFrame(frame)
    }

    private fun extractLumaOnly(image: Image): ByteArray {
        val w = image.width; val h = image.height
        val yPlane = image.planes[0]
        val buf = yPlane.buffer
        val out = ByteArray(w * h)
        for (row in 0 until h) {
            val rowStart = row * yPlane.rowStride
            for (col in 0 until w) {
                out[row * w + col] = buf.get(rowStart + col * yPlane.pixelStride)
            }
        }
        return out
    }

    private fun extractLumaAndRgb(image: Image): Pair<ByteArray, IntArray> {
        val w = image.width; val h = image.height
        val yPlane = image.planes[0]; val uPlane = image.planes[1]; val vPlane = image.planes[2]
        val yBuf = yPlane.buffer; val uBuf = uPlane.buffer; val vBuf = vPlane.buffer
        val luma = ByteArray(w * h)
        val rgb = IntArray(w * h)
        for (row in 0 until h) {
            val yRow = row * yPlane.rowStride
            val uvRow = (row / 2) * uPlane.rowStride
            for (col in 0 until w) {
                val yByte = yBuf.get(yRow + col * yPlane.pixelStride)
                val yVal = yByte.toInt() and 0xFF
                luma[row * w + col] = yByte
                val uvCol = (col / 2) * uPlane.pixelStride
                val uVal = (uBuf.get(uvRow + uvCol).toInt() and 0xFF) - 128
                val vVal = (vBuf.get(uvRow + uvCol).toInt() and 0xFF) - 128
                val r = (yVal + 1.370705f * vVal).toInt().coerceIn(0, 255)
                val g = (yVal - 0.337633f * uVal - 0.698001f * vVal).toInt().coerceIn(0, 255)
                val b = (yVal + 1.732446f * uVal).toInt().coerceIn(0, 255)
                rgb[row * w + col] = (r shl 16) or (g shl 8) or b
            }
        }
        return luma to rgb
    }

    private fun resolveStereoBaseline(left: CameraCharacteristics, right: CameraCharacteristics?): Float {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && right != null) {
            val tl = left.get(CameraCharacteristics.LENS_POSE_TRANSLATION)
            val tr = right.get(CameraCharacteristics.LENS_POSE_TRANSLATION)
            if (tl != null && tr != null && tl.size >= 3 && tr.size >= 3) {
                val dx = tr[0] - tl[0]
                val dy = tr[1] - tl[1]
                val dz = tr[2] - tl[2]
                val dist = sqrt(dx * dx + dy * dy + dz * dz)
                if (dist in 0.03f..0.15f) return dist
            }
        }
        return 0.064f
    }

    private fun resolveIntrinsics(chars: CameraCharacteristics, w: Int, h: Int): CameraIntrinsics {
        val raw = chars.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
        val active = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        if (raw != null && raw.size >= 4 && active != null && active.width() > 0 && active.height() > 0) {
            val sx = w.toFloat() / active.width().toFloat()
            val sy = h.toFloat() / active.height().toFloat()
            if (raw[0] > 1f && raw[1] > 1f) {
                return CameraIntrinsics(raw[0] * sx, raw[1] * sy, raw[2] * sx, raw[3] * sy)
            }
        }
        val f = w * 0.72f
        return CameraIntrinsics(f, f, w * 0.5f, h * 0.5f)
    }

    fun stop() {
        isStreaming = false
        imuTracker.stop()
        try { leftSession?.close() } catch (_: Throwable) {}
        try { rightSession?.close() } catch (_: Throwable) {}
        try { leftDevice?.close() } catch (_: Throwable) {}
        try { rightDevice?.close() } catch (_: Throwable) {}
        try { leftReader?.close() } catch (_: Throwable) {}
        try { rightReader?.close() } catch (_: Throwable) {}
        leftSession = null; rightSession = null
        leftDevice = null; rightDevice = null
        leftReader = null; rightReader = null
        bgThread?.quitSafely()
        bgThread = null
        bgHandler = null
    }
}
