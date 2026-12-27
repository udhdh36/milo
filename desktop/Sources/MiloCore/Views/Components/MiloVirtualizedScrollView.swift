import AppKit
import CoreGraphics
import CoreVideo
import IOSurface
import QuartzCore
import SwiftUI

// MARK: - Native AppKit 120Hz ProMotion Virtualized Chat Scroll Engine (Zero-Copy IOSurface CALayer Tiling)

public extension Notification.Name {
    static let miloVirtualRowContentResized = Notification.Name("com.milo.virtualRowContentResized")
}

public struct MiloVirtualScrollJump: Equatable, Sendable {
    public enum Anchor: Sendable, Equatable {
        case top
        case center
        case bottom
    }

    public let seq: Int
    public let rowId: String
    public let anchor: Anchor
    public let animated: Bool

    public init(seq: Int, rowId: String, anchor: Anchor = .center, animated: Bool = true) {
        self.seq = seq
        self.rowId = rowId
        self.anchor = anchor
        self.animated = animated
    }
}

public struct MiloVirtualRowItem {
    public let id: String
    public let revisionKey: Int
    public let estimatedHeight: CGFloat
    public let canRasterizeWhileScrolling: Bool
    public let prefersImageRenderer: Bool
    public let spacingAfter: CGFloat?
    public let makeView: @MainActor () -> AnyView

    public init(
        id: String,
        revisionKey: Int,
        estimatedHeight: CGFloat = 120,
        canRasterizeWhileScrolling: Bool = true,
        prefersImageRenderer: Bool = false,
        spacingAfter: CGFloat? = nil,
        makeView: @escaping @MainActor () -> AnyView
    ) {
        self.id = id
        self.revisionKey = revisionKey
        self.estimatedHeight = estimatedHeight
        self.canRasterizeWhileScrolling = canRasterizeWhileScrolling
        self.prefersImageRenderer = prefersImageRenderer
        self.spacingAfter = spacingAfter
        self.makeView = makeView
    }
}

@MainActor
public final class MiloVirtualRowHeightCache {
    public static let shared = MiloVirtualRowHeightCache()

    private struct CacheKey: Hashable {
        let scope: String
        let rowId: String
        let revisionKey: Int
        let widthHalfPt: Int
    }

    private var entries: [CacheKey: CGFloat] = [:]
    private let maxEntries = 8_192

    private init() {}

    public func height(scope: String, rowId: String, revisionKey: Int, width: CGFloat) -> CGFloat? {
        let key = CacheKey(
            scope: scope,
            rowId: rowId,
            revisionKey: revisionKey,
            widthHalfPt: Int((width * 2.0).rounded())
        )
        return entries[key]
    }

    public func setHeight(_ height: CGFloat, scope: String, rowId: String, revisionKey: Int, width: CGFloat) {
        if entries.count >= maxEntries {
            let keysToDrop = Array(entries.keys.prefix(maxEntries / 2))
            for k in keysToDrop {
                entries.removeValue(forKey: k)
            }
        }
        let key = CacheKey(
            scope: scope,
            rowId: rowId,
            revisionKey: revisionKey,
            widthHalfPt: Int((width * 2.0).rounded())
        )
        entries[key] = height
    }

    public func invalidate(scope: String, rowIds: Set<String>) {
        guard !rowIds.isEmpty else { return }
        entries = entries.filter { key, _ in
            !(key.scope == scope && rowIds.contains(key.rowId))
        }
    }
}

public enum MiloAnchoredStreamScrollMath {
    public static let maxUserAnchorViewportRatio: CGFloat = 0.45

    public enum TimelineMode: Equatable, Sendable {
        case chat
        case bot
    }

    public struct TimelineDescriptor: Equatable, Sendable {
        public let id: String
        public let isUser: Bool
        public let isResetMarker: Bool

        public init(id: String, isUser: Bool, isResetMarker: Bool = false) {
            self.id = id
            self.isUser = isUser
            self.isResetMarker = isResetMarker
        }
    }

    public struct TurnAnchorCandidates: Equatable, Sendable {
        public let userId: String?
        public let replyId: String?

        public init(userId: String?, replyId: String?) {
            self.userId = userId
            self.replyId = replyId
        }
    }

    public static func computeFollowDelta(
        distanceFromBottom: CGFloat,
        anchorTopInViewport: CGFloat?,
        topAnchorLimit: CGFloat
    ) -> CGFloat {
        guard distanceFromBottom > 0.5, let anchorTop = anchorTopInViewport else { return 0 }
        let availableHeadroom = max(0, anchorTop - topAnchorLimit)
        return min(distanceFromBottom, availableHeadroom)
    }

    public static func resolveTurnAnchorCandidates(
        items: [TimelineDescriptor],
        mode: TimelineMode
    ) -> TurnAnchorCandidates {
        guard !items.isEmpty else { return TurnAnchorCandidates(userId: nil, replyId: nil) }
        switch mode {
        case .chat:
            guard let asstIdx = items.lastIndex(where: { !$0.isUser && !$0.isResetMarker }) else {
                return TurnAnchorCandidates(userId: items.last(where: { $0.isUser && !$0.isResetMarker })?.id, replyId: nil)
            }
            let userId = (asstIdx > 0 && items[asstIdx - 1].isUser && !items[asstIdx - 1].isResetMarker)
                ? items[asstIdx - 1].id
                : nil
            return TurnAnchorCandidates(userId: userId, replyId: items[asstIdx].id)
        case .bot:
            if let userIdx = items.lastIndex(where: { $0.isUser && !$0.isResetMarker }),
               userIdx < items.count - 1 {
                let firstReply = items[(userIdx + 1)...].first(where: { !$0.isResetMarker })?.id
                return TurnAnchorCandidates(userId: items[userIdx].id, replyId: firstReply)
            }
            let fallbackReply = items.last(where: { !$0.isResetMarker })?.id
            return TurnAnchorCandidates(userId: nil, replyId: fallbackReply)
        }
    }

    public static func selectTurnAnchorId(
        items: [TimelineDescriptor],
        viewportHeight: CGFloat,
        heightForId: (String) -> CGFloat?,
        mode: TimelineMode
    ) -> String? {
        let candidates = resolveTurnAnchorCandidates(items: items, mode: mode)
        let maxUserHeight = max(1, viewportHeight) * maxUserAnchorViewportRatio
        if let uid = candidates.userId,
           let h = heightForId(uid),
           h > 0.5,
           h <= maxUserHeight {
            return uid
        }
        return candidates.replyId ?? candidates.userId
    }

    public static let maxStageUserViewportRatio: CGFloat = 0.72
    public static let longPromptContextPeekHeight: CGFloat = 96.0

    /// Computes dynamic trailing stage spacer height below a newly sent Chat turn so the user bubble
    /// glides cleanly to the top of the viewport and the assistant's reply pours downward with zero
    /// scroll jump, collapsing 1:1 to `0` once the turn fills the viewport. (Chat ONLY, never Bot.)
    public static func computeSendStageSpacerHeight(
        usableViewportHeight: CGFloat,
        activeTurnHeight: CGFloat,
        userRowHeight: CGFloat
    ) -> CGFloat {
        guard usableViewportHeight > 1 else { return 0 }
        let safeTurnH = max(0, activeTurnHeight)
        let safeUserH = max(0, userRowHeight)
        if safeUserH <= usableViewportHeight * maxStageUserViewportRatio {
            return max(0, usableViewportHeight - safeTurnH)
        }
        let clippedUserAbove = max(0, safeUserH - longPromptContextPeekHeight)
        let visibleTurnTail = max(0, safeTurnH - clippedUserAbove)
        return max(0, usableViewportHeight - visibleTurnTail)
    }

    /// Computes the exact target scroll Y that places a newly sent Chat user bubble at `topAnchorLimit`
    /// (or shows the bottom `96pt` context peek + assistant reply for ultra-long pasted prompts).
    public static func computeSendStageTargetY(
        userMinY: CGFloat,
        userRowHeight: CGFloat,
        topAnchorLimit: CGFloat,
        usableViewportHeight: CGFloat
    ) -> CGFloat {
        let safeUserH = max(0, userRowHeight)
        if usableViewportHeight > 1 && safeUserH > usableViewportHeight * maxStageUserViewportRatio {
            return max(0, (userMinY + safeUserH - longPromptContextPeekHeight) - topAnchorLimit)
        }
        return max(0, userMinY - topAnchorLimit)
    }
}

@MainActor
public struct MiloVirtualizedScrollView<Header: View, Footer: View, EmptyState: View>: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.miloLanguage) private var language
    @Environment(\.openURL) private var openURLAction

    public let scopeKey: String
    public let items: [MiloVirtualRowItem]
    public let maxContentWidth: CGFloat
    public let horizontalPadding: CGFloat
    public let topPadding: CGFloat
    public let bottomPadding: CGFloat
    public let rowSpacing: CGFloat
    public let keepMountedRowId: String?
    public let headerRevisionKey: Int?
    public let footerRevisionKey: Int?
    public let emptyRevisionKey: Int?
    public let newMessageScrollToken: Int
    public let streamPinToken: Int
    public let isStreamingPinEnabled: Bool
    public let streamAnchorUserRowId: String?
    public let streamAnchorReplyRowId: String?
    public let chatSendStageUserRowId: String?
    public let chatSendStageTrigger: Int
    public let scrollToBottomTrigger: Int
    public let showsScrollToBottomButton: Bool
    public let jumpRequest: MiloVirtualScrollJump?
    public let onNearBottomChange: (@MainActor (Bool) -> Void)?
    public let headerView: (@MainActor () -> Header)?
    public let footerView: (@MainActor () -> Footer)?
    public let emptyView: (@MainActor () -> EmptyState)?

    public init(
        scopeKey: String,
        items: [MiloVirtualRowItem],
        maxContentWidth: CGFloat = 820,
        horizontalPadding: CGFloat = 28,
        topPadding: CGFloat = 26,
        bottomPadding: CGFloat = 30,
        rowSpacing: CGFloat = 22,
        keepMountedRowId: String? = nil,
        headerRevisionKey: Int? = nil,
        footerRevisionKey: Int? = nil,
        emptyRevisionKey: Int? = nil,
        newMessageScrollToken: Int = 0,
        streamPinToken: Int = 0,
        isStreamingPinEnabled: Bool = false,
        streamAnchorUserRowId: String? = nil,
        streamAnchorReplyRowId: String? = nil,
        chatSendStageUserRowId: String? = nil,
        chatSendStageTrigger: Int = 0,
        scrollToBottomTrigger: Int = 0,
        showsScrollToBottomButton: Bool = false,
        jumpRequest: MiloVirtualScrollJump? = nil,
        onNearBottomChange: (@MainActor (Bool) -> Void)? = nil,
        headerView: (@MainActor () -> Header)? = nil,
        footerView: (@MainActor () -> Footer)? = nil,
        emptyView: (@MainActor () -> EmptyState)? = nil
    ) {
        self.scopeKey = scopeKey
        self.items = items
        self.maxContentWidth = maxContentWidth
        self.horizontalPadding = horizontalPadding
        self.topPadding = topPadding
        self.bottomPadding = bottomPadding
        self.rowSpacing = rowSpacing
        self.keepMountedRowId = keepMountedRowId
        self.headerRevisionKey = headerRevisionKey
        self.footerRevisionKey = footerRevisionKey
        self.emptyRevisionKey = emptyRevisionKey
        self.newMessageScrollToken = newMessageScrollToken
        self.streamPinToken = streamPinToken
        self.isStreamingPinEnabled = isStreamingPinEnabled
        self.streamAnchorUserRowId = streamAnchorUserRowId
        self.streamAnchorReplyRowId = streamAnchorReplyRowId
        self.chatSendStageUserRowId = chatSendStageUserRowId
        self.chatSendStageTrigger = chatSendStageTrigger
        self.scrollToBottomTrigger = scrollToBottomTrigger
        self.showsScrollToBottomButton = showsScrollToBottomButton
        self.jumpRequest = jumpRequest
        self.onNearBottomChange = onNearBottomChange
        self.headerView = headerView
        self.footerView = footerView
        self.emptyView = emptyView
    }

    public var body: some View {
        MiloVirtualScrollRepresentable(
            palette: palette,
            language: language,
            openURLAction: openURLAction,
            scopeKey: scopeKey,
            items: items,
            maxContentWidth: maxContentWidth,
            horizontalPadding: horizontalPadding,
            topPadding: topPadding,
            bottomPadding: bottomPadding,
            rowSpacing: rowSpacing,
            keepMountedRowId: keepMountedRowId,
            headerRevisionKey: headerRevisionKey,
            footerRevisionKey: footerRevisionKey,
            emptyRevisionKey: emptyRevisionKey,
            newMessageScrollToken: newMessageScrollToken,
            streamPinToken: streamPinToken,
            isStreamingPinEnabled: isStreamingPinEnabled,
            streamAnchorUserRowId: streamAnchorUserRowId,
            streamAnchorReplyRowId: streamAnchorReplyRowId,
            chatSendStageUserRowId: chatSendStageUserRowId,
            chatSendStageTrigger: chatSendStageTrigger,
            scrollToBottomTrigger: scrollToBottomTrigger,
            showsScrollToBottomButton: showsScrollToBottomButton,
            jumpRequest: jumpRequest,
            onNearBottomChange: onNearBottomChange,
            makeHeader: Self.boxOptional(headerView),
            makeFooter: Self.boxOptional(footerView),
            makeEmpty: Self.boxOptional(emptyView)
        )
    }

    private static func boxOptional<V: View>(_ builder: (@MainActor () -> V)?) -> (@MainActor () -> AnyView)? {
        guard let builder else { return nil }
        return { @MainActor in AnyView(builder()) }
    }
}

public extension MiloVirtualizedScrollView where Header == EmptyView, Footer == EmptyView, EmptyState == EmptyView {
    init(
        scopeKey: String,
        items: [MiloVirtualRowItem],
        maxContentWidth: CGFloat = 820,
        horizontalPadding: CGFloat = 24,
        topPadding: CGFloat = 20,
        bottomPadding: CGFloat = 26,
        rowSpacing: CGFloat = 14,
        keepMountedRowId: String? = nil,
        newMessageScrollToken: Int = 0,
        streamPinToken: Int = 0,
        isStreamingPinEnabled: Bool = false,
        streamAnchorUserRowId: String? = nil,
        streamAnchorReplyRowId: String? = nil,
        chatSendStageUserRowId: String? = nil,
        chatSendStageTrigger: Int = 0,
        scrollToBottomTrigger: Int = 0,
        showsScrollToBottomButton: Bool = false,
        jumpRequest: MiloVirtualScrollJump? = nil,
        onNearBottomChange: (@MainActor (Bool) -> Void)? = nil
    ) {
        self.init(
            scopeKey: scopeKey,
            items: items,
            maxContentWidth: maxContentWidth,
            horizontalPadding: horizontalPadding,
            topPadding: topPadding,
            bottomPadding: bottomPadding,
            rowSpacing: rowSpacing,
            keepMountedRowId: keepMountedRowId,
            headerRevisionKey: nil,
            footerRevisionKey: nil,
            emptyRevisionKey: nil,
            newMessageScrollToken: newMessageScrollToken,
            streamPinToken: streamPinToken,
            isStreamingPinEnabled: isStreamingPinEnabled,
            streamAnchorUserRowId: streamAnchorUserRowId,
            streamAnchorReplyRowId: streamAnchorReplyRowId,
            chatSendStageUserRowId: chatSendStageUserRowId,
            chatSendStageTrigger: chatSendStageTrigger,
            scrollToBottomTrigger: scrollToBottomTrigger,
            showsScrollToBottomButton: showsScrollToBottomButton,
            jumpRequest: jumpRequest,
            onNearBottomChange: onNearBottomChange,
            headerView: nil,
            footerView: nil,
            emptyView: nil
        )
    }
}

@MainActor
private struct MiloVirtualScrollRepresentable: NSViewRepresentable {
    let palette: MiloPalette
    let language: ResolvedLanguage
    let openURLAction: OpenURLAction
    let scopeKey: String
    let items: [MiloVirtualRowItem]
    let maxContentWidth: CGFloat
    let horizontalPadding: CGFloat
    let topPadding: CGFloat
    let bottomPadding: CGFloat
    let rowSpacing: CGFloat
    let keepMountedRowId: String?
    let headerRevisionKey: Int?
    let footerRevisionKey: Int?
    let emptyRevisionKey: Int?
    let newMessageScrollToken: Int
    let streamPinToken: Int
    let isStreamingPinEnabled: Bool
    let streamAnchorUserRowId: String?
    let streamAnchorReplyRowId: String?
    let chatSendStageUserRowId: String?
    let chatSendStageTrigger: Int
    let scrollToBottomTrigger: Int
    let showsScrollToBottomButton: Bool
    let jumpRequest: MiloVirtualScrollJump?
    let onNearBottomChange: (@MainActor (Bool) -> Void)?
    let makeHeader: (@MainActor () -> AnyView)?
    let makeFooter: (@MainActor () -> AnyView)?
    let makeEmpty: (@MainActor () -> AnyView)?

    func makeNSView(context: Context) -> MiloVirtualScrollContainerNSView {
        let view = MiloVirtualScrollContainerNSView()
        applyConfiguration(to: view)
        return view
    }

    func updateNSView(_ nsView: MiloVirtualScrollContainerNSView, context: Context) {
        applyConfiguration(to: nsView)
    }

    func sizeThatFits(_ proposal: ProposedViewSize, nsView: MiloVirtualScrollContainerNSView, context: Context) -> CGSize {
        CGSize(width: proposal.width ?? 600, height: proposal.height ?? 400)
    }

