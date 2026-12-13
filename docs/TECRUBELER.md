# Tecrübeler — yaşanan sorunlar ve çözümleri

Her madde gerçek kullanımda çıktı. Aynılarını yaşarsan önce buraya bak.

## Uyanma sözü ("Hey Jarvis")

- **Kendi uyanma sözünü eğitmek uğraştırıcı ve hazır model kadar iyi olmuyor.** openWakeWord'ün hazır modelleri: `hey_jarvis`,
  `alexa`, `hey_mycroft`, `hey_rhasspy`. Biz `hey_jarvis`'te kaldık; asistanın *adı* farklı (KAM) olabilir, uyanma sözü ayrı.
- **Kısa sözler (tek hece: "Fox", "Kam") kötü uyanma sözüdür:** TV'de ve sohbette çok geçer, gürültüde kaçar. 3–4 hece, sert ünsüz.
- Eşik 0.35 iyi gitti. Logda 10 dakikada bir "en yüksek skor" yazdır; kaçırılan uyanmaları bununla ayarla.
- **Konuşmacı tanıma (CAM++)** yabancı seslerle uyanmayı keser ama eşik çok yüksekse (0.45) sahibini de reddeder. 0.40 iyi.
  Kayıt sırasında 3–5 farklı cümle, normal ses tonu.

## Söz kesme (barge-in): "Sus", "Kapat"

- Asistan konuşurken mikrofon kendi sesini de duyar. **Telefonun yankı gidericisi (AEC) sadece "görüşme" ses yolunda çalışır:**
  `MODE_IN_COMMUNICATION` + `USAGE_VOICE_COMMUNICATION` ile çal, `VOICE_COMMUNICATION` kaynağından kaydet. Medya yolunda AEC yok.
- Sadece enerjiye bakmak işe yaramadı (yankı 3400–7800, kullanıcı 8000–9000 RMS: ayrılmıyor). Konuşmacı tanıma ile
  "bu ses sahibin mi" kontrolü karışık seste 0.23'ü geçmedi. Sonuç: görüşme ses yolu + kısa söz listesi.
- **"Sus" tek hece; ses tanıma onu "söz", "Çok hoş" diye yazıyor. "Kapat" çok daha iyi tanınıyor.** Yanlış yazımları da
  (vafat, rafat, kapak) listeye ekle. "Tamam" ekleme: onay cümlelerinde geçiyor.
- Canlı modda kesmeyi modele bırakma: model "bölündüm" deyip baştan başlıyor. **Telefon tarafında** dinleme metni bir kesme
  sözüyse çalan sesi hemen kes, modelin sonraki sesini yut ve oturumu kapat.
- "Kapat"tan sonra 10 dakika otomatik duyuru söyleme; yoksa sıradaki duyuru hemen başlıyor ve kullanıcı çıldırıyor.
- Aynı bildirim (Claude Code hook'u) iki kez gelebiliyor: sunucuda 30 dk içinde aynı metni yut.

## Mikrofon ve ses

- **Canlı mod hiç duymuyorsa: başka bir uygulama mikrofonu tutuyor olabilir (WhatsApp çok yapıyor).** `dumpsys audio` ile
  kaydedenleri gör; `AudioManager.activeRecordingConfigurations` ile uygulamada tespit edip kullanıcıya söylet.
- Mikrofonu bırakıp hemen tanıyıcıyı açınca "hata 11" alınabiliyor: önce kaydı durdur + thread'i bekle, sonra dinlemeye geç.
- Uygulama güncellemesi aktif konuşmayı öldürür: kurmadan önce telefon boşta mı bak (`mMode=0`), 1 dk boşta kalmasını bekle.

## Yanlış duyma ve uydurma

- Ses tanıma tuhaf yazar ("koyun bakımını" → "kolunda filmini") ve model buna göre **film anlatmaya başlar**. Çözüm:
  STT'ye alan kelimeleri ver (biasing), prompt'a "anlamsızsa alternatiflere bak, emin değilsen teyit et, asla bilgi uydurma" kuralı.
- Model yapmadığı işi "yaptım" diyor ("notunuzu aldım"). Kural: araç sonucu olmadan "kaydettim/gönderdim" deme; "not al" →
  hemen kayıt aracını çağır. Bir araç hata verirse yedeğe yaz (Notion → yerel defter), kullanıcıya "nereye yazayım" diye sorma.
- Araç sonucunun sonuna eklenen ikincil satır ("Bekleyen taslak yok") modeli yanıltıp "mail yok" dedirtti. Sonucun ilk satırı
  net olsun: "SONUÇ: Kutuda 7 OKUNMAMIŞ e-posta VAR".
- Arka plandaki TV/radyo konuşması kullanıcı sözü sanılıyor. Prompt kuralı yardım ediyor ama tam çözüm değil.

## Kilitli telefon

- Kilitliyken konuşan kullanıcı olmayabilir: kişisel bilgi verme, sadece güvenli araçlar (saat, hava, alarm, pomodoro).
- Ama her anlamsız söze "kilidi açın" deme; sadece net bir istek kilit gerektiriyorsa iste.

## Ağ

- Telefon ağ değiştirince (Wi-Fi → mobil) Tailscale düşebiliyor; KAM sessizce susar. **"Her zaman açık VPN"** ayarı şart.
  Uygulamada "Sunucuya ulaşılamıyor (Tailscale açık mı?)" mesajı göster.

## Model seçimi ve maliyet

- Ucuz mod için en hızlı metin modeli (flash-lite) yeterli; kurallar iyi yazılınca uydurmayı bırakıyor. Daha büyük modeller 2–10× yavaş.
- Canlı mod (Gemini Live) en ucuz doğal sesli seçenek (~1–2 ¢/dk). OpenAI realtime/xAI/Ultravox 5–11 ¢/dk.
- Kullanımı kaydet (`kullanim.jsonl`) ve her akşam rapor et; sürprizi önler.

## E-posta

- İlk bağlanışta binlerce eski okunmamış olabilir: ilk çalışmada hepsini "görüldü" say, sadece yenileri değerlendir.
- `BODY.PEEK[]` ile oku, yoksa e-postalar okundu olur.
- Gmail için uygulama şifresi (2FA gerekir); cPanel için normal IMAP. Şifreyi kullanıcı sohbete yapıştırırsa kullanma, yeniletmek gerekir.
- Önemli/normal/reklam sınıflandırması tek model çağrısında, harcama çıkarımıyla birlikte yapılır (ucuz).

## Kullanıcı deneyimi

- Proaktif uyarılar çok olunca bıktırıyor: tür bazında kapatma ("Claude bildirimlerini kapat"), ertesi sabah "açalım mı?" diye sor.
- Sesli uyarı başlamadan iki bip: kullanıcı ne olduğunu anlıyor.
- Duyurular 15 dakikadan eskiyse söyleme; gece 00–08 sadece hatırlatıcılar.
