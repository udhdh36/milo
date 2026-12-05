use crate::i18n::t;
use crate::icons::{icon_widget, MiloIcon};
use crate::theme::MiloPalette;
use gtk4::glib;
use gtk4::pango;
use gtk4::prelude::*;
use gtk4::{
    Align, Box as GtkBox, Button, ContentFit, Label, Orientation, Picture, ScrolledWindow,
    TextView, WrapMode,
};
use std::path::Path;
use std::rc::Rc;

#[derive(Debug, Clone, PartialEq, Eq)]
enum MdBlock {
    Heading { level: u8, text: String },
    Paragraph(String),
    CodeBlock { lang: String, code: String },
    Blockquote(String),
    ListItem { marker: String, text: String, indent: usize, checked: Option<bool> },
    Table { headers: Vec<String>, rows: Vec<Vec<String>> },
    Media { alt: String, url: String },
    Rule,
}

fn is_horizontal_rule(trimmed: &str) -> bool {
    trimmed.len() >= 3
        && ((trimmed.chars().all(|c| c == '-' || c == ' ') && trimmed.matches('-').count() >= 3)
            || (trimmed.chars().all(|c| c == '*' || c == ' ') && trimmed.matches('*').count() >= 3)
            || (trimmed.chars().all(|c| c == '_' || c == ' ') && trimmed.matches('_').count() >= 3))
}

fn leading_indent_level(line: &str) -> usize {
    let spaces: usize = line
        .chars()
        .take_while(|c| *c == ' ' || *c == '\t')
        .map(|c| if c == '\t' { 2 } else { 1 })
        .sum();
    (spaces / 2).min(4)
}

fn parse_atx_heading(trimmed: &str) -> Option<(u8, String)> {
    let bytes = trimmed.as_bytes();
    let hashes = bytes.iter().take_while(|&&b| b == b'#').count();
    if (1..=6).contains(&hashes)
        && bytes
            .get(hashes)
            .is_some_and(|&b| b == b' ' || b == b'\t')
    {
        let text = trimmed[hashes..].trim().to_string();
        if !text.is_empty() {
            return Some((hashes as u8, text));
        }
    }
    None
}

fn parse_code_fence_open(trimmed: &str) -> Option<(char, usize, String)> {
    let first = trimmed.chars().next()?;
    if first != '`' && first != '~' {
        return None;
    }
    let count = trimmed.chars().take_while(|&c| c == first).count();
    if count < 3 {
        return None;
    }
    let rest = trimmed[count..].trim();
    // CommonMark: backtick fence info string cannot contain backticks (otherwise it's inline code).
    if first == '`' && rest.contains('`') {
        return None;
    }
    Some((first, count, rest.to_string()))
}

fn is_code_fence_close(trimmed: &str, fence_ch: char, min_len: usize) -> bool {
    let count = trimmed.chars().take_while(|&c| c == fence_ch).count();
    count >= min_len && trimmed[count..].trim().is_empty()
}

fn parse_blocks(input: &str) -> Vec<MdBlock> {
    let mut blocks = Vec::new();
    let lines: Vec<&str> = input.lines().collect();
    let mut i = 0;

    while i < lines.len() {
        let line = lines[i];
        let trimmed = line.trim();

        if trimmed.is_empty() {
            i += 1;
            continue;
        }

        // Fenced code block (supports ``` / ```` / ~~~ / ~~~~ with matching close length)
        if let Some((fence_ch, fence_len, lang)) = parse_code_fence_open(trimmed) {
            i += 1;
            let mut code_lines = Vec::new();
            while i < lines.len() && !is_code_fence_close(lines[i].trim(), fence_ch, fence_len) {
                code_lines.push(lines[i]);
                i += 1;
            }
            if i < lines.len() {
                i += 1; // skip closing fence
            }
            blocks.push(MdBlock::CodeBlock {
                lang,
                code: code_lines.join("\n"),
            });
            continue;
        }

        // Horizontal rule
        if is_horizontal_rule(trimmed) {
            blocks.push(MdBlock::Rule);
            i += 1;
            continue;
        }

        // Heading (strict ATX: 1..=6 `#` followed by space/tab; `#include`, `#!/bin/bash`, `#TODO` stay paragraphs!)
        if let Some((level, text)) = parse_atx_heading(trimmed) {
            blocks.push(MdBlock::Heading { level, text });
            i += 1;
            continue;
        }

        // Table detection
        if trimmed.contains('|')
            && i + 1 < lines.len()
            && is_table_separator(lines[i + 1].trim())
        {
            let headers = split_table_row(trimmed);
            i += 2;
            let mut rows = Vec::new();
            while i < lines.len() {
                let row_line = lines[i].trim();
                if row_line.is_empty() || !row_line.contains('|') {
                    break;
                }
                rows.push(split_table_row(row_line));
                i += 1;
            }
            blocks.push(MdBlock::Table { headers, rows });
            continue;
        }

        // Blockquote
        if trimmed.starts_with('>') {
            let mut q = Vec::new();
            while i < lines.len() && lines[i].trim().starts_with('>') {
                q.push(lines[i].trim().trim_start_matches('>').trim());
                i += 1;
            }
            blocks.push(MdBlock::Blockquote(q.join("\n")));
            continue;
        }

        // Unordered list item (including GitHub checklists `- [ ]` / `- [x]`)
        if trimmed.starts_with("- ") || trimmed.starts_with("* ") || trimmed.starts_with("• ") {
            let indent = leading_indent_level(line);
            let raw_text = trimmed[trimmed.chars().next().unwrap().len_utf8()..]
                .trim();
            if let Some(rest) = raw_text.strip_prefix("[x] ").or_else(|| raw_text.strip_prefix("[X] ")) {
                emit_list_item_or_media(&mut blocks, "☑".into(), rest.trim(), indent, Some(true));
            } else if let Some(rest) = raw_text.strip_prefix("[ ] ") {
                emit_list_item_or_media(&mut blocks, "☐".into(), rest.trim(), indent, Some(false));
            } else {
                emit_list_item_or_media(&mut blocks, "•".into(), raw_text, indent, None);
            }
            i += 1;
            continue;
        }

        // Ordered list item
        if let Some((num, rest)) = parse_ordered_item(trimmed) {
            let indent = leading_indent_level(line);
            emit_list_item_or_media(&mut blocks, format!("{num}."), rest, indent, None);
            i += 1;
            continue;
        }

        // Paragraph: collect contiguous normal lines
        let mut para = Vec::new();
        while i < lines.len() {
            let t = lines[i].trim();
            if !para.is_empty()
                && (t.is_empty()
                    || parse_code_fence_open(t).is_some()
                    || parse_atx_heading(t).is_some()
                    || t.starts_with('>')
                    || t.starts_with("- ")
                    || t.starts_with("* ")
                    || t.starts_with("• ")
                    || is_horizontal_rule(t)
                    || (t.contains('|')
                        && i + 1 < lines.len()
                        && is_table_separator(lines[i + 1].trim()))
                    || parse_ordered_item(t).is_some())
            {
                break;
            }
            para.push(lines[i]);
            i += 1;
        }
        let para_text = para.join("\n");
        emit_paragraph_and_media(&mut blocks, &para_text);
    }

    blocks
}

fn emit_list_item_or_media(
    blocks: &mut Vec<MdBlock>,
    marker: String,
    text: &str,
    indent: usize,
    checked: Option<bool>,
) {
    let media_items = extract_markdown_media_spans(text);
    if media_items.is_empty() {
        blocks.push(MdBlock::ListItem {
            marker,
            text: text.to_string(),
            indent,
            checked,
        });
        return;
    }
    let mut non_media = String::new();
    let mut cursor = 0usize;
    for (start, end, _, _) in &media_items {
        if *start > cursor {
            non_media.push_str(&text[cursor..*start]);
        }
        cursor = *end;
    }
    if cursor < text.len() {
        non_media.push_str(&text[cursor..]);
    }
    let cleaned = non_media.trim();
    if !cleaned.is_empty() {
        blocks.push(MdBlock::ListItem {
            marker,
            text: cleaned.to_string(),
            indent,
            checked,
        });
    }
    for (_, _, alt, url) in media_items {
        blocks.push(MdBlock::Media { alt, url });
    }
}

fn emit_paragraph_and_media(blocks: &mut Vec<MdBlock>, para_text: &str) {
    let media_items = extract_markdown_media_spans(para_text);
    if media_items.is_empty() {
        blocks.push(MdBlock::Paragraph(para_text.to_string()));
        return;
    }
    let mut cursor = 0usize;
    for (start, end, alt, url) in media_items {
        if start > cursor {
            let prefix = para_text[cursor..start].trim();
            if !prefix.is_empty() {
                blocks.push(MdBlock::Paragraph(prefix.to_string()));
            }
        }
        blocks.push(MdBlock::Media { alt, url });
        cursor = end;
    }
    if cursor < para_text.len() {
        let tail = para_text[cursor..].trim();
        if !tail.is_empty() {
            blocks.push(MdBlock::Paragraph(tail.to_string()));
        }
    }
}

/// Finds `![alt](target)` spans outside inline code using balanced-parentheses parsing.
/// Returns byte ranges `(start_byte, end_byte, alt, clean_url)`.
fn extract_markdown_media_spans(input: &str) -> Vec<(usize, usize, String, String)> {
    if !input.contains("![") || !input.contains("](") {
        return Vec::new();
    }
    let chars: Vec<(usize, char)> = input.char_indices().collect();
    let n = chars.len();
    let mut only_chars: Option<Vec<char>> = None;
    let mut out = Vec::new();
    let mut i = 0;
    while i < n {
        if chars[i].1 == '`' {
            if let Some(close) = (i + 1..n).find(|&j| chars[j].1 == '`') {
                i = close + 1;
                continue;
            }
        }
        if chars[i].1 == '!' && i + 1 < n && chars[i + 1].1 == '[' {
            if let Some(rb) = (i + 2..n).find(|&j| chars[j].1 == ']' || chars[j].1 == '\n') {
                if chars[rb].1 == ']' && rb + 1 < n && chars[rb + 1].1 == '(' {
                    let oc = only_chars
                        .get_or_insert_with(|| chars.iter().map(|&(_, c)| c).collect());
                    if let Some((raw_url, next_idx)) = extract_link_target(oc, rb + 1) {
                        let clean_url = raw_url.trim().to_string();
                        if !clean_url.is_empty() {
                            let start_byte = chars[i].0;
                            let end_byte = if next_idx < n {
                                chars[next_idx].0
                            } else {
                                input.len()
                            };
                            let alt: String = oc[i + 2..rb].iter().collect();
                            out.push((start_byte, end_byte, alt.trim().to_string(), clean_url));
                            i = next_idx;
                            continue;
                        }
                    }
                }
            }
        }
        i += 1;
    }
    out
}

