# Milo 全栈视觉、动效与交互设计系统规范（Design System v2.0）

> 定位：以 **Porcelain（瓷白）/ Obsidian（曜黑）Quiet Luxury** 为核心美学基调，全栈四端（macOS SwiftUI、Linux GTK4、Android Native + C++20、Go Daemon）共享**同一套视觉色彩令牌、同一套圆角与层级体系、同一套动效物理曲线、同一套排版字号标尺、以及极致克制的极简文案规范**——零蓝偏灰阶、零多余装饰文字、零橡皮筋弹跳、零竞品壳层。

---

## 一、核心色彩体系（Pure Neutral `R=G=B` + 统一语义令牌）

全栈真源：macOS [`MiloTheme.swift`](desktop/Sources/MiloCore/Theme/MiloTheme.swift)、Linux [`theme.rs`](desktop-linux/src/theme.rs)、Android [`AppTheme.kt`](app/src/main/java/com/nexusai/app/core/AppTheme.kt) 及 [`themes.xml`](app/src/main/res/values/themes.xml) / [`values-night/themes.xml`](app/src/main/res/values-night/themes.xml)。

**硬性红线**：
- 严禁在中性表面、遮罩、滚动条、分割线、代码头或输入框中引入任何蓝灰/Tailwind Slate 色值（如 `#1E1F26`、`#23242D`、`#F4F4F5`、`#9CA3AF`、`#D4D4D8`、`#0F172A`）。所有中性灰阶必须满足 `R = G = B`。
- 严禁各端私自硬编码五花八门的成功绿（`#10B981`/`#22C55E`/`#16A34A`/`#34D399`/`#4ADE80`）或品牌蓝（`#2B7FFF`/`#6366F1`）；一切语义状态色均须取自统一 `Palette` 令牌。

| 语义 Token | Porcelain Light（全栈三端完全一致） | Obsidian Dark（全栈三端完全一致） | 适用层级 |
|---|---|---|---|
| `bgPrimary` | `#F4F4F4` | `#181818` | 分组列表底色、设置/面板次级基底 |
| `bgChat` | `#F9F9F9` | `#212121` | 主对话、Bot、面板统一主画布 |
| `bgRail` / `bgSidebar` / `bgDrawer` | `#F3F3F3` | `#171717` | 桌面左侧导轨与侧栏 / 移动抽屉底色 |
| `bgSurface` | `#FFFFFF` | `#282828` | 卡片、Sheet、悬浮弹层底面 |
| `bgElevated` | `#EFEFEF` | `#2F2F2F` | 输入框内槽、标签、次级按钮底面 |
| `bgHover` | `rgba(13, 13, 13, 0.045)` | `rgba(255, 255, 255, 0.06)` | 悬浮态柔和衬底 |
| `bgActive` / `bgPressed` | `rgba(13, 13, 13, 0.075)` | `rgba(255, 255, 255, 0.10)` | 选中态与按压反馈衬底 |
| `composerBg` | `#FFFFFF` | `#303030` | 悬浮 Morph 输入框表面 |
| `botBubbleIn` | `#F3F3F3` | `#2A2A2A` | Bot 收到消息与输入态气泡（无描边无阴影） |
| `userChatBubble` | `#171717`（随主题色切换） | `#2F2F2F`（随主题色切换） | 用户发送气泡 |
| `segmentedTrack` / `segmentedActive` | `#EDEDED` / `#FFFFFF` | `#282828` / `#3A3A3A` | 分段控制器轨道与高亮滑块（深色下高亮态必高于轨道亮度） |
| `textPrimary` | `#0D0D0D` | `#ECECEC` | 正文与标题 |
| `textSecondary` | `#5D5D5D` | `#B4B4B4` | 副信息、思考过程、标签 |
| `textMuted` | `#868686` | `#8E8E8E` | 占位符、辅助元信息、时间戳 |
| `border` / `borderStrong` | `black 6%` / `black 11%` | `white 8%` / `white 14%` | 发丝描边与焦点强调描边 |
| `accent` / `accentSoft` / `onAccent` | `#0D0D0D` / `11%` / `#FFFFFF` | `#ECECEC` / `16%` / `#0D0D0D` | 主强调色（自定义色统一经亮度阈值 `0.42` 与可读性约束） |
| `success` / `successSoft` | `#0F8A68` / `11%` | `#19C396` / `16%` | 在线状态、通过校验、Diff 新增行 |
| `warning` / `warningSoft` | `#D97706` / `11%` | `#F59E0B` / `16%` | 待审批、中度告警、额度提醒（<= 45%） |
| `caution` | `#EA580C` | `#FB923C` | 完全访问高权限警示标识 |
| `danger` / `dangerSoft` / `onDanger` | `#E53935` / `11%` / `#FFFFFF` | `#FF5147` / `16%` / `#FFFFFF` | 失败步骤、危险删除、额度告警（<= 20%） |
| `codeBg` / `codeText` | `#171717` / `#ECECEC` | `#171717` / `#ECECEC` | 代码块双主题常驻高对比深底 |
| `heroBg` / `miniShelfBg` | `#171717` / `#1A1A1A` | `#171717` / `#141414` | 额度 Hero 卡片与下拉暗层抽屉 |

