#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""检查 release mapping 中下载解析内核的共享 ABI 类未被 R8 改名 / 裁剪。

用法: python3 tools/check_kernel_abi.py [mapping.txt]
动态内核（独立 DEX）按未混淆名字引用 app 里的共享类；这些类一旦被改名，更新内核会加载失败。
"""
import sys
from pathlib import Path

REQUIRED = [
    "com.saki.videocut.kernel.api.ExtractorKernel",
    "com.saki.videocut.kernel.api.KernelRuntime",
    "com.saki.videocut.kernel.api.KernelApi",
    "com.saki.videocut.extract.Extractor",
    "com.saki.videocut.extract.ImageTextExtractor",
    "com.saki.videocut.extract.ImageTextKernel",
    "com.saki.videocut.extract.ImageTextError",
    "com.saki.videocut.extract.SourceRef",
    "com.saki.videocut.extract.ExtractException",
    "com.saki.videocut.extract.ExtractHttp",
    "com.saki.videocut.extract.Resolved",
    "com.saki.videocut.model.Platform",
    "com.saki.videocut.model.VideoInfo",
    "com.saki.videocut.model.VideoPage",
    "com.saki.videocut.model.PlayResult",
    "com.saki.videocut.model.MediaStream",
    "com.saki.videocut.model.ImageTextPost",
    "com.saki.videocut.model.ImageTextImage",
    "com.saki.videocut.model.QualityOption",
    "com.saki.videocut.bili.BiliApi",
    "com.saki.videocut.bili.BiliParser",
    "com.saki.videocut.bili.BiliHttp",
    "com.saki.videocut.bili.Wbi",
    "com.saki.videocut.live.LivePlatform",
    "com.saki.videocut.live.LiveCapability",
    "com.saki.videocut.live.LiveAuth",
    "com.saki.videocut.live.LiveErrorCode",
    "com.saki.videocut.live.LiveException",
    "com.saki.videocut.live.LiveHttp",
    "com.saki.videocut.live.LiveHttpKt",
    "com.saki.videocut.live.LiveModelsKt",
    "com.saki.videocut.live.LiveCard",
    "com.saki.videocut.live.LiveRoom",
    "com.saki.videocut.live.LiveStream",
    "com.saki.videocut.live.LiveQuality",
    "com.saki.videocut.live.LiveSession",
    "com.saki.videocut.live.LivePage",
    "com.saki.videocut.live.LiveAreaItem",
    "com.saki.videocut.live.LiveAreaGroup",
]

def main():
    path = Path(sys.argv[1] if len(sys.argv) > 1 else "app/build/outputs/mapping/release/mapping.txt")
    if not path.is_file():
        print("mapping 不存在:", path)
        return 2
    names = {}
    for line in path.read_text().splitlines():
        if line and not line.startswith(" ") and " -> " in line and line.endswith(":"):
            orig, _, rest = line.partition(" -> ")
            names[orig.strip()] = rest[:-1].strip()
    bad = []
    for cls in REQUIRED:
        mapped = names.get(cls)
        if mapped is None:
            bad.append((cls, "MISSING"))
        elif mapped != cls:
            bad.append((cls, mapped))
    if bad:
        print("内核 ABI 检查失败：" + ", ".join(f"{a} -> {b}" for a, b in bad))
        return 1
    print(f"内核 ABI 检查通过（{len(REQUIRED)} 个共享类未被改名）")
    return 0

if __name__ == "__main__":
    raise SystemExit(main())
