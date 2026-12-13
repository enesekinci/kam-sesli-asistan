# Maliyet (Aralık 2026, yaklaşık)

| Kalem | Tutar |
|---|---|
| VPS (Hetzner 4 GB) | ~5 €/ay |
| Tailscale | ücretsiz |
| Ucuz mod (telefon STT/TTS + flash-lite) | günlük normal kullanımda ~0,05–0,10 $ |
| Canlı mod (Gemini Live) | ses girişi ~3 $/1M jeton, çıkışı ~12 $/1M → ~0,5 ¢/dk dinleme + ~1,8 ¢/dk konuşma |
| E-posta nöbetçisi | 10 dakikada bir, sadece yeni e-posta varsa tek çağrı: ihmal edilebilir |

Karşılaştırma (sesli gerçek zamanlı, Türkçe): OpenAI realtime 6–11 ¢/dk, xAI ~8 ¢/dk, Ultravox ~5 ¢/dk.

Sunucu her çağrının jetonunu `data/kullanim.jsonl`'a yazar, her akşam Telegram'a rapor atar (`kullanim_raporu` aracı).
Fiyatlar değişir: `data/fiyatlar.json` ile güncelle; gerçek fatura Google AI Studio → Usage & Billing.
