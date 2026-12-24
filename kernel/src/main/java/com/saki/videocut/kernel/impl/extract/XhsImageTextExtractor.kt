package com.saki.videocut.kernel.impl.extract

import com.google.gson.JsonObject
import com.saki.videocut.extract.ExtractException
import com.saki.videocut.extract.ExtractHttp
import com.saki.videocut.extract.ImageTextError
import com.saki.videocut.extract.ImageTextExtractor
import com.saki.videocut.model.ImageTextImage
import com.saki.videocut.model.ImageTextPost
import com.saki.videocut.model.Platform
import java.net.URI
import kotlinx.coroutines.CancellationException

/**
 * 小红书笔记图文（xiaohongshu.com/explore|discovery/item|note/<id>、xhslink.com 短链）。
 *
 * 公共页面链路：xhslink.com 先用 30x 展开到笔记页；笔记页 HTML 内嵌
 * `window.__INITIAL_STATE__`，其中 `note.noteDetailMap[<id>].note` 带 title / desc /
 * user / time / imageList。只解析公开 HTML，不登录、不绕过验证码；页面跳登录或安全验证时抛
 * 普通 [ExtractException]。视频笔记（type=video 或带 video 对象）抛 NOT_IMAGE_TEXT。
 */
object XhsImageTextExtractor : ImageTextExtractor {

    override val platform: Platform = Platform.XHS

    private const val ORIGIN = "https://www.xiaohongshu.com"
    private const val UA = ExtractHttp.BROWSER_UA
    private val NOTE_PATH_RE = Regex("""(?i)^/(?:explore|discovery/item|note)/([A-Za-z0-9]{16,40})(?:/.*)?$""")

    override fun matches(text: String): Boolean {
        val raw = GenericImageTextWeb.firstUrl(text) ?: return false
        val url = GenericImageTextWeb.normalizePageUrl(raw) ?: return false
        if (isShortLink(url)) return shortLinkHasPath(url)
        if (!ExtractHttp.hostMatches(url, "xiaohongshu.com")) return false
        return noteIdFromUrl(url) != null
    }

    override suspend fun fetch(text: String): ImageTextPost {
        val raw = GenericImageTextWeb.firstUrl(text) ?: throw ExtractException("没有在输入里找到小红书链接")
        var url = GenericImageTextWeb.normalizePageUrl(raw) ?: throw ExtractException("小红书链接无效")
        if (isShortLink(url)) {
            if (!shortLinkHasPath(url)) throw ExtractException("小红书短链缺少笔记编号")
            url = try {
                ExtractHttp.expand(url, pageHeaders())
            } catch (e: CancellationException) {
                throw e
            } catch (e: ExtractException) {
                throw e
            } catch (e: Exception) {
                throw ExtractException("小红书短链展开失败，请检查网络或换一条链接")
            }
            url = GenericImageTextWeb.normalizePageUrl(url)
                ?: throw ExtractException("小红书短链展开后没有得到有效链接")
        }
        val noteId = noteIdFromUrl(url)
            ?: throw ExtractException("小红书短链展开后不是笔记页面，可能已跳转到登录页或外部页面")
        val html = try {
            ExtractHttp.getText(url, pageHeaders())
        } catch (e: CancellationException) {
            throw e
        } catch (e: ExtractException) {
            throw e
        } catch (e: Exception) {
            throw ExtractException("小红书笔记页面打开失败，请检查网络或稍后重试")
        }
        return parseNotePage(html, noteId)
    }

