package com.saki.videocut.live.login

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.saki.videocut.BuildConfig
import com.saki.videocut.data.LiveCredentialStore
import com.saki.videocut.extract.ExtractHttp
import com.saki.videocut.live.LiveHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.URI
import kotlin.coroutines.resume

/**
 * 国外平台的官方 OAuth 配置与协议（YouTube=Google，Twitch=Twitch）。
 *
 * 这里只做设备授权流程（RFC 8628）：App 展示 user code，用户在系统浏览器完成授权，
 * App 轮询 token；不把 Google/Twitch 登录页放进 WebView（Google 明确禁止内嵌 WebView 登录）。
 *
 * client id / secret 属于公开客户端凭据：由 CI 或未跟踪的 local.properties 注入，不进仓库，
 * 但会打进 APK，不能当作机密。未配置时对应 OAuth 入口隐藏。
 */
object LiveOAuthConfig {
    const val SCOPES_YOUTUBE = "https://www.googleapis.com/auth/youtube.readonly"
    const val SCOPES_TWITCH = "user:read:follows"

    val googleClientId: String get() = BuildConfig.GOOGLE_OAUTH_CLIENT_ID.trim()
    val googleClientSecret: String get() = BuildConfig.GOOGLE_OAUTH_CLIENT_SECRET.trim()
    val twitchClientId: String get() = BuildConfig.TWITCH_OAUTH_CLIENT_ID.trim()

    fun isConfigured(platform: String): Boolean = when (platform) {
        LiveHttp.PLATFORM_YOUTUBE -> googleClientId.isNotEmpty() && googleClientSecret.isNotEmpty()
        LiveHttp.PLATFORM_TWITCH -> twitchClientId.isNotEmpty()
        else -> false
    }

    fun deviceAuthorizationEndpoint(platform: String): String? = when (platform) {
        LiveHttp.PLATFORM_YOUTUBE -> "https://oauth2.googleapis.com/device/code"
        LiveHttp.PLATFORM_TWITCH -> "https://id.twitch.tv/oauth2/device"
        else -> null
    }

    fun tokenEndpoint(platform: String): String? = when (platform) {
        LiveHttp.PLATFORM_YOUTUBE -> "https://oauth2.googleapis.com/token"
        LiveHttp.PLATFORM_TWITCH -> "https://id.twitch.tv/oauth2/token"
        else -> null
    }

    fun revokeEndpoint(platform: String): String? = when (platform) {
        LiveHttp.PLATFORM_YOUTUBE -> "https://oauth2.googleapis.com/revoke"
        LiveHttp.PLATFORM_TWITCH -> "https://id.twitch.tv/oauth2/revoke"
        else -> null
    }

    fun verificationHostAllowed(platform: String, host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        return when (platform) {
            LiveHttp.PLATFORM_YOUTUBE -> h == "google.com" || h.endsWith(".google.com")
            LiveHttp.PLATFORM_TWITCH -> h == "twitch.tv" || h.endsWith(".twitch.tv")
            else -> false
        }
    }
}

/** 一次设备授权申请的结果；[deviceCode] 只留在内存。 */
internal data class OAuthDeviceAuthorization(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
    val expiresInSec: Int,
    val intervalSec: Int
) {
    override fun toString(): String =
        "OAuthDeviceAuthorization(deviceCode=<redacted>, userCode=<redacted>, " +
            "verificationUrl=$verificationUrl, expiresInSec=$expiresInSec, intervalSec=$intervalSec)"
}

/** token 端点返回的访问凭据。 */
internal data class OAuthTokenSet(
    val accessToken: String,
    val refreshToken: String,
    val expiresInSec: Int,
    val scopes: String
) {
    override fun toString(): String =
        "OAuthTokenSet(accessToken=<redacted>, refreshToken=<redacted>, " +
            "expiresInSec=$expiresInSec, scopes=$scopes)"
}

internal sealed interface OAuthStartOutcome {
    data class Success(val authorization: OAuthDeviceAuthorization) : OAuthStartOutcome
    data object Failure : OAuthStartOutcome
}

internal sealed interface OAuthTokenOutcome {
    data class Success(val tokens: OAuthTokenSet) : OAuthTokenOutcome
    data object Pending : OAuthTokenOutcome
    data object SlowDown : OAuthTokenOutcome
    data object Denied : OAuthTokenOutcome
    data object Expired : OAuthTokenOutcome
    data object InvalidGrant : OAuthTokenOutcome
    data object Failure : OAuthTokenOutcome
}

