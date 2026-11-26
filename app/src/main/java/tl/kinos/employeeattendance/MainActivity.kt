package tl.kinos.employeeattendance

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.net.http.SslError
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.ProfileStore
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.UUID
import java.io.ByteArrayInputStream

/**
 * Employee mobile entry shell.
 *
 * The app is a thin WebView host for the existing Django Employee area. It
 * reuses Django session authentication and CSRF protection; it does not store
 * passwords, inject secrets, or expose a JavaScript bridge.
 *
 * Security posture:
 *  - Only the exact configured backend origin (scheme + host + port) is loaded
 *    inside the authenticated WebView.
 *  - External links are opened in the system browser; the session cookie is
 *    never forwarded to non-trusted destinations.
 *  - No arbitrary JavaScript bridge is added.
 *  - TLS errors are not bypassed.
 *  - TLS trust follows the build's network security configuration.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var webContainer: FrameLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var errorContainer: View
    private lateinit var errorText: TextView
    private lateinit var retryButton: Button

    private lateinit var cameraPermissionLauncher: ActivityResultLauncher<String>
    private lateinit var locationPermissionLauncher: ActivityResultLauncher<String>

    /** WebView camera request waiting on the Android runtime permission dialog. */
    private var pendingCameraRequest: PermissionRequest? = null
    private var cameraPermissionInFlight = false

    /** WebView geolocation request waiting on the Android runtime permission dialog. */
    private var pendingLocationOrigin: String? = null
    private var pendingLocationCallback: GeolocationPermissions.Callback? = null
    private var locationPermissionInFlight = false

    private var trustedOrigin: TrustedOrigin? = null
    private var profile: String? = null
    private var settings: ServerSettings? = null
    private val supportsProfiles by lazy {
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        webContainer = findViewById(R.id.webContainer)
        progressBar = findViewById(R.id.progressBar)
        errorContainer = findViewById(R.id.errorContainer)
        errorText = findViewById(R.id.errorText)
        retryButton = findViewById(R.id.retryButton)

        retryButton.setOnClickListener { loadStartUrl() }
        val actions = findViewById<View>(R.id.serverActions)
        ViewCompat.setOnApplyWindowInsetsListener(actions) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right + (12 * resources.displayMetrics.density).toInt(), 0)
            insets
        }
        findViewById<Button>(R.id.serverSettingsButton).setOnClickListener {
            settings = ServerSettings(this, trustedOrigin, supportsProfiles, ::saveServer).also { it.show() }
        }

        // Runtime permission requests for the WebView camera/geolocation prompts.
        // Registered before the WebView loads so a prompt can never be missed.
        cameraPermissionLauncher = registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            cameraPermissionInFlight = false
            handleCameraPermissionResult(granted)
        }
        locationPermissionLauncher = registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            locationPermissionInFlight = false
            handleLocationPermissionResult(granted)
        }

        trustedOrigin = TrustedOrigin.fromConfig(BackendConfig.baseUrl(this))
        profile = BackendConfig.webProfile(this)
        handleBackNavigation()
        if (trustedOrigin == null || !installWebView(profile)) {
            loadStartUrl()
            return
        }

        val stateMatches = savedInstanceState?.getString("webOrigin") == trustedOrigin?.baseUrl &&
            savedInstanceState?.getString("webProfile") == profile
        if (savedInstanceState == null || !stateMatches || webView.restoreState(savedInstanceState) == null) {
            loadStartUrl()
        }
    }

    private fun prepareWebView(name: String?): WebView? {
        if (name != null && !supportsProfiles) return null
        val view = WebView(this)
        try {
            if (name != null) WebViewCompat.setProfile(view, name)
        } catch (_: IllegalStateException) {
            view.destroy()
            return null
        }
        return view
    }

    private fun installWebView(name: String?): Boolean {
        val view = prepareWebView(name) ?: return false
        useWebView(view)
        return true
    }

    private fun useWebView(view: WebView) {
        webView = view
        webContainer.addView(view, FrameLayout.LayoutParams(-1, -1))
        configureWebView()
    }

    private fun saveServer(candidate: TrustedOrigin, restoreDefault: Boolean): Boolean {
        if (candidate == trustedOrigin) {
            return restoreDefault && BackendConfig.restoreDefaultWithoutSwitch(this)
        }
        val newProfile = "attendance-" + UUID.randomUUID()
        val replacement = prepareWebView(newProfile) ?: return false
        if (!BackendConfig.setBaseUrl(this, candidate.takeUnless { restoreDefault }, newProfile)) {
            replacement.destroy()
            return false
        }
        val previousProfile = profile
        destroyWebView()
        trustedOrigin = candidate
        profile = newProfile
        useWebView(replacement)
        if (previousProfile == null) {
            clearLegacyBrowsingData()
        } else {
            // Profile deletion can be deferred by the provider. This profile is never reused.
            runCatching { ProfileStore.getInstance().deleteProfile(previousProfile) }
        }
        loadStartUrl()
        return true
    }

    private fun clearLegacyBrowsingData() {
        val storage = WebStorage.getInstance()
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
            WebStorageCompat.deleteBrowsingData(storage) {}
        } else {
            // The legacy profile is retired even if this provider cannot clear all of it.
            val cookies = CookieManager.getInstance()
            cookies.removeAllCookies { cookies.flush() }
            storage.deleteAllData()
            GeolocationPermissions.getInstance().clearAll()
        }
    }

    private fun destroyWebView() {
        if (!::webView.isInitialized) return
        pendingCameraRequest?.deny()
        pendingCameraRequest = null
        pendingLocationOrigin?.let { pendingLocationCallback?.invoke(it, false, false) }
        pendingLocationOrigin = null
        pendingLocationCallback = null
        webView.stopLoading()
        webView.webChromeClient = null
        webView.webViewClient = WebViewClient()
        webContainer.removeView(webView)
        webView.destroy()
    }

    private fun isTrusted(uri: Uri): Boolean = trustedOrigin?.matches(uri) == true

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        // Debug builds may be inspected via chrome://inspect (DevTools).
        // Never enabled in release builds.
        if (BuildConfig.DEBUG) {
            WebView.setWebContentsDebuggingEnabled(true)
        }

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            // Cookies are handled explicitly via CookieManager (session auth).
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            // Required for navigator.geolocation inside the WebView.
            setGeolocationEnabled(true)
        }

        // Persist the Django session cookie across app restarts.
        val cookies = if (profile == null) CookieManager.getInstance()
            else WebViewCompat.getProfile(webView).cookieManager
        cookies.setAcceptCookie(true)
        cookies.setAcceptThirdPartyCookies(webView, profile == null)

        val configuredView = webView
        val configuredOrigin = trustedOrigin
        webView.webViewClient = object : WebViewClient() {
            // shouldOverrideUrlLoading is skipped for POST navigations.
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (!request.isForMainFrame || configuredOrigin?.matches(request.url) == true) return null
                return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(),
                    ByteArrayInputStream(ByteArray(0)))
            }

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                val url = request.url
                if (view !== webView) return true
                if (!request.isForMainFrame) return !isTrusted(url)
                if (isTrusted(url)) return false
                if (!request.isRedirect && request.hasGesture()) openExternally(url)
                return true
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (view !== webView) return
                if (!isTrusted(Uri.parse(url))) {
                    view.stopLoading()
                    showError(R.string.server_unexpected)
                    return
                }
                progressBar.visibility = View.VISIBLE
                errorContainer.visibility = View.GONE
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (view === webView) progressBar.visibility = View.GONE
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                if (view === webView && request.isForMainFrame) {
                    showError(R.string.error_connection_failed)
                }
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse
            ) {
                if (view === webView && request.isForMainFrame && errorResponse.statusCode >= 500) {
                    showError(R.string.error_server_error)
                }
            }

            override fun onReceivedSslError(
                view: WebView,
                handler: SslErrorHandler,
                error: SslError
            ) {
                // Never bypass TLS errors. Cancel the load and show a clear error.
                handler.cancel()
                if (view === webView) showError(R.string.error_tls)
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (view === webView) progressBar.progress = newProgress
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                if (configuredView === webView) handleWebPermissionRequest(request)
                else request.deny()
            }

            override fun onPermissionRequestCanceled(request: PermissionRequest) {
                // The page withdrew the request (e.g. navigated away). Forget it so
                // a late runtime-permission result cannot touch a stale request.
                if (pendingCameraRequest === request) {
                    pendingCameraRequest = null
                }
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String,
                callback: GeolocationPermissions.Callback
            ) {
                if (configuredView === webView) handleGeolocationPermission(origin, callback)
                else callback.invoke(origin, false, false)
            }
        }
    }

    /**
     * Handles a WebView device-permission request (getUserMedia).
     *
     * Only the exact configured trusted origin may use the camera. The
     * microphone is never granted. If the Android runtime permission is not yet
     * granted, it is requested and the WebView request is granted/denied when the
     * user answers.
     */
    private fun handleWebPermissionRequest(request: PermissionRequest) {
        if (!isTrusted(request.origin)) {
            request.deny()
            return
        }
        val resources = request.resources?.toList() ?: emptyList()
        if (!resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) {
            // Audio/microphone and any other capability are not supported.
            request.deny()
            return
        }
        if (hasPermission(Manifest.permission.CAMERA)) {
            request.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE))
            return
        }
        if (cameraPermissionInFlight) {
            request.deny()
            return
        }
        pendingCameraRequest = request
        cameraPermissionInFlight = true
        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
    }

    private fun handleCameraPermissionResult(granted: Boolean) {
        val request = pendingCameraRequest ?: return
        pendingCameraRequest = null
        if (granted && isTrusted(request.origin)) {
            request.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE))
        } else {
            request.deny()
        }
    }

    /**
     * Handles a WebView geolocation request (navigator.geolocation).
     *
     * Only the exact configured trusted origin may obtain the position. The
     * Android runtime location permission is requested once and the result is
     * reported back to the WebView. Foreground location only; background
     * location is never requested.
     */
    private fun handleGeolocationPermission(
        origin: String,
        callback: GeolocationPermissions.Callback
    ) {
        if (!isTrusted(Uri.parse(origin))) {
            callback.invoke(origin, false, false)
            return
        }
        if (hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) ||
            hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        ) {
            callback.invoke(origin, true, false)
            return
        }
        if (locationPermissionInFlight) {
            callback.invoke(origin, false, false)
            return
        }
        pendingLocationOrigin = origin
        pendingLocationCallback = callback
        locationPermissionInFlight = true
        locationPermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    private fun handleLocationPermissionResult(granted: Boolean) {
        val callback = pendingLocationCallback ?: return
        val origin = pendingLocationOrigin
        pendingLocationCallback = null
        pendingLocationOrigin = null
        if (origin == null) return
        if (granted && isTrusted(Uri.parse(origin))) {
            callback.invoke(origin, true, false)
        } else {
            callback.invoke(origin, false, false)
        }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun openExternally(uri: Uri) {
        if (uri.scheme?.lowercase() !in setOf("https", "http", "tel", "mailto")) return
        try {
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
            }
            startActivity(intent)
        } catch (_: Exception) {
            showError(R.string.error_no_app_for_link)
        }
    }

    private fun loadStartUrl() {
        val origin = trustedOrigin
        if (origin == null || !::webView.isInitialized) {
            showError(if (origin == null) R.string.invalid_server else R.string.webview_profile_unavailable)
            return
        }
        errorContainer.visibility = View.GONE
        webView.visibility = View.VISIBLE
        webView.loadUrl(origin.entryUrl)
    }

    private fun showError(messageRes: Int) {
        progressBar.visibility = View.GONE
        errorContainer.visibility = View.VISIBLE
        errorText.setText(messageRes)
    }

    private fun handleBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    ::webView.isInitialized && webView.canGoBack() -> webView.goBack()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("webOrigin", trustedOrigin?.baseUrl)
        outState.putString("webProfile", profile)
        if (::webView.isInitialized) webView.saveState(outState)
    }

    override fun onDestroy() {
        settings?.dismiss()
        destroyWebView()
        super.onDestroy()
    }
}
