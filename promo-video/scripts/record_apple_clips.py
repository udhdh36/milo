#!/usr/bin/env python3
"""Records 100% genuine 60fps (1080x2400) live clips of Milo Android v2.35.7
on Pixel 7 emulator with 100% fictional creative-studio demo content.
Outputs frame-exact CFR 60fps H.264 clips to promo-video/public/clips_apple/
and exact gesture timestamps to clips_meta.json for millisecond-tight audio/video sync.
"""

import json
import subprocess
import time
from pathlib import Path

SERIAL = "emulator-5554"
OUT_DIR = Path(__file__).resolve().parents[1] / "public" / "clips_apple"
INSPECT_DIR = Path("/tmp/milo_apple_clips_check")


def adb(*args, check=True):
    return subprocess.run(["adb", "-s", SERIAL, *args], capture_output=True, text=True, check=check)


def tap(x: int, y: int, wait: float = 0.0):
    adb("shell", "input", "tap", str(x), str(y))
    if wait > 0:
        time.sleep(wait)


def swipe(x1: int, y1: int, x2: int, y2: int, dur_ms: int = 420, wait: float = 0.0):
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


def record_clip(name: str, actions_fn, max_sec: int = 16):
    remote = f"/sdcard/{name}.mp4"
    raw_local = Path(f"/tmp/{name}_raw.mp4")
    final_local = OUT_DIR / f"{name}.mp4"
    adb("shell", "rm", "-f", remote, check=False)

    proc = subprocess.Popen(
        ["adb", "-s", SERIAL, "shell", "screenrecord", "--bit-rate", "28000000", "--time-limit", str(max_sec), remote],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
    )
    t0 = time.monotonic()
    time.sleep(0.50)  # Let encoder settle cleanly so frame 0 is crystal crisp
    events = []

    def mark(label: str):
        events.append({"label": label, "t": round(time.monotonic() - t0, 3)})

    try:
        actions_fn(mark)
    finally:
        time.sleep(0.55)
        adb("shell", "pkill", "-2", "screenrecord", check=False)
        try:
            proc.wait(timeout=6)
        except subprocess.TimeoutExpired:
            proc.kill()
        time.sleep(0.45)

    adb("pull", remote, str(raw_local))
    adb("shell", "rm", "-f", remote, check=False)

    # Convert to frame-accurate CFR 60fps H.264 with frequent keyframes (g=12) for instant 1:1 Remotion playback
    subprocess.run(
        [
            "ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
            "-i", str(raw_local),
            "-vf", "fps=60",
            "-c:v", "libx264", "-preset", "fast", "-crf", "14",
            "-pix_fmt", "yuv420p", "-g", "12", "-an",
            str(final_local),
        ],
        check=True,
    )
    raw_local.unlink(missing_ok=True)

    probe = subprocess.check_output(
        ["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", str(final_local)],
        text=True,
    ).strip()
    dur = float(probe)

    # Save 3 evenly spaced inspection frames for visual QA!
    INSPECT_DIR.mkdir(parents=True, exist_ok=True)
    for tag, frac in [("start", 0.12), ("mid", 0.52), ("end", 0.85)]:
        subprocess.run(
            [
                "ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
                "-ss", f"{dur * frac:.2f}", "-i", str(final_local),
                "-frames:v", "1", str(INSPECT_DIR / f"{name}_{tag}.png"),
            ],
            check=True,
        )
    print(f"Recorded {name}.mp4: {dur:.2f}s | events={events}", flush=True)
    return {"file": f"clips_apple/{name}.mp4", "duration": round(dur, 3), "events": events}


def ensure_on_kyoto_chat():
    adb("shell", "am", "start", "-n", "com.nexusai.app/.MainActivity")
    time.sleep(0.8)
    tap(215, 2265, 0.5)  # Chat tab
    # Make sure Kyoto chat is selected via drawer
    tap(88, 210, 0.7)
    tap(540, 880, 0.7)   # 京都秋日极简旅拍


