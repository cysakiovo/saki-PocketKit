package com.saki.videocut

import com.saki.videocut.kernelhost.KernelChannel

import androidx.annotation.StringRes
import android.graphics.Bitmap
import com.saki.videocut.bili.SubtitleCue
import com.saki.videocut.bili.SubtitleTrack
import com.saki.videocut.data.HistoryQuery
import com.saki.videocut.enhance.BenchmarkResult
import com.saki.videocut.enhance.SourceInfo
import com.saki.videocut.enhance.EnhanceTuning
import com.saki.videocut.model.ImageTextPost
import com.saki.videocut.model.PlayResult
import com.saki.videocut.model.VideoInfo
import com.saki.videocut.ui.BgPalette
import com.saki.videocut.util.ErrorKind
import com.saki.videocut.update.UpdateInfo
import com.saki.videocut.update.UpdateSource
import java.io.File

enum class FileKind { VIDEO, AUDIO, IMAGE }

data class LocalFile(
    val file: File,
    val kind: FileKind,
    val sizeBytes: Long,
    val lastModified: Long,
    /** 容器结构不完整（下载被截断），播放到缺失片段会报错 */
    val incomplete: Boolean = false
) {
    val name: String get() = file.name
}

/** 长任务的种类：后台悬浮窗中间显示的短词用 */
enum class TaskKind { DOWNLOAD, PARSE, ENHANCE, EXPORT, IMPORT, OTHER }

/** fraction < 0 表示进度未知 */
data class TaskProgress(
    val label: String,
    val fraction: Float = -1f,
    val cancellable: Boolean = true,
    val kind: TaskKind = TaskKind.OTHER
)

/** 新任务会取消当前下载时的确认弹窗数据：只存展示文案，实际待启动任务留在 ViewModel 私有字段 */
data class TaskConflict(
    val currentLabel: String,
    val newLabel: String
)

data class PlaySource(
    val title: String,
    val videoUrl: String? = null,
    val audioUrl: String? = null,
    val directUrl: String? = null,
    val localFile: File? = null,
    val headers: Map<String, String> = emptyMap(),
    val container: String = "",
    /** 当前分P在 pageLabels 里的下标；-1 表示没有可切换的分P */
    val pageIndex: Int = -1,
    /** 可切换的分P标签；为空表示没有分P */
    val pageLabels: List<String> = emptyList(),
    /** 本地播放时同一条帖子的其它分P文件（按分P序号排序） */
    val siblings: List<File> = emptyList()
)

sealed interface Screen {
    data object Home : Screen
    /** 个性化配置页（外观 / 背景 / 导航），从「我的」进入 */
    data object Personalize : Screen
    /** 设置页（语言 / 更新 / 补帧 / 通知与隐私 / 存储 / 诊断），从「我的」进入 */
    data object Settings : Screen
    /**
     * 账号管理页（v1.9.0，ROADMAP 第 21 / 25 项）。
     *
     * 全应用只有这一个凭证管理入口，从设置页第二项进入，
     * 用户不再需要到「我的」页里去找 SESSDATA 输入框。
     */
    data object Account : Screen
    /** 「我的」页：v1.8.0 起不再是底栏项，改由顶栏入口打开（任务 H1） */
    data object Profile : Screen
    data class Player(val source: PlaySource) : Screen
    data class Editor(val file: File) : Screen
    /** 补帧 / 画质增强页 */
    data class Enhance(val file: File) : Screen
}

/**
 * 视频模式的底栏项（任务 H1，v1.8.0）。
 *
 * v1.8.0 把底部导航改成「模式 × 模式内底栏」两层结构：
 * 模式由 [ModeSpec] 静态描述，模式内底栏项由 [com.saki.videocut.mode.ModeTab] 描述。
 * 本枚举只保留视频模式原来的三项，作为把旧状态 / 旧调用点迁到新结构的桥梁；
 * 原来的 TOOLS（工具）经审计无迁移价值，ME（我的）提升为顶栏入口，两者都已删除。
 *
 * [modeTabId] 与 [com.saki.videocut.mode.ModeSpecs] 里视频模式的 tab id 一一对应，
 * 用字符串 id 而不是枚举序号，保证以后调整顺序不会破坏已存状态。
 */
enum class Tab(val modeTabId: String) {
    HOME("home"),
    FILES("local"),
    HISTORY("history")
}

/** 图文历史在 [HistoryEntry.bvid] 里的前缀；带此前缀的记录点击后走图文重解析，不走视频。 */
const val IMAGE_TEXT_BVID_PREFIX = "imgtext:"

