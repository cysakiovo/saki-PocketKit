package com.saki.videocut.filemode.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 临时/半成品清理单测：
 * - 只清 filemode_parts 内无主 .part / 元数据、残留 staging、无主或过期 HLS 工作目录、过期未知临时文件；
 * - 当前（快照恢复）任务的 .part / 元数据保留。
 */
class DownloadTempCleanupTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val now = 1_000_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    private fun touch(file: File, mtime: Long): File {
        file.setLastModified(mtime)
        return file
    }

    @Test
    fun ownerTaskIdParsesPartAndMetaNames() {
        assertEquals("abc", DownloadTempCleanup.ownerTaskId("abc.part"))
        assertEquals("abc", DownloadTempCleanup.ownerTaskId("abc.part.meta.json"))
        assertNull(DownloadTempCleanup.ownerTaskId("abc.part.tmp"))
        assertNull(DownloadTempCleanup.ownerTaskId("abc.meta.json"))
        assertNull(DownloadTempCleanup.ownerTaskId("random.bin"))
    }

    @Test
    fun hlsWorkDirStaysInsideFilemodeParts() {
        val root = tmp.newFolder("parts")
        val dir = DownloadTempCleanup.hlsWorkDir(root, "task-1")
        assertEquals("hls-task-1", dir.name)
        assertEquals(root, dir.parentFile)
    }

    @Test
    fun collectStaleKeepsOwnedAndDeletesOrphansAndExpired() {
        val root = tmp.newFolder("filemode_parts")
        val stale = now - 2 * day
        val hlsStale = now - 8 * day
        val fresh = now - 60_000L

        // 当前任务（owned）：保留 .part、元数据、新鲜的 HLS 目录
        val ownedPart = touch(File(root, "keep.part").apply { writeText("x") }, fresh)
        val ownedMeta = touch(File(root, "keep.part.meta.json").apply { writeText("{}") }, fresh)
        val ownedHls = touch(File(root, "hls-keep").apply { mkdirs(); File(this, "seg.ts").writeText("x") }, fresh)

        // 无主 .part / 元数据：无论新旧都清
        val orphanPart = touch(File(root, "gone.part").apply { writeText("x") }, fresh)
        val orphanMeta = touch(File(root, "gone.part.meta.json").apply { writeText("{}") }, fresh)
        // 元数据原子写残留的 .tmp：新鲜的也清
        val metaTmp = touch(File(root, "keep.part.meta.json.tmp").apply { writeText("{") }, fresh)

        // staging：残留提交数据，整个清理
        val staging = File(root, SaveTransaction.STAGING_DIR).apply {
            mkdirs()
            File(this, "keep.part.staging").writeText("half")
        }

        // HLS 目录：无主的清；owned 但过期的也清
        val orphanHls = touch(File(root, "hls-orphan").apply { mkdirs(); File(this, "seg.ts").writeText("x") }, fresh)
        val expiredOwnedHls = touch(File(root, "hls-expired").apply { mkdirs(); File(this, "seg.ts").writeText("x") }, hlsStale)

        // 未知文件/目录：过期才清
        val oldUnknown = touch(File(root, "random.tmp").apply { writeText("x") }, stale)
        val freshUnknown = touch(File(root, "notes.txt").apply { writeText("x") }, fresh)
        val oldUnknownDir = touch(File(root, "old-dir").apply { mkdirs() }, stale)
        val freshUnknownDir = touch(File(root, "fresh-dir").apply { mkdirs() }, fresh)
        // 无扩展名的 .part 后缀但非任务数据？ownerTaskId 命中 -> 视为无主任务数据（清）
        val weird = touch(File(root, ".part").apply { writeText("x") }, fresh)

        val entries = DownloadTempCleanup.collectStale(
            root = root,
            ownedTaskIds = setOf("keep"),
            nowMs = now,
            staleMs = day,
            hlsStaleMs = 7 * day
        )
        val names = entries.map { it.name }.toSet()
        assertEquals(
            setOf(
                "gone.part", "gone.part.meta.json", "keep.part.meta.json.tmp", SaveTransaction.STAGING_DIR,
                "hls-orphan", "hls-expired", "random.tmp", "old-dir", ".part"
            ),
            names
        )
        assertFalse(names.contains("keep.part"))
        assertFalse(names.contains("keep.part.meta.json"))
        assertFalse(names.contains("hls-keep"))

        val removed = DownloadTempCleanup.delete(entries)
        assertEquals(entries.size, removed)
        assertTrue(ownedPart.exists())
        assertTrue(ownedMeta.exists())
        assertTrue(ownedHls.exists())
        assertFalse(orphanPart.exists())
        assertFalse(orphanMeta.exists())
        assertFalse(metaTmp.exists())
        assertFalse(staging.exists())
        assertFalse(orphanHls.exists())
        assertFalse(expiredOwnedHls.exists())
        assertFalse(oldUnknown.exists())
        assertTrue(freshUnknown.exists())
        assertFalse(oldUnknownDir.exists())
        assertTrue(freshUnknownDir.exists())
        assertFalse(weird.exists())
    }

    @Test
    fun ownedHlsStaleDirIsDeletedButOwnedPartAlwaysKept() {
        val root = tmp.newFolder("filemode_parts2")
        val old = now - 30 * day
        val part = touch(File(root, "keep.part").apply { writeText("x") }, old)
        val meta = touch(File(root, "keep.part.meta.json").apply { writeText("{}") }, old)
        val hls = touch(File(root, "hls-keep").apply { mkdirs() }, old)

        val entries = DownloadTempCleanup.collectStale(root, setOf("keep"), now)
        assertEquals(listOf("hls-keep"), entries.map { it.name })
        DownloadTempCleanup.delete(entries)
        assertTrue(part.exists())
        assertTrue(meta.exists())
        assertFalse(hls.exists())
    }

    @Test
    fun missingRootIsNoOp() {
        val missing = File(tmp.root, "not-exists")
        assertTrue(DownloadTempCleanup.collectStale(missing, emptySet(), now).isEmpty())
        assertEquals(0, DownloadTempCleanup.delete(emptyList()))
    }
}
