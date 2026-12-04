#!/usr/bin/env python3
"""Dual-Port Local OpenAI-Compatible SSE Streaming Server:
  - http://127.0.0.1:19998/v1  -> 100% Chinese (ZH) reasoning_content + content
  - http://127.0.0.1:19999/v1  -> 100% Pure English (EN, zero Chinese chars!)
Drives real milod + Noise_NK-v2 E2EE + real Milo Android live animations!
"""

import json
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


def pick_script(lang: str, messages: list[dict]) -> tuple[list[str], list[str]]:
    sys_text = " ".join(
        str(m.get("content", "")) for m in messages if m.get("role") == "system"
    )
    sys_lo = sys_text.lower()

    if lang == "en":
        if "architect" in sys_lo:
            return (
                [
                    "Checking Noise_NK-v2 frame headers and monotonic messageSeq across all 4 native clients...",
                    "Confirmed zero-allocation 64-packet bitmap replay with 6ms LAN latency.",
                ],
                [
                    "**Architecture Ready**: `milod` stays the encrypted source of truth across Android, macOS, and Linux.\n\n",
                    "- **6ms LAN sync** via Noise_NK-v2\n",
                    "- **Lossless replay** via monotonic `messageSeq`",
                ],
            )
        if "reviewer" in sys_lo or "security" in sys_lo or "pr " in sys_lo:
            return (
                [
                    "Auditing fail-closed E2EE handshake and host public key pinning...",
                    "Verified Ask-Approval gate blocks shell commands until confirmed on mobile.",
                ],
                [
                    "**Security Audit Passed** ✓\n\n",
                    "1. Host public key pinning active (X25519 + ChaCha20)\n",
                    "2. Tiered `Ask Approval` blocks unsafe shell commands\n",
                    "3. Full QA suite green: **148/148 tests passing**",
                ],
            )
        if "chief" in sys_lo or "dispatcher" in sys_lo:
            return (
                [
                    "Decomposing release objective into parallel specialist tracks...",
                    "Assigning protocol audit, Android 120Hz physics check, and QA regression.",
                ],
                [
                    "On it! Dispatched **3 parallel tickets** across your local engines:\n\n",
                    "1. **Architect** — Lock Noise_NK-v2 sync contract\n",
                    "2. **PR Reviewer** — Verify security & QA gates\n",
                    "3. **Full-Stack Dev** — Ship 120Hz Android build",
                ],
            )
        if "full-stack" in sys_lo or "dev" in sys_lo or "engineer" in sys_lo:
            return (
                [
                    "Validating Android Kotlin + C++20 JNI spring solver frame budget...",
                    "Pull-down shelves and Tibo dock pinning locked at 120fps.",
                ],
                [
                    "**Android Build Verified** ⚡\n\n",
                    "Kotlin + C++20 JNI physics engine running at steady **120fps** with zero frame drops.",
                ],
            )
        # Main Chat Tab (EN)
        return (
            [
                "Inspecting MiloWireCodec.kt AEAD decryption and 64-packet replay window...\n",
                "1. Validate ChaCha20-Poly1305 nonce ordering prior to payload decode.\n",
                "2. Track the latest 64 packet sequences in a single ULong bitmask for O(1) zero-GC protection.\n",
                "3. Cross-check parity with Go daemon/internal/crypto and macOS Swift clients.",
            ],
            [
                "### Noise_NK-v2 Sliding Replay Window\n\n",
                "Track the last 64 sequences in a single `ULong` bitmask for **O(1) zero-allocation** replay rejection:\n\n",
                "```kotlin\n",
                "fun acceptSeq(seq: Long): Boolean {\n",
                "    if (seq > maxSeq) {\n",
                "        val shift = (seq - maxSeq).toInt()\n",
                "        window = if (shift >= 64) 1uL else (window shl shift) or 1uL\n",
                "        maxSeq = seq\n",
                "        return true\n",
                "    }\n",
                "    val diff = (maxSeq - seq).toInt()\n",
                "    if (diff >= 64 || ((window shr diff) and 1uL) != 0uL) return false\n",
                "    window = window or (1uL shl diff)\n",
                "    return true\n",
                "}\n",
                "```\n\n",
                "> Verified across 100k out-of-order packets with zero heap allocations.",
            ],
        )

    # Chinese (ZH)
    if "架构师" in sys_text:
        return (
            [
                "分析四端协议边界与 Noise_NK-v2 握手链路…",
                "确认增量同步采用单调递增 messageSeq 与 64 包位图防重放。",
            ],
            [
                "**架构结论**：由本机 Go `milod` 统一状态真源，Android / macOS / Linux 四端共享同一增量契约。\n\n",
                "- **6ms 局域网同步**：Noise_NK-v2 全程端到端加密\n",
                "- **断线无损重放**：按 `messageSeq` 自动补帧不丢消息",
            ],
        )
    if "审查" in sys_text:
        return (
            [
                "扫描端到端加密握手与权限边界…",
                "核对 Fail-Closed 校验：无未鉴权明文回退路径。",
            ],
            [
                "**安全审查通过** ✓\n\n",
                "1. 宿主机公钥钉扎已生效（X25519 + ChaCha20）\n",
                "2. `需审批` 档位严格拦截写文件与终端命令\n",
                "3. 全栈回归测试 **148/148 全部绿灯**",
            ],
        )
    if "幕僚长" in sys_text:
        return (
            [
                "正在拆解发布目标并评估子任务依赖…",
                "已规划 3 张并行工单：协议架构、安全回归与原生联调。",
            ],
            [
                "收到！已将发布目标拆解为 **3 项并行工单** 派发给专职队友：\n\n",
                "1. **架构师** — 锁定 Noise_NK-v2 增量同步契约\n",
                "2. **PR 审查官** — 跑通安全与全栈自动化门禁\n",
                "3. **全栈工程师** — 完成 Android 120Hz 物理动效联调",
            ],
        )
    if "全栈" in sys_text:
        return (
            [
                "核查 Android C++20 JNI 弹簧引擎与 120Hz 帧率预算…",
                "确认下拉托盘与 Tibo 拖拽均稳定满帧。",
            ],
            [
                "**原生构建就绪** ⚡\n\n",
                "Kotlin + C++20 JNI 弹簧物理引擎实测稳定 **120fps**，零掉帧交付。",
            ],
        )
    # Main Chat Tab (ZH)
    return (
        [
            "正在解析 WireCodec 帧结构与 64 包防重放滑动窗口需求…\n",
            "1. 核对 ChaCha20-Poly1305 AEAD 解密与 Nonce 严格递增顺序。\n",
            "2. 采用单个 ULong 64 位位图追踪最高序号，实现 O(1) 零分配防重放校验。\n",
            "3. 交叉核对 Go daemon 与 macOS / Linux 客户端协议完全一致。",
        ],
        [
            "### Noise_NK-v2 滑动窗口防重放实现\n\n",
            "用单个 `ULong` 64 位位图追踪 `maxSeq` 之前 64 个数据包，实现 **O(1) 零 GC 校验**：\n\n",
            "```kotlin\n",
            "fun acceptSeq(seq: Long): Boolean {\n",
            "    if (seq > maxSeq) {\n",
            "        val shift = (seq - maxSeq).toInt()\n",
            "        window = if (shift >= 64) 1uL else (window shl shift) or 1uL\n",
            "        maxSeq = seq\n",
            "        return true\n",
            "    }\n",
            "    val diff = (maxSeq - seq).toInt()\n",
            "    if (diff >= 64 || ((window shr diff) and 1uL) != 0uL) return false\n",
            "    window = window or (1uL shl diff)\n",
            "    return true\n",
            "}\n",
            "```\n\n",
            "> 已通过 10 万包跨端乱序压测，零内存分配。",
        ],
    )


