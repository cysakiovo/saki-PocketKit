// 统一日志：Android 走 logcat（tag = EnhanceNative），主机侧走 stderr。
#ifndef ENHANCE_LOG_H
#define ENHANCE_LOG_H

#if defined(__ANDROID__)

#include <android/log.h>

#define ENHANCE_LOGI(...) __android_log_print(ANDROID_LOG_INFO, "EnhanceNative", __VA_ARGS__)
#define ENHANCE_LOGW(...) __android_log_print(ANDROID_LOG_WARN, "EnhanceNative", __VA_ARGS__)
#define ENHANCE_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "EnhanceNative", __VA_ARGS__)

#else

#include <stdio.h>

#define ENHANCE_LOGI(...) do { fprintf(stderr, "[EnhanceNative][I] " __VA_ARGS__); fprintf(stderr, "\n"); } while (0)
#define ENHANCE_LOGW(...) do { fprintf(stderr, "[EnhanceNative][W] " __VA_ARGS__); fprintf(stderr, "\n"); } while (0)
#define ENHANCE_LOGE(...) do { fprintf(stderr, "[EnhanceNative][E] " __VA_ARGS__); fprintf(stderr, "\n"); } while (0)

#endif

#endif // ENHANCE_LOG_H
