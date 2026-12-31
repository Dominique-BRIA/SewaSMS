#!/usr/bin/env bash
# Récupère Opus et ses modèles de voix, et vérifie son empreinte.
# Ne pas changer de version : les messages vocaux d'une autre version seraient illisibles.
set -euo pipefail
version=1.6.1
empreinte=6ffcb593207be92584df15b32466ed64bbec99109f007c82205f0194572411a1
cible="$(cd "$(dirname "$0")/.." && pwd)/codec/src/main/cpp/voix/opus"
[ -f "$cible/dnn/fargan.c" ] && exit 0
archive="$(mktemp)"
curl -fsSL --retry 5 -o "$archive" "https://downloads.xiph.org/releases/opus/opus-$version.tar.gz"
echo "$empreinte  $archive" | sha256sum -c -
mkdir -p "$cible"
tar xzf "$archive" -C "$cible" --strip-components=1
rm "$archive"
