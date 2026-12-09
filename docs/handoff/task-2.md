# task-2（S2 开屏短句 + S3 彩蛋）交接

- 任务号：task-2（计划文档 S2 + S3）
- 日期：2026-12-09
- 分支：feat/v1.8.0（工作区直接改，未执行任何 git 写操作）
- 执行者：子代理 text
- 状态：代码与文案已落盘、JVM 单测已编写、脚本级校验通过；**未运行 gradle / 未编译**，编译与 testDebugUnitTest 交给 CI。

## 一、改动文件清单

### 新增 · 资源（8 份，四语言齐全）
| 文件 | 内容 |
| --- | --- |
| app/src/main/res/values/strings_splash.xml | 简中默认，7 个 string-array |
| app/src/main/res/values-en/strings_splash.xml | 英文 |
| app/src/main/res/values-ja/strings_splash.xml | 日文 |
| app/src/main/res/values-zh-rTW/strings_splash.xml | 繁体（台湾用词） |
| app/src/main/res/values/strings_egg.xml | 简中，12 个彩蛋 string |
| app/src/main/res/values-en/strings_egg.xml | 英文（直白版，不带梗） |
| app/src/main/res/values-ja/strings_egg.xml | 日文（直白版，不带梗） |
| app/src/main/res/values-zh-rTW/strings_egg.xml | 繁体（带梗，同简中语义） |

splash 的 7 个 array 键（与计划一致，未自创）：
splash_lines_general、splash_lines_early_morning、splash_lines_morning、splash_lines_noon、splash_lines_afternoon、splash_lines_evening、splash_lines_late_night。

条数：general 24（要求 20~30）、early_morning 5、morning 4、noon 4、afternoon 4、evening 5、late_night 5（要求各 3~5）。

egg 的 12 个键：egg_compress_progress、egg_loading、egg_frame_rate_setting、egg_parse_fail_a、egg_parse_fail_b、egg_paste_empty、egg_link_too_long、egg_batch_running、egg_favorites_empty、egg_video_list_empty、egg_video_not_found、egg_live_mode_enter。

### 新增 · 主源码（4 个文件）
- app/src/main/java/com/saki/videocut/splash/SplashLinePicker.kt —— DayPeriod 枚举 + 纯函数选句（不依赖 Android / Compose / 全局 Random）
- app/src/main/java/com/saki/videocut/egg/EggScene.kt —— 12 场景枚举契约（纯 Kotlin，不含 R 引用）
- app/src/main/java/com/saki/videocut/egg/EggLines.kt —— 场景到 string 资源的映射 + withReason 拼行（纯 Kotlin）
- app/src/main/java/com/saki/videocut/egg/EasterEggs.kt —— 唯一的 Context 适配层，暴露计划签名 `eggText(context, scene)` 与 `withReason(egg, reason)`

### 新增 · 测试（2 个文件，JUnit4 纯 JVM，无 Robolectric）
- app/src/test/java/com/saki/videocut/splash/SplashLinePickerTest.kt（20 个用例）
- app/src/test/java/com/saki/videocut/egg/EggLinesTest.kt

