package com.saki.videocut.bili

import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 共享 HTTP 层。
 *
 * 本机直连 api.bilibili.com 的实测结论：
 *  - playurl 类端点的门槛是 UA：okhttp UA 走 /x/player/playurl 一律 412（返回「出错啦」HTML），
 *    换浏览器 UA 或把路径百分号编码成 /x%2Fplayer%2Fplayurl 即正常（见 Wbi.BROWSER_USER_AGENT）；
 *  - view / pagelist 等接口两种 UA 都能过；
 *  - m4s 流下载必须带 Referer: https://www.bilibili.com/ 且 UA 为 okhttp/4.12.0，否则 403。
 */
object BiliHttp {

    const val USER_AGENT: String = "okhttp/4.12.0"
    const val REFERER: String = "https://www.bilibili.com/"
    const val API_BASE: String = "https://api.bilibili.com"

    private const val HOME_URL = "https://www.bilibili.com/"
    private const val SPI_URL = "$API_BASE/x/frontend/finger/spi"

    /** 登录态 Cookie。OkHttp 的 BridgeInterceptor 会用 CookieJar 里的 Cookie 覆盖请求自带的 Cookie 头，
     *  所以 SESSDATA 通过 network interceptor 在 Bridge 之后合并。 */
    internal class SessionCookie(val value: String)

    internal object SessionCookieInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val existing = request.header("Cookie")
            val extra = request.tag(SessionCookie::class.java)?.value
            // network interceptor：每次真实网络请求（含重定向后的请求）都会重跑，
            // 所以按「当前请求的 host」判定，落到非 B 站域就不带 SESSDATA。
            val merged = sessionCookieHeader(request.url.host, existing, extra)
            // 带 SESSDATA 的请求只走 https：明文链路上 Cookie 会被中间人直接读到，
            // 宁可整个请求失败，也不静默降级成 http（https -> http 重定向同理）。
            if (!sessionCookieSchemeOk(request.url.isHttps, merged)) {
                throw IOException("拒绝在非 https 链接上发送 SESSDATA：host=" + request.url.host)
            }
            if (merged == existing) return chain.proceed(request)
            val builder = request.newBuilder()
            if (merged == null) builder.removeHeader("Cookie") else builder.header("Cookie", merged)
            return chain.proceed(builder.build())
        }
    }

    internal val cookieStore = MemoryCookieJar()

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .cookieJar(cookieStore)
        .addNetworkInterceptor(SessionCookieInterceptor)
        .build()

    /** 短链解析用：不跟随重定向，手动读 Location（bilibili 视频页本身会被 412）。 */
    internal val noRedirectClient: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    fun apiHeaders(sessdata: String? = null): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        headers["User-Agent"] = USER_AGENT
        headers["Referer"] = REFERER
        headers["Accept"] = "application/json, text/plain, */*"
        headers["Accept-Language"] = "zh-CN,zh;q=0.9"
        val s = sessdata?.trim()
        if (!s.isNullOrEmpty()) headers["Cookie"] = "SESSDATA=$s"
        return headers
    }

    fun cdnHeaders(): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        headers["Referer"] = REFERER
        headers["User-Agent"] = USER_AGENT
        return headers
    }

    @Volatile
    private var cookiesReady = false
    private val cookieMutex = Mutex()

    /** 首次访问前先拿 buvid3 等 Cookie，幂等。拿不到也不抛异常（接口不强制要求）。 */
    suspend fun ensureCookies() {
        if (cookiesReady) return
        cookieMutex.withLock {
            if (cookiesReady) return
            try {
                fetchText(HOME_URL, apiHeaders())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            if (!cookieStore.has("buvid3")) {
                try {
                    val json = getJson(listOf(SPI_URL), apiHeaders())
                    val root = JsonParser.parseString(json).takeIf { it.isJsonObject }?.asJsonObject
                    val data = root?.get("data")?.takeIf { it.isJsonObject }?.asJsonObject
                    val b3 = data?.get("b_3")?.takeIf { it.isJsonPrimitive }?.asString
                    val b4 = data?.get("b_4")?.takeIf { it.isJsonPrimitive }?.asString
                    if (!b3.isNullOrEmpty()) cookieStore.put("buvid3", b3)
                    if (!b4.isNullOrEmpty()) cookieStore.put("buvid4", b4)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
            cookiesReady = true
        }
    }

    internal suspend fun fetchText(
        url: String,
        headers: Map<String, String>,
        sessionCookie: String? = null
    ): String {
        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) -> builder.header(k, v) }
        val s = sessionCookie?.trim()
        if (!s.isNullOrEmpty()) builder.tag(SessionCookie::class.java, SessionCookie(s))
        return client.newCall(builder.build()).await().use { response ->
            response.body?.string().orEmpty()
        }
    }

    /** 依次尝试候选 URL，返回第一个 JSON 对象响应（以 "{" 开头）。全部失败抛 BiliException。 */
    internal suspend fun getJson(
        urls: List<String>,
        headers: Map<String, String>,
        sessionCookie: String? = null
    ): String {
        var lastError: Exception? = null
        for (url in urls) {
            try {
                val body = fetchText(url, headers, sessionCookie)
                if (body.trimStart().startsWith("{")) return body
                val snippet = body.take(80).replace('\n', ' ').replace('\r', ' ')
                lastError = BiliException("接口返回非 JSON 响应（可能被风控拦截）：$snippet")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: BiliException("请求失败")
    }
}

/** 内存 CookieJar：够用即可，不落盘。 */
internal class MemoryCookieJar : CookieJar {

    private val store = LinkedHashMap<String, Cookie>()

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val now = System.currentTimeMillis()
        for (cookie in cookies) {
            val key = keyOf(cookie)
            if (cookie.expiresAt <= now) store.remove(key) else store[key] = cookie
        }
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        val iterator = store.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value.expiresAt <= now) iterator.remove()
        }
        return store.values.filter { it.matches(url) }
    }

    @Synchronized
    fun put(name: String, value: String, domain: String = "bilibili.com") {
        store["$name@$domain"] = Cookie.Builder()
            .name(name)
            .value(value)
            .domain(domain)
            .path("/")
            .build()
    }

    @Synchronized
    fun has(name: String): Boolean = store.keys.any { it.substringBefore('@') == name }

    private fun keyOf(cookie: Cookie): String = cookie.name + "@" + cookie.domain
}

