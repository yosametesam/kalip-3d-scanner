/**
 * Kalıp 3D Interactive Studio Controller
 * Connects:
 *  - Native Android bridge (Honor Magic 8 Pro Front 3D ToF / Meta Quest 3 Passthrough Camera2)
 *  - On-device TSDF + Marching Tetrahedra volumetric reconstruction engine
 *  - WebGL 2.0 metrology viewport + 2D sensor depth PiP
 *  - Ola smooth realtime telemetry interpolation + Motion spring preset selector
 *  - GLB 2.0 / PLY / OBJ / STL + WebM Turntable exporters
 */
import Ola from "./vendor/ola.js";
import { createSpringDriver, prefersReducedMotion } from "./motion-spring.js";
import { DEVICE_PROFILES, getPreset } from "./scan-presets.js";
import {
  TsdfVolumeJS,
  captureCalibrationDepthFrame,
  extractWatertightMesh
} from "./depth-engine.js";
import {
  exportMeshToBinaryStl,
  exportMeshToGlb,
  exportMeshToObj,
  exportMeshToPly
} from "./mesh-exporters.js";
import { ScannerViewport3D, drawSensorDepthFeed } from "./webgl-viewport.js";
import {
  detectRuntimeEnvironment,
  getProfileDetails,
  probeWebXrDepthSupport,
  saveExportedArtifact
} from "./device-bridge.js";

const COPY = {
  tr: {
    navScan: "Tara",
    navSensor: "Sensör",
    navExport: "Aktar",
    metricCoverage: "Kapsama",
    metricTriangles: "Üçgen",
    metricDimensions: "Ölçü (mm)",
    metricFrames: "Derinlik Karesi",
    shadeMesh: "Yüzey",
    shadeDepth: "Derinlik",
    shadeWire: "Tel kafes",
    shadePoints: "Nokta",
    toolTurntable: "Döndür",
    toolCaliper: "Kumpas",
    toolResetView: "Sıfırla",
    headingQuality: "Tarama kalitesi",
    presetFast: "Hızlı",
    presetBalanced: "Ortalama",
    presetUltra: "En kaliteli",
    actionStartScan: "Taramayı başlat",
    actionStopScan: "Taramayı bitir ve oluştur",
    actionRescan: "Yeniden tara",
    actionClear: "Temizle",
    coverageTitle: "360° derinlik kapsaması",
    headingSubject: "Kalibrasyon nesnesi",
    subjectVessel: "Seramik vazo",
    subjectFlange: "Mekanik flanş",
    subjectBust: "Heykel büstü",
    headingSensor: "Aktif donanım sensörü",
    specPipeline: "Veri hattı",
    specRange: "Çalışma mesafesi",
    specVoxel: "Voksel / Izgara",
    specSmoothing: "Yüzey filtresi",
    headingExport: "3D model dışa aktar",
    expGlb: "Blender, Quest, Web",
    expPly: "Renkli nokta ve ağ",
    expObj: "Evrensel 3D ağ",
    expStl: "3D baskı ve CAD",
    actionTurntableVideo: "360° döner video kaydet (WebM)",
    sourceSim: "Kalibrasyon Simülatörü",
    sourceNative: "Canlı Donanım Sensörü",
    sourceWebXr: "WebXR Derinlik Hazır",
    statusReady: "Hazır. Tarama başlatıldığında derinlik kareleri TSDF hacmine işlenir.",
    statusScanning: (n, total, presetName) => `${presetName} tarama sürüyor: ${n}/${total} derinlik karesi TSDF hacmine birleştirildi.`,
    statusReconstructing: (presetName) => `${presetName} kalitede 3D yüzey ağı oluşturuluyor...`,
    statusDone: (tris, verts, w, h, d, ms) => `3D model oluşturuldu: ${tris.toLocaleString("tr-TR")} üçgen, ${verts.toLocaleString("tr-TR")} köşe (${w}×${h}×${d} mm, ${ms} ms).`,
    statusExported: (name, kb) => `Dışa aktarıldı: ${name} (${kb} KB).`,
    statusCleared: "Hacim temizlendi. Yeni tarama için hazır.",
    statusRecording: "360° döner sahne kaydı alınıyor...",
    statusVideoDone: "360° WebM video kaydedildi.",
    statusVideoUnsupported: "Bu tarayıcıda MediaRecorder WebM kaydı desteklenmiyor."
  },
  en: {
    navScan: "Scan",
    navSensor: "Sensor",
    navExport: "Export",
    metricCoverage: "Coverage",
    metricTriangles: "Triangles",
    metricDimensions: "Size (mm)",
    metricFrames: "Depth Frames",
    shadeMesh: "Surface",
    shadeDepth: "Depth",
    shadeWire: "Wireframe",
    shadePoints: "Points",
    toolTurntable: "Turntable",
    toolCaliper: "Caliper",
    toolResetView: "Reset",
    headingQuality: "Scan quality",
    presetFast: "Fast",
    presetBalanced: "Balanced",
    presetUltra: "Ultra",
    actionStartScan: "Start scan",
    actionStopScan: "Finish and reconstruct",
    actionRescan: "Scan again",
    actionClear: "Clear",
    coverageTitle: "360° depth coverage",
    headingSubject: "Calibration subject",
    subjectVessel: "Ceramic vessel",
    subjectFlange: "Mechanical flange",
    subjectBust: "Sculptural bust",
    headingSensor: "Active hardware sensor",
    specPipeline: "Pipeline",
    specRange: "Working range",
    specVoxel: "Voxel / Grid",
    specSmoothing: "Surface filter",
    headingExport: "Export 3D model",
    expGlb: "Blender, Quest, Web",
    expPly: "Colored mesh & cloud",
    expObj: "Universal 3D mesh",
    expStl: "3D printing & CAD",
    actionTurntableVideo: "Record 360° turntable video (WebM)",
    sourceSim: "Calibration Simulator",
    sourceNative: "Live Hardware Sensor",
    sourceWebXr: "WebXR Depth Ready",
    statusReady: "Ready. Depth frames fuse into the volumetric TSDF grid when scanning starts.",
    statusScanning: (n, total, presetName) => `${presetName} scan active: ${n}/${total} depth frames fused into TSDF volume.`,
    statusReconstructing: (presetName) => `Extracting ${presetName} 3D surface mesh...`,
    statusDone: (tris, verts, w, h, d, ms) => `3D mesh ready: ${tris.toLocaleString("en-US")} triangles, ${verts.toLocaleString("en-US")} vertices (${w}×${h}×${d} mm, ${ms} ms).`,
    statusExported: (name, kb) => `Exported: ${name} (${kb} KB).`,
    statusCleared: "Volume cleared. Ready for next capture.",
    statusRecording: "Recording 360° turntable clip...",
    statusVideoDone: "360° WebM video exported.",
    statusVideoUnsupported: "MediaRecorder WebM recording is not supported in this browser."
  }
};

