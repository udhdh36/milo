import AppKit
import Observation
import QuartzCore
import SwiftUI

// MARK: - Shared Menu Row & Unified Model Trigger Pill

public struct MiloPopoverMenuRow<Leading: View>: View {
    @Environment(\.miloPalette) private var palette
    public let title: String
    public var subtitle: String?
    public var isSelected: Bool
    public let leading: () -> Leading
    public let action: () -> Void

    @State private var isHovered = false

    public init(
        title: String,
        subtitle: String? = nil,
        isSelected: Bool = false,
        @ViewBuilder leading: @escaping () -> Leading,
        action: @escaping () -> Void
    ) {
        self.title = title
        self.subtitle = subtitle
        self.isSelected = isSelected
        self.leading = leading
        self.action = action
    }

    public var body: some View {
        Button(action: action) {
            HStack(spacing: 9) {
                leading()
                    .frame(width: 18, height: 18)
                Text(title)
                    .font(.system(size: MiloTypography.base, weight: isSelected ? .semibold : .regular))
                    .foregroundStyle(palette.textPrimary)
                    .lineLimit(1)
                Spacer(minLength: 8)
                if let subtitle {
                    Text(subtitle)
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textMuted)
                }
                if isSelected {
                    MiloIconView(.CHECK, size: 14, lineWidth: 2.0)
                        .foregroundStyle(palette.accent)
                }
            }
            .padding(.horizontal, 10)
            .frame(height: 34)
            .background(
                isHovered ? palette.bgHover : (isSelected ? palette.bgActive.opacity(0.6) : Color.clear),
                in: RoundedRectangle(cornerRadius: 8, style: .circular)
            )
            .contentShape(RoundedRectangle(cornerRadius: 8, style: .circular))
        }
        .buttonStyle(.miloRow)
        .onHover { isHovered = $0 }
    }
}

/// Unified composer trigger combining Model, Reasoning Effort, Fast mode, and Execution Permission.
public struct MiloModelTriggerPill: View {
    @Environment(\.miloPalette) private var palette
    public let config: SessionModelConfig
    public var showPermission: Bool
    public let action: () -> Void

    @State private var isHovered = false

    public init(config: SessionModelConfig, showPermission: Bool = true, action: @escaping () -> Void) {
        self.config = config
        self.showPermission = showPermission
        self.action = action
    }

    private var permissionColor: Color {
        switch config.permission {
        case .FULL_ACCESS:
            return palette.caution
        case .AUTO_EDIT:
            return palette.accent
        case .APPROVAL, .READ_ONLY:
            return palette.textSecondary
        }
    }

    public var body: some View {
        let matchedOpt = SeedData.modelCatalog.first {
            $0.provider == config.providerName && ($0.name == config.modelName || $0.slug == config.modelName)
        } ?? SeedData.modelCatalog.first {
            $0.name == config.modelName || $0.slug == config.modelName
        }
        let showEffortBadge = (config.reasoningEffort != .NONE) || (matchedOpt?.supportedEfforts.contains(.NONE) == true)
        let effortText = SeedData.effortLabel(for: config.reasoningEffort, provider: config.providerName)
        let permText = SeedData.permissionShortLabel(config.permission)

        Button(action: action) {
            HStack(spacing: 5) {
                ProviderLogoView(provider: config.providerName, size: 14)

                Text(config.modelName)
                    .font(.system(size: MiloTypography.sm, weight: .medium))
                    .foregroundStyle(palette.textPrimary)
                    .lineLimit(1)
                    .truncationMode(.tail)
                    .layoutPriority(1)

                if config.fastMode {
                    MiloIconView(.ZAP, size: 13)
                        .foregroundStyle(palette.warning)
                }

                if showEffortBadge {
                    Text("·")
                        .font(.system(size: MiloTypography.sm))
                        .foregroundStyle(palette.textMuted)
                        .fixedSize()

                    Text(effortText)
                        .font(.system(size: MiloTypography.sm))
                        .foregroundStyle(palette.textSecondary)
                        .lineLimit(1)
                        .fixedSize(horizontal: true, vertical: false)
                }

                if showPermission {
                    Text("·")
                        .font(.system(size: MiloTypography.sm))
                        .foregroundStyle(palette.textMuted)
                        .fixedSize()

                    Text(permText)
                        .font(.system(size: MiloTypography.sm, weight: config.permission == .FULL_ACCESS ? .medium : .regular))
                        .foregroundStyle(permissionColor)
                        .lineLimit(1)
                        .fixedSize(horizontal: true, vertical: false)
                }

                MiloIconView(.CHEVRON_DOWN, size: 13)
                    .foregroundStyle(palette.textMuted)
            }
            .padding(.horizontal, 9)
            .frame(height: 30)
            .background(
                isHovered ? palette.bgElevated : Color.clear,
                in: RoundedRectangle(cornerRadius: 8, style: .circular)
            )
            .contentShape(RoundedRectangle(cornerRadius: 8, style: .circular))
        }
        .buttonStyle(.miloPlain)
        .onHover { isHovered = $0 }
        .help(L("切换模型、推理强度与执行权限", "Switch model, reasoning effort, and permission"))
    }
}

// MARK: - Unified Model Selector Metrics & 120Hz Critically Damped Height Spring

public enum ModelSelectorLayoutMetrics {
    public static let popoverWidth: CGFloat = 376
    public static let contentPadding: CGFloat = 12
    public static let trackInset: CGFloat = 3
    public static let trackCornerRadius: CGFloat = MiloRadius.md
    public static let pillCornerRadius: CGFloat = MiloRadius.sm
    public static let cardCornerRadius: CGFloat = MiloRadius.lg
    public static let rowHeight: CGFloat = 54
    public static let dividerHeight: CGFloat = 1
    public static let maxVisibleListHeight: CGFloat = 274 // 5 rows + 4 dividers
    public static let maxVisibleScoutListHeight: CGFloat = 219 // 4 rows + 3 dividers
    public static let minEmptyListHeight: CGFloat = 54

    public static func providerSlotWidth(providerCount: Int, maxVisibleSlots: Int = 4) -> CGFloat {
        let innerTrackWidth = popoverWidth - contentPadding * 2 - trackInset * 2
        let cols = CGFloat(max(1, min(providerCount, max(1, maxVisibleSlots))))
        return floor(innerTrackWidth / cols)
    }

    public static func naturalListHeight(modelCount: Int) -> CGFloat {
        guard modelCount > 0 else { return minEmptyListHeight }
        let count = CGFloat(modelCount)
        return count * rowHeight + max(0, count - 1) * dividerHeight
    }

    public static func targetListHeight(modelCount: Int, maxHeight: CGFloat = maxVisibleListHeight) -> CGFloat {
        min(naturalListHeight(modelCount: modelCount), maxHeight)
    }
}

/// Pure critically damped spring integrator + 120Hz frame driver for smooth popover height morphing
/// without SwiftUI/AppKit `NSPopover` frame-snap fights.
@MainActor
@Observable
public final class ModelSelectorHeightSpring {
    public private(set) var currentHeight: CGFloat
    private var targetHeight: CGFloat
    private var velocity: CGFloat = 0
    private var timer: Timer?
    private var lastTick: CFTimeInterval = 0

    public nonisolated static let defaultStiffness: CGFloat = 440
    public nonisolated static let defaultDampingRatio: CGFloat = 0.94

    public init(initialHeight: CGFloat) {
        self.currentHeight = initialHeight
        self.targetHeight = initialHeight
    }

