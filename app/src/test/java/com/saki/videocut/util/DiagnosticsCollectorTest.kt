package com.saki.videocut.util

import com.saki.videocut.enhance.EnhanceTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * [DiagnosticsCollector] 的纯 JVM 单测：平台读取全部走假实现，不碰任何 Android 类。
 */
class DiagnosticsCollectorTest {

    @Test
    fun sectionsAppearInFixedOrder() {
        val text = collect()
        assertTrue(text.startsWith(DiagnosticsCollector.HEADER))
        var last = text.indexOf(DiagnosticsCollector.HEADER)
        for (title in allSections()) {
            val at = text.indexOf(title)
            assertTrue("缺少段落 " + title, at >= 0)
            assertTrue("段落顺序不对：" + title, at > last)
            last = at
        }
    }

    @Test
    fun sectionsCarryCollectedValues() {
        val text = collect(
            input = DiagnosticsInput(
                appVersion = "1.3.0 (130)",
                generatedAt = "2026-12-07 08:00:00",
                userThreadChoice = 6,
                errors = listOf(
                    ErrorRecord(
                        source = "解析",
                        title = "解析失败",
                        reason = "JSON 格式不对",
                        detail = "line 3",
                        advice = "重新登录"
                    )
                )
            )
        )
        assertTrue(text.contains("App version: 1.3.0 (130)"))
        assertTrue(text.contains("Generated at: 2026-12-07 08:00:00"))
        assertTrue(text.contains("Xiaomi M2102K1C"))
        assertTrue(text.contains("Android 12 (SDK 31)"))
        assertTrue(text.contains("arm64-v8a, armeabi-v7a"))
        assertTrue(text.contains("Enhance threads: 4 ("))
        assertTrue(text.contains("User choice: manual 6"))
        assertTrue(text.contains("Detected logical cores: 8"))
        assertTrue(text.contains("Model version: 1"))
        assertTrue(text.contains("Install state: installed"))
        assertTrue(text.contains("Install stamp: v1|flownet.bin=1234"))
        assertTrue(text.contains("rife-v4.6/flownet.param: 1024 bytes"))
        assertTrue(text.contains("rife-v4.6/flownet.bin: missing"))
        assertTrue(text.contains("[解析] 解析失败"))
        assertTrue(text.contains("Reason: JSON 格式不对"))
        assertTrue(text.contains("Detail: line 3"))
        assertTrue(text.contains("Advice: 重新登录"))
        assertTrue(text.contains("log-a"))
        assertTrue(text.contains("log-b"))
    }

    @Test
    fun logcatKeepsOnlyMostRecent200Lines() {
        val fake = FakeLogcat((1..500).map { "line-" + it })
        val text = collect(logcat = fake)
        assertEquals(DiagnosticsCollector.MAX_LOGCAT_LINES, fake.requestedMaxLines)
        val body = logcatBody(text)
        assertEquals(200, body.size)
        assertEquals("line-301", body.first())
        assertEquals("line-500", body.last())
        assertFalse(body.contains("line-300"))
    }

    @Test
    fun shortLogcatIsKeptAsIs() {
        val text = collect(logcat = FakeLogcat(listOf("only-1", "only-2")))
        assertEquals(listOf("only-1", "only-2"), logcatBody(text))
    }

    @Test
    fun blankTailLinesAreDropped() {
        val text = collect(logcat = FakeLogcat(listOf("a", "b", "", "   ")))
        assertEquals(listOf("a", "b"), logcatBody(text))
    }

    @Test
    fun carriageReturnsAreTrimmed() {
        val text = collect(logcat = FakeLogcat(listOf("a\r", "b\r")))
        assertEquals(listOf("a", "b"), logcatBody(text))
    }

    @Test
    fun emptyLogcatWritesPlaceholder() {
        val text = collect(logcat = FakeLogcat(emptyList()))
        assertTrue(text.contains("(no log lines)"))
    }

    @Test
    fun logcatFailureIsWrittenAsPlaceholder() {
        val text = collect(logcat = ThrowingLogcat(IOException("读取超时（5 秒）")))
        assertTrue(text.contains("logcat read failed: 读取超时（5 秒）"))
        assertFalse(text.contains("(no log lines)"))
        // 读取失败不影响其它段落
        for (title in allSections()) {
            assertTrue("缺少段落 " + title, text.contains(title))
        }
    }

    @Test
    fun logcatFailureWithoutMessageFallsBackToExceptionName() {
        val text = collect(logcat = ThrowingLogcat(RuntimeException()))
        assertTrue(text.contains("logcat read failed: RuntimeException"))
    }

    @Test
    fun unknownValuesFallBackToPlaceholders() {
        val text = collect(
            device = FakeDevice(vendor = "", name = "", release = "", sdk = -1, abiList = emptyList()),
            runtime = FakeRuntime(cores = 0, threads = 0),
            models = FakeModels(installedFlag = false, stamp = null, modelFiles = emptyList()),
            logcat = FakeLogcat(emptyList())
        )
        assertTrue(text.contains("unknown unknown"))
        assertTrue(text.contains("Android unknown (SDK unknown)"))
        assertTrue(text.contains("[ABI]\nunknown"))
        assertTrue(text.contains("Enhance threads: unknown (native library not loaded or query failed)"))
        assertTrue(text.contains("Detected logical cores: unknown"))
        assertTrue(text.contains("Install state: not installed"))
        assertTrue(text.contains("Install stamp: none"))
        assertTrue(text.contains("Model files: none (not installed yet)"))
        assertTrue(text.contains("[Latest error]\nnone"))
    }

