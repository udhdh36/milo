#!/usr/bin/env python3
"""Sets up 2 isolated demo milod hosts (:18787 MacBook Pro & :18788 Ubuntu GPU) configured
with our local OpenAI-compatible SSE streaming server (:19998 ZH or :19999 EN), seeds
language-pure Bots, a 3-Agent Parallel Group Chat, Projects, and Scheduled Tasks,
clears & configures Milo Android on emulator-5554, and pairs BOTH hosts!
"""

import base64
import json
import os
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

SERIAL = "emulator-5554"
REPO_ROOT = Path(__file__).resolve().parents[2]
MILOD_BIN = REPO_ROOT / "daemon" / "bin" / "milod"


def adb(*args, check=True):
    return subprocess.run(["adb", "-s", SERIAL, *args], capture_output=True, text=True, check=check)


def kill_demo_milods():
    subprocess.run(["pkill", "-f", "/tmp/milo-demo-h"], check=False)
    time.sleep(0.4)


def setup_clean_status_bar():
    adb("shell", "settings", "put", "global", "sysui_demo_allowed", "1")
    adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "enter")
    adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "clock", "-e", "hhmm", "0941")
    adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "network",
        "-e", "wifi", "show", "-e", "level", "4", "-e", "fully", "true", "-e", "mobile", "hide")
    adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "battery",
        "-e", "level", "100", "-e", "plugged", "false")
    adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "notifications",
        "-e", "visible", "false")


