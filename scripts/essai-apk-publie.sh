#!/usr/bin/env bash
# Installe l'APK qui sera publié et le parcourt au doigt : démarrage, paramètres, mesure du téléphone.
# La mesure passe par la compression des photos et par le calcul du code, les deux parties qu'une optimisation pourrait casser.
set -uo pipefail
P=com.sewa.sms
adb uninstall $P.test > /dev/null
adb uninstall $P > /dev/null
adb install -g apk/SewaSMS.apk || exit 1
adb logcat -c
lire() { adb shell uiautomator dump /sdcard/vue.xml > /dev/null 2>&1; adb shell cat /sdcard/vue.xml; }
toucher() { # texte ou description
  for i in $(seq 15); do
    c=$(lire | python3 -c '
import re, sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    if f"=\"{sys.argv[1]}\"" in n:
        a, b, c, d = map(int, re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n).groups())
        print((a + c) // 2, (b + d) // 2)
        break' "$1")
    [ -n "$c" ] && { adb shell input tap $c; echo "Touché : $1"; return 0; }
    sleep 2
    # Peut-être plus bas.
    [ $((i % 4)) = 0 ] && adb shell input swipe 500 1600 500 900 300
  done
  echo "Introuvable : $1"; lire | grep -o 'text="[^"]*"' | sort -u; adb logcat -d -b crash | tail -40; return 1
}
adb shell am start -W -n $P/sewachat.app.MainActivity
toucher "Paramètres" && toucher "Mesurer les performances" && toucher "Mesurer ce téléphone" && toucher "Mesurer à nouveau" || exit 1
sleep 1
mkdir -p rapports
adb exec-out screencap -p > rapports/apk-publie.png
if adb logcat -d -b crash | grep -q "$P"; then adb logcat -d -b crash; exit 1; fi
# Application fermée, un autre téléphone se présente par SMS : SewaSMS se réveille et se relie seul.
adb shell input keyevent KEYCODE_HOME
sleep 5
adb shell am kill $P
sleep 2
avant=$(adb shell pidof $P)
echo "Application : [$avant] (vide = arrêtée)"
[ -z "$avant" ] || exit 1
adb emu sms send +237699000001 "Sw2:RgAAAAB7z5RjZcGAzv4y0QFxdvQ69KnZXII4WDSQNXZAhsx7aQAAAAA"
for _ in $(seq 20); do [ -n "$(adb shell pidof $P)" ] && break; sleep 2; done
[ -n "$(adb shell pidof $P)" ] || { echo "SewaSMS ne s'est pas réveillé"; adb logcat -d -b main,radio,crash | grep -iE "sewachat|InboundSms" | tail -40; exit 1; }
sleep 5
adb shell am start -W -n $P/sewachat.app.MainActivity
for _ in 1 2 3; do lire | grep -q 'text="Nouveau message"' && break; adb shell input keyevent KEYCODE_BACK; sleep 2; adb shell am start -W -n $P/sewachat.app.MainActivity; done
toucher "Nouveau message" || exit 1
for _ in $(seq 10); do
  if lire | grep -q 'text="Sur SewaSMS"'; then
    adb exec-out screencap -p > rapports/apk-publie-contact.png
    toucher "+237 6 99 00 00 01" || exit 1
    relie=1
    break
  fi
  sleep 2
done
if [ -n "${relie:-}" ]; then
  echo "Contact relié"
  sms() { adb shell content query --uri content://sms --projection address:type:body; }
  voir() { for _ in $(seq 15); do lire | grep -q "$1" && { echo "Affiché : $1"; return 0; }; sleep 2; done; echo "Pas affiché : $1"; lire | grep -o 'text="[^"]*"' | sort -u; return 1; }
  accueil() { for _ in 1 2 3 4; do lire | grep -q 'content-desc="Paramètres"' && return 0; adb shell input keyevent KEYCODE_BACK; sleep 2; adb shell am start -W -n $P/sewachat.app.MainActivity > /dev/null; done; }
  # Un SMS reçu alors qu'une autre application est celle du téléphone : il s'affiche déjà ici.
  adb emu sms send +237677000005 "Avant le choix"
  accueil
  voir "Avant le choix" || exit 1
  # Un SMS que SewaSMS n'a jamais vu, comme ceux d'avant son installation.
  adb shell am force-stop $P
  adb emu sms send +237677000006 "Ancien SMS"
  sleep 8
  adb shell am start -W -n $P/sewachat.app.MainActivity > /dev/null
  accueil
  lire | grep -q "Ancien SMS" && { echo "SMS déjà connu : l'essai de reprise ne prouve rien"; exit 1; }
  adb exec-out screencap -p > rapports/apk-publie-proposition.png
  toucher "Choisir SewaSMS" || exit 1
  sleep 3
  adb exec-out screencap -p > rapports/apk-publie-choix.png
  toucher "SewaSMS" && toucher "Set as default" || exit 1
  sleep 3
  adb shell cmd role get-role-holders android.app.role.SMS
  voir "Ancien SMS" || exit 1
  [ "$(lire | grep -o 'text="Avant le choix"' | wc -l)" = 1 ] || { echo "SMS en double"; exit 1; }
  adb exec-out screencap -p > rapports/apk-publie-defaut.png
  # Application arrêtée : le SMS doit la réveiller, être notifié une fois et entrer une fois dans le registre du téléphone.
  adb shell input keyevent KEYCODE_HOME
  sleep 5
  adb shell am kill $P
  adb emu sms send +237677000007 "Pendant le sommeil"
  for _ in $(seq 15); do sms | grep -q "Pendant le sommeil" && break; sleep 2; done
  sleep 3
  sms
  [ "$(sms | grep -c "Pendant le sommeil")" = 1 ] || { echo "Registre du téléphone incorrect"; exit 1; }
  adb shell dumpsys notification --noredact | grep -q "Nouveau message" || { echo "Pas de notification"; exit 1; }
  adb shell am start -W -n $P/sewachat.app.MainActivity > /dev/null
  accueil
  voir "Pendant le sommeil" || exit 1
  [ "$(lire | grep -o 'text="Pendant le sommeil"' | wc -l)" = 1 ] || { echo "SMS en double"; exit 1; }
  # Une réponse entre aussi dans le registre.
  adb shell am start -W -a android.intent.action.SENDTO -d "smsto:8787?body=SOLDE" -n $P/sewachat.app.MainActivity > /dev/null
  toucher "Envoyer" || exit 1
  for _ in $(seq 15); do sms | grep -q "type=2, body=SOLDE" && break; sleep 2; done
  sms | grep -q "type=2, body=SOLDE" || { echo "SMS envoyé absent du registre"; sms; exit 1; }
  if adb logcat -d -b crash | grep -q "$P"; then adb logcat -d -b crash; exit 1; fi
  echo "L'APK publié fonctionne"
  exit 0
fi
echo "Contact non relié"; lire | grep -o 'text="[^"]*"' | sort -u
adb logcat -d -b main,radio,crash | grep -iE "sewachat|InboundSms" | tail -40
exit 1
