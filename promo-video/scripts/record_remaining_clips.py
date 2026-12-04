#!/usr/bin/env python3
"""Records clean remaining real 60fps Milo clips (01, 04, 05, 06, 07) on emulator-5554,
starting from a clean relaunch so navigation state is 100% deterministic.
"""

import json
import subprocess
import time
from pathlib import Path

SERIAL = "emulator-5554"
OUT_DIR = Path(__file__).resolve().parents[1] / "public" / "clips"
INSPECT_DIR = Path("/tmp/milo_clip_check")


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


def dragdrop(x1: int, y1: int, x2: int, y2: int, dur_ms: int = 1150, wait: float = 0.0):
    adb("shell", "input", "draganddrop", str(x1), str(y1), str(x2), str(y2), str(dur_ms))
    if wait > 0:
        time.sleep(wait)


def back(wait: float = 0.5):
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    if wait > 0:
        time.sleep(wait)


def relaunch_clean():
    adb("shell", "am", "force-stop", "com.nexusai.app")
    time.sleep(0.4)
    adb("shell", "am", "start", "-n", "com.nexusai.app/.MainActivity")
    time.sleep(2.2)


def record_clip(name: str, actions_fn, thumb_frac: float = 0.62):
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
    time.sleep(0.45)
    events = []

    def mark(label: str):
        events.append({"label": label, "t": round(time.monotonic() - t0, 3)})

    try:
        actions_fn(mark)
    finally:
        time.sleep(0.45)
        adb("shell", "pkill", "-2", "screenrecord", check=False)
        try:
            proc.wait(timeout=6)
        except subprocess.TimeoutExpired:
            proc.kill()
        time.sleep(0.4)

    adb("pull", remote, str(raw_local))
    adb("shell", "rm", "-f", remote, check=False)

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

    probe = subprocess.check_output(
        ["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", str(final_local)],
        text=True,
    ).strip()
    dur = float(probe)

    INSPECT_DIR.mkdir(parents=True, exist_ok=True)
    subprocess.run(
        [
            "ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
            "-ss", f"{dur * thumb_frac:.2f}", "-i", str(final_local),
            "-frames:v", "1", str(INSPECT_DIR / f"{name}.png"),
        ],
        check=True,
    )
    print(f"Recorded {name}.mp4: {dur:.2f}s | events={events}")
    return {"file": f"clips/{name}.mp4", "duration": round(dur, 3), "events": events}


def main():
    meta_path = OUT_DIR / "clips_meta.json"
    meta = json.loads(meta_path.read_text("utf-8")) if meta_path.exists() else {}

    relaunch_clean()

    # -------------------------------------------------------------------------
    # CLIP 1: Chat Tab + Floating '+' Popover + Full-Screen Push Drawer + Bot Chat
    # -------------------------------------------------------------------------
    def rec_chat(mark):
        time.sleep(0.35)
        mark("plus_open")
        tap(106, 2060, 1.15)       # Open '+' Liquid Glass popover & reveal Model pill!
        mark("plus_close")
        back(0.45)
        mark("drawer_open")
        tap(88, 210, 1.25)         # Open full-screen push drawer
        mark("drawer_close")
        tap(960, 600, 0.45)        # Spring drawer closed
    meta["01_chat_morph"] = record_clip("01_chat_morph", rec_chat, thumb_frac=0.72)

    # -------------------------------------------------------------------------
    # CLIP 4: ★ Bot Tab + Contacts A-Z + PULL-DOWN DARK MINI-PROGRAMS + Open Sheet!
    # -------------------------------------------------------------------------
    tap(540, 2235, 0.85)  # Switch cleanly to Bot Tab!
    tap(420, 215, 0.5)    # Ensure on '消息' sub-tab
    def rec_bot_miniprograms(mark):
        time.sleep(0.6)            # Show populated Bots (幕僚长, 架构师, PR审查官, 全栈工程师)
        mark("contacts_tab")
        tap(660, 215, 0.95)        # Switch to '联系人' A-Z Pinyin directory!
        mark("messages_tab")
        tap(420, 215, 0.65)        # Back to '消息'
        mark("pulldown_miniprograms")
        swipe(540, 520, 540, 1780, 620, 1.35)  # ★ Silky pull-down revealing Dark Mini-Programs!
        mark("open_prompt_studio")
        tap(165, 360, 1.35)        # Open '提示词工坊' spring modal bottom sheet!
        mark("close_prompt_studio")
        back(0.45)
    meta["04_bot_miniprograms"] = record_clip("04_bot_miniprograms", rec_bot_miniprograms, thumb_frac=0.58)

    # Close mini-program shelf
    swipe(540, 1680, 540, 480, 280, 0.5)

    # -------------------------------------------------------------------------
    # CLIP 5: ★ Panel Tab + PULL-DOWN DARK PLUGINS VAULT + Live Toggle Flips!
    # -------------------------------------------------------------------------
    tap(860, 2235, 0.85)  # Switch cleanly to Panel Tab!
    def rec_panel_plugins(mark):
        time.sleep(0.65)           # Show Quiet Luxury Bento Panel (77% · 3/3 Online!)
        mark("pulldown_plugins")
        swipe(540, 520, 540, 1800, 620, 0.85)  # ★ Silky pull-down revealing Dark Plugin Vault!
        mark("toggle_notion_on")
        tap(935, 705, 0.65)        # Flip 'Notion 同步' switch ON!
        mark("toggle_browser_on")
        tap(935, 1105, 0.65)       # Flip '网页浏览' switch ON!
        mark("toggle_memory_on")
        tap(935, 1505, 0.75)       # Flip '长期记忆' switch ON!
        mark("close_plugins")
        swipe(540, 1850, 540, 500, 380, 0.5)
    meta["05_panel_plugins"] = record_clip("05_panel_plugins", rec_panel_plugins, thumb_frac=0.58)

    # -------------------------------------------------------------------------
    # CLIP 6: ★ Real Tibo Drag-and-Drop Pin to Liquid Glass Bottom Dock!
    # -------------------------------------------------------------------------
    def rec_tibo_drag(mark):
        time.sleep(0.5)
        mark("tibo_drag_start")
        dragdrop(280, 1920, 860, 2235, 1150, 0.0)  # Long-press '绘画' and drag straight into Dock!
        mark("tibo_snapped")
        time.sleep(1.3)            # Show '已将「绘画」固定到底栏第 4 格' + 4-item Dock!
        mark("open_pinned_drawing")
        tap(860, 2235, 1.15)       # Tap newly pinned '绘画' tab!
    meta["06_tibo_drag"] = record_clip("06_tibo_drag", rec_tibo_drag, thumb_frac=0.52)

    # Return to Panel Tab (tab 3 = x=640 when 4 tabs) and unpin '绘画' for clean theme flip!
    tap(640, 2235, 0.6)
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
        tap(540, 2235, 0.85)       # Switch to Bot Tab in Obsidian Dark!
        mark("dark_bot_miniprograms")
        swipe(540, 520, 540, 1780, 520, 1.0)  # Pull-down Mini-Programs in Obsidian Dark!
        mark("dark_back_to_panel")
        swipe(540, 1680, 540, 480, 260, 0.35)
        tap(860, 2235, 0.7)
        mark("flip_to_light")
        tap(980, 285, 0.85)        # Flip back to Porcelain Light!
    meta["07_theme_flip"] = record_clip("07_theme_flip", rec_theme_flip, thumb_frac=0.62)

    meta_path.write_text(json.dumps(meta, indent=2), encoding="utf-8")
    print("DONE RE-RECORDING CLEAN CLIPS!")


if __name__ == "__main__":
    main()
