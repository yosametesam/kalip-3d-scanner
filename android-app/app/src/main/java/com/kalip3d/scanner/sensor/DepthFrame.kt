package com.kalip3d.scanner.sensor

/**
 * Pinhole camera calibration parameters extracted from CameraCharacteristics.LENS_INTRINSIC_CALIBRATION
 * or Meta Quest stereo calibration.
 */
data class CameraIntrinsics(
    val fx: Float,
    val fy: Float,
    val cx: Float,
    val cy: Float
)

/**
 * Unified metric depth frame consumed by the TSDF volumetric fusion engine regardless of whether
 * it originated from Honor Magic 8 Pro front 3D ToF/IR, Meta Quest 3 stereo passthrough /
 * XR_META_environment_depth, or the calibration simulator.
 */
class DepthFrame(
    val width: Int,
    val height: Int,
    /** Metric depth in meters (0f indicates invalid/occluded sample). */
    val depthMeters: FloatArray,
    /** Per-pixel confidence in [0f, 1f]. */
    val confidence: FloatArray,
    /** Optional aligned RGB colors packed as 0xRRGGBB per depth pixel. */
    val rgbPacked: IntArray,
    val intrinsics: CameraIntrinsics,
    /** Row-major 4x4 camera-to-world rigid transformation matrix (meters). */
    val cameraToWorld4x4: FloatArray,
    val timestampNanos: Long,
    val sourceLabel: String
) {
    init {
        require(depthMeters.size == width * height) { "depthMeters size mismatch" }
        require(confidence.size == width * height) { "confidence size mismatch" }
        require(rgbPacked.size == width * height) { "rgbPacked size mismatch" }
        require(cameraToWorld4x4.size == 16) { "cameraToWorld4x4 must have 16 elements" }
    }

    fun validPixelRatio(): Float {
        var valid = 0
        for (i in depthMeters.indices) {
            if (depthMeters[i] > 0.05f && confidence[i] > 0.1f) valid++
        }
        return if (depthMeters.isEmpty()) 0f else valid.toFloat() / depthMeters.size.toFloat()
    }

    fun medianDepthMeters(): Float {
        val samples = FloatArray(depthMeters.size)
        var count = 0
        val step = (depthMeters.size / 512).coerceAtLeast(1)
        var i = 0
        while (i < depthMeters.size) {
            val d = depthMeters[i]
            if (d in 0.08f..4.0f && confidence[i] > 0.2f) {
                samples[count++] = d
            }
            i += step
        }
        if (count == 0) return 0f
        samples.sort(0, count)
        return samples[count / 2]
    }
}
