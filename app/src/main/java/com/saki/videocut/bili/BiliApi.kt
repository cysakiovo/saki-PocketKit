package com.saki.videocut.bili

import com.saki.videocut.model.PlayResult
import com.saki.videocut.model.VideoInfo
import com.saki.videocut.model.VideoPage
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

data class ParsedRef(val bvid: String?, val aid: Long?, val page: Int = 1, val rawInput: String = "")

class BiliException(message: String, val code: Int = -1) : Exception(message)

interface BiliApi {
    /** 接受用户粘贴的任意文本：完整 bilibili 链接、b23.tv 短链、单独的 BVxxx / av123、分享文案里夹带的链接。 */
    suspend fun resolve(input: String): ParsedRef

    /** 视频详情：标题、封面、时长、UP 主、分P 列表（含 cid）。 */
    suspend fun fetchVideoInfo(ref: ParsedRef): VideoInfo

    /** 播放地址。qn=0 表示让服务端默认；走 DASH（fnval=4048）。sessdata 为空时无登录态。 */
    suspend fun fetchPlay(ref: ParsedRef, cid: Long, qn: Int = 0, sessdata: String? = null): PlayResult
}

object BiliApiImpl : BiliApi {

    private const val MAX_REDIRECTS = 6
    private const val API = BiliHttp.API_BASE

    /** 风控 / 限流类错误码：换下一个端点或参数组合再试，其余错误码直接抛给调用方。 */
    private val RETRYABLE_CODES = setOf(-412, -352, -509, -799, -400)

    override suspend fun resolve(input: String): ParsedRef {
        BiliParser.parseInput(input)?.let { return it }
        val link = BiliParser.extractLink(input)
            ?: throw BiliException("无法识别 B 站视频链接或 BV/av 号")
        val resolved = followShortLink(link) ?: throw BiliException("短链解析失败：$link")
        return resolved.copy(rawInput = input)
    }

    /** 手动跟随 Location：b23.tv 的 302 指向 bilibili 视频页，而视频页本身会被 412，所以不抓页面。 */
    private suspend fun followShortLink(link: String): ParsedRef? {
        var current = link
        repeat(MAX_REDIRECTS) {
            val request = Request.Builder().url(current).apply {
                BiliHttp.apiHeaders().forEach { (k, v) -> header(k, v) }
            }.build()
            val response = try {
                BiliHttp.noRedirectClient.newCall(request).await()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return null
            }
            var next: String? = null
            response.use { resp ->
                val location = resp.header("Location")
                if (!location.isNullOrBlank()) {
                    next = current.toHttpUrlOrNull()?.resolve(location)?.toString() ?: location
                } else {
                    val body = try {
                        resp.body?.string().orEmpty()
                    } catch (_: Exception) {
                        ""
                    }
                    BiliParser.parseInput(body)?.let { return it }
                }
            }
            val target = next ?: return null
            BiliParser.parseInput(target)?.let { return it }
            current = target
        }
        return null
    }

    override suspend fun fetchVideoInfo(ref: ParsedRef): VideoInfo {
        BiliHttp.ensureCookies()
        val idParam = viewIdParam(ref) ?: throw BiliException("缺少 bvid / aid")
        val headers = BiliHttp.apiHeaders()
        val urls = listOf(
            "$API/x/web-interface/view?$idParam",
            "$API/x%2Fweb-interface%2Fview?$idParam"
        )
        var lastError: Exception? = null
        for (url in urls) {
            val json = try {
                BiliHttp.getJson(listOf(url), headers)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                continue
            }
            val info = try {
                BiliParser.parseView(json)
            } catch (e: BiliException) {
                if (e.code in RETRYABLE_CODES) {
                    lastError = e
                    continue
                }
                throw e
            }
            if (info.pages.isNotEmpty()) return info
            val pages = fetchPageList(idParam, headers)
            return if (pages.isNotEmpty()) info.copy(pages = pages) else info
        }
        throw lastError ?: BiliException("获取视频详情失败")
    }

