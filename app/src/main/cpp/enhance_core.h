// 补帧 / 超分核心逻辑（与 JNI 无关，主机侧测试直接复用本文件）。
//
// 约定：
// - 所有帧缓冲都是 RGB888（每像素 3 字节、行优先、w*h*3 字节）的裸指针，
//   由调用方（Java 侧 direct ByteBuffer / 主机侧 vector）分配并复用。
// - 全部方法同步阻塞，内部用一把全局 std::mutex 保护。
#ifndef ENHANCE_CORE_H
#define ENHANCE_CORE_H

#include <stdint.h>

#include <string>

namespace enhance {

enum Kind
{
    KIND_RIFE = 1,
    KIND_UPSCALE = 2
};

enum Backend
{
    BACKEND_NONE = 0,
    BACKEND_VULKAN = 1,
    BACKEND_CPU = 2
};

// modelDir 下的固定子目录名，与 EnhanceNative.kt / assets/enhance 保持一致
extern const char* const RIFE_SUBDIR;    // "rife-v4.6"
extern const char* const UPSCALE_SUBDIR; // "realesr-general-x4v3"

// 创建 ncnn Vulkan GPU 实例；Vulkan 不可用也返回 true（后续走 CPU）。
// 只有 so 本身不可用（ncnn 异常）才返回 false。
bool init();

// kind=1 读 modelDir/rife-v4.6/flownet.param|.bin；kind=2 读 modelDir/realesr-general-x4v3/model.param|.bin。
// useVulkan=true 且 GPU 实例可用时先用 Vulkan 加载并跑一帧自检，自检失败自动回退 CPU。
bool loadModel(int kind, const std::string& modelDir, bool useVulkan);

// 该模型当前真实后端（BACKEND_*）
int backend(int kind);

// CPU 推理线程数（<=0 忽略）
void setThreads(int n);

// 超分分块边长（像素，0=不分块），重叠固定 16
void setTileSize(int px);

// RIFE 补帧：t in [0,1]，t<=0 输出 a，t>=1 输出 b；w/h 任意（含奇数），内部 pad 到 32 的倍数再裁回。
bool interpolate(const uint8_t* a, const uint8_t* b, float t, uint8_t* out, int w, int h);

// 超分：模型固定 4x，输出 round(w*scale) x round(h*scale)。
bool upscale(const uint8_t* src, int w, int h, float scale, uint8_t* out);

// 释放模型与显存；kind=0 表示全部
void release(int kind);

// 工具：双线性缩放（RGB888），供 upscale 的 4x -> 目标尺寸使用，主机测试也用它做对照
void resizeBilinear(const uint8_t* src, int sw, int sh, uint8_t* dst, int dw, int dh);

} // namespace enhance

#endif // ENHANCE_CORE_H