def make_handler(lang: str):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, fmt, *args):
            pass

        def do_GET(self):
            if "balance" in self.path:
                cur = "USD" if lang == "en" else "CNY"
                bal = "42.80" if lang == "en" else "128.50"
                body = json.dumps(
                    {
                        "is_available": True,
                        "balance_infos": [{"currency": cur, "total_balance": bal, "granted_balance": "10.00", "topped_up_balance": bal}],
                    }
                ).encode()
            elif "models" in self.path:
                body = json.dumps(
                    {"object": "list", "data": [{"id": "deepseek-reasoner", "object": "model"}, {"id": "deepseek-chat", "object": "model"}]}
                ).encode()
            else:
                body = b'{"ok":true}'
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def do_POST(self):
            length = int(self.headers.get("Content-Length", "0"))
            raw = self.rfile.read(length) if length > 0 else b"{}"
            try:
                payload = json.loads(raw.decode("utf-8"))
            except Exception:
                payload = {}

            messages = payload.get("messages", [])
            model = payload.get("model", "deepseek-reasoner")
            stream = payload.get("stream", True)
            reasoning_chunks, answer_chunks = pick_script(lang, messages)

            if not stream:
                full = "".join(answer_chunks)
                body = json.dumps(
                    {
                        "id": f"chatcmpl-milo-{lang}",
                        "object": "chat.completion",
                        "model": model,
                        "choices": [{"index": 0, "message": {"role": "assistant", "content": full}, "finish_reason": "stop"}],
                        "usage": {"prompt_tokens": 140, "completion_tokens": 260, "total_tokens": 400},
                    }
                ).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
                return

            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream; charset=utf-8")
            self.send_header("Cache-Control", "no-cache")
            self.send_header("Connection", "close")
            self.end_headers()

            def emit(delta: dict, finish_reason=None):
                chunk = {
                    "id": f"chatcmpl-milo-{lang}",
                    "object": "chat.completion.chunk",
                    "model": model,
                    "choices": [{"index": 0, "delta": delta, "finish_reason": finish_reason}],
                }
                self.wfile.write(f"data: {json.dumps(chunk, ensure_ascii=False)}\n\n".encode("utf-8"))
                self.wfile.flush()

            # Smooth live reasoning stream (~2.2s)
            step_r = 7 if lang == "en" else 4
            for seg in reasoning_chunks:
                for i in range(0, len(seg), step_r):
                    emit({"reasoning_content": seg[i : i + step_r]})
                    time.sleep(0.032)
                time.sleep(0.08)

            # Smooth live Markdown + code stream (~2.0s)
            step_a = 9 if lang == "en" else 5
            for seg in answer_chunks:
                for i in range(0, len(seg), step_a):
                    emit({"content": seg[i : i + step_a]})
                    time.sleep(0.022)

            emit({}, finish_reason="stop")
            self.wfile.write(b"data: [DONE]\n\n")
            self.wfile.flush()

    return Handler


if __name__ == "__main__":
    s_zh = ThreadingHTTPServer(("127.0.0.1", 19998), make_handler("zh"))
    s_en = ThreadingHTTPServer(("127.0.0.1", 19999), make_handler("en"))
    t1 = threading.Thread(target=s_zh.serve_forever, daemon=True)
    t2 = threading.Thread(target=s_en.serve_forever, daemon=True)
    t1.start()
    t2.start()
    print("Dual Demo SSE Servers ready: ZH=:19998, EN=:19999", flush=True)
    while True:
        time.sleep(60)