    /** 纯函数解析入口（供单测与 fetch 共用）。 */
    internal fun parseNotePage(html: String, noteId: String): ImageTextPost {
        val noteMap = GenericImageTextWeb.jsonObjectField(html, "noteDetailMap")
            ?: throw pageError(html)
        val entry = noteMap.imgObj(noteId)
            ?: noteMap.entrySet().firstOrNull { it.value.isJsonObject }?.value?.asJsonObject
            ?: throw ExtractException("小红书笔记页面没有找到 noteDetailMap 数据，可能已删除或页面改版")
        val note = entry.imgObj("note")
            ?: throw ExtractException("小红书笔记页面没有找到 note 数据，可能已删除或页面改版")

        val type = note.imgStr("type").trim()
        val video = note.imgObj("video")
        if (type.equals("video", ignoreCase = true) || (video != null && video.size() > 0)) {
            throw ExtractException("这是小红书视频笔记，不是图文笔记", ImageTextError.NOT_IMAGE_TEXT)
        }

        val images = ArrayList<ImageTextImage>()
        val seen = HashSet<String>()
        val imageList = note.imgArr("imageList")
        if (imageList != null) {
            for (index in 0 until imageList.size()) {
                val image = imageList.imgObjAt(index) ?: continue
                val raw = imageUrl(image) ?: continue
                val url = GenericImageTextWeb.absoluteUrl(raw, ORIGIN, httpsOnly = true) ?: continue
                if (!seen.add(url)) continue
                images.add(
                    ImageTextImage(
                        url = url,
                        width = image.imgInt("width") ?: 0,
                        height = image.imgInt("height") ?: 0
                    )
                )
            }
        }
        if (images.isEmpty()) {
            throw ExtractException("这条小红书笔记没有图文图片（可能是纯文字或视频）", ImageTextError.NOT_IMAGE_TEXT)
        }

        val desc = cleanText(note.imgStr("desc"))
        val rawTitle = cleanText(note.imgStr("title"))
        val title = rawTitle.ifBlank {
            desc.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.take(80)
                ?: "小红书笔记"
        }
        val user = note.imgObj("user")
        val author = cleanText(user?.imgStr("nickname").orEmpty())
        val avatar = GenericImageTextWeb.absoluteUrl(user?.imgStr("avatar").orEmpty(), ORIGIN, httpsOnly = true).orEmpty()
        val time = note.imgLong("time")?.let { toSeconds(it) } ?: 0L
        return ImageTextPost(
            platform = platform,
            sourceId = noteId,
            sourceUrl = "$ORIGIN/explore/$noteId",
            title = title,
            content = desc,
            author = author,
            avatarUrl = avatar,
            images = images,
            publishedAt = time,
            headers = imageHeaders()
        )
    }

    private fun imageUrl(image: JsonObject): String? {
        val direct = listOf("urlDefault", "url", "urlPreDefault", "urlPre", "urlPreDefault")
            .map { image.imgStr(it).trim() }
            .firstOrNull { it.isNotBlank() }
        if (direct != null) return direct
        val info = image.imgArr("infoList") ?: return null
        var fallback: String? = null
        for (index in 0 until info.size()) {
            val item = info.imgObjAt(index) ?: continue
            val url = item.imgStr("url").trim()
            if (url.isEmpty()) continue
            if (item.imgStr("imageScene").equals("WB_DFT", ignoreCase = true)) return url
            if (fallback == null) fallback = url
        }
        return fallback
    }

    internal fun noteIdFromUrl(url: String): String? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "xiaohongshu.com" && !host.endsWith(".xiaohongshu.com")) return null
        return NOTE_PATH_RE.find(uri.path.orEmpty())?.groupValues?.getOrNull(1)
    }

    private fun isShortLink(url: String): Boolean =
        ExtractHttp.hostOf(url) == "xhslink.com"

    private fun shortLinkHasPath(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return uri.path.orEmpty().split('/').any { it.isNotBlank() }
    }

    private fun pageError(html: String): ExtractException {
        val lower = html.lowercase()
        val login = lower.contains("redirectpath=") || lower.contains("/login") ||
            lower.contains("登录") || lower.contains("安全验证") || lower.contains("验证码") ||
            GenericImageTextWeb.isAntiBotPage(html)
        return if (login) {
            ExtractException("小红书笔记需要登录或触发安全验证，无法读取公开内容")
        } else {
            ExtractException("小红书笔记页面没有找到正文数据，可能已删除或页面改版")
        }
    }

    private fun cleanText(raw: String): String = GenericImageTextWeb.unescapeHtml(raw)
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .lines()
        .joinToString("\n") { it.trimEnd() }
        .trim()

    private fun toSeconds(value: Long): Long =
        if (value > 10_000_000_000L) value / 1000L else value

    private fun pageHeaders(): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8",
        "Referer" to "$ORIGIN/"
    )

    private fun imageHeaders(): Map<String, String> = mapOf(
        "User-Agent" to UA,
        "Referer" to "$ORIGIN/",
        "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8"
    )
}
