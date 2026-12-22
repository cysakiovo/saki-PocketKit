package com.saki.videocut

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.saki.videocut.ui.TaskConflictDialog
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 冲突确认弹窗的按钮语义：确认才取消下载，取消保留；文案取自字符串资源（跟随当前语言）。 */
@RunWith(AndroidJUnit4::class)
class TaskConflictDialogTest {

    @get:Rule
    val rule = createComposeRule()

    private fun show(onConfirm: () -> Unit, onDismiss: () -> Unit) {
        rule.setContent {
            MaterialTheme {
                TaskConflictDialog(
                    conflict = TaskConflict("当前下载", "新任务"),
                    onConfirm = onConfirm,
                    onDismiss = onDismiss
                )
            }
        }
    }

    @Test
    fun confirmButtonInvokesConfirmOnly() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var confirmed = 0
        var dismissed = 0
        show(onConfirm = { confirmed++ }, onDismiss = { dismissed++ })
        rule.onNodeWithText(context.getString(R.string.task_conflict_title)).assertIsDisplayed()
        rule.onNodeWithText(context.getString(R.string.task_conflict_continue)).performClick()
        assertEquals(1, confirmed)
        assertEquals(0, dismissed)
    }

    @Test
    fun dismissButtonInvokesDismissOnly() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var confirmed = 0
        var dismissed = 0
        show(onConfirm = { confirmed++ }, onDismiss = { dismissed++ })
        rule.onNodeWithText(context.getString(R.string.task_conflict_keep_download)).performClick()
        assertEquals(0, confirmed)
        assertEquals(1, dismissed)
    }
}
