package com.saki.videocut.data

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/**
 * OAuth 授权凭据（只存本机，Android Keystore 加密）。
 *
 * access/refresh token 绝不写日志、不进 UI 状态；[toString] 固定脱敏。
 * [needsReconnect] 表示最近一次刷新失败，需要用户重新授权；此时 accessToken 可以为空。
 */
data class LiveOAuthCredential(
    val accessToken: String = "",
    val refreshToken: String = "",
    val expiresAtMs: Long = 0L,
    val scopes: String = "",
    val accountName: String = "",
    val needsReconnect: Boolean = false
) {
    override fun toString(): String =
        "LiveOAuthCredential(accessToken=<redacted>, refreshToken=<redacted>, " +
            "expiresAtMs=$expiresAtMs, scopes=$scopes, accountName=$accountName, " +
            "needsReconnect=$needsReconnect)"
}

/**
 * 其它直播平台的凭据存储（B 站仍走 SettingsStore 的 SESSDATA 加密链路）。
 *
 * - Cookie 表与 OAuth 凭据表分开加密，各写一个键，不写明文、不双写旧文件、不参与系统备份；
 * - Keystore 不可用 / 密文损坏时一律按「未登录」返回空表，不崩；
 * - 只接受单行可见 ASCII 的 token / Cookie，拒绝换行等头注入字符。
 */
class LiveCredentialStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val cipher: SecretCipher = KeystoreSecretCipher()
    private val gson = Gson()

    @Synchronized
    fun readAll(): Map<String, String> {
        val sealed = prefs.getString(KEY_COOKIES, null) ?: return emptyMap()
        val plain = cipher.decrypt(sealed) ?: return emptyMap()
        return runCatching {
            gson.fromJson<Map<String, String>>(plain, MAP_TYPE) ?: emptyMap()
        }.getOrDefault(emptyMap()).filterValues { normalize(it) != null }
    }

    @Synchronized
    fun setCookie(platform: String, cookie: String): Boolean {
        val clean = normalize(cookie) ?: return false
        val next = readAll().toMutableMap()
        next[platform] = clean
        return write(KEY_COOKIES, next)
    }

    @Synchronized
    fun removeCookie(platform: String): Boolean {
        val current = readAll()
        if (!current.containsKey(platform)) return true
        return write(KEY_COOKIES, current - platform)
    }

    @Synchronized
    fun readOAuthAll(): Map<String, LiveOAuthCredential> {
        val sealed = prefs.getString(KEY_OAUTH, null) ?: return emptyMap()
        val plain = cipher.decrypt(sealed) ?: return emptyMap()
        return runCatching {
            gson.fromJson<Map<String, LiveOAuthCredential>>(plain, OAUTH_MAP_TYPE) ?: emptyMap()
        }.getOrDefault(emptyMap()).mapNotNull { (platform, credential) ->
            if (platform.isBlank() || platform.length > 128) return@mapNotNull null
            sanitizeCredential(credential)?.let { platform to it }
        }.toMap()
    }

    @Synchronized
    fun setOAuth(platform: String, credential: LiveOAuthCredential): Boolean {
        if (platform.isBlank() || platform.length > 128) return false
        val clean = sanitizeCredential(credential) ?: return false
        val next = readOAuthAll().toMutableMap()
        next[platform] = clean
        return write(KEY_OAUTH, next)
    }

    @Synchronized
    fun removeOAuth(platform: String): Boolean {
        val current = readOAuthAll()
        if (!current.containsKey(platform)) return true
        return write(KEY_OAUTH, current - platform)
    }

    @Synchronized
    fun clear(): Boolean {
        return runCatching {
            prefs.edit().remove(KEY_COOKIES).remove(KEY_OAUTH).commit()
        }.getOrDefault(false)
    }

    private fun write(key: String, values: Map<String, *>): Boolean {
        val plain = gson.toJson(values)
        val sealed = cipher.encrypt(plain) ?: return false
        return runCatching {
            prefs.edit().putString(key, sealed).commit()
        }.getOrDefault(false)
    }

    companion object {
        private const val PREFS_NAME = "live_credentials"
        private const val KEY_COOKIES = "cookies_enc"
        private const val KEY_OAUTH = "oauth_enc"
        const val MAX_COOKIE_LENGTH = 16384
        const val MAX_TOKEN_LENGTH = 8192
        private const val MAX_ACCOUNT_NAME_LENGTH = 80
        private val MAP_TYPE = object : TypeToken<Map<String, String>>() {}.type
        private val OAUTH_MAP_TYPE = object : TypeToken<Map<String, LiveOAuthCredential>>() {}.type

        /** Cookie 请求头只能是单行可打印 ASCII；换行 / 控制字符 / 超长一律拒绝。 */
        fun normalize(raw: String): String? {
            val value = raw.trim()
            if (value.isEmpty() || value.length > MAX_COOKIE_LENGTH) return null
            if (value.any { it.code < 0x20 || it.code > 0x7e }) return null
            return value
        }

        /** OAuth token 只接受可见 ASCII（0x21–0x7E）；空值由调用方决定是否允许。 */
        fun normalizeToken(raw: String, maxLength: Int = MAX_TOKEN_LENGTH): String? {
            val value = raw.trim()
            if (value.isEmpty() || value.length > maxLength) return null
            if (value.any { it.code < 0x21 || it.code > 0x7e }) return null
            return value
        }

        /** 展示名只留可打印字符，去控制符/换行与双向文本控制符并限长；空名允许。 */
        fun sanitizeAccountName(raw: String): String =
            raw.filter { ch ->
                ch == ' ' || (ch.code in 0x21..0x7e) ||
                    (ch.code > 0x7f && ch !in "\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069")
            }
                .trim()
                .take(MAX_ACCOUNT_NAME_LENGTH)

        private fun sanitizeCredential(credential: LiveOAuthCredential): LiveOAuthCredential? {
            val access = if (credential.accessToken.isBlank()) {
                ""
            } else {
                normalizeToken(credential.accessToken) ?: return null
            }
            val refresh = if (credential.refreshToken.isBlank()) {
                ""
            } else {
                normalizeToken(credential.refreshToken) ?: return null
            }
            // 未标记需要重连时必须有 access token；重连态可为空。
            if (access.isEmpty() && !credential.needsReconnect) return null
            val scopes = credential.scopes.trim()
            if (scopes.length > 1024 || scopes.any { it.code < 0x20 || it.code > 0x7e }) return null
            return LiveOAuthCredential(
                accessToken = access,
                refreshToken = refresh,
                expiresAtMs = credential.expiresAtMs.coerceAtLeast(0L),
                scopes = scopes,
                accountName = sanitizeAccountName(credential.accountName),
                needsReconnect = credential.needsReconnect
            )
        }
    }
}
