"""Minimal stdio MCP server: Google Calendar read/write for OpenJarvis.

Reuses the OAuth token that `jarvis connect gdrive` stores in
~/.openjarvis/connectors/ (scope: https://www.googleapis.com/auth/calendar).
Protocol: newline-delimited JSON-RPC 2.0 on stdin/stdout.
"""

from __future__ import annotations

import json
import os
import sys
from pathlib import Path
from typing import Any

import httpx

try:  # Mac: OpenJarvis kurulu
    from openjarvis.connectors.oauth import load_tokens, refresh_google_token
except ImportError:  # sunucu: OpenJarvis yok, ayni davranisin sade kopyasi
    def load_tokens(path: str) -> dict[str, Any] | None:
        try:
            return json.loads(Path(path).read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            return None

    def refresh_google_token(path: str) -> str | None:
        tok = load_tokens(path) or {}
        if not all(tok.get(k) for k in ("refresh_token", "client_id", "client_secret")):
            return None
        try:
            r = httpx.post("https://oauth2.googleapis.com/token", timeout=20, data={
                "client_id": tok["client_id"], "client_secret": tok["client_secret"],
                "refresh_token": tok["refresh_token"], "grant_type": "refresh_token"})
            r.raise_for_status()
        except httpx.HTTPError:
            return None
        tok.update(r.json())
        p = Path(path)
        p.write_text(json.dumps(tok), encoding="utf-8")
        p.chmod(0o600)
        return tok.get("access_token")

API = "https://www.googleapis.com/calendar/v3"
DEFAULT_TZ = os.environ.get("JARVIS_TIMEZONE", "Europe/Istanbul")
CONNECTORS = Path(os.environ.get("OPENJARVIS_HOME", Path.home() / ".openjarvis")) / "connectors"
TOKEN_FILES = ["gcalendar.json", "google.json"]

TOOLS = [
    {
        "name": "get_current_time",
        "description": (
            "Şu anki tarih, saat ve gün adını döndürür. 'yarın', 'cuma', "
            "'haftaya' gibi göreli zamanları hesaplamadan ÖNCE çağır."
        ),
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "calendar_create_event",
        "description": (
            "Google Takvim'e yeni etkinlik ekler. start/end ISO 8601 "
            "(örn. 2026-12-11T14:00:00). Tüm gün etkinlik için YYYY-MM-DD ver."
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "summary": {"type": "string", "description": "Etkinlik başlığı"},
                "start": {"type": "string", "description": "Başlangıç (ISO 8601 veya YYYY-MM-DD)"},
                "end": {"type": "string", "description": "Bitiş (ISO 8601 veya YYYY-MM-DD)"},
                "description": {"type": "string"},
                "location": {"type": "string"},
                "timezone": {"type": "string", "description": f"Varsayılan {DEFAULT_TZ}"},
                "calendar_id": {"type": "string", "description": "Varsayılan: primary"},
            },
            "required": ["summary", "start", "end"],
        },
    },
    {
        "name": "calendar_list_events",
        "description": "Belirtilen aralıktaki Google Takvim etkinliklerini listeler.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "time_min": {"type": "string", "description": "RFC3339, örn. 2026-12-11T00:00:00+03:00"},
                "time_max": {"type": "string", "description": "RFC3339"},
                "max_results": {"type": "integer", "default": 20},
                "calendar_id": {"type": "string"},
            },
            "required": ["time_min", "time_max"],
        },
    },
    {
        "name": "notion_create_note",
        "description": (
            "Notion'a yeni not (sayfa) oluşturur. İçerikte '- ' ile başlayan satırlar "
            "madde işareti olur. parent_page_id verilmezse varsayılan not sayfasının altına eklenir."
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "title": {"type": "string", "description": "Not başlığı"},
                "content": {"type": "string", "description": "Not içeriği (düz metin, satır satır)"},
                "parent_page_id": {"type": "string", "description": "İsteğe bağlı üst sayfa ID'si"},
            },
            "required": ["title"],
        },
    },
    {
        "name": "notion_append_to_note",
        "description": "Var olan bir Notion sayfasının sonuna metin ekler.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "page_id": {"type": "string"},
                "content": {"type": "string"},
            },
            "required": ["page_id", "content"],
        },
    },
    {
        "name": "notion_search",
        "description": "Notion'da başlığa göre sayfa arar; boş sorgu son sayfaları listeler. Sayfa ID'lerini döndürür.",
        "inputSchema": {
            "type": "object",
            "properties": {"query": {"type": "string"}},
        },
    },
    {
        "name": "notion_read_note",
        "description": "Bir Notion sayfasının metin içeriğini okur.",
        "inputSchema": {
            "type": "object",
            "properties": {"page_id": {"type": "string"}},
            "required": ["page_id"],
        },
    },
    {
        "name": "calendar_delete_event",
        "description": "Google Takvim'den event_id ile etkinlik siler.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "event_id": {"type": "string"},
                "calendar_id": {"type": "string"},
            },
            "required": ["event_id"],
        },
    },
]