    public nonisolated static func stepPhysics(
        position: CGFloat,
        velocity: CGFloat,
        target: CGFloat,
        dt: CGFloat,
        stiffness: CGFloat = defaultStiffness,
        dampingRatio: CGFloat = defaultDampingRatio
    ) -> (position: CGFloat, velocity: CGFloat, settled: Bool) {
        let clampedDt = min(max(dt, 1.0 / 240.0), 1.0 / 30.0)
        let damping = 2.0 * dampingRatio * sqrt(stiffness)
        let subSteps = 2
        let h = clampedDt / CGFloat(subSteps)
        var pos = position
        var vel = velocity
        for _ in 0..<subSteps {
            let accel = -stiffness * (pos - target) - damping * vel
            vel += accel * h
            pos += vel * h
        }
        if abs(pos - target) < 0.35 && abs(vel) < 1.0 {
            return (target, 0, true)
        }
        return (pos, vel, false)
    }

    public func snap(to height: CGFloat) {
        stop()
        currentHeight = height
        targetHeight = height
        velocity = 0
    }

    public func animate(to height: CGFloat, reducedMotion: Bool) {
        targetHeight = height
        if reducedMotion || abs(currentHeight - height) < 0.5 {
            snap(to: height)
            return
        }
        if timer == nil {
            lastTick = CACurrentMediaTime()
            let t = Timer(timeInterval: 1.0 / 120.0, repeats: true) { [weak self] _ in
                MainActor.assumeIsolated {
                    self?.step()
                }
            }
            RunLoop.main.add(t, forMode: .common)
            timer = t
        }
    }

    public func stop() {
        timer?.invalidate()
        timer = nil
    }

    private func step() {
        let now = CACurrentMediaTime()
        let dt = CGFloat(now - lastTick)
        lastTick = now
        let next = Self.stepPhysics(
            position: currentHeight,
            velocity: velocity,
            target: targetHeight,
            dt: dt
        )
        currentHeight = next.position
        velocity = next.velocity
        if next.settled {
            stop()
        }
    }
}

private extension MiloPalette {
    /// Recessed track fill inside `bgSurface` popovers: preserves `#EDEDED` in Light mode
    /// and switches to pure neutral `#212121` (`bgChat`) in Dark mode so tracks remain clearly framed on `#282828` surfaces.
    var popoverSegmentedTrack: Color {
        isDark ? bgChat : segmentedTrack
    }
}

private struct MiloPopoverSegmentedTrackBackground: View {
    @Environment(\.miloPalette) private var palette
    var cornerRadius: CGFloat = ModelSelectorLayoutMetrics.trackCornerRadius

    var body: some View {
        RoundedRectangle(cornerRadius: cornerRadius, style: .circular)
            .fill(palette.popoverSegmentedTrack)
            .overlay(
                RoundedRectangle(cornerRadius: cornerRadius, style: .circular)
                    .stroke(palette.isDark ? palette.border : Color.clear, lineWidth: 1)
            )
    }
}

// MARK: - Sleek Instant-Apply Model & Execution Popover

