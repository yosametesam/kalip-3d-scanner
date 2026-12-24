/**
 * Kalıp 3D Interactive Studio Controller
 *
 * Strictly separates:
 *  - NATIVE ANDROID MODE (Honor Magic 8 Pro & Meta Quest 3 APK):
 *      ZERO mock/simulated data. Streams live hardware Camera2 video + depth heatmap +
 *      real 6DoF IMU/stereo TSDF point clouds + real reconstructed 3D meshes from Kotlin,
 *      exports directly to public Downloads/Kalip3D/ and Movies/Kalip3D/ (MediaStore),
 *      and encodes 360° turntable MP4 videos natively via Android MediaCodec + MediaMuxer.
 *  - BROWSER CALIBRATION LAB (Desktop Chrome without phone/Quest camera):
 *      Honestly labeled synthetic calibration lab for web preview and automated QA.
 */
import Ola from "./vendor/ola.js";
import { createSpringDriver, prefersReducedMotion } from "./motion-spring.js";
import { getPreset } from "./scan-presets.js";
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
  decodeNativeMeshBase64,
  decodeNativePointCloudBase64,
  detectRuntimeEnvironment,
  getProfileDetails,
  probeWebXrDepthSupport,
  saveExportedArtifact,
  saveRecordedVideoBlob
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
    shadeCamera: "Kamera",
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
    actionStopScan: "Taramayı bitir ve 3D oluştur",
    actionRescan: "Yeni tarama başlat",
    actionClear: "Temizle",
    coverageTitle: "360° derinlik kapsaması",
    headingCameraSelect: "Donanım kamerası seçimi",
    headingSubject: "Kalibrasyon nesnesi",
    subjectVessel: "Seramik vazo",
    subjectFlange: "Mekanik flanş",
    subjectBust: "Heykel büstü",
    headingSensor: "Aktif donanım sensörü",
    specRange: "Çalışma mesafesi",
    specVoxel: "Voksel / Izgara",
    specSmoothing: "Yüzey filtresi",
    headingExport: "3D model dışa aktar",
    exportLocationHint: "Modeller Downloads/Kalip3D, videolar Movies/Kalip3D klasörüne kaydedilir.",
    expGlb: "Blender, Quest, Web",
    expPly: "Renkli nokta ve ağ",
    expObj: "Evrensel 3D ağ",
    expStl: "3D baskı ve CAD",
    actionTurntableVideo: "360° döner video kaydet (MP4 / WebM)",
    actionShareExport: "Son dışa aktarımı paylaş",
    sourceSim: "Kalibrasyon Simülatörü",
    sourceNative: "Canlı Donanım Sensörü",
    sourceWebXr: "WebXR Derinlik Hazır",
    statusNativeReady: "Canlı kamera hazır. Taramayı başlatın ve kamerayı nesnenin etrafında yavaşça gezdirin.",
    statusNeedPerm: "Kamera izni gerekiyor. Lütfen donanım kamera iznini onaylayın.",
    statusScanning: (n, total, presetName) => `${presetName} tarama sürüyor: ${n}/${total} derinlik karesi TSDF hacmine birleştirildi.`,
    statusReconstructing: (presetName) => `${presetName} kalitede 3D yüzey ağı oluşturuluyor...`,
    statusDone: (tris, verts, w, h, d, ms) => `3D model oluşturuldu: ${tris.toLocaleString("tr-TR")} üçgen, ${verts.toLocaleString("tr-TR")} köşe (${w}×${h}×${d} mm, ${ms} ms).`,
    statusExported: (path, kb) => `Kaydedildi: ${path} (${kb} KB).`,
    statusExportErr: (err) => `Dışa aktarma başarısız: ${err}`,
    statusCleared: "Hacim temizlendi. Yeni tarama için hazır.",
    statusRecording: (pct) => `360° döner video işleniyor (%${pct})...`,
    statusVideoDone: (path, kb) => `360° video kaydedildi: ${path} (${kb} KB).`,
    statusVideoErr: (err) => `Video kaydı oluşturulamadı: ${err}`
  },
  en: {
    navScan: "Scan",
    navSensor: "Sensor",
    navExport: "Export",
    metricCoverage: "Coverage",
    metricTriangles: "Triangles",
    metricDimensions: "Size (mm)",
    metricFrames: "Depth Frames",
    shadeCamera: "Camera",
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
    actionStopScan: "Finish and build 3D",
    actionRescan: "Start new scan",
    actionClear: "Clear",
    coverageTitle: "360° depth coverage",
    headingCameraSelect: "Hardware camera selection",
    headingSubject: "Calibration subject",
    subjectVessel: "Ceramic vessel",
    subjectFlange: "Mechanical flange",
    subjectBust: "Sculptural bust",
    headingSensor: "Active hardware sensor",
    specRange: "Working range",
    specVoxel: "Voxel / Grid",
    specSmoothing: "Surface filter",
    headingExport: "Export 3D model",
    exportLocationHint: "Models save to Downloads/Kalip3D and videos to Movies/Kalip3D.",
    expGlb: "Blender, Quest, Web",
    expPly: "Colored mesh & cloud",
    expObj: "Universal 3D mesh",
    expStl: "3D printing & CAD",
    actionTurntableVideo: "Record 360° turntable video (MP4 / WebM)",
    actionShareExport: "Share last export",
    sourceSim: "Calibration Simulator",
    sourceNative: "Live Hardware Sensor",
    sourceWebXr: "WebXR Depth Ready",
    statusNativeReady: "Live camera active. Tap Start scan and move slowly around your object.",
    statusNeedPerm: "Camera permission required to start live 3D depth scanning.",
    statusScanning: (n, total, presetName) => `${presetName} scan active: ${n}/${total} depth frames fused into TSDF volume.`,
    statusReconstructing: (presetName) => `Extracting ${presetName} 3D surface mesh...`,
    statusDone: (tris, verts, w, h, d, ms) => `3D mesh ready: ${tris.toLocaleString("en-US")} triangles, ${verts.toLocaleString("en-US")} vertices (${w}×${h}×${d} mm, ${ms} ms).`,
    statusExported: (path, kb) => `Saved: ${path} (${kb} KB).`,
    statusExportErr: (err) => `Export failed: ${err}`,
    statusCleared: "Volume cleared. Ready for next capture.",
    statusRecording: (pct) => `Encoding 360° turntable video (${pct}%)...`,
    statusVideoDone: (path, kb) => `360° video saved: ${path} (${kb} KB).`,
    statusVideoErr: (err) => `Video recording failed: ${err}`
  }
};

