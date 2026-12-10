<p align="center"><img src="https://raw.githubusercontent.com/cysakiovo/saki-PocketKit/v2.0.4/docs/assets/cover-saki-banner.png" width="420" alt="saki-PocketKit"></p>

# saki-PocketKit v2.0.4

一次真正修到根上的修复版：「管理直播源」的开关之前是反的，点关反而变开、点开反而消失，默认源也被带成了只能跳浏览器的平台。

## 下载

| 文件 | 说明 |
| --- | --- |
| `saki-PocketKit-2.0.4-debug.apk` | 通用调试签名包，arm64-v8a，minSdk 24 / targetSdk 35 |

- 体积：{{SIZE}} 字节
- SHA-256：`{{SHA}}`
- 与 2.0.3 同一签名，可直接覆盖安装，无需卸载

## 修了什么

### 直播源的开关现在是真能用了

根因：直播源只持久化「被停用的 key 清单」，但读取时把这份停用清单当成了「启用清单」传给过滤器。于是：

- 关掉一个源 → 它被记进停用清单 → 被当成「启用」返回 → 开关弹回原样，看起来点了没反应
- 默认状态 → 停用清单里是 31 个「仅列表」平台 → 被当成启用 → 广场默认源变成了只能跳浏览器的平台

修法：新增按停用清单过滤的正确入口 `filterDisabled`，读取走它；默认源改成「第一个能在站内播放的平台」。从 2.0.4 起，关掉 B 站就真的从源菜单消失，再点开就回来。

### 旧的脏存档自动清掉

升级时把直播源存档的 `schema_version` 从 1 升到 2，并清空停用清单与「显示仅列表源」开关。之前那些被反着记下的操作不会带过来，一打开就是 B 站/斗鱼/虎牙三个可播源启用、31 个仅列表源关闭的出厂状态。

## 已知限制

- 本版仍未做真机逐项验证（adb 无线调试离线），只过了 CI 编译与静态核查
- 「仅列表」那 31 个平台依旧不能在站内播放，这是平台侧限制，只能跳浏览器

## English summary

v2.0.4 fixes the inverted source-enable logic in Live Plaza: the disabled-key list was passed to the enabled filter, so toggles appeared dead and the default source fell on a list-only platform. A `schema_version` bump resets the stale source prefs on upgrade. Same debug signing key as v2.0.3, in-place upgrade OK.
