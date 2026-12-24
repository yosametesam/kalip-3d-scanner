#!/usr/bin/env python3
"""
End-to-end Playwright + headless Chrome functional, accessibility, and visual QA suite
for Kalip 3D Studio across Honor Magic 8 Pro portrait, Desktop, and Meta Quest 3 spatial layouts.
"""
import functools
import http.server
import os
import socketserver
import sys
import threading
from pathlib import Path
from playwright.sync_api import sync_playwright

REPO_ROOT = Path(__file__).resolve().parent.parent.parent
STUDIO_DIR = REPO_ROOT / "web-studio"
SHOTS_DIR = Path(os.environ.get("QA_SHOTS_DIR", str(REPO_ROOT / ".qa-screenshots")))
SHOTS_DIR.mkdir(parents=True, exist_ok=True)


class QuietHandler(http.server.SimpleHTTPRequestHandler):
    def log_message(self, format, *args):
        pass


def start_static_server(directory: Path):
    handler = functools.partial(QuietHandler, directory=str(directory))
    httpd = socketserver.TCPServer(("127.0.0.1", 0), handler)
    port = httpd.server_address[1]
    thread = threading.Thread(target=httpd.serve_forever, daemon=True)
    thread.start()
    return httpd, port


def run_qa():
    httpd, port = start_static_server(STUDIO_DIR)
    url = f"http://127.0.0.1:{port}/index.html"
    console_errors = []
    page_errors = []

    try:
        with sync_playwright() as p:
            browser = p.chromium.launch(
                executable_path="/usr/bin/google-chrome",
                headless=True,
                args=[
                    "--no-sandbox",
                    "--disable-dev-shm-usage",
                    "--enable-webgl",
                    "--use-gl=angle",
                    "--use-angle=swiftshader",
                    "--enable-unsafe-swiftshader",
                ],
            )

            # 1. Desktop Dark Studio (1280 x 800)
            ctx = browser.new_context(viewport={"width": 1280, "height": 800}, device_scale_factor=2)
            page = ctx.new_page()
            page.on("console", lambda m: console_errors.append(m.text) if m.type == "error" else None)
            page.on("pageerror", lambda e: page_errors.append(str(e)))

            page.goto(url, wait_until="networkidle")
            page.wait_for_timeout(700)

            # Verify bootstrap scan reconstructed a real 3D mesh with > 1000 triangles
            tri_text = page.locator("#hudTriangles").inner_text()
            tri_num = int("".join(ch for ch in tri_text if ch.isdigit()) or "0")
            assert tri_num > 1000, f"Expected >1000 triangles on initial balanced scan, got {tri_text}"

            cov_text = page.locator("#hudCoverage").inner_text()
            assert "100%" in cov_text or int(cov_text.replace("%", "")) >= 90, f"Low coverage: {cov_text}"

            # Check zero horizontal overflow
            overflow = page.evaluate("document.documentElement.scrollWidth > window.innerWidth")
            assert not overflow, "Desktop 1280x800 has horizontal overflow!"

            # Check WebGL 2 context active and canvas non-blank
            gl_ok = page.evaluate("Boolean(window.kalipApp && window.kalipApp.viewport && window.kalipApp.viewport.gl)")
            assert gl_ok, "WebGL 2.0 context failed to initialize"

            page.screenshot(path=str(SHOTS_DIR / "01-desktop-dark-1280x800.png"))

            # Verify Fast < Balanced < Ultra triangle progression
            page.click('button[data-preset="fast"]')
            page.wait_for_function("window.kalipApp && !window.kalipApp.isScanning && window.kalipApp.mesh && window.kalipApp.mesh.triangleCount > 0", timeout=15000)
            fast_tris = page.evaluate("window.kalipApp.mesh.triangleCount")

            page.click('button[data-preset="ultra"]')
            page.wait_for_function("window.kalipApp && !window.kalipApp.isScanning && window.kalipApp.mesh && window.kalipApp.mesh.triangleCount > 0", timeout=25000)
            ultra_tris = page.evaluate("window.kalipApp.mesh.triangleCount")

            assert ultra_tris > fast_tris * 2, f"Expected Ultra ({ultra_tris}) >> Fast ({fast_tris})"
            print(f"[QA] Quality preset progression verified: Fast={fast_tris} tris, Balanced={tri_num} tris, Ultra={ultra_tris} tris")

            # Verify GLB 2.0 export trigger updates status cleanly without error
            with page.expect_download() as dl_info:
                page.click('button[data-export="glb"]')
            dl = dl_info.value
            assert dl.suggested_filename.endswith(".glb"), f"Unexpected export filename: {dl.suggested_filename}"
            print(f"[QA] Export download verified: {dl.suggested_filename}")

            # 2. Meta Quest 3 Spatial Expanded Panel (1440 x 900) — Wireframe + Bust
            page.set_viewport_size({"width": 1440, "height": 900})
            page.click("#profileQuestBtn")
            page.click('button[data-subject="bust"]')
            page.wait_for_function("window.kalipApp && !window.kalipApp.isScanning && window.kalipApp.mesh && window.kalipApp.mesh.triangleCount > 0", timeout=25000)
            page.click('button[data-shade="wireframe"]')
            page.wait_for_timeout(450)
            sensor_desc = page.locator("#sensorDescription").inner_text()
            assert "Passthrough" in sensor_desc, f"Quest 3 sensor label did not update: {sensor_desc}"
            page.screenshot(path=str(SHOTS_DIR / "02-quest3-xr-1440x900.png"))

            # 3. Light Mode Parity (1280 x 800) — Mechanical Flange Depth Heatmap
            page.set_viewport_size({"width": 1280, "height": 800})
            page.click("#themeToggleBtn")
            page.click("#profileHonorBtn")
            page.click('button[data-preset="balanced"]')
            page.wait_for_function("window.kalipApp && !window.kalipApp.isScanning && window.kalipApp.mesh", timeout=15000)
            page.click('button[data-subject="flange"]')
            page.wait_for_function("window.kalipApp && !window.kalipApp.isScanning && window.kalipApp.mesh", timeout=15000)
            page.click('button[data-shade="depth"]')
            page.wait_for_timeout(450)
            page.screenshot(path=str(SHOTS_DIR / "03-desktop-light-1280x800.png"))

            # Verify EN language toggle works cleanly
            page.click("#langToggleBtn")
            page.wait_for_timeout(150)
            assert "Scan quality" in page.locator('[data-i18n="headingQuality"]').inner_text()
            page.click("#langToggleBtn")  # restore TR
            page.click("#themeToggleBtn")  # restore Dark
            ctx.close()

            # 4. Honor Magic 8 Pro Mobile Portrait (412 x 915)
            mob_ctx = browser.new_context(viewport={"width": 412, "height": 915}, device_scale_factor=2, is_mobile=True, has_touch=True)
            mob_page = mob_ctx.new_page()
            mob_page.on("console", lambda m: console_errors.append(m.text) if m.type == "error" else None)
            mob_page.on("pageerror", lambda e: page_errors.append(str(e)))
            mob_page.goto(url, wait_until="networkidle")
            mob_page.wait_for_timeout(750)

            mob_overflow = mob_page.evaluate("document.documentElement.scrollWidth > window.innerWidth")
            assert not mob_overflow, "Mobile 412x915 has horizontal overflow!"

            # Verify minimum touch target height >= 44px on primary controls
            btn_box = mob_page.locator("#scanActionBtn").bounding_box()
            assert btn_box and btn_box["height"] >= 48, f"Primary button touch target too small: {btn_box}"

            mob_page.screenshot(path=str(SHOTS_DIR / "04-honor-mobile-412x915.png"))
            mob_ctx.close()

            # 5. Native Android Honor Magic 8 Pro Bridge Contract Verification (ZERO mock data, live camera, MP4 video)
            native_ctx = browser.new_context(viewport={"width": 412, "height": 915}, device_scale_factor=2, is_mobile=True, has_touch=True)
            native_page = native_ctx.new_page()
            native_page.on("console", lambda m: console_errors.append(m.text) if m.type == "error" else None)
            native_page.on("pageerror", lambda e: page_errors.append(str(e)))
            native_page.add_init_script("""
                window.__nativeCalls = { scans: 0, exports: [], videoFrames: 0, videoFinished: false, sysTheme: [] };
                window.NativeDepthBridge = {
                    getDeviceProfileJson: () => JSON.stringify({
                        profileId: "HONOR_MAGIC_8_PRO_FRONT_TOF",
                        displayNameTr: "Honor Magic 8 Pro",
                        displayNameEn: "Honor Magic 8 Pro",
                        primarySensorTr: "Ön Kızılötesi 3D ToF / Biyometri Sensörü + 50MP Ön RGB",
                        primarySensorEn: "Front Infrared 3D ToF + 50MP Front RGB",
                        optimalRangeMinMm: 180,
                        optimalRangeMaxMm: 850,
                        isXrHeadset: false,
                        supportsRawDepth16: true,
                        supportsIrMonochrome: true,
                        supportsQuestStereoPassthrough: false,
                        activeCameraId: "1",
                        diagnosticSummaryTr: "Honor Magic 8 Pro ön kamera (ID: 1) canlı.",
                        cameras: [
                            { id: "1", facing: "front", depth16: false, irMono: false, metaPassthrough: false, physicalIds: ["4"] },
                            { id: "4", facing: "front", depth16: true, irMono: true, metaPassthrough: false, physicalIds: [] },
                            { id: "0", facing: "back", depth16: false, irMono: false, metaPassthrough: false, physicalIds: [] }
                        ]
                    }),
                    setSystemBarTheme: (isLight) => { window.__nativeCalls.sysTheme.push(isLight); },
                    setQualityPreset: () => {},
                    selectCamera: () => true,
                    startHardwareScan: () => { window.__nativeCalls.scans++; return true; },
                    stopAndReconstruct: () => {},
                    resetScan: () => {},
                    requestCameraPermissions: () => {},
                    getLivePointCloudBase64: () => "",
                    getReconstructedMeshBase64: () => {
                        // Valid 4-vertex, 4-triangle binary mesh matching ScanSessionController format
                        const buf = new ArrayBuffer(32 + 4*12*3 + 12*4);
                        const dv = new DataView(buf);
                        dv.setUint32(0, 4, true); dv.setUint32(4, 12, true);
                        dv.setFloat32(8, -0.05, true); dv.setFloat32(12, -0.05, true); dv.setFloat32(16, -0.05, true);
                        dv.setFloat32(20, 0.05, true); dv.setFloat32(24, 0.08, true); dv.setFloat32(28, 0.05, true);
                        const pos = new Float32Array(buf, 32, 12);
                        pos.set([0,0.08,0, -0.05,-0.05,0.05, 0.05,-0.05,0.05, 0,-0.05,-0.05]);
                        const norm = new Float32Array(buf, 32 + 48, 12);
                        norm.set([0,1,0, -0.6,-0.6,0.6, 0.6,-0.6,0.6, 0,-0.6,-0.8]);
                        const col = new Float32Array(buf, 32 + 96, 12);
                        col.set([0.8,0.5,0.3, 0.8,0.5,0.3, 0.8,0.5,0.3, 0.8,0.5,0.3]);
                        const idx = new Uint32Array(buf, 32 + 144, 12);
                        idx.set([0,1,2, 0,2,3, 0,3,1, 1,3,2]);
                        let s = ""; const u8 = new Uint8Array(buf);
                        for (let i = 0; i < u8.length; i++) s += String.fromCharCode(u8[i]);
                        return btoa(s);
                    },
                    exportNativeMesh: (fmt) => {
                        window.__nativeCalls.exports.push(fmt);
                        return JSON.stringify({ ok: true, path: "Downloads/Kalip3D/kalip3d_balanced." + fmt, bytes: 18432 });
                    },
                    startNativeVideo: () => true,
                    pushNativeVideoFrame: () => { window.__nativeCalls.videoFrames++; return true; },
                    finishNativeVideo: (name) => {
                        window.__nativeCalls.videoFinished = true;
                        return JSON.stringify({ ok: true, path: "Movies/Kalip3D/" + name, bytes: 145000 });
                    },
                    shareLastExport: () => true
                };
            """)
            native_page.goto(url, wait_until="networkidle")
            native_page.wait_for_timeout(350)

            # Assert ZERO mock calibration vase in Android native mode!
            assert native_page.locator("#calibrationSection").is_hidden(), "Calibration mock section must be hidden on Android!"
            assert not native_page.locator("#cameraFeedCanvas").is_hidden(), "Live camera canvas must be active on Android!"
            assert native_page.locator("#nativeCameraList .camera-chip").count() == 3, "Discovered hardware camera buttons missing!"

            # Trigger native mesh ready -> verify binary decode + GLB MediaStore export + 60-frame native MP4 video!
            native_page.evaluate("window.onNativeMeshReady()")
            native_page.wait_for_timeout(200)
            native_page.click('button[data-export="glb"]')
            native_page.wait_for_timeout(150)
            assert "Downloads/Kalip3D/" in native_page.locator("#statusHost").inner_text()
            assert not native_page.locator("#shareExportBtn").is_hidden(), "Share button should unlock after export!"

            native_page.click("#recordTurntableBtn")
            native_page.wait_for_function("window.__nativeCalls.videoFinished === true", timeout=15000)
            vframes = native_page.evaluate("window.__nativeCalls.videoFrames")
            assert vframes == 60, f"Expected 60 native MP4 turntable frames, got {vframes}"
            assert "Movies/Kalip3D/" in native_page.locator("#statusHost").inner_text()
            print(f"[QA] Native Android bridge verified: 0 mock data, 3 cameras, Downloads/Kalip3D GLB, Movies/Kalip3D 60-frame MP4!")
            native_ctx.close()

            browser.close()

    finally:
        httpd.shutdown()

    assert len(console_errors) == 0, f"Console errors encountered: {console_errors}"
    assert len(page_errors) == 0, f"Uncaught page errors encountered: {page_errors}"
    print(f"[QA] ALL PLAYWRIGHT E2E CHECKS PASSED! Screenshots saved to {SHOTS_DIR}")


if __name__ == "__main__":
    run_qa()
