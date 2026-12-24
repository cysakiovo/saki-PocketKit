# A4：release 构建已开启 isMinifyEnabled / isShrinkResources，这里补齐需要保留的规则。
# 只加 keep 规则，不改签名、不改打包流程；Gson 自带的 META-INF/proguard/gson.pro 由 R8 自动生效。

# ---------- 通用：泛型签名 / 注解 / 内部类 ----------
-keepattributes Signature,InnerClasses,EnclosingMethod
-keepattributes *Annotation*
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ---------- JNI：EnhanceNative 的 external 方法按名字绑定，类名与方法名都不能改 ----------
-keep class com.saki.videocut.enhance.EnhanceNative { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}

# ---------- Gson 反射用到的数据类（字段名必须保持，否则旧存档读不回来） ----------
-keep class com.saki.videocut.Appearance { *; }
-keep class com.saki.videocut.HistoryEntry { *; }
-keep class com.saki.videocut.update.UpdateInfo { *; }
# OAuth 凭据用 Gson 持久化到加密文件；字段名必须稳定，否则升级后读不回 token
-keep class com.saki.videocut.data.LiveOAuthCredential { *; }
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}
# HistoryStore 用匿名 TypeToken<List<HistoryEntry>> 取泛型类型
-keep,allowobfuscation class * extends com.google.gson.reflect.TypeToken
-keep class * implements com.google.gson.TypeAdapter
-keep class * implements com.google.gson.JsonSerializer
-keep class * implements com.google.gson.JsonDeserializer

# ---------- 枚举：Gson / 反序列化按名字取值 ----------
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# ---------- WebView：自定义 WebViewClient / WebChromeClient 与 JS 桥按名字回调 ----------
-keep class android.webkit.** { *; }
-keep class * extends android.webkit.WebViewClient { *; }
-keep class * extends android.webkit.WebChromeClient { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# ---------- 构建配置 ----------
-keep class com.saki.videocut.BuildConfig { *; }

# ---------- 下载解析内核（动态加载）ABI ----------
# 更新版内核在 App 外编译，按未混淆的名字引用共享 API / 模型 / B站核心 / 第三方库；
# release 一旦改名或裁剪这些符号，动态加载 / 调用就会失败。
-keep class com.saki.videocut.kernel.api.** { *; }
-keep class com.saki.videocut.extract.Extractor { *; }
-keep interface com.saki.videocut.extract.Extractor { *; }
-keep class com.saki.videocut.extract.ImageTextExtractor { *; }
-keep interface com.saki.videocut.extract.ImageTextExtractor { *; }
-keep class com.saki.videocut.extract.ImageTextKernel { *; }
-keep interface com.saki.videocut.extract.ImageTextKernel { *; }
-keep class com.saki.videocut.extract.ImageTextError { *; }
-keep class com.saki.videocut.extract.ImageTextError$* { *; }
-keep class com.saki.videocut.extract.SourceRef { *; }
-keep class com.saki.videocut.extract.ExtractException { *; }
-keep class com.saki.videocut.extract.ExtractHttp { *; }
-keep class com.saki.videocut.extract.Resolved { *; }
-keep class com.saki.videocut.model.** { *; }
-keep class com.saki.videocut.bili.BiliApi { *; }
-keep class com.saki.videocut.bili.BiliApiImpl { *; }
-keep class com.saki.videocut.bili.BiliParser { *; }
-keep class com.saki.videocut.bili.BiliHttp { *; }
-keep class com.saki.videocut.bili.Wbi { *; }
-keep class com.saki.videocut.bili.ParsedRef { *; }
-keep class com.saki.videocut.bili.BiliException { *; }
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-keep class com.google.gson.** { *; }
-keep class kotlinx.coroutines.** { *; }
-keep class kotlin.** { *; }

# ---------- 直播平台共享 ABI（内核热更新）与直播存档 ----------
-keep class com.saki.videocut.live.LivePlatform { *; }
-keep class com.saki.videocut.live.LivePlatform$* { *; }
-keep class com.saki.videocut.live.LiveCapability { *; }
-keep class com.saki.videocut.live.LiveAuth { *; }
-keep class com.saki.videocut.live.LiveErrorCode { *; }
-keep class com.saki.videocut.live.LiveException { *; }
-keep class com.saki.videocut.live.LiveHttp { *; }
-keep class com.saki.videocut.live.LiveHttpKt { *; }
-keep class com.saki.videocut.live.LiveModelsKt { *; }
-keep class com.saki.videocut.live.LiveCard { *; }
-keep class com.saki.videocut.live.LiveRoom { *; }
-keep class com.saki.videocut.live.LiveStream { *; }
-keep class com.saki.videocut.live.LiveQuality { *; }
-keep class com.saki.videocut.live.LiveSession { *; }
-keep class com.saki.videocut.live.LivePage { *; }
-keep class com.saki.videocut.live.LiveAreaItem { *; }
-keep class com.saki.videocut.live.LiveAreaGroup { *; }
-keep class com.saki.videocut.live.LiveStore$LiveEntry { *; }
-keep class com.saki.videocut.live.m3u.** { *; }
