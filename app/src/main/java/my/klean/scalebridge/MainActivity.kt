package my.klean.scalebridge

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.content.Intent
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.widget.TextView
import android.graphics.Color
import android.os.Build
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONObject
import java.io.File

/**
 * Full-screen shell around the Hercules recycler dashboard.
 * The only native job is reading the scale and handing each weight to the web page:
 *   window.addEventListener('klean-scale', e => e.detail)          // every parsed reading
 *   window.addEventListener('klean-scale-status', e => e.detail)   // connected / disconnected
 *   window.KleanScale.getLatest()                                  // latest reading as JSON text
 * The bag-photo camera (USB overhead or the tablet's rear camera) is offered as window.KleanCamera (see CameraHub).
 * All saving and uploading is done by the dashboard itself.
 */
class MainActivity : AppCompatActivity(), ScaleReader.Listener, UsbCamera.Listener {

    private lateinit var webView: WebView
    private lateinit var scale: ScaleReader
    private lateinit var camera: CameraHub
    private lateinit var diag: TextView
    private lateinit var scaleButton: TextView
    private lateinit var dashButton: TextView
    private lateinit var updateButton: TextView
    // True after staff tap "Dashboard": stop sending full page loads back to the kiosk
    @Volatile private var browsingDashboard = false
    private var lastJsError = ""
    private var loadSeq = 0
    private var loadedUrl: String? = null
    private var activeSettings: Settings? = null
    private var lastPush = 0L
    private var lastStable: Boolean? = null

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var cameraUri: Uri? = null

