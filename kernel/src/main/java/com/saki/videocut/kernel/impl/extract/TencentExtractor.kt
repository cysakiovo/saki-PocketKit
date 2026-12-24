package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.saki.videocut.model.MediaStream
import com.saki.videocut.model.Platform
import com.saki.videocut.model.PlayResult
import com.saki.videocut.model.QualityOption
import com.saki.videocut.model.VideoInfo
import com.saki.videocut.model.VideoPage
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import kotlin.coroutines.resume

/**
 * 腾讯视频（v.qq.com）解析器。
 *
 * 页面本身不带任何可用数据（实测 HTML 里只有 <title>腾讯视频</title>，og:* 与 __INITIAL_STATE__ 计数都是 0），
 * 所以只能走老接口 vv.video.qq.com/getinfo + getkey，全程免登录、免 ckey 签名。
 *
 * ───────────── 实测证据（2026-12-05，curl，UA=Chrome/126，Referer=https://v.qq.com/，本机直连） ─────────────
 * 测试页 1：https://v.qq.com/x/cover/t0fqsm1y83r8v5j/a0026nvw5jr.html
 *   · 页面 GET → HTTP 200（约 195740 字节），但 HTML 无 og:* / JSON-LD / __INITIAL_STATE__ → 确认必须走接口
 *   · GET http://vv.video.qq.com/getinfo?otype=json&platform=11&defnpayver=1&appver=3.2.19.333&defn=hd&vid=a0026nvw5jr
 *       → HTTP 200，响应体 `QZOutputJson={...};`，顶层 code=0
 *       → 关键字段：fl.fi[] {id,name,cname,sname,resolution,height,width,fs,br,lmt,drm}
 *                    vl.vi[0] {vid,ti,fn,keyid,td,totalduration,vw,vh,fs,cid,cl{fc,ci[].{idx,keyid}},ul.ui[].url}
 *       → fi 四档：10203/272P、10212/480P、10201/720P、10209/1072P（全部 drm=0）
 *   · GET http://vv.video.qq.com/getkey?otype=json&platform=11&appver=3.2.19.333&filename=a0026nvw5jr.p209.mp4&format=10209&vid=a0026nvw5jr
 *       → HTTP 200，QZOutputJson={"key":"<240 hex>",...}
 *   · 直链（不带任何请求头）GET -r 0-1：
 *       cl.fc>0 分支：ul.ui[0].url + vi.keyid 前缀 + ".p209.1.mp4?vkey=" + key → HTTP 206，
 *       Content-Range: bytes 0-1/48780098（≈ fi.fs=48780100），首 12 字节 magic=0000001c667479706d703432 (ftypmp42)
 *       ffprobe：h264 1920x1072 bit_rate=3091100 + aac 48000Hz 2ch → 真 1080P，免登录可得
 *       错误示范：host + vi.fn + "?vkey=" + fvkey → HTTP 403；host + "a0026nvw5jr.p209.mp4"（少一段 .1）→ HTTP 403
 *       format 传 p-code（p212）→ HTTP 200 但 body 为 {"msg":"format invalid","code":"67.5"} → format 必须是 fi[].id
 * 测试页 2：https://v.qq.com/x/cover/mzc002000tqsinr/y4103pmw3gr.html（喜人奇妙夜 第3季）
 *   · getinfo → HTTP 200，code=0，vi.td=2475.16，fl.fi 只有 1 档 id=2（文件名后缀 .f2），cl.fc=0
 *   · 直链 host + vi.fn + "?vkey=" + key → HTTP 206，magic=ftypmp42
 *   · 剧集列表 GET https://node.video.qq.com/x/api/float_vinfo2?cid=mzc002000tqsinr → HTTP 200，
 *     c.video_ids 有 14 个 vid（无分集标题/时长，需逐集 getinfo 取 vi.ti / vi.td）
 * 测试页 3：w0674l9yrrh（fi.id 为 10712/10701，不是 102xx）→ p712/p701 合成直链同样 HTTP 206，
 *   证明 p-code = if (fi.id >= 10000) "p" + (id-10000) else "f" + id 的合成规则跨视频成立。
 *   三个样本的全部档位（4+2+1 档）逐个 Range 探测 → 全部 HTTP 206。
 *
 * ───────────── 已知限制 ─────────────
 * · 只支持单文件 MP4 直链（cl.ci 只有 1 段）。多段资源会抛中文异常，不做静默截断。
 * · 付费 / VIP 整片：getinfo 返回 code=69.x，直接抛中文异常。
 * · drm=1 的档位会被过滤掉。
 * · 接口是老接口，随时可能被 ckey 签名取代；失效时会抛「接口返回异常」。
 * · token 参数对腾讯无效（AppViewModel 传的是 B 站 SESSDATA）；只有传入含 qq= / vqq_ 的 Cookie 才会被带上。
 */
