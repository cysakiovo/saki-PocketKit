// H3
package com.saki.videocut.photo.batch

import com.saki.videocut.photo.core.ImgSize
import com.saki.videocut.photoeditor.ops.OutputFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** BatchEngine 纯逻辑单测：不碰 Android 框架，可直接在 JVM 上跑。 */
class BatchEngineTest {

    // ---------- validate ----------

    @Test
    fun validate_noSelection() {
        assertEquals(BatchIssue.NoSelection, BatchEngine.validate(BatchParams(), 0))
    }

    @Test
    fun validate_compressAlwaysOk() {
        assertNull(BatchEngine.validate(BatchParams(op = BatchOpKind.Compress), 3))
    }

    @Test
    fun validate_watermarkNeedsText() {
        val blank = BatchParams(op = BatchOpKind.Watermark, watermarkText = "   ")
        assertEquals(BatchIssue.MissingWatermarkText, BatchEngine.validate(blank, 2))
        val filled = BatchParams(op = BatchOpKind.Watermark, watermarkText = "hello")
        assertNull(BatchEngine.validate(filled, 2))
    }

    @Test
    fun validate_stickerNeedsUri() {
        val blank = BatchParams(op = BatchOpKind.Sticker, stickerUri = "")
        assertEquals(BatchIssue.MissingSticker, BatchEngine.validate(blank, 2))
        val filled = BatchParams(op = BatchOpKind.Sticker, stickerUri = "content://s/1")
        assertNull(BatchEngine.validate(filled, 2))
    }

    @Test
    fun validate_renameNeedsPattern() {
        val blank = BatchParams(op = BatchOpKind.Rename, renamePattern = " ")
        assertEquals(BatchIssue.EmptyPattern, BatchEngine.validate(blank, 2))
        val filled = BatchParams(op = BatchOpKind.Rename, renamePattern = "{name}")
        assertNull(BatchEngine.validate(filled, 2))
    }

    @Test
    fun validate_ignoresFieldsOfOtherOps() {
        // 压缩不需要水印文字，即使文本为空也不能报 MissingWatermarkText
        assertNull(BatchEngine.validate(BatchParams(op = BatchOpKind.Compress, watermarkText = ""), 1))
        assertEquals(BatchIssue.NoSelection, BatchEngine.validate(BatchParams(), -5))
    }

    // ---------- stripExtension / extensionOf ----------

    @Test
    fun stripExtension_cases() {
        assertEquals("photo", BatchEngine.stripExtension("photo.jpg"))
        assertEquals("a.tar", BatchEngine.stripExtension("a.tar.gz"))
        assertEquals("photo", BatchEngine.stripExtension("photo"))
        assertEquals(".hidden", BatchEngine.stripExtension(".hidden"))
        assertEquals("", BatchEngine.stripExtension(""))
    }

    @Test
    fun extensionOf_cases() {
        assertEquals("jpg", BatchEngine.extensionOf("photo.JPG"))
        assertEquals("", BatchEngine.extensionOf("photo"))
        assertEquals("", BatchEngine.extensionOf("photo."))
        assertEquals("", BatchEngine.extensionOf(".hidden"))
    }

    // ---------- outputName ----------

    @Test
    fun outputName_appendsBatchSuffix() {
        assertEquals("IMG_0001_batch.png", BatchEngine.outputName("IMG_0001.jpg", "png"))
    }

    @Test
    fun outputName_withoutExtension() {
        assertEquals("photo_batch.jpg", BatchEngine.outputName("photo", "jpg"))
    }

    @Test
    fun outputName_emptyExtensionKeepsStemOnly() {
        assertEquals("photo_batch", BatchEngine.outputName("photo.png", ""))
    }

    @Test
    fun outputName_sanitizesIllegalChars() {
        assertEquals("a_b_batch.jpg", BatchEngine.outputName("a:b.jpg", "jpg"))
    }

    @Test
    fun outputName_truncatesToLimit() {
        val longName = "n".repeat(200) + ".jpg"
        val result = BatchEngine.outputName(longName, "png")
        assertTrue(result.length <= BatchEngine.MAX_NAME_LENGTH)
        assertTrue(result.endsWith(".png"))
    }

    // ---------- reserve ----------

    @Test
    fun reserve_dedupesWithUnderscoreSuffix() {
        val out = BatchEngine.reserve(listOf("a.jpg", "a.jpg", "a.jpg"), emptyList())
        assertEquals(listOf("a.jpg", "a_1.jpg", "a_2.jpg"), out)
    }

    @Test
    fun reserve_respectsDiskNames() {
        val out = BatchEngine.reserve(listOf("a.jpg"), listOf("a.jpg", "A_1.JPG"))
        assertEquals(listOf("a_2.jpg"), out)
    }

