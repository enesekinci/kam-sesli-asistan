"""KAM hatirlaticilari ve alarmlari.

Kayitlar YALNIZCA sunucuda tutulur: ~/.openjarvis/data/reminders.json (Mac kapali olsa da kalir).
- Sunucuda (JARVIS_NODE=server): araclar dosyayi dogrudan okur/yazar; zamanlayici (tick) sunucu
  servisinin icinden cagrilir ve zamani gelenleri olay olarak doner.
- Mac'te: ayni araclar SSH ile sunucudaki bu dosyayi calistirir (iki ayri liste olusmaz).

Komut satiri (sunucuda, SSH ile cagrilir):
  reminders.py call <arac>        stdin: JSON arguman -> stdout: sonuc metni
  reminders.py events <since_ts>  -> son olaylar (JSON satirlari), Mac sesli uyari icin
"""

from __future__ import annotations

import fcntl
import json
import os
import subprocess
import sys
import time
import uuid
from contextlib import contextmanager
from datetime import datetime, timedelta
from pathlib import Path
from typing import Any
from zoneinfo import ZoneInfo

HOME = Path(os.environ.get("OPENJARVIS_HOME", Path.home() / ".openjarvis"))
DATA = HOME / "data"
DB = DATA / "reminders.json"
EVENTS = DATA / "events.jsonl"
TZ = ZoneInfo(os.environ.get("JARVIS_TZ", "Europe/Istanbul"))
IS_SERVER = os.environ.get("JARVIS_NODE") == "server"
SERVER_SSH = os.environ.get("JARVIS_SERVER_SSH", "jarvis@SUNUCU_IP")
SERVER_KEY = os.environ.get("JARVIS_SERVER_KEY", str(Path.home() / ".ssh" / "kam_sunucu"))
MISSED_GRACE = timedelta(hours=2)   # sunucu kapaliyken kacan hatirlatici bundan eskiyse atlanir

GUNLER = ["pzt", "sal", "car", "per", "cum", "cmt", "paz"]
TEKRAR = {
    "her_gun": list(range(7)),
    "hafta_ici": [0, 1, 2, 3, 4],
    "hafta_sonu": [5, 6],
}


# ---------------------------------------------------------------- depolama
@contextmanager
def _db():
    DATA.mkdir(parents=True, exist_ok=True)
    os.chmod(DATA, 0o700)
    with open(DATA / ".lock", "w") as lk:
        fcntl.flock(lk, fcntl.LOCK_EX)
        try:
            items = json.loads(DB.read_text()) if DB.exists() else []
        except json.JSONDecodeError:
            items = []
        box = {"items": items}
        yield box
        tmp = DB.with_suffix(".tmp")
        tmp.write_text(json.dumps(box["items"], ensure_ascii=False, indent=1))
        os.chmod(tmp, 0o600)
        tmp.replace(DB)


def _now() -> datetime:
    return datetime.now(TZ)


def _days(r: dict[str, Any]) -> list[int]:
    return r.get("gunler") or []


def _next_fire(r: dict[str, Any], after: datetime) -> datetime | None:
    hh, mm = (int(x) for x in r["saat"].split(":"))
    if not _days(r):  # bir kez
        d = datetime.fromisoformat(r["tarih"]).date()
        t = datetime(d.year, d.month, d.day, hh, mm, tzinfo=TZ)
        return t if t > after else None
    for i in range(0, 8):
        d = (after + timedelta(days=i)).date()
        t = datetime(d.year, d.month, d.day, hh, mm, tzinfo=TZ)
        if t > after and t.weekday() in _days(r):
            return t
    return None


def _describe(r: dict[str, Any]) -> str:
    days = _days(r)
    if not days:
        when = f"{r['tarih']} {r['saat']} (bir kez)"
    elif days == TEKRAR["her_gun"]:
        when = f"her gun {r['saat']}"
    elif days == TEKRAR["hafta_ici"]:
        when = f"hafta ici her gun {r['saat']}"
    elif days == TEKRAR["hafta_sonu"]:
        when = f"hafta sonu {r['saat']}"
    else:
        when = ", ".join(GUNLER[d] for d in days) + f" {r['saat']}"
    kind = "⏰ alarm" if r.get("uyandirma") else "🔔"
    return f"[{r['id']}] {kind} {when}: {r['metin']} (sonraki: {r.get('sonraki', '-')[:16].replace('T', ' ')})"


