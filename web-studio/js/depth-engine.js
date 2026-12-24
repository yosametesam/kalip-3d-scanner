/**
 * Pure JavaScript / Float32Array volumetric 3D reconstruction engine with full mathematical parity
 * to the Android Kotlin engine (TsdfVolume + MarchingTetrahedraExtractor + MeshPostProcessor):
 *  - Analytic SDF depth sensor rig (Ceramic Vessel, Mechanical Flange, Sculptural Bust)
 *  - Bilateral edge-preserving depth denoising
 *  - Volumetric TSDF fusion with RGB albedo integration and 36-sector 360° coverage ring
 *  - Watertight Kuhn 6-tetrahedra Marching Tetrahedra isosurface extraction
 *  - Shrinkage-free Taubin smoothing & metric bounding box caliper measurement (mm)
 */
import { DEVICE_PROFILES, getPreset } from "./scan-presets.js";

export const CALIBRATION_OBJECTS = Object.freeze([
  { id: "vessel", labelTr: "Seramik Vazo", labelEn: "Ceramic Vessel" },
  { id: "flange", labelTr: "Mekanik Flanş", labelEn: "Mechanical Flange" },
  { id: "bust", labelTr: "Heykel Büstü", labelEn: "Sculptural Bust" }
]);

function clamp(v, lo, hi) {
  return v < lo ? lo : (v > hi ? hi : v);
}

function smin(a, b, k) {
  const h = clamp(0.5 + 0.5 * (b - a) / k, 0.0, 1.0);
  return b * (1 - h) + a * h - k * h * (1 - h);
}

/** Exact metric Signed Distance Field (meters) for each reference object. */
export function evaluateObjectSdf(objectId, x, y, z) {
  if (objectId === "flange") {
    const r = Math.hypot(x, z);
    const angle = Math.atan2(z, x);
    const rib = 0.0045 * Math.cos(angle * 6);
    const baseDisk = Math.max(r - (0.088 + rib), Math.abs(y + 0.036) - 0.022);
    const upperBoss = Math.max(r - 0.046, Math.abs(y - 0.022) - 0.050);
    const topRing = Math.max(r - 0.058, Math.abs(y - 0.062) - 0.011);
    const boreHole = 0.019 - r;
    return Math.max(Math.min(baseDisk, Math.min(upperBoss, topRing)), boreHole);
  }

  if (objectId === "bust") {
    // Classic geometric sculptural head + neck + plinth (ideal for Honor Magic 8 Pro front 3D ToF demo)
    const headX = x / 0.056;
    const headY = (y - 0.030) / 0.072;
    const headZ = z / 0.064;
    const cranium = (Math.hypot(headX, headY, headZ) - 1.0) * 0.058;
    // Subtle brow & nose bridge relief facing -Z
    const nose = Math.hypot(x / 0.012, (y - 0.024) / 0.024, (z + 0.056) / 0.018) * 0.014 - 0.014;
    const neck = Math.max(Math.hypot(x, z) - 0.030, Math.abs(y + 0.038) - 0.036);
    const plinth = Math.max(Math.max(Math.abs(x) - 0.064, Math.abs(z) - 0.054), Math.abs(y + 0.078) - 0.018);
    return Math.min(smin(smin(cranium, nose, 0.012), neck, 0.014), plinth);
  }

  // Default: Ceramic Vessel (flared glazed stoneware vase, ~19 cm tall)
  const halfH = 0.094;
  const ny = clamp(y / halfH, -1, 1);
  const targetR =
    0.050 +
    0.023 * Math.sin((ny + 0.32) * 2.55) -
    0.013 * Math.cos(ny * 3.15) +
    0.0038 * Math.sin(ny * 15.0);
  const radial = Math.hypot(x, z) - targetR;
  const vertical = Math.abs(y) - halfH;
  const outside = Math.hypot(Math.max(radial, 0), Math.max(vertical, 0));
  const inside = Math.min(Math.max(radial, vertical), 0);
  return outside + inside;
}