object TencentExtractor : Extractor {

    override val platform = Platform.TENCENT

    private const val GETINFO = "http://vv.video.qq.com/getinfo"
    private const val GETKEY = "http://vv.video.qq.com/getkey"
    private const val FLOAT_INFO = "https://node.video.qq.com/x/api/float_vinfo2"
    private const val APPVER = "3.2.19.333"
    private const val REFERER = "https://v.qq.com/"

    private val ID_REGEX = Regex("^[A-Za-z0-9]{6,24}$")
    private val BARE_URL_REGEX =
        Regex("""(?:[A-Za-z0-9-]+\.)*(?:v\.qq\.com|video\.qq\.com|url\.cn)/[^\s"'<>]*""")

    internal data class Ids(val cid: String?, val vid: String?)

    internal data class Candidate(
        val height: Int,
        val formatId: Int,
        val format: JsonObject,
        val fileName: String,
        val chunkKeyId: String
    )

    // ───────────────────────── 识别 / 解析 ─────────────────────────

    override fun matches(text: String): Boolean {
        val url = normalizeInput(text) ?: return false
        return ExtractHttp.hostMatches(url, "v.qq.com", "video.qq.com", "url.cn")
    }

    override suspend fun resolve(text: String): SourceRef {
        val raw = normalizeInput(text) ?: throw ExtractException("没能从这段文字里找到链接")
        var url = raw
        var ids = parseIds(url)
        if (ids.vid == null && ids.cid == null) {
            url = runCatching { ExtractHttp.expand(raw, apiHeaders()) }.getOrDefault(raw)
            ids = parseIds(url)
        }
        if (ids.vid == null && ids.cid == null) {
            throw ExtractException("没能从这个链接里认出腾讯视频（支持 v.qq.com/x/cover/{cid}/{vid}.html 与 v.qq.com/x/page/{vid}.html）")
        }
        val cid = ids.cid
        val series = cid?.let { floatInfo(it) }
        val vids = series?.obj("c")?.arr("video_ids")
            ?.mapNotNull { it.asStringOrNull() }
            ?.filter { ID_REGEX.matches(it) }
            ?: emptyList()
        val vid = ids.vid ?: vids.firstOrNull()
            ?: throw ExtractException("这个链接只有专辑 cid，没能取到可以播放的视频")
        val page = vids.indexOf(vid).let { if (it >= 0) it + 1 else 1 }
        val extra = LinkedHashMap<String, String>()
        if (!cid.isNullOrBlank()) extra["cid"] = cid
        if (vids.isNotEmpty()) extra["vids"] = vids.joinToString(",")
        return SourceRef(Platform.TENCENT, vid, page, text, url, extra)
    }

