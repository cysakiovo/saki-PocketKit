package com.saki.videocut.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.saki.videocut.AppViewModel
import com.saki.videocut.ErrorInfo
import com.saki.videocut.FEEDBACK_QQ
import com.saki.videocut.BuildConfig
import com.saki.videocut.UiState
import androidx.compose.ui.res.stringResource
import com.saki.videocut.R

/** 安全声明正文：只在首次进入时弹一次；点「我知道了」或点弹窗外空白处都能关闭 */
private const val SECURITY_TITLE = "安全声明"

/** 隐私协议地址（GitHub 仓库内的 PRIVACY.md） */
private const val PRIVACY_URL = "https://github.com/cysakiovo/saki-videocut/blob/main/PRIVACY.md"

private val SECURITY_BODY = """本应用是个人开发的源码公开工具，仅供学习交流与技术研究使用。

1. 源码公开与授权：本应用源码公开，仅限非商业用途；应用内使用的第三方开源程序、模型与接口资料均已获各自作者授权或遵循其开源许可，详见「我的 → 鸣谢名单」。

2. 隐私保护：你在应用内填写的所有内容都只保存在本机，包括登录凭证（SESSDATA）、解析历史、下载的文件、自定义背景与外观设置等。应用不会上传、不会收集、不会统计任何个人信息；联网只发生在你主动发起的解析、下载与检查更新请求上。

3. 内容版权：解析与下载的视频版权归原平台及权利人所有，请勿用于商业用途或侵犯他人权益，使用者需自行遵守相关法律法规。

4. 免责声明：解析功能依赖第三方平台的公开接口，可能因平台调整而失效；因使用本应用产生的任何纠纷由使用者自行承担。

5. 非商用声明：本应用及源码适用 PolyForm Noncommercial License 1.0.0，仅限非商业用途，商用需获得作者书面授权；1.0.1 及更早版本仍按 MIT 使用。请勿将其打包售卖、嵌入商业产品或用于二次分发牟利。

6. 提取限制：解析功能依赖各平台的公开接口，可能因平台改版、风控或网络原因提取失败；涉及版权、敏感或受保护的内容请勿提取，提取失败属于正常现象，敬请谅解。

继续使用即表示你已阅读并知悉上述内容。"""

/** 公告正文：每次进入都弹；勾选「今日不再提示」后当天不再弹 */
private const val NOTICE_TITLE = "公告"

private val NOTICE_BODY = """欢迎使用 saki-VideoCut 1.4.0。

本次更新：
· 新增「设置」页（我的 → 设置）：语言、更新、外观、补帧 / 增强、通知与隐私、存储、诊断集中在一处，「检查更新」已移入
· 支持英文与日文界面：设置 → 语言，可选 跟随系统 / 简体中文 / English / 日本語
· 工具页卡片新增线路标注：有海外渠道的标「海外渠道 ✓」，只走国内线路的标「仅国内线路」
· 历史页支持按来源筛选，并可按 时间 / 时长 / 视频大小 升序或降序排序
· 「本地」视频进入播放页后，空白区域会显示储存位置、文件大小与最后修改时间
· 「复制诊断信息」已移入设置页：一键复制机型、ABI、线程规划、模型版本、最近错误与最近 200 行日志
· 补帧 / 增强期间的屏幕常亮改为自动续期，长时间任务不会中途熄屏

使用提示：
· 补帧 / 增强对性能要求较高：会长时间满负荷运算，耗电快、发热明显；视频较大或时长较久时还会消耗大量流量，建议连 Wi-Fi 并接通电源
· 粘贴链接或分享文案即可解析；高清晰度与字幕提取需要填写对应平台的登录凭证
· 你填写的所有内容只保存在本机，不会上传

欢迎反馈：
· 这是个人作品，非常需要真实使用反馈：哪个平台解析不了、补帧 / 增强在你的机型上要跑多久、发热和耗电如何、界面哪里别扭，都欢迎来说
· 反馈时顺手点「设置 → 诊断 → 复制诊断信息」把内容一起发来（机型、ABI、线程规划、模型版本、最近错误与最近 200 行日志），定位问题会快很多
· 反馈渠道：「我的 → 关于」里的 QQ 群，或 GitHub 仓库的 Issues（仓库地址也在「关于」里）"""

