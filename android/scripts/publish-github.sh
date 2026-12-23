#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
CONFIRM="${1:-}"
VERSION_NAME="$("$ROOT/android/scripts/read-version.sh" name)"
TAG="$("$ROOT/android/scripts/read-version.sh" tag)"
DIST="$ROOT/dist"
APK="$DIST/GhostWire.apk"
SHA="$DIST/GhostWire.apk.sha256"
NOTES="$DIST/RELEASE_NOTES.txt"
AAPT="$(ls -1 "${ANDROID_HOME:-$HOME/Android/Sdk}"/build-tools/*/aapt 2>/dev/null | sort -V | tail -n 1 || true)"

fail() {
  echo "$1" >&2
  exit 1
}

if ! command -v gh >/dev/null 2>&1; then
  fail "GitHub CLI (gh) не установлен. На Fedora: sudo dnf install gh && gh auth login"
fi

gh auth status >/dev/null 2>&1 || fail "Нет входа в GitHub. Выполните: gh auth login"

REPO="$("$ROOT/android/scripts/github-repo.sh")"

if [[ -n "$(git -C "$ROOT" status --porcelain)" ]]; then
  fail "Есть незакоммиченные изменения. Сначала сохраните их в git."
fi

if [[ ! -f "$APK" || ! -f "$SHA" || ! -f "$NOTES" ]]; then
  fail "Нет файлов в dist/. Сначала выполните: make release"
fi

if [[ -n "$AAPT" ]]; then
  APK_VERSION="$("$AAPT" dump badging "$APK" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p" | head -n 1)"
  if [[ "$APK_VERSION" != "$VERSION_NAME" ]]; then
    fail "APK в dist/ имеет версию $APK_VERSION, а в проекте сейчас $VERSION_NAME. Пересоберите: make release"
  fi
fi

if ! git -C "$ROOT" rev-parse "$TAG" >/dev/null 2>&1; then
  fail "Нет локального тега $TAG. Сначала выполните: make tag"
fi

TAG_COMMIT="$(git -C "$ROOT" rev-parse "$TAG^{commit}")"
HEAD_COMMIT="$(git -C "$ROOT" rev-parse HEAD)"
if [[ "$TAG_COMMIT" != "$HEAD_COMMIT" ]]; then
  fail "Тег $TAG указывает не на текущий коммит. Соберите релиз заново."
fi

git -C "$ROOT" fetch origin --tags >/dev/null

if ! git -C "$ROOT" merge-base --is-ancestor "$HEAD_COMMIT" "origin/main"; then
  fail "Текущий коммит ещё не отправлен на GitHub. Сначала выполните: git push origin HEAD"
fi

RELEASE_OUT=""
if RELEASE_OUT="$(gh release view "$TAG" --repo "$REPO" 2>&1)"; then
  fail "Релиз $TAG уже есть на GitHub."
elif [[ "$RELEASE_OUT" != *"release not found"* && "$RELEASE_OUT" != *"Release not found"* ]]; then
  fail "$RELEASE_OUT"
fi

echo "Будет опубликован релиз $TAG"
echo "  Репозиторий: $REPO"
echo "  APK: $APK"
echo "  SHA-256: $SHA"
echo "  Заметки: $NOTES"
echo "  Страница: https://github.com/${REPO}/releases/tag/$TAG"
echo

if [[ "$CONFIRM" != "yes" ]]; then
  echo "Это только проверка. Для публикации выполните:"
  echo "  make publish CONFIRM=yes"
  exit 1
fi

if ! git -C "$ROOT" ls-remote --tags origin "refs/tags/$TAG" | grep -q "$TAG"; then
  git -C "$ROOT" push origin "$TAG"
fi

gh release create "$TAG" \
  "$APK" \
  "$SHA" \
  --repo "$REPO" \
  --title "GhostWire ${VERSION_NAME}" \
  --notes-file "$NOTES" \
  --verify-tag

echo
echo "Релиз опубликован: https://github.com/${REPO}/releases/tag/$TAG"
