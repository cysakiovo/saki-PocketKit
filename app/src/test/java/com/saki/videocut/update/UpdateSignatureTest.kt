package com.saki.videocut.update

import com.saki.videocut.update.UpdateManager.SignatureVerdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 安装前签名校验 / 证书轮换的纯函数单测（不碰 PackageManager）。
 * 覆盖 2.1.3 过渡策略：候选当前签名者属于 {legacy, new}；当前签名者不同时，
 * 仅 API>=28 且候选 v3 lineage 含安装者当前证书、候选当前证书为 new 才放行。
 */
class UpdateSignatureTest {

    private val legacy = UpdateManager.LEGACY_DEBUG_CERT_SHA256
    private val release = UpdateManager.NEW_RELEASE_CERT_SHA256
    private val other = "1111111111111111111111111111111111111111111111111111111111111111"
    private val older = "2222222222222222222222222222222222222222222222222222222222222222"
    private val sdk27 = 27
    private val sdk28 = 28

    private fun state(vararg current: String): SignerState = SignerState(current.toList())

    private fun stateWithLineage(lineage: List<String>, vararg current: String): SignerState =
        SignerState(current.toList(), lineage)

    private fun verdict(
        installed: SignerState,
        candidate: SignerState,
        sdk: Int = sdk28,
        allowed: Set<String> = UpdateManager.ALLOWED_SIGNER_SHA256
    ): SignatureVerdict = UpdateManager.signatureVerdict(installed, candidate, sdk, allowed)

    // ---------- 当前签名者相同 / 缺失 / 大小写 ----------

    @Test
    fun sameLegacySignerIsMatch() {
        assertEquals(SignatureVerdict.MATCH, verdict(state(legacy), state(legacy)))
    }

    @Test
    fun sameNewSignerIsMatch() {
        assertEquals(SignatureVerdict.MATCH, verdict(state(release), state(release)))
    }

    @Test
    fun sameSignerOnApiBelow28IsStillMatch() {
        assertEquals(SignatureVerdict.MATCH, verdict(state(legacy), state(legacy), sdk = sdk27))
        assertEquals(SignatureVerdict.MATCH, verdict(state(release), state(release), sdk = sdk27))
    }

    @Test
    fun missingCurrentSignersAreUnknown() {
        assertEquals(
            SignatureVerdict.UNKNOWN,
            verdict(SignerState(emptyList()), state(legacy))
        )
        assertEquals(
            SignatureVerdict.UNKNOWN,
            verdict(state(legacy), SignerState(emptyList()))
        )
        assertEquals(
            SignatureVerdict.UNKNOWN,
            verdict(state(legacy), SignerState(emptyList(), lineage = listOf(legacy, release)))
        )
    }

    @Test
    fun caseOrderAndDuplicatesDoNotMatter() {
        assertEquals(
            SignatureVerdict.MATCH,
            verdict(
                state(legacy.uppercase(), release, legacy.uppercase()),
                state(release, legacy)
            )
        )
        assertEquals(
            SignatureVerdict.MATCH,
            verdict(state(legacy, legacy), state(legacy.uppercase()))
        )
    }

    // ---------- 候选签名者允许集合 ----------

    @Test
    fun unknownCandidateSignerIsMismatch() {
        assertEquals(SignatureVerdict.MISMATCH, verdict(state(legacy), state(other)))
        // 即使安装者与候选都是同一个未知证书，也不在候选允许集合内
        assertEquals(SignatureVerdict.MISMATCH, verdict(state(other), state(other)))
    }

    @Test
    fun defaultAllowlistHasLegacyAndNew() {
        assertTrue(UpdateManager.ALLOWED_SIGNER_SHA256.contains(legacy))
        assertTrue(UpdateManager.ALLOWED_SIGNER_SHA256.contains(release))
    }

    @Test
    fun tightenedAllowlistOnlyNewRejectsLegacy() {
        // 模拟 2.2.0 收紧：只允许 new 作为候选当前签名者
        val onlyNew = setOf(release)
        assertEquals(
            SignatureVerdict.MISMATCH,
            verdict(state(legacy), state(legacy), allowed = onlyNew)
        )
        assertEquals(
            SignatureVerdict.MATCH,
            verdict(state(release), state(release), allowed = onlyNew)
        )
        // 旧安装者 -> 新候选且 lineage 合法，收紧后仍可按轮换规则通过
        assertEquals(
            SignatureVerdict.MATCH,
            verdict(
                state(legacy),
                stateWithLineage(listOf(legacy, release), release),
                allowed = onlyNew
            )
        )
    }

    // ---------- 多签名者 ----------

    @Test
    fun multiSignerSameSetIsMatch() {
        assertEquals(
            SignatureVerdict.MATCH,
            verdict(state(legacy, release), state(release, legacy))
        )
    }

