#!/usr/bin/env python3
"""Records 100% real 60fps screen recordings of Milo Android running live on Pixel 7 emulator,
normalizes each clip to frame-accurate CFR 60fps H.264, and saves metadata + inspection frames.
"""

import json
import subprocess
import time
from pathlib import Path

OUT_DIR = Path(__file__).resolve().parents[1] / "public" / "clips"
INSPECT_DIR = Path("/tmp/milo_clip_check")


SERIAL = "emulator-5554"


def adb(*args, check=True):
    return subprocess.run(["adb", "-s", SERIAL, *args], capture_output=True, text=True, check=check)


def tap(x: int, y: int, wait: float = 0.0):
    adb("shell", "input", "tap", str(x), str(y))
    if wait > 0:
        time.sleep(wait)


def swipe(x1: int, y1: int, x2: int, y2: int, dur_ms: int = 380, wait: float = 0.0):
    adb("shell", "input", "swipe", str(x1), str(y1), str(x2), str(y2), str(dur_ms))
    if wait > 0:
        time.sleep(wait)


def dragdrop(x1: int, y1: int, x2: int, y2: int, dur_ms: int = 1100, wait: float = 0.0):
    adb("shell", "input", "draganddrop", str(x1), str(y1), str(x2), str(y2), str(dur_ms))
    if wait > 0:
        time.sleep(wait)


def back(wait: float = 0.45):
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    if wait > 0:
        time.sleep(wait)


def setup_clean_bar():
    adb("shell", "settings", "put", "global", "sysui_demo_allowed", "1")
    adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "enter")
    adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "clock", "-e", "hhmm", "0941")
    adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "network",
        "-e", "wifi", "show", "-e", "level", "4", "-e", "fully", "true", "-e", "mobile", "hide")
    adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "battery",
        "-e", "level", "100", "-e", "plugged", "false")
    adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "notifications",
        "-e", "visible", "false")


def record_clip(name: str, actions_fn):
    remote = f"/sdcard/{name}.mp4"
    raw_local = Path(f"/tmp/{name}_raw.mp4")
    final_local = OUT_DIR / f"{name}.mp4"
    adb("shell", "rm", "-f", remote, check=False)

    proc = subprocess.Popen(
        ["adb", "-s", SERIAL, "shell", "screenrecord", "--bit-rate", "24000000", "--time-limit", "18", remote],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
    )
    t0 = time.monotonic()
    time.sleep(0.45)  # Warm up encoder so start frames are never black
    events = []

    def mark(label: str):
        events.append({"label": label, "t": round(time.monotonic() - t0, 3)})

    try:
        actions_fn(mark)
    finally:
        time.sleep(0.45)
        # Gracefully stop screenrecord on device via SIGINT so moov atom writes cleanly!
        adb("shell", "pkill", "-2", "screenrecord", check=False)
        try:
            proc.wait(timeout=6)
        except subprocess.TimeoutExpired:
            proc.kill()
        time.sleep(0.4)

    adb("pull", remote, str(raw_local))
    adb("shell", "rm", "-f", remote, check=False)

    # Normalize to crisp CFR 60fps H.264 with frequent keyframes (g=15) for instant Remotion seeking
    subprocess.run(
        [
            "ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
            "-i", str(raw_local),
            "-vf", "fps=60",
            "-c:v", "libx264", "-preset", "fast", "-crf", "15",
            "-pix_fmt", "yuv420p", "-g", "15", "-an",
            str(final_local),
        ],
        check=True,
    )
    raw_local.unlink(missing_ok=True)

    # Probe exact duration
    probe = subprocess.check_output(
        ["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", str(final_local)],
        text=True,
    ).strip()
    dur = float(probe)

    # Save midpoint inspection PNG
    INSPECT_DIR.mkdir(parents=True, exist_ok=True)
    subprocess.run(
        [
            "ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
            "-ss", f"{dur * 0.55:.2f}", "-i", str(final_local),
            "-frames:v", "1", str(INSPECT_DIR / f"{name}.png"),
        ],
        check=True,
    )
    print(f"Recorded {name}.mp4: {dur:.2f}s | events={events}")
    return {"file": f"clips/{name}.mp4", "duration": round(dur, 3), "events": events}


