"""Compréhension d'une voix comprimée : part des mots mal reconnus, sur de vraies phrases en français (FLEURS, CC BY 4.0)."""
import re, subprocess, sys, unicodedata, wave
from pathlib import Path
import numpy as np
from faster_whisper import WhisperModel

essai, dossier, qualite, sortie = sys.argv[1], Path(sys.argv[2]), sys.argv[3], Path(sys.argv[4])
sortie.mkdir(parents=True, exist_ok=True)
phrases, vues = [], set()
for ligne in (dossier / "test.tsv").read_text(encoding="utf-8").splitlines():
    c = ligne.split("\t")
    if c[0] not in vues and (dossier / "test" / c[1]).exists() and int(c[5]) < 16000 * 15:
        vues.add(c[0])
        phrases.append((c[1], c[3]))
phrases = phrases[::max(1, len(phrases) // 40)][:40]


def convertir(source, cible):
    """FLEURS est en nombres réels, l'application travaille en 16 bits."""
    o = source.read_bytes()
    i = o.index(b"data") + 8
    son = np.frombuffer(o[i:i + (len(o) - i) // 4 * 4], np.float32)
    assert np.isfinite(son).all() and 0.001 < np.abs(son).max() <= 4, source
    with wave.open(str(cible), "w") as w:
        w.setparams((1, 2, 16000, 0, "NONE", ""))
        w.writeframes((np.clip(son, -1, 1) * 32767).astype(np.int16).tobytes())


def mots(t):
    t = unicodedata.normalize("NFD", t.lower())
    return re.findall(r"[a-z0-9]+", "".join(x for x in t if not unicodedata.combining(x)))


def ouvrir(f):
    with wave.open(str(f)) as w:
        assert (w.getframerate(), w.getnchannels(), w.getsampwidth()) == (16000, 1, 2)
        return np.frombuffer(w.readframes(w.getnframes()), np.int16).astype(np.float32) / 32768


def ecart(a, b):
    d = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        p, d[0] = d[0], i
        for j, y in enumerate(b, 1):
            p, d[j] = d[j], min(d[j] + 1, d[j - 1] + 1, p + (x != y))
    return d[-1]


m = WhisperModel("small", device="cpu", compute_type="int8")
faux = total = octets = echantillons = 0
for i, (nom, texte) in enumerate(phrases):
    entree = sortie / f"{i:02d}-origine.wav"
    convertir(dossier / "test" / nom, entree)
    if qualite == "origine":
        son = entree
    else:
        son = sortie / f"{i:02d}-q{qualite}.wav"
        t, l = subprocess.run([essai, "convertir", entree, son, qualite], check=True, capture_output=True, text=True).stdout.split()
        octets += int(t)
        echantillons += int(l)
    lu = " ".join(s.text for s in m.transcribe(ouvrir(son), language="fr", beam_size=1)[0])
    a, b = mots(texte), mots(lu)
    faux += ecart(a, b)
    total += len(a)
if qualite == "6":
    print(subprocess.run([essai, "mesure", sortie / "00-origine.wav"], check=True, capture_output=True, text=True).stdout)
debit = f"{octets * 8 / echantillons * 16:.2f} kbit/s" if echantillons else "sans compression"
print(f"RESULTAT qualité {qualite} : {100 * faux / total:.1f} % de mots faux sur {total}, {debit}")
