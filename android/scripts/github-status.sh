#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
TAG="$("$ROOT/android/scripts/read-version.sh" tag)"

echo "Версия: $("$ROOT/android/scripts/read-version.sh" all)"
echo "Ветка: $(git -C "$ROOT" branch --show-current)"
echo "Remote: $(git -C "$ROOT" remote get-url origin 2>/dev/null || echo 'нет origin')"
echo

if ! command -v gh >/dev/null 2>&1; then
  echo "GitHub CLI (gh) не установлен."
  echo "На Fedora: sudo dnf install gh"
  echo "Затем: gh auth login"
  exit 1
fi

REPO="$("$ROOT/android/scripts/github-repo.sh")"
echo "Репозиторий: $REPO"
echo "gh: $(gh --version | head -n 1)"
if gh auth status; then
  echo
  echo "Релизы на GitHub:"
  gh release list --repo "$REPO" --limit 10 || true
else
  echo
  echo "Нет входа в GitHub. Выполните: gh auth login"
  exit 1
fi

echo
if git -C "$ROOT" rev-parse "$TAG" >/dev/null 2>&1; then
  echo "Локальный тег $TAG есть."
else
  echo "Локального тега $TAG ещё нет."
fi