def _token_path() -> Path:
    for name in TOKEN_FILES:
        p = CONNECTORS / name
        if p.exists():
            return p
    raise RuntimeError("Google bağlantısı yok. Önce `jarvis connect gdrive` çalıştır.")


def _request(method: str, url: str, **kw: Any) -> httpx.Response:
    path = _token_path()
    tokens = load_tokens(str(path)) or {}
    token = tokens.get("access_token") or tokens.get("token")
    for attempt in range(2):
        resp = httpx.request(
            method, url, headers={"Authorization": f"Bearer {token}"}, timeout=20.0, **kw
        )
        if resp.status_code != 401 or attempt == 1:
            return resp
        token = refresh_google_token(str(path))
        if not token:
            raise RuntimeError("Google token yenilenemedi; `jarvis connect gdrive` ile tekrar bağlan.")
    return resp


def _when(value: str, tz: str) -> dict[str, str]:
    if len(value) == 10:  # YYYY-MM-DD → all-day
        return {"date": value}
    return {"dateTime": value, "timeZone": tz}


def create_event(args: dict[str, Any]) -> str:
    tz = args.get("timezone") or DEFAULT_TZ
    cal = args.get("calendar_id") or "primary"
    body = {
        "summary": args["summary"],
        "start": _when(args["start"], tz),
        "end": _when(args["end"], tz),
    }
    for k in ("description", "location"):
        if args.get(k):
            body[k] = args[k]
    resp = _request("POST", f"{API}/calendars/{cal}/events", json=body)
    resp.raise_for_status()
    ev = resp.json()
    return f"Etkinlik oluşturuldu: {ev.get('summary')} ({ev.get('id')}) {ev.get('htmlLink', '')}"


def list_events(args: dict[str, Any]) -> str:
    cal = args.get("calendar_id") or "primary"
    params = {
        "timeMin": args["time_min"],
        "timeMax": args["time_max"],
        "maxResults": int(args.get("max_results") or 20),
        "singleEvents": "true",
        "orderBy": "startTime",
    }
    resp = _request("GET", f"{API}/calendars/{cal}/events", params=params)
    resp.raise_for_status()
    items = resp.json().get("items", [])
    if not items:
        return "Bu aralıkta etkinlik yok."
    lines = []
    for ev in items:
        start = ev.get("start", {})
        lines.append(f"- {start.get('dateTime') or start.get('date')}: {ev.get('summary', '(başlıksız)')} [id={ev.get('id')}]")
    return "\n".join(lines)


def delete_event(args: dict[str, Any]) -> str:
    cal = args.get("calendar_id") or "primary"
    resp = _request("DELETE", f"{API}/calendars/{cal}/events/{args['event_id']}")
    if resp.status_code not in (200, 204):
        resp.raise_for_status()
    return "Etkinlik silindi."


