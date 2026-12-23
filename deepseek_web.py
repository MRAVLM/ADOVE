"""پل وب دیپ‌سیک بدون کلید API (سبک KeylessAgent).

این ماژول بدون هیچ کلید API و بدون کتابخانه اضافه، با Chrome DevTools Protocol
به چت وب دیپ‌سیک وصل می‌شود. از پروفایل اختصاصی Chrome که KeylessAgent می‌سازد
استفاده می‌کند؛ کاربر یک بار در آن وارد حساب دیپ‌سیک می‌شود و بعد از آن همه
درخواست‌ها با همان نشست انجام می‌شود.

نمونه استفاده::

    from deepseek_web import DeepSeekWeb
    bridge = DeepSeekWeb(config)
    html = bridge.ask(prompt)
"""
from __future__ import annotations

import json
import logging
import os
import subprocess
import time
import urllib.parse
import urllib.request
from pathlib import Path

try:
    from websockets.sync.client import connect as ws_connect
except Exception:  # pragma: no cover
    ws_connect = None  # type: ignore[assignment]

log = logging.getLogger("adove.deepseek")

DEEPSEEK_URL = "https://chat.deepseek.com/"
CHROME_CANDIDATES = [
    r"C:\Program Files\Google\Chrome\Application\chrome.exe",
    r"C:\Program Files (x86)\Google\Chrome\Application\chrome.exe",
    r"C:\Program Files\Chromium\Application\chrome.exe",
    r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
    "/usr/bin/google-chrome",
    "/usr/bin/chromium",
    "/usr/bin/chromium-browser",
    "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
]

# اسکریپت‌های تزریق‌شده در صفحه. همه‌جا مقدار برمی‌گردانند و خطا را هم می‌گیرند
# تا یک تغییر کوچک در DOM باعث از کار افتادن کل حلقه نشود.
JS_STATE = r"""
(() => {
  const sels = [".ds-markdown.ds-assistant-message-main-content", ".ds-message .ds-markdown"];
  let nodes = [];
  for (const s of sels) { nodes = document.querySelectorAll(s); if (nodes.length) break; }
  const last = nodes.length ? nodes[nodes.length - 1] : null;
  let text = last ? (last.innerText || "") : "";
  let code = "";
  if (last) {
    const pres = [...last.querySelectorAll("pre code, pre")];
    let best = "";
    for (const p of pres) {
      const t = p.innerText || "";
      if (t.length > best.length) best = t;
    }
    code = best;
  }
  const stop = !!document.querySelector(
    '[role="button"][aria-label="Stop" i], button[aria-label="Stop" i], .ds-button--filled[aria-label="Stop" i]'
  );
  const ta = document.querySelector("textarea");
  const bodyTail = document.body ? document.body.innerText.slice(-400) : "";
  return JSON.stringify({
    count: nodes.length,
    len: text.length,
    codeLen: code.length,
    stop: stop,
    ta: !!ta,
    taVal: ta ? ta.value.length : -1,
    tail: bodyTail,
  });
})()
"""

JS_DISMISS = r"""
(() => {
  const btns = [...document.querySelectorAll("button, [role=button]")];
  const b = btns.find(x => /Accept all cookies|Necessary cookies only/i.test(x.innerText || ""));
  if (b) { b.click(); return "clicked"; }
  return "none";
})()
"""

JS_FILL = r"""
((text) => {
  const ta = document.querySelector("textarea");
  if (!ta) return "no-textarea";
  ta.focus();
  const setter = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value").set;
  setter.call(ta, text);
  ta.dispatchEvent(new Event("input", { bubbles: true }));
  ta.dispatchEvent(new Event("change", { bubbles: true }));
  return "ok:" + ta.value.length;
})
"""

JS_SEND = r"""
(() => {
  const sels = [
    'div:has(> input[type="file"]) ~ div [role="button"].ds-button--filled',
    'div:has(> input[type="file"]) ~ * [role="button"].ds-button--primary',
    '[role="button"].ds-button--primary.ds-button--filled',
    '[role="button"].ds-button--filled.ds-button--circle',
    'button[type="submit"]'
  ];
  for (const s of sels) {
    let els = [];
    try { els = [...document.querySelectorAll(s)]; } catch (e) { continue; }
    for (const el of els.reverse()) {
      const disabled = el.disabled || el.getAttribute("aria-disabled") === "true" ||
        /ds-button--disabled/.test(el.className || "");
      const r = el.getBoundingClientRect();
      if (!disabled && r.width > 0 && r.height > 0) { el.click(); return "clicked"; }
    }
  }
  return "none";
})()
"""

