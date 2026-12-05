#!/usr/bin/env python3
"""Final 7-screen precision finish for Studio Pro English v2.35.8:
1. Swap 11_tk_fullscreen <-> 11_tk_focused (unfocused -> focused Email or phone!)
2. Cleanly restore Studio Pro workspace_state with live English Google Sign-In previewBase64 -> 11_tk_chat_card
3. 09_group_topic2 (# Acoustics)
4. 12_bubble_base / 12_bubble_menu_full / 12_bubble_reacted / 13_profile_frosted on Chief DM
5. 19_proj_detail on Aurora Motion System (2 chats!)
6. 20_voice_studio (Light Mode Live Duplex Voice Studio!)
7. 16_tibo_pinned + 16_tibo_chief_chat (clean 3-tab -> 4-tab Chief of Staff drag!)
8. 23_panel_dark + 24_dual_dark (actual Obsidian Dark Panel tab matching 23_panel_light!)"""

import base64
import json
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path

SERIAL = "emulator-5556"
REPO_ROOT = Path(__file__).resolve().parents[2]
MILOD_BIN = REPO_ROOT / "daemon" / "bin" / "milod"
OUT = Path(__file__).resolve().parents[1] / "public" / "ui_layers_en"
DATA_H1 = Path("/tmp/milo-en-demo-h1")
PORT_H1 = 18887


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
    print(f"  [SNAP] {name}.png ({len(raw)}B)", flush=True)
    return dst


def restart(wait=2.5):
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
            res.append((
                n.attrib.get("text", ""),
                n.attrib.get("content-desc", ""),
                (x1 + x2) // 2,
                (y1 + y2) // 2,
                (x1, y1, x2, y2),
            ))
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


def swap_fullscreen_and_focused():
    """11_tk_fullscreen already had Email or phone blue-focused, while 11_tk_focused had it unfocused -> swap cleanly!"""
    f1 = OUT / "11_tk_fullscreen.png"
    f2 = OUT / "11_tk_focused.png"
    b1, b2 = f1.read_bytes(), f2.read_bytes()
    f1.write_bytes(b2)
    f2.write_bytes(b1)
    print("  [SWAP] Swapped 11_tk_fullscreen (unfocused) <-> 11_tk_focused (blue focused)!", flush=True)


def clean_vd_takeover_and_restart_daemon():
    """Remove any handback auto-reply message in Visual Director # Main and inject crisp live English Google preview JPG!"""
    en_preview = Path(__file__).resolve().parent / "assets" / "google_signin_mobile_en.jpg"
    new_b64 = base64.b64encode(en_preview.read_bytes()).decode("ascii")

    st_path = DATA_H1 / "workspace_state.json"
    st = json.loads(st_path.read_text("utf-8"))

    for b in st.get("bots", []):
        if b.get("name") == "Visual Director":
            # Keep only the original first 2 messages (user prompt + clean assistant browserPreview card!)
            clean_msgs = []
            for m in b.get("messages", []):
                if "我已接管" in m.get("content", "") or "Organizing thoughts" in m.get("content", ""):
                    continue
                if isinstance(m.get("browserPreview"), dict):
                    m["browserPreview"]["previewBase64"] = new_b64
                    m["browserPreview"]["status"] = "WAITING_USER"
                clean_msgs.append(m)
            b["messages"] = clean_msgs[:2]

    payload = json.dumps(st, ensure_ascii=False, indent=2)
    st_path.write_text(payload, "utf-8")
    (DATA_H1 / "workspace_state.json.bak").write_text(payload, "utf-8")

    # Restart milod :18887 cleanly (keeping exact host identity & pairing token!)
    subprocess.run(["pkill", "-f", "/tmp/milo-en-demo-h1"], check=False)
    time.sleep(0.5)
    log = open(f"/tmp/milo-en-demo-{PORT_H1}.log", "a")
    subprocess.Popen([str(MILOD_BIN), "-addr", f"127.0.0.1:{PORT_H1}", "-data", str(DATA_H1)], stdout=log, stderr=log, start_new_session=True)
    time.sleep(2.4)
    adb("reverse", f"tcp:{PORT_H1}", f"tcp:{PORT_H1}")
    print("  [DAEMON] Clean Visual Director takeover card + English Google Sign-In thumbnail synced!", flush=True)


