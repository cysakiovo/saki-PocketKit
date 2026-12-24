import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// ---- 本地密钥（不进仓库）：优先 local.properties，其次环境变量 ----
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun secret(key: String, env: String): String? =
    (localProps.getProperty(key) ?: System.getenv(env))?.trim()?.takeIf { it.isNotEmpty() }

// ---- 应用内更新主机：gradle.properties 里的 update.host ----
val updateHost: String = ((project.findProperty("update.host") as String?) ?: "").trim()
// 协议：自建 nginx 用 http，对象存储用 https
val updateScheme: String = ((project.findProperty("update.scheme") as String?) ?: "http").trim().ifEmpty { "http" }

// ---- OAuth 公开客户端配置（YouTube=Google，Twitch） ----
// 优先 local.properties，其次 CI 环境变量；不进仓库。未配置时对应 OAuth 入口隐藏。
// 注意：这些值会被打进 APK，无法保密，按公开客户端处理；Google 需 TV/Limited-Input 客户端。
val googleOAuthClientId: String = secret("googleOAuthClientId", "GOOGLE_OAUTH_CLIENT_ID") ?: ""
val googleOAuthClientSecret: String = secret("googleOAuthClientSecret", "GOOGLE_OAUTH_CLIENT_SECRET") ?: ""
val twitchOAuthClientId: String = secret("twitchOAuthClientId", "TWITCH_OAUTH_CLIENT_ID") ?: ""

fun buildConfigString(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

/**
 * 生成 network_security_config.xml：
 * base-config 一律禁止明文（cleartextTrafficPermitted="false"），
 * 只有 app/cleartext-hosts.txt 里列出的主机（腾讯/搜狐/爱奇艺/优酷的 http 解析接口、
 * 直播线路的 http 域名）和更新主机（gradle.properties 的 update.host）单独开 domain-config 放行 http。
 * `*.example.com` 表示包含子域。清单是唯一来源，不要再在 res/xml 里手写同名配置。
 */
abstract class GenerateNetworkSecurityConfig : DefaultTask() {
    @get:Input
    abstract val host: Property<String>

    /** 明文白名单清单：app/cleartext-hosts.txt，一行一个主机，# 开头是注释。 */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val cleartextHostsFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val h = host.get()
        val cleartextHosts = cleartextHostsFile.get().asFile.readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
        // 清单一行一个主机；`*.example.com` 表示包含所有子域（includeSubdomains=true）。
        // 同一主机既有精确项又有通配项时以「包含子域」为准，避免生成重复 domain。
        val domains = LinkedHashMap<String, Boolean>()
        if (h.isNotEmpty() && h != "update.example.invalid") domains[h] = false
        for (raw in cleartextHosts) {
            val subdomains = raw.startsWith("*.")
            val d = if (subdomains) raw.removePrefix("*.") else raw
            require(d.isNotBlank() && d.none { it.isWhitespace() || it == '/' || it == ':' }) {
                "cleartext-hosts.txt 非法主机：$raw"
            }
            domains[d] = (domains[d] ?: false) || subdomains
        }
        val domainConfigs = domains.entries.joinToString("") { (d, subdomains) ->
            "    <domain-config cleartextTrafficPermitted=\"true\">\n" +
                "        <domain includeSubdomains=\"$subdomains\">$d</domain>\n" +
                "    </domain-config>\n"
        }
        val xml = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            append("<!-- 由 app/build.gradle.kts 自动生成；明文白名单来自 app/cleartext-hosts.txt，更新主机来自 gradle.properties 的 update.host -->\n")
            append("<network-security-config>\n")
            append("    <base-config cleartextTrafficPermitted=\"false\">\n")
            append("        <trust-anchors>\n")
            append("            <certificates src=\"system\" />\n")
            append("        </trust-anchors>\n")
            append("    </base-config>\n")
            append(domainConfigs)
            append("</network-security-config>\n")
        }
        val dir = outputDir.get().asFile.resolve("xml")
        dir.mkdirs()
        dir.resolve("network_security_config.xml").writeText(xml)
    }
}