JS_READ = r"""
(() => {
  const sels = [".ds-markdown.ds-assistant-message-main-content", ".ds-message .ds-markdown"];
  let nodes = [];
  for (const s of sels) { nodes = document.querySelectorAll(s); if (nodes.length) break; }
  const last = nodes.length ? nodes[nodes.length - 1] : null;
  let text = last ? (last.innerText || "") : "";
  let code = "";
  if (last) {
    const pres = [...last.querySelectorAll("pre code, pre")];
    let best = "";
    for (const p of pres) {
      const t = p.innerText || "";
      if (t.length > best.length) best = t;
    }
    code = best;
  }
  return JSON.stringify({ text: text, code: code });
})()
"""

ERROR_PATTERNS = (
    "Something went wrong",
    "The server is busy",
    "server is busy",
    "Message is too long",
    "Sorry, that's beyond my current scope",
    "An error occurred",
)


def _default_profile() -> Path:
    """پروفایل اختصاصی KeylessAgent را برمی‌گرداند."""
    local = os.environ.get("LOCALAPPDATA")
    if local:
        return Path(local) / "KeylessAgent" / "chrome-profile"
    return Path.home() / ".local" / "share" / "KeylessAgent" / "chrome-profile"


def _find_chrome(config: dict) -> str:
    """مسیر Chrome را از config یا مسیرهای شناخته‌شده پیدا می‌کند."""
    settings = config.get("keyless", {}) or {}
    configured = str(settings.get("chrome_path") or "").strip()
    if configured and Path(configured).exists():
        return configured
    for candidate in CHROME_CANDIDATES:
        if Path(candidate).exists():
            return candidate
    raise RuntimeError(
        "Chrome پیدا نشد. مسیر آن را در config.yaml بخش keyless.chrome_path بگذارید."
    )


