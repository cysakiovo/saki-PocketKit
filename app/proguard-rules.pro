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
