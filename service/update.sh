#!/usr/bin/env bash
# Гарантированное обновление уже установленной службы из текущего дерева.
#
# Всегда пересобирает ghostwire-service и заново копирует бинарник,
# libghostwire.so, лицензию и unit-файлы. Затем перечитывает systemd
# и перезапускает службу, если она уже запущена.
#
# config.json не заменяет и остановленную службу не включает.
# Запускать из любого каталога: ./service/update.sh

set -euo pipefail

root=$(cd "$(dirname "$0")/.." && pwd)
build="$root/service/build"

cmake -S "$root/service" -B "$build" -DCMAKE_BUILD_TYPE=Release
cmake --build "$build" --parallel
sudo cmake --install "$build"

sudo systemctl daemon-reload
sudo systemctl try-restart ghostwire.service

if systemctl --user daemon-reload; then
    systemctl --user try-restart ghostwire.service
else
    echo "update.sh: пользовательский systemd недоступен, пользовательскую службу не трогаю" >&2
fi

echo "update.sh: служба обновлена из $root. config.json не изменялся."
