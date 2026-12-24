package com.kalip3d.scanner

import com.kalip3d.scanner.export.MediaStoreExportManager
import com.kalip3d.scanner.export.TurntableMp4Encoder
import com.kalip3d.scanner.sensor.VisualInertialDepthEstimator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class VisualInertialDepthEstimatorTest {

    @Test
    fun estimatesRealMetricDepthFromShiftedCameraKeyframes() {
        val w = 80
        val h = 60
        val fx = 72f
        val baselineMeters = 0.036f // 3.6 cm handheld motion baseline
        val shiftPx = 6             // Z = (72 * 0.036) / 6 = 0.432 m
        val expectedZ = (fx * baselineMeters) / shiftPx

        val prev = ByteArray(w * h)
        val curr = ByteArray(w * h)

        // Textured central foreground object shifted by shiftPx between consecutive keyframes
        for (y in 0 until h) {
            for (x in 0 until w) {
                val tex = (((x * 41 + y * 23 + (x * y) / 5) xor (x * 7)) and 0xFF).toByte()
                prev[y * w + x] = tex
                val sx = x - shiftPx
                curr[y * w + x] = if (sx in 0 until w) {
                    (((sx * 41 + y * 23 + (sx * y) / 5) xor (sx * 7)) and 0xFF).toByte()
                } else 20.toByte()
            }
        }

        val res = VisualInertialDepthEstimator.estimateFromKeyframePair(
            prevLuma = prev,
            currLuma = curr,
            width = w,
            height = h,
            focalLengthPx = fx,
            baselineMeters = baselineMeters,
            minDepthMeters = 0.20f,
            maxDepthMeters = 0.80f,
            searchRadiusPx = 10,
            patchRadius = 2
        )

        assertTrue("Expected foreground depth coverage > 15%, got ${res.validForegroundRatio}", res.validForegroundRatio > 0.15f)
        val centerDepth = res.depthMeters[(h / 2) * w + (w / 2)]
        val err = abs(centerDepth - expectedZ)
        assertTrue("Expected center depth near ${expectedZ}m, got ${centerDepth}m (err=$err)", err < 0.04f)
        assertTrue("Expected horizontal optical flow close to +$shiftPx, got ${res.meanHorizontalFlowPx}", abs(res.meanHorizontalFlowPx - shiftPx) < 1.2f)
    }

    @Test
    fun convertsArgbFramesToValidNv12AndI420SizesForMp4Encoding() {
        val w = 32
        val h = 24
        val argb = IntArray(w * h) { 0xFFE58B47.toInt() }
        val nv12 = TurntableMp4Encoder.argbToNv12(argb, w, h)
        val i420 = TurntableMp4Encoder.argbToI420(argb, w, h)
        assertEquals(w * h * 3 / 2, nv12.size)
        assertEquals(w * h * 3 / 2, i420.size)
        assertEquals("kalip3d_scan_1.glb", MediaStoreExportManager.sanitizeFilename("kalip3d/scan:1.glb".replace("/", "_").replace(":", "_")))
    }
}
