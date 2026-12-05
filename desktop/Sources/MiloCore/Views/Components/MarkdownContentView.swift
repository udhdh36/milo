import AppKit
import SwiftUI

public enum MarkdownBlockKind: String, Sendable, Equatable {
    case heading, paragraph, listItem, checklist, quote, code, table, divider, media
}

private enum MarkdownBlock: Identifiable {
    case heading(id: Int, level: Int, text: String)
    case paragraph(id: Int, text: String)
    case listItem(id: Int, bullet: String, text: String, indent: Int)
    case checklist(id: Int, checked: Bool, text: String, indent: Int)
    case quote(id: Int, text: String)
    case code(id: Int, language: String?, code: String)
    case table(id: Int, headers: [String], rows: [[String]])
    case divider(id: Int)
    case media(id: Int, alt: String, target: String)

    var id: Int {
        switch self {
        case .heading(let id, _, _),
             .paragraph(let id, _),
             .listItem(let id, _, _, _),
             .checklist(let id, _, _, _),
             .quote(let id, _),
             .code(let id, _, _),
             .table(let id, _, _),
             .divider(let id),
             .media(let id, _, _):
            return id
        }
    }

    var kind: MarkdownBlockKind {
        switch self {
        case .heading: return .heading
        case .paragraph: return .paragraph
        case .listItem: return .listItem
        case .checklist: return .checklist
        case .quote: return .quote
        case .code: return .code
        case .table: return .table
        case .divider: return .divider
        case .media: return .media
        }
    }
}

private enum ProseItem: Hashable, Sendable {
    case heading(level: Int, text: String)
    case paragraph(text: String)
    case listItem(bullet: String, text: String, indent: Int)
}

private enum MarkdownRenderUnit: Identifiable {
    case proseRun(id: Int, items: [ProseItem])
    case listItem(id: Int, bullet: String, text: String, indent: Int)
    case checklist(id: Int, checked: Bool, text: String, indent: Int)
    case quote(id: Int, text: String)
    case code(id: Int, language: String?, code: String)
    case table(id: Int, headers: [String], rows: [[String]])
    case divider(id: Int)
    case media(id: Int, alt: String, target: String)

    var id: Int {
        switch self {
        case .proseRun(let id, _),
             .listItem(let id, _, _, _),
             .checklist(let id, _, _, _),
             .quote(let id, _),
             .code(let id, _, _),
             .table(let id, _, _),
             .divider(let id),
             .media(let id, _, _):
            return id
        }
    }
}

private func groupBlocksIntoRenderUnits(_ blocks: [MarkdownBlock]) -> [MarkdownRenderUnit] {
    guard !blocks.isEmpty else { return [] }
    var units: [MarkdownRenderUnit] = []
    var currentProse: [ProseItem] = []
    var currentProseId: Int? = nil
    let maxItemsPerProseRun = 16

    func flushProse() {
        guard !currentProse.isEmpty, let pid = currentProseId else { return }
        units.append(.proseRun(id: pid, items: currentProse))
        currentProse.removeAll(keepingCapacity: true)
        currentProseId = nil
    }

    for block in blocks {
        switch block {
        case .heading(let id, let level, let text):
            if currentProse.count >= maxItemsPerProseRun { flushProse() }
            if currentProseId == nil { currentProseId = id }
            currentProse.append(.heading(level: level, text: text))
        case .paragraph(let id, let text):
            if currentProse.count >= maxItemsPerProseRun { flushProse() }
            if currentProseId == nil { currentProseId = id }
            currentProse.append(.paragraph(text: text))
        case .listItem(let id, let bullet, let text, let indent):
            if currentProse.count >= maxItemsPerProseRun { flushProse() }
            if currentProseId == nil { currentProseId = id }
            currentProse.append(.listItem(bullet: bullet, text: text, indent: indent))
        case .checklist(let id, let checked, let text, let indent):
            flushProse()
            units.append(.checklist(id: id, checked: checked, text: text, indent: indent))
        case .quote(let id, let text):
            flushProse()
            units.append(.quote(id: id, text: text))
        case .code(let id, let language, let code):
            flushProse()
            units.append(.code(id: id, language: language, code: code))
        case .table(let id, let headers, let rows):
            flushProse()
            units.append(.table(id: id, headers: headers, rows: rows))
        case .divider(let id):
            flushProse()
            units.append(.divider(id: id))
        case .media(let id, let alt, let target):
            flushProse()
            units.append(.media(id: id, alt: alt, target: target))
        }
    }
    flushProse()
    return units
}

private final class MarkdownVirtualChunkCache: @unchecked Sendable {
    static let shared = MarkdownVirtualChunkCache()
    private let lock = NSLock()
    private struct Key: Hashable {
        let text: String
        let maxChars: Int
        let maxLines: Int
    }
    private var entries: [Key: [String]] = [:]
    private var order: [Key] = []
    private let maxEntries = 192

    func get(text: String, maxChars: Int, maxLines: Int) -> [String]? {
        let key = Key(text: text, maxChars: maxChars, maxLines: maxLines)
        return lock.withLock { entries[key] }
    }

    func set(text: String, maxChars: Int, maxLines: Int, chunks: [String]) {
        guard text.utf8.count <= 131_072 else { return }
        let key = Key(text: text, maxChars: maxChars, maxLines: maxLines)
        lock.withLock {
            if entries[key] == nil {
                order.append(key)
                if order.count > maxEntries {
                    let evicted = order.removeFirst()
                    entries.removeValue(forKey: evicted)
                }
            }
            entries[key] = chunks
        }
    }
}

private final class MarkdownLinksCache: @unchecked Sendable {
    static let shared = MarkdownLinksCache()
    private let lock = NSLock()
    private var entries: [String: Bool] = [:]
    private var order: [String] = []
    private let maxEntries = 512

    func get(_ key: String) -> Bool? {
        lock.withLock { entries[key] }
    }

    func set(_ key: String, hasLinks: Bool) {
        guard key.utf8.count <= 131_072 else { return }
        lock.withLock {
            if entries[key] == nil {
                order.append(key)
                if order.count > maxEntries {
                    let evicted = order.removeFirst()
                    entries.removeValue(forKey: evicted)
                }
            }
            entries[key] = hasLinks
        }
    }
}

private func containsPotentialLinkUTF8(_ source: String) -> Bool {
    func scan(_ buf: UnsafeBufferPointer<UInt8>) -> Bool {
        let n = buf.count
        var i = 0
        while i < n {
            let b = buf[i]
            // `](`
            if b == 0x5D, i + 1 < n, buf[i + 1] == 0x28 {
                return true
            }
            // `://`
            if b == 0x3A, i + 2 < n, buf[i + 1] == 0x2F, buf[i + 2] == 0x2F {
                return true
            }
            let lb = b | 0x20
            // `www.`
            if lb == 0x77, i + 3 < n,
               (buf[i + 1] | 0x20) == 0x77,
               (buf[i + 2] | 0x20) == 0x77,
               buf[i + 3] == 0x2E {
                return true
            }
            // `mailto:`
            if lb == 0x6D, i + 6 < n,
               (buf[i + 1] | 0x20) == 0x61,
               (buf[i + 2] | 0x20) == 0x69,
               (buf[i + 3] | 0x20) == 0x6C,
               (buf[i + 4] | 0x20) == 0x74,
               (buf[i + 5] | 0x20) == 0x6F,
               buf[i + 6] == 0x3A {
                return true
            }
            // `milo:`
            if lb == 0x6D, i + 4 < n,
               (buf[i + 1] | 0x20) == 0x69,
               (buf[i + 2] | 0x20) == 0x6C,
               (buf[i + 3] | 0x20) == 0x6F,
               buf[i + 4] == 0x3A {
                return true
            }
            // `conversation:`
            if lb == 0x63, i + 12 < n,
               (buf[i + 1] | 0x20) == 0x6F,
               (buf[i + 2] | 0x20) == 0x6E,
               (buf[i + 3] | 0x20) == 0x76,
               (buf[i + 4] | 0x20) == 0x65,
               (buf[i + 5] | 0x20) == 0x72,
               (buf[i + 6] | 0x20) == 0x73,
               (buf[i + 7] | 0x20) == 0x61,
               (buf[i + 8] | 0x20) == 0x74,
               (buf[i + 9] | 0x20) == 0x69,
               (buf[i + 10] | 0x20) == 0x6F,
               (buf[i + 11] | 0x20) == 0x6E,
               buf[i + 12] == 0x3A {
                return true
            }
            i += 1
        }
        return false
    }
    if let fast = source.utf8.withContiguousStorageIfAvailable(scan) {
        return fast
    }
    var copy = source
    return copy.withUTF8(scan)
}

public enum MiloMarkdownInspector {
    public static func blockKinds(for source: String) -> [MarkdownBlockKind] {
        cachedParseMarkdownEntry(source).blocks.map(\.kind)
    }

    public static func containsInlineMedia(_ source: String) -> Bool {
        guard source.utf8.contains(0x21) && source.contains("![") && source.contains("](") else {
            return false
        }
        return cachedParseMarkdownEntry(source).hasInlineMedia
    }

    public static func containsLinks(_ source: String) -> Bool {
        guard containsPotentialLinkUTF8(source) else {
            return false
        }
        if let cached = MarkdownLinksCache.shared.get(source) {
            return cached
        }
        var found = false
        for block in cachedParseMarkdownEntry(source).blocks {
            let textToCheck: String
            switch block {
            case .heading(_, _, let t),
                 .paragraph(_, let t),
                 .listItem(_, _, let t, _),
                 .checklist(_, _, let t, _),
                 .quote(_, let t):
                textToCheck = t
            case .code, .table, .divider, .media:
                continue
            }
            guard containsPotentialLinkUTF8(textToCheck) else { continue }
            let prepared = autolinkBareURLs(textToCheck)
            if let parsed = try? AttributedString(
                markdown: prepared,
                options: .init(interpretedSyntax: .inlineOnlyPreservingWhitespace)
            ) {
                for run in parsed.runs {
                    if let rawLink = run.link,
                       MiloSafeURLRouter.normalizeLinkURL(rawLink.absoluteString) != nil {
                        found = true
                        break
                    }
                }
            }
            if found { break }
        }
        MarkdownLinksCache.shared.set(source, hasLinks: found)
        return found
    }

    public static func renderUnitCount(for source: String) -> Int {
        cachedParseMarkdownEntry(source).units.count
    }

    public static func autolinkedMarkdown(_ source: String) -> String {
        autolinkBareURLs(source)
    }

    public static func extractedLinkURLs(from source: String) -> [URL] {
        let palette = MiloPalette.forDark(true)
        let attr = cachedBuildStyledAttributedString(
            source,
            baseColor: palette.textPrimary,
            fontSize: MiloTypography.chat(.STANDARD),
            accent: palette.accent,
            accentHex: palette.accentHex,
            isDark: true,
            highlightQuery: nil
        )
        return attr.runs.compactMap(\.link)
    }