/** 纯协议解析：不联网，方便单测覆盖设备流的所有分支。 */
internal object LiveOAuthProtocol {

    private const val MAX_CODE_LENGTH = 2048
    private const val MAX_URL_LENGTH = 2048

    fun trustedVerificationUrl(platform: String, raw: String?): String? {
        val url = raw?.trim().orEmpty()
        if (url.isEmpty() || url.length > MAX_URL_LENGTH) return null
        if (url.any { it.code < 0x20 || it.code > 0x7e }) return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (uri.userInfo != null) return null
        if (uri.port != -1 && uri.port != 443) return null
        val host = uri.host ?: return null
        if (!LiveOAuthConfig.verificationHostAllowed(platform, host)) return null
        return url
    }

    fun parseDeviceAuthorization(platform: String, json: JsonObject?): OAuthStartOutcome {
        if (json == null) return OAuthStartOutcome.Failure
        val error = json.str("error") ?: json.str("message")
        if (!error.isNullOrBlank()) return OAuthStartOutcome.Failure
        val deviceCode = cleanCode(json.str("device_code")) ?: return OAuthStartOutcome.Failure
        val userCode = cleanUserCode(json.str("user_code")) ?: return OAuthStartOutcome.Failure
        val rawUrl = json.str("verification_url") ?: json.str("verification_uri")
        val verificationUrl = trustedVerificationUrl(platform, rawUrl) ?: return OAuthStartOutcome.Failure
        val interval = (json.int("interval") ?: 5).coerceIn(5, 60)
        val expiresIn = (json.int("expires_in") ?: 1800).coerceIn(60, 3600)
        return OAuthStartOutcome.Success(
            OAuthDeviceAuthorization(
                deviceCode = deviceCode,
                userCode = userCode,
                verificationUrl = verificationUrl,
                expiresInSec = expiresIn,
                intervalSec = interval
            )
        )
    }

    /**
     * 解析 token 端点响应（设备轮询与 refresh 共用）。
     * 不把原始错误正文/错误描述放进结果，避免日志或异常带出凭据。
     */
    fun parseTokenResponse(httpCode: Int, json: JsonObject?): OAuthTokenOutcome {
        val error = (json?.str("error") ?: json?.str("message")).orEmpty().lowercase()
        if (error.isNotEmpty()) {
            return when {
                error == "authorization_pending" -> OAuthTokenOutcome.Pending
                error == "slow_down" -> OAuthTokenOutcome.SlowDown
                error == "access_denied" || error == "authorization_denied" -> OAuthTokenOutcome.Denied
                error == "expired_token" ||
                    error == "invalid device code" ||
                    error == "invalid_grant" -> OAuthTokenOutcome.InvalidGrant
                else -> OAuthTokenOutcome.Failure
            }
        }
        if (httpCode !in 200..299) {
            return if (httpCode == 401 || httpCode == 403) OAuthTokenOutcome.InvalidGrant
            else OAuthTokenOutcome.Failure
        }
        val root = json ?: return OAuthTokenOutcome.Failure
        val access = LiveCredentialStore.normalizeToken(root.str("access_token").orEmpty())
            ?: return OAuthTokenOutcome.Failure
        val refreshRaw = root.str("refresh_token").orEmpty()
        val refresh = if (refreshRaw.isBlank()) {
            ""
        } else {
            LiveCredentialStore.normalizeToken(refreshRaw) ?: return OAuthTokenOutcome.Failure
        }
        val expiresIn = (root.int("expires_in") ?: 3600).coerceIn(60, 86_400)
        val scopes = parseScopes(root) ?: return OAuthTokenOutcome.Failure
        return OAuthTokenOutcome.Success(
            OAuthTokenSet(access, refresh, expiresIn, scopes)
        )
    }

