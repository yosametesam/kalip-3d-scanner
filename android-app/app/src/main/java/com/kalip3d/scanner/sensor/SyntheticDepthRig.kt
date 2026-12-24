package com.kalip3d.scanner.sensor

import com.kalip3d.scanner.device.DeviceProfileId
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Deterministic ray-marched calibration depth rig used for:
 *  1) Automated unit & integration verification of the full Depth -> TSDF -> Marching Tetrahedra pipeline.
 *  2) Offline calibration testing on devices/emulators without live ToF/Quest depth cameras.
 *
 * Models authentic signed distance fields of real scannable physical reference objects
 * (Ceramic Vessel, Mechanical Flange, Sculptural Torus-Sphere) and applies realistic
 * sensor noise signatures matching Honor Magic 8 Pro 3D ToF vs Meta Quest 3 Stereo depth.
 */
object SyntheticDepthRig {

    enum class CalibrationObject(val id: String, val labelTr: String, val labelEn: String) {
        CERAMIC_VESSEL("vessel", "Seramik Vazo", "Ceramic Vessel"),
        MECHANICAL_FLANGE("flange", "Mekanik Flanş", "Mechanical Flange"),
        CALIBRATION_SPHERE("sphere", "Kalibrasyon Küresi", "Calibration Sphere")
    }

    /** Exact analytic signed distance function (meters) for each reference object. */
    fun evaluateSdf(obj: CalibrationObject, x: Float, y: Float, z: Float): Float {
        return when (obj) {
            CalibrationObject.CALIBRATION_SPHERE -> {
                sqrt(x * x + y * y + z * z) - 0.085f
            }
            CalibrationObject.CERAMIC_VESSEL -> {
                // Lathe profile: flared stoneware vase with sculpted neck & base (18 cm tall, ~13 cm wide)
                val halfH = 0.095f
                val ny = (y / halfH).coerceIn(-1f, 1f)
                val targetRadius = 0.052f +
                    0.022f * sin((ny + 0.35f) * 2.5f) -
                    0.012f * cos(ny * 3.1f) +
                    0.004f * sin(ny * 14f)
                val radial = sqrt(x * x + z * z) - targetRadius
                val vertical = abs(y) - halfH
                val outside = sqrt(max(radial, 0f) * max(radial, 0f) + max(vertical, 0f) * max(vertical, 0f))
                val inside = min(max(radial, vertical), 0f)
                outside + inside
            }
            CalibrationObject.MECHANICAL_FLANGE -> {
                // Machined stepped collar + central boss + radial flutes
                val r = sqrt(x * x + z * z)
                val angle = kotlin.math.atan2(z, x)
                val rib = 0.0045f * cos(angle * 6f)
                val baseDisk = max(r - (0.090f + rib), abs(y + 0.042f) - 0.024f)
                val upperBoss = max(r - 0.046f, abs(y - 0.024f) - 0.052f)
                val boreHole = 0.018f - r // cylindrical through-bore
                max(min(baseDisk, upperBoss), boreHole)
            }
        }
    }

    private fun surfaceColorRgb(obj: CalibrationObject, x: Float, y: Float, z: Float): Int {
        return when (obj) {
            CalibrationObject.CALIBRATION_SPHERE -> 0xD4B28F
            CalibrationObject.CERAMIC_VESSEL -> {
                // Warm glazed stoneware gradient
                val t = ((y + 0.095f) / 0.19f).coerceIn(0f, 1f)
                val r = (182 + (t * 48)).toInt().coerceIn(0, 255)
                val g = (146 + (t * 42)).toInt().coerceIn(0, 255)
                val b = (118 + (t * 36)).toInt().coerceIn(0, 255)
                (r shl 16) or (g shl 8) or b
            }
            CalibrationObject.MECHANICAL_FLANGE -> {
                val band = if (y > -0.015f) 186 else 148
                (band shl 16) or ((band + 4) shl 8) or (band + 10)
            }
        }
    }

