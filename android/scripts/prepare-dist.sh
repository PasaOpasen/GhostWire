#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
APK="$ROOT/android/app/build/outputs/apk/release/GhostWire.apk"
DIST="$ROOT/dist"
VERSION_NAME="$("$ROOT/android/scripts/read-version.sh" name)"
ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
APKSIGNER="$(ls -1 "$ANDROID_HOME"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -n 1 || true)"

if [[ ! -f "$APK" ]]; then
  echo "Нет файла $APK. Сначала выполните make release." >&2
  exit 1
fi

if [[ -z "$APKSIGNER" ]]; then
  echo "Не найден apksigner в $ANDROID_HOME/build-tools" >&2
  exit 1
fi

"$APKSIGNER" verify --verbose "$APK" >/dev/null

mkdir -p "$DIST"
cp -f "$APK" "$DIST/GhostWire.apk"
(
  cd "$DIST"
  sha256sum GhostWire.apk > GhostWire.apk.sha256
)

CHANGELOG="$ROOT/CHANGELOG.md"
if [[ ! -f "$CHANGELOG" ]]; then
  echo "Нет файла $CHANGELOG." >&2
  exit 1
fi

{
  echo "GhostWire ${VERSION_NAME}"
  echo
  echo "Локальный SOCKS для Telegram на Android."
  echo
  echo "Файл: GhostWire.apk"
  echo "Контрольная сумма: см. GhostWire.apk.sha256"
  echo
  echo "Установка:"
  echo "1. Скачайте GhostWire.apk."
  echo "2. Разрешите установку неизвестных приложений для программы, которой открываете файл."
  echo "3. Откройте APK и установите его."
  echo
  echo "Обновление ставится поверх уже установленного приложения, если APK подписан тем же ключом."
  echo "Телефон должен быть arm64."
  echo
  cat "$CHANGELOG"
} > "$DIST/RELEASE_NOTES.txt"

echo "Готово к выкладке, файлы лежат локально:"
echo "  $DIST/GhostWire.apk"
echo "  $DIST/GhostWire.apk.sha256"
echo "  $DIST/RELEASE_NOTES.txt"
echo
sha256sum "$DIST/GhostWire.apk"
