"""KAM koc: pomodoro (gunluk hedef, onayla baslama, calisma/mola takibi) + uzun oturma uyarisi.

Durum: ~/.openjarvis/data/koc.json. tick() zamanlayicidan ~20 sn'de bir cagrilir ve soylenecek cumleleri dondurur:
[(tur, metin)] ; tur "hatirlatici" (Kapat sessizligini deler) ya da "duyuru".
Oturma: Mac'in bosta kalma suresi (HIDIdleTime) ile olculur; Mac kapaliysa olcmez.
"""
from __future__ import annotations

import json
import os
import time
from pathlib import Path
from typing import Any

F = Path.home() / ".openjarvis" / "data" / "koc.json"
WORK_MIN = 25
SHORT_BREAK = 5
LONG_BREAK = 15
INVITE_GAP = 40 * 60          # davetler arasi
SIT_LIMIT = 50 * 60           # bu kadar kesintisiz bilgisayar basi -> kalk uyarisi
SIT_REPEAT = 20 * 60
IDLE_BREAK_MIN = 5            # Mac bu kadar dk bostaysa kalkti say
DEFAULT = {"hedef": 0, "gun": "", "tamam": 0, "faz": "bos", "bitis": 0, "basla": 0, "davet_son": 0,
           "mola_uyari": False, "oturma_basla": 0, "oturma_uyari": 0, "gecmis": {}, "calisma_dk": 0}


def _load() -> dict[str, Any]:
    st = dict(DEFAULT)
    if F.exists():
        try:
            st.update(json.loads(F.read_text()))
        except json.JSONDecodeError:
            pass
    return st


def _save(st: dict[str, Any]) -> None:
    F.parent.mkdir(parents=True, exist_ok=True)
    F.write_text(json.dumps(st, ensure_ascii=False))
    os.chmod(F, 0o600)


def _roll(st: dict[str, Any], day: str) -> None:
    if st["gun"] != day:
        if st["gun"]:
            st["gecmis"][st["gun"]] = {"tamam": st["tamam"], "hedef": st["hedef"], "dk": st["calisma_dk"]}
            st["gecmis"] = dict(sorted(st["gecmis"].items())[-60:])
        st.update(gun=day, tamam=0, calisma_dk=0)
        if st["faz"] != "bos" and time.time() > st["bitis"]:
            st["faz"] = "bos"


def _progress(st: dict[str, Any]) -> str:
    return f"{st['tamam']}/{st['hedef']}" if st["hedef"] else str(st["tamam"])


def set_goal(n: int, day: str) -> str:
    st = _load()
    _roll(st, day)
    st["hedef"] = max(0, int(n))
    st["davet_son"] = 0
    _save(st)
    return f"Gunluk pomodoro hedefi {st['hedef']} oldu (bugun {st['tamam']} tamam). Bilgisayar basindayken davet edecegim."


def start(day: str, dk: int | None = None) -> str:
    st = _load()
    _roll(st, day)
    dk = int(dk or WORK_MIN)
    now = time.time()
    st.update(faz="calisma", basla=now, bitis=now + dk * 60, mola_uyari=False, oturma_uyari=now)
    _save(st)
    return (f"Pomodoro basladi: {dk} dakika calisma (bugun {_progress(st)} tamam, bu {st['tamam'] + 1}. pomodoro). "
            f"Bitince haber verecegim.")


def stop(day: str) -> str:
    st = _load()
    _roll(st, day)
    was = st["faz"]
    if was == "calisma":
        st["calisma_dk"] += int((time.time() - st["basla"]) / 60)
    st.update(faz="bos", bitis=0, davet_son=time.time())
    _save(st)
    return "Pomodoro durduruldu (sayilmadi)." if was == "calisma" else ("Mola bitirildi." if was == "mola" else "Calisan pomodoro yok.")


def status(day: str) -> str:
    st = _load()
    _roll(st, day)
    _save(st)
    left = max(0, int((st["bitis"] - time.time()) / 60))
    faz = {"calisma": f"calisma suruyor, {left} dk kaldi", "mola": f"moladasiniz, {left} dk kaldi", "bos": "su an pomodoro yok"}[st["faz"]]
    last7 = list(st["gecmis"].items())[-7:]
    hist = "; ".join(f"{d[5:]}: {v['tamam']}/{v['hedef']}" for d, v in last7)
    return (f"Bugun {_progress(st)} pomodoro, {st['calisma_dk']} dk odakli calisma; {faz}."
            + (f" Son gunler: {hist}." if hist else ""))


