package com.saki.videocut.bili

import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * B 站 Web 端 wbi 签名。
 *
 * 算法（与 SocialSisterYi/bilibili-API-collect 文档、yt-dlp、yutto 三处实现逐项核对一致）：
 *  1. GET /x/web-interface/nav → data.wbi_img.img_url / sub_url，取文件名（去扩展名）得 img_key / sub_key；
 *     未登录时 nav 返回 code -101，但 data.wbi_img 依然可用。
 *  2. raw = img_key + sub_key，按 [mixinKeyEncTab] 逐个取字符拼接，截前 32 位 = mixin_key。
 *  3. 参与签名的参数加上 wts（秒级时间戳），按键名升序排列，值里过滤掉 !'()* 四个字符，
 *     再做 URL 编码（空格必须是 %20，不能是 +）。
 *  4. w_rid = md5(query + mixin_key)，小写十六进制。
 *
 * 实测（本机直连 api.bilibili.com）：
 *  - /x/player/wbi/playurl 只有浏览器 UA 能过，okhttp UA 一律 HTTP 412（而 view 等接口恰好相反），
 *    所以调用方必须给这个端点单独覆盖 User-Agent，见 [BROWSER_USER_AGENT]；
 *  - 签名正确性用 /x/space/wbi/acc/info 交叉验证：独立 Python 实现算出的 w_rid 与本实现逐字节一致，
 *    带正确 w_rid 时接口返回 code 0；w_rid 错误或 Cookie 组合不完整（只带 buvid3、加 b_nut 等）时
 *    返回 -352 / -403 风控，与签名本身无关。
 */
object Wbi {

    /** img_key + sub_key 的重排索引表（64 项，取前 32 位拼出 mixin_key）。 */
    val mixinKeyEncTab: IntArray = intArrayOf(
        46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35,
        27, 43, 5, 49, 33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13,
        37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
        22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36, 20, 34, 44, 52
    )

    const val NAV_PATH: String = "/x/web-interface/nav"

    /** playurl 的 wbi 端点（旧 /x/player/playurl 已废弃）。 */
    const val PLAYURL_WBI_PATH: String = "/x/player/wbi/playurl"

    /** wbi playurl 端点专用 UA：okhttp UA 在本机会被 WAF 判定 412。 */
    const val BROWSER_USER_AGENT: String =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    /** 密钥缓存有效期：官方每天轮换，30 分钟刷新一次足够。 */
    private const val KEY_TTL_MS = 30 * 60 * 1000L
    private const val MAX_ATTEMPTS = 3
    private const val FILTER_CHARS = "!'()*"
    private const val KEY_LENGTH = 32
    private val HEX = "0123456789abcdef".toCharArray()

    private val mutex = Mutex()

    @Volatile
    private var cachedKeys: Pair<String, String>? = null

    @Volatile
    private var cachedAt = 0L

    @Volatile
    private var cachedMixinKey: String? = null

    /**
     * 取 (img_key, sub_key)。带内存缓存（[KEY_TTL_MS] 内直接返回）与失败重试（最多 [MAX_ATTEMPTS] 次）。
     * 全部失败抛 [BiliException]。
     */
    suspend fun keys(): Pair<String, String> {
        val cached = cachedKeys
        if (cached != null && isFresh()) return cached
        return mutex.withLock {
            val again = cachedKeys
            if (again != null && isFresh()) return@withLock again
            var lastError: Exception? = null
            repeat(MAX_ATTEMPTS) { attempt ->
                try {
                    val pair = fetchKeys()
                    cachedKeys = pair
                    cachedAt = System.currentTimeMillis()
                    cachedMixinKey = mixinKey(pair.first, pair.second)
                    return@withLock pair
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                    if (attempt < MAX_ATTEMPTS - 1) delay(400L * (attempt + 1))
                }
            }
            throw BiliException("获取 wbi 密钥失败：${lastError?.message ?: "未知错误"}")
        }
    }

    /**
     * 给参数加 wts 与 w_rid，返回新 Map（不修改入参）。必须先成功调用过 [keys]，否则抛 [BiliException]。
     * 返回值保持「升序参数 + w_rid 末尾」的顺序，可直接交给 [query] 拼 URL。
     */
    fun sign(params: MutableMap<String, String>): Map<String, String> {
        val mixin = cachedMixinKey ?: throw BiliException("wbi 密钥未就绪，请先调用 Wbi.keys()")
        val work = LinkedHashMap<String, String>()
        for ((key, value) in params) {
            if (key.isEmpty()) continue
            work[key] = value.filterNot { it in FILTER_CHARS }
        }
        work["wts"] = (System.currentTimeMillis() / 1000L).toString()
        val sorted = work.toSortedMap()
        val wRid = md5(query(sorted) + mixin)
        val signed = LinkedHashMap<String, String>(sorted.size + 1)
        signed.putAll(sorted)
        signed["w_rid"] = wRid
        return signed
    }

    /** img_key + sub_key 按 [mixinKeyEncTab] 重排取前 32 位。 */
    fun mixinKey(imgKey: String, subKey: String): String {
        val raw = imgKey + subKey
        val builder = StringBuilder(KEY_LENGTH)
        for (index in mixinKeyEncTab) {
            if (index < raw.length) builder.append(raw[index])
            if (builder.length == KEY_LENGTH) break
        }
        return builder.toString()
    }

    /** 按 Map 迭代顺序拼 query，键值都做 URL 编码，空格编码为 %20。 */
    fun query(params: Map<String, String>): String =
        params.entries.joinToString("&") { (key, value) -> "${encode(key)}=${encode(value)}" }

    /** 清掉缓存，强制下次 [keys] 重新拉取。 */
    fun clearCache() {
        cachedKeys = null
        cachedMixinKey = null
        cachedAt = 0L
    }

    private fun isFresh(): Boolean = System.currentTimeMillis() - cachedAt < KEY_TTL_MS

    private suspend fun fetchKeys(): Pair<String, String> {
        BiliHttp.ensureCookies()
        val json = BiliHttp.getJson(listOf(BiliHttp.API_BASE + NAV_PATH), BiliHttp.apiHeaders())
        val root = JsonParser.parseString(json).takeIf { it.isJsonObject }?.asJsonObject
            ?: throw BiliException("nav 响应不是 JSON 对象")
        val data = root.getAsJsonObject("data")
            ?: throw BiliException("nav 响应缺少 data（code=${root.get("code")?.asString}）")
        val wbiImg = data.getAsJsonObject("wbi_img")
            ?: throw BiliException("nav 响应缺少 wbi_img")
        val imgKey = keyOf(wbiImg.get("img_url")?.takeIf { it.isJsonPrimitive }?.asString)
        val subKey = keyOf(wbiImg.get("sub_url")?.takeIf { it.isJsonPrimitive }?.asString)
        return imgKey to subKey
    }

    /** https://i0.hdslb.com/bfs/wbi/<32位hex>.png → <32位hex> */
    private fun keyOf(url: String?): String {
        val name = url?.trim()?.substringAfterLast('/')?.substringBefore('.')?.trim().orEmpty()
        if (name.length != KEY_LENGTH) throw BiliException("wbi 密钥格式异常：$url")
        return name
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun md5(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        val out = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val b = digest[i].toInt() and 0xFF
            out[i * 2] = HEX[b ushr 4]
            out[i * 2 + 1] = HEX[b and 0x0F]
        }
        return String(out)
    }
}
