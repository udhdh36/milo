package proto

import (
	"strings"
	"unicode"
)

const (
	maxNotificationSanitizeRunes = 16384
	maxNotificationInlineScan    = 2048
)

func capUTF8Runes(s string, limit int) string {
	if limit <= 0 || len(s) <= limit {
		return s
	}
	count := 0
	for idx := range s {
		if count == limit {
			return s[:idx]
		}
		count++
	}
	return s
}

// StripMarkdownForNotification converts Markdown-formatted text into clean,
// single-line plain text suitable for OS notification banners and in-app toasts.
// It strips headings, bold/italic/strikethrough delimiters, inline code fences,
// list/blockquote prefixes, horizontal rules, table pipes, and link URLs while
// preserving readable prose, code identifiers (foo_bar), math (2 * 3, 2**10),
// globs (*.go, **/*.tmp), and hashtags (#42).
func StripMarkdownForNotification(raw string) string {
	raw = capUTF8Runes(raw, maxNotificationSanitizeRunes)
	if strings.TrimSpace(raw) == "" {
		return ""
	}
	normalized := strings.ReplaceAll(raw, "\r\n", "\n")
	normalized = strings.ReplaceAll(normalized, "\r", "\n")
	lines := strings.Split(normalized, "\n")

	outParts := make([]string, 0, len(lines))
	for _, line := range lines {
		trimmed := strings.TrimSpace(line)
		if trimmed == "" {
			continue
		}
		// Skip fenced code block delimiter lines (```lang / ~~~lang).
		if strings.HasPrefix(trimmed, "```") || strings.HasPrefix(trimmed, "~~~") {
			continue
		}
		// Skip horizontal rules (---, ***, ___).
		if isHorizontalRuleLine(trimmed) {
			continue
		}
		// Skip Markdown table separator rows (| --- | :---: |).
		if isTableSeparatorLine(trimmed) {
			continue
		}

		// Strip repeated block prefixes (e.g. "> ### - [x] text").
		trimmed = stripBlockPrefixes(trimmed)
		if trimmed == "" {
			continue
		}

		// Flatten Markdown table data rows: "| A | B |" -> "A B".
		if isTableDataRow(trimmed) {
			trimmed = flattenTableDataRow(trimmed)
			if trimmed == "" {
				continue
			}
		}

		cleaned := stripInlineMarkdown(trimmed)
		cleaned = collapseSpaces(cleaned)
		if cleaned != "" {
			outParts = append(outParts, cleaned)
		}
	}

	return collapseSpaces(strings.Join(outParts, " "))
}

// FormatNotificationText strips Markdown and truncates the resulting single-line
// plain text to at most maxRunes runes (appending "…" when truncated).
// Sanitizing before truncating avoids wasting character budget on Markdown syntax
// or slicing formatting markers in half.
func FormatNotificationText(raw string, maxRunes int) string {
	if maxRunes > 0 {
		preBudget := maxRunes * 16
		if preBudget < 4096 {
			preBudget = 4096
		}
		if preBudget > maxNotificationSanitizeRunes {
			preBudget = maxNotificationSanitizeRunes
		}
		raw = capUTF8Runes(raw, preBudget)
	}
	cleaned := StripMarkdownForNotification(raw)
	if maxRunes <= 0 {
		return cleaned
	}
	r := []rune(cleaned)
	if len(r) > maxRunes {
		return strings.TrimSpace(string(r[:maxRunes])) + "…"
	}
	return cleaned
}

func isHorizontalRuleLine(s string) bool {
	if len(s) < 3 {
		return false
	}
	var marker rune
	count := 0
	for _, ch := range s {
		if ch == ' ' || ch == '\t' {
			continue
		}
		if ch != '-' && ch != '*' && ch != '_' {
			return false
		}
		if marker == 0 {
			marker = ch
		} else if ch != marker {
			return false
		}
		count++
	}
	return count >= 3
}

func isTableSeparatorLine(s string) bool {
	if !strings.ContainsRune(s, '-') || !strings.ContainsRune(s, '|') {
		return false
	}
	for _, ch := range s {
		if ch != '|' && ch != '-' && ch != ':' && ch != ' ' && ch != '\t' {
			return false
		}
	}
	return true
}

func isTableDataRow(s string) bool {
	return strings.ContainsRune(s, '|') && (strings.HasPrefix(s, "|") || strings.HasSuffix(s, "|"))
}

