import SwiftUI
#if canImport(AppKit)
import AppKit
#endif

public struct ProjectFormSheetView: View {
    @Environment(\.miloPalette) private var palette
    public let store: AppStore
    public let initialProject: ProjectItem?
    public let moveSessionId: String?
    public let onClose: () -> Void

    @State private var name: String
    @State private var subtitle: String
    @State private var branch: String
    @State private var workspacePath: String

    public init(store: AppStore, initialProject: ProjectItem?, moveSessionId: String? = nil, onClose: @escaping () -> Void) {
        self.store = store
        self.initialProject = initialProject
        self.moveSessionId = moveSessionId
        self.onClose = onClose
        _name = State(initialValue: initialProject?.name ?? "")
        _subtitle = State(initialValue: initialProject?.subtitle ?? "")
        _branch = State(initialValue: initialProject?.branch ?? "main")
        _workspacePath = State(initialValue: initialProject?.workspacePath ?? "")
    }

    public var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text(initialProject == nil ? "新建研发项目" : "编辑项目")
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                Spacer()
                MiloIconButton(icon: .CLOSE, size: 14, action: onClose)
            }

            VStack(alignment: .leading, spacing: 6) {
                Text("项目名称").font(.system(size: MiloTypography.sm, weight: .semibold))
                TextField("例如 milo-native-mac", text: $name)
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.base))
                    .padding(10)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10))
            }

            VStack(alignment: .leading, spacing: 6) {
                Text("目标与描述").font(.system(size: MiloTypography.sm, weight: .semibold))
                TextField("简要描述仓库定位或当前里程碑", text: $subtitle)
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.base))
                    .padding(10)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10))
            }

            HStack(spacing: 10) {
                VStack(alignment: .leading, spacing: 6) {
                    Text("默认分支").font(.system(size: MiloTypography.sm, weight: .semibold))
                    TextField("main", text: $branch)
                        .textFieldStyle(.plain)
                        .font(.system(size: MiloTypography.base))
                        .padding(10)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10))
                }
                VStack(alignment: .leading, spacing: 6) {
                    Text("工作区路径（可选）").font(.system(size: MiloTypography.sm, weight: .semibold))
                    HStack(spacing: 6) {
                        TextField("~/Workspace/...", text: $workspacePath)
                            .textFieldStyle(.plain)
                            .font(.system(size: MiloTypography.base))
                            .padding(10)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10))
                        #if canImport(AppKit)
                        Button {
                            let panel = NSOpenPanel()
                            panel.canChooseDirectories = true
                            panel.canChooseFiles = false
                            panel.allowsMultipleSelection = false
                            panel.prompt = "选择"
                            if panel.runModal() == .OK, let url = panel.url {
                                workspacePath = url.path
                            }
                        } label: {
                            MiloIconView(.FOLDER, size: 15)
                                .foregroundStyle(palette.textSecondary)
                                .frame(width: 38, height: 38)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10))
                        }
                        .buttonStyle(.miloPlain)
                        .help("选择本地文件夹")
                        #endif
                    }
                }
            }

            HStack {
                Spacer()
                Button("取消", action: onClose)
                    .buttonStyle(.miloPlain)
                    .padding(.horizontal, 14)
                    .frame(height: 36)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10))
                Button(initialProject == nil ? "创建并进入" : "保存更改") {
                    guard !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
                    if let initialProject {
                        store.updateProjectAllSettings(
                            initialProject.id,
                            name: name,
                            subtitle: subtitle,
                            workspacePath: workspacePath,
                            branch: branch
                        )
                        store.showToast("项目配置已更新")
                    } else {
                        let created = store.createProject(name: name, subtitle: subtitle, fromProjectsHub: false)
                        if !branch.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                            store.updateProjectBranch(created.id, newBranch: branch)
                        }
                        if !workspacePath.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                            store.updateProjectWorkspacePath(created.id, newPath: workspacePath)
                        }
                        if let sid = moveSessionId {
                            _ = store.moveSessionToProject(sid, targetProjectId: created.id)
                            store.showToast("已创建项目「\(created.name)」并移入会话")
                        } else {
                            store.showToast("已创建项目「\(created.name)」")
                        }
                    }
                    onClose()
                }
                .buttonStyle(.miloPlain)
                .disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                .font(.system(size: MiloTypography.base, weight: .semibold))
                .foregroundStyle(palette.bgSurface)
                .padding(.horizontal, 16)
                .frame(height: 36)
                .background(palette.textPrimary.opacity(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? 0.35 : 1), in: RoundedRectangle(cornerRadius: 10))
            }
        }
        .padding(20)
        .frame(width: 480)
        .miloSheetChrome()
        .onKeyPress(.escape) {
            onClose()
            return .handled
        }
    }
}