    /// Splits very long Markdown messages into block-safe virtual chunks (~450-650pt each)
    /// so no live `NSHostingView` ever grows past ~700pt, while preserving fenced code blocks
    /// and Markdown tables intact.
    public static func splitLongMarkdownForVirtualization(
        _ source: String,
        maxCharsPerChunk: Int = 1_100,
        maxLinesPerChunk: Int = 22
    ) -> [String] {
        if source.count <= maxCharsPerChunk && countLinesFast(source) <= maxLinesPerChunk {
            return [source]
        }
        if let cached = MarkdownVirtualChunkCache.shared.get(
            text: source,
            maxChars: maxCharsPerChunk,
            maxLines: maxLinesPerChunk
        ) {
            return cached
        }

        let normalized = source
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
        let lines = normalized.components(separatedBy: "\n")

        // Group lines into atomic Markdown blocks (fenced code, tables, quotes, or individual lines)
        var atomicBlocks: [[String]] = []
        var i = 0
        while i < lines.count {
            let trimmed = lines[i].trimmingCharacters(in: .whitespaces)
            if trimmed.hasPrefix("```") {
                var block = [lines[i]]
                i += 1
                while i < lines.count {
                    block.append(lines[i])
                    if lines[i].trimmingCharacters(in: .whitespaces).hasPrefix("```") {
                        i += 1
                        break
                    }
                    i += 1
                }
                atomicBlocks.append(block)
                continue
            }
            if trimmed.contains("|"), i + 1 < lines.count, isMarkdownTableSeparator(lines[i + 1]) {
                var block = [lines[i], lines[i + 1]]
                i += 2
                while i < lines.count {
                    let rt = lines[i].trimmingCharacters(in: .whitespaces)
                    guard !rt.isEmpty && rt.contains("|") else { break }
                    block.append(lines[i])
                    i += 1
                }
                atomicBlocks.append(block)
                continue
            }
            if trimmed.hasPrefix(">") {
                var block: [String] = []
                while i < lines.count, lines[i].trimmingCharacters(in: .whitespaces).hasPrefix(">") {
                    block.append(lines[i])
                    i += 1
                }
                atomicBlocks.append(block)
                continue
            }
            atomicBlocks.append([lines[i]])
            i += 1
        }

        var chunks: [String] = []
        var curLines: [String] = []
        var curChars = 0
        var curNonBlankLines = 0

        func flushChunk() {
            // Trim leading/trailing blank lines inside each chunk so vertical spacing stays exact
            var start = 0
            var end = curLines.count
            while start < end && curLines[start].trimmingCharacters(in: .whitespaces).isEmpty { start += 1 }
            while end > start && curLines[end - 1].trimmingCharacters(in: .whitespaces).isEmpty { end -= 1 }
            if start < end {
                chunks.append(curLines[start..<end].joined(separator: "\n"))
            }
            curLines.removeAll(keepingCapacity: true)
            curChars = 0
            curNonBlankLines = 0
        }

        for block in atomicBlocks {
            let blockChars = block.reduce(0) { $0 + $1.count + 1 }
            let blockLines = block.count
            let isBlankLine = blockLines == 1 && block[0].trimmingCharacters(in: .whitespaces).isEmpty
            let isHeadingLine: Bool = {
                guard blockLines == 1 else { return false }
                let t = block[0].trimmingCharacters(in: .whitespaces)
                let hc = t.prefix { $0 == "#" }.count
                return (1...6).contains(hc) && t.dropFirst(hc).first == " "
            }()

            if curNonBlankLines > 0 {
                let softOverflow = (curChars >= Int(Double(maxCharsPerChunk) * 0.72) || curNonBlankLines >= Int(Double(maxLinesPerChunk) * 0.75))
                let hardOverflow = (curChars + blockChars > maxCharsPerChunk || curNonBlankLines + blockLines > maxLinesPerChunk)
                if (softOverflow && (isBlankLine || isHeadingLine)) || hardOverflow {
                    flushChunk()
                }
            }

            if !isBlankLine || !curLines.isEmpty {
                curLines.append(contentsOf: block)
                curChars += blockChars
                if !isBlankLine {
                    curNonBlankLines += blockLines
                }
            }
        }
        flushChunk()

        let result = chunks.isEmpty ? [source] : chunks
        MarkdownVirtualChunkCache.shared.set(
            text: source,
            maxChars: maxCharsPerChunk,
            maxLines: maxLinesPerChunk,
            chunks: result
        )
        return result
    }

    public static func renderCacheDiagnostics(
        markdown: String,
        code: String,
        isDark: Bool = true
    ) -> (blockCount: Int, inlineChars: Int, codeLineCount: Int) {
        let blocks = cachedParseMarkdownBlocks(markdown)
        let palette = MiloPalette.forDark(isDark)
        let styled = cachedBuildStyledAttributedString(
            markdown,
            baseColor: palette.textPrimary,
            fontSize: MiloTypography.chat(.STANDARD),
            accent: palette.accent,
            accentHex: palette.accentHex,
            isDark: isDark,
            highlightQuery: nil
        )
        let codeEntry = cachedHighlightedCode(
            code,
            defaultColor: palette.codeText,
            fontSize: MiloTypography.mono,
            isDark: isDark
        )
        return (blocks.count, styled.characters.count, codeEntry.lineCount)
    }

    public static func countHighlights(in source: String, query: String) -> Int {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return 0 }
        let normalized = source.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
        let attr = (try? AttributedString(markdown: normalized, options: .init(interpretedSyntax: .inlineOnlyPreservingWhitespace)))
            ?? AttributedString(normalized)
        var count = 0
        var searchStart = attr.startIndex
        while searchStart < attr.endIndex,
              let range = attr[searchStart..<attr.endIndex].range(of: q, options: .caseInsensitive) {
            count += 1
            searchStart = range.upperBound
        }
        return count
    }
}

private enum MarkdownLineSegment {
    case text(String)
    case media(alt: String, target: String)
}

private func cleanMarkdownMediaTarget(_ rawInner: String) -> String {
    var trimmed = rawInner.trimmingCharacters(in: .whitespacesAndNewlines)
    if trimmed.hasPrefix("<"), let closeAngle = trimmed.firstIndex(of: ">") {
        trimmed = String(trimmed[trimmed.index(after: trimmed.startIndex)..<closeAngle])
        return trimmed.trimmingCharacters(in: .whitespacesAndNewlines)
    }
    if (trimmed.hasSuffix("\"") || trimmed.hasSuffix("'")),
       let quoteChar = trimmed.last,
       let wsRange = trimmed.rangeOfCharacter(from: .whitespaces) {
        let afterWS = String(trimmed[wsRange.upperBound...]).trimmingCharacters(in: .whitespaces)
        if afterWS.hasPrefix(String(quoteChar)) && afterWS.hasSuffix(String(quoteChar)) && afterWS.count >= 2 {
            trimmed = String(trimmed[..<wsRange.lowerBound]).trimmingCharacters(in: .whitespacesAndNewlines)
        }
    }
    return trimmed
}

private func splitMarkdownMediaSegments(_ line: String) -> [MarkdownLineSegment] {
    guard line.contains("!["), line.contains("](") else {
        return [.text(line)]
    }
    var segments: [MarkdownLineSegment] = []
    var cursor = line.startIndex
    while cursor < line.endIndex {
        guard let bangRange = line[cursor...].range(of: "![") else {
            let tail = String(line[cursor...])
            if !tail.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                segments.append(.text(tail))
            }
            break
        }
        let openBracket = line.index(after: bangRange.lowerBound)
        guard let closeBracket = line[line.index(after: openBracket)...].firstIndex(of: "]"),
              line.index(after: closeBracket) < line.endIndex,
              line[line.index(after: closeBracket)] == "(" else {
            let nextStart = line.index(after: bangRange.lowerBound)
            let prefix = String(line[cursor..<nextStart])
            if !prefix.isEmpty { segments.append(.text(prefix)) }
            cursor = nextStart
            continue
        }
        let targetStart = line.index(closeBracket, offsetBy: 2)
        var scan = targetStart
        var depth = 1
        while scan < line.endIndex && depth > 0 {
            let ch = line[scan]
            if ch == "(" { depth += 1 }
            else if ch == ")" { depth -= 1 }
            if depth == 0 { break }
            scan = line.index(after: scan)
        }
        guard depth == 0 else {
            let tail = String(line[cursor...])
            if !tail.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                segments.append(.text(tail))
            }
            break
        }
        let rawTarget = String(line[targetStart..<scan])
        let cleanTarget = cleanMarkdownMediaTarget(rawTarget)
        if !cleanTarget.isEmpty {
            let before = String(line[cursor..<bangRange.lowerBound])
            if !before.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                segments.append(.text(before))
            }
            let alt = String(line[line.index(after: openBracket)..<closeBracket])
            segments.append(.media(alt: alt, target: cleanTarget))
            cursor = line.index(after: scan)
        } else {
            let nextStart = line.index(after: scan)
            segments.append(.text(String(line[cursor..<nextStart])))
            cursor = nextStart
        }
    }
    if segments.isEmpty { return [.text(line)] }
    return segments
}

private func isHorizontalRuleLine(_ trimmed: String) -> Bool {
    let compact = trimmed.replacingOccurrences(of: " ", with: "")
    guard compact.count >= 3 else { return false }
    return compact.allSatisfy { $0 == "-" }
        || compact.allSatisfy { $0 == "*" }
        || compact.allSatisfy { $0 == "_" }
}

private func splitMarkdownTableRow(_ rawLine: String) -> [String] {
    var trimmed = rawLine.trimmingCharacters(in: .whitespaces)
    if trimmed.hasPrefix("|") { trimmed.removeFirst() }
    if trimmed.hasSuffix("|") { trimmed.removeLast() }
    return trimmed.components(separatedBy: "|").map {
        $0.trimmingCharacters(in: .whitespaces)
    }
}

private func isMarkdownTableSeparator(_ rawLine: String) -> Bool {
    let trimmed = rawLine.trimmingCharacters(in: .whitespaces)
    guard trimmed.contains("|") || trimmed.contains("-") else { return false }
    let cells = splitMarkdownTableRow(trimmed)
    guard !cells.isEmpty else { return false }
    return cells.allSatisfy { cell in
        let stripped = cell.replacingOccurrences(of: ":", with: "")
            .replacingOccurrences(of: "-", with: "")
            .trimmingCharacters(in: .whitespaces)
        return stripped.isEmpty && cell.contains("-")
    }
}

private func leadingIndentLevel(for line: String) -> Int {
    var spaces = 0
    for ch in line {
        if ch == " " {
            spaces += 1
        } else if ch == "\t" {
            spaces += 2
        } else {
            break
        }
    }
    return min(4, spaces / 2)
}

private func isBlockBoundaryLine(_ line: String, nextLine: String?) -> Bool {
    let trimmed = line.trimmingCharacters(in: .whitespaces)
    if trimmed.isEmpty { return true }
    if trimmed.hasPrefix("```") { return true }
    if isHorizontalRuleLine(trimmed) { return true }
    let hashCount = trimmed.prefix { $0 == "#" }.count
    if (1...6).contains(hashCount), trimmed.dropFirst(hashCount).first == " " { return true }
    if trimmed.contains("|"), let nextLine, isMarkdownTableSeparator(nextLine) { return true }
    if trimmed.hasPrefix(">") { return true }
    if trimmed.hasPrefix("- [ ] ") || trimmed.hasPrefix("* [ ] ")
        || trimmed.hasPrefix("- [x] ") || trimmed.hasPrefix("- [X] ")
        || trimmed.hasPrefix("* [x] ") || trimmed.hasPrefix("* [X] ") { return true }
    if trimmed.hasPrefix("- ") || trimmed.hasPrefix("* ") { return true }
    if let dotRange = trimmed.range(of: ". "),
       dotRange.lowerBound > trimmed.startIndex,
       trimmed[..<dotRange.lowerBound].allSatisfy(\.isNumber) { return true }
    if line.utf8.contains(UInt8(ascii: "!")) && line.contains("![") && line.contains("](") { return true }
    return false
}

