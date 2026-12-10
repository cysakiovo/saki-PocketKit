<p align="center"><img src="https://raw.githubusercontent.com/cysakiovo/saki-PocketKit/v2.0.3/docs/assets/cover-saki-banner.png" width="420" alt="saki-PocketKit"></p>

# saki-PocketKit v2.0.3

一次界面修复版：重写「管理直播源」弹窗，修掉开关点了没反应、总开关关不掉、看不出是哪个平台、内容溢出压住按钮这四个问题。

## 下载

| 文件 | 说明 |
| --- | --- |
| `saki-PocketKit-2.0.3-debug.apk` | 通用调试签名包，arm64-v8a，minSdk 24 / targetSdk 35 |

- 体积：{{SIZE}} 字节
- SHA-256：`{{SHA}}`
- 版本：versionCode 4 / versionName 2.0.3
- 安装标识：`com.saki.pocketkit`

> 与 2.0.0 / 2.0.1 / 2.0.2 共用同一套调试签名，可以直接覆盖安装；从 1.8.x / 1.9.x 升级仍需先卸载（安装标识已从 `com.saki.videocut` 改为 `com.saki.pocketkit`）。

## 管理直播源：弹窗重写

原来的弹窗把 34 个平台直接塞进 `AlertDialog` 的文本槽，既没有限高也没有滚动容器，内容会画出卡片之外——最后一行「映客」的开关被放大成粉色压在「完成」按钮上，就是这么来的。这一版把它整体换成自绘弹窗：

- **限高滚动**：中间列表用 `LazyColumn` 限高 420dp，超出部分在弹窗内滚动，标题栏的「完成」固定在右上角，永远不会被内容盖住。
- **开关立刻生效**：弹窗内保存本地状态，点一下先改本地再回调保存，颜色当场变；如果因为「至少保留一个源」被拦下，会自动回滚，不会留下假状态。
- **看得出是哪个平台**：每行左侧保留平台图标，标题是平台名，副标题补上平台标识（如 `bilibili`、`douyu`）；「仅列表」源额外标「仅跳转」。
- **开关不再吃主题色**：换成自绘胶囊开关（44×24dp，主色轨道 + 圆钮位移动画），换主题或字体后选中与未选中依旧一眼能分辨。

## 已知限制

- 本版**没有做真机逐项验证**：构建期间 adb 无线调试一直离线（端口拒连、全端口扫描无开放），只走了 CI 编译与静态核查（资源引用、四语言键、括号配平）。
- 弹窗在深色模式、大字体、超长平台名下的实际排版仍需真机确认。
- 虎牙 FLV 直链、斗鱼真实播放地址依旧未在真机压测（沿用 2.0.1 的结论）。

## English summary

- Rewrote the "Manage live sources" dialog. The old one dumped 34 platform rows into an `AlertDialog` text slot with no height limit and no scrolling, so content overflowed the card (the oversized pink switch on top of "Done" was a symptom).
- The list now lives in a height-capped `LazyColumn` (420dp) with a fixed title bar; toggles update local state immediately so the switch flips on tap and rolls back if the "keep at least one source" rule rejects it.
- Each row shows the platform icon, its localized name and a subtitle with the platform key (`bilibili`, `douyu`, ...); list-only platforms are additionally tagged "opens in browser".
- Switches are drawn in-house (44×24dp pill) instead of using the theme-coloured M3 `Switch`, so the on/off state stays readable after custom theming.
- No on-device verification this round (adb wireless debugging stayed offline during the build); only CI compilation and static checks were run.
