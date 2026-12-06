package com.saki.videocut.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.saki.videocut.AppViewModel
import com.saki.videocut.BuildConfig
import com.saki.videocut.UiState
import com.saki.videocut.data.SessdataIssue
import com.saki.videocut.data.SettingsStore
import com.saki.videocut.update.UpdateSource
import kotlinx.coroutines.delay

/** Bug 反馈 / 交流群 QQ 群号 */
private const val FEEDBACK_QQ = com.saki.videocut.FEEDBACK_QQ

/** 源码仓库地址 */
private const val REPO_URL = "https://github.com/cysakiovo/saki-videocut"

private data class ThanksItem(
    val name: String,
    val author: String,
    val usage: String,
    val license: String
)

private val Thanks: List<ThanksItem> = listOf(
    ThanksItem(
        "bilibili-API-collect",
        "SocialSisterYi",
        "B 站接口文档与 wbi 签名算法配方参考（原仓库已停止维护）",
        "CC-BY-NC-4.0"
    ),
    ThanksItem(
        "bilibili-api-collect（fork）",
        "afiuh",
        "原仓库删库后仍在参考的接口文档镜像",
        "CC-BY-NC-4.0"
    ),
    ThanksItem(
        "yt-dlp",
        "pukkandan（作者）与 Grub4K、bashonly、coletdjnz（维护者）",
        "wbi 签名核对、多平台解析与字幕提取流程参考",
        "Unlicense"
    ),
    ThanksItem(
        "yutto",
        "Nyakku Shigure（yutto-dev）",
        "wbi 签名核对与 B 站下载流程参考",
        "GPL-3.0"
    ),
    ThanksItem(
        "bilimiao2",
        "10miaomiao",
        "字幕地址 https 修正等播放实现参考",
        "GPL-3.0"
    ),
    ThanksItem(
        "BBDown",
        "nilaoda",
        "字幕接口与下载流程调研对照",
        "MIT"
    ),
    ThanksItem(
        "AndroidX Media3（ExoPlayer / Transformer）",
        "Google AndroidX",
        "在线预览播放、音视频流合并与剪辑转码",
        "Apache-2.0"
    ),
    ThanksItem(
        "OkHttp",
        "Square",
        "网络请求与接口调用",
        "Apache-2.0"
    ),
    ThanksItem(
        "Gson",
        "Google",
        "接口返回 JSON 解析",
        "Apache-2.0"
    ),
    ThanksItem(
        "kotlinx.coroutines",
        "JetBrains",
        "异步任务与后台下载调度",
        "Apache-2.0"
    ),
    ThanksItem(
        "Jetpack Compose / Material3",
        "Google AndroidX",
        "界面与主题",
        "Apache-2.0"
    ),
    ThanksItem(
        "ncnn",
        "Tencent",
        "补帧 / 超分推理后端（当前构建为 CPU 推理）",
        "BSD 3-Clause"
    ),
    ThanksItem(
        "rife-ncnn-vulkan",
        "nihui",
        "RIFE 补帧模型的 ncnn 实现与权重",
        "MIT"
    ),
    ThanksItem(
        "Practical-RIFE",
        "hzwer",
        "RIFE v4.6 补帧模型权重",
        "MIT"
    ),
    ThanksItem(
        "Real-ESRGAN",
        "Xintao Wang",
        "realesr-general-x4v3 超分模型权重",
        "BSD 3-Clause"
    ),
    ThanksItem(
        "realesrgan-mobile",
        "Ibrahim Ghadre",
        "上述超分权重的 ncnn 转换版本",
        "MIT"
    ),
    ThanksItem(
        "android/snippets",
        "Android Open Source Project",
        "共享轴转场动效参考",
        "Apache-2.0"
    ),
    ThanksItem(
        "Coil",
        "Coil Contributors",
        "图片加载思路参考：内存 LRU、并发请求去重、磁盘缓存淘汰（仅借鉴思路，未引入依赖）",
        "Apache-2.0"
    ),
    ThanksItem(
        "nowinandroid",
        "Google / Android Open Source Project",
        "列表稳定 key、不可变数据标注与首帧后延后重活写法参考",
        "Apache-2.0"
    )
)