android {
    namespace = "com.saki.videocut"
    compileSdk = 35
    // 补帧 / 超分原生模块（libenhance.so：ncnn + RIFE v4.6 + Real-ESRGAN）
    ndkVersion = "26.1.10909125"

    defaultConfig {
        // 2.0.0 起安装标识改为 com.saki.pocketkit（品牌统一 saki-PocketKit）；
        // namespace 仍是 com.saki.videocut，Kotlin 包名与安装标识解耦，源码目录不用搬。
        // 与旧包名（com.saki.videocut）互不覆盖：必须卸载旧版后重装，
        // 旧版的历史 / 下载 / 外观 / SESSDATA 不会迁移。
        applicationId = "com.saki.pocketkit"
        minSdk = 24
        targetSdk = 35
        // 2.0.0：换安装标识，版本号从 1 重新计（旧包名的 21 不再对齐）。
        versionCode = 12
        versionName = "2.4.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "UPDATE_HOST", "\"$updateHost\"")
        buildConfigField("String", "UPDATE_SCHEME", "\"$updateScheme\"")
        buildConfigField("String", "GOOGLE_OAUTH_CLIENT_ID", buildConfigString(googleOAuthClientId))
        buildConfigField("String", "GOOGLE_OAUTH_CLIENT_SECRET", buildConfigString(googleOAuthClientSecret))
        buildConfigField("String", "TWITCH_OAUTH_CLIENT_ID", buildConfigString(twitchOAuthClientId))

        ndk {
            // 预编译 ncnn 只带了 arm64-v8a
            abiFilters += listOf("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                // debug 构建默认 -O0，推理会慢到不可用，这里强制开优化
                cppFlags += "-O2"
                // Vulkan 真机路径尚未验证；先完全跳过 GPU 初始化，避免 native 崩溃绕过 CPU 回退。
                // 验证具体设备后可将 ENHANCE_ENABLE_VULKAN 改为 ON 重新验证。
                arguments += "-DENHANCE_ENABLE_VULKAN=OFF"
                // 不把 libvulkan.so 写进 DT_NEEDED：没有 Vulkan 驱动的机型也能加载库。
                arguments += "-DENHANCE_LINK_VULKAN=OFF"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        create("release") {
            val store = secret("release.storeFile", "SAKI_KEYSTORE_PATH")
            if (store != null) {
                storeFile = rootProject.file(store)
                storePassword = secret("release.storePassword", "SAKI_KEYSTORE_PASSWORD")
                keyAlias = secret("release.keyAlias", "SAKI_KEY_ALIAS")
                keyPassword = secret("release.keyPassword", "SAKI_KEY_PASSWORD")
            }
        }
        // 固定调试签名（2026-12-09）：AGP 在全新 CI runner 上找不到 debug.keystore 时会自动生成
        // 一把随机调试密钥，导致每次构建产出的 APK 签名都不同 —— 用户无法覆盖安装，更新检查也会
        // 报「签名不同，需卸载后重装」。ci/debug.keystore 是专用测试密钥（口令 android，不是发布
        // 密钥），提交进仓库以保证任何机器构建出的 debug/beta 包签名一致、可复现。
        getByName("debug") {
            val ciDebug = rootProject.file("ci/debug.keystore")
            if (ciDebug.exists()) {
                storeFile = ciDebug
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        debug { isMinifyEnabled = false }
        // 测试包（./gradlew :app:assembleBeta）：独立包名 com.saki.videocut.beta，
        // 可与正式包同机共存；不混淆、debug 签名，仅用于验收，不参与发布。
        create("beta") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".beta"
            versionNameSuffix = "-beta"
            // 依赖的库模块只有 debug / release 两档（:kernel-api / :kernel）：beta 需要显式回落，否则解析不到变体
            matchingFallbacks += listOf("debug")
        }
        release {
            // A4：发布包开启代码混淆与资源压缩（只配置，不切换签名）
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            val sc = signingConfigs.getByName("release")
            if (sc.storeFile != null) signingConfig = sc
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf(
            "-opt-in=androidx.media3.common.util.UnstableApi",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
            "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi",
            "-opt-in=androidx.compose.animation.ExperimentalAnimationApi"
        )
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    testOptions { unitTests.isReturnDefaultValues = true }
}

androidComponents {
    onVariants { variant ->
        val task = project.tasks.register<GenerateNetworkSecurityConfig>(
            "generate" + variant.name.replaceFirstChar { it.uppercase() } + "NetworkSecurityConfig"
        ) {
            host.set(updateHost)
            cleartextHostsFile.set(layout.projectDirectory.file("cleartext-hosts.txt"))
            outputDir.set(layout.buildDirectory.dir("generated/res/nsc/" + variant.name))
        }
        variant.sources.res?.addGeneratedSourceDirectory(task, GenerateNetworkSecurityConfig::outputDir)
    }
}

dependencies {
    implementation(project(":kernel-api"))
    implementation(project(":kernel"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.media3:media3-transformer:1.5.1")
    implementation("androidx.media3:media3-effect:1.5.1")
    implementation("androidx.media3:media3-common:1.5.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("com.google.zxing:core:3.5.3") // v1.9.0: B站扫码登录本地画二维码（Apache-2.0，不申请相机权限）
    implementation("androidx.core:core-splashscreen:1.0.1") // H4: 系统开屏兼容，minSdk 24 靠它回落
    // [SPIKE] feature:photo 迁移所需
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.10.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
