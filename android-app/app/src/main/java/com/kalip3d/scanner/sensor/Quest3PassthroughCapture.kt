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
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Meta Quest 3 / 3S Sensor Capture Pipeline using official Horizon OS Passthrough Camera API
 * (Android Camera2 with horizonos.permission.HEADSET_CAMERA + com.meta.extra_metadata.*)
 * and an OpenXR XR_META_environment_depth ingestion adapter.
 *
 * Streams live Passthrough RGB + Stereo Depth heatmap previews to the studio and integrates
 * metric stereo depth frames into TsdfVolume when scanning is active.
 */
class Quest3PassthroughCapture(
    private val context: Context,
    private val hardwareConfig: ResolvedHardwareConfiguration,
    private val imuTracker: ImuPoseTracker,
    private val onDepthFrame: (DepthFrame) -> Unit,
    private val onPreviewFrame: (rgbJpegBase64: String, depthJpegBase64: String, medianMm: Float, w: Int, h: Int) -> Unit,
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

    private val procW = 160
    private val procH = 120
    private var baselineMeters = 0.064f
    private var intrinsics = CameraIntrinsics(fx = 120f, fy = 120f, cx = 80f, cy = 60f)

    @Volatile
    private var lastLeftLuma: ByteArray? = null
    @Volatile
    private var lastLeftRgb: IntArray? = null
    @Volatile
    private var lastRightLuma: ByteArray? = null
    @Volatile
    private var lastStereoTsNs: Long = 0L
    @Volatile
    private var lastPreviewMs: Long = 0L
    @Volatile
    var isStreaming: Boolean = false
        private set
    @Volatile
    var isScanning: Boolean = false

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
        if (isScanning) {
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
    }

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        stop()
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
                ?.minByOrNull { abs(it.width - 320) }
                ?: android.util.Size(320, 240)

            intrinsics = resolveIntrinsics(leftChars, procW, procH)
            baselineMeters = resolveStereoBaseline(leftChars, rightChars)
            imuTracker.start(initialOrbitMeters = 0.65f)

            leftReader = ImageReader.newInstance(chosen.width, chosen.height, ImageFormat.YUV_420_888, 2).apply {
                setOnImageAvailableListener({ r ->
                    val img = try { r.acquireLatestImage() } catch (_: Throwable) { null } ?: return@setOnImageAvailableListener
                    try {
                        val (luma, rgb) = HonorFrontTofCapture.extractUprightLumaAndRgb(img, procW, procH, 0, false)
                        lastLeftLuma = luma
                        lastLeftRgb = rgb
                        lastStereoTsNs = img.timestamp
                        processStereoPair()
                    } catch (_: Throwable) {
                    } finally {
                        try { img.close() } catch (_: Throwable) {}
                    }
                }, handler)
            }

            if (rightId != null) {
                rightReader = ImageReader.newInstance(chosen.width, chosen.height, ImageFormat.YUV_420_888, 2).apply {
                    setOnImageAvailableListener({ r ->
                        val img = try { r.acquireLatestImage() } catch (_: Throwable) { null } ?: return@setOnImageAvailableListener
                        try {
                            val (luma, _) = HonorFrontTofCapture.extractUprightLumaAndRgb(img, procW, procH, 0, false)
                            lastRightLuma = luma
                            processStereoPair()
                        } catch (_: Throwable) {
                        } finally {
                            try { img.close() } catch (_: Throwable) {}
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

    private fun processStereoPair() {
        val left = lastLeftLuma ?: return
        val rgb = lastLeftRgb ?: return
        val right = lastRightLuma
        var depthArr: FloatArray? = null
        var medianMm = 0f

        if (right != null && left.size == procW * procH && right.size == procW * procH) {
            val stereo = StereoDepthEstimator.estimateMetricDepth(
                leftLuma = left,
                rightLuma = right,
                width = procW,
                height = procH,
                focalLengthPx = intrinsics.fx,
                baselineMeters = baselineMeters,
                minDisparity = 3,
                maxDisparity = 32,
                windowRadius = 2,
                minDepthMeters = 0.25f,
                maxDepthMeters = 2.60f
            )
            depthArr = stereo.depthMeters
            val frame = DepthFrame(
                width = procW,
                height = procH,
                depthMeters = stereo.depthMeters,
                confidence = stereo.confidence,
                rgbPacked = rgb,
                intrinsics = intrinsics,
                cameraToWorld4x4 = imuTracker.currentCameraToWorld4x4(),
                timestampNanos = lastStereoTsNs,
                sourceLabel = "Meta Quest 3 Stereo Passthrough"
            )
            val med = frame.medianDepthMeters()
            if (med > 0.25f) {
                medianMm = med * 1000f
                imuTracker.updateMeasuredDistance(med)
            }
            if (isScanning) {
                onDepthFrame(frame)
            }
        }

        val nowMs = System.currentTimeMillis()
        if (nowMs - lastPreviewMs >= 75L) {
            lastPreviewMs = nowMs
            val rgbJpeg = HonorFrontTofCapture.encodeRgbToJpegBase64(rgb, procW, procH, 70)
            val depthJpeg = depthArr?.let { HonorFrontTofCapture.encodeDepthHeatmapJpegBase64(it, procW, procH, isQuest = true) } ?: ""
            onPreviewFrame(rgbJpeg, depthJpeg, medianMm, procW, procH)
        }
    }

    private fun resolveStereoBaseline(left: CameraCharacteristics, right: CameraCharacteristics?): Float {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && right != null) {
            val tl = left.get(CameraCharacteristics.LENS_POSE_TRANSLATION)
            val tr = right.get(CameraCharacteristics.LENS_POSE_TRANSLATION)
            if (tl != null && tr != null && tl.size >= 3 && tr.size >= 3) {
                val dist = sqrt((tr[0] - tl[0]) * (tr[0] - tl[0]) + (tr[1] - tl[1]) * (tr[1] - tl[1]) + (tr[2] - tl[2]) * (tr[2] - tl[2]))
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
        isScanning = false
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
