package com.kalip3d.scanner

import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.kalip3d.scanner.bridge.NativeScannerBridge
import com.kalip3d.scanner.device.DeviceSensorRouter
import com.kalip3d.scanner.session.ScanSessionController
import com.kalip3d.scanner.ui.DesignTokens

/**
 * Single adaptive Android Activity supporting:
 *  - Honor Magic 8 Pro (Android 16 compact phone, front 3D ToF / IR biometric depth + 50MP front RGB + rear fallback)
 *  - Meta Quest 3 / 3S (Horizon OS v74+ expanded spatial panel, dual stereo Passthrough Camera2 + Environment Depth)
 *
 * Wraps the WebView inside a dark FrameLayout and applies systemBars + displayCutout + ime
 * WindowInsets as REAL layout margins on the WebView (never WebView.setPadding which Chromium ignores),
 * eliminating top status-bar/notch and bottom 3-button navigation bar overlaps completely.
 */
class MainActivity : Activity() {

    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: WebView
    private lateinit var sessionController: ScanSessionController
    private lateinit var nativeBridge: NativeScannerBridge

    companion object {
        private const val REQ_SENSOR_PERMISSIONS = 3008
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        configureSystemBars(isLight = false)

        val hardwareConfig = DeviceSensorRouter.inspectDevice(this)
        sessionController = ScanSessionController(
            context = this,
            hardwareConfig = hardwareConfig,
            onTelemetryUpdate = { _ ->
                runOnUiThread {
                    if (::webView.isInitialized) {
                        val js = "window.onNativeTelemetry && window.onNativeTelemetry(${nativeBridge.getTelemetryJson()});"
                        webView.evaluateJavascript(js, null)
                    }
                }
            },
            onCameraPreviewFrame = { jpegBase64, depthBase64, medianMm, width, height ->
                runOnUiThread {
                    if (::webView.isInitialized) {
                        val js = "window.onNativeCameraFrame && window.onNativeCameraFrame('$jpegBase64','$depthBase64',$medianMm,$width,$height);"
                        webView.evaluateJavascript(js, null)
                    }
                }
            },
            onPointCloudUpdated = {
                runOnUiThread {
                    if (::webView.isInitialized) {
                        webView.evaluateJavascript("window.onNativePointCloudReady && window.onNativePointCloudReady();", null)
                    }
                }
            },
            onMeshReconstructed = {
                runOnUiThread {
                    if (::webView.isInitialized) {
                        webView.evaluateJavascript("window.onNativeMeshReady && window.onNativeMeshReady();", null)
                    }
                }
            }
        )

        nativeBridge = NativeScannerBridge(
            context = this,
            session = sessionController,
            requestPermissionsCallback = { runOnUiThread { requestNeededSensorPermissions() } },
            updateSystemBarThemeCallback = { isLight -> runOnUiThread { configureSystemBars(isLight) } }
        )

        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(DesignTokens.Dark.surfaceCanvas)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        webView = WebView(this).apply {
            setBackgroundColor(DesignTokens.Dark.surfaceCanvas)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            @Suppress("DEPRECATION")
            settings.allowFileAccessFromFileURLs = true
            @Suppress("DEPRECATION")
            settings.allowUniversalAccessFromFileURLs = false
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.mediaPlaybackRequiresUserGesture = false

            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val uri = request?.url ?: return true
                    return uri.scheme != "file"
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (hasCameraPermission()) {
                        sessionController.startLivePreview()
                    }
                }
            }
            addJavascriptInterface(nativeBridge, "NativeDepthBridge")
        }

        rootContainer.addView(webView)

        // Apply real layout margins to WebView so Chromium NEVER renders behind status bar, cutout, or 3-button nav bar!
        rootContainer.setOnApplyWindowInsetsListener { _, insets ->
            val left: Int
            val top: Int
            val right: Int
            val bottom: Int
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sys = insets.getInsets(
                    WindowInsets.Type.systemBars() or
                        WindowInsets.Type.displayCutout() or
                        WindowInsets.Type.ime()
                )
                left = sys.left
                top = sys.top
                right = sys.right
                bottom = sys.bottom
            } else {
                @Suppress("DEPRECATION")
                left = insets.systemWindowInsetLeft
                @Suppress("DEPRECATION")
                top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                right = insets.systemWindowInsetRight
                @Suppress("DEPRECATION")
                bottom = insets.systemWindowInsetBottom
            }

            val lp = webView.layoutParams as FrameLayout.LayoutParams
            if (lp.leftMargin != left || lp.topMargin != top || lp.rightMargin != right || lp.bottomMargin != bottom) {
                lp.setMargins(left, top, right, bottom)
                webView.layoutParams = lp
            }
            insets
        }

        setContentView(rootContainer)
        rootContainer.requestApplyInsets()
        webView.loadUrl("file:///android_asset/studio/index.html")
        requestNeededSensorPermissions()
    }

    private fun configureSystemBars(isLight: Boolean) {
        val bg = if (isLight) DesignTokens.Light.surfaceCanvas else DesignTokens.Dark.surfaceCanvas
        if (::rootContainer.isInitialized) rootContainer.setBackgroundColor(bg)
        @Suppress("DEPRECATION")
        window.statusBarColor = bg
        @Suppress("DEPRECATION")
        window.navigationBarColor = bg
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            val appearance = if (isLight) mask else 0
            window.insetsController?.setSystemBarsAppearance(appearance, mask)
        }
    }

    private fun hasCameraPermission(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
            checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestNeededSensorPermissions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val missing = sessionController.hardwareConfig.requiredRuntimePermissions.filter { perm ->
            checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), REQ_SENSOR_PERMISSIONS)
        } else {
            sessionController.startLivePreview()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_SENSOR_PERMISSIONS) {
            val cameraOk = hasCameraPermission()
            if (cameraOk) {
                sessionController.startLivePreview()
            }
            if (::webView.isInitialized) {
                webView.evaluateJavascript(
                    "window.onNativePermissionResult && window.onNativePermissionResult($cameraOk);",
                    null
                )
            }
        }
    }

    @Deprecated("Handled alongside predictive back")
    override fun onBackPressed() {
        if (::webView.isInitialized) {
            webView.evaluateJavascript(
                "(function(){ return window.handleAndroidBack ? window.handleAndroidBack() : false; })()"
            ) { handled ->
                if (handled != "true") {
                    finish()
                }
            }
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onPause() {
        super.onPause()
        sessionController.pauseCamera()
        if (::webView.isInitialized) webView.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::webView.isInitialized) webView.onResume()
        if (hasCameraPermission()) {
            sessionController.startLivePreview()
        }
    }

    override fun onDestroy() {
        sessionController.shutdown()
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }
}
