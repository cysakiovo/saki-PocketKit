package com.saki.videocut.filemode

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.saki.videocut.mode.ModeEnv
import com.saki.videocut.mode.ModePlaceholder

/** S0 占位：待对应任务实现真实内容，签名不得变更。 */
@Composable
fun FileModeHost(env: ModeEnv) {
    ModePlaceholder(titleRes = env.spec.title, modifier = Modifier.padding(env.innerPadding))
}
