"""Yetenek klasorunu yukler; hata varsa cikis kodu 1. Gelistirici yapay zeka her degisiklikten sonra calistirir."""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path.home() / ".openjarvis" / "extensions"))
import jarvis_core  # noqa: E402

tools, handlers, errors = jarvis_core.load_skills()
names = [t["name"] for t in tools]
core = {t["name"] for t in jarvis_core.CORE_TOOLS}
dupes = sorted({n for n in names if names.count(n) > 1} | (set(names) & core))
for t in tools:
    schema = json.dumps(t.get("inputSchema", {}))
    if "$defs" in schema or "$ref" in schema:
        errors.append(f"{t['name']}: inputSchema icinde $defs/$ref kullanilamaz (Gemini reddeder)")
if dupes:
    errors.append(f"cakisan arac adlari: {dupes}")
print("yetenekler:", ", ".join(names) or "(yok)")
if errors:
    print("HATALAR:\n- " + "\n- ".join(errors))
    sys.exit(1)
print("OK")
