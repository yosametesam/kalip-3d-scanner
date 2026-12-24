/**
 * Pure WebGL 2.0 3D Scanner & Metrology Viewport (zero CDN dependencies, works offline inside
 * Android WebView APK on Honor Magic 8 Pro & Meta Quest 3, and in desktop/mobile browsers).
 *
 * Renders:
 *  - Reconstructed TSDF triangle mesh (PBR studio lighting / Depth heatmap / Wireframe overlay)
 *  - Live volumetric point cloud splats during depth integration
 *  - 36-sector 360° coverage ring on the metrology plinth
 *  - Active scanner frustum cone (Honor front ToF / Quest 3 stereo camera orbit pose)
 *  - Metric bounding box caliper cage
 */
import Ola from "./vendor/ola.js";
import { prefersReducedMotion } from "./motion-spring.js";

function mat4Perspective(fovyRad, aspect, near, far) {
  const f = 1.0 / Math.tan(fovyRad * 0.5);
  const nf = 1 / (near - far);
  return new Float32Array([
    f / aspect, 0, 0, 0,
    0, f, 0, 0,
    0, 0, (far + near) * nf, -1,
    0, 0, (2 * far * near) * nf, 0
  ]);
}

function mat4LookAt(eye, target, up) {
  let zx = eye[0] - target[0], zy = eye[1] - target[1], zz = eye[2] - target[2];
  let len = Math.hypot(zx, zy, zz) || 1;
  zx /= len; zy /= len; zz /= len;

  let xx = up[1] * zz - up[2] * zy;
  let xy = up[2] * zx - up[0] * zz;
  let xz = up[0] * zy - up[1] * zx;
  len = Math.hypot(xx, xy, xz) || 1;
  xx /= len; xy /= len; xz /= len;

  const yx = zy * xz - zz * xy;
  const yy = zz * xx - zx * xz;
  const yz = zx * xy - zy * xx;

  return new Float32Array([
    xx, yx, zx, 0,
    xy, yy, zy, 0,
    xz, yz, zz, 0,
    -(xx * eye[0] + xy * eye[1] + xz * eye[2]),
    -(yx * eye[0] + yy * eye[1] + yz * eye[2]),
    -(zx * eye[0] + zy * eye[1] + zz * eye[2]),
    1
  ]);
}

function mat4Multiply(a, b) {
  const out = new Float32Array(16);
  for (let c = 0; c < 4; c++) {
    for (let r = 0; r < 4; r++) {
      out[c * 4 + r] =
        a[0 * 4 + r] * b[c * 4 + 0] +
        a[1 * 4 + r] * b[c * 4 + 1] +
        a[2 * 4 + r] * b[c * 4 + 2] +
        a[3 * 4 + r] * b[c * 4 + 3];
    }
  }
  return out;
}

const MESH_VS = `#version 300 es
precision highp float;
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec3 aColor;
uniform mat4 uMvp;
uniform vec3 uCamPos;
out vec3 vWorldPos;
out vec3 vNormal;
out vec3 vColor;
out float vCamDist;
void main() {
  vWorldPos = aPos;
  vNormal = normalize(aNormal);
  vColor = aColor;
  vCamDist = length(uCamPos - aPos);
  gl_Position = uMvp * vec4(aPos, 1.0);
}`;

