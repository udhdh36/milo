#!/usr/bin/env python3
"""Precision patch capture of the remaining 9 Studio Pro English v2.35.8 screen groups.
Removes Lab Linux (:18888) so Studio Pro (:18887) is 100% locked as the SOLE host
(18_hosts_* dual-host screenshots were already captured & verified spotless!)."""

import base64
import json
import os
import re
import subprocess
import time
import urllib.request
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


def pair_only_studio_pro_english():
    # Stop Lab Linux daemon (:18888) so Studio Pro (:18887) is 100% the ONLY host!
    subprocess.run(["pkill", "-f", "/tmp/milo-en-demo-h2"], check=False)
    adb("reverse", f"tcp:{PORT_H1}", f"tcp:{PORT_H1}")

    adb("shell", "pm", "clear", "com.nexusai.app")
    time.sleep(0.45)
    adb("shell", "pm", "grant", "com.nexusai.app", "android.permission.POST_NOTIFICATIONS")
    adb("shell", "pm", "grant", "com.nexusai.app", "android.permission.RECORD_AUDIO")
    adb("shell", "am", "start", "-n", "com.nexusai.app/.MainActivity")
    time.sleep(2.2)

    tok = (DATA_H1 / "local_auth_token").read_text().strip()
    req = urllib.request.Request(f"http://127.0.0.1:{PORT_H1}/v1/pair/offer", headers={"Authorization": f"Bearer {tok}"})
    offer = json.loads(urllib.request.urlopen(req, timeout=5).read())["offer"]
    offer["n"] = "Studio Pro"
    offer["os"] = "MACOS"
    b64 = base64.urlsafe_b64encode(json.dumps(offer, separators=(",", ":")).encode()).decode().rstrip("=")
    uri = f"milo://pair#offer={b64}"

    adb("shell", "am", "start", "-a", "android.intent.action.VIEW", "-d", f"'{uri}'", "com.nexusai.app")
    time.sleep(1.8)
    btn = find("连接", contains=False, min_y=1200, max_y=1550) or find("Connect", contains=False, min_y=1200, max_y=1550) or (734, 1345)
    tap(*btn, wait=2.8)

    # Set English via Settings -> Language -> English
    tap(89, 209, wait=1.0)
    tap(958, 2237, wait=1.1)
    lang_xy = find("语言", contains=True) or find("Language", contains=True)
    if lang_xy:
        tap(*lang_xy, wait=0.9)
        en_xy = find("English", contains=True)
        if en_xy:
            tap(*en_xy, wait=0.9)
    restart(2.6)

    # Assert Studio Pro + English!
    tap(89, 209, wait=1.1)
    if not (find("Kyoto Minimal", contains=True) and find("Projects", contains=True)):
        raise RuntimeError(f"Failed to verify Studio Pro English! Nodes: {[t for t,_,_,_,_ in nodes() if t][:20]}")
    tap(960, 209, wait=0.7)
    print("LOCKED: Studio Pro SOLE HOST in 100% Native English!", flush=True)


def open_drawer_item(substr: str, wait=1.3):
    tap(89, 209, wait=1.0)
    xy = find(substr, contains=True)
    if not xy:
        raise RuntimeError(f"Drawer item '{substr}' not found! Nodes: {[t for t,_,_,_,_ in nodes() if t][:20]}")
    tap(*xy, wait=wait)


def crop_google_signin_preview(full_png: Path, out_jpg: Path):
    """Crop the real live English Google Sign-In viewport from 11_tk_fullscreen.png into a crisp mobile preview JPG."""
    swift_code = f'''
import AppKit
let img = NSImage(contentsOfFile: "{full_png}")!
let rep = NSBitmapImageRep(data: img.tiffRepresentation!)!
let cropRect = CGRect(x: 0, y: 270, width: 1080, height: 1520)
let cg = rep.cgImage!.cropping(to: cropRect)!
let dstRep = NSBitmapImageRep(cgImage: cg)
let jpg = dstRep.representation(using: .jpeg, properties: [.compressionFactor: 0.88])!
try! jpg.write(to: URL(fileURLWithPath: "{out_jpg}"))
'''
    subprocess.run(["swift", "-"], input=swift_code, text=True, check=True)


