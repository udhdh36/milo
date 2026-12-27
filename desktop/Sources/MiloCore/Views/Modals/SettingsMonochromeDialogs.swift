import AppKit
import SwiftUI

/// Android-parity monochrome Level-3 / Level-4 modal dialogs for macOS Settings
/// (mirroring `app/src/main/java/com/nexusai/app/ui/components/MonochromeDialog.kt`).

struct SettingsMonochromeDialogBackdrop<Content: View>: View {
    @Environment(\.miloPalette) private var palette
    let maxWidth: CGFloat
    let onDismiss: () -> Void
    @ViewBuilder let content: () -> Content

    init(maxWidth: CGFloat = 420, onDismiss: @escaping () -> Void, @ViewBuilder content: @escaping () -> Content) {
        self.maxWidth = maxWidth
        self.onDismiss = onDismiss
        self.content = content
    }

    var body: some View {
        ZStack {
            Color.black.opacity(palette.isDark ? 0.52 : 0.28)
                .contentShape(Rectangle())
                .onTapGesture {
                    onDismiss()
                }

            VStack(alignment: .leading, spacing: 14) {
                content()
            }
            .padding(20)
            .frame(maxWidth: maxWidth, alignment: .leading)
            .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: MiloRadius.xl, style: .circular))
            .overlay(
                RoundedRectangle(cornerRadius: MiloRadius.xl, style: .circular)
                    .strokeBorder(palette.borderStrong, lineWidth: 1)
            )
            .miloShadow(.floating, isDark: palette.isDark)
            .padding(24)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

struct SettingsMonochromeConfirmDialog: View {
    @Environment(\.miloPalette) private var palette
    let title: String
    let message: String
    let confirmLabel: String
    let isDestructive: Bool
    let cancelLabel: String
    let onConfirm: () -> Void
    let onCancel: () -> Void

    init(
        title: String,
        message: String,
        confirmLabel: String,
        isDestructive: Bool = false,
        cancelLabel: String = L("取消", "Cancel"),
        onConfirm: @escaping () -> Void,
        onCancel: @escaping () -> Void
    ) {
        self.title = title
        self.message = message
        self.confirmLabel = confirmLabel
        self.isDestructive = isDestructive
        self.cancelLabel = cancelLabel
        self.onConfirm = onConfirm
        self.onCancel = onCancel
    }

    var body: some View {
        SettingsMonochromeDialogBackdrop(maxWidth: 400, onDismiss: onCancel) {
            Text(title)
                .font(.system(size: MiloTypography.lg, weight: .semibold))
                .foregroundStyle(palette.textPrimary)

            Text(message)
                .font(.system(size: MiloTypography.base))
                .foregroundStyle(palette.textSecondary)
                .fixedSize(horizontal: false, vertical: true)

            HStack(spacing: 10) {
                Button {
                    onCancel()
                } label: {
                    Text(cancelLabel)
                        .font(.system(size: MiloTypography.base, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                        .frame(maxWidth: .infinity)
                        .frame(height: 38)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                        .overlay(
                            RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular)
                                .stroke(palette.border, lineWidth: 1)
                        )
                }
                .buttonStyle(.miloPlain)

                Button {
                    onConfirm()
                } label: {
                    Text(confirmLabel)
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(isDestructive ? palette.onDanger : palette.onAccent)
                        .frame(maxWidth: .infinity)
                        .frame(height: 38)
                        .background(
                            isDestructive ? palette.danger : palette.accent,
                            in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular)
                        )
                }
                .buttonStyle(.miloPlain)
            }
            .padding(.top, 4)
        }
    }
}

struct SettingsMonochromeTextEditorDialog: View {
    @Environment(\.miloPalette) private var palette
    let title: String
    let fieldLabel: String
    let placeholder: String
    let presets: [String]
    let confirmLabel: String
    let onConfirm: (String) -> Void
    let onCancel: () -> Void

