#!/usr/bin/env python3
"""Bootstraps a 100% isolated, fictional creative-studio demo environment for Milo v2.35.7
on emulator-5554 (Studio Pro host on :18887 + local demo SSE on :19888).
Never touches the user's real ~/.milo or port :8787!
"""

import base64
import json
import subprocess
import time
import urllib.request
from pathlib import Path

SERIAL = "emulator-5554"
REPO_ROOT = Path(__file__).resolve().parents[2]
MILOD_BIN = REPO_ROOT / "daemon" / "bin" / "milod"
SSE_SCRIPT = Path(__file__).resolve().parent / "apple_demo_sse.py"
DATA_DIR = Path("/tmp/milo-apple-demo-h1")
HOST_PORT = 18887
SSE_PORT = 19888


def adb(*args, check=True):
    return subprocess.run(["adb", "-s", SERIAL, *args], capture_output=True, text=True, check=check)


def kill_demo_procs():
    subprocess.run(["pkill", "-f", "/tmp/milo-apple-demo-"], check=False)
    subprocess.run(["pkill", "-f", "apple_demo_sse.py"], check=False)
    time.sleep(0.4)


def setup_clean_status_bar():
    # Apple's iconic 9:41 clean status bar, full Wi-Fi, 100% battery, zero notifications!
    adb("shell", "settings", "put", "global", "sysui_demo_allowed", "1")
    adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "enter")
    adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "clock", "-e", "hhmm", "0941")
    adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "network",
        "-e", "wifi", "show", "-e", "level", "4", "-e", "fully", "true", "-e", "mobile", "hide")
    adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "battery",
        "-e", "level", "100", "-e", "plugged", "false")
    adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "notifications",
        "-e", "visible", "false")


