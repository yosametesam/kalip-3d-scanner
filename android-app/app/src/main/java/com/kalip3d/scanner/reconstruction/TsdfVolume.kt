package com.kalip3d.scanner.reconstruction

import com.kalip3d.scanner.sensor.DepthFrame
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Volumetric Truncated Signed Distance Field (TSDF) fusion grid (Curless & Levoy / KinectFusion).
 * Integrates multi-angle metric depth frames + aligned RGB textures from Honor Magic 8 Pro 3D ToF
 * or Meta Quest 3 Stereo/Environment Depth into a dense 3D voxel volume centered at the scanned object.
 */
class TsdfVolume(
    val preset: ScanQualityPreset,
    val centerX: Float = 0f,
    val centerY: Float = 0f,
    val centerZ: Float = 0f
) {
    val res: Int = preset.gridResolution
    val voxelSize: Float = preset.voxelSizeMeters
    val truncation: Float = preset.truncationMeters
    val halfExtent: Float = (res * voxelSize) * 0.5f

    val originX: Float = centerX - halfExtent
    val originY: Float = centerY - halfExtent
    val originZ: Float = centerZ - halfExtent

    private val totalVoxels: Int = res * res * res
    val tsdf: FloatArray = FloatArray(totalVoxels) { 1.0f }
    val weight: FloatArray = FloatArray(totalVoxels)
    val colorR: FloatArray = FloatArray(totalVoxels)
    val colorG: FloatArray = FloatArray(totalVoxels)
    val colorB: FloatArray = FloatArray(totalVoxels)

    // 36 azimuth sectors x 3 elevation bands = 108 coverage bins around the object
    private val azimuthBins = 36
    private val elevationBins = 3
    private val coverageHits = IntArray(azimuthBins * elevationBins)

    var integratedFrames: Int = 0
        private set

    fun reset() {
        tsdf.fill(1.0f)
        weight.fill(0f)
        colorR.fill(0f)
        colorG.fill(0f)
        colorB.fill(0f)
        coverageHits.fill(0)
        integratedFrames = 0
    }

    fun index(x: Int, y: Int, z: Int): Int = (z * res + y) * res + x

    /**
     * Integrates one calibrated metric depth frame into the TSDF grid.
     * Uses voxel projection into the camera image plane (standard KinectFusion forward projection),
     * skipping voxels outside frustum or behind truncation band.
     */
    fun integrate(rawFrame: DepthFrame): IntegrationStats {
        val frame = DepthFrameProcessor.prepareForFusion(rawFrame, preset)
        val c2w = frame.cameraToWorld4x4
        val w2c = invertRigidTransform4x4(c2w)

        // Track camera orbit sector on the 360° coverage dome
        val camWorldX = c2w[3] - centerX
        val camWorldY = c2w[7] - centerY
        val camWorldZ = c2w[11] - centerZ
        recordCoverageAngle(camWorldX, camWorldY, camWorldZ)

        val fx = frame.intrinsics.fx
        val fy = frame.intrinsics.fy
        val cx = frame.intrinsics.cx
        val cy = frame.intrinsics.cy
        val w = frame.width
        val h = frame.height
        val depth = frame.depthMeters
        val conf = frame.confidence
        val rgb = frame.rgbPacked

        val r00 = w2c[0]; val r01 = w2c[1]; val r02 = w2c[2]; val t0 = w2c[3]
        val r10 = w2c[4]; val r11 = w2c[5]; val r12 = w2c[6]; val t1 = w2c[7]
        val r20 = w2c[8]; val r21 = w2c[9]; val r22 = w2c[10]; val t2 = w2c[11]

        val minConf = preset.minConfidence
        val maxWeight = preset.maxWeightPerVoxel
        val invTrunc = 1.0f / truncation
        var updatedVoxels = 0

        for (vz in 0 until res) {
            val wz = originZ + (vz + 0.5f) * voxelSize
            val zBaseX = r02 * wz + t0
            val zBaseY = r12 * wz + t1
            val zBaseZ = r22 * wz + t2
            val zIdxOffset = vz * res * res

            for (vy in 0 until res) {
                val wy = originY + (vy + 0.5f) * voxelSize
                val yzX = r01 * wy + zBaseX
                val yzY = r11 * wy + zBaseY
                val yzZ = r21 * wy + zBaseZ
                val yzIdxOffset = zIdxOffset + vy * res

                for (vx in 0 until res) {
                    val wx = originX + (vx + 0.5f) * voxelSize
                    val camZ = r20 * wx + yzZ
                    if (camZ <= 0.08f) continue

                    val camX = r00 * wx + yzX
                    val camY = r10 * wx + yzY

                    val invZ = 1.0f / camZ
                    val u = (camX * fx * invZ + cx).roundToInt()
                    val v = (camY * fy * invZ + cy).roundToInt()

                    if (u < 0 || u >= w || v < 0 || v >= h) continue

                    val pIdx = v * w + u
                    val measuredDepth = depth[pIdx]
                    if (measuredDepth <= 0.08f) continue
                    val pixelConf = conf[pIdx]
                    if (pixelConf < minConf) continue

                    val sdf = measuredDepth - camZ
                    if (sdf < -truncation) continue

                    val clampedTsdf = (sdf * invTrunc).coerceIn(-1.0f, 1.0f)
                    val obsWeight = pixelConf
                    val vIdx = yzIdxOffset + vx
                    val prevWeight = weight[vIdx]
                    val newWeight = (prevWeight + obsWeight).coerceAtMost(maxWeight)
                    val invSum = 1.0f / (prevWeight + obsWeight)

                    tsdf[vIdx] = (tsdf[vIdx] * prevWeight + clampedTsdf * obsWeight) * invSum
                    weight[vIdx] = newWeight

                    // Integrate RGB albedo primarily near the zero-crossing surface band
                    if (sdf <= truncation) {
                        val packed = rgb[pIdx]
                        val r = ((packed ushr 16) and 0xFF).toFloat()
                        val g = ((packed ushr 8) and 0xFF).toFloat()
                        val b = (packed and 0xFF).toFloat()
                        colorR[vIdx] = (colorR[vIdx] * prevWeight + r * obsWeight) * invSum
                        colorG[vIdx] = (colorG[vIdx] * prevWeight + g * obsWeight) * invSum
                        colorB[vIdx] = (colorB[vIdx] * prevWeight + b * obsWeight) * invSum
                    }
                    updatedVoxels++
                }
            }
        }

        integratedFrames++
        return IntegrationStats(
            frameNumber = integratedFrames,
            updatedVoxels = updatedVoxels,
            coveragePercent = coveragePercent(),
            activeSurfaceVoxels = countSurfaceVoxels()
        )
    }

    private fun recordCoverageAngle(dx: Float, dy: Float, dz: Float) {
        val horiz = sqrt(dx * dx + dz * dz).coerceAtLeast(1e-5f)
        val az = atan2(dz, dx) // [-pi, pi]
        val el = atan2(dy, horiz) // [-pi/2, pi/2]

        val azNorm = ((az + Math.PI) / (2.0 * Math.PI)).toFloat().coerceIn(0f, 0.9999f)
        val azIdx = floor(azNorm * azimuthBins).toInt().coerceIn(0, azimuthBins - 1)
        val elIdx = when {
            el < -0.15f -> 0
            el > 0.28f -> 2
            else -> 1
        }
        // Camera horizontal FOV covers ~30° of object surface around the optical axis (±1 adjacent 10° sector)
        for (delta in -1..1) {
            val wrapped = (azIdx + delta + azimuthBins) % azimuthBins
            coverageHits[elIdx * azimuthBins + wrapped]++
        }
    }

    /** Returns 0..100 coverage percentage weighted toward the main horizontal orbit ring + elevated passes. */
    fun coveragePercent(): Float {
        var coveredAzimuth = 0
        for (a in 0 until azimuthBins) {
            val totalForAz = coverageHits[a] + coverageHits[azimuthBins + a] + coverageHits[2 * azimuthBins + a]
            if (totalForAz > 0) coveredAzimuth++
        }
        val ringScore = coveredAzimuth.toFloat() / azimuthBins.toFloat()
        var multiBandCovered = 0
        for (hit in coverageHits) {
            if (hit > 0) multiBandCovered++
        }
        val domeScore = multiBandCovered.toFloat() / coverageHits.size.toFloat()
        return ((ringScore * 0.72f + domeScore * 0.28f) * 100f).coerceIn(0f, 100f)
    }

    fun coverageSectorArray(): IntArray {
        val sectors = IntArray(azimuthBins)
        for (a in 0 until azimuthBins) {
            sectors[a] = coverageHits[a] + coverageHits[azimuthBins + a] + coverageHits[2 * azimuthBins + a]
        }
        return sectors
    }

    fun countSurfaceVoxels(): Int {
        var count = 0
        for (i in 0 until totalVoxels) {
            if (weight[i] > 0.2f && tsdf[i] > -0.6f && tsdf[i] < 0.6f) {
                count++
            }
        }
        return count
    }

    companion object {
        /**
         * Inverts a rigid 4x4 row-major transform [R | t; 0 0 0 1] -> [R^T | -R^T t; 0 0 0 1].
         */
        fun invertRigidTransform4x4(m: FloatArray): FloatArray {
            val inv = FloatArray(16)
            inv[0] = m[0]; inv[1] = m[4]; inv[2] = m[8]
            inv[4] = m[1]; inv[5] = m[5]; inv[6] = m[9]
            inv[8] = m[2]; inv[9] = m[6]; inv[10] = m[10]

            val tx = m[3]; val ty = m[7]; val tz = m[11]
            inv[3] = -(inv[0] * tx + inv[1] * ty + inv[2] * tz)
            inv[7] = -(inv[4] * tx + inv[5] * ty + inv[6] * tz)
            inv[11] = -(inv[8] * tx + inv[9] * ty + inv[10] * tz)
            inv[12] = 0f; inv[13] = 0f; inv[14] = 0f; inv[15] = 1f
            return inv
        }
    }
}

data class IntegrationStats(
    val frameNumber: Int,
    val updatedVoxels: Int,
    val coveragePercent: Float,
    val activeSurfaceVoxels: Int
)
