import Foundation

/// Strips Markdown formatting into clean, single-line plain text suitable for
/// notifications and in-app toasts while preserving code identifiers (`foo_bar`,
/// `__init__`), math (`2 * 3`, `2**10`), globs (`*.go`, `**/*.tmp`), and hashtags (`#42`).
///
/// Mirrors `daemon/internal/proto/notify_text.go` so notifications stay clean
/// even when connected to an older daemon or receiving legacy truncated strings.
public enum NotificationTextSanitizer {

    private static let maxSanitizeInputScalars = 16_384
    private static let maxInlineScanSpan = 2_048

    private static func capInputScalars(_ raw: String) -> String {
        if raw.utf8.count <= maxSanitizeInputScalars {
            return raw
        }
        let scalars = raw.unicodeScalars
        if scalars.count <= maxSanitizeInputScalars {
            return raw
        }
        let endIdx = scalars.index(scalars.startIndex, offsetBy: maxSanitizeInputScalars)
        return String(scalars[..<endIdx])
    }

    public static func stripMarkdownForNotification(_ raw: String) -> String {
        let bounded = capInputScalars(raw)
        if bounded.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return ""
        }
        let normalized = bounded
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
        let lines = normalized.split(separator: "\n", omittingEmptySubsequences: false)
        var outParts: [String] = []
        outParts.reserveCapacity(lines.count)