const PRESET_ORDER = ["fast", "balanced", "ultra"];

class KalipStudioApp {
  constructor() {
    this.runtime = detectRuntimeEnvironment();
    this.lang = "tr";
    this.profileId = this.runtime.profileId;
    this.presetId = "balanced";
    this.subjectId = "vessel";
    this.isScanning = false;
    this.scanTimer = null;
    this.volume = null;
    this.mesh = null;
    this.orbitQueue = [];
    this.orbitCursor = 0;

    // Smooth realtime telemetry numbers powered by franciscop/ola
    this.smoothMetrics = Ola({
      coverage: 0,
      triangles: 0,
      distanceCm: 40.0,
      frames: 0
    }, prefersReducedMotion() ? 1 : 220);

    this.el = {
      viewportCanvas: document.getElementById("viewportCanvas"),
      depthPipCanvas: document.getElementById("depthPipCanvas"),
      pipSensorLabel: document.getElementById("pipSensorLabel"),
      pipDistance: document.getElementById("pipDistance"),
      hudCoverage: document.getElementById("hudCoverage"),
      hudTriangles: document.getElementById("hudTriangles"),
      hudDimensions: document.getElementById("hudDimensions"),
      hudFrames: document.getElementById("hudFrames"),
      coveragePercentText: document.getElementById("coveragePercentText"),
      coverageProgress: document.getElementById("coverageProgress"),
      coverageFill: document.getElementById("coverageFill"),
      presetSummary: document.getElementById("presetSummary"),
      qualityThumb: document.getElementById("qualityThumb"),
      scanActionBtn: document.getElementById("scanActionBtn"),
      scanActionLabel: document.getElementById("scanActionLabel"),
      clearScanBtn: document.getElementById("clearScanBtn"),
      sourceModeTag: document.getElementById("sourceModeTag"),
      sensorDescription: document.getElementById("sensorDescription"),
      specPipelineVal: document.getElementById("specPipelineVal"),
      specRangeVal: document.getElementById("specRangeVal"),
      specVoxelVal: document.getElementById("specVoxelVal"),
      specSmoothingVal: document.getElementById("specSmoothingVal"),
      statusHost: document.getElementById("statusHost"),
      langToggleBtn: document.getElementById("langToggleBtn"),
      themeToggleBtn: document.getElementById("themeToggleBtn"),
      turntableBtn: document.getElementById("turntableBtn"),
      caliperBtn: document.getElementById("caliperBtn"),
      resetViewBtn: document.getElementById("resetViewBtn"),
      recordTurntableBtn: document.getElementById("recordTurntableBtn"),
      inspectorPanel: document.getElementById("inspectorPanel"),
      sheetToggleBtn: document.getElementById("sheetToggleBtn"),
      calibrationSection: document.getElementById("calibrationSection")
    };

    this.viewport = new ScannerViewport3D(this.el.viewportCanvas);
    this.thumbSpring = createSpringDriver(1, { duration: 0.28, bounce: 0.14 }, (idxVal) => {
      if (this.el.qualityThumb) {
        this.el.qualityThumb.style.transform = `translateX(${idxVal * 100}%)`;
      }
    });

    this._bindEvents();
    this._bindNativeHooks();
    this._syncProfileUI();
    this._syncPresetUI();
    this._startTelemetryTicker();
    this._checkWebXrAndRunInitialScan();
  }