public struct ScheduledTaskFormSheetView: View {
    @Environment(\.miloPalette) private var palette
    public let store: AppStore
    public let initialTask: ScheduledTaskItem?
    public let defaultSessionId: String?
    public let onClose: () -> Void

    @State private var title: String
    @State private var prompt: String
    @State private var cadence: TaskRepeatCadence
    @State private var timeLabel: String
    @State private var targetSessionId: String

    public init(store: AppStore, initialTask: ScheduledTaskItem?, defaultSessionId: String?, onClose: @escaping () -> Void) {
        self.store = store
        self.initialTask = initialTask
        self.defaultSessionId = defaultSessionId
        self.onClose = onClose
        _title = State(initialValue: initialTask?.title ?? "")
        _prompt = State(initialValue: initialTask?.prompt ?? "")
        _cadence = State(initialValue: initialTask?.cadence ?? .DAILY)
        _timeLabel = State(initialValue: initialTask?.timeLabel ?? "09:00")
        let initialSessionId = (initialTask?.sessionId ?? defaultSessionId ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        _targetSessionId = State(initialValue: initialSessionId.isEmpty ? "__new__" : initialSessionId)
    }

    private var isTimeLabelValid: Bool {
        let trimmed = timeLabel.trimmingCharacters(in: .whitespacesAndNewlines)
        let parts = trimmed.split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count == 2,
              parts[0].count == 2,
              parts[1].count == 2,
              let h = Int(parts[0]),
              let m = Int(parts[1]) else {
            return false
        }
        return (0...23).contains(h) && (0...59).contains(m)
    }

    private var canSave: Bool {
        !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && !prompt.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && isTimeLabelValid
    }

    public var body: some View {
        let sessions = store.state.sessions.filter { !$0.isArchived && $0.parentSessionId == nil }
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text(initialTask == nil ? "新建定时任务" : "编辑定时任务")
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                Spacer()
                MiloIconButton(icon: .CLOSE, size: 14, action: onClose)
            }

            VStack(alignment: .leading, spacing: 6) {
                Text("任务名称").font(.system(size: MiloTypography.sm, weight: .semibold))
                TextField("例如：每日构建与风险巡检", text: $title)
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.base))
                    .padding(10)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10))
            }

            VStack(alignment: .leading, spacing: 6) {
                Text("执行指令 Prompt").font(.system(size: MiloTypography.sm, weight: .semibold))
                TextField("每次触发时自动向目标线程发送的指令…", text: $prompt, axis: .vertical)
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.base))
                    .lineLimit(3...5)
                    .padding(10)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10))
            }

            HStack(alignment: .top, spacing: 10) {
                VStack(alignment: .leading, spacing: 6) {
                    Text("触发周期").font(.system(size: MiloTypography.sm, weight: .semibold))
                    Picker("周期", selection: $cadence) {
                        Text("每天").tag(TaskRepeatCadence.DAILY)
                        Text("工作日").tag(TaskRepeatCadence.WEEKDAYS)
                        Text("每 4 小时").tag(TaskRepeatCadence.FOUR_HOURS)
                        Text("每周一").tag(TaskRepeatCadence.WEEKLY)
                        Text("单次执行").tag(TaskRepeatCadence.ONCE)
                    }
                    .labelsHidden()
                }
                VStack(alignment: .leading, spacing: 6) {
                    Text("触发时刻（24 小时制 HH:mm）").font(.system(size: MiloTypography.sm, weight: .semibold))
                    TextField("09:00", text: $timeLabel)
                        .textFieldStyle(.plain)
                        .font(.system(size: MiloTypography.base))
                        .padding(10)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10))
                        .overlay(
                            RoundedRectangle(cornerRadius: 10)
                                .strokeBorder(isTimeLabelValid ? Color.clear : palette.danger, lineWidth: 1)
                        )
                    if !isTimeLabelValid {
                        Text("请输入合法时刻，如 09:00 或 18:30")
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.danger)
                    }
                }
            }

            VStack(alignment: .leading, spacing: 6) {
                Text("绑定会话线程").font(.system(size: MiloTypography.sm, weight: .semibold))
                let safeTargetBinding = Binding<String>(
                    get: { sessions.contains(where: { $0.id == targetSessionId }) ? targetSessionId : "__new__" },
                    set: { targetSessionId = $0 }
                )
                Picker("目标线程", selection: safeTargetBinding) {
                    Text("自动新建独立会话线程").tag("__new__")
                    ForEach(sessions) { s in
                        Text(s.title).tag(s.id)
                    }
                }
                .labelsHidden()
            }

            HStack {
                Spacer()
                Button("取消", action: onClose)
                    .buttonStyle(.miloPlain)
                    .padding(.horizontal, 14)
                    .frame(height: 36)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10))
                Button("保存任务") {
                    guard canSave else { return }
                    let normalizedTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
                    let normalizedPrompt = prompt.trimmingCharacters(in: .whitespacesAndNewlines)
                    let normalizedTime = timeLabel.trimmingCharacters(in: .whitespacesAndNewlines)
                    if let initialTask {
                        store.updateScheduledTask(
                            taskId: initialTask.id,
                            title: normalizedTitle,
                            prompt: normalizedPrompt,
                            cadence: cadence,
                            timeLabel: normalizedTime,
                            targetSessionId: targetSessionId == "__new__" ? nil : targetSessionId
                        )
                        store.showToast("定时任务已更新")
                    } else {
                        store.createScheduledTask(title: normalizedTitle, prompt: normalizedPrompt, cadence: cadence, timeLabel: normalizedTime, targetSessionId: targetSessionId == "__new__" ? nil : targetSessionId)
                        store.showToast("已创建定时任务")
                    }
                    onClose()
                }
                .buttonStyle(.miloPlain)
                .disabled(!canSave)
                .font(.system(size: MiloTypography.base, weight: .semibold))
                .foregroundStyle(palette.bgSurface)
                .padding(.horizontal, 16)
                .frame(height: 36)
                .background(palette.textPrimary.opacity(canSave ? 1 : 0.35), in: RoundedRectangle(cornerRadius: 10))
            }
        }
        .padding(20)
        .frame(width: 500)
        .miloSheetChrome()
        .onKeyPress(.escape) {
            onClose()
            return .handled
        }
    }
}

