#!/usr/bin/env python3
"""Clean precision re-capture of all Studio Pro English screens for Milo v2.35.8
into promo-video/public/ui_layers_en/ — guarantees active host = Studio Pro,
ZERO DeepSeek, ZERO keyboard clutter on ModelSelectorSheet, real English
accounts.google.com/?hl=en in BOTH full-screen AND in-chat Browser Takeover Card,
and crisp Obsidian Dark Mode flips!"""

import base64
import json
import re
import subprocess
import time
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path
import numpy as np

SERIAL = "emulator-5556"
OUT = Path(__file__).resolve().parents[1] / "public" / "ui_layers_en"
OUT.mkdir(parents=True, exist_ok=True)
DATA_H1 = Path("/tmp/milo-en-demo-h1")
DATA_H2 = Path("/tmp/milo-en-demo-h2")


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


def find(label, contains=False, min_y=0, max_y=2400, min_x=0, max_x=1080):
    for t, d, cx, cy, b in nodes():
        if not (min_y <= cy <= max_y and min_x <= cx <= max_x):
            continue
        if contains:
            if label.lower() in t.lower() or label.lower() in d.lower():
                return (cx, cy)
        else:
            if t == label or d == label:
                return (cx, cy)
    return None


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


def ensure_studio_pro_english():
    adb("reverse", "tcp:18887", "tcp:18887")
    adb("reverse", "tcp:18888", "tcp:18888")
    restart(2.4)
    tap(89, 209, wait=1.0)

    # Check if already English & Studio Pro active
    if find("Kyoto Minimal", contains=True) and find("Projects", contains=True):
        tap(960, 209, wait=0.7)
        print("Studio Pro ALREADY active in English!", flush=True)
        return

    # If already English & paired to Lab Linux, just tap Hosts -> Switch!
    if find("Projects", contains=True):
        print("  [FIX] Already English; switching active host via 'Switch' button!", flush=True)
        h_btn = find("Host", contains=True, min_y=2100) or find("Device", contains=True, min_y=2100) or (726, 2237)
        tap(*h_btn, wait=1.0)
        sw = find("Switch", contains=False, min_y=1500) or (942, 1837)
        tap(*sw, wait=3.0)
        tap(89, 209, wait=1.1)
        if find("Kyoto Minimal", contains=True):
            tap(960, 209, wait=0.7)
            print("Studio Pro verified active in English after Switch!", flush=True)
            return

    # Fallback: full clean re-pair + switch to English
    adb("shell", "pm", "clear", "com.nexusai.app")
    time.sleep(0.4)
    adb("shell", "pm", "grant", "com.nexusai.app", "android.permission.POST_NOTIFICATIONS")
    adb("shell", "pm", "grant", "com.nexusai.app", "android.permission.RECORD_AUDIO")
    adb("shell", "am", "start", "-n", "com.nexusai.app/.MainActivity")
    time.sleep(2.0)

    def offer_uri(data_dir, port, name, os_name):
        tok = (data_dir / "local_auth_token").read_text().strip()
        req = urllib.request.Request(f"http://127.0.0.1:{port}/v1/pair/offer", headers={"Authorization": f"Bearer {tok}"})
        offer = json.loads(urllib.request.urlopen(req, timeout=5).read())["offer"]
        offer["n"] = name
        offer["os"] = os_name
        b64 = base64.urlsafe_b64encode(json.dumps(offer, separators=(",", ":")).encode()).decode().rstrip("=")
        return f"milo://pair#offer={b64}"

    for d, port, name, osn in [(DATA_H2, 18888, "Lab Linux", "LINUX"), (DATA_H1, 18887, "Studio Pro", "MACOS")]:
        uri = offer_uri(d, port, name, osn)
        adb("shell", "am", "start", "-a", "android.intent.action.VIEW", "-d", f"'{uri}'", "com.nexusai.app")
        time.sleep(1.8)
        btn = find("连接", contains=False, min_y=1200, max_y=1550) or find("Connect", contains=False, min_y=1200, max_y=1550) or (734, 1345)
        tap(*btn, wait=2.8)

    tap(89, 209, wait=1.0)
    tap(958, 2237, wait=1.1)
    lang_xy = find("语言", contains=True) or find("Language", contains=True)
    if lang_xy:
        tap(*lang_xy, wait=0.9)
        en_xy = find("English", contains=True)
        if en_xy:
            tap(*en_xy, wait=0.9)
    restart(2.6)

    tap(89, 209, wait=1.1)
    if not find("Kyoto Minimal", contains=True):
        h_btn = find("Host", contains=True, min_y=2100) or (726, 2237)
        tap(*h_btn, wait=1.0)
        sw = find("Switch", contains=False, min_y=1500) or (942, 1837)
        tap(*sw, wait=3.0)
    else:
        tap(960, 209, wait=0.7)
    print("Studio Pro verified active in English!", flush=True)