def _steps60(move: dict[str, Any] | None) -> tuple[int | None, bool]:
    """(son 60 dk adim, saat verisi var mi). Veri 12 dk'dan eskiyse yok sayilir."""
    if not move or time.time() - move.get("alindi", 0) > 12 * 60:
        return None, False
    vals = [int(move[k]) for k in ("saat_son60", "telefon_son60") if isinstance(move.get(k), (int, float))]
    return (max(vals) if vals else None), isinstance(move.get("saat_son60"), (int, float))


def tick(day: str, hour: int, mac_idle_min: int | None, move: dict[str, Any] | None = None) -> list[tuple[str, str]]:
    st = _load()
    _roll(st, day)
    now = time.time()
    out: list[tuple[str, str]] = []
    if st["faz"] == "calisma" and now >= st["bitis"]:
        st["tamam"] += 1
        st["calisma_dk"] += int((st["bitis"] - st["basla"]) / 60)
        long = st["tamam"] % 4 == 0
        brk = LONG_BREAK if long else SHORT_BREAK
        st.update(faz="mola", basla=now, bitis=now + brk * 60, mola_uyari=False)
        msg = f"Pomodoro bitti, aferin! Bugun {_progress(st)}. Simdi {brk} dakika mola; kalkin, biraz yuruyun, su icin."
        if st["hedef"] and st["tamam"] == st["hedef"]:
            msg = f"Tebrikler efendim, bugunku {st['hedef']} pomodoro hedefini tamamladiniz! {brk} dakika molayi hak ettiniz."
        elif st["hedef"] and st["hedef"] - st["tamam"] <= 2:
            msg += f" Hedefe sadece {st['hedef'] - st['tamam']} kaldi."
        out.append(("hatirlatici", msg))
    elif st["faz"] == "mola" and now >= st["bitis"]:
        st.update(faz="bos", davet_son=now)
        if st["hedef"] and st["tamam"] >= st["hedef"]:
            out.append(("hatirlatici", "Mola bitti efendim. Bugunku hedef tamam; devam etmek isterseniz soyleyin."))
        else:
            out.append(("hatirlatici", f"Mola bitti efendim. Bugun {_progress(st)}. Siradaki pomodoroya baslayalim mi?"))
    elif st["faz"] == "mola" and not st["mola_uyari"] and mac_idle_min == 0 and now - st["basla"] > 120:
        st["mola_uyari"] = True
        out.append(("duyuru", "Efendim, moladayiz ama hala bilgisayardasiniz. Birkac dakika kalkip gozlerinizi dinlendirin."))

    # Oturma: Mac kesintisiz kullaniliyorsa sure tut
    if mac_idle_min is not None:
        if mac_idle_min >= IDLE_BREAK_MIN:
            st["oturma_basla"] = 0
        elif mac_idle_min <= 2 and not st["oturma_basla"]:
            st["oturma_basla"] = now
    else:
        st["oturma_basla"] = 0
    if st["faz"] == "mola":
        st["oturma_basla"] = 0
    sat = now - st["oturma_basla"] if st["oturma_basla"] else 0
    steps, watch = _steps60(move)
    moved = steps is not None and steps >= 250          # son saatte yurumus: uyarma
    if (st["faz"] == "bos" and sat >= SIT_LIMIT and now - st["oturma_uyari"] >= SIT_REPEAT and 7 <= hour < 23 and not moved):
        st["oturma_uyari"] = now
        extra = f" Son bir saatte {steps} adim attiniz." if steps is not None else ""
        out.append(("duyuru", f"Efendim, {int(sat / 60)} dakikadir bilgisayar basindasiniz.{extra} Kalkip 5 dakika yuruyelim mi?"))
    # Bilgisayar disinda (TV, telefon, koltuk): saat 1 saattir neredeyse adim saymadiysa
    away = mac_idle_min is None or mac_idle_min >= IDLE_BREAK_MIN
    if (away and watch and steps is not None and steps < 100 and st["faz"] == "bos" and 9 <= hour < 21
            and now - st["oturma_uyari"] >= 60 * 60):
        st["oturma_uyari"] = now
        out.append(("duyuru", f"Efendim, son bir saatte sadece {steps} adim attiniz. Biraz kalkip yuruyelim mi?"))

    # Davet: hedef var, tamamlanmadi, bilgisayar basinda, bos
    if (st["faz"] == "bos" and st["hedef"] and st["tamam"] < st["hedef"] and 9 <= hour < 20
            and mac_idle_min is not None and mac_idle_min <= 2 and now - st["davet_son"] >= INVITE_GAP):
        st["davet_son"] = now
        left = st["hedef"] - st["tamam"]
        out.append(("duyuru", f"Efendim, bugun {_progress(st)} pomodorodayiz, {left} tane kaldi. Pomodoroya baslayalim mi?"))
    _save(st)
    return out