    private func applyConfiguration(to view: MiloVirtualScrollContainerNSView) {
        view.apply(
            palette: palette,
            language: language,
            openURLAction: openURLAction,
            scopeKey: scopeKey,
            items: items,
            maxContentWidth: maxContentWidth,
            horizontalPadding: horizontalPadding,
            topPadding: topPadding,
            bottomPadding: bottomPadding,
            rowSpacing: rowSpacing,
            keepMountedRowId: keepMountedRowId,
            headerRevisionKey: headerRevisionKey,
            footerRevisionKey: footerRevisionKey,
            emptyRevisionKey: emptyRevisionKey,
            newMessageScrollToken: newMessageScrollToken,
            streamPinToken: streamPinToken,
            isStreamingPinEnabled: isStreamingPinEnabled,
            streamAnchorUserRowId: streamAnchorUserRowId,
            streamAnchorReplyRowId: streamAnchorReplyRowId,
            chatSendStageUserRowId: chatSendStageUserRowId,
            chatSendStageTrigger: chatSendStageTrigger,
            scrollToBottomTrigger: scrollToBottomTrigger,
            showsScrollToBottomButton: showsScrollToBottomButton,
            jumpRequest: jumpRequest,
            onNearBottomChange: onNearBottomChange,
            makeHeader: makeHeader,
            makeFooter: makeFooter,
            makeEmpty: makeEmpty
        )
    }
}

private final class MiloVirtualScrollNSView: NSScrollView {
    weak var container: MiloVirtualScrollContainerNSView?
    var onUserScrollWheel: (@MainActor () -> Void)?
    /// Set by explicit floating controls (e.g., scroll-to-bottom button) so lingering trackpad
    /// momentum inertia events from a prior flick cannot cancel or override the jump to bottom.
    var suppressMomentumUntilNewGesture: Bool = false

    override func scrollWheel(with event: NSEvent) {
        let isNewPhysicalGesture = event.phase == .began
            || event.phase == .mayBegin
            || event.phase == .changed
            || (event.phase == [] && event.momentumPhase == [])
        if isNewPhysicalGesture {
            suppressMomentumUntilNewGesture = false
            onUserScrollWheel?()
        } else if suppressMomentumUntilNewGesture && event.momentumPhase != [] {
            if event.momentumPhase == .ended || event.momentumPhase == .cancelled {
                suppressMomentumUntilNewGesture = false
            }
            return
        }
        container?.handleIncomingScrollWheel(event)
        let dx = event.scrollingDeltaX
        let dy = event.scrollingDeltaY
        if abs(dx) > abs(dy) && abs(dx) > 0.5,
           let nested = container?.findNestedHorizontalScrollView(atWindowPoint: event.locationInWindow) {
            let step: CGFloat = event.hasPreciseScrollingDeltas ? -dx : -dx * 14.0
            let clip = nested.contentView
            let docW = nested.documentView?.frame.width ?? 0
            let maxX = max(0, docW - clip.bounds.width)
            if maxX > 0.5 {
                let nextX = max(0, min(maxX, clip.bounds.origin.x + step))
                if abs(nextX - clip.bounds.origin.x) > 0.1 {
                    clip.scroll(to: NSPoint(x: nextX, y: clip.bounds.origin.y))
                    nested.reflectScrolledClipView(clip)
                    return
                }
            }
        }
        super.scrollWheel(with: event)
    }
}

private final class MiloVirtualFlippedClipView: NSClipView {
    override var isFlipped: Bool { true }
}

private final class MiloTileBackdropNSView: NSView {
    override var isFlipped: Bool { true }
    override var isOpaque: Bool { true }
    override func hitTest(_ point: NSPoint) -> NSView? { nil }
}

/// Pure AppKit floating "Scroll to Bottom" circular button toggled without triggering any SwiftUI body re-evaluation.
@MainActor
private final class MiloScrollToBottomNSButton: NSControl {
    var fillColor: NSColor = .windowBackgroundColor
    var borderColor: NSColor = .separatorColor
    var iconColor: NSColor = .labelColor
    var onTap: (@MainActor () -> Void)?

    private var isPressedState = false
    private var isHoveredState = false
    private var trackingAreaRef: NSTrackingArea?

    override var isFlipped: Bool { true }

    override init(frame frameRect: NSRect) {
        super.init(frame: frameRect)
        wantsLayer = true
        translatesAutoresizingMaskIntoConstraints = true
        toolTip = L("回到底部", "Scroll to bottom")
        layer?.masksToBounds = false
        layer?.shadowColor = NSColor.black.cgColor
        layer?.shadowOpacity = 0.16
        layer?.shadowRadius = 6
        layer?.shadowOffset = CGSize(width: 0, height: -2)
        updateShadowPath()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func setFrameSize(_ newSize: NSSize) {
        super.setFrameSize(newSize)
        updateShadowPath()
    }

    private func updateShadowPath() {
        layer?.shadowPath = CGPath(ellipseIn: bounds, transform: nil)
    }

    func applyPalette(_ palette: MiloPalette) {
        fillColor = NSColor(palette.bgSurface)
        borderColor = NSColor(palette.borderStrong)
        iconColor = NSColor(palette.textPrimary)
        toolTip = L("回到底部", "Scroll to bottom")
        layer?.shadowOpacity = palette.isDark ? 0.36 : 0.14
        needsDisplay = true
    }

    override func updateTrackingAreas() {
        super.updateTrackingAreas()
        if let existing = trackingAreaRef {
            removeTrackingArea(existing)
        }
        let area = NSTrackingArea(
            rect: bounds,
            options: [.mouseEnteredAndExited, .activeInKeyWindow, .inVisibleRect],
            owner: self,
            userInfo: nil
        )
        addTrackingArea(area)
        trackingAreaRef = area
    }

    override func mouseEntered(with event: NSEvent) {
        if MiloScrollActivityTracker.shared.isScrolling { return }
        isHoveredState = true
        needsDisplay = true
    }

    override func mouseExited(with event: NSEvent) {
        if isHoveredState {
            isHoveredState = false
            needsDisplay = true
        }
    }

    override func mouseDown(with event: NSEvent) {
        isPressedState = true
        needsDisplay = true
        let local = convert(event.locationInWindow, from: nil)
        if bounds.contains(local) {
            onTap?()
        }
        isPressedState = false
        needsDisplay = true
    }

    override func draw(_ dirtyRect: NSRect) {
        let insetRect = bounds.insetBy(dx: 0.5, dy: 0.5)
        let circle = NSBezierPath(ovalIn: insetRect)
        fillColor.setFill()
        circle.fill()

        if isHoveredState || isPressedState {
            iconColor.withAlphaComponent(isPressedState ? 0.10 : 0.05).setFill()
            circle.fill()
        }

        borderColor.setStroke()
        circle.lineWidth = 1.0
        circle.stroke()

        // Vector chevron-down (matches MiloIcon.CHEVRON_DOWN; zero SF Symbols)
        let cx = bounds.midX
        let cy = bounds.midY
        let chevron = NSBezierPath()
        chevron.move(to: NSPoint(x: cx - 5.0, y: cy - 2.0))
        chevron.line(to: NSPoint(x: cx, y: cy + 3.0))
        chevron.line(to: NSPoint(x: cx + 5.0, y: cy - 2.0))
        chevron.lineWidth = 1.75
        chevron.lineCapStyle = .round
        chevron.lineJoinStyle = .round
        iconColor.setStroke()
        chevron.stroke()
    }
}

/// Shared offscreen staging window so background tile rasterization NEVER touches or invalidates the visible scroll documentView.
@MainActor
private final class MiloOffscreenTileStaging {
    static let shared = MiloOffscreenTileStaging()

    private final class FlippedStagingContainer: NSView {
        override var isFlipped: Bool { true }
    }

    let window: NSWindow
    let container: NSView

    private init() {
        let initialFrame = NSRect(x: -20_000, y: -20_000, width: 1_200, height: 2_400)
        window = NSWindow(
            contentRect: initialFrame,
            styleMask: [.borderless],
            backing: .buffered,
            defer: false
        )
        window.isReleasedWhenClosed = false
        window.backgroundColor = .clear
        window.hasShadow = false
        window.ignoresMouseEvents = true

        container = FlippedStagingContainer(frame: NSRect(origin: .zero, size: initialFrame.size))
        container.wantsLayer = true
        window.contentView = container
    }

    func ensureCapacity(width: CGFloat, height: CGFloat) {
        let neededW = max(1_200, ceil(width) + 64)
        let neededH = max(2_400, ceil(height) + 64)
        let curSize = container.frame.size
        if neededW > curSize.width || neededH > curSize.height {
            let nextSize = NSSize(width: max(curSize.width, neededW), height: max(curSize.height, neededH))
            window.setContentSize(nextSize)
            container.frame = NSRect(origin: .zero, size: nextSize)
        }
    }
}

private struct MiloVirtualRowMetric {
    var id: String
    var minY: CGFloat
    var height: CGFloat
    var isExact: Bool

    var maxY: CGFloat { minY + height }
}

@MainActor
public final class MiloVirtualDocumentNSView: NSView {
    fileprivate weak var container: MiloVirtualScrollContainerNSView?

    public override var isFlipped: Bool { true }
    public override var isOpaque: Bool { true }
    public override class var isCompatibleWithResponsiveScrolling: Bool { true }

    public var debugMountedRowCount: Int {
        container?.mountedRowCountForDebug ?? 0
    }

    public var debugMountedLiveRowCount: Int {
        container?.mountedLiveRowCountForDebug ?? 0
    }

    public var debugResidentTileRowCount: Int {
        container?.residentTileRowCountForDebug ?? 0
    }

    public var debugRowCount: Int {
        container?.rowCountForDebug ?? 0
    }

    public var debugWarmedRowCount: Int {
        container?.warmedRowCountForDebug ?? 0
    }

    public var debugVisibleOverlappingTileRowCount: Int {
        container?.visibleOverlappingTileRowCountForDebug ?? 0
    }

    public var debugIsPrewarmTimerActive: Bool {
        container?.isPrewarmTimerActiveForDebug ?? false
    }

    public func debugTriggerPrewarmCheck() {
        container?.triggerPrewarmCheckForDebug()
    }

    public var debugIsUserScrolledAwayFromBottom: Bool {
        container?.isUserScrolledAwayFromBottomForDebug ?? false
    }

    public var debugMountedRowFrames: [String: NSRect] {
        container?.mountedRowFramesForDebug ?? [:]
    }

    public var debugMetricFrames: [String: NSRect] {
        container?.metricFramesForDebug ?? [:]
    }

    public override func prepareContent(in rect: NSRect) {
        super.prepareContent(in: rect)
        container?.prepareVisibleAndPrefetchRect(rect)
    }

    public override func hitTest(_ point: NSPoint) -> NSView? {
        // Route scrollWheel hit-testing directly to documentView -> MiloVirtualScrollNSView so nested
        // SwiftUI ScrollView(.horizontal) / NSTextView inside NSHostingView rows NEVER latch trackpad
        // phase=.began and freeze vertical scrolling during replies.
        // ONLY promote synchronously for actual pointer clicks/drags — NEVER on scrollWheel or rapid mouseMoved!
        if let ev = NSApp.currentEvent {
            switch ev.type {
            case .scrollWheel:
                let localPoint = superview != nil ? convert(point, from: superview) : point
                return bounds.contains(localPoint) ? self : nil
            case .leftMouseDown, .rightMouseDown, .otherMouseDown:
                let localPoint = superview != nil ? convert(point, from: superview) : point
                container?.promoteRowAtPointIfNeeded(localPoint)
            default:
                break
            }
        }
        return super.hitTest(point)
    }
}

@MainActor
public final class MiloVirtualScrollContainerNSView: NSView {
    private let scrollView = MiloVirtualScrollNSView()
    private let clipView = MiloVirtualFlippedClipView()
    public let documentView = MiloVirtualDocumentNSView()
    private let tileBackdropView = MiloTileBackdropNSView()
    private let scrollToBottomButton = MiloScrollToBottomNSButton(frame: NSRect(x: 0, y: 0, width: 34, height: 34))
    private var scrollToBottomTargetHidden: Bool = true

    private static let disabledLayerActions: [String: CAAction] = [
        "position": NSNull(),
        "bounds": NSNull(),
        "frame": NSNull(),
        "contents": NSNull(),
        "contentsRect": NSNull(),
        "contentsScale": NSNull(),
        "sublayers": NSNull(),
        "hidden": NSNull(),
        "opacity": NSNull(),
        "backgroundColor": NSNull()
    ]

    private static let sRGBColorSpace = CGColorSpace(name: CGColorSpace.sRGB) ?? CGColorSpaceCreateDeviceRGB()
    private static let surfaceBitmapInfo: UInt32 =
        CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue

    private final class MountedRowEntry {
        let host: NSHostingView<AnyView>
        var rowId: String
        var revisionKey: Int
        var paletteKey: Int
        var width: CGFloat
        var height: CGFloat

        init(
            host: NSHostingView<AnyView>,
            rowId: String,
            revisionKey: Int,
            paletteKey: Int,
            width: CGFloat,
            height: CGFloat
        ) {
            self.host = host
            self.rowId = rowId
            self.revisionKey = revisionKey
            self.paletteKey = paletteKey
            self.width = width
            self.height = height
        }
    }

    private struct TileSlice {
        let yOffset: CGFloat
        let height: CGFloat
        let surface: IOSurface
        let scale: CGFloat
        let byteSize: Int
    }

    private struct RowTileSet {
        let rowId: String
        let revisionKey: Int
        let paletteKey: Int
        let width: CGFloat
        let height: CGFloat
        let scale: CGFloat
        var slices: [TileSlice]
        var nextYOffset: CGFloat
        var isComplete: Bool
        var totalBytes: Int
    }

    private let sizingController: NSHostingController<AnyView> = {
        let hc = NSHostingController(rootView: AnyView(EmptyView()))
        hc.sizingOptions = []
        return hc
    }()

    private var mountedRows: [String: MountedRowEntry] = [:]
    private var pendingDetachHosts: [String: MountedRowEntry] = [:]
    private var cachedHostsById: [String: MountedRowEntry] = [:]
    private var cachedTilesById: [String: RowTileSet] = [:]
    private var mountedTileLayersById: [String: [CALayer]] = [:]
    private var totalTileMemoryBytes: Int = 0
    private let baseTileMemoryBytesAt1x: Int = 128 * 1024 * 1024
    private let tilePrewarmHeadroomBytes: Int = 16 * 1024 * 1024
    private let tileSliceHeight: CGFloat = 512

    /// Scales the IOSurface tile memory budget proportionally to the active display's pixel area (`scale^2`),
    /// capped at 448 MiB so 2x Retina MacBook Pros (4× pixel area vs 1x) keep the full reachable conversation
    /// window resident in zero-copy GPU tiles instead of halting prewarm at ~28 rows!
    private var maxTileMemoryBytes: Int {
        let s = currentBackingScale()
        let scaled = Int(Double(baseTileMemoryBytesAt1x) * Double(s * s))
        return min(448 * 1024 * 1024, max(baseTileMemoryBytesAt1x, scaled))
    }
    private var stagingAttachedHostId: String? = nil
    private weak var stagingAttachedHost: NSHostingView<AnyView>? = nil

    private var hostCacheLRU: [String] = []
    private let maxCachedHostCount = 128
    private var blankReusePool: [NSHostingView<AnyView>] = []
    private let maxBlankPoolSize = 16

    // Asymmetric mount/keep hysteresis prevents prepareContent(in:) vs clipBoundsDidChange() thrashing!
    private let mountOverdrawMargin: CGFloat = 700
    private let keepOverdrawMargin: CGFloat = 1_800
    private var lastPreparedRect: NSRect = .zero

    private var headerHost: NSHostingView<AnyView>?
    private var footerHost: NSHostingView<AnyView>?
    private var emptyHost: NSHostingView<AnyView>?

    private var lastHeaderKey: Int?
    private var lastHeaderPaletteKey: Int = 0
    private var lastFooterKey: Int?
    private var lastFooterPaletteKey: Int = 0
    private var lastEmptyKey: Int?
    private var headerFrameRect: NSRect = .zero
    private var footerFrameRect: NSRect = .zero
    private var lastEmptyWidth: CGFloat = 0
    private var lastEmptyHeight: CGFloat = 0
    private var lastEmptyPaletteKey: Int = 0
    private var needsInitialScrollToBottom = true
    private var isUserScrolledAwayFromBottom = false
    private var initialScrollVerifyGeneration: Int = 0

    private var palette = MiloPalette.forDark(false)
    private var language: ResolvedLanguage = .zhCN
    private var openURLAction: OpenURLAction = OpenURLAction { url in MiloSafeURLRouter.handle(url, store: nil) }
    private var paletteKey: Int = 0
    private var scopeKey: String = ""
    private var items: [MiloVirtualRowItem] = []
    private var itemIndexById: [String: Int] = [:]
    private var metrics: [MiloVirtualRowMetric] = []
    private var lastHeightsById: [String: CGFloat] = [:]

    private var maxContentWidth: CGFloat = 820
    private var horizontalPadding: CGFloat = 28
    private var topPadding: CGFloat = 26
    private var bottomPadding: CGFloat = 30
    private var rowSpacing: CGFloat = 22
    private var keepMountedRowId: String?
    private var headerRevisionKey: Int?
    private var footerRevisionKey: Int?
    private var emptyRevisionKey: Int?
    private var showsScrollToBottomButton: Bool = false
    private var makeHeader: (@MainActor () -> AnyView)?
    private var makeFooter: (@MainActor () -> AnyView)?
    private var makeEmpty: (@MainActor () -> AnyView)?
    private var onNearBottomChange: (@MainActor (Bool) -> Void)?

    private var lastScopeKey: String?
    private var isStreamingPinEnabled: Bool = false
    private var streamAnchorUserRowId: String?
    private var streamAnchorReplyRowId: String?
    private var chatSendStageUserRowId: String?
    private var lastChatSendStageTrigger: Int?
    private var lastNewMessageToken: Int?
    private var lastStreamPinToken: Int?
    private var lastScrollToBottomTrigger: Int?
    private var lastHandledJumpSeq: Int = 0
    private var lastReportedNearBottom: Bool?
    private var pendingJumpAfterLayout: MiloVirtualScrollJump?
    private var programmaticScrollGeneration: Int = 0
    private var isProgrammaticScrollAnimating: Bool = false

    private var layoutGeneration: Int = 0
    private var lastMountedGeneration: Int = -1
    private var lastMountedRange: Range<Int> = 0..<0
    private var lastMountedKeepId: String?
    private var lastMountedSettled: Bool = true
    private var lastContentDigest: Int?
    private var lastMetricsColumnWidth: CGFloat = 0
    private var lastMetricsViewportHeight: CGFloat = 0
    private var lastViewportSize: CGSize = .zero
    private var lastColumnWidth: CGFloat = 0
    private var lastColumnX: CGFloat = 0
    private var totalDocHeight: CGFloat = 0
    private var isAdjustingBoundsInternally = false
    private var lastObservedClipOriginY: CGFloat = 0
    private var lastUserUpwardScrollUptime: TimeInterval = 0
    private var isScrollSettled: Bool = true
    private var lastClipScrollUptime: TimeInterval = 0

