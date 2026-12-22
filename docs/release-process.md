# 发布与签名迁移流程

## 当前迁移顺序（一次性修复，分两个版本落地）

| 版本 | versionCode | 签名 | 作用 |
| --- | --- | --- | --- |
| `2.1.3` | 9 | 旧 debug 密钥（过渡） | 收齐全部修复；支持验签清单、识别新发布证书；旧 2.1.2 可覆盖安装 |
| `2.2.0` 起 | 10+ | 新 release 密钥（APK v3 密钥轮换 + v2 旧证书兼容） | Android 9+ 切换新发布身份；Android 7/8 无 v3，仍使用 v2 旧证书身份 |

- `2.1.3` 的 APK 资产名**必须**保留 `saki-PocketKit-2.1.3-debug.apk`，因为 ≤2.1.2 的客户端仍按 `<versionName>-debug.apk` 拼文件名；它内部已是 release 变体（`isDebuggable=false`、R8/资源压缩生效），只是签名沿用旧测试密钥。
- `2.2.0` 的资产名改为 `saki-PocketKit-2.2.0.apk`；2.1.3 客户端从签名清单的 `assetName` 取文件名，不再拼 `-debug`。OSS 源由客户端把 `.apk` 映射为 `.zip`。
- 旧 debug 证书（`b26ca3d5…`）不可信；它不能覆盖安装 2.2.0。新 release 证书 SHA-256 为 `2d8cb50f…e137`，其证书链包含旧证书的 v3 轮换证明（由 `apksigner rotate` 生成）。
- 2.1.3 是唯一允许旧密钥签名的对外过渡版本，发布后尽快切到 2.2.0；不要长期让 2.1.3 作为 Latest。
- **2.1.3 不是可信的更新身份**：拿到 2.1.3 后，其自带的验签清单才会保护后续更新。旧用户应先从官方 Release 手动下载并核对 2.1.3 的 SHA-256；只信任 GitHub Releases 页面与官方公布的校验值。
- **签名工具注意**：build-tools 35 的 apksigner 默认把 v3.1 轮换起点设为 API 33，会把 Android 9–12 留在旧证书上；`tools/sign_release_apk.py` 显式使用 `--rotation-min-sdk-version 28`，并分别用 `apksigner verify --min-sdk-version 28` / `--max-sdk-version 27` 校验新/旧 signer。
- **Android 7/8 的平台限制（实施中发现，与初始评估的“卸载重装”说法不同）**：Android 9+ 才支持 APK Signing v3 密钥轮换；为了 2.2.0 仍能在 Android 7/8 安装/运行，`apksigner --lineage` 要求同时提供 lineage 最旧 signer，产物在 API 24–27 上验证到的是旧 debug 证书的 v2 签名。卸载重装同一 APK 不会改变这一点；旧证书在这些系统上仍是系统信任身份。2.1.3 起真正保护更新链路的是清单签名 + APK SHA-256；Android 9+ 才会在系统层切换到新证书。除非另行发布“仅新密钥签名”的 7/8 专用 APK，否则不能声称 7/8 已移除了旧密钥风险。

## 密钥保管

- 两套独立密钥：
  - 清单签名密钥（ECDSA P-256，keyId `pocketkit-2026-12`）：私钥只在离线/发布机保存，不进仓库、不进 CI；公钥内置在 `UpdateManifest` 与 `tools/update_manifest.py`。
  - APK release keystore（RSA 4096，alias `release`）：私钥与口令离线备份；CI 不保存、不使用它们。
- 生产私钥不得出现在仓库内容、CI 日志、命令行参数、补丁或 issue 中。口令通过环境变量传入（`UPDATE_MANIFEST_SIGNING_KEY_PASSPHRASE` / `RELEASE_KEYSTORE_PASSWORD` / `RELEASE_KEY_PASSWORD`）。
- 更换清单密钥需要发布新版 App 更新内置信任映射；失去清单私钥或 APK release 私钥都可能导致无法再发布可覆盖升级的版本，请离线备份。

## CI 与签名分工

- `.github/workflows/ci.yml`（所有分支 / PR）：`contents: read`，只跑单测 / lint / R8 / 构建（含 `assembleDebugAndroidTest`），日志、APK、AndroidTest APK、mapping 走 Actions artifacts（`tools/ci_artifacts.py` 可读）。不再推 `ci-logs` / `ci-artifacts` 分支，不接触任何签名密钥。
- `.github/workflows/release.yml`（仅 `v*` tag）：只构建 unsigned release APK 并上传 artifact；不做签名。它不需要任何 GitHub secrets。
- **APK 签名在受信机器上离线完成**：从 tag workflow 下载 `app-release-unsigned.apk`，用 `tools/sign_release_apk.py` 配合仓库外的旧 debug 密钥（过渡用）与新 release 密钥做 zipalign + apksigner：
  ```bash
  RELEASE_KEYSTORE_PATH=/outside/repo/release-retail.jks \
  RELEASE_KEYSTORE_PASSWORD=... RELEASE_KEY_ALIAS=release RELEASE_KEY_PASSWORD=... \
  python3 tools/sign_release_apk.py app-release-unsigned.apk --out-dir dist-release
  ```
  2.1.3 走旧 debug 密钥（名称保留 `-debug.apk`）；其余版本自动生成 `旧 -> 新` 的 v3 lineage 并用新密钥签名，输出 `dist-release/saki-PocketKit-<version>.apk` 与 `.sha256`。脚本校验 `isDebuggable=false`、包名、版本与当前证书指纹，口令只在进程内传给 `apksigner`。
