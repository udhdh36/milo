#!/usr/bin/env python3
"""Bootstraps a rich, 100% isolated fictional creative-studio demo environment for
Milo Mobile v2.35.7 Full-Feature Flagship Promo (60s, 3:4, 60fps):
- Host 1: Studio Pro (macOS, :18887) — full showcase workspace
- Host 2: Lab Linux (Linux, :18888) — clean second host for live Multi-Host Switch demo
- Local Demo SSE (:19888) — crisp live streaming replies
Never touches real ~/.milo or port :8787!
"""

import base64
import io
import json
import subprocess
import time
import urllib.request
from pathlib import Path

SERIAL = "emulator-5554"
REPO_ROOT = Path(__file__).resolve().parents[2]
MILOD_BIN = REPO_ROOT / "daemon" / "bin" / "milod"
SSE_SCRIPT = Path(__file__).resolve().parent / "apple_demo_sse.py"
DATA_H1 = Path("/tmp/milo-full-demo-h1")
DATA_H2 = Path("/tmp/milo-full-demo-h2")
PORT_H1 = 18887
PORT_H2 = 18888
SSE_PORT = 19888


def adb(*args, check=True):
    return subprocess.run(["adb", "-s", SERIAL, *args], capture_output=True, text=True, check=check)


def kill_demo_procs():
    subprocess.run(["pkill", "-f", "/tmp/milo-full-demo-"], check=False)
    subprocess.run(["pkill", "-f", "/tmp/milo-apple-demo-"], check=False)
    subprocess.run(["pkill", "-f", "apple_demo_sse.py"], check=False)
    time.sleep(0.4)


def setup_clean_status_bar():
    adb("shell", "settings", "put", "global", "sysui_demo_allowed", "1")
    adb("shell", "settings", "put", "system", "show_touches", "0")
    adb("shell", "settings", "put", "system", "pointer_location", "0")
    adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "enter")
    adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "clock", "-e", "hhmm", "0941")
    adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "network",
        "-e", "wifi", "show", "-e", "level", "4", "-e", "fully", "true", "-e", "mobile", "hide")
    adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "battery",
        "-e", "level", "100", "-e", "plugged", "false")
    adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "notifications",
        "-e", "visible", "false")


def make_browser_preview_b64() -> str:
    """Reads the crisp pre-rendered Google Account Sign-In mobile page JPEG (780x1520) for
    the Live Browser Takeover Card & full-screen LiveBrowserTakeoverSheet.
    """
    asset = Path(__file__).resolve().parent / "assets" / "google_signin_mobile.jpg"
    return base64.b64encode(asset.read_bytes()).decode("ascii")


