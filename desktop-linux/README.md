# Milo Desktop for Linux (Rust + GTK4 Native)

Native high-performance Linux desktop client for **Milo**, written in **Rust** with **GTK 4 (Vulkan/Wayland)**, **Cairo**, **Pango**, and **Tokio**, paired with the native Go `milod` orchestration daemon (`linux/amd64`).

## Architecture

- **Language & Rendering**: Compiled native x86_64 Rust (`rustc 1.100`, `--release`, LTO) + GTK 4.22 (Vulkan GSK renderer on Wayland, native IBus/Rime Chinese IME, native `xdg-desktop-portal` file pickers).
- **End-to-End Encryption (Fail-Closed)**: Pure-Rust Noise_NK-v2 (`X25519` + `HMAC/HKDF-SHA256` + `ChaCha20-Poly1305` directional counter frames + 64-packet sliding-window replay protection + pinned host public key verification), bit-exact with `daemon/internal/crypto/session.go`.
- **Real-Time Streaming**: 24 ms causal chunk coalescing (`thinkingChunk -> messageChunk -> botThinkingChunk -> botBubbleChunk`) with O(1) in-place label streaming and automatic `sync.snapshot` gap recovery.
- **Visual System**: Exact **Porcelain Light / Obsidian Dark** Quiet Luxury palette (`MiloTheme`), 8 theme color presets + custom hex, 66 custom Cairo Lucide vector icons, provider brand logos, 50 Grokbot geometric animal mascots, Cairo QR code pairing, and full native Markdown rendering.

## Build & Install (Ubuntu 24.04 / 26.04)

```bash
sudo apt-get install -y libgtk-4-dev pkg-config build-essential
./scripts/install_ubuntu.sh
```

Installed paths:
- Binary: `~/.local/bin/milo-desktop`
- Daemon & CLI: `~/.local/bin/milod`, `~/.local/bin/milo`
- Systemd user service: `~/.config/systemd/user/milod.service`
- Launcher & `milo://` handler: `~/.local/share/applications/com.nexusai.milo.desktop.desktop`
- Icons: `~/.local/share/icons/hicolor/{64,128,256,512}x.../apps/com.nexusai.milo.desktop.png`