- 旧 debug keystore（`ci/debug.keystore`，公开测试密钥）只用于 2.1.3 过渡签名和 lineage 的旧 signer；2.2.0+ 发布产物必须由新证书签名。普通 debug 构建可继续用它保持可覆盖安装，不再用于其他对外包。
- 清单签名由 `tools/update_manifest.py` 在受信机器上完成，见 [update-manifest.md](update-manifest.md)。

## 发布前检查（CI 之外由发布者执行）

1. `git fetch origin && git status` 确认分支与 tag；CI 全绿（单测、lint、assembleRelease、R8 检查、`assembleDebugAndroidTest`）。
2. 用 `UPDATE_MANIFEST_SIGNING_KEY` 本地运行 `tools/update_manifest.py self-test`；核对 `UpdateManifest.PUBLIC_KEY_PEM` / `tools/update_manifest.py` 的生产公钥一致。
3. 构建后确认 APK：
   - `aapt2 dump badging` 中无 `application-debuggable`，包名 `com.saki.pocketkit`、versionCode/versionName 正确；
   - `apksigner verify --print-certs` 当前签名者：2.1.3 为旧指纹，2.2.0+ 为新指纹；2.2.0+ 带 v3 轮换 lineage；
   - R8 mapping 存在，`tools/check_r8_mapping.py` / `tools/check_kernel_abi.py` 通过；包体/ dex 相比 2.1.2（debug 包）明显缩小。
4. 真机（优先非主力数据或先备份）验证：2.1.2→2.1.3 应用内升级；2.1.3→2.2.0 应用内升级（Android 9+）；`run-as com.saki.pocketkit` 在 release 包失败；下载/HLS/播放/WebView 回归。Android 7/8 无真机，按 `apksigner verify --max-sdk-version 27` 验证 v2 旧证书兼容行为并在文档说明，不能声称其系统身份已切新钥。

## 发布步骤

1. 推送 tag `v2.1.3`，等待 `Release APK` 成功；下载 `release-unsigned-v2.1.3-<run>.zip` 中的 `app-release-unsigned.apk`。
2. 在受信机器上运行 `tools/sign_release_apk.py`（旧 debug 密钥模式）得到 `dist-release/saki-PocketKit-2.1.3-debug.apk`，核对脚本打印的 SHA-256 与证书指纹。
3. 用离线清单私钥运行 `tools/publish_github.py` 上传 APK + 签名 `version.json`（或按脚本提示网页上传）；再用 `tools/publish_oss.py` 发布 OSS 备用源。两处清单内容应一致（除各源顶层 `apkUrl`）；OSS 对象为 `.zip`。
4. 确认该 Release 为 Latest；等待/验证 2.1.2 用户可应用内升级并安装成功。
5. 准备 2.2.0：版本号设为 `2.2.0` / code 10（签名信任集合保留 legacy+new：API 28+ 上安装者已是新证书，旧证书候选会被轮换规则拒绝；API<28 需要 legacy 以保留 7/8 兼容，见上），推送 `v2.2.0`；下载并离线签名（新密钥 + v3 lineage），核对脚本输出；运行 2.1.3→2.2.0 流程后，再把 `v2.2.0` 设为 Latest。旧版 ≤2.1.2 如未经过 2.1.3，可能因旧文件名/签名校验在应用内升级失败，需按 Release 说明手动先装 2.1.3。Android 7/8 仍按旧证书 v2 兼容运行，升级不会自动清空数据。
6. 发布公告：写明 2.1.2 及更早签名密钥公开、只从官方 Release 下载、2.1.3 的 SHA-256、2.2.0 迁移步骤；公告与 README 不写利用方法。
7. 观测资源：GitHub 镜像/OSS 的 `version.json`、APK `Range` 与 head 状态；确认签名/轮换后，再清理旧 `ci-logs` / `ci-artifacts` 远端分支。

## 回退原则

- 一旦 2.2.0 已发布为 Latest，不重新发布旧 debug 签名包；旧包不能被验证为新清单且无法提供同等安全性。
- 清单私钥或 release 私钥疑似泄露：停止发布，生成新密钥并在下一次 App 版本更新信任映射 / 走新的密钥轮换，同时公告。
- 若 2.2.0 的签名流程在真机失败：保持 2.1.3 Latest，暂停 2.2.0，不要把未验证包设为 Latest。
