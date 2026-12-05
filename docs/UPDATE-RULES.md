# 发版清单红线（update.json）

老客户端只会读 `github.com/.../releases/latest/download/update.json`，并且**逐条**校验
`apk.url` 与 `apk.mirrors` 里的域名；只要有一条落在它的白名单外，整份清单就会被判成
“更新信息格式不正确”，四个下载源全部失败——4.7.12 就是这么把 4.7.11 及更老的用户挡住的。

因此每次发版：

1. **只用脚本生成清单**：`python3 tools/make_update_json.py --version X --code Y --apk ... --tag ... --notes "…"`
   - `apk.url` 固定 `https://gh-proxy.com/<GitHub 直连>`
   - `apk.mirrors` 只放 GitHub 直连
   - 新的加速线路一律只加进 `apk.fastMirrors`（老版本忽略该字段）
2. **发版前离线校验**：`python3 tools/check_update_json.py`
3. **改完立刻替换 Release 上的 update.json 资产**（老客户端只读这个地址，Pages/raw 更新它看不到）。
4. 三处地址逐个 `curl` 比对 `sha256`/`versionName` 一致。

客户端侧 4.7.14 起已去掉下载域名白名单（只要求 HTTPS），安全边界改为长度 + SHA-256 逐字节校验，
所以以后换加速线路只需改 `fastMirrors`，不再需要发新版。
