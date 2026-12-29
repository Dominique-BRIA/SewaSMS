#!/usr/bin/env bash
# Installe les essais sur l'émulateur branché, les lance et rapporte les captures d'écran.
set -uo pipefail
code=0
lancer() { # paquet, lanceur
  adb shell am instrument -w "$1/androidx.test.runner.AndroidJUnitRunner" | tee sortie.txt
  grep -q "^OK (" sortie.txt || code=1
}
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
# Un blocage du lanceur du téléphone virtuel ne doit pas masquer SewaChat. Ses propres plantages restent lus dans le journal.
adb shell settings put global hide_error_dialogs 1
adb install -r apk/codec-androidTest.apk
adb install -r apk/app-debug.apk
adb install -r apk/app-androidTest.apk
lancer sewachat.codec.test
adb logcat -d -s CodecTest | tail -20
lancer com.dominiquebria.sewachat.test
mkdir -p rapports
adb pull /sdcard/Android/data/com.dominiquebria.sewachat/files/ecrans rapports/ || true
adb logcat -d > rapports/journal.txt
bash scripts/essai-apk-publie.sh || code=1
exit $code