    private val pickFile =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val callback = filePathCallback ?: return@registerForActivityResult
            filePathCallback = null
            var uris: Array<Uri>? = null
            if (result.resultCode == RESULT_OK) {
                val data = result.data
                val clip = data?.clipData
                uris = when {
                    clip != null -> Array(clip.itemCount) { clip.getItemAt(it).uri }
                    data?.data != null -> arrayOf(data.data!!)
                    cameraUri != null -> arrayOf(cameraUri!!)
                    else -> null
                }
            }
            callback.onReceiveValue(uris)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        CrashLog.install(this)
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = FrameLayout(this)
        webView = WebView(this)
        root.addView(webView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        // Small, faint gear in the corner. Hold it to open scale settings (a tap only shows a hint).
        val gear = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_menu_manage)
            background = null
            alpha = 0.3f
            contentDescription = "Scale settings"
            setOnClickListener {
                Toast.makeText(this@MainActivity, "Hold to open scale settings", Toast.LENGTH_SHORT).show()
            }
            setOnLongClickListener { openSettings(); true }
        }
        root.addView(gear, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.BOTTOM or Gravity.END))

        // Shown only when the page fails or stays empty, so a blank screen always says why.
        diag = TextView(this).apply {
            setBackgroundColor(Color.parseColor("#E6111111"))
            setTextColor(Color.WHITE)
            textSize = 15f
            setPadding(dp(16), dp(12), dp(16), dp(12))
            visibility = View.GONE
            setOnClickListener { visibility = View.GONE; webView.reload() }
        }
        root.addView(diag, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        setContentView(root)
        @Suppress("DEPRECATION")
        window.decorView.setOnSystemUiVisibilityChangeListener { vis ->
            if (vis and View.SYSTEM_UI_FLAG_FULLSCREEN == 0) window.decorView.postDelayed({ hideSystemBars() }, 3000)
        }

        setupWebView()
        scale = ScaleReader(this, this)
        camera = CameraHub(this, root, this)
        camera.setMode(Settings.load(this).cameraSource)
        // Big green "Scale" button, shown whenever the tablet is on another dashboard page,
        // so staff can always get straight back to the weighing screen.
        scaleButton = TextView(this).apply {
            text = "⚖  Back to scale"
            textSize = 20f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(22), dp(14), dp(22), dp(14))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(30).toFloat()
                setColor(Color.parseColor("#066839"))
                setStroke(dp(2), Color.WHITE)
            }
            elevation = dp(8).toFloat()
            visibility = View.GONE
            contentDescription = "Back to the scale screen"
            setOnClickListener { goToScale() }
        }
        root.addView(scaleButton, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END
        ).apply { rightMargin = dp(64); bottomMargin = dp(16) })
        // Small "Dashboard" button on the weighing screen, to reach purchases, reports and settings.
        dashButton = pill("🏠  Dashboard", "#066839", 18f).apply {
            contentDescription = "Open the dashboard"
            setPadding(dp(22), dp(12), dp(22), dp(12))
            (background as android.graphics.drawable.GradientDrawable).setStroke(dp(2), Color.WHITE)
            setOnClickListener { goToDashboard() }
        }
        root.addView(dashButton, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply { bottomMargin = dp(12) })
        // Orange pill at the top when a newer app version is available.
        updateButton = pill("⬆  Update available", "#E0E67E22", 16f).apply {
            visibility = View.GONE
            setOnClickListener { pendingUpdate?.let { Updater.offer(this@MainActivity, it) } }
        }
        root.addView(updateButton, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply { topMargin = dp(8) })
        scaleButton.bringToFront()
        dashButton.bringToFront()
        updateButton.bringToFront()
        gear.bringToFront()
        diag.bringToFront()

        // The front camera (QR scanning), rear and USB cameras need the camera permission;
        // a Bluetooth scale needs the Bluetooth permission on Android 12 and later.
        val wanted = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            wanted += Manifest.permission.CAMERA
        } else {
            camera.start()
        }
        if (Build.VERSION.SDK_INT >= 31 && Settings.load(this).scaleSource == "bluetooth" &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) wanted += Manifest.permission.BLUETOOTH_CONNECT
        if (wanted.isNotEmpty()) requestPermissions(wanted.toTypedArray(), REQ_CAMERA)

        webView.postDelayed(updateCheck, 20_000)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack()
                // Otherwise do nothing, so staff can't close the app by accident.
            }
        })

        loadDashboard()
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        val s = Settings.load(this)
        if (intent?.getBooleanExtra(EXTRA_OPEN_TEST, false) == true) {
            intent.removeExtra(EXTRA_OPEN_TEST)
            loadTestPage()
        } else if (targetUrl(s) != loadedUrl) {
            loadDashboard()
        }
        // Only (re)connect when settings changed or the scale isn't connected,
        // so returning from the camera doesn't interrupt a weighing.
        camera.setMode(s.cameraSource)
        if (s != activeSettings || !scale.connected) {
            activeSettings = s
            scale.start(s)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            val s = Settings.load(this)
            if (s.scaleSource != "bluetooth") scale.start(s)
            // The overhead camera: connect to it straight away (permission is already granted).
            webView.postDelayed({ camera.scanExisting() }, 1500)
        }
    }

    // Save the sign-in to disk now, so a power cut or restart doesn't log the tablet out.
    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    override fun onStop() {
        super.onStop()
        CookieManager.getInstance().flush()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA) {
            permissions.forEachIndexed { i, p ->
                val ok = grantResults.getOrNull(i) == PackageManager.PERMISSION_GRANTED
                when (p) {
                    Manifest.permission.CAMERA ->
                        if (ok) camera.start()
                        else Toast.makeText(this, Lang.str(this, R.string.cam_perm), Toast.LENGTH_LONG).show()
                    Manifest.permission.BLUETOOTH_CONNECT ->
                        if (ok) scale.start(Settings.load(this))
                        else Toast.makeText(this, "Bluetooth permission is needed to read the Bluetooth scale", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onDestroy() {
        camera.release()
        scale.release()
        webView.destroy()
        super.onDestroy()
    }

    // ---- web page ----

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            userAgentString = "$userAgentString KleanScaleBridge/${BuildConfig.VERSION_NAME}"
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.addJavascriptInterface(Bridge(), "KleanScale")
        webView.addJavascriptInterface(CameraBridge(), "KleanCamera")

        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                loadSeq++
                lastJsError = ""
                diag.visibility = View.GONE
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request?.isForMainFrame == true) {
                    showDiag("Could not open the page (${error?.errorCode}: ${error?.description}).\nCheck Wi-Fi and the dashboard address in ⚙.")
                }
            }

            override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, response: WebResourceResponse?) {
                if (request?.isForMainFrame == true) {
                    showDiag("The site answered with error ${response?.statusCode}.")
                }
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                // The page crashed (often low memory on older tablets): start again cleanly.
                recreate()
                return true
            }

            // The dashboard changes pages without reloading, so check the address on every change.
            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                updateScaleButton(url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                updateScaleButton(url)
                if (returnToKiosk(url)) return
                val seq = loadSeq
                webView.postDelayed({ checkNotBlank(seq) }, 8000)
                // Tell the freshly loaded page where the scale stands.
                pushStatus()
                scale.latest?.let { pushReading(it) }
                dispatch("klean-camera-status", camera.statusJson())
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage?): Boolean {
                if (m?.messageLevel() == ConsoleMessage.MessageLevel.ERROR && lastJsError.isEmpty()) {
                    lastJsError = (m.message() ?: "").take(300)
                }
                return super.onConsoleMessage(m)
            }

            // Lets the dashboard use the tablet's own camera (QR scanning) through getUserMedia,
            // but only for the dashboard's own address.
            override fun onPermissionRequest(request: PermissionRequest) {
                val dash = Uri.parse(targetUrl(Settings.load(this@MainActivity)))
                val origin = request.origin
                val sameSite = origin != null && origin.scheme == dash.scheme && origin.host == dash.host
                val wanted = request.resources.filter { it == PermissionRequest.RESOURCE_VIDEO_CAPTURE }
                runOnUiThread {
                    if (sameSite && wanted.isNotEmpty() &&
                        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                    ) {
                        // Many tablets can only open one camera at a time: free the rear camera first
                        // (it may still be open from the last bag photo), then let the page use the camera.
                        val hadToClose = camera.freeForPage()
                        if (hadToClose) webView.postDelayed({ request.grant(wanted.toTypedArray()) }, 600)
                        else request.grant(wanted.toTypedArray())
                    } else request.deny()
                }
            }

            override fun onShowFileChooser(
                view: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                launchChooser(params)
                return true
            }
        }
    }

    /**
     * Kiosk lock: when the dashboard address is a kiosk page and the tablet lands anywhere else on
     * the same site (e.g. the dashboard after signing in), go back to the kiosk. Sign-in pages on
     * other sites are left alone so login still works.
     */
    private fun returnToKiosk(url: String?): Boolean {
        val target = targetUrl(Settings.load(this))
        if (browsingDashboard) return false
        if (url == null || !target.contains("/kiosk")) return false
        val t = Uri.parse(target)
        val u = Uri.parse(url)
        val sameSite = u.host != null && u.host.equals(t.host, ignoreCase = true)
        val inKiosk = (u.path ?: "").startsWith(t.path ?: "/")
        val signingIn = (u.path ?: "").contains("auth") || (u.path ?: "").contains("login") ||
            (u.path ?: "").contains("sign") || (u.path ?: "").contains("callback")
        if (sameSite && !inKiosk && !signingIn) {
            webView.loadUrl(target)
            return true
        }
        return false
    }

    /** If the page is still empty 8 s after loading, say so on screen with what we know. */
    private fun checkNotBlank(seq: Int) {
        if (seq != loadSeq) return
        webView.evaluateJavascript(
            "(function(){var b=document.body;return b?(b.innerText||'').trim().length+'/'+b.getElementsByTagName('*').length:'nobody'})()"
        ) { r ->
            if (seq != loadSeq) return@evaluateJavascript
            val v = r?.trim('"') ?: ""
            val textLen = v.substringBefore('/').toIntOrNull() ?: 0
            if (v == "nobody" || textLen == 0) {
                showDiag(
                    "The page loaded but is empty.\n" +
                    (if (lastJsError.isNotEmpty()) "Error: $lastJsError\n" else "") +
                    "Fix: update \"Android System WebView\" and Chrome in the Play Store, then reopen the app.\n" +
                    "Tap here to try again."
                )
            }
        }
    }

    private fun showDiag(msg: String) {
        val wv = if (Build.VERSION.SDK_INT >= 26) WebView.getCurrentWebViewPackage()?.versionName ?: "?" else "?"
        diag.text = "$msg\n\nAddress: ${webView.url ?: loadedUrl}\nWebView $wv · Android ${Build.VERSION.RELEASE} · App ${BuildConfig.VERSION_NAME}"
        diag.visibility = View.VISIBLE
        diag.bringToFront()
    }

    private fun targetUrl(s: Settings): String =
        if (s.hasDashboard()) s.dashboardUrl.trim() else TEST_PAGE

    /** The weighing screen: the kiosk address in Settings, or the site's standard kiosk page. */
    private fun scaleUrl(): String {
        val target = targetUrl(Settings.load(this))
        if (target.contains("/kiosk")) return target
        val t = Uri.parse(target)
        return if (t.scheme != null && t.host != null) "${t.scheme}://${t.host}/wira-kitar/kiosk" else target
    }

    private fun onScalePage(url: String?): Boolean {
        if (url == null) return true
        if (url.startsWith("file:")) return true
        val u = Uri.parse(url)
        val k = Uri.parse(scaleUrl())
        if (!u.host.equals(k.host, ignoreCase = true)) return true   // sign-in pages on other sites: no button
        val p = u.path ?: ""
        if (p.contains("auth") || p.contains("login") || p.contains("sign") || p.contains("callback")) return true
        return p.startsWith(k.path ?: "/wira-kitar/kiosk")
    }

    private fun updateScaleButton(url: String?) {
        runOnUiThread {
            val onScale = onScalePage(url)
            scaleButton.visibility = if (onScale) View.GONE else View.VISIBLE
            if (scaleButton.visibility == View.VISIBLE) scaleButton.bringToFront()
            dashButton.visibility = if (onScale && onKioskSite(url)) View.VISIBLE else View.GONE
            if (onKioskSite(url)) browsingDashboard = false
        }
    }

    private fun pill(label: String, color: String, size: Float) = TextView(this).apply {
        text = label
        textSize = size
        setTextColor(Color.WHITE)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(dp(18), dp(10), dp(18), dp(10))
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor(Color.parseColor(color))
        }
        elevation = dp(6).toFloat()
    }

    /** The weighing screen itself (not a sign-in page or the offline test page). */
    private fun onKioskSite(url: String?): Boolean {
        if (url == null || url.startsWith("file:")) return false
        val u = Uri.parse(url)
        val k = Uri.parse(scaleUrl())
        return u.host != null && u.host.equals(k.host, ignoreCase = true) &&
            (u.path ?: "").startsWith(k.path ?: "/wira-kitar/kiosk")
    }

    private fun dashboardUrl(): String {
        val k = Uri.parse(scaleUrl())
        return if (k.scheme != null && k.host != null) "${k.scheme}://${k.host}/wira-kitar" else scaleUrl()
    }

    private fun goToDashboard() {
        browsingDashboard = true
        dashButton.visibility = View.GONE
        webView.loadUrl(dashboardUrl())
    }

    private var pendingUpdate: Updater.Latest? = null
    private val updateCheck = object : Runnable {
        override fun run() {
            Updater.checkQuietly(this@MainActivity) { l ->
                pendingUpdate = l
                updateButton.text = "⬆  Update ${l.name} available"
                updateButton.visibility = View.VISIBLE
                updateButton.bringToFront()
            }
            webView.postDelayed(this, 6 * 60 * 60 * 1000L)   // again every 6 hours
        }
    }

    private fun goToScale() {
        browsingDashboard = false
        scaleButton.visibility = View.GONE
        loadedUrl = scaleUrl()
        webView.loadUrl(scaleUrl())
    }

    private fun loadDashboard() {
        val url = targetUrl(Settings.load(this))
        loadedUrl = url
        webView.loadUrl(url)
    }

    private fun loadTestPage() {
        loadedUrl = TEST_PAGE
        webView.loadUrl(TEST_PAGE)
    }

    /** Lets the dashboard's "add photo" button use either the camera or the gallery. */
    private fun launchChooser(params: WebChromeClient.FileChooserParams?) {
        val content = params?.createIntent()
            ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "image/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }
        val accept = params?.acceptTypes?.toList().orEmpty()
        val wantsImage = accept.isEmpty() || accept.any { it.isBlank() || it.startsWith("image") }

        val extra = mutableListOf<Intent>()
        cameraUri = null
        if (wantsImage) {
            try {
                val dir = File(cacheDir, "camera").apply { mkdirs() }
                val file = File.createTempFile("load_", ".jpg", dir)
                val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
                cameraUri = uri
                extra += Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                    .putExtra(MediaStore.EXTRA_OUTPUT, uri)
                    .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            } catch (_: Exception) { }
        }
        val chooser = Intent.createChooser(content, "Add photo")
            .putExtra(Intent.EXTRA_INITIAL_INTENTS, extra.toTypedArray())
        try {
            pickFile.launch(chooser)
        } catch (_: Exception) {
            filePathCallback?.onReceiveValue(null)
            filePathCallback = null
        }
    }

    // ---- scale -> page ----

    override fun onReading(reading: Reading) {
        if (!reading.parsed) {
            dispatch("klean-scale-raw", reading.toJson())
            return
        }
        // Up to ~10 updates a second, but never miss a change between moving and stable.
        val now = SystemClock.uptimeMillis()
        val stableChanged = lastStable != reading.stable
        if (!stableChanged && now - lastPush < 100) return
        lastPush = now
        lastStable = reading.stable
        pushReading(reading)
    }

    override fun onStatus(connected: Boolean, message: String) {
        pushStatus()
    }

    private fun pushReading(reading: Reading) = dispatch("klean-scale", reading.toJson())

    private fun pushStatus() = dispatch("klean-scale-status", scale.statusJson())

    private fun dispatch(event: String, detail: JSONObject) {
        val js = "window.dispatchEvent(new CustomEvent('$event',{detail:$detail}));"
        webView.evaluateJavascript(js, null)
    }

    // ---- what the dashboard can call: window.KleanScale.* ----

    inner class Bridge {
        @JavascriptInterface
        fun getLatest(): String = scale.latest?.toJson()?.toString() ?: "null"

        @JavascriptInterface
        fun isConnected(): Boolean = scale.connected

        @JavascriptInterface
        fun getStatus(): String = scale.statusJson().toString()

        @JavascriptInterface
        fun getVersion(): String = BuildConfig.VERSION_NAME

        @JavascriptInterface
        fun reconnect() {
            runOnUiThread { scale.start(Settings.load(this@MainActivity)) }
        }

        @JavascriptInterface
        fun openSettings() {
            runOnUiThread { this@MainActivity.openSettings() }
        }

        /** The kiosk language: en, ms, ta or bn. Returns false for anything else. */
        @JavascriptInterface
        fun setLanguage(code: String): Boolean = Lang.set(this@MainActivity, code)

        @JavascriptInterface
        fun getLanguage(): String = Lang.get(this@MainActivity)

        @JavascriptInterface
        fun reloadDashboard() {
            runOnUiThread { loadDashboard() }
        }

        /** Lets a dashboard button jump straight to the weighing screen. */
        @JavascriptInterface
        fun openScale() {
            runOnUiThread { goToScale() }
        }

        /** Lets a kiosk button open the main dashboard. */
        @JavascriptInterface
        fun openDashboard() {
            runOnUiThread { goToDashboard() }
        }
    }

    // ---- overhead camera -> page ----

    override fun onCameraStatus(status: JSONObject) {
        runOnUiThread { dispatch("klean-camera-status", status) }
    }

    override fun onCameraPhoto(result: JSONObject) {
        runOnUiThread { dispatch("klean-camera-photo", result) }
    }

    // ---- what the dashboard can call: window.KleanCamera.* ----

    inner class CameraBridge {
        @JavascriptInterface
        fun isAvailable(): Boolean = camera.connected

        @JavascriptInterface
        fun getStatus(): String = camera.statusJson().toString()

        @JavascriptInterface
        fun showPreview(x: Double, y: Double, w: Double, h: Double) {
            runOnUiThread { camera.showPreview(x, y, w, h) }
        }

        @JavascriptInterface
        fun hidePreview() {
            runOnUiThread { camera.hidePreview() }
        }

        @JavascriptInterface
        fun capture(requestId: String) {
            runOnUiThread { camera.capture(requestId) }
        }

        /** True in app versions that can stamp photos (1.9+). */
        @JavascriptInterface
        fun canStamp(): Boolean = true

        /**
         * Like capture(), but the photo event also carries a stamped copy (stampedBase64,
         * stampedSha256) with time, centre, collector, weight, material and a verification QR.
         * stampJson: {centreCode, centreName, collectorId, weightKg, material, bagRef, verifyUrl}
         */
        @JavascriptInterface
        fun captureStamped(requestId: String, stampJson: String) {
            val stamp = try { JSONObject(stampJson) } catch (_: Exception) { null }
            runOnUiThread { camera.capture(requestId, stamp) }
        }
    }

    // ---- helpers ----

    private fun openSettings() {
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        // Older Android (8/9, like the RK3288 tablet) needs the classic full-screen flags too.
        if (Build.VERSION.SDK_INT < 30) {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
        }
    }

    // Dialogs, permission prompts and swipes bring the bars back: hide them again each time.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_OPEN_TEST = "open_test"
        private const val REQ_CAMERA = 41
        const val TEST_PAGE = "file:///android_asset/scale-test.html"
    }
}