    @State private var draft: String

    init(
        title: String,
        fieldLabel: String,
        initialValue: String,
        placeholder: String,
        presets: [String] = [],
        confirmLabel: String = L("保存", "Save"),
        onConfirm: @escaping (String) -> Void,
        onCancel: @escaping () -> Void
    ) {
        self.title = title
        self.fieldLabel = fieldLabel
        self.placeholder = placeholder
        self.presets = presets
        self.confirmLabel = confirmLabel
        self.onConfirm = onConfirm
        self.onCancel = onCancel
        _draft = State(initialValue: initialValue)
    }

    var body: some View {
        SettingsMonochromeDialogBackdrop(maxWidth: 440, onDismiss: onCancel) {
            Text(title)
                .font(.system(size: MiloTypography.lg, weight: .semibold))
                .foregroundStyle(palette.textPrimary)

            VStack(alignment: .leading, spacing: 6) {
                Text(fieldLabel)
                    .font(.system(size: MiloTypography.xs, weight: .medium))
                    .foregroundStyle(palette.textMuted)
                TextField(placeholder, text: $draft)
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.sm, design: .monospaced))
                    .foregroundStyle(palette.textPrimary)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                    .overlay(
                        RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular)
                            .stroke(palette.borderStrong, lineWidth: 1)
                    )
                    .onSubmit {
                        onConfirm(draft.trimmingCharacters(in: .whitespacesAndNewlines))
                    }
            }

            if !presets.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(presets, id: \.self) { preset in
                            let active = draft.trimmingCharacters(in: .whitespacesAndNewlines) == preset
                            Button {
                                draft = preset
                            } label: {
                                Text(preset)
                                    .font(.system(size: MiloTypography.xs, weight: active ? .semibold : .medium, design: .monospaced))
                                    .foregroundStyle(active ? palette.onAccent : palette.textSecondary)
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 5)
                                    .background(
                                        active ? palette.accent : palette.bgElevated,
                                        in: Capsule(style: .circular)
                                    )
                                    .overlay(
                                        Capsule(style: .circular)
                                            .stroke(active ? Color.clear : palette.border, lineWidth: 1)
                                    )
                            }
                            .buttonStyle(.miloPlain)
                        }
                    }
                }
            }

            HStack(spacing: 10) {
                Button {
                    onCancel()
                } label: {
                    Text(L("取消", "Cancel"))
                        .font(.system(size: MiloTypography.base, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                        .frame(maxWidth: .infinity)
                        .frame(height: 38)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                        .overlay(
                            RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular)
                                .stroke(palette.border, lineWidth: 1)
                        )
                }
                .buttonStyle(.miloPlain)

                Button {
                    onConfirm(draft.trimmingCharacters(in: .whitespacesAndNewlines))
                } label: {
                    Text(confirmLabel)
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.onAccent)
                        .frame(maxWidth: .infinity)
                        .frame(height: 38)
                        .background(palette.accent, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                }
                .buttonStyle(.miloPlain)
            }
            .padding(.top, 4)
        }
    }
}

struct SettingsMonochromeProjectFormDialog: View {
    @Environment(\.miloPalette) private var palette
    let title: String
    let confirmLabel: String
    let defaultRootHint: String?
    let onConfirm: (_ name: String, _ description: String) -> Void
    let onCancel: () -> Void

    @State private var nameDraft: String
    @State private var descDraft: String

    init(
        title: String,
        initialName: String = "",
        initialDescription: String = "",
        defaultRootHint: String? = nil,
        confirmLabel: String,
        onConfirm: @escaping (_ name: String, _ description: String) -> Void,
        onCancel: @escaping () -> Void
    ) {
        self.title = title
        self.confirmLabel = confirmLabel
        self.defaultRootHint = defaultRootHint
        self.onConfirm = onConfirm
        self.onCancel = onCancel
        _nameDraft = State(initialValue: initialName)
        _descDraft = State(initialValue: initialDescription)
    }