public struct ProjectsHubView: View {
    @Environment(\.miloPalette) private var palette
    @Bindable public var store: AppStore
    public let onCreateProject: () -> Void

    @State private var filterText = ""

    public init(store: AppStore, onCreateProject: @escaping () -> Void) {
        self.store = store
        self.onCreateProject = onCreateProject
    }

    public var body: some View {
        let q = filterText.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let filtered = q.isEmpty ? store.state.projects : store.state.projects.filter {
            $0.name.lowercased().contains(q) || $0.subtitle.lowercased().contains(q)
        }
        let projects = filtered.filter(\.isPinned) + filtered.filter { !$0.isPinned }

        VStack(spacing: 0) {
            HStack {
                if !store.state.sidebarOpen {
                    MiloIconButton(icon: .PANEL_LEFT) { store.toggleSidebar() }
                }
                Text("项目工作区")
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                Spacer()
                Button(action: onCreateProject) {
                    HStack(spacing: 6) {
                        MiloIconView(.PLUS, size: 15)
                        Text("新建项目")
                    }
                    .font(.system(size: MiloTypography.base, weight: .semibold))
                    .foregroundStyle(palette.bgSurface)
                    .padding(.horizontal, 14)
                    .frame(height: 36)
                    .background(palette.textPrimary, in: RoundedRectangle(cornerRadius: 10))
                }
                .buttonStyle(.miloPlain)
            }
            .padding(.horizontal, 20)
            .frame(height: 52)
            .background(palette.bgChat.ignoresSafeArea(.container, edges: .top))
            .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }

            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    HStack(spacing: 8) {
                        MiloIconView(.SEARCH, size: 15)
                            .foregroundStyle(palette.textMuted)
                        TextField("筛选项目名称或描述…", text: $filterText)
                            .textFieldStyle(.plain)
                            .font(.system(size: MiloTypography.base))
                        if !filterText.isEmpty {
                            Button {
                                filterText = ""
                            } label: {
                                MiloIconView(.CLOSE, size: 13)
                                    .foregroundStyle(palette.textMuted)
                            }
                            .buttonStyle(.miloPlain)
                            .help("清空筛选")
                        }
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .frame(maxWidth: .infinity)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 11))
                    .overlay(RoundedRectangle(cornerRadius: 11).strokeBorder(palette.border, lineWidth: 1))

