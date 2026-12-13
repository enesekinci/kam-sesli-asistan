# Mimari

## Telefon (android/)

| Dosya | Görev |
|---|---|
| `WakeService.kt` | Ön plan servisi; mikrofonu sürekli dinler, openWakeWord ile "Hey Jarvis" arar, 30 sn'de bir sunucudan duyuru çeker ve sesli söyler |
| `WakeWord.kt` | melspectrogram → embedding → hey_jarvis ONNX zinciri |
| `SpeakerId.kt` | CAM++ ses izi; uyanma sesini kayıtlı sesle karşılaştırır |
| `Talk.kt` | Mod seçimi: `CheapSession` (ucuz) ya da `LiveSession` (canlı) |
| `CheapSession.kt` | Android SpeechRecognizer → `/voice/turn` → TTS; görüşme ses yolu (AEC), söz kesme |
| `LiveSession.kt` | Gemini Live websocket (geçici token sunucudan); araç çağrılarını telefonda ya da sunucuda çalıştırır; "Kapat" ile yerel kesme |
| `PhoneTools.kt` | Telefon araçları: alarm, arama, mesaj, uygulama, ekran okuma (erişilebilirlik) |
| `KamNotifications.kt` | Bildirim dinleyici (WhatsApp mesajı geldi → duyuru) |
| `Health.kt`, `Movement.kt` | Health Connect adım/uyku; 5 dk'da bir son 60 dk adım → sunucu |
| `AlarmActivity.kt` | Yürümeden ya da işlem çözmeden susmayan alarm |
| `Updater.kt` | Sunucudaki yeni APK'yı indirip kurar |

## Sunucu (server/)

| Dosya | Görev |
|---|---|
| `jarvis_server.py` | FastAPI + Telegram botu + zamanlayıcı. `@server_tool` ile araç kaydı; aynı araçlar Telegram, ucuz ve canlı modda |
| `kam_mail.py` | Çoklu IMAP kutusu: okunmamışlar, okuma, taslak, dürtme, yeni e-posta nöbetçisi |
| `harcama.py` | Harcama defteri, aylık özet, vade/zam/aşırı harcama uyarıları |
| `koc.py` | Pomodoro durumu, davet, mola; oturma uyarısı (Mac boşta süresi + adım) |
| `extensions/reminders.py` | Hatırlatıcı/alarm ve duyuru kuyruğu (`events.jsonl`), bildirim sessize alma |
| `extensions/gcal_mcp.py`, `jarvis_core.py` | Google Takvim, Notion, saat araçları (MCP biçiminde) |
| `extensions/mac_bridge.py` | Mac köprüsüne istemci |

Veri: `~/.openjarvis/data/` altında JSON/JSONL dosyaları (konuşmalar, hafıza, defterler, harcamalar, pomodoro, sağlık).

## Akışlar

- **Uyanma:** WakeService skor ≥ eşik → son 2 sn sesin ses izi ≥ 0.40 → bip → konuşma oturumu.
- **Duyuru:** sunucu `add_event("duyuru")` → telefon 30 sn'de bir çeker → iki bip → model kısa okur → kullanıcı cevap verebilir.
- **Kapat:** dinleme metni kesme sözü → ses yutulur, oturum biter, 10 dk otomatik duyuru yok.
- **E-posta nöbetçisi:** 10 dk'da bir yeni e-postalar → tek model çağrısı: önemli mi + harcama var mı → duyuru/Telegram + harcama defteri.
