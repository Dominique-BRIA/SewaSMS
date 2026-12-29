#!/usr/bin/env bash
# Démarre deux téléphones virtuels et fait échanger de vrais SMS à SewaChat.
set -uo pipefail
image="system-images;android-34;google_apis;x86_64"
sdk="$ANDROID_HOME/cmdline-tools/latest/bin"
yes | "$sdk/sdkmanager" "$image" emulator platform-tools > /dev/null
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
mkdir -p rapports
# Un seul dossier de téléphones virtuels, pour l'outil qui les crée et pour l'émulateur.
export ANDROID_AVD_HOME="$HOME/.android/avd"
mkdir -p "$ANDROID_AVD_HOME"
adb start-server
for port in 5554 5556; do
  echo no | "$sdk/avdmanager" create avd -f -n "tel$port" -k "$image" -d pixel_6 > /dev/null || exit 1
  emulator -avd "tel$port" -port $port -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -memory 2560 -cores 2 > "rapports/emulateur-$port.txt" 2>&1 &
done
preparer() {
  local a="adb -s emulator-$1"
  timeout 180 $a wait-for-device || { echo "Le téléphone $1 ne démarre pas"; cat "rapports/emulateur-$1.txt"; return 1; }
  for _ in $(seq 150); do [ "$($a shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 2; done
  for _ in $(seq 60); do $a shell service check isms 2>/dev/null | grep -q ": found" && break; sleep 2; done
  for f in app-debug app-androidTest; do for _ in 1 2 3; do $a install -r -g "apk/$f.apk" && break; sleep 5; done; done
}
preparer 5554 & p=$!
preparer 5556; q=$?
wait $p && [ $q = 0 ] || exit 1
sleep 15
P=com.dominiquebria.sewachat
essai() { # port, autre numéro, essai
  timeout 1500 adb -s "emulator-$1" shell am instrument -w -e autre "$2" -e class "sewachat.app.LiaisonTest#$3" $P.test/androidx.test.runner.AndroidJUnitRunner
}
A=+15555215554
B=+15555215556
essai 5556 $A invite > rapports/invite.txt 2>&1 & i=$!
essai 5554 $B inviteur > rapports/inviteur.txt 2>&1
wait $i
# L'application du second téléphone est ouverte, quittée, puis arrêtée par le système.
adb -s emulator-5556 shell am start -W -n $P/sewachat.app.MainActivity > /dev/null
sleep 3
adb -s emulator-5556 shell input keyevent KEYCODE_HOME
sleep 5
adb -s emulator-5556 shell am kill $P
sleep 2
echo "Application du second téléphone : [$(adb -s emulator-5556 shell pidof $P)] (vide = arrêtée)"
essai 5554 $B autreEndormi > rapports/endormi.txt 2>&1
code=0
for f in inviteur invite endormi; do
  echo "=== $f"; cat "rapports/$f.txt"
  grep -q "^OK (1 test)" "rapports/$f.txt" || code=1
done
for port in 5554 5556; do
  adb -s "emulator-$port" logcat -d > "rapports/journal-$port.txt"
  echo "=== $port"; grep -E " (Liaison|SewaChat) *:" "rapports/journal-$port.txt" | cut -c1-300 | tail -60
done
codes=$(grep -h "Liaison.*CODE" rapports/journal-*.txt | sed 's/.*CODE//' | sort -u | wc -l)
[ "$codes" = 1 ] || { echo "Les codes de vérification diffèrent ou manquent ($codes)"; code=1; }
adb -s emulator-5554 emu kill; adb -s emulator-5556 emu kill
exit $code