/** 一条解析历史 */
data class HistoryEntry(
    val input: String,
    val bvid: String,
    val aid: Long,
    val title: String,
    val coverUrl: String,
    val ownerName: String,
    val durationSec: Int,
    val pageCount: Int,
    val timestamp: Long,
    /** Platform.id，旧记录缺失时按 bili 处理 */
    val platform: String = "bili",
    /** 规范化后的页面地址，重新解析用 */
    val url: String = "",
    /** 视频大小（字节）；<= 0 表示未知（旧存档缺字段 / 解析结果里拿不到） */
    val sizeBytes: Long = 0L
) {
    /** 这条历史是图文帖（bvid 带 [IMAGE_TEXT_BVID_PREFIX] 前缀）。 */
    val isImageText: Boolean get() = bvid.startsWith(IMAGE_TEXT_BVID_PREFIX)
}

/**
 * 外观设置。
 * bgMode：0 纯色（solidIndex 为 0 时跟随主题，其余取纯色预设）/ 1 渐变预设 / 2 自定义图片
 */
data class Appearance(
    val bgMode: Int = 0,
    val gradientIndex: Int = 0,
    /** 纯色预设下标：0 跟随主题默认底色，1.. 为 SolidPresets 里的纯色 */
    val solidIndex: Int = 0,
    val imageUri: String = "",
    val blur: Float = 0f,
    val dim: Float = 0.2f,
    val cardAlpha: Float = 0.88f,
    /** 顶栏 / 底栏 / 侧边栏的不透明度；调低后自定义背景会透出来，不再与页面割裂 */
    val barAlpha: Float = 0.72f,
    /** 在线播放页视频详情卡片的不透明度；垫一层纯色，背景图再花也能看清字 */
    val playerInfoAlpha: Float = 0.92f,
    /**
     * 顶栏四模式图标卡片的不透明度（任务 H1，v1.8.0）。
     * 底色取 surfaceVariant 再叠这个 alpha，调低后自定义背景透出来，图标仍看得清；
     * 范围 [0.04, 0.30]，越界值在 [sanitized] 里夹回来。
     */
    val modeIconAlpha: Float = 0.12f,
    /** 主题色：AccentPresets 的下标；-1 表示用 customAccent（调色盘自选颜色） */
    val accentIndex: Int = 0,
    /** 自定义主题色（ARGB 长整型，如 0xFFFB7299）；0 表示未设置 */
    val customAccent: Long = 0L,
    /** 提示色固定用主题色；默认 false 表示跟随背景取色（字段名取反是为了旧存档缺字段时仍默认跟随） */
    val hintLockAccent: Boolean = false,
    val dark: Boolean = false,
    /** 0 底部导航栏 / 1 可收起的侧边导航栏（宽屏始终用侧边栏） */
    val navStyle: Int = 0,
    /** 沉浸式全屏：隐藏状态栏与导航栏，内容铺满整屏 */
    val immersive: Boolean = true
)

/**
 * 把 [Appearance] 里可能越界的字段夹回合法范围（任务 H1）。
 *
 * 外观是整对象 JSON 存在 SharedPreferences 里的，Gson 反序列化不会走 Kotlin 默认值：
 * 旧版本存档里没有的字段会拿到 0f，直接用会让顶栏模式图标整块透明、看不见。
 * 所以在加载后统一过一遍，缺字段 / 脏数据都退回默认值。
 */
fun Appearance.sanitized(): Appearance = copy(
    modeIconAlpha = if (modeIconAlpha.isNaN() || modeIconAlpha <= 0f) 0.12f else modeIconAlpha.coerceIn(0.04f, 0.30f)
)

/** Bug 反馈 / 交流群 QQ 群号（报错弹窗、关于页共用） */
const val FEEDBACK_QQ = "1139161107"

/**
 * 用户可见的报错：结论（title）+ 可能原因（reason）+ 技术细节（detail）+ 带序号建议（advice）。
 * 文案一律来自 strings_errors.xml（由 [com.saki.videocut.util.ErrorCatalog] 按当前语言解析），
 * kind / code / source / stage / steps 供排版与诊断信息使用。
 * 前四个字段的顺序是 ui/SettingsScreen.kt 里位置参数构造 ErrorRecord 的依据，不要调整。
 */
data class ErrorInfo(
    val title: String,
    val reason: String,
    val detail: String,
    val advice: String = "",
    val kind: ErrorKind = ErrorKind.UNKNOWN,
    val code: Int = 0,
    val source: String = "",
    val stage: String = "",
    val steps: List<String> = emptyList()
)

/** 账号页展示用的 OAuth 状态（只含显示名/是否需要重连，绝不含 token）。 */
data class LiveOAuthAccount(
    val displayName: String = "",
    val needsReconnect: Boolean = false
)

