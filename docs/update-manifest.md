# 更新清单签名（schema 2）

应用内更新的 `version.json` 由离线私钥签名。客户端先验签，再只信任 `payload` 中的字段；顶层旧字段只为 ≤2.1.2 的旧客户端保留。签名私钥不在仓库、不在 CI，也不随 APK 分发。

## 格式

```json
{
  "schema": 2,
  "keyId": "pocketkit-2026-12",
  "payload": "{\"versionCode\":9,\"versionName\":\"2.1.3\",\"assetName\":\"saki-PocketKit-2.1.3-debug.apk\",\"sha256\":\"...\",\"size\":...,\"changelog\":\"...\",\"force\":false}",
  "sig": "<Base64(DER ECDSA P-256 SHA-256)>",
  "versionCode": 9,
  "versionName": "2.1.3",
  "apkUrl": "https://github.com/<owner>/<repo>/releases/download/v2.1.3/saki-PocketKit-2.1.3-debug.apk",
  "sha256": "...",
  "size": 12345678,
  "changelog": "...",
  "force": false
}
```

- `payload` 是**原始 JSON 字符串**；`sig` 是对 `payload` 字符串 UTF-8 原始字节做的 ECDSA P-256 / SHA-256（DER、Base64）签名，**不做 JSON 规范化**。客户端严格按原始字符串验签。
- 新客户端只信任 `payload` 内的 `versionCode`、`versionName`、`assetName`、`sha256`、`size`、`changelog`、`force`。顶层的 `versionCode` / `versionName` / `apkUrl` / `sha256` / `size` / `changelog` / `force` 是兼容 ≤2.1.2 的副本，新客户端不使用它们做下载或权限判断。
- `assetName` 必须是 `saki-PocketKit-*.apk` 形式的纯文件名；客户端按当前更新源拼 base（仓库源直接用；OSS 把 `.apk` 映射为 `.zip`，因为阿里云 OSS 禁止默认域名分发 `.apk`）。不跟随清单里的任意 URL。
- `keyId` 必须属于客户端内置的信任映射（当前只有 `pocketkit-2026-12`）。新增 keyId 需要发新版 App；没有签名、未知 keyId、签名不符、payload 字段非法都拒绝。
- 版本门槛：清单拉取会返回已验签的 `versionCode` 供设置页显示“已是最新版本”；真正下载入口（`UpdateManager.download`）再次强制要求 `versionCode` 大于当前安装版本，拒绝同版本或降级包。
- 客户端还会在安装前核对 APK 的 SHA-256、大小和签名证书（2.1.3 过渡版见 [release-process.md](release-process.md)）。

## 生成与发布

```bash
AAPT2=/path/to/aapt2 \
UPDATE_MANIFEST_SIGNING_KEY=/path/outside/repo/update-manifest.pem \
python3 tools/update_manifest.py build \
  --apk <signed-apk> --out version.json \
  --apk-url https://github.com/cysakiovo/saki-PocketKit/releases/download/vX.Y.Z/saki-PocketKit-X.Y.Z.apk \
  --changelog "更新说明"
```

- `UPDATE_MANIFEST_SIGNING_KEY` 指向仓库外的私钥文件（推荐 P-256 PKCS#8）；可用 `UPDATE_MANIFEST_SIGNING_KEY_PASSPHRASE` 提供口令。私钥路径与口令不会写入仓库或日志。
- 可用 `python3 tools/update_manifest.py verify version.json` 校验；`self-test` 用临时测试密钥自检。工具会用内置生产公钥核对本次签名，避免拿错密钥发布。
- `tools/publish_github.py`、`tools/publish_oss.py`、`tools/publish_update_server.sh` 都通过该工具生成并校验清单，不再各自拼未签名 JSON。OSS 清单的 `payload.assetName` 仍是 `.apk`，实际对象键按 `.zip` 上传；顶层 `apkUrl` 指向 `.zip`。
- **不要**把 `version.json` 或私钥提交到仓库；不要把 `UPDATE_MANIFEST_SIGNING_KEY` 配进 CI secret。

## 测试

- JVM 单测覆盖：验签通过、payload 篡改、顶层字段篡改（不影响新客户端）、缺签、未知 keyId、schema 错误、非法 assetName、版本回滚、四种更新源 URL 拼接（仓库 `.apk` / OSS `.zip`）。
- `tools/update_manifest.py self-test` 覆盖 Python 生成签名与 Java/Kotlin 端 `SHA256withECDSA` 的跨语言一致性。