# ---------------------------------------------------------------- araclar (yerel)
def _ekle(a: dict[str, Any]) -> str:
    metin = (a.get("metin") or "").strip()
    saat = (a.get("saat") or "").strip()
    if not metin or len(saat) != 5 or saat[2] != ":":
        return "hata: 'metin' ve 'saat' (SS:DD, orn 05:00) gerekli"
    hh, mm = int(saat[:2]), int(saat[3:])
    if not (0 <= hh < 24 and 0 <= mm < 60):
        return "hata: gecersiz saat"
    tekrar = a.get("tekrar") or "yok"
    if isinstance(tekrar, str) and tekrar not in TEKRAR and tekrar != "yok":
        tekrar = [g.strip() for g in tekrar.replace(" ", ",").split(",") if g.strip()]
    if isinstance(tekrar, list):
        days = sorted({GUNLER.index(g[:3].lower()) for g in tekrar if g[:3].lower() in GUNLER})
    elif tekrar in TEKRAR:
        days = TEKRAR[tekrar]
    else:
        days = []
    r: dict[str, Any] = {
        "id": uuid.uuid4().hex[:6], "metin": metin[:300], "saat": saat, "gunler": days,
        "uyandirma": bool(a.get("uyandirma")), "olusturma": _now().isoformat(timespec="seconds"),
    }
    now = _now()
    if not days:
        tarih = (a.get("tarih") or "").strip()
        if not tarih:  # tarih yoksa: bugun bu saat gecmediyse bugun, yoksa yarin
            t = now.replace(hour=hh, minute=mm, second=0, microsecond=0)
            tarih = (t if t > now else t + timedelta(days=1)).date().isoformat()
        r["tarih"] = tarih
    nxt = _next_fire(r, now)
    if nxt is None:
        return "hata: bu zaman gecmiste kaldi"
    r["sonraki"] = nxt.isoformat(timespec="seconds")
    with _db() as box:
        box["items"].append(r)
    return "kaydedildi: " + _describe(r)


def _listele(_a: dict[str, Any]) -> str:
    with _db() as box:
        items = box["items"]
    if not items:
        return "kayitli hatirlatici yok"
    items = sorted(items, key=lambda r: r.get("sonraki", ""))
    return "\n".join(_describe(r) for r in items)


def _sil(a: dict[str, Any]) -> str:
    rid = (a.get("id") or "").strip()
    with _db() as box:
        before = len(box["items"])
        gone = [r for r in box["items"] if r["id"] == rid]
        box["items"] = [r for r in box["items"] if r["id"] != rid]
    return f"silindi: {_describe(gone[0])}" if before != len(box["items"]) else f"bulunamadi: {rid}"


LOCAL = {"hatirlatici_ekle": _ekle, "hatirlaticilari_listele": _listele, "hatirlatici_sil": _sil}


