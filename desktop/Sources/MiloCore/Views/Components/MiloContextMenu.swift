import Foundation
import SwiftUI
#if canImport(AppKit)
import AppKit
#endif

// MARK: - Codex-Style Context Menu Data Model

public enum MiloContextMenuEntry: Identifiable {
    case item(
        id: String,
        title: String,
        icon: MiloIcon? = nil,
        shortcutHint: String? = nil,
        shortcutKey: Character? = nil,
        isSelected: Bool = false,
        isDestructive: Bool = false,
        action: () -> Void
    )
    case submenu(
        id: String,
        title: String,
        icon: MiloIcon? = nil,
        children: [MiloContextMenuEntry]
    )
    case divider(id: String)

    public var id: String {
        switch self {
        case let .item(id, _, _, _, _, _, _, _): return id
        case let .submenu(id, _, _, _): return id
        case let .divider(id): return id
        }
    }
}

// MARK: - Pure SwiftUI Menu Card (Renderable on-screen & in ImageRenderer snapshots)

public struct MiloContextMenuCardView: View {
    @Environment(\.miloPalette) private var palette
    public let entries: [MiloContextMenuEntry]
    public var width: CGFloat
    public var activeSubmenuId: String?
    public var highlightedEntryId: String?
    public var onHoverSubmenu: ((String, CGFloat, [MiloContextMenuEntry]) -> Void)?
    public var onHoverRegularItem: (() -> Void)?
    public var onSelectAction: ((@escaping () -> Void) -> Void)?

    public init(
        entries: [MiloContextMenuEntry],
        width: CGFloat = 214,
        activeSubmenuId: String? = nil,
        highlightedEntryId: String? = nil,
        onHoverSubmenu: ((String, CGFloat, [MiloContextMenuEntry]) -> Void)? = nil,
        onHoverRegularItem: (() -> Void)? = nil,
        onSelectAction: ((@escaping () -> Void) -> Void)? = nil
    ) {
        self.entries = entries
        self.width = width
        self.activeSubmenuId = activeSubmenuId
        self.highlightedEntryId = highlightedEntryId
        self.onHoverSubmenu = onHoverSubmenu
        self.onHoverRegularItem = onHoverRegularItem
        self.onSelectAction = onSelectAction
    }

    private var surfaceColor: Color {
        palette.isDark ? palette.bgElevated : palette.bgSurface
    }

    private var borderColor: Color {
        palette.isDark ? Color.white.opacity(0.13) : Color.black.opacity(0.10)
    }

    private var dividerColor: Color {
        palette.isDark ? Color.white.opacity(0.10) : Color.black.opacity(0.08)
    }

    public var body: some View {
        let rowsContent = VStack(alignment: .leading, spacing: 1) {
            ForEach(entries) { entry in
                switch entry {
                case let .item(id, title, icon, shortcutHint, _, isSelected, isDestructive, action):
                    MiloContextMenuItemRow(
                        title: title,
                        icon: icon,
                        shortcutHint: shortcutHint,
                        isSelected: isSelected,
                        isDestructive: isDestructive,
                        isSubmenu: false,
                        forceHighlight: highlightedEntryId == id,
                        onHoverChanged: { hovered in
                            if hovered { onHoverRegularItem?() }
                        },
                        onTap: {
                            if let onSelectAction {
                                onSelectAction(action)
                            } else {
                                action()
                            }
                        }
                    )

                case let .submenu(subId, title, icon, children):
                    MiloContextMenuSubmenuRow(
                        submenuId: subId,
                        title: title,
                        icon: icon,
                        isOpen: activeSubmenuId == subId || highlightedEntryId == subId,
                        onActivateSubmenu: { rowTopY in
                            onHoverSubmenu?(subId, rowTopY, children)
                        }
                    )

                case .divider:
                    Rectangle()
                        .fill(dividerColor)
                        .frame(height: 1)
                        .padding(.vertical, 4)
                }
            }
        }
        .padding(.vertical, 5)
        .frame(width: width)

        Group {
            if entries.count > 14 {
                ScrollView(.vertical, showsIndicators: true) {
                    rowsContent
                }
                .frame(maxHeight: 460)
            } else {
                rowsContent
            }
        }
        .coordinateSpace(name: "miloMenuCardSpace")
        .background(surfaceColor, in: RoundedRectangle(cornerRadius: 12, style: .circular))
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .circular)
                .stroke(borderColor, lineWidth: 1)
        )
    }
}

private struct MiloContextMenuItemRow: View {
    @Environment(\.miloPalette) private var palette
    let title: String
    let icon: MiloIcon?
    let shortcutHint: String?
    let isSelected: Bool
    let isDestructive: Bool
    let isSubmenu: Bool
    let forceHighlight: Bool
    let onHoverChanged: (Bool) -> Void
    let onTap: () -> Void

    @State private var isHovered = false

    private var highlighted: Bool { isHovered || forceHighlight }

    var body: some View {
        let labelColor: Color = isDestructive ? palette.danger : palette.textPrimary
        let iconColor: Color = isDestructive
            ? palette.danger
            : (highlighted ? palette.textPrimary : palette.textSecondary)
        let hoverBg: Color = isDestructive
            ? palette.dangerSoft
            : (palette.isDark ? Color.white.opacity(0.10) : Color.black.opacity(0.06))

        Button(action: onTap) {
            HStack(spacing: 10) {
                if let icon {
                    MiloIconView(icon, size: 15)
                        .foregroundStyle(iconColor)
                        .frame(width: 16, height: 16)
                }
                Text(title)
                    .font(.system(size: MiloTypography.base, weight: .regular))
                    .foregroundStyle(labelColor)
                    .lineLimit(1)
                Spacer(minLength: 10)
                if isSelected {
                    MiloIconView(.CHECK, size: 14)
                        .foregroundStyle(labelColor)
                } else if let shortcutHint {
                    Text(shortcutHint)
                        .font(.system(size: MiloTypography.sm, weight: .medium))
                        .foregroundStyle(isDestructive ? palette.danger.opacity(0.8) : palette.textMuted)
                } else if isSubmenu {
                    MiloIconView(.CHEVRON_RIGHT, size: 14)
                        .foregroundStyle(palette.textMuted)
                }
            }
            .padding(.horizontal, 9)
            .frame(height: 31)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(
                highlighted ? hoverBg : Color.clear,
                in: RoundedRectangle(cornerRadius: 7, style: .circular)
            )
            .padding(.horizontal, 5)
        }
        .buttonStyle(.miloRow)
        .onHover { hovering in
            isHovered = hovering
            onHoverChanged(hovering)
        }
    }
}