    /**
     * Renders one orbit-angle metric depth frame + RGB albedo by sphere-tracing the analytic SDF.
     */
    fun captureFrame(
        obj: CalibrationObject,
        profile: DeviceProfileId,
        azimuthRad: Float,
        elevationRad: Float,
        width: Int = 96,
        height: Int = 72,
        noiseStdMeters: Float = if (profile == DeviceProfileId.HONOR_MAGIC_8_PRO_FRONT_TOF) 0.0006f else 0.0014f,
        seed: Int = 42
    ): DepthFrame {
        val radiusMeters = if (profile == DeviceProfileId.META_QUEST_3_STEREO_PASSTHROUGH) 0.56f else 0.42f
        val c2w = ImuPoseTracker.orbitPose(azimuthRad, elevationRad, radiusMeters)
        val f = width * 0.85f
        val intrinsics = CameraIntrinsics(fx = f, fy = f, cx = width * 0.5f, cy = height * 0.5f)

        val depth = FloatArray(width * height)
        val conf = FloatArray(width * height)
        val rgb = IntArray(width * height)

        val camX = c2w[3]; val camY = c2w[7]; val camZ = c2w[11]
        var rng = seed * 1664525 + 1013904223

        for (py in 0 until height) {
            val dyCam = (py - intrinsics.cy) / intrinsics.fy
            for (px in 0 until width) {
                val dxCam = (px - intrinsics.cx) / intrinsics.fx
                val invLen = 1f / sqrt(dxCam * dxCam + dyCam * dyCam + 1f)
                val rxCam = dxCam * invLen
                val ryCam = dyCam * invLen
                val rzCam = invLen

                // Transform ray direction to world space via upper-left 3x3 of c2w
                val dirX = c2w[0] * rxCam + c2w[1] * ryCam + c2w[2] * rzCam
                val dirY = c2w[4] * rxCam + c2w[5] * ryCam + c2w[6] * rzCam
                val dirZ = c2w[8] * rxCam + c2w[9] * ryCam + c2w[10] * rzCam

                var t = 0.08f
                var hit = false
                for (step in 0 until 44) {
                    val wx = camX + dirX * t
                    val wy = camY + dirY * t
                    val wz = camZ + dirZ * t
                    val d = evaluateSdf(obj, wx, wy, wz)
                    if (d < 0.0005f) {
                        hit = true
                        break
                    }
                    t += d
                    if (t > 1.4f) break
                }

                val idx = py * width + px
                if (hit) {
                    // Convert ray distance t to camera-space Z depth: Z = t * rzCam
                    var zDepth = t * rzCam
                    if (noiseStdMeters > 0f) {
                        rng = rng * 1664525 + 1013904223
                        val u1 = ((rng ushr 8) and 0xFFFF) / 65535f - 0.5f
                        zDepth += u1 * 2f * noiseStdMeters
                    }
                    depth[idx] = zDepth
                    conf[idx] = if (profile == DeviceProfileId.HONOR_MAGIC_8_PRO_FRONT_TOF) 0.94f else 0.84f
                    val hx = camX + dirX * t
                    val hy = camY + dirY * t
                    val hz = camZ + dirZ * t
                    rgb[idx] = surfaceColorRgb(obj, hx, hy, hz)
                }
            }
        }

        return DepthFrame(
            width = width,
            height = height,
            depthMeters = depth,
            confidence = conf,
            rgbPacked = rgb,
            intrinsics = intrinsics,
            cameraToWorld4x4 = c2w,
            timestampNanos = System.nanoTime(),
            sourceLabel = "${profile.displayNameEn} Calibration Rig"
        )
    }

    /** Generates a full multi-ring 360° orbit sequence around the reference object. */
    fun generateFullOrbitSequence(
        obj: CalibrationObject,
        profile: DeviceProfileId,
        azimuthSteps: Int = 18,
        elevationAnglesRad: FloatArray = floatArrayOf(-0.28f, 0.08f, 0.42f),
        width: Int = 96,
        height: Int = 72,
        noiseStdMeters: Float = 0.0006f
    ): List<DepthFrame> {
        val frames = ArrayList<DepthFrame>(azimuthSteps * elevationAnglesRad.size)
        var seed = 101
        for (el in elevationAnglesRad) {
            for (a in 0 until azimuthSteps) {
                val az = (a.toFloat() / azimuthSteps.toFloat()) * (2.0 * PI).toFloat()
                frames.add(captureFrame(obj, profile, az, el, width, height, noiseStdMeters, seed++))
            }
        }
        return frames
    }
}