    private suspend fun fetchPageList(idParam: String, headers: Map<String, String>): List<VideoPage> {
        val json = try {
            BiliHttp.getJson(
                listOf("$API/x/player/pagelist?$idParam", "$API/x%2Fplayer%2Fpagelist?$idParam"),
                headers
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return emptyList()
        }
        return try {
            BiliParser.parsePageList(json)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun fetchPlay(ref: ParsedRef, cid: Long, qn: Int, sessdata: String?): PlayResult {
        BiliHttp.ensureCookies()
        val idParam = playIdParam(ref) ?: throw BiliException("缺少 bvid / aid")
        val headers = BiliHttp.apiHeaders(sessdata)
        val sessionCookie = sessdata?.trim()?.takeIf { it.isNotEmpty() }?.let { "SESSDATA=$it" }
        val qnParam = if (qn > 0) "&qn=$qn" else ""
        val base = "$idParam&cid=$cid$qnParam&fnver=0&fourk=1"
        val paramVariants = listOf(
            "$base&fnval=4048",
            "$base&fnval=1&platform=html5&high_quality=1"
        )
        // 实测：普通 /x/player/playurl 在本机会被风控（HTTP 412 / code -412），
        // 百分号编码路径 /x%2Fplayer%2Fplayurl 稳定返回 JSON，所以编码路径排第一。
        val pathVariants = listOf("/x%2Fplayer%2Fplayurl", "/x/player/playurl")

        var lastError: Exception? = null
        var fallback: PlayResult? = null

        // 0) wbi 签名正规方案：/x/player/wbi/playurl（旧 /x/player/playurl 已废弃）。
        // 实测该端点只放行浏览器 UA，okhttp UA 一律 HTTP 412，所以这里单独覆盖 User-Agent；
        // 任何失败（网络异常 / 风控码 / 密钥失效）只记录错误，继续走下面的兜底链。
        try {
            val id = playIdEntry(ref) ?: throw BiliException("缺少 bvid / aid")
            Wbi.keys()
            val wbiParams = mutableMapOf(
                id.first to id.second,
                "cid" to cid.toString(),
                "fnval" to "4048",
                "fnver" to "0",
                "fourk" to "1"
            )
            if (qn > 0) wbiParams["qn"] = qn.toString()
            val signedUrl = "$API${Wbi.PLAYURL_WBI_PATH}?${Wbi.query(Wbi.sign(wbiParams))}"
            val signedJson = BiliHttp.getJson(
                listOf(signedUrl),
                headers + ("User-Agent" to Wbi.BROWSER_USER_AGENT),
                sessionCookie
            )
            val signedResult = BiliParser.parsePlay(signedJson)
            if (signedResult.streams.isNotEmpty()) return signedResult
            if (fallback == null) fallback = signedResult
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastError = e
        }

        // 1) 浏览器 UA 的普通路径：实测 /x/player/playurl 只要带浏览器 UA 就返回 200，
        //    412 的真正门槛是 okhttp UA，所以这组排在编码路径之前。
        for (params in paramVariants) {
            val json = try {
                BiliHttp.getJson(
                    listOf("$API/x/player/playurl?$params"),
                    headers + ("User-Agent" to Wbi.BROWSER_USER_AGENT),
                    sessionCookie
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                continue
            }
            val result = try {
                BiliParser.parsePlay(json)
            } catch (e: BiliException) {
                if (e.code in RETRYABLE_CODES) {
                    lastError = e
                    continue
                }
                throw e
            }
            if (result.streams.isNotEmpty()) return result
            if (fallback == null) fallback = result
        }

        // 2) okhttp UA 兜底链：编码路径 + 普通路径。
        for (params in paramVariants) {
            for (path in pathVariants) {
                val json = try {
                    BiliHttp.getJson(listOf("$API$path?$params"), headers, sessionCookie)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                    continue
                }
                val result = try {
                    BiliParser.parsePlay(json)
                } catch (e: BiliException) {
                    if (e.code in RETRYABLE_CODES) {
                        lastError = e
                        continue
                    }
                    throw e
                }
                if (result.streams.isNotEmpty()) return result
                if (fallback == null) fallback = result
            }
        }
        fallback?.let { return it }
        throw lastError ?: BiliException("获取播放地址失败")
    }

    /** view / pagelist 用 aid= */
    private fun viewIdParam(ref: ParsedRef): String? {
        val bvid = ref.bvid?.trim()
        if (!bvid.isNullOrEmpty()) return "bvid=$bvid"
        val aid = ref.aid
        if (aid != null && aid > 0) return "aid=$aid"
        return null
    }

    /** playurl 用 avid= */
    private fun playIdParam(ref: ParsedRef): String? =
        playIdEntry(ref)?.let { (key, value) -> "$key=$value" }

    /** playurl 的 id 参数键值对：bvid 优先，其次 avid。 */
    private fun playIdEntry(ref: ParsedRef): Pair<String, String>? {
        val bvid = ref.bvid?.trim()
        if (!bvid.isNullOrEmpty()) return "bvid" to bvid
        val aid = ref.aid
        if (aid != null && aid > 0) return "avid" to aid.toString()
        return null
    }
}