public struct ModelSelectorPopoverView: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    public let config: SessionModelConfig
    public let store: AppStore
    public let onApply: (String, String, ReasoningEffort, ModelPermission, Bool) -> Void
    public let onClose: () -> Void

    @State private var provider: String
    @State private var modelName: String
    @State private var effort: ReasoningEffort
    @State private var permission: ModelPermission
    @State private var fastMode: Bool
    @State private var transitionDirection: CGFloat = 1
    @State private var heightSpring: ModelSelectorHeightSpring

    @Namespace private var permissionNS
    @Namespace private var effortNS
    @Namespace private var providerNS

    public init(
        config: SessionModelConfig,
        store: AppStore,
        onApply: @escaping (String, String, ReasoningEffort, ModelPermission, Bool) -> Void,
        onClose: @escaping () -> Void
    ) {
        self.config = config
        self.store = store
        self.onApply = onApply
        self.onClose = onClose
        let selectable = store.configuredProvidersForSelector(including: config.providerName)
        let resolvedProvider: String = {
            if selectable.contains(config.providerName) { return config.providerName }
            return selectable.first ?? config.providerName
        }()
        let initialCount = store.modelCatalog.filter { $0.provider == resolvedProvider }.count
        _provider = State(initialValue: resolvedProvider)
        _modelName = State(initialValue: config.modelName)
        _effort = State(initialValue: config.reasoningEffort)
        _permission = State(initialValue: config.permission)
        _fastMode = State(initialValue: config.fastMode)
        _heightSpring = State(
            initialValue: ModelSelectorHeightSpring(
                initialHeight: ModelSelectorLayoutMetrics.targetListHeight(modelCount: initialCount)
            )
        )
    }

    private var selectableProviders: [String] {
        store.configuredProvidersForSelector(including: provider)
    }

    private var modelsForProvider: [ModelOption] {
        store.modelCatalog.filter { $0.provider == provider }
    }

    private var selectedOption: ModelOption? {
        modelsForProvider.first { $0.name == modelName || $0.slug == modelName }
            ?? store.modelCatalog.first { $0.name == modelName || $0.slug == modelName }
            ?? modelsForProvider.first
    }

    private func emitLiveChange() {
        onApply(provider, modelName, effort, permission, fastMode)
    }

    private func switchProvider(to targetProvider: String) {
        let enabled = store.isProviderEnabled(targetProvider)
        if !enabled {
            store.showToast(
                L("「\(targetProvider)」通道已停用，可在设置中重新启用", "\"\(targetProvider)\" is disabled. Re-enable it in Settings")
            )
            return
        }
        guard targetProvider != provider else { return }
        let providers = selectableProviders
        let oldIdx = providers.firstIndex(of: provider) ?? 0
        let newIdx = providers.firstIndex(of: targetProvider) ?? 0
        let prevProvider = provider
        let prevModel = modelName
        let nextModels = store.modelCatalog.filter { $0.provider == targetProvider }
        let nextHeight = ModelSelectorLayoutMetrics.targetListHeight(modelCount: nextModels.count)

        transitionDirection = newIdx >= oldIdx ? 1 : -1
        heightSpring.animate(to: nextHeight, reducedMotion: reduceMotion)

        let applyState = {
            provider = targetProvider
            if let next = nextModels.first {
                modelName = next.name
                effort = store.resolveEffortForModelSwitch(
                    providerName: targetProvider,
                    modelName: next.name,
                    fromProvider: prevProvider,
                    fromModel: prevModel,
                    currentEffort: effort
                )
                fastMode = fastMode && next.supportsFastMode
            }
        }
        if reduceMotion {
            applyState()
        } else {
            withAnimation(MiloMotion.snappySpring) {
                applyState()
            }
        }
        emitLiveChange()
    }

    @ViewBuilder
    private var permissionSegmentedBar: some View {
        HStack(spacing: 2) {
            ForEach(ModelPermission.allCases, id: \.self) { perm in
                let active = permission == perm
                let meta = SeedData.permissionMeta(perm)
                Button {
                    guard permission != perm else { return }
                    if reduceMotion {
                        permission = perm
                    } else {
                        withAnimation(MiloMotion.snappySpring) {
                            permission = perm
                        }
                    }
                    emitLiveChange()
                } label: {
                    Text(meta.label)
                        .font(.system(size: MiloTypography.xs, weight: active ? .semibold : .medium))
                        .foregroundStyle(active ? palette.textPrimary : palette.textMuted)
                        .lineLimit(1)
                        .minimumScaleFactor(0.86)
                        .padding(.horizontal, 4)
                        .frame(maxWidth: .infinity)
                        .frame(height: 30)
                        .background {
                            if active {
                                RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.pillCornerRadius, style: .circular)
                                    .fill(palette.segmentedActive)
                                    .shadow(
                                        color: Color.black.opacity(palette.isDark ? 0.26 : 0.06),
                                        radius: 2,
                                        y: 1
                                    )
                                    .matchedGeometryEffect(id: "perm_active", in: permissionNS)
                            }
                        }
                        .contentShape(RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.pillCornerRadius, style: .circular))
                }
                .buttonStyle(.miloPlain)
                .help(meta.hint)
            }
        }
        .padding(ModelSelectorLayoutMetrics.trackInset)
        .background(MiloPopoverSegmentedTrackBackground())
    }

    @ViewBuilder
    private var effortAndFastBar: some View {
        let supportedEfforts = selectedOption?.supportedEfforts ?? [.LOW, .MEDIUM, .HIGH]
        let showFast = selectedOption?.supportsFastMode == true
        if !supportedEfforts.isEmpty || showFast {
            HStack(spacing: 6) {
                if !supportedEfforts.isEmpty {
                    HStack(spacing: 2) {
                        ForEach(supportedEfforts, id: \.self) { ef in
                            let active = effort == ef
                            Button {
                                guard effort != ef else { return }
                                if reduceMotion {
                                    effort = ef
                                } else {
                                    withAnimation(MiloMotion.snappySpring) {
                                        effort = ef
                                    }
                                }
                                emitLiveChange()
                            } label: {
                                Text(SeedData.effortLabel(for: ef, provider: provider))
                                    .font(.system(size: MiloTypography.xs, weight: active ? .semibold : .medium))
                                    .foregroundStyle(active ? palette.textPrimary : palette.textMuted)
                                    .lineLimit(1)
                                    .minimumScaleFactor(0.86)
                                    .padding(.horizontal, 4)
                                    .frame(maxWidth: .infinity)
                                    .frame(height: 30)
                                    .background {
                                        if active {
                                            RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.pillCornerRadius, style: .circular)
                                                .fill(palette.segmentedActive)
                                                .shadow(
                                                    color: Color.black.opacity(palette.isDark ? 0.26 : 0.06),
                                                    radius: 2,
                                                    y: 1
                                                )
                                                .matchedGeometryEffect(id: "effort_active", in: effortNS)
                                        }
                                    }
                                    .contentShape(RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.pillCornerRadius, style: .circular))
                            }
                            .buttonStyle(.miloPlain)
                        }
                    }
                    .padding(ModelSelectorLayoutMetrics.trackInset)
                    .background(MiloPopoverSegmentedTrackBackground())
                }

                if showFast {
                    Button {
                        if reduceMotion {
                            fastMode.toggle()
                        } else {
                            withAnimation(MiloMotion.snappySpring) {
                                fastMode.toggle()
                            }
                        }
                        emitLiveChange()
                    } label: {
                        HStack(spacing: 4) {
                            MiloIconView(.ZAP, size: 13, lineWidth: 1.9)
                                .foregroundStyle(fastMode ? palette.accent : palette.textMuted)
                            Text("Fast")
                                .font(.system(size: MiloTypography.xs, weight: fastMode ? .semibold : .medium))
                                .foregroundStyle(fastMode ? palette.accent : palette.textMuted)
                                .lineLimit(1)
                        }
                        .padding(.horizontal, 10)
                        .frame(height: 30)
                        .background {
                            if fastMode {
                                RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.pillCornerRadius, style: .circular)
                                    .fill(palette.segmentedActive)
                                    .overlay(
                                        RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.pillCornerRadius, style: .circular)
                                            .stroke(palette.accent.opacity(0.45), lineWidth: 1)
                                    )
                                    .shadow(
                                        color: Color.black.opacity(palette.isDark ? 0.26 : 0.06),
                                        radius: 2,
                                        y: 1
                                    )
                            }
                        }
                        .contentShape(RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.pillCornerRadius, style: .circular))
                    }
                    .buttonStyle(.miloPlain)
                    .padding(ModelSelectorLayoutMetrics.trackInset)
                    .background(MiloPopoverSegmentedTrackBackground())
                    .help(selectedOption?.fastModeHint ?? L("Fast 极速通道", "Fast Lane"))
                    .transition(.opacity.combined(with: .scale(scale: 0.94, anchor: .trailing)))
                }
            }
        }
    }

    @ViewBuilder
    private func providerTabButton(_ p: String, fixedWidth: CGFloat?) -> some View {
        let active = provider == p
        let enabled = store.isProviderEnabled(p)
        Button {
            switchProvider(to: p)
        } label: {
            VStack(spacing: 3) {
                ProviderLogoView(
                    provider: p,
                    size: 16,
                    monochromeColor: active ? palette.textPrimary : palette.textMuted
                )
                Text(p)
                    .font(.system(size: MiloTypography.xs, weight: active ? .semibold : .medium))
                    .foregroundStyle(active ? palette.textPrimary : palette.textMuted)
                    .lineLimit(1)
                    .minimumScaleFactor(0.85)
            }
            .opacity(enabled || active ? 1.0 : 0.48)
            .padding(.horizontal, 4)
            .frame(maxWidth: fixedWidth == nil ? .infinity : nil)
            .frame(width: fixedWidth)
            .frame(height: 46)
            .background {
                if active {
                    RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.pillCornerRadius, style: .circular)
                        .fill(palette.segmentedActive)
                        .shadow(
                            color: Color.black.opacity(palette.isDark ? 0.28 : 0.06),
                            radius: 2,
                            y: 1
                        )
                        .matchedGeometryEffect(id: "provider_active", in: providerNS)
                }
            }
            .contentShape(RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.pillCornerRadius, style: .circular))
        }
        .buttonStyle(.miloPlain)
    }

    @ViewBuilder
    private var providerSegmentedBar: some View {
        let providers = selectableProviders
        let scrollableProviders = providers.count > 4
        if !providers.isEmpty {
            Group {
                if scrollableProviders {
                    let slotW = ModelSelectorLayoutMetrics.providerSlotWidth(providerCount: providers.count)
                    ScrollViewReader { proxy in
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 2) {
                                ForEach(providers, id: \.self) { p in
                                    providerTabButton(p, fixedWidth: slotW)
                                        .id(p)
                                }
                            }
                        }
                        .onAppear {
                            proxy.scrollTo(provider, anchor: .center)
                        }
                        .onChange(of: provider) { _, next in
                            if reduceMotion {
                                proxy.scrollTo(next, anchor: .center)
                            } else {
                                withAnimation(MiloMotion.quick) {
                                    proxy.scrollTo(next, anchor: .center)
                                }
                            }
                        }
                    }
                } else {
                    HStack(spacing: 2) {
                        ForEach(providers, id: \.self) { p in
                            providerTabButton(p, fixedWidth: nil)
                        }
                    }
                }
            }
            .padding(ModelSelectorLayoutMetrics.trackInset)
            .background(MiloPopoverSegmentedTrackBackground())
        }
    }

    @ViewBuilder
    private var modelListCard: some View {
        let models = modelsForProvider
        let needsScroll = ModelSelectorLayoutMetrics.naturalListHeight(modelCount: models.count)
            > ModelSelectorLayoutMetrics.maxVisibleListHeight
        let slideOffset: CGFloat = reduceMotion ? 0 : 12

        let modelRowsContent = VStack(spacing: 0) {
            if models.isEmpty {
                Text(L("暂无可用模型", "No models available"))
                    .font(.system(size: MiloTypography.sm))
                    .foregroundStyle(palette.textMuted)
                    .frame(maxWidth: .infinity)
                    .frame(height: ModelSelectorLayoutMetrics.minEmptyListHeight)
            } else {
                ForEach(Array(models.enumerated()), id: \.element.id) { idx, opt in
                    ModelOptionRow(
                        option: opt,
                        isSelected: opt.name == modelName
                    ) {
                        let prevProvider = provider
                        let prevModel = modelName
                        let applyModel = {
                            modelName = opt.name
                            effort = store.resolveEffortForModelSwitch(
                                providerName: provider,
                                modelName: opt.name,
                                fromProvider: prevProvider,
                                fromModel: prevModel,
                                currentEffort: effort
                            )
                            fastMode = fastMode && opt.supportsFastMode
                        }
                        if reduceMotion {
                            applyModel()
                        } else {
                            withAnimation(MiloMotion.snappySpring) {
                                applyModel()
                            }
                        }
                        emitLiveChange()
                    }
                    if idx < models.count - 1 {
                        Rectangle()
                            .fill(palette.border)
                            .frame(height: ModelSelectorLayoutMetrics.dividerHeight)
                            .padding(.leading, 12)
                    }
                }
            }
        }

        ZStack(alignment: .top) {
            Group {
                if needsScroll {
                    ScrollView(.vertical, showsIndicators: true) {
                        modelRowsContent
                    }
                } else {
                    modelRowsContent
                }
            }
            .id(provider)
            .transition(
                reduceMotion
                    ? .identity
                    : .asymmetric(
                        insertion: .opacity.combined(with: .offset(x: transitionDirection * slideOffset)),
                        removal: .opacity.combined(with: .offset(x: -transitionDirection * slideOffset))
                    )
            )
        }
        .frame(height: heightSpring.currentHeight, alignment: .top)
        .background(
            palette.bgElevated,
            in: RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.cardCornerRadius, style: .circular)
        )
        .overlay(
            RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.cardCornerRadius, style: .circular)
                .stroke(palette.isDark ? palette.border : Color.clear, lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.cardCornerRadius, style: .circular))
    }

    public var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            permissionSegmentedBar
            effortAndFastBar
            providerSegmentedBar
            modelListCard
        }
        .padding(ModelSelectorLayoutMetrics.contentPadding)
        .frame(width: ModelSelectorLayoutMetrics.popoverWidth)
        .miloPopoverChrome()
        .onChange(of: modelsForProvider.count) { _, newCount in
            heightSpring.animate(
                to: ModelSelectorLayoutMetrics.targetListHeight(modelCount: newCount),
                reducedMotion: reduceMotion
            )
        }
        .onDisappear {
            heightSpring.stop()
        }
    }
}