def main():
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    setup_clean_bar()
    ensure_on_kyoto_chat()
    time.sleep(1.5)  # Let any connection toast fade out cleanly!

    meta = {}

    # -------------------------------------------------------------------------
    # CLIP 01: Borderless Kinetic Stretching Dock + Full-Screen Frosted-Glass Drawer Morph!
    # -------------------------------------------------------------------------
    def rec_01(mark):
        time.sleep(0.35)
        mark("dock_to_bot")
        tap(540, 2265, 0.72)    # Stretch glide -> Bot tab
        mark("dock_to_panel")
        tap(865, 2265, 0.72)    # Stretch glide -> Panel tab
        mark("dock_to_chat")
        tap(215, 2265, 0.72)    # Long sweep glide -> Chat tab!
        mark("drawer_open")
        tap(88, 210, 1.35)      # Full-Screen Frosted-Glass Overlay Sidebar glides smoothly open!
        mark("drawer_pick_motion")
        tap(540, 1180, 1.05)    # Tap '极光音乐 App 弹簧动效' -> frosted glass dissolves into clean Kotlin spring chat!
    meta["01_dock_drawer_silk"] = record_clip("01_dock_drawer_silk", rec_01)

    # Return to Kyoto chat cleanly
    tap(88, 210, 0.65)
    tap(540, 880, 0.75)

    # -------------------------------------------------------------------------
    # CLIP 02a: Redesigned Tool Timeline Spring Expand & Smooth Scroll!
    # -------------------------------------------------------------------------
    def rec_02a(mark):
        time.sleep(0.45)
        mark("timeline_expand")
        tap(500, 640, 1.35)     # Spring-expand Reasoning Trace + 3 crisp tool steps!
        mark("scroll_down")
        swipe(540, 1750, 540, 1150, 520, 0.85)
        mark("timeline_collapse")
        tap(500, 640, 0.45)     # Clean spring collapse
    meta["02a_tool_timeline"] = record_clip("02a_tool_timeline", rec_02a)

    # -------------------------------------------------------------------------
    # CLIP 02b: Multi-Engine & 4-Tier Permission Switcher (120 BPM Beat Cadence!)
    # -------------------------------------------------------------------------
    tap(540, 2265, 0.6)  # Bot tab
    tap(985, 210, 0.5)   # '+' menu
    tap(680, 365, 0.85)  # '创建助手' (Porcelain Light, zero keyboard!)
    def rec_02b(mark):
        time.sleep(0.35)
        # Rhythmic taps synced to 0.500s (120 BPM!) beats
        taps = [
            ("perm_auto", 650, 1520),
            ("perm_confirm", 415, 1520),
            ("effort_high", 350, 1660),
            ("effort_fast", 900, 1660),
            ("eng_antigravity", 415, 1815),
            ("eng_deepseek", 645, 1815),
            ("eng_opencode", 865, 1815),
            ("eng_chatgpt", 195, 1815),
        ]
        for label, tx, ty in taps:
            mark(label)
            tap(tx, ty, 0.46)
    meta["02b_engines_perms"] = record_clip("02b_engines_perms", rec_02b)

    # -------------------------------------------------------------------------
    # CLIP 03a: 50-Grokbot Animated Avatar Zoo (120 BPM Beat Morphs!)
    # -------------------------------------------------------------------------
    tap(175, 435, 0.8)   # Open 50-Grokbot Avatar Zoo spring sheet!
    def rec_03a(mark):
        time.sleep(0.30)
        seq = [
            ("bot_fox", 145, 1255),
            ("bot_bunny", 342, 1255),
            ("bot_cat", 738, 1255),
            ("bot_axolotl", 145, 1935),
            ("bot_octopus", 540, 1935),
            ("bot_jelly", 738, 1935),
            ("color_violet", 180, 965),
            ("color_emerald", 280, 965),
            ("color_coral", 380, 965),
        ]
        for label, bx, by in seq:
            mark(label)
            tap(bx, by, 0.44)
        mark("zoo_scroll")
        swipe(540, 2000, 540, 1250, 480, 0.45)
    meta["03a_grokbot_zoo"] = record_clip("03a_grokbot_zoo", rec_03a)

    # Close Zoo & Create Bot back to clean Bot Tab
    tap(968, 540, 0.45)
    tap(88, 210, 0.65)

    # -------------------------------------------------------------------------
    # CLIP 03b: Bot Team List -> Collaborative Group Chat ('新品灵感小组')
    # -------------------------------------------------------------------------
    def rec_03b(mark):
        time.sleep(0.55)
        mark("open_group")
        tap(540, 430, 1.55)     # Open '新品灵感小组' (Aura One launch team chat!)
        mark("scroll_group")
        swipe(540, 1450, 540, 1180, 420, 0.75)
        mark("back_to_list")
        tap(88, 210, 0.65)      # Silky back transition
    meta["03b_bot_group_chat"] = record_clip("03b_bot_group_chat", rec_03b)

    # -------------------------------------------------------------------------
    # CLIP 04a: ★ MAIN DROP — Pull-Down Dark Mini-Programs Shelf + Modal Sheet!
    # -------------------------------------------------------------------------
    def rec_04a(mark):
        time.sleep(0.35)
        mark("pulldown_miniprograms")
        swipe(540, 520, 540, 1840, 580, 1.15)  # Silky pull-down reveals Obsidian Mini-Programs!
        mark("open_prompt_studio")
        tap(165, 390, 1.35)                    # Spring-open '提示词工坊' sheet!
        mark("close_prompt_studio")
        back(0.45)
    meta["04a_pulldown_miniprograms"] = record_clip("04a_pulldown_miniprograms", rec_04a)

    # Close Mini-Programs shelf cleanly
    swipe(540, 1780, 540, 480, 320, 0.6)

    # -------------------------------------------------------------------------
    # CLIP 04b: ★ Panel Tab -> Pull-Down Dark Plugin Vault + 3 Live Toggle Flips!
    # -------------------------------------------------------------------------
    tap(865, 2265, 0.75)  # Switch to Panel Tab (Porcelain Light)
    def rec_04b(mark):
        time.sleep(0.35)
        mark("pulldown_plugins")
        swipe(540, 560, 540, 1840, 580, 0.85)  # Silky pull-down reveals Obsidian Plugin Vault!
        mark("toggle_figma")
        tap(910, 505, 0.48)                    # Flip 'Figma 解析' ON!
        mark("toggle_notion")
        tap(910, 675, 0.48)                    # Flip 'Notion 同步' ON!
        mark("toggle_memory")
        tap(910, 1355, 0.55)                   # Toggle '长期记忆'
        mark("close_plugins")
        swipe(540, 1850, 540, 500, 380, 0.5)
    meta["04b_pulldown_plugins"] = record_clip("04b_pulldown_plugins", rec_04b)

    # -------------------------------------------------------------------------
    # CLIP 05: ★ Tibo Magnetic Long-Press Drag-to-Dock ('绘画' -> Dock Slot 4!)
    # -------------------------------------------------------------------------
    def rec_05(mark):
        time.sleep(0.40)
        mark("tibo_drag_start")
        dragdrop(280, 1340, 865, 2265, 1100, 0.0)  # Long-press '绘画' & glide straight into Dock!
        mark("tibo_snapped")
        time.sleep(1.30)                           # Show magnetic 4-tab Borderless Dock!
        mark("open_pinned_drawing")
        tap(900, 2265, 1.15)                       # Kinetic stretch-glide to newly pinned '绘画' tab!
    meta["05_tibo_magnetic_dock"] = record_clip("05_tibo_magnetic_dock", rec_05)

    # Restore clean 3-tab dock by tapping Panel (tab 3 = x=645 when 4 tabs) and unpinning '绘画' (pin icon at x=430, y=1260)
    tap(645, 2265, 0.6)
    tap(430, 1260, 0.7)
    tap(865, 2265, 0.6)

    # -------------------------------------------------------------------------
    # CLIP 06: ★ LIVE Porcelain Light -> Obsidian Dark Theme Flip + Dark Frosted Drawer!
    # -------------------------------------------------------------------------
    def rec_06(mark):
        time.sleep(0.85)
        mark("flip_to_obsidian")
        tap(980, 210, 1.05)     # ★ Instant Porcelain -> Obsidian Dark Mode Flip!
        mark("dark_to_chat")
        tap(215, 2265, 0.90)    # Kinetic dock sweep -> Obsidian Kyoto Chat!
        mark("dark_drawer_open")
        tap(88, 210, 1.25)      # Obsidian Smoked Frosted-Glass Overlay Sidebar!
    meta["06_theme_flip_dark"] = record_clip("06_theme_flip_dark", rec_06)

    # Close dark drawer -> go to Obsidian Panel for Clip 08 (Right Phone of Dual-Phone Split)
    back(0.5)
    tap(865, 2265, 0.75)

    # -------------------------------------------------------------------------
    # CLIP 08: Obsidian Dark Panel ambient motion (for Dual-Phone Split Right!)
    # -------------------------------------------------------------------------
    def rec_08(mark):
        time.sleep(0.45)
        mark("dark_panel_scroll_down")
        swipe(540, 1650, 540, 1100, 750, 0.65)
        mark("dark_panel_scroll_up")
        swipe(540, 1100, 540, 1650, 750, 0.65)
    meta["08_dual_dark_panel"] = record_clip("08_dual_dark_panel", rec_08)

    # Flip back to Porcelain Light -> Chat Tab for Clip 07 (Left Phone of Dual-Phone Split)
    tap(980, 210, 0.75)
    tap(215, 2265, 0.75)

    # -------------------------------------------------------------------------
    # CLIP 07: Porcelain Light Chat ambient motion (for Dual-Phone Split Left!)
    # -------------------------------------------------------------------------
    def rec_07(mark):
        time.sleep(0.45)
        mark("light_chat_expand")
        tap(500, 640, 1.25)     # Smooth expand Tool Timeline in Porcelain Light!
        mark("light_chat_scroll")
        swipe(540, 1650, 540, 1280, 680, 0.65)
    meta["07_dual_light_chat"] = record_clip("07_dual_light_chat", rec_07)

    (OUT_DIR / "clips_meta.json").write_text(json.dumps(meta, indent=2, ensure_ascii=False), encoding="utf-8")
    print("\nALL 10 APPLE-GRADE 60FPS REAL CLIPS RECORDED SUCCESSFULLY!", flush=True)


if __name__ == "__main__":
    main()
