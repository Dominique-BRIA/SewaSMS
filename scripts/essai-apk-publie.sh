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
# Application fermée, une invitation arrive par SMS : elle doit être annoncée.
adb shell input keyevent KEYCODE_HOME
sleep 5
adb shell am kill $P
sleep 2
echo "Application : [$(adb shell pidof $P)] (vide = arrêtée)"
adb emu sms send +237699000001 "Sw2:RgAAAAB7z5RjZcGAzv4y0QFxdvQ69KnZXII4WDSQNXZAhsx7aQAAAAA"
for _ in $(seq 20); do
  if adb shell dumpsys notification --noredact | grep -q "Vous invite sur SewaChat"; then
    adb shell cmd statusbar expand-notifications
    sleep 2
    adb exec-out screencap -p > rapports/apk-publie-invitation.png
    echo "Invitation annoncée, application fermée"
    echo "L'APK publié fonctionne"
    exit 0
  fi
  sleep 2
done
echo "Invitation non annoncée"
adb logcat -d -b main,radio,crash | grep -iE "sewachat|InboundSms" | tail -40
exit 1
