#!/usr/bin/env python3
"""把 P6 PPM 转成 PNG（只用标准库），方便在 PR / CI artifact 里直接看黄金帧与差异图。

用法：
  python3 tools/native-host/ppm2png.py <in.ppm> <out.png> [--scale N]
  python3 tools/native-host/ppm2png.py --diff <a.ppm> <b.ppm> <out.png> [--scale N] [--gain G]

--scale  最近邻放大倍数（默认 4：128x128 的黄金帧放大到 512x512 才好认）
--diff   输出 |a-b| 的灰度图；--gain 为差异放大倍数（默认 8，超过 255 封顶）
"""
import argparse
import struct
import sys
import zlib


def read_ppm(path):
    with open(path, "rb") as f:
        data = f.read()
    if not data.startswith(b"P6"):
        raise ValueError("%s 不是 P6 PPM" % path)
    idx = 2
    fields = []
    while len(fields) < 3:
        while idx < len(data) and data[idx:idx + 1].isspace():
            idx += 1
        if data[idx:idx + 1] == b"#":
            while idx < len(data) and data[idx:idx + 1] != b"\n":
                idx += 1
            continue
        start = idx
        while idx < len(data) and not data[idx:idx + 1].isspace():
            idx += 1
        fields.append(int(data[start:idx]))
    idx += 1  # maxval 之后的单个空白
    w, h, maxval = fields
    if maxval != 255:
        raise ValueError("%s 的 maxval=%d，只支持 255" % (path, maxval))
    body = data[idx:idx + w * h * 3]
    if len(body) != w * h * 3:
        raise ValueError("%s 的像素数据长度不对" % path)
    return w, h, body


def write_png(path, w, h, rgb):
    raw = bytearray()
    stride = w * 3
    for y in range(h):
        raw.append(0)  # filter: None
        raw += rgb[y * stride:(y + 1) * stride]

    def chunk(tag, payload):
        return (struct.pack(">I", len(payload)) + tag + payload
                + struct.pack(">I", zlib.crc32(tag + payload) & 0xFFFFFFFF))

    png = b"\x89PNG\r\n\x1a\n"
    png += chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
    png += chunk(b"IDAT", zlib.compress(bytes(raw), 9))
    png += chunk(b"IEND", b"")
    with open(path, "wb") as f:
        f.write(png)


def scale_nn(w, h, rgb, factor):
    if factor <= 1:
        return w, h, rgb
    out = bytearray()
    for y in range(h):
        row = bytearray()
        for x in range(w):
            px = rgb[(y * w + x) * 3:(y * w + x) * 3 + 3]
            row += px * factor
        out += row * factor
    return w * factor, h * factor, bytes(out)


def diff_gray(w, h, a, b, gain):
    out = bytearray()
    for i in range(w * h):
        d = max(abs(a[i * 3] - b[i * 3]),
                abs(a[i * 3 + 1] - b[i * 3 + 1]),
                abs(a[i * 3 + 2] - b[i * 3 + 2]))
        v = min(255, d * gain)
        out += bytes((v, v, v))
    return bytes(out)


def main():
    ap = argparse.ArgumentParser(description="P6 PPM -> PNG（纯标准库）")
    ap.add_argument("--diff", action="store_true", help="输出两张图的差异灰度图")
    ap.add_argument("--scale", type=int, default=4, help="最近邻放大倍数，默认 4")
    ap.add_argument("--gain", type=int, default=8, help="差异放大倍数，默认 8")
    ap.add_argument("paths", nargs="+", help="<in.ppm> <out.png> 或 --diff <a.ppm> <b.ppm> <out.png>")
    args = ap.parse_args()

    try:
        if args.diff:
            if len(args.paths) != 3:
                ap.error("--diff 需要 <a.ppm> <b.ppm> <out.png>")
            wa, ha, a = read_ppm(args.paths[0])
            wb, hb, b = read_ppm(args.paths[1])
            if (wa, ha) != (wb, hb):
                raise ValueError("尺寸不一致：%dx%d vs %dx%d" % (wa, ha, wb, hb))
            rgb = diff_gray(wa, ha, a, b, args.gain)
            w, h = wa, ha
        else:
            if len(args.paths) != 2:
                ap.error("需要 <in.ppm> <out.png>")
            w, h, rgb = read_ppm(args.paths[0])
        w, h, rgb = scale_nn(w, h, rgb, max(1, args.scale))
        write_png(args.paths[-1], w, h, rgb)
    except (OSError, ValueError) as e:
        print("ppm2png: %s" % e, file=sys.stderr)
        return 1
    print("wrote %s (%dx%d)" % (args.paths[-1], w, h))
    return 0


if __name__ == "__main__":
    sys.exit(main())