                    if projects.isEmpty {
                        MiloSurfaceCard(padding: 36) {
                            VStack(spacing: 12) {
                                MiloIconView(.FOLDER, size: 28)
                                    .foregroundStyle(palette.textMuted)
                                Text(store.state.projects.isEmpty ? "还没有研发项目" : "未找到匹配「\(filterText)」的项目")
                                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                                    .foregroundStyle(palette.textPrimary)
                                Text(store.state.projects.isEmpty ? "创建项目以管理仓库路径、默认分支与关联的对话线程。" : "尝试更换关键词，或清空筛选条件查看全部项目。")
                                    .font(.system(size: MiloTypography.sm))
                                    .foregroundStyle(palette.textSecondary)
                                    .multilineTextAlignment(.center)
                                if store.state.projects.isEmpty {
                                    MiloPillButton(title: "新建项目", icon: .PLUS, isActive: true, action: onCreateProject)
                                        .padding(.top, 4)
                                } else {
                                    MiloPillButton(title: "清空筛选", icon: .CLOSE) {
                                        filterText = ""
                                    }
                                    .padding(.top, 4)
                                }
                            }
                            .frame(maxWidth: .infinity)
                        }
                    } else {
                        LazyVGrid(columns: [GridItem(.adaptive(minimum: 270, maximum: 420), spacing: 14)], spacing: 14) {
                            ForEach(projects) { proj in
                                let count = store.state.sessions.filter { $0.projectId == proj.id && !$0.isArchived && $0.parentSessionId == nil }.count
                                MiloSurfaceCard(padding: 18) {
                                    VStack(alignment: .leading, spacing: 12) {
                                        Button {
                                            store.openProjectOverview(proj.id, fromProjectsHub: true)
                                        } label: {
                                            VStack(alignment: .leading, spacing: 12) {
                                                HStack {
                                                    HStack(spacing: 8) {
                                                        MiloIconView(.FOLDER, size: 18)
                                                            .foregroundStyle(Color(hex: proj.accentColor))
                                                        Text(proj.name)
                                                            .font(.system(size: MiloTypography.lg, weight: .semibold))
                                                            .foregroundStyle(palette.textPrimary)
                                                            .lineLimit(1)
                                                            .truncationMode(.tail)
                                                    }
                                                    Spacer()
                                                    HStack(spacing: 4) {
                                                        MiloIconView(.FORK, size: 15)
                                                        Text(proj.branch)
                                                    }
                                                    .font(.system(size: MiloTypography.sm))
                                                    .foregroundStyle(palette.textSecondary)
                                                    .padding(.horizontal, 10)
                                                    .frame(height: 26)
                                                    .background(palette.bgElevated, in: Capsule())
                                                }

                                                Text(proj.subtitle.isEmpty ? proj.workspacePath : proj.subtitle)
                                                    .font(.system(size: MiloTypography.base))
                                                    .foregroundStyle(palette.textSecondary)
                                                    .lineLimit(2)
                                                    .frame(maxWidth: .infinity, alignment: .leading)
                                            }
                                            .contentShape(Rectangle())
                                        }
                                        .buttonStyle(.miloPlain)

                                        HStack {
                                            Text("\(count) 个活跃线程")
                                                .font(.system(size: MiloTypography.sm))
                                                .foregroundStyle(palette.textMuted)
                                            Spacer()
                                            MiloPillButton(title: "新线程", icon: .PLUS) {
                                                store.createSession(projectId: proj.id)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                .frame(maxWidth: 920)
                .frame(maxWidth: .infinity)
                .padding(24)
            }
        }
        .background(palette.bgChat)
    }
}

public struct ProjectOverviewView: View {
    @Environment(\.miloPalette) private var palette
    @Bindable public var store: AppStore
    public let project: ProjectItem

    @State private var editing = false
    @State private var showModelPopover = false
    @State private var draftText = ""
    @State private var draftFlushTask: Task<Void, Never>? = nil
    @State private var lightboxAttachment: ComposerAttachment? = nil

    public init(store: AppStore, project: ProjectItem) {
        self.store = store
        self.project = project
    }

    private func syncDraftFromStore() {
        draftFlushTask?.cancel()
        draftFlushTask = nil
        draftText = store.state.projectDrafts[project.id] ?? ""
    }

    private func scheduleDraftFlush(_ newValue: String) {
        draftFlushTask?.cancel()
        let pid = project.id
        draftFlushTask = Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(180))
            guard !Task.isCancelled else { return }
            store.updateComposerDraftText(sessionId: nil, viewingProjId: pid, text: newValue)
        }
    }

    public var body: some View {
        let rawSessions = store.state.sessions.filter {
            $0.projectId == project.id && !$0.isArchived && $0.parentSessionId == nil
        }
        let projectSessions = rawSessions.filter(\.isPinned) + rawSessions.filter { !$0.isPinned }

        VStack(spacing: 0) {
            projectTopBar

            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    MiloSurfaceCard(padding: 20) {
                        VStack(alignment: .leading, spacing: 8) {
                            Text(project.subtitle.isEmpty ? project.name : project.subtitle)
                                .font(.system(size: MiloTypography.lg, weight: .semibold))
                            Text(project.workspacePath)
                                .font(.system(size: MiloTypography.sm, design: .monospaced))
                                .foregroundStyle(palette.textSecondary)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }

                    projectInlineComposer

                    HStack {
                        Text("项目会话线程 (\(projectSessions.count))")
                            .font(.system(size: MiloTypography.base, weight: .semibold))
                        Spacer()
                        MiloPillButton(title: "空白线程", icon: .PLUS) {
                            store.createSession(projectId: project.id)
                        }
                    }

                    VStack(spacing: 8) {
                        ForEach(projectSessions) { sess in
                            Button {
                                store.selectSession(sess.id)
                            } label: {
                                MiloSurfaceCard(padding: 16, radius: 12) {
                                    HStack {
                                        ProviderLogoView(provider: sess.providerName, size: 16)
                                        Text(sess.title)
                                            .font(.system(size: MiloTypography.base, weight: .semibold))
                                            .foregroundStyle(palette.textPrimary)
                                        if sess.isPinned {
                                            MiloIconView(.PIN, size: 13)
                                                .foregroundStyle(palette.textMuted)
                                        }
                                        Spacer()
                                        Text(sess.updatedAt)
                                            .font(.system(size: MiloTypography.sm))
                                            .foregroundStyle(palette.textMuted)
                                    }
                                }
                            }
                            .buttonStyle(.miloPlain)
                        }
                    }
                }
                .frame(maxWidth: 880)
                .frame(maxWidth: .infinity)
                .padding(24)
            }
        }
        .background(palette.bgChat)
        .onAppear { syncDraftFromStore() }
        .onChange(of: project.id) { oldId, _ in
            draftFlushTask?.cancel()
            draftFlushTask = nil
            store.updateComposerDraftText(sessionId: nil, viewingProjId: oldId, text: draftText)
            syncDraftFromStore()
        }
        .onDisappear {
            draftFlushTask?.cancel()
            store.updateComposerDraftText(sessionId: nil, viewingProjId: project.id, text: draftText)
        }
        .sheet(isPresented: $editing) {
            ZStack {
                ProjectFormSheetView(store: store, initialProject: project) {
                    editing = false
                }
                ToastOverlayView(store: store)
            }
            .environment(\.miloPalette, palette)
            .miloSheetChrome()
        }
        .sheet(item: $lightboxAttachment) { att in
            AttachmentLightboxSheet(attachment: att) {
                lightboxAttachment = nil
            }
            .environment(\.miloPalette, palette)
        }
    }

    @ViewBuilder
    private var projectTopBar: some View {
        let tile = store.state.pinnableTiles.first { $0.kind == .PROJECT && $0.targetId == project.id }
        let pinnedToDock = tile.map { store.isTilePinned($0) } ?? false

        HStack(spacing: 10) {
            if !store.state.sidebarOpen {
                MiloIconButton(icon: .PANEL_LEFT) { store.toggleSidebar() }
            }
            MiloPillButton(title: "返回", icon: .BACK) {
                store.navigateBackWithinChatTab()
            }
            MiloIconView(.FOLDER, size: 15)
                .foregroundStyle(Color(hex: project.accentColor))
            Text(project.name)
                .font(.system(size: MiloTypography.lg, weight: .semibold))
            Text(project.branch)
                .font(.system(size: MiloTypography.sm, weight: .medium))
                .foregroundStyle(palette.textSecondary)
                .padding(.horizontal, 10)
                .frame(height: 28)
                .background(palette.bgElevated, in: Capsule())

            Spacer()

            if let tile {
                MiloPillButton(
                    title: pinnedToDock ? "取消固定" : "固定到导航",
                    icon: pinnedToDock ? .UNPIN : .PIN
                ) {
                    if pinnedToDock {
                        if let d = store.state.dockItems.first(where: { $0.kind == .PINNED_PROJECT && $0.targetId == project.id }) {
                            store.unpinDockItem(d.id)
                        }
                    } else if store.pinTileToDock(tile) {
                        store.showToast("已固定「\(project.name)」到导航栏")
                    } else {
                        store.showToast("导航栏已达上限（\(SeedData.maxDockItems) 项），请先取消固定其他项")
                    }
                }
            }

            MiloPillButton(title: "编辑项目", icon: .EDIT) { editing = true }
        }
        .padding(.horizontal, 20)
        .frame(height: 52)
        .background(palette.bgChat.ignoresSafeArea(.container, edges: .top))
        .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }
    }

