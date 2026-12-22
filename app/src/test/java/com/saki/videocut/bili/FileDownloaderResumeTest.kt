package com.saki.videocut.bili

import com.saki.videocut.filemode.download.ResumeMeta
import com.saki.videocut.filemode.download.ResumePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import kotlin.coroutines.coroutineContext

/**
 * bili/FileDownloader 严格续传（MockWebServer，真实 BiliHttp.client）：
 * Range + If-Range、ETag 变化重下、缺 Content-Range 重下、无校验器从头下、
 * backup 候选不复用旧 URL 续传数据、416 保持原策略（已有内容视为已下完）。
 */
class FileDownloaderResumeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    private fun dest(name: String = "video.m4s"): File = File(tmp.root, name)

    private fun enqueue200(body: String, etag: String? = null): MockResponse {
        val resp = MockResponse().setResponseCode(200).setBody(body)
        if (etag != null) resp.setHeader("ETag", etag)
        return resp
    }

    private fun enqueue206(body: String, contentRange: String?, etag: String? = null): MockResponse {
        val resp = MockResponse().setResponseCode(206).setBody(body)
        if (contentRange != null) resp.setHeader("Content-Range", contentRange)
        if (etag != null) resp.setHeader("ETag", etag)
        return resp
    }

    private fun seed(dest: File, content: String, url: String, etag: String? = "\"v1\"", total: Long = content.length.toLong()): File {
        dest.writeBytes(content.toByteArray())
        ResumePolicy.saveMeta(
            ResumePolicy.metaFileFor(dest),
            ResumeMeta(url = url, etag = etag, totalBytes = total)
        )
        return dest
    }

    @Test
    fun resumeWithStrongEtagSendsRangeAndIfRange() = runBlocking {
        val url = server.url("/video.m4s").toString()
        val dest = seed(dest(), "hello", url, etag = "\"v1\"", total = 10L)
        server.enqueue(enqueue206("world", "bytes 5-9/10", etag = "\"v1\""))

        FileDownloader.download(url, emptyList(), dest, headers = emptyMap())

        val request = server.takeRequest()
        assertEquals("bytes=5-", request.getHeader("Range"))
        assertEquals("\"v1\"", request.getHeader("If-Range"))
        assertEquals("helloworld", dest.readText())
        assertFalse("成功后应删除续传元数据", ResumePolicy.metaFileFor(dest).exists())
    }

    @Test
    fun etagChangeOn206FallsBackToFullRedownload() = runBlocking {
        val url = server.url("/etag.m4s").toString()
        val dest = seed(dest(), "hello", url, etag = "\"v1\"", total = 10L)
        server.enqueue(enqueue206("world", "bytes 5-9/10", etag = "\"v2\""))
        server.enqueue(enqueue200("NEWCONTENT", etag = "\"v2\""))

        FileDownloader.download(url, emptyList(), dest, headers = emptyMap())

        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals("bytes=5-", first.getHeader("Range"))
        assertEquals("\"v1\"", first.getHeader("If-Range"))
        assertNull("校验器变化后必须重下，不能带 Range", second.getHeader("Range"))
        assertNull(second.getHeader("If-Range"))
        assertEquals("NEWCONTENT", dest.readText())
        assertFalse(ResumePolicy.metaFileFor(dest).exists())
    }

    @Test
    fun missingContentRangeOn206FallsBackToFullRedownload() = runBlocking {
        val url = server.url("/no-range.m4s").toString()
        val dest = seed(dest(), "hello", url, etag = "\"v1\"", total = 10L)
        server.enqueue(enqueue206("world", contentRange = null, etag = "\"v1\""))
        server.enqueue(enqueue200("fresh", etag = "\"v1\""))

        FileDownloader.download(url, emptyList(), dest, headers = emptyMap())

        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals("bytes=5-", first.getHeader("Range"))
        assertNull(second.getHeader("Range"))
        assertEquals("fresh", dest.readText())
    }

    @Test
    fun noValidatorStartsFromZeroWithoutRange() = runBlocking {
        val url = server.url("/no-validator.m4s").toString()
        val dest = dest()
        dest.writeBytes("old".toByteArray()) // 有旧内容但没有校验器元数据
        server.enqueue(enqueue200("fresh", etag = "\"v1\""))

        FileDownloader.download(url, emptyList(), dest, headers = emptyMap())

        val request = server.takeRequest()
        assertNull("无校验器时禁止续传", request.getHeader("Range"))
        assertNull(request.getHeader("If-Range"))
        assertEquals("fresh", dest.readText())
        assertFalse(ResumePolicy.metaFileFor(dest).exists())
    }

    @Test
    fun backupUrlDoesNotReuseOldUrlResumeData() = runBlocking {
        val primary = server.url("/primary.m4s").toString()
        val backup = server.url("/backup.m4s").toString()
        val dest = seed(dest(), "hello", primary, etag = "\"v1\"", total = 10L)
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(enqueue200("fresh", etag = "\"b1\""))

        FileDownloader.download(primary, listOf(backup), dest, headers = emptyMap())

        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals("/primary.m4s", first.path)
        assertEquals("bytes=5-", first.getHeader("Range"))
        assertEquals("\"v1\"", first.getHeader("If-Range"))
        assertEquals("/backup.m4s", second.path)
        assertNull("不同 URL 不能复用旧 dest 的续传数据", second.getHeader("Range"))
        assertNull(second.getHeader("If-Range"))
        assertEquals("fresh", dest.readText())
        assertFalse(ResumePolicy.metaFileFor(dest).exists())
    }

    @Test
    fun rangeNotSatisfiable416KeepsOriginalStrategy() = runBlocking {
        val url = server.url("/416.m4s").toString()
        val dest = seed(dest(), "hello", url, etag = "\"v1\"", total = 5L)
        server.enqueue(MockResponse().setResponseCode(416))
        val progress = mutableListOf<Pair<Long, Long>>()

        FileDownloader.download(url, emptyList(), dest, headers = emptyMap()) { done, total ->
            progress.add(done to total)
        }

        val request = server.takeRequest()
        assertEquals("bytes=5-", request.getHeader("Range"))
        assertEquals("416 时保留原内容（原策略）", "hello", dest.readText())
        assertNotNull(request.getHeader("If-Range"))
        assertTrue("416 原策略会回调 (已有长度, 已有长度)", progress.contains(5L to 5L))
        assertFalse("416 视为完成后清元数据", ResumePolicy.metaFileFor(dest).exists())
    }

    @Test
    fun cancellationDeletesMetaAndInvalidPartial() = runBlocking {
        val url = "http://127.0.0.1:1/never.m4s"
        val dest = seed(dest(), "hello", url, etag = "\"v1\"", total = 10L)
        val meta = ResumePolicy.metaFileFor(dest)
        assertTrue(dest.exists())
        assertTrue(meta.exists())

        val job = launch(Dispatchers.IO) {
            coroutineContext[Job]?.cancel()
            FileDownloader.download(url, emptyList(), dest, headers = emptyMap())
        }
        job.join()

        assertTrue(job.isCancelled)
        assertFalse("取消后应删除失效的 dest 半成品", dest.exists())
        assertFalse("取消后应删除续传元数据", meta.exists())
    }
}
