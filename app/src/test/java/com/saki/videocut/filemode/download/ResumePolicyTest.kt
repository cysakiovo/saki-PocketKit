package com.saki.videocut.filemode.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 严格续传纯逻辑单测：If-Range / 起始偏移 / 总长 / ETag 变化 / 缺失校验器 / 元数据文件。
 */
class ResumePolicyTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val url = "https://example.com/video.mp4"
    private val lm = "Wed, 01 Jan 2025 00:00:00 GMT"
    private val meta = ResumeMeta(url = url, etag = "\"v1\"", lastModified = lm, totalBytes = 100L)

    // ---------------- 校验器 ----------------

    @Test
    fun strongEtagRejectsWeakAndBlank() {
        assertEquals("\"v1\"", ResumePolicy.strongEtag("  \"v1\"  "))
        assertNull(ResumePolicy.strongEtag("W/\"v1\""))
        assertNull(ResumePolicy.strongEtag("w/\"v1\""))
        assertNull(ResumePolicy.strongEtag(""))
        assertNull(ResumePolicy.strongEtag(null))
    }

    @Test
    fun validatorPrefersStrongEtagThenLastModified() {
        assertEquals("\"v1\"", ResumePolicy.validatorOf(meta))
        assertEquals(lm, ResumePolicy.validatorOf(ResumeMeta(url = url, lastModified = lm)))
        assertNull(ResumePolicy.validatorOf(ResumeMeta(url = url, etag = "W/\"weak\"")))
        assertNull(ResumePolicy.validatorOf(ResumeMeta(url = url)))
        assertNull(ResumePolicy.validatorOf(null))
    }

    @Test
    fun metaFromDropsWeakValidatorAndMissingValidators() {
        val strong = ResumePolicy.metaFrom(url, "\"v1\"", lm, 10L)
        assertEquals("\"v1\"", strong?.etag)
        assertEquals(lm, strong?.lastModified)
        assertEquals(10L, strong?.totalBytes)

        val lmOnly = ResumePolicy.metaFrom(url, "W/\"v1\"", lm, -1L)
        assertNull(lmOnly?.etag)
        assertEquals(lm, lmOnly?.lastModified)
        assertEquals(0L, lmOnly?.totalBytes)

        assertNull(ResumePolicy.metaFrom(url, "W/\"v1\"", "  ", 10L))
        assertNull(ResumePolicy.metaFrom(url, null, null, 10L))
    }

    // ---------------- 续传资格与请求头 ----------------

    @Test
    fun canResumeRequiresValidatorUrlAndExistingBytes() {
        assertTrue(ResumePolicy.canResume(url, 10L, meta))
        assertTrue(ResumePolicy.canResume(url, 100L, meta))
        // 没有已有字节 / 没有元数据 / 没有校验器（含弱 ETag）都不续传
        assertFalse(ResumePolicy.canResume(url, 0L, meta))
        assertFalse(ResumePolicy.canResume(url, 10L, null))
        assertFalse(ResumePolicy.canResume(url, 10L, ResumeMeta(url = url)))
        assertFalse(ResumePolicy.canResume(url, 10L, ResumeMeta(url = url, etag = "W/\"v1\"")))
        // URL 不一致 / 已有字节超过记录总长：按失效处理
        assertFalse(ResumePolicy.canResume("https://example.com/other.mp4", 10L, meta))
        assertFalse(ResumePolicy.canResume(url, 101L, meta))
    }

    @Test
    fun resumeHeadersCarryRangeAndIfRange() {
        val etagHeaders = ResumePolicy.resumeHeaders(40L, meta)
        assertEquals("bytes=40-", etagHeaders["Range"])
        assertEquals("\"v1\"", etagHeaders["If-Range"])

        val lmOnly = ResumeMeta(url = url, lastModified = lm)
        val lmHeaders = ResumePolicy.resumeHeaders(40L, lmOnly)
        assertEquals("bytes=40-", lmHeaders["Range"])
        assertEquals(lm, lmHeaders["If-Range"])

        // 无校验器时不带 Range（从头下），也绝不裸续
        assertTrue(ResumePolicy.resumeHeaders(40L, ResumeMeta(url = url)).isEmpty())
        assertTrue(ResumePolicy.resumeHeaders(40L, ResumeMeta(url = url, etag = "W/\"v1\"")).isEmpty())
        // 没有已有字节不发 Range
        assertTrue(ResumePolicy.resumeHeaders(0L, meta).isEmpty())
    }

    // ---------------- 响应判定 ----------------

    @Test
    fun http200AlwaysRestartsFromZero() {
        val plan = ResumePolicy.planResponse(url, 40L, true, 200, "\"v2\"", null, null, 10L, meta)
        assertTrue(plan is ResumePolicy.Restart)
        assertTrue(plan.useResponseBody)
        assertFalse(plan.append)
        assertEquals(10L, plan.totalBytes)
    }

    @Test
    fun valid206WithMatchingStrongEtagAppends() {
        val plan = ResumePolicy.planResponse(
            url = url, existingBytes = 40L, sentRange = true, code = 206,
            etag = "\"v1\"", lastModified = lm,
            contentRange = "bytes 40-99/100", contentLength = 60L, savedMeta = meta
        )
        assertTrue(plan is ResumePolicy.Append)
        assertTrue(plan.append)
        assertTrue(plan.useResponseBody)
        assertEquals(100L, plan.totalBytes)
    }

    @Test
    fun valid206WithMatchingLastModifiedOnlyAppends() {
        val lmMeta = ResumeMeta(url = url, lastModified = lm, totalBytes = 100L)
        val plan = ResumePolicy.planResponse(
            url = url, existingBytes = 40L, sentRange = true, code = 206,
            etag = null, lastModified = lm,
            contentRange = "bytes 40-99/100", contentLength = 60L, savedMeta = lmMeta
        )
        assertTrue(plan is ResumePolicy.Append)
        assertEquals(100L, plan.totalBytes)
    }

    @Test
    fun missingContentRangeIsUntrusted() {
        val plan = ResumePolicy.planResponse(url, 40L, true, 206, "\"v1\"", null, null, 60L, meta)
        assertTrue(plan is ResumePolicy.Untrusted)
        assertFalse(plan.useResponseBody)
    }

    @Test
    fun startOffsetMismatchIsUntrusted() {
        val plan = ResumePolicy.planResponse(
            url, 40L, true, 206, "\"v1\"", null, "bytes 0-59/100", 60L, meta
        )
        assertTrue(plan is ResumePolicy.Untrusted)
        assertEquals("start-offset-mismatch", plan.reason)
    }

    @Test
    fun totalTooSmallIsUntrusted() {
        // end=99 但 total=90：总长不合理
        val plan = ResumePolicy.planResponse(
            url, 40L, true, 206, "\"v1\"", null, "bytes 40-99/90", 60L, meta
        )
        assertTrue(plan is ResumePolicy.Untrusted)
        assertEquals("total-too-small", plan.reason)
    }

    @Test
    fun contentLengthNotMatchingContentRangeIsUntrusted() {
        val plan = ResumePolicy.planResponse(
            url, 40L, true, 206, "\"v1\"", null, "bytes 40-99/100", 59L, meta
        )
        assertTrue(plan is ResumePolicy.Untrusted)
        assertEquals("content-length-mismatch", plan.reason)
    }

    @Test
    fun etagChangedIsUntrusted() {
        val plan = ResumePolicy.planResponse(
            url, 40L, true, 206, "\"v2\"", null, "bytes 40-99/100", 60L, meta
        )
        assertTrue(plan is ResumePolicy.Untrusted)
        assertEquals("validator-changed", plan.reason)
    }

    @Test
    fun missingOrWeakEtagOn206IsUntrusted() {
        val missing = ResumePolicy.planResponse(
            url, 40L, true, 206, null, null, "bytes 40-99/100", 60L, meta
        )
        assertTrue(missing is ResumePolicy.Untrusted)

        val weak = ResumePolicy.planResponse(
            url, 40L, true, 206, "W/\"v1\"", null, "bytes 40-99/100", 60L, meta
        )
        assertTrue(weak is ResumePolicy.Untrusted)
    }

    @Test
    fun lastModifiedChangeOn206IsUntrusted() {
        val plan = ResumePolicy.planResponse(
            url, 40L, true, 206, "\"v1\"", "Thu, 02 Jan 2025 00:00:00 GMT",
            "bytes 40-99/100", 60L, meta
        )
        assertTrue(plan is ResumePolicy.Untrusted)
        assertEquals("validator-changed", plan.reason)
    }

    @Test
    fun unknownTotalOnResumeIsUntrusted() {
        // bytes 40-49/* 即使 Content-Length 已知，也无法证明 206 一直覆盖到文件末尾，拒绝续传
        val plan = ResumePolicy.planResponse(
            url, 40L, true, 206, "\"v1\"", null, "bytes 40-49/*", 10L, meta
        )
        assertTrue(plan is ResumePolicy.Untrusted)
        assertEquals("unknown-total", plan.reason)
    }

    @Test
    fun chunked206WithKnownTotalAppends() {
        val plan = ResumePolicy.planResponse(
            url, 40L, true, 206, "\"v1\"", null, "bytes 40-99/100", -1L, meta
        )
        assertTrue(plan is ResumePolicy.Append)
        assertEquals(100L, plan.totalBytes)
    }

    @Test
    fun partialRangeWithChunkedBodyCannotTrustTotal() {
        // total 声明 100，但 Content-Range 只到 59：本次只写到 60 字节，长度校验会失败而不是续传成功
        val plan = ResumePolicy.planResponse(
            url, 40L, true, 206, "\"v1\"", null, "bytes 40-59/100", 20L, meta
        )
        assertTrue(plan is ResumePolicy.Append)
        assertEquals(100L, plan.totalBytes)
    }

    @Test
    fun rangeResponseWithoutRequestOnlyTrustedFromZero() {
        // 没请求 Range 却回 206：只有从 0 开始且长度自洽才当整段数据
        val fromZero = ResumePolicy.planResponse(
            url, 0L, false, 206, "\"v1\"", null, "bytes 0-99/100", 100L, null
        )
        assertTrue(fromZero is ResumePolicy.Restart)
        assertTrue(fromZero.useResponseBody)
        assertEquals(100L, fromZero.totalBytes)

        val notZero = ResumePolicy.planResponse(
            url, 0L, false, 206, "\"v1\"", null, "bytes 10-99/100", 90L, null
        )
        assertTrue(notZero is ResumePolicy.Untrusted)
    }

    @Test
    fun unsupportedCodeIsUntrusted() {
        val plan = ResumePolicy.planResponse(url, 40L, true, 304, null, null, null, -1L, meta)
        assertTrue(plan is ResumePolicy.Untrusted)
    }

    // ---------------- 元数据文件 ----------------

    @Test
    fun metaRoundTripAndNoSensitiveHeaders() {
        val data = tmp.newFile("abc.part")
        val metaFile = ResumePolicy.metaFileFor(data)
        assertEquals("abc.part.meta.json", metaFile.name)
        assertEquals(data.parentFile, metaFile.parentFile)

        assertTrue(ResumePolicy.saveMetaFrom(metaFile, url, "W/\"weak\"", lm, 123L))
        val raw = metaFile.readText()
        // 只保存 URL / 强 ETag（这里弱 ETag 被丢弃）/ Last-Modified / 总长，不保存任何请求头
        assertFalse(raw.contains("Referer"))
        assertFalse(raw.contains("Cookie"))
        assertFalse(raw.contains("Authorization"))
        assertFalse(raw.contains("User-Agent"))
        val loaded = ResumePolicy.loadMeta(metaFile)
        assertEquals(url, loaded?.url)
        assertNull("弱 ETag 不能落盘", loaded?.etag)
        assertEquals(lm, loaded?.lastModified)
        assertEquals(123L, loaded?.totalBytes)

        // 覆盖写入强 ETag 后可读回
        assertTrue(ResumePolicy.saveMetaFrom(metaFile, url, "\"strong\"", lm, 200L))
        val strong = ResumePolicy.loadMeta(metaFile)
        assertEquals("\"strong\"", strong?.etag)
        assertEquals(200L, strong?.totalBytes)

        // 删除元数据
        ResumePolicy.deleteMeta(metaFile)
        assertFalse(metaFile.exists())
        assertNull(ResumePolicy.loadMeta(metaFile))
    }

    @Test
    fun corruptOrValidatorlessMetaLoadsAsNull() {
        val data = tmp.newFile("bad.part")
        val metaFile = ResumePolicy.metaFileFor(data)
        metaFile.writeText("{not-json")
        assertNull(ResumePolicy.loadMeta(metaFile))

        // 只有弱 ETag 的旧/坏元数据：读出后没有校验器，视为不可续传
        metaFile.writeText("{\"url\":\"$url\",\"etag\":\"W/\\\\\\\"v1\\\\\\\"\",\"totalBytes\":10}")
        assertNull(ResumePolicy.loadMeta(metaFile))

        metaFile.writeText("{\"url\":\"$url\",\"lastModified\":\"$lm\",\"totalBytes\":0}")
        val lmOnly = ResumePolicy.loadMeta(metaFile)
        assertEquals(lm, lmOnly?.lastModified)
        assertNull(lmOnly?.etag)
    }
}
