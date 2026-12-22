#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""在受信机器上用离线密钥给 CI 产出的 unsigned release APK 做 zipalign + 签名。

用法:
    python3 tools/sign_release_apk.py <unsigned-apk> [--out-dir dist-release]

密钥环境变量（不要写进仓库/日志/命令行）:
    RELEASE_KEYSTORE_PATH        新 release keystore 路径（或 RELEASE_KEYSTORE_BASE64 提供 Base64）
    RELEASE_KEYSTORE_PASSWORD    keystore 口令
    RELEASE_KEY_ALIAS            key alias（release）
    RELEASE_KEY_PASSWORD         key 口令
    RELEASE_EXPECT_CERT_SHA256   可选：期望的新证书 DER SHA-256（默认 2.2.0 迁移用新证书）
旧 debug 证书只取自仓库公开的 ci/debug.keystore：
    LEGACY_KEYSTORE_PATH         默认 <repo>/ci/debug.keystore（口令/alias 固定 android / androiddebugkey）
规则:
    2.1.3（过渡版）仍只用旧 debug 密钥签名，资产名保留 saki-PocketKit-2.1.3-debug.apk；
    2.2.0+ 生成旧->新 v3 lineage 并用新 release 密钥签名，名称 saki-PocketKit-<version>.apk。
