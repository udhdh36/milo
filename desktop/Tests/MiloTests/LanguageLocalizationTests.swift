import Foundation
@testable import MiloCore
import XCTest

final class LanguageLocalizationTests: XCTestCase {

    override func tearDown() {
        MiloL10n.setCurrent(.zhCN)
        super.tearDown()
    }

    func testAppLanguageSystemDetectionAndResolution() {
        XCTAssertEqual(AppLanguage.detectSystemLanguage(preferredLanguages: ["en-US", "zh-Hans"]), .en)
        XCTAssertEqual(AppLanguage.detectSystemLanguage(preferredLanguages: ["zh-Hans-CN", "en-US"]), .zhCN)
        XCTAssertEqual(AppLanguage.detectSystemLanguage(preferredLanguages: ["fr-FR"]), .en)
        XCTAssertEqual(AppLanguage.detectSystemLanguage(preferredLanguages: []), .zhCN)

        XCTAssertEqual(AppLanguage.ZH_CN.resolve(system: .en), .zhCN)
        XCTAssertEqual(AppLanguage.EN.resolve(system: .zhCN), .en)
        XCTAssertEqual(AppLanguage.SYSTEM.resolve(system: .en), .en)
        XCTAssertEqual(AppLanguage.SYSTEM.resolve(system: .zhCN), .zhCN)
    }

