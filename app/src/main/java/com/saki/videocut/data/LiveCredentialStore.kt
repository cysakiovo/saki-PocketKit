package com.saki.videocut.data

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/**
 * 其它直播平台的 Cookie 凭据存储（B 站仍走 SettingsStore 的 SESSDATA 加密链路）。
 *
 * 整个 Map 加密后只写一个键，不写明文、不双写旧文件、不参与系统备份；
 * Keystore 不可用 / 密文损坏时一律按「未登录」返回空表，不崩。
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
        return write(next)
    }

    @Synchronized
    fun removeCookie(platform: String): Boolean {
        val current = readAll()
        if (!current.containsKey(platform)) return true
        return write(current - platform)
    }

    @Synchronized
    fun clear(): Boolean {
        return runCatching { prefs.edit().remove(KEY_COOKIES).commit() }.getOrDefault(false)
    }

    private fun write(values: Map<String, String>): Boolean {
        val plain = gson.toJson(values)
        val sealed = cipher.encrypt(plain) ?: return false
        return runCatching {
            prefs.edit().putString(KEY_COOKIES, sealed).commit()
        }.getOrDefault(false)
    }

    companion object {
        private const val PREFS_NAME = "live_credentials"
        private const val KEY_COOKIES = "cookies_enc"
        private const val MAX_COOKIE_LENGTH = 16384
        private val MAP_TYPE = object : TypeToken<Map<String, String>>() {}.type

        /** Cookie 请求头只能是单行可打印 ASCII；换行 / 控制字符 / 超长一律拒绝。 */
        fun normalize(raw: String): String? {
            val value = raw.trim()
            if (value.isEmpty() || value.length > MAX_COOKIE_LENGTH) return null
            if (value.any { it.code < 0x20 || it.code > 0x7e }) return null
            return value
        }
    }
}
