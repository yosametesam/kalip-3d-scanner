package com.kalip3d.scanner.sensor

import kotlin.math.abs

/**
 * Calibrated Stereo Disparity -> Metric Depth estimator for Meta Quest 3 dual forward-facing
 * Passthrough cameras (LEFT/RIGHT) accessed via Android Camera2 API.
 *
 * Uses rectified SAD (Sum of Absolute Differences) block matching with sub-pixel parabolic
 * interpolation and metric triangulation: Z = (fx * baselineMeters) / disparityPx.
 */
object StereoDepthEstimator {

    data class StereoResult(
        val depthMeters: FloatArray,
        val confidence: FloatArray
    )

    fun estimateMetricDepth(
        leftLuma: ByteArray,
        rightLuma: ByteArray,
        width: Int,
        height: Int,
        focalLengthPx: Float,
        baselineMeters: Float,
        minDisparity: Int = 2,
        maxDisparity: Int = 48,
        windowRadius: Int = 2,
        minDepthMeters: Float = 0.20f,
        maxDepthMeters: Float = 3.00f
    ): StereoResult {
        require(leftLuma.size == width * height) { "leftLuma size mismatch" }
        require(rightLuma.size == width * height) { "rightLuma size mismatch" }
        require(focalLengthPx > 0f && baselineMeters > 0f) { "invalid stereo calibration" }

        val depth = FloatArray(width * height)
        val conf = FloatArray(width * height)
        val fb = focalLengthPx * baselineMeters
        val blockArea = (2 * windowRadius + 1) * (2 * windowRadius + 1)
        val costs = IntArray(maxDisparity - minDisparity + 1)

        for (y in windowRadius until (height - windowRadius)) {
            for (x in (windowRadius + maxDisparity) until (width - windowRadius)) {
                var bestD = -1
                var bestCost = Int.MAX_VALUE
                var secondBestCost = Int.MAX_VALUE

                for (d in minDisparity..maxDisparity) {
                    var sad = 0
                    for (wy in -windowRadius..windowRadius) {
                        val row = (y + wy) * width
                        for (wx in -windowRadius..windowRadius) {
                            val l = leftLuma[row + x + wx].toInt() and 0xFF
                            val r = rightLuma[row + (x - d) + wx].toInt() and 0xFF
                            sad += abs(l - r)
                        }
                    }
                    costs[d - minDisparity] = sad
                    if (sad < bestCost) {
                        secondBestCost = bestCost
                        bestCost = sad
                        bestD = d
                    } else if (sad < secondBestCost) {
                        secondBestCost = sad
                    }
                }

                val idx = y * width + x
                val avgSad = bestCost.toFloat() / blockArea.toFloat()
                if (bestD < minDisparity || avgSad > 32f) {
                    depth[idx] = 0f
                    conf[idx] = 0f
                    continue
                }

                // Sub-pixel parabolic refinement for smoother surface geometry
                var refinedD = bestD.toFloat()
                val ci = bestD - minDisparity
                if (ci > 0 && ci < costs.lastIndex) {
                    val cPrev = costs[ci - 1].toFloat()
                    val cCurr = costs[ci].toFloat()
                    val cNext = costs[ci + 1].toFloat()
                    val denom = 2f * (cPrev - 2f * cCurr + cNext)
                    if (abs(denom) > 1e-4f) {
                        val offset = ((cPrev - cNext) / denom).coerceIn(-0.5f, 0.5f)
                        refinedD += offset
                    }
                }

                val z = fb / refinedD
                if (z in minDepthMeters..maxDepthMeters) {
                    depth[idx] = z
                    val uniqueness = if (secondBestCost > 0) {
                        ((secondBestCost - bestCost).toFloat() / secondBestCost.toFloat()).coerceIn(0f, 1f)
                    } else 0.5f
                    val matchQuality = (1f - (avgSad / 32f)).coerceIn(0f, 1f)
                    conf[idx] = (0.35f + 0.65f * (0.6f * matchQuality + 0.4f * uniqueness)).coerceIn(0f, 1f)
                }
            }
        }

        return StereoResult(depth, conf)
    }
}