### 未改动
没有碰 strings.xml / strings_app.xml / strings_misc.xml / strings_settings.xml 等既有资源文件，也没有碰 photo/crop/**、photo/gesture/**、photoeditor/** 冻结目录；AndroidManifest.xml 与 app/build.gradle.kts 完全未动（本次无需追加，junit 4.13.2 已在 testImplementation）。

## 二、关键设计决策

1. **任务书要「返回下标」、计划原文要 pick 返回句子 → 两个都提供。**
   SplashLinePicker.pick(...) 严格照计划签名返回 String；另有 pickIndex(size, lastIndex, rnd) 返回下标。「不连续重复」只在 pickIndex 里实现一次，pick 复用它，避免两套逻辑走偏。
2. **抽签顺序固定以保证同 seed 可复现。** resolvePool 只在时段库非空时才消耗 rnd.nextFloat()，之后才 nextInt，"同 seed 同结果"在测试里可直接断言。
3. **边界一律折回而不是抛异常。** periodOf 用 ((hour % 24) + 24) % 24，-1 → LATE_NIGHT、-19 → EARLY_MORNING、24/25 → LATE_NIGHT、33 → MORNING；Int.MIN_VALUE/MAX_VALUE 也不会越界。
4. **时段库为空自动回落通用库；两库皆空返回 "" 不抛异常。** 保证调用点永远拿得到非 null 字符串。
5. **timeChance 夹取到 [0,1]。** 传 -5f 视作 0（只用通用库）、传 9f 视作 1（只要时段库有货就用时段库），避免调用方传错导致永不进时段库。
6. **EggScene 不含 R 引用。** 资源映射集中在 EggLines.textRes 的 when（Kotlin 对 enum 的 when 要求全覆盖，漏项直接编译报错），换来纯逻辑可 JVM 测试。
7. **EasterEggs.kt 是唯一持有 Context 的文件。** 计划要求的顶层 `eggText(context, scene)` 与 `withReason(egg, reason)` 照签名保留，内部只做委托。
8. **两个 PARSE_FAIL 场景在枚举上带 hasReason = true。** 让组装阶段能机械校验「错误类必须配真实原因」，不靠人记。
9. **测试不依赖 R 类、不依赖 Robolectric。** 资源断言用正则直接读源 XML：resFile() 依次尝试 File(rel)、File("src/main/res/"+rel)、File("app/src/main/res/"+rel)、File("../app/src/main/res/"+rel)，兼容 Gradle 单测工作目录为 app 模块的情况。
10. **文案标准**：简中每句 ≤14 字（实测最长 13），繁体同；英文 ≤60 字符（实测最长 38）；日文 ≤28 字（实测最长 15）。语气轻松俏皮，不写宣传语，不加角色名/logo。

## 三、验收证据（本机可做的部分，均为脚本级核对，**不是编译**）

1. **XML 合法性**：8 份资源文件全部经 python3 xml.etree 解析通过（well-formed，无标签错误）。
2. **四语言键一致性**：splash 七个 array 键在 4 个语言目录中键名、键序、条数完全一致；egg 12 个键同样一致，且无空值。
3. **字数上限**：脚本实测 splash 各语言最长条目 —— values 13 / values-zh-rTW 13 / values-en 38 / values-ja 15，全部在限内。
4. **无重复句**：splash 各 array 池内无重复条目。
5. **无占位符残留**：egg 文案不含 %、@string/、{ 等格式占位残留；英文文案不含 CJK 字符（U+2026 省略号不算）。
6. **逻辑不变量**：用 python 等价实现跑通 SplashLinePicker 的全部不变量 —— 200 次抽取无相邻重复、时段库空回落、timeChance 0/1 夹取、空池返回 ""、单句池不死循环、pickIndex(3, lastIndex=1) 只可能返回 [0,2]、边界小时 4/5/9/12/14/18/23/0 与 -19/-24 折回结果与断言一致。
7. **单测已覆盖计划要求的全部条目**：空池、单条、同 seed 稳定、下标范围、小时边界（4/5/9/12/14/18/23/0）、不连续重复、时段库空回落、只有一句不死循环（@Test(timeout = 2_000L)）、通用库空返回空串、两库空不抛异常、字数断言（四语言）。
8. **待 CI 验证**：`./gradlew :app:testDebugUnitTest` 由 GitHub Actions 跑；本机内存 7G，按硬规则未运行 gradle，因此**不能声称编译通过**。

## 四、遗留风险

1. **未编译、未跑单测**。语法/类型错误只能等 CI 暴露；本机按规则全程未执行 gradle。若 CI 报错，优先怀疑：测试里正则原始字符串转义、R.string 键名拼写、values 目录路径回退。
2. **测试依赖源 XML 的存在与格式**。资源断言读的是 src/main/res 源文件而非编译后资源，若后续有人把 strings_splash.xml / strings_egg.xml 改成 include 或拆分子文件，测试的正则会失效（会失败而不是假通过，安全性可接受）。
3. **SplashLinePicker 未接线。** 按任务要求 v1.8.0 不做 UI 接线，由 H4 阶段调用；调用方需自己传 lastLine 上一次显示的句子以启用「不连续重复」。
4. **EggText 未接线。** 12 个场景的真实调用点在组装阶段补；两个 PARSE_FAIL 场景必须走 withReason(egg, reason) 两行显示，否则违反「错误必须给真实原因」的文案规则。
5. **繁中/日文与英文的语气差异是有意的。** 简中/繁中带梗（影视台词），英/日写直白文案；若产品后续要求统一带梗，只需改 values-en / values-ja 两份 strings_egg.xml，代码不动。
6. **节日彩蛋未做。** 计划明确「节日不做」，本次没有引入任何节日文案分支。
7. **仓库存在其他人的并行改动**（AppState/AppViewModel/ModeEnv/ExifTools/各 strings_app 与 strings_misc/photo/core/photo/model/strings_filemode.xml/res/drawable 等）。我的新增文件与它们无路径交集，但提交时请 lead 只挑本任务清单内的文件，避免把别人未完成的改动一起提交。

## 五、静态自检与两处修复（**均为未编译的静态检查，不是编译通过**）

写完后对 6 个 Kotlin 文件做了一次不依赖编译器的自检：

1. **词法平衡检查**（自写 tokenizer，处理 raw string `"""`、转义、`//`、`/* */`）：6 个文件的括号与字符串全部闭合，无未终止字符串。行数：SplashLinePickerTest.kt 322、EggLinesTest.kt 154、SplashLinePicker.kt 107、EggLines.kt 42、EggScene.kt 27、EasterEggs.kt 14。
2. **字符串模板变量核对**：`grep -o '\$[A-Za-z_][A-Za-z0-9_.]*'` 抽出全部插值变量，逐个确认在作用域内已声明（dir、name、text、relPath、line、key、size、limit、index、hour、generalSize、withKana）。
3. **调用点比对**：SplashLinePicker 的 40 处调用与 pick/periodOf/pickIndex 签名逐一比对，位置参数顺序、命名参数 `timeChance` 均一致；`emptyMap()`/`emptyList()`/`byPeriod.mapValues { emptyList() }` 可由形参目标类型推断出 `Map<DayPeriod, List<String>>`。
4. **修掉两处真 bug**：
   - app/src/test/java/com/saki/videocut/splash/SplashLinePickerTest.kt:106 —— `@Test(timeout = 2_000)` 的 timeout 是 long，Int 字面量会编译失败，改为 `2_000L`。
   - app/src/test/java/com/saki/videocut/egg/EggLinesTest.kt:77 —— 断言消息里误写 `$string/`（不存在该变量，unresolved reference），改为字面量 `"@string/"`。
5. **刻意保留的一处写法**：`pickIndex_avoidsSlotButCoversAllOthers` 用 `sortedSetOf<Int>()` 收集 500 次结果后断言 `listOf(0, 2)`；sortedSet 保证顺序确定，不引入抖动。

这些检查只覆盖括号/变量名/签名这类机械问题，**类型推导、重载决议、R.string 资源 ID 的生成仍只能由 CI 验证**。