/** 协程友好的 enqueue：取消协程时同步 cancel 掉 OkHttp Call。 */
internal suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation {
        try {
            cancel()
        } catch (_: Throwable) {
        }
    }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWith(Result.failure(e))
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isCancelled) {
                response.close()
                return
            }
            cont.resumeWith(Result.success(response))
        }
    })
}

/** SESSDATA 允许发往的域（自身 + 任意子域）。 */
private val BILI_SESSION_HOST_SUFFIXES = listOf("bilibili.com", "hdslb.com")

/**
 * 判定某个 host 能不能收到 B 站登录态 SESSDATA。纯函数，无网络、无 Android 依赖。
 *
 * 白名单依据（核对自现有调用点）：
 *  - bilibili.com 及子域：BiliApi / SubtitleApi 的全部带 SESSDATA 请求都打 BiliHttp.API_BASE（api.bilibili.com）。
 *  - hdslb.com 及子域：B 站自有静态 / CDN 域。SubtitleApi.fetchCues 会把 SESSDATA tag 到字幕文件地址，
 *    而 subtitle_url 常是 aisubtitle.hdslb.com / i0.hdslb.com（见 SubtitleApi 顶部注释）。
 *
 * 其它 host 一律拒绝：evil.com、bilibili.com.evil.com、xbilibili.com 这类后缀 / 前缀仿冒都进不来。
 */
internal fun isBiliSessionHost(host: String?): Boolean {
    val h = host?.trim()?.trimEnd('.')?.lowercase() ?: return false
    if (h.isEmpty()) return false
    // 只接受裸主机名：带端口、路径、userinfo 的写法一律拒绝。
    if (h.any { it == ':' || it == '/' || it == '@' || it == '?' || it == '#' || it == ' ' }) return false
    return BILI_SESSION_HOST_SUFFIXES.any { h == it || h.endsWith(".$it") }
}

/** 从 Cookie 头里摘掉 SESSDATA 这一对，其余原样保留；本来就没有则返回 null。 */
internal fun stripSessionCookie(cookieHeader: String?): String? {
    if (cookieHeader.isNullOrBlank()) return null
    val kept = cookieHeader.split(';')
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.substringBefore('=').trim().equals("SESSDATA", ignoreCase = true) }
    return if (kept.isEmpty()) null else kept.joinToString("; ")
}

/**
 * 计算实际要发出的 Cookie 头。
 * host 不在白名单（[isBiliSessionHost]）时：tag 里的 SESSDATA 不附加，请求头里自带的 SESSDATA 也摘掉。
 * 返回 null 表示不带 Cookie 头。
 */
internal fun sessionCookieHeader(host: String?, existing: String?, extra: String?): String? {
    val allowed = isBiliSessionHost(host)
    val add = if (allowed) extra?.trim()?.takeIf { it.isNotEmpty() } else null
    val base = when {
        !allowed -> stripSessionCookie(existing)
        add == null -> existing?.takeIf { it.isNotBlank() }
        // 已有 SESSDATA 时先摘掉再追加，避免 BiliApi 里 apiHeaders(sessdata) 与 tag 撞出两份
        else -> stripSessionCookie(existing)
    }
    if (add == null) return base
    return if (base.isNullOrBlank()) add else "$base; $add"
}

/** Cookie 头里是否带 SESSDATA（名字不区分大小写，值不关心）。纯函数，无网络、无 Android 依赖。 */
internal fun hasSessionCookie(cookieHeader: String?): Boolean {
    if (cookieHeader.isNullOrBlank()) return false
    return cookieHeader.split(';')
        .any { it.trim().substringBefore('=').trim().equals("SESSDATA", ignoreCase = true) }
}

/**
 * 带 SESSDATA 的请求只允许走 https。纯函数，无网络、无 Android 依赖。
 *
 * @param isHttps 当前请求 URL 是否 https
 * @param cookieHeader 实际要发出的 Cookie 头（已按 [sessionCookieHeader] 的 host 白名单处理过）
 */
internal fun sessionCookieSchemeOk(isHttps: Boolean, cookieHeader: String?): Boolean =
    !hasSessionCookie(cookieHeader) || isHttps
