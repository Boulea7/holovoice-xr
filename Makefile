SHELL := /usr/bin/env bash
.DEFAULT_GOAL := help

ROOT_DIR := $(CURDIR)
RELEASE_DIR ?= /tmp/holovoice-release
SPATIAL_LINT ?= $(firstword $(wildcard $(ROOT_DIR)/../pico-space-pro-kit/tools/spatial-lint/cli.mjs $(HOME)/Developer/Personal/pico-space-pro-kit/tools/spatial-lint/cli.mjs))
JAVA_HOME_DEFAULT := $(HOME)/.local/share/mise/installs/java/temurin-21.0.13.1+2.0.LTS
ANDROID_HOME_DEFAULT := $(HOME)/Library/Android/sdk

ifneq ($(wildcard $(JAVA_HOME_DEFAULT)),)
export JAVA_HOME := $(JAVA_HOME_DEFAULT)
endif
ifneq ($(wildcard $(ANDROID_HOME_DEFAULT)),)
export ANDROID_HOME := $(ANDROID_HOME_DEFAULT)
endif

.PHONY: help test test-engine test-python test-web test-android \
	build build-engine build-web build-android \
	run-local run-worker lint-spatial test-release-scripts audit

help: ## Show available targets
	@awk 'BEGIN {FS = ":.*##"; printf "HoloVoice XR targets:\n"} /^[a-zA-Z0-9_-]+:.*?##/ { printf "  \033[36m%-15s\033[0m %s\n", $$1, $$2 }' $(MAKEFILE_LIST)

test: test-engine test-python test-web test-android ## Run all unit tests and typechecks

test-engine: ## Run Go engine unit tests and vet
	cd engine && go vet ./... && go test -race -count=1 -v ./...

test-python: ## Run local_asr Python syntax checks and unit tests
	cd engine/local_asr && python3 -B -m py_compile diarizer.py worker.py tests/test_worker.py && python3 -B -m unittest discover -s tests -v

test-web: ## Run WebSpatial client Vitest suite and TypeScript typecheck
	cd web && npm test && npm run typecheck

test-android: ## Run Android JVM unit tests and lintDebug
	cd android && ./gradlew testDebugUnitTest lintDebug --no-daemon

build: build-engine build-web build-android ## Cross-compile daemon binaries and build Web + Android APKs

build-engine: ## Cross-compile holovoice-daemon for darwin/arm64, linux/arm64, and linux/amd64
	@mkdir -p "$(RELEASE_DIR)"
	cd engine && CGO_ENABLED=0 GOOS=darwin GOARCH=arm64 go build -trimpath -ldflags="-s -w" -o "$(RELEASE_DIR)/holovoice-daemon-darwin-arm64" ./cmd/holovoice-daemon
	cd engine && CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -trimpath -ldflags="-s -w" -o "$(RELEASE_DIR)/holovoice-daemon-linux-arm64" ./cmd/holovoice-daemon
	cd engine && CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -trimpath -ldflags="-s -w" -o "$(RELEASE_DIR)/holovoice-daemon-linux-amd64" ./cmd/holovoice-daemon
	@ls -lh "$(RELEASE_DIR)"/holovoice-daemon-*

build-web: ## Build production WebSpatial React 2.0 bundle
	cd web && npm run build

build-android: ## Assemble Android debug and release APKs
	cd android && ./gradlew assembleDebug assembleRelease --no-daemon

run-local: ## Boot real holovoice-daemon (--provider local on :9488) alongside WebSpatial preview (:4176)
	@mkdir -p "$(RELEASE_DIR)"
	cd engine && go build -o "$(RELEASE_DIR)/holovoice-daemon-local" ./cmd/holovoice-daemon
	@set -euo pipefail; \
	"$(RELEASE_DIR)/holovoice-daemon-local" --provider local --listen :9488 & \
	DAEMON_PID=$$!; \
	trap 'kill $$DAEMON_PID 2>/dev/null || true' EXIT INT TERM; \
	sleep 1; \
	echo "HoloVoice XR live -> Daemon http://127.0.0.1:9488 (Phone Companion: /companion) | Web http://127.0.0.1:4176"; \
	cd web && npm run build && npm run preview -- --host 127.0.0.1 --port 4176

run-worker: ## Launch local_asr Python worker (auto-detects ~/.cache/holovoice-models/)
	cd engine/local_asr && python3 worker.py --backend auto --model-dir "$(HOME)/.cache/holovoice-models" --http-port 9489 --ws-port 9490

lint-spatial: ## Run pico-space-pro-kit spatial-lint across web/ and android/
	@if [[ -z "$(SPATIAL_LINT)" || ! -f "$(SPATIAL_LINT)" ]]; then \
		echo "spatial-lint not found; pass SPATIAL_LINT=/path/to/pico-space-pro-kit/tools/spatial-lint/cli.mjs" >&2; \
		exit 1; \
	fi
	node "$(SPATIAL_LINT)" --strict web android

test-release-scripts: ## Self-test release shell scripts with a fake adb harness (T06)
	bash release/scripts/test-device-acceptance-sample.sh

audit: ## Run strict zero-leak audit across repository source files
	@set -euo pipefail; \
	FAIL=0; \
	list_files() { \
		if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then \
			git ls-files --cached --others --exclude-standard -z; \
		else \
			find . -type f \
				-not -path './.git/*' \
				-not -path './web/node_modules/*' \
				-not -path './web/dist/*' \
				-not -path './android/.gradle/*' \
				-not -path './android/.kotlin/*' \
				-not -path './android/build/*' \
				-not -path './android/app/build/*' \
				-not -path './engine/local_asr/.venv/*' \
				-not -path '*/__pycache__/*' \
				-print0; \
		fi; \
	}; \
	check_pat() { \
		local label="$$1"; local pat="$$2"; \
		local hits; \
		hits="$$(list_files | xargs -0 grep -nE -I "$$pat" 2>/dev/null | grep -vE '^(./)?Makefile:' || true)"; \
		if [[ -n "$$hits" ]]; then \
			echo "[AUDIT FAIL] $$label:" >&2; \
			echo "$$hits" >&2; \
			FAIL=1; \
		fi; \
	}; \
	check_pat "Hardware serial" 'PB311[0][A-Z0-9]{6,}'; \
	check_pat "Tailscale CGNAT IPv4" '\b10[0]\.(6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\.[0-9]{1,3}\.[0-9]{1,3}\b'; \
	check_pat "RFC1918 private IPv4" '\b(19[2]\.168\.[0-9]{1,3}\.[0-9]{1,3}|1[0]\.[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}|17[2]\.(1[6-9]|2[0-9]|3[01])\.[0-9]{1,3}\.[0-9]{1,3})\b'; \
	check_pat "API tokens or keys" '(gh[p]_|gh[o]_|github_pat[_]|tskey[-]|sk[-][A-Za-z0-9]{16,})'; \
	check_pat "Private key material" 'BEGIN (RSA |OPENSSH |EC |DSA )?PRIVATE KEY|ssh-(ed25519|rsa) AAA[A]'; \
	check_pat "Internal corporate hostnames" 'bytedance\.larkoffice\.com'; \
	if [[ "$$FAIL" -ne 0 ]]; then exit 1; fi; \
	echo "Zero-leak audit passed."
