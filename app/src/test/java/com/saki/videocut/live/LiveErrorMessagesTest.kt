package com.saki.videocut.live

import com.saki.videocut.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 内核错误码 → 四语言资源 id 的映射回归。 */
class LiveErrorMessagesTest {

    @Test
    fun mapsAllPublicErrorCodesToResources() {
        assertEquals(R.string.live_error_url_invalid, liveErrorRes(LiveErrorCode.URL_INVALID))
        assertEquals(R.string.live_error_unsupported, liveErrorRes(LiveErrorCode.UNSUPPORTED))
        assertEquals(R.string.live_error_tier_b, liveErrorRes(LiveErrorCode.TIER_B))
        assertEquals(R.string.live_error_network, liveErrorRes(LiveErrorCode.NETWORK))
        assertEquals(R.string.live_error_room_missing, liveErrorRes(LiveErrorCode.ROOM_MISSING))
        assertEquals(R.string.live_error_offline, liveErrorRes(LiveErrorCode.OFFLINE))
        assertEquals(R.string.live_error_empty, liveErrorRes(LiveErrorCode.EMPTY))
        assertEquals(R.string.live_error_bili_api, liveErrorRes(LiveErrorCode.BILI_API))
        assertEquals(R.string.live_error_huya_numeric, liveErrorRes(LiveErrorCode.HUYA_NUMERIC))
        assertEquals(R.string.live_error_douyu_sign, liveErrorRes(LiveErrorCode.DOUYU_SIGN))
        assertEquals(R.string.live_error_sign, liveErrorRes(LiveErrorCode.SIGN_REQUIRED))
        assertEquals(R.string.live_error_platform_changed, liveErrorRes(LiveErrorCode.PLATFORM_CHANGED))
        assertEquals(R.string.live_error_need_login, liveErrorRes(LiveErrorCode.NEED_LOGIN))
        assertEquals(R.string.live_error_region_blocked, liveErrorRes(LiveErrorCode.REGION_BLOCKED))
        assertEquals(R.string.live_error_drm, liveErrorRes(LiveErrorCode.DRM))
        assertEquals(R.string.live_search_error_generic, liveErrorRes(LiveErrorCode.SEARCH_GENERIC))
        assertEquals(R.string.live_search_error_busy, liveErrorRes(LiveErrorCode.SEARCH_BUSY))
        assertEquals(R.string.live_error_rate_limited, liveErrorRes(LiveErrorCode.RATE_LIMITED))
        assertEquals(R.string.live_search_unsupported, liveErrorRes(LiveErrorCode.SEARCH_UNSUPPORTED))
        assertEquals(R.string.live_plaza_error_load, liveErrorRes(LiveErrorCode.PLAZA_LOAD_FAILED))
        assertEquals(R.string.live_error_network, liveErrorRes(LiveErrorCode.UNKNOWN))
    }

    @Test
    fun sessionNoteResUsesNoteCode() {
        val room = LiveRoom(
            platform = "douyu",
            roomId = "1",
            title = "t",
            anchor = "a",
            sourceUrl = "https://www.douyu.com/1"
        )
        assertEquals(R.string.live_error_douyu_sign, LiveSession(room, emptyList(), LiveErrorCode.DOUYU_SIGN).noteRes)
        assertNull(LiveSession(room, emptyList(), null).noteRes)
    }
}
