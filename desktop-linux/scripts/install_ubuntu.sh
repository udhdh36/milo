#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJECT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
REPO_ROOT="$(cd "$PROJECT_DIR/.." && pwd)"
export PATH="$HOME/.cargo/bin:$HOME/.local/bin:/usr/local/go/bin:$PATH"

mkdir -p "$HOME/.local/bin" \
         "$HOME/.local/share/applications" \
         "$HOME/.local/share/icons/hicolor/64x64/apps" \
         "$HOME/.local/share/icons/hicolor/128x128/apps" \
         "$HOME/.local/share/icons/hicolor/256x256/apps" \
         "$HOME/.local/share/icons/hicolor/512x512/apps" \
         "$HOME/.config/systemd/user"

is_linux_elf() {
    [ -f "$1" ] && [ "$(head -c 4 "$1" 2>/dev/null | od -An -tx1 | tr -d ' \n')" = "7f454c46" ]
}

ARCH_SUFFIX="amd64"
case "$(uname -m)" in
    aarch64|arm64) ARCH_SUFFIX="arm64" ;;
    x86_64|amd64) ARCH_SUFFIX="amd64" ;;
esac

echo "==> [1/5] Building & installing milod + milo Go daemon binaries..."
if command -v go >/dev/null 2>&1 && [ -d "$REPO_ROOT/daemon" ]; then
    (
        cd "$REPO_ROOT/daemon"
        go build -trimpath -o "$HOME/.local/bin/milod" ./cmd/milod
        go build -trimpath -o "$HOME/.local/bin/milo" ./cmd/milo
    )
    chmod 0755 "$HOME/.local/bin/milod" "$HOME/.local/bin/milo"
elif is_linux_elf "$REPO_ROOT/daemon/bin-linux-${ARCH_SUFFIX}/milod"; then
    install -m 0755 "$REPO_ROOT/daemon/bin-linux-${ARCH_SUFFIX}/milod" "$HOME/.local/bin/milod"
    is_linux_elf "$REPO_ROOT/daemon/bin-linux-${ARCH_SUFFIX}/milo" && install -m 0755 "$REPO_ROOT/daemon/bin-linux-${ARCH_SUFFIX}/milo" "$HOME/.local/bin/milo"
elif is_linux_elf "$REPO_ROOT/daemon/bin/milod"; then
    install -m 0755 "$REPO_ROOT/daemon/bin/milod" "$HOME/.local/bin/milod"
    is_linux_elf "$REPO_ROOT/daemon/bin/milo" && install -m 0755 "$REPO_ROOT/daemon/bin/milo" "$HOME/.local/bin/milo"
else
    echo "ERROR: Go toolchain or Linux ELF prebuilt milod binary ($ARCH_SUFFIX) not found under $REPO_ROOT/daemon" >&2
    exit 1
fi

echo "==> [2/5] Building milo-desktop (Rust release native)..."
cd "$PROJECT_DIR"
cargo test --release
cargo build --release

echo "==> [3/5] Installing native binary & exporting Milo Grokbot PNG icons..."
install -m 0755 "$PROJECT_DIR/target/release/milo-desktop" "$HOME/.local/bin/milo-desktop"

ICON_TMP="$(mktemp -d)"
"$HOME/.local/bin/milo-desktop" --export-icons "$ICON_TMP"
for sz in 64 128 256 512; do
    install -m 0644 "$ICON_TMP/milo-${sz}.png" \
        "$HOME/.local/share/icons/hicolor/${sz}x${sz}/apps/com.nexusai.milo.desktop.png"
    if [ -f "$ICON_TMP/milo-${sz}-dark.png" ]; then
        install -m 0644 "$ICON_TMP/milo-${sz}-dark.png" \
            "$HOME/.local/share/icons/hicolor/${sz}x${sz}/apps/com.nexusai.milo.desktop-dark.png"
    fi
done
rm -rf "$ICON_TMP"
gtk-update-icon-cache -f -t "$HOME/.local/share/icons/hicolor" 2>/dev/null || true

echo "==> [4/5] Installing systemd user service for milod..."
cat > "$HOME/.config/systemd/user/milod.service" <<EOF
[Unit]
Description=Milo Local AI Orchestration Daemon
After=network-online.target

[Service]
Type=simple
WorkingDirectory=%h
ExecStart="%h/.local/bin/milod" -addr 0.0.0.0:8787
Environment="PATH=%h/.local/bin:%h/.cargo/bin:%h/.bun/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
Restart=on-failure
RestartSec=2

[Install]
WantedBy=default.target
EOF

# Stop any unmanaged standalone milod instance before starting the systemd user service
if [ -f "$HOME/.milo/milod.pid" ]; then
    OLD_PID="$(tr -cd '0-9' < "$HOME/.milo/milod.pid" || true)"
    if [ -n "$OLD_PID" ] && [ -r "/proc/$OLD_PID/comm" ] && [ "$(cat "/proc/$OLD_PID/comm" 2>/dev/null)" = "milod" ]; then
        kill "$OLD_PID" 2>/dev/null || true
        sleep 0.5
    fi
fi

if systemctl --user daemon-reload 2>/dev/null; then
    systemctl --user enable --now milod.service || true
    systemctl --user restart milod.service || true
    if systemctl --user is-active --quiet milod.service; then
        echo "    systemd --user milod.service is active."
    else
        echo "    WARNING: milod.service did not report active; inspect with: journalctl --user -u milod.service -n 50" >&2
    fi
else
    echo "    NOTE: systemd user session unavailable in this shell; milo-desktop will auto-launch milod on startup."
fi

echo "==> [5/5] Installing desktop entry and milo:// URI handler..."
cat > "$HOME/.local/share/applications/com.nexusai.milo.desktop.desktop" <<EOF
[Desktop Entry]
Name=Milo
GenericName=Milo AI Workspace
Comment=Milo Native AI Desktop Client (Rust + GTK4)
Exec="$HOME/.local/bin/milo-desktop" %u
Icon=com.nexusai.milo.desktop
Terminal=false
Type=Application
Categories=Development;Utility;Network;
StartupWMClass=com.nexusai.milo.desktop
MimeType=x-scheme-handler/milo;
Keywords=AI;Milo;Chat;Agent;Codex;Claude;
EOF

update-desktop-database "$HOME/.local/share/applications" 2>/dev/null || true
xdg-mime default com.nexusai.milo.desktop.desktop x-scheme-handler/milo 2>/dev/null || true

echo "==> Milo Desktop installed successfully!"
echo "    Binary : $HOME/.local/bin/milo-desktop"
echo "    Daemon : $HOME/.local/bin/milod (systemd --user milod.service)"
echo "    CLI    : $HOME/.local/bin/milo"
echo "    Desktop: $HOME/.local/share/applications/com.nexusai.milo.desktop.desktop"
