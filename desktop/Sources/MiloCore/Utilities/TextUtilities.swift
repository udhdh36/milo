import Foundation
import SwiftUI

public enum PinyinIndexer {
    public static let indexLetters: [String] = [
        "A", "B", "C", "D", "E", "F", "G", "H", "I", "J", "K", "L", "M",
        "N", "O", "P", "Q", "R", "S", "T", "U", "V", "W", "X", "Y", "Z", "#"
    ]

    private static let commonInitialMap: [Character: String] = [
        "幕": "M", "僚": "L", "长": "Z", "总": "Z", "控": "K",
        "代": "D", "码": "M", "架": "J", "构": "G", "师": "S",
        "审": "S", "查": "C", "助": "Z", "手": "S",
        "视": "S", "觉": "J", "设": "S", "计": "J", "导": "D",
        "运": "Y", "维": "W", "值": "Z", "班": "B", "官": "G",
        "数": "S", "据": "J", "优": "Y", "化": "H",
        "日": "R", "报": "B", "结": "J",
        "产": "C", "品": "P", "搭": "D", "档": "D",
        "测": "C", "试": "S", "巡": "X", "检": "J",
        "简": "J", "任": "R", "务": "W", "变": "B", "更": "G",
        "阿": "A", "安": "A", "艾": "A", "奥": "A",
        "白": "B", "百": "B", "北": "B", "编": "B", "程": "C",
        "陈": "C", "成": "C", "创": "C", "曹": "C",
        "大": "D", "邓": "D", "丁": "D", "东": "D", "董": "D", "杜": "D",
        "二": "E", "尔": "E",
        "方": "F", "飞": "F", "冯": "F", "服": "F", "风": "F",
        "高": "G", "工": "G", "公": "G", "郭": "G", "光": "G",
        "海": "H", "韩": "H", "何": "H", "黑": "H", "红": "H", "胡": "H", "黄": "H", "华": "H",
        "极": "J", "集": "J", "技": "J", "加": "J", "江": "J", "姜": "J", "金": "J",
        "开": "K", "康": "K", "科": "K", "空": "K", "快": "K",
        "蓝": "L", "李": "L", "理": "L", "力": "L", "联": "L", "林": "L", "刘": "L", "龙": "L", "陆": "L",
        "马": "M", "麦": "M", "毛": "M", "梅": "M", "美": "M", "孟": "M", "米": "M", "明": "M", "模": "M", "墨": "M",
        "南": "N", "脑": "N", "内": "N", "能": "N", "年": "N", "牛": "N",
        "欧": "O",
        "潘": "P", "彭": "P", "平": "P", "评": "P", "葡": "P",
        "奇": "Q", "企": "Q", "千": "Q", "钱": "Q", "乔": "Q", "秦": "Q", "青": "Q", "清": "Q", "全": "Q",
        "人": "R", "软": "R", "瑞": "R",
        "三": "S", "山": "S", "商": "S", "上": "S", "沈": "S", "生": "S", "石": "S", "时": "S", "史": "S", "算": "S", "孙": "S",
        "太": "T", "唐": "T", "陶": "T", "特": "T", "天": "T", "田": "T", "通": "T", "图": "T", "推": "T",
        "外": "W", "万": "W", "王": "W", "网": "W", "微": "W", "魏": "W", "文": "W", "吴": "W", "武": "W", "物": "W",
        "西": "X", "夏": "X", "先": "X", "线": "X", "香": "X", "小": "X", "谢": "X", "心": "X", "新": "X", "星": "X", "徐": "X", "许": "X",
        "亚": "Y", "严": "Y", "杨": "Y", "叶": "Y", "一": "Y", "医": "Y", "艺": "Y", "音": "Y", "银": "Y", "英": "Y", "用": "Y", "于": "Y", "余": "Y", "袁": "Y", "云": "Y",
        "曾": "Z", "张": "Z", "章": "Z", "赵": "Z", "郑": "Z", "智": "Z", "中": "Z", "周": "Z", "朱": "Z", "专": "Z", "资": "Z", "自": "Z", "走": "Z", "组": "Z", "作": "Z", "左": "Z"
    ]

    private static let zhLocale = Locale(identifier: "zh-CN")

    private static let gbBoundaries: [(String, String)] = [
        ("A", "\u{963F}"), ("B", "\u{82AD}"), ("C", "\u{64E6}"), ("D", "\u{642D}"), ("E", "\u{86FE}"),
        ("F", "\u{53D1}"), ("G", "\u{5676}"), ("H", "\u{54C8}"), ("J", "\u{51FB}"), ("K", "\u{5580}"),
        ("L", "\u{5783}"), ("M", "\u{5988}"), ("N", "\u{62FF}"), ("O", "\u{54E6}"), ("P", "\u{556A}"),
        ("Q", "\u{671F}"), ("R", "\u{7136}"), ("S", "\u{6492}"), ("T", "\u{584C}"), ("W", "\u{6316}"),
        ("X", "\u{6614}"), ("Y", "\u{538B}"), ("Z", "\u{531D}")
    ]

    private static func isCjk(_ ch: Character) -> Bool {
        guard let scalar = ch.unicodeScalars.first?.value else { return false }
        return (scalar >= 0x4E00 && scalar <= 0x9FFF) || (scalar >= 0x3400 && scalar <= 0x4DBF)
    }

    private final class PinyinCache: @unchecked Sendable {
        private let lock = NSLock()
        private var charPinyin: [Character: String] = [:]
        private var sortKeys: [String: String] = [:]

        func pinyin(for ch: Character, compute: () -> String) -> String {
            lock.lock()
            if let hit = charPinyin[ch] {
                lock.unlock()
                return hit
            }
            lock.unlock()
            let val = compute()
            lock.lock()
            if charPinyin.count > 4096 { charPinyin.removeAll(keepingCapacity: true) }
            charPinyin[ch] = val
            lock.unlock()
            return val
        }

