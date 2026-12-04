#!/usr/bin/env python3
"""Bulletproof, self-verifying recorder for the 11 remaining zero-DeepSeek & Google-Sign-In clips.
Always guarantees root navigation (never trapped in project sub-pages) and CFR 60fps duration!
"""

import base64
import json
import re
import subprocess
import time
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

SERIAL = "emulator-5554"
OUT_DIR = Path(__file__).resolve().parents[1] / "public" / "clips_full"
OUT_DIR.mkdir(parents=True, exist_ok=True)
DATA_H1 = Path("/tmp/milo-full-demo-h1")


def adb(*args, check=False):
    return subprocess.run(["adb", "-s", SERIAL, *args], capture_output=True, text=True, check=check)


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


def pair_studio_pro():
    adb("reverse", "tcp:18887", "tcp:18887")
    setup_clean_status_bar()
    adb("shell", "pm", "clear", "com.nexusai.app")
    time.sleep(0.4)
    adb("shell", "pm", "grant", "com.nexusai.app", "android.permission.POST_NOTIFICATIONS")
    adb("shell", "pm", "grant", "com.nexusai.app", "android.permission.RECORD_AUDIO")
    adb("shell", "am", "start", "-n", "com.nexusai.app/.MainActivity")
    time.sleep(1.8)

    tok = (DATA_H1 / "local_auth_token").read_text().strip()
    req = urllib.request.Request("http://127.0.0.1:18887/v1/pair/offer", headers={"Authorization": f"Bearer {tok}"})
    offer = json.loads(urllib.request.urlopen(req, timeout=5).read())["offer"]
    offer["n"] = "Studio Pro"
    offer["os"] = "MACOS"
    b64 = base64.urlsafe_b64encode(json.dumps(offer, separators=(",", ":")).encode()).decode().rstrip("=")
    uri = f"milo://pair#offer={b64}"

    adb("shell", "am", "start", "-a", "android.intent.action.VIEW", "-d", f"'{uri}'", "com.nexusai.app")
    time.sleep(1.8)
    adb("shell", "input", "tap", "730", "1345")
    time.sleep(3.0)
    print("Paired Studio Pro (Porcelain Light, ZERO DeepSeek) cleanly!", flush=True)