def seed_workspace():
    subprocess.run(["rm", "-rf", str(DATA_DIR)], check=True)
    DATA_DIR.mkdir(parents=True, exist_ok=True)

    # Configure local demo SSE endpoint cleanly
    secrets = {
        "DeepSeek": {
            "apiKey": "sk-milo-apple-promo-demo",
            "baseUrl": f"http://127.0.0.1:{SSE_PORT}/v1",
            "defaultModel": "deepseek-reasoner",
            "enabled": True,
        }
    }
    (DATA_DIR / "provider_secrets.json").write_text(json.dumps(secrets, indent=2), "utf-8")

    # Initial short boot to let milod generate host_identity.json & base workspace_state.json
    p = subprocess.Popen(
        [str(MILOD_BIN), "-addr", f"127.0.0.1:{HOST_PORT}", "-data", str(DATA_DIR)],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    time.sleep(2.0)
    p.terminate()
    try:
        p.wait(timeout=4)
    except subprocess.TimeoutExpired:
        p.kill()

    state_path = DATA_DIR / "workspace_state.json"
    st = json.loads(state_path.read_text("utf-8"))
    srv_id = st["serverId"]
    now_ms = int(time.time() * 1000)

    # 1. Clean fictional Projects (zero real personal paths)
    st["projects"] = [
        {
            "id": "proj_aurora",
            "name": "极光视觉系统",
            "branch": "main",
            "subtitle": "动态材质 · 60fps 弹簧组件库",
            "accentColor": "#4F46E5",
            "isPinned": True,
            "workspacePath": "~/Studio/aurora-ui",
            "diffFiles": [],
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

    # 2. Clean fictional Chat Sessions — airy, concise, Apple-marketing-grade readability!
    st["sessions"] = [
        {
            "id": "sess_kyoto",
            "title": "京都秋日极简旅拍",
            "groupLabel": "今天",
            "modelName": "DeepSeek Reasoner",
            "updatedAt": "刚刚",
            "updatedAtMs": now_ms,
            "providerName": "DeepSeek",
            "reasoningEffort": "HIGH",
            "permission": "AUTO_EDIT",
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
                    "providerName": "DeepSeek",
                    "modelName": "DeepSeek Reasoner",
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
        {
            "id": "sess_motion",
            "title": "极光音乐 App 弹簧动效",
            "groupLabel": "今天",
            "modelName": "Claude Sonnet 4.6",
            "updatedAt": "12 分钟前",
            "updatedAtMs": now_ms - 720000,
            "providerName": "Claude",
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
            "messageSeq": 2,
            "messages": [
                {
                    "id": "msg_mot_u1",
                    "isUser": True,
                    "text": "给抽屉转场写一组丝滑的 60fps 阻尼弹簧参数",
                    "timestamp": "09:28",
                    "attachments": [],
                },
                {
                    "id": "msg_mot_a1",
                    "isUser": False,
                    "text": (
                        "推荐临界阻尼略微柔和的曲线，起手干脆、落位零回弹：\n\n"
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
        {
            "id": "sess_launch",
            "title": "秋季发布会视觉提案",
            "groupLabel": "昨天",
            "modelName": "GPT-5.4",
            "updatedAt": "昨天",
            "updatedAtMs": now_ms - 86400000,
            "providerName": "ChatGPT",
            "reasoningEffort": "MEDIUM",
            "permission": "READ_ONLY",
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
        },
        {
            "id": "sess_coffee",
            "title": "浅烘手冲风味图谱",
            "groupLabel": "昨天",
            "modelName": "DeepSeek Reasoner",
            "updatedAt": "昨天",
            "updatedAtMs": now_ms - 95000000,
            "providerName": "DeepSeek",
            "reasoningEffort": "MEDIUM",
            "permission": "READ_ONLY",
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
        },
        {
            "id": "sess_blank",
            "title": "新对话",
            "groupLabel": "今天",
            "modelName": "DeepSeek Reasoner",
            "updatedAt": "刚刚",
            "updatedAtMs": now_ms + 1000,
            "providerName": "DeepSeek",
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
            "hasCustomTitle": False,
            "messageSeq": 0,
            "messages": [],
        },
    ]

    # 3. Clean fictional Bot Team (100% creative studio personas, vivid Grokbot Zoo styles!)
    bot_profiles = {
        "bot_chief": {
            "name": "总控官",
            "roleTag": "统筹与方案拆解",
            "category": "星标",
            "avatarStyle": "WISE_OWL",
            "avatarColor": "#171922",
            "statusText": "Studio Pro · 在线",
            "skills": ["目标拆解", "多助手协作", "节奏把控"],
            "soulPrompt": "你是总控官，擅长极简清晰地统筹任务并分配给团队助手。",
        },
        "bot_arch": {
            "name": "视觉总监",
            "roleTag": "极简视觉与动效",
            "category": "设计",
            "avatarStyle": "KITSUNE_FOX",
            "avatarColor": "#E11D48",
            "statusText": "Studio Pro · 在线",
            "skills": ["空间构图", "弹簧曲线", "双色主题"],
            "soulPrompt": "你是视觉总监，专注于瓷白与曜黑的极简质感、呼吸感留白与微距光影。",
        },
        "bot_git": {
            "name": "产品策划",
            "roleTag": "体验与交互节奏",
            "category": "设计",
            "avatarStyle": "SNOW_LEOPARD",
            "avatarColor": "#4F46E5",
            "statusText": "Studio Pro · 在线",
            "skills": ["交互原型", "用户洞察", "文案精简"],
            "soulPrompt": "你是产品策划，追求极简直观、零废话的交互体验。",
        },
        "bot_fullstack": {
            "name": "灵感向导",
            "roleTag": "旅拍与生活美学",
            "category": "生活",
            "avatarStyle": "RED_PANDA",
            "avatarColor": "#0D9488",
            "statusText": "Studio Pro · 在线",
            "skills": ["城市漫游", "精品咖啡", "建筑摄影"],
            "soulPrompt": "你是灵感向导，擅长发掘全球极简建筑、精品咖啡馆与小众旅拍动线。",
        },
    }
    for b in st.get("bots", []):
        b["providerName"] = "DeepSeek"
        b["model"] = "DeepSeek Reasoner"
        b["fallbackModel"] = "DeepSeek Chat"
        b["effort"] = "HIGH"
        b["permission"] = "AUTO_EDIT"
        if b["id"] in bot_profiles:
            b.update(bot_profiles[b["id"]])

    # Seed crisp, lively fictional conversations inside Bot Tab!
    chief_msgs = [
        {
            "id": "bm_c1",
            "isFromUser": True,
            "text": "帮我把秋季视觉企划拆给团队，今天傍晚前定稿",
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
            "text": "已同步给 **视觉总监** 与 **产品策划**：\n\n- 瓷白 / 曜黑双色主视觉定版\n- 60fps 关键交互微距分镜\n- 极简主标收敛至 4 字以内",
            "timestamp": "09:16",
            "deliveryStatus": "DELIVERED",
            "processSteps": [],
            "isProcessExpanded": False,
            "attachments": [],
            "createdAtMs": now_ms - 840000,
        },
    ]
    arch_msgs = [
        {
            "id": "bm_a1",
            "isFromUser": False,
            "speakerBotId": "bot_arch",
            "text": "主画布改用纯中性瓷白 `#F9F9F9`，留白占比提到 65%，视觉更通透。",
            "timestamp": "09:22",
            "deliveryStatus": "DELIVERED",
            "processSteps": [],
            "isProcessExpanded": False,
            "attachments": [],
            "createdAtMs": now_ms - 600000,
        },
    ]
    git_msgs = [
        {
            "id": "bm_g1",
            "isFromUser": False,
            "speakerBotId": "bot_git",
            "text": "底栏滑块弹性与毛玻璃抽屉的节奏已对齐，手感很跟手。",
            "timestamp": "09:30",
            "deliveryStatus": "DELIVERED",
            "processSteps": [],
            "isProcessExpanded": False,
            "attachments": [],
            "createdAtMs": now_ms - 360000,
        },
    ]
    full_msgs = [
        {
            "id": "bm_f1",
            "isFromUser": False,
            "speakerBotId": "bot_fullstack",
            "text": "南禅寺清晨 7:30 光线最柔，已经帮你标好 3 家顺路手冲馆。",
            "timestamp": "昨天",
            "deliveryStatus": "DELIVERED",
            "processSteps": [],
            "isProcessExpanded": False,
            "attachments": [],
            "createdAtMs": now_ms - 72000000,
        },
    ]

    conv_seed = {
        "bconv_chief_main": ("总控官", "09:16", chief_msgs, 0),
        "bconv_arch_main": ("视觉总监", "09:22", arch_msgs, 1),
        "bconv_git_main": ("产品策划", "09:30", git_msgs, 0),
        "bconv_dev_main": ("灵感向导", "昨天", full_msgs, 0),
    }
    for c in st.get("botConversations", []):
        if c["id"] in conv_seed:
            title, ltime, msgs, unread = conv_seed[c["id"]]
            c["title"] = title
            c["lastTime"] = ltime
            c["messages"] = msgs
            c["unreadCount"] = unread

    # Pinned Group Chat at the very top of Bot tab!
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
            "messages": [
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
                    "processSteps": [],
                    "isProcessExpanded": False,
                    "attachments": [],
                    "createdAtMs": now_ms - 150000,
                },
                {
                    "id": "bm_grp_3",
                    "isFromUser": False,
                    "speakerBotId": "bot_git",
                    "text": "顶部悬浮旋钮支持磁吸阻尼手感，轻触一秒切换专注白噪音与无损空间声场。",
                    "timestamp": "09:39",
                    "deliveryStatus": "DELIVERED",
                    "processSteps": [],
                    "isProcessExpanded": False,
                    "attachments": [],
                    "createdAtMs": now_ms - 120000,
                },
                {
                    "id": "bm_grp_4",
                    "isFromUser": False,
                    "speakerBotId": "bot_chief",
                    "text": "方案定稿！已生成 **瓷白 / 曜黑** 双配色主视觉简报，随时进入打样评审。",
                    "timestamp": "09:39",
                    "deliveryStatus": "DELIVERED",
                    "processSteps": [],
                    "isProcessExpanded": False,
                    "attachments": [],
                    "createdAtMs": now_ms - 90000,
                },
            ],
        },
    )

    # 4. Clean fictional Scheduled Tasks
    st["scheduledTasks"] = [
        {
            "id": "task_morning",
            "title": "晨间设计灵感",
            "prompt": "精选 3 条今日极简交互与建筑摄影灵感。",
            "cadence": "DAILY",
            "timeLabel": "08:30",
            "modelName": "DeepSeek Reasoner",
            "isEnabled": True,
            "nextRunLabel": "明天 08:30",
            "lastRunLabel": "今天 08:30 · 已送达",
        },
        {
            "id": "task_weekly",
            "title": "创意企划周报",
            "prompt": "汇总本周视觉稿件进度与下周拍摄排期。",
            "cadence": "WEEKDAYS",
            "timeLabel": "09:30",
            "modelName": "Claude Sonnet 4.6",
            "isEnabled": True,
            "nextRunLabel": "周一 09:30",
            "lastRunLabel": "本周一 · 已完成",
        },
    ]

    # 5. Clean realistic fake Hero Quota snapshot
    st["quota"] = {
        "planName": "Studio Pro · 多引擎直连",
        "remainingPercent": 88,
        "fastRequestsRemaining": 440,
        "fastRequestsTotal": 500,
        "tokenBalanceLabel": "2.4M",
        "drawingCredits": 120,
        "resetCountdown": "6 天后重置",
    }

    payload = json.dumps(st, ensure_ascii=False, indent=2)
    state_path.write_text(payload, "utf-8")
    (DATA_DIR / "workspace_state.json.bak").write_text(payload, "utf-8")


def start_services():
    sse_log = open("/tmp/milo-apple-demo-sse.log", "w")
    subprocess.Popen(
        ["python3", str(SSE_SCRIPT)],
        stdout=sse_log,
        stderr=sse_log,
        start_new_session=True,
    )
    milod_log = open("/tmp/milo-apple-demo-milod.log", "w")
    subprocess.Popen(
        [str(MILOD_BIN), "-addr", f"127.0.0.1:{HOST_PORT}", "-data", str(DATA_DIR)],
        stdout=milod_log,
        stderr=milod_log,
        start_new_session=True,
    )
    time.sleep(2.2)


def fetch_offer_uri() -> str:
    token = (DATA_DIR / "local_auth_token").read_text("utf-8").strip()
    req = urllib.request.Request(
        f"http://127.0.0.1:{HOST_PORT}/v1/pair/offer",
        headers={"Authorization": f"Bearer {token}"},
    )
    with urllib.request.urlopen(req, timeout=5) as resp:
        doc = json.loads(resp.read().decode("utf-8"))
    offer = doc["offer"]
    offer["n"] = "Studio Pro"
    offer["os"] = "MACOS"
    raw = json.dumps(offer, separators=(",", ":")).encode("utf-8")
    b64 = base64.urlsafe_b64encode(raw).decode("ascii").rstrip("=")
    return f"milo://pair#offer={b64}"


def snap(name: str):
    out = Path("/tmp/milo_v2357_inspect")
    out.mkdir(parents=True, exist_ok=True)
    raw = subprocess.check_output(["adb", "-s", SERIAL, "exec-out", "screencap", "-p"])
    (out / f"{name}.png").write_bytes(raw)
    print(f"Saved screenshot /tmp/milo_v2357_inspect/{name}.png")


def main():
    kill_demo_procs()
    seed_workspace()
    start_services()

    adb("reverse", f"tcp:{HOST_PORT}", f"tcp:{HOST_PORT}")
    setup_clean_status_bar()

    # Fresh clean Milo v2.35.7 app state on emulator
    adb("shell", "pm", "clear", "com.nexusai.app")
    time.sleep(0.5)
    adb("shell", "pm", "grant", "com.nexusai.app", "android.permission.POST_NOTIFICATIONS", check=False)
    adb("shell", "settings", "put", "system", "show_touches", "0")
    adb("shell", "settings", "put", "system", "pointer_location", "0")
    adb("shell", "am", "start", "-n", "com.nexusai.app/.MainActivity")
    time.sleep(2.0)
    snap("01_initial_launch")

    # Pair with Studio Pro demo host
    uri = fetch_offer_uri()
    adb("shell", "am", "start", "-a", "android.intent.action.VIEW", "-d", f"'{uri}'", "com.nexusai.app")
    time.sleep(1.2)
    snap("02_pair_confirm")

    # Confirm connection dialog (check coordinates!)
    adb("shell", "input", "tap", "730", "1340")
    time.sleep(2.5)
    snap("03_paired_home")
    print("Apple Demo Workspace ready on emulator-5554!")


if __name__ == "__main__":
    main()