/// Session-style boxed card popover for choosing a Bot's background Scout model,
/// reasoning effort, execution permission, and Fast lane (1:1 visual & motion parity with Android & Linux):
/// Permission bar + Effort & Fast bar + Auto Fast card + Provider vertical-tab bar + Framed model list card.
public struct ScoutModelSelectorPopoverView: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    public let store: AppStore
    public let currentScoutProvider: String
    public let currentScoutModel: String
    public let currentScoutEffort: ReasoningEffort
    public let currentScoutPermission: ModelPermission
    public let currentScoutFastMode: Bool
    public let fallbackProvider: String
    public let onApply: (String, String, ReasoningEffort, ModelPermission, Bool) -> Void
    public let onClose: () -> Void

    @State private var activeProvider: String
    @State private var scoutProvider: String
    @State private var scoutModel: String
    @State private var effort: ReasoningEffort
    @State private var permission: ModelPermission
    @State private var fastMode: Bool
    @State private var isAutoHover = false
    @State private var transitionDirection: CGFloat = 1
    @State private var heightSpring: ModelSelectorHeightSpring

    @Namespace private var permissionNS
    @Namespace private var effortNS
    @Namespace private var providerNS

    public init(
        store: AppStore,
        currentScoutProvider: String,
        currentScoutModel: String,
        currentScoutEffort: ReasoningEffort,
        currentScoutPermission: ModelPermission,
        currentScoutFastMode: Bool,
        fallbackProvider: String,
        onApply: @escaping (String, String, ReasoningEffort, ModelPermission, Bool) -> Void,
        onClose: @escaping () -> Void
    ) {
        self.store = store
        self.currentScoutProvider = currentScoutProvider
        self.currentScoutModel = currentScoutModel
        self.currentScoutEffort = currentScoutEffort
        self.currentScoutPermission = currentScoutPermission
        self.currentScoutFastMode = currentScoutFastMode
        self.fallbackProvider = fallbackProvider
        self.onApply = onApply
        self.onClose = onClose

        let providers = store.configuredProvidersForSelector(
            including: currentScoutProvider.isEmpty ? fallbackProvider : currentScoutProvider
        )
        let resolvedProvider: String
        if !currentScoutProvider.isEmpty, providers.contains(currentScoutProvider) {
            resolvedProvider = currentScoutProvider
        } else if !currentScoutModel.isEmpty,
                  let matched = store.modelCatalog.first(where: { $0.name == currentScoutModel }),
                  providers.contains(matched.provider) {
            resolvedProvider = matched.provider
        } else if providers.contains(fallbackProvider) {
            resolvedProvider = fallbackProvider
        } else {
            resolvedProvider = providers.first ?? ""
        }
        let initialCount = store.modelCatalog.filter { $0.provider == resolvedProvider }.count
        _activeProvider = State(initialValue: resolvedProvider)
        _scoutProvider = State(initialValue: currentScoutProvider)
        _scoutModel = State(initialValue: currentScoutModel)
        _effort = State(initialValue: currentScoutEffort)
        _permission = State(initialValue: currentScoutPermission)
        _fastMode = State(initialValue: currentScoutFastMode)
        _heightSpring = State(
            initialValue: ModelSelectorHeightSpring(
                initialHeight: ModelSelectorLayoutMetrics.targetListHeight(
                    modelCount: initialCount,
                    maxHeight: ModelSelectorLayoutMetrics.maxVisibleScoutListHeight
                )
            )
        )
    }

    private var selectableProviders: [String] {
        store.configuredProvidersForSelector(including: activeProvider)
    }

    private var modelsForProvider: [ModelOption] {
        store.modelCatalog.filter { $0.provider == activeProvider }
    }

    private var selectedOption: ModelOption? {
        guard !scoutModel.isEmpty else { return nil }
        return store.modelCatalog.first {
            ($0.provider == scoutProvider || scoutProvider.isEmpty) && ($0.name == scoutModel || $0.slug == scoutModel)
        } ?? store.modelCatalog.first { $0.name == scoutModel || $0.slug == scoutModel }
    }

    private func emitLiveChange() {
        onApply(scoutModel.isEmpty ? "" : scoutProvider, scoutModel, effort, permission, fastMode)
    }

    private func switchActiveTab(to targetProvider: String) {
        if !store.isProviderEnabled(targetProvider) {
            store.showToast(
                L("「\(targetProvider)」通道已停用，可在设置中重新启用", "\"\(targetProvider)\" is disabled. Re-enable it in Settings")
            )
            return
        }
        guard targetProvider != activeProvider else { return }
        let providers = selectableProviders
        let oldIdx = providers.firstIndex(of: activeProvider) ?? 0
        let newIdx = providers.firstIndex(of: targetProvider) ?? 0
        let nextCount = store.modelCatalog.filter { $0.provider == targetProvider }.count
        let nextHeight = ModelSelectorLayoutMetrics.targetListHeight(
            modelCount: nextCount,
            maxHeight: ModelSelectorLayoutMetrics.maxVisibleScoutListHeight
        )
        transitionDirection = newIdx >= oldIdx ? 1 : -1
        heightSpring.animate(to: nextHeight, reducedMotion: reduceMotion)
        if reduceMotion {
            activeProvider = targetProvider
        } else {
            withAnimation(MiloMotion.snappySpring) {
                activeProvider = targetProvider
            }
        }
    }

    @ViewBuilder
    private var scoutPermissionBar: some View {
        HStack(spacing: 2) {
            ForEach(ModelPermission.allCases, id: \.self) { perm in
                let active = permission == perm
                let meta = SeedData.permissionMeta(perm)
                Button {
                    guard permission != perm else { return }
                    if reduceMotion {
                        permission = perm
                    } else {
                        withAnimation(MiloMotion.snappySpring) {
                            permission = perm
                        }
                    }
                    emitLiveChange()
                } label: {
                    Text(meta.label)
                        .font(.system(size: MiloTypography.xs, weight: active ? .semibold : .medium))
                        .foregroundStyle(active ? palette.textPrimary : palette.textMuted)
                        .lineLimit(1)
                        .minimumScaleFactor(0.86)
                        .padding(.horizontal, 4)
                        .frame(maxWidth: .infinity)
                        .frame(height: 30)
                        .background {
                            if active {
                                RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.pillCornerRadius, style: .circular)
                                    .fill(palette.segmentedActive)
                                    .shadow(
                                        color: Color.black.opacity(palette.isDark ? 0.26 : 0.06),
                                        radius: 2,
                                        y: 1
                                    )
                                    .matchedGeometryEffect(id: "scout_perm_active", in: permissionNS)
                            }
                        }
                        .contentShape(RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.pillCornerRadius, style: .circular))
                }
                .buttonStyle(.miloPlain)
                .help(meta.hint)
            }
        }
        .padding(ModelSelectorLayoutMetrics.trackInset)
        .background(MiloPopoverSegmentedTrackBackground())
    }

    @ViewBuilder
    private var scoutEffortAndFastBar: some View {
        let isAuto = scoutModel.isEmpty
        let efforts: [ReasoningEffort] = isAuto
            ? [.LOW, .MEDIUM, .HIGH, .XHIGH]
            : (selectedOption?.supportedEfforts ?? [.LOW, .MEDIUM, .HIGH])
        let showFast = isAuto || selectedOption?.supportsFastMode == true
        let labelProv = isAuto ? activeProvider : scoutProvider

        if !efforts.isEmpty || showFast {
            HStack(spacing: 6) {
                if !efforts.isEmpty {
                    HStack(spacing: 2) {
                        ForEach(efforts, id: \.self) { ef in
                            let active = effort == ef
                            Button {
                                guard effort != ef else { return }
                                if reduceMotion {
                                    effort = ef
                                } else {
                                    withAnimation(MiloMotion.snappySpring) {
                                        effort = ef
                                    }
                                }
                                emitLiveChange()
                            } label: {
                                Text(SeedData.effortLabel(for: ef, provider: labelProv))
                                    .font(.system(size: MiloTypography.xs, weight: active ? .semibold : .medium))
                                    .foregroundStyle(active ? palette.textPrimary : palette.textMuted)
                                    .lineLimit(1)
                                    .minimumScaleFactor(0.86)
                                    .padding(.horizontal, 4)
                                    .frame(maxWidth: .infinity)
                                    .frame(height: 30)
                                    .background {
                                        if active {
                                            RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.pillCornerRadius, style: .circular)
                                                .fill(palette.segmentedActive)
                                                .shadow(
                                                    color: Color.black.opacity(palette.isDark ? 0.26 : 0.06),
                                                    radius: 2,
                                                    y: 1
                                                )
                                                .matchedGeometryEffect(id: "scout_effort_active", in: effortNS)
                                        }
                                    }
                                    .contentShape(RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.pillCornerRadius, style: .circular))
                            }
                            .buttonStyle(.miloPlain)
                        }
                    }
                    .padding(ModelSelectorLayoutMetrics.trackInset)
                    .background(MiloPopoverSegmentedTrackBackground())
                }

                if showFast {
                    Button {
                        if reduceMotion {
                            fastMode.toggle()
                        } else {
                            withAnimation(MiloMotion.snappySpring) {
                                fastMode.toggle()
                            }
                        }
                        emitLiveChange()
                    } label: {
                        HStack(spacing: 4) {
                            MiloIconView(.ZAP, size: 13, lineWidth: 1.9)
                                .foregroundStyle(fastMode ? palette.accent : palette.textMuted)
                            Text("Fast")
                                .font(.system(size: MiloTypography.xs, weight: fastMode ? .semibold : .medium))
                                .foregroundStyle(fastMode ? palette.accent : palette.textMuted)
                                .lineLimit(1)
                        }
                        .padding(.horizontal, 10)
                        .frame(height: 30)
                        .background {
                            if fastMode {
                                RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.pillCornerRadius, style: .circular)
                                    .fill(palette.segmentedActive)
                                    .overlay(
                                        RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.pillCornerRadius, style: .circular)
                                            .stroke(palette.accent.opacity(0.45), lineWidth: 1)
                                    )
                                    .shadow(
                                        color: Color.black.opacity(palette.isDark ? 0.26 : 0.06),
                                        radius: 2,
                                        y: 1
                                    )
                            }
                        }
                        .contentShape(RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.pillCornerRadius, style: .circular))
                    }
                    .buttonStyle(.miloPlain)
                    .padding(ModelSelectorLayoutMetrics.trackInset)
                    .background(MiloPopoverSegmentedTrackBackground())
                    .transition(.opacity.combined(with: .scale(scale: 0.94, anchor: .trailing)))
                }
            }
        }
    }

    @ViewBuilder
    private func scoutProviderTabButton(_ p: String, fixedWidth: CGFloat?) -> some View {
        let active = activeProvider == p
        let enabled = store.isProviderEnabled(p)
        Button {
            switchActiveTab(to: p)
        } label: {
            VStack(spacing: 3) {
                ProviderLogoView(
                    provider: p,
                    size: 16,
                    monochromeColor: active ? palette.textPrimary : palette.textMuted
                )
                Text(p)
                    .font(.system(size: MiloTypography.xs, weight: active ? .semibold : .medium))
                    .foregroundStyle(active ? palette.textPrimary : palette.textMuted)
                    .lineLimit(1)
                    .minimumScaleFactor(0.85)
            }
            .opacity(enabled || active ? 1.0 : 0.48)
            .padding(.horizontal, 4)
            .frame(maxWidth: fixedWidth == nil ? .infinity : nil)
            .frame(width: fixedWidth)
            .frame(height: 46)
            .background {
                if active {
                    RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.pillCornerRadius, style: .circular)
                        .fill(palette.segmentedActive)
                        .shadow(
                            color: Color.black.opacity(palette.isDark ? 0.28 : 0.06),
                            radius: 2,
                            y: 1
                        )
                        .matchedGeometryEffect(id: "scout_provider_active", in: providerNS)
                }
            }
            .contentShape(RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.pillCornerRadius, style: .circular))
        }
        .buttonStyle(.miloPlain)
    }

    @ViewBuilder
    private var scoutProviderBar: some View {
        let providers = selectableProviders
        let scrollableProviders = providers.count > 4
        if !providers.isEmpty {
            Group {
                if scrollableProviders {
                    let slotW = ModelSelectorLayoutMetrics.providerSlotWidth(providerCount: providers.count)
                    ScrollViewReader { proxy in
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 2) {
                                ForEach(providers, id: \.self) { p in
                                    scoutProviderTabButton(p, fixedWidth: slotW)
                                        .id(p)
                                }
                            }
                        }
                        .onAppear { proxy.scrollTo(activeProvider, anchor: .center) }
                        .onChange(of: activeProvider) { _, next in
                            if reduceMotion {
                                proxy.scrollTo(next, anchor: .center)
                            } else {
                                withAnimation(MiloMotion.quick) {
                                    proxy.scrollTo(next, anchor: .center)
                                }
                            }
                        }
                    }
                } else {
                    HStack(spacing: 2) {
                        ForEach(providers, id: \.self) { p in
                            scoutProviderTabButton(p, fixedWidth: nil)
                        }
                    }
                }
            }
            .padding(ModelSelectorLayoutMetrics.trackInset)
            .background(MiloPopoverSegmentedTrackBackground())
        }
    }

    @ViewBuilder
    private var scoutModelListCard: some View {
        let isAuto = scoutModel.isEmpty
        let models = modelsForProvider
        let needsScroll = ModelSelectorLayoutMetrics.naturalListHeight(modelCount: models.count)
            > ModelSelectorLayoutMetrics.maxVisibleScoutListHeight
        let slideOffset: CGFloat = reduceMotion ? 0 : 12

        let scoutRowsContent = VStack(spacing: 0) {
            if models.isEmpty {
                Text(L("暂无可用模型", "No models available"))
                    .font(.system(size: MiloTypography.sm))
                    .foregroundStyle(palette.textMuted)
                    .frame(maxWidth: .infinity)
                    .frame(height: ModelSelectorLayoutMetrics.minEmptyListHeight)
            } else {
                ForEach(Array(models.enumerated()), id: \.element.id) { idx, opt in
                    let isSelected = !isAuto
                        && opt.name == scoutModel
                        && (scoutProvider.isEmpty || scoutProvider == opt.provider)
                    ModelOptionRow(
                        option: opt,
                        isSelected: isSelected
                    ) {
                        let prevProv = scoutProvider
                        let prevMdl = scoutModel
                        let applyModel = {
                            scoutProvider = opt.provider
                            scoutModel = opt.name
                            effort = store.resolveEffortForModelSwitch(
                                providerName: opt.provider,
                                modelName: opt.name,
                                fromProvider: prevProv,
                                fromModel: prevMdl,
                                currentEffort: effort
                            )
                            fastMode = fastMode && opt.supportsFastMode
                        }
                        if reduceMotion {
                            applyModel()
                        } else {
                            withAnimation(MiloMotion.snappySpring) {
                                applyModel()
                            }
                        }
                        emitLiveChange()
                    }
                    if idx < models.count - 1 {
                        Rectangle()
                            .fill(palette.border)
                            .frame(height: ModelSelectorLayoutMetrics.dividerHeight)
                            .padding(.leading, 12)
                    }
                }
            }
        }

        ZStack(alignment: .top) {
            Group {
                if needsScroll {
                    ScrollView(.vertical, showsIndicators: true) {
                        scoutRowsContent
                    }
                } else {
                    scoutRowsContent
                }
            }
            .id(activeProvider)
            .transition(
                reduceMotion
                    ? .identity
                    : .asymmetric(
                        insertion: .opacity.combined(with: .offset(x: transitionDirection * slideOffset)),
                        removal: .opacity.combined(with: .offset(x: -transitionDirection * slideOffset))
                    )
            )
        }
        .frame(height: heightSpring.currentHeight, alignment: .top)
        .background(
            palette.bgElevated,
            in: RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.cardCornerRadius, style: .circular)
        )
        .overlay(
            RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.cardCornerRadius, style: .circular)
                .stroke(palette.isDark ? palette.border : Color.clear, lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.cardCornerRadius, style: .circular))
    }

    public var body: some View {
        let isAuto = scoutModel.isEmpty
        VStack(alignment: .leading, spacing: 10) {
            scoutPermissionBar
            scoutEffortAndFastBar

            // Auto Fast (Recommended) Framed Card Row
            Button {
                let applyAuto = {
                    scoutProvider = ""
                    scoutModel = ""
                }
                if reduceMotion {
                    applyAuto()
                } else {
                    withAnimation(MiloMotion.snappySpring) {
                        applyAuto()
                    }
                }
                emitLiveChange()
            } label: {
                HStack(spacing: 10) {
                    MiloIconView(.SPARKLE, size: 16)
                        .foregroundStyle(isAuto ? palette.accent : palette.textMuted)
                        .frame(width: 18, height: 18)

                    VStack(alignment: .leading, spacing: 2) {
                        Text(L("自动轻量（推荐）", "Auto Fast (Recommended)"))
                            .font(.system(size: MiloTypography.base, weight: isAuto ? .semibold : .medium))
                            .foregroundStyle(palette.textPrimary)
                            .lineLimit(1)
                        Text(L("自动优选轻量模型", "Auto-pick fast model"))
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textMuted)
                            .lineLimit(1)
                    }

                    Spacer(minLength: 8)

                    if isAuto {
                        MiloIconView(.CHECK, size: 15, lineWidth: 2.1)
                            .foregroundStyle(palette.textPrimary)
                    }
                }
                .padding(.horizontal, 12)
                .frame(height: ModelSelectorLayoutMetrics.rowHeight)
                .background(
                    isAutoHover ? palette.bgHover : palette.bgElevated,
                    in: RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.cardCornerRadius, style: .circular)
                )
                .overlay(
                    RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.cardCornerRadius, style: .circular)
                        .stroke(
                            isAuto ? palette.accent : (palette.isDark ? palette.border : Color.clear),
                            lineWidth: 1
                        )
                )
                .contentShape(RoundedRectangle(cornerRadius: ModelSelectorLayoutMetrics.cardCornerRadius, style: .circular))
            }
            .buttonStyle(.miloPlain)
            .onHover { isAutoHover = $0 }

            scoutProviderBar
            scoutModelListCard
        }
        .padding(ModelSelectorLayoutMetrics.contentPadding)
        .frame(width: ModelSelectorLayoutMetrics.popoverWidth)
        .miloPopoverChrome()
        .onChange(of: modelsForProvider.count) { _, newCount in
            heightSpring.animate(
                to: ModelSelectorLayoutMetrics.targetListHeight(
                    modelCount: newCount,
                    maxHeight: ModelSelectorLayoutMetrics.maxVisibleScoutListHeight
                ),
                reducedMotion: reduceMotion
            )
        }
        .onDisappear {
            heightSpring.stop()
        }
    }
}