  _t(key) {
    return COPY[this.lang][key];
  }

  _bindEvents() {
    // Device profile toggle (auto-selected on real hardware, switchable for preview/calibration)
    document.querySelectorAll(".device-tab").forEach((btn) => {
      btn.addEventListener("click", () => {
        this.profileId = btn.dataset.profile;
        this._syncProfileUI();
        this._updatePipIdleFrame();
        this._setStatus(
          this.lang === "tr"
            ? `${getProfileDetails(this.profileId).displayNameTr} sensör profili etkinleştirildi.`
            : `${getProfileDetails(this.profileId).displayNameEn} sensor profile active.`
        );
      });
    });

    // Quality preset selector (Fast / Balanced / Ultra)
    document.querySelectorAll(".quality-option").forEach((btn) => {
      btn.addEventListener("click", () => {
        const nextId = btn.dataset.preset;
        if (!nextId) return;
        this.presetId = nextId;
        this._syncPresetUI();
        if (window.NativeDepthBridge && typeof window.NativeDepthBridge.setQualityPreset === "function") {
          window.NativeDepthBridge.setQualityPreset(nextId);
        }
        // Immediately rebuild with newly selected quality so user sees real resolution delta!
        if (!this.isScanning) {
          this.startScan();
        }
      });
    });

    // Shading view modes
    document.querySelectorAll(".shading-btn").forEach((btn) => {
      btn.addEventListener("click", () => {
        document.querySelectorAll(".shading-btn").forEach((b) => b.setAttribute("aria-pressed", String(b === btn)));
        this.viewport.setMode(btn.dataset.shade);
      });
    });

    // Calibration subject selector
    document.querySelectorAll(".subject-btn").forEach((btn) => {
      btn.addEventListener("click", () => {
        document.querySelectorAll(".subject-btn").forEach((b) => b.setAttribute("aria-pressed", String(b === btn)));
        this.subjectId = btn.dataset.subject;
        if (!this.isScanning) {
          this.startScan();
        }
      });
    });

    // Navigation rail scrolls inspector cleanly to the chosen section
    document.querySelectorAll(".rail-btn").forEach((btn) => {
      btn.addEventListener("click", () => {
        document.querySelectorAll(".rail-btn").forEach((b) => b.setAttribute("aria-selected", String(b === btn)));
        const sec = this.el.inspectorPanel.querySelector(`[data-section="${btn.dataset.panel}"]`);
        sec?.scrollIntoView({ behavior: prefersReducedMotion() ? "auto" : "smooth", block: "start" });
      });
    });

    // Scan / Stop button
    this.el.scanActionBtn.addEventListener("click", () => {
      if (this.isScanning) {
        this.finishScanNow();
      } else {
        this.startScan();
      }
    });

    // Clear button
    this.el.clearScanBtn.addEventListener("click", () => this.clearScan());

    // Viewport helper controls
    this.el.turntableBtn.addEventListener("click", () => {
      this.viewport.autoTurntable = !this.viewport.autoTurntable;
      this.el.turntableBtn.setAttribute("aria-pressed", String(this.viewport.autoTurntable));
    });
    this.el.caliperBtn.addEventListener("click", () => {
      this.viewport.showCaliper = !this.viewport.showCaliper;
      this.el.caliperBtn.setAttribute("aria-pressed", String(this.viewport.showCaliper));
    });
    this.el.resetViewBtn.addEventListener("click", () => this.viewport.resetCamera());

    // Export 3D files (GLB, PLY, OBJ, STL)
    document.querySelectorAll(".export-btn").forEach((btn) => {
      btn.addEventListener("click", () => this._handleExport(btn.dataset.export));
    });

    // 360° Turntable WebM video export
    this.el.recordTurntableBtn.addEventListener("click", () => this._recordTurntableClip());

    // Language switch (TR / EN)
    this.el.langToggleBtn.addEventListener("click", () => {
      this.lang = this.lang === "tr" ? "en" : "tr";
      document.documentElement.lang = this.lang;
      this.el.langToggleBtn.textContent = this.lang === "tr" ? "EN" : "TR";
      this._applyTranslations();
    });

    // Dark / Light mode toggle
    this.el.themeToggleBtn.addEventListener("click", () => {
      const next = document.documentElement.dataset.mode === "light" ? "dark" : "light";
      document.documentElement.dataset.mode = next;
      this.viewport.setLightTheme(next === "light");
      try { localStorage.setItem("kalip3d_theme", next); } catch {}
    });

    // Mobile sheet collapse toggle
    this.el.sheetToggleBtn.addEventListener("click", () => {
      const collapsed = this.el.inspectorPanel.dataset.collapsed === "true";
      this.el.inspectorPanel.dataset.collapsed = String(!collapsed);
      this.el.sheetToggleBtn.setAttribute("aria-expanded", String(collapsed));
    });
  }