def main():
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    setup_clean_bar()

    # Ensure Milo is foreground and unpin '绘画' from our test earlier if pinned
    adb("shell", "am", "start", "-n", "com.nexusai.app/.MainActivity")
    time.sleep(0.9)
    # Go to Panel tab (currently 4 tabs -> Panel is tab 3 at x=640, y=2235; or if 3 tabs, x=860)
    # Tap 已固定 badge at (425, 1880) if on Panel tab to reset dock to clean 3 tabs!
    tap(640, 2235, 0.5)
    tap(425, 1880, 0.6)
    # Confirm we're on 3-tab dock by tapping Panel (860, 2235)
    tap(860, 2235, 0.5)

    meta = {}

    # -------------------------------------------------------------------------
    # CLIP 1: Chat Tab — Real Markdown + Drawer + Floating Morph '+' Popover
    # -------------------------------------------------------------------------
    tap(220, 2235, 0.7)  # Switch to Chat tab (Porcelain Light)
    def rec_chat_drawer(mark):
        mark("chat_scroll_start")
        swipe(540, 1450, 540, 880, 420, 0.35)
        swipe(540, 920, 540, 1480, 420, 0.35)
        mark("plus_open")
        tap(106, 2060, 1.05)       # Open floating '+' popover & expose Model pill!
        mark("plus_close")
        back(0.5)
        mark("drawer_open")
        tap(88, 210, 1.1)          # Open full-screen push drawer
        mark("drawer_close")
        tap(960, 600, 0.5)         # Spring drawer closed
    meta["01_chat_morph"] = record_clip("01_chat_morph", rec_chat_drawer)

    # -------------------------------------------------------------------------
    # CLIP 2: Real 4-Engine + 4-Tier Permission + 4-Depth Selector (Create Bot)
    # -------------------------------------------------------------------------
    tap(540, 2235, 0.6)  # Bot tab
    tap(985, 215, 0.5)   # '+'
    tap(680, 365, 0.8)   # '创建助手' (Porcelain Light, zero keyboard!)
    def rec_engines_perms(mark):
        mark("role_chief")
        tap(760, 1245, 0.55)       # Switch role: 专职队友 -> 幕僚长
        mark("perm_confirm")
        tap(390, 1515, 0.42)       # Permission: 需确认
        mark("perm_auto")
        tap(620, 1515, 0.42)       # Permission: 自动编辑
        mark("perm_confirm2")
        tap(390, 1515, 0.45)       # Back to 需确认
        mark("eng_claude")
        tap(190, 1795, 0.55)       # Engine: Claude
        mark("eng_chatgpt")
        tap(415, 1795, 0.55)       # Engine: ChatGPT
        mark("eng_antigravity")
        tap(650, 1795, 0.55)       # Engine: Antigravity
        mark("eng_deepseek")
        tap(880, 1795, 0.55)       # Engine: DeepSeek
        mark("eng_antigravity2")
        tap(650, 1795, 0.45)       # Back to Antigravity
    meta["02_engines_perms"] = record_clip("02_engines_perms", rec_engines_perms)

    # -------------------------------------------------------------------------
    # CLIP 3: Real 50-Grokbot Avatar Zoo Picker (Blinking Vinyl Mascots!)
    # -------------------------------------------------------------------------
    tap(175, 435, 0.7)   # Open '选择助手头像' 50-Grokbot Zoo sheet!
    def rec_grokbot_zoo(mark):
        # Rhythmic taps across iconic animals in 5x5 grid
        animals = [
            ("fox", 145, 1260),
            ("bunny", 342, 1260),
            ("cat", 738, 1260),
            ("panda", 935, 1260),
            ("axolotl", 145, 1950),
            ("octopus", 540, 1950),
            ("owl", 145, 2190),
        ]
        for label, ax, ay in animals:
            mark(f"bot_{label}")
            tap(ax, ay, 0.42)
        # Tap 3 vivid matte color swatches (y=960)
        for cname, cx in [("violet", 180), ("emerald", 280), ("coral", 375)]:
            mark(f"color_{cname}")
            tap(cx, 960, 0.38)
        # Smooth scroll down through the remaining 50 animals
        mark("zoo_scroll")
        swipe(540, 2000, 540, 1180, 550, 0.5)
    meta["03_grokbot_zoo"] = record_clip("03_grokbot_zoo", rec_grokbot_zoo)

    # Close Zoo sheet & Create Bot screen cleanly back to Bot tab
    tap(968, 540, 0.45)
    tap(88, 210, 0.6)

    # -------------------------------------------------------------------------
    # CLIP 4: ★ Bot Tab + Contacts A-Z + PULL-DOWN DARK MINI-PROGRAMS + Open Sheet!
    # -------------------------------------------------------------------------
    tap(420, 215, 0.5)  # Ensure on '消息' sub-tab
    def rec_bot_miniprograms(mark):
        time.sleep(0.45)           # Show populated Bots (幕僚长, 架构师, PR审查官, 全栈工程师)
        mark("contacts_tab")
        tap(660, 215, 0.95)        # Switch to '联系人' A-Z Pinyin directory
        mark("messages_tab")
        tap(420, 215, 0.65)        # Back to '消息'
        mark("pulldown_miniprograms")
        swipe(540, 480, 540, 1750, 620, 1.25)  # ★ Silky pull-down revealing Dark Mini-Programs!
        mark("open_prompt_studio")
        tap(165, 360, 1.35)        # Open '提示词工坊' spring modal bottom sheet (11318.jpg vibe!)
        mark("close_prompt_studio")
        back(0.55)                 # Close modal
    meta["04_bot_miniprograms"] = record_clip("04_bot_miniprograms", rec_bot_miniprograms)

    # Make sure mini-program shelf is closed before moving to Panel
    swipe(540, 1650, 540, 500, 280, 0.5)

    # -------------------------------------------------------------------------
    # CLIP 5: ★ Panel Tab + PULL-DOWN DARK PLUGINS VAULT + Live Toggle Flips!
    # -------------------------------------------------------------------------
    tap(860, 2235, 0.7)  # Switch to Panel Tab (Porcelain Light, 77% · 3/3 Online!)
    def rec_panel_plugins(mark):
        time.sleep(0.65)           # Show Quiet Luxury Bento Panel (77% Hero Card, Mini-Programs, Pin Tiles)
        mark("pulldown_plugins")
        swipe(540, 480, 540, 1780, 620, 0.85)  # ★ Silky pull-down revealing Dark Plugin Vault!
        mark("toggle_notion_on")
        tap(935, 705, 0.65)        # Flip 'Notion 同步' switch ON -> glowing emerald!
        mark("toggle_browser_on")
        tap(935, 1105, 0.65)       # Flip '网页浏览' switch ON -> glowing emerald!
        mark("toggle_memory_on")
        tap(935, 1505, 0.75)       # Flip '长期记忆' switch ON!
        mark("close_plugins")
        swipe(540, 1850, 540, 520, 380, 0.55)  # Spring vault cleanly shut!
    meta["05_panel_plugins"] = record_clip("05_panel_plugins", rec_panel_plugins)

    # -------------------------------------------------------------------------
    # CLIP 6: ★ Real Tibo Drag-and-Drop Pin to Liquid Glass Bottom Dock!
    # -------------------------------------------------------------------------
    def rec_tibo_drag(mark):
        time.sleep(0.5)
        mark("tibo_drag_start")
        dragdrop(280, 1920, 860, 2235, 1150, 0.0)  # Long-press '绘画' and drag straight into Dock!
        mark("tibo_snapped")
        time.sleep(1.35)           # Showcase '已将「绘画」固定到底栏第 4 格' + 4-item Liquid Glass Dock!
        mark("open_pinned_drawing")
        tap(860, 2235, 1.1)        # Tap newly pinned '绘画' tab on Dock!
    meta["06_tibo_drag"] = record_clip("06_tibo_drag", rec_tibo_drag)

    # Return to Panel Tab (tab 3 = x=640 when 4 tabs) and unpin '绘画' for clean theme flip!
    tap(640, 2235, 0.5)
    tap(425, 1880, 0.6)

    # -------------------------------------------------------------------------
    # CLIP 7: ★ Real Live Porcelain Light <-> Obsidian Dark Theme Toggle & Dark Showcase!
    # -------------------------------------------------------------------------
    tap(860, 2235, 0.6)  # Panel Tab (Porcelain Light)
    def rec_theme_flip(mark):
        time.sleep(0.45)
        mark("flip_to_dark")
        tap(980, 285, 0.95)        # ★ Live tap '☾' -> Instant Obsidian Dark Mode!
        mark("dark_panel_to_bot")
        tap(540, 2235, 0.8)        # Switch to Bot Tab in Obsidian Dark!
        mark("dark_bot_miniprograms")
        swipe(540, 480, 540, 1750, 520, 0.95)  # Pull-down Mini-Programs in Obsidian Dark!
        mark("dark_to_chat")
        tap(220, 2235, 0.95)       # Switch to Chat Tab in Obsidian Dark!
        mark("back_to_panel_light")
        tap(860, 2235, 0.65)
        tap(980, 285, 0.85)        # Flip right back to Porcelain Light!
    meta["07_theme_flip"] = record_clip("07_theme_flip", rec_theme_flip)

    (OUT_DIR / "clips_meta.json").write_text(json.dumps(meta, indent=2), encoding="utf-8")
    print("ALL 7 REAL CLIPS RECORDED SUCCESSFULLY!")


if __name__ == "__main__":
    main()
