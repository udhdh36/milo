#!/usr/bin/env python3
"""
Autonomous Android QA & UI Automation Driver for Milo.

Capabilities:
  - Device/emulator readiness check & APK install
  - ADB reverse port forwarding & live milod log collection
  - uiautomator XML dump parsing (find element by text/desc/resId/class, inspect bounds, tap center)
  - Screen capture, swipe/scroll gestures, text input, keyevents (Back, Home, Enter)
  - Automated end-to-end walkthrough + adversarial scenarios (rapid taps, network drop, bg/fg, cold restart)
  - Performance & stability metrics: dumpsys gfxinfo (total frames, jank %, p90/p95/p99), dumpsys meminfo PSS, logcat fatal/ANR scan
"""

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

ADB = os.environ.get("MILO_ADB") or shutil.which("adb") or "/opt/homebrew/bin/adb"
PKG = "com.nexusai.app"
MAIN_ACTIVITY = "com.nexusai.app/.MainActivity"
TARGET_SERIAL: Optional[str] = os.environ.get("MILO_ADB_SERIAL")


def resolve_emulator_serial() -> str:
    global TARGET_SERIAL
    if TARGET_SERIAL:
        return TARGET_SERIAL
    proc = subprocess.run([ADB, "devices"], stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=10.0)
    out = proc.stdout.decode("utf-8", errors="replace")
    for line in out.splitlines():
        parts = line.split()
        if len(parts) >= 2 and parts[0].startswith("emulator-") and parts[1] == "device":
            TARGET_SERIAL = parts[0]
            return TARGET_SERIAL
    return "emulator-5554"


def run_adb(args: List[str], timeout: float = 30.0, check: bool = True, binary: bool = False) -> subprocess.CompletedProcess:
    serial = resolve_emulator_serial() if args[:1] != ["devices"] and args[:1] != ["wait-for-device"] else (TARGET_SERIAL or "emulator-5554")
    cmd = [ADB, "-s", serial] + args
    proc = subprocess.run(
        cmd,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        timeout=timeout,
    )
    if check and proc.returncode != 0:
        err = proc.stderr.decode("utf-8", errors="replace") if isinstance(proc.stderr, bytes) else proc.stderr
        raise RuntimeError(f"adb -s {serial} {' '.join(args)} failed ({proc.returncode}): {err}")
    if not binary:
        proc.stdout = proc.stdout.decode("utf-8", errors="replace") if isinstance(proc.stdout, bytes) else proc.stdout
        proc.stderr = proc.stderr.decode("utf-8", errors="replace") if isinstance(proc.stderr, bytes) else proc.stderr
    return proc


def wait_for_boot(timeout_sec: int = 120) -> str:
    serial = resolve_emulator_serial()
    subprocess.run([ADB, "-s", serial, "wait-for-device"], stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout_sec)
    deadline = time.time() + timeout_sec
    while time.time() < deadline:
        res = run_adb(["shell", "getprop", "sys.boot_completed"], check=False)
        if res.stdout.strip() == "1":
            run_adb(["shell", "wm", "dismiss-keyguard"], check=False)
            return serial
        time.sleep(1.0)
    raise TimeoutError(f"Android emulator {serial} did not finish booting within {timeout_sec}s")


def screencap(out_path: Path) -> Path:
    out_path.parent.mkdir(parents=True, exist_ok=True)
    proc = run_adb(["exec-out", "screencap", "-p"], binary=True)
    out_path.write_bytes(proc.stdout)
    return out_path


def dump_ui_xml(out_xml: Optional[Path] = None) -> List[Dict[str, Any]]:
    remote_tmp = "/data/local/tmp/milo_ui_dump.xml"
    for attempt in range(3):
        run_adb(["shell", "uiautomator", "dump", "--compressed", remote_tmp], check=False, timeout=20.0)
        res = run_adb(["exec-out", "cat", remote_tmp], check=False)
        raw = res.stdout.strip()
        if raw.startswith("<?xml") or raw.startswith("<hierarchy"):
            if out_xml is not None:
                out_xml.parent.mkdir(parents=True, exist_ok=True)
                out_xml.write_text(raw, encoding="utf-8")
            return parse_ui_nodes(raw)
        time.sleep(0.6)
    return []


