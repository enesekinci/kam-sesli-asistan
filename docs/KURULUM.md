# Elle kurulum

Yapay zekâ ile kurmak daha kolay: [`../AI_KURULUM.md`](../AI_KURULUM.md). Bu dosya aynı adımların elle yapılış notlarıdır.

## Gerekenler

- Android 10+ telefon, Linux VPS (2–4 GB RAM), Google Gemini API anahtarı, Tailscale hesabı (ücretsiz).
- İsteğe bağlı: Telegram botu (@BotFather), Mac (Claude Code köprüsü), akıllı saat (Health Connect), Google Takvim, IMAP e-posta.

## Modeller (repoda yok, lisansları ayrı)

`android/app/src/main/assets/` içine:

| Dosya | Kaynak | Lisans |
|---|---|---|
| `melspectrogram.onnx`, `embedding_model.onnx`, `hey_jarvis_v0.1.onnx` | [openWakeWord sürümleri](https://github.com/dscripka/openWakeWord/releases) (v0.5.1 "models") | Apache-2.0 / modeller CC BY-NC-SA 4.0 |
| `campplus.onnx` | [sherpa-onnx konuşmacı modelleri](https://github.com/k2-fsa/sherpa-onnx/releases/tag/speaker-recongition-models): `3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx` → adını değiştir | Apache-2.0 |

`SpeakerId.kt` fbank özelliklerini sherpa-onnx/kaldi ile birebir üretir; farklı bir CAM++ dosyası kullanırsan benzerliği
kendi sesinle tekrar doğrula (aynı ses iki kayıtta > 0.6 olmalı).

## Sunucu

```bash
sudo adduser --disabled-password jarvis
sudo -u jarvis mkdir -p ~jarvis/.openjarvis/{server,extensions,data,logs,connectors}
# dosyalari kopyala (server/*.py -> server/, server/extensions/*.py -> extensions/)
sudo -u jarvis python3 -m venv ~jarvis/.openjarvis/.venv
sudo -u jarvis ~jarvis/.openjarvis/.venv/bin/pip install -r server/requirements.txt
sudo -u jarvis cp .env.example ~jarvis/.openjarvis/secrets.env && sudo chmod 600 ~jarvis/.openjarvis/secrets.env
sudo cp deploy/jarvis.service /etc/systemd/system/ && sudo systemctl enable --now jarvis
```

## Telefon

```bash
cp android/kam.properties.example android/kam.properties   # KAM_URL, KAM_TOKEN
cd android && ./gradlew installRelease
```

Sonra uygulamadaki düğmelerle izinleri ver ve sesini tanıt. Sonraki sürümler için `mac/kam-apk-yayinla.sh`:
APK'yı sunucuya koyar, telefon kendisi günceller.

## Mac köprüsü (isteğe bağlı)

- `mac/kam-mac-bridge.py`: launchd ile sürekli çalışır, 127.0.0.1:8710. Sunucuya ters tünel:
  `ssh -N -R 8710:127.0.0.1:8710 jarvis@SUNUCU` (launchd ile, `KeepAlive`).
- `mac/cc-notify.py`: Claude Code `Stop`/`Notification` hook'u; iş bitince telefona sesli + Telegram haber verir.
- Ortam: `JARVIS_SERVER_SSH=jarvis@SUNUCU_IP`, `JARVIS_SERVER_KEY=~/.ssh/kam_sunucu`, `MAC_BRIDGE_TOKEN`, `JARVIS_TELEGRAM_CHAT`.
