package com.nexusai.app.ui.chat

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import androidx.core.content.FileProvider
import java.io.File
import java.util.Collections
import java.util.Locale
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.Selection
import android.text.Spannable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.LineHeightSpan
import android.text.style.MetricAffectingSpan
import android.text.style.ReplacementSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.ActionMode
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.graphics.ColorUtils
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.AttachmentMediaPreview
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.MiloTypography
import com.nexusai.app.core.ThemePalette
import com.nexusai.app.core.applyReadableBodyStyle
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontBold
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.AttachmentKind
import com.nexusai.app.model.ComposerAttachment
import com.nexusai.app.model.resolveThemeAccentColor
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.components.MiloToast
import kotlin.math.hypot
import kotlin.math.roundToInt

sealed class MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock()
    data class CodeBlock(val language: String, val code: String) : MdBlock()
    data class QuoteBlock(val text: String, val indentLevel: Int = 0) : MdBlock()
    data class ListItemBlock(
        val marker: String,
        val text: String,
        val isOrdered: Boolean,
        val isChecklist: Boolean = false,
        val isChecked: Boolean = false,
        val indentLevel: Int = 0,
    ) : MdBlock()
    data class TableBlock(val rows: List<List<String>>) : MdBlock()
    object DividerBlock : MdBlock()
    data class MediaBlock(val alt: String, val url: String) : MdBlock()
    data class ParagraphBlock(val text: String) : MdBlock()
}

internal sealed class MdRenderUnit {
    data class ProseRun(val blocks: List<MdBlock>) : MdRenderUnit()
    data class SingleBlock(val block: MdBlock) : MdRenderUnit()
}

/**
 * TextView subclass that repairs native selection handles / cursor registration
 * after RecyclerView ViewHolder detach + re-attach cycles.
 */
internal class SelectableProseTextView(context: Context) : AppCompatTextView(context) {
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isTextSelectable) {
            isEnabled = false
            isEnabled = true
        }
    }
}

/**
 * Zero-dependency Markdown & syntax-highlighted code block renderer tuned for
 * spacious ChatGPT/Claude mobile reading ergonomics.
 */
object ChatMarkdownRenderer {

    private val headingRegex = Regex("""^(#{1,6})\s+(.+)$""")
    private val checklistRegex = Regex("""^[-*•]\s+\[([ xX])\]\s+(.+)$""")
    private val bulletRegex = Regex("""^[-*•]\s+(.+)$""")
    private val orderedRegex = Regex("""^(\d{1,3})\.\s+(.+)$""")
    private val dividerRegex = Regex("""^(?:---+|\*\*\*+|___+)$""")
    private val tableSepCellRegex = Regex("""^:?-{2,}:?$""")
    private val inlineTokenRegex = Regex(
        """(`[^`\n]+`|\[[^\]\n]+\]\((?:<[^>\n]+>|(?:https?://|file:///|conversation://|/v1/attachments/|/(?:Users|home|var|tmp|opt|etc|Volumes)/)[^\s)]+)\)|\*\*[^\n]+?\*\*|~~[^\n]+?~~|\*[^*\s][^*\n]*?\*)""",
    )
    private val markdownLinkPartsRegex = Regex(
        """^\[([^\]\n]+)\]\((?:<([^>\n]+)>|((?:https?://|file:///|conversation://|/v1/attachments/|/(?:Users|home|var|tmp|opt|etc|Volumes)/)[^\s)]+))\)$""",
    )
    private val markdownMediaRegex = Regex("""!\[([^\]]*)\]\(([^)\n]+)\)""")

    private val commentOrStringRegex = Regex(
        """//[^\n]*|/\*[\s\S]*?\*/|#[^\n]*|"(?:\\.|[^"\\\n])*+"|'(?:\\.|[^'\\\n])*+'""",
    )
    private val annotationRegex = Regex("""@[A-Za-z_][A-Za-z0-9_]*""")
    private val keywordRegex = Regex(
        """\b(?:fun|val|var|class|data|enum|sealed|object|interface|private|internal|public|override|open|suspend|inline|return|if|else|when|for|while|in|is|as|import|package|struct|class|typename|template|bool|int|float|double|void|const|let|function|export|async|await|def|true|false|True|False|null|None|self|this|super|Unit)\b""",
    )
    private val numberRegex = Regex("""\b\d+(?:\.\d+)?[fFlL]?\b""")
    private val typeRegex = Regex("""\b[A-Z][A-Za-z0-9_]{1,}\b""")
    private val stripCodeFenceRegex = Regex("""```[A-Za-z0-9_+-]*\n?""")
    private val stripLinkRegex = Regex(
        """\[([^\]\n]+)\]\((?:<[^>\n]+>|(?:https?://|file:///|conversation://|/v1/attachments/|/(?:Users|home|var|tmp|opt|etc|Volumes)/)[^\s)]+)\)""",
    )
    private val trailingLineColRegex = Regex(":\\d+(?::\\d+)?$")

    private const val PROSE_LINE_SPACING_EXTRA_DP = 6.2f
    private const val MAX_PILL_INLINE_CODE_LEN = 26
    private const val STREAM_CODE_HIGHLIGHT_THROTTLE_MS = 150L

    internal fun countLines(text: String): Int {
        if (text.isEmpty()) return 1
        var lines = 1
        var idx = text.indexOf('\n')
        while (idx >= 0) {
            lines++
            idx = text.indexOf('\n', idx + 1)
        }
        return lines
    }