class DeepSeekWeb:
    """ارسال پرامپت به چت وب دیپ‌سیک و گرفتن پاسخ، مثل یک کاربر واقعی."""

    def __init__(self, config: dict) -> None:
        self.config = config
        self.settings = config.get("keyless", {}) or {}
        self.port = int(self.settings.get("debug_port", 9222))
        profile = str(self.settings.get("profile_dir") or "").strip()
        self.profile = Path(profile) if profile else _default_profile()
        self.timeout = int(self.settings.get("reply_timeout", 1200))
        self.poll = float(self.settings.get("poll_seconds", 2.0))
        self.quiet = float(self.settings.get("quiet_seconds", 6.0))
        self.connect_timeout = int(self.settings.get("connect_timeout", 60))
        self._ws = None
        self._ws_url = ""
        self._msg_id = 0
        self._tab_id = ""
        self._cookies_done = False
        self._pending = ""

    # ------------------------- اتصال به مرورگر -------------------------
    def _http(self, path: str, method: str = "GET") -> object:
        """یک درخواست به HTTP دیباگ Chrome می‌فرستد."""
        req = urllib.request.Request(f"http://127.0.0.1:{self.port}{path}", method=method)
        with urllib.request.urlopen(req, timeout=10) as response:
            return json.loads(response.read().decode("utf-8", "replace"))

    def _browser_up(self) -> bool:
        try:
            self._http("/json/version")
            return True
        except Exception:
            return False

    def _ensure_browser(self) -> None:
        """اگر Chrome دیباگ‌پورت بالا نیست، آن را با پروفایل KeylessAgent اجرا می‌کند."""
        if self._browser_up():
            return
        chrome = _find_chrome(self.config)
        self.profile.mkdir(parents=True, exist_ok=True)
        args = [
            chrome,
            f"--remote-debugging-port={self.port}",
            f"--user-data-dir={self.profile}",
            "--no-first-run",
            "--no-default-browser-check",
            "--window-size=1280,900",
            "--window-position=40,40",
            "about:blank",
        ]
        log.info("اجرای Chrome با پروفایل KeylessAgent روی پورت %d", self.port)
        subprocess.Popen(args, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        deadline = time.time() + self.connect_timeout
        while time.time() < deadline:
            time.sleep(1)
            if self._browser_up():
                return
        raise RuntimeError(
            f"Chrome روی پورت {self.port} بالا نیامد. "
            "یک بار «keyless chrome» یا Chrome را با همین پروفایل باز کنید."
        )

    def _find_tab(self) -> dict | None:
        for tab in self._http("/json"):  # type: ignore[union-attr]
            if tab.get("type") == "page" and "deepseek.com" in str(tab.get("url", "")):
                return tab
        return None

    def _open_tab(self) -> str:
        """تب دیپ‌سیک را پیدا یا باز می‌کند و آدرس وب‌سوکت آن را می‌دهد."""
        tab = self._find_tab()
        if tab is None:
            tab = self._http(f"/json/new?{DEEPSEEK_URL}", "PUT")
            if isinstance(tab, list):  # بعضی نسخه‌ها لیست برمی‌گردانند
                tab = tab[0]
        return str(tab.get("webSocketDebuggerUrl", ""))

    def _connect(self) -> None:
        if ws_connect is None:
            raise RuntimeError("بسته websockets نصب نیست؛ pip install websockets")
        self._ensure_browser()
        if self._ws is not None:
            return
        ws_url = self._open_tab()
        if not ws_url:
            raise RuntimeError("تب دیپ‌سیک باز نشد.")
        self._ws = ws_connect(ws_url, max_size=50_000_000)
        self._ws_url = ws_url
        self._call("Page.enable")
        self._call("Runtime.enable")

    def _call(self, method: str, params: dict | None = None) -> dict:
        """یک دستور CDP می‌فرستد و جواب همان شناسه را برمی‌گرداند."""
        if self._ws is None:
            raise RuntimeError("اتصال به Chrome برقرار نیست.")
        self._msg_id += 1
        current = self._msg_id
        self._ws.send(json.dumps({"id": current, "method": method, "params": params or {}}))
        deadline = time.time() + 60
        while time.time() < deadline:
            message = json.loads(self._ws.recv())
            if message.get("id") == current:
                if "error" in message:
                    raise RuntimeError(f"خطای CDP در {method}: {message['error']}")
                return message.get("result", {}) or {}
        raise RuntimeError(f"پاسخ CDP برای {method} نرسید.")

    def _evaluate(self, expression: str) -> str:
        """یک عبارت جاوااسکریپت را اجرا و مقدار متنی آن را برمی‌گرداند."""
        result = self._call("Runtime.evaluate", {
            "expression": expression, "returnByValue": True, "awaitPromise": True,
        })
        return str((result.get("result") or {}).get("value") or "")

    # ------------------------- کار با صفحه -------------------------
    def _new_chat(self) -> None:
        """صفحه را روی چت تازه دیپ‌سیک می‌گذارد و منتظر آماده شدن کادر متن می‌ماند."""
        self._call("Page.navigate", {"url": DEEPSEEK_URL})
        deadline = time.time() + 45
        while time.time() < deadline:
            time.sleep(0.5)
            state = self._state()
            if state.get("ta"):
                if not self._cookies_done:
                    try:
                        self._evaluate(JS_DISMISS)
                    except Exception:
                        pass
                    self._cookies_done = True
                return
        raise RuntimeError(
            "کادر متن دیپ‌سیک پیدا نشد. یک بار Chrome پروفایل KeylessAgent را باز کنید "
            "و در https://chat.deepseek.com وارد شوید."
        )

    def _state(self) -> dict:
        try:
            return json.loads(self._evaluate(JS_STATE) or "{}")
        except Exception:
            return {}

    def _fill(self, text: str) -> bool:
        """متن را در کادر پیام می‌گذارد و طول آن را بررسی می‌کند."""
        expression = f"{JS_FILL}({json.dumps(text, ensure_ascii=False)})"
        answer = self._evaluate(expression)
        return answer.startswith("ok:")

    def _press_enter(self) -> None:
        """دکمه ارسال را می‌زند؛ اگر نبود، Enter را در کادر متن فشار می‌دهد.

        اول پنجره به جلو می‌آید و دکمه ارسال با JS کلیک می‌شود (مطمئن‌تر از
        کلید صفحه‌کلید وقتی پنجره پشت پنجره‌های دیگر است). اگر دکمه‌ای پیدا
        نشد، Enter با CDP فرستاده می‌شود."""
        try:
            self._call("Page.bringToFront")
        except Exception:
            pass
        clicked = self._evaluate(JS_SEND)
        if clicked == "clicked":
            return
        try:
            self._evaluate('(() => { const ta = document.querySelector("textarea"); if (ta) ta.focus(); })()')
        except Exception:
            pass
        base = {"key": "Enter", "code": "Enter", "windowsVirtualKeyCode": 13,
                "nativeVirtualKeyCode": 13}
        self._call("Input.dispatchKeyEvent", {"type": "rawKeyDown", **base})
        self._call("Input.dispatchKeyEvent", {"type": "char", "text": "\r", **base})
        self._call("Input.dispatchKeyEvent", {"type": "keyUp", **base})

    def _wait_reply(self, started: float) -> str:
        """تا پایان پاسخ مدل صبر می‌کند و متن یا بلوک کد را برمی‌گرداند."""
        deadline = time.time() + self.timeout
        last_len = -1
        stable_since = 0.0
        resend_done = False
        nudge = 0.0
        try:
            self._call("Page.bringToFront")
        except Exception:
            pass
        delay = min(self.poll, 0.5)
        while time.time() < deadline:
            time.sleep(delay)
            delay = self.poll
            state = self._state()
            if state.get("stop"):
                # بهینه‌سازی: هنگام نوشتن پاسخ هر چند ثانیه یک فریم گرفته می‌شود
                # تا تب غیرفعال متن را به‌روز نکند و پاسخ ناقص خوانده نشود.
                if time.time() - nudge > 4:
                    nudge = time.time()
                    try:
                        self._call("Page.bringToFront")
                        self._call("Page.captureScreenshot", {"format": "jpeg", "quality": 10})
                    except Exception:
                        pass
                last_len = -1
                stable_since = 0.0
                continue
            length = int(state.get("len", 0))
            tail = str(state.get("tail") or "")
            if length == 0:
                # دیپ‌سیک پیام‌ها را مجازی رندر می‌کند؛ اگر تب فعال نباشد متن در DOM
                # نمی‌آید. هر چند ثانیه صفحه را به جلو می‌آوریم و یک رندر سبک می‌گیریم.
                if (int(state.get("taVal", 0) or 0) == 0 and time.time() - nudge > 8):
                    nudge = time.time()
                    try:
                        self._call("Page.bringToFront")
                        self._call("Page.captureScreenshot", {"format": "jpeg", "quality": 10})
                    except Exception:
                        pass
                # اگر ارسال اثر نکرد و متن هنوز در کادر است، یک بار دوباره بفرست.
                if (not resend_done and time.time() - started > 8
                        and int(state.get("taVal", 0) or 0) > 0):
                    resend_done = True
                    log.warning("ارسال اول انجام نشد؛ دوباره ارسال می‌شود.")
                    self._fill(self._pending)
                    self._press_enter()
                    started = time.time()
                if any(p in tail for p in ERROR_PATTERNS):
                    raise RuntimeError(f"دیپ‌سیک خطا داد: {tail[:160]}")
                continue
            if length != last_len:
                last_len = length
                stable_since = time.time()
                continue
            if time.time() - stable_since >= self.quiet:
                # بهینه‌سازی: پیش از پایان، یک فریم تازه گرفته می‌شود تا مطمئن شود
                # متن واقعاً تمام شده و فقط رندر تب متوقف نشده است.
                try:
                    self._call("Page.bringToFront")
                    self._call("Page.captureScreenshot", {"format": "jpeg", "quality": 10})
                except Exception:
                    pass
                time.sleep(0.6)
                check = self._state()
                check_len = int(check.get("len", 0) or 0)
                if check.get("stop") or check_len != length:
                    last_len = check_len if check_len else -1
                    stable_since = time.time()
                    continue
                if any(p in tail and length < 200 for p in ERROR_PATTERNS):
                    raise RuntimeError(f"دیپ‌سیک خطا داد: {tail[:160]}")
                raw = json.loads(self._evaluate(JS_READ) or "{}")
                text = str(raw.get("text") or "")
                code = str(raw.get("code") or "")
                if len(code) >= 200 and "<" in code:
                    return code
                return text
        raise RuntimeError(
            f"پاسخ دیپ‌سیک در {self.timeout} ثانیه کامل نشد "
            f"(تعداد کاراکتر تا این لحظه: {max(last_len, 0)})."
        )

    # ------------------------- واسط اصلی -------------------------
    def ask(self, prompt: str) -> str:
        """پرامپت را در چت تازه می‌فرستد و پاسخ کامل را برمی‌گرداند."""
        if not prompt.strip():
            raise RuntimeError("پرامپت خالی است.")
        self._connect()
        self._new_chat()
        if not self._fill(prompt):
            # اتصال ممکن است کهنه شده باشد؛ یک بار دوباره وصل می‌شویم.
            self.close()
            self._connect()
            self._new_chat()
            if not self._fill(prompt):
                raise RuntimeError("نوشتن پرامپت در کادر دیپ‌سیک انجام نشد.")
        self._pending = prompt
        started = time.time()
        self._press_enter()
        log.info("پرامپت (%d کاراکتر) به دیپ‌سیک فرستاده شد؛ منتظر پاسخ...", len(prompt))
        answer = self._wait_reply(started)
        log.info("پاسخ دیپ‌سیک رسید: %d کاراکتر در %.1f ثانیه",
                 len(answer), time.time() - started)
        return answer

    def close(self) -> None:
        """اتصال وب‌سوکت را می‌بندد؛ خود Chrome باز می‌ماند تا ورود حفظ شود."""
        try:
            if self._ws is not None:
                self._ws.close()
        except Exception:
            pass
        self._ws = None
