package com.saki.videocut.live

import com.saki.videocut.R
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
    fun pathId_readsFirstNumericSegment() {
        assertEquals("5440", LiveHttp.pathId("https://live.bilibili.com/5440?x=1"))
        assertEquals("6979222", LiveHttp.pathId("www.douyu.com/6979222"))
        assertNull(LiveHttp.pathId("https://www.huya.com/baozha"))
    }
}
