#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把 APK 与 version.json 发布到 GitHub Release（saki-PocketKit 更新通道主力，OSS 作备用）。

用法:
    UPDATE_MANIFEST_SIGNING_KEY=/仓库外/清单私钥.pem GITHUB_TOKEN=ghp_xxx \\
        python3 tools/publish_github.py <apk> [更新说明]

环境变量:
    UPDATE_MANIFEST_SIGNING_KEY 必填；仓库外的清单签名私钥（P-256，openssl 可读）
    UPDATE_MANIFEST_SIGNING_KEY_PASSPHRASE 可选；私钥口令
    GITHUB_TOKEN            可选；缺省时只生成本地已签名 version.json 并打印手动发布步骤
    GITHUB_OWNER/GITHUB_REPO 可选，默认 cysakiovo / saki-PocketKit
    AAPT2                   可选；aapt2 路径（缺省按 SDK 默认路径 / PATH 查找）

version.json 由 tools/update_manifest.py 统一生成并签名（schema 2）；顶层旧字段
仍保留给 <= 2.1.2 客户端。Token / 私钥只从环境变量读取，不写入任何文件。

App 侧读取地址（UpdateConfig）:
    版本信息  https://github.com/<owner>/<repo>/releases/latest/download/version.json
    安装包    https://github.com/<owner>/<repo>/releases/latest/download/<资产文件名>
"""
import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

import update_manifest

OWNER = os.environ.get("GITHUB_OWNER", "cysakiovo")
REPO = os.environ.get("GITHUB_REPO", "saki-PocketKit")
API = "https://api.github.com"


def api(method, path, data=None, raw=None, ctype="application/json", url=None):
    token = os.environ["GITHUB_TOKEN"]
    body = raw if raw is not None else (json.dumps(data).encode() if data is not None else None)
    req = urllib.request.Request(url or (API + path), data=body, method=method)
    req.add_header("Authorization", "Bearer " + token)
    req.add_header("Accept", "application/vnd.github+json")
    req.add_header("X-GitHub-Api-Version", "2022-11-28")
    if body is not None:
        req.add_header("Content-Type", ctype)
    try:
        with urllib.request.urlopen(req, timeout=600) as r:
            return r.status, r.read()
    except urllib.error.HTTPError as e:
        return e.code, e.read()


def public_get(url, method="GET"):
    req = urllib.request.Request(url, method=method)
    req.add_header("User-Agent", "saki-PocketKit-publish")
    try:
        with urllib.request.urlopen(req, timeout=120) as r:
            return r.status, r.read(), dict(r.headers)
    except urllib.error.HTTPError as e:
        return e.code, e.read(), dict(e.headers)


def main():
    if len(sys.argv) < 2:
        print("用法: GITHUB_TOKEN=... python3 tools/publish_github.py <apk> [更新说明]")
        sys.exit(2)
    apk = sys.argv[1]
    notes = sys.argv[2] if len(sys.argv) > 2 else ""
    try:
        vc, vn = update_manifest.read_badging(apk, os.environ.get("AAPT2"))
    except update_manifest.ManifestError as e:
        print("错误：" + str(e), file=sys.stderr)
        sys.exit(2)
    name = os.path.basename(apk)
    tag = "v" + vn
    apk_url = "https://github.com/%s/%s/releases/download/%s/%s" % (OWNER, REPO, tag, name)
    try:
        vjson, manifest = update_manifest.build_manifest(
            apk=apk,
            apk_url=apk_url,
            changelog=notes,
            force=False,
            version_code=vc,
            version_name=vn,
            aapt2=os.environ.get("AAPT2"),
        )
    except update_manifest.ManifestError as e:
        print("错误：" + str(e), file=sys.stderr)
        sys.exit(2)
    digest = manifest["sha256"]
    size = manifest["size"]

    local = os.path.join(os.path.dirname(os.path.abspath(apk)), "version.json")
    with open(local, "wb") as f:
        f.write(vjson)
    print("本地 version.json:", local)

    if not os.environ.get("GITHUB_TOKEN"):
        print("")
        print("未设置 GITHUB_TOKEN：没有调用 GitHub 接口，请按下面步骤手动发布")
        print("  1. 打开 https://github.com/%s/%s/releases/new" % (OWNER, REPO))
        print("  2. Tag 填 %s（必须以 v 开头），标题填 saki-PocketKit v%s" % (tag, vn))
        print("  3. 说明粘贴本次更新说明")
        print("  4. 上传两个资产：%s 与 version.json（都在 %s）" % (name, os.path.dirname(local)))
        print("  5. 不要勾 Pre-release，发布后确认它被标为 Latest")
        print("  sha256:", digest)
        print("  size:", size)
        print("  apkUrl:", apk_url)
        sys.exit(0)

    code, body = api("GET", "/repos/%s/%s/releases/tags/%s" % (OWNER, REPO, tag))
    if code == 200:
        rel = json.loads(body)
        print("release 已存在，更新资产:", tag)
    else:
        code, body = api("POST", "/repos/%s/%s/releases" % (OWNER, REPO), {
            "tag_name": tag,
            "name": "saki-PocketKit v" + vn,
            "body": notes or ("saki-PocketKit " + vn),
            "draft": False,
            "prerelease": False,
        })
        if code not in (200, 201):
            print("创建 Release 失败:", code, body[:400])
            sys.exit(1)
        rel = json.loads(body)
        print("已创建 release:", tag)

    upload = rel["upload_url"].split("{")[0]
    for a in rel.get("assets", []):
        if a.get("name") in (name, "version.json"):
            api("DELETE", "/repos/%s/%s/releases/assets/%d" % (OWNER, REPO, a["id"]))

    with open(apk, "rb") as f:
        apk_bytes = f.read()
    for fname, payload, ctype in (
        (name, apk_bytes, "application/vnd.android.package-archive"),
        ("version.json", vjson, "application/json"),
    ):
        url = upload + "?name=" + urllib.parse.quote(fname)
        code, body = api("POST", None, raw=payload, ctype=ctype, url=url)
        if code not in (200, 201):
            print("上传失败:", fname, code, body[:400])
            sys.exit(1)
        print("uploaded:", fname)

    # 必须显式把本版设为 latest：GitHub 的 latest 指针不会因为 prerelease=false 自动前移，
    # 之前预览版发布漏了这一步 + 漏传 version.json，导致 1.8.1 检查更新拿不到（2026-12-09 事故）。
    code, body = api("PATCH", "/repos/%s/%s/releases/%d" % (OWNER, REPO, rel["id"]), {
        "prerelease": False,
        "make_latest": "true",
    })
    print("设为 latest:", code, rel["tag_name"] if code == 200 else body[:300])

    base = "https://github.com/%s/%s/releases/latest/download/" % (OWNER, REPO)
    ok = False
    for attempt in range(6):
        code, body, _ = public_get(base + "version.json")
        if code == 200 and body.strip() == vjson.strip():
            ok = True
            break
        time.sleep(5)
    print("公网 version.json:", "OK" if ok else "未通过校验（稍后重试或检查 latest 指向）")
    code, _, headers = public_get(base + urllib.parse.quote(name), method="HEAD")
    print("公网 APK HEAD:", code, headers.get("Content-Length"))
    print("sha256:", digest, "size:", size, "apkUrl:", apk_url)


if __name__ == "__main__":
    main()