    private val orderedMarkerMeasurePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)

    private fun countIndentLevel(rawLine: String): Int {
        var spaces = 0
        for (ch in rawLine) {
            when (ch) {
                ' ' -> spaces++
                '\t' -> spaces += 2
                else -> break
            }
        }
        return (spaces / 2).coerceIn(0, 2)
    }

    private val blockCache: MutableMap<String, List<MdBlock>> = Collections.synchronizedMap(
        object : LinkedHashMap<String, List<MdBlock>>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<MdBlock>>?): Boolean = size > 128
        },
    )

    private fun countCodeFences(text: String): Int {
        var count = 0
        var idx = 0
        val len = text.length
        while (idx < len) {
            var lineStart = idx
            while (lineStart < len && (text[lineStart] == ' ' || text[lineStart] == '\t')) lineStart++
            if (lineStart + 2 < len && text[lineStart] == '`' && text[lineStart + 1] == '`' && text[lineStart + 2] == '`') {
                count++
            }
            val nextNl = text.indexOf('\n', lineStart)
            if (nextNl < 0) break
            idx = nextNl + 1
        }
        return count
    }

    /** Returns the start offset of the final code fence line in [text], or -1 if none exists. */
    private fun findLastCodeFenceLineStart(text: String): Int {
        var lastFenceLineStart = -1
        var idx = 0
        val len = text.length
        while (idx < len) {
            val rawLineStart = idx
            var s = idx
            while (s < len && (text[s] == ' ' || text[s] == '\t')) s++
            if (s + 2 < len && text[s] == '`' && text[s + 1] == '`' && text[s + 2] == '`') {
                lastFenceLineStart = rawLineStart
            }
            val nextNl = text.indexOf('\n', s)
            if (nextNl < 0) break
            idx = nextNl + 1
        }
        return lastFenceLineStart
    }

    fun tokenizeBlocks(markdown: String): List<MdBlock> {
        val normalized = if (markdown.indexOf('\r') >= 0) markdown.replace("\r\n", "\n").trim() else markdown.trim()
        if (normalized.isEmpty()) return emptyList()
        blockCache[normalized]?.let { return it }

        // Prefix block cache: during long streams, completed paragraphs before the final \n\n
        // outside unclosed code fences hit the prefix cache instead of re-parsing the whole turn.
        val splitIdx = normalized.lastIndexOf("\n\n")
        if (splitIdx > 120) {
            val prefix = normalized.substring(0, splitIdx)
            if (countCodeFences(prefix) % 2 == 0) {
                val tail = normalized.substring(splitIdx + 2)
                val prefixBlocks = blockCache[prefix] ?: parseBlocksUncached(prefix).also {
                    blockCache[prefix] = it
                }
                val combined = ArrayList<MdBlock>(prefixBlocks.size + 4).apply {
                    addAll(prefixBlocks)
                    addAll(parseBlocksUncached(tail))
                }
                blockCache[normalized] = combined
                return combined
            } else {
                // Unclosed code fence during active streaming: split right BEFORE the opening ```
                // line so all earlier completed blocks stay cached while only the growing fence parses!
                val openFenceStart = findLastCodeFenceLineStart(prefix)
                if (openFenceStart > 120) {
                    val beforeFence = normalized.substring(0, openFenceStart).trimEnd('\n')
                    if (beforeFence.isNotEmpty() && countCodeFences(beforeFence) % 2 == 0) {
                        val fenceTail = normalized.substring(openFenceStart)
                        val prefixBlocks = blockCache[beforeFence] ?: parseBlocksUncached(beforeFence).also {
                            blockCache[beforeFence] = it
                        }
                        val combined = ArrayList<MdBlock>(prefixBlocks.size + 2).apply {
                            addAll(prefixBlocks)
                            addAll(parseBlocksUncached(fenceTail))
                        }
                        blockCache[normalized] = combined
                        return combined
                    }
                }
            }
        }

        return parseBlocksUncached(normalized).also { blockCache[normalized] = it }
    }

    private fun parseBlocksUncached(normalized: String): List<MdBlock> {
        if (normalized.isEmpty()) return emptyList()
        val lines = normalized.split('\n')
        val blocks = mutableListOf<MdBlock>()
        var i = 0

        while (i < lines.size) {
            val raw = lines[i]
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                i++
                continue
            }

            if (trimmed.startsWith("```")) {
                val lang = trimmed.removePrefix("```").trim().ifEmpty { "Code" }
                val codeLines = mutableListOf<String>()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    codeLines.add(lines[i])
                    i++
                }
                if (i < lines.size && lines[i].trim().startsWith("```")) i++
                blocks.add(MdBlock.CodeBlock(language = lang, code = codeLines.joinToString("\n")))
                continue
            }

            if (dividerRegex.matches(trimmed)) {
                blocks.add(MdBlock.DividerBlock)
                i++
                continue
            }

            val headingMatch = headingRegex.find(trimmed)
            if (headingMatch != null) {
                blocks.add(
                    MdBlock.Heading(
                        level = headingMatch.groupValues[1].length,
                        text = headingMatch.groupValues[2].trim(),
                    ),
                )
                i++
                continue
            }

            if (trimmed.startsWith(">")) {
                val quoteIndent = countIndentLevel(raw)
                val quoteLines = mutableListOf<String>()
                while (i < lines.size) {
                    val qTrim = lines[i].trim()
                    if (!qTrim.startsWith(">")) break
                    quoteLines.add(qTrim.removePrefix(">").trimStart())
                    i++
                }
                val cleanedQuoteLines = quoteLines
                    .dropWhile { it.isBlank() }
                    .dropLastWhile { it.isBlank() }
                if (cleanedQuoteLines.isNotEmpty()) {
                    blocks.add(MdBlock.QuoteBlock(cleanedQuoteLines.joinToString("\n"), indentLevel = quoteIndent))
                }
                continue
            }

            if (trimmed.contains('|') && i + 1 < lines.size && isTableSeparator(lines[i + 1].trim())) {
                val tableRows = mutableListOf<List<String>>()
                tableRows.add(parseTableCells(trimmed))
                i += 2
                while (i < lines.size) {
                    val rowTrim = lines[i].trim()
                    if (rowTrim.isEmpty() || !rowTrim.contains('|') || rowTrim.startsWith("```") || rowTrim.startsWith(">")) {
                        break
                    }
                    tableRows.add(parseTableCells(rowTrim))
                    i++
                }
                if (tableRows.isNotEmpty()) {
                    blocks.add(MdBlock.TableBlock(tableRows))
                }
                continue
            }

            val checkMatch = checklistRegex.find(trimmed)
            if (checkMatch != null) {
                blocks.add(
                    MdBlock.ListItemBlock(
                        marker = "",
                        text = checkMatch.groupValues[2].trim(),
                        isOrdered = false,
                        isChecklist = true,
                        isChecked = checkMatch.groupValues[1].equals("x", ignoreCase = true),
                        indentLevel = countIndentLevel(raw),
                    ),
                )
                i++
                continue
            }

            val bulletMatch = bulletRegex.find(trimmed)
            if (bulletMatch != null) {
                val itemText = bulletMatch.groupValues[1].trim()
                val indent = countIndentLevel(raw)
                val standaloneMedia = markdownMediaRegex.matchEntire(itemText)
                if (standaloneMedia != null) {
                    val cleanUrl = cleanMediaTarget(standaloneMedia.groupValues[2])
                    if (cleanUrl.isNotEmpty()) {
                        blocks.add(MdBlock.MediaBlock(alt = standaloneMedia.groupValues[1].trim(), url = cleanUrl))
                    }
                } else if (itemText.contains("![") && itemText.contains("](")) {
                    val stripped = markdownMediaRegex.replace(itemText, "").trim()
                    if (stripped.isNotEmpty()) {
                        blocks.add(MdBlock.ListItemBlock(marker = "•", text = stripped, isOrdered = false, indentLevel = indent))
                    }
                    for (m in markdownMediaRegex.findAll(itemText)) {
                        val cleanUrl = cleanMediaTarget(m.groupValues[2])
                        if (cleanUrl.isNotEmpty()) {
                            blocks.add(MdBlock.MediaBlock(alt = m.groupValues[1].trim(), url = cleanUrl))
                        }
                    }
                } else {
                    blocks.add(
                        MdBlock.ListItemBlock(
                            marker = "•",
                            text = itemText,
                            isOrdered = false,
                            indentLevel = indent,
                        ),
                    )
                }
                i++
                continue
            }

            val orderedMatch = orderedRegex.find(trimmed)
            if (orderedMatch != null) {
                val itemText = orderedMatch.groupValues[2].trim()
                val indent = countIndentLevel(raw)
                val marker = "${orderedMatch.groupValues[1]}."
                val standaloneMedia = markdownMediaRegex.matchEntire(itemText)
                if (standaloneMedia != null) {
                    val cleanUrl = cleanMediaTarget(standaloneMedia.groupValues[2])
                    if (cleanUrl.isNotEmpty()) {
                        blocks.add(MdBlock.MediaBlock(alt = standaloneMedia.groupValues[1].trim(), url = cleanUrl))
                    }
                } else if (itemText.contains("![") && itemText.contains("](")) {
                    val stripped = markdownMediaRegex.replace(itemText, "").trim()
                    if (stripped.isNotEmpty()) {
                        blocks.add(MdBlock.ListItemBlock(marker = marker, text = stripped, isOrdered = true, indentLevel = indent))
                    }
                    for (m in markdownMediaRegex.findAll(itemText)) {
                        val cleanUrl = cleanMediaTarget(m.groupValues[2])
                        if (cleanUrl.isNotEmpty()) {
                            blocks.add(MdBlock.MediaBlock(alt = m.groupValues[1].trim(), url = cleanUrl))
                        }
                    }
                } else {
                    blocks.add(
                        MdBlock.ListItemBlock(
                            marker = marker,
                            text = itemText,
                            isOrdered = true,
                            indentLevel = indent,
                        ),
                    )
                }
                i++
                continue
            }

            val paraLines = mutableListOf<String>()
            while (i < lines.size) {
                val pTrim = lines[i].trim()
                if (pTrim.isEmpty()) break
                if (paraLines.isNotEmpty() && startsSpecialBlock(lines, i)) break
                paraLines.add(lines[i].trimEnd())
                i++
            }
            if (paraLines.isNotEmpty()) {
                val paraText = paraLines.joinToString("\n")
                if (paraText.contains("![") && paraText.contains("](")) {
                    var cursor = 0
                    for (m in markdownMediaRegex.findAll(paraText)) {
                        if (m.range.first > cursor) {
                            val prefix = paraText.substring(cursor, m.range.first).trim()
                            if (prefix.isNotEmpty()) blocks.add(MdBlock.ParagraphBlock(prefix))
                        }
                        val cleanUrl = cleanMediaTarget(m.groupValues[2])
                        if (cleanUrl.isNotEmpty()) {
                            blocks.add(MdBlock.MediaBlock(alt = m.groupValues[1].trim(), url = cleanUrl))
                        }
                        cursor = m.range.last + 1
                    }
                    if (cursor < paraText.length) {
                        val tail = paraText.substring(cursor).trim()
                        if (tail.isNotEmpty()) blocks.add(MdBlock.ParagraphBlock(tail))
                    }
                } else {
                    blocks.add(MdBlock.ParagraphBlock(paraText))
                }
            }
        }
        return blocks
    }

    private fun cleanMediaTarget(raw: String): String {
        var s = raw.trim()
        if (s.startsWith("<") && s.contains(">")) {
            return s.substring(1, s.indexOf('>')).trim()
        }
        val quoteIdx = s.indexOf(" \"")
        if (quoteIdx > 0 && s.endsWith("\"")) {
            s = s.substring(0, quoteIdx).trim()
        }
        return s
    }

    private fun startsSpecialBlock(lines: List<String>, index: Int): Boolean {
        val t = lines[index].trim()
        if (t.startsWith("```") || t.startsWith(">") || dividerRegex.matches(t)) return true
        if (headingRegex.matches(t) || checklistRegex.matches(t) || bulletRegex.matches(t) || orderedRegex.matches(t)) {
            return true
        }
        return t.contains('|') && index + 1 < lines.size && isTableSeparator(lines[index + 1].trim())
    }

    private fun isTableSeparator(line: String): Boolean {
        if (!line.contains('-')) return false
        val cells = parseTableCells(line)
        return cells.isNotEmpty() && cells.all { tableSepCellRegex.matches(it) }
    }

    private fun parseTableCells(line: String): List<String> =
        line.trim()
            .removePrefix("|")
            .removeSuffix("|")
            .split('|')
            .map { it.trim() }

    fun stripMarkdownForSearch(raw: String): String =
        (if (raw.indexOf('\r') >= 0) raw.replace("\r\n", "\n") else raw)
            .replace(stripCodeFenceRegex, "")
            .replace(stripLinkRegex, "$1")
            .replace("**", "")
            .replace("~~", "")
            .replace("`", "")

    private val SOURCE_FILE_EXTS = setOf(
        "kt", "kts", "java", "swift", "go", "py", "js", "ts", "tsx", "jsx", "rs",
        "c", "cc", "cpp", "h", "hpp", "m", "mm", "sh", "zsh", "bash", "sql",
        "json", "yaml", "yml", "toml", "xml", "md", "txt", "log", "csv", "env",
        "gradle", "properties", "pbxproj", "lock", "plist", "css", "scss", "png",
        "jpg", "jpeg", "gif", "webp", "svg", "mp4", "mov", "pdf", "zip", "tar", "gz",
    )

    private fun isLikelySchemelessWebDomain(raw: String): Boolean {
        val s = raw.trim()
        val lower = s.lowercase(Locale.US)
        if (lower.startsWith("www.") && s.length > 5 && !s.contains(' ')) return true
        if (s.contains(' ') || s.contains('\\') || s.contains('@')) return false
        val hostPart = s.substringBefore('/').substringBefore('?').substringBefore('#')
        val labels = hostPart.split('.')
        if (labels.size < 2) return false
        val tld = labels.last().lowercase(Locale.US)
        if (tld.length < 2 || tld.length > 12 || !tld.all { it in 'a'..'z' }) return false
        if (tld in SOURCE_FILE_EXTS) return false
        return labels.all { it.isNotEmpty() && it.all { c -> c.isLetterOrDigit() || c == '-' } }
    }

    /**
     * Normalizes raw markdown/user link targets into a safe, consistently-cased routable URI string,
     * or returns null if the scheme is blocked (javascript:/vbscript:/data:) or empty.
     */
    internal fun normalizeLinkUrl(raw: String): String? {
        var trimmed = raw.trim()
        if (trimmed.startsWith("<") && trimmed.endsWith(">") && trimmed.length >= 2) {
            trimmed = trimmed.substring(1, trimmed.length - 1).trim()
        }
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.US)
        if (lower.startsWith("javascript:") || lower.startsWith("vbscript:") || lower.startsWith("data:")) {
            return null
        }
        val attachIdx = lower.indexOf("/v1/attachments/")
        if (attachIdx >= 0) {
            return trimmed.substring(attachIdx)
        }
        val schemeEnd = trimmed.indexOf(':')
        if (schemeEnd > 0) {
            val scheme = trimmed.substring(0, schemeEnd).lowercase(Locale.US)
            when (scheme) {
                "https", "http" -> {
                    if (lower.startsWith("https://") || lower.startsWith("http://")) {
                        return scheme + trimmed.substring(schemeEnd)
                    }
                    return null
                }
                "mailto", "tel", "conversation", "milo", "file" -> {
                    return scheme + trimmed.substring(schemeEnd)
                }
            }
        }
        if (trimmed.startsWith("/")) {
            return trimmed
        }
        if (isLikelySchemelessWebDomain(trimmed)) {
            return "https://$trimmed"
        }
        return null
    }

    private fun extractMarkdownLinkTarget(segment: String, openParenIndex: Int): Pair<String, Int>? {
        val n = segment.length
        if (openParenIndex >= n || segment[openParenIndex] != '(') return null
        var i = openParenIndex + 1
        while (i < n && (segment[i] == ' ' || segment[i] == '\t')) i++
        if (i >= n) return null

        // Angle-bracketed target: (<https://...>) or (<path with spaces>)
        if (segment[i] == '<') {
            val closeAngle = segment.indexOf('>', i + 1)
            if (closeAngle < 0) return null
            val rawUrl = segment.substring(i + 1, closeAngle).trim()
            var j = closeAngle + 1
            while (j < n && segment[j] != ')' && segment[j] != '\n') j++
            if (j >= n || segment[j] != ')') return null
            return rawUrl to (j + 1)
        }

        // Balanced-parentheses target with optional "title" or 'title'
        var depth = 0
        val urlStart = i
        var urlEnd = -1
        while (i < n) {
            val ch = segment[i]
            if (ch == '\n') return null
            if (ch == '(') {
                depth++
            } else if (ch == ')') {
                if (depth == 0) {
                    if (urlEnd < 0) urlEnd = i
                    val rawUrl = segment.substring(urlStart, urlEnd).trim()
                    return rawUrl to (i + 1)
                }
                depth--
            } else if ((ch == ' ' || ch == '\t') && depth == 0) {
                if (urlEnd < 0) urlEnd = i
                // Allow optional quoted title before closing ')'
                var j = i + 1
                while (j < n && (segment[j] == ' ' || segment[j] == '\t')) j++
                if (j < n && (segment[j] == '"' || segment[j] == '\'')) {
                    val quote = segment[j++]
                    while (j < n && segment[j] != quote && segment[j] != '\n') {
                        if (segment[j] == '\\' && j + 1 < n) j++
                        j++
                    }
                    if (j >= n || segment[j] != quote) return null
                    j++
                    while (j < n && (segment[j] == ' ' || segment[j] == '\t')) j++
                    if (j < n && segment[j] == ')') {
                        val rawUrl = segment.substring(urlStart, urlEnd).trim()
                        return rawUrl to (j + 1)
                    }
                    return null
                } else if (j < n && segment[j] == ')') {
                    val rawUrl = segment.substring(urlStart, urlEnd).trim()
                    return rawUrl to (j + 1)
                } else {
                    return null
                }
            }
            i++
        }
        return null
    }

    private val BARE_URL_TRAILING_PUNCT = setOf(
        '.', ',', ';', ':', '!', '?', ')', ']', '}', '\'', '"',
        '，', '。', '；', '：', '！', '？', '）', '》', '】', '」', '』', '、',
    )

    private fun scanBalancedBareUrlEnd(text: String, start: Int): Int {
        val n = text.length
        var i = start
        var parenBalance = 0
        while (i < n) {
            val ch = text[i]
            if (ch.isWhitespace() || ch == '<' || ch == '>' || ch == '"' || ch == '\'' || ch == '`') break
            if (ch == '(') {
                parenBalance++
            } else if (ch == ')') {
                if (parenBalance == 0) break
                parenBalance--
            } else if (ch in "，。；：！？）》】」』、") {
                break
            }
            i++
        }
        var end = i
        while (end > start) {
            val last = text[end - 1]
            if (last == ')' && parenBalance >= 0) {
                // Keep balanced closing parens like Wiki_(topic)
                val sub = text.substring(start, end)
                val opens = sub.count { it == '(' }
                val closes = sub.count { it == ')' }
                if (closes <= opens) break
                end--
                continue
            }
            if (last in BARE_URL_TRAILING_PUNCT) {
                end--
            } else {
                break
            }
        }
        return end
    }

    /**
     * Converts bare https://, http://, www. URLs and <https://...> autolinks outside inline code
     * and existing markdown links into standard [display](normalizedUrl) markdown links.
     */
    internal fun autolinkBareUrls(segment: String): String {
        if (!segment.contains("://") && !segment.contains("www.", ignoreCase = true) && !segment.contains("mailto:", ignoreCase = true)) {
            return segment
        }
        val n = segment.length
        val out = StringBuilder(n + 24)
        var i = 0
        while (i < n) {
            val ch = segment[i]
            // Preserve inline code verbatim
            if (ch == '`') {
                val close = segment.indexOf('`', i + 1)
                if (close > i) {
                    out.append(segment, i, close + 1)
                    i = close + 1
                    continue
                }
            }
            // Preserve existing markdown links [label](target) and images ![alt](target) verbatim
            if (ch == '[' || (ch == '!' && i + 1 < n && segment[i + 1] == '[')) {
                val bracketStart = if (ch == '!') i + 1 else i
                val closeBracket = segment.indexOf(']', bracketStart + 1)
                if (closeBracket > bracketStart && closeBracket + 1 < n && segment[closeBracket + 1] == '(') {
                    val target = extractMarkdownLinkTarget(segment, closeBracket + 1)
                    if (target != null) {
                        out.append(segment, i, target.second)
                        i = target.second
                        continue
                    }
                }
            }
            // Angle-bracket autolink: <https://...>, <http://...>, <mailto:...>
            if (ch == '<') {
                val close = segment.indexOf('>', i + 1)
                if (close > i + 1) {
                    val inside = segment.substring(i + 1, close)
                    val lowerIn = inside.lowercase(Locale.US)
                    if (!inside.any { it.isWhitespace() } &&
                        (lowerIn.startsWith("https://") || lowerIn.startsWith("http://") || lowerIn.startsWith("mailto:"))
                    ) {
                        val normalized = normalizeLinkUrl(inside)
                        if (normalized != null) {
                            out.append('[').append(inside).append("](").append(normalized).append(')')
                            i = close + 1
                            continue
                        }
                    }
                }
            }
            // Bare https://, http://, or www. URL
            val prevOk = i == 0 || !segment[i - 1].let { it.isLetterOrDigit() || it == '_' || it == '/' || it == '@' }
            if (prevOk) {
                val isHttp = segment.regionMatches(i, "https://", 0, 8, ignoreCase = true) ||
                    segment.regionMatches(i, "http://", 0, 7, ignoreCase = true)
                val isWww = !isHttp && segment.regionMatches(i, "www.", 0, 4, ignoreCase = true)
                if (isHttp || isWww) {
                    val end = scanBalancedBareUrlEnd(segment, i)
                    val candidate = segment.substring(i, end)
                    val normalized = normalizeLinkUrl(candidate)
                    if (normalized != null && candidate.length >= (if (isWww) 6 else 10)) {
                        out.append('[').append(candidate).append("](").append(normalized).append(')')
                        i = end
                        continue
                    }
                }
            }
            out.append(ch)
            i++
        }
        return out.toString()
    }

    /** Pure Kotlin helper for unit tests: extracts (label, normalizedUrl) pairs from a markdown inline string. */
    internal fun extractMarkdownLinks(rawText: String): List<Pair<String, String>> {
        val text = autolinkBareUrls(rawText)
        val result = mutableListOf<Pair<String, String>>()
        val n = text.length
        var i = 0
        while (i < n) {
            if (text[i] == '`') {
                val close = text.indexOf('`', i + 1)
                if (close > i) {
                    i = close + 1
                    continue
                }
            }
            if (text[i] == '[') {
                val closeBracket = text.indexOf(']', i + 1)
                if (closeBracket > i && closeBracket + 1 < n && text[closeBracket + 1] == '(') {
                    val target = extractMarkdownLinkTarget(text, closeBracket + 1)
                    if (target != null) {
                        val norm = normalizeLinkUrl(target.first)
                        if (norm != null) {
                            result.add(text.substring(i + 1, closeBracket) to norm)
                        }
                        i = target.second
                        continue
                    }
                }
            }
            i++
        }
        return result
    }

    private fun findClickableSpanAt(widget: TextView, event: MotionEvent): ClickableSpan? {
        val spanned = widget.text as? Spanned ?: return null
        val layout: Layout = widget.layout ?: return null
        val x = event.x - widget.totalPaddingLeft + widget.scrollX
        val y = (event.y - widget.totalPaddingTop + widget.scrollY).toInt()
        if (y < 0 || y > layout.height) return null
        val line = layout.getLineForVertical(y)
        val lineLeft = layout.getLineLeft(line)
        val lineRight = layout.getLineRight(line)
        val slopPx = widget.context.dpF(8f)
        if (x < lineLeft - slopPx || x > lineRight + slopPx) return null
        val clampedX = x.coerceIn(lineLeft, lineRight)
        val off = layout.getOffsetForHorizontal(line, clampedX)
        val lineStart = layout.getLineStart(line)
        spanned.getSpans(off, off, ClickableSpan::class.java).firstOrNull()?.let { span ->
            val s = spanned.getSpanStart(span)
            val e = spanned.getSpanEnd(span)
            if (off in s until e) return span
        }
        // Handle Android getOffsetForHorizontal returning the exclusive end boundary when tapping
        // the right half of the final character of a ClickableSpan.
        if (off > lineStart) {
            spanned.getSpans(off - 1, off, ClickableSpan::class.java).firstOrNull()?.let { span ->
                val s = spanned.getSpanStart(span)
                val e = spanned.getSpanEnd(span)
                if (s < off && off <= e) return span
            }
        }
        return null
    }

    private fun triggerAncestorLongClick(view: View): Boolean {
        var cur: Any? = view
        while (cur is View) {
            if (cur.isLongClickable && cur.performLongClick()) return true
            cur = cur.parent
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    internal fun attachLinkTapSupport(tv: TextView) {
        val touchSlop = ViewConfiguration.get(tv.context).scaledTouchSlop.toFloat()
        val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
        var downX = 0f
        var downY = 0f
        var downTime = 0L
        var downLink: ClickableSpan? = null
        var longPressTriggered = false
        var dispatchingSyntheticCancel = false
        val longPressRunnable = Runnable {
            if (downLink != null) {
                downLink = null
                longPressTriggered = true
                triggerAncestorLongClick(tv)
            }
        }
        tv.setOnTouchListener { v, event ->
            if (dispatchingSyntheticCancel) return@setOnTouchListener false
            val widget = v as? TextView ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    widget.removeCallbacks(longPressRunnable)
                    longPressTriggered = false
                    val span = findClickableSpanAt(widget, event)
                    if (span != null) {
                        downLink = span
                        downX = event.x
                        downY = event.y
                        downTime = event.eventTime
                        if (!widget.isTextSelectable) {
                            // Non-selectable TextViews (e.g. Bot bubbles, streaming chat text) return false
                            // from TextView.onTouchEvent(ACTION_DOWN), so Android would never deliver ACTION_UP
                            // unless we claim the gesture when touching a link. Preserve parent long-press via timer.
                            widget.postDelayed(longPressRunnable, longPressTimeout)
                            return@setOnTouchListener true
                        }
                    } else {
                        downLink = null
                    }
                    // For selectable TextViews, return false so native text selection receives the gesture.
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (downLink != null && hypot(event.x - downX, event.y - downY) > touchSlop) {
                        widget.removeCallbacks(longPressRunnable)
                        downLink = null
                    }
                    false
                }
                MotionEvent.ACTION_UP -> {
                    widget.removeCallbacks(longPressRunnable)
                    val captured = downLink
                    downLink = null
                    val heldDuration = event.eventTime - downTime
                    if (captured != null &&
                        !longPressTriggered &&
                        heldDuration < longPressTimeout &&
                        hypot(event.x - downX, event.y - downY) <= touchSlop
                    ) {
                        val upSpan = findClickableSpanAt(widget, event) ?: captured
                        if (widget.isTextSelectable) {
                            // Cancel TextView's in-flight tap/selection gesture cleanly so handles don't pop up.
                            val cancelEv = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                            dispatchingSyntheticCancel = true
                            try {
                                widget.onTouchEvent(cancelEv)
                            } finally {
                                dispatchingSyntheticCancel = false
                                cancelEv.recycle()
                            }
                        }
                        upSpan.onClick(widget)
                        true
                    } else {
                        false
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    widget.removeCallbacks(longPressRunnable)
                    downLink = null
                    longPressTriggered = false
                    false
                }
                else -> false
            }
        }
    }

    fun formatUserText(
        context: Context,
        text: String,
        highlightQuery: String?,
        textColor: Int,
        scaleFactor: Float = AppStore.chatFontScale.scaleFactor,
    ): CharSequence {
        val p = AppStore.palette
        return buildInlineSpannable(
            context = context,
            rawText = text,
            palette = p,
            baseTextColor = textColor,
            scaleFactor = scaleFactor,
            highlightQuery = highlightQuery,
            onBubbleSurface = true,
        )
    }

    fun formatAssistantInlineText(
        context: Context,
        text: String,
        highlightQuery: String?,
        textColor: Int,
        scaleFactor: Float = AppStore.chatFontScale.scaleFactor,
    ): CharSequence {
        val p = AppStore.palette
        return buildInlineSpannable(
            context = context,
            rawText = text,
            palette = p,
            baseTextColor = textColor,
            scaleFactor = scaleFactor,
            highlightQuery = highlightQuery,
            onBubbleSurface = false,
        )
    }

    private const val MENU_ID_ASK_MILO = 0x4D494C4F

    private class CodeCardHolder(
        val headerTv: TextView,
        val codeTv: TextView,
        var currentCode: String,
        var lastLineCount: Int = 0,
        var lastHighlightUptimeMs: Long = 0L,
        var isHighlightedFinal: Boolean = false,
    )

    private class TableCardHolder(
        val tableLayout: TableLayout,
        val colCount: Int,
        val headerBg: Int,
        val rowViews: MutableList<TableRow>,
        val dividerViews: MutableList<View>,
        var renderedRows: List<List<String>>,
    )

    private class RenderedUnitTag(
        val unit: MdRenderUnit,
        val topSpaceDp: Float,
        val isDark: Boolean,
        val accentColor: Int,
        val scale: Float,
        val wrapCode: Boolean,
        val highlightQuery: String?,
        val selectableText: Boolean,
        val askLabel: String,
        val isEnglish: Boolean = MiloL10n.isEnglish,
        val streamingTailFade: Boolean = false,
        var codeHolder: CodeCardHolder? = null,
        var tableHolder: TableCardHolder? = null,
    ) {
        fun sameFullRender(other: RenderedUnitTag): Boolean =
            unit == other.unit &&
                topSpaceDp == other.topSpaceDp &&
                isDark == other.isDark &&
                accentColor == other.accentColor &&
                scale == other.scale &&
                wrapCode == other.wrapCode &&
                highlightQuery == other.highlightQuery &&
                selectableText == other.selectableText &&
                askLabel == other.askLabel &&
                isEnglish == other.isEnglish &&
                streamingTailFade == other.streamingTailFade

        fun sameVisualConfig(other: RenderedUnitTag): Boolean =
            isDark == other.isDark &&
                accentColor == other.accentColor &&
                scale == other.scale &&
                wrapCode == other.wrapCode &&
                highlightQuery == other.highlightQuery &&
                isEnglish == other.isEnglish
    }

    internal fun computeReusableMarkdownPrefixCount(
        oldBlocks: List<MdBlock>,
        newBlocks: List<MdBlock>,
    ): Int {
        val minCount = minOf(oldBlocks.size, newBlocks.size)
        var i = 0
        while (i < minCount && oldBlocks[i] == newBlocks[i]) {
            i++
        }
        return i
    }

    internal fun isProseMergeable(block: MdBlock): Boolean = when (block) {
        is MdBlock.Heading,
        is MdBlock.ParagraphBlock,
        is MdBlock.QuoteBlock -> true
        is MdBlock.ListItemBlock -> !block.isChecklist
        is MdBlock.CodeBlock,
        is MdBlock.TableBlock,
        is MdBlock.MediaBlock,
        MdBlock.DividerBlock -> false
    }

    internal fun groupBlocksIntoRenderUnits(
        blocks: List<MdBlock>,
        splitProseForStreaming: Boolean = false,
    ): List<MdRenderUnit> {
        if (blocks.isEmpty()) return emptyList()
        if (splitProseForStreaming) {
            // During active streaming (non-selectable), keep each prose block as its own unit
            // so completed prefix paragraphs hit sameFullRender in O(1) and only the tail paragraph re-spans/measures!
            val result = ArrayList<MdRenderUnit>(blocks.size)
            for (block in blocks) {
                if (isProseMergeable(block)) {
                    result.add(MdRenderUnit.ProseRun(listOf(block)))
                } else {
                    result.add(MdRenderUnit.SingleBlock(block))
                }
            }
            return result
        }
        val result = ArrayList<MdRenderUnit>(blocks.size)
        var currentProse: ArrayList<MdBlock>? = null
        for (block in blocks) {
            if (isProseMergeable(block)) {
                val run = currentProse ?: ArrayList<MdBlock>(4).also { currentProse = it }
                run.add(block)
            } else {
                currentProse?.let {
                    result.add(MdRenderUnit.ProseRun(it))
                    currentProse = null
                }
                result.add(MdRenderUnit.SingleBlock(block))
            }
        }
        currentProse?.let { result.add(MdRenderUnit.ProseRun(it)) }
        return result
    }

    private fun installSelectionToolbar(
        tv: TextView,
        askLabel: String,
        onAskAboutSelection: ((String) -> Unit)?,
    ) {
        if (onAskAboutSelection == null) {
            tv.customSelectionActionModeCallback = null
            return
        }
        tv.customSelectionActionModeCallback = object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                menu.add(0, MENU_ID_ASK_MILO, 0, askLabel)
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS or MenuItem.SHOW_AS_ACTION_WITH_TEXT)
                return true
            }

            override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
                if (menu.findItem(MENU_ID_ASK_MILO) == null) {
                    menu.add(0, MENU_ID_ASK_MILO, 0, askLabel)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS or MenuItem.SHOW_AS_ACTION_WITH_TEXT)
                }
                val allowed = intArrayOf(MENU_ID_ASK_MILO, android.R.id.copy, android.R.id.selectAll)
                for (i in menu.size() - 1 downTo 0) {
                    val item = menu.getItem(i)
                    if (item.itemId !in allowed) {
                        menu.removeItem(item.itemId)
                    } else {
                        item.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS or MenuItem.SHOW_AS_ACTION_WITH_TEXT)
                    }
                }
                return true
            }

            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                if (item.itemId == MENU_ID_ASK_MILO) {
                    val textLen = tv.text?.length ?: 0
                    val s = minOf(tv.selectionStart, tv.selectionEnd).coerceIn(0, textLen)
                    val e = maxOf(tv.selectionStart, tv.selectionEnd).coerceIn(0, textLen)
                    val selected = tv.text?.subSequence(s, e)?.toString().orEmpty()
                    mode.finish()
                    if (selected.isNotBlank()) {
                        onAskAboutSelection(selected)
                    }
                    return true
                }
                return false
            }

            override fun onDestroyActionMode(mode: ActionMode) = Unit
        }
    }

    private fun configureTextViewSelection(
        tv: TextView,
        content: CharSequence,
        selectableText: Boolean,
        isDark: Boolean,
        askLabel: String,
        onAskAboutSelection: ((String) -> Unit)?,
    ) {
        tv.highlightColor = if (isDark) 0x523B82F6 else 0x383B6EA5
        if (selectableText) {
            if (!tv.isTextSelectable) {
                tv.setTextIsSelectable(true)
            }
            tv.isFocusable = true
            tv.isFocusableInTouchMode = true
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                tv.defaultFocusHighlightEnabled = false
            }
            tv.isLongClickable = true
            installSelectionToolbar(tv, askLabel, onAskAboutSelection)
            if (!(tv.hasSelection() && tv.text?.toString() == content.toString())) {
                tv.setText(content, TextView.BufferType.SPANNABLE)
            }
        } else {
            if (tv.isTextSelectable) {
                tv.setTextIsSelectable(false)
            }
            tv.customSelectionActionModeCallback = null
            tv.isFocusable = false
            tv.isFocusableInTouchMode = false
            tv.isLongClickable = false
            tv.text = content
        }
    }

    fun triggerInlineSelectAll(container: LinearLayout): Boolean {
        fun findFirstSelectable(v: View): SelectableProseTextView? {
            if (v is SelectableProseTextView && v.visibility == View.VISIBLE && !v.text.isNullOrEmpty() && v.isTextSelectable) {
                return v
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    findFirstSelectable(v.getChildAt(i))?.let { return it }
                }
            }
            return null
        }
        val tv = findFirstSelectable(container) ?: return false
        val len = tv.text?.length ?: 0
        if (len <= 0) return false
        tv.requestFocus()
        val sp = tv.text as? Spannable ?: run {
            tv.setText(tv.text, TextView.BufferType.SPANNABLE)
            tv.text as? Spannable
        } ?: return false
        Selection.setSelection(sp, 0, len)
        tv.performLongClick()
        if (tv.hasSelection()) {
            tv.post {
                val curSp = tv.text as? Spannable ?: return@post
                if (tv.selectionStart != 0 || tv.selectionEnd != curSp.length) {
                    Selection.setSelection(curSp, 0, curSp.length)
                }
            }
            return true
        }
        return false
    }

    /**
     * Applies a subtle ink-in opacity ramp across the newest trailing characters of an actively
     * streaming prose block so emerging text glides onto the canvas softly instead of popping abruptly.
     */
    private fun applyStreamingTailFade(text: CharSequence, baseColor: Int): CharSequence {
        val len = text.length
        if (len < 3) return text
        val ssb = if (text is SpannableStringBuilder) text else SpannableStringBuilder(text)
        // Taper the final ~10 non-whitespace characters gently from 92% down to 44% alpha.
        val maxFadeChars = minOf(10, len)
        var end = len
        while (end > 0 && ssb[end - 1].isWhitespace()) {
            end--
        }
        if (end <= 1) return ssb
        var start = (end - maxFadeChars).coerceAtLeast(0)
        if (start > 0 && Character.isLowSurrogate(ssb[start])) {
            start = (start - 1).coerceAtLeast(0)
        }
        val spanLen = end - start
        if (spanLen <= 1) return ssb
        var idx = start
        while (idx < end) {
            val charCount = Character.charCount(Character.codePointAt(ssb, idx))
            val nextIdx = (idx + charCount).coerceAtMost(end)
            val progress = (idx - start).toFloat() / (spanLen - 1).coerceAtLeast(1).toFloat()
            val alpha = (242f - 102f * progress).toInt().coerceIn(140, 244)
            ssb.setSpan(
                ForegroundColorSpan(ColorUtils.setAlphaComponent(baseColor, alpha)),
                idx,
                nextIdx,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            idx = nextIdx
        }
        return ssb
    }

    fun renderInto(
        container: LinearLayout,
        text: String,
        extraCodeSnippet: String? = null,
        extraCodeLang: String? = null,
        highlightQuery: String? = null,
        selectableText: Boolean = true,
        streamingTailFade: Boolean = false,
        askLabel: String = L("询问 Milo", "Ask Milo"),
        onAskAboutSelection: ((String) -> Unit)? = null,
        onCopyCode: (String) -> Unit,
        pretokenizedBlocks: List<MdBlock>? = null,
    ) {
        val context = container.context
        val p = AppStore.palette
        val scale = AppStore.chatFontScale.scaleFactor
        val wrapCode = AppStore.codeWordWrap

        val baseBlocks = pretokenizedBlocks ?: tokenizeBlocks(text)
        val blocks: List<MdBlock> = if (!extraCodeSnippet.isNullOrBlank()) {
            ArrayList<MdBlock>(baseBlocks.size + 1).apply {
                addAll(baseBlocks)
                add(
                    MdBlock.CodeBlock(
                        language = extraCodeLang?.takeIf { it.isNotBlank() } ?: "Code",
                        code = extraCodeSnippet,
                    ),
                )
            }
        } else {
            baseBlocks
        }

        val units = groupBlocksIntoRenderUnits(
            blocks = blocks,
            splitProseForStreaming = streamingTailFade && !selectableText,
        )
        val hasMedia = blocks.any { it is MdBlock.MediaBlock }
        val siblingMediaAttachments = if (hasMedia) {
            blocks.filterIsInstance<MdBlock.MediaBlock>().map { mediaBlockToAttachment(it) }
        } else {
            emptyList()
        }
        if (container.childCount > units.size) {
            container.removeViews(units.size, container.childCount - units.size)
        }

        units.forEachIndexed { idx, unit ->
            val prevUnit = if (idx > 0) units[idx - 1] else null
            val firstBlock = when (unit) {
                is MdRenderUnit.ProseRun -> unit.blocks.firstOrNull()
                is MdRenderUnit.SingleBlock -> unit.block
            }
            val prevBlock = when (prevUnit) {
                is MdRenderUnit.ProseRun -> prevUnit.blocks.lastOrNull()
                is MdRenderUnit.SingleBlock -> prevUnit.block
                null -> null
            }
            val topSpaceDp = when {
                idx == 0 || firstBlock == null -> 0f
                firstBlock is MdBlock.Heading -> if (firstBlock.level <= 2) 19f else 15f
                firstBlock is MdBlock.CodeBlock -> 13f
                firstBlock is MdBlock.TableBlock -> 14f
                firstBlock is MdBlock.QuoteBlock -> 13f
                firstBlock is MdBlock.DividerBlock -> 14f
                firstBlock is MdBlock.ListItemBlock && prevBlock is MdBlock.ListItemBlock -> 6.5f
                firstBlock is MdBlock.ListItemBlock -> 10f
                else -> 13f
            }

            val isLastUnit = idx == units.lastIndex
            val applyTailFade = streamingTailFade && isLastUnit && !selectableText
            val desiredTag = RenderedUnitTag(
                unit = unit,
                topSpaceDp = topSpaceDp,
                isDark = p.isDark,
                accentColor = p.accent,
                scale = scale,
                wrapCode = wrapCode,
                highlightQuery = highlightQuery,
                selectableText = selectableText,
                askLabel = askLabel,
                streamingTailFade = applyTailFade,
            )

            val existing = if (idx < container.childCount) container.getChildAt(idx) else null
            val oldTag = existing?.tag as? RenderedUnitTag

            if (existing != null && oldTag != null && oldTag.sameFullRender(desiredTag)) {
                return@forEachIndexed
            }

            val targetMarginPx = if (topSpaceDp > 0f) context.dp(topSpaceDp) else 0
            if (existing != null && oldTag != null && oldTag.sameVisualConfig(desiredTag) &&
                tryUpdateUnitInPlace(existing, oldTag, desiredTag, p, targetMarginPx, onAskAboutSelection)
            ) {
                desiredTag.codeHolder = oldTag.codeHolder
                desiredTag.tableHolder = oldTag.tableHolder
                existing.tag = desiredTag
                return@forEachIndexed
            }

            val createdCodeHolder: CodeCardHolder?
            val createdTableHolder: TableCardHolder?
            val view: View = when (unit) {
                is MdRenderUnit.ProseRun -> {
                    createdCodeHolder = null
                    createdTableHolder = null
                    buildProseRunView(context, unit.blocks, p, scale, highlightQuery, selectableText, askLabel, onAskAboutSelection).also { tv ->
                        if (applyTailFade && tv is SelectableProseTextView) {
                            tv.text = applyStreamingTailFade(tv.text, p.textPrimary)
                        }
                    }
                }
                is MdRenderUnit.SingleBlock -> when (val block = unit.block) {
                    is MdBlock.ListItemBlock -> {
                        createdCodeHolder = null
                        createdTableHolder = null
                        buildChecklistView(context, block, p, scale, highlightQuery, selectableText, askLabel, onAskAboutSelection).also { row ->
                            if (applyTailFade && row is LinearLayout && row.childCount >= 2) {
                                val bodyTv = row.getChildAt(row.childCount - 1) as? SelectableProseTextView
                                if (bodyTv != null) {
                                    bodyTv.text = applyStreamingTailFade(bodyTv.text, p.textPrimary)
                                }
                            }
                        }
                    }
                    is MdBlock.DividerBlock -> {
                        createdCodeHolder = null
                        createdTableHolder = null
                        View(context).apply {
                            setBackgroundColor(p.borderStrong)
                        }
                    }
                    is MdBlock.TableBlock -> {
                        createdCodeHolder = null
                        val (tableCard, tHolder) = buildTableView(context, block.rows, p, scale, highlightQuery, selectableText, askLabel, onAskAboutSelection)
                        createdTableHolder = tHolder
                        tableCard
                    }
                    is MdBlock.CodeBlock -> {
                        val (card, holder) = buildCodeCard(
                            context = context,
                            block = block,
                            p = p,
                            scale = scale,
                            wrapCode = wrapCode,
                            highlightQuery = highlightQuery,
                            selectableText = selectableText,
                            askLabel = askLabel,
                            isActivelyStreaming = applyTailFade,
                            onAskAboutSelection = onAskAboutSelection,
                            onCopyCode = onCopyCode,
                        )
                        createdCodeHolder = holder
                        createdTableHolder = null
                        card
                    }
                    is MdBlock.Heading,
                    is MdBlock.ParagraphBlock,
                    is MdBlock.QuoteBlock -> {
                        createdCodeHolder = null
                        createdTableHolder = null
                        buildProseRunView(context, listOf(block), p, scale, highlightQuery, selectableText, askLabel, onAskAboutSelection).also { tv ->
                            if (applyTailFade && tv is SelectableProseTextView) {
                                tv.text = applyStreamingTailFade(tv.text, p.textPrimary)
                            }
                        }
                    }
                    is MdBlock.MediaBlock -> {
                        createdCodeHolder = null
                        createdTableHolder = null
                        buildMediaBlockView(context, block, p, scale, siblingMediaAttachments)
                    }
                }
            }
            desiredTag.codeHolder = createdCodeHolder
            desiredTag.tableHolder = createdTableHolder
            view.tag = desiredTag

            val lp = if (firstBlock is MdBlock.DividerBlock && unit is MdRenderUnit.SingleBlock) {
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    context.dp(0.75f).coerceAtLeast(1),
                )
            } else {
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }
            if (targetMarginPx > 0) {
                lp.topMargin = targetMarginPx
            }
            if (idx < container.childCount) {
                container.removeViewAt(idx)
                container.addView(view, idx, lp)
            } else {
                container.addView(view, lp)
            }
        }
    }

    private fun tryUpdateUnitInPlace(
        existing: View,
        oldTag: RenderedUnitTag,
        desiredTag: RenderedUnitTag,
        p: ThemePalette,
        targetMarginPx: Int,
        onAskAboutSelection: ((String) -> Unit)?,
    ): Boolean {
        val oldUnit = oldTag.unit
        val newUnit = desiredTag.unit
        val context = existing.context
        val updated = when {
            oldUnit is MdRenderUnit.ProseRun && newUnit is MdRenderUnit.ProseRun && existing is SelectableProseTextView -> {
                val baseRendered = buildProseRunSpannable(
                    context = context,
                    blocks = newUnit.blocks,
                    p = p,
                    scale = desiredTag.scale,
                    highlightQuery = desiredTag.highlightQuery,
                )
                val rendered = if (desiredTag.streamingTailFade) {
                    applyStreamingTailFade(baseRendered, p.textPrimary)
                } else {
                    baseRendered
                }
                configureTextViewSelection(
                    tv = existing,
                    content = rendered,
                    selectableText = desiredTag.selectableText,
                    isDark = p.isDark,
                    askLabel = desiredTag.askLabel,
                    onAskAboutSelection = onAskAboutSelection,
                )
                if (rendered is Spanned && rendered.getSpans(0, rendered.length, ClickableSpan::class.java).isNotEmpty()) {
                    attachLinkTapSupport(existing)
                } else {
                    existing.setOnTouchListener(null)
                }
                true
            }
            oldUnit is MdRenderUnit.SingleBlock && newUnit is MdRenderUnit.SingleBlock -> {
                val oldBlock = oldUnit.block
                val newBlock = newUnit.block
                when {
                    oldBlock is MdBlock.ListItemBlock && newBlock is MdBlock.ListItemBlock &&
                        oldBlock.marker == newBlock.marker &&
                        oldBlock.isOrdered == newBlock.isOrdered &&
                        oldBlock.isChecklist == newBlock.isChecklist &&
                        oldBlock.isChecked == newBlock.isChecked &&
                        oldBlock.indentLevel == newBlock.indentLevel &&
                        existing is LinearLayout && existing.childCount >= 2 -> {
                        val bodyTv = existing.getChildAt(existing.childCount - 1) as? SelectableProseTextView ?: return false
                        val baseRendered = buildInlineSpannable(
                            context = context,
                            rawText = newBlock.text,
                            palette = p,
                            baseTextColor = p.textPrimary,
                            scaleFactor = desiredTag.scale,
                            highlightQuery = desiredTag.highlightQuery,
                        )
                        val rendered = if (desiredTag.streamingTailFade) {
                            applyStreamingTailFade(baseRendered, p.textPrimary)
                        } else {
                            baseRendered
                        }
                        configureTextViewSelection(
                            tv = bodyTv,
                            content = rendered,
                            selectableText = desiredTag.selectableText,
                            isDark = p.isDark,
                            askLabel = desiredTag.askLabel,
                            onAskAboutSelection = onAskAboutSelection,
                        )
                        if (rendered is Spanned && rendered.getSpans(0, rendered.length, ClickableSpan::class.java).isNotEmpty()) {
                            attachLinkTapSupport(bodyTv)
                        } else {
                            bodyTv.setOnTouchListener(null)
                        }
                        true
                    }
                    oldBlock is MdBlock.CodeBlock && newBlock is MdBlock.CodeBlock &&
                        oldBlock.language == newBlock.language -> {
                        val holder = oldTag.codeHolder ?: return false
                        holder.currentCode = newBlock.code
                        val lineCount = countLines(newBlock.code)
                        if (lineCount != holder.lastLineCount) {
                            holder.lastLineCount = lineCount
                            holder.headerTv.text = L(
                                "${newBlock.language} · $lineCount 行",
                                "${newBlock.language} · $lineCount ${if (lineCount == 1) "line" else "lines"}",
                            )
                        }
                        val nowMs = android.os.SystemClock.uptimeMillis()
                        val shouldRunFullHighlight = !desiredTag.streamingTailFade ||
                            newBlock.code.length <= 320 ||
                            (nowMs - holder.lastHighlightUptimeMs >= STREAM_CODE_HIGHLIGHT_THROTTLE_MS)
                        val content: CharSequence = if (shouldRunFullHighlight) {
                            holder.lastHighlightUptimeMs = nowMs
                            holder.isHighlightedFinal = !desiredTag.streamingTailFade
                            highlightCode(newBlock.code, desiredTag.highlightQuery, p.isDark, p.accent)
                        } else {
                            holder.isHighlightedFinal = false
                            newBlock.code
                        }
                        configureTextViewSelection(
                            tv = holder.codeTv,
                            content = content,
                            selectableText = desiredTag.selectableText,
                            isDark = p.isDark,
                            askLabel = desiredTag.askLabel,
                            onAskAboutSelection = onAskAboutSelection,
                        )
                        true
                    }
                    oldBlock is MdBlock.TableBlock && newBlock is MdBlock.TableBlock -> {
                        val holder = oldTag.tableHolder ?: return false
                        val newColCount = newBlock.rows.maxOfOrNull { it.size } ?: 1
                        if (newColCount != holder.colCount || newBlock.rows.isEmpty()) return false
                        updateTableInPlace(
                            context = context,
                            holder = holder,
                            newRows = newBlock.rows,
                            p = p,
                            scale = desiredTag.scale,
                            highlightQuery = desiredTag.highlightQuery,
                            selectableText = desiredTag.selectableText,
                            selectionChanged = oldTag.selectableText != desiredTag.selectableText,
                            askLabel = desiredTag.askLabel,
                            onAskAboutSelection = onAskAboutSelection,
                        )
                        true
                    }
                    else -> false
                }
            }
            else -> false
        }
        if (!updated) return false
        (existing.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            if (lp.topMargin != targetMarginPx) {
                lp.topMargin = targetMarginPx
                existing.layoutParams = lp
            }
        }
        return true
    }

    private class BlockTopSpacingSpan(private val extraTopPx: Int) : LineHeightSpan {
        override fun chooseHeight(
            text: CharSequence,
            start: Int,
            end: Int,
            spanstartv: Int,
            lineHeight: Int,
            fm: Paint.FontMetricsInt,
        ) {
            val sp = text as? Spanned ?: return
            if (start == sp.getSpanStart(this)) {
                fm.ascent -= extraTopPx
                fm.top -= extraTopPx
            }
        }
    }

    internal data class QuoteBarGeometry(
        val barTop: Float,
        val barBottom: Float,
        val clipTop: Float,
        val clipBottom: Float,
    )

    internal fun computeQuoteBarGeometry(
        curLine: Int,
        spanFirstLine: Int,
        spanLastLine: Int,
        totalLineCount: Int,
        firstLineTop: Int,
        curLineTop: Int,
        nextLineTop: Int,
        lastLineBottom: Int,
        firstLineTopOffsetPx: Int,
        lineSpacingExtraPx: Float,
        stripeWidthPx: Float,
    ): QuoteBarGeometry {
        val capInset = stripeWidthPx * 0.5f
        val textTop = firstLineTop + firstLineTopOffsetPx
        val barTop = textTop + capInset
        val spacingTrim = if (spanLastLine < totalLineCount - 1) lineSpacingExtraPx else 0f
        val textBottom = lastLineBottom - spacingTrim
        val barBottom = (textBottom - capInset).coerceAtLeast(barTop + stripeWidthPx)
        val clipTop = if (curLine <= spanFirstLine) barTop - 1f else curLineTop.toFloat()
        val clipBottom = if (curLine >= spanLastLine) barBottom + 1f else nextLineTop.toFloat()
        return QuoteBarGeometry(
            barTop = barTop,
            barBottom = barBottom,
            clipTop = clipTop,
            clipBottom = clipBottom,
        )
    }

    private class MarkdownBulletSpan(
        private val baseIndentPx: Int,
        private val markerSlotPx: Int,
        private val dotRadiusPx: Float,
        private val dotColor: Int,
        private val hollow: Boolean = false,
        private val strokeWidthPx: Float = 0f,
    ) : LeadingMarginSpan {
        override fun getLeadingMargin(first: Boolean): Int = baseIndentPx + markerSlotPx

        override fun drawLeadingMargin(
            c: Canvas,
            p: Paint,
            x: Int,
            dir: Int,
            top: Int,
            baseline: Int,
            bottom: Int,
            text: CharSequence,
            start: Int,
            end: Int,
            first: Boolean,
            layout: Layout?,
        ) {
            val sp = text as? Spanned
            val isSpanFirstLine = if (sp != null) start == sp.getSpanStart(this) else first
            if (!isSpanFirstLine) return
            val oldStyle = p.style
            val oldColor = p.color
            val oldStroke = p.strokeWidth
            val oldAa = p.isAntiAlias
            p.style = if (hollow) Paint.Style.STROKE else Paint.Style.FILL
            if (hollow) {
                p.strokeWidth = strokeWidthPx
            }
            p.color = dotColor
            p.isAntiAlias = true
            val cx = x + dir * (baseIndentPx + markerSlotPx * 0.34f)
            val cy = baseline + p.ascent() * 0.38f
            c.drawCircle(cx, cy, dotRadiusPx, p)
            p.style = oldStyle
            p.color = oldColor
            p.strokeWidth = oldStroke
            p.isAntiAlias = oldAa
        }
    }

    private class MarkdownOrderedMarkerSpan(
        private val baseIndentPx: Int,
        private val markerSlotPx: Int,
        private val marker: String,
        private val textSizePx: Float,
        private val textColor: Int,
        private val tf: Typeface,
    ) : LeadingMarginSpan {
        override fun getLeadingMargin(first: Boolean): Int = baseIndentPx + markerSlotPx

        override fun drawLeadingMargin(
            c: Canvas,
            p: Paint,
            x: Int,
            dir: Int,
            top: Int,
            baseline: Int,
            bottom: Int,
            text: CharSequence,
            start: Int,
            end: Int,
            first: Boolean,
            layout: Layout?,
        ) {
            val sp = text as? Spanned
            val isSpanFirstLine = if (sp != null) start == sp.getSpanStart(this) else first
            if (!isSpanFirstLine) return
            val oldStyle = p.style
            val oldColor = p.color
            val oldSize = p.textSize
            val oldTf = p.typeface
            p.style = Paint.Style.FILL
            p.color = textColor
            p.textSize = textSizePx
            p.typeface = tf
            val drawX = if (dir >= 0) (x + baseIndentPx).toFloat() else (x - baseIndentPx - p.measureText(marker))
            c.drawText(marker, drawX, baseline.toFloat(), p)
            p.style = oldStyle
            p.color = oldColor
            p.textSize = oldSize
            p.typeface = oldTf
        }
    }

    private class MarkdownQuoteSpan(
        private val baseIndentPx: Int,
        private val stripeWidthPx: Float,
        private val indentPx: Int,
        private val stripeColor: Int,
        private val firstLineTopOffsetPx: Int,
        private val lineSpacingExtraPx: Float,
    ) : LeadingMarginSpan {
        override fun getLeadingMargin(first: Boolean): Int = baseIndentPx + indentPx

        override fun drawLeadingMargin(
            c: Canvas,
            p: Paint,
            x: Int,
            dir: Int,
            top: Int,
            baseline: Int,
            bottom: Int,
            text: CharSequence,
            start: Int,
            end: Int,
            first: Boolean,
            layout: Layout?,
        ) {
            val oldStyle = p.style
            val oldColor = p.color
            val oldAa = p.isAntiAlias
            p.style = Paint.Style.FILL
            p.color = stripeColor
            p.isAntiAlias = true
            val left = if (dir >= 0) (x + baseIndentPx).toFloat() else (x - baseIndentPx - stripeWidthPx).toFloat()
            val right = left + stripeWidthPx
            val r = stripeWidthPx * 0.5f

            val sp = text as? Spanned
            if (layout != null && sp != null && text.isNotEmpty() && layout.lineCount > 0) {
                val spanStart = sp.getSpanStart(this)
                val spanEnd = sp.getSpanEnd(this)
                if (spanStart >= 0 && spanEnd > spanStart) {
                    val lastCharIdx = (spanEnd - 1).coerceIn(spanStart, text.length - 1)
                    val contentEndIdx = if (lastCharIdx > spanStart && text[lastCharIdx] == '\n') {
                        lastCharIdx - 1
                    } else {
                        lastCharIdx
                    }
                    val spanFirstLine = layout.getLineForOffset(spanStart).coerceIn(0, layout.lineCount - 1)
                    val spanLastLine = layout.getLineForOffset(contentEndIdx).coerceIn(spanFirstLine, layout.lineCount - 1)
                    val curLine = layout.getLineForOffset(start.coerceIn(0, text.length - 1))
                        .coerceIn(0, layout.lineCount - 1)
                    if (curLine in spanFirstLine..spanLastLine) {
                        val nextLineTop = if (curLine < layout.lineCount - 1) {
                            layout.getLineTop(curLine + 1)
                        } else {
                            layout.getLineBottom(curLine)
                        }
                        val geom = computeQuoteBarGeometry(
                            curLine = curLine,
                            spanFirstLine = spanFirstLine,
                            spanLastLine = spanLastLine,
                            totalLineCount = layout.lineCount,
                            firstLineTop = layout.getLineTop(spanFirstLine),
                            curLineTop = layout.getLineTop(curLine),
                            nextLineTop = nextLineTop,
                            lastLineBottom = layout.getLineBottom(spanLastLine),
                            firstLineTopOffsetPx = firstLineTopOffsetPx,
                            lineSpacingExtraPx = lineSpacingExtraPx,
                            stripeWidthPx = stripeWidthPx,
                        )
                        val saveCount = c.save()
                        c.clipRect(left - 1f, geom.clipTop, right + 1f, geom.clipBottom)
                        c.drawRoundRect(left, geom.barTop, right, geom.barBottom, r, r, p)
                        c.restoreToCount(saveCount)
                        p.style = oldStyle
                        p.color = oldColor
                        p.isAntiAlias = oldAa
                        return
                    }
                }
            }

            val lineTop = if (first) (top + firstLineTopOffsetPx + r) else top.toFloat()
            val lineBottom = bottom.toFloat().coerceAtLeast(lineTop + 1f)
            c.drawRoundRect(left, lineTop, right, lineBottom, r, r, p)
            p.style = oldStyle
            p.color = oldColor
            p.isAntiAlias = oldAa
        }
    }

    private fun buildProseRunSpannable(
        context: Context,
        blocks: List<MdBlock>,
        p: ThemePalette,
        scale: Float,
        highlightQuery: String?,
    ): SpannableStringBuilder {
        val builder = SpannableStringBuilder()
        val dm = context.resources.displayMetrics
        blocks.forEachIndexed { bIdx, block ->
            val blockStart = builder.length
            val prev = if (bIdx > 0) blocks[bIdx - 1] else null
            val extraTopPx = if (bIdx == 0) {
                0
            } else {
                val spacingDp = when {
                    block is MdBlock.Heading -> if (block.level <= 2) 13.5f else 9.5f
                    block is MdBlock.ListItemBlock && prev is MdBlock.ListItemBlock -> 1.0f
                    block is MdBlock.ListItemBlock -> 5.0f
                    block is MdBlock.QuoteBlock -> 7.5f
                    else -> 7.5f
                }
                context.dp(spacingDp)
            }

            val rawText = when (block) {
                is MdBlock.Heading -> block.text
                is MdBlock.ParagraphBlock -> block.text
                is MdBlock.ListItemBlock -> block.text
                is MdBlock.QuoteBlock -> block.text
                else -> ""
            }
            val baseColor = if (block is MdBlock.QuoteBlock) p.textSecondary else p.textPrimary
            val inlineRendered = buildInlineSpannable(
                context = context,
                rawText = rawText,
                palette = p,
                baseTextColor = baseColor,
                scaleFactor = scale,
                highlightQuery = highlightQuery,
            )
            builder.append(inlineRendered)
            val textEnd = builder.length
            if (bIdx < blocks.lastIndex) {
                builder.append('\n')
            }
            val paraSpanEnd = builder.length

            if (textEnd > blockStart) {
                when (block) {
                    is MdBlock.Heading -> {
                        val headingSp = when (block.level) {
                            1 -> 21.5f
                            2 -> 19.2f
                            3 -> 17.2f
                            else -> 16.2f
                        }
                        val headingPx = TypedValue.applyDimension(
                            TypedValue.COMPLEX_UNIT_SP,
                            headingSp * scale,
                            dm,
                        ).roundToInt()
                        builder.setSpan(
                            AbsoluteSizeSpan(headingPx, false),
                            blockStart,
                            textEnd,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                        builder.setSpan(
                            CustomTypefaceSpan(if (block.level <= 2) fontBold else fontSemibold),
                            blockStart,
                            textEnd,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                    }
                    is MdBlock.QuoteBlock -> {
                        val quotePx = TypedValue.applyDimension(
                            TypedValue.COMPLEX_UNIT_SP,
                            15.0f * scale,
                            dm,
                        ).roundToInt()
                        builder.setSpan(
                            AbsoluteSizeSpan(quotePx, false),
                            blockStart,
                            textEnd,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                    }
                    else -> Unit
                }
            }

            if (paraSpanEnd > blockStart) {
                if (extraTopPx > 0) {
                    builder.setSpan(
                        BlockTopSpacingSpan(extraTopPx),
                        blockStart,
                        paraSpanEnd,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                }
                when (block) {
                    is MdBlock.ListItemBlock -> {
                        val baseIndentPx = if (block.indentLevel > 0) {
                            context.dp(14f * scale * block.indentLevel)
                        } else {
                            0
                        }
                        if (block.isOrdered) {
                            val markerPx = TypedValue.applyDimension(
                                TypedValue.COMPLEX_UNIT_SP,
                                15.2f * scale,
                                dm,
                            )
                            orderedMarkerMeasurePaint.textSize = markerPx
                            orderedMarkerMeasurePaint.typeface = fontSemibold
                            val measuredMarkerW = orderedMarkerMeasurePaint.measureText(block.marker)
                            val markerSlotPx = maxOf(
                                context.dp(24f * scale),
                                (measuredMarkerW + context.dpF(7f * scale)).roundToInt(),
                            )
                            builder.setSpan(
                                MarkdownOrderedMarkerSpan(
                                    baseIndentPx = baseIndentPx,
                                    markerSlotPx = markerSlotPx,
                                    marker = block.marker,
                                    textSizePx = markerPx,
                                    textColor = p.textPrimary,
                                    tf = fontSemibold,
                                ),
                                blockStart,
                                paraSpanEnd,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                            )
                        } else {
                            val hollow = block.indentLevel > 0
                            builder.setSpan(
                                MarkdownBulletSpan(
                                    baseIndentPx = baseIndentPx,
                                    markerSlotPx = context.dp(20f * scale),
                                    dotRadiusPx = context.dpF((if (hollow) 2.2f else 2.5f) * scale),
                                    dotColor = if (hollow) p.textSecondary else p.textPrimary,
                                    hollow = hollow,
                                    strokeWidthPx = context.dpF(1.3f),
                                ),
                                blockStart,
                                paraSpanEnd,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                            )
                        }
                    }
                    is MdBlock.QuoteBlock -> {
                        val baseIndentPx = if (block.indentLevel > 0) {
                            context.dp(12f * scale * block.indentLevel)
                        } else {
                            0
                        }
                        builder.setSpan(
                            MarkdownQuoteSpan(
                                baseIndentPx = baseIndentPx,
                                stripeWidthPx = context.dpF(3f),
                                indentPx = context.dp(15f),
                                stripeColor = p.accent,
                                firstLineTopOffsetPx = extraTopPx,
                                lineSpacingExtraPx = context.dpF(PROSE_LINE_SPACING_EXTRA_DP),
                            ),
                            blockStart,
                            paraSpanEnd,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                    }
                    else -> Unit
                }
            }
        }
        return builder
    }

    private fun buildProseRunView(
        context: Context,
        blocks: List<MdBlock>,
        p: ThemePalette,
        scale: Float,
        highlightQuery: String?,
        selectableText: Boolean,
        askLabel: String,
        onAskAboutSelection: ((String) -> Unit)?,
    ): View = SelectableProseTextView(context).apply {
        val rendered = buildProseRunSpannable(context, blocks, p, scale, highlightQuery)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.0f * scale)
        applyReadableBodyStyle()
        setTextColor(p.textPrimary)
        setLineSpacing(context.dpF(PROSE_LINE_SPACING_EXTRA_DP), 1f)
        configureTextViewSelection(
            tv = this,
            content = rendered,
            selectableText = selectableText,
            isDark = p.isDark,
            askLabel = askLabel,
            onAskAboutSelection = onAskAboutSelection,
        )
        if (rendered.getSpans(0, rendered.length, ClickableSpan::class.java).isNotEmpty()) {
            attachLinkTapSupport(this)
        }
    }

    private fun buildChecklistView(
        context: Context,
        block: MdBlock.ListItemBlock,
        p: ThemePalette,
        scale: Float,
        highlightQuery: String?,
        selectableText: Boolean,
        askLabel: String,
        onAskAboutSelection: ((String) -> Unit)?,
    ): View {
        val nestedStartPad = if (block.indentLevel > 0) context.dp(14f * scale * block.indentLevel) else 0
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(nestedStartPad, 0, 0, 0)
        }
        val boxSize = context.dp(15.5f * scale)
        val markerHolder = FrameLayout(context)
        val box = FrameLayout(context).apply {
            background = if (block.isChecked) {
                roundedBg(p.accent, context.dpF(4.5f))
            } else {
                roundedBg(0x00000000, context.dpF(4.5f), context.dp(1.25f).coerceAtLeast(1), p.textMuted)
            }
            if (block.isChecked) {
                addView(
                    ImageView(context).apply {
                        val checkSz = context.dp(10f * scale)
                        layoutParams = FrameLayout.LayoutParams(checkSz, checkSz, Gravity.CENTER)
                        setImageDrawable(AppIconDrawable(AppIcon.CHECK, p.onAccent, context.dpF(2.0f)))
                    },
                )
            }
        }
        markerHolder.addView(
            box,
            FrameLayout.LayoutParams(boxSize, boxSize, Gravity.START or Gravity.TOP).apply {
                topMargin = context.dp(3.5f * scale)
            },
        )
        row.addView(
            markerHolder,
            LinearLayout.LayoutParams(context.dp(22f * scale), LinearLayout.LayoutParams.WRAP_CONTENT),
        )

        row.addView(
            SelectableProseTextView(context).apply {
                val rendered = buildInlineSpannable(context, block.text, p, p.textPrimary, scale, highlightQuery)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.0f * scale)
                applyReadableBodyStyle()
                setTextColor(p.textPrimary)
                setLineSpacing(context.dpF(PROSE_LINE_SPACING_EXTRA_DP), 1f)
                configureTextViewSelection(
                    tv = this,
                    content = rendered,
                    selectableText = selectableText,
                    isDark = p.isDark,
                    askLabel = askLabel,
                    onAskAboutSelection = onAskAboutSelection,
                )
                if (rendered is Spanned && rendered.getSpans(0, rendered.length, ClickableSpan::class.java).isNotEmpty()) {
                    attachLinkTapSupport(this)
                }
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        return row
    }

    private fun mediaBlockToAttachment(block: MdBlock.MediaBlock): ComposerAttachment {
        val target = block.url.trim()
        val lower = target.substringBefore('?').lowercase(java.util.Locale.US)
        val ext = lower.substringAfterLast('.', "")
        val isVideo = ext in setOf("mp4", "mov", "m4v", "webm", "mkv", "avi", "3gp", "mpeg", "mpg")
        val fallbackName = block.alt.trim().ifEmpty {
            target.substringBefore('?').substringAfterLast('/').ifEmpty { "media" }
        }
        return ComposerAttachment(
            id = "md_${target.hashCode()}",
            kind = if (isVideo) AttachmentKind.VIDEO else AttachmentKind.IMAGE,
            name = fallbackName,
            uriString = target,
            remotePath = if (target.contains("/v1/attachments/")) target else null,
        )
    }

    private fun buildMediaBlockView(
        context: Context,
        block: MdBlock.MediaBlock,
        p: ThemePalette,
        scale: Float,
        siblingMedia: List<ComposerAttachment> = emptyList(),
    ): View {
        val att = mediaBlockToAttachment(block)
        val isVideo = att.kind == AttachmentKind.VIDEO
        val galleryItems = siblingMedia.ifEmpty { listOf(att) }
        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val cardW = context.dp(240f)
        val cardH = context.dp(168f)
        val card = FrameLayout(context).apply {
            background = roundedBg(p.bgElevated, context.dpF(14f), context.dp(0.75f).coerceAtLeast(1), p.borderStrong)
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, context.dpF(14f))
                }
            }
            setOnClickListener {
                AttachmentMediaPreview.openOrPreviewAttachment(context, att, galleryItems)
            }
        }
        val thumbIv = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        card.addView(thumbIv, FrameLayout.LayoutParams(cardW, cardH))
        val spinner = ProgressBar(context).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(p.textMuted)
        }
        card.addView(spinner, FrameLayout.LayoutParams(context.dp(24f), context.dp(24f), Gravity.CENTER))
        val retryBadge = TextView(context).apply {
            text = L("加载失败 · 点按重试", "Failed to load · Tap to retry")
            textSize = 12f
            typeface = fontMedium
            setTextColor(p.textSecondary)
            setPadding(context.dp(12f), context.dp(6f), context.dp(12f), context.dp(6f))
            background = roundedBg(p.bgSurface, context.dpF(12f), context.dp(0.75f).coerceAtLeast(1), p.borderStrong)
            visibility = View.GONE
        }
        card.addView(retryBadge, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        val playOverlay = if (isVideo) {
            FrameLayout(context).apply {
                background = roundedBg(0x99000000.toInt(), context.dpF(17f))
                addView(
                    ImageView(context).apply {
                        setImageDrawable(AppIconDrawable(AppIcon.PLAY, 0xFFFFFFFF.toInt(), context.dpF(1.9f)))
                    },
                    FrameLayout.LayoutParams(context.dp(15f), context.dp(15f), Gravity.CENTER).apply {
                        marginStart = context.dp(1.5f)
                    },
                )
            }.also {
                card.addView(it, FrameLayout.LayoutParams(context.dp(34f), context.dp(34f), Gravity.CENTER))
            }
        } else null
        val durBadge = if (isVideo) {
            TextView(context).apply {
                textSize = MiloTypography.BADGE
                typeface = android.graphics.Typeface.MONOSPACE
                fontFeatureSettings = "tnum"
                setTextColor(0xFFFFFFFF.toInt())
                setPadding(context.dp(6f), context.dp(2f), context.dp(6f), context.dp(2f))
                background = roundedBg(0xAE000000.toInt(), context.dpF(8f))
                visibility = View.GONE
            }.also {
                card.addView(
                    it,
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                        bottomMargin = context.dp(6f)
                        marginEnd = context.dp(6f)
                    },
                )
            }
        } else null
        fun loadThumb() {
            spinner.visibility = View.VISIBLE
            retryBadge.visibility = View.GONE
            playOverlay?.visibility = View.GONE
            AttachmentMediaPreview.bindThumbnail(
                imageView = thumbIv,
                attachment = att,
                reqWidthPx = cardW * 2,
                reqHeightPx = cardH * 2,
                onDurationLoaded = { dur ->
                    durBadge?.text = dur
                    durBadge?.visibility = View.VISIBLE
                },
            ) { ok ->
                spinner.visibility = View.GONE
                if (ok) {
                    retryBadge.visibility = View.GONE
                    playOverlay?.visibility = View.VISIBLE
                } else {
                    retryBadge.visibility = View.VISIBLE
                    playOverlay?.visibility = View.GONE
                }
            }
        }
        retryBadge.setOnClickListener {
            loadThumb()
        }
        loadThumb()
        wrapper.addView(card, LinearLayout.LayoutParams(cardW, cardH))
        if (block.alt.isNotBlank()) {
            wrapper.addView(
                TextView(context).apply {
                    text = block.alt
                    textSize = 12.5f * scale
                    typeface = fontRegular
                    setTextColor(p.textMuted)
                    setPadding(context.dp(2f), context.dp(4f), context.dp(2f), 0)
                },
            )
        }
        return wrapper
    }

    private fun buildTableCellView(
        context: Context,
        cellText: String,
        isHeader: Boolean,
        p: ThemePalette,
        scale: Float,
        highlightQuery: String?,
        selectableText: Boolean,
        askLabel: String,
        onAskAboutSelection: ((String) -> Unit)?,
    ): SelectableProseTextView = SelectableProseTextView(context).apply {
        val rendered = buildInlineSpannable(context, cellText, p, p.textPrimary, scale * 0.94f, highlightQuery)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.2f * scale)
        typeface = if (isHeader) fontSemibold else fontRegular
        applyReadableBodyStyle()
        setTextColor(p.textPrimary)
        setPadding(
            context.dp(11f),
            context.dp(if (isHeader) 9.5f else 9f),
            context.dp(11f),
            context.dp(if (isHeader) 9.5f else 9f),
        )
        minWidth = context.dp(72f)
        maxWidth = context.dp(220f)
        setLineSpacing(context.dpF(3.8f), 1f)
        configureTextViewSelection(
            tv = this,
            content = rendered,
            selectableText = selectableText,
            isDark = p.isDark,
            askLabel = askLabel,
            onAskAboutSelection = onAskAboutSelection,
        )
        if (rendered is Spanned && rendered.getSpans(0, rendered.length, ClickableSpan::class.java).isNotEmpty()) {
            attachLinkTapSupport(this)
        }
    }

    private fun buildTableRowView(
        context: Context,
        cells: List<String>,
        colCount: Int,
        isHeader: Boolean,
        headerBg: Int,
        p: ThemePalette,
        scale: Float,
        highlightQuery: String?,
        selectableText: Boolean,
        askLabel: String,
        onAskAboutSelection: ((String) -> Unit)?,
    ): TableRow {
        val tableRow = TableRow(context).apply {
            if (isHeader) {
                setBackgroundColor(headerBg)
            }
        }
        for (c in 0 until colCount) {
            val cellText = cells.getOrElse(c) { "" }
            tableRow.addView(
                buildTableCellView(context, cellText, isHeader, p, scale, highlightQuery, selectableText, askLabel, onAskAboutSelection),
                TableRow.LayoutParams(
                    TableRow.LayoutParams.WRAP_CONTENT,
                    TableRow.LayoutParams.WRAP_CONTENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                },
            )
        }
        return tableRow
    }

    private fun updateTableInPlace(
        context: Context,
        holder: TableCardHolder,
        newRows: List<List<String>>,
        p: ThemePalette,
        scale: Float,
        highlightQuery: String?,
        selectableText: Boolean,
        selectionChanged: Boolean,
        askLabel: String,
        onAskAboutSelection: ((String) -> Unit)?,
    ) {
        val oldRows = holder.renderedRows
        val tableLayout = holder.tableLayout
        // Remove any excess trailing rows & their preceding dividers if table shrank
        while (holder.rowViews.size > newRows.size) {
            val lastRow = holder.rowViews.removeAt(holder.rowViews.lastIndex)
            tableLayout.removeView(lastRow)
            if (holder.dividerViews.size >= holder.rowViews.size && holder.dividerViews.isNotEmpty()) {
                val lastDiv = holder.dividerViews.removeAt(holder.dividerViews.lastIndex)
                tableLayout.removeView(lastDiv)
            }
        }
        for (r in newRows.indices) {
            val newCells = newRows[r]
            if (r < holder.rowViews.size) {
                val prevCells = oldRows.getOrNull(r)
                if (!selectionChanged && prevCells == newCells) continue
                val rowView = holder.rowViews[r]
                for (c in 0 until holder.colCount) {
                    val newText = newCells.getOrElse(c) { "" }
                    val prevText = prevCells?.getOrElse(c) { "" }
                    if (!selectionChanged && prevText == newText) continue
                    val cellTv = rowView.getChildAt(c) as? SelectableProseTextView ?: continue
                    val rendered = buildInlineSpannable(context, newText, p, p.textPrimary, scale * 0.94f, highlightQuery)
                    configureTextViewSelection(
                        tv = cellTv,
                        content = rendered,
                        selectableText = selectableText,
                        isDark = p.isDark,
                        askLabel = askLabel,
                        onAskAboutSelection = onAskAboutSelection,
                    )
                    if (rendered is Spanned && rendered.getSpans(0, rendered.length, ClickableSpan::class.java).isNotEmpty()) {
                        attachLinkTapSupport(cellTv)
                    } else {
                        cellTv.setOnTouchListener(null)
                    }
                }
            } else {
                // Append divider after previous last row
                if (r > 0) {
                    val prevIsHeader = (r - 1) == 0
                    val divColor = if (prevIsHeader) p.borderStrong else p.border
                    val divH = if (prevIsHeader) context.dp(0.9f).coerceAtLeast(1) else context.dp(0.6f).coerceAtLeast(1)
                    val divView = View(context).apply { setBackgroundColor(divColor) }
                    holder.dividerViews.add(divView)
                    tableLayout.addView(
                        divView,
                        TableLayout.LayoutParams(TableLayout.LayoutParams.MATCH_PARENT, divH),
                    )
                }
                val newRow = buildTableRowView(
                    context = context,
                    cells = newCells,
                    colCount = holder.colCount,
                    isHeader = r == 0,
                    headerBg = holder.headerBg,
                    p = p,
                    scale = scale,
                    highlightQuery = highlightQuery,
                    selectableText = selectableText,
                    askLabel = askLabel,
                    onAskAboutSelection = onAskAboutSelection,
                )
                holder.rowViews.add(newRow)
                tableLayout.addView(
                    newRow,
                    TableLayout.LayoutParams(
                        TableLayout.LayoutParams.MATCH_PARENT,
                        TableLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }
        }
        holder.renderedRows = newRows
    }

    private fun buildTableView(
        context: Context,
        rows: List<List<String>>,
        p: ThemePalette,
        scale: Float,
        highlightQuery: String?,
        selectableText: Boolean,
        askLabel: String,
        onAskAboutSelection: ((String) -> Unit)?,
    ): Pair<View, TableCardHolder> {
        val colCount = rows.maxOfOrNull { it.size } ?: 1
        val tableLayout = TableLayout(context).apply {
            isStretchAllColumns = true
            isShrinkAllColumns = false
        }
        val headerBg = ColorUtils.blendARGB(p.bgChat, p.bgElevated, if (p.isDark) 0.78f else 0.92f)
        val rowViews = ArrayList<TableRow>(rows.size)
        val dividerViews = ArrayList<View>(maxOf(0, rows.size - 1))
        rows.forEachIndexed { rowIdx, cells ->
            val isHeader = rowIdx == 0
            val tableRow = buildTableRowView(
                context = context,
                cells = cells,
                colCount = colCount,
                isHeader = isHeader,
                headerBg = headerBg,
                p = p,
                scale = scale,
                highlightQuery = highlightQuery,
                selectableText = selectableText,
                askLabel = askLabel,
                onAskAboutSelection = onAskAboutSelection,
            )
            rowViews.add(tableRow)
            tableLayout.addView(
                tableRow,
                TableLayout.LayoutParams(
                    TableLayout.LayoutParams.MATCH_PARENT,
                    TableLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            if (rowIdx < rows.lastIndex) {
                val divColor = if (isHeader) p.borderStrong else p.border
                val divH = if (isHeader) context.dp(0.9f).coerceAtLeast(1) else context.dp(0.6f).coerceAtLeast(1)
                val divView = View(context).apply { setBackgroundColor(divColor) }
                dividerViews.add(divView)
                tableLayout.addView(
                    divView,
                    TableLayout.LayoutParams(TableLayout.LayoutParams.MATCH_PARENT, divH),
                )
            }
        }
        val radiusPx = context.dpF(12f)
        val strokePx = context.dp(0.65f).coerceAtLeast(1)
        val hScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = true
            isHorizontalFadingEdgeEnabled = true
            setFadingEdgeLength(context.dp(20f))
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(
                tableLayout,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT),
            )
        }
        val swipeHintPill = TextView(context).apply {
            text = L("滑动 →", "Scroll →")
            textSize = MiloTypography.BADGE
            typeface = fontMedium
            setTextColor(p.textSecondary)
            background = roundedBg(
                fillColor = if (p.isDark) 0xE62A2A2A.toInt() else 0xEBFFFFFF.toInt(),
                radiusPx = context.dpF(9f),
                strokeWidthPx = context.dp(0.5f).coerceAtLeast(1),
                strokeColor = p.borderStrong,
            )
            setPadding(context.dp(7f), context.dp(2f), context.dp(7f), context.dp(2f))
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }
        val updateSwipeHint = {
            val canScrollRight = hScroll.canScrollHorizontally(1)
            swipeHintPill.visibility = if (canScrollRight) View.VISIBLE else View.GONE
        }
        hScroll.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            hScroll.post(updateSwipeHint)
        }
        hScroll.setOnScrollChangeListener { _, _, _, _, _ ->
            updateSwipeHint()
        }
        val card = FrameLayout(context).apply {
            background = roundedBg(
                fillColor = p.bgSurface,
                radiusPx = radiusPx,
            )
            foreground = roundedBg(
                fillColor = android.graphics.Color.TRANSPARENT,
                radiusPx = radiusPx,
                strokeWidthPx = strokePx,
                strokeColor = p.borderStrong,
            )
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
                }
            }
            addView(
                hScroll,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT),
            )
            addView(
                swipeHintPill,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.END,
                ).apply {
                    topMargin = context.dp(6f)
                    marginEnd = context.dp(6f)
                },
            )
        }
        val holder = TableCardHolder(
            tableLayout = tableLayout,
            colCount = colCount,
            headerBg = headerBg,
            rowViews = rowViews,
            dividerViews = dividerViews,
            renderedRows = rows,
        )
        return card to holder
    }

    private fun buildCodeCard(
        context: Context,
        block: MdBlock.CodeBlock,
        p: ThemePalette,
        scale: Float,
        wrapCode: Boolean,
        highlightQuery: String?,
        selectableText: Boolean,
        askLabel: String,
        isActivelyStreaming: Boolean = false,
        onAskAboutSelection: ((String) -> Unit)?,
        onCopyCode: (String) -> Unit,
    ): Pair<View, CodeCardHolder> {
        val codeCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(p.codeBg, context.dpF(14f), context.dp(0.5f).coerceAtLeast(1), 0x1EFFFFFF)
        }
        val lineCount = countLines(block.code)
        val codeHead = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(14f), context.dp(9f), context.dp(10f), context.dp(8f))
        }
        val headerTv = TextView(context).apply {
            text = L(
                "${block.language} · $lineCount 行",
                "${block.language} · $lineCount ${if (lineCount == 1) "line" else "lines"}",
            )
            textSize = 11.5f
            typeface = fontMedium
            setTextColor(0xFF8E8E8E.toInt())
        }
        codeHead.addView(
            headerTv,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        val copyChip = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg(0x16FFFFFF, context.dpF(8f))
            setPadding(context.dp(9f), context.dp(4f), context.dp(9f), context.dp(4f))
        }
        val copyIconView = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(context.dp(12f), context.dp(12f)).apply {
                marginEnd = context.dp(4f)
            }
            setImageDrawable(AppIconDrawable(AppIcon.COPY, 0xFFD4D4D4.toInt(), context.dpF(1.8f)))
        }
        val copyLabel = TextView(context).apply {
            text = L("复制", "Copy")
            textSize = 11f
            typeface = fontMedium
            setTextColor(0xFFD4D4D4.toInt())
        }
        copyChip.addView(copyIconView)
        copyChip.addView(copyLabel)
        codeHead.addView(copyChip)

        codeCard.addView(codeHead)
        codeCard.addView(
            View(context).apply { setBackgroundColor(0x16FFFFFF) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.dp(0.5f).coerceAtLeast(1)),
        )

        val codeTv = SelectableProseTextView(context).apply {
            val highlighted = highlightCode(block.code, highlightQuery, p.isDark, p.accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f * scale)
            typeface = Typeface.MONOSPACE
            setTextColor(p.codeText)
            setLineSpacing(context.dpF(3.5f), 1f)
            setPadding(context.dp(14f), context.dp(11f), context.dp(14f), context.dp(13f))
            setHorizontallyScrolling(!wrapCode)
            configureTextViewSelection(
                tv = this,
                content = highlighted,
                selectableText = selectableText,
                isDark = p.isDark,
                askLabel = askLabel,
                onAskAboutSelection = onAskAboutSelection,
            )
        }
        val holder = CodeCardHolder(
            headerTv = headerTv,
            codeTv = codeTv,
            currentCode = block.code,
            lastLineCount = lineCount,
            lastHighlightUptimeMs = android.os.SystemClock.uptimeMillis(),
            isHighlightedFinal = !isActivelyStreaming,
        )
        var resetRunnable: Runnable? = null
        val copiedAccent = resolveThemeAccentColor(
            preset = AppStore.userBubblePreset,
            customColor = AppStore.customUserBubbleColor,
            isDarkTheme = true,
        )
        copyChip.setOnClickListener { btn ->
            onCopyCode(holder.currentCode)
            copyLabel.text = L("已复制", "Copied")
            copyLabel.setTextColor(copiedAccent)
            copyIconView.setImageDrawable(AppIconDrawable(AppIcon.CHECK, copiedAccent, context.dpF(2.0f)))
            resetRunnable?.let { btn.removeCallbacks(it) }
            val restore = Runnable {
                copyLabel.text = L("复制", "Copy")
                copyLabel.setTextColor(0xFFD4D4D4.toInt())
                copyIconView.setImageDrawable(AppIconDrawable(AppIcon.COPY, 0xFFD4D4D4.toInt(), context.dpF(1.8f)))
            }
            resetRunnable = restore
            btn.postDelayed(restore, 1400L)
        }

        if (wrapCode) {
            codeCard.addView(
                codeTv,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
        } else {
            val hScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                addView(
                    codeTv,
                    FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT),
                )
            }
            codeCard.addView(
                hScroll,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
        }
        return codeCard to holder
    }

    private fun buildInlineSpannable(
        context: Context,
        rawText: String,
        palette: ThemePalette,
        baseTextColor: Int,
        scaleFactor: Float,
        highlightQuery: String?,
        onBubbleSurface: Boolean = false,
    ): CharSequence {
        val builder = SpannableStringBuilder()
        val r = (baseTextColor shr 16) and 0xFF
        val g = (baseTextColor shr 8) and 0xFF
        val b = baseTextColor and 0xFF
        val luma = (r * 299 + g * 587 + b * 114) / 1000
        val lightInk = luma > 165
        val lightInkOnDark = !palette.isDark && lightInk
        val inlineFill = when {
            onBubbleSurface -> if (lightInk) 0x28FFFFFF else 0x16000000
            palette.isDark -> 0xFF2F2F2F.toInt()
            lightInkOnDark -> 0x28FFFFFF
            else -> 0xFFEFEFEF.toInt()
        }
        val inlineBorder = when {
            onBubbleSurface -> if (lightInk) 0x3DFFFFFF else 0x24000000
            lightInkOnDark -> 0x3DFFFFFF
            else -> palette.border
        }
        val inlineTextColor = when {
            onBubbleSurface -> baseTextColor
            palette.isDark -> 0xFFECECEC.toInt()
            else -> baseTextColor
        }

        fun openLink(ctx: Context, label: String, rawUrl: String) {
            val url = normalizeLinkUrl(rawUrl)
            if (url == null) {
                MiloToast.show(ctx, L("已拦截不安全的链接", "Blocked unsafe link"))
                return
            }
            try {
                if (url.startsWith("conversation://")) {
                    if (!AppStore.openConversationLink(url)) {
                        MiloToast.show(ctx, L("未找到对应的子代理会话", "Subagent session not found"))
                    }
                } else if (url.startsWith("/v1/attachments/")) {
                    val lower = url.substringBefore('?').lowercase(Locale.US)
                    val ext = lower.substringAfterLast('.', "")
                    val attKind = when {
                        ext in setOf("png", "jpg", "jpeg", "gif", "webp", "heic", "heif", "bmp") -> AttachmentKind.IMAGE
                        ext in setOf("mp4", "mov", "m4v", "webm", "mkv", "avi", "3gp") -> AttachmentKind.VIDEO
                        else -> AttachmentKind.FILE
                    }
                    val att = ComposerAttachment(
                        id = "link_${url.hashCode()}",
                        kind = attKind,
                        name = label.ifBlank { url.substringBefore('?').substringAfterLast('/') },
                        uriString = url,
                        remotePath = url,
                    )
                    AttachmentMediaPreview.openOrPreviewAttachment(ctx, att)
                } else if (url.startsWith("file://") || url.startsWith("/")) {
                    val rawPath = if (url.startsWith("file://")) {
                        Uri.parse(url).path.orEmpty()
                    } else {
                        url
                    }
                    val fsPath = rawPath
                        .substringBefore("#")
                        .replace(trailingLineColRegex, "")
                    val file = if (fsPath.isNotBlank()) File(fsPath) else null
                    if (file != null && file.exists() && AttachmentMediaPreview.isAllowedShareableFile(ctx, file)) {
                        val ext = file.extension.lowercase(Locale.US)
                        val attKind = when {
                            ext in setOf("png", "jpg", "jpeg", "gif", "webp", "heic", "heif", "bmp") -> AttachmentKind.IMAGE
                            ext in setOf("mp4", "mov", "m4v", "webm", "mkv", "avi", "3gp", "mpeg", "mpg") -> AttachmentKind.VIDEO
                            else -> AttachmentKind.FILE
                        }
                        val localAtt = ComposerAttachment(
                            id = "local_${file.absolutePath.hashCode()}",
                            kind = attKind,
                            name = label.ifBlank { file.name },
                            uriString = Uri.fromFile(file).toString(),
                            sizeBytes = file.length(),
                        )
                        AttachmentMediaPreview.openOrPreviewAttachment(ctx, localAtt)
                    } else {
                        val displayPath = rawPath.ifBlank { url }
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("path", displayPath))
                        MiloToast.show(ctx, L("已复制文件路径：$displayPath", "Copied file path: $displayPath"))
                    }
                } else if (url.startsWith("http://") || url.startsWith("https://")) {
                    val uri = Uri.parse(url)
                    val browsable = Intent(Intent.ACTION_VIEW, uri).apply {
                        addCategory(Intent.CATEGORY_BROWSABLE)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    try {
                        ctx.startActivity(browsable)
                    } catch (_: ActivityNotFoundException) {
                        val fallback = Intent(Intent.ACTION_VIEW, uri).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        ctx.startActivity(fallback)
                    }
                } else if (url.startsWith("mailto:") || url.startsWith("tel:")) {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    ctx.startActivity(intent)
                } else {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("link", url))
                    MiloToast.show(ctx, L("已复制链接：$url", "Copied link: $url"))
                }
            } catch (_: Throwable) {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("link", url))
                MiloToast.show(ctx, L("无法打开浏览器，已复制链接：$url", "Cannot open browser, copied link: $url"))
            }
        }

        fun appendInlineTokens(segment: String) {
            val n = segment.length
            var i = 0
            while (i < n) {
                val ch = segment[i]
                // 1. Inline code: `...`
                if (ch == '`') {
                    val close = segment.indexOf('`', i + 1)
                    if (close > i + 1 && !segment.substring(i + 1, close).contains('\n')) {
                        val inner = segment.substring(i + 1, close)
                        val start = builder.length
                        val codeSizePx = TypedValue.applyDimension(
                            TypedValue.COMPLEX_UNIT_SP,
                            13.2f * scaleFactor,
                            context.resources.displayMetrics,
                        )
                        builder.append(inner)
                        if (inner.length > MAX_PILL_INLINE_CODE_LEN) {
                            builder.setSpan(
                                BackgroundColorSpan(inlineFill),
                                start,
                                builder.length,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                            )
                            builder.setSpan(
                                ForegroundColorSpan(inlineTextColor),
                                start,
                                builder.length,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                            )
                            builder.setSpan(
                                CustomTypefaceSpan(Typeface.MONOSPACE),
                                start,
                                builder.length,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                            )
                            builder.setSpan(
                                AbsoluteSizeSpan(codeSizePx.roundToInt(), false),
                                start,
                                builder.length,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                            )
                        } else {
                            val codeHighlightBg = resolveSearchHighlightBg(
                                accentColor = palette.accent,
                                onDarkSurface = palette.isDark || lightInkOnDark,
                            )
                            builder.setSpan(
                                InlineCodeSpan(
                                    fillColor = inlineFill,
                                    borderColor = inlineBorder,
                                    textColor = inlineTextColor,
                                    textSizePx = codeSizePx,
                                    radiusPx = context.dpF(5.5f),
                                    hPadPx = context.dpF(5.5f),
                                    highlightQuery = highlightQuery?.trim()?.takeIf { it.isNotEmpty() },
                                    highlightColor = codeHighlightBg,
                                ),
                                start,
                                builder.length,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                            )
                        }
                        i = close + 1
                        continue
                    }
                }
                // 2. Markdown link: [label](target) with balanced parentheses & optional title
                if (ch == '[') {
                    val closeBracket = segment.indexOf(']', i + 1)
                    if (closeBracket > i + 1 && closeBracket + 1 < n && segment[closeBracket + 1] == '(' &&
                        !segment.substring(i + 1, closeBracket).contains('\n')
                    ) {
                        val target = extractMarkdownLinkTarget(segment, closeBracket + 1)
                        val normalized = target?.first?.let { normalizeLinkUrl(it) }
                        if (target != null && normalized != null) {
                            val label = segment.substring(i + 1, closeBracket)
                            val start = builder.length
                            appendInlineTokens(label)
                            val linkColor = if (onBubbleSurface || lightInkOnDark) baseTextColor else palette.accent
                            builder.setSpan(
                                object : ClickableSpan() {
                                    override fun onClick(widget: View) {
                                        openLink(widget.context, label, normalized)
                                    }

                                    override fun updateDrawState(ds: TextPaint) {
                                        ds.color = linkColor
                                        ds.isUnderlineText = true
                                    }
                                },
                                start,
                                builder.length,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                            )
                            i = target.second
                            continue
                        }
                    }
                }
                // 3. Bold: **...**
                if (ch == '*' && i + 1 < n && segment[i + 1] == '*') {
                    val close = segment.indexOf("**", i + 2)
                    if (close > i + 2 && !segment.substring(i + 2, close).contains('\n')) {
                        val inner = segment.substring(i + 2, close)
                        val start = builder.length
                        appendInlineTokens(inner)
                        val end = builder.length
                        builder.setSpan(
                            CustomTypefaceSpan(fontBold),
                            start,
                            end,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                        // Apply bold color only to non-link ranges so **[link](https://...)** keeps its accent color.
                        val boldColor = if (onBubbleSurface || lightInkOnDark) baseTextColor else palette.textPrimary
                        val linksInRange = builder.getSpans(start, end, ClickableSpan::class.java)
                            .map { builder.getSpanStart(it) to builder.getSpanEnd(it) }
                            .sortedBy { it.first }
                        if (linksInRange.isEmpty()) {
                            builder.setSpan(
                                ForegroundColorSpan(boldColor),
                                start,
                                end,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                            )
                        } else {
                            var segStart = start
                            for ((ls, le) in linksInRange) {
                                if (ls > segStart) {
                                    builder.setSpan(
                                        ForegroundColorSpan(boldColor),
                                        segStart,
                                        ls.coerceAtMost(end),
                                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                                    )
                                }
                                segStart = maxOf(segStart, le)
                            }
                            if (segStart < end) {
                                builder.setSpan(
                                    ForegroundColorSpan(boldColor),
                                    segStart,
                                    end,
                                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                                )
                            }
                        }
                        i = close + 2
                        continue
                    }
                }
                // 4. Strikethrough: ~~...~~
                if (ch == '~' && i + 1 < n && segment[i + 1] == '~') {
                    val close = segment.indexOf("~~", i + 2)
                    if (close > i + 2 && !segment.substring(i + 2, close).contains('\n')) {
                        val inner = segment.substring(i + 2, close)
                        val start = builder.length
                        appendInlineTokens(inner)
                        builder.setSpan(
                            StrikethroughSpan(),
                            start,
                            builder.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                        i = close + 2
                        continue
                    }
                }
                // 5. Italic: *...*
                if (ch == '*' && i + 1 < n && segment[i + 1] != '*' && !segment[i + 1].isWhitespace()) {
                    val close = segment.indexOf('*', i + 1)
                    if (close > i + 1 && !segment.substring(i + 1, close).contains('\n')) {
                        val inner = segment.substring(i + 1, close)
                        val start = builder.length
                        appendInlineTokens(inner)
                        builder.setSpan(
                            StyleSpan(Typeface.ITALIC),
                            start,
                            builder.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                        i = close + 1
                        continue
                    }
                }
                builder.append(ch)
                i++
            }
        }

        appendInlineTokens(autolinkBareUrls(rawText))

        val q = highlightQuery?.trim()
        if (!q.isNullOrEmpty()) {
            val rendered = builder.toString()
            val bgColor = resolveSearchHighlightBg(
                accentColor = palette.accent,
                onDarkSurface = palette.isDark || lightInkOnDark,
            )
            var searchFrom = 0
            while (searchFrom < rendered.length) {
                val found = rendered.indexOf(q, startIndex = searchFrom, ignoreCase = true)
                if (found < 0) break
                builder.setSpan(
                    BackgroundColorSpan(bgColor),
                    found,
                    found + q.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                builder.setSpan(
                    StyleSpan(Typeface.BOLD),
                    found,
                    found + q.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                searchFrom = found + q.length.coerceAtLeast(1)
            }
        }
        return builder
    }

    internal fun resolveSearchHighlightBg(accentColor: Int, onDarkSurface: Boolean): Int {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(accentColor, hsl)
        val isAchromatic = hsl[1] < 0.14f
        val lum = ColorUtils.calculateLuminance(accentColor)
        if (isAchromatic || (onDarkSurface && lum < 0.18) || (!onDarkSurface && lum > 0.85)) {
            return if (onDarkSurface) 0x70F59E0B else 0x66F59E0B
        }
        return ColorUtils.setAlphaComponent(accentColor, if (onDarkSurface) 0x70 else 0x45)
    }

    internal fun highlightCode(
        code: String,
        highlightQuery: String? = null,
        isDark: Boolean = true,
        accentColor: Int = AppStore.palette.accent,
    ): Spannable {
        val span = SpannableString(code)
        val occupied = BooleanArray(code.length)

        fun applyRegex(regex: Regex, color: Int, italic: Boolean = false) {
            for (m in regex.findAll(code)) {
                val s = m.range.first
                val e = m.range.last + 1
                var conflict = false
                for (k in s until e) {
                    if (occupied[k]) {
                        conflict = true
                        break
                    }
                }
                if (conflict) continue
                for (k in s until e) occupied[k] = true
                span.setSpan(ForegroundColorSpan(color), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (italic) {
                    span.setSpan(StyleSpan(Typeface.ITALIC), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }

        if (code.length <= 32_768) {
            // Single left-to-right pass for comments & strings so both `// Don't` and `"https://..."` / `"#fff"` highlight accurately.
            for (m in commentOrStringRegex.findAll(code)) {
                val s = m.range.first
                val e = m.range.last + 1
                for (k in s until e) occupied[k] = true
                val firstCh = code[s]
                if (firstCh == '"' || firstCh == '\'') {
                    span.setSpan(ForegroundColorSpan(0xFF86EFAC.toInt()), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                } else {
                    span.setSpan(ForegroundColorSpan(0xFF7A8294.toInt()), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    span.setSpan(StyleSpan(Typeface.ITALIC), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            applyRegex(annotationRegex, 0xFFFCD34D.toInt())
            applyRegex(keywordRegex, 0xFFC4B5FD.toInt())
            applyRegex(numberRegex, 0xFF7DD3FC.toInt())
            applyRegex(typeRegex, 0xFF93C5FD.toInt())
        }

        val q = highlightQuery?.trim()
        if (!q.isNullOrEmpty()) {
            // Code cards always render on dark background (#141418), even in Light Mode.
            val bgColor = resolveSearchHighlightBg(accentColor = accentColor, onDarkSurface = true)
            var searchFrom = 0
            while (searchFrom < code.length) {
                val found = code.indexOf(q, startIndex = searchFrom, ignoreCase = true)
                if (found < 0) break
                span.setSpan(
                    BackgroundColorSpan(bgColor),
                    found,
                    found + q.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                span.setSpan(
                    StyleSpan(Typeface.BOLD),
                    found,
                    found + q.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                searchFrom = found + q.length.coerceAtLeast(1)
            }
        }
        return span
    }

    private class CustomTypefaceSpan(private val tf: Typeface) : MetricAffectingSpan() {
        override fun updateDrawState(tp: TextPaint) {
            tp.typeface = tf
        }

        override fun updateMeasureState(tp: TextPaint) {
            tp.typeface = tf
        }
    }

    private class InlineCodeSpan(
        private val fillColor: Int,
        private val borderColor: Int,
        private val textColor: Int,
        private val textSizePx: Float,
        private val radiusPx: Float,
        private val hPadPx: Float,
        private val highlightQuery: String? = null,
        private val highlightColor: Int = 0,
    ) : ReplacementSpan() {

        private val rect = RectF()
        private val matchRect = RectF()
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val codePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        private val parentFm = Paint.FontMetrics()
        private val codeFm = Paint.FontMetrics()

        private fun configureCodePaint(paint: Paint): TextPaint {
            codePaint.set(paint)
            codePaint.typeface = Typeface.MONOSPACE
            codePaint.textSize = textSizePx
            codePaint.color = textColor
            return codePaint
        }

        override fun getSize(
            paint: Paint,
            text: CharSequence?,
            start: Int,
            end: Int,
            fm: Paint.FontMetricsInt?,
        ): Int {
            val cp = configureCodePaint(paint)
            val width = cp.measureText(text, start, end)
            return (width + hPadPx * 2f).roundToInt()
        }

        override fun draw(
            canvas: Canvas,
            text: CharSequence?,
            start: Int,
            end: Int,
            x: Float,
            top: Int,
            y: Int,
            bottom: Int,
            paint: Paint,
        ) {
            if (text == null) return
            val cp = configureCodePaint(paint)
            val width = cp.measureText(text, start, end)
            paint.getFontMetrics(parentFm)
            cp.getFontMetrics(codeFm)
            val parentCenterY = y + (parentFm.ascent + parentFm.descent) * 0.5f
            val codeCenterOffset = (codeFm.ascent + codeFm.descent) * 0.5f
            val textBaselineY = parentCenterY - codeCenterOffset
            val halfBoxH = (codeFm.descent - codeFm.ascent) * 0.5f + hPadPx * 0.22f
            rect.set(
                x,
                parentCenterY - halfBoxH,
                x + width + hPadPx * 2f,
                parentCenterY + halfBoxH,
            )
            bgPaint.style = Paint.Style.FILL
            bgPaint.color = fillColor
            canvas.drawRoundRect(rect, radiusPx, radiusPx, bgPaint)

            bgPaint.style = Paint.Style.STROKE
            bgPaint.strokeWidth = 1f
            bgPaint.color = borderColor
            canvas.drawRoundRect(rect, radiusPx, radiusPx, bgPaint)

            val q = highlightQuery
            if (!q.isNullOrEmpty() && highlightColor != 0) {
                val segment = text.subSequence(start, end).toString()
                var searchFrom = 0
                bgPaint.style = Paint.Style.FILL
                bgPaint.color = highlightColor
                while (searchFrom < segment.length) {
                    val found = segment.indexOf(q, startIndex = searchFrom, ignoreCase = true)
                    if (found < 0) break
                    val preW = cp.measureText(segment, 0, found)
                    val matchW = cp.measureText(segment, found, found + q.length)
                    matchRect.set(
                        x + hPadPx + preW - 1.5f,
                        parentCenterY - halfBoxH + 1.5f,
                        x + hPadPx + preW + matchW + 1.5f,
                        parentCenterY + halfBoxH - 1.5f,
                    )
                    canvas.drawRoundRect(matchRect, radiusPx * 0.5f, radiusPx * 0.5f, bgPaint)
                    searchFrom = found + q.length.coerceAtLeast(1)
                }
            }

            canvas.drawText(text, start, end, x + hPadPx, textBaselineY, cp)
        }
    }
}
