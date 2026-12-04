#!/usr/bin/env python3
"""Records all 7 brand-new 60fps clips + re-records the 6 clips that previously showed DeepSeek
so the ENTIRE 76s 25-feature Ultimate Promo has:
  - ZERO DeepSeek anywhere (exclusively Gemini 4 Neon / Claude Opus 5.5 / GPT-6.2-Sol!)
  - Real Google Account Sign-In Live Browser Takeover (@ 5ms USB in headless Chrome!)
  - Composer ModelSelectorSheet + Live Claude Opus 5.5 Star-Orbit Thinking & Token Streaming
  - Side Chats Switching + 60fps Drag Reorder, ForkSessionSheet, Bubble Reaction,
    Projects Hub + Scheduled Tasks Parallax, Rich Media Image Preview + Realtime Voice Studio!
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
    time.sleep(2.6)
    print("Paired Studio Pro (ZERO DeepSeek) cleanly!", flush=True)


def restart_app():
    adb("shell", "am", "force-stop", "com.nexusai.app")
    time.sleep(0.35)
    adb("shell", "am", "start", "-n", "com.nexusai.app/.MainActivity")
    time.sleep(2.2)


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


def find_pos(label, contains=False):
    for txt, desc, cx, cy, _ in dump_nodes():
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


def record_clip(name: str, actions_fn, tail_s=0.55):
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

    subprocess.run(
        [
            "ffmpeg", "-y", "-loglevel", "error", "-i", str(raw_local),
            "-vf", "fps=60,scale=1080:2400:flags=lanczos",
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


def open_session(title: str):
    tap(89, 209)  # Drawer
    time.sleep(0.85)
    xy = find_pos(title)
    if xy:
        tap(*xy)
        time.sleep(1.0)
        return True
    print(f"  WARN: session {title!r} not found in drawer!", flush=True)
    return False


# --- A. RE-RECORDED ZERO-DEEPSEEK CLIPS ---

def rec_02_dock_frosted_usage():
    """Borderless Kinetic Dock -> Frosted Drawer -> NEW Porcelain Light Sidebar Usage (ZERO DeepSeek!)."""
    restart_app()
    open_session("京都秋日极简旅拍")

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
        tap(842, 2237)  # Open NEW Sidebar Usage Popover!
        time.sleep(1.85)

    record_clip("02_dock_frosted_usage", actions, tail_s=0.45)


def rec_03_timeline_subagents():
    """Tool Timeline Expand -> Subagents Track -> Context Window Ring (Gemini 4 Neon, ZERO DeepSeek!)."""
    restart_app()
    open_session("京都秋日极简旅拍")
    nodes = dump_nodes()
    tl_xy = next(((cx, cy) for t, d, cx, cy, _ in nodes if "已思考" in (t + d)), (376, 639))
    sub_xy = next(((cx, cy) for t, d, cx, cy, _ in nodes if "subagent" in (t + d)), (219, 1787))
    # Context ring is just right of model pill on bottom composer row (y~2118)
    ring_xy = (650, 2118)
    for t, d, cx, cy, (x1, y1, x2, y2) in nodes:
        if "Gemini" in t and cy > 1950:
            ring_xy = (x2 + 65, cy)
    print(f"  03: tl={tl_xy} sub={sub_xy} ring={ring_xy}", flush=True)

    def actions():
        time.sleep(0.45)
        tap(*tl_xy)      # Expand Tool Timeline
        time.sleep(1.35)
        tap(*tl_xy)      # Collapse cleanly
        time.sleep(0.55)
        tap(*sub_xy)     # Expand Subagent 2 upward!
        time.sleep(1.45)
        tap(*sub_xy)     # Collapse Subagents
        time.sleep(0.45)
        tap(*ring_xy)    # Open Context Window Ring Sheet (8.9K / 128K + 压缩上下文)!
        time.sleep(1.45)

    record_clip("03_timeline_subagents", actions, tail_s=0.45)


def rec_04_approval_diff():
    """Permission Approval Card (已批准) + Code Diff (+24 -8) under Claude Opus 5.5!"""
    restart_app()
    open_session("极光组件库弹簧优化")

    def actions():
        time.sleep(2.4)

    record_clip("04_approval_diff", actions, tail_s=0.5)


def rec_05_engines_perms():
    """Multi-Engine + 6-Tier Reasoning + Fast + 4-Tier Permissions (ChatGPT -> Claude Opus 5.5 -> Antigravity Neon, ZERO DeepSeek!)."""
    restart_app()
    tap(539, 2269)  # Bot tab
    time.sleep(0.8)
    tap(990, 209)   # + New Bot menu
    time.sleep(0.6)
    xy = find_pos("新建助手", contains=True) or (750, 360)
    tap(*xy)
    time.sleep(1.0)
    # Scroll down so 模型与权限 card is perfectly framed
    swipe(540, 1750, 540, 900, 350)
    time.sleep(0.6)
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
        time.sleep(0.55)
        tap(*p_auto) # 自动编辑
        time.sleep(0.45)
        tap(*clde)   # Claude (Claude Opus 5.5!)
        time.sleep(0.55)
        tap(*p_ask)  # 需确认
        time.sleep(0.45)
        tap(*anti)   # Antigravity (Gemini 4 Neon!)
        time.sleep(0.95)

    record_clip("05_engines_perms", actions, tail_s=0.5)


def rec_15b_dual_light_chat():
    """Clean Light Chat clip (Gemini 4 Neon Timeline expanded) for Dual-Phone Hero Left Screen!"""
    restart_app()
    open_session("京都秋日极简旅拍")
    tl_xy = find_pos("已思考", contains=True) or (376, 639)
    tap(*tl_xy)
    time.sleep(0.7)

    def actions():
        time.sleep(2.6)

    record_clip("15b_dual_light_chat", actions, tail_s=0.45)


# --- B. 7 BRAND-NEW 60FPS FEATURE CLIPS ---

def rec_16_composer_model_stream():
    """Composer ModelSelectorSheet Popover (ChatGPT -> Antigravity Neon -> Claude Opus 5.5) +
    LIVE 60fps Star-Orbit Thinking & Token Streaming under Claude Opus 5.5!"""
    restart_app()
    # We land on sess_blank which has draftText pre-filled + Claude Opus 5.5!
    nodes = dump_nodes()
    model_xy = next(((cx, cy) for t, _, cx, cy, _ in nodes if ("Claude" in t or "GPT" in t or "Gemini" in t) and cy > 1950), (420, 2118))
    send_xy = next(((cx, cy) for t, d, cx, cy, _ in nodes if d == "发送消息" and cy > 1950), (970, 2118))

    # Probe provider positions inside ModelSelectorSheet once then dismiss
    tap(*model_xy)
    time.sleep(0.6)
    p_nodes = dump_nodes()
    cgpt = next(((cx, cy) for t, _, cx, cy, _ in p_nodes if t == "ChatGPT"), (180, 1650))
    anti = next(((cx, cy) for t, _, cx, cy, _ in p_nodes if t == "Antigravity"), (360, 1650))
    clde = next(((cx, cy) for t, _, cx, cy, _ in p_nodes if t == "Claude"), (540, 1650))
    print(f"  16: model={model_xy} send={send_xy} cgpt={cgpt} anti={anti} clde={clde}", flush=True)
    adb("shell", "input", "keyevent", "4")
    time.sleep(0.5)

    def actions():
        time.sleep(0.35)
        # 1. Open Composer ModelSelectorSheet right above composer!
        tap(*model_xy)
        time.sleep(0.75)
        # 2. Tap ChatGPT (6-tier + Fast)
        tap(*cgpt)
        time.sleep(0.55)
        # 3. Tap Antigravity (Gemini 4 Neon!)
        tap(*anti)
        time.sleep(0.55)
        # 4. Tap Claude (Claude Opus 5.5!)
        tap(*clde)
        time.sleep(0.55)
        # 5. Dismiss popover cleanly
        tap(540, 600)
        time.sleep(0.35)
        # 6. Tap Send -> LIVE Claude Opus 5.5 Star-Orbit Thinking + 60fps Token Streaming!
        tap(*send_xy)
        time.sleep(4.2)

    record_clip("16_composer_model_stream", actions, tail_s=0.5)


def rec_17_fork_and_reaction():
    """ForkSessionSheet Parallel Branching + Elastic Long-Press Bubble Reaction!"""
    restart_app()
    open_session("京都秋日极简旅拍")
    fork_btn = find_pos("创建分支") or (358, 1634)
    print(f"  17: fork_btn={fork_btn}", flush=True)

    def actions():
        time.sleep(0.45)
        tap(*fork_btn)
        time.sleep(1.35)
        tap(540, 1985)  # 分叉为新独立对话
        time.sleep(1.0)

    record_clip("17_fork_session", actions, tail_s=0.4)

    # Elastic Bubble Long-Press Reaction in 总控官!
    restart_app()
    tap(539, 2269)
    time.sleep(0.8)
    chief = find_pos("总控官") or (573, 565)
    tap(*chief)
    time.sleep(1.0)

    def actions_react():
        time.sleep(0.4)
        adb("shell", "input", "swipe", "460", "760", "460", "760", "650")
        time.sleep(0.85)
        nodes = dump_nodes()
        emoji_xy = next(((cx, cy) for t, d, cx, cy, _ in nodes if any(e in (t + d) for e in ["👀", "📌", "👍", "❤️"])), (350, 560))
        tap(*emoji_xy)
        time.sleep(0.85)

    record_clip("17b_bubble_reaction", actions_react, tail_s=0.4)


def rec_18_sidechats_drag():
    """Single-Bot Top Side Chats Switching + Smooth 60fps Long-Press Drag Reorder!"""
    restart_app()
    tap(539, 2269)
    time.sleep(0.8)
    arch = find_pos("视觉总监") or (573, 766)
    tap(*arch)
    time.sleep(1.1)

    nodes = dump_nodes()
    p_palette = next(((cx, cy) for t, _, cx, cy, _ in nodes if "配色灵感" in t), (355, 344))
    p_macro = next(((cx, cy) for t, _, cx, cy, _ in nodes if "微距光影" in t), (607, 344))
    p_spring = next(((cx, cy) for t, _, cx, cy, _ in nodes if "动效曲线" in t), (858, 344))
    print(f"  18: palette={p_palette} macro={p_macro} spring={p_spring}", flush=True)

    def actions():
        time.sleep(0.4)
        tap(*p_palette)
        time.sleep(0.8)
        tap(*p_macro)
        time.sleep(0.8)
        tap(*p_spring)
        time.sleep(0.8)
        long_press_drag(p_spring[0], p_spring[1], p_palette[0] - 20, p_palette[1], hold_s=0.72, steps=24, step_dt=0.024)
        time.sleep(1.0)

    record_clip("18_sidechats_drag", actions, tail_s=0.45)


def rec_19_live_browser_takeover():
    """Google Account Sign-In Live Browser Takeover (Real Headless Chrome @ 5ms USB)!"""
    restart_app()
    tap(539, 2269)
    time.sleep(0.8)
    arch = find_pos("视觉总监") or (573, 766)
    tap(*arch)
    time.sleep(1.1)
    tap(148, 344)  # Ensure # 主聊
    time.sleep(0.5)
    expand_xy = find_pos("展开 ▾")
    print(f"  19: expand_xy={expand_xy}", flush=True)

    def actions():
        time.sleep(0.4)
        if expand_xy:
            tap(*expand_xy)
            time.sleep(1.45)
        # Tap blue '接管' button -> launches FULL-SCREEN LiveBrowserTakeoverSheet (Google Sign-In!)
        tap(303, 1993)
        time.sleep(2.1)
        # Tap blue '下一步' button on live Google Sign-In page (~81% X, ~61% of viewport y=420..2100 -> ~840, 1445)
        tap(840, 1445)
        time.sleep(1.2)
        # Tap blue '确认登录' button on Step 2 passkey screen (~840, 1230)
        tap(840, 1230)
        time.sleep(1.2)
        # Tap blue '交回' button in top-right (808, 220) to hand back control cleanly!
        tap(808, 220)
        time.sleep(0.85)

    record_clip("19_live_browser_takeover", actions, tail_s=0.45)


def rec_20_projects_tasks_hub():
    """Projects Hub -> Project Detail -> C++20 120Hz Parallax Back -> Scheduled Tasks (Linked Sessions)!"""
    restart_app()

    def actions():
        time.sleep(0.35)
        tap(89, 209)    # Drawer
        time.sleep(0.75)
        tap(459, 287)   # 项目 -> C++20 parallax push
        time.sleep(1.0)
        tap(506, 420)   # 极光视觉系统 -> Project Detail
        time.sleep(0.95)
        tap(89, 209)    # Parallax back
        time.sleep(0.65)
        tap(89, 209)    # Parallax back to Drawer
        time.sleep(0.70)
        tap(517, 445)   # 定时任务 -> ScheduledTasksView
        time.sleep(1.1)
        tap(310, 360)   # 已启用 · 2
        time.sleep(0.7)
        tap(118, 360)   # 全部 · 2
        time.sleep(0.6)

    record_clip("20_projects_tasks_hub", actions, tail_s=0.45)


def rec_21_voice_media_preview():
    """Rich Media Native Full-Screen Image Preview + Realtime Duplex Voice Studio!"""
    restart_app()
    open_session("秋季发布会视觉提案")

    def actions():
        time.sleep(0.45)
        tap(790, 500)   # Aura_One_Keynote_Visual.jpg -> native full-screen image viewer!
        time.sleep(1.5)
        tap(978, 222)   # Close full-screen viewer
        time.sleep(0.65)
        tap(868, 2269)  # Panel tab
        time.sleep(0.75)
        tap(795, 1345)  # 实时语音 -> Realtime Duplex Voice Studio!
        time.sleep(1.05)
        tap(540, 745)   # 开始语音对话
        time.sleep(1.05)

    record_clip("21_voice_media_preview", actions, tail_s=0.45)


def rec_15a_theme_flip_dark_usage():
    """Live Porcelain -> Obsidian Flip + Dark Smoked Frosted Drawer + Dark NEW Sidebar Usage (ZERO DeepSeek!).
    Run LAST because it switches the app into Obsidian Dark Mode!
    """
    restart_app()
    tap(868, 2269)  # Panel tab (clean Porcelain Light)
    time.sleep(0.9)

    def actions():
        time.sleep(1.05)
        tap(985, 209)   # Top-right Moon icon -> LIVE Porcelain -> Obsidian Dark flip!
        time.sleep(1.25)
        tap(89, 209)    # Open Dark Smoked Frosted Drawer
        time.sleep(0.95)
        tap(842, 2237)  # Open Dark NEW Sidebar Usage Popover!
        time.sleep(1.75)

    record_clip("15a_theme_flip_dark_usage", actions, tail_s=0.45)


def main():
    pair_studio_pro()
    # Record Light clips first, then Dark Flip clip last!
    rec_02_dock_frosted_usage()
    rec_03_timeline_subagents()
    rec_04_approval_diff()
    rec_05_engines_perms()
    rec_15b_dual_light_chat()
    rec_16_composer_model_stream()
    rec_17_fork_and_reaction()
    rec_18_sidechats_drag()
    rec_19_live_browser_takeover()
    rec_20_projects_tasks_hub()
    rec_21_voice_media_preview()
    rec_15a_theme_flip_dark_usage()
    print("ALL 13 ZERO-DEEPSEEK CLIPS RECORDED CLEANLY!", flush=True)


if __name__ == "__main__":
    main()