    private var canSubmit: Bool {
        !nameDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    var body: some View {
        SettingsMonochromeDialogBackdrop(maxWidth: 430, onDismiss: onCancel) {
            Text(title)
                .font(.system(size: MiloTypography.lg, weight: .semibold))
                .foregroundStyle(palette.textPrimary)

            VStack(alignment: .leading, spacing: 6) {
                Text(L("项目名称", "Project Name"))
                    .font(.system(size: MiloTypography.xs, weight: .medium))
                    .foregroundStyle(palette.textMuted)
                TextField(L("例如：Milo-Core 或 BillingAPI", "e.g. Milo-Core or BillingAPI"), text: $nameDraft)
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.base))
                    .foregroundStyle(palette.textPrimary)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                    .overlay(
                        RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular)
                            .stroke(palette.borderStrong, lineWidth: 1)
                    )
            }

            VStack(alignment: .leading, spacing: 6) {
                Text(L("项目说明（可选）", "Description (Optional)"))
                    .font(.system(size: MiloTypography.xs, weight: .medium))
                    .foregroundStyle(palette.textMuted)
                TextField(L("一句话描述仓库用途", "Short repository summary"), text: $descDraft)
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.base))
                    .foregroundStyle(palette.textPrimary)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                    .overlay(
                        RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular)
                            .stroke(palette.border, lineWidth: 1)
                    )
            }

            if let hint = defaultRootHint, !hint.isEmpty {
                let previewSlug = nameDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                    ? L("<项目名>", "<name>")
                    : nameDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                Text(L("将创建于 \(hint)/\(previewSlug)", "Creates at \(hint)/\(previewSlug)"))
                    .font(.system(size: MiloTypography.xs, design: .monospaced))
                    .foregroundStyle(palette.textMuted)
                    .lineLimit(1)
            }

            HStack(spacing: 10) {
                Button {
                    onCancel()
                } label: {
                    Text(L("取消", "Cancel"))
                        .font(.system(size: MiloTypography.base, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                        .frame(maxWidth: .infinity)
                        .frame(height: 38)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                        .overlay(
                            RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular)
                                .stroke(palette.border, lineWidth: 1)
                        )
                }
                .buttonStyle(.miloPlain)

                Button {
                    let trimmed = nameDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                    guard !trimmed.isEmpty else { return }
                    onConfirm(trimmed, descDraft.trimmingCharacters(in: .whitespacesAndNewlines))
                } label: {
                    Text(confirmLabel)
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.onAccent)
                        .frame(maxWidth: .infinity)
                        .frame(height: 38)
                        .background(
                            palette.accent.opacity(canSubmit ? 1.0 : 0.38),
                            in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular)
                        )
                }
                .buttonStyle(.miloPlain)
                .disabled(!canSubmit)
            }
            .padding(.top, 4)
        }
    }
}

struct SettingsMonochromeCustomColorDialog: View {
    @Environment(\.miloPalette) private var palette
    let initialHex: String
    let onApply: (String) -> Void
    let onCancel: () -> Void

    @State private var hue: Double = 0.61
    @State private var saturation: Double = 0.84
    @State private var brightness: Double = 0.92
    @State private var hexDraft: String = "#2563EB"
    @State private var suppressHexSync: Bool = false

    init(initialHex: String, onApply: @escaping (String) -> Void, onCancel: @escaping () -> Void) {
        self.initialHex = initialHex
        self.onApply = onApply
        self.onCancel = onCancel
        let hsv = Self.hexToHSV(initialHex)
        _hue = State(initialValue: hsv.h)
        _saturation = State(initialValue: hsv.s)
        _brightness = State(initialValue: hsv.v)
        _hexDraft = State(initialValue: MiloColorMath.normalizeHex(initialHex) ?? "#2563EB")
    }

