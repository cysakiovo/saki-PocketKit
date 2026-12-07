// realesr-general-x4v3 精简推理实现（ncnn），RGB888 裸缓冲进出，tile + 重叠 16。
#include "realesrgan.h"

#include <algorithm>
#include <string>

#include "gpu.h"
#include "mat.h"
#include "net.h"

#include "enhance_log.h"

namespace {

const int kUpscaleFactor = 4;

} // namespace

RealESRGAN::RealESRGAN(int gpuid, int _num_threads, bool fp16, bool winograd)
    : vkdev(0), num_threads(_num_threads)
{
    vkdev = gpuid == -1 ? 0 : ncnn::get_gpu_device(gpuid);

    // C3：CPU 路径的 fp16 只由构造参数决定（默认 false，与 C3 之前逐项一致）；
    // Vulkan 路径沿用原先的设置（packed / storage 跟随设备，arithmetic 保持 false）。
    const bool cpuFp16 = fp16 && !vkdev;

    net.opt.num_threads = num_threads;
    net.opt.use_winograd_convolution = winograd;
    net.opt.use_vulkan_compute = vkdev ? true : false;
    net.opt.use_fp16_packed = (vkdev || cpuFp16) ? true : false;
    net.opt.use_fp16_storage = (vkdev || cpuFp16) ? true : false;
    net.opt.use_fp16_arithmetic = cpuFp16 ? true : false;
    net.opt.use_int8_storage = true;

    if (vkdev)
        net.set_vulkan_device(vkdev);
}

int RealESRGAN::load(const std::string& modeldir)
{
    const std::string parampath = modeldir + "/model.param";
    const std::string binpath = modeldir + "/model.bin";

    int ret = net.load_param(parampath.c_str());
    if (ret != 0)
    {
        ENHANCE_LOGE("realesrgan: load_param failed (%d) %s", ret, parampath.c_str());
        return -1;
    }

    ret = net.load_model(binpath.c_str());
    if (ret != 0)
    {
        ENHANCE_LOGE("realesrgan: load_model failed (%d) %s", ret, binpath.c_str());
        return -2;
    }

    return 0;
}

int RealESRGAN::process(const unsigned char* rgb_in, int w, int h, unsigned char* rgb_out, int tile_size, int tile_overlap) const
{
    if (!rgb_in || !rgb_out || w <= 0 || h <= 0)
    {
        ENHANCE_LOGE("realesrgan: invalid args w=%d h=%d", w, h);
        return -1;
    }

    if (tile_overlap < 0)
        tile_overlap = 0;

    const int ow = w * kUpscaleFactor;

    // tile_size <= 0 或大于图像时不分块
    const int tile_w = (tile_size > 0 && tile_size < w) ? tile_size : w;
    const int tile_h = (tile_size > 0 && tile_size < h) ? tile_size : h;
    const int xtiles = (w + tile_w - 1) / tile_w;
    const int ytiles = (h + tile_h - 1) / tile_h;

    for (int yi = 0; yi < ytiles; yi++)
    {
        const int y0 = yi * tile_h;
        const int y1 = std::min(y0 + tile_h, h);
        // 四周外扩 overlap 取 context，并 clamp 到图内
        const int y0p = std::max(y0 - tile_overlap, 0);
        const int y1p = std::min(y1 + tile_overlap, h);

        for (int xi = 0; xi < xtiles; xi++)
        {
            const int x0 = xi * tile_w;
            const int x1 = std::min(x0 + tile_w, w);
            const int x0p = std::max(x0 - tile_overlap, 0);
            const int x1p = std::min(x1 + tile_overlap, w);

            const int tw = x1p - x0p;
            const int th = y1p - y0p;

            // CPU 预处理：RGB888 u8 -> planar float [0,1]
            ncnn::Mat in(tw, th, 3);
            for (int q = 0; q < 3; q++)
            {
                float* ptr = in.channel(q);
                for (int y = 0; y < th; y++)
                {
                    const unsigned char* row = rgb_in + ((size_t)(y0p + y) * w + x0p) * 3;
                    for (int x = 0; x < tw; x++)
                        ptr[y * tw + x] = row[x * 3 + q] / 255.f;
                }
            }

            ncnn::Mat out;
            {
                ncnn::Extractor ex = net.create_extractor();
                ex.input("in0", in);
                const int ret = ex.extract("out0", out);
                if (ret != 0)
                {
                    ENHANCE_LOGE("realesrgan: extract failed (%d) tile %d,%d", ret, xi, yi);
                    return -2;
                }
            }

            if (out.w != tw * kUpscaleFactor || out.h != th * kUpscaleFactor || out.c != 3)
            {
                ENHANCE_LOGE("realesrgan: unexpected output %dx%dx%d for tile %dx%d", out.w, out.h, out.c, tw, th);
                return -3;
            }

            // 规范化输出：CPU 恒为 float32/elempack=1；Vulkan 下可能是 packed 或 fp16
            ncnn::Mat out_plain;
            const ncnn::Mat* outp = &out;
            if (out.elempack != 1)
            {
                ncnn::Mat unpacked;
                ncnn::convert_packing(out, unpacked, 1, net.opt);
                if (unpacked.elemsize != 4u)
                    ncnn::cast_float16_to_float32(unpacked, out_plain, net.opt);
                else
                    out_plain = unpacked;
                outp = &out_plain;
            }
            else if (out.elemsize != 4u)
            {
                ncnn::cast_float16_to_float32(out, out_plain, net.opt);
                outp = &out_plain;
            }

            if (outp->elemsize != 4u || outp->elempack != 1 || outp->c != 3)
            {
                ENHANCE_LOGE("realesrgan: unsupported output elemsize=%zu elempack=%d c=%d", outp->elemsize, outp->elempack, outp->c);
                return -4;
            }

            // 只回写不重叠的内部区域；必须按输出像素遍历，覆盖 4x4 全部像素
            const int ox0 = x0 * kUpscaleFactor;
            const int ox1 = x1 * kUpscaleFactor;
            const int oy0 = y0 * kUpscaleFactor;
            const int oy1 = y1 * kUpscaleFactor;
            const int sx0 = x0p * kUpscaleFactor;
            const int sy0 = y0p * kUpscaleFactor;
            for (int q = 0; q < 3; q++)
            {
                const float* ptr = outp->channel(q);
                for (int oy = oy0; oy < oy1; oy++)
                {
                    const float* src = ptr + (size_t)(oy - sy0) * outp->w + (ox0 - sx0);
                    unsigned char* dst = rgb_out + ((size_t)oy * ow + ox0) * 3 + q;
                    for (int ox = ox0; ox < ox1; ox++)
                    {
                        float v = *src++ * 255.f + 0.5f;
                        if (!(v >= 0.f))
                            v = 0.f;
                        else if (v > 255.f)
                            v = 255.f;
                        *dst = (unsigned char)v;
                        dst += 3;
                    }
                }
            }
        }
    }

    return 0;
}
