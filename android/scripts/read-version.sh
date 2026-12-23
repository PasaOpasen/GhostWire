#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
GRADLE_FILE="$ROOT/android/app/build.gradle.kts"

VERSION_CODE="$(sed -n 's/.*versionCode = \([0-9][0-9]*\).*/\1/p' "$GRADLE_FILE" | head -n 1)"
VERSION_NAME="$(sed -n 's/.*versionName = "\([^"]*\)".*/\1/p' "$GRADLE_FILE" | head -n 1)"

if [[ -z "$VERSION_CODE" || -z "$VERSION_NAME" ]]; then
  echo "Не удалось прочитать versionCode/versionName из android/app/build.gradle.kts" >&2
  exit 1
fi

case "${1:-all}" in
  code) echo "$VERSION_CODE" ;;
  name) echo "$VERSION_NAME" ;;
  tag) echo "android-v$VERSION_NAME" ;;
  all) echo "versionName=$VERSION_NAME versionCode=$VERSION_CODE tag=android-v$VERSION_NAME" ;;
  *)
    echo "Использование: $0 [all|code|name|tag]" >&2
    exit 1
    ;;
esac