const MESH_FS = `#version 300 es
precision highp float;
in vec3 vWorldPos;
in vec3 vNormal;
in vec3 vColor;
in float vCamDist;
uniform vec3 uCamPos;
uniform int uMode; // 0 = studio PBR, 1 = depth heatmap, 2 = dark matte base for wireframe
out vec4 fragColor;

vec3 depthPalette(float t) {
  // Optical metrology copper-slate thermal scale (non-neon, high legibility)
  vec3 c0 = vec3(0.11, 0.16, 0.22);
  vec3 c1 = vec3(0.24, 0.42, 0.48);
  vec3 c2 = vec3(0.76, 0.49, 0.24);
  vec3 c3 = vec3(0.95, 0.80, 0.52);
  if (t < 0.35) return mix(c0, c1, t / 0.35);
  if (t < 0.72) return mix(c1, c2, (t - 0.35) / 0.37);
  return mix(c2, c3, (t - 0.72) / 0.28);
}

void main() {
  vec3 N = normalize(vNormal);
  vec3 V = normalize(uCamPos - vWorldPos);

  if (uMode == 1) {
    float normDepth = clamp(1.0 - (vCamDist - 0.20) / 0.34, 0.0, 1.0);
    vec3 heat = depthPalette(normDepth);
    float contour = smoothstep(0.0, 0.08, abs(fract(vWorldPos.y * 45.0) - 0.5));
    float shade = 0.65 + 0.35 * max(dot(N, normalize(vec3(0.4, 0.8, 0.5))), 0.0);
    fragColor = vec4(heat * shade * (0.86 + 0.14 * contour), 1.0);
    return;
  }

  vec3 keyDir = normalize(vec3(0.65, 0.82, 0.55));
  vec3 fillDir = normalize(vec3(-0.75, 0.30, -0.45));
  vec3 rimDir = normalize(vec3(0.0, 0.55, -0.85));

  float key = max(dot(N, keyDir), 0.0);
  float fill = max(dot(N, fillDir), 0.0);
  float rim = pow(1.0 - max(dot(N, V), 0.0), 3.0) * max(dot(N, rimDir) * 0.5 + 0.5, 0.0);

  vec3 H = normalize(keyDir + V);
  float spec = pow(max(dot(N, H), 0.0), 36.0) * 0.18;

  if (uMode == 2) {
    vec3 matte = vec3(0.14, 0.16, 0.19) * (0.45 + 0.55 * key + 0.22 * fill);
    fragColor = vec4(matte, 1.0);
    return;
  }

  vec3 albedo = mix(vec3(0.76, 0.69, 0.62), vColor, 0.85);
  vec3 lit = albedo * (0.24 + 0.76 * key + 0.28 * fill)
    + vec3(0.95, 0.88, 0.80) * spec
    + vec3(0.89, 0.56, 0.28) * rim * 0.28;
  fragColor = vec4(pow(clamp(lit, 0.0, 1.0), vec3(1.0 / 1.06)), 1.0);
}`;

const LINE_VS = `#version 300 es
precision highp float;
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aColor;
uniform mat4 uMvp;
uniform float uPointSize;
out vec3 vColor;
void main() {
  vColor = aColor;
  gl_Position = uMvp * vec4(aPos, 1.0);
  gl_PointSize = uPointSize;
}`;

const LINE_FS = `#version 300 es
precision highp float;
in vec3 vColor;
uniform float uAlpha;
uniform int uCirclePoint;
out vec4 fragColor;
void main() {
  if (uCirclePoint == 1) {
    vec2 c = gl_PointCoord - vec2(0.5);
    if (dot(c, c) > 0.25) discard;
  }
  fragColor = vec4(vColor, uAlpha);
}`;

export class ScannerViewport3D {
  constructor(canvas) {
    this.canvas = canvas;
    this.gl = canvas.getContext("webgl2", { antialias: true, preserveDrawingBuffer: true, alpha: false });
    this.mode = "mesh"; // mesh | depth | wireframe | points
    this.showCaliper = true;
    this.autoTurntable = false;
    this.isLightTheme = false;

    // Smooth camera orbit powered by franciscop/ola!
    const initDist = (typeof window !== "undefined" && window.innerWidth <= 959) ? 0.54 : 0.42;
    this.camTarget = { yaw: 0.58, pitch: 0.34, dist: initDist };
    this.camSmooth = Ola({ yaw: 0.58, pitch: 0.34, dist: initDist }, prefersReducedMotion() ? 1 : 220);

    this.meshBuffers = null;
    this.wireBuffers = null;
    this.pointBuffers = null;
    this.caliperBuffers = null;
    this.ringBuffers = null;
    this.frustumBuffers = null;

    this.sectorHits = new Uint16Array(36);
    this.scannerPose = null;
    this.dragging = false;
    this.lastPtr = { x: 0, y: 0 };
    this.rafId = 0;

    if (this.gl) {
      this._initGl();
      this._rebuildCoverageRing();
    }
    this._bindInteractions();
    this.startLoop();
  }