function surfaceAlbedoRgb(objectId, x, y, z) {
  if (objectId === "flange") {
    const machined = y > -0.012 ? 196 : 154;
    const flute = Math.floor(Math.cos(Math.atan2(z, x) * 6) * 8);
    return [
      clamp(machined + flute, 0, 255),
      clamp(machined + 5 + flute, 0, 255),
      clamp(machined + 12 + flute, 0, 255)
    ];
  }
  if (objectId === "bust") {
    // Matte limestone / warm plaster sculpture
    if (y < -0.06) return [124, 129, 136];
    const t = clamp((y + 0.06) / 0.17, 0, 1);
    return [
      Math.round(212 + t * 18),
      Math.round(202 + t * 16),
      Math.round(188 + t * 14)
    ];
  }
  // Glazed stoneware ceramic vessel (terracotta-sandstone with subtle wheel ridges)
  const t = clamp((y + 0.094) / 0.188, 0, 1);
  const band = Math.sin(y * 120) * 6;
  return [
    clamp(Math.round(174 + t * 52 + band), 0, 255),
    clamp(Math.round(132 + t * 54 + band * 0.8), 0, 255),
    clamp(Math.round(104 + t * 48 + band * 0.6), 0, 255)
  ];
}

export function lookAtCameraToWorld(eyeX, eyeY, eyeZ, targetX, targetY, targetZ) {
  let fx = targetX - eyeX;
  let fy = targetY - eyeY;
  let fz = targetZ - eyeZ;
  const fLen = Math.hypot(fx, fy, fz) || 1;
  fx /= fLen; fy /= fLen; fz /= fLen;

  let rx = fz;
  let ry = 0;
  let rz = -fx;
  const rLen = Math.hypot(rx, ry, rz);
  if (rLen < 1e-5) {
    rx = 1; ry = 0; rz = 0;
  } else {
    rx /= rLen; ry /= rLen; rz /= rLen;
  }

  const ux = fy * rz - fz * ry;
  const uy = fz * rx - fx * rz;
  const uz = fx * ry - fy * rx;

  return new Float32Array([
    rx, ux, fx, eyeX,
    ry, uy, fy, eyeY,
    rz, uz, fz, eyeZ,
    0, 0, 0, 1
  ]);
}

export function orbitCameraPose(azimuthRad, elevationRad, radiusMeters) {
  const cosEl = Math.cos(elevationRad);
  const ex = radiusMeters * cosEl * Math.sin(azimuthRad);
  const ey = radiusMeters * Math.sin(elevationRad);
  const ez = -radiusMeters * cosEl * Math.cos(azimuthRad);
  return lookAtCameraToWorld(ex, ey, ez, 0, 0, 0);
}

export function invertRigid4x4(m) {
  const inv = new Float32Array(16);
  inv[0] = m[0]; inv[1] = m[4]; inv[2] = m[8];
  inv[4] = m[1]; inv[5] = m[5]; inv[6] = m[9];
  inv[8] = m[2]; inv[9] = m[6]; inv[10] = m[10];
  const tx = m[3], ty = m[7], tz = m[11];
  inv[3] = -(inv[0] * tx + inv[1] * ty + inv[2] * tz);
  inv[7] = -(inv[4] * tx + inv[5] * ty + inv[6] * tz);
  inv[11] = -(inv[8] * tx + inv[9] * ty + inv[10] * tz);
  inv[15] = 1;
  return inv;
}

/**
 * Captures one simulated metric depth frame from Honor Magic 8 Pro Front 3D ToF
 * or Meta Quest 3 Stereo Passthrough along an orbit view.
 */
