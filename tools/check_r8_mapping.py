#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""检查 release 构建产出的 R8 mapping.txt：Gson 持久化用到的数据类字段名不能被混淆。

用法：
    python3 tools/check_r8_mapping.py [mapping.txt]
不传参数时读 app/build/outputs/mapping/release/mapping.txt（相对仓库根目录）。

背景：HistoryEntry / Appearance / UpdateInfo 的字段名会直接写进本地存档的 JSON，
字段一旦被 R8 改名，旧存档就反序列化不回来，所以 release 构建后必须核对一遍。

判定方式：
1. mapping.txt 不存在 / 读不了                -> 退出码 2
2. 目标类在 mapping 里没有映射段               -> 退出码 1（类被 R8 移除，或包名 / 类名改了）
3. 逐字段检查（字段映射行形如 `    <类型> <原字段名> -> <混淆后名>`）：
   - 段内出现「混淆后名 != 原名」的字段          -> 失败（字段被改名）
   - 期望字段在段内有映射行                     -> 必须保持原名（由上一条覆盖）
   - 期望字段在段内没有映射行：
       * 类名本身没被混淆（`X -> X:`，整类 keep） -> 通过
         （R8 对没改名的字段不写映射行，缺行等价于没改名）
       * 类名被混淆                              -> 失败（无法证明字段名没被改）
全部通过时退出码 0。

