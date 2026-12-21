#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""给下载解析内核签名并发布到固定通道 Release（download-kernel-stable / preview）。

用法:
  GITHUB_TOKEN=$(GITHUB_APP_ID=6079614 GITHUB_APP_KEY=/root/.github_app/private-key.pem \
      python3 /root/tools/gh_app_token.py --owner cysakiovo) \
      python3 tools/publish_kernel.py --channel stable --notes "修复 XXX 渠道解析"

  可选 --apk <本地未签名 APK>；不传时从固定 Release 下载 kernel.yml 上传的
  saki-kernel-<versionCode>-unsigned.apk。

环境变量:
  GITHUB_TOKEN        必填；GitHub App installation token 或 PAT
  GITHUB_OWNER/REPO   可选；默认 cysakiovo / saki-PocketKit
  KERNEL_KEYSTORE     可选；默认 /root/work/_apps/_keystore/pocketkit-kernel.jks
  KERNEL_KEYSTORE_TXT 可选；默认 /root/work/_apps/_keystore/pocketkit-kernel.txt
  KERNEL_KEY_ALIAS    可选；默认 saki-kernel
  APKSIGNER_JAR       可选；默认 /root/tools/apksigner.jar（需要 java）
  APKSIGNER_CMD       可选；直接指定 apksigner 可执行文件（与 APKSIGNER_JAR 二选一）