private struct ModelOptionRow: View {
    @Environment(\.miloPalette) private var palette
    let option: ModelOption
    let isSelected: Bool
    let action: () -> Void

    @State private var isHovered = false

    var body: some View {
        Button(action: action) {
            HStack(spacing: 10) {
                ProviderLogoView(provider: option.provider, size: 17)
                    .frame(width: 18, height: 18)

                VStack(alignment: .leading, spacing: 2) {
                    Text(option.name)
                        .font(.system(size: MiloTypography.base, weight: isSelected ? .semibold : .medium))
                        .foregroundStyle(palette.textPrimary)
                        .lineLimit(1)

                    Text(Self.subtitleWithContext(option))
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textMuted)
                        .lineLimit(1)
                }

                Spacer(minLength: 8)

                if isSelected {
                    MiloIconView(.CHECK, size: 15, lineWidth: 2.1)
                        .foregroundStyle(palette.textPrimary)
                }
            }
            .padding(.horizontal, 12)
            .frame(height: ModelSelectorLayoutMetrics.rowHeight)
            .background(isHovered ? palette.bgHover : Color.clear)
            .contentShape(Rectangle())
        }
        .buttonStyle(.miloRow)
        .onHover { isHovered = $0 }
    }

    private static func formatContextBadge(_ tokens: Int) -> String {
        guard tokens > 0 else { return "" }
        if tokens >= 1_000_000 {
            let tenths = (tokens / 100_000) % 10
            return tenths == 0 ? "\(tokens / 1_000_000)M" : "\(tokens / 1_000_000).\(tenths)M"
        }
        if tokens >= 10_000 {
            return "\(tokens / 1000)K"
        }
        if tokens >= 1_000 {
            let tenths = (tokens / 100) % 10
            return tenths == 0 ? "\(tokens / 1000)K" : "\(tokens / 1000).\(tenths)K"
        }
        return "\(tokens)"
    }

    private static func subtitleWithContext(_ option: ModelOption) -> String {
        let tag = localizedModelTag(option.tag).trimmingCharacters(in: .whitespacesAndNewlines)
        let ctx = formatContextBadge(option.contextWindowTokens)
        if tag.isEmpty { return ctx }
        if ctx.isEmpty { return tag }
        return "\(tag) · \(ctx)"
    }

    private static func localizedModelTag(_ raw: String) -> String {
        guard MiloL10n.isEnglish else { return raw }
        switch raw {
        case "默认主力": return "Default"
        case "主力推荐": return "Recommended"
        case "支持极速": return "Fast Lane"
        case "历史版本": return "Legacy"
        case "免费直连": return "Free"
        case "跨引擎路由": return "Cross-Engine"
        case "旗舰多模态": return "Flagship"
        case "高并发极速": return "Fast"
        case "极致轻量": return "Ultra Light"
        case "复杂推理": return "Complex Reasoning"
        case "均衡主力": return "Balanced Mainline"
        case "多档推理": return "Multi-Tier Reasoning"
        case "多智能体编排": return "Multi-Agent Orchestrator"
        case "高速极轻": return "Fast & Light"
        case "超长上下文": return "Long Context"
        case "毫秒响应": return "Instant Response"
        case "开源推理": return "Open Reasoning"
        case "代码通用": return "General & Code"
        default: return MiloL10n.localize(raw)
        }
    }
}

