# Сборка GhostWire для Android

Это отдельное приложение для телефона. Оно поднимает тот же локальный SOCKS, что и служба на Linux, и установленный на телефоне Telegram подключается к `127.0.0.1:1080`. Десктопный бинарник и `ghostwire-service` на Android не запускаются.

В проект уже положена официальная библиотека движка **1.0.12** для arm64:

`libs/ghostwire/android/arm64-v8a/libghostwire.so`

Она из релиза `momentics/GhostWire.dist`, проверка SHA-256 записана в `android/fetch-engine.sh`. Повторно скачать её можно так:

```bash
./android/fetch-engine.sh
```

32-битных телефонов этот файл не покрывает. Нужен arm64.

Конфиг в git не входит. Сборка копирует `resources/config.json` внутрь APK. Готовый APK содержит этот конфиг, публиковать файл не нужно.

Пакеты ниже на этот Linux не ставились.

## Что поставить на Fedora

unzip, adb и JDK 17. Пакет `java-17-openjdk` на этой системе не установлен. JDK 17 уже стоит как Temurin, каталог `/usr/lib/jvm/java-17-openjdk` отсутствует:

```bash
sudo dnf install -y unzip android-tools
```

Обычная команда `java` сейчас — OpenJDK 25. Gradle 8.11 с ней не работает. Для `sdkmanager` и сборки укажите Temurin 17. Если в этом терминале уже экспортирован несуществующий `JAVA_HOME`, замените его:

```bash
export JAVA_HOME=/usr/lib/jvm/java-17-temurin-jdk
export PATH="$JAVA_HOME/bin:$PATH"
java -version
```

`java -version` должна показать 17. Эти две строки `export` стоит оставить в `~/.bashrc` на время сборок. Если там уже записан `/usr/lib/jvm/java-17-openjdk`, замените его на путь Temurin.

Android SDK с сайта Android, не из репозитория Fedora:

```bash
mkdir -p "$HOME/Android/Sdk/cmdline-tools"
cd /tmp
curl -fL -o commandlinetools.zip \
  https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
rm -rf /tmp/android-cmdline
unzip -q commandlinetools.zip -d /tmp/android-cmdline
rm -rf "$HOME/Android/Sdk/cmdline-tools/latest"
mv /tmp/android-cmdline/cmdline-tools "$HOME/Android/Sdk/cmdline-tools/latest"
```

Дальше платформа, инструменты сборки, NDK и CMake. Их ставит `sdkmanager`:

```bash
export ANDROID_HOME="$HOME/Android/Sdk"
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"
yes | sdkmanager --sdk_root="$ANDROID_HOME" --licenses
sdkmanager --sdk_root="$ANDROID_HOME" \
  "platform-tools" \
  "platforms;android-35" \
  "build-tools;35.0.0" \
  "ndk;27.2.12479018" \
  "cmake;3.22.1"
```

Если пакет `ndk;27.2.12479018` не находится, посмотрите список и поставьте ближайший NDK 27:

```bash
sdkmanager --sdk_root="$ANDROID_HOME" --list | grep 'ndk;27'
```

Эти две строки стоит дописать в `~/.bashrc`, чтобы следующие сборки их видели:

```bash
export ANDROID_HOME="$HOME/Android/Sdk"
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"
```

## Сборка APK

Из корня репозитория, когда `resources/config.json` уже лежит на месте:

```bash
cd /home/pasa/Hobby/GhostWire
./android/gradlew -p android assembleDebug
```

Первый запуск скачает Gradle 8.11.1 и зависимости Android Gradle Plugin. Нужен выход в интернет.

Готовый файл:

```text
android/app/build/outputs/apk/debug/app-debug.apk
```

Подпись у него отладочная. Для своего телефона этого достаточно. Отдельный release-ключ не требуется.

## Установка на телефон

На телефоне: Настройки → О телефоне → семь раз по номеру сборки. Затем для разработчика включите отладку по USB. Подключите кабель и разрешите отладку.

```bash
adb devices
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

`adb devices` должен показать устройство со статусом `device`. Если список пустой, на телефоне не подтверждён запрос USB-отладки.

Откройте приложение GhostWire, нажмите «Запустить» и разрешите уведомления. Пока прокси работает, в шторке висит уведомление: без него Android останавливает фоновую службу. В настройках батареи уберите для GhostWire ограничение.

Кнопка «Подключить Telegram» открывает в установленном Telegram диалог SOCKS5. Если она не сработала, введите вручную:

1. Telegram → Настройки → Данные и память → Настройки прокси → SOCKS5.
2. Сервер `127.0.0.1`, порт `1080`.
3. Логин и пароль пустые. Сохраните и включите прокси.

Пишите именно `127.0.0.1`, не `localhost`.

Telegram и GhostWire должны быть в одном профиле телефона. Прокси из личного профиля не виден Telegram в рабочем профиле.

## Обновление

Новый `resources/config.json` попадает в приложение только новой сборкой и установкой APK:

```bash
./android/gradlew -p android assembleDebug
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

Новую библиотеку движка сначала скачивает `./android/fetch-engine.sh`, затем те же две команды. Менять Java или JNI нужно только если меняется сам проект `android/`.

## Что приложение не делает

Оно не VPN и не меняет сеть телефона. Трафик других программ через него не идёт, пока они сами не подключатся к `127.0.0.1:1080`. Служба не экспортирована, автозапуска при загрузке телефона нет. Если система убьёт процесс, прокси сам не поднимается. Резервная копия выключена (`allowBackup=false`). В манифесте нет `dataExtractionRules`: на Android 12 этот атрибут заменяет `allowBackup`. Java-код не ходит в сеть открытым текстом. Нативный прокси к этому правилу не относится: его соединения открывает библиотека движка.

Перед записью конфига и перед вызовом библиотеки адрес `server.bind_address` проверяется дважды. Годится только точное `127.0.0.1`, `localhost` или `::1`. Повтор ключа, второй JSON-документ, восьмеричная запись и адрес вроде `0.0.0.0` сборку и запуск останавливают. Сам конфиг в APK не печатается.

Проверки на компьютере, без установки на телефон и без запуска прокси:

```bash
python3 android/test_safety.py
```

Та же команда компилирует и запускает проверки `LoopbackPolicy` и `ConfigGuard`, включая чтение локального `resources/config.json` без вывода его содержимого.