    nonisolated(unsafe) private var boundsObserver: NSObjectProtocol?
    nonisolated(unsafe) private var contentResizeObserver: NSObjectProtocol?
    nonisolated(unsafe) private var prewarmTimer: DispatchSourceTimer?
    nonisolated(unsafe) private var scrollSettleTimer: DispatchSourceTimer?
    nonisolated(unsafe) private var promotionTimer: DispatchSourceTimer?

    fileprivate var mountedRowCountForDebug: Int {
        // Count live rows + active-band tiled rows not currently backed by a live host
        let activeRect = clipView.bounds.insetBy(dx: 0, dy: -mountOverdrawMargin)
        let activeRange = visibleRowRange(in: activeRect)
        var count = mountedRows.count
        for idx in activeRange where idx < items.count {
            let rid = items[idx].id
            if mountedRows[rid] == nil, mountedTileLayersById[rid] != nil {
                count += 1
            }
        }
        return count
    }

    fileprivate var mountedLiveRowCountForDebug: Int { mountedRows.count }
    fileprivate var residentTileRowCountForDebug: Int { mountedTileLayersById.count }
    fileprivate var rowCountForDebug: Int { items.count }

    fileprivate var warmedRowCountForDebug: Int {
        guard !items.isEmpty, lastColumnWidth > 1 else { return cachedTilesById.count }
        let centerIdx = prewarmCenterIndex()
        var visited = 0
        var count = 0
        let maxRadius = items.count
        outer: for offset in 0..<maxRadius where visited < maxCachedHostCount {
            let candidates = offset == 0 ? [centerIdx] : [centerIdx - offset, centerIdx + offset]
            for idx in candidates {
                guard idx >= 0, idx < items.count else { continue }
                visited += 1
                if visited > maxCachedHostCount { break outer }
                if isItemWarmed(items[idx]) {
                    count += 1
                }
            }
        }
        return count
    }

    fileprivate var isPrewarmTimerActiveForDebug: Bool {
        prewarmTimer != nil
    }

    fileprivate func triggerPrewarmCheckForDebug() {
        schedulePrewarmIfNeeded()
    }

    fileprivate var isUserScrolledAwayFromBottomForDebug: Bool {
        isUserScrolledAwayFromBottom
    }

    fileprivate var mountedRowFramesForDebug: [String: NSRect] {
        var out: [String: NSRect] = [:]
        out.reserveCapacity(mountedRows.count)
        for (rid, entry) in mountedRows where entry.host.superview === documentView && !entry.host.isHidden {
            out[rid] = entry.host.frame
        }
        return out
    }

    fileprivate var metricFramesForDebug: [String: NSRect] {
        var out: [String: NSRect] = [:]
        out.reserveCapacity(metrics.count)
        for m in metrics {
            out[m.id] = NSRect(x: lastColumnX, y: m.minY, width: lastColumnWidth, height: m.height)
        }
        return out
    }

    fileprivate var visibleOverlappingTileRowCountForDebug: Int {
        var count = 0
        for rowId in mountedRows.keys {
            if let layers = mountedTileLayersById[rowId], layers.contains(where: { !$0.isHidden }) {
                count += 1
            }
        }
        return count
    }

    public override var isFlipped: Bool { true }

    deinit {
        prewarmTimer?.cancel()
        scrollSettleTimer?.cancel()
        promotionTimer?.cancel()
        if let boundsObserver {
            NotificationCenter.default.removeObserver(boundsObserver)
        }
        if let contentResizeObserver {
            NotificationCenter.default.removeObserver(contentResizeObserver)
        }
    }

    public override init(frame frameRect: NSRect) {
        super.init(frame: frameRect)
        setupHierarchy()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func currentBackingScale() -> CGFloat {
        let s = window?.backingScaleFactor ?? NSScreen.main?.backingScaleFactor ?? 2.0
        return max(1.0, min(3.0, s))
    }

    // Offscreen scroll tiles share a fixed byte budget. At rest the visible rows
    // are promoted to native-resolution hosts, independently of this scale.
    private func scrollTileScale() -> CGFloat {
        guard !metrics.isEmpty, lastColumnWidth >= 16 else { return currentBackingScale() }
        let start = max(0, min(prewarmCenterIndex() - maxCachedHostCount / 2, metrics.count - maxCachedHostCount))
        let end = min(metrics.count, start + maxCachedHostCount)
        let height = metrics[end - 1].maxY - metrics[start].minY
        let budget = CGFloat(maxTileMemoryBytes - tilePrewarmHeadroomBytes)
        // Allow for row-stride alignment and fractional slice heights.
        let fit = sqrt(budget / (4 * (lastColumnWidth + 16) * max(1, height)))
        return min(currentBackingScale(), max(1, floor(fit * 4) / 4))
    }

    private func setupHierarchy() {
        wantsLayer = true

        clipView.drawsBackground = true
        clipView.wantsLayer = true
        clipView.postsBoundsChangedNotifications = true

        documentView.container = self
        documentView.wantsLayer = true
        documentView.layer?.isOpaque = true
        documentView.layer?.actions = Self.disabledLayerActions
        documentView.translatesAutoresizingMaskIntoConstraints = true
        documentView.frame = NSRect(x: 0, y: 0, width: 600, height: 400)

        tileBackdropView.wantsLayer = true
        tileBackdropView.layer?.isOpaque = true
        tileBackdropView.layer?.actions = Self.disabledLayerActions
        tileBackdropView.translatesAutoresizingMaskIntoConstraints = true
        tileBackdropView.frame = documentView.bounds
        documentView.addSubview(tileBackdropView)

        scrollView.container = self
        scrollView.contentView = clipView
        scrollView.documentView = documentView
        scrollView.drawsBackground = true
        scrollView.wantsLayer = true
        scrollView.hasVerticalScroller = true
        scrollView.hasHorizontalScroller = false
        scrollView.autohidesScrollers = true
        scrollView.scrollerStyle = .overlay
        scrollView.usesPredominantAxisScrolling = true
        scrollView.automaticallyAdjustsContentInsets = false
        scrollView.translatesAutoresizingMaskIntoConstraints = true
        scrollView.frame = bounds
        scrollView.autoresizingMask = [.width, .height]
        scrollView.onUserScrollWheel = { [weak self] in
            self?.cancelProgrammaticScrollForUserInput()
        }

        addSubview(scrollView)

        scrollToBottomButton.isHidden = true
        scrollToBottomButton.alphaValue = 0
        scrollToBottomTargetHidden = true
        scrollToBottomButton.onTap = { [weak self] in
            guard let self else { return }
            self.scrollView.suppressMomentumUntilNewGesture = true
            self.isUserScrolledAwayFromBottom = false
            self.lastUserUpwardScrollUptime = 0
            self.scrollToBottom(animated: self.window?.isVisible ?? false)
        }
        addSubview(scrollToBottomButton)

        applyOpaqueBackgroundColors()
        MiloScrollActivityTracker.shared.observeScrollView(scrollView)

        boundsObserver = NotificationCenter.default.addObserver(
            forName: NSView.boundsDidChangeNotification,
            object: clipView,
            queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.clipBoundsDidChange()
            }
        }

        contentResizeObserver = NotificationCenter.default.addObserver(
            forName: .miloVirtualRowContentResized,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.remeasureMountedLiveRows()
            }
        }
    }

    private func remeasureMountedLiveRows() {
        guard !mountedRows.isEmpty, lastColumnWidth > 1 else { return }
        var changed = false
        for (rowId, entry) in mountedRows {
            guard let idx = itemIndexById[rowId], idx < metrics.count else { continue }
            let item = items[idx]
            guard !item.canRasterizeWhileScrolling else { continue }
            let measured = measureViewHeight(item.makeView(), width: lastColumnWidth)
            if abs(measured - metrics[idx].height) > 1.5 {
                MiloVirtualRowHeightCache.shared.setHeight(
                    measured,
                    scope: scopeKey,
                    rowId: item.id,
                    revisionKey: item.revisionKey,
                    width: lastColumnWidth
                )
                lastHeightsById[item.id] = measured
                _ = entry
                changed = true
            }
        }
        guard changed else { return }
        let wasNearBottom = !isUserScrolledAwayFromBottom && (lastReportedNearBottom ?? computeNearBottom())
        rebuildLayoutMetrics(allowSyncBudget: true)
        if isStreamingPinEnabled {
            _ = followActiveTurnAnchor(wasPinnedBeforeRebuild: wasNearBottom)
        } else if wasNearBottom && canAutoFollowBottom {
            scrollToBottom(animated: false)
        }
        updateVisibleRows()
    }

    private var canAutoFollowBottom: Bool {
        guard !isUserScrolledAwayFromBottom else { return false }
        if MiloScrollActivityTracker.shared.isUserLiveScrolling { return false }
        if lastUserUpwardScrollUptime > 0,
           (ProcessInfo.processInfo.systemUptime - lastUserUpwardScrollUptime) < 0.25 {
            return false
        }
        return true
    }

    fileprivate func handleIncomingScrollWheel(_ event: NSEvent) {
        let dy = event.scrollingDeltaY
        let dx = event.scrollingDeltaX
        guard abs(dy) >= abs(dx) else { return }
        if dy > 0.15 {
            lastUserUpwardScrollUptime = ProcessInfo.processInfo.systemUptime
            let clipH = clipView.bounds.height > 1 ? clipView.bounds.height : bounds.height
            let maxY = max(0, totalDocHeight - clipH)
            if maxY > 1.0 {
                isUserScrolledAwayFromBottom = true
                initialScrollVerifyGeneration &+= 1
                cancelProgrammaticScrollForUserInput()
            }
        }
    }

    fileprivate func findNestedHorizontalScrollView(atWindowPoint windowPoint: NSPoint) -> NSScrollView? {
        guard window != nil, !mountedRows.isEmpty else { return nil }
        let docPoint = documentView.convert(windowPoint, from: nil)
        let probeRect = NSRect(x: docPoint.x - 1, y: docPoint.y - 1, width: 2, height: 2)
        let range = visibleRowRange(in: probeRect)
        for idx in range where idx < items.count {
            guard let entry = mountedRows[items[idx].id], entry.host.frame.contains(docPoint) else { continue }
            if let hit = Self.deepestHorizontalScrollView(in: entry.host, windowPoint: windowPoint, excluding: scrollView) {
                return hit
            }
        }
        return nil
    }

    private static func deepestHorizontalScrollView(
        in root: NSView,
        windowPoint: NSPoint,
        excluding outerScroll: NSScrollView
    ) -> NSScrollView? {
        guard !root.isHidden, root.alphaValue > 0.01 else { return nil }
        let local = root.convert(windowPoint, from: nil)
        guard root.bounds.contains(local) else { return nil }
        for sub in root.subviews.reversed() {
            if let deeper = deepestHorizontalScrollView(in: sub, windowPoint: windowPoint, excluding: outerScroll) {
                return deeper
            }
        }
        if let sv = root as? NSScrollView, sv !== outerScroll {
            let docW = sv.documentView?.frame.width ?? 0
            if docW > sv.contentView.bounds.width + 1.0 {
                return sv
            }
        }
        return nil
    }

    private func resolveTurnAnchorMinY(viewportHeight: CGFloat) -> CGFloat? {
        let maxUserH = max(1, viewportHeight) * MiloAnchoredStreamScrollMath.maxUserAnchorViewportRatio
        if let uid = streamAnchorUserRowId,
           let idx = itemIndexById[uid],
           idx < metrics.count {
            let m = metrics[idx]
            if m.height > 0.5 && m.height <= maxUserH {
                return m.minY
            }
        }
        if let rid = streamAnchorReplyRowId,
           let idx = itemIndexById[rid],
           idx < metrics.count {
            return metrics[idx].minY
        }
        return nil
    }

    @discardableResult
    private func followActiveTurnAnchor(wasPinnedBeforeRebuild: Bool) -> Bool {
        initialScrollVerifyGeneration &+= 1
        guard !isUserScrolledAwayFromBottom,
              !isProgrammaticScrollAnimating,
              canAutoFollowBottom,
              bounds.width > 10, bounds.height > 10 else {
            return false
        }
        let clipH = clipView.bounds.height > 1 ? clipView.bounds.height : bounds.height
        let maxY = max(0, totalDocHeight - clipH)
        let curY = clipView.bounds.origin.y
        let distFromBottom = max(0, maxY - curY)
        guard distFromBottom > 0.5 else { return false }

        if streamAnchorUserRowId == nil && streamAnchorReplyRowId == nil {
            guard wasPinnedBeforeRebuild else { return false }
            scrollToBottom(animated: false)
            return true
        }

        let anchorMinY = resolveTurnAnchorMinY(viewportHeight: clipH)
        let anchorTopInViewport = anchorMinY.map { $0 - curY }
        let delta = MiloAnchoredStreamScrollMath.computeFollowDelta(
            distanceFromBottom: distFromBottom,
            anchorTopInViewport: anchorTopInViewport,
            topAnchorLimit: topPadding
        )
        guard delta > 0.5 else { return false }
        let targetY = min(maxY, curY + delta)
        isAdjustingBoundsInternally = true
        clipView.scroll(to: NSPoint(x: 0, y: targetY))
        scrollView.reflectScrolledClipView(clipView)
        lastObservedClipOriginY = clipView.bounds.origin.y
        isAdjustingBoundsInternally = false
        return true
    }

    private func applyOpaqueBackgroundColors() {
        let nsBg = NSColor(palette.bgChat)
        let cgBg = nsBg.cgColor
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        scrollView.backgroundColor = nsBg
        clipView.backgroundColor = nsBg
        documentView.layer?.backgroundColor = cgBg
        tileBackdropView.layer?.backgroundColor = cgBg
        CATransaction.commit()
        scrollToBottomButton.applyPalette(palette)
    }

    public static func scrollToBottomButtonFrame(in bounds: CGRect, buttonSize: CGFloat = 34) -> CGRect {
        let x = max(8, floor((bounds.width - buttonSize) * 0.5))
        let y = max(8, bounds.height - 16 - buttonSize)
        return CGRect(x: x, y: y, width: buttonSize, height: buttonSize)
    }

    private func positionScrollToBottomButton() {
        let nextFrame = Self.scrollToBottomButtonFrame(in: bounds)
        if scrollToBottomButton.frame != nextFrame {
            scrollToBottomButton.frame = nextFrame
        }
    }

    private func ensureScrollViewSizedToBounds() {
        guard bounds.width > 1, bounds.height > 1 else { return }
        if scrollView.frame != bounds {
            scrollView.frame = bounds
        }
        if abs(clipView.bounds.width - bounds.width) > 0.5 || abs(clipView.bounds.height - bounds.height) > 0.5 {
            let prevAdjusting = isAdjustingBoundsInternally
            isAdjustingBoundsInternally = true
            scrollView.layoutSubtreeIfNeeded()
            isAdjustingBoundsInternally = prevAdjusting
        }
    }

    private func scrollToInitialLandingPosition() {
        let clipH = clipView.bounds.height > 1 ? clipView.bounds.height : bounds.height
        let maxY = max(0, totalDocHeight - clipH)
        var targetY = maxY
        if isStreamingPinEnabled, let anchorMinY = resolveTurnAnchorMinY(viewportHeight: clipH) {
            let anchorTopY = max(0, anchorMinY - topPadding)
            targetY = min(maxY, anchorTopY)
        }
        if abs(clipView.bounds.origin.y - targetY) > 0.5 {
            performScroll(toY: targetY, animated: false)
        } else {
            evaluateNearBottom()
            updateVisibleRows()
        }
    }

    private func scheduleInitialBottomVerify() {
        initialScrollVerifyGeneration &+= 1
        let gen = initialScrollVerifyGeneration
        DispatchQueue.main.async { [weak self] in
            MainActor.assumeIsolated {
                guard let self,
                      self.initialScrollVerifyGeneration == gen,
                      !self.isUserScrolledAwayFromBottom,
                      !MiloScrollActivityTracker.shared.isUserLiveScrolling,
                      self.pendingJumpAfterLayout == nil,
                      !self.items.isEmpty,
                      self.bounds.width > 10,
                      self.bounds.height > 10 else {
                    return
                }
                self.ensureScrollViewSizedToBounds()
                self.scrollToInitialLandingPosition()
            }
        }
    }

    public override func viewDidMoveToWindow() {
        super.viewDidMoveToWindow()
        if window == nil {
            stopPrewarmTimer()
            stopScrollSettleTimer()
            stopPromotionTimer()
        } else {
            applyOpaqueBackgroundColors()
            if needsInitialScrollToBottom && !items.isEmpty && bounds.width > 10 && bounds.height > 10 {
                ensureScrollViewSizedToBounds()
                needsInitialScrollToBottom = false
                isUserScrolledAwayFromBottom = false
                if let jump = pendingJumpAfterLayout, jump.seq != lastHandledJumpSeq {
                    performJump(jump)
                } else {
                    scrollToInitialLandingPosition()
                    scheduleInitialBottomVerify()
                }
                updateVisibleRows()
            }
            schedulePrewarmIfNeeded()
        }
    }

    private var lastObservedBackingScale: CGFloat = 0

    public override func viewDidChangeBackingProperties() {
        super.viewDidChangeBackingProperties()
        let native = currentBackingScale()
        if lastObservedBackingScale > 0 && abs(lastObservedBackingScale - native) > 0.05 {
            clearAllTiles()
            updateVisibleRows()
            schedulePrewarmIfNeeded()
        }
        lastObservedBackingScale = native
    }

