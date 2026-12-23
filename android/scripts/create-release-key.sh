#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
ANDROID="$ROOT/android"
KEYSTORE_DIR="$ANDROID/keystore"
KEYSTORE_FILE="$KEYSTORE_DIR/ghostwire-release.jks"
PROPS_FILE="$ANDROID/keystore.properties"
ALIAS="ghostwire"

if [[ -f "$KEYSTORE_FILE" || -f "$PROPS_FILE" ]]; then
  echo "Ключ уже есть: $KEYSTORE_FILE"
  echo "Повторно создавать его нельзя: обновления должны подписываться тем же ключом."
  exit 1
fi

if ! command -v keytool >/dev/null 2>&1; then
  echo "Не найден keytool. Нужен JDK 17."
  exit 1
fi

mkdir -p "$KEYSTORE_DIR"
PASSWORD="$(openssl rand -base64 32 | tr -d '/+=' | head -c 32)"

keytool -genkeypair \
  -keystore "$KEYSTORE_FILE" \
  -storetype JKS \
  -alias "$ALIAS" \
  -keyalg RSA \
  -keysize 2048 \
  -validity 10000 \
  -storepass "$PASSWORD" \
  -keypass "$PASSWORD" \
  -dname "CN=GhostWire, OU=Hobby, O=Pasa, C=RU" \
  >/dev/null

cat > "$PROPS_FILE" <<EOF
storeFile=keystore/ghostwire-release.jks
storePassword=$PASSWORD
keyAlias=$ALIAS
keyPassword=$PASSWORD
EOF

chmod 700 "$KEYSTORE_DIR"
chmod 600 "$KEYSTORE_FILE" "$PROPS_FILE"

echo "Создан ключ подписи:"
echo "  $KEYSTORE_FILE"
echo "  $PROPS_FILE"
echo
echo "Сделайте резервную копию обоих файлов вне компьютера."
echo "Без этого ключа нельзя выпускать обновления поверх уже установленного приложения."
