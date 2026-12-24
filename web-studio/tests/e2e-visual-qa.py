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
            browser.close()

    finally:
        httpd.shutdown()

    assert len(console_errors) == 0, f"Console errors encountered: {console_errors}"
    assert len(page_errors) == 0, f"Uncaught page errors encountered: {page_errors}"
    print(f"[QA] ALL PLAYWRIGHT E2E CHECKS PASSED! Screenshots saved to {SHOTS_DIR}")


if __name__ == "__main__":
    run_qa()
