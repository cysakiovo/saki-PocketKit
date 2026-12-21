package com.saki.videocut

import com.saki.videocut.kernel.impl.extract.WebViewExtractor
import com.saki.videocut.kernel.impl.extract.WebViewSniffer
import com.saki.videocut.model.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * A1：SESSDATA 只能发给 B 站。
 * (a) 非 B 站解析器拿到的 token 恒为 null；(c) WebView 路径不再带 B 站登录凭据。
 */
class SessdataScopeTest {

    private val secret = "0123456789abcdef0123456789abcdef"

    // ---------- (a) 非 B 站平台一律 null ----------

    @Test
    fun nonBiliPlatformsNeverGetToken() {
        val nonBili = Platform.values().filter { it != Platform.BILI }
        assertTrue("至少应有一个非 B 站平台", nonBili.isNotEmpty())
        for (p in nonBili) {
            assertNull(p.id + " 不该拿到登录凭据", sessionTokenFor(p, secret))
            assertNull(sessionTokenFor(p, ""))
            assertNull(sessionTokenFor(p, "   "))
        }
    }

    @Test
    fun biliPlatformGetsTokenOnlyWhenPresent() {
        assertEquals(secret, sessionTokenFor(Platform.BILI, secret))
        assertNull(sessionTokenFor(Platform.BILI, ""))
        assertNull(sessionTokenFor(Platform.BILI, "   "))
    }

    // ---------- (c) WebView 路径不带凭据 ----------

    @Test
    fun webViewExtractorIsNotBiliPlatform() {
        assertEquals(Platform.GENERIC, WebViewExtractor.platform)
        assertNull(sessionTokenFor(WebViewExtractor.platform, secret))
    }

    @Test
    fun webViewExtractorKeepsNoTokenState() {
        val fields = WebViewExtractor::class.java.declaredFields.map { it.name }
        assertTrue("WebViewExtractor 不该再存 token 字段：$fields", fields.none { it.contains("token", ignoreCase = true) })
    }

    @Test
    fun webViewSnifferTakesNoCookieParameter() {
        val offenders = WebViewSniffer::class.java.declaredMethods
            .filter { it.name == "sniff" || it.name == "load" || it.name == "configure" }
            .filter { m -> m.parameterTypes.count { it == String::class.java } > 1 }
            .map { it.name }
        assertTrue("sniff / load / configure 不该再有 cookie 参数：$offenders", offenders.isEmpty())
    }

    @Test
    fun webViewSourcesCarryNoSessdata() {
        val rel = listOf(
            "com/saki/videocut/kernel/impl/extract/WebViewExtractor.kt",
            "com/saki/videocut/kernel/impl/extract/WebViewSniffer.kt"
        )
        val roots = listOf("kernel/src/main/java", "../kernel/src/main/java", "src/main/java", "app/src/main/java", "../app/src/main/java")
        val found = mutableListOf<File>()
        for (root in roots) {
            for (r in rel) {
                val f = File(root, r)
                if (f.isFile && found.none { it.name == f.name }) found += f
            }
        }
        assumeTrue("找不到源码目录，跳过源码文本检查", found.size == rel.size)
        for (f in found) {
            val text = f.readText()
            assertFalse(f.name + " 不该出现 SESSDATA", text.contains("SESSDATA"))
            assertFalse(f.name + " 不该出现 lastToken", text.contains("lastToken"))
        }
    }
}
