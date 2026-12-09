#!/usr/bin/env bash
# Скачивает официальную Android-библиотеку движка 1.0.12 (arm64)
# в libs/ghostwire/android/arm64-v8a/libghostwire.so.

set -euo pipefail

version=1.0.12
asset="ghostwire-${version}-android-aarch64.tar.gz"
url="https://github.com/momentics/GhostWire.dist/releases/download/${version}/${asset}"
expected="18e784bf294988ccf3184a08d299b055ebf8e321b7f233a3672378ae70f70b39"

root=$(cd "$(dirname "$0")/.." && pwd)
dest="$root/libs/ghostwire/android/arm64-v8a"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

curl -fL --retry 3 -o "$work/$asset" "$url"
echo "$expected  $work/$asset" | sha256sum --check
tar -xzf "$work/$asset" -C "$work"
mkdir -p "$dest"
cp "$work/ghostwire-android-aarch64/libghostwire.so" "$dest/libghostwire.so"
echo "fetch-engine.sh: $dest/libghostwire.so"