    // ───────────────────────── 详情 ─────────────────────────

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo {
        val vid = ref.id
        if (vid.isBlank()) throw ExtractException("缺少腾讯视频 vid")
        val info = getInfo(vid, "hd", null)
        checkCode(info)
        val vi = info.obj("vl")?.arr("vi")?.firstOrNull()?.asObjectOrNull()
            ?: throw ExtractException("腾讯视频接口没返回视频信息（可能已下架，或需要 VIP）")
        val title = vi.str("ti") ?: "腾讯视频"
        val duration = durationOf(vi)
        val cid = vi.str("cid") ?: ref.extra["cid"]

        val cached = ref.extra["vids"]?.split(',')?.filter { ID_REGEX.matches(it) } ?: emptyList()
        val seriesObj = if (!cid.isNullOrBlank()) floatInfo(cid)?.obj("c") else null
        val vids = when {
            cached.isNotEmpty() -> cached
            else -> seriesObj?.arr("video_ids")
                ?.mapNotNull { it.asStringOrNull() }
                ?.filter { ID_REGEX.matches(it) }
                ?: emptyList()
        }
        val cover = seriesObj?.str("pic")
            ?: "https://puui.qpic.cn/vcover_vt_pic/0/$vid/260.jpg"
        val showTitle = seriesObj?.str("title")?.takeIf { vids.size >= 2 } ?: title

        val pages = if (vids.size >= 2) {
            val metas = mapChunked(vids.take(MAX_META), 6) { v ->
                runCatching {
                    val j = getInfo(v, "hd", null)
                    val item = j.obj("vl")?.arr("vi")?.firstOrNull()?.asObjectOrNull()
                    item?.let { (it.str("ti") ?: "") to durationOf(it) }
                }.getOrNull()
            }
            val map = vids.take(MAX_META).mapIndexed { i, v -> v to metas.getOrNull(i) }.toMap()
            vids.mapIndexed { i, v ->
                val meta = map[v]
                VideoPage(
                    cid = (i + 1).toLong(),
                    page = i + 1,
                    part = meta?.first?.takeIf { it.isNotBlank() } ?: "第 ${i + 1} 集",
                    durationSec = meta?.second ?: 0,
                    key = v
                )
            }
        } else {
            listOf(VideoPage(cid = 1L, page = 1, part = title, durationSec = duration, key = vid))
        }

        return VideoInfo(
            bvid = vid,
            aid = 0L,
            title = showTitle,
            coverUrl = cover,
            durationSec = duration,
            ownerName = "腾讯视频",
            pages = pages,
            platform = Platform.TENCENT,
            sourceId = vid,
            sourceUrl = ref.url.ifBlank { "https://v.qq.com/x/page/$vid.html" },
            headers = streamHeaders()
        )
    }

    // ───────────────────────── 播放地址 ─────────────────────────

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult {
        val vid = page.key.ifBlank { ref.id }
        if (vid.isBlank()) throw ExtractException("缺少腾讯视频 vid")
        val cookie = token?.takeIf { it.contains('=') && (it.contains("qq=") || it.contains("vqq_")) }

        val info = getInfo(vid, "hd", cookie)
        checkCode(info)
        val vi = info.obj("vl")?.arr("vi")?.firstOrNull()?.asObjectOrNull()
            ?: throw ExtractException("腾讯视频接口没返回播放信息（可能已下架，或需要 VIP）")
        val formats = info.obj("fl")?.arr("fi")?.mapNotNull { it.asObjectOrNull() } ?: emptyList()
        if (formats.isEmpty()) throw ExtractException("腾讯视频接口没有返回任何清晰度档位")

        val hosts = hostsOf(vi)
        val fc = fcOf(vi)
        val candidates = buildCandidates(vi, formats)

        if (candidates.isEmpty()) throw ExtractException("腾讯视频接口没有返回可用的清晰度档位")

        val built = mapChunked(candidates, 4) { c ->
            val f = c.format
            val keyInfo = getKey(vid, c.fileName, c.formatId, cookie) ?: return@mapChunked null
            // getkey 会把请求的 filename 规范化成真实文件名（如 x/page 短视频请求 .f2 会回 .f622）；
            // 以服务端返回的文件名为准，否则拼出的直链必然 403。fc>0 的分段逻辑仍用 chunkKeyId。
            val fileName = resolvedFileName(c.fileName, keyInfo.fileName)
            val urls = if (fc > 0) {
                directUrls(hosts, fc, c, keyInfo.key)
            } else {
                hosts.map { "$it$fileName?vkey=${keyInfo.key}" }
            }
            val ok = mapChunked(urls, 4) { u -> if (probe(u)) u else null }.filterNotNull()
            if (ok.isEmpty()) return@mapChunked null
            val stream = MediaStream(
                qualityId = c.height,
                label = labelOf(f),
                codecId = 7,
                directUrl = ok.first(),
                directBackupUrls = ok.drop(1),
                sizeBytes = f.long("fs"),
                headers = streamHeaders(),
                container = "mp4"
            )
            stream to QualityOption(qn = c.height, label = stream.label, needLogin = false)
        }.filterNotNull()

        if (built.isEmpty()) {
            throw ExtractException("腾讯视频没有返回可用的播放地址（可能需要 VIP、已下架，或全部档位都被风控拦截）")
        }
        val streams = built.map { it.first }.sortedBy { it.qualityId }
        val options = built.map { it.second }.sortedByDescending { it.qn }
        val current = streams.firstOrNull { it.qualityId == quality }?.qualityId ?: streams.last().qualityId
        return PlayResult(currentQuality = current, qualityOptions = options, streams = streams)
    }