    @ViewBuilder
    private var projectInlineComposer: some View {
        let attachments = store.state.projectAttachments[project.id] ?? []
        let modelConfig = store.currentSessionModelConfig()
        let canStart = !draftText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !attachments.isEmpty

        VStack(alignment: .leading, spacing: 10) {
            if !attachments.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(attachments) { att in
                            MiloStagedAttachmentPillView(
                                attachment: att,
                                canRemove: true,
                                onPreview: { lightboxAttachment = att },
                                onRetry: {
                                    store.retryStagedAttachmentUpload(
                                        attachmentId: att.id,
                                        sessionId: nil,
                                        viewingProjId: project.id,
                                        botScopeKey: nil
                                    )
                                },
                                onRemove: {
                                    let next = attachments.filter { $0.id != att.id }
                                    store.updateComposerAttachments(sessionId: nil, viewingProjId: project.id, attachments: next)
                                }
                            )
                        }
                    }
                }
            }

            TextField(
                "在「\(project.name)」直接发起一个新研发线程…",
                text: Binding(
                    get: { draftText },
                    set: { newVal in
                        draftText = newVal
                        scheduleDraftFlush(newVal)
                    }
                ),
                axis: .vertical
            )
            .textFieldStyle(.plain)
            .font(.system(size: MiloTypography.chat(store.state.chatFontScale)))
            .lineLimit(2...6)
            .onSubmit {
                startChat(draft: draftText, attachments: attachments)
            }

            HStack {
                Button {
                    let picked = pickAttachmentsViaOpenPanel()
                    if !picked.isEmpty {
                        let latest = store.state.projectAttachments[project.id] ?? []
                        store.updateComposerAttachments(sessionId: nil, viewingProjId: project.id, attachments: latest + picked)
                    }
                } label: {
                    MiloIconView(.PLUS, size: 15)
                        .foregroundStyle(palette.textSecondary)
                        .frame(width: 30, height: 30)
                        .background(palette.bgElevated, in: Circle())
                }
                .buttonStyle(.miloPlain)
                .help("添加图片、视频或文件")

                MiloModelTriggerPill(config: modelConfig, showPermission: true) {
                    showModelPopover.toggle()
                }
                .popover(isPresented: $showModelPopover, arrowEdge: .bottom) {
                    ModelSelectorPopoverView(config: modelConfig, store: store) { prov, mod, eff, perm, fast in
                        store.setActiveSessionModelConfig(providerName: prov, modelName: mod, effort: eff, permission: perm, fastMode: fast)
                    } onClose: {
                        showModelPopover = false
                    }
                }

                MiloPillButton(title: "Plan", icon: .PLAN, isActive: modelConfig.planMode) {
                    store.toggleSessionPlanMode(targetSessionId: nil)
                }

                Spacer()

                Button {
                    startChat(draft: draftText, attachments: attachments)
                } label: {
                    MiloIconView(.SEND_UP, size: 15)
                        .foregroundStyle(palette.bgSurface)
                        .frame(width: 34, height: 34)
                        .background(palette.textPrimary.opacity(canStart ? 1 : 0.35), in: Circle())
                }
                .buttonStyle(.miloPlain)
                .disabled(!canStart)
            }
        }
        .padding(14)
        .background(palette.composerBg, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 20, style: .continuous).stroke(palette.borderStrong, lineWidth: 1))
    }

    private func startChat(draft: String, attachments: [ComposerAttachment]) {
        let trimmed = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty || !attachments.isEmpty else { return }
        if store.hasFailedAttachments(attachments) {
            store.showToast("有附件上传失败，请点击重试或移除后再发送")
            return
        }
        if store.hasUploadingAttachments(attachments) {
            store.showToast("附件正在上传中，请等待上传完成后再发送")
            return
        }
        draftFlushTask?.cancel()
        draftText = ""
        if trimmed.hasPrefix("/"),
           let res = store.executeSlashCommand(trimmed, targetSessionId: nil, viewingProjectOverride: project.id, attachments: attachments) {
            if res.openModelSheet { showModelPopover = true }
            if res.openScheduleDialog {
                store.openScheduleSheet(task: nil, defaultSessionId: nil)
            }
            if let fb = res.feedback { store.showToast(fb) }
            return
        }
        store.startNewChatInProject(project.id, firstMessageText: draft, attachments: attachments)
    }
}

