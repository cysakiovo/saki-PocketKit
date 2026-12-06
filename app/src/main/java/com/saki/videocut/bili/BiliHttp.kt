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

    private object SessionCookieInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val extra = request.tag(SessionCookie::class.java)?.value
            if (extra.isNullOrBlank()) return chain.proceed(request)
            val existing = request.header("Cookie")
            val merged = if (existing.isNullOrBlank()) extra else "$existing; $extra"
            return chain.proceed(request.newBuilder().header("Cookie", merged).build())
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
