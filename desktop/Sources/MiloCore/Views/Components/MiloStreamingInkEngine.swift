import Foundation
import QuartzCore
import SwiftUI

// MARK: - Streaming Markdown Syntax Stabilizer (Zero Mid-Stream Syntax Flashing)

/// Stabilizes incomplete trailing Markdown syntax ONLY while a message is actively streaming,
/// preventing raw `**`, `` ` ``, `~~`, half-typed `[label](https://...`, dangling `` `` `` code fences,
/// or bare `###` markers from flashing on screen and causing jarring horizontal reflow jumps.
/// Persisted / finalized message text is NEVER modified.
public enum MiloStreamingMarkdownStabilizer {
    public static func stabilize(_ raw: String) -> String {
        guard !raw.isEmpty else { return raw }

        // 1. Check whether we are currently inside an unclosed fenced code block (` ``` ` / `~~~`).
        // Inside an active code block, leave the code verbatim so syntax highlighting stays exact.
        let fenceState = scanTrailingFenceState(raw)
        if fenceState.isInsideOpenFence {
            return raw
        }

        // 2. Strip dangling incomplete block opener on the very last line (e.g. lone `` ` `` / `` `` ``
        // about to become a code fence, or bare `###` before heading space+text arrives).
        var text = stripDanglingLastLineOpener(raw)
        guard !text.isEmpty else { return "" }

        // 3. Operate only on the trailing active paragraph (after the last `\n\n` or last line break
        // if inside a list/quote) so completed earlier blocks remain byte-for-byte cache hits!
        let splitIdx: String.Index
        if let paraRange = text.range(of: "\n\n", options: .backwards) {
            splitIdx = paraRange.upperBound
        } else if let lineRange = text.range(of: "\n", options: .backwards) {
            splitIdx = lineRange.upperBound
        } else {
            splitIdx = text.startIndex
        }

        let prefix = text[..<splitIdx]
        let tail = String(text[splitIdx...])
        let stabilizedTail = stabilizeTrailingInlineSegment(tail)
        if stabilizedTail == tail {
            return text
        }
        text = String(prefix) + stabilizedTail
        return text
    }

    private struct FenceState {
        let isInsideOpenFence: Bool
    }

    private static func scanTrailingFenceState(_ text: String) -> FenceState {
        var openChar: Character? = nil
        var openLen: Int = 0
        var idx = text.startIndex
        while idx < text.endIndex {
            let lineEnd = text[idx...].firstIndex(of: "\n") ?? text.endIndex
            let trimmed = text[idx..<lineEnd].trimmingCharacters(in: .whitespaces)
            if let ch = openChar {
                if trimmed.first == ch {
                    let run = trimmed.prefix(while: { $0 == ch }).count
                    if run >= openLen && trimmed.dropFirst(run).trimmingCharacters(in: .whitespaces).isEmpty {
                        openChar = nil
                        openLen = 0
                    }
                }
            } else if let first = trimmed.first, first == "`" || first == "~" {
                let run = trimmed.prefix(while: { $0 == first }).count
                if run >= 3 {
                    let rest = trimmed.dropFirst(run).trimmingCharacters(in: .whitespaces)
                    if !(first == "`" && rest.contains("`")) {
                        openChar = first
                        openLen = run
                    }
                }
            }
            if lineEnd == text.endIndex { break }
            idx = text.index(after: lineEnd)
        }
        return FenceState(isInsideOpenFence: openChar != nil)
    }

    private static func stripDanglingLastLineOpener(_ text: String) -> String {
        let lineStart: String.Index
        if let nl = text.lastIndex(of: "\n") {
            lineStart = text.index(after: nl)
        } else {
            lineStart = text.startIndex
        }
        let lastLine = text[lineStart...]
        let trimmed = lastLine.trimmingCharacters(in: .whitespaces)
        if trimmed.isEmpty { return text }

        // Dangling 1-2 backticks or tildes alone on the last line (partial code fence opener)
        if (trimmed == "`" || trimmed == "``" || trimmed == "~" || trimmed == "~~") {
            return lineStart == text.startIndex ? "" : String(text[..<text.index(before: lineStart)])
        }
        // Bare `#`..`######` alone on the last line without space + title yet
        if trimmed.count <= 6 && trimmed.allSatisfy({ $0 == "#" }) {
            return lineStart == text.startIndex ? "" : String(text[..<text.index(before: lineStart)])
        }
        return text
    }

