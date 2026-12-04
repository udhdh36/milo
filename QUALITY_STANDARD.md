# Milo 全栈产品质量工程标准与门禁体系（Quality Standard）

> 本文档定义 Milo 在架构、安全、同步一致性、性能帧率、排版视觉及 CI 自动化验证上的可量化上线门禁。所有条款均已在对应单元测试、Race 检测或实机脚本中落地校验。

---

## 一、全栈自动化门禁总览（[`qa/scripts/run_qa_suite.sh`](qa/scripts/run_qa_suite.sh)）

> **铁律（单端缺陷全栈联查）**：凡指出任一端的 bug，必须同时排查并同步修复 `daemon/`、`desktop/`（macOS）、`desktop-linux/`（Linux GTK4）与 `app/`（Android）四端中的同类逻辑与协议契约，严禁只修单端（详见 [`AGENTS.md`](AGENTS.md)）。

任何涉及 `daemon/`、`desktop/`、`desktop-linux/` 或 `app/` 的改动，合并前必须一键跑通全栈自动化套件：

```bash
bash qa/scripts/run_qa_suite.sh
```

| 端侧 | 必过检查项 | 当前强门禁标准 |
|---|---|---|
| **Go Daemon** | `cd daemon && go test -count=1 -race ./...` | 全测试包（含 `-race` 并发数据竞争检查）0 失败、0 跳过 |
| **macOS Desktop** | `cd desktop && swift test` | 包含静态架构/视觉门禁、`MiloLiveDaemonTests`、`MiloQualityAuditTests` 全绿，且控制台 0 运行时告警（如 `FocusState`） |
| **Linux Desktop** | `cd desktop-linux && cargo test` | Rust + GTK4 端模型、Noise E2EE、增量流式合帧与 UI 状态单测全绿（无 `gtk4` 宿主机需人工同步审查代码与测试） |
| **Android Mobile** | `./gradlew testDebugUnitTest`（加发布构建 `assembleRelease`） | JNI C++20 双架构（`arm64-v8a` + `x86_64`）编译通过，全量 JVM 单测 + 物理引擎/加密/编解码校验 0 失败 |
| **实机/仿真走查** | `python3 qa/scripts/run_android_baseline_walkthrough.py --tag verified` | 17 项核心 UI/交互/断线重连/冷启动恢复链路 `ok: true`；检查 `gfxinfo`、`meminfo`、`logcat` 与 UI XML 无障碍标签 |

---

## 二、安全与数据边界硬标准（Zero-Tolerance Invariants）