    /** CDN 主机列表：补尾斜杠、只留 http、去重；为空按原逻辑抛错。 */
    internal fun hostsOf(vi: JsonObject): List<String> {
            val hosts = vi.obj("ul")?.arr("ui")
                ?.mapNotNull { it.asObjectOrNull()?.str("url") }
                ?.map { if (it.endsWith("/")) it else "$it/" }
                ?.filter { it.startsWith("http") }
                ?.distinct()
                ?: emptyList()
            if (hosts.isEmpty()) throw ExtractException("腾讯视频接口没返回 CDN 地址")
        return hosts
    }

    /** 分段标记：fc>0 表示这个视频被切成了多段。 */
    internal fun fcOf(vi: JsonObject): Int = vi.obj("cl")?.int("fc") ?: 0

    /** 由 vi 与档位列表算出可用候选（纯计算，不联网）。 */
    internal fun buildCandidates(vi: JsonObject, formats: List<JsonObject>): List<Candidate> {
            val cl = vi.obj("cl")
            val fc = cl?.int("fc") ?: 0
            val ci = cl?.arr("ci")
            val firstCi = ci?.firstOrNull()?.asObjectOrNull()
            val ciKeyId = firstCi?.str("keyid")
            val ciIdx = firstCi?.int("idx") ?: 1
            if (fc > 0 && (ci?.size() ?: 0) > 1) {
                throw ExtractException("这个视频被切成了 ${ci!!.size()} 段，当前版本只支持单文件直链")
            }

            val fn = vi.str("fn") ?: throw ExtractException("腾讯视频接口没返回文件名")
            val keyId = vi.str("keyid").orEmpty()
            val fnStem = fn.removeSuffix(".mp4")
            val nativePcode = fnStem.substringAfterLast('.', "")
            val fnBase = fnStem.substringBeforeLast('.', fnStem)
            val keyBase = keyId.substringBeforeLast('.', keyId)

            return formats.mapNotNull { f ->
                val id = f.int("id")
                if (id <= 0) return@mapNotNull null
                if (f.int("drm") == 1) return@mapNotNull null
                val height = f.int("height").takeIf { it > 0 }
                    ?: f.str("resolution")?.filter { it.isDigit() }?.toIntOrNull()
                    ?: return@mapNotNull null
                val pcode = if (id >= 10000) "p${id - 10000}" else "f$id"
                val fileName = "$fnBase.$pcode.mp4"
                val chunkKeyId = if (pcode == nativePcode && !ciKeyId.isNullOrBlank()) ciKeyId
                else "$keyBase.$pcode.$ciIdx"
                Candidate(height, id, f, fileName, chunkKeyId)
            }.distinctBy { it.height }.sortedBy { it.height }
    }

