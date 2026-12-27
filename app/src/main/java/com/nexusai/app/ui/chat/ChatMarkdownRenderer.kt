package com.nexusai.app.ui.chat

import android.animation.ValueAnimator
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
import android.graphics.Color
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
import com.nexusai.app.core.MiloMotion
import com.nexusai.app.core.MiloRadius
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
 * after RecyclerView ViewHolder detach + re-attach cycles, and hosts a zero-layout-thrash
 * 120Hz [StreamingInkTextAnimator] for silky 0% -> 100% ink-dissolve streaming reveals.
 */
internal class SelectableProseTextView(context: Context) : AppCompatTextView(context) {
    internal val streamingInkAnimator = StreamingInkTextAnimator()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isTextSelectable) {
            isEnabled = false
            isEnabled = true
        }
        streamingInkAnimator.onAttachedToWindow(this)
    }

    override fun onDetachedFromWindow() {
        streamingInkAnimator.detach()
        super.onDetachedFromWindow()
    }
}

/**
 * Zero-dependency Markdown & syntax-highlighted code block renderer tuned for
 * spacious ChatGPT/Claude mobile reading ergonomics.
 */
object ChatMarkdownRenderer {

    private const val MAX_INLINE_SCAN_SPAN = 4096

    private val headingRegex = Regex("""^(#{1,6})\s+(.+)$""")
    private val checklistRegex = Regex("""^[-*+•]\s+\[([ xX])\]\s+(.+)$""")
    private val bulletRegex = Regex("""^[-*+•]\s+(.+)$""")
    private val orderedRegex = Regex("""^(\d{1,3})\.\s+(.+)$""")
    private val tableSepCellRegex = Regex("""^:?-{1,}:?$""")
    private val inlineTokenRegex = Regex(
        """(`[^`\n]+`|\[[^\]\n]+\]\((?:<[^>\n]+>|(?:https?://|file:///|conversation://|/v1/attachments/|/(?:Users|home|var|tmp|opt|etc|Volumes)/)[^\s)]+)\)|\*\*[^\n]+?\*\*|~~[^\n]+?~~|\*[^*\s][^*\n]*?\*)""",
    )
    private val markdownLinkPartsRegex = Regex(
        """^\[([^\]\n]+)\]\((?:<([^>\n]+)>|((?:https?://|file:///|conversation://|/v1/attachments/|/(?:Users|home|var|tmp|opt|etc|Volumes)/)[^\s)]+))\)$""",
    )
    private val markdownMediaRegex = Regex("""!\[([^\]]*)\]\(([^)\n]+)\)""")

    private data class FenceOpen(val ch: Char, val len: Int, val lang: String)

    private fun parseCodeFenceOpen(trimmed: String): FenceOpen? {
        if (trimmed.length < 3) return null
        val first = trimmed[0]
        if (first != '`' && first != '~') return null
        var count = 0
        while (count < trimmed.length && trimmed[count] == first) count++
        if (count < 3) return null
        val rest = trimmed.substring(count).trim()
        // CommonMark: backtick fence info strings cannot contain backticks (otherwise it's inline code).
        if (first == '`' && rest.contains('`')) return null
        return FenceOpen(ch = first, len = count, lang = rest)
    }

    private fun isCodeFenceClose(trimmed: String, fenceCh: Char, minLen: Int): Boolean {
        if (trimmed.length < minLen || trimmed[0] != fenceCh) return false
        var count = 0
        while (count < trimmed.length && trimmed[count] == fenceCh) count++
        return count >= minLen && trimmed.substring(count).isBlank()
    }

