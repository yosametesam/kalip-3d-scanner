package com.kalip3d.scanner.device

import android.Manifest
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build

/**
 * Automatically identifies the host hardware at runtime and selects the optimal
 * depth-sensing pipeline:
 *  - Honor Magic 8 Pro -> Front Infrared / 3D ToF biometric depth + 50MP front RGB
 *  - Meta Quest 3 / 3S -> Dual Passthrough Camera2 stereo pair + Environment Depth API
 *  - Generic Android   -> Available Camera2 DEPTH16 / front-or-rear depth + fallback
 */
object DeviceSensorRouter {

    const val PERMISSION_META_HEADSET_CAMERA = "horizonos.permission.HEADSET_CAMERA"
    const val FEATURE_OCULUS_PASSTHROUGH = "com.oculus.feature.PASSTHROUGH"
    const val FEATURE_VR_HEADTRACKING = "android.hardware.vr.headtracking"

    // Official Meta Horizon OS Camera2 vendor keys (Horizon OS v74+)
    const val META_KEY_CAMERA_SOURCE = "com.meta.extra_metadata.camera_source"
    const val META_KEY_CAMERA_POSITION = "com.meta.extra_metadata.position"
    const val META_CAMERA_SOURCE_PASSTHROUGH = 0
    const val META_POSITION_LEFT = 0
    const val META_POSITION_RIGHT = 1

    const val LENS_FACING_FRONT = 0
    const val LENS_FACING_BACK = 1

    fun inspectDevice(context: Context): ResolvedHardwareConfiguration {
        val pm = context.packageManager
        val hasPassthrough = pm.hasSystemFeature(FEATURE_OCULUS_PASSTHROUGH)
        val hasVrHeadtracking = pm.hasSystemFeature(FEATURE_VR_HEADTRACKING)
        val cameras = enumerateCameraDescriptors(context)

        val signals = HardwareSignals(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            brand = Build.BRAND.orEmpty(),
            model = Build.MODEL.orEmpty(),
            device = Build.DEVICE.orEmpty(),
            hasQuestPassthroughFeature = hasPassthrough,
            hasVrHeadtrackingFeature = hasVrHeadtracking,
            cameras = cameras
        )
        return detectFromSignals(signals)
    }

