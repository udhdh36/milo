import AppKit
import Foundation
import MiloCore
import SwiftUI

@main
enum MiloLauncher {
    @MainActor
    static func main() {
        if CommandLine.arguments.count >= 3, CommandLine.arguments[1] == "--export-iconset" {
            let dir = URL(fileURLWithPath: CommandLine.arguments[2], isDirectory: true)
            do {
                try MiloIconExporter.exportIconset(to: dir)
                Foundation.exit(0)
            } catch {
                fputs("Failed to export iconset: \(error)\n", stderr)
                Foundation.exit(1)
            }
        }
        if CommandLine.arguments.count >= 3, CommandLine.arguments[1] == "--export-icon-bundle" {
            let bundleURL = URL(fileURLWithPath: CommandLine.arguments[2], isDirectory: true)
            do {
                try MiloAppIcon.exportIconComposerBundle(to: bundleURL, pixelSize: 1024)
                Foundation.exit(0)
            } catch {
                fputs("Failed to export icon bundle: \(error)\n", stderr)
                Foundation.exit(1)
            }
        }
        MiloMacApp.main()
    }
}

private enum MiloIconExporter {
    static func exportIconset(to dir: URL) throws {
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let entries: [(String, Int)] = [
            ("icon_16x16.png", 16),
            ("icon_16x16@2x.png", 32),
            ("icon_32x32.png", 32),
            ("icon_32x32@2x.png", 64),
            ("icon_128x128.png", 128),
            ("icon_128x128@2x.png", 256),
            ("icon_256x256.png", 256),
            ("icon_256x256@2x.png", 512),
            ("icon_512x512.png", 512),
            ("icon_512x512@2x.png", 1024)
        ]
        for (name, px) in entries {
            guard let data = MiloAppIcon.makePNGData(pixelSize: px, includeSquircleBackground: true) else {
                continue
            }
            try data.write(to: dir.appendingPathComponent(name), options: .atomic)
        }
    }
}

private final class MiloAppDelegate: NSObject, NSApplicationDelegate {
    weak var store: AppStore?
    private var didResignActive = false

    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApplication.shared.setActivationPolicy(.regular)
        let isDark = store?.effectiveIsDark ?? MiloSystemAppearanceMonitor.detectSystemDarkMode()
        MiloAppIcon.syncRuntimeDockIcon(isDark: isDark)
        store?.syncApplicationAppearance()
        NSApplication.shared.activate(ignoringOtherApps: true)
    }

    func applicationDidResignActive(_ notification: Notification) {
        didResignActive = true
        store?.setAppActive(false)
    }

    func applicationDidBecomeActive(_ notification: Notification) {
        store?.setAppActive(true)
        store?.refreshSystemAppearanceIfLive()
        if didResignActive {
            didResignActive = false
            store?.bumpEmptyGreetingRefresh()
        }
    }

    func applicationWillTerminate(_ notification: Notification) {
        store?.flushPersistenceNow()
        MiloDaemonSupervisor.shared.terminateIfOwned()
    }
}

private struct WindowConfigurator: NSViewRepresentable {
    let backgroundHex: String
    let isDark: Bool

    final class Coordinator {
        var configuredWindowNumber: Int?
        var lastAppliedIsDark: Bool?
        var lastAppliedBgHex: String?
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeNSView(context: Context) -> NSView {
        let view = NSView()
        configureWindowIfNeeded(for: view, coordinator: context.coordinator)
        return view
    }

    func updateNSView(_ nsView: NSView, context: Context) {
        let coord = context.coordinator
        if let win = nsView.window,
           coord.configuredWindowNumber == win.windowNumber,
           coord.lastAppliedIsDark == isDark,
           coord.lastAppliedBgHex == backgroundHex {
            return
        }
        configureWindowIfNeeded(for: nsView, coordinator: coord)
    }

