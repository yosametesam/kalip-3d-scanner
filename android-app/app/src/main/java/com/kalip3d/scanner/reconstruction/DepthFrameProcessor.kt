package com.kalip3d.scanner.reconstruction

import com.kalip3d.scanner.sensor.CameraIntrinsics
import com.kalip3d.scanner.sensor.DepthFrame
import kotlin.math.abs
import kotlin.math.exp

/**
 * Decodes raw Android Camera2 ImageFormat.DEPTH16 buffers and performs
 * edge-preserving bilateral depth filtering to suppress Time-of-Flight flying pixels
 * and stereo disparity noise while maintaining sharp object edges.
 */
object DepthFrameProcessor {

    data class DecodedDepth16(
        val depthMeters: FloatArray,
        val confidence: FloatArray
    )

    /**
     * Decodes Android Camera2 DEPTH16 16-bit little-endian samples:
     *  - Bits 0..12 (0x1FFF): range in millimeters (0 = invalid)
     *  - Bits 13..15 (0xE000): 3-bit confidence:
     *      0 -> 1.0 (100% confidence per Android ImageFormat.DEPTH16 spec)
     *      1 -> 0.0 (0% confidence)
     *      2..7 -> (c - 1) / 7f mapped linearly, or per Android spec:
     *              confidence = if (c == 0) 1f else (c - 1f) / 7f
     */
    fun decodeDepth16Samples(
        rawSamples: ShortArray,
        minRangeMeters: Float = 0.10f,
        maxRangeMeters: Float = 3.50f
    ): DecodedDepth16 {
        val n = rawSamples.size
        val depthMeters = FloatArray(n)
        val confidence = FloatArray(n)

        for (i in 0 until n) {
            val sample = rawSamples[i].toInt() and 0xFFFF
            val rangeMm = sample and 0x1FFF
            val confBits = (sample ushr 13) and 0x07
            val conf = when (confBits) {
                0 -> 1.0f
                1 -> 0.0f
                else -> (confBits - 1).toFloat() / 7.0f
            }
            val meters = rangeMm * 0.001f
            if (rangeMm > 0 && meters in minRangeMeters..maxRangeMeters && conf > 0f) {
                depthMeters[i] = meters
                confidence[i] = conf
            } else {
                depthMeters[i] = 0f
                confidence[i] = 0f
            }
        }
        return DecodedDepth16(depthMeters, confidence)
    }

    /**
     * Edge-preserving bilateral filter on metric depth map.
     * Smooths flat/curved object surfaces while preserving sharp depth discontinuities (silhouette edges).
     */
    fun bilateralFilter(
        depth: FloatArray,
        width: Int,
        height: Int,
        radius: Int = 2,
        sigmaSpatial: Float = 1.6f,
        sigmaRangeMeters: Float = 0.015f,
        passes: Int = 1
    ): FloatArray {
        if (passes <= 0) return depth.copyOf()

        val invTwoSpatialSq = 1.0f / (2.0f * sigmaSpatial * sigmaSpatial)
        val invTwoRangeSq = 1.0f / (2.0f * sigmaRangeMeters * sigmaRangeMeters)

        // Precompute spatial Gaussian kernel
        val kSize = radius * 2 + 1
        val spatialWeights = FloatArray(kSize * kSize)
        for (dy in -radius..radius) {
            for (dx in -radius..radius) {
                val distSq = (dx * dx + dy * dy).toFloat()
                spatialWeights[(dy + radius) * kSize + (dx + radius)] = exp(-distSq * invTwoSpatialSq)
            }
        }

        var src = depth.copyOf()
        var dst = FloatArray(depth.size)

        repeat(passes) {
            for (y in 0 until height) {
                val rowOffset = y * width
                for (x in 0 until width) {
                    val center = src[rowOffset + x]
                    if (center <= 0.05f) {
                        dst[rowOffset + x] = 0f
                        continue
                    }

                    var weightedSum = 0f
                    var weightTotal = 0f

                    val yMin = (y - radius).coerceAtLeast(0)
                    val yMax = (y + radius).coerceAtMost(height - 1)
                    val xMin = (x - radius).coerceAtLeast(0)
                    val xMax = (x + radius).coerceAtMost(width - 1)

                    for (ny in yMin..yMax) {
                        val nRow = ny * width
                        val kRow = (ny - y + radius) * kSize
                        for (nx in xMin..xMax) {
                            val neighbor = src[nRow + nx]
                            if (neighbor <= 0.05f) continue
                            val diff = abs(neighbor - center)
                            if (diff > sigmaRangeMeters * 3.0f) continue
                            val wSpatial = spatialWeights[kRow + (nx - x + radius)]
                            val wRange = exp(-(diff * diff) * invTwoRangeSq)
                            val w = wSpatial * wRange
                            weightedSum += neighbor * w
                            weightTotal += w
                        }
                    }

                    dst[rowOffset + x] = if (weightTotal > 1e-6f) weightedSum / weightTotal else center
                }
            }
            val tmp = src
            src = dst
            dst = tmp
        }

        return src
    }

    /**
     * Unprojects pixel (u, v) with metric depth Z into camera-space (X, Y, Z) meters.
     */
    fun unprojectToCameraSpace(
        u: Float,
        v: Float,
        depthMeters: Float,
        intrinsics: CameraIntrinsics,
        outPoint: FloatArray
    ) {
        outPoint[0] = (u - intrinsics.cx) * depthMeters / intrinsics.fx
        outPoint[1] = (v - intrinsics.cy) * depthMeters / intrinsics.fy
        outPoint[2] = depthMeters
    }

    /**
     * Applies preset bilateral denoising to produce a cleaned DepthFrame ready for TSDF fusion.
     */
    fun prepareForFusion(frame: DepthFrame, preset: ScanQualityPreset): DepthFrame {
        if (preset.bilateralPasses <= 0) return frame
        val filtered = bilateralFilter(
            depth = frame.depthMeters,
            width = frame.width,
            height = frame.height,
            radius = if (preset == ScanQualityPreset.ULTRA) 2 else 1,
            sigmaSpatial = 1.5f,
            sigmaRangeMeters = preset.truncationMeters * 0.9f,
            passes = preset.bilateralPasses
        )
        return DepthFrame(
            width = frame.width,
            height = frame.height,
            depthMeters = filtered,
            confidence = frame.confidence,
            rgbPacked = frame.rgbPacked,
            intrinsics = frame.intrinsics,
            cameraToWorld4x4 = frame.cameraToWorld4x4,
            timestampNanos = frame.timestampNanos,
            sourceLabel = frame.sourceLabel
        )
    }
}