    /**
     * Pure deterministic detection function so unit tests can verify every device matrix
     * without requiring live Android framework globals.
     */
    fun detectFromSignals(signals: HardwareSignals): ResolvedHardwareConfiguration {
        val mfg = signals.manufacturer.lowercase()
        val brand = signals.brand.lowercase()
        val model = signals.model.lowercase()
        val device = signals.device.lowercase()

        val questPassthroughCams = signals.cameras.filter {
            it.metaCameraSource == META_CAMERA_SOURCE_PASSTHROUGH
        }

        val isMetaQuest =
            questPassthroughCams.isNotEmpty() ||
                signals.hasQuestPassthroughFeature ||
                mfg.contains("meta") ||
                mfg.contains("oculus") ||
                brand.contains("oculus") ||
                model.contains("quest 3") ||
                device == "eureka" ||
                device == "panther"

        if (isMetaQuest) {
            val leftCam = questPassthroughCams.firstOrNull { it.metaCameraPosition == META_POSITION_LEFT }
                ?: questPassthroughCams.firstOrNull()
                ?: signals.cameras.firstOrNull()
            val rightCam = questPassthroughCams.firstOrNull { it.metaCameraPosition == META_POSITION_RIGHT }
                ?: questPassthroughCams.drop(1).firstOrNull()
                ?: signals.cameras.drop(1).firstOrNull()

            val hasStereo = leftCam != null && rightCam != null && leftCam.cameraId != rightCam.cameraId
            return ResolvedHardwareConfiguration(
                profile = DeviceProfileId.META_QUEST_3_STEREO_PASSTHROUGH,
                primaryDepthCameraId = leftCam?.cameraId,
                secondaryStereoCameraId = rightCam?.cameraId,
                primaryRgbCameraId = leftCam?.cameraId,
                supportsRawDepth16 = signals.cameras.any { it.supportsDepth16 },
                supportsIrMonochrome = false,
                supportsQuestStereoPassthrough = hasStereo,
                supportsOpenXrEnvironmentDepth = signals.hasQuestPassthroughFeature || signals.hasVrHeadtrackingFeature,
                requiredRuntimePermissions = listOf(
                    Manifest.permission.CAMERA,
                    PERMISSION_META_HEADSET_CAMERA
                ),
                diagnosticSummaryTr = if (hasStereo) {
                    "Meta Quest 3 algılandı: Sol/Sağ Stereo Passthrough (${leftCam?.cameraId}/${rightCam?.cameraId}) + Environment Depth hattı hazır."
                } else {
                    "Meta Quest 3 algılandı: Horizon OS Passthrough Camera2 ve OpenXR Environment Depth köprüsü hazır."
                },
                diagnosticSummaryEn = if (hasStereo) {
                    "Meta Quest 3 detected: Left/Right Stereo Passthrough (${leftCam?.cameraId}/${rightCam?.cameraId}) + Environment Depth pipeline ready."
                } else {
                    "Meta Quest 3 detected: Horizon OS Passthrough Camera2 and OpenXR Environment Depth bridge ready."
                },
                discoveredCameras = signals.cameras
            )
        }

        val isHonorMagic =
            mfg.contains("honor") ||
                brand.contains("honor") ||
                model.contains("magic8") ||
                model.contains("magic 8") ||
                model.startsWith("bkq-") ||
                model.startsWith("bvl-")

        val frontDepthCam = signals.cameras.firstOrNull {
            it.lensFacing == LENS_FACING_FRONT && (it.supportsDepth16 || it.supportsDepthOutput || it.supportsDepthPointCloud)
        }
        val frontIrCam = signals.cameras.firstOrNull {
            it.lensFacing == LENS_FACING_FRONT && it.supportsMonochromeIr
        }
        val frontRgbCam = signals.cameras.firstOrNull {
            it.lensFacing == LENS_FACING_FRONT && !it.supportsMonochromeIr
        } ?: signals.cameras.firstOrNull { it.lensFacing == LENS_FACING_FRONT }

        if (isHonorMagic || frontDepthCam != null || frontIrCam != null) {
            val depthCam = frontDepthCam ?: frontIrCam ?: frontRgbCam
            val hasRawDepth = frontDepthCam?.supportsDepth16 == true || frontDepthCam?.supportsDepthOutput == true
            val hasIr = frontIrCam != null || isHonorMagic
            return ResolvedHardwareConfiguration(
                profile = DeviceProfileId.HONOR_MAGIC_8_PRO_FRONT_TOF,
                primaryDepthCameraId = depthCam?.cameraId,
                secondaryStereoCameraId = frontIrCam?.cameraId?.takeIf { it != depthCam?.cameraId },
                primaryRgbCameraId = frontRgbCam?.cameraId,
                supportsRawDepth16 = hasRawDepth,
                supportsIrMonochrome = hasIr,
                supportsQuestStereoPassthrough = false,
                supportsOpenXrEnvironmentDepth = false,
                requiredRuntimePermissions = listOf(Manifest.permission.CAMERA),
                diagnosticSummaryTr = when {
                    hasRawDepth ->
                        "Honor Magic 8 Pro ön 3D ToF / DEPTH16 kamerası (ID: ${depthCam?.cameraId}) ve ön RGB (ID: ${frontRgbCam?.cameraId}) eşleştirildi."
                    frontIrCam != null ->
                        "Honor Magic 8 Pro ön Kızılötesi biyometri sensörü (ID: ${frontIrCam.cameraId}) ve ön RGB kamera etkin."
                    else ->
                        "Honor Magic 8 Pro ön kamera (ID: ${frontRgbCam?.cameraId ?: "?"}) + 6DoF IMU çoklu açı derinlik taraması etkin (MagicOS ham biyometri ToF akışını kilitlediğinde görsel-ataletsel derinlik otomatik devrede)."
                },
                diagnosticSummaryEn = when {
                    hasRawDepth ->
                        "Honor Magic 8 Pro front 3D ToF / DEPTH16 sensor (ID: ${depthCam?.cameraId}) paired with front RGB (ID: ${frontRgbCam?.cameraId})."
                    frontIrCam != null ->
                        "Honor Magic 8 Pro front Infrared biometric sensor (ID: ${frontIrCam.cameraId}) paired with front RGB."
                    else ->
                        "Honor Magic 8 Pro front camera (ID: ${frontRgbCam?.cameraId ?: "?"}) + 6DoF IMU multi-view depth active (automatic visual-inertial depth when MagicOS locks raw biometric ToF)."
                },
                discoveredCameras = signals.cameras
            )
        }

        val anyDepthCam = signals.cameras.firstOrNull { it.supportsDepth16 || it.supportsDepthOutput }
        val fallbackRgb = signals.cameras.firstOrNull { it.lensFacing == LENS_FACING_BACK }
            ?: signals.cameras.firstOrNull()

        return ResolvedHardwareConfiguration(
            profile = DeviceProfileId.ANDROID_DEPTH_GENERIC,
            primaryDepthCameraId = anyDepthCam?.cameraId ?: fallbackRgb?.cameraId,
            secondaryStereoCameraId = null,
            primaryRgbCameraId = fallbackRgb?.cameraId,
            supportsRawDepth16 = anyDepthCam?.supportsDepth16 == true,
            supportsIrMonochrome = signals.cameras.any { it.supportsMonochromeIr },
            supportsQuestStereoPassthrough = false,
            supportsOpenXrEnvironmentDepth = false,
            requiredRuntimePermissions = listOf(Manifest.permission.CAMERA),
            diagnosticSummaryTr = if (anyDepthCam != null) {
                "Camera2 DEPTH16 sensörü (ID: ${anyDepthCam.cameraId}) bulundu ve derinlik tarama hattına bağlandı."
            } else {
                "Camera2 kamera (ID: ${fallbackRgb?.cameraId ?: "?"}) + 6DoF IMU çoklu açı derinlik taraması etkin."
            },
            diagnosticSummaryEn = if (anyDepthCam != null) {
                "Camera2 DEPTH16 sensor (ID: ${anyDepthCam.cameraId}) detected and attached to the depth pipeline."
            } else {
                "Camera2 camera (ID: ${fallbackRgb?.cameraId ?: "?"}) + 6DoF IMU multi-view depth active."
            },
            discoveredCameras = signals.cameras
        )
    }