    private var currentHex: String {
        Self.hsvToHex(h: hue, s: saturation, v: brightness)
    }

    private static func hexToHSV(_ hex: String) -> (h: Double, s: Double, v: Double) {
        guard let rgb = MiloColorMath.parseHexRGB(hex) else { return (0.61, 0.84, 0.92) }
        let r = Double(rgb.r) / 255.0
        let g = Double(rgb.g) / 255.0
        let b = Double(rgb.b) / 255.0
        let maxC = max(r, g, b)
        let minC = min(r, g, b)
        let delta = maxC - minC
        var h: Double = 0
        if delta > 0.0001 {
            if maxC == r {
                h = ((g - b) / delta).truncatingRemainder(dividingBy: 6.0)
            } else if maxC == g {
                h = ((b - r) / delta) + 2.0
            } else {
                h = ((r - g) / delta) + 4.0
            }
            h /= 6.0
            if h < 0 { h += 1.0 }
        }
        let s = maxC > 0.0001 ? delta / maxC : 0
        return (h, s, maxC)
    }

    private static func hsvToHex(h: Double, s: Double, v: Double) -> String {
        let hh = min(max(h, 0), 1) * 6.0
        let c = min(max(v, 0), 1) * min(max(s, 0), 1)
        let x = c * (1.0 - abs(hh.truncatingRemainder(dividingBy: 2.0) - 1.0))
        let m = min(max(v, 0), 1) - c
        let (r1, g1, b1): (Double, Double, Double) = {
            switch Int(hh) % 6 {
            case 0: return (c, x, 0)
            case 1: return (x, c, 0)
            case 2: return (0, c, x)
            case 3: return (0, x, c)
            case 4: return (x, 0, c)
            default: return (c, 0, x)
            }
        }()
        let r = min(255, max(0, Int(((r1 + m) * 255.0).rounded())))
        let g = min(255, max(0, Int(((g1 + m) * 255.0).rounded())))
        let b = min(255, max(0, Int(((b1 + m) * 255.0).rounded())))
        return String(format: "#%02X%02X%02X", r, g, b)
    }

    private func syncHexFromSliders() {
        suppressHexSync = true
        hexDraft = currentHex
        DispatchQueue.main.async { suppressHexSync = false }
    }

