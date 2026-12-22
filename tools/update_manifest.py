#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成 / 验签应用内更新清单 version.json（schema 2 自包含签名信封）。

清单格式（外层 JSON 至少包含）:
    {
      "schema": 2,
      "keyId": "pocketkit-2026-12",
      "payload": "<原始 JSON 字符串>",
      "sig": "<Base64(ECDSA P-256 SHA-256, DER)>",
      "versionCode": ..., "versionName": "...", "apkUrl": "...",
      "sha256": "...", "size": ..., "changelog": "...", "force": false
    }

- payload 是字符串，内含 versionCode / versionName / assetName / sha256 / size /
  changelog / force；签名对象是 payload 字符串的 UTF-8 原始字节（不做 JSON 规范化）。
- 顶层 versionCode/versionName/apkUrl/sha256/size/changelog/force 只给 <= 2.1.2 的
  旧客户端解析；新客户端验签后只信任 payload。
- 生产签名私钥不在仓库：用环境变量 UPDATE_MANIFEST_SIGNING_KEY 或 --signing-key
  指定仓库外的私钥路径（建议 openssl genpkey / ecparam 生成的 P-256 私钥）。
- 签名工具会在签名后用固定生产公钥核对，防止拿错密钥发布。

用法:
    UPDATE_MANIFEST_SIGNING_KEY=/path/outside/repo/update-manifest.pem \\
        python3 tools/update_manifest.py build --apk <apk> --out version.json \\
        --apk-url https://.../saki-PocketKit-2.1.3.apk [--changelog "..."]

    python3 tools/update_manifest.py verify version.json [--public-key key.pem]

    python3 tools/update_manifest.py self-test

环境变量:
    UPDATE_MANIFEST_SIGNING_KEY              私钥路径（不得位于仓库目录内）
    UPDATE_MANIFEST_SIGNING_KEY_PASSPHRASE   可选；私钥口令（只在进程内传给 openssl）
    AAPT2                                    可选；aapt2 路径

