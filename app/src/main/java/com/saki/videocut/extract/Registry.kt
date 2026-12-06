package com.saki.videocut.extract

/**
 * 解析器注册表。
 * SPECIFIC：平台专用解析器，按顺序匹配，越具体的放越前。
 * GENERIC：通用网页嗅探 + WebView 兜底，永远放最后。
 */
internal object Registry {
    val SPECIFIC: List<Extractor> = listOf(
        BiliExtractor,
        KuaishouExtractor,
        DouyinExtractor,
        TencentExtractor,
        IqiyiExtractor,
        YoukuExtractor,
        MgtvExtractor,
        SohuExtractor,
        WeiboExtractor,
        HaokanExtractor,
        CctvExtractor,
        PipixiaExtractor,
        AcfunExtractor,
        ZhihuExtractor,
        YoutubeExtractor,
        TwitterExtractor,
        TiktokExtractor,
        InstagramExtractor,
        FacebookExtractor,
        VimeoExtractor
    )
    val GENERIC: List<Extractor> = listOf(
        GenericExtractor,
        WebViewExtractor,
        UnsupportedExtractor
    )
}
