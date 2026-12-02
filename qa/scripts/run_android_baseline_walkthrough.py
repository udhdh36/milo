#!/usr/bin/env python3
"""
Comprehensive Android UI, Interaction, Visual & Extreme Stress Walkthrough for Milo.
Safely checks foreground package and IME visibility before sending KEYCODE_BACK.
"""

import argparse
import json
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import android_qa_driver as qa


def is_ime_visible() -> bool:
    out = qa.run_adb(["shell", "dumpsys", "input_method"], check=False).stdout
    return "mInputShown=true" in out


def hide_ime_if_open() -> None:
    if is_ime_visible():
        qa.keyevent("KEYCODE_BACK")
        time.sleep(0.5)


def ensure_foreground_app() -> None:
    out = qa.run_adb(["shell", "dumpsys", "window"], check=False).stdout
    if qa.PKG not in out or ("mCurrentFocus=" in out and qa.PKG not in [l for l in out.splitlines() if "mCurrentFocus=" in l][0]):
        qa.run_adb(["shell", "am", "start", "-W", "-n", qa.MAIN_ACTIVITY], check=False)
        time.sleep(0.9)


def safe_step(report: dict, name: str, fn):
    t0 = time.time()
    try:
        res = fn()
        report["steps"].append({"name": name, "ok": True, "ms": int((time.time() - t0) * 1000), "detail": res})
    except Exception as exc:
        report["steps"].append({"name": name, "ok": False, "ms": int((time.time() - t0) * 1000), "error": str(exc)})


def snap(shot_dir: Path, xml_dir: Path, idx_name: str):
    p = qa.screencap(shot_dir / f"{idx_name}.png")
    nodes = qa.dump_ui_xml(xml_dir / f"{idx_name}.xml")
    pkg_ok = any(True for _ in nodes)
    naf_count = sum(1 for n in nodes if n["clickable"] and not n["text"] and not n["desc"])
    return {"png": str(p), "nodes": len(nodes), "unlabeledClickable": naf_count}


def find_any(nodes, candidates, clickable_only=False):
    for c in candidates:
        n = qa.find_node(nodes, text_contains=c, clickable_only=clickable_only)
        if n:
            return n
    return None