export function captureCalibrationDepthFrame({
  objectId = "vessel",
  profileId = "HONOR_MAGIC_8_PRO_FRONT_TOF",
  azimuthRad = 0,
  elevationRad = 0.15,
  width = 72,
  height = 54,
  seed = 101
}) {
  const profile = DEVICE_PROFILES[profileId] || DEVICE_PROFILES.HONOR_MAGIC_8_PRO_FRONT_TOF;
  const c2w = orbitCameraPose(azimuthRad, elevationRad, profile.orbitRadiusMeters);
  const f = width * 0.92;
  const intrinsics = { fx: f, fy: f, cx: width * 0.5, cy: height * 0.5 };

  const count = width * height;
  const depthMeters = new Float32Array(count);
  const confidence = new Float32Array(count);
  const rgb = new Uint8Array(count * 3);

  const camX = c2w[3], camY = c2w[7], camZ = c2w[11];
  let rng = (seed * 1664525 + 1013904223) >>> 0;
  let validSum = 0;
  let validCount = 0;

  for (let py = 0; py < height; py++) {
    const dyCam = (py - intrinsics.cy) / intrinsics.fy;
    for (let px = 0; px < width; px++) {
      const dxCam = (px - intrinsics.cx) / intrinsics.fx;
      const invLen = 1 / Math.hypot(dxCam, dyCam, 1);
      const rxCam = dxCam * invLen;
      const ryCam = dyCam * invLen;
      const rzCam = invLen;

      const dirX = c2w[0] * rxCam + c2w[1] * ryCam + c2w[2] * rzCam;
      const dirY = c2w[4] * rxCam + c2w[5] * ryCam + c2w[6] * rzCam;
      const dirZ = c2w[8] * rxCam + c2w[9] * ryCam + c2w[10] * rzCam;

      let t = 0.08;
      let hit = false;
      for (let s = 0; s < 40; s++) {
        const d = evaluateObjectSdf(objectId, camX + dirX * t, camY + dirY * t, camZ + dirZ * t);
        if (d < 0.0005) {
          hit = true;
          break;
        }
        t += d;
        if (t > 1.25) break;
      }

      const idx = py * width + px;
      if (hit) {
        rng = (Math.imul(rng, 1664525) + 1013904223) >>> 0;
        const u = ((rng >>> 8) & 0xFFFF) / 65535 - 0.5;
        const zDepth = t * rzCam + u * 2 * profile.noiseStdMeters;
        depthMeters[idx] = zDepth;
        confidence[idx] = profileId === "HONOR_MAGIC_8_PRO_FRONT_TOF" ? 0.94 : 0.85;
        validSum += zDepth;
        validCount++;

        const hx = camX + dirX * t;
        const hy = camY + dirY * t;
        const hz = camZ + dirZ * t;
        const [r, g, b] = surfaceAlbedoRgb(objectId, hx, hy, hz);
        rgb[idx * 3] = r;
        rgb[idx * 3 + 1] = g;
        rgb[idx * 3 + 2] = b;
      }
    }
  }

  return {
    width,
    height,
    depthMeters,
    confidence,
    rgb,
    intrinsics,
    cameraToWorld4x4: c2w,
    medianDistanceMm: validCount > 0 ? (validSum / validCount) * 1000 : 0,
    validCount,
    azimuthRad,
    elevationRad
  };
}

/** Edge-preserving bilateral filter on metric depth map. */
export function bilateralFilterDepth(depth, width, height, passes = 1, sigmaRange = 0.015) {
  if (passes <= 0) return depth;
  let src = new Float32Array(depth);
  let dst = new Float32Array(depth.length);
  const invRange = 1 / (2 * sigmaRange * sigmaRange);
  const spatial = [0.606, 0.779, 0.606, 0.779, 1.0, 0.779, 0.606, 0.779, 0.606];

  for (let p = 0; p < passes; p++) {
    for (let y = 0; y < height; y++) {
      for (let x = 0; x < width; x++) {
        const idx = y * width + x;
        const center = src[idx];
        if (center <= 0.05) {
          dst[idx] = 0;
          continue;
        }
        let sum = 0;
        let wSum = 0;
        for (let dy = -1; dy <= 1; dy++) {
          const ny = y + dy;
          if (ny < 0 || ny >= height) continue;
          for (let dx = -1; dx <= 1; dx++) {
            const nx = x + dx;
            if (nx < 0 || nx >= width) continue;
            const val = src[ny * width + nx];
            if (val <= 0.05) continue;
            const diff = val - center;
            if (Math.abs(diff) > sigmaRange * 3) continue;
            const w = spatial[(dy + 1) * 3 + (dx + 1)] * Math.exp(-(diff * diff) * invRange);
            sum += val * w;
            wSum += w;
          }
        }
        dst[idx] = wSum > 1e-6 ? sum / wSum : center;
      }
    }
    const tmp = src; src = dst; dst = tmp;
  }
  return src;
}

export class TsdfVolumeJS {
  constructor(presetId = "balanced") {
    this.preset = getPreset(presetId);
    this.res = this.preset.studioGridRes;
    this.voxelSize = this.preset.volumeSideMeters / this.res;
    this.truncation = this.preset.truncationMeters;
    this.halfExtent = this.preset.volumeSideMeters * 0.5;
    this.originX = -this.halfExtent;
    this.originY = -this.halfExtent;
    this.originZ = -this.halfExtent;

    const total = this.res * this.res * this.res;
    this.tsdf = new Float32Array(total).fill(1.0);
    this.weight = new Float32Array(total);
    this.colorR = new Float32Array(total);
    this.colorG = new Float32Array(total);
    this.colorB = new Float32Array(total);

    this.azimuthBins = 36;
    this.sectorHits = new Uint16Array(this.azimuthBins);
    this.integratedFrames = 0;
  }

