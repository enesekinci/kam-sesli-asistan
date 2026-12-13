#!/usr/bin/env python3
"""Claude Code hook -> KAM Telegram bildirimi.

Stop / Notification hook'u olarak calisir. Hemen bir bekleyici surec baslatir ve
cikar (Claude Code'u bekletmez). Bekleyici, sure dolunca sohbet hala ayni yerde
duruyorsa (transcript degismemisse) Telegram'a kisa bir mesaj atar.

Gizlilik: yalnizca proje adi, olay turu ve son asistan mesajindan kisa, maskeli bir
parca gonderilir. Anahtar/token gorunumlu dizgiler maskelenir.
"""
import json
import os
import re
import subprocess
import sys
import time
import urllib.parse
import urllib.request
from pathlib import Path

HOME = Path.home()
BASE = HOME / ".openjarvis"
STATE = BASE / "state" / "cc-notify"
ANNOUNCE = BASE / "state" / "announce"
LOG = BASE / "logs" / "cc-notify.log"
SECRETS = BASE / "secrets.env"
DEFAULT_CHAT = os.environ.get("JARVIS_TELEGRAM_CHAT", "")

DELAY = {
    "Stop": int(os.environ.get("CC_NOTIFY_STOP_DELAY", "300")),
    "Notification": int(os.environ.get("CC_NOTIFY_NOTIF_DELAY", "60")),
}

SECRET_PATTERNS = [
    re.compile(r"(?i)(pass(word)?|parola|sifre|şifre|token|secret|api[_-]?key|bearer)\s*[:=]?\s*\S+"),
    re.compile(r"\b[A-Za-z0-9_\-]{24,}\b"),          # uzun anahtar benzeri dizgiler
    re.compile(r"\b\d{6,}:[A-Za-z0-9_\-]{20,}\b"),    # telegram bot token
]


def log(msg: str) -> None:
    try:
        LOG.parent.mkdir(parents=True, exist_ok=True)
        with LOG.open("a") as f:
            f.write(time.strftime("%Y-%m-%d %H:%M:%S ") + msg + "\n")
    except Exception:
        pass


def read_secrets() -> dict:
    out = {}
    try:
        for line in SECRETS.read_text().splitlines():
            line = line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            k, v = line.split("=", 1)
            k = k.replace("export ", "").strip()
            out[k] = v.strip().strip('"').strip("'")
    except Exception:
        pass
    return out


def mask(text: str) -> str:
    for p in SECRET_PATTERNS:
        text = p.sub("•••", text)
    return text


def last_assistant_text(transcript: str) -> str:
    try:
        lines = Path(transcript).read_text(errors="ignore").splitlines()[-200:]
    except Exception:
        return ""
    for line in reversed(lines):
        try:
            d = json.loads(line)
        except Exception:
            continue
        if d.get("type") != "assistant":
            continue
        content = (d.get("message") or {}).get("content")
        if isinstance(content, str) and content.strip():
            return content.strip()
        if isinstance(content, list):
            texts = [c.get("text", "") for c in content if isinstance(c, dict) and c.get("type") == "text"]
            t = " ".join(x for x in texts if x).strip()
            if t:
                return t
    return ""


def send_telegram(text: str) -> bool:
    s = read_secrets()
    token = s.get("TELEGRAM_BOT_TOKEN") or os.environ.get("TELEGRAM_BOT_TOKEN")
    chat = s.get("JARVIS_TELEGRAM_CHAT") or DEFAULT_CHAT
    if not token:
        log("token yok, gonderilmedi")
        return False
    data = urllib.parse.urlencode({"chat_id": chat, "text": text, "disable_web_page_preview": "true"}).encode()
    try:
        with urllib.request.urlopen(f"https://api.telegram.org/bot{token}/sendMessage", data=data, timeout=15) as r:
            ok = r.status == 200
    except Exception as e:  # hata metninde token olabilir: yazma
        log(f"telegram hatasi: {type(e).__name__}")
        return False
    log("gonderildi" if ok else "telegram ok degil")
    return ok


