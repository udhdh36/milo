// Exact Dual-Theme Design Tokens verbatim from Milo Android AppTheme.kt & DESIGN_SYSTEM.md

export interface MiloPalette {
  isDark: boolean;
  bgPrimary: string;
  bgChat: string;
  bgSurface: string;
  bgElevated: string;
  bgDrawer: string;
  composerBg: string;
  voiceCircleBg: string;
  textPrimary: string;
  textSecondary: string;
  textMuted: string;
  border: string;
  borderStrong: string;
  accent: string;
  onAccent: string;
  userChatBubble: string;
  userChatBubbleText: string;
  codeBg: string;
  codeText: string;
  dockBg: string;
  dockBorder: string;
  dockActivePill: string;
  miniShelfBg: string;
  heroCardBg: string;
  danger: string;
  warning: string;
  emerald: string;
  museBlue: string;
}

export const PORCELAIN: MiloPalette = {
  isDark: false,
  bgPrimary: "#F5F5F7",
  bgChat: "#FFFFFF",
  bgSurface: "#FFFFFF",
  bgElevated: "#F2F2F6",
  bgDrawer: "#F9F9FB",
  composerBg: "#FFFFFF",
  voiceCircleBg: "#141519",
  textPrimary: "#0D0D0F",
  textSecondary: "#525662",
  textMuted: "#8E93A2",
  border: "rgba(0, 0, 0, 0.08)",
  borderStrong: "rgba(0, 0, 0, 0.14)",
  accent: "#181920",
  onAccent: "#F9FAFB",
  userChatBubble: "#16171D",
  userChatBubbleText: "#F9FAFB",
  codeBg: "#141418",
  codeText: "#E6EAF0",
  dockBg: "rgba(255, 255, 255, 0.94)",
  dockBorder: "rgba(0, 0, 0, 0.09)",
  dockActivePill: "#EFEFF4",
  miniShelfBg: "#16171D",
  heroCardBg: "#141418",
  danger: "#FF3B30",
  warning: "#D97706",
  emerald: "#10B981",
  museBlue: "#2B7FFF",
};

export const OBSIDIAN: MiloPalette = {
  isDark: true,
  bgPrimary: "#0B0B0E",
  bgChat: "#0D0D10",
  bgSurface: "#16161A",
  bgElevated: "#212128",
  bgDrawer: "#111116",
  composerBg: "#1B1C24",
  voiceCircleBg: "#121318",
  textPrimary: "#F4F4F7",
  textSecondary: "#A2A7B5",
  textMuted: "#6B707F",
  border: "rgba(255, 255, 255, 0.09)",
  borderStrong: "rgba(255, 255, 255, 0.16)",
  accent: "#E4E7EF",
  onAccent: "#0D0D0F",
  userChatBubble: "#282A36",
  userChatBubbleText: "#F4F4F7",
  codeBg: "#121216",
  codeText: "#D9E1EB",
  dockBg: "rgba(24, 24, 30, 0.94)",
  dockBorder: "rgba(255, 255, 255, 0.12)",
  dockActivePill: "#272730",
  miniShelfBg: "#090A0D",
  heroCardBg: "#1A1A21",
  danger: "#FF453A",
  warning: "#F59E0B",
  emerald: "#34D399",
  museBlue: "#3B82F6",
};

export const FONT_SANS =
  '-apple-system, BlinkMacSystemFont, "SF Pro Display", "PingFang SC", "Helvetica Neue", sans-serif';
export const FONT_MONO =
  '"SF Mono", ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace';

// Real Milo Mini-Programs from AppStore.kt:3390
export const REAL_MINI_PROGRAMS = [
  { id: "mp_prompt", name: "提示词工坊", tag: "创作", icon: "SPARKLE", color: "#4338CA" },
  { id: "mp_token", name: "Token估算", tag: "效率", icon: "ZAP", color: "#1F6F58" },
  { id: "mp_translate", name: "翻译润色", tag: "语言", icon: "EDIT", color: "#2B6CB0" },
  { id: "mp_json", name: "JSON 整理", tag: "工具", icon: "PANEL", color: "#0F766E" },
  { id: "mp_regex", name: "正则助手", tag: "研发", icon: "SEARCH", color: "#334155" },
  { id: "mp_api", name: "接口速测", tag: "研发", icon: "PLUGIN", color: "#BE185D" },
  { id: "mp_sketch", name: "灵感白板", tag: "灵感", icon: "DRAWING", color: "#6D28D9" },
  { id: "mp_todo", name: "待办卡片", tag: "协作", icon: "CHECK", color: "#B45309" },
] as const;

// Real Milo Plugins from AppStore.kt:3404
export const REAL_PLUGINS = [
  { id: "pl_mcp_gh", name: "GitHub 连接器", desc: "读取仓库 Issues、PR 与文件目录", tag: "代码", defaultOn: true, color: "#1F6F58" },
  { id: "pl_figma", name: "Figma 解析", desc: "同步设计稿样式与间距规范", tag: "设计", defaultOn: true, color: "#BE185D" },
  { id: "pl_rag", name: "本地知识库", desc: "快速检索个人笔记与项目文档", tag: "记忆", defaultOn: true, color: "#0F766E" },
  { id: "pl_mcp", name: "MCP 服务器", desc: "接入自定义 MCP 工具与数据源", tag: "连接", defaultOn: false, color: "#4338CA" },
  { id: "pl_notion", name: "Notion 同步", desc: "双向关联团队文档与会议纪要", tag: "文档", defaultOn: false, color: "#6D28D9" },
  { id: "pl_code_exec", name: "代码执行", desc: "允许 AI 在沙盒中运行代码片段", tag: "能力", defaultOn: true, color: "#334155" },
] as const;