### 1.1 主题色预设真源（macOS / Linux / Android 100% 同步）

| 枚举 | 中文 / English | Light 气泡色 | Dark 气泡色 | Light Accent | Dark Accent |
|---|---|---|---|---|---|
| `OBSIDIAN` | 曜石黑 / Obsidian | `#171717` | `#2F2F2F` | `#0D0D0D` | `#ECECEC` |
| `OCEAN_BLUE` | 深海蓝 / Ocean Blue | `#1A56DB` | `#2563EB` | `#1A56DB` | `#5B9BFF` |
| `EMERALD` | 松石绿 / Emerald | `#0F8A68` | `#109872` | `#0F8A68` | `#19C396` |
| `TWILIGHT_PURPLE` | 暮光紫 / Twilight | `#5B46E5` | `#6350EC` | `#5B46E5` | `#8B7CFF` |
| `WARM_AMBER` | 琥珀橙 / Amber | `#B45309` | `#C25E0E` | `#B45309` | `#F59E0B` |
| `CRIMSON_ROSE` | 绯红 / Crimson | `#BE123C` | `#CA1B46` | `#BE123C` | `#FB4D70` |
| `MIST_SLATE` | 雾岩灰 / Mist Slate | `#E8E8E8` | `#3A3A3A` | `#5D5D5D` | `#A3A3A3` |
| `CUSTOM` | 自定义 / Custom | 用户十六进制 | 用户十六进制 | 自动对比度限幅 (`lum <= 0.40`) | 自动对比度限幅 (`lum >= 0.22`) |

---

## 二、圆角与阴影体系（`MiloRadius` & `MiloElevation`）

1. **桌面端圆角（macOS `MiloRadius` + Linux GTK4 CSS — 5 级）**：
   - `xs = 6`（行内代码微标、紧凑分段内丸）
   - `sm = 8`（输入框、Chip、图标按钮、步骤行、引用块）
   - `md = 10`（侧栏条目、菜单项、常规按钮、分段轨道、代码块、额度条）
   - `lg = 14`（卡片、弹层 Popover、Toast、审批卡）
   - `xl = 18`（对话/Bot 气泡、悬浮 Composer、Hero 卡片）
   - `pill = 999`（胶囊、开关、圆形按钮）
   - macOS 严禁使用 `style: .continuous`（Tahoe 描边渲染安全门禁），全部显式使用 `style: .circular`。
2. **移动端圆角（Android `MiloRadius` — 6 级）**：
   - `xs = 6dp`（徽标、复选框）
   - `sm = 10dp`（输入框、Chip、分段滑块、小图块）
   - `md = 14dp`（次级卡片、代码块、分段轨道）
   - `lg = 18dp`（气泡、分组卡片、功能卡片、锚点弹层）
   - `dialog = 24dp` / `sheet = 26dp`（居中模态框 / 底部抽屉顶圆角）
   - `pill = 999dp`（全圆胶囊、开关）
   - 移动端顶部悬浮玻璃按钮统一规格：**`40×40dp`、`r = 20dp`、`elevation = 6dp`**，内边距 `(14dp, 8dp, 14dp, 6dp)`。
3. **双主题阴影对比**：
   - **Porcelain Light**：极轻柔环境影（透明度 `0.05–0.08`），严禁在浅色画布上出现 `0.22–0.35` 脏黑硬投影。
   - **Obsidian Dark**：克制深层影（透明度 `0.28–0.38`）配合发丝边框界定层级。

---

## 三、全栈统一动效规范（`MiloMotion` — Calm, Crisp, Critically Damped）

