package com.kalip3d.scanner

import com.kalip3d.scanner.reconstruction.DepthFrameProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class DepthFrameProcessorTest {

    @Test
    fun decodesDepth16MillimetersAndConfidenceBitsPerAndroidSpec() {
        // Sample 0: 420 mm, confBits = 0 (100% confidence per ImageFormat.DEPTH16 spec)
        val s0 = (420 or (0 shl 13)).toShort()
        // Sample 1: 850 mm, confBits = 1 (0% confidence -> rejected)
        val s1 = (850 or (1 shl 13)).toShort()
        // Sample 2: 500 mm, confBits = 5 ((5-1)/7 = 4/7 ~= 0.571)
        val s2 = (500 or (5 shl 13)).toShort()
        // Sample 3: 0 mm (invalid)
        val s3 = 0.toShort()

        val decoded = DepthFrameProcessor.decodeDepth16Samples(shortArrayOf(s0, s1, s2, s3))

        assertEquals(0.420f, decoded.depthMeters[0], 1e-4f)
        assertEquals(1.0f, decoded.confidence[0], 1e-4f)

        assertEquals(0.0f, decoded.depthMeters[1], 1e-4f)
        assertEquals(0.0f, decoded.confidence[1], 1e-4f)

        assertEquals(0.500f, decoded.depthMeters[2], 1e-4f)
        assertEquals(4f / 7f, decoded.confidence[2], 1e-4f)

        assertEquals(0.0f, decoded.depthMeters[3], 1e-4f)
    }

    @Test
    fun bilateralFilterReducesFlatNoiseWhilePreservingStepEdge() {
        val w = 16
        val h = 16
        val depth = FloatArray(w * h)
        // Left half: 0.40 m with +/- 4 mm alternating noise
        // Right half: 0.80 m sharp background step
        for (y in 0 until h) {
            for (x in 0 until w) {
                val noise = if ((x + y) % 2 == 0) 0.004f else -0.004f
                depth[y * w + x] = if (x < 8) 0.40f + noise else 0.80f
            }
        }

        val filtered = DepthFrameProcessor.bilateralFilter(
            depth = depth,
            width = w,
            height = h,
            radius = 2,
            sigmaSpatial = 1.5f,
            sigmaRangeMeters = 0.02f,
            passes = 2
        )

        // Interior flat region noise should shrink dramatically
        val fgErr = abs(filtered[8 * w + 3] - 0.40f)
        assertTrue("Expected smoothed foreground noise < 0.0015m, got $fgErr", fgErr < 0.0015f)

        // Sharp step edge between x=7 (0.40m) and x=8 (0.80m) must remain crisp (>0.35m jump)
        val edgeJump = abs(filtered[8 * w + 8] - filtered[8 * w + 7])
        assertTrue("Expected edge jump preserved > 0.35m, got $edgeJump", edgeJump > 0.35f)
    }
}
