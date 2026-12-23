package com.saki.videocut.live

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.saki.videocut.extract.ExtractException
import com.saki.videocut.extract.ExtractHttp
import kotlinx.coroutines.CancellationException

/**
 * 直播平台的公共常量与 JSON / URL 小工具。
 *
 * 放在 kernel-api 是为了让 App 与可热更新的 kernel 共用同一套平台 key / 解析工具；
 * 网络层仍完全复用 extract/ExtractHttp.kt，不新建 OkHttpClient。
 * 这里不引用任何 Android 资源，错误只抛 [LiveException] 的错误码。
 */
object LiveHttp {

    const val PLATFORM_BILIBILI = "bilibili"
    const val PLATFORM_DOUYU = "douyu"
    const val PLATFORM_HUYA = "huya"
    const val PLATFORM_DIRECT = "direct"

    /* ---- 其余平台 key（32 个 A 档站内解析；Bigo / niconico 仅入口与浏览器跳转） ---- */

    // 国内 15 站
    const val PLATFORM_DOUYIN = "douyin"
    const val PLATFORM_KUAISHOU = "kuaishou"
    const val PLATFORM_YY = "yy"
    const val PLATFORM_NETEASECC = "neteasecc"
    const val PLATFORM_ACFUN = "acfun"
    const val PLATFORM_MAOYIN = "maoyin"
    const val PLATFORM_INKE = "inke"
    const val PLATFORM_KILAKILA = "kilakila"
    const val PLATFORM_XIAOHONGSHU = "xiaohongshu"
    const val PLATFORM_WEIBO = "weibo"
    const val PLATFORM_JD = "jd"
    const val PLATFORM_KUGOU = "kugou"
    const val PLATFORM_BAIDU = "baidu"
    const val PLATFORM_LIUJIANFANG = "liujianfang"
    const val PLATFORM_LOOK = "look"

    // 海外 16 站
    const val PLATFORM_TWITCH = "twitch"
    const val PLATFORM_SOOP = "soop"
    const val PLATFORM_YOUTUBE = "youtube"
    const val PLATFORM_TIKTOK = "tiktok"
    const val PLATFORM_KICK = "kick"
    const val PLATFORM_CHZZK = "chzzk"
    const val PLATFORM_BIGO = "bigo"
    const val PLATFORM_LIVE17 = "17live"
    const val PLATFORM_LIVEME = "liveme"
    const val PLATFORM_SHOWROOM = "showroom"
    const val PLATFORM_NICONICO = "niconico"
    const val PLATFORM_PICARTO = "picarto"
    const val PLATFORM_TWITCASTING = "twitcasting"
    const val PLATFORM_FC2 = "fc2"
    const val PLATFORM_STEAM = "steam"
    const val PLATFORM_PANDATV = "pandatv"

    const val BILI_REFERER = "https://live.bilibili.com/"
    const val DOUYU_REFERER = "https://www.douyu.com/"
    const val HUYA_REFERER = "https://www.huya.com/"

    /** 虎牙 profileRoom 接口只对微信内置浏览器 UA 返回完整数据，其它 UA 拿到的是空壳 */
    const val HUYA_UA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 MicroMessenger/8.0.40(0x1800282a) NetType/WIFI Language/zh_CN"

    const val HLS_MIME = "application/vnd.apple.mpegurl"
    const val FLV_MIME = "video/x-flv"

    /** 用户输入 → 规范化 URL：支持整段分享文案、无协议头写法和直链 */
    fun normalize(input: String): String? {
        val raw = input.trim()
        if (raw.isEmpty()) return null
        ExtractHttp.firstUrl(raw)?.let { return it }
        if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) return raw
        if (raw.contains('.') && !raw.contains(' ')) return "https://" + raw
        return null
    }

    /** 补协议头，只为 hostOf / hostMatches 能正确解析 */
    fun asUrl(url: String): String = if (url.contains("://")) url else "https://" + url

    /** 统一把网络异常包成 LiveException（错误码），UI 层再按语言映射文案。 */
    suspend fun json(url: String, headers: Map<String, String>): JsonObject =
        try {
            ExtractHttp.getJson(url, headers)
        } catch (e: LiveException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: ExtractException) {
            throw LiveException(LiveErrorCode.NETWORK, cause = e)
        } catch (e: Throwable) {
            throw LiveException(LiveErrorCode.NETWORK, cause = e)
        }

    /**
     * 取 URL 路径里的第一段连续数字（房间号）。
     * B 站 live.bilibili.com/5440、斗鱼 www.douyu.com/6979222、虎牙 huya.com/441195 都是这个形状。
     */
    fun pathId(url: String): String? {
        val u = asUrl(url)
        val afterHost = u.substringAfter("://", "")
        val path = if (afterHost.contains('/')) afterHost.substringAfter('/') else ""
        val clean = path.substringBefore('?').substringBefore('#')
        val digits = StringBuilder()
        for (ch in clean) {
            if (ch.isDigit()) {
                digits.append(ch)
            } else if (digits.isNotEmpty()) {
                break
            }
        }
        val value = digits.toString()
        return if (value.isEmpty()) null else value
    }
}

fun JsonObject?.fieldObj(name: String): JsonObject? =
    this?.get(name)?.let { if (it.isJsonObject) it.asJsonObject else null }

fun JsonObject?.fieldArr(name: String): JsonArray? =
    this?.get(name)?.let { if (it.isJsonArray) it.asJsonArray else null }

fun JsonArray?.objAt(index: Int): JsonObject? {
    val arr = this ?: return null
    if (index < 0 || index >= arr.size()) return null
    val element = arr[index] ?: return null
    return if (element.isJsonObject) element.asJsonObject else null
}

fun JsonObject?.fieldStr(name: String): String {
    val element = this?.get(name) ?: return ""
    if (element.isJsonNull || !element.isJsonPrimitive) return ""
    return runCatching { element.asString }.getOrDefault("")
}

fun JsonObject?.fieldInt(name: String, def: Int): Int {
    val element = this?.get(name) ?: return def
    if (element.isJsonNull || !element.isJsonPrimitive) return def
    return runCatching { element.asInt }.getOrDefault(def)
}

fun JsonObject?.fieldLong(name: String): Long? {
    val element = this?.get(name) ?: return null
    if (element.isJsonNull || !element.isJsonPrimitive) return null
    return runCatching { element.asLong }.getOrNull()
}
