package com.saki.videocut.kernel.impl

import com.saki.videocut.extract.Extractor
import com.saki.videocut.extract.ImageTextExtractor
import com.saki.videocut.extract.ImageTextKernel
import com.saki.videocut.kernel.api.ExtractorKernel
import com.saki.videocut.kernel.impl.extract.AcfunExtractor
import com.saki.videocut.kernel.impl.extract.BiliImageTextExtractor
import com.saki.videocut.kernel.impl.extract.DouyinImageTextExtractor
import com.saki.videocut.kernel.impl.extract.GenericImageTextExtractor
import com.saki.videocut.kernel.impl.extract.KuaishouImageTextExtractor
import com.saki.videocut.kernel.impl.extract.WeiboImageTextExtractor
import com.saki.videocut.kernel.impl.extract.XhsImageTextExtractor
import com.saki.videocut.kernel.impl.extract.ZhihuImageTextExtractor
import com.saki.videocut.kernel.impl.extract.BiliExtractor
import com.saki.videocut.kernel.impl.extract.CctvExtractor
import com.saki.videocut.kernel.impl.extract.DouyinExtractor
import com.saki.videocut.kernel.impl.extract.FacebookExtractor
import com.saki.videocut.kernel.impl.extract.GenericExtractor
import com.saki.videocut.kernel.impl.extract.HaokanExtractor
import com.saki.videocut.kernel.impl.extract.InstagramExtractor
import com.saki.videocut.kernel.impl.extract.IqiyiExtractor
import com.saki.videocut.kernel.impl.extract.KuaishouExtractor
import com.saki.videocut.kernel.impl.extract.MgtvExtractor
import com.saki.videocut.kernel.impl.extract.PipixiaExtractor
import com.saki.videocut.kernel.impl.extract.SohuExtractor
import com.saki.videocut.kernel.impl.extract.TencentExtractor
import com.saki.videocut.kernel.impl.extract.TiktokExtractor
import com.saki.videocut.kernel.impl.extract.TwitterExtractor
import com.saki.videocut.kernel.impl.extract.UnsupportedExtractor
import com.saki.videocut.kernel.impl.extract.VimeoExtractor
import com.saki.videocut.kernel.impl.extract.WebViewExtractor
import com.saki.videocut.kernel.impl.extract.WeiboExtractor
import com.saki.videocut.kernel.impl.extract.YoukuExtractor
import com.saki.videocut.kernel.impl.extract.YoutubeExtractor
import com.saki.videocut.kernel.impl.extract.ZhihuExtractor
import com.saki.videocut.kernel.impl.live.AcfunLivePlatform
import com.saki.videocut.kernel.impl.live.BaiduLivePlatform
import com.saki.videocut.kernel.impl.live.BiliLivePlatform
import com.saki.videocut.kernel.impl.live.DirectLivePlatform
import com.saki.videocut.kernel.impl.live.Fc2LivePlatform
import com.saki.videocut.kernel.impl.live.InkeLivePlatform
import com.saki.videocut.kernel.impl.live.JdLivePlatform
import com.saki.videocut.kernel.impl.live.KilakilaLivePlatform
import com.saki.videocut.kernel.impl.live.LiujianfangLivePlatform
import com.saki.videocut.kernel.impl.live.LivemeLivePlatform
import com.saki.videocut.kernel.impl.live.PandaTvLivePlatform
import com.saki.videocut.kernel.impl.live.PicartoLivePlatform
import com.saki.videocut.kernel.impl.live.DouyinLivePlatform
import com.saki.videocut.kernel.impl.live.DouyuLivePlatform
import com.saki.videocut.kernel.impl.live.HuyaLivePlatform
import com.saki.videocut.kernel.impl.live.ChzzkLivePlatform
import com.saki.videocut.kernel.impl.live.KickLivePlatform
import com.saki.videocut.kernel.impl.live.KuaishouLivePlatform
import com.saki.videocut.kernel.impl.live.KugouLivePlatform
import com.saki.videocut.kernel.impl.live.LookLivePlatform
import com.saki.videocut.kernel.impl.live.MaoyinLivePlatform
import com.saki.videocut.kernel.impl.live.NeteaseCcLivePlatform
import com.saki.videocut.kernel.impl.live.SeventeenLivePlatform
import com.saki.videocut.kernel.impl.live.ShowroomLivePlatform
import com.saki.videocut.kernel.impl.live.SoopLivePlatform
import com.saki.videocut.kernel.impl.live.SteamLivePlatform
import com.saki.videocut.kernel.impl.live.TiktokLivePlatform
import com.saki.videocut.kernel.impl.live.TwitcastingLivePlatform
import com.saki.videocut.kernel.impl.live.TwitchLivePlatform
import com.saki.videocut.kernel.impl.live.WeiboLivePlatform
import com.saki.videocut.kernel.impl.live.XiaohongshuLivePlatform
import com.saki.videocut.kernel.impl.live.YoutubeLivePlatform
import com.saki.videocut.kernel.impl.live.YyLivePlatform
import com.saki.videocut.live.LivePlatform

