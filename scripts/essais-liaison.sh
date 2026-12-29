#!/usr/bin/env bash
# Démarre deux téléphones virtuels et fait échanger des SMS à SewaChat.
# Les émulateurs ne se transmettent pas leurs SMS : le script prend chaque SMS confié
# au modem du premier et le remet au modem du second.
set -uo pipefail
# Android 11 : l'émulateur des versions récentes ignore les SMS remis sous forme encodée.
image="system-images;android-30;google_apis;x86_64"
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
A=+237699000001
B=+237677000002
relayer() { # port de départ, port d'arrivée
  adb -s "emulator-$1" logcat -v raw -T 1 -s Relais:I | while read -r pdu; do
    [[ "$pdu" =~ ^[0-9A-F]+$ ]] || continue
    echo "$1 -> $2 : ${#pdu} $(adb -s "emulator-$2" emu sms pdu "$pdu" < /dev/null | tr -d '\r\n')" >> rapports/relais.txt
  done
}
relayer 5554 5556 & relais1=$!
relayer 5556 5554 & relais2=$!
essai() { # port, mon numéro, autre numéro, essai
  timeout 1500 adb -s "emulator-$1" shell am instrument -w -e moi "$2" -e autre "$3" -e class "sewachat.app.LiaisonTest#$4" $P.test/androidx.test.runner.AndroidJUnitRunner < /dev/null
}
essai 5556 $B $A lecteur > rapports/lecteur.txt 2>&1 & l=$!
sleep 10
essai 5554 $A $B ecrivain > rapports/ecrivain.txt 2>&1
wait $l
# L'application du second téléphone est ouverte, quittée, puis arrêtée par le système.
adb -s emulator-5556 shell am start -W -n $P/sewachat.app.MainActivity > /dev/null
sleep 3
adb -s emulator-5556 shell input keyevent KEYCODE_HOME
sleep 5
adb -s emulator-5556 shell am kill $P
sleep 2
endormi=$(adb -s emulator-5556 shell pidof $P)
echo "Application du second téléphone : [$endormi] (vide = arrêtée)"
essai 5554 $A $B ecrireAuTelephoneEndormi > rapports/ecrire.txt 2>&1
sleep 15
essai 5556 $B $A recuPendantLeSommeil > rapports/sommeil.txt 2>&1
kill $relais1 $relais2 2> /dev/null
code=0
[ -z "$endormi" ] || { echo "L'application n'était pas arrêtée"; code=1; }
for f in ecrivain lecteur ecrire sommeil; do
  echo "=== $f"; cat "rapports/$f.txt"
  grep -q "^OK (1 test)" "rapports/$f.txt" || code=1
done
echo "=== relais"; sort rapports/relais.txt | uniq -c | head -40
for port in 5554 5556; do
  adb -s "emulator-$port" logcat -d -b main,system,crash,radio > "rapports/journal-$port.txt"
  echo "=== $port"; grep -E " (Liaison|SewaChat) *:" "rapports/journal-$port.txt" | cut -c1-300 | tail -60
done
codes=$(grep -h "Liaison *: CODE \[" rapports/journal-*.txt | sed "s/.*CODE//" | sort -u | wc -l)
[ "$codes" = 1 ] || { echo "Les codes de vérification diffèrent ou manquent ($codes)"; code=1; }
adb -s emulator-5554 emu kill; adb -s emulator-5556 emu kill
exit $code
