"""KAM -> Mac koprusu araclari (sunucuda calisir).

Mac, ters SSH tuneliyle sunucunun 127.0.0.1:8710 adresine baglanir (com.openjarvis.tunnel).
Mac kapali/uykudaysa tunel yoktur: araclar bunu soyler.
"""
from __future__ import annotations

import json
import os
import urllib.error
import urllib.request
from typing import Any

URL = "http://127.0.0.1:8710"
SERVER_URL = "http://127.0.0.1:8711"   # sunucudaki Claude Code (Mac kapaliyken)
CLAUDE_TOOLS = {"claude_sohbetleri", "claude_sohbete_yaz", "claude_yeni_gorev", "claude_isleri"}


def _call(name: str, args: dict[str, Any]) -> str:
    if name in CLAUDE_TOOLS and args.get("yer") == "sunucu":
        srv = _post(SERVER_URL, name, args)
        return srv if srv is not None else json.dumps({"hata": "sunucudaki Claude koprusu calismiyor"})
    out = _post(URL, name, args)
    if out is not None:
        return out
    if name in CLAUDE_TOOLS and args.get("yer") != "mac":
        srv = _post(SERVER_URL, name, args)
        if srv is not None:
            return json.dumps({"not": "Mac kapali; bu islem SUNUCUDAKI Claude Code'da (Mac'teki dosyalara erisimi yok, "
                               "projeler ~/projeler'de). Kullaniciya bunu kisaca soyle.", **json.loads(srv)}, ensure_ascii=False)
    return json.dumps({"hata": "Mac kapali ya da uykuda (baglanti yok). Kullaniciya Mac'i acmasini soyle."})


def _post(base: str, name: str, args: dict[str, Any]) -> str | None:
    tok = os.environ.get("MAC_BRIDGE_TOKEN", "")
    args = {k: v for k, v in args.items() if k != "yer"}
    req = urllib.request.Request(f"{base}/call", data=json.dumps({"name": name, "args": args}).encode(),
                                 headers={"Authorization": f"Bearer {tok}", "Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            return r.read().decode()
    except urllib.error.HTTPError as e:
        return e.read().decode()[:500]
    except (urllib.error.URLError, ConnectionError, TimeoutError):
        return None


NEEDS_OK = {"claude_sohbete_yaz", "claude_yeni_gorev"}


def _h(name: str):  # noqa: ANN202
    def run(args: dict[str, Any]) -> str:
        args = dict(args or {})
        if name in NEEDS_OK and args.pop("onaylandi", None) is not True:
            return json.dumps({"hata": "Once kullaniciya ne gonderecegini soyle, 'evet' derse onaylandi=true ile cagir."})
        return _call(name, args)
    return run


def _o(props: dict[str, Any], req: list[str] | None = None) -> dict[str, Any]:
    return {"type": "object", "properties": props, **({"required": req} if req else {})}


S = {"type": "string"}
TOOLS = [
    {"name": "github_durumu",
     "description": "GitHub: kullanicinin acik PR'lari (CI yesil/kirik, inceleme, cakisma) ve ondan inceleme bekleyen PR'lar. "
                    "Mac acikken calisir. 'PR'lar ne durumda', 'GitHub'da ne var' icin.",
     "inputSchema": _o({})},
    {"name": "claude_sohbetleri",
     "description": "Mac'teki son Claude Code sohbetlerini listeler (baslik, proje, ne zaman, su an calisiyor mu, son "
                    "mesaj). 'Claude'da ne var', 'hangi isler bekliyor' gibi sorularda kullan.",
     "inputSchema": _o({"adet": {"type": "integer"}, "ara": {**S, "description": "Baslik/proje filtresi"}})},
    {"name": "claude_sohbete_yaz",
     "description": "Mac'teki var olan bir Claude Code sohbetine mesaj yazip kaldigi yerden devam ettirir (arka planda "
                    "calisir, bitince telefona haber gelir). sohbet: baslik, proje adi ya da id. Mesaji ve sohbeti "
                    "kullaniciya bir cumleyle teyit ettir.",
     "inputSchema": _o({"sohbet": S, "mesaj": S, "onaylandi": {"type": "boolean", "description": "Kullanici sesli evet dedi mi"}}, ["sohbet", "mesaj", "onaylandi"])},
    {"name": "claude_yeni_gorev",
     "description": "Mac'te bir proje klasorunde yeni Claude Code gorevi baslatir (arka planda; bitince haber gelir). "
                    "klasor: proje adi (ornek: web-sitem) ya da tam yol.",
     "inputSchema": _o({"yer": {"type": "string", "enum": ["mac", "sunucu"], "description": "bos = Mac (kapaliysa otomatik sunucu); kullanici sunucuda derse sunucu"}, "klasor": S, "gorev": S, "onaylandi": {"type": "boolean", "description": "Kullanici sesli evet dedi mi"}}, ["klasor", "gorev", "onaylandi"])},
    {"name": "claude_isleri", "description": "Sesle baslatilan Claude Code islerinin durumu ve sonuclari.",
     "inputSchema": _o({})},
    {"name": "mac_uygulama_ac", "description": "Mac'te bir uygulamayi acar (ornek: Safari, Mail, Spotify).",
     "inputSchema": _o({"ad": S}, ["ad"])},
    {"name": "mac_durum", "description": "Mac acik mi, pil, on plandaki uygulama, kac dakikadir bosta.",
     "inputSchema": _o({})},
    {"name": "mac_ekrani_kilitle", "description": "Mac ekranini kapatip kilitler.", "inputSchema": _o({})},
]
HANDLERS = {t["name"]: _h(t["name"]) for t in TOOLS}