/**
 * 下载解析内核入口（固定类名，App 通过反射实例化）。
 *
 * 顺序必须与旧 Registry 一致：先专用（越具体的越靠前），再通用 / WebView / 未支持兜底。
 * 所有解析器都在本模块实现包里，由 App 的 child-first classloader 整体从更新 APK 加载。
 */
class DownloadKernelImpl : ExtractorKernel, ImageTextKernel {
    override val versionName: String = BuildConfig.KERNEL_VERSION_NAME
    override val versionCode: Int = BuildConfig.KERNEL_VERSION_CODE

    override val specific: List<Extractor> = listOf(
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

    override val generic: List<Extractor> = listOf(
        GenericExtractor,
        WebViewExtractor,
        UnsupportedExtractor
    )

    /**
     * 图文解析器：命中后先于视频链路尝试；返回 NOT_IMAGE_TEXT 时 App 回退视频。
     * 各平台主机互不重叠，顺序仅影响同域短链（如 b23.tv）的优先级。
     */
    override val imageTextExtractors: List<ImageTextExtractor> = listOf(
        XhsImageTextExtractor,
        BiliImageTextExtractor,
        ZhihuImageTextExtractor,
        DouyinImageTextExtractor,
        KuaishouImageTextExtractor,
        WeiboImageTextExtractor
    )

    /** 通用网页图文兜底：只在视频解析失败后调用，不参与专用匹配。 */
    override val imageTextFallback: ImageTextExtractor? = GenericImageTextExtractor

    /** 直播平台：平台实现必须在通用直链之前，顺序即匹配优先级。 */
    override val livePlatforms: List<LivePlatform> = listOf(
        BiliLivePlatform,
        DouyuLivePlatform,
        HuyaLivePlatform,
        DouyinLivePlatform,
        KuaishouLivePlatform,
        YyLivePlatform,
        NeteaseCcLivePlatform,
        AcfunLivePlatform,
        TwitchLivePlatform,
        SoopLivePlatform,
        YoutubeLivePlatform,
        KickLivePlatform,
        MaoyinLivePlatform,
        XiaohongshuLivePlatform,
        WeiboLivePlatform,
        KugouLivePlatform,
        LookLivePlatform,
        TiktokLivePlatform,
        ChzzkLivePlatform,
        SeventeenLivePlatform,
        ShowroomLivePlatform,
        TwitcastingLivePlatform,
        SteamLivePlatform,
        InkeLivePlatform,
        KilakilaLivePlatform,
        JdLivePlatform,
        BaiduLivePlatform,
        LiujianfangLivePlatform,
        LivemeLivePlatform,
        PicartoLivePlatform,
        Fc2LivePlatform,
        PandaTvLivePlatform,
        DirectLivePlatform
    )
}
