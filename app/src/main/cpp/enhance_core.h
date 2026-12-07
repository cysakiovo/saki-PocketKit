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

// CPU 推理线程数：n > 0 表示手动指定；n <= 0 表示回到「自动」（按物理大核数规划）。
// 两种取值都在下一次 loadModel 生效（模型构造时固化）。
void setThreads(int n);

// 下一次 loadModel 实际会用的线程数（手动值或自动规划值），仅用于 UI 展示 / 日志。
int effectiveThreads();

// 检测到的逻辑核数（ncnn get_cpu_count）。仅用于给 UI 的手动线程选项提供上限 N：
// 「自动 / 1..N」。接口不可用（如非 Android 主机）时返回 0。
int detectedCores();

// ---- C3：线程规划 / 异构判定 / fp16 阈值（纯函数，Kotlin 侧 enhance/EnhanceTuning.kt 同步实现同一规则）----

// 线程数下限：1（单核或接口返回异常值时保底）。
extern const int kMinThreads;
// 线程数上限：8。ncnn 单层按输出通道 / 空间维并行，超过 8 线程后调度与 cache 争用收益递减，
// 且小核参与时会被大核拖慢；大核数超过 8 的设备（目前没有主流 SoC）按 8 截断。
extern const int kMaxThreads;
// get_physical_big_cpu_count() 不可用（<=0）时的回落值，与 C3 之前的固定值保持一致。
extern const int kFallbackThreads;

// 自动线程规划：
//   base = physicalBigCores > 0 ? physicalBigCores : kFallbackThreads
//   logicalCores > 0 时 base 不超过 logicalCores
//   结果 clamp 到 [kMinThreads, kMaxThreads]
int planThreads(int physicalBigCores, int logicalCores);

// 大小核异构判定：物理大核数与物理小核数都 > 0 才算异构（调用 set_cpu_powersave(2) 偏向大核）。
bool isHeterogeneous(int physicalBigCores, int physicalLittleCores);

// fp16 与 fp32 输出误差阈值（单位：8bit 灰阶，0..255）。
// 均值阈值：fp16 有效位 11bit，单层相对误差约 1e-3，realesr-general-x4v3 约 20+ 层卷积累加后
//           相对误差量级 1e-2，折算到 0..255 约 2.5；取 2.0 作为上限（≈0.8% 灰阶，肉眼不可辨）。
// 最大值阈值：单像素单通道允许的绝对误差上限，取 16（≈6% 灰阶）。fp16 路径真正坏掉时
//           （中间 blob 被当成 fp32 读、溢出成 inf/nan）误差会远大于 16，能被稳定抓住。
extern const double kFp16MeanAbsTol;
extern const double kFp16MaxAbsTol;

// fp16 输出是否在阈值内：meanAbsDiff <= kFp16MeanAbsTol 且 maxAbsDiff <= kFp16MaxAbsTol。
// NaN / 负数一律判为超阈值（回退）。
bool fp16WithinTolerance(double meanAbsDiff, double maxAbsDiff);

// CPU 是否支持 ARMv8.2 半精度（ncnn::cpu_support_arm_asimdhp）。
bool fp16Supported();

// 开关 CPU fp16（实验性，默认 false）。不支持时强制置 false。
// 下一次 loadModel 生效；loadModel 里若 fp16 输出超阈值会自动回退并置 g_fp16=false。
void setFp16(bool on);

// 主机黄金帧测试用：是否允许 ncnn 的 winograd 卷积（默认 true，与 App 现有行为完全一致）。
// false 时下一次 loadModel 构造 RealESRGAN 会把 net.opt.use_winograd_convolution 关掉。
void setWinograd(bool on);

// 当前 fp16 是否生效（请求开启 && CPU 支持 && 未被自动回退）。
bool fp16Enabled();

// 最近一次 loadModel 是否因误差超阈值把 fp16 回退到了 fp32（UI 据此提示）。
bool fp16FallbackTriggered();

// 清除「已回退」标记（用户看过提示或重新打开开关后调用）。
void clearFp16Fallback();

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

// 面积平均（box）缩小；任一轴放大时退回 resizeBilinear。
void resizeArea(const uint8_t* src, int sw, int sh, uint8_t* dst, int dw, int dh);

} // namespace enhance

#endif // ENHANCE_CORE_H
