package com.kalip3d.scanner.device

/**
 * Target hardware capture profile resolved automatically at runtime
 * based on the installed device (Honor Magic 8 Pro, Meta Quest 3, or generic Android).
 */
enum class DeviceProfileId(
    val displayNameTr: String,
    val displayNameEn: String,
    val primarySensorTr: String,
    val primarySensorEn: String,
    val optimalRangeMinMm: Int,
    val optimalRangeMaxMm: Int,
    val isXrHeadset: Boolean,
    val defaultQualityId: String
) {
    HONOR_MAGIC_8_PRO_FRONT_TOF(
        displayNameTr = "Honor Magic 8 Pro",
        displayNameEn = "Honor Magic 8 Pro",
        primarySensorTr = "Ön Kızılötesi 3D ToF / Biyometri Derinlik Kamerası + 50MP Ön RGB",
        primarySensorEn = "Front Infrared 3D ToF Biometric Depth Camera + 50MP Front RGB",
        optimalRangeMinMm = 180,
        optimalRangeMaxMm = 850,
        isXrHeadset = false,
        defaultQualityId = "balanced"
    ),
    META_QUEST_3_STEREO_PASSTHROUGH(
        displayNameTr = "Meta Quest 3",
        displayNameEn = "Meta Quest 3",
        primarySensorTr = "Çift Stereo Passthrough Kamera + Environment Depth Sensörü",
        primarySensorEn = "Dual Stereo Passthrough Cameras + Environment Depth Sensor",
        optimalRangeMinMm = 350,
        optimalRangeMaxMm = 2400,
        isXrHeadset = true,
        defaultQualityId = "balanced"
    ),
    ANDROID_DEPTH_GENERIC(
        displayNameTr = "Android Derinlik Cihazı",
        displayNameEn = "Android Depth Device",
        primarySensorTr = "Camera2 Derinlik / ARCore + IMU 6DoF Füzyon",
        primarySensorEn = "Camera2 Depth / ARCore + IMU 6DoF Fusion",
        optimalRangeMinMm = 250,
        optimalRangeMaxMm = 1600,
        isXrHeadset = false,
        defaultQualityId = "balanced"
    )
}

/**
 * Snapshot of hardware characteristics discovered via Android Build, PackageManager, and Camera2 API.
 */
data class CameraSensorDescriptor(
    val cameraId: String,
    val physicalCameraIds: List<String>,
    val lensFacing: Int, // CameraCharacteristics.LENS_FACING_FRONT (0), BACK (1), EXTERNAL (2)
    val supportsDepthOutput: Boolean,
    val supportsDepth16: Boolean,
    val supportsDepthPointCloud: Boolean,
    val supportsMonochromeIr: Boolean,
    val metaCameraSource: Int? = null, // 0 == CAMERA_SOURCE_PASSTHROUGH on Meta Horizon OS
    val metaCameraPosition: Int? = null, // 0 == LEFT, 1 == RIGHT
    val widthPx: Int = 640,
    val heightPx: Int = 480
)

data class HardwareSignals(
    val manufacturer: String,
    val brand: String,
    val model: String,
    val device: String,
    val hasQuestPassthroughFeature: Boolean,
    val hasVrHeadtrackingFeature: Boolean,
    val cameras: List<CameraSensorDescriptor>
)

data class ResolvedHardwareConfiguration(
    val profile: DeviceProfileId,
    val primaryDepthCameraId: String?,
    val secondaryStereoCameraId: String?,
    val primaryRgbCameraId: String?,
    val supportsRawDepth16: Boolean,
    val supportsIrMonochrome: Boolean,
    val supportsQuestStereoPassthrough: Boolean,
    val supportsOpenXrEnvironmentDepth: Boolean,
    val requiredRuntimePermissions: List<String>,
    val diagnosticSummaryTr: String,
    val diagnosticSummaryEn: String,
    val discoveredCameras: List<CameraSensorDescriptor> = emptyList()
)