只依赖 Python 标准库。
"""

import argparse
import os
import re
import sys

# 目标类所在包；UpdateInfo 在子包 com.saki.videocut.update 里
PACKAGE = "com.saki.videocut"

# 必须保持原样的字段名；字段增删时同步这里（段内任何被改名的字段都会报错，
# 所以新增字段即使忘了登记，只要被混淆也会被拦下）
TARGETS = [
    (
        "com.saki.videocut.HistoryEntry",
        [
            "input", "bvid", "aid", "title", "coverUrl", "ownerName",
            "durationSec", "pageCount", "timestamp", "platform", "url",
        ],
    ),
    (
        "com.saki.videocut.Appearance",
        [
            "bgMode", "gradientIndex", "imageUri", "blur", "dim", "cardAlpha",
            "barAlpha", "playerInfoAlpha", "accentIndex", "customAccent",
            "hintLockAccent", "dark", "navStyle", "immersive",
        ],
    ),
    (
        "com.saki.videocut.update.UpdateInfo",
        [
            "versionCode", "versionName", "apkUrl", "sha256", "size",
            "changelog", "force",
        ],
    ),
    (
        "com.saki.videocut.live.LiveStore$LiveEntry",
        [
            "url", "platform", "roomId", "title", "anchor",
            "coverUrl", "avatarUrl", "quality", "savedAt",
        ],
    ),
    (
        "com.saki.videocut.data.LiveOAuthCredential",
        [
            "accessToken", "refreshToken", "expiresAtMs", "scopes",
            "accountName", "needsReconnect",
        ],
    ),
    (
        "com.saki.videocut.live.m3u.M3uPlaylist",
        [
            "id", "name", "source", "userAgent", "referer", "channels", "createdAt",
        ],
    ),
    (
        "com.saki.videocut.live.m3u.M3uChannel",
        [
            "name", "url", "group", "logo", "userAgent", "referer",
        ],
    ),
]

CLASS_HEADER = re.compile(r"^(\S+) -> (\S+):$")
# 成员行可能带行号区间前缀，例如 `1:1:java.lang.String foo -> a`
LINE_RANGES = re.compile(r"^(?:\d+:\d+:)+")


def default_mapping_path():
    root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    return os.path.join(root, "app", "build", "outputs", "mapping", "release", "mapping.txt")


def simple_name(fqn):
    return fqn.rsplit(".", 1)[-1]


def parse_field_line(raw):
    """成员行里没有 '(' 的才是字段；返回 (原字段名, 混淆后名)，不是字段则返回 None。"""
    body = raw.strip()
    if not body or body.startswith("#") or " -> " not in body:
        return None
    left, obf = body.rsplit(" -> ", 1)
    if "(" in left:  # 方法行：带参数列表
        return None
    left = LINE_RANGES.sub("", left.strip())
    if not left:
        return None
    # 原字段名可能是全限定形式（com.foo.Bar.field），只取最后一段
    name = left.split()[-1].rsplit(".", 1)[-1]
    obf = obf.strip()
    if not name or not obf:
        return None
    return name, obf


def scan_mapping(path, exact_names, wanted_simple):
    """流式扫一遍 mapping.txt，只保留目标类的映射段。

    返回 {原类名: {"obf": 混淆后类名, "fields": {原字段名: [混淆后名, ...]}}}
    """
    sections = {}
    current = None
    with open(path, "r", encoding="utf-8", errors="replace") as f:
        for raw in f:
            if raw[:1] in (" ", "\t", "#", "\n", "\r"):
                if current is not None:
                    parsed = parse_field_line(raw)
                    if parsed:
                        name, obf = parsed
                        current["fields"].setdefault(name, []).append(obf)
                continue
            m = CLASS_HEADER.match(raw.rstrip("\n"))
            if m and (m.group(1) in exact_names or (
                m.group(1).startswith(PACKAGE + ".") and simple_name(m.group(1)) in wanted_simple
            )):
                current = {"obf": m.group(2), "fields": {}}
                sections[m.group(1)] = current
            else:
                current = None
    return sections


def check_target(fqn, fields, sections):
    """检查一个目标类；打印结果行，返回问题列表（空表示通过）。"""
    simple = simple_name(fqn)
    used = fqn
    section = sections.get(fqn)
    if section is None:
        # 精确类名找不到时，退一步在同包下按简单类名找（类被挪到子包的情况）
        candidates = sorted(
            n for n in sections
            if n.startswith(PACKAGE + ".") and simple_name(n) == simple
        )
        if len(candidates) == 1:
            used = candidates[0]
            section = sections[used]
            print(f"[提示] 未找到 {fqn}，改用同包下的 {used}")
        elif candidates:
            print(f"[失败] {fqn}：mapping 中有多个同名类，无法判定")
            return [f"{fqn} 在 mapping 中有多个同名候选：{', '.join(candidates)}"]
        else:
            print(f"[失败] {fqn}：mapping 中没有该类的映射段")
            return [f"{fqn} 在 mapping.txt 中没有映射段（类被 R8 移除，或包名 / 类名已改）"]

    obf_class = section["obf"]
    class_kept = obf_class == used
    field_map = section["fields"]
    problems = []

    # 段内任何被改名的字段都算失败（覆盖没登记进 TARGETS 的新字段）
    for name in sorted(field_map):
        for obf in field_map[name]:
            if obf != name:
                problems.append(f"{used}.{name} 被混淆为 {obf}")

    for name in fields:
        if name in field_map:
            continue  # 有映射行：上面已确认没被改名
        if class_kept:
            continue  # 整类 keep：R8 不写未改名字段的映射行，缺行即未改名
        problems.append(
            f"{used} 类名已被混淆（-> {obf_class}），字段 {name} 在映射段里没有未混淆的映射行，"
            "无法确认字段名未被改名"
        )

    if problems:
        print(f"[失败] {used} -> {obf_class}（段内字段映射行 {len(field_map)} 条）：")
        for p in problems:
            print(f"  - {p}")
    else:
        how = "整类 keep" if class_kept else "逐字段核对"
        print(
            f"[通过] {used} -> {obf_class}（{how}，{len(fields)} 个字段均未改名，"
            f"段内字段映射行 {len(field_map)} 条）"
        )
    return problems


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="检查 R8 mapping.txt 中 Gson 持久化字段是否被混淆"
    )
    parser.add_argument(
        "mapping",
        nargs="?",
        default=None,
        help="mapping.txt 路径（默认 app/build/outputs/mapping/release/mapping.txt）",
    )
    args = parser.parse_args(argv)

    path = args.mapping or default_mapping_path()
    if not os.path.isfile(path):
        print(f"[错误] 找不到 mapping.txt：{path}")
        print("       先跑 ./gradlew assembleRelease 产出 release 映射文件。")
        return 2
    try:
        sections = scan_mapping(
            path,
            {fqn for fqn, _ in TARGETS},
            {simple_name(fqn) for fqn, _ in TARGETS},
        )
    except OSError as exc:
        print(f"[错误] 读取 mapping.txt 失败：{path}（{exc}）")
        return 2

    print(f"mapping: {path}")
    problems = []
    for fqn, fields in TARGETS:
        problems.extend(check_target(fqn, fields, sections))

    if problems:
        print(f"\n[失败] 共 {len(problems)} 处问题，旧存档会读不回来：")
        for p in problems:
            print(f"  - {p}")
        return 1
    print("\n[通过] Gson 持久化字段均未被混淆。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
