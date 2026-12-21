package com.saki.videocut.model

/**
 * 支持解析的平台。
 * - [id] 用于持久化（历史记录），不要随意改动。
 * - [label] 是英文技术名，只用于日志 / 兜底拼接，不直接展示给用户。
 * - 本地化显示名见 ui/PlatformNames.kt 的 Platform.displayName()；model 层不依赖 R。
 */
enum class Platform(val id: String, val label: String) {
    BILI("bili", "bilibili"),
    DOUYIN("douyin", "douyin"),
    QINGTAO("qingtao", "douyin select"),
    KUAISHOU("kuaishou", "kuaishou"),
    WECHAT_CHANNELS("channels", "wechat channels"),
    HAOKAN("haokan", "haokan video"),
    QUANMIN("quanmin", "quanmin video"),
    PIPIXIA("pipixia", "pipixia"),
    MIAOPAI("miaopai", "miaopai"),
    ACFUN("acfun", "acfun"),
    ZHIHU("zhihu", "zhihu"),
    CCTV("cctv", "cctv video"),
    FANQIE("fanqie", "fanqie drama"),
    HONGGUO("hongguo", "hongguo drama"),
    XIGUA("xigua", "xigua video"),
    WEIBO("weibo", "weibo"),
    XHS("xhs", "xiaohongshu"),
    TENCENT("tencent", "tencent video"),
    IQIYI("iqiyi", "iqiyi"),
    YOUKU("youku", "youku"),
    MGTV("mgtv", "mgtv"),
    SOHU("sohu", "sohu video"),
    YOUTUBE("youtube", "youtube"),
    TWITTER("twitter", "x"),
    TIKTOK("tiktok", "tiktok"),
    INSTAGRAM("instagram", "instagram"),
    FACEBOOK("facebook", "facebook"),
    VIMEO("vimeo", "vimeo"),
    GENERIC("generic", "web video");

    companion object {
        fun fromId(id: String?): Platform = entries.firstOrNull { it.id == id } ?: GENERIC
    }
}
