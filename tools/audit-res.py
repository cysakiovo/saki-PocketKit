#!/usr/bin/env python3
# 资源引用核查：源码里的 R.string / R.array / R.drawable / R.mipmap 是否都有定义。
# 用法：python3 tools/audit-res.py（任意目录均可）
# 已知误报：android.R.drawable.* 会被当成项目资源（DownloadService/EnhanceService 的通知图标）。
import io, os, re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, 'app', 'src', 'main', 'res')
SRC = os.path.join(ROOT, 'app', 'src', 'main', 'java')


def values_names(kind):
    out = set()
    pat = re.compile('<' + kind + r'\s+name="([^"]+)"')
    for d in sorted(os.listdir(RES)):
        if not d.startswith('values'):
            continue
        for f in sorted(os.listdir(os.path.join(RES, d))):
            if f.endswith('.xml'):
                out.update(pat.findall(io.open(os.path.join(RES, d, f), encoding='utf-8').read()))
    return out


def file_names(prefixes):
    out = set()
    for d in sorted(os.listdir(RES)):
        sub = os.path.join(RES, d)
        if not os.path.isdir(sub):
            continue
        if not any(d.startswith(p) for p in prefixes):
            continue
        for f in os.listdir(sub):
            out.add(f.rsplit('.', 1)[0])
    return out


strings = values_names('string')
arrays = values_names('string-array')
drawables = file_names(['drawable', 'mipmap'])

refs_s, refs_a, refs_d = set(), set(), set()
for base, _, files in os.walk(SRC):
    for f in files:
        if not f.endswith('.kt'):
            continue
        t = io.open(os.path.join(base, f), encoding='utf-8').read()
        refs_s.update(re.findall(r'R\.string\.([A-Za-z0-9_]+)', t))
        refs_a.update(re.findall(r'R\.array\.([A-Za-z0-9_]+)', t))
        refs_d.update(re.findall(r'R\.drawable\.([A-Za-z0-9_]+)', t))
        refs_d.update(re.findall(r'R\.mipmap\.([A-Za-z0-9_]+)', t))

missing_s = sorted(refs_s - strings)
missing_a = sorted(refs_a - arrays)
missing_d = sorted(refs_d - drawables)
print('missing string:  ', missing_s[:20], 'count', len(missing_s))
print('missing array:   ', missing_a, 'count', len(missing_a))
print('missing drawable:', missing_d, 'count', len(missing_d))
print('strings defs', len(strings), 'refs', len(refs_s))

ok = not missing_s and not missing_a and not [m for m in missing_d if m not in ('stat_sys_download', 'stat_sys_upload')]
print('RESULT', 'OK' if ok else 'FAIL')
raise SystemExit(0 if ok else 1)