fn is_table_separator(s: &str) -> bool {
    if !s.contains('-') || !s.contains('|') {
        return false;
    }
    s.chars()
        .all(|c| c == '|' || c == '-' || c == ':' || c == ' ')
}

fn split_table_row(s: &str) -> Vec<String> {
    s.trim()
        .trim_matches('|')
        .split('|')
        .map(|cell| cell.trim().to_string())
        .collect()
}

fn parse_ordered_item(s: &str) -> Option<(&str, &str)> {
    let dot = s.find(". ")?;
    if dot == 0 || dot > 4 {
        return None;
    }
    let num = &s[..dot];
    if num.chars().all(|c| c.is_ascii_digit()) {
        Some((num, s[dot + 2..].trim()))
    } else {
        None
    }
}

pub fn sanitize_xml_text(input: &str) -> String {
    input
        .chars()
        .filter(|&c| (c >= '\x20' || c == '\n' || c == '\r' || c == '\t') && c != '\x7f')
        .collect()
}

const SOURCE_FILE_EXTS: &[&str] = &[
    "rs", "kt", "kts", "java", "swift", "go", "py", "js", "ts", "tsx", "jsx", "c", "cc", "cpp",
    "h", "hpp", "m", "mm", "sh", "zsh", "bash", "sql", "json", "yaml", "yml", "toml", "xml", "md",
    "txt", "log", "csv", "env", "gradle", "properties", "lock", "css", "scss", "png", "jpg",
    "jpeg", "gif", "webp", "svg", "mp4", "mov", "pdf", "zip", "tar", "gz",
];

fn is_likely_schemeless_web_domain(raw: &str) -> bool {
    let s = raw.trim();
    let lower = s.to_ascii_lowercase();
    if lower.starts_with("www.") && s.len() > 5 && !s.contains(' ') {
        return true;
    }
    if s.contains(' ') || s.contains('\\') || s.contains('@') {
        return false;
    }
    let host = s
        .split('/')
        .next()
        .unwrap_or(s)
        .split('?')
        .next()
        .unwrap_or(s)
        .split('#')
        .next()
        .unwrap_or(s);
    let labels: Vec<&str> = host.split('.').collect();
    if labels.len() < 2 {
        return false;
    }
    let tld = labels.last().copied().unwrap_or("").to_ascii_lowercase();
    if tld.len() < 2 || tld.len() > 12 || !tld.chars().all(|c| c.is_ascii_lowercase()) {
        return false;
    }
    if SOURCE_FILE_EXTS.contains(&tld.as_str()) {
        return false;
    }
    labels.iter().all(|lbl| {
        !lbl.is_empty()
            && lbl
                .chars()
                .all(|c| c.is_ascii_alphanumeric() || c == '-')
    })
}

/// Normalizes a raw Markdown or user-entered URI into a safe routable URI string,
/// or `None` if empty or blocked (`javascript:`, `vbscript:`, `data:`).
pub fn normalize_link_url(raw: &str) -> Option<String> {
    let mut trimmed = raw.trim();
    if trimmed.starts_with('<') && trimmed.ends_with('>') && trimmed.len() >= 2 {
        trimmed = trimmed[1..trimmed.len() - 1].trim();
    }
    if trimmed.is_empty() {
        return None;
    }
    let lower = trimmed.to_ascii_lowercase();
    if lower.starts_with("javascript:")
        || lower.starts_with("vbscript:")
        || lower.starts_with("data:")
    {
        return None;
    }
    if let Some(pos) = lower.find("/v1/attachments/") {
        return Some(trimmed[pos..].to_string());
    }
    if let Some(colon) = trimmed.find(':') {
        let scheme = trimmed[..colon].to_ascii_lowercase();
        match scheme.as_str() {
            "https" | "http" => {
                if lower.starts_with("https://") || lower.starts_with("http://") {
                    return Some(format!("{}{}", scheme, &trimmed[colon..]));
                }
                return None;
            }
            "mailto" | "conversation" | "milo" | "file" => {
                return Some(format!("{}{}", scheme, &trimmed[colon..]));
            }
            _ => {}
        }
    }
    if trimmed.starts_with('/') || trimmed.starts_with("~/") {
        return Some(trimmed.to_string());
    }
    if is_likely_schemeless_web_domain(trimmed) {
        return Some(format!("https://{trimmed}"));
    }
    None
}

/// Parses `(target)` starting at `chars[open_paren] == '('`, supporting `<url>`, balanced
/// parentheses (e.g. Wikipedia URLs), and optional quoted titles (`"title"` / `'title'`).
fn extract_link_target(chars: &[char], open_paren: usize) -> Option<(String, usize)> {
    let n = chars.len();
    if open_paren >= n || chars[open_paren] != '(' {
        return None;
    }
    let mut i = open_paren + 1;
    while i < n && (chars[i] == ' ' || chars[i] == '\t') {
        i += 1;
    }
    if i >= n {
        return None;
    }
    if chars[i] == '<' {
        let close = (i + 1..n).find(|&j| chars[j] == '>' || chars[j] == '\n')?;
        if chars[close] != '>' {
            return None;
        }
        let raw_url: String = chars[i + 1..close].iter().collect();
        let mut j = close + 1;
        while j < n && chars[j] != ')' && chars[j] != '\n' {
            j += 1;
        }
        if j < n && chars[j] == ')' {
            return Some((raw_url.trim().to_string(), j + 1));
        }
        return None;
    }

    let mut depth = 0usize;
    let url_start = i;
    let mut url_end: Option<usize> = None;
    while i < n {
        let ch = chars[i];
        if ch == '\n' {
            return None;
        }
        if ch == '(' {
            depth += 1;
        } else if ch == ')' {
            if depth == 0 {
                let end = url_end.unwrap_or(i);
                let raw_url: String = chars[url_start..end].iter().collect();
                return Some((raw_url.trim().to_string(), i + 1));
            }
            depth -= 1;
        } else if (ch == ' ' || ch == '\t') && depth == 0 {
            if url_end.is_none() {
                url_end = Some(i);
            }
            let mut j = i + 1;
            while j < n && (chars[j] == ' ' || chars[j] == '\t') {
                j += 1;
            }
            if j < n && (chars[j] == '"' || chars[j] == '\'') {
                let q = chars[j];
                j += 1;
                while j < n && chars[j] != q && chars[j] != '\n' {
                    if chars[j] == '\\' && j + 1 < n {
                        j += 1;
                    }
                    j += 1;
                }
                if j >= n || chars[j] != q {
                    return None;
                }
                j += 1;
                while j < n && (chars[j] == ' ' || chars[j] == '\t') {
                    j += 1;
                }
                if j < n && chars[j] == ')' {
                    let end = url_end.unwrap_or(i);
                    let raw_url: String = chars[url_start..end].iter().collect();
                    return Some((raw_url.trim().to_string(), j + 1));
                }
                return None;
            } else if j < n && chars[j] == ')' {
                let end = url_end.unwrap_or(i);
                let raw_url: String = chars[url_start..end].iter().collect();
                return Some((raw_url.trim().to_string(), j + 1));
            } else {
                return None;
            }
        }
        i += 1;
    }
    None
}

pub(crate) fn starts_with_ignore_ascii_case(chars: &[char], idx: usize, pat: &str) -> bool {
    if pat.is_ascii() {
        let bytes = pat.as_bytes();
        if idx + bytes.len() > chars.len() {
            return false;
        }
        for (k, &b) in bytes.iter().enumerate() {
            let c = chars[idx + k];
            if !c.is_ascii() || !(c as u8).eq_ignore_ascii_case(&b) {
                return false;
            }
        }
        return true;
    }
    for (k, pc) in pat.chars().enumerate() {
        let Some(&c) = chars.get(idx + k) else {
            return false;
        };
        if !c.eq_ignore_ascii_case(&pc) {
            return false;
        }
    }
    true
}

fn is_trailing_url_punct(ch: char) -> bool {
    matches!(
        ch,
        '.' | ','
            | ';'
            | ':'
            | '!'
            | '?'
            | ')'
            | ']'
            | '}'
            | '\''
            | '"'
            | '，'
            | '。'
            | '；'
            | '：'
            | '！'
            | '？'
            | '）'
            | '》'
            | '】'
            | '」'
            | '』'
            | '、'
    )
}

fn scan_bare_url_end(chars: &[char], start: usize) -> usize {
    let n = chars.len();
    let mut i = start;
    let mut paren_depth = 0usize;
    while i < n {
        let ch = chars[i];
        if ch.is_whitespace() || matches!(ch, '<' | '>' | '"' | '\'' | '`') {
            break;
        }
        if matches!(
            ch,
            '，' | '。' | '；' | '：' | '！' | '？' | '）' | '》' | '】' | '」' | '』' | '、'
        ) {
            break;
        }
        if ch == '(' {
            paren_depth += 1;
        } else if ch == ')' {
            if paren_depth == 0 {
                break;
            }
            paren_depth -= 1;
        }
        i += 1;
    }
    let mut end = i;
    while end > start {
        let last = chars[end - 1];
        if last == ')' {
            let opens = chars[start..end].iter().filter(|&&c| c == '(').count();
            let closes = chars[start..end].iter().filter(|&&c| c == ')').count();
            if closes <= opens {
                break;
            }
            end -= 1;
            continue;
        }
        if is_trailing_url_punct(last) {
            end -= 1;
        } else {
            break;
        }
    }
    end
}

