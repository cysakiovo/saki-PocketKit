import java.util.Properties

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

val kernelProps = Properties().apply {
    file("version.properties").inputStream().use { load(it) }
}
val kernelVersionCode = kernelProps.getProperty("versionCode", "1").trim().toInt()
val kernelVersionName = kernelProps.getProperty("versionName", "1.0.0").trim()
val kernelApiVersion = kernelProps.getProperty("apiVersion", "1").trim().toInt()
val kernelMinAppVersionCode = kernelProps.getProperty("minAppVersionCode", "6").trim().toInt()

android {
    // BuildConfig 落在 impl 包内：更新版内核作为独立 DEX 加载时，自己的 BuildConfig 也随子 classloader 走
    namespace = "com.saki.videocut.kernel.impl"
    compileSdk = 35

    defaultConfig {
        minSdk = 24
        buildConfigField("String", "KERNEL_VERSION_NAME", "\"$kernelVersionName\"")
        buildConfigField("int", "KERNEL_VERSION_CODE", "$kernelVersionCode")
        buildConfigField("int", "KERNEL_API_VERSION", "$kernelApiVersion")
        buildConfigField("int", "KERNEL_MIN_APP_VERSION_CODE", "$kernelMinAppVersionCode")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        buildConfig = true
    }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    // 全部由 App 父 classloader 提供；内核独立打包时不带这些实现
    compileOnly(project(":kernel-api"))
    compileOnly("com.squareup.okhttp3:okhttp:4.12.0")
    compileOnly("com.google.code.gson:gson:2.15.0")
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    testImplementation(project(":kernel-api"))
    testImplementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("com.google.code.gson:gson:2.15.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    testImplementation("junit:junit:4.13.2")
}
