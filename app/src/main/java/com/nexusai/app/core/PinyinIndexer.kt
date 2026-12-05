package com.nexusai.app.core

import java.text.Collator
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * WeChat-compatible A-Z / # alphabetical indexer & sort-key helper for mixed CJK + ASCII contact names.
 * Works identically on Android (API 26+) and JVM unit tests.
 */
object PinyinIndexer {

    val INDEX_LETTERS: List<String> = ('A'..'Z').map { it.toString() } + "#"

    /** Skip expensive Pinyin initial extraction on multi-KB message bodies (use fast substring matching instead). */
    const val MAX_PINYIN_INDEX_CHARS: Int = 512

    private const val CJK_MAIN_START = 0x4E00
    private const val CJK_MAIN_END = 0x9FFF
    private val COMBINING_MARKS_REGEX = Regex("""\p{InCombiningDiacriticalMarks}+""")
    private val WHITESPACE_REGEX = Regex("""\s+""")

    // Direct O(1) lookup table for CJK Unified Ideographs (0x4E00..0x9FFF).
    // Entry 0 means uncached; '#' means non-letter; 'A'..'Z' is the resolved Pinyin initial.
    private val cjkInitialCache = CharArray(CJK_MAIN_END - CJK_MAIN_START + 1)
    private val cjkExtInitialCache = ConcurrentHashMap<Char, Char>()

    private val chinaCollator: Collator = Collator.getInstance(Locale.CHINA).apply {
        strength = Collator.PRIMARY
    }

    // Standard GB2312 first-letter boundaries (I, U, V omitted in Pinyin initials)
    private val gbBoundaries: List<Pair<String, String>> = listOf(
        "A" to "\u963F", // 阿
        "B" to "\u82AD", // 芭
        "C" to "\u64E6", // 擦
        "D" to "\u642D", // 搭
        "E" to "\u86FE", // 蛾
        "F" to "\u53D1", // 发
        "G" to "\u5676", // 噶
        "H" to "\u54C8", // 哈
        "J" to "\u51FB", // 击
        "K" to "\u5580", // 喀
        "L" to "\u5783", // 垃
        "M" to "\u5988", // 妈
        "N" to "\u62FF", // 拿
        "O" to "\u54E6", // 哦
        "P" to "\u556A", // 啪
        "Q" to "\u671F", // 期
        "R" to "\u7136", // 然
        "S" to "\u6492", // 撒
        "T" to "\u584C", // 塌
        "W" to "\u6316", // 挖
        "X" to "\u6614", // 昔
        "Y" to "\u538B", // 压
        "Z" to "\u531D", // 匝
    )

