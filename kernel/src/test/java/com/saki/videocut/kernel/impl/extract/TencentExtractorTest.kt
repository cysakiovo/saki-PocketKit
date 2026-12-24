package com.saki.videocut.kernel.impl.extract

import com.saki.videocut.extract.*
import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** 腾讯视频解析器离线夹具测试：getinfo 响应 → 标题/时长/档位文件名/直链拼装。 */
class TencentExtractorTest {

    private fun fixture(name: String): String =
        javaClass.classLoader.getResourceAsStream("tencent/" + name)!!
            .bufferedReader().use { it.readText() }

    private fun info(): JsonObject = TencentExtractor.unwrapQZ(fixture("getinfo.txt"))

    private fun vi(json: JsonObject): JsonObject =
        json.getAsJsonObject("vl").getAsJsonArray("vi")[0].asJsonObject

    private fun formats(json: JsonObject): List<JsonObject> =
        json.getAsJsonObject("fl").getAsJsonArray("fi").map { it.asJsonObject }

    @Test
    fun unwrapQZStripsPrefixAndSemicolon() {
        val json = info()
        assertEquals(0, json.get("code").asInt)
        assertEquals("合成腾讯标题", vi(json).get("ti").asString)
    }

    @Test
    fun durationAndLabelComeFromVideoInfo() {
        val json = info()
        assertEquals(125, TencentExtractor.durationOf(vi(json)))
        assertEquals("高清 1280x720", TencentExtractor.labelOf(formats(json)[0]))
    }

    @Test
    fun hostsAndChunkFlag() {
        val v = vi(info())
        assertEquals(
            listOf("https://example.invalid/cdn1/", "https://example.invalid/cdn2/"),
            TencentExtractor.hostsOf(v)
        )
        assertEquals(0, TencentExtractor.fcOf(v))
    }

    @Test
    fun candidatesSkipDrmAndSortByHeight() {
        val json = info()
        val cands = TencentExtractor.buildCandidates(vi(json), formats(json))
        assertEquals(2, cands.size)
        assertEquals(listOf(720, 1080), cands.map { it.height })
        assertEquals(listOf("synthetic001.p1.mp4", "synthetic001.p2.mp4"), cands.map { it.fileName })
        assertEquals(
            listOf("synthetic001.f10001.p1.1", "synthetic001.f10001.p2.1"),
            cands.map { it.chunkKeyId }
        )
    }

    @Test
    fun directUrlsAppendVkey() {
        val json = info()
        val v = vi(json)
        val cands = TencentExtractor.buildCandidates(v, formats(json))
        val urls = TencentExtractor.directUrls(TencentExtractor.hostsOf(v), TencentExtractor.fcOf(v), cands[0], "VKEY123")
        assertEquals(2, urls.size)
        assertEquals("https://example.invalid/cdn1/synthetic001.p1.mp4?vkey=VKEY123", urls[0])
        assertEquals("https://example.invalid/cdn2/synthetic001.p1.mp4?vkey=VKEY123", urls[1])
    }

    @Test
    fun keyResponseFileNameOverridesCandidateWhenSafe() {
        // 真实 x/page 短视频：请求 f2，getkey 返回 f622；拼直链必须用服务端文件名。
        assertEquals(
            "gzc_1000035_0bc3wmaakaaaueafi7q5wzvjlm6dawzqabka.f622.mp4",
            TencentExtractor.resolvedFileName(
                "gzc_1000035_0bc3wmaakaaaueafi7q5wzvjlm6dawzqabka.f2.mp4",
                "gzc_1000035_0bc3wmaakaaaueafi7q5wzvjlm6dawzqabka.f622.mp4"
            )
        )
        // 缺省 / 非法 / 路径穿越 / 非 mp4 一律保留按档位推导的文件名。
        assertEquals("a.f2.mp4", TencentExtractor.resolvedFileName("a.f2.mp4", null))
        assertEquals("a.f2.mp4", TencentExtractor.resolvedFileName("a.f2.mp4", " "))
        assertEquals("a.f2.mp4", TencentExtractor.resolvedFileName("a.f2.mp4", "../a.f622.mp4"))
        assertEquals("a.f2.mp4", TencentExtractor.resolvedFileName("a.f2.mp4", "a/b.f622.mp4"))
        assertEquals("a.f2.mp4", TencentExtractor.resolvedFileName("a.f2.mp4", "a.f622.mp4?x=1"))
        assertEquals("a.f2.mp4", TencentExtractor.resolvedFileName("a.f2.mp4", "a.f622.m3u8"))
    }

    @Test
    fun directUrlsUseResolvedFileNameForNonChunkedVideo() {
        val json = info()
        val v = vi(json)
        val cands = TencentExtractor.buildCandidates(v, formats(json))
        val hosts = TencentExtractor.hostsOf(v)
        val name = TencentExtractor.resolvedFileName(cands[0].fileName, "synthetic001.f622.mp4")
        val urls = hosts.map { "$it$name?vkey=VKEY123" }
        assertEquals(
            listOf(
                "https://example.invalid/cdn1/synthetic001.f622.mp4?vkey=VKEY123",
                "https://example.invalid/cdn2/synthetic001.f622.mp4?vkey=VKEY123"
            ),
            urls
        )
        // 原有按档位推导的直链行为不变（fc = 0，文件名带 f1/f2）。
        assertEquals(
            "https://example.invalid/cdn1/synthetic001.p1.mp4?vkey=VKEY123",
            TencentExtractor.directUrls(hosts, 0, cands[0], "VKEY123")[0]
        )
    }

    @Test
    fun parseIdsHandlesCoverAndPageUrls() {
        val cover = TencentExtractor.parseIds("https://v.qq.com/x/cover/abc123def/xyz789.html")
        assertEquals("abc123def", cover.cid)
        assertEquals("xyz789", cover.vid)
        val page = TencentExtractor.parseIds("https://v.qq.com/x/page/xyz789.html")
        assertEquals(null, page.cid)
        assertEquals("xyz789", page.vid)
    }
}
