package com.lceda.wrapper

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import android.view.ContextMenu
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class MainActivity : Activity() {
    private lateinit var rootLayout: FrameLayout
    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingPermissionRequest: PermissionRequest? = null
    private var pendingPermissionResources: Array<String>? = null
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var inLoginFlow = false

    companion object {
        private const val TAG = "LCEDAWrapper"
        private const val EDITOR_URL = "https://pro.lceda.cn/editor"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/158.0.0.0 Safari/537.36"
        private const val REQUEST_FILE_CHOOSER = 1001
        private const val REQUEST_WEB_PERMISSIONS = 1002

        private val EARLY_HOOK_JS = """
            (function() {
                if (window.__edaWindowHookInstalled) return;
                window.__edaWindowHookInstalled = true;
                function makeFakeWin() {
                    var fake = {
                        closed: false,
                        close: function() { fake.closed = true; },
                        focus: function() {},
                        blur: function() {},
                        postMessage: function() {}
                    };
                    try {
                        Object.defineProperty(fake, 'location', {
                            get: function() {
                                return {
                                    get href() { return window.location.href; },
                                    set href(v) { if (v) window.location.href = v; },
                                    assign: function(v) { window.location.href = v; },
                                    replace: function(v) { window.location.replace(v); },
                                    toString: function() { return window.location.href; }
                                };
                            },
                            set: function(v) { if (v) window.location.href = v; }
                        });
                    } catch (e) {}
                    return fake;
                }
                window.open = function(url, target, features) {
                    console.warn('[EDAWrapper] window.open intercepted: ' + url + ' target=' + target);
                    if (url && url !== 'about:blank' && String(url).trim() !== '') {
                        try {
                            var u = new URL(url, window.location.href);
                            if (u.protocol === 'http:' || u.protocol === 'https:') {
                                window.location.assign(u.href);
                            }
                        } catch (e) {}
                    }
                    return makeFakeWin();
                };
                window.close = function() {
                    console.warn('[EDAWrapper] window.close blocked at ' + location.href);
                };
            })();
        """.trimIndent()

        private val BLOB_HOOK_JS = """
            (function() {
                if (window.__edaBlobHookInstalled) return;
                window.__edaBlobHookInstalled = true;
                function sendBlob(blob, filename) {
                    var id = 'b' + Date.now() + '_' + Math.floor(Math.random() * 1000000);
                    var reader = new FileReader();
                    reader.onloadend = function() {
                        var dataUrl = reader.result || '';
                        var base64 = dataUrl.substring(dataUrl.indexOf(',') + 1);
                        var chunkSize = 512 * 1024;
                        var total = Math.max(1, Math.ceil(base64.length / chunkSize));
                        for (var i = 0; i < total; i++) {
                            AndroidBlobSaver.onChunk(
                                id, i, total,
                                base64.substring(i * chunkSize, (i + 1) * chunkSize),
                                filename || 'download.bin',
                                blob.type || 'application/octet-stream'
                            );
                        }
                    };
                    reader.readAsDataURL(blob);
                }
                var origClick = HTMLAnchorElement.prototype.click;
                HTMLAnchorElement.prototype.click = function() {
                    if (this.href && this.href.indexOf('blob:') === 0) {
                        var fn = this.download || 'download.bin';
                        fetch(this.href).then(function(r) { return r.blob(); })
                            .then(function(b) { sendBlob(b, fn); })
                            .catch(function(e) { console.error('blob save failed', e); });
                        return;
                    }
                    return origClick.apply(this, arguments);
                };
                document.addEventListener('click', function(e) {
                    var el = e.target;
                    var a = el && el.closest ? el.closest('a') : null;
                    if (a && a.href && a.href.indexOf('blob:') === 0) {
                        e.preventDefault();
                        e.stopPropagation();
                        var fn = a.download || 'download.bin';
                        fetch(a.href).then(function(r) { return r.blob(); })
                            .then(function(b) { sendBlob(b, fn); })
                            .catch(function(e2) { console.error('blob save failed', e2); });
                    }
                }, true);
            })();
        """.trimIndent()
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        rootLayout = FrameLayout(this)
        rootLayout.setBackgroundColor(Color.parseColor("#1E1E1E"))

        webView = WebView(this)
        webView.setBackgroundColor(Color.parseColor("#1E1E1E"))
        webView.overScrollMode = View.OVER_SCROLL_NEVER

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        progressBar.max = 100
        progressBar.visibility = View.GONE

        rootLayout.addView(
            webView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        rootLayout.addView(
            progressBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(3)
            )
        )
        setContentView(rootLayout)
        applyImmersiveMode()

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowContentAccess = true
            allowFileAccess = false
            useWideViewPort = true
            loadWithOverviewMode = false
            builtInZoomControls = true
            displayZoomControls = false
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)
            mediaPlaybackRequiresUserGesture = false
            userAgentString = DESKTOP_UA
            cacheMode = WebSettings.LOAD_DEFAULT
        }

        webView.setOnLongClickListener { false }
        webView.isLongClickable = false

        WebView.setWebContentsDebuggingEnabled(true)
        webView.addJavascriptInterface(BlobDownloadBridge(this), "AndroidBlobSaver")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                if (request.isForMainFrame && inLoginFlow && isPortalOrFallbackHome(request.url)) {
                    Log.d(TAG, "Redirecting login landing ${request.url} -> $EDITOR_URL")
                    view.loadUrl(EDITOR_URL)
                    return true
                }
                return handleUri(request.url)
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                val uri = Uri.parse(url)
                if (inLoginFlow && isPortalOrFallbackHome(uri)) {
                    Log.d(TAG, "Redirecting login landing $url -> $EDITOR_URL")
                    view.loadUrl(EDITOR_URL)
                    return true
                }
                return handleUri(uri)
            }

            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                progressBar.visibility = View.VISIBLE
                Log.d(TAG, "onPageStarted: $url")
                view.evaluateJavascript(EARLY_HOOK_JS, null)
                val uri = Uri.parse(url)
                val host = uri.host ?: ""
                if (host == "passport.jlc.com" && uri.path?.startsWith("/login") == true) {
                    inLoginFlow = true
                }
                if (inLoginFlow && isPortalOrFallbackHome(uri)) {
                    Log.d(TAG, "onPageStarted redirect to editor from $url")
                    view.loadUrl(EDITOR_URL)
                    return
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                val uri = Uri.parse(url)
                if (uri.host == "pro.lceda.cn" && uri.path?.startsWith("/login") == true) {
                    CookieManager.getInstance().flush()
                    Log.d(TAG, "Login callback popup page finished; loading $EDITOR_URL")
                    inLoginFlow = true
                    view.loadUrl(EDITOR_URL)
                    return
                }
                progressBar.visibility = View.GONE
                view.evaluateJavascript(EARLY_HOOK_JS, null)
                view.evaluateJavascript(BLOB_HOOK_JS, null)
                Log.d(TAG, "onPageFinished: $url")
                if (inLoginFlow && url.startsWith("https://pro.lceda.cn/editor")) {
                    inLoginFlow = false
                    CookieManager.getInstance().flush()
                    view.clearHistory()
                    Log.d(TAG, "Login flow finished; history cleared")
                }
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                if (request.isForMainFrame) {
                    Log.e(TAG, "Main frame error: ${error.description} code=${error.errorCode}")
                    mainHandler.post {
                        toast("页面加载失败：${error.description}，请检查网络后下拉刷新或重启应用")
                    }
                }
            }

            override fun onReceivedSslError(
                view: WebView,
                handler: SslErrorHandler,
                error: android.net.http.SslError
            ) {
                handler.cancel()
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progressBar.progress = newProgress
                if (newProgress >= 100) progressBar.visibility = View.GONE
            }

            override fun onShowFileChooser(
                webView: WebView,
                callback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                return try {
                    val intent = fileChooserParams.createIntent().apply {
                        putExtra(
                            Intent.EXTRA_ALLOW_MULTIPLE,
                            fileChooserParams.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                        )
                    }
                    startActivityForResult(intent, REQUEST_FILE_CHOOSER)
                    true
                } catch (e: Exception) {
                    Log.e(TAG, "openFileChooser failed", e)
                    filePathCallback = null
                    false
                }
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                val wantedAndroidPerms = mutableListOf<String>()
                if (request.resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) {
                    wantedAndroidPerms.add(Manifest.permission.CAMERA)
                }
                if (request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) {
                    wantedAndroidPerms.add(Manifest.permission.RECORD_AUDIO)
                }
                if (wantedAndroidPerms.isEmpty()) {
                    request.deny()
                    return
                }
                val missing = wantedAndroidPerms.filter {
                    checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
                }
                if (missing.isEmpty()) {
                    request.grant(request.resources)
                } else {
                    pendingPermissionRequest?.deny()
                    pendingPermissionRequest = request
                    pendingPermissionResources = request.resources
                    requestPermissions(missing.toTypedArray(), REQUEST_WEB_PERMISSIONS)
                }
            }

            override fun onCloseWindow(window: WebView) {
                Log.w(TAG, "onCloseWindow called; url=${window.url}")
                window.loadUrl(EDITOR_URL)
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                Log.d(
                    "WebConsole",
                    "[${consoleMessage.messageLevel()}] ${consoleMessage.message()} (${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})"
                )
                return true
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customView != null) {
                    callback.onCustomViewHidden()
                    return
                }
                customView = view
                customViewCallback = callback
                webView.visibility = View.GONE
                rootLayout.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
            }

            override fun onHideCustomView() {
                customView?.let { rootLayout.removeView(it) }
                customView = null
                customViewCallback = null
                webView.visibility = View.VISIBLE
            }
        }

        webView.setDownloadListener(DownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            when {
                url.startsWith("http://") || url.startsWith("https://") -> {
                    try {
                        val filename = URLUtil.guessFileName(url, contentDisposition, mimeType)
                        val request = DownloadManager.Request(Uri.parse(url)).apply {
                            setMimeType(mimeType)
                            addRequestHeader("User-Agent", userAgent ?: DESKTOP_UA)
                            CookieManager.getInstance().getCookie(url)?.let {
                                addRequestHeader("Cookie", it)
                            }
                            setTitle(filename)
                            setDescription("嘉立创EDA 导出文件")
                            setNotificationVisibility(
                                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                            )
                            setDestinationInExternalPublicDir(
                                Environment.DIRECTORY_DOWNLOADS,
                                filename
                            )
                        }
                        val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                        dm.enqueue(request)
                        toast("开始下载：$filename")
                    } catch (e: Exception) {
                        Log.e(TAG, "DownloadListener failed for $url", e)
                        toast("下载启动失败：${e.message}")
                    }
                }

                url.startsWith("data:") -> {
                    Thread {
                        try {
                            val comma = url.indexOf(',')
                            val meta = url.substring(5, comma)
                            val data = url.substring(comma + 1)
                            val mime = meta.substringBefore(';').ifBlank { "application/octet-stream" }
                            val bytes = if (meta.contains("base64")) {
                                Base64.decode(data, Base64.DEFAULT)
                            } else {
                                Uri.decode(data).toByteArray()
                            }
                            val filename = "export_${System.currentTimeMillis()}.${
                                mime.substringAfterLast('/').substringBefore('+')
                            }"
                            saveBytesToDownloads(bytes, filename, mime)
                        } catch (e: Exception) {
                            mainHandler.post { toast("data 下载失败：${e.message}") }
                        }
                    }.start()
                }
            }
        })

        if (savedInstanceState == null) {
            webView.loadUrl(EDITOR_URL)
        } else {
            webView.restoreState(savedInstanceState)
            if (webView.url == null) webView.loadUrl(EDITOR_URL)
        }
    }

    private fun isPortalOrFallbackHome(uri: Uri): Boolean {
        val host = uri.host ?: return false
        val path = uri.path.orEmpty()
        return (host == "lceda.cn" && path == "/") ||
            (host == "www.jlc.com" && (path.isEmpty() || path == "/"))
    }

    private fun handleUri(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase() ?: return true
        if (scheme == "http" || scheme == "https") {
            if (uri.host?.endsWith("lceda.cn") == true ||
                uri.host?.endsWith("jlc.com") == true ||
                uri.host?.endsWith("jlc-erp.com") == true
            ) {
                return false
            }
            // Keep third-party auth / docs inside the shell too, so COOP login flows do not break.
            return false
        }
        return try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
            true
        } catch (e: Exception) {
            Log.w(TAG, "Unhandled scheme: $uri")
            true
        }
    }

    private fun applyImmersiveMode() {
        if (Build.VERSION.SDK_INT >= 30) {
            val decor = window.decorView
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                )
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveMode()
    }

    override fun onResume() {
        super.onResume()
        applyImmersiveMode()
        if (::webView.isInitialized) webView.onResume()
    }

    override fun onPause() {
        CookieManager.getInstance().flush()
        if (::webView.isInitialized) webView.onPause()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::webView.isInitialized) webView.saveState(outState)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQUEST_FILE_CHOOSER) {
            val callback = filePathCallback
            filePathCallback = null
            if (resultCode != RESULT_OK || data == null) {
                callback?.onReceiveValue(null)
                return
            }
            val results = mutableListOf<Uri>()
            data.clipData?.let { clip ->
                for (i in 0 until clip.itemCount) {
                    results.add(clip.getItemAt(i).uri)
                }
            }
            if (results.isEmpty()) {
                data.data?.let { results.add(it) }
            }
            callback?.onReceiveValue(results.toTypedArray())
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_WEB_PERMISSIONS) {
            val req = pendingPermissionRequest
            val resources = pendingPermissionResources
            pendingPermissionRequest = null
            pendingPermissionResources = null
            if (req != null && resources != null) {
                val allowed = resources.filter { res ->
                    when (res) {
                        PermissionRequest.RESOURCE_VIDEO_CAPTURE -> {
                            checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                        }

                        PermissionRequest.RESOURCE_AUDIO_CAPTURE -> {
                            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                        }

                        else -> false
                    }
                }.toTypedArray()
                if (allowed.isNotEmpty()) req.grant(allowed) else req.deny()
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onCreateContextMenu(
        menu: ContextMenu,
        v: View,
        menuInfo: ContextMenu.ContextMenuInfo?
    ) {
        // Do not call super: suppress native long-press context menu over EDA canvas.
        menu.clear()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            customView != null -> {
                customViewCallback?.onCustomViewHidden()
                customView = null
                customViewCallback = null
                webView.visibility = View.VISIBLE
            }

            webView.canGoBack() -> webView.goBack()
            else -> moveTaskToBack(true)
        }
    }

    override fun onDestroy() {
        filePathCallback?.onReceiveValue(null)
        if (::webView.isInitialized) {
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        }
        super.onDestroy()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt().coerceAtLeast(1)

    private fun saveBytesToDownloads(bytes: ByteArray, filename: String, mimeType: String): String {
        val safeName = filename.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank {
            "export_${System.currentTimeMillis()}.bin"
        }
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType.ifBlank { "application/octet-stream" })
                put(
                    MediaStore.Downloads.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + File.separator + "LCEDA"
                )
            }
            val resolver = contentResolver
            val uri = resolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                values
            ) ?: throw IllegalStateException("无法创建下载文件")
            resolver.openOutputStream(uri)?.use { it.write(bytes) }
                ?: throw IllegalStateException("无法写入下载文件")
            return "下载/LCEDA/$safeName"
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "LCEDA"
            )
            dir.mkdirs()
            FileOutputStream(File(dir, safeName)).use { it.write(bytes) }
            return "下载/LCEDA/$safeName"
        }
    }

    inner class BlobDownloadBridge(context: Context) {
        private val pending = ConcurrentHashMap<String, PendingBlob>()

        @JavascriptInterface
        fun onChunk(
            id: String,
            index: Int,
            total: Int,
            chunk: String,
            filename: String,
            mimeType: String
        ) {
            if (index < 0 || index >= total || total <= 0) return
            var completed: String? = null
            var completedMime: String = mimeType
            var completedBytes: ByteArray? = null
            synchronized(pending) {
                val entry = pending.getOrPut(id) {
                    PendingBlob(filename, mimeType, total)
                }
                if (index < entry.parts.size) {
                    entry.parts[index] = chunk
                }
                if (entry.parts.all { it != null }) {
                    pending.remove(id)
                    completed = entry.filename
                    completedMime = entry.mimeType
                    val joined = StringBuilder()
                    for (part in entry.parts) joined.append(part)
                    completedBytes = try {
                        Base64.decode(joined.toString(), Base64.DEFAULT)
                    } catch (e: Exception) {
                        null
                    }
                }
            }
            if (completedBytes != null && completed != null) {
                Thread {
                    try {
                        val path = saveBytesToDownloads(completedBytes!!, completed!!, completedMime)
                        mainHandler.post { toast("文件已保存到 $path") }
                    } catch (e: Exception) {
                        Log.e(TAG, "Blob write failed", e)
                        mainHandler.post { toast("保存文件失败：${e.message}") }
                    }
                }.start()
            } else if (completed != null && completedBytes == null) {
                mainHandler.post { toast("文件解码失败") }
            }
        }
    }
}

private class PendingBlob(
    val filename: String,
    val mimeType: String,
    val total: Int,
    val parts: Array<String?> = arrayOfNulls(total)
)
