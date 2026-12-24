package com.kalip3d.scanner.bridge

import android.content.Context
import android.util.Base64
import android.webkit.JavascriptInterface
import com.kalip3d.scanner.device.DeviceSensorRouter
import com.kalip3d.scanner.export.MediaStoreExportManager
import com.kalip3d.scanner.export.TurntableMp4Encoder
import com.kalip3d.scanner.reconstruction.ScanQualityPreset
import com.kalip3d.scanner.session.ScanSessionController
import org.json.JSONArray
import org.json.JSONObject

/**
 * Typed JavaScript <-> Android Native bridge exposing:
 *  - Real discovered Honor Magic 8 Pro & Meta Quest 3 cameras + switching
 *  - Live hardware scan start / stop / reconstruct / reset
 *  - Real binary live 3D point cloud & reconstructed 3D mesh streaming to WebGL 2.0
 *  - Public MediaStore Downloads/Kalip3D (.glb/.ply/.obj/.stl) & Movies/Kalip3D (.mp4/.webm) exports
 *  - Native Android MediaCodec H.264 MP4 turntable recorder + Android Share intent
 */
class NativeScannerBridge(
    private val context: Context,
    private val session: ScanSessionController,
    private val requestPermissionsCallback: () -> Unit,
    private val updateSystemBarThemeCallback: (Boolean) -> Unit
) {
    private var mp4Encoder: TurntableMp4Encoder? = null

    @JavascriptInterface
    fun getDeviceProfileJson(): String {
        val cfg = session.hardwareConfig
        val p = cfg.profile
        val cams = JSONArray()
        for (c in cfg.discoveredCameras) {
            cams.put(JSONObject().apply {
                put("id", c.cameraId)
                put("facing", when (c.lensFacing) {
                    DeviceSensorRouter.LENS_FACING_FRONT -> "front"
                    DeviceSensorRouter.LENS_FACING_BACK -> "back"
                    else -> "external"
                })
                put("depth16", c.supportsDepth16)
                put("pointCloud", c.supportsDepthPointCloud)
                put("irMono", c.supportsMonochromeIr)
                put("metaPassthrough", c.metaCameraSource == DeviceSensorRouter.META_CAMERA_SOURCE_PASSTHROUGH)
                put("physicalIds", JSONArray(c.physicalCameraIds))
            })
        }
        return JSONObject().apply {
            put("profileId", p.name)
            put("displayNameTr", p.displayNameTr)
            put("displayNameEn", p.displayNameEn)
            put("primarySensorTr", p.primarySensorTr)
            put("primarySensorEn", p.primarySensorEn)
            put("optimalRangeMinMm", p.optimalRangeMinMm)
            put("optimalRangeMaxMm", p.optimalRangeMaxMm)
            put("isXrHeadset", p.isXrHeadset)
            put("supportsRawDepth16", cfg.supportsRawDepth16)
            put("supportsIrMonochrome", cfg.supportsIrMonochrome)
            put("supportsQuestStereoPassthrough", cfg.supportsQuestStereoPassthrough)
            put("supportsOpenXrEnvironmentDepth", cfg.supportsOpenXrEnvironmentDepth)
            put("primaryDepthCameraId", cfg.primaryDepthCameraId ?: JSONObject.NULL)
            put("secondaryStereoCameraId", cfg.secondaryStereoCameraId ?: JSONObject.NULL)
            put("activeCameraId", session.selectedCameraId ?: JSONObject.NULL)
            put("diagnosticSummaryTr", cfg.diagnosticSummaryTr)
            put("diagnosticSummaryEn", cfg.diagnosticSummaryEn)
            put("permissions", JSONArray(cfg.requiredRuntimePermissions))
            put("cameras", cams)
        }.toString()
    }

    @JavascriptInterface
    fun getTelemetryJson(): String {
        val s = session.snapshot()
        return JSONObject().apply {
            put("state", s.state.name)
            put("presetId", s.preset.id)
            put("integratedFrames", s.integratedFrames)
            put("coveragePercent", s.coveragePercent.toDouble())
            put("medianDistanceMm", s.medianDistanceMm.toDouble())
            put("activeSurfaceVoxels", s.activeSurfaceVoxels)
            put("vertexCount", s.vertexCount)
            put("triangleCount", s.triangleCount)
            put("hardwareLive", s.hardwareLive)
            put("activeCameraId", s.activeCameraId ?: JSONObject.NULL)
            put("statusMessage", s.statusMessage)
            s.dimensionsMm?.let { d ->
                put("widthMm", d.widthMm.toDouble())
                put("heightMm", d.heightMm.toDouble())
                put("depthMm", d.depthMm.toDouble())
            }
        }.toString()
    }

    @JavascriptInterface
    fun selectCamera(cameraId: String): Boolean = session.selectCamera(cameraId)

    @JavascriptInterface
    fun setQualityPreset(presetId: String) {
        session.setQualityPreset(ScanQualityPreset.fromId(presetId))
    }

    @JavascriptInterface
    fun setSystemBarTheme(isLight: Boolean) {
        updateSystemBarThemeCallback(isLight)
    }

    @JavascriptInterface
    fun requestCameraPermissions() {
        requestPermissionsCallback()
    }

    @JavascriptInterface
    fun startHardwareScan(): Boolean = session.startHardwareScan()

    @JavascriptInterface
    fun stopAndReconstruct() {
        session.stopAndReconstruct()
    }

    @JavascriptInterface
    fun resetScan() {
        session.reset()
    }

    @JavascriptInterface
    fun getLivePointCloudBase64(): String = session.encodeLivePointCloudBase64()

    @JavascriptInterface
    fun getReconstructedMeshBase64(): String = session.encodeReconstructedMeshBase64()

    /** Exports the real native Kotlin mesh directly to public Downloads/Kalip3D/. */
    @JavascriptInterface
    fun exportNativeMesh(format: String): String {
        val res = session.exportMeshToPublicDownloads(format)
        return JSONObject().apply {
            put("ok", res.ok)
            put("path", res.displayPath)
            put("bytes", res.bytes)
            put("error", res.error ?: "")
        }.toString()
    }

    /** Saves any exported 3D model bytes from WebGL directly into public Downloads/Kalip3D/. */
    @JavascriptInterface
    fun saveExportBase64(filename: String, base64Data: String, mimeType: String): String {
        return try {
            val bytes = Base64.decode(base64Data, Base64.DEFAULT)
            val res = MediaStoreExportManager.saveModelToDownloads(context, filename, bytes, mimeType)
            if (res.ok) session.recordLastExport(res, filename)
            JSONObject().apply {
                put("ok", res.ok)
                put("path", res.displayPath)
                put("bytes", res.bytes)
                put("error", res.error ?: "")
            }.toString()
        } catch (t: Throwable) {
            JSONObject().apply {
                put("ok", false)
                put("error", t.message ?: "Export error")
            }.toString()
        }
    }

    /** Saves recorded video (WebM or MP4) directly into public Movies/Kalip3D/ via MediaStore.Video. */
    @JavascriptInterface
    fun saveVideoBase64(filename: String, base64Data: String, mimeType: String): String {
        return try {
            val bytes = Base64.decode(base64Data, Base64.DEFAULT)
            val res = MediaStoreExportManager.saveVideoToMovies(context, filename, bytes, mimeType)
            if (res.ok) session.recordLastExport(res, filename)
            JSONObject().apply {
                put("ok", res.ok)
                put("path", res.displayPath)
                put("bytes", res.bytes)
                put("error", res.error ?: "")
            }.toString()
        } catch (t: Throwable) {
            JSONObject().apply {
                put("ok", false)
                put("error", t.message ?: "Video save error")
            }.toString()
        }
    }

    /** Native Android MediaCodec H.264 MP4 turntable recorder (100% WebView-reliable). */
    @JavascriptInterface
    fun startNativeVideo(width: Int, height: Int, fps: Int): Boolean {
        mp4Encoder?.releaseSilently()
        val enc = TurntableMp4Encoder(width = width, height = height, fps = fps)
        val ok = enc.start(context.cacheDir)
        mp4Encoder = if (ok) enc else null
        return ok
    }

    @JavascriptInterface
    fun pushNativeVideoFrame(jpegBase64: String): Boolean {
        val enc = mp4Encoder ?: return false
        return try {
            val bytes = Base64.decode(jpegBase64, Base64.DEFAULT)
            enc.pushJpegFrame(bytes)
        } catch (_: Throwable) {
            false
        }
    }

    @JavascriptInterface
    fun finishNativeVideo(filename: String): String {
        val enc = mp4Encoder ?: return JSONObject().apply {
            put("ok", false); put("error", "Video encoder inactive")
        }.toString()
        mp4Encoder = null
        val res = enc.finishAndSaveToMovies(context, filename)
        if (res.ok) session.recordLastExport(res, filename)
        return JSONObject().apply {
            put("ok", res.ok)
            put("path", res.displayPath)
            put("bytes", res.bytes)
            put("error", res.error ?: "")
        }.toString()
    }

    @JavascriptInterface
    fun shareLastExport(): Boolean {
        val uri = session.lastExportUri ?: return false
        return try {
            val intent = MediaStoreExportManager.createShareIntent(uri, session.lastExportMime, session.lastExportName)
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }
}