    @MainActor
    func testAppStoreLanguageSwitchingAndDynamicLabels() {
        let store = AppStore(inMemory: true)
        defer { store.setAppLanguage(.ZH_CN) }

        XCTAssertEqual(store.state.appLanguage, .ZH_CN)
        XCTAssertEqual(store.effectiveLanguage, .zhCN)
        XCTAssertEqual(ThemeColorPreset.OBSIDIAN.label, "曜石黑")
        XCTAssertEqual(MidTurnSendMode.QUEUE.label, "加入队列")
        XCTAssertEqual(SeedData.permissionShortLabel(.AUTO_EDIT), "自动编辑")

        store.setAppLanguage(.EN)
        XCTAssertEqual(store.state.appLanguage, .EN)
        XCTAssertEqual(store.effectiveLanguage, .en)
        XCTAssertTrue(MiloL10n.isEnglish)
        XCTAssertEqual(ThemeColorPreset.OBSIDIAN.label, "Obsidian")
        XCTAssertEqual(MidTurnSendMode.QUEUE.label, "Queue")
        XCTAssertEqual(SeedData.permissionShortLabel(.AUTO_EDIT), "Auto Edit")
        XCTAssertEqual(SeedData.effortLabel(for: .HIGH, provider: "Claude"), "High")
        XCTAssertEqual(MiloL10n.localize("会话"), "Chat")
        XCTAssertEqual(MiloL10n.localize("3 小时 15 分后重置"), "Resets in 3h 15m")
        XCTAssertEqual(MiloL10n.localize("12 分钟后重置"), "Resets in 12m")
        XCTAssertEqual(MiloL10n.localize("已拦截：rm -rf"), "Blocked: rm -rf")

        // Host transport, quota windows, usage notes, panel cards, daemon plugins & bot presence
        XCTAssertEqual(MiloL10n.localize("1ms · USB 直连"), "1ms · USB Direct")
        XCTAssertEqual(MiloL10n.localize("连接中 · SSH 隧道"), "Connecting · SSH Tunnel")
        XCTAssertEqual(MiloL10n.localize("秒切就绪 · 1ms"), "Instant Switch · 1ms")
        XCTAssertEqual(MiloL10n.localize("5 小时余量"), "5h Remaining")
        XCTAssertEqual(MiloL10n.localize("周余量"), "Weekly Remaining")
        XCTAssertEqual(MiloL10n.localize("Gemini 5 小时"), "Gemini 5h")
        XCTAssertEqual(MiloL10n.localize("Gemini 周余量"), "Gemini Weekly")
        XCTAssertEqual(MiloL10n.localize("Claude/GPT 周余量"), "Claude/GPT Weekly")
        XCTAssertEqual(MiloL10n.localize("OpenCode 免费"), "OpenCode Free")
        XCTAssertEqual(
            MiloL10n.localize("OpenCode 免费按需 · 输入 225.2K / 输出 1.7K"),
            "OpenCode Free · In 225.2K / Out 1.7K"
        )
        XCTAssertEqual(MiloL10n.localize("API Key 按需"), "API Key On-Demand")
        XCTAssertEqual(MiloL10n.localize("账户余额 $42.80"), "Balance $42.80")
        XCTAssertEqual(MiloL10n.localize("Ollama (3 个本地模型)"), "Ollama (3 local models)")
        XCTAssertEqual(
            MiloL10n.localize("5h 余 99% (3 小时 3 分后重置) · 周余 98%"),
            "5h 99% (Resets in 3h 3m) · Weekly 98%"
        )
        XCTAssertEqual(MiloL10n.localize("长按拖入底栏 · 即时创作"), "Long-press to pin · Instant studio")
        XCTAssertEqual(MiloL10n.localize("GitHub 连接器"), "GitHub Connector")
        XCTAssertEqual(
            MiloL10n.localize("关联仓库 PR、Issues 与 CI 状态"),
            "Link repo PRs, issues, and CI status"
        )
        XCTAssertEqual(
            MiloL10n.localize("挂载本地或远程 Model Context Protocol 工具"),
            "Mount local or remote MCP tools"
        )
        XCTAssertEqual(MiloL10n.localize("MacBook Pro · 就绪"), "MacBook Pro · Ready")
        XCTAssertEqual(MiloL10n.localize("3 位队友正在思考…"), "3 bots thinking…")
        XCTAssertEqual(MiloL10n.localize("Architect、Chief of Staff 正在思考…"), "Architect, Chief of Staff thinking…")
        XCTAssertEqual(MiloL10n.localize("Architect 正在输入…"), "Architect is typing…")
        XCTAssertEqual(MiloL10n.localize("Architect 正在思考…"), "Architect is thinking…")

        // Follow system switches with detected system language
        store.setAppLanguage(.SYSTEM)
        store.syncSystemLanguage(.en)
        XCTAssertEqual(store.effectiveLanguage, .en)
        store.syncSystemLanguage(.zhCN)
        XCTAssertEqual(store.effectiveLanguage, .zhCN)
        XCTAssertEqual(ThemeColorPreset.OBSIDIAN.label, "曜石黑")
    }

    @MainActor
    func testAppLanguagePersistenceRoundTripAndBackwardsCompatibility() throws {
        let tmpDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("milo_lang_persist_\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tmpDir, withIntermediateDirectories: true)
        defer {
            try? FileManager.default.removeItem(at: tmpDir)
            MiloL10n.setCurrent(.zhCN)
        }

        let stateURL = tmpDir.appendingPathComponent("state_v1.json")
        var st = AppStore(inMemory: true).state
        st.appLanguage = .EN
        try JSONEncoder().encode(st).write(to: stateURL, options: .atomic)

        let restored = AppStore(inMemory: false, storageURLOverride: stateURL, liveDaemonURL: nil)
        XCTAssertEqual(restored.state.appLanguage, .EN)
        XCTAssertEqual(restored.effectiveLanguage, .en)

        // Legacy state JSON without appLanguageStorage defaults cleanly to ZH_CN
        let rawObj = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: stateURL)) as? [String: Any])
        var legacyObj = rawObj
        legacyObj.removeValue(forKey: "appLanguageStorage")
        let legacyData = try JSONSerialization.data(withJSONObject: legacyObj)
        let decodedLegacy = try JSONDecoder().decode(AppState.self, from: legacyData)
        XCTAssertEqual(decodedLegacy.appLanguage, .ZH_CN)
    }
}
