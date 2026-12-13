"""Harcama takibi: e-postalardaki fatura/odeme/abonelik kayitlari + sesle eklenenler.

Kayit: ~/.openjarvis/data/harcamalar.jsonl (chmod 600). Para birimi ayri ayri toplanir (TRY, USD, EUR...).
Uyarilar: yeni abonelik, zam, yaklasan son odeme tarihi, normalden fazla aylik harcama.
"""
from __future__ import annotations

import json
import os
import re
import time
from datetime import date, datetime, timedelta
from pathlib import Path
from typing import Any

F = Path.home() / ".openjarvis" / "data" / "harcamalar.jsonl"
ALERT_F = Path.home() / ".openjarvis" / "data" / "harcama-uyari.json"


def _rows() -> list[dict[str, Any]]:
    if not F.exists():
        return []
    out = []
    for ln in F.read_text().splitlines():
        try:
            out.append(json.loads(ln))
        except json.JSONDecodeError:
            pass
    return out


def _cur(c: str | None) -> str:
    c = (c or "TRY").upper().strip()
    return {"TL": "TRY", "₺": "TRY", "$": "USD", "€": "EUR"}.get(c, c)


def _amount(v: Any) -> float | None:
    if isinstance(v, (int, float)):
        return float(v)
    s = re.sub(r"[^\d,.\-]", "", str(v or ""))
    if not s:
        return None
    if "," in s and "." in s:                       # 1.234,56 ya da 1,234.56
        s = s.replace(".", "").replace(",", ".") if s.rfind(",") > s.rfind(".") else s.replace(",", "")
    elif "," in s:
        s = s.replace(",", ".")
    try:
        return float(s)
    except ValueError:
        return None


def _key(firma: str) -> str:
    return re.sub(r"[^a-z0-9]", "", (firma or "").lower().replace("ı", "i").replace("ş", "s").replace("ğ", "g")
                  .replace("ü", "u").replace("ö", "o").replace("ç", "c"))[:30]


def add(firma: str, tutar: Any, para: str | None = None, tur: str = "odeme", tarih: str | None = None,
        son_odeme: str | None = None, kaynak: str = "ses", ref: str | None = None, aciklama: str = "") -> list[str]:
    """Kaydeder; uyari cumleleri dondurur (yeni abonelik, zam)."""
    amt = _amount(tutar)
    if amt is None or amt <= 0 or not firma:
        return []
    rows = _rows()
    if ref and any(r.get("ref") == ref for r in rows):
        return []
    cur = _cur(para)
    rec = {"t": time.time(), "tarih": (tarih or date.today().isoformat())[:10], "firma": firma.strip()[:60],
           "anahtar": _key(firma), "tutar": round(amt, 2), "para": cur, "tur": tur, "son_odeme": son_odeme or "",
           "kaynak": kaynak, "ref": ref or "", "aciklama": aciklama[:160], "odendi": tur != "fatura"}
    alerts: list[str] = []
    learning = not rows or time.time() - rows[0].get("t", time.time()) < 20 * 86400   # ilk 20 gun: ogrenme, uyarma
    if tur == "abonelik" and not learning:
        prev = [r for r in rows if r.get("anahtar") == rec["anahtar"] and r.get("tur") == "abonelik" and r.get("para") == cur]
        if not prev:
            alerts.append(f"Yeni bir abonelik gordum: {rec['firma']}, {amt:g} {cur}. Bilginiz dahilinde mi?")
        elif amt > prev[-1]["tutar"] * 1.05:
            alerts.append(f"{rec['firma']} aboneligine zam gelmis: {prev[-1]['tutar']:g} -> {amt:g} {cur}.")
    F.parent.mkdir(parents=True, exist_ok=True)
    with F.open("a") as f:
        f.write(json.dumps(rec, ensure_ascii=False) + "\n")
    os.chmod(F, 0o600)
    return alerts


def _month(d: str) -> str:
    return d[:7]


