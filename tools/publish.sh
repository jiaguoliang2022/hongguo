#!/usr/bin/env bash
# 唐三果一键发版：同步源码快照 → 提交推送 → 触发 CI → 轮询 → 下载校验
#
# 用法：
#   ./tools/publish.sh 4.7.20 50039 "这一版修了什么"
#   ./tools/publish.sh 4.7.20 50039 "说明" --dry    只同步源码并显示改了什么，不提交
#
# 约定：
#   - 主代码目录 ../src159（相对脚本所在仓库），快照目录 ./source
#   - source/ 不包含 keystore、keystore.properties、local.properties、构建产物、日志
#   - 版本名/版本号必须大于线上（脚本会与 docs/update.json 比对）
set -euo pipefail

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SRC_DIR="${SRC_DIR:-$REPO_DIR/../src159}"
OWNER_REPO="jiaguoliang2022/hongguo"
WORKFLOW="android-release.yml"
PKG="com.duanjuzhijia.shortplay"

VER="${1:-}"; CODE="${2:-}"; NOTES="${3:-}"; MODE="${4:-}"
[ -z "$VER" ] || [ -z "$CODE" ] && { echo "用法: $0 <版本名> <版本号> \"<更新说明>\" [--dry]"; exit 1; }

cd "$REPO_DIR"
TOKEN="$(git remote get-url origin | sed -E 's#https://x-access-token:([^@]+)@.*#\1#')"
[ -n "$TOKEN" ] || { echo "!! 无法从 remote 提取 token"; exit 1; }

# ---------- 0. 版本号必须递增 ----------
CUR_TOML_VERSION="$(curl -sSL "https://raw.githubusercontent.com/$OWNER_REPO/main/docs/update.json" | python3 -c 'import sys,json;d=json.load(sys.stdin);print(d["versionName"],d["versionCode"])')"
CUR_VER="${CUR_TOML_VERSION% *}"; CUR_CODE="${CUR_TOML_VERSION#* }"
echo ">> 线上当前: $CUR_VER($CUR_CODE) → 准备发: $VER($CODE)"
python3 - "$CUR_CODE" "$CODE" <<'PY' || exit 1
import sys
cur,new=int(sys.argv[1]),int(sys.argv[2])
if new<=cur:
    print(f"!! 版本号必须大于线上 {cur}，现在给的是 {new}")
    sys.exit(1)
PY

# ---------- 1. 同步源码快照 ----------
[ -d "$SRC_DIR" ] || { echo "!! 找不到主代码目录 $SRC_DIR"; exit 1; }
echo ">> 同步源码快照 $SRC_DIR → source/"
rsync -a --delete \
  --exclude 'build/' --exclude '.gradle/' --exclude '.kotlin/' \
  --exclude 'keystore/' --exclude 'keystore.properties' --exclude 'local.properties' \
  --exclude '*.log' --exclude '.git/' \
  "$SRC_DIR/" "$REPO_DIR/source/"

CHANGED="$(git status --porcelain | wc -l | tr -d ' ')"
echo ">> 快照变更文件数: $CHANGED"
git status --porcelain | head -20

if [ "$MODE" = "--dry" ]; then
  echo ">> --dry 模式，到此为止（未提交、未触发构建）"
  exit 0
fi

# ---------- 2. 提交推送 ----------
if [ "$CHANGED" != "0" ]; then
  git add -A
  git commit -q -m "release $VER: 同步源码快照"
  echo ">> 已提交源码快照"
else
  echo ">> 源码无变化，跳过提交"
fi
git pull -q --rebase origin main
git push -q origin main
echo ">> 已推送 main"

