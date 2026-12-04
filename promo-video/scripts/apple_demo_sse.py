#!/usr/bin/env python3
"""Isolated Local Multi-Protocol SSE & Interactive Demo Server for Milo v2.35.7 Ultimate Promo.
- POST /v1/messages          -> Anthropic SSE (Claude Opus 5.5 live thinking_delta + text_delta!)
- POST /v1/chat/completions  -> OpenAI-compatible SSE
- GET  /signin               -> Interactive Google Account Sign-In page for Live Browser Takeover
Port: 127.0.0.1:19888
"""

import json
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = 19888

GOOGLE_SIGNIN_HTML = """<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no" />
<title>登录 - Google 账号</title>
<style>
  * { box-sizing: border-box; margin: 0; padding: 0; -webkit-tap-highlight-color: transparent; }
  html, body { width: 100%; max-width: 390px; overflow-x: hidden; }
  body {
    min-height: 100vh;
    font-family: -apple-system, "PingFang SC", "Roboto", "Helvetica Neue", sans-serif;
    background: #FFFFFF; color: #1F1F1F;
    display: flex; flex-direction: column; justify-content: space-between;
    padding: 36px 24px 28px;
  }
  .top { display: flex; flex-direction: column; }
  .g-logo { width: 44px; height: 44px; margin-bottom: 22px; }
  h1 { font-size: 30px; font-weight: 500; letter-spacing: -0.02em; color: #1F1F1F; }
  .subtitle { font-size: 15px; color: #444746; margin-top: 10px; line-height: 1.5; }
  .app-chip {
    display: inline-flex; align-items: center; gap: 8px; margin-top: 14px;
    padding: 6px 14px 6px 8px; border-radius: 99px;
    border: 1px solid #DADCE0; font-size: 13px; color: #3C4043; width: fit-content;
  }
  .avatar {
    width: 22px; height: 22px; border-radius: 99px; background: #1A73E8; color: #FFF;
    font-size: 12px; font-weight: 600; display: flex; align-items: center; justify-content: center;
  }
  .field-wrap { margin-top: 28px; position: relative; }
  .field {
    width: 100%; height: 56px; border-radius: 8px; padding: 0 16px;
    border: 1.5px solid #747775; font-size: 16px; color: #1F1F1F; background: #FFF;
    display: flex; align-items: center; justify-content: space-between;
    transition: border-color 0.2s ease, box-shadow 0.2s ease;
  }
  .field.focused { border-color: #0B57D0; box-shadow: inset 0 0 0 1px #0B57D0; }
  .field-label {
    position: absolute; top: -9px; left: 12px; background: #FFF; padding: 0 5px;
    font-size: 12px; color: #0B57D0; font-weight: 500;
  }
  .helper { margin-top: 10px; font-size: 13px; color: #0B57D0; font-weight: 500; }
  .notice {
    margin-top: 28px; font-size: 13px; color: #5F6368; line-height: 1.6;
    background: #F8F9FA; border-radius: 12px; padding: 14px 16px;
  }
  .notice b { color: #1F1F1F; font-weight: 600; }
  .actions {
    margin-top: 34px; display: flex; align-items: center; justify-content: space-between;
  }
  .link-btn { font-size: 14px; font-weight: 500; color: #0B57D0; background: none; border: none; padding: 10px 4px; }
  .primary-btn {
    height: 44px; padding: 0 28px; border-radius: 99px; border: none; cursor: pointer;
    background: #0B57D0; color: #FFFFFF; font-size: 15px; font-weight: 500;
    transition: transform 0.15s ease, background 0.25s ease;
  }
  .primary-btn:active { transform: scale(0.96); }
  .primary-btn.done { background: #137333; }
  .footer {
    display: flex; justify-content: space-between; font-size: 12px; color: #5F6368;
    padding-top: 18px; border-top: 1px solid #F1F3F4;
  }
  .step { display: none; }
  .step.active { display: block; }
  .passkey-box {
    margin-top: 26px; padding: 18px; border-radius: 16px;
    border: 1.5px solid #D3E3FD; background: #F0F6FF;
    display: flex; align-items: center; gap: 14px;
  }
  .pk-icon {
    width: 44px; height: 44px; border-radius: 12px; background: #0B57D0; color: #FFF;
    display: flex; align-items: center; justify-content: center; font-size: 20px; flex-shrink: 0;
  }
  .pk-title { font-size: 15px; font-weight: 600; color: #0842A0; }
  .pk-sub { font-size: 13px; color: #444746; margin-top: 3px; }
  .ok-banner {
    margin-top: 28px; padding: 22px 18px; border-radius: 16px;
    background: #E6F4EA; border: 1.5px solid #A8DAB5; text-align: center;
  }
  .ok-check {
    width: 48px; height: 48px; border-radius: 99px; background: #137333; color: #FFF;
    font-size: 26px; font-weight: 700; display: inline-flex; align-items: center; justify-content: center;
    margin-bottom: 12px;
  }
  .ok-title { font-size: 18px; font-weight: 600; color: #0D652D; }
  .ok-sub { font-size: 13px; color: #1E4620; margin-top: 6px; }
</style>
</head>
<body>
  <div class="top">
    <svg class="g-logo" viewBox="0 0 48 48" xmlns="http://www.w3.org/2000/svg">
      <path fill="#EA4335" d="M24 9.5c3.54 0 6.71 1.22 9.21 3.6l6.85-6.85C35.9 2.38 30.47 0 24 0 14.62 0 6.51 5.38 2.56 13.22l7.98 6.19C12.43 13.72 17.74 9.5 24 9.5z"/>
      <path fill="#4285F4" d="M46.98 24.55c0-1.57-.15-3.09-.38-4.55H24v9.02h12.94c-.58 2.96-2.26 5.48-4.78 7.18l7.73 6c4.51-4.18 7.09-10.36 7.09-17.65z"/>
      <path fill="#FBBC05" d="M10.53 28.59c-.48-1.45-.76-2.99-.76-4.59s.27-3.14.76-4.59l-7.98-6.19C.92 16.46 0 20.12 0 24c0 3.88.92 7.54 2.56 10.78l7.97-6.19z"/>
      <path fill="#34A853" d="M24 48c6.48 0 11.93-2.13 15.89-5.81l-7.73-6c-2.15 1.45-4.92 2.3-8.16 2.3-6.26 0-11.57-4.22-13.47-9.91l-7.98 6.19C6.51 42.62 14.62 48 24 48z"/>
    </svg>

    <div id="step1" class="step active">
      <h1>登录</h1>
      <div class="subtitle">使用您的 Google 账号继续访问 <b>Aura Cloud Studio</b></div>
      <div class="field-wrap">
        <div class="field-label">电子邮件地址或电话号码</div>
        <div class="field focused" id="emailField">alex.lin@aurastudio.example</div>
      </div>
      <div class="helper">忘记了电子邮件地址？</div>
      <div class="notice">
        检测到 <b>Milo 安全浏览器接管</b>：登录凭证仅在当前加密会话中由您本人确认，不向模型暴露密码。
      </div>
      <div class="actions">
        <button class="link-btn">创建账号</button>
        <button class="primary-btn" id="btnNext" onclick="goStep2()">下一步</button>
      </div>
    </div>

    <div id="step2" class="step">
      <h1>欢迎回来</h1>
      <div class="app-chip"><span class="avatar">A</span>alex.lin@aurastudio.example</div>
      <div class="passkey-box">
        <div class="pk-icon">🔑</div>
        <div>
          <div class="pk-title">通行密钥验证已就绪</div>
          <div class="pk-sub">点击下方「确认登录」完成安全授权并恢复助手任务</div>
        </div>
      </div>
      <div class="actions">
        <button class="link-btn">改用其他方式</button>
        <button class="primary-btn" id="btnConfirm" onclick="goStep3()">确认登录</button>
      </div>
    </div>

    <div id="step3" class="step">
      <h1>已安全登录</h1>
      <div class="app-chip"><span class="avatar">A</span>alex.lin@aurastudio.example</div>
      <div class="ok-banner">
        <div class="ok-check">✓</div>
        <div class="ok-title">Google 账号授权成功</div>
        <div class="ok-sub">点击右上角「交回」，视觉总监将立即继续导出配色规范</div>
      </div>
    </div>
  </div>

  <div class="footer">
    <span>简体中文</span>
    <span>帮助 · 隐私权 · 条款</span>
  </div>

  <script>
    function goStep2() {
      document.getElementById('step1').classList.remove('active');
      document.getElementById('step2').classList.add('active');
    }
    function goStep3() {
      document.getElementById('step2').classList.remove('active');
      document.getElementById('step3').classList.add('active');
    }
  </script>
</body>
</html>
"""