def summary(ay: str | None = None) -> str:
    """Ay ozeti (YYYY-MM; bos = bu ay): toplam, firma bazinda, gecen ayla karsilastirma, bekleyen faturalar."""
    today = date.today()
    ay = (ay or today.strftime("%Y-%m"))[:7]
    rows = [r for r in _rows() if r.get("tur") != "fatura" or r.get("odendi")]
    cur_rows = [r for r in rows if _month(r["tarih"]) == ay]
    y, mo = map(int, ay.split("-"))
    prev_ay = f"{y - 1}-12" if mo == 1 else f"{y}-{mo - 1:02d}"
    same_day = today.day if ay == today.strftime("%Y-%m") else 31
    prev_rows = [r for r in rows if _month(r["tarih"]) == prev_ay]
    prev_same = [r for r in prev_rows if int(r["tarih"][8:10]) <= same_day]

    def tot(rs: list[dict[str, Any]]) -> dict[str, float]:
        t: dict[str, float] = {}
        for r in rs:
            t[r["para"]] = t.get(r["para"], 0) + r["tutar"]
        return t

    def fmt(t: dict[str, float]) -> str:
        return ", ".join(f"{v:,.0f} {k}".replace(",", ".") for k, v in sorted(t.items())) or "0"

    by: dict[tuple[str, str], float] = {}
    for r in cur_rows:
        by[(r["firma"], r["para"])] = by.get((r["firma"], r["para"]), 0) + r["tutar"]
    top = sorted(by.items(), key=lambda kv: -kv[1])[:8]
    lines = [f"{ay} harcama (kayitli): {fmt(tot(cur_rows))} ({len(cur_rows)} kayit)."]
    if prev_rows:
        lines.append(f"Gecen ay ayni doneme kadar: {fmt(tot(prev_same))}; gecen ay toplam: {fmt(tot(prev_rows))}.")
    if top:
        lines.append("En buyukler: " + "; ".join(f"{f} {v:,.0f} {c}".replace(",", ".") for (f, c), v in top))
    pend = [r for r in _rows() if r.get("tur") == "fatura" and not r.get("odendi") and r.get("son_odeme")]
    if pend:
        lines.append("Odenmemis faturalar: " + "; ".join(f"{r['firma']} {r['tutar']:g} {r['para']} (son {r['son_odeme']})" for r in pend[-6:]))
    lines.append("Not: sadece e-postaya dusen ve sesle soylenen harcamalar sayilir; nakit/kart harcamalarinin hepsi olmayabilir.")
    return "\n".join(lines)


def mark_paid(firma: str) -> str:
    rows = _rows()
    k = _key(firma)
    n = 0
    for r in rows:
        if r.get("tur") == "fatura" and not r.get("odendi") and (k in r.get("anahtar", "") or r.get("anahtar", "") in k):
            r["odendi"] = True
            n += 1
    if n:
        F.write_text("".join(json.dumps(r, ensure_ascii=False) + "\n" for r in rows))
    return f"{n} fatura odendi isaretlendi." if n else "Eslesen odenmemis fatura yok."


def daily_alerts() -> list[str]:
    """Gunde bir: yaklasan son odeme tarihleri ve asiri harcama (haftada en fazla bir kez)."""
    st = json.loads(ALERT_F.read_text()) if ALERT_F.exists() else {}
    today = date.today()
    out: list[str] = []
    for r in _rows():
        if r.get("tur") != "fatura" or r.get("odendi") or not r.get("son_odeme"):
            continue
        try:
            due = datetime.strptime(r["son_odeme"][:10], "%Y-%m-%d").date()
        except ValueError:
            continue
        days = (due - today).days
        key = f"vade:{r.get('ref') or r['firma']}:{r['son_odeme']}:{days}"
        if days in (3, 1, 0) and key not in st:
            st[key] = time.time()
            when = "bugun" if days == 0 else ("yarin" if days == 1 else f"{days} gun sonra")
            out.append(f"{r['firma']} faturasinin son odeme gunu {when}: {r['tutar']:g} {r['para']}.")
    # asiri harcama: bu ay simdiye kadar > gecen ay ayni donem * 1.25
    ay = today.strftime("%Y-%m")
    prev = (today.replace(day=1) - timedelta(days=1)).strftime("%Y-%m")
    rows = _rows()
    for cur in {r["para"] for r in rows}:
        a = sum(r["tutar"] for r in rows if r["para"] == cur and r["tarih"][:7] == ay)
        b = sum(r["tutar"] for r in rows if r["para"] == cur and r["tarih"][:7] == prev and int(r["tarih"][8:10]) <= today.day)
        wk = f"fazla:{cur}:{today.isocalendar()[1]}"
        if b > 0 and a > b * 1.25 and wk not in st and today.day >= 7:
            st[wk] = time.time()
            out.append(f"Bu ay {cur} harcamasi gecen ayin ayni donemine gore %{(a / b - 1) * 100:.0f} fazla "
                       f"({a:,.0f} / {b:,.0f} {cur}).".replace(",", "."))
    ALERT_F.write_text(json.dumps(st))
    return out