  index(x, y, z) {
    return (z * this.res + y) * this.res + x;
  }

  integrate(frame) {
    const filteredDepth = this.preset.bilateralPasses > 0
      ? bilateralFilterDepth(frame.depthMeters, frame.width, frame.height, this.preset.bilateralPasses, this.truncation * 0.85)
      : frame.depthMeters;

    const c2w = frame.cameraToWorld4x4;
    const w2c = invertRigid4x4(c2w);

    // Record 360° orbit sector hit across camera's ~30° object-surface cone (±1 adjacent 10° sector)
    const az = Math.atan2(c2w[11], c2w[3]);
    const azNorm = clamp((az + Math.PI) / (2 * Math.PI), 0, 0.9999);
    const sectorIdx = Math.floor(azNorm * this.azimuthBins);
    for (let d = -1; d <= 1; d++) {
      this.sectorHits[(sectorIdx + d + this.azimuthBins) % this.azimuthBins]++;
    }

    const { fx, fy, cx, cy } = frame.intrinsics;
    const w = frame.width, h = frame.height;
    const conf = frame.confidence;
    const rgb = frame.rgb;
    const res = this.res;
    const vs = this.voxelSize;
    const ox = this.originX, oy = this.originY, oz = this.originZ;
    const trunc = this.truncation;
    const invTrunc = 1 / trunc;
    const minConf = this.preset.minConfidence;

    const r00 = w2c[0], r01 = w2c[1], r02 = w2c[2], t0 = w2c[3];
    const r10 = w2c[4], r11 = w2c[5], r12 = w2c[6], t1 = w2c[7];
    const r20 = w2c[8], r21 = w2c[9], r22 = w2c[10], t2 = w2c[11];

    let updated = 0;
    for (let vz = 0; vz < res; vz++) {
      const wz = oz + (vz + 0.5) * vs;
      const zX = r02 * wz + t0;
      const zY = r12 * wz + t1;
      const zZ = r22 * wz + t2;
      const zOff = vz * res * res;

      for (let vy = 0; vy < res; vy++) {
        const wy = oy + (vy + 0.5) * vs;
        const yzX = r01 * wy + zX;
        const yzY = r11 * wy + zY;
        const yzZ = r21 * wy + zZ;
        const yzOff = zOff + vy * res;

        for (let vx = 0; vx < res; vx++) {
          const wx = ox + (vx + 0.5) * vs;
          const camZ = r20 * wx + yzZ;
          if (camZ <= 0.08) continue;

          const camX = r00 * wx + yzX;
          const camY = r10 * wx + yzY;
          const invZ = 1 / camZ;
          const u = Math.round(camX * fx * invZ + cx);
          const v = Math.round(camY * fy * invZ + cy);
          if (u < 0 || u >= w || v < 0 || v >= h) continue;

          const pIdx = v * w + u;
          const measured = filteredDepth[pIdx];
          if (measured <= 0.08) continue;
          const pConf = conf[pIdx];
          if (pConf < minConf) continue;

          const sdf = measured - camZ;
          if (sdf < -trunc) continue;

          const tsdfVal = clamp(sdf * invTrunc, -1, 1);
          const vIdx = yzOff + vx;
          const prevW = this.weight[vIdx];
          const sumW = prevW + pConf;
          const invSum = 1 / sumW;

          this.tsdf[vIdx] = (this.tsdf[vIdx] * prevW + tsdfVal * pConf) * invSum;
          this.weight[vIdx] = Math.min(sumW, 48);

          if (sdf <= trunc) {
            const cOff = pIdx * 3;
            this.colorR[vIdx] = (this.colorR[vIdx] * prevW + rgb[cOff] * pConf) * invSum;
            this.colorG[vIdx] = (this.colorG[vIdx] * prevW + rgb[cOff + 1] * pConf) * invSum;
            this.colorB[vIdx] = (this.colorB[vIdx] * prevW + rgb[cOff + 2] * pConf) * invSum;
          }
          updated++;
        }
      }
    }

    this.integratedFrames++;
    return {
      frameNumber: this.integratedFrames,
      updatedVoxels: updated,
      coveragePercent: this.coveragePercent()
    };
  }

