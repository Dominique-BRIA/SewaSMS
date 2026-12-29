#!/usr/bin/env bash
# Récupère la bibliothèque libaom (codec AV1) et vérifie son empreinte.
set -euo pipefail
version=3.12.1
empreinte=9e9775180dec7dfd61a79e00bda3809d43891aee6b2e331ff7f26986207ea22e
cible="$(cd "$(dirname "$0")/.." && pwd)/codec/src/main/cpp/aom"
[ -f "$cible/CMakeLists.txt" ] && exit 0
archive="$(mktemp)"
curl -fsSL --retry 5 -o "$archive" "https://storage.googleapis.com/aom-releases/libaom-$version.tar.gz"
echo "$empreinte  $archive" | sha256sum -c -
mkdir -p "$cible"
tar xzf "$archive" -C "$cible" --strip-components=1
rm "$archive"
