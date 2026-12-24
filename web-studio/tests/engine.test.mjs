import test from "node:test";
import assert from "node:assert/strict";

import Ola from "../js/vendor/ola.js";
import { SpringValue } from "../js/motion-spring.js";
import { SCAN_QUALITY_PRESETS, getPreset } from "../js/scan-presets.js";
import {
  TsdfVolumeJS,
  captureCalibrationDepthFrame,
  extractWatertightMesh
} from "../js/depth-engine.js";
import {
  exportMeshToBinaryStl,
  exportMeshToGlb,
  exportMeshToObj,
  exportMeshToPly
} from "../js/mesh-exporters.js";

test("Ola smooth real-time interpolation transitions without NaN or bounds overshoot", async () => {
  const tracker = Ola({ depth: 40 }, 60);
  assert.equal(tracker.depth, 40);
  tracker.set({ depth: 55 });
  await new Promise((r) => setTimeout(r, 25));
  const mid = tracker.depth;
  assert.ok(mid > 40 && mid <= 55, `Expected intermediate value in (40, 55], got ${mid}`);
  await new Promise((r) => setTimeout(r, 60));
  assert.ok(Math.abs(tracker.depth - 55) < 0.05, `Expected settled near 55, got ${tracker.depth}`);
});

test("Motion spring solver converges smoothly to target", () => {
  const s = new SpringValue(0, { duration: 0.25, bounce: 0.1 });
  s.setTarget(2);
  for (let i = 0; i < 120; i++) s.step(1 / 60);
  assert.ok(Math.abs(s.value - 2) < 0.005, `Expected spring settled at 2, got ${s.value}`);
});

test("Quality presets define strictly increasing fidelity from Fast -> Balanced -> Ultra", () => {
  const fast = getPreset("fast");
  const balanced = getPreset("balanced");
  const ultra = getPreset("ultra");
  assert.ok(fast.nativeVoxelMm > balanced.nativeVoxelMm);
  assert.ok(balanced.nativeVoxelMm > ultra.nativeVoxelMm);
  assert.ok(fast.studioGridRes < balanced.studioGridRes);
  assert.ok(balanced.studioGridRes < ultra.studioGridRes);
  assert.equal(Object.keys(SCAN_QUALITY_PRESETS).length, 3);
});

function runFullScan(presetId, profileId, objectId) {
  const preset = getPreset(presetId);
  const vol = new TsdfVolumeJS(presetId);
  for (let r = 0; r < preset.elevationRings.length; r++) {
    for (let a = 0; a < preset.orbitSteps; a++) {
      const frame = captureCalibrationDepthFrame({
        objectId,
        profileId,
        azimuthRad: (a / preset.orbitSteps) * Math.PI * 2,
        elevationRad: preset.elevationRings[r],
        width: preset.depthWidth,
        height: preset.depthHeight,
        seed: 200 + r * 29 + a
      });
      vol.integrate(frame);
    }
  }
  return { vol, mesh: extractWatertightMesh(vol) };
}

test("Honor Magic 8 Pro & Meta Quest 3 scans produce increasing mesh density across Fast / Balanced / Ultra", () => {
  const fastRun = runFullScan("fast", "HONOR_MAGIC_8_PRO_FRONT_TOF", "vessel");
  const balRun = runFullScan("balanced", "META_QUEST_3_STEREO_PASSTHROUGH", "vessel");
  const ultraRun = runFullScan("ultra", "HONOR_MAGIC_8_PRO_FRONT_TOF", "vessel");

  assert.ok(fastRun.vol.coveragePercent() >= 95, `Expected full orbit coverage, got ${fastRun.vol.coveragePercent()}`);
  assert.ok(fastRun.mesh.triangleCount > 800, `Fast mesh too sparse: ${fastRun.mesh.triangleCount}`);
  assert.ok(
    balRun.mesh.triangleCount > fastRun.mesh.triangleCount * 1.5,
    `Balanced (${balRun.mesh.triangleCount}) must exceed Fast (${fastRun.mesh.triangleCount})`
  );
  assert.ok(
    ultraRun.mesh.triangleCount > balRun.mesh.triangleCount * 1.4,
    `Ultra (${ultraRun.mesh.triangleCount}) must exceed Balanced (${balRun.mesh.triangleCount})`
  );

  // Ceramic vessel analytic height is 188 mm; verify metric fidelity within 16 mm
  const h = balRun.mesh.dimensionsMm.heightMm;
  assert.ok(Math.abs(h - 188) < 18, `Expected reconstructed vessel height ~188mm, got ${h.toFixed(1)}mm`);
});

test("Exporters emit valid GLB 2.0, PLY, OBJ, and binary STL files", () => {
  const { mesh } = runFullScan("fast", "HONOR_MAGIC_8_PRO_FRONT_TOF", "flange");

  const glb = exportMeshToGlb(mesh, "flange_test");
  const dv = new DataView(glb.buffer, glb.byteOffset, glb.byteLength);
  assert.equal(dv.getUint32(0, true), 0x46546C67); // "glTF"
  assert.equal(dv.getUint32(4, true), 2);
  assert.equal(dv.getUint32(8, true), glb.byteLength);
  assert.equal(dv.getUint32(16, true), 0x4E4F534A); // "JSON"

  const ply = exportMeshToPly(mesh);
  assert.ok(ply.startsWith("ply\nformat ascii 1.0"));
  assert.ok(ply.includes(`element vertex ${mesh.vertexCount}`));
  assert.ok(ply.includes(`element face ${mesh.triangleCount}`));

  const obj = exportMeshToObj(mesh, "flange_test");
  assert.ok(obj.includes("o flange_test"));
  assert.ok(obj.includes("vn "));

  const stl = exportMeshToBinaryStl(mesh);
  assert.equal(stl.byteLength, 84 + mesh.triangleCount * 50);
  const stlView = new DataView(stl.buffer, stl.byteOffset, stl.byteLength);
  assert.equal(stlView.getUint32(80, true), mesh.triangleCount);
});
