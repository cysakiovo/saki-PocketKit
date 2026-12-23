// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from pure_live (https://github.com/liuchuancong/pure_live), AGPL-3.0.
package com.saki.videocut.kernel.impl.live

import com.google.gson.JsonObject
import com.saki.videocut.extract.ExtractException
import com.saki.videocut.extract.ExtractHttp
import com.saki.videocut.live.LiveErrorCode
import com.saki.videocut.live.LiveException
import com.saki.videocut.live.LiveHttp
import com.saki.videocut.live.LiveStream
import com.saki.videocut.live.fieldArr
import com.saki.videocut.live.fieldInt
import com.saki.videocut.live.fieldObj
import com.saki.videocut.live.fieldStr
import com.saki.videocut.live.objAt
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 斗鱼 H5 取流签名（匿名公开接口）。
 *
 * 参考 pure_live `lib/core/network/douyu_utils.dart`（buildSignedData / requestHeaders /
 * _fetchEncryptionKey）与 `lib/shared/platforms/douyu/douyu_site.dart`（parsePlayUrl /
 * parseCdnCodes / parsePlayQualities），来源 commit `21a333f`，AGPL-3.0。
 *
 * 流程：
 * 1. GET `/wgapi/livenc/liveweb/websec/getEncryption?did=<did>` 取一次性加密描述符
 *    （key / rand_str / enc_data / enc_time / expire_at / is_special）；
 * 2. secret = MD5 迭代 enc_time 次（每次 MD5(secret + key)），
 *    auth = MD5(secret + key + salt)，salt = is_special ? "" : roomId + tt；
 * 3. 表单 POST `/lapi/live/getH5PlayV1/<roomId>`，带 enc_data / tt / did / auth / cdn / rate ...
 * 4. 按响应里的 multirates × cdnsWithName 逐档位/线路取流。
 */
internal object DouyuSigner {

    private const val API_ENC = "https://www.douyu.com/wgapi/livenc/liveweb/websec/getEncryption"
    private const val API_PLAY = "https://www.douyu.com/lapi/live/getH5PlayV1/"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

    data class EncryptionKey(
        val key: String,
        val randStr: String,
        val encTime: Int,
        val encData: String,
        val expireAt: Long,
        val isSpecial: Boolean,
        val fetchedAtSeconds: Long
    )

    data class RateOption(val rate: Int, val label: String)

    private val random = SecureRandom()

    /** 匿名访客的进程级 DID；与 getEncryption 的 did 查询、签名表单、Cookie 三处保持一致。 */
    val deviceId: String by lazy {
        val chars = "0123456789abcdef"
        buildString(32) { repeat(32) { append(chars[random.nextInt(16)]) } }
    }

    private val keyMutex = Mutex()
    @Volatile
    private var cachedKey: EncryptionKey? = null
    @Volatile
    private var cachedKeyDid: String? = null

    fun cookieHeader(): String = "dy_did=$deviceId; acf_did=$deviceId"

    fun headers(roomId: String = ""): Map<String, String> {
        val referer = if (roomId.isBlank()) "https://www.douyu.com/" else "https://www.douyu.com/$roomId"
        return ExtractHttp.headers(referer = referer, ua = UA, cookie = cookieHeader()) + mapOf(
            "Accept" to "application/json, text/plain, */*",
            "Origin" to "https://www.douyu.com"
        )
    }

    fun playbackHeaders(roomId: String): Map<String, String> = mapOf(
        "Origin" to "https://www.douyu.com",
        "Referer" to "https://www.douyu.com/$roomId",
        "User-Agent" to UA,
        "Cookie" to cookieHeader()
    )

    private fun nowSeconds(): Long = System.currentTimeMillis() / 1000L

    private fun isUsable(key: EncryptionKey?, now: Long): Boolean {
        if (key == null) return false
        return key.expireAt > now + 5 &&
            key.encTime in 1..16 &&
            key.key.isNotBlank() &&
            key.randStr.isNotBlank() &&
            key.encData.isNotBlank()
    }