    var body: some View {
        let previewHex = currentHex
        let inkHex = MiloColorMath.contrastingInkHex(fillHex: previewHex)
        let needsOutline = MiloColorMath.bubbleNeedsContrastOutline(bubbleHex: previewHex, canvasHex: palette.bgChatHex)

        SettingsMonochromeDialogBackdrop(maxWidth: 440, onDismiss: onCancel) {
            HStack {
                Text(L("自定义主题颜色", "Custom Theme Accent"))
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
                Spacer()
                ColorPicker(
                    "",
                    selection: Binding(
                        get: { Color(hex: previewHex) },
                        set: { picked in
                            if let ns = NSColor(picked).usingColorSpace(.sRGB) {
                                let hex = String(
                                    format: "#%02X%02X%02X",
                                    Int((ns.redComponent * 255).rounded()),
                                    Int((ns.greenComponent * 255).rounded()),
                                    Int((ns.blueComponent * 255).rounded())
                                )
                                let hsv = Self.hexToHSV(hex)
                                hue = hsv.h
                                saturation = hsv.s
                                brightness = hsv.v
                                syncHexFromSliders()
                            }
                        }
                    ),
                    supportsOpacity: false
                )
                .labelsHidden()
            }

            // Live preview canvas
            HStack {
                Spacer()
                Text(L("我的发送气泡 · \(previewHex)", "My Bubble · \(previewHex)"))
                    .font(.system(size: MiloTypography.sm, weight: .medium))
                    .foregroundStyle(Color(hex: inkHex))
                    .padding(.horizontal, 14)
                    .padding(.vertical, 8)
                    .background(Color(hex: previewHex), in: RoundedRectangle(cornerRadius: 16, style: .circular))
                    .overlay(
                        RoundedRectangle(cornerRadius: 16, style: .circular)
                            .stroke(needsOutline ? palette.borderStrong : Color.clear, lineWidth: 1)
                    )
            }
            .padding(12)
            .background(palette.bgChat, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
            .overlay(
                RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular)
                    .stroke(palette.borderStrong, lineWidth: 1)
            )

            // HSV Sliders
            VStack(spacing: 10) {
                hsvSliderRow(
                    label: L("色相", "Hue"),
                    valueText: "\(Int((hue * 360).rounded()))°",
                    value: $hue,
                    gradientColors: (0...6).map { i in Color(hue: Double(i) / 6.0, saturation: 0.9, brightness: 0.95) }
                )
                hsvSliderRow(
                    label: L("饱和度", "Saturation"),
                    valueText: "\(Int((saturation * 100).rounded()))%",
                    value: $saturation,
                    gradientColors: [
                        Color(hue: hue, saturation: 0, brightness: brightness),
                        Color(hue: hue, saturation: 1, brightness: brightness)
                    ]
                )
                hsvSliderRow(
                    label: L("明度", "Brightness"),
                    valueText: "\(Int((brightness * 100).rounded()))%",
                    value: $brightness,
                    gradientColors: [
                        Color.black,
                        Color(hue: hue, saturation: saturation, brightness: 1)
                    ]
                )
            }

            // Hex input
            HStack(spacing: 10) {
                Circle()
                    .fill(Color(hex: previewHex))
                    .frame(width: 24, height: 24)
                    .overlay(Circle().stroke(palette.borderStrong, lineWidth: 1))
                Text("HEX")
                    .font(.system(size: MiloTypography.xs, weight: .semibold, design: .monospaced))
                    .foregroundStyle(palette.textMuted)
                TextField("#2563EB", text: $hexDraft)
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.sm, design: .monospaced))
                    .foregroundStyle(palette.textPrimary)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 7)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                    .overlay(RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular).stroke(palette.border, lineWidth: 1))
                    .onChange(of: hexDraft) { _, next in
                        guard !suppressHexSync else { return }
                        if let norm = MiloColorMath.normalizeHex(next) {
                            let hsv = Self.hexToHSV(norm)
                            hue = hsv.h
                            saturation = hsv.s
                            brightness = hsv.v
                        }
                    }
            }

            HStack(spacing: 10) {
                Button {
                    onCancel()
                } label: {
                    Text(L("取消", "Cancel"))
                        .font(.system(size: MiloTypography.base, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                        .frame(maxWidth: .infinity)
                        .frame(height: 38)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                        .overlay(RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular).stroke(palette.border, lineWidth: 1))
                }
                .buttonStyle(.miloPlain)

                Button {
                    let chosen = MiloColorMath.normalizeHex(hexDraft) ?? currentHex
                    onApply(chosen)
                } label: {
                    Text(L("应用颜色", "Apply Color"))
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.onAccent)
                        .frame(maxWidth: .infinity)
                        .frame(height: 38)
                        .background(palette.accent, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                }
                .buttonStyle(.miloPlain)
            }
            .padding(.top, 2)
        }
    }

    @ViewBuilder
    private func hsvSliderRow(
        label: String,
        valueText: String,
        value: Binding<Double>,
        gradientColors: [Color]
    ) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text(label)
                    .font(.system(size: MiloTypography.xs, weight: .medium))
                    .foregroundStyle(palette.textSecondary)
                Spacer()
                Text(valueText)
                    .font(.system(size: MiloTypography.xs, design: .monospaced).monospacedDigit())
                    .foregroundStyle(palette.textMuted)
            }
            ZStack(alignment: .leading) {
                Capsule(style: .circular)
                    .fill(LinearGradient(colors: gradientColors, startPoint: .leading, endPoint: .trailing))
                    .frame(height: 10)
                    .overlay(Capsule(style: .circular).stroke(palette.border, lineWidth: 0.8))
                Slider(
                    value: Binding(
                        get: { value.wrappedValue },
                        set: { next in
                            value.wrappedValue = next
                            syncHexFromSliders()
                        }
                    ),
                    in: 0...1
                )
            }
        }
    }
}