    /** 拼出某个档位在全部 CDN 上的直链（fc>0 时用分段 keyid）。 */
    internal fun directUrls(hosts: List<String>, fc: Int, c: Candidate, key: String): List<String> =
        hosts.map { host ->
            if (fc > 0) "$host${c.chunkKeyId}.mp4?vkey=$key" else "$host${c.fileName}?vkey=$key"
        }
    // ───────────────────────── 接口 ─────────────────────────

    private suspend fun getInfo(vid: String, defn: String, cookie: String?): JsonObject {
        val url = "$GETINFO?otype=json&platform=11&defnpayver=1&appver=$APPVER&defn=$defn&vid=${encode(vid)}"
        return unwrapQZ(ExtractHttp.getText(url, apiHeaders(cookie)))
    }

    private data class KeyInfo(val key: String, val fileName: String?)

    private suspend fun getKey(vid: String, fileName: String, format: Int, cookie: String?): KeyInfo? {
        val url = "$GETKEY?otype=json&platform=11&appver=$APPVER" +
            "&filename=${encode(fileName)}&format=$format&vid=${encode(vid)}"
        val obj = runCatching { unwrapQZ(ExtractHttp.getText(url, apiHeaders(cookie))) }.getOrNull() ?: return null
        val key = obj.str("key")?.takeIf { it.isNotBlank() } ?: return null
        return KeyInfo(key, obj.str("filename"))
    }

    /** 只接受服务端返回的安全 mp4 文件名；异常 / 路径穿越 / 空值一律回退到按档位推导的文件名。 */
    internal fun resolvedFileName(candidate: String, fromServer: String?): String {
        val name = fromServer?.trim().orEmpty()
        if (name.isEmpty() || name.length > 160) return candidate
        if (!name.endsWith(".mp4", ignoreCase = true)) return candidate
        if (name.contains("..") || name.contains('/') || name.contains('\\')) return candidate
        val safe = name.all { ch ->
            (ch.isLetterOrDigit() && ch.code < 128) || ch == '.' || ch == '_' || ch == '-'
        }
        return if (safe) name else candidate
    }

    private suspend fun floatInfo(cid: String): JsonObject? = runCatching {
        ExtractHttp.getJson("$FLOAT_INFO?cid=${encode(cid)}", apiHeaders())
    }.getOrNull()

    /** 响应体形如 `QZOutputJson={...};`，剥掉外壳再解析。 */
    internal fun unwrapQZ(text: String): JsonObject {
        var s = text.trim()
        if (s.startsWith("QZOutputJson=")) s = s.removePrefix("QZOutputJson=")
        s = s.trim().trimEnd(';').trim()
        if (!s.startsWith("{")) throw ExtractException("腾讯视频接口返回异常（可能被风控拦截）")
        return ExtractHttp.parseObject(s)
    }

    private fun checkCode(info: JsonObject) {
        val code = info.get("code")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
        if (code.isBlank() || code == "0" || code == "0.0") return
        val msg = info.str("msg").orEmpty()
        throw ExtractException(
            when {
                code.startsWith("69") -> "这个视频需要 VIP 或付费购买，免登录无法解析"
                code.startsWith("93") -> "腾讯视频接口拒绝了这次请求（code=$code），请稍后重试"
                else -> "腾讯视频接口返回错误（code=$code${if (msg.isBlank()) "" else "，$msg"}）"
            }
        )
    }