  _bindNativeHooks() {
    window.onNativeTelemetry = (t) => {
      if (!t) return;
      this.smoothMetrics.set({
        coverage: t.coveragePercent || 0,
        triangles: t.triangleCount || 0,
        distanceCm: (t.medianDistanceMm || 0) / 10,
        frames: t.integratedFrames || 0
      });
      if (t.statusMessage) this._setStatus(t.statusMessage);
    };

    window.handleAndroidBack = () => {
      if (this.isScanning) {
        this.finishScanNow();
        return true;
      }
      if (window.innerWidth <= 959 && this.el.inspectorPanel.dataset.collapsed === "false") {
        this.el.inspectorPanel.dataset.collapsed = "true";
        this.el.sheetToggleBtn.setAttribute("aria-expanded", "false");
        return true;
      }
      return false;
    };
  }

  async _checkWebXrAndRunInitialScan() {
    if (this.runtime.mode === "native-android") {
      this.el.sourceModeTag.dataset.live = "true";
      this.el.sourceModeTag.textContent = this._t("sourceNative");
    } else {
      const xrOk = await probeWebXrDepthSupport();
      if (xrOk) {
        this.el.sourceModeTag.dataset.live = "true";
        this.el.sourceModeTag.textContent = this._t("sourceWebXr");
      } else {
        this.el.sourceModeTag.dataset.live = "false";
        this.el.sourceModeTag.textContent = this._t("sourceSim");
      }
    }

    // Start inside the task with a working, real reconstructed scan (Taste Skill & No-Slop principle)
    this._runInstantBootstrapScan();
  }

