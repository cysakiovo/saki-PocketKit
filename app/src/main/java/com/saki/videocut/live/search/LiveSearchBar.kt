package com.saki.videocut.live.search

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.saki.videocut.R

/**
 * 搜索输入框。
 *
 * 视觉上刻意不用 OutlinedTextField：它的最小高度是 56dp，塞进「粘贴直链」那一行会把整行顶高，
 * 而且 label 内边距在窄屏上容易把文字挤掉。这里用 Surface + BasicTextField 手搓一个 40dp 的胶囊，
 * 宽度完全由外层 `Modifier.weight(1f)` 决定，所以竖屏下也只是变窄而不会塌成一条缝。
 *
 * [enabled] 为 false 时（B 档 31 个不可站内播放的源）placeholder 换成「该平台暂不支持搜索」，
 * 输入框不可聚焦，一个请求都不会发出去。
 */
@Composable
fun LiveSearchBar(
    state: LiveSearchState,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val scheme = MaterialTheme.colorScheme
    val barColor = if (enabled) {
        scheme.surfaceVariant.copy(alpha = 0.55f)
    } else {
        scheme.surfaceVariant.copy(alpha = 0.28f)
    }
    val borderColor = if (state.area != null && enabled) {
        scheme.primary.copy(alpha = 0.55f)
    } else {
        scheme.outlineVariant.copy(alpha = 0.7f)
    }

    Surface(
        modifier = modifier.height(40.dp),
        shape = RoundedCornerShape(20.dp),
        color = barColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Outlined.Search,
                contentDescription = null,
                modifier = Modifier.size(17.dp),
                tint = if (enabled) scheme.onSurfaceVariant else scheme.onSurfaceVariant.copy(alpha = 0.5f)
            )
            Spacer(modifier = Modifier.width(6.dp))

            Box(modifier = Modifier.weight(1f)) {
                BasicTextField(
                    value = state.query,
                    onValueChange = { state.onQueryChange(it) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = enabled,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = scheme.onSurface
                    ),
                    cursorBrush = SolidColor(scheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        hideKeyboard(keyboard, focus)
                        state.submitNow()
                    })
                )
                if (state.query.isEmpty()) {
                    Text(
                        text = stringResource(
                            if (enabled) R.string.live_search_placeholder else R.string.live_search_unsupported
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (state.query.isNotEmpty()) {
                IconButton(
                    onClick = { state.clear() },
                    modifier = Modifier.size(26.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.live_search_clear),
                        modifier = Modifier.size(15.dp),
                        tint = scheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

private fun hideKeyboard(
    keyboard: androidx.compose.ui.platform.SoftwareKeyboardController?,
    focus: FocusManager
) {
    focus.clearFocus()
    keyboard?.hide()
}
