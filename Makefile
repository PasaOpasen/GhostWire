# Сборка GhostWire для Android и публикация релиза на GitHub через gh.
# Полный релиз: make github-release GITHUB_VERSION=1.0.20

ROOT := $(abspath $(dir $(lastword $(MAKEFILE_LIST))))
JAVA17 := $(firstword $(wildcard /usr/lib/jvm/java-17-temurin-jdk /usr/lib/jvm/temurin-17-jdk /usr/lib/jvm/java-17-openjdk))
ifneq ($(JAVA17),)
export JAVA_HOME := $(JAVA17)
export PATH := $(JAVA_HOME)/bin:$(PATH)
endif

ANDROID_HOME ?= $(HOME)/Android/Sdk
export ANDROID_HOME
GRADLE := $(ROOT)/android/gradlew
VERSION_NAME := $(shell $(ROOT)/android/scripts/read-version.sh name)
VERSION_CODE := $(shell $(ROOT)/android/scripts/read-version.sh code)
GIT_TAG := $(shell $(ROOT)/android/scripts/read-version.sh tag)
DEBUG_APK := $(ROOT)/android/app/build/outputs/apk/debug/GhostWire.apk
RELEASE_APK := $(ROOT)/android/app/build/outputs/apk/release/GhostWire.apk

.PHONY: help key debug release test check version bump tag notes dist verify \
	install install-debug github-status publish github-release fetch-engine clean

help:
	@echo "GhostWire Android — локальные команды"
	@echo
	@echo "  make key            создать ключ подписи, если его ещё нет"
	@echo "  make debug          собрать debug APK"
	@echo "  make release        собрать подписанный release APK для GitHub"
	@echo "  make test           проверки безопасности и host-тесты"
	@echo "  make check          тесты и debug-сборка"
	@echo "  make version        показать versionName, versionCode и тег"
	@echo "  make bump VERSION=1.0.20"
	@echo "                      поднять версию и versionCode"
	@echo "  make tag            создать локальный git-тег $(GIT_TAG), без push"
	@echo "  make notes          показать черновик заметок к релизу"
	@echo "  make dist           скопировать APK, SHA-256 и заметки в dist/"
	@echo "  make verify         проверить подпись release APK"
	@echo "  make github-status  проверить gh, вход и уже опубликованные релизы"
	@echo "  make github-release GITHUB_VERSION=1.0.20"
	@echo "                      версия, сборка, коммит, тег и релиз на GitHub"
	@echo "  make publish        проверить готовность к публикации на GitHub"
	@echo "  make publish CONFIRM=yes"
	@echo "                      отправить тег и создать релиз на GitHub"
	@echo "  make install        поставить release APK по кабелю"
	@echo "  make install-debug  поставить debug APK по кабелю"
	@echo "  make fetch-engine   скачать библиотеку движка"
	@echo "  make clean          очистить сборку"
	@echo
	@echo "Текущая версия: $(VERSION_NAME) ($(VERSION_CODE)), тег $(GIT_TAG)"
	@echo "Полный релиз: make github-release GITHUB_VERSION=1.0.20"

key:
	@$(ROOT)/android/scripts/create-release-key.sh

debug:
	$(GRADLE) -p "$(ROOT)/android" assembleDebug
	@echo "Готово: $(DEBUG_APK)"

release:
	@if [ ! -f "$(ROOT)/android/keystore.properties" ] || [ ! -f "$(ROOT)/android/keystore/ghostwire-release.jks" ]; then \
		echo "Нет ключа подписи. Сначала выполните: make key"; \
		exit 1; \
	fi
	$(GRADLE) -p "$(ROOT)/android" assembleRelease
	@$(ROOT)/android/scripts/prepare-dist.sh

test:
	python3 "$(ROOT)/android/test_safety.py"

check: test debug

version:
	@$(ROOT)/android/scripts/read-version.sh all

bump:
	@$(ROOT)/android/scripts/bump-version.sh "$(VERSION)" "$(CODE)"

tag:
	@if git -C "$(ROOT)" rev-parse "$(GIT_TAG)" >/dev/null 2>&1; then \
		echo "Тег $(GIT_TAG) уже существует."; \
		exit 1; \
	fi
	@if [ -n "$$(git -C "$(ROOT)" status --porcelain)" ]; then \
		echo "Есть незакоммиченные изменения. Сначала сохраните их в git, затем создайте тег."; \
		exit 1; \
	fi
	git -C "$(ROOT)" tag -a "$(GIT_TAG)" -m "GhostWire $(VERSION_NAME)"
	@echo "Создан локальный тег $(GIT_TAG). На GitHub он ещё не отправлен."
	@echo "Публикация: make publish CONFIRM=yes"

notes:
	@echo "GhostWire $(VERSION_NAME)"
	@echo
	@echo "Локальный SOCKS для Telegram на Android."
	@echo "Файл: GhostWire.apk"
	@if [ -f "$(ROOT)/dist/GhostWire.apk.sha256" ]; then \
		echo "SHA-256: $$(cut -d ' ' -f 1 "$(ROOT)/dist/GhostWire.apk.sha256")"; \
	fi
	@echo
	@cat "$(ROOT)/CHANGELOG.md"

dist: release

verify:
	@APKSIGNER="$$(ls -1 "$(ANDROID_HOME)"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -n 1)"; \
	if [ -z "$$APKSIGNER" ]; then echo "Не найден apksigner"; exit 1; fi; \
	if [ ! -f "$(RELEASE_APK)" ]; then echo "Нет $(RELEASE_APK)"; exit 1; fi; \
	"$$APKSIGNER" verify --print-certs "$(RELEASE_APK)"

github-status:
	@$(ROOT)/android/scripts/github-status.sh

publish:
	@$(ROOT)/android/scripts/publish-github.sh "$(CONFIRM)"

github-release:
	@if [ -z "$(GITHUB_VERSION)" ]; then \
		echo "Нужен параметр GITHUB_VERSION. Пример: make github-release GITHUB_VERSION=1.0.20"; \
		exit 1; \
	fi
	@$(ROOT)/android/scripts/github-release.sh "$(GITHUB_VERSION)"

install:
	adb install -r "$(RELEASE_APK)"

install-debug:
	adb install -r "$(DEBUG_APK)"

fetch-engine:
	@"$(ROOT)/android/fetch-engine.sh"

clean:
	$(GRADLE) -p "$(ROOT)/android" clean
	rm -rf "$(ROOT)/dist"