    // Explicit polyphonic / common Bot contact & surname Pinyin initial table
    private val commonInitialMap: Map<Char, String> = mapOf(
        '幕' to "M", '僚' to "L", '长' to "Z", '总' to "Z", '控' to "K",
        '代' to "D", '码' to "M", '架' to "J", '构' to "G", '师' to "S",
        '审' to "S", '查' to "C", '助' to "Z", '手' to "S",
        '视' to "S", '觉' to "J", '设' to "S", '计' to "J", '导' to "D",
        '运' to "Y", '维' to "W", '值' to "Z", '班' to "B", '官' to "G",
        '数' to "S", '据' to "J", '优' to "Y", '化' to "H",
        '日' to "R", '报' to "B", '结' to "J",
        '产' to "C", '品' to "P", '搭' to "D", '档' to "D",
        '测' to "C", '试' to "S", '巡' to "X", '检' to "J",
        '简' to "J", '任' to "R", '务' to "W", '变' to "B", '更' to "G",
        '阿' to "A", '安' to "A", '艾' to "A", '奥' to "A",
        '白' to "B", '百' to "B", '北' to "B", '编' to "B", '程' to "C",
        '陈' to "C", '程' to "C", '成' to "C", '创' to "C", '曹' to "C",
        '大' to "D", '邓' to "D", '丁' to "D", '东' to "D", '董' to "D", '杜' to "D",
        '二' to "E", '尔' to "E",
        '方' to "F", '飞' to "F", '冯' to "F", '服' to "F", '风' to "F",
        '高' to "G", '工' to "G", '公' to "G", '郭' to "G", '光' to "G",
        '海' to "H", '韩' to "H", '何' to "H", '黑' to "H", '红' to "H", '胡' to "H", '黄' to "H", '华' to "H",
        '极' to "J", '集' to "J", '技' to "J", '加' to "J", '江' to "J", '姜' to "J", '金' to "J",
        '开' to "K", '康' to "K", '科' to "K", '空' to "K", '快' to "K",
        '蓝' to "L", '李' to "L", '理' to "L", '力' to "L", '联' to "L", '林' to "L", '刘' to "L", '龙' to "L", '陆' to "L",
        '马' to "M", '麦' to "M", '毛' to "M", '梅' to "M", '美' to "M", '孟' to "M", '米' to "M", '明' to "M", '模' to "M", '墨' to "M",
        '南' to "N", '脑' to "N", '内' to "N", '能' to "N", '年' to "N", '牛' to "N",
        '欧' to "O",
        '潘' to "P", '彭' to "P", '平' to "P", '评' to "P", '葡' to "P",
        '奇' to "Q", '企' to "Q", '千' to "Q", '钱' to "Q", '乔' to "Q", '秦' to "Q", '青' to "Q", '清' to "Q", '全' to "Q",
        '人' to "R", '软' to "R", '瑞' to "R",
        '三' to "S", '山' to "S", '商' to "S", '上' to "S", '沈' to "S", '生' to "S", '石' to "S", '时' to "S", '史' to "S", '算' to "S", '孙' to "S",
        '太' to "T", '唐' to "T", '陶' to "T", '特' to "T", '天' to "T", '田' to "T", '通' to "T", '图' to "T", '推' to "T",
        '外' to "W", '万' to "W", '王' to "W", '网' to "W", '微' to "W", '魏' to "W", '文' to "W", '吴' to "W", '武' to "W", '物' to "W",
        '西' to "X", '夏' to "X", '先' to "X", '线' to "X", '香' to "X", '小' to "X", '谢' to "X", '心' to "X", '新' to "X", '星' to "X", '徐' to "X", '许' to "X",
        '亚' to "Y", '严' to "Y", '杨' to "Y", '叶' to "Y", '一' to "Y", '医' to "Y", '艺' to "Y", '音' to "Y", '银' to "Y", '英' to "Y", '用' to "Y", '于' to "Y", '余' to "Y", '袁' to "Y", '云' to "Y",
        '曾' to "Z", '张' to "Z", '章' to "Z", '赵' to "Z", '郑' to "Z", '智' to "Z", '中' to "Z", '周' to "Z", '朱' to "Z", '专' to "Z", '资' to "Z", '自' to "Z", '走' to "Z", '组' to "Z", '作' to "Z", '左' to "Z",
    )

