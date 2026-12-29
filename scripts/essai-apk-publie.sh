#!/usr/bin/env bash
# Installe l'APK qui sera publié et le parcourt au doigt : démarrage, paramètres, mesure du téléphone.
# La mesure passe par la compression des photos et par le calcul du code, les deux parties qu'une optimisation pourrait casser.
set -uo pipefail
P=com.dominiquebria.sewachat
adb uninstall $P.test > /dev/null
adb uninstall $P > /dev/null
adb install -g apk/SewaChat.apk || exit 1
adb logcat -c
lire() { adb shell uiautomator dump /sdcard/vue.xml > /dev/null 2>&1; adb shell cat /sdcard/vue.xml; }
toucher() { # texte ou description
  for _ in $(seq 15); do
    c=$(lire | python3 -c '
import re, sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    if f"=\"{sys.argv[1]}\"" in n:
        a, b, c, d = map(int, re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n).groups())
        print((a + c) // 2, (b + d) // 2)
        break' "$1")
    [ -n "$c" ] && { adb shell input tap $c; echo "Touché : $1"; return 0; }
    sleep 2
  done
  echo "Introuvable : $1"; lire | grep -o 'text="[^"]*"' | sort -u; adb logcat -d -b crash | tail -40; return 1
}
adb shell am start -W -n $P/sewachat.app.MainActivity
toucher "Paramètres" && toucher "Mesurer les performances" && toucher "Mesurer ce téléphone" && toucher "Mesurer à nouveau" || exit 1
sleep 1
mkdir -p rapports
adb exec-out screencap -p > rapports/apk-publie.png
if adb logcat -d -b crash | grep -q "$P"; then adb logcat -d -b crash; exit 1; fi
# Application fermée, un autre téléphone se présente par SMS : SewaChat se réveille et se relie seul.
adb shell input keyevent KEYCODE_HOME
sleep 5
adb shell am kill $P
sleep 2
avant=$(adb shell pidof $P)
echo "Application : [$avant] (vide = arrêtée)"
[ -z "$avant" ] || exit 1
adb emu sms send +237699000001 "Sw2:RgAAAAB7z5RjZcGAzv4y0QFxdvQ69KnZXII4WDSQNXZAhsx7aQAAAAA"
for _ in $(seq 20); do [ -n "$(adb shell pidof $P)" ] && break; sleep 2; done
[ -n "$(adb shell pidof $P)" ] || { echo "SewaChat ne s'est pas réveillé"; adb logcat -d -b main,radio,crash | grep -iE "sewachat|InboundSms" | tail -40; exit 1; }
sleep 5
adb shell am start -W -n $P/sewachat.app.MainActivity
for _ in 1 2 3; do lire | grep -q 'text="Nouveau message"' && break; adb shell input keyevent KEYCODE_BACK; sleep 2; adb shell am start -W -n $P/sewachat.app.MainActivity; done
toucher "Nouveau message" || exit 1
for _ in $(seq 10); do
  if lire | grep -q 'text="Sur SewaChat"'; then
    adb exec-out screencap -p > rapports/apk-publie-contact.png
    toucher "+237 6 99 00 00 01" || exit 1
    echo "L'APK publié fonctionne"
    exit 0
  fi
  sleep 2
done
echo "Contact non relié"; lire | grep -o 'text="[^"]*"' | sort -u
adb logcat -d -b main,radio,crash | grep -iE "sewachat|InboundSms" | tail -40
exit 1
