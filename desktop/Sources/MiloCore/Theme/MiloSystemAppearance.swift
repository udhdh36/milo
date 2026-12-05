import AppKit
import CoreFoundation
import Foundation

/// Monitors the real macOS system appearance (Light / Dark / Auto) without being
/// affected by SwiftUI `.preferredColorScheme` or per-window `NSAppearance` overrides.
@MainActor
public final class MiloSystemAppearanceMonitor {
    private let onChange: @MainActor (Bool) -> Void
    private var distributedObserver: NSObjectProtocol?
    private var appActiveObserver: NSObjectProtocol?
    private var effectiveAppearanceObservation: NSKeyValueObservation?
    private var delayedRefreshWorkItem: DispatchWorkItem?
    private var settleRefreshWorkItem: DispatchWorkItem?
    private var lastReportedDark: Bool?

    public init(onChange: @escaping @MainActor (Bool) -> Void) {
        self.onChange = onChange
    }

    /// Reads the current macOS system appearance.
    /// When `NSApp.appearance == nil`, `NSApp.effectiveAppearance` reflects live OS Light/Dark/Auto state;
    /// otherwise falls back to the OS-global `AppleInterfaceStyle` preference domain.
    public static func detectSystemDarkMode() -> Bool {
        if let app = NSApp, app.appearance == nil {
            let best = app.effectiveAppearance.bestMatch(from: [.darkAqua, .aqua])
            return best == .darkAqua
        }
        return detectGlobalDomainDarkMode()
    }

    /// Reads OS-global `AppleInterfaceStyle` directly from `kCFPreferencesAnyApplication`,
    /// completely unaffected by app-level or window-level `NSAppearance` overrides.
    public static func detectGlobalDomainDarkMode() -> Bool {
        CFPreferencesAppSynchronize(kCFPreferencesAnyApplication)
        if let raw = CFPreferencesCopyAppValue("AppleInterfaceStyle" as CFString, kCFPreferencesAnyApplication) as? String {
            return raw.caseInsensitiveCompare("Dark") == .orderedSame
        }
        return false
    }

    public func start() {
        stop()
        emitCurrent(force: true)

        distributedObserver = DistributedNotificationCenter.default().addObserver(
            forName: NSNotification.Name("AppleInterfaceThemeChangedNotification"),
            object: nil,
            queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.handleSystemAppearanceNotification()
            }
        }

        appActiveObserver = NotificationCenter.default.addObserver(
            forName: NSApplication.didBecomeActiveNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.refreshNow(force: false)
            }
        }

        installEffectiveAppearanceObserverIfAvailable()
    }

    public func installEffectiveAppearanceObserverIfAvailable() {
        guard effectiveAppearanceObservation == nil, let app = NSApp else { return }
        effectiveAppearanceObservation = app.observe(\.effectiveAppearance, options: [.new]) { [weak self] _, _ in
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    guard let self, let liveApp = NSApp, liveApp.appearance == nil else { return }
                    let isDark = liveApp.effectiveAppearance.bestMatch(from: [.darkAqua, .aqua]) == .darkAqua
                    self.report(isDark, force: false)
                }
            }
        }
    }

    public func refreshNow(force: Bool = false) {
        installEffectiveAppearanceObserverIfAvailable()
        emitCurrent(force: force)
    }

    public func stop() {
        delayedRefreshWorkItem?.cancel()
        delayedRefreshWorkItem = nil
        settleRefreshWorkItem?.cancel()
        settleRefreshWorkItem = nil
        if let distributedObserver {
            DistributedNotificationCenter.default().removeObserver(distributedObserver)
            self.distributedObserver = nil
        }
        if let appActiveObserver {
            NotificationCenter.default.removeObserver(appActiveObserver)
            self.appActiveObserver = nil
        }
        effectiveAppearanceObservation?.invalidate()
        effectiveAppearanceObservation = nil
    }

    private func handleSystemAppearanceNotification() {
        emitCurrent(force: false)
        delayedRefreshWorkItem?.cancel()
        settleRefreshWorkItem?.cancel()
        let item = DispatchWorkItem { [weak self] in
            MainActor.assumeIsolated {
                self?.emitCurrent(force: false)
            }
        }
        delayedRefreshWorkItem = item
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.08, execute: item)
        let settleItem = DispatchWorkItem { [weak self] in
            MainActor.assumeIsolated {
                self?.emitCurrent(force: false)
            }
        }
        settleRefreshWorkItem = settleItem
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.25, execute: settleItem)
    }

    private func emitCurrent(force: Bool) {
        report(Self.detectSystemDarkMode(), force: force)
    }

    private func report(_ isDark: Bool, force: Bool) {
        if force || lastReportedDark != isDark {
            lastReportedDark = isDark
            onChange(isDark)
        }
    }
}