    private func configureWindowIfNeeded(for view: NSView, coordinator: Coordinator) {
        let bgHex = backgroundHex
        let dark = isDark
        DispatchQueue.main.async {
            guard let window = view.window else { return }
            let winNum = window.windowNumber
            let themeChanged = (coordinator.lastAppliedIsDark != dark) || (coordinator.lastAppliedBgHex != bgHex)
            let windowChanged = (coordinator.configuredWindowNumber != winNum)
            guard themeChanged || windowChanged else { return }

            if themeChanged {
                coordinator.lastAppliedIsDark = dark
                coordinator.lastAppliedBgHex = bgHex
                window.backgroundColor = NSColor(MiloPalette.forDark(dark).bgChat)
                window.appearance = NSAppearance(named: dark ? .darkAqua : .aqua)
            }
            if windowChanged {
                coordinator.configuredWindowNumber = winNum
                window.titleVisibility = .hidden
                window.titlebarAppearsTransparent = true
                window.isMovableByWindowBackground = false
                window.contentView?.wantsLayer = true
                window.contentView?.layerContentsRedrawPolicy = .onSetNeedsDisplay
                MiloScrollActivityTracker.shared.ensureInstalled()
            }
        }
    }
}

struct MiloMacApp: App {
    @NSApplicationDelegateAdaptor(MiloAppDelegate.self) private var appDelegate
    @State private var store: AppStore

    init() {
        let initializedStore = AppStore()
        _store = State(initialValue: initializedStore)
    }

    var body: some Scene {
        WindowGroup("Milo") {
            let isDark = store.effectiveIsDark
            let bgHex = store.resolvedPalette.bgChatHex
            MiloRootView(store: store)
                .background(WindowConfigurator(backgroundHex: bgHex, isDark: isDark))
                .onAppear {
                    appDelegate.store = store
                    store.syncApplicationAppearance()
                    store.setAppActive(NSApplication.shared.isActive)
                    MiloSystemNotificationCenter.shared.configure { target in
                        _ = store.openNotificationTarget(target)
                    }
                }
                .onOpenURL { url in
                    store.handleIncomingDeepLink(url)
                }
        }
        .windowStyle(.hiddenTitleBar)
        .defaultSize(width: 1340, height: 860)
        .commands {
            let isEn = store.effectiveLanguage.isEnglish
            CommandGroup(replacing: .newItem) {
                Button(isEn ? "New Chat Thread" : "新建对话线程") {
                    store.openOrReuseBlankStandaloneSession()
                }
                .keyboardShortcut("n", modifiers: .command)
            }
            CommandGroup(after: .sidebar) {
                Button(isEn ? "Toggle Sidebar" : "切换侧边栏") {
                    store.toggleSidebar()
                }
                .keyboardShortcut("b", modifiers: .command)

                Button(isEn ? "Toggle Right Inspector" : "切换右侧检查器") {
                    store.toggleRightPane(nil)
                }
                .keyboardShortcut("/", modifiers: .command)

                Button(isEn ? "Global Search" : "全局搜索") {
                    store.setSearchModalOpen(true)
                }
                .keyboardShortcut("k", modifiers: .command)

                Button(isEn ? "Find in Conversation" : "查找当前会话") {
                    store.chatSearchFocusRequestSeq += 1
                }
                .keyboardShortcut("f", modifiers: .command)

                Divider()

                Button(isEn ? "Switch to Chat" : "切换到会话") {
                    store.selectDockItem(SeedData.coreChatId)
                }
                .keyboardShortcut("1", modifiers: .command)

                Button(isEn ? "Switch to Bot" : "切换到 Bot") {
                    store.selectDockItem(SeedData.coreBotId)
                }
                .keyboardShortcut("2", modifiers: .command)

                Button(isEn ? "Switch to Panel" : "切换到面板") {
                    store.selectDockItem(SeedData.corePanelId)
                }
                .keyboardShortcut("3", modifiers: .command)

                Divider()

                Button(isEn ? "Previous Session" : "后退会话") {
                    store.goBackSession()
                }
                .keyboardShortcut("[", modifiers: .command)
                .disabled(!store.canGoBackSession)

                Button(isEn ? "Next Session" : "前进会话") {
                    store.goForwardSession()
                }
                .keyboardShortcut("]", modifiers: .command)
                .disabled(!store.canGoForwardSession)
            }
            CommandGroup(replacing: .appSettings) {
                Button(isEn ? "Preferences…" : "偏好设置…") {
                    store.openSettings(.APPEARANCE)
                }
                .keyboardShortcut(",", modifiers: .command)
            }
        }
    }
}