# ---------------------------------------------------------------- zamanlayici (sunucu)
def tick() -> list[dict[str, Any]]:
    """Zamani gelenleri dondurur ve bir sonrakine kurar. Sunucu servisi ~20 sn'de bir cagirir."""
    now = _now()
    fired: list[dict[str, Any]] = []
    with _db() as box:
        keep = []
        for r in box["items"]:
            nxt = datetime.fromisoformat(r["sonraki"]) if r.get("sonraki") else None
            if nxt is not None and nxt <= now:
                late = now - nxt
                if late <= MISSED_GRACE:
                    fired.append({**r, "gecikme_dk": int(late.total_seconds() // 60)})
                nxt = _next_fire(r, now)
                if nxt is None:
                    continue  # bir kezlik: bitti, sil
                r["sonraki"] = nxt.isoformat(timespec="seconds")
            keep.append(r)
        box["items"] = keep
    if fired:
        with EVENTS.open("a") as f:
            for r in fired:
                f.write(json.dumps({"t": time.time(), "tur": "alarm" if r.get("uyandirma") else "hatirlatici",
                                    "id": r["id"], "metin": r["metin"], "saat": r["saat"]},
                                   ensure_ascii=False) + "\n")
        _prune_events()
    return fired


def _prune_events() -> None:
    try:
        lines = EVENTS.read_text().splitlines()
        cutoff = time.time() - 2 * 86400
        keep = [ln for ln in lines if json.loads(ln).get("t", 0) >= cutoff]
        if len(keep) != len(lines):
            EVENTS.write_text("\n".join(keep) + ("\n" if keep else ""))
    except Exception:  # noqa: BLE001
        pass


MUTE_F = DATA / "bildirim-sessiz.json"
MUTE_GROUPS = {"claude": ("claude-code", "mac-bridge", "sunucu-claude"), "mail": ("mail", "mail-nobet"),
               "pomodoro": ("koc",), "harcama": ("harcama",)}


def muted() -> dict[str, float]:
    try:
        return json.loads(MUTE_F.read_text()) if MUTE_F.exists() else {}
    except json.JSONDecodeError:
        return {}


def muted_group(kaynak: str) -> str | None:
    m = muted()
    for g, srcs in MUTE_GROUPS.items():
        if g in m and kaynak in srcs:
            return g
    return None


def set_mute(group: str, on: bool) -> None:
    m = muted()
    if on:
        m[group] = time.time()
    else:
        m.pop(group, None)
    DATA.mkdir(parents=True, exist_ok=True)
    MUTE_F.write_text(json.dumps(m))


def add_event(tur: str, metin: str, **extra: Any) -> None:
    """Disaridan gelen olay (orn. Claude Code bildirimi) -> telefon sesli soyler."""
    DATA.mkdir(parents=True, exist_ok=True)
    # Kullanici bu turu sessize aldiysa ("Claude Code bildirimlerini kapat") sesli soyleme
    if tur == "duyuru" and muted_group(str(extra.get("kaynak") or "")):
        return
    # Ayni duyuru 30 dk icinde tekrar gelirse yut (Claude Code bildirimi bazen iki kez geliyor)
    key = (tur, metin[:200])
    for e in events_since(time.time() - 1800):
        if (e.get("tur"), str(e.get("metin", ""))[:200]) == key:
            return
    with EVENTS.open("a") as f:
        f.write(json.dumps({"t": time.time(), "tur": tur, "metin": metin[:600], **extra}, ensure_ascii=False) + "\n")
    _prune_events()


def events_since(ts: float) -> list[dict[str, Any]]:
    if not EVENTS.exists():
        return []
    out = []
    for ln in EVENTS.read_text().splitlines():
        try:
            e = json.loads(ln)
        except json.JSONDecodeError:
            continue
        if e.get("t", 0) > ts:
            out.append(e)
    return out


# ---------------------------------------------------------------- Mac -> sunucu (SSH)
def _remote(name: str, args: dict[str, Any]) -> str:
    cmd = ["ssh", "-i", SERVER_KEY, "-o", "BatchMode=yes", "-o", "ConnectTimeout=8", SERVER_SSH,
           "cd ~/.openjarvis && JARVIS_NODE=server .venv/bin/python extensions/reminders.py call " + name]
    try:
        p = subprocess.run(cmd, input=json.dumps(args), capture_output=True, text=True, timeout=25)
    except subprocess.TimeoutExpired:
        return "hata: sunucuya ulasilamadi (zaman asimi)"
    if p.returncode != 0:
        return "hata: sunucuya ulasilamadi"
    return p.stdout.strip()


def _handler(name: str):  # noqa: ANN202
    if IS_SERVER:
        return LOCAL[name]
    return lambda args: _remote(name, args or {})


# ---------------------------------------------------------------- arac tanimlari
TOOLS = [
    {
        "name": "hatirlatici_ekle",
        "description": (
            "Hatirlatici veya alarm kurar (kalici, sunucuda saklanir; Mac kapali olsa da calisir). "
            "Zamani gelince kullaniciya Telegram'dan yazilir, Mac aciksa KAM sesli soyler. "
            "Goreli zamanlarda (yarin, cuma) once get_current_time cagir. "
            "Uyandirma/alarm isteklerinde uyandirma=true ver."),
        "inputSchema": {
            "type": "object",
            "properties": {
                "metin": {"type": "string", "description": "Ne hatirlatilacak, orn 'Uyanma vakti' veya 'Spor zamani'"},
                "saat": {"type": "string", "description": "SS:DD, 24 saat, Turkiye saati. Orn '05:00'"},
                "tarih": {"type": "string", "description": "Bir kezlik ise YYYY-AA-GG. Bos: bugun (gectiyse yarin)"},
                "tekrar": {
                    "type": "string",
                    "description": "'yok' (bir kez), 'her_gun', 'hafta_ici', 'hafta_sonu' ya da virgulle gunler: "
                                   "'pzt,car,cum' (pzt sal car per cum cmt paz)",
                },
                "uyandirma": {"type": "boolean", "description": "Alarm/uyandirma ise true (sessiz saatlerde de calar)"},
            },
            "required": ["metin", "saat"],
        },
    },
    {
        "name": "hatirlaticilari_listele",
        "description": "Kayitli tum hatirlatici ve alarmlari, kimlikleri ve sonraki calma zamanlariyla listeler.",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "hatirlatici_sil",
        "description": "Kimligi verilen hatirlatici/alarmi siler. Once listeleyip kullaniciya hangisi oldugunu sor.",
        "inputSchema": {"type": "object", "properties": {"id": {"type": "string"}}, "required": ["id"]},
    },
]
HANDLERS = {t["name"]: _handler(t["name"]) for t in TOOLS}


if __name__ == "__main__":
    if len(sys.argv) >= 3 and sys.argv[1] == "call" and sys.argv[2] in LOCAL:
        raw = sys.stdin.read().strip()
        print(LOCAL[sys.argv[2]](json.loads(raw) if raw else {}))
    elif len(sys.argv) == 2 and sys.argv[1] == "duyuru":
        d = json.loads(sys.stdin.read() or "{}")
        add_event("duyuru", str(d.get("metin", "")), kaynak=str(d.get("kaynak", "")))
        print("ok")
    elif len(sys.argv) == 3 and sys.argv[1] == "events":
        for e in events_since(float(sys.argv[2])):
            print(json.dumps(e, ensure_ascii=False))
    else:
        print(__doc__)
        sys.exit(2)