// MARK: - Context Window Popover

public struct ContextWindowPopoverView: View {
    @Environment(\.miloPalette) private var palette
    public let store: AppStore
    public let draftText: String
    public let attachmentCount: Int
    public let sessionId: String?
    public let onCompact: () -> Void
    public let onClose: () -> Void

    public init(
        store: AppStore,
        draftText: String,
        attachmentCount: Int,
        sessionId: String?,
        onCompact: @escaping () -> Void,
        onClose: @escaping () -> Void
    ) {
        self.store = store
        self.draftText = draftText
        self.attachmentCount = attachmentCount
        self.sessionId = sessionId
        self.onCompact = onCompact
        self.onClose = onClose
    }

    public var body: some View {
        let breakdown = store.computeActiveContextBreakdown(
            draftText: draftText,
            stagedAttachmentCount: attachmentCount,
            targetSessionId: sessionId
        )
        let pct = breakdown.usagePercent

        VStack(alignment: .leading, spacing: 12) {
            HStack {
                ContextRingGaugeView(fraction: breakdown.usageFraction, size: 17)
                Text(L("上下文窗口 · \(pct)%", "Context Window · \(pct)%"))
                    .font(.system(size: MiloTypography.base, weight: .semibold).monospacedDigit())
                Spacer()
                Text("\(store.formatTokenCount(breakdown.usedTokens)) / \(store.formatTokenCount(breakdown.maxTokens))")
                    .font(.system(size: MiloTypography.xs, weight: .medium).monospacedDigit())
                    .foregroundStyle(palette.textMuted)
            }

            GeometryReader { geo in
                let total = CGFloat(max(1, breakdown.maxTokens))
                HStack(spacing: 0) {
                    Rectangle().fill(palette.accent.opacity(0.45))
                        .frame(width: geo.size.width * CGFloat(breakdown.systemAndProjectTokens) / total)
                    Rectangle().fill(palette.accent)
                        .frame(width: geo.size.width * CGFloat(breakdown.historyTokens) / total)
                    Rectangle().fill(palette.warning)
                        .frame(width: geo.size.width * CGFloat(breakdown.draftTokens) / total)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(palette.bgElevated)
                .clipShape(Capsule(style: .circular))
                .animation(MiloMotion.standard, value: breakdown.usedTokens)
            }
            .frame(height: 6)

            VStack(spacing: 7) {
                statRow(L("系统与项目指令", "System & Project Prompts"), store.formatTokenCount(breakdown.systemAndProjectTokens))
                statRow(L("会话历史与工具输出", "History & Tool Output"), store.formatTokenCount(breakdown.historyTokens))
                statRow(L("当前草稿与附件", "Draft & Attachments"), store.formatTokenCount(breakdown.draftTokens))
                statRow(L("剩余可用空间", "Remaining Capacity"), store.formatTokenCount(breakdown.remainingTokens))
            }

            Button {
                onCompact()
                onClose()
            } label: {
                HStack(spacing: 6) {
                    MiloIconView(.SPARKLE, size: 14)
                    Text(L("压缩上下文", "Compact Context"))
                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                }
                .foregroundStyle(palette.onAccent)
                .frame(maxWidth: .infinity)
                .frame(height: 34)
                .background(palette.accent, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
            }
            .buttonStyle(.miloPlain)
        }
        .padding(14)
        .frame(width: 300)
        .miloPopoverChrome()
    }

    @ViewBuilder
    private func statRow(_ label: String, _ val: String) -> some View {
        HStack {
            Text(label)
                .font(.system(size: MiloTypography.sm))
                .foregroundStyle(palette.textSecondary)
            Spacer()
            Text(val)
                .font(.system(size: MiloTypography.sm, weight: .medium).monospacedDigit())
                .foregroundStyle(palette.textPrimary)
        }
    }
}

// MARK: - Fork Session Sheet

public struct ForkSessionSheetView: View {
    @Environment(\.miloPalette) private var palette
    public let store: AppStore
    public let session: ChatSession
    public let upToMessageId: String?
    public let onClose: () -> Void

    enum ForkTarget { case sameProject, standalone, existingProject, newProject }

    @State private var targetType: ForkTarget
    @State private var selectedProjectId: String
    @State private var newProjectName = ""
    @State private var selectedUpToMessageId: String?

    public init(store: AppStore, session: ChatSession, upToMessageId: String?, onClose: @escaping () -> Void) {
        self.store = store
        self.session = session
        self.upToMessageId = upToMessageId
        self.onClose = onClose
        _targetType = State(initialValue: session.projectId != nil ? .sameProject : .standalone)
        _selectedProjectId = State(initialValue: store.state.projects.first?.id ?? "")
        _selectedUpToMessageId = State(initialValue: upToMessageId)
    }

    private func messagePickerLabel(index: Int, msg: ChatMessage) -> String {
        let role = msg.isUser ? L("我", "Me") : "AI"
        let singleLine = msg.text
            .replacingOccurrences(of: "\r\n", with: " ")
            .replacingOccurrences(of: "\n", with: " ")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        let summary: String
        if singleLine.isEmpty {
            summary = msg.attachments.isEmpty
                ? L("（空消息）", "(Empty)")
                : L("（\(msg.attachments.count) 个附件）", "(\(msg.attachments.count) attachment\(msg.attachments.count == 1 ? "" : "s"))")
        } else if singleLine.count > 34 {
            summary = String(singleLine.prefix(34)) + "…"
        } else {
            summary = singleLine
        }
        return "#\(index + 1) [\(role)] \(summary)"
    }

    public var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                MiloIconView(.FORK, size: 16)
                Text(L("分叉对话", "Fork Conversation"))
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                Spacer()
                MiloIconButton(icon: .CLOSE, size: 14, action: onClose)
            }

            if !session.messages.isEmpty {
                VStack(alignment: .leading, spacing: 6) {
                    Text(L("截止消息", "Up To Message"))
                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    Picker(
                        L("截止消息", "Up To Message"),
                        selection: Binding<String>(
                            get: {
                                if let mid = selectedUpToMessageId, session.messages.contains(where: { $0.id == mid }) {
                                    return mid
                                }
                                return "__ALL__"
                            },
                            set: { selectedUpToMessageId = ($0 == "__ALL__" ? nil : $0) }
                        )
                    ) {
                        Text(L("全部消息（\(session.messages.count)）", "All messages (\(session.messages.count))")).tag("__ALL__")
                        ForEach(Array(session.messages.enumerated()), id: \.element.id) { idx, msg in
                            Text(messagePickerLabel(index: idx, msg: msg)).tag(msg.id)
                        }
                    }
                    .labelsHidden()
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            }

            if session.projectId != nil {
                optionRow(L("当前项目", "Current Project"), icon: .FOLDER_INPUT, selected: targetType == .sameProject) {
                    targetType = .sameProject
                }
            }

            optionRow(L("独立对话", "Standalone"), icon: .FORK, selected: targetType == .standalone) {
                targetType = .standalone
            }

            if !store.state.projects.isEmpty {
                optionRow(L("其他项目", "Other Project"), icon: .FOLDER, selected: targetType == .existingProject) {
                    targetType = .existingProject
                }

                if targetType == .existingProject {
                    let safeProjBinding = Binding<String>(
                        get: {
                            store.state.projects.contains(where: { $0.id == selectedProjectId })
                                ? selectedProjectId
                                : (store.state.projects.first?.id ?? "")
                        },
                        set: { selectedProjectId = $0 }
                    )
                    Picker(L("选择项目", "Select Project"), selection: safeProjBinding) {
                        ForEach(store.state.projects) { p in
                            Text(p.name).tag(p.id)
                        }
                    }
                    .labelsHidden()
                    .padding(.leading, 24)
                }
            }

            optionRow(L("新建项目", "New Project"), icon: .PLUS, selected: targetType == .newProject) {
                targetType = .newProject
            }

            if targetType == .newProject {
                TextField(L("输入新项目名称…", "Enter new project name…"), text: $newProjectName)
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.base))
                    .padding(10)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                    .padding(.leading, 24)
            }

