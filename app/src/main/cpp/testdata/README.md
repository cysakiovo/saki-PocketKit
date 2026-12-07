# 原生主机测试数据

供 `enhance_golden_test`（主机侧，见 `app/src/main/cpp/enhance_golden_test.cpp`）使用。

## 文件

| 文件 | 说明 |
| --- | --- |
| `golden/upscale_32x32_x4.ppm` | 黄金帧：32x32 合成输入经 realesr-general-x4v3 推理后的 128x128 输出，P6（binary RGB，maxval 255） |
| `golden/input_32x32.ppm` | 生成黄金帧用的确定性合成输入（32x32），由 `fillInput()` 生成，仅供人工对照 |

黄金帧由 `bash tools/native-host/gen_golden.sh` 生成，生成后请连同 `input_32x32.ppm` 一起提交。

## 基线环境

- ncnn 20261020（与 `third_party/ncnn/arm64-v8a` 的 `NCNN_VERSION` 一致），主机版由 `tools/native-host/build_ncnn.sh` 构建
- SIMD 只保留 SSE2 基线（`build_ncnn.sh` 里显式关掉 AVX / AVX2 / AVX512），避免不同 CPU 走到不同 kernel
- CPU 后端、1 线程、不分块、关闭 fp16（见 `enhance_golden_test.cpp` 的 `runInference()`）

## 容差

`enhance_golden_test.cpp` 里的 `kGoldenMeanAbsTol = 1.0`、`kGoldenMaxAbsTol = 8.0`（每通道 0-255 的绝对误差）：
平均绝对误差 <= 1.0 且单通道最大绝对误差 <= 8 才算通过。
编译选项 / 编译器版本差异只会带来 1 个量化级以内的抖动；真实回归（缩放倍数、通道顺序、分块拼接、模型替换）
的平均绝对误差远大于 1。**不要为了让它过而放宽阈值。**

## 什么时候需要重新生成黄金帧

- 有意修改了推理链路：`realesrgan.cpp` / `enhance_core.cpp` 的 `upscale`、分块、缩放、通道顺序
- 更换了模型文件 `app/src/main/assets/enhance/realesr-general-x4v3/`
- 升级了 ncnn（`NCNN_VERSION`）

只是重构 / 注释 / 格式化时不需要重新生成；若 CI 挂了，先看差异图再决定。

## 怎么审 diff

PPM 是二进制，`git diff` 看不出内容，用 `tools/native-host/ppm2png.py`（纯标准库）渲染后再看：

```bash
python3 tools/native-host/ppm2png.py <旧.ppm> <旧.png>
python3 tools/native-host/ppm2png.py <新.ppm> <新.png>
python3 tools/native-host/ppm2png.py --diff <旧.ppm> <新.ppm> <diff.png>   # 差异灰度图，默认放大 8 倍
```

CI 在对比失败或黄金帧缺失时会自动上传 artifact `native-host-golden`（实际输出、黄金帧、输入、差异图的 PPM + PNG），
直接从 Actions 运行页下载即可，不用本地复现。
