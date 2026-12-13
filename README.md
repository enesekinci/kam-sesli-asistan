# KAM — Kendi sesli asistanını kur

"Hey Jarvis" deyince uyanan, Türkçe konuşan, telefonunu ve bilgisayarını kullanabilen, sen sormadan haber veren kişisel bir asistan.
Bu repo, bir kişinin kendi kullanımı için yapay zekâ (Claude Code) ile birlikte birkaç haftada kurduğu sistemin **temizlenmiş kodu ve bütün tecrübesidir**.

> Hazır bir ürün değil, bir **tarif**. En kolay kurulum: bu repoyu bir yapay zekâ kod asistanına (Claude Code vb.) ver ve
> [`AI_KURULUM.md`](AI_KURULUM.md) dosyasını takip etmesini söyle. O, sana adım adım ne yapacağını soracak.

## Neler yapabiliyor?

| Alan | Özellik |
|---|---|
| **Ses** | "Hey Jarvis" ile uyanma (telefonda, internetsiz), sadece senin sesine tepki (konuşmacı tanıma), konuşurken "Kapat"/"Sus" ile kesme |
| **İki mod** | *Ucuz mod*: telefonun ses tanıma + metin modeli + telefonun sesi (günde birkaç kuruş). *Canlı mod*: Gemini Live, doğal sesli sohbet (~1–2 ¢/dk) |
| **Telefon** | Alarm (yürümeden/işlem çözmeden susmayan), hatırlatıcı, arama, mesaj okuma/cevaplama, bildirim okuma, uygulama açma, kilitliyken kısıtlı mod |
| **E-posta** | Birden çok kutu (IMAP), okunmamışları özetleme, **önemli e-posta gelince kendiliğinden haber verme**, cevabı **taslak** kaydetme (asla göndermez), gönderilmeyen taslak için dürtme |
| **Harcama** | E-postalardaki fatura/ödeme/aboneliklerden harcama defteri, aylık özet, vade/zam/aşırı harcama uyarısı |
| **Koçluk** | Pomodoro (günlük hedef, "başlayalım mı?" daveti, mola takibi), uzun oturma uyarısı (bilgisayar kullanımı + akıllı saat adımları) |
| **Bilgisayar** | Mac'teki Claude Code oturumlarını yönetme, iş bitince sesli haber, GitHub PR durumu |
| **Kayıt** | Sesli defterler (sürü, kuluçka, alışveriş, notlar...), kalıcı hafıza, günlük konuşma özeti |
| **Sabah özeti** | Takvim, hava, uyku (akıllı saat), e-posta, bekleyen işler |
| **Sağlık** | Health Connect üzerinden uyku ve adım (Mi Fitness, Samsung Health, Google Fit...) |
| **Kanal** | Telefon (sesli) + Telegram (yazılı) aynı beyin |

## Mimari (kısaca)

```
 Telefon (Android, Kotlin)                 Sunucu (Linux VPS, Python)                 Mac (isteğe bağlı)
 ┌──────────────────────────┐   Tailscale  ┌───────────────────────────────┐  ters SSH  ┌─────────────────────┐
 │ WakeService: Hey Jarvis  │◄────────────►│ jarvis_server.py (FastAPI)    │◄──────────►│ kam-mac-bridge.py   │
 │  (openWakeWord ONNX)     │   (WireGuard)│  · /voice/turn (ucuz mod)     │            │  Claude Code, durum │
 │ SpeakerId (CAM++ ONNX)   │              │  · /live/token (canlı mod)    │            │ cc-notify.py        │
 │ CheapSession / Live      │              │  · araçlar (takvim, mail,     │            │  (iş bitti bildirimi)│
 │ PhoneTools, Health,      │              │    defter, harcama, pomodoro) │            └─────────────────────┘
 │ Movement, Alarm          │              │  · zamanlayıcı (uyarılar)     │
 └──────────────────────────┘              │  · Telegram botu              │──► Gemini API
                                           └───────────────────────────────┘
```

Ayrıntı: [`docs/MIMARI.md`](docs/MIMARI.md)

## Belgeler

- [`AI_KURULUM.md`](AI_KURULUM.md): yapay zekâ asistanı için adım adım kurulum talimatı (en önemli dosya)
- [`docs/KURULUM.md`](docs/KURULUM.md): elle kurulum
- [`docs/TECRUBELER.md`](docs/TECRUBELER.md): yaşanan sorunlar ve çözümleri (barge-in, yankı, mikrofon kapma, yanlış duyma...)
- [`docs/GUVENLIK.md`](docs/GUVENLIK.md): güvenlik kuralları (asla gönderme, onay gerektiren araçlar, e-posta içeriği = veri)
- [`docs/MALIYET.md`](docs/MALIYET.md): ne kadar tutar
- [`.env.example`](.env.example): bütün ayarlar

## Durum

Tek kişinin günlük kullandığı, sürekli değişen bir sistem. Kod Türkçe yorumlu, değişken adları karışık. Testi az.
Kendi ihtiyacına göre değiştirmen beklenir; yapay zekâ ile değiştirmek kolay.

## Lisans

Kod: MIT. **Model dosyaları bu repoda yok**, kendi lisanslarıyla ayrıca indirilir (bkz. `docs/KURULUM.md`):
openWakeWord "hey_jarvis" modeli **CC BY-NC-SA 4.0** (ticari kullanım yok), CAM++ (3D-Speaker) Apache-2.0.