def waiter(payload_path: str) -> None:
    p = json.loads(Path(payload_path).read_text())
    event, sid, transcript = p["event"], p["session_id"], p.get("transcript_path") or ""
    token, t0 = p["token"], p["t0"]
    time.sleep(DELAY.get(event, 120))

    marker = STATE / f"{sid}.json"
    try:
        cur = json.loads(marker.read_text())
    except Exception:
        return
    if cur.get("token") != token:      # daha yeni bir olay bunu devraldi
        return
    if cur.get("sent"):
        return
    try:
        mtime = os.path.getmtime(transcript) if transcript else t0
    except OSError:
        mtime = t0
    if mtime > t0 + 3:                 # kullanici devam etmis
        log(f"{sid[:8]} devam etmis, atlandi")
        return

    project = Path(p.get("cwd") or "?").name or "?"
    if project.startswith("scratch-"):
        project = "klasorsuz sohbet"
    mins = max(1, round((time.time() - t0) / 60))
    if event == "Notification":
        head = f"⏳ Claude Code onay/cevap bekliyor — {project}"
        detail = mask((p.get("message") or "").strip())[:150]
    else:
        head = f"✅ Claude Code isi bitirdi, sirada sen varsin — {project}"
        snippet = mask(last_assistant_text(transcript).replace("\n", " "))
        detail = (snippet[:150] + "…") if len(snippet) > 150 else snippet
    text = f"{head}\n~{mins} dk'dir bekliyor."
    if detail:
        text += f"\n\n“{detail}”"
    text += "\n\nTelefondan: Claude uygulamasi > Code > bu sohbet (Remote Control)."
    # Mac'teki sesli KAM'a da soylet (ses servisi kuyrugu okuyup kendiliginden konusur)
    try:
        spoken = (f"Claude Code'da '{project}' sohbeti {mins} dakikadir "
                  + ("senden onay ya da cevap bekliyor." if event == "Notification"
                     else "isini bitirdi, sirayi sana birakti."))
        if detail:
            spoken += f" Son mesajindan: {detail}"
        # Sesli uyari artik telefonda: sunucuya olay olarak birak, telefon 30 sn icinde soyler
        import subprocess
        r = subprocess.run(
            ["ssh", "-i", os.environ.get("JARVIS_SERVER_KEY", str(Path.home() / ".ssh" / "kam_sunucu")), "-o", "BatchMode=yes", "-o", "ConnectTimeout=10",
             os.environ.get("JARVIS_SERVER_SSH", "jarvis@SUNUCU_IP"),
             "cd ~/.openjarvis && JARVIS_NODE=server .venv/bin/python extensions/reminders.py duyuru"],
            input=json.dumps({"metin": spoken, "kaynak": "claude-code"}), capture_output=True, text=True, timeout=30)
        log("telefona duyuru " + ("birakildi" if r.returncode == 0 else f"HATA {r.stderr.strip()[:120]}"))
    except Exception as e:
        log(f"sesli kuyruk hatasi: {type(e).__name__}")
    if send_telegram(text):
        cur["sent"] = True
        marker.write_text(json.dumps(cur))
    try:
        os.unlink(payload_path)
    except OSError:
        pass


def hook() -> None:
    if os.environ.get("CC_NOTIFY_DISABLE") == "1":
        return
    try:
        d = json.load(sys.stdin)
    except Exception:
        return
    event = d.get("hook_event_name") or ""
    sid = d.get("session_id") or ""
    if event not in DELAY or not sid:
        return
    if event == "Stop" and d.get("stop_hook_active"):
        return
    STATE.mkdir(parents=True, exist_ok=True)
    os.chmod(STATE, 0o700)
    token = f"{time.time_ns()}"
    t0 = time.time()
    marker = STATE / f"{sid}.json"
    marker.write_text(json.dumps({"token": token, "event": event, "t0": t0}))
    payload = {
        "event": event, "session_id": sid, "token": token, "t0": t0,
        "transcript_path": d.get("transcript_path"), "cwd": d.get("cwd"),
        "message": d.get("message"),
    }
    pp = STATE / f"{sid}.{token}.payload"
    pp.write_text(json.dumps(payload))
    subprocess.Popen(
        [sys.executable, __file__, "--wait", str(pp)],
        stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        start_new_session=True, close_fds=True,
    )


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "--wait":
        try:
            waiter(sys.argv[2])
        except Exception as e:
            log(f"waiter hatasi: {type(e).__name__}: {e}")
    else:
        try:
            hook()
        except Exception as e:
            log(f"hook hatasi: {type(e).__name__}: {e}")
