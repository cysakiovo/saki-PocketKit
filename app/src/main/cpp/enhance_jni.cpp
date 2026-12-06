// JNI 胶水层：只做参数校验 + direct ByteBuffer 取指针，业务逻辑全在 enhance_core.cpp。
#include <jni.h>

#include <cmath>
#include <cstddef>
#include <cstdint>
#include <string>

#include "enhance_core.h"
#include "enhance_log.h"

namespace {

// 取 direct ByteBuffer 的地址，并校验 capacity >= needBytes
bool getDirect(JNIEnv* env, jobject buf, const char* name, size_t needBytes, uint8_t** outPtr)
{
    if (buf == 0)
    {
        ENHANCE_LOGE("jni: %s buffer is null", name);
        return false;
    }

    void* addr = env->GetDirectBufferAddress(buf);
    const jlong cap = env->GetDirectBufferCapacity(buf);
    if (addr == 0 || cap < 0)
    {
        ENHANCE_LOGE("jni: %s is not a direct ByteBuffer", name);
        return false;
    }

    if ((size_t)cap < needBytes)
    {
        ENHANCE_LOGE("jni: %s capacity %lld < required %zu", name, (long long)cap, needBytes);
        return false;
    }

    *outPtr = (uint8_t*)addr;
    return true;
}

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL Java_com_saki_videocut_enhance_EnhanceNative_nativeInit(JNIEnv*, jclass)
{
    return enhance::init() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_saki_videocut_enhance_EnhanceNative_loadModel(JNIEnv* env, jclass, jint kind, jstring modelDir, jboolean useVulkan)
{
    if (modelDir == 0)
    {
        ENHANCE_LOGE("jni: loadModel modelDir is null");
        return JNI_FALSE;
    }

    const char* dir = env->GetStringUTFChars(modelDir, 0);
    if (dir == 0)
    {
        ENHANCE_LOGE("jni: loadModel GetStringUTFChars failed");
        return JNI_FALSE;
    }

    const std::string modelDirStr(dir);
    env->ReleaseStringUTFChars(modelDir, dir);

    return enhance::loadModel((int)kind, modelDirStr, useVulkan == JNI_TRUE) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL Java_com_saki_videocut_enhance_EnhanceNative_backend(JNIEnv*, jclass, jint kind)
{
    return (jint)enhance::backend((int)kind);
}

JNIEXPORT void JNICALL Java_com_saki_videocut_enhance_EnhanceNative_setThreads(JNIEnv*, jclass, jint n)
{
    enhance::setThreads((int)n);
}

JNIEXPORT void JNICALL Java_com_saki_videocut_enhance_EnhanceNative_setTileSize(JNIEnv*, jclass, jint px)
{
    enhance::setTileSize((int)px);
}

// ---- C3：线程规划展示 + CPU fp16 开关（实验性，默认关闭）----

JNIEXPORT jint JNICALL Java_com_saki_videocut_enhance_EnhanceNative_effectiveThreads(JNIEnv*, jclass)
{
    return (jint)enhance::effectiveThreads();
}

JNIEXPORT jint JNICALL Java_com_saki_videocut_enhance_EnhanceNative_detectedCores(JNIEnv*, jclass)
{
    return (jint)enhance::detectedCores();
}

JNIEXPORT jboolean JNICALL Java_com_saki_videocut_enhance_EnhanceNative_fp16Supported(JNIEnv*, jclass)
{
    return enhance::fp16Supported() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_saki_videocut_enhance_EnhanceNative_setFp16(JNIEnv*, jclass, jboolean on)
{
    enhance::setFp16(on == JNI_TRUE);
}

JNIEXPORT jboolean JNICALL Java_com_saki_videocut_enhance_EnhanceNative_fp16Enabled(JNIEnv*, jclass)
{
    return enhance::fp16Enabled() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_saki_videocut_enhance_EnhanceNative_fp16FallbackTriggered(JNIEnv*, jclass)
{
    return enhance::fp16FallbackTriggered() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_saki_videocut_enhance_EnhanceNative_clearFp16Fallback(JNIEnv*, jclass)
{
    enhance::clearFp16Fallback();
}

JNIEXPORT jboolean JNICALL Java_com_saki_videocut_enhance_EnhanceNative_interpolate(JNIEnv* env, jclass, jobject a, jobject b, jfloat t, jobject out, jint w, jint h)
{
    if (w <= 0 || h <= 0)
    {
        ENHANCE_LOGE("jni: interpolate bad size %dx%d", (int)w, (int)h);
        return JNI_FALSE;
    }

    const size_t need = (size_t)w * (size_t)h * 3;

    uint8_t* pa = 0;
    uint8_t* pb = 0;
    uint8_t* po = 0;
    if (!getDirect(env, a, "a", need, &pa))
        return JNI_FALSE;
    if (!getDirect(env, b, "b", need, &pb))
        return JNI_FALSE;
    if (!getDirect(env, out, "out", need, &po))
        return JNI_FALSE;

    return enhance::interpolate(pa, pb, (float)t, po, (int)w, (int)h) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_saki_videocut_enhance_EnhanceNative_upscale(JNIEnv* env, jclass, jobject src, jint w, jint h, jfloat scale, jobject out)
{
    if (w <= 0 || h <= 0 || !(scale > 0.f))
    {
        ENHANCE_LOGE("jni: upscale bad args %dx%d scale=%f", (int)w, (int)h, (double)scale);
        return JNI_FALSE;
    }

    const size_t ow = (size_t)std::lround((double)w * (double)scale);
    const size_t oh = (size_t)std::lround((double)h * (double)scale);
    if (ow == 0 || oh == 0)
    {
        ENHANCE_LOGE("jni: upscale bad output size %zux%zu", ow, oh);
        return JNI_FALSE;
    }

    const size_t needSrc = (size_t)w * (size_t)h * 3;
    const size_t needOut = ow * oh * 3;

    uint8_t* ps = 0;
    uint8_t* po = 0;
    if (!getDirect(env, src, "src", needSrc, &ps))
        return JNI_FALSE;
    if (!getDirect(env, out, "out", needOut, &po))
        return JNI_FALSE;

    return enhance::upscale(ps, (int)w, (int)h, (float)scale, po) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_saki_videocut_enhance_EnhanceNative_release(JNIEnv*, jclass, jint kind)
{
    enhance::release((int)kind);
}

} // extern "C"
