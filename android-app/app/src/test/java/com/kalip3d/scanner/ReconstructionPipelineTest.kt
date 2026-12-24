package com.kalip3d.scanner

import com.kalip3d.scanner.device.DeviceProfileId
import com.kalip3d.scanner.reconstruction.MarchingTetrahedraExtractor
import com.kalip3d.scanner.reconstruction.MeshPostProcessor
import com.kalip3d.scanner.reconstruction.ScanQualityPreset
import com.kalip3d.scanner.reconstruction.TsdfVolume
import com.kalip3d.scanner.sensor.SyntheticDepthRig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ReconstructionPipelineTest {

    @Test
    fun qualityPresetsHaveStrictlyIncreasingResolutionAndDetail() {
        val fast = ScanQualityPreset.FAST
        val balanced = ScanQualityPreset.BALANCED
        val ultra = ScanQualityPreset.ULTRA

        assertTrue(fast.voxelSizeMeters > balanced.voxelSizeMeters)
        assertTrue(balanced.voxelSizeMeters > ultra.voxelSizeMeters)
        assertTrue(fast.gridResolution < balanced.gridResolution)
        assertTrue(balanced.gridResolution < ultra.gridResolution)
        assertTrue(fast.targetFps > balanced.targetFps)
        assertTrue(balanced.targetFps > ultra.targetFps)
    }

    @Test
    fun reconstructsMetricCalibrationSphereFromHonorFrontTofOrbit() {
        val frames = SyntheticDepthRig.generateFullOrbitSequence(
            obj = SyntheticDepthRig.CalibrationObject.CALIBRATION_SPHERE,
            profile = DeviceProfileId.HONOR_MAGIC_8_PRO_FRONT_TOF,
            azimuthSteps = 16,
            elevationAnglesRad = floatArrayOf(-0.35f, 0.0f, 0.35f),
            width = 72,
            height = 56,
            noiseStdMeters = 0.0005f
        )

        val volume = TsdfVolume(ScanQualityPreset.FAST)
        for (f in frames) {
            volume.integrate(f)
        }

        assertEquals(frames.size, volume.integratedFrames)
        assertTrue("Coverage should exceed 80%, got ${volume.coveragePercent()}", volume.coveragePercent() > 80f)

        val mesh = MarchingTetrahedraExtractor.extract(volume)
        val smoothed = MeshPostProcessor.taubinSmooth(mesh, iterations = 1)
        val dims = MeshPostProcessor.measureDimensions(smoothed)

        // Analytic sphere radius = 85 mm -> expected diameter = 170 mm +/- 14 mm at 8 mm voxel size
        assertTrue("Mesh must contain vertices", smoothed.vertexCount > 200)
        assertTrue("Mesh must contain triangles", smoothed.triangleCount > 400)
        assertTrue("Expected width ~170mm, got ${dims.widthMm}mm", abs(dims.widthMm - 170f) < 18f)
        assertTrue("Expected height ~170mm, got ${dims.heightMm}mm", abs(dims.heightMm - 170f) < 18f)
        assertTrue("Expected depth ~170mm, got ${dims.depthMm}mm", abs(dims.depthMm - 170f) < 18f)
    }

    @Test
    fun balancedPresetProducesHigherTriangleDensityThanFastOnQuest3VesselScan() {
        val frames = SyntheticDepthRig.generateFullOrbitSequence(
            obj = SyntheticDepthRig.CalibrationObject.CERAMIC_VESSEL,
            profile = DeviceProfileId.META_QUEST_3_STEREO_PASSTHROUGH,
            azimuthSteps = 14,
            elevationAnglesRad = floatArrayOf(-0.2f, 0.25f),
            width = 72,
            height = 56,
            noiseStdMeters = 0.001f
        )

        val fastVol = TsdfVolume(ScanQualityPreset.FAST)
        val balVol = TsdfVolume(ScanQualityPreset.BALANCED)
        for (f in frames) {
            fastVol.integrate(f)
            balVol.integrate(f)
        }

        val fastMesh = MarchingTetrahedraExtractor.extract(fastVol)
        val balMesh = MarchingTetrahedraExtractor.extract(balVol)

        assertTrue(
            "Balanced (${balMesh.triangleCount} tris) should have significantly more geometry than Fast (${fastMesh.triangleCount} tris)",
            balMesh.triangleCount > fastMesh.triangleCount * 2
        )
    }
}
