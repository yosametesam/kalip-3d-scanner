/**
 * Shared 3D scan quality presets matching Android ScanQualityPreset.kt.
 * Provides three distinct speed/fidelity tradeoffs: Fast (Hızlı), Balanced (Ortalama), Ultra (En Kaliteli).
 */
export const SCAN_QUALITY_PRESETS = Object.freeze({
  fast: Object.freeze({
    id: "fast",
    labelTr: "Hızlı",
    labelEn: "Fast",
    summaryTr: "8.0 mm voksel, anlık önizleme ve hızlı obje yakalama",
    summaryEn: "8.0 mm voxel, instant preview and rapid object capture",
    nativeVoxelMm: 8.0,
    nativeGridRes: 48,
    studioGridRes: 34,
    volumeSideMeters: 0.27,
    truncationMeters: 0.022,
    bilateralPasses: 0,
    taubinPasses: 0,
    minConfidence: 0.25,
    targetFps: 30,
    orbitSteps: 14,
    elevationRings: [-0.22, 0.24],
    depthWidth: 64,
    depthHeight: 48
  }),
  balanced: Object.freeze({
    id: "balanced",
    labelTr: "Ortalama",
    labelEn: "Balanced",
    summaryTr: "4.5 mm voksel, kenar koruyan filtre ve dengeli yüzey ağı",
    summaryEn: "4.5 mm voxel, edge-preserving filter and clean balanced mesh",
    nativeVoxelMm: 4.5,
    nativeGridRes: 80,
    studioGridRes: 50,
    volumeSideMeters: 0.26,
    truncationMeters: 0.016,
    bilateralPasses: 1,
    taubinPasses: 1,
    minConfidence: 0.40,
    targetFps: 20,
    orbitSteps: 18,
    elevationRings: [-0.28, 0.08, 0.36],
    depthWidth: 76,
    depthHeight: 58
  }),
  ultra: Object.freeze({
    id: "ultra",
    labelTr: "En Kaliteli",
    labelEn: "Ultra",
    summaryTr: "2.5 mm voksel, çift geçişli gürültü giderme ve stüdyo yoğunluklu ağ",
    summaryEn: "2.5 mm voxel, dual-pass denoising and studio-density mesh",
    nativeVoxelMm: 2.5,
    nativeGridRes: 120,
    studioGridRes: 68,
    volumeSideMeters: 0.25,
    truncationMeters: 0.011,
    bilateralPasses: 2,
    taubinPasses: 2,
    minConfidence: 0.55,
    targetFps: 12,
    orbitSteps: 24,
    elevationRings: [-0.34, -0.04, 0.26, 0.50],
    depthWidth: 88,
    depthHeight: 66
  })
});

export const DEVICE_PROFILES = Object.freeze({
  HONOR_MAGIC_8_PRO_FRONT_TOF: Object.freeze({
    id: "HONOR_MAGIC_8_PRO_FRONT_TOF",
    displayNameTr: "Honor Magic 8 Pro",
    displayNameEn: "Honor Magic 8 Pro",
    sensorTitleTr: "Ön Kızılötesi 3D ToF / Biyometri Sensörü + 50MP Ön RGB",
    sensorTitleEn: "Front Infrared 3D ToF Biometric Sensor + 50MP Front RGB",
    apiSummaryTr: "Camera2 DEPTH16 + MONOCHROME IR + IMU 6DoF Füzyon",
    apiSummaryEn: "Camera2 DEPTH16 + MONOCHROME IR + IMU 6DoF Fusion",
    optimalRangeMinMm: 180,
    optimalRangeMaxMm: 850,
    orbitRadiusMeters: 0.40,
    noiseStdMeters: 0.0005,
    isXrHeadset: false
  }),
  META_QUEST_3_STEREO_PASSTHROUGH: Object.freeze({
    id: "META_QUEST_3_STEREO_PASSTHROUGH",
    displayNameTr: "Meta Quest 3",
    displayNameEn: "Meta Quest 3",
    sensorTitleTr: "Çift Stereo Passthrough Kamera + Environment Depth Sensörü",
    sensorTitleEn: "Dual Stereo Passthrough Cameras + Environment Depth Sensor",
    apiSummaryTr: "Horizon OS Camera2 PCA (Sol/Sağ) + XR_META_environment_depth",
    apiSummaryEn: "Horizon OS Camera2 PCA (Left/Right) + XR_META_environment_depth",
    optimalRangeMinMm: 350,
    optimalRangeMaxMm: 2400,
    orbitRadiusMeters: 0.54,
    noiseStdMeters: 0.0012,
    isXrHeadset: true
  })
});

export function getPreset(id) {
  return SCAN_QUALITY_PRESETS[id] || SCAN_QUALITY_PRESETS.balanced;
}
