package com.saki.videocut.filemode.download

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * HttpDownloader 实际请求头 / 重下行为（MockWebServer）：
 * 续传带 Range + If-Range；ETag 变化、起始偏移不符、缺 Content-Range、总长未知、弱/缺失校验器、
 * 200、416 都按严格策略处理，"重试不混用旧数据"。
 */
class HttpDownloaderResumeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var downloader: HttpDownloader

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        downloader = HttpDownloader(
            OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .build()
        )
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    private fun partFile(name: String = "abc.part"): File = File(tmp.root, name)

    private fun enqueue200(body: String, etag: String? = null, lastModified: String? = null): MockResponse {
        val resp = MockResponse().setResponseCode(200).setBody(body)
        if (etag != null) resp.setHeader("ETag", etag)
        if (lastModified != null) resp.setHeader("Last-Modified", lastModified)
        return resp
    }

    private fun enqueue206(
        body: String,
        contentRange: String?,
        etag: String? = null,
        lastModified: String? = null
    ): MockResponse {
        val resp = MockResponse().setResponseCode(206).setBody(body)
        if (contentRange != null) resp.setHeader("Content-Range", contentRange)
        if (etag != null) resp.setHeader("ETag", etag)
        if (lastModified != null) resp.setHeader("Last-Modified", lastModified)
        return resp
    }

    private fun seed(part: File, content: String, url: String, etag: String? = "\"v1\"", lastModified: String? = null, total: Long = content.length.toLong()): File {
        part.writeBytes(content.toByteArray())
        ResumePolicy.saveMeta(
            ResumePolicy.metaFileFor(part),
            ResumeMeta(url = url, etag = etag, lastModified = lastModified, totalBytes = total)
        )
        return part
    }

    @Test
    fun fresh200HasNoRangeAndCleansMeta() = runBlocking {
        val url = server.url("/fresh").toString()
        server.enqueue(enqueue200("hello", etag = "\"v1\""))
        val part = partFile()

        val result = downloader.download(url, part) { _, _ -> }

        val request = server.takeRequest()
        assertNull("首次下载不应带 Range", request.getHeader("Range"))
        assertNull(request.getHeader("If-Range"))
        assertEquals("hello", part.readText())
        assertEquals(5L, result.bytesWritten)
        assertEquals(5L, result.totalBytes)
        assertFalse(result.resumed)
        assertFalse("成功后应删除续传元数据", ResumePolicy.metaFileFor(part).exists())
    }

    @Test
    fun resumeWithStrongEtagSendsRangeAndIfRange() = runBlocking {
        val url = server.url("/resume").toString()
        val lm = "Wed, 01 Jan 2025 00:00:00 GMT"
        val part = seed(partFile(), "hello", url, etag = "\"v1\"", lastModified = lm, total = 10L)
        server.enqueue(enqueue206("world", "bytes 5-9/10", etag = "\"v1\"", lastModified = lm))

        val result = downloader.download(url, part) { _, _ -> }

        val request = server.takeRequest()
        assertEquals("bytes=5-", request.getHeader("Range"))
        assertEquals("强 ETag 优先做 If-Range", "\"v1\"", request.getHeader("If-Range"))
        assertEquals("helloworld", part.readText())
        assertTrue(result.resumed)
        assertEquals(10L, result.bytesWritten)
        assertEquals(10L, result.totalBytes)
        assertFalse(ResumePolicy.metaFileFor(part).exists())
    }

    @Test
    fun resumeWithLastModifiedOnlyUsesIfRangeLastModified() = runBlocking {
        val url = server.url("/lm").toString()
        val lm = "Wed, 01 Jan 2025 00:00:00 GMT"
        val part = seed(partFile(), "abc", url, etag = null, lastModified = lm, total = 6L)
        server.enqueue(enqueue206("def", "bytes 3-5/6", lastModified = lm))

        val result = downloader.download(url, part) { _, _ -> }

        val request = server.takeRequest()
        assertEquals("bytes=3-", request.getHeader("Range"))
        assertEquals(lm, request.getHeader("If-Range"))
        assertEquals("abcdef", part.readText())
        assertTrue(result.resumed)
    }

    @Test
    fun etagChangedOn206TriggersFullRedownloadWithoutRange() = runBlocking {
        val url = server.url("/etag-change").toString()
        val part = seed(partFile(), "hello", url, etag = "\"v1\"", total = 10L)
        server.enqueue(enqueue206("world", "bytes 5-9/10", etag = "\"v2\""))
        server.enqueue(enqueue200("NEWCONTENT", etag = "\"v2\""))

        val result = downloader.download(url, part) { _, _ -> }

        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals("bytes=5-", first.getHeader("Range"))
        assertEquals("\"v1\"", first.getHeader("If-Range"))
        assertNull("校验器变化后必须整段重下，不能带 Range", second.getHeader("Range"))
        assertNull(second.getHeader("If-Range"))
        assertEquals("NEWCONTENT", part.readText())
        assertFalse(result.resumed)
        assertEquals(10L, result.bytesWritten)
        assertFalse(ResumePolicy.metaFileFor(part).exists())
    }

    @Test
    fun startOffsetMismatchOn206DiscardsResponseAndRedownloads() = runBlocking {
        val url = server.url("/offset").toString()
        val part = seed(partFile(), "hello", url, etag = "\"v1\"", total = 10L)
        // 206 从 0 开始而不是已有长度 5：不可信
        server.enqueue(enqueue206("XXXXX", "bytes 0-4/10", etag = "\"v1\""))
        server.enqueue(enqueue200("0123456789", etag = "\"v1\""))

        val result = downloader.download(url, part) { _, _ -> }

        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals("bytes=5-", first.getHeader("Range"))
        assertEquals("\"v1\"", first.getHeader("If-Range"))
        assertNull(second.getHeader("Range"))
        assertNull(second.getHeader("If-Range"))
        assertEquals("0123456789", part.readText())
        assertFalse(result.resumed)
        assertEquals(10L, result.bytesWritten)
    }

    @Test
    fun missingContentRangeOn206DiscardsResponseAndRedownloads() = runBlocking {
        val url = server.url("/no-range").toString()
        val part = seed(partFile(), "hello", url, etag = "\"v1\"", total = 10L)
        server.enqueue(enqueue206("world", contentRange = null, etag = "\"v1\""))
        server.enqueue(enqueue200("fresh", etag = "\"v1\""))

        val result = downloader.download(url, part) { _, _ -> }

        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals("bytes=5-", first.getHeader("Range"))
        assertNull(second.getHeader("Range"))
        assertEquals("fresh", part.readText())
        assertFalse(result.resumed)
        assertEquals(5L, result.bytesWritten)
    }

    @Test
    fun http200ToRangeRequestOverwritesInsteadOfAppending() = runBlocking {
        val url = server.url("/ignored-range").toString()
        val part = seed(partFile(), "hello", url, etag = "\"v1\"", total = 10L)
        server.enqueue(enqueue200("0123456789", etag = "\"v2\""))

        val result = downloader.download(url, part) { _, _ -> }

        val request = server.takeRequest()
        assertEquals("bytes=5-", request.getHeader("Range"))
        assertEquals("\"v1\"", request.getHeader("If-Range"))
        assertEquals("200 忽略 Range 时必须整段重写", "0123456789", part.readText())
        assertFalse(result.resumed)
        assertEquals(10L, result.bytesWritten)
        assertFalse(ResumePolicy.metaFileFor(part).exists())
    }

    @Test
    fun noValidatorStartsFromZeroWithoutRange() = runBlocking {
        val url = server.url("/no-validator").toString()
        val part = partFile()
        part.writeBytes("old".toByteArray()) // 有旧 .part，但旁边没有校验器元数据
        server.enqueue(enqueue200("fresh", etag = "\"v1\""))

        val result = downloader.download(url, part) { _, _ -> }

        val request = server.takeRequest()
        assertNull("无校验器时禁止续传", request.getHeader("Range"))
        assertNull(request.getHeader("If-Range"))
        assertEquals("fresh", part.readText())
        assertFalse(result.resumed)
        assertEquals(5L, result.bytesWritten)
    }

    @Test
    fun weakEtagIsNotPersistedAndCannotResume() = runBlocking {
        val url = server.url("/weak-etag").toString()
        val part = partFile()
        part.writeBytes("old".toByteArray())
        val weakMeta = ResumeMeta(url = url, etag = "W/\"v1\"", totalBytes = 10L)
        assertFalse(
            "弱 ETag 无可用校验器，不应写入元数据",
            ResumePolicy.saveMeta(ResumePolicy.metaFileFor(part), weakMeta)
        )
        assertFalse(ResumePolicy.metaFileFor(part).exists())
        server.enqueue(enqueue200("fresh", etag = "W/\"v1\""))

        val result = downloader.download(url, part) { _, _ -> }

        val request = server.takeRequest()
        assertNull(request.getHeader("Range"))
        assertEquals("fresh", part.readText())
        assertFalse(result.resumed)
    }

    @Test
    fun rangeNotSatisfiable416ResetsAndRetriesOnceWithoutRange() = runBlocking {
        val url = server.url("/416").toString()
        val part = seed(partFile(), "hello", url, etag = "\"v1\"", total = 10L)
        server.enqueue(MockResponse().setResponseCode(416))
        server.enqueue(enqueue200("0123456789", etag = "\"v1\""))

        val result = downloader.download(url, part) { _, _ -> }

        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals("bytes=5-", first.getHeader("Range"))
        assertEquals("\"v1\"", first.getHeader("If-Range"))
        assertNull("416 后应删 .part 并从头重下", second.getHeader("Range"))
        assertEquals("0123456789", part.readText())
        assertFalse(result.resumed)
        assertEquals(10L, result.bytesWritten)
    }

    @Test
    fun second416ThrowsHttpStatus416() = runBlocking {
        val url = server.url("/416-twice").toString()
        val part = seed(partFile(), "hello", url, etag = "\"v1\"", total = 10L)
        server.enqueue(MockResponse().setResponseCode(416))
        server.enqueue(MockResponse().setResponseCode(416))

        val error = runCatching { downloader.download(url, part) { _, _ -> } }.exceptionOrNull()

        assertTrue(error is HttpDownloader.HttpStatusException)
        assertEquals(416, (error as HttpDownloader.HttpStatusException).code)
        assertNotNull(server.takeRequest())
        assertNotNull(server.takeRequest())
    }

    @Test
    fun untrusted206TwiceFailsInsteadOfLoopingForever() = runBlocking {
        val url = server.url("/untrusted-twice").toString()
        val part = seed(partFile(), "hello", url, etag = "\"v1\"", total = 10L)
        server.enqueue(enqueue206("XXXXX", "bytes 0-4/10", etag = "\"v1\""))
        server.enqueue(enqueue206("YYYYY", "bytes 2-6/10", etag = "\"v1\""))

        val error = runCatching { downloader.download(url, part) { _, _ -> } }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is java.io.IOException)
        assertFalse(error is HttpDownloader.HttpStatusException)
        assertNotNull(server.takeRequest())
        assertNotNull(server.takeRequest())
    }

    @Test
    fun chunked206WithKnownTotalAppends() = runBlocking {
        val url = server.url("/chunked-206").toString()
        val part = seed(partFile(), "hello", url, etag = "\"v1\"", total = 10L)
        server.enqueue(
            MockResponse().setResponseCode(206)
                .setHeader("ETag", "\"v1\"")
                .setHeader("Content-Range", "bytes 5-9/10")
                .setChunkedBody("world", 2)
        )

        val result = downloader.download(url, part) { _, _ -> }

        val request = server.takeRequest()
        assertEquals("bytes=5-", request.getHeader("Range"))
        assertEquals("helloworld", part.readText())
        assertTrue(result.resumed)
        assertEquals(10L, result.bytesWritten)
        assertEquals(10L, result.totalBytes)
    }

    @Test
    fun unknownTotalOn206RangeIsUntrustedAndRedownloads() = runBlocking {
        val url = server.url("/star-total").toString()
        val part = seed(partFile(), "hello", url, etag = "\"v1\"", total = 0L)
        server.enqueue(enqueue206("world", "bytes 5-9/*", etag = "\"v1\""))
        server.enqueue(enqueue200("0123456789", etag = "\"v1\""))

        val result = downloader.download(url, part) { _, _ -> }

        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals("bytes=5-", first.getHeader("Range"))
        assertNull("总长未知的 206 不可信，必须整段重下", second.getHeader("Range"))
        assertEquals("0123456789", part.readText())
        assertFalse(result.resumed)
    }
}