    private static func stabilizeTrailingInlineSegment(_ segment: String) -> String {
        guard !segment.isEmpty else { return segment }
        var s = segment

        // A. Incomplete trailing Markdown image `![alt](partial...` or link `[label](partial...`
        s = stabilizeIncompleteLinkOrImage(s)

        // B. Scan unescaped inline backticks; if inside unclosed inline code, handle cleanly and return
        var inCode = false
        var lastBacktickIdx: String.Index? = nil
        var escaped = false
        var i = s.startIndex
        while i < s.endIndex {
            let ch = s[i]
            if escaped {
                escaped = false
                i = s.index(after: i)
                continue
            }
            if ch == "\\" && !inCode {
                escaped = true
                i = s.index(after: i)
                continue
            }
            if ch == "`" {
                inCode.toggle()
                lastBacktickIdx = i
            }
            i = s.index(after: i)
        }
        if inCode, let btIdx = lastBacktickIdx {
            let afterBt = s.index(after: btIdx)
            if afterBt == s.endIndex {
                // Dangling lone backtick at very end: hide until content arrives
                s.removeSubrange(btIdx..<s.endIndex)
            } else {
                // Auto-close inline code so it renders cleanly in code style immediately
                s.append("`")
                return s
            }
        }

        // C. Unclosed bold `**` and strikethrough `~~` outside inline code
        s = stabilizePairedMarker(s, marker: "**")
        s = stabilizePairedMarker(s, marker: "~~")

        // D. Hide single dangling `*` right at the tail after whitespace (about to become `**bold**`)
        if s.hasSuffix("*") && !s.hasSuffix("\\*") {
            let starIdx = s.index(before: s.endIndex)
            if starIdx == s.startIndex || s[s.index(before: starIdx)].isWhitespace {
                s.removeSubrange(starIdx..<s.endIndex)
            }
        }

        return s
    }

    private static func stabilizeIncompleteLinkOrImage(_ s: String) -> String {
        // Look for the last `](` that does not have a matching closing `)` after it (outside inline code)
        guard let openRange = s.range(of: "](", options: .backwards) else {
            // Also guard partial image opener `![alt` at very end without `]`
            if let imgOpen = s.range(of: "![", options: .backwards) {
                let after = s[imgOpen.upperBound...]
                if !after.contains("]") && !after.contains("\n") && !isInsideInlineCode(s, at: imgOpen.lowerBound) {
                    return String(s[..<imgOpen.lowerBound])
                }
            }
            return s
        }
        let afterParen = s[openRange.upperBound...]
        if afterParen.contains(")") || isInsideInlineCode(s, at: openRange.lowerBound) {
            return s
        }
        // Find matching `[` before `](`
        let beforeBracket = s[..<openRange.lowerBound]
        guard let openBracket = beforeBracket.lastIndex(of: "[") else {
            return s
        }
        // Check if it's an image `![alt](partial...`
        if openBracket > s.startIndex && s[s.index(before: openBracket)] == "!" {
            let bangIdx = s.index(before: openBracket)
            return String(s[..<bangIdx])
        }
        // Regular link `[label](partial-url...` -> show clean `label` until `)` arrives
        let label = s[s.index(after: openBracket)..<openRange.lowerBound]
        return String(s[..<openBracket]) + String(label)
    }

    private static func isInsideInlineCode(_ s: String, at target: String.Index) -> Bool {
        var inCode = false
        var escaped = false
        var idx = s.startIndex
        while idx < target && idx < s.endIndex {
            let ch = s[idx]
            if escaped {
                escaped = false
            } else if ch == "\\" && !inCode {
                escaped = true
            } else if ch == "`" {
                inCode.toggle()
            }
            idx = s.index(after: idx)
        }
        return inCode
    }

