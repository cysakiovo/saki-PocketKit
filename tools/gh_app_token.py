#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""用 GitHub App 的 App ID + 私钥换 1 小时 installation token（只依赖标准库 + openssl）。

用法:
  GITHUB_APP_ID=123456 GITHUB_APP_KEY=/root/.github_app/private-key.pem \
      python3 tools/gh_app_token.py [--owner cysakiovo]

输出: 一行 ghs_... token（不打印私钥，不落盘）。
退出码: 0 成功 / 2 参数缺失 / 3 openssl 签名失败 / 4 GitHub 接口失败
"""
import base64
import json
import os
import subprocess
import sys
import time
import urllib.error
import urllib.request

API = "https://api.github.com"


def b64url(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def rsa_sign(key_path, msg):
    p = subprocess.run(
        ["openssl", "dgst", "-sha256", "-sign", key_path],
        input=msg, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if p.returncode != 0:
        sys.stderr.write("openssl 签名失败: " + p.stderr.decode(errors="replace"))
        raise SystemExit(3)
    return p.stdout


def make_jwt(app_id, key_path, ttl=540):
    now = int(time.time())
    header = {"alg": "RS256", "typ": "JWT"}
    payload = {"iat": now - 30, "exp": now + ttl, "iss": str(app_id)}
    signing_input = (
        b64url(json.dumps(header, separators=(",", ":")).encode())
        + "."
        + b64url(json.dumps(payload, separators=(",", ":")).encode())
    )
    return signing_input + "." + b64url(rsa_sign(key_path, signing_input.encode()))


def api(method, url, token, body=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Authorization", "Bearer " + token)
    req.add_header("Accept", "application/vnd.github+json")
    req.add_header("X-GitHub-Api-Version", "2022-11-28")
    req.add_header("User-Agent", "saki-gh-app")
    if data:
        req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            raw = r.read().decode()
            return json.loads(raw) if raw else {}
    except urllib.error.HTTPError as e:
        sys.stderr.write("GitHub HTTP %s: %s\n" % (e.code, e.read().decode(errors="replace")[:400]))
        raise SystemExit(4)
    except urllib.error.URLError as e:
        sys.stderr.write("网络错误: %s\n" % e)
        raise SystemExit(4)


def installation_id(jwt, owner):
    installs = api("GET", API + "/app/installations", jwt)
    if not installs:
        sys.stderr.write("这个 App 还没有安装到任何账号\n")
        raise SystemExit(4)
    if owner:
        for it in installs:
            if (it.get("account") or {}).get("login", "").lower() == owner.lower():
                return it["id"]
        sys.stderr.write("没有找到账号 %s 的安装\n" % owner)
        raise SystemExit(4)
    return installs[0]["id"]


def main():
    app_id = os.environ.get("GITHUB_APP_ID", "").strip()
    key_path = os.environ.get("GITHUB_APP_KEY", "").strip()
    owner = ""
    args = sys.argv[1:]
    if "--owner" in args:
        i = args.index("--owner")
        owner = args[i + 1] if i + 1 < len(args) else ""
    if not app_id or not key_path:
        sys.stderr.write("用法: GITHUB_APP_ID=<App ID> GITHUB_APP_KEY=<私钥路径> python3 tools/gh_app_token.py [--owner <账号>]\n")
        raise SystemExit(2)
    if not os.path.isfile(key_path):
        sys.stderr.write("私钥文件不存在: %s\n" % key_path)
        raise SystemExit(2)
    jwt = make_jwt(app_id, key_path)
    iid = installation_id(jwt, owner)
    res = api("POST", "%s/app/installations/%s/access_tokens" % (API, iid), jwt)
    print(res["token"])


def selftest():
    """用临时 RSA 密钥验证 JWT 签名可被公钥验过（不联网）。"""
    key = "/tmp/gh_app_selftest.pem"
    pub = "/tmp/gh_app_selftest.pub"
    subprocess.run(["openssl", "genrsa", "-out", key, "2048"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)
    subprocess.run(["openssl", "rsa", "-in", key, "-pubout", "-out", pub], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)
    jwt = make_jwt("123456", key)
    head, body, sig = jwt.split(".")
    sig_path = "/tmp/gh_app_selftest.sig"
    msg_path = "/tmp/gh_app_selftest.msg"
    with open(sig_path, "wb") as f:
        f.write(base64.urlsafe_b64decode(sig + "=" * (-len(sig) % 4)))
    with open(msg_path, "wb") as f:
        f.write((head + "." + body).encode())
    p = subprocess.run(["openssl", "dgst", "-sha256", "-verify", pub, "-signature", sig_path, msg_path],
                       stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    print("header:", base64.urlsafe_b64decode(head + "=" * (-len(head) % 4)).decode())
    print("payload:", base64.urlsafe_b64decode(body + "=" * (-len(body) % 4)).decode())
    print("verify:", p.stdout.decode().strip() or p.stderr.decode().strip())
    for f in (key, pub, sig_path, msg_path):
        try:
            os.remove(f)
        except OSError:
            pass
    if b"Verified OK" not in p.stdout:
        raise SystemExit(1)
    print("SELFTEST OK")


if __name__ == "__main__":
    if len(sys.argv) > 1 and sys.argv[1] == "--selftest":
        selftest()
    else:
        main()