private struct MiloContextMenuSubmenuRow: View {
    let submenuId: String
    let title: String
    let icon: MiloIcon?
    let isOpen: Bool
    let onActivateSubmenu: (CGFloat) -> Void

    @State private var rowTopY: CGFloat = 0

    var body: some View {
        MiloContextMenuItemRow(
            title: title,
            icon: icon,
            shortcutHint: nil,
            isSelected: false,
            isDestructive: false,
            isSubmenu: true,
            forceHighlight: isOpen,
            onHoverChanged: { hovered in
                if hovered {
                    onActivateSubmenu(rowTopY)
                }
            },
            onTap: {
                onActivateSubmenu(rowTopY)
            }
        )
        .background(
            GeometryReader { geo in
                Color.clear
                    .onAppear {
                        rowTopY = geo.frame(in: .named("miloMenuCardSpace")).minY
                    }
                    .onChange(of: geo.frame(in: .named("miloMenuCardSpace")).minY) { _, newVal in
                        rowTopY = newVal
                    }
            }
        )
    }
}

#if canImport(AppKit)

// MARK: - Floating AppKit NSPanel Context Menu Controller

private final class MiloFloatingMenuPanel: NSPanel {
    override var canBecomeKey: Bool { false }
    override var canBecomeMain: Bool { false }
}

@MainActor
public final class MiloContextMenuController {
    public static let shared = MiloContextMenuController()

    private var mainPanel: MiloFloatingMenuPanel?
    private var mainHostingView: NSHostingView<AnyView>?
    private var subPanel: MiloFloatingMenuPanel?
    private var subHostingView: NSHostingView<AnyView>?
    private var currentEntries: [MiloContextMenuEntry] = []
    private var currentSubEntries: [MiloContextMenuEntry] = []
    private var activeSubmenuId: String?
    private var highlightedMainId: String?
    private var highlightedSubId: String?
    private var currentPalette: MiloPalette = MiloPalette.forDark(true)
    private var submenuOpenTask: Task<Void, Never>?
    private var submenuCloseTask: Task<Void, Never>?
    private var presentationToken: UInt64 = 0
    private var openedEventTimestamp: TimeInterval = 0

    private var localMouseMonitor: Any?
    private var globalMouseMonitor: Any?
    private var localKeyMonitor: Any?
    private var appDeactivateObserver: NSObjectProtocol?

    private init() {}

    public var isShowing: Bool { mainPanel != nil }
    public var mainPanelFrameForTesting: NSRect? { mainPanel?.frame }

    public func show(
        entries: [MiloContextMenuEntry],
        at screenPoint: NSPoint,
        palette: MiloPalette,
        triggerEvent: NSEvent? = nil
    ) {
        MiloSessionHoverTooltipController.shared.dismiss()
        dismiss()
        guard !entries.isEmpty else { return }

        presentationToken &+= 1
        let token = presentationToken
        openedEventTimestamp = triggerEvent?.timestamp ?? NSApp.currentEvent?.timestamp ?? 0

        currentEntries = entries
        currentPalette = palette
        highlightedMainId = nil
        highlightedSubId = nil

        let panel = makePanel()
        mainPanel = panel
        updateMainPanelContent()

        guard let contentView = panel.contentView else { return }
        contentView.layoutSubtreeIfNeeded()
        let rawSize = contentView.fittingSize
        let size = NSSize(width: max(214, rawSize.width), height: min(468, max(40, rawSize.height)))
        let origin = clampedOrigin(
            preferred: NSPoint(x: screenPoint.x, y: screenPoint.y - size.height),
            size: size,
            anchorPoint: screenPoint
        )
        panel.setFrame(NSRect(origin: origin, size: size), display: true)
        panel.orderFrontRegardless()

        DispatchQueue.main.async { [weak self] in
            guard let self, self.presentationToken == token, self.mainPanel != nil else { return }
            self.installMonitors(for: token)
        }
    }

    public func dismiss() {
        presentationToken &+= 1
        openedEventTimestamp = 0
        submenuOpenTask?.cancel()
        submenuOpenTask = nil
        submenuCloseTask?.cancel()
        submenuCloseTask = nil

        if let subPanel {
            subPanel.orderOut(nil)
            self.subPanel = nil
        }
        if let mainPanel {
            mainPanel.orderOut(nil)
            self.mainPanel = nil
        }
        mainHostingView = nil
        subHostingView = nil
        currentEntries = []
        currentSubEntries = []
        activeSubmenuId = nil
        highlightedMainId = nil
        highlightedSubId = nil
        removeMonitors()
    }

    private func makePanel() -> MiloFloatingMenuPanel {
        let panel = MiloFloatingMenuPanel(
            contentRect: NSRect(x: 0, y: 0, width: 214, height: 120),
            styleMask: [.borderless, .nonactivatingPanel],
            backing: .buffered,
            defer: false
        )
        panel.isOpaque = false
        panel.backgroundColor = .clear
        panel.hasShadow = true
        panel.level = .popUpMenu
        panel.becomesKeyOnlyIfNeeded = true
        panel.worksWhenModal = true
        panel.collectionBehavior = [.transient, .ignoresCycle, .fullScreenAuxiliary]
        return panel
    }

