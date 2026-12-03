#!/bin/bash
# Установка на CT07: права на память + WRITE_SECURE_SETTINGS, вычеркнуть из «режима мыши», запустить.
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
PKG=io.github.keygallery
if [ -z "${ANDROID_SERIAL:-}" ]; then
    ANDROID_SERIAL=$(adb devices | awk 'NR>1 && $2=="device" && $1 !~ /^emulator-/ {print $1; exit}')
    export ANDROID_SERIAL
fi
# Скрипт скилла ставит APK, выдаёт WRITE_SECURE_SETTINGS, чистит mouse_support_list и запускает.
"$DIR/scripts/ct07-install.sh" "$DIR/build/app.apk" .GalleryActivity
# Права на память (targetSdk 23 — runtime-права), затем перезапуск, чтобы прочитать фото сразу.
adb shell pm grant $PKG android.permission.READ_EXTERNAL_STORAGE
adb shell pm grant $PKG android.permission.WRITE_EXTERNAL_STORAGE
adb shell am force-stop $PKG
adb shell am start -n $PKG/.GalleryActivity >/dev/null
echo "• права на память выданы, перезапущено"