const PRESET_ORDER = ["fast", "balanced", "ultra"];

class KalipStudioApp {
  constructor() {
    this.runtime = detectRuntimeEnvironment();
    this.isNativeAndroid = this.runtime.mode === "native-android";
    this.lang = "tr";
    this.profileId = this.runtime.profileId;
    this.presetId = "balanced";
    this.subjectId = "vessel";
    this.isScanning = false;
    this.isRecordingVideo = false;
    this.scanTimer = null;
    this.volume = null;
    this.mesh = null;
    this.orbitQueue = [];
    this.orbitCursor = 0;

    // Smooth realtime telemetry numbers powered by franciscop/ola
    this.smoothMetrics = Ola({
      coverage: 0,
      triangles: 0,
      distanceCm: 0.0,
      frames: 0
    }, prefersReducedMotion() ? 1 : 200);

    this.el = {
      cameraFeedCanvas: document.getElementById("cameraFeedCanvas"),
      viewportCanvas: document.getElementById("viewportCanvas"),
      depthPipCanvas: document.getElementById("depthPipCanvas"),
      cameraViewToggleBtn: document.getElementById("cameraViewToggleBtn"),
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
      deviceSwitcher: document.getElementById("deviceSwitcher"),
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
      shareExportBtn: document.getElementById("shareExportBtn"),
      inspectorPanel: document.getElementById("inspectorPanel"),
      sheetToggleBtn: document.getElementById("sheetToggleBtn"),
      calibrationSection: document.getElementById("calibrationSection"),
      nativeCameraSection: document.getElementById("nativeCameraSection"),
      nativeCameraList: document.getElementById("nativeCameraList")
    };

    this.camImg = new Image();
    this.depthImg = new Image();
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
    this._initializeRuntimeMode();
  }

