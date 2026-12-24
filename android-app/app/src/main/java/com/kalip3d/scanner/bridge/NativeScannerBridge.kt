package com.kalip3d.scanner.bridge

import android.content.Context
import android.webkit.JavascriptInterface
import com.kalip3d.scanner.reconstruction.ScanQualityPreset
import com.kalip3d.scanner.session.ScanSessionController
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Typed JavaScript <-> Android Native bridge exposing Honor Magic 8 Pro Front 3D ToF
 * and Meta Quest 3 Stereo Passthrough hardware telemetry, quality switching, scanning,
 * and native file storage export to the local embedded studio UI.
 */
class NativeScannerBridge(
    private val context: Context,
    private val session: ScanSessionController,
    private val requestPermissionsCallback: () -> Unit
) {

    @JavascriptInterface
    fun getDeviceProfileJson(): String {
        val cfg = session.hardwareConfig
        val p = cfg.profile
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
            put("diagnosticSummaryTr", cfg.diagnosticSummaryTr)
            put("diagnosticSummaryEn", cfg.diagnosticSummaryEn)
            put("permissions", JSONArray(cfg.requiredRuntimePermissions))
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
            put("statusMessage", s.statusMessage)
            s.dimensionsMm?.let { d ->
                put("widthMm", d.widthMm.toDouble())
                put("heightMm", d.heightMm.toDouble())
                put("depthMm", d.depthMm.toDouble())
            }
        }.toString()
    }

    @JavascriptInterface
    fun setQualityPreset(presetId: String) {
        session.setQualityPreset(ScanQualityPreset.fromId(presetId))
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
    fun exportNativeMesh(format: String): String {
        val file: File? = session.exportMeshToFile(format)
        return JSONObject().apply {
            put("ok", file != null)
            put("path", file?.absolutePath ?: "")
            put("name", file?.name ?: "")
        }.toString()
    }

    @JavascriptInterface
    fun saveExportBase64(filename: String, base64Data: String): String {
        return try {
            val safeName = filename.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "exports").apply { mkdirs() }
            val out = File(dir, safeName)
            val bytes = android.util.Base64.decode(base64Data, android.util.Base64.DEFAULT)
            out.writeBytes(bytes)
            JSONObject().apply {
                put("ok", true)
                put("path", out.absolutePath)
                put("bytes", bytes.size)
            }.toString()
        } catch (t: Throwable) {
            JSONObject().apply {
                put("ok", false)
                put("error", t.message ?: "Export error")
            }.toString()
        }
    }
}