@Composable
fun SecurityDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val noBrowserMsg = stringResource(R.string.dialog_no_browser)
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnClickOutside = true, dismissOnBackPress = true),
        title = { Text(SECURITY_TITLE) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(SECURITY_BODY, style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = stringResource(R.string.dialog_privacy_link),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(top = 12.dp)
                        .clickable {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY_URL))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }.onFailure {
                                Toast.makeText(
                                    context,
                                    noBrowserMsg,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                        .padding(vertical = 4.dp)
                )
                Text(
                    text = stringResource(R.string.dialog_privacy_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_got_it)) }
        }
    )
}

@Composable
fun NoticeDialog(onDismiss: () -> Unit, onConfirm: (Boolean) -> Unit) {
    var muteToday by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnClickOutside = true, dismissOnBackPress = true),
        title = { Text(NOTICE_TITLE) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(NOTICE_BODY, style = MaterialTheme.typography.bodyMedium)
            }
        },
        // 勾选项放在按钮行：正文再长也不需要滑动就能看到并勾选
        confirmButton = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = muteToday, onCheckedChange = { muteToday = it })
                    Text(
                        text = stringResource(R.string.dialog_mute_today),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.clickable { muteToday = !muteToday }
                    )
                }
                TextButton(onClick = { onConfirm(muteToday) }) { Text(stringResource(R.string.dialog_got_it)) }
            }
        }
    )
}

