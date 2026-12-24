package com.kalip3d.scanner.session

import android.content.Context
import com.kalip3d.scanner.device.DeviceProfileId
import com.kalip3d.scanner.device.ResolvedHardwareConfiguration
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
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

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
    val hardwareLive: Boolean
)

/**
 * Coordinates hardware sensor capture (Honor Magic 8 Pro Front ToF or Meta Quest 3 Passthrough),
 * volumetric TSDF fusion, quality preset configuration, and 3D mesh export on a worker thread.
 */
class ScanSessionController(
    private val context: Context,
    val hardwareConfig: ResolvedHardwareConfiguration,
    private val onTelemetryUpdate: (TelemetrySnapshot) -> Unit
) {
    private val worker = Executors.newSingleThreadExecutor()
    private val imuTracker = ImuPoseTracker(context)
    private var honorCapture: HonorFrontTofCapture? = null
    private var questCapture: Quest3PassthroughCapture? = null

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
    private val busyIntegrating = AtomicBoolean(false)

    fun setQualityPreset(preset: ScanQualityPreset) {
        worker.execute {
            currentPreset = preset
            volume = TsdfVolume(preset)
            latestMesh = null
            latestDimensions = null
            if (state == ScanSessionState.READY) {
                state = ScanSessionState.IDLE
            }
            lastStatus = "Tarama kalitesi '${preset.labelTr}' (${(preset.voxelSizeMeters * 1000).toInt()} mm voksel) olarak ayarlandı."
            publishTelemetry()
        }
    }

    fun startHardwareScan(): Boolean {
        if (state == ScanSessionState.SCANNING) return true
        volume = TsdfVolume(currentPreset)
        latestMesh = null
        latestDimensions = null
        state = ScanSessionState.SCANNING

        val started = when (hardwareConfig.profile) {
            DeviceProfileId.META_QUEST_3_STEREO_PASSTHROUGH -> {
                questCapture = Quest3PassthroughCapture(
                    context = context,
                    hardwareConfig = hardwareConfig,
                    imuTracker = imuTracker,
                    onDepthFrame = ::onIncomingDepthFrame,
                    onStatusMessage = { msg ->
                        lastStatus = msg
                        publishTelemetry()
                    }
                )
                questCapture?.start() == true
            }
            DeviceProfileId.HONOR_MAGIC_8_PRO_FRONT_TOF,
            DeviceProfileId.ANDROID_DEPTH_GENERIC -> {
                honorCapture = HonorFrontTofCapture(
                    context = context,
                    hardwareConfig = hardwareConfig,
                    imuTracker = imuTracker,
                    onDepthFrame = ::onIncomingDepthFrame,
                    onStatusMessage = { msg ->
                        lastStatus = msg
                        publishTelemetry()
                    }
                )
                honorCapture?.start() == true
            }
        }

        hardwareLive = started
        if (!started) {
            state = ScanSessionState.IDLE
        }
        publishTelemetry()
        return started
    }

    fun stopAndReconstruct(onMeshReady: (ReconstructedMesh, MeshDimensionsMm) -> Unit = { _, _ -> }) {
        honorCapture?.stop(); honorCapture = null
        questCapture?.stop(); questCapture = null
        hardwareLive = false
        state = ScanSessionState.RECONSTRUCTING
        lastStatus = "3D yüzey ağı oluşturuluyor (${currentPreset.labelTr})..."
        publishTelemetry()

        worker.execute {
            val rawMesh = MarchingTetrahedraExtractor.extract(volume)
            val finalMesh = if (currentPreset.taubinPasses > 0) {
                MeshPostProcessor.taubinSmooth(rawMesh, currentPreset.taubinPasses)
            } else {
                rawMesh
            }
            val dims = MeshPostProcessor.measureDimensions(finalMesh)
            latestMesh = finalMesh
            latestDimensions = dims
            state = ScanSessionState.READY
            lastStatus = "3D model hazır: ${finalMesh.triangleCount} üçgen (${dims.widthMm.toInt()}×${dims.heightMm.toInt()}×${dims.depthMm.toInt()} mm)."
            publishTelemetry()
            onMeshReady(finalMesh, dims)
        }
    }

    fun reset() {
        honorCapture?.stop(); honorCapture = null
        questCapture?.stop(); questCapture = null
        hardwareLive = false
        worker.execute {
            volume.reset()
            latestMesh = null
            latestDimensions = null
            state = ScanSessionState.IDLE
            lastStatus = hardwareConfig.diagnosticSummaryTr
            publishTelemetry()
        }
    }

    fun exportMeshToFile(format: String): File? {
        val mesh = latestMesh ?: return null
        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "exports").apply { mkdirs() }
        val stamp = System.currentTimeMillis()
        val cleanFmt = format.lowercase()
        val file = File(dir, "kalip3d_${currentPreset.id}_$stamp.$cleanFmt")
        when (cleanFmt) {
            "glb" -> file.writeBytes(MeshExporters.toGlb(mesh))
            "ply" -> file.writeText(MeshExporters.toPly(mesh), Charsets.UTF_8)
            "obj" -> file.writeText(MeshExporters.toObj(mesh), Charsets.UTF_8)
            "stl" -> file.writeBytes(MeshExporters.toBinaryStl(mesh))
            else -> return null
        }
        lastStatus = "Dışa aktarıldı: ${file.name}"
        publishTelemetry()
        return file
    }

    private fun onIncomingDepthFrame(frame: DepthFrame) {
        if (state != ScanSessionState.SCANNING) return
        if (!busyIntegrating.compareAndSet(false, true)) return

        worker.execute {
            try {
                val stats: IntegrationStats = volume.integrate(frame)
                lastDistanceMm = frame.medianDepthMeters() * 1000f
                if (stats.frameNumber % 2 == 0) {
                    publishTelemetry()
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
            hardwareLive = hardwareLive
        )
    }

    private fun publishTelemetry() {
        onTelemetryUpdate(snapshot())
    }

    fun shutdown() {
        honorCapture?.stop(); honorCapture = null
        questCapture?.stop(); questCapture = null
        worker.shutdownNow()
    }
}
