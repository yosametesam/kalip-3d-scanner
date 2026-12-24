package com.kalip3d.scanner.reconstruction

/**
 * Three user-selectable 3D scan quality tiers:
 *  - FAST     ("Hızlı")       : Rapid volumetric preview, coarse 8.0 mm voxels, 30 fps target
 *  - BALANCED ("Ortalama")    : Everyday metric object capture, 4.5 mm voxels, bilateral + Taubin smoothing
 *  - ULTRA    ("En Kaliteli") : High-detail studio reconstruction, 2.5 mm voxels, multi-pass denoising & fine normals
 */
enum class ScanQualityPreset(
    val id: String,
    val labelTr: String,
    val labelEn: String,
    val summaryTr: String,
    val summaryEn: String,
    val voxelSizeMeters: Float,
    val gridResolution: Int,
    val truncationMeters: Float,
    val depthSubsampleStride: Int,
    val bilateralPasses: Int,
    val taubinPasses: Int,
    val minConfidence: Float,
    val targetFps: Int,
    val maxWeightPerVoxel: Float
) {
    FAST(
        id = "fast",
        labelTr = "Hızlı",
        labelEn = "Fast",
        summaryTr = "8 mm voksel, anlık önizleme ve hızlı alan/obje yakalama",
        summaryEn = "8 mm voxel, rapid preview and fast object capture",
        voxelSizeMeters = 0.0080f,
        gridResolution = 48,
        truncationMeters = 0.024f,
        depthSubsampleStride = 2,
        bilateralPasses = 0,
        taubinPasses = 0,
        minConfidence = 0.25f,
        targetFps = 30,
        maxWeightPerVoxel = 16f
    ),
    BALANCED(
        id = "balanced",
        labelTr = "Ortalama",
        labelEn = "Balanced",
        summaryTr = "4.5 mm voksel, kenar koruyan filtre ve dengeli yüzey ağı",
        summaryEn = "4.5 mm voxel, edge-preserving filter and clean balanced mesh",
        voxelSizeMeters = 0.0045f,
        gridResolution = 80,
        truncationMeters = 0.016f,
        depthSubsampleStride = 1,
        bilateralPasses = 1,
        taubinPasses = 1,
        minConfidence = 0.40f,
        targetFps = 20,
        maxWeightPerVoxel = 32f
    ),
    ULTRA(
        id = "ultra",
        labelTr = "En Kaliteli",
        labelEn = "Ultra",
        summaryTr = "2.5 mm voksel, çift geçişli gürültü giderme ve yüksek yoğunluklu ağ",
        summaryEn = "2.5 mm voxel, dual-pass denoising and studio-density mesh",
        voxelSizeMeters = 0.0025f,
        gridResolution = 120,
        truncationMeters = 0.010f,
        depthSubsampleStride = 1,
        bilateralPasses = 2,
        taubinPasses = 2,
        minConfidence = 0.55f,
        targetFps = 12,
        maxWeightPerVoxel = 64f
    );

    val volumeSideMeters: Float
        get() = voxelSizeMeters * gridResolution

    val totalVoxelCount: Int
        get() = gridResolution * gridResolution * gridResolution

    companion object {
        fun fromId(id: String?): ScanQualityPreset {
            return values().firstOrNull { it.id.equals(id, ignoreCase = true) } ?: BALANCED
        }
    }
}