**核心原则**：所有界面运动如精密机械表般顺滑、克制、零橡皮筋弹跳（严禁在 Toast、弹窗、切主机提示、弹层中使用 `OvershootInterpolator`）；一切动画均须尊重系统减少动态效果设置（`accessibilityReduceMotion` / `areAnimatorsEnabled()`）。

| 动效令牌 | 适用场景 | macOS (SwiftUI) | Linux (GTK4 / CSS) | Android (Kotlin / C++20) |
|---|---|---|---|---|
| `press` / `micro` | 按钮按压微缩 (`0.97`)、悬停染色、图标切换 | `.easeOut(duration: 0.08)` / `0.12` | `120ms cubic-bezier(0.22, 1, 0.36, 1)` + `:active` | `80ms` 按下 / `140ms` 回弹，`EASE_OUT`，`scale 0.96f` |
| `quick` | 折叠箭头旋转、搜索栏、Chip 显隐、弹层/Toast 退场 | `.easeOut(duration: 0.16)` | `160ms cubic-bezier(0.22, 1, 0.36, 1)` | `160ms` `PathInterpolator(0.22f, 1f, 0.36f, 1f)` |
| `standard` | 舞台淡切、过程追踪折叠、Composer 工具条、Toast 入场、额度条变化 | `.easeOut(duration: 0.18)` | `180ms cubic-bezier(0.22, 1, 0.36, 1)` / `Revealer(180)` | `180ms` `PathInterpolator(0.22f, 1f, 0.36f, 1f)` |
| `snappySpring` | 开关拨钮、分段滑块、Popover、Dialog（底栏 / 导轨激活态直接 0ms 瞬切、零拖影） | `.spring(response: 0.24, dampingFraction: 0.88)` | `200ms cubic-bezier(0.22, 1, 0.36, 1)` | `stiffness = 500f, damping = 0.88f`（统一 `0..1000` 空间消除 5% 跳帧） |
| `panelSpring` | 侧栏、右侧检查器、Bottom Sheet、面板功能预览 | `.spring(response: 0.28, dampingFraction: 0.92)` | `Revealer(220ms)` / `Stack(200ms)` | `stiffness = 460f, damping = 0.94f`（抽屉）/ `0.98f`（页面栈） |
| `ambientBreath` | 运行中呼吸点、流式状态柔光 | `1.2s` 半周期 `.easeInOut.repeatForever`（单时钟同步） | `@keyframes milo-breathe 2.4s ease-in-out infinite` | `2400ms` 余弦呼吸周期 |
| `greetingEnter` | 诗意空状态语录淡入上浮 | `.easeOut(duration: 0.24)` + `6pt` 上移 | `240ms` 淡入 | `240ms` `EASE_OUT` 淡入 + `6dp` 上浮 |
| `reactionPop` | 仅限表情回应贴纸弹出 | `.spring(response: 0.24, dampingFraction: 0.72)` | `200ms` ease-out | `200ms` `OvershootInterpolator(1.4f)` |

**关键工程红线**：
- 虚拟化滚动列表行内严禁挂重型 SwiftUI 隐式 `.animation`，保障 120Hz 滚动 P50 `< 1.0ms`。
- Android `ChoreographerSpringAnimator` 涉及归一化进度（分段滑块、开关）须缩放至 `×1000f` 空间求解，杜绝 C++ 引擎 `0.05` 收敛阈值导致的末段跳变；底栏（Android / iOS）与桌面导轨（macOS / Linux）主导航图标采用 0ms 直接切换，禁止滑行拉伸激活丸、按压缩放抖动与残留涟漪拖影。
- 所有开关在移动端统一收敛为单组件 `MiloSwitchView`，所有轻提示统一经 `MiloToast` 展示，禁止裸调系统 `Toast.makeText`。

---

## 四、统一排版标尺（Typography & Readability）

### 4.1 桌面端统一字号（macOS & Linux 1:1 严格一致）
- **最小字号硬地板**：全量可见 UI 与标签 `>= 13.0pt/px`（macOS `testTypographyNoTinyTextGate` + Linux 静态 CSS 门禁双锁）。
- **核心标尺**：`xs = 13.0` · `sm = 13.5` · `base = 14.5` · `lg = 17.0` · `xl = 22.0` · `hero = 26.0` · `mono = 13.5`。
- **对话正文字号（`ChatFontScale`）**：`紧凑 = 14.5` · `标准 = 15.5` · `大号 = 17.5`（macOS 与 Linux 完全同步）。
- **行高与等宽数字**：Linux Markdown 正文通过 Pango `AttrFloat::new_line_height(1.48)` 补齐呼吸感（禁用 GTK4 不支持的 CSS `line-height`），表格单元同步响应 `ChatFontScale`；所有百分比、计时、Token 数、时间戳全端启用等宽数字（`.monospacedDigit()` / `tnum`）。