    private func updateMainPanelContent() {
        guard let mainPanel else { return }
        let entriesSnapshot = currentEntries
        let paletteSnapshot = currentPalette
        let subId = activeSubmenuId
        let highlightId = highlightedMainId

        let wrapped = AnyView(
            MiloContextMenuCardView(
                entries: entriesSnapshot,
                width: 214,
                activeSubmenuId: subId,
                highlightedEntryId: highlightId,
                onHoverSubmenu: { [weak self] submenuId, rowTopY, children in
                    self?.scheduleOpenSubmenu(submenuId: submenuId, rowTopY: rowTopY, children: children)
                },
                onHoverRegularItem: { [weak self] in
                    self?.submenuOpenTask?.cancel()
                    self?.scheduleCloseSubmenuIfNeeded()
                },
                onSelectAction: { [weak self] action in
                    self?.dismiss()
                    action()
                }
            )
            .environment(\.miloPalette, paletteSnapshot)
        )

        mainPanel.appearance = NSAppearance(named: paletteSnapshot.isDark ? .darkAqua : .aqua)
        if let existing = mainHostingView {
            existing.rootView = wrapped
        } else {
            let hosting = NSHostingView(rootView: wrapped)
            mainHostingView = hosting
            mainPanel.contentView = hosting
        }
    }

