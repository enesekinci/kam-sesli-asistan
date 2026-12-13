#!/usr/bin/env python3
"""KAM Mac koprusu: telefondan (sunucu uzerinden) Mac'te is yaptirir.

Sadece 127.0.0.1:8710'da dinler. Sunucu buraya ters SSH tuneliyle ulasir (com.openjarvis.tunnel);
Mac'e disaridan baglanti acilmaz. Her istek MAC_BRIDGE_TOKEN ister.

Araclar: Claude Code sohbetlerini listeleme / devam ettirme / yeni gorev baslatma, is durumu,
Mac'te uygulama acma, Mac durumu, ekrani kilitleme.
Uzun isler arka planda calisir; bitince sonuc telefona sesli (sunucu duyurusu) ve Telegram'a gider.
"""
from __future__ import annotations

import importlib.util
import json
import os
import re
import subprocess
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

HOME = Path.home()
BASE = HOME / ".openjarvis"
PROJECTS = HOME / ".claude" / "projects"
CLAUDE = str(HOME / ".local" / "bin" / "claude")
JOBS_FILE = BASE / "state" / "bridge-jobs.json"
LOG = BASE / "logs" / "mac-bridge.log"
# Ayni dosya sunucuda da calisir (Mac kapaliyken Claude Code isleri orada): KAM_BRIDGE_NODE=server
ON_SERVER = os.environ.get("KAM_BRIDGE_NODE") == "server"
PORT = 8711 if ON_SERVER else 8710
WHERE = "sunucuda" if ON_SERVER else "Mac'te"
ACTIVE_SECS = 90          # bu kadar sure icinde yazilmis sohbet "su an calisiyor" sayilir
SEARCH_ROOTS = [HOME / "projeler", HOME] if ON_SERVER else [HOME / "_projects", HOME / "projects", HOME / "code", HOME / "Projects", HOME / "Sites", HOME]

# cc-notify'daki Telegram/gizli maskeleme kodunu yeniden kullan
_spec = importlib.util.spec_from_file_location("ccn", BASE / "bin" / "cc-notify.py")
ccn = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(ccn)  # type: ignore[union-attr]

jobs: dict[str, dict] = {}
jobs_lock = threading.Lock()


def log(msg: str) -> None:
    LOG.parent.mkdir(parents=True, exist_ok=True)
    with LOG.open("a") as f:
        f.write(time.strftime("%Y-%m-%d %H:%M:%S ") + msg + "\n")


def token() -> str:
    return ccn.read_secrets().get("MAC_BRIDGE_TOKEN", "")


def save_jobs() -> None:
    with jobs_lock:
        data = list(jobs.values())[-30:]
    JOBS_FILE.parent.mkdir(parents=True, exist_ok=True)
    JOBS_FILE.write_text(json.dumps(data, ensure_ascii=False, indent=1))


def announce(text: str) -> None:
    """Telefona sesli (sunucu olayi) + Telegram."""
    if ON_SERVER:
        subprocess.run([str(BASE / ".venv" / "bin" / "python"), str(BASE / "extensions" / "reminders.py"), "duyuru"],
                       cwd=BASE, env={**os.environ, "JARVIS_NODE": "server"},
                       input=json.dumps({"metin": text, "kaynak": "sunucu-claude"}), capture_output=True, text=True, timeout=30)
        ccn.send_telegram("☁️ " + text)
        return
    try:
        subprocess.run(
            ["ssh", "-i", os.environ.get("JARVIS_SERVER_KEY", str(HOME / ".ssh" / "kam_sunucu")), "-o", "BatchMode=yes", "-o", "ConnectTimeout=10",
             os.environ.get("JARVIS_SERVER_SSH", "jarvis@SUNUCU_IP"),
             "cd ~/.openjarvis && JARVIS_NODE=server .venv/bin/python extensions/reminders.py duyuru"],
            input=json.dumps({"metin": text, "kaynak": "mac-bridge"}), capture_output=True, text=True, timeout=30)
    except Exception as e:  # noqa: BLE001
        log(f"duyuru hatasi {type(e).__name__}")
    ccn.send_telegram("🖥 " + text)


