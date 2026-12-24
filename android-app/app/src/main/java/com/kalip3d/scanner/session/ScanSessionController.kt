package com.kalip3d.scanner.session

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.kalip3d.scanner.device.DeviceProfileId
import com.kalip3d.scanner.device.ResolvedHardwareConfiguration
import com.kalip3d.scanner.export.MediaStoreExportManager
import com.kalip3d.scanner.export.SavedExportResult
import com.kalip3d.scanner.reconstruction.IntegrationStats
import com.kalip3d.scanner.reconstruction.MarchingTetrahedraExtractor
import com.kalip3d.scanner.reconstruction.MeshDimensionsMm
import com.kalip3d.scanner.reconstruction.MeshExporters
import com.kalip3d.scanner.reconstruction.MeshPostProcessor
import com.kalip3d.scanner.reconstruction.ReconstructedMesh
import com.kalip3d.scanner.reconstruction.ScanQualityPreset
import com.kalip3d.scanner.reconstruction.TsdfVolume
import com.kalip3d.scanner.sensor.DepthFrame
import com.kalip3d.scanner.sensor.HonorFrontTofCapture
import com.kalip3d.scanner.sensor.ImuPoseTracker
import com.kalip3d.scanner.sensor.Quest3PassthroughCapture
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

enum class ScanSessionState {
    IDLE,
    SCANNING,
    RECONSTRUCTING,
    READY
}

data class TelemetrySnapshot(
    val state: ScanSessionState,
    val profile: DeviceProfileId,
    val preset: ScanQualityPreset,
    val integratedFrames: Int,
    val coveragePercent: Float,
    val medianDistanceMm: Float,
    val activeSurfaceVoxels: Int,
    val vertexCount: Int,
    val triangleCount: Int,
    val dimensionsMm: MeshDimensionsMm?,
    val statusMessage: String,
    val hardwareLive: Boolean,
    val activeCameraId: String?
)

/**
 * Coordinates live hardware camera preview, real depth frame TSDF volumetric fusion,
 * live 3D point-cloud and reconstructed mesh streaming to the WebGL viewport,
 * and public MediaStore exports (Downloads/Kalip3D and Movies/Kalip3D).
 */
