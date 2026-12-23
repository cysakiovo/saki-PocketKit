package com.saki.videocut.live

import com.saki.videocut.R
import com.saki.videocut.live.search.LiveSearchApi
import com.saki.videocut.live.source.LiveSourceRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 注册表与 URL 规范化的纯函数测试（不打网络）。
 * 平台实现已迁入 kernel，这里只验证 App 侧路由与资源映射。
 */
class LiveRegistryTest {

    @Test
    fun canHandle_routesKnownPlatforms() {
        assertTrue(LiveRegistry.canHandle("https://live.bilibili.com/5440"))
        assertTrue(LiveRegistry.canHandle("https://www.douyu.com/6979222"))
        assertTrue(LiveRegistry.canHandle("https://www.huya.com/441195"))
        assertTrue(LiveRegistry.canHandle("https://example.com/live/stream.m3u8"))
        assertTrue(LiveRegistry.canHandle("https://example.com/live/stream.flv"))
        assertFalse(LiveRegistry.canHandle("https://example.com/watch/123"))
    }

    @Test
    fun platformLabelRes_mapsPlatformToResources() {
        assertEquals(R.string.live_platform_bilibili, LiveRegistry.platformLabelRes("bilibili"))
        assertEquals(R.string.live_platform_douyu, LiveRegistry.platformLabelRes("douyu"))
        assertEquals(R.string.live_platform_huya, LiveRegistry.platformLabelRes("huya"))
        assertEquals(R.string.live_platform_direct, LiveRegistry.platformLabelRes("direct"))
        assertEquals(R.string.live_platform_unknown, LiveRegistry.platformLabelRes("nope"))
    }

    @Test
    fun kernelPlatforms_areExposedInOrder() {
        val platforms = LiveRegistry.platformFor("direct")
        assertNotNull(platforms)
        // 直链必须排在平台实现之后，避免吞掉平台的 .m3u8
        val direct = LiveRegistry.platformFor("direct")!!
        assertTrue(direct.matches("https://example.com/live/stream.m3u8"))
        assertFalse(direct.matches("https://example.com/watch/123.mp4"))
    }

    @Test
    fun normalize_acceptsShareTextAndBareHost() {
        assertEquals("https://live.bilibili.com/5440", LiveHttp.normalize("https://live.bilibili.com/5440"))
        assertEquals("https://live.bilibili.com/5440", LiveHttp.normalize("live.bilibili.com/5440"))
        val fromText = LiveHttp.normalize("watch this https://live.bilibili.com/5440 now")
        assertNotNull(fromText)
        assertTrue(fromText!!.startsWith("https://live.bilibili.com/5440"))
        assertNull(LiveHttp.normalize("hello world"))
        assertNull(LiveHttp.normalize("   "))
    }

    @Test
    fun playableSources_allHaveKernelImplementationsWithPlay() {
        val sources = LiveSourceRegistry.all()
        assertEquals(34, sources.size)
        val playable = sources.filter { it.playable }
        assertEquals(32, playable.size)
        playable.forEach { source ->
            val impl = LiveRegistry.platformFor(source.key)
            assertNotNull("A 档 ${source.key} 缺少 kernel 实现", impl)
            assertTrue("A 档 ${source.key} 必须声明 PLAY", LiveCapability.PLAY in impl!!.capabilities)
        }
        val browserOnly = sources.filter { !it.playable }
        assertEquals(
            setOf(LiveHttp.PLATFORM_BIGO, LiveHttp.PLATFORM_NICONICO),
            browserOnly.map { it.key }.toSet()
        )
        browserOnly.forEach { source ->
            assertNull("B 档 ${source.key} 不应注册播放实现", LiveRegistry.platformFor(source.key))
            assertTrue("B 档 ${source.key} 必须保留浏览器入口", source.homeUrl.isNotBlank() || source.roomUrlTemplate.isNotBlank())
        }
    }

    @Test
    fun featuredSources_areCuratedCommonPlatforms() {
        val featured = LiveSourceRegistry.all().filter { LiveSourceRegistry.isFeatured(it.key) }.map { it.key }
        assertEquals(
            listOf(
                LiveHttp.PLATFORM_BILIBILI, LiveHttp.PLATFORM_DOUYU, LiveHttp.PLATFORM_HUYA,
                LiveHttp.PLATFORM_DOUYIN, LiveHttp.PLATFORM_KUAISHOU, LiveHttp.PLATFORM_YY,
                LiveHttp.PLATFORM_NETEASECC, LiveHttp.PLATFORM_TWITCH, LiveHttp.PLATFORM_SOOP,
                LiveHttp.PLATFORM_YOUTUBE, LiveHttp.PLATFORM_KICK, LiveHttp.PLATFORM_CHZZK
            ),
            featured
        )
    }

    @Test
    fun platformCapabilities_drivePlazaEntries() {
        // 32 个 A 档中 TikTok / 小红书只支持 PLAY，不应显示列表或搜索入口
        assertFalse(LiveCatalog.supportsRecommend(LiveHttp.PLATFORM_TIKTOK))
        assertFalse(LiveCatalog.supportsRecommend(LiveHttp.PLATFORM_XIAOHONGSHU))
        assertTrue(LiveCatalog.supportsRecommend(LiveHttp.PLATFORM_YOUTUBE))
        assertTrue(LiveSearchApi.supports(LiveHttp.PLATFORM_YOUTUBE))
        assertFalse(LiveSearchApi.supportsAreas(LiveHttp.PLATFORM_YOUTUBE))
        assertFalse(LiveSourceRegistry.isFeatured(LiveHttp.PLATFORM_ACFUN))
        assertFalse(LiveSourceRegistry.isFeatured(LiveHttp.PLATFORM_TIKTOK))
        assertFalse(LiveSourceRegistry.isFeatured(LiveHttp.PLATFORM_XIAOHONGSHU))
        assertFalse(LiveSearchApi.supports(LiveHttp.PLATFORM_TIKTOK))
        assertFalse(LiveSearchApi.supportsAreas(LiveHttp.PLATFORM_TIKTOK))
        assertFalse(LiveSearchApi.supportsAreas(LiveHttp.PLATFORM_YY))

        assertTrue(LiveCatalog.supportsRecommend(LiveHttp.PLATFORM_BILIBILI))
        assertTrue(LiveCatalog.supportsRecommend(LiveHttp.PLATFORM_DOUYIN))
        assertTrue(LiveSearchApi.supports(LiveHttp.PLATFORM_DOUYIN))
        assertTrue(LiveSearchApi.supportsAreas(LiveHttp.PLATFORM_DOUYIN))
        assertFalse(LiveCatalog.supportsRecommend(LiveHttp.PLATFORM_BIGO))
        assertFalse(LiveSearchApi.supports(LiveHttp.PLATFORM_NICONICO))
    }

    @Test
    fun pathId_readsFirstNumericSegment() {
        assertEquals("5440", LiveHttp.pathId("https://live.bilibili.com/5440?x=1"))
        assertEquals("6979222", LiveHttp.pathId("www.douyu.com/6979222"))
        assertNull(LiveHttp.pathId("https://www.huya.com/baozha"))
    }
}