### 4.2 移动端统一字号（Android `MiloTypography`）
- **最小字号硬地板**：全面消除 `9sp / 9.5sp / 10sp / 10.5sp` 极小字，徽标下限 `11sp`，辅助元信息 `12sp`，胶囊与次级控件 `13sp`，列表行 `14sp`，页眉与 Sheet 标题统一 `17sp`。
- **对话与 Bot 正文统一**：Markdown 段落与 Bot 单段回复均统一为 **`16.0sp × scaleFactor`**（消除单段 `15.2sp` → 多段 `16.0sp` 的流式字号跳变），设置预览同步采用 `16.0sp × scaleFactor`：
  - **H1** `21.5sp` Bold · **H2** `19.2sp` Bold · **H3** `17.2sp` Semibold · **H4–H6** `16.2sp` Semibold · **正文/列表** `16.0sp` Regular（`6.2–6.6dp` 额外行距 + `+0.006em` 字距）· **代码** `12.5–13sp` 等宽。

---

## 五、极致克制文案与术语统一规范（"不要多余的文字"）

1. **四端统一核心术语**：
   - **执行权限（与 `REVIEW_FIXES.md` 及 Daemon 100% 匹配）**：`只读`（Read-Only）· `需审批`（Ask Approval）· `自动编辑`（Auto Edit — 提示：`仅读改文件，不执行命令`）· `完全访问`（Full Access）。
   - **外观模式**：`跟随系统` / `浅色` / `深色`（不暴露内部令牌名 `瓷白/曜黑`，不堆砌状态机说明长句）。
   - **字号档位**：`紧凑` / `标准` / `大号`（不暴露 `14.5pt` 小数，不混用 `偏大`）。
   - **运行中发送**：`加入队列`（Queue） / `实时引导`（Steer）。
   - **导航与设置入口**：统一使用 `对话`、`项目`、`定时任务`、`面板`、`提供商与用量`；Daemon 报错引导统一指向 `设置 -> 提供商与用量`。
2. **极简文案准则（最高审美红线）**：
   - **砍掉一切冗余解释句**：控件标题自解释时不加副标题（如切换语言即时生效、外观跟随系统机制、自动初始化 Git、点击/长按操作说明书）。
   - **砍掉工程自嗨与技术泄露**：关于页不写技术栈宣传语（如"零 WebView 开销"、"C++20 弹簧引擎"、"Rust + GTK4"），配对卡不堆砌加密协议缩写（保留 `REVIEW_FIXES.md` 规定的 10 分钟有效期与安全边界），输入占位符绝不出现开发者本机路径或特定发行版硬编码。
   - **杜绝同屏双入口与重复标题**：同一画面不重复渲染相同的按钮或标题（如顶部与输入框同时出现 `变更 N`/`子代理 N`、小程序底部叠加第二枚通用发送按钮、Bot 资料页重复多个换头像入口、设置内容区重复左侧栏分类标题）。

---

## 六、响应式布局与可访问性基线（Layout & A11y）

| 规范项 | macOS / Linux Desktop | Android Mobile |
|---|---|---|
| **窗口与响应式断点** | 最低 `860×600`，窄屏 `<1040px` 侧栏平滑收缩至 `224px`、右侧检查器至 `300–310px`（子视图不得用硬编码 `width_request` 锁死父级断点）；所有顶栏严格统一 `50px` 高度 | Edge-to-Edge 全屏避让；所有交互图标与辅助按钮触控热区 `>= 44dp`（小图标通过 padding 或 `TouchDelegate` 扩展）；全量图标配中文 `contentDescription` |
| **图标与头像体系** | 59+ 自绘线性矢量图标（零 SF Symbols 泄漏）+ 50 套 Grokbot 几何头像矩阵 | 与桌面 1:1 同源 SVG 路径与 50 套几何头像 |
| **手势与滚动安全** | 禁用原生裸 `.plain` 按钮样式；120Hz 虚拟化滚动零卡顿 | `TiboDragController` 严格区分 `ACTION_UP`/`ACTION_CANCEL`；所有 `EditText` 关闭 `isAutoHandwritingEnabled = false`；AI 流式输出中尊重用户上滑阅读不强拉回底部 |
