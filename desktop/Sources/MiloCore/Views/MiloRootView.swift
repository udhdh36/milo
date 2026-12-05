import SwiftUI

private struct SidebarDepthBlurModifier: ViewModifier {
    let blurRadius: CGFloat
    let offsetX: CGFloat
    let scale: CGFloat
    let opacity: Double

    func body(content: Content) -> some View {
        content
            .blur(radius: blurRadius)
            .scaleEffect(scale, anchor: .leading)
            .offset(x: offsetX)
            .opacity(opacity)
    }
}

private extension AnyTransition {
    static var miloDepthBlurSidebar: AnyTransition {
        .modifier(
            active: SidebarDepthBlurModifier(blurRadius: 6, offsetX: -32, scale: 0.985, opacity: 0),
            identity: SidebarDepthBlurModifier(blurRadius: 0, offsetX: 0, scale: 1.0, opacity: 1)
        )
    }
}

public struct MiloRootView: View {
    @Bindable public var store: AppStore
    @State private var cachedOpenURLAction: OpenURLAction

    public init(store: AppStore) {
        self.store = store
        _cachedOpenURLAction = State(initialValue: OpenURLAction { url in
            MiloSafeURLRouter.handle(url, store: store)
        })
    }

    private var effectiveDark: Bool {
        store.effectiveIsDark
    }

    private var preferredScheme: ColorScheme {
        effectiveDark ? .dark : .light
    }

    private var showRightInspector: Bool {
        let state = store.state
        return state.rightPaneOpen
            && state.activeDockId == SeedData.coreChatId
            && state.chatSubPage == .CHAT
    }

    private var mainStageTransitionKey: String {
        let state = store.state
        if let pinnedFeature = state.dockItems.first(where: { $0.id == state.activeDockId && $0.kind == .PINNED_FEATURE }) {
            return pinnedFeature.targetId == "feat_miniprograms" ? "panel" : "studio_\(pinnedFeature.targetId)"
        }
        if state.activeDockId == SeedData.coreBotId {
            return "bot"
        }
        if state.activeDockId == SeedData.corePanelId
            || state.dockItems.contains(where: { $0.id == state.activeDockId && $0.kind == .PINNED_PANEL_SECTION }) {
            return "panel"
        }
        switch state.chatSubPage {
        case .PROJECTS_HUB: return "projects_hub"
        case .PROJECT_OVERVIEW: return "project_\(state.viewingProjectId ?? "")"
        case .SCHEDULED_TASKS: return "scheduled_tasks"
        case .CHAT: return "chat"
        }
    }

    private enum ActiveRootSheet: Identifiable, Equatable {
        case createProject
        case schedule
        case settings
        case search
        case pairHost
        case miniProgram(String)

        var id: String {
            switch self {
            case .createProject: return "createProject"
            case .schedule: return "schedule"
            case .settings: return "settings"
            case .search: return "search"
            case .pairHost: return "pairHost"
            case .miniProgram(let mpId): return "miniProgram_\(mpId)"
            }
        }
    }

    private var activeRootSheet: ActiveRootSheet? {
        if store.state.settingsOpen { return .settings }
        if store.state.searchModalOpen { return .search }
        if store.state.pairHostModalOpen { return .pairHost }
        if let mp = store.state.activeMiniProgram { return .miniProgram(mp.id) }
        if store.showCreateProjectSheet { return .createProject }
        if store.scheduleSheetOpen { return .schedule }
        return nil
    }

    private var isAnySheetPresented: Bool {
        activeRootSheet != nil
    }

