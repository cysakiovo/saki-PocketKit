#!/usr/bin/env python3
"""发布到阿里云 OSS（对象存储）：上传 APK、生成并上传 version.json，再从公网校验。

用法：
  OSS_AK_ID=... OSS_AK_SECRET=... OSS_BUCKET=<bucket> OSS_ENDPOINT=oss-cn-chengdu.aliyuncs.com \
      python3 tools/publish_oss.py <apk路径> [更新说明]

可选环境变量：
  OSS_PREFIX=update            对象键前缀（默认 update）
  OSS_PUBLIC_BASE=https://...  version.json 里 apkUrl 的前缀
                               （默认 https://<bucket>.<endpoint>/<prefix>）
  AAPT2=...                    aapt2 路径（默认 /opt/android-sdk/build-tools/35.0.0/aapt2）

要求：Bucket 读写权限为「公共读」（App 只做匿名 GET）。
AccessKey 只从环境变量读，不写进任何文件。
只用标准库；签名是 OSS V4（OSS4-HMAC-SHA256，payload 固定 UNSIGNED-PAYLOAD）。
注意：新建 Bucket 已禁止 V1 签名（报错 V1 signature is forbidden），必须用 V4。
"""
import base64
import hashlib
import hmac
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from email.utils import formatdate

APK_CTYPE = "application/vnd.android.package-archive"
JSON_CTYPE = "application/json; charset=utf-8"


def fail(msg):
    print("错误：" + msg, file=sys.stderr)
    sys.exit(2)


def oss_region(endpoint):
    """oss-cn-chengdu.aliyuncs.com -> cn-chengdu"""
    host = endpoint.split(":")[0]
    parts = host.split(".")
    if parts and parts[0].startswith("oss-"):
        return parts[0][4:]
    return os.environ.get("OSS_REGION", "")


def uri_encode(s):
    out = []
    for ch in s:
        if ch.isalnum() or ch in "-._~" or ch == "/":
            out.append(ch)
        else:
            out.append("".join("%%%02X" % b for b in ch.encode("utf-8")))
    return "".join(out)


def oss_v4_headers(ak_id, ak_secret, verb, bucket, key, region, ctype=None, query=""):
    """OSS V4 签名（OSS4-HMAC-SHA256，payload 固定 UNSIGNED-PAYLOAD）。

    规范请求 = 动词\n规范 URI\n规范查询串\n规范头（每行 name:value\n）\nAdditionalHeaders\nUNSIGNED-PAYLOAD
    """
    ts = time.strftime("%Y%m%dT%H%M%SZ", time.gmtime())
    date = ts[:8]
    headers = {"x-oss-content-sha256": "UNSIGNED-PAYLOAD", "x-oss-date": ts}
    if ctype:
        headers["content-type"] = ctype
    canonical_headers = "".join("%s:%s\n" % (k, v) for k, v in sorted(headers.items()))
    canonical_request = (verb + "\n" + "/" + bucket + "/" + uri_encode(key) + "\n"
                         + query + "\n" + canonical_headers + "\n" + "\n" + "UNSIGNED-PAYLOAD")
    scope = "%s/%s/oss/aliyun_v4_request" % (date, region)
    sts = ("OSS4-HMAC-SHA256\n" + ts + "\n" + scope + "\n"
           + hashlib.sha256(canonical_request.encode("utf-8")).hexdigest())
    k = hmac.new(("aliyun_v4" + ak_secret).encode("utf-8"), date.encode("utf-8"), hashlib.sha256).digest()
    k = hmac.new(k, region.encode("utf-8"), hashlib.sha256).digest()
    k = hmac.new(k, b"oss", hashlib.sha256).digest()
    k = hmac.new(k, b"aliyun_v4_request", hashlib.sha256).digest()
    sig = hmac.new(k, sts.encode("utf-8"), hashlib.sha256).hexdigest()
    out = dict(headers)
    out["Authorization"] = "OSS4-HMAC-SHA256 Credential=%s/%s,Signature=%s" % (ak_id, scope, sig)
    return out


def oss_put(endpoint, bucket, key, data, ctype, ak_id, ak_secret):
    region = oss_region(endpoint)
    url = "https://%s.%s/%s" % (bucket, endpoint, urllib.parse.quote(key))
    req = urllib.request.Request(url, data=data, method="PUT")
    for name, value in oss_v4_headers(ak_id, ak_secret, "PUT", bucket, key, region, ctype).items():
        req.add_header(name, value)
    try:
        with urllib.request.urlopen(req, timeout=900) as resp:
            return resp.status
    except urllib.error.HTTPError as e:
        body = e.read().decode("utf-8", "replace")
        fail("PUT %s 失败 HTTP %s\n%s" % (key, e.code, body))
    except urllib.error.URLError as e:
        fail("PUT %s 网络失败：%s" % (key, e.reason))