func flattenTableDataRow(s string) string {
	trimmed := strings.TrimSpace(s)
	trimmed = strings.TrimPrefix(trimmed, "|")
	if strings.HasSuffix(trimmed, "|") && !strings.HasSuffix(trimmed, `\|`) {
		trimmed = trimmed[:len(trimmed)-1]
	}
	var parts []string
	var cur strings.Builder
	inCode := false
	escaped := false
	for _, ch := range trimmed {
		if escaped {
			if ch == '|' {
				cur.WriteRune('|')
			} else {
				cur.WriteRune('\\')
				cur.WriteRune(ch)
			}
			escaped = false
			continue
		}
		if ch == '\\' && !inCode {
			escaped = true
			continue
		}
		if ch == '`' {
			inCode = !inCode
			cur.WriteRune(ch)
			continue
		}
		if ch == '|' && !inCode {
			if c := strings.TrimSpace(cur.String()); c != "" {
				parts = append(parts, c)
			}
			cur.Reset()
		} else {
			cur.WriteRune(ch)
		}
	}
	if escaped {
		cur.WriteRune('\\')
	}
	if c := strings.TrimSpace(cur.String()); c != "" {
		parts = append(parts, c)
	}
	return strings.Join(parts, " ")
}

func stripBlockPrefixes(s string) string {
	for {
		before := s
		// Blockquote marker ">"
		for strings.HasPrefix(s, ">") {
			s = strings.TrimSpace(strings.TrimPrefix(s, ">"))
		}
		// ATX Heading: #{1,6} followed by space/tab
		if strings.HasPrefix(s, "#") {
			hashes := 0
			for hashes < len(s) && hashes < 6 && s[hashes] == '#' {
				hashes++
			}
			if hashes > 0 && hashes < len(s) && (s[hashes] == ' ' || s[hashes] == '\t') {
				s = strings.TrimSpace(s[hashes:])
				s = stripTrailingHeadingHashes(s)
			}
		}
		// Unordered list markers: "- ", "* ", "+ "
		if len(s) >= 2 && (s[0] == '-' || s[0] == '*' || s[0] == '+') && (s[1] == ' ' || s[1] == '\t') {
			s = strings.TrimSpace(s[2:])
			// Optional GitHub task checkbox: [ ], [x], [X]
			if len(s) >= 4 && s[0] == '[' && (s[1] == ' ' || s[1] == 'x' || s[1] == 'X') && s[2] == ']' && (s[3] == ' ' || s[3] == '\t') {
				s = strings.TrimSpace(s[4:])
			}
		}
		if s == before {
			break
		}
	}
	return s
}

func stripTrailingHeadingHashes(s string) string {
	trimmed := strings.TrimRight(s, " \t")
	end := len(trimmed)
	for end > 0 && trimmed[end-1] == '#' {
		end--
	}
	if end < len(trimmed) && end > 0 && (trimmed[end-1] == ' ' || trimmed[end-1] == '\t') {
		return strings.TrimSpace(trimmed[:end])
	}
	return s
}