struct SettingsMonochromeProviderConfigDialog: View {
    @Environment(\.miloPalette) private var palette
    let provider: String
    let existingHasApiKey: Bool
    let isSaving: Bool
    let onSave: (_ apiKey: String?, _ baseUrl: String, _ customModels: [String], _ clearApiKey: Bool) -> Void
    let onCancel: () -> Void

    @State private var apiKeyDraft: String = ""
    @State private var baseUrlDraft: String
    @State private var customModelsDraft: String
    @State private var clearApiKey: Bool = false

    init(
        provider: String,
        existingHasApiKey: Bool,
        initialBaseUrl: String,
        initialCustomModels: String,
        isSaving: Bool = false,
        onSave: @escaping (_ apiKey: String?, _ baseUrl: String, _ customModels: [String], _ clearApiKey: Bool) -> Void,
        onCancel: @escaping () -> Void
    ) {
        self.provider = provider
        self.existingHasApiKey = existingHasApiKey
        self.isSaving = isSaving
        self.onSave = onSave
        self.onCancel = onCancel
        _baseUrlDraft = State(initialValue: initialBaseUrl)
        _customModelsDraft = State(initialValue: initialCustomModels)
    }

    private var isOllama: Bool { provider == "Ollama" }
    private var showCustomModels: Bool { provider == "Custom" || provider == "Ollama" }

    var body: some View {
        SettingsMonochromeDialogBackdrop(maxWidth: 450, onDismiss: onCancel) {
            Text(L("配置 \(provider)", "Configure \(provider)"))
                .font(.system(size: MiloTypography.lg, weight: .semibold))
                .foregroundStyle(palette.textPrimary)

            if !isOllama {
                VStack(alignment: .leading, spacing: 6) {
                    Text("API Key")
                        .font(.system(size: MiloTypography.xs, weight: .medium))
                        .foregroundStyle(palette.textMuted)
                    SecureField(
                        existingHasApiKey
                            ? L("已保存 API Key（留空保持不变）", "API Key saved (leave blank to keep)")
                            : L("输入 API Key", "Enter API Key"),
                        text: $apiKeyDraft
                    )
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.sm, design: .monospaced))
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                    .overlay(RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular).stroke(palette.borderStrong, lineWidth: 1))
                }

