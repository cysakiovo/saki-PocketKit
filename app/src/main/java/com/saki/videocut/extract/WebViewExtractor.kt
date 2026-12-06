package com.saki.videocut.extract

import android.content.Context
import com.saki.videocut.model.PlayResult
import com.saki.videocut.model.Platform
import com.saki.videocut.model.VideoInfo
import com.saki.videocut.model.VideoPage

/**
 * WebView 兜底解析器：注册表里最后一个兜底。
 *
 * 抖音 / 西瓜视频 / 小红书 / 快手的分享页有 JS 挑战、签名、登录墙，纯 HTTP 请求拿不到播放地址，
 * 这里统一交给 [WebViewSniffer]：真实 WebView 跑页面 JS，三条通道嗅探直链。
 *
 * 接线：
 *   WebViewExtractor.init(context)        // AppViewModel.init 里调一次
 *   WebViewExtractor.matches(text)        // 不发网络请求
 *   WebViewExtractor.resolve(text)        // 展开短链，platform 按域名映射
 *   WebViewExtractor.fetchInfo(ref)
 *   WebViewExtractor.fetchPlay(ref, page, quality, token)
 *
 * 没调 [init] 就被调用时抛中文 [ExtractException]「WebView 兜底未初始化」，不会崩。
 */
object WebViewExtractor : Extractor {

    override val platform: Platform = Platform.GENERIC

    @Volatile
    private var appContext: Context? = null

    /** 最近一次 fetchPlay 传进来的 token（cookie），让随后的 fetchInfo 复用同一份登录态与缓存 */
    @Volatile
    private var lastToken: String? = null

    /** 保存 applicationContext；在 AppViewModel.init 里调用一次。 */
    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun requireContext(): Context =
        appContext ?: throw ExtractException("WebView 兜底未初始化")

    // ───────────────────────── 域名映射 ─────────────────────────

    /** 兜底要覆盖的四个平台（含短链域名） */
    private val TARGET_DOMAINS = listOf(
        "douyin.com", "iesdouyin.com", "v.douyin.com",
        "ixigua.com",
        "xiaohongshu.com", "xhslink.com",
        "kuaishou.com", "v.kuaishou.com", "kspkg.com"
    )

    /** 域名 → 具体平台枚举（认不出的域名用 Platform.GENERIC） */
    private val DOMAIN_PLATFORM: List<Pair<String, Platform>> = listOf(
        "douyin.com" to Platform.DOUYIN,
        "iesdouyin.com" to Platform.DOUYIN,
        "ixigua.com" to Platform.XIGUA,
        "xiaohongshu.com" to Platform.XHS,
        "xhslink.com" to Platform.XHS,
        "kuaishou.com" to Platform.KUAISHOU,
        "kspkg.com" to Platform.KUAISHOU,
        "bilibili.com" to Platform.BILI,
        "b23.tv" to Platform.BILI,
        "weibo.com" to Platform.WEIBO,
        "weibo.cn" to Platform.WEIBO,
        "qq.com" to Platform.TENCENT,
        "iqiyi.com" to Platform.IQIYI,
        "youku.com" to Platform.YOUKU,
        "mgtv.com" to Platform.MGTV,
        "sohu.com" to Platform.SOHU,
        "youtube.com" to Platform.YOUTUBE,
        "youtu.be" to Platform.YOUTUBE,
        "twitter.com" to Platform.TWITTER,
        "x.com" to Platform.TWITTER,
        "tiktok.com" to Platform.TIKTOK,
        "instagram.com" to Platform.INSTAGRAM,
        "facebook.com" to Platform.FACEBOOK,
        "vimeo.com" to Platform.VIMEO
    )

    private fun platformOf(url: String): Platform {
        if (url.isBlank()) return Platform.GENERIC
        for ((domain, p) in DOMAIN_PLATFORM) {
            if (ExtractHttp.hostMatches(url, domain)) return p
        }
        return Platform.GENERIC
    }

    // ───────────────────────── Extractor ─────────────────────────

    /**
     * 命中抖音 / 西瓜 / 小红书 / 快手的链接或短链；
     * 另外作为注册表最后一个兜底，只要文本里含 http(s) 链接就返回 true。
     * 不发网络请求，也永不抛异常。
     */
    override fun matches(text: String): Boolean {
        if (text.isBlank()) return false
        val url = runCatching { ExtractHttp.firstUrl(text) }.getOrNull() ?: return false
        for (domain in TARGET_DOMAINS) {
            if (runCatching { ExtractHttp.hostMatches(url, domain) }.getOrDefault(false)) return true
        }
        // 最后一个兜底：任何 http(s) 链接都交给 WebView 试一次
        return true
    }