/** 应用内更新弹窗：版本号、更新说明、下载进度条；下载完自动拉起系统安装 */
@Composable
fun UpdateDialog(state: UiState, vm: AppViewModel) {
    val u = state.update
    val info = u.info ?: return
    val locked = u.downloading
    val autoSourceLabel = stringResource(R.string.dialog_update_source_auto)
    val noChangelog = stringResource(R.string.dialog_update_no_changelog)
    AlertDialog(
        onDismissRequest = { if (!locked) vm.dismissUpdate() },
        properties = DialogProperties(dismissOnClickOutside = !locked, dismissOnBackPress = !locked),
        title = { Text(stringResource(R.string.dialog_update_new_version, info.versionName)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(
                    stringResource(
                        R.string.dialog_update_version_compare,
                        BuildConfig.VERSION_NAME,
                        BuildConfig.VERSION_CODE,
                        info.versionName,
                        info.versionCode
                    ),
                    style = MaterialTheme.typography.labelMedium
                )
                if (info.size > 0) {
                    Text(stringResource(R.string.dialog_update_apk_size, formatBytes(info.size)), style = MaterialTheme.typography.labelMedium)
                }
                Text(
                    stringResource(R.string.dialog_update_source, u.usedSource?.label ?: autoSourceLabel),
                    style = MaterialTheme.typography.labelMedium
                )
                if (u.resumedFrom > 0) {
                    Text(
                        stringResource(R.string.dialog_update_resumed, formatBytes(u.resumedFrom)),
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                Text(
                    stringResource(R.string.dialog_update_changelog_title),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 10.dp)
                )
                Text(
                    info.changelog.ifBlank { noChangelog },
                    style = MaterialTheme.typography.bodyMedium
                )
                if (u.downloading) {
                    val fraction = if (u.total > 0) (u.downloaded.toFloat() / u.total).coerceIn(0f, 1f) else -1f
                    if (fraction >= 0f) {
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                    }
                    Text(
                        stringResource(R.string.dialog_update_downloaded, formatBytes(u.downloaded), formatBytes(u.total)),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                if (u.needPermission) {
                    Text(
                        stringResource(R.string.dialog_update_need_permission),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 10.dp)
                    )
                }
                val err = u.error
                if (!err.isNullOrBlank()) {
                    Text(
                        stringResource(R.string.dialog_update_failed, err),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 10.dp)
                    )
                }
            }
        },
        confirmButton = {
            when {
                u.downloading -> TextButton(onClick = { vm.cancelUpdateDownload() }) { Text(stringResource(R.string.dialog_cancel_download)) }
                u.needPermission -> {
                    TextButton(onClick = { vm.openUnknownSourceSettings() }) { Text(stringResource(R.string.dialog_go_settings)) }
                    TextButton(onClick = { vm.installUpdate() }) { Text(stringResource(R.string.dialog_retry_after_enabled)) }
                }
                u.apk != null -> TextButton(onClick = { vm.installUpdate() }) { Text(stringResource(R.string.dialog_install)) }
                else -> TextButton(onClick = { vm.startUpdateDownload() }) { Text(stringResource(R.string.dialog_update_now)) }
            }
        },
        dismissButton = {
            if (!u.downloading && u.apk == null && !u.needPermission) {
                TextButton(onClick = { vm.dismissUpdate() }) { Text(stringResource(R.string.dialog_later)) }
            }
        }
    )
}


/** 置灰（需登录）清晰度被点击时的引导：去「我的」填 SESSDATA + 隔行教程 + 隐私简述 + 进群提示 */
private const val SESSDATA_GUIDE_TITLE = "该清晰度需要登录 B 站账号"

private val SESSDATA_GUIDE_BODY = """
    1080P 及以上的高清清晰度需要登录 B 站账号才能获取。

    请前往「我的 → 账号」填写 SESSDATA，填好后回到首页重新解析一次，就能选择该清晰度。

    获取教程：

    1. 用浏览器（电脑更方便）登录 bilibili.com

    2. 按 F12 打开开发者工具，切到 Application（应用）标签

    3. 在左侧展开 Cookies，点 https://www.bilibili.com

    4. 找到名为 SESSDATA 的一行，复制它的值

    5. 回到本应用「我的 → 账号」，粘贴并保存
""".trimIndent()

private const val SESSDATA_GUIDE_PRIVACY =
    "隐私与安全：SESSDATA 只保存在你的手机本机，不会上传到任何服务器，只在你解析 B 站高清时随请求发给 B 站官方接口。"

private const val SESSDATA_GUIDE_GROUP =
    "如果还是不会，可以加交流群咨询：QQ 群 1139161107（进群验证请完整填写应用名称：saki-VideoCut，注意区分大小写）"

@Composable
fun SessdataGuideDialog(onDismiss: () -> Unit, onGoFill: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnClickOutside = true),
        title = { Text(SESSDATA_GUIDE_TITLE) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(SESSDATA_GUIDE_BODY, style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = SESSDATA_GUIDE_PRIVACY,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 10.dp)
                )
                Text(
                    text = SESSDATA_GUIDE_GROUP,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        },
        confirmButton = { TextButton(onClick = onGoFill) { Text(stringResource(R.string.dialog_go_fill)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_got_it)) } }
    )
}

/** 报错弹窗底部的反馈指引（QQ 群） */
private const val ERROR_FEEDBACK =
    "如果还是不行，欢迎加交流群反馈：QQ 群 " + FEEDBACK_QQ + "（进群验证请完整填写应用名称：saki-VideoCut，注意区分大小写），把上面的报错信息一起发过来，我们会尽快处理。"

/** 解析失败弹窗：按报错类型给出礼貌说明 + 原始报错 + 反馈群指引；点弹窗外空白也能关 */
@Composable
fun ErrorDialog(info: ErrorInfo, onDismiss: () -> Unit, onCopyGroup: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnClickOutside = true),
        title = { Text(info.title) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(info.reason, style = MaterialTheme.typography.bodyMedium)
                if (info.advice.isNotBlank()) {
                    Text(
                        text = info.advice,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
                Text(
                    text = stringResource(R.string.dialog_error_detail, info.detail),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
                Text(
                    text = ERROR_FEEDBACK,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 10.dp)
                )
            }
        },
        confirmButton = { TextButton(onClick = onCopyGroup) { Text(stringResource(R.string.dialog_copy_group)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_got_it)) } }
    )
}
