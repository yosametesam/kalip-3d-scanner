package com.kalip3d.scanner.sensor

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Real-time Multi-View Visual-Inertial Depth Estimator for live Android Camera2 streams
 * when an OEM restricts raw biometric DEPTH16 output to system Face Unlock UIDs.
 *
 * Consumes consecutive real camera luminance frames (prevLuma, currLuma) and real
 * camera-to-world pose delta from ImuPoseTracker:
 *  1) Computes real 2D block-matching optical parallax (SAD + sub-pixel parabolic fit)
 *     between consecutive keyframes.
 *  2) Segments foreground object geometry from distant low-parallax / low-gradient background.
 *  3) Triangulates metric depth Z(u,v) = (f * baseline) / parallax clamped to the device's
 *     calibrated close-range scanning volume, producing real per-pixel confidence and
 *     median flow displacement (also supporting turntable-style object rotation in front of
 *     Honor Magic 8 Pro's front camera).
 */
object VisualInertialDepthEstimator {

    data class MotionDepthResult(
        val depthMeters: FloatArray,
        val confidence: FloatArray,
        val meanHorizontalFlowPx: Float,
        val meanParallaxPx: Float,
        val validForegroundRatio: Float
    )

    fun estimateFromKeyframePair(
        prevLuma: ByteArray,
        currLuma: ByteArray,
        width: Int,
        height: Int,
        focalLengthPx: Float,
        baselineMeters: Float,
        minDepthMeters: Float = 0.20f,
        maxDepthMeters: Float = 0.78f,
        searchRadiusPx: Int = 10,
        patchRadius: Int = 2
    ): MotionDepthResult {
        require(prevLuma.size == width * height) { "prevLuma size mismatch" }
        require(currLuma.size == width * height) { "currLuma size mismatch" }

        val count = width * height
        val depth = FloatArray(count)
        val conf = FloatArray(count)

        val step = 2
        val patchArea = (2 * patchRadius + 1) * (2 * patchRadius + 1)
        val effBaseline = baselineMeters.coerceIn(0.014f, 0.090f)
        val fb = focalLengthPx * effBaseline

        var flowXSum = 0f
        var flowMagSum = 0f
        var flowCount = 0

        val cx = width * 0.5f
        val cy = height * 0.5f
        val invRx = 1f / (width * 0.44f)
        val invRy = 1f / (height * 0.46f)

        val rawDepth = FloatArray(count)
        val rawConf = FloatArray(count)

        val margin = searchRadiusPx + patchRadius + 1
        var y = margin
        while (y < height - margin) {
            var x = margin
            while (x < width - margin) {
                // Measure local texture gradient to reject untextured flat wall/ceiling pixels
                val cIdx = y * width + x
                val gx = abs((currLuma[cIdx + 1].toInt() and 0xFF) - (currLuma[cIdx - 1].toInt() and 0xFF))
                val gy = abs((currLuma[cIdx + width].toInt() and 0xFF) - (currLuma[cIdx - width].toInt() and 0xFF))
                val grad = gx + gy

                // Gentle elliptical center-object focus prior (ignores peripheral desk/room corners)
                val nx = (x - cx) * invRx
                val ny = (y - cy) * invRy
                val radialSq = nx * nx + ny * ny
                if (radialSq > 1.05f || grad < 7) {
                    x += step
                    continue
                }

                // 2D coarse-to-fine SAD match along dominant horizontal & vertical epipolar band
                var bestDx = 0
                var bestDy = 0
                var bestSad = Int.MAX_VALUE
                var secondSad = Int.MAX_VALUE

                for (dy in -3..3) {
                    for (dx in -searchRadiusPx..searchRadiusPx) {
                        var sad = 0
                        for (wy in -patchRadius..patchRadius) {
                            val rCurr = (y + wy) * width
                            val rPrev = (y + dy + wy) * width
                            for (wx in -patchRadius..patchRadius) {
                                val a = currLuma[rCurr + x + wx].toInt() and 0xFF
                                val b = prevLuma[rPrev + x + dx + wx].toInt() and 0xFF
                                sad += abs(a - b)
                            }
                        }
                        if (sad < bestSad) {
                            secondSad = bestSad
                            bestSad = sad
                            bestDx = dx
                            bestDy = dy
                        } else if (sad < secondSad) {
                            secondSad = sad
                        }
                    }
                }

                val avgSad = bestSad.toFloat() / patchArea.toFloat()
                val dispMag = hypot(bestDx.toFloat(), bestDy.toFloat())

                if (avgSad < 26f && dispMag >= 1.2f) {
                    // Sub-pixel horizontal refinement around bestDx
                    var subDx = bestDx.toFloat()
                    if (abs(bestDx) < searchRadiusPx) {
                        val sLeft = patchSad(currLuma, prevLuma, width, x, y, bestDx - 1, bestDy, patchRadius).toFloat()
                        val sMid = bestSad.toFloat()
                        val sRight = patchSad(currLuma, prevLuma, width, x, y, bestDx + 1, bestDy, patchRadius).toFloat()
                        val denom = 2f * (sLeft - 2f * sMid + sRight)
                        if (abs(denom) > 1e-3f) {
                            subDx += ((sLeft - sRight) / denom).coerceIn(-0.5f, 0.5f)
                        }
                    }
                    val refinedMag = hypot(subDx, bestDy.toFloat()).coerceAtLeast(1.0f)
                    val z = (fb / refinedMag)

                    if (z in minDepthMeters..maxDepthMeters) {
                        val uniqueness = if (secondSad > 0) {
                            ((secondSad - bestSad).toFloat() / secondSad.toFloat()).coerceIn(0f, 1f)
                        } else 0.5f
                        val texQuality = (grad / 48f).coerceIn(0.2f, 1f)
                        val matchQuality = (1f - avgSad / 26f).coerceIn(0f, 1f)
                        val centerWeight = exp(-radialSq * 0.45f)
                        val pixelConf = (0.35f + 0.65f * (0.45f * matchQuality + 0.30f * uniqueness + 0.25f * texQuality)) * centerWeight

                        rawDepth[cIdx] = z
                        rawConf[cIdx] = pixelConf.coerceIn(0f, 1f)
                        // Optical flow from prev -> curr is (x_curr - x_prev) = -subDx
                        flowXSum += -subDx
                        flowMagSum += refinedMag
                        flowCount++
                    }
                }
                x += step
            }
            y += step
        }

        // Fill sparse 2x2 grid densely using smooth edge-weighted interpolation over local 5x5 neighborhood
        var validPixels = 0
        for (py in margin until (height - margin)) {
            for (px in margin until (width - margin)) {
                val idx = py * width + px
                if (rawConf[idx] > 0.2f) {
                    depth[idx] = rawDepth[idx]
                    conf[idx] = rawConf[idx]
                    validPixels++
                    continue
                }
                val centerLum = currLuma[idx].toInt() and 0xFF
                var zSum = 0f
                var wSum = 0f
                var cSum = 0f
                for (oy in -2..2) {
                    val ny = py + oy
                    if (ny < 0 || ny >= height) continue
                    val nRow = ny * width
                    for (ox in -2..2) {
                        val nx = px + ox
                        if (nx < 0 || nx >= width) continue
                        val nIdx = nRow + nx
                        val nc = rawConf[nIdx]
                        if (nc <= 0.2f) continue
                        val lDiff = abs((currLuma[nIdx].toInt() and 0xFF) - centerLum)
                        val distSq = (ox * ox + oy * oy).toFloat()
                        val w = nc * exp(-distSq * 0.25f) * (0.25f + 0.75f * exp(-(lDiff * lDiff) / 1600f))
                        zSum += rawDepth[nIdx] * w
                        cSum += nc * w
                        wSum += w
                    }
                }
                if (wSum > 0.20f) {
                    depth[idx] = zSum / wSum
                    conf[idx] = (cSum / wSum * 0.88f).coerceIn(0f, 1f)
                    validPixels++
                }
            }
        }

        val meanFlowX = if (flowCount > 0) flowXSum / flowCount else 0f
        val meanParallax = if (flowCount > 0) flowMagSum / flowCount else 0f
        val validRatio = validPixels.toFloat() / count.toFloat()
        return MotionDepthResult(
            depthMeters = depth,
            confidence = conf,
            meanHorizontalFlowPx = meanFlowX,
            meanParallaxPx = meanParallax,
            validForegroundRatio = validRatio
        )
    }

    /** Computes mean absolute luminance difference between two frames to detect real scene motion. */
    fun meanFrameDifference(a: ByteArray, b: ByteArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var sum = 0L
        var count = 0
        var i = 0
        val step = 8
        while (i < a.size) {
            sum += abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF))
            count++
            i += step
        }
        return if (count > 0) sum.toFloat() / count.toFloat() else 0f
    }

    private fun patchSad(
        curr: ByteArray,
        prev: ByteArray,
        width: Int,
        x: Int,
        y: Int,
        dx: Int,
        dy: Int,
        r: Int
    ): Int {
        var sad = 0
        for (wy in -r..r) {
            val rCurr = (y + wy) * width
            val rPrev = (y + dy + wy) * width
            for (wx in -r..r) {
                sad += abs((curr[rCurr + x + wx].toInt() and 0xFF) - (prev[rPrev + x + dx + wx].toInt() and 0xFF))
            }
        }
        return sad
    }
}