                if existingHasApiKey {
                    HStack {
                        Text(L("清除已保存的 API Key", "Clear saved API Key"))
                            .font(.system(size: MiloTypography.sm))
                            .foregroundStyle(palette.danger)
                        Spacer()
                        MiloSwitch(isOn: clearApiKey) {
                            clearApiKey.toggle()
                            if clearApiKey { apiKeyDraft = "" }
                        }
                    }
                    .padding(.vertical, 2)
                }
            }

            VStack(alignment: .leading, spacing: 6) {
                Text(isOllama ? L("Ollama 服务地址", "Ollama Endpoint") : L("Base URL（可选）", "Base URL (Optional)"))
                    .font(.system(size: MiloTypography.xs, weight: .medium))
                    .foregroundStyle(palette.textMuted)
                TextField(
                    isOllama
                        ? "http://127.0.0.1:11434"
                        : (provider == "Custom" ? "https://api.openai.com/v1" : L("自定义代理地址，留空使用官方", "Custom proxy URL, blank for official")),
                    text: $baseUrlDraft
                )
                .textFieldStyle(.plain)
                .font(.system(size: MiloTypography.sm, design: .monospaced))
                .padding(.horizontal, 12)
                .padding(.vertical, 10)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                .overlay(RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular).stroke(palette.border, lineWidth: 1))
            }

            if showCustomModels {
                VStack(alignment: .leading, spacing: 6) {
                    Text(L("自定义模型（逗号分隔，可选）", "Custom Models (comma-separated, optional)"))
                        .font(.system(size: MiloTypography.xs, weight: .medium))
                        .foregroundStyle(palette.textMuted)
                    TextField(
                        isOllama ? "qwen2.5-coder:32b, deepseek-r1:14b" : "gpt-4.1, deepseek-reasoner",
                        text: $customModelsDraft
                    )
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.sm, design: .monospaced))
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                    .overlay(RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular).stroke(palette.border, lineWidth: 1))
                }
            }

            HStack(spacing: 10) {
                Button {
                    onCancel()
                } label: {
                    Text(L("取消", "Cancel"))
                        .font(.system(size: MiloTypography.base, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                        .frame(maxWidth: .infinity)
                        .frame(height: 38)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                        .overlay(RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular).stroke(palette.border, lineWidth: 1))
                }
                .buttonStyle(.miloPlain)

                Button {
                    let keyTrim = apiKeyDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                    let baseTrim = baseUrlDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                    let models = customModelsDraft
                        .split(separator: ",")
                        .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                        .filter { !$0.isEmpty }
                    onSave(keyTrim.isEmpty ? nil : keyTrim, baseTrim, models, clearApiKey)
                } label: {
                    Text(isSaving ? L("保存中…", "Saving…") : L("保存", "Save"))
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.onAccent)
                        .frame(maxWidth: .infinity)
                        .frame(height: 38)
                        .background(palette.accent, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                }
                .buttonStyle(.miloPlain)
                .disabled(isSaving)
            }
            .padding(.top, 4)
        }
    }
}

struct SettingsMonochromeOpenCodeDialog: View {
    @Environment(\.miloPalette) private var palette
    let loading: Bool
    let saving: Bool
    let configPath: String
    let availableModels: [String]
    @Binding var modelDraft: String
    @Binding var smallModelDraft: String
    let onToast: (String) -> Void
    let onSave: () -> Void
    let onCancel: () -> Void

