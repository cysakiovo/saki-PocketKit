package com.saki.videocut.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/**
 * HLS 分片级续传的纯逻辑单测：指纹稳定性 / 指纹变化、跳过已完成分片、
 * 指纹不一致清空重来、组装顺序、缺分片报错与清理接口。
 */
class HlsWorkStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun playlist(
        urls: List<String> = listOf("https://cdn.example/a.ts", "https://cdn.example/b.ts"),
        init: String? = null,
        keyUrl: String? = "https://cdn.example/key.bin",
        iv: ByteArray? = byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1),
        seqBase: Long = 0
    ): HlsMediaPlaylist = HlsMediaPlaylist(
        segments = urls.mapIndexed { i, u -> HlsSegment(u, keyUrl, iv, seqBase + i) },
        initUrl = init,
        durationSec = urls.size * 4,
        isLive = false
    )

    @Test
    fun fingerprintChangesWithUrlSequenceKeyIvOrInit() {
        val fp = HlsWork.fingerprint(HlsWork.TRACK_MAIN, playlist())

        assertNotEquals(
            "分片 URL 变化要换指纹（签名过期等）",
            fp,
            HlsWork.fingerprint(HlsWork.TRACK_MAIN, playlist(urls = listOf("https://cdn.example/a.ts?token=2", "https://cdn.example/b.ts")))
        )
        assertNotEquals(
            "MEDIA-SEQUENCE 变化会改变默认 IV，要换指纹",
            fp,
            HlsWork.fingerprint(HlsWork.TRACK_MAIN, playlist(seqBase = 10))
        )
        assertNotEquals(
            "密钥 URI 变化要换指纹",
            fp,
            HlsWork.fingerprint(HlsWork.TRACK_MAIN, playlist(keyUrl = "https://cdn.example/key2.bin"))
        )
        assertNotEquals(
            "显式 IV 变化要换指纹",
            fp,
            HlsWork.fingerprint(HlsWork.TRACK_MAIN, playlist(iv = byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2)))
        )
        assertNotEquals(
            "init 变化要换指纹",
            fp,
            HlsWork.fingerprint(HlsWork.TRACK_MAIN, playlist(init = "https://cdn.example/init.mp4"))
        )
        assertNotEquals(
            "主轨与音轨指纹不能相同",
            fp,
            HlsWork.fingerprint(HlsWork.TRACK_AUDIO, playlist())
        )
    }

    @Test
    fun fingerprintIsStableForSamePlaylist() {
        val a = HlsWork.fingerprint(HlsWork.TRACK_MAIN, playlist())
        val b = HlsWork.fingerprint(HlsWork.TRACK_MAIN, playlist())
        assertEquals(a, b)
        // SHA-256 十六进制：64 个字符
        assertEquals(64, a.length)
        assertTrue(a.all { it in "0123456789abcdef" })
    }

    @Test
    fun resumeKeepsCompletedSegmentsWhenFingerprintMatches() {
        val dest = File(tmp.root, "video.mp4")
        val root = HlsWork.rootFor(dest)
        val fp = HlsWork.fingerprint(HlsWork.TRACK_MAIN, playlist())

        val work = HlsTrackWork(root, HlsWork.TRACK_MAIN)
        assertFalse("首次下载没有可续传状态", work.prepare(fp, 2))
        work.writeSegment(0, byteArrayOf(1, 2, 3))
        assertTrue(work.isCompleted(0))
        assertFalse(work.isCompleted(1))

        // 模拟下载分片 1 时中途被杀：剩一个 .part 临时文件
        val leftover = File(work.dir, work.segmentFile(1).name + ".part")
        leftover.writeBytes(byteArrayOf(9, 9, 9))
        assertTrue(leftover.exists())

        val resumed = HlsTrackWork(root, HlsWork.TRACK_MAIN)
        assertTrue("指纹一致应进入续传", resumed.prepare(fp, 2))
        assertTrue("已完成分片 0 要保留", resumed.isCompleted(0))
        assertFalse("未完成分片 1 仍要下载", resumed.isCompleted(1))
        assertFalse("残留 .part 应清掉", leftover.exists())
    }

    @Test
    fun fingerprintMismatchClearsWorkAndRestarts() {
        val dest = File(tmp.root, "video.mp4")
        val root = HlsWork.rootFor(dest)
        val fp1 = HlsWork.fingerprint(HlsWork.TRACK_MAIN, playlist())
        val work = HlsTrackWork(root, HlsWork.TRACK_MAIN)
        assertFalse(work.prepare(fp1, 2))
        work.writeInit(byteArrayOf(7))
        work.writeSegment(0, byteArrayOf(1))
        work.writeSegment(1, byteArrayOf(2))

        val fp2 = HlsWork.fingerprint(HlsWork.TRACK_MAIN, playlist(seqBase = 10))
        val restarted = HlsTrackWork(root, HlsWork.TRACK_MAIN)
        assertFalse("指纹变化必须清空重来", restarted.prepare(fp2, 2))
        assertFalse(restarted.isCompleted(0))
        assertFalse(restarted.isCompleted(1))
        assertFalse(restarted.hasInit())
        assertTrue(restarted.dir.isDirectory)
    }

    @Test
    fun prepareResetsWhenSegmentCountChanges() {
        val dest = File(tmp.root, "video.mp4")
        val root = HlsWork.rootFor(dest)
        val fp = HlsWork.fingerprint(HlsWork.TRACK_MAIN, playlist())
        val work = HlsTrackWork(root, HlsWork.TRACK_MAIN)
        assertFalse(work.prepare(fp, 2))
        work.writeSegment(0, byteArrayOf(1))
        // 同一指纹但分片总数变了（理论上不该发生）：manifest 不一致，必须重来
        val again = HlsTrackWork(root, HlsWork.TRACK_MAIN)
        assertFalse(again.prepare(fp, 3))
        assertFalse(again.isCompleted(0))
    }

    @Test
    fun assembleWritesInitThenSegmentsInOrder() {
        val dest = File(tmp.root, "video.mp4")
        val root = HlsWork.rootFor(dest)
        val fp = HlsWork.fingerprint(HlsWork.TRACK_MAIN, playlist(init = "https://cdn.example/init.mp4"))
        val work = HlsTrackWork(root, HlsWork.TRACK_MAIN)
        work.prepare(fp, 2)
        work.writeInit(byteArrayOf(9, 8))
        work.writeSegment(0, byteArrayOf(1, 2))
        work.writeSegment(1, byteArrayOf(3, 4, 5))

        val out = File(tmp.root, "assembled.mp4")
        work.assemble(out)
        assertArrayEquals(byteArrayOf(9, 8, 1, 2, 3, 4, 5), out.readBytes())
    }

    @Test
    fun assembleFailsWhenSegmentMissingAndDeletesPartialOutput() {
        val dest = File(tmp.root, "video.mp4")
        val root = HlsWork.rootFor(dest)
        val fp = HlsWork.fingerprint(HlsWork.TRACK_AUDIO, playlist())
        val work = HlsTrackWork(root, HlsWork.TRACK_AUDIO)
        work.prepare(fp, 2)
        work.writeSegment(0, byteArrayOf(1))

        val out = File(tmp.root, "assembled.ts")
        val e = assertThrows(IOException::class.java) { work.assemble(out) }
        assertTrue(e.message.orEmpty().contains("缺少分片"))
        assertFalse("缺分片时不能留下半截输出", out.exists())
    }

    @Test
    fun writeSegmentRejectsOutOfRangeIndex() {
        val dest = File(tmp.root, "video.mp4")
        val root = HlsWork.rootFor(dest)
        val work = HlsTrackWork(root, HlsWork.TRACK_MAIN)
        work.prepare(HlsWork.fingerprint(HlsWork.TRACK_MAIN, playlist()), 2)
        assertThrows(IllegalArgumentException::class.java) {
            work.writeSegment(2, byteArrayOf(1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            work.writeSegment(-1, byteArrayOf(1))
        }
    }

    @Test
    fun cleanupDeletesWorkDirButKeepsFinishedDest() {
        val dest = File(tmp.root, "video.mp4")
        dest.writeBytes(byteArrayOf(5, 6))
        val root = HlsWork.rootFor(dest)
        val fp = HlsWork.fingerprint(HlsWork.TRACK_MAIN, playlist())
        val main = HlsTrackWork(root, HlsWork.TRACK_MAIN).also { it.prepare(fp, 2) }
        main.writeSegment(0, byteArrayOf(1))
        val audio = HlsTrackWork(root, HlsWork.TRACK_AUDIO).also { it.prepare(fp, 2) }
        audio.writeSegment(0, byteArrayOf(2))
        assertTrue(root.isDirectory)

        HlsWork.cleanup(dest)
        assertFalse("工作目录应清掉", root.exists())
        assertTrue("成品文件不能被 cleanupWork 删除", dest.isFile)
    }
}