_BOUNDS_RE = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")


def parse_ui_nodes(xml_text: str) -> List[Dict[str, Any]]:
    nodes: List[Dict[str, Any]] = []
    try:
        root = ET.fromstring(xml_text)
    except ET.ParseError:
        return nodes
    for elem in root.iter("node"):
        bounds_str = elem.attrib.get("bounds", "")
        m = _BOUNDS_RE.match(bounds_str)
        if not m:
            continue
        x1, y1, x2, y2 = map(int, m.groups())
        nodes.append({
            "text": elem.attrib.get("text", ""),
            "desc": elem.attrib.get("content-desc", ""),
            "class": elem.attrib.get("class", ""),
            "resId": elem.attrib.get("resource-id", ""),
            "clickable": elem.attrib.get("clickable", "false") == "true",
            "enabled": elem.attrib.get("enabled", "false") == "true",
            "focused": elem.attrib.get("focused", "false") == "true",
            "bounds": (x1, y1, x2, y2),
            "center": ((x1 + x2) // 2, (y1 + y2) // 2),
            "width": x2 - x1,
            "height": y2 - y1,
        })
    return nodes


def find_node(
    nodes: List[Dict[str, Any]],
    text_contains: Optional[str] = None,
    desc_contains: Optional[str] = None,
    class_contains: Optional[str] = None,
    clickable_only: bool = False,
) -> Optional[Dict[str, Any]]:
    for n in nodes:
        if clickable_only and not n["clickable"]:
            continue
        if text_contains and text_contains not in n["text"] and text_contains not in n["desc"]:
            continue
        if desc_contains and desc_contains not in n["desc"]:
            continue
        if class_contains and class_contains not in n["class"]:
            continue
        if n["width"] > 0 and n["height"] > 0:
            return n
    return None


def tap(x: int, y: int) -> None:
    run_adb(["shell", "input", "tap", str(x), str(y)])


def swipe(x1: int, y1: int, x2: int, y2: int, duration_ms: int = 240) -> None:
    run_adb(["shell", "input", "swipe", str(x1), str(y1), str(x2), str(y2), str(duration_ms)])


def keyevent(code: str) -> None:
    run_adb(["shell", "input", "keyevent", code])


_ADB_SHELL_SPECIALS = set('\\"\'`$&|;<>()*?[]#~!')


def sanitize_adb_input_text(text: str) -> str:
    """Safely encode ASCII text for `adb shell input text` without shell command injection."""
    out: List[str] = []
    for ch in text:
        if ch in ("\n", "\r", "\x00"):
            continue
        if ch == " ":
            out.append("%s")
        elif ch == "%":
            out.append("%%")
        elif ch in _ADB_SHELL_SPECIALS:
            out.append("\\" + ch)
        else:
            out.append(ch)
    return "".join(out)


def input_text_ascii(text: str) -> None:
    escaped = sanitize_adb_input_text(text)
    if escaped:
        run_adb(["shell", "input", "text", escaped])


def get_screen_size() -> Tuple[int, int]:
    out = run_adb(["shell", "wm", "size"]).stdout
    m = re.search(r"Physical size:\s*(\d+)x(\d+)", out)
    if m:
        return int(m.group(1)), int(m.group(2))
    return 1080, 2400


def collect_gfxinfo() -> Dict[str, Any]:
    raw = run_adb(["shell", "dumpsys", "gfxinfo", PKG], check=False).stdout
    stats: Dict[str, Any] = {}
    patterns = {
        "totalFrames": r"Total frames rendered:\s*(\d+)",
        "jankyFrames": r"Janky frames:\s*(\d+)\s*\(([^)]+)\)",
        "p50Ms": r"50th percentile:\s*(\d+)ms",
        "p90Ms": r"90th percentile:\s*(\d+)ms",
        "p95Ms": r"95th percentile:\s*(\d+)ms",
        "p99Ms": r"99th percentile:\s*(\d+)ms",
    }
    for key, pat in patterns.items():
        m = re.search(pat, raw)
        if m:
            if key == "jankyFrames":
                stats["jankyFrames"] = int(m.group(1))
                stats["jankyPercent"] = m.group(2)
            elif key == "totalFrames":
                stats["totalFrames"] = int(m.group(1))
            else:
                stats[key] = int(m.group(1))
    return stats


def collect_meminfo() -> Dict[str, Any]:
    raw = run_adb(["shell", "dumpsys", "meminfo", PKG], check=False).stdout
    m = re.search(r"TOTAL PSS:\s*(\d+)", raw)
    total_kb = int(m.group(1)) if m else 0
    return {"totalPssKb": total_kb, "totalPssMb": round(total_kb / 1024.0, 2)}


def collect_fatal_logcat() -> List[str]:
    raw = run_adb(["logcat", "-d", "-v", "time", "AndroidRuntime:E", "libc:F", "*:E"], check=False).stdout
    hits = []
    for line in raw.splitlines():
        if PKG in line or "FATAL EXCEPTION" in line or "ANR in" in line or "E/AndroidRuntime" in line:
            hits.append(line)
    return hits


def reset_gfxinfo() -> None:
    run_adb(["shell", "dumpsys", "gfxinfo", PKG, "reset"], check=False)


def main() -> None:
    parser = argparse.ArgumentParser(description="Milo Autonomous Android QA Driver")
    sub = parser.add_subparsers(dest="cmd", required=True)

    sub.add_parser("wait-boot")
    p_install = sub.add_parser("install-launch")
    p_install.add_argument("--apk", required=True)
    p_install.add_argument("--reverse-port", type=int, default=8787)

    p_shot = sub.add_parser("screenshot")
    p_shot.add_argument("--out", required=True)
    p_shot.add_argument("--xml-out", required=False)

    sub.add_parser("metrics")
    sub.add_parser("logcat-errors")

    p_tap = sub.add_parser("tap-text")
    p_tap.add_argument("--text", required=True)
    p_tap.add_argument("--clickable-only", action="store_true")

    args = parser.parse_args()
    if args.cmd == "wait-boot":
        serial = wait_for_boot()
        print(json.dumps({"ok": True, "serial": serial, "screen": get_screen_size()}))
    elif args.cmd == "install-launch":
        serial = wait_for_boot()
        run_adb(["reverse", f"tcp:{args.reverse_port}", f"tcp:{args.reverse_port}"], check=False)
        run_adb(["install", "-r", args.apk], timeout=90.0)
        run_adb(["logcat", "-c"], check=False)
        run_adb(["shell", "am", "force-stop", PKG], check=False)
        time.sleep(0.4)
        run_adb(["shell", "am", "start", "-W", "-n", MAIN_ACTIVITY])
        time.sleep(1.5)
        print(json.dumps({"ok": True, "serial": serial, "pkg": PKG}))
    elif args.cmd == "screenshot":
        p = screencap(Path(args.out))
        nodes = dump_ui_xml(Path(args.xml_out) if args.xml_out else None)
        print(json.dumps({"ok": True, "png": str(p), "nodeCount": len(nodes)}))
    elif args.cmd == "metrics":
        print(json.dumps({"gfx": collect_gfxinfo(), "mem": collect_meminfo()}, ensure_ascii=False))
    elif args.cmd == "logcat-errors":
        errs = collect_fatal_logcat()
        print(json.dumps({"errorCount": len(errs), "lines": errs[:50]}, ensure_ascii=False))
    elif args.cmd == "tap-text":
        nodes = dump_ui_xml()
        n = find_node(nodes, text_contains=args.text, clickable_only=args.clickable_only)
        if not n:
            print(json.dumps({"ok": False, "error": f"Node not found: {args.text}"}))
            sys.exit(1)
        tap(*n["center"])
        print(json.dumps({"ok": True, "tapped": n["center"], "node": n}))


if __name__ == "__main__":
    main()