def set_theme_mode(target: str):
    """Switch Appearance & Typography -> Light or Dark cleanly."""
    restart(2.4)
    tap(89, 209, wait=1.0)
    tap(958, 2237, wait=1.1)
    app_xy = find("Appearance", contains=True) or (500, 620)
    tap(*app_xy, wait=1.0)
    if target == "Light":
        xy = find("Porcelain light", contains=True) or find("Light", contains=False, min_y=450, max_y=950) or (460, 660)
    else:
        xy = find("Obsidian low-glare", contains=True) or find("Dark", contains=False, min_y=650, max_y=1150) or (460, 817)
    tap(*xy, wait=1.2)
    restart(2.5)
    print(f"  [THEME] Switched to {target} Mode!", flush=True)


def run_final7():
    swap_fullscreen_and_focused()
    clean_vd_takeover_and_restart_daemon()

    # Ensure Light Mode first!
    set_theme_mode("Light")

    # First unpin any pinned Slot-4 item so Panel has clean 3-tab dock!
    panel_tab = find("Panel", contains=False, min_y=2150) or (662, 2269)
    tap(*panel_tab, wait=1.0)
    unpin_lv = find("Pinned", contains=True, min_y=1100, max_y=1500)
    if unpin_lv:
        # First open Live Voice (in Dock Slot 4) BEFORE unpinning!
        lv_tab = find("Live Voice", contains=False, min_y=2150) or (909, 2269)
        tap(*lv_tab, wait=1.1)
        st_btn = find("Start Voice Chat", contains=True) or (540, 680)
        tap(*st_btn, wait=1.1)
        snap("20_voice_studio")
        # Now unpin Live Voice right from top-right Unpin button!
        up = find("Unpin", contains=True, max_y=300) or (955, 209)
        tap(*up, wait=1.0)
    else:
        # Pin Live Voice briefly -> open -> snap -> unpin!
        pin_lv = find('Pin "Live Voice"', contains=True) or (948, 1284)
        tap(*pin_lv, wait=0.9)
        lv_tab = find("Live Voice", contains=False, min_y=2150) or (909, 2269)
        tap(*lv_tab, wait=1.1)
        st_btn = find("Start Voice Chat", contains=True) or (540, 680)
        tap(*st_btn, wait=1.1)
        snap("20_voice_studio")
        up = find("Unpin", contains=True, max_y=300) or (955, 209)
        tap(*up, wait=1.0)

    # 1. Clean 11_tk_chat_card (Visual Director -> # Main with crisp live English Google Sign-In card!)
    restart(2.5)
    bots_tab = find("Bot", contains=True, min_y=2150) or (539, 2269)
    tap(*bots_tab, wait=1.1)
    vd = find("Visual Director", contains=False, min_y=450, max_y=1200) or (350, 566)
    tap(*vd, wait=1.3)
    mn = find("Main", contains=True, max_y=460)
    if mn: tap(*mn, wait=0.9)
    exp = find("Expand", contains=True)
    if exp: tap(*exp, wait=1.1)
    snap("11_tk_chat_card")
    tap(89, 209, wait=1.0)  # Back to Bots tab

    # 2. 09_group_topic2 (Aura Launch Group -> # Acoustics!)
    grp = find("Aura Launch", contains=True, max_y=550) or (350, 364)
    tap(*grp, wait=1.1)
    ns = nodes()
    ac = next(((cx, cy) for t, d, cx, cy, _ in ns if "acoustics" in (t + d).lower() and cy < 450), (380, 340))
    print(f"  Tapping # Acoustics at {ac}", flush=True)
    tap(*ac, wait=1.1)
    snap("09_group_topic2")
    tap(89, 209, wait=1.0)  # Back to Bots tab

    # 3. 12_bubble_* + 13_profile_frosted on REAL Chief DM!
    ns = nodes()
    ch = next(((cx, cy) for t, d, cx, cy, _ in ns if t == "Chief" and 550 < cy < 1100), (300, 768))
    print(f"  Opening REAL Chief DM at {ch}", flush=True)
    tap(*ch, wait=1.2)
    snap("12_bubble_base")
    ns = nodes()
    print("  [CHIEF MSG NODES]", [(t[:38], cx, cy) for t, d, cx, cy, _ in ns if t and 350 < cy < 1300], flush=True)
    # Find the top user bubble (right-aligned dark bubble, or first message around y=420..650)
    bub = next(((cx, cy) for t, _, cx, cy, _ in ns if cy > 380 and cy < 850 and len(t) > 12), (540, 520))
    swipe(bub[0], bub[1], bub[0], bub[1], 750, wait=1.1)
    snap("12_bubble_menu_full")
    em = next(((cx, cy) for t, d, cx, cy, _ in nodes() if "👍" in (t + d)), (232, 885))
    tap(*em, wait=1.0)
    snap("12_bubble_reacted")
    tap(540, 209, wait=1.2)
    snap("13_profile_frosted")

    # 4. 19_proj_detail on Aurora Motion System (with 2 rich chats!)
    restart(2.5)
    tap(89, 209, wait=1.0)
    pr = find("Projects", contains=False, max_y=600) or (460, 290)
    tap(*pr, wait=1.4)
    au = find("Aurora Motion System", contains=True, min_y=300, max_y=700) or (460, 420)
    print(f"  Tapping Aurora Motion System at {au}", flush=True)
    tap(*au, wait=1.4)
    snap("19_proj_detail")

    # 5. 16_tibo_pinned & 16_tibo_chief_chat (clean 3-tab Panel -> drag Chief of Staff -> Dock Slot 4!)
    restart(2.5)
    panel_tab = find("Panel", contains=False, min_y=2150) or (868, 2269)
    tap(*panel_tab, wait=1.1)
    ch_card = find("Chief of Staff", contains=False, min_y=550, max_y=1000) or (795, 770)
    print(f"  Tibo dragging Chief of Staff from {ch_card} -> (885, 2265)", flush=True)
    long_press_drag(ch_card[0], ch_card[1] - 40, 885, 2265, hold_s=0.75, steps=22)
    time.sleep(0.35)
    snap("16_tibo_pinned")
    time.sleep(0.9)
    slot4 = find("Chief", contains=True, min_y=2150) or (909, 2269)
    tap(*slot4, wait=1.2)
    snap("16_tibo_chief_chat")
    # Unpin Chief of Staff so Panel goes back to clean 3-tab layout for Dark Mode flip!
    up = find("Unpin", contains=True, max_y=320)
    if up:
        tap(*up, wait=0.9)
    else:
        panel_tab = find("Panel", contains=False, min_y=2150) or (662, 2269)
        tap(*panel_tab, wait=0.9)
        unpin_ch = find("Pinned", contains=True, min_y=600, max_y=900) or (935, 704)
        tap(*unpin_ch, wait=0.9)

    # 6. Obsidian Dark Mode -> ACTUAL Dark Panel (23_panel_dark & 24_dual_dark matching 23_panel_light 1:1!)
    set_theme_mode("Dark")
    panel_tab = find("Panel", contains=False, min_y=2150) or (868, 2269)
    print(f"  Opening Obsidian Dark Panel at {panel_tab}", flush=True)
    tap(*panel_tab, wait=1.2)
    snap("23_panel_dark")
    snap("24_dual_dark")

    print("FINAL_7_ENGLISH_COMPLETE!", flush=True)


if __name__ == "__main__":
    run_final7()
