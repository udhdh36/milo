import AppKit
import SwiftUI

public struct RightInspectorPaneView: View {
    @Environment(\.miloPalette) private var palette
    @Bindable public var store: AppStore
    public var paneWidth: CGFloat = 380

    @State private var diffScope: ProjectDiffTurnScope = .last_turn
    @State private var gitCommitMsg = ""
    @State private var newBranchName = ""
    @State private var prTitle = ""
    @State private var showCreatePR = false
    @State private var termCommand = ""
    @State private var termOutput = ""
    @State private var isRunningGitOp = false
    @State private var isRunningTerminal = false
    @State private var confirmAutoCommitPush = false
    @State private var pendingAutoCommitProjectId: String? = nil

    public init(store: AppStore, paneWidth: CGFloat = 380) {
        self.store = store
        self.paneWidth = paneWidth
    }

    private var state: AppState { store.state }

    private func resetInspectorInputState() {
        gitCommitMsg = ""
        newBranchName = ""
        prTitle = ""
        showCreatePR = false
        termCommand = ""
        termOutput = ""
        isRunningGitOp = false
        isRunningTerminal = false
        confirmAutoCommitPush = false
        pendingAutoCommitProjectId = nil
    }

    private func runCheckout(project: ProjectItem, git: GitStatusSummary?) {
        let target = newBranchName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !target.isEmpty, !isRunningGitOp else { return }
        let shouldCreate = !(git?.branches.contains(target) ?? false)
        isRunningGitOp = true
        Task { @MainActor in
            defer { isRunningGitOp = false }
            let res = await store.checkoutGitBranch(projectId: project.id, branch: target, create: shouldCreate)
            store.showToast(res.ok ? L("已切换到 \(res.branch)", "Switched to \(res.branch)") : (res.error ?? L("切换分支失败", "Failed to switch branch")))
            if res.ok { newBranchName = "" }
        }
    }

    private func runCommit(project: ProjectItem, push: Bool) {
        let msg = gitCommitMsg.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !msg.isEmpty, !isRunningGitOp else {
            if msg.isEmpty { store.showToast(L("请先填写 Commit 提交说明", "Enter a commit message first")) }
            return
        }
        isRunningGitOp = true
        Task { @MainActor in
            defer { isRunningGitOp = false }
            let res = await store.commitGitChanges(projectId: project.id, message: msg, push: push)
            store.showToast(
                res.ok
                    ? (push ? L("已提交并推送远程", "Committed and pushed") : L("提交成功", "Committed"))
                    : (res.error ?? (push ? L("推送失败", "Push failed") : L("提交失败", "Commit failed")))
            )
            if res.ok { gitCommitMsg = "" }
        }
    }

    private func runPushAction(project: ProjectItem, git: GitStatusSummary?) {
        guard !isRunningGitOp else { return }
        let msg = gitCommitMsg.trimmingCharacters(in: .whitespacesAndNewlines)
        if !msg.isEmpty {
            runCommit(project: project, push: true)
            return
        }
        if (git?.dirtyCount ?? 0) > 0 {
            // Never silently auto-commit dirty files without explicit confirmation
            pendingAutoCommitProjectId = project.id
            confirmAutoCommitPush = true
            return
        }
        // Working tree clean: push existing commits directly
        isRunningGitOp = true
        Task { @MainActor in
            defer { isRunningGitOp = false }
            if let res = await store.execTerminal(projectId: project.id, sessionId: store.activeSession()?.id, command: "git push") {
                if res.exitCode == 0 {
                    store.showToast(L("已推送本地提交到远程", "Pushed local commits"))
                    await store.refreshGitStatus(projectId: project.id)
                } else {
                    let errMsg = res.error.isEmpty ? res.output : res.error
                    store.showToast(errMsg.isEmpty ? L("推送失败（exit \(res.exitCode)）", "Push failed (exit \(res.exitCode))") : errMsg)
                }
            } else {
                store.showToast(L("守护进程未连接", "Daemon disconnected"))
            }
        }
    }