  _compileShader(type, src) {
    const gl = this.gl;
    const s = gl.createShader(type);
    gl.shaderSource(s, src);
    gl.compileShader(s);
    if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) {
      console.error("Shader error:", gl.getShaderInfoLog(s));
    }
    return s;
  }

  _createProgram(vsSrc, fsSrc) {
    const gl = this.gl;
    const p = gl.createProgram();
    gl.attachShader(p, this._compileShader(gl.VERTEX_SHADER, vsSrc));
    gl.attachShader(p, this._compileShader(gl.FRAGMENT_SHADER, fsSrc));
    gl.linkProgram(p);
    return p;
  }

  _initGl() {
    const gl = this.gl;
    this.meshProg = this._createProgram(MESH_VS, MESH_FS);
    this.lineProg = this._createProgram(LINE_VS, LINE_FS);
    gl.enable(gl.DEPTH_TEST);
    gl.enable(gl.BLEND);
    gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);
  }

  _bindInteractions() {
    const el = this.canvas;
    el.addEventListener("pointerdown", (e) => {
      this.dragging = true;
      this.autoTurntable = false;
      this.lastPtr = { x: e.clientX, y: e.clientY };
      el.setPointerCapture?.(e.pointerId);
    });
    el.addEventListener("pointermove", (e) => {
      if (!this.dragging) return;
      const dx = e.clientX - this.lastPtr.x;
      const dy = e.clientY - this.lastPtr.y;
      this.lastPtr = { x: e.clientX, y: e.clientY };
      this.camTarget.yaw -= dx * 0.0085;
      this.camTarget.pitch = Math.max(-1.15, Math.min(1.25, this.camTarget.pitch + dy * 0.0075));
      this.camSmooth.set({ yaw: this.camTarget.yaw, pitch: this.camTarget.pitch }, prefersReducedMotion() ? 1 : 120);
    });
    const endDrag = () => { this.dragging = false; };
    el.addEventListener("pointerup", endDrag);
    el.addEventListener("pointercancel", endDrag);
    el.addEventListener("wheel", (e) => {
      e.preventDefault();
      this.camTarget.dist = Math.max(0.22, Math.min(0.95, this.camTarget.dist + e.deltaY * 0.00045));
      this.camSmooth.set({ dist: this.camTarget.dist }, prefersReducedMotion() ? 1 : 160);
    }, { passive: false });

    // Accessible keyboard orbit support when canvas is focused
    el.addEventListener("keydown", (e) => {
      const step = 0.16;
      if (e.key === "ArrowLeft") this.camTarget.yaw += step;
      else if (e.key === "ArrowRight") this.camTarget.yaw -= step;
      else if (e.key === "ArrowUp") this.camTarget.pitch = Math.min(1.2, this.camTarget.pitch + step);
      else if (e.key === "ArrowDown") this.camTarget.pitch = Math.max(-1.1, this.camTarget.pitch - step);
      else if (e.key === "+" || e.key === "=") this.camTarget.dist = Math.max(0.24, this.camTarget.dist - 0.05);
      else if (e.key === "-") this.camTarget.dist = Math.min(0.90, this.camTarget.dist + 0.05);
      else return;
      e.preventDefault();
      this.camSmooth.set(this.camTarget, prefersReducedMotion() ? 1 : 160);
    });
  }

  resetCamera() {
    this.camTarget = { yaw: 0.58, pitch: 0.34, dist: 0.42 };
    this.camSmooth.set(this.camTarget, prefersReducedMotion() ? 1 : 260);
  }

  setMode(mode) {
    this.mode = mode;
  }

  setLightTheme(isLight) {
    this.isLightTheme = isLight;
  }

  setCoverageSectors(sectors) {
    if (sectors) {
      this.sectorHits = sectors;
      if (this.gl) this._rebuildCoverageRing();
    }
  }

  setActiveScannerPose(c2w) {
    this.scannerPose = c2w;
    if (this.gl) this._rebuildScannerFrustum();
  }

  setPointCloud(cloud) {
    if (!this.gl || !cloud || cloud.positions.length === 0) {
      this.pointBuffers = null;
      return;
    }
    const gl = this.gl;
    if (this.pointBuffers) {
      gl.deleteBuffer(this.pointBuffers.pos);
      gl.deleteBuffer(this.pointBuffers.col);
      gl.deleteVertexArray(this.pointBuffers.vao);
    }
    const vao = gl.createVertexArray();
    gl.bindVertexArray(vao);
    const pos = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, pos);
    gl.bufferData(gl.ARRAY_BUFFER, cloud.positions, gl.STATIC_DRAW);
    gl.enableVertexAttribArray(0);
    gl.vertexAttribPointer(0, 3, gl.FLOAT, false, 0, 0);

    const col = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, col);
    gl.bufferData(gl.ARRAY_BUFFER, cloud.colors, gl.STATIC_DRAW);
    gl.enableVertexAttribArray(1);
    gl.vertexAttribPointer(1, 3, gl.FLOAT, false, 0, 0);
    gl.bindVertexArray(null);

    this.pointBuffers = { vao, pos, col, count: cloud.positions.length / 3 };
  }

  setMesh(mesh) {
    if (!this.gl) return;
    const gl = this.gl;
    if (this.meshBuffers) {
      gl.deleteBuffer(this.meshBuffers.pos);
      gl.deleteBuffer(this.meshBuffers.norm);
      gl.deleteBuffer(this.meshBuffers.col);
      gl.deleteBuffer(this.meshBuffers.idx);
      gl.deleteVertexArray(this.meshBuffers.vao);
      this.meshBuffers = null;
    }
    if (this.wireBuffers) {
      gl.deleteBuffer(this.wireBuffers.pos);
      gl.deleteBuffer(this.wireBuffers.col);
      gl.deleteVertexArray(this.wireBuffers.vao);
      this.wireBuffers = null;
    }
    if (!mesh || mesh.triangleCount === 0) {
      this.caliperBuffers = null;
      return;
    }

    const vao = gl.createVertexArray();
    gl.bindVertexArray(vao);

    const pos = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, pos);
    gl.bufferData(gl.ARRAY_BUFFER, mesh.positions, gl.STATIC_DRAW);
    gl.enableVertexAttribArray(0);
    gl.vertexAttribPointer(0, 3, gl.FLOAT, false, 0, 0);

    const norm = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, norm);
    gl.bufferData(gl.ARRAY_BUFFER, mesh.normals, gl.STATIC_DRAW);
    gl.enableVertexAttribArray(1);
    gl.vertexAttribPointer(1, 3, gl.FLOAT, false, 0, 0);

    const col = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, col);
    gl.bufferData(gl.ARRAY_BUFFER, mesh.colors, gl.STATIC_DRAW);
    gl.enableVertexAttribArray(2);
    gl.vertexAttribPointer(2, 3, gl.FLOAT, false, 0, 0);

    const idx = gl.createBuffer();
    gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, idx);
    gl.bufferData(gl.ELEMENT_ARRAY_BUFFER, mesh.indices, gl.STATIC_DRAW);
    gl.bindVertexArray(null);

    this.meshBuffers = { vao, pos, norm, col, idx, indexCount: mesh.indices.length };

    // Build wireframe edge buffer (subsampled smoothly if >25k triangles so GPU stays 60fps)
    const maxEdgeTris = 16000;
    const stepTri = Math.max(1, Math.floor(mesh.triangleCount / maxEdgeTris));
    const wirePos = [];
    const wireCol = [];
    const p = mesh.positions;
    const indices = mesh.indices;
    for (let t = 0; t < indices.length; t += 3 * stepTri) {
      const a = indices[t] * 3, b = indices[t + 1] * 3, c = indices[t + 2] * 3;
      wirePos.push(
        p[a], p[a + 1], p[a + 2], p[b], p[b + 1], p[b + 2],
        p[b], p[b + 1], p[b + 2], p[c], p[c + 1], p[c + 2],
        p[c], p[c + 1], p[c + 2], p[a], p[a + 1], p[a + 2]
      );
      for (let k = 0; k < 6; k++) wireCol.push(0.90, 0.55, 0.28);
    }
    this.wireBuffers = this._buildLineVao(new Float32Array(wirePos), new Float32Array(wireCol));

    // Build subtle bounding caliper box around measured object dimensions
    if (mesh.dimensionsMm) {
      this._buildCaliperBox(mesh.dimensionsMm.min, mesh.dimensionsMm.max);
    }
  }

  _buildLineVao(positions, colors) {
    const gl = this.gl;
    const vao = gl.createVertexArray();
    gl.bindVertexArray(vao);
    const pos = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, pos);
    gl.bufferData(gl.ARRAY_BUFFER, positions, gl.STATIC_DRAW);
    gl.enableVertexAttribArray(0);
    gl.vertexAttribPointer(0, 3, gl.FLOAT, false, 0, 0);

    const col = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, col);
    gl.bufferData(gl.ARRAY_BUFFER, colors, gl.STATIC_DRAW);
    gl.enableVertexAttribArray(1);
    gl.vertexAttribPointer(1, 3, gl.FLOAT, false, 0, 0);
    gl.bindVertexArray(null);
    return { vao, pos, col, count: positions.length / 3 };
  }

  _buildCaliperBox(min, max) {
    const [x0, y0, z0] = min;
    const [x1, y1, z1] = max;
    const edges = [
      x0, y0, z0, x1, y0, z0,  x1, y0, z0, x1, y0, z1,  x1, y0, z1, x0, y0, z1,  x0, y0, z1, x0, y0, z0,
      x0, y1, z0, x1, y1, z0,  x1, y1, z0, x1, y1, z1,  x1, y1, z1, x0, y1, z1,  x0, y1, z1, x0, y1, z0,
      x0, y0, z0, x0, y1, z0,  x1, y0, z0, x1, y1, z0,  x1, y0, z1, x1, y1, z1,  x0, y0, z1, x0, y1, z1
    ];
    const cols = [];
    for (let i = 0; i < 24; i++) cols.push(0.45, 0.50, 0.57);
    if (this.caliperBuffers) {
      this.gl.deleteBuffer(this.caliperBuffers.pos);
      this.gl.deleteBuffer(this.caliperBuffers.col);
      this.gl.deleteVertexArray(this.caliperBuffers.vao);
    }
    this.caliperBuffers = this._buildLineVao(new Float32Array(edges), new Float32Array(cols));
  }

  _rebuildCoverageRing() {
    const sectors = this.sectorHits;
    const n = sectors.length;
    const radius = 0.142;
    const y = -0.104;
    const pos = [];
    const col = [];

    for (let i = 0; i < n; i++) {
      const a0 = -Math.PI + (i / n) * Math.PI * 2;
      const a1 = -Math.PI + ((i + 0.84) / n) * Math.PI * 2;
      const hit = sectors[i] > 0;
      const c = hit ? [0.29, 0.71, 0.51] : [0.24, 0.28, 0.33];
      pos.push(
        Math.cos(a0) * radius, y, Math.sin(a0) * radius,
        Math.cos(a1) * radius, y, Math.sin(a1) * radius
      );
      col.push(...c, ...c);
    }
    // Subtle inner reference reticle cross on turntable plinth
    const rIn = 0.024;
    pos.push(-rIn, y, 0, rIn, y, 0, 0, y, -rIn, 0, y, rIn);
    for (let i = 0; i < 4; i++) col.push(0.32, 0.36, 0.42);

    if (this.ringBuffers) {
      this.gl.deleteBuffer(this.ringBuffers.pos);
      this.gl.deleteBuffer(this.ringBuffers.col);
      this.gl.deleteVertexArray(this.ringBuffers.vao);
    }
    this.ringBuffers = this._buildLineVao(new Float32Array(pos), new Float32Array(col));
  }

  _rebuildScannerFrustum() {
    if (this.frustumBuffers) {
      this.gl.deleteBuffer(this.frustumBuffers.pos);
      this.gl.deleteBuffer(this.frustumBuffers.col);
      this.gl.deleteVertexArray(this.frustumBuffers.vao);
      this.frustumBuffers = null;
    }
    if (!this.scannerPose) return;
    const m = this.scannerPose;
    const ox = m[3], oy = m[7], oz = m[11];
    const transform = (x, y, z) => [
      m[0] * x + m[1] * y + m[2] * z + ox,
      m[4] * x + m[5] * y + m[6] * z + oy,
      m[8] * x + m[9] * y + m[10] * z + oz
    ];
    const d = 0.068, hw = 0.042, hh = 0.032;
    const c0 = transform(-hw, -hh, d);
    const c1 = transform(hw, -hh, d);
    const c2 = transform(hw, hh, d);
    const c3 = transform(-hw, hh, d);
    const lines = [
      ox, oy, oz, ...c0,  ox, oy, oz, ...c1,  ox, oy, oz, ...c2,  ox, oy, oz, ...c3,
      ...c0, ...c1,  ...c1, ...c2,  ...c2, ...c3,  ...c3, ...c0
    ];
    const cols = [];
    for (let i = 0; i < 16; i++) cols.push(0.90, 0.55, 0.28);
    this.frustumBuffers = this._buildLineVao(new Float32Array(lines), new Float32Array(cols));
  }

  render() {
    const gl = this.gl;
    if (!gl) return;

    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    const displayW = Math.max(1, Math.floor(this.canvas.clientWidth * dpr));
    const displayH = Math.max(1, Math.floor(this.canvas.clientHeight * dpr));
    if (this.canvas.width !== displayW || this.canvas.height !== displayH) {
      this.canvas.width = displayW;
      this.canvas.height = displayH;
    }

    gl.viewport(0, 0, displayW, displayH);
    // Optical calibration darkroom ground (viewport always stays dark-calibrated for depth legibility)
    gl.clearColor(0.052, 0.060, 0.072, 1.0);
    gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);

    if (this.autoTurntable && !prefersReducedMotion()) {
      this.camTarget.yaw += 0.0075;
      this.camSmooth.set({ yaw: this.camTarget.yaw }, 90);
    }

    const yaw = this.camSmooth.yaw;
    const pitch = this.camSmooth.pitch;
    const dist = this.camSmooth.dist;

    const camX = dist * Math.cos(pitch) * Math.sin(yaw);
    const camY = dist * Math.sin(pitch);
    const camZ = dist * Math.cos(pitch) * Math.cos(yaw);

    const proj = mat4Perspective(42 * Math.PI / 180, displayW / displayH, 0.02, 5.0);
    const view = mat4LookAt([camX, camY, camZ], [0, -0.005, 0], [0, 1, 0]);
    const mvp = mat4Multiply(proj, view);

    // 1. Coverage dome ring on plinth
    if (this.ringBuffers) {
      gl.useProgram(this.lineProg);
      gl.uniformMatrix4fv(gl.getUniformLocation(this.lineProg, "uMvp"), false, mvp);
      gl.uniform1f(gl.getUniformLocation(this.lineProg, "uAlpha"), 0.92);
      gl.uniform1f(gl.getUniformLocation(this.lineProg, "uPointSize"), 1.0);
      gl.uniform1i(gl.getUniformLocation(this.lineProg, "uCirclePoint"), 0);
      gl.bindVertexArray(this.ringBuffers.vao);
      gl.drawArrays(gl.LINES, 0, this.ringBuffers.count);
    }

    // 2. Active mesh (in mesh, depth, or wireframe mode)
    if (this.meshBuffers && this.mode !== "points") {
      gl.useProgram(this.meshProg);
      gl.uniformMatrix4fv(gl.getUniformLocation(this.meshProg, "uMvp"), false, mvp);
      gl.uniform3f(gl.getUniformLocation(this.meshProg, "uCamPos"), camX, camY, camZ);
      const shaderMode = this.mode === "depth" ? 1 : (this.mode === "wireframe" ? 2 : 0);
      gl.uniform1i(gl.getUniformLocation(this.meshProg, "uMode"), shaderMode);
      gl.bindVertexArray(this.meshBuffers.vao);
      gl.drawElements(gl.TRIANGLES, this.meshBuffers.indexCount, gl.UNSIGNED_INT, 0);
    }

    // 3. Wireframe overlay
    if (this.wireBuffers && this.mode === "wireframe") {
      gl.useProgram(this.lineProg);
      gl.uniformMatrix4fv(gl.getUniformLocation(this.lineProg, "uMvp"), false, mvp);
      gl.uniform1f(gl.getUniformLocation(this.lineProg, "uAlpha"), 0.62);
      gl.uniform1i(gl.getUniformLocation(this.lineProg, "uCirclePoint"), 0);
      gl.bindVertexArray(this.wireBuffers.vao);
      gl.drawArrays(gl.LINES, 0, this.wireBuffers.count);
    }

    // 4. Point cloud splats (shown during live scanning OR in points inspection mode)
    if (this.pointBuffers && (this.mode === "points" || !this.meshBuffers)) {
      gl.useProgram(this.lineProg);
      gl.uniformMatrix4fv(gl.getUniformLocation(this.lineProg, "uMvp"), false, mvp);
      gl.uniform1f(gl.getUniformLocation(this.lineProg, "uAlpha"), 0.94);
      gl.uniform1f(gl.getUniformLocation(this.lineProg, "uPointSize"), Math.max(2.5, 3.4 * dpr));
      gl.uniform1i(gl.getUniformLocation(this.lineProg, "uCirclePoint"), 1);
      gl.bindVertexArray(this.pointBuffers.vao);
      gl.drawArrays(gl.POINTS, 0, this.pointBuffers.count);
    }

    // 5. Metric caliper box
    if (this.showCaliper && this.caliperBuffers && this.meshBuffers) {
      gl.useProgram(this.lineProg);
      gl.uniformMatrix4fv(gl.getUniformLocation(this.lineProg, "uMvp"), false, mvp);
      gl.uniform1f(gl.getUniformLocation(this.lineProg, "uAlpha"), 0.40);
      gl.uniform1i(gl.getUniformLocation(this.lineProg, "uCirclePoint"), 0);
      gl.bindVertexArray(this.caliperBuffers.vao);
      gl.drawArrays(gl.LINES, 0, this.caliperBuffers.count);
    }

    // 6. Active scanner camera frustum cone during scanning
    if (this.frustumBuffers) {
      gl.useProgram(this.lineProg);
      gl.uniformMatrix4fv(gl.getUniformLocation(this.lineProg, "uMvp"), false, mvp);
      gl.uniform1f(gl.getUniformLocation(this.lineProg, "uAlpha"), 0.95);
      gl.uniform1i(gl.getUniformLocation(this.lineProg, "uCirclePoint"), 0);
      gl.bindVertexArray(this.frustumBuffers.vao);
      gl.drawArrays(gl.LINES, 0, this.frustumBuffers.count);
    }

    gl.bindVertexArray(null);
  }

  startLoop() {
    const loop = () => {
      this.render();
      this.rafId = requestAnimationFrame(loop);
    };
    this.rafId = requestAnimationFrame(loop);
  }

  destroy() {
    if (this.rafId) cancelAnimationFrame(this.rafId);
  }
}

