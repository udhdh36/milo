<div align="center">

# Milo

### 把你电脑上的最强 AI 团队，原封不动装进口袋里

不用守在电脑前，也不用在不同软件之间来回切窗口。<br/>
Milo 把你电脑上的 **Claude、ChatGPT / Codex、Gemini、Antigravity 与本地模型** 连成一体 ——<br/>
无论拿手机躺在沙发上，还是坐在 Mac / Linux 桌前，都能像聊天一样指挥一整个 AI 团队帮你写代码、查资料、盯进度。

<br/>

<a href="https://github.com/udhdh36/milo/releases/download/v2.35.8/Milo-Promo-60fps.mp4">
  <img src="docs/screenshots/promo-preview.gif" width="340" alt="Milo 60帧宣传片动态预览" />
</a>

<p>
  <a href="https://github.com/udhdh36/milo/releases/download/v2.35.8/Milo-Promo-60fps.mp4"><b>▶ 点击观看 / 下载 92 秒完整版 60 帧有声宣传片（MP4）</b></a>
  &nbsp;·&nbsp;
  <a href="https://github.com/udhdh36/milo/releases/tag/v2.35.8"><b>📦 前往下载各系统安装包（v2.35.8）</b></a>
</p>

</div>

---

## 📥 直接下载安装（v2.35.8）

不需要敲命令编译，按你的设备直接下载对应安装包即可使用：