    /** 用 1 字节 Range 探活：200/206 才算可用。 */
    private suspend fun probe(url: String): Boolean = suspendCancellableCoroutine { cont ->
        val request = Request.Builder().url(url)
            .header("User-Agent", ExtractHttp.BROWSER_UA)
            .header("Referer", REFERER)
            .header("Range", "bytes=0-1")
            .get().build()
        val call = ExtractHttp.client.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resume(false)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { if (cont.isActive) cont.resume(it.code in 200..299) }
            }
        })
    }

    // ───────────────────────── 小工具 ─────────────────────────

    private fun apiHeaders(cookie: String? = null): Map<String, String> =
        ExtractHttp.headers(referer = REFERER, ua = ExtractHttp.BROWSER_UA, cookie = cookie)

    private fun streamHeaders(): Map<String, String> =
        ExtractHttp.headers(referer = REFERER, ua = ExtractHttp.BROWSER_UA)

    private fun normalizeInput(text: String): String? {
        ExtractHttp.firstUrl(text)?.let { return it }
        // 粘贴板里常出现不带 scheme 的裸域名，ExtractHttp.hostOf 依赖 URI().host，必须补上协议
        val bare = BARE_URL_REGEX.find(text)?.value
            ?.trimEnd('，', '。', ',', '.', ';', '；', '!', '！', '?', '？', ')', '）')
            ?: return null
        return if (bare.startsWith("http://", true) || bare.startsWith("https://", true)) bare else "https://$bare"
    }

    internal fun parseIds(url: String): Ids {
        ExtractHttp.queryParam(url, "vid")?.takeIf { ID_REGEX.matches(it) }?.let { return Ids(null, it) }
        val path = runCatching { URI(url).path.orEmpty() }.getOrDefault("")
        val segs = path.split('/').filter { it.isNotBlank() }.map { it.substringBefore('.') }
        val index = segs.indexOfFirst { it.equals("cover", true) || it.equals("page", true) || it.equals("detail", true) }
        if (index >= 0) {
            val tail = segs.drop(index + 1).filter { ID_REGEX.matches(it) }
            if (segs[index].equals("page", true)) return Ids(null, tail.firstOrNull())
            return when {
                tail.isEmpty() -> Ids(null, null)
                tail.size == 1 -> Ids(tail[0], null)
                else -> Ids(tail[tail.size - 2], tail.last())
            }
        }
        return Ids(null, segs.lastOrNull()?.takeIf { ID_REGEX.matches(it) })
    }

    internal fun labelOf(f: JsonObject): String {
        val cname = f.str("cname").orEmpty()
        val name = cname.substringBefore(';').trim().ifBlank { f.str("sname").orEmpty() }
        val res = f.str("resolution").orEmpty()
            .ifBlank { cname.substringAfter('(', "").substringBefore(')', "") }
        return listOf(name, res).filter { it.isNotBlank() }.joinToString(" ")
            .ifBlank { f.str("name").orEmpty().uppercase() }
    }

    internal fun durationOf(vi: JsonObject): Int {
        val td = vi.get("td")?.takeIf { it.isJsonPrimitive }?.asString?.toDoubleOrNull()
        if (td != null && td > 0) return td.toInt()
        val total = vi.long("totalduration")
        return if (total > 0) (total / 1000).toInt() else 0
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private suspend fun <T, R> mapChunked(items: List<T>, size: Int, block: suspend (T) -> R): List<R> =
        coroutineScope {
            items.chunked(size).flatMap { chunk -> chunk.map { async { block(it) } }.awaitAll() }
        }

    private fun JsonObject.obj(name: String): JsonObject? =
        get(name)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.arr(name: String): JsonArray? =
        get(name)?.takeIf { it.isJsonArray }?.asJsonArray

    private fun JsonObject.str(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }

    private fun JsonObject.int(name: String): Int =
        get(name)?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asString?.toDoubleOrNull()?.toInt() ?: 0

    private fun JsonObject.long(name: String): Long =
        get(name)?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asString?.toDoubleOrNull()?.toLong() ?: 0L

    private fun JsonElement.asObjectOrNull(): JsonObject? =
        takeIf { it.isJsonObject && !it.isJsonNull }?.asJsonObject

    private fun JsonElement.asStringOrNull(): String? =
        takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }

    private const val MAX_META = 60
}