    @Test
    fun autoThreadChoiceIsLabeled() {
        val text = collect(input = DiagnosticsInput(userThreadChoice = EnhanceTuning.THREADS_AUTO))
        assertTrue(text.contains("User choice: auto ("))
    }

    @Test
    fun nativeLastErrorIsAppendedToErrors() {
        val text = collect(runtime = FakeRuntime(error = "loadModel 返回 false"))
        assertTrue(text.contains("[native] loadModel 返回 false"))
    }

    @Test
    fun throwingPlatformSourcesDoNotCrash() {
        val text = collect(
            device = ThrowingDevice(),
            runtime = ThrowingRuntime(),
            models = ThrowingModels(),
            logcat = FakeLogcat(listOf("still-here"))
        )
        assertTrue(text.contains("unknown unknown"))
        assertTrue(text.contains("Install state: not installed"))
        assertTrue(text.contains("Model files: none (not installed yet)"))
        assertTrue(text.contains("still-here"))
    }

    private fun allSections(): List<String> = listOf(
        DiagnosticsCollector.SECTION_DEVICE,
        DiagnosticsCollector.SECTION_ABIS,
        DiagnosticsCollector.SECTION_THREADS,
        DiagnosticsCollector.SECTION_MODELS,
        DiagnosticsCollector.SECTION_ERRORS,
        DiagnosticsCollector.SECTION_LOGCAT
    )

    private fun logcatBody(text: String): List<String> {
        val at = text.indexOf(DiagnosticsCollector.SECTION_LOGCAT)
        assertTrue(at >= 0)
        return text.substring(at + DiagnosticsCollector.SECTION_LOGCAT.length)
            .split('\n')
            .filter { it.isNotEmpty() }
    }

    private fun collect(
        input: DiagnosticsInput = DiagnosticsInput(),
        device: DeviceInfoSource = FakeDevice(),
        runtime: EnhanceRuntimeSource = FakeRuntime(),
        models: ModelInfoSource = FakeModels(),
        logcat: LogcatSource = FakeLogcat(listOf("log-a", "log-b"))
    ): String = DiagnosticsCollector(device, runtime, models, logcat).collect(input)

    private class FakeDevice(
        private val vendor: String = "Xiaomi",
        private val name: String = "M2102K1C",
        private val release: String = "12",
        private val sdk: Int = 31,
        private val abiList: List<String> = listOf("arm64-v8a", "armeabi-v7a")
    ) : DeviceInfoSource {
        override fun manufacturer(): String = vendor
        override fun model(): String = name
        override fun androidRelease(): String = release
        override fun sdkInt(): Int = sdk
        override fun abis(): List<String> = abiList
    }

    private class FakeRuntime(
        private val cores: Int = 8,
        private val threads: Int = 4,
        private val error: String? = null
    ) : EnhanceRuntimeSource {
        override fun detectedCores(): Int = cores
        override fun effectiveThreads(): Int = threads
        override fun lastError(): String? = error
    }

    private class FakeModels(
        private val version: Int = 1,
        private val installedFlag: Boolean = true,
        private val stamp: String? = "v1|flownet.bin=1234",
        private val modelFiles: List<ModelFile> = listOf(
            ModelFile("rife-v4.6/flownet.param", 1024L),
            ModelFile("rife-v4.6/flownet.bin", -1L)
        )
    ) : ModelInfoSource {
        override fun modelVersion(): Int = version
        override fun installed(): Boolean = installedFlag
        override fun installedStamp(): String? = stamp
        override fun files(): List<ModelFile> = modelFiles
    }

    private class FakeLogcat(private val lines: List<String>) : LogcatSource {
        var requestedMaxLines: Int = -1
        override fun readRecentLines(maxLines: Int): List<String> {
            requestedMaxLines = maxLines
            return lines
        }
    }

    private class ThrowingLogcat(private val error: Throwable) : LogcatSource {
        override fun readRecentLines(maxLines: Int): List<String> = throw error
    }

    private class ThrowingDevice : DeviceInfoSource {
        override fun manufacturer(): String = throw IllegalStateException("boom")
        override fun model(): String = throw IllegalStateException("boom")
        override fun androidRelease(): String = throw IllegalStateException("boom")
        override fun sdkInt(): Int = throw IllegalStateException("boom")
        override fun abis(): List<String> = throw IllegalStateException("boom")
    }

    private class ThrowingRuntime : EnhanceRuntimeSource {
        override fun detectedCores(): Int = throw IllegalStateException("boom")
        override fun effectiveThreads(): Int = throw IllegalStateException("boom")
        override fun lastError(): String? = throw IllegalStateException("boom")
    }

    private class ThrowingModels : ModelInfoSource {
        override fun modelVersion(): Int = throw IllegalStateException("boom")
        override fun installed(): Boolean = throw IllegalStateException("boom")
        override fun installedStamp(): String? = throw IllegalStateException("boom")
        override fun files(): List<ModelFile> = throw IllegalStateException("boom")
    }
}