public struct ScheduledTasksView: View {
    @Environment(\.miloPalette) private var palette
    @Bindable public var store: AppStore
    public let onOpenCreate: () -> Void
    public let onEditTask: (ScheduledTaskItem) -> Void

    @State private var deletingTask: ScheduledTaskItem? = nil

    public init(store: AppStore, onOpenCreate: @escaping () -> Void, onEditTask: @escaping (ScheduledTaskItem) -> Void) {
        self.store = store
        self.onOpenCreate = onOpenCreate
        self.onEditTask = onEditTask
    }

    public var body: some View {
        VStack(spacing: 0) {
            HStack {
                if !store.state.sidebarOpen {
                    MiloIconButton(icon: .PANEL_LEFT) { store.toggleSidebar() }
                }
                Text("定时任务")
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                Spacer()
                Button(action: onOpenCreate) {
                    HStack(spacing: 6) {
                        MiloIconView(.PLUS, size: 15)
                        Text("新建任务")
                    }
                    .font(.system(size: MiloTypography.base, weight: .semibold))
                    .foregroundStyle(palette.bgSurface)
                    .padding(.horizontal, 14)
                    .frame(height: 36)
                    .background(palette.textPrimary, in: RoundedRectangle(cornerRadius: 10))
                }
                .buttonStyle(.miloPlain)
            }
            .padding(.horizontal, 20)
            .frame(height: 52)
            .background(palette.bgChat.ignoresSafeArea(.container, edges: .top))
            .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }

            ScrollView {
                VStack(spacing: 14) {
                    if store.state.scheduledTasks.isEmpty {
                        MiloSurfaceCard(padding: 36) {
                            VStack(spacing: 12) {
                                MiloIconView(.CLOCK, size: 28)
                                    .foregroundStyle(palette.textMuted)
                                Text("暂无定时任务")
                                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                                    .foregroundStyle(palette.textPrimary)
                                Text("创建定时任务以按周期自动巡检代码库、总结日报或执行构建检查。")
                                    .font(.system(size: MiloTypography.sm))
                                    .foregroundStyle(palette.textSecondary)
                                    .multilineTextAlignment(.center)
                                MiloPillButton(title: "新建任务", icon: .PLUS, isActive: true, action: onOpenCreate)
                                    .padding(.top, 4)
                            }
                            .frame(maxWidth: .infinity)
                        }
                    } else {
                        ForEach(store.state.scheduledTasks) { task in
                            let bound = store.boundSessionForTask(task)
                            MiloSurfaceCard(padding: 18) {
                                VStack(alignment: .leading, spacing: 12) {
                                    HStack {
                                        HStack(spacing: 8) {
                                            MiloIconView(.CLOCK, size: 16)
                                                .foregroundStyle(palette.accent)
                                            Text(task.title)
                                                .font(.system(size: MiloTypography.lg, weight: .semibold))
                                            Text(task.nextRunLabel)
                                                .font(.system(size: MiloTypography.sm, weight: .medium))
                                                .foregroundStyle(palette.textSecondary)
                                                .padding(.horizontal, 10)
                                                .frame(height: 24)
                                                .background(palette.bgElevated, in: Capsule())
                                        }
                                        Spacer()
                                        HStack(spacing: 8) {
                                            MiloPillButton(title: "立即执行", icon: .PLAY) {
                                                store.runScheduledTaskNow(task.id)
                                                store.showToast("已触发「\(task.title)」")
                                            }
                                            MiloIconButton(icon: .EDIT) { onEditTask(task) }
                                            MiloIconButton(icon: .TRASH) { deletingTask = task }
                                            MiloSwitch(isOn: task.isEnabled) { store.toggleScheduledTask(task.id) }
                                        }
                                    }

                                    Text(task.prompt)
                                        .font(.system(size: MiloTypography.base))
                                        .foregroundStyle(palette.textSecondary)

                                    HStack(spacing: 12) {
                                        Text("模型：\(task.modelName)")
                                            .font(.system(size: MiloTypography.sm))
                                            .foregroundStyle(palette.textMuted)
                                        if let bound {
                                            MiloPillButton(title: "查看线程：\(bound.title)") {
                                                store.selectSession(bound.id)
                                            }
                                        }
                                        if let lastRun = task.lastRunLabel {
                                            Text("上次执行：\(lastRun)")
                                                .font(.system(size: MiloTypography.sm))
                                                .foregroundStyle(palette.textMuted)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                .frame(maxWidth: 900)
                .frame(maxWidth: .infinity)
                .padding(24)
            }
        }
        .background(palette.bgChat)
        .alert(
            deletingTask.map { "确认删除定时任务「\($0.title)」？" } ?? "确认删除定时任务",
            isPresented: Binding(
                get: { deletingTask != nil },
                set: { if !$0 { deletingTask = nil } }
            ),
            presenting: deletingTask
        ) { task in
            Button("确认删除", role: .destructive) {
                store.deleteScheduledTask(task.id)
                store.showToast("已删除定时任务「\(task.title)」")
                deletingTask = nil
            }
            Button("取消", role: .cancel) {
                deletingTask = nil
            }
        } message: { _ in
            Text("删除后将停止后续调度计划，但不会删除已绑定会话的历史记录。")
        }
    }
}