    private suspend fun encryption(forceRefresh: Boolean = false): EncryptionKey {
        val now = nowSeconds()
        val current = cachedKey
        if (!forceRefresh && cachedKeyDid == deviceId && isUsable(current, now) && now - (current?.fetchedAtSeconds ?: 0) < 300) {
            return current!!
        }
        return keyMutex.withLock {
            val lockedNow = nowSeconds()
            val locked = cachedKey
            if (!forceRefresh && cachedKeyDid == deviceId && isUsable(locked, lockedNow) &&
                lockedNow - (locked?.fetchedAtSeconds ?: 0) < 300
            ) {
                return@withLock locked!!
            }
            val root = LiveHttp.json(API_ENC + "?did=" + encode(deviceId), headers())
            val data = root.fieldObj("data")
                ?: throw LiveException(LiveErrorCode.DOUYU_SIGN, cause = IllegalStateException("encryption data missing"))
            val parsed = EncryptionKey(
                key = data.fieldStr("key"),
                randStr = data.fieldStr("rand_str"),
                encTime = data.fieldInt("enc_time", 0),
                encData = data.fieldStr("enc_data"),
                expireAt = parseLong(data.fieldStr("expire_at")) ?: 0L,
                isSpecial = data.fieldStr("is_special") == "1",
                fetchedAtSeconds = nowSeconds()
            )
            if (!isUsable(parsed, nowSeconds())) {
                throw LiveException(LiveErrorCode.DOUYU_SIGN, cause = IllegalStateException("encryption descriptor invalid"))
            }
            cachedKey = parsed
            cachedKeyDid = deviceId
            parsed
        }
    }

    /** 纯函数：由已验证的描述符生成 getH5PlayV1 的 application/x-www-form-urlencoded 表单。 */
    internal fun buildSignedForm(
        encryption: EncryptionKey,
        roomId: String,
        timestampSeconds: Long,
        rate: Int,
        cdn: String,
        did: String = deviceId
    ): String {
        require(encryption.encTime in 1..16) { "invalid enc_time" }
        var secret = encryption.randStr
        repeat(encryption.encTime) {
            secret = md5Hex(secret + encryption.key)
        }
        val salt = if (encryption.isSpecial) "" else roomId + timestampSeconds
        val auth = md5Hex(secret + encryption.key + salt)
        val fields = linkedMapOf(
            "enc_data" to encryption.encData,
            "tt" to timestampSeconds.toString(),
            "did" to did,
            "auth" to auth,
            "cdn" to cdn,
            "rate" to rate.toString(),
            "hevc" to "0",
            "fa" to "0",
            "ive" to "0",
            "ver" to "Douyu_new",
            "iar" to "0"
        )
        return fields.entries.joinToString("&") { (k, v) -> encode(k) + "=" + encode(v) }
    }

    private fun encode(value: String): String =
        runCatching { URLEncoder.encode(value, "UTF-8") }.getOrDefault(value)

