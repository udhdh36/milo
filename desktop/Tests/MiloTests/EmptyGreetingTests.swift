import Foundation
@testable import MiloCore
import XCTest

final class EmptyGreetingTests: XCTestCase {

    override func tearDown() {
        MiloL10n.setCurrent(.zhCN)
        super.tearDown()
    }

    func testMapsAll24HoursToExactTimeSlots() {
        for h in 0...4 { XCTAssertEqual(GreetingTimeSlot.fromHour(h), .lateNight) }
        for h in 5...8 { XCTAssertEqual(GreetingTimeSlot.fromHour(h), .dawn) }
        for h in 9...11 { XCTAssertEqual(GreetingTimeSlot.fromHour(h), .morning) }
        for h in 12...16 { XCTAssertEqual(GreetingTimeSlot.fromHour(h), .afternoon) }
        for h in 17...19 { XCTAssertEqual(GreetingTimeSlot.fromHour(h), .evening) }
        for h in 20...23 { XCTAssertEqual(GreetingTimeSlot.fromHour(h), .night) }
        XCTAssertEqual(GreetingTimeSlot.fromHour(29), .dawn)
        XCTAssertEqual(GreetingTimeSlot.fromHour(-1), .night)
    }

    func testCatalogQuotesAndBilingualRuleMatchSpecification() {
        XCTAssertEqual(
            MiloEmptyGreetingCatalog.quotes(for: .dawn, isEnglish: false),
            ["竹露滴清响", "且将新火试新茶", "虚室生白", "一念既起，万象森罗", "Stay hungry, stay foolish"]
        )
        XCTAssertEqual(
            MiloEmptyGreetingCatalog.quotes(for: .morning, isEnglish: false),
            ["云在青天水在瓶", "清风徐来，水波不兴", "既见君子，云胡不喜", "用心若镜，应而不藏", "直指人心", "无为而无不为"]
        )
        XCTAssertEqual(
            MiloEmptyGreetingCatalog.quotes(for: .afternoon, isEnglish: false),
            ["万物静观皆自得", "行到水穷处，坐看云起时", "松花酿酒，春水煎茶", "乘物以游心", "应无所住，而生其心"]
        )
        XCTAssertEqual(
            MiloEmptyGreetingCatalog.quotes(for: .evening, isEnglish: false),
            ["山气日夕佳", "暮从碧山下，山月随人归", "山高月小，水落石出", "明心见性", "大音希声，大象无形"]
        )
        XCTAssertEqual(
            MiloEmptyGreetingCatalog.quotes(for: .night, isEnglish: false),
            ["明月松间照", "晚来天欲雪，能饮一杯无", "如是我闻", "月穿潭底水无痕"]
        )
        XCTAssertEqual(
            MiloEmptyGreetingCatalog.quotes(for: .lateNight, isEnglish: false),
            ["万籁此都寂", "人闲桂花落，夜静春山空", "满船清梦压星河", "致虚极，守静笃"]
        )

        XCTAssertEqual(
            MiloEmptyGreetingCatalog.quotes(for: .dawn, isEnglish: true),
            ["What’s past is prologue", "Stay hungry, stay foolish"]
        )
        XCTAssertEqual(
            MiloEmptyGreetingCatalog.quotes(for: .morning, isEnglish: true),
            ["I dwell in Possibility", "Make it new", "I contain multitudes"]
        )
        XCTAssertEqual(
            MiloEmptyGreetingCatalog.quotes(for: .afternoon, isEnglish: true),
            ["To see a World in a Grain of Sand", "At the still point of the turning world"]
        )
        XCTAssertEqual(
            MiloEmptyGreetingCatalog.quotes(for: .evening, isEnglish: true),
            ["For peace comes dropping slow"]
        )
        XCTAssertEqual(
            MiloEmptyGreetingCatalog.quotes(for: .night, isEnglish: true),
            ["The silence that is in the starry sky", "The woods are lovely, dark and deep"]
        )
        XCTAssertEqual(
            MiloEmptyGreetingCatalog.quotes(for: .lateNight, isEnglish: true),
            ["And miles to go before I sleep", "We are such stuff as dreams are made on"]
        )

        let zhBilingual = MiloEmptyGreetingCatalog.pick(hour: 7, isEnglish: false) { _ in 4 }
        XCTAssertEqual(zhBilingual.text, "Stay hungry, stay foolish")
        XCTAssertEqual(zhBilingual.eyebrow, "清晨")
        XCTAssertFalse(zhBilingual.isEnglishUI)
        XCTAssertTrue(zhBilingual.isLatinText)
    }

    func testRandomExclusionAndSingletonFallback() {
        let first = MiloEmptyGreetingCatalog.pick(hour: 6, isEnglish: true) { _ in 0 }
        XCTAssertEqual(first.text, "What’s past is prologue")
        let second = MiloEmptyGreetingCatalog.pick(hour: 6, isEnglish: true, excluding: first.text) { _ in 0 }
        XCTAssertNotEqual(first.text, second.text)
        XCTAssertEqual(second.text, "Stay hungry, stay foolish")

        let eve = MiloEmptyGreetingCatalog.pick(
            hour: 18,
            isEnglish: true,
            excluding: "For peace comes dropping slow"
        ) { _ in 0 }
        XCTAssertEqual(eve.text, "For peace comes dropping slow")
        XCTAssertEqual(eve.eyebrow, "Evening")
    }

    @MainActor
    func testAppStoreRefreshTriggersAndLanguageSwitching() {
        let store = AppStore(inMemory: true)
        defer { store.setAppLanguage(.ZH_CN) }

        let before = store.emptyGreetingRefreshSeq
        _ = store.openOrReuseBlankStandaloneSession()
        XCTAssertGreaterThan(store.emptyGreetingRefreshSeq, before)

        let afterNew = store.emptyGreetingRefreshSeq
        store.selectDockItem(SeedData.corePanelId)
        store.selectDockItem(SeedData.coreChatId)
        XCTAssertGreaterThan(store.emptyGreetingRefreshSeq, afterNew)

        store.setAppLanguage(.EN)
        let enGreeting = MiloEmptyGreetingCatalog.pickForNow(isEnglish: store.effectiveLanguage.isEnglish)
        XCTAssertTrue(enGreeting.isEnglishUI)
        XCTAssertTrue(enGreeting.isLatinText)

        store.setAppLanguage(.ZH_CN)
        let zhGreeting = MiloEmptyGreetingCatalog.pickForNow(isEnglish: store.effectiveLanguage.isEnglish)
        XCTAssertFalse(zhGreeting.isEnglishUI)
    }
}
