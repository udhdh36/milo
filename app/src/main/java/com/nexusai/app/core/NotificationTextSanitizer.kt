package com.nexusai.app.core

// Strips Markdown formatting into clean, single-line plain text suitable for
// Android OS notifications and in-app toasts, while preserving code identifiers
// (`foo_bar`, `__init__`), math (`2 * 3`, `2**10`), globs (`*.go`, `**/*.tmp`),
// and hashtags (`#42`).
//
// Mirrors `daemon/internal/proto/notify_text.go` so notifications stay clean
// even when connected to an older daemon or receiving legacy truncated strings.
object NotificationTextSanitizer {

    private const val MAX_SANITIZE_INPUT_CHARS = 16_384
    private const val MAX_INLINE_SCAN_SPAN = 2_048

    private fun capInputLength(raw: String): String {
        if (raw.length <= MAX_SANITIZE_INPUT_CHARS) return raw
        var end = MAX_SANITIZE_INPUT_CHARS
        if (end > 0 && Character.isHighSurrogate(raw[end - 1])) {
            end -= 1
        }
        return raw.substring(0, end)
    }

    fun stripMarkdownForNotification(raw: String): String {
        val bounded = capInputLength(raw)
        if (bounded.isBlank()) return ""
        val normalized = bounded.replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.split('\n')
        val outParts = ArrayList<String>(lines.size)

        for (line in lines) {
            var trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) continue
            if (isHorizontalRuleLine(trimmed)) continue
            if (isTableSeparatorLine(trimmed)) continue

            trimmed = stripBlockPrefixes(trimmed)
            if (trimmed.isEmpty()) continue

            if (isTableDataRow(trimmed)) {
                trimmed = flattenTableDataRow(trimmed)
                if (trimmed.isEmpty()) continue
            }

            val cleaned = collapseSpaces(stripInlineMarkdown(trimmed))
            if (cleaned.isNotEmpty()) {
                outParts.add(cleaned)
            }
        }
        return collapseSpaces(outParts.joinToString(" "))
    }

    fun formatToastMessage(title: String, body: String): String {
        val cleanTitle = stripMarkdownForNotification(title)
        val cleanBody = stripMarkdownForNotification(body)
        return when {
            cleanTitle.isEmpty() -> cleanBody
            cleanBody.isEmpty() -> cleanTitle
            else -> "$cleanTitle：$cleanBody"
        }
    }

    private fun isHorizontalRuleLine(s: String): Boolean {
        if (s.length < 3) return false
        var marker = '\u0000'
        var count = 0
        for (ch in s) {
            if (ch == ' ' || ch == '\t') continue
            if (ch != '-' && ch != '*' && ch != '_') return false
            if (marker == '\u0000') {
                marker = ch
            } else if (ch != marker) {
                return false
            }
            count++
        }
        return count >= 3
    }

    private fun isTableSeparatorLine(s: String): Boolean {
        if (!s.contains('-') || !s.contains('|')) return false
        return s.all { it == '|' || it == '-' || it == ':' || it == ' ' || it == '\t' }
    }

    private fun isTableDataRow(s: String): Boolean =
        s.contains('|') && (s.startsWith('|') || s.endsWith('|'))

    private fun flattenTableDataRow(s: String): String {
        var trimmed = s.trim()
        if (trimmed.startsWith('|')) trimmed = trimmed.substring(1)
        if (trimmed.endsWith('|') && !trimmed.endsWith("\\|")) trimmed = trimmed.substring(0, trimmed.length - 1)
        val parts = mutableListOf<String>()
        val cur = StringBuilder()
        var inCode = false
        var escaped = false
        for (ch in trimmed) {
            if (escaped) {
                if (ch == '|') cur.append('|') else cur.append('\\').append(ch)
                escaped = false
                continue
            }
            if (ch == '\\' && !inCode) {
                escaped = true
                continue
            }
            if (ch == '`') {
                inCode = !inCode
                cur.append(ch)
                continue
            }
            if (ch == '|' && !inCode) {
                val c = cur.toString().trim()
                if (c.isNotEmpty()) parts.add(c)
                cur.setLength(0)
            } else {
                cur.append(ch)
            }
        }
        if (escaped) cur.append('\\')
        val tail = cur.toString().trim()
        if (tail.isNotEmpty()) parts.add(tail)
        return parts.joinToString(" ")
    }

    private fun stripBlockPrefixes(input: String): String {
        var s = input
        while (true) {
            val before = s
            while (s.startsWith(">")) {
                s = s.substring(1).trim()
            }
            if (s.startsWith("#")) {
                var hashes = 0
                while (hashes < s.length && hashes < 6 && s[hashes] == '#') {
                    hashes++
                }
                if (hashes > 0 && hashes < s.length && (s[hashes] == ' ' || s[hashes] == '\t')) {
                    s = stripTrailingHeadingHashes(s.substring(hashes).trim())
                }
            }
            if (s.length >= 2 && (s[0] == '-' || s[0] == '*' || s[0] == '+') && (s[1] == ' ' || s[1] == '\t')) {
                s = s.substring(2).trim()
                if (s.length >= 4 && s[0] == '[' && (s[1] == ' ' || s[1] == 'x' || s[1] == 'X') && s[2] == ']' && (s[3] == ' ' || s[3] == '\t')) {
                    s = s.substring(4).trim()
                }
            }
            if (s == before) break
        }
        return s
    }

    private fun stripTrailingHeadingHashes(s: String): String {
        val trimmed = s.trimEnd(' ', '\t')
        var end = trimmed.length
        while (end > 0 && trimmed[end - 1] == '#') {
            end--
        }
        if (end < trimmed.length && end > 0 && (trimmed[end - 1] == ' ' || trimmed[end - 1] == '\t')) {
            return trimmed.substring(0, end).trim()
        }
        return s
    }

    private fun stripInlineMarkdown(s: String): String {
        val n = s.length
        val out = StringBuilder(n)
        var i = 0

        while (i < n) {
            val ch = s[i]

            // 1. Backslash-escaped markdown punctuation
            if (ch == '\\' && i + 1 < n && isEscapableMarkdownPunct(s[i + 1])) {
                out.append(s[i + 1])
                i += 2
                continue
            }

            // 2. Inline HTML <br>, <br/>, <br />
            if (ch == '<') {
                val nextIdx = matchHTMLBreakTag(s, i)
                if (nextIdx >= 0) {
                    out.append(' ')
                    i = nextIdx
                    continue
                }
            }

            // 3. Inline code span (`code` or ``code``)
            if (ch == '`') {
                var tickLen = 1
                while (i + tickLen < n && s[i + tickLen] == '`') tickLen++
                val closeIdx = findClosingBackticks(s, i + tickLen, tickLen)
                if (closeIdx >= 0) {
                    var inner = s.substring(i + tickLen, closeIdx)
                    if (inner.length >= 2 && inner.startsWith(' ') && inner.endsWith(' ') && inner.isNotBlank()) {
                        inner = inner.substring(1, inner.length - 1)
                    }
                    out.append(inner)
                    i = closeIdx + tickLen
                    continue
                }
                i += tickLen
                continue
            }

            // 4. Image ![alt](target) or Link [label](target)
            if ((ch == '!' && i + 1 < n && s[i + 1] == '[') || ch == '[') {
                val isImg = ch == '!'
                val labelStart = if (isImg) i + 2 else i + 1
                val rb = findMatchingBracket(s, labelStart)
                if (rb >= 0 && rb + 1 < n && s[rb + 1] == '(') {
                    val label = s.substring(labelStart, rb)
                    val rp = findBalancedCloseParen(s, rb + 1)
                    if (rp >= 0) {
                        val target = s.substring(rb + 2, rp)
                        if (isImg || looksLikeLinkTarget(target)) {
                            out.append(stripInlineMarkdown(label))
                            i = rp + 1
                            continue
                        }
                    } else {
                        val tail = s.substring(rb + 2)
                        if (looksLikeTruncatedLinkTail(tail)) {
                            out.append(stripInlineMarkdown(label))
                            out.append('…')
                            i = n
                            continue
                        }
                    }
                }
            }

            // 5. Inline ATX headings in legacy already-flattened single-line strings
            if (ch == '#' && (i == 0 || s[i - 1].isWhitespace())) {
                var hashes = 1
                while (i + hashes < n && hashes < 6 && s[i + hashes] == '#') hashes++
                if (((hashes in 2..6) || (hashes == 1 && i == 0)) &&
                    i + hashes < n && s[i + hashes].isWhitespace()
                ) {
                    i += hashes
                    continue
                }
            }

            // 6. Strikethrough ~~text~~ (and stray unclosed ~~)
            if (ch == '~' && i + 1 < n && s[i + 1] == '~') {
                i += 2
                continue
            }

            // 7. Bold+Italic ***text***
            if (ch == '*' && i + 2 < n && s[i + 1] == '*' && s[i + 2] == '*') {
                val closeIdx = findClosingStarRun(s, i + 3, 3)
                if (closeIdx >= 0) {
                    out.append(stripInlineMarkdown(s.substring(i + 3, closeIdx)))
                    i = closeIdx + 3
                    continue
                }
            }

            // 8. Bold **text** (and stray unclosed **, preserving globs **/*.go and exponents 2**10)
            if (ch == '*' && i + 1 < n && s[i + 1] == '*') {
                val leftIsDigit = i > 0 && isAsciiDigit(s[i - 1])
                val rightIsDigit = i + 2 < n && isAsciiDigit(s[i + 2])
                val leftIsSlash = i > 0 && (s[i - 1] == '/' || s[i - 1] == '\\')
                val rightIsSlash = i + 2 < n && (s[i + 2] == '/' || s[i + 2] == '\\')

                if ((leftIsDigit && rightIsDigit) || (leftIsSlash && rightIsSlash)) {
                    out.append("**")
                    i += 2
                    continue
                }
                val closeIdx = findClosingStarRun(s, i + 2, 2)
                if (closeIdx >= 0) {
                    out.append(stripInlineMarkdown(s.substring(i + 2, closeIdx)))
                    i = closeIdx + 2
                    continue
                }
                if (leftIsSlash || rightIsSlash) {
                    out.append("**")
                    i += 2
                    continue
                }
                i += 2
                continue
            }

            // 9. Underscore bold ___text___ / __text__ (preserving __init__ dunders)
            if (ch == '_' && i + 1 < n && s[i + 1] == '_') {
                val runLen = if (i + 2 < n && s[i + 2] == '_') 3 else 2
                val leftOk = i == 0 || !isAsciiAlnum(s[i - 1])
                if (leftOk) {
                    val closeIdx = findClosingUnderscoreRun(s, i + runLen, runLen)
                    if (closeIdx >= 0) {
                        val inner = s.substring(i + runLen, closeIdx)
                        if (runLen != 2 || !isPureAsciiIdent(inner)) {
                            out.append(stripInlineMarkdown(inner))
                            i = closeIdx + runLen
                            continue
                        }
                    }
                }
            }

            // 10. Single-delimiter italic: *text* or _text_ (preserving *.go globs & snake_case)
            if ((ch == '*' && (i + 1 >= n || s[i + 1] != '*') && !isStarDotGlob(s, i)) ||
                (ch == '_' && (i + 1 >= n || s[i + 1] != '_'))
            ) {
                val leftOk = i == 0 || (!isAsciiAlnum(s[i - 1]) && (ch != '_' || s[i - 1] != '_'))
                if (leftOk && i + 1 < n && !s[i + 1].isWhitespace() && s[i + 1] != ch) {
                    val closeIdx = findClosingSingleEmphasis(s, i + 1, ch)
                    if (closeIdx >= 0) {
                        out.append(stripInlineMarkdown(s.substring(i + 1, closeIdx)))
                        i = closeIdx + 1
                        continue
                    }
                }
            }

            out.append(ch)
            i++
        }

        return out.toString()
    }

    private fun isEscapableMarkdownPunct(c: Char): Boolean =
        c == '\\' || c == '*' || c == '_' || c == '`' || c == '~' || c == '#' ||
            c == '[' || c == ']' || c == '(' || c == ')' || c == '>' || c == '-' || c == '!' || c == '|'

    private fun isAsciiDigit(c: Char): Boolean = c in '0'..'9'

    private fun isAsciiAlnum(c: Char): Boolean =
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'

    private fun isPureAsciiIdent(s: String): Boolean =
        s.isNotEmpty() && s.all { isAsciiAlnum(it) || it == '_' }

    private fun isStarDotGlob(s: String, idx: Int): Boolean =
        idx + 2 < s.length && s[idx] == '*' && s[idx + 1] == '.' && isAsciiAlnum(s[idx + 2])

    private fun matchHTMLBreakTag(s: String, start: Int): Int {
        val n = s.length
        if (start + 3 >= n || s[start] != '<') return -1
        if ((s[start + 1] != 'b' && s[start + 1] != 'B') || (s[start + 2] != 'r' && s[start + 2] != 'R')) return -1
        var j = start + 3
        while (j < n && (s[j] == ' ' || s[j] == '\t')) j++
        if (j < n && s[j] == '/') {
            j++
            while (j < n && (s[j] == ' ' || s[j] == '\t')) j++
        }
        return if (j < n && s[j] == '>') j + 1 else -1
    }

    private fun findClosingBackticks(s: String, start: Int, tickLen: Int): Int {
        val n = minOf(s.length, start + MAX_INLINE_SCAN_SPAN)
        var j = start
        while (j < n) {
            if (s[j] != '`') {
                j++
                continue
            }
            var k = j
            while (k < s.length && s[k] == '`') k++
            if (k - j == tickLen) return j
            j = k
        }
        return -1
    }

    private fun findMatchingBracket(s: String, start: Int): Int {
        val n = minOf(s.length, start + MAX_INLINE_SCAN_SPAN)
        var depth = 1
        var j = start
        while (j < n) {
            if (s[j] == '\\' && j + 1 < n) {
                j += 2
                continue
            }
            if (s[j] == '[') {
                depth++
            } else if (s[j] == ']') {
                depth--
                if (depth == 0) return j
            }
            j++
        }
        return -1
    }

    private fun findBalancedCloseParen(s: String, openIdx: Int): Int {
        val n = minOf(s.length, openIdx + 1 + MAX_INLINE_SCAN_SPAN)
        var depth = 1
        var j = openIdx + 1
        while (j < n) {
            if (s[j] == '\\' && j + 1 < n) {
                j += 2
                continue
            }
            if (s[j] == '(') {
                depth++
            } else if (s[j] == ')') {
                depth--
                if (depth == 0) return j
            }
            j++
        }
        return -1
    }

    private fun looksLikeLinkTarget(raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty()) return false
        if (s.startsWith('<')) return true
        val first = s.substringBefore(' ').substringBefore('\t')
        val lower = first.lowercase()
        val prefixes = arrayOf("http://", "https://", "file://", "conversation://", "mailto:", "ftp://", "www.", "/", "./", "../", "#")
        if (prefixes.any { lower.startsWith(it) }) return true
        if (lower.contains("://")) return true
        return first.contains('.') || first.contains('/')
    }

    private fun looksLikeTruncatedLinkTail(tail: String): Boolean {
        val s = tail.trim()
        if (!s.endsWith("…") && !s.endsWith("...")) return false
        val lower = s.lowercase()
        val prefixes = arrayOf("http://", "https://", "file://", "conversation://", "mailto:", "/v1/", "<")
        return prefixes.any { lower.startsWith(it) }
    }

    private fun findClosingStarRun(s: String, start: Int, runLen: Int): Int {
        val n = s.length
        val limit = minOf(n, start + MAX_INLINE_SCAN_SPAN)
        var j = start
        while (j + runLen <= limit) {
            if (s[j] == '\\' && j + 1 < n) {
                j += 2
                continue
            }
            if (s[j] == '`') {
                var t = 1
                while (j + t < n && s[j + t] == '`') t++
                val closeTick = findClosingBackticks(s, j + t, t)
                j = if (closeTick >= 0) closeTick + t else j + t
                continue
            }
            if (s[j] == '*') {
                var k = j
                while (k < n && s[k] == '*') k++
                if (k - j >= runLen) {
                    val leftIsSlash = j > 0 && (s[j - 1] == '/' || s[j - 1] == '\\')
                    val rightIsSlash = k < n && (s[k] == '/' || s[k] == '\\')
                    if ((leftIsSlash && rightIsSlash) || (j > start && s[j - 1].isWhitespace() && rightIsSlash)) {
                        j = k
                        continue
                    }
                    if (runLen == 2 && k - j == 3 && j > start && !s[j - 1].isWhitespace()) {
                        return k - runLen
                    }
                    return j
                }
                j = k
                continue
            }
            j++
        }
        return -1
    }

    private fun findClosingUnderscoreRun(s: String, start: Int, runLen: Int): Int {
        val n = s.length
        if (start >= n || s[start].isWhitespace()) return -1
        val limit = minOf(n, start + MAX_INLINE_SCAN_SPAN)
        var j = start
        while (j + runLen <= limit) {
            if (s[j] == '\\' && j + 1 < n) {
                j += 2
                continue
            }
            if (s[j] == '`') {
                var t = 1
                while (j + t < n && s[j + t] == '`') t++
                val closeTick = findClosingBackticks(s, j + t, t)
                j = if (closeTick >= 0) closeTick + t else j + t
                continue
            }
            if (s[j] == '_') {
                var k = j
                while (k < n && s[k] == '_') k++
                if (k - j == runLen && j > start && !s[j - 1].isWhitespace()) {
                    val rightOk = k == n || !isAsciiAlnum(s[k])
                    if (rightOk) return j
                }
                j = k
                continue
            }
            j++
        }
        return -1
    }

    private fun findClosingSingleEmphasis(s: String, start: Int, marker: Char): Int {
        val n = s.length
        val limit = minOf(n, start + MAX_INLINE_SCAN_SPAN)
        var j = start
        while (j < limit) {
            if (s[j] == '\\' && j + 1 < n) {
                j += 2
                continue
            }
            if (s[j] == '`') {
                var t = 1
                while (j + t < n && s[j + t] == '`') t++
                val closeTick = findClosingBackticks(s, j + t, t)
                j = if (closeTick >= 0) closeTick + t else j + t
                continue
            }
            if (s[j] == marker) {
                var k = j
                while (k < n && s[k] == marker) k++
                val run = k - j
                if (run == 1) {
                    if (marker == '*' && isStarDotGlob(s, j)) {
                        j = k
                        continue
                    }
                    if (j > start && !s[j - 1].isWhitespace()) {
                        val rightOk = k == n || (!isAsciiAlnum(s[k]) && (marker != '_' || s[k] != '_'))
                        if (rightOk) return j
                    }
                } else if (run == 3 && marker == '*' && j > start && !s[j - 1].isWhitespace()) {
                    val rightOk = k == n || !isAsciiAlnum(s[k])
                    if (rightOk) return k - 1
                }
                j = k
                continue
            }
            j++
        }
        return -1
    }

    private fun collapseSpaces(s: String): String {
        val out = StringBuilder(s.length)
        var inSpace = false
        for (ch in s) {
            if (ch.isWhitespace()) {
                if (out.isNotEmpty() && !inSpace) {
                    out.append(' ')
                    inSpace = true
                }
            } else {
                out.append(ch)
                inSpace = false
            }
        }
        while (out.isNotEmpty() && out[out.length - 1] == ' ') {
            out.deleteCharAt(out.length - 1)
        }
        return out.toString()
    }
}