    @Test
    fun multiSignerChangesNeedReinstall() {
        assertEquals(
            SignatureVerdict.NEEDS_REINSTALL,
            verdict(state(legacy, release), state(legacy))
        )
        assertEquals(
            SignatureVerdict.NEEDS_REINSTALL,
            verdict(state(legacy), state(legacy, release))
        )
        assertEquals(
            SignatureVerdict.MISMATCH,
            verdict(state(legacy, release), state(legacy, other))
        )
    }

    // ---------- 旧 → 新 v3 轮换 ----------

    @Test
    fun installedRotationHistoryIsNotUsedAsCurrentSignerSet() {
        // 已安装应用的 SigningInfo 也可能带 history；当前签名者只看 current，history 不能参与集合比较。
        assertEquals(
            SignatureVerdict.MATCH,
            verdict(
                SignerState(listOf(legacy), lineage = listOf(older, legacy)),
                state(legacy),
                sdk = sdk28
            )
        )
    }

    @Test
    fun legacyToNewWithValidLineageOnApi28IsMatch() {
        assertEquals(
            SignatureVerdict.MATCH,
            verdict(
                state(legacy),
                stateWithLineage(listOf(legacy, release), release),
                sdk = sdk28
            )
        )
    }

    @Test
    fun legacyToNewWithValidLineageOnApi27IsRejected() {
        assertEquals(
            SignatureVerdict.NEEDS_REINSTALL,
            verdict(
                state(legacy),
                stateWithLineage(listOf(legacy, release), release),
                sdk = sdk27
            )
        )
    }

    @Test
    fun legacyToNewWithoutLineageIsRejected() {
        assertEquals(
            SignatureVerdict.NEEDS_REINSTALL,
            verdict(state(legacy), state(release), sdk = sdk28)
        )
    }

    @Test
    fun lineageWithoutInstalledCertIsRejected() {
        assertEquals(
            SignatureVerdict.NEEDS_REINSTALL,
            verdict(
                state(legacy),
                stateWithLineage(listOf(release), release),
                sdk = sdk28
            )
        )
        assertEquals(
            SignatureVerdict.NEEDS_REINSTALL,
            verdict(
                state(legacy),
                stateWithLineage(listOf(older, release), release),
                sdk = sdk28
            )
        )
        // 历史里只有旧证书、最后不是当前新证书
        assertEquals(
            SignatureVerdict.NEEDS_REINSTALL,
            verdict(
                state(legacy),
                stateWithLineage(listOf(legacy), release),
                sdk = sdk28
            )
        )
    }

    @Test
    fun lineageWithWrongOrderIsRejected() {
        assertEquals(
            SignatureVerdict.NEEDS_REINSTALL,
            verdict(
                state(legacy),
                stateWithLineage(listOf(release, legacy), release),
                sdk = sdk28
            )
        )
    }

    @Test
    fun longerLineageEndingWithNewIsAccepted() {
        assertEquals(
            SignatureVerdict.MATCH,
            verdict(
                state(legacy),
                stateWithLineage(listOf(older, legacy, release), release),
                sdk = sdk28
            )
        )
    }

    @Test
    fun lineageCaseInsensitive() {
        assertEquals(
            SignatureVerdict.MATCH,
            verdict(
                state(legacy.uppercase()),
                stateWithLineage(listOf(legacy.uppercase(), release.uppercase()), release.uppercase()),
                sdk = sdk28
            )
        )
    }

    @Test
    fun rotationFromAnyInstalledCertToNewIsAllowedWhenLineageProvesIt() {
        // 安装者不是 legacy/new 但候选新证书的 v3 历史确实包含它：允许（例如开发者自签旧包）
        assertEquals(
            SignatureVerdict.MATCH,
            verdict(
                state(other),
                stateWithLineage(listOf(other, release), release),
                sdk = sdk28
            )
        )
    }

    // ---------- 旧证书直接签 / 反向轮换 ----------

    @Test
    fun legacySignedCandidateOnLegacyInstallIsAllowedDuringTransition() {
        // 2.1.3 过渡期仍允许直接由旧 debug 证书签的候选包覆盖旧证书安装
        assertEquals(SignatureVerdict.MATCH, verdict(state(legacy), state(legacy), sdk = sdk27))
        assertEquals(SignatureVerdict.MATCH, verdict(state(legacy), state(legacy), sdk = sdk28))
    }

    @Test
    fun legacySignedCandidateOnNewInstallIsRejected() {
        // 已安装新证书后，不能再被旧证书直接签的包“降级覆盖”（即使带合法 history 也不行）
        assertEquals(
            SignatureVerdict.NEEDS_REINSTALL,
            verdict(
                state(release),
                stateWithLineage(listOf(legacy, release), legacy),
                sdk = sdk28
            )
        )
        assertEquals(
            SignatureVerdict.NEEDS_REINSTALL,
            verdict(
                state(release),
                stateWithLineage(listOf(legacy), legacy),
                sdk = sdk28
            )
        )
    }

    @Test
    fun newSignedCandidateOnNewInstallIsMatchWithoutLineage() {
        assertEquals(SignatureVerdict.MATCH, verdict(state(release), state(release), sdk = sdk28))
    }
}