  coveragePercent() {
    let hit = 0;
    for (let i = 0; i < this.azimuthBins; i++) {
      if (this.sectorHits[i] > 0) hit++;
    }
    return (hit / this.azimuthBins) * 100;
  }

  countSurfaceVoxels() {
    let c = 0;
    const n = this.tsdf.length;
    for (let i = 0; i < n; i++) {
      if (this.weight[i] > 0.25 && this.tsdf[i] > -0.55 && this.tsdf[i] < 0.55) c++;
    }
    return c;
  }

  /** Extracts live point cloud from active zero-crossing surface band for real-time scan preview. */
  extractLivePointCloud(maxPoints = 18000) {
    const pts = [];
    const cols = [];
    const res = this.res;
    const vs = this.voxelSize;
    const ox = this.originX, oy = this.originY, oz = this.originZ;
    const stride = this.res > 56 ? 2 : 1;

    for (let z = 0; z < res; z += stride) {
      for (let y = 0; y < res; y += stride) {
        for (let x = 0; x < res; x += stride) {
          const i = this.index(x, y, z);
          if (this.weight[i] > 0.3 && Math.abs(this.tsdf[i]) < 0.38) {
            pts.push(ox + (x + 0.5) * vs, oy + (y + 0.5) * vs, oz + (z + 0.5) * vs);
            cols.push(this.colorR[i] / 255, this.colorG[i] / 255, this.colorB[i] / 255);
            if (pts.length / 3 >= maxPoints) {
              return { positions: new Float32Array(pts), colors: new Float32Array(cols) };
            }
          }
        }
      }
    }
    return { positions: new Float32Array(pts), colors: new Float32Array(cols) };
  }
}

const CORNER_DX = [0, 1, 1, 0, 0, 1, 1, 0];
const CORNER_DY = [0, 0, 1, 1, 0, 0, 1, 1];
const CORNER_DZ = [0, 0, 0, 0, 1, 1, 1, 1];
const TETRAHEDRA = [
  [0, 1, 2, 6],
  [0, 2, 3, 6],
  [0, 3, 7, 6],
  [0, 7, 4, 6],
  [0, 4, 5, 6],
  [0, 5, 1, 6]
];

export function computeAreaWeightedNormals(positions, indices) {
  const normals = new Float32Array(positions.length);
  for (let t = 0; t < indices.length; t += 3) {
    const i0 = indices[t] * 3;
    const i1 = indices[t + 1] * 3;
    const i2 = indices[t + 2] * 3;
    const e1x = positions[i1] - positions[i0];
    const e1y = positions[i1 + 1] - positions[i0 + 1];
    const e1z = positions[i1 + 2] - positions[i0 + 2];
    const e2x = positions[i2] - positions[i0];
    const e2y = positions[i2 + 1] - positions[i0 + 1];
    const e2z = positions[i2 + 2] - positions[i0 + 2];
    const nx = e1y * e2z - e1z * e2y;
    const ny = e1z * e2x - e1x * e2z;
    const nz = e1x * e2y - e1y * e2x;
    normals[i0] += nx; normals[i0 + 1] += ny; normals[i0 + 2] += nz;
    normals[i1] += nx; normals[i1 + 1] += ny; normals[i1 + 2] += nz;
    normals[i2] += nx; normals[i2 + 1] += ny; normals[i2 + 2] += nz;
  }
  for (let v = 0; v < normals.length; v += 3) {
    const len = Math.hypot(normals[v], normals[v + 1], normals[v + 2]);
    if (len > 1e-8) {
      normals[v] /= len; normals[v + 1] /= len; normals[v + 2] /= len;
    } else {
      normals[v] = 0; normals[v + 1] = 1; normals[v + 2] = 0;
    }
  }
  return normals;
}

