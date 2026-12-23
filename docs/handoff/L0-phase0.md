# 阶段 0 交付说明：直播基础设施

> 2026-12-23。本轮只做阶段 0，不新增直播平台；完成后停下来等真机验证。

## 改动清单

- **统一 LivePlatform 接口**（`kernel-api`）：`LivePlatform`、`LiveCapability`、`LiveAuth`、`LivePage`、`LiveQuality`、`LiveSession.noteCode`、`LiveErrorCode` / `LiveException`；全部平台 key / JSON 小工具 / 模型集中在 `com.saki.videocut.live`。
- **解析器迁入可热更新 kernel**：`BiliLivePlatform`、`DouyuLivePlatform`、`HuyaLivePlatform`、`DirectLivePlatform`，注册在 `DownloadKernelImpl.livePlatforms`；App 侧只保留 `LiveRegistry` / `LiveCatalog` / `LiveSearchApi` 薄路由。
- **错误码化**：kernel 不再引用 `R.string`；App 用 `LiveErrorMessages.kt` 映射四语言资源。新增未开播、需登录、地区限制、平台接口变化、DRM、需要签名等提示。
- **播放器可靠性**：重试 / 刷新 / 全部线路失败时通过 `onReload` 重新解析房间取新地址；`PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW` 回到直播点重新 `prepare`、不切换线路；自动重解析仅一次，避免死循环。
- **B 站 SESSDATA**：登录态从 `ModeEnv.state.sessdata` 传入 `LiveRegistry.load(..., LiveAuth)`；`BiliLivePlatform` 仅通过 `BiliHttp.getJson` 发往 B 站域名（host 白名单 + 仅 https），播放直链 / CDN 不带。
- **内核 ABI**：`ExtractorKernel.livePlatforms`、`KernelApi.API_VERSION=2`、`kernel/version.properties apiVersion=2`；旧 apiVersion=1 更新内核会被拒绝。`versionCode` / `versionName` 留给主人发版时定。
- **R8 / CI**：`app/proguard-rules.pro` 新增直播共享 ABI 与 `LiveStore$LiveEntry` 的 keep；`tools/check_kernel_abi.py`、`tools/check_r8_mapping.py` 同步；不改动现有 CI 明文白名单检查。
- **文档**：`docs/BORROWED.md` 更正 PureLive 许可证为 AGPL-3.0 并记录未复制；`docs/DOWNLOAD-KERNEL.md` 更新 API 2；新增 `docs/live-platforms.md` 平台状态表。

## 已验证 / 未验证

- **已验证（CI，run 51330041480 / commit `6190bce`）**：`:app:testDebugUnitTest`、`:app:lintDebug`、Debug/Release 打包、`:kernel-api` / `:kernel` 单测、`:kernel-pack:assembleRelease`、R8 缺类检查（0）、Gson mapping 检查（含 `LiveStore$LiveEntry`）、内核共享 ABI 检查（34 个类）、APK 明文白名单检查全部通过。
- **未验证**：真机三平台出画面/声音；SESSDATA 实际请求；后台暂停/音频焦点回归；`BEHIND_LIVE_WINDOW` 实测；内核实机热更新。当前未在本地执行 Gradle / 编译（工程约束：构建走 GitHub Actions）。
- **不做项**：阶段 0 不新增任何平台；斗鱼仍不取流（`DOUYU_SIGN` 提示），待阶段 1 接入签名；31 个 B 档平台仍只走浏览器。

## 主人真机测试步骤

测试入口：直播模式 → 发现 / 收藏 / 历史 / 粘贴直链。测试房间（仓库样本，非保证正在开播）：
- B 站：`https://live.bilibili.com/5440`
- 虎牙：`https://www.huya.com/441195`
- 斗鱼：`https://www.douyu.com/6979222`

1. **基础解析**：分别粘贴以上链接（或从广场点卡片），确认房间信息与 B 站 / 虎牙出画面和声音；斗鱼应能显示房间信息并提示需签名，不应崩溃。
2. **清晰度 / 线路**：在 B 站、虎牙切换线路 / 清晰度，应重新准备并播放；切到不可用线路时自动换下一条。
3. **刷新 / 重试 / 过期取流**：播放中打开信息面板点「刷新」，应重新走解析（日志里能看到重新请求，而非只 prepare 旧地址）；若等播放地址过期后重试，应能重新取到新地址。全部线路失败时自动重新解析一次，仍失败才给错误提示。
4. **`BEHIND_LIVE_WINDOW`**：播放中把直播暂停/断网较久再恢复（或使用会触发直播窗口过期的流），应回到直播点继续，不应直接判线路失败。
5. **未开播 / 错误提示**：换成未开播 / 不存在的房间，应看到可读提示；B 档平台（如抖音）点开应走浏览器，不发站内解析请求。
6. **B 站登录态**：在「我的 / 账号」用扫码登录后播放 B 站直播，确认播放请求带 SESSDATA（可用抓包/调试代理核对只发往 `*.bilibili.com`，且流地址请求不带）；退出登录后应不带；日志中不应出现 SESSDATA / 完整播放地址。
7. **生命周期 / 音频焦点（回归 main 已有修复）**：播放中切后台应暂停，回前台恢复；播放音乐 App 时直播应让出音频焦点，结束后恢复；拔耳机应暂停。
8. **直链**：粘贴一个 `.m3u8` / `.flv` 直链，应能透传播放。
9. **更新内核**：若主人发布新内核，检查 App 能拒绝旧 apiVersion=1 内核并回退内置；新 apiVersion=2 内核经签名/校验后可加载并仍能解析三平台。

## 测试结果回填

| 项目 | 结果 | 备注 |
|---|---|---|
| CI 构建 / 单测 | 通过 | run 51330041480（6190bce）；build + lint + tests + R8/ABI/明文检查 |
| B 站 | 待填 | |
| 虎牙 | 待填 | |
| 斗鱼房间信息 + 提示 | 待填 | |
| 刷新 / 重取流 | 待填 | |
| BehindLiveWindow | 待填 | |
| SESSDATA 范围 | 待填 | |
| 后台 / 音频焦点 | 待填 | |
