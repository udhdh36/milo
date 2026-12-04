#!/usr/bin/env python3
"""Records all 17 genuine 60fps (1080x2400) live clips of latest Milo Mobile v2.35.7 (01:09 build)
for the 60.0s Flagship Full-Feature Apple-Style Promo (MiloPromoFull34).
- ZERO '绘画' studio! Tibo drags '幕僚长' (Obsidian Mascot) into Dock Slot 4!
- Showcases the brand-new redesigned Sidebar Usage popover in BOTH Light & Dark modes!
- 100% fictional creative-studio demo workspace, CFR 60fps CRF 14 H.264.
"""

import json
import subprocess
import time
from pathlib import Path
import numpy as np

SERIAL = "emulator-5554"
OUT_DIR = Path(__file__).resolve().parents[1] / "public" / "clips_full"
CHK_DIR = Path("/tmp/milo_full_clips_check")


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


def close_drawer(wait: float = 0.55):
    swipe(820, 1200, 80, 1200, 240, wait)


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
    time.sleep(0.50)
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

    # Probe duration + pixel diff bursts for millisecond-exact Remotion sync!
    raw_rgb = subprocess.check_output([
        "ffmpeg", "-hide_banner", "-loglevel", "error", "-i", str(final_local),
        "-vf", "scale=108:240", "-f", "rawvideo", "-pix_fmt", "rgb24", "-",
    ])
    n = len(raw_rgb) // (108 * 240 * 3)
    frames = np.frombuffer(raw_rgb[: n * 108 * 240 * 3], dtype=np.uint8).reshape(n, 240, 108, 3).astype(np.float32)
    luma = frames.mean(axis=(1, 2, 3))
    diffs = np.abs(np.diff(frames, axis=0)).mean(axis=(1, 2, 3))
    hot = np.where(diffs > 2.2)[0]
    bursts = []
    for idx in hot:
        if not bursts or idx > bursts[-1][1] + 6:
            bursts.append([int(idx), int(idx), round(float(diffs[idx]), 1)])
        else:
            bursts[-1][1] = int(idx)
            bursts[-1][2] = max(bursts[-1][2], round(float(diffs[idx]), 1))

    CHK_DIR.mkdir(parents=True, exist_ok=True)
    for tag, frac in [("mid", 0.55), ("end", 0.85)]:
        subprocess.run(
            [
                "ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
                "-ss", f"{(n / 60.0) * frac:.2f}", "-i", str(final_local),
                "-frames:v", "1", str(CHK_DIR / f"{name}_{tag}.png"),
            ],
            check=True,
        )

    print(f"Recorded {name}.mp4: {n}f ({n/60:.2f}s) luma={luma[0]:.0f}->{luma[-1]:.0f} | bursts={bursts[:8]}", flush=True)
    return {
        "file": f"clips_full/{name}.mp4",
        "frames": n,
        "duration": round(n / 60.0, 3),
        "events": events,
        "bursts": bursts[:12],
    }