def run_patch():
    pair_only_studio_pro_english()

    # =========================================================================
    # GROUP A: Kyoto Minimal Photo Route -> Context Ring (05_neon_context_full) & Fork Sheet (08_fork_sheet_full)
    # =========================================================================
    open_drawer_item("Kyoto Minimal")
    ns = nodes()
    print("  [KYOTO NODES]", [(t, d, cx, cy) for t, d, cx, cy, _ in ns if (t or d) and cy > 1400], flush=True)

    # Context Ring: try exact content-desc first, else exact measured pixel center (666, 2118)!
    ctx_xy = next(((cx, cy) for t, d, cx, cy, _ in ns if any(k in (t + d).lower() for k in ("context", "token", "%")) and cy > 1950), (666, 2118))
    print(f"  Tapping Context Ring at {ctx_xy}", flush=True)
    tap(*ctx_xy, wait=1.2)
    snap("05_neon_context_full")
    tap(540, 520, wait=0.7)

    # Fork Sheet: find content-desc 'Fork' or 'Branch' or exact 4-icon row around y=1575 (icon 2 or 3!)
    ns = nodes()
    fk_xy = next(((cx, cy) for t, d, cx, cy, _ in ns if any(k in (t + d).lower() for k in ("fork", "branch", "分叉")) and 1400 < cy < 1800), None)
    if not fk_xy:
        # Collect all clickable icon nodes in y=1500..1650 sorted by x
        row_icons = sorted([(cx, cy, t, d) for t, d, cx, cy, _ in ns if 1500 <= cy <= 1640 and cx < 500])
        print("  [FORK ROW ICONS]", row_icons, flush=True)
        fk_xy = (row_icons[3][0], row_icons[3][1]) if len(row_icons) >= 4 else (257, 1575)
    print(f"  Tapping Fork icon at {fk_xy}", flush=True)
    tap(*fk_xy, wait=1.2)
    snap("08_fork_sheet_full")
    adb("shell", "input", "keyevent", "4"); time.sleep(0.7)

    # =========================================================================
    # GROUP B: Aura Launch Group -> # Key Visual (09_group_topic1) & # Acoustics (09_group_topic2)
    # =========================================================================
    tap(539, 2269, wait=1.0)  # Bots tab
    grp = find("Aura Launch", contains=True) or (500, 410)
    tap(*grp, wait=1.2)
    snap("09_group_topic1")
    t2 = find("Acoustics", contains=True, max_y=450) or (460, 345)
    tap(*t2, wait=1.0)
    snap("09_group_topic2")
    tap(89, 209, wait=1.0)  # Back to Bots tab

    # =========================================================================
    # GROUP C: Visual Director -> Side Chats (10_side_*) + Real English Google Browser Takeover (11_tk_*)
    # =========================================================================
    vd = find("Visual Director", contains=False, min_y=450, max_y=1200) or find("Visual Director", contains=True, min_y=450, max_y=1200)
    tap(*vd, wait=1.2)
    sc1 = find("Palette", contains=True, max_y=460)
    if sc1: tap(*sc1, wait=1.0)
    snap("10_side_color")
    sc3 = find("Spring Curves", contains=True, max_y=460)
    if sc3: tap(*sc3, wait=1.0)
    snap("10_side_motion_pre")
    snap("10_side_motion_post")

    # Back to # Main for Browser Takeover!
    mn = find("Main", contains=True, max_y=460) or (135, 345)
    tap(*mn, wait=1.0)
    exp = find("Expand", contains=True)
    if exp:
        tap(*exp, wait=1.1)
    ns = nodes()
    print("  [VD MAIN NODES]", [(t, d, cx, cy) for t, d, cx, cy, _ in ns if (t or d) and cy > 1400], flush=True)
    tk_btn = find("Take Over", contains=True, min_y=1300) or find("Take over", contains=True, min_y=1300) or (303, 1995)
    print(f"  Tapping Take Over at {tk_btn}", flush=True)
    tap(*tk_btn, wait=6.0)  # Load real https://accounts.google.com/?hl=en !
    snap("11_tk_fullscreen")
    # Tap Email or phone box cleanly
    tap(390, 1255, wait=1.2)
    snap("11_tk_focused")
    hb = find("Hand", contains=True, max_y=360) or find("Return", contains=True, max_y=360) or (830, 214)
    print(f"  Tapping Hand Back at {hb}", flush=True)
    tap(*hb, wait=1.2)
    snap("11_tk_handback")
    tap(96, 214, wait=1.2)  # Close fullscreen back to chat card!
    snap("11_tk_chat_card")
    tap(89, 209, wait=1.0)  # Back to Bots tab

    # =========================================================================
    # GROUP D: Chief DM -> Bubble Reaction (12_bubble_*) + Profile Frosted (13_profile_frosted)
    # =========================================================================
    ch = find("Chief", contains=False, min_y=600, max_y=1300) or (500, 960)
    print(f"  Opening Chief DM at {ch}", flush=True)
    tap(*ch, wait=1.2)
    snap("12_bubble_base")
    ns = nodes()
    print("  [CHIEF CHAT NODES]", [(t[:32], cx, cy) for t, d, cx, cy, _ in ns if t and 300 < cy < 1500], flush=True)
    # Long-press the dark user message bubble (top message around y=500..700)
    usr_msg = next(((cx, cy) for t, _, cx, cy, _ in ns if "sync" in t.lower() or "track" in t.lower() or "status" in t.lower() or (cy > 380 and cy < 900 and cx > 400)), (620, 560))
    print(f"  Long-pressing Chief bubble at {usr_msg}", flush=True)
    swipe(usr_msg[0], usr_msg[1], usr_msg[0], usr_msg[1], 750, wait=1.1)
    snap("12_bubble_menu_full")
    em = next(((cx, cy) for t, d, cx, cy, _ in nodes() if "👍" in (t + d)), (232, 885))
    tap(*em, wait=1.0)
    snap("12_bubble_reacted")

    # Profile Frosted (before poke!)
    tap(540, 209, wait=1.2)
    snap("13_profile_frosted")
    tap(89, 209, wait=0.9)
    tap(89, 209, wait=0.9)

    # =========================================================================
    # GROUP E: Projects Hub + Project Detail + Scheduled Tasks (100% settled, Studio Pro!)
    # =========================================================================
    restart(2.5)
    tap(89, 209, wait=1.1)
    pr = find("Projects", contains=False, max_y=600) or (460, 290)
    tap(*pr, wait=1.4)
    snap("19_proj_hub")
    au = find("Aurora Motion", contains=True) or (500, 440)
    tap(*au, wait=1.4)
    snap("19_proj_detail")

    restart(2.5)
    tap(89, 209, wait=1.1)
    tk = find("Scheduled Tasks", contains=True, max_y=700) or (460, 445)
    tap(*tk, wait=1.4)
    snap("19_tasks_all")
    en_pill = find("Enabled", contains=True, max_y=450) or (340, 355)
    tap(*en_pill, wait=1.1)
    snap("19_tasks_enabled")

    # =========================================================================
    # GROUP F: Live Voice Studio (20_voice_studio) + Tibo Chief of Staff Drag (16_tibo_*)
    # =========================================================================
    restart(2.5)
    tap(868, 2269, wait=1.1)  # Panel tab
    vc = find("Live Voice", contains=True, min_y=900, max_y=1650) or (720, 1345)
    tap(vc[0] - 40, vc[1] - 40, wait=1.2)
    ns = nodes()
    print("  [VOICE NODES]", [(t, d, cx, cy) for t, d, cx, cy, _ in ns if t or d], flush=True)
    st_btn = find("Start", contains=True, min_y=450, max_y=1400) or find("Connect", contains=True, min_y=450, max_y=1400)
    if st_btn:
        tap(*st_btn, wait=1.1)
    snap("20_voice_studio")
    tap(89, 209, wait=1.0)  # Back to Panel

    # Tibo Drag 'Chief of Staff' -> Dock Slot 4!
    ch_card = find("Chief of Staff", contains=True, min_y=500, max_y=1050) or (740, 770)
    print(f"  Long-press dragging Chief of Staff from {ch_card} -> (885, 2265)", flush=True)
    long_press_drag(ch_card[0], ch_card[1], 885, 2265, hold_s=0.75, steps=22)
    time.sleep(0.35)
    snap("16_tibo_pinned")
    time.sleep(0.9)
    tap(935, 2269, wait=1.2)
    snap("16_tibo_chief_chat")

    # =========================================================================
    # GROUP G: REAL Obsidian Dark Mode via Settings -> Appearance & Typography -> Dark!
    # =========================================================================
    restart(2.5)
    tap(89, 209, wait=1.0)
    tap(958, 2237, wait=1.1)  # Settings
    app_xy = find("Appearance", contains=True) or (500, 620)
    tap(*app_xy, wait=1.1)
    dk_xy = find("Dark", contains=False, min_y=600, max_y=1200) or find("Obsidian low-glare", contains=True) or (460, 880)
    print(f"  Switching to Obsidian Dark Mode at {dk_xy}", flush=True)
    tap(*dk_xy, wait=1.3)
    restart(2.6)

    tap(868, 2269, wait=1.2)  # Panel tab (Dark!)
    snap("23_panel_dark")
    snap("24_dual_dark")
    tap(89, 209, wait=1.2)    # Dark Smoked Drawer!
    snap("23_drawer_dark")
    u_btn = find("Usage", contains=True, min_y=2100) or (842, 2237)
    tap(*u_btn, wait=1.3)     # Dark NEW Usage Popover!
    snap("23_usage_dark_full")

    # Also update google_signin_mobile_en.jpg from live 11_tk_fullscreen.png & refresh 11_tk_chat_card in Light mode if needed!
    en_preview = Path(__file__).resolve().parent / "assets" / "google_signin_mobile_en.jpg"
    crop_google_signin_preview(OUT / "11_tk_fullscreen.png", en_preview)
    print(f"  Saved live English Google Sign-In preview to {en_preview} ({en_preview.stat().st_size}B)", flush=True)

    # Restore Light Mode and patch previewBase64 in DATA_H1 so 11_tk_chat_card has crisp live English preview!
    st_path = DATA_H1 / "workspace_state.json"
    st = json.loads(st_path.read_text("utf-8"))
    new_b64 = base64.b64encode(en_preview.read_bytes()).decode("ascii")
    patched = 0
    for b in st.get("bots", []):
        for msg in b.get("messages", []):
            if isinstance(msg.get("browserPreview"), dict):
                msg["browserPreview"]["previewBase64"] = new_b64
                patched += 1
        for sc in b.get("sideChats", []):
            for msg in sc.get("messages", []):
                if isinstance(msg.get("browserPreview"), dict):
                    msg["browserPreview"]["previewBase64"] = new_b64
                    patched += 1
    if patched:
        payload = json.dumps(st, ensure_ascii=False, indent=2)
        st_path.write_text(payload, "utf-8")
        (DATA_H1 / "workspace_state.json.bak").write_text(payload, "utf-8")
        print(f"  Patched {patched} browserPreview thumbnails with live English Google Sign-In!", flush=True)
        # Restart milod :18887 cleanly
        subprocess.run(["pkill", "-f", "/tmp/milo-en-demo-h1"], check=False)
        time.sleep(0.5)
        log = open(f"/tmp/milo-en-demo-{PORT_H1}.log", "a")
        subprocess.Popen([str(MILOD_BIN), "-addr", f"127.0.0.1:{PORT_H1}", "-data", str(DATA_H1)], stdout=log, stderr=log, start_new_session=True)
        time.sleep(2.2)

    # Switch back to Light Mode and re-snap 11_tk_chat_card cleanly!
    tap(200, 500, wait=0.6)
    tap(958, 2237, wait=1.1)
    app_xy = find("Appearance", contains=True) or (500, 620)
    tap(*app_xy, wait=1.0)
    lt_xy = find("Light", contains=False, min_y=500, max_y=1100) or find("Porcelain light", contains=True) or (460, 680)
    tap(*lt_xy, wait=1.2)
    restart(2.6)
    tap(539, 2269, wait=1.0)
    vd = find("Visual Director", contains=False, min_y=450, max_y=1200) or find("Visual Director", contains=True, min_y=450, max_y=1200)
    tap(*vd, wait=1.2)
    mn = find("Main", contains=True, max_y=460) or (135, 345)
    tap(*mn, wait=1.0)
    exp = find("Expand", contains=True)
    if exp:
        tap(*exp, wait=1.1)
    snap("11_tk_chat_card")

    print("ENGLISH_PATCH_COMPLETE!", flush=True)


if __name__ == "__main__":
    run_patch()