            HStack {
                Spacer()
                Button(L("取消", "Cancel"), action: onClose)
                    .buttonStyle(.miloPlain)
                    .padding(.horizontal, 14)
                    .frame(height: 36)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))

                Button(L("立即分叉", "Fork Now")) {
                    switch targetType {
                    case .sameProject:
                        store.forkSessionFromMessage(sourceSessionId: session.id, upToMessageId: selectedUpToMessageId, targetProjectId: session.projectId)
                    case .standalone:
                        store.forkSessionFromMessage(sourceSessionId: session.id, upToMessageId: selectedUpToMessageId, targetProjectId: nil)
                    case .existingProject:
                        store.forkSessionFromMessage(sourceSessionId: session.id, upToMessageId: selectedUpToMessageId, targetProjectId: selectedProjectId.isEmpty ? nil : selectedProjectId)
                    case .newProject:
                        let res = store.forkSessionToNewProject(sourceSessionId: session.id, upToMessageId: selectedUpToMessageId, newProjectName: newProjectName)
                        store.showToast(L("已分叉至新项目「\(res.project.name)」", "Forked into new project \"\(res.project.name)\""))
                    }
                    onClose()
                }
                .buttonStyle(.miloPlain)
                .font(.system(size: MiloTypography.base, weight: .semibold))
                .foregroundStyle(palette.onAccent)
                .padding(.horizontal, 16)
                .frame(height: 36)
                .background(palette.accent, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
            }
        }
        .padding(20)
        .frame(width: 480)
        .miloSheetChrome()
        .onKeyPress(.escape) {
            if (NSApp.keyWindow?.firstResponder as? NSTextView)?.hasMarkedText() == true {
                return .ignored
            }
            onClose()
            return .handled
        }
    }

    @ViewBuilder
    private func optionRow(_ title: String, icon: MiloIcon, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 10) {
                MiloIconView(icon, size: 16)
                Text(title)
                    .font(.system(size: MiloTypography.base, weight: selected ? .semibold : .regular))
                Spacer()
                if selected {
                    MiloCheckCircle(checked: true)
                }
            }
            .foregroundStyle(selected ? palette.accent : palette.textPrimary)
            .padding(11)
            .background(selected ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
        }
        .buttonStyle(.miloPlain)
    }
}