    /** 展开短链 → 域名映射平台 → 规范化页面 URL 作为 id。 */
    override suspend fun resolve(text: String): SourceRef {
        requireContext()
        val raw = ExtractHttp.firstUrl(text)
            ?: throw ExtractException("没能从文本里找到链接")
        val expanded = runCatching {
            ExtractHttp.expand(raw, ExtractHttp.headers(ua = ExtractHttp.MOBILE_UA))
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: raw
        val mapped = platformOf(expanded)
        val p = if (mapped != Platform.GENERIC) mapped else platformOf(raw)
        return SourceRef(
            platform = p,
            id = normalizePageUrl(expanded),
            page = 1,
            rawInput = text,
            url = expanded
        )
    }

    override suspend fun fetchInfo(ref: SourceRef): VideoInfo {
        val context = requireContext()
        val result = WebViewSniffer.sniff(context, pageUrlOf(ref), lastToken)
        val rawTitle = result.ogTitle.ifBlank { result.title }
        val title = cleanTitle(rawTitle).ifBlank { ref.platform.label + "视频" }
        val durationSec = (result.durationMs / 1000L).toInt()
        return VideoInfo(
            bvid = "",
            aid = 0L,
            title = title,
            coverUrl = result.coverUrl,
            durationSec = durationSec,
            ownerName = result.author.ifBlank { ExtractHttp.hostOf(result.pageUrl) },
            pages = listOf(
                VideoPage(
                    cid = 0L,
                    page = 1,
                    part = title,
                    durationSec = durationSec,
                    key = ref.id
                )
            ),
            platform = ref.platform,
            sourceId = ref.id,
            sourceUrl = result.pageUrl,
            headers = ExtractHttp.headers(referer = result.pageUrl, ua = result.userAgent)
        )
    }

    override suspend fun fetchPlay(ref: SourceRef, page: VideoPage, quality: Int, token: String?): PlayResult {
        val context = requireContext()
        if (!token.isNullOrBlank()) lastToken = token
        val result = WebViewSniffer.sniff(context, pageUrlOf(ref), token)
        val streams = WebViewSniffer.buildStreams(result)
        if (streams.isEmpty()) {
            throw ExtractException("没能从页面里嗅探到可下载的视频地址，可能需要登录或该页面不支持")
        }
        val options = WebViewSniffer.buildQualityOptions(streams)
        // quality <= 0 视为「默认最高」；指定了档位就精确匹配，匹配不上再回落到最高
        val chosen = if (quality <= 0) {
            streams.maxByOrNull { it.qualityId } ?: streams.first()
        } else {
            streams.firstOrNull { it.qualityId == quality } ?: streams.maxByOrNull { it.qualityId } ?: streams.first()
        }
        return PlayResult(
            currentQuality = chosen.qualityId,
            qualityOptions = options,
            streams = streams
        )
    }

    // ───────────────────────── 工具 ─────────────────────────

    private fun pageUrlOf(ref: SourceRef): String {
        val url = ref.url.ifBlank { ref.id }
        if (url.isBlank()) throw ExtractException("缺少页面地址，无法用 WebView 解析")
        return url
    }

    /** 规范化页面 URL：去掉 fragment 与跟踪参数（utm_* / spm / from_source / share_*）。 */
    private fun normalizePageUrl(url: String): String {
        var s = url.trim()
        if (s.isBlank()) return s
        val hash = s.indexOf('#')
        if (hash >= 0) s = s.substring(0, hash)
        val q = s.indexOf('?')
        if (q < 0) return s
        val base = s.substring(0, q)
        val query = s.substring(q + 1)
        val kept = query.split('&').filter { part ->
            val name = part.substringBefore('=').lowercase()
            !name.startsWith("utm_") && name !in TRACKING_PARAMS
        }
        return if (kept.isEmpty()) base else base + "?" + kept.joinToString("&")
    }

    private val TRACKING_PARAMS = setOf(
        "spm", "from_source", "share_source", "share_medium", "from_spmid"
    )

    /** 标题里常见的站点后缀（"xxx - 抖音"、"xxx_哔哩哔哩"、"xxx | 小红书"） */
    private val SITE_SUFFIX_HINTS = listOf(
        "抖音", "西瓜视频", "西瓜", "小红书", "快手", "哔哩哔哩", "B站", "微博", "腾讯视频",
        "爱奇艺", "优酷", "芒果TV", "搜狐视频", "YouTube", "TikTok", "Instagram", "Facebook", "Vimeo"
    )

    private fun cleanTitle(raw: String): String {
        var t = raw.trim()
        if (t.isBlank()) return ""
        for (sep in listOf(" - ", " – ", " — ", " | ", "｜", "_", "-")) {
            val idx = t.lastIndexOf(sep)
            if (idx <= 0) continue
            val tail = t.substring(idx + sep.length).trim()
            if (tail.isNotEmpty() && tail.length <= 12 &&
                SITE_SUFFIX_HINTS.any { tail.contains(it, ignoreCase = true) }
            ) {
                t = t.substring(0, idx).trim()
                break
            }
        }
        return t.trim()
    }
}
