package com.saki.videocut.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val KEY_PLAIN = "sessdata"
private const val KEY_ENC = "sessdata_enc"

/** 内存版 SharedPreferences：单元测试里代替真 Context 的两个 prefs 文件 */
private class FakePrefs(seed: Map<String, Any> = emptyMap()) : PrefsLike {

    val values = LinkedHashMap<String, Any>(seed)

    override fun getString(key: String, def: String?): String? = values[key] as? String ?: def

    override fun getBoolean(key: String, def: Boolean): Boolean = values[key] as? Boolean ?: def

    override fun getLong(key: String, def: Long): Long = values[key] as? Long ?: def

    override fun contains(key: String): Boolean = values.containsKey(key)

    override fun edit(): PrefsEditorLike = FakeEditor(this)
}

private class FakeEditor(private val prefs: FakePrefs) : PrefsEditorLike {

    private val pending = LinkedHashMap<String, Any>()
    private val removals = LinkedHashSet<String>()

    override fun putString(key: String, value: String): PrefsEditorLike {
        pending[key] = value
        removals.remove(key)
        return this
    }

    override fun putLong(key: String, value: Long): PrefsEditorLike {
        pending[key] = value
        removals.remove(key)
        return this
    }

    override fun putBoolean(key: String, value: Boolean): PrefsEditorLike {
        pending[key] = value
        removals.remove(key)
        return this
    }

    override fun remove(key: String): PrefsEditorLike {
        pending.remove(key)
        removals.add(key)
        return this
    }

    override fun apply() = flush()

    override fun commit(): Boolean {
        flush()
        return true
    }

    private fun flush() {
        for (key in removals) prefs.values.remove(key)
        prefs.values.putAll(pending)
        pending.clear()
        removals.clear()
    }
}

/** 假实现：密文是自增令牌，绝不含原文；解不开的令牌返回 null，模拟 Keystore 不可用 / 密文损坏 */
private class FakeCipher : SecretCipher {

    var failEncrypt = false
    var failDecrypt = false

    private val sealedToPlain = HashMap<String, String>()
    private var counter = 0

    override fun encrypt(plain: String): String? {
        if (failEncrypt) return null
        val token = "v1:fake:" + counter
        counter += 1
        sealedToPlain[token] = plain
        return token
    }

    override fun decrypt(stored: String): String? {
        if (failDecrypt) return null
        return sealedToPlain[stored]
    }
}

private fun assertNoPlaintext(prefs: FakePrefs, plain: String) {
    assertFalse(prefs.values.containsKey(KEY_PLAIN))
    val leaked = prefs.values.values.any { v -> (v as? String)?.contains(plain) == true }
    assertFalse("明文残留在 " + prefs.values, leaked)
}

class SettingsStoreSessdataTest {

    @Test
    fun migrateRemovesPlaintextFromBothFiles() {
        val plain = "PLAIN-SESSDATA-123"
        val prefs = FakePrefs(mapOf(KEY_PLAIN to plain))
        val legacy = FakePrefs(mapOf(KEY_PLAIN to plain))
        val store = SettingsStore(prefs, legacy, FakeCipher())

        assertNoPlaintext(prefs, plain)
        assertNoPlaintext(legacy, plain)
        val sealed = prefs.values[KEY_ENC] as String
        assertTrue(sealed.isNotEmpty())
        assertFalse(sealed.contains(plain))
        assertEquals(plain, store.sessdata)
        assertEquals(SessdataIssue.NONE, store.sessdataStatus())
    }

    @Test
    fun migratePlaintextFromLegacyFileOnly() {
        val plain = "LEGACY-ONLY-456"
        val prefs = FakePrefs()
        val legacy = FakePrefs(mapOf(KEY_PLAIN to plain))
        val store = SettingsStore(prefs, legacy, FakeCipher())

        assertNoPlaintext(legacy, plain)
        assertNotNull(prefs.values[KEY_ENC])
        assertEquals(plain, store.sessdata)
    }

    @Test
    fun existingCiphertextWinsAndStalePlaintextIsCleared() {
        val cipher = FakeCipher()
        val sealed = cipher.encrypt("SEALED-VALUE")!!
        val prefs = FakePrefs(mapOf(KEY_ENC to sealed, KEY_PLAIN to "STALE"))
        val legacy = FakePrefs(mapOf(KEY_PLAIN to "STALE"))
        val store = SettingsStore(prefs, legacy, cipher)

        assertNoPlaintext(prefs, "STALE")
        assertNoPlaintext(legacy, "STALE")
        assertEquals(sealed, prefs.values[KEY_ENC])
        assertEquals("SEALED-VALUE", store.sessdata)
    }