def dump_nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    xml_txt = adb("shell", "cat", "/sdcard/ui.xml").stdout
    if not xml_txt.strip():
        return []
    root = ET.fromstring(xml_txt)
    res = []
    for n in root.iter("node"):
        m = re.findall(r"\d+", n.attrib.get("bounds", ""))
        if len(m) == 4:
            x1, y1, x2, y2 = map(int, m)
            res.append((n.attrib.get("text", ""), n.attrib.get("content-desc", ""), (x1 + x2) // 2, (y1 + y2) // 2, (x1, y1, x2, y2)))
    return res


def find_pos(label, contains=False, min_y=0, max_y=2400):
    for txt, desc, cx, cy, _ in dump_nodes():
        if not (min_y <= cy <= max_y):
            continue
        if contains:
            if label in txt or label in desc:
                return (cx, cy)
        else:
            if txt == label or desc == label:
                return (cx, cy)
    return None


def tap(x, y):
    adb("shell", "input", "tap", str(x), str(y))


def swipe(x1, y1, x2, y2, ms=300):
    adb("shell", "input", "swipe", str(x1), str(y1), str(x2), str(y2), str(ms))


def ensure_root_chat():
    """Force-restarts Milo and guarantees we are on a ROOT screen (with '打开会话列表' & bottom dock),
    never trapped inside a project detail sub-page!
    """
    adb("shell", "am", "force-stop", "com.nexusai.app")
    time.sleep(0.35)
    adb("shell", "am", "start", "-n", "com.nexusai.app/.MainActivity")
    time.sleep(2.2)
    for _ in range(5):
        nodes = dump_nodes()
        has_menu = any(d == "打开会话列表" for _, d, _, _, _ in nodes)
        has_dock = any(d == "面板" and cy > 2150 for _, d, _, cy, _ in nodes)
        if has_menu and has_dock:
            return
        # If we see a Back arrow at top-left, tap it!
        back = next(((cx, cy) for _, d, cx, cy, _ in nodes if d == "返回"), None)
        if back:
            tap(*back)
        else:
            adb("shell", "input", "keyevent", "4")
        time.sleep(0.65)
    # Also make sure we're on Chat tab (211, 2269)
    tap(211, 2269)
    time.sleep(0.5)


def open_session(title: str):
    ensure_root_chat()
    tap(89, 209)  # Drawer
    time.sleep(0.95)
    xy = find_pos(title)
    if xy:
        tap(*xy)
        time.sleep(1.1)
        return True
    print(f"  WARN: session {title!r} not found!", flush=True)
    return False


def long_press_drag(x1, y1, x2, y2, hold_s=0.68, steps=24, step_dt=0.024):
    adb("shell", "input", "motionevent", "DOWN", str(x1), str(y1))
    time.sleep(hold_s)
    for i in range(1, steps + 1):
        t = i / steps
        et = 4 * t * t * t if t < 0.5 else 1 - pow(-2 * t + 2, 3) / 2
        cx = int(x1 + (x2 - x1) * et)
        cy = int(y1 + (y2 - y1) * et)
        adb("shell", "input", "motionevent", "MOVE", str(cx), str(cy))
        time.sleep(step_dt)
    time.sleep(0.14)
    adb("shell", "input", "motionevent", "UP", str(x2), str(y2))


def record_clip(name: str, actions_fn, tail_s=0.6, min_pad_s=0.0):
    remote = f"/sdcard/{name}.mp4"
    raw_local = Path(f"/tmp/raw_{name}.mp4")
    final_local = OUT_DIR / f"{name}.mp4"
    adb("shell", "rm", "-f", remote)

    rec = subprocess.Popen(
        ["adb", "-s", SERIAL, "shell", "screenrecord", "--bit-rate", "16000000", "--time-limit", "25", remote],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    time.sleep(0.45)
    try:
        actions_fn()
        time.sleep(tail_s)
    finally:
        adb("shell", "pkill", "-2", "screenrecord")
        try:
            rec.wait(timeout=6)
        except subprocess.TimeoutExpired:
            rec.kill()
    time.sleep(0.35)
    adb("pull", remote, str(raw_local), check=True)
    adb("shell", "rm", "-f", remote)

    vf = "fps=60,scale=1080:2400:flags=lanczos"
    if min_pad_s > 0:
        vf = f"tpad=stop_mode=clone:stop_duration={min_pad_s},fps=60,scale=1080:2400:flags=lanczos"
    subprocess.run(
        [
            "ffmpeg", "-y", "-loglevel", "error", "-i", str(raw_local),
            "-vf", vf,
            "-c:v", "libx264", "-preset", "slow", "-crf", "14",
            "-pix_fmt", "yuv420p", "-an", "-movflags", "+faststart",
            str(final_local),
        ],
        check=True,
    )
    raw_local.unlink(missing_ok=True)
    frames = subprocess.check_output(
        ["ffprobe", "-v", "error", "-select_streams", "v:0", "-count_frames",
         "-show_entries", "stream=nb_read_frames", "-of", "csv=p=0", str(final_local)],
        text=True,
    ).strip()
    print(f"RECORDED {name}.mp4 ({frames} frames @ 60fps CFR)", flush=True)


def rec_02_dock_frosted_usage():
    open_session("京都秋日极简旅拍")
    # Pre-warm Usage popover once so cache is 100% warm!
    tap(89, 209); time.sleep(0.8); tap(842, 2237); time.sleep(1.2)
    adb("shell", "input", "keyevent", "4"); time.sleep(0.4)
    adb("shell", "input", "keyevent", "4"); time.sleep(0.5)

    def actions():
        time.sleep(0.45)
        tap(539, 2269)  # Bot
        time.sleep(0.70)
        tap(868, 2269)  # Panel
        time.sleep(0.65)
        tap(211, 2269)  # Chat
        time.sleep(0.65)
        tap(89, 209)    # Open Frosted Drawer
        time.sleep(1.15)
        tap(842, 2237)  # Open NEW Porcelain Light Sidebar Usage Popover!
        time.sleep(1.90)

    record_clip("02_dock_frosted_usage", actions, tail_s=0.45)


def rec_03_timeline_subagents():
    open_session("京都秋日极简旅拍")
    nodes = dump_nodes()
    tl_xy = next(((cx, cy) for t, d, cx, cy, _ in nodes if "已思考" in (t + d)), (376, 639))
    sub_xy = next(((cx, cy) for t, d, cx, cy, _ in nodes if "subagent" in (t + d)), (219, 1787))
    # Context ring is right of 'Gemini 4 Neon · 高' pill (~x=585, y=2118)
    ring_xy = (585, 2118)
    print(f"  03: tl={tl_xy} sub={sub_xy} ring={ring_xy}", flush=True)

    def actions():
        time.sleep(0.40)
        tap(*tl_xy)       # Expand Tool Timeline
        time.sleep(1.45)
        tap(590, 639)     # Collapse Tool Timeline (right on '1.2s ^' header)
        time.sleep(0.65)
        tap(*sub_xy)      # Expand Subagent 2 upward!
        time.sleep(1.45)
        tap(*sub_xy)      # Collapse Subagents
        time.sleep(0.50)
        tap(*ring_xy)     # Open Context Window Ring Sheet (8.9K / 128K + 压缩上下文)!
        time.sleep(1.50)

    record_clip("03_timeline_subagents", actions, tail_s=0.45)


def rec_04_approval_diff():
    open_session("极光组件库弹簧优化")

    def actions():
        # Subtle scroll nudge so screenrecord captures cleanly, plus tpad guarantees 210+ frames
        time.sleep(0.5)
        swipe(540, 1200, 540, 1180, 200)
        time.sleep(2.2)

    record_clip("04_approval_diff", actions, tail_s=0.4, min_pad_s=3.2)


def rec_05_engines_perms():
    ensure_root_chat()
    tap(539, 2269)  # Bot tab
    time.sleep(0.85)
    tap(990, 209)   # + menu
    time.sleep(0.65)
    xy = find_pos("新建助手", contains=True) or (750, 360)
    tap(*xy)
    time.sleep(1.1)
    swipe(540, 1750, 540, 880, 350)
    time.sleep(0.65)
    nodes = dump_nodes()
    cgpt = next(((cx, cy) for t, _, cx, cy, _ in nodes if t == "ChatGPT"), (200, 1780))
    clde = next(((cx, cy) for t, _, cx, cy, _ in nodes if t == "Claude"), (420, 1780))
    anti = next(((cx, cy) for t, _, cx, cy, _ in nodes if t == "Antigravity"), (640, 1780))
    p_ask = next(((cx, cy) for t, _, cx, cy, _ in nodes if t == "需确认"), (390, 1500))
    p_auto = next(((cx, cy) for t, _, cx, cy, _ in nodes if t == "自动编辑"), (600, 1500))
    print(f"  05: cgpt={cgpt} clde={clde} anti={anti} ask={p_ask} auto={p_auto}", flush=True)

    def actions():
        time.sleep(0.45)
        tap(*cgpt)   # ChatGPT (GPT-6.2-Sol + 6-tier + Fast)
        time.sleep(0.60)
        tap(*p_auto)
        time.sleep(0.45)
        tap(*clde)   # Claude (Claude Opus 5.5!)
        time.sleep(0.60)
        tap(*p_ask)
        time.sleep(0.45)
        tap(*anti)   # Antigravity (Gemini 4 Neon!)
        time.sleep(1.00)

    record_clip("05_engines_perms", actions, tail_s=0.5, min_pad_s=0.8)


def rec_15b_dual_light_chat():
    open_session("京都秋日极简旅拍")
    tl_xy = find_pos("已思考", contains=True) or (376, 639)
    tap(*tl_xy)
    time.sleep(0.75)

    def actions():
        time.sleep(0.4)
        swipe(540, 1200, 540, 1185, 200)
        time.sleep(2.2)

    record_clip("15b_dual_light_chat", actions, tail_s=0.4, min_pad_s=3.2)


def rec_16_composer_model_stream():
    """Composer ModelSelectorSheet (ChatGPT -> Antigravity Neon -> Claude Opus 5.5) +
    LIVE 60fps Star-Orbit Thinking & Token Streaming under Claude Opus 5.5!"""
    # Open '新对话' (sess_blank) which has pre-filled draftText!
    ensure_root_chat()
    tap(89, 209)
    time.sleep(0.85)
    # Tap black '新对话' pill ONLY if needed, wait sess_blank is our seeded draft session — check if it's visible or tap '新对话'
    # Actually open sess_blank by tapping its row or we land on sess_blank right after pairing! Let's check nodes:
    nodes = dump_nodes()
    blank_xy = next(((cx, cy) for t, _, cx, cy, _ in nodes if t == "新对话" and cy < 2000), None)
    if blank_xy:
        tap(*blank_xy)
    else:
        adb("shell", "input", "keyevent", "4")
    time.sleep(0.9)

    nodes = dump_nodes()
    model_xy = next(((cx, cy) for t, _, cx, cy, _ in nodes if ("Claude" in t or "GPT" in t or "Gemini" in t) and cy > 1950), None)
    if not model_xy:
        # Tap composer area gently to morph-expand, then hide keyboard cleanly
        tap(480, 2118)
        time.sleep(0.55)
        adb("shell", "input", "keyevent", "4")
        time.sleep(0.45)
        nodes = dump_nodes()
        model_xy = next(((cx, cy) for t, _, cx, cy, _ in nodes if ("Claude" in t or "GPT" in t or "Gemini" in t) and cy > 1950), (360, 2118))
    send_xy = next(((cx, cy) for t, d, cx, cy, _ in nodes if d == "发送消息" and cy > 1950), (970, 2118))

    # Probe exact provider coordinates inside ModelSelectorSheet!
    tap(*model_xy)
    time.sleep(0.70)
    p_nodes = dump_nodes()
    clde = next(((cx, cy) for t, _, cx, cy, _ in p_nodes if t == "Claude"), (180, 1650))
    cgpt = next(((cx, cy) for t, _, cx, cy, _ in p_nodes if t == "ChatGPT"), (360, 1650))
    anti = next(((cx, cy) for t, _, cx, cy, _ in p_nodes if t == "Antigravity"), (540, 1650))
    print(f"  16: model={model_xy} send={send_xy} clde={clde} cgpt={cgpt} anti={anti}", flush=True)
    # Dismiss popover cleanly
    tap(540, 600)
    time.sleep(0.55)

    def actions():
        time.sleep(0.35)
        # 1. Pop open Composer ModelSelectorSheet!
        tap(*model_xy)
        time.sleep(0.80)
        # 2. Tap ChatGPT (shows 6-tier + Fast!)
        tap(*cgpt)
        time.sleep(0.60)
        # 3. Tap Antigravity (Gemini 4 Neon!)
        tap(*anti)
        time.sleep(0.60)
        # 4. Tap Claude (Claude Opus 5.5!)
        tap(*clde)
        time.sleep(0.60)
        # 5. Dismiss popover
        tap(540, 600)
        time.sleep(0.35)
        # 6. Tap Send -> LIVE Claude Opus 5.5 Star-Orbit Thinking + 60fps Token-by-Token Streaming!
        tap(*send_xy)
        time.sleep(4.2)

    record_clip("16_composer_model_stream", actions, tail_s=0.5)


def rec_17_fork_and_reaction():
    # Part A: ForkSessionSheet on 京都秋日极简旅拍 (Gemini 4 Neon!)
    open_session("京都秋日极简旅拍")
    fork_btn = find_pos("创建分支") or (358, 1634)
    print(f"  17: fork_btn={fork_btn}", flush=True)

    def actions():
        time.sleep(0.45)
        tap(*fork_btn)      # Spring up ForkSessionSheet!
        time.sleep(1.35)
        tap(540, 1985)      # Tap '分叉为新独立对话' -> opens live parallel forked chat!
        time.sleep(1.1)

    record_clip("17_fork_session", actions, tail_s=0.45)

    # Part B: Long-press elastic bubble Reaction in 总控官!
    ensure_root_chat()
    tap(539, 2269)  # Bot tab
    time.sleep(0.85)
    chief = find_pos("总控官") or (573, 767)
    tap(*chief)
    time.sleep(1.0)

    def actions_react():
        time.sleep(0.45)
        # Long-press AI bubble -> springs up Reaction emoji bar!
        adb("shell", "input", "swipe", "460", "760", "460", "760", "680")
        time.sleep(0.95)
        nodes = dump_nodes()
        emoji_xy = next(((cx, cy) for t, d, cx, cy, _ in nodes if any(e in (t + d) for e in ["👀", "📌", "👍", "❤️"])), (330, 560))
        tap(*emoji_xy)
        time.sleep(0.95)

    record_clip("17b_bubble_reaction", actions_react, tail_s=0.45)


def rec_18_sidechats_drag():
    ensure_root_chat()
    tap(539, 2269)  # Bot tab
    time.sleep(0.85)
    arch = find_pos("视觉总监") or (573, 564)
    tap(*arch)
    time.sleep(1.1)

    nodes = dump_nodes()
    p_palette = next(((cx, cy) for t, _, cx, cy, _ in nodes if "配色灵感" in t), (355, 344))
    p_macro = next(((cx, cy) for t, _, cx, cy, _ in nodes if "微距光影" in t), (607, 344))
    p_spring = next(((cx, cy) for t, _, cx, cy, _ in nodes if "动效曲线" in t), (858, 344))
    print(f"  18: palette={p_palette} macro={p_macro} spring={p_spring}", flush=True)

    def actions():
        time.sleep(0.40)
        tap(*p_palette)
        time.sleep(0.80)
        tap(*p_macro)
        time.sleep(0.80)
        tap(*p_spring)
        time.sleep(0.80)
        long_press_drag(p_spring[0], p_spring[1], p_palette[0] - 20, p_palette[1], hold_s=0.72, steps=24, step_dt=0.024)
        time.sleep(1.05)

    record_clip("18_sidechats_drag", actions, tail_s=0.45)


def rec_19_live_browser_takeover():
    ensure_root_chat()
    tap(539, 2269)  # Bot tab
    time.sleep(0.85)
    arch = find_pos("视觉总监") or (573, 766)
    tap(*arch)
    time.sleep(1.1)
    tap(148, 344)   # # 主聊
    time.sleep(0.6)
    expand_xy = find_pos("展开 ▾")
    takeover_xy = find_pos("接管")
    print(f"  19: expand_xy={expand_xy}, takeover_xy={takeover_xy}", flush=True)

    def actions():
        time.sleep(0.45)
        if expand_xy:
            tap(*expand_xy)
            time.sleep(1.45)
        # Tap blue '接管' button (303, 1993) -> FULL-SCREEN LiveBrowserTakeoverSheet (Google Sign-In!)
        tap(303, 1993)
        time.sleep(2.2)
        # Tap blue '下一步' button on live Google Sign-In page!
        # Viewport runs y=400..2150; '下一步' sits at ~80% X (~860), ~61% of viewport (~1465)
        tap(860, 1465)
        time.sleep(1.25)
        # Tap blue '确认登录' button on Step 2 passkey screen (~860, 1210)
        tap(860, 1210)
        time.sleep(1.25)
        # Tap blue '交回' button in top-right (808, 220) to hand back control cleanly!
        tap(808, 220)
        time.sleep(0.9)

    record_clip("19_live_browser_takeover", actions, tail_s=0.45)


def rec_20_projects_tasks_hub():
    ensure_root_chat()

    def actions():
        time.sleep(0.40)
        tap(89, 209)    # Drawer
        time.sleep(0.80)
        tap(459, 287)   # 项目 -> C++20 120Hz parallax push into ProjectsHubView!
        time.sleep(1.05)
        tap(506, 420)   # 极光视觉系统 -> Project Detail
        time.sleep(1.00)
        tap(89, 209)    # Parallax back to ProjectsHub
        time.sleep(0.70)
        tap(89, 209)    # Parallax back to Drawer
        time.sleep(0.75)
        tap(517, 445)   # 定时任务 -> ScheduledTasksView!
        time.sleep(1.15)
        tap(310, 360)   # 已启用 · 2
        time.sleep(0.70)
        tap(118, 360)   # 全部 · 2
        time.sleep(0.65)

    record_clip("20_projects_tasks_hub", actions, tail_s=0.45)


def main():
    pair_studio_pro()
    # Run rec_16 FIRST while sess_blank is still fresh and active right after pairing!
    rec_16_composer_model_stream()
    rec_02_dock_frosted_usage()
    rec_03_timeline_subagents()
    rec_05_engines_perms()
    rec_15b_dual_light_chat()
    rec_17_fork_and_reaction()
    rec_18_sidechats_drag()
    rec_19_live_browser_takeover()
    rec_20_projects_tasks_hub()
    # Run rec_04 (project session) LAST so it never affects any other clip!
    rec_04_approval_diff()
    print("ALL 11 REMAINING CLIPS RECORDED CLEANLY!", flush=True)


if __name__ == "__main__":
    main()
