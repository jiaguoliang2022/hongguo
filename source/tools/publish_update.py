#!/usr/bin/env python3
"""唐三果在线更新发布工具。

用法：
  python3 tools/publish_update.py init
  python3 tools/publish_update.py stage --apk 路径 --version 4.6.181 --version-code 42781 --notes-file 说明.txt
  python3 tools/publish_update.py promote --version 4.6.181
  python3 tools/publish_update.py status

依赖：paramiko。服务器账号从 ~/.hg_guard/config.json 读取，密码不写入本文件。
"""
import argparse
import hashlib
import json
import os
import posixpath
import sys
import time
from datetime import datetime, timezone, timedelta

import paramiko

CONFIG_PATH = os.path.expanduser("~/.hg_guard/config.json")
REMOTE_ROOT = "/opt/1panel/www/sites/tangsan/index/TV/ck/app"
PUBLIC_BASE = "http://193.123.86.190:14888/TV/ck/app"
PACKAGE_NAME = "com.duanjuzhijia.shortplay"
MIN_SDK = 23


def load_cfg():
    with open(CONFIG_PATH, "r", encoding="utf-8") as f:
        return json.load(f)


def connect():
    cfg = load_cfg()
    c = paramiko.SSHClient()
    c.set_missing_host_key_policy(paramiko.AutoAddPolicy())
    c.connect(cfg["host"], port=cfg.get("port", 22), username=cfg["user"],
              password=cfg["password"], timeout=20)
    return c


def run(c, cmd, timeout=60):
    stdin, stdout, stderr = c.exec_command(cmd, timeout=timeout)
    out = stdout.read().decode("utf-8", "replace").strip()
    err = stderr.read().decode("utf-8", "replace").strip()
    rc = stdout.channel.recv_exit_status()
    if rc != 0:
        raise RuntimeError(f"remote command failed ({rc}): {cmd}\n{err}")
    return out


def ensure_dirs(c):
    for d in ("packages", "notes", "history", "staging"):
        run(c, f"mkdir -p {REMOTE_ROOT}/{d}")


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def now_iso():
    return datetime.now(timezone(timedelta(hours=8))).isoformat(timespec="seconds")


def safe_name(version):
    return f"santangguo-{version}.apk"


def upload(c, local, remote):
    sftp = c.open_sftp()
    try:
        sftp.put(local, remote)
        sftp.chmod(remote, 0o644)
    finally:
        sftp.close()


def download_text(c, remote):
    sftp = c.open_sftp()
    try:
        with sftp.open(remote, "r") as f:
            return f.read().decode("utf-8", "replace")
    finally:
        sftp.close()


def remote_exists(c, path):
    try:
        sftp = c.open_sftp()
        try:
            sftp.stat(path)
            return True
        finally:
            sftp.close()
    except IOError:
        return False


def build_manifest(args, apk_path, notes_text):
    size = os.path.getsize(apk_path)
    digest = sha256_file(apk_path)
    name = safe_name(args.version)
    manifest = {
        "schema": 2,
        "packageName": PACKAGE_NAME,
        "versionCode": args.version_code,
        "versionName": args.version,
        "minSdk": MIN_SDK,
        "channel": args.channel,
        "publishedAt": now_iso(),
        "apk": {
            "name": name,
            "size": size,
            "sha256": digest,
            "url": f"{PUBLIC_BASE}/packages/{name}",
        },
        "notes": notes_text.strip()[:1200],
        "notesUrl": f"{PUBLIC_BASE}/notes/{args.version}.txt",
        "rollout": args.rollout,
        "mandatory": args.mandatory,
        "revokedVersionCodes": [],
    }
    return manifest, digest, size


def cmd_init(args):
    c = connect()
    try:
        ensure_dirs(c)
        run(c, f"chmod 755 {REMOTE_ROOT} {REMOTE_ROOT}/packages {REMOTE_ROOT}/notes {REMOTE_ROOT}/history {REMOTE_ROOT}/staging")
        print(f"已创建：{REMOTE_ROOT}")
        print(run(c, f"ls -la {REMOTE_ROOT}"))
    finally:
        c.close()