def pick_demo_stream(messages: list[dict]) -> tuple[list[str], list[str]]:
    sys_text = " ".join(str(m.get("content", "")) for m in messages if m.get("role") == "system")
    if "视觉总监" in sys_text:
        return (
            ["构思极简光影与材质对比…", "锁定瓷白画布与微距倒角反光。"],
            ["建议用 **纯瓷白背景** 搭钛金属微距高光，留白 65%，一眼高级。"],
        )
    if "产品策划" in sys_text:
        return (
            ["拆解核心卖点与传播节奏…"],
            ["聚焦三个动作：**一滑抽屉、一拉托盘、一拖吸合**，每个镜头不超过 2 秒。"],
        )
    return (
        [
            "梳理京都清晨自然光时段与极简建筑动线…\n",
            "按光影层次串联东山、鸭川与岚山三段路线，并匹配独立手冲咖啡馆。",
        ],
        [
            "### 京都三日 · 光影与咖啡\n\n",
            "- **Day 1 · 东山晨光**\n  南禅寺水路阁 → `% Arabica` 东山首店\n\n",
            "- **Day 2 · 鸭川几何**\n  陶板名画之庭 → `Weekenders Coffee`\n\n",
            "- **Day 3 · 岚山静谧**\n  福田美术馆 → 桂川日落延时\n\n",
            "> 避开人流高峰，全程步行与电车无缝衔接。",
        ],
    )