/** Watertight Kuhn 6-tetrahedra Marching Tetrahedra isosurface mesh extractor. */
export function extractWatertightMesh(volume, minWeight = 0.25) {
  const { res, tsdf, weight, colorR, colorG, colorB, voxelSize, originX, originY, originZ } = volume;
  const edgeMap = new Map();
  const pos = [];
  const col = [];
  const idx = [];

  const cIdx = new Int32Array(8);
  const cVal = new Float32Array(8);
  const cX = new Float32Array(8);
  const cY = new Float32Array(8);
  const cZ = new Float32Array(8);
  const cR = new Float32Array(8);
  const cG = new Float32Array(8);
  const cB = new Float32Array(8);
  const stride = res * res * res;

  function getEdgeVert(a, b) {
    const idA = cIdx[a], idB = cIdx[b];
    const lo = idA < idB ? idA : idB;
    const hi = idA < idB ? idB : idA;
    const key = lo * stride + hi;
    const existing = edgeMap.get(key);
    if (existing !== undefined) return existing;

    const va = cVal[a], vb = cVal[b];
    const denom = vb - va;
    const t = Math.abs(denom) > 1e-6 ? clamp(-va / denom, 0, 1) : 0.5;
    const vertIdx = pos.length / 3;
    pos.push(
      cX[a] + t * (cX[b] - cX[a]),
      cY[a] + t * (cY[b] - cY[a]),
      cZ[a] + t * (cZ[b] - cZ[a])
    );
    col.push(
      clamp((cR[a] + t * (cR[b] - cR[a])) / 255, 0, 1),
      clamp((cG[a] + t * (cG[b] - cG[a])) / 255, 0, 1),
      clamp((cB[a] + t * (cB[b] - cB[a])) / 255, 0, 1)
    );
    edgeMap.set(key, vertIdx);
    return vertIdx;
  }

  function emitTri(v0, v1, v2, dx, dy, dz) {
    if (v0 === v1 || v1 === v2 || v0 === v2) return;
    const a = v0 * 3, b = v1 * 3, c = v2 * 3;
    const e1x = pos[b] - pos[a], e1y = pos[b + 1] - pos[a + 1], e1z = pos[b + 2] - pos[a + 2];
    const e2x = pos[c] - pos[a], e2y = pos[c + 1] - pos[a + 1], e2z = pos[c + 2] - pos[a + 2];
    const nx = e1y * e2z - e1z * e2y;
    const ny = e1z * e2x - e1x * e2z;
    const nz = e1x * e2y - e1y * e2x;
    if (nx * dx + ny * dy + nz * dz >= 0) {
      idx.push(v0, v1, v2);
    } else {
      idx.push(v0, v2, v1);
    }
  }

  const inside = [0, 0, 0, 0];
  const outside = [0, 0, 0, 0];

  for (let z = 0; z < res - 1; z++) {
    for (let y = 0; y < res - 1; y++) {
      for (let x = 0; x < res - 1; x++) {
        let ok = true, hasNeg = false, hasPos = false;
        for (let c = 0; c < 8; c++) {
          const i = volume.index(x + CORNER_DX[c], y + CORNER_DY[c], z + CORNER_DZ[c]);
          if (weight[i] < minWeight) { ok = false; break; }
          const v = tsdf[i];
          cIdx[c] = i;
          cVal[c] = v;
          if (v < 0) hasNeg = true; else hasPos = true;
        }
        if (!ok || !hasNeg || !hasPos) continue;

        for (let c = 0; c < 8; c++) {
          const i = cIdx[c];
          cX[c] = originX + (x + CORNER_DX[c] + 0.5) * voxelSize;
          cY[c] = originY + (y + CORNER_DY[c] + 0.5) * voxelSize;
          cZ[c] = originZ + (z + CORNER_DZ[c] + 0.5) * voxelSize;
          cR[c] = colorR[i];
          cG[c] = colorG[i];
          cB[c] = colorB[i];
        }

        for (let ti = 0; ti < 6; ti++) {
          const tet = TETRAHEDRA[ti];
          let inC = 0, outC = 0;
          for (let k = 0; k < 4; k++) {
            const c = tet[k];
            if (cVal[c] < 0) inside[inC++] = c; else outside[outC++] = c;
          }
          if (inC === 0 || outC === 0) continue;

          let inX = 0, inY = 0, inZ = 0;
          for (let k = 0; k < inC; k++) { const c = inside[k]; inX += cX[c]; inY += cY[c]; inZ += cZ[c]; }
          inX /= inC; inY /= inC; inZ /= inC;

          let outX = 0, outY = 0, outZ = 0;
          for (let k = 0; k < outC; k++) { const c = outside[k]; outX += cX[c]; outY += cY[c]; outZ += cZ[c]; }
          outX /= outC; outY /= outC; outZ /= outC;

          const dx = outX - inX, dy = outY - inY, dz = outZ - inZ;
          if (inC === 1) {
            const a = inside[0];
            emitTri(getEdgeVert(a, outside[0]), getEdgeVert(a, outside[1]), getEdgeVert(a, outside[2]), dx, dy, dz);
          } else if (inC === 3) {
            const b = outside[0];
            emitTri(getEdgeVert(inside[0], b), getEdgeVert(inside[1], b), getEdgeVert(inside[2], b), dx, dy, dz);
          } else {
            const v00 = getEdgeVert(inside[0], outside[0]);
            const v01 = getEdgeVert(inside[0], outside[1]);
            const v10 = getEdgeVert(inside[1], outside[0]);
            const v11 = getEdgeVert(inside[1], outside[1]);
            emitTri(v00, v01, v11, dx, dy, dz);
            emitTri(v00, v11, v10, dx, dy, dz);
          }
        }
      }
    }
  }

  let positions = new Float32Array(pos);
  const colors = new Float32Array(col);
  const indices = new Uint32Array(idx);

  if (volume.preset.taubinPasses > 0 && positions.length > 0) {
    positions = taubinSmoothPositions(positions, indices, volume.preset.taubinPasses);
  }

  const normals = computeAreaWeightedNormals(positions, indices);
  const dimensionsMm = measureMeshDimensionsMm(positions);

  return {
    positions,
    normals,
    colors,
    indices,
    vertexCount: positions.length / 3,
    triangleCount: indices.length / 3,
    dimensionsMm
  };
}