    private fun isHorizontalRule(trimmed: String): Boolean {
        if (trimmed.length < 3) return false
        var marker = '\u0000'
        var count = 0
        for (ch in trimmed) {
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

    private fun stripTrailingHeadingHashes(s: String): String {
        val trimmed = s.trimEnd(' ', '\t')
        var end = trimmed.length
        while (end > 0 && trimmed[end - 1] == '#') end--
        if (end < trimmed.length && end > 0 && (trimmed[end - 1] == ' ' || trimmed[end - 1] == '\t')) {
            return trimmed.substring(0, end).trim()
        }
        return s.trim()
    }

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
    internal const val MAX_PROSE_URL_CHARS = 2_048
    private const val TRUNCATED_RUNAWAY_URL_PREFIX_CHARS = 120
    internal const val MAX_SINGLE_PROSE_BLOCK_CHARS = 2_400
    internal const val MAX_PROSE_RUN_CHARS = 3_200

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

    /**
     * Scans line-by-line fence state supporting both backtick (` ``` ` / ` ```` `) and tilde (`~~~`) fences
     * with CommonMark matching close-length rules. Returns `(isInsideOpenFence, openFenceLineStart)`.
     */
    private fun scanCodeFenceState(text: String): Pair<Boolean, Int> {
        var openFence: FenceOpen? = null
        var openLineStart = -1
        var idx = 0
        val len = text.length
        while (idx < len) {
            val rawLineStart = idx
            val nextNl = text.indexOf('\n', idx)
            val lineEnd = if (nextNl < 0) len else nextNl
            val trimmed = text.substring(rawLineStart, lineEnd).trim()
            val curOpen = openFence
            if (curOpen == null) {
                val opened = parseCodeFenceOpen(trimmed)
                if (opened != null) {
                    openFence = opened
                    openLineStart = rawLineStart
                }
            } else if (isCodeFenceClose(trimmed, curOpen.ch, curOpen.len)) {
                openFence = null
                openLineStart = -1
            }
            if (nextNl < 0) break
            idx = nextNl + 1
        }
        return (openFence != null) to openLineStart
    }

    fun tokenizeBlocks(markdown: String): List<MdBlock> {
        val normalized = if (markdown.indexOf('\r') >= 0) markdown.replace("\r\n", "\n").replace('\r', '\n').trim() else markdown.trim()
        if (normalized.isEmpty()) return emptyList()
        blockCache[normalized]?.let { return it }

        // Prefix block cache: during long streams, completed paragraphs before the final \n\n
        // outside unclosed code fences hit the prefix cache instead of re-parsing the whole turn.
        val splitIdx = normalized.lastIndexOf("\n\n")
        if (splitIdx > 120) {
            val prefix = normalized.substring(0, splitIdx)
            val (inOpenFence, openFenceStart) = scanCodeFenceState(prefix)
            if (!inOpenFence) {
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
            } else if (openFenceStart > 120) {
                // Unclosed code fence during active streaming: split right BEFORE the opening fence
                // line so all earlier completed blocks stay cached while only the growing fence parses!
                val beforeFence = normalized.substring(0, openFenceStart).trimEnd('\n')
                if (beforeFence.isNotEmpty() && !scanCodeFenceState(beforeFence).first) {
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

            val fence = parseCodeFenceOpen(trimmed)
            if (fence != null) {
                val lang = fence.lang.ifEmpty { "Code" }
                val codeLines = mutableListOf<String>()
                i++
                while (i < lines.size && !isCodeFenceClose(lines[i].trim(), fence.ch, fence.len)) {
                    codeLines.add(lines[i])
                    i++
                }
                if (i < lines.size && isCodeFenceClose(lines[i].trim(), fence.ch, fence.len)) i++
                blocks.add(MdBlock.CodeBlock(language = lang, code = codeLines.joinToString("\n")))
                continue
            }

            if (isHorizontalRule(trimmed)) {
                blocks.add(MdBlock.DividerBlock)
                i++
                continue
            }

            val headingMatch = headingRegex.find(trimmed)
            if (headingMatch != null) {
                val cleanHeading = stripTrailingHeadingHashes(headingMatch.groupValues[2].trim())
                if (cleanHeading.isNotEmpty()) {
                    blocks.add(
                        MdBlock.Heading(
                            level = headingMatch.groupValues[1].length,
                            text = cleanHeading,
                        ),
                    )
                }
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
                    for (chunk in splitOversizedProseText(cleanedQuoteLines.joinToString("\n"))) {
                        blocks.add(MdBlock.QuoteBlock(chunk, indentLevel = quoteIndent))
                    }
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
                val paraText = sanitizeRunawayInlineUrlsInProse(paraLines.joinToString("\n"))
                if (paraText.contains("![") && paraText.contains("](")) {
                    var cursor = 0
                    for (m in markdownMediaRegex.findAll(paraText)) {
                        if (m.range.first > cursor) {
                            val prefix = paraText.substring(cursor, m.range.first).trim()
                            if (prefix.isNotEmpty()) {
                                for (chunk in splitOversizedProseText(prefix)) {
                                    blocks.add(MdBlock.ParagraphBlock(chunk))
                                }
                            }
                        }
                        val cleanUrl = cleanMediaTarget(m.groupValues[2])
                        if (cleanUrl.isNotEmpty()) {
                            blocks.add(MdBlock.MediaBlock(alt = m.groupValues[1].trim(), url = cleanUrl))
                        }
                        cursor = m.range.last + 1
                    }
                    if (cursor < paraText.length) {
                        val tail = paraText.substring(cursor).trim()
                        if (tail.isNotEmpty()) {
                            for (chunk in splitOversizedProseText(tail)) {
                                blocks.add(MdBlock.ParagraphBlock(chunk))
                            }
                        }
                    }
                } else {
                    for (chunk in splitOversizedProseText(paraText)) {
                        blocks.add(MdBlock.ParagraphBlock(chunk))
                    }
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
        if (parseCodeFenceOpen(t) != null || t.startsWith(">") || isHorizontalRule(t)) return true
        if (headingRegex.matches(t) || checklistRegex.matches(t) || bulletRegex.matches(t) || orderedRegex.matches(t)) {
            return true
        }
        return t.contains('|') && index + 1 < lines.size && isTableSeparator(lines[index + 1].trim())
    }

    private fun isTableSeparator(line: String): Boolean {
        if (!line.contains('-') || !line.contains('|')) return false
        val cells = parseTableCells(line)
        return cells.isNotEmpty() && cells.all { tableSepCellRegex.matches(it) }
    }

    private fun parseTableCells(line: String): List<String> {
        var s = line.trim()
        if (s.startsWith("|")) s = s.substring(1)
        if (s.endsWith("|") && !s.endsWith("\\|")) s = s.substring(0, s.length - 1)
        val cells = mutableListOf<String>()
        val cur = StringBuilder()
        var inInlineCode = false
        var escaped = false
        for (ch in s) {
            if (escaped) {
                if (ch == '|') {
                    cur.append('|')
                } else {
                    cur.append('\\').append(ch)
                }
                escaped = false
                continue
            }
            if (ch == '\\' && !inInlineCode) {
                escaped = true
                continue
            }
            if (ch == '`') {
                inInlineCode = !inInlineCode
                cur.append(ch)
                continue
            }
            if (ch == '|' && !inInlineCode) {
                cells.add(cur.toString().trim())
                cur.setLength(0)
            } else {
                cur.append(ch)
            }
        }
        if (escaped) cur.append('\\')
        cells.add(cur.toString().trim())
        return cells
    }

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

    private fun indexOfCharInSameLine(text: String, target: Char, startIndex: Int): Int {
        val n = text.length
        var k = startIndex
        while (k < n) {
            val c = text[k]
            if (c == '\n' || c == '\r') return -1
            if (c == target) return k
            k++
        }
        return -1
    }

    private fun indexOfTwoCharsInSameLine(text: String, first: Char, second: Char, startIndex: Int): Int {
        val n = text.length
        var k = startIndex
        while (k + 1 < n) {
            val c = text[k]
            if (c == '\n' || c == '\r') return -1
            if (c == first && text[k + 1] == second) return k
            k++
        }
        return -1
    }

    private fun truncateSurrogateSafe(s: String, start: Int, maxChars: Int): String {
        val rawEnd = (start + maxChars).coerceAtMost(s.length)
        val safeEnd = if (rawEnd < s.length && rawEnd > start && Character.isLowSurrogate(s[rawEnd])) {
            rawEnd - 1
        } else {
            rawEnd
        }
        return s.substring(start, safeEnd)
    }

    /**
     * Collapses pathological >2,048-char single-line URL hallucinations (such as unclosed 391KB
     * grounding-api-redirect repetition loops) inside prose while keeping normal links intact.
     */
    internal fun sanitizeRunawayInlineUrlsInProse(segment: String): String {
        if (segment.length <= MAX_PROSE_URL_CHARS ||
            (!segment.contains("://") && !segment.contains("HTTP", ignoreCase = true))
        ) {
            return segment
        }
        val n = segment.length
        var out: StringBuilder? = null
        var copied = 0
        var i = 0

        fun hasHttpAt(idx: Int): Boolean =
            segment.regionMatches(idx, "https://", 0, 8, ignoreCase = true) ||
                segment.regionMatches(idx, "http://", 0, 7, ignoreCase = true)

        fun scanUrlToken(start: Int, inMarkdownParens: Boolean): Pair<Int, Int> {
            var k = start
            var parenDepth = 0
            while (k < n) {
                val c = segment[k]
                if (c.isWhitespace() || c == '<' || c == '>' || c == '"' || c == '\'' || c == '`') break
                if (c in "，。；：！？）》】」』、") break
                if (c == '(') {
                    parenDepth++
                } else if (c == ')') {
                    if (parenDepth == 0) {
                        return if (inMarkdownParens) k to (k + 1) else k to k
                    }
                    parenDepth--
                }
                k++
            }
            return k to k
        }

        while (i < n) {
            val ch = segment[i]
            if (ch == '[' || (ch == '!' && i + 1 < n && segment[i + 1] == '[')) {
                val bStart = if (ch == '!') i + 1 else i
                var closeBracket = -1
                val maxLabelEnd = minOf(n, bStart + 1 + 240)
                var j = bStart + 1
                while (j < maxLabelEnd) {
                    val cj = segment[j]
                    if (cj == '\n' || cj == '\r') break
                    if (cj == '\\' && j + 1 < maxLabelEnd) {
                        j += 2
                        continue
                    }
                    if (cj == ']') {
                        closeBracket = j
                        break
                    }
                    j++
                }
                if (closeBracket > bStart && closeBracket + 1 < n && segment[closeBracket + 1] == '(') {
                    var uStart = closeBracket + 2
                    while (uStart < n && (segment[uStart] == ' ' || segment[uStart] == '\t')) uStart++
                    var angleWrapped = false
                    if (uStart < n && segment[uStart] == '<') {
                        angleWrapped = true
                        uStart++
                    }
                    if (hasHttpAt(uStart)) {
                        val (urlEnd, rawAfter) = scanUrlToken(uStart, !angleWrapped)
                        var afterTok = rawAfter
                        if (angleWrapped && afterTok < n && segment[afterTok] == '>') {
                            afterTok++
                            while (afterTok < n && (segment[afterTok] == ' ' || segment[afterTok] == '\t')) afterTok++
                            if (afterTok < n && segment[afterTok] == ')') afterTok++
                        }
                        if (urlEnd - uStart > MAX_PROSE_URL_CHARS) {
                            val sb = out ?: StringBuilder(n - (urlEnd - uStart) + 64).also { out = it }
                            sb.append(segment, copied, i)
                            val label = segment.substring(bStart + 1, closeBracket).trim()
                            if (label.isNotEmpty()) {
                                sb.append(label)
                            } else {
                                sb.append(truncateSurrogateSafe(segment, uStart, TRUNCATED_RUNAWAY_URL_PREFIX_CHARS))
                                sb.append('…')
                            }
                            copied = afterTok
                            i = afterTok
                            continue
                        }
                    }
                }
            }

            val angleOpen = ch == '<' && i + 1 < n && hasHttpAt(i + 1)
            val directHttp = !angleOpen && hasHttpAt(i) &&
                (i == 0 || !segment[i - 1].let { it.isLetterOrDigit() || it == '_' || it == '/' || it == '@' })
            if (angleOpen || directHttp) {
                val uStart = if (angleOpen) i + 1 else i
                val (urlEnd, _) = scanUrlToken(uStart, false)
                var afterTok = urlEnd
                if (angleOpen && afterTok < n && segment[afterTok] == '>') afterTok++
                if (urlEnd - uStart > MAX_PROSE_URL_CHARS) {
                    val sb = out ?: StringBuilder(n - (urlEnd - uStart) + 64).also { out = it }
                    sb.append(segment, copied, i)
                    sb.append(truncateSurrogateSafe(segment, uStart, TRUNCATED_RUNAWAY_URL_PREFIX_CHARS))
                    sb.append('…')
                    copied = afterTok
                    i = afterTok
                    continue
                }
            }
            i++
        }
        val sb = out ?: return segment
        if (copied < n) sb.append(segment, copied, n)
        return sb.toString()
    }

    /**
     * Sanitizes runaway >2KB URL hallucinations across a full Markdown document while preserving
     * fenced code blocks (` ``` ` / ` ~~~ `) verbatim.
     */
    internal fun sanitizeRunawayMarkdownUrls(markdown: String): String {
        if (markdown.length <= MAX_PROSE_URL_CHARS ||
            (!markdown.contains("://") && !markdown.contains("HTTP", ignoreCase = true))
        ) {
            return markdown
        }
        val lines = markdown.split('\n')
        var inFence = false
        var changed = false
        val updated = ArrayList<String>(lines.size)
        for (rawLine in lines) {
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                inFence = !inFence
                updated.add(rawLine)
                continue
            }
            if (inFence || rawLine.length <= MAX_PROSE_URL_CHARS) {
                updated.add(rawLine)
                continue
            }
            val clean = sanitizeRunawayInlineUrlsInProse(rawLine)
            if (clean !== rawLine && clean != rawLine) {
                changed = true
            }
            updated.add(clean)
        }
        return if (changed) updated.joinToString("\n") else markdown
    }

    internal fun splitOversizedProseText(
        raw: String,
        maxChars: Int = MAX_SINGLE_PROSE_BLOCK_CHARS,
    ): List<String> {
        val text = sanitizeRunawayInlineUrlsInProse(raw)
        if (text.length <= maxChars) return listOf(text)
        val out = ArrayList<String>((text.length / maxChars) + 2)
        var cursor = 0
        val n = text.length
        while (cursor < n) {
            if (n - cursor <= maxChars) {
                val tail = text.substring(cursor).trim()
                if (tail.isNotEmpty()) out.add(tail)
                break
            }
            val hardLimit = cursor + maxChars
            val minBreak = cursor + (maxChars * 2 / 3)
            var splitAt = -1
            var k = hardLimit
            while (k >= minBreak) {
                if (text[k] == '\n') {
                    splitAt = k
                    break
                }
                k--
            }
            if (splitAt < 0) {
                k = hardLimit
                while (k >= minBreak) {
                    if (text[k].isWhitespace()) {
                        splitAt = k
                        break
                    }
                    k--
                }
            }
            if (splitAt < 0) {
                splitAt = if (Character.isLowSurrogate(text[hardLimit])) hardLimit - 1 else hardLimit
            }
            val piece = text.substring(cursor, splitAt).trim()
            if (piece.isNotEmpty()) out.add(piece)
            cursor = splitAt
            while (cursor < n && (text[cursor] == ' ' || text[cursor] == '\n' || text[cursor] == '\t')) {
                cursor++
            }
        }
        return if (out.isEmpty()) listOf(text) else out
    }

    /**
     * Converts bare https://, http://, www. URLs and <https://...> autolinks outside inline code
     * and existing markdown links into standard [display](normalizedUrl) markdown links.
     */
    internal fun autolinkBareUrls(rawSegment: String): String {
        val segment = sanitizeRunawayInlineUrlsInProse(rawSegment)
        if (!segment.contains("://") && !segment.contains("www.", ignoreCase = true) && !segment.contains("mailto:", ignoreCase = true)) {
            return segment
        }
        val n = segment.length
        val out = StringBuilder(n + 24)
        var i = 0
        while (i < n) {
            val ch = segment[i]
            // Preserve inline code verbatim (supports single or multi-backtick spans)
            if (ch == '`') {
                var tickLen = 1
                while (i + tickLen < n && segment[i + tickLen] == '`') tickLen++
                val close = findClosingBackticks(segment, i + tickLen, tickLen)
                if (close >= 0) {
                    out.append(segment, i, close + tickLen)
                    i = close + tickLen
                    continue
                }
            }
            // Preserve existing markdown links [label](target) and images ![alt](target) verbatim
            if (ch == '[' || (ch == '!' && i + 1 < n && segment[i + 1] == '[')) {
                val bracketStart = if (ch == '!') i + 1 else i
                val closeBracket = findBalancedBracketClose(segment, bracketStart)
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
                    val len = end - i
                    if (len > MAX_PROSE_URL_CHARS) {
                        out.append(truncateSurrogateSafe(segment, i, TRUNCATED_RUNAWAY_URL_PREFIX_CHARS)).append('…')
                        i = end
                        continue
                    }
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
                var tickLen = 1
                while (i + tickLen < n && text[i + tickLen] == '`') tickLen++
                val close = findClosingBackticks(text, i + tickLen, tickLen)
                if (close >= 0) {
                    i = close + tickLen
                    continue
                }
            }
            if (text[i] == '[') {
                val closeBracket = findBalancedBracketClose(text, i)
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
        val codeTv: SelectableProseTextView,
        var currentCode: String,
        var lastLineCount: Int = 0,
        var lastHighlightUptimeMs: Long = 0L,
        var isHighlightedFinal: Boolean = false,
    )

    internal class TableColumnSpec(
        val fitViewport: Boolean,
        val colMaxWidthsPx: IntArray,
        val shrinkCols: BooleanArray,
        val stretchCols: BooleanArray,
    )

    private class TableCardHolder(
        val tableLayout: TableLayout,
        val colCount: Int,
        val fitViewport: Boolean,
        val approxAvailWidthPx: Int,
        val scrollMaxColPx: Int,
        var columnSpec: TableColumnSpec,
        val headerBg: Int,
        val altRowBg: Int,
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
        var currentProseChars = 0
        for (block in blocks) {
            if (isProseMergeable(block)) {
                val blockChars = when (block) {
                    is MdBlock.Heading -> block.text.length
                    is MdBlock.ParagraphBlock -> block.text.length
                    is MdBlock.QuoteBlock -> block.text.length
                    is MdBlock.ListItemBlock -> block.text.length
                    else -> 0
                }
                val existing = currentProse
                if (existing != null && existing.isNotEmpty() && currentProseChars + blockChars > MAX_PROSE_RUN_CHARS) {
                    result.add(MdRenderUnit.ProseRun(existing))
                    currentProse = null
                    currentProseChars = 0
                }
                val run = currentProse ?: ArrayList<MdBlock>(4).also { currentProse = it }
                run.add(block)
                currentProseChars += blockChars + 1
            } else {
                currentProse?.let {
                    result.add(MdRenderUnit.ProseRun(it))
                    currentProse = null
                    currentProseChars = 0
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
            if (content is Spannable) {
                tv.setText(content, TextView.BufferType.SPANNABLE)
            } else {
                tv.text = content
            }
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
     * Extracts active streaming ink waves from a container's tail child (if any) so that when
     * streaming completes and blocks merge into selectable prose runs, the final ~200ms dissolve
     * glides smoothly to 100% opacity with zero abrupt pop.
     */
    private fun extractTailWaveSnapshot(container: LinearLayout): StreamingTailWaveSnapshot? {
        if (container.childCount <= 0) return null
        val tail = container.getChildAt(container.childCount - 1)
        val tv: SelectableProseTextView? = when (tail) {
            is SelectableProseTextView -> tail
            is LinearLayout -> (tail.tag as? RenderedUnitTag)?.codeHolder?.codeTv
                ?: (if (tail.childCount >= 2) tail.getChildAt(tail.childCount - 1) as? SelectableProseTextView else null)
            else -> null
        }
        return tv?.streamingInkAnimator?.snapshotTailWaves()
    }

    /**
     * Binds single-paragraph assistant/Bot streaming text directly onto a [SelectableProseTextView]
     * with mid-stream Markdown stabilization and 120Hz 0% -> 100% ink-dissolve animation.
     */
    internal fun bindStreamingInlineText(
        tv: SelectableProseTextView,
        text: String,
        highlightQuery: String?,
        textColor: Int,
        scaleFactor: Float,
        isStreaming: Boolean,
    ) {
        val effectiveText = if (isStreaming) StreamingMarkdownStabilizer.stabilize(text) else text
        val formatted = formatAssistantInlineText(
            context = tv.context,
            text = effectiveText,
            highlightQuery = highlightQuery,
            textColor = textColor,
            scaleFactor = scaleFactor,
        )
        val content = tv.streamingInkAnimator.prepareContent(
            tv = tv,
            content = formatted,
            isStreaming = isStreaming,
        )
        if (content is Spannable) {
            tv.setText(content, TextView.BufferType.SPANNABLE)
        } else {
            tv.text = content
        }
    }

    private fun animateDynamicStreamingBlockReveal(view: View) {
        val enabled = try {
            ValueAnimator.areAnimatorsEnabled()
        } catch (_: Throwable) {
            false
        }
        if (!enabled) return
        view.animate().cancel()
        view.alpha = 0f
        view.animate()
            .alpha(1f)
            .setDuration(380L)
            .setInterpolator(MiloMotion.EASE_OUT)
            .start()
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
        val prevChildCount = container.childCount
        val carryTailWaves = if (!streamingTailFade) extractTailWaveSnapshot(container) else null

        val effectiveText = if (streamingTailFade && pretokenizedBlocks == null) {
            StreamingMarkdownStabilizer.stabilize(text)
        } else {
            text
        }
        val baseBlocks = pretokenizedBlocks ?: tokenizeBlocks(effectiveText)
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

        // Keep the EXACT same unified ProseRun layout during streaming and settled states (unless
        // an ultra-long >48-block turn needs split chunking) so completing streaming causes 0.0px
        // relayout jitter and allows multi-paragraph/multi-bullet Claude waterfall dissolve!
        val units = groupBlocksIntoRenderUnits(
            blocks = blocks,
            splitProseForStreaming = streamingTailFade && !selectableText && blocks.size > 48,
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
            // When a non-tail streaming unit's content is identical and it simply stops being the
            // tail because a newer block appended below it, keep its live Choreographer ink waves
            // gliding undisturbed instead of rebuilding/snapping it!
            if (existing != null && oldTag != null &&
                oldTag.unit == desiredTag.unit &&
                oldTag.topSpaceDp == desiredTag.topSpaceDp &&
                oldTag.sameVisualConfig(desiredTag) &&
                oldTag.selectableText == desiredTag.selectableText &&
                oldTag.streamingTailFade && !desiredTag.streamingTailFade
            ) {
                desiredTag.codeHolder = oldTag.codeHolder
                desiredTag.tableHolder = oldTag.tableHolder
                existing.tag = desiredTag
                return@forEachIndexed
            }

            val targetMarginPx = if (topSpaceDp > 0f) context.dp(topSpaceDp) else 0
            if (existing != null && oldTag != null && oldTag.sameVisualConfig(desiredTag) &&
                tryUpdateUnitInPlace(
                    existing = existing,
                    oldTag = oldTag,
                    desiredTag = desiredTag,
                    p = p,
                    targetMarginPx = targetMarginPx,
                    onAskAboutSelection = onAskAboutSelection,
                    carryTailWaves = if (isLastUnit) carryTailWaves else null,
                )
            ) {
                desiredTag.codeHolder = oldTag.codeHolder
                desiredTag.tableHolder = oldTag.tableHolder
                existing.tag = desiredTag
                return@forEachIndexed
            }

            val createdCodeHolder: CodeCardHolder?
            val createdTableHolder: TableCardHolder?
            val unitCarry = if (isLastUnit) carryTailWaves else null
            val view: View = when (unit) {
                is MdRenderUnit.ProseRun -> {
                    createdCodeHolder = null
                    createdTableHolder = null
                    buildProseRunView(context, unit.blocks, p, scale, highlightQuery, selectableText, askLabel, onAskAboutSelection).also { tv ->
                        if (tv is SelectableProseTextView && (applyTailFade || unitCarry != null)) {
                            val prepared = tv.streamingInkAnimator.prepareContent(
                                tv = tv,
                                content = tv.text,
                                isStreaming = applyTailFade,
                                carrySnapshot = unitCarry,
                            )
                            if (prepared is Spannable) {
                                tv.setText(prepared, TextView.BufferType.SPANNABLE)
                            } else {
                                tv.text = prepared
                            }
                        }
                    }
                }
                is MdRenderUnit.SingleBlock -> when (val block = unit.block) {
                    is MdBlock.ListItemBlock -> {
                        createdCodeHolder = null
                        createdTableHolder = null
                        buildChecklistView(context, block, p, scale, highlightQuery, selectableText, askLabel, onAskAboutSelection).also { row ->
                            if ((applyTailFade || unitCarry != null) && row is LinearLayout && row.childCount >= 2) {
                                val bodyTv = row.getChildAt(row.childCount - 1) as? SelectableProseTextView
                                if (bodyTv != null) {
                                    val prepared = bodyTv.streamingInkAnimator.prepareContent(
                                        tv = bodyTv,
                                        content = bodyTv.text,
                                        isStreaming = applyTailFade,
                                        carrySnapshot = unitCarry,
                                    )
                                    if (prepared is Spannable) {
                                        bodyTv.setText(prepared, TextView.BufferType.SPANNABLE)
                                    } else {
                                        bodyTv.text = prepared
                                    }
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
                        if (applyTailFade || unitCarry != null) {
                            val prepared = holder.codeTv.streamingInkAnimator.prepareContent(
                                tv = holder.codeTv,
                                content = holder.codeTv.text,
                                isStreaming = applyTailFade,
                                carrySnapshot = unitCarry,
                            )
                            if (prepared is Spannable) {
                                holder.codeTv.setText(prepared, TextView.BufferType.SPANNABLE)
                            } else {
                                holder.codeTv.text = prepared
                            }
                        }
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
                            if (tv is SelectableProseTextView && (applyTailFade || unitCarry != null)) {
                                val prepared = tv.streamingInkAnimator.prepareContent(
                                    tv = tv,
                                    content = tv.text,
                                    isStreaming = applyTailFade,
                                    carrySnapshot = unitCarry,
                                )
                                if (prepared is Spannable) {
                                    tv.setText(prepared, TextView.BufferType.SPANNABLE)
                                } else {
                                    tv.text = prepared
                                }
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
                val isStructuralNewBlock = applyTailFade &&
                    idx >= prevChildCount &&
                    prevChildCount > 0 &&
                    (firstBlock is MdBlock.CodeBlock ||
                        firstBlock is MdBlock.TableBlock ||
                        firstBlock is MdBlock.QuoteBlock ||
                        firstBlock is MdBlock.DividerBlock ||
                        firstBlock is MdBlock.MediaBlock)
                if (isStructuralNewBlock) {
                    animateDynamicStreamingBlockReveal(view)
                }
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
        carryTailWaves: StreamingTailWaveSnapshot? = null,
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
                val rendered = if (desiredTag.streamingTailFade || existing.streamingInkAnimator.hasActiveWaves() || carryTailWaves != null) {
                    existing.streamingInkAnimator.prepareContent(
                        tv = existing,
                        content = baseRendered,
                        isStreaming = desiredTag.streamingTailFade,
                        carrySnapshot = carryTailWaves,
                    )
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
                        val rendered = if (desiredTag.streamingTailFade || bodyTv.streamingInkAnimator.hasActiveWaves() || carryTailWaves != null) {
                            bodyTv.streamingInkAnimator.prepareContent(
                                tv = bodyTv,
                                content = baseRendered,
                                isStreaming = desiredTag.streamingTailFade,
                                carrySnapshot = carryTailWaves,
                            )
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
                        val baseContent: CharSequence = if (shouldRunFullHighlight) {
                            holder.lastHighlightUptimeMs = nowMs
                            holder.isHighlightedFinal = !desiredTag.streamingTailFade
                            highlightCode(newBlock.code, desiredTag.highlightQuery, p.isDark, p.accent)
                        } else {
                            holder.isHighlightedFinal = false
                            newBlock.code
                        }
                        val content = if (desiredTag.streamingTailFade || holder.codeTv.streamingInkAnimator.hasActiveWaves() || carryTailWaves != null) {
                            holder.codeTv.streamingInkAnimator.prepareContent(
                                tv = holder.codeTv,
                                content = baseContent,
                                isStreaming = desiredTag.streamingTailFade,
                                carrySnapshot = carryTailWaves,
                            )
                        } else {
                            baseContent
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
                        val newFitViewport = shouldFitTableToViewport(newBlock.rows)
                        if (newColCount != holder.colCount || newFitViewport != holder.fitViewport || newBlock.rows.isEmpty()) return false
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

    private fun resolveLeadingMarginInkAlpha(sp: Spanned?, start: Int, textLen: Int): Float {
        if (sp == null || textLen <= 0) return 1f
        val safeStart = start.coerceIn(0, textLen - 1)
        val probeEnd = (safeStart + 1).coerceAtMost(textLen)
        val spans = sp.getSpans(safeStart, probeEnd, StreamingInkAlphaSpan::class.java)
        return spans.firstOrNull()?.alphaFraction?.coerceIn(0f, 1f) ?: 1f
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
            val inkAlpha = resolveLeadingMarginInkAlpha(sp, start, text.length)
            p.color = ColorUtils.setAlphaComponent(
                dotColor,
                (Color.alpha(dotColor) * inkAlpha).roundToInt().coerceIn(0, 255),
            )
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
            val inkAlpha = resolveLeadingMarginInkAlpha(sp, start, text.length)
            p.style = Paint.Style.FILL
            p.color = ColorUtils.setAlphaComponent(
                textColor,
                (Color.alpha(textColor) * inkAlpha).roundToInt().coerceIn(0, 255),
            )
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
            val sp = text as? Spanned
            val inkAlpha = resolveLeadingMarginInkAlpha(sp, start, text.length)
            p.style = Paint.Style.FILL
            p.color = ColorUtils.setAlphaComponent(
                stripeColor,
                (Color.alpha(stripeColor) * inkAlpha).roundToInt().coerceIn(0, 255),
            )
            p.isAntiAlias = true
            val left = if (dir >= 0) (x + baseIndentPx).toFloat() else (x - baseIndentPx - stripeWidthPx).toFloat()
            val right = left + stripeWidthPx
            val r = stripeWidthPx * 0.5f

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

    private class MarkdownChecklistSpan(
        private val baseIndentPx: Int,
        private val markerSlotPx: Int,
        private val boxSizePx: Float,
        private val cornerRadiusPx: Float,
        private val strokeWidthPx: Float,
        private val isChecked: Boolean,
        private val fillColor: Int,
        private val borderColor: Int,
        private val checkColor: Int,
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
            val oldCap = p.strokeCap
            val oldAa = p.isAntiAlias
            p.isAntiAlias = true
            val left = if (dir >= 0) (x + baseIndentPx).toFloat() else (x - baseIndentPx - boxSizePx).toFloat()
            val cy = baseline + p.ascent() * 0.36f
            val boxTop = cy - boxSizePx * 0.5f
            val rect = RectF(left, boxTop, left + boxSizePx, boxTop + boxSizePx)
            if (isChecked) {
                p.style = Paint.Style.FILL
                p.color = fillColor
                c.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, p)
                p.style = Paint.Style.STROKE
                p.color = checkColor
                p.strokeWidth = strokeWidthPx * 1.35f
                p.strokeCap = Paint.Cap.ROUND
                val x1 = left + boxSizePx * 0.25f
                val y1 = boxTop + boxSizePx * 0.53f
                val x2 = left + boxSizePx * 0.44f
                val y2 = boxTop + boxSizePx * 0.72f
                val x3 = left + boxSizePx * 0.76f
                val y3 = boxTop + boxSizePx * 0.31f
                c.drawLine(x1, y1, x2, y2, p)
                c.drawLine(x2, y2, x3, y3, p)
            } else {
                p.style = Paint.Style.STROKE
                p.color = borderColor
                p.strokeWidth = strokeWidthPx
                c.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, p)
            }
            p.style = oldStyle
            p.color = oldColor
            p.strokeWidth = oldStroke
            p.strokeCap = oldCap
            p.isAntiAlias = oldAa
        }
    }

    /**
     * Converts raw Markdown into clean, multi-line plain text for the Select Text reader
     * and clipboard copy, stripping all block/inline Markdown syntax (`###`, `**`, `---`,
     * `| --- |`, ```` ``` ````, `>`, `- [x]`, `[label](url)`, `![alt](url)`, `<br>`, `\*`, etc.)
     * while preserving code contents, math (`2**10`), globs (`*.go`), and identifiers (`__init__`).
     */
    fun formatSelectablePlainText(rawText: String): String {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return ""
        val blocks = tokenizeBlocks(trimmed)
        if (blocks.isEmpty()) return trimmed

        val out = StringBuilder(trimmed.length)
        var lastEmittedBlock: MdBlock? = null

        fun appendSeparator(nextBlock: MdBlock) {
            val prev = lastEmittedBlock ?: return
            if (prev is MdBlock.ListItemBlock && nextBlock is MdBlock.ListItemBlock) {
                out.append('\n')
            } else {
                out.append("\n\n")
            }
        }

        for (block in blocks) {
            when (block) {
                is MdBlock.DividerBlock -> Unit
                is MdBlock.Heading -> {
                    val clean = stripInlineMarkdownForSelection(block.text).trim()
                    if (clean.isNotEmpty()) {
                        appendSeparator(block)
                        out.append(clean)
                        lastEmittedBlock = block
                    }
                }
                is MdBlock.ParagraphBlock -> {
                    val clean = stripInlineMarkdownForSelection(block.text).trim()
                    if (clean.isNotEmpty()) {
                        appendSeparator(block)
                        out.append(clean)
                        lastEmittedBlock = block
                    }
                }
                is MdBlock.QuoteBlock -> {
                    val clean = stripInlineMarkdownForSelection(block.text).trim()
                    if (clean.isNotEmpty()) {
                        appendSeparator(block)
                        out.append(clean)
                        lastEmittedBlock = block
                    }
                }
                is MdBlock.ListItemBlock -> {
                    val clean = stripInlineMarkdownForSelection(block.text).trim()
                    if (clean.isNotEmpty()) {
                        appendSeparator(block)
                        out.append(clean)
                        lastEmittedBlock = block
                    }
                }
                is MdBlock.TableBlock -> {
                    val rowStrings = block.rows.mapNotNull { row ->
                        val cells = row.map { stripInlineMarkdownForSelection(it).trim() }.filter { it.isNotEmpty() }
                        if (cells.isEmpty()) null else cells.joinToString("   ")
                    }
                    if (rowStrings.isNotEmpty()) {
                        appendSeparator(block)
                        out.append(rowStrings.joinToString("\n"))
                        lastEmittedBlock = block
                    }
                }
                is MdBlock.CodeBlock -> {
                    val code = block.code.trimEnd('\n')
                    if (code.isNotEmpty()) {
                        appendSeparator(block)
                        out.append(code)
                        lastEmittedBlock = block
                    }
                }
                is MdBlock.MediaBlock -> {
                    val alt = stripInlineMarkdownForSelection(block.alt).trim()
                    if (alt.isNotEmpty()) {
                        appendSeparator(block)
                        out.append(alt)
                        lastEmittedBlock = block
                    }
                }
            }
        }
        return out.toString().ifBlank { trimmed }
    }

    /**
     * Renders an entire Markdown message into a single continuous, rich, character-selectable
     * [SpannableStringBuilder] for the Select Text page so users can drag selection handles across
     * headings, paragraphs, lists, checklists, blockquotes, tables, and code blocks with zero
     * raw Markdown syntax symbols and full selection highlight visibility.
     */
    fun formatSelectableDocument(
        context: Context,
        rawText: String,
        palette: ThemePalette,
        scaleFactor: Float = AppStore.chatFontScale.scaleFactor,
    ): SpannableStringBuilder {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return SpannableStringBuilder()
        val blocks = tokenizeBlocks(trimmed)
        if (blocks.isEmpty()) return SpannableStringBuilder(trimmed)

        val builder = SpannableStringBuilder()
        val dm = context.resources.displayMetrics
        val blankGapPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            7.5f * scaleFactor,
            dm,
        ).roundToInt()
        var lastEmittedBlock: MdBlock? = null

        fun appendBlockBreak(nextBlock: MdBlock) {
            val prev = lastEmittedBlock ?: return
            if (prev is MdBlock.ListItemBlock && nextBlock is MdBlock.ListItemBlock) {
                builder.append('\n')
            } else {
                builder.append('\n')
                val gapStart = builder.length
                builder.append('\n')
                builder.setSpan(
                    AbsoluteSizeSpan(blankGapPx, false),
                    gapStart,
                    builder.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }

        for (block in blocks) {
            when (block) {
                is MdBlock.DividerBlock -> Unit
                is MdBlock.Heading -> {
                    val inline = buildInlineSpannable(
                        context = context,
                        rawText = block.text,
                        palette = palette,
                        baseTextColor = palette.textPrimary,
                        scaleFactor = scaleFactor,
                        highlightQuery = null,
                        onBubbleSurface = false,
                        useReplacementSpanForInlineCode = false,
                    )
                    if (inline.toString().isBlank()) continue
                    appendBlockBreak(block)
                    val start = builder.length
                    builder.append(inline)
                    val end = builder.length
                    val headingSp = when (block.level) {
                        1 -> 20.5f
                        2 -> 18.5f
                        3 -> 17.0f
                        else -> 16.2f
                    }
                    val headingPx = TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_SP,
                        headingSp * scaleFactor,
                        dm,
                    ).roundToInt()
                    builder.setSpan(
                        AbsoluteSizeSpan(headingPx, false),
                        start,
                        end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                    builder.setSpan(
                        CustomTypefaceSpan(if (block.level <= 2) fontBold else fontSemibold),
                        start,
                        end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                    lastEmittedBlock = block
                }
                is MdBlock.ParagraphBlock -> {
                    val inline = buildInlineSpannable(
                        context = context,
                        rawText = block.text,
                        palette = palette,
                        baseTextColor = palette.textPrimary,
                        scaleFactor = scaleFactor,
                        highlightQuery = null,
                        onBubbleSurface = false,
                        useReplacementSpanForInlineCode = false,
                    )
                    if (inline.toString().isBlank()) continue
                    appendBlockBreak(block)
                    builder.append(inline)
                    lastEmittedBlock = block
                }
                is MdBlock.QuoteBlock -> {
                    val inline = buildInlineSpannable(
                        context = context,
                        rawText = block.text,
                        palette = palette,
                        baseTextColor = palette.textSecondary,
                        scaleFactor = scaleFactor,
                        highlightQuery = null,
                        onBubbleSurface = false,
                        useReplacementSpanForInlineCode = false,
                    )
                    if (inline.toString().isBlank()) continue
                    appendBlockBreak(block)
                    val start = builder.length
                    builder.append(inline)
                    val end = builder.length
                    val quotePx = TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_SP,
                        15.0f * scaleFactor,
                        dm,
                    ).roundToInt()
                    builder.setSpan(
                        AbsoluteSizeSpan(quotePx, false),
                        start,
                        end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                    builder.setSpan(
                        ForegroundColorSpan(palette.textSecondary),
                        start,
                        end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                    val baseIndentPx = if (block.indentLevel > 0) context.dp(12f * scaleFactor * block.indentLevel) else 0
                    builder.setSpan(
                        MarkdownQuoteSpan(
                            baseIndentPx = baseIndentPx,
                            stripeWidthPx = context.dpF(3f),
                            indentPx = context.dp(14f),
                            stripeColor = palette.accent,
                            firstLineTopOffsetPx = 0,
                            lineSpacingExtraPx = context.dpF(PROSE_LINE_SPACING_EXTRA_DP),
                        ),
                        start,
                        end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                    lastEmittedBlock = block
                }
                is MdBlock.ListItemBlock -> {
                    val inline = buildInlineSpannable(
                        context = context,
                        rawText = block.text,
                        palette = palette,
                        baseTextColor = if (block.isChecklist && block.isChecked) palette.textSecondary else palette.textPrimary,
                        scaleFactor = scaleFactor,
                        highlightQuery = null,
                        onBubbleSurface = false,
                        useReplacementSpanForInlineCode = false,
                    )
                    if (inline.toString().isBlank()) continue
                    appendBlockBreak(block)
                    val start = builder.length
                    builder.append(inline)
                    val end = builder.length
                    val baseIndentPx = if (block.indentLevel > 0) context.dp(14f * scaleFactor * block.indentLevel) else 0
                    when {
                        block.isChecklist -> {
                            builder.setSpan(
                                MarkdownChecklistSpan(
                                    baseIndentPx = baseIndentPx,
                                    markerSlotPx = context.dp(22f * scaleFactor),
                                    boxSizePx = context.dpF(14.5f * scaleFactor),
                                    cornerRadiusPx = context.dpF(4f),
                                    strokeWidthPx = context.dpF(1.3f),
                                    isChecked = block.isChecked,
                                    fillColor = palette.accent,
                                    borderColor = palette.textMuted,
                                    checkColor = palette.onAccent,
                                ),
                                start,
                                end,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                            )
                            if (block.isChecked) {
                                builder.setSpan(
                                    ForegroundColorSpan(palette.textSecondary),
                                    start,
                                    end,
                                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                                )
                            }
                        }
                        block.isOrdered -> {
                            val markerPx = TypedValue.applyDimension(
                                TypedValue.COMPLEX_UNIT_SP,
                                15.2f * scaleFactor,
                                dm,
                            )
                            orderedMarkerMeasurePaint.textSize = markerPx
                            orderedMarkerMeasurePaint.typeface = fontSemibold
                            val measuredMarkerW = orderedMarkerMeasurePaint.measureText(block.marker)
                            val markerSlotPx = maxOf(
                                context.dp(24f * scaleFactor),
                                (measuredMarkerW + context.dpF(7f * scaleFactor)).roundToInt(),
                            )
                            builder.setSpan(
                                MarkdownOrderedMarkerSpan(
                                    baseIndentPx = baseIndentPx,
                                    markerSlotPx = markerSlotPx,
                                    marker = block.marker,
                                    textSizePx = markerPx,
                                    textColor = palette.textPrimary,
                                    tf = fontSemibold,
                                ),
                                start,
                                end,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                            )
                        }
                        else -> {
                            val hollow = block.indentLevel > 0
                            builder.setSpan(
                                MarkdownBulletSpan(
                                    baseIndentPx = baseIndentPx,
                                    markerSlotPx = context.dp(20f * scaleFactor),
                                    dotRadiusPx = context.dpF((if (hollow) 2.2f else 2.5f) * scaleFactor),
                                    dotColor = if (hollow) palette.textSecondary else palette.textPrimary,
                                    hollow = hollow,
                                    strokeWidthPx = context.dpF(1.3f),
                                ),
                                start,
                                end,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                            )
                        }
                    }
                    lastEmittedBlock = block
                }
                is MdBlock.TableBlock -> {
                    val renderedRows = block.rows.mapNotNull { row ->
                        val renderedCells = row.map { cell ->
                            buildInlineSpannable(
                                context = context,
                                rawText = cell,
                                palette = palette,
                                baseTextColor = palette.textPrimary,
                                scaleFactor = scaleFactor * 0.94f,
                                highlightQuery = null,
                                onBubbleSurface = false,
                                useReplacementSpanForInlineCode = false,
                            )
                        }.filter { it.toString().isNotBlank() }
                        renderedCells.ifEmpty { null }
                    }
                    if (renderedRows.isEmpty()) continue
                    appendBlockBreak(block)
                    val tableTextPx = TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_SP,
                        14.5f * scaleFactor,
                        dm,
                    ).roundToInt()
                    renderedRows.forEachIndexed { rIdx, cells ->
                        if (rIdx > 0) builder.append('\n')
                        val rowStart = builder.length
                        cells.forEachIndexed { cIdx, cellSpan ->
                            if (cIdx > 0) builder.append("   ")
                            builder.append(cellSpan)
                        }
                        val rowEnd = builder.length
                        builder.setSpan(
                            AbsoluteSizeSpan(tableTextPx, false),
                            rowStart,
                            rowEnd,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                        if (rIdx == 0) {
                            builder.setSpan(
                                CustomTypefaceSpan(fontSemibold),
                                rowStart,
                                rowEnd,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                            )
                        }
                    }
                    lastEmittedBlock = block
                }
                is MdBlock.CodeBlock -> {
                    val code = block.code.trimEnd('\n')
                    if (code.isEmpty()) continue
                    appendBlockBreak(block)
                    val start = builder.length
                    builder.append(code)
                    val end = builder.length
                    val codePx = TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_SP,
                        13.2f * scaleFactor,
                        dm,
                    ).roundToInt()
                    builder.setSpan(
                        CustomTypefaceSpan(Typeface.MONOSPACE),
                        start,
                        end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                    builder.setSpan(
                        AbsoluteSizeSpan(codePx, false),
                        start,
                        end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                    builder.setSpan(
                        LeadingMarginSpan.Standard(context.dp(10f)),
                        start,
                        end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                    lastEmittedBlock = block
                }
                is MdBlock.MediaBlock -> {
                    val alt = stripInlineMarkdownForSelection(block.alt).trim()
                    if (alt.isEmpty()) continue
                    appendBlockBreak(block)
                    val start = builder.length
                    builder.append(alt)
                    builder.setSpan(
                        ForegroundColorSpan(palette.textSecondary),
                        start,
                        builder.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                    lastEmittedBlock = block
                }
            }
        }
        return if (builder.toString().isBlank()) SpannableStringBuilder(trimmed) else builder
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
                            paraSpanEnd,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                        builder.setSpan(
                            CustomTypefaceSpan(if (block.level <= 2) fontBold else fontSemibold),
                            blockStart,
                            paraSpanEnd,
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
                            paraSpanEnd,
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

    internal fun estimatedTableCellVisualUnits(raw: String): Int {
        val cleaned = stripInlineMarkdownForSelection(raw)
        var maxLineUnits = 0
        var currentUnits = 0
        var i = 0
        while (i < cleaned.length) {
            val cp = cleaned.codePointAt(i)
            i += Character.charCount(cp)
            if (cp == 0x0A || cp == 0x0D) {
                if (currentUnits > maxLineUnits) maxLineUnits = currentUnits
                currentUnits = 0
            } else if (cp >= 0x2E80) {
                currentUnits += 2
            } else {
                currentUnits += 1
            }
        }
        return maxOf(maxLineUnits, currentUnits)
    }

    /**
     * 1–2 column tables (key/value summaries) and compact 3-column tables fit 100% inside the
     * chat viewport width without horizontal cutoff or overlaid scroll badges (1:1 iOS parity).
     */
    internal fun shouldFitTableToViewport(rows: List<List<String>>): Boolean {
        val colCount = rows.maxOfOrNull { it.size } ?: 0
        if (colCount <= 2) return true
        if (colCount == 3) {
            val maxColUnits = IntArray(3)
            for (row in rows) {
                for (c in 0 until minOf(3, row.size)) {
                    val u = estimatedTableCellVisualUnits(row[c])
                    if (u > maxColUnits[c]) maxColUnits[c] = u
                }
            }
            val totalUnits = maxColUnits.sum()
            val widestCol = maxColUnits.maxOrNull() ?: 0
            return totalUnits <= 38 && widestCol <= 18
        }
        return false
    }

    internal fun computeTableColumnLayout(
        rows: List<List<String>>,
        availWidthPx: Int,
        fitViewport: Boolean,
        scrollMaxColPx: Int,
    ): TableColumnSpec {
        val colCount = (rows.maxOfOrNull { it.size } ?: 1).coerceAtLeast(1)
        val safeAvail = availWidthPx.coerceAtLeast(scrollMaxColPx)
        if (!fitViewport) {
            return TableColumnSpec(
                fitViewport = false,
                colMaxWidthsPx = IntArray(colCount) { scrollMaxColPx },
                shrinkCols = BooleanArray(colCount) { false },
                stretchCols = BooleanArray(colCount) { true },
            )
        }
        if (colCount == 1) {
            return TableColumnSpec(
                fitViewport = true,
                colMaxWidthsPx = intArrayOf(safeAvail),
                shrinkCols = booleanArrayOf(true),
                stretchCols = booleanArrayOf(true),
            )
        }
        if (colCount == 2) {
            var u0 = 0
            var u1 = 0
            for (row in rows) {
                if (row.isNotEmpty()) u0 = maxOf(u0, estimatedTableCellVisualUnits(row[0]))
                if (row.size >= 2) u1 = maxOf(u1, estimatedTableCellVisualUnits(row[1]))
            }
            return if (u1 in 1..12 && u0 > u1 * 2) {
                TableColumnSpec(
                    fitViewport = true,
                    colMaxWidthsPx = intArrayOf(Int.MAX_VALUE, (safeAvail * 0.40f).roundToInt()),
                    shrinkCols = booleanArrayOf(true, false),
                    stretchCols = booleanArrayOf(true, false),
                )
            } else {
                val cap0Ratio = if (u0 > 18 && u1 > 18) 0.44f else 0.40f
                TableColumnSpec(
                    fitViewport = true,
                    colMaxWidthsPx = intArrayOf((safeAvail * cap0Ratio).roundToInt(), Int.MAX_VALUE),
                    shrinkCols = booleanArrayOf(false, true),
                    stretchCols = booleanArrayOf(false, true),
                )
            }
        }
        val perColCap = (safeAvail * 0.46f).roundToInt()
        return TableColumnSpec(
            fitViewport = true,
            colMaxWidthsPx = IntArray(colCount) { perColCap },
            shrinkCols = BooleanArray(colCount) { true },
            stretchCols = BooleanArray(colCount) { true },
        )
    }

    private fun applyTableLayoutColumnFlags(tableLayout: TableLayout, spec: TableColumnSpec) {
        tableLayout.isStretchAllColumns = false
        tableLayout.isShrinkAllColumns = false
        for (c in spec.shrinkCols.indices) {
            tableLayout.setColumnShrinkable(c, spec.shrinkCols[c])
            tableLayout.setColumnStretchable(c, spec.stretchCols[c])
        }
    }

    private fun buildTableCellView(
        context: Context,
        cellText: String,
        isHeader: Boolean,
        maxColWidthPx: Int,
        p: ThemePalette,
        scale: Float,
        highlightQuery: String?,
        selectableText: Boolean,
        askLabel: String,
        onAskAboutSelection: ((String) -> Unit)?,
    ): SelectableProseTextView = SelectableProseTextView(context).apply {
        val rendered = buildInlineSpannable(context, cellText, p, p.textPrimary, scale * 0.96f, highlightQuery)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.2f * scale)
        typeface = if (isHeader) fontSemibold else fontRegular
        applyReadableBodyStyle()
        setTextColor(p.textPrimary)
        val hPad = context.dp(14f)
        val vPad = context.dp(if (isHeader) 11.5f else 11f)
        setPadding(hPad, vPad, hPad, vPad)
        minWidth = context.dp(76f)
        maxWidth = maxColWidthPx
        setLineSpacing(context.dpF(4.5f), 1f)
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
        rowIdx: Int,
        cells: List<String>,
        colCount: Int,
        colMaxWidthsPx: IntArray,
        headerBg: Int,
        altRowBg: Int,
        p: ThemePalette,
        scale: Float,
        highlightQuery: String?,
        selectableText: Boolean,
        askLabel: String,
        onAskAboutSelection: ((String) -> Unit)?,
    ): TableRow {
        val isHeader = rowIdx == 0
        val tableRow = TableRow(context).apply {
            when {
                isHeader -> setBackgroundColor(headerBg)
                rowIdx % 2 == 0 -> setBackgroundColor(altRowBg)
            }
            if (colCount > 1) {
                dividerDrawable = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    setColor(p.border)
                    setSize(context.dp(0.6f).coerceAtLeast(1), 1)
                }
                showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            }
        }
        for (c in 0 until colCount) {
            val cellText = cells.getOrElse(c) { "" }
            val maxW = colMaxWidthsPx.getOrElse(c) { context.dp(248f) }
            tableRow.addView(
                buildTableCellView(context, cellText, isHeader, maxW, p, scale, highlightQuery, selectableText, askLabel, onAskAboutSelection),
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
        val newSpec = computeTableColumnLayout(
            rows = newRows,
            availWidthPx = holder.approxAvailWidthPx,
            fitViewport = holder.fitViewport,
            scrollMaxColPx = holder.scrollMaxColPx,
        )
        val specChanged = !newSpec.colMaxWidthsPx.contentEquals(holder.columnSpec.colMaxWidthsPx) ||
            !newSpec.shrinkCols.contentEquals(holder.columnSpec.shrinkCols)
        if (specChanged) {
            holder.columnSpec = newSpec
            applyTableLayoutColumnFlags(tableLayout, newSpec)
        }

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
                val rowView = holder.rowViews[r]
                if (specChanged) {
                    for (c in 0 until holder.colCount) {
                        val cellTv = rowView.getChildAt(c) as? SelectableProseTextView ?: continue
                        cellTv.maxWidth = newSpec.colMaxWidthsPx.getOrElse(c) { holder.scrollMaxColPx }
                    }
                }
                if (!selectionChanged && prevCells == newCells) continue
                for (c in 0 until holder.colCount) {
                    val newText = newCells.getOrElse(c) { "" }
                    val prevText = prevCells?.getOrElse(c) { "" }
                    if (!selectionChanged && prevText == newText) continue
                    val cellTv = rowView.getChildAt(c) as? SelectableProseTextView ?: continue
                    val rendered = buildInlineSpannable(context, newText, p, p.textPrimary, scale * 0.96f, highlightQuery)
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
                    rowIdx = r,
                    cells = newCells,
                    colCount = holder.colCount,
                    colMaxWidthsPx = newSpec.colMaxWidthsPx,
                    headerBg = holder.headerBg,
                    altRowBg = holder.altRowBg,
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
        val fitViewport = shouldFitTableToViewport(rows)
        val screenWidthPx = context.resources.displayMetrics.widthPixels
        val approxAvailWidthPx = (screenWidthPx - context.dp(36f)).coerceAtLeast(context.dp(248f))
        val scrollMaxColPx = context.dp(248f)
        val columnSpec = computeTableColumnLayout(
            rows = rows,
            availWidthPx = approxAvailWidthPx,
            fitViewport = fitViewport,
            scrollMaxColPx = scrollMaxColPx,
        )
        val tableLayout = TableLayout(context).apply {
            applyTableLayoutColumnFlags(this, columnSpec)
        }
        val headerBg = ColorUtils.blendARGB(p.bgSurface, p.bgElevated, if (p.isDark) 0.82f else 0.76f)
        val altRowBg = ColorUtils.blendARGB(p.bgSurface, p.bgElevated, if (p.isDark) 0.28f else 0.36f)
        val rowViews = ArrayList<TableRow>(rows.size)
        val dividerViews = ArrayList<View>(maxOf(0, rows.size - 1))
        rows.forEachIndexed { rowIdx, cells ->
            val isHeader = rowIdx == 0
            val tableRow = buildTableRowView(
                context = context,
                rowIdx = rowIdx,
                cells = cells,
                colCount = colCount,
                colMaxWidthsPx = columnSpec.colMaxWidthsPx,
                headerBg = headerBg,
                altRowBg = altRowBg,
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
        val radiusPx = context.dpF(MiloRadius.MD)
        val strokePx = context.dp(0.75f).coerceAtLeast(1)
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
            if (fitViewport) {
                addView(
                    tableLayout,
                    FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT),
                )
            } else {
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
        }
        val holder = TableCardHolder(
            tableLayout = tableLayout,
            colCount = colCount,
            fitViewport = fitViewport,
            approxAvailWidthPx = approxAvailWidthPx,
            scrollMaxColPx = scrollMaxColPx,
            columnSpec = columnSpec,
            headerBg = headerBg,
            altRowBg = altRowBg,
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

    private val PYTHON_DUNDERS = setOf(
        "init", "main", "name", "file", "str", "repr", "len", "eq",
        "hash", "call", "dict", "class", "doc", "all", "enter", "exit",
        "iter", "next", "getitem", "setitem", "getattr", "setattr",
        "del", "new", "post_init", "slots", "version", "future", "path",
        "package", "spec", "annotations", "bases", "mro", "bool", "int",
        "float", "bytes", "format", "contains", "aenter", "aexit", "await",
    )

    private fun isEscapableMarkdownPunct(c: Char): Boolean =
        c == '\\' || c == '*' || c == '_' || c == '`' || c == '~' || c == '#' ||
            c == '[' || c == ']' || c == '(' || c == ')' || c == '>' || c == '-' || c == '!' || c == '|'

    private fun isAsciiAlnum(c: Char): Boolean =
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'

    private fun isStarDotGlob(s: String, idx: Int): Boolean =
        idx + 2 < s.length && s[idx] == '*' && s[idx + 1] == '.' && isAsciiAlnum(s[idx + 2])

    private fun isRawUrlLabel(label: String): Boolean {
        val low = label.trim().lowercase(Locale.US)
        return low.startsWith("http://") ||
            low.startsWith("https://") ||
            low.startsWith("www.") ||
            low.startsWith("mailto:")
    }

    private fun matchHtmlBreakTag(s: String, start: Int): Int {
        val n = s.length
        if (start + 3 >= n || s[start] != '<') return -1
        if ((s[start + 1] != 'b' && s[start + 1] != 'B') || (s[start + 2] != 'r' && s[start + 2] != 'R')) {
            return -1
        }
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
            if (s[j] == '\n') return -1
            if (s[j] == '`') {
                var k = j
                while (k < n && s[k] == '`') k++
                if (k - j == tickLen) return j
                j = k
                continue
            }
            j++
        }
        return -1
    }

    private fun findBalancedBracketClose(s: String, openBracket: Int): Int {
        val n = minOf(s.length, openBracket + MAX_INLINE_SCAN_SPAN)
        var depth = 0
        var j = openBracket + 1
        while (j < n) {
            val c = s[j]
            if (c == '\n') return -1
            if (c == '\\' && j + 1 < n) {
                j += 2
                continue
            }
            if (c == '`') {
                var t = 1
                while (j + t < n && s[j + t] == '`') t++
                val closeTick = findClosingBackticks(s, j + t, t)
                j = if (closeTick >= 0) closeTick + t else j + t
                continue
            }
            if (c == '[') {
                depth++
            } else if (c == ']') {
                if (depth == 0) return j
                depth--
            }
            j++
        }
        return -1
    }

    private fun looksLikeLinkOrFileTarget(raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty()) return false
        if (s.startsWith("<")) return true
        val first = s.substringBefore(' ').substringBefore('\t')
        val lower = first.lowercase(Locale.US)
        if (lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower.startsWith("file://") ||
            lower.startsWith("conversation://") ||
            lower.startsWith("milo://") ||
            lower.startsWith("mailto:") ||
            lower.startsWith("tel:") ||
            lower.startsWith("ftp://") ||
            lower.startsWith("javascript:") ||
            lower.startsWith("vbscript:") ||
            lower.startsWith("data:") ||
            lower.startsWith("www.") ||
            lower.startsWith("/") ||
            lower.startsWith("./") ||
            lower.startsWith("../") ||
            lower.startsWith("#") ||
            lower.contains("://")
        ) {
            return true
        }
        return first.contains('.') || first.contains('/')
    }

    private fun findClosingStarRun(s: String, start: Int, runLen: Int): Int {
        val n = minOf(s.length, start + MAX_INLINE_SCAN_SPAN)
        var j = start
        var crossedNewline = false
        while (j + runLen <= n) {
            if (s[j] == '\n') {
                if (j + 1 < s.length && s[j + 1] == '\n') return -1
                crossedNewline = true
                j++
                continue
            }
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
                    if (j > start && !s[j - 1].isWhitespace()) {
                        return j
                    }
                    if (crossedNewline && j > start && s[j - 1].isWhitespace() && k < s.length && !s[k].isWhitespace()) {
                        return -1
                    }
                }
                j = k
                continue
            }
            j++
        }
        return -1
    }

    private fun findClosingUnderscoreRun(s: String, start: Int, runLen: Int): Int {
        val n = minOf(s.length, start + MAX_INLINE_SCAN_SPAN)
        if (start >= n || s[start].isWhitespace()) return -1
        var j = start
        var crossedNewline = false
        while (j + runLen <= n) {
            if (s[j] == '\n') {
                if (j + 1 < s.length && s[j + 1] == '\n') return -1
                crossedNewline = true
                j++
                continue
            }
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
                    val rightOk = k == s.length || !isAsciiAlnum(s[k])
                    if (rightOk) return j
                }
                if (crossedNewline && k - j >= runLen && j > start && s[j - 1].isWhitespace() && k < s.length && !s[k].isWhitespace()) {
                    return -1
                }
                j = k
                continue
            }
            j++
        }
        return -1
    }

    private fun findClosingSingleEmphasis(s: String, start: Int, marker: Char): Int {
        val n = minOf(s.length, start + MAX_INLINE_SCAN_SPAN)
        var j = start
        while (j < n) {
            if (s[j] == '\n' && j + 1 < n && s[j + 1] == '\n') return -1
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

    internal fun stripInlineMarkdownForSelection(rawText: String): String {
        val out = StringBuilder(rawText.length)
        fun walk(segment: String) {
            val n = segment.length
            var i = 0
            while (i < n) {
                val ch = segment[i]
                // 0. Backslash-escaped Markdown punctuation
                if (ch == '\\' && i + 1 < n && isEscapableMarkdownPunct(segment[i + 1])) {
                    out.append(segment[i + 1])
                    i += 2
                    continue
                }
                // 0b. HTML <br>, <br/>, <br />
                if (ch == '<') {
                    val nextIdx = matchHtmlBreakTag(segment, i)
                    if (nextIdx >= 0) {
                        out.append('\n')
                        i = nextIdx
                        continue
                    }
                }
                // 1. Inline code: `...` or ``...``
                if (ch == '`') {
                    var tickLen = 1
                    while (i + tickLen < n && segment[i + tickLen] == '`') tickLen++
                    val close = findClosingBackticks(segment, i + tickLen, tickLen)
                    if (close >= 0) {
                        var inner = segment.substring(i + tickLen, close)
                        if (inner.length >= 2 && inner.startsWith(' ') && inner.endsWith(' ') && inner.isNotBlank()) {
                            inner = inner.substring(1, inner.length - 1)
                        }
                        if (inner.isNotEmpty()) {
                            out.append(inner)
                            i = close + tickLen
                            continue
                        }
                    }
                }
                // 2a. Inline image: ![alt](target)
                if (ch == '!' && i + 1 < n && segment[i + 1] == '[') {
                    val closeBracket = findBalancedBracketClose(segment, i + 1)
                    if (closeBracket > i + 1 && closeBracket + 1 < n && segment[closeBracket + 1] == '(') {
                        val target = extractMarkdownLinkTarget(segment, closeBracket + 1)
                        if (target != null) {
                            val alt = segment.substring(i + 2, closeBracket)
                            if (alt.isNotEmpty()) walk(alt)
                            i = target.second
                            continue
                        }
                    }
                }
                // 2b. Markdown link: [label](target)
                if (ch == '[') {
                    val closeBracket = findBalancedBracketClose(segment, i)
                    if (closeBracket > i + 1 && closeBracket + 1 < n && segment[closeBracket + 1] == '(') {
                        val target = extractMarkdownLinkTarget(segment, closeBracket + 1)
                        if (target != null) {
                            val normalized = normalizeLinkUrl(target.first)
                            if (normalized != null || looksLikeLinkOrFileTarget(target.first)) {
                                val label = segment.substring(i + 1, closeBracket)
                                if (isRawUrlLabel(label)) out.append(label) else walk(label)
                                i = target.second
                                continue
                            }
                        }
                    }
                }
                // 3a. Bold + Italic: ***...***
                if (ch == '*' && i + 2 < n && segment[i + 1] == '*' && segment[i + 2] == '*') {
                    val prevAlnum = i > 0 && isAsciiAlnum(segment[i - 1])
                    val nextOk = i + 3 < n && !segment[i + 3].isWhitespace() && segment[i + 3] != '*'
                    if (!prevAlnum && nextOk) {
                        val close = findClosingStarRun(segment, i + 3, 3)
                        if (close > i + 3) {
                            walk(segment.substring(i + 3, close))
                            i = close + 3
                            continue
                        }
                    }
                }
                // 3b. Bold: **...**
                if (ch == '*' && i + 1 < n && segment[i + 1] == '*') {
                    val prevAlnum = i > 0 && isAsciiAlnum(segment[i - 1])
                    val prevSlash = i > 0 && (segment[i - 1] == '/' || segment[i - 1] == '\\')
                    val nextSlash = i + 2 < n && (segment[i + 2] == '/' || segment[i + 2] == '\\')
                    val nextOk = i + 2 < n &&
                        !segment[i + 2].isWhitespace() &&
                        segment[i + 2] != '*' &&
                        !(prevAlnum && isAsciiAlnum(segment[i + 2])) &&
                        !(prevSlash && nextSlash) &&
                        !((i == 0 || segment[i - 1].isWhitespace()) && nextSlash)
                    if (nextOk) {
                        val close = findClosingStarRun(segment, i + 2, 2)
                        if (close > i + 2) {
                            walk(segment.substring(i + 2, close))
                            i = close + 2
                            continue
                        }
                    }
                }
                // 3c. Underscore bold / bold+italic: ___...___ or __...__
                if (ch == '_' && i + 1 < n && segment[i + 1] == '_') {
                    val runLen = if (i + 2 < n && segment[i + 2] == '_') 3 else 2
                    val leftOk = i == 0 || (!isAsciiAlnum(segment[i - 1]) && segment[i - 1] != '_')
                    if (leftOk && i + runLen < n && !segment[i + runLen].isWhitespace() && segment[i + runLen] != '_') {
                        val close = findClosingUnderscoreRun(segment, i + runLen, runLen)
                        if (close > i + runLen) {
                            val inner = segment.substring(i + runLen, close)
                            if (runLen == 2 && inner in PYTHON_DUNDERS) {
                                out.append(segment, i, close + 2)
                                i = close + 2
                                continue
                            }
                            walk(inner)
                            i = close + runLen
                            continue
                        }
                    }
                }
                // 4. Strikethrough: ~~...~~
                if (ch == '~' && i + 1 < n && segment[i + 1] == '~') {
                    val tildeLimit = minOf(n, i + 2 + MAX_INLINE_SCAN_SPAN)
                    val close = segment.substring(0, tildeLimit).indexOf("~~", i + 2)
                    if (close > i + 2 && !segment.substring(i + 2, close).contains("\n\n")) {
                        walk(segment.substring(i + 2, close))
                        i = close + 2
                        continue
                    }
                }
                // 5a. Italic: *...*
                if (ch == '*' && i + 1 < n && segment[i + 1] != '*' && !segment[i + 1].isWhitespace() && !isStarDotGlob(segment, i)) {
                    val close = findClosingSingleEmphasis(segment, i + 1, '*')
                    if (close > i + 1) {
                        walk(segment.substring(i + 1, close))
                        i = close + 1
                        continue
                    }
                }
                // 5b. Italic: _..._
                if (ch == '_' &&
                    (i == 0 || (!isAsciiAlnum(segment[i - 1]) && segment[i - 1] != '_')) &&
                    i + 1 < n && !segment[i + 1].isWhitespace() && segment[i + 1] != '_'
                ) {
                    val close = findClosingSingleEmphasis(segment, i + 1, '_')
                    if (close > i + 1) {
                        walk(segment.substring(i + 1, close))
                        i = close + 1
                        continue
                    }
                }
                out.append(ch)
                i++
            }
        }
        walk(rawText)
        return out.toString()
    }

    private fun buildInlineSpannable(
        context: Context,
        rawText: String,
        palette: ThemePalette,
        baseTextColor: Int,
        scaleFactor: Float,
        highlightQuery: String?,
        onBubbleSurface: Boolean = false,
        useReplacementSpanForInlineCode: Boolean = true,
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

        fun applyBoldColorPreservingLinks(start: Int, end: Int) {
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
        }

        fun appendInlineTokens(segment: String) {
            val n = segment.length
            var i = 0
            while (i < n) {
                val ch = segment[i]
                // 0. Backslash-escaped Markdown punctuation
                if (ch == '\\' && i + 1 < n && isEscapableMarkdownPunct(segment[i + 1])) {
                    builder.append(segment[i + 1])
                    i += 2
                    continue
                }
                // 0b. Inline HTML <br>, <br/>, <br />
                if (ch == '<') {
                    val nextIdx = matchHtmlBreakTag(segment, i)
                    if (nextIdx >= 0) {
                        builder.append('\n')
                        i = nextIdx
                        continue
                    }
                }
                // 1. Inline code: `...` or ``...``
                if (ch == '`') {
                    var tickLen = 1
                    while (i + tickLen < n && segment[i + tickLen] == '`') tickLen++
                    val close = findClosingBackticks(segment, i + tickLen, tickLen)
                    if (close >= 0) {
                        var inner = segment.substring(i + tickLen, close)
                        if (inner.length >= 2 && inner.startsWith(' ') && inner.endsWith(' ') && inner.isNotBlank()) {
                            inner = inner.substring(1, inner.length - 1)
                        }
                        if (inner.isNotEmpty()) {
                            val start = builder.length
                            val codeSizePx = TypedValue.applyDimension(
                                TypedValue.COMPLEX_UNIT_SP,
                                13.2f * scaleFactor,
                                context.resources.displayMetrics,
                            )
                            builder.append(inner)
                            if (!useReplacementSpanForInlineCode || inner.length > MAX_PILL_INLINE_CODE_LEN) {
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
                            i = close + tickLen
                            continue
                        }
                    }
                }
                // 2a. Inline image: ![alt](target) — avoid leaking stray '!'
                if (ch == '!' && i + 1 < n && segment[i + 1] == '[') {
                    val closeBracket = findBalancedBracketClose(segment, i + 1)
                    if (closeBracket > i + 1 && closeBracket + 1 < n && segment[closeBracket + 1] == '(') {
                        val target = extractMarkdownLinkTarget(segment, closeBracket + 1)
                        if (target != null) {
                            val alt = segment.substring(i + 2, closeBracket)
                            if (alt.isNotEmpty()) appendInlineTokens(alt)
                            i = target.second
                            continue
                        }
                    }
                }
                // 2b. Markdown link: [label](target) with balanced brackets, balanced parentheses & optional title
                if (ch == '[') {
                    val closeBracket = findBalancedBracketClose(segment, i)
                    if (closeBracket > i + 1 && closeBracket + 1 < n && segment[closeBracket + 1] == '(') {
                        val target = extractMarkdownLinkTarget(segment, closeBracket + 1)
                        if (target != null) {
                            val normalized = normalizeLinkUrl(target.first)
                            val label = segment.substring(i + 1, closeBracket)
                            if (normalized != null) {
                                val start = builder.length
                                if (isRawUrlLabel(label)) builder.append(label) else appendInlineTokens(label)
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
                            } else if (looksLikeLinkOrFileTarget(target.first)) {
                                // Relative file/anchor link or blocked unsafe scheme: render clean non-clickable label
                                if (isRawUrlLabel(label)) builder.append(label) else appendInlineTokens(label)
                                i = target.second
                                continue
                            }
                        }
                    }
                }
                // 3a. Bold + Italic: ***...***
                if (ch == '*' && i + 2 < n && segment[i + 1] == '*' && segment[i + 2] == '*') {
                    val prevAlnum = i > 0 && isAsciiAlnum(segment[i - 1])
                    val nextOk = i + 3 < n && !segment[i + 3].isWhitespace() && segment[i + 3] != '*'
                    if (!prevAlnum && nextOk) {
                        val close = findClosingStarRun(segment, i + 3, 3)
                        if (close > i + 3) {
                            val inner = segment.substring(i + 3, close)
                            val start = builder.length
                            appendInlineTokens(inner)
                            val end = builder.length
                            builder.setSpan(
                                StyleSpan(Typeface.BOLD_ITALIC),
                                start,
                                end,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                            )
                            applyBoldColorPreservingLinks(start, end)
                            i = close + 3
                            continue
                        }
                    }
                }
                // 3b. Bold: **...** (protects math `2**10` and globs `**/*.tmp`)
                if (ch == '*' && i + 1 < n && segment[i + 1] == '*') {
                    val prevAlnum = i > 0 && isAsciiAlnum(segment[i - 1])
                    val prevSlash = i > 0 && (segment[i - 1] == '/' || segment[i - 1] == '\\')
                    val nextSlash = i + 2 < n && (segment[i + 2] == '/' || segment[i + 2] == '\\')
                    val nextOk = i + 2 < n &&
                        !segment[i + 2].isWhitespace() &&
                        segment[i + 2] != '*' &&
                        !(prevAlnum && isAsciiAlnum(segment[i + 2])) &&
                        !(prevSlash && nextSlash) &&
                        !((i == 0 || segment[i - 1].isWhitespace()) && nextSlash)
                    if (nextOk) {
                        val close = findClosingStarRun(segment, i + 2, 2)
                        if (close > i + 2) {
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
                            applyBoldColorPreservingLinks(start, end)
                            i = close + 2
                            continue
                        }
                    }
                }
                // 3c. Underscore bold / bold+italic: ___...___ or __...__ (protects Python dunders like `__init__`)
                if (ch == '_' && i + 1 < n && segment[i + 1] == '_') {
                    val runLen = if (i + 2 < n && segment[i + 2] == '_') 3 else 2
                    val leftOk = i == 0 || (!isAsciiAlnum(segment[i - 1]) && segment[i - 1] != '_')
                    if (leftOk && i + runLen < n && !segment[i + runLen].isWhitespace() && segment[i + runLen] != '_') {
                        val close = findClosingUnderscoreRun(segment, i + runLen, runLen)
                        if (close > i + runLen) {
                            val inner = segment.substring(i + runLen, close)
                            if (runLen == 2 && inner in PYTHON_DUNDERS) {
                                builder.append(segment, i, close + 2)
                                i = close + 2
                                continue
                            }
                            val start = builder.length
                            appendInlineTokens(inner)
                            val end = builder.length
                            if (runLen == 3) {
                                builder.setSpan(
                                    StyleSpan(Typeface.BOLD_ITALIC),
                                    start,
                                    end,
                                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                                )
                            } else {
                                builder.setSpan(
                                    CustomTypefaceSpan(fontBold),
                                    start,
                                    end,
                                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                                )
                            }
                            applyBoldColorPreservingLinks(start, end)
                            i = close + runLen
                            continue
                        }
                    }
                }
                // 4. Strikethrough: ~~...~~
                if (ch == '~' && i + 1 < n && segment[i + 1] == '~') {
                    val tildeLimit = minOf(n, i + 2 + MAX_INLINE_SCAN_SPAN)
                    val close = segment.substring(0, tildeLimit).indexOf("~~", i + 2)
                    if (close > i + 2 && !segment.substring(i + 2, close).contains("\n\n")) {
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
                // 5a. Italic: *...* (protects file globs like `*.go`)
                if (ch == '*' && i + 1 < n && segment[i + 1] != '*' && !segment[i + 1].isWhitespace() && !isStarDotGlob(segment, i)) {
                    val close = findClosingSingleEmphasis(segment, i + 1, '*')
                    if (close > i + 1) {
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
                // 5b. Italic: _..._ (word-bounded so `foo_bar_baz` stays untouched)
                if (ch == '_' &&
                    (i == 0 || (!isAsciiAlnum(segment[i - 1]) && segment[i - 1] != '_')) &&
                    i + 1 < n && !segment[i + 1].isWhitespace() && segment[i + 1] != '_'
                ) {
                    val close = findClosingSingleEmphasis(segment, i + 1, '_')
                    if (close > i + 1) {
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