    private static func stabilizePairedMarker(_ s: String, marker: String) -> String {
        guard marker.count == 2, let mChar = marker.first else { return s }
        var inCode = false
        var escaped = false
        var openCount = 0
        var lastOpenIdx: String.Index? = nil
        var idx = s.startIndex
        while idx < s.endIndex {
            let ch = s[idx]
            if escaped {
                escaped = false
                idx = s.index(after: idx)
                continue
            }
            if ch == "\\" && !inCode {
                escaped = true
                idx = s.index(after: idx)
                continue
            }
            if ch == "`" {
                inCode.toggle()
                idx = s.index(after: idx)
                continue
            }
            if !inCode && ch == mChar {
                let next = s.index(after: idx)
                if next < s.endIndex && s[next] == mChar {
                    openCount += 1
                    lastOpenIdx = idx
                    idx = s.index(after: next)
                    continue
                }
            }
            idx = s.index(after: idx)
        }
        guard openCount % 2 == 1, let openStart = lastOpenIdx else { return s }
        let afterOpener = s.index(openStart, offsetBy: 2, limitedBy: s.endIndex) ?? s.endIndex
        let contentAfter = s[afterOpener...]
        if contentAfter.trimmingCharacters(in: .whitespaces).isEmpty {
            // Dangling opener right at the tail (`**` with no text yet) -> hide cleanly
            return String(s[..<openStart])
        }
        // Only auto-close if there isn't a trailing whitespace right before our synthetic closer
        // (CommonMark requires closing `**` not to be preceded by whitespace)
        if contentAfter.last?.isWhitespace == true {
            var trimmed = s
            var trailingWS = ""
            while let last = trimmed.last, last.isWhitespace {
                trailingWS.insert(last, at: trailingWS.startIndex)
                trimmed.removeLast()
            }
            if trimmed.count > s.distance(from: s.startIndex, to: afterOpener) {
                return trimmed + marker + trailingWS
            }
            return s
        }
        return s + marker
    }
}

// MARK: - Time-Based Ink-Dissolve Wave Engine (Silky 0% -> 100% Organic Materialization)

public struct MiloStreamingInkWave: Equatable, Sendable {
    public var startOffset: Int
    public var endOffset: Int
    public var bornAt: Double

    public init(startOffset: Int, endOffset: Int, bornAt: Double) {
        self.startOffset = startOffset
        self.endOffset = endOffset
        self.bornAt = bornAt
    }
}

/// Tracks per-wave arrival timestamps on visible rendered characters of a streaming text block,
/// driving an organic Claude-grade 0% -> 100% liquid ink-wash smoothstep over ~560ms with
/// generous multi-band stagger across lines. Pure O(tail) work; zero idle CPU once settled.
@MainActor
public final class MiloStreamingInkTracker {
    public nonisolated static let defaultFadeDuration: Double = 0.56
    public nonisolated static let maxIntraChunkStagger: Double = 0.155
    public nonisolated static let maxSubBandsPerChunk: Int = 8
    public nonisolated static let maxActiveBands: Int = 96
    public nonisolated static let initialFadeCharThreshold: Int = 180

    public let fadeDuration: Double
    public private(set) var settledCharCount: Int = 0
    public private(set) var waves: [MiloStreamingInkWave] = []

    private var hasSeeded: Bool = false
    private var lastPlainText: String = ""
    private var lastCharCount: Int = 0
    private var lastUTF8Count: Int = 0

    /// Cached character count from the most recent `ingest(plainText:...)` call (O(1)).
    public var ingestedCharacterCount: Int { lastCharCount }

    public init(fadeDuration: Double = MiloStreamingInkTracker.defaultFadeDuration) {
        self.fadeDuration = max(0.05, fadeDuration)
    }

    /// Claude-grade liquid ink-wash smoothstep S-curve (`0.0 -> 1.0`, whisper-soft mist onset,
    /// velvety mid-tone, critically damped zero-overshoot settle).
    public nonisolated static func inkAlpha(elapsed: Double, duration: Double = defaultFadeDuration) -> Double {
        if elapsed <= 0 { return 0.0 }
        let safeDur = max(0.01, duration)
        if elapsed >= safeDur { return 1.0 }
        let p = elapsed / safeDur
        return max(0.0, min(1.0, p * p * (3.0 - 2.0 * p)))
    }

