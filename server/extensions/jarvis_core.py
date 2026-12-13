"""Jarvis cekirdek yetenekleri: Mac'te komut calistirma + kendine yeni yetenek yazma.

Yetenek (skill) sistemi:
  ~/.openjarvis/skills/*.py  -> her dosya TOOLS (liste) ve HANDLERS (ad -> fonksiyon) tanimlar.
  Her yeni sesli oturumda / her MCP tools/list cagrisinda yeniden yuklenir: eklenen yetenek
  bir sonraki "Hey Jarvis"te hazirdir. Klasor git ile surumlenir; "geri al" son eklemeyi iptal eder.

Yeni yetenekleri Claude Code (headless `claude -p`) yazar: bin/jarvis-develop.sh arka planda calisir,
bitince Mac bildirimi + Telegram mesaji atar.
"""

from __future__ import annotations

import importlib.util
import json
import os
import re
import subprocess
import time
from pathlib import Path
from typing import Any, Callable

HOME = Path(os.environ.get("OPENJARVIS_HOME", Path.home() / ".openjarvis"))
SKILLS = HOME / "skills"
JOBS = HOME / "jobs"
DEVELOP = HOME / "bin" / "jarvis-develop.sh"

# Geri donusu olmayan / sistemi bozabilecek komutlar: bunlari Jarvis hic calistirmaz.
_DENY = [
    r"\bsudo\b", r"\brm\s+-[a-z]*r[a-z]*f?\s+(/|~|\$HOME)(\s|$)", r"\bmkfs", r"diskutil\s+(erase|zero)",
    r"\bdd\s+.*of=/dev/", r":\(\)\s*\{", r"secrets\.env", r"\bcsrutil\b", r"security\s+(find|dump)-",
]


# ---------------------------------------------------------------- yetenek yukleme
def load_skills() -> tuple[list[dict[str, Any]], dict[str, Callable[[dict], str]], list[str]]:
    tools: list[dict[str, Any]] = []
    handlers: dict[str, Callable[[dict], str]] = {}
    errors: list[str] = []
    if not SKILLS.is_dir():
        return tools, handlers, errors
    for f in sorted(SKILLS.glob("*.py")):
        if f.name.startswith("_"):
            continue
        try:
            spec = importlib.util.spec_from_file_location(f"jarvis_skill_{f.stem}", f)
            mod = importlib.util.module_from_spec(spec)  # type: ignore[arg-type]
            spec.loader.exec_module(mod)  # type: ignore[union-attr]
            for t in getattr(mod, "TOOLS", []):
                fn = getattr(mod, "HANDLERS", {}).get(t["name"])
                if fn is None:
                    errors.append(f"{f.name}: {t['name']} icin HANDLERS yok")
                    continue
                tools.append(t)
                handlers[t["name"]] = fn
        except Exception as e:  # noqa: BLE001
            errors.append(f"{f.name}: {type(e).__name__}: {e}")
    return tools, handlers, errors


# ---------------------------------------------------------------- mac_komut
def mac_komut(args: dict[str, Any]) -> str:
    cmd = (args.get("komut") or "").strip()
    if not cmd:
        return "Komut bos."
    for pat in _DENY:
        if re.search(pat, cmd):
            return f"Bu komutu guvenlik nedeniyle calistirmiyorum (kural: {pat}). Kullanici kendisi calistirmali."
    timeout = min(int(args.get("zaman_asimi_sn") or 60), 600)
    try:
        p = subprocess.run(["/bin/zsh", "-lc", cmd], capture_output=True, text=True,
                           timeout=timeout, cwd=str(Path.home()))
    except subprocess.TimeoutExpired:
        return f"Komut {timeout} sn icinde bitmedi, durduruldu."
    out = p.stdout[-4000:]
    err = p.stderr[-1500:]
    return f"cikis kodu {p.returncode}\n{out}" + (f"\nSTDERR:\n{err}" if err.strip() else "")


# ---------------------------------------------------------------- yetenek gelistirme
def yetenek_ekle(args: dict[str, Any]) -> str:
    istek = (args.get("istek") or "").strip()
    if not istek:
        return "Ne eklenecegi belirtilmedi."
    JOBS.mkdir(exist_ok=True)
    job = time.strftime("%Y%m%d-%H%M%S")
    (JOBS / f"{job}.json").write_text(json.dumps(
        {"id": job, "istek": istek, "durum": "calisiyor", "baslangic": time.time()}, ensure_ascii=False))
    subprocess.Popen([str(DEVELOP), job, istek], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                     stdin=subprocess.DEVNULL, start_new_session=True)
    return (f"Gelistirme basladi (is {job}). Genelde 2-10 dakika surer; bitince Mac bildirimi ve "
            "Telegram mesaji gelecek. Yeni yetenek bir sonraki sohbette hazir olur.")


