package com.saki.videocut.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

class MediaIntegrityTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun header(type: String, size: Long): ByteArray {
        val b = ByteArray(8)
        b[0] = ((size shr 24) and 0xFF).toByte()
        b[1] = ((size shr 16) and 0xFF).toByte()
        b[2] = ((size shr 8) and 0xFF).toByte()
        b[3] = (size and 0xFF).toByte()
        for (i in 0 until 4) b[4 + i] = type[i].code.toByte()
        return b
    }

    private fun largeHeader(type: String, size: Long): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(header(type, 1L))
        for (i in 7 downTo 0) out.write(((size shr (i * 8)) and 0xFF).toInt())
        return out.toByteArray()
    }

    /** ftyp + moov + mdat（faststart 顺序），payload 为 mdat 数据长度 */
    private fun mp4(payload: Int = 1024): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(header("ftyp", 16L))
        out.write(ByteArray(8))
        out.write(header("moov", 24L))
        out.write(ByteArray(16))
        out.write(header("mdat", 8L + payload))
        out.write(ByteArray(payload))
        return out.toByteArray()
    }

    /** ftyp + mdat + moov（moov 在末尾） */
    private fun mp4MoovLast(payload: Int = 1024): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(header("ftyp", 16L))
        out.write(ByteArray(8))
        out.write(header("mdat", 8L + payload))
        out.write(ByteArray(payload))
        out.write(header("moov", 24L))
        out.write(ByteArray(16))
        return out.toByteArray()
    }

    private fun write(name: String, bytes: ByteArray): File {
        val f = tmp.newFile(name)
        f.writeBytes(bytes)
        return f
    }

    @Test
    fun complete_faststart_file_is_complete() {
        val f = write("ok.mp4", mp4())
        assertEquals(MediaIntegrity.State.COMPLETE, MediaIntegrity.check(f))
        assertFalse(MediaIntegrity.isIncomplete(f))
    }

    @Test
    fun complete_moov_last_file_is_complete() {
        val f = write("last.mp4", mp4MoovLast())
        assertEquals(MediaIntegrity.State.COMPLETE, MediaIntegrity.check(f))
    }

    @Test
    fun truncated_mdat_is_incomplete() {
        val full = mp4(payload = 4096)
        val f = write("cut.mp4", full.copyOfRange(0, full.size - 1000))
        assertEquals(MediaIntegrity.State.INCOMPLETE, MediaIntegrity.check(f))
        assertTrue(MediaIntegrity.isIncomplete(f))
    }

    @Test
    fun truncated_before_moov_is_incomplete() {
        val full = mp4MoovLast(payload = 4096)
        val f = write("cut2.mp4", full.copyOfRange(0, full.size - 40))
        assertEquals(MediaIntegrity.State.INCOMPLETE, MediaIntegrity.check(f))
    }

    @Test
    fun header_only_file_is_incomplete() {
        val f = write("head.mp4", mp4().copyOfRange(0, 40))
        assertEquals(MediaIntegrity.State.INCOMPLETE, MediaIntegrity.check(f))
    }

    @Test
    fun tiny_file_is_incomplete() {
        val f = write("tiny.mp4", ByteArray(8))
        assertEquals(MediaIntegrity.State.INCOMPLETE, MediaIntegrity.check(f))
    }

    @Test
    fun missing_moov_is_incomplete() {
        val out = ByteArrayOutputStream()
        out.write(header("ftyp", 16L))
        out.write(ByteArray(8))
        out.write(header("mdat", 8L + 64))
        out.write(ByteArray(64))
        val f = write("nomoov.mp4", out.toByteArray())
        assertEquals(MediaIntegrity.State.INCOMPLETE, MediaIntegrity.check(f))
    }

    @Test
    fun trailing_garbage_is_incomplete() {
        val out = ByteArrayOutputStream()
        out.write(mp4())
        out.write(byteArrayOf(1, 2, 3))
        val f = write("tail.mp4", out.toByteArray())
        assertEquals(MediaIntegrity.State.INCOMPLETE, MediaIntegrity.check(f))
    }

    @Test
    fun large_size_box_is_supported() {
        val payload = 2048
        val out = ByteArrayOutputStream()
        out.write(header("ftyp", 16L))
        out.write(ByteArray(8))
        out.write(header("moov", 24L))
        out.write(ByteArray(16))
        out.write(largeHeader("mdat", 16L + payload))
        out.write(ByteArray(payload))
        val full = out.toByteArray()
        assertEquals(MediaIntegrity.State.COMPLETE, MediaIntegrity.check(write("big.mp4", full)))
        val cut = full.copyOfRange(0, full.size - 500)
        assertEquals(MediaIntegrity.State.INCOMPLETE, MediaIntegrity.check(write("bigcut.mp4", cut)))
    }

    @Test
    fun zero_size_box_extends_to_end() {
        val out = ByteArrayOutputStream()
        out.write(header("ftyp", 16L))
        out.write(ByteArray(8))
        out.write(header("moov", 24L))
        out.write(ByteArray(16))
        out.write(header("mdat", 0L))
        out.write(ByteArray(512))
        val f = write("zero.mp4", out.toByteArray())
        assertEquals(MediaIntegrity.State.COMPLETE, MediaIntegrity.check(f))
    }

    @Test
    fun other_container_is_unknown_and_not_flagged() {
        val f = write("a.mkv", ByteArray(64))
        assertEquals(MediaIntegrity.State.UNKNOWN, MediaIntegrity.check(f))
        assertFalse(MediaIntegrity.isIncomplete(f))
    }

    @Test
    fun missing_file_is_unknown() {
        val f = File(tmp.root, "nope.mp4")
        assertEquals(MediaIntegrity.State.UNKNOWN, MediaIntegrity.check(f))
    }
}