    public func hasActiveWaves(at now: Double) -> Bool {
        pruneSettled(at: now)
        return !waves.isEmpty
    }

    /// Synchronously reconciles incoming rendered plain text before Frame 0 draws so newly arrived
    /// characters NEVER flash at 100% opacity for a single frame.
    public func ingest(plainText: String, now: Double, reduceMotion: Bool) {
        let newUTF8Count = plainText.utf8.count
        if reduceMotion {
            let count = plainText.count
            hasSeeded = true
            lastPlainText = plainText
            lastCharCount = count
            lastUTF8Count = newUTF8Count
            settledCharCount = count
            waves.removeAll(keepingCapacity: false)
            return
        }

        if hasSeeded && newUTF8Count == lastUTF8Count && plainText == lastPlainText {
            pruneSettled(at: now)
            return
        }

        if !hasSeeded {
            let count = plainText.count
            hasSeeded = true
            lastPlainText = plainText
            lastCharCount = count
            lastUTF8Count = newUTF8Count
            if count == 0 || count > Self.initialFadeCharThreshold {
                // Mid-stream switch into an already-populated message: settle existing text immediately
                settledCharCount = count
                waves.removeAll(keepingCapacity: false)
            } else {
                // Fresh streaming block: dissolve the very first chunk in smoothly from 0% -> 100%
                settledCharCount = 0
                waves.removeAll(keepingCapacity: true)
                appendStaggeredWaves(from: 0, to: count, now: now)
            }
            return
        }

        // Fast path: pure append (99% of streaming chunks) — count ONLY newly appended delta graphemes in O(delta)!
        let common: Int
        let count: Int
        if newUTF8Count >= lastUTF8Count && plainText.hasPrefix(lastPlainText) {
            common = lastCharCount
            let suffixUTF8Start = plainText.utf8.index(plainText.utf8.startIndex, offsetBy: lastUTF8Count)
            let suffixIdx = suffixUTF8Start.samePosition(in: plainText) ?? plainText.endIndex
            count = lastCharCount + plainText[suffixIdx...].count
        } else {
            let prefix = Self.commonCharacterPrefixMetrics(lastPlainText, plainText)
            common = prefix.count
            count = common + plainText[prefix.targetIndex...].count
        }

        if common < settledCharCount {
            settledCharCount = common
        }
        // Trim or discard any waves past `common`
        if common < lastCharCount {
            var trimmed: [MiloStreamingInkWave] = []
            trimmed.reserveCapacity(waves.count)
            for var w in waves {
                if w.startOffset >= common { continue }
                if w.endOffset > common { w.endOffset = common }
                if w.endOffset > w.startOffset {
                    trimmed.append(w)
                }
            }
            waves = trimmed
        }

        if count > common {
            appendStaggeredWaves(from: common, to: count, now: now)
        }

        lastPlainText = plainText
        lastCharCount = count
        lastUTF8Count = newUTF8Count
        pruneSettled(at: now)
    }

    public func pruneSettled(at now: Double) {
        guard !waves.isEmpty else { return }
        var firstActive = 0
        while firstActive < waves.count {
            let w = waves[firstActive]
            if now - w.bornAt >= fadeDuration {
                if w.endOffset > settledCharCount {
                    settledCharCount = w.endOffset
                }
                firstActive += 1
            } else {
                break
            }
        }
        if firstActive > 0 {
            waves.removeFirst(firstActive)
        }
    }