def yetenek_durumu(_args: dict[str, Any]) -> str:
    if not JOBS.is_dir():
        return "Hic gelistirme isi yok."
    rows = []
    for f in sorted(JOBS.glob("*.json"))[-5:]:
        j = json.loads(f.read_text())
        rows.append(f"- {j['id']} [{j['durum']}] {j['istek'][:80]}" + (f" -> {j['sonuc'][:300]}" if j.get("sonuc") else ""))
    return "\n".join(rows)


def yetenekleri_listele(_args: dict[str, Any]) -> str:
    tools, _, errors = load_skills()
    lines = [f"- {t['name']}: {t.get('description', '')[:120]}" for t in tools] or ["(henuz eklenmis yetenek yok)"]
    if errors:
        lines.append("Yuklenemeyenler: " + "; ".join(errors))
    return "\n".join(lines)


def yetenek_calistir(args: dict[str, Any]) -> str:
    _, handlers, errors = load_skills()
    fn = handlers.get(args.get("ad", ""))
    if fn is None:
        return f"Boyle bir yetenek yok: {args.get('ad')}. Mevcutlar: {', '.join(handlers) or 'yok'}" + (
            f" (hatalar: {errors})" if errors else "")
    a = args.get("argumanlar") or {}
    if isinstance(a, str):
        a = json.loads(a or "{}")
    return str(fn(a))


def yetenegi_geri_al(_args: dict[str, Any]) -> str:
    log = subprocess.run(["git", "-C", str(SKILLS), "log", "-1", "--format=%s"], capture_output=True, text=True)
    msg = log.stdout.strip()
    if not msg.startswith("yetenek"):
        return f"Geri alinacak yetenek commit'i yok (son: {msg or 'yok'})."
    p = subprocess.run(["git", "-C", str(SKILLS), "revert", "--no-edit", "HEAD"], capture_output=True, text=True)
    return f"Geri alindi: {msg}" if p.returncode == 0 else f"Geri alinamadi: {p.stderr[-400:]}"


CORE_TOOLS = [
    {
        "name": "mac_komut",
        "description": "Kullanicinin Mac'inde zsh komutu calistirir ve ciktiyi dondurur (uygulama acma: `open -a Safari`, "
                       "dosya arama, sistem bilgisi, ses seviyesi: `osascript -e 'set volume output volume 50'`, vb.). "
                       "Silme/uzerine yazma/mesaj gonderme gibi geri donusu zor islerden once kullanicidan onay al.",
        "inputSchema": {"type": "object", "properties": {
            "komut": {"type": "string", "description": "calistirilacak zsh komutu"},
            "zaman_asimi_sn": {"type": "integer", "description": "varsayilan 60, en fazla 600"},
        }, "required": ["komut"]},
    },
    {
        "name": "yetenek_ekle",
        "description": "Jarvis'e kalici yeni bir yetenek (arac) yazdirir: istenen ozelligi bir gelistirici yapay zeka "
                       "arka planda kodlar, test eder ve ekler (2-10 dk). Mevcut araclarla yapilamayan bir istek "
                       "geldiginde kullan. 'istek' alanina ne yapmasi gerektigini ayrintili Turkce yaz.",
        "inputSchema": {"type": "object", "properties": {
            "istek": {"type": "string", "description": "eklenecek yetenegin ayrintili tarifi"},
        }, "required": ["istek"]},
    },
    {
        "name": "yetenek_durumu",
        "description": "Devam eden / biten yetenek gelistirme islerinin durumunu verir.",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "yetenekleri_listele",
        "description": "Sonradan eklenmis tum yetenekleri listeler.",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "yetenek_calistir",
        "description": "Sonradan eklenmis bir yetenegi adiyla calistirir (once yetenekleri_listele ile adini ogren).",
        "inputSchema": {"type": "object", "properties": {
            "ad": {"type": "string"},
            "argumanlar": {"type": "object", "description": "yetenegin parametreleri"},
        }, "required": ["ad"]},
    },
    {
        "name": "yetenegi_geri_al",
        "description": "Son eklenen yetenegi geri alir (bozuk ya da istenmeyen bir yetenek eklendiyse).",
        "inputSchema": {"type": "object", "properties": {}},
    },
]

CORE_HANDLERS = {
    "mac_komut": mac_komut,
    "yetenek_ekle": yetenek_ekle,
    "yetenek_durumu": yetenek_durumu,
    "yetenekleri_listele": yetenekleri_listele,
    "yetenek_calistir": yetenek_calistir,
    "yetenegi_geri_al": yetenegi_geri_al,
}

# Sunucuda (JARVIS_NODE=server) Mac komutu yok: orada komut calistirma araci sunulmaz.
if os.environ.get("JARVIS_NODE") == "server":
    CORE_TOOLS = [t for t in CORE_TOOLS if t["name"] != "mac_komut"]
    CORE_HANDLERS.pop("mac_komut", None)