def read_version(apk, aapt2):
    try:
        out = subprocess.run([aapt2, "dump", "badging", apk],
                             capture_output=True, text=True, check=True).stdout
    except Exception as e:  # noqa: BLE001
        fail("aapt2 dump badging 失败：%s" % e)
    vc = re.search(r"versionCode='(\d+)'", out)
    vn = re.search(r"versionName='([^']+)'", out)
    if not vc or not vn:
        fail("无法从 APK 读取版本号")
    return int(vc.group(1)), vn.group(1)


def http_get(url, headers=None, timeout=600):
    req = urllib.request.Request(url, headers=headers or {"User-Agent": "Mozilla/5.0"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.status, r.read()


def verify_apk(url, sha, size):
    st, head = http_get(url, {"User-Agent": "Mozilla/5.0", "Range": "bytes=0-1023"})
    ok_range = (st == 206 and len(head) == 1024)
    print("  Range 0-1023 -> %s, %d 字节 %s" % (st, len(head), "OK" if ok_range else "异常"))
    st, body = http_get(url)
    got = hashlib.sha256(body).hexdigest()
    ok_full = (st == 200 and len(body) == size and got == sha)
    print("  整包 -> %s, %d 字节, sha256 %s %s"
          % (st, len(body), got, "OK" if ok_full else "与本地不一致"))
    if not (ok_range and ok_full):
        fail("公网校验失败：" + url)


def verify_json(url, expect):
    st, body = http_get(url)
    ok = (st == 200 and body.strip() == expect.strip())
    print("  version.json -> %s, %d 字节 %s" % (st, len(body), "OK" if ok else "与本地上传内容不一致"))
    if not ok:
        fail("公网校验失败：" + url)


def main():
    if len(sys.argv) < 2:
        fail("用法: publish_oss.py <apk路径> [更新说明]")
    apk = sys.argv[1]
    changelog = sys.argv[2] if len(sys.argv) > 2 else ""

    for name in ("OSS_AK_ID", "OSS_AK_SECRET", "OSS_BUCKET", "OSS_ENDPOINT"):
        if not os.environ.get(name):
            fail("缺少环境变量 " + name)
    ak_id = os.environ["OSS_AK_ID"]
    ak_secret = os.environ["OSS_AK_SECRET"]
    bucket = os.environ["OSS_BUCKET"]
    endpoint = os.environ["OSS_ENDPOINT"].replace("https://", "").strip("/")
    prefix = os.environ.get("OSS_PREFIX", "update").strip("/")
    public_base = os.environ.get(
        "OSS_PUBLIC_BASE", "https://%s.%s/%s" % (bucket, endpoint, prefix)).rstrip("/")
    aapt2 = os.environ.get("AAPT2", "/opt/android-sdk/build-tools/35.0.0/aapt2")

    with open(apk, "rb") as f:
        data = f.read()
    sha = hashlib.sha256(data).hexdigest()
    size = len(data)
    vc, vn = read_version(apk, aapt2)
    name = os.path.basename(apk)
    # 默认 .zip：阿里云 OSS 禁止用默认公网域名分发 .apk（实测 400 ApkDownloadForbidden），见 DECISIONS.md D-16
    suffix = (os.environ.get("OSS_APK_SUFFIX", ".zip").strip() or ".zip")
    remote = name[:-4] + suffix if name.lower().endswith(".apk") else name
    ctype = "application/zip" if remote.lower().endswith(".zip") else APK_CTYPE

    version = {
        "versionCode": vc,
        "versionName": vn,
        "apkUrl": "%s/%s" % (public_base, remote),
        "sha256": sha,
        "size": size,
        "changelog": changelog,
        "force": False,
    }
    vjson = json.dumps(version, ensure_ascii=False, indent=2).encode("utf-8")

    apk_key = "%s/%s" % (prefix, remote)
    ver_key = "%s/version.json" % prefix
    print("上传 %s（%d 字节）..." % (apk_key, size))
    print("  HTTP", oss_put(endpoint, bucket, apk_key, data, ctype, ak_id, ak_secret))
    print("上传 %s ..." % ver_key)
    print("  HTTP", oss_put(endpoint, bucket, ver_key, vjson, JSON_CTYPE, ak_id, ak_secret))

    root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    os.makedirs(os.path.join(root, "dist"), exist_ok=True)
    with open(os.path.join(root, "dist", "version.json"), "wb") as f:
        f.write(vjson)

    print("公网校验 %s" % public_base)
    verify_apk("%s/%s" % (public_base, remote), sha, size)
    verify_json("%s/version.json" % public_base, vjson)
    print("published: %s/%s (%d bytes, sha256 %s)" % (public_base, remote, size, sha))


if __name__ == "__main__":
    main()