    private func scheduleOpenSubmenu(submenuId: String, rowTopY: CGFloat, children: [MiloContextMenuEntry]) {
        submenuCloseTask?.cancel()
        submenuCloseTask = nil
        if activeSubmenuId == submenuId && subPanel != nil { return }
        submenuOpenTask?.cancel()
        let token = presentationToken
        submenuOpenTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(65))
            guard !Task.isCancelled, let self, self.presentationToken == token else { return }
            self.openSubmenu(submenuId: submenuId, rowTopY: rowTopY, children: children)
        }
    }

    private func openSubmenu(submenuId: String, rowTopY: CGFloat, children: [MiloContextMenuEntry]) {
        submenuOpenTask?.cancel()
        submenuOpenTask = nil
        submenuCloseTask?.cancel()
        submenuCloseTask = nil

        guard let mainPanel, !children.isEmpty else { return }
        if activeSubmenuId == submenuId, subPanel != nil {
            updateSubmenuPanelContent()
            return
        }

        activeSubmenuId = submenuId
        currentSubEntries = children
        highlightedSubId = nil
        updateMainPanelContent()

        let sp = subPanel ?? makePanel()
        subPanel = sp
        updateSubmenuPanelContent()

        guard let contentView = sp.contentView else { return }
        contentView.layoutSubtreeIfNeeded()
        let rawSize = contentView.fittingSize
        let subSize = NSSize(width: max(218, rawSize.width), height: min(468, max(40, rawSize.height)))

        let mainFrame = mainPanel.frame
        let screen = NSScreen.screens.first { $0.frame.contains(mainFrame.origin) } ?? NSScreen.main
        let visible = screen?.visibleFrame.insetBy(dx: 8, dy: 8) ?? NSRect(x: 0, y: 0, width: 1440, height: 900)

        var subX = mainFrame.maxX + 4
        if subX + subSize.width > visible.maxX {
            subX = mainFrame.minX - subSize.width - 4
        }
        let preferredTopY = mainFrame.maxY - rowTopY + 5
        var subY = preferredTopY - subSize.height
        subY = max(visible.minY, min(subY, visible.maxY - subSize.height))

        sp.setFrame(NSRect(x: subX, y: subY, width: subSize.width, height: subSize.height), display: true)
        sp.orderFrontRegardless()
    }

    private func updateSubmenuPanelContent() {
        guard let sp = subPanel else { return }
        let subRoot = AnyView(
            MiloContextMenuCardView(
                entries: currentSubEntries,
                width: 218,
                activeSubmenuId: nil,
                highlightedEntryId: highlightedSubId,
                onHoverSubmenu: nil,
                onHoverRegularItem: { [weak self] in
                    self?.submenuCloseTask?.cancel()
                },
                onSelectAction: { [weak self] action in
                    self?.dismiss()
                    action()
                }
            )
            .environment(\.miloPalette, currentPalette)
        )
        sp.appearance = NSAppearance(named: currentPalette.isDark ? .darkAqua : .aqua)
        if let existing = subHostingView {
            existing.rootView = subRoot
        } else {
            let hosting = NSHostingView(rootView: subRoot)
            subHostingView = hosting
            sp.contentView = hosting
        }
    }

    private func closeSubmenuNow() {
        submenuOpenTask?.cancel()
        submenuOpenTask = nil
        submenuCloseTask?.cancel()
        submenuCloseTask = nil
        subPanel?.orderOut(nil)
        subPanel = nil
        subHostingView = nil
        activeSubmenuId = nil
        highlightedSubId = nil
        currentSubEntries = []
        updateMainPanelContent()
    }

    private func scheduleCloseSubmenuIfNeeded() {
        guard subPanel != nil else { return }
        submenuCloseTask?.cancel()
        submenuCloseTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(90))
            guard !Task.isCancelled, let self else { return }
            let mouse = NSEvent.mouseLocation
            if let subFrame = self.subPanel?.frame.insetBy(dx: -8, dy: -8), subFrame.contains(mouse) {
                return
            }
            self.closeSubmenuNow()
        }
    }

    private func stepHighlight(delta: Int) {
        let inSub = subPanel != nil && !currentSubEntries.isEmpty
        let entries = inSub ? currentSubEntries : currentEntries
        let selectable = entries.compactMap { entry -> String? in
            switch entry {
            case .item(let id, _, _, _, _, _, _, _), .submenu(let id, _, _, _): return id
            case .divider: return nil
            }
        }
        guard !selectable.isEmpty else { return }
        let currentId = inSub ? highlightedSubId : highlightedMainId
        let nextId: String
        if let currentId, let idx = selectable.firstIndex(of: currentId) {
            let nextIdx = (idx + delta + selectable.count) % selectable.count
            nextId = selectable[nextIdx]
        } else {
            nextId = delta >= 0 ? selectable[0] : selectable[selectable.count - 1]
        }
        if inSub {
            highlightedSubId = nextId
            updateSubmenuPanelContent()
        } else {
            highlightedMainId = nextId
            updateMainPanelContent()
        }
    }

    private func activateHighlightedOrSubmenu() {
        if subPanel != nil, let subId = highlightedSubId,
           let entry = currentSubEntries.first(where: { $0.id == subId }),
           case let .item(_, _, _, _, _, _, _, action) = entry {
            dismiss()
            action()
            return
        }
        guard let mainId = highlightedMainId,
              let idx = currentEntries.firstIndex(where: { $0.id == mainId }) else { return }
        switch currentEntries[idx] {
        case let .item(_, _, _, _, _, _, _, action):
            dismiss()
            action()
        case let .submenu(subId, _, _, children):
            let approxY = CGFloat(idx) * 32 + 8
            openSubmenu(submenuId: subId, rowTopY: approxY, children: children)
            if let firstSub = children.first(where: {
                if case .divider = $0 { return false }
                return true
            }) {
                highlightedSubId = firstSub.id
                updateSubmenuPanelContent()
            }
        case .divider:
            break
        }
    }

    private func clampedOrigin(preferred: NSPoint, size: NSSize, anchorPoint: NSPoint) -> NSPoint {
        let screen = NSScreen.screens.first { $0.frame.contains(anchorPoint) } ?? NSScreen.main
        let visible = screen?.visibleFrame.insetBy(dx: 8, dy: 8) ?? NSRect(x: 0, y: 0, width: 1440, height: 900)
        let x = max(visible.minX, min(preferred.x, visible.maxX - size.width))
        let y = max(visible.minY, min(preferred.y, visible.maxY - size.height))
        return NSPoint(x: x, y: y)
    }

    public func shouldDismiss(for event: NSEvent, mouseLocation loc: NSPoint = NSEvent.mouseLocation) -> Bool {
        if openedEventTimestamp > 0 && event.timestamp > 0 && event.timestamp <= openedEventTimestamp + 0.001 {
            return false
        }
        if event.type == .scrollWheel {
            if event.phase == .mayBegin || event.phase == .cancelled || event.phase == .ended {
                return false
            }
            if abs(event.scrollingDeltaX) + abs(event.scrollingDeltaY) < 2.0 {
                return false
            }
        }
        let inMain = mainPanel?.frame.insetBy(dx: -2, dy: -2).contains(loc) ?? false
        let inSub = subPanel?.frame.insetBy(dx: -2, dy: -2).contains(loc) ?? false
        return !inMain && !inSub
    }

    private func installMonitors(for token: UInt64) {
        removeMonitors()

        localMouseMonitor = NSEvent.addLocalMonitorForEvents(
            matching: [.leftMouseDown, .rightMouseDown, .otherMouseDown, .scrollWheel]
        ) { [weak self] event in
            guard let self, self.presentationToken == token else { return event }
            if self.shouldDismiss(for: event) {
                self.dismiss()
            }
            return event
        }

        globalMouseMonitor = NSEvent.addGlobalMonitorForEvents(
            matching: [.leftMouseDown, .rightMouseDown, .otherMouseDown]
        ) { [weak self] event in
            let eventTimestamp = event.timestamp
            Task { @MainActor [weak self] in
                guard let self, self.presentationToken == token else { return }
                if self.openedEventTimestamp == 0 || eventTimestamp == 0 || eventTimestamp > self.openedEventTimestamp + 0.001 {
                    self.dismiss()
                }
            }
        }

        localKeyMonitor = NSEvent.addLocalMonitorForEvents(matching: [.keyDown]) { [weak self] event in
            guard let self, self.presentationToken == token else { return event }
            switch event.keyCode {
            case 53: // Escape
                if self.subPanel != nil {
                    self.closeSubmenuNow()
                } else {
                    self.dismiss()
                }
                return nil
            case 125: // Down arrow
                self.stepHighlight(delta: 1)
                return nil
            case 126: // Up arrow
                self.stepHighlight(delta: -1)
                return nil
            case 124: // Right arrow
                if self.subPanel == nil,
                   let mainId = self.highlightedMainId,
                   let entry = self.currentEntries.first(where: { $0.id == mainId }),
                   case .submenu = entry {
                    self.activateHighlightedOrSubmenu()
                }
                return nil
            case 123: // Left arrow
                if self.subPanel != nil {
                    self.closeSubmenuNow()
                }
                return nil
            case 36, 76: // Return / Enter
                if self.highlightedMainId != nil || self.highlightedSubId != nil {
                    self.activateHighlightedOrSubmenu()
                    return nil
                }
            default:
                break
            }
            let disallowed = event.modifierFlags.intersection([.command, .control, .option])
            if disallowed.isEmpty,
               let ch = event.charactersIgnoringModifiers?.lowercased().first {
                let pool = self.currentSubEntries.isEmpty ? self.currentEntries : (self.currentSubEntries + self.currentEntries)
                for entry in pool {
                    if case let .item(_, _, _, _, shortcutKey, _, _, action) = entry,
                       let sk = shortcutKey,
                       String(sk).lowercased().first == ch {
                        self.dismiss()
                        action()
                        return nil
                    }
                }
            }
            return event
        }

        appDeactivateObserver = NotificationCenter.default.addObserver(
            forName: NSApplication.didResignActiveNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self, self.presentationToken == token else { return }
                self.dismiss()
            }
        }
    }

    private func removeMonitors() {
        if let localMouseMonitor {
            NSEvent.removeMonitor(localMouseMonitor)
            self.localMouseMonitor = nil
        }
        if let globalMouseMonitor {
            NSEvent.removeMonitor(globalMouseMonitor)
            self.globalMouseMonitor = nil
        }
        if let localKeyMonitor {
            NSEvent.removeMonitor(localKeyMonitor)
            self.localKeyMonitor = nil
        }
        if let appDeactivateObserver {
            NotificationCenter.default.removeObserver(appDeactivateObserver)
            self.appDeactivateObserver = nil
        }
    }
}

// MARK: - Shared Right-Click & Hover Geometry Router (On-Demand AppKit Anchor Lookup)

public let miloSidebarCoordinateSpaceName = "miloSidebarCoordinateSpace"