  /**
   * Produces a real TSDF -> Marching Tetrahedra initial capture immediately on load
   * so the user enters a live working metrology studio rather than an empty black void.
   */
  _runInstantBootstrapScan() {
    const preset = getPreset(this.presetId);
    const vol = new TsdfVolumeJS(this.presetId);
    const startMs = performance.now();
    let lastFrame = null;

    const steps = preset.orbitSteps;
    for (let r = 0; r < preset.elevationRings.length; r++) {
      const el = preset.elevationRings[r];
      for (let a = 0; a < steps; a++) {
        const az = (a / steps) * Math.PI * 2;
        const frame = captureCalibrationDepthFrame({
          objectId: this.subjectId,
          profileId: this.profileId,
          azimuthRad: az,
          elevationRad: el,
          width: preset.depthWidth,
          height: preset.depthHeight,
          seed: 500 + r * 31 + a
        });
        vol.integrate(frame);
        lastFrame = frame;
      }
    }

    const mesh = extractWatertightMesh(vol);
    const elapsed = Math.round(performance.now() - startMs);
    this.volume = vol;
    this.mesh = mesh;

    this.viewport.setCoverageSectors(vol.sectorHits);
    this.viewport.setPointCloud(vol.extractLivePointCloud());
    this.viewport.setMesh(mesh);
    this.viewport.setActiveScannerPose(null);
    if (lastFrame) {
      drawSensorDepthFeed(
        this.el.depthPipCanvas,
        lastFrame,
        this.profileId === "META_QUEST_3_STEREO_PASSTHROUGH"
      );
    }

    this._updateFinishedMetrics(vol, mesh, lastFrame, elapsed);
  }

  startScan() {
    if (this.scanTimer) clearInterval(this.scanTimer);

    // If running inside native Honor Magic 8 Pro / Quest 3 APK with camera hardware, trigger native capture too
    if (this.runtime.mode === "native-android" && window.NativeDepthBridge) {
      window.NativeDepthBridge.startHardwareScan();
    }

    const preset = getPreset(this.presetId);
    this.volume = new TsdfVolumeJS(this.presetId);
    this.mesh = null;
    this.isScanning = true;

    this.viewport.setMesh(null);
    this.viewport.setCoverageSectors(this.volume.sectorHits);
    this._setExportEnabled(false);
    this.el.scanActionLabel.textContent = this._t("actionStopScan");

    // Build progressive orbit queue so live depth integration visibly sweeps around the 3D object
    this.orbitQueue = [];
    for (let r = 0; r < preset.elevationRings.length; r++) {
      const el = preset.elevationRings[r];
      for (let a = 0; a < preset.orbitSteps; a++) {
        this.orbitQueue.push({
          az: (a / preset.orbitSteps) * Math.PI * 2,
          el,
          seed: 900 + r * 43 + a
        });
      }
    }
    this.orbitCursor = 0;
    const total = this.orbitQueue.length;
    const presetName = this.lang === "tr" ? preset.labelTr : preset.labelEn;
    const stepDelay = prefersReducedMotion() ? 16 : 42;

    this.scanTimer = setInterval(() => {
      if (!this.isScanning) return;
      // Integrate 2 orbit frames per tick for snappy visual progression
      let lastFrame = null;
      for (let b = 0; b < 2 && this.orbitCursor < total; b++) {
        const poseSpec = this.orbitQueue[this.orbitCursor++];
        const frame = captureCalibrationDepthFrame({
          objectId: this.subjectId,
          profileId: this.profileId,
          azimuthRad: poseSpec.az,
          elevationRad: poseSpec.el,
          width: preset.depthWidth,
          height: preset.depthHeight,
          seed: poseSpec.seed
        });
        this.volume.integrate(frame);
        lastFrame = frame;
      }

      if (lastFrame) {
        drawSensorDepthFeed(
          this.el.depthPipCanvas,
          lastFrame,
          this.profileId === "META_QUEST_3_STEREO_PASSTHROUGH"
        );
        this.viewport.setActiveScannerPose(lastFrame.cameraToWorld4x4);
        this.viewport.setCoverageSectors(this.volume.sectorHits);
        this.viewport.setPointCloud(this.volume.extractLivePointCloud());

        this.smoothMetrics.set({
          coverage: this.volume.coveragePercent(),
          distanceCm: lastFrame.medianDistanceMm / 10,
          frames: this.volume.integratedFrames
        });
        this._setStatus(this._t("statusScanning")(this.orbitCursor, total, presetName));
      }

      if (this.orbitCursor >= total) {
        this.finishScanNow();
      }
    }, stepDelay);
  }

