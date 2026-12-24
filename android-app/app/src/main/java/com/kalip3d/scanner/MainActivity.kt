package com.kalip3d.scanner

import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.PackageManager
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
import android.widget.TextView
import com.kalip3d.scanner.bridge.NativeScannerBridge
import com.kalip3d.scanner.device.DeviceSensorRouter
import com.kalip3d.scanner.session.ScanSessionController
import com.kalip3d.scanner.ui.DesignTokens

/**
 * Single adaptive Android Activity supporting:
 *  - Honor Magic 8 Pro (Android 16 compact phone, front 3D ToF / IR biometric depth + 50MP front RGB + rear switching)
 *  - Meta Quest 3 / 3S (Horizon OS v74+ expanded spatial panel, dual stereo Passthrough Camera2 + Environment Depth)
 *
 * Applies systemBars + displayCutout + ime WindowInsets as real layout margins on the WebView
 * inside a dark FrameLayout, calls configureSystemBars strictly AFTER setContentView,
 * and starts the hardware camera gracefully on a single serialized path after first paint.
 */
class MainActivity : Activity() {

    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: WebView
    private lateinit var sessionController: ScanSessionController
    private lateinit var nativeBridge: NativeScannerBridge
    private var pageLoaded = false

    companion object {
        private const val REQ_SENSOR_PERMISSIONS = 3008
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            val hardwareConfig = DeviceSensorRouter.inspectDevice(this)
            sessionController = ScanSessionController(
                context = this,
                hardwareConfig = hardwareConfig,
                onTelemetryUpdate = { _ ->
                    runOnUiThread {
                        if (::webView.isInitialized && ::nativeBridge.isInitialized && pageLoaded) {
                            try {
                                val js = "window.onNativeTelemetry && window.onNativeTelemetry(${nativeBridge.getTelemetryJson()});"
                                webView.evaluateJavascript(js, null)
                            } catch (_: Throwable) {}
                        }
                    }
                },
                onCameraPreviewFrame = { jpegBase64, depthBase64, medianMm, width, height ->
                    runOnUiThread {
                        if (::webView.isInitialized && pageLoaded) {
                            try {
                                val safeMm = if (medianMm.isFinite()) medianMm else 0f
                                val js = "window.onNativeCameraFrame && window.onNativeCameraFrame('$jpegBase64','$depthBase64',$safeMm,$width,$height);"
                                webView.evaluateJavascript(js, null)
                            } catch (_: Throwable) {}
                        }
                    }
                },
                onPointCloudUpdated = {
                    runOnUiThread {
                        if (::webView.isInitialized && pageLoaded) {
                            try {
                                webView.evaluateJavascript("window.onNativePointCloudReady && window.onNativePointCloudReady();", null)
                            } catch (_: Throwable) {}
                        }
                    }
                },
                onMeshReconstructed = {
                    runOnUiThread {
                        if (::webView.isInitialized && pageLoaded) {
                            try {
                                webView.evaluateJavascript("window.onNativeMeshReady && window.onNativeMeshReady();", null)
                            } catch (_: Throwable) {}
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
                        pageLoaded = true
                        rootContainer.postDelayed({
                            if (!isFinishing && !isDestroyed && hasCameraPermission()) {
                                sessionController.startLivePreview()
                            }
                        }, 180L)
                    }
                }
                addJavascriptInterface(nativeBridge, "NativeDepthBridge")
            }

            rootContainer.addView(webView)

            // Apply real layout margins to WebView so Chromium never draws behind status bar, cutout, or 3-button nav bar
            rootContainer.setOnApplyWindowInsetsListener { _, insets ->
                try {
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

                    val lp = webView.layoutParams as? FrameLayout.LayoutParams
                    if (lp != null && (lp.leftMargin != left || lp.topMargin != top || lp.rightMargin != right || lp.bottomMargin != bottom)) {
                        lp.setMargins(left, top, right, bottom)
                        webView.layoutParams = lp
                    }
                } catch (_: Throwable) {}
                insets
            }

            setContentView(rootContainer)
            // Configure system bars strictly AFTER setContentView so DecorView is initialized on Android 15/16
            configureSystemBars(isLight = false)
            rootContainer.requestApplyInsets()

            webView.loadUrl("file:///android_asset/studio/index.html")
            requestNeededSensorPermissions()
        } catch (t: Throwable) {
            showStartupFallbackError(t)
        }
    }

    private fun showStartupFallbackError(t: Throwable) {
        val tv = TextView(this).apply {
            setBackgroundColor(DesignTokens.Dark.surfaceCanvas)
            setTextColor(DesignTokens.Dark.textPrimary)
            setPadding(48, 120, 48, 80)
            textSize = 14f
            text = "Kalıp 3D başlatma hatası:\n${t.javaClass.simpleName}: ${t.message}\n\n${t.stackTraceToString().take(900)}"
        }
        setContentView(tv)
    }

    private fun configureSystemBars(isLight: Boolean) {
        try {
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
        } catch (_: Throwable) {
            // Never crash startup on OEM-specific WindowInsetsController behavior
        }
    }

    private fun hasCameraPermission(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
            checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestNeededSensorPermissions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        if (!::sessionController.isInitialized) return
        val missing = sessionController.hardwareConfig.requiredRuntimePermissions.filter { perm ->
            checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), REQ_SENSOR_PERMISSIONS)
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
            if (cameraOk && ::sessionController.isInitialized) {
                rootContainer.postDelayed({
                    if (!isFinishing && !isDestroyed) sessionController.startLivePreview()
                }, 120L)
            }
            if (::webView.isInitialized && pageLoaded) {
                webView.evaluateJavascript(
                    "window.onNativePermissionResult && window.onNativePermissionResult($cameraOk);",
                    null
                )
            }
        }
    }

    @Deprecated("Handled alongside predictive back")
    override fun onBackPressed() {
        if (::webView.isInitialized && pageLoaded) {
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
        if (::sessionController.isInitialized) sessionController.pauseCamera()
        if (::webView.isInitialized) webView.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::webView.isInitialized) webView.onResume()
        if (pageLoaded && hasCameraPermission() && ::sessionController.isInitialized) {
            rootContainer.postDelayed({
                if (!isFinishing && !isDestroyed) sessionController.startLivePreview()
            }, 150L)
        }
    }

    override fun onDestroy() {
        if (::sessionController.isInitialized) sessionController.shutdown()
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }
}
