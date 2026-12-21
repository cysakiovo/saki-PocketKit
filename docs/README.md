# 文档索引

仓库文档按「给谁看」分三类：使用者教程、开发者手册、记录与校验。仓库首页 [README.md](../README.md) 是精简版。

## 面向使用者

| 文档 | 内容 | 什么时候读 |
| --- | --- | --- |
| [user-guide.md](user-guide.md) | 四个模式（VideoCut 视频 / FileGet 文件 / Livehub 直播 / PicLab 图片）的用法，每个模式分「能做什么 / 怎么用 / 当前版本边界」 | 想弄清某个功能怎么用 |
| [screenshots/README.md](screenshots/README.md) | 截图清单与尺寸 / 命名约定（图片待补） | 要补截图或改截图引用 |

## 面向开发者

| 文档 | 内容 | 什么时候读 |
| --- | --- | --- |
| [developer-guide.md](developer-guide.md) | 环境要求、目录结构、构建、测试、原生层、补帧增强、更新与签名、发布命令、入库二进制、版本记录 | 改代码、重新打包、发布更新 |
| [DOWNLOAD-KERNEL.md](DOWNLOAD-KERNEL.md) | 下载解析内核的模块、更新校验、签名密钥与发布流程 | 改解析器、发内核、排查内核更新 |
| [../CONTRIBUTING.md](../CONTRIBUTING.md) | 贡献方式与提交约定 | 提 issue / PR 之前 |
| [../DECISIONS.md](../DECISIONS.md) | 关键取舍记录（编号 D-xx） | 想知道「为什么这样做」 |

## 记录与校验

| 文件 | 内容 |
| --- | --- |
| [enhance-benchmarks.md](enhance-benchmarks.md) | 补帧 / 超分 CPU 推理微基准记录（设备 / 线程数 / fp16） |
| [binaries.sha256](binaries.sha256) | 入库二进制 SHA-256 清单，由 `tools/verify_binaries.sh --update` 生成 |
| [../THIRD_PARTY_LICENSES.md](../THIRD_PARTY_LICENSES.md) | 第三方许可汇总 |
| [BORROWED.md](BORROWED.md) | 迁入与参考来源登记（来源 URL / commit / SPDX / 复制的文件 / 本仓库路径 / 改动说明） |