def seed_host_dir(data_dir: Path, port: int, lang: str, host_label: str):
    subprocess.run(["rm", "-rf", str(data_dir)], check=True)
    data_dir.mkdir(parents=True, exist_ok=True)

    sse_port = 19999 if lang == "en" else 19998
    secrets = {
        "DeepSeek": {
            "apiKey": "sk-milo-demo-key",
            "baseUrl": f"http://127.0.0.1:{sse_port}/v1",
            "defaultModel": "deepseek-reasoner",
            "enabled": True,
        }
    }
    (data_dir / "provider_secrets.json").write_text(json.dumps(secrets, indent=2), "utf-8")

    # Boot briefly to generate cryptographic host_identity.json & default workspace_state.json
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

    if lang == "en":
        bot_map = {
            "bot_chief": {
                "name": "Chief of Staff",
                "roleTag": "Goal Planning & Dispatch",
                "category": "Starred",
                "statusText": f"{host_label} · Ready",
                "skills": ["Decomposition", "Parallel Tickets", "Orchestration"],
                "memories": ["Keep answers crisp and actionable."],
                "soulPrompt": "You are Chief of Staff (@chief), decisive and structured. Break goals into parallel tickets for Architect, PR Reviewer, and Full-Stack Dev.",
                "memoryMarkdown": "# MEMORY.md\n\n- Keep summaries concise and evidence-backed.\n",
                "memoryUpdatedAt": "Ready",
            },
            "bot_arch": {
                "name": "Architect",
                "roleTag": "Systems & Protocol Design",
                "category": "Engineering",
                "statusText": f"{host_label} · Ready",
                "skills": ["Architecture", "Wire Protocol", "Code Review"],
                "memories": ["Prefer clean minimal interfaces across all 4 native clients."],
                "soulPrompt": "You are Architect (@arch), focused on clean architecture, Noise_NK-v2 protocol parity, and zero bloat.",
                "memoryMarkdown": "# MEMORY.md\n\n- Enforce cross-platform wire parity.\n",
                "memoryUpdatedAt": "Ready",
            },
            "bot_git": {
                "name": "PR Reviewer",
                "roleTag": "Security & QA Gate",
                "category": "Engineering",
                "statusText": f"{host_label} · Ready",
                "skills": ["Security Audit", "Concurrency", "QA Gate"],
                "memories": ["Verify fail-closed E2EE and replay boundaries."],
                "soulPrompt": "You are PR Reviewer (@git), focused on security audit, race conditions, and automated QA verification.",
                "memoryMarkdown": "# MEMORY.md\n\n- Verify zero regressions.\n",
                "memoryUpdatedAt": "Ready",
            },
            "bot_fullstack": {
                "name": "Full-Stack Dev",
                "roleTag": "Native UI & Performance",
                "category": "Engineering",
                "statusText": f"{host_label} · Ready",
                "skills": ["Kotlin", "C++20 JNI", "SwiftUI", "GTK 4"],
                "memories": ["Maintain steady 120fps physics across mobile interactions."],
                "soulPrompt": "You are Full-Stack Dev (@dev), focused on Android Kotlin + C++20 JNI performance and silky native UI.",
                "memoryMarkdown": "# MEMORY.md\n\n- Keep frame time under 8ms.\n",
                "memoryUpdatedAt": "Ready",
            },
        }
        for b in st.get("bots", []):
            b["providerName"] = "DeepSeek"
            b["model"] = "DeepSeek Reasoner"
            b["fallbackModel"] = "DeepSeek Chat"
            b["effort"] = "HIGH"
            b["permission"] = "ASK_APPROVAL"
            if b["id"] in bot_map:
                b.update(bot_map[b["id"]])

        conv_titles = {
            "bconv_chief_main": "Chief of Staff",
            "bconv_arch_main": "Architect",
            "bconv_git_main": "PR Reviewer",
            "bconv_fullstack_main": "Full-Stack Dev",
        }
        for c in st.get("botConversations", []):
            c["lastTime"] = "Ready"
            if c["id"] in conv_titles:
                c["title"] = conv_titles[c["id"]]

        # Add ready-to-demo 3-Agent PARALLEL Group Chat right at the top!
        st["botConversations"].insert(
            0,
            {
                "id": "bconv_group_squad",
                "botId": "bot_chief",
                "title": "Core Release Squad",
                "kind": "GROUP",
                "memberBotIds": ["bot_arch", "bot_chief", "bot_git"],
                "hostId": srv_id,
                "unreadCount": 0,
                "lastTime": "Just now",
                "messages": [],
                "isPinned": True,
                "isMuted": False,
                "runState": "IDLE",
                "discussionMode": "PARALLEL",
                "orderSeq": 1500,
                "draftText": "",
                "soulPrompt": "",
                "hasCustomTitle": True,
            },
        )
        st["projects"] = [
            {"id": "proj_1", "name": "Milo Native Core", "path": "~/Workspace/milo", "hostId": srv_id, "updatedAtMs": now_ms},
            {"id": "proj_2", "name": "Noise_NK Wire Protocol", "path": "~/Workspace/wire-e2e", "hostId": srv_id, "updatedAtMs": now_ms - 3600000},
        ]
        st["scheduledTasks"] = [
            {
                "id": "task_1",
                "title": "Morning AI Briefing",
                "prompt": "Summarize top model releases and engineering updates.",
                "cadence": "DAILY",
                "timeLabel": "08:30",
                "modelName": "DeepSeek Reasoner",
                "isEnabled": True,
                "nextRunLabel": "Tomorrow 08:30",
                "lastRunLabel": "Today 08:30 · Delivered",
            },
            {
                "id": "task_2",
                "title": "Repo Security & QA Audit",
                "prompt": "Audit open PRs and verify replay window test coverage.",
                "cadence": "WEEKDAYS",
                "timeLabel": "09:30",
                "modelName": "DeepSeek Reasoner",
                "isEnabled": True,
                "nextRunLabel": "Tomorrow 09:30",
                "lastRunLabel": "Today 09:30 · Green",
            },
        ]
        # Clean English pre-existing sessions in drawer (no Chinese!)
        st["sessions"] = [
            {
                "id": "sess_demo_1",
                "title": "Noise_NK-v2 Replay Window",
                "hostId": srv_id,
                "providerName": "DeepSeek",
                "model": "DeepSeek Reasoner",
                "effort": "HIGH",
                "permission": "ASK_APPROVAL",
                "updatedAtMs": now_ms,
                "createdAtMs": now_ms - 60000,
                "messages": [],
            },
            {
                "id": "sess_demo_2",
                "title": "Android 120Hz Spring Engine",
                "hostId": srv_id,
                "providerName": "DeepSeek",
                "model": "DeepSeek Reasoner",
                "effort": "HIGH",
                "permission": "AUTO_EDIT",
                "updatedAtMs": now_ms - 1800000,
                "createdAtMs": now_ms - 2400000,
                "messages": [],
            },
            {
                "id": "sess_demo_3",
                "title": "Multi-Host Zero-Knowledge Relay",
                "hostId": srv_id,
                "providerName": "DeepSeek",
                "model": "DeepSeek Reasoner",
                "effort": "MEDIUM",
                "permission": "READ_ONLY",
                "updatedAtMs": now_ms - 7200000,
                "createdAtMs": now_ms - 9000000,
                "messages": [],
            },
        ]
    else:
        for b in st.get("bots", []):
            b["providerName"] = "DeepSeek"
            b["model"] = "DeepSeek Reasoner"
            b["fallbackModel"] = "DeepSeek Chat"
            b["effort"] = "HIGH"
            b["permission"] = "ASK_APPROVAL"
            b["statusText"] = f"{host_label} · 就绪"

        st["botConversations"].insert(
            0,
            {
                "id": "bconv_group_squad",
                "botId": "bot_chief",
                "title": "核心研发评审群",
                "kind": "GROUP",
                "memberBotIds": ["bot_arch", "bot_chief", "bot_git"],
                "hostId": srv_id,
                "unreadCount": 0,
                "lastTime": "刚刚",
                "messages": [],
                "isPinned": True,
                "isMuted": False,
                "runState": "IDLE",
                "discussionMode": "PARALLEL",
                "orderSeq": 1500,
                "draftText": "",
                "soulPrompt": "",
                "hasCustomTitle": True,
            },
        )
        st["projects"] = [
            {"id": "proj_1", "name": "Milo 全端原生内核", "path": "~/Workspace/milo", "hostId": srv_id, "updatedAtMs": now_ms},
            {"id": "proj_2", "name": "Noise_NK 加密协议", "path": "~/Workspace/wire-e2e", "hostId": srv_id, "updatedAtMs": now_ms - 3600000},
        ]
        st["scheduledTasks"] = [
            {
                "id": "task_1",
                "title": "早间科技与 AI 简报",
                "prompt": "汇总过去 24 小时最值得关注的模型发布与工程进展。",
                "cadence": "DAILY",
                "timeLabel": "08:30",
                "modelName": "DeepSeek Reasoner",
                "isEnabled": True,
                "nextRunLabel": "明天 08:30",
                "lastRunLabel": "今天 08:30 · 已推送",
            },
            {
                "id": "task_2",
                "title": "全栈代码与安全巡检",
                "prompt": "核查仓库近两日提交与防重放单测覆盖率。",
                "cadence": "WEEKDAYS",
                "timeLabel": "09:30",
                "modelName": "DeepSeek Reasoner",
                "isEnabled": True,
                "nextRunLabel": "明天 09:30",
                "lastRunLabel": "今天 09:30 · 全部通过",
            },
        ]
        st["sessions"] = [
            {
                "id": "sess_demo_1",
                "title": "WireCodec 滑动窗口优化",
                "hostId": srv_id,
                "providerName": "DeepSeek",
                "model": "DeepSeek Reasoner",
                "effort": "HIGH",
                "permission": "ASK_APPROVAL",
                "updatedAtMs": now_ms,
                "createdAtMs": now_ms - 60000,
                "messages": [],
            },
            {
                "id": "sess_demo_2",
                "title": "Android 120Hz 物理弹簧调优",
                "hostId": srv_id,
                "providerName": "DeepSeek",
                "model": "DeepSeek Reasoner",
                "effort": "HIGH",
                "permission": "AUTO_EDIT",
                "updatedAtMs": now_ms - 1800000,
                "createdAtMs": now_ms - 2400000,
                "messages": [],
            },
            {
                "id": "sess_demo_3",
                "title": "多宿主机零知识中继架构",
                "hostId": srv_id,
                "providerName": "DeepSeek",
                "model": "DeepSeek Reasoner",
                "effort": "MEDIUM",
                "permission": "READ_ONLY",
                "updatedAtMs": now_ms - 7200000,
                "createdAtMs": now_ms - 9000000,
                "messages": [],
            },
        ]

    # Sync backup copy too so milod loads cleanly
    payload = json.dumps(st, ensure_ascii=False, indent=2)
    state_path.write_text(payload, "utf-8")
    (data_dir / "workspace_state.json.bak").write_text(payload, "utf-8")


