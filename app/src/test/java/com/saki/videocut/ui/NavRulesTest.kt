package com.saki.videocut.ui

import com.saki.videocut.PlaySource
import com.saki.videocut.Screen
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 返回层级：设置 → 首页；个性化 / 账号 → 设置；「我的」按来源回到设置或首页。 */
class NavRulesTest {
    @Test
    fun settingsReturnsHome() {
        assertEquals(Screen.Home, NavRules.parentOf(Screen.Settings))
    }

    @Test
    fun personalizeAndAccountReturnToSettings() {
        assertEquals(Screen.Settings, NavRules.parentOf(Screen.Personalize))
        assertEquals(Screen.Settings, NavRules.parentOf(Screen.Account))
    }

    @Test
    fun profileReturnsToItsEntry() {
        assertEquals(Screen.Settings, NavRules.parentOf(Screen.Profile, profileFromSettings = true))
        assertEquals(Screen.Home, NavRules.parentOf(Screen.Profile, profileFromSettings = false))
    }

    @Test
    fun homeHasNoParent() {
        assertNull(NavRules.parentOf(Screen.Home))
    }

    @Test
    fun fullScreenPagesReturnHomeAsBefore() {
        assertEquals(Screen.Home, NavRules.parentOf(Screen.Player(PlaySource(title = "x"))))
        assertEquals(Screen.Home, NavRules.parentOf(Screen.Editor(File("x"))))
        assertEquals(Screen.Home, NavRules.parentOf(Screen.Enhance(File("x"))))
    }
}