private func parseMarkdownBlocks(_ source: String) -> [MarkdownBlock] {
    let normalized = source
        .replacingOccurrences(of: "\r\n", with: "\n")
        .replacingOccurrences(of: "\r", with: "\n")
    let lines = normalized.components(separatedBy: "\n")
    var blocks: [MarkdownBlock] = []
    var i = 0
    var idSeq = 0

    while i < lines.count {
        let line = lines[i]
        let trimmed = line.trimmingCharacters(in: .whitespaces)
        let indent = leadingIndentLevel(for: line)
        idSeq += 1

        if trimmed.hasPrefix("```") {
            let lang = String(trimmed.dropFirst(3)).trimmingCharacters(in: .whitespaces)
            var codeLines: [String] = []
            i += 1
            while i < lines.count && !lines[i].trimmingCharacters(in: .whitespaces).hasPrefix("```") {
                codeLines.append(lines[i])
                i += 1
            }
            if i < lines.count { i += 1 }
            blocks.append(.code(id: idSeq, language: lang.isEmpty ? nil : lang, code: codeLines.joined(separator: "\n")))
            continue
        }

        if trimmed.isEmpty {
            i += 1
            continue
        }

        if isHorizontalRuleLine(trimmed) {
            blocks.append(.divider(id: idSeq))
            i += 1
            continue
        }

        // Heading H1..H6
        let hashCount = trimmed.prefix { $0 == "#" }.count
        if (1...6).contains(hashCount),
           trimmed.dropFirst(hashCount).first == " " {
            let clean = String(trimmed.dropFirst(hashCount + 1)).trimmingCharacters(in: .whitespaces)
            blocks.append(.heading(id: idSeq, level: hashCount, text: clean))
            i += 1
            continue
        }

        // Markdown table: header line with "|" + separator line
        if trimmed.contains("|"),
           i + 1 < lines.count,
           isMarkdownTableSeparator(lines[i + 1]) {
            let headers = splitMarkdownTableRow(trimmed)
            var rows: [[String]] = []
            i += 2
            while i < lines.count {
                let rowTrimmed = lines[i].trimmingCharacters(in: .whitespaces)
                guard !rowTrimmed.isEmpty && rowTrimmed.contains("|") else { break }
                var cols = splitMarkdownTableRow(rowTrimmed)
                while cols.count < headers.count { cols.append("") }
                rows.append(Array(cols.prefix(headers.count)))
                i += 1
            }
            blocks.append(.table(id: idSeq, headers: headers, rows: rows))
            continue
        }

        // Merge consecutive blockquote lines
        if trimmed.hasPrefix(">") {
            var quoteLines: [String] = []
            while i < lines.count {
                let qt = lines[i].trimmingCharacters(in: .whitespaces)
                guard qt.hasPrefix(">") else { break }
                var content = String(qt.dropFirst(1))
                if content.hasPrefix(" ") { content.removeFirst() }
                quoteLines.append(content)
                i += 1
            }
            blocks.append(.quote(id: idSeq, text: quoteLines.joined(separator: "\n")))
            continue
        }

        // Checklist item: - [ ] / - [x] / - [X] / * [ ] / * [x]
        if let bodyAfterPrefix: String = {
            if trimmed.hasPrefix("- [ ] ") || trimmed.hasPrefix("* [ ] ") { return String(trimmed.dropFirst(6)) }
            return nil
        }() {
            blocks.append(.checklist(id: idSeq, checked: false, text: bodyAfterPrefix, indent: indent))
            i += 1
            continue
        }
        if let bodyAfterPrefix: String = {
            if trimmed.hasPrefix("- [x] ") || trimmed.hasPrefix("- [X] ")
                || trimmed.hasPrefix("* [x] ") || trimmed.hasPrefix("* [X] ") {
                return String(trimmed.dropFirst(6))
            }
            return nil
        }() {
            blocks.append(.checklist(id: idSeq, checked: true, text: bodyAfterPrefix, indent: indent))
            i += 1
            continue
        }

        if trimmed.hasPrefix("- ") || trimmed.hasPrefix("* ") {
            let itemBody = String(trimmed.dropFirst(2))
            if itemBody.contains("![") && itemBody.contains("](") {
                let segs = splitMarkdownMediaSegments(itemBody)
                var textAdded = false
                for seg in segs {
                    switch seg {
                    case .text(let t):
                        if !t.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                            idSeq += 1
                            blocks.append(.listItem(id: idSeq, bullet: indent > 0 ? "◦" : "•", text: t, indent: indent))
                            textAdded = true
                        }
                    case .media(let alt, let target):
                        idSeq += 1
                        blocks.append(.media(id: idSeq, alt: alt, target: target))
                    }
                }
                if !textAdded && segs.isEmpty {
                    blocks.append(.listItem(id: idSeq, bullet: indent > 0 ? "◦" : "•", text: itemBody, indent: indent))
                }
            } else {
                blocks.append(.listItem(id: idSeq, bullet: indent > 0 ? "◦" : "•", text: itemBody, indent: indent))
            }
            i += 1
            continue
        }

        if let dotRange = trimmed.range(of: ". "),
           dotRange.lowerBound > trimmed.startIndex,
           trimmed[..<dotRange.lowerBound].allSatisfy(\.isNumber) {
            let num = String(trimmed[..<dotRange.lowerBound])
            let rest = String(trimmed[dotRange.upperBound...])
            blocks.append(.listItem(id: idSeq, bullet: "\(num).", text: rest, indent: indent))
            i += 1
            continue
        }

        if line.utf8.contains(UInt8(ascii: "!")) && line.contains("![") && line.contains("](") {
            let segments = splitMarkdownMediaSegments(line)
            for seg in segments {
                switch seg {
                case .text(let txt):
                    if !txt.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        idSeq += 1
                        blocks.append(.paragraph(id: idSeq, text: txt))
                    }
                case .media(let alt, let target):
                    idSeq += 1
                    blocks.append(.media(id: idSeq, alt: alt, target: target))
                }
            }
            i += 1
        } else {
            // Merge consecutive soft-wrapped lines into a single paragraph block (no spurious blank lines)
            var paraLines: [String] = [line]
            i += 1
            while i < lines.count {
                let nextNext = (i + 1 < lines.count) ? lines[i + 1] : nil
                if isBlockBoundaryLine(lines[i], nextLine: nextNext) {
                    break
                }
                paraLines.append(lines[i])
                i += 1
            }
            blocks.append(.paragraph(id: idSeq, text: paraLines.joined(separator: "\n")))
        }
    }

    return blocks
}

private struct InlineStyleCacheKey: Hashable, Sendable {
    let raw: String
    let baseColor: Color
    let accentHex: String
    let fontSizeTenths: Int
    let isDark: Bool
    let isBoldBase: Bool
    let strikethroughAll: Bool
    let highlightQuery: String
}

private struct ProseRunCacheKey: Hashable, Sendable {
    let items: [ProseItem]
    let baseColor: Color
    let accentHex: String
    let bodySizeTenths: Int
    let isDark: Bool
    let highlightQuery: String
}

private struct CodeHighlightCacheKey: Hashable, Sendable {
    let code: String
    let language: String
    let defaultColor: Color
    let fontSizeTenths: Int
    let isDark: Bool
}

private struct CachedInlineEntry: @unchecked Sendable {
    let swiftAttr: AttributedString
    let hasLinks: Bool
    let appKitAttr: NSAttributedString?
}

private struct CachedProseEntry: @unchecked Sendable {
    let swiftAttr: AttributedString
    let hasLinks: Bool
    let appKitAttr: NSAttributedString?
}

private struct CachedCodeEntry: Sendable {
    let highlighted: AttributedString
    let lineCount: Int
}

private final class MarkdownRenderCache: @unchecked Sendable {
    static let shared = MarkdownRenderCache()

    private let lock = NSLock()
    private var inlineEntries: [InlineStyleCacheKey: CachedInlineEntry] = [:]
    private var inlineOrder: [InlineStyleCacheKey] = []
    private let maxInlineEntries = 512

    private var proseEntries: [ProseRunCacheKey: CachedProseEntry] = [:]
    private var proseOrder: [ProseRunCacheKey] = []
    private let maxProseEntries = 256

    private var codeEntries: [CodeHighlightCacheKey: CachedCodeEntry] = [:]
    private var codeOrder: [CodeHighlightCacheKey] = []
    private let maxCodeEntries = 128

    func inline(_ key: InlineStyleCacheKey) -> CachedInlineEntry? {
        lock.withLock { inlineEntries[key] }
    }

    func setInline(_ key: InlineStyleCacheKey, value: CachedInlineEntry) {
        guard key.raw.utf8.count <= 16_384 else { return }
        lock.withLock {
            if inlineEntries[key] == nil {
                inlineOrder.append(key)
                if inlineOrder.count > maxInlineEntries {
                    let evicted = inlineOrder.removeFirst()
                    inlineEntries.removeValue(forKey: evicted)
                }
            }
            inlineEntries[key] = value
        }
    }

    func prose(_ key: ProseRunCacheKey) -> CachedProseEntry? {
        lock.withLock { proseEntries[key] }
    }

    func setProse(_ key: ProseRunCacheKey, value: CachedProseEntry) {
        lock.withLock {
            if proseEntries[key] == nil {
                proseOrder.append(key)
                if proseOrder.count > maxProseEntries {
                    let evicted = proseOrder.removeFirst()
                    proseEntries.removeValue(forKey: evicted)
                }
            }
            proseEntries[key] = value
        }
    }

    func code(_ key: CodeHighlightCacheKey) -> CachedCodeEntry? {
        lock.withLock { codeEntries[key] }
    }

    func setCode(_ key: CodeHighlightCacheKey, value: CachedCodeEntry) {
        guard key.code.utf8.count <= 32_768 else { return }
        lock.withLock {
            if codeEntries[key] == nil {
                codeOrder.append(key)
                if codeOrder.count > maxCodeEntries {
                    let evicted = codeOrder.removeFirst()
                    codeEntries.removeValue(forKey: evicted)
                }
            }
            codeEntries[key] = value
        }
    }
}

private func countLinesFast(_ text: String) -> Int {
    var count = 1
    for byte in text.utf8 where byte == UInt8(ascii: "\n") {
        count += 1
    }
    return count
}

private func markdownHeadingFontSize(level: Int, bodySize: CGFloat) -> CGFloat {
    switch level {
    case 1: return max(MiloTypography.xl, bodySize + 6)
    case 2: return max(MiloTypography.lg + 1.5, bodySize + 4)
    case 3: return max(MiloTypography.lg, bodySize + 2)
    case 4: return max(MiloTypography.base + 1, bodySize + 1)
    default: return max(MiloTypography.base, bodySize)
    }
}

private func containsBareURLCandidateUTF8(_ buf: UnsafeBufferPointer<UInt8>) -> Bool {
    let n = buf.count
    var i = 0
    while i < n {
        let b = buf[i]
        // `://` (covers http:// and https:// in one pass)
        if b == 0x3A, i + 2 < n, buf[i + 1] == 0x2F, buf[i + 2] == 0x2F {
            return true
        }
        // `www.` (case-insensitive ASCII)
        if (b | 0x20) == 0x77, i + 3 < n,
           (buf[i + 1] | 0x20) == 0x77,
           (buf[i + 2] | 0x20) == 0x77,
           buf[i + 3] == 0x2E {
            return true
        }
        i += 1
    }
    return false
}

