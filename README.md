# 唐三果更新仓库

本仓库同时用于：**源码备份、APK 下载、客户端在线更新**。

- 下载页：https://jiaguoliang2022.github.io/hongguo/
- 源码备份：`source/`
- 更新清单：每个 Release 的 `update.json`
- APK 与源码包：每个 Release 的附件
- 当前版本：`4.6.193 / 50013`

## 每次发布的附件

| 文件 | 用途 |
| --- | --- |
| `santangguo-<版本>.apk` | 成品 APK，客户端下载安装 |
| `santangguo-<版本>-source.zip` | 纯净源码备份 |
| `update.json` | 客户端更新清单，含大小、SHA-256、三路加速地址 |
| `notes-<版本>.txt` | 更新说明 |

## 发布规则

1. 版本号从 `4.6.180 / 50000` 起算，后续每次 `versionCode + 1`。
2. 先构建并签名 APK，再生成 `update.json` 和源码 zip。
3. 在 GitHub Releases 创建 `tangsanguo-<版本>`，上传以上附件。
4. 同步更新 `docs/update.json` 和 `docs/index.html` 里的默认版本，下载页会自动读取。
5. 源码包与仓库不包含 `keystore/clone.jks`、`keystore.properties`、`local.properties`。

客户端只读取 GitHub Releases，不再依赖自建服务器。