    var body: some View {
        SettingsMonochromeDialogBackdrop(maxWidth: 460, onDismiss: onCancel) {
            Text(L("OpenCode 模型配置", "OpenCode Model Config"))
                .font(.system(size: MiloTypography.lg, weight: .semibold))
                .foregroundStyle(palette.textPrimary)

            Text(
                loading
                    ? L("正在读取宿主机 OpenCode 配置…", "Loading OpenCode config from host…")
                    : (!configPath.isEmpty
                        ? L("配置文件已同步，点击下方模型可快速填入", "Config synced. Click a model below to populate.")
                        : (!availableModels.isEmpty
                            ? L("点击下方模型快速填入主模型或轻量模型", "Click a model below to set primary or small model.")
                            : L("暂无法读取宿主机配置，可手动填入模型 ID", "Could not read host config; enter model IDs manually.")))
            )
            .font(.system(size: MiloTypography.xs))
            .foregroundStyle(palette.textMuted)

            VStack(alignment: .leading, spacing: 6) {
                Text(L("主模型 (model)", "Primary Model (model)"))
                    .font(.system(size: MiloTypography.xs, weight: .medium))
                    .foregroundStyle(palette.textSecondary)
                TextField("opencode/mimo-v2.5-free", text: $modelDraft)
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.sm, design: .monospaced))
                    .padding(.horizontal, 12)
                    .padding(.vertical, 9)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                    .overlay(RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular).stroke(palette.borderStrong, lineWidth: 1))
            }

            VStack(alignment: .leading, spacing: 6) {
                Text(L("轻量模型 (small_model)", "Small Model (small_model)"))
                    .font(.system(size: MiloTypography.xs, weight: .medium))
                    .foregroundStyle(palette.textSecondary)
                TextField(L("可选，留空跟随默认", "Optional, blank uses default"), text: $smallModelDraft)
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.sm, design: .monospaced))
                    .padding(.horizontal, 12)
                    .padding(.vertical, 9)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                    .overlay(RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular).stroke(palette.border, lineWidth: 1))
            }

            if !availableModels.isEmpty {
                VStack(alignment: .leading, spacing: 6) {
                    Text(L("可用模型（点击设为主模型，右侧按钮设为轻量模型）", "Available models (click: primary, button: small model)"))
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textMuted)

                    ScrollView {
                        VStack(spacing: 5) {
                            ForEach(Array(availableModels.prefix(12)), id: \.self) { slug in
                                HStack(spacing: 8) {
                                    Button {
                                        modelDraft = slug
                                        onToast(L("已选为主模型：\(slug)", "Primary: \(slug)"))
                                    } label: {
                                        HStack {
                                            Text(slug)
                                                .font(.system(size: MiloTypography.xs, weight: .medium, design: .monospaced))
                                                .foregroundStyle(palette.textPrimary)
                                                .lineLimit(1)
                                                .truncationMode(.middle)
                                            Spacer()
                                            if modelDraft == slug {
                                                MiloIconView(.CHECK, size: 13)
                                                    .foregroundStyle(palette.accent)
                                            }
                                        }
                                        .contentShape(Rectangle())
                                    }
                                    .buttonStyle(.miloPlain)

                                    Button {
                                        smallModelDraft = slug
                                        onToast(L("已选为轻量模型：\(slug)", "Small model: \(slug)"))
                                    } label: {
                                        Text(smallModelDraft == slug ? L("轻量 ✓", "Small ✓") : L("设轻量", "Small"))
                                            .font(.system(size: MiloTypography.xs, weight: .medium))
                                            .foregroundStyle(smallModelDraft == slug ? palette.onAccent : palette.textSecondary)
                                            .padding(.horizontal, 8)
                                            .padding(.vertical, 3)
                                            .background(
                                                smallModelDraft == slug ? palette.accent : palette.bgSurface,
                                                in: Capsule(style: .circular)
                                            )
                                            .overlay(
                                                Capsule(style: .circular)
                                                    .stroke(smallModelDraft == slug ? Color.clear : palette.border, lineWidth: 1)
                                            )
                                    }
                                    .buttonStyle(.miloPlain)
                                }
                                .padding(.horizontal, 10)
                                .padding(.vertical, 7)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                                .overlay(RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular).stroke(palette.border, lineWidth: 0.8))
                                .contextMenu {
                                    Button(L("设为主模型", "Set as Primary")) {
                                        modelDraft = slug
                                        onToast(L("已选为主模型：\(slug)", "Primary: \(slug)"))
                                    }
                                    Button(L("设为轻量模型", "Set as Small Model")) {
                                        smallModelDraft = slug
                                        onToast(L("已选为轻量模型：\(slug)", "Small model: \(slug)"))
                                    }
                                }
                            }
                        }
                    }
                    .frame(height: min(176, max(48, CGFloat(min(availableModels.count, 4)) * 42)))
                }
            }

            HStack(spacing: 10) {
                Button {
                    onCancel()
                } label: {
                    Text(L("取消", "Cancel"))
                        .font(.system(size: MiloTypography.base, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                        .frame(maxWidth: .infinity)
                        .frame(height: 38)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                        .overlay(RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular).stroke(palette.border, lineWidth: 1))
                }
                .buttonStyle(.miloPlain)

                Button {
                    onSave()
                } label: {
                    Text(saving ? L("保存中…", "Saving…") : L("保存", "Save"))
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.onAccent)
                        .frame(maxWidth: .infinity)
                        .frame(height: 38)
                        .background(palette.accent, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                }
                .buttonStyle(.miloPlain)
                .disabled(saving)
            }
            .padding(.top, 4)
        }
    }
}