    public override func layout() {
        super.layout()
        ensureScrollViewSizedToBounds()
        positionScrollToBottomButton()
        let size = bounds.size
        if size.width > 1, size.height > 1,
           abs(size.width - lastViewportSize.width) > 0.5 || abs(size.height - lastViewportSize.height) > 0.5 {
            let prevViewportHeight = lastViewportSize.height
            let wasPinnedToBottom = needsInitialScrollToBottom
                || (!isUserScrolledAwayFromBottom && (lastReportedNearBottom ?? computeNearBottom()))
            lastViewportSize = size
            lastPreparedRect = .zero
            rebuildLayoutMetrics(allowSyncBudget: true)
            if let jump = pendingJumpAfterLayout, jump.seq != lastHandledJumpSeq, size.width > 10, size.height > 10 {
                needsInitialScrollToBottom = false
                performJump(jump)
            } else if needsInitialScrollToBottom && size.width > 10 && size.height > 10 {
                if !items.isEmpty {
                    needsInitialScrollToBottom = false
                    isUserScrolledAwayFromBottom = false
                    scrollToInitialLandingPosition()
                    scheduleInitialBottomVerify()
                }
            } else if wasPinnedToBottom && !items.isEmpty && !MiloScrollActivityTracker.shared.isUserLiveScrolling {
                let viewportShrankVertically = prevViewportHeight > 1 && (prevViewportHeight - size.height) > 0.5
                if isStreamingPinEnabled && !viewportShrankVertically {
                    _ = followActiveTurnAnchor(wasPinnedBeforeRebuild: true)
                } else {
                    scrollToBottom(animated: false)
                }
            } else {
                applyPendingScopeOrJumpIfReady()
            }
            updateVisibleRows()
            schedulePrewarmIfNeeded()
        }
    }

    private func computeContentDigest() -> Int {
        var h = Hasher()
        h.combine(scopeKey)
        h.combine(paletteKey)
        h.combine(maxContentWidth)
        h.combine(horizontalPadding)
        h.combine(topPadding)
        h.combine(bottomPadding)
        h.combine(rowSpacing)
        h.combine(headerRevisionKey)
        h.combine(footerRevisionKey)
        h.combine(emptyRevisionKey)
        h.combine(keepMountedRowId)
        h.combine(chatSendStageUserRowId)
        h.combine(pendingJumpAfterLayout?.rowId)
        h.combine(items.count)
        for item in items {
            h.combine(item.id)
            h.combine(item.revisionKey)
            h.combine(item.spacingAfter)
        }
        return h.finalize()
    }

    fileprivate func apply(
        palette: MiloPalette,
        language: ResolvedLanguage,
        openURLAction: OpenURLAction,
        scopeKey: String,
        items: [MiloVirtualRowItem],
        maxContentWidth: CGFloat,
        horizontalPadding: CGFloat,
        topPadding: CGFloat,
        bottomPadding: CGFloat,
        rowSpacing: CGFloat,
        keepMountedRowId: String?,
        headerRevisionKey: Int?,
        footerRevisionKey: Int?,
        emptyRevisionKey: Int?,
        newMessageScrollToken: Int,
        streamPinToken: Int,
        isStreamingPinEnabled: Bool,
        streamAnchorUserRowId: String?,
        streamAnchorReplyRowId: String?,
        chatSendStageUserRowId: String?,
        chatSendStageTrigger: Int,
        scrollToBottomTrigger: Int,
        showsScrollToBottomButton: Bool,
        jumpRequest: MiloVirtualScrollJump?,
        onNearBottomChange: (@MainActor (Bool) -> Void)?,
        makeHeader: (@MainActor () -> AnyView)?,
        makeFooter: (@MainActor () -> AnyView)?,
        makeEmpty: (@MainActor () -> AnyView)?
    ) {
        let scopeChanged = (lastScopeKey != nil && lastScopeKey != scopeKey)
        let isInitialApply = (lastScopeKey == nil)
        let hadEmptyItems = self.items.isEmpty
        let wasPinnedBeforeRebuild = !isUserScrolledAwayFromBottom && (lastReportedNearBottom ?? computeNearBottom())
        let newMessageArrived = (lastNewMessageToken != nil && newMessageScrollToken > lastNewMessageToken!)
        let streamTicked = (lastStreamPinToken != nil && lastStreamPinToken != streamPinToken)
        let explicitScrollBottom = (lastScrollToBottomTrigger != nil && lastScrollToBottomTrigger != scrollToBottomTrigger)
        let sendStageTriggered = (lastChatSendStageTrigger != nil && lastChatSendStageTrigger != chatSendStageTrigger && chatSendStageUserRowId != nil)

        let nextPaletteKey = computePaletteKey(palette, language: language)
        let paletteChanged = (nextPaletteKey != self.paletteKey) || isInitialApply

        let hasValidBounds = bounds.width > 10 && bounds.height > 10
        let viewportW = max(200, bounds.width > 1 ? bounds.width : scrollView.bounds.width)
        let viewportH = max(200, bounds.height > 1 ? bounds.height : scrollView.bounds.height)
        let colW = floor(min(maxContentWidth, max(120, viewportW - horizontalPadding * 2)))

        // STREAMING TAIL FAST-PATH:
        // When only the mounted tail row's content/revision changed (same row count/IDs, geometry unchanged),
        // update the mounted tail hosting view ONCE and measure via fittingSize directly — eliminating
        // sizingController double-layout, height-cache churn, and duplicate full-list rebuilds every chunk!
        let canUseTailFastPath: Bool = {
            guard !scopeChanged, !isInitialApply, !paletteChanged,
                  !hadEmptyItems, !items.isEmpty,
                  items.count == self.items.count,
                  metrics.count == items.count,
                  !needsInitialScrollToBottom, !explicitScrollBottom, !sendStageTriggered,
                  pendingJumpAfterLayout == nil,
                  (jumpRequest == nil || jumpRequest?.seq == lastHandledJumpSeq),
                  headerRevisionKey == self.headerRevisionKey,
                  footerRevisionKey == self.footerRevisionKey,
                  emptyRevisionKey == self.emptyRevisionKey,
                  keepMountedRowId == self.keepMountedRowId,
                  chatSendStageUserRowId == self.chatSendStageUserRowId,
                  abs(colW - lastMetricsColumnWidth) <= 0.5,
                  abs(viewportH - lastMetricsViewportHeight) <= 0.5,
                  abs(maxContentWidth - self.maxContentWidth) <= 0.5,
                  abs(horizontalPadding - self.horizontalPadding) <= 0.5,
                  abs(topPadding - self.topPadding) <= 0.5,
                  abs(bottomPadding - self.bottomPadding) <= 0.5,
                  abs(rowSpacing - self.rowSpacing) <= 0.5 else {
                return false
            }
            let lastIdx = items.count - 1
            let newTail = items[lastIdx]
            let oldTail = self.items[lastIdx]
            guard newTail.id == oldTail.id,
                  newTail.spacingAfter == oldTail.spacingAfter,
                  newTail.revisionKey != oldTail.revisionKey,
                  mountedRows[newTail.id] != nil else {
                return false
            }
            for i in 0..<lastIdx {
                if items[i].id != self.items[i].id
                    || items[i].revisionKey != self.items[i].revisionKey
                    || items[i].spacingAfter != self.items[i].spacingAfter {
                    return false
                }
            }
            return true
        }()

        if canUseTailFastPath, let tailEntry = mountedRows[items[items.count - 1].id] {
            let lastIdx = items.count - 1
            let tailItem = items[lastIdx]
            self.palette = palette
            self.language = language
            self.openURLAction = openURLAction
            self.items = items
            self.showsScrollToBottomButton = showsScrollToBottomButton
            self.onNearBottomChange = onNearBottomChange
            self.makeHeader = makeHeader
            self.makeFooter = makeFooter
            self.makeEmpty = makeEmpty
            self.lastNewMessageToken = newMessageScrollToken
            self.lastStreamPinToken = streamPinToken
            self.lastScrollToBottomTrigger = scrollToBottomTrigger
            self.lastChatSendStageTrigger = chatSendStageTrigger
            self.isStreamingPinEnabled = isStreamingPinEnabled
            self.streamAnchorUserRowId = streamAnchorUserRowId
            self.streamAnchorReplyRowId = streamAnchorReplyRowId
            self.chatSendStageUserRowId = chatSendStageUserRowId

            if cachedTilesById[tailItem.id] != nil {
                removeTiles(for: tailItem.id)
            }
            // `tailEntry.host.sizingOptions = []` disables AppKit intrinsicContentSize (making `fittingSize`
            // unreliable or 0 -> 16pt). Always measure via `sizingController.sizeThatFits` and mount with
            // `pinToTop: true` so streaming tail height and top alignment match full layout 1:1.
            let tailView = tailItem.makeView()
            let measuredH = measureViewHeight(tailView, width: colW)
            MiloVirtualRowHeightCache.shared.setHeight(
                measuredH,
                scope: scopeKey,
                rowId: tailItem.id,
                revisionKey: tailItem.revisionKey,
                width: colW
            )
            tailEntry.host.appearance = NSAppearance(named: palette.isDark ? .darkAqua : .aqua)
            tailEntry.host.rootView = wrapView(tailView, width: colW, pinToTop: true)
            tailEntry.revisionKey = tailItem.revisionKey
            tailEntry.paletteKey = nextPaletteKey
            tailEntry.width = colW
            tailEntry.height = measuredH

            let oldH = metrics[lastIdx].height
            metrics[lastIdx].height = measuredH
            metrics[lastIdx].isExact = true
            lastHeightsById[tailItem.id] = measuredH

            let targetFrame = NSRect(x: lastColumnX, y: metrics[lastIdx].minY, width: colW, height: measuredH)
            if tailEntry.host.frame != targetFrame {
                tailEntry.host.frame = targetFrame
            }

            let delta = measuredH - oldH
            if abs(delta) > 0.5 {
                if footerFrameRect != .zero {
                    footerFrameRect.origin.y += delta
                    footerHost?.frame = footerFrameRect
                }
                let contentEndBeforePad = footerFrameRect != .zero ? footerFrameRect.maxY : metrics[lastIdx].maxY
                let stageSpacer = computeSendStageTrailingSpacer(contentEndY: contentEndBeforePad, viewportH: viewportH)
                let contentBottom = contentEndBeforePad + bottomPadding + stageSpacer
                let finalDocHeight = max(viewportH, contentBottom)
                totalDocHeight = finalDocHeight
                syncDocumentAndBackdropFrame(width: viewportW, height: finalDocHeight)
                layoutGeneration &+= 1
                lastMountedGeneration = layoutGeneration
            }
            lastContentDigest = computeContentDigest()

            if streamTicked && isStreamingPinEnabled && hasValidBounds && canAutoFollowBottom {
                if followActiveTurnAnchor(wasPinnedBeforeRebuild: wasPinnedBeforeRebuild) {
                    let newRange = visibleRowRange(in: clipView.bounds.insetBy(dx: 0, dy: -mountOverdrawMargin))
                    if newRange != lastMountedRange {
                        updateVisibleRows()
                    }
                }
            }
            if hasValidBounds {
                evaluateNearBottom()
            }
            return
        }

        self.palette = palette
        self.language = language
        self.openURLAction = openURLAction
        self.paletteKey = nextPaletteKey
        self.scopeKey = scopeKey
        self.items = items
        self.maxContentWidth = maxContentWidth
        self.horizontalPadding = horizontalPadding
        self.topPadding = topPadding
        self.bottomPadding = bottomPadding
        self.rowSpacing = rowSpacing
        self.keepMountedRowId = keepMountedRowId
        self.headerRevisionKey = headerRevisionKey
        self.footerRevisionKey = footerRevisionKey
        self.emptyRevisionKey = emptyRevisionKey
        self.showsScrollToBottomButton = showsScrollToBottomButton
        self.onNearBottomChange = onNearBottomChange
        self.makeHeader = makeHeader
        self.makeFooter = makeFooter
        self.makeEmpty = makeEmpty

        self.lastScopeKey = scopeKey
        self.lastNewMessageToken = newMessageScrollToken
        self.lastStreamPinToken = streamPinToken
        self.lastScrollToBottomTrigger = scrollToBottomTrigger
        self.lastChatSendStageTrigger = chatSendStageTrigger
        self.isStreamingPinEnabled = isStreamingPinEnabled
        self.streamAnchorUserRowId = streamAnchorUserRowId
        self.streamAnchorReplyRowId = streamAnchorReplyRowId
        self.chatSendStageUserRowId = chatSendStageUserRowId

        if paletteChanged {
            applyOpaqueBackgroundColors()
            clearAllTiles()
        }

        if scopeChanged {
            stopPrewarmTimer()
            stopScrollSettleTimer()
            stopPromotionTimer()
            cancelProgrammaticScrollForUserInput()
            lastPreparedRect = .zero
            lastClipScrollUptime = 0
            lastObservedClipOriginY = 0
            lastUserUpwardScrollUptime = 0
            isScrollSettled = true
            isUserScrolledAwayFromBottom = false
            pendingJumpAfterLayout = nil
            lastReportedNearBottom = true
            onNearBottomChange?(true)
            updateScrollToBottomButtonVisibility(isNear: true)
            needsInitialScrollToBottom = true
            recycleAllRows(clearKeyedCache: true)
            lastHeightsById.removeAll()
            lastContentDigest = nil
        } else if hadEmptyItems && !items.isEmpty {
            // Cold-start / snapshot arrival transitioning 0 -> N items in the same scope must land at the bottom.
            isUserScrolledAwayFromBottom = false
            needsInitialScrollToBottom = true
        }

        if let jumpRequest, jumpRequest.seq != lastHandledJumpSeq {
            pendingJumpAfterLayout = jumpRequest
        }

        if hasValidBounds {
            ensureScrollViewSizedToBounds()
        }

        let digest = computeContentDigest()

        let metricsNeedRebuild = scopeChanged
            || isInitialApply
            || paletteChanged
            || lastContentDigest != digest
            || abs(colW - lastMetricsColumnWidth) > 0.5
            || abs(viewportH - lastMetricsViewportHeight) > 0.5

        if metricsNeedRebuild {
            rebuildLayoutMetrics(allowSyncBudget: true)
        }

        var didScrollAction = false
        if isInitialApply || scopeChanged || (needsInitialScrollToBottom && !items.isEmpty) {
            if hasValidBounds {
                if let jump = pendingJumpAfterLayout, jump.seq != lastHandledJumpSeq {
                    needsInitialScrollToBottom = false
                    performJump(jump)
                    didScrollAction = true
                } else if !items.isEmpty {
                    needsInitialScrollToBottom = false
                    isUserScrolledAwayFromBottom = false
                    scrollToInitialLandingPosition()
                    scheduleInitialBottomVerify()
                    didScrollAction = true
                }
            }
        } else if let jump = pendingJumpAfterLayout, jump.seq != lastHandledJumpSeq, hasValidBounds {
            needsInitialScrollToBottom = false
            performJump(jump)
            didScrollAction = true
        } else if sendStageTriggered && hasValidBounds {
            isUserScrolledAwayFromBottom = false
            lastUserUpwardScrollUptime = 0
            didScrollAction = scrollSendStageUserToTop(animated: (window?.isVisible ?? false) && !NSWorkspace.shared.accessibilityDisplayShouldReduceMotion)
        } else if explicitScrollBottom && hasValidBounds {
            isUserScrolledAwayFromBottom = false
            lastUserUpwardScrollUptime = 0
            if !items.isEmpty {
                scrollToBottom(animated: window?.isVisible ?? false)
                didScrollAction = true
            }
        } else if newMessageArrived && hasValidBounds {
            if isStreamingPinEnabled {
                didScrollAction = followActiveTurnAnchor(wasPinnedBeforeRebuild: wasPinnedBeforeRebuild)
            } else if wasPinnedBeforeRebuild && canAutoFollowBottom {
                scrollToBottom(animated: false)
                didScrollAction = true
            }
        } else if streamTicked && isStreamingPinEnabled && hasValidBounds {
            didScrollAction = followActiveTurnAnchor(wasPinnedBeforeRebuild: wasPinnedBeforeRebuild)
        }

        if metricsNeedRebuild || didScrollAction
            || lastMountedGeneration != layoutGeneration
            || lastMountedKeepId != keepMountedRowId
            || lastMountedSettled != isScrollSettled {
            updateVisibleRows()
        }
        if hasValidBounds {
            evaluateNearBottom()
        }
        if metricsNeedRebuild {
            schedulePrewarmIfNeeded()
        }
    }

    private func computePaletteKey(_ p: MiloPalette, language: ResolvedLanguage) -> Int {
        var h = Hasher()
        h.combine(p.isDark)
        h.combine(p.accentHex)
        h.combine(p.userBubbleHex)
        h.combine(language.rawValue)
        return h.finalize()
    }

    private lazy var stableOpenURLAction: OpenURLAction = OpenURLAction { [weak self] url in
        if let action = self?.openURLAction {
            action.callAsFunction(url)
            return .handled
        }
        return MiloSafeURLRouter.handle(url, store: nil)
    }

    private func wrapView(_ raw: AnyView, width: CGFloat, pinToTop: Bool = true) -> AnyView {
        let base = raw
            .frame(width: width, alignment: .topLeading)
            .fixedSize(horizontal: false, vertical: true)
            .environment(\.miloPalette, palette)
            .environment(\.miloLanguage, language)
            .environment(\.openURL, stableOpenURLAction)
            .preferredColorScheme(palette.isDark ? .dark : .light)
        if pinToTop {
            return AnyView(
                base.frame(minWidth: width, maxWidth: width, maxHeight: .infinity, alignment: .topLeading)
            )
        }
        return AnyView(base)
    }

    private func measureViewHeight(_ raw: AnyView, width: CGFloat) -> CGFloat {
        sizingController.view.appearance = NSAppearance(named: palette.isDark ? .darkAqua : .aqua)
        sizingController.rootView = wrapView(raw, width: width, pinToTop: false)
        let size = sizingController.sizeThatFits(in: NSSize(width: width, height: 100_000))
        return max(16, ceil(size.height))
    }

    private func syncDocumentAndBackdropFrame(width: CGFloat, height: CGFloat) {
        let nextFrame = NSRect(x: 0, y: 0, width: width, height: height)
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        if documentView.frame != nextFrame {
            documentView.frame = nextFrame
        }
        if tileBackdropView.frame != nextFrame {
            tileBackdropView.frame = nextFrame
        }
        CATransaction.commit()
    }