    /// Applies smooth per-band foreground & inline background opacity to ONLY the active fading tail
    /// in O(tailChars) time, preserving bold, links, inline code hues, and syntax highlighting.
    public func applyInkDissolve(
        to attributed: AttributedString,
        baseColor: Color,
        at now: Double,
        knownCharacterCount: Int? = nil
    ) -> AttributedString {
        pruneSettled(at: now)
        guard !waves.isEmpty else { return attributed }

        let totalChars: Int
        if let known = knownCharacterCount, known > 0 {
            totalChars = known
        } else {
            totalChars = attributed.characters.count
        }
        guard totalChars > 0 else { return attributed }

        let safeSettled = min(settledCharCount, totalChars)
        let tailChars = totalChars - safeSettled
        guard tailChars > 0 else { return attributed }

        var out = attributed
        // Walk backwards from endIndex by O(tailChars) instead of scanning from index 0!
        var curOffset: Int
        var curIdx: AttributedString.Index
        if let backIdx = out.characters.index(out.characters.endIndex, offsetBy: -tailChars, limitedBy: out.characters.startIndex) {
            curOffset = safeSettled
            curIdx = backIdx
        } else {
            // Fallback if `knownCharacterCount` exceeded `attributed.characters.count`
            let fallbackTotal = out.characters.count
            guard fallbackTotal > 0 else { return attributed }
            let fallbackSettled = min(settledCharCount, fallbackTotal)
            let fallbackTail = fallbackTotal - fallbackSettled
            guard fallbackTail > 0 else { return attributed }
            curOffset = fallbackSettled
            curIdx = out.characters.index(out.characters.endIndex, offsetBy: -fallbackTail)
        }
        var runSpecs: [(Range<AttributedString.Index>, Color?, Color?)] = []

        for wave in waves {
            let wStart = max(curOffset, min(wave.startOffset, totalChars))
            let wEnd = max(wStart, min(wave.endOffset, totalChars))
            guard wEnd > wStart else { continue }

            let alpha = Self.inkAlpha(elapsed: now - wave.bornAt, duration: fadeDuration)
            if alpha >= 0.999 { continue }

            if wStart > curOffset {
                guard let advanced = out.characters.index(curIdx, offsetBy: wStart - curOffset, limitedBy: out.characters.endIndex) else { break }
                curIdx = advanced
                curOffset = wStart
            }
            let startIdx = curIdx
            let endIdx = out.characters.index(curIdx, offsetBy: wEnd - curOffset, limitedBy: out.characters.endIndex) ?? out.characters.endIndex
            curIdx = endIdx
            curOffset = wEnd
            guard startIdx < endIdx else { continue }

            let runs = out[startIdx..<endIdx].runs
            if let firstRun = runs.first, firstRun.range == startIdx..<endIdx {
                let fg = firstRun.foregroundColor ?? baseColor
                out[startIdx..<endIdx].foregroundColor = fg.opacity(alpha)
                if let bg = firstRun.backgroundColor {
                    out[startIdx..<endIdx].backgroundColor = bg.opacity(alpha)
                }
            } else {
                runSpecs.removeAll(keepingCapacity: true)
                for run in runs {
                    runSpecs.append((run.range, run.foregroundColor, run.backgroundColor))
                }
                for (rRange, existingFg, existingBg) in runSpecs {
                    let fg = existingFg ?? baseColor
                    out[rRange].foregroundColor = fg.opacity(alpha)
                    if let bg = existingBg {
                        out[rRange].backgroundColor = bg.opacity(alpha)
                    }
                }
            }
        }
        return out
    }

    private func appendStaggeredWaves(from start: Int, to end: Int, now: Double) {
        let delta = end - start
        guard delta > 0 else { return }

        // Ensure rapid back-to-back micro-chunks cascade gracefully across lines without bunching up
        let baseBirth: Double
        if let last = waves.last {
            baseBirth = min(now + 0.090, max(now, last.bornAt + 0.016))
        } else {
            baseBirth = now
        }

        let bandCount = min(delta, Self.maxSubBandsPerChunk)
        let totalStagger = bandCount > 1
            ? min(Self.maxIntraChunkStagger, Double(delta) * 0.011)
            : 0.0

        var cursor = start
        for b in 0..<bandCount {
            let remainingChars = end - cursor
            let remainingBands = bandCount - b
            let bandLen = max(1, (remainingChars + remainingBands - 1) / remainingBands)
            let bandEnd = min(end, cursor + bandLen)
            let frac = bandCount > 1 ? Double(b) / Double(bandCount - 1) : 0.0
            let birth = baseBirth + totalStagger * frac
            waves.append(MiloStreamingInkWave(startOffset: cursor, endOffset: bandEnd, bornAt: birth))
            cursor = bandEnd
            if cursor >= end { break }
        }

        // Enforce strict O(1) memory bound during massive burst pastes
        if waves.count > Self.maxActiveBands {
            let excess = waves.count - Self.maxActiveBands
            if let lastFolded = waves[safe: excess - 1] {
                settledCharCount = max(settledCharCount, lastFolded.endOffset)
            }
            waves.removeFirst(excess)
        }
    }