    private fun parseScopes(root: JsonObject): String? {
        val element = root.get("scope") ?: return ""
        if (element.isJsonArray) {
            val array = element as JsonArray
            val parts = ArrayList<String>(array.size())
            for (item in array) {
                if (!item.isJsonPrimitive || !item.asJsonPrimitive.isString) return null
                val value = item.asString
                if (value.length > 512) return null
                parts.add(value)
            }
            val joined = parts.joinToString(" ")
            return joined.takeIf { it.length <= 2048 && it.all { ch -> ch.code in 0x20..0x7e } }
        }
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString) return null
        val value = element.asString
        return value.takeIf { it.length <= 2048 && it.all { ch -> ch.code in 0x20..0x7e } }
    }

    private fun cleanCode(raw: String?): String? {
        val v = raw?.trim().orEmpty()
        if (v.isEmpty() || v.length > MAX_CODE_LENGTH) return null
        if (v.any { it.code < 0x21 || it.code > 0x7e }) return null
        return v
    }

    private fun cleanUserCode(raw: String?): String? {
        val v = raw?.trim().orEmpty()
        if (v.isEmpty() || v.length > 64) return null
        if (v.any { it.code < 0x21 || it.code > 0x7e }) return null
        return v
    }

    private fun JsonObject.str(name: String): String? {
        val element = get(name) ?: return null
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString) return null
        return runCatching { element.asString }.getOrNull()
    }

    private fun JsonObject.int(name: String): Int? {
        val element = get(name) ?: return null
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isNumber) return null
        return runCatching { element.asInt }.getOrNull()
    }
}

/**
 * OAuth 网络客户端。所有端点都是硬编码的官方地址；未跟随重定向，避免 Authorization 被带去别的主机。
 * token 只放表单体或 Authorization 头，绝不放 URL；不打印请求/响应正文。
 */
internal class LiveOAuthClient {

    /** 只读网络客户端：不跟随重定向，避免 token 被重定向到非官方主机。 */
    private val http = ExtractHttp.client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun startDevice(platform: String): OAuthStartOutcome {
        if (!LiveOAuthConfig.isConfigured(platform)) return OAuthStartOutcome.Failure
        val clientId = clientId(platform) ?: return OAuthStartOutcome.Failure
        val endpoint = LiveOAuthConfig.deviceAuthorizationEndpoint(platform)
            ?: return OAuthStartOutcome.Failure
        val params = when (platform) {
            LiveHttp.PLATFORM_YOUTUBE -> linkedMapOf(
                "client_id" to clientId,
                "scope" to LiveOAuthConfig.SCOPES_YOUTUBE
            )
            LiveHttp.PLATFORM_TWITCH -> linkedMapOf(
                "client_id" to clientId,
                "scopes" to LiveOAuthConfig.SCOPES_TWITCH
            )
            else -> return OAuthStartOutcome.Failure
        }
        val result = post(endpoint, params) ?: return OAuthStartOutcome.Failure
        val json = parseObject(result.second)
        if (result.first !in 200..299) return OAuthStartOutcome.Failure
        return LiveOAuthProtocol.parseDeviceAuthorization(platform, json)
    }

    suspend fun pollDevice(platform: String, deviceCode: String): OAuthTokenOutcome {
        val clientId = clientId(platform) ?: return OAuthTokenOutcome.Failure
        val endpoint = LiveOAuthConfig.tokenEndpoint(platform) ?: return OAuthTokenOutcome.Failure
        val params = when (platform) {
            LiveHttp.PLATFORM_YOUTUBE -> linkedMapOf(
                "client_id" to clientId,
                "client_secret" to LiveOAuthConfig.googleClientSecret,
                "device_code" to deviceCode,
                "grant_type" to "urn:ietf:params:oauth:grant-type:device_code"
            )
            LiveHttp.PLATFORM_TWITCH -> linkedMapOf(
                "client_id" to clientId,
                "scopes" to LiveOAuthConfig.SCOPES_TWITCH,
                "device_code" to deviceCode,
                "grant_type" to "urn:ietf:params:oauth:grant-type:device_code"
            )
            else -> return OAuthTokenOutcome.Failure
        }
        val result = post(endpoint, params) ?: return OAuthTokenOutcome.Failure
        return LiveOAuthProtocol.parseTokenResponse(result.first, parseObject(result.second))
    }

    suspend fun refresh(platform: String, refreshToken: String): OAuthTokenOutcome {
        val clientId = clientId(platform) ?: return OAuthTokenOutcome.Failure
        val endpoint = LiveOAuthConfig.tokenEndpoint(platform) ?: return OAuthTokenOutcome.Failure
        val params = when (platform) {
            LiveHttp.PLATFORM_YOUTUBE -> linkedMapOf(
                "client_id" to clientId,
                "client_secret" to LiveOAuthConfig.googleClientSecret,
                "refresh_token" to refreshToken,
                "grant_type" to "refresh_token"
            )
            LiveHttp.PLATFORM_TWITCH -> linkedMapOf(
                "client_id" to clientId,
                "refresh_token" to refreshToken,
                "grant_type" to "refresh_token"
            )
            else -> return OAuthTokenOutcome.Failure
        }
        val result = post(endpoint, params) ?: return OAuthTokenOutcome.Failure
        return LiveOAuthProtocol.parseTokenResponse(result.first, parseObject(result.second))
    }