class DemoHandler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass

    def do_GET(self):
        if self.path.startswith("/signin"):
            body = GOOGLE_SIGNIN_HTML.encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        if self.path.endswith("/models"):
            body = json.dumps(
                {
                    "object": "list",
                    "data": [
                        {"id": "claude-opus-5-5", "object": "model"},
                        {"id": "gemini-4-neon", "object": "model"},
                        {"id": "gpt-6.2-sol", "object": "model"},
                    ],
                }
            ).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        self.send_response(404)
        self.end_headers()

    def do_POST(self):
        length = int(self.headers.get("Content-Length", "0"))
        raw = self.rfile.read(length) if length > 0 else b"{}"
        try:
            req = json.loads(raw.decode("utf-8"))
        except Exception:
            req = {}

        messages = req.get("messages", [])
        model = req.get("model", "claude-opus-5-5")
        reasoning_chunks, content_chunks = pick_demo_stream(messages)

        # Anthropic SSE (/v1/messages) for Claude Opus 5.5!
        if self.path.endswith("/messages"):
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream; charset=utf-8")
            self.send_header("Cache-Control", "no-cache")
            self.send_header("Connection", "close")
            self.end_headers()

            def emit_anth(ev: dict):
                line = f"data: {json.dumps(ev, ensure_ascii=False)}\n\n".encode("utf-8")
                self.wfile.write(line)
                self.wfile.flush()

            emit_anth({"type": "message_start", "message": {"usage": {"input_tokens": 128, "output_tokens": 0}}})
            emit_anth({"type": "content_block_start", "index": 0, "content_block": {"type": "thinking"}})
            for chunk in reasoning_chunks:
                for i in range(0, len(chunk), 4):
                    emit_anth({"type": "content_block_delta", "index": 0, "delta": {"type": "thinking_delta", "thinking": chunk[i : i + 4]}})
                    time.sleep(0.035)
            time.sleep(0.18)
            emit_anth({"type": "content_block_start", "index": 1, "content_block": {"type": "text"}})
            for chunk in content_chunks:
                for i in range(0, len(chunk), 3):
                    emit_anth({"type": "content_block_delta", "index": 1, "delta": {"type": "text_delta", "text": chunk[i : i + 3]}})
                    time.sleep(0.028)
            emit_anth({"type": "message_delta", "usage": {"output_tokens": 164}})
            emit_anth({"type": "message_stop"})
            return

        # OpenAI-compatible SSE fallback
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream; charset=utf-8")
        self.send_header("Cache-Control", "no-cache")
        self.send_header("Connection", "close")
        self.end_headers()

        def emit(delta: dict, finish=None):
            payload = {
                "id": "chatcmpl-apple-demo",
                "object": "chat.completion.chunk",
                "model": model,
                "choices": [{"index": 0, "delta": delta, "finish_reason": finish}],
            }
            line = f"data: {json.dumps(payload, ensure_ascii=False)}\n\n".encode("utf-8")
            self.wfile.write(line)
            self.wfile.flush()

        for chunk in reasoning_chunks:
            for i in range(0, len(chunk), 4):
                emit({"reasoning_content": chunk[i : i + 4]})
                time.sleep(0.035)
        time.sleep(0.18)
        for chunk in content_chunks:
            for i in range(0, len(chunk), 3):
                emit({"content": chunk[i : i + 3]})
                time.sleep(0.028)
        emit({}, finish="stop")
        self.wfile.write(b"data: [DONE]\n\n")
        self.wfile.flush()


if __name__ == "__main__":
    srv = ThreadingHTTPServer(("127.0.0.1", PORT), DemoHandler)
    print(f"Apple Demo Server listening on http://127.0.0.1:{PORT}", flush=True)
    srv.serve_forever()
