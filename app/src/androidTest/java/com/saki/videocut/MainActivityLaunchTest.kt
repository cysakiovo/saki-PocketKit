package com.saki.videocut

import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** 真机冒烟：冷启动主界面能进入 RESUMED（不覆盖业务逻辑，只防启动崩溃/死锁回归） */
@RunWith(AndroidJUnit4::class)
class MainActivityLaunchTest {

    @Test
    fun appReachesResumedState() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.moveToState(Lifecycle.State.RESUMED)
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
        }
    }
}
