#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
REPO_ROOT="$(cd "$ROOT_DIR/.." && pwd)"
APP_NAME="Milo"
EXEC_NAME="MiloMac"
BUNDLE_DIR="$ROOT_DIR/build/${APP_NAME}.app"
ICONSET_DIR="$ROOT_DIR/build/AppIcon.iconset"
ICON_BUNDLE_DIR="$ROOT_DIR/build/AppIcon.icon"
PARTIAL_PLIST="$ROOT_DIR/build/assetcatalog_generated_info.plist"
SCRATCH_DIR="${MILO_SCRATCH_PATH:-${TMPDIR:-/tmp}/milo-desktop-build}"

GO_BIN="${GO_BIN:-$(command -v go || true)}"
if [ -z "$GO_BIN" ] && [ -x "/opt/homebrew/bin/go" ]; then
    GO_BIN="/opt/homebrew/bin/go"
fi
if [ -n "$GO_BIN" ] && [ -d "$REPO_ROOT/daemon" ]; then
    mkdir -p "$REPO_ROOT/daemon/bin"
    MILOD_LDFLAGS="-s -w"
    if [ -n "${MILO_DEFAULT_RELAY:-}" ]; then
        MILOD_LDFLAGS="${MILOD_LDFLAGS} -X main.defaultRelayURL=${MILO_DEFAULT_RELAY}"
    fi
    TS_OMIT_TAGS="ts_omit_aws,ts_omit_bird,ts_omit_completion,ts_omit_dbus,ts_omit_drive,ts_omit_kube,ts_omit_logtail,ts_omit_ssh,ts_omit_synology,ts_omit_systray,ts_omit_taildrop,ts_omit_tpm,ts_omit_wakeonlan,ts_omit_webclient"
    (cd "$REPO_ROOT/daemon" && \
        "$GO_BIN" build -tags "$TS_OMIT_TAGS" -trimpath -ldflags="$MILOD_LDFLAGS" -o bin/milod ./cmd/milod && \
        "$GO_BIN" build -trimpath -ldflags="-s -w" -o bin/milo ./cmd/milo)
    if [ "${MILO_INSTALL_LOCAL_BIN:-0}" = "1" ]; then
        mkdir -p "$HOME/.local/bin"
        cp "$REPO_ROOT/daemon/bin/milod" "$HOME/.local/bin/milod"
        cp "$REPO_ROOT/daemon/bin/milo" "$HOME/.local/bin/milo"
    fi
fi

cd "$ROOT_DIR"
swift build -c release --scratch-path "$SCRATCH_DIR" --product "$EXEC_NAME"

BIN_PATH="$(swift build -c release --scratch-path "$SCRATCH_DIR" --show-bin-path)/$EXEC_NAME"
rm -rf "$BUNDLE_DIR" "$ICONSET_DIR" "$ICON_BUNDLE_DIR" "$PARTIAL_PLIST"
mkdir -p "$BUNDLE_DIR/Contents/MacOS" "$BUNDLE_DIR/Contents/Resources"
cp "$BIN_PATH" "$BUNDLE_DIR/Contents/MacOS/$EXEC_NAME"
if [ -x "$REPO_ROOT/daemon/bin/milod" ]; then
    cp "$REPO_ROOT/daemon/bin/milod" "$BUNDLE_DIR/Contents/MacOS/milod"
    cp "$REPO_ROOT/daemon/bin/milo" "$BUNDLE_DIR/Contents/MacOS/milo"
fi

# Generate native macOS Light/Dark/Tinted Liquid Glass Assets.car + AppIcon.icns fallback
if xcrun --find actool >/dev/null 2>&1; then
    if "$BIN_PATH" --export-icon-bundle "$ICON_BUNDLE_DIR"; then
        xcrun actool "$ICON_BUNDLE_DIR" \
            --compile "$BUNDLE_DIR/Contents/Resources" \
            --output-format human-readable-text \
            --notices --warnings --errors \
            --output-partial-info-plist "$PARTIAL_PLIST" \
            --app-icon AppIcon \
            --include-all-app-icons \
            --enable-on-demand-resources NO \
            --development-region zh_CN \
            --target-device mac \
            --minimum-deployment-target 14.0 \
            --platform macosx || true
    fi
    rm -rf "$ICON_BUNDLE_DIR" "$PARTIAL_PLIST"
fi
if [ ! -f "$BUNDLE_DIR/Contents/Resources/AppIcon.icns" ]; then
    "$BIN_PATH" --export-iconset "$ICONSET_DIR"
    /usr/bin/iconutil -c icns "$ICONSET_DIR" -o "$BUNDLE_DIR/Contents/Resources/AppIcon.icns"
    rm -rf "$ICONSET_DIR"
fi

cat > "$BUNDLE_DIR/Contents/Info.plist" << 'PLIST'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleDevelopmentRegion</key>
    <string>zh_CN</string>
    <key>CFBundleExecutable</key>
    <string>MiloMac</string>
    <key>CFBundleIconFile</key>
    <string>AppIcon</string>
    <key>CFBundleIconName</key>
    <string>AppIcon</string>
    <key>CFBundleIdentifier</key>
    <string>com.nexusai.milo.desktop</string>
    <key>CFBundleInfoDictionaryVersion</key>
    <string>6.0</string>
    <key>CFBundleName</key>
    <string>Milo</string>
    <key>CFBundlePackageType</key>
    <string>APPL</string>
    <key>CFBundleShortVersionString</key>
    <string>2.35.22</string>
    <key>CFBundleVersion</key>
    <string>93</string>
    <key>LSMinimumSystemVersion</key>
    <string>14.0</string>
    <key>NSLocalNetworkUsageDescription</key>
    <string>Milo 需要访问局域网以发现并与本机或周边宿主机建立端到端加密协同</string>
    <key>NSMicrophoneUsageDescription</key>
    <string>Milo 需要使用麦克风进行系统听写与实时双工语音协作</string>
    <key>NSSpeechRecognitionUsageDescription</key>
    <string>Milo 需要语音识别权限将口述指令转为文本发送给助手</string>
    <key>NSHighResolutionCapable</key>
    <true/>
    <key>NSSupportsAutomaticGraphicsSwitching</key>
    <true/>
    <key>CFBundleURLTypes</key>
    <array>
        <dict>
            <key>CFBundleURLName</key>
            <string>com.nexusai.milo.pair</string>
            <key>CFBundleURLSchemes</key>
            <array>
                <string>milo</string>
            </array>
        </dict>
    </array>
    <key>NSAppTransportSecurity</key>
    <dict>
        <key>NSAllowsArbitraryLoads</key>
        <true/>
        <key>NSAllowsLocalNetworking</key>
        <true/>
    </dict>
</dict>
</plist>
PLIST

if [ -f "$BUNDLE_DIR/Contents/MacOS/milod" ]; then
    codesign --force --sign - "$BUNDLE_DIR/Contents/MacOS/milod"
fi
if [ -f "$BUNDLE_DIR/Contents/MacOS/milo" ]; then
    codesign --force --sign - "$BUNDLE_DIR/Contents/MacOS/milo"
fi
codesign --force --identifier "com.nexusai.milo.desktop" --sign - "$BUNDLE_DIR"
touch "$BUNDLE_DIR"
/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister -f "$BUNDLE_DIR" || true
echo "Built $BUNDLE_DIR with Light/Dark Assets.car and AppIcon.icns successfully."
