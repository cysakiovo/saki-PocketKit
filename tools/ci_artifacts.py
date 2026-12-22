#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""只读获取 GitHub Actions 的运行、日志与 artifact（不向仓库回推任何日志/APK）。

用法：
  GITHUB_TOKEN=... python3 tools/ci_artifacts.py list [--branch fix/full-repair] [--limit 10]
  GITHUB_TOKEN=... python3 tools/ci_artifacts.py logs <run_id> [--out out/ci]
  GITHUB_TOKEN=... python3 tools/ci_artifacts.py fetch <run_id> [--out out/ci] [--name 关键字]

Token 只从环境变量读；缺省仓库 cysakiovo/saki-PocketKit，可用 GITHUB_REPO 覆盖。
日志/artifact 的下载跳转必须去掉 Authorization，否则 blob 存储返回 401（见本机 GitHub 取证记忆）。
"""
import argparse
import json
import os
import pathlib
import sys
import urllib.error
import urllib.parse
import urllib.request

API = "https://api.github.com"
REPO = os.environ.get("GITHUB_REPO", "cysakiovo/saki-PocketKit")


def token():
    t = os.environ.get("GITHUB_TOKEN", "").strip()
    if not t:
        sys.exit("缺少 GITHUB_TOKEN")
    return t


def api(method, path, raw=False):
    req = urllib.request.Request(API + path, method=method,
                                 headers={"Authorization": "Bearer " + token(),
                                          "Accept": "application/vnd.github+json",
                                          "User-Agent": "saki-PocketKit-ci-artifacts"})
    with urllib.request.urlopen(req, timeout=120) as r:
        body = r.read()
        return body if raw else json.loads(body)


def no_redirect(url):
    """GET 一次但不跟随跳转；返回 (status, Location)。下载 blob 时不要带 Authorization。"""
    class NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, *args, **kwargs):
            return None
    opener = urllib.request.build_opener(NoRedirect)
    req = urllib.request.Request(url, headers={"User-Agent": "saki-PocketKit-ci-artifacts"})
    try:
        with opener.open(req, timeout=120) as r:
            return r.status, r.headers.get("Location")
    except urllib.error.HTTPError as e:
        return e.code, e.headers.get("Location")


def download(url, dest):
    req = urllib.request.Request(url, headers={"User-Agent": "saki-PocketKit-ci-artifacts",
                                               "Accept": "application/vnd.github+json"})
    token_value = token()
    # 第一跳（API）带 token；若直接 200 说明是签名 URL，无需 token；若 302 取 Location 后不带 token 下载
    req.add_header("Authorization", "Bearer " + token_value)
    class NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, *args, **kwargs):
            return None
    opener = urllib.request.build_opener(NoRedirect)
    try:
        with opener.open(req, timeout=120) as r:
            data = r.read()
    except urllib.error.HTTPError as e:
        if e.code not in (301, 302, 303, 307, 308):
            raise
        loc = e.headers.get("Location")
        if not loc:
            raise RuntimeError("redirect without Location")
        req2 = urllib.request.Request(loc, headers={"User-Agent": "saki-PocketKit-ci-artifacts"})
        with urllib.request.urlopen(req2, timeout=600) as r2:
            data = r2.read()
    dest = pathlib.Path(dest)
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_bytes(data)
    return len(data)


def cmd_list(args):
    q = urllib.parse.urlencode({"per_page": args.limit,
                                **({"branch": args.branch} if args.branch else {})})
    data = api("GET", f"/repos/{REPO}/actions/runs?{q}")
    for run in data.get("workflow_runs", []):
        print(run["id"], run["name"], run["status"], run.get("conclusion"),
              run["head_sha"][:8], run.get("html_url", ""))


def cmd_logs(args):
    out = pathlib.Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    jobs = api("GET", f"/repos/{REPO}/actions/runs/{args.run_id}/jobs")["jobs"]
    for job in jobs:
        dest = out / f"job-{job['id']}-{job['name'].replace(' ', '_')}.log"
        try:
            n = download(f"https://api.github.com/repos/{REPO}/actions/jobs/{job['id']}/logs", dest)
            print(job["id"], job["name"], job["status"], job.get("conclusion"), n, "->", dest)
        except Exception as e:  # 跑完前日志可能 404
            print(job["id"], job["name"], "logs unavailable:", e)


def cmd_fetch(args):
    out = pathlib.Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    arts = api("GET", f"/repos/{REPO}/actions/runs/{args.run_id}/artifacts")["artifacts"]
    for a in arts:
        if args.name and args.name not in a["name"]:
            continue
        dest = out / (a["name"] + ".zip")
        try:
            n = download(a["archive_download_url"], dest)
            print(a["name"], n, "->", dest)
        except Exception as e:
            print(a["name"], "download failed:", e)


def main():
    p = argparse.ArgumentParser()
    sub = p.add_subparsers(dest="cmd", required=True)
    q = sub.add_parser("list")
    q.add_argument("--branch")
    q.add_argument("--limit", type=int, default=10)
    q.set_defaults(func=cmd_list)
    q = sub.add_parser("logs")
    q.add_argument("run_id", type=int)
    q.add_argument("--out", default="out/ci")
    q.set_defaults(func=cmd_logs)
    q = sub.add_parser("fetch")
    q.add_argument("run_id", type=int)
    q.add_argument("--out", default="out/ci")
    q.add_argument("--name")
    q.set_defaults(func=cmd_fetch)
    args = p.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