/**
 * Renders the 2D live raw sensor depth feed (Honor 3D ToF IR depth map or Quest 3 stereo disparity map)
 * into a small calibration PiP canvas with a center millimeter reticle.
 */
export function drawSensorDepthFeed(canvas, frame, isQuest) {
  if (!canvas || !frame) return;
  const ctx = canvas.getContext("2d");
  if (!ctx) return;

  const w = frame.width;
  const h = frame.height;
  if (canvas.width !== w || canvas.height !== h) {
    canvas.width = w;
    canvas.height = h;
  }

  const img = ctx.createImageData(w, h);
  const out = img.data;
  const depth = frame.depthMeters;
  const minD = isQuest ? 0.34 : 0.24;
  const maxD = isQuest ? 0.72 : 0.56;

  for (let i = 0; i < w * h; i++) {
    const d = depth[i];
    const p = i * 4;
    if (d <= 0.05) {
      out[p] = 17; out[p + 1] = 20; out[p + 2] = 24; out[p + 3] = 255;
      continue;
    }
    const t = Math.max(0, Math.min(1, 1 - (d - minD) / (maxD - minD)));
    // Warm optical IR copper scale for Honor ToF; cool slate-copper for Quest Stereo
    if (isQuest) {
      out[p] = Math.round(32 + t * 195);
      out[p + 1] = Math.round(62 + t * 124);
      out[p + 2] = Math.round(86 + t * 62);
    } else {
      out[p] = Math.round(44 + t * 204);
      out[p + 1] = Math.round(30 + t * 136);
      out[p + 2] = Math.round(24 + t * 68);
    }
    out[p + 3] = 255;
  }
  ctx.putImageData(img, 0, 0);

  // Draw crisp 1px optical center reticle
  const cx = Math.floor(w / 2);
  const cy = Math.floor(h / 2);
  ctx.strokeStyle = "rgba(236, 239, 242, 0.72)";
  ctx.lineWidth = 1;
  ctx.beginPath();
  ctx.moveTo(cx - 6, cy); ctx.lineTo(cx - 2, cy);
  ctx.moveTo(cx + 2, cy); ctx.lineTo(cx + 6, cy);
  ctx.moveTo(cx, cy - 6); ctx.lineTo(cx, cy - 2);
  ctx.moveTo(cx, cy + 2); ctx.lineTo(cx, cy + 6);
  ctx.stroke();
}
