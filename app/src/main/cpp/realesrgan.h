// realesr-general-x4v3 的精简推理实现（ncnn）。
//
// 参考 Real-ESRGAN-ncnn-vulkan (MIT) 的分块思路，但：
// - 输入输出都是裸 RGB888 缓冲，不依赖 webp / stb_image；
// - 预处理 / 后处理走 CPU（u8 <-> float /255），不使用自定义 Vulkan pipeline，
//   因此不需要 glslang 预编译 SPIR-V 头文件；
// - 模型固定 4x，分块边长 tile_size（0=不分块），重叠 tile_overlap（默认 16）。
#ifndef ENHANCE_REALESRGAN_H
#define ENHANCE_REALESRGAN_H

#include <string>

#include "net.h"

class RealESRGAN
{
public:
    // gpuid = -1 表示纯 CPU。
    // fp16 = true 时在 CPU 路径打开 ncnn 的 fp16 packed / storage / arithmetic（C3 实验性选项，默认 false，
    // 调用方需先用 ncnn::cpu_support_arm_asimdhp() 判断支持，并在 loadModel 里与 fp32 输出做误差比对）。
    // winograd = false 时关闭 ncnn 的 winograd 卷积（仅主机黄金帧测试诊断用，默认 true）。
    RealESRGAN(int gpuid, int num_threads, bool fp16 = false, bool winograd = true);

    // 读 modeldir/model.param + modeldir/model.bin；成功返回 0
    int load(const std::string& modeldir);

    // rgb_in: w*h*3 (RGB888, 行优先)；rgb_out: (w*4)*(h*4)*3
    int process(const unsigned char* rgb_in, int w, int h, unsigned char* rgb_out, int tile_size, int tile_overlap) const;

    bool usesVulkan() const
    {
        return vkdev != 0;
    }

private:
    ncnn::VulkanDevice* vkdev;
    int num_threads;
    ncnn::Net net;
};

#endif // ENHANCE_REALESRGAN_H