data class UiState(
    val screen: Screen = Screen.Home,
    /**
     * 「我的」页的进入来源：true 表示从设置页的「关于与鸣谢」进入，返回应回到设置；
     * false 表示从首页引导进入，返回回首页。设置 / 个性化 / 账号的父级是固定映射，不用记来源。
     */
    val profileFromSettings: Boolean = false,
    val input: String = "",
    val sessdata: String = "",
    /** 各直播平台的 Cookie 登录态（平台 key → Cookie 请求头原文）；B 站仍用 sessdata */
    val liveCookies: Map<String, String> = emptyMap(),
    /** 各直播平台的 OAuth 账号状态（只用于账号页展示；token 由凭据管理器单独持有） */
    val liveOAuthAccounts: Map<String, LiveOAuthAccount> = emptyMap(),
    /** 当前展示的图文帖（独立图文页）；null 表示没有打开 */
    val imagePost: ImageTextPost? = null,
    val info: VideoInfo? = null,
    val pageIndex: Int = 0,
    val play: PlayResult? = null,
    val selectedQn: Int = 0,
    val cover: Bitmap? = null,
    val task: TaskProgress? = null,
    /** 任务已缩成后台悬浮窗：底部进度条隐藏，用户可以在 app 内先逛别的页面 */
    val taskMinimized: Boolean = false,
    /** 新任务与当前下载冲突时的确认弹窗；非空时显示 */
    val taskConflict: TaskConflict? = null,
    /** 设置：允许把长任务缩成后台悬浮窗（关掉后进度条上不再出现「后台运行」） */
    val taskFloatEnabled: Boolean = true,
    /** 设置：悬浮窗松手后自动吸附到最近的屏幕边缘 */
    val taskFloatSnap: Boolean = true,
    val message: String? = null,
    val files: List<LocalFile> = emptyList(),
    val tab: Tab = Tab.HOME,
    /**
     * 当前模式 id（对应 [com.saki.videocut.mode.AppMode.id]，如 "video"）。
     * 用字符串而不是枚举 / 下标：以后加模式、调整顺序都不会破坏已存状态与恢复逻辑。
     */
    val modeId: String = "video",
    /**
     * 各模式各自记住的底栏项：键是 AppMode.id，值是 ModeTab.id。
     * 切模式时把当前模式的选择写进来，切回来能回到原位置。
     */
    val tabIdByMode: Map<String, String> = emptyMap(),
    /** 各模式报上来的底栏角标数（0 = 不显示）。当前模式用，切换模式时清零 */
    val modeBadge: Int = 0,
    /** 文件模式后台下载中的任务数：顶栏角标用，切到别的模式也照样显示 */
    val fileDownloads: Int = 0,
    val history: List<HistoryEntry> = emptyList(),
    /** 首页「最近解析」点击后要在历史页定位高亮的那条记录（timestamp）；0 表示无 */
    val historyFocus: Long = 0L,
    /** 历史页筛选 / 排序条件（来源筛选 + 排序键 + 升降序） */
    val historyQuery: HistoryQuery = HistoryQuery(),
    val appearance: Appearance = Appearance(),
    /** 自定义背景图片的取色结果（bgMode==2 时由 AppViewModel.refreshPalette 填充） */
    val bgPalette: BgPalette = BgPalette(),
    val railCollapsed: Boolean = false,
    /** 手动指定的解析平台（Platform.id）；空串表示自动识别 */
    val platformHint: String = "",
    /** 字幕弹窗是否打开 */
    val subtitleOpen: Boolean = false,
    val subtitleLoading: Boolean = false,
    val subtitleTracks: List<SubtitleTrack> = emptyList(),
    val subtitleCues: List<SubtitleCue> = emptyList(),
    /** 纯文本字幕，供一键复制与下载 txt */
    val subtitleText: String = "",
    val subtitleTrackId: Long = 0L,
    /** 字幕弹窗内的提示（无字幕 / 缺 sessdata / 拉取失败原因），显示在弹窗里而不是全局 Snackbar */
    val subtitleTip: String? = null,
    /** 字幕弹窗内的操作提示（复制成功、保存结果等），显示在弹窗里而不是被遮住的全局 Snackbar */
    val subtitleNotice: String? = null,
    /** 增强页：正在探测源视频信息 */
    val enhanceProbing: Boolean = false,
    /** 增强页：源视频信息（probe 结果） */
    val enhanceInfo: SourceInfo? = null,
    /** 增强页：正在跑 10 帧微基准 */
    val enhanceBenchmarking: Boolean = false,
    /** 增强页：微基准结果 */
    val enhanceBenchmark: BenchmarkResult? = null,
    /** 增强页：增强任务是否正在运行 */
    val enhanceRunning: Boolean = false,
    /** 增强页：最近一次增强输出的文件 */
    val enhanceOutput: File? = null,
    /** 安全声明弹窗（只在首次进入时弹） */
    val securityOpen: Boolean = false,
    /** 公告弹窗 */
    val noticeOpen: Boolean = false,
    /** 界面语言标签；空串 = 跟随系统 */
    val language: String = "",
    /** 启动时静默检查更新 */
    val autoCheckUpdate: Boolean = true,
    /** 启动时弹每日公告 */
    val noticeEnabled: Boolean = true,
    /** 封面图磁盘缓存占用（字节），进设置页时刷新 */
    val imageCacheBytes: Long = 0L,
    /** 应用内更新状态 */
    val update: UpdateState = UpdateState(),
    /** 下载解析内核状态 */
    val kernel: KernelUiState = KernelUiState(),
    /** 最近解析 / 历史记录重新解析成功后，首页要滚动聚焦到视频详情卡片的信号（时间戳）；0 表示无 */
    val detailFocus: Long = 0L,
    /** 解析失败弹窗：非空时显示 */
    val error: ErrorInfo? = null,
    /** 增强页：补帧 / 增强失败信息；非空时在补帧页内显示红色错误卡片（不走全局 Snackbar） */
    val enhanceError: ErrorInfo? = null,
    /** 增强页：失败时冻结的最后一次阶段文字与百分比，页内失败态进度条用；「重新开始 / 清除错误」后复位 */
    val enhanceFailedTask: TaskProgress? = null,
    /** 增强页：前台保活没生效（启动降级 / 到达系统时限）时提示「后台运行可能被系统中断」 */
    val enhanceBackgroundRisk: Boolean = false,
    /** C3：增强页「高级」里的 CPU 推理线程选择；THREADS_AUTO（0）= 自动，1..N = 手动 */
    val enhanceThreads: Int = EnhanceTuning.THREADS_AUTO,
    /** C3：检测到的逻辑核数（手动线程选项的 N）；0 = 还没探测到 */
    val enhanceDetectedCores: Int = 0,
    /** C3：超分 CPU fp16 实验开关；默认关闭 */
    val enhanceFp16: Boolean = EnhanceTuning.FP16_DEFAULT,
    /** C3：CPU 是否支持 ARMv8.2 半精度（asimdhp）；不支持时 fp16 开关置灰并写明原因 */
    val enhanceFp16Supported: Boolean = false,
    /** C3：fp16 因误差超阈值被自动回退后的可见提示；非空时在补帧页显示 */
    val enhanceFp16Notice: String? = null,
    /** 补帧页的页内提示（探测失败、基准测试结果、低电量、完成输出路径等），留在补帧页显示 */
    val enhanceTip: String? = null,
    /** 最近一次打开的补帧文件；离开补帧页后用它回到补帧页 */
    val enhanceFile: File? = null,
    /** 离开补帧页时页内还有未读的失败 / 提示，离页提示条据此显示 */
    val enhanceNotice: Boolean = false
)


