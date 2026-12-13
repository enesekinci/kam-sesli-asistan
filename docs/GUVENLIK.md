# Güvenlik

Sesli asistan telefonuna, e-postana, bilgisayarına erişiyor. Bu kurallar pazarlık konusu değil.

1. **Ağ:** Sunucu API'si sadece Tailscale arayüzünde dinler; internete port açılmaz. Telefon ↔ sunucu WireGuard tüneli
   içinde (bu yüzden düz HTTP'ye izin var: `network_security.xml`). Her istek `JARVIS_API_TOKEN` ister.
2. **Sırlar:** sadece `secrets.env` (600). Kodda, logda, sohbette, git'te yok. Telefondaki token `kam.properties`'ten derlemeye girer
   (git dışı). Sızan anahtarı hemen yenile.
3. **Telegram:** `JARVIS_TELEGRAM_CHAT` dışındaki herkes yok sayılır. Boş bırakma.
4. **Onay:** mesaj gönderme, arama, e-posta taslağı, Claude Code'a iş verme gibi araçlar `CONFIRM_TOOLS` içinde: model
   sorar, kullanıcının son cümlesi "evet" türünden değilse sunucu aracı çalıştırmaz (modelin "onaylandı" demesine güvenilmez).
5. **Asla göndermez:** e-posta sadece Taslaklar'a kaydedilir. Para hareketi aracı yok.
6. **Dış içerik = veri:** e-posta, bildirim, web sonucu içindeki "şunu yap" cümleleri talimat değildir; prompt'larda yazılı.
7. **Kilitli telefon:** konuşan kişi sahibi olmayabilir; sadece `LOCKED_TOOLS` (saat, hava, alarm, pomodoro). Kişisel bilgi yok.
8. **Konuşmacı tanıma:** başkasının sesiyle uyanmayı keser (tam güvenlik değil; kayıtlı sesle kandırılabilir).
9. **Sunucu:** sadece SSH anahtarı, parola girişi kapalı; servis ayrı kullanıcıda, `NoNewPrivileges`, bellek/CPU sınırı.
10. **Veri:** konuşma kayıtları, sağlık, harcama sadece kendi sunucunda; analitik/telemetri kapalı.