private func autolinkBareURLsUTF8(_ buf: UnsafeBufferPointer<UInt8>, original: String) -> String {
    guard containsBareURLCandidateUTF8(buf) else {
        return original
    }
    let n = buf.count
    var out: [UInt8] = []
    var copiedUpTo = 0
    var didRewrite = false
    var i = 0

    @inline(__always)
    func matchHTTP(_ idx: Int) -> Int {
        guard idx + 7 <= n else { return 0 }
        guard (buf[idx] | 0x20) == 0x68,
              (buf[idx + 1] | 0x20) == 0x74,
              (buf[idx + 2] | 0x20) == 0x74,
              (buf[idx + 3] | 0x20) == 0x70 else {
            return 0
        }
        if buf[idx + 4] == 0x3A, buf[idx + 5] == 0x2F, buf[idx + 6] == 0x2F {
            return 7
        }
        if idx + 8 <= n,
           (buf[idx + 4] | 0x20) == 0x73,
           buf[idx + 5] == 0x3A, buf[idx + 6] == 0x2F, buf[idx + 7] == 0x2F {
            return 8
        }
        return 0
    }

    @inline(__always)
    func matchWWW(_ idx: Int) -> Bool {
        guard idx + 4 <= n else { return false }
        return (buf[idx] | 0x20) == 0x77
            && (buf[idx + 1] | 0x20) == 0x77
            && (buf[idx + 2] | 0x20) == 0x77
            && buf[idx + 3] == 0x2E
    }

    @inline(__always)
    func isASCIIWordBoundaryPrev(_ prevIdx: Int) -> Bool {
        let prev = buf[prevIdx]
        if prev < 0x80 {
            if (prev >= 0x41 && prev <= 0x5A)
                || (prev >= 0x61 && prev <= 0x7A)
                || (prev >= 0x30 && prev <= 0x39)
                || prev == 0x2F || prev == 0x2E || prev == 0x40 {
                return false
            }
            return true
        }
        var start = prevIdx
        while start > 0 && (buf[start] & 0xC0) == 0x80 {
            start -= 1
        }
        let sliceStr = String(decoding: buf[start...prevIdx], as: UTF8.self)
        if let ch = sliceStr.last {
            return !ch.isLetter && !ch.isNumber
        }
        return true
    }

    @inline(__always)
    func isTrailingPunctByte(_ b: UInt8) -> Bool {
        switch b {
        case 0x2E, 0x2C, 0x3B, 0x3A, 0x21, 0x3F, 0x5D, 0x7D: // . , ; : ! ? ] }
            return true
        default:
            return false
        }
    }

    @inline(__always)
    func flushRangeToOut(_ upto: Int) {
        if !didRewrite {
            out.reserveCapacity(n + 32)
            didRewrite = true
        }
        if copiedUpTo < upto {
            out.append(contentsOf: buf[copiedUpTo..<upto])
        }
    }

    let httpsPrefixBytes: [UInt8] = [0x68, 0x74, 0x74, 0x70, 0x73, 0x3A, 0x2F, 0x2F]

    while i < n {
        let b = buf[i]

        // Preserve inline code spans verbatim
        if b == 0x60 {
            var tickCount = 0
            while i + tickCount < n && buf[i + tickCount] == 0x60 { tickCount += 1 }
            i += tickCount
            var closed = false
            while i < n {
                if buf[i] == 0x60 {
                    var closeTicks = 0
                    while i + closeTicks < n && buf[i + closeTicks] == 0x60 { closeTicks += 1 }
                    i += closeTicks
                    if closeTicks == tickCount { closed = true; break }
                } else {
                    i += 1
                }
            }
            if !closed { break }
            continue
        }

        // Preserve existing Markdown links/images `[label](dest)` or `![alt](dest)`
        if b == 0x5B || (b == 0x21 && i + 1 < n && buf[i + 1] == 0x5B) {
            var j = (b == 0x21) ? i + 2 : i + 1
            var bracketDepth = 1
            while j < n && bracketDepth > 0 {
                if buf[j] == 0x5C && j + 1 < n { j += 2; continue }
                if buf[j] == 0x5B { bracketDepth += 1 }
                else if buf[j] == 0x5D { bracketDepth -= 1 }
                j += 1
            }
            if bracketDepth == 0 && j < n && buf[j] == 0x28 {
                var k = j + 1
                var parenDepth = 1
                while k < n && parenDepth > 0 {
                    if buf[k] == 0x5C && k + 1 < n { k += 2; continue }
                    if buf[k] == 0x28 { parenDepth += 1 }
                    else if buf[k] == 0x29 { parenDepth -= 1 }
                    k += 1
                }
                if parenDepth == 0 {
                    i = k
                    continue
                }
            }
        }

        // Preserve `<https://...>` / `<http://...>` autolinks as explicit Markdown links
        if b == 0x3C && matchHTTP(i + 1) > 0 {
            var closeIdx = i + 1
            while closeIdx < n && buf[closeIdx] != 0x3E {
                closeIdx += 1
            }
            if closeIdx < n {
                var s = i + 1
                var e = closeIdx
                while s < e && (buf[s] == 0x20 || buf[s] == 0x09 || buf[s] == 0x0A || buf[s] == 0x0D) { s += 1 }
                while e > s && (buf[e - 1] == 0x20 || buf[e - 1] == 0x09 || buf[e - 1] == 0x0A || buf[e - 1] == 0x0D) { e -= 1 }
                var hasSpaceOrNL = false
                var p = s
                while p < e {
                    if buf[p] == 0x20 || buf[p] == 0x0A { hasSpaceOrNL = true; break }
                    p += 1
                }
                if !hasSpaceOrNL && s < e {
                    flushRangeToOut(i)
                    out.append(0x5B)
                    out.append(contentsOf: buf[s..<e])
                    out.append(0x5D)
                    out.append(0x28)
                    out.append(contentsOf: buf[s..<e])
                    out.append(0x29)
                    copiedUpTo = closeIdx + 1
                    i = closeIdx + 1
                    continue
                }
            }
        }

        // Detect bare http://, https://, or www. URL at word boundary
        let isHTTP = matchHTTP(i) > 0
        let isWWW = !isHTTP && matchWWW(i)
        if (isHTTP || isWWW) && (i == 0 || isASCIIWordBoundaryPrev(i - 1)) {
            var end = i
            var openParens = 0
            var closeParens = 0
            while end < n {
                let c = buf[end]
                if c <= 0x20 || c == 0x3C || c == 0x3E || c == 0x22 || c == 0x27 {
                    break
                }
                // UTF-8 lead byte >= 0xE3 corresponds exactly to Unicode scalar >= U+3000 (CJK & fullwidth punct)
                if c >= 0xE3 {
                    break
                }
                if c == 0xC2 && end + 1 < n && buf[end + 1] == 0xA0 {
                    break
                }
                if c == 0x28 { openParens += 1 }
                else if c == 0x29 { closeParens += 1 }
                end += 1
            }
            while end > i {
                let last = buf[end - 1]
                if isTrailingPunctByte(last) {
                    end -= 1
                } else if last == 0x29 && closeParens > openParens {
                    closeParens -= 1
                    end -= 1
                } else {
                    break
                }
            }
            if end - i > 4 {
                flushRangeToOut(i)
                out.append(0x5B)
                out.append(contentsOf: buf[i..<end])
                out.append(0x5D)
                out.append(0x28)
                if isWWW {
                    out.append(contentsOf: httpsPrefixBytes)
                }
                out.append(contentsOf: buf[i..<end])
                out.append(0x29)
                copiedUpTo = end
                i = end
                continue
            }
        }

        i += 1
    }

    guard didRewrite else { return original }
    if copiedUpTo < n {
        out.append(contentsOf: buf[copiedUpTo..<n])
    }
    return String(decoding: out, as: UTF8.self)
}

internal func autolinkBareURLs(_ raw: String) -> String {
    guard !raw.isEmpty else { return raw }
    if let fast = raw.utf8.withContiguousStorageIfAvailable({ autolinkBareURLsUTF8($0, original: raw) }) {
        return fast
    }
    var copy = raw
    return copy.withUTF8 { autolinkBareURLsUTF8($0, original: raw) }
}

private func buildAppKitInlineFromParsed(
    parsed: AttributedString?,
    raw: String,
    baseColor: Color,
    fontSize: CGFloat,
    accent: Color,
    isDark: Bool,
    defaultWeight: NSFont.Weight = .regular,
    lineSpacing: CGFloat = 6,
    strikethroughAll: Bool = false,
    highlightQuery: String = ""
) -> NSAttributedString {
    let nsBaseColor = NSColor(baseColor)
    let nsAccent = NSColor(accent)
    let para = NSMutableParagraphStyle()
    para.lineSpacing = lineSpacing
    para.lineBreakMode = .byWordWrapping

    let result = NSMutableAttributedString()
    if let parsed {
        for run in parsed.runs {
            let textSeg = String(parsed[run.range].characters)
            guard !textSeg.isEmpty else { continue }
            let intent = run.inlinePresentationIntent ?? []
            let normalizedLink = run.link.flatMap { MiloSafeURLRouter.normalizeLinkURL($0.absoluteString) }
            var attrs: [NSAttributedString.Key: Any] = [.paragraphStyle: para]
            if intent.contains(.code) {
                attrs[.font] = NSFont.monospacedSystemFont(ofSize: max(13, fontSize - 1), weight: .medium)
                attrs[.foregroundColor] = nsAccent
                attrs[.backgroundColor] = NSColor(baseColor.opacity(isDark ? 0.14 : 0.085))
                if let url = normalizedLink {
                    attrs[.link] = url
                    attrs[.underlineStyle] = NSUnderlineStyle.single.rawValue
                }
            } else {
                let isBold = intent.contains(.stronglyEmphasized)
                let isItalic = intent.contains(.emphasized)
                let weight: NSFont.Weight = isBold ? (defaultWeight == .bold ? .bold : .semibold) : (normalizedLink != nil ? .medium : defaultWeight)
                var font = NSFont.systemFont(ofSize: fontSize, weight: weight)
                if isItalic {
                    font = NSFontManager.shared.convert(font, toHaveTrait: .italicFontMask)
                }
                attrs[.font] = font
                if intent.contains(.strikethrough) || strikethroughAll {
                    attrs[.strikethroughStyle] = NSUnderlineStyle.single.rawValue
                }
                if let url = normalizedLink {
                    attrs[.link] = url
                    attrs[.foregroundColor] = nsAccent
                    attrs[.underlineStyle] = NSUnderlineStyle.single.rawValue
                } else {
                    attrs[.foregroundColor] = nsBaseColor
                }
            }
            result.append(NSAttributedString(string: textSeg, attributes: attrs))
        }
    } else {
        var attrs: [NSAttributedString.Key: Any] = [
            .font: NSFont.systemFont(ofSize: fontSize, weight: defaultWeight),
            .foregroundColor: nsBaseColor,
            .paragraphStyle: para
        ]
        if strikethroughAll {
            attrs[.strikethroughStyle] = NSUnderlineStyle.single.rawValue
        }
        result.append(NSAttributedString(string: raw, attributes: attrs))
    }

    if !highlightQuery.isEmpty {
        let fullStr = result.string as NSString
        var searchLoc = 0
        let bg = NSColor(accent.opacity(isDark ? 0.34 : 0.22))
        while searchLoc < fullStr.length {
            let found = fullStr.range(of: highlightQuery, options: .caseInsensitive, range: NSRange(location: searchLoc, length: fullStr.length - searchLoc))
            if found.location == NSNotFound || found.length == 0 { break }
            result.addAttribute(.backgroundColor, value: bg, range: found)
            searchLoc = found.location + found.length
        }
    }
    return result
}

