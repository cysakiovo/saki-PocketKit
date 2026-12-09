package com.saki.videocut.live.login

import com.google.gson.JsonObject
import com.saki.videocut.extract.ExtractHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * B 站网页版扫码登录（passport 的 web qrcode 接口）。
 *
 * 端点与字段都是本机 curl 实测出来的（2026-12-09，均 HTTP/2 200）：
 *
 * 1) 申请二维码
 *    GET https://passport.bilibili.com/x/passport-login/web/qrcode/generate
 *    {"code":0,"message":"OK","ttl":1,"data":{"url":"https://account.bilibili.com/h5/...qrcode_key=xxx","qrcode_key":"xxx"}}
 *    注意 ttl 恒为 1，**不是**二维码有效期；页面提示的有效期是 180 秒，这里用常量。
 *
 * 2) 轮询
 *    GET https://passport.bilibili.com/x/passport-login/web/qrcode/poll?qrcode_key=xxx
 *    未扫码：{"code":0,...,"data":{"url":"","code":86101,"message":"未扫码"}}
 *    过期：  {"code":0,...,"data":{"url":"","code":86038,"message":"二维码已失效"}}
 *    即外层 code 恒为 0，真正的状态在 data.code。
 *    成功（0）时 data.url 里带 SESSDATA=...，Set-Cookie 也可能带；两条路径都解析。
 *
 * 网络层复用 extract/ExtractHttp.kt（同一个 OkHttpClient、同一套 UA/Referer），不新建客户端。
 */
internal object BiliQrLogin {

    /** 二维码有效期。B 站网页端显示 180 秒；接口的 ttl 字段不可用（恒为 1）。 */
    const val QR_TTL_MS: Long = 180_000L

    /** 轮询间隔，B 站网页端也是 2 秒。 */
    const val POLL_INTERVAL_MS: Long = 2_000L

    private const val GENERATE_URL =
        "https://passport.bilibili.com/x/passport-login/web/qrcode/generate"
    private const val POLL_URL =
        "https://passport.bilibili.com/x/passport-login/web/qrcode/poll"
    private const val BILI_REFERER = "https://www.bilibili.com/"

    // data.code 取值，实测到前三个里的 86101 / 86038
    private const val CODE_SUCCESS = 0
    private const val CODE_WAITING = 86101
    private const val CODE_SCANNED = 86090
    private const val CODE_EXPIRED = 86038

    private const val COOKIE_NAME = "SESSDATA"

    /** 申请二维码的结果。 */
    sealed interface GenerateResult {
        data class Ok(val url: String, val qrcodeKey: String) : GenerateResult
        /** [debug] 只用于日志/排查，不会展示给用户。 */
        data class Failed(val debug: String) : GenerateResult
    }

    /** 一次轮询的结果。 */
    sealed interface PollResult {
        /** 登录成功，[sessdata] 是裸值（不带 SESSDATA= 前缀，与 AppState 的约定一致）。 */
        data class Success(val sessdata: String) : PollResult
        /** 还没扫。 */
        data object Waiting : PollResult
        /** 扫了但手机上没点确认。 */
        data object Scanned : PollResult
        /** 过期，需要刷新二维码。 */
        data object Expired : PollResult
        data class Failed(val debug: String) : PollResult
    }

    private fun biliHeaders(): Map<String, String> = ExtractHttp.headers(referer = BILI_REFERER)

