package com.kalip3d.scanner

import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.kalip3d.scanner.bridge.NativeScannerBridge
import com.kalip3d.scanner.device.DeviceSensorRouter
import com.kalip3d.scanner.session.ScanSessionController
import com.kalip3d.scanner.ui.DesignTokens

/**
 * Single adaptive Android Activity supporting both:
 *  - Honor Magic 8 Pro (Android 16 compact phone, front 3D ToF / IR biometric depth camera)
 *  - Meta Quest 3 / 3S (Horizon OS v74+ expanded spatial panel, dual stereo Passthrough Camera2 + Environment Depth)
 *
 * Implements Android 15/16 edge-to-edge window insets, transparent system bars,
 * predictive/system Back handling, and zero-external-network bundled 3D studio rendering.
 */
class MainActivity : Activity() {

    private lateinit var webView: WebView
    private lateinit var sessionController: ScanSessionController
    private lateinit var nativeBridge: NativeScannerBridge

    companion object {
        private const val REQ_SENSOR_PERMISSIONS = 3008
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        configureEdgeToEdge()

        val hardwareConfig = DeviceSensorRouter.inspectDevice(this)
        sessionController = ScanSessionController(
            context = this,
            hardwareConfig = hardwareConfig,
            onTelemetryUpdate = { snapshot ->
                runOnUiThread {
                    if (::webView.isInitialized) {
                        val js = "window.onNativeTelemetry && window.onNativeTelemetry(${nativeBridge.getTelemetryJson()});"
                        webView.evaluateJavascript(js, null)
                    }
                }
            }
        )

        nativeBridge = NativeScannerBridge(
            context = this,
            session = sessionController,
            requestPermissionsCallback = { runOnUiThread { requestNeededSensorPermissions() } }
        )

        webView = WebView(this).apply {
            setBackgroundColor(DesignTokens.Dark.surfaceCanvas)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.allowFileAccessFromFileURLs = true
            settings.allowUniversalAccessFromFileURLs = false
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.mediaPlaybackRequiresUserGesture = false

            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val uri = request?.url ?: return true
                    // Keep navigation strictly within local bundled studio assets
                    return uri.scheme != "file"
                }
            }
            addJavascriptInterface(nativeBridge, "NativeDepthBridge")
        }

        // Honor edge-to-edge status bar, display cutout (Honor front 3D ToF pill!), and navigation bar insets
        webView.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sys = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                view.setPadding(sys.left, sys.top, sys.right, sys.bottom)
            }
            insets
        }

        setContentView(webView)
        webView.loadUrl("file:///android_asset/studio/index.html")
        requestNeededSensorPermissions()
    }

    private fun configureEdgeToEdge() {
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

    private fun requestNeededSensorPermissions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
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
        if (requestCode == REQ_SENSOR_PERMISSIONS && ::webView.isInitialized) {
            val allGranted = grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
            webView.evaluateJavascript(
                "window.onNativePermissionResult && window.onNativePermissionResult($allGranted);",
                null
            )
        }
    }

    @Deprecated("Handled for backwards compatibility alongside system predictive back")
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
            super.onBackPressed()
        }
    }

    override fun onPause() {
        super.onPause()
        if (::webView.isInitialized) webView.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::webView.isInitialized) webView.onResume()
    }

    override fun onDestroy() {
        sessionController.shutdown()
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }
}