def main():
    root = Path(__file__).resolve().parents[2]
    parser = argparse.ArgumentParser()
    parser.add_argument("--tag", default="baseline")
    parser.add_argument("--apk", default=str(root / "Milo-v2.35.2.apk"))
    args = parser.parse_args()
    shot_dir = root / "qa" / "screenshots" / "android" / args.tag
    xml_dir = root / "qa" / "runtime" / f"android_{args.tag}_xml"
    shot_dir.mkdir(parents=True, exist_ok=True)
    xml_dir.mkdir(parents=True, exist_ok=True)

    report = {"tag": args.tag, "steps": []}
    serial = qa.wait_for_boot()
    report["serial"] = serial
    w, h = qa.get_screen_size()
    report["screen"] = [w, h]

    qa.run_adb(["reverse", "tcp:8787", "tcp:8787"], check=False)
    qa.run_adb(["install", "-r", args.apk], timeout=90.0)
    qa.run_adb(["shell", "pm", "grant", qa.PKG, "android.permission.POST_NOTIFICATIONS"], check=False)
    qa.run_adb(["logcat", "-c"], check=False)
    qa.run_adb(["shell", "am", "force-stop", qa.PKG], check=False)
    time.sleep(0.5)
    qa.run_adb(["shell", "am", "start", "-W", "-n", qa.MAIN_ACTIVITY])
    time.sleep(2.4)
    hide_ime_if_open()
    ensure_foreground_app()

    # 01: Main Chat view at rest
    safe_step(report, "chat_rest", lambda: snap(shot_dir, xml_dir, "01_chat_rest"))

    # 02: Expand process trace card on current chat message & inspect log sheet
    def test_process_card():
        nodes = qa.dump_ui_xml()
        n_step = find_any(nodes, ["执行 ", "已思考", "正在"])
        if n_step:
            qa.tap(*n_step["center"])
            time.sleep(0.5)
        s_exp = snap(shot_dir, xml_dir, "02_chat_process_expanded")
        n_log = find_any(qa.dump_ui_xml(), ["查看宿主机终端日志"])
        s_log = None
        if n_log:
            qa.tap(*n_log["center"])
            time.sleep(0.6)
            s_log = snap(shot_dir, xml_dir, "03_process_log_sheet")
            qa.keyevent("KEYCODE_BACK")
            time.sleep(0.4)
        return {"expanded": s_exp, "sheet": s_log}
    safe_step(report, "process_trace_and_sheet", test_process_card)

    # 03: Composer Expanded + Model Selector Sheet (Light)
    def test_composer_and_models():
        ensure_foreground_app()
        n_inp = find_any(qa.dump_ui_xml(), ["询问", "运行中", "新聊天"])
        if n_inp:
            qa.tap(*n_inp["center"])
            time.sleep(0.7)
        s_comp = snap(shot_dir, xml_dir, "04_composer_expanded_light")
        n_mdl = find_any(qa.dump_ui_xml(), ["Claude", "GPT", "Gemini", "Orchestrator", "DeepSeek"])
        if n_mdl:
            qa.tap(*n_mdl["center"])
            time.sleep(0.6)
        s_mdl = snap(shot_dir, xml_dir, "05_model_selector_light")
        qa.keyevent("KEYCODE_BACK")
        time.sleep(0.4)
        hide_ime_if_open()
        return {"composer": s_comp, "modelSheet": s_mdl}
    safe_step(report, "composer_and_model_sheet", test_composer_and_models)

    # 04: Left Drawer -> Projects Hub -> Scheduled Tasks
    def test_drawer_projects_tasks():
        ensure_foreground_app()
        qa.tap(int(w * 0.082), int(h * 0.089))
        time.sleep(0.7)
        s_drawer = snap(shot_dir, xml_dir, "06_drawer")
        n_proj = find_any(qa.dump_ui_xml(), ["项目"])
        if n_proj:
            qa.tap(*n_proj["center"])
            time.sleep(0.7)
        s_proj = snap(shot_dir, xml_dir, "07_projects_hub")
        qa.keyevent("KEYCODE_BACK")
        time.sleep(0.5)

        qa.tap(int(w * 0.082), int(h * 0.089))
        time.sleep(0.6)
        n_task = find_any(qa.dump_ui_xml(), ["定时任务"])
        if n_task:
            qa.tap(*n_task["center"])
            time.sleep(0.7)
        s_task = snap(shot_dir, xml_dir, "08_scheduled_tasks")
        qa.keyevent("KEYCODE_BACK")
        time.sleep(0.5)
        return {"drawer": s_drawer, "projects": s_proj, "tasks": s_task}
    safe_step(report, "drawer_projects_tasks", test_drawer_projects_tasks)

    # 05: Settings -> Execution (queue/steer) -> Appearance Dark -> Chat Dark
    def test_settings_and_dark_mode():
        ensure_foreground_app()
        qa.tap(int(w * 0.082), int(h * 0.089))
        time.sleep(0.6)
        n_set = find_any(qa.dump_ui_xml(), ["设置"])
        if n_set:
            qa.tap(*n_set["center"])
        else:
            qa.tap(int(w * 0.65), int(h * 0.90))
        time.sleep(0.6)
        s_root = snap(shot_dir, xml_dir, "09_settings_root")

        n_exec = find_any(qa.dump_ui_xml(), ["默认模型与执行偏好", "执行偏好"])
        if n_exec:
            qa.tap(*n_exec["center"])
            time.sleep(0.6)
        s_exec = snap(shot_dir, xml_dir, "10_settings_execution")
        qa.keyevent("KEYCODE_BACK")
        time.sleep(0.4)

        n_app = find_any(qa.dump_ui_xml(), ["外观与排版", "外观"])
        if n_app:
            qa.tap(*n_app["center"])
            time.sleep(0.5)
        n_dark = find_any(qa.dump_ui_xml(), ["深色"])
        if n_dark:
            qa.tap(*n_dark["center"])
            time.sleep(0.5)
        s_app_dark = snap(shot_dir, xml_dir, "11_settings_appearance_dark")
        qa.keyevent("KEYCODE_BACK")
        time.sleep(0.4)
        qa.keyevent("KEYCODE_BACK")
        time.sleep(0.5)
        s_chat_dark = snap(shot_dir, xml_dir, "12_chat_dark")
        return {"root": s_root, "exec": s_exec, "appearanceDark": s_app_dark, "chatDark": s_chat_dark}
    safe_step(report, "settings_and_dark_mode", test_settings_and_dark_mode)

    # 06: Bot tab & Panel tab (Dark mode), then restore Light mode
    def test_bot_and_panel():
        ensure_foreground_app()
        n_bot = find_any(qa.dump_ui_xml(), ["Bot"])
        if n_bot:
            qa.tap(*n_bot["center"])
            time.sleep(0.7)
        s_bot = snap(shot_dir, xml_dir, "13_bot_messages_dark")
        # Tap first bot item row safely at ~24% vertical
        qa.tap(int(w * 0.5), int(h * 0.24))
        time.sleep(0.7)
        s_bot_chat = snap(shot_dir, xml_dir, "14_bot_detail_dark")
        ensure_foreground_app()
        # Check if still inside bot detail, back out cleanly
        if not find_any(qa.dump_ui_xml(), ["面板"]):
            qa.keyevent("KEYCODE_BACK")
            time.sleep(0.5)
        n_panel = find_any(qa.dump_ui_xml(), ["面板"])
        if n_panel:
            qa.tap(*n_panel["center"])
            time.sleep(0.7)
        s_panel = snap(shot_dir, xml_dir, "15_panel_dark")

        # Return to Chat tab & restore Light mode
        n_chat = find_any(qa.dump_ui_xml(), ["会话"])
        if n_chat:
            qa.tap(*n_chat["center"])
            time.sleep(0.5)
        qa.tap(int(w * 0.082), int(h * 0.089))
        time.sleep(0.6)
        n_set = find_any(qa.dump_ui_xml(), ["设置"])
        if n_set:
            qa.tap(*n_set["center"])
            time.sleep(0.5)
            n_app = find_any(qa.dump_ui_xml(), ["外观与排版", "外观"])
            if n_app:
                qa.tap(*n_app["center"])
                time.sleep(0.4)
                n_light = find_any(qa.dump_ui_xml(), ["浅色"])
                if n_light:
                    qa.tap(*n_light["center"])
                    time.sleep(0.4)
                qa.keyevent("KEYCODE_BACK")
                time.sleep(0.4)
            qa.keyevent("KEYCODE_BACK")
            time.sleep(0.4)
        return {"bot": s_bot, "botChat": s_bot_chat, "panel": s_panel}
    safe_step(report, "bot_and_panel", test_bot_and_panel)

    # 07: Adversarial torture, gfxinfo/meminfo, reconnect, cold restart
    def adversarial_and_perf():
        ensure_foreground_app()
        qa.reset_gfxinfo()
        for _ in range(4):
            qa.swipe(int(w * 0.5), int(h * 0.35), int(w * 0.5), int(h * 0.72), 180)
            time.sleep(0.15)
        for _ in range(4):
            qa.swipe(int(w * 0.5), int(h * 0.72), int(w * 0.5), int(h * 0.35), 180)
            time.sleep(0.15)
        for _ in range(4):
            qa.tap(int(w * 0.50), int(h * 0.92))
            time.sleep(0.1)
            qa.tap(int(w * 0.80), int(h * 0.92))
            time.sleep(0.1)
            qa.tap(int(w * 0.20), int(h * 0.92))
            time.sleep(0.1)
        time.sleep(0.4)
        gfx = qa.collect_gfxinfo()
        mem = qa.collect_meminfo()

        qa.run_adb(["reverse", "--remove-all"], check=False)
        time.sleep(1.5)
        qa.run_adb(["reverse", "tcp:8787", "tcp:8787"], check=False)
        time.sleep(1.8)
        s_reconn = snap(shot_dir, xml_dir, "16_after_reconnect_stress")

        qa.keyevent("KEYCODE_HOME")
        time.sleep(1.2)
        qa.run_adb(["shell", "am", "start", "-W", "-n", qa.MAIN_ACTIVITY])
        time.sleep(1.0)
        qa.run_adb(["shell", "am", "force-stop", qa.PKG])
        time.sleep(0.6)
        qa.run_adb(["shell", "am", "start", "-W", "-n", qa.MAIN_ACTIVITY])
        time.sleep(1.8)
        hide_ime_if_open()
        s_cold = snap(shot_dir, xml_dir, "17_cold_restart_restore")
        return {"gfx": gfx, "mem": mem, "reconnected": s_reconn, "coldRestore": s_cold}
    safe_step(report, "adversarial_and_perf", adversarial_and_perf)

    report["logcatErrors"] = qa.collect_fatal_logcat()
    out_json = root / "qa" / "runtime" / f"android_{args.tag}_report.json"
    out_json.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({"ok": True, "reportPath": str(out_json), "errorCount": len(report["logcatErrors"])}, ensure_ascii=False))


if __name__ == "__main__":
    main()