    private func runCreatePR(project: ProjectItem) {
        let t = prTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !t.isEmpty, !isRunningGitOp else { return }
        isRunningGitOp = true
        Task { @MainActor in
            defer { isRunningGitOp = false }
            let res = await store.createPullRequest(projectId: project.id, title: t, body: "Created via Milo Desktop", base: "")
            store.showToast(res.ok ? L("PR 已创建：\(res.url)", "PR created: \(res.url)") : (res.error ?? L("PR 创建失败", "Failed to create PR")))
            if res.ok { prTitle = ""; showCreatePR = false }
        }
    }

    private func runTerminal(project: ProjectItem?, session: ChatSession) {
        let cmd = termCommand.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cmd.isEmpty, !isRunningTerminal else { return }
        isRunningTerminal = true
        Task { @MainActor in
            defer { isRunningTerminal = false }
            if let res = await store.execTerminal(projectId: project?.id, sessionId: session.id, command: cmd) {
                termOutput = res.output.isEmpty ? (res.error.isEmpty ? "Exit \(res.exitCode) (\(res.elapsedMs)ms)" : res.error) : res.output
            } else {
                termOutput = L("守护进程未连接", "Daemon disconnected")
            }
        }
    }

    public var body: some View {
        let session = store.activeSession()
        let project = session?.projectId.flatMap { pid in state.projects.first { $0.id == pid } }
        let subagents = session.map { store.subagentsForParent($0.id) } ?? []

        VStack(spacing: 0) {
            // Inspector Header + Tabs
            HStack(spacing: 6) {
                ForEach([
                    (RightInspectorTab.DIFF, L("变更", "Changes")),
                    (.AGENTS, L("子代理 (\(subagents.count))", "Agents (\(subagents.count))")),
                    (.INFO, L("上下文", "Context"))
                ], id: \.0) { tab, title in
                    let active = state.rightInspectorTab == tab
                    Button {
                        withAnimation(MiloMotion.quick) {
                            store.setRightInspectorTab(tab)
                        }
                    } label: {
                        Text(title)
                            .font(.system(size: MiloTypography.sm, weight: active ? .semibold : .medium).monospacedDigit())
                            .foregroundStyle(active ? palette.textPrimary : palette.textSecondary)
                            .lineLimit(1)
                            .padding(.horizontal, 10)
                            .frame(height: 30)
                            .background(active ? palette.bgSurface : Color.clear, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                    }
                    .buttonStyle(.miloPlain)
                    .animation(MiloMotion.quick, value: active)
                }

                Spacer()

                MiloIconButton(icon: .CLOSE, size: 14, helpText: L("关闭检查器 (⌘/)", "Close Inspector (⌘/)")) {
                    store.setRightPaneOpen(false)
                }
            }
            .padding(.horizontal, 12)
            .frame(height: 50)
            .background {
                ZStack {
                    palette.bgSidebar.ignoresSafeArea(.container, edges: .top)
                    MiloWindowDragArea()
                }
            }
            .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }

            ScrollView {
                LazyVStack(alignment: .leading, spacing: 14) {
                    switch state.rightInspectorTab {
                    case .DIFF:
                        diffReviewContent(project: project, session: session)
                    case .AGENTS:
                        subagentsContent(session: session, subagents: subagents)
                    case .INFO:
                        contextInfoContent(session: session, project: project)
                    }
                }
                .padding(16)
            }
            .miloSmoothScroll()
        }
        .frame(width: paneWidth)
        .background(palette.bgPrimary)
        .overlay(alignment: .leading) {
            Rectangle()
                .fill(palette.border)
                .frame(width: 1)
                .ignoresSafeArea(.container, edges: .top)
        }
        .onChange(of: session?.id) { _, _ in
            resetInspectorInputState()
        }
        .onChange(of: project?.id) { _, _ in
            resetInspectorInputState()
        }
        .alert(L("工作区存在未提交改动", "Uncommitted Changes in Workspace"), isPresented: $confirmAutoCommitPush) {
            Button(L("仅推送已有提交", "Push Existing Commits Only")) {
                guard let pid = pendingAutoCommitProjectId, !isRunningGitOp else { return }
                isRunningGitOp = true
                Task { @MainActor in
                    defer { isRunningGitOp = false }
                    if let res = await store.execTerminal(projectId: pid, sessionId: session?.id, command: "git push") {
                        store.showToast(res.exitCode == 0 ? L("已推送已有提交", "Pushed existing commits") : (res.error.isEmpty ? res.output : res.error))
                        await store.refreshGitStatus(projectId: pid)
                    } else {
                        store.showToast(L("守护进程未连接", "Daemon disconnected"))
                    }
                }
                pendingAutoCommitProjectId = nil
            }
            Button(L("取消", "Cancel"), role: .cancel) {
                pendingAutoCommitProjectId = nil
            }
        } message: {
            Text(L("Commit 提交说明为空，且当前仍有未提交的文件改动。请先填写提交说明再提交并推送，或仅推送已提交的本地记录。", "Commit message is empty and there are uncommitted changes. Enter a commit message to commit and push, or push existing local commits only."))
        }
    }