/** 下载解析内核的状态（设置页展示 + 失败重试入口）。 */
data class KernelUiState(
    val builtinVersion: String = "",
    val builtinCode: Int = 0,
    val activeVersion: String = "",
    val activeCode: Int = 0,
    val usingUpdated: Boolean = false,
    val pendingVersion: String? = null,
    val pendingCode: Int? = null,
    val autoCheck: Boolean = true,
    val channel: KernelChannel = KernelChannel.STABLE,
    val checking: Boolean = false,
    val downloading: Boolean = false,
    val progress: Float = 0f,
    val status: String? = null,
    val error: String? = null,
    val warning: String? = null,
    val retryAvailable: Boolean = false,
    val retryBusy: Boolean = false
)

/** 应用内更新状态机 */
data class UpdateState(
    val checking: Boolean = false,
    val info: UpdateInfo? = null,
    val dialogOpen: Boolean = false,
    val downloading: Boolean = false,
    val downloaded: Long = 0L,
    val total: Long = 0L,
    val apk: File? = null,
    val error: String? = null,
    /** 需要先到系统设置里允许「安装未知应用」 */
    val needPermission: Boolean = false,
    /** 用户选的首选更新源（默认国内镜像） */
    val source: UpdateSource = UpdateSource.MIRROR,
    /** 本次实际成功的源（回落时可能与 [source] 不同） */
    val usedSource: UpdateSource? = null,
    /** 断点续传起点字节；0 表示从头下载 */
    val resumedFrom: Long = 0L
)
