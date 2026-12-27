import AppKit
import SwiftUI

/// Ultra-clean Providers & Usage view following Milo's minimal borderless layout:
/// - No outer card frames, section headers, or clutter between providers
/// - Floating-text quota bars with external right-aligned percentages
/// - Borderless period picker (今日 / 本周 / 本月 / 累计) + Tokens & Cost on the same visual plane
/// - Expandable inline drawer per provider for account actions, OpenCode model config, API keys, and CLI updates
struct ProvidersUsageSettingsView: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Bindable var store: AppStore
    var onOpenProviderConfig: ((String) -> Void)? = nil
    var onOpenOpenCodeConfig: (() -> Void)? = nil
    var onShowAuthLinkConfirm: ((_ provider: String, _ url: String) -> Void)? = nil

    @State private var expandedProvider: String? = nil
    @State private var periodByProvider: [String: UsageStatsPeriod] = [:]
    @State private var checkingUpdateProviders: Set<String> = []
    @State private var updatingProviders: Set<String> = []
    @State private var pendingConfirmUpdateProvider: String? = nil
    @State private var authBusyProvider: String? = nil

    // Inline API Key / Endpoint editor state
    @State private var editingApiProvider: String? = nil
    @State private var apiKeyDraft: String = ""
    @State private var baseUrlDraft: String = ""
    @State private var defaultModelDraft: String = ""
    @State private var customModelsDraft: String = ""
    @State private var savingApiProvider: String? = nil

    // Inline OpenCode model config state
    @State private var openCodeConfigExpanded: Bool = false
    @State private var openCodeConfigLoading: Bool = false
    @State private var openCodeConfigSaving: Bool = false
    @State private var openCodeModelDraft: String = ""
    @State private var openCodeSmallModelDraft: String = ""
    @State private var openCodeAvailableModels: [String] = []

    // Custom OpenAI-compatible provider quick form
    @State private var showAddCustomForm: Bool = false

    private var subs: [ProviderSubscriptionState] {
        store.state.providerSubscriptions
    }

    private var trackColor: Color {
        palette.isDark ? Color.white.opacity(0.055) : Color.black.opacity(0.045)
    }

    private var drawerBgColor: Color {
        palette.isDark ? Color.white.opacity(0.04) : palette.bgSurface
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            HStack(spacing: 10) {
                Spacer()
                MiloIconButton(icon: .REFRESH, size: 16, helpText: L("刷新提供商与用量", "Refresh providers & usage")) {
                    let cnt = store.refreshHostSubscriptions()
                    store.showToast(L("正在刷新模型与用量（\(cnt) 个已启用）", "Refreshing models & usage (\(cnt) enabled)"))
                }
            }

            VStack(alignment: .leading, spacing: 22) {
                ForEach(subs) { sub in
                    providerBlock(sub)
                }
            }

            if !subs.contains(where: { $0.provider == "Custom" }) {
                if showAddCustomForm && onOpenProviderConfig == nil {
                    customProviderAddDrawer()
                        .transition(.opacity)
                } else {
                    Button {
                        if let onOpenProviderConfig {
                            onOpenProviderConfig("Custom")
                        } else {
                            openAddCustomForm()
                        }
                    } label: {
                        HStack(spacing: 6) {
                            MiloIconView(.PLUS, size: 14)
                            Text(L("添加自定义 OpenAI 兼容通道", "Add Custom OpenAI-Compatible Provider"))
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                        }
                        .foregroundStyle(palette.textMuted)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 8)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.miloPlain)
                }
            }
        }
    }

    // MARK: - Provider Block

    @ViewBuilder
    private func providerBlock(_ sub: ProviderSubscriptionState) -> some View {
        let isExpanded = expandedProvider == sub.provider
        let tier = displayTier(for: sub)

        VStack(alignment: .leading, spacing: 10) {
            // Header row: [Logo] [Name] [Tier] [Chevron]   ...   [Action Icon] [Switch]
            HStack(spacing: 8) {
                Button {
                    toggleExpand(sub)
                } label: {
                    HStack(spacing: 8) {
                        ProviderLogoView(provider: sub.provider, size: 20)
                        Text(sub.provider)
                            .font(.system(size: MiloTypography.lg, weight: .semibold))
                            .foregroundStyle(palette.textPrimary)
                            .lineLimit(1)
                        if !tier.isEmpty {
                            Text(tier)
                                .font(.system(size: MiloTypography.sm, weight: .regular))
                                .foregroundStyle(palette.textMuted)
                                .lineLimit(1)
                        }
                        MiloIconView(.CHEVRON_RIGHT, size: 13)
                            .foregroundStyle(palette.textMuted)
                            .rotationEffect(.degrees(isExpanded ? 90 : 0))
                            .animation(reduceMotion ? nil : MiloMotion.quick, value: isExpanded)
                    }
                    .padding(.vertical, 4)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.miloPlain)

                Spacer(minLength: 8)

                Button {
                    handleRightActionIconTap(sub)
                } label: {
                    MiloIconView(actionIcon(for: sub), size: 17)
                        .foregroundStyle(isExpanded ? palette.textPrimary : palette.textMuted)
                        .frame(width: 30, height: 30)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.miloPlain)
                .help(actionIconHelp(for: sub))

                MiloSwitch(isOn: sub.isEnabled) {
                    handleSwitchToggle(sub)
                }
            }

            // Usage / Status Strip (flush left, full width)
            usageContent(for: sub)
                .opacity(sub.isEnabled || !sub.authenticated ? 1.0 : 0.48)

            // Expandable Inline Drawer
            if isExpanded {
                inlineDrawer(for: sub)
                    .transition(.opacity.combined(with: .move(edge: .top)))
            }
        }
    }

    @ViewBuilder
    private func usageContent(for sub: ProviderSubscriptionState) -> some View {
        if sub.authenticated && sub.hasQuotaWindow && !sub.quotaWindows.isEmpty {
            VStack(alignment: .leading, spacing: 8) {
                ForEach(sub.quotaWindows) { win in
                    MiloQuotaWindowBar(
                        label: MiloQuotaFormatter.compactWindowLabel(windowId: win.id, rawLabel: win.label),
                        resetLabel: MiloQuotaFormatter.compactResetCountdown(win.resetLabel),
                        remainingPercent: win.remainingPercent,
                        isEnabled: sub.isEnabled,
                        height: 38
                    )
                }
            }
        } else if sub.authenticated && sub.hasQuotaWindow {
            MiloQuotaWindowBar(
                label: L("额度", "Quota"),
                resetLabel: MiloQuotaFormatter.compactResetCountdown(sub.windowResetLabel),
                remainingPercent: sub.windowRemainingPercent,
                isEnabled: sub.isEnabled,
                height: 38
            )
        } else if sub.authenticated {
            meteredUsageRow(for: sub)
        } else {
            unconnectedRow(for: sub)
        }
    }

    // Flat single-plane period selector + Tokens + Cost (matching OpenCode & DeepSeek in reference videos)
    @ViewBuilder
    private func meteredUsageRow(for sub: ProviderSubscriptionState) -> some View {
        let period = periodByProvider[sub.provider] ?? .month
        let metrics = sub.usageStats?.metrics(for: period) ?? UsagePeriodMetrics()
        let isPaidAPI = sub.provider == "DeepSeek" || sub.provider == "Custom" || (sub.hasApiKey && !sub.hasQuotaWindow) || metrics.costUsd > 0

        HStack(spacing: 12) {
            Menu {
                ForEach(UsageStatsPeriod.allCases, id: \.self) { opt in
                    Button {
                        periodByProvider[sub.provider] = opt
                    } label: {
                        if opt == period {
                            Text("✓  \(opt.label)")
                        } else {
                            Text(opt.label)
                        }
                    }
                }
            } label: {
                HStack(spacing: 4) {
                    Text(period.label)
                        .font(.system(size: MiloTypography.sm, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                    MiloIconView(.CHEVRON_DOWN, size: 12)
                        .foregroundStyle(palette.textMuted)
                }
                .padding(.vertical, 6)
                .contentShape(Rectangle())
            }
            .buttonStyle(.miloPlain)
            .menuIndicator(.hidden)

            Spacer(minLength: 8)

            HStack(alignment: .firstTextBaseline, spacing: 5) {
                Text(MiloQuotaFormatter.compactTokens(metrics.tokens))
                    .font(.system(size: MiloTypography.base, weight: .semibold).monospacedDigit())
                    .foregroundStyle(palette.textPrimary)
                Text("Tokens")
                    .font(.system(size: MiloTypography.xs, weight: .regular))
                    .foregroundStyle(palette.textMuted)
            }

            if isPaidAPI {
                Text(MiloQuotaFormatter.compactCostUSD(metrics.costUsd))
                    .font(.system(size: MiloTypography.base, weight: .semibold).monospacedDigit())
                    .foregroundStyle(palette.textPrimary)
                    .padding(.leading, 8)
            }
        }
        .padding(.horizontal, 14)
        .frame(height: 40)
        .background(trackColor, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
    }

    @ViewBuilder
    private func unconnectedRow(for sub: ProviderSubscriptionState) -> some View {
        let isApiOnly = sub.provider == "DeepSeek" || sub.provider == "Custom"
        let isOpenCode = sub.provider == "OpenCode"
        let statusText: String = {
            if isApiOnly { return L("未连接 API", "API Not Connected") }
            if isOpenCode { return L("未安装 OpenCode", "OpenCode Not Installed") }
            return L("未登录", "Signed Out")
        }()
        let actionText: String = {
            if isApiOnly { return L("配置密钥", "Configure Key") }
            if isOpenCode { return L("查看详情", "Details") }
            return L("登录或配置", "Sign In / Key")
        }()

        Button {
            if isApiOnly {
                if let onOpenProviderConfig {
                    onOpenProviderConfig(sub.provider)
                } else {
                    openApiEditor(for: sub)
                }
            } else {
                withAnimation(reduceMotion ? nil : MiloMotion.quick) {
                    expandedProvider = sub.provider
                }
            }
        } label: {
            HStack {
                Text(statusText)
                    .font(.system(size: MiloTypography.sm))
                    .foregroundStyle(palette.textMuted)
                Spacer()
                HStack(spacing: 4) {
                    Text(actionText)
                        .font(.system(size: MiloTypography.sm, weight: .medium))
                        .foregroundStyle(palette.textPrimary)
                    MiloIconView(.CHEVRON_RIGHT, size: 13)
                        .foregroundStyle(palette.textMuted)
                }
            }
            .padding(.horizontal, 14)
            .frame(height: 40)
            .background(trackColor, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
            .contentShape(RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
        }
        .buttonStyle(.miloPlain)
    }

    // MARK: - Inline Expandable Drawer

    @ViewBuilder
    private func inlineDrawer(for sub: ProviderSubscriptionState) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            if isAccountCLIProvider(sub.provider) {
                accountCLIDrawerContent(sub)
            } else if sub.provider == "OpenCode" {
                openCodeDrawerContent(sub)
            } else if sub.provider == "Ollama" {
                ollamaDrawerContent(sub)
            } else {
                apiProviderDrawerContent(sub)
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .background(drawerBgColor, in: RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular))
        .overlay(
            RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular)
                .stroke(palette.border.opacity(palette.isDark ? 0.6 : 0.9), lineWidth: 1)
        )
    }

    @ViewBuilder
    private func accountCLIDrawerContent(_ sub: ProviderSubscriptionState) -> some View {
        let authModeLabel = resolvedAuthMode(for: sub)
        let isBusy = authBusyProvider == sub.provider

        infoRow(label: L("认证方式", "Auth Method"), value: authModeLabel)

        HStack {
            Text(L("账户状态", "Account Status"))
                .font(.system(size: MiloTypography.sm))
                .foregroundStyle(palette.textMuted)
            Spacer()
            HStack(spacing: 6) {
                Circle()
                    .fill(sub.authenticated ? palette.success : palette.textMuted.opacity(0.6))
                    .frame(width: 7, height: 7)
                Text(sub.authenticated ? L("已登录", "Signed In") : L("未登录", "Signed Out"))
                    .font(.system(size: MiloTypography.sm, weight: .medium))
                    .foregroundStyle(palette.textPrimary)
            }
        }
        .padding(.vertical, 8)

        actionRow(
            title: isBusy ? L("正在发起账户切换…", "Switching account…") : L("切换账户", "Switch Account"),
            icon: .SWITCH_HORIZONTAL,
            disabled: isBusy
        ) {
            triggerAuthAction(sub.provider, action: "switch")
        }

        actionRow(
            title: sub.authenticated ? L("重新登录", "Sign In Again") : L("登录账户", "Sign In"),
            icon: .LOG_IN,
            disabled: isBusy
        ) {
            triggerAuthAction(sub.provider, action: "relogin")
        }

        if let onOpenProviderConfig {
            actionRow(
                title: sub.hasApiKey ? L("API 密钥（已配置）", "API Key (Configured)") : L("配置 API 密钥", "Configure API Key"),
                icon: .CHEVRON_RIGHT
            ) {
                onOpenProviderConfig(sub.provider)
            }
        } else {
            disclosureRow(
                title: editingApiProvider == sub.provider
                    ? L("收起 API 密钥配置", "Hide API Key Settings")
                    : (sub.hasApiKey ? L("API 密钥（已配置）", "API Key (Configured)") : L("配置 API 密钥", "Configure API Key")),
                isExpanded: editingApiProvider == sub.provider
            ) {
                toggleApiEditor(for: sub)
            }

            if editingApiProvider == sub.provider {
                inlineApiEditorFields(for: sub)
                    .padding(.top, 6)
                    .padding(.bottom, 6)
            }
        }

        if hasManagedCLI(sub) {
            MiloDivider().padding(.vertical, 6)
            cliVersionFooter(for: sub)
        }
    }

    @ViewBuilder
    private func openCodeDrawerContent(_ sub: ProviderSubscriptionState) -> some View {
        if let onOpenOpenCodeConfig {
            actionRow(
                title: L("模型配置", "Model Configuration"),
                icon: .CHEVRON_RIGHT
            ) {
                onOpenOpenCodeConfig()
            }
        } else {
            disclosureRow(
                title: L("模型配置", "Model Configuration"),
                isExpanded: openCodeConfigExpanded
            ) {
                if openCodeConfigExpanded {
                    withAnimation(reduceMotion ? nil : MiloMotion.quick) { openCodeConfigExpanded = false }
                } else {
                    withAnimation(reduceMotion ? nil : MiloMotion.quick) { openCodeConfigExpanded = true }
                    loadOpenCodeConfig()
                }
            }

            if openCodeConfigExpanded {
                openCodeConfigEditor()
                    .padding(.top, 6)
                    .padding(.bottom, 6)
            }
        }

        if hasManagedCLI(sub) {
            MiloDivider().padding(.vertical, 6)
            cliVersionFooter(for: sub)
        }
    }

    @ViewBuilder
    private func openCodeConfigEditor() -> some View {
        VStack(alignment: .leading, spacing: 10) {
            if openCodeConfigLoading {
                Text(L("正在读取 OpenCode 配置…", "Loading OpenCode config…"))
                    .font(.system(size: MiloTypography.xs))
                    .foregroundStyle(palette.textMuted)
                    .padding(.vertical, 4)
            } else {
                VStack(alignment: .leading, spacing: 4) {
                    Text(L("主模型", "Primary Model"))
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textMuted)
                    if !openCodeAvailableModels.isEmpty {
                        Picker("", selection: $openCodeModelDraft) {
                            ForEach(openCodeAvailableModels, id: \.self) { slug in
                                Text(slug).tag(slug)
                            }
                        }
                        .labelsHidden()
                    } else {
                        TextField("opencode/...", text: $openCodeModelDraft)
                            .textFieldStyle(.plain)
                            .font(.system(size: MiloTypography.sm, design: .monospaced))
                            .padding(8)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                    }
                }

                VStack(alignment: .leading, spacing: 4) {
                    Text(L("轻量模型", "Small Model"))
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textMuted)
                    if !openCodeAvailableModels.isEmpty {
                        Picker("", selection: $openCodeSmallModelDraft) {
                            Text(L("跟随默认", "Default")).tag("")
                            ForEach(openCodeAvailableModels, id: \.self) { slug in
                                Text(slug).tag(slug)
                            }
                        }
                        .labelsHidden()
                    } else {
                        TextField("opencode/...", text: $openCodeSmallModelDraft)
                            .textFieldStyle(.plain)
                            .font(.system(size: MiloTypography.sm, design: .monospaced))
                            .padding(8)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                    }
                }

                HStack {
                    Spacer()
                    MiloPillButton(
                        title: openCodeConfigSaving ? L("保存中…", "Saving…") : L("保存配置", "Save"),
                        icon: .CHECK,
                        isActive: true
                    ) {
                        saveOpenCodeConfig()
                    }
                    .disabled(openCodeConfigSaving)
                }
            }
        }
        .padding(10)
        .background(palette.bgPrimary.opacity(palette.isDark ? 0.45 : 0.6), in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
    }

    @ViewBuilder
    private func ollamaDrawerContent(_ sub: ProviderSubscriptionState) -> some View {
        infoRow(label: L("认证方式", "Auth Method"), value: L("本地 Ollama", "Local Ollama"))
        if !sub.baseUrl.isEmpty {
            infoRow(label: L("服务地址", "Endpoint"), value: sub.baseUrl)
        }
        if let onOpenProviderConfig {
            actionRow(title: L("编辑端点与模型", "Edit Endpoint & Models"), icon: .CHEVRON_RIGHT) {
                onOpenProviderConfig("Ollama")
            }
        } else {
            disclosureRow(
                title: editingApiProvider == sub.provider ? L("收起端点配置", "Hide Endpoint Settings") : L("编辑端点与模型", "Edit Endpoint & Models"),
                isExpanded: editingApiProvider == sub.provider
            ) {
                toggleApiEditor(for: sub)
            }
            if editingApiProvider == sub.provider {
                inlineApiEditorFields(for: sub)
                    .padding(.top, 6)
            }
        }
    }

    @ViewBuilder
    private func apiProviderDrawerContent(_ sub: ProviderSubscriptionState) -> some View {
        infoRow(label: L("认证方式", "Auth Method"), value: "API Key")

        if sub.authenticated && !sub.balanceLabel.isEmpty {
            infoRow(label: L("账户余额", "Balance"), value: sub.balanceLabel)
        }

        if sub.authenticated {
            if let onOpenProviderConfig {
                actionRow(title: L("编辑密钥与端点", "Edit Key & Endpoint"), icon: .CHEVRON_RIGHT) {
                    onOpenProviderConfig(sub.provider)
                }
            } else {
                disclosureRow(
                    title: editingApiProvider == sub.provider ? L("收起密钥配置", "Hide Key Settings") : L("编辑密钥与端点", "Edit Key & Endpoint"),
                    isExpanded: editingApiProvider == sub.provider
                ) {
                    toggleApiEditor(for: sub)
                }

                if editingApiProvider == sub.provider {
                    inlineApiEditorFields(for: sub)
                        .padding(.top, 6)
                        .padding(.bottom, 6)
                }
            }

            Button {
                disconnectApiProvider(sub.provider)
            } label: {
                Text(savingApiProvider == sub.provider ? L("正在断开…", "Disconnecting…") : L("断开连接", "Disconnect"))
                    .font(.system(size: MiloTypography.sm, weight: .medium))
                    .foregroundStyle(palette.textSecondary)
                    .frame(maxWidth: .infinity)
                    .frame(height: 36)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                    .contentShape(RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
            }
            .buttonStyle(.miloPlain)
            .disabled(savingApiProvider == sub.provider)
            .padding(.top, 8)
        } else if let onOpenProviderConfig {
            Button {
                onOpenProviderConfig(sub.provider)
            } label: {
                Text(L("配置密钥", "Configure API Key"))
                    .font(.system(size: MiloTypography.sm, weight: .medium))
                    .foregroundStyle(palette.onAccent)
                    .frame(maxWidth: .infinity)
                    .frame(height: 36)
                    .background(palette.accent, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                    .contentShape(RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
            }
            .buttonStyle(.miloPlain)
            .padding(.top, 8)
        } else {
            inlineApiEditorFields(for: sub)
                .padding(.top, 6)
        }
    }

    @ViewBuilder
    private func inlineApiEditorFields(for sub: ProviderSubscriptionState) -> some View {
        let cfg = store.providerConfigs[sub.provider]
        let isSaving = savingApiProvider == sub.provider

        VStack(alignment: .leading, spacing: 8) {
            if sub.provider != "Ollama" {
                SecureField(
                    cfg?.hasApiKey == true ? L("已保存 API Key（留空保持不变）", "API Key saved (leave blank to keep)") : L("输入 API Key", "Enter API Key"),
                    text: $apiKeyDraft
                )
                .textFieldStyle(.plain)
                .font(.system(size: MiloTypography.sm, design: .monospaced))
                .padding(9)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
            }

            TextField(
                sub.provider == "Ollama"
                    ? "http://127.0.0.1:11434"
                    : L("Base URL（可选）", "Base URL (optional)"),
                text: $baseUrlDraft
            )
            .textFieldStyle(.plain)
            .font(.system(size: MiloTypography.sm, design: .monospaced))
            .padding(9)
            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))

            if sub.provider == "Custom" || sub.provider == "Ollama" {
                TextField(
                    L("自定义模型（逗号分隔，可选）", "Models (comma-separated, optional)"),
                    text: $customModelsDraft
                )
                .textFieldStyle(.plain)
                .font(.system(size: MiloTypography.sm, design: .monospaced))
                .padding(9)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
            }

            HStack(spacing: 8) {
                if cfg?.hasApiKey == true && isAccountCLIProvider(sub.provider) {
                    MiloPillButton(title: L("清除密钥", "Clear Key")) {
                        clearApiKey(for: sub.provider)
                    }
                    .disabled(isSaving)
                }
                Spacer()
                MiloPillButton(
                    title: isSaving ? L("保存中…", "Saving…") : L("保存", "Save"),
                    icon: .CHECK,
                    isActive: true
                ) {
                    saveApiConfig(for: sub.provider)
                }
                .disabled(isSaving)
            }
        }
    }

    @ViewBuilder
    private func customProviderAddDrawer() -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(L("自定义通道", "Custom Provider"))
                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
                Spacer()
                Button {
                    withAnimation(reduceMotion ? nil : MiloMotion.quick) {
                        showAddCustomForm = false
                    }
                } label: {
                    MiloIconView(.CLOSE, size: 14)
                        .foregroundStyle(palette.textMuted)
                        .frame(width: 24, height: 24)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.miloPlain)
            }
            SecureField("API Key", text: $apiKeyDraft)
                .textFieldStyle(.plain)
                .font(.system(size: MiloTypography.sm, design: .monospaced))
                .padding(9)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
            TextField("Base URL (https://api.openai.com/v1)", text: $baseUrlDraft)
                .textFieldStyle(.plain)
                .font(.system(size: MiloTypography.sm, design: .monospaced))
                .padding(9)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
            TextField(L("模型列表（逗号分隔，可选）", "Models (comma-separated, optional)"), text: $customModelsDraft)
                .textFieldStyle(.plain)
                .font(.system(size: MiloTypography.sm, design: .monospaced))
                .padding(9)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
            HStack {
                Spacer()
                MiloPillButton(
                    title: savingApiProvider == "Custom" ? L("保存中…", "Saving…") : L("保存并连接", "Save & Connect"),
                    icon: .CHECK,
                    isActive: true
                ) {
                    saveApiConfig(for: "Custom")
                }
                .disabled(savingApiProvider == "Custom")
            }
        }
        .padding(14)
        .background(drawerBgColor, in: RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular))
        .overlay(
            RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular)
                .stroke(palette.border, lineWidth: 1)
        )
    }

    // MARK: - CLI Version & Inline Update Confirm Footer

    @ViewBuilder
    private func cliVersionFooter(for sub: ProviderSubscriptionState) -> some View {
        let cliName = resolvedCLIDisplayName(for: sub)
        let curVer = sub.versionLabel.isEmpty ? L("已安装", "Installed") : sub.versionLabel
        let isChecking = checkingUpdateProviders.contains(sub.provider)
        let isUpdating = updatingProviders.contains(sub.provider)
        let showConfirm = pendingConfirmUpdateProvider == sub.provider

        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 8) {
                Text("\(cliName) · \(curVer)")
                    .font(.system(size: MiloTypography.xs).monospacedDigit())
                    .foregroundStyle(palette.textMuted)
                Spacer()

                if isUpdating {
                    Text(L("更新中…", "Updating…"))
                        .font(.system(size: MiloTypography.xs, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                } else if isChecking {
                    Text(L("检测中…", "Checking…"))
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textMuted)
                } else if sub.updateStatus == "available" || sub.updateStatus == "manual" {
                    Button {
                        withAnimation(reduceMotion ? nil : MiloMotion.quick) {
                            pendingConfirmUpdateProvider = showConfirm ? nil : sub.provider
                        }
                    } label: {
                        Text(L("更新", "Update"))
                            .font(.system(size: MiloTypography.xs, weight: .medium))
                            .foregroundStyle(palette.textPrimary)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 5)
                            .background(palette.bgElevated, in: Capsule(style: .circular))
                            .overlay(Capsule(style: .circular).stroke(palette.borderStrong, lineWidth: 1))
                            .contentShape(Capsule(style: .circular))
                    }
                    .buttonStyle(.miloPlain)
                } else if sub.updateStatus == "latest" {
                    Button {
                        triggerCheckUpdate(sub.provider)
                    } label: {
                        HStack(spacing: 4) {
                            MiloIconView(.CHECK, size: 12)
                            Text(L("最新", "Up to date"))
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                        }
                        .foregroundStyle(palette.success)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.miloPlain)
                } else {
                    Button {
                        triggerCheckUpdate(sub.provider)
                    } label: {
                        Text(L("待检测", "Check"))
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textMuted)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.miloPlain)
                }
            }
            .padding(.vertical, 4)

            if showConfirm && !isUpdating {
                HStack(spacing: 8) {
                    let changeLabel: String = {
                        if !sub.latestVersion.isEmpty && !sub.versionLabel.isEmpty {
                            return "v\(sub.versionLabel) → v\(sub.latestVersion)"
                        }
                        return L("运行官方 CLI 更新命令", "Run official CLI updater")
                    }()
                    Text(changeLabel)
                        .font(.system(size: MiloTypography.xs).monospacedDigit())
                        .foregroundStyle(palette.textMuted)
                    Spacer()
                    Button {
                        withAnimation(reduceMotion ? nil : MiloMotion.quick) {
                            pendingConfirmUpdateProvider = nil
                        }
                    } label: {
                        Text(L("取消", "Cancel"))
                            .font(.system(size: MiloTypography.xs, weight: .medium))
                            .foregroundStyle(palette.textSecondary)
                            .padding(.horizontal, 11)
                            .padding(.vertical, 5)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                            .contentShape(RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                    }
                    .buttonStyle(.miloPlain)

                    Button {
                        triggerUpdateCLI(sub.provider)
                    } label: {
                        Text(L("确认更新", "Confirm Update"))
                            .font(.system(size: MiloTypography.xs, weight: .semibold))
                            .foregroundStyle(palette.onAccent)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 5)
                            .background(palette.accent, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                            .contentShape(RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                    }
                    .buttonStyle(.miloPlain)
                }
                .padding(.top, 2)
                .transition(.opacity)
            }
        }
    }

    // MARK: - Shared Clean Row Primitives

    @ViewBuilder
    private func infoRow(label: String, value: String) -> some View {
        HStack {
            Text(label)
                .font(.system(size: MiloTypography.sm))
                .foregroundStyle(palette.textMuted)
            Spacer()
            Text(value)
                .font(.system(size: MiloTypography.sm, weight: .medium))
                .foregroundStyle(palette.textPrimary)
                .lineLimit(1)
        }
        .padding(.vertical, 8)
    }

    @ViewBuilder
    private func actionRow(title: String, icon: MiloIcon, disabled: Bool = false, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack {
                Text(title)
                    .font(.system(size: MiloTypography.sm, weight: .regular))
                    .foregroundStyle(disabled ? palette.textMuted : palette.textPrimary)
                Spacer()
                MiloIconView(icon, size: 15)
                    .foregroundStyle(palette.textMuted)
            }
            .padding(.vertical, 8)
            .contentShape(Rectangle())
        }
        .buttonStyle(.miloPlain)
        .disabled(disabled)
    }

    @ViewBuilder
    private func disclosureRow(title: String, isExpanded: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack {
                Text(title)
                    .font(.system(size: MiloTypography.sm, weight: .regular))
                    .foregroundStyle(palette.textPrimary)
                Spacer()
                MiloIconView(.CHEVRON_RIGHT, size: 14)
                    .foregroundStyle(palette.textMuted)
                    .rotationEffect(.degrees(isExpanded ? 90 : 0))
                    .animation(reduceMotion ? nil : MiloMotion.quick, value: isExpanded)
            }
            .padding(.vertical, 8)
            .contentShape(Rectangle())
        }
        .buttonStyle(.miloPlain)
    }

    // MARK: - Helpers & Actions

    private func isAccountCLIProvider(_ provider: String) -> Bool {
        provider == "Claude" || provider == "ChatGPT" || provider == "Antigravity"
    }

    private func hasManagedCLI(_ sub: ProviderSubscriptionState) -> Bool {
        if sub.provider == "DeepSeek" || sub.provider == "Custom" || sub.provider == "Ollama" {
            return false
        }
        return !sub.versionLabel.isEmpty || !sub.cliDisplayName.isEmpty
    }

    private func displayTier(for sub: ProviderSubscriptionState) -> String {
        if sub.provider == "DeepSeek" { return "API" }
        if sub.provider == "OpenCode" && sub.authenticated { return L("免费", "Free") }
        let compact = MiloQuotaFormatter.compactPlanTier(provider: sub.provider, rawPlan: sub.planLabel)
        if !sub.authenticated && (compact == "未登录" || compact == "未配置" || compact == "未安装") {
            return ""
        }
        return compact
    }

    private func actionIcon(for sub: ProviderSubscriptionState) -> MiloIcon {
        switch sub.provider {
        case "Claude", "ChatGPT", "Antigravity": return .USER
        case "OpenCode", "Ollama": return .SLIDERS
        default: return .KEY
        }
    }

    private func actionIconHelp(for sub: ProviderSubscriptionState) -> String {
        switch sub.provider {
        case "Claude", "ChatGPT", "Antigravity": return L("账户与 CLI 详情", "Account & CLI details")
        case "OpenCode", "Ollama": return L("模型配置与 CLI", "Model config & CLI")
        default: return L("API 密钥管理", "API Key settings")
        }
    }

    private func resolvedAuthMode(for sub: ProviderSubscriptionState) -> String {
        if !sub.authMode.isEmpty { return MiloL10n.localize(sub.authMode) }
        if sub.hasApiKey && !sub.hasQuotaWindow { return "API Key" }
        switch sub.provider {
        case "Claude": return L("Claude 账户", "Claude Account")
        case "ChatGPT": return L("ChatGPT 账户", "ChatGPT Account")
        case "Antigravity": return L("Google 账户", "Google Account")
        default: return "API Key"
        }
    }

    private func resolvedCLIDisplayName(for sub: ProviderSubscriptionState) -> String {
        if !sub.cliDisplayName.isEmpty { return sub.cliDisplayName }
        switch sub.provider {
        case "Claude": return "Claude Code"
        case "ChatGPT": return "Codex CLI"
        case "Antigravity": return "agy CLI"
        case "OpenCode": return "OpenCode"
        default: return sub.provider
        }
    }

    private func toggleExpand(_ sub: ProviderSubscriptionState) {
        withAnimation(reduceMotion ? nil : MiloMotion.quick) {
            if expandedProvider == sub.provider {
                expandedProvider = nil
                pendingConfirmUpdateProvider = nil
                openCodeConfigExpanded = false
                editingApiProvider = nil
            } else {
                expandedProvider = sub.provider
                pendingConfirmUpdateProvider = nil
                openCodeConfigExpanded = false
                editingApiProvider = (!sub.authenticated && !isAccountCLIProvider(sub.provider) && sub.provider != "OpenCode") ? sub.provider : nil
                if editingApiProvider == sub.provider {
                    preloadApiDrafts(for: sub.provider)
                }
            }
        }
    }

    private func handleRightActionIconTap(_ sub: ProviderSubscriptionState) {
        if (sub.provider == "DeepSeek" || sub.provider == "Custom") && !sub.authenticated {
            if let onOpenProviderConfig {
                onOpenProviderConfig(sub.provider)
            } else {
                openApiEditor(for: sub)
            }
            return
        }
        toggleExpand(sub)
    }

    private func handleSwitchToggle(_ sub: ProviderSubscriptionState) {
        if !sub.isEnabled && !sub.authenticated {
            store.showToast(L("请先完成 \(sub.provider) 登录或密钥配置", "Connect or sign in to \(sub.provider) first"))
            if sub.provider == "DeepSeek" || sub.provider == "Custom" {
                if let onOpenProviderConfig {
                    onOpenProviderConfig(sub.provider)
                } else {
                    openApiEditor(for: sub)
                }
            } else {
                withAnimation(reduceMotion ? nil : MiloMotion.quick) {
                    expandedProvider = sub.provider
                }
            }
            return
        }
        let wasEnabled = sub.isEnabled
        let next = store.toggleProviderSubscription(sub.provider)
        if wasEnabled && next {
            store.showToast(L("至少需保留一个启用中的提供商", "At least one provider must stay enabled"))
        }
    }

    private func preloadApiDrafts(for provider: String) {
        let cfg = store.providerConfigs[provider]
        apiKeyDraft = ""
        baseUrlDraft = cfg?.baseUrl ?? (provider == "Ollama" ? "http://127.0.0.1:11434" : "")
        defaultModelDraft = cfg?.defaultModel ?? ""
        customModelsDraft = cfg?.customModels.joined(separator: ", ") ?? ""
    }

    private func openApiEditor(for sub: ProviderSubscriptionState) {
        preloadApiDrafts(for: sub.provider)
        withAnimation(reduceMotion ? nil : MiloMotion.quick) {
            expandedProvider = sub.provider
            editingApiProvider = sub.provider
        }
    }

    private func toggleApiEditor(for sub: ProviderSubscriptionState) {
        withAnimation(reduceMotion ? nil : MiloMotion.quick) {
            if editingApiProvider == sub.provider {
                editingApiProvider = nil
            } else {
                preloadApiDrafts(for: sub.provider)
                editingApiProvider = sub.provider
            }
        }
    }

    private func openAddCustomForm() {
        preloadApiDrafts(for: "Custom")
        if baseUrlDraft.isEmpty { baseUrlDraft = "https://api.openai.com/v1" }
        withAnimation(reduceMotion ? nil : MiloMotion.quick) {
            showAddCustomForm = true
        }
    }

    private func saveApiConfig(for provider: String) {
        let key = apiKeyDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        let base = baseUrlDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        let mods = customModelsDraft
            .split(separator: ",")
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
        let defMod = defaultModelDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        let effectiveDefault = !defMod.isEmpty ? defMod : (mods.first ?? "")

        savingApiProvider = provider
        Task { @MainActor in
            let res = await store.configureProviderDetailed(
                provider: provider,
                apiKey: key.isEmpty ? nil : key,
                baseUrl: base,
                defaultModel: effectiveDefault,
                customModels: mods,
                clearApiKey: false,
                enabled: true
            )
            savingApiProvider = nil
            store.showToast(res.ok ? L("已保存 \(provider) 配置", "Saved \(provider) configuration") : (res.error ?? L("保存失败", "Failed to save")))
            if res.ok {
                apiKeyDraft = ""
                editingApiProvider = nil
                showAddCustomForm = false
            }
        }
    }

    private func clearApiKey(for provider: String) {
        savingApiProvider = provider
        Task { @MainActor in
            let res = await store.configureProviderDetailed(
                provider: provider,
                apiKey: nil,
                baseUrl: baseUrlDraft.trimmingCharacters(in: .whitespacesAndNewlines),
                defaultModel: defaultModelDraft.trimmingCharacters(in: .whitespacesAndNewlines),
                customModels: customModelsDraft.split(separator: ",").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty },
                clearApiKey: true
            )
            savingApiProvider = nil
            store.showToast(res.ok ? L("已清除 \(provider) API 密钥", "Cleared \(provider) API Key") : (res.error ?? L("清除失败", "Failed to clear")))
            if res.ok { apiKeyDraft = "" }
        }
    }

    private func disconnectApiProvider(_ provider: String) {
        savingApiProvider = provider
        Task { @MainActor in
            let res = await store.configureProviderDetailed(
                provider: provider,
                apiKey: nil,
                baseUrl: "",
                defaultModel: "",
                customModels: [],
                clearApiKey: true,
                enabled: false
            )
            savingApiProvider = nil
            store.showToast(res.ok ? L("已断开 \(provider) 连接", "Disconnected \(provider)") : (res.error ?? L("断开失败", "Disconnect failed")))
            if res.ok {
                editingApiProvider = nil
                expandedProvider = nil
            }
        }
    }

    private func triggerCheckUpdate(_ provider: String) {
        guard !checkingUpdateProviders.contains(provider) else { return }
        checkingUpdateProviders.insert(provider)
        Task { @MainActor in
            let res = await store.checkProviderUpdate(provider: provider)
            checkingUpdateProviders.remove(provider)
            if !res.ok {
                store.showToast(res.error ?? L("版本检测失败", "Version check failed"))
            } else if res.updateStatus == "available" && !res.latestVersion.isEmpty {
                store.showToast(L("发现新版本 v\(res.latestVersion)", "Update available: v\(res.latestVersion)"))
            } else if res.updateStatus == "latest" {
                store.showToast(L("\(provider) 已是最新版本", "\(provider) is up to date"))
            }
        }
    }

    private func triggerUpdateCLI(_ provider: String) {
        guard !updatingProviders.contains(provider) else { return }
        updatingProviders.insert(provider)
        pendingConfirmUpdateProvider = nil
        store.showToast(L("正在更新 \(provider) CLI…", "Updating \(provider) CLI…"))
        Task { @MainActor in
            let res = await store.updateProviderCLI(provider: provider)
            updatingProviders.remove(provider)
            if res.ok {
                let verLabel = res.currentVersion.isEmpty ? "" : " (v\(res.currentVersion))"
                store.showToast(L("\(provider) 更新完成\(verLabel)", "\(provider) updated\(verLabel)"))
            } else {
                store.showToast(res.error ?? L("更新失败", "Update failed"))
            }
        }
    }

    private func triggerAuthAction(_ provider: String, action: String) {
        guard authBusyProvider == nil else { return }
        authBusyProvider = provider
        Task { @MainActor in
            let res = await store.runProviderAuthAction(provider: provider, action: action)
            authBusyProvider = nil
            if res.ok {
                if !res.authUrl.isEmpty {
                    guard MiloSafeExternalURL.validatedWebURL(res.authUrl) != nil else {
                        store.showToast(L("已拦截不安全的登录链接", "Blocked unsafe login link"))
                        return
                    }
                    if let onShowAuthLinkConfirm {
                        onShowAuthLinkConfirm(provider, res.authUrl)
                    } else {
                        MiloSafeExternalURL.open(res.authUrl)
                    }
                } else {
                    let msg = res.message.isEmpty ? L("已在宿主机发起 \(provider) 账户操作", "Started \(provider) auth flow on host") : res.message
                    store.showToast(msg)
                }
            } else {
                store.showToast(res.error ?? L("账户操作失败", "Auth action failed"))
            }
        }
    }

    private func loadOpenCodeConfig() {
        openCodeConfigLoading = true
        Task { @MainActor in
            let cfg = await store.fetchOpenCodeConfig()
            openCodeConfigLoading = false
            if let cfg {
                openCodeModelDraft = cfg.model
                openCodeSmallModelDraft = cfg.smallModel
                var list = cfg.availableModels
                if !cfg.model.isEmpty && !list.contains(cfg.model) { list.insert(cfg.model, at: 0) }
                if !cfg.smallModel.isEmpty && !list.contains(cfg.smallModel) { list.append(cfg.smallModel) }
                openCodeAvailableModels = list
            } else {
                let catalogModels = store.modelCatalog.filter { $0.provider == "OpenCode" }.map {
                    let s = ($0.slug ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                    return s.isEmpty ? $0.name : s
                }
                openCodeAvailableModels = catalogModels
                if openCodeModelDraft.isEmpty { openCodeModelDraft = catalogModels.first ?? "" }
            }
        }
    }

    private func saveOpenCodeConfig() {
        openCodeConfigSaving = true
        Task { @MainActor in
            let res = await store.saveOpenCodeConfig(model: openCodeModelDraft, smallModel: openCodeSmallModelDraft)
            openCodeConfigSaving = false
            store.showToast(res.ok ? L("已更新 OpenCode 模型配置", "Updated OpenCode model config") : (res.error ?? L("保存失败", "Failed to save")))
            if res.ok {
                withAnimation(reduceMotion ? nil : MiloMotion.quick) {
                    openCodeConfigExpanded = false
                }
            }
        }
    }
}