    @Test
    fun decryptFailureFallsBackToLoggedOut() {
        val prefs = FakePrefs(mapOf(KEY_ENC to "v1:fake:999"))
        val legacy = FakePrefs()
        val store = SettingsStore(prefs, legacy, FakeCipher())

        assertEquals("", store.sessdata)
        assertEquals(SessdataIssue.READ_FAILED, store.sessdataStatus())
        // 密文原样保留，等用户重填后覆盖，不破坏现场
        assertEquals("v1:fake:999", prefs.values[KEY_ENC])
    }

    @Test
    fun keystoreUnavailableOnReadFallsBackToLoggedOut() {
        val cipher = FakeCipher()
        val sealed = cipher.encrypt("SEALED-VALUE")!!
        cipher.failDecrypt = true
        val prefs = FakePrefs(mapOf(KEY_ENC to sealed))
        val store = SettingsStore(prefs, FakePrefs(), cipher)

        assertEquals("", store.sessdata)
        assertEquals(SessdataIssue.READ_FAILED, store.sessdataStatus())
    }

    @Test
    fun writeStoresCiphertextOnlyAndStopsDualWrite() {
        val prefs = FakePrefs()
        val legacy = FakePrefs()
        val store = SettingsStore(prefs, legacy, FakeCipher())

        store.sessdata = "  NEW-VALUE  "

        assertNotNull(prefs.values[KEY_ENC])
        assertFalse(prefs.values.containsKey(KEY_PLAIN))
        assertFalse(legacy.values.containsKey(KEY_PLAIN))
        assertFalse(legacy.values.containsKey(KEY_ENC))
        assertEquals("NEW-VALUE", store.sessdata)
        assertEquals(SessdataIssue.NONE, store.sessdataStatus())
    }

    @Test
    fun writingEmptyValueClearsCiphertextAndPlaintext() {
        val prefs = FakePrefs(mapOf(KEY_PLAIN to "STALE"))
        val legacy = FakePrefs(mapOf(KEY_PLAIN to "STALE"))
        val store = SettingsStore(prefs, legacy, FakeCipher())
        assertNotNull(prefs.values[KEY_ENC])

        store.sessdata = ""

        assertFalse(prefs.values.containsKey(KEY_ENC))
        assertFalse(prefs.values.containsKey(KEY_PLAIN))
        assertFalse(legacy.values.containsKey(KEY_PLAIN))
        assertEquals("", store.sessdata)
        assertEquals(SessdataIssue.NONE, store.sessdataStatus())
    }

    @Test
    fun keystoreUnavailableOnWriteNeverFallsBackToPlaintext() {
        val cipher = FakeCipher()
        cipher.failEncrypt = true
        val prefs = FakePrefs()
        val legacy = FakePrefs()
        val store = SettingsStore(prefs, legacy, cipher)

        store.sessdata = "SECRET"

        assertEquals(SessdataIssue.WRITE_FAILED, store.sessdataIssue)
        assertFalse(prefs.values.containsKey(KEY_ENC))
        assertFalse(prefs.values.containsKey(KEY_PLAIN))
        assertFalse(legacy.values.containsKey(KEY_PLAIN))
        assertEquals("", store.sessdata)
    }

    @Test
    fun migrationKeepsPlaintextWhenKeystoreUnavailable() {
        val cipher = FakeCipher()
        cipher.failEncrypt = true
        val prefs = FakePrefs(mapOf(KEY_PLAIN to "KEEP-ME"))
        val legacy = FakePrefs(mapOf(KEY_PLAIN to "KEEP-ME"))
        val store = SettingsStore(prefs, legacy, cipher)

        // 加密失败时绝不把用户凭据弄丢：明文留在原处，界面提示重填
        assertEquals("KEEP-ME", prefs.values[KEY_PLAIN])
        assertEquals("KEEP-ME", legacy.values[KEY_PLAIN])
        assertFalse(prefs.values.containsKey(KEY_ENC))
        assertEquals("", store.sessdata)
        assertEquals(SessdataIssue.WRITE_FAILED, store.sessdataStatus())
    }

    @Test
    fun leftoverEmptyPlaintextIsCleared() {
        val prefs = FakePrefs(mapOf(KEY_PLAIN to ""))
        val legacy = FakePrefs(mapOf(KEY_PLAIN to ""))
        val store = SettingsStore(prefs, legacy, FakeCipher())

        assertFalse(prefs.values.containsKey(KEY_PLAIN))
        assertFalse(legacy.values.containsKey(KEY_PLAIN))
        assertFalse(prefs.values.containsKey(KEY_ENC))
        assertEquals("", store.sessdata)
        assertEquals(SessdataIssue.NONE, store.sessdataStatus())
    }
}
