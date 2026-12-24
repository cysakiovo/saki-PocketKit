package com.saki.videocut.live.login

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.http.SslError
import android.os.Bundle
import android.os.Message
import android.util.Log
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebViewDatabase
import android.webkit.WebStorage
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.saki.videocut.R
import com.saki.videocut.data.LiveCredentialStore
import com.saki.videocut.data.SessdataIssue
import com.saki.videocut.data.SettingsStore
import com.saki.videocut.live.source.LiveSourceRegistry
import com.saki.videocut.ui.SakiVideoCutTheme
import com.saki.videocut.util.LocaleManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 官方网页登录页（国内平台）。
 *
 * 只加载平台自己的 https 登录页；扫码/验证码/密码由官方页面处理。本页不注册 JS Bridge、
 * 不注入脚本、不读取 DOM，只读取 CookieManager 里白名单内的登录 Cookie；用户点
 * 「已完成登录」才保存，凭据写入现有加密仓库，成功只回传平台 key。
 *
 * 安全边界：
 * - 顶层导航只允许 https + 平台根域名（含子域），其它链接一律拦住；
 * - SSL 错误直接取消，不提供「继续」；禁止混合内容、文件/内容访问与自动弹窗；
 * - 不申请相机/麦克风/定位；关闭表单保存；退出时清空 WebView Cookie/Storage/缓存；
 * - 默认 FLAG_SECURE（禁止截图/最近任务预览）；同机扫二维码时可临时允许截图。
 */
class LiveWebLoginActivity : ComponentActivity() {

