#!/usr/bin/env python3
"""生成 docs/update.json —— 只允许“老版本都认”的域名出现在 url / mirrors。

背景：4.7.12 起把新加速域名写进 mirrors，结果 4.7.11 及更老的客户端在解析清单时
对 mirrors 的每一条都做域名白名单校验，撞到白名单外域名就整份判“更新信息格式不正确”，
老用户被永久挡在更新之外。

规则（后续发版必须遵守）：
  * apk.url / apk.mirrors 只能是 LEGACY_HOSTS 里的域名；
  * 新加速线路一律只放进 apk.fastMirrors（老版本忽略该字段，新版本会用它）；
  * sha256 必须 64 位小写十六进制，size 必须与真实文件一致。

用法：
  python3 tools/make_update_json.py --version 4.7.14 --code 50033 \
      --apk output/santangguo-4.7.14.apk --tag tangsanguo-4.7.14 --notes "…"
"""
import argparse
import hashlib
import json
import pathlib
import sys

# 4.6.187 / 4.7.6 / 4.7.10 / 4.7.11 客户端 UPDATE_HOSTS 的交集
LEGACY_HOSTS = {
    "github.com",
    "api.github.com",
    "objects.githubusercontent.com",
    "raw.githubusercontent.com",
    "gh-proxy.com",
    "ghfast.top",   # 已失效，不再使用，仅保留兼容认知
    "ghproxy.net",  # 已超时，不再使用
}
PRIMARY_PREFIX = "https://gh-proxy.com/"
FAST_PREFIXES = [
    "https://gh-proxy.org/",
    "https://ghproxy.imciel.com/",
    "https://ghfile.geekertao.top/",
]
OWNER_REPO = "jiaguoliang2022/hongguo"
PACKAGE_NAME = "com.duanjuzhijia.shortplay"


def sha256_of(path: pathlib.Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--version", required=True)
    ap.add_argument("--code", required=True, type=int)
    ap.add_argument("--apk", required=True)
    ap.add_argument("--tag", required=True)
    ap.add_argument("--notes", required=True)
    ap.add_argument("--apk-name", default=None)
    ap.add_argument("--mandatory", action="store_true")
    args = ap.parse_args()

    apk = pathlib.Path(args.apk)
    name = args.apk_name or f"santangguo-{args.version}.apk"
    direct = f"https://github.com/{OWNER_REPO}/releases/download/{args.tag}/{name}"

    manifest = {
        "schema": 2,
        "packageName": PACKAGE_NAME,
        "versionCode": args.code,
        "versionName": args.version,
        "minSdk": 23,
        "mandatory": bool(args.mandatory),
        "rollout": 100,
        "notes": args.notes,
        "apk": {
            "name": name,
            "size": apk.stat().st_size,
            "sha256": sha256_of(apk),
            # 老版本只认这两个位置，固定 GitHub 直连 + gh-proxy.com
            "url": PRIMARY_PREFIX + direct,
            "mirrors": [direct],
            # 新加速线路只放这里，老版本会忽略字段，不会因此解析失败
            "fastMirrors": [p + direct for p in FAST_PREFIXES],
        },
    }
    from urllib.parse import urlparse
    for key in ("url",):
        host = urlparse(manifest["apk"][key]).hostname
        assert host in LEGACY_HOSTS, f"{key} 用了老版本不认的域名: {host}"
    for u in manifest["apk"]["mirrors"]:
        host = urlparse(u).hostname
        assert host in LEGACY_HOSTS, f"mirrors 用了老版本不认的域名: {host}"
    assert len(manifest["apk"]["sha256"]) == 64

    out = pathlib.Path("docs/update.json")
    out.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"wrote {out} ({out.stat().st_size}B) version={args.version} sha={manifest['apk']['sha256'][:16]}…")
    return 0


if __name__ == "__main__":
    sys.exit(main())
