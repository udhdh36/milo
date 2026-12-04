import Foundation

public enum GreetingTimeSlot: String, CaseIterable, Sendable, Equatable, Hashable {
    case dawn
    case morning
    case afternoon
    case evening
    case night
    case lateNight

    public var labelZh: String {
        switch self {
        case .dawn: return "清晨"
        case .morning: return "上午"
        case .afternoon: return "午后"
        case .evening: return "傍晚"
        case .night: return "夜晚"
        case .lateNight: return "深夜"
        }
    }

    public var labelEn: String {
        switch self {
        case .dawn: return "Dawn"
        case .morning: return "Morning"
        case .afternoon: return "Afternoon"
        case .evening: return "Evening"
        case .night: return "Night"
        case .lateNight: return "Late Night"
        }
    }

    public func displayLabel(isEnglish: Bool) -> String {
        isEnglish ? labelEn : labelZh
    }

    /// Maps local 24-hour clock `hour` (0...23) to its poetic time bucket:
    /// - 05:00–08:59 -> `.dawn` (清晨)
    /// - 09:00–11:59 -> `.morning` (上午)
    /// - 12:00–16:59 -> `.afternoon` (午后)
    /// - 17:00–19:59 -> `.evening` (傍晚)
    /// - 20:00–23:59 -> `.night` (夜晚)
    /// - 00:00–04:59 -> `.lateNight` (深夜)
    public static func fromHour(_ hour: Int) -> GreetingTimeSlot {
        let normalized = ((hour % 24) + 24) % 24
        switch normalized {
        case 5...8: return .dawn
        case 9...11: return .morning
        case 12...16: return .afternoon
        case 17...19: return .evening
        case 20...23: return .night
        default: return .lateNight
        }
    }
}

public struct EmptyChatGreeting: Sendable, Equatable, Hashable {
    public let slot: GreetingTimeSlot
    public let text: String
    public let isEnglishUI: Bool

    public init(slot: GreetingTimeSlot, text: String, isEnglishUI: Bool) {
        self.slot = slot
        self.text = text
        self.isEnglishUI = isEnglishUI
    }

    public var eyebrow: String {
        slot.displayLabel(isEnglish: isEnglishUI)
    }

    /// True when the quote text itself is English/Latin (including the bilingual
    /// "Stay hungry, stay foolish" shown in both Chinese and English interfaces).
    public var isLatinText: Bool {
        var hasAsciiLetter = false
        for scalar in text.unicodeScalars {
            if (0x4E00...0x9FFF).contains(scalar.value) || (0x3400...0x4DBF).contains(scalar.value) {
                return false
            }
            if (0x41...0x5A).contains(scalar.value) || (0x61...0x7A).contains(scalar.value) {
                hasAsciiLetter = true
            }
        }
        return hasAsciiLetter
    }
}

public enum MiloEmptyGreetingCatalog {
    public static let bilingualDawnQuote = "Stay hungry, stay foolish"

    private static let zhQuotesBySlot: [GreetingTimeSlot: [String]] = [
        .dawn: [
            "竹露滴清响",
            "且将新火试新茶",
            "虚室生白",
            "一念既起，万象森罗",
            bilingualDawnQuote
        ],
        .morning: [
            "云在青天水在瓶",
            "清风徐来，水波不兴",
            "既见君子，云胡不喜",
            "用心若镜，应而不藏",
            "直指人心",
            "无为而无不为"
        ],
        .afternoon: [
            "万物静观皆自得",
            "行到水穷处，坐看云起时",
            "松花酿酒，春水煎茶",
            "乘物以游心",
            "应无所住，而生其心"
        ],
        .evening: [
            "山气日夕佳",
            "暮从碧山下，山月随人归",
            "山高月小，水落石出",
            "明心见性",
            "大音希声，大象无形"
        ],
        .night: [
            "明月松间照",
            "晚来天欲雪，能饮一杯无",
            "如是我闻",
            "月穿潭底水无痕"
        ],
        .lateNight: [
            "万籁此都寂",
            "人闲桂花落，夜静春山空",
            "满船清梦压星河",
            "致虚极，守静笃"
        ]
    ]

    private static let enQuotesBySlot: [GreetingTimeSlot: [String]] = [
        .dawn: [
            "What’s past is prologue",
            bilingualDawnQuote
        ],
        .morning: [
            "I dwell in Possibility",
            "Make it new",
            "I contain multitudes"
        ],
        .afternoon: [
            "To see a World in a Grain of Sand",
            "At the still point of the turning world"
        ],
        .evening: [
            "For peace comes dropping slow"
        ],
        .night: [
            "The silence that is in the starry sky",
            "The woods are lovely, dark and deep"
        ],
        .lateNight: [
            "And miles to go before I sleep",
            "We are such stuff as dreams are made on"
        ]
    ]

    public static func quotes(for slot: GreetingTimeSlot, isEnglish: Bool) -> [String] {
        (isEnglish ? enQuotesBySlot[slot] : zhQuotesBySlot[slot]) ?? []
    }

    public static func pick(
        hour: Int,
        isEnglish: Bool,
        excluding previousText: String? = nil,
        randomIndex: (Int) -> Int = { Int.random(in: 0..<$0) }
    ) -> EmptyChatGreeting {
        let slot = GreetingTimeSlot.fromHour(hour)
        let pool = quotes(for: slot, isEnglish: isEnglish)
        let candidates: [String]
        if let previousText, pool.count > 1 {
            let filtered = pool.filter { $0 != previousText }
            candidates = filtered.isEmpty ? pool : filtered
        } else {
            candidates = pool
        }
        let idx = candidates.count <= 1 ? 0 : max(0, min(candidates.count - 1, randomIndex(candidates.count)))
        return EmptyChatGreeting(
            slot: slot,
            text: candidates[idx],
            isEnglishUI: isEnglish
        )
    }

    public static func pickForNow(
        isEnglish: Bool = MiloL10n.isEnglish,
        excluding previousText: String? = nil,
        date: Date = Date(),
        calendar: Calendar = .current,
        randomIndex: (Int) -> Int = { Int.random(in: 0..<$0) }
    ) -> EmptyChatGreeting {
        let hour = calendar.component(.hour, from: date)
        return pick(
            hour: hour,
            isEnglish: isEnglish,
            excluding: previousText,
            randomIndex: randomIndex
        )
    }
}