/// Converts bare `https://`, `http://`, `www.` URLs and `<https://...>` autolinks outside inline
/// code and existing Markdown links into `[display](normalized)` links.
pub fn autolink_bare_urls(input: &str) -> String {
    let lower = input.to_ascii_lowercase();
    if !lower.contains("://") && !lower.contains("www.") && !lower.contains("mailto:") {
        return input.to_string();
    }
    let chars: Vec<char> = input.chars().collect();
    let n = chars.len();
    let mut out = String::with_capacity(input.len() + 24);
    let mut i = 0;
    while i < n {
        let ch = chars[i];
        if ch == '`' {
            let mut tick_len = 1usize;
            while i + tick_len < n && chars[i + tick_len] == '`' {
                tick_len += 1;
            }
            if let Some(close) = find_closing_backticks(&chars, i + tick_len, tick_len) {
                for &c in &chars[i..close + tick_len] {
                    out.push(c);
                }
                i = close + tick_len;
                continue;
            }
        }
        if ch == '[' || (ch == '!' && i + 1 < n && chars[i + 1] == '[') {
            let b_start = if ch == '!' { i + 1 } else { i };
            if let Some(rb) = find_balanced_link_label_close(&chars, b_start) {
                if rb + 1 < n && chars[rb + 1] == '(' {
                    if let Some((_, next_i)) = extract_link_target(&chars, rb + 1) {
                        for &c in &chars[i..next_i] {
                            out.push(c);
                        }
                        i = next_i;
                        continue;
                    }
                }
            }
        }
        if ch == '<' {
            if let Some(close) = (i + 1..n).find(|&j| chars[j] == '>' || chars[j] == '\n') {
                if chars[close] == '>' {
                    let inside: String = chars[i + 1..close].iter().collect();
                    let in_lower = inside.to_ascii_lowercase();
                    if !inside.chars().any(|c| c.is_whitespace())
                        && (in_lower.starts_with("https://")
                            || in_lower.starts_with("http://")
                            || in_lower.starts_with("mailto:"))
                    {
                        if let Some(norm) = normalize_link_url(&inside) {
                            out.push('[');
                            out.push_str(&inside);
                            out.push_str("](");
                            out.push_str(&norm);
                            out.push(')');
                            i = close + 1;
                            continue;
                        }
                    }
                }
            }
        }
        let prev_ok = i == 0
            || !matches!(chars[i - 1], c if c.is_alphanumeric() || c == '_' || c == '/' || c == '@');
        if prev_ok {
            let is_http = starts_with_ignore_ascii_case(&chars, i, "https://")
                || starts_with_ignore_ascii_case(&chars, i, "http://");
            let is_www = !is_http && starts_with_ignore_ascii_case(&chars, i, "www.");
            if is_http || is_www {
                let end = scan_bare_url_end(&chars, i);
                let cand: String = chars[i..end].iter().collect();
                let min_len = if is_www { 6 } else { 10 };
                if cand.len() >= min_len {
                    if let Some(norm) = normalize_link_url(&cand) {
                        out.push('[');
                        out.push_str(&cand);
                        out.push_str("](");
                        out.push_str(&norm);
                        out.push(')');
                        i = end;
                        continue;
                    }
                }
            }
        }
        out.push(ch);
        i += 1;
    }
    out
}

/// Converts inline Markdown (`**bold**`, `*italic*`, `` `code` ``, `[text](url)`, `~~strike~~`,
/// plus bare URLs & `<https://...>`) into safe Pango markup.
pub fn inline_to_pango(input: &str, palette: &MiloPalette) -> String {
    inline_to_pango_for_surface(input, palette, false)
}

/// Same as `inline_to_pango`, with contrast-safe link and inline-code colors for user bubbles.
pub fn inline_to_pango_for_surface(
    input: &str,
    palette: &MiloPalette,
    is_user_bubble: bool,
) -> String {
    let cleaned = sanitize_xml_text(input);
    let autolinked = autolink_bare_urls(&cleaned);
    inline_to_pango_inner(&autolinked, palette, true, is_user_bubble, false)
}

fn inline_to_pango_blockquote(
    input: &str,
    palette: &MiloPalette,
    is_user_bubble: bool,
) -> String {
    let cleaned = sanitize_xml_text(input);
    let autolinked = autolink_bare_urls(&cleaned);
    inline_to_pango_inner(&autolinked, palette, true, is_user_bubble, true)
}

/// Finds balanced closing `]` for a Markdown link label starting at `chars[open_bracket] == '['`,
/// skipping inline code spans and escaped brackets so `[[1]](https://...)` works cleanly.
fn find_balanced_link_label_close(chars: &[char], open_bracket: usize) -> Option<usize> {
    let n = chars.len();
    let mut depth = 0usize;
    let mut j = open_bracket + 1;
    while j < n {
        let c = chars[j];
        if c == '\n' {
            return None;
        }
        if c == '\\' && j + 1 < n {
            j += 2;
            continue;
        }
        if c == '`' {
            let mut t = 1;
            while j + t < n && chars[j + t] == '`' {
                t += 1;
            }
            if let Some(close) = find_closing_backticks(chars, j + t, t) {
                j = close + t;
            } else {
                j += t;
            }
            continue;
        }
        if c == '[' {
            depth += 1;
        } else if c == ']' {
            if depth == 0 {
                return Some(j);
            }
            depth -= 1;
        }
        j += 1;
    }
    None
}