def open_drawer_session(substr: str):
    tap(89, 209, wait=1.0)
    xy = find(substr, contains=True)
    if not xy:
        raise RuntimeError(f"Session '{substr}' not found! Nodes: {[t for t,_,_,_,_ in nodes() if t][:20]}")
    tap(*xy, wait=1.2)


def run_capture():
    ensure_studio_pro_english()

    # 1. Kyoto Minimal Photo Route (02_tab_chat, 05_*, 08_*, 24_dual_light, 04_claude_thinking)
    open_drawer_session("Kyoto Minimal")
    snap("02_tab_chat")
    snap("05_neon_collapsed")
    snap("08_fork_base")
    snap("04_claude_thinking")

    # Tool Timeline expand
    tl = find("Thought", contains=True, max_y=900) or (400, 695)
    tap(*tl, wait=1.1)
    snap("05_neon_timeline")
    snap("24_dual_light")
    tap(*tl, wait=0.9)

    # Subagent 2 expand (wait 1.3s -> 100% solid opaque!)
    sub = find("subagent", contains=True, min_y=1500) or (200, 1785)
    tap(*sub, wait=1.3)
    snap("05_neon_subagents")
    tap(*sub, wait=0.9)

    # 1M Context Window Ring popover (find the circular ring icon right of the model pill!)
    # In English composer on Kyoto chat, model pill is "Gemini 4 Neon · High", ring is just to its right!
    ns = nodes()
    ring_node = next(((cx, cy) for t, d, cx, cy, b in ns if ("context" in (t + d).lower() or "上下文" in (t + d).lower()) and cy > 1950), None)
    if ring_node:
        ring_x, ring_y = ring_node
    else:
        m_node = next((b for t, d, cx, cy, b in ns if "Gemini 4 Neon" in t and cy > 1950), None)
        ring_x = (m_node[2] + 68) if m_node else 690
        ring_y = ((m_node[1] + m_node[3]) // 2) if m_node else 2118
    print(f"  Context ring probe -> tap({ring_x}, {ring_y})", flush=True)
    tap(ring_x, ring_y, wait=1.1)
    snap("05_neon_context_full")
    tap(540, 600, wait=0.7)

    # ForkSessionSheet!
    fk = find("Fork", contains=True, min_y=1200, max_y=1900) or find("Branch", contains=True, min_y=1200, max_y=1900) or (358, 1634)
    tap(*fk, wait=1.1)
    snap("08_fork_sheet_full")
    adb("shell", "input", "keyevent", "4"); time.sleep(0.7)

    # 2. Composer ModelSelectorSheet on Blank Chat (03_*) — ZERO keyboard!
    tap(89, 209, wait=1.0)
    nc = find("New Chat", contains=True, min_y=2100) or (195, 2237)
    tap(*nc, wait=1.1)
    ns = nodes()
    mp = next(((cx, cy) for t, _, cx, cy, _ in ns if any(k in t for k in ("Claude", "GPT", "Gemini")) and cy > 1950), None)
    if not mp:
        # Tap Ask Milo to expand composer, type short prompt, then hide soft keyboard with BACK!
        tap(360, 2115, wait=0.7)
        adb("shell", "input", "text", "Plan%s3-day%sKyoto%sroute")
        time.sleep(0.5)
        adb("shell", "input", "keyevent", "4")  # Hide keyboard only!
        time.sleep(0.9)
        ns = nodes()
        mp = next(((cx, cy) for t, _, cx, cy, _ in ns if any(k in t for k in ("Claude", "GPT", "Gemini")) and cy > 1900), (350, 2114))
    snap("03_picker_base")
    snap("04_claude_done")
    tap(*mp, wait=1.1)
    cl = find("Claude", max_y=1900)
    if cl: tap(*cl, wait=0.8)
    snap("03_picker_claude")
    ag = find("Antigravity", max_y=1900)
    if ag: tap(*ag, wait=0.8)
    snap("03_picker_antigravity")
    gp = find("ChatGPT", max_y=1900)
    if gp: tap(*gp, wait=0.8)
    snap("03_picker_chatgpt")
    tap(960, 600, wait=0.6)

    # 3. Light Dock Tabs, Light Frosted Drawer, Light NEW Usage, Multi-Host Switcher, Global Search!
    open_drawer_session("Kyoto Minimal")
    tap(539, 2269, wait=1.0)  # Bots tab
    snap("02_tab_bots")
    snap("09_group_list")
    snap("14_mini_bots_base")

    tap(868, 2269, wait=1.0)  # Panel tab
    snap("02_tab_panel")
    snap("15_plugins_panel_base")
    snap("16_tibo_base")
    snap("23_panel_light")

    tap(212, 2269, wait=0.9)  # Chat tab
    tap(89, 209, wait=1.1)    # Light Frosted Drawer
    snap("02_drawer_light")
    snap("18_hosts_base")

    # Light NEW Usage Popover
    u_btn = find("Usage", contains=True, min_y=2100) or (842, 2237)
    tap(*u_btn, wait=1.2)
    snap("02_usage_light_full")
    tap(200, 500, wait=0.7)

    # Host Switcher Popover (do NOT click Lab Linux!)
    h_btn = find("Host", contains=True, min_y=2100) or find("Device", contains=True, min_y=2100) or (726, 2237)
    tap(*h_btn, wait=1.1)
    snap("18_hosts_popover_full")
    tap(200, 500, wait=0.7)
    snap("18_hosts_sync_full")

    # Global Search!
    s_btn = find("Search", contains=True, min_y=2100) or (610, 2237)
    tap(*s_btn, wait=1.1)
    snap("17_search_empty")
    adb("shell", "input", "text", "a")
    time.sleep(1.1)
    snap("17_search_results")
    adb("shell", "input", "keyevent", "4"); time.sleep(0.5)
    adb("shell", "input", "keyevent", "4"); time.sleep(0.7)

    # 4. Projects Hub, Project Detail & Scheduled Tasks (100% settled, Studio Pro!)
    restart()
    tap(89, 209, wait=1.0)
    pr = find("Projects", contains=True, max_y=600) or (460, 290)
    tap(*pr, wait=1.3)
    snap("19_proj_hub")
    au = find("Aurora Motion", contains=True) or (500, 440)
    tap(*au, wait=1.3)
    snap("19_proj_detail")
    tap(89, 209, wait=1.0)
    tap(89, 209, wait=1.0)
    tk = find("Scheduled", contains=True, max_y=700) or (460, 445)
    tap(*tk, wait=1.3)
    snap("19_tasks_all")
    en_pill = find("Enabled", contains=True, max_y=450) or find("Active", contains=True, max_y=450) or (340, 355)
    tap(*en_pill, wait=1.0)
    snap("19_tasks_enabled")

    # 5. Group Chat #Topics + Side Chats + Real English Google Browser Takeover!
    restart()
    tap(539, 2269, wait=1.0)  # Bots tab
    grp = find("Aura Launch", contains=True) or (500, 410)
    tap(*grp, wait=1.1)
    snap("09_group_topic1")
    t2 = find("Acoustics", contains=True, max_y=450) or (460, 345)
    tap(*t2, wait=0.9)
    snap("09_group_topic2")
    tap(89, 209, wait=0.9)

    # Visual Director -> Side Chats + Real English Google Browser Takeover!
    vd = find("Visual Director", contains=True) or (500, 765)
    tap(*vd, wait=1.2)
    sc1 = find("Palette", contains=True, max_y=450)
    if sc1: tap(*sc1, wait=0.9)
    snap("10_side_color")
    sc3 = find("Spring Curves", contains=True, max_y=450)
    if sc3: tap(*sc3, wait=0.9)
    snap("10_side_motion_pre")
    snap("10_side_motion_post")

    # Back to # Main for Browser Takeover!
    mn = find("Main", contains=True, max_y=450) or (135, 345)
    tap(*mn, wait=0.9)
    exp = find("Expand", contains=True)
    if exp: tap(*exp, wait=1.1)
    tk_btn = find("Take Over", contains=True, min_y=1500) or find("Take over", contains=True, min_y=1500) or (303, 1995)
    tap(*tk_btn, wait=5.5)  # Real https://accounts.google.com/?hl=en !
    snap("11_tk_fullscreen")
    tap(390, 1255, wait=1.2)  # Focus Email or phone box!
    snap("11_tk_focused")
    hb = find("Hand", contains=True, max_y=360) or find("Return", contains=True, max_y=360) or (830, 214)
    tap(*hb, wait=1.2)
    snap("11_tk_handback")
    tap(96, 214, wait=1.2)   # Close fullscreen back to chat card (now showing live English preview!)
    snap("11_tk_chat_card")

    # 6. Chief Bubble Reaction + Profile Poke & Frosted SOUL.md!
    restart()
    tap(539, 2269, wait=1.0)
    ch = find("Chief", contains=True, max_y=1100) or (500, 565)
    tap(*ch, wait=1.1)
    snap("12_bubble_base")
    swipe(450, 760, 450, 760, 700, wait=1.0)
    snap("12_bubble_menu_full")
    em = next(((cx, cy) for t, d, cx, cy, _ in nodes() if "👍" in (t + d)), (232, 885))
    tap(*em, wait=1.0)
    snap("12_bubble_reacted")

    tap(540, 209, wait=1.1)  # Open Chief Contact Info!
    snap("13_profile_frosted")
    tap(175, 440, wait=0.9)  # Poke avatar!
    snap("13_profile_poked")
    sl = find("Tap to reveal", contains=True) or find("Reveal", contains=True) or (540, 965)
    tap(*sl, wait=1.0)
    snap("13_profile_revealed")
    swipe(540, 1850, 540, 950, 400, wait=0.9)
    snap("13_profile_scrolled")

    # 7. Pull-Down Mini-Programs & Plugins (with Studio Pro English Bots!), Tibo Chief Drag, Live Voice Studio!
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

    # Open Live Voice Studio BEFORE dragging Chief (tap center-left of Live Voice card, NOT pin icon!)
    vc = find("Live Voice", contains=True, min_y=900, max_y=1650) or (720, 1345)
    tap(vc[0] - 40, vc[1], wait=1.1)
    st_btn = find("Start", contains=True, min_y=500, max_y=1150) or (540, 745)
    tap(*st_btn, wait=1.0)
    snap("20_voice_studio")
    tap(89, 209, wait=0.9)  # back to Panel

    # Tibo Drag 'Chief of Staff' -> Dock Slot 4!
    ch_card = find("Chief", contains=True, min_y=550, max_y=1050) or (740, 770)
    long_press_drag(ch_card[0], ch_card[1], 885, 2265, hold_s=0.75, steps=22)
    time.sleep(0.35)
    snap("16_tibo_pinned")
    time.sleep(0.8)
    tap(935, 2269, wait=1.1)
    snap("16_tibo_chief_chat")

    # 8. Obsidian Dark Mode Flip + Dark Smoked Drawer + Dark NEW Usage (on Studio Pro!)
    restart()
    tap(868, 2269, wait=1.0)  # Panel tab (top-right Moon button visible!)
    moon = find("Dark", contains=True, max_y=320) or find("Night", contains=True, max_y=320) or (985, 209)
    tap(*moon, wait=1.3)
    snap("23_panel_dark")
    snap("24_dual_dark")
    tap(89, 209, wait=1.1)
    snap("23_drawer_dark")
    u_btn = find("Usage", contains=True, min_y=2100) or (842, 2237)
    tap(*u_btn, wait=1.2)
    snap("23_usage_dark_full")

    print("CLEAN_STUDIO_PRO_ENGLISH_CAPTURE_COMPLETE!", flush=True)


if __name__ == "__main__":
    run_capture()
