package com.saki.videocut.live.login

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.saki.videocut.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * B 站扫码登录弹窗。
 *
 * 流程：申请二维码（[BiliQrLogin.generate]）→ 用 zxing 画成位图（[QrBitmap.encode]）
 * → 每 2 秒轮询一次（[BiliQrLogin.poll]）→ 成功回调 [onLoggedIn] 把裸 SESSDATA 交给调用方。
 *
 * 不申请相机权限：同一台手机没法扫自己屏幕，用户截图后用哔哩哔哩 App 的
 * 「扫一扫 → 相册」选图，所以这里只负责把码显示清楚，并把这句提示写在弹窗里。
 *
 * 弹窗关闭（含返回键、点外部、父组件移除）时，本组件离开组合，两个 [LaunchedEffect]
 * 会被取消，轮询协程与在途 OkHttp 请求一起停掉。
 */
@Composable
fun BiliQrLoginDialog(
    onDismiss: () -> Unit,
    onLoggedIn: (String) -> Unit
) {
    // 点「刷新 / 重试」时自增，触发重新申请二维码
    var attempt by remember { mutableStateOf(0) }
    var phase by remember { mutableStateOf<QrPhase>(QrPhase.Loading) }
    var statusRes by remember { mutableStateOf(R.string.account_qr_waiting) }
    // 倒计时用的当前时间，每秒推一次
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }

    // 1) 申请二维码 + 生成位图
    LaunchedEffect(attempt) {
        phase = QrPhase.Loading
        statusRes = R.string.account_qr_waiting
        when (val result = BiliQrLogin.generate()) {
            is BiliQrLogin.GenerateResult.Ok -> {
                val bitmap = withContext(Dispatchers.Default) {
                    runCatching { QrBitmap.encode(result.url) }.getOrNull()
                }
                phase = if (bitmap == null) {
                    QrPhase.Failed
                } else {
                    QrPhase.Ready(
                        qrcodeKey = result.qrcodeKey,
                        bitmap = bitmap,
                        expireAtMs = System.currentTimeMillis() + BiliQrLogin.QR_TTL_MS
                    )
                }
            }
            is BiliQrLogin.GenerateResult.Failed -> phase = QrPhase.Failed
        }
    }

    // 2) 轮询登录状态（约 2 秒一次，关闭弹窗即取消）
    val readyState = phase as? QrPhase.Ready
    LaunchedEffect(readyState) {
        if (readyState == null) return@LaunchedEffect
        val deadline = readyState.expireAtMs
        while (isActive) {
            when (val result = BiliQrLogin.poll(readyState.qrcodeKey)) {
                is BiliQrLogin.PollResult.Success -> {
                    onLoggedIn(result.sessdata)
                    return@LaunchedEffect
                }
                BiliQrLogin.PollResult.Waiting -> statusRes = R.string.account_qr_waiting
                BiliQrLogin.PollResult.Scanned -> statusRes = R.string.account_qr_scanned
                BiliQrLogin.PollResult.Expired -> {
                    phase = QrPhase.Expired
                    return@LaunchedEffect
                }
                is BiliQrLogin.PollResult.Failed -> {
                    phase = QrPhase.Failed
                    return@LaunchedEffect
                }
            }
            // 接口过期码有延迟，本地按 180 秒兜一层
            if (System.currentTimeMillis() >= deadline) {
                phase = QrPhase.Expired
                return@LaunchedEffect
            }
            delay(BiliQrLogin.POLL_INTERVAL_MS)
        }
    }

    // 3) 有效期倒计时
    LaunchedEffect(phase) {
        if (phase !is QrPhase.Ready) return@LaunchedEffect
        while (isActive) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    val ready = phase as? QrPhase.Ready
    val remainSeconds = if (ready == null) {
        0
    } else {
        (((ready.expireAtMs - nowMs).coerceAtLeast(0L)) / 1000L).toInt()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 32.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 360.dp),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(R.string.account_qr_title),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    // 同一台手机没法扫自己：把截图后去 App 相册选图的用法写在最显眼处
                    Text(
                        text = stringResource(R.string.account_qr_self_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(14.dp))

                    Box(
                        modifier = Modifier.size(displayQrSize),
                        contentAlignment = Alignment.Center
                    ) {
                        when (val current = phase) {
                            QrPhase.Loading -> CircularProgressIndicator()
                            is QrPhase.Ready -> Image(
                                bitmap = current.bitmap.asImageBitmap(),
                                contentDescription = stringResource(R.string.account_qr_image_cd),
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color.White)
                            )
                            QrPhase.Expired -> PlaceholderText(stringResource(R.string.account_qr_expired))
                            QrPhase.Failed -> PlaceholderText(stringResource(R.string.account_qr_failed))
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    when (phase) {
                        QrPhase.Loading -> Text(
                            text = stringResource(R.string.account_qr_loading),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        is QrPhase.Ready -> {
                            Text(
                                text = stringResource(statusRes),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = stringResource(R.string.account_qr_expires_in, remainSeconds),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        QrPhase.Expired -> Button(onClick = { attempt += 1 }) {
                            Text(stringResource(R.string.account_qr_refresh))
                        }
                        QrPhase.Failed -> Button(onClick = { attempt += 1 }) {
                            Text(stringResource(R.string.account_qr_retry))
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.account_qr_cancel))
                    }
                }
            }
        }
    }
}

/** 二维码显示边长；弹窗内容最大 360dp，减掉左右各 20dp 内边距后留得下。 */
private val displayQrSize = 232.dp

@Composable
private fun PlaceholderText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )
}

/** 弹窗内部状态机：加载中 / 已出码（带过期时间）/ 过期 / 申请失败。 */
private sealed interface QrPhase {
    data object Loading : QrPhase
    data class Ready(val qrcodeKey: String, val bitmap: Bitmap, val expireAtMs: Long) : QrPhase
    data object Expired : QrPhase
    data object Failed : QrPhase
}
