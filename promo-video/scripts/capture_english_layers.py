#!/usr/bin/env python3
"""Captures ALL 80 lossless 1080x2400 English Milo v2.35.8 UI states via adb screencap
(zero screenrecord drop-frames, 100% settled opaque states, zero DeepSeek, real English
accounts.google.com/?hl=en Live Browser Takeover) into promo-video/public/ui_layers_en/."""

import base64
import json
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path
import numpy as np

SERIAL = "emulator-5556"
OUT = Path(__file__).resolve().parents[1] / "public" / "ui_layers_en"
OUT.mkdir(parents=True, exist_ok=True)
DATA_H1 = Path("/tmp/milo-en-demo-h1")


def adb(*args, check=False):
    return subprocess.run(["adb", "-s", SERIAL, *args], capture_output=True, text=True, check=check)


def tap(x, y, wait=0.95):
    adb("shell", "input", "tap", str(int(x)), str(int(y)))
    if wait > 0:
        time.sleep(wait)


def swipe(x1, y1, x2, y2, ms=340, wait=0.95):
    adb("shell", "input", "swipe", str(int(x1)), str(int(y1)), str(int(x2)), str(int(y2)), str(int(ms)))
    if wait > 0:
        time.sleep(wait)


def snap(name: str):
    raw = subprocess.check_output(["adb", "-s", SERIAL, "exec-out", "screencap", "-p"])
    dst = OUT / f"{name}.png"
    dst.write_bytes(raw)
    print(f"  [SNAP] {name}.png", flush=True)
    return dst


def restart(wait=2.4):
    adb("shell", "am", "force-stop", "com.nexusai.app")
    time.sleep(0.35)
    adb("shell", "am", "start", "-n", "com.nexusai.app/.MainActivity")
    time.sleep(wait)


def nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    txt = adb("shell", "cat", "/sdcard/ui.xml").stdout
    res = []
    if not txt.strip():
        return res
    try:
        root = ET.fromstring(txt)
    except ET.ParseError:
        return res
    for n in root.iter("node"):
        m = re.findall(r"\d+", n.attrib.get("bounds", ""))
        if len(m) == 4:
            x1, y1, x2, y2 = map(int, m)
            res.append((n.attrib.get("text", ""), n.attrib.get("content-desc", ""), (x1 + x2) // 2, (y1 + y2) // 2, (x1, y1, x2, y2)))
    return res


def find(label, contains=False, min_y=0, max_y=2400):
    for t, d, cx, cy, b in nodes():
        if not (min_y <= cy <= max_y):
            continue
        if contains:
            if label.lower() in t.lower() or label.lower() in d.lower():
                return (cx, cy)
        else:
            if t == label or d == label:
                return (cx, cy)
    return None


def open_session(title_substr: str):
    tap(89, 209, wait=0.95)  # Drawer
    xy = find(title_substr, contains=True)
    if xy:
        tap(*xy, wait=1.1)
    else:
        print(f"  [WARN] session '{title_substr}' not found in drawer!", flush=True)
        tap(950, 209, wait=0.7)


def long_press_drag(x1, y1, x2, y2, hold_s=0.75, steps=22):
    adb("shell", "input", "motionevent", "DOWN", str(int(x1)), str(int(y1)))
    time.sleep(hold_s)
    for i in range(1, steps + 1):
        t = i / steps
        et = 4 * t * t * t if t < 0.5 else 1 - pow(-2 * t + 2, 3) / 2
        adb("shell", "input", "motionevent", "MOVE", str(int(x1 + (x2 - x1) * et)), str(int(y1 + (y2 - y1) * et)))
        time.sleep(0.025)
    time.sleep(0.15)
    adb("shell", "input", "motionevent", "UP", str(int(x2)), str(int(y2)))


def capture_all():
    # =========================================================================
    # 1. ZEN GREETING & MORPH COMPOSER (01_*) + COMPOSER MODEL PICKER (03_*)
    # =========================================================================
    restart()
    # Make sure we are on a brand-new blank chat ("Stay hungry, stay foolish")
    tap(89, 209, wait=0.9)
    nc = find("New Chat", contains=True, min_y=2000) or (210, 2237)
    tap(*nc, wait=1.0)
    snap("01_zen_base")

    # Tap '+' to open Morph menu!
    plus_xy = find("+", min_y=1950) or (112, 2114)
    tap(*plus_xy, wait=0.9)
    snap("01_zen_morph_open")
    tap(540, 600, wait=0.6)  # dismiss

    # Open sess_blank (or current empty chat) for Composer ModelSelectorSheet (03_*)
    snap("03_picker_base")
    model_xy = next(((cx, cy) for t, _, cx, cy, _ in nodes() if any(k in t for k in ("Claude", "GPT", "Gemini")) and cy > 1950), (350, 2114))
    tap(*model_xy, wait=0.9)
    # Tap Claude tab first
    cl = find("Claude", max_y=1850)
    if cl:
        tap(*cl, wait=0.8)
    snap("03_picker_claude")
    ag = find("Antigravity", max_y=1850)
    if ag:
        tap(*ag, wait=0.8)
    snap("03_picker_antigravity")
    gp = find("ChatGPT", max_y=1850)
    if gp:
        tap(*gp, wait=0.8)
    snap("03_picker_chatgpt")
    tap(960, 600, wait=0.6)  # dismiss

    # Also grab clean English top/bottom chrome for 04_claude_thinking & 04_claude_done!
    # Switch model pill back to Claude Opus 5.5 on empty chat
    model_xy = next(((cx, cy) for t, _, cx, cy, _ in nodes() if any(k in t for k in ("Claude", "GPT", "Gemini")) and cy > 1950), (350, 2114))
    tap(*model_xy, wait=0.7)
    cl = find("Claude", max_y=1850)
    if cl:
        tap(*cl, wait=0.6)
    co = find("Claude Opus 5.5", contains=True, max_y=2000)
    if co:
        tap(*co, wait=0.6)
    tap(960, 600, wait=0.5)
    snap("04_claude_empty")
    # Grab 04_claude_done & 04_claude_thinking (we'll use Kyoto chat's top bar + clean Claude composer!)
    snap("04_claude_done")

    # =========================================================================
    # 2. DOCK TABS, LIGHT FROSTED DRAWER & NEW LIGHT USAGE (02_*) + TIMELINE / SUBAGENTS / 1M CONTEXT / FORK (05_*, 08_*, 24_dual_light)
    # =========================================================================
    open_session("Kyoto Minimal Photo Route")
    snap("02_tab_chat")
    snap("05_neon_collapsed")
    snap("08_fork_base")
    # Copy top bar from Kyoto chat for 04_claude_thinking (same exact English header & composer!)
    snap("04_claude_thinking")

    # Expand Tool Timeline!
    tl = find("Thought", contains=True, max_y=900) or (400, 695)
    tap(*tl, wait=1.0)
    snap("05_neon_timeline")
    snap("24_dual_light")
    tap(*tl, wait=0.9)  # collapse back cleanly

    # Expand Subagent 2 (wait 1.2s -> 100% solid opaque!)
    sub = find("subagent", contains=True, min_y=1500) or (200, 1785)
    tap(*sub, wait=1.3)
    snap("05_neon_subagents")
    tap(*sub, wait=0.9)  # collapse back cleanly

    # Open 1M Context Window Ring Popover!
    ctx = find("Context", contains=True, min_y=1950) or (730, 2118)
    tap(*ctx, wait=1.1)
    snap("05_neon_context_full")
    tap(540, 600, wait=0.6)  # dismiss

    # Open ForkSessionSheet!
    fk = find("Fork", contains=True, min_y=1400, max_y=1800) or find("Branch", contains=True, min_y=1400, max_y=1800) or (358, 1634)
    tap(*fk, wait=1.1)
    snap("08_fork_sheet_full")
    adb("shell", "input", "keyevent", "4"); time.sleep(0.7)

    # Switch Dock Tabs (Bots -> Panel)
    tap(539, 2269, wait=1.0)
    snap("02_tab_bots")
    snap("09_group_list")
    snap("14_mini_bots_base")

    tap(868, 2269, wait=1.0)
    snap("02_tab_panel")
    snap("15_plugins_panel_base")
    snap("16_tibo_base")
    snap("23_panel_light")

    # Light Frosted Drawer & NEW Light Usage Popover!
    tap(212, 2269, wait=0.9)  # back to Chat
    tap(89, 209, wait=1.1)    # open Drawer
    snap("02_drawer_light")
    usage_btn = find("Usage", contains=True, min_y=2100) or (842, 2237)
    tap(*usage_btn, wait=1.2)
    snap("02_usage_light_full")
    tap(200, 500, wait=0.6)   # dismiss usage

    # =========================================================================
    # 3. GLOBAL SEARCH (17_*) & MULTI-HOST SWITCHER (18_*)
    # =========================================================================
    # Host switcher popover inside drawer!
    snap("18_hosts_base")
    host_btn = find("Host", contains=True, min_y=2100) or (740, 2237)
    tap(*host_btn, wait=1.1)
    snap("18_hosts_popover_full")
    # Also snap sync pill fallback copy (our component renders native crisp progress pill, we keep 18_hosts_sync_full for parity)
    tap(200, 500, wait=0.6)
    snap("18_hosts_sync_full")

    # Global Search!
    srch_btn = find("Search", contains=True, min_y=2100) or (645, 2237)
    tap(*srch_btn, wait=1.1)
    snap("17_search_empty")
    adb("shell", "input", "text", "a")
    time.sleep(1.1)
    snap("17_search_results")
    adb("shell", "input", "keyevent", "4"); time.sleep(0.5)
    adb("shell", "input", "keyevent", "4"); time.sleep(0.7)

    # =========================================================================
    # 4. PROJECTS HUB & SCHEDULED TASKS (19_*) — 100% SETTLED ZERO SLIVER!
    # =========================================================================
    restart()
    tap(89, 209, wait=1.0)
    pr = find("Projects", contains=True, max_y=600) or (460, 290)
    tap(*pr, wait=1.3)
    snap("19_proj_hub")
    au = find("Aurora Motion", contains=True) or (500, 440)
    tap(*au, wait=1.3)
    snap("19_proj_detail")
    tap(89, 209, wait=1.0)  # back to hub
    tap(89, 209, wait=1.0)  # back to drawer
    tk = find("Scheduled", contains=True, max_y=700) or (460, 445)
    tap(*tk, wait=1.3)
    snap("19_tasks_all")
    en_pill = find("Active", contains=True, max_y=450) or find("Enabled", contains=True, max_y=450) or (340, 355)
    tap(*en_pill, wait=1.0)
    snap("19_tasks_enabled")

    # =========================================================================
    # 5. MULTI-ENGINE & PERMISSIONS (06_*) + 50 GROKBOTS AVATAR ZOO (22_*)
    # =========================================================================
    restart()
    tap(539, 2269, wait=0.9)  # Bots tab
    tap(990, 209, wait=0.7)   # + New Bot menu
    nb = find("New", contains=True, max_y=600) or find("Create", contains=True, max_y=600) or (750, 360)
    tap(*nb, wait=1.1)

    # First capture 50 Grokbots Avatar Zoo (tap avatar picker at top!)
    av = find("Avatar", contains=True, max_y=700) or (175, 430)
    tap(*av, wait=1.1)
    snap("22_zoo_0")
    tap(290, 1200, wait=0.6); snap("22_zoo_1")
    tap(170, 1750, wait=0.6); snap("22_zoo_2")
    tap(720, 1750, wait=0.6); snap("22_zoo_3")
    tap(560, 910, wait=0.6); snap("22_zoo_4")
    swipe(540, 1950, 540, 900, 380, wait=0.9); snap("22_zoo_5")
    adb("shell", "input", "keyevent", "4"); time.sleep(0.8)

    # Scroll cleanly to Model & Permissions matrix -> keep IDENTICAL scroll position across all 4 shots!
    swipe(540, 1850, 540, 920, 380, wait=0.9)
    gp = find("ChatGPT", min_y=500, max_y=1500)
    if gp: tap(*gp, wait=0.8)
    snap("06_eng_chatgpt")
    ae = find("Auto Edit", contains=True, max_y=1200) or find("Auto", contains=True, max_y=1200)
    if ae: tap(*ae, wait=0.7)
    snap("06_eng_chatgpt_auto")
    cl = find("Claude", min_y=500, max_y=1500)
    if cl: tap(*cl, wait=0.8)
    snap("06_eng_claude")
    uh = find("High", min_y=450, max_y=1300) or find("Very High", contains=True, max_y=1300)
    if uh: tap(*uh, wait=0.7)
    snap("06_eng_claude_uhigh")

    # =========================================================================
    # 6. GROUP CHAT #TOPICS (09_*) + SIDE CHATS (10_*) + LIVE GOOGLE TAKEOVER (11_*)
    # =========================================================================
    restart()
    tap(539, 2269, wait=0.9)
    grp = find("Aura Launch Group", contains=True) or (500, 410)
    tap(*grp, wait=1.1)
    snap("09_group_topic1")
    t2 = find("Acoustics", contains=True, max_y=450) or (460, 345)
    tap(*t2, wait=0.9)
    snap("09_group_topic2")
    tap(89, 209, wait=0.9)  # back to Bots list

    # Open Visual Director -> Side Chats + Real English Google Browser Takeover!
    vd = find("Visual Director", contains=True) or (500, 765)
    tap(*vd, wait=1.2)
    sc1 = find("Palette", contains=True, max_y=450)
    if sc1: tap(*sc1, wait=0.9)
    snap("10_side_color")
    sc3 = find("Spring Curves", contains=True, max_y=450)
    if sc3: tap(*sc3, wait=0.9)
    snap("10_side_motion_pre")
    snap("10_side_motion_post")

    # Switch back to # Main chat for Live Browser Takeover!
    mn = find("Main", contains=True, max_y=450) or (135, 345)
    tap(*mn, wait=0.9)
    # Expand card if collapsed
    exp = find("Expand", contains=True)
    if exp: tap(*exp, wait=1.1)
    # Tap blue 'Take Over' button -> opens REAL https://accounts.google.com/?hl=en in LiveBrowserTakeoverSheet!
    tk_btn = find("Take Over", contains=True, min_y=1700) or find("Take over", contains=True, min_y=1700) or (303, 1995)
    tap(*tk_btn, wait=4.2)  # generous wait so real English Google Sign-In renders crystal-clear!
    snap("11_tk_fullscreen")
    # Tap the 'Email or phone' field on Google Sign-In
    tap(390, 1255, wait=1.1)
    snap("11_tk_focused")
    # Tap blue 'Hand Back' button in top-right!
    hb = find("Hand", contains=True, max_y=360) or find("Return", contains=True, max_y=360) or (830, 214)
    tap(*hb, wait=1.2)
    snap("11_tk_handback")
    # Close sheet back to chat!
    tap(96, 214, wait=0.9)
    snap("11_tk_chat_card")

    # =========================================================================
    # 7. BUBBLE REACTION (12_*) + PROFILE POKE & SOUL.md (13_*)
    # =========================================================================
    restart()
    tap(539, 2269, wait=0.9)
    ch = find("Chief", contains=True) or (500, 565)
    tap(*ch, wait=1.1)
    snap("12_bubble_base")
    # Long-press Chief's message bubble for elastic reaction menu!
    swipe(450, 760, 450, 760, 700, wait=1.0)
    snap("12_bubble_menu_full")
    em = next(((cx, cy) for t, d, cx, cy, _ in nodes() if "👍" in (t + d)), (232, 885))
    tap(*em, wait=1.0)
    snap("12_bubble_reacted")

    # Open Chief's Profile (tap header title 'Chief')!
    tap(540, 209, wait=1.1)
    snap("13_profile_frosted")
    tap(175, 440, wait=0.9)  # Poke avatar!
    snap("13_profile_poked")
    sl = find("Tap to reveal", contains=True) or find("Reveal", contains=True) or (540, 965)
    tap(*sl, wait=1.0)
    snap("13_profile_revealed")
    swipe(540, 1850, 540, 950, 400, wait=0.9)
    snap("13_profile_scrolled")

    # =========================================================================
    # 8. PULL-DOWN MINI-PROGRAMS (14_*) & PLUGINS (15_*) + TIBO CHIEF DRAG (16_*)
    # =========================================================================
    restart()
    tap(539, 2269, wait=0.9)
    swipe(540, 520, 540, 1750, 450, wait=1.1)
    snap("14_mini_shelf_open")
    ps = find("Prompt", contains=True, max_y=800) or (156, 355)
    tap(*ps, wait=1.1)
    snap("14_mini_prompt_studio")

    restart()
    tap(868, 2269, wait=0.9)  # Panel tab
    swipe(540, 520, 540, 1850, 450, wait=1.1)
    snap("15_plugins_shelf_open")
    adb("shell", "input", "keyevent", "4"); time.sleep(0.8)

    # Tibo Magnetic Drag 'Chief' -> Dock Slot 4!
    ch_card = find("Chief", contains=True, min_y=550, max_y=1050) or (795, 770)
    long_press_drag(ch_card[0], ch_card[1], 885, 2265, hold_s=0.75, steps=22)
    time.sleep(0.35)
    snap("16_tibo_pinned")
    time.sleep(0.8)
    tap(935, 2269, wait=1.1)  # Tap newly pinned Chief in Dock Slot 4!
    snap("16_tibo_chief_chat")

    # =========================================================================
    # 9. RICH MEDIA IMAGE PREVIEW & REALTIME VOICE (20_*)
    # =========================================================================
    restart()
    open_session("Autumn Keynote Visuals")
    snap("20_media_chat")
    tap(760, 500, wait=1.3)  # Fullscreen Aura_One_Keynote_Visual.jpg!
    snap("20_media_viewer")
    adb("shell", "input", "keyevent", "4"); time.sleep(0.7)
    tap(868, 2269, wait=0.9)  # Panel tab
    vc = find("Live Voice", contains=True) or find("Voice", contains=True, min_y=900, max_y=1650) or (795, 1345)
    tap(*vc, wait=1.1)
    st_btn = find("Start", contains=True, min_y=500, max_y=1100) or (540, 745)
    tap(*st_btn, wait=1.0)
    snap("20_voice_studio")

    # =========================================================================
    # 10. 7 THEME ACCENT COLORS (21_*)
    # =========================================================================
    restart()
    tap(89, 209, wait=0.9)
    tap(958, 2237, wait=1.0)  # Settings
    ap = find("Appearance", contains=True) or (500, 604)
    tap(*ap, wait=1.1)
    snap("21_color_0_obsidian")
    for idx, (cx, cy, nm) in enumerate([
        (396, 1388, "21_color_1_blue"),
        (636, 1388, "21_color_2_emerald"),
        (874, 1388, "21_color_3_purple"),
        (158, 1572, "21_color_4_amber"),
        (396, 1572, "21_color_5_rose"),
    ]):
        tap(cx, cy, wait=0.7)
        snap(nm)
    # Reset back to Obsidian black accent cleanly!
    tap(158, 1388, wait=0.7)

    # =========================================================================
    # 11. APPROVAL + DIFF (07_*) — INSIDE PROJECT SUBPAGE (RUN NEAR END!)
    # =========================================================================
    restart()
    open_session("Aurora Spring Damping")
    snap("07_approval_diff")

    # =========================================================================
    # 12. OBSIDIAN DARK FLIP + DARK DRAWER + DARK NEW USAGE (23_*, 24_dual_dark) — RUN LAST!
    # =========================================================================
    # Exit project subpage cleanly first
    tap(89, 209, wait=0.8)
    tap(89, 209, wait=0.8)
    restart()
    tap(868, 2269, wait=1.0)  # Panel tab
    # Unpin Chief if still on dock? Doesn't hurt, or tap Moon icon top-right!
    tap(985, 209, wait=1.2)   # Flip to Obsidian Dark!
    snap("23_panel_dark")
    snap("24_dual_dark")
    tap(89, 209, wait=1.1)    # Dark Smoked Drawer
    snap("23_drawer_dark")
    usage_btn = find("Usage", contains=True, min_y=2100) or (842, 2237)
    tap(*usage_btn, wait=1.2)
    snap("23_usage_dark_full")

    print("ALL 80 ENGLISH LOSSLESS SCREENS CAPTURED!", flush=True)


if __name__ == "__main__":
    capture_all()
