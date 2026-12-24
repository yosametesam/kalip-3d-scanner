/**
 * Unified device hardware abstraction bridging:
 *  1) Native Android APK (window.NativeDepthBridge -> Honor Magic 8 Pro Front 3D ToF / Meta Quest 3 Camera2 PCA)
 *  2) Meta Quest Browser WebXR Depth Sensing (navigator.xr immersive-ar + depth-sensing)
 *  3) Standalone Calibration Lab (honestly labeled hardware-free sensor simulation)
 */
import { DEVICE_PROFILES } from "./scan-presets.js";

export function detectRuntimeEnvironment() {
  const hasNativeBridge = typeof window !== "undefined" && typeof window.NativeDepthBridge !== "undefined";
  if (hasNativeBridge) {
    try {
      const nativeInfo = JSON.parse(window.NativeDepthBridge.getDeviceProfileJson());
      return {
        mode: "native-android",
        isLiveHardwareCapable: true,
        profileId: nativeInfo.profileId || "HONOR_MAGIC_8_PRO_FRONT_TOF",
        nativeInfo
      };
    } catch {
      // Fall through cleanly if bridge JSON fails
    }
  }

  const ua = typeof navigator !== "undefined" ? (navigator.userAgent || "") : "";
  const isQuestBrowser = /OculusBrowser|Quest 3/i.test(ua);
  const isHonorUa = /HONOR|BKQ-|BVL-|Magic8/i.test(ua);
  const hasWebXr = typeof navigator !== "undefined" && "xr" in navigator;

  if (isQuestBrowser) {
    return {
      mode: hasWebXr ? "webxr-quest" : "calibration-lab",
      isLiveHardwareCapable: hasWebXr,
      profileId: "META_QUEST_3_STEREO_PASSTHROUGH",
      nativeInfo: null
    };
  }

  return {
    mode: "calibration-lab",
    isLiveHardwareCapable: false,
    profileId: isHonorUa ? "HONOR_MAGIC_8_PRO_FRONT_TOF" : "HONOR_MAGIC_8_PRO_FRONT_TOF",
    nativeInfo: null
  };
}

export async function probeWebXrDepthSupport() {
  if (typeof navigator === "undefined" || !navigator.xr || typeof navigator.xr.isSessionSupported !== "function") {
    return false;
  }
  try {
    return await navigator.xr.isSessionSupported("immersive-ar");
  } catch {
    return false;
  }
}

export function saveExportedArtifact(filename, dataOrString, mimeType) {
  const isBytes = dataOrString instanceof Uint8Array;
  // Prefer native Android file storage when inside the APK
  if (typeof window !== "undefined" && window.NativeDepthBridge && typeof window.NativeDepthBridge.saveExportBase64 === "function") {
    try {
      const bytes = isBytes ? dataOrString : new TextEncoder().encode(dataOrString);
      let binary = "";
      const chunk = 0x8000;
      for (let i = 0; i < bytes.length; i += chunk) {
        binary += String.fromCharCode(...bytes.subarray(i, i + chunk));
      }
      const res = JSON.parse(window.NativeDepthBridge.saveExportBase64(filename, btoa(binary)));
      if (res.ok) return { ok: true, destination: res.path, bytes: res.bytes };
    } catch {
      // Fall back to standard browser blob download
    }
  }

  const blob = new Blob([dataOrString], { type: mimeType });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1500);
  return { ok: true, destination: filename, bytes: blob.size };
}

export function getProfileDetails(profileId) {
  return DEVICE_PROFILES[profileId] || DEVICE_PROFILES.HONOR_MAGIC_8_PRO_FRONT_TOF;
}