| 系统平台 | 安装包下载 | 说明 |
| :--- | :--- | :--- |
| **Android 手机端** | [**Milo-v2.35.8.apk**](https://github.com/udhdh36/milo/releases/download/v2.35.8/Milo-v2.35.8.apk) | 支持主流安卓手机（arm64 / x86_64），装上扫码即可连电脑 |
| **macOS 桌面端** | [**Milo-v2.35.8-macos-universal.dmg**](https://github.com/udhdh36/milo/releases/download/v2.35.8/Milo-v2.35.8-macos-universal.dmg) | 通用双架构（Apple Silicon M 系列芯片 & Intel 均支持），拖入 Applications 即用，已内置后台服务 |
| **Linux 桌面端** | [**Milo-v2.35.8-linux-amd64.deb**](https://github.com/udhdh36/milo/releases/download/v2.35.8/Milo-v2.35.8-linux-amd64.deb) · [**便携版 .tar.gz**](https://github.com/udhdh36/milo/releases/download/v2.35.8/Milo-v2.35.8-linux-amd64.tar.gz) | Ubuntu / Debian 双击或 `apt install` 一键安装原生 GTK4 桌面端与后台服务 |
| **Windows 电脑后台** | [**x64 版 (.zip)**](https://github.com/udhdh36/milo/releases/download/v2.35.8/milo-daemon-v2.35.8-windows-amd64.zip) · [**ARM64 版 (.zip)**](https://github.com/udhdh36/milo/releases/download/v2.35.8/milo-daemon-v2.35.8-windows-arm64.zip) | 解压运行 `milod.exe` 即可把 Windows 电脑变成宿主机，用手机远程连接控制或使用 `milo.exe` 命令行 |
| **Linux 服务器 / 中继** | [**amd64 (.tar.gz)**](https://github.com/udhdh36/milo/releases/download/v2.35.8/milo-daemon-v2.35.8-linux-amd64.tar.gz) · [**arm64 (.tar.gz)**](https://github.com/udhdh36/milo/releases/download/v2.35.8/milo-daemon-v2.35.8-linux-arm64.tar.gz) | 适合无界面的云服务器、远程开发机或自建加密中继节点 |
| **高清有声宣传片** | [**Milo-Promo-60fps.mp4**](https://github.com/udhdh36/milo/releases/download/v2.35.8/Milo-Promo-60fps.mp4) | 92 秒 60 帧完整宣传视频（120 BPM 原创配乐，一口气演示全部 25 项核心体验） |

---

## ✨ 为什么好用？一眼看懂 Milo 的五大核心体验

### 1. 打开就顺手：干净克制，模型剩余额度一眼看清

没有花里胡哨的广告弹窗和复杂菜单。打开就是清爽的一句问候和悬浮输入框；滑开毛玻璃侧边栏，每个主力模型的 **5 小时窗口与周配额还剩多少** 直接用进度条摆在眼前，再也不用盲猜什么时候会限流。

<p align="center">
  <img src="docs/screenshots/03-greeting-composer.png" width="23%" alt="极简问候与悬浮输入框" />
  <img src="docs/screenshots/04-sidebar-usage.png" width="23%" alt="毛玻璃侧边栏与全新实时用量" />
  <img src="docs/screenshots/01-theme-porcelain.png" width="23%" alt="瓷白浅色主题" />
  <img src="docs/screenshots/02-theme-obsidian.png" width="23%" alt="曜黑深色主题" />
</p>

---

### 2. 思考看得见，安全你做主：AI 干了什么清清楚楚，改东西前先问你

- **输入框随手换模型、调思考深度**：在同一个对话里就能随时切换 Claude、ChatGPT、Gemini、Antigravity 等不同引擎，还能调节 6 档思考深度。
- **每一步操作都不黑盒**：AI 搜了什么网页、读了哪几个文件、派了几个子助手并行干活、上下文用了多少，全部收纳在干净的时间线和圆环里，想看细节一键展开。
- **危险操作手机上直接审批**：开启「需审批」模式后，AI 想在电脑上跑命令或改代码时，你的手机和桌面会同步弹出审批卡，**连改了哪几个文件、增删了几行（如 `+24 / -8`）都列得明明白白**，点一下同意才放行。
- **随时「平行分叉」试新思路**：聊到一半想换个方案试试？不用重头再来，直接从当前节点分叉出一条新对话，两边互不干扰。

<p align="center">
  <img src="docs/screenshots/05-model-picker.png" width="23%" alt="输入框一键选模型" />
  <img src="docs/screenshots/06-tool-timeline.png" width="23%" alt="可折叠工具时间线" />
  <img src="docs/screenshots/08-approval-diff.png" width="23%" alt="权限审批与代码改动摘要" />
  <img src="docs/screenshots/09-fork-session.png" width="23%" alt="一键平行分叉会话" />
</p>

---

### 3. 一整个 AI 团队 + 手机实时「接管浏览器」

Milo 里的 AI 不只是一个冷冰冰的问答框，而是一群各司其职的伙伴：

- **拉群分话题协作 & 随时开旁聊**：可以把「总控官」「视觉总监」「产品策划」拉进同一个群，按 `#话题` 分频道讨论、引用回复、给消息贴表情回应；想到临时问题，轻轻一拖就能拉出「旁聊」小窗，不弄乱主群记录。
- **王牌体验 —— 手机实时接管电脑浏览器**：让 AI 去网页查资料或导素材，万一遇到需要登录账号（比如 Google 登录）或点确认怎么办？Milo 会在聊天里直接弹出一张实时网页卡，点 **「接管」** 就能在手机全屏亲手输完账号密码，再点一下 **「交回给助手」**，AI 立刻无缝接着往下干活。
- **有性格、有记忆、还会主动找你**：内置 **50+ 款原创几何萌宠形象**（戳戳头像还会有Q弹物理反馈），你可以用大白话定义每个助手的职责、开启长期记忆，甚至设置它每天主动给你同步几次进展。

<p align="center">
  <img src="docs/screenshots/10-group-topics.png" width="23%" alt="多助手群聊与话题频道" />
  <img src="docs/screenshots/11-browser-takeover-card.png" width="23%" alt="对话内实时弹出登录接管卡片" />
  <img src="docs/screenshots/12-browser-takeover-live.png" width="23%" alt="手机全屏实时接管网页登录" />
  <img src="docs/screenshots/19-bot-soul-memory.png" width="23%" alt="助手职责、长期记忆与主动脉搏" />
</p>

---

### 4. 顺手一拉、一拖即固定：高频工具触手可及

- **往下顺手一拉，呼出暗色工具架**：在列表页轻轻下拉，就能直接打开常用的 **小程序货架**（提示词工坊、Token 估算、翻译润色、JSON 整理等）；在面板页下拉，就能一键开关 **GitHub、Figma、Notion、本地知识库、MCP 等扩展插件**。
- **长按磁吸固定到底栏**：哪个助手或功能用得最多（比如「幕僚长」），长按卡片直接往底栏一拖，「啪」地一下磁吸固定成底部专属按钮，单手一按直达。
- **跨电脑切换、全局秒搜与定时巡检**：家里有台式机、公司有笔记本、云端还有服务器？顶部一键就能在不同电脑之间无感切换；支持 9 大分类全局搜索、定时自动跑日报/巡检任务，以及免提实时语音对讲。

<p align="center">
  <img src="docs/screenshots/13-pulldown-miniprograms.png" width="23%" alt="下拉呼出小程序货架" />
  <img src="docs/screenshots/14-pulldown-plugins.png" width="23%" alt="下拉呼出全插件开关" />
  <img src="docs/screenshots/15-magnetic-dock.png" width="23%" alt="长按磁吸固定到底部导航栏" />
  <img src="docs/screenshots/17-multi-host-switch.png" width="23%" alt="多台电脑一键切换互联" />
</p>

---

### 5. 静奢双生美学 & 端到端加密：好看，而且隐私只属于你

- **瓷白 ↔ 曜黑双主题 + 7 款定制强调色 + 50+ 萌宠头像**：日间温润清爽，夜间深邃护眼，切换丝滑无割裂。
- **真正的端到端加密（E2EE）**：你的代码、聊天记录和模型密钥始终留在你自己的电脑上。手机和电脑之间采用 `Noise_NK-v2` 端到端加密通信，支持 **扫码一键配对**、**局域网 / Tailscale 直连**、**SSH 隧道自动免配登录**，哪怕通过中继服务器转发，中继也只能看到乱码密文，无法窥探任何内容。

<p align="center">
  <img src="docs/screenshots/16-global-search.png" width="23%" alt="9大分类全域搜索" />
  <img src="docs/screenshots/18-scheduled-tasks.png" width="23%" alt="自动化定时任务" />
  <img src="docs/screenshots/20-grokbot-50-avatars.png" width="23%" alt="50+ 原创萌宠助手形象库" />
  <img src="docs/screenshots/07-subagents-track.png" width="23%" alt="并行子助手协同轨道" />
</p>

---

## 🚀 三步开始使用

1. **在电脑上启动 Milo**：
   - **Mac 用户**：下载打开 `Milo-v2.35.8-macos-universal.dmg`，把 `Milo.app` 拖进应用程序并打开，后台服务会自动随应用启动。
   - **Ubuntu / Debian 用户**：安装 `Milo-v2.35.8-linux-amd64.deb`，从应用菜单打开 `Milo` 即可。
   - **Windows / 服务器用户**：解压对应系统的 `milo-daemon` 压缩包，双击或命令行运行 `milod`。
2. **在手机上安装 App**：下载安装 `Milo-v2.35.8.apk`。
3. **扫码连上电脑**：在电脑端设置里点「配对手机设备」展示二维码，用手机端扫一扫即可完成加密绑定，马上开聊。

---

<details>
<summary><b>🛠️ 给开发者的说明：仓库结构、从源码构建与自动化测试（点击展开）</b></summary>

<br/>

### 仓库目录结构

```text
.
├── daemon/          # Go 编排守护进程 (milod)、命令行工具 (milo) 与零知识中继
├── desktop/         # macOS 原生客户端 (Swift 6 / SwiftUI + CMiloNative C++20)
├── desktop-linux/   # Linux 原生客户端 (Rust + GTK 4 / Vulkan)
├── app/             # Android 原生客户端 (Kotlin + C++20 JNI)
├── promo-video/     # Remotion 60fps 宣传片工程与 120 BPM 原创配乐合成脚本
├── qa/              # 全栈自动化回归门禁脚本
├── DESIGN_SYSTEM.md # 双主题视觉与交互设计规范
├── QUALITY_STANDARD.md # 全栈质量标准与安全边界
└── REVIEW_FIXES.md  # 安全审查修复基线说明
```

### 从源码编译各端

#### 1. Go 守护进程与 CLI（`milod` & `milo`，需 Go 1.24+）
```bash
cd daemon
go build -trimpath -o bin/milod ./cmd/milod
go build -trimpath -o bin/milo ./cmd/milo
./bin/milod
```

自建公网零知识中继（可选，中继仅转发端到端加密密文）：
```bash
./bin/milod -relay-only -addr :8788
```

#### 2. macOS 桌面端（macOS 14+ / Xcode 16+）
```bash
./desktop/scripts/bundle_app.sh
open desktop/build/Milo.app
```

#### 3. Linux 桌面端（Ubuntu 24.04+ / Rust + GTK 4）
```bash
sudo apt-get install -y libgtk-4-dev pkg-config build-essential
cd desktop-linux
./scripts/install_ubuntu.sh
```

#### 4. Android 移动端（JDK 17 + Android SDK 35 + NDK 27）
```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

#### 5. 运行全栈自动化测试套件
```bash
bash qa/scripts/run_qa_suite.sh
```

</details>

---

## 📄 开源协议

本项目基于 [MIT License](LICENSE) 开源。
