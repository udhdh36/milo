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
            store.showToast(res.ok ? "已切换到 \(res.branch)" : (res.error ?? "切换分支失败"))
            if res.ok { newBranchName = "" }
        }
    }

    private func runCommit(project: ProjectItem, push: Bool) {
        let msg = gitCommitMsg.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !msg.isEmpty, !isRunningGitOp else {
            if msg.isEmpty { store.showToast("请先填写 Commit 提交说明") }
            return
        }
        isRunningGitOp = true
        Task { @MainActor in
            defer { isRunningGitOp = false }
            let res = await store.commitGitChanges(projectId: project.id, message: msg, push: push)
            store.showToast(res.ok ? (push ? "已提交并推送远程" : "提交成功") : (res.error ?? (push ? "推送失败" : "提交失败")))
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
                    store.showToast("已推送本地提交到远程")
                    await store.refreshGitStatus(projectId: project.id)
                } else {
                    let errMsg = res.error.isEmpty ? res.output : res.error
                    store.showToast(errMsg.isEmpty ? "推送失败（exit \(res.exitCode)）" : errMsg)
                }
            } else {
                store.showToast("守护进程未连接")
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
            store.showToast(res.ok ? "PR 已创建：\(res.url)" : (res.error ?? "PR 创建失败"))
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
                termOutput = "守护进程未连接"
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
                    (RightInspectorTab.DIFF, "变更审查"),
                    (.AGENTS, "子代理 (\(subagents.count))"),
                    (.INFO, "上下文")
                ], id: \.0) { tab, title in
                    let active = state.rightInspectorTab == tab
                    Button {
                        store.setRightInspectorTab(tab)
                    } label: {
                        Text(title)
                            .font(.system(size: MiloTypography.sm, weight: active ? .semibold : .medium))
                            .foregroundStyle(active ? palette.textPrimary : palette.textSecondary)
                            .lineLimit(1)
                            .padding(.horizontal, 10)
                            .frame(height: 30)
                            .background(active ? palette.bgSurface : Color.clear, in: RoundedRectangle(cornerRadius: 8))
                    }
                    .buttonStyle(.miloPlain)
                }

                Spacer()

                MiloIconButton(icon: .CLOSE, size: 14, helpText: "关闭检查器 (⌘/)") {
                    store.setRightPaneOpen(false)
                }
            }
            .padding(.horizontal, 12)
            .frame(height: 52)
            .background(palette.bgSidebar.ignoresSafeArea(.container, edges: .top))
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
        .background(palette.bgSurface)
        .overlay(alignment: .leading) {
            Rectangle().fill(palette.border).frame(width: 1)
        }
        .onChange(of: session?.id) { _, _ in
            resetInspectorInputState()
        }
        .onChange(of: project?.id) { _, _ in
            resetInspectorInputState()
        }
        .alert("工作区存在未提交改动", isPresented: $confirmAutoCommitPush) {
            Button("仅推送已有提交") {
                guard let pid = pendingAutoCommitProjectId, !isRunningGitOp else { return }
                isRunningGitOp = true
                Task { @MainActor in
                    defer { isRunningGitOp = false }
                    if let res = await store.execTerminal(projectId: pid, sessionId: session?.id, command: "git push") {
                        store.showToast(res.exitCode == 0 ? "已推送已有提交" : (res.error.isEmpty ? res.output : res.error))
                        await store.refreshGitStatus(projectId: pid)
                    } else {
                        store.showToast("守护进程未连接")
                    }
                }
                pendingAutoCommitProjectId = nil
            }
            Button("取消", role: .cancel) {
                pendingAutoCommitProjectId = nil
            }
        } message: {
            Text("Commit 提交说明为空，且当前仍有未提交的文件改动。请先填写提交说明再提交并推送，或仅推送已提交的本地记录。")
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
            MiloSurfaceCard(padding: 14, radius: 14) {
                VStack(alignment: .leading, spacing: 10) {
                    HStack {
                        Text("分支 · \(git?.branch ?? project.branch)")
                            .font(.system(size: MiloTypography.base, weight: .semibold, design: .monospaced))
                            .lineLimit(1)
                        if let git {
                            Text(git.dirtyCount > 0 ? "· \(git.dirtyCount) 处未提交" : "· 工作区干净")
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(git.dirtyCount > 0 ? palette.warning : palette.accent)
                                .lineLimit(1)
                        }
                        Spacer()
                        MiloPillButton(title: isRunningGitOp ? "执行中…" : "刷新状态", icon: .REFRESH) {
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
                        TextField("新建或切换分支名", text: $newBranchName)
                            .textFieldStyle(.plain)
                            .font(.system(size: MiloTypography.sm, design: .monospaced))
                            .padding(8)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                            .onSubmit { runCheckout(project: project, git: git) }
                        MiloPillButton(title: "切分支") {
                            runCheckout(project: project, git: git)
                        }
                        .disabled(isRunningGitOp || newBranchName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }

                    HStack(spacing: 6) {
                        TextField("Commit 提交说明…", text: $gitCommitMsg)
                            .textFieldStyle(.plain)
                            .font(.system(size: MiloTypography.sm))
                            .padding(8)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                            .onSubmit { runCommit(project: project, push: false) }
                        MiloPillButton(title: "提交", isActive: !gitCommitMsg.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) {
                            runCommit(project: project, push: false)
                        }
                        .disabled(isRunningGitOp || gitCommitMsg.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        MiloPillButton(title: "Push", icon: .SEND_UP) {
                            runPushAction(project: project, git: git)
                        }
                        .disabled(isRunningGitOp)
                    }

                    if git?.hasGhCli == true || !prs.isEmpty || !issues.isEmpty {
                        Divider()
                        HStack {
                            Text("Pull Requests (\(prs.count))")
                                .font(.system(size: MiloTypography.xs, weight: .semibold))
                                .foregroundStyle(palette.textSecondary)
                            Spacer()
                            MiloPillButton(title: showCreatePR ? "收起" : "创建 PR", icon: .PLUS) {
                                showCreatePR.toggle()
                            }
                            .disabled(isRunningGitOp)
                        }
                        if showCreatePR {
                            HStack(spacing: 6) {
                                TextField("PR 标题", text: $prTitle)
                                    .textFieldStyle(.plain)
                                    .font(.system(size: MiloTypography.sm))
                                    .padding(8)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                                    .onSubmit { runCreatePR(project: project) }
                                MiloPillButton(title: "提交 PR", isActive: true) {
                                    runCreatePR(project: project)
                                }
                                .disabled(isRunningGitOp || prTitle.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                            }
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
                            Divider()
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
            Button("本轮变更") { diffScope = .last_turn }
                .buttonStyle(.miloPlain)
                .font(.system(size: MiloTypography.sm, weight: diffScope == .last_turn ? .semibold : .medium))
                .foregroundStyle(diffScope == .last_turn ? palette.textPrimary : palette.textMuted)
                .frame(maxWidth: .infinity)
                .frame(height: 30)
                .background(diffScope == .last_turn ? palette.segmentedActive : Color.clear, in: RoundedRectangle(cornerRadius: 8))

            Button("分支全部变更") { diffScope = .branch }
                .buttonStyle(.miloPlain)
                .font(.system(size: MiloTypography.sm, weight: diffScope == .branch ? .semibold : .medium))
                .foregroundStyle(diffScope == .branch ? palette.textPrimary : palette.textMuted)
                .frame(maxWidth: .infinity)
                .frame(height: 30)
                .background(diffScope == .branch ? palette.segmentedActive : Color.clear, in: RoundedRectangle(cornerRadius: 8))
        }
        .padding(3)
        .background(palette.segmentedTrack, in: RoundedRectangle(cornerRadius: 10))

        if shown.isEmpty {
            if project == nil, let session, (session.diffAdded + session.diffRemoved) > 0 {
                MiloSurfaceCard(padding: 16, radius: 14) {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("会话工作区改动统计")
                            .font(.system(size: MiloTypography.base, weight: .semibold))
                        HStack(spacing: 12) {
                            Text("+\(session.diffAdded)")
                                .font(.system(size: MiloTypography.base, weight: .semibold, design: .monospaced))
                                .foregroundStyle(palette.accent)
                            Text("-\(session.diffRemoved)")
                                .font(.system(size: MiloTypography.base, weight: .semibold, design: .monospaced))
                                .foregroundStyle(palette.danger)
                        }
                        Text("该独立会话暂未绑定到具体项目目录，绑定项目后可查看逐文件 Diff 细节。")
                            .font(.system(size: MiloTypography.sm))
                            .foregroundStyle(palette.textSecondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            } else {
                MiloSurfaceCard(padding: 18) {
                    Text("当前范围暂无待审查的文件改动。")
                        .font(.system(size: MiloTypography.base))
                        .foregroundStyle(palette.textSecondary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        } else {
            ForEach(shown) { file in
                MiloSurfaceCard(padding: 14, radius: 14) {
                    VStack(alignment: .leading, spacing: 10) {
                        HStack {
                            Text(file.path)
                                .font(.system(size: MiloTypography.sm, weight: .semibold, design: .monospaced))
                                .lineLimit(1)
                            Spacer()
                            Text("+\(file.additions)").font(.system(size: MiloTypography.sm)).foregroundStyle(palette.accent)
                            Text("-\(file.deletions)").font(.system(size: MiloTypography.sm)).foregroundStyle(palette.danger)
                        }

                        ScrollView(.horizontal, showsIndicators: false) {
                            Text(styledDiffHunkText(file.hunk, palette: palette))
                                .lineSpacing(2)
                                .textSelection(.enabled)
                                .padding(10)
                        }
                        .background(palette.codeBg, in: RoundedRectangle(cornerRadius: 10))

                        HStack(spacing: 8) {
                            Spacer()
                            MiloPillButton(title: "复制 Diff", icon: .COPY) {
                                MiloWorkspaceLauncher.copyToClipboard(file.hunk, toastMessage: "已复制「\(file.path)」Diff", store: store)
                            }
                            MiloPillButton(title: "引用追问", icon: .REPLY) {
                                store.requestComposerQuote(target: .CHAT, text: "请针对变更文件 `\(file.path)`（+\(file.additions) -\(file.deletions)）进一步说明设计意图与边界影响：")
                                store.showToast("已将「\(file.path)」注入输入框")
                            }
                        }
                    }
                }
            }
        }
    }

    private func styledDiffHunkText(_ hunk: String, palette: MiloPalette) -> AttributedString {
        let lines = hunk.split(separator: "\n", omittingEmptySubsequences: false)
        var combined = AttributedString()
        let addedColor = Color(hex: "#34D399")
        let removedColor = Color(hex: "#F87171")
        let headerColor = Color(hex: "#93C5FD")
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
        return combined
    }

    @ViewBuilder
    private func subagentsContent(session: ChatSession?, subagents: [ChatSession]) -> some View {
        if subagents.isEmpty {
            MiloSurfaceCard(padding: 18) {
                VStack(alignment: .leading, spacing: 10) {
                    Text("当前会话尚未启动子代理")
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                    Text("在输入框点亮 Agents 胶囊或发送 `/agents`，即可并行派生多个独立工作流子代理。")
                        .font(.system(size: MiloTypography.sm))
                        .foregroundStyle(palette.textSecondary)
                }
            }
        } else {
            ForEach(subagents) { sa in
                MiloSurfaceCard(padding: 14, radius: 14) {
                    VStack(alignment: .leading, spacing: 8) {
                        HStack {
                            ActivityDotView(activity: sa.subagentStatus.toActivityState())
                            Text(sa.title).font(.system(size: MiloTypography.base, weight: .semibold))
                            Spacer()
                            Text(sa.durationLabel ?? sa.modelName)
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(palette.textSecondary)
                        }

                        if let isolation = sa.isolationBadge {
                            Text("隔离环境：\(isolation)")
                                .font(.system(size: MiloTypography.sm))
                                .foregroundStyle(palette.textSecondary)
                        }

                        LazyVGrid(columns: [GridItem(.adaptive(minimum: 112), spacing: 6)], alignment: .leading, spacing: 6) {
                            MiloPillButton(title: "切入查看") { store.selectSession(sa.id) }
                            if sa.subagentStatus == .COMPLETED && (sa.isolationBadge?.isEmpty == false || sa.worktreeStrategy != nil) {
                                MiloPillButton(title: isRunningGitOp ? "合并中…" : "合并回主工作区", isActive: true) {
                                    guard !isRunningGitOp else { return }
                                    isRunningGitOp = true
                                    Task { @MainActor in
                                        defer { isRunningGitOp = false }
                                        let res = await store.mergeSubagentWorktree(sa.id)
                                        store.showToast(res.ok ? "已合并子代理工作区：\(res.summary)" : (res.error ?? "合并失败"))
                                    }
                                }
                                .disabled(isRunningGitOp)
                            }
                            MiloPillButton(title: "分离独立") {
                                store.detachSubagent(sa.id)
                                store.showToast("已分离为独立会话")
                            }
                            MiloPillButton(title: "归档") { store.archiveSubagent(sa.id) }
                        }
                    }
                }
            }

            if let sid = session?.id, store.countFinishedSubagents(subagents) > 0 {
                MiloPillButton(title: "一键收纳已完成子代理", icon: .ARCHIVE, isActive: true) {
                    let cnt = store.archiveFinishedSubagents(parentSessionId: sid)
                    if cnt > 0 { store.showToast("已收纳 \(cnt) 个已完成子代理") }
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

            MiloSurfaceCard(padding: 16) {
                VStack(alignment: .leading, spacing: 10) {
                    HStack {
                        ContextRingGaugeView(fraction: breakdown.usageFraction)
                        Text("上下文占用 · \(pct)%")
                            .font(.system(size: MiloTypography.base, weight: .semibold))
                    }
                    Text("\(store.formatTokenCount(breakdown.usedTokens)) / \(store.formatTokenCount(breakdown.maxTokens)) tokens（剩余 \(store.formatTokenCount(breakdown.remainingTokens))）")
                        .font(.system(size: MiloTypography.sm))
                        .foregroundStyle(palette.textSecondary)
                    MiloPillButton(title: "压缩当前上下文", icon: .SPARKLE, isActive: true) {
                        let saved = store.compactActiveSessionContext(sessionId: session.id)
                        store.showToast(saved > 0 ? "节省 \(store.formatTokenCount(saved)) tokens" : "上下文已足够精简")
                    }
                }
            }

            MiloSurfaceCard(padding: 16) {
                VStack(alignment: .leading, spacing: 8) {
                    Text("工作区绑定信息").font(.system(size: MiloTypography.base, weight: .semibold))
                    Text("提供商：\(session.providerName) · \(session.modelName)")
                        .font(.system(size: MiloTypography.sm)).foregroundStyle(palette.textSecondary)
                    Text("隔离策略：\(store.getSessionIsolationMode(session.id) == .WORKTREE ? "Git Worktree" : "本地工作目录")")
                        .font(.system(size: MiloTypography.sm)).foregroundStyle(palette.textSecondary)
                    if let project {
                        Text("目录：\(project.workspacePath)")
                            .font(.system(size: MiloTypography.sm, design: .monospaced))
                            .foregroundStyle(palette.textMuted)
                    }
                }
            }

            if let project {
                let scripts = store.workspaceScripts[project.id] ?? []
                MiloSurfaceCard(padding: 16) {
                    VStack(alignment: .leading, spacing: 10) {
                        HStack {
                            Text("工作区脚本 (\(scripts.count))").font(.system(size: MiloTypography.base, weight: .semibold))
                            Spacer()
                            MiloPillButton(title: "探测", icon: .REFRESH) {
                                Task { @MainActor in await store.refreshWorkspaceScripts(projectId: project.id) }
                            }
                        }
                        if scripts.isEmpty {
                            Text("未检测到 package.json / Makefile / go.mod / Cargo.toml 脚本")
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
                                        MiloPillButton(title: "停止", isActive: true) {
                                            Task { @MainActor in
                                                _ = await store.stopWorkspaceScript(projectId: project.id, scriptId: sc.id)
                                            }
                                        }
                                    } else {
                                        MiloPillButton(title: "运行", icon: .PLAY) {
                                            Task { @MainActor in
                                                let r = await store.startWorkspaceScript(projectId: project.id, scriptId: sc.id)
                                                store.showToast(r.ok ? "脚本「\(sc.name)」已启动" : (r.error ?? "启动失败"))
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

            MiloSurfaceCard(padding: 16) {
                VStack(alignment: .leading, spacing: 8) {
                    Text("宿主机终端速执行").font(.system(size: MiloTypography.base, weight: .semibold))
                    HStack(spacing: 6) {
                        TextField("输入 Shell 命令（在工作区运行）…", text: $termCommand)
                            .textFieldStyle(.plain)
                            .font(.system(size: MiloTypography.sm, design: .monospaced))
                            .padding(8)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                            .onSubmit { runTerminal(project: project, session: session) }
                        MiloPillButton(title: isRunningTerminal ? "运行中…" : "执行", icon: .PLAY, isActive: !termCommand.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) {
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
                        .background(palette.codeBg, in: RoundedRectangle(cornerRadius: 8))
                    }
                }
            }
        }
    }
}