    @ViewBuilder
    private func diffReviewContent(project: ProjectItem?, session: ChatSession?) -> some View {
        let allDiffs = project?.diffFiles ?? []
        let shown = diffScope == .last_turn ? allDiffs.filter { $0.turnScope == .last_turn } : allDiffs

        if let project {
            let git = store.gitStatuses[project.id]
            let prs = store.pullRequestsByProject[project.id] ?? []
            let issues = store.issuesByProject[project.id] ?? []
            MiloSurfaceCard(padding: 14, radius: MiloRadius.lg) {
                VStack(alignment: .leading, spacing: 10) {
                    HStack {
                        Text(L("分支 · \(git?.branch ?? project.branch)", "Branch · \(git?.branch ?? project.branch)"))
                            .font(.system(size: MiloTypography.base, weight: .semibold, design: .monospaced))
                            .lineLimit(1)
                        if let git {
                            Text(git.dirtyCount > 0 ? L("· \(git.dirtyCount) 未提交", "· \(git.dirtyCount) dirty") : L("· 干净", "· Clean"))
                                .font(.system(size: MiloTypography.xs).monospacedDigit())
                                .foregroundStyle(git.dirtyCount > 0 ? palette.warning : palette.success)
                                .lineLimit(1)
                        }
                        Spacer()
                        MiloPillButton(title: isRunningGitOp ? L("执行中…", "Running…") : L("刷新", "Refresh"), icon: .REFRESH) {
                            guard !isRunningGitOp else { return }
                            isRunningGitOp = true
                            Task { @MainActor in
                                defer { isRunningGitOp = false }
                                await store.refreshGitStatus(projectId: project.id)
                                await store.fetchPullRequests(projectId: project.id)
                                await store.fetchIssues(projectId: project.id)
                            }
                        }
                        .disabled(isRunningGitOp)
                    }

                    HStack(spacing: 6) {
                        TextField(L("分支名…", "Branch name…"), text: $newBranchName)
                            .textFieldStyle(.plain)
                            .font(.system(size: MiloTypography.sm, design: .monospaced))
                            .padding(8)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                            .onSubmit { runCheckout(project: project, git: git) }
                        MiloPillButton(title: L("切分支", "Checkout")) {
                            runCheckout(project: project, git: git)
                        }
                        .disabled(isRunningGitOp || newBranchName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }

                    HStack(spacing: 6) {
                        TextField(L("提交说明…", "Commit message…"), text: $gitCommitMsg)
                            .textFieldStyle(.plain)
                            .font(.system(size: MiloTypography.sm))
                            .padding(8)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                            .onSubmit { runCommit(project: project, push: false) }
                        MiloPillButton(title: L("提交", "Commit"), isActive: !gitCommitMsg.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) {
                            runCommit(project: project, push: false)
                        }
                        .disabled(isRunningGitOp || gitCommitMsg.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        MiloPillButton(title: "Push", icon: .SEND_UP) {
                            runPushAction(project: project, git: git)
                        }
                        .disabled(isRunningGitOp)
                    }

                    if git?.hasGhCli == true || !prs.isEmpty || !issues.isEmpty {
                        MiloDivider()
                        HStack {
                            Text("Pull Requests (\(prs.count))")
                                .font(.system(size: MiloTypography.xs, weight: .semibold).monospacedDigit())
                                .foregroundStyle(palette.textSecondary)
                            Spacer()
                            MiloPillButton(title: showCreatePR ? L("收起", "Hide") : L("创建 PR", "New PR"), icon: .PLUS) {
                                withAnimation(MiloMotion.quick) {
                                    showCreatePR.toggle()
                                }
                            }
                            .disabled(isRunningGitOp)
                        }
                        if showCreatePR {
                            HStack(spacing: 6) {
                                TextField(L("PR 标题", "PR title"), text: $prTitle)
                                    .textFieldStyle(.plain)
                                    .font(.system(size: MiloTypography.sm))
                                    .padding(8)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                                    .onSubmit { runCreatePR(project: project) }
                                MiloPillButton(title: L("提交 PR", "Create PR"), isActive: true) {
                                    runCreatePR(project: project)
                                }
                                .disabled(isRunningGitOp || prTitle.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                            }
                            .transition(.opacity)
                        }
                        ForEach(prs.prefix(5)) { pr in
                            Button {
                                if let u = URL(string: pr.url), !pr.url.isEmpty {
                                    MiloSafeURLRouter.handle(u, store: store)
                                }
                            } label: {
                                HStack(spacing: 6) {
                                    Text("#\(pr.number)")
                                        .font(.system(size: MiloTypography.xs, weight: .semibold, design: .monospaced))
                                        .foregroundStyle(palette.accent)
                                    Text(pr.title)
                                        .font(.system(size: MiloTypography.xs))
                                        .foregroundStyle(palette.textPrimary)
                                        .lineLimit(1)
                                    Spacer(minLength: 4)
                                    Text(pr.state)
                                        .font(.system(size: MiloTypography.xs))
                                        .foregroundStyle(palette.textMuted)
                                    if !pr.url.isEmpty {
                                        MiloIconView(.SHARE_UP, size: 12)
                                            .foregroundStyle(palette.textMuted)
                                    }
                                }
                                .padding(.vertical, 3)
                            }
                            .buttonStyle(.miloRow)
                            .disabled(pr.url.isEmpty)
                        }

                        if !issues.isEmpty {
                            MiloDivider()
                            Text("Issues (\(issues.count))")
                                .font(.system(size: MiloTypography.xs, weight: .semibold))
                                .foregroundStyle(palette.textSecondary)
                            ForEach(issues.prefix(5)) { issue in
                                Button {
                                    if let u = URL(string: issue.url), !issue.url.isEmpty {
                                        MiloSafeURLRouter.handle(u, store: store)
                                    }
                                } label: {
                                    HStack(spacing: 6) {
                                        Text("#\(issue.number)")
                                            .font(.system(size: MiloTypography.xs, weight: .semibold, design: .monospaced))
                                            .foregroundStyle(palette.warning)
                                        Text(issue.title)
                                            .font(.system(size: MiloTypography.xs))
                                            .foregroundStyle(palette.textPrimary)
                                            .lineLimit(1)
                                        Spacer(minLength: 4)
                                        Text(issue.state)
                                            .font(.system(size: MiloTypography.xs))
                                            .foregroundStyle(palette.textMuted)
                                        if !issue.url.isEmpty {
                                            MiloIconView(.SHARE_UP, size: 12)
                                                .foregroundStyle(palette.textMuted)
                                        }
                                    }
                                    .padding(.vertical, 3)
                                }
                                .buttonStyle(.miloRow)
                                .disabled(issue.url.isEmpty)
                            }
                        }
                    }
                }
            }
            .task(id: project.id) {
                await store.refreshGitStatus(projectId: project.id)
                await store.fetchPullRequests(projectId: project.id)
                await store.fetchIssues(projectId: project.id)
            }
        }

        HStack(spacing: 4) {
            Button(L("本轮", "Last Turn")) {
                withAnimation(MiloMotion.quick) { diffScope = .last_turn }
            }
            .buttonStyle(.miloPlain)
            .font(.system(size: MiloTypography.sm, weight: diffScope == .last_turn ? .semibold : .medium))
            .foregroundStyle(diffScope == .last_turn ? palette.textPrimary : palette.textMuted)
            .frame(maxWidth: .infinity)
            .frame(height: 30)
            .background(diffScope == .last_turn ? palette.segmentedActive : Color.clear, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))

            Button(L("全部分支", "All Branch")) {
                withAnimation(MiloMotion.quick) { diffScope = .branch }
            }
            .buttonStyle(.miloPlain)
            .font(.system(size: MiloTypography.sm, weight: diffScope == .branch ? .semibold : .medium))
            .foregroundStyle(diffScope == .branch ? palette.textPrimary : palette.textMuted)
            .frame(maxWidth: .infinity)
            .frame(height: 30)
            .background(diffScope == .branch ? palette.segmentedActive : Color.clear, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
        }
        .padding(3)
        .background(palette.segmentedTrack, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
        .animation(MiloMotion.quick, value: diffScope)

        if shown.isEmpty {
            if project == nil, let session, (session.diffAdded + session.diffRemoved) > 0 {
                MiloSurfaceCard(padding: 16, radius: MiloRadius.lg) {
                    VStack(alignment: .leading, spacing: 8) {
                        Text(L("变更统计", "Changes"))
                            .font(.system(size: MiloTypography.base, weight: .semibold))
                        HStack(spacing: 12) {
                            Text("+\(session.diffAdded)")
                                .font(.system(size: MiloTypography.base, weight: .semibold, design: .monospaced).monospacedDigit())
                                .foregroundStyle(palette.success)
                            Text("-\(session.diffRemoved)")
                                .font(.system(size: MiloTypography.base, weight: .semibold, design: .monospaced).monospacedDigit())
                                .foregroundStyle(palette.danger)
                        }
                        Text(L("绑定项目后查看变更", "Bind a project to inspect diffs"))
                            .font(.system(size: MiloTypography.sm))
                            .foregroundStyle(palette.textSecondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            } else {
                MiloSurfaceCard(padding: 18, radius: MiloRadius.lg) {
                    Text(L("暂无变更", "No changes"))
                        .font(.system(size: MiloTypography.base))
                        .foregroundStyle(palette.textSecondary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        } else {
            ForEach(shown) { file in
                MiloSurfaceCard(padding: 14, radius: MiloRadius.lg) {
                    VStack(alignment: .leading, spacing: 10) {
                        HStack {
                            Text(file.path)
                                .font(.system(size: MiloTypography.sm, weight: .semibold, design: .monospaced))
                                .lineLimit(1)
                            Spacer()
                            Text("+\(file.additions)").font(.system(size: MiloTypography.sm).monospacedDigit()).foregroundStyle(palette.success)
                            Text("-\(file.deletions)").font(.system(size: MiloTypography.sm).monospacedDigit()).foregroundStyle(palette.danger)
                        }

                        ScrollView(.horizontal, showsIndicators: false) {
                            Text(styledDiffHunkText(file.hunk, palette: palette))
                                .lineSpacing(2)
                                .textSelection(.enabled)
                                .padding(10)
                        }
                        .background(palette.codeBg, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))

                        HStack(spacing: 8) {
                            Spacer()
                            MiloPillButton(title: L("复制 Diff", "Copy Diff"), icon: .COPY) {
                                MiloWorkspaceLauncher.copyToClipboard(file.hunk, toastMessage: L("已复制「\(file.path)」Diff", "Copied diff for \"\(file.path)\""), store: store)
                            }
                            MiloPillButton(title: L("引用追问", "Quote & Ask"), icon: .REPLY) {
                                store.requestComposerQuote(target: .CHAT, text: L("请针对变更文件 `\(file.path)`（+\(file.additions) -\(file.deletions)）进一步说明设计意图与边界影响：", "Please explain the design intent and edge-case impact of the changes in `\(file.path)` (+\(file.additions) -\(file.deletions)):"))
                                store.showToast(L("已将「\(file.path)」注入输入框", "Inserted \"\(file.path)\" into composer"))
                            }
                        }
                    }
                }
            }
        }
    }

    @MainActor
    private final class DiffHunkStyleCache {
        static let shared = DiffHunkStyleCache()
        private struct Key: Hashable {
            let hunk: String
            let isDark: Bool
            let bgHex: String
        }
        private var entries: [Key: AttributedString] = [:]
        private var insertionOrder: [Key] = []
        private let maxEntries = 64

        func styled(hunk: String, palette: MiloPalette) -> AttributedString {
            let key = Key(hunk: hunk, isDark: palette.isDark, bgHex: palette.bgChatHex)
            if let cached = entries[key] {
                return cached
            }
            let lines = hunk.split(separator: "\n", omittingEmptySubsequences: false)
            var combined = AttributedString()
            let addedColor = palette.diffAdded
            let removedColor = palette.diffRemoved
            let headerColor = palette.diffHunk
            let monoFont = Font.system(size: MiloTypography.xs, design: .monospaced)

            for (idx, line) in lines.enumerated() {
                var part = AttributedString(String(line))
                part.font = monoFont
                if line.hasPrefix("+") {
                    part.foregroundColor = addedColor
                } else if line.hasPrefix("-") {
                    part.foregroundColor = removedColor
                } else if line.hasPrefix("@@") {
                    part.foregroundColor = headerColor
                } else {
                    part.foregroundColor = palette.codeText
                }
                combined.append(part)
                if idx < lines.count - 1 {
                    var nl = AttributedString("\n")
                    nl.font = monoFont
                    combined.append(nl)
                }
            }
            if entries.count >= maxEntries, let oldest = insertionOrder.first {
                insertionOrder.removeFirst()
                entries.removeValue(forKey: oldest)
            }
            entries[key] = combined
            insertionOrder.append(key)
            return combined
        }
    }

    private func styledDiffHunkText(_ hunk: String, palette: MiloPalette) -> AttributedString {
        DiffHunkStyleCache.shared.styled(hunk: hunk, palette: palette)
    }

    @ViewBuilder
    private func subagentsContent(session: ChatSession?, subagents: [ChatSession]) -> some View {
        if subagents.isEmpty {
            MiloSurfaceCard(padding: 18, radius: MiloRadius.lg) {
                VStack(alignment: .leading, spacing: 8) {
                    Text(L("暂无子代理", "No Subagents"))
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                    Text(L("输入 /agents 启动子代理", "Type /agents to spawn subagents"))
                        .font(.system(size: MiloTypography.sm))
                        .foregroundStyle(palette.textSecondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        } else {
            ForEach(subagents) { sa in
                MiloSurfaceCard(padding: 14, radius: MiloRadius.lg) {
                    VStack(alignment: .leading, spacing: 8) {
                        HStack {
                            ActivityDotView(activity: sa.subagentStatus.toActivityState())
                            Text(sa.title).font(.system(size: MiloTypography.base, weight: .semibold))
                            Spacer()
                            Text(sa.durationLabel.map { MiloL10n.localize($0) } ?? sa.modelName)
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(palette.textSecondary)
                        }

                        if let isolation = sa.isolationBadge {
                            Text(L("隔离环境：\(MiloL10n.localize(isolation))", "Isolation: \(MiloL10n.localize(isolation))"))
                                .font(.system(size: MiloTypography.sm))
                                .foregroundStyle(palette.textSecondary)
                        }

                        LazyVGrid(columns: [GridItem(.adaptive(minimum: 112), spacing: 6)], alignment: .leading, spacing: 6) {
                            MiloPillButton(title: L("切入查看", "Inspect")) { store.selectSession(sa.id) }
                            if sa.subagentStatus == .COMPLETED && (sa.isolationBadge?.isEmpty == false || sa.worktreeStrategy != nil) {
                                MiloPillButton(title: isRunningGitOp ? L("合并中…", "Merging…") : L("合并回主工作区", "Merge Back"), isActive: true) {
                                    guard !isRunningGitOp else { return }
                                    isRunningGitOp = true
                                    Task { @MainActor in
                                        defer { isRunningGitOp = false }
                                        let res = await store.mergeSubagentWorktree(sa.id)
                                        store.showToast(res.ok ? L("已合并子代理工作区：\(res.summary)", "Merged subagent worktree: \(res.summary)") : (res.error ?? L("合并失败", "Merge failed")))
                                    }
                                }
                                .disabled(isRunningGitOp)
                            }
                            MiloPillButton(title: L("分离独立", "Detach")) {
                                store.detachSubagent(sa.id)
                                store.showToast(L("已分离为独立会话", "Detached as standalone thread"))
                            }
                            MiloPillButton(title: L("归档", "Archive")) { store.archiveSubagent(sa.id) }
                        }
                    }
                }
            }

            if let sid = session?.id, store.countFinishedSubagents(subagents) > 0 {
                MiloPillButton(title: L("收纳已完成", "Archive Finished"), icon: .ARCHIVE, isActive: true) {
                    let cnt = store.archiveFinishedSubagents(parentSessionId: sid)
                    if cnt > 0 { store.showToast(L("已收纳 \(cnt) 个已完成子代理", "Archived \(cnt) finished subagent(s)")) }
                }
            }
        }
    }

    @ViewBuilder
    private func contextInfoContent(session: ChatSession?, project: ProjectItem?) -> some View {
        if let session {
            let breakdown = store.computeActiveContextBreakdown(
                draftText: session.draftText,
                stagedAttachmentCount: session.stagedAttachments.count,
                targetSessionId: session.id
            )
            let pct = breakdown.usagePercent

            MiloSurfaceCard(padding: 16, radius: MiloRadius.lg) {
                VStack(alignment: .leading, spacing: 10) {
                    HStack {
                        ContextRingGaugeView(fraction: breakdown.usageFraction)
                        Text(L("上下文 · \(pct)%", "Context · \(pct)%"))
                            .font(.system(size: MiloTypography.base, weight: .semibold).monospacedDigit())
                    }
                    Text(L(
                        "\(store.formatTokenCount(breakdown.usedTokens)) / \(store.formatTokenCount(breakdown.maxTokens)) tokens（剩余 \(store.formatTokenCount(breakdown.remainingTokens))）",
                        "\(store.formatTokenCount(breakdown.usedTokens)) / \(store.formatTokenCount(breakdown.maxTokens)) tokens (\(store.formatTokenCount(breakdown.remainingTokens)) left)"
                    ))
                        .font(.system(size: MiloTypography.sm).monospacedDigit())
                        .foregroundStyle(palette.textSecondary)
                    MiloPillButton(title: L("压缩上下文", "Compact Context"), icon: .SPARKLE, isActive: true) {
                        let saved = store.compactActiveSessionContext(sessionId: session.id)
                        store.showToast(saved > 0 ? L("节省 \(store.formatTokenCount(saved)) tokens", "Saved \(store.formatTokenCount(saved)) tokens") : L("上下文已足够精简", "Context is already compact"))
                    }
                }
            }

            MiloSurfaceCard(padding: 16, radius: MiloRadius.lg) {
                VStack(alignment: .leading, spacing: 8) {
                    Text(L("工作区", "Workspace")).font(.system(size: MiloTypography.base, weight: .semibold))
                    Text("\(session.providerName) · \(session.modelName)")
                        .font(.system(size: MiloTypography.sm)).foregroundStyle(palette.textSecondary)
                    Text(L(
                        "隔离：\(store.getSessionIsolationMode(session.id) == .WORKTREE ? "Git Worktree" : "本地目录")",
                        "Isolation: \(store.getSessionIsolationMode(session.id) == .WORKTREE ? "Git Worktree" : "Local Directory")"
                    ))
                        .font(.system(size: MiloTypography.sm)).foregroundStyle(palette.textSecondary)
                    if let project {
                        Text(project.workspacePath)
                            .font(.system(size: MiloTypography.sm, design: .monospaced))
                            .foregroundStyle(palette.textMuted)
                    }
                }
            }

            if let project {
                let scripts = store.workspaceScripts[project.id] ?? []
                MiloSurfaceCard(padding: 16, radius: MiloRadius.lg) {
                    VStack(alignment: .leading, spacing: 10) {
                        HStack {
                            Text(L("脚本 (\(scripts.count))", "Scripts (\(scripts.count))")).font(.system(size: MiloTypography.base, weight: .semibold).monospacedDigit())
                            Spacer()
                            MiloPillButton(title: L("探测", "Scan"), icon: .REFRESH) {
                                Task { @MainActor in await store.refreshWorkspaceScripts(projectId: project.id) }
                            }
                        }
                        if scripts.isEmpty {
                            Text(L("未检测到脚本", "No scripts detected"))
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(palette.textMuted)
                        } else {
                            ForEach(scripts) { sc in
                                HStack {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(sc.name).font(.system(size: MiloTypography.sm, weight: .semibold))
                                        Text(sc.command)
                                            .font(.system(size: MiloTypography.xs, design: .monospaced))
                                            .foregroundStyle(palette.textMuted)
                                            .lineLimit(1)
                                    }
                                    Spacer()
                                    if sc.isRunning {
                                        MiloPillButton(title: L("停止", "Stop"), isActive: true) {
                                            Task { @MainActor in
                                                _ = await store.stopWorkspaceScript(projectId: project.id, scriptId: sc.id)
                                            }
                                        }
                                    } else {
                                        MiloPillButton(title: L("运行", "Run"), icon: .PLAY) {
                                            Task { @MainActor in
                                                let r = await store.startWorkspaceScript(projectId: project.id, scriptId: sc.id)
                                                store.showToast(r.ok ? L("脚本「\(sc.name)」已启动", "Started script \"\(sc.name)\"") : (r.error ?? L("启动失败", "Failed to start")))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                .task(id: "scripts_\(project.id)") {
                    await store.refreshWorkspaceScripts(projectId: project.id)
                }
            }

            MiloSurfaceCard(padding: 16, radius: MiloRadius.lg) {
                VStack(alignment: .leading, spacing: 8) {
                    Text(L("终端", "Terminal")).font(.system(size: MiloTypography.base, weight: .semibold))
                    HStack(spacing: 6) {
                        TextField(L("输入命令…", "Run command…"), text: $termCommand)
                            .textFieldStyle(.plain)
                            .font(.system(size: MiloTypography.sm, design: .monospaced))
                            .padding(8)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                            .onSubmit { runTerminal(project: project, session: session) }
                        MiloPillButton(title: isRunningTerminal ? L("运行中…", "Running…") : L("执行", "Run"), icon: .PLAY, isActive: !termCommand.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) {
                            runTerminal(project: project, session: session)
                        }
                        .disabled(isRunningTerminal || termCommand.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                    if !termOutput.isEmpty {
                        ScrollView {
                            Text(termOutput)
                                .font(.system(size: MiloTypography.xs, design: .monospaced))
                                .foregroundStyle(palette.codeText)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .textSelection(.enabled)
                        }
                        .padding(10)
                        .frame(maxHeight: 130)
                        .background(palette.codeBg, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                    }
                }
            }
        }
    }
}
