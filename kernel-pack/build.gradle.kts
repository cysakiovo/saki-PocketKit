import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val kernelProps = Properties().apply {
    rootProject.file("kernel/version.properties").inputStream().use { load(it) }
}
val kernelVersionCode = kernelProps.getProperty("versionCode", "1").trim().toInt()
val kernelVersionName = kernelProps.getProperty("versionName", "1.0.0").trim()

// 只负责把 :kernel 的实现类打成可独立加载 / 签名的 APK：
// 共享 API、OkHttp/Gson/协程/Kotlin 标准库等都由 App 父 classloader 提供，不随内核打包。
android {
    namespace = "com.saki.videocut.kernelpack"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.saki.videocut.kernelpack"
        minSdk = 24
        targetSdk = 35
        versionCode = kernelVersionCode
        versionName = kernelVersionName
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

// 排除 Kotlin 标准库：内核只引用父 classloader 中的实现，避免更新包无故变大
configurations.configureEach {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk7")
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk8")
}

dependencies {
    implementation(project(":kernel")) { isTransitive = false }
}