    public var body: some View {
        let palette = store.resolvedPalette

        GeometryReader { geo in
            let totalW = geo.size.width
            let bothOpen = store.state.sidebarOpen && showRightInspector
            let autoHideSidebar = bothOpen && totalW < 960
            let effectiveSidebarOpen = store.state.sidebarOpen && !autoHideSidebar
            let effectiveSidebarWidth: CGFloat = (bothOpen && totalW < 1080) ? 224 : (totalW < 920 ? 224 : 256)
            let effectiveInspectorWidth: CGFloat = {
                if bothOpen && totalW < 1080 { return 310 }
                if totalW < 960 { return min(340, max(280, totalW - 52 - 420)) }
                return 380
            }()

            ZStack(alignment: .topTrailing) {
                HStack(spacing: 0) {
                    ActivityRailView(store: store)
                        .zIndex(3)

                    if effectiveSidebarOpen {
                        SidebarView(
                            store: store,
                            sidebarWidth: effectiveSidebarWidth,
                            onCreateProject: { store.openCreateProjectSheet() },
                            onCreateBotOrGroup: { isGroup in
                                if isGroup { store.openCreateGroupPage() } else { store.openCreateBotPage() }
                            }
                        )
                        .zIndex(2)
                        .transition(.miloDepthBlurSidebar)
                    }

                    ZStack {
                        mainStageView
                            .transition(.opacity)
                    }
                    .frame(minWidth: 360, maxWidth: .infinity, maxHeight: .infinity)
                    .animation(MiloMotion.quick, value: mainStageTransitionKey)
                    .zIndex(1)

                    if showRightInspector {
                        RightInspectorPaneView(store: store, paneWidth: effectiveInspectorWidth)
                            .zIndex(2)
                            .transition(.move(edge: .trailing))
                    }
                }
                .animation(MiloMotion.panelSpring, value: effectiveSidebarOpen)
                .animation(MiloMotion.panelSpring, value: showRightInspector)

                VStack(alignment: .trailing, spacing: 10) {
                    PendingDeviceApprovalOverlay(store: store, embedsPadding: false)
                    if !isAnySheetPresented {
                        ToastOverlayView(store: store, embedsPadding: false)
                    }
                }
                .padding(.top, 58)
                .padding(.trailing, 20)
                .zIndex(50)
            }
            .id(store.effectiveLanguage)
        }
        .frame(minWidth: 860, minHeight: 600)
        .foregroundStyle(palette.textPrimary)
        .background(palette.bgChat.ignoresSafeArea(.container, edges: .top))
        .environment(\.miloPalette, palette)
        .environment(\.miloLanguage, store.effectiveLanguage)
        .environment(\.openURL, cachedOpenURLAction)
        .preferredColorScheme(preferredScheme)
        .onAppear {
            store.refreshSystemAppearanceIfLive()
        }
        .sheet(item: Binding<ActiveRootSheet?>(
            get: { activeRootSheet },
            set: { next in
                guard next == nil else { return }
                if store.state.settingsOpen { store.closeSettings() }
                if store.state.searchModalOpen { store.setSearchModalOpen(false) }
                if store.state.pairHostModalOpen { store.setPairHostModalOpen(false) }
                if store.state.activeMiniProgram != nil { store.closeMiniProgram() }
                if store.showCreateProjectSheet {
                    store.showCreateProjectSheet = false
                    store.createProjectMoveSessionId = nil
                }
                if store.scheduleSheetOpen {
                    store.scheduleSheetOpen = false
                    store.scheduleSheetTask = nil
                    store.scheduleSheetDefaultSessionId = nil
                }
            }
        )) { sheet in
            ZStack(alignment: .topTrailing) {
                switch sheet {
                case .createProject:
                    ProjectFormSheetView(
                        store: store,
                        initialProject: nil,
                        moveSessionId: store.createProjectMoveSessionId
                    ) {
                        store.showCreateProjectSheet = false
                        store.createProjectMoveSessionId = nil
                    }
                case .schedule:
                    ScheduledTaskFormSheetView(
                        store: store,
                        initialTask: store.scheduleSheetTask,
                        defaultSessionId: store.scheduleSheetDefaultSessionId
                    ) {
                        store.scheduleSheetOpen = false
                        store.scheduleSheetTask = nil
                        store.scheduleSheetDefaultSessionId = nil
                    }
                case .settings:
                    SettingsModalView(store: store)
                case .search:
                    WorkspaceSearchModalView(store: store)
                case .pairHost:
                    PairHostModalView(store: store)
                case .miniProgram:
                    if let mp = store.state.activeMiniProgram {
                        MiniProgramModalView(store: store, item: mp)
                            .id(mp.id)
                    }
                }

                VStack(alignment: .trailing, spacing: 10) {
                    PendingDeviceApprovalOverlay(store: store, embedsPadding: false)
                    ToastOverlayView(store: store, embedsPadding: false)
                }
                .padding(.top, 58)
                .padding(.trailing, 20)
                .zIndex(99)
            }
            .id(store.effectiveLanguage)
            .environment(\.miloPalette, palette)
            .environment(\.miloLanguage, store.effectiveLanguage)
            .environment(\.openURL, cachedOpenURLAction)
            .miloSheetChrome()
        }
        .sheet(item: Binding<ComposerAttachment?>(
            get: { store.globalLightboxAttachment },
            set: { store.globalLightboxAttachment = $0 }
        )) { att in
            AttachmentLightboxSheet(attachment: att) {
                store.globalLightboxAttachment = nil
            }
            .environment(\.miloPalette, palette)
            .environment(\.miloLanguage, store.effectiveLanguage)
        }
        .alert(
            L("确认连接远程宿主机", "Confirm Remote Host Connection"),
            isPresented: Binding<Bool>(
                get: { store.pendingDeepLinkOfferPayload != nil },
                set: { show in
                    if !show { store.cancelPendingDeepLinkPair() }
                }
            )
        ) {
            Button(L("取消", "Cancel"), role: .cancel) {
                store.cancelPendingDeepLinkPair()
            }
            Button(L("信任并配对", "Trust & Pair")) {
                store.confirmPendingDeepLinkPair()
            }
        } message: {
            if let offer = store.pendingDeepLinkOfferPayload {
                let hostName = (offer.n?.isEmpty == false ? offer.n! : offer.sid)
                let endpointSummary = offer.ep?.first ?? offer.tu ?? offer.ru ?? L("中继节点", "Relay Node")
                let pkPrefix = String(offer.pk.prefix(12))
                Text(L(
                    "目标主机：\(hostName)\n节点：\(endpointSummary)\n公钥指纹前缀：\(pkPrefix)…\n\n仅在你信任此宿主机时确认配对。",
                    "Host: \(hostName)\nEndpoint: \(endpointSummary)\nPublic Key Prefix: \(pkPrefix)…\n\nOnly confirm if you trust this host."
                ))
            }
        }
    }