发布脚本（publish_github.py / publish_oss.py / publish_update_server.sh）统一调用本
工具的 build_manifest / verify_manifest，不再各自拼未签名 JSON。
"""
import argparse
import base64
import binascii
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

SCHEMA = 2
KEY_ID = "pocketkit-2026-12"
PRODUCTION_PUBLIC_KEY_PEM = """-----BEGIN PUBLIC KEY-----
MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEiou0UBvJq8Qq0S0tEmwU6SLkhf6G
XERNMFK8IOZTIDT2twlwtkiEEGNuaWdOk+fXoqJEcfez7gszA7WCT8nzbQ==
-----END PUBLIC KEY-----
"""
# 与 App 侧 UpdateConfig / UpdateManifest 保持一致的资产名约束。
ASSET_NAME_RE = re.compile(r"^saki-PocketKit-[A-Za-z0-9][A-Za-z0-9._-]*\.apk$")
VERSION_NAME_RE = re.compile(r"^[0-9A-Za-z][0-9A-Za-z._+-]{0,63}$")
KEY_ID_RE = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
REPO_ROOT = Path(__file__).resolve().parent.parent
SIGNING_KEY_ENV = "UPDATE_MANIFEST_SIGNING_KEY"
SIGNING_KEY_PASSPHRASE_ENV = "UPDATE_MANIFEST_SIGNING_KEY_PASSPHRASE"
SIGNATURE_B64_RE = re.compile(r"^[A-Za-z0-9+/]*={0,2}$")


class ManifestError(Exception):
    """清单生成 / 验签失败（消息可直接展示给发布者）。"""


def _pem_to_der(pem):
    lines = [
        line.strip()
        for line in pem.strip().splitlines()
        if line.strip() and not line.strip().startswith("-----")
    ]
    try:
        return base64.b64decode("".join(lines), validate=True)
    except (binascii.Error, ValueError) as e:
        raise ManifestError("公钥 PEM 无法解析：%s" % e)


def _validate_asset_name(name):
    if not isinstance(name, str):
        raise ManifestError("assetName 必须是字符串")
    if len(name) > 128 or ".." in name or not ASSET_NAME_RE.match(name):
        raise ManifestError(
            "非法 APK 资产名：%r（需形如 saki-PocketKit-<版本>.apk，禁止路径分隔符 / ..）" % (name,)
        )
    return name


def _validate_version_name(name):
    if not isinstance(name, str) or not VERSION_NAME_RE.match(name):
        raise ManifestError("非法 versionName：%r" % (name,))
    return name


def resolve_aapt2(aapt2=None):
    """按参数 / AAPT2 环境变量 / 默认 SDK 路径 / PATH 查找 aapt2。"""
    candidates = []
    if aapt2:
        candidates.append(aapt2)
        if os.path.basename(aapt2) == aapt2:
            found = shutil.which(aapt2)
            if found:
                candidates.append(found)
    env_aapt2 = os.environ.get("AAPT2")
    if env_aapt2:
        candidates.append(env_aapt2)
    candidates.append("/opt/android-sdk/build-tools/35.0.0/aapt2")
    found = shutil.which("aapt2")
    if found:
        candidates.append(found)
    for path in candidates:
        if path and os.path.isfile(path) and os.access(path, os.X_OK):
            return path
    raise ManifestError("找不到 aapt2；可用 --aapt2 或 AAPT2 环境变量指定")


def read_badging(apk, aapt2=None):
    """从 APK 读取 (versionCode, versionName)。"""
    tool = resolve_aapt2(aapt2)
    try:
        proc = subprocess.run(
            [tool, "dump", "badging", apk],
            capture_output=True,
            text=True,
            timeout=120,
            check=False,
        )
    except OSError as e:
        raise ManifestError("无法执行 aapt2：%s" % e)
    except subprocess.TimeoutExpired:
        raise ManifestError("aapt2 dump badging 超时")
    if proc.returncode != 0:
        raise ManifestError("aapt2 dump badging 失败（exit %s）" % proc.returncode)
    vc = re.search(r"versionCode='(\d+)'", proc.stdout)
    vn = re.search(r"versionName='([^']*)'", proc.stdout)
    if not vc or not vn or not vn.group(1):
        raise ManifestError("无法从 APK 读取 versionCode / versionName")
    return int(vc.group(1)), vn.group(1)


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def _openssl_passin_args():
    if os.environ.get(SIGNING_KEY_PASSPHRASE_ENV):
        # 只传环境变量名，口令与路径都不进命令行 / 日志。
        return ["-passin", "env:" + SIGNING_KEY_PASSPHRASE_ENV]
    return []


def _clean_openssl_error(stderr, key_path):
    text = (stderr or "").strip()
    if key_path:
        text = text.replace(key_path, "<signing-key>")
    # 只回传最后几行，避免把环境信息整段带进日志。
    lines = text.splitlines()[-4:]
    return " | ".join(line.strip() for line in lines if line.strip()) or "openssl 调用失败"


def _run_openssl(args, key_path=None):
    proc = subprocess.run(
        ["openssl"] + args,
        stdin=subprocess.DEVNULL,
        capture_output=True,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        raise ManifestError(_clean_openssl_error(proc.stderr, key_path))
    return proc.stdout


def _check_signing_key_path(key_path):
    if not key_path:
        raise ManifestError("缺少签名私钥：请设置环境变量 " + SIGNING_KEY_ENV + " 或传 --signing-key")
    resolved = Path(key_path).expanduser().resolve()
    if not resolved.is_file():
        raise ManifestError("签名私钥不存在或不是文件（请在仓库外准备 P-256 私钥）")
    try:
        resolved.relative_to(REPO_ROOT)
    except ValueError:
        pass
    else:
        raise ManifestError("签名私钥不得放在仓库目录内，请移到仓库外再签名")
    return str(resolved)


def _derived_public_der(key_path):
    proc = subprocess.run(
        ["openssl", "pkey", "-in", key_path, *_openssl_passin_args(), "-pubout", "-outform", "DER"],
        stdin=subprocess.DEVNULL,
        capture_output=True,
        check=False,
    )
    if proc.returncode != 0:
        raise ManifestError(_clean_openssl_error(proc.stderr.decode("utf-8", "replace"), key_path))
    return proc.stdout


def _verify_signature_with_openssl(payload_bytes, sig_bytes, public_key_pem):
    with tempfile.TemporaryDirectory(prefix="update-manifest-verify-") as td:
        pub = os.path.join(td, "pub.pem")
        msg = os.path.join(td, "payload.bin")
        sig = os.path.join(td, "sig.bin")
        with open(pub, "w", encoding="ascii") as f:
            f.write(public_key_pem)
        with open(msg, "wb") as f:
            f.write(payload_bytes)
        with open(sig, "wb") as f:
            f.write(sig_bytes)
        proc = subprocess.run(
            ["openssl", "dgst", "-sha256", "-verify", pub, "-signature", sig, msg],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            check=False,
        )
        if proc.returncode != 0 or "Verified OK" not in proc.stdout:
            raise ManifestError("签名校验失败（公钥与私钥不匹配或签名无效）")


def _sign_payload(payload_bytes, key_path, expected_public_key_pem):
    """用 openssl dgst -sha256 -sign 签 payload 原始 UTF-8 字节，并核对公钥。"""
    key_path = _check_signing_key_path(key_path)
    expected_der = _pem_to_der(expected_public_key_pem)
    derived_der = _derived_public_der(key_path)
    if derived_der != expected_der:
        raise ManifestError("签名私钥不是预期的清单签名密钥（与固定公钥不匹配），已拒绝发布")
    with tempfile.TemporaryDirectory(prefix="update-manifest-sign-") as td:
        msg = os.path.join(td, "payload.bin")
        sig = os.path.join(td, "sig.bin")
        with open(msg, "wb") as f:
            f.write(payload_bytes)
        _run_openssl(
            [
                "dgst",
                "-sha256",
                *_openssl_passin_args(),
                "-sign",
                key_path,
                "-out",
                sig,
                msg,
            ],
            key_path=key_path,
        )
        with open(sig, "rb") as f:
            sig_bytes = f.read()
    if not sig_bytes:
        raise ManifestError("openssl 生成的签名为空")
    # 立即用固定公钥自验，避免带病清单进入发布流程。
    _verify_signature_with_openssl(payload_bytes, sig_bytes, expected_public_key_pem)
    return sig_bytes


def _validate_sig_b64(sig):
    if not isinstance(sig, str) or not sig:
        raise ManifestError("缺少签名 sig")
    if len(sig) > 512 or len(sig) % 4 != 0 or not SIGNATURE_B64_RE.match(sig):
        raise ManifestError("签名 sig 不是合法的 Base64/DER 签名")
    try:
        return base64.b64decode(sig, validate=True)
    except (binascii.Error, ValueError) as e:
        raise ManifestError("签名 sig 无法解码：%s" % e)


def _payload_dict(payload):
    if not isinstance(payload, str) or not payload.strip():
        raise ManifestError("payload 必须是非空 JSON 字符串")
    try:
        obj = json.loads(payload)
    except ValueError as e:
        raise ManifestError("payload 不是合法 JSON：%s" % e)
    if not isinstance(obj, dict):
        raise ManifestError("payload 根节点不是 JSON 对象")
    return obj


def _validate_payload_fields(obj):
    vc = obj.get("versionCode")
    if type(vc) is not int or vc <= 0:
        raise ManifestError("payload.versionCode 非法")
    vn = obj.get("versionName")
    if not isinstance(vn, str):
        raise ManifestError("payload.versionName 非法")
    _validate_version_name(vn)
    asset = obj.get("assetName")
    _validate_asset_name(asset)
    sha = obj.get("sha256")
    if not isinstance(sha, str) or not SHA256_RE.match(sha):
        raise ManifestError("payload.sha256 非法（需 64 位小写十六进制）")
    size = obj.get("size")
    if type(size) is not int or size <= 0:
        raise ManifestError("payload.size 非法")
    if not isinstance(obj.get("changelog"), str):
        raise ManifestError("payload.changelog 必须为字符串")
    if type(obj.get("force")) is not bool:
        raise ManifestError("payload.force 必须为布尔值")
    return obj


def _legacy_fields(payload):
    return {
        "versionCode": payload["versionCode"],
        "versionName": payload["versionName"],
        "sha256": payload["sha256"],
        "size": payload["size"],
        "changelog": payload["changelog"],
        "force": payload["force"],
    }


def build_manifest(
    apk,
    apk_url,
    changelog="",
    force=False,
    signing_key=None,
    asset_name=None,
    version_code=None,
    version_name=None,
    aapt2=None,
    key_id=KEY_ID,
    expected_public_key_pem=None,
):
    """构建并签名清单，返回 (manifest_bytes, manifest_dict)。

    apk_url 是旧客户端用的顶层地址（OSS 是 .zip，仓库是 .apk）；payload.assetName
    始终是 APK 文件名（.apk）。expected_public_key_pem 仅测试 / 自检传入，发布脚本
    不传，固定校验内置生产公钥。
    """
    if expected_public_key_pem is None:
        expected_public_key_pem = PRODUCTION_PUBLIC_KEY_PEM
    if not isinstance(apk_url, str) or not apk_url.startswith(("http://", "https://")):
        raise ManifestError("apkUrl 必须以 http:// 或 https:// 开头")
    if not isinstance(key_id, str) or not KEY_ID_RE.match(key_id):
        raise ManifestError("非法 keyId：%r" % (key_id,))
    if not isinstance(changelog, str):
        raise ManifestError("changelog 必须为字符串")
    apk = os.path.abspath(apk)
    if not os.path.isfile(apk):
        raise ManifestError("APK 不存在：" + apk)
    if version_code is None or version_name is None:
        vc, vn = read_badging(apk, aapt2)
        if version_code is None:
            version_code = vc
        if version_name is None:
            version_name = vn
    if type(version_code) is not int or version_code <= 0:
        raise ManifestError("versionCode 必须为正整数")
    vn = _validate_version_name(version_name)
    asset = _validate_asset_name(asset_name if asset_name is not None else os.path.basename(apk))

    digest = sha256_file(apk)
    size = os.path.getsize(apk)
    payload = {
        "versionCode": int(version_code),
        "versionName": vn,
        "assetName": asset,
        "sha256": digest,
        "size": int(size),
        "changelog": changelog,
        "force": bool(force),
    }
    payload_text = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
    payload_bytes = payload_text.encode("utf-8")

    key_path = signing_key or os.environ.get(SIGNING_KEY_ENV)
    sig_bytes = _sign_payload(payload_bytes, key_path, expected_public_key_pem)
    sig_b64 = base64.b64encode(sig_bytes).decode("ascii")

    manifest = {
        "schema": SCHEMA,
        "keyId": key_id,
        "payload": payload_text,
        "sig": sig_b64,
    }
    manifest.update(_legacy_fields(payload))
    # apkUrl 插在 versionName 之后，贴近旧清单字段顺序；JSON 对象顺序不影响解析。
    ordered = {
        "schema": manifest["schema"],
        "keyId": manifest["keyId"],
        "payload": manifest["payload"],
        "sig": manifest["sig"],
        "versionCode": manifest["versionCode"],
        "versionName": manifest["versionName"],
        "apkUrl": apk_url,
        "sha256": manifest["sha256"],
        "size": manifest["size"],
        "changelog": manifest["changelog"],
        "force": manifest["force"],
    }
    manifest_bytes = json.dumps(ordered, ensure_ascii=False, indent=2).encode("utf-8")
    # 最后再用独立的 verify 逻辑跑一遍（含顶层字段一致性）。
    verify_manifest(
        manifest_bytes,
        public_key_pem=expected_public_key_pem,
        expected_key_id=key_id,
    )
    return manifest_bytes, ordered


def verify_manifest(manifest_bytes, public_key_pem=None, expected_key_id=KEY_ID):
    """验签并校验清单字段，返回 (manifest_dict, payload_dict)。"""
    if public_key_pem is None:
        public_key_pem = PRODUCTION_PUBLIC_KEY_PEM
    if isinstance(manifest_bytes, (bytes, bytearray)):
        try:
            text = bytes(manifest_bytes).decode("utf-8")
        except UnicodeDecodeError as e:
            raise ManifestError("清单不是 UTF-8：%s" % e)
    else:
        text = manifest_bytes
    if not text.strip():
        raise ManifestError("清单为空")
    try:
        root = json.loads(text)
    except ValueError as e:
        raise ManifestError("清单不是合法 JSON：%s" % e)
    if not isinstance(root, dict):
        raise ManifestError("清单根节点不是 JSON 对象")
    schema = root.get("schema")
    if type(schema) is not int or schema != SCHEMA:
        raise ManifestError("清单 schema 不是 %d" % SCHEMA)
    key_id = root.get("keyId")
    if not isinstance(key_id, str) or not key_id:
        raise ManifestError("清单缺少 keyId")
    if key_id != expected_key_id:
        raise ManifestError("清单 keyId 不被信任：%s" % key_id)
    payload = root.get("payload")
    payload_obj = _validate_payload_fields(_payload_dict(payload))
    sig_b64 = root.get("sig")
    sig_bytes = _validate_sig_b64(sig_b64)
    _verify_signature_with_openssl(payload.encode("utf-8"), sig_bytes, public_key_pem)

    # 旧客户端字段必须与 payload 类型一致、值一致，避免两份数据打架。
    for name in ("versionCode", "versionName", "sha256", "size", "changelog", "force"):
        if type(root.get(name)) is not type(payload_obj[name]) or root.get(name) != payload_obj[name]:
            raise ManifestError("顶层字段 %s 与 payload 不一致" % name)
    apk_url = root.get("apkUrl")
    if not isinstance(apk_url, str) or not apk_url.startswith(("http://", "https://")):
        raise ManifestError("顶层 apkUrl 必须以 http:// 或 https:// 开头")
    return root, payload_obj


def _cmd_build(args):
    key_path = args.signing_key or os.environ.get(SIGNING_KEY_ENV)
    if not key_path:
        raise ManifestError(
            "缺少签名私钥：请设置环境变量 %s 或传 --signing-key" % SIGNING_KEY_ENV
        )
    manifest_bytes, manifest = build_manifest(
        apk=args.apk,
        apk_url=args.apk_url,
        changelog=args.changelog,
        force=args.force,
        signing_key=key_path,
        asset_name=args.asset_name,
        version_code=args.version_code,
        version_name=args.version_name,
        aapt2=args.aapt2,
        key_id=args.key_id,
    )
    payload = json.loads(manifest["payload"])
    if args.out:
        out = Path(args.out)
        if out.parent and not out.parent.exists():
            out.parent.mkdir(parents=True, exist_ok=True)
        out.write_bytes(manifest_bytes)
        sys.stderr.write(
            "已生成签名清单 %s（schema=%d keyId=%s versionCode=%s versionName=%s "
            "assetName=%s size=%s sha256=%s）\n"
            % (
                out,
                manifest["schema"],
                manifest["keyId"],
                manifest["versionCode"],
                manifest["versionName"],
                payload["assetName"],
                manifest["size"],
                manifest["sha256"],
            )
        )
    else:
        sys.stdout.buffer.write(manifest_bytes)
        sys.stdout.buffer.flush()


def _cmd_verify(args):
    public_key_pem = PRODUCTION_PUBLIC_KEY_PEM
    if args.public_key:
        with open(args.public_key, "r", encoding="ascii") as f:
            public_key_pem = f.read()
    with open(args.manifest, "rb") as f:
        data = f.read()
    _, payload = verify_manifest(data, public_key_pem=public_key_pem, expected_key_id=args.key_id)
    print(
        "验签通过：versionCode=%s versionName=%s assetName=%s size=%s keyId=%s"
        % (
            payload["versionCode"],
            payload["versionName"],
            payload["assetName"],
            payload["size"],
            args.key_id,
        )
    )


def _run_checked(cmd, cwd=None):
    proc = subprocess.run(
        cmd, cwd=cwd, stdin=subprocess.DEVNULL, capture_output=True, text=True, check=False
    )
    if proc.returncode != 0:
        raise ManifestError("命令失败：%s（%s）" % (cmd[0], (proc.stderr or "").strip()[-300:]))


def self_test():
    """用临时 key 生成 / 验签 / 篡改检测，不接触生产私钥。"""
    with tempfile.TemporaryDirectory(prefix="update-manifest-selftest-") as td:
        priv = os.path.join(td, "test-key.pem")
        pub = os.path.join(td, "test-pub.pem")
        _run_checked(
            [
                "openssl",
                "genpkey",
                "-algorithm",
                "EC",
                "-pkeyopt",
                "ec_paramgen_curve:P-256",
                "-out",
                priv,
            ]
        )
        _run_checked(["openssl", "pkey", "-in", priv, "-pubout", "-out", pub])
        with open(pub, "r", encoding="ascii") as f:
            pub_pem = f.read()
        apk = os.path.join(td, "saki-PocketKit-0.0.1-selftest.apk")
        with open(apk, "wb") as f:
            f.write(b"PK\x03\x04" + os.urandom(256))
        key_id = "selftest-key"
        data, manifest = build_manifest(
            apk=apk,
            apk_url="https://example.invalid/saki-PocketKit-0.0.1-selftest.apk",
            changelog="自测\n多行",
            force=True,
            signing_key=priv,
            version_code=1,
            version_name="0.0.1-test",
            key_id=key_id,
            expected_public_key_pem=pub_pem,
        )
        _, payload = verify_manifest(data, public_key_pem=pub_pem, expected_key_id=key_id)
        assert payload["versionName"] == "0.0.1-test", payload

        # 1) 篡改 payload：必须验签失败
        tampered = json.loads(data)
        tampered["payload"] = tampered["payload"].replace("0.0.1-test", "0.0.2-test")
        try:
            verify_manifest(
                json.dumps(tampered, ensure_ascii=False).encode("utf-8"),
                public_key_pem=pub_pem,
                expected_key_id=key_id,
            )
        except ManifestError:
            pass
        else:
            raise ManifestError("自测失败：篡改 payload 未被发现")

        # 2) 只改顶层旧字段：payload 签名仍有效，但工具的一致性校验应发现两份数据打架
        tampered2 = json.loads(data)
        tampered2["sha256"] = "0" * 64
        try:
            verify_manifest(
                json.dumps(tampered2, ensure_ascii=False).encode("utf-8"),
                public_key_pem=pub_pem,
                expected_key_id=key_id,
            )
        except ManifestError:
            pass
        else:
            raise ManifestError("自测失败：顶层 sha256 与 payload 不一致未被发现")

        # 2b) 只改顶层 apkUrl 不影响 payload 验签（新客户端不读它）
        tampered3 = json.loads(data)
        tampered3["apkUrl"] = "https://evil.invalid/x.apk"
        _, payload3 = verify_manifest(
            json.dumps(tampered3, ensure_ascii=False).encode("utf-8"),
            public_key_pem=pub_pem,
            expected_key_id=key_id,
        )
        if payload3["assetName"] != "saki-PocketKit-0.0.1-selftest.apk":
            raise ManifestError("自测失败：顶层 apkUrl 影响了 payload")

        # 3) 换错公钥必须验签失败
        try:
            verify_manifest(
                data,
                public_key_pem=PRODUCTION_PUBLIC_KEY_PEM,
                expected_key_id=key_id,
            )
        except ManifestError:
            pass
        else:
            raise ManifestError("自测失败：错误公钥仍通过验签")

        # 4) 旧客户端字段齐全
        for name in ("versionCode", "versionName", "apkUrl", "sha256", "size", "changelog", "force"):
            if name not in manifest:
                raise ManifestError("自测失败：缺少顶层旧字段 " + name)
    print("self-test OK：签名 / 验签 / 篡改检测 / 旧字段齐全")


def main(argv=None):
    parser = argparse.ArgumentParser(description="生成并签名 PocketKit 更新清单（schema 2）")
    sub = parser.add_subparsers(dest="cmd", required=True)

    b = sub.add_parser("build", help="构建并签名 version.json")
    b.add_argument("--apk", required=True, help="APK 路径")
    b.add_argument("--apk-url", required=True, help="旧客户端用的顶层 apkUrl（OSS 为 .zip）")
    b.add_argument("--out", help="输出 version.json 路径；省略则写到 stdout")
    b.add_argument("--changelog", default="", help="更新说明")
    b.add_argument("--force", action="store_true", help="强制更新")
    b.add_argument("--asset-name", help="payload.assetName（默认取 APK basename）")
    b.add_argument("--version-code", type=int, help="显式 versionCode（默认从 aapt2 读）")
    b.add_argument("--version-name", help="显式 versionName（默认从 aapt2 读）")
    b.add_argument("--aapt2", help="aapt2 路径（默认 AAPT2 环境变量 / SDK / PATH）")
    b.add_argument("--key-id", default=KEY_ID, help="签名 keyId（默认 %s）" % KEY_ID)
    b.add_argument(
        "--signing-key",
        help="私钥路径（默认环境变量 %s；也可直接用环境变量避免出现在命令行）" % SIGNING_KEY_ENV,
    )
    b.set_defaults(func=_cmd_build)

    v = sub.add_parser("verify", help="验签并校验 version.json")
    v.add_argument("manifest", help="version.json 路径")
    v.add_argument("--public-key", help="公钥 PEM（默认固定生产公钥）")
    v.add_argument("--key-id", default=KEY_ID, help="期望 keyId（默认 %s）" % KEY_ID)
    v.set_defaults(func=_cmd_verify)

    s = sub.add_parser("self-test", help="临时 key 自测（不使用生产私钥）")
    s.set_defaults(func=lambda _args: self_test())

    args = parser.parse_args(argv)
    try:
        args.func(args)
    except ManifestError as e:
        sys.stderr.write("错误：%s\n" % e)
        return 2
    except OSError as e:
        sys.stderr.write("错误：%s\n" % e)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