# ------------------------------------------------------------------ Claude Code sohbetleri
def _tail(path: Path, n: int = 400_000) -> list[dict]:
    size = path.stat().st_size
    with path.open("rb") as f:
        if size > n:
            f.seek(size - n)
            f.readline()
        out = []
        for ln in f:
            try:
                out.append(json.loads(ln))
            except Exception:  # noqa: BLE001
                pass
    return out


def _text_of(msg: dict) -> str:
    c = (msg.get("message") or {}).get("content")
    if isinstance(c, str):
        return c
    if isinstance(c, list):
        return " ".join(p.get("text", "") for p in c if isinstance(p, dict) and p.get("type") == "text")
    return ""


def session_info(path: Path) -> dict | None:
    recs = _tail(path)
    title = cwd = last_ai = first_user = ""
    for r in recs:
        if r.get("type") == "custom-title" and r.get("customTitle"):
            title = r["customTitle"]
        elif r.get("type") == "summary" and r.get("summary") and not title:
            title = r["summary"]
        if r.get("cwd"):
            cwd = r["cwd"]
        if r.get("type") == "assistant":
            t = _text_of(r).strip()
            if t:
                last_ai = t
        if r.get("type") == "user" and not first_user:
            t = _text_of(r).strip()
            if t and not t.startswith("<"):
                first_user = t
    if not cwd:
        return None
    age = time.time() - path.stat().st_mtime
    proj = Path(cwd).name
    if "scratch-" in proj:
        proj = "klasorsuz sohbet"
    return {
        "id": path.stem,
        "baslik": (title or first_user[:60] or proj)[:80],
        "proje": proj,
        "klasor": cwd,
        "dakika_once": int(age // 60),
        "su_an_calisiyor": age < ACTIVE_SECS,
        "son_mesaj": ccn.mask(last_ai.replace("\n", " "))[:200],
    }


def recent_sessions(limit: int = 30) -> list[dict]:
    files = [p for p in PROJECTS.glob("*/*.jsonl")]
    files.sort(key=lambda p: p.stat().st_mtime, reverse=True)
    out = []
    for p in files[:limit * 2]:
        info = session_info(p)
        if info:
            out.append(info)
        if len(out) >= limit:
            break
    return out


def _norm(s: str) -> str:
    tr = str.maketrans("ıİşŞğĞüÜöÖçÇ", "iissgguuoocc")
    return re.sub(r"[^a-z0-9]", "", s.translate(tr).lower())


def find_session(q: str) -> tuple[dict | None, list[dict]]:
    ss = recent_sessions(40)
    qn = _norm(q)
    for s in ss:
        if s["id"].startswith(q.strip()):
            return s, []
    words = [_norm(w) for w in q.split() if _norm(w)]
    def hay(s: dict) -> str:
        return _norm(s["baslik"]) + "|" + _norm(s["proje"]) + "|" + _norm(s["klasor"])
    hits = [s for s in ss if qn and (qn in _norm(s["baslik"]) or qn in _norm(s["proje"]))]
    if not hits and words:
        hits = [s for s in ss if all(w in hay(s) for w in words)]
    if not hits and words:  # kelimelerin cogu tutuyorsa (Turkce ek farklari)
        hits = [s for s in ss if sum(w[:5] in hay(s) for w in words) >= max(1, len(words) - 1)]
    if len(hits) == 1:
        return hits[0], []
    # ayni projede birden fazlaysa en yenisi
    if hits and all(h["klasor"] == hits[0]["klasor"] for h in hits):
        return hits[0], []  # ayni projede birden fazla: en yenisi
    return None, hits[:6]


def run_claude(job_id: str, args: list[str], cwd: str, label: str) -> None:
    env = {**os.environ, "CC_NOTIFY_DISABLE": "1", "PATH": f"{HOME}/.local/bin:/opt/homebrew/bin:/usr/bin:/bin"}
    t0 = time.time()
    try:
        p = subprocess.run([CLAUDE, *args], cwd=cwd, env=env, capture_output=True, text=True, timeout=3 * 3600)
        try:
            res = json.loads(p.stdout)
            text = res.get("result") or ""
            sid = res.get("session_id", "")
            ok = not res.get("is_error") and p.returncode == 0
        except json.JSONDecodeError:
            text, sid, ok = (p.stdout or p.stderr)[-800:], "", False
    except subprocess.TimeoutExpired:
        text, sid, ok = "3 saatte bitmedi, durdurdum.", "", False
    mins = max(1, int((time.time() - t0) // 60))
    summary = ccn.mask(text.replace("\n", " ").strip())[:400]
    with jobs_lock:
        jobs[job_id].update(durum="bitti" if ok else "hata", bitis=time.time(), sonuc=summary, sohbet_id=sid)
    save_jobs()
    log(f"is {job_id} {'bitti' if ok else 'HATA'} ({mins} dk)")
    announce(f"Claude Code '{label}' isi {mins} dakikada "
             + ("bitti. " if ok else "hatayla bitti. ") + (f"Sonuc: {summary}" if summary else ""))


def start_job(kind: str, label: str, args: list[str], cwd: str) -> str:
    jid = uuid.uuid4().hex[:6]
    with jobs_lock:
        jobs[jid] = {"id": jid, "tur": kind, "etiket": label, "klasor": cwd, "durum": "calisiyor",
                     "baslangic": time.time()}
    save_jobs()
    threading.Thread(target=run_claude, args=(jid, args, cwd, label), daemon=True).start()
    log(f"is {jid} basladi: {kind} {label}")
    return jid


def find_folder(name: str) -> tuple[str | None, list[str]]:
    p = Path(os.path.expanduser(name))
    if p.is_absolute() and p.is_dir():
        return str(p), []
    qn = _norm(name)
    cands: list[str] = []
    for root in SEARCH_ROOTS:
        if not root.is_dir():
            continue
        depth_dirs = [d for d in root.iterdir() if d.is_dir() and not d.name.startswith(".")]
        if root != HOME:
            depth_dirs += [dd for d in depth_dirs for dd in d.iterdir() if dd.is_dir() and not dd.name.startswith(".")]
        for d in depth_dirs:
            if _norm(d.name) == qn:
                return str(d), []
            if qn and qn in _norm(d.name) and str(d) not in cands:
                cands.append(str(d))
    if len(cands) == 1:
        return cands[0], []
    return None, cands[:8]


# ------------------------------------------------------------------ araclar
def t_sohbetler(a: dict) -> dict:
    n = int(a.get("adet") or 8)
    q = _norm(a.get("ara") or "")
    ss = recent_sessions(30)
    if q:
        ss = [s for s in ss if q in _norm(s["baslik"]) or q in _norm(s["proje"])]
    return {"sohbetler": [{k: s[k] for k in ("id", "baslik", "proje", "dakika_once", "su_an_calisiyor", "son_mesaj")}
                          for s in ss[:n]]}


def t_sohbete_yaz(a: dict) -> dict:
    s, many = find_session(str(a.get("sohbet", "")))
    if not s:
        return {"hata": "Sohbet bulunamadi" if not many else "Birden fazla eslesti, hangisi?",
                "adaylar": [{"id": m["id"][:8], "baslik": m["baslik"], "proje": m["proje"]} for m in many]}
    if s["su_an_calisiyor"]:
        return {"hata": f"'{s['baslik']}' sohbeti su an calisiyor; bitince tekrar dene ya da ayni projede yeni gorev ac."}
    msg = str(a.get("mesaj", "")).strip()
    if not msg:
        return {"hata": "mesaj bos"}
    jid = start_job("devam", s["baslik"],
                    ["-p", "--resume", s["id"], "--permission-mode", "auto", "--output-format", "json", msg],
                    s["klasor"])
    return {"sonuc": f"'{s['baslik']}' ({s['proje']}) sohbetine yazdim, {WHERE} calisiyor. Bitince haber verecegim.",
            "is_id": jid}


def t_yeni_gorev(a: dict) -> dict:
    folder, cands = find_folder(str(a.get("klasor", "")))
    if not folder and ON_SERVER and not cands:
        # Sunucuda yoksa yeni proje klasoru ac
        raw = str(a.get("klasor") or "yeni-proje").translate(str.maketrans("ıİşŞğĞüÜöÖçÇ", "iissgguuoocc")).lower()
        name = re.sub(r"[^a-z0-9_-]+", "-", raw).strip("-") or "yeni-proje"
        (HOME / "projeler" / name).mkdir(parents=True, exist_ok=True)
        folder = str(HOME / "projeler" / name)
    if not folder:
        return {"hata": "Klasor bulunamadi" if not cands else "Birden fazla klasor, hangisi?", "adaylar": cands}
    task = str(a.get("gorev", "")).strip()
    if not task:
        return {"hata": "gorev bos"}
    label = f"{Path(folder).name}: {task[:40]}"
    jid = start_job("yeni", label, ["-p", "--permission-mode", "auto", "--output-format", "json", task], folder)
    return {"sonuc": f"{WHERE} {Path(folder).name} klasorunde yeni Claude Code gorevi basladi. Bitince haber verecegim.",
            "is_id": jid}


def t_isler(_a: dict) -> dict:
    with jobs_lock:
        js = sorted(jobs.values(), key=lambda j: j["baslangic"], reverse=True)[:8]
    now = time.time()
    return {"isler": [{"id": j["id"], "etiket": j["etiket"], "durum": j["durum"],
                       "dakika": int(((j.get("bitis") or now) - j["baslangic"]) // 60),
                       "sonuc": j.get("sonuc", "")[:200]} for j in js]}


def t_uygulama_ac(a: dict) -> dict:
    name = str(a.get("ad", "")).strip()
    p = subprocess.run(["open", "-a", name], capture_output=True, text=True, timeout=15)
    return {"sonuc": f"{name} acildi"} if p.returncode == 0 else {"hata": f"'{name}' acilamadi"}


def t_durum(_a: dict) -> dict:
    batt = subprocess.run(["pmset", "-g", "batt"], capture_output=True, text=True).stdout
    m = re.search(r"(\d+)%;\s*([a-z ]+)", batt)
    # lsappinfo izin istemez (osascript/System Events macOS izin penceresi acar)
    asn = subprocess.run(["lsappinfo", "front"], capture_output=True, text=True, timeout=5).stdout.strip()
    info = subprocess.run(["lsappinfo", "info", "-only", "name", asn], capture_output=True, text=True,
                          timeout=5).stdout if asn else ""
    mf = re.search(r'^"([^"]+)"', info.strip())
    front = mf.group(1) if mf else ""
    idle = subprocess.run(["ioreg", "-c", "IOHIDSystem"], capture_output=True, text=True).stdout
    mi = re.search(r'"HIDIdleTime" = (\d+)', idle)
    return {"pil": f"%{m.group(1)} {m.group(2).strip()}" if m else "?",
            "on_plandaki_uygulama": front or "?",
            "bosta_dakika": int(int(mi.group(1)) / 1e9 // 60) if mi else None,
            "calisan_claude_isleri": sum(1 for j in jobs.values() if j["durum"] == "calisiyor")}


GH = "/opt/homebrew/bin/gh"


def _gh(*args: str) -> list | dict:
    p = subprocess.run([GH, *args], capture_output=True, text=True, timeout=40)
    if p.returncode != 0:
        raise RuntimeError(p.stderr.strip()[:200])
    return json.loads(p.stdout or "[]")


def t_github(_a: dict) -> dict:
    """Acik PR'larim (CI ve inceleme durumu) + benden inceleme bekleyenler."""
    mine = _gh("search", "prs", "--author", "@me", "--state", "open", "--limit", "10", "--json", "title,url,repository,updatedAt")
    review = _gh("search", "prs", "--review-requested", "@me", "--state", "open", "--limit", "10", "--json", "title,url,repository")
    out = []
    for pr in mine[:8]:
        st = {}
        try:
            v = _gh("pr", "view", pr["url"], "--json", "statusCheckRollup,reviewDecision,mergeable,isDraft")
            checks = v.get("statusCheckRollup") or []
            bad = [c.get("name") or c.get("context") for c in checks
                   if (c.get("conclusion") or c.get("state") or "").upper() in ("FAILURE", "ERROR", "CANCELLED", "TIMED_OUT")]
            pending = [c for c in checks if (c.get("status") or "").upper() in ("IN_PROGRESS", "QUEUED", "PENDING")]
            st = {"ci": "kirik: " + ", ".join(bad[:3]) if bad else ("calisiyor" if pending else ("yesil" if checks else "yok")),
                  "inceleme": v.get("reviewDecision") or "bekliyor", "cakisma": v.get("mergeable") == "CONFLICTING",
                  "taslak": v.get("isDraft")}
        except Exception as e:  # noqa: BLE001
            st = {"hata": str(e)[:80]}
        out.append({"repo": pr["repository"]["nameWithOwner"], "baslik": pr["title"], **st})
    return {"benim_acik_prlarim": out,
            "benden_inceleme_bekleyen": [{"repo": r["repository"]["nameWithOwner"], "baslik": r["title"]} for r in review]}


def t_kilitle(_a: dict) -> dict:
    subprocess.run(["pmset", "displaysleepnow"], timeout=5)
    return {"sonuc": "Mac ekrani kilitlendi"}


TOOLS = {
    "claude_sohbetleri": t_sohbetler,
    "claude_sohbete_yaz": t_sohbete_yaz,
    "claude_yeni_gorev": t_yeni_gorev,
    "claude_isleri": t_isler,
    "mac_uygulama_ac": t_uygulama_ac,
    "mac_durum": t_durum,
    "mac_ekrani_kilitle": t_kilitle,
    "github_durumu": t_github,
}


class H(BaseHTTPRequestHandler):
    def log_message(self, *_a) -> None:  # sessiz
        pass

    def _send(self, code: int, obj: dict) -> None:
        b = json.dumps(obj, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def _authed(self) -> bool:
        t = token()
        return bool(t) and self.headers.get("Authorization") == f"Bearer {t}"

    def do_GET(self) -> None:  # noqa: N802
        if self.path == "/health":
            self._send(200, {"ok": True})
        else:
            self._send(404, {})

    def do_POST(self) -> None:  # noqa: N802
        if not self._authed():
            self._send(401, {"hata": "yetkisiz"})
            return
        if self.path != "/call":
            self._send(404, {})
            return
        try:
            body = json.loads(self.rfile.read(int(self.headers.get("Content-Length") or 0)) or b"{}")
            fn = TOOLS.get(body.get("name", ""))
            if not fn:
                self._send(400, {"hata": "bilinmeyen arac"})
                return
            log(f"cagri {body.get('name')}")
            self._send(200, fn(body.get("args") or {}))
        except Exception as e:  # noqa: BLE001
            log(f"hata {type(e).__name__}: {e}")
            self._send(500, {"hata": f"{type(e).__name__}: {e}"})


def main() -> None:
    if JOBS_FILE.exists():
        try:
            for j in json.loads(JOBS_FILE.read_text()):
                if j.get("durum") == "calisiyor":
                    j["durum"] = "yarim kaldi (Mac yeniden basladi)"
                jobs[j["id"]] = j
        except Exception:  # noqa: BLE001
            pass
    log("kopru basladi")
    ThreadingHTTPServer(("127.0.0.1", PORT), H).serve_forever()


if __name__ == "__main__":
    main()
