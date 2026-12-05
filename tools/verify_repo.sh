#!/usr/bin/env bash
# 仓库一致性自检：只读，不改任何东西。
# 检查四件事：
#   1. source/ 快照与主代码 src159 是否一致（排除 keystore/local.properties/构建产物）
#   2. 三处 update.json（Pages / raw / Release）版本、大小、sha256 是否完全一致
#   3. versions.json 是否完整覆盖 4.7.0 起每个版本，且与各 Release 资产对得上
#   4. 崩溃上报开关 crash.json 的指向是否正确
# 有 FAIL 时退出码非 0，可直接挂到定时任务上做巡检。
set -uo pipefail
REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SRC_DIR="${SRC_DIR:-$REPO_DIR/../src159}"
OWNER_REPO="jiaguoliang2022/hongguo"
PAGES="https://jiaguoliang2022.github.io/hongguo"
TOKEN="$(git -C "$REPO_DIR" remote get-url origin | sed -E 's#https://x-access-token:([^@]+)@.*#\1#')"
GH=(-H "Authorization: token $TOKEN" -H "Accept: application/vnd.github+json")
FAIL=0
fail(){ echo "  FAIL  $*"; FAIL=1; }
ok(){ echo "  ok    $*"; }

echo "== 1. 源码快照 vs 主代码 =="
if [ -d "$SRC_DIR" ]; then
  DIFF=$(rsync -an --delete --itemize-changes \
    --exclude 'build/' --exclude '.gradle/' --exclude '.kotlin/' \
    --exclude 'keystore/' --exclude 'keystore.properties' --exclude 'local.properties' \
    --exclude '*.log' --exclude '.git/' \
    "$SRC_DIR/" "$REPO_DIR/source/" | grep -v '^\.d' || true)
  if [ -z "$DIFF" ]; then ok "source/ 与 src159 完全一致"
  else fail "source/ 与 src159 有差异："; echo "$DIFF" | head -15; fi
else
  fail "找不到主代码目录 $SRC_DIR"
fi

echo "== 2. 三处 update.json =="
for pair in "Pages:$PAGES/update.json?ts=$(date +%s)" \
            "raw:https://raw.githubusercontent.com/$OWNER_REPO/main/docs/update.json" \
            "Release:https://github.com/$OWNER_REPO/releases/latest/download/update.json"; do
  label=${pair%%:*}; url=${pair#*:}
  body=$(curl -sSL --max-time 30 --retry 3 --retry-delay 2 "$url")
  echo "$body" > "/tmp/hg_upd_$label.json"
  v=$(echo "$body" | python3 -c 'import sys,json;d=json.load(sys.stdin);print(d["versionName"],d["versionCode"],d["apk"]["size"],d["apk"]["sha256"])' 2>/dev/null)
  if [ -z "$v" ]; then fail "$label 取不到或格式不对"; else ok "$label → $v"; fi
done
A=$(python3 -c 'import json;d=json.load(open("/tmp/hg_upd_Pages.json"));print(d["apk"]["sha256"])' 2>/dev/null)
B=$(python3 -c 'import json;d=json.load(open("/tmp/hg_upd_raw.json"));print(d["apk"]["sha256"])' 2>/dev/null)
C=$(python3 -c 'import json;d=json.load(open("/tmp/hg_upd_Release.json"));print(d["apk"]["sha256"])' 2>/dev/null)
if [ -n "$A" ] && [ "$A" = "$B" ] && [ "$B" = "$C" ]; then ok "三处 sha256 一致"; else fail "三处 sha256 不一致"; fi

echo "== 3. versions.json 完整性与资产核对 =="
curl -sSL --max-time 40 --retry 3 --retry-delay 2 "${GH[@]}" "https://api.github.com/repos/$OWNER_REPO/releases?per_page=100" -o /tmp/hg_rel.json
curl -sSL --max-time 30 "$PAGES/versions.json?ts=$(date +%s)" -o /tmp/hg_ver.json
python3 - <<'PY' || FAIL=1
import json,re,sys
rel=json.load(open('/tmp/hg_rel.json'))
if not isinstance(rel,list):
    print(f"  FAIL  Releases 接口异常：{str(rel)[:200]}"); sys.exit(1)
ver=json.load(open('/tmp/hg_ver.json'))
items=ver['versions'] if isinstance(ver,dict) and 'versions' in ver else ver
names=[]
for it in items:
    n=it.get('versionName') or it.get('version') or it.get('name') if isinstance(it,dict) else str(it)
    if n: names.append(n.strip())
def key(v):
    m=re.match(r'(\d+)\.(\d+)\.(\d+)',v); return tuple(int(x) for x in m.groups()) if m else (0,0,0)
names=sorted(set(names),key=key)
print(f"  ok    versions.json 共 {len(names)} 条：{names[0]} … {names[-1]}")
if not names or names[0]!='4.7.0': print("  FAIL  起始版本不是 4.7.0"); sys.exit(1)
missing=[n for n in names if n not in ('4.7.1','4.7.2') and not any(r['tag_name']==f'tangsanguo-{n}' for r in rel)]
if missing: print(f"  FAIL  versions.json 里有但 GitHub 没有 Release：{missing}"); sys.exit(1)
print("  ok    versions.json 每个版本都有对应 Release")
bad=[]
for r in rel:
    tag=r['tag_name']
    if not tag.startswith('tangsanguo-'): continue
    n=tag[len('tangsanguo-'):]
    assets={a['name']: a for a in r['assets']}
    for need in (f'santangguo-{n}.apk', f'santangguo-{n}-source.zip'):
        if need not in assets: bad.append(f"{n} 缺 {need}")
    apk=assets.get(f'santangguo-{n}.apk')
    if apk and apk.get('digest'):
        exp=[i for i in items if (i.get('versionName') if isinstance(i,dict) else None)==n]
        if exp and exp[0].get('sha256') and exp[0]['sha256']!=apk['digest'].split(':')[-1]:
            bad.append(f"{n} sha256 与 versions.json 不符")
if bad:
    print("  FAIL  资产问题："); [print("   -",b) for b in bad]; sys.exit(1)
print(f"  ok    {sum(1 for r in rel if r['tag_name'].startswith('tangsanguo-'))} 个 Release 均有 apk + source 双资产且指纹一致")
PY

echo "== 4. 崩溃上报配置 =="
curl -sSL --max-time 20 --retry 3 --retry-delay 2 "$PAGES/crash.json?ts=$(date +%s)" -o /tmp/hg_crash.json
python3 - <<'PY' || FAIL=1
import json,sys
try:
    d=json.load(open('/tmp/hg_crash.json'))
except Exception as e:
    print("  FAIL  crash.json 取不到：", e); sys.exit(1)
print(f"  enabled={d.get('enabled')} endpoint={d.get('endpoint')} token={'(空)' if not d.get('token') else '(有值!)'}")
if d.get('enabled') and not str(d.get('endpoint','')).startswith('http'):
    print("  FAIL  已开启但没有 endpoint"); sys.exit(1)
if d.get('token'): print("  FAIL  公开配置里出现了 token"); sys.exit(1)
PY

echo
if [ "$FAIL" = "0" ]; then echo "全部通过"; else echo "存在失败项，见上"; fi
exit $FAIL