    private fun md5Hex(value: String): String {
        val md = MessageDigest.getInstance("MD5")
        val bytes = md.digest(value.toByteArray(Charsets.UTF_8))
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xff
            out.append("0123456789abcdef"[v ushr 4])
            out.append("0123456789abcdef"[v and 0x0f])
        }
        return out.toString()
    }

    /**
     * 请求 getH5PlayV1 并返回 data 对象。
     * @throws LiveException NETWORK（网络/非 JSON）或 DOUYU_SIGN（接口错误码）
     */
    suspend fun requestPlayData(roomId: String, rate: Int = -1, cdn: String = ""): JsonObject {
        var lastError: Throwable? = null
        for (attempt in 0 until 2) {
            try {
                val encryption = encryption(forceRefresh = attempt > 0)
                val form = buildSignedForm(encryption, roomId, nowSeconds(), rate, cdn)
                val root = ExtractHttp.postForm(API_PLAY + roomId, form, headers(roomId))
                val error = root.fieldInt("error", root.fieldInt("code", -1))
                if (error != 0) {
                    throw LiveException(LiveErrorCode.DOUYU_SIGN, detail = error)
                }
                return root.fieldObj("data")
                    ?: throw LiveException(LiveErrorCode.DOUYU_SIGN, cause = IllegalStateException("play data missing"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: LiveException) {
                lastError = e
                if (attempt == 1) throw e
            } catch (e: ExtractException) {
                lastError = e
                if (attempt == 1) throw LiveException(LiveErrorCode.NETWORK, cause = e)
            } catch (e: Exception) {
                lastError = e
                if (attempt == 1) throw LiveException(LiveErrorCode.NETWORK, cause = e)
            }
        }
        throw LiveException(LiveErrorCode.NETWORK, cause = lastError)
    }

    fun parseRates(data: JsonObject): List<RateOption> {
        val rates = data.fieldArr("multirates")
        val out = ArrayList<RateOption>()
        if (rates != null) {
            for (i in 0 until rates.size()) {
                val item = rates.objAt(i) ?: continue
                val rate = item.fieldInt("rate", Int.MIN_VALUE)
                if (rate == Int.MIN_VALUE) continue
                if (out.any { it.rate == rate }) continue
                val name = item.fieldStr("name").trim()
                out += RateOption(rate, name.ifEmpty { rate.toString() })
            }
        }
        if (out.isEmpty()) {
            val rate = parseLong(data.fieldStr("rate"))?.toInt() ?: -1
            out += RateOption(rate, "默认")
        }
        return out
    }

    fun parseCdnCodes(data: JsonObject): List<String> {
        val out = ArrayList<String>()
        val cdns = data.fieldArr("cdnsWithName")
        if (cdns != null) {
            for (i in 0 until cdns.size()) {
                val item = cdns.objAt(i) ?: continue
                val code = item.fieldStr("cdn").trim()
                if (code.isNotEmpty() && code !in out) out += code
            }
        }
        val current = data.fieldStr("rtmp_cdn").trim()
        if (current.isNotEmpty() && current !in out) out.add(0, current)
        if (out.isEmpty()) out += ""
        return out
    }

    /** 参考 douyu_site.parsePlayUrl：优选取完整播放地址，缺省按 rtmp_url/flv_url 拼接，再兜底其它字段。 */
    fun parsePlayUrl(data: JsonObject): String? {
        val live = unescapeHtml(data.fieldStr("rtmp_live").trim())
        if (isPlayableUrl(live)) return live
        for (baseKey in listOf("rtmp_url", "flv_url")) {
            val base = unescapeHtml(data.fieldStr(baseKey).trim())
            if (base.isEmpty() || live.isEmpty()) continue
            val combined = base.trimEnd('/') + "/" + live.trimStart('/')
            if (isPlayableUrl(combined)) return combined
        }
        for (key in listOf("player_1", "stream_url", "url")) {
            val value = unescapeHtml(data.fieldStr(key).trim())
            if (isPlayableUrl(value)) return value
        }
        val flvUrl = unescapeHtml(data.fieldStr("flv_url").trim())
        if (isDirectMediaUrl(flvUrl)) return flvUrl
        return null
    }

    private fun isPlayableUrl(value: String): Boolean {
        if (value.isBlank()) return false
        return try {
            val uri = java.net.URI(value)
            val host = uri.host ?: return false
            val scheme = uri.scheme?.lowercase() ?: return false
            host.isNotEmpty() && scheme in setOf("http", "https", "rtmp")
        } catch (_: Exception) {
            false
        }
    }

    private fun isDirectMediaUrl(value: String): Boolean {
        if (!isPlayableUrl(value)) return false
        val path = runCatching { java.net.URI(value).path?.lowercase().orEmpty() }.getOrDefault("")
        return path.endsWith(".flv") || path.endsWith(".m3u8") || path.endsWith(".mp4")
    }

    private fun parseLong(value: String): Long? = value.trim().toLongOrNull()

    /**
     * 按 rates × cdns 拉取线路；并行请求，单条失败跳过。
     * @param onlyRate 只取指定档位；null 表示全部档位
     */
    suspend fun resolveStreams(roomId: String, data: JsonObject, onlyRate: RateOption? = null): List<LiveStream> {
        val rates = parseRates(data).let { list -> if (onlyRate == null) list else list.filter { it.rate == onlyRate.rate }.ifEmpty { listOf(onlyRate) } }
        val cdns = parseCdnCodes(data)
        val streams = coroutineScope {
            rates.flatMap { rate ->
                cdns.map { cdn ->
                    async {
                        try {
                            val playData = if (rate.rate == -1 && cdn.isEmpty()) data else requestPlayData(roomId, rate.rate, cdn)
                            val url = parsePlayUrl(playData) ?: return@async null
                            LiveStream(
                                url = patchExpire(url),
                                mimeType = if (isHls(url)) LiveHttp.HLS_MIME else LiveHttp.FLV_MIME,
                                quality = rate.label,
                                headers = playbackHeaders(roomId)
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }.distinctBy { it.url }
        return streams
    }

    private fun patchExpire(url: String): String =
        if (url.contains("expire=300") && url.contains("fcdn=ws")) "$url&expire=0" else url

    private fun isHls(url: String): Boolean =
        url.substringBefore('?').endsWith(".m3u8", ignoreCase = true) || url.contains(".m3u8?", ignoreCase = true)
}