    private func rebuildLayoutMetrics(allowSyncBudget: Bool) {
        let viewportW = max(200, bounds.width > 1 ? bounds.width : scrollView.bounds.width)
        let viewportH = max(200, bounds.height > 1 ? bounds.height : scrollView.bounds.height)

        let colW = floor(min(maxContentWidth, max(120, viewportW - horizontalPadding * 2)))
        let colX = floor((viewportW - colW) * 0.5)
        let widthChanged = abs(colW - lastColumnWidth) > 0.5
        lastColumnWidth = colW
        lastColumnX = colX

        if widthChanged {
            clearAllTiles()
        }

        var newIndexById: [String: Int] = [:]
        newIndexById.reserveCapacity(items.count)
        for (i, it) in items.enumerated() {
            newIndexById[it.id] = i
        }
        itemIndexById = newIndexById

        // Remove stale tile layers for deleted or modified items
        pruneInvalidTileLayers()

        if items.isEmpty {
            metrics = []
            headerFrameRect = .zero
            footerFrameRect = .zero

            let emptyH: CGFloat
            if let makeEmpty {
                sizingController.view.appearance = NSAppearance(named: palette.isDark ? .darkAqua : .aqua)
                let wrappedEmpty = AnyView(
                    makeEmpty()
                        .frame(maxWidth: maxContentWidth)
                        .frame(maxWidth: .infinity)
                        .padding(.horizontal, horizontalPadding)
                        .padding(.vertical, topPadding)
                        .frame(width: viewportW, alignment: .top)
                        .fixedSize(horizontal: false, vertical: true)
                        .environment(\.miloPalette, palette)
                        .environment(\.miloLanguage, language)
                        .preferredColorScheme(palette.isDark ? .dark : .light)
                )
                sizingController.rootView = wrappedEmpty
                let measuredH = ceil(sizingController.sizeThatFits(in: NSSize(width: viewportW, height: 100_000)).height)
                emptyH = max(viewportH, measuredH)
            } else {
                emptyH = viewportH
            }

            totalDocHeight = emptyH
            syncDocumentAndBackdropFrame(width: viewportW, height: emptyH)
            layoutGeneration &+= 1
            return
        }

        var cursorY = topPadding

        if let makeHeader {
            let hHeight = measureViewHeight(makeHeader(), width: colW)
            headerFrameRect = NSRect(x: colX, y: cursorY, width: colW, height: hHeight)
            cursorY += hHeight + rowSpacing
        } else {
            headerFrameRect = .zero
        }

        let tailStart = items.count <= 160 ? 0 : max(0, items.count - 48)
        let jumpTargetId = pendingJumpAfterLayout?.rowId
        var syncMeasurementsLeft = allowSyncBudget ? 160 : 0

        lastMetricsColumnWidth = colW
        lastMetricsViewportHeight = viewportH
        lastContentDigest = computeContentDigest()

        var newMetrics: [MiloVirtualRowMetric] = []
        newMetrics.reserveCapacity(items.count)

        let clipVisibleMinY = clipView.bounds.minY - mountOverdrawMargin
        let clipVisibleMaxY = clipView.bounds.maxY + mountOverdrawMargin

        for idx in 0..<items.count {
            let item = items[idx]
            let isPriority = (idx >= tailStart)
                || (item.id == jumpTargetId)
                || (item.id == keepMountedRowId)

            var h: CGFloat
            var isExact = false
            if let cached = MiloVirtualRowHeightCache.shared.height(
                scope: scopeKey,
                rowId: item.id,
                revisionKey: item.revisionKey,
                width: colW
            ) {
                h = cached
                isExact = true
            } else if isPriority && syncMeasurementsLeft > 0 {
                h = measureViewHeight(item.makeView(), width: colW)
                MiloVirtualRowHeightCache.shared.setHeight(
                    h,
                    scope: scopeKey,
                    rowId: item.id,
                    revisionKey: item.revisionKey,
                    width: colW
                )
                isExact = true
                syncMeasurementsLeft -= 1
            } else if let prevH = lastHeightsById[item.id] {
                h = prevH
            } else {
                h = max(44, item.estimatedHeight)
            }

            if !isExact && !needsInitialScrollToBottom && syncMeasurementsLeft > 0 && cursorY + h >= clipVisibleMinY && cursorY <= clipVisibleMaxY {
                h = measureViewHeight(item.makeView(), width: colW)
                MiloVirtualRowHeightCache.shared.setHeight(
                    h,
                    scope: scopeKey,
                    rowId: item.id,
                    revisionKey: item.revisionKey,
                    width: colW
                )
                isExact = true
                syncMeasurementsLeft -= 1
            }

            lastHeightsById[item.id] = h
            newMetrics.append(MiloVirtualRowMetric(id: item.id, minY: cursorY, height: h, isExact: isExact))
            cursorY += h
            if idx < items.count - 1 {
                cursorY += (item.spacingAfter ?? rowSpacing)
            }
        }

        if let makeFooter {
            cursorY += rowSpacing
            let fHeight = measureViewHeight(makeFooter(), width: colW)
            footerFrameRect = NSRect(x: colX, y: cursorY, width: colW, height: fHeight)
            cursorY += fHeight
        } else {
            footerFrameRect = .zero
        }

        let stageSpacer = computeSendStageTrailingSpacer(contentEndY: cursorY, viewportH: viewportH, usingMetrics: newMetrics)
        cursorY += bottomPadding + stageSpacer
        metrics = newMetrics
        let finalDocHeight = max(viewportH, cursorY)
        totalDocHeight = finalDocHeight

        let maxScrollY = max(0, finalDocHeight - viewportH)
        let prevOrigin = clipView.bounds.origin
        syncDocumentAndBackdropFrame(width: viewportW, height: finalDocHeight)
        repositionAllMountedTileLayers()
        reconcileMountedLiveRowsAfterMetricsRebuild(activeMinY: clipVisibleMinY, activeMaxY: clipVisibleMaxY)

        if prevOrigin.y > maxScrollY && !isAdjustingBoundsInternally {
            isAdjustingBoundsInternally = true
            clipView.scroll(to: NSPoint(x: 0, y: maxScrollY))
            scrollView.reflectScrolledClipView(clipView)
            lastObservedClipOriginY = clipView.bounds.origin.y
            isAdjustingBoundsInternally = false
        }

        layoutGeneration &+= 1
    }

    private func reconcileMountedLiveRowsAfterMetricsRebuild(activeMinY: CGFloat, activeMaxY: CGFloat) {
        guard !mountedRows.isEmpty else { return }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        for rowId in Array(mountedRows.keys) {
            guard let entry = mountedRows[rowId] else { continue }
            guard let idx = itemIndexById[rowId], idx < items.count, idx < metrics.count else {
                mountedRows.removeValue(forKey: rowId)
                entry.host.removeFromSuperview()
                cachedHostsById[rowId] = entry
                touchLRU(rowId)
                continue
            }
            let item = items[idx]
            let m = metrics[idx]
            let isInActiveBand = (m.maxY >= activeMinY && m.minY <= activeMaxY) || (rowId == keepMountedRowId)
            let isStaleContent = entry.revisionKey != item.revisionKey
                || entry.paletteKey != paletteKey
                || abs(entry.width - lastColumnWidth) > 0.5
            if isStaleContent && !isInActiveBand {
                mountedRows.removeValue(forKey: rowId)
                entry.host.removeFromSuperview()
                setTileLayersHidden(false, for: rowId)
                cachedHostsById[rowId] = entry
                touchLRU(rowId)
                continue
            }
            let targetFrame = NSRect(x: lastColumnX, y: m.minY, width: lastColumnWidth, height: m.height)
            if entry.host.frame != targetFrame {
                entry.host.frame = targetFrame
                entry.height = m.height
            }
        }
        CATransaction.commit()
    }

    private func ensureExactHeightForIndex(_ idx: Int, compensateAboveViewport: Bool) {
        guard idx >= 0, idx < items.count, idx < metrics.count, !metrics[idx].isExact else { return }
        let item = items[idx]
        let oldH = metrics[idx].height
        let measuredH: CGFloat
        if let cached = MiloVirtualRowHeightCache.shared.height(
            scope: scopeKey,
            rowId: item.id,
            revisionKey: item.revisionKey,
            width: lastColumnWidth
        ) {
            measuredH = cached
        } else {
            measuredH = measureViewHeight(item.makeView(), width: lastColumnWidth)
            MiloVirtualRowHeightCache.shared.setHeight(
                measuredH,
                scope: scopeKey,
                rowId: item.id,
                revisionKey: item.revisionKey,
                width: lastColumnWidth
            )
        }
        metrics[idx].isExact = true
        lastHeightsById[item.id] = measuredH

        let delta = measuredH - oldH
        guard abs(delta) > 0.5 else { return }

        let oldMinY = metrics[idx].minY
        metrics[idx].height = measuredH
        for j in (idx + 1)..<metrics.count {
            metrics[j].minY += delta
        }
        if footerFrameRect != .zero {
            footerFrameRect.origin.y += delta
        }
        let viewportW = max(200, bounds.width > 1 ? bounds.width : scrollView.bounds.width)
        let viewportH = max(200, bounds.height > 1 ? bounds.height : scrollView.bounds.height)
        totalDocHeight = max(viewportH, totalDocHeight + delta)

        syncDocumentAndBackdropFrame(width: viewportW, height: totalDocHeight)

        let selfId = metrics[idx].id
        if let ts = cachedTilesById[selfId], abs(ts.height - measuredH) > 0.5 {
            removeTiles(for: selfId)
        }

        CATransaction.begin()
        CATransaction.setDisableActions(true)
        if let selfEntry = mountedRows[selfId] {
            let selfFrame = NSRect(x: lastColumnX, y: metrics[idx].minY, width: lastColumnWidth, height: measuredH)
            if selfEntry.host.frame != selfFrame {
                selfEntry.host.frame = selfFrame
                selfEntry.height = measuredH
            }
        }
        for j in (idx + 1)..<metrics.count {
            let rid = metrics[j].id
            if let entry = mountedRows[rid] {
                entry.host.frame.origin.y = metrics[j].minY
            }
            if let layers = mountedTileLayersById[rid], let tileSet = cachedTilesById[rid] {
                for (layer, slice) in zip(layers, tileSet.slices) {
                    layer.frame.origin.y = metrics[j].minY + slice.yOffset
                }
            }
        }
        if let fHost = footerHost, footerFrameRect != .zero {
            fHost.frame = footerFrameRect
        }
        CATransaction.commit()

        if compensateAboveViewport && oldMinY < clipView.bounds.minY {
            let maxY = max(0, totalDocHeight - viewportH)
            let targetY = max(0, min(maxY, clipView.bounds.origin.y + delta))
            isAdjustingBoundsInternally = true
            clipView.scroll(to: NSPoint(x: 0, y: targetY))
            scrollView.reflectScrolledClipView(clipView)
            lastObservedClipOriginY = clipView.bounds.origin.y
            isAdjustingBoundsInternally = false
        } else if canAutoFollowBottom
            && pendingJumpAfterLayout == nil
            && (lastReportedNearBottom ?? false) {
            if isStreamingPinEnabled {
                _ = followActiveTurnAnchor(wasPinnedBeforeRebuild: true)
            } else {
                let maxY = max(0, totalDocHeight - viewportH)
                if abs(clipView.bounds.origin.y - maxY) > 0.5 {
                    isAdjustingBoundsInternally = true
                    clipView.scroll(to: NSPoint(x: 0, y: maxY))
                    scrollView.reflectScrolledClipView(clipView)
                    lastObservedClipOriginY = clipView.bounds.origin.y
                    isAdjustingBoundsInternally = false
                }
            }
        }

        layoutGeneration &+= 1
    }

    private func applyPendingScopeOrJumpIfReady() {
        if let jump = pendingJumpAfterLayout, jump.seq != lastHandledJumpSeq {
            performJump(jump)
        }
    }

    private func cancelProgrammaticScrollForUserInput() {
        guard isProgrammaticScrollAnimating else { return }
        programmaticScrollGeneration &+= 1
        isProgrammaticScrollAnimating = false
        let liveOrigin = clipView.layer?.presentation()?.bounds.origin ?? clipView.bounds.origin
        isAdjustingBoundsInternally = true
        NSAnimationContext.runAnimationGroup { ctx in
            ctx.duration = 0
            clipView.animator().setBoundsOrigin(liveOrigin)
        }
        clipView.scroll(to: liveOrigin)
        scrollView.reflectScrolledClipView(clipView)
        lastObservedClipOriginY = clipView.bounds.origin.y
        isAdjustingBoundsInternally = false
    }

    /// Hands off all rasterized live `NSHostingView` rows to their already-resident 2x Retina IOSurface
    /// CALayer tiles in ONE zero-layout atomic `CATransaction` at scroll start (hiding hosts without
    /// mutating `documentView.subviews` on Frame 0), then drains `pendingDetachHosts` 1-per-frame so
    /// Frame 0 stays well under 4ms AND 97%+ of 120Hz scroll frames run purely on the GPU (< 0.1ms P95).
    private func demoteAllTiledLiveRowsForActiveScroll() {
        guard !mountedRows.isEmpty else { return }
        var toDemote: [String] = []
        toDemote.reserveCapacity(mountedRows.count)
        for rowId in mountedRows.keys {
            if rowId == keepMountedRowId { continue }
            guard let idx = itemIndexById[rowId],
                  idx < items.count,
                  idx < metrics.count,
                  hasValidCompleteTileSet(for: items[idx], width: lastColumnWidth) else { continue }
            toDemote.append(rowId)
        }
        guard !toDemote.isEmpty else { return }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        for rowId in toDemote {
            if let idx = itemIndexById[rowId], idx < metrics.count {
                ensureTileLayersAttached(for: rowId, rowMinY: metrics[idx].minY)
            }
            if let entry = mountedRows.removeValue(forKey: rowId) {
                entry.host.isHidden = true
                setTileLayersHidden(false, for: rowId)
                pendingDetachHosts[rowId] = entry
            }
        }
        CATransaction.commit()
    }

    @discardableResult
    private func drainOnePendingDetachHost() -> Bool {
        guard let (rowId, entry) = pendingDetachHosts.first else { return false }
        pendingDetachHosts.removeValue(forKey: rowId)
        entry.host.isHidden = false
        entry.host.removeFromSuperview()
        if itemIndexById[rowId] != nil {
            cachedHostsById[rowId] = entry
            touchLRU(rowId)
        } else if blankReusePool.count < maxBlankPoolSize {
            blankReusePool.append(entry.host)
        }
        return true
    }

    private func clipBoundsDidChange() {
        let currentY = clipView.bounds.origin.y
        if isAdjustingBoundsInternally {
            lastObservedClipOriginY = currentY
            return
        }
        if isProgrammaticScrollAnimating {
            lastObservedClipOriginY = currentY
            evaluateNearBottom()
            updateVisibleRows()
            return
        }
        let dy = currentY - lastObservedClipOriginY
        lastObservedClipOriginY = currentY

        let wasSettled = isScrollSettled
        isScrollSettled = false
        lastClipScrollUptime = ProcessInfo.processInfo.systemUptime

        let clipH = clipView.bounds.height > 1 ? clipView.bounds.height : bounds.height
        let maxY = max(0, totalDocHeight - clipH)
        if maxY <= 1.0 {
            isUserScrolledAwayFromBottom = false
        } else if dy < -0.5 {
            isUserScrolledAwayFromBottom = true
            lastUserUpwardScrollUptime = lastClipScrollUptime
            initialScrollVerifyGeneration &+= 1
        } else if dy > 0.5 {
            let recentUpward = (lastClipScrollUptime - lastUserUpwardScrollUptime) < 0.12
            if !recentUpward && currentY >= maxY - 20.0 {
                isUserScrolledAwayFromBottom = false
            }
        } else if !computeNearBottom() {
            isUserScrolledAwayFromBottom = true
            initialScrollVerifyGeneration &+= 1
        }

        stopPrewarmTimer()
        stopPromotionTimer()
        startScrollSettleTimerIfNeeded()
        if wasSettled {
            demoteAllTiledLiveRowsForActiveScroll()
        } else if !pendingDetachHosts.isEmpty {
            _ = drainOnePendingDetachHost()
        }

        // Drop stale prepared rect only if viewport moved far past it
        if !lastPreparedRect.isEmpty,
           !lastPreparedRect.intersects(clipView.bounds.insetBy(dx: 0, dy: -keepOverdrawMargin)) {
            lastPreparedRect = .zero
        }

        evaluateNearBottom()
        updateVisibleRows()
    }

    fileprivate func prepareVisibleAndPrefetchRect(_ rect: NSRect) {
        // Record AppKit's responsive prefetch rect so clipBoundsDidChange() NEVER tears down what prepareContent just mounted
        lastPreparedRect = rect
        updateVisibleRows()
    }

    private func startScrollSettleTimerIfNeeded() {
        guard scrollSettleTimer == nil, window != nil else { return }
        let timer = DispatchSource.makeTimerSource(queue: .main)
        timer.schedule(deadline: .now() + .milliseconds(80), repeating: .milliseconds(80), leeway: .milliseconds(16))
        timer.setEventHandler { [weak self] in
            MainActor.assumeIsolated {
                self?.checkScrollSettle()
            }
        }
        scrollSettleTimer = timer
        timer.resume()
    }

    private func stopScrollSettleTimer() {
        scrollSettleTimer?.cancel()
        scrollSettleTimer = nil
    }

    private func checkScrollSettle() {
        guard !isScrollSettled else {
            stopScrollSettleTimer()
            return
        }
        guard !MiloScrollActivityTracker.shared.isScrolling else { return }
        // Wait 240ms after scroll ends so consecutive trackpad swipes NEVER hit live-host promotion stalls
        if ProcessInfo.processInfo.systemUptime - lastClipScrollUptime >= 0.24 {
            stopScrollSettleTimer()
            isScrollSettled = true
            updateVisibleRows()
            startStaggeredPromotionIfNeeded()
            schedulePrewarmIfNeeded()
        }
    }

    private func startStaggeredPromotionIfNeeded() {
        guard promotionTimer == nil, window != nil, isScrollSettled, !items.isEmpty else { return }
        let timer = DispatchSource.makeTimerSource(queue: .main)
        timer.schedule(deadline: .now() + .milliseconds(8), repeating: .milliseconds(24), leeway: .milliseconds(6))
        timer.setEventHandler { [weak self] in
            MainActor.assumeIsolated {
                self?.promoteOneVisibleRowStep()
            }
        }
        promotionTimer = timer
        timer.resume()
    }

    private func stopPromotionTimer() {
        promotionTimer?.cancel()
        promotionTimer = nil
    }

