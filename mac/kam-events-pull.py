#!/usr/bin/env python3
"""Sunucudaki KAM olaylarini (hatirlatici/alarm) Mac'e ceker ve sesli uyari kuyruguna koyar.

launchd ile surekli calisir (com.openjarvis.events). 30 sn'de bir SSH ile sunucuya sorar.
Mac uykudaysa calismaz; uyaninca 15 dk'dan eski olaylar sesli okunmaz (ses servisi atar).
"""
import json
import os
import subprocess
import time
from pathlib import Path

BASE = Path.home() / ".openjarvis"
STATE = BASE / "state"
CURSOR = STATE / "events.cursor"
ANNOUNCE = STATE / "announce"
LOG = BASE / "logs" / "events-pull.log"
SSH = os.environ.get("JARVIS_SERVER_SSH", "jarvis@SUNUCU_IP")
KEY = os.environ.get("JARVIS_SERVER_KEY", str(Path.home() / ".ssh" / "kam_sunucu"))
EVERY = 30


def log(m: str) -> None:
    LOG.parent.mkdir(parents=True, exist_ok=True)
    with LOG.open("a") as f:
        f.write(time.strftime("%Y-%m-%d %H:%M:%S ") + m + "\n")


def main() -> None:
    STATE.mkdir(parents=True, exist_ok=True)
    ANNOUNCE.mkdir(parents=True, exist_ok=True)
    try:
        since = float(CURSOR.read_text())
    except Exception:
        since = time.time()  # ilk calisma: gecmisi okuma
    log(f"basladi, imlec {since:.0f}")
    fails = 0
    while True:
        try:
            p = subprocess.run(
                ["ssh", "-i", KEY, "-o", "BatchMode=yes", "-o", "ConnectTimeout=8", SSH,
                 f"cd ~/.openjarvis && JARVIS_NODE=server .venv/bin/python extensions/reminders.py events {since}"],
                capture_output=True, text=True, timeout=30)
            if p.returncode != 0:
                raise RuntimeError(f"ssh cikis {p.returncode}")
            for line in p.stdout.splitlines():
                e = json.loads(line)
                since = max(since, float(e["t"]))
                alarm = e.get("tur") == "alarm"
                text = (f"ALARM / UYANDIRMA: {e['metin']} (saat {e['saat']}). Kullaniciyi enerjik ama nazik bir "
                        "sekilde uyandir, saati ve gunun ilk planini sorabilirsin."
                        if alarm else f"Hatirlatici zamani geldi: {e['metin']}")
                (ANNOUNCE / f"{int(e['t'] * 1000)}-rem.json").write_text(json.dumps(
                    {"text": text, "t": e["t"], "zorunlu": alarm, "kaynak": "hatirlatici"}, ensure_ascii=False))
                log(f"olay: {e.get('tur')} {e['metin'][:60]}")
            CURSOR.write_text(str(since))
            if fails:
                log("sunucuya yeniden ulasildi")
            fails = 0
        except Exception as ex:  # noqa: BLE001
            fails += 1
            if fails in (1, 10) or fails % 120 == 0:
                log(f"hata ({fails}): {type(ex).__name__}")
        time.sleep(EVERY)


if __name__ == "__main__":
    main()
