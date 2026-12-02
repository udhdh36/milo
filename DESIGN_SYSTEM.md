# Milo 全栈视觉与交互设计系统规范（Design System v1.0）

> 定位：保持 Milo 原生 **Porcelain（瓷白）/ Obsidian（曜黑）Quiet Luxury** 极简商务审美、定制 SVG 线性图标系统、50 套 Grokbot 几何头像矩阵与悬浮变形输入框（Floating Morph Composer），在**零借鉴竞品品牌壳层与零新增功能**的前提下统一双端视觉、排版与可访问性标准。

---

## 一、核心色彩体系（Dual Theme Palette）

双端主调真源：macOS [`MiloTheme.swift`](desktop/Sources/MiloCore/Theme/MiloTheme.swift#L39-L95) 与 Android [`AppTheme.kt`](app/src/main/java/com/nexusai/app/core/AppTheme.kt#L38-L98)、[`themes.xml`](app/src/main/res/values/themes.xml) / [`values-night/themes.xml`](app/src/main/res/values-night/themes.xml)。

| 语义 Token | Porcelain Light（macOS / Android） | Obsidian Dark（macOS / Android） | 适用层级 |
|---|---|---|---|
| `bgPrimary` | `#F5F5F7` | `#0B0B0E` | 全局视图底色、Panel/设置基底 |
| `bgChat` | `#FFFFFF` / `#FAFAFC` | `#0E0E11` / `#0B0B0E` | 主对话阅读背景（最高对比） |
| `bgSurface` | `#FFFFFF` | `#1C1C22` / `#16161A` | 卡片、Sheet、悬浮胶囊底色 |
| `bgElevated` | `#F1F2F6` / `#F2F2F6` | `#202028` / `#212128` | 二级输入控件、Tag、按钮底面 |
| `bgRail` / `bgDrawer` | `#F6F6F8` / `#F9F9FB` | `#17171C` / `#111116` | macOS Activity Rail / Android 抽屉 |
| `composerBg` | `#FFFFFF` | `#1B1C24` | 悬浮 Morph 输入框表面 |
| `voiceCircleBg` | `#141519` | `#121318` | 移动端语音波形主圆形按钮底色（搭配白色波形图标） |
| `userChatBubble` | `#16171D`（随「主题颜色」切换） | `#282A36`（随「主题颜色」切换） | 用户发送气泡底色（默认曜石黑，与模型回复清晰区分） |
| `textPrimary` | `#111216` / `#0F0F12` | `#F4F4F7` | 正文与核心标题 |
| `textSecondary` | `#525665` / `#5E626F` | `#A6ABB8` / `#9FA4B2` | 副标题、思考过程、标签文本 |
| `textMuted` | `#858A99` / `#9398A6` | `#848998` / `#6B707F` | 占位符、辅助元信息、时间戳 |
| `accent` | `#181920`（随「主题颜色」同步切换） | `#E4E7EF`（随「主题颜色」同步切换） | 未读红/点提示、推理流式指示、下划线链接、发送按钮、开关与高亮 |
| `onAccent` | `#F9FAFB`（自动反差） | `#0D0D0F`（自动反差） | 主题强调色填充底面上的高对比前景色 |
| `danger` / `warning` | `#E53935` (`#FF3B30`) / `#D97706` | `#FF5147` (`#FF453A`) / `#F59E0B` | 报错步骤、危险删除与警告提示 |
| `codeBg` / `codeText` | `#141418` / `#E6EAF0` | `#111216` (`#121216`) / `#D9E1EB` | 代码块深色衬底（双主题常驻高对比） |
| `heroCardBg` / `miniShelfBg` | `#181820` (`#141418`) / `#16171D` | `#181820` (`#141418`) / `#16171D` | Panel Obsidian 额度卡与插件抽屉 |
| **冷启动窗背景** | Android `#F7F8FA` | Android `#0F1014`（`values-night`） | 消除夜间冷启动首帧闪白 |

---

## 二、排版与字体层级（Typography & Readability）

### 2.1 macOS 桌面端强制排版基线
- 由自动化静态门禁 `testTypographyNoTinyTextGate`（[`MiloTests.swift`](desktop/Tests/MiloTests/MiloTests.swift)）强制守护：**全量可见文本与对话控件字号遵循可阅读下限（正文 >= 13pt）**。
- 设置弹窗移除开发期备注字样，统一使用清晰的功能命名（如 `"对话字号"`）。
- 项目卡片标题（[`ProjectsAndTasksViews.swift`](desktop/Sources/MiloCore/Views/Chat/ProjectsAndTasksViews.swift)）统一采用 `.lineLimit(1).truncationMode(.tail)` 单行对齐，确保多列网格卡片高度与按钮基线齐平。

### 2.2 Android 移动端 Markdown 排版层级（[`ChatMarkdownRenderer.kt`](app/src/main/java/com/nexusai/app/ui/chat/ChatMarkdownRenderer.kt)）
- 基准缩放倍率为 `AppStore.chatFontScale.scaleFactor`，统一配合 `applyReadableBodyStyle()`（优化字偶微距 `+0.006em`）提升长文阅读呼吸感：
  - **H1**：`21.5sp` Bold
  - **H2**：`19.2sp` Bold
  - **H3**：`17.2sp` Semibold（严格高于正文 `16.0sp`）
  - **H4–H6**：`16.2sp` Semibold
  - **正文 Paragraph**：`16.0sp` Regular + `6.6dp` 额外行距（匹配高舒适度阅读节奏）
  - **列表项 ListItem**：`16.0sp` Regular + `6.2dp` 行距与收敛中性圆点，加粗文本使用 `fontBold`
  - **行内代码 / 代码块**：等宽字体、`12.5sp`–`13sp`、`codeBg`/`codeText` 反色徽标
  - **行内链接**：支持 `https://`、`http://` 与 `file:///`，`file://` 经 `FileProvider` 安全预览或自动复制路径 toast 提示（绝不抛出 `FileUriExposedException`）。

---

## 三、组件设计、图标与交互原语

1. **全自绘矢量图标系统（零 SF Symbols 泄漏）**
   - 双端共享一致的线条资产体系：macOS [`MiloIconData.swift`](desktop/Sources/MiloCore/Theme/MiloIconData.swift) + [`MiloIcons.swift`](desktop/Sources/MiloCore/Theme/MiloIcons.swift) 与 Android [`AppIconDrawable`](app/src/main/java/com/nexusai/app/core/)，并由 `testMobileIconParityAndNoSFSymbolLeakGate` 自动化门禁锁死。
2. **50 套 Grokbot 几何头像矩阵**
   - 由 [`BotAvatarView.swift`](desktop/Sources/MiloCore/Views/Components/BotAvatarView.swift)（以及移动端对应几何绘制器）实现全部 50 套形态与深浅瓷质感边界描边，由 `testAll50BotAvatarZooGeometriesAndDarkPorcelainRendering` 全量验图守护。
3. **Floating Morph Composer & 液态玻璃（Liquid Glass）**
   - 移动端输入框通过单时钟 `WindowInsetsAnimationCompat` 同步随键盘展开变形；底部垫高 `restListBottomPad()`（根会话 `152dp`、子工作区 `88dp` + `lastNavBottom` + `trackClearancePx`）保证最末消息不被胶囊遮挡。
   - 桌面与移动端的模型档位标签统一格式为 **`"思考 · 高"`**（中点分隔符），展开的过程追踪头部只在折叠态显示右端元信息，展开后步骤行首不重复打印两次 `"exit 0"`。
   - **Android 14+/15 输入优化**：所有 `EditText`（会话/Bot/面板工作室/弹窗）统一关闭 `isAutoHandwritingEnabled = false`，杜绝指触聚焦时意外弹出系统手写笔浮条遮挡选项窗。

---

## 四、响应式布局与可访问性规范（Layout & A11y）

| 规范项 | macOS Desktop | Android Mobile |
|---|---|---|
| **窗口 / 视口边界** | `MiloRootView` 最低 `860x600`，适配 `980x660` 紧凑分屏不裁边；`SettingsModalView` `minWidth: 720, ideal: 840, maxWidth: 880`，侧边栏宽 `200px`，内容内距 `20px` | 全屏边到边（Edge-to-Edge），`BotSheets.showSpringSheet` 结合初始及动态 `WindowInsetsCompat.Type.navigationBars().bottom` 预留系统导航栏避让；`PanelTabView` 小程序横滑条开启 `clipToPadding = false` |
| **触控与指针响应** | 禁用原生无边框 `.plain`（通过 `testNoRawPlainButtonStyleGate`）；右键菜单与 `@FocusState` 作用域严密隔离在视图 `body` 内 | 主对话、Bot 对话、侧滑抽屉、Panel 工具栏与弹层关闭按钮扩展至 `44dp–48dp` 触控热区，全量交互图标补全中文 `contentDescription` |
| **文案本地化一致性** | 设置、任务目标、动作菜单全部中文规范化，去除冗余双按钮 | 抽屉新建会话按钮 `"New"` 与空状态提示统一为 **`"新对话"`** / **`"点击下方「新对话」开始"`** |
| **拖放取消与手势安全** | 侧栏/工作区手势拖拽分离完成态与取消态 | `TiboDragController` 严格区分 `ACTION_UP` 与 `ACTION_CANCEL`（取消时重置 `currentSlot = -1` 弹回不误固定）；`BotChatDetailView` 旁聊胶囊按 `side.id` 动态定址；AI 生成中若用户已上滑查阅历史则锁定滚动位置不强拉回底部 |