    @ViewBuilder
    private var mainStageView: some View {
        let state = store.state
        if let pinnedFeature = state.dockItems.first(where: { $0.id == state.activeDockId && $0.kind == .PINNED_FEATURE }) {
            if pinnedFeature.targetId == "feat_miniprograms" {
                PanelDashboardView(store: store)
            } else {
                PinnedFeatureStudioView(store: store, dockItem: pinnedFeature)
                    .id(pinnedFeature.id)
            }
        } else if state.activeDockId == SeedData.coreBotId {
            BotWorkspaceView(store: store)
        } else if state.activeDockId == SeedData.corePanelId
            || state.dockItems.contains(where: { $0.id == state.activeDockId && $0.kind == .PINNED_PANEL_SECTION }) {
            PanelDashboardView(store: store)
        } else {
            switch state.chatSubPage {
            case .PROJECTS_HUB:
                ProjectsHubView(store: store) { store.openCreateProjectSheet() }
            case .PROJECT_OVERVIEW:
                if let pid = state.viewingProjectId, let proj = state.projects.first(where: { $0.id == pid }) {
                    ProjectOverviewView(store: store, project: proj)
                } else {
                    ChatWorkspaceView(store: store) { sid in
                        store.openScheduleSheet(task: nil, defaultSessionId: sid)
                    }
                }
            case .SCHEDULED_TASKS:
                ScheduledTasksView(
                    store: store,
                    onOpenCreate: {
                        store.openScheduleSheet(task: nil, defaultSessionId: nil)
                    },
                    onEditTask: { t in
                        store.openScheduleSheet(task: t, defaultSessionId: nil)
                    }
                )
            case .CHAT:
                ChatWorkspaceView(store: store) { sid in
                    store.openScheduleSheet(task: nil, defaultSessionId: sid)
                }
            }
        }
    }
}
