package com.kalip3d.scanner

import com.kalip3d.scanner.sensor.StereoDepthEstimator
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class StereoDepthEstimatorTest {

    @Test
    fun triangulatesCalibratedQuest3StereoPairAccurately() {
        val w = 96
        val h = 48
        val fx = 240f
        val baselineMeters = 0.064f // Meta Quest 3 stereo camera spacing
        val trueDisparity = 24 // Z = (240 * 0.064) / 24 = 0.64 m
        val expectedDepthMeters = (fx * baselineMeters) / trueDisparity

        val left = ByteArray(w * h)
        val right = ByteArray(w * h)

        // Textured deterministic pattern shifted horizontally by trueDisparity pixels
        for (y in 0 until h) {
            for (x in 0 until w) {
                val patternVal = (((x * 37 + y * 19 + (x * x) / 3) xor (y * 11)) and 0xFF).toByte()
                left[y * w + x] = patternVal
                val rx = x - trueDisparity
                if (rx in 0 until w) {
                    right[y * w + rx] = patternVal
                }
            }
        }

        val res = StereoDepthEstimator.estimateMetricDepth(
            leftLuma = left,
            rightLuma = right,
            width = w,
            height = h,
            focalLengthPx = fx,
            baselineMeters = baselineMeters,
            minDisparity = 4,
            maxDisparity = 40,
            windowRadius = 2
        )

        val sampleIdx = (h / 2) * w + (w / 2 + 12)
        val measured = res.depthMeters[sampleIdx]
        val err = abs(measured - expectedDepthMeters)
        assertTrue(
            "Expected Quest 3 stereo depth near ${expectedDepthMeters}m, got ${measured}m (err=$err)",
            err < 0.015f
        )
        assertTrue("Expected high stereo match confidence > 0.6", res.confidence[sampleIdx] > 0.6f)
    }
}
