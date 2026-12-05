<div align="center">

<p>
  <strong>🇨🇳 简体中文</strong>
  &nbsp;&nbsp;|&nbsp;&nbsp;
  <a href="README.en.md"><strong>🌐 Read in English (English Video &amp; Screenshots) →</strong></a>
</p>

# Milo

### 主打手机端 App · 最高 120Hz 丝滑、不那么极客的新一代 AI 编排软件

**把主流 Chat AI 的清爽对话界面，与即时聊天软件直觉设计的 Bot 好友 / 群聊体验融为一体。**<br/>
大多数 AI 编排工具都是给极客敲黑框命令行的，而 Milo 把装在你电脑上的 **Claude、ChatGPT / Codex、Gemini、Antigravity 与本地模型** 变成像日常聊天软件一样顺手的 **最高 120Hz 原生高刷手机 App**（同时配备 Mac / Linux 原生桌面端）—— 打开就能单聊提问，也能拉起一群各司其职的 AI 助手协作干活。

<br/>

<a href="https://github.com/udhdh36/milo/releases/download/v2.35.8/Milo-Promo-ZH-60fps.mp4">
  <img src="docs/screenshots/promo-preview.gif" width="340" alt="Milo 中文终版宣传片动态预览" />
</a>

<p>
  <a href="https://github.com/udhdh36/milo/releases/download/v2.35.8/Milo-Promo-ZH-60fps.mp4"><b>🎬 点击播放 / 下载 92 秒中文终版 60 帧有声宣传片（MP4）</b></a>
  &nbsp;·&nbsp;
  <a href="https://github.com/udhdh36/milo/releases/tag/v2.35.10"><b>📦 下载各系统安装包（v2.35.10）</b></a>
</p>

</div>

---

## 🏆 一眼记住的六大王牌特性

- **🌐 手机实时「接管浏览器」**：AI 在电脑上干活遇到登录或验证码卡住时，手机聊天里直接弹出实时网页卡，点开全屏亲手登完一键交回给 AI 接着跑，密码全程不经过大模型。
- **💬 聊天软件式多 Bot 团队协作**：像用微信 / Telegram 一样管 AI 联系人，支持多助手拉群分 `#话题` 讨论、引用回复、气泡贴表情、拖拽拉出独立「旁聊」不乱主群，内置 50+ 款原创萌宠人格、长期记忆与主动汇报。
- **🧠 Chat AI 级透明对话与手机审批**：输入框随手换模型与 6 档思考深度，折叠时间线看清每一步联网与子助手动作；改代码或跑命令前手机同步弹出 `+ / -` 行级 Diff 审批卡，点同意才放行；随时一键「平行分叉」试新思路。
- **🧲 顺手一拉、一拖即固定的最高 120Hz 丝滑手感**：原生 C++20 物理弹簧引擎驱动最高 120Hz 高刷帧率；页面下拉直接呼出「小程序货架」与「扩展插件开关」；长按最常用的助手（如「幕僚长」）直接磁吸固定到底部导航栏，单手拇指一按直达。
- **📊 模型剩余额度一眼看清**：滑开毛玻璃侧边栏，直观显示各主力模型的 5 小时窗口与周配额剩余比例，彻底告别盲猜限流。
- **🔒 多台电脑秒切换 & 端到端加密**：顶部一键切换家里/公司多台电脑，支持全局秒搜、定时任务与实时双工语音；代码与密钥只留在你自己的设备上，手机与电脑全程 `Noise_NK-v2` 端到端加密。

---

## 📥 一键下载安装（v2.35.10）

不需要敲复杂命令，按你的设备直接点对应链接下载安装就能用：

