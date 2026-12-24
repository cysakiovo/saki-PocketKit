package com.saki.videocut.live.login

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.saki.videocut.AppViewModel
import com.saki.videocut.R
import com.saki.videocut.live.LiveHttp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

internal fun oauthShortLabelRes(platform: String): Int = when (platform) {
    LiveHttp.PLATFORM_YOUTUBE -> R.string.account_oauth_google_short
    LiveHttp.PLATFORM_TWITCH -> R.string.account_oauth_twitch_short
    else -> R.string.account_oauth_short
}

internal fun oauthTitleRes(platform: String): Int = when (platform) {
    LiveHttp.PLATFORM_YOUTUBE -> R.string.account_oauth_google_title
    LiveHttp.PLATFORM_TWITCH -> R.string.account_oauth_twitch_title
    else -> R.string.account_oauth_title
}

internal fun oauthTipRes(platform: String): Int = when (platform) {
    LiveHttp.PLATFORM_YOUTUBE -> R.string.account_oauth_google_tip
    LiveHttp.PLATFORM_TWITCH -> R.string.account_oauth_twitch_tip
    else -> R.string.account_oauth_tip
}

internal fun oauthAccountFallbackRes(platform: String): Int = when (platform) {
    LiveHttp.PLATFORM_YOUTUBE -> R.string.account_oauth_google_account
    LiveHttp.PLATFORM_TWITCH -> R.string.account_oauth_twitch_account
    else -> R.string.account_oauth_account
}

internal fun oauthProviderNameRes(platform: String): Int = when (platform) {
    LiveHttp.PLATFORM_YOUTUBE -> R.string.account_oauth_provider_google
    LiveHttp.PLATFORM_TWITCH -> R.string.account_oauth_provider_twitch
    else -> R.string.account_oauth_provider
}

/**
 * 设备授权码登录弹窗（Google/YouTube、Twitch）。
 *
 * 流程：申请设备码 → 显示 user code → 用户复制并在系统浏览器授权 → 按平台 interval 轮询。
 * 不把授权页放进 WebView；device_code 与 access token 不会出现在 UI 状态里。
 */
@Composable
fun LiveOAuthDialog(
    platform: String,
    vm: AppViewModel,
    onDismiss: () -> Unit,
    onLoggedIn: () -> Unit
) {
    val context = LocalContext.current
    var attempt by remember { mutableIntStateOf(0) }
    var start by remember { mutableStateOf<DeviceLoginStart?>(null) }
    var loading by remember { mutableStateOf(true) }
    var errorRes by remember { mutableStateOf<Int?>(null) }
    var copied by remember { mutableStateOf(false) }

    DisposableEffect(platform) {
        onDispose { vm.cancelLiveOAuth(platform) }
    }

    LaunchedEffect(platform, attempt) {
        start = null
        loading = true
        errorRes = null
        copied = false
        val first = vm.beginLiveOAuth(platform)
        loading = false
        if (first == null) {
            errorRes = R.string.account_oauth_failed
            return@LaunchedEffect
        }
        start = first
        var intervalSec = first.intervalSec
        val deadline = System.currentTimeMillis() + first.expiresInSec * 1000L
        while (isActive) {
            delay(intervalSec * 1000L)
            if (System.currentTimeMillis() >= deadline) {
                errorRes = R.string.account_oauth_expired
                return@LaunchedEffect
            }
            when (vm.pollLiveOAuth(platform)) {
                OAuthLoginResult.Pending -> Unit
                OAuthLoginResult.SlowDown -> {
                    intervalSec = (intervalSec + 5).coerceAtMost(60)
                }
                OAuthLoginResult.Denied -> {
                    errorRes = R.string.account_oauth_denied
                    return@LaunchedEffect
                }
                OAuthLoginResult.Expired -> {
                    errorRes = R.string.account_oauth_expired
                    return@LaunchedEffect
                }
                OAuthLoginResult.Failure -> {
                    errorRes = R.string.account_oauth_failed
                    return@LaunchedEffect
                }
                OAuthLoginResult.Success -> {
                    onLoggedIn()
                    return@LaunchedEffect
                }
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.padding(horizontal = 22.dp),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp
        ) {
            Column(modifier = Modifier.padding(horizontal = 22.dp, vertical = 20.dp)) {
                Text(
                    text = stringResource(oauthTitleRes(platform)),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(oauthTipRes(platform)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(14.dp))

                when {
                    loading -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = stringResource(R.string.account_oauth_starting),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                    start != null -> {
                        val code = start!!.userCode
                        Text(
                            text = stringResource(R.string.account_oauth_code_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = code,
                                style = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 24.sp,
                                    letterSpacing = 1.5.sp
                                ),
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = {
                                    copyToClipboard(context, code)
                                    copied = true
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    stringResource(
                                        if (copied) R.string.account_oauth_copied
                                        else R.string.account_oauth_copy
                                    )
                                )
                            }
                            Button(
                                onClick = {
                                    val url = start?.verificationUrl ?: return@Button
                                    val launched = runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                    }.isSuccess
                                    if (!launched) errorRes = R.string.account_oauth_browser_failed
                                },
                                modifier = Modifier.weight(1.3f)
                            ) {
                                Text(stringResource(R.string.account_oauth_open_browser))
                            }
                        }
                    }
                }

                val err = errorRes
                if (err != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(err),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                } else if (start != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = stringResource(R.string.account_oauth_waiting),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    if (errorRes != null) {
                        TextButton(onClick = { attempt += 1 }) {
                            Text(stringResource(R.string.account_oauth_retry))
                        }
                    }
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.account_cookie_cancel))
                    }
                }
            }
        }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    runCatching {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        manager?.setPrimaryClip(ClipData.newPlainText("oauth-code", text))
    }
}