# ---------- 3. 触发 CI ----------
echo ">> 触发 CI 构建 $VER($CODE)"
python3 - "$VER" "$CODE" "$NOTES" > /tmp/hg_dispatch.json <<'PY'
import json,sys
print(json.dumps({"ref":"main","inputs":{"versionName":sys.argv[1],"versionCode":sys.argv[2],"notes":sys.argv[3]}}))
PY
code=$(curl -sS -o /tmp/hg_dispatch.out -w '%{http_code}' -X POST \
  "https://api.github.com/repos/$OWNER_REPO/actions/workflows/$WORKFLOW/dispatches" \
  -H "Authorization: token $TOKEN" -H 'Accept: application/vnd.github+json' \
  --data-binary @/tmp/hg_dispatch.json)
[ "$code" = "204" ] || { echo "!! 触发失败 HTTP $code $(cat /tmp/hg_dispatch.out)"; exit 1; }
sleep 8

# ---------- 4. 轮询 ----------
RUN_ID=$(curl -sS -H "Authorization: token $TOKEN" \
  "https://api.github.com/repos/$OWNER_REPO/actions/runs?per_page=1" \
  | python3 -c 'import sys,json;print(json.load(sys.stdin)["workflow_runs"][0]["id"])')
echo ">> run $RUN_ID"

for i in $(seq 1 60); do
  STATUS=$(curl -sS -H "Authorization: token $TOKEN" "https://api.github.com/repos/$OWNER_REPO/actions/runs/$RUN_ID" \
    | python3 -c 'import sys,json;d=json.load(sys.stdin);print(d["status"],d["conclusion"] or "-")')
  set -- $STATUS
  echo "   [$i] $1 / $2"
  [ "$1" = "completed" ] && break
  sleep 15
done
[ "$2" = "success" ] || {
  echo "!! 构建未成功，失败的步骤："
  curl -sS -H "Authorization: token $TOKEN" "https://api.github.com/repos/$OWNER_REPO/actions/runs/$RUN_ID/jobs" \
    | python3 -c 'import sys,json
for j in json.load(sys.stdin)["jobs"]:
  for s in j["steps"]:
    if s["conclusion"] not in ("success","skipped"): print("  -",s["number"],s["name"],s["conclusion"])'
  exit 1
}

# ---------- 5. 下载校验 ----------
REL="https://github.com/$OWNER_REPO/releases/download/tangsanguo-$VER"
OUT="${OUT_DIR:-$REPO_DIR/../../output}"
mkdir -p "$OUT"
echo ">> 下载产物到 $OUT"
curl -sSL -o "$OUT/santangguo-$VER.apk" "$REL/santangguo-$VER.apk"
curl -sSL -o "$OUT/santangguo-$VER-source.zip" "$REL/santangguo-$VER-source.zip"

# raw 走 CDN，推送后可能有几十秒缓存；等清单真的翻到新版再核对，避免误报不匹配。
for i in $(seq 1 30); do
  curl -sSL "https://raw.githubusercontent.com/$OWNER_REPO/main/docs/update.json" -o /tmp/hg_update.json
  got=$(python3 -c 'import json;d=json.load(open("/tmp/hg_update.json"));print(d["versionName"])' 2>/dev/null)
  [ "$got" = "$VER" ] && break
  echo "   清单还没翻到 $VER（当前 $got），等 10 秒"
  sleep 10
done
python3 - "$OUT" "$VER" "$CODE" <<'PY'
import hashlib,json,os,sys
out,ver,code=sys.argv[1],sys.argv[2],int(sys.argv[3])
d=json.load(open('/tmp/hg_update.json'))
apk=os.path.join(out,f'santangguo-{ver}.apk')
h=hashlib.sha256(open(apk,'rb').read()).hexdigest()
print(f"   清单版本 {d['versionName']}({d['versionCode']}) 期望 {ver}({code})")
print(f"   APK {os.path.getsize(apk)} 字节   sha256 {h}")
ok = d['versionName']==ver and d['versionCode']==code and d['apk']['sha256']==h
print("   校验 " + ("通过" if ok else "不匹配！！"))
sys.exit(0 if ok else 1)
PY
echo ">> 完成：$VER 已发布，产物在 $OUT"