流程: 取未签名 APK → apksigner 签 v1/v2/v3 → 核对证书 SHA-256 与 App 内置 pin 一致 →
生成 kernel.json（sha256/size/api/minAppVersion）→ 替换固定 Release 里的签名 APK + kernel.json。
Release 始终是 prerelease，不会影响 App 自己的 releases/latest。
"""
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

OWNER = os.environ.get("GITHUB_OWNER", "cysakiovo")
REPO = os.environ.get("GITHUB_REPO", "saki-PocketKit")
API = "https://api.github.com"
MIRROR = "https://ghfast.top/"
ROOT = Path(__file__).resolve().parent.parent
PROPS = ROOT / "kernel" / "version.properties"
KERNEL_CONFIG = ROOT / "app" / "src" / "main" / "java" / "com" / "saki" / "videocut" / "kernelhost" / "KernelConfig.kt"
KEYSTORE = os.environ.get("KERNEL_KEYSTORE", "/root/work/_apps/_keystore/pocketkit-kernel.jks")
KEYSTORE_TXT = os.environ.get("KERNEL_KEYSTORE_TXT", "/root/work/_apps/_keystore/pocketkit-kernel.txt")
KEY_ALIAS = os.environ.get("KERNEL_KEY_ALIAS", "saki-kernel")
APKSIGNER_JAR = os.environ.get("APKSIGNER_JAR", "/root/tools/apksigner.jar")
APKSIGNER_CMD = os.environ.get("APKSIGNER_CMD", "")


def read_props():
    vals = {}
    for line in PROPS.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        vals[k.strip()] = v.strip()
    return vals


def expected_cert_sha():
    m = re.search(r'CERT_SHA256\s*=\s*"([0-9A-Fa-f]{64})"', KERNEL_CONFIG.read_text(encoding="utf-8"))
    if not m:
        raise SystemExit("无法从 KernelConfig.kt 读到 CERT_SHA256")
    return m.group(1).upper()


def api(method, path, data=None, raw=None, ctype="application/json", url=None):
    token = os.environ.get("GITHUB_TOKEN")
    if not token:
        raise SystemExit("缺少 GITHUB_TOKEN")
    body = raw if raw is not None else (json.dumps(data).encode() if data is not None else None)
    req = urllib.request.Request(url or (API + path), data=body, method=method)
    req.add_header("Authorization", "Bearer " + token)
    req.add_header("Accept", "application/vnd.github+json")
    req.add_header("X-GitHub-Api-Version", "2022-11-28")
    req.add_header("User-Agent", "saki-PocketKit-kernel-publish")
    if body is not None:
        req.add_header("Content-Type", ctype)
    try:
        with urllib.request.urlopen(req, timeout=300) as r:
            return r.status, r.read()
    except urllib.error.HTTPError as e:
        return e.code, e.read()


def download(url, dest):
    errs = []
    for target in (url, MIRROR + url):
        try:
            req = urllib.request.Request(target, headers={"User-Agent": "saki-PocketKit-kernel-publish"})
            with urllib.request.urlopen(req, timeout=300) as r:
                with open(dest, "wb") as f:
                    shutil.copyfileobj(r, f)
            return
        except Exception as e:  # noqa: BLE001
            errs.append(f"{target}: {e}")
    raise SystemExit("下载未签名 APK 失败：" + " | ".join(errs))


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def run_signer(args):
    if APKSIGNER_CMD:
        cmd = [APKSIGNER_CMD] + args
    else:
        if not Path(APKSIGNER_JAR).is_file():
            raise SystemExit("找不到 apksigner.jar: " + APKSIGNER_JAR)
        cmd = ["java", "-jar", APKSIGNER_JAR] + args
    p = subprocess.run(cmd, capture_output=True, text=True)
    if p.returncode != 0:
        raise SystemExit("apksigner 失败: " + (p.stderr or p.stdout)[-800:])
    return p.stdout + p.stderr


def main():
    args = sys.argv[1:]
    channel = "stable"
    notes = ""
    apk_arg = None
    i = 0
    while i < len(args):
        a = args[i]
        if a == "--channel" and i + 1 < len(args):
            channel = args[i + 1]; i += 2
        elif a == "--notes" and i + 1 < len(args):
            notes = args[i + 1]; i += 2
        elif a == "--apk" and i + 1 < len(args):
            apk_arg = args[i + 1]; i += 2
        else:
            raise SystemExit("未知参数: " + a)
    if channel not in ("stable", "preview"):
        raise SystemExit("--channel 只能是 stable / preview")
    if not os.environ.get("GITHUB_TOKEN"):
        raise SystemExit("缺少 GITHUB_TOKEN")

    props = read_props()
    code = int(props["versionCode"])
    name = props["versionName"]
    api_version = int(props["apiVersion"])
    min_app = int(props["minAppVersionCode"])
    tag = "download-kernel-" + channel
    unsigned_name = f"saki-kernel-{code}-unsigned.apk"
    signed_name = f"saki-kernel-{code}.apk"
    pin = expected_cert_sha()

    tmp = Path(tempfile.mkdtemp(prefix="pocketkit-kernel-"))
    try:
        unsigned = Path(apk_arg) if apk_arg else tmp / unsigned_name
        if apk_arg:
            if not unsigned.is_file():
                raise SystemExit("APK 不存在: " + apk_arg)
        else:
            url = f"https://github.com/{OWNER}/{REPO}/releases/download/{tag}/{unsigned_name}"
            print("下载未签名包:", url)
            download(url, unsigned)

        pw = ""
        for line in Path(KEYSTORE_TXT).read_text(encoding="utf-8").splitlines():
            if line.startswith("storePassword="):
                pw = line.split("=", 1)[1].strip()
        if not pw:
            raise SystemExit("密钥口令文件缺少 storePassword=")
        env = dict(os.environ)
        env["KS_PASS"] = pw
        env["KEY_PASS"] = pw
        signed = tmp / signed_name
        # apksigner 通过环境变量要口令：用 --ks-pass env:KS_PASS / --key-pass env:KEY_PASS
        if APKSIGNER_CMD:
            cmd = [APKSIGNER_CMD, "sign", "--ks", KEYSTORE, "--ks-key-alias", KEY_ALIAS,
                   "--ks-pass", "env:KS_PASS", "--key-pass", "env:KEY_PASS",
                   "--v1-signing-enabled", "true", "--v2-signing-enabled", "true", "--v3-signing-enabled", "true",
                   "--out", str(signed), str(unsigned)]
        else:
            cmd = ["java", "-jar", APKSIGNER_JAR, "sign", "--ks", KEYSTORE, "--ks-key-alias", KEY_ALIAS,
                   "--ks-pass", "env:KS_PASS", "--key-pass", "env:KEY_PASS",
                   "--v1-signing-enabled", "true", "--v2-signing-enabled", "true", "--v3-signing-enabled", "true",
                   "--out", str(signed), str(unsigned)]
        p = subprocess.run(cmd, capture_output=True, text=True, env=env)
        if p.returncode != 0:
            raise SystemExit("签名失败: " + (p.stderr or p.stdout)[-800:])

        vout = run_signer(["verify", "--print-certs", str(signed)])
        m = re.search(r"certificate SHA-256 digest:\s*([0-9a-fA-F]{64})", vout)
        got = m.group(1).upper() if m else ""
        if got != pin:
            raise SystemExit(f"签名证书与 App 内置 pin 不一致: got={got} pin={pin}")
        print("证书校验通过:", got)

        digest = sha256_file(signed)
        size = signed.stat().st_size
        manifest = {
            "schema": 1,
            "channel": channel,
            "versionName": name,
            "versionCode": code,
            "apiVersion": api_version,
            "minAppVersionCode": min_app,
            "assetName": signed_name,
            "size": size,
            "sha256": digest,
            "publishedAt": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
            "changelog": notes,
        }
        manifest_bytes = (json.dumps(manifest, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
        try:
            (ROOT / "dist").mkdir(exist_ok=True)
            (ROOT / "dist" / "kernel.json").write_bytes(manifest_bytes)
        except OSError:
            pass
        print("signed:", signed_name, "size:", size, "sha256:", digest)

        code_http, body = api("GET", f"/repos/{OWNER}/{REPO}/releases/tags/{tag}")
        if code_http == 200:
            rel = json.loads(body)
            if not rel.get("prerelease"):
                api("PATCH", f"/repos/{OWNER}/{REPO}/releases/{rel['id']}", {"prerelease": True})
            print("release 已存在:", tag)
        else:
            code_http, body = api("POST", f"/repos/{OWNER}/{REPO}/releases", {
                "tag_name": tag,
                "name": f"Download parser kernel ({channel})",
                "body": "Signed kernel manifest is published by tools/publish_kernel.py.",
                "draft": False,
                "prerelease": True,
            })
            if code_http not in (200, 201):
                raise SystemExit("创建 release 失败: " + str(code_http) + " " + body[:400].decode(errors="replace"))
            rel = json.loads(body)
            print("已创建 release:", tag)

        for a in rel.get("assets", []):
            if a.get("name") in (signed_name, "kernel.json", unsigned_name):
                api("DELETE", f"/repos/{OWNER}/{REPO}/releases/assets/{a['id']}")
        upload = rel["upload_url"].split("{")[0]
        for fname, payload, ctype in (
            (signed_name, signed.read_bytes(), "application/vnd.android.package-archive"),
            ("kernel.json", manifest_bytes, "application/json"),
        ):
            url = upload + "?name=" + urllib.parse.quote(fname)
            code_http, body = api("POST", None, raw=payload, ctype=ctype, url=url)
            if code_http not in (200, 201):
                raise SystemExit("上传失败: " + fname + " " + str(code_http) + " " + body[:400].decode(errors="replace"))
            print("uploaded:", fname)
        print("完成：", f"https://github.com/{OWNER}/{REPO}/releases/download/{tag}/kernel.json")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


if __name__ == "__main__":
    main()