    /** 取账号显示名；失败不影响登录本身，返回空串，由 UI 用平台占位名。 */
    suspend fun fetchAccountName(platform: String, accessToken: String): String {
        val token = LiveCredentialStore.normalizeToken(accessToken) ?: return ""
        return try {
            when (platform) {
                LiveHttp.PLATFORM_YOUTUBE -> {
                    val request = Request.Builder()
                        .url("https://www.googleapis.com/youtube/v3/channels?part=snippet&mine=true")
                        .header("Authorization", "Bearer $token")
                        .header("Accept", "application/json")
                        .get()
                        .build()
                    val result = execute(request) ?: return ""
                    if (result.first !in 200..299) return ""
                    val json = parseObject(result.second) ?: return ""
                    val items = json.getAsJsonArray("items") ?: return ""
                    val first = items.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: return ""
                    val snippet = first.getAsJsonObject("snippet") ?: return ""
                    val title = snippet.get("title")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                    LiveCredentialStore.sanitizeAccountName(title)
                }
                LiveHttp.PLATFORM_TWITCH -> {
                    val clientId = LiveOAuthConfig.twitchClientId
                    if (clientId.isEmpty()) return ""
                    val request = Request.Builder()
                        .url("https://api.twitch.tv/helix/users")
                        .header("Authorization", "Bearer $token")
                        .header("Client-Id", clientId)
                        .header("Accept", "application/json")
                        .get()
                        .build()
                    val result = execute(request) ?: return ""
                    if (result.first !in 200..299) return ""
                    val json = parseObject(result.second) ?: return ""
                    val data = json.getAsJsonArray("data") ?: return ""
                    val first = data.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: return ""
                    val name = first.get("display_name")?.takeIf { it.isJsonPrimitive }?.asString
                        ?: first.get("login")?.takeIf { it.isJsonPrimitive }?.asString
                        ?: ""
                    LiveCredentialStore.sanitizeAccountName(name)
                }
                else -> ""
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            ""
        }
    }

    suspend fun revoke(platform: String, token: String) {
        val clean = LiveCredentialStore.normalizeToken(token) ?: return
        val endpoint = LiveOAuthConfig.revokeEndpoint(platform) ?: return
        val clientId = clientId(platform) ?: return
        val params = when (platform) {
            LiveHttp.PLATFORM_YOUTUBE -> linkedMapOf("token" to clean)
            LiveHttp.PLATFORM_TWITCH -> linkedMapOf("client_id" to clientId, "token" to clean)
            else -> return
        }
        post(endpoint, params)
    }

    private fun clientId(platform: String): String? = when (platform) {
        LiveHttp.PLATFORM_YOUTUBE -> LiveOAuthConfig.googleClientId.ifEmpty { null }
        LiveHttp.PLATFORM_TWITCH -> LiveOAuthConfig.twitchClientId.ifEmpty { null }
        else -> null
    }

    private suspend fun post(endpoint: String, params: Map<String, String>): Pair<Int, String>? {
        val form = FormBody.Builder().apply { params.forEach { (k, v) -> add(k, v) } }.build()
        val request = Request.Builder()
            .url(endpoint)
            .header("Accept", "application/json")
            .post(form)
            .build()
        return execute(request)
    }

    /** 返回 HTTP 状态码与受限长度的响应体；网络异常或取消返回 null / 抛出取消。 */
    private suspend fun execute(request: Request): Pair<Int, String>? = withContext(Dispatchers.IO) {
        try {
            suspendCancellableCoroutine<Pair<Int, String>?> { cont ->
                val call = http.newCall(request)
                cont.invokeOnCancellation { runCatching { call.cancel() } }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (cont.isActive) cont.resume(null)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        val result = runCatching {
                            response.use { r ->
                                r.code to r.peekBody(MAX_RESPONSE_BYTES).string()
                            }
                        }.getOrNull()
                        if (cont.isActive) cont.resume(result)
                    }
                })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseObject(body: String?): JsonObject? {
        if (body.isNullOrBlank() || body.length > MAX_RESPONSE_BYTES) return null
        return runCatching {
            val element = JsonParser.parseString(body)
            if (element.isJsonObject) element.asJsonObject else null
        }.getOrNull()
    }

    private companion object {
        const val MAX_RESPONSE_BYTES = 64L * 1024
    }
}
