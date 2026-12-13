#!/bin/zsh
# KAM telefon uygulamasini derle ve sunucuya yayinla; telefon 6 saat icinde (ya da "Guncelleme var mi?" ile hemen) gorur.
set -e
cd ~/.openjarvis/android
./gradlew -q assembleRelease
APK=app/build/outputs/apk/release/app-release.apk
BADGE=$(/opt/homebrew/share/android-commandlinetools/build-tools/36.0.0/aapt dump badging $APK | head -1)
CODE=$(echo $BADGE | sed -E "s/.*versionCode='([0-9]+)'.*/\1/")
NAME=$(echo $BADGE | sed -E "s/.*versionName='([^']+)'.*/\1/")
echo "{\"versionCode\": $CODE, \"versionName\": \"$NAME\"}" > /tmp/kam-version.json
S="${JARVIS_SERVER_SSH:?JARVIS_SERVER_SSH=jarvis@SUNUCU_IP ayarlayin}"
K="${JARVIS_SERVER_KEY:-$HOME/.ssh/kam_sunucu}"
scp -q -i $K $APK $S:.openjarvis/data/kam.apk.yeni
scp -q -i $K /tmp/kam-version.json $S:.openjarvis/data/kam-version.json.yeni
# once apk, sonra surum dosyasi: telefon yarim dosya indirmesin
ssh -i $K -o BatchMode=yes $S 'cd .openjarvis/data && mv kam.apk.yeni kam.apk && mv kam-version.json.yeni kam-version.json'
echo "yayinlandi: $NAME ($CODE)"
# Telefon ayni Wi-Fi'da ve kablosuz hata ayiklama aciksa: dogrudan kur (Play Protect engeline takilmaz)
A=/opt/homebrew/share/android-commandlinetools/platform-tools/adb
P=$($A devices | awk 'NR>1 && $2=="device"{print $1; exit}')
[ -z "$P" ] && P=$($A mdns services 2>/dev/null | awk '/_adb-tls-connect/{print $3}' | head -1)
if [ -n "$P" ] && $A connect $P >/dev/null 2>&1 && $A -s $P install -r $APK 2>&1 | grep -q Success; then
  echo "telefona kuruldu ($P)"
else
  echo "telefon bulunamadi: kablosuz hata ayiklamayi ac, sonra tekrar calistir"
fi