@MainActor
fileprivate final class MiloRowAnchorNSView: NSView {
    let registrationId = UUID()
    var box: MiloContextMenuRowBox

    init(box: MiloContextMenuRowBox) {
        self.box = box
        super.init(frame: .zero)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override var isFlipped: Bool { true }

    override func hitTest(_ point: NSPoint) -> NSView? {
        nil
    }

    override func viewDidMoveToWindow() {
        super.viewDidMoveToWindow()
        if window != nil {
            MiloRightClickRouter.shared.registerAnchor(self)
        } else {
            MiloRightClickRouter.shared.unregisterAnchor(id: registrationId)
        }
    }
}

@MainActor
public final class MiloRightClickRouter {
    public static let shared = MiloRightClickRouter()

    private final class WeakRowAnchorBox {
        weak var view: MiloRowAnchorNSView?
        init(_ view: MiloRowAnchorNSView) { self.view = view }
    }

    private var anchors: [UUID: WeakRowAnchorBox] = [:]
    private var monitor: Any?

    fileprivate func registerAnchor(_ view: MiloRowAnchorNSView) {
        pruneDeadAnchors()
        anchors[view.registrationId] = WeakRowAnchorBox(view)
        ensureMonitor()
    }

    fileprivate func unregisterAnchor(id: UUID) {
        anchors.removeValue(forKey: id)
    }

    private func pruneDeadAnchors() {
        let deadIds = anchors.compactMap { id, box in box.view == nil ? id : nil }
        for id in deadIds {
            anchors.removeValue(forKey: id)
        }
    }

    public func updateViewport(_ rect: CGRect, windowNumber: Int = 0) {}

    private func visibleRectInWindow(for anchorView: MiloRowAnchorNSView, in window: NSWindow) -> NSRect? {
        guard anchorView.window === window,
              !anchorView.isHiddenOrHasHiddenAncestor,
              anchorView.bounds.width > 0,
              anchorView.bounds.height > 0 else {
            return nil
        }
        var rect = anchorView.convert(anchorView.bounds, to: nil)
        if let clipView = anchorView.enclosingScrollView?.contentView,
           clipView.bounds.width > 0,
           clipView.bounds.height > 0 {
            let clipRectInWin = clipView.convert(clipView.bounds, to: nil)
            rect = rect.intersection(clipRectInWin)
        }
        guard !rect.isNull, rect.width > 0, rect.height > 0 else {
            return nil
        }
        return rect
    }

    public func screenRect(forTag tag: String, in window: NSWindow? = nil) -> NSRect? {
        guard !tag.isEmpty else { return nil }
        pruneDeadAnchors()
        if let explicitWindow = window {
            for box in anchors.values {
                guard let view = box.view,
                      view.box.tag == tag,
                      let winRect = visibleRectInWindow(for: view, in: explicitWindow) else {
                    continue
                }
                return explicitWindow.convertToScreen(winRect)
            }
            return nil
        }

        if let preferredWindow = NSApp.keyWindow ?? NSApp.mainWindow {
            for box in anchors.values {
                guard let view = box.view,
                      view.box.tag == tag,
                      let winRect = visibleRectInWindow(for: view, in: preferredWindow) else {
                    continue
                }
                return preferredWindow.convertToScreen(winRect)
            }
        }

        for box in anchors.values {
            guard let view = box.view,
                  view.box.tag == tag,
                  let viewWindow = view.window,
                  viewWindow.isVisible,
                  let winRect = visibleRectInWindow(for: view, in: viewWindow) else {
                continue
            }
            return viewWindow.convertToScreen(winRect)
        }
        return nil
    }

    public func screenRectForSidebarFrame(_ rectInSidebar: CGRect, in window: NSWindow? = nil) -> NSRect? {
        nil
    }

    /// Resolves the exact row anchor at `windowPoint` (in `window` coordinates) for live events & XCTests.
    public func hitTestAnchor(in window: NSWindow, at windowPoint: NSPoint) -> (tag: String, entries: [MiloContextMenuEntry])? {
        guard let matched = matchRow(in: window, at: windowPoint) else {
            return nil
        }
        let entries = matched.box.entriesBuilder()
        guard !entries.isEmpty else {
            return nil
        }
        return (matched.box.tag, entries)
    }

    public func debugAnchorRects(in window: NSWindow) -> [(tag: String, rectInWindow: NSRect)] {
        pruneDeadAnchors()
        return anchors.values.compactMap { box in
            guard let view = box.view,
                  let rect = visibleRectInWindow(for: view, in: window) else {
                return nil
            }
            return (view.box.tag, rect)
        }
        .sorted { $0.rectInWindow.minY > $1.rectInWindow.minY }
    }

    private func matchRow(in window: NSWindow, at windowPoint: NSPoint) -> MiloRowAnchorNSView? {
        pruneDeadAnchors()
        var bestView: MiloRowAnchorNSView?
        var bestArea = CGFloat.greatestFiniteMagnitude

        for box in anchors.values {
            guard let view = box.view,
                  let rect = visibleRectInWindow(for: view, in: window),
                  rect.height <= 80,
                  rect.contains(windowPoint) else {
                continue
            }
            let area = rect.width * rect.height
            if area < bestArea {
                bestArea = area
                bestView = view
            }
        }
        return bestView
    }

    private func ensureMonitor() {
        guard monitor == nil else { return }
        monitor = NSEvent.addLocalMonitorForEvents(matching: [.rightMouseDown, .leftMouseDown]) { [weak self] event in
            guard let self else { return event }
            let isRightClick = event.type == .rightMouseDown
                || (event.type == .leftMouseDown && event.modifierFlags.contains(.control))
            guard isRightClick,
                  let window = event.window,
                  window.attachedSheet == nil else {
                return event
            }

            if let matched = self.matchRow(in: window, at: event.locationInWindow) {
                let entries = matched.box.entriesBuilder()
                if !entries.isEmpty {
                    MiloContextMenuController.shared.show(
                        entries: entries,
                        at: NSEvent.mouseLocation,
                        palette: matched.box.palette,
                        triggerEvent: event
                    )
                    return nil
                }
            }
            return event
        }
    }
}

private struct MiloRowAnchorRepresentable: NSViewRepresentable {
    let box: MiloContextMenuRowBox

    func makeNSView(context: Context) -> MiloRowAnchorNSView {
        MiloRowAnchorNSView(box: box)
    }

    func updateNSView(_ nsView: MiloRowAnchorNSView, context: Context) {
        nsView.box = box
    }

    static func dismantleNSView(_ nsView: MiloRowAnchorNSView, coordinator: ()) {
        MiloRightClickRouter.shared.unregisterAnchor(id: nsView.registrationId)
    }

    func sizeThatFits(_ proposal: ProposedViewSize, nsView: MiloRowAnchorNSView, context: Context) -> CGSize {
        CGSize(width: proposal.width ?? 0, height: proposal.height ?? 0)
    }
}

// MARK: - Finder Helper

@MainActor
public enum MiloWorkspaceLauncher {
    public static func revealProjectInFinder(workspacePath: String, projectName: String, store: AppStore) {
        let fm = FileManager.default
        let expanded = NSString(string: workspacePath).expandingTildeInPath

        if fm.fileExists(atPath: expanded) {
            NSWorkspace.shared.selectFile(nil, inFileViewerRootedAtPath: expanded)
            return
        }

        let cwd = fm.currentDirectoryPath
        if projectName.lowercased().contains("new-app-ai") || projectName.lowercased().contains("milo"),
           fm.fileExists(atPath: cwd) {
            NSWorkspace.shared.selectFile(nil, inFileViewerRootedAtPath: cwd)
            return
        }

        var parentURL = URL(fileURLWithPath: expanded).deletingLastPathComponent()
        while parentURL.path != "/" && !fm.fileExists(atPath: parentURL.path) {
            parentURL = parentURL.deletingLastPathComponent()
        }
        let fallbackPath = fm.fileExists(atPath: parentURL.path) ? parentURL.path : NSHomeDirectory()
        NSWorkspace.shared.selectFile(nil, inFileViewerRootedAtPath: fallbackPath)
        store.showToast(L("本地尚未创建 \(workspacePath)，已在 Finder 打开上级目录", "\(workspacePath) does not exist locally yet; opened parent folder in Finder"))
    }

    public static func copyToClipboard(_ text: String, toastMessage: String, store: AppStore) {
        let pb = NSPasteboard.general
        pb.clearContents()
        pb.setString(text, forType: .string)
        store.showToast(toastMessage)
    }

    public static func shareSession(_ session: ChatSession, store: AppStore) {
        let markdown = store.exportSessionMarkdown(session.id)
        if let window = NSApp.keyWindow ?? NSApp.mainWindow, let contentView = window.contentView {
            let winPt = window.convertPoint(fromScreen: NSEvent.mouseLocation)
            let localPt = contentView.convert(winPt, from: nil)
            let clampedX = min(max(12, localPt.x), max(12, contentView.bounds.width - 12))
            let clampedY = min(max(12, localPt.y), max(12, contentView.bounds.height - 12))
            let rect = NSRect(x: clampedX, y: clampedY, width: 2, height: 2)
            let picker = NSSharingServicePicker(items: [markdown])
            picker.show(relativeTo: rect, of: contentView, preferredEdge: .maxX)
        } else {
            copyToClipboard(markdown, toastMessage: L("已生成分享文稿并复制到剪贴板", "Shareable transcript copied to clipboard"), store: store)
        }
    }
}

// MARK: - Detached Session Window Manager ("在新窗口中打开 W")

private struct DetachedSessionWindowRootView: View {
    @Bindable var store: AppStore
    let sessionId: String

    @State private var scheduleTargetSessionId: String? = nil
    @State private var showScheduleSheet = false

    private var effectiveDark: Bool {
        store.effectiveIsDark
    }

    private var preferredScheme: ColorScheme {
        effectiveDark ? .dark : .light
    }

    private var palette: MiloPalette {
        MiloPalette.resolve(
            isDark: effectiveDark,
            preset: store.state.themeColorPreset,
            customHex: store.state.customThemeColorHex
        )
    }

    var body: some View {
        ZStack(alignment: .topTrailing) {
            ChatWorkspaceView(store: store, pinnedSessionId: sessionId, isDetachedWindow: true) { sid in
                scheduleTargetSessionId = sid
                showScheduleSheet = true
            }

            if !showScheduleSheet {
                ToastOverlayView(store: store)
            }
        }
        .id(store.effectiveLanguage)
        .environment(\.miloPalette, palette)
        .environment(\.miloLanguage, store.effectiveLanguage)
        .environment(\.openURL, OpenURLAction { url in
            MiloSafeURLRouter.handle(url, store: store)
        })
        .preferredColorScheme(preferredScheme)
        .onAppear {
            store.refreshSystemAppearanceIfLive()
        }
        .sheet(isPresented: $showScheduleSheet) {
            ZStack(alignment: .topTrailing) {
                ScheduledTaskFormSheetView(store: store, initialTask: nil, defaultSessionId: scheduleTargetSessionId) {
                    showScheduleSheet = false
                }
                ToastOverlayView(store: store)
            }
            .id(store.effectiveLanguage)
            .environment(\.miloPalette, palette)
            .environment(\.miloLanguage, store.effectiveLanguage)
            .environment(\.openURL, OpenURLAction { url in
                MiloSafeURLRouter.handle(url, store: store)
            })
            .miloSheetChrome()
        }
    }
}

@MainActor
public final class MiloSessionWindowManager: NSObject, NSWindowDelegate {
    public static let shared = MiloSessionWindowManager()

    private var windowsBySessionId: [String: NSWindow] = [:]
    private var deleteObserver: NSObjectProtocol?
    private var renameObserver: NSObjectProtocol?

    private override init() {
        super.init()
        deleteObserver = NotificationCenter.default.addObserver(
            forName: AppStore.sessionDeletedNotification,
            object: nil,
            queue: .main
        ) { [weak self] note in
            guard let sid = note.userInfo?["sessionId"] as? String else { return }
            Task { @MainActor [weak self] in
                self?.closeWindow(sessionId: sid)
            }
        }
        renameObserver = NotificationCenter.default.addObserver(
            forName: AppStore.sessionRenamedNotification,
            object: nil,
            queue: .main
        ) { [weak self] note in
            guard let sid = note.userInfo?["sessionId"] as? String,
                  let title = note.userInfo?["title"] as? String else { return }
            Task { @MainActor [weak self] in
                self?.syncTitle(sessionId: sid, title: title)
            }
        }
    }

    public func closeWindow(sessionId: String) {
        if let win = windowsBySessionId.removeValue(forKey: sessionId) {
            win.close()
        }
    }

    public func syncTitle(sessionId: String, title: String) {
        windowsBySessionId[sessionId]?.title = title
    }

    public func openSessionInNewWindow(sessionId: String, store: AppStore) {
        guard let session = store.state.sessions.first(where: { $0.id == sessionId }) else { return }

        if let existing = windowsBySessionId[sessionId] {
            existing.title = session.title
            existing.makeKeyAndOrderFront(nil)
            NSApp.activate(ignoringOtherApps: true)
            return
        }

        let window = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 920, height: 700),
            styleMask: [.titled, .closable, .miniaturizable, .resizable, .fullSizeContentView],
            backing: .buffered,
            defer: false
        )
        let pal = MiloPalette.resolve(
            isDark: store.effectiveIsDark,
            preset: store.state.themeColorPreset,
            customHex: store.state.customThemeColorHex
        )
        window.minSize = NSSize(width: 680, height: 480)
        window.title = session.title
        window.titleVisibility = .hidden
        window.titlebarAppearsTransparent = true
        window.backgroundColor = NSColor(pal.bgChat)
        window.appearance = NSAppearance(named: pal.isDark ? .darkAqua : .aqua)
        window.isReleasedWhenClosed = false
        window.delegate = self
        window.contentView = NSHostingView(rootView: DetachedSessionWindowRootView(store: store, sessionId: sessionId))
        window.center()
        windowsBySessionId[sessionId] = window
        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    public func syncAppearance(palette: MiloPalette) {
        let targetAppearance = NSAppearance(named: palette.isDark ? .darkAqua : .aqua)
        let targetBg = NSColor(palette.bgChat)
        for window in windowsBySessionId.values {
            window.appearance = targetAppearance
            window.backgroundColor = targetBg
        }
    }

    public func windowWillClose(_ notification: Notification) {
        guard let closing = notification.object as? NSWindow else { return }
        windowsBySessionId = windowsBySessionId.filter { $0.value !== closing }
    }
}