    private val icuTransliterateFn: ((String) -> String?)? by lazy {
        try {
            val clazz = Class.forName("android.icu.text.Transliterator")
            val getInstance = clazz.getMethod("getInstance", String::class.java)
            val inst = getInstance.invoke(null, "Han-Latin; Latin-ASCII") ?: return@lazy null
            val transliterate = clazz.getMethod("transliterate", String::class.java)
            val fn: (String) -> String? = { input ->
                synchronized(inst) {
                    transliterate.invoke(inst, input) as? String
                }
            }
            fn
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Resolves and caches the uppercase Pinyin initial ('A'..'Z' or '#') for a single CJK character.
     */
    internal fun cachedCjkInitial(ch: Char): Char {
        val code = ch.code
        if (code in CJK_MAIN_START..CJK_MAIN_END) {
            val cached = cjkInitialCache[code - CJK_MAIN_START]
            if (cached != '\u0000') return cached
        } else {
            cjkExtInitialCache[ch]?.let { return it }
        }
        val resolved = resolveCjkInitialUncached(ch)
        if (code in CJK_MAIN_START..CJK_MAIN_END) {
            cjkInitialCache[code - CJK_MAIN_START] = resolved
        } else {
            cjkExtInitialCache[ch] = resolved
        }
        return resolved
    }

    private fun resolveCjkInitialUncached(ch: Char): Char {
        commonInitialMap[ch]?.firstOrNull()?.let { return it }
        icuTransliterateFn?.invoke(ch.toString())?.trim()?.firstOrNull()?.let { latin ->
            if (latin in 'a'..'z' || latin in 'A'..'Z') {
                return latin.uppercaseChar()
            }
        }
        return cjkBoundaryBucket(ch.toString()).firstOrNull() ?: '#'
    }

    /**
     * Returns WeChat-style uppercase section header "A".."Z" or "#" for symbols/digits/empty strings.
     */
    fun initialBucket(name: String): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return "#"
        val first = trimmed[0]
        if (first in 'a'..'z' || first in 'A'..'Z') {
            return first.uppercaseChar().toString()
        }
        if (isCjk(first)) {
            return cachedCjkInitial(first).toString()
        }
        val normalized = Normalizer.normalize(first.toString(), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS_REGEX, "")
        if (normalized.isNotEmpty() && (normalized[0] in 'a'..'z' || normalized[0] in 'A'..'Z')) {
            return normalized[0].uppercaseChar().toString()
        }
        return "#"
    }

    /**
     * Produces a deterministic lexicographical sort key matching WeChat A..Z then # order.
     */
    fun sortKey(name: String): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return "[\uFFFF"
        val bucket = initialBucket(trimmed)
        val bucketPrefix = if (bucket == "#") "[" else bucket
        val sb = StringBuilder(trimmed.length * 4)
        sb.append(bucketPrefix).append('_')
        val latin = icuTransliterateFn?.invoke(trimmed)
        if (!latin.isNullOrBlank()) {
            val clean = Normalizer.normalize(latin, Normalizer.Form.NFD)
                .replace(COMBINING_MARKS_REGEX, "")
                .replace(WHITESPACE_REGEX, " ")
                .trim()
                .uppercase(Locale.ROOT)
            sb.append(clean).append('_').append(trimmed.uppercase(Locale.ROOT))
            return sb.toString()
        }
        for (ch in trimmed) {
            if (ch in 'a'..'z' || ch in 'A'..'Z') {
                sb.append(ch.uppercaseChar())
            } else if (isCjk(ch)) {
                val init = cachedCjkInitial(ch)
                sb.append(init).append(ch)
            } else if (ch != ' ' && ch != '·' && ch != '-' && ch != '_') {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Returns compact uppercase ASCII + CJK pinyin initials for fast fuzzy search matching
     * (e.g. "幕僚长" -> "MLZ", "代码沙盒" -> "DMSH").
     * Skips multi-KB message bodies above [maxChars] to avoid ANRs during global search.
     */
    fun initialsKey(text: String, maxChars: Int = MAX_PINYIN_INDEX_CHARS): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.length > maxChars) return ""
        val sb = StringBuilder(trimmed.length)
        for (ch in trimmed) {
            when {
                ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' -> sb.append(ch.uppercaseChar())
                isCjk(ch) -> {
                    val init = cachedCjkInitial(ch)
                    if (init in 'A'..'Z') {
                        sb.append(init)
                    }
                }
            }
        }
        return sb.toString()
    }

    private fun isCjk(ch: Char): Boolean {
        val code = ch.code
        return (code in 0x4E00..0x9FFF) || (code in 0x3400..0x4DBF)
    }

    private fun cjkBoundaryBucket(singleChar: String): String {
        var bucket = "#"
        synchronized(chinaCollator) {
            for ((letter, startChar) in gbBoundaries) {
                if (chinaCollator.compare(singleChar, startChar) >= 0) {
                    bucket = letter
                } else {
                    break
                }
            }
        }
        return bucket
    }
}