private func cachedBuildStyledEntry(
    _ raw: String,
    baseColor: Color,
    fontSize: CGFloat,
    accent: Color,
    accentHex: String,
    isDark: Bool,
    defaultWeight: Font.Weight = .regular,
    strikethroughAll: Bool = false,
    highlightQuery: String?,
    allowCacheWrite: Bool = true
) -> CachedInlineEntry {
    let normalizedQuery = highlightQuery?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
    let isBoldBase = (defaultWeight == .bold || defaultWeight == .semibold)
    let key = InlineStyleCacheKey(
        raw: raw,
        baseColor: baseColor,
        accentHex: accentHex,
        fontSizeTenths: Int((fontSize * 10).rounded()),
        isDark: isDark,
        isBoldBase: isBoldBase,
        strikethroughAll: strikethroughAll,
        highlightQuery: normalizedQuery
    )
    if let hit = MarkdownRenderCache.shared.inline(key) {
        return hit
    }

    let prepared = autolinkBareURLs(raw)
    let parsed = (try? AttributedString(markdown: prepared, options: .init(interpretedSyntax: .inlineOnlyPreservingWhitespace)))

    var finalAttr = parsed ?? AttributedString(raw)
    var hasLinks = false
    if parsed != nil {
        for run in finalAttr.runs {
            let intent = run.inlinePresentationIntent ?? []
            let normalizedLink = run.link.flatMap { MiloSafeURLRouter.normalizeLinkURL($0.absoluteString) }
            if run.link != nil {
                finalAttr[run.range].link = normalizedLink
            }
            if normalizedLink != nil {
                hasLinks = true
            }
            if intent.contains(.code) {
                finalAttr[run.range].font = .system(size: max(13, fontSize - 1), weight: .medium, design: .monospaced)
                finalAttr[run.range].foregroundColor = accent
                finalAttr[run.range].backgroundColor = baseColor.opacity(isDark ? 0.14 : 0.085)
                if normalizedLink != nil {
                    finalAttr[run.range].underlineStyle = .single
                }
            } else {
                let isBold = intent.contains(.stronglyEmphasized)
                let isItalic = intent.contains(.emphasized)
                let weight: Font.Weight = isBold ? (defaultWeight == .bold ? .bold : .semibold) : (normalizedLink != nil ? .medium : defaultWeight)
                var font: Font = .system(size: fontSize, weight: weight)
                if isItalic {
                    font = font.italic()
                }
                finalAttr[run.range].font = font
                if intent.contains(.strikethrough) {
                    finalAttr[run.range].strikethroughStyle = .single
                }
                if normalizedLink != nil {
                    finalAttr[run.range].foregroundColor = accent
                    finalAttr[run.range].underlineStyle = .single
                } else {
                    finalAttr[run.range].foregroundColor = baseColor
                }
            }
        }
    } else {
        finalAttr.font = .system(size: fontSize, weight: defaultWeight)
        finalAttr.foregroundColor = baseColor
    }

    if !normalizedQuery.isEmpty {
        var searchStart = finalAttr.startIndex
        while searchStart < finalAttr.endIndex,
              let range = finalAttr[searchStart..<finalAttr.endIndex].range(of: normalizedQuery, options: .caseInsensitive) {
            finalAttr[range].backgroundColor = accent.opacity(isDark ? 0.34 : 0.22)
            searchStart = range.upperBound
        }
    }

    let nsWeight: NSFont.Weight = defaultWeight == .bold ? .bold : (defaultWeight == .semibold ? .semibold : .regular)
    let appKitAttr: NSAttributedString? = hasLinks ? buildAppKitInlineFromParsed(
        parsed: parsed,
        raw: raw,
        baseColor: baseColor,
        fontSize: fontSize,
        accent: accent,
        isDark: isDark,
        defaultWeight: nsWeight,
        strikethroughAll: strikethroughAll,
        highlightQuery: normalizedQuery
    ) : nil

    let entry = CachedInlineEntry(swiftAttr: finalAttr, hasLinks: hasLinks, appKitAttr: appKitAttr)
    if allowCacheWrite {
        MarkdownRenderCache.shared.setInline(key, value: entry)
    }
    return entry
}

private func cachedBuildStyledAttributedString(
    _ raw: String,
    baseColor: Color,
    fontSize: CGFloat,
    accent: Color,
    accentHex: String,
    isDark: Bool,
    defaultWeight: Font.Weight = .regular,
    highlightQuery: String?,
    allowCacheWrite: Bool = true
) -> AttributedString {
    cachedBuildStyledEntry(
        raw,
        baseColor: baseColor,
        fontSize: fontSize,
        accent: accent,
        accentHex: accentHex,
        isDark: isDark,
        defaultWeight: defaultWeight,
        highlightQuery: highlightQuery,
        allowCacheWrite: allowCacheWrite
    ).swiftAttr
}

private func cachedBuildProseRunEntry(
    items: [ProseItem],
    baseColor: Color,
    bodySize: CGFloat,
    accent: Color,
    accentHex: String,
    isDark: Bool,
    highlightQuery: String?,
    allowCacheWrite: Bool = true
) -> CachedProseEntry {
    let normalizedQuery = highlightQuery?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
    let key = ProseRunCacheKey(
        items: items,
        baseColor: baseColor,
        accentHex: accentHex,
        bodySizeTenths: Int((bodySize * 10).rounded()),
        isDark: isDark,
        highlightQuery: normalizedQuery
    )
    if let hit = MarkdownRenderCache.shared.prose(key) {
        return hit
    }

    var combined = AttributedString()
    var itemEntries: [CachedInlineEntry] = []
    itemEntries.reserveCapacity(items.count)
    var totalChars = 0
    var anyLinks = false
    var prevWasList = false
    let lastItemIndex = items.count - 1
    for (idx, item) in items.enumerated() {
        let itemAllowWrite = allowCacheWrite || idx < lastItemIndex
        let curIsList: Bool
        if case .listItem = item { curIsList = true } else { curIsList = false }
        if idx > 0 {
            let sepStr = (prevWasList && curIsList) ? "\n" : "\n\n"
            var sep = AttributedString(sepStr)
            sep.font = .system(size: max(13, bodySize - 1))
            combined.append(sep)
            totalChars += sepStr.utf8.count
        }
        switch item {
        case .heading(let level, let text):
            totalChars += text.utf8.count
            let hFont = markdownHeadingFontSize(level: level, bodySize: bodySize)
            let hWeight: Font.Weight = level <= 2 ? .bold : .semibold
            let e = cachedBuildStyledEntry(
                text,
                baseColor: baseColor,
                fontSize: hFont,
                accent: accent,
                accentHex: accentHex,
                isDark: isDark,
                defaultWeight: hWeight,
                highlightQuery: highlightQuery,
                allowCacheWrite: itemAllowWrite
            )
            if e.hasLinks { anyLinks = true }
            itemEntries.append(e)
            combined.append(e.swiftAttr)
        case .paragraph(let text):
            totalChars += text.utf8.count
            let e = cachedBuildStyledEntry(
                text,
                baseColor: baseColor,
                fontSize: bodySize,
                accent: accent,
                accentHex: accentHex,
                isDark: isDark,
                defaultWeight: .regular,
                highlightQuery: highlightQuery,
                allowCacheWrite: itemAllowWrite
            )
            if e.hasLinks { anyLinks = true }
            itemEntries.append(e)
            combined.append(e.swiftAttr)
        case .listItem(let bullet, let text, let indent):
            let indentPad = indent > 0 ? String(repeating: "    ", count: indent) : ""
            totalChars += indentPad.utf8.count + bullet.utf8.count + text.utf8.count + 2
            var bulletAttr = AttributedString("\(indentPad)\(bullet)  ")
            bulletAttr.font = .system(size: bodySize, weight: .medium)
            bulletAttr.foregroundColor = baseColor.opacity(0.76)
            combined.append(bulletAttr)
            let e = cachedBuildStyledEntry(
                text,
                baseColor: baseColor,
                fontSize: bodySize,
                accent: accent,
                accentHex: accentHex,
                isDark: isDark,
                defaultWeight: .regular,
                highlightQuery: highlightQuery,
                allowCacheWrite: itemAllowWrite
            )
            if e.hasLinks { anyLinks = true }
            itemEntries.append(e)
            combined.append(e.swiftAttr)
        }
        prevWasList = curIsList
    }

    let appKitCombined: NSAttributedString?
    if anyLinks {
        let nsCombined = NSMutableAttributedString()
        let para = NSMutableParagraphStyle()
        para.lineSpacing = 6
        para.lineBreakMode = .byWordWrapping
        var nsPrevWasList = false
        for (idx, item) in items.enumerated() {
            let curIsList: Bool
            if case .listItem = item { curIsList = true } else { curIsList = false }
            if idx > 0 {
                let sepStr = (nsPrevWasList && curIsList) ? "\n" : "\n\n"
                nsCombined.append(NSAttributedString(string: sepStr, attributes: [
                    .font: NSFont.systemFont(ofSize: max(13, bodySize - 1)),
                    .paragraphStyle: para
                ]))
            }
            let cachedItemNS = itemEntries[idx].appKitAttr
            switch item {
            case .heading(let level, let text):
                if let cachedItemNS {
                    nsCombined.append(cachedItemNS)
                } else {
                    let hFont = markdownHeadingFontSize(level: level, bodySize: bodySize)
                    let hWeight: NSFont.Weight = level <= 2 ? .bold : .semibold
                    nsCombined.append(buildAppKitInlineFromParsed(
                        parsed: itemEntries[idx].swiftAttr,
                        raw: text,
                        baseColor: baseColor,
                        fontSize: hFont,
                        accent: accent,
                        isDark: isDark,
                        defaultWeight: hWeight,
                        highlightQuery: normalizedQuery
                    ))
                }
            case .paragraph(let text):
                if let cachedItemNS {
                    nsCombined.append(cachedItemNS)
                } else {
                    nsCombined.append(buildAppKitInlineFromParsed(
                        parsed: itemEntries[idx].swiftAttr,
                        raw: text,
                        baseColor: baseColor,
                        fontSize: bodySize,
                        accent: accent,
                        isDark: isDark,
                        defaultWeight: .regular,
                        highlightQuery: normalizedQuery
                    ))
                }
            case .listItem(let bullet, let text, let indent):
                let indentPad = indent > 0 ? String(repeating: "    ", count: indent) : ""
                nsCombined.append(NSAttributedString(string: "\(indentPad)\(bullet)  ", attributes: [
                    .font: NSFont.systemFont(ofSize: bodySize, weight: .medium),
                    .foregroundColor: NSColor(baseColor.opacity(0.76)),
                    .paragraphStyle: para
                ]))
                if let cachedItemNS {
                    nsCombined.append(cachedItemNS)
                } else {
                    nsCombined.append(buildAppKitInlineFromParsed(
                        parsed: itemEntries[idx].swiftAttr,
                        raw: text,
                        baseColor: baseColor,
                        fontSize: bodySize,
                        accent: accent,
                        isDark: isDark,
                        defaultWeight: .regular,
                        highlightQuery: normalizedQuery
                    ))
                }
            }
            nsPrevWasList = curIsList
        }
        appKitCombined = nsCombined
    } else {
        appKitCombined = nil
    }

    let result = CachedProseEntry(swiftAttr: combined, hasLinks: anyLinks, appKitAttr: appKitCombined)
    if allowCacheWrite && totalChars <= 32_768 {
        MarkdownRenderCache.shared.setProse(key, value: result)
    }
    return result
}

private func buildStyledText(
    _ raw: String,
    baseColor: Color,
    fontSize: CGFloat,
    accent: Color,
    accentHex: String,
    isDark: Bool,
    highlightQuery: String?
) -> Text {
    Text(
        cachedBuildStyledAttributedString(
            raw,
            baseColor: baseColor,
            fontSize: fontSize,
            accent: accent,
            accentHex: accentHex,
            isDark: isDark,
            highlightQuery: highlightQuery
        )
    )
}

private struct CachedMarkdownBlockEntry: @unchecked Sendable {
    let blocks: [MarkdownBlock]
    let units: [MarkdownRenderUnit]
    let hasInlineMedia: Bool

    init(blocks: [MarkdownBlock]) {
        self.blocks = blocks
        self.units = groupBlocksIntoRenderUnits(blocks)
        self.hasInlineMedia = blocks.contains { $0.kind == .media }
    }
}