    private fun enumerateCameraDescriptors(context: Context): List<CameraSensorDescriptor> {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return emptyList()
        val result = mutableListOf<CameraSensorDescriptor>()
        val seenIds = LinkedHashSet<String>()
        val metaSourceKey = safeVendorKey(META_KEY_CAMERA_SOURCE)
        val metaPosKey = safeVendorKey(META_KEY_CAMERA_POSITION)

        val logicalIds = try {
            manager.cameraIdList.toList()
        } catch (_: Throwable) {
            emptyList()
        }

        fun inspectOne(id: String) {
            if (!seenIds.add(id)) return
            try {
                val chars = manager.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: LENS_FACING_BACK
                val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
                val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val formats = map?.outputFormats ?: IntArray(0)

                val supportsDepthCap = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT)
                val supportsDepth16 = formats.contains(ImageFormat.DEPTH16)
                val supportsPointCloud = formats.contains(ImageFormat.DEPTH_POINT_CLOUD)
                val supportsMono = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                    caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MONOCHROME)

                val physicalIds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    chars.physicalCameraIds.toList()
                } else {
                    emptyList()
                }

                val metaSource = metaSourceKey?.let { safeGetInt(chars, it) }
                val metaPos = metaPosKey?.let { safeGetInt(chars, it) }

                val depthSize = map?.getOutputSizes(ImageFormat.DEPTH16)?.maxByOrNull { it.width * it.height }
                    ?: map?.getOutputSizes(ImageFormat.YUV_420_888)?.firstOrNull()

                result.add(
                    CameraSensorDescriptor(
                        cameraId = id,
                        physicalCameraIds = physicalIds,
                        lensFacing = facing,
                        supportsDepthOutput = supportsDepthCap,
                        supportsDepth16 = supportsDepth16,
                        supportsDepthPointCloud = supportsPointCloud,
                        supportsMonochromeIr = supportsMono,
                        metaCameraSource = metaSource,
                        metaCameraPosition = metaPos,
                        widthPx = depthSize?.width ?: 640,
                        heightPx = depthSize?.height ?: 480
                    )
                )

                // Also inspect underlying physical sub-cameras (e.g., Honor front 3D ToF / IR)
                for (phys in physicalIds) {
                    inspectOne(phys)
                }
            } catch (_: Throwable) {
                // Skip inaccessible camera IDs cleanly without crashing startup
            }
        }

        for (id in logicalIds) inspectOne(id)
        return result
    }

    private fun safeVendorKey(name: String): CameraCharacteristics.Key<Int>? {
        return try {
            @Suppress("UNCHECKED_CAST")
            val ctor = CameraCharacteristics.Key::class.java.getDeclaredConstructor(String::class.java, Class::class.java)
            ctor.isAccessible = true
            ctor.newInstance(name, Int::class.javaObjectType) as CameraCharacteristics.Key<Int>
        } catch (_: Throwable) {
            null
        }
    }

    private fun safeGetInt(chars: CameraCharacteristics, key: CameraCharacteristics.Key<Int>): Int? {
        return try {
            chars.get(key)
        } catch (_: Throwable) {
            null
        }
    }
}