func stripInlineMarkdown(s string) string {
	runes := []rune(s)
	n := len(runes)
	var b strings.Builder
	b.Grow(len(s))

	i := 0
	for i < n {
		ch := runes[i]

		// 1. Backslash-escaped markdown punctuation (e.g. \_, \*, \#, \[)
		if ch == '\\' && i+1 < n && isEscapableMarkdownPunct(runes[i+1]) {
			b.WriteRune(runes[i+1])
			i += 2
			continue
		}

		// 2. Inline HTML line break: <br>, <br/>, <br />
		if ch == '<' {
			if nextIdx, ok := matchHTMLBreakTag(runes, i); ok {
				b.WriteRune(' ')
				i = nextIdx
				continue
			}
		}

		// 3. Inline code span (`code` or ``code``): unwrap backticks, preserve inner literally.
		if ch == '`' {
			tickLen := 1
			for i+tickLen < n && runes[i+tickLen] == '`' {
				tickLen++
			}
			if closeIdx := findClosingBackticks(runes, i+tickLen, tickLen); closeIdx >= 0 {
				inner := string(runes[i+tickLen : closeIdx])
				if len(inner) >= 2 && strings.HasPrefix(inner, " ") && strings.HasSuffix(inner, " ") && strings.TrimSpace(inner) != "" {
					inner = inner[1 : len(inner)-1]
				}
				b.WriteString(inner)
				i = closeIdx + tickLen
				continue
			}
			// Stray unclosed backticks (e.g. from legacy truncation): drop them.
			i += tickLen
			continue
		}

		// 4. Image ![alt](target) or Link [label](target)
		if (ch == '!' && i+1 < n && runes[i+1] == '[') || ch == '[' {
			isImg := ch == '!'
			labelStart := i + 1
			if isImg {
				labelStart = i + 2
			}
			if rb := findMatchingBracket(runes, labelStart); rb >= 0 && rb+1 < n && runes[rb+1] == '(' {
				label := string(runes[labelStart:rb])
				if rp := findBalancedCloseParen(runes, rb+1); rp >= 0 {
					target := string(runes[rb+2 : rp])
					if isImg || looksLikeLinkTarget(target) {
						b.WriteString(stripInlineMarkdown(label))
						i = rp + 1
						continue
					}
				} else {
					// Legacy truncated link/image: "[label](https://example.com/..."
					tail := string(runes[rb+2:])
					if looksLikeTruncatedLinkTail(tail) {
						b.WriteString(stripInlineMarkdown(label))
						b.WriteRune('…')
						i = n
						continue
					}
				}
			}
		}

		// 5. Inline ATX headings in already-flattened single-line strings (e.g. "汇总：   ### 📋")
		if ch == '#' && (i == 0 || unicode.IsSpace(runes[i-1])) {
			hashes := 1
			for i+hashes < n && hashes < 6 && runes[i+hashes] == '#' {
				hashes++
			}
			if ((hashes >= 2 && hashes <= 6) || (hashes == 1 && i == 0)) &&
				i+hashes < n && unicode.IsSpace(runes[i+hashes]) {
				i += hashes
				continue
			}
		}

		// 6. Strikethrough ~~text~~ (and stray unclosed ~~)
		if ch == '~' && i+1 < n && runes[i+1] == '~' {
			i += 2
			continue
		}

		// 7. Bold+Italic ***text***
		if ch == '*' && i+2 < n && runes[i+1] == '*' && runes[i+2] == '*' {
			if closeIdx := findClosingStarRun(runes, i+3, 3); closeIdx >= 0 {
				b.WriteString(stripInlineMarkdown(string(runes[i+3 : closeIdx])))
				i = closeIdx + 3
				continue
			}
			// Fall through to ** handling if unpaired.
		}

		// 8. Bold **text** (and stray unclosed **, while preserving globs **/*.go and exponents 2**10)
		if ch == '*' && i+1 < n && runes[i+1] == '*' {
			leftIsDigit := i > 0 && isASCIIDigit(runes[i-1])
			rightIsDigit := i+2 < n && isASCIIDigit(runes[i+2])
			leftIsSlash := i > 0 && (runes[i-1] == '/' || runes[i-1] == '\\')
			rightIsSlash := i+2 < n && (runes[i+2] == '/' || runes[i+2] == '\\')

			// Preserve 2**10 and src/**/dist globs verbatim.
			if (leftIsDigit && rightIsDigit) || (leftIsSlash && rightIsSlash) {
				b.WriteString("**")
				i += 2
				continue
			}
			if closeIdx := findClosingStarRun(runes, i+2, 2); closeIdx >= 0 {
				b.WriteString(stripInlineMarkdown(string(runes[i+2 : closeIdx])))
				i = closeIdx + 2
				continue
			}
			// Unpaired glob (**/*.go or src/**): preserve.
			if leftIsSlash || rightIsSlash {
				b.WriteString("**")
				i += 2
				continue
			}
			// Stray/unclosed bold marker (e.g. from legacy truncation): drop it.
			i += 2
			continue
		}

		// 9. Underscore bold ___text___ / __text__
		// Preserve single-word ASCII dunder identifiers like __init__, __main__, __FILE__
		// so code identifiers stay intact and double-sanitization (daemon + client) stays idempotent.
		if ch == '_' && i+1 < n && runes[i+1] == '_' {
			runLen := 2
			if i+2 < n && runes[i+2] == '_' {
				runLen = 3
			}
			leftOk := i == 0 || !isASCIIAlnum(runes[i-1])
			if leftOk {
				if closeIdx := findClosingUnderscoreRun(runes, i+runLen, runLen); closeIdx >= 0 {
					innerRunes := runes[i+runLen : closeIdx]
					if runLen != 2 || !isPureASCIIIdent(innerRunes) {
						b.WriteString(stripInlineMarkdown(string(innerRunes)))
						i = closeIdx + runLen
						continue
					}
				}
			}
		}

		// 10. Single-delimiter italic: *text* or _text_
		// Guard against file globs like *.go / *.ts (asterisk directly followed by '.' + alnum).
		if (ch == '*' && (i+1 >= n || runes[i+1] != '*') && !isStarDotGlob(runes, i)) ||
			(ch == '_' && (i+1 >= n || runes[i+1] != '_')) {
			leftOk := i == 0 || (!isASCIIAlnum(runes[i-1]) && (ch != '_' || runes[i-1] != '_'))
			if leftOk && i+1 < n && !unicode.IsSpace(runes[i+1]) && runes[i+1] != ch {
				if closeIdx := findClosingSingleEmphasis(runes, i+1, ch); closeIdx >= 0 {
					b.WriteString(stripInlineMarkdown(string(runes[i+1 : closeIdx])))
					i = closeIdx + 1
					continue
				}
			}
		}

		b.WriteRune(ch)
		i++
	}

	return b.String()
}