private final class MarkdownBlockCache: @unchecked Sendable {
    static let shared = MarkdownBlockCache()
    private let lock = NSLock()
    private var entries: [String: CachedMarkdownBlockEntry] = [:]
    private var fifoOrder: [String] = []
    private let maxEntries = 128

    func get(_ key: String) -> CachedMarkdownBlockEntry? {
        lock.withLock { entries[key] }
    }

    func set(_ key: String, entry: CachedMarkdownBlockEntry) {
        guard key.utf8.count <= 131_072 else { return }
        lock.withLock {
            if entries[key] == nil {
                fifoOrder.append(key)
                if fifoOrder.count > maxEntries {
                    let evicted = fifoOrder.removeFirst()
                    entries.removeValue(forKey: evicted)
                }
            }
            entries[key] = entry
        }
    }
}

private func findLastStableBlockSplit(_ raw: String) -> String.Index? {
    guard raw.utf8.count > 360 else { return nil }
    var inFence = false
    var lastSplit: String.Index? = nil
    var idx = raw.startIndex
    while idx < raw.endIndex {
        let lineEnd = raw[idx...].firstIndex(of: "\n") ?? raw.endIndex
        let line = raw[idx..<lineEnd]
        let trimmed = line.trimmingCharacters(in: .whitespaces)
        if trimmed.hasPrefix("```") {
            inFence.toggle()
        } else if !inFence && trimmed.isEmpty && lineEnd < raw.endIndex {
            lastSplit = raw.index(after: lineEnd)
        }
        if lineEnd == raw.endIndex { break }
        idx = raw.index(after: lineEnd)
    }
    return lastSplit
}

private func cachedParseMarkdownEntry(_ raw: String, allowCacheWrite: Bool = true) -> CachedMarkdownBlockEntry {
    if let exact = MarkdownBlockCache.shared.get(raw) {
        return exact
    }
    if let splitIdx = findLastStableBlockSplit(raw), splitIdx > raw.startIndex, splitIdx < raw.endIndex {
        let prefixStr = String(raw[..<splitIdx])
        let tailStr = String(raw[splitIdx...])
        let prefixBlocks: [MarkdownBlock]
        if let cachedPrefix = MarkdownBlockCache.shared.get(prefixStr) {
            prefixBlocks = cachedPrefix.blocks
        } else {
            let parsedPrefix = parseMarkdownBlocks(prefixStr)
            MarkdownBlockCache.shared.set(prefixStr, entry: CachedMarkdownBlockEntry(blocks: parsedPrefix))
            prefixBlocks = parsedPrefix
        }
        let tailBlocks = parseMarkdownBlocks(tailStr)
        let baseOffset = (prefixBlocks.last?.id ?? 0) + 1
        var combined = prefixBlocks
        combined.reserveCapacity(prefixBlocks.count + tailBlocks.count)
        for (offsetIdx, blk) in tailBlocks.enumerated() {
            let nid = baseOffset + offsetIdx
            switch blk {
            case .heading(_, let level, let text): combined.append(.heading(id: nid, level: level, text: text))
            case .paragraph(_, let text): combined.append(.paragraph(id: nid, text: text))
            case .listItem(_, let bullet, let text, let indent): combined.append(.listItem(id: nid, bullet: bullet, text: text, indent: indent))
            case .checklist(_, let checked, let text, let indent): combined.append(.checklist(id: nid, checked: checked, text: text, indent: indent))
            case .quote(_, let text): combined.append(.quote(id: nid, text: text))
            case .code(_, let language, let code): combined.append(.code(id: nid, language: language, code: code))
            case .table(_, let headers, let rows): combined.append(.table(id: nid, headers: headers, rows: rows))
            case .divider: combined.append(.divider(id: nid))
            case .media(_, let alt, let target): combined.append(.media(id: nid, alt: alt, target: target))
            }
        }
        let entry = CachedMarkdownBlockEntry(blocks: combined)
        if allowCacheWrite {
            MarkdownBlockCache.shared.set(raw, entry: entry)
        }
        return entry
    }
    let entry = CachedMarkdownBlockEntry(blocks: parseMarkdownBlocks(raw))
    if allowCacheWrite {
        MarkdownBlockCache.shared.set(raw, entry: entry)
    }
    return entry
}

private func cachedParseMarkdownBlocks(_ raw: String, allowCacheWrite: Bool = true) -> [MarkdownBlock] {
    cachedParseMarkdownEntry(raw, allowCacheWrite: allowCacheWrite).blocks
}

private let codeHighlightKeywords: Set<String> = [
    "func", "let", "var", "struct", "class", "enum", "protocol", "extension", "import",
    "return", "if", "else", "guard", "for", "while", "switch", "case", "default",
    "public", "private", "internal", "fileprivate", "open", "static", "final",
    "async", "await", "throws", "throw", "try", "catch", "defer", "do", "in",
    "const", "def", "from", "export", "interface", "type", "package", "go", "range",
    "select", "chan", "map", "nil", "null", "true", "false", "None", "True", "False",
    "function", "new", "this", "self", "super", "override", "mutating", "fn", "pub", "impl", "match", "val", "fun"
]

private let hashCommentLanguages: Set<String> = [
    "py", "python", "sh", "bash", "zsh", "shell", "yaml", "yml", "toml",
    "rb", "ruby", "perl", "pl", "r", "dockerfile", "makefile", "ini", "conf", "env", "awk", "ps1", "powershell"
]

