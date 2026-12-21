# saki-PocketKit 品牌资产

> 2026-12-21（2.1.1）起使用。旧「口袋 + 四工具 + 手写 Saki」插画与蓝紫渐变图标已退役。

## 文件

| 文件 | 说明 |
|---|---|
| `saki-pocketkit-logo.svg` / `.png` | 完整字标 + 新副标（`ALL-IN-ONE LINK PARSING AND DOWNLOAD TOOLKIT`），白底；README / 文档用 |
| `icon-master.svg` | 桌面图标母版（108×108，炭黑底 + 白色口袋 + 珊瑚/黄/薄荷工具条）；自适应前景见 `app/src/main/res/drawable/ic_launcher_foreground.xml`，单色层见 `ic_launcher_monochrome.xml` |

## 字标来源与重生成

字标由 `https://cpk-logo-maker.rnarron.workers.dev/` 生成：标题 `saki-PocketKit`、副标 `ALL-IN-ONE LINK PARSING AND DOWNLOAD TOOLKIT`，配色（彩色模式）、字距 43、副标大小 100、白底 / SVG。

- 站点标题字形表不含半角连字符，`-` 由 IBM Plex Sans JP 替代字体回退渲染；若网站改版，请以本目录留档 SVG 为准。
- 开屏字标拆成三段透明位图 `app/src/main/res/drawable-nodpi/ic_splash_wordmark_0..2.png`（saki- / Pocket / Kit），由同一次站点导出按字形分组裁切，画布对齐；不要单独重排。

## 图标母版

- 视觉：炭黑竖向渐变底 `#1E2229 → #0C0E11`；珊瑚 `#FF786F`、黄 `#FFD166`、薄荷 `#6FE3C1` 三条工具条（顺时针斜 11°）；白色 `#F5F6F8` 口袋 U 形 + 口沿。
- 改母版后同步四处：`drawable/ic_launcher_foreground.xml`、`drawable/ic_launcher_monochrome.xml`（主题单色层只保留口袋轮廓（U 形 + 口沿，单色下工具条会糊成手掌））、`drawable/ic_launcher_background.xml`、以及 `mipmap-*dpi/ic_launcher.png` / `ic_launcher_round.png`（mdpi 48 / hdpi 72 / xhdpi 96 / xxhdpi 144 / xxxhdpi 192，用 `rsvg-convert` 从母版渲染；round 版把圆角矩形 clip 换成圆形 clip）。
- 改完在 48px 与圆形裁切下各看一遍；自适应图标内容保持在 66dp safe zone 内。