本脚本不打印口令；签名产物目录建议加入 .gitignore。
"""
import argparse
import base64
import hashlib
import os
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
LEGACY = REPO / "ci" / "debug.keystore"
NEW_CERT = "2d8cb50f72baf4e4de0092c79f9132c4a430a2b19ec664272cd57d99c303e137"
LEGACY_CERT = "b26ca3d5817c4515891eaaede89b622cb1cd8e3f4555b4462320b7a60a94e295"


def die(msg):
    print("错误：" + msg, file=sys.stderr)
    sys.exit(2)


def which(name, env_name):
    return os.environ.get(env_name) or shutil.which(name)


def run(cmd, env=None, capture=False):
    if capture:
        p = subprocess.run(cmd, capture_output=True, text=True, env=env)
        if p.returncode != 0:
            die("命令失败：" + " ".join(cmd[:3]) + "\n" + (p.stderr or p.stdout or "")[-1200:])
        return (p.stdout or "").strip()
    p = subprocess.run(cmd, env=env)
    if p.returncode != 0:
        die("命令失败：" + " ".join(cmd[:3]) + "（exit %d）" % p.returncode)


def badging(aapt2, apk):
    out = run([aapt2, "dump", "badging", str(apk)], capture=True)
    m = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'", out)
    if not m:
        die("无法从 APK 读取版本信息")
    return m.group(1), int(m.group(2)), m.group(3), out


def cert_in_range(apksigner, apk, min_sdk, max_sdk=None):
    """读取指定 Android API 区间实际用于验签的证书 SHA-256。

    旧版 apksigner 输出 'Signer #1 certificate ...'，build-tools 35 的 v3.1 输出按 minSdk 分段
    （例如 Signer (minSdkVersion=33, maxSdkVersion=...) ...）；因此按接口区间单独 verify，
    并取该区间实际的 certificate SHA-256 digest。
    """
    cmd = [apksigner, "verify", "--verbose", "--print-certs",
           "--min-sdk-version", str(min_sdk)]
    if max_sdk is not None:
        cmd += ["--max-sdk-version", str(max_sdk)]
    cmd.append(str(apk))
    out = run(cmd, capture=True)
    m = re.search(r"certificate SHA-256 digest:\s*([0-9a-fA-F]{64})", out)
    if not m:
        die("无法读取签名证书指纹（API %s-%s）" % (min_sdk, max_sdk or "latest"))
    return m.group(1).lower()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("apk")
    ap.add_argument("--out-dir", default=str(REPO / "dist-release"))
    ap.add_argument("--keep-temp", action="store_true")
    args = ap.parse_args()
    apk = Path(args.apk).resolve()
    if not apk.is_file():
        die("APK 不存在：" + str(apk))
    zipalign = which("zipalign", "ZIPALIGN")
    apksigner = which("apksigner", "APKSIGNER")
    aapt2 = which("aapt2", "AAPT2")
    if not zipalign:
        die("找不到 zipalign（Debian: apt-get install zipalign）")
    if not apksigner:
        die("找不到 apksigner（需要 APK Signature Scheme v3 轮换支持）")
    if not aapt2:
        die("找不到 aapt2")
    pkg, code, version, _ = badging(aapt2, apk)
    if pkg != "com.saki.pocketkit":
        die("包名异常：" + pkg)
    if "application-debuggable" in badging(aapt2, apk)[3]:
        die("拒绝签名 debuggable 包（CI 构建产物应为 release 变体）")
    legacy = Path(os.environ.get("LEGACY_KEYSTORE_PATH", str(LEGACY)))
    if not legacy.is_file():
        die("找不到旧 debug keystore：" + str(legacy))
    tmp = Path(tempfile.mkdtemp(prefix="pocketkit-sign-"))
    try:
        aligned = tmp / "aligned.apk"
        out = tmp / "signed.apk"
        run([zipalign, "-f", "-p", "4", str(apk), str(aligned)])
        if version == "2.1.3":
            # 过渡版：旧密钥签，供 2.1.2 覆盖安装
            run([apksigner, "sign", "--ks", str(legacy), "--ks-pass", "pass:android",
                 "--ks-key-alias", "androiddebugkey", "--key-pass", "pass:android",
                 "--v1-signing-enabled", "true", "--v2-signing-enabled", "true", "--v3-signing-enabled", "true",
                 "--min-sdk-version", "24", "--out", str(out), str(aligned)])
            expect = os.environ.get("RELEASE_EXPECT_CERT_SHA256", LEGACY_CERT).lower()
            name = "saki-PocketKit-2.1.3-debug.apk"
        else:
            ks_path = os.environ.get("RELEASE_KEYSTORE_PATH")
            ks_b64 = os.environ.get("RELEASE_KEYSTORE_BASE64")
            ks_pass = os.environ.get("RELEASE_KEYSTORE_PASSWORD")
            alias = os.environ.get("RELEASE_KEY_ALIAS")
            key_pass = os.environ.get("RELEASE_KEY_PASSWORD")
            if not (ks_path or ks_b64) or not ks_pass or not alias or not key_pass:
                die("非 2.1.3 版本需要 RELEASE_KEYSTORE_PATH（或 RELEASE_KEYSTORE_BASE64）/ RELEASE_KEYSTORE_PASSWORD / RELEASE_KEY_ALIAS / RELEASE_KEY_PASSWORD")
            ks = tmp / "release.jks"
            if ks_b64:
                try:
                    ks.write_bytes(base64.b64decode(ks_b64))
                except Exception as e:
                    die("RELEASE_KEYSTORE_BASE64 解码失败：" + str(e))
            else:
                shutil.copyfile(os.path.expanduser(ks_path), ks)
            lineage = tmp / "lineage.bin"
            env = dict(os.environ, KS_PASS=ks_pass, KEY_PASS=key_pass)
            # 旧 debug 证书 -> 新 release 证书；Android 9+ 才能识别并覆盖 2.1.3
            run([apksigner, "rotate", "--out", str(lineage),
                 "--old-signer", "--ks", str(legacy), "--ks-pass", "pass:android",
                 "--ks-key-alias", "androiddebugkey", "--key-pass", "pass:android",
                 "--new-signer", "--ks", str(ks), "--ks-pass", "env:KS_PASS",
                 "--ks-key-alias", alias, "--key-pass", "env:KEY_PASS"], env=env)
            # 提供完整 lineage 上的 signer：新证书给 Android 9+，旧证书给 v1/v2（Android 7/8）
            # 注意顺序：先新 signer，--next-signer 后旧 signer（已用 apksigner 0.9 实测，v2/v3 通过）。
            # build-tools 35 默认把 v3.1 轮换的起点设为 API 33（Android 13），
            # 会把 Android 9–12 留在旧 debug 证书上。显式指定 28，让 Android 9+ 都验证到新证书；
            # API 24–27 继续用旧证书签的 v2，以保留 Android 7/8 的可安装性（平台只能验 v2）。
            run([apksigner, "sign", "--ks", str(ks), "--ks-pass", "env:KS_PASS",
                 "--ks-key-alias", alias, "--key-pass", "env:KEY_PASS",
                 "--next-signer", "--ks", str(legacy), "--ks-pass", "pass:android",
                 "--ks-key-alias", "androiddebugkey", "--key-pass", "pass:android",
                 "--lineage", str(lineage), "--rotation-min-sdk-version", "28",
                 "--v1-signing-enabled", "true", "--v2-signing-enabled", "true", "--v3-signing-enabled", "true",
                 "--min-sdk-version", "24", "--out", str(out), str(aligned)], env=env)
            expect = os.environ.get("RELEASE_EXPECT_CERT_SHA256", NEW_CERT).lower()
            name = "saki-PocketKit-%s.apk" % version
        if version == "2.1.3":
            actual = cert_in_range(apksigner, out, 24)
            if actual != expect:
                die("签名证书指纹不符：期望 %s，实际 %s" % (expect, actual))
            legacy_actual = actual
        else:
            # Android 9+（API 28+）必须是新证书；Android 7/8 的 v2 必须是旧证书
            actual = cert_in_range(apksigner, out, 28)
            if actual != expect:
                die("Android 9+ 签名证书指纹不符：期望 %s，实际 %s" % (expect, actual))
            legacy_actual = cert_in_range(apksigner, out, 24, 27)
            if legacy_actual != LEGACY_CERT:
                die("Android 7/8 v2 证书不是旧 debug 证书：期望 %s，实际 %s" % (LEGACY_CERT, legacy_actual))
        _, vc, vn, bad = badging(aapt2, out)
        if vc != code or vn != version:
            die("签名前后版本不一致")
        if "application-debuggable" in bad:
            die("签名后包出现 application-debuggable")
        out_dir = Path(args.out_dir).resolve()
        out_dir.mkdir(parents=True, exist_ok=True)
        target = out_dir / name
        shutil.copyfile(out, target)
        digest = hashlib.sha256(target.read_bytes()).hexdigest()
        (out_dir / (name + ".sha256")).write_text("%s  %s\n" % (digest, name))
        print("package: %s versionCode=%d versionName=%s" % (pkg, vc, vn))
        print("signer  :", actual)
        if version != "2.1.3":
            print("legacy v2 (Android 7/8):", legacy_actual)
            print("rotation: legacy -> new (APK Signature Scheme v3.0/v3.1, Android 9+)")
        print("output  : %s (%d bytes)" % (target, target.stat().st_size))
        print("sha256  :", digest)
    finally:
        if not args.keep_temp:
            shutil.rmtree(tmp, ignore_errors=True)


if __name__ == "__main__":
    main()