  finishScanNow() {
    if (this.scanTimer) {
      clearInterval(this.scanTimer);
      this.scanTimer = null;
    }
    if (this.runtime.mode === "native-android" && window.NativeDepthBridge) {
      window.NativeDepthBridge.stopAndReconstruct();
    }

    this.isScanning = false;
    const preset = getPreset(this.presetId);
    const presetName = this.lang === "tr" ? preset.labelTr : preset.labelEn;
    this._setStatus(this._t("statusReconstructing")(presetName));

    const t0 = performance.now();
    const mesh = extractWatertightMesh(this.volume);
    const elapsed = Math.round(performance.now() - t0);
    this.mesh = mesh;

    this.viewport.setActiveScannerPose(null);
    this.viewport.setMesh(mesh);
    this.viewport.setPointCloud(this.volume.extractLivePointCloud());
    this.el.scanActionLabel.textContent = this._t("actionRescan");
    this._updateFinishedMetrics(this.volume, mesh, null, elapsed);
  }

  clearScan() {
    if (this.scanTimer) {
      clearInterval(this.scanTimer);
      this.scanTimer = null;
    }
    if (this.runtime.mode === "native-android" && window.NativeDepthBridge) {
      window.NativeDepthBridge.resetScan();
    }
    this.isScanning = false;
    this.mesh = null;
    this.volume = new TsdfVolumeJS(this.presetId);
    this.viewport.setMesh(null);
    this.viewport.setPointCloud(null);
    this.viewport.setActiveScannerPose(null);
    this.viewport.setCoverageSectors(this.volume.sectorHits);
    this._setExportEnabled(false);
    this.el.scanActionLabel.textContent = this._t("actionStartScan");
    this.el.hudDimensions.textContent = "0 × 0 × 0";
    this.smoothMetrics.set({ coverage: 0, triangles: 0, frames: 0 });
    this._setStatus(this._t("statusCleared"));
  }

  _updateFinishedMetrics(vol, mesh, lastFrame, elapsedMs) {
    const dims = mesh.dimensionsMm;
    const w = Math.round(dims.widthMm);
    const h = Math.round(dims.heightMm);
    const d = Math.round(dims.depthMm);

    this.el.hudDimensions.textContent = `${w} × ${h} × ${d}`;
    this.smoothMetrics.set({
      coverage: vol.coveragePercent(),
      triangles: mesh.triangleCount,
      distanceCm: lastFrame ? lastFrame.medianDistanceMm / 10 : getProfileDetails(this.profileId).orbitRadiusMeters * 100,
      frames: vol.integratedFrames
    });
    this._setExportEnabled(mesh.triangleCount > 0);
    this._setStatus(this._t("statusDone")(mesh.triangleCount, mesh.vertexCount, w, h, d, elapsedMs));
  }

  _setExportEnabled(enabled) {
    document.querySelectorAll(".export-btn").forEach((b) => { b.disabled = !enabled; });
    this.el.recordTurntableBtn.disabled = !enabled;
  }

  _handleExport(format) {
    if (!this.mesh || this.mesh.triangleCount === 0) return;
    const baseName = `kalip3d_${this.subjectId}_${this.presetId}`;
    let payload;
    let mime;
    if (format === "glb") {
      payload = exportMeshToGlb(this.mesh, baseName);
      mime = "model/gltf-binary";
    } else if (format === "ply") {
      payload = exportMeshToPly(this.mesh);
      mime = "application/octet-stream";
    } else if (format === "obj") {
      payload = exportMeshToObj(this.mesh, baseName);
      mime = "text/plain;charset=utf-8";
    } else if (format === "stl") {
      payload = exportMeshToBinaryStl(this.mesh);
      mime = "application/sla";
    } else {
      return;
    }

    const filename = `${baseName}.${format}`;
    const res = saveExportedArtifact(filename, payload, mime);
    const kb = Math.max(1, Math.round((res.bytes || 0) / 1024));
    this._setStatus(this._t("statusExported")(res.destination, kb));
  }

  _recordTurntableClip() {
    if (typeof MediaRecorder === "undefined" || typeof this.el.viewportCanvas.captureStream !== "function") {
      this._setStatus(this._t("statusVideoUnsupported"));
      return;
    }
    this._setStatus(this._t("statusRecording"));
    const prevAuto = this.viewport.autoTurntable;
    this.viewport.autoTurntable = true;
    const stream = this.el.viewportCanvas.captureStream(30);
    const chunks = [];
    const recorder = new MediaRecorder(stream, { mimeType: MediaRecorder.isTypeSupported("video/webm;codecs=vp9") ? "video/webm;codecs=vp9" : "video/webm" });
    recorder.ondataavailable = (e) => { if (e.data.size > 0) chunks.push(e.data); };
    recorder.onstop = () => {
      this.viewport.autoTurntable = prevAuto;
      const blob = new Blob(chunks, { type: "video/webm" });
      const url = URL.createObjectURL(blob);
      const a = document.createElement("a");
      a.href = url;
      a.download = `kalip3d_turntable_${this.subjectId}_${this.presetId}.webm`;
      a.click();
      setTimeout(() => URL.revokeObjectURL(url), 1500);
      this._setStatus(this._t("statusVideoDone"));
    };
    recorder.start();
    setTimeout(() => recorder.stop(), 3200);
  }