    @Test
    fun reserve_caseInsensitiveAgainstDisk() {
        val out = BatchEngine.reserve(listOf("Photo.JPG"), listOf("photo.jpg"))
        assertEquals(listOf("Photo_1.JPG"), out)
    }

    @Test
    fun reserve_keepsOrderAndPassesUnique() {
        val out = BatchEngine.reserve(listOf("b.jpg", "a.jpg", "c.png"), emptyList())
        assertEquals(listOf("b.jpg", "a.jpg", "c.png"), out)
    }

    @Test
    fun reserve_worksWithoutExtension() {
        val out = BatchEngine.reserve(listOf("raw", "raw"), emptyList())
        assertEquals(listOf("raw", "raw_1"), out)
    }

    // ---------- aspectPlan ----------

    @Test
    fun aspectPlan_empty() {
        val plan = BatchEngine.aspectPlan(emptyList())
        assertFalse(plan.mixed)
        assertEquals(-1, plan.baseIndex)
        assertTrue(plan.similarIndices.isEmpty())
    }

    @Test
    fun aspectPlan_uniformIsNotMixed() {
        val plan = BatchEngine.aspectPlan(listOf(ImgSize(1000, 1000), ImgSize(1200, 1200)))
        assertFalse(plan.mixed)
        assertEquals(listOf(0, 1), plan.similarIndices)
        assertTrue(plan.outlierIndices.isEmpty())
        assertEquals(0, plan.baseIndex)
    }

    @Test
    fun aspectPlan_detectsOutlier() {
        val plan = BatchEngine.aspectPlan(listOf(ImgSize(1000, 1000), ImgSize(1200, 1200), ImgSize(1000, 2000)))
        assertTrue(plan.mixed)
        assertEquals(listOf(0, 1), plan.similarIndices)
        assertEquals(listOf(2), plan.outlierIndices)
        assertEquals(0, plan.baseIndex)
    }

    @Test
    fun aspectPlan_toleranceBoundary() {
        // 宽高比按 w/h 算：1.02 与 1.0 的相对差正好 0.02，按容差算同类
        val near = BatchEngine.aspectPlan(listOf(ImgSize(1000, 1000), ImgSize(1020, 1000)))
        assertFalse(near.mixed)
        // 1.03 超出 0.02
        val far = BatchEngine.aspectPlan(listOf(ImgSize(1000, 1000), ImgSize(1030, 1000)))
        assertTrue(far.mixed)
    }

    @Test
    fun aspectPlan_skipsInvalidSizes() {
        val plan = BatchEngine.aspectPlan(listOf(ImgSize(1000, 1000), ImgSize(0, 0), ImgSize(1000, 1000)))
        assertFalse(plan.mixed)
        assertEquals(listOf(0, 2), plan.similarIndices)
    }

    @Test
    fun aspectPlan_allInvalid() {
        val plan = BatchEngine.aspectPlan(listOf(ImgSize(0, 0), ImgSize(0, 0)))
        assertFalse(plan.mixed)
        assertEquals(listOf(0, 1), plan.similarIndices)
        assertEquals(0, plan.baseIndex)
    }

    // ---------- rotationDegrees ----------

    @Test
    fun rotationDegrees_mapsExif() {
        assertEquals(0, BatchEngine.rotationDegrees(0))
        assertEquals(0, BatchEngine.rotationDegrees(1))
        assertEquals(180, BatchEngine.rotationDegrees(3))
        assertEquals(90, BatchEngine.rotationDegrees(6))
        assertEquals(270, BatchEngine.rotationDegrees(8))
        assertEquals(0, BatchEngine.rotationDegrees(99))
    }

    // ---------- targetSize ----------

    @Test
    fun targetSize_scalesLongEdge() {
        val out = BatchEngine.targetSize(ImgSize(4000, 3000), 1920)
        assertEquals(1920, out.width)
        assertEquals(1440, out.height)
    }

    @Test
    fun targetSize_portrait() {
        val out = BatchEngine.targetSize(ImgSize(3000, 4000), 1920)
        assertEquals(1440, out.width)
        assertEquals(1920, out.height)
    }

    @Test
    fun targetSize_keepsSmallOrDisabled() {
        assertEquals(ImgSize(1000, 800), BatchEngine.targetSize(ImgSize(1000, 800), 1920))
        assertEquals(ImgSize(4000, 3000), BatchEngine.targetSize(ImgSize(4000, 3000), 0))
        assertEquals(ImgSize(0, 0), BatchEngine.targetSize(ImgSize(0, 0), 1920))
    }