class ScanSessionController(
    private val context: Context,
    val hardwareConfig: ResolvedHardwareConfiguration,
    private val onTelemetryUpdate: (TelemetrySnapshot) -> Unit,
    private val onCameraPreviewFrame: (rgbJpegBase64: String, depthJpegBase64: String, medianMm: Float, w: Int, h: Int) -> Unit = { _, _, _, _, _ -> },
    private val onPointCloudUpdated: () -> Unit = {},
    private val onMeshReconstructed: () -> Unit = {}
) {
    private val worker = Executors.newSingleThreadExecutor()
    private val imuTracker = ImuPoseTracker(context)
    private var honorCapture: HonorFrontTofCapture? = null
    private var questCapture: Quest3PassthroughCapture? = null

    @Volatile
    var selectedCameraId: String? = hardwareConfig.primaryRgbCameraId ?: hardwareConfig.primaryDepthCameraId
        private set

    @Volatile
    var currentPreset: ScanQualityPreset = ScanQualityPreset.BALANCED
        private set

    @Volatile
    var state: ScanSessionState = ScanSessionState.IDLE
        private set

    private var volume = TsdfVolume(currentPreset)
    @Volatile
    var latestMesh: ReconstructedMesh? = null
        private set
    @Volatile
    private var latestDimensions: MeshDimensionsMm? = null
    @Volatile
    private var lastDistanceMm: Float = 0f
    @Volatile
    private var lastStatus: String = hardwareConfig.diagnosticSummaryTr
    @Volatile
    private var hardwareLive: Boolean = false
    @Volatile
    var lastExportUri: Uri? = null
        private set
    @Volatile
    var lastExportMime: String = "application/octet-stream"
        private set
    @Volatile
    var lastExportName: String = ""
        private set

    private val busyIntegrating = AtomicBoolean(false)

    @Synchronized
    fun startLivePreview(): Boolean {
        if (hardwareLive) return true
        val started = when (hardwareConfig.profile) {
            DeviceProfileId.META_QUEST_3_STEREO_PASSTHROUGH -> {
                if (questCapture == null) {
                    questCapture = Quest3PassthroughCapture(
                        context = context,
                        hardwareConfig = hardwareConfig,
                        imuTracker = imuTracker,
                        onDepthFrame = ::onIncomingDepthFrame,
                        onPreviewFrame = onCameraPreviewFrame,
                        onStatusMessage = { msg ->
                            lastStatus = msg
                            publishTelemetry()
                        }
                    )
                }
                questCapture?.start() == true
            }
            DeviceProfileId.HONOR_MAGIC_8_PRO_FRONT_TOF,
            DeviceProfileId.ANDROID_DEPTH_GENERIC -> {
                if (honorCapture == null) {
                    honorCapture = HonorFrontTofCapture(
                        context = context,
                        hardwareConfig = hardwareConfig,
                        imuTracker = imuTracker,
                        onDepthFrame = ::onIncomingDepthFrame,
                        onPreviewFrame = onCameraPreviewFrame,
                        onStatusMessage = { msg ->
                            lastStatus = msg
                            publishTelemetry()
                        }
                    )
                }
                honorCapture?.start(selectedCameraId) == true
            }
        }
        hardwareLive = started
        publishTelemetry()
        return started
    }

    @Synchronized
    fun selectCamera(cameraId: String): Boolean {
        selectedCameraId = cameraId
        pauseCamera()
        return startLivePreview()
    }

    @Synchronized
    fun pauseCamera() {
        honorCapture?.stop(); honorCapture = null
        questCapture?.stop(); questCapture = null
        hardwareLive = false
    }

    fun setQualityPreset(preset: ScanQualityPreset) {
        worker.execute {
            currentPreset = preset
            if (state != ScanSessionState.SCANNING) {
                volume = TsdfVolume(preset)
                latestMesh = null
                latestDimensions = null
                if (state == ScanSessionState.READY) state = ScanSessionState.IDLE
            }
            lastStatus = "Tarama kalitesi '${preset.labelTr}' (${(preset.voxelSizeMeters * 1000).toInt()} mm voksel) seçildi."
            publishTelemetry()
        }
    }

    fun startHardwareScan(): Boolean {
        if (!hardwareLive) {
            val ok = startLivePreview()
            if (!ok) {
                lastStatus = "Kamera açılamadı — lütfen kamera iznini onaylayın."
                publishTelemetry()
                return false
            }
        }
        worker.execute {
            volume = TsdfVolume(currentPreset)
            latestMesh = null
            latestDimensions = null
            honorCapture?.resetTrackingState()
            honorCapture?.isScanning = true
            questCapture?.isScanning = true
            state = ScanSessionState.SCANNING
            lastStatus = "Canlı tarama başladı — kamerayı nesnenin etrafında yavaşça gezdirin veya nesneyi çevirin."
            publishTelemetry()
        }
        return true
    }

    fun stopAndReconstruct() {
        honorCapture?.isScanning = false
        questCapture?.isScanning = false
        state = ScanSessionState.RECONSTRUCTING
        lastStatus = "Gerçek tarama verisinden 3D yüzey ağı oluşturuluyor (${currentPreset.labelTr})..."
        publishTelemetry()

        worker.execute {
            if (volume.integratedFrames == 0) {
                state = ScanSessionState.IDLE
                lastStatus = "Henüz derinlik karesi yakalanmadı. Tarama sırasında kamerayı nesne etrafında hareket ettirin."
                publishTelemetry()
                return@execute
            }

            val rawMesh = MarchingTetrahedraExtractor.extract(volume, minVoxelWeight = 0.20f)
            val finalMesh = if (currentPreset.taubinPasses > 0 && rawMesh.triangleCount > 0) {
                MeshPostProcessor.taubinSmooth(rawMesh, currentPreset.taubinPasses)
            } else {
                rawMesh
            }
            val dims = MeshPostProcessor.measureDimensions(finalMesh)
            latestMesh = finalMesh
            latestDimensions = dims
            state = if (finalMesh.triangleCount > 0) ScanSessionState.READY else ScanSessionState.IDLE
            lastStatus = if (finalMesh.triangleCount > 0) {
                "Gerçek 3D model hazır: ${finalMesh.triangleCount} üçgen, ${finalMesh.vertexCount} köşe (${dims.widthMm.toInt()}×${dims.heightMm.toInt()}×${dims.depthMm.toInt()} mm)."
            } else {
                "Yeterli yüzey derinliği oluşmadı (${volume.integratedFrames} kare). Daha yakın (25–60 cm) ve daha yavaş tarayın."
            }
            publishTelemetry()
            if (finalMesh.triangleCount > 0) {
                onMeshReconstructed()
            }
        }
    }

    fun reset() {
        honorCapture?.isScanning = false
        questCapture?.isScanning = false
        honorCapture?.resetTrackingState()
        worker.execute {
            volume.reset()
            latestMesh = null
            latestDimensions = null
            state = ScanSessionState.IDLE
            lastStatus = "Tarama sıfırlandı. Canlı kamera yeni tarama için hazır."
            publishTelemetry()
        }
    }

    fun exportMeshToPublicDownloads(format: String): SavedExportResult {
        val mesh = latestMesh ?: return SavedExportResult(
            ok = false,
            displayPath = "",
            contentUri = null,
            bytes = 0,
            mimeType = "application/octet-stream",
            error = "Önce bir 3D tarama oluşturun."
        )
        val stamp = System.currentTimeMillis()
        val fmt = format.lowercase()
        val filename = "kalip3d_${currentPreset.id}_$stamp.$fmt"
        val (bytes, mime) = when (fmt) {
            "glb" -> MeshExporters.toGlb(mesh) to "model/gltf-binary"
            "ply" -> MeshExporters.toPly(mesh).toByteArray(Charsets.UTF_8) to "application/octet-stream"
            "obj" -> MeshExporters.toObj(mesh).toByteArray(Charsets.UTF_8) to "text/plain"
            "stl" -> MeshExporters.toBinaryStl(mesh) to "model/stl"
            else -> return SavedExportResult(false, "", null, 0, "application/octet-stream", "Desteklenmeyen format: $fmt")
        }

        val res = MediaStoreExportManager.saveModelToDownloads(context, filename, bytes, mime)
        if (res.ok) {
            recordLastExport(res, filename)
            lastStatus = "Kaydedildi: ${res.displayPath} (${(res.bytes / 1024).coerceAtLeast(1)} KB)"
        } else {
            lastStatus = "Dışa aktarma hatası: ${res.error}"
        }
        publishTelemetry()
        return res
    }

    fun recordLastExport(res: SavedExportResult, filename: String) {
        lastExportUri = res.contentUri
        lastExportMime = res.mimeType
        lastExportName = filename
    }

    /** Packs live surface voxels (x,y,z,r,g,b Float32s) into Base64 for real-time WebGL point-cloud preview. */
    fun encodeLivePointCloudBase64(maxPoints: Int = 12000): String {
        val res = volume.res
        val vs = volume.voxelSize
        val ox = volume.originX; val oy = volume.originY; val oz = volume.originZ
        val tsdf = volume.tsdf; val w = volume.weight
        val cr = volume.colorR; val cg = volume.colorG; val cb = volume.colorB
        val stride = if (res > 64) 2 else 1

        val out = FloatArray(maxPoints * 6)
        var count = 0
        outer@ for (z in 0 until res step stride) {
            for (y in 0 until res step stride) {
                for (x in 0 until res step stride) {
                    val i = volume.index(x, y, z)
                    if (w[i] > 0.25f && abs(tsdf[i]) < 0.42f) {
                        val base = count * 6
                        out[base] = ox + (x + 0.5f) * vs
                        out[base + 1] = oy + (y + 0.5f) * vs
                        out[base + 2] = oz + (z + 0.5f) * vs
                        out[base + 3] = (cr[i] / 255f).coerceIn(0f, 1f)
                        out[base + 4] = (cg[i] / 255f).coerceIn(0f, 1f)
                        out[base + 5] = (cb[i] / 255f).coerceIn(0f, 1f)
                        count++
                        if (count >= maxPoints) break@outer
                    }
                }
            }
        }
        if (count == 0) return ""
        val bb = ByteBuffer.allocate(count * 6 * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count * 6) bb.putFloat(out[i])
        return Base64.encodeToString(bb.array(), Base64.NO_WRAP)
    }

    /**
     * Packs the REAL reconstructed ReconstructedMesh into a binary little-endian buffer for WebGL 2.0:
     * Header (32 bytes): uint32 vertexCount, uint32 indexCount, float32 minX,minY,minZ,maxX,maxY,maxZ
     * Payload: positions (3*V floats), normals (3*V floats), colors (3*V floats), indices (I uint32)
     */
    fun encodeReconstructedMeshBase64(): String {
        val mesh = latestMesh ?: return ""
        if (mesh.vertexCount == 0 || mesh.triangleCount == 0) return ""
        val dims = latestDimensions ?: MeshPostProcessor.measureDimensions(mesh)
        val vCount = mesh.vertexCount
        val iCount = mesh.indices.size
        val totalBytes = 32 + vCount * 3 * 4 * 3 + iCount * 4
        val bb = ByteBuffer.allocate(totalBytes).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(vCount)
        bb.putInt(iCount)
        bb.putFloat(dims.minX); bb.putFloat(dims.minY); bb.putFloat(dims.minZ)
        bb.putFloat(dims.maxX); bb.putFloat(dims.maxY); bb.putFloat(dims.maxZ)
        for (f in mesh.positions) bb.putFloat(f)
        for (f in mesh.normals) bb.putFloat(f)
        for (f in mesh.colors) bb.putFloat(f)
        for (idx in mesh.indices) bb.putInt(idx)
        return Base64.encodeToString(bb.array(), Base64.NO_WRAP)
    }

    private fun onIncomingDepthFrame(frame: DepthFrame) {
        if (state != ScanSessionState.SCANNING) return
        if (!busyIntegrating.compareAndSet(false, true)) return

        worker.execute {
            try {
                val stats: IntegrationStats = volume.integrate(frame)
                lastDistanceMm = frame.medianDepthMeters() * 1000f
                lastStatus = "Canlı tarama: ${stats.frameNumber} derinlik karesi, ${stats.activeSurfaceVoxels} yüzey vokseli (Kapsama: ${stats.coveragePercent.toInt()}%)."
                publishTelemetry()
                if (stats.frameNumber == 1 || stats.frameNumber % 2 == 0) {
                    onPointCloudUpdated()
                }
            } finally {
                busyIntegrating.set(false)
            }
        }
    }

    fun snapshot(): TelemetrySnapshot {
        val m = latestMesh
        return TelemetrySnapshot(
            state = state,
            profile = hardwareConfig.profile,
            preset = currentPreset,
            integratedFrames = volume.integratedFrames,
            coveragePercent = volume.coveragePercent(),
            medianDistanceMm = lastDistanceMm,
            activeSurfaceVoxels = volume.countSurfaceVoxels(),
            vertexCount = m?.vertexCount ?: 0,
            triangleCount = m?.triangleCount ?: 0,
            dimensionsMm = latestDimensions,
            statusMessage = lastStatus,
            hardwareLive = hardwareLive,
            activeCameraId = selectedCameraId
        )
    }

    private fun publishTelemetry() {
        onTelemetryUpdate(snapshot())
    }

    fun shutdown() {
        pauseCamera()
        worker.shutdownNow()
    }
}