| 你的设备 | 直接下载 | 一句话说明 |
| :--- | :--- | :--- |
| **Android 手机** | [**Milo-v2.35.10.apk**](https://github.com/udhdh36/milo/releases/download/v2.35.10/Milo-v2.35.10.apk) | 安卓手机直接安装，扫一下电脑上的二维码就能连上 |
| **macOS 电脑** | [**Milo-v2.35.10-macos-universal.dmg**](https://github.com/udhdh36/milo/releases/download/v2.35.10/Milo-v2.35.10-macos-universal.dmg) | 苹果 M 系列芯片与 Intel 电脑通用，拖进「应用程序」打开即用（已自带后台服务） |
| **Linux 桌面电脑** | [**Milo-v2.35.10-linux-amd64.deb**](https://github.com/udhdh36/milo/releases/download/v2.35.10/Milo-v2.35.10-linux-amd64.deb) · [**免安装版 .tar.gz**](https://github.com/udhdh36/milo/releases/download/v2.35.10/Milo-v2.35.10-linux-amd64.tar.gz) | Ubuntu / Debian 双击安装即可打开原生桌面客户端与后台服务 |
| **Windows 电脑** | [**64 位版 (.zip)**](https://github.com/udhdh36/milo/releases/download/v2.35.10/milo-daemon-v2.35.10-windows-amd64.zip) · [**ARM 版 (.zip)**](https://github.com/udhdh36/milo/releases/download/v2.35.10/milo-daemon-v2.35.10-windows-arm64.zip) | 解压运行里面的 `milod.exe`，就能用手机远程连接你的 Windows 电脑 |
| **Linux 云服务器** | [**amd64 (.tar.gz)**](https://github.com/udhdh36/milo/releases/download/v2.35.10/milo-daemon-v2.35.10-linux-amd64.tar.gz) · [**arm64 (.tar.gz)**](https://github.com/udhdh36/milo/releases/download/v2.35.10/milo-daemon-v2.35.10-linux-arm64.tar.gz) | 适合远程服务器、开发机或用来搭建你自己的私密中继 |
| **60 帧完整有声宣传片** | [**中文终版 MP4**](https://github.com/udhdh36/milo/releases/download/v2.35.8/Milo-Promo-ZH-60fps.mp4) · [**英文终版 MP4**](https://github.com/udhdh36/milo/releases/download/v2.35.8/Milo-Promo-EN-60fps.mp4) | 92 秒完整配乐视频，一口气演示全部 25 项核心功能 |

---

## ✨ 宣传片里演示了什么？五句话带你全部看懂

### 第一幕 · 打开就顺手：界面干干净净，模型还剩多少额度一眼看清

没有乱七八糟的弹窗和广告。打开就是清爽的一句问候和悬浮输入框；往右轻轻一滑打开毛玻璃侧边栏，**每个 AI 模型这 5 小时和这一周还剩多少可用额度**，直接用进度条摆在你眼前，再也不用聊到一半突然被限流打断。

<p align="center">
  <img src="docs/screenshots/03-greeting-composer.png" width="23%" alt="极简问候与悬浮输入框" />
  <img src="docs/screenshots/04-sidebar-usage.png" width="23%" alt="毛玻璃侧边栏与全新实时用量" />
  <img src="docs/screenshots/01-theme-porcelain.png" width="23%" alt="瓷白浅色主题" />
  <img src="docs/screenshots/02-theme-obsidian.png" width="23%" alt="曜黑深色主题" />
</p>

---

### 第二幕 · 思考看得见，安全你做主：AI 在干嘛清清楚楚，动你电脑前先问你

- **随手换模型、调思考深度**：在输入框旁边点一下，就能随时切换 Claude、ChatGPT、Gemini、Antigravity 等不同模型，简单问题秒回，难题开深度思考。
- **每一步操作都不藏着掖着**：AI 搜了什么网页、读了哪几个文件、派了几个小助手同时干活、当前对话记忆装了多少，全都整整齐齐收在时间线和圆环里，点一下就能展开看细节。
- **改文件、跑命令前手机弹窗让你批**：开启「需审批」后，AI 想在电脑上改代码或执行命令时，你的手机和电脑会同时弹出审批卡，**改了哪几个文件、加了几行删了几行（比如 `+24 / -8`）写得明明白白**，你点「允许」它才动手。
- **随时「平行分叉」试不同想法**：聊到一半想换个方向试试，又怕把现在的对话搞乱？一键从当前位置「分叉」出一条平行对话，两边独立推进、互不影响。

<p align="center">
  <img src="docs/screenshots/05-model-picker.png" width="23%" alt="输入框一键选模型" />
  <img src="docs/screenshots/06-tool-timeline.png" width="23%" alt="可折叠工具调用时间线" />
  <img src="docs/screenshots/08-approval-diff.png" width="23%" alt="手机端权限审批与代码增删对比" />
  <img src="docs/screenshots/09-fork-session.png" width="23%" alt="一键平行分叉对话" />
</p>

---

### 第三幕 · 一整个 AI 团队 + 手机实时「接管电脑浏览器」

在 Milo 里，AI 不再是一个孤零零的聊天框，而是一群能配合干活的搭档：

- **多助手拉群讨论 & 随时拉出「旁聊」**：你可以把「总控官」「视觉总监」「产品策划」拉进同一个群，按 `#话题` 分频道讨论、引用回复、给气泡点表情回应；临时想单独问某件事，按住拖一下就能开个「旁聊」小支线，不刷屏主群。
- **王牌功能 —— 手机直接接管电脑浏览器**：平时让 AI 去网页查资料、下素材，最烦的就是卡在「请登录账号」或验证码页面。现在只要遇到登录拦截，聊天里会直接弹出一张实时网页卡，点一下 **「接管」**，就能在手机屏幕上亲手输完 Google 等账号密码，登好后点 **「交回给助手」**，AI 立刻接着往下把活干完，密码全程不经过大模型。
- **有性格、记性好、还会主动向你汇报**：内置 **50 多款原创萌宠形象**（手指戳戳头像还会 Q 弹互动），你可以用大白话写清楚每个助手负责什么、打开长期记忆，还能让它每天定时主动给你发进度简报。

<p align="center">
  <img src="docs/screenshots/10-group-topics.png" width="23%" alt="多助手群聊与话题频道" />
  <img src="docs/screenshots/11-browser-takeover-card.png" width="23%" alt="对话内弹出实时网页接管卡片" />
  <img src="docs/screenshots/12-browser-takeover-live.png" width="23%" alt="手机全屏实时接管登录" />
  <img src="docs/screenshots/19-bot-soul-memory.png" width="23%" alt="助手职责、长期记忆与主动汇报" />
</p>

---

### 第四幕 · 顺手一拉、一拖即固定：最常用的工具就在手边

- **页面往下轻轻一拉，呼出工具百宝箱**：在消息页下拉，立刻打开 **小程序货架**（提示词工坊、字数/Token 估算、翻译润色、JSON 整理、待办卡片等）；在面板页下拉，就能一键开关 **GitHub、Figma、Notion、本地知识库、网页浏览等扩展插件**。
- **长按卡片「啪」地磁吸到底栏**：哪个助手或功能你每天都要点几十次（比如「幕僚长」），长按它的卡片直接往屏幕底部的导航栏一拖，就会像磁铁一样吸附固定成专属按钮，单手拇指一按直达。
- **多台电脑秒切换、全局搜索与实时语音**：不管你连的是家里台式机、随身笔记本还是公司工作站，顶部点一下就能秒切；支持 9 大分类全局搜索、设好时间自动跑定时任务，不方便打字时还能直接开实时语音对讲。

<p align="center">
  <img src="docs/screenshots/13-pulldown-miniprograms.png" width="23%" alt="下拉呼出小程序货架" />
  <img src="docs/screenshots/14-pulldown-plugins.png" width="23%" alt="下拉呼出扩展插件开关" />
  <img src="docs/screenshots/15-magnetic-dock.png" width="23%" alt="长按磁吸固定到底部导航栏" />
  <img src="docs/screenshots/17-multi-host-switch.png" width="23%" alt="多台电脑一键无感切换" />
</p>

---

### 第五幕 · 瓷白 · 曜黑双生美学 & 端到端加密：好看，而且隐私只属于你

- **白天瓷白清爽、夜晚曜黑护眼**：支持一键丝滑切换浅色/深色主题、7 款精选强调色与 50+ 款萌宠头像。
- **数据只留在你自己的设备上**：你的代码、文件、聊天记录和模型密钥全都保存在你自己的电脑里。手机和电脑之间全程采用端到端加密连接 —— 就像给两台设备拉了一条只有你俩能解开的专线，就算跨外网传输，任何中间服务器也看不到半个字。

<p align="center">
  <img src="docs/screenshots/16-global-search.png" width="23%" alt="9大分类全域搜索" />
  <img src="docs/screenshots/18-scheduled-tasks.png" width="23%" alt="自动化定时任务" />
  <img src="docs/screenshots/20-grokbot-50-avatars.png" width="23%" alt="50+ 原创萌宠助手形象库" />
  <img src="docs/screenshots/07-subagents-track.png" width="23%" alt="多子助手并行推进轨道" />
</p>

---

## 🚀 新手三步上手

1. **在电脑上打开 Milo**：下载上面对应你电脑系统的安装包（Mac 打开 `.dmg` 拖进应用程序运行；Ubuntu 安装 `.deb`；Windows 解压运行 `milod.exe`）。
2. **在手机上装好 App**：安卓手机下载安装 `Milo-v2.35.10.apk`。
3. **扫一下二维码就能聊**：在电脑端设置里点「配对手机设备」亮出二维码，拿手机扫一下就自动完成加密连接，马上开始使用。

---

<details>
<summary><b>🛠️ 开发者专区：目录结构、从源码构建与自动化测试（点击展开）</b></summary>

<br/>

### 仓库目录结构

```text
.
├── daemon/          # Go 编排守护进程 (milod)、命令行工具 (milo) 与零知识加密中继
├── desktop/         # macOS 原生桌面端 (Swift 6 / SwiftUI + CMiloNative C++20)
├── desktop-linux/   # Linux 原生桌面端 (Rust + GTK 4 / Vulkan)
├── app/             # Android 原生手机端 (Kotlin + C++20 JNI)
├── promo-video/     # Remotion 中英双语 60fps 宣传片工程与 120 BPM 原创配乐脚本
├── qa/              # 全栈自动化质量门禁脚本
├── DESIGN_SYSTEM.md # 瓷白/曜黑双主题视觉与交互规范
├── QUALITY_STANDARD.md # 全栈工程与安全门禁标准
└── REVIEW_FIXES.md  # 安全与同步审查基线说明
```

### 从源码编译

```bash
# 1. Go 守护进程与 CLI（需 Go 1.24+）
cd daemon && go build -trimpath -o bin/milod ./cmd/milod && go build -trimpath -o bin/milo ./cmd/milo

# 2. macOS 桌面端（macOS 14+ / Xcode 16+）
./desktop/scripts/bundle_app.sh

# 3. Linux 桌面端（Ubuntu 24.04+ / Rust + GTK 4）
cd desktop-linux && ./scripts/install_ubuntu.sh

# 4. Android 手机端（JDK 17 + Android SDK 35 + NDK 27）
./gradlew :app:testDebugUnitTest :app:assembleDebug

# 5. 一键运行全栈自动化测试
bash qa/scripts/run_qa_suite.sh
```

</details>

---

## 📄 开源协议

本项目基于 [MIT License](LICENSE) 开源。