    // ---------- formatFor / compressFormat ----------

    @Test
    fun compressFormat_byExtension() {
        assertEquals(OutputFormat.PNG, BatchEngine.compressFormat("png"))
        assertEquals(OutputFormat.WEBP, BatchEngine.compressFormat("WEBP"))
        assertEquals(OutputFormat.JPEG, BatchEngine.compressFormat("heic"))
        assertEquals(OutputFormat.JPEG, BatchEngine.compressFormat(""))
    }

    @Test
    fun formatFor_convertUsesChosenFormat() {
        val params = BatchParams(op = BatchOpKind.Convert, format = OutputFormat.PNG)
        assertEquals(OutputFormat.PNG, BatchEngine.formatFor(BatchOpKind.Convert, params, "a.jpg"))
    }

    @Test
    fun formatFor_othersFollowSourceExtension() {
        assertEquals(OutputFormat.WEBP, BatchEngine.formatFor(BatchOpKind.Compress, BatchParams(), "a.webp"))
        assertEquals(OutputFormat.JPEG, BatchEngine.formatFor(BatchOpKind.Resize, BatchParams(), "a.heic"))
    }

    // ---------- renamedName ----------

    @Test
    fun renamedName_padsSequence() {
        assertEquals("photo_001.jpg", BatchEngine.renamedName("photo.jpg", 0, 1, "{name}_{n:3}", "2026-12-09"))
    }

    @Test
    fun renamedName_usesDateAndIndex() {
        assertEquals("2026-12-09_2.jpg", BatchEngine.renamedName("photo.jpg", 1, 1, "{date}_{n}.{ext}", "2026-12-09"))
    }

    @Test
    fun renamedName_blankPatternFallsBackToBatchSuffix() {
        assertEquals("photo_batch.jpg", BatchEngine.renamedName("photo.jpg", 0, 1, "  ", "2026-12-09"))
    }

    @Test
    fun renamedName_neverKeepsOriginalName() {
        // 模板生成的名字与原图一致时必须退回 _batch，避免覆盖原文件
        assertEquals("photo_batch.jpg", BatchEngine.renamedName("photo.jpg", 0, 1, "{name}.{ext}", "2026-12-09"))
    }

    // ---------- failureReport / progress ----------

    @Test
    fun failureReport_oneLinePerFailure() {
        val failures = listOf(
            BatchFailure(0, "a.jpg", "boom"),
            BatchFailure(2, "b.jpg", "line1\nline2\tx"),
        )
        assertEquals("1\ta.jpg\tboom\n3\tb.jpg\tline1 line2 x\n", BatchEngine.failureReport(failures))
    }

    @Test
    fun failureReport_empty() {
        assertEquals("", BatchEngine.failureReport(emptyList()))
    }

    @Test
    fun progress_clamped() {
        assertEquals(0f, BatchEngine.progress(0, 0), 0.0001f)
        assertEquals(0.5f, BatchEngine.progress(5, 10), 0.0001f)
        assertEquals(1f, BatchEngine.progress(20, 10), 0.0001f)
        assertEquals(0f, BatchEngine.progress(-1, 10), 0.0001f)
    }

    // ---------- BatchOpKind / BatchParams ----------

    @Test
    fun fromName_roundTripAndFallback() {
        assertEquals(BatchOpKind.Watermark, BatchOpKind.fromName("Watermark"))
        assertEquals(BatchOpKind.Compress, BatchOpKind.fromName(null))
        assertEquals(BatchOpKind.Compress, BatchOpKind.fromName("bogus"))
        assertEquals(7, BatchOpKind.entries.size)
    }

    @Test
    fun opFlags() {
        assertTrue(BatchOpKind.Watermark.isOverlay)
        assertTrue(BatchOpKind.Sticker.isOverlay)
        assertFalse(BatchOpKind.Compress.isOverlay)
        assertFalse(BatchOpKind.Rename.reencodes)
        assertTrue(BatchOpKind.StripExif.reencodes)
    }

    @Test
    fun params_safeValuesAreClamped() {
        assertEquals(1, BatchParams(quality = 0).qualitySafe)
        assertEquals(100, BatchParams(quality = 150).qualitySafe)
        assertEquals(0.05f, BatchParams(overlayWidthRatio = 0f).widthRatioSafe, 0.0001f)
        assertEquals(1f, BatchParams(overlayWidthRatio = 2f).widthRatioSafe, 0.0001f)
        assertEquals(0f, BatchParams(overlayOpacity = -1f).opacitySafe, 0.0001f)
        assertEquals(1f, BatchParams(overlayOpacity = 3f).opacitySafe, 0.0001f)
    }
}