export function taubinSmoothPositions(positions, indices, iterations = 1, lambda = 0.44, mu = -0.46) {
  const vCount = positions.length / 3;
  const neighbors = Array.from({ length: vCount }, () => new Set());
  for (let t = 0; t < indices.length; t += 3) {
    const a = indices[t], b = indices[t + 1], c = indices[t + 2];
    neighbors[a].add(b); neighbors[a].add(c);
    neighbors[b].add(a); neighbors[b].add(c);
    neighbors[c].add(a); neighbors[c].add(b);
  }
  let curr = new Float32Array(positions);
  let next = new Float32Array(positions.length);

  function step(factor) {
    for (let v = 0; v < vCount; v++) {
      const vi = v * 3;
      const adj = neighbors[v];
      if (adj.size === 0) {
        next[vi] = curr[vi]; next[vi + 1] = curr[vi + 1]; next[vi + 2] = curr[vi + 2];
        continue;
      }
      let sx = 0, sy = 0, sz = 0;
      for (const n of adj) {
        const ni = n * 3;
        sx += curr[ni]; sy += curr[ni + 1]; sz += curr[ni + 2];
      }
      const inv = 1 / adj.size;
      next[vi] = curr[vi] + factor * (sx * inv - curr[vi]);
      next[vi + 1] = curr[vi + 1] + factor * (sy * inv - curr[vi + 1]);
      next[vi + 2] = curr[vi + 2] + factor * (sz * inv - curr[vi + 2]);
    }
    const tmp = curr; curr = next; next = tmp;
  }

  for (let i = 0; i < iterations; i++) {
    step(lambda);
    step(mu);
  }
  return curr;
}

export function measureMeshDimensionsMm(positions) {
  if (!positions || positions.length === 0) {
    return { widthMm: 0, heightMm: 0, depthMm: 0, min: [0, 0, 0], max: [0, 0, 0] };
  }
  let minX = Infinity, maxX = -Infinity;
  let minY = Infinity, maxY = -Infinity;
  let minZ = Infinity, maxZ = -Infinity;
  for (let i = 0; i < positions.length; i += 3) {
    const x = positions[i], y = positions[i + 1], z = positions[i + 2];
    if (x < minX) minX = x; if (x > maxX) maxX = x;
    if (y < minY) minY = y; if (y > maxY) maxY = y;
    if (z < minZ) minZ = z; if (z > maxZ) maxZ = z;
  }
  return {
    widthMm: (maxX - minX) * 1000,
    heightMm: (maxY - minY) * 1000,
    depthMm: (maxZ - minZ) * 1000,
    min: [minX, minY, minZ],
    max: [maxX, maxY, maxZ]
  };
}
