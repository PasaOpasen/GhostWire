#!/usr/bin/env bash
# Запуск ghostwire-service без systemd.
#
#   ./service/run.sh                процесс на переднем плане, остановка по Ctrl+C
#   ./service/run.sh --background   тот же процесс в фоне, pid и журнал в ~/.local/state/ghostwire
#   ./service/run.sh --status
#   ./service/run.sh --stop
#
# Конфиг, по порядку: $GHOSTWIRE_CONFIG, ~/.config/ghostwire/config.json,
# /etc/ghostwire/config.json, resources/config.json.
# Библиотека: $GHOSTWIRE_LIBRARY или libs/ghostwire/libghostwire.so из репозитория.
# Бинарник: service/build/ghostwire-service, иначе /usr/local/bin/ghostwire-service.
#
# Не запускайте этот скрипт одновременно со службой systemd: оба займут один порт.

set -euo pipefail

root=$(cd "$(dirname "$0")/.." && pwd)
state=${XDG_STATE_HOME:-$HOME/.local/state}/ghostwire
pidfile=$state/ghostwire-service.pid
logfile=$state/ghostwire-service.log

usage() {
    sed -n '2,14p' "$0" | sed 's/^# \{0,1\}//'
}

pick_config() {
    if [[ -n ${GHOSTWIRE_CONFIG:-} ]]; then
        printf '%s\n' "$GHOSTWIRE_CONFIG"
    elif [[ -f $HOME/.config/ghostwire/config.json ]]; then
        printf '%s\n' "$HOME/.config/ghostwire/config.json"
    elif [[ -f /etc/ghostwire/config.json ]]; then
        printf '%s\n' /etc/ghostwire/config.json
    else
        printf '%s\n' "$root/resources/config.json"
    fi
}

pick_library() {
    if [[ -n ${GHOSTWIRE_LIBRARY:-} ]]; then
        printf '%s\n' "$GHOSTWIRE_LIBRARY"
    elif [[ -f $root/libs/ghostwire/libghostwire.so ]]; then
        printf '%s\n' "$root/libs/ghostwire/libghostwire.so"
    else
        printf '%s\n' /usr/local/lib/ghostwire/libghostwire.so
    fi
}

pick_bin() {
    if [[ -n ${GHOSTWIRE_SERVICE_BIN:-} ]]; then
        printf '%s\n' "$GHOSTWIRE_SERVICE_BIN"
    elif [[ -x $root/service/build/ghostwire-service ]]; then
        printf '%s\n' "$root/service/build/ghostwire-service"
    elif [[ -x /usr/local/bin/ghostwire-service ]]; then
        printf '%s\n' /usr/local/bin/ghostwire-service
    else
        return 1
    fi
}

running_pid() {
    [[ -f $pidfile ]] || return 1
    local pid
    pid=$(<"$pidfile")
    [[ $pid =~ ^[0-9]+$ ]] || return 1
    kill -0 "$pid" 2>/dev/null || return 1
    printf '%s\n' "$pid"
}

cmd=${1:-}

case $cmd in
    --help|-h|help)
        usage
        ;;
    --background|background)
        mkdir -p "$state"
        if pid=$(running_pid); then
            echo "run.sh: уже запущен, pid $pid" >&2
            exit 1
        fi
        nohup "$0" --foreground >>"$logfile" 2>&1 &
        printf '%s\n' "$!" >"$pidfile"
        echo "run.sh: pid $!, журнал $logfile"
        ;;
    --stop|stop)
        if ! pid=$(running_pid); then
            rm -f "$pidfile"
            echo "run.sh: процесс не запущен" >&2
            exit 1
        fi
        kill "$pid"
        for _ in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do
            kill -0 "$pid" 2>/dev/null || break
            sleep 0.25
        done
        if kill -0 "$pid" 2>/dev/null; then
            echo "run.sh: процесс $pid не завершился" >&2
            exit 1
        fi
        rm -f "$pidfile"
        echo "run.sh: остановлен"
        ;;
    --status|status)
        if pid=$(running_pid); then
            echo "run.sh: запущен, pid $pid"
        else
            echo "run.sh: не запущен"
            exit 1
        fi
        ;;
    ""|--foreground|foreground)
        bin=$(pick_bin) || {
            echo "run.sh: нет бинарника. Соберите его: cmake -S service -B service/build && cmake --build service/build" >&2
            exit 1
        }
        export GHOSTWIRE_CONFIG
        GHOSTWIRE_CONFIG=$(pick_config)
        export GHOSTWIRE_LIBRARY
        GHOSTWIRE_LIBRARY=$(pick_library)
        if [[ ! -r $GHOSTWIRE_CONFIG ]]; then
            echo "run.sh: конфиг недоступен: $GHOSTWIRE_CONFIG" >&2
            exit 1
        fi
        if [[ ! -r $GHOSTWIRE_LIBRARY ]]; then
            echo "run.sh: библиотека недоступна: $GHOSTWIRE_LIBRARY" >&2
            exit 1
        fi
        exec "$bin"
        ;;
    *)
        usage >&2
        exit 1
        ;;
esac