def start_milod(data_dir: Path, port: int):
    log = open(f"/tmp/milo-demo-{port}.log", "w")
    subprocess.Popen(
        [str(MILOD_BIN), "-addr", f"127.0.0.1:{port}", "-data", str(data_dir)],
        stdout=log,
        stderr=log,
        start_new_session=True,
    )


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


def main():
    lang = sys.argv[1] if len(sys.argv) > 1 else "en"
    assert lang in ("en", "zh")
    kill_demo_milods()

    h1 = Path("/tmp/milo-demo-h1")
    h2 = Path("/tmp/milo-demo-h2")
    seed_host_dir(h1, 18787, lang, "MacBook Pro")
    seed_host_dir(h2, 18788, lang, "Ubuntu GPU")

    start_milod(h1, 18787)
    start_milod(h2, 18788)
    time.sleep(2.2)

    # Forward both demo hosts to emulator-5554
    adb("reverse", "tcp:18787", "tcp:18787")
    adb("reverse", "tcp:18788", "tcp:18788")
    setup_clean_status_bar()

    # Clear Milo app state on emulator for 100% pure language isolation (no stale cross-lang data!)
    adb("shell", "pm", "clear", "com.nexusai.app")
    time.sleep(0.6)

    # Launch fresh Milo v2.35.3
    adb("shell", "am", "start", "-n", "com.nexusai.app/.MainActivity")
    time.sleep(2.2)

    # Switch app language explicitly (Settings -> Language -> English or 简体中文)
    if lang == "en":
        adb("shell", "input", "tap", "88", "210")    # Open Drawer
        time.sleep(0.65)
        adb("shell", "input", "tap", "640", "2245")  # Settings gear
        time.sleep(0.75)
        adb("shell", "input", "tap", "540", "415")   # Row 1: 语言 (Language)
        time.sleep(0.65)
        adb("shell", "input", "tap", "540", "700")   # Option 3: English (Follow System / 中文 / English)
        time.sleep(0.75)
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
        time.sleep(0.45)
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
        time.sleep(0.55)
        # Close drawer
        adb("shell", "input", "tap", "960", "600")
        time.sleep(0.5)

    # Pair Host 2 (Ubuntu GPU) first, confirming security modal (730, 1340), then Host 1 (MacBook Pro)!
    uri2 = fetch_offer_uri(h2, 18788, "Ubuntu GPU", "LINUX")
    uri1 = fetch_offer_uri(h1, 18787, "MacBook Pro", "MACOS")
    adb("shell", "am", "start", "-a", "android.intent.action.VIEW", "-d", f"'{uri2}'", "com.nexusai.app")
    time.sleep(1.1)
    adb("shell", "input", "tap", "730", "1340")  # Confirm 'Connect'
    time.sleep(2.4)
    adb("shell", "am", "start", "-a", "android.intent.action.VIEW", "-d", f"'{uri1}'", "com.nexusai.app")
    time.sleep(1.1)
    adb("shell", "input", "tap", "730", "1340")  # Confirm 'Connect'
    time.sleep(2.8)

    print(f"DUAL DEMO HOSTS READY FOR LANG={lang} (18787=MacBook Pro, 18788=Ubuntu GPU)")


if __name__ == "__main__":
    main()
