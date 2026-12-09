package com.saki.videocut.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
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
import com.saki.videocut.util.DiagnosticsInput
import com.saki.videocut.util.ErrorRecord
import com.saki.videocut.util.androidDiagnosticsCollector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.ui.res.stringResource
import com.saki.videocut.R

/** Bug 反馈 / 交流群 QQ 群号 */
private const val FEEDBACK_QQ = com.saki.videocut.FEEDBACK_QQ

/** 源码仓库地址 */
private const val REPO_URL = "https://github.com/cysakiovo/saki-videocut"

/** 「关于」区块的本地记忆用 SharedPreferences（只存展开 / 收起状态，不碰 SettingsStore） */
private const val ABOUT_PREFS_NAME = "saki_videocut_about"

/** 「个人开发者的话」是否展开；默认收起，用户主动展开 / 收起后记住 */
private const val KEY_ABOUT_DEV_NOTE = "about_dev_note_expanded"

private data class ThanksItem(
    val name: String,
    val author: String,
    /** 用途说明的字符串资源 id（about_thanks_usage_*） */
    val usageRes: Int,
    val license: String
)

private val Thanks: List<ThanksItem> = listOf(
    ThanksItem(
        "bilibili-API-collect",
        "SocialSisterYi",
        R.string.about_thanks_usage_1,
        "CC-BY-NC-4.0"
    ),
    ThanksItem(
        "bilibili-api-collect（fork）",
        "afiuh",
        R.string.about_thanks_usage_2,
        "CC-BY-NC-4.0"
    ),
    ThanksItem(
        "yt-dlp",
        "pukkandan (author), Grub4K, bashonly, coletdjnz (maintainers)",
        R.string.about_thanks_usage_3,
        "Unlicense"
    ),
    ThanksItem(
        "yutto",
        "Nyakku Shigure（yutto-dev）",
        R.string.about_thanks_usage_4,
        "GPL-3.0"
    ),
    ThanksItem(
        "bilimiao2",
        "10miaomiao",
        R.string.about_thanks_usage_5,
        "GPL-3.0"
    ),
    ThanksItem(
        "BBDown",
        "nilaoda",
        R.string.about_thanks_usage_6,
        "MIT"
    ),
    ThanksItem(
        "AndroidX Media3（ExoPlayer / Transformer）",
        "Google AndroidX",
        R.string.about_thanks_usage_7,
        "Apache-2.0"
    ),
    ThanksItem(
        "OkHttp",
        "Square",
        R.string.about_thanks_usage_8,
        "Apache-2.0"
    ),
    ThanksItem(
        "Gson",
        "Google",
        R.string.about_thanks_usage_9,
        "Apache-2.0"
    ),
    ThanksItem(
        "kotlinx.coroutines",
        "JetBrains",
        R.string.about_thanks_usage_10,
        "Apache-2.0"
    ),
    ThanksItem(
        "Jetpack Compose / Material3",
        "Google AndroidX",
        R.string.about_thanks_usage_11,
        "Apache-2.0"
    ),
    ThanksItem(
        "ncnn",
        "Tencent",
        R.string.about_thanks_usage_12,
        "BSD 3-Clause"
    ),
    ThanksItem(
        "rife-ncnn-vulkan",
        "nihui",
        R.string.about_thanks_usage_13,
        "MIT"
    ),
    ThanksItem(
        "Practical-RIFE",
        "hzwer",
        R.string.about_thanks_usage_14,
        "MIT"
    ),
    ThanksItem(
        "Real-ESRGAN",
        "Xintao Wang",
        R.string.about_thanks_usage_15,
        "BSD 3-Clause"
    ),
    ThanksItem(
        "realesrgan-mobile",
        "Ibrahim Ghadre",
        R.string.about_thanks_usage_16,
        "MIT"
    ),
    ThanksItem(
        "android/snippets",
        "Android Open Source Project",
        R.string.about_thanks_usage_17,
        "Apache-2.0"
    ),
    ThanksItem(
        "Coil",
        "Coil Contributors",
        R.string.about_thanks_usage_18,
        "Apache-2.0"
    ),
    ThanksItem(
        "nowinandroid",
        "Google / Android Open Source Project",
        R.string.about_thanks_usage_19,
        "Apache-2.0"
    ),
    // S8：图片模式代码整体迁入的来源（见 docs/BORROWED.md）
    ThanksItem(
        "saki-LinkDeck",
        "cysakiovo",
        R.string.about_thanks_usage_20,
        "GPL-3.0-or-later"
    ),
    ThanksItem(
        "link-downloader",
        "MoyerZhang-Claude",
        R.string.about_thanks_usage_21,
        "GPL-3.0"
    ),
    ThanksItem(
        "Seal",
        "JunkFood02",
        R.string.about_thanks_usage_22,
        "GPL-3.0-only"
    ),
    ThanksItem(
        "ImageToolbox",
        "T8RIN",
        R.string.about_thanks_usage_23,
        "Apache-2.0"
    ),
    ThanksItem(
        "AndroidX ExifInterface",
        "Google AndroidX",
        R.string.about_thanks_usage_24,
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

    // 「关于」里「个人开发者的话」：默认收起，用户主动展开 / 收起后记住（存本机，不改 ViewModel）
    val aboutPrefs = remember(context) {
        context.getSharedPreferences(ABOUT_PREFS_NAME, Context.MODE_PRIVATE)
    }
    var devNoteExpanded by remember {
        mutableStateOf(aboutPrefs.getBoolean(KEY_ABOUT_DEV_NOTE, false))
    }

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
            vm.notify(context.getString(R.string.about_repo_open_failed))
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(pad),
            contentPadding = PaddingValues(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                SectionCard(stringResource(R.string.profile_account_section)) {
                    OutlinedTextField(
                        value = state.sessdata,
                        onValueChange = {
                            vm.setSessdata(it)
                            credentialIssue = settingsStore.sessdataStatus()
                        },
                        label = { Text(stringResource(R.string.profile_sessdata_label)) },
                        placeholder = { Text(stringResource(R.string.profile_sessdata_placeholder)) },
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
                                    contentDescription = if (showSess) stringResource(R.string.profile_sessdata_cd_hide) else stringResource(R.string.profile_sessdata_cd_show)
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (credentialIssue != SessdataIssue.NONE) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = if (credentialIssue == SessdataIssue.READ_FAILED) {
                                stringResource(R.string.profile_sessdata_issue_read_failed)
                            } else {
                                stringResource(R.string.profile_sessdata_issue_save_failed)
                            },
                            style = hintStyle,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.profile_sessdata_hint),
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
                            text = stringResource(R.string.profile_privacy_title),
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
                            contentDescription = if (privacyExpanded) stringResource(R.string.error_detail_collapse) else stringResource(R.string.error_detail_expand),
                            tint = hintColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    AnimatedVisibility(visible = privacyExpanded) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = stringResource(R.string.profile_privacy_storage),
                                style = hintStyle,
                                color = hintColor
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.profile_privacy_risk),
                                style = hintStyle,
                                color = hintColor
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.profile_privacy_leak_action),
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
                            Text(stringResource(R.string.personalize_title), style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = stringResource(R.string.profile_personalize_desc),
                                style = hintStyle,
                                color = hintColor
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = stringResource(R.string.profile_personalize_cd),
                            tint = hintColor
                        )
                    }
                }
            }
            item {
                SectionCard("") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { vm.openSettings() }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_entry_title),
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = stringResource(R.string.settings_entry_desc),
                                style = hintStyle,
                                color = hintColor
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = stringResource(R.string.settings_entry_title),
                            tint = hintColor
                        )
                    }
                }
            }


                        item {
                SectionCard(stringResource(R.string.about_section_title)) {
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
                            Text(stringResource(R.string.about_notice_button))
                        }
                        OutlinedButton(
                            onClick = { showSecurity = true },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.about_security_button))
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.about_license_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(stringResource(R.string.about_feedback_title), style = MaterialTheme.typography.titleSmall)
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.about_feedback_qq_label, FEEDBACK_QQ),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                clipboard.setText(AnnotatedString(FEEDBACK_QQ))
                                copied = true
                                vm.notify(context.getString(R.string.about_feedback_copy_toast, FEEDBACK_QQ))
                            }
                        ) {
                            Text(stringResource(if (copied) R.string.about_feedback_copied else R.string.about_feedback_copy))
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.about_feedback_verify_hint),
                        style = hintStyle,
                        color = hintColor
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    // 「个人开发者的话」：默认收起，只留一行标题 + 展开提示；展开后才是说明、仓库、求 Star 与鸣谢名单
                    val devNoteArrow by animateFloatAsState(
                        targetValue = if (devNoteExpanded) 180f else 0f,
                        animationSpec = tween(220),
                        label = "devNoteArrow"
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                devNoteExpanded = !devNoteExpanded
                                aboutPrefs.edit()
                                    .putBoolean(KEY_ABOUT_DEV_NOTE, devNoteExpanded)
                                    .apply()
                            }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.about_dev_note_title),
                            style = MaterialTheme.typography.titleSmall
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                if (devNoteExpanded) R.string.about_dev_note_collapse
                                else R.string.about_dev_note_expand
                            ),
                            style = hintStyle,
                            color = hintColor,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = Icons.Filled.ExpandMore,
                            contentDescription = stringResource(
                                if (devNoteExpanded) R.string.about_dev_note_cd_collapse
                                else R.string.about_dev_note_cd_expand
                            ),
                            tint = hintColor,
                            modifier = Modifier.rotate(devNoteArrow)
                        )
                    }
                    AnimatedVisibility(visible = devNoteExpanded) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = stringResource(R.string.about_dev_note_body),
                                style = hintStyle,
                                color = hintColor
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = stringResource(R.string.about_repo_title),
                                style = MaterialTheme.typography.titleSmall
                            )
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
                                        vm.notify(context.getString(R.string.about_repo_copy_toast))
                                    }
                                ) {
                                    Text(stringResource(R.string.about_repo_copy))
                                }
                            }
                            Text(
                                text = stringResource(R.string.about_star_note),
                                style = hintStyle,
                                color = hintColor
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            var thanksExpanded by rememberSaveable { mutableStateOf(false) }
                            val thanksArrow by animateFloatAsState(
                                targetValue = if (thanksExpanded) 180f else 0f,
                                animationSpec = tween(220),
                                label = "thanksArrow"
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { thanksExpanded = !thanksExpanded }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.about_thanks_title),
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(
                                        if (thanksExpanded) R.string.about_thanks_collapse
                                        else R.string.about_thanks_expand
                                    ),
                                    style = hintStyle,
                                    color = hintColor,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    imageVector = Icons.Filled.ExpandMore,
                                    contentDescription = stringResource(
                                        if (thanksExpanded) R.string.about_thanks_cd_collapse
                                        else R.string.about_thanks_cd_expand
                                    ),
                                    tint = hintColor,
                                    modifier = Modifier.rotate(thanksArrow)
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
                                            text = stringResource(
                                                R.string.about_thanks_usage_format,
                                                stringResource(t.usageRes),
                                                t.license
                                            ),
                                            style = hintStyle,
                                            color = hintColor
                                        )
                                        Spacer(modifier = Modifier.height(6.dp))
                                    }
                                    Text(
                                        text = stringResource(R.string.about_thanks_footer),
                                        style = hintStyle,
                                        color = hintColor
                                    )
                                }
                            }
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
