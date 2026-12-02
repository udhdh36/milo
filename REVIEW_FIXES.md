# 审查修复说明（2026-12-01）

这份文件记录了 2026-12-01 外部审查后做的修改。**下面列出的行为都是故意设计的，不是 bug，请不要改回去。** 如果确实要改，先说明理由并保留对应测试。

已部署：电脑端 Milo.app（含 milod）和手机 APK（`Milo-v2.35.1.apk`）都已更新到这一版。

---

## 一、配对与连接安全

| 故意的行为 | 原因 | 位置 | 测试 |
|---|---|---|---|
| WebSocket / HTTP 拒绝任何带 `Origin` 头的请求；本机连接也必须带 `~/.milo/local_auth_token` | 否则用户在 Mac 上打开的任何网页都能连 `ws://127.0.0.1:8787` 并调用 `terminal.exec` | `ws/ws.go` `Upgrade`、`server/http.go` `isAuthorizedLoopbackRequest` | `server/audit_fixes_test.go` |
| 配对限流**只按 TCP 来源地址计数**；只有来源是本机（cloudflared 隧道）时才信任 `CF-Connecting-IP` / `X-Forwarded-For` | 这两个头可被伪造，之前每换一个值就能多猜 20 次（已实测绕过） | `server/http.go` `clientRateLimitKey` | `server/review_fixes_test.go` |
| 全局配对失败上限：所有来源合计每分钟 60 次失败后暂停配对 | 防止分布式/换 IP 暴力刷配对请求与弹窗洪水。代价：被人恶意刷错请求时，正常配对最多被挡 1 分钟 | `pairAttemptBlocked` / `notePairFailure` | 同上 |
| **已彻底移除 8 位配对码与 `/v1/pair/code`**，改用三种无配对码连接路径：<br>1. **扫码 / 复制链接**：256 位 HMAC 签名的 `offerToken`，**10 分钟过期**，**刷新二维码或撤销设备时立即作废**；<br>2. **SSH 隧道自动认证**：手机经 SSH 登录后在内存读取一次 `~/.milo/local_auth_token`，经本地转发隧道自动换取可独立撤销的 `deviceToken`（不落盘、不打日志）；<br>3. **直连 IP / Tailscale / 附近发现**：默认允许远端免点电脑「允许」直接配对签发 `deviceToken`（仍受限流保护，且冲突公钥自动分配新 `deviceId`、绝不覆盖已批准设备的槽位与 token）；当用户手动开启「新设备需本机确认」时，未带 `offerToken` 的请求一律固定落入 `PENDING`（最多 8 条待审批）并隔离已批准设备，必须在电脑上点「允许」 | 2026-12-01 用户明确要求（方案 C）：远程连接时电脑不在身边，默认不能强制跑回电脑点「允许」；同时保留可选项「新设备需本机确认」与槽位隔离、限流和 E2EE 加密边界 | `store/store.go` `OfferTTL`、`RotateOffer`、`RevokePairedDevice`、`RegisterOrRequestDeviceAutoApproved`、`RegisterUnauthenticatedApprovalRequest`；`server/http.go` `handlePairExchange` | `store/review_fixes_test.go`、`server/security_four_model_test.go` |
| 守护进程**不信任中继服务器**；中继房间仅按 `serverId` 索引，中继连接只能靠已批准的设备公钥，或在 E2EE 加密通道内完成 `pair.exchange` | 中继服务器无权签发授权，只能透传密文 | `relay/hub.go`、`server/http.go` 中继 peer 授权处 | `server/relay_test.go`、`production_e2e_test.go` |
| 通过中继接入时遵循全局「新设备需本机确认」（`RequireDeviceApproval`）开关：默认关闭时可直接完成 E2EE `pair.exchange` 签发 `deviceToken`；开启后未批准设备需在电脑端点击「允许」 | 与直连策略一致，满足远端电脑不在身边时的远程重连需求；需要强隔离时可随时开启「新设备需本机确认」 | `server/http.go` `executeRelayPeerRPC` | `server/relay_test.go` |
| **新安装默认关闭「新设备需本机确认」**（`RequireDeviceApproval = false`），用户可在电脑端高级设置中随时开启 | 2026-12-01 用户明确要求（方案 C）：远程直连与中继默认免电脑点击确认 | `store/store.go` `loadOrSeed` | `TestFreshInstallAllowsDirectPairingAndOptInApprovalEnforcesPending` |

> 测试里 `setupTestServer` 显式调用了 `SetRequireDeviceApproval(false)`，因为大多数测试走的是开放配对路径；测审批的用例自己打开。

## 二、权限模式（AI 能做什么）

