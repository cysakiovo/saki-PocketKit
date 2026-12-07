package com.saki.videocut.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** LocalVideoInfo 纯逻辑单测：格式化 + 文件层面读取（用临时目录里的真实文件） */
class LocalVideoInfoTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun formatSize_readableUnits() {
        assertEquals("0 B", LocalVideoInfo.formatSize(0L))
        assertEquals("512 B", LocalVideoInfo.formatSize(512L))
        assertEquals("1.0 KB", LocalVideoInfo.formatSize(1024L))
        assertEquals("1.5 KB", LocalVideoInfo.formatSize(1536L))
        assertEquals("1.0 MB", LocalVideoInfo.formatSize(1024L * 1024L))
        assertEquals("1.50 GB", LocalVideoInfo.formatSize(1024L * 1024L * 1024L * 3L / 2L))
    }

    @Test
    fun formatSize_negativeIsUnreadable() {
        assertEquals(LocalVideoInfo.UNREADABLE, LocalVideoInfo.formatSize(-1L))
    }

    @Test
    fun formatLastModified_matchesPattern() {
        val ms = 1_700_000_000_000L
        val expected = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
        assertEquals(expected, LocalVideoInfo.formatLastModified(ms))
        assertTrue(LocalVideoInfo.formatLastModified(ms).matches(Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}")))
    }

    @Test
    fun formatLastModified_nonPositiveIsUnreadable() {
        assertEquals(LocalVideoInfo.UNREADABLE, LocalVideoInfo.formatLastModified(0L))
        assertEquals(LocalVideoInfo.UNREADABLE, LocalVideoInfo.formatLastModified(-5L))
    }

    @Test
    fun formatResolution_andCodec() {
        assertEquals("1920×1080", LocalVideoInfo.formatResolution(1920, 1080))
        assertEquals("1080×1920", LocalVideoInfo.formatResolution(1080, 1920))
        assertEquals(LocalVideoInfo.UNREADABLE, LocalVideoInfo.formatResolution(0, 1080))
        assertEquals(LocalVideoInfo.UNREADABLE, LocalVideoInfo.formatResolution(1920, -1))

        assertEquals("H.264", LocalVideoInfo.formatCodec("video/avc"))
        assertEquals("H.265", LocalVideoInfo.formatCodec("video/hevc"))
        assertEquals("AV1", LocalVideoInfo.formatCodec("video/av1"))
        assertEquals("VP9", LocalVideoInfo.formatCodec("video/vp9"))
        // 认不出的子类型直接大写
        assertEquals("MP4", LocalVideoInfo.formatCodec("video/mp4"))
        assertEquals(LocalVideoInfo.UNREADABLE, LocalVideoInfo.formatCodec(""))
        assertEquals(LocalVideoInfo.UNREADABLE, LocalVideoInfo.formatCodec("   "))
    }

    @Test
    fun readFile_readsSizeAndLastModified() {
        val file = tmp.newFile("clip.mp4")
        file.writeBytes(ByteArray(3) { it.toByte() })
        val fixed = 1_600_000_000_000L
        assertTrue("临时文件应能设置最后修改时间", file.setLastModified(fixed))

        val info = LocalVideoInfo.readFile(file)
        assertNotNull(info)
        assertEquals(file.absolutePath, info!!.path)
        assertEquals(3L, info.sizeBytes)
        assertEquals(file.lastModified(), info.lastModifiedMs)
        assertEquals(
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(fixed)),
            LocalVideoInfo.formatLastModified(info.lastModifiedMs)
        )
    }

    @Test
    fun readFile_missingFileAndDirectoryReturnNull() {
        val missing = File(tmp.root, "not-there.mp4")
        assertNull(LocalVideoInfo.readFile(missing))

        val dir = tmp.newFolder("sub")
        assertNull(LocalVideoInfo.readFile(dir))
    }

    @Test
    fun readMedia_missingFileReturnsNullWithoutThrowing() {
        val missing = File(tmp.root, "not-there.mp4")
        assertNull(LocalVideoInfo.readMedia(missing))
    }
}