    suspend fun generate(): GenerateResult = withContext(Dispatchers.IO) {
        try {
            val root = ExtractHttp.getJson(GENERATE_URL, biliHeaders())
            val code = root.intOr("code", -1)
            if (code != CODE_SUCCESS) {
                return@withContext GenerateResult.Failed(
                    "generate code=$code msg=" + root.strOr("message")
                )
            }
            val data = (root.get("data") as? JsonObject)
                ?: return@withContext GenerateResult.Failed("generate: no data")
            val url = data.strOr("url")
            val key = data.strOr("qrcode_key")
            if (url.isBlank() || key.isBlank()) {
                return@withContext GenerateResult.Failed("generate: blank url/key")
            }
            GenerateResult.Ok(url, key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            GenerateResult.Failed(e.javaClass.simpleName + ": " + (e.message ?: ""))
        }
    }

    suspend fun poll(qrcodeKey: String): PollResult = withContext(Dispatchers.IO) {
        try {
            val encoded = URLEncoder.encode(qrcodeKey, "UTF-8")
            val request = Request.Builder()
                .url(POLL_URL + "?qrcode_key=" + encoded)
                .apply { biliHeaders().forEach { (name, value) -> header(name, value) } }
                .get()
                .build()
            val (body, setCookies) = execute(request)
            parsePoll(body, setCookies)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PollResult.Failed(e.javaClass.simpleName + ": " + (e.message ?: ""))
        }
    }

    /** 解析轮询响应体：状态看 data.code，成功时 SESSDATA 优先取 url 参数，再退到 Set-Cookie。 */
    internal fun parsePoll(body: String, setCookies: List<String>): PollResult {
        val root = runCatching { ExtractHttp.parseObject(body) }.getOrNull()
            ?: return PollResult.Failed("poll: body is not json")
        val outer = root.intOr("code", -1)
        if (outer != CODE_SUCCESS) {
            return PollResult.Failed("poll code=$outer msg=" + root.strOr("message"))
        }
        val data = (root.get("data") as? JsonObject) ?: return PollResult.Failed("poll: no data")
        return when (val state = data.intOr("code", -1)) {
            CODE_SUCCESS -> {
                val fromUrl = sessdataFromUrl(data.strOr("url"))
                val sess = fromUrl ?: sessdataFromCookies(setCookies)
                if (sess == null) PollResult.Failed("success but no SESSDATA") else PollResult.Success(sess)
            }
            CODE_WAITING -> PollResult.Waiting
            CODE_SCANNED -> PollResult.Scanned
            CODE_EXPIRED -> PollResult.Expired
            else -> PollResult.Failed("poll data.code=" + state + " msg=" + data.strOr("message"))
        }
    }

    /** 从登录成功返回的 url 里抠出裸的 SESSDATA 值（参数是 URL 编码过的，需要解码一次）。 */
    internal fun sessdataFromUrl(url: String): String? {
        if (url.isBlank()) return null
        val query = url.substringAfter('?', "")
        if (query.isEmpty()) return null
        for (part in query.split('&')) {
            val idx = part.indexOf('=')
            if (idx <= 0) continue
            if (part.substring(0, idx) != COOKIE_NAME) continue
            val raw = part.substring(idx + 1)
            if (raw.isEmpty()) return null
            return runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrNull()?.takeIf { it.isNotBlank() }
        }
        return null
    }

    /** 从 Set-Cookie 头里抠出裸的 SESSDATA 值。 */
    internal fun sessdataFromCookies(setCookies: List<String>): String? {
        for (cookie in setCookies) {
            val pair = cookie.substringBefore(';').trim()
            if (!pair.startsWith(COOKIE_NAME + "=")) continue
            return pair.removePrefix(COOKIE_NAME + "=").trim().takeIf { it.isNotBlank() }
        }
        return null
    }

    /** 走 OkHttp 的异步调用，才能读到 Set-Cookie；取消协程时会顺带取消这次请求。 */
    private suspend fun execute(request: Request): Pair<String, List<String>> =
        suspendCancellableCoroutine { cont ->
            val call = ExtractHttp.client.newCall(request)
            cont.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use { r -> r.body?.string().orEmpty() to r.headers("Set-Cookie") }
                    }
                    if (cont.isActive) cont.resumeWith(result)
                }
            })
        }
    /** 取字符串字段；缺失或类型不符时给空串，避免 Gson 的 asString 抛异常。 */
    private fun JsonObject.strOr(key: String): String =
        runCatching { get(key)?.asString }.getOrNull().orEmpty()

    /** 取整数字段；缺失或类型不符时给默认值。 */
    private fun JsonObject.intOr(key: String, def: Int): Int =
        runCatching { get(key)?.asInt }.getOrNull() ?: def
}
