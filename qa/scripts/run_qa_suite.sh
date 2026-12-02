#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
echo "== Milo Full-Stack QA Suite =="
echo "Root: $ROOT_DIR"

GO_BIN="${GO_BIN:-$(command -v go || true)}"
if [ -z "$GO_BIN" ] && [ -x "/opt/homebrew/bin/go" ]; then
    GO_BIN="/opt/homebrew/bin/go"
elif [ -z "$GO_BIN" ] && [ -x "/usr/local/go/bin/go" ]; then
    GO_BIN="/usr/local/go/bin/go"
fi
if [ -z "$GO_BIN" ]; then
    echo "ERROR: Go toolchain not found in PATH" >&2
    exit 1
fi

echo "[0/4] Building fresh daemon/bin/milod and daemon/bin/milo for live integration suites..."
mkdir -p "$ROOT_DIR/daemon/bin"
(
    cd "$ROOT_DIR/daemon"
    "$GO_BIN" build -trimpath -o "$ROOT_DIR/daemon/bin/milod" ./cmd/milod
    "$GO_BIN" build -trimpath -o "$ROOT_DIR/daemon/bin/milo" ./cmd/milo
)

echo "[1/4] Running Go daemon tests (-race)..."
(cd "$ROOT_DIR/daemon" && "$GO_BIN" test -count=1 -race ./...)

if command -v swift >/dev/null 2>&1 && [ "$(uname -s)" = "Darwin" ]; then
    echo "[2/4] Running macOS Swift tests + UI & static gates..."
    (cd "$ROOT_DIR/desktop" && swift test)
else
    echo "[2/4] Skipping macOS Swift tests (not on Darwin or swift unavailable)"
fi

echo "[3/4] Running Android JVM unit, host C++20 JNI physics & Lint gates..."
if [ -z "${JAVA_HOME:-}" ] && [ -d "/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home" ]; then
    export JAVA_HOME="/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home"
fi
if [ -n "${JAVA_HOME:-}" ]; then
    export PATH="$JAVA_HOME/bin:$PATH"
fi
(cd "$ROOT_DIR" && ./gradlew testDebugUnitTest lintDebug)

if command -v cargo >/dev/null 2>&1 && command -v pkg-config >/dev/null 2>&1 && pkg-config --exists gtk4; then
    echo "[4/4] Running Linux GTK4 Rust unit tests..."
    (cd "$ROOT_DIR/desktop-linux" && cargo test)
else
    echo "[4/4] Skipping Linux GTK4 Rust tests (gtk4 system library not installed on this host)"
fi

echo "ALL FULL-STACK AUTOMATED SUITES PASSED"