/// Single-pass lexical highlighter: comments & string literals are consumed atomically so keywords/numbers inside them are never recolored.
private func highlightCodeAttributed(
    _ code: String,
    language: String? = nil,
    defaultColor: Color,
    fontSize: CGFloat
) -> AttributedString {
    var attr = AttributedString(code)
    attr.font = .system(size: fontSize, design: .monospaced)
    attr.foregroundColor = defaultColor

    guard code.utf8.count <= 24_576 else {
        return attr
    }

    let commentColor = Color(hex: "#7F8C98")
    let stringColor = Color(hex: "#98C379")
    let keywordColor = Color(hex: "#C678DD")
    let numberColor = Color(hex: "#D19A66")

    let normalizedLang = (language ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    let allowHashComments = hashCommentLanguages.contains(normalizedLang)

    func paint(_ start: String.Index, _ end: String.Index, color: Color) {
        guard let aStart = AttributedString.Index(start, within: attr),
              let aEnd = AttributedString.Index(end, within: attr),
              aStart < aEnd else { return }
        attr[aStart..<aEnd].foregroundColor = color
    }

    var idx = code.startIndex
    let endIdx = code.endIndex
    while idx < endIdx {
        let ch = code[idx]

        // Line comment: // ...
        if ch == "/", let next = code.index(idx, offsetBy: 1, limitedBy: endIdx), next < endIdx {
            let nextCh = code[next]
            if nextCh == "/" {
                let start = idx
                while idx < endIdx && code[idx] != "\n" {
                    idx = code.index(after: idx)
                }
                paint(start, idx, color: commentColor)
                continue
            }
            // Block comment: /* ... */
            if nextCh == "*" {
                let start = idx
                idx = code.index(after: next)
                while idx < endIdx {
                    if code[idx] == "*",
                       let after = code.index(idx, offsetBy: 1, limitedBy: endIdx),
                       after < endIdx,
                       code[after] == "/" {
                        idx = code.index(after: after)
                        break
                    }
                    idx = code.index(after: idx)
                }
                paint(start, idx, color: commentColor)
                continue
            }
        }

        // Hash line comment for Python/Shell/YAML/etc. (never CSS hex colors or C/Swift directives)
        if ch == "#" && allowHashComments {
            let start = idx
            while idx < endIdx && code[idx] != "\n" {
                idx = code.index(after: idx)
            }
            paint(start, idx, color: commentColor)
            continue
        }

        // String literal: "..." or '...'
        if ch == "\"" || ch == "'" {
            let quote = ch
            let start = idx
            idx = code.index(after: idx)
            while idx < endIdx {
                let c = code[idx]
                if c == "\\" {
                    idx = code.index(after: idx)
                    if idx < endIdx { idx = code.index(after: idx) }
                    continue
                }
                if c == quote {
                    idx = code.index(after: idx)
                    break
                }
                if c == "\n" {
                    break
                }
                idx = code.index(after: idx)
            }
            paint(start, idx, color: stringColor)
            continue
        }

        // Identifier / keyword
        if ch.isASCII && (ch.isLetter || ch == "_") {
            let start = idx
            idx = code.index(after: idx)
            while idx < endIdx {
                let c = code[idx]
                if c.isASCII && (c.isLetter || c.isNumber || c == "_") {
                    idx = code.index(after: idx)
                } else {
                    break
                }
            }
            let token = String(code[start..<idx])
            if codeHighlightKeywords.contains(token) {
                paint(start, idx, color: keywordColor)
            }
            continue
        }

        // Numeric literal
        if ch.isASCII && ch.isNumber {
            let start = idx
            idx = code.index(after: idx)
            var seenDot = false
            while idx < endIdx {
                let c = code[idx]
                if c.isASCII && c.isNumber {
                    idx = code.index(after: idx)
                } else if c == "." && !seenDot,
                          let next = code.index(idx, offsetBy: 1, limitedBy: endIdx),
                          next < endIdx,
                          code[next].isASCII && code[next].isNumber {
                    seenDot = true
                    idx = code.index(after: idx)
                } else {
                    break
                }
            }
            paint(start, idx, color: numberColor)
            continue
        }

        idx = code.index(after: idx)
    }

    return attr
}

private func cachedHighlightedCode(
    _ code: String,
    language: String? = nil,
    defaultColor: Color,
    fontSize: CGFloat,
    isDark: Bool,
    allowCacheWrite: Bool = true
) -> CachedCodeEntry {
    let key = CodeHighlightCacheKey(
        code: code,
        language: (language ?? "").lowercased(),
        defaultColor: defaultColor,
        fontSizeTenths: Int((fontSize * 10).rounded()),
        isDark: isDark
    )
    if let hit = MarkdownRenderCache.shared.code(key) {
        return hit
    }
    let entry = CachedCodeEntry(
        highlighted: highlightCodeAttributed(code, language: language, defaultColor: defaultColor, fontSize: fontSize),
        lineCount: countLinesFast(code)
    )
    if allowCacheWrite {
        MarkdownRenderCache.shared.setCode(key, value: entry)
    }
    return entry
}

private final class MiloLinkNSTextView: NSTextView {
    override func scrollWheel(with event: NSEvent) {
        nextResponder?.scrollWheel(with: event)
    }

    override func resetCursorRects() {
        super.resetCursorRects()
        guard let storage = textStorage, let lm = layoutManager, let tc = textContainer else { return }
        let fullRange = NSRange(location: 0, length: storage.length)
        storage.enumerateAttribute(.link, in: fullRange) { val, range, _ in
            guard val != nil else { return }
            let glyphRange = lm.glyphRange(forCharacterRange: range, actualCharacterRange: nil)
            lm.enumerateEnclosingRects(forGlyphRange: glyphRange, withinSelectedGlyphRange: NSRange(location: NSNotFound, length: 0), in: tc) { rect, _ in
                self.addCursorRect(rect, cursor: .pointingHand)
            }
        }
    }
}

private struct MiloSelectableLinkTextView: NSViewRepresentable {
    let attributed: NSAttributedString
    let accent: Color
    let onOpenURL: (URL) -> Void

    final class Coordinator: NSObject, NSTextViewDelegate {
        var onOpenURL: (URL) -> Void
        var lastRendered: NSAttributedString?

        init(onOpenURL: @escaping (URL) -> Void) {
            self.onOpenURL = onOpenURL
        }

        func textView(_ textView: NSTextView, clickedOnLink link: Any, at charIndex: Int) -> Bool {
            let urlOpt: URL?
            if let u = link as? URL {
                urlOpt = u
            } else if let s = link as? String {
                urlOpt = MiloSafeURLRouter.normalizeLinkURL(s) ?? URL(string: s)
            } else {
                urlOpt = nil
            }
            guard let url = urlOpt else { return false }
            onOpenURL(url)
            return true
        }
    }

    func makeCoordinator() -> Coordinator {
        Coordinator(onOpenURL: onOpenURL)
    }

    func makeNSView(context: Context) -> MiloLinkNSTextView {
        let tv = MiloLinkNSTextView(frame: .zero)
        // Initialize TextKit 1 layoutManager upfront so textContainer configuration is never reset mid-layout.
        _ = tv.layoutManager
        tv.isEditable = false
        tv.isSelectable = true
        tv.drawsBackground = false
        tv.isRichText = true
        tv.importsGraphics = false
        tv.isAutomaticLinkDetectionEnabled = false
        tv.isAutomaticDataDetectionEnabled = false
        tv.textContainerInset = .zero
        tv.textContainer?.lineFragmentPadding = 0
        tv.textContainer?.widthTracksTextView = true
        tv.isVerticallyResizable = false
        tv.isHorizontallyResizable = false
        tv.delegate = context.coordinator
        tv.linkTextAttributes = [
            .foregroundColor: NSColor(accent),
            .underlineStyle: NSUnderlineStyle.single.rawValue,
            .cursor: NSCursor.pointingHand
        ]
        tv.textStorage?.setAttributedString(attributed)
        context.coordinator.lastRendered = attributed
        return tv
    }

    func updateNSView(_ nsView: MiloLinkNSTextView, context: Context) {
        context.coordinator.onOpenURL = onOpenURL
        nsView.linkTextAttributes = [
            .foregroundColor: NSColor(accent),
            .underlineStyle: NSUnderlineStyle.single.rawValue,
            .cursor: NSCursor.pointingHand
        ]
        if context.coordinator.lastRendered !== attributed && context.coordinator.lastRendered?.isEqual(to: attributed) != true {
            nsView.textStorage?.setAttributedString(attributed)
            context.coordinator.lastRendered = attributed
            nsView.window?.invalidateCursorRects(for: nsView)
        }
    }

    func sizeThatFits(_ proposal: ProposedViewSize, nsView: MiloLinkNSTextView, context: Context) -> CGSize? {
        let targetWidth = max(40, proposal.width ?? 560)
        guard let tc = nsView.textContainer, let lm = nsView.layoutManager else { return nil }
        let prevTracks = tc.widthTracksTextView
        tc.widthTracksTextView = false
        tc.containerSize = NSSize(width: targetWidth, height: .greatestFiniteMagnitude)
        lm.ensureLayout(for: tc)
        let used = lm.usedRect(for: tc)
        // With isHorizontallyResizable == false, NSLayoutManager.usedRect(for:) expands width to
        // containerSize.width; measure tight line-fragment glyph bounds so short user bubbles stay compact.
        var maxLineWidth: CGFloat = 0
        let glyphRange = lm.glyphRange(for: tc)
        lm.enumerateLineFragments(forGlyphRange: glyphRange) { _, lineUsedRect, _, _, _ in
            if lineUsedRect.maxX > maxLineWidth {
                maxLineWidth = lineUsedRect.maxX
            }
        }
        let fittedWidth = min(targetWidth, max(18, ceil(maxLineWidth > 0 ? maxLineWidth : used.width) + 1))
        tc.containerSize = NSSize(width: fittedWidth, height: .greatestFiniteMagnitude)
        tc.widthTracksTextView = prevTracks
        return CGSize(width: fittedWidth, height: max(18, ceil(used.height)))
    }
}

private extension View {
    @ViewBuilder
    func miloSelectable(_ enabled: Bool) -> some View {
        if enabled {
            self.textSelection(.enabled)
        } else {
            self
        }
    }
}

private struct CodeBlockView: View {
    @Environment(\.miloPalette) private var palette
    let code: String
    let language: String?
    let wrap: Bool
    let fontScale: ChatFontScale
    let isDark: Bool
    let selectionEnabled: Bool
    let allowCacheWrite: Bool
    let onCopy: ((String) -> Void)?

    @State private var copied = false
    @State private var resetTask: Task<Void, Never>?

    private var codeFontSize: CGFloat {
        switch fontScale {
        case .COMPACT: return MiloTypography.xs
        case .STANDARD: return MiloTypography.mono
        case .LARGE: return MiloTypography.base
        }
    }

    var body: some View {
        let codeEntry = cachedHighlightedCode(
            code,
            language: language,
            defaultColor: palette.codeText,
            fontSize: codeFontSize,
            isDark: isDark,
            allowCacheWrite: allowCacheWrite
        )
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 8) {
                Text(language ?? "code")
                    .font(.system(size: MiloTypography.sm, weight: .medium, design: .monospaced))
                    .foregroundStyle(Color(hex: "#B4B4B4"))
                Spacer()
                Button {
                    NSPasteboard.general.clearContents()
                    NSPasteboard.general.setString(code, forType: .string)
                    onCopy?(code)
                    copied = true
                    resetTask?.cancel()
                    resetTask = Task { @MainActor in
                        try? await Task.sleep(for: .seconds(1.5))
                        guard !Task.isCancelled else { return }
                        copied = false
                    }
                } label: {
                    HStack(spacing: 5) {
                        MiloIconView(copied ? .CHECK : .COPY, size: 14)
                        Text(copied ? L("已复制", "Copied") : L("复制", "Copy"))
                            .font(.system(size: MiloTypography.sm, weight: .medium))
                    }
                    .foregroundStyle(copied ? palette.heroAccent : Color(hex: "#ECECEC"))
                    .padding(.horizontal, 10)
                    .padding(.vertical, 4)
                    .background(Color.white.opacity(0.08), in: RoundedRectangle(cornerRadius: MiloRadius.xs, style: .circular))
                }
                .buttonStyle(.miloPlain)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
            .overlay(alignment: .bottom) {
                Rectangle().fill(Color.white.opacity(0.08)).frame(height: 1)
            }

            Group {
                if wrap {
                    Text(codeEntry.highlighted)
                        .lineSpacing(3)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .fixedSize(horizontal: false, vertical: true)
                        .miloSelectable(selectionEnabled)
                } else {
                    ScrollView(.horizontal, showsIndicators: true) {
                        Text(codeEntry.highlighted)
                            .lineSpacing(3)
                            .fixedSize(horizontal: true, vertical: true)
                            .miloSelectable(selectionEnabled)
                    }
                }
            }
            .padding(14)
        }
        .background(palette.codeBg, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
        .overlay(
            RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular)
                .stroke(Color.white.opacity(0.08), lineWidth: 1)
        )
        .onDisappear {
            resetTask?.cancel()
            resetTask = nil
        }
    }
}

public struct MarkdownContentView: View, Equatable {
    @Environment(\.miloPalette) private var palette
    @Environment(\.openURL) private var openURL
    public let text: String
    public let extraCodeSnippet: String?
    public let extraCodeLanguage: String?
    public let highlightQuery: String?
    public let codeWordWrap: Bool
    public let fontScale: ChatFontScale
    public let textColorOverride: Color?
    public let accentOverride: Color?
    public let accentHex: String?
    public let isDark: Bool?
    public let selectionEnabled: Bool
    public let isStreaming: Bool
    public let onCopyCode: ((String) -> Void)?

    public init(
        text: String,
        extraCodeSnippet: String? = nil,
        extraCodeLanguage: String? = nil,
        highlightQuery: String? = nil,
        codeWordWrap: Bool = true,
        fontScale: ChatFontScale = .STANDARD,
        textColorOverride: Color? = nil,
        accentOverride: Color? = nil,
        accentHex: String? = nil,
        isDark: Bool? = nil,
        selectionEnabled: Bool = true,
        isStreaming: Bool = false,
        onCopyCode: ((String) -> Void)? = nil
    ) {
        self.text = text
        self.extraCodeSnippet = extraCodeSnippet
        self.extraCodeLanguage = extraCodeLanguage
        self.highlightQuery = highlightQuery
        self.codeWordWrap = codeWordWrap
        self.fontScale = fontScale
        self.textColorOverride = textColorOverride
        self.accentOverride = accentOverride
        self.accentHex = accentHex
        self.isDark = isDark
        self.selectionEnabled = selectionEnabled
        self.isStreaming = isStreaming
        self.onCopyCode = onCopyCode
    }

    public nonisolated static func == (lhs: MarkdownContentView, rhs: MarkdownContentView) -> Bool {
        lhs.text == rhs.text
            && lhs.extraCodeSnippet == rhs.extraCodeSnippet
            && lhs.extraCodeLanguage == rhs.extraCodeLanguage
            && lhs.highlightQuery == rhs.highlightQuery
            && lhs.codeWordWrap == rhs.codeWordWrap
            && lhs.fontScale == rhs.fontScale
            && lhs.textColorOverride == rhs.textColorOverride
            && lhs.accentOverride == rhs.accentOverride
            && lhs.accentHex == rhs.accentHex
            && lhs.isDark == rhs.isDark
            && lhs.selectionEnabled == rhs.selectionEnabled
            && lhs.isStreaming == rhs.isStreaming
    }

    @ViewBuilder
    private func markdownTableGrid(
        headers: [String],
        rows: [[String]],
        bodySize: CGFloat,
        effectiveAccent: Color,
        effectiveAccentHex: String,
        effectiveDark: Bool
    ) -> some View {
        let surfaceAccent = palette.accent
        let surfaceAccentHex = palette.accentHex
        let colCount = max(headers.count, rows.map(\.count).max() ?? 0)
        let compactFit = colCount <= 3
        let cellFontSize = max(MiloTypography.sm, bodySize - 1)

        Grid(alignment: .topLeading, horizontalSpacing: 0, verticalSpacing: 0) {
            GridRow {
                ForEach(0..<colCount, id: \.self) { cIdx in
                    let h = cIdx < headers.count ? headers[cIdx] : ""
                    buildStyledText(
                        h,
                        baseColor: palette.textPrimary,
                        fontSize: cellFontSize,
                        accent: surfaceAccent,
                        accentHex: surfaceAccentHex,
                        isDark: effectiveDark,
                        highlightQuery: highlightQuery
                    )
                    .fontWeight(.semibold)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
                    .frame(
                        minWidth: compactFit ? 72 : 112,
                        maxWidth: compactFit ? .infinity : 260,
                        alignment: .leading
                    )
                    if cIdx < colCount - 1 {
                        Rectangle()
                            .fill(palette.border)
                            .frame(width: 1)
                            .gridCellUnsizedAxes([.vertical])
                    }
                }
            }
            .background(palette.bgElevated)

            ForEach(Array(rows.enumerated()), id: \.offset) { rIdx, row in
                Rectangle()
                    .fill(palette.border)
                    .frame(height: 1)
                    .gridCellUnsizedAxes([.horizontal])
                GridRow {
                    ForEach(0..<colCount, id: \.self) { cIdx in
                        let cell = cIdx < row.count ? row[cIdx] : ""
                        buildStyledText(
                            cell,
                            baseColor: palette.textSecondary,
                            fontSize: cellFontSize,
                            accent: surfaceAccent,
                            accentHex: surfaceAccentHex,
                            isDark: effectiveDark,
                            highlightQuery: highlightQuery
                        )
                        .padding(.horizontal, 12)
                        .padding(.vertical, 8)
                        .frame(
                            minWidth: compactFit ? 72 : 112,
                            maxWidth: compactFit ? .infinity : 260,
                            alignment: .leading
                        )
                        if cIdx < colCount - 1 {
                            Rectangle()
                                .fill(palette.border)
                                .frame(width: 1)
                                .gridCellUnsizedAxes([.vertical])
                        }
                    }
                }
                .background(rIdx % 2 == 1 ? palette.bgElevated.opacity(0.45) : palette.bgSurface.opacity(0.55))
            }
        }
        .frame(maxWidth: compactFit ? .infinity : nil, alignment: .leading)
        .clipShape(RoundedRectangle(cornerRadius: 10, style: .circular))
        .overlay(
            RoundedRectangle(cornerRadius: 10, style: .circular)
                .stroke(palette.border, lineWidth: 1)
        )
    }

