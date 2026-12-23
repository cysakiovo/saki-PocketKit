package com.saki.videocut.live

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveImageLoaderTest {

    @Test
    fun candidatesTryRefererThenNoRefererThenHttp() {
        assertEquals(
            listOf(
                "https://wx1.sinaimg.cn/a.jpg" to "https://weibo.com/live",
                "https://wx1.sinaimg.cn/a.jpg" to null,
                "http://wx1.sinaimg.cn/a.jpg" to "https://weibo.com/live",
                "http://wx1.sinaimg.cn/a.jpg" to null
            ),
            LiveImageLoader.imageCandidates("https://wx1.sinaimg.cn/a.jpg", "https://weibo.com/live")
        )
    }

    @Test
    fun candidatesNormalizeProtocolRelativeAndHttpUrls() {
        assertEquals(
            listOf(
                "https://p3.fx.kgimg.com/a.jpg" to null,
                "http://p3.fx.kgimg.com/a.jpg" to null
            ),
            LiveImageLoader.imageCandidates("//p3.fx.kgimg.com/a.jpg", null)
        )
        assertEquals(
            listOf(
                "https://p3.fx.kgimg.com/a.jpg" to null,
                "http://p3.fx.kgimg.com/a.jpg" to null
            ),
            LiveImageLoader.imageCandidates("http://p3.fx.kgimg.com/a.jpg", null)
        )
    }
}