def cmd_stage(args):
    if not os.path.isfile(args.apk):
        sys.exit(f"APK 不存在：{args.apk}")
    with open(args.notes_file, "r", encoding="utf-8") as f:
        notes_text = f.read()
    manifest, digest, size = build_manifest(args, args.apk, notes_text)
    name = manifest["apk"]["name"]
    c = connect()
    try:
        ensure_dirs(c)
        stage_dir = f"{REMOTE_ROOT}/staging/{args.version}"
        run(c, f"mkdir -p {stage_dir}")
        local_manifest = f"/tmp/update-{args.version}.json"
        with open(local_manifest, "w", encoding="utf-8") as f:
            json.dump(manifest, f, ensure_ascii=False, indent=2)
        upload(c, args.apk, f"{stage_dir}/{name}")
        upload(c, args.notes_file, f"{stage_dir}/{args.version}.txt")
        upload(c, local_manifest, f"{stage_dir}/update.json")
        remote_hash = run(c, f"sha256sum {stage_dir}/{name} | awk '{{print $1}}'")
        if remote_hash != digest:
            raise RuntimeError(f"远端哈希不一致：{remote_hash} != {digest}")
        print(f"staging 完成：{stage_dir}")
        print(f"版本：{args.version} / versionCode {args.version_code}")
        print(f"大小：{size} bytes")
        print(f"SHA-256：{digest}")
        print(f"暂未切换稳定版，确认后执行：python3 tools/publish_update.py promote --version {args.version}")
    finally:
        c.close()


def cmd_promote(args):
    c = connect()
    try:
        stage_dir = f"{REMOTE_ROOT}/staging/{args.version}"
        if not remote_exists(c, f"{stage_dir}/update.json"):
            sys.exit(f"staging 不存在：{stage_dir}")
        manifest = json.loads(download_text(c, f"{stage_dir}/update.json"))
        name = manifest["apk"]["name"]
        apk_remote = f"{stage_dir}/{name}"
        if not remote_exists(c, apk_remote):
            sys.exit(f"staging APK 不存在：{apk_remote}")

        digest = manifest["apk"]["sha256"]
        remote_hash = run(c, f"sha256sum {apk_remote} | awk '{{print $1}}'")
        if remote_hash != digest:
            raise RuntimeError(f"staging 哈希不一致：{remote_hash} != {digest}")

        backup = f"{REMOTE_ROOT}/history/update-before-{args.version}.json"
        if remote_exists(c, f"{REMOTE_ROOT}/update.json"):
            run(c, f"cp {REMOTE_ROOT}/update.json {backup}")
        run(c, f"cp {apk_remote} {REMOTE_ROOT}/packages/{name}")
        notes_src = f"{stage_dir}/{args.version}.txt"
        if remote_exists(c, notes_src):
            run(c, f"cp {notes_src} {REMOTE_ROOT}/notes/{args.version}.txt")

        history = dict(manifest)
        history["promotedAt"] = now_iso()
        local_history = f"/tmp/history-{args.version}.json"
        with open(local_history, "w", encoding="utf-8") as f:
            json.dump(history, f, ensure_ascii=False, indent=2)
        upload(c, local_history, f"{REMOTE_ROOT}/history/update-{args.version}.json")

        local_manifest = f"/tmp/promote-{args.version}.json"
        with open(local_manifest, "w", encoding="utf-8") as f:
            json.dump(manifest, f, ensure_ascii=False, indent=2)
        upload(c, local_manifest, f"{REMOTE_ROOT}/update.json.tmp")
        run(c, f"mv {REMOTE_ROOT}/update.json.tmp {REMOTE_ROOT}/update.json")
        run(c, f"chmod 644 {REMOTE_ROOT}/update.json {REMOTE_ROOT}/packages/{name}")
        print(f"已切换稳定版：{args.version}")
        print(f"地址：{PUBLIC_BASE}/update.json")
    finally:
        c.close()


def cmd_status(args):
    c = connect()
    try:
        ensure_dirs(c)
        print(run(c, f"ls -la {REMOTE_ROOT}"))
        if remote_exists(c, f"{REMOTE_ROOT}/update.json"):
            print("--- update.json ---")
            print(download_text(c, f"{REMOTE_ROOT}/update.json"))
    finally:
        c.close()


def main():
    p = argparse.ArgumentParser()
    sub = p.add_subparsers(dest="cmd", required=True)

    s = sub.add_parser("init")
    s.set_defaults(func=cmd_init)

    s = sub.add_parser("stage")
    s.add_argument("--apk", required=True)
    s.add_argument("--version", required=True)
    s.add_argument("--version-code", type=int, required=True)
    s.add_argument("--notes-file", required=True)
    s.add_argument("--channel", default="stable")
    s.add_argument("--rollout", type=int, default=100)
    s.add_argument("--mandatory", action="store_true")
    s.set_defaults(func=cmd_stage)

    s = sub.add_parser("promote")
    s.add_argument("--version", required=True)
    s.set_defaults(func=cmd_promote)

    s = sub.add_parser("status")
    s.set_defaults(func=cmd_status)

    args = p.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
