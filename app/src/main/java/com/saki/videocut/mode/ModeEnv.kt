package com.saki.videocut.mode

import androidx.compose.foundation.layout.PaddingValues
import com.saki.videocut.AppViewModel
import com.saki.videocut.UiState

/**
 * S0 契约：宿主渲染环境。由 AppShell 构造并下发给当前模式。
 *
 * @param state 当前 UI 状态快照（不可变）
 * @param vm 应用级 ViewModel，模式内需要改状态时统一走它
 * @param spec 当前模式的静态描述
 * @param tab 当前选中的底栏项
 * @param tabIndex tab 在 spec.tabs 里的下标，宿主做 when 分支时用
 * @param innerPadding 内容区已扣除顶栏与底栏后的内边距
 * @param onBadge 模式内需要显示底栏角标时回调（如文件模式的运行中下载数），传 0 表示清除
 */
data class ModeEnv(
    val state: UiState,
    val vm: AppViewModel,
    val spec: ModeSpec,
    val tab: ModeTab,
    val tabIndex: Int,
    val innerPadding: PaddingValues,
    val onBadge: (Int) -> Unit = {}
)
