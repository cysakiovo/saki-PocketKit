package com.saki.videocut.filemode.download

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/**
 * 保存阶段（staging 可取消 / 提交不可中断）单测，用 fake SaveTarget 覆盖：
 * - staging 期间取消：中止 + 删 staging + 保留 .part + 不提交；
 * - 提交期间取消：提交不可中断，完成后通过 onCommitted 交出成品（调用方据此决定保留或撤回）；
 * - 提交失败：删 staging、保留 .part、异常上抛。
 */
class SaveTransactionTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeTarget(private val outDir: File) : SaveTarget {
        var commitCalls = 0
        var deleteCalls = 0
        var failCommit = false
        var commitStarted: CompletableDeferred<Unit>? = null
        var gate: CompletableDeferred<Unit>? = null

        override fun commit(staged: File, name: String, mimeType: String): SavedFile {
            commitCalls++
            commitStarted?.complete(Unit)
            gate?.let { g -> runBlocking { g.await() } }
            if (failCommit) throw IOException("commit failed")
            val out = File(outDir, name)
            staged.copyTo(out, overwrite = true)
            return SavedFile(out.name, out.length(), null, out.absolutePath)
        }

        override fun delete(saved: SavedFile) {
            deleteCalls++
            saved.path?.let { File(it).delete() }
        }
    }

    private fun part(dir: File, content: String): File =
        File(dir, "abc.part").apply { writeBytes(content.toByteArray()) }

    @Test
    fun successfulSaveCommitsPartContentAndCleansStaging() = runBlocking {
        val dir = tmp.newFolder("ok")
        val part = part(dir, "hello world")
        val staging = SaveTransaction.stagingFileFor(part)
        assertEquals("staging", staging.parentFile?.name)
        val target = FakeTarget(tmp.newFolder("ok-out"))

        val saved = SaveTransaction.save(part, "movie.mp4", "video/mp4", target, staging)

        assertEquals("movie.mp4", saved.displayName)
        assertEquals(11L, saved.sizeBytes)
        assertEquals("hello world", File(saved.path!!).readText())
        assertFalse("提交成功后应删除 staging", staging.exists())
        assertTrue("SaveTransaction 不负责删 .part（由调用方提交成功后清理）", part.exists())
        assertEquals(1, target.commitCalls)
        assertEquals(0, target.deleteCalls)
    }

    @Test
    fun stagingCancellationAbortsAndKeepsPart() = runBlocking {
        val dir = tmp.newFolder("stage-cancel")
        val part = part(dir, "hello")
        val staging = SaveTransaction.stagingFileFor(part)
        val target = FakeTarget(tmp.newFolder("stage-cancel-out"))
        val entered = CompletableDeferred<Unit>()
        var caught: Throwable? = null

        val job = launch(Dispatchers.IO) {
            try {
                SaveTransaction.save(
                    part = part,
                    name = "a.mp4",
                    mimeType = "video/mp4",
                    target = target,
                    staging = staging,
                    copier = { source, dest ->
                        dest.parentFile?.mkdirs()
                        dest.writeBytes(source.readBytes())
                        entered.complete(Unit)
                        awaitCancellation()
                    }
                )
            } catch (t: Throwable) {
                caught = t
                throw t
            }
        }
        withTimeout(5000) { entered.await() }
        job.cancelAndJoin()

        assertTrue("staging 期间被取消应中止并抛 CancellationException", caught is CancellationException)
        assertFalse("取消后不能留下 staging 文件", staging.exists())
        assertTrue("取消后 .part 必须保留", part.exists())
        assertEquals("hello", part.readText())
        assertEquals("staging 期间取消不能进入提交", 0, target.commitCalls)
        assertEquals(0, target.deleteCalls)
    }

    @Test
    fun cancellationDuringCommitStillFinishesCommitAndReportsSaved() = runBlocking {
        val dir = tmp.newFolder("commit-cancel")
        val part = part(dir, "payload")
        val staging = SaveTransaction.stagingFileFor(part)
        val target = FakeTarget(tmp.newFolder("commit-cancel-out")).apply {
            commitStarted = CompletableDeferred()
            gate = CompletableDeferred()
        }
        val committed = CompletableDeferred<SavedFile>()
        val job = launch(Dispatchers.IO) {
            try {
                SaveTransaction.save(
                    part = part,
                    name = "a.mp4",
                    mimeType = "video/mp4",
                    target = target,
                    staging = staging,
                    copier = { source, dest -> SaveTransaction.copyStaging(source, dest) },
                    onCommitted = { committed.complete(it) }
                )
            } catch (_: CancellationException) {
                // 取消可能在 NonCancellable 块的返回边界生效；成品是否落定以 onCommitted 为准
            }
        }

        withTimeout(5000) { target.commitStarted!!.await() }
        job.cancel() // 取消在提交期间到达
        target.gate!!.complete(Unit) // 放行提交
        val saved = withTimeout(5000) { committed.await() }
        job.join()

        assertEquals(1, target.commitCalls)
        assertTrue("提交期间取消不应中断已开始的提交", File(saved.path!!).exists())
        assertEquals("payload", File(saved.path!!).readText())
        assertFalse("提交完成后 staging 必须清理", staging.exists())
        assertTrue(".part 由调用方在提交完成后决定清理", part.exists())
    }

    @Test
    fun commitFailureDeletesStagingKeepsPartAndThrows() = runBlocking {
        val dir = tmp.newFolder("commit-fail")
        val part = part(dir, "data")
        val staging = SaveTransaction.stagingFileFor(part)
        val target = FakeTarget(tmp.newFolder("commit-fail-out")).apply { failCommit = true }

        var error: Throwable? = null
        try {
            SaveTransaction.save(part, "a.mp4", "video/mp4", target, staging)
        } catch (t: Throwable) {
            error = t
        }

        assertTrue(error is IOException)
        assertEquals("commit failed", error?.message)
        assertEquals(1, target.commitCalls)
        assertFalse("提交失败应删 staging", staging.exists())
        assertTrue("提交失败必须保留 .part 供重试/续传", part.exists())
        assertEquals("data", part.readText())
    }

    @Test
    fun deleteSavedRemovesPublishedArtifact() = runBlocking {
        val dir = tmp.newFolder("delete")
        val part = part(dir, "data")
        val outDir = tmp.newFolder("delete-out")
        val target = FakeTarget(outDir)
        val saved = SaveTransaction.save(part, "a.mp4", "video/mp4", target, SaveTransaction.stagingFileFor(part))
        val published = File(saved.path!!)
        assertTrue(published.exists())

        target.delete(saved)
        assertEquals(1, target.deleteCalls)
        assertFalse(published.exists())
    }

    @Test
    fun emptyPartIsRejectedBeforeAnyStageOrCommit() = runBlocking {
        val dir = tmp.newFolder("empty")
        val part = File(dir, "empty.part").apply { writeBytes(ByteArray(0)) }
        val target = FakeTarget(tmp.newFolder("empty-out"))
        var error: Throwable? = null
        try {
            SaveTransaction.save(part, "a.mp4", "video/mp4", target, SaveTransaction.stagingFileFor(part))
        } catch (t: Throwable) {
            error = t
        }
        assertTrue(error is IOException)
        assertNotNull(error)
        assertEquals(0, target.commitCalls)
        assertFalse(SaveTransaction.stagingFileFor(part).exists())
    }
}