func isEscapableMarkdownPunct(r rune) bool {
	switch r {
	case '\\', '*', '_', '`', '~', '#', '[', ']', '(', ')', '>', '-', '!', '|':
		return true
	default:
		return false
	}
}

func isASCIIDigit(r rune) bool {
	return r >= '0' && r <= '9'
}

func isASCIIAlnum(r rune) bool {
	return (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') || (r >= '0' && r <= '9')
}

func isPureASCIIIdent(runes []rune) bool {
	if len(runes) == 0 {
		return false
	}
	for _, r := range runes {
		if !isASCIIAlnum(r) && r != '_' {
			return false
		}
	}
	return true
}

func isStarDotGlob(runes []rune, idx int) bool {
	return idx+2 < len(runes) && runes[idx] == '*' && runes[idx+1] == '.' && isASCIIAlnum(runes[idx+2])
}

func matchHTMLBreakTag(runes []rune, start int) (int, bool) {
	n := len(runes)
	if start+3 >= n || runes[start] != '<' {
		return 0, false
	}
	if (runes[start+1] != 'b' && runes[start+1] != 'B') || (runes[start+2] != 'r' && runes[start+2] != 'R') {
		return 0, false
	}
	j := start + 3
	for j < n && (runes[j] == ' ' || runes[j] == '\t') {
		j++
	}
	if j < n && runes[j] == '/' {
		j++
		for j < n && (runes[j] == ' ' || runes[j] == '\t') {
			j++
		}
	}
	if j < n && runes[j] == '>' {
		return j + 1, true
	}
	return 0, false
}

func findClosingBackticks(runes []rune, start int, tickLen int) int {
	n := len(runes)
	limit := n
	if start+maxNotificationInlineScan < limit {
		limit = start + maxNotificationInlineScan
	}
	for j := start; j < limit; {
		if runes[j] != '`' {
			j++
			continue
		}
		k := j
		for k < n && runes[k] == '`' {
			k++
		}
		if k-j == tickLen {
			return j
		}
		j = k
	}
	return -1
}

func findMatchingBracket(runes []rune, start int) int {
	n := len(runes)
	limit := n
	if start+maxNotificationInlineScan < limit {
		limit = start + maxNotificationInlineScan
	}
	depth := 1
	for j := start; j < limit; j++ {
		if runes[j] == '\\' && j+1 < n {
			j++
			continue
		}
		if runes[j] == '[' {
			depth++
		} else if runes[j] == ']' {
			depth--
			if depth == 0 {
				return j
			}
		}
	}
	return -1
}

func findBalancedCloseParen(runes []rune, openIdx int) int {
	n := len(runes)
	limit := n
	if openIdx+1+maxNotificationInlineScan < limit {
		limit = openIdx + 1 + maxNotificationInlineScan
	}
	depth := 1
	for j := openIdx + 1; j < limit; j++ {
		if runes[j] == '\\' && j+1 < n {
			j++
			continue
		}
		if runes[j] == '(' {
			depth++
		} else if runes[j] == ')' {
			depth--
			if depth == 0 {
				return j
			}
		}
	}
	return -1
}

func looksLikeLinkTarget(raw string) bool {
	s := strings.TrimSpace(raw)
	if s == "" {
		return false
	}
	if strings.HasPrefix(s, "<") {
		return true
	}
	first := s
	if idx := strings.IndexAny(s, " \t"); idx >= 0 {
		first = s[:idx]
	}
	lower := strings.ToLower(first)
	for _, pfx := range []string{"http://", "https://", "file://", "conversation://", "mailto:", "ftp://", "www.", "/", "./", "../", "#"} {
		if strings.HasPrefix(lower, pfx) {
			return true
		}
	}
	if strings.Contains(lower, "://") {
		return true
	}
	return strings.ContainsAny(first, "./")
}

func looksLikeTruncatedLinkTail(tail string) bool {
	s := strings.TrimSpace(tail)
	if !strings.HasSuffix(s, "…") && !strings.HasSuffix(s, "...") {
		return false
	}
	lower := strings.ToLower(s)
	for _, pfx := range []string{"http://", "https://", "file://", "conversation://", "mailto:", "/v1/", "<"} {
		if strings.HasPrefix(lower, pfx) {
			return true
		}
	}
	return false
}

func findClosingStarRun(runes []rune, start int, runLen int) int {
	n := len(runes)
	limit := n
	if start+maxNotificationInlineScan < limit {
		limit = start + maxNotificationInlineScan
	}
	for j := start; j+runLen <= limit; {
		if runes[j] == '\\' && j+1 < n {
			j += 2
			continue
		}
		// Skip inline code spans when searching for closing emphasis.
		if runes[j] == '`' {
			t := 1
			for j+t < n && runes[j+t] == '`' {
				t++
			}
			if closeTick := findClosingBackticks(runes, j+t, t); closeTick >= 0 {
				j = closeTick + t
				continue
			}
			j += t
			continue
		}
		if runes[j] == '*' {
			k := j
			for k < n && runes[k] == '*' {
				k++
			}
			if k-j >= runLen {
				// Avoid pairing against a subsequent glob opener like " **/*.ts" or "src/**/dist".
				leftIsSlash := j > 0 && (runes[j-1] == '/' || runes[j-1] == '\\')
				rightIsSlash := k < n && (runes[k] == '/' || runes[k] == '\\')
				if (leftIsSlash && rightIsSlash) || (j > start && unicode.IsSpace(runes[j-1]) && rightIsSlash) {
					j = k
					continue
				}
				// For "**outer *inner***", close the outer "**" at the last two stars so
				// the inner "*inner*" stays balanced for recursive stripping.
				if runLen == 2 && k-j == 3 && j > start && !unicode.IsSpace(runes[j-1]) {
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

func findClosingUnderscoreRun(runes []rune, start int, runLen int) int {
	n := len(runes)
	if start >= n || unicode.IsSpace(runes[start]) {
		return -1
	}
	limit := n
	if start+maxNotificationInlineScan < limit {
		limit = start + maxNotificationInlineScan
	}
	for j := start; j+runLen <= limit; {
		if runes[j] == '\\' && j+1 < n {
			j += 2
			continue
		}
		if runes[j] == '`' {
			t := 1
			for j+t < n && runes[j+t] == '`' {
				t++
			}
			if closeTick := findClosingBackticks(runes, j+t, t); closeTick >= 0 {
				j = closeTick + t
				continue
			}
			j += t
			continue
		}
		if runes[j] == '_' {
			k := j
			for k < n && runes[k] == '_' {
				k++
			}
			if k-j == runLen && j > start && !unicode.IsSpace(runes[j-1]) {
				rightOk := k == n || !isASCIIAlnum(runes[k])
				if rightOk {
					return j
				}
			}
			j = k
			continue
		}
		j++
	}
	return -1
}

func findClosingSingleEmphasis(runes []rune, start int, marker rune) int {
	n := len(runes)
	limit := n
	if start+maxNotificationInlineScan < limit {
		limit = start + maxNotificationInlineScan
	}
	for j := start; j < limit; {
		if runes[j] == '\\' && j+1 < n {
			j += 2
			continue
		}
		if runes[j] == '`' {
			t := 1
			for j+t < n && runes[j+t] == '`' {
				t++
			}
			if closeTick := findClosingBackticks(runes, j+t, t); closeTick >= 0 {
				j = closeTick + t
				continue
			}
			j += t
			continue
		}
		if runes[j] == marker {
			k := j
			for k < n && runes[k] == marker {
				k++
			}
			run := k - j
			if run == 1 {
				if marker == '*' && isStarDotGlob(runes, j) {
					j = k
					continue
				}
				if j > start && !unicode.IsSpace(runes[j-1]) {
					rightOk := k == n || (!isASCIIAlnum(runes[k]) && (marker != '_' || runes[k] != '_'))
					if rightOk {
						return j
					}
				}
			} else if run == 3 && marker == '*' && j > start && !unicode.IsSpace(runes[j-1]) {
				// Closes nested "*outer **inner***" at the third '*'.
				rightOk := k == n || !isASCIIAlnum(runes[k])
				if rightOk {
					return k - 1
				}
			}
			// Skip over ** / __ inside single-delimiter span (e.g. "*outer **inner** end*").
			j = k
			continue
		}
		j++
	}
	return -1
}

func collapseSpaces(s string) string {
	var b strings.Builder
	b.Grow(len(s))
	inSpace := false
	for _, r := range s {
		if unicode.IsSpace(r) {
			if b.Len() > 0 && !inSpace {
				b.WriteRune(' ')
				inSpace = true
			}
		} else {
			b.WriteRune(r)
			inSpace = false
		}
	}
	return strings.TrimRight(b.String(), " ")
}
