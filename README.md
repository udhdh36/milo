# Milo

**全端原生、端到端加密的跨设备 AI 工作台与多 Agent 协同套件。**

Milo 将本机 AI CLI（Claude Code、Codex、Gemini CLI、Antigravity 等）与自定义 OpenAI 兼容 / 本地模型（Ollama）统一编排到本地 Go 守护进程 `milod` 中，并通过原生桌面端与移动端实现低延迟实时同步、多宿主机切换、自动化 Bot 协作与安全审批控制。

---

## 核心特性

- **四端全原生实现**
  - **Go 守护进程与 CLI**（`daemon/`）：零第三方重型框架的高性能编排引擎（`milod`）、命令行客户端（`milo`）与零知识中继模式（`milod -relay-only`）。
  - **macOS 桌面端**（`desktop/`）：Swift 6 + SwiftUI 原生应用与 `CMiloNative` C++20 底层加速。
  - **Linux 桌面端**（`desktop-linux/`）：Rust + GTK 4（Vulkan/Wayland）原生客户端，支持 systemd 用户服务自动托管。
  - **Android 移动端**（`app/`）：Kotlin 原生 UI + C++20 JNI 物理动画与加解密核心。
- **Fail-Closed 端到端加密（E2EE）**
  - 基于 Noise_NK-v2 方向性密钥派生（`X25519` + `HMAC/HKDF-SHA256` + `ChaCha20-Poly1305`），带 64 包滑动窗口防重放与宿主机公钥钉扎（Pinned Public Key）。
  - 支持 **扫码/链接配对**（10 分钟过期 HMAC `offerToken`）、**SSH 隧道自动认证**、**局域网/Tailscale 直连** 与 **自建零知识中继（Relay）**；可选开启「新设备需本机确认」。
- **分级工具权限与审批卡片**
  - 支持 `只读 / 计划`、`需审批`（改文件或执行命令时在桌面与手机同步弹出审批卡片）、`自动编辑`（仅读写文件、不执行终端命令）、`完全访问` 四级权限控制。
- **多 Agent Bot、定时任务与实时浏览器接管**
  - 内置 50 套 Grokbot 几何头像、群聊/私聊编排、持久化浏览器会话与移动端竖屏接管登录流。
- **双主题极简设计**
  - Porcelain（瓷白）/ Obsidian（曜黑）双主题、自绘线性图标体系与多主题强调色。

---

## 仓库结构

```text
.
├── daemon/          # Go 1.24 编排守护进程 (milod)、CLI (milo) 与零知识中继
├── desktop/         # macOS 原生客户端 (Swift 6 / SwiftUI + CMiloNative C++20)
├── desktop-linux/   # Linux 原生客户端 (Rust + GTK 4 / Vulkan)
├── app/             # Android 原生客户端 (Kotlin + C++20 JNI)
├── qa/              # 全栈自动化回归门禁与走查脚本
├── DESIGN_SYSTEM.md # 双主题视觉与交互设计规范
├── QUALITY_STANDARD.md # 全栈质量标准与安全边界
└── REVIEW_FIXES.md  # 安全审查修复基线说明
```

---

## 快速开始

### 1. 构建并运行 Go 守护进程（`milod` & `milo`）

需要 **Go 1.24+**。

```bash
cd daemon
go build -trimpath -o bin/milod ./cmd/milod
go build -trimpath -o bin/milo ./cmd/milo

# 启动本机守护进程（默认监听 :8787）
./bin/milod
```

#### 自建零知识中继服务（可选）

如果希望跨公网连接且不依赖局域网或 Tailscale，可以在任意一台公网服务器上运行中继模式（中继仅透传 E2EE 密文，无权解密或签发授权）：

```bash
./bin/milod -relay-only -addr :8788
```

宿主机启动时可通过环境变量或设置页配置中继地址：

```bash
MILO_DEFAULT_RELAY="wss://relay.example.com/v1/relay/host" ./bin/milod
```

---

### 2. 构建 macOS 桌面端（macOS 14+ / Xcode 16+）

```bash
./desktop/scripts/bundle_app.sh
open desktop/build/Milo.app
```

> 打包时默认不内置任何第三方中继地址；如需为私有构建注入默认中继，可在执行脚本前传入 `MILO_DEFAULT_RELAY`。

---

### 3. 构建 Linux 桌面端（Ubuntu 24.04+ / Rust + GTK 4）

```bash
sudo apt-get install -y libgtk-4-dev pkg-config build-essential
cd desktop-linux
./scripts/install_ubuntu.sh
```

更多细节参见 [desktop-linux/README.md](desktop-linux/README.md)。

---

### 4. 构建 Android 移动端（JDK 17 + Android SDK 35 + NDK 27）

```bash
# 运行调试构建与单元测试
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

构建签名发布版（Release APK）请将签名密钥文件放在仓库外的安全目录，通过环境变量传入：

```bash
export MILO_KEYSTORE_PATH="$HOME/.milo-keys/your-release.p12"
export MILO_KEYSTORE_PASSWORD="your-store-password"
export MILO_KEY_ALIAS="your-key-alias"
export MILO_KEY_PASSWORD="your-key-password"

./gradlew :app:assembleRelease
```

---

## 全栈自动化测试

```bash
bash qa/scripts/run_qa_suite.sh
```

该脚本会依次运行：
1. Go Daemon 全量测试 + `-race` 并发数据竞争检查；
2. macOS Swift 单元测试、实机守护进程集成测试与 UI 静态规范门禁（在 macOS 上）；
3. Android JVM 单元测试、宿主机 C++20 JNI 物理/加密引擎测试与 Lint 检查；
4. Linux GTK4 Rust 单元测试（在安装 `libgtk-4-dev` 的主机上）。

---

## 安全说明

- 本机 WebSocket / HTTP 控制接口拒绝携带 `Origin` 头的浏览器跨站请求，且要求本机令牌校验（`~/.milo/local_auth_token`）。
- 切勿将 `.p12` / `.jks` 签名密钥、`local.properties` 或个人中继/API 凭据提交到版本控制中。
- 详细安全不变量见 [QUALITY_STANDARD.md](QUALITY_STANDARD.md) 与 [REVIEW_FIXES.md](REVIEW_FIXES.md)。

---

## 开源协议

本项目基于 [MIT License](LICENSE) 开源。
