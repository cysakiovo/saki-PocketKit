package com.saki.videocut.update

import com.saki.videocut.update.UpdateManager.SignatureVerdict
import org.junit.Assert.assertEquals
import org.junit.Test

/** 安装前签名一致性自检的纯函数单测（不需要真 APK / 真 PackageManager） */
class UpdateSignatureTest {

    @Test
    fun sameDigestIsAllowed() {
        assertEquals(
            SignatureVerdict.MATCH,
            UpdateManager.signatureVerdict(listOf("aa:bb:cc"), listOf("aa:bb:cc"))
        )
    }

    @Test
    fun differentDigestIsRejected() {
        assertEquals(
            SignatureVerdict.MISMATCH,
            UpdateManager.signatureVerdict(listOf("aa:bb:cc"), listOf("dd:ee:ff"))
        )
    }

    @Test
    fun missingSignatureOnEitherSideIsUnknown() {
        assertEquals(
            SignatureVerdict.UNKNOWN,
            UpdateManager.signatureVerdict(emptyList(), listOf("aa:bb:cc"))
        )
        assertEquals(
            SignatureVerdict.UNKNOWN,
            UpdateManager.signatureVerdict(listOf("aa:bb:cc"), emptyList())
        )
        assertEquals(
            SignatureVerdict.UNKNOWN,
            UpdateManager.signatureVerdict(emptyList(), emptyList())
        )
    }

    @Test
    fun caseAndOrderDoNotMatter() {
        assertEquals(
            SignatureVerdict.MATCH,
            UpdateManager.signatureVerdict(listOf("AA:BB", "cc:dd"), listOf("CC:DD", "aa:bb"))
        )
    }

    @Test
    fun duplicatesAreIgnored() {
        assertEquals(
            SignatureVerdict.MATCH,
            UpdateManager.signatureVerdict(listOf("aa", "aa", "bb"), listOf("bb", "aa"))
        )
    }

    @Test
    fun differentMultiSignerSetIsRejected() {
        assertEquals(
            SignatureVerdict.MISMATCH,
            UpdateManager.signatureVerdict(listOf("aa", "bb"), listOf("aa", "cc"))
        )
    }
}
