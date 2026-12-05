#!/usr/bin/env python3
"""按 4.6.187～4.7.13 老客户端的解析规则离线校验 docs/update.json。

老客户端判定“更新信息格式不正确”的任一条都会让整份清单作废，所以发版前必须过一遍。
"""
import json
import pathlib
import re
import sys
from urllib.parse import urlparse

LEGACY_HOSTS = {
    "github.com", "api.github.com", "objects.githubusercontent.com",
    "raw.githubusercontent.com", "gh-proxy.com", "ghfast.top", "ghproxy.net",
}
PKG = "com.duanjuzhijia.shortplay"
MAX_BYTES = 80 * 1024 * 1024


def main(path="docs/update.json"):
    o = json.loads(pathlib.Path(path).read_text(encoding="utf-8"))
    errs = []

    def check_source(label, value):
        u = urlparse(value)
        if u.scheme != "https":
            errs.append(f"{label}: 非 https")
        if not u.hostname:
            errs.append(f"{label}: 缺少 host")
        elif u.hostname not in LEGACY_HOSTS and not u.hostname.endswith(".githubusercontent.com"):
            errs.append(f"{label}: 老版本不认的域名 {u.hostname}")

    if o.get("schema") != 2:
        errs.append("schema != 2")
    if o.get("packageName") != PKG:
        errs.append("packageName 不匹配")
    if not isinstance(o.get("versionCode"), int):
        errs.append("versionCode 非整数")
    if not re.fullmatch(r"\d+(\.\d+){1,3}", str(o.get("versionName", ""))):
        errs.append("versionName 格式不对")

    apk = o.get("apk") or {}
    check_source("apk.url", apk.get("url", ""))
    mirrors = apk.get("mirrors") or []
    if len(mirrors) > 6:
        errs.append("mirrors 超过 6 条")
    for i, m in enumerate(mirrors):
        check_source(f"apk.mirrors[{i}]", m)  # 老版本逐条校验，必须都在白名单内
    if not re.fullmatch(r"[0-9a-f]{64}", apk.get("sha256", "")):
        errs.append("sha256 不是 64 位小写十六进制")
    if not isinstance(apk.get("size"), int) or not 0 < apk["size"] <= MAX_BYTES:
        errs.append("size 越界")

    fast = apk.get("fastMirrors") or []
    if fast:
        if len(fast) > 6:
            errs.append("fastMirrors 超过 6 条")
        for i, m in enumerate(fast):
            if not m.strip().lower().startswith("https://"):
                errs.append(f"fastMirrors[{i}] 非 https")

    if errs:
        print("FAIL")
        for e in errs:
            print(" -", e)
        return 1
    print(f"OK  version={o['versionName']}({o['versionCode']}) size={apk['size']} mirrors={len(mirrors)} fast={len(fast)}")
    return 0


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:]))