# ---------------------------------------------------------------- Notion

NOTION_API = "https://api.notion.com/v1"
NOTION_VERSION = "2025-09-03"


def _notion(method: str, path: str, **kw: Any) -> dict[str, Any]:
    token = os.environ.get("NOTION_TOKEN", "")
    if not token:
        raise RuntimeError("NOTION_TOKEN tanımlı değil (secrets.env).")
    resp = httpx.request(
        method,
        f"{NOTION_API}{path}",
        headers={
            "Authorization": f"Bearer {token}",
            "Notion-Version": NOTION_VERSION,
            "Content-Type": "application/json",
        },
        timeout=20.0,
        **kw,
    )
    if resp.status_code >= 400:
        raise RuntimeError(f"Notion API hatası {resp.status_code}: {resp.text[:400]}")
    return resp.json()


def _title_of(obj: dict[str, Any]) -> str:
    for prop in (obj.get("properties") or {}).values():
        if prop.get("type") == "title":
            return "".join(t.get("plain_text", "") for t in prop["title"])
    return "".join(t.get("plain_text", "") for t in obj.get("title", []))


def _search_pages(query: str = "") -> list[dict[str, Any]]:
    body: dict[str, Any] = {
        "page_size": 20,
        "filter": {"property": "object", "value": "page"},
        "sort": {"direction": "descending", "timestamp": "last_edited_time"},
    }
    if query:
        body["query"] = query
    return _notion("POST", "/search", json=body).get("results", [])


def _default_parent() -> str:
    env_id = os.environ.get("NOTION_NOTES_PAGE_ID", "").strip()
    if env_id:
        return env_id
    pages = _search_pages()
    # Prefer a top-level page shared with the integration, ideally named like "Jarvis"/"Not".
    top = [p for p in pages if p.get("parent", {}).get("type") == "workspace"] or pages
    if not top:
        raise RuntimeError(
            "Entegrasyonla paylaşılmış Notion sayfası yok. Bir sayfada ⋯ → Connections → Jarvis ekle."
        )
    for p in top:
        if any(k in _title_of(p).lower() for k in ("jarvis", "not")):
            return p["id"]
    return top[0]["id"]


def _text_blocks(content: str) -> list[dict[str, Any]]:
    blocks = []
    for raw in content.splitlines():
        line = raw.rstrip()
        if not line:
            continue
        kind = "paragraph"
        if line.lstrip().startswith(("- ", "* ", "• ")):
            kind, line = "bulleted_list_item", line.lstrip()[2:]
        for i in range(0, len(line), 1900):
            blocks.append(
                {
                    "object": "block",
                    "type": kind,
                    kind: {"rich_text": [{"type": "text", "text": {"content": line[i : i + 1900]}}]},
                }
            )
    return blocks[:100]


def notion_create_note(args: dict[str, Any]) -> str:
    parent = args.get("parent_page_id") or _default_parent()
    body: dict[str, Any] = {
        "parent": {"page_id": parent},
        "properties": {"title": {"title": [{"text": {"content": args["title"][:200]}}]}},
    }
    if args.get("content"):
        body["children"] = _text_blocks(args["content"])
    page = _notion("POST", "/pages", json=body)
    return f"Not oluşturuldu: {args['title']} (id={page['id']}) {page.get('url', '')}"


def notion_append(args: dict[str, Any]) -> str:
    _notion("PATCH", f"/blocks/{args['page_id']}/children", json={"children": _text_blocks(args["content"])})
    return "Nota eklendi."


def notion_search(args: dict[str, Any]) -> str:
    pages = _search_pages(args.get("query") or "")
    if not pages:
        return "Sonuç yok (sayfa entegrasyonla paylaşılmamış olabilir)."
    return "\n".join(f"- {_title_of(p) or '(başlıksız)'} [id={p['id']}]" for p in pages)


