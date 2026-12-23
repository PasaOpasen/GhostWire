#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
VERSION="${1:-}"
GRADLE_FILE="$ROOT/android/app/build.gradle.kts"
DIST="$ROOT/dist"
APK="$DIST/GhostWire.apk"
SHA="$DIST/GhostWire.apk.sha256"
NOTES="$DIST/RELEASE_NOTES.txt"

fail() {
  echo "$1" >&2
  exit 1
}

if [[ -z "$VERSION" ]]; then
  fail "Нужен параметр GITHUB_VERSION. Пример: make github-release GITHUB_VERSION=1.0.20"
fi

if [[ ! "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  fail "GITHUB_VERSION должна быть в виде 1.0.20"
fi

TAG="android-v$VERSION"
CURRENT_NAME="$("$ROOT/android/scripts/read-version.sh" name)"
CURRENT_CODE="$("$ROOT/android/scripts/read-version.sh" code)"

if ! command -v gh >/dev/null 2>&1; then
  fail "GitHub CLI (gh) не установлен. На Fedora: sudo dnf install gh && gh auth login"
fi

gh auth status >/dev/null 2>&1 || fail "Нет входа в GitHub. Выполните: gh auth login"

REPO="$("$ROOT/android/scripts/github-repo.sh")"

release_state() {
  local out
  if out="$(gh release view "$TAG" --repo "$REPO" 2>&1)"; then
    echo exists
  elif [[ "$out" == *"release not found"* || "$out" == *"Release not found"* ]]; then
    echo missing
  else
    echo "$out" >&2
    echo error
  fi
}

publish_release() {
  if [[ ! -f "$APK" || ! -f "$SHA" || ! -f "$NOTES" ]]; then
    fail "Нет файлов в dist/. Сначала выполните: make release"
  fi

  if ! git -C "$ROOT" ls-remote --tags origin "refs/tags/$TAG" | grep -q "$TAG"; then
    git -C "$ROOT" push origin "$TAG"
  fi

  gh release create "$TAG" \
    "$APK" \
    "$SHA" \
    --repo "$REPO" \
    --title "GhostWire ${VERSION}" \
    --notes-file "$NOTES" \
    --verify-tag

  echo
  echo "Релиз опубликован: https://github.com/${REPO}/releases/tag/$TAG"
}

if [[ ! -f "$ROOT/android/keystore.properties" || ! -f "$ROOT/android/keystore/ghostwire-release.jks" ]]; then
  fail "Нет ключа подписи. Сначала выполните: make key"
fi

BRANCH="$(git -C "$ROOT" branch --show-current)"
if [[ "$BRANCH" != "main" ]]; then
  fail "Релиз можно отправлять только с ветки main. Сейчас: $BRANCH"
fi

STATE="$(release_state)"
if [[ "$STATE" == "error" ]]; then
  fail "Не удалось проверить релиз $TAG на GitHub."
fi
if [[ "$STATE" == "exists" ]]; then
  fail "Релиз $TAG уже есть на GitHub."
fi

if git -C "$ROOT" rev-parse "$TAG" >/dev/null 2>&1; then
  TAG_COMMIT="$(git -C "$ROOT" rev-parse "$TAG^{commit}")"
  HEAD_COMMIT="$(git -C "$ROOT" rev-parse HEAD)"
  if [[ "$TAG_COMMIT" != "$HEAD_COMMIT" ]]; then
    fail "Тег $TAG уже существует и указывает не на текущий коммит."
  fi
  if [[ -n "$(git -C "$ROOT" status --porcelain)" ]]; then
    fail "Есть незакоммиченные изменения. Сначала сохраните их в git."
  fi
  if [[ "$VERSION" != "$CURRENT_NAME" ]]; then
    fail "Тег $TAG уже есть, а versionName сейчас $CURRENT_NAME."
  fi
  echo "Тег $TAG уже есть, релиза на GitHub ещё нет. Допубликовываю."
  git -C "$ROOT" fetch origin --tags >/dev/null
  if ! git -C "$ROOT" merge-base --is-ancestor "$HEAD_COMMIT" "origin/main"; then
    fail "Текущий коммит ещё не отправлен на GitHub. Сначала выполните: git push origin HEAD"
  fi
  if [[ ! -f "$APK" || ! -f "$SHA" || ! -f "$NOTES" ]]; then
    echo "Собираю подписанный release APK..."
    make -C "$ROOT" release
  fi
  publish_release
  exit 0
fi

git -C "$ROOT" fetch origin --tags >/dev/null

if git -C "$ROOT" ls-remote --tags origin "refs/tags/$TAG" | grep -q "$TAG"; then
  fail "Тег $TAG уже есть на GitHub."
fi

if ! git -C "$ROOT" merge-base --is-ancestor origin/main HEAD; then
  fail "Локальная ветка main отстаёт от GitHub. Сначала заберите изменения: git pull"
fi

NEWEST="$(printf '%s\n' "$CURRENT_NAME" "$VERSION" | sort -V | tail -n 1)"
if [[ "$VERSION" != "$CURRENT_NAME" && "$NEWEST" != "$VERSION" ]]; then
  fail "GITHUB_VERSION $VERSION меньше текущей версии $CURRENT_NAME."
fi

if [[ "$VERSION" != "$CURRENT_NAME" ]]; then
  NEW_CODE="$((CURRENT_CODE + 1))"
  sed -i "s/versionCode = ${CURRENT_CODE}/versionCode = ${NEW_CODE}/" "$GRADLE_FILE"
  sed -i "s/versionName = \"${CURRENT_NAME}\"/versionName = \"${VERSION}\"/" "$GRADLE_FILE"
  echo "Версия обновлена: $CURRENT_NAME ($CURRENT_CODE) -> $VERSION ($NEW_CODE)"
else
  echo "Версия уже $VERSION ($CURRENT_CODE), номер сборки не меняется."
fi

echo "Запускаю проверки и debug-сборку..."
make -C "$ROOT" check

echo "Собираю подписанный release APK..."
make -C "$ROOT" release

if [[ ! -f "$APK" || ! -f "$SHA" || ! -f "$NOTES" ]]; then
  fail "После сборки нет файлов в dist/."
fi

git -C "$ROOT" add -A
if ! git -C "$ROOT" diff --cached --quiet; then
  git -C "$ROOT" commit -m "$(cat <<EOF
Release Android ${VERSION}.

EOF
)"
else
  echo "Новых изменений для коммита нет."
fi

if [[ -n "$(git -C "$ROOT" status --porcelain)" ]]; then
  fail "После коммита остались незакоммиченные изменения."
fi

git -C "$ROOT" tag -a "$TAG" -m "GhostWire ${VERSION}"
git -C "$ROOT" push origin HEAD
git -C "$ROOT" push origin "$TAG"

publish_release
