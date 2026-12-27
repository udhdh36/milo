# 给 AI 编程助手的说明（项目铁律）

开始阅读或修改这个项目之前，**必须无条件遵守以下全部死规矩**：

---

## 死规矩一：单端指出的 Bug，必须全栈联查、一次修齐（零例外）

只要用户指出**任意一端**（Android 手机端、macOS 桌面端、Linux 桌面端、或 Go 守护进程/CLI/中继）存在 bug、异常、状态不同步、协议字段缺失、安全漏洞或交互缺陷，**严禁只修被点名的那一端就交差**，必须自动升级为全栈排查与同步修复：

1. **先追根溯源，核对上下游契约**：
   - 判断问题是单端实现瑕疵、多端复用的算法/状态机通病，还是 `daemon` 下发数据 / WebSocket 增量同步 / RPC 协议契约问题。
   - 凡涉及协议字段、RPC 方法与参数、事件流（chunk / snapshot / delta）、权限/配对逻辑或持久化结构变更，**四端必须同步修改并保持完全兼容**。
2. **四端横向逐一检索，同一次任务全部修完**：
   动手改代码前，必须在以下全部四端的对应模块中搜索同类逻辑，凡存在相同或衍生隐患的一律当场修齐，绝不留到下次等用户发现：
   - **Go 守护进程 / CLI / 中继（`daemon/`）**：HTTP/WS RPC 与鉴权（`internal/server/`、`internal/ws/`、`internal/relay/`）、状态与 `messageSeq`/增量重放（`internal/store/`）、编排与审批/Bot（`internal/orchestrator/`、`cmd/milo/`）、模型与工具权限（`internal/providers/`）、Noise E2EE 与隧道发现（`internal/crypto/`、`internal/tunnel/`、`internal/discovery/`）。
   - **macOS 桌面端（`desktop/`）**：模型与状态机（`Sources/MiloCore/Models/Models.swift`、`Sources/MiloCore/Store/AppStore.swift`）、守护进程通信与 E2EE（`Sources/MiloCore/Runtime/`）、SwiftUI 视图/Markdown/主题图标（`Sources/MiloCore/Views/`、`Sources/MiloCore/Theme/`）及原生 C++（`Sources/CMiloNative/`）。
   - **Linux 桌面端（`desktop-linux/`）**：模型与状态机（`src/models.rs`、`src/state.rs`）、守护进程通信与 Noise E2EE（`src/daemon.rs`、`src/crypto.rs`）、GTK4 视图/Markdown/图标主题（`src/ui/`、`src/markdown.rs`、`src/icons.rs`、`src/avatars.rs`、`src/theme.rs`）。
   - **Android 移动端（`app/`）**：模型/状态机/持久化（`model/Models.kt`、`state/AppStore.kt`、`state/*Persistence.kt`）、远端 WS/直连/SSH/E2EE（`runtime/`）、视图/Markdown/主题（`ui/`、`core/`）及 C++20 JNI（`app/src/main/cpp/`）。
3. **补齐各端回归测试并跑通全栈门禁**：
   - 改动波及哪几端，就同步补充/更新哪几端的回归测试，并运行 `bash qa/scripts/run_qa_suite.sh` 验证全绿（宿主机已装 `gtk4` 时含 `desktop-linux` 的 `cargo test`；未安装时也必须逐行核对 `desktop-linux/` 代码与测试同步更新）。
4. **最终回复必须附带「全栈四端排查清单」**：
   - 每次修完 bug 回复用户时，**必须逐一列出** `daemon`、`desktop (macOS)`、`desktop-linux`、`app (Android)` 四端各自的核查结论（注明**已同步修改的文件**，或**经核查不受影响的具体原因**），不得含糊略过任何一端。

---

## 死规矩二：严禁回退审查修复与设计基线

开始修改前请先阅读：

1. **[REVIEW_FIXES.md](REVIEW_FIXES.md)**：2026-12-01 审查后的安全和数据修复。里面列出的行为都是**故意设计的**，包括：
   - 已彻底移除 8 位配对码与 `/v1/pair/code`：`offerToken` 10 分钟过期且在刷新/撤销设备时立即作废；SSH 隧道通过内存读取 `~/.milo/local_auth_token` 自动换取可撤销 `deviceToken`；默认关闭「新设备需本机确认」（直连 IP / Tailscale / 中继免在电脑上点「允许」，仍限流并隔离冲突公钥），用户手动开启「新设备需本机确认」时未带 `offerToken` 的请求固定待审批且隔离已批准设备；
   - 「自动编辑」不执行命令；
   - 「需审批」会弹出审批卡片；
   - 重放清洗的规则、`messageSeq` 的保护规则。

   不要把这些当成 bug 改回去，也不要删除或弱化对应的测试（`*review_fixes_test.go`、`chat_approval_test.go`、`relay_test.go`）。
2. **[QUALITY_STANDARD.md](QUALITY_STANDARD.md)**、**[DESIGN_SYSTEM.md](DESIGN_SYSTEM.md)**：全栈质量门禁和双主题界面规范。

如果你的修改和 `REVIEW_FIXES.md` 有冲突，先停下来向用户说明，不要直接改。

---

## 死规矩三：严禁擅自修改顶部遮罩（零例外，除非用户明确要求）

**顶部遮罩是严格冻结的视觉基线，任何情况下都绝对禁止修改，除非用户在当前请求中明确要求修改顶部遮罩**：

- **冻结范围（全端）**：
  - Android：`app/src/main/java/com/nexusai/app/core/UiKit.kt` 中的 `computeTopAtmosphericAlpha`、`buildTopAtmosphericGradientStops`；`app/src/main/java/com/nexusai/app/ui/chat/SessionTabView.kt` 中的 `TopFadeScrimView`（AGSL 着色器、渐变公式 `pow(sin((1 - t) * π/2), 2.35)`、`topSolidPx`、`maxAlpha` 及各页面 `topScrimView`/`topScrim`/`drawerTopScrimView` 的高度、透明度与调用参数）。
  - iOS：`ios/Sources/MiloCore/Views/Components/MobileChromeComponents.swift` 中的 `MiloTopFadeScrim` 与同源顶部渐变算法。
  - macOS / Linux 对应顶栏渐隐遮罩。
- **严禁行为**：不得以"审美优化"、"防止顶栏按钮透字"、"提高对比度"、"增加实色保护段（如 `protectChatHeader` / `t*t*t`）"或任何未获用户点名的理由修改顶部遮罩的数学曲线、着色器、透明度、高度或调用参数。
- **测试锁定**：`app/src/test/java/com/nexusai/app/VisualPolishTest.kt`（`topFadeScrimKeepsOriginalOpticalCurveLocked`）与 `app/src/test/java/com/nexusai/app/AppStoreAndPhysicsTest.kt` 锁定原光学曲线，严禁删除或放宽。
