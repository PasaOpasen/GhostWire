#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
GRADLE_FILE="$ROOT/android/app/build.gradle.kts"
NEW_NAME="${1:-}"
NEW_CODE="${2:-}"

if [[ -z "$NEW_NAME" ]]; then
  echo "Укажите новую версию: make bump VERSION=1.0.20" >&2
  exit 1
fi

if [[ ! "$NEW_NAME" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  echo "Версия должна быть в виде 1.0.20" >&2
  exit 1
fi

CURRENT_CODE="$("$ROOT/android/scripts/read-version.sh" code)"
CURRENT_NAME="$("$ROOT/android/scripts/read-version.sh" name)"

if [[ -z "$NEW_CODE" ]]; then
  NEW_CODE="$((CURRENT_CODE + 1))"
fi

if [[ ! "$NEW_CODE" =~ ^[0-9]+$ ]]; then
  echo "versionCode должен быть целым числом" >&2
  exit 1
fi

if (( NEW_CODE <= CURRENT_CODE )); then
  echo "Новый versionCode ($NEW_CODE) должен быть больше текущего ($CURRENT_CODE)." >&2
  exit 1
fi

sed -i "s/versionCode = ${CURRENT_CODE}/versionCode = ${NEW_CODE}/" "$GRADLE_FILE"
sed -i "s/versionName = \"${CURRENT_NAME}\"/versionName = \"${NEW_NAME}\"/" "$GRADLE_FILE"

echo "Версия обновлена: $CURRENT_NAME ($CURRENT_CODE) -> $NEW_NAME ($NEW_CODE)"
echo "Дальше: make release"
echo "Локальный git-тег без публикации: make tag"