    private func promoteOneVisibleRowStep() {
        guard isScrollSettled, !MiloScrollActivityTracker.shared.isScrolling, window != nil else {
            stopPromotionTimer()
            return
        }
        // First prune at most 1 offscreen live row whose IOSurface tiles are already resident
        if pruneOneOffscreenTiledLiveRow() {
            return
        }
        let immediateRect = clipView.bounds.insetBy(dx: 0, dy: -24)
        let visRange = visibleRowRange(in: immediateRect)
        for idx in visRange where idx < items.count && idx < metrics.count {
            let item = items[idx]
            if mountedRows[item.id] == nil {
                let m = metrics[idx]
                let targetFrame = NSRect(x: lastColumnX, y: m.minY, width: lastColumnWidth, height: m.height)
                mountLiveRow(item: item, targetFrame: targetFrame, height: m.height)
                return // Promote at most 1 small row per 24ms tick -> zero perceptible hitch!
            }
        }
        stopPromotionTimer()
    }

    @discardableResult
    private func pruneOneOffscreenTiledLiveRow() -> Bool {
        if drainOnePendingDetachHost() {
            return true
        }
        let nearViewportRect = clipView.bounds.insetBy(dx: 0, dy: -24)
        for rowId in Array(mountedRows.keys) {
            if rowId == keepMountedRowId { continue }
            guard let idx = itemIndexById[rowId],
                  idx < items.count,
                  idx < metrics.count,
                  hasValidCompleteTileSet(for: items[idx], width: lastColumnWidth) else { continue }
            let m = metrics[idx]
            let rFrame = NSRect(x: lastColumnX, y: m.minY, width: lastColumnWidth, height: m.height)
            if !nearViewportRect.intersects(rFrame), let entry = mountedRows.removeValue(forKey: rowId) {
                entry.host.removeFromSuperview()
                setTileLayersHidden(false, for: rowId)
                cachedHostsById[rowId] = entry
                touchLRU(rowId)
                return true
            }
        }
        return false
    }

    fileprivate func promoteRowAtPointIfNeeded(_ localPoint: NSPoint) {
        guard !items.isEmpty, !metrics.isEmpty else { return }
        let probeRect = NSRect(x: localPoint.x - 1, y: localPoint.y - 1, width: 2, height: 2)
        let candidateRange = visibleRowRange(in: probeRect)
        for idx in candidateRange where idx < items.count && idx < metrics.count {
            let m = metrics[idx]
            let targetFrame = NSRect(x: lastColumnX, y: m.minY, width: lastColumnWidth, height: m.height)
            guard targetFrame.contains(localPoint) else { continue }
            let item = items[idx]
            if mountedRows[item.id] == nil {
                mountLiveRow(item: item, targetFrame: targetFrame, height: m.height)
                if let liveHost = mountedRows[item.id]?.host {
                    liveHost.layoutSubtreeIfNeeded()
                }
            }
            return
        }
    }

    private func computeNearBottom() -> Bool {
        let clipBounds = clipView.bounds
        if totalDocHeight <= clipBounds.height + 8.0 {
            return true
        }
        return clipBounds.maxY >= totalDocHeight - 64.0
    }

    private func updateScrollToBottomButtonVisibility(isNear: Bool) {
        let shouldHide = !showsScrollToBottomButton || isNear || items.isEmpty
        guard scrollToBottomTargetHidden != shouldHide else { return }
        scrollToBottomTargetHidden = shouldHide
        let animate = (window?.isVisible ?? false) && !NSWorkspace.shared.accessibilityDisplayShouldReduceMotion
        if !shouldHide {
            positionScrollToBottomButton()
            scrollToBottomButton.isHidden = false
            if animate {
                NSAnimationContext.runAnimationGroup { ctx in
                    ctx.duration = 0.16
                    ctx.timingFunction = CAMediaTimingFunction(name: .easeOut)
                    scrollToBottomButton.animator().alphaValue = 1.0
                }
            } else {
                scrollToBottomButton.alphaValue = 1.0
            }
        } else {
            if animate {
                NSAnimationContext.runAnimationGroup({ ctx in
                    ctx.duration = 0.16
                    ctx.timingFunction = CAMediaTimingFunction(name: .easeOut)
                    self.scrollToBottomButton.animator().alphaValue = 0.0
                }, completionHandler: { [weak self] in
                    Task { @MainActor in
                        guard let self, self.scrollToBottomTargetHidden else { return }
                        self.scrollToBottomButton.isHidden = true
                    }
                })
            } else {
                scrollToBottomButton.alphaValue = 0.0
                scrollToBottomButton.isHidden = true
            }
        }
    }

    private func evaluateNearBottom() {
        let near = computeNearBottom()
        updateScrollToBottomButtonVisibility(isNear: near)
        if lastReportedNearBottom != near {
            lastReportedNearBottom = near
            onNearBottomChange?(near)
        }
    }

