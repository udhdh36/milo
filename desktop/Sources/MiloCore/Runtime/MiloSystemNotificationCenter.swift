import AppKit
import Foundation
@preconcurrency import UserNotifications

/// Bridges macOS UNUserNotificationCenter with sender-attributed notifications and click routing.
/// Automatically no-ops when executed outside a bundled `.app` (e.g. `swift test`).
@MainActor
public final class MiloSystemNotificationCenter: NSObject, UNUserNotificationCenterDelegate {
    public static let shared = MiloSystemNotificationCenter()

    private var onActivateTarget: ((NotificationNavigationTarget) -> Void)?
    private var isConfigured = false

    private static var isBundledApp: Bool {
        Bundle.main.bundleURL.pathExtension.lowercased() == "app" &&
            !(Bundle.main.bundleIdentifier?.isEmpty ?? true)
    }

    public func configure(onActivate: @escaping @MainActor (NotificationNavigationTarget) -> Void) {
        onActivateTarget = onActivate
        guard Self.isBundledApp else { return }
        let center = UNUserNotificationCenter.current()
        center.delegate = self
        if !isConfigured {
            isConfigured = true
            Self.requestAuthorizationOffMain()
        }
    }

    public func post(
        identifier: String,
        title: String,
        subtitle: String = "",
        body: String,
        target: NotificationNavigationTarget
    ) {
        guard Self.isBundledApp else { return }
        let content = UNMutableNotificationContent()
        content.title = title
        if !subtitle.isEmpty {
            content.subtitle = subtitle
        }
        content.body = body
        content.sound = .default
        content.threadIdentifier = identifier
        content.userInfo = [
            "targetType": target.targetType,
            "targetId": target.targetId,
            "topicId": target.topicId,
            "sideChatId": target.sideChatId,
            "bubbleId": target.bubbleId,
            "senderId": target.senderId,
            "kind": target.kind,
        ]
        let req = UNNotificationRequest(identifier: identifier, content: content, trigger: nil)
        Self.addNotificationRequestOffMain(req)
    }

    public func removeDelivered(identifier: String) {
        guard Self.isBundledApp, !identifier.isEmpty else { return }
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: [identifier])
    }

    public func removeDeliveredWithPrefix(_ prefix: String) {
        guard Self.isBundledApp, !prefix.isEmpty else { return }
        Self.removeDeliveredWithPrefixOffMain(prefix)
    }

    private nonisolated static func requestAuthorizationOffMain() {
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge]) { _, _ in }
    }

    private nonisolated static func addNotificationRequestOffMain(_ req: UNNotificationRequest) {
        UNUserNotificationCenter.current().add(req) { _ in }
    }

    private nonisolated static func removeDeliveredWithPrefixOffMain(_ prefix: String) {
        let center = UNUserNotificationCenter.current()
        center.getDeliveredNotifications { list in
            let ids = list.map(\.request.identifier).filter { $0.hasPrefix(prefix) }
            if !ids.isEmpty {
                center.removeDeliveredNotifications(withIdentifiers: ids)
            }
        }
    }

    public nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping () -> Void
    ) {
        let info = response.notification.request.content.userInfo
        let target = NotificationNavigationTarget(
            targetType: (info["targetType"] as? String) ?? "",
            targetId: (info["targetId"] as? String) ?? "",
            topicId: (info["topicId"] as? String) ?? "",
            sideChatId: (info["sideChatId"] as? String) ?? "",
            bubbleId: (info["bubbleId"] as? String) ?? "",
            senderId: (info["senderId"] as? String) ?? "",
            kind: (info["kind"] as? String) ?? ""
        )
        Task { @MainActor in
            NSApplication.shared.activate(ignoringOtherApps: true)
            if target.isNavigable {
                self.onActivateTarget?(target)
            }
        }
        completionHandler()
    }

    public nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification,
        withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
    ) {
        completionHandler([.banner, .sound, .list])
    }
}