/// Starts macOS system dictation (the same action as Edit › Start Dictation) for the
/// currently focused text field. Call after focusing the composer.
@MainActor
public func startSystemDictation(store: AppStore) {
    Task { @MainActor in
        try? await Task.sleep(for: .milliseconds(60))
        let handled = NSApp.sendAction(Selector(("startDictation:")), to: nil, from: nil)
        if !handled {
            store.showToast(L("无法启动听写，请在 系统设置 › 键盘 中开启听写", "Unable to start dictation. Enable Dictation in System Settings › Keyboard"))
        }
    }
}

@MainActor
public func pickAttachmentsViaOpenPanel() -> [ComposerAttachment] {
    let panel = NSOpenPanel()
    panel.allowsMultipleSelection = true
    panel.canChooseDirectories = false
    panel.canChooseFiles = true
    guard panel.runModal() == .OK else { return [] }
    let baseTs = Int(Date().timeIntervalSince1970 * 1000)
    return panel.urls.enumerated().map { idx, url in
        ComposerAttachment(
            id: "att_\(baseTs)_\(idx)",
            kind: MiloAttachmentResolver.attachmentKind(for: url),
            name: url.lastPathComponent,
            uriString: url.absoluteString,
            mimeType: MiloAttachmentResolver.mimeType(for: url),
            sizeBytes: MiloAttachmentResolver.fileSize(for: url)
        )
    }
}

/// Extracts dropped or pasted file URLs and clipboard screenshots into ComposerAttachments without hijacking plain text paste.
@MainActor
public func extractPasteboardAttachments(_ pasteboard: NSPasteboard = .general) -> [ComposerAttachment] {
    let baseTs = Int(Date().timeIntervalSince1970 * 1000)
    if let urls = pasteboard.readObjects(forClasses: [NSURL.self], options: [.urlReadingFileURLsOnly: true]) as? [URL],
       !urls.isEmpty {
        return urls.enumerated().compactMap { idx, url in
            guard url.isFileURL, FileManager.default.fileExists(atPath: url.path) else { return nil }
            var isDir: ObjCBool = false
            guard FileManager.default.fileExists(atPath: url.path, isDirectory: &isDir), !isDir.boolValue else {
                return nil
            }
            return ComposerAttachment(
                id: "att_paste_\(baseTs)_\(idx)",
                kind: MiloAttachmentResolver.attachmentKind(for: url),
                name: url.lastPathComponent,
                uriString: url.absoluteString,
                mimeType: MiloAttachmentResolver.mimeType(for: url),
                sizeBytes: MiloAttachmentResolver.fileSize(for: url)
            )
        }
    }

    let plainString = pasteboard.string(forType: .string)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
    guard plainString.isEmpty else { return [] }

    let pngData: Data? = {
        if let rawPNG = pasteboard.data(forType: .png), !rawPNG.isEmpty {
            return rawPNG
        }
        if let rawTIFF = pasteboard.data(forType: .tiff),
           let rep = NSBitmapImageRep(data: rawTIFF),
           let converted = rep.representation(using: .png, properties: [:]) {
            return converted
        }
        if let img = NSImage(pasteboard: pasteboard),
           let tiff = img.tiffRepresentation,
           let rep = NSBitmapImageRep(data: tiff),
           let converted = rep.representation(using: .png, properties: [:]) {
            return converted
        }
        return nil
    }()

    guard let pngData, !pngData.isEmpty else { return [] }
    let fm = FileManager.default
    guard let cachesDir = fm.urls(for: .cachesDirectory, in: .userDomainMask).first else { return [] }
    let pasteFolder = cachesDir
        .appendingPathComponent("Milo", isDirectory: true)
        .appendingPathComponent("PastedMedia", isDirectory: true)
    try? fm.createDirectory(at: pasteFolder, withIntermediateDirectories: true)
    let fileName = "clipboard_\(baseTs).png"
    let destURL = pasteFolder.appendingPathComponent(fileName)
    do {
        try pngData.write(to: destURL, options: .atomic)
    } catch {
        return []
    }
    return [
        ComposerAttachment(
            id: "att_paste_img_\(baseTs)",
            kind: .IMAGE,
            name: fileName,
            uriString: destURL.absoluteString,
            mimeType: "image/png",
            sizeBytes: Int64(pngData.count)
        )
    ]
}

/// Monitors Cmd+V while a composer field is focused so pasted images/files become attachments while plain text pastes normally.
@MainActor
public final class MiloPasteKeyCoordinator {
    private var monitor: Any?
    private var isActive: Bool = false
    private var onPaste: (([ComposerAttachment]) -> Void)?

    public init() {}

    public func update(active: Bool, onPaste: (([ComposerAttachment]) -> Void)?) {
        self.isActive = active
        self.onPaste = onPaste
        if active && monitor == nil {
            monitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { [weak self] event in
                let mods = event.modifierFlags.intersection(.deviceIndependentFlagsMask)
                guard mods == .command,
                      event.charactersIgnoringModifiers?.lowercased() == "v" else {
                    return event
                }
                let shouldConsume = MainActor.assumeIsolated {
                    guard let self, self.isActive else { return false }
                    let pasted = extractPasteboardAttachments(.general)
                    guard !pasted.isEmpty else { return false }
                    self.onPaste?(pasted)
                    return true
                }
                return shouldConsume ? nil : event
            }
        } else if !active {
            stop()
        }
    }

    public func stop() {
        isActive = false
        if let monitor {
            NSEvent.removeMonitor(monitor)
            self.monitor = nil
        }
    }
}