        for rawLine in lines {
            var trimmed = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.isEmpty { continue }
            if trimmed.hasPrefix("```") || trimmed.hasPrefix("~~~") { continue }
            if isHorizontalRuleLine(trimmed) { continue }
            if isTableSeparatorLine(trimmed) { continue }

            trimmed = stripBlockPrefixes(trimmed)
            if trimmed.isEmpty { continue }

            if isTableDataRow(trimmed) {
                trimmed = flattenTableDataRow(trimmed)
                if trimmed.isEmpty { continue }
            }

            let cleaned = collapseSpaces(stripInlineMarkdown(trimmed))
            if !cleaned.isEmpty {
                outParts.append(cleaned)
            }
        }
        return collapseSpaces(outParts.joined(separator: " "))
    }

    public static func formatToastMessage(title: String, body: String) -> String {
        let cleanTitle = stripMarkdownForNotification(title)
        let cleanBody = stripMarkdownForNotification(body)
        if cleanTitle.isEmpty { return cleanBody }
        if cleanBody.isEmpty { return cleanTitle }
        return "\(cleanTitle)：\(cleanBody)"
    }

    /// Replaces inline HTML `<br>`, `<br/>`, `<br />` tags outside inline code spans with `\n`.
    public static func replaceInlineHtmlBreaksOutsideCode(_ raw: String) -> String {
        guard raw.utf8.contains(0x3C) else { return raw }
        let scalars = Array(raw.unicodeScalars)
        let n = scalars.count
        var out = String.UnicodeScalarView()
        out.reserveCapacity(n)
        var didChange = false
        var i = 0
        while i < n {
            let ch = scalars[i]
            if ch == "`" {
                var tickLen = 1
                while i + tickLen < n && scalars[i + tickLen] == "`" { tickLen += 1 }
                if let closeIdx = findClosingBackticks(scalars, start: i + tickLen, tickLen: tickLen) {
                    out.append(contentsOf: scalars[i..<(closeIdx + tickLen)])
                    i = closeIdx + tickLen
                    continue
                }
            }
            if ch == "<", let nextIdx = matchHTMLBreakTag(scalars, start: i) {
                out.append("\n")
                didChange = true
                i = nextIdx
                continue
            }
            out.append(ch)
            i += 1
        }
        return didChange ? String(out) : raw
    }

    // MARK: - Block helpers

    private static func isHorizontalRuleLine(_ s: String) -> Bool {
        guard s.count >= 3 else { return false }
        var marker: UnicodeScalar?
        var count = 0
        for u in s.unicodeScalars {
            if u == " " || u == "\t" { continue }
            if u != "-" && u != "*" && u != "_" { return false }
            if let m = marker {
                if u != m { return false }
            } else {
                marker = u
            }
            count += 1
        }
        return count >= 3
    }

    private static func isTableSeparatorLine(_ s: String) -> Bool {
        guard s.contains("-") && s.contains("|") else { return false }
        return s.unicodeScalars.allSatisfy { $0 == "|" || $0 == "-" || $0 == ":" || $0 == " " || $0 == "\t" }
    }

    private static func isTableDataRow(_ s: String) -> Bool {
        s.contains("|") && (s.hasPrefix("|") || s.hasSuffix("|"))
    }

    private static func flattenTableDataRow(_ s: String) -> String {
        var trimmed = s.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.hasPrefix("|") { trimmed.removeFirst() }
        if trimmed.hasSuffix("|") && !trimmed.hasSuffix("\\|") { trimmed.removeLast() }
        var cells: [String] = []
        var cur = ""
        var inCode = false
        var escaped = false
        for ch in trimmed {
            if escaped {
                if ch == "|" {
                    cur.append("|")
                } else {
                    cur.append("\\")
                    cur.append(ch)
                }
                escaped = false
                continue
            }
            if ch == "\\" && !inCode {
                escaped = true
                continue
            }
            if ch == "`" {
                inCode.toggle()
                cur.append(ch)
                continue
            }
            if ch == "|" && !inCode {
                let c = cur.trimmingCharacters(in: .whitespacesAndNewlines)
                if !c.isEmpty { cells.append(c) }
                cur.removeAll(keepingCapacity: true)
            } else {
                cur.append(ch)
            }
        }
        if escaped { cur.append("\\") }
        let tail = cur.trimmingCharacters(in: .whitespacesAndNewlines)
        if !tail.isEmpty { cells.append(tail) }
        return cells.joined(separator: " ")
    }

    private static func stripBlockPrefixes(_ input: String) -> String {
        var s = input
        while true {
            let before = s
            while s.hasPrefix(">") {
                s = String(s.dropFirst()).trimmingCharacters(in: .whitespacesAndNewlines)
            }
            if s.hasPrefix("#") {
                let bytes = Array(s.utf8)
                var hashes = 0
                while hashes < bytes.count && hashes < 6 && bytes[hashes] == UInt8(ascii: "#") {
                    hashes += 1
                }
                if hashes > 0 && hashes < bytes.count && (bytes[hashes] == UInt8(ascii: " ") || bytes[hashes] == UInt8(ascii: "\t")) {
                    s = stripTrailingHeadingHashes(String(s.dropFirst(hashes)).trimmingCharacters(in: .whitespacesAndNewlines))
                }
            }
            if s.count >= 2 {
                let first = s.first
                let second = s[s.index(after: s.startIndex)]
                if (first == "-" || first == "*" || first == "+") && (second == " " || second == "\t") {
                    s = String(s.dropFirst(2)).trimmingCharacters(in: .whitespacesAndNewlines)
                    if s.hasPrefix("[ ] ") || s.hasPrefix("[x] ") || s.hasPrefix("[X] ")
                        || s.hasPrefix("[ ]\t") || s.hasPrefix("[x]\t") || s.hasPrefix("[X]\t")
                    {
                        s = String(s.dropFirst(4)).trimmingCharacters(in: .whitespacesAndNewlines)
                    }
                }
            }
            if s == before { break }
        }
        return s
    }

    private static func stripTrailingHeadingHashes(_ s: String) -> String {
        var trimmed = s
        while let last = trimmed.unicodeScalars.last, last == " " || last == "\t" {
            trimmed.unicodeScalars.removeLast()
        }
        var end = trimmed.unicodeScalars.endIndex
        while end > trimmed.unicodeScalars.startIndex {
            let prev = trimmed.unicodeScalars.index(before: end)
            if trimmed.unicodeScalars[prev] == "#" {
                end = prev
            } else {
                break
            }
        }
        if end < trimmed.unicodeScalars.endIndex && end > trimmed.unicodeScalars.startIndex {
            let prev = trimmed.unicodeScalars.index(before: end)
            if trimmed.unicodeScalars[prev] == " " || trimmed.unicodeScalars[prev] == "\t" {
                return String(trimmed.unicodeScalars[..<end]).trimmingCharacters(in: .whitespacesAndNewlines)
            }
        }
        return s
    }

    // MARK: - Inline scanner

    private static func stripInlineMarkdown(_ s: String) -> String {
        let scalars = Array(s.unicodeScalars)
        let n = scalars.count
        var out = String.UnicodeScalarView()
        out.reserveCapacity(n)

        var i = 0
        while i < n {
            let ch = scalars[i]

            // 1. Backslash-escaped markdown punctuation
            if ch == "\\" && i + 1 < n && isEscapableMarkdownPunct(scalars[i + 1]) {
                out.append(scalars[i + 1])
                i += 2
                continue
            }

            // 2. Inline HTML <br>, <br/>, <br />
            if ch == "<", let nextIdx = matchHTMLBreakTag(scalars, start: i) {
                out.append(" ")
                i = nextIdx
                continue
            }

            // 3. Inline code span (`code` or ``code``)
            if ch == "`" {
                var tickLen = 1
                while i + tickLen < n && scalars[i + tickLen] == "`" { tickLen += 1 }
                if let closeIdx = findClosingBackticks(scalars, start: i + tickLen, tickLen: tickLen) {
                    var inner = String(String.UnicodeScalarView(scalars[(i + tickLen)..<closeIdx]))
                    if inner.count >= 2 && inner.hasPrefix(" ") && inner.hasSuffix(" ")
                        && !inner.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                    {
                        inner = String(inner.dropFirst().dropLast())
                    }
                    out.append(contentsOf: inner.unicodeScalars)
                    i = closeIdx + tickLen
                    continue
                }
                i += tickLen
                continue
            }

            // 4. Image ![alt](target) or Link [label](target)
            if (ch == "!" && i + 1 < n && scalars[i + 1] == "[") || ch == "[" {
                let isImg = ch == "!"
                let labelStart = isImg ? i + 2 : i + 1
                if let rb = findMatchingBracket(scalars, start: labelStart),
                   rb + 1 < n && scalars[rb + 1] == "("
                {
                    let label = String(String.UnicodeScalarView(scalars[labelStart..<rb]))
                    if let rp = findBalancedCloseParen(scalars, openIdx: rb + 1) {
                        let target = String(String.UnicodeScalarView(scalars[(rb + 2)..<rp]))
                        if isImg || looksLikeLinkTarget(target) {
                            out.append(contentsOf: stripInlineMarkdown(label).unicodeScalars)
                            i = rp + 1
                            continue
                        }
                    } else {
                        let tail = String(String.UnicodeScalarView(scalars[(rb + 2)..<n]))
                        if looksLikeTruncatedLinkTail(tail) {
                            out.append(contentsOf: stripInlineMarkdown(label).unicodeScalars)
                            out.append("\u{2026}")
                            i = n
                            continue
                        }
                    }
                }
            }

            // 5. Inline ATX headings in legacy already-flattened single-line strings
            if ch == "#" && (i == 0 || isSpace(scalars[i - 1])) {
                var hashes = 1
                while i + hashes < n && hashes < 6 && scalars[i + hashes] == "#" { hashes += 1 }
                if ((hashes >= 2 && hashes <= 6) || (hashes == 1 && i == 0))
                    && i + hashes < n && isSpace(scalars[i + hashes])
                {
                    i += hashes
                    continue
                }
            }

            // 6. Strikethrough ~~text~~ (and stray unclosed ~~)
            if ch == "~" && i + 1 < n && scalars[i + 1] == "~" {
                i += 2
                continue
            }

            // 7. Bold+Italic ***text***
            if ch == "*" && i + 2 < n && scalars[i + 1] == "*" && scalars[i + 2] == "*" {
                if let closeIdx = findClosingStarRun(scalars, start: i + 3, runLen: 3) {
                    let inner = String(String.UnicodeScalarView(scalars[(i + 3)..<closeIdx]))
                    out.append(contentsOf: stripInlineMarkdown(inner).unicodeScalars)
                    i = closeIdx + 3
                    continue
                }
            }

            // 8. Bold **text** (and stray unclosed **, preserving globs **/*.go and exponents 2**10)
            if ch == "*" && i + 1 < n && scalars[i + 1] == "*" {
                let leftIsDigit = i > 0 && isAsciiDigit(scalars[i - 1])
                let rightIsDigit = i + 2 < n && isAsciiDigit(scalars[i + 2])
                let leftIsSlash = i > 0 && (scalars[i - 1] == "/" || scalars[i - 1] == "\\")
                let rightIsSlash = i + 2 < n && (scalars[i + 2] == "/" || scalars[i + 2] == "\\")

                if (leftIsDigit && rightIsDigit) || (leftIsSlash && rightIsSlash) {
                    out.append("*")
                    out.append("*")
                    i += 2
                    continue
                }
                if let closeIdx = findClosingStarRun(scalars, start: i + 2, runLen: 2) {
                    let inner = String(String.UnicodeScalarView(scalars[(i + 2)..<closeIdx]))
                    out.append(contentsOf: stripInlineMarkdown(inner).unicodeScalars)
                    i = closeIdx + 2
                    continue
                }
                if leftIsSlash || rightIsSlash {
                    out.append("*")
                    out.append("*")
                    i += 2
                    continue
                }
                i += 2
                continue
            }

            // 9. Underscore bold ___text___ / __text__ (preserving __init__ dunders)
            if ch == "_" && i + 1 < n && scalars[i + 1] == "_" {
                let runLen = (i + 2 < n && scalars[i + 2] == "_") ? 3 : 2
                let leftOk = i == 0 || !isAsciiAlnum(scalars[i - 1])
                if leftOk, let closeIdx = findClosingUnderscoreRun(scalars, start: i + runLen, runLen: runLen) {
                    let innerSlice = scalars[(i + runLen)..<closeIdx]
                    if runLen != 2 || !isPureAsciiIdent(innerSlice) {
                        let inner = String(String.UnicodeScalarView(innerSlice))
                        out.append(contentsOf: stripInlineMarkdown(inner).unicodeScalars)
                        i = closeIdx + runLen
                        continue
                    }
                }
            }

            // 10. Single-delimiter italic: *text* or _text_ (preserving *.go globs & snake_case)
            if (ch == "*" && (i + 1 >= n || scalars[i + 1] != "*") && !isStarDotGlob(scalars, idx: i))
                || (ch == "_" && (i + 1 >= n || scalars[i + 1] != "_"))
            {
                let leftOk = i == 0 || (!isAsciiAlnum(scalars[i - 1]) && (ch != "_" || scalars[i - 1] != "_"))
                if leftOk && i + 1 < n && !isSpace(scalars[i + 1]) && scalars[i + 1] != ch,
                   let closeIdx = findClosingSingleEmphasis(scalars, start: i + 1, marker: ch)
                {
                    let inner = String(String.UnicodeScalarView(scalars[(i + 1)..<closeIdx]))
                    out.append(contentsOf: stripInlineMarkdown(inner).unicodeScalars)
                    i = closeIdx + 1
                    continue
                }
            }

            out.append(ch)
            i += 1
        }

        return String(out)
    }

    private static func isSpace(_ u: UnicodeScalar) -> Bool {
        CharacterSet.whitespacesAndNewlines.contains(u)
    }

    private static func isEscapableMarkdownPunct(_ u: UnicodeScalar) -> Bool {
        switch u {
        case "\\", "*", "_", "`", "~", "#", "[", "]", "(", ")", ">", "-", "!", "|":
            return true
        default:
            return false
        }
    }

    private static func isAsciiDigit(_ u: UnicodeScalar) -> Bool {
        u.value >= 0x30 && u.value <= 0x39
    }

    private static func isAsciiAlnum(_ u: UnicodeScalar) -> Bool {
        (u.value >= 0x61 && u.value <= 0x7A)
            || (u.value >= 0x41 && u.value <= 0x5A)
            || (u.value >= 0x30 && u.value <= 0x39)
    }

    private static func isPureAsciiIdent(_ slice: ArraySlice<UnicodeScalar>) -> Bool {
        !slice.isEmpty && slice.allSatisfy { isAsciiAlnum($0) || $0 == "_" }
    }

    private static func isStarDotGlob(_ scalars: [UnicodeScalar], idx: Int) -> Bool {
        idx + 2 < scalars.count && scalars[idx] == "*" && scalars[idx + 1] == "." && isAsciiAlnum(scalars[idx + 2])
    }

    private static func matchHTMLBreakTag(_ scalars: [UnicodeScalar], start: Int) -> Int? {
        let n = scalars.count
        guard start + 3 < n && scalars[start] == "<" else { return nil }
        guard (scalars[start + 1] == "b" || scalars[start + 1] == "B")
            && (scalars[start + 2] == "r" || scalars[start + 2] == "R")
        else { return nil }
        var j = start + 3
        while j < n && (scalars[j] == " " || scalars[j] == "\t") { j += 1 }
        if j < n && scalars[j] == "/" {
            j += 1
            while j < n && (scalars[j] == " " || scalars[j] == "\t") { j += 1 }
        }
        return (j < n && scalars[j] == ">") ? (j + 1) : nil
    }

    private static func findClosingBackticks(_ scalars: [UnicodeScalar], start: Int, tickLen: Int) -> Int? {
        let n = scalars.count
        let limit = min(n, start + maxInlineScanSpan)
        var j = start
        while j < limit {
            if scalars[j] != "`" {
                j += 1
                continue
            }
            var k = j
            while k < n && scalars[k] == "`" { k += 1 }
            if k - j == tickLen { return j }
            j = k
        }
        return nil
    }

    private static func findMatchingBracket(_ scalars: [UnicodeScalar], start: Int) -> Int? {
        let n = scalars.count
        let limit = min(n, start + maxInlineScanSpan)
        var depth = 1
        var j = start
        while j < limit {
            if scalars[j] == "\\" && j + 1 < n {
                j += 2
                continue
            }
            if scalars[j] == "[" {
                depth += 1
            } else if scalars[j] == "]" {
                depth -= 1
                if depth == 0 { return j }
            }
            j += 1
        }
        return nil
    }

    private static func findBalancedCloseParen(_ scalars: [UnicodeScalar], openIdx: Int) -> Int? {
        let n = scalars.count
        let limit = min(n, openIdx + 1 + maxInlineScanSpan)
        var depth = 1
        var j = openIdx + 1
        while j < limit {
            if scalars[j] == "\\" && j + 1 < n {
                j += 2
                continue
            }
            if scalars[j] == "(" {
                depth += 1
            } else if scalars[j] == ")" {
                depth -= 1
                if depth == 0 { return j }
            }
            j += 1
        }
        return nil
    }

    private static func looksLikeLinkTarget(_ raw: String) -> Bool {
        let s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !s.isEmpty else { return false }
        if s.hasPrefix("<") { return true }
        let first = String(s.prefix { $0 != " " && $0 != "\t" })
        let lower = first.lowercased()
        let prefixes = ["http://", "https://", "file://", "conversation://", "mailto:", "ftp://", "www.", "/", "./", "../", "#"]
        if prefixes.contains(where: { lower.hasPrefix($0) }) { return true }
        if lower.contains("://") { return true }
        return first.contains(".") || first.contains("/")
    }

    private static func looksLikeTruncatedLinkTail(_ tail: String) -> Bool {
        let s = tail.trimmingCharacters(in: .whitespacesAndNewlines)
        guard s.hasSuffix("…") || s.hasSuffix("...") else { return false }
        let lower = s.lowercased()
        let prefixes = ["http://", "https://", "file://", "conversation://", "mailto:", "/v1/", "<"]
        return prefixes.contains(where: { lower.hasPrefix($0) })
    }

    private static func findClosingStarRun(_ scalars: [UnicodeScalar], start: Int, runLen: Int) -> Int? {
        let n = scalars.count
        let limit = min(n, start + maxInlineScanSpan)
        var j = start
        while j + runLen <= limit {
            if scalars[j] == "\\" && j + 1 < n {
                j += 2
                continue
            }
            if scalars[j] == "`" {
                var t = 1
                while j + t < n && scalars[j + t] == "`" { t += 1 }
                if let closeTick = findClosingBackticks(scalars, start: j + t, tickLen: t) {
                    j = closeTick + t
                } else {
                    j += t
                }
                continue
            }
            if scalars[j] == "*" {
                var k = j
                while k < n && scalars[k] == "*" { k += 1 }
                if k - j >= runLen {
                    let leftIsSlash = j > 0 && (scalars[j - 1] == "/" || scalars[j - 1] == "\\")
                    let rightIsSlash = k < n && (scalars[k] == "/" || scalars[k] == "\\")
                    if (leftIsSlash && rightIsSlash) || (j > start && isSpace(scalars[j - 1]) && rightIsSlash) {
                        j = k
                        continue
                    }
                    if runLen == 2 && k - j == 3 && j > start && !isSpace(scalars[j - 1]) {
                        return k - runLen
                    }
                    return j
                }
                j = k
                continue
            }
            j += 1
        }
        return nil
    }

    private static func findClosingUnderscoreRun(_ scalars: [UnicodeScalar], start: Int, runLen: Int) -> Int? {
        let n = scalars.count
        guard start < n && !isSpace(scalars[start]) else { return nil }
        let limit = min(n, start + maxInlineScanSpan)
        var j = start
        while j + runLen <= limit {
            if scalars[j] == "\\" && j + 1 < n {
                j += 2
                continue
            }
            if scalars[j] == "`" {
                var t = 1
                while j + t < n && scalars[j + t] == "`" { t += 1 }
                if let closeTick = findClosingBackticks(scalars, start: j + t, tickLen: t) {
                    j = closeTick + t
                } else {
                    j += t
                }
                continue
            }
            if scalars[j] == "_" {
                var k = j
                while k < n && scalars[k] == "_" { k += 1 }
                if k - j == runLen && j > start && !isSpace(scalars[j - 1]) {
                    let rightOk = k == n || !isAsciiAlnum(scalars[k])
                    if rightOk { return j }
                }
                j = k
                continue
            }
            j += 1
        }
        return nil
    }

    private static func findClosingSingleEmphasis(_ scalars: [UnicodeScalar], start: Int, marker: UnicodeScalar) -> Int? {
        let n = scalars.count
        let limit = min(n, start + maxInlineScanSpan)
        var j = start
        while j < limit {
            if scalars[j] == "\\" && j + 1 < n {
                j += 2
                continue
            }
            if scalars[j] == "`" {
                var t = 1
                while j + t < n && scalars[j + t] == "`" { t += 1 }
                if let closeTick = findClosingBackticks(scalars, start: j + t, tickLen: t) {
                    j = closeTick + t
                } else {
                    j += t
                }
                continue
            }
            if scalars[j] == marker {
                var k = j
                while k < n && scalars[k] == marker { k += 1 }
                let run = k - j
                if run == 1 {
                    if marker == "*" && isStarDotGlob(scalars, idx: j) {
                        j = k
                        continue
                    }
                    if j > start && !isSpace(scalars[j - 1]) {
                        let rightOk = k == n || (!isAsciiAlnum(scalars[k]) && (marker != "_" || scalars[k] != "_"))
                        if rightOk { return j }
                    }
                } else if run == 3 && marker == "*" && j > start && !isSpace(scalars[j - 1]) {
                    let rightOk = k == n || !isAsciiAlnum(scalars[k])
                    if rightOk { return k - 1 }
                }
                j = k
                continue
            }
            j += 1
        }
        return nil
    }

    private static func collapseSpaces(_ s: String) -> String {
        var out = String.UnicodeScalarView()
        out.reserveCapacity(s.unicodeScalars.count)
        var inSpace = false
        for u in s.unicodeScalars {
            if isSpace(u) {
                if !out.isEmpty && !inSpace {
                    out.append(" ")
                    inSpace = true
                }
            } else {
                out.append(u)
                inSpace = false
            }
        }
        while out.last == " " {
            out.removeLast()
        }
        return String(out)
    }
}
