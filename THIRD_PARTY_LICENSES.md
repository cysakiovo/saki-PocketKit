# VideoCut 第三方开源许可

本项目自身以 GNU General Public License v3.0（GPL-3.0-only）发布，自 1.8.0 起生效；1.0.1 及更早版本发布时按 MIT 授权，不追溯。下列第三方组件各自适用其许可，与本项目许可无关，版权与许可声明均予保留。代码迁入与参考项逐条登记在 [docs/BORROWED.md](docs/BORROWED.md)。

自直播扩展阶段 1–4 起，`kernel` 内 31 个直播适配器 / 签名文件移植或改编自 [pure_live](https://github.com/liuchuancong/pure_live)（AGPL-3.0-only），这些文件保持 AGPL-3.0-only；项目自有部分仍按 GPL-3.0-only，但含 AGPL 组件的整包（APK / kernel-pack）分发须同时遵守 AGPL-3.0（提供对应源码与许可文本、保留版权与许可声明），不再宣称整包仅为 GPL-3.0-only。

本文件汇总 VideoCut 内置或随包分发的第三方开源组件及其许可全文。
首次生成：2026-12-06；最近更新：2026-12-23（直播扩展阶段 1–4：pure_live AGPL-3.0 组件迁入；阶段 1 M3U / 斗鱼签名）

| 组件 | 用途 | 许可 |
|---|---|---|
| ncnn 20261020 (Tencent) | 推理后端（Vulkan / CPU） | BSD 3-Clause |
| glslang (KhronosGroup) | Vulkan 着色器编译（随 ncnn 包附带的 libglslang.a 与头文件） | BSD-3-Clause（主体）/ BSD-2-Clause / MIT / Apache-2.0 混合，全文见 app/src/main/cpp/third_party/glslang-LICENSE.txt |
| SPIRV-Tools (KhronosGroup) | 仅占位静态库 libSPIRV.a（只含 stub.cpp.o），未随包分发实现代码 | Apache-2.0（实现代码未随包分发） |
| rife-ncnn-vulkan (nihui) | RIFE 补帧模型的 ncnn 实现与权重 | MIT |
| Practical-RIFE (hzwer) | RIFE v4.6 模型权重 | MIT |
| Real-ESRGAN (Xintao Wang) | realesr-general-x4v3 超分模型权重 | BSD 3-Clause |
| realesrgan-mobile (Ibrahim Ghadre) | 上述权重的 ncnn 转换版本 | MIT |
| AndroidX Media3（ExoPlayer / Transformer） | 播放与转码 | Apache-2.0 |
| AndroidX ExifInterface 1.3.7 | 图片 EXIF 读取与清除（图片模式） | Apache-2.0 |
| AndroidX core-ktx 1.15.0 | Android 核心扩展 | Apache-2.0 |
| AndroidX activity-compose 1.9.3 | Activity 与 Compose 集成 | Apache-2.0 |
| AndroidX lifecycle-runtime-ktx 2.8.7 | 生命周期运行时 | Apache-2.0 |
| AndroidX lifecycle-viewmodel-compose 2.8.7 | ViewModel 与 Compose 集成 | Apache-2.0 |
| AndroidX Compose BOM 2024.10.01 | Compose 版本对齐 | Apache-2.0 |
| AndroidX Compose material-icons-extended | 图标 | Apache-2.0 |
| AndroidX Compose ui-tooling-preview | 预览注解 | Apache-2.0 |
| AndroidX Compose ui-tooling（仅 debug） | 调试工具，不随正式包分发 | Apache-2.0 |
| OkHttp | 网络请求 | Apache-2.0 |
| Gson | JSON 解析 | Apache-2.0 |
| ZXing core 3.5.3 (ZXing Authors) | 二维码编码：B 站扫码登录时在本机生成二维码位图 | Apache-2.0 |
| pure_live（liuchuancong；master @ 21a333f / Kick @ 8435e9e2） | kernel 直播平台适配器与签名移植（31 个 .kt，见 [docs/BORROWED.md](docs/BORROWED.md)） | AGPL-3.0-only |
| kotlinx.coroutines | 协程调度 | Apache-2.0 |
| Jetpack Compose / Material3 | 界面 | Apache-2.0 |
| JUnit 4.13.2 | 仅单元测试，不随包分发 | EPL-1.0 |
| Coil（Coil Contributors） | 仅借鉴图片加载思路（内存 LRU / 并发请求去重 / 磁盘缓存淘汰），未引入依赖、未随包分发 | Apache-2.0 |
| nowinandroid（Google / AOSP） | 仅借鉴写法（列表稳定 key、不可变数据标注、首帧后延后重活），未随包分发 | Apache-2.0 |


---

## GPL-3.0-or-later 组件（代码迁入）

图片模式（PicLab）的修图编辑器（`app/src/main/java/com/saki/videocut/photoeditor/`，15 个 .kt）迁入自 [saki-LinkDeck](https://github.com/cysakiovo/saki-LinkDeck)（同一作者，GPL-3.0-or-later）。迁入文件保留其 GPL-3.0-or-later 头与版权行；GPL-3.0-or-later 与本项目 GPL-3.0-only 兼容（接收方可按 GPL-3.0 使用），完整 GPL-3.0 文本见仓库根目录 [LICENSE](LICENSE)，无需在此重复。

| 组件 | 用途 | 许可 |
|---|---|---|
| saki-LinkDeck（cysakiovo，commit fb20167） | 修图编辑器整套实现迁入：`app/src/main/java/com/saki/videocut/photoeditor/`（15 个 .kt） | GPL-3.0-or-later |

## AGPL-3.0-only 组件（代码迁入）

直播扩展阶段 1–4 将 [pure_live](https://github.com/liuchuancong/pure_live)（AGPL-3.0；仓库声明 SPDX `AGPL-3.0`，按 `AGPL-3.0-only` 处理）的直播平台适配器与签名逻辑移植到 `kernel/src/main/java/com/saki/videocut/kernel/impl/live/`：29 个 `*LivePlatform.kt` + `DouyinSign.kt` + `DouyuSigner.kt`，共 31 个文件。文件头保留 `SPDX-License-Identifier: AGPL-3.0-only` 与来源说明；上游 commit 与逐文件映射见 [docs/BORROWED.md](docs/BORROWED.md)。AGPL-3.0 全文见 [licenses/AGPL-3.0.txt](licenses/AGPL-3.0.txt)（不在此重复粘贴）。

| 组件 | 用途 | 许可 |
|---|---|---|
| pure_live（liuchuancong） | 直播平台适配器与签名移植（29 个平台 + 抖音/斗鱼签名）；Bigo、niconico 仅评估、未移植 | AGPL-3.0-only |

这些文件不并入本项目 GPL-3.0-only；含这些文件的 APK / kernel-pack 对外分发时须遵守 AGPL-3.0（包括向接收方提供对应源码与许可声明）。项目自有代码仍按 GPL-3.0-only 发布。

## Apache-2.0 组件（代码迁入）

图片模式的裁剪与手势实现（`app/src/main/java/com/saki/videocut/photo/crop/` 34 个 + `app/src/main/java/com/saki/videocut/photo/gesture/` 3 个，共 37 个 .kt）源自 [ImageToolbox](https://github.com/T8RIN/ImageToolbox)（T8RIN，Apache-2.0），随 saki-LinkDeck 的 photo 树带入本仓库。这 37 个文件保留 Apache-2.0 许可声明与 `Copyright (c) 2026 T8RIN (Malik Mukhametzyanov)` 原文，不被本项目许可覆盖；Apache-2.0 与 GPL-3.0 兼容，整包按 GPL-3.0-only 分发。

| 组件 | 用途 | 许可 |
|---|---|---|
| ImageToolbox（T8RIN） | 图片裁剪与手势实现迁入：`photo/crop/`、`photo/gesture/`（37 个 .kt） | Apache-2.0 |

逐文件的来源、commit、改动说明见 [docs/BORROWED.md](docs/BORROWED.md)。

## Apache-2.0 组件

上表中标注 Apache-2.0 的组件以 Apache License 2.0 随包分发，覆盖 AndroidX Media3（ExoPlayer / Transformer）、AndroidX core-ktx 1.15.0、activity-compose 1.9.3、lifecycle-runtime-ktx 2.8.7、lifecycle-viewmodel-compose 2.8.7、compose-bom 2024.10.01、material-icons-extended、ui-tooling-preview、ui-tooling（仅 debug）、OkHttp、Gson、kotlinx.coroutines、Jetpack Compose / Material3、AndroidX ExifInterface 1.3.7。Coil 与 nowinandroid 只借鉴了实现思路与写法，应用内没有引入它们的依赖，也没有随包分发其代码。

Apache License 2.0 全文（官方原文）：

```text

                                 Apache License
                           Version 2.0, January 2004
                        http://www.apache.org/licenses/

   TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION

   1. Definitions.

      "License" shall mean the terms and conditions for use, reproduction,
      and distribution as defined by Sections 1 through 9 of this document.

      "Licensor" shall mean the copyright owner or entity authorized by
      the copyright owner that is granting the License.

      "Legal Entity" shall mean the union of the acting entity and all
      other entities that control, are controlled by, or are under common
      control with that entity. For the purposes of this definition,
      "control" means (i) the power, direct or indirect, to cause the
      direction or management of such entity, whether by contract or
      otherwise, or (ii) ownership of fifty percent (50%) or more of the
      outstanding shares, or (iii) beneficial ownership of such entity.

      "You" (or "Your") shall mean an individual or Legal Entity
      exercising permissions granted by this License.

      "Source" form shall mean the preferred form for making modifications,
      including but not limited to software source code, documentation
      source, and configuration files.

      "Object" form shall mean any form resulting from mechanical
      transformation or translation of a Source form, including but
      not limited to compiled object code, generated documentation,
      and conversions to other media types.

      "Work" shall mean the work of authorship, whether in Source or
      Object form, made available under the License, as indicated by a
      copyright notice that is included in or attached to the work
      (an example is provided in the Appendix below).

      "Derivative Works" shall mean any work, whether in Source or Object
      form, that is based on (or derived from) the Work and for which the
      editorial revisions, annotations, elaborations, or other modifications
      represent, as a whole, an original work of authorship. For the purposes
      of this License, Derivative Works shall not include works that remain
      separable from, or merely link (or bind by name) to the interfaces of,
      the Work and Derivative Works thereof.

      "Contribution" shall mean any work of authorship, including
      the original version of the Work and any modifications or additions
      to that Work or Derivative Works thereof, that is intentionally
      submitted to Licensor for inclusion in the Work by the copyright owner
      or by an individual or Legal Entity authorized to submit on behalf of
      the copyright owner. For the purposes of this definition, "submitted"
      means any form of electronic, verbal, or written communication sent
      to the Licensor or its representatives, including but not limited to
      communication on electronic mailing lists, source code control systems,
      and issue tracking systems that are managed by, or on behalf of, the
      Licensor for the purpose of discussing and improving the Work, but
      excluding communication that is conspicuously marked or otherwise
      designated in writing by the copyright owner as "Not a Contribution."

      "Contributor" shall mean Licensor and any individual or Legal Entity
      on behalf of whom a Contribution has been received by Licensor and
      subsequently incorporated within the Work.

   2. Grant of Copyright License. Subject to the terms and conditions of
      this License, each Contributor hereby grants to You a perpetual,
      worldwide, non-exclusive, no-charge, royalty-free, irrevocable
      copyright license to reproduce, prepare Derivative Works of,
      publicly display, publicly perform, sublicense, and distribute the
      Work and such Derivative Works in Source or Object form.

   3. Grant of Patent License. Subject to the terms and conditions of
      this License, each Contributor hereby grants to You a perpetual,
      worldwide, non-exclusive, no-charge, royalty-free, irrevocable
      (except as stated in this section) patent license to make, have made,
      use, offer to sell, sell, import, and otherwise transfer the Work,
      where such license applies only to those patent claims licensable
      by such Contributor that are necessarily infringed by their
      Contribution(s) alone or by combination of their Contribution(s)
      with the Work to which such Contribution(s) was submitted. If You
      institute patent litigation against any entity (including a
      cross-claim or counterclaim in a lawsuit) alleging that the Work
      or a Contribution incorporated within the Work constitutes direct
      or contributory patent infringement, then any patent licenses
      granted to You under this License for that Work shall terminate
      as of the date such litigation is filed.

   4. Redistribution. You may reproduce and distribute copies of the
      Work or Derivative Works thereof in any medium, with or without
      modifications, and in Source or Object form, provided that You
      meet the following conditions:

      (a) You must give any other recipients of the Work or
          Derivative Works a copy of this License; and

      (b) You must cause any modified files to carry prominent notices
          stating that You changed the files; and

      (c) You must retain, in the Source form of any Derivative Works
          that You distribute, all copyright, patent, trademark, and
          attribution notices from the Source form of the Work,
          excluding those notices that do not pertain to any part of
          the Derivative Works; and

      (d) If the Work includes a "NOTICE" text file as part of its
          distribution, then any Derivative Works that You distribute must
          include a readable copy of the attribution notices contained
          within such NOTICE file, excluding those notices that do not
          pertain to any part of the Derivative Works, in at least one
          of the following places: within a NOTICE text file distributed
          as part of the Derivative Works; within the Source form or
          documentation, if provided along with the Derivative Works; or,
          within a display generated by the Derivative Works, if and
          wherever such third-party notices normally appear. The contents
          of the NOTICE file are for informational purposes only and
          do not modify the License. You may add Your own attribution
          notices within Derivative Works that You distribute, alongside
          or as an addendum to the NOTICE text from the Work, provided
          that such additional attribution notices cannot be construed
          as modifying the License.

      You may add Your own copyright statement to Your modifications and
      may provide additional or different license terms and conditions
      for use, reproduction, or distribution of Your modifications, or
      for any such Derivative Works as a whole, provided Your use,
      reproduction, and distribution of the Work otherwise complies with
      the conditions stated in this License.

   5. Submission of Contributions. Unless You explicitly state otherwise,
      any Contribution intentionally submitted for inclusion in the Work
      by You to the Licensor shall be under the terms and conditions of
      this License, without any additional terms or conditions.
      Notwithstanding the above, nothing herein shall supersede or modify
      the terms of any separate license agreement you may have executed
      with Licensor regarding such Contributions.

   6. Trademarks. This License does not grant permission to use the trade
      names, trademarks, service marks, or product names of the Licensor,
      except as required for reasonable and customary use in describing the
      origin of the Work and reproducing the content of the NOTICE file.

   7. Disclaimer of Warranty. Unless required by applicable law or
      agreed to in writing, Licensor provides the Work (and each
      Contributor provides its Contributions) on an "AS IS" BASIS,
      WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or
      implied, including, without limitation, any warranties or conditions
      of TITLE, NON-INFRINGEMENT, MERCHANTABILITY, or FITNESS FOR A
      PARTICULAR PURPOSE. You are solely responsible for determining the
      appropriateness of using or redistributing the Work and assume any
      risks associated with Your exercise of permissions under this License.

   8. Limitation of Liability. In no event and under no legal theory,
      whether in tort (including negligence), contract, or otherwise,
      unless required by applicable law (such as deliberate and grossly
      negligent acts) or agreed to in writing, shall any Contributor be
      liable to You for damages, including any direct, indirect, special,
      incidental, or consequential damages of any character arising as a
      result of this License or out of the use or inability to use the
      Work (including but not limited to damages for loss of goodwill,
      work stoppage, computer failure or malfunction, or any and all
      other commercial damages or losses), even if such Contributor
      has been advised of the possibility of such damages.

   9. Accepting Warranty or Additional Liability. While redistributing
      the Work or Derivative Works thereof, You may choose to offer,
      and charge a fee for, acceptance of support, warranty, indemnity,
      or other liability obligations and/or rights consistent with this
      License. However, in accepting such obligations, You may act only
      on Your own behalf and on Your sole responsibility, not on behalf
      of any other Contributor, and only if You agree to indemnify,
      defend, and hold each Contributor harmless for any liability
      incurred by, or claims asserted against, such Contributor by reason
      of your accepting any such warranty or additional liability.

   END OF TERMS AND CONDITIONS

   APPENDIX: How to apply the Apache License to your work.

      To apply the Apache License to your work, attach the following
      boilerplate notice, with the fields enclosed by brackets "[]"
      replaced with your own identifying information. (Don't include
      the brackets!)  The text should be enclosed in the appropriate
      comment syntax for the file format. We also recommend that a
      file or class name and description of purpose be included on the
      same "printed page" as the copyright notice for easier
      identification within third-party archives.

   Copyright [yyyy] [name of copyright owner]

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License.
```

## ncnn — BSD 3-Clause

```
Tencent is pleased to support the open source community by making ncnn available.
Copyright (C) 2017 Tencent.  All rights reserved.
If you have downloaded a copy of the ncnn binary from Tencent, please note that the ncnn binary is licensed under the BSD 3-Clause License.
If you have downloaded a copy of the ncnn source code from Tencent, please note that ncnn source code is licensed under the BSD 3-Clause License, except for the third-party components listed below which are subject to different license terms.  Your integration of ncnn into your own projects may require compliance with the BSD 3-Clause License, as well as the other licenses applicable to the third-party components included within ncnn.
A copy of the BSD 3-Clause License is included in this file.

Other dependencies and licenses:

Open Source Software Licensed Under the zlib License:
The below software in this distribution may have been modified by Tencent (“Tencent Modifications”). All Tencent Modifications are Copyright (C) 2017 Tencent.
----------------------------------------------------------------------------------------
1. neon_mathfun.h
Copyright (C) 2011 Julien Pommier

2. sse_mathfun.h
Copyright (C) 2007 Julien Pommier

3. avx_mathfun.h
Copyright (C) 2012 Giovanni Garberoglio
Interdisciplinary Laboratory for Computational Science (LISC)
Fondazione Bruno Kessler and University of Trento
via Sommarive, 18
I-38123 Trento (Italy)


Terms of the zlib License:
---------------------------------------------------
Copyright (c) <year> <copyright holders>

This software is provided 'as-is', without any express or implied warranty. In no event will the authors be held liable for any damages arising from the use of this software.

Permission is granted to anyone to use this software for any purpose, including commercial applications, and to alter it and redistribute it freely, subject to the following restrictions:

1. The origin of this software must not be misrepresented; you must not claim that you wrote the original software. If you use this software in a product, an acknowledgment in the product documentation would be appreciated but is not required.
2. Altered source versions must be plainly marked as such, and must not be misrepresented as being the original software.
3. This notice may not be removed or altered from any source distribution.



Open Source Software Licensed Under the BSD 2-Clause License:
The below software in this distribution may have been modified by Tencent (“Tencent Modifications”). All Tencent Modifications are Copyright (C) 2017 Tencent.
----------------------------------------------------------------------------------------
1. squeezenet  1.1
Copyright (c) 2016 Forrest N. Iandola and Matthew W. Moskewicz and Khalid Ashraf and Song Han and William J. Dally and Kurt Keutzer
All rights reserved.

2. caffe.proto  master
All contributions by the University of California:
Copyright (c) 2014-2017 The Regents of the University of California (Regents)
All rights reserved.

All other contributions:
Copyright (c) 2014-2017, the respective contributors
All rights reserved.


Terms of the BSD 2-Clause License:
--------------------------------------------------------------------
Redistribution and use in source and binary forms, with or without modification, are permitted provided that the following conditions are met:

Redistributions of source code must retain the above copyright notice, this list of conditions and the following disclaimer.
Redistributions in binary form must reproduce the above copyright notice, this list of conditions and the following disclaimer in the documentation and/or other materials provided with the distribution.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.



Open Source Software Licensed Under the BSD 3-Clause License:
The below software in this distribution may have been modified by Tencent (“Tencent Modifications”). All Tencent Modifications are Copyright (C) 2017 Tencent.
----------------------------------------------------------------------------------------
1. android.toolchain.cmake  master
Copyright (c) 2010-2011, Ethan Rublee
Copyright (c) 2011-2014, Andrey Kamaev
All rights reserved.


Terms of the BSD 3-Clause License:
--------------------------------------------------------------------

Redistribution and use in source and binary forms, with or without modification, are permitted provided that the following conditions are met:

Redistributions of source code must retain the above copyright notice, this list of conditions and the following disclaimer.
Redistributions in binary form must reproduce the above copyright notice, this list of conditions and the following disclaimer in the documentation and/or other materials provided with the distribution.
Neither the name of [copyright holder] nor the names of its contributors may be used to endorse or promote products derived from this software without specific prior written permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.

```

---

## rife-ncnn-vulkan — MIT

```
The MIT License (MIT)

Copyright (c) 2020 nihui

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

```

---

## Practical-RIFE — MIT

```
MIT License

Copyright (c) 2021 hzwer

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

```

---

## Real-ESRGAN — BSD 3-Clause

```
BSD 3-Clause License

Copyright (c) 2021, Xintao Wang
All rights reserved.

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions are met:

1. Redistributions of source code must retain the above copyright notice, this
   list of conditions and the following disclaimer.

2. Redistributions in binary form must reproduce the above copyright notice,
   this list of conditions and the following disclaimer in the documentation
   and/or other materials provided with the distribution.

3. Neither the name of the copyright holder nor the names of its
   contributors may be used to endorse or promote products derived from
   this software without specific prior written permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE
FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL
DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR
SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER
CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY,
OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.

```

---

## realesrgan-mobile — MIT

```
MIT License

Copyright (c) 2025 Ibrahim Ghadre

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.

```

## 仅参考、未随包分发

下列项目只在开发时参考其接口行为与算法配方，本项目未复制其代码、未引入其依赖，也没有随包分发：

| 项目 | 许可 | 参考范围 |
|---|---|---|
| yutto | GPL-3.0 | B 站接口调用流程与参数组织 |
| bilimiao2 | GPL-3.0 | B 站接口调用流程、字幕地址 https 修正等行为 |
| BBDown | MIT | B 站下载与解析流程 |
| yt-dlp | Unlicense | 各平台解析流程与接口配方 |
| bilibili-API-collect | CC-BY-NC-4.0（仅文档） | B 站接口字段与签名算法文档 |
| link-downloader（MoyerZhang-Claude） | GPL-3.0 | 文件模式（FileGet）提取流程与界面组织，未复制代码 |
| Seal（JunkFood02） | GPL-3.0-only | 下载队列与任务列表交互，未复制代码 |
| ImageToolbox（T8RIN） | Apache-2.0 | 图片模式编辑页信息层级与批量交互；另外迁入 37 个 crop/gesture 文件（见上文「Apache-2.0 组件（代码迁入）」） |

- 除 ImageToolbox 的 37 个 Apache-2.0 迁入文件外（见上文），上述项目均未复制其代码、未引入其依赖，仅参考接口行为与算法配方；本项目对应实现为独立编写。
- 因许可不可复用、只读思路而没有复制任何代码的项目：PanDL / cloud-drive-link-parsing（仓库根目录无 LICENSE，视为保留所有权利）。Bigo、niconico 仅做平台接口评估，未移植代码（原因见 [docs/live-platforms.md](docs/live-platforms.md)）；pure_live 已按 AGPL-3.0 迁入，见上文「AGPL-3.0-only 组件（代码迁入）」。详见 [docs/BORROWED.md](docs/BORROWED.md)。
- `extract/TwitterExtractor.kt` 的 `tokenFor` / `jsNumberToString` 移植自 yt-dlp（Unlicense，public domain）。
- `extract/YoutubeExtractor.kt` 的 `JsInterp` 移植自 yt-dlp（Unlicense，public domain）。
- `bili/Wbi.kt` 的 `mixinKeyEncTab` 数值表取自 yt-dlp（Unlicense）的实现，属 B 站 wbi 协议常量（事实数据），不是独创表达。

## 平台图标与商标（不属于开源许可范围）

`res/drawable-nodpi/plat_<id>.png` 是各视频平台 App 的图标，仅用于在界面里标识链接来源。

- 版权与商标归各平台所有者所有，本项目不主张任何权利，也不代表与这些平台存在合作或授权关系。
- 各图标的来源清单由作者另行维护。
- 若要公开发布或商用，请自行评估合规风险，或把 `ui/PlatformBadge.kt` 换回文字徽标。