// MARK: - Codex-Style Floating Session Hover Preview Card

@MainActor
public final class MiloSessionHoverTooltipController {
    public static let shared = MiloSessionHoverTooltipController()

    private var panel: MiloFloatingMenuPanel?
    private var hostingView: NSHostingView<AnyView>?
    private var showTask: Task<Void, Never>?
    private var currentRowId: String?
    private var localMonitor: Any?
    private var resignObserver: NSObjectProtocol?

    private init() {}

    public func scheduleShow(
        rowId: String,
        title: String,
        subtitle: String,
        updatedAt: String,
        hostOs: HostOsKind? = nil,
        anchorScreenRect: NSRect,
        palette: MiloPalette
    ) {
        guard !MiloContextMenuController.shared.isShowing else { return }
        currentRowId = rowId
        showTask?.cancel()
        showTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(280))
            guard !Task.isCancelled,
                  let self,
                  self.currentRowId == rowId,
                  !MiloContextMenuController.shared.isShowing else { return }
            self.presentNow(
                title: title,
                subtitle: subtitle,
                updatedAt: updatedAt,
                hostOs: hostOs,
                anchorScreenRect: anchorScreenRect,
                palette: palette
            )
        }
    }

    public func dismiss(matchingRowId: String? = nil) {
        if let matchingRowId, currentRowId != matchingRowId { return }
        showTask?.cancel()
        showTask = nil
        currentRowId = nil
        panel?.orderOut(nil)
        panel = nil
        hostingView = nil
        removeMonitors()
    }

    private func installMonitors() {
        removeMonitors()
        localMonitor = NSEvent.addLocalMonitorForEvents(matching: [.scrollWheel, .leftMouseDown, .rightMouseDown]) { [weak self] event in
            self?.dismiss()
            return event
        }
        resignObserver = NotificationCenter.default.addObserver(
            forName: NSApplication.didResignActiveNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.dismiss()
            }
        }
    }

    private func removeMonitors() {
        if let localMonitor {
            NSEvent.removeMonitor(localMonitor)
            self.localMonitor = nil
        }
        if let resignObserver {
            NotificationCenter.default.removeObserver(resignObserver)
            self.resignObserver = nil
        }
    }

    private func presentNow(
        title: String,
        subtitle: String,
        updatedAt: String,
        hostOs: HostOsKind?,
        anchorScreenRect: NSRect,
        palette: MiloPalette
    ) {
        let p = panel ?? {
            let np = MiloFloatingMenuPanel(
                contentRect: NSRect(x: 0, y: 0, width: 260, height: 56),
                styleMask: [.borderless, .nonactivatingPanel],
                backing: .buffered,
                defer: false
            )
            np.isOpaque = false
            np.backgroundColor = .clear
            np.hasShadow = true
            np.ignoresMouseEvents = true
            np.level = .floating
            return np
        }()
        panel = p
        p.appearance = NSAppearance(named: palette.isDark ? .darkAqua : .aqua)

        let card = AnyView(
            MiloSessionHoverCardView(title: title, subtitle: subtitle, updatedAt: updatedAt, hostOs: hostOs)
                .environment(\.miloPalette, palette)
        )
        let activeHosting: NSHostingView<AnyView>
        if let existing = hostingView {
            existing.rootView = card
            activeHosting = existing
        } else {
            let newHosting = NSHostingView(rootView: card)
            hostingView = newHosting
            p.contentView = newHosting
            activeHosting = newHosting
        }
        activeHosting.layoutSubtreeIfNeeded()
        let size = activeHosting.fittingSize

        let screen = NSScreen.screens.first { $0.frame.contains(anchorScreenRect.origin) } ?? NSScreen.main
        let visible = screen?.visibleFrame.insetBy(dx: 8, dy: 8) ?? NSRect(x: 0, y: 0, width: 1440, height: 900)
        let x = min(anchorScreenRect.maxX + 8, visible.maxX - size.width)
        let y = max(visible.minY, min(anchorScreenRect.midY - size.height * 0.5, visible.maxY - size.height))
        p.setFrame(NSRect(origin: NSPoint(x: x, y: y), size: size), display: true)
        p.orderFrontRegardless()
        installMonitors()
    }
}