  _t(key) {
    return COPY[this.lang][key];
  }

  _showCameraViewfinder(show) {
    if (!this.isNativeAndroid) {
      this.el.cameraFeedCanvas.hidden = true;
      this.el.viewportCanvas.dataset.overlay = "false";
      return;
    }
    this.el.cameraFeedCanvas.hidden = !show;
    this.el.viewportCanvas.dataset.overlay = show ? "true" : "false";
    this.el.cameraViewToggleBtn.setAttribute("aria-pressed", String(show));
  }

  _selectShadingTab(shade) {
    document.querySelectorAll(".shading-btn").forEach((b) => {
      b.setAttribute("aria-pressed", String(b.dataset.shade === shade));
    });
    if (shade === "camera") {
      this._showCameraViewfinder(true);
    } else {
      this._showCameraViewfinder(false);
      this.viewport.setMode(shade);
    }
  }

  _bindEvents() {
    document.querySelectorAll(".device-tab").forEach((btn) => {
      btn.addEventListener("click", () => {
        if (this.isNativeAndroid) return;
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

    document.querySelectorAll(".quality-option").forEach((btn) => {
      btn.addEventListener("click", () => {
        const nextId = btn.dataset.preset;
        if (!nextId) return;
        this.presetId = nextId;
        this._syncPresetUI();
        if (this.isNativeAndroid && window.NativeDepthBridge) {
          window.NativeDepthBridge.setQualityPreset(nextId);
        } else if (!this.isScanning) {
          this.startScan();
        }
      });
    });

    document.querySelectorAll(".shading-btn").forEach((btn) => {
      btn.addEventListener("click", () => {
        this._selectShadingTab(btn.dataset.shade);
      });
    });

    document.querySelectorAll(".subject-btn").forEach((btn) => {
      btn.addEventListener("click", () => {
        if (this.isNativeAndroid) return;
        document.querySelectorAll(".subject-btn").forEach((b) => b.setAttribute("aria-pressed", String(b === btn)));
        this.subjectId = btn.dataset.subject;
        if (!this.isScanning) this.startScan();
      });
    });

    document.querySelectorAll(".rail-btn").forEach((btn) => {
      btn.addEventListener("click", () => {
        document.querySelectorAll(".rail-btn").forEach((b) => b.setAttribute("aria-selected", String(b === btn)));
        const sec = this.el.inspectorPanel.querySelector(`[data-section="${btn.dataset.panel}"]`);
        sec?.scrollIntoView({ behavior: prefersReducedMotion() ? "auto" : "smooth", block: "start" });
      });
    });

    this.el.scanActionBtn.addEventListener("click", () => {
      if (this.isScanning) {
        this.finishScanNow();
      } else {
        this.startScan();
      }
    });

    this.el.clearScanBtn.addEventListener("click", () => this.clearScan());

    this.el.turntableBtn.addEventListener("click", () => {
      this.viewport.autoTurntable = !this.viewport.autoTurntable;
      this.el.turntableBtn.setAttribute("aria-pressed", String(this.viewport.autoTurntable));
    });
    this.el.caliperBtn.addEventListener("click", () => {
      this.viewport.showCaliper = !this.viewport.showCaliper;
      this.el.caliperBtn.setAttribute("aria-pressed", String(this.viewport.showCaliper));
    });
    this.el.resetViewBtn.addEventListener("click", () => this.viewport.resetCamera());

    document.querySelectorAll(".export-btn").forEach((btn) => {
      btn.addEventListener("click", () => this._handleExport(btn.dataset.export));
    });

    this.el.recordTurntableBtn.addEventListener("click", () => this._recordTurntableClip());

    this.el.shareExportBtn.addEventListener("click", () => {
      if (window.NativeDepthBridge && typeof window.NativeDepthBridge.shareLastExport === "function") {
        window.NativeDepthBridge.shareLastExport();
      }
    });

    this.el.langToggleBtn.addEventListener("click", () => {
      this.lang = this.lang === "tr" ? "en" : "tr";
      document.documentElement.lang = this.lang;
      this.el.langToggleBtn.textContent = this.lang === "tr" ? "EN" : "TR";
      this._applyTranslations();
    });

    this.el.themeToggleBtn.addEventListener("click", () => {
      const next = document.documentElement.dataset.mode === "light" ? "dark" : "light";
      document.documentElement.dataset.mode = next;
      this.viewport.setLightTheme(next === "light");
      try { localStorage.setItem("kalip3d_theme", next); } catch {}
      if (window.NativeDepthBridge && typeof window.NativeDepthBridge.setSystemBarTheme === "function") {
        window.NativeDepthBridge.setSystemBarTheme(next === "light");
      }
    });

    this.el.sheetToggleBtn.addEventListener("click", () => {
      const collapsed = this.el.inspectorPanel.dataset.collapsed === "true";
      this.el.inspectorPanel.dataset.collapsed = String(!collapsed);
      this.el.sheetToggleBtn.setAttribute("aria-expanded", String(collapsed));
    });
  }

  _bindNativeHooks() {
    window.onNativeTelemetry = (t) => {
      if (!t) return;
      this.isScanning = t.state === "SCANNING";
      this.el.scanActionLabel.textContent = this.isScanning
        ? this._t("actionStopScan")
        : (t.triangleCount > 0 ? this._t("actionRescan") : this._t("actionStartScan"));

      this.smoothMetrics.set({
        coverage: t.coveragePercent || 0,
        triangles: t.triangleCount || 0,
        distanceCm: (t.medianDistanceMm || 0) / 10,
        frames: t.integratedFrames || 0
      });

      if (t.widthMm && t.heightMm && t.depthMm) {
        this.el.hudDimensions.textContent = `${Math.round(t.widthMm)} × ${Math.round(t.heightMm)} × ${Math.round(t.depthMm)}`;
      }
      if (t.statusMessage) this._setStatus(t.statusMessage);
    };

    window.onNativeCameraFrame = (rgbB64, depthB64, medianMm, w, h) => {
      if (rgbB64 && this.el.cameraFeedCanvas) {
        const ctx = this.el.cameraFeedCanvas.getContext("2d");
        this.camImg.onload = () => {
          if (this.el.cameraFeedCanvas.width !== w || this.el.cameraFeedCanvas.height !== h) {
            this.el.cameraFeedCanvas.width = w;
            this.el.cameraFeedCanvas.height = h;
          }
          ctx.drawImage(this.camImg, 0, 0, w, h);
        };
        this.camImg.src = "data:image/jpeg;base64," + rgbB64;
      }

      if (this.el.depthPipCanvas) {
        const pCtx = this.el.depthPipCanvas.getContext("2d");
        const srcB64 = depthB64 || rgbB64;
        if (srcB64) {
          this.depthImg.onload = () => {
            if (this.el.depthPipCanvas.width !== w || this.el.depthPipCanvas.height !== h) {
              this.el.depthPipCanvas.width = w;
              this.el.depthPipCanvas.height = h;
            }
            pCtx.drawImage(this.depthImg, 0, 0, w, h);
          };
          this.depthImg.src = "data:image/jpeg;base64," + srcB64;
        }
      }
      if (medianMm > 0) {
        this.smoothMetrics.set({ distanceCm: medianMm / 10 });
      }
    };

    window.onNativePointCloudReady = () => {
      if (!window.NativeDepthBridge) return;
      try {
        const b64 = window.NativeDepthBridge.getLivePointCloudBase64();
        const cloud = decodeNativePointCloudBase64(b64);
        if (cloud) {
          this.viewport.setPointCloud(cloud);
        }
      } catch (e) {
        console.error("Point cloud decode error:", e);
      }
    };

    window.onNativeMeshReady = () => {
      if (!window.NativeDepthBridge) return;
      try {
        const b64 = window.NativeDepthBridge.getReconstructedMeshBase64();
        const mesh = decodeNativeMeshBase64(b64);
        if (mesh && mesh.triangleCount > 0) {
          this.mesh = mesh;
          this.viewport.setMesh(mesh);
          this._setExportEnabled(true);
          // Switch cleanly from camera viewfinder to the newly reconstructed 3D mesh!
          this._selectShadingTab("mesh");
          const d = mesh.dimensionsMm;
          this.el.hudDimensions.textContent = `${Math.round(d.widthMm)} × ${Math.round(d.heightMm)} × ${Math.round(d.depthMm)}`;
          this.smoothMetrics.set({ triangles: mesh.triangleCount });
        }
      } catch (e) {
        console.error("Mesh decode error:", e);
      }
    };

    window.onNativePermissionResult = (granted) => {
      if (!granted) {
        this._setStatus(this._t("statusNeedPerm"));
      } else {
        this._setStatus(this._t("statusNativeReady"));
      }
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

  _populateNativeCameraButtons() {
    const info = this.runtime.nativeInfo;
    if (!info || !Array.isArray(info.cameras) || info.cameras.length === 0) return;
    this.el.nativeCameraSection.hidden = false;
    this.el.nativeCameraList.innerHTML = "";

    const activeId = info.activeCameraId;
    info.cameras.forEach((cam) => {
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "camera-chip";
      const side = cam.facing === "front" ? "Ön" : (cam.facing === "back" ? "Arka" : "Harici");
      const tags = [];
      if (cam.depth16) tags.push("DEPTH16");
      if (cam.irMono) tags.push("IR");
      if (cam.metaPassthrough) tags.push("Passthrough");
      if (tags.length === 0) tags.push("RGB");
      btn.textContent = `${side} #${cam.id} (${tags.join("+")})`;
      btn.setAttribute("aria-pressed", String(cam.id === activeId));
      btn.addEventListener("click", () => {
        if (window.NativeDepthBridge && window.NativeDepthBridge.selectCamera(cam.id)) {
          this.el.nativeCameraList.querySelectorAll(".camera-chip").forEach((c) => c.setAttribute("aria-pressed", String(c === btn)));
          this._selectShadingTab("camera");
        }
      });
      this.el.nativeCameraList.appendChild(btn);
    });
  }

  async _initializeRuntimeMode() {
    if (this.isNativeAndroid) {
      // ZERO MOCK DATA ON ANDROID: live hardware camera mode only!
      this.el.sourceModeTag.dataset.live = "true";
      this.el.sourceModeTag.textContent = this._t("sourceNative");
      this.el.calibrationSection.hidden = true;
      this.el.cameraViewToggleBtn.hidden = false;
      this._populateNativeCameraButtons();
      this._selectShadingTab("camera");
      this._setExportEnabled(false);
      this._setStatus(this.runtime.nativeInfo?.diagnosticSummaryTr || this._t("statusNativeReady"));
      // Sync initial Android system bar colors
      if (window.NativeDepthBridge && typeof window.NativeDepthBridge.setSystemBarTheme === "function") {
        window.NativeDepthBridge.setSystemBarTheme(document.documentElement.dataset.mode === "light");
      }
      return;
    }

    // Desktop / Web Browser Preview Mode (no physical Android camera attached)
    const xrOk = await probeWebXrDepthSupport();
    this.el.sourceModeTag.dataset.live = String(xrOk);
    this.el.sourceModeTag.textContent = xrOk ? this._t("sourceWebXr") : this._t("sourceSim");
    this.el.calibrationSection.hidden = false;
    this.el.nativeCameraSection.hidden = true;
    this.el.cameraViewToggleBtn.hidden = true;
    this._runBrowserCalibrationBootstrap();
  }

  /** Browser-only calibration preview (never executed inside the Android APK). */
  _runBrowserCalibrationBootstrap() {
    const preset = getPreset(this.presetId);
    const vol = new TsdfVolumeJS(this.presetId);
    const startMs = performance.now();
    let lastFrame = null;
    for (let r = 0; r < preset.elevationRings.length; r++) {
      const el = preset.elevationRings[r];
      for (let a = 0; a < preset.orbitSteps; a++) {
        const frame = captureCalibrationDepthFrame({
          objectId: this.subjectId,
          profileId: this.profileId,
          azimuthRad: (a / preset.orbitSteps) * Math.PI * 2,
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
      drawSensorDepthFeed(this.el.depthPipCanvas, lastFrame, this.profileId === "META_QUEST_3_STEREO_PASSTHROUGH");
    }
    this._updateBrowserFinishedMetrics(vol, mesh, lastFrame, elapsed);
  }

  startScan() {
    if (this.isNativeAndroid) {
      this.mesh = null;
      this.viewport.setMesh(null);
      this.viewport.setPointCloud(null);
      this._setExportEnabled(false);
      this.el.shareExportBtn.hidden = true;
      this._selectShadingTab("camera");
      const ok = window.NativeDepthBridge.startHardwareScan();
      if (!ok) {
        window.NativeDepthBridge.requestCameraPermissions();
        this._setStatus(this._t("statusNeedPerm"));
      }
      return;
    }

    // Browser calibration lab scan
    if (this.scanTimer) clearInterval(this.scanTimer);
    const preset = getPreset(this.presetId);
    this.volume = new TsdfVolumeJS(this.presetId);
    this.mesh = null;
    this.isScanning = true;
    this.viewport.setMesh(null);
    this.viewport.setCoverageSectors(this.volume.sectorHits);
    this._setExportEnabled(false);
    this.el.scanActionLabel.textContent = this._t("actionStopScan");

    this.orbitQueue = [];
    for (let r = 0; r < preset.elevationRings.length; r++) {
      const el = preset.elevationRings[r];
      for (let a = 0; a < preset.orbitSteps; a++) {
        this.orbitQueue.push({ az: (a / preset.orbitSteps) * Math.PI * 2, el, seed: 900 + r * 43 + a });
      }
    }
    this.orbitCursor = 0;
    const total = this.orbitQueue.length;
    const presetName = this.lang === "tr" ? preset.labelTr : preset.labelEn;
    const stepDelay = prefersReducedMotion() ? 16 : 42;

    this.scanTimer = setInterval(() => {
      if (!this.isScanning) return;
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
        drawSensorDepthFeed(this.el.depthPipCanvas, lastFrame, this.profileId === "META_QUEST_3_STEREO_PASSTHROUGH");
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
      if (this.orbitCursor >= total) this.finishScanNow();
    }, stepDelay);
  }

  finishScanNow() {
    if (this.isNativeAndroid) {
      window.NativeDepthBridge.stopAndReconstruct();
      return;
    }
    if (this.scanTimer) {
      clearInterval(this.scanTimer);
      this.scanTimer = null;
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
    this._updateBrowserFinishedMetrics(this.volume, mesh, null, elapsed);
  }

  clearScan() {
    if (this.scanTimer) {
      clearInterval(this.scanTimer);
      this.scanTimer = null;
    }
    if (this.isNativeAndroid) {
      window.NativeDepthBridge.resetScan();
      this.mesh = null;
      this.viewport.setMesh(null);
      this.viewport.setPointCloud(null);
      this._setExportEnabled(false);
      this.el.shareExportBtn.hidden = true;
      this.el.hudDimensions.textContent = "0 × 0 × 0";
      this._selectShadingTab("camera");
      return;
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

  _updateBrowserFinishedMetrics(vol, mesh, lastFrame, elapsedMs) {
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
    this.el.recordTurntableBtn.disabled = !enabled || this.isRecordingVideo;
  }

  _handleExport(format) {
    if (this.isNativeAndroid && window.NativeDepthBridge && typeof window.NativeDepthBridge.exportNativeMesh === "function") {
      try {
        const res = JSON.parse(window.NativeDepthBridge.exportNativeMesh(format));
        if (res.ok) {
          const kb = Math.max(1, Math.round((res.bytes || 0) / 1024));
          this._setStatus(this._t("statusExported")(res.path, kb));
          this.el.shareExportBtn.hidden = false;
        } else {
          this._setStatus(this._t("statusExportErr")(res.error || "Bilinmeyen hata"));
        }
      } catch (e) {
        this._setStatus(this._t("statusExportErr")(String(e)));
      }
      return;
    }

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
      mime = "model/stl";
    } else {
      return;
    }

    const res = saveExportedArtifact(`${baseName}.${format}`, payload, mime);
    if (res.ok) {
      const kb = Math.max(1, Math.round((res.bytes || 0) / 1024));
      this._setStatus(this._t("statusExported")(res.destination, kb));
    } else {
      this._setStatus(this._t("statusExportErr")(res.error || "Hata"));
    }
  }

  async _recordTurntableClip() {
    if (this.isRecordingVideo || !this.mesh || this.mesh.triangleCount === 0) return;
    this.isRecordingVideo = true;
    this.el.recordTurntableBtn.disabled = true;

    // Ensure 3D WebGL viewport is visible while capturing turntable frames
    if (this.isNativeAndroid) {
      this._selectShadingTab("mesh");
    }

    try {
      // Path A (Android Native): Hardware MediaCodec H.264 MP4 encoder -> public Movies/Kalip3D/!
      if (this.isNativeAndroid && window.NativeDepthBridge && typeof window.NativeDepthBridge.startNativeVideo === "function") {
        const w = 640, h = 480, fps = 24, totalFrames = 60;
        const started = window.NativeDepthBridge.startNativeVideo(w, h, fps);
        if (!started) {
          throw new Error("Android H.264 kodlayıcı başlatılamadı");
        }
        const origYaw = this.viewport.camTarget.yaw;
        for (let f = 0; f < totalFrames; f++) {
          const angle = origYaw + (f / totalFrames) * Math.PI * 2;
          this.viewport.camTarget.yaw = angle;
          this.viewport.camSmooth.set({ yaw: angle }, 1);
          this.viewport.render();
          const dataUrl = this.el.viewportCanvas.toDataURL("image/jpeg", 0.88);
          const b64 = dataUrl.split(",")[1] || "";
          window.NativeDepthBridge.pushNativeVideoFrame(b64);
          if (f % 6 === 0) {
            this._setStatus(this._t("statusRecording")(Math.round(((f + 1) / totalFrames) * 100)));
            await new Promise((r) => setTimeout(r, 8));
          }
        }
        this.viewport.camTarget.yaw = origYaw;
        this.viewport.camSmooth.set({ yaw: origYaw }, 120);
        const filename = `kalip3d_turntable_${this.presetId}_${Date.now()}.mp4`;
        const res = JSON.parse(window.NativeDepthBridge.finishNativeVideo(filename));
        if (res.ok) {
          const kb = Math.max(1, Math.round((res.bytes || 0) / 1024));
          this._setStatus(this._t("statusVideoDone")(res.path, kb));
          this.el.shareExportBtn.hidden = false;
        } else {
          throw new Error(res.error || "MP4 kaydedilemedi");
        }
        return;
      }

      // Path B (Desktop / Modern Browser): MediaRecorder WebM capture -> download / MediaStore
      if (typeof MediaRecorder === "undefined" || typeof this.el.viewportCanvas.captureStream !== "function") {
        throw new Error("MediaRecorder desteklenmiyor");
      }
      this._setStatus(this._t("statusRecording")(10));
      const prevAuto = this.viewport.autoTurntable;
      this.viewport.autoTurntable = true;
      const stream = this.el.viewportCanvas.captureStream(30);
      const mimeType = MediaRecorder.isTypeSupported("video/webm;codecs=vp9")
        ? "video/webm;codecs=vp9"
        : (MediaRecorder.isTypeSupported("video/webm;codecs=vp8") ? "video/webm;codecs=vp8" : "video/webm");
      const chunks = [];
      const recorder = new MediaRecorder(stream, { mimeType });
      const finished = new Promise((resolve, reject) => {
        recorder.ondataavailable = (e) => { if (e.data && e.data.size > 0) chunks.push(e.data); };
        recorder.onerror = (e) => reject(e.error || new Error("Recorder error"));
        recorder.onstop = () => resolve(new Blob(chunks, { type: "video/webm" }));
      });
      recorder.start(250);
      await new Promise((r) => setTimeout(r, 2600));
      recorder.stop();
      const blob = await finished;
      this.viewport.autoTurntable = prevAuto;
      if (blob.size === 0) throw new Error("Boş video akışı");
      const filename = `kalip3d_turntable_${this.subjectId}_${this.presetId}.webm`;
      const saved = await saveRecordedVideoBlob(filename, blob, "video/webm");
      if (!saved.ok) throw new Error(saved.error || "Video kaydedilemedi");
      const kb = Math.max(1, Math.round((saved.bytes || blob.size) / 1024));
      this._setStatus(this._t("statusVideoDone")(saved.destination, kb));
    } catch (e) {
      this._setStatus(this._t("statusVideoErr")(e.message || String(e)));
    } finally {
      this.isRecordingVideo = false;
      this.el.recordTurntableBtn.disabled = !(this.mesh && this.mesh.triangleCount > 0);
    }
  }

  _syncProfileUI() {
    const p = getProfileDetails(this.profileId);
    document.querySelectorAll(".device-tab").forEach((b) => {
      b.setAttribute("aria-pressed", String(b.dataset.profile === this.profileId));
    });
    if (this.isNativeAndroid && this.runtime.nativeInfo) {
      const info = this.runtime.nativeInfo;
      this.el.sensorDescription.textContent = this.lang === "tr" ? info.primarySensorTr : info.primarySensorEn;
      this.el.specPipelineVal.textContent = info.supportsRawDepth16
        ? "Camera2 DEPTH16 + RGB + IMU 6DoF"
        : (info.supportsQuestStereoPassthrough
            ? "Horizon OS Stereo Passthrough + XR Depth"
            : "Camera2 Canlı Akış + 6DoF IMU Çoklu Açı Derinlik");
    } else {
      this.el.sensorDescription.textContent = this.lang === "tr" ? p.sensorTitleTr : p.sensorTitleEn;
      this.el.specPipelineVal.textContent = this.lang === "tr" ? p.apiSummaryTr : p.apiSummaryEn;
    }
    this.el.specRangeVal.textContent = `${Math.round(p.optimalRangeMinMm / 10)} – ${Math.round(p.optimalRangeMaxMm / 10)} cm`;
    this.el.pipSensorLabel.textContent = p.isXrHeadset ? "Quest Stereo" : "3D ToF / Cam";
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
    if (this.isNativeAndroid) return;
    const frame = captureCalibrationDepthFrame({
      objectId: this.subjectId,
      profileId: this.profileId,
      azimuthRad: 0.45,
      elevationRad: 0.18,
      width: 64,
      height: 48,
      seed: 77
    });
    drawSensorDepthFeed(this.el.depthPipCanvas, frame, this.profileId === "META_QUEST_3_STEREO_PASSTHROUGH");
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
    this.el.sourceModeTag.textContent = this.isNativeAndroid ? this._t("sourceNative") : this._t("sourceSim");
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