def seed_host(data_dir: Path, port: int, host_label: str, is_primary: bool):
    subprocess.run(["rm", "-rf", str(data_dir)], check=True)
    data_dir.mkdir(parents=True, exist_ok=True)

    # ZERO DeepSeek! Use Claude (Anthropic SSE -> Claude Opus 5.5) + local ChatGPT & Antigravity CLIs
    secrets = {
        "Claude": {
            "apiKey": "sk-ant-milo-demo",
            "baseUrl": f"http://127.0.0.1:{SSE_PORT}",
            "defaultModel": "Claude Opus 5.5",
            "enabled": True,
        }
    }
    (data_dir / "provider_secrets.json").write_text(json.dumps(secrets, indent=2), "utf-8")

    # Initial short boot to generate cryptographic host_identity & base workspace_state
    p = subprocess.Popen(
        [str(MILOD_BIN), "-addr", f"127.0.0.1:{port}", "-data", str(data_dir)],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    time.sleep(2.0)
    p.terminate()
    try:
        p.wait(timeout=4)
    except subprocess.TimeoutExpired:
        p.kill()

    state_path = data_dir / "workspace_state.json"
    st = json.loads(state_path.read_text("utf-8"))
    srv_id = st["serverId"]
    now_ms = int(time.time() * 1000)

    if not is_primary:
        # Clean second host (Lab Linux)
        st["projects"] = [
            {
                "id": "proj_lab_render",
                "name": "云端声场渲染节点",
                "branch": "release",
                "subtitle": "Linux GPU · 离线空间音频引擎",
                "accentColor": "#0D9488",
                "isPinned": True,
                "workspacePath": "~/Lab/spatial-render",
                "diffFiles": [],
            }
        ]
        st["sessions"] = [
            {
                "id": "sess_lab_1",
                "title": "声场卷积核 GPU 基准测试",
                "groupLabel": "今天",
                "modelName": "Gemini 4 Neon",
                "updatedAt": "刚刚",
                "updatedAtMs": now_ms,
                "providerName": "Antigravity",
                "reasoningEffort": "HIGH",
                "permission": "AUTO_EDIT",
                "fastMode": False,
                "planMode": False,
                "multiAgentMode": False,
                "compactedTokensSaved": 0,
                "isPinned": False,
                "isArchived": False,
                "isLocked": False,
                "isRunning": False,
                "hasUnreadCompletion": False,
                "subagentStatus": "COMPLETED",
                "diffAdded": 0,
                "diffRemoved": 0,
                "draftText": "",
                "stagedAttachments": None,
                "hasCustomTitle": True,
                "messageSeq": 0,
                "messages": [],
            }
        ]
        payload = json.dumps(st, ensure_ascii=False, indent=2)
        state_path.write_text(payload, "utf-8")
        (data_dir / "workspace_state.json.bak").write_text(payload, "utf-8")
        return

    # Copy studio visual attachment into daemon uploads/ for real Rich Media Native Preview!
    uploads_dir = data_dir / "uploads"
    uploads_dir.mkdir(parents=True, exist_ok=True)
    studio_src = Path(__file__).resolve().parent / "assets" / "aura_studio_photo.jpg"
    studio_dst = uploads_dir / "aura_studio_photo.jpg"
    studio_dst.write_bytes(studio_src.read_bytes())
    studio_bytes = studio_dst.stat().st_size

    # -------------------------------------------------------------------------
    # PRIMARY HOST (Studio Pro) — Complete Fictional Creative-Studio Showcase
    # -------------------------------------------------------------------------
    st["projects"] = [
        {
            "id": "proj_aurora",
            "name": "极光视觉系统",
            "branch": "main",
            "subtitle": "动态材质 · 60fps 弹簧动效组件库",
            "accentColor": "#4F46E5",
            "isPinned": True,
            "workspacePath": "~/Studio/aurora-ui",
            "diffFiles": [
                {"uid": "df1", "path": "motion/SpringCurve.kt", "status": "modified", "additions": 18, "deletions": 5, "turnScope": "current", "hunk": ""},
                {"uid": "df2", "path": "glass/FrostedBackdrop.kt", "status": "modified", "additions": 6, "deletions": 3, "turnScope": "current", "hunk": ""},
            ],
        },
        {
            "id": "proj_kyoto",
            "name": "京都影像企划",
            "branch": "autumn",
            "subtitle": "建筑光影路线 · 胶片调色预设",
            "accentColor": "#0D9488",
            "isPinned": False,
            "workspacePath": "~/Studio/kyoto-film",
            "diffFiles": [],
        },
    ]

    st["sessions"] = [
        # 1. Kyoto Chat with Tool Timeline + 2 Subagent Child Sessions attached! (Antigravity Gemini 4 Neon)
        {
            "id": "sess_kyoto",
            "title": "京都秋日极简旅拍",
            "groupLabel": "今天",
            "modelName": "Gemini 4 Neon",
            "updatedAt": "刚刚",
            "updatedAtMs": now_ms,
            "providerName": "Antigravity",
            "reasoningEffort": "HIGH",
            "permission": "AUTO_EDIT",
            "fastMode": False,
            "planMode": False,
            "multiAgentMode": True,
            "compactedTokensSaved": 0,
            "isPinned": True,
            "isArchived": False,
            "isLocked": False,
            "isRunning": False,
            "hasUnreadCompletion": False,
            "subagentStatus": "COMPLETED",
            "diffAdded": 0,
            "diffRemoved": 0,
            "draftText": "",
            "stagedAttachments": None,
            "hasCustomTitle": True,
            "messageSeq": 2,
            "messages": [
                {
                    "id": "msg_kyoto_u1",
                    "isUser": True,
                    "text": "规划 3 天京都极简建筑与手冲咖啡路线",
                    "timestamp": "09:40",
                    "attachments": [],
                },
                {
                    "id": "msg_kyoto_a1",
                    "isUser": False,
                    "text": (
                        "### 京都三日 · 光影与咖啡\n\n"
                        "**Day 1 · 东山晨光**\n"
                        "- 南禅寺水路阁 — 07:30 晨雾光影\n"
                        "- `% Arabica` 东山首店 — 浅烘拿铁\n\n"
                        "**Day 2 · 鸭川几何**\n"
                        "- 陶板名画之庭 — 安藤忠雄清水混凝土\n"
                        "- `Weekenders Coffee` — 庭院手冲\n\n"
                        "**Day 3 · 岚山静谧**\n"
                        "- 福田美术馆 — 廊桥倒影取景\n"
                        "- 桂川日落延时 — 黄金 20 分钟"
                    ),
                    "timestamp": "09:40",
                    "providerName": "Antigravity",
                    "modelName": "Gemini 4 Neon",
                    "effortLabel": "高",
                    "thinkingText": "按最佳自然光线时段串联东山、鸭川与岚山三段动线，避开人流高峰并兼顾独立咖啡馆营业时间。",
                    "processSteps": [
                        {
                            "uid": "step_1",
                            "title": "检索京都极简建筑地标",
                            "command": "search_places kyoto",
                            "durationLabel": "0.4s",
                            "outputLog": "已匹配 6 处极简建筑：南禅寺水路阁、陶板名画之庭、福田美术馆",
                            "isWarning": False,
                            "status": "completed",
                            "toolKind": "web",
                            "toolName": "web_search",
                            "target": "京都极简建筑与光线",
                            "durationMs": 420,
                        },
                        {
                            "uid": "step_2",
                            "title": "筛选独立手冲咖啡馆",
                            "command": "filter_cafes pour-over",
                            "durationLabel": "0.5s",
                            "outputLog": "已精选 3 家清晨营业的独立烘焙手冲馆",
                            "isWarning": False,
                            "status": "completed",
                            "toolKind": "search",
                            "toolName": "search_places",
                            "target": "东山 · 鸭川 · 岚山烘焙馆",
                            "durationMs": 510,
                        },
                        {
                            "uid": "step_3",
                            "title": "编排三日步行与光线动线",
                            "command": "plan_itinerary days=3",
                            "durationLabel": "0.3s",
                            "outputLog": "三日步行与光线节奏时间轴已生成",
                            "isWarning": False,
                            "status": "completed",
                            "toolKind": "plan",
                            "toolName": "todo_write",
                            "target": "3 天光影行程轴",
                            "durationMs": 310,
                        },
                    ],
                    "attachments": [],
                },
            ],
        },
        # Subagent Child 1 for sess_kyoto (drives ComposerSubagentsTrackView!)
        {
            "id": "sess_sub_arch",
            "title": "建筑光线与机位调研",
            "parentSessionId": "sess_kyoto",
            "groupLabel": "今天",
            "modelName": "Claude Opus 5.5",
            "updatedAt": "刚刚",
            "updatedAtMs": now_ms - 10000,
            "providerName": "Claude",
            "reasoningEffort": "MEDIUM",
            "permission": "READ_ONLY",
            "subagentStatus": "COMPLETED",
            "subagentRoleBadge": "建筑调研",
            "durationLabel": "1.4s",
            "hasCustomTitle": True,
            "messageSeq": 1,
            "messages": [
                {"id": "sub_a1", "isUser": False, "text": "已整理 6 处京都极简建筑晨光机位与避坑时段。", "timestamp": "09:40", "attachments": []}
            ],
        },
        # Subagent Child 2 for sess_kyoto
        {
            "id": "sess_sub_cafe",
            "title": "独立手冲馆营业核验",
            "parentSessionId": "sess_kyoto",
            "groupLabel": "今天",
            "modelName": "GPT-6.2-Sol",
            "updatedAt": "刚刚",
            "updatedAtMs": now_ms - 8000,
            "providerName": "ChatGPT",
            "reasoningEffort": "LOW",
            "permission": "READ_ONLY",
            "subagentStatus": "COMPLETED",
            "subagentRoleBadge": "咖啡探店",
            "durationLabel": "1.1s",
            "hasCustomTitle": True,
            "messageSeq": 1,
            "messages": [
                {"id": "sub_c1", "isUser": False, "text": "已核对 3 家独立烘焙馆晨间营业时间与招牌豆单。", "timestamp": "09:40", "attachments": []}
            ],
        },
        # 2. Approval Card + Code RunDiffCard Showcase Session! (Claude Opus 5.5)
        {
            "id": "sess_approval",
            "title": "极光组件库弹簧优化",
            "projectId": "proj_aurora",
            "groupLabel": "今天",
            "modelName": "Claude Opus 5.5",
            "updatedAt": "5 分钟前",
            "updatedAtMs": now_ms - 300000,
            "providerName": "Claude",
            "reasoningEffort": "HIGH",
            "permission": "ASK_APPROVAL",
            "fastMode": False,
            "planMode": False,
            "multiAgentMode": False,
            "compactedTokensSaved": 0,
            "isPinned": True,
            "isArchived": False,
            "isLocked": False,
            "isRunning": False,
            "hasUnreadCompletion": False,
            "subagentStatus": "COMPLETED",
            "diffAdded": 24,
            "diffRemoved": 8,
            "draftText": "",
            "stagedAttachments": None,
            "hasCustomTitle": True,
            "messageSeq": 2,
            "messages": [
                {
                    "id": "msg_app_u1",
                    "isUser": True,
                    "text": "调优抽屉阻尼参数，并执行一次 60fps 动效验证",
                    "timestamp": "09:35",
                    "attachments": [],
                },
                {
                    "id": "msg_app_a1",
                    "isUser": False,
                    "text": "已更新弹簧阻尼与高斯模糊着色器，请确认是否运行真机帧率回归验证：",
                    "timestamp": "09:35",
                    "providerName": "Claude",
                    "modelName": "Claude Opus 5.5",
                    "effortLabel": "高",
                    "runDiffCard": {
                        "summary": "已修改 2 个动效模块（+24 / -8）",
                        "files": [
                            {
                                "uid": "rd1",
                                "path": "motion/SpringCurve.kt",
                                "additions": 18,
                                "deletions": 5,
                                "diffSnippet": "- stiffness = 240f, damping = 0.78f\n+ stiffness = 380f, damping = 0.92f\n+ mass = 0.85f",
                            },
                            {
                                "uid": "rd2",
                                "path": "glass/FrostedBackdrop.kt",
                                "additions": 6,
                                "deletions": 3,
                                "diffSnippet": "- blurRadiusDp = 16f\n+ blurRadiusDp = 24f\n+ vibrancyLift = 0.14f",
                            },
                        ],
                    },
                    "approvalCard": {
                        "id": "appr_demo_1",
                        "title": "允许运行动效回归脚本？",
                        "hostName": host_label,
                        "commandPreview": "aurora-cli verify --fps=60 --suite=drawer-spring",
                        "riskLabel": "终端执行 · 已确认",
                        "decision": "APPROVED",
                    },
                    "attachments": [],
                },
            ],
        },
        # 3. Clean Kotlin Spring Code Card Session
        {
            "id": "sess_motion",
            "title": "极光音乐 App 弹簧动效",
            "projectId": "proj_aurora",
            "groupLabel": "今天",
            "modelName": "Claude Sonnet 4.6",
            "updatedAt": "12 分钟前",
            "updatedAtMs": now_ms - 720000,
            "providerName": "Claude",
            "reasoningEffort": "HIGH",
            "permission": "AUTO_EDIT",
            "hasCustomTitle": True,
            "messageSeq": 2,
            "messages": [
                {"id": "msg_mot_u1", "isUser": True, "text": "写一组零过冲的 60fps 阻尼弹簧参数", "timestamp": "09:28", "attachments": []},
                {
                    "id": "msg_mot_a1",
                    "isUser": False,
                    "text": (
                        "采用近似临界阻尼曲线，起手利落、落位如丝：\n\n"
                        "```kotlin\n"
                        "val drawerSpring = SpringConfig(\n"
                        "    stiffness = 380f,\n"
                        "    dampingRatio = 0.92f,\n"
                        "    mass = 0.85f\n"
                        ")\n"
                        "```"
                    ),
                    "timestamp": "09:28",
                    "providerName": "Claude",
                    "modelName": "Claude Sonnet 4.6",
                    "effortLabel": "高",
                    "attachments": [],
                },
            ],
        },
        # 3b. Clean non-pinned regular chats so the Frosted Drawer '聊天' list is rich & balanced!
        {
            "id": "sess_launch_note",
            "title": "秋季发布会视觉提案",
            "groupLabel": "昨天",
            "modelName": "GPT-6.2-Sol",
            "updatedAt": "昨天",
            "updatedAtMs": now_ms - 86400000,
            "providerName": "ChatGPT",
            "reasoningEffort": "MEDIUM",
            "permission": "READ_ONLY",
            "hasCustomTitle": True,
            "messageSeq": 2,
            "messages": [
                {
                    "id": "m_ln0",
                    "isUser": True,
                    "text": "附上 Aura One 瓷白棚拍样张，帮我评审光影与材质层次",
                    "timestamp": "昨天",
                    "attachments": [
                        {
                            "id": "att_aura_studio_1",
                            "kind": "IMAGE",
                            "name": "Aura_One_Keynote_Visual.jpg",
                            "uriString": "/v1/attachments/aura_studio_photo.jpg",
                            "remotePath": "/v1/attachments/aura_studio_photo.jpg",
                            "mimeType": "image/jpeg",
                            "sizeBytes": studio_bytes,
                        }
                    ],
                },
                {
                    "id": "m_ln1",
                    "isUser": False,
                    "text": "以极简瓷白与曜黑双色为主视觉，斜切窗光与暖琥珀灯环层次非常克制，可直接作为发布会主视觉定稿。",
                    "timestamp": "昨天",
                    "providerName": "ChatGPT",
                    "modelName": "GPT-6.2-Sol",
                    "effortLabel": "中",
                    "attachments": [],
                },
            ],
        },
        {
            "id": "sess_coffee_note",
            "title": "浅烘手冲风味图谱",
            "groupLabel": "昨天",
            "modelName": "Gemini 4 Neon",
            "updatedAt": "昨天",
            "updatedAtMs": now_ms - 95000000,
            "providerName": "Antigravity",
            "reasoningEffort": "MEDIUM",
            "permission": "READ_ONLY",
            "hasCustomTitle": True,
            "messageSeq": 1,
            "messages": [
                {"id": "m_cf1", "isUser": False, "text": "水洗瑰夏 91°C 三段注水，白桃与柑橘尾韵最清亮。", "timestamp": "昨天", "attachments": []}
            ],
        },
        # 4. Empty Home Chat with crisp pre-filled draftText for ModelSelectorSheet + Live Streaming clip!
        {
            "id": "sess_blank",
            "title": "新对话",
            "groupLabel": "今天",
            "modelName": "Claude Opus 5.5",
            "updatedAt": "刚刚",
            "updatedAtMs": now_ms + 2000,
            "providerName": "Claude",
            "reasoningEffort": "HIGH",
            "permission": "AUTO_EDIT",
            "fastMode": False,
            "planMode": False,
            "multiAgentMode": False,
            "draftText": "规划 3 天京都极简建筑与手冲咖啡路线",
            "hasCustomTitle": False,
            "messageSeq": 0,
            "messages": [],
        },
    ]

    # -------------------------------------------------------------------------
    # Fictional Bot Team + SOUL.md + MEMORY.md + Proactive Pulse!
    # -------------------------------------------------------------------------
    bot_profiles = {
        "bot_chief": {
            "name": "总控官",
            "roleTag": "统筹与多助手调度",
            "category": "星标",
            "avatarStyle": "WISE_OWL",
            "avatarColor": "#171922",
            "statusText": f"{host_label} · 在线",
            "skills": ["目标拆解", "并行调度", "节奏把控"],
            "soulPrompt": "你是工作室总控官，风格冷静克制。擅长将复杂创意目标拆解给视觉总监、产品策划与灵感向导并行推进。",
            "memoryMarkdown": "# 长期记忆\n\n- 偏好纯中性瓷白 / 曜黑极简视觉语言\n- 汇报控制在 3 条要点以内，直击结论\n- 秋季重点项目：极简桌面音响 Aura One",
            "autoUpdateMemory": True,
            "memoryUpdatedAt": "刚刚更新",
            "proactiveMode": "SMART",
            "proactiveDailyLimit": 3,
            "cronLabel": "每天 08:30 · 灵感早报",
        },
        "bot_arch": {
            "name": "视觉总监",
            "roleTag": "极简视觉与动效",
            "category": "设计",
            "avatarStyle": "KITSUNE_FOX",
            "avatarColor": "#E11D48",
            "statusText": f"{host_label} · 在线",
            "skills": ["空间构图", "弹簧曲线", "材质光影"],
            "soulPrompt": "你是视觉总监，专注于呼吸感留白、微距材质反光与 120Hz 物理动效打磨。",
            "memoryMarkdown": "# 长期记忆\n\n- 禁用脏灰与蓝偏底色，坚持 R=G=B 纯中性灰\n- 标题字数收敛至 2–5 字",
            "autoUpdateMemory": True,
            "memoryUpdatedAt": "今天 09:20",
            "proactiveMode": "IMPORTANT_ONLY",
        },
        "bot_git": {
            "name": "产品策划",
            "roleTag": "交互与体验打磨",
            "category": "设计",
            "avatarStyle": "SNOW_LEOPARD",
            "avatarColor": "#4F46E5",
            "statusText": f"{host_label} · 在线",
            "skills": ["体验原型", "手势节奏", "文案收敛"],
            "soulPrompt": "你是产品策划，追求直觉化手势、极简信息密度与零多余步骤。",
            "memoryMarkdown": "# 长期记忆\n\n- 单手可达热区优先，关键操作一滑一拉直达",
            "autoUpdateMemory": True,
            "memoryUpdatedAt": "今天 09:10",
            "proactiveMode": "OFF",
        },
        "bot_fullstack": {
            "name": "灵感向导",
            "roleTag": "建筑旅拍与咖啡",
            "category": "生活",
            "avatarStyle": "RED_PANDA",
            "avatarColor": "#0D9488",
            "statusText": f"{host_label} · 在线",
            "skills": ["城市漫游", "精品手冲", "建筑摄影"],
            "soulPrompt": "你是灵感向导，擅长策划全球极简建筑巡礼与精品手冲咖啡路线。",
            "memoryMarkdown": "# 长期记忆\n\n- 偏爱浅烘水洗瑰夏与清水混凝土空间",
            "autoUpdateMemory": True,
            "memoryUpdatedAt": "昨天",
            "proactiveMode": "OFF",
        },
    }
    for b in st.get("bots", []):
        b["providerName"] = "Antigravity"
        b["model"] = "Gemini 4 Neon"
        b["fallbackModel"] = "Claude Opus 5.5"
        b["effort"] = "HIGH"
        b["permission"] = "AUTO_EDIT"
        if b["id"] in bot_profiles:
            b.update(bot_profiles[b["id"]])

    browser_poster_b64 = make_browser_preview_b64()

    # Single-Bot Conversation for 视觉总监 — WITH Side Chats & Google Sign-In Live Browser Takeover Card!
    arch_msgs = [
        {
            "id": "bm_a1",
            "isFromUser": True,
            "text": "帮我登录云端设计素材库，导出 Aura One 最新配色规范",
            "timestamp": "09:20",
            "deliveryStatus": "DELIVERED",
            "processSteps": [],
            "isProcessExpanded": False,
            "attachments": [],
            "createdAtMs": now_ms - 660000,
        },
        {
            "id": "bm_a2",
            "isFromUser": False,
            "speakerBotId": "bot_arch",
            "text": "访问云端素材库需要验证 Google 账号登录，点击下方卡片可直接在手机上安全接管浏览器完成登录：",
            "timestamp": "09:22",
            "deliveryStatus": "DELIVERED",
            "processSteps": [],
            "isProcessExpanded": False,
            "takeoverCard": {
                "id": "tk_google_signin",
                "title": "需要登录 Google 账号",
                "hostName": host_label,
                "detail": "检测到登录拦截 · 手机端安全接管，完成后一键交回助手",
                "isResolved": False,
                "kind": "BROWSER",
                "sessionId": "b_demo_google_auth",
                "pageUrl": "http://127.0.0.1:19888/signin",
                "pageTitle": "登录 - Google 账号",
                "viewportMode": "MOBILE",
                "viewportWidth": 390,
                "viewportHeight": 760,
                "previewBase64": browser_poster_b64,
            },
            "attachments": [],
            "createdAtMs": now_ms - 600000,
        },
    ]

    arch_side_chats = [
        {
            "id": "side_palette",
            "title": "配色灵感",
            "draftText": "",
            "soulPrompt": "",
            "hasUnread": False,
            "messages": [
                {"id": "sc_p1", "isFromUser": True, "text": "瓷白机身配哪两种微弱点缀色最克制？", "timestamp": "09:12", "deliveryStatus": "DELIVERED", "processSteps": [], "isProcessExpanded": False, "attachments": [], "createdAtMs": now_ms - 900000},
                {"id": "sc_p2", "isFromUser": False, "speakerBotId": "bot_arch", "text": "推荐 **冷钛银** 与 **微琥珀呼吸灯**，熄屏保持纯粹静物感。", "timestamp": "09:12", "deliveryStatus": "DELIVERED", "processSteps": [], "isProcessExpanded": False, "attachments": [], "createdAtMs": now_ms - 890000},
            ],
        },
        {
            "id": "side_macro",
            "title": "微距光影",
            "draftText": "",
            "soulPrompt": "",
            "hasUnread": True,
            "messages": [
                {"id": "sc_m1", "isFromUser": False, "speakerBotId": "bot_arch", "text": "倒角高光建议 118° 柔光扫过，配合 60fps 缓出曲线最显精致。", "timestamp": "09:18", "deliveryStatus": "DELIVERED", "processSteps": [], "isProcessExpanded": False, "attachments": [], "createdAtMs": now_ms - 720000},
            ],
        },
        {
            "id": "side_spring",
            "title": "动效曲线",
            "draftText": "",
            "soulPrompt": "",
            "hasUnread": False,
            "messages": [
                {"id": "sc_s1", "isFromUser": True, "text": "侧栏展开阻尼怎么调最像原生苹果？", "timestamp": "09:19", "deliveryStatus": "DELIVERED", "processSteps": [], "isProcessExpanded": False, "attachments": [], "createdAtMs": now_ms - 690000},
                {"id": "sc_s2", "isFromUser": False, "speakerBotId": "bot_arch", "text": "推荐 `stiffness = 380, damping = 0.92`，起手轻盈、落位零过冲。", "timestamp": "09:19", "deliveryStatus": "DELIVERED", "processSteps": [], "isProcessExpanded": False, "attachments": [], "createdAtMs": now_ms - 680000},
            ],
        },
    ]

    chief_msgs = [
        {
            "id": "bm_c1",
            "isFromUser": True,
            "text": "同步一下 Aura One 秋季首发的今日关键进展",
            "timestamp": "09:15",
            "deliveryStatus": "DELIVERED",
            "processSteps": [],
            "isProcessExpanded": False,
            "attachments": [],
            "createdAtMs": now_ms - 900000,
        },
        {
            "id": "bm_c2",
            "isFromUser": False,
            "speakerBotId": "bot_chief",
            "text": "三路进度全部绿灯：\n\n- **视觉总监**：瓷白 / 曜黑首屏预览已就绪\n- **产品策划**：磁吸旋钮触觉曲线定稿\n- **灵感向导**：京都拍摄机位清单已同步",
            "timestamp": "09:16",
            "deliveryStatus": "DELIVERED",
            "reactions": [{"emoji": "🔥", "actorId": "user", "isFromUser": True, "createdAtMs": now_ms - 820000}],
            "processSteps": [],
            "isProcessExpanded": False,
            "attachments": [],
            "createdAtMs": now_ms - 840000,
        },
    ]

    git_msgs = [
        {"id": "bm_g1", "isFromUser": False, "speakerBotId": "bot_git", "text": "底栏滑块弹性与毛玻璃抽屉的节奏已对齐，手感非常跟手。", "timestamp": "09:30", "deliveryStatus": "DELIVERED", "processSteps": [], "isProcessExpanded": False, "attachments": [], "createdAtMs": now_ms - 360000}
    ]
    dev_msgs = [
        {"id": "bm_f1", "isFromUser": False, "speakerBotId": "bot_fullstack", "text": "南禅寺清晨 7:30 光线最柔，3 家顺路手冲馆已标好。", "timestamp": "昨天", "deliveryStatus": "DELIVERED", "processSteps": [], "isProcessExpanded": False, "attachments": [], "createdAtMs": now_ms - 72000000}
    ]

    conv_seed = {
        "bconv_chief_main": ("总控官", "09:16", chief_msgs, 0, []),
        "bconv_arch_main": ("视觉总监", "09:22", arch_msgs, 1, arch_side_chats),
        "bconv_git_main": ("产品策划", "09:30", git_msgs, 0, []),
        "bconv_dev_main": ("灵感向导", "昨天", dev_msgs, 0, []),
    }
    for c in st.get("botConversations", []):
        if c["id"] in conv_seed:
            title, ltime, msgs, unread, sides = conv_seed[c["id"]]
            c["title"] = title
            c["lastTime"] = ltime
            c["messages"] = msgs
            c["unreadCount"] = unread
            c["sideChats"] = sides

    # Pinned Group Chat with #Topics + ReplyQuote + Emoji Reactions!
    topic1_msgs = [
        {
            "id": "bm_grp_1",
            "isFromUser": True,
            "text": "极简桌面音响 Aura One 秋季首发，给三个最打动人的亮点",
            "timestamp": "09:38",
            "deliveryStatus": "DELIVERED",
            "processSteps": [],
            "isProcessExpanded": False,
            "attachments": [],
            "createdAtMs": now_ms - 180000,
        },
        {
            "id": "bm_grp_2",
            "isFromUser": False,
            "speakerBotId": "bot_arch",
            "text": "阳极氧化铝一体机身搭配 **微距柔和漫反射灯环**，关机时像一件静物雕塑。",
            "timestamp": "09:38",
            "deliveryStatus": "DELIVERED",
            "reactions": [{"emoji": "👀", "actorId": "bot_chief", "isFromUser": False, "createdAtMs": now_ms - 140000}],
            "processSteps": [],
            "isProcessExpanded": False,
            "attachments": [],
            "createdAtMs": now_ms - 150000,
        },
        {
            "id": "bm_grp_3",
            "isFromUser": False,
            "speakerBotId": "bot_git",
            "text": "顶部悬浮旋钮带磁吸阻尼手感，轻触一秒切换专注白噪音与无损空间声场。",
            "timestamp": "09:39",
            "deliveryStatus": "DELIVERED",
            "replyQuote": {"bubbleId": "bm_grp_2", "senderName": "视觉总监", "excerpt": "阳极氧化铝一体机身搭配微距柔和漫反射灯环…"},
            "reactions": [{"emoji": "🔥", "actorId": "user", "isFromUser": True, "createdAtMs": now_ms - 110000}],
            "processSteps": [],
            "isProcessExpanded": False,
            "attachments": [],
            "createdAtMs": now_ms - 120000,
        },
        {
            "id": "bm_grp_4",
            "isFromUser": False,
            "speakerBotId": "bot_chief",
            "text": "定稿！已同步生成 **瓷白 / 曜黑** 双配色主视觉简报。",
            "timestamp": "09:39",
            "deliveryStatus": "DELIVERED",
            "processSteps": [],
            "isProcessExpanded": False,
            "attachments": [],
            "createdAtMs": now_ms - 90000,
        },
    ]
    topic2_msgs = [
        {
            "id": "bm_t2_1",
            "isFromUser": False,
            "speakerBotId": "bot_git",
            "text": "低频单元下潜控制在 42Hz，夜间模式自动开启柔化动态均衡。",
            "timestamp": "09:36",
            "deliveryStatus": "DELIVERED",
            "processSteps": [],
            "isProcessExpanded": False,
            "attachments": [],
            "createdAtMs": now_ms - 240000,
        },
        {
            "id": "bm_t2_2",
            "isFromUser": False,
            "speakerBotId": "bot_chief",
            "text": "声学参数已同步给硬件打样组，明天进行盲听测试。",
            "timestamp": "09:37",
            "deliveryStatus": "DELIVERED",
            "processSteps": [],
            "isProcessExpanded": False,
            "attachments": [],
            "createdAtMs": now_ms - 210000,
        },
    ]

    st["botConversations"].insert(
        0,
        {
            "id": "bconv_group_creative",
            "botId": "bot_chief",
            "title": "新品灵感小组",
            "kind": "GROUP",
            "memberBotIds": ["bot_chief", "bot_arch", "bot_git"],
            "hostId": srv_id,
            "unreadCount": 0,
            "lastTime": "刚刚",
            "isPinned": True,
            "isMuted": False,
            "runState": "IDLE",
            "discussionMode": "PARALLEL",
            "orderSeq": 2000,
            "draftText": "",
            "soulPrompt": "",
            "hasCustomTitle": True,
            "messages": topic1_msgs,
            "topics": [
                {"id": "topic_visual", "title": "主视觉定调", "messages": topic1_msgs, "draftText": "", "hasUnread": False},
                {"id": "topic_audio", "title": "声学体验", "messages": topic2_msgs, "draftText": "", "hasUnread": True},
            ],
        },
    )

    st["scheduledTasks"] = [
        {
            "id": "task_morning",
            "sessionId": "sess_kyoto",
            "title": "晨间设计灵感",
            "prompt": "精选 3 条今日极简交互与建筑摄影灵感。",
            "cadence": "DAILY",
            "timeLabel": "08:30",
            "modelName": "Gemini 4 Neon",
            "isEnabled": True,
            "nextRunLabel": "明天 08:30",
            "lastRunLabel": "今天 08:30 · 已送达",
        },
        {
            "id": "task_weekly",
            "sessionId": "sess_launch_note",
            "title": "创意企划周报",
            "prompt": "汇总本周视觉稿件进度与下周拍摄排期。",
            "cadence": "WEEKDAYS",
            "timeLabel": "09:30",
            "modelName": "Claude Opus 5.5",
            "isEnabled": True,
            "nextRunLabel": "周一 09:30",
            "lastRunLabel": "本周一 · 已完成",
        },
    ]

    st["quota"] = {
        "planName": f"{host_label} · 多引擎直连",
        "remainingPercent": 88,
        "fastRequestsRemaining": 440,
        "fastRequestsTotal": 500,
        "tokenBalanceLabel": "2.4M",
        "drawingCredits": 0,
        "resetCountdown": "6 天后重置",
    }

    payload = json.dumps(st, ensure_ascii=False, indent=2)
    state_path.write_text(payload, "utf-8")
    (data_dir / "workspace_state.json.bak").write_text(payload, "utf-8")


def start_services():
    sse_log = open("/tmp/milo-full-demo-sse.log", "w")
    subprocess.Popen(["python3", str(SSE_SCRIPT)], stdout=sse_log, stderr=sse_log, start_new_session=True)
    for port, d in [(PORT_H1, DATA_H1), (PORT_H2, DATA_H2)]:
        log = open(f"/tmp/milo-full-demo-{port}.log", "w")
        subprocess.Popen(
            [str(MILOD_BIN), "-addr", f"127.0.0.1:{port}", "-data", str(d)],
            stdout=log, stderr=log, start_new_session=True,
        )
    time.sleep(2.4)


def fetch_offer_uri(data_dir: Path, port: int, custom_name: str, custom_os: str) -> str:
    token = (data_dir / "local_auth_token").read_text("utf-8").strip()
    req = urllib.request.Request(
        f"http://127.0.0.1:{port}/v1/pair/offer",
        headers={"Authorization": f"Bearer {token}"},
    )
    with urllib.request.urlopen(req, timeout=5) as resp:
        doc = json.loads(resp.read().decode("utf-8"))
    offer = doc["offer"]
    offer["n"] = custom_name
    offer["os"] = custom_os
    raw = json.dumps(offer, separators=(",", ":")).encode("utf-8")
    b64 = base64.urlsafe_b64encode(raw).decode("ascii").rstrip("=")
    return f"milo://pair#offer={b64}"


def snap(name: str):
    out = Path("/tmp/milo_full_inspect")
    out.mkdir(parents=True, exist_ok=True)
    raw = subprocess.check_output(["adb", "-s", SERIAL, "exec-out", "screencap", "-p"])
    (out / f"{name}.png").write_bytes(raw)
    print(f"snapped {name}", flush=True)


def pair_emulator():
    adb("reverse", f"tcp:{PORT_H1}", f"tcp:{PORT_H1}")
    adb("reverse", f"tcp:{PORT_H2}", f"tcp:{PORT_H2}")
    setup_clean_status_bar()

    adb("shell", "pm", "clear", "com.nexusai.app")
    time.sleep(0.5)
    adb("shell", "pm", "grant", "com.nexusai.app", "android.permission.POST_NOTIFICATIONS", check=False)
    adb("shell", "pm", "grant", "com.nexusai.app", "android.permission.RECORD_AUDIO", check=False)
    adb("shell", "am", "start", "-n", "com.nexusai.app/.MainActivity")
    time.sleep(2.0)

    # Pair Host 2 (Lab Linux) first, then Host 1 (Studio Pro) so Studio Pro stays active!
    uri2 = fetch_offer_uri(DATA_H2, PORT_H2, "Lab Linux", "LINUX")
    uri1 = fetch_offer_uri(DATA_H1, PORT_H1, "Studio Pro", "MACOS")

    adb("shell", "am", "start", "-a", "android.intent.action.VIEW", "-d", f"'{uri2}'", "com.nexusai.app")
    time.sleep(1.8)
    adb("shell", "input", "tap", "730", "1345")
    time.sleep(2.4)

    adb("shell", "am", "start", "-a", "android.intent.action.VIEW", "-d", f"'{uri1}'", "com.nexusai.app")
    time.sleep(1.8)
    adb("shell", "input", "tap", "730", "1345")
    time.sleep(2.8)

    snap("01_paired_home")
    print("FULL DUAL-HOST DEMO WORKSPACE READY ON emulator-5554!", flush=True)


def main():
    import sys
    mode = sys.argv[1] if len(sys.argv) > 1 else "--all"
    if mode == "--seed-only":
        kill_demo_procs()
        seed_host(DATA_H1, PORT_H1, "Studio Pro", is_primary=True)
        seed_host(DATA_H2, PORT_H2, "Lab Linux", is_primary=False)
        print("SEEDED_OK", flush=True)
        return
    if mode == "--pair-only":
        pair_emulator()
        return
    kill_demo_procs()
    seed_host(DATA_H1, PORT_H1, "Studio Pro", is_primary=True)
    seed_host(DATA_H2, PORT_H2, "Lab Linux", is_primary=False)
    start_services()
    pair_emulator()


if __name__ == "__main__":
    main()