    private func visibleRowRange(in rect: NSRect) -> Range<Int> {
        guard !metrics.isEmpty else { return 0..<0 }
        let minY = rect.minY
        let maxY = rect.maxY

        var lo = 0
        var hi = metrics.count
        while lo < hi {
            let mid = (lo + hi) >> 1
            if metrics[mid].maxY < minY {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        let start = lo
        if start >= metrics.count {
            return metrics.count..<metrics.count
        }

        lo = start
        hi = metrics.count
        while lo < hi {
            let mid = (lo + hi) >> 1
            if metrics[mid].minY <= maxY {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        return start..<lo
    }

    private func updateVisibleRows() {
        let viewportW = max(200, bounds.width > 1 ? bounds.width : scrollView.bounds.width)
        let viewportH = max(200, bounds.height > 1 ? bounds.height : scrollView.bounds.height)

        if items.isEmpty {
            recycleAllRows(clearKeyedCache: false)
            detachHeaderAndFooter()
            mountEmptyState(viewportW: viewportW, viewportH: viewportH)
            updateScrollToBottomButtonVisibility(isNear: true)
            return
        }

        detachEmptyState()

        let baseMountRect = clipView.bounds.insetBy(dx: 0, dy: -mountOverdrawMargin)
        let mountRect: NSRect
        if !lastPreparedRect.isEmpty && lastPreparedRect.intersects(clipView.bounds.insetBy(dx: 0, dy: -keepOverdrawMargin)) {
            mountRect = baseMountRect.union(lastPreparedRect)
        } else {
            mountRect = baseMountRect
        }
        let keepRect = clipView.bounds.insetBy(dx: 0, dy: -keepOverdrawMargin).union(mountRect)

        // Ensure exact heights for rows inside mountRect
        var mountRange = visibleRowRange(in: mountRect)
        var measuredAny = false
        for idx in mountRange where !metrics[idx].isExact {
            ensureExactHeightForIndex(idx, compensateAboveViewport: true)
            measuredAny = true
        }
        if measuredAny {
            let refreshedBase = clipView.bounds.insetBy(dx: 0, dy: -mountOverdrawMargin)
            let refreshedMount = (!lastPreparedRect.isEmpty && lastPreparedRect.intersects(clipView.bounds.insetBy(dx: 0, dy: -keepOverdrawMargin)))
                ? refreshedBase.union(lastPreparedRect)
                : refreshedBase
            mountRange = visibleRowRange(in: refreshedMount)
        }

        syncHeaderAndFooter(in: mountRect)

        // ULTRA-FAST PATH during active scrolling:
        // If layoutGeneration, keepMountedRowId, and settle state are unchanged, AND every row in mountRange
        // is already covered by either resident IOSurface CALayer tiles OR a mounted live host, AND no mounted
        // live row fell outside keepRect -> ZERO WORK (0.005ms)!
        if lastMountedGeneration == layoutGeneration
            && lastMountedKeepId == keepMountedRowId
            && lastMountedSettled == isScrollSettled
            && !isScrollSettled {
            let keepRange = visibleRowRange(in: keepRect)
            var allMountedLiveInKeep = true
            for rowId in mountedRows.keys {
                if rowId == keepMountedRowId { continue }
                guard let idx = itemIndexById[rowId], keepRange.contains(idx) else {
                    allMountedLiveInKeep = false
                    break
                }
            }
            if allMountedLiveInKeep {
                var allMountCovered = true
                for idx in mountRange {
                    let item = items[idx]
                    if let entry = mountedRows[item.id] {
                        let m = metrics[idx]
                        let expectedFrame = NSRect(x: lastColumnX, y: m.minY, width: lastColumnWidth, height: m.height)
                        if entry.revisionKey == item.revisionKey
                            && entry.paletteKey == paletteKey
                            && entry.host.frame == expectedFrame {
                            continue
                        }
                        allMountCovered = false
                        break
                    }
                    if item.canRasterizeWhileScrolling,
                       item.id != keepMountedRowId,
                       mountedTileLayersById[item.id] != nil,
                       hasValidCompleteTileSet(for: item, width: lastColumnWidth) {
                        continue
                    }
                    allMountCovered = false
                    break
                }
                if allMountCovered {
                    lastMountedRange = mountRange
                    return
                }
            }
        }

        let keepRange = visibleRowRange(in: keepRect)

        // Detach ONLY live rows that left keepRect (and are not keepMountedRowId), OR stale rows outside mountRange.
        // Rate-limit normal keepRect eviction to at most 1 live row per active scroll frame so a sudden 7,000pt jump
        // NEVER triggers a 15-row batch removeFromSuperview() layout stall!
        let maxDetachThisFrame = isScrollSettled ? Int.max : 1
        var detachedCount = 0
        let mountedLiveKeys = Array(mountedRows.keys)
        for rowId in mountedLiveKeys {
            if rowId == keepMountedRowId { continue }
            let isDeleted = itemIndexById[rowId] == nil
            var isStaleOutsideMount = false
            let shouldKeepLive: Bool
            if let idx = itemIndexById[rowId], idx < items.count, idx < metrics.count {
                if let entry = mountedRows[rowId] {
                    let stale = entry.revisionKey != items[idx].revisionKey
                        || entry.paletteKey != paletteKey
                        || abs(entry.width - lastColumnWidth) > 0.5
                    if stale && !mountRange.contains(idx) {
                        isStaleOutsideMount = true
                    }
                }
                shouldKeepLive = !isStaleOutsideMount && keepRange.contains(idx)
            } else {
                shouldKeepLive = false
            }
            if !shouldKeepLive {
                if !isDeleted && !isStaleOutsideMount && detachedCount >= maxDetachThisFrame {
                    if let idx = itemIndexById[rowId], idx < metrics.count, let entry = mountedRows[rowId] {
                        let m = metrics[idx]
                        let targetFrame = NSRect(x: lastColumnX, y: m.minY, width: lastColumnWidth, height: m.height)
                        if entry.host.frame != targetFrame {
                            entry.host.frame = targetFrame
                            entry.height = m.height
                        }
                    }
                    continue
                }
                if let entry = mountedRows.removeValue(forKey: rowId) {
                    entry.host.removeFromSuperview()
                    if !isDeleted {
                        setTileLayersHidden(false, for: rowId)
                    }
                    cachedHostsById[rowId] = entry
                    touchLRU(rowId)
                    if !isDeleted && !isStaleOutsideMount {
                        detachedCount += 1
                    }
                }
            } else if let idx = itemIndexById[rowId], idx < metrics.count,
                      !mountRange.contains(idx),
                      let entry = mountedRows[rowId] {
                let m = metrics[idx]
                let targetFrame = NSRect(x: lastColumnX, y: m.minY, width: lastColumnWidth, height: m.height)
                if entry.host.frame != targetFrame {
                    entry.host.frame = targetFrame
                    entry.height = m.height
                }
            }
        }

        var desiredIndices: [Int] = Array(mountRange)
        if let keepId = keepMountedRowId,
           let keepIdx = itemIndexById[keepId],
           !mountRange.contains(keepIdx) {
            if !metrics[keepIdx].isExact {
                ensureExactHeightForIndex(keepIdx, compensateAboveViewport: true)
            }
            desiredIndices.append(keepIdx)
        }

        let viewportImmediateRect = clipView.bounds.insetBy(dx: 0, dy: -24)

        for idx in desiredIndices where idx < items.count && idx < metrics.count {
            let item = items[idx]
            let m = metrics[idx]
            let targetFrame = NSRect(x: lastColumnX, y: m.minY, width: lastColumnWidth, height: m.height)

            // Keep already-mounted live row updated in place (zero downgrade flash)
            if mountedRows[item.id] != nil {
                mountLiveRow(item: item, targetFrame: targetFrame, height: m.height)
                continue
            }

            let mustUseLiveHost = !item.canRasterizeWhileScrolling
                || item.id == keepMountedRowId
                || (isScrollSettled && viewportImmediateRect.intersects(targetFrame))

            if !mustUseLiveHost, hasValidCompleteTileSet(for: item, width: lastColumnWidth) {
                ensureTileLayersAttached(for: item.id, rowMinY: m.minY)
                touchLRU(item.id)
            } else {
                mountLiveRow(item: item, targetFrame: targetFrame, height: m.height)
            }
        }

        lastMountedRange = mountRange
        lastMountedGeneration = layoutGeneration
        lastMountedKeepId = keepMountedRowId
        lastMountedSettled = isScrollSettled
    }

    private func mountLiveRow(item: MiloVirtualRowItem, targetFrame: NSRect, height: CGFloat) {
        let pinToTop = item.canRasterizeWhileScrolling
        if let entry = mountedRows[item.id] {
            if entry.revisionKey != item.revisionKey
                || entry.paletteKey != paletteKey
                || abs(entry.width - lastColumnWidth) > 0.5 {
                entry.host.appearance = NSAppearance(named: palette.isDark ? .darkAqua : .aqua)
                entry.host.rootView = wrapView(item.makeView(), width: lastColumnWidth, pinToTop: pinToTop)
                entry.revisionKey = item.revisionKey
                entry.paletteKey = paletteKey
                entry.width = lastColumnWidth
            }
            if entry.host.frame != targetFrame {
                entry.host.frame = targetFrame
                entry.height = height
            }
            cachedHostsById[item.id] = entry
            touchLRU(item.id)
        } else if let pending = pendingDetachHosts.removeValue(forKey: item.id) {
            if pending.revisionKey != item.revisionKey
                || pending.paletteKey != paletteKey
                || abs(pending.width - lastColumnWidth) > 0.5 {
                pending.host.appearance = NSAppearance(named: palette.isDark ? .darkAqua : .aqua)
                pending.host.rootView = wrapView(item.makeView(), width: lastColumnWidth, pinToTop: pinToTop)
                pending.revisionKey = item.revisionKey
                pending.paletteKey = paletteKey
                pending.width = lastColumnWidth
            }
            if pending.host.frame != targetFrame {
                pending.host.frame = targetFrame
                pending.height = height
            }
            pending.host.isHidden = false
            if pending.host.superview !== documentView {
                documentView.addSubview(pending.host)
            }
            mountedRows[item.id] = pending
            cachedHostsById[item.id] = pending
            touchLRU(item.id)
        } else if let cached = cachedHostsById[item.id] {
            if stagingAttachedHostId == item.id {
                detachStagingHost()
            }
            if cached.revisionKey != item.revisionKey
                || cached.paletteKey != paletteKey
                || abs(cached.width - lastColumnWidth) > 0.5 {
                cached.host.appearance = NSAppearance(named: palette.isDark ? .darkAqua : .aqua)
                cached.host.rootView = wrapView(item.makeView(), width: lastColumnWidth, pinToTop: pinToTop)
                cached.revisionKey = item.revisionKey
                cached.paletteKey = paletteKey
                cached.width = lastColumnWidth
            }
            if cached.host.frame != targetFrame {
                cached.host.frame = targetFrame
                cached.height = height
            }
            cached.host.isHidden = false
            documentView.addSubview(cached.host)
            mountedRows[item.id] = cached
            touchLRU(item.id)
        } else {
            let host = acquireHostView(for: item, width: lastColumnWidth)
            host.isHidden = false
            host.frame = targetFrame
            documentView.addSubview(host)
            let entry = MountedRowEntry(
                host: host,
                rowId: item.id,
                revisionKey: item.revisionKey,
                paletteKey: paletteKey,
                width: lastColumnWidth,
                height: height
            )
            mountedRows[item.id] = entry
            cachedHostsById[item.id] = entry
            touchLRU(item.id)
        }
        // Hide resident IOSurface tile layers while the transparent live NSHostingView is mounted on top
        // so text and icons are NEVER double-composited.
        setTileLayersHidden(true, for: item.id)
    }

    // MARK: - Zero-Copy IOSurface 512pt CALayer Tiling

    private func setTileLayersHidden(_ hidden: Bool, for rowId: String) {
        guard let layers = mountedTileLayersById[rowId] else { return }
        var needsUpdate = false
        for l in layers where l.isHidden != hidden {
            needsUpdate = true
            break
        }
        guard needsUpdate else { return }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        for l in layers where l.isHidden != hidden {
            l.isHidden = hidden
        }
        CATransaction.commit()
    }

    private func hasValidCompleteTileSet(for item: MiloVirtualRowItem, width: CGFloat) -> Bool {
        guard item.canRasterizeWhileScrolling,
              let ts = cachedTilesById[item.id],
              ts.isComplete,
              ts.revisionKey == item.revisionKey,
              ts.paletteKey == paletteKey,
              abs(ts.width - width) <= 0.5 else {
            return false
        }
        return !ts.slices.isEmpty
    }

    private func hasValidCachedHost(for item: MiloVirtualRowItem) -> Bool {
        guard let cached = cachedHostsById[item.id] else { return false }
        return cached.revisionKey == item.revisionKey
            && cached.paletteKey == paletteKey
            && abs(cached.width - lastColumnWidth) <= 0.5
    }

    private func isItemWarmed(_ item: MiloVirtualRowItem) -> Bool {
        if !item.canRasterizeWhileScrolling {
            return hasValidCachedHost(for: item)
        }
        return hasValidCompleteTileSet(for: item, width: lastColumnWidth)
    }

    private func ensureTileLayersAttached(for rowId: String, rowMinY: CGFloat) {
        guard let ts = cachedTilesById[rowId], ts.isComplete else { return }
        guard let rootLayer = tileBackdropView.layer else { return }

        let shouldHide = mountedRows[rowId] != nil
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        if let existing = mountedTileLayersById[rowId], existing.count == ts.slices.count {
            for (layer, slice) in zip(existing, ts.slices) {
                let target = CGRect(x: lastColumnX, y: rowMinY + slice.yOffset, width: lastColumnWidth, height: slice.height)
                if layer.frame != target {
                    layer.frame = target
                }
                if layer.isHidden != shouldHide {
                    layer.isHidden = shouldHide
                }
            }
        } else {
            if let stale = mountedTileLayersById.removeValue(forKey: rowId) {
                for l in stale { l.removeFromSuperlayer() }
            }
            var newLayers: [CALayer] = []
            newLayers.reserveCapacity(ts.slices.count)
            for slice in ts.slices {
                let l = CALayer()
                l.isOpaque = true
                l.isHidden = shouldHide
                l.actions = Self.disabledLayerActions
                l.contentsScale = slice.scale
                l.contentsGravity = .resize
                l.frame = CGRect(x: lastColumnX, y: rowMinY + slice.yOffset, width: lastColumnWidth, height: slice.height)
                l.contents = slice.surface
                rootLayer.addSublayer(l)
                newLayers.append(l)
            }
            mountedTileLayersById[rowId] = newLayers
        }
        CATransaction.commit()
    }

    private func repositionAllMountedTileLayers() {
        guard !mountedTileLayersById.isEmpty else { return }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        for (rowId, layers) in mountedTileLayersById {
            guard let idx = itemIndexById[rowId],
                  idx < metrics.count,
                  let ts = cachedTilesById[rowId],
                  layers.count == ts.slices.count else { continue }
            let rowMinY = metrics[idx].minY
            for (layer, slice) in zip(layers, ts.slices) {
                let target = CGRect(x: lastColumnX, y: rowMinY + slice.yOffset, width: lastColumnWidth, height: slice.height)
                if layer.frame != target {
                    layer.frame = target
                }
            }
        }
        CATransaction.commit()
    }

    private func removeTiles(for rowId: String) {
        if let layers = mountedTileLayersById.removeValue(forKey: rowId) {
            CATransaction.begin()
            CATransaction.setDisableActions(true)
            for l in layers {
                l.contents = nil
                l.removeFromSuperlayer()
            }
            CATransaction.commit()
        }
        if let removed = cachedTilesById.removeValue(forKey: rowId) {
            totalTileMemoryBytes = max(0, totalTileMemoryBytes - removed.totalBytes)
        }
    }

    private func pruneInvalidTileLayers() {
        let keys = Array(cachedTilesById.keys)
        for rowId in keys {
            guard let idx = itemIndexById[rowId], idx < items.count else {
                removeTiles(for: rowId)
                continue
            }
            let item = items[idx]
            guard let ts = cachedTilesById[rowId] else { continue }
            if !item.canRasterizeWhileScrolling
                || ts.revisionKey != item.revisionKey
                || ts.paletteKey != paletteKey
                || abs(ts.width - lastColumnWidth) > 0.5 {
                removeTiles(for: rowId)
            }
        }
    }

    private func clearAllTiles() {
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        for layers in mountedTileLayersById.values {
            for l in layers {
                l.contents = nil
                l.removeFromSuperlayer()
            }
        }
        CATransaction.commit()
        mountedTileLayersById.removeAll()
        cachedTilesById.removeAll()
        totalTileMemoryBytes = 0
    }

    private func evictFarthestTilesIfOverBudget() {
        guard totalTileMemoryBytes > maxTileMemoryBytes else { return }
        let centerY = clipView.bounds.midY
        let keepRect = clipView.bounds.insetBy(dx: 0, dy: -keepOverdrawMargin)

        // Sort eviction candidates farthest from viewport first; never evict rows intersecting keepRect
        var candidates: [(rowId: String, dist: CGFloat)] = []
        candidates.reserveCapacity(cachedTilesById.count)
        for rowId in cachedTilesById.keys {
            guard let idx = itemIndexById[rowId], idx < metrics.count else {
                removeTiles(for: rowId)
                continue
            }
            let m = metrics[idx]
            if m.maxY >= keepRect.minY && m.minY <= keepRect.maxY {
                continue
            }
            candidates.append((rowId, abs(m.minY + m.height * 0.5 - centerY)))
        }
        candidates.sort { $0.dist > $1.dist }

        for c in candidates where totalTileMemoryBytes > maxTileMemoryBytes {
            removeTiles(for: c.rowId)
        }
    }

    /// Renders ALL 512pt slices of a pure SwiftUI row directly into zero-copy opaque BGRA IOSurfaces
    /// using SwiftUI.ImageRenderer — 4x faster than NSHostingView layout+display and creates zero AppKit views.
    private func renderRowTilesViaImageRenderer(
        item: MiloVirtualRowItem,
        width: CGFloat,
        height: CGFloat,
        scale: CGFloat
    ) -> RowTileSet? {
        guard width >= 16, height >= 8 else { return nil }
        let bgRGBA = NSColor(palette.bgChat).usingColorSpace(.sRGB)
        let bgR = bgRGBA?.redComponent ?? (palette.isDark ? 0.055 : 1.0)
        let bgG = bgRGBA?.greenComponent ?? (palette.isDark ? 0.055 : 1.0)
        let bgB = bgRGBA?.blueComponent ?? (palette.isDark ? 0.067 : 1.0)

        let renderer = ImageRenderer(content: wrapView(item.makeView(), width: width, pinToTop: false))
        renderer.scale = scale

        var slices: [TileSlice] = []
        var rowTotalBytes = 0
        renderer.render { renderedSize, drawFn in
            var yTop: CGFloat = 0
            while yTop < height {
                let sliceH = min(tileSliceHeight, height - yTop)
                let wPx = max(1, Int((width * scale).rounded()))
                let hPx = max(1, Int((sliceH * scale).rounded()))
                let bytesPerRow = (wPx * 4 + 63) & ~63
                let allocSize = bytesPerRow * hPx

                let props: [String: Int] = [
                    kIOSurfaceWidth as String: wPx,
                    kIOSurfaceHeight as String: hPx,
                    kIOSurfaceBytesPerElement as String: 4,
                    kIOSurfaceBytesPerRow as String: bytesPerRow,
                    kIOSurfaceAllocSize as String: allocSize,
                    kIOSurfacePixelFormat as String: Int(kCVPixelFormatType_32BGRA)
                ]
                guard let surfaceRef = IOSurfaceCreate(props as CFDictionary) else {
                    yTop += sliceH
                    continue
                }
                let surface = unsafeBitCast(surfaceRef, to: IOSurface.self)

                surface.lock(options: [], seed: nil)
                if let ctx = CGContext(
                    data: surface.baseAddress,
                    width: wPx,
                    height: hPx,
                    bitsPerComponent: 8,
                    bytesPerRow: surface.bytesPerRow,
                    space: Self.sRGBColorSpace,
                    bitmapInfo: Self.surfaceBitmapInfo
                ) {
                    ctx.setFillColor(red: bgR, green: bgG, blue: bgB, alpha: 1.0)
                    ctx.fill(CGRect(x: 0, y: 0, width: wPx, height: hPx))
                    ctx.scaleBy(x: scale, y: scale)
                    // Pin visual top of renderedSize (CG y = renderedSize.height) to yTop = 0 so ceiled
                    // fractional row heights never shift tile content downward relative to top-pinned live hosts.
                    let cgBottomY = renderedSize.height - (yTop + sliceH)
                    ctx.translateBy(x: 0, y: -cgBottomY)
                    drawFn(ctx)
                }
                surface.unlock(options: [], seed: nil)

                slices.append(TileSlice(
                    yOffset: yTop,
                    height: sliceH,
                    surface: surface,
                    scale: scale,
                    byteSize: allocSize
                ))
                rowTotalBytes += allocSize
                yTop += sliceH
            }
        }

        guard !slices.isEmpty else { return nil }
        totalTileMemoryBytes += rowTotalBytes
        return RowTileSet(
            rowId: item.id,
            revisionKey: item.revisionKey,
            paletteKey: paletteKey,
            width: width,
            height: height,
            scale: scale,
            slices: slices,
            nextYOffset: height,
            isComplete: true,
            totalBytes: rowTotalBytes
        )
    }

    /// Fallback for rows containing nested AppKit views/ScrollViews: renders a `<= 512pt` slice via fast cacheDisplay into IOSurface.
    private func renderSliceIntoIOSurface(
        host: NSHostingView<AnyView>,
        width: CGFloat,
        yOffset: CGFloat,
        sliceHeight: CGFloat,
        scale: CGFloat
    ) -> TileSlice? {
        let wPx = max(1, Int((width * scale).rounded()))
        let hPx = max(1, Int((sliceHeight * scale).rounded()))
        let bytesPerRow = (wPx * 4 + 63) & ~63
        let allocSize = bytesPerRow * hPx

        let props: [String: Int] = [
            kIOSurfaceWidth as String: wPx,
            kIOSurfaceHeight as String: hPx,
            kIOSurfaceBytesPerElement as String: 4,
            kIOSurfaceBytesPerRow as String: bytesPerRow,
            kIOSurfaceAllocSize as String: allocSize,
            kIOSurfacePixelFormat as String: Int(kCVPixelFormatType_32BGRA)
        ]
        guard let surfaceRef = IOSurfaceCreate(props as CFDictionary) else { return nil }
        let surface = unsafeBitCast(surfaceRef, to: IOSurface.self)

        let bgRGBA = NSColor(palette.bgChat).usingColorSpace(.sRGB)
        let bgR = bgRGBA?.redComponent ?? (palette.isDark ? 0.055 : 1.0)
        let bgG = bgRGBA?.greenComponent ?? (palette.isDark ? 0.055 : 1.0)
        let bgB = bgRGBA?.blueComponent ?? (palette.isDark ? 0.067 : 1.0)

        let sliceRect = NSRect(x: 0, y: yOffset, width: width, height: sliceHeight)

        // cacheDisplay is ~2.1x faster than displayIgnoringOpacity for layer-backed NSHostingView.
        // Guard against mixed-DPI multi-monitor setups where the offscreen staging window's backing
        // scale differs from the active window's backing scale by allocating an exact-pixel rep.
        let cachedCG: CGImage? = {
            let rep: NSBitmapImageRep?
            if let nativeRep = host.bitmapImageRepForCachingDisplay(in: sliceRect),
               nativeRep.pixelsWide == wPx && nativeRep.pixelsHigh == hPx {
                rep = nativeRep
            } else {
                let exactRep = NSBitmapImageRep(
                    bitmapDataPlanes: nil,
                    pixelsWide: wPx,
                    pixelsHigh: hPx,
                    bitsPerSample: 8,
                    samplesPerPixel: 4,
                    hasAlpha: true,
                    isPlanar: false,
                    colorSpaceName: .deviceRGB,
                    bytesPerRow: 0,
                    bitsPerPixel: 0
                )
                exactRep?.size = sliceRect.size
                rep = exactRep
            }
            guard let rep else { return nil }
            host.cacheDisplay(in: sliceRect, to: rep)
            return rep.cgImage
        }()

        surface.lock(options: [], seed: nil)
        defer { surface.unlock(options: [], seed: nil) }

        guard let ctx = CGContext(
            data: surface.baseAddress,
            width: wPx,
            height: hPx,
            bitsPerComponent: 8,
            bytesPerRow: surface.bytesPerRow,
            space: Self.sRGBColorSpace,
            bitmapInfo: Self.surfaceBitmapInfo
        ) else {
            return nil
        }

        // Fill opaque canvas background first so tile CALayer is 100% opaque (zero WindowServer alpha blending!)
        ctx.setFillColor(red: bgR, green: bgG, blue: bgB, alpha: 1.0)
        ctx.fill(CGRect(x: 0, y: 0, width: wPx, height: hPx))

        if let cg = cachedCG {
            ctx.draw(cg, in: CGRect(x: 0, y: 0, width: wPx, height: hPx))
        } else {
            ctx.scaleBy(x: scale, y: scale)
            ctx.translateBy(x: 0, y: sliceHeight)
            ctx.scaleBy(x: 1, y: -1)
            ctx.translateBy(x: 0, y: -yOffset)
            let nsCtx = NSGraphicsContext(cgContext: ctx, flipped: true)
            NSGraphicsContext.saveGraphicsState()
            NSGraphicsContext.current = nsCtx
            host.displayIgnoringOpacity(sliceRect, in: nsCtx)
            NSGraphicsContext.restoreGraphicsState()
        }

        return TileSlice(
            yOffset: yOffset,
            height: sliceHeight,
            surface: surface,
            scale: scale,
            byteSize: allocSize
        )
    }

    private func acquireHostView(for item: MiloVirtualRowItem, width: CGFloat) -> NSHostingView<AnyView> {
        let pinToTop = item.canRasterizeWhileScrolling
        if let reused = blankReusePool.popLast() {
            reused.isHidden = false
            reused.layerContentsRedrawPolicy = .onSetNeedsDisplay
            reused.appearance = NSAppearance(named: palette.isDark ? .darkAqua : .aqua)
            reused.rootView = wrapView(item.makeView(), width: width, pinToTop: pinToTop)
            return reused
        }
        let host = NSHostingView(rootView: wrapView(item.makeView(), width: width, pinToTop: pinToTop))
        host.sizingOptions = []
        host.wantsLayer = true
        host.layerContentsRedrawPolicy = .onSetNeedsDisplay
        host.translatesAutoresizingMaskIntoConstraints = true
        host.appearance = NSAppearance(named: palette.isDark ? .darkAqua : .aqua)
        return host
    }

    private func touchLRU(_ rowId: String) {
        if hostCacheLRU.last != rowId {
            if let existingIdx = hostCacheLRU.firstIndex(of: rowId) {
                hostCacheLRU.remove(at: existingIdx)
            }
            hostCacheLRU.append(rowId)
        }
        while cachedHostsById.count > maxCachedHostCount, !hostCacheLRU.isEmpty {
            if let evictPos = hostCacheLRU.firstIndex(where: { mountedRows[$0] == nil }) {
                let evictId = hostCacheLRU.remove(at: evictPos)
                if let evicted = cachedHostsById.removeValue(forKey: evictId),
                   blankReusePool.count < maxBlankPoolSize {
                    blankReusePool.append(evicted.host)
                }
            } else {
                break
            }
        }
    }

    // MARK: - Strict Time-Budgeted Offscreen Tile Prewarmer (Zero Main-Thread Stalls)

    private func prewarmCenterIndex() -> Int {
        if !lastMountedRange.isEmpty {
            return min(max(0, (lastMountedRange.lowerBound + lastMountedRange.upperBound) / 2), max(0, items.count - 1))
        }
        return max(0, items.count - 1)
    }

    /// Walks outward from `centerIdx` up to `maxCachedHostCount` rows, returning the nearest unwarmed row.
    /// Shared by BOTH `schedulePrewarmIfNeeded()` and `prewarmStep()` so conversations with >128 rows never
    /// enter an infinite 8ms prewarm timer spin.
    private func nextUnwarmedRowIndex(centerIdx: Int) -> Int? {
        guard !items.isEmpty, metrics.count == items.count, lastColumnWidth >= 16 else { return nil }
        var visited = 0
        let maxRadius = items.count
        for offset in 0..<maxRadius where visited < maxCachedHostCount {
            let candidates = offset == 0 ? [centerIdx] : [centerIdx - offset, centerIdx + offset]
            for idx in candidates {
                guard idx >= 0, idx < items.count else { continue }
                visited += 1
                if visited > maxCachedHostCount { return nil }
                guard metrics[idx].height >= 8 else { continue }
                if !isItemWarmed(items[idx]) {
                    return idx
                }
            }
        }
        return nil
    }

    private func schedulePrewarmIfNeeded() {
        guard window != nil, !items.isEmpty, lastColumnWidth >= 16, metrics.count == items.count else {
            stopPrewarmTimer()
            return
        }
        if totalTileMemoryBytes >= maxTileMemoryBytes - tilePrewarmHeadroomBytes {
            stopPrewarmTimer()
            return
        }
        guard nextUnwarmedRowIndex(centerIdx: prewarmCenterIndex()) != nil else {
            stopPrewarmTimer()
            return
        }
        guard prewarmTimer == nil else { return }
        let timer = DispatchSource.makeTimerSource(queue: .main)
        timer.schedule(deadline: .now() + .milliseconds(8), repeating: .milliseconds(8), leeway: .milliseconds(2))
        timer.setEventHandler { [weak self] in
            MainActor.assumeIsolated {
                self?.prewarmStep()
            }
        }
        prewarmTimer = timer
        timer.resume()
    }

    private func detachStagingHost() {
        if let h = stagingAttachedHost, h.superview === MiloOffscreenTileStaging.shared.container {
            h.removeFromSuperview()
        }
        stagingAttachedHost = nil
        stagingAttachedHostId = nil
    }

    private func stopPrewarmTimer() {
        prewarmTimer?.cancel()
        prewarmTimer = nil
        detachStagingHost()
    }

    private func prewarmStep() {
        guard window != nil, !items.isEmpty, lastColumnWidth >= 16, metrics.count == items.count else {
            stopPrewarmTimer()
            return
        }
        // Pause immediately during active scrolling or recent scroll momentum so we NEVER compete with 120Hz frames
        if MiloScrollActivityTracker.shared.isScrolling || !isScrollSettled {
            detachStagingHost()
            return
        }
        if lastClipScrollUptime > 0 && (ProcessInfo.processInfo.systemUptime - lastClipScrollUptime) < 0.16 {
            detachStagingHost()
            return
        }
        // Never trigger infinite evict->rewarm loops once resident tile memory approaches cap
        if totalTileMemoryBytes >= maxTileMemoryBytes - tilePrewarmHeadroomBytes {
            stopPrewarmTimer()
            return
        }

        let centerIdx = prewarmCenterIndex()
        guard let startIdx = nextUnwarmedRowIndex(centerIdx: centerIdx) else {
            // Drain any remaining offscreen tiled live hosts before stopping prewarm so only visible rows stay live.
            if !pruneOneOffscreenTiledLiveRow() {
                stopPrewarmTimer()
            }
            return
        }

        // Prune at most 1 offscreen live NSHostingView whose IOSurface tiles are already resident so live hosts never pile up
        _ = pruneOneOffscreenTiledLiveRow()

        // Strict 3.5ms per-tick budget: never exceeds half of a 120Hz (8.33ms) frame!
        let tickBudgetSec = 0.0035
        let tickStart = CFAbsoluteTimeGetCurrent()
        let distantScale = scrollTileScale()
        let nativeScale = currentBackingScale()
        let nearViewportRect = clipView.bounds.insetBy(dx: 0, dy: -220)
        let staging = MiloOffscreenTileStaging.shared

        var idxToWork: Int? = startIdx
        while let idx = idxToWork {
            if totalTileMemoryBytes >= maxTileMemoryBytes - tilePrewarmHeadroomBytes {
                stopPrewarmTimer()
                return
            }

            let item = items[idx]
            let m = metrics[idx]
            guard m.height >= 8, lastColumnWidth >= 16 else { break }

            // Non-rasterizable rows just warm their cached host offscreen
            if !item.canRasterizeWhileScrolling {
                if !hasValidCachedHost(for: item) {
                    detachStagingHost()
                    let host = acquireHostView(for: item, width: lastColumnWidth)
                    staging.ensureCapacity(width: lastColumnWidth, height: m.height)
                    host.frame = NSRect(x: 0, y: 0, width: lastColumnWidth, height: m.height)
                    staging.container.addSubview(host)
                    host.layoutSubtreeIfNeeded()
                    host.removeFromSuperview()
                    let entry = MountedRowEntry(
                        host: host, rowId: item.id, revisionKey: item.revisionKey,
                        paletteKey: paletteKey, width: lastColumnWidth, height: m.height
                    )
                    cachedHostsById[item.id] = entry
                    touchLRU(item.id)
                }
                break
            }

            // Keep nearby scroll previews sharp and fit distant rows in the cache.
            let near = m.maxY >= nearViewportRect.minY && m.minY <= nearViewportRect.maxY
            let scale = near ? nativeScale : distantScale

            // FAST PATH: Pure SwiftUI row -> SwiftUI.ImageRenderer directly into zero-copy IOSurface tiles!
            // 4x faster than NSHostingView layout+display and avoids allocating an AppKit view hierarchy during prewarm.
            if item.prefersImageRenderer && m.height <= 1_600 {
                removeTiles(for: item.id)
                if let builtSet = renderRowTilesViaImageRenderer(
                    item: item,
                    width: lastColumnWidth,
                    height: m.height,
                    scale: scale
                ) {
                    cachedTilesById[item.id] = builtSet
                    ensureTileLayersAttached(for: item.id, rowMinY: m.minY)
                    evictFarthestTilesIfOverBudget()
                }
                if CFAbsoluteTimeGetCurrent() - tickStart >= tickBudgetSec {
                    break
                }
                idxToWork = nextUnwarmedRowIndex(centerIdx: centerIdx)
                continue
            }

            // Prepare or resume RowTileSet for this row
            var tileSet: RowTileSet
            if let existing = cachedTilesById[item.id],
               existing.revisionKey == item.revisionKey,
               existing.paletteKey == paletteKey,
               abs(existing.width - lastColumnWidth) <= 0.5,
               abs(existing.height - m.height) <= 0.5,
               abs(existing.scale - scale) <= 0.05 {
                tileSet = existing
            } else {
                removeTiles(for: item.id)
                tileSet = RowTileSet(
                    rowId: item.id,
                    revisionKey: item.revisionKey,
                    paletteKey: paletteKey,
                    width: lastColumnWidth,
                    height: m.height,
                    scale: scale,
                    slices: [],
                    nextYOffset: 0,
                    isComplete: false,
                    totalBytes: 0
                )
            }

            // Obtain a laid-out host WITHOUT touching the visible documentView
            let host: NSHostingView<AnyView>
            let mountedLive = mountedRows[item.id] != nil
            if let liveEntry = mountedRows[item.id] {
                detachStagingHost()
                host = liveEntry.host
                if liveEntry.revisionKey != item.revisionKey
                    || liveEntry.paletteKey != paletteKey
                    || abs(liveEntry.width - lastColumnWidth) > 0.5 {
                    host.appearance = NSAppearance(named: palette.isDark ? .darkAqua : .aqua)
                    host.rootView = wrapView(item.makeView(), width: lastColumnWidth)
                    liveEntry.revisionKey = item.revisionKey
                    liveEntry.paletteKey = paletteKey
                    liveEntry.width = lastColumnWidth
                }
                host.layoutSubtreeIfNeeded()
            } else if stagingAttachedHostId == item.id,
                      let attached = stagingAttachedHost,
                      attached.superview === staging.container,
                      hasValidCachedHost(for: item) {
                host = attached
            } else {
                detachStagingHost()
                let needsHostUpdate = !hasValidCachedHost(for: item)
                if let existingHost = cachedHostsById[item.id]?.host {
                    host = existingHost
                    if needsHostUpdate {
                        host.appearance = NSAppearance(named: palette.isDark ? .darkAqua : .aqua)
                        host.rootView = wrapView(item.makeView(), width: lastColumnWidth)
                    }
                } else {
                    host = acquireHostView(for: item, width: lastColumnWidth)
                }
                staging.ensureCapacity(width: lastColumnWidth, height: m.height)
                host.frame = NSRect(x: 0, y: 0, width: lastColumnWidth, height: m.height)
                staging.container.addSubview(host)
                host.layoutSubtreeIfNeeded()
                stagingAttachedHost = host
                stagingAttachedHostId = item.id
            }

            // Render 1+ 512pt slices within our 3.5ms tick budget
            var sliceFailed = false
            while tileSet.nextYOffset < m.height {
                let remaining = m.height - tileSet.nextYOffset
                let sliceH = min(tileSliceHeight, remaining)
                guard let slice = renderSliceIntoIOSurface(
                    host: host,
                    width: lastColumnWidth,
                    yOffset: tileSet.nextYOffset,
                    sliceHeight: sliceH,
                    scale: scale
                ) else {
                    // Never advance nextYOffset or mark complete on IOSurface failure; fall back to live view.
                    sliceFailed = true
                    break
                }
                tileSet.slices.append(slice)
                tileSet.totalBytes += slice.byteSize
                totalTileMemoryBytes += slice.byteSize
                tileSet.nextYOffset += sliceH
                if CFAbsoluteTimeGetCurrent() - tickStart >= tickBudgetSec {
                    break
                }
            }
            if sliceFailed {
                stopPrewarmTimer()
                return
            }

            if tileSet.nextYOffset >= m.height {
                tileSet.isComplete = true
            }

            if !mountedLive {
                cachedHostsById[item.id] = MountedRowEntry(
                    host: host,
                    rowId: item.id,
                    revisionKey: item.revisionKey,
                    paletteKey: paletteKey,
                    width: lastColumnWidth,
                    height: m.height
                )
                touchLRU(item.id)
                if tileSet.isComplete {
                    detachStagingHost()
                }
            }

            cachedTilesById[item.id] = tileSet
            if tileSet.isComplete {
                ensureTileLayersAttached(for: item.id, rowMinY: m.minY)
                evictFarthestTilesIfOverBudget()
            }

            if CFAbsoluteTimeGetCurrent() - tickStart >= tickBudgetSec {
                break
            }

            // If we still have spare budget (< 3.5ms, e.g., tiny user bubble took 0.7ms), pick next unwarmed row
            idxToWork = nextUnwarmedRowIndex(centerIdx: centerIdx)
        }
    }

    private func syncHeaderAndFooter(in activeRect: NSRect) {
        if let makeHeader, headerFrameRect != .zero, activeRect.intersects(headerFrameRect) {
            let hKey = headerRevisionKey ?? 0
            if let host = headerHost {
                if lastHeaderKey != hKey || abs(host.frame.width - headerFrameRect.width) > 0.5 || lastHeaderPaletteKey != paletteKey {
                    host.appearance = NSAppearance(named: palette.isDark ? .darkAqua : .aqua)
                    host.rootView = wrapView(makeHeader(), width: headerFrameRect.width)
                    lastHeaderKey = hKey
                    lastHeaderPaletteKey = paletteKey
                }
                if host.frame != headerFrameRect {
                    host.frame = headerFrameRect
                }
            } else {
                let host = NSHostingView(rootView: wrapView(makeHeader(), width: headerFrameRect.width))
                host.sizingOptions = []
                host.wantsLayer = true
                host.translatesAutoresizingMaskIntoConstraints = true
                host.appearance = NSAppearance(named: palette.isDark ? .darkAqua : .aqua)
                host.frame = headerFrameRect
                documentView.addSubview(host)
                headerHost = host
                lastHeaderKey = hKey
                lastHeaderPaletteKey = paletteKey
            }
        } else if let host = headerHost {
            host.removeFromSuperview()
            headerHost = nil
        }

        if let makeFooter, footerFrameRect != .zero, activeRect.intersects(footerFrameRect) {
            let fKey = footerRevisionKey ?? 0
            if let host = footerHost {
                if lastFooterKey != fKey || abs(host.frame.width - footerFrameRect.width) > 0.5 || lastFooterPaletteKey != paletteKey {
                    host.appearance = NSAppearance(named: palette.isDark ? .darkAqua : .aqua)
                    host.rootView = wrapView(makeFooter(), width: footerFrameRect.width)
                    lastFooterKey = fKey
                    lastFooterPaletteKey = paletteKey
                }
                if host.frame != footerFrameRect {
                    host.frame = footerFrameRect
                }
            } else {
                let host = NSHostingView(rootView: wrapView(makeFooter(), width: footerFrameRect.width))
                host.sizingOptions = []
                host.wantsLayer = true
                host.translatesAutoresizingMaskIntoConstraints = true
                host.appearance = NSAppearance(named: palette.isDark ? .darkAqua : .aqua)
                host.frame = footerFrameRect
                documentView.addSubview(host)
                footerHost = host
                lastFooterKey = fKey
                lastFooterPaletteKey = paletteKey
            }
        } else if let host = footerHost {
            host.removeFromSuperview()
            footerHost = nil
        }
    }

    private func mountEmptyState(viewportW: CGFloat, viewportH: CGFloat) {
        guard let makeEmpty else {
            detachEmptyState()
            return
        }
        let eKey = emptyRevisionKey ?? 0
        let targetFrame = NSRect(x: 0, y: 0, width: viewportW, height: totalDocHeight)
        let wrapped = AnyView(
            makeEmpty()
                .frame(maxWidth: maxContentWidth)
                .frame(maxWidth: .infinity)
                .padding(.horizontal, horizontalPadding)
                .padding(.vertical, topPadding)
                .frame(width: viewportW, alignment: .top)
                .fixedSize(horizontal: false, vertical: true)
                .frame(width: viewportW)
                .frame(minHeight: viewportH, alignment: .center)
                .environment(\.miloPalette, palette)
                .environment(\.miloLanguage, language)
                .preferredColorScheme(palette.isDark ? .dark : .light)
        )

        if let host = emptyHost {
            if lastEmptyKey != eKey
                || lastEmptyPaletteKey != paletteKey
                || abs(lastEmptyWidth - viewportW) > 0.5
                || abs(lastEmptyHeight - totalDocHeight) > 0.5 {
                host.appearance = NSAppearance(named: palette.isDark ? .darkAqua : .aqua)
                host.rootView = wrapped
                lastEmptyKey = eKey
                lastEmptyPaletteKey = paletteKey
                lastEmptyWidth = viewportW
                lastEmptyHeight = totalDocHeight
            }
            if host.frame != targetFrame {
                host.frame = targetFrame
            }
        } else {
            let host = NSHostingView(rootView: wrapped)
            host.sizingOptions = []
            host.wantsLayer = true
            host.translatesAutoresizingMaskIntoConstraints = true
            host.appearance = NSAppearance(named: palette.isDark ? .darkAqua : .aqua)
            host.frame = targetFrame
            documentView.addSubview(host)
            emptyHost = host
            lastEmptyKey = eKey
            lastEmptyPaletteKey = paletteKey
            lastEmptyWidth = viewportW
            lastEmptyHeight = totalDocHeight
        }
    }

    private func detachHeaderAndFooter() {
        headerHost?.removeFromSuperview()
        headerHost = nil
        footerHost?.removeFromSuperview()
        footerHost = nil
    }

    private func detachEmptyState() {
        emptyHost?.removeFromSuperview()
        emptyHost = nil
    }

    private func recycleAllRows(clearKeyedCache: Bool) {
        for entry in pendingDetachHosts.values {
            entry.host.isHidden = false
            entry.host.removeFromSuperview()
            if !clearKeyedCache {
                cachedHostsById[entry.rowId] = entry
                touchLRU(entry.rowId)
            } else if blankReusePool.count < maxBlankPoolSize {
                blankReusePool.append(entry.host)
            }
        }
        pendingDetachHosts.removeAll()
        for entry in mountedRows.values {
            entry.host.removeFromSuperview()
            if !clearKeyedCache {
                setTileLayersHidden(false, for: entry.rowId)
                cachedHostsById[entry.rowId] = entry
                touchLRU(entry.rowId)
            } else if blankReusePool.count < maxBlankPoolSize {
                blankReusePool.append(entry.host)
            }
        }
        mountedRows.removeAll()
        if clearKeyedCache {
            stopScrollSettleTimer()
            stopPromotionTimer()
            clearAllTiles()
            for (rowId, entry) in cachedHostsById where mountedRows[rowId] == nil {
                if blankReusePool.count < maxBlankPoolSize {
                    blankReusePool.append(entry.host)
                }
            }
            cachedHostsById.removeAll()
            hostCacheLRU.removeAll()
        }
        lastMountedRange = 0..<0
        lastMountedGeneration = -1
    }

    private func scrollToBottom(animated: Bool) {
        let clipH = clipView.bounds.height > 1 ? clipView.bounds.height : bounds.height
        let maxY = max(0, totalDocHeight - clipH)
        performScroll(toY: maxY, animated: animated)
    }

    private func performJump(_ jump: MiloVirtualScrollJump) {
        lastHandledJumpSeq = jump.seq
        pendingJumpAfterLayout = nil
        initialScrollVerifyGeneration &+= 1

        guard let idx = itemIndexById[jump.rowId] else { return }
        ensureExactHeightForIndex(idx, compensateAboveViewport: false)
        guard idx < metrics.count else { return }

        let m = metrics[idx]
        let clipH = max(1, clipView.bounds.height > 1 ? clipView.bounds.height : bounds.height)
        let rawY: CGFloat
        switch jump.anchor {
        case .top:
            rawY = m.minY - 18
        case .center:
            rawY = m.minY - max(18, (clipH - m.height) * 0.5)
        case .bottom:
            rawY = m.maxY - clipH + 24
        }
        let maxY = max(0, totalDocHeight - clipH)
        let clampedY = max(0, min(maxY, rawY))
        isUserScrolledAwayFromBottom = (maxY - clampedY) > 64.0
        performScroll(toY: clampedY, animated: jump.animated && (window?.isVisible ?? false))
    }

    private func computeSendStageTrailingSpacer(
        contentEndY: CGFloat,
        viewportH: CGFloat,
        usingMetrics sourceMetrics: [MiloVirtualRowMetric]? = nil
    ) -> CGFloat {
        guard let stageId = chatSendStageUserRowId,
              let idx = itemIndexById[stageId] else {
            return 0
        }
        let targetMetrics = sourceMetrics ?? metrics
        guard idx < targetMetrics.count else { return 0 }
        let userMetric = targetMetrics[idx]
        let usableH = max(0, viewportH - topPadding - bottomPadding)
        let activeTurnH = max(0, contentEndY - userMetric.minY)
        return MiloAnchoredStreamScrollMath.computeSendStageSpacerHeight(
            usableViewportHeight: usableH,
            activeTurnHeight: activeTurnH,
            userRowHeight: userMetric.height
        )
    }

    @discardableResult
    private func scrollSendStageUserToTop(animated: Bool) -> Bool {
        guard let stageId = chatSendStageUserRowId,
              let idx = itemIndexById[stageId] else {
            return false
        }
        ensureExactHeightForIndex(idx, compensateAboveViewport: false)
        guard idx < metrics.count else { return false }
        let m = metrics[idx]
        let clipH = max(1, clipView.bounds.height > 1 ? clipView.bounds.height : bounds.height)
        let usableH = max(0, clipH - topPadding - bottomPadding)
        let rawY = MiloAnchoredStreamScrollMath.computeSendStageTargetY(
            userMinY: m.minY,
            userRowHeight: m.height,
            topAnchorLimit: topPadding,
            usableViewportHeight: usableH
        )
        let maxY = max(0, totalDocHeight - clipH)
        let targetY = max(0, min(maxY, rawY))
        performScroll(toY: targetY, animated: animated, duration: 0.32)
        return true
    }

    private func performScroll(toY targetY: CGFloat, animated: Bool, duration: TimeInterval = 0.20) {
        let clampedY = max(0, targetY)
        let targetOrigin = NSPoint(x: 0, y: clampedY)
        programmaticScrollGeneration &+= 1
        let gen = programmaticScrollGeneration
        if animated {
            let clipH = max(1, clipView.bounds.height > 1 ? clipView.bounds.height : bounds.height)
            lastPreparedRect = NSRect(x: 0, y: clampedY, width: max(1, clipView.bounds.width), height: clipH)
                .insetBy(dx: 0, dy: -mountOverdrawMargin)
            updateVisibleRows()
            isProgrammaticScrollAnimating = true
            NSAnimationContext.runAnimationGroup { ctx in
                ctx.duration = duration
                // Critically damped ease-out curve (zero overshoot) at native ProMotion 120Hz
                ctx.timingFunction = CAMediaTimingFunction(controlPoints: 0.22, 1.0, 0.36, 1.0)
                clipView.animator().setBoundsOrigin(targetOrigin)
            } completionHandler: { [weak self] in
                MainActor.assumeIsolated {
                    guard let self else { return }
                    if self.programmaticScrollGeneration == gen {
                        self.isProgrammaticScrollAnimating = false
                    }
                    self.lastObservedClipOriginY = self.clipView.bounds.origin.y
                    self.scrollView.reflectScrolledClipView(self.clipView)
                    self.evaluateNearBottom()
                    self.updateVisibleRows()
                }
            }
        } else {
            isProgrammaticScrollAnimating = false
            isAdjustingBoundsInternally = true
            clipView.scroll(to: targetOrigin)
            scrollView.reflectScrolledClipView(clipView)
            lastObservedClipOriginY = clipView.bounds.origin.y
            isAdjustingBoundsInternally = false
            evaluateNearBottom()
            updateVisibleRows()
        }
    }
}