    private static func commonCharacterPrefixMetrics(_ a: String, _ b: String) -> (count: Int, targetIndex: String.Index) {
        var ia = a.startIndex
        var ib = b.startIndex
        var count = 0
        while ia < a.endIndex && ib < b.endIndex && a[ia] == b[ib] {
            count += 1
            ia = a.index(after: ia)
            ib = b.index(after: ib)
        }
        return (count, ib)
    }
}

private extension Array {
    subscript(safe idx: Int) -> Element? {
        indices.contains(idx) ? self[idx] : nil
    }
}

// MARK: - Bounded Registry Preserving Smooth Tail Settle Across Streaming Completion

@MainActor
public final class MiloStreamingInkRegistry {
    public static let shared = MiloStreamingInkRegistry()

    private var trackers: [String: MiloStreamingInkTracker] = [:]
    private var order: [String] = []
    private let maxEntries = 96

    private init() {}

    public func tracker(for key: String) -> MiloStreamingInkTracker {
        if let existing = trackers[key] {
            return existing
        }
        let created = MiloStreamingInkTracker()
        trackers[key] = created
        order.append(key)
        if order.count > maxEntries {
            let evicted = order.removeFirst()
            trackers.removeValue(forKey: evicted)
        }
        return created
    }

    public func hasActiveWaves(for key: String, at now: Double = CACurrentMediaTime()) -> Bool {
        guard let existing = trackers[key] else { return false }
        return existing.hasActiveWaves(at: now)
    }

    public func hasActiveWaves(forScopePrefix prefix: String, at now: Double = CACurrentMediaTime()) -> Bool {
        guard !trackers.isEmpty else { return false }
        for (k, t) in trackers where k.hasPrefix(prefix) {
            if t.hasActiveWaves(at: now) {
                return true
            }
        }
        return false
    }

    public func clear(for key: String) {
        trackers.removeValue(forKey: key)
        order.removeAll(where: { $0 == key })
    }
}

// MARK: - SwiftUI Streaming Ink-Dissolve Text View (60/120Hz ProMotion, Zero Idle CPU)