#endif

public struct MiloSessionHoverCardView: View {
    @Environment(\.miloPalette) private var palette
    public let title: String
    public let subtitle: String
    public let updatedAt: String
    public var hostOs: HostOsKind?

    public init(title: String, subtitle: String, updatedAt: String, hostOs: HostOsKind? = nil) {
        self.title = title
        self.subtitle = subtitle
        self.updatedAt = updatedAt
        self.hostOs = hostOs
    }

    public var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 7) {
                Text(MiloL10n.localize(title))
                    .font(.system(size: MiloTypography.base, weight: .medium))
                    .foregroundStyle(palette.textPrimary)
                    .lineLimit(1)
                if let hostOs {
                    HostOsIconView(os: hostOs, size: 13)
                        .foregroundStyle(palette.textMuted)
                } else {
                    MiloIconView(.LAPTOP, size: 13)
                        .foregroundStyle(palette.textMuted)
                }
                Spacer(minLength: 16)
                Text(MiloL10n.localize(updatedAt))
                    .font(.system(size: MiloTypography.sm))
                    .foregroundStyle(palette.textMuted)
                    .lineLimit(1)
            }
            Text(MiloL10n.localize(subtitle))
                .font(.system(size: MiloTypography.sm))
                .foregroundStyle(palette.textSecondary)
                .lineLimit(1)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 9)
        .frame(minWidth: 230, maxWidth: 360)
        .background(
            palette.isDark ? palette.bgElevated : palette.bgSurface,
            in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular)
        )
        .overlay(
            RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular)
                .stroke(palette.isDark ? Color.white.opacity(0.13) : Color.black.opacity(0.10), lineWidth: 1)
        )
    }
}