  _syncProfileUI() {
    const p = getProfileDetails(this.profileId);
    document.querySelectorAll(".device-tab").forEach((b) => {
      b.setAttribute("aria-pressed", String(b.dataset.profile === this.profileId));
    });
    this.el.sensorDescription.textContent = this.lang === "tr" ? p.sensorTitleTr : p.sensorTitleEn;
    this.el.specPipelineVal.textContent = this.lang === "tr" ? p.apiSummaryTr : p.apiSummaryEn;
    this.el.specRangeVal.textContent = `${Math.round(p.optimalRangeMinMm / 10)} – ${Math.round(p.optimalRangeMaxMm / 10)} cm`;
    this.el.pipSensorLabel.textContent = p.isXrHeadset ? "Quest Stereo" : "3D ToF IR";
  }

  _syncPresetUI() {
    const preset = getPreset(this.presetId);
    const idx = PRESET_ORDER.indexOf(preset.id);
    this.thumbSpring.to(Math.max(0, idx));

    document.querySelectorAll(".quality-option").forEach((b) => {
      b.setAttribute("aria-checked", String(b.dataset.preset === preset.id));
    });
    this.el.presetSummary.textContent = this.lang === "tr" ? preset.summaryTr : preset.summaryEn;
    this.el.specVoxelVal.textContent = `${preset.nativeVoxelMm.toFixed(1)} mm / ${preset.nativeGridRes}³`;
    this.el.specSmoothingVal.textContent = preset.bilateralPasses === 0
      ? (this.lang === "tr" ? "Doğrudan ham TSDF" : "Direct raw TSDF")
      : `${preset.bilateralPasses}× Bilateral + ${preset.taubinPasses}× Taubin`;
  }

  _updatePipIdleFrame() {
    const frame = captureCalibrationDepthFrame({
      objectId: this.subjectId,
      profileId: this.profileId,
      azimuthRad: 0.45,
      elevationRad: 0.18,
      width: 64,
      height: 48,
      seed: 77
    });
    drawSensorDepthFeed(
      this.el.depthPipCanvas,
      frame,
      this.profileId === "META_QUEST_3_STEREO_PASSTHROUGH"
    );
    this.smoothMetrics.set({ distanceCm: frame.medianDistanceMm / 10 });
  }

  _applyTranslations() {
    document.querySelectorAll("[data-i18n]").forEach((node) => {
      const key = node.dataset.i18n;
      const val = COPY[this.lang][key];
      if (typeof val === "string") node.textContent = val;
    });
    this._syncProfileUI();
    this._syncPresetUI();
    this.el.sourceModeTag.textContent = this.runtime.mode === "native-android"
      ? this._t("sourceNative")
      : this._t("sourceSim");
  }

  _setStatus(msg) {
    this.el.statusHost.textContent = msg;
  }

  _startTelemetryTicker() {
    const tick = () => {
      const cov = Math.round(this.smoothMetrics.coverage);
      const tris = Math.round(this.smoothMetrics.triangles);
      const distCm = this.smoothMetrics.distanceCm;
      const frames = Math.round(this.smoothMetrics.frames);

      this.el.hudCoverage.textContent = `${cov}%`;
      this.el.coveragePercentText.textContent = `${cov}%`;
      this.el.coverageProgress.setAttribute("aria-valuenow", String(cov));
      this.el.coverageFill.style.transform = `scaleX(${Math.max(0, Math.min(1, cov / 100))})`;
      this.el.hudTriangles.textContent = tris.toLocaleString(this.lang === "tr" ? "tr-TR" : "en-US");
      this.el.hudFrames.textContent = String(frames);
      this.el.pipDistance.textContent = `${distCm.toFixed(1)} cm`;

      requestAnimationFrame(tick);
    };
    requestAnimationFrame(tick);
  }
}

window.kalipApp = new KalipStudioApp();