@Composable
fun ProfileScreen(state: UiState, vm: AppViewModel, pad: PaddingValues) {
    var showSess by rememberSaveable { mutableStateOf(false) }
    val hintColor = MaterialTheme.colorScheme.onSurfaceVariant
    val hintStyle = MaterialTheme.typography.bodySmall

    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val listState = rememberLazyListState()

    // 「我的」页回看公告 / 安全声明：页面内局部状态，回看时不写任何持久化
    var showNotice by remember { mutableStateOf(false) }
    var showSecurity by remember { mutableStateOf(false) }

    // SESSDATA 隐私说明：首次默认展开，用户主动收起后记住（存本机，不改 ViewModel）
    val settingsStore = remember(context) { SettingsStore(context) }
    var privacyExpanded by remember { mutableStateOf(settingsStore.credentialPrivacyExpanded) }

    // SESSDATA 加密读写状态：Keystore 不可用 / 解密失败时按未登录处理，并提示用户重填
    var credentialIssue by remember { mutableStateOf(settingsStore.sessdataStatus()) }

    // 打开仓库主页：系统里没有浏览器时给出提示，不崩
    val openRepo: () -> Unit = {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(REPO_URL))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            vm.notify("没找到能打开链接的浏览器，请复制链接后手动打开")
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(pad),
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item {
                SectionCard("账号") {
                    OutlinedTextField(
                        value = state.sessdata,
                        onValueChange = {
                            vm.setSessdata(it)
                            credentialIssue = settingsStore.sessdataStatus()
                        },
                        label = { Text("SESSDATA（可选，仅 B 站高清用）") },
                        placeholder = { Text("粘进来就好，不填也行") },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        visualTransformation = if (showSess) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = { showSess = !showSess }) {
                                Icon(
                                    imageVector = if (showSess) {
                                        Icons.Outlined.VisibilityOff
                                    } else {
                                        Icons.Outlined.Visibility
                                    },
                                    contentDescription = if (showSess) "隐藏" else "显示"
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (credentialIssue != SessdataIssue.NONE) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = if (credentialIssue == SessdataIssue.READ_FAILED) {
                                "本机安全存储不可用，或已保存的 SESSDATA 解密失败，当前按未登录处理，请重新填写 SESSDATA。"
                            } else {
                                "本机安全存储不可用，SESSDATA 没能加密保存，请重新填写。"
                            },
                            style = hintStyle,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "只有 B 站高清才需要它：浏览器登录 bilibili.com，按 F12 → Application → Cookies，" +
                            "复制 SESSDATA 的值粘进来。填了才有 1080P 及以上清晰度，不填最高 480P 也够看。",
                        style = hintStyle,
                        color = hintColor
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                privacyExpanded = !privacyExpanded
                                settingsStore.credentialPrivacyExpanded = privacyExpanded
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Lock,
                            contentDescription = null,
                            tint = hintColor,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "隐私与安全",
                            style = hintStyle,
                            color = hintColor,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = if (privacyExpanded) {
                                Icons.Filled.ExpandLess
                            } else {
                                Icons.Filled.ExpandMore
                            },
                            contentDescription = if (privacyExpanded) "收起" else "展开",
                            tint = hintColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    AnimatedVisibility(visible = privacyExpanded) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "SESSDATA 只保存在本机的应用私有存储里，不会上传到任何服务器，我们也不收集、不统计；" +
                                    "它只在你解析 B 站高清时，随请求发给 B 站官方接口。" +
                                    "本机保存时用 Android 密钥库（AndroidKeyStore）做 AES/GCM 加密存储，密钥不出本机；" +
                                    "应用已关闭系统备份（allowBackup=false），SESSDATA 不参与任何备份与迁移。" +
                                    "卸载应用或清除应用数据即可彻底删除。",
                                style = hintStyle,
                                color = hintColor
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "SESSDATA 相当于你 B 站账号的登录凭证。如果泄露，不法分子可能冒用你的账号发布内容、群发私信、" +
                                    "刷赞刷量，甚至用来从事违法行为，账号本人往往要承担后果。所以不要把它发到群里、截图分享，" +
                                    "也不要填进来历不明的应用。",
                                style = hintStyle,
                                color = hintColor
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "一旦怀疑泄露，请立刻在 B 站「设置 → 安全中心」退出全部登录设备、修改密码并开启二次验证，" +
                                    "检查账号有没有异常动态；如果已经被盗用或情况严重，请尽快联系 B 站客服申诉处理。",
                                style = hintStyle,
                                color = hintColor
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                        }
                    }
                }
            }

            item {
                SectionCard("") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { vm.openPersonalize() }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("个性化", style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = "外观 · 背景 · 导航 · 沉浸式",
                                style = hintStyle,
                                color = hintColor
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "进入个性化",
                            tint = hintColor
                        )
                    }
                }
            }

            item {
                SectionCard("应用版本") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "当前版本 " + BuildConfig.VERSION_NAME,
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "版本号 " + BuildConfig.VERSION_CODE,
                                style = hintStyle,
                                color = hintColor
                            )
                        }
                        Button(
                            onClick = { vm.checkUpdate(manual = true) },
                            enabled = !state.update.checking
                        ) {
                            Text(if (state.update.checking) "检查中…" else "检查更新")
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Text("更新源", style = MaterialTheme.typography.titleSmall)
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        UpdateSource.entries.forEach { src ->
                            FilterChip(
                                selected = state.update.source == src,
                                onClick = { vm.setUpdateSource(src) },
                                label = { Text(src.label) }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "有梯子使用直连，没梯子使用镜像；镜像失败会自动换 OSS 兜底。",
                        style = hintStyle,
                        color = hintColor
                    )
                    val updateError = state.update.error
                    if (!updateError.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "更新出错：" + updateError,
                            style = hintStyle,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            item {
                SectionCard("关于") {
                    var copied by remember { mutableStateOf(false) }
                    LaunchedEffect(copied) {
                        if (copied) {
                            delay(2000)
                            copied = false
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { showNotice = true },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("查看公告")
                        }
                        OutlinedButton(
                            onClick = { showSecurity = true },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("安全声明")
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text("Bug 反馈 / 交流群", style = MaterialTheme.typography.titleSmall)
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "QQ 群：" + FEEDBACK_QQ,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                clipboard.setText(AnnotatedString(FEEDBACK_QQ))
                                copied = true
                                vm.notify("已复制群号 " + FEEDBACK_QQ)
                            }
                        ) {
                            Text(if (copied) "已复制" else "复制群号")
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "进群验证请完整填写应用名称：saki-VideoCut（注意区分大小写）",
                        style = hintStyle,
                        color = hintColor
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text("个人开发者说明", style = MaterialTheme.typography.titleSmall)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "本应用是个人开发作品，仅供学习交流使用。\n" +
                            "软件完全免费，不收集、不上传任何个人信息，你填写的内容只保存在本机。\n" +
                            "解析能力依赖各平台公开接口，可用性会随平台策略变化而变化。\n" +
                            "遇到解析失效或 Bug，欢迎进群反馈，我会在业余时间处理。",
                        style = hintStyle,
                        color = hintColor
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text("源码仓库", style = MaterialTheme.typography.titleSmall)
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { openRepo() },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = REPO_URL,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .weight(1f)
                                .padding(vertical = 6.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = {
                                clipboard.setText(AnnotatedString(REPO_URL))
                                vm.notify("已复制仓库地址")
                            }
                        ) {
                            Text("复制链接")
                        }
                    }
                    Text(
                        text = "ฅ^•ﻌ•^ฅ 如果它帮到你了，就去仓库点个 Star 吧，星星越多主人更新越有劲喵~",
                        style = hintStyle,
                        color = hintColor
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    var thanksExpanded by remember { mutableStateOf(false) }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { thanksExpanded = !thanksExpanded }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("鸣谢名单", style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = if (thanksExpanded) "点击收起" else "点击展开",
                                style = hintStyle,
                                color = hintColor
                            )
                        }
                        Icon(
                            imageVector = if (thanksExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (thanksExpanded) "收起鸣谢名单" else "展开鸣谢名单",
                            tint = hintColor
                        )
                    }
                    AnimatedVisibility(visible = thanksExpanded) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Thanks.forEach { t ->
                                Text(
                                    text = "${t.name} — ${t.author}",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = "${t.usage}（${t.license}）",
                                    style = hintStyle,
                                    color = hintColor
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                            }
                            Text(
                                text = "以上均为其各自作者的作品，本应用仅参考/使用其成果，感谢开源。",
                                style = hintStyle,
                                color = hintColor
                            )
                        }
                    }
                }
            }
        }
        VerticalScrollHint(listState, Modifier.align(Alignment.CenterEnd))

        // 回看弹窗：只做展示，关闭时不写「已看过 / 今日不再提示」等任何持久化
        if (showNotice) {
            NoticeDialog(
                onDismiss = { showNotice = false },
                onConfirm = { showNotice = false }
            )
        }
        if (showSecurity) {
            SecurityDialog(onDismiss = { showSecurity = false })
        }
    }
}