        func sortKey(for name: String, compute: () -> String) -> String {
            lock.lock()
            if let hit = sortKeys[name] {
                lock.unlock()
                return hit
            }
            lock.unlock()
            let val = compute()
            lock.lock()
            if sortKeys.count > 2048 { sortKeys.removeAll(keepingCapacity: true) }
            sortKeys[name] = val
            lock.unlock()
            return val
        }
    }

    private static let cache = PinyinCache()

    private static func cjkPinyin(_ ch: Character) -> String {
        cache.pinyin(for: ch) {
            let str = String(ch)
            if let latin = str.applyingTransform(.toLatin, reverse: false)?
                .applyingTransform(.stripDiacritics, reverse: false)?
                .trimmingCharacters(in: .whitespacesAndNewlines) {
                let letters = latin.filter { $0.isASCII && $0.isLetter }.uppercased()
                if !letters.isEmpty {
                    return letters
                }
            }
            return cjkBucket(ch)
        }
    }

    private static func cjkBucket(_ ch: Character) -> String {
        if let mapped = commonInitialMap[ch] { return mapped }
        let str = String(ch)
        if let latin = str.applyingTransform(.toLatin, reverse: false)?
            .applyingTransform(.stripDiacritics, reverse: false)?
            .trimmingCharacters(in: .whitespacesAndNewlines),
           let firstLatin = latin.first,
           firstLatin.isASCII && firstLatin.isLetter {
            return String(firstLatin).uppercased()
        }
        var bucket = "#"
        for (letter, boundary) in gbBoundaries {
            if str.compare(boundary, options: [], range: nil, locale: zhLocale) != .orderedAscending {
                bucket = letter
            } else {
                break
            }
        }
        return bucket
    }

    public static func initialBucket(_ name: String) -> String {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let first = trimmed.first else { return "#" }
        if first.isASCII && first.isLetter {
            return String(first).uppercased()
        }
        let decomposed = String(first).folding(options: [.diacriticInsensitive, .caseInsensitive], locale: nil)
        if let ascii = decomposed.first, ascii.isASCII && ascii.isLetter {
            return String(ascii).uppercased()
        }
        if isCjk(first) {
            return cjkBucket(first)
        }
        return "#"
    }

    public static func sortKey(_ name: String) -> String {
        cache.sortKey(for: name) {
            let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.isEmpty { return "[\u{FFFF}" }
            let bucket = initialBucket(trimmed)
            let prefix = bucket == "#" ? "[" : bucket
            var out = "\(prefix)_"
            for ch in trimmed {
                if ch.isASCII && ch.isLetter {
                    out.append(String(ch).uppercased())
                } else if isCjk(ch) {
                    out.append(cjkPinyin(ch))
                    out.append(ch)
                } else if ch != " " && ch != "·" && ch != "-" && ch != "_" {
                    out.append(ch)
                }
            }
            return out
        }
    }
}

public enum FuzzyMatcher {
    private static func isBoundaryChar(_ ch: Character) -> Bool {
        ch == " " || ch == "-" || ch == "_" || ch == "." || ch == "/" || ch == ":" || ch == "·"
    }

    public static func score(query rawQuery: String, candidate rawCandidate: String) -> Int {
        let q = rawQuery.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let c = rawCandidate.lowercased()
        if q.isEmpty { return 1 }
        if c.isEmpty { return 0 }
        if c == q { return 300 }
        if let exactIdx = c.range(of: q) {
            let offset = c.distance(from: c.startIndex, to: exactIdx.lowerBound)
            var bonus = 0
            if exactIdx.lowerBound == c.startIndex {
                bonus += 24
            } else {
                let prevIdx = c.index(before: exactIdx.lowerBound)
                if isBoundaryChar(c[prevIdx]) {
                    bonus += 16
                }
            }
            let lengthPenalty = min(40, max(0, (c.count - q.count) / 2))
            return max(50, 200 + bonus - offset * 2 - lengthPenalty)
        }
        var score = 0
        var qi = q.startIndex
        var consecutive = 0
        var idx = c.startIndex
        while idx < c.endIndex && qi < q.endIndex {
            if c[idx] == q[qi] {
                score += 10 + consecutive * 6
                if idx == c.startIndex {
                    score += 24
                } else {
                    let prevIdx = c.index(before: idx)
                    if isBoundaryChar(c[prevIdx]) {
                        score += 16
                    }
                }
                consecutive += 1
                qi = q.index(after: qi)
            } else {
                consecutive = 0
            }
            idx = c.index(after: idx)
        }
        guard qi == q.endIndex else { return 0 }
        let lengthPenalty = min(30, max(0, (c.count - q.count) / 3))
        return max(1, score - lengthPenalty)
    }
}

public extension Color {
    init(hex: String) {
        let cleaned = hex.trimmingCharacters(in: CharacterSet.alphanumerics.inverted)
        var int: UInt64 = 0
        Scanner(string: cleaned).scanHexInt64(&int)
        let r, g, b, a: Double
        switch cleaned.count {
        case 8:
            a = Double((int >> 24) & 0xFF) / 255.0
            r = Double((int >> 16) & 0xFF) / 255.0
            g = Double((int >> 8) & 0xFF) / 255.0
            b = Double(int & 0xFF) / 255.0
        default:
            a = 1.0
            r = Double((int >> 16) & 0xFF) / 255.0
            g = Double((int >> 8) & 0xFF) / 255.0
            b = Double(int & 0xFF) / 255.0
        }
        self.init(.sRGB, red: r, green: g, blue: b, opacity: a)
    }
}