private struct MiloSessionHoverCardModifier: ViewModifier {
    @Environment(\.miloPalette) private var palette
    let rowId: String
    let title: String
    let subtitle: String
    let updatedAt: String
    let hostOs: HostOsKind?
    let isHovered: Bool

    func body(content: Content) -> some View {
        content
            #if canImport(AppKit)
            .onChange(of: isHovered) { _, hovering in
                if hovering,
                   !MiloScrollActivityTracker.shared.isScrolling,
                   let screenRect = MiloRightClickRouter.shared.screenRect(forTag: "session:\(rowId)") {
                    MiloSessionHoverTooltipController.shared.scheduleShow(
                        rowId: rowId,
                        title: title,
                        subtitle: subtitle,
                        updatedAt: updatedAt,
                        hostOs: hostOs,
                        anchorScreenRect: screenRect,
                        palette: palette
                    )
                } else {
                    MiloSessionHoverTooltipController.shared.dismiss(matchingRowId: rowId)
                }
            }
            .onDisappear {
                MiloSessionHoverTooltipController.shared.dismiss(matchingRowId: rowId)
            }
            #endif
    }
}

public extension View {
    func miloSessionHoverCard(
        rowId: String,
        title: String,
        subtitle: String,
        updatedAt: String,
        hostOs: HostOsKind? = nil,
        isHovered: Bool
    ) -> some View {
        modifier(
            MiloSessionHoverCardModifier(
                rowId: rowId,
                title: title,
                subtitle: subtitle,
                updatedAt: updatedAt,
                hostOs: hostOs,
                isHovered: isHovered
            )
        )
    }
}

// MARK: - SwiftUI View Modifiers & More Dots Trigger Button

@MainActor
fileprivate final class MiloContextMenuRowBox {
    var tag: String
    var palette: MiloPalette
    var entriesBuilder: () -> [MiloContextMenuEntry]

    init(tag: String, palette: MiloPalette, entriesBuilder: @escaping () -> [MiloContextMenuEntry]) {
        self.tag = tag
        self.palette = palette
        self.entriesBuilder = entriesBuilder
    }
}

private struct MiloContextMenuRowModifier: ViewModifier {
    let tag: String
    let palette: MiloPalette
    let entries: () -> [MiloContextMenuEntry]

    @State private var box: MiloContextMenuRowBox

    init(tag: String, palette: MiloPalette, entries: @escaping () -> [MiloContextMenuEntry]) {
        self.tag = tag
        self.palette = palette
        self.entries = entries
        _box = State(initialValue: MiloContextMenuRowBox(tag: tag, palette: palette, entriesBuilder: entries))
    }

    func body(content: Content) -> some View {
        box.tag = tag
        box.palette = palette
        box.entriesBuilder = entries

        return content
            #if canImport(AppKit)
            .background(MiloRowAnchorRepresentable(box: box))
            #endif
    }
}

public extension View {
    func miloSidebarContextHost() -> some View {
        self
    }

    func miloSidebarScrollViewport() -> some View {
        self
    }

    func miloContextMenu(
        tag: String = "",
        palette: MiloPalette,
        entries: @escaping () -> [MiloContextMenuEntry]
    ) -> some View {
        modifier(MiloContextMenuRowModifier(tag: tag, palette: palette, entries: entries))
    }
}

public struct MiloMoreContextButton: View {
    @Environment(\.miloPalette) private var palette
    public let size: CGFloat
    public let entries: () -> [MiloContextMenuEntry]

    public init(size: CGFloat = 24, entries: @escaping () -> [MiloContextMenuEntry]) {
        self.size = size
        self.entries = entries
    }

    public var body: some View {
        Button {
            #if canImport(AppKit)
            MiloContextMenuController.shared.show(
                entries: entries(),
                at: NSEvent.mouseLocation,
                palette: palette,
                triggerEvent: NSApp.currentEvent
            )
            #endif
        } label: {
            MiloIconView(.MORE_DOTS, size: MiloTypography.sm)
                .foregroundStyle(palette.textSecondary)
                .frame(width: size, height: size)
                .contentShape(Rectangle())
        }
        .buttonStyle(.miloPlain)
    }
}