fn decode_percent_uri_path(raw: &str) -> String {
    let bytes = raw.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let Ok(hex) = std::str::from_utf8(&bytes[i + 1..i + 3]) {
                if let Ok(v) = u8::from_str_radix(hex, 16) {
                    out.push(v);
                    i += 3;
                    continue;
                }
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn inline_to_pango_inner(
    input: &str,
    palette: &MiloPalette,
    allow_links: bool,
    is_user_bubble: bool,
    in_blockquote: bool,
) -> String {
    let chars: Vec<char> = input.chars().collect();
    let n = chars.len();
    let mut out = String::with_capacity(input.len() + 32);
    let mut i = 0;

    let (code_bg, code_fg, link_fg) = if is_user_bubble {
        let light_text = palette.user_bubble_text.eq_ignore_ascii_case("#FFFFFF")
            || palette.user_bubble_text.eq_ignore_ascii_case("#ECECEC");
        if light_text {
            ("#303030", "#FFFFFF", palette.user_bubble_text.as_str())
        } else {
            ("#E6E6E6", "#0D0D0D", palette.user_bubble_text.as_str())
        }
    } else if palette.is_dark {
        let bg = if in_blockquote { "#3A3A3A" } else { "#2F2F2F" };
        (bg, "#ECECEC", palette.accent.as_str())
    } else {
        let bg = if in_blockquote { "#EAEAEA" } else { "#EAEAEA" };
        (bg, "#0D0D0D", palette.accent.as_str())
    };

    while i < n {
        // Backslash-escaped Markdown punctuation
        if chars[i] == '\\' && i + 1 < n && is_escapable_md_punct(chars[i + 1]) {
            match chars[i + 1] {
                '&' => out.push_str("&amp;"),
                '<' => out.push_str("&lt;"),
                '>' => out.push_str("&gt;"),
                c => out.push(c),
            }
            i += 2;
            continue;
        }

        // Inline code: `...` or ``...``
        if chars[i] == '`' {
            let mut tick_len = 1;
            while i + tick_len < n && chars[i + tick_len] == '`' {
                tick_len += 1;
            }
            if let Some(end) = find_closing_backticks(&chars, i + tick_len, tick_len) {
                let mut inner: String = chars[i + tick_len..end].iter().collect();
                if !inner.contains('\n') && !inner.is_empty() {
                    if inner.len() >= 2
                        && inner.starts_with(' ')
                        && inner.ends_with(' ')
                        && !inner.trim().is_empty()
                    {
                        inner = inner[1..inner.len() - 1].to_string();
                    }
                    out.push_str(&format!(
                        "<span font_family=\"monospace\" background=\"{code_bg}\" foreground=\"{code_fg}\"> {} </span>",
                        glib::markup_escape_text(&inner)
                    ));
                    i = end + tick_len;
                    continue;
                }
            }
        }

        // Bold + Italic: ***...***
        if i + 2 < n && chars[i] == '*' && chars[i + 1] == '*' && chars[i + 2] == '*' {
            let prev_alnum = i > 0 && chars[i - 1].is_ascii_alphanumeric();
            let next_ok = i + 3 < n && !chars[i + 3].is_whitespace() && chars[i + 3] != '*';
            if !prev_alnum && next_ok {
                if let Some(end) = find_closing_star_run(&chars, i + 3, 3) {
                    let inner: String = chars[i + 3..end].iter().collect();
                    if !inner.contains('\n') && !inner.is_empty() {
                        out.push_str("<b><i>");
                        out.push_str(&inline_to_pango_inner(
                            &inner,
                            palette,
                            allow_links,
                            is_user_bubble,
                            in_blockquote,
                        ));
                        out.push_str("</i></b>");
                        i = end + 3;
                        continue;
                    }
                }
            }
        }

        // Bold: **...** (protects math `2**10` and globs `**/*.tmp`, `src/**/dist`)
        if i + 1 < n && chars[i] == '*' && chars[i + 1] == '*' {
            let prev_is_alnum = i > 0 && chars[i - 1].is_ascii_alphanumeric();
            let prev_is_slash = i > 0 && (chars[i - 1] == '/' || chars[i - 1] == '\\');
            let next_is_slash = i + 2 < n && (chars[i + 2] == '/' || chars[i + 2] == '\\');
            let next_ok = i + 2 < n
                && !chars[i + 2].is_whitespace()
                && chars[i + 2] != '*'
                && !(prev_is_alnum && chars[i + 2].is_ascii_alphanumeric())
                && !(prev_is_slash && next_is_slash)
                && !((i == 0 || chars[i - 1].is_whitespace()) && next_is_slash);
            if next_ok {
                if let Some(end) = find_closing_star_run(&chars, i + 2, 2) {
                    let inner: String = chars[i + 2..end].iter().collect();
                    if !inner.contains('\n') && !inner.is_empty() {
                        out.push_str("<b>");
                        out.push_str(&inline_to_pango_inner(
                            &inner,
                            palette,
                            allow_links,
                            is_user_bubble,
                            in_blockquote,
                        ));
                        out.push_str("</b>");
                        i = end + 2;
                        continue;
                    }
                }
            }
        }

        // Bold: __...__ (protects Python dunders like `__init__` and `__main__`)
        if i + 1 < n && chars[i] == '_' && chars[i + 1] == '_' {
            let left_ok = i == 0 || (!chars[i - 1].is_ascii_alphanumeric() && chars[i - 1] != '_');
            if left_ok && i + 2 < n && !chars[i + 2].is_whitespace() && chars[i + 2] != '_' {
                if let Some(end) = find_closing_underscore_run(&chars, i + 2, 2) {
                    let inner: String = chars[i + 2..end].iter().collect();
                    let is_python_dunder = matches!(
                        inner.as_str(),
                        "init" | "main" | "name" | "file" | "str" | "repr" | "len" | "eq"
                        | "hash" | "call" | "dict" | "class" | "doc" | "all" | "enter" | "exit"
                        | "iter" | "next" | "getitem" | "setitem" | "getattr" | "setattr"
                        | "del" | "new" | "post_init" | "slots" | "version" | "future" | "path"
                        | "package" | "spec" | "annotations" | "bases" | "mro" | "bool" | "int"
                        | "float" | "bytes" | "format" | "contains" | "aenter" | "aexit" | "await"
                    );
                    if !inner.contains('\n') && !inner.is_empty() && !is_python_dunder {
                        out.push_str("<b>");
                        out.push_str(&inline_to_pango_inner(
                            &inner,
                            palette,
                            allow_links,
                            is_user_bubble,
                            in_blockquote,
                        ));
                        out.push_str("</b>");
                        i = end + 2;
                        continue;
                    } else if is_python_dunder {
                        // Emit full dunder literally so single `_` never partially italicizes it
                        for &c in &chars[i..end + 2] {
                            out.push(c);
                        }
                        i = end + 2;
                        continue;
                    }
                }
            }
        }

        // Strikethrough: ~~...~~
        if i + 1 < n && chars[i] == '~' && chars[i + 1] == '~' {
            if let Some(end) = (i + 2..n.saturating_sub(1))
                .find(|&j| chars[j] == '~' && chars[j + 1] == '~')
            {
                let inner: String = chars[i + 2..end].iter().collect();
                if !inner.contains('\n') && !inner.is_empty() {
                    out.push_str("<s>");
                    out.push_str(&inline_to_pango_inner(
                        &inner,
                        palette,
                        allow_links,
                        is_user_bubble,
                        in_blockquote,
                    ));
                    out.push_str("</s>");
                    i = end + 2;
                    continue;
                }
            }
        }

        // Italic: *...* (skip file globs like *.go and *.rs)
        if chars[i] == '*'
            && (i + 1 < n && chars[i + 1] != ' ' && chars[i + 1] != '*')
            && !is_star_dot_glob(&chars, i)
        {
            if let Some(end) = find_closing_single_emphasis(&chars, i + 1, '*') {
                if end > i + 1 {
                    let inner: String = chars[i + 1..end].iter().collect();
                    if !inner.contains('\n') && !inner.is_empty() {
                        out.push_str("<i>");
                        out.push_str(&inline_to_pango_inner(
                            &inner,
                            palette,
                            allow_links,
                            is_user_bubble,
                            in_blockquote,
                        ));
                        out.push_str("</i>");
                        i = end + 1;
                        continue;
                    }
                }
            }
        }

        // Italic: _..._ (word-bounded so `foo_bar_baz` and `__dunder__` are never italicized)
        if chars[i] == '_'
            && (i == 0 || (!chars[i - 1].is_ascii_alphanumeric() && chars[i - 1] != '_'))
            && (i + 1 < n && !chars[i + 1].is_whitespace() && chars[i + 1] != '_')
        {
            if let Some(end) = find_closing_single_emphasis(&chars, i + 1, '_') {
                if end > i + 1 {
                    let inner: String = chars[i + 1..end].iter().collect();
                    if !inner.contains('\n') && !inner.is_empty() {
                        out.push_str("<i>");
                        out.push_str(&inline_to_pango_inner(
                            &inner,
                            palette,
                            allow_links,
                            is_user_bubble,
                            in_blockquote,
                        ));
                        out.push_str("</i>");
                        i = end + 1;
                        continue;
                    }
                }
            }
        }

        // Link: [label](target) with nested brackets, balanced parens, optional title, and safe href validation
        if allow_links && chars[i] == '[' {
            if let Some(rb) = find_balanced_link_label_close(&chars, i) {
                if rb > i + 1 && rb + 1 < n && chars[rb + 1] == '(' {
                    if let Some((raw_href, next_i)) = extract_link_target(&chars, rb + 1) {
                        if let Some(norm_href) = normalize_link_url(&raw_href) {
                            let label: String = chars[i + 1..rb].iter().collect();
                            let safe_href = glib::markup_escape_text(&norm_href);
                            let label_low = label.trim().to_ascii_lowercase();
                            // If label itself is a raw URL (e.g. autolinked), escape directly so `*`/`_` in URLs aren't mangled.
                            let formatted_label = if label_low.starts_with("http://")
                                || label_low.starts_with("https://")
                                || label_low.starts_with("www.")
                                || label_low.starts_with("mailto:")
                            {
                                glib::markup_escape_text(&label).to_string()
                            } else {
                                inline_to_pango_inner(
                                    &label,
                                    palette,
                                    false,
                                    is_user_bubble,
                                    in_blockquote,
                                )
                            };
                            out.push_str(&format!(
                                "<a href=\"{safe_href}\"><span foreground=\"{link_fg}\" underline=\"single\">{formatted_label}</span></a>"
                            ));
                            i = next_i;
                            continue;
                        }
                    }
                }
            }
        }

        // Plain character
        match chars[i] {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            c => out.push(c),
        }
        i += 1;
    }

    out
}

/// Renders Markdown text into a rich native GTK4 vertical container with selectable paragraphs,
/// clickable links (including `conversation://`, `file://`, `/v1/attachments/`, bare URLs),
/// media cards, tables, and copyable code blocks.
pub fn render_markdown_box(
    text: &str,
    palette: &MiloPalette,
    on_link: Rc<dyn Fn(&str)>,
    on_copy: Rc<dyn Fn(&str)>,
) -> GtkBox {
    render_markdown_box_styled(text, palette, false, on_link, on_copy)
}

/// Renders Markdown with optional user-bubble contrast styling (ensuring links and inline code stay
/// readable on dark/colored user bubbles).
pub fn render_markdown_box_styled(
    text: &str,
    palette: &MiloPalette,
    is_user_bubble: bool,
    on_link: Rc<dyn Fn(&str)>,
    on_copy: Rc<dyn Fn(&str)>,
) -> GtkBox {
    let root = GtkBox::new(Orientation::Vertical, 10);
    root.set_hexpand(true);

    let blocks = parse_blocks(text);
    for block in blocks {
        match block {
            MdBlock::Heading { level, text } => {
                let lbl = make_rich_label_with_fallback(
                    &inline_to_pango_for_surface(&text, palette, is_user_bubble),
                    &text,
                    on_link.clone(),
                );
                lbl.add_css_class(match level {
                    1 => "milo-md-h1",
                    2 => "milo-md-h2",
                    _ => "milo-md-h3",
                });
                root.append(&lbl);
            }
            MdBlock::Paragraph(p) => {
                let lbl = make_rich_label_with_fallback(
                    &inline_to_pango_for_surface(&p, palette, is_user_bubble),
                    &p,
                    on_link.clone(),
                );
                lbl.add_css_class("milo-chat-body");
                root.append(&lbl);
            }
            MdBlock::Blockquote(q) => {
                let qbox = GtkBox::new(Orientation::Vertical, 2);
                qbox.add_css_class("milo-md-quote");
                let lbl = make_rich_label_with_fallback(
                    &inline_to_pango_blockquote(&q, palette, is_user_bubble),
                    &q,
                    on_link.clone(),
                );
                lbl.add_css_class("milo-chat-body");
                qbox.append(&lbl);
                root.append(&qbox);
            }
            MdBlock::ListItem {
                marker,
                text,
                indent,
                checked,
            } => {
                let row = GtkBox::new(Orientation::Horizontal, 8);
                row.set_margin_start(4 + (indent as i32) * 16);
                if let Some(is_checked) = checked {
                    let cb = gtk4::DrawingArea::new();
                    cb.set_content_width(15);
                    cb.set_content_height(15);
                    cb.set_valign(Align::Start);
                    cb.set_margin_top(4);
                    let accent = palette.accent.to_string();
                    let on_accent = palette.on_accent.to_string();
                    let border = palette.text_muted.to_string();
                    cb.set_draw_func(move |_w, cr, w, h| {
                        let side = (w.min(h) as f64).max(1.0);
                        let ox = (w as f64 - side) * 0.5;
                        let oy = (h as f64 - side) * 0.5;
                        crate::icons::rounded_rect_path(cr, ox + 0.75, oy + 0.75, side - 1.5, side - 1.5, 4.0);
                        if is_checked {
                            let (r, g, b, a) = crate::theme::parse_hex_rgba_f64(&accent);
                            cr.set_source_rgba(r, g, b, a);
                            let _ = cr.fill();
                            let (ir, ig, ib, ia) = crate::theme::parse_hex_rgba_f64(&on_accent);
                            cr.set_source_rgba(ir, ig, ib, ia);
                            cr.set_line_width(1.75);
                            cr.set_line_cap(gtk4::cairo::LineCap::Round);
                            cr.set_line_join(gtk4::cairo::LineJoin::Round);
                            cr.move_to(ox + side * 0.25, oy + side * 0.53);
                            cr.line_to(ox + side * 0.44, oy + side * 0.71);
                            cr.line_to(ox + side * 0.76, oy + side * 0.32);
                            let _ = cr.stroke();
                        } else {
                            let (r, g, b, a) = crate::theme::parse_hex_rgba_f64(&border);
                            cr.set_source_rgba(r, g, b, a.max(0.55));
                            cr.set_line_width(1.3);
                            let _ = cr.stroke();
                        }
                    });
                    row.append(&cb);
                } else {
                    let mk = Label::new(Some(&marker));
                    mk.add_css_class("milo-secondary");
                    mk.set_valign(Align::Start);
                    mk.set_margin_top(2);
                    row.append(&mk);
                }
                let body_markup = if checked == Some(true) {
                    format!(
                        "<s>{}</s>",
                        inline_to_pango_for_surface(&text, palette, is_user_bubble)
                    )
                } else {
                    inline_to_pango_for_surface(&text, palette, is_user_bubble)
                };
                let lbl = make_rich_label_with_fallback(&body_markup, &text, on_link.clone());
                lbl.add_css_class("milo-chat-body");
                lbl.set_hexpand(true);
                row.append(&lbl);
                root.append(&row);
            }
            MdBlock::Rule => {
                let sep = gtk4::Separator::new(Orientation::Horizontal);
                sep.set_margin_top(4);
                sep.set_margin_bottom(4);
                root.append(&sep);
            }
            MdBlock::Media { alt, url } => {
                let card_btn = Button::new();
                card_btn.add_css_class("milo-card-flat");
                card_btn.set_halign(Align::Start);
                let inner = GtkBox::new(Orientation::Vertical, 6);
                inner.set_margin_top(4);
                inner.set_margin_bottom(4);
                inner.set_margin_start(6);
                inner.set_margin_end(6);

                let local_raw = url
                    .strip_prefix("file://")
                    .unwrap_or(&url)
                    .split('?')
                    .next()
                    .unwrap_or(&url);
                let local_candidate = decode_percent_uri_path(local_raw);
                let ext = local_candidate
                    .rsplit('.')
                    .next()
                    .unwrap_or("")
                    .to_ascii_lowercase();
                let is_img = matches!(
                    ext.as_str(),
                    "png" | "jpg" | "jpeg" | "webp" | "gif" | "bmp"
                );
                let is_vid = matches!(
                    ext.as_str(),
                    "mp4" | "mov" | "m4v" | "webm" | "mkv" | "avi" | "3gp"
                );
                if is_img && local_candidate.starts_with('/') && Path::new(&local_candidate).is_file()
                {
                    let pic = Picture::new();
                    crate::ui::set_picture_cached_file(&pic, Path::new(&local_candidate));
                    pic.set_content_fit(ContentFit::Contain);
                    pic.set_can_shrink(true);
                    pic.set_size_request(260, 170);
                    let frame = gtk4::AspectFrame::new(0.5, 0.5, 16.0 / 10.0, false);
                    frame.set_size_request(260, 170);
                    frame.set_child(Some(&pic));
                    inner.append(&frame);
                } else {
                    let row = GtkBox::new(Orientation::Horizontal, 8);
                    let ic = if is_vid {
                        MiloIcon::Play
                    } else if is_img {
                        MiloIcon::Image
                    } else {
                        MiloIcon::File
                    };
                    row.append(&icon_widget(ic, 16, Some(&palette.accent), 1.85));
                    let title = if alt.is_empty() {
                        url.split('?')
                            .next()
                            .unwrap_or(&url)
                            .rsplit('/')
                            .next()
                            .unwrap_or_else(|| t("查看媒体", "View media"))
                            .to_string()
                    } else {
                        alt.clone()
                    };
                    let lbl = Label::new(Some(&title));
                    lbl.add_css_class("milo-title");
                    lbl.set_xalign(0.0);
                    lbl.set_ellipsize(pango::EllipsizeMode::Middle);
                    lbl.set_max_width_chars(32);
                    row.append(&lbl);
                    let hint = Label::new(Some(t("点击预览 / 下载", "Click to preview / download")));
                    hint.add_css_class("milo-muted");
                    row.append(&hint);
                    inner.append(&row);
                }
                if !alt.is_empty() && is_img && local_candidate.starts_with('/') && Path::new(&local_candidate).is_file() {
                    let cap = Label::new(Some(&alt));
                    cap.add_css_class("milo-muted");
                    cap.set_xalign(0.0);
                    inner.append(&cap);
                }
                card_btn.set_child(Some(&inner));
                let target_url = url.clone();
                let on_link_c = on_link.clone();
                card_btn.connect_clicked(move |_| {
                    on_link_c(&target_url);
                });
                root.append(&card_btn);
            }
            MdBlock::CodeBlock { lang, code } => {
                let card = GtkBox::new(Orientation::Vertical, 0);
                card.add_css_class("milo-code-block");
                card.set_margin_top(2);
                card.set_margin_bottom(2);

                let header = GtkBox::new(Orientation::Horizontal, 8);
                header.add_css_class("milo-code-header");
                let lang_lbl = Label::new(Some(if lang.is_empty() { "code" } else { &lang }));
                lang_lbl.add_css_class("milo-code-lang");
                lang_lbl.set_halign(Align::Start);
                lang_lbl.set_hexpand(true);
                header.append(&lang_lbl);

                let copy_btn = Button::new();
                copy_btn.add_css_class("milo-icon-btn");
                copy_btn.set_tooltip_text(Some(t("复制代码", "Copy code")));
                let btn_row = GtkBox::new(Orientation::Horizontal, 4);
                btn_row.append(&icon_widget(MiloIcon::Copy, 13, Some("#B4B4B4"), 1.8));
                let cl = Label::new(Some(t("复制", "Copy")));
                cl.add_css_class("milo-code-lang");
                btn_row.append(&cl);
                copy_btn.set_child(Some(&btn_row));
                let code_clone = code.clone();
                let on_copy_c = on_copy.clone();
                copy_btn.connect_clicked(move |_| {
                    on_copy_c(&code_clone);
                });
                header.append(&copy_btn);
                card.append(&header);

                let tv = TextView::new();
                tv.add_css_class("milo-code-text");
                tv.set_editable(false);
                tv.set_cursor_visible(false);
                tv.set_monospace(true);
                tv.set_wrap_mode(WrapMode::None);
                tv.set_left_margin(12);
                tv.set_right_margin(12);
                tv.set_top_margin(10);
                tv.set_bottom_margin(10);
                tv.set_pixels_above_lines(2);
                tv.set_pixels_below_lines(2);
                tv.buffer().set_text(&code);

                let sc = ScrolledWindow::new();
                sc.set_policy(gtk4::PolicyType::Automatic, gtk4::PolicyType::Never);
                sc.set_propagate_natural_height(true);
                sc.set_child(Some(&tv));
                card.append(&sc);
                root.append(&card);
            }
            MdBlock::Table { headers, rows } => {
                let table_card = GtkBox::new(Orientation::Vertical, 0);
                table_card.add_css_class("milo-table-card");
                table_card.set_overflow(gtk4::Overflow::Hidden);

                let col_count = headers
                    .len()
                    .max(rows.iter().map(|r| r.len()).max().unwrap_or(0));
                let compact_fit = col_count <= 3;

                let grid = gtk4::Grid::new();
                grid.set_row_spacing(0);
                grid.set_column_spacing(0);
                grid.set_hexpand(compact_fit);

                for ci in 0..col_count {
                    let h = headers.get(ci).map(|s| s.as_str()).unwrap_or("");
                    let cell_box = GtkBox::new(Orientation::Horizontal, 0);
                    cell_box.add_css_class("milo-table-header-cell");
                    cell_box.set_hexpand(compact_fit);
                    let lbl = make_rich_label_with_fallback(
                        &format!("<b>{}</b>", inline_to_pango(h, palette)),
                        h,
                        on_link.clone(),
                    );
                    lbl.add_css_class("milo-chat-body");
                    lbl.set_wrap(true);
                    lbl.set_max_width_chars(if compact_fit { 32 } else { 36 });
                    cell_box.append(&lbl);
                    grid.attach(&cell_box, ci as i32, 0, 1, 1);
                }
                for (ri, row) in rows.iter().enumerate() {
                    let cell_cls = if ri % 2 == 1 {
                        "milo-table-cell-alt"
                    } else {
                        "milo-table-cell"
                    };
                    for ci in 0..col_count {
                        let cell = row.get(ci).map(|s| s.as_str()).unwrap_or("");
                        let cell_box = GtkBox::new(Orientation::Horizontal, 0);
                        cell_box.add_css_class(cell_cls);
                        cell_box.set_hexpand(compact_fit);
                        let lbl = make_rich_label_with_fallback(
                            &inline_to_pango(cell, palette),
                            cell,
                            on_link.clone(),
                        );
                        lbl.add_css_class("milo-secondary");
                        lbl.add_css_class("milo-chat-body");
                        lbl.set_wrap(true);
                        lbl.set_max_width_chars(if compact_fit { 36 } else { 40 });
                        cell_box.append(&lbl);
                        grid.attach(&cell_box, ci as i32, (ri + 1) as i32, 1, 1);
                    }
                }
                if compact_fit {
                    table_card.append(&grid);
                } else {
                    let sc = ScrolledWindow::new();
                    sc.set_policy(gtk4::PolicyType::Automatic, gtk4::PolicyType::Never);
                    sc.set_propagate_natural_height(true);
                    sc.set_child(Some(&grid));
                    table_card.append(&sc);
                }
                root.append(&table_card);
            }
        }
    }

    root
}

pub fn make_rich_label(markup: &str, on_link: Rc<dyn Fn(&str)>) -> Label {
    make_rich_label_with_fallback(markup, markup, on_link)
}

/// Validates GTK Label markup (which extends Pango markup with `<a href="...">...</a>`).
/// Rewrites well-formed `<a href="...">` / `</a>` pairs into `<span>` / `</span>` so
/// `pango::parse_markup` can strictly verify XML balance and tag/attribute validity.
fn is_valid_gtk_label_markup(markup: &str) -> bool {
    if !markup.contains("<a ") {
        return pango::parse_markup(markup, '\0').is_ok();
    }
    let mut normalized = String::with_capacity(markup.len());
    let mut rest = markup;
    while let Some(idx) = rest.find("<a ") {
        normalized.push_str(&rest[..idx]);
        let after = &rest[idx..];
        let Some(gt) = after.find('>') else {
            return false;
        };
        let open_tag = &after[..=gt];
        if !open_tag.starts_with("<a href=\"") || !open_tag.ends_with("\">") {
            return false;
        }
        // Verify the href attribute value itself contains no unescaped `<`, `>`, or `"`
        let href_val = &open_tag[9..open_tag.len() - 2];
        if href_val.contains('<') || href_val.contains('>') || href_val.contains('"') {
            return false;
        }
        normalized.push_str("<span>");
        rest = &after[gt + 1..];
    }
    normalized.push_str(rest);
    let normalized = normalized.replace("</a>", "</span>");
    pango::parse_markup(&normalized, '\0').is_ok()
}

pub fn make_rich_label_with_fallback(
    markup: &str,
    plain_fallback: &str,
    on_link: Rc<dyn Fn(&str)>,
) -> Label {
    let lbl = Label::new(None);
    if !markup.contains("<a ") {
        // Parse Pango markup ONCE and apply (text, attrs) directly, avoiding a second parse inside `set_markup`.
        match pango::parse_markup(markup, '\0') {
            Ok((attrs, plain, _)) => {
                lbl.set_use_markup(false);
                lbl.set_text(&plain);
                lbl.set_attributes(Some(&attrs));
            }
            Err(_) => {
                lbl.set_use_markup(false);
                lbl.set_text(plain_fallback);
            }
        }
    } else if is_valid_gtk_label_markup(markup) {
        lbl.set_use_markup(true);
        lbl.set_markup(markup);
    } else {
        lbl.set_use_markup(false);
        lbl.set_text(plain_fallback);
    }
    lbl.set_wrap(true);
    lbl.set_wrap_mode(pango::WrapMode::WordChar);
    lbl.set_xalign(0.0);
    lbl.set_halign(Align::Fill);
    lbl.set_hexpand(true);
    lbl.set_selectable(true);
    lbl.set_focusable(false);
    let attrs = pango::AttrList::new();
    attrs.insert(pango::AttrFloat::new_line_height(1.48));
    lbl.set_attributes(Some(&attrs));
    lbl.connect_activate_link(move |_, uri| {
        on_link(uri);
        glib::Propagation::Stop
    });
    lbl
}

/// Zero-allocation UTF-8 char-boundary truncation prefix (used before stripping long sidebar previews).
pub fn truncate_preview_chars(raw: &str, max_chars: usize) -> &str {
    if max_chars == 0 {
        return "";
    }
    match raw.char_indices().nth(max_chars) {
        Some((byte_idx, _)) => &raw[..byte_idx],
        None => raw,
    }
}

/// Truncates `raw` to `max_chars` characters BEFORE running Markdown stripping so huge replies
/// never waste CPU formatting text that will be ellipsized in a 1-line sidebar preview.
pub fn strip_markdown_preview(raw: &str, max_chars: usize) -> String {
    strip_markdown_for_notification(truncate_preview_chars(raw, max_chars))
}

/// Strips Markdown syntax into clean, single-line plain text suitable for
/// notifications and toast banners while preserving code identifiers (`foo_bar`,
/// `__init__`), math (`2 * 3`, `2**10`), globs (`*.go`, `**/*.tmp`), and hashtags (`#42`).
///
/// Mirrors `daemon/internal/proto/notify_text.go` so notifications stay clean
/// even when connected to an older daemon or receiving legacy truncated strings.
pub fn strip_markdown_for_notification(raw: &str) -> String {
    if raw.trim().is_empty() {
        return String::new();
    }
    let normalized = raw.replace("\r\n", "\n").replace('\r', "\n");
    let mut out_parts: Vec<String> = Vec::new();

    for line in normalized.split('\n') {
        let mut trimmed = line.trim().to_string();
        if trimmed.is_empty() {
            continue;
        }
        if trimmed.starts_with("```") || trimmed.starts_with("~~~") {
            continue;
        }
        if is_notify_horizontal_rule(&trimmed) {
            continue;
        }
        if is_notify_table_separator(&trimmed) {
            continue;
        }

        trimmed = strip_notify_block_prefixes(&trimmed);
        if trimmed.is_empty() {
            continue;
        }

        if is_notify_table_data_row(&trimmed) {
            trimmed = flatten_notify_table_data_row(&trimmed);
            if trimmed.is_empty() {
                continue;
            }
        }

        let cleaned = collapse_notify_spaces(&strip_notify_inline_markdown(&trimmed));
        if !cleaned.is_empty() {
            out_parts.push(cleaned);
        }
    }

    collapse_notify_spaces(&out_parts.join(" "))
}

pub fn format_notification_toast(title: &str, body: &str, sep: &str) -> String {
    let clean_title = strip_markdown_for_notification(title);
    let clean_body = strip_markdown_for_notification(body);
    if clean_title.is_empty() {
        clean_body
    } else if clean_body.is_empty() {
        clean_title
    } else {
        format!("{clean_title}{sep}{clean_body}")
    }
}

fn is_notify_horizontal_rule(s: &str) -> bool {
    if s.len() < 3 {
        return false;
    }
    let mut marker: Option<char> = None;
    let mut count = 0usize;
    for ch in s.chars() {
        if ch == ' ' || ch == '\t' {
            continue;
        }
        if ch != '-' && ch != '*' && ch != '_' {
            return false;
        }
        match marker {
            None => marker = Some(ch),
            Some(m) if m != ch => return false,
            _ => {}
        }
        count += 1;
    }
    count >= 3
}

fn is_notify_table_separator(s: &str) -> bool {
    s.contains('-')
        && s.contains('|')
        && s.chars()
            .all(|c| c == '|' || c == '-' || c == ':' || c == ' ' || c == '\t')
}

fn is_notify_table_data_row(s: &str) -> bool {
    s.contains('|') && (s.starts_with('|') || s.ends_with('|'))
}

fn flatten_notify_table_data_row(s: &str) -> String {
    s.trim_matches('|')
        .split('|')
        .map(|cell| cell.trim())
        .filter(|cell| !cell.is_empty())
        .collect::<Vec<_>>()
        .join(" ")
}

fn strip_notify_block_prefixes(input: &str) -> String {
    let mut s = input.to_string();
    loop {
        let before = s.clone();
        while let Some(rest) = s.strip_prefix('>') {
            s = rest.trim().to_string();
        }
        if s.starts_with('#') {
            let hashes = s.bytes().take(6).take_while(|&b| b == b'#').count();
            let bytes = s.as_bytes();
            if hashes > 0
                && hashes < bytes.len()
                && (bytes[hashes] == b' ' || bytes[hashes] == b'\t')
            {
                s = strip_notify_trailing_heading_hashes(s[hashes..].trim());
            }
        }
        let bytes = s.as_bytes();
        if bytes.len() >= 2
            && (bytes[0] == b'-' || bytes[0] == b'*' || bytes[0] == b'+')
            && (bytes[1] == b' ' || bytes[1] == b'\t')
        {
            s = s[2..].trim().to_string();
            let sb = s.as_bytes();
            if sb.len() >= 4
                && sb[0] == b'['
                && (sb[1] == b' ' || sb[1] == b'x' || sb[1] == b'X')
                && sb[2] == b']'
                && (sb[3] == b' ' || sb[3] == b'\t')
            {
                s = s[4..].trim().to_string();
            }
        }
        if s == before {
            break;
        }
    }
    s
}

fn strip_notify_trailing_heading_hashes(s: &str) -> String {
    let trimmed = s.trim_end_matches(|c| c == ' ' || c == '\t');
    let bytes = trimmed.as_bytes();
    let mut end = bytes.len();
    while end > 0 && bytes[end - 1] == b'#' {
        end -= 1;
    }
    if end < bytes.len() && end > 0 && (bytes[end - 1] == b' ' || bytes[end - 1] == b'\t') {
        trimmed[..end].trim().to_string()
    } else {
        s.to_string()
    }
}

fn strip_notify_inline_markdown(s: &str) -> String {
    let chars: Vec<char> = s.chars().collect();
    let n = chars.len();
    let mut out = String::with_capacity(s.len());
    let mut i = 0usize;

    while i < n {
        let ch = chars[i];

        // 1. Backslash-escaped markdown punctuation
        if ch == '\\' && i + 1 < n && is_escapable_md_punct(chars[i + 1]) {
            out.push(chars[i + 1]);
            i += 2;
            continue;
        }

        // 2. Inline HTML <br>, <br/>, <br />
        if ch == '<' {
            if let Some(next_idx) = match_html_break_tag(&chars, i) {
                out.push(' ');
                i = next_idx;
                continue;
            }
        }

        // 3. Inline code span (`code` or ``code``)
        if ch == '`' {
            let mut tick_len = 1;
            while i + tick_len < n && chars[i + tick_len] == '`' {
                tick_len += 1;
            }
            if let Some(close_idx) = find_closing_backticks(&chars, i + tick_len, tick_len) {
                let mut inner: String = chars[i + tick_len..close_idx].iter().collect();
                if inner.len() >= 2
                    && inner.starts_with(' ')
                    && inner.ends_with(' ')
                    && !inner.trim().is_empty()
                {
                    inner = inner[1..inner.len() - 1].to_string();
                }
                out.push_str(&inner);
                i = close_idx + tick_len;
                continue;
            }
            i += tick_len;
            continue;
        }

        // 4. Image ![alt](target) or Link [label](target)
        if (ch == '!' && i + 1 < n && chars[i + 1] == '[') || ch == '[' {
            let is_img = ch == '!';
            let label_start = if is_img { i + 2 } else { i + 1 };
            if let Some(rb) = find_matching_bracket(&chars, label_start) {
                if rb + 1 < n && chars[rb + 1] == '(' {
                    let label: String = chars[label_start..rb].iter().collect();
                    if let Some(rp) = find_balanced_close_paren(&chars, rb + 1) {
                        let target: String = chars[rb + 2..rp].iter().collect();
                        if is_img || looks_like_notify_link_target(&target) {
                            out.push_str(&strip_notify_inline_markdown(&label));
                            i = rp + 1;
                            continue;
                        }
                    } else {
                        let tail: String = chars[rb + 2..].iter().collect();
                        if looks_like_truncated_link_tail(&tail) {
                            out.push_str(&strip_notify_inline_markdown(&label));
                            out.push('…');
                            i = n;
                            continue;
                        }
                    }
                }
            }
        }

        // 5. Inline ATX headings in legacy already-flattened single-line strings
        if ch == '#' && (i == 0 || chars[i - 1].is_whitespace()) {
            let mut hashes = 1;
            while i + hashes < n && hashes < 6 && chars[i + hashes] == '#' {
                hashes += 1;
            }
            if ((2..=6).contains(&hashes) || (hashes == 1 && i == 0))
                && i + hashes < n
                && chars[i + hashes].is_whitespace()
            {
                i += hashes;
                continue;
            }
        }

        // 6. Strikethrough ~~text~~ (and stray unclosed ~~)
        if ch == '~' && i + 1 < n && chars[i + 1] == '~' {
            i += 2;
            continue;
        }

        // 7. Bold+Italic ***text***
        if ch == '*' && i + 2 < n && chars[i + 1] == '*' && chars[i + 2] == '*' {
            if let Some(close_idx) = find_closing_star_run(&chars, i + 3, 3) {
                let inner: String = chars[i + 3..close_idx].iter().collect();
                out.push_str(&strip_notify_inline_markdown(&inner));
                i = close_idx + 3;
                continue;
            }
        }

        // 8. Bold **text** (and stray unclosed **, preserving globs **/*.go and exponents 2**10)
        if ch == '*' && i + 1 < n && chars[i + 1] == '*' {
            let left_is_digit = i > 0 && chars[i - 1].is_ascii_digit();
            let right_is_digit = i + 2 < n && chars[i + 2].is_ascii_digit();
            let left_is_slash = i > 0 && (chars[i - 1] == '/' || chars[i - 1] == '\\');
            let right_is_slash = i + 2 < n && (chars[i + 2] == '/' || chars[i + 2] == '\\');

            if (left_is_digit && right_is_digit) || (left_is_slash && right_is_slash) {
                out.push_str("**");
                i += 2;
                continue;
            }
            if let Some(close_idx) = find_closing_star_run(&chars, i + 2, 2) {
                let inner: String = chars[i + 2..close_idx].iter().collect();
                out.push_str(&strip_notify_inline_markdown(&inner));
                i = close_idx + 2;
                continue;
            }
            if left_is_slash || right_is_slash {
                out.push_str("**");
                i += 2;
                continue;
            }
            i += 2;
            continue;
        }

        // 9. Underscore bold ___text___ / __text__ (preserving __init__ dunders)
        if ch == '_' && i + 1 < n && chars[i + 1] == '_' {
            let run_len = if i + 2 < n && chars[i + 2] == '_' { 3 } else { 2 };
            let left_ok = i == 0 || !chars[i - 1].is_ascii_alphanumeric();
            if left_ok {
                if let Some(close_idx) = find_closing_underscore_run(&chars, i + run_len, run_len) {
                    let inner_slice = &chars[i + run_len..close_idx];
                    if run_len != 2 || !is_pure_ascii_ident(inner_slice) {
                        let inner: String = inner_slice.iter().collect();
                        out.push_str(&strip_notify_inline_markdown(&inner));
                        i = close_idx + run_len;
                        continue;
                    }
                }
            }
        }

        // 10. Single-delimiter italic: *text* or _text_ (preserving *.go globs & snake_case)
        if (ch == '*' && (i + 1 >= n || chars[i + 1] != '*') && !is_star_dot_glob(&chars, i))
            || (ch == '_' && (i + 1 >= n || chars[i + 1] != '_'))
        {
            let left_ok = i == 0
                || (!chars[i - 1].is_ascii_alphanumeric() && (ch != '_' || chars[i - 1] != '_'));
            if left_ok && i + 1 < n && !chars[i + 1].is_whitespace() && chars[i + 1] != ch {
                if let Some(close_idx) = find_closing_single_emphasis(&chars, i + 1, ch) {
                    let inner: String = chars[i + 1..close_idx].iter().collect();
                    out.push_str(&strip_notify_inline_markdown(&inner));
                    i = close_idx + 1;
                    continue;
                }
            }
        }

        out.push(ch);
        i += 1;
    }

    out
}

fn is_escapable_md_punct(c: char) -> bool {
    matches!(
        c,
        '\\' | '*' | '_' | '`' | '~' | '#' | '[' | ']' | '(' | ')' | '>' | '-' | '!' | '|'
    )
}

fn is_pure_ascii_ident(chars: &[char]) -> bool {
    !chars.is_empty()
        && chars
            .iter()
            .all(|&c| c.is_ascii_alphanumeric() || c == '_')
}

fn is_star_dot_glob(chars: &[char], idx: usize) -> bool {
    idx + 2 < chars.len()
        && chars[idx] == '*'
        && chars[idx + 1] == '.'
        && chars[idx + 2].is_ascii_alphanumeric()
}

fn match_html_break_tag(chars: &[char], start: usize) -> Option<usize> {
    let n = chars.len();
    if start + 3 >= n || chars[start] != '<' {
        return None;
    }
    if !matches!(chars[start + 1], 'b' | 'B') || !matches!(chars[start + 2], 'r' | 'R') {
        return None;
    }
    let mut j = start + 3;
    while j < n && (chars[j] == ' ' || chars[j] == '\t') {
        j += 1;
    }
    if j < n && chars[j] == '/' {
        j += 1;
        while j < n && (chars[j] == ' ' || chars[j] == '\t') {
            j += 1;
        }
    }
    if j < n && chars[j] == '>' {
        Some(j + 1)
    } else {
        None
    }
}

fn find_closing_backticks(chars: &[char], start: usize, tick_len: usize) -> Option<usize> {
    let n = chars.len();
    let mut j = start;
    while j < n {
        if chars[j] != '`' {
            j += 1;
            continue;
        }
        let mut k = j;
        while k < n && chars[k] == '`' {
            k += 1;
        }
        if k - j == tick_len {
            return Some(j);
        }
        j = k;
    }
    None
}

fn find_matching_bracket(chars: &[char], start: usize) -> Option<usize> {
    let n = chars.len();
    let mut depth = 1usize;
    let mut j = start;
    while j < n {
        if chars[j] == '\\' && j + 1 < n {
            j += 2;
            continue;
        }
        if chars[j] == '[' {
            depth += 1;
        } else if chars[j] == ']' {
            depth -= 1;
            if depth == 0 {
                return Some(j);
            }
        }
        j += 1;
    }
    None
}

fn find_balanced_close_paren(chars: &[char], open_idx: usize) -> Option<usize> {
    let n = chars.len();
    let mut depth = 1usize;
    let mut j = open_idx + 1;
    while j < n {
        if chars[j] == '\\' && j + 1 < n {
            j += 2;
            continue;
        }
        if chars[j] == '(' {
            depth += 1;
        } else if chars[j] == ')' {
            depth -= 1;
            if depth == 0 {
                return Some(j);
            }
        }
        j += 1;
    }
    None
}

fn looks_like_notify_link_target(raw: &str) -> bool {
    let s = raw.trim();
    if s.is_empty() {
        return false;
    }
    if s.starts_with('<') {
        return true;
    }
    let first = s.split([' ', '\t']).next().unwrap_or("");
    let lower = first.to_ascii_lowercase();
    const PREFIXES: &[&str] = &[
        "http://",
        "https://",
        "file://",
        "conversation://",
        "mailto:",
        "ftp://",
        "www.",
        "/",
        "./",
        "../",
        "#",
    ];
    if PREFIXES.iter().any(|p| lower.starts_with(p)) {
        return true;
    }
    if lower.contains("://") {
        return true;
    }
    first.contains('.') || first.contains('/')
}

fn looks_like_truncated_link_tail(tail: &str) -> bool {
    let s = tail.trim();
    if !s.ends_with('…') && !s.ends_with("...") {
        return false;
    }
    let lower = s.to_ascii_lowercase();
    const PREFIXES: &[&str] = &[
        "http://",
        "https://",
        "file://",
        "conversation://",
        "mailto:",
        "/v1/",
        "<",
    ];
    PREFIXES.iter().any(|p| lower.starts_with(p))
}

fn find_closing_star_run(chars: &[char], start: usize, run_len: usize) -> Option<usize> {
    let n = chars.len();
    let mut j = start;
    while j + run_len <= n {
        if chars[j] == '\\' && j + 1 < n {
            j += 2;
            continue;
        }
        if chars[j] == '`' {
            let mut t = 1;
            while j + t < n && chars[j + t] == '`' {
                t += 1;
            }
            if let Some(close_tick) = find_closing_backticks(chars, j + t, t) {
                j = close_tick + t;
            } else {
                j += t;
            }
            continue;
        }
        if chars[j] == '*' {
            let mut k = j;
            while k < n && chars[k] == '*' {
                k += 1;
            }
            if k - j >= run_len {
                let left_is_slash = j > 0 && (chars[j - 1] == '/' || chars[j - 1] == '\\');
                let right_is_slash = k < n && (chars[k] == '/' || chars[k] == '\\');
                if (left_is_slash && right_is_slash)
                    || (j > start && chars[j - 1].is_whitespace() && right_is_slash)
                {
                    j = k;
                    continue;
                }
                if run_len == 2 && k - j == 3 && j > start && !chars[j - 1].is_whitespace() {
                    return Some(k - run_len);
                }
                return Some(j);
            }
            j = k;
            continue;
        }
        j += 1;
    }
    None
}

fn find_closing_underscore_run(chars: &[char], start: usize, run_len: usize) -> Option<usize> {
    let n = chars.len();
    if start >= n || chars[start].is_whitespace() {
        return None;
    }
    let mut j = start;
    while j + run_len <= n {
        if chars[j] == '\\' && j + 1 < n {
            j += 2;
            continue;
        }
        if chars[j] == '`' {
            let mut t = 1;
            while j + t < n && chars[j + t] == '`' {
                t += 1;
            }
            if let Some(close_tick) = find_closing_backticks(chars, j + t, t) {
                j = close_tick + t;
            } else {
                j += t;
            }
            continue;
        }
        if chars[j] == '_' {
            let mut k = j;
            while k < n && chars[k] == '_' {
                k += 1;
            }
            if k - j == run_len && j > start && !chars[j - 1].is_whitespace() {
                let right_ok = k == n || !chars[k].is_ascii_alphanumeric();
                if right_ok {
                    return Some(j);
                }
            }
            j = k;
            continue;
        }
        j += 1;
    }
    None
}

fn find_closing_single_emphasis(chars: &[char], start: usize, marker: char) -> Option<usize> {
    let n = chars.len();
    let mut j = start;
    while j < n {
        if chars[j] == '\\' && j + 1 < n {
            j += 2;
            continue;
        }
        if chars[j] == '`' {
            let mut t = 1;
            while j + t < n && chars[j + t] == '`' {
                t += 1;
            }
            if let Some(close_tick) = find_closing_backticks(chars, j + t, t) {
                j = close_tick + t;
            } else {
                j += t;
            }
            continue;
        }
        if chars[j] == marker {
            let mut k = j;
            while k < n && chars[k] == marker {
                k += 1;
            }
            let run = k - j;
            if run == 1 {
                if marker == '*' && is_star_dot_glob(chars, j) {
                    j = k;
                    continue;
                }
                if j > start && !chars[j - 1].is_whitespace() {
                    let right_ok = k == n
                        || (!chars[k].is_ascii_alphanumeric()
                            && (marker != '_' || chars[k] != '_'));
                    if right_ok {
                        return Some(j);
                    }
                }
            } else if run == 3 && marker == '*' && j > start && !chars[j - 1].is_whitespace() {
                let right_ok = k == n || !chars[k].is_ascii_alphanumeric();
                if right_ok {
                    return Some(k - 1);
                }
            }
            j = k;
            continue;
        }
        j += 1;
    }
    None
}

fn collapse_notify_spaces(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut in_space = false;
    for ch in s.chars() {
        if ch.is_whitespace() {
            if !out.is_empty() && !in_space {
                out.push(' ');
                in_space = true;
            }
        } else {
            out.push(ch);
            in_space = false;
        }
    }
    while out.ends_with(' ') {
        out.pop();
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::models::ThemeColorPreset;

    #[test]
    fn test_markdown_blocks_and_inline_pango() {
        let pal = MiloPalette::resolve(true, ThemeColorPreset::OBSIDIAN, "#2563EB");
        let md = "# Title\nHello **world** with `code` and [link](https://example.com)\n\n```rust\nfn main() {}\n```\n\n- item 1\n- item 2";
        let blocks = parse_blocks(md);
        assert_eq!(blocks.len(), 5);
        let pango = inline_to_pango("Hello **world** `x < y`", &pal);
        assert!(pango.contains("<b>world</b>"));
        assert!(pango.contains("x &lt; y"));
    }

    #[test]
    fn test_normalize_link_url_and_security() {
        assert_eq!(
            normalize_link_url("www.example.com/docs").as_deref(),
            Some("https://www.example.com/docs")
        );
        assert_eq!(
            normalize_link_url("HTTPS://docs.rust-lang.org/book").as_deref(),
            Some("https://docs.rust-lang.org/book")
        );
        assert_eq!(
            normalize_link_url("https://127.0.0.1:8787/v1/attachments/up_chart.png?v=1").as_deref(),
            Some("/v1/attachments/up_chart.png?v=1")
        );
        assert_eq!(normalize_link_url("javascript:alert(1)"), None);
        assert_eq!(normalize_link_url("data:text/html,<h1>x</h1>"), None);
        assert_eq!(normalize_link_url("main.rs"), None);
    }

    #[test]
    fn test_autolink_balanced_parens_titles_and_media_blocks() {
        let pal = MiloPalette::resolve(true, ThemeColorPreset::OBSIDIAN, "#2563EB");
        let text = "See https://en.wikipedia.org/wiki/Rust_(programming_language) and www.example.com/a, keep `https://code.example.com` raw, and [Doc](https://rust-lang.org \"Rust\").";
        let pango = inline_to_pango(text, &pal);
        assert!(pango.contains("href=\"https://en.wikipedia.org/wiki/Rust_(programming_language)\""));
        assert!(pango.contains("href=\"https://www.example.com/a\""));
        assert!(pango.contains("href=\"https://rust-lang.org\""));
        assert!(!pango.contains("href=\"https://code.example.com\""));

        let md = "Result:\n- ![Chart](/v1/attachments/up_chart.png)\n\n![Clip](/v1/attachments/up_clip.mp4)";
        let blocks = parse_blocks(md);
        let media: Vec<_> = blocks
            .iter()
            .filter_map(|b| match b {
                MdBlock::Media { alt, url } => Some((alt.as_str(), url.as_str())),
                _ => None,
            })
            .collect();
        assert_eq!(
            media,
            vec![
                ("Chart", "/v1/attachments/up_chart.png"),
                ("Clip", "/v1/attachments/up_clip.mp4")
            ]
        );
    }

    #[test]
    fn test_strip_markdown_for_notification_and_toast() {
        let cases = [
            (
                "收到，这是截至 **台北时间今天(12月3日) 16:50** 的全员进度汇总：\n\n### 📋 各模块进展\n- **后端**：已完成",
                "收到，这是截至 台北时间今天(12月3日) 16:50 的全员进度汇总： 📋 各模块进展 后端：已完成",
            ),
            (
                "收到，这是截至 **台北时间今天(12月3日) 16:50** 的全员进度汇总：   ### 📋 ...",
                "收到，这是截至 台北时间今天(12月3日) 16:50 的全员进度汇总： 📋 ...",
            ),
            (
                "***紧急*** 与 **外层 *内层*** 与 *外层 **内层*** 与 **foo****bar**",
                "紧急 与 外层 内层 与 外层 内层 与 foobar",
            ),
            (
                "> ## **今日汇报** ##\n---\n- [x] **任务A**\n* *任务B*\n1. ~~旧步骤~~ 新步骤\n| 成员 | 状态 |\n| --- | :---: |\n| Alice | **完成** |",
                "今日汇报 任务A 任务B 1. 旧步骤 新步骤 成员 状态 Alice 完成",
            ),
            (
                "已修复 `foo_bar` 中的 `2 * 3` 问题：\n```go\nfmt.Println(\"ok\")\n```\n详见 `__init__`",
                "已修复 foo_bar 中的 2 * 3 问题： fmt.Println(\"ok\") 详见 __init__",
            ),
            (
                "查看 [Rust 文档](https://en.wikipedia.org/wiki/Rust_(programming_language) \"Wiki\")、![架构图](/v1/attachments/arch.png)、![](https://example.com/empty.png) 与 [步骤1](已完成)",
                "查看 Rust 文档、架构图、 与 [步骤1](已完成)",
            ),
            (
                "已完成检查，**核心改动包括重构认证模块和详见 [完整周报](https://docs.example.com/rep…",
                "已完成检查，核心改动包括重构认证模块和详见 完整周报…",
            ),
            (
                "结果 2 * 3 = 6，2**10 = 1024，检查 *.go、*.ts、**/*.tmp、src/**/dist、user_profile_id 与 #42 (C#)",
                "结果 2 * 3 = 6，2**10 = 1024，检查 *.go、*.ts、**/*.tmp、src/**/dist、user_profile_id 与 #42 (C#)",
            ),
            (
                "**注意：**/etc/hosts 和 **/var/log/app.log**",
                "注意：/etc/hosts 和 /var/log/app.log",
            ),
            (
                "*注：请检查 *.go 文件*",
                "注：请检查 *.go 文件",
            ),
            ("  \n\t  \n---", ""),
        ];

        for (input, expected) in cases {
            let actual = strip_markdown_for_notification(input);
            assert_eq!(actual, expected, "failed for input: {input}");
            assert_eq!(
                strip_markdown_for_notification(&actual),
                actual,
                "not idempotent for: {actual}"
            );
        }

        assert_eq!(
            strip_markdown_for_notification("这是 __重要__ 与 _斜体_<br/>以及 foo\\_bar 和 \\*星号"),
            "这是 重要 与 斜体 以及 foo_bar 和 *星号"
        );

        assert_eq!(
            format_notification_toast(
                "**幕僚长** 已回复",
                "收到，这是截至 **台北时间今天(12月3日) 16:50** 的全员进度汇总：   ### 📋 ...",
                "：",
            ),
            "幕僚长 已回复：收到，这是截至 台北时间今天(12月3日) 16:50 的全员进度汇总： 📋 ..."
        );
        assert_eq!(
            format_notification_toast("幕僚长 已回复", "  ---\n", "："),
            "幕僚长 已回复"
        );
    }

    #[test]
    fn test_surface_contrast_glob_italic_and_table_checklist_blocks() {
        let light_pal = MiloPalette::resolve(false, ThemeColorPreset::OBSIDIAN, "");
        // On Obsidian user bubble in light mode, user_bubble is dark (#0D0D0D) and user_bubble_text is #FFFFFF.
        // Links & inline code must use user_bubble_text rather than dark accent so contrast stays legible.
        let user_pango = inline_to_pango_for_surface(
            "Check `go test` and [docs](https://example.com) with *.go and *.rs and *real italic*",
            &light_pal,
            true,
        );
        assert!(user_pango.contains(&light_pal.user_bubble_text));
        assert!(user_pango.contains("*.go and *.rs"), "Globs must not be mangled into italics: {user_pango}");
        assert!(user_pango.contains("<i>real italic</i>"), "Real emphasis must stay italic: {user_pango}");

        let md = "Intro line\n| ColA | ColB |\n| --- | --- |\n| 1 | 2 |\nNext para\n---\n- [x] Done task\n  - [ ] Nested todo";
        let blocks = parse_blocks(md);
        assert!(blocks.iter().any(|b| matches!(b, MdBlock::Table { .. })), "Table must split from preceding paragraph");
        assert!(blocks.iter().any(|b| matches!(b, MdBlock::Rule)), "Rule must split from preceding paragraph");
        let checklists: Vec<(usize, Option<bool>)> = blocks
            .iter()
            .filter_map(|b| match b {
                MdBlock::ListItem { indent, checked, .. } => Some((*indent, *checked)),
                _ => None,
            })
            .collect();
        assert_eq!(checklists, vec![(0, Some(true)), (1, Some(false))]);
    }

    #[test]
    fn test_non_heading_hash_lines_never_infinite_loop_and_inline_edge_cases() {
        // Regression test for P0 infinite loop on `#include`, `#!/bin/bash`, `#TODO`, `###`
        let tricky = "#include <stdio.h>\n#!/bin/bash\n#TODO fix\n###\n####### seven\n#![allow(dead_code)]\n# Real Heading\n\n````markdown\n```rust\nfn x() {}\n```\n````\n\n~~~~sh\necho hi\n~~~~";
        let blocks = parse_blocks(tricky);
        assert!(blocks.iter().any(|b| matches!(b, MdBlock::Heading { level: 1, text } if text == "Real Heading")));
        assert!(blocks.iter().any(|b| matches!(b, MdBlock::Paragraph(p) if p.contains("#include <stdio.h>"))));
        assert!(blocks.iter().any(|b| matches!(b, MdBlock::CodeBlock { lang, code } if lang == "markdown" && code.contains("```rust"))));
        assert!(blocks.iter().any(|b| matches!(b, MdBlock::CodeBlock { lang, code } if lang == "sh" && code == "echo hi")));

        let pal = MiloPalette::resolve(true, ThemeColorPreset::OBSIDIAN, "");
        let math = inline_to_pango("2**10 + 3**4 and **/*.tmp and foo_bar_baz and __init__", &pal);
        assert!(!math.contains("<b>"), "Math/glob/dunder must not be bolded: {math}");
        assert!(!math.contains("<i>"), "Snake_case must not be italicized: {math}");

        let rich = inline_to_pango(
            "***both*** __bold__ _italic_ ``a `b` c`` \\*esc\\* [[1]](https://example.com/a*b)",
            &pal,
        );
        assert!(rich.contains("<b><i>both</i></b>"), "{rich}");
        assert!(rich.contains("<b>bold</b>"), "{rich}");
        assert!(rich.contains("<i>italic</i>"), "{rich}");
        assert!(rich.contains("a `b` c"), "{rich}");
        assert!(rich.contains("*esc*"), "{rich}");
        assert!(rich.contains("href=\"https://example.com/a*b\""), "{rich}");
        assert!(is_valid_gtk_label_markup(&rich), "Generated GTK/Pango markup must be valid: {rich}");
    }

    #[test]
    fn test_starts_with_ignore_ascii_case_ascii_and_unicode_parity() {
        let sample: Vec<char> = "前置中文 HTTPS://Example.com 和 www.demo.dev 结束".chars().collect();
        // ASCII case-insensitive match at mid-string offset after CJK characters
        assert!(starts_with_ignore_ascii_case(&sample, 5, "https://"));
        assert!(starts_with_ignore_ascii_case(&sample, 5, "HTTPS://"));
        assert!(!starts_with_ignore_ascii_case(&sample, 5, "http://"));
        assert!(!starts_with_ignore_ascii_case(&sample, 0, "https://"));
        // Out-of-bounds must never panic
        assert!(!starts_with_ignore_ascii_case(&sample, sample.len(), "a"));
        assert!(!starts_with_ignore_ascii_case(&sample, sample.len() - 1, "www."));
        // Non-ASCII pattern fallback parity
        assert!(starts_with_ignore_ascii_case(&sample, 0, "前置中文"));
        assert!(!starts_with_ignore_ascii_case(&sample, 0, "前置日文"));
        assert!(starts_with_ignore_ascii_case(&sample, 0, ""));
    }

    #[test]
    fn test_strip_markdown_preview_truncates_before_strip() {
        // Construct a long 10_000-char Markdown string with a marker far past char 300
        let mut long_md = String::from("### **摘要标题** ");
        for _ in 0..400 {
            long_md.push_str("中文内容");
        }
        long_md.push_str(" TAIL_MARKER_SHOULD_NOT_APPEAR");

        let truncated = truncate_preview_chars(&long_md, 300);
        assert_eq!(truncated.chars().count(), 300);
        assert!(!truncated.contains("TAIL_MARKER_SHOULD_NOT_APPEAR"));

        let preview = strip_markdown_preview(&long_md, 300);
        assert!(preview.starts_with("摘要标题 中文内容"));
        assert!(!preview.contains("**"));
        assert!(!preview.contains("###"));
        assert!(!preview.contains("TAIL_MARKER_SHOULD_NOT_APPEAR"));
        assert!(preview.chars().count() <= 300);
    }
}