/// Renders rich `AttributedString` prose/code with smooth 0% -> 100% per-wave ink materialization
/// during streaming (and lets the final trailing wave finish gliding smoothly to 100% even after
/// `isStreaming` turns `false`, eliminating both typewriter flicker and end-of-stream snap!).
public struct MiloStreamingInkTextView: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    public let attributed: AttributedString
    public let plainText: String
    public let baseColor: Color
    public let lineSpacing: CGFloat
    public let lineLimit: Int?
    public let fixedHorizontal: Bool
    public let fillMaxWidth: Bool
    public let selectionEnabled: Bool
    public let accentColor: Color?
    public let streamKey: String?

    @State private var fallbackTracker = MiloStreamingInkTracker()
    @State private var settleEpoch: Int = 0

    public init(
        attributed: AttributedString,
        plainText: String,
        baseColor: Color,
        lineSpacing: CGFloat = 5,
        lineLimit: Int? = nil,
        fixedHorizontal: Bool = false,
        fillMaxWidth: Bool = false,
        selectionEnabled: Bool = false,
        accentColor: Color? = nil,
        streamKey: String? = nil
    ) {
        self.attributed = attributed
        self.plainText = plainText
        self.baseColor = baseColor
        self.lineSpacing = lineSpacing
        self.lineLimit = lineLimit
        self.fixedHorizontal = fixedHorizontal
        self.fillMaxWidth = fillMaxWidth
        self.selectionEnabled = selectionEnabled
        self.accentColor = accentColor
        self.streamKey = streamKey
    }

    private var activeTracker: MiloStreamingInkTracker {
        if let key = streamKey, !key.isEmpty {
            return MiloStreamingInkRegistry.shared.tracker(for: key)
        }
        return fallbackTracker
    }

    public var body: some View {
        let _ = settleEpoch
        let tracker = activeTracker
        let now = CACurrentMediaTime()
        let _ = tracker.ingest(plainText: plainText, now: now, reduceMotion: reduceMotion)
        let needsAnim = !reduceMotion && tracker.hasActiveWaves(at: now)

        // Synchronous hidden layout anchor guarantees exact NSHostingView.fittingSize / sizeThatFits
        // on Frame 0 (zero TimelineView measurement lag) and isolates 120Hz ink-dissolve repaints
        // inside the overlay without triggering ancestor re-layout!
        renderedText(attributed, allowSelection: false)
            .hidden()
            .allowsHitTesting(false)
            .accessibilityHidden(true)
            .overlay(alignment: .topLeading) {
                TimelineView(.animation(minimumInterval: nil, paused: !needsAnim)) { _ in
                    let tickNow = CACurrentMediaTime()
                    let styled = reduceMotion
                        ? attributed
                        : tracker.applyInkDissolve(
                            to: attributed,
                            baseColor: baseColor,
                            at: tickNow,
                            knownCharacterCount: tracker.ingestedCharacterCount
                        )
                    let stillActive = !reduceMotion && tracker.hasActiveWaves(at: tickNow)

                    renderedText(styled, allowSelection: selectionEnabled)
                        .task(id: stillActive) {
                            if !stillActive && needsAnim {
                                settleEpoch &+= 1
                            }
                        }
                }
            }
    }

    @ViewBuilder
    private func renderedText(_ content: AttributedString, allowSelection: Bool) -> some View {
        let base = Text(content)
            .lineSpacing(lineSpacing)
            .lineLimit(lineLimit)
            .fixedSize(horizontal: fixedHorizontal, vertical: true)
            .miloSelectable(allowSelection)

        if let accent = accentColor {
            if fillMaxWidth {
                base.frame(maxWidth: .infinity, alignment: .leading).tint(accent)
            } else {
                base.tint(accent)
            }
        } else {
            if fillMaxWidth {
                base.frame(maxWidth: .infinity, alignment: .leading)
            } else {
                base
            }
        }
    }
}

// MARK: - Gentle Block Materialization for Newly Appearing Streaming Cards/Quotes/Dividers

public struct MiloStreamingBlockRevealModifier: ViewModifier {
    public let isDynamicallyStreaming: Bool

    public init(isDynamicallyStreaming: Bool) {
        self.isDynamicallyStreaming = isDynamicallyStreaming
    }

    public func body(content: Content) -> some View {
        if isDynamicallyStreaming {
            content.modifier(MiloActiveStreamingBlockRevealModifier())
        } else {
            content
        }
    }
}

private struct MiloActiveStreamingBlockRevealModifier: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var revealed: Bool = false

    func body(content: Content) -> some View {
        content
            .opacity(reduceMotion || revealed ? 1.0 : 0.0)
            .onAppear {
                guard !revealed else { return }
                if reduceMotion {
                    revealed = true
                } else {
                    withAnimation(.easeInOut(duration: 0.42)) {
                        revealed = true
                    }
                }
            }
    }
}

/// Fades in post-streaming chrome (e.g. action buttons) ONLY when transitioning from `isStreaming == true`
/// to `false`, while historical settled rows mount immediately at 100% opacity with zero flicker.
public struct MiloPostStreamRevealModifier: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    public let isStreaming: Bool
    @State private var visibleOpacity: Double

    public init(isStreaming: Bool) {
        self.isStreaming = isStreaming
        _visibleOpacity = State(initialValue: isStreaming ? 0.0 : 1.0)
    }

    public func body(content: Content) -> some View {
        content
            .opacity(reduceMotion ? (isStreaming ? 0.0 : 1.0) : visibleOpacity)
            .allowsHitTesting(!isStreaming)
            .onChange(of: isStreaming) { _, streamingNow in
                if streamingNow {
                    visibleOpacity = 0.0
                } else if reduceMotion {
                    visibleOpacity = 1.0
                } else {
                    withAnimation(.easeInOut(duration: 0.36)) {
                        visibleOpacity = 1.0
                    }
                }
            }
    }
}
