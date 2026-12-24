package com.kalip3d.scanner

import com.kalip3d.scanner.device.CameraSensorDescriptor
import com.kalip3d.scanner.device.DeviceProfileId
import com.kalip3d.scanner.device.DeviceSensorRouter
import com.kalip3d.scanner.device.HardwareSignals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceSensorRouterTest {

    @Test
    fun detectsHonorMagic8ProFrontTofAndIrBiometricCamera() {
        val signals = HardwareSignals(
            manufacturer = "HONOR",
            brand = "HONOR",
            model = "BKQ-N49",
            device = "Magic8Pro",
            hasQuestPassthroughFeature = false,
            hasVrHeadtrackingFeature = false,
            cameras = listOf(
                CameraSensorDescriptor("0", listOf("2", "3"), DeviceSensorRouter.LENS_FACING_BACK, false, false, false, false),
                CameraSensorDescriptor("1", listOf("4", "5"), DeviceSensorRouter.LENS_FACING_FRONT, false, false, false, false),
                CameraSensorDescriptor("4", emptyList(), DeviceSensorRouter.LENS_FACING_FRONT, true, true, true, false),
                CameraSensorDescriptor("5", emptyList(), DeviceSensorRouter.LENS_FACING_FRONT, false, false, false, true)
            )
        )

        val resolved = DeviceSensorRouter.detectFromSignals(signals)
        assertEquals(DeviceProfileId.HONOR_MAGIC_8_PRO_FRONT_TOF, resolved.profile)
        assertEquals("4", resolved.primaryDepthCameraId)
        assertEquals("1", resolved.primaryRgbCameraId)
        assertTrue(resolved.supportsRawDepth16)
        assertTrue(resolved.supportsIrMonochrome)
        assertFalse(resolved.supportsQuestStereoPassthrough)
        assertEquals(listOf("android.permission.CAMERA"), resolved.requiredRuntimePermissions)
    }

    @Test
    fun detectsMetaQuest3DualStereoPassthroughAndHorizonPermissions() {
        val signals = HardwareSignals(
            manufacturer = "Oculus",
            brand = "Meta",
            model = "Quest 3",
            device = "eureka",
            hasQuestPassthroughFeature = true,
            hasVrHeadtrackingFeature = true,
            cameras = listOf(
                CameraSensorDescriptor(
                    cameraId = "50",
                    physicalCameraIds = emptyList(),
                    lensFacing = DeviceSensorRouter.LENS_FACING_BACK,
                    supportsDepthOutput = false,
                    supportsDepth16 = false,
                    supportsDepthPointCloud = false,
                    supportsMonochromeIr = false,
                    metaCameraSource = DeviceSensorRouter.META_CAMERA_SOURCE_PASSTHROUGH,
                    metaCameraPosition = DeviceSensorRouter.META_POSITION_LEFT
                ),
                CameraSensorDescriptor(
                    cameraId = "51",
                    physicalCameraIds = emptyList(),
                    lensFacing = DeviceSensorRouter.LENS_FACING_BACK,
                    supportsDepthOutput = false,
                    supportsDepth16 = false,
                    supportsDepthPointCloud = false,
                    supportsMonochromeIr = false,
                    metaCameraSource = DeviceSensorRouter.META_CAMERA_SOURCE_PASSTHROUGH,
                    metaCameraPosition = DeviceSensorRouter.META_POSITION_RIGHT
                )
            )
        )

        val resolved = DeviceSensorRouter.detectFromSignals(signals)
        assertEquals(DeviceProfileId.META_QUEST_3_STEREO_PASSTHROUGH, resolved.profile)
        assertEquals("50", resolved.primaryDepthCameraId)
        assertEquals("51", resolved.secondaryStereoCameraId)
        assertTrue(resolved.supportsQuestStereoPassthrough)
        assertTrue(resolved.supportsOpenXrEnvironmentDepth)
        assertTrue(resolved.requiredRuntimePermissions.contains(DeviceSensorRouter.PERMISSION_META_HEADSET_CAMERA))
    }

    @Test
    fun fallsBackCleanlyOnGenericAndroidDevice() {
        val signals = HardwareSignals(
            manufacturer = "Google",
            brand = "google",
            model = "Pixel 9",
            device = "tokay",
            hasQuestPassthroughFeature = false,
            hasVrHeadtrackingFeature = false,
            cameras = listOf(
                CameraSensorDescriptor("0", emptyList(), DeviceSensorRouter.LENS_FACING_BACK, true, true, false, false),
                CameraSensorDescriptor("1", emptyList(), DeviceSensorRouter.LENS_FACING_FRONT, false, false, false, false)
            )
        )

        val resolved = DeviceSensorRouter.detectFromSignals(signals)
        assertEquals(DeviceProfileId.ANDROID_DEPTH_GENERIC, resolved.profile)
        assertEquals("0", resolved.primaryDepthCameraId)
        assertTrue(resolved.supportsRawDepth16)
        assertFalse(resolved.profile.isXrHeadset)
    }
}
