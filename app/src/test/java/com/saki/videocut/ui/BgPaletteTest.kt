package com.saki.videocut.ui

import androidx.compose.ui.graphics.Color
import com.saki.videocut.Appearance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BgPaletteTest {

    private fun argb(r: Int, g: Int, b: Int, a: Int = 255): Int =
        (a shl 24) or (r shl 16) or (g shl 8) or b

    private fun fill(n: Int, c: Int): IntArray = IntArray(n) { c }

    @Test
    fun hsv_roundtrip_keeps_hue() {
        val hsv = rgbToHsv(0.98f, 0.45f, 0.60f)
        assertTrue(hsv.h > 335f && hsv.h < 350f)
        assertTrue(hsv.s > 0.5f)
        val c = Color.hsv(hsv.h, hsv.s, hsv.v)
        assertEquals(0.98f, c.red, 0.02f)
        assertEquals(0.60f, c.blue, 0.02f)
    }

    @Test
    fun empty_pixels_gives_unready_palette() {
        val p = BackgroundAnalyzer.analyzePixels(IntArray(0), 0f)
        assertTrue(!p.ready)
    }

    @Test
    fun fully_transparent_pixels_gives_unready_palette() {
        val p = BackgroundAnalyzer.analyzePixels(fill(16, argb(10, 20, 30, 0)), 0f)
        assertTrue(!p.ready)
    }

    @Test
    fun solid_pink_is_dominant_with_high_saturation() {
        val p = BackgroundAnalyzer.analyzePixels(fill(64, argb(251, 114, 153)), 0f)
        assertTrue(p.ready)
        assertEquals(251 / 255f, p.dominant.red, 0.01f)
        assertEquals(114 / 255f, p.dominant.green, 0.01f)
        assertTrue(p.saturation > 0.4f)
        assertTrue(!p.dark)
    }

    @Test
    fun dominant_follows_area_share() {
        val px = IntArray(100) { i -> if (i < 70) argb(20, 90, 220) else argb(230, 30, 40) }
        val p = BackgroundAnalyzer.analyzePixels(px, 0f)
        assertTrue(p.dominant.blue > p.dominant.red)
    }

    @Test
    fun gray_image_has_zero_saturation() {
        val p = BackgroundAnalyzer.analyzePixels(fill(32, argb(120, 120, 120)), 0f)
        assertTrue(p.ready)
        assertEquals(0f, p.saturation, 0.001f)
    }

    @Test
    fun dim_lowers_luminance_and_flips_dark() {
        val px = fill(32, argb(255, 255, 255))
        val plain = BackgroundAnalyzer.analyzePixels(px, 0f)
        val dimmed = BackgroundAnalyzer.analyzePixels(px, 0.6f)
        assertTrue(!plain.dark)
        assertTrue(dimmed.dark)
        assertEquals(0.4f, dimmed.luminance, 0.01f)
    }

    @Test
    fun background_luminance_of_plain_modes() {
        assertEquals(0.94f, backgroundLuminance(Appearance(), BgPalette()), 0.001f)
        assertEquals(0.06f, backgroundLuminance(Appearance(dark = true), BgPalette()), 0.001f)
    }

    @Test
    fun hint_follows_image_dominant_color() {
        val a = Appearance(bgMode = 2, imageUri = "x", dim = 0f, accentIndex = 0)
        val palette = BackgroundAnalyzer.analyzePixels(fill(64, argb(20, 90, 220)), 0f)
        val hint = hintColorOf(a, palette)
        assertTrue(hint.blue > hint.red)
        assertNotEquals(accentColorOf(a), hint)
    }

    @Test
    fun gray_image_falls_back_to_accent() {
        val a = Appearance(bgMode = 2, imageUri = "x", dim = 0f, accentIndex = 0)
        val palette = BackgroundAnalyzer.analyzePixels(fill(64, argb(250, 250, 250)), 0f)
        assertEquals(accentColorOf(a), hintColorOf(a, palette))
    }

    @Test
    fun lock_accent_ignores_background() {
        val a = Appearance(bgMode = 2, imageUri = "x", dim = 0f, accentIndex = 0, hintLockAccent = true)
        val palette = BackgroundAnalyzer.analyzePixels(fill(64, argb(20, 90, 220)), 0f)
        assertEquals(accentColorOf(a), hintColorOf(a, palette))
    }

    @Test
    fun contrast_gap_is_enforced() {
        val base = Color(0xFF808080)
        val onLight = ensureContrast(base, 0.94f)
        val onDark = ensureContrast(base, 0.06f)
        assertTrue(luminanceOf(onLight) < 0.66f)
        assertTrue(luminanceOf(onDark) > 0.34f)
    }

    @Test
    fun bar_color_follows_background_darkness() {
        val light = Appearance(bgMode = 2, imageUri = "x", dim = 0f)
        val dark = Appearance(bgMode = 2, imageUri = "x", dim = 0.7f)
        val p = BackgroundAnalyzer.analyzePixels(fill(64, argb(255, 255, 255)), 0f)
        assertTrue(luminanceOf(barColorOf(light, p)) > 0.9f)
        assertTrue(luminanceOf(barColorOf(dark, p)) < 0.1f)
        assertTrue(luminanceOf(onBarColorOf(dark, p)) > 0.9f)
    }
}