def main():
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    setup_clean_bar()

    # Start cleanly on Milo main Chat tab -> New empty chat for Clip 01!
    adb("shell", "am", "start", "-n", "com.nexusai.app/.MainActivity")
    time.sleep(1.2)
    # Ensure we're back at root Chat tab cleanly
    for _ in range(2):
        tap(88, 210, 0.4)
    adb("shell", "am", "start", "-n", "com.nexusai.app/.MainActivity")
    time.sleep(1.0)
    tap(215, 2265, 0.7)  # Chat tab
    # Tap top-right 'New Chat' icon (865, 210) if on existing chat, or Drawer -> 新对话 (195, 2245)
    tap(88, 210, 0.7)
    tap(195, 2245, 1.0)  # Fresh empty chat showing Poetic Zen Greeting!
    time.sleep(0.8)

    meta = {}

    # -------------------------------------------------------------------------
    # CLIP 01: Poetic Zen Empty Greeting -> Floating Morph Composer ('+' spring popover!)
    # -------------------------------------------------------------------------
    def rec_01(mark):
        time.sleep(0.55)
        mark("plus_morph_open")
        tap(112, 2110, 1.35)   # Floating Morph Composer expands & reveals Model pill + '+' spring menu!
        mark("toggle_plan_mode")
        tap(280, 1735, 1.05)   # Tap '计划模式' -> clean chip lands inside expanded morph composer!
        mark("plus_collapse")
        tap(540, 750, 0.55)
    meta["01_greeting_morph"] = record_clip("01_greeting_morph", rec_01)

    # Select Kyoto chat cleanly before Clip 02!
    tap(88, 210, 0.7)
    tap(540, 880, 0.9)  # 京都秋日极简旅拍

    # -------------------------------------------------------------------------
    # CLIP 02: Borderless Kinetic Dock + Full-Screen Frosted Drawer + ★ NEW SIDEBAR USAGE POPOVER!
    # -------------------------------------------------------------------------
    def rec_02(mark):
        time.sleep(0.30)
        mark("dock_bot")
        tap(540, 2265, 0.62)   # Kinetic stretch -> Bot
        mark("dock_panel")
        tap(865, 2265, 0.62)   # Kinetic stretch -> Panel
        mark("dock_chat")
        tap(215, 2265, 0.65)   # Sweep -> Chat
        mark("drawer_open")
        tap(88, 210, 1.15)     # Full-Screen Frosted-Glass Overlay Sidebar!
        mark("sidebar_usage_open")
        tap(840, 2245, 1.85)   # ★ BRAND-NEW Redesigned Sidebar Usage liquid-pill popover!!
        mark("sidebar_usage_close")
        tap(540, 420, 0.45)
    meta["02_dock_frosted_usage"] = record_clip("02_dock_frosted_usage", rec_02)

    close_drawer(0.6)

    # -------------------------------------------------------------------------
    # CLIP 03: Tool Timeline Spring Expand + Subagents Floating Track + Context Window Sheet!
    # -------------------------------------------------------------------------
    def rec_03(mark):
        time.sleep(0.35)
        mark("timeline_expand")
        tap(500, 640, 1.25)    # Tool Timeline springs open (Reasoning + 3 Chinese steps!)
        mark("timeline_collapse")
        tap(500, 640, 0.50)    # Crisp collapse
        mark("subagents_expand")
        tap(220, 1790, 1.35)   # ★ Subagents floating track expands upwards above composer!
        mark("subagents_collapse")
        tap(220, 1790, 0.45)
        mark("context_window_open")
        tap(700, 2115, 1.25)   # ★ Context Window Ring -> 8.9K / 128K tokens + 压缩上下文!
        mark("context_window_close")
        tap(540, 600, 0.45)
    meta["03_timeline_subagents"] = record_clip("03_timeline_subagents", rec_03)

    # Switch to '极光组件库弹簧优化' (Approval Card + Code RunDiffCard!)
    tap(88, 210, 0.7)
    tap(540, 1040, 0.9)

    # -------------------------------------------------------------------------
    # CLIP 04: Permission Approval Card + Code RunDiffCard (+18 -5 / +6 -3) + '+24 -8' Pill!
    # -------------------------------------------------------------------------
    def rec_04(mark):
        time.sleep(0.50)
        mark("expand_diff_card")
        tap(540, 1200, 1.15)   # Tap Code Diff Card to inspect line-level +/- diff!
        mark("scroll_diff")
        swipe(540, 1550, 540, 1180, 460, 0.85)
        mark("close_diff")
        tap(540, 1200, 0.50)
    meta["04_approval_diff"] = record_clip("04_approval_diff", rec_04)

    # Return to root Chat tab (back from Project chat -> Project overview -> root!)
    tap(88, 210, 0.55)
    tap(88, 210, 0.55)

    # -------------------------------------------------------------------------
    # CLIP 05: Multi-Engine + 6-Tier Reasoning + 4-Tier Permission Switcher (120 BPM!)
    # -------------------------------------------------------------------------
    tap(540, 2265, 0.65)  # Bot tab
    tap(985, 210, 0.55)   # '+' menu
    tap(680, 365, 0.85)   # '创建助手' (Porcelain Light, zero keyboard!)
    def rec_05(mark):
        time.sleep(0.30)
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
            tap(tx, ty, 0.45)
    meta["05_engines_perms"] = record_clip("05_engines_perms", rec_05)

    # -------------------------------------------------------------------------
    # CLIP 07: 50-Grokbot Animated Avatar Zoo (120 BPM Beat Morphs!)
    # -------------------------------------------------------------------------
    tap(175, 435, 0.8)    # Open 50-Grokbot Avatar Zoo spring sheet!
    def rec_07(mark):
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
    meta["07_grokbot_zoo"] = record_clip("07_grokbot_zoo", rec_07)

    # Close Zoo sheet ('x' at 968, 550) & Create Bot ('<' at 88, 210) cleanly back to Bot tab!
    tap(968, 550, 0.5)
    tap(88, 210, 0.7)

    # -------------------------------------------------------------------------
    # CLIP 06: ★ 7 Theme Accent Colors Live Beat-Strobe (Appearance Settings!)
    # -------------------------------------------------------------------------
    tap(88, 210, 0.7)     # Open Drawer
    tap(955, 2245, 0.8)   # Settings gear
    tap(540, 605, 0.85)   # '外观与排版' (04_appearance_7colors.png!)
    def rec_06(mark):
        time.sleep(0.30)
        # Exact coordinates of the vivid swatch grid on 04_appearance_7colors.png!
        colors = [
            ("ocean_blue", 380, 1380),
            ("emerald", 605, 1380),
            ("twilight_purple", 830, 1380),
            ("warm_amber", 170, 1595),
            ("crimson_rose", 380, 1595),
            ("obsidian_reset", 170, 1380),
        ]
        for label, cx, cy in colors:
            mark(label)
            tap(cx, cy, 0.45)
    meta["06_theme_7colors"] = record_clip("06_theme_7colors", rec_06)

    # Navigate cleanly back to Bot tab!
    tap(88, 210, 0.55)  # Settings root
    tap(88, 210, 0.55)  # Drawer
    close_drawer(0.55)
    tap(540, 2265, 0.75) # Bot tab

    # -------------------------------------------------------------------------
    # CLIP 08: ★ Bot Profile ('总控官'): Poke Avatar Bounce + Frosted SOUL.md Reveal + Proactive!
    # -------------------------------------------------------------------------
    tap(650, 210, 0.75)   # Contacts A-Z tab
    tap(540, 940, 0.85)   # Tap '总控官' -> Bot Profile!
    def rec_08(mark):
        time.sleep(0.35)
        # 3 playful beat-synced pokes on the giant Obsidian Mascot avatar (175, 445)!
        for i in range(3):
            mark(f"poke_{i+1}")
            tap(175, 445, 0.46)
        mark("reveal_soul")
        tap(540, 995, 1.15)   # Tap '✨ 轻触显示职责内容' revealing SOUL.md!
        mark("scroll_profile")
        swipe(540, 1800, 540, 1280, 460, 0.75) # Reveal 长期记忆 & 主动脉搏与定时!
    meta["08_profile_poke_soul"] = record_clip("08_profile_poke_soul", rec_08)

    # Back to Contacts -> Messages sub-tab cleanly
    tap(88, 210, 0.65)
    tap(415, 210, 0.75)

    # -------------------------------------------------------------------------
    # CLIP 09: ★ Multi-Bot Parallel Group Chat ('新品灵感小组') + #Topics + Quote + Reactions!
    # -------------------------------------------------------------------------
    def rec_09(mark):
        time.sleep(0.40)
        mark("open_group")
        tap(540, 430, 1.20)    # Open '新品灵感小组' (Aura One, ReplyQuote, 🔥 Reaction!)
        mark("topic_audio")
        tap(400, 345, 1.05)    # Switch to '# 声学体验 •' topic pill!
        mark("topic_visual")
        tap(155, 345, 1.05)    # Switch back to '# 主视觉定调'!
    meta["09_group_topics_react"] = record_clip("09_group_topics_react", rec_09)

    tap(88, 210, 0.7)  # Back to Bot list

    # -------------------------------------------------------------------------
    # CLIP 10: ★ Single-Bot Side Chats ('配色灵感' / '微距光影') + Live Browser Takeover Card!
    # -------------------------------------------------------------------------
    # Open '视觉总监' (row 2 at y=635 — verify!)
    tap(540, 635, 0.85)
    def rec_10(mark):
        time.sleep(0.35)
        mark("expand_browser_card")
        tap(720, 1020, 1.30)   # Expand Live Browser Takeover preview card (Aura One!)
        mark("side_palette")
        tap(335, 345, 1.00)    # Switch Side-Chat pill -> '# 配色灵感'
        mark("side_macro")
        tap(565, 345, 1.00)    # Switch Side-Chat pill -> '# 微距光影 •'
        mark("side_main")
        tap(125, 345, 0.65)    # Back to '# 主聊'
    meta["10_sidechats_browser"] = record_clip("10_sidechats_browser", rec_10)

    tap(88, 210, 0.7)  # Back to Bot list

    # -------------------------------------------------------------------------
    # CLIP 12: ★ MAIN DROP — Bot Pull-Down Dark Mini-Programs Shelf + Prompt Studio!
    # -------------------------------------------------------------------------
    def rec_12(mark):
        time.sleep(0.35)
        mark("pulldown_miniprograms")
        swipe(540, 520, 540, 1840, 580, 1.15)
        mark("open_prompt_studio")
        tap(165, 390, 1.35)
        mark("close_prompt_studio")
        back(0.45)
    meta["12_pulldown_miniprograms"] = record_clip("12_pulldown_miniprograms", rec_12)

    swipe(540, 1780, 540, 480, 320, 0.6)  # Close Mini-Programs shelf

    # -------------------------------------------------------------------------
    # CLIP 11: ★ 9-Category Unified Global Search + Multi-Host Switch Top Progress Bar!
    # -------------------------------------------------------------------------
    tap(865, 2265, 0.75)  # Panel Tab
    def rec_11(mark):
        time.sleep(0.30)
        mark("open_global_search")
        tap(540, 2110, 0.65)   # Tap bottom floating '🔍 搜索' capsule
        back(0.85)             # Hide soft keyboard -> spotless full-screen Unified Global Search!
        mark("close_search")
        tap(895, 2110, 0.55)   # Tap '×' close search cleanly -> back to Panel
        mark("open_drawer_hosts")
        tap(88, 210, 0.75)     # Frosted Drawer
        tap(725, 2245, 0.75)   # Hosts Popover ('Studio Pro' / 'Lab Linux')
        mark("switch_host_trigger")
        tap(880, 1835, 1.65)   # ★ Trigger live Multi-Host Switch top progress bar!
    meta["11_search_multihost"] = record_clip("11_search_multihost", rec_11)

    # Switch straight back to primary host Studio Pro cleanly & close drawer!
    tap(725, 2245, 0.7)
    tap(880, 1835, 2.8)
    close_drawer(0.7)
    tap(865, 2265, 0.9)  # Panel Tab (Porcelain Light)
    time.sleep(1.5)      # Let any host toast vanish completely!

    # -------------------------------------------------------------------------
    # CLIP 13: ★ Panel Pull-Down Dark Plugin Vault + 3 Live Rhythmic Toggles!
    # -------------------------------------------------------------------------
    def rec_13(mark):
        time.sleep(0.35)
        mark("pulldown_plugins")
        swipe(540, 560, 540, 1840, 580, 0.85)
        mark("toggle_figma")
        tap(910, 505, 0.48)
        mark("toggle_notion")
        tap(910, 675, 0.48)
        mark("toggle_memory")
        tap(910, 1355, 0.55)
        mark("close_plugins")
        swipe(540, 1850, 540, 500, 380, 0.5)
    meta["13_pulldown_plugins"] = record_clip("13_pulldown_plugins", rec_13)

    # -------------------------------------------------------------------------
    # CLIP 14: ★ Tibo Magnetic Drag-to-Dock — DRAG '幕僚长' (Obsidian Mascot, ZERO 绘画!!)
    # -------------------------------------------------------------------------
    def rec_14(mark):
        time.sleep(0.40)
        mark("tibo_drag_chief_start")
        # '幕僚长' tile is top-right of Bento grid at (780, 750) -> drag into Dock Slot 4 (865, 2265)!
        dragdrop(780, 750, 865, 2265, 1100, 0.0)
        mark("tibo_chief_snapped")
        time.sleep(1.30)       # Showcase '已将「幕僚长」固定到底栏第 4 格' + 4-icon Borderless Dock!
        mark("open_pinned_chief")
        tap(900, 2265, 1.25)   # Kinetic stretch glide -> Docked Chief of Staff workspace!!
    meta["14_tibo_chief_dock"] = record_clip("14_tibo_chief_dock", rec_14)

    # Unpin '幕僚长' cleanly (Panel is tab 3 = x=645 when 4 tabs; pin badge at x=945, y=670)
    tap(645, 2265, 0.65)
    tap(945, 670, 0.75)
    tap(865, 2265, 0.7)
    time.sleep(2.6)  # Spotless zero-toast wait before Porcelain->Obsidian flip!

    # -------------------------------------------------------------------------
    # CLIP 15a: ★ LIVE Porcelain -> Obsidian Dark Flip + Dark Frosted Drawer + ★ DARK SIDEBAR USAGE!
    # -------------------------------------------------------------------------
    def rec_15a(mark):
        time.sleep(0.95)
        mark("flip_to_obsidian")
        tap(980, 210, 1.05)    # ★ Simultaneous Porcelain -> Obsidian Dark flip!
        mark("dark_drawer_open")
        tap(88, 210, 0.90)     # Obsidian Smoked Frosted-Glass Sidebar!
        mark("dark_usage_open")
        tap(840, 2245, 1.30)   # ★ Redesigned Sidebar Usage popover in Obsidian Dark!!
    meta["15a_theme_flip_dark_usage"] = record_clip("15a_theme_flip_dark_usage", rec_15a)

    # Dismiss usage & drawer -> Panel Dark for Dual-Phone Right clip
    tap(540, 420, 0.45)
    close_drawer(0.55)
    tap(865, 2265, 0.7)

    def rec_15c(mark):
        time.sleep(0.40)
        swipe(540, 1650, 540, 1120, 720, 0.60)
        swipe(540, 1120, 540, 1650, 720, 0.60)
    meta["15c_dual_dark_panel"] = record_clip("15c_dual_dark_panel", rec_15c)

    # Flip back to Porcelain Light -> Kyoto Chat for Dual-Phone Left clip
    tap(980, 210, 0.75)
    tap(215, 2265, 0.75)

    def rec_15b(mark):
        time.sleep(0.40)
        tap(500, 640, 1.25)    # Smooth expand Tool Timeline in Porcelain Light!
        swipe(540, 1650, 540, 1280, 660, 0.60)
    meta["15b_dual_light_chat"] = record_clip("15b_dual_light_chat", rec_15b)

    (OUT_DIR / "clips_meta.json").write_text(json.dumps(meta, indent=2, ensure_ascii=False), encoding="utf-8")
    print("\nALL 17 FLAGSHIP FULL-EDITION 60FPS CLIPS RECORDED SUCCESSFULLY!", flush=True)


if __name__ == "__main__":
    main()