    private var webView: WebView? = null
    private val allowCapture = MutableStateFlow(false)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val platform = intent.getStringExtra(EXTRA_PLATFORM)
        val config = platform?.let { LiveWebLoginPolicy.configFor(it) }
        if (config == null) {
            finish()
            return
        }
        enableEdgeToEdge()
        setContent {
            val appearance = remember { SettingsStore(applicationContext).appearance }
            SakiVideoCutTheme(appearance = appearance) {
                val platformName = stringResource(
                    LiveSourceRegistry.byKey(config.platform)?.nameRes ?: R.string.live_platform_unknown
                )
                LiveWebLoginContent(
                    config = config,
                    platformName = platformName,
                    allowCapture = allowCapture.collectAsState().value,
                    onToggleCapture = { setAllowCapture(it) },
                    onBindWebView = { wv -> webView = wv },
                    onSaveSessdata = { sessdata -> saveSessdata(sessdata) },
                    onSaveCookie = { header -> saveCookie(config.platform, header) },
                    onSuccess = { completeWithResult(RESULT_OK) },
                    onFallback = { completeWithResult(RESULT_FALLBACK) },
                    onClose = { finish() }
                )
            }
        }
    }

    override fun onStop() {
        super.onStop()
        setAllowCapture(false)
    }

    override fun onDestroy() {
        cleanupWebView()
        super.onDestroy()
    }

    private fun setAllowCapture(allow: Boolean) {
        allowCapture.value = allow
        if (allow) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun completeWithResult(resultCode: Int) {
        val platform = intent.getStringExtra(EXTRA_PLATFORM)
        cleanupWebView()
        setResult(resultCode, Intent().putExtra(EXTRA_PLATFORM, platform))
        finish()
    }

    private fun saveSessdata(sessdata: String): Boolean {
        val store = SettingsStore(applicationContext)
        store.sessdata = sessdata
        return store.sessdataStatus() == SessdataIssue.NONE && store.sessdata == sessdata.trim()
    }

    private fun saveCookie(platform: String, header: String): Boolean =
        LiveCredentialStore(applicationContext).setCookie(platform, header)

    private fun clearBrowserData() {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        WebStorage.getInstance().deleteAllData()
        WebViewDatabase.getInstance(this).clearFormData()
    }

    private fun cleanupWebView() {
        val wv = webView ?: return
        webView = null
        runCatching {
            wv.stopLoading()
            wv.loadUrl("about:blank")
            wv.clearHistory()
            wv.clearCache(true)
            wv.removeAllViews()
            wv.destroy()
        }
        clearBrowserData()
    }

    companion object {
        const val EXTRA_PLATFORM = "platform"
        const val RESULT_FALLBACK = RESULT_FIRST_USER
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36"
        /** 诊断日志只写平台 / 事件 / 主机名 / 错误码，不写完整 URL、Cookie、页面内容或输入。 */
        private const val LOG_TAG = "SakiWebLogin"
    }

    private class WebViewHolder {
        var webView: WebView? = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Composable
    private fun LiveWebLoginContent(
        config: LiveWebLoginConfig,
        platformName: String,
        allowCapture: Boolean,
        onToggleCapture: (Boolean) -> Unit,
        onBindWebView: (WebView) -> Unit,
        onSaveSessdata: (String) -> Boolean,
        onSaveCookie: (String) -> Boolean,
        onSuccess: () -> Unit,
        onFallback: () -> Unit,
        onClose: () -> Unit
    ) {
        val context = LocalContext.current
        val holder = remember { WebViewHolder() }
        val prepared = remember { mutableStateOf(false) }
        val detected = remember { mutableStateOf(false) }
        val loading = remember { mutableStateOf(true) }
        val failed = remember { mutableStateOf("") }
        val saving = remember { mutableStateOf(false) }
        var saved by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()

        val loadingText = stringResource(R.string.account_web_login_loading)
        val detectedText = stringResource(R.string.account_web_login_detected)
        val blockedText = stringResource(R.string.account_web_login_page_blocked, platformName)
        val notDetectedText = stringResource(R.string.account_web_login_not_detected, platformName)
        val saveFailedText = stringResource(R.string.account_web_login_save_failed)
        val loadFailedText = stringResource(R.string.account_web_login_load_failed)
        val sslFailedText = stringResource(R.string.account_web_login_ssl_failed)
        /** 诊断用：只取主机名，日志里不写完整 URL。 */
        val safeHost: (String?) -> String = { url ->
            runCatching { java.net.URI(url.orEmpty()).host }.getOrNull().orEmpty()
        }

        BackHandler(enabled = true) { onClose() }

        // 只做登录态检测，不自动保存；真正保存必须用户点「已完成登录」。
        LaunchedEffect(prepared.value) {
            if (!prepared.value) return@LaunchedEffect
            val wv = holder.webView ?: return@LaunchedEffect
            while (isActive && !saved) {
                delay(1_500L)
                if (holder.webView !== wv) break
                val raw = readCookieLists(config)
                val has = if (config.biliSessdata) {
                    LiveWebLoginPolicy.captureSessdata(raw) != null
                } else {
                    LiveWebLoginPolicy.captureCookie(raw, config) != null
                }
                if (has) {
                    detected.value = true
                    if (failed.value.isNotEmpty()) failed.value = ""
                    loading.value = false
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .imePadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onClose) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.account_web_login_close)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.account_web_login_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = platformName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
                // 页面空白 / 加载到一半卡住时也能随时重新打开本平台登录入口（不用退出重进）。
                IconButton(
                    onClick = {
                        val wv = holder.webView
                        if (wv != null) {
                            failed.value = ""
                            loading.value = true
                            wv.loadUrl(config.pageUrl)
                        }
                    }
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.account_web_login_reload)
                    )
                }
                TextButton(onClick = { onToggleCapture(!allowCapture) }) {
                    Text(
                        text = stringResource(
                            if (allowCapture) R.string.account_web_login_capture_on
                            else R.string.account_web_login_capture_off
                        ),
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
            ) {
                Text(
                    text = stringResource(
                        when {
                            config.tapSignIn -> R.string.account_web_login_tip_tap
                            config.desktop -> R.string.account_web_login_tip_desktop
                            else -> R.string.account_web_login_tip
                        },
                        platformName
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            // 不再把 WebView 撑到 1280dp 再整体缩放（大纹理在部分页面上会白屏 / 触摸错位）：
            // 用 WebView 自身视口，桌面站点靠 useWideViewPort + loadWithOverviewMode + 双指缩放查看。
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color.White)
            ) {
                AndroidView(
                    factory = { ctx ->
                            WebView(ctx).also { wv ->
                                wv.setBackgroundColor(AndroidColor.WHITE)
                                wv.settings.apply {
                                    javaScriptEnabled = true
                                    domStorageEnabled = true
                                    databaseEnabled = true
                                    allowFileAccess = false
                                    allowContentAccess = false
                                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                    setSupportMultipleWindows(true)
                                    javaScriptCanOpenWindowsAutomatically = false
                                    setGeolocationEnabled(false)
                                    setSaveFormData(false)
                                    useWideViewPort = true
                                    loadWithOverviewMode = true
                                    builtInZoomControls = true
                                    displayZoomControls = false
                                    setSupportZoom(true)
                                    cacheMode = WebSettings.LOAD_DEFAULT
                                    userAgentString = if (config.desktop) DESKTOP_UA else MOBILE_UA
                                }
                                CookieManager.getInstance().apply {
                                    setAcceptCookie(true)
                                    setAcceptThirdPartyCookies(wv, true)
                                }
                                wv.webChromeClient = object : WebChromeClient() {
                                    override fun onPermissionRequest(request: PermissionRequest?) {
                                        request?.deny()
                                    }

                                    override fun onGeolocationPermissionsShowPrompt(
                                        origin: String?,
                                        callback: GeolocationPermissions.Callback?
                                    ) {
                                        callback?.invoke(origin, false, false)
                                    }

                                    /**
                                     * 登录按钮可能用 window.open / target=_blank 打开官方登录页。
                                     * 不弹出第二个窗口：用临时 WebView 接住第一次导航，白名单内的 https 地址
                                     * 交给主 WebView 打开（Cookie 同一份，登录态还在）；其它地址直接丢弃。
                                     */
                                    override fun onCreateWindow(
                                        view: WebView?,
                                        isDialog: Boolean,
                                        isUserGesture: Boolean,
                                        resultMsg: Message?
                                    ): Boolean {
                                        val opener = view ?: return false
                                        val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                                        val handled = java.util.concurrent.atomic.AtomicBoolean(false)
                                        // 新窗口只用来接住第一次导航地址；真正的页面在主导航 WebView 里打开。
                                        val handoff: (WebView?, String?) -> Unit = { source, target ->
                                            if (!target.isNullOrBlank() && handled.compareAndSet(false, true)) {
                                                if (LiveWebLoginPolicy.isAllowedNavigation(target, config)) {
                                                    opener.post { opener.loadUrl(target) }
                                                } else {
                                                    failed.value = blockedText
                                                    Log.w(
                                                        LOG_TAG,
                                                        "platform=${config.platform} event=blocked_popup " +
                                                            "host=${safeHost(target)}"
                                                    )
                                                }
                                                runCatching { source?.destroy() }
                                            }
                                        }
                                        val popup = WebView(opener.context).apply {
                                            settings.javaScriptEnabled = false
                                            settings.allowFileAccess = false
                                            settings.allowContentAccess = false
                                            webViewClient = object : WebViewClient() {
                                                override fun shouldOverrideUrlLoading(
                                                    v: WebView?,
                                                    request: WebResourceRequest?
                                                ): Boolean {
                                                    handoff(v, request?.url?.toString())
                                                    return true
                                                }

                                                override fun onPageStarted(
                                                    view: WebView?,
                                                    url: String?,
                                                    favicon: android.graphics.Bitmap?
                                                ) {
                                                    // 某些 WebView 版本对 window.open 的首次地址不回调
                                                    // shouldOverrideUrlLoading，只在页面开始加载时给出 URL。
                                                    handoff(view, url)
                                                }
                                            }
                                        }
                                        transport.webView = popup
                                        resultMsg.sendToTarget()
                                        // 兜底：新窗口若一直不导航（about:blank / JS 取消），15 秒后释放临时 WebView。
                                        opener.postDelayed({ runCatching { popup.destroy() } }, 15_000L)
                                        return true
                                    }

                                    override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                        val msg = consoleMessage ?: return false
                                        // 只记级别、来源主机与长度；页面 JS 可能把不可见内容放进日志，内容不落盘。
                                        if (msg.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                            Log.w(
                                                LOG_TAG,
                                                "platform=${config.platform} event=js_error " +
                                                    "host=${safeHost(msg.sourceId())} len=${msg.message()?.length ?: 0}"
                                            )
                                        }
                                        return true
                                    }
                                }
                                wv.webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?
                                    ): Boolean {
                                        val url = request?.url?.toString() ?: return true
                                        if (LiveWebLoginPolicy.isAllowedNavigation(url, config)) return false
                                        Log.w(
                                            LOG_TAG,
                                            "platform=${config.platform} event=blocked host=${safeHost(url)}"
                                        )
                                        failed.value = blockedText
                                        return true
                                    }

                                    override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                        loading.value = true
                                        failed.value = ""
                                        Log.i(
                                            LOG_TAG,
                                            "platform=${config.platform} event=page_start host=${safeHost(url)}"
                                        )
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        loading.value = false
                                        Log.i(
                                            LOG_TAG,
                                            "platform=${config.platform} event=page_finished host=${safeHost(url)}"
                                        )
                                    }

                                    override fun onReceivedSslError(
                                        view: WebView?,
                                        handler: SslErrorHandler?,
                                        error: SslError?
                                    ) {
                                        // 不提供「继续访问」：证书异常直接取消，避免凭据发往不可信站点。
                                        handler?.cancel()
                                        loading.value = false
                                        failed.value = sslFailedText
                                        Log.w(
                                            LOG_TAG,
                                            "platform=${config.platform} event=ssl_error host=${safeHost(error?.url)}"
                                        )
                                    }

                                    override fun onReceivedError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        error: WebResourceError?
                                    ) {
                                        if (request?.isForMainFrame == true) {
                                            loading.value = false
                                            failed.value = loadFailedText
                                            Log.w(
                                                LOG_TAG,
                                                "platform=${config.platform} event=main_error " +
                                                    "host=${safeHost(request.url?.toString())} code=${error?.errorCode}"
                                            )
                                        }
                                    }

                                    override fun onReceivedHttpError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        errorResponse: WebResourceResponse?
                                    ) {
                                        val status = errorResponse?.statusCode ?: 0
                                        if (request?.isForMainFrame == true && status >= 400) {
                                            loading.value = false
                                            failed.value = context.getString(
                                                R.string.account_web_login_http_failed,
                                                status
                                            )
                                            Log.w(
                                                LOG_TAG,
                                                "platform=${config.platform} event=http_error " +
                                                    "host=${safeHost(request.url?.toString())} status=$status"
                                            )
                                        }
                                    }
                                }

                                holder.webView = wv
                                onBindWebView(wv)

                                // 页面加载前清掉 WebView 里的旧 Cookie/Storage，再加载登录页。
                                // 清完再 loadUrl，避免旧账号 Cookie 被页面直接带回来。
                                val manager = CookieManager.getInstance()
                                WebStorage.getInstance().deleteAllData()
                                WebViewDatabase.getInstance(this@LiveWebLoginActivity).clearFormData()
                                wv.clearCache(true)
                                wv.clearHistory()
                                manager.removeAllCookies {
                                    this@LiveWebLoginActivity.runOnUiThread {
                                        if (!isFinishing && !isDestroyed && holder.webView === wv) {
                                            wv.loadUrl(config.pageUrl)
                                            prepared.value = true
                                        }
                                    }
                                }
                                manager.flush()
                            }
                        },
                    modifier = Modifier.fillMaxSize()
                )
            }

            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 3.dp,
                shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    val status = when {
                        failed.value.isNotEmpty() -> failed.value
                        detected.value -> detectedText
                        loading.value -> loadingText
                        else -> ""
                    }
                    if (status.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = status,
                                style = MaterialTheme.typography.bodySmall,
                                color = when {
                                    failed.value.isNotEmpty() -> MaterialTheme.colorScheme.error
                                    detected.value -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.weight(1f)
                            )
                            // 失败后不用关闭重进：从当前平台的登录入口重新加载，登录 Cookie 仍在。
                            if (failed.value.isNotEmpty() && prepared.value) {
                                TextButton(
                                    onClick = {
                                        val wv = holder.webView
                                        if (wv == null) {
                                            onFallback()
                                        } else {
                                            failed.value = ""
                                            loading.value = true
                                            wv.loadUrl(config.pageUrl)
                                        }
                                    }
                                ) {
                                    Text(
                                        text = stringResource(R.string.account_web_login_reload),
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TextButton(
                            onClick = onFallback,
                            enabled = !saving.value,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = stringResource(R.string.account_web_login_fallback),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Button(
                            onClick = {
                                if (saving.value) return@Button
                                val raw = readCookieLists(config)
                                val payload = if (config.biliSessdata) {
                                    LiveWebLoginPolicy.captureSessdata(raw)
                                } else {
                                    LiveWebLoginPolicy.captureCookie(raw, config)
                                }
                                if (payload == null) {
                                    failed.value = notDetectedText
                                    return@Button
                                }
                                saving.value = true
                                failed.value = ""
                                scope.launch {
                                    val ok = withContext(Dispatchers.IO) {
                                        if (config.biliSessdata) onSaveSessdata(payload)
                                        else onSaveCookie(payload)
                                    }
                                    if (ok) {
                                        saved = true
                                        onSuccess()
                                    } else {
                                        failed.value = saveFailedText
                                        saving.value = false
                                    }
                                }
                            },
                            enabled = !saving.value,
                            modifier = Modifier.weight(1.25f)
                        ) {
                            if (saving.value) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text(
                                text = stringResource(
                                    if (saving.value) R.string.account_web_login_saving
                                    else R.string.account_web_login_done
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }

    /** 读取配置里各站点的 Cookie；仅主线程调用（CookieManager 的要求）。 */
    private fun readCookieLists(config: LiveWebLoginConfig): List<String> {
        val manager = CookieManager.getInstance()
        return config.cookieHosts.mapNotNull { host ->
            runCatching { manager.getCookie("https://$host/") }.getOrNull()?.takeIf { it.isNotBlank() }
        }
    }
}