1. **代理头感知回环鉴权**：
   - [`http.go`](daemon/internal/server/http.go#L96-L110) `isTrustedLoopbackRequest` 严格拒绝将携有 `CF-Connecting-IP`、`Cf-Ray`、`X-Forwarded-For`、`X-Real-IP`、`Forwarded` 的请求认定为本机免密来源；Cloudflare Quick Tunnel 转发流量必须通过已授权令牌验证。
   - `GET /v1/attachments/<name>` 与 WebSocket `attachment.fetch`（`<= 22 MiB` 上限）强制校验 Bearer/Query Token 并进行符号链接 containment 检查。
   - **回归测试锁定**：[`integration_test.go`](daemon/internal/server/integration_test.go) `TestForwardingHeaderLoopbackSpoofAndOrphanCleanup`。
2. **E2EE Fail-Closed 棘轮策略**：
   - [`MiloDaemonClient.swift`](desktop/Sources/MiloCore/Runtime/MiloDaemonClient.swift) 与 [`MiloRemoteClient.kt`](app/src/main/java/com/nexusai/app/runtime/MiloRemoteClient.kt) 持有密钥对或钉住宿主机公钥 `pinnedPubKey` 时，`e2ee.upgrade` 失败、超时或公钥不匹配（含空公钥）必须**立即关闭连接**，严禁降级发回明文 `hello`。
   - 中继房槽（[`relay/hub.go`](daemon/internal/relay/hub.go)）按 `serverId` 绑定 `hostToken`，拒绝未授权覆盖。
3. **沙盒文件 containment 与 CLI 参数最小暴露**：
   - [`resolveSafeWorkdirPath`](daemon/internal/providers/http_drivers.go) 经 `resolveSymlinkAware` 与 `filepath.Rel` 拦截所有 `..` 与外部符号链接逃逸（由 `TestResolveSafeWorkdirPathRejectsSymlinkEscape` 锁定）。
   - `runAgyOnce` 限制单次命令行提示词参数 `<= 128 KiB`，主执行链路走 stdio `agy acp`。
4. **Android 本地敏感凭证与进程生命周期卫生**：
   - [`AndroidManifest.xml`](app/src/main/AndroidManifest.xml#L16) 强制设置 `android:allowBackup="false"`；保持 `usesCleartextTraffic="true"` 以兼容局域网/Tailscale 动态 RFC1918 IP。
   - 设备令牌、钉住公钥与客户端 X25519 私钥经 Android Keystore `AES/GCM/NoPadding`（`enc:v1:`）加密落盘，支持透明旧配置迁移与 JVM 单测安全回退。
   - 子进程（[`tunnel/proc_unix.go`](daemon/internal/tunnel/proc_unix.go)）使用独立 `Setpgid: true` 进程组并在终止时整组回收；[`MiloDaemonSupervisor.swift`](desktop/Sources/MiloCore/Runtime/MiloDaemonSupervisor.swift) 启动子进程后立即关闭父进程文件描述符。

---

## 三、实时同步与性能预算（SLAs）

| 指标 | 上线硬指标 / 预算 | 实现保障机制 |
|---|---|---|
| **`milod` 冷启动 HTTP/WS 就绪** | **< 150 ms** | [`engine.go`](daemon/internal/orchestrator/engine.go) `Engine.Start` 异步并发启动 `go e.RefreshSubscriptions(sctx)`，不阻塞监听端口绑定 |
| **增量跳号与崩溃恢复** | **0 僵死 `"进行中"` 状态；0 丢失终止帧** | `store.go` 清理崩溃状态即推进 `disk.Rev++`；`DeltasSince(0 / 超前 rev / 溢出)` 返回 `(nil, false)` 触发 `sync.snapshot`；`http.go` 下行 512 槽满即断连补偿 |
| **WS 控制指令有序性** | 严格 FIFO | Daemon 单连接串行 `rpcCh`/`rpcLoop`；Android 单线程 `rpcWriteExecutor` 序列化加密计数序号 |
| **流式刷新与持久化节流** | **24ms** UI 合并帧 + **900ms** 持久化节流 | Android 与 macOS 统一对 `thinkingChunk -> messageChunk -> botBubbleChunk` 做 24ms 因果合帧，避免逐 Token 深拷贝全库状态树 |
| **Markdown 长文渲染** | **前缀块命中** + **预编译正则** | macOS `MarkdownBlockCache`（128 槽）+ 静态编译高亮规则；Android `ChatMarkdownRenderer`（128 槽 LRU + 双换行安全前缀分词缓存） |

---

## 四、静态视觉与体验红线

1. **macOS SwiftUI 三大自动化门禁**（[`MiloTests.swift`](desktop/Tests/MiloTests/MiloTests.swift)）：
   - `testTypographyNoTinyTextGate`：拦截正文字号低于舒适下限的组件。
   - `testNoRawPlainButtonStyleGate`：禁止破坏热区与反馈的裸 `.buttonStyle(.plain)`。
   - `testMobileIconParityAndNoSFSymbolLeakGate`：禁止出现未经映射的系统 SF Symbols 图标文本泄漏。
2. **Android 可访问性与帧稳定性规范**：
   - 核心工具栏、抽屉、Sheet 关闭及发送/语音/滚动图标均须具备中文 `contentDescription` 与 `>= 44dp–48dp` 可点击热区。
   - 夜间模式必须配备 [`res/values-night/themes.xml`](app/src/main/res/values-night/themes.xml)（`#212121`）杜绝启动白屏闪烁。
   - IME 过渡仅在状态真正变化时触发布局与遮罩重绘，语音识别/TTS 与 Choreographer 动画随 `onDetachedFromWindow` 全量释放。
