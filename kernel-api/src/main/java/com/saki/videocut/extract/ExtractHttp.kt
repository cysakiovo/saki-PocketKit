package com.saki.videocut.extract

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** 各平台解析器共用的 HTTP 工具：浏览器 UA、JSON、手动跟随短链。 */
object ExtractHttp {

    const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    const val MOBILE_UA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1"

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /** 不自动跟随重定向：短链要自己读 Location */
    val noRedirectClient: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val FORM_MEDIA = "application/x-www-form-urlencoded; charset=utf-8".toMediaType()
    private val URL_REGEX = Regex("""https?://[^\s"'<>]+""")

    fun headers(
        referer: String? = null,
        ua: String = BROWSER_UA,
        cookie: String? = null,
        extra: Map<String, String> = emptyMap()
    ): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        map["User-Agent"] = ua
        map["Accept"] = "*/*"
        map["Accept-Language"] = "zh-CN,zh;q=0.9,en;q=0.8"
        if (!referer.isNullOrBlank()) map["Referer"] = referer
        if (!cookie.isNullOrBlank()) map["Cookie"] = cookie
        map.putAll(extra)
        return map
    }

    suspend fun getText(url: String, headers: Map<String, String> = emptyMap()): String =
        execute(client, request(url, headers).get().build()).body

    suspend fun getJson(url: String, headers: Map<String, String> = emptyMap()): JsonObject =
        parseObject(getText(url, headers))

    suspend fun postJson(url: String, body: String, headers: Map<String, String> = emptyMap()): JsonObject =
        parseObject(execute(client, request(url, headers).post(body.toRequestBody(JSON_MEDIA)).build()).body)

    /** 表单 POST（application/x-www-form-urlencoded）；斗鱼 getH5PlayV1 等平台接口需要。 */
    suspend fun postForm(url: String, form: String, headers: Map<String, String> = emptyMap()): JsonObject =
        parseObject(execute(client, request(url, headers).post(form.toRequestBody(FORM_MEDIA)).build()).body)

    /** 手动跟随 30x，返回最终地址。 */
    suspend fun expand(url: String, headers: Map<String, String> = emptyMap(), maxHops: Int = 5): String {
        var current = url
        repeat(maxHops) {
            val location = execute(noRedirectClient, request(current, headers).get().build(), readBody = false).location
                ?: return current
            current = resolveUrl(current, location)
        }
        return current
    }

    fun parseObject(text: String): JsonObject =
        runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
            ?: throw ExtractException("接口返回的不是 JSON，可能被风控拦截了")

    /** 从分享文案里取出第一个 http(s) 链接 */
    fun firstUrl(text: String): String? =
        URL_REGEX.find(text)?.value?.trimEnd('，', '。', ',', '.', ';', '；', '"', '\'', ')', '）', '】', ']', '!', '！', '?', '？')

    fun hostOf(url: String): String =
        runCatching { URI(url).host.orEmpty() }.getOrDefault("").lowercase().removePrefix("www.")

    fun hostMatches(url: String, vararg domains: String): Boolean {
        val host = hostOf(url)
        return domains.any { host == it || host.endsWith(".$it") }
    }

    fun queryParam(url: String, name: String): String? =
        runCatching {
            val raw = URI(url).rawQuery ?: return null
            raw.split('&').firstNotNullOfOrNull { part ->
                val idx = part.indexOf('=')
                if (idx > 0 && part.substring(0, idx) == name) part.substring(idx + 1) else null
            }
        }.getOrNull()

    private fun request(url: String, headers: Map<String, String>): Request.Builder {
        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) -> builder.header(k, v) }
        return builder
    }

    private fun resolveUrl(base: String, location: String): String =
        runCatching { URI(base).resolve(location).toString() }.getOrDefault(location)

    private data class HttpResult(val code: Int, val body: String, val location: String?)

    private suspend fun execute(client: OkHttpClient, request: Request, readBody: Boolean = true): HttpResult =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { r ->
                        val body = if (readBody) r.body?.string().orEmpty() else ""
                        if (cont.isActive) cont.resume(HttpResult(r.code, body, r.header("Location")))
                    }
                }
            })
        }
}
