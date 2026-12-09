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

## Запуск без systemd

`service/run.sh` запускает тот же `ghostwire-service`. Systemd для этого не нужен. Одновременно со службой systemd его запускать не стоит: оба слушают один и тот же порт из конфига.

Передний план, остановка по Ctrl+C:

```bash
./service/run.sh
```

Фон, без входа в систему. Pid и журнал лежат в `~/.local/state/ghostwire/`:

```bash
./service/run.sh --background
./service/run.sh --status
./service/run.sh --stop
```

Скрипт сам выбирает конфиг: `$GHOSTWIRE_CONFIG`, затем `~/.config/ghostwire/config.json`, затем `/etc/ghostwire/config.json`, затем `resources/config.json`. Библиотеку берёт из `libs/ghostwire/libghostwire.so`, бинарник — из `service/build/ghostwire-service`, а если его нет, из `/usr/local/bin/ghostwire-service`.

## Обновление

Служба читает `config.json` и `libghostwire.so` при старте процесса. Уже запущенный процесс старый файл не подхватывает: после замены нужен перезапуск. Пересборка нужна, когда меняется сама программа `ghostwire-service` или контракт библиотеки.

Команды ниже для уже установленной службы. Остановленную они не включают. `try-restart` перезапускает только то, что сейчас запущено.

### Достаточно перезапустить

Конфиг. Замените файл по тому пути, который использует включённая служба, и перезапустите её.

Системная служба, файл `/etc/ghostwire/config.json`:

```bash
sudo cp /путь/к/config.json /etc/ghostwire/config.json
sudo chmod 644 /etc/ghostwire/config.json
sudo systemctl try-restart ghostwire.service
```

Пользовательская служба, файл `~/.config/ghostwire/config.json`:

```bash
cp /путь/к/config.json ~/.config/ghostwire/config.json
chmod 600 ~/.config/ghostwire/config.json
systemctl --user try-restart ghostwire.service
```

Библиотека `libs/ghostwire/libghostwire.so`, если `libs/ghostwire/include/ghostwire.h` не менялся. Обёртка загружает библиотеку при старте, поэтому новый `.so` достаточно положить на место установленного и перезапустить процесс:

```bash
sudo install -m 755 libs/ghostwire/libghostwire.so /usr/local/lib/ghostwire/libghostwire.so
sudo systemctl try-restart ghostwire.service
systemctl --user try-restart ghostwire.service
```

Вторую команду `try-restart` можно не вводить, если эта разновидность службы не запущена.

### Нужна пересборка

Пересоберите и заново установите службу, если изменилось что-то из этого:

- `service/ghostwire-service.c` или `service/CMakeLists.txt`
- `service/ghostwire.service.in` или `service/ghostwire.user.service.in`
- `libs/ghostwire/include/ghostwire.h`: другие функции, другие аргументы или другое расположение полей `GhostWireProxyStats`

Новый заголовок вместе со старым бинарником даёт несовместимый вызов. В этом случае замены одного `.so` мало.

### Гарантированное обновление

Когда непонятно, что именно изменилось, выполните полный цикл. Он пересобирает программу, заново ставит бинарник, библиотеку и unit-файлы, перечитывает systemd и перезапускает уже запущенную службу. `config.json` скрипт не трогает и выключенную службу не запускает:

```bash
./service/update.sh
```

Скрипт можно запускать из любого каталога. Перед ним обновите дерево сами: `git pull` или замена `libs/ghostwire/libghostwire.so`. Скрипт берёт файлы, которые уже лежат в репозитории.

Для контейнера то же разделение. Смена примонтированного `config.json` требует только нового `podman run` с тем же образом. Смена `service/` или `libghostwire.so` требует `podman build -f service/Containerfile -t ghostwire-service .` и уже затем нового запуска.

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

## Другой контейнер на этой же машине

Служба на хосте слушает `127.0.0.1:1080`. Внутри другого контейнера этот адрес — его собственный loopback, до хостовой службы он не доходит. Проброс `-p 1080:1080` тоже не попадает в процесс, который слушает только loopback хоста.

Контейнер с программой, которая сама говорит с Telegram по SOCKS5, запускайте в сети хоста:

```bash
podman run --rm --network=host ваш-образ
```

Для неё SOCKS-сервер — `127.0.0.1`, порт `1080`, логин и пароль пустые.

Так подключается клиент Telegram, который открывает SOCKS-соединение к адресу дата-центра Telegram и дальше говорит с ним своим протоколом. Служба пропускает только такие адреса. Остальные назначения она отклоняет.

Bot API сюда не входит. `https://api.telegram.org` — обычный HTTPS, это не соединение с дата-центром Telegram. [telegram-bot-api-proxy](https://github.com/PasaOpasen/telegram-bot-api-proxy) принимает HTTP у вашего приложения и сам ходит на `api.telegram.org`. У него нет режима «отдать исходящий трафик в SOCKS GhostWire», и служба такой запрос не пропустит.

Бот в контейнере по-прежнему вызывает ваш HTTP-прокси:

```text
http://<адрес telegram-bot-api-proxy>:9000/bot<token>/sendMessage
```

вместо `https://api.telegram.org/bot<token>/sendMessage`. Этот прокси должен сам иметь выход на `api.telegram.org`. GhostWire этот выход не заменяет.