| 模式 | 现在的行为 |
|---|---|
| 完全访问 `FULL_ACCESS` | 全部允许 |
| 自动编辑 `AUTO_EDIT` | **只允许读和改文件，不执行终端命令**（之前会自动执行任何命令）。Antigravity 备用路径不再加 `--dangerously-skip-permissions`，靠 agy 自己的 `accept-edits` 模式；API 模型的内置工具不提供 `run_shell` |
| 需审批 `APPROVAL` | 读操作直接放行；**改文件/执行命令会在回复下方弹出审批卡片（允许/拒绝），AI 暂停等待**。10 分钟无人处理、点了停止、或守护进程重启，都按拒绝处理 |
| 只读 / 计划模式 | 只允许读 |

- 被拦截的操作会显示为「已拦截：…」步骤；如果 AI 因此没有回复文字，会自动生成说明（哪些操作没执行、该切换到哪个模式），不再显示误导性的"未找到可用的本地 CLI 或 API 通道"。
- 审批卡片复用了 `ChatMessage.approvalCard`（和 Bot 的审批卡同一结构）。新 RPC：`chat.resolveApproval {cardId, approve}`。
- 审批弹窗目前支持 **Antigravity（ACP 主路径）和 API 模型的内置工具**。Claude / Codex / Gemini CLI 在"需审批"下仍按各自 CLI 的规则。
- 位置：`providers/drivers.go` `decideAgyToolPermission`、`providers/http_drivers.go` `builtInToolPolicy` / `runBuiltInToolGated`、`orchestrator/engine.go` `requestChatApproval` / `ResolveChatApproval`；电脑端 `ChatWorkspaceView.swift` `ChatApprovalButtons`（通过 `NotificationCenter` 的 `.miloResolveChatApproval` 通知 `AppStore`）；手机端 `SessionTabView.kt` 审批卡片按钮 + `AppStore.resolveChatApproval`。
- 测试：`providers/review_fixes_test.go`、`orchestrator/chat_approval_test.go`。已对真实 Antigravity 实测：允许→执行；拒绝→不执行；自动编辑→不执行命令。

## 三、数据与同步

| 故意的行为 | 原因 | 位置 |
|---|---|---|
| 重放清洗（`SanitizeSessionReplayDuplicates`）**只在有结构性证据时才删内容**：思考内容以上一轮完整思考开头（≥40 字），或重复出现**全局唯一**的工具 ID | 之前把 `agy_plan`、`call_N`、`item_N`、`agy_step_N` 这类**每次运行都重新编号**的 ID 当作重放证据，会误删正常回答和步骤，并在每次启动时写回磁盘 | `store/store.go` `isRunLocalStepUID`、`sanitizeReplayCore`；测试 `store/review_fixes_test.go` |
| `session.upsert`：客户端发来的 `messageSeq` **比服务端旧**时，只接受设置类修改，**保留服务端的消息**；接受客户端的消息修改时服务端会递增 `messageSeq` | 防止某台设备拿着旧副本把别的设备刚发的消息、或刚删掉的消息覆盖/恢复回来 | `server/http.go` `session.upsert`；测试 `TestSessionUpsertRejectsStaleMessageCopy` |
| 重启后遗留的 `PENDING` 审批卡片自动改成 `REJECTED` | 重启后没有对话在等待，卡片无法再处理 | `store/store.go` 启动清理 |
| 手机端遇到版本号断档时，重新同步请求被节流也不会丢弃，而是稍后补发 | 之前节流期间的断档会被永久跳过 | `MiloRemoteClient.kt` `requestSnapshotResync` |

## 四、其它

- 手机端聊天里创建定时任务改用 `schedule.upsert`（守护进程没有 `schedule.create`，之前任务永远不会在 Mac 上执行）。`AppStore.kt`
- 电脑端：含图片附件或 Markdown 图片的消息行滚动时保持实时显示，不再截图（截图时缩略图可能还没加载完，会一直显示占位图）。`ChatWorkspaceView.swift`
- 手机端：附件上传连接失败时也会关闭文件流。`MiloRemoteClient.kt`
- 删除了 staticcheck 报告的未使用函数。

## 打包与签名（给以后的会话）

- 电脑端：`./desktop/scripts/bundle_app.sh`，然后退出并重新打开 `desktop/build/Milo.app`。
- 手机端：发布签名密钥存放在仓库外的安全目录（例如 `~/.milo-keys/nexusai-release.p12`，别名 `nexusai`），通过环境变量 `MILO_KEYSTORE_PATH` / `MILO_KEYSTORE_PASSWORD` / `MILO_KEY_ALIAS` / `MILO_KEY_PASSWORD` 传入，再运行 `./gradlew :app:assembleRelease`，用 `adb install -r` 覆盖安装（保留手机数据）。**不要用调试密钥签名**，否则无法覆盖安装。
- 密码不要写进代码或文档。
