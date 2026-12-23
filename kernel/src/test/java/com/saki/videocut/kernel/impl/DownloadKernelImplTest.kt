package com.saki.videocut.kernel.impl

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadKernelImplTest {
    private val kernel = DownloadKernelImpl()

    @Test
    fun exposesVersionFromProperties() {
        assertEquals("1.0.0", kernel.versionName)
        assertEquals(1, kernel.versionCode)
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
    fun registersLivePlatformsWithDirectLast() {
        assertEquals(
            listOf(
                "bilibili", "douyu", "huya", "douyin",
                "kuaishou", "yy", "neteasecc", "acfun",
                "twitch", "soop", "youtube", "kick",
                "maoyin", "xiaohongshu", "weibo", "kugou", "look",
                "tiktok", "chzzk", "17live", "showroom", "twitcasting", "steam",
                "direct"
            ),
            kernel.livePlatforms.map { it.key }
        )
    }
}
