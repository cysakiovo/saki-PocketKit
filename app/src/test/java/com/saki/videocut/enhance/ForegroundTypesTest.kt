package com.saki.videocut.enhance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 按 SDK 选前台服务类型的纯逻辑 */
class ForegroundTypesTest {

    @Test
    fun below29HasNoType() {
        assertNull(foregroundServiceTypeFor(24))
        assertNull(foregroundServiceTypeFor(28))
    }

    @Test
    fun api29To34UsesDataSync() {
        assertEquals(ForegroundTypes.DATA_SYNC, foregroundServiceTypeFor(29))
        assertEquals(ForegroundTypes.DATA_SYNC, foregroundServiceTypeFor(31))
        assertEquals(ForegroundTypes.DATA_SYNC, foregroundServiceTypeFor(34))
    }

    @Test
    fun api35AndAboveUsesMediaProcessing() {
        assertEquals(ForegroundTypes.MEDIA_PROCESSING, foregroundServiceTypeFor(35))
        assertEquals(ForegroundTypes.MEDIA_PROCESSING, foregroundServiceTypeFor(36))
    }

    @Test
    fun boundaryValuesAreExclusive() {
        assertNull(foregroundServiceTypeFor(28))
        assertEquals(ForegroundTypes.DATA_SYNC, foregroundServiceTypeFor(29))
        assertEquals(ForegroundTypes.DATA_SYNC, foregroundServiceTypeFor(34))
        assertEquals(ForegroundTypes.MEDIA_PROCESSING, foregroundServiceTypeFor(35))
    }

    @Test
    fun typeValuesMatchPlatformConstants() {
        // 与 ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC / _MEDIA_PROCESSING 的数值一致
        assertEquals(1, ForegroundTypes.DATA_SYNC)
        assertEquals(8192, ForegroundTypes.MEDIA_PROCESSING)
    }
}