def notion_read(args: dict[str, Any]) -> str:
    data = _notion("GET", f"/blocks/{args['page_id']}/children", params={"page_size": 100})
    lines = []
    for b in data.get("results", []):
        rt = (b.get(b.get("type", ""), {}) or {}).get("rich_text", [])
        text = "".join(t.get("plain_text", "") for t in rt)
        if text:
            lines.append(("- " if b["type"].endswith("list_item") else "") + text)
    return "\n".join(lines) or "(sayfa boş)"


# ---------------------------------------------------------------- time


def current_time(_args: dict[str, Any]) -> str:
    from datetime import datetime
    from zoneinfo import ZoneInfo

    now = datetime.now(ZoneInfo(DEFAULT_TZ))
    gunler = ["Pazartesi", "Salı", "Çarşamba", "Perşembe", "Cuma", "Cumartesi", "Pazar"]
    return f"{now.isoformat(timespec='minutes')} ({gunler[now.weekday()]}, saat dilimi {DEFAULT_TZ})"


HANDLERS = {
    "get_current_time": current_time,
    "calendar_create_event": create_event,
    "calendar_list_events": list_events,
    "calendar_delete_event": delete_event,
    "notion_create_note": notion_create_note,
    "notion_append_to_note": notion_append,
    "notion_search": notion_search,
    "notion_read_note": notion_read,
}

# Cekirdek: Mac komutu + kendine yetenek ekleme (jarvis_core.py)
sys.path.insert(0, str(Path(__file__).resolve().parent))
import jarvis_core  # noqa: E402

TOOLS += jarvis_core.CORE_TOOLS
HANDLERS.update(jarvis_core.CORE_HANDLERS)

# Hatirlatici/alarm (kayitlar sunucuda; Mac'te SSH ile sunucuya gider)
import reminders  # noqa: E402

TOOLS += reminders.TOOLS
HANDLERS.update(reminders.HANDLERS)
import mac_bridge  # noqa: E402  (telefondan Mac / Claude Code)
TOOLS += mac_bridge.TOOLS
HANDLERS.update(mac_bridge.HANDLERS)


def handle(msg: dict[str, Any]) -> dict[str, Any] | None:
    method = msg.get("method")
    mid = msg.get("id")
    if mid is None:  # notification
        return None
    if method == "initialize":
        result: Any = {
            "protocolVersion": msg.get("params", {}).get("protocolVersion", "2025-03-26"),
            "capabilities": {"tools": {}},
            "serverInfo": {"name": "gcal", "version": "0.1.0"},
        }
    elif method == "tools/list":
        result = {"tools": TOOLS}
    elif method == "tools/call":
        params = msg.get("params", {})
        fn = HANDLERS.get(params.get("name"))
        if fn is None:
            return {"jsonrpc": "2.0", "id": mid, "error": {"code": -32601, "message": "unknown tool"}}
        try:
            text, is_error = fn(params.get("arguments") or {}), False
        except httpx.HTTPStatusError as e:
            text, is_error = f"Google API hatası {e.response.status_code}: {e.response.text[:500]}", True
        except Exception as e:  # noqa: BLE001
            text, is_error = f"Hata: {e}", True
        result = {"content": [{"type": "text", "text": text}], "isError": is_error}
    elif method == "ping":
        result = {}
    else:
        return {"jsonrpc": "2.0", "id": mid, "error": {"code": -32601, "message": f"unknown method {method}"}}
    return {"jsonrpc": "2.0", "id": mid, "result": result}


def main() -> None:
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            msg = json.loads(line)
        except json.JSONDecodeError:
            continue
        reply = handle(msg)
        if reply is not None:
            sys.stdout.write(json.dumps(reply, ensure_ascii=False) + "\n")
            sys.stdout.flush()


if __name__ == "__main__":
    main()
