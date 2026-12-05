#!/usr/bin/env python3
"""Bootstraps a 100% isolated, 100% English fictional creative-studio demo environment for
Milo Mobile v2.35.8 English Global Keynote Promo:
- Host 1: Studio Pro (macOS, :18887) — full English showcase workspace (appLanguage = EN)
- Host 2: Lab Linux (Linux, :18888) — clean second host for Multi-Host Switch demo
- Local Demo SSE (:19888) — zero DeepSeek (Claude Opus 5.5, Gemini 4 Neon, GPT-6.2-Sol)
- Real English Google Sign-In (https://accounts.google.com/?hl=en) for Live Browser Takeover!
Never touches real ~/.milo or port :8787!
"""

import base64
import json
import subprocess
import time
import urllib.request
from pathlib import Path

SERIAL = "emulator-5556"
REPO_ROOT = Path(__file__).resolve().parents[2]
MILOD_BIN = REPO_ROOT / "daemon" / "bin" / "milod"
SSE_SCRIPT = Path(__file__).resolve().parent / "apple_demo_sse.py"
DATA_H1 = Path("/tmp/milo-en-demo-h1")
DATA_H2 = Path("/tmp/milo-en-demo-h2")
PORT_H1 = 18887
PORT_H2 = 18888
SSE_PORT = 19888


def adb(*args, check=True):
    return subprocess.run(["adb", "-s", SERIAL, *args], capture_output=True, text=True, check=check)


def kill_demo_procs():
    subprocess.run(["pkill", "-f", "/tmp/milo-en-demo-"], check=False)
    subprocess.run(["pkill", "-f", "/tmp/milo-full-demo-"], check=False)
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


def make_english_google_poster_b64() -> str:
    """If an English Google Sign-In poster exists, use it; otherwise fallback to existing asset."""
    en_asset = Path(__file__).resolve().parent / "assets" / "google_signin_mobile_en.jpg"
    if en_asset.exists():
        return base64.b64encode(en_asset.read_bytes()).decode("ascii")
    asset = Path(__file__).resolve().parent / "assets" / "google_signin_mobile.jpg"
    return base64.b64encode(asset.read_bytes()).decode("ascii")


