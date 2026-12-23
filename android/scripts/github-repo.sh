#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
url="$(git -C "$ROOT" remote get-url origin 2>/dev/null || true)"

if [[ -z "$url" ]]; then
  echo "Нет remote origin." >&2
  exit 1
fi

url="${url%.git}"
case "$url" in
  git@github.com:*)
    echo "${url#git@github.com:}"
    ;;
  ssh://git@github.com/*)
    echo "${url#ssh://git@github.com/}"
    ;;
  https://github.com/*)
    echo "${url#https://github.com/}"
    ;;
  http://github.com/*)
    echo "${url#http://github.com/}"
    ;;
  *)
    echo "Не удалось понять origin: $url" >&2
    exit 1
    ;;
esac
