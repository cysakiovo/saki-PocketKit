package com.saki.videocut.kernel.impl

import com.saki.videocut.live.LiveCapability
import com.saki.videocut.live.LiveHttp
import com.saki.videocut.extract.ImageTextKernel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadKernelImplTest {
    private val kernel = DownloadKernelImpl()

    @Test
    fun exposesVersionFromProperties() {
        assertEquals("1.2.0", kernel.versionName)
        assertEquals(3, kernel.versionCode)
    }

    @Test
    fun keepsExtractorOrderAndFallbacks() {
        assertEquals(
            listOf(
                "bili", "kuaishou", "douyin", "tencent", "iqiyi", "youku", "mgtv", "sohu",
                "weibo", "haokan", "cctv", "pipixia", "acfun", "zhihu", "youtube", "twitter",
                "tiktok", "instagram", "facebook", "vimeo"
            ),
            kernel.specific.map { it.platform.id }
        )
        assertEquals(20, kernel.specific.size)
        assertEquals(3, kernel.generic.size)
    }

    @Test
    fun livePlatformKeysAreUniqueAndKnown() {
        val keys = kernel.livePlatforms.map { it.key }
        assertEquals(keys.size, keys.distinct().size)
        val knownKeys = setOf(
            LiveHttp.PLATFORM_BILIBILI, LiveHttp.PLATFORM_DOUYU, LiveHttp.PLATFORM_HUYA,
            LiveHttp.PLATFORM_DIRECT, LiveHttp.PLATFORM_DOUYIN, LiveHttp.PLATFORM_KUAISHOU,
            LiveHttp.PLATFORM_YY, LiveHttp.PLATFORM_NETEASECC, LiveHttp.PLATFORM_ACFUN,
            LiveHttp.PLATFORM_MAOYIN, LiveHttp.PLATFORM_INKE, LiveHttp.PLATFORM_KILAKILA,
            LiveHttp.PLATFORM_XIAOHONGSHU, LiveHttp.PLATFORM_WEIBO, LiveHttp.PLATFORM_JD,
            LiveHttp.PLATFORM_KUGOU, LiveHttp.PLATFORM_BAIDU, LiveHttp.PLATFORM_LIUJIANFANG,
            LiveHttp.PLATFORM_LOOK, LiveHttp.PLATFORM_TWITCH, LiveHttp.PLATFORM_SOOP,
            LiveHttp.PLATFORM_YOUTUBE, LiveHttp.PLATFORM_TIKTOK, LiveHttp.PLATFORM_KICK,
            LiveHttp.PLATFORM_CHZZK, LiveHttp.PLATFORM_LIVE17, LiveHttp.PLATFORM_LIVEME,
            LiveHttp.PLATFORM_SHOWROOM, LiveHttp.PLATFORM_PICARTO, LiveHttp.PLATFORM_TWITCASTING,
            LiveHttp.PLATFORM_FC2, LiveHttp.PLATFORM_STEAM, LiveHttp.PLATFORM_PANDATV
        )
        assertTrue(keys.all { it in knownKeys })
        // 除直链外每个已注册平台都必须声明 PLAY（Bigo / niconico 为 B 档，不注册）
        assertTrue(kernel.livePlatforms.dropLast(1).all { LiveCapability.PLAY in it.capabilities })
        assertEquals(32, kernel.livePlatforms.size - 1)
    }

    @Test
    fun registersImageTextExtractorsAndGenericFallback() {
        // 图文能力是 API 4 的可选接口：内置 kernel 必须实现，且专用在前、通用兜底单独暴露。
        assertEquals(
            listOf("xhs", "bili", "zhihu", "douyin", "kuaishou", "weibo"),
            (kernel as ImageTextKernel).imageTextExtractors.map { it.platform.id }
        )
        assertEquals("generic", kernel.imageTextFallback?.platform?.id)
        assertEquals(
            listOf("xhs", "bili", "zhihu", "douyin", "kuaishou", "weibo", "generic"),
            kernel.imageTextExtractors.map { it.platform.id } +
                listOfNotNull(kernel.imageTextFallback?.platform?.id)
        )
        // 图文注册不能改变原视频解析器顺序 / 数量
        assertEquals(20, kernel.specific.size)
        assertEquals(3, kernel.generic.size)
    }

    @Test
    fun registersLivePlatformsWithDirectLast() {
        assertEquals(
            listOf(
                "bilibili", "douyu", "huya", "douyin",
                "kuaishou", "yy", "neteasecc", "acfun",
                "twitch", "soop", "youtube", "kick",
                "maoyin", "xiaohongshu", "weibo", "kugou", "look",
                "tiktok", "chzzk", "17live", "showroom", "twitcasting", "steam",
                "inke", "kilakila", "jd", "baidu", "liujianfang",
                "liveme", "picarto", "fc2", "pandatv",
                "direct"
            ),
            kernel.livePlatforms.map { it.key }
        )
    }
}
