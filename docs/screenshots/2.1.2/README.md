# 2.1.2 真机截图（2026-12-22）

- 设备：OPPO K12（Android 16，1080×2412）
- 版本：saki-PocketKit 2.1.2 / versionCode 8；CI debug 产物，与 GitHub Release / OSS 的 APK 同为 49,139,393 B、sha256 `a181b194…`
- 截图环境：浅色主题 + 纯色背景（临时把用户自定义背景切到纯色；拍完已恢复原设置）。测试产生的 1 条解析记录已清空。
- 采集：adb 真机操作 + 连续 `screencap` 抓帧。本机 `screenrecord` 被 ROM 拒绝（Permission denied），开屏没有录屏文件，是带时间戳连续抓帧验证。
- 已实测：2.1.1（code 7）→ 2.1.2（code 8）应用内升级（开屏结束后弹更新框；默认国内镜像不可达时回退阿里云 OSS；下载 46.9 MB；OPPO 系统安装器完成安装）；设置页「已是最新版本（2.1.2）」；内核检查「已是最新版本」；B 站 BV1GJ411x7h7 解析成功；四个模式首页、新图标正常。
- 未测：登录 / 账号内容、需要登录或受版权限制的平台解析、完整下载 / 播放链路、其他机型和 Android 版本。

| 文件 | 内容 |
| --- | --- |
| `splash-strip.jpg` / `splash.jpg` | 开屏：左为字标上浮中，右为完整内容；`splash.jpg` 为最终帧 |
| `icon.jpg` | 系统「应用详情」里的新桌面图标（已裁掉状态栏） |
| `video.jpg` / `fileget.jpg` / `livehub.jpg` / `piclab.jpg` | 四个模式的首页（空态；Livehub 为公开直播列表） |
| `parse.jpg` | B 站 BV 号解析成功后的首页 |
| `update-dialog.jpg` / `update-checked.jpg` / `update.jpg` | 2.1.1 → 2.1.2 更新弹窗（OSS 源）、升级后「已是最新版本」及两图拼接 |
| `modes.jpg` | 四模式首页四拼图 |
