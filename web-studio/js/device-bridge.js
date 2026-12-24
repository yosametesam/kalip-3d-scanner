/**
 * Unified device hardware abstraction bridging:
 *  1) Native Android APK (window.NativeDepthBridge -> Honor Magic 8 Pro Front 3D ToF / Meta Quest 3 Camera2 PCA)
 *  2) Meta Quest Browser WebXR Depth Sensing (navigator.xr immersive-ar + depth-sensing)
 *  3) Standalone Calibration Lab (strictly for headless/desktop browser preview without hardware cameras)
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
    profileId: "HONOR_MAGIC_8_PRO_FRONT_TOF",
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

function bytesToBase64(bytes) {
  let binary = "";
  const chunk = 0x8000;
  for (let i = 0; i < bytes.length; i += chunk) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunk));
  }
  return btoa(binary);
}

export function decodeBase64ToBytes(b64) {
  const bin = atob(b64);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

/**
 * Decodes binary mesh emitted by Kotlin ScanSessionController.encodeReconstructedMeshBase64().
 */
export function decodeNativeMeshBase64(b64) {
  if (!b64) return null;
  const bytes = decodeBase64ToBytes(b64);
  if (bytes.byteLength < 32) return null;
  const dv = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const vCount = dv.getUint32(0, true);
  const iCount = dv.getUint32(4, true);
  const minX = dv.getFloat32(8, true);
  const minY = dv.getFloat32(12, true);
  const minZ = dv.getFloat32(16, true);
  const maxX = dv.getFloat32(20, true);
  const maxY = dv.getFloat32(24, true);
  const maxZ = dv.getFloat32(28, true);

  let off = 32;
  const vBytes = vCount * 3 * 4;
  const positions = new Float32Array(bytes.buffer.slice(bytes.byteOffset + off, bytes.byteOffset + off + vBytes));
  off += vBytes;
  const normals = new Float32Array(bytes.buffer.slice(bytes.byteOffset + off, bytes.byteOffset + off + vBytes));
  off += vBytes;
  const colors = new Float32Array(bytes.buffer.slice(bytes.byteOffset + off, bytes.byteOffset + off + vBytes));
  off += vBytes;
  const indices = new Uint32Array(bytes.buffer.slice(bytes.byteOffset + off, bytes.byteOffset + off + iCount * 4));

  return {
    positions,
    normals,
    colors,
    indices,
    vertexCount: vCount,
    triangleCount: Math.floor(iCount / 3),
    dimensionsMm: {
      widthMm: (maxX - minX) * 1000,
      heightMm: (maxY - minY) * 1000,
      depthMm: (maxZ - minZ) * 1000,
      min: [minX, minY, minZ],
      max: [maxX, maxY, maxZ]
    }
  };
}

/**
 * Decodes packed [x,y,z,r,g,b] Float32 point cloud emitted by Kotlin ScanSessionController.
 */
export function decodeNativePointCloudBase64(b64) {
  if (!b64) return null;
  const bytes = decodeBase64ToBytes(b64);
  const floats = new Float32Array(bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength));
  const count = Math.floor(floats.length / 6);
  if (count === 0) return null;
  const positions = new Float32Array(count * 3);
  const colors = new Float32Array(count * 3);
  for (let i = 0; i < count; i++) {
    const s = i * 6;
    const d = i * 3;
    positions[d] = floats[s];
    positions[d + 1] = floats[s + 1];
    positions[d + 2] = floats[s + 2];
    colors[d] = floats[s + 3];
    colors[d + 1] = floats[s + 4];
    colors[d + 2] = floats[s + 5];
  }
  return { positions, colors };
}

export function saveExportedArtifact(filename, dataOrString, mimeType) {
  const isBytes = dataOrString instanceof Uint8Array;
  if (typeof window !== "undefined" && window.NativeDepthBridge && typeof window.NativeDepthBridge.saveExportBase64 === "function") {
    try {
      const bytes = isBytes ? dataOrString : new TextEncoder().encode(dataOrString);
      const res = JSON.parse(window.NativeDepthBridge.saveExportBase64(filename, bytesToBase64(bytes), mimeType));
      return { ok: Boolean(res.ok), destination: res.path || filename, bytes: res.bytes || bytes.length, error: res.error || "" };
    } catch (e) {
      return { ok: false, destination: "", bytes: 0, error: String(e) };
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

export async function saveRecordedVideoBlob(filename, blob, mimeType) {
  if (typeof window !== "undefined" && window.NativeDepthBridge && typeof window.NativeDepthBridge.saveVideoBase64 === "function") {
    const ab = await blob.arrayBuffer();
    const res = JSON.parse(window.NativeDepthBridge.saveVideoBase64(filename, bytesToBase64(new Uint8Array(ab)), mimeType));
    return { ok: Boolean(res.ok), destination: res.path || filename, bytes: res.bytes || ab.byteLength, error: res.error || "" };
  }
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