def seed_host(data_dir: Path, port: int, host_label: str, is_primary: bool):
    subprocess.run(["rm", "-rf", str(data_dir)], check=True)
    data_dir.mkdir(parents=True, exist_ok=True)

    # ZERO DeepSeek! Exclusively Claude Opus 5.5 + ChatGPT GPT-6.2-Sol + Antigravity Gemini 4 Neon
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
    st["appLanguage"] = "EN"
    srv_id = st["serverId"]
    now_ms = int(time.time() * 1000)

    if not is_primary:
        st["projects"] = [
            {
                "id": "proj_lab_render",
                "name": "Spatial Audio Render Node",
                "branch": "release",
                "subtitle": "Linux GPU · Offline acoustic engine",
                "accentColor": "#0D9488",
                "isPinned": True,
                "workspacePath": "~/Lab/spatial-render",
                "diffFiles": [],
            }
        ]
        st["sessions"] = [
            {
                "id": "sess_lab_1",
                "title": "Acoustic Convolution GPU Bench",
                "groupLabel": "Today",
                "modelName": "Gemini 4 Neon",
                "updatedAt": "Just now",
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

    uploads_dir = data_dir / "uploads"
    uploads_dir.mkdir(parents=True, exist_ok=True)
    studio_src = Path(__file__).resolve().parent / "assets" / "aura_studio_photo_en.jpg"
    studio_dst = uploads_dir / "aura_studio_photo_en.jpg"
    studio_dst.write_bytes(studio_src.read_bytes())
    studio_bytes = studio_dst.stat().st_size

    st["projects"] = [
        {
            "id": "proj_aurora",
            "name": "Aurora Motion System",
            "branch": "main",
            "subtitle": "Dynamic materials · 60fps spring UI kit",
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
            "name": "Kyoto Film Journal",
            "branch": "autumn",
            "subtitle": "Architecture light routes · film LUTs",
            "accentColor": "#0D9488",
            "isPinned": False,
            "workspacePath": "~/Studio/kyoto-film",
            "diffFiles": [],
        },
    ]

    st["sessions"] = [
        # 1. Kyoto Chat with Tool Timeline + 2 Subagents (Antigravity Gemini 4 Neon)
        {
            "id": "sess_kyoto",
            "title": "Kyoto Minimal Photo Route",
            "groupLabel": "Today",
            "modelName": "Gemini 4 Neon",
            "updatedAt": "Just now",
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
                    "text": "Plan a 3-day Kyoto minimal architecture & pour-over route",
                    "timestamp": "09:40",
                    "attachments": [],
                },
                {
                    "id": "msg_kyoto_a1",
                    "isUser": False,
                    "text": (
                        "### Kyoto in 3 Days · Light & Coffee\n\n"
                        "**Day 1 · Higashiyama Dawn**\n"
                        "- Nanzen-ji Aqueduct — 07:30 morning mist\n"
                        "- `% Arabica` Higashiyama — light-roast latte\n\n"
                        "**Day 2 · Kamogawa Geometry**\n"
                        "- Garden of Fine Arts — Tadao Ando concrete\n"
                        "- `Weekenders Coffee` — courtyard pour-over\n\n"
                        "**Day 3 · Arashiyama Stillness**\n"
                        "- Fukuda Art Museum — water reflections\n"
                        "- Katsura River — golden hour timelapse"
                    ),
                    "timestamp": "09:40",
                    "providerName": "Antigravity",
                    "modelName": "Gemini 4 Neon",
                    "effortLabel": "High",
                    "thinkingText": "Sequencing Higashiyama, Kamogawa, and Arashiyama around golden-hour light windows while avoiding crowds and matching roaster hours.",
                    "processSteps": [
                        {
                            "uid": "step_1",
                            "title": "Search Kyoto minimal landmarks",
                            "command": "search_places kyoto",
                            "durationLabel": "0.4s",
                            "outputLog": "Matched 6 landmarks: Nanzen-ji Aqueduct, Garden of Fine Arts, Fukuda Museum",
                            "isWarning": False,
                            "status": "completed",
                            "toolKind": "web",
                            "toolName": "web_search",
                            "target": "Kyoto minimal architecture",
                            "durationMs": 420,
                        },
                        {
                            "uid": "step_2",
                            "title": "Curate pour-over coffee roasters",
                            "command": "filter_cafes pour-over",
                            "durationLabel": "0.5s",
                            "outputLog": "Selected 3 independent morning roasters along the route",
                            "isWarning": False,
                            "status": "completed",
                            "toolKind": "search",
                            "toolName": "search_places",
                            "target": "Higashiyama · Kamogawa · Arashiyama",
                            "durationMs": 510,
                        },
                        {
                            "uid": "step_3",
                            "title": "Sequence 3-day light & walk timeline",
                            "command": "plan_itinerary days=3",
                            "durationLabel": "0.3s",
                            "outputLog": "Generated 3-day walking & golden-hour rhythm",
                            "isWarning": False,
                            "status": "completed",
                            "toolKind": "plan",
                            "toolName": "todo_write",
                            "target": "3-day light itinerary",
                            "durationMs": 310,
                        },
                    ],
                    "attachments": [],
                },
            ],
        },
        # Subagent Child 1 (Claude Opus 5.5)
        {
            "id": "sess_sub_arch",
            "title": "Architecture Light & Angles",
            "parentSessionId": "sess_kyoto",
            "groupLabel": "Today",
            "modelName": "Claude Opus 5.5",
            "updatedAt": "Just now",
            "updatedAtMs": now_ms - 10000,
            "providerName": "Claude",
            "reasoningEffort": "MEDIUM",
            "permission": "READ_ONLY",
            "subagentStatus": "COMPLETED",
            "subagentRoleBadge": "Arch Scout",
            "durationLabel": "1.4s",
            "hasCustomTitle": True,
            "messageSeq": 1,
            "messages": [
                {"id": "sub_a1", "isUser": False, "text": "Mapped 6 quiet morning light frames across Kyoto.", "timestamp": "09:40", "attachments": []}
            ],
        },
        # Subagent Child 2 (GPT-6.2-Sol)
        {
            "id": "sess_sub_cafe",
            "title": "Roaster Hours & Tasting Notes",
            "parentSessionId": "sess_kyoto",
            "groupLabel": "Today",
            "modelName": "GPT-6.2-Sol",
            "updatedAt": "Just now",
            "updatedAtMs": now_ms - 8000,
            "providerName": "ChatGPT",
            "reasoningEffort": "LOW",
            "permission": "READ_ONLY",
            "subagentStatus": "COMPLETED",
            "subagentRoleBadge": "Coffee Guide",
            "durationLabel": "1.1s",
            "hasCustomTitle": True,
            "messageSeq": 1,
            "messages": [
                {"id": "sub_c1", "isUser": False, "text": "Verified opening hours and single-origin menus for 3 roasters.", "timestamp": "09:40", "attachments": []}
            ],
        },
        # 2. Approval Card + Code RunDiffCard (Claude Opus 5.5)
        {
            "id": "sess_approval",
            "title": "Aurora Spring Damping Tuning",
            "projectId": "proj_aurora",
            "groupLabel": "Today",
            "modelName": "Claude Opus 5.5",
            "updatedAt": "5m ago",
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
                    "text": "Tune drawer spring damping and run a 60fps motion benchmark",
                    "timestamp": "09:35",
                    "attachments": [],
                },
                {
                    "id": "msg_app_a1",
                    "isUser": False,
                    "text": "Updated spring damping and frosted backdrop shaders. Confirm to run the 60fps regression suite:",
                    "timestamp": "09:35",
                    "providerName": "Claude",
                    "modelName": "Claude Opus 5.5",
                    "effortLabel": "High",
                    "runDiffCard": {
                        "summary": "Updated 2 motion modules (+24 / -8)",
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
                        "title": "Allow running motion benchmark?",
                        "hostName": host_label,
                        "commandPreview": "aurora-cli verify --fps=60 --suite=drawer-spring",
                        "riskLabel": "Shell command · Confirmed",
                        "decision": "APPROVED",
                    },
                    "attachments": [],
                },
            ],
        },
        # 3. Motion Code Session
        {
            "id": "sess_motion",
            "title": "Aurora Music Spring Physics",
            "projectId": "proj_aurora",
            "groupLabel": "Today",
            "modelName": "Claude Sonnet 5.5",
            "updatedAt": "12m ago",
            "updatedAtMs": now_ms - 720000,
            "providerName": "Claude",
            "reasoningEffort": "HIGH",
            "permission": "AUTO_EDIT",
            "hasCustomTitle": True,
            "messageSeq": 2,
            "messages": [
                {"id": "msg_mot_u1", "isUser": True, "text": "Write a zero-overshoot 60fps spring preset", "timestamp": "09:28", "attachments": []},
                {
                    "id": "msg_mot_a1",
                    "isUser": False,
                    "text": "Critically damped for crisp launch and silk landing:\n\n```kotlin\nval drawerSpring = SpringConfig(\n    stiffness = 380f,\n    dampingRatio = 0.92f,\n    mass = 0.85f\n)\n```",
                    "timestamp": "09:28",
                    "providerName": "Claude",
                    "modelName": "Claude Sonnet 5.5",
                    "effortLabel": "High",
                    "attachments": [],
                },
            ],
        },
        # 4. Rich Media Chat (Aura One Keynote Visual!)
        {
            "id": "sess_launch_note",
            "title": "Autumn Keynote Visuals",
            "groupLabel": "Yesterday",
            "modelName": "GPT-6.2-Sol",
            "updatedAt": "Yesterday",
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
                    "text": "Review the Aura One porcelain studio shot — how do light and finish read?",
                    "timestamp": "Yesterday",
                    "attachments": [
                        {
                            "id": "att_aura_studio_1",
                            "kind": "IMAGE",
                            "name": "Aura_One_Keynote_Visual.jpg",
                            "uriString": "/v1/attachments/aura_studio_photo_en.jpg",
                            "remotePath": "/v1/attachments/aura_studio_photo_en.jpg",
                            "mimeType": "image/jpeg",
                            "sizeBytes": studio_bytes,
                        }
                    ],
                },
                {
                    "id": "m_ln1",
                    "isUser": False,
                    "text": "Porcelain matte and obsidian contrast beautifully. The diagonal window light and warm amber ring feel restrained — ready for keynote hero.",
                    "timestamp": "Yesterday",
                    "providerName": "ChatGPT",
                    "modelName": "GPT-6.2-Sol",
                    "effortLabel": "Medium",
                    "attachments": [],
                },
            ],
        },
        {
            "id": "sess_coffee_note",
            "title": "Light-Roast Tasting Map",
            "groupLabel": "Yesterday",
            "modelName": "Gemini 4 Neon",
            "updatedAt": "Yesterday",
            "updatedAtMs": now_ms - 95000000,
            "providerName": "Antigravity",
            "reasoningEffort": "MEDIUM",
            "permission": "READ_ONLY",
            "hasCustomTitle": True,
            "messageSeq": 1,
            "messages": [
                {"id": "m_cf1", "isUser": False, "text": "Washed Gesha at 91°C, 3-pulse pour — crisp white peach and bergamot finish.", "timestamp": "Yesterday", "attachments": []}
            ],
        },
        # 5. Empty Blank Chat with pre-filled English prompt for ModelSelectorSheet + Streaming
        {
            "id": "sess_blank",
            "title": "New Chat",
            "groupLabel": "Today",
            "modelName": "Claude Opus 5.5",
            "updatedAt": "Just now",
            "updatedAtMs": now_ms + 2000,
            "providerName": "Claude",
            "reasoningEffort": "MEDIUM",
            "permission": "AUTO_EDIT",
            "fastMode": False,
            "planMode": False,
            "multiAgentMode": False,
            "draftText": "Plan a 3-day Kyoto minimal architecture route",
            "hasCustomTitle": False,
            "messageSeq": 0,
            "messages": [],
        },
    ]

    bot_profiles = {
        "bot_chief": {
            "name": "Chief",
            "roleTag": "Orchestration & Routing",
            "category": "Starred",
            "avatarStyle": "WISE_OWL",
            "avatarColor": "#171922",
            "statusText": f"{host_label} · Online",
            "skills": ["Goal Breakdown", "Parallel Routing", "Launch Rhythm"],
            "soulPrompt": "You are Studio Chief — calm, incisive, and minimal. Break ambitious creative briefs into parallel tracks for Visual Director, Product Lead, and Scout.",
            "memoryMarkdown": "# Long-Term Memory\n\n- Favor pure neutral porcelain & obsidian minimalism\n- Keep status briefs under 3 crisp bullets\n- Autumn flagship: Aura One desktop acoustic sculpture",
            "autoUpdateMemory": True,
            "memoryUpdatedAt": "Just updated",
            "proactiveMode": "SMART",
            "proactiveDailyLimit": 3,
            "cronLabel": "Daily 08:30 · Design Digest",
        },
        "bot_arch": {
            "name": "Visual Director",
            "roleTag": "Minimal UI & Motion",
            "category": "Design",
            "avatarStyle": "KITSUNE_FOX",
            "avatarColor": "#E11D48",
            "statusText": f"{host_label} · Online",
            "skills": ["Spatial Layout", "Spring Curves", "Light & Finish"],
            "soulPrompt": "You are Visual Director, focused on breathing whitespace, macro specular light, and 120Hz spring physics.",
            "memoryMarkdown": "# Long-Term Memory\n\n- Pure R=G=B neutral canvas, never muddy blue-gray\n- Editorial titles stay 2–4 words max",
            "autoUpdateMemory": True,
            "memoryUpdatedAt": "Today 09:20",
            "proactiveMode": "IMPORTANT_ONLY",
        },
        "bot_git": {
            "name": "Product Lead",
            "roleTag": "Interaction & Craft",
            "category": "Design",
            "avatarStyle": "SNOW_LEOPARD",
            "avatarColor": "#4F46E5",
            "statusText": f"{host_label} · Online",
            "skills": ["Prototyping", "Gesture Rhythm", "Microcopy"],
            "soulPrompt": "You are Product Lead, obsessed with intuitive gestures, clean visual hierarchy, and zero wasted taps.",
            "memoryMarkdown": "# Long-Term Memory\n\n- One-hand reachable hit targets first",
            "autoUpdateMemory": True,
            "memoryUpdatedAt": "Today 09:10",
            "proactiveMode": "OFF",
        },
        "bot_fullstack": {
            "name": "Scout",
            "roleTag": "Architecture & Coffee",
            "category": "Lifestyle",
            "avatarStyle": "RED_PANDA",
            "avatarColor": "#0D9488",
            "statusText": f"{host_label} · Online",
            "skills": ["City Walks", "Specialty Coffee", "Architecture"],
            "soulPrompt": "You are Scout, curating minimal architecture itineraries and independent pour-over roasters worldwide.",
            "memoryMarkdown": "# Long-Term Memory\n\n- Loves washed Gesha & Tadao Ando concrete spaces",
            "autoUpdateMemory": True,
            "memoryUpdatedAt": "Yesterday",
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

    browser_poster_b64 = make_english_google_poster_b64()

    arch_msgs = [
        {
            "id": "bm_a1",
            "isFromUser": True,
            "text": "Sign into the cloud asset library and export the latest Aura One color spec",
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
            "text": "This asset library requires Google sign-in. Tap below to take over the live browser safely from your phone:",
            "timestamp": "09:22",
            "deliveryStatus": "DELIVERED",
            "processSteps": [],
            "isProcessExpanded": False,
            "takeoverCard": {
                "id": "tk_google_signin",
                "title": "Google Sign-In Required",
                "hostName": host_label,
                "detail": "Login wall detected · Take over on mobile, then hand right back",
                "isResolved": False,
                "kind": "BROWSER",
                "sessionId": "b_demo_google_auth",
                "pageUrl": "https://accounts.google.com/?hl=en",
                "pageTitle": "Sign in - Google Accounts",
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
            "title": "Palette",
            "draftText": "",
            "soulPrompt": "",
            "hasUnread": False,
            "messages": [
                {"id": "sc_p1", "isFromUser": True, "text": "Which two subtle accents pair best with Porcelain matte?", "timestamp": "09:12", "deliveryStatus": "DELIVERED", "processSteps": [], "isProcessExpanded": False, "attachments": [], "createdAtMs": now_ms - 900000},
                {"id": "sc_p2", "isFromUser": False, "speakerBotId": "bot_arch", "text": "Pair **Cool Titanium** with a **soft amber ring** — calm and sculptural when idle.", "timestamp": "09:12", "deliveryStatus": "DELIVERED", "processSteps": [], "isProcessExpanded": False, "attachments": [], "createdAtMs": now_ms - 890000},
            ],
        },
        {
            "id": "side_macro",
            "title": "Macro Light",
            "draftText": "",
            "soulPrompt": "",
            "hasUnread": True,
            "messages": [
                {"id": "sc_m1", "isFromUser": False, "speakerBotId": "bot_arch", "text": "Use a 118° specular sheen along the chamfer with a crisp 60fps ease-out curve.", "timestamp": "09:18", "deliveryStatus": "DELIVERED", "processSteps": [], "isProcessExpanded": False, "attachments": [], "createdAtMs": now_ms - 720000},
            ],
        },
        {
            "id": "side_spring",
            "title": "Spring Curves",
            "draftText": "",
            "soulPrompt": "",
            "hasUnread": False,
            "messages": [
                {"id": "sc_s1", "isFromUser": True, "text": "Best drawer spring curve for native Apple feel?", "timestamp": "09:19", "deliveryStatus": "DELIVERED", "processSteps": [], "isProcessExpanded": False, "attachments": [], "createdAtMs": now_ms - 690000},
                {"id": "sc_s2", "isFromUser": False, "speakerBotId": "bot_arch", "text": "Try `stiffness = 380, damping = 0.92` — effortless takeoff, zero bounce on arrival.", "timestamp": "09:19", "deliveryStatus": "DELIVERED", "processSteps": [], "isProcessExpanded": False, "attachments": [], "createdAtMs": now_ms - 680000},
            ],
        },
    ]

    chief_msgs = [
        {
            "id": "bm_c1",
            "isFromUser": True,
            "text": "Give me today's Aura One autumn launch checkpoint",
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
            "text": "All three tracks are green:\n\n- **Visual Director**: Porcelain & Obsidian hero renders locked\n- **Product Lead**: Magnetic dial haptic curve finalized\n- **Scout**: Kyoto shooting angles & timing synced",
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
        {"id": "bm_g1", "isFromUser": False, "speakerBotId": "bot_git", "text": "Dock capsule physics and frosted drawer timing are now locked together.", "timestamp": "09:30", "deliveryStatus": "DELIVERED", "processSteps": [], "isProcessExpanded": False, "attachments": [], "createdAtMs": now_ms - 360000}
    ]
    dev_msgs = [
        {"id": "bm_f1", "isFromUser": False, "speakerBotId": "bot_fullstack", "text": "Nanzen-ji dawn light peaks at 07:30 — 3 nearby roasters pinned.", "timestamp": "Yesterday", "deliveryStatus": "DELIVERED", "processSteps": [], "isProcessExpanded": False, "attachments": [], "createdAtMs": now_ms - 72000000}
    ]

    conv_seed = {
        "bconv_chief_main": ("Chief", "09:16", chief_msgs, 0, []),
        "bconv_arch_main": ("Visual Director", "09:22", arch_msgs, 1, arch_side_chats),
        "bconv_git_main": ("Product Lead", "09:30", git_msgs, 0, []),
        "bconv_dev_main": ("Scout", "Yesterday", dev_msgs, 0, []),
    }
    for c in st.get("botConversations", []):
        if c["id"] in conv_seed:
            title, ltime, msgs, unread, sides = conv_seed[c["id"]]
            c["title"] = title
            c["lastTime"] = ltime
            c["messages"] = msgs
            c["unreadCount"] = unread
            c["sideChats"] = sides

    topic1_msgs = [
        {
            "id": "bm_grp_1",
            "isFromUser": True,
            "text": "Give me three standout highlights for Aura One's autumn debut",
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
            "text": "Anodized unibody aluminum paired with a **soft diffused halo ring** — reads like a quiet sculpture when off.",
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
            "text": "Floating magnetic dial on top — one touch flips between focus ambient sound and lossless spatial audio.",
            "timestamp": "09:39",
            "deliveryStatus": "DELIVERED",
            "replyQuote": {"bubbleId": "bm_grp_2", "senderName": "Visual Director", "excerpt": "Anodized unibody aluminum paired with a soft diffused halo ring…"},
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
            "text": "Locked! Synced both **Porcelain & Obsidian** keynote decks.",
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
            "text": "Sub-bass extension tuned cleanly to 42Hz with automatic late-night dynamic EQ.",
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
            "text": "Acoustic curve sent to hardware prototyping — blind listening test tomorrow.",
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
            "title": "Aura Launch Group",
            "kind": "GROUP",
            "memberBotIds": ["bot_chief", "bot_arch", "bot_git"],
            "hostId": srv_id,
            "unreadCount": 0,
            "lastTime": "Just now",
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
                {"id": "topic_visual", "title": "Key Visual", "messages": topic1_msgs, "draftText": "", "hasUnread": False},
                {"id": "topic_audio", "title": "Acoustics", "messages": topic2_msgs, "draftText": "", "hasUnread": True},
            ],
        },
    )

    st["scheduledTasks"] = [
        {
            "id": "task_morning",
            "sessionId": "sess_kyoto",
            "title": "Morning Design Digest",
            "prompt": "Curate 3 minimal interaction and architecture photography highlights.",
            "cadence": "DAILY",
            "timeLabel": "08:30",
            "modelName": "Gemini 4 Neon",
            "isEnabled": True,
            "nextRunLabel": "Tomorrow 08:30",
            "lastRunLabel": "Today 08:30 · Sent",
        },
        {
            "id": "task_weekly",
            "sessionId": "sess_launch_note",
            "title": "Weekly Creative Brief",
            "prompt": "Summarize this week's visual reviews and next week's shoot schedule.",
            "cadence": "WEEKDAYS",
            "timeLabel": "09:30",
            "modelName": "Claude Opus 5.5",
            "isEnabled": True,
            "nextRunLabel": "Mon 09:30",
            "lastRunLabel": "Mon · Completed",
        },
    ]

    st["quota"] = {
        "planName": f"{host_label} · Direct Connect",
        "remainingPercent": 88,
        "fastRequestsRemaining": 440,
        "fastRequestsTotal": 500,
        "tokenBalanceLabel": "2.4M",
        "drawingCredits": 0,
        "resetCountdown": "Resets in 6d",
    }

    payload = json.dumps(st, ensure_ascii=False, indent=2)
    state_path.write_text(payload, "utf-8")
    (data_dir / "workspace_state.json.bak").write_text(payload, "utf-8")


def start_services():
    sse_log = open("/tmp/milo-en-demo-sse.log", "w")
    subprocess.Popen(["python3", str(SSE_SCRIPT)], stdout=sse_log, stderr=sse_log, start_new_session=True)
    for port, d in [(PORT_H1, DATA_H1), (PORT_H2, DATA_H2)]:
        log = open(f"/tmp/milo-en-demo-{port}.log", "w")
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


def pair_emulator():
    adb("reverse", f"tcp:{PORT_H1}", f"tcp:{PORT_H1}")
    adb("reverse", f"tcp:{PORT_H2}", f"tcp:{PORT_H2}")
    setup_clean_status_bar()

    adb("shell", "pm", "clear", "com.nexusai.app")
    time.sleep(0.5)
    adb("shell", "pm", "grant", "com.nexusai.app", "android.permission.POST_NOTIFICATIONS", check=False)
    adb("shell", "pm", "grant", "com.nexusai.app", "android.permission.RECORD_AUDIO", check=False)
    adb("shell", "am", "start", "-n", "com.nexusai.app/.MainActivity")
    time.sleep(2.2)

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
    print("ENGLISH DUAL-HOST DEMO WORKSPACE READY ON emulator-5556!", flush=True)


if __name__ == "__main__":
    kill_demo_procs()
    seed_host(DATA_H1, PORT_H1, "Studio Pro", is_primary=True)
    seed_host(DATA_H2, PORT_H2, "Lab Linux", is_primary=False)
    start_services()
    pair_emulator()
