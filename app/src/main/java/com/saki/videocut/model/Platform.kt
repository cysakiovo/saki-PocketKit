package com.saki.videocut.model

/** 支持解析的平台。id 用于持久化（历史记录），不要随意改动。 */
enum class Platform(val id: String, val label: String) {
    BILI("bili", "哔哩哔哩"),
    DOUYIN("douyin", "抖音"),
    QINGTAO("qingtao", "抖音精选"),
    KUAISHOU("kuaishou", "快手"),
    WECHAT_CHANNELS("channels", "微信视频号"),
    HAOKAN("haokan", "好看视频"),
    QUANMIN("quanmin", "全民小视频"),
    PIPIXIA("pipixia", "皮皮虾"),
    MIAOPAI("miaopai", "秒拍"),
    ACFUN("acfun", "AcFun"),
    ZHIHU("zhihu", "知乎"),
    CCTV("cctv", "央视频"),
    FANQIE("fanqie", "番茄短剧"),
    HONGGUO("hongguo", "红果短剧"),
    XIGUA("xigua", "西瓜视频"),
    WEIBO("weibo", "微博"),
    XHS("xhs", "小红书"),
    TENCENT("tencent", "腾讯视频"),
    IQIYI("iqiyi", "爱奇艺"),
    YOUKU("youku", "优酷"),
    MGTV("mgtv", "芒果TV"),
    SOHU("sohu", "搜狐视频"),
    YOUTUBE("youtube", "YouTube"),
    TWITTER("twitter", "X"),
    TIKTOK("tiktok", "TikTok"),
    INSTAGRAM("instagram", "Instagram"),
    FACEBOOK("facebook", "Facebook"),
    VIMEO("vimeo", "Vimeo"),
    GENERIC("generic", "网页视频");

    companion object {
        fun fromId(id: String?): Platform = entries.firstOrNull { it.id == id } ?: GENERIC
    }
}
