# Установка службы GhostWire на Linux

Служба — это `ghostwire-service`. Она грузит уже лежащую в репозитории `libs/ghostwire/libghostwire.so` и читает обычный `config.json`. Qt и трей для неё не нужны.

Команды ниже рассчитаны на каталог репозитория и префикс `/usr/local`. На Fedora пакеты ставятся через `dnf`. На Debian и Ubuntu те же шаги сборки, пакеты компилятора — `build-essential` и `cmake`.

## Откуда взять config.json

Готового примера в репозитории нет. Его нет и в `libs/ghostwire/HOWTO`: там только сказано, что библиотека читает файл с этим именем.

Рабочий файл — тот же JSON, который десктопная сборка вшивает в приложение.

- В git он не попадает: строка `resources/config.json` есть в `.gitignore`. В этой копии файла на диске нет.
- На GitHub Actions workflow `.github/workflows/build.yml` записывает его из секрета репозитория `CONFIG_JSON`. Секрет из GitHub обратно не скачивается.
- Локальная сборка трея ждёт файл по пути `resources/config.json` до запуска CMake. Если он сохранился на машине, где уже собирали десктоп, это и есть нужный файл. Его и кладут службе.

Пустой шаблон библиотека не примет: в файле маршруты и параметры прокси, без которых `ghostwire_proxy_create_from_file` завершается с ошибкой. Отдельной команды «выгрузить конфиг из уже собранного GhostWire Desktop» нет.

Файл не коммитьте.

## Пакеты

Fedora:

```bash
sudo dnf install -y gcc cmake make
```

Debian или Ubuntu:

```bash
sudo apt-get update
sudo apt-get install -y build-essential cmake
```

`libghostwire.so` из репозитория достаточно. Отдельно качать выпуск движка не нужно. Системный OpenSSL и Qt службе не требуются.

## Сборка

Из корня репозитория:

```bash
cd /home/pasa/Hobby/GhostWire
cmake -S service -B service/build -DCMAKE_BUILD_TYPE=Release
cmake --build service/build
```

Проверка, что бинарник собрался. Прокси при этом не запускается:

```bash
./service/build/ghostwire-service --help
```

Каталог `service/build` в git не входит.

## Установка файлов

```bash
sudo cmake --install service/build
```

Появятся:

| Путь | Что это |
|---|---|
| `/usr/local/bin/ghostwire-service` | процесс службы |
| `/usr/local/lib/ghostwire/libghostwire.so` | библиотека прокси |
| `/usr/local/lib/ghostwire/LICENSE` | лицензия библиотеки |
| `/usr/local/lib/systemd/system/ghostwire.service` | системная служба |
| `/usr/local/lib/systemd/user/ghostwire.service` | пользовательская служба |

`cmake --install` только копирует файлы. `enable` и `start` он не вызывает.

Дальше нужен один вариант: системная служба или пользовательская. Обе слушают адрес из конфига, обычно `127.0.0.1:1080`, и вместе их включать не стоит. Трей GhostWire Desktop на этом же порту тоже должен быть выключен.

## Системная служба

Каталог `/etc/ghostwire` до первого запуска может отсутствовать. Создайте его и положите конфиг так, чтобы динамический пользователь службы мог его прочитать:

```bash
sudo mkdir -p /etc/ghostwire
sudo cp /путь/к/config.json /etc/ghostwire/config.json
sudo chmod 644 /etc/ghostwire/config.json
sudo systemctl daemon-reload
sudo systemctl enable --now ghostwire.service
```

Режим `0600` у файла, который принадлежит root, для этой службы не подходит: процесс работает не от root (`DynamicUser=yes`).

Состояние и журнал:

```bash
systemctl status ghostwire.service
journalctl -u ghostwire.service -e
```

Живая служба раз в минуту пишет строку `state=ONLINE` или `state=DEGRADED`. Интервал меняется переменной `GHOSTWIRE_STATS_INTERVAL` (секунды, `0` выключает эти строки).

Остановка и снятие с автозапуска:

```bash
sudo systemctl disable --now ghostwire.service
```

Если конфиг или библиотека недоступны, процесс выходит с кодом 1 и systemd не перезапускает его в цикле. Если прокси запустился и потом перешёл в `OFFLINE`, код выхода 2, и служба пробует подняться снова, но не больше пяти раз за две минуты.

## Пользовательская служба

Бинарник и unit ставятся тем же `sudo cmake --install`. Конфиг лежит в домашнем каталоге, служба работает от вашего пользователя:

```bash
mkdir -p ~/.config/ghostwire
cp /путь/к/config.json ~/.config/ghostwire/config.json
systemctl --user daemon-reload
systemctl --user enable --now ghostwire.service
```

Журнал:

```bash
systemctl --user status ghostwire.service
journalctl --user -u ghostwire.service -e
```

Чтобы служба жила без графического сеанса:

```bash
sudo loginctl enable-linger "$USER"
```

Остановка:

```bash
systemctl --user disable --now ghostwire.service
```

## Telegram

После того как в журнале есть запуск прокси:

1. Telegram Desktop → Настройки → Продвинутые → Тип соединения → SOCKS5.
2. Сервер `127.0.0.1`, порт `1080` (или порт из вашего `config.json`).
3. Логин и пароль пустые. Сохранить.

Служба сама ссылку `tg://socks` в Telegram не отправляет. Это делает только трей.

## Контейнер

Образ использует ту же программу. Собирать из корня репозитория, не из каталога `service/`:

```bash
podman build -f service/Containerfile -t ghostwire-service .
podman run --rm --network=host \
  -v /etc/ghostwire/config.json:/etc/ghostwire/config.json:ro,Z \
  ghostwire-service
```

`--network=host` нужен, чтобы Telegram на хосте подключался к `127.0.0.1`. Конфиг в образ не копируется. Этот запуск порт в локальную сеть не публикует.