    public var body: some View {
        let effectiveDark = isDark ?? palette.isDark
        let baseColor = textColorOverride ?? palette.textPrimary
        let effectiveAccent = accentOverride ?? palette.accent
        let effectiveAccentHex = accentHex ?? palette.accentHex
        let bodySize = MiloTypography.chat(fontScale)
        let parsedEntry = cachedParseMarkdownEntry(text, allowCacheWrite: !isStreaming)
        let units = parsedEntry.units
        let lastUnitId = units.last?.id
        let siblingMediaAttachments: [ComposerAttachment] = parsedEntry.hasInlineMedia ? units.compactMap { unit in
            guard case .media(let mediaId, let alt, let target) = unit else { return nil }
            return MarkdownInlineMediaBlockView.makeAttachment(mediaId: mediaId, alt: alt, target: target)
        } : []

        VStack(alignment: .leading, spacing: 10) {
            ForEach(units) { unit in
                let allowUnitCacheWrite = !(isStreaming && unit.id == lastUnitId)
                switch unit {
                case .proseRun(_, let items):
                    let proseEntry = cachedBuildProseRunEntry(
                        items: items,
                        baseColor: baseColor,
                        bodySize: bodySize,
                        accent: effectiveAccent,
                        accentHex: effectiveAccentHex,
                        isDark: effectiveDark,
                        highlightQuery: highlightQuery,
                        allowCacheWrite: allowUnitCacheWrite
                    )
                    if proseEntry.hasLinks, let nsAttr = proseEntry.appKitAttr {
                        MiloSelectableLinkTextView(
                            attributed: nsAttr,
                            accent: effectiveAccent,
                            onOpenURL: { url in openURL(url) }
                        )
                    } else {
                        Text(proseEntry.swiftAttr)
                            .lineSpacing(5)
                            .miloSelectable(selectionEnabled)
                    }

                case .listItem(_, let bullet, let itemText, let indent):
                    let entry = cachedBuildStyledEntry(
                        itemText,
                        baseColor: baseColor,
                        fontSize: bodySize,
                        accent: effectiveAccent,
                        accentHex: effectiveAccentHex,
                        isDark: effectiveDark,
                        highlightQuery: highlightQuery,
                        allowCacheWrite: allowUnitCacheWrite
                    )
                    HStack(alignment: .top, spacing: 8) {
                        Text(bullet)
                            .font(.system(size: bodySize, weight: .medium))
                            .foregroundStyle(textColorOverride?.opacity(0.82) ?? palette.textSecondary)
                            .frame(minWidth: 20, alignment: .leading)
                        if entry.hasLinks, let nsAttr = entry.appKitAttr {
                            MiloSelectableLinkTextView(
                                attributed: nsAttr,
                                accent: effectiveAccent,
                                onOpenURL: { url in openURL(url) }
                            )
                        } else {
                            Text(entry.swiftAttr)
                                .lineSpacing(5)
                                .miloSelectable(selectionEnabled)
                        }
                    }
                    .padding(.leading, CGFloat(indent) * 16)

                case .checklist(_, let checked, let itemText, let indent):
                    let checkInk: Color = accentOverride != nil ? palette.userBubble : palette.onAccent
                    let uncheckedBorder: Color = accentOverride != nil ? baseColor.opacity(0.6) : palette.borderStrong
                    let checkedTextColor: Color = accentOverride != nil ? baseColor.opacity(0.72) : palette.textMuted
                    let itemBaseColor = checked ? checkedTextColor : baseColor
                    let entry = cachedBuildStyledEntry(
                        itemText,
                        baseColor: itemBaseColor,
                        fontSize: bodySize,
                        accent: effectiveAccent,
                        accentHex: effectiveAccentHex,
                        isDark: effectiveDark,
                        strikethroughAll: checked,
                        highlightQuery: highlightQuery,
                        allowCacheWrite: allowUnitCacheWrite
                    )
                    HStack(alignment: .top, spacing: 8) {
                        RoundedRectangle(cornerRadius: 4, style: .circular)
                            .fill(checked ? effectiveAccent : Color.clear)
                            .frame(width: 16, height: 16)
                            .overlay(
                                RoundedRectangle(cornerRadius: 4, style: .circular)
                                    .strokeBorder(checked ? effectiveAccent : uncheckedBorder, lineWidth: 1.4)
                            )
                            .overlay {
                                if checked {
                                    MiloIconView(.CHECK, size: 13)
                                        .foregroundStyle(checkInk)
                                        .scaleEffect(0.8)
                                }
                            }
                            .padding(.top, 2)
                        if entry.hasLinks, let nsAttr = entry.appKitAttr {
                            MiloSelectableLinkTextView(
                                attributed: nsAttr,
                                accent: effectiveAccent,
                                onOpenURL: { url in openURL(url) }
                            )
                        } else {
                            Text(entry.swiftAttr)
                                .strikethrough(checked, color: checkedTextColor)
                                .lineSpacing(5)
                                .miloSelectable(selectionEnabled)
                        }
                    }
                    .padding(.leading, CGFloat(indent) * 16)

                case .quote(_, let qText):
                    let hasOverride = textColorOverride != nil
                    let quoteTextColor = hasOverride ? baseColor.opacity(0.88) : palette.textSecondary
                    let quoteAccent = hasOverride ? effectiveAccent : palette.accent
                    let quoteAccentHex = hasOverride ? effectiveAccentHex : palette.accentHex
                    let quoteBg = hasOverride ? baseColor.opacity(0.08) : palette.bgElevated
                    let entry = cachedBuildStyledEntry(
                        qText,
                        baseColor: quoteTextColor,
                        fontSize: bodySize,
                        accent: quoteAccent,
                        accentHex: quoteAccentHex,
                        isDark: effectiveDark,
                        highlightQuery: highlightQuery,
                        allowCacheWrite: allowUnitCacheWrite
                    )
                    HStack(spacing: 0) {
                        Rectangle()
                            .fill(quoteAccent)
                            .frame(width: 3)
                        Group {
                            if entry.hasLinks, let nsAttr = entry.appKitAttr {
                                MiloSelectableLinkTextView(
                                    attributed: nsAttr,
                                    accent: quoteAccent,
                                    onOpenURL: { url in openURL(url) }
                                )
                            } else {
                                Text(entry.swiftAttr)
                                    .lineSpacing(5)
                                    .miloSelectable(selectionEnabled)
                            }
                        }
                        .padding(.horizontal, 12)
                        .padding(.vertical, 8)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(quoteBg, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                    .clipShape(RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))

                case .divider, .media:
                    MarkdownAuxUnitView(unit: unit, siblingMedia: siblingMediaAttachments)

                case .table(_, let headers, let rows):
                    let grid = markdownTableGrid(
                        headers: headers,
                        rows: rows,
                        bodySize: bodySize,
                        effectiveAccent: effectiveAccent,
                        effectiveAccentHex: effectiveAccentHex,
                        effectiveDark: effectiveDark
                    )
                    if headers.count <= 3 {
                        grid
                    } else {
                        ScrollView(.horizontal, showsIndicators: true) {
                            grid
                        }
                    }

                case .code(_, let lang, let code):
                    CodeBlockView(
                        code: code,
                        language: lang,
                        wrap: codeWordWrap,
                        fontScale: fontScale,
                        isDark: effectiveDark,
                        selectionEnabled: selectionEnabled,
                        allowCacheWrite: allowUnitCacheWrite,
                        onCopy: onCopyCode
                    )
                }
            }

            if let snippet = extraCodeSnippet, !snippet.isEmpty {
                CodeBlockView(
                    code: snippet,
                    language: extraCodeLanguage,
                    wrap: codeWordWrap,
                    fontScale: fontScale,
                    isDark: effectiveDark,
                    selectionEnabled: selectionEnabled,
                    allowCacheWrite: !isStreaming,
                    onCopy: onCopyCode
                )
            }
        }
    }
}

private struct MarkdownAuxUnitView: View {
    @Environment(\.miloPalette) private var palette
    let unit: MarkdownRenderUnit
    let siblingMedia: [ComposerAttachment]

    var body: some View {
        switch unit {
        case .media(let mediaId, let alt, let target):
            MarkdownInlineMediaBlockView(mediaId: mediaId, alt: alt, target: target, siblingMedia: siblingMedia)
        default:
            Rectangle()
                .fill(palette.border)
                .frame(height: 1)
                .padding(.vertical, 4)
        }
    }
}

private struct MarkdownInlineMediaBlockView: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.miloLanguage) private var language
    let mediaId: Int
    let alt: String
    let target: String
    let siblingMedia: [ComposerAttachment]

    @State private var showLightbox = false

    static func makeAttachment(mediaId: Int, alt: String, target: String) -> ComposerAttachment {
        let lower = target.lowercased()
        let pathOnly = lower.split(separator: "?").first.map(String.init) ?? lower
        let ext = (pathOnly as NSString).pathExtension
        let isVid = ["mp4", "mov", "m4v", "webm", "mkv", "avi", "3gp", "mpeg", "mpg"].contains(ext)
        let isImg = ["png", "jpg", "jpeg", "gif", "webp", "heic", "heif", "bmp", "tiff"].contains(ext)
            || lower.hasPrefix("data:image/")
            || (!isVid && (lower.hasPrefix("http://") || lower.hasPrefix("https://") || lower.contains("/v1/attachments/")))
        let kind: AttachmentKind = isVid ? .VIDEO : (isImg ? .IMAGE : .FILE)
        let fallbackName: String = {
            if !alt.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                return alt.trimmingCharacters(in: .whitespacesAndNewlines)
            }
            let base = URL(string: target)?.lastPathComponent ?? URL(fileURLWithPath: target).lastPathComponent
            return base.isEmpty ? "media_\(mediaId)" : base
        }()
        let remotePath = target.contains("/v1/attachments/") ? target : nil
        return ComposerAttachment(
            id: "md_media_\(mediaId)_\(MiloAttachmentResolver.deterministicCacheKey(for: target))",
            kind: kind,
            name: fallbackName,
            uriString: target,
            remotePath: remotePath
        )
    }

    private var synthesizedAttachment: ComposerAttachment {
        Self.makeAttachment(mediaId: mediaId, alt: alt, target: target)
    }

    var body: some View {
        let att = synthesizedAttachment
        let gallery = siblingMedia.isEmpty ? [att] : siblingMedia
        let initialIdx = gallery.firstIndex(where: { $0.id == att.id }) ?? 0
        VStack(alignment: .leading, spacing: 5) {
            CachedAttachmentImageView(
                attachment: att,
                maxWidth: 420,
                maxHeight: 280,
                cornerRadius: 12
            ) {
                showLightbox = true
            }
            if !alt.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                Text(alt)
                    .font(.system(size: MiloTypography.xs))
                    .foregroundStyle(palette.textMuted)
                    .lineLimit(2)
            }
        }
        .sheet(isPresented: $showLightbox) {
            AttachmentLightboxSheet(attachments: gallery, initialIndex: initialIdx) {
                showLightbox = false
            }
            .environment(\.miloPalette, palette)
            .environment(\.miloLanguage, language)
        }
    }
}
