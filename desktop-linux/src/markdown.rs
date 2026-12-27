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
use std::cell::RefCell;
use std::path::Path;
use std::rc::Rc;
use std::time::Instant;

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
        let text = strip_notify_trailing_heading_hashes(trimmed[hashes..].trim());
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

        // Unordered list item (including GitHub checklists `- [ ]` / `- [x]` / `+ [x]`)
        if trimmed.starts_with("- ")
            || trimmed.starts_with("* ")
            || trimmed.starts_with("+ ")
            || trimmed.starts_with("• ")
        {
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
                    || t.starts_with("+ ")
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

const MAX_PROSE_URL_CHARS: usize = 2_048;
const TRUNCATED_RUNAWAY_URL_PREFIX_CHARS: usize = 120;
const MAX_PARAGRAPH_BLOCK_CHARS: usize = 2_400;

/// Collapses pathological >2,048-char single-line URL hallucinations (such as unclosed 391KB
/// grounding-api-redirect repetition loops) outside inline code while keeping normal links intact.
pub fn sanitize_runaway_inline_urls_in_prose(segment: &str) -> String {
    if segment.len() <= MAX_PROSE_URL_CHARS
        || (!segment.contains("://") && !segment.to_ascii_lowercase().contains("http"))
    {
        return segment.to_string();
    }
    let chars: Vec<char> = segment.chars().collect();
    let n = chars.len();
    if n <= MAX_PROSE_URL_CHARS {
        return segment.to_string();
    }
    let mut out = String::new();
    let mut changed = false;
    let mut copied = 0usize;
    let mut i = 0usize;

    let has_http_at = |idx: usize| -> bool {
        starts_with_ignore_ascii_case(&chars, idx, "https://")
            || starts_with_ignore_ascii_case(&chars, idx, "http://")
    };

    let scan_url_token = |start: usize, in_md_parens: bool| -> (usize, usize) {
        let mut k = start;
        let mut paren_depth = 0usize;
        while k < n {
            let c = chars[k];
            if c.is_whitespace() || matches!(c, '<' | '>' | '"' | '\'' | '`') {
                break;
            }
            if matches!(
                c,
                '，' | '。' | '；' | '：' | '！' | '？' | '）' | '》' | '】' | '」' | '』' | '、'
            ) {
                break;
            }
            if c == '(' {
                paren_depth += 1;
            } else if c == ')' {
                if paren_depth == 0 {
                    return if in_md_parens { (k, k + 1) } else { (k, k) };
                }
                paren_depth -= 1;
            }
            k += 1;
        }
        (k, k)
    };

    while i < n {
        let ch = chars[i];
        if ch == '[' || (ch == '!' && i + 1 < n && chars[i + 1] == '[') {
            let b_start = if ch == '!' { i + 1 } else { i };
            let max_lbl_end = (b_start + 1 + 240).min(n);
            let mut close_bracket = None;
            let mut j = b_start + 1;
            while j < max_lbl_end {
                if chars[j] == '\n' || chars[j] == '\r' {
                    break;
                }
                if chars[j] == '\\' && j + 1 < max_lbl_end {
                    j += 2;
                    continue;
                }
                if chars[j] == ']' {
                    close_bracket = Some(j);
                    break;
                }
                j += 1;
            }
            if let Some(cb) = close_bracket {
                if cb + 1 < n && chars[cb + 1] == '(' {
                    let mut u_start = cb + 2;
                    while u_start < n && (chars[u_start] == ' ' || chars[u_start] == '\t') {
                        u_start += 1;
                    }
                    let mut angle_wrapped = false;
                    if u_start < n && chars[u_start] == '<' {
                        angle_wrapped = true;
                        u_start += 1;
                    }
                    if has_http_at(u_start) {
                        let (url_end, mut after_tok) = scan_url_token(u_start, !angle_wrapped);
                        if angle_wrapped && after_tok < n && chars[after_tok] == '>' {
                            after_tok += 1;
                            while after_tok < n
                                && (chars[after_tok] == ' ' || chars[after_tok] == '\t')
                            {
                                after_tok += 1;
                            }
                            if after_tok < n && chars[after_tok] == ')' {
                                after_tok += 1;
                            }
                        }
                        if url_end - u_start > MAX_PROSE_URL_CHARS {
                            if !changed {
                                out.reserve(segment.len().saturating_sub(url_end - u_start) + 64);
                                changed = true;
                            }
                            for &c in &chars[copied..i] {
                                out.push(c);
                            }
                            let label: String = chars[b_start + 1..cb].iter().collect();
                            let trimmed_label = label.trim();
                            if !trimmed_label.is_empty() {
                                out.push_str(trimmed_label);
                            } else {
                                let p_end = (u_start + TRUNCATED_RUNAWAY_URL_PREFIX_CHARS).min(url_end);
                                for &c in &chars[u_start..p_end] {
                                    out.push(c);
                                }
                                out.push('…');
                            }
                            copied = after_tok;
                            i = after_tok;
                            continue;
                        }
                    }
                }
            }
        }

        let angle_open = ch == '<' && i + 1 < n && has_http_at(i + 1);
        let direct_http = !angle_open
            && has_http_at(i)
            && (i == 0
                || !matches!(chars[i - 1], c if c.is_alphanumeric() || c == '_' || c == '/' || c == '@'));
        if angle_open || direct_http {
            let u_start = if angle_open { i + 1 } else { i };
            let (url_end, _) = scan_url_token(u_start, false);
            let mut after_tok = url_end;
            if angle_open && after_tok < n && chars[after_tok] == '>' {
                after_tok += 1;
            }
            if url_end - u_start > MAX_PROSE_URL_CHARS {
                if !changed {
                    out.reserve(segment.len().saturating_sub(url_end - u_start) + 64);
                    changed = true;
                }
                for &c in &chars[copied..i] {
                    out.push(c);
                }
                let p_end = (u_start + TRUNCATED_RUNAWAY_URL_PREFIX_CHARS).min(url_end);
                for &c in &chars[u_start..p_end] {
                    out.push(c);
                }
                out.push('…');
                copied = after_tok;
                i = after_tok;
                continue;
            }
        }
        i += 1;
    }

    if !changed {
        return segment.to_string();
    }
    for &c in &chars[copied..] {
        out.push(c);
    }
    out
}

/// Sanitizes runaway >2KB URL hallucinations across a full Markdown document while preserving
/// fenced code blocks (` ``` ` / ` ~~~ `) verbatim.
pub fn sanitize_runaway_markdown_urls(markdown: &str) -> String {
    if markdown.len() <= MAX_PROSE_URL_CHARS
        || (!markdown.contains("://") && !markdown.to_ascii_lowercase().contains("http"))
    {
        return markdown.to_string();
    }
    let mut in_fence = false;
    let mut changed = false;
    let mut lines_out: Vec<String> = Vec::new();
    for raw_line in markdown.split('\n') {
        let trimmed = raw_line.trim();
        if trimmed.starts_with("```") || trimmed.starts_with("~~~") {
            in_fence = !in_fence;
            lines_out.push(raw_line.to_string());
            continue;
        }
        if in_fence || raw_line.len() <= MAX_PROSE_URL_CHARS {
            lines_out.push(raw_line.to_string());
            continue;
        }
        let cleaned = sanitize_runaway_inline_urls_in_prose(raw_line);
        if cleaned != raw_line {
            changed = true;
        }
        lines_out.push(cleaned);
    }
    if changed {
        lines_out.join("\n")
    } else {
        markdown.to_string()
    }
}

fn split_oversized_paragraph_chunks(raw: &str, max_chars: usize) -> Vec<String> {
    let cleaned = sanitize_runaway_inline_urls_in_prose(raw);
    if cleaned.len() <= max_chars {
        return vec![cleaned];
    }
    let chars: Vec<char> = cleaned.chars().collect();
    let n = chars.len();
    if n <= max_chars {
        return vec![cleaned];
    }
    let mut out = Vec::with_capacity((n / max_chars) + 2);
    let mut cursor = 0usize;
    while cursor < n {
        if n - cursor <= max_chars {
            let tail: String = chars[cursor..].iter().collect();
            let t = tail.trim();
            if !t.is_empty() {
                out.push(t.to_string());
            }
            break;
        }
        let hard_limit = cursor + max_chars;
        let min_break = cursor + (max_chars * 2 / 3);
        let mut split_at = None;
        for k in (min_break..=hard_limit).rev() {
            if chars[k] == '\n' {
                split_at = Some(k);
                break;
            }
        }
        if split_at.is_none() {
            for k in (min_break..=hard_limit).rev() {
                if chars[k].is_whitespace() {
                    split_at = Some(k);
                    break;
                }
            }
        }
        let cut = split_at.unwrap_or(hard_limit);
        let piece: String = chars[cursor..cut].iter().collect();
        let t = piece.trim();
        if !t.is_empty() {
            out.push(t.to_string());
        }
        cursor = cut;
        while cursor < n && matches!(chars[cursor], ' ' | '\n' | '\t') {
            cursor += 1;
        }
    }
    if out.is_empty() {
        vec![cleaned]
    } else {
        out
    }
}

fn emit_paragraph_and_media(blocks: &mut Vec<MdBlock>, para_text: &str) {
    let sanitized = sanitize_runaway_inline_urls_in_prose(para_text);
    let media_items = extract_markdown_media_spans(&sanitized);
    if media_items.is_empty() {
        for chunk in split_oversized_paragraph_chunks(&sanitized, MAX_PARAGRAPH_BLOCK_CHARS) {
            blocks.push(MdBlock::Paragraph(chunk));
        }
        return;
    }
    let mut cursor = 0usize;
    for (start, end, alt, url) in media_items {
        if start > cursor {
            let prefix = sanitized[cursor..start].trim();
            if !prefix.is_empty() {
                for chunk in split_oversized_paragraph_chunks(prefix, MAX_PARAGRAPH_BLOCK_CHARS) {
                    blocks.push(MdBlock::Paragraph(chunk));
                }
            }
        }
        blocks.push(MdBlock::Media { alt, url });
        cursor = end;
    }
    if cursor < sanitized.len() {
        let tail = sanitized[cursor..].trim();
        if !tail.is_empty() {
            for chunk in split_oversized_paragraph_chunks(tail, MAX_PARAGRAPH_BLOCK_CHARS) {
                blocks.push(MdBlock::Paragraph(chunk));
            }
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
    let mut trimmed = s.trim();
    if let Some(rest) = trimmed.strip_prefix('|') {
        trimmed = rest;
    }
    if trimmed.ends_with('|') && !trimmed.ends_with("\\|") {
        trimmed = &trimmed[..trimmed.len() - 1];
    }
    let mut cells = Vec::new();
    let mut cur = String::new();
    let mut in_code = false;
    let mut escaped = false;
    for ch in trimmed.chars() {
        if escaped {
            if ch == '|' {
                cur.push('|');
            } else {
                cur.push('\\');
                cur.push(ch);
            }
            escaped = false;
            continue;
        }
        if ch == '\\' && !in_code {
            escaped = true;
            continue;
        }
        if ch == '`' {
            in_code = !in_code;
            cur.push(ch);
            continue;
        }
        if ch == '|' && !in_code {
            cells.push(cur.trim().to_string());
            cur.clear();
        } else {
            cur.push(ch);
        }
    }
    if escaped {
        cur.push('\\');
    }
    cells.push(cur.trim().to_string());
    cells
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
pub fn autolink_bare_urls(raw_input: &str) -> String {
    let sanitized = sanitize_runaway_inline_urls_in_prose(raw_input);
    let input = sanitized.as_str();
    let lower = input.to_ascii_lowercase();
    if !lower.contains("://") && !lower.contains("www.") && !lower.contains("mailto:") {
        return sanitized;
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
                if end - i > MAX_PROSE_URL_CHARS {
                    let p_end = (i + TRUNCATED_RUNAWAY_URL_PREFIX_CHARS).min(end);
                    for &c in &chars[i..p_end] {
                        out.push(c);
                    }
                    out.push('…');
                    i = end;
                    continue;
                }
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

        // Inline HTML <br>, <br/>, <br />
        if chars[i] == '<' {
            if let Some(next_idx) = match_html_break_tag(&chars, i) {
                out.push('\n');
                i = next_idx;
                continue;
            }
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
                    if !inner.contains("\n\n") && !inner.is_empty() {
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
                    if !inner.contains("\n\n") && !inner.is_empty() {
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
                    if !inner.contains("\n\n") && !inner.is_empty() && !is_python_dunder {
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

        // Strikethrough: ~~...~~ (single-line bounded)
        if i + 1 < n && chars[i] == '~' && chars[i + 1] == '~' {
            let mut close_tilde: Option<usize> = None;
            let limit = n.min(i + 2 + MAX_INLINE_SCAN_SPAN);
            let mut k = i + 2;
            while k + 1 < limit {
                if chars[k] == '\n' || chars[k] == '\r' {
                    break;
                }
                if chars[k] == '~' && chars[k + 1] == '~' {
                    close_tilde = Some(k);
                    break;
                }
                k += 1;
            }
            if let Some(end) = close_tilde {
                let inner: String = chars[i + 2..end].iter().collect();
                if !inner.contains("\n\n") && !inner.is_empty() {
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
                    if !inner.contains("\n\n") && !inner.is_empty() {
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
                    if !inner.contains("\n\n") && !inner.is_empty() {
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

        // Inline image: ![alt](target) (e.g. inside table cells or blockquotes) — never leak stray `!`
        if chars[i] == '!' && i + 1 < n && chars[i + 1] == '[' {
            if let Some(rb) = find_balanced_link_label_close(&chars, i + 1) {
                if rb + 1 < n && chars[rb + 1] == '(' {
                    if let Some((_, next_i)) = extract_link_target(&chars, rb + 1) {
                        let alt: String = chars[i + 2..rb].iter().collect();
                        if !alt.is_empty() {
                            out.push_str(&inline_to_pango_inner(
                                &alt,
                                palette,
                                false,
                                is_user_bubble,
                                in_blockquote,
                            ));
                        }
                        i = next_i;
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
                        let label: String = chars[i + 1..rb].iter().collect();
                        let label_low = label.trim().to_ascii_lowercase();
                        let format_label = || {
                            if label_low.starts_with("http://")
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
                            }
                        };
                        if let Some(norm_href) = normalize_link_url(&raw_href) {
                            let safe_href = glib::markup_escape_text(&norm_href);
                            let formatted_label = format_label();
                            out.push_str(&format!(
                                "<a href=\"{safe_href}\"><span foreground=\"{link_fg}\" underline=\"single\">{formatted_label}</span></a>"
                            ));
                            i = next_i;
                            continue;
                        } else {
                            let href_low = raw_href.trim().to_ascii_lowercase();
                            let is_blocked_scheme = href_low.starts_with("javascript:")
                                || href_low.starts_with("vbscript:")
                                || href_low.starts_with("data:");
                            if is_blocked_scheme || looks_like_notify_link_target(&raw_href) {
                                // Relative file/anchor link or blocked unsafe scheme: render clean non-clickable label
                                out.push_str(&format_label());
                                i = next_i;
                                continue;
                            }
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
                table_card.set_margin_top(2);
                table_card.set_margin_bottom(2);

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
                    if rows.is_empty() {
                        cell_box.add_css_class("milo-table-row-last");
                    }
                    if ci + 1 < col_count {
                        cell_box.add_css_class("milo-table-col-divider");
                    }
                    cell_box.set_hexpand(compact_fit);
                    let lbl = make_rich_label_with_fallback(
                        &format!("<b>{}</b>", inline_to_pango(h, palette)),
                        h,
                        on_link.clone(),
                    );
                    lbl.add_css_class("milo-chat-body");
                    lbl.set_yalign(0.0);
                    lbl.set_wrap(true);
                    lbl.set_max_width_chars(if compact_fit { 32 } else { 36 });
                    cell_box.append(&lbl);
                    grid.attach(&cell_box, ci as i32, 0, 1, 1);
                }
                let row_total = rows.len();
                for (ri, row) in rows.iter().enumerate() {
                    let cell_cls = if ri % 2 == 1 {
                        "milo-table-cell-alt"
                    } else {
                        "milo-table-cell"
                    };
                    let is_last_row = ri + 1 == row_total;
                    for ci in 0..col_count {
                        let cell = row.get(ci).map(|s| s.as_str()).unwrap_or("");
                        let cell_box = GtkBox::new(Orientation::Horizontal, 0);
                        cell_box.add_css_class(cell_cls);
                        if is_last_row {
                            cell_box.add_css_class("milo-table-row-last");
                        }
                        if ci + 1 < col_count {
                            cell_box.add_css_class("milo-table-col-divider");
                        }
                        cell_box.set_hexpand(compact_fit);
                        let lbl = make_rich_label_with_fallback(
                            &inline_to_pango(cell, palette),
                            cell,
                            on_link.clone(),
                        );
                        lbl.add_css_class("milo-chat-body");
                        lbl.set_yalign(0.0);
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
        // Parse Pango markup ONCE and merge line-height into the parsed AttrList so bold/italic/code
        // attributes are preserved instead of being overwritten by a blank AttrList.
        match pango::parse_markup(markup, '\0') {
            Ok((attrs, plain, _)) => {
                attrs.insert(pango::AttrFloat::new_line_height(1.48));
                lbl.set_use_markup(false);
                lbl.set_text(&plain);
                lbl.set_attributes(Some(&attrs));
            }
            Err(_) => {
                lbl.set_use_markup(false);
                lbl.set_text(plain_fallback);
                let attrs = pango::AttrList::new();
                attrs.insert(pango::AttrFloat::new_line_height(1.48));
                lbl.set_attributes(Some(&attrs));
            }
        }
    } else if is_valid_gtk_label_markup(markup) {
        lbl.set_use_markup(true);
        lbl.set_markup(markup);
        let attrs = pango::AttrList::new();
        attrs.insert(pango::AttrFloat::new_line_height(1.48));
        lbl.set_attributes(Some(&attrs));
    } else {
        lbl.set_use_markup(false);
        lbl.set_text(plain_fallback);
        let attrs = pango::AttrList::new();
        attrs.insert(pango::AttrFloat::new_line_height(1.48));
        lbl.set_attributes(Some(&attrs));
    }
    lbl.set_wrap(true);
    lbl.set_wrap_mode(pango::WrapMode::WordChar);
    lbl.set_xalign(0.0);
    lbl.set_halign(Align::Fill);
    lbl.set_hexpand(true);
    lbl.set_selectable(true);
    lbl.set_focusable(false);
    lbl.connect_activate_link(move |_, uri| {
        on_link(uri);
        glib::Propagation::Stop
    });
    lbl
}

// ============================================================================
// Streaming Markdown Stabilizer & 60/120Hz Time-Based Ink-Dissolve Engine
// (1:1 parity with macOS, iOS, and Android Quiet Luxury streaming reveal)
// ============================================================================

/// Stabilizes incomplete trailing Markdown syntax ONLY while a message is actively streaming,
/// preventing raw `**`, `` ` ``, `~~`, half-typed `[label](https://...`, dangling `` `` `` fences,
/// or bare `###` markers from flashing and jumping horizontally mid-stream.
pub fn stabilize_streaming_markdown(raw: &str) -> String {
    if raw.is_empty() {
        return String::new();
    }
    if is_inside_open_code_fence(raw) {
        return raw.to_string();
    }

    let stripped = strip_dangling_last_line_opener(raw);
    if stripped.is_empty() {
        return String::new();
    }

    let split_idx = if let Some(p) = stripped.rfind("\n\n") {
        p + 2
    } else if let Some(nl) = stripped.rfind('\n') {
        nl + 1
    } else {
        0
    };

    let tail = &stripped[split_idx..];
    let stable_tail = stabilize_trailing_inline_segment(tail);
    if stable_tail == tail {
        stripped
    } else {
        let mut out = String::with_capacity(split_idx + stable_tail.len());
        out.push_str(&stripped[..split_idx]);
        out.push_str(&stable_tail);
        out
    }
}

fn is_inside_open_code_fence(text: &str) -> bool {
    let mut open_fence: Option<(char, usize)> = None;
    for line in text.split('\n') {
        let trimmed = line.trim();
        if let Some((f_ch, f_len)) = open_fence {
            if is_code_fence_close(trimmed, f_ch, f_len) {
                open_fence = None;
            }
        } else if let Some((f_ch, f_len, _)) = parse_code_fence_open(trimmed) {
            open_fence = Some((f_ch, f_len));
        }
    }
    open_fence.is_some()
}

fn strip_dangling_last_line_opener(text: &str) -> String {
    let (prefix_end, last_line) = match text.rfind('\n') {
        Some(nl) => (Some(nl), &text[nl + 1..]),
        None => (None, text),
    };
    let trimmed = last_line.trim();
    if trimmed.is_empty() {
        return text.to_string();
    }
    let is_dangling_fence = matches!(trimmed, "`" | "``" | "~" | "~~");
    let is_bare_heading = trimmed.len() <= 6 && trimmed.bytes().all(|b| b == b'#');
    if is_dangling_fence || is_bare_heading {
        return match prefix_end {
            Some(nl) => text[..nl].to_string(),
            None => String::new(),
        };
    }
    text.to_string()
}

fn stabilize_trailing_inline_segment(segment: &str) -> String {
    if segment.is_empty() {
        return String::new();
    }
    let mut s = stabilize_incomplete_link_or_image(segment);

    let mut in_code = false;
    let mut last_bt_byte: Option<usize> = None;
    let mut escaped = false;
    for (byte_idx, ch) in s.char_indices() {
        if escaped {
            escaped = false;
            continue;
        }
        if ch == '\\' && !in_code {
            escaped = true;
            continue;
        }
        if ch == '`' {
            in_code = !in_code;
            last_bt_byte = Some(byte_idx);
        }
    }
    if in_code {
        if let Some(bt) = last_bt_byte {
            if bt + 1 == s.len() {
                s.truncate(bt);
            } else {
                s.push('`');
                return s;
            }
        }
    }

    s = stabilize_paired_marker(&s, "**");
    s = stabilize_paired_marker(&s, "~~");

    if s.ends_with('*') && !s.ends_with("\\*") {
        let star_pos = s.len() - 1;
        let before = &s[..star_pos];
        if before.is_empty() || before.chars().last().is_some_and(|c| c.is_whitespace()) {
            s.truncate(star_pos);
        }
    }
    s
}

fn is_inside_inline_code_at_byte(s: &str, target_byte: usize) -> bool {
    let mut in_code = false;
    let mut escaped = false;
    for (b_idx, ch) in s.char_indices() {
        if b_idx >= target_byte {
            break;
        }
        if escaped {
            escaped = false;
        } else if ch == '\\' && !in_code {
            escaped = true;
        } else if ch == '`' {
            in_code = !in_code;
        }
    }
    in_code
}

fn stabilize_incomplete_link_or_image(s: &str) -> String {
    if let Some(open_idx) = s.rfind("](") {
        let after = &s[open_idx + 2..];
        if !after.contains(')') && !is_inside_inline_code_at_byte(s, open_idx) {
            if let Some(open_bracket) = s[..open_idx].rfind('[') {
                if open_bracket > 0 && s.as_bytes()[open_bracket - 1] == b'!' {
                    return s[..open_bracket - 1].to_string();
                }
                let label = &s[open_bracket + 1..open_idx];
                let mut out = String::with_capacity(open_bracket + label.len());
                out.push_str(&s[..open_bracket]);
                out.push_str(label);
                return out;
            }
        }
        return s.to_string();
    }
    if let Some(img_open) = s.rfind("![") {
        let after = &s[img_open + 2..];
        if !after.contains(']') && !after.contains('\n') && !is_inside_inline_code_at_byte(s, img_open) {
            return s[..img_open].to_string();
        }
    }
    s.to_string()
}

fn stabilize_paired_marker(s: &str, marker: &str) -> String {
    let m_byte = match marker.as_bytes().first() {
        Some(&b) if marker.len() == 2 => b,
        _ => return s.to_string(),
    };
    let bytes = s.as_bytes();
    let mut in_code = false;
    let mut escaped = false;
    let mut open_count = 0usize;
    let mut last_open: Option<usize> = None;
    let mut i = 0usize;
    while i < bytes.len() {
        let b = bytes[i];
        if escaped {
            escaped = false;
            i += 1;
            continue;
        }
        if b == b'\\' && !in_code {
            escaped = true;
            i += 1;
            continue;
        }
        if b == b'`' {
            in_code = !in_code;
            i += 1;
            continue;
        }
        if !in_code && b == m_byte && i + 1 < bytes.len() && bytes[i + 1] == m_byte {
            open_count += 1;
            last_open = Some(i);
            i += 2;
            continue;
        }
        i += 1;
    }
    if open_count % 2 == 0 {
        return s.to_string();
    }
    let open_start = match last_open {
        Some(idx) => idx,
        None => return s.to_string(),
    };
    let content_start = open_start + 2;
    let content_after = &s[content_start..];
    if content_after.trim().is_empty() {
        return s[..open_start].to_string();
    }
    if content_after.chars().last().is_some_and(|c| c.is_whitespace()) {
        let trimmed_end = s.trim_end_matches(|c: char| c.is_whitespace()).len();
        if trimmed_end > content_start {
            let mut out = String::with_capacity(s.len() + 2);
            out.push_str(&s[..trimmed_end]);
            out.push_str(marker);
            out.push_str(&s[trimmed_end..]);
            return out;
        }
        return s.to_string();
    }
    let mut out = String::with_capacity(s.len() + 2);
    out.push_str(s);
    out.push_str(marker);
    out
}

/// Converts stabilized streaming Markdown into lightweight Pango markup (without `<a>` tags,
/// suitable for single-pass `pango::parse_markup`) so bold, inline code, headings, and lists
/// render cleanly in real time while streaming instead of showing raw ASCII syntax.
pub fn streaming_markdown_to_pango(raw: &str, palette: &MiloPalette) -> String {
    let stable = stabilize_streaming_markdown(raw);
    if stable.is_empty() {
        return String::new();
    }
    let mut out = String::with_capacity(stable.len() + 64);
    let mut open_fence: Option<(char, usize)> = None;
    let mut first_line = true;

    for line in stable.split('\n') {
        if !first_line {
            out.push('\n');
        }
        first_line = false;
        let trimmed = line.trim();

        if let Some((f_ch, f_len)) = open_fence {
            if is_code_fence_close(trimmed, f_ch, f_len) {
                open_fence = None;
                continue;
            }
            let esc = glib::markup_escape_text(line);
            out.push_str(&format!("<tt>{esc}</tt>"));
            continue;
        }

        if let Some((f_ch, f_len, _)) = parse_code_fence_open(trimmed) {
            open_fence = Some((f_ch, f_len));
            continue;
        }

        if let Some((level, heading_text)) = parse_atx_heading(trimmed) {
            let inner = inline_to_pango_inner(&heading_text, palette, false, false, false);
            let scale = match level {
                1 => "124%",
                2 => "114%",
                _ => "106%",
            };
            out.push_str(&format!("<span size=\"{scale}\" weight=\"bold\">{inner}</span>"));
            continue;
        }

        // Format unordered bullet items with `• ` during live streaming so settling into
        // `render_markdown_box` preserves bullet layout geometry without shifting markers!
        if let Some(rest) = trimmed
            .strip_prefix("- ")
            .or_else(|| trimmed.strip_prefix("* "))
            .or_else(|| trimmed.strip_prefix("+ "))
        {
            let indent_spaces = line.chars().take_while(|c| *c == ' ' || *c == '\t').count();
            if indent_spaces >= 2 {
                out.push_str("    ◦ ");
            } else {
                out.push_str(" •  ");
            }
            out.push_str(&inline_to_pango_inner(rest.trim(), palette, false, false, false));
            continue;
        }

        out.push_str(&inline_to_pango_inner(line, palette, false, false, false));
    }
    out
}

#[derive(Debug, Clone, PartialEq)]
pub struct StreamingInkWave {
    pub start_byte: usize,
    pub end_byte: usize,
    pub born_at_sec: f64,
}

/// Pure time-based 0% -> 100% ink-dissolve wave tracker aligned to UTF-8 byte boundaries
/// (exact 1:1 math with macOS, iOS, and Android `StreamingInkTracker`).
#[derive(Debug, Default)]
pub struct StreamingInkTracker {
    pub fade_duration_sec: f64,
    pub settled_bytes: usize,
    pub waves: Vec<StreamingInkWave>,
    has_seeded: bool,
    last_plain: String,
}

impl StreamingInkTracker {
    pub const DEFAULT_FADE_DURATION_SEC: f64 = 0.56;
    pub const MAX_INTRA_CHUNK_STAGGER_SEC: f64 = 0.155;
    pub const MAX_SUB_BANDS_PER_CHUNK: usize = 8;
    pub const MAX_ACTIVE_BANDS: usize = 96;
    pub const INITIAL_FADE_CHAR_THRESHOLD: usize = 180;

    pub fn new() -> Self {
        Self::with_duration(Self::DEFAULT_FADE_DURATION_SEC)
    }

    pub fn with_duration(fade_duration_sec: f64) -> Self {
        Self {
            fade_duration_sec: fade_duration_sec.max(0.05),
            settled_bytes: 0,
            waves: Vec::with_capacity(16),
            has_seeded: false,
            last_plain: String::new(),
        }
    }

    /// Claude-grade liquid ink-wash smoothstep S-curve (`0.0 -> 1.0`, whisper-soft mist onset,
    /// velvety mid-tone, critically damped zero-overshoot settle).
    pub fn ink_alpha(elapsed_sec: f64, duration_sec: f64) -> f64 {
        if elapsed_sec <= 0.0 {
            return 0.0;
        }
        let safe_dur = duration_sec.max(0.01);
        if elapsed_sec >= safe_dur {
            return 1.0;
        }
        let p = (elapsed_sec / safe_dur).clamp(0.0, 1.0);
        (p * p * (3.0 - 2.0 * p)).clamp(0.0, 1.0)
    }

    /// Maps `[0.0, 1.0]` opacity to Pango's `foreground_alpha` range `[1, 65535]`
    /// (Pango treats `0` as unset/opaque, so `1` represents transparent).
    pub fn alpha_to_pango_u16(alpha: f64) -> u16 {
        let clamped = alpha.clamp(0.0, 1.0);
        ((clamped * 65534.0).round() as u16).saturating_add(1)
    }

    pub fn has_active_waves(&mut self, now_sec: f64) -> bool {
        self.prune_settled(now_sec);
        !self.waves.is_empty()
    }

    pub fn ingest(&mut self, plain: &str, now_sec: f64, reduce_motion: bool) {
        if reduce_motion {
            self.has_seeded = true;
            self.last_plain.clear();
            self.last_plain.push_str(plain);
            self.settled_bytes = plain.len();
            self.waves.clear();
            return;
        }

        if self.has_seeded && plain == self.last_plain {
            self.prune_settled(now_sec);
            return;
        }

        if !self.has_seeded {
            self.has_seeded = true;
            self.last_plain.clear();
            self.last_plain.push_str(plain);
            let char_count = plain.chars().count();
            if char_count == 0 || char_count > Self::INITIAL_FADE_CHAR_THRESHOLD {
                self.settled_bytes = plain.len();
                self.waves.clear();
            } else {
                self.settled_bytes = 0;
                self.waves.clear();
                self.append_staggered_waves(plain, 0, plain.len(), now_sec);
            }
            return;
        }

        let common = if plain.starts_with(self.last_plain.as_str()) {
            self.last_plain.len()
        } else {
            common_utf8_prefix_bytes(&self.last_plain, plain)
        };

        if common < self.settled_bytes {
            self.settled_bytes = common;
        }
        if common < self.last_plain.len() {
            self.waves.retain_mut(|w| {
                if w.start_byte >= common {
                    return false;
                }
                if w.end_byte > common {
                    w.end_byte = common;
                }
                w.end_byte > w.start_byte
            });
        }

        if plain.len() > common {
            self.append_staggered_waves(plain, common, plain.len(), now_sec);
        }

        self.last_plain.clear();
        self.last_plain.push_str(plain);
        self.prune_settled(now_sec);
    }

    pub fn prune_settled(&mut self, now_sec: f64) {
        if self.waves.is_empty() {
            return;
        }
        let mut drop = 0usize;
        while drop < self.waves.len() {
            let w = &self.waves[drop];
            if now_sec - w.born_at_sec >= self.fade_duration_sec {
                if w.end_byte > self.settled_bytes {
                    self.settled_bytes = w.end_byte;
                }
                drop += 1;
            } else {
                break;
            }
        }
        if drop > 0 {
            self.waves.drain(0..drop);
        }
    }

    fn append_staggered_waves(&mut self, plain: &str, start_byte: usize, end_byte: usize, now_sec: f64) {
        if start_byte >= end_byte || !plain.is_char_boundary(start_byte) || !plain.is_char_boundary(end_byte) {
            return;
        }
        let slice = &plain[start_byte..end_byte];
        let char_offsets: Vec<usize> = slice.char_indices().map(|(i, _)| start_byte + i).collect();
        let char_count = char_offsets.len();
        if char_count == 0 {
            return;
        }

        let base_birth = if let Some(last) = self.waves.last() {
            (last.born_at_sec + 0.016).clamp(now_sec, now_sec + 0.090)
        } else {
            now_sec
        };

        let band_count = char_count.min(Self::MAX_SUB_BANDS_PER_CHUNK);
        let total_stagger = if band_count > 1 {
            Self::MAX_INTRA_CHUNK_STAGGER_SEC.min((char_count as f64) * 0.011)
        } else {
            0.0
        };

        let mut char_cursor = 0usize;
        for b in 0..band_count {
            let rem_chars = char_count - char_cursor;
            let rem_bands = band_count - b;
            let band_chars = ((rem_chars + rem_bands - 1) / rem_bands).max(1);
            let next_char = (char_cursor + band_chars).min(char_count);
            let b_start = char_offsets[char_cursor];
            let b_end = if next_char < char_count {
                char_offsets[next_char]
            } else {
                end_byte
            };
            if b_end > b_start {
                let frac = if band_count > 1 {
                    (b as f64) / ((band_count - 1) as f64)
                } else {
                    0.0
                };
                self.waves.push(StreamingInkWave {
                    start_byte: b_start,
                    end_byte: b_end,
                    born_at_sec: base_birth + total_stagger * frac,
                });
            }
            char_cursor = next_char;
            if char_cursor >= char_count {
                break;
            }
        }

        if self.waves.len() > Self::MAX_ACTIVE_BANDS {
            let excess = self.waves.len() - Self::MAX_ACTIVE_BANDS;
            if let Some(last_folded) = self.waves.get(excess - 1) {
                self.settled_bytes = self.settled_bytes.max(last_folded.end_byte);
            }
            self.waves.drain(0..excess);
        }
    }
}

fn common_utf8_prefix_bytes(a: &str, b: &str) -> usize {
    let mut byte_len = 0usize;
    for (ca, cb) in a.chars().zip(b.chars()) {
        if ca != cb {
            break;
        }
        byte_len += ca.len_utf8();
    }
    byte_len
}

struct InkLabelState {
    origin: Instant,
    tracker: StreamingInkTracker,
    base_attrs: pango::AttrList,
    plain_len: usize,
    tick_active: bool,
}

/// Hardware-vsync (`GdkFrameClock`) ink-dissolve animator attached to a streaming GTK4 `Label`.
/// Animates `pango::AttrInt::new_foreground_alpha` per-wave (`0% -> 100%` over `300ms`) with
/// zero idle CPU once settled and automatic cleanup when the label is destroyed.
#[derive(Clone)]
pub struct StreamingInkLabelAnimator {
    label: Label,
    state: Rc<RefCell<InkLabelState>>,
}

impl StreamingInkLabelAnimator {
    pub fn new(label: Label) -> Self {
        let base_attrs = pango::AttrList::new();
        base_attrs.insert(pango::AttrFloat::new_line_height(1.48));
        label.set_attributes(Some(&base_attrs));
        Self {
            label,
            state: Rc::new(RefCell::new(InkLabelState {
                origin: Instant::now(),
                tracker: StreamingInkTracker::new(),
                base_attrs,
                plain_len: 0,
                tick_active: false,
            })),
        }
    }

    pub fn update_streaming_markdown(&self, raw: &str, palette: &MiloPalette) {
        let markup = streaming_markdown_to_pango(raw, palette);
        let (base_attrs, plain) = match pango::parse_markup(&markup, '\0') {
            Ok((attrs, plain, _)) => {
                attrs.insert(pango::AttrFloat::new_line_height(1.48));
                (attrs, plain.to_string())
            }
            Err(_) => {
                let attrs = pango::AttrList::new();
                attrs.insert(pango::AttrFloat::new_line_height(1.48));
                (attrs, raw.to_string())
            }
        };
        self.apply_parsed_content(&plain, base_attrs);
    }

    pub fn update_streaming_plain(&self, text: &str) {
        let attrs = pango::AttrList::new();
        attrs.insert(pango::AttrFloat::new_line_height(1.42));
        self.apply_parsed_content(text, attrs);
    }

    fn apply_parsed_content(&self, plain: &str, base_attrs: pango::AttrList) {
        let reduce_motion = gtk4::Settings::default()
            .is_some_and(|s| !s.is_gtk_enable_animations());

        let (merged_attrs, should_arm_tick) = {
            let mut st = self.state.borrow_mut();
            let now_sec = st.origin.elapsed().as_secs_f64();
            st.tracker.ingest(plain, now_sec, reduce_motion);
            st.base_attrs = base_attrs;
            st.plain_len = plain.len();
            let merged = build_ink_attr_list(&st.base_attrs, &st.tracker, plain.len(), now_sec);
            let need_tick = !reduce_motion && st.tracker.has_active_waves(now_sec) && !st.tick_active;
            if need_tick {
                st.tick_active = true;
            }
            (merged, need_tick)
        };

        self.label.set_use_markup(false);
        self.label.set_text(plain);
        self.label.set_attributes(Some(&merged_attrs));

        if should_arm_tick {
            let state_rc = self.state.clone();
            self.label.add_tick_callback(move |lbl, _clock| {
                let (next_attrs, keep_going) = {
                    let mut st = state_rc.borrow_mut();
                    let now_sec = st.origin.elapsed().as_secs_f64();
                    st.tracker.prune_settled(now_sec);
                    if st.tracker.waves.is_empty() {
                        st.tick_active = false;
                        (st.base_attrs.clone(), false)
                    } else {
                        let merged = build_ink_attr_list(&st.base_attrs, &st.tracker, st.plain_len, now_sec);
                        (merged, true)
                    }
                };
                lbl.set_attributes(Some(&next_attrs));
                if keep_going {
                    glib::ControlFlow::Continue
                } else {
                    glib::ControlFlow::Break
                }
            });
        }
    }
}

fn build_ink_attr_list(
    base: &pango::AttrList,
    tracker: &StreamingInkTracker,
    plain_len: usize,
    now_sec: f64,
) -> pango::AttrList {
    if tracker.waves.is_empty() || plain_len == 0 {
        return base.clone();
    }
    let merged = base.copy().unwrap_or_else(pango::AttrList::new);
    for wave in &tracker.waves {
        let start = wave.start_byte.min(plain_len);
        let end = wave.end_byte.min(plain_len);
        if end <= start {
            continue;
        }
        let alpha = StreamingInkTracker::ink_alpha(now_sec - wave.born_at_sec, tracker.fade_duration_sec);
        if alpha >= 0.998 {
            continue;
        }
        let pango_alpha = StreamingInkTracker::alpha_to_pango_u16(alpha);
        let mut fg_attr = pango::AttrInt::new_foreground_alpha(pango_alpha);
        fg_attr.set_start_index(start as u32);
        fg_attr.set_end_index(end as u32);
        merged.change(fg_attr);
    }
    merged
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
    let peeled = crate::models::strip_milo_ref_context(raw);
    let window = max_chars.saturating_mul(3).max(4_096);
    let sanitized = sanitize_runaway_inline_urls_in_prose(truncate_preview_chars(&peeled, window));
    strip_markdown_for_notification(truncate_preview_chars(&sanitized, max_chars))
}

const MAX_NOTIFY_SANITIZE_CHARS: usize = 16_384;
const MAX_INLINE_SCAN_SPAN: usize = 2_048;

/// Strips Markdown syntax into clean, single-line plain text suitable for
/// notifications and toast banners while preserving code identifiers (`foo_bar`,
/// `__init__`), math (`2 * 3`, `2**10`), globs (`*.go`, `**/*.tmp`), and hashtags (`#42`).
///
/// Mirrors `daemon/internal/proto/notify_text.go` so notifications stay clean
/// even when connected to an older daemon or receiving legacy truncated strings.
pub fn strip_markdown_for_notification(raw: &str) -> String {
    let raw = truncate_preview_chars(raw, MAX_NOTIFY_SANITIZE_CHARS);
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
    split_table_row(s)
        .into_iter()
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
    let limit = n.min(start + MAX_INLINE_SCAN_SPAN);
    let mut j = start;
    while j < limit {
        if chars[j] == '\n' || chars[j] == '\r' {
            return None;
        }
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
    let limit = n.min(start + MAX_INLINE_SCAN_SPAN);
    let mut depth = 1usize;
    let mut j = start;
    while j < limit {
        if chars[j] == '\n' || chars[j] == '\r' {
            return None;
        }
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
    let limit = n.min(open_idx + 1 + MAX_INLINE_SCAN_SPAN);
    let mut depth = 1usize;
    let mut j = open_idx + 1;
    while j < limit {
        if chars[j] == '\n' || chars[j] == '\r' {
            return None;
        }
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
    let limit = n.min(start + MAX_INLINE_SCAN_SPAN);
    let mut j = start;
    let mut crossed_newline = false;
    while j + run_len <= limit {
        if chars[j] == '\n' {
            if j + 1 < n && chars[j + 1] == '\n' {
                return None;
            }
            crossed_newline = true;
            j += 1;
            continue;
        }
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
                if j > start && !chars[j - 1].is_whitespace() {
                    return Some(j);
                }
                if crossed_newline && j > start && chars[j - 1].is_whitespace() && k < n && !chars[k].is_whitespace() {
                    return None;
                }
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
    let limit = n.min(start + MAX_INLINE_SCAN_SPAN);
    let mut j = start;
    let mut crossed_newline = false;
    while j + run_len <= limit {
        if chars[j] == '\n' {
            if j + 1 < n && chars[j + 1] == '\n' {
                return None;
            }
            crossed_newline = true;
            j += 1;
            continue;
        }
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
            if crossed_newline && k - j >= run_len && j > start && chars[j - 1].is_whitespace() && k < n && !chars[k].is_whitespace() {
                return None;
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
    let limit = n.min(start + MAX_INLINE_SCAN_SPAN);
    let mut j = start;
    while j < limit {
        if chars[j] == '\n' || chars[j] == '\r' {
            return None;
        }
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

    #[test]
    fn test_inline_br_images_relative_links_plus_lists_and_escaped_table_pipes() {
        let pal = MiloPalette::resolve(true, ThemeColorPreset::OBSIDIAN, "");

        let md = "### 标题 ###\n+ [x] 已完成\n+ 加号项\n| 表达式 | 说明 |\n| --- | --- |\n| `a | b` | A \\| B |";
        let blocks = parse_blocks(md);
        assert!(blocks.iter().any(|b| matches!(b, MdBlock::Heading { level: 3, text } if text == "标题")));
        assert!(blocks.iter().any(|b| matches!(b, MdBlock::ListItem { text, checked: Some(true), .. } if text == "已完成")));
        assert!(blocks.iter().any(|b| matches!(b, MdBlock::ListItem { text, checked: None, .. } if text == "加号项")));
        assert!(blocks.iter().any(|b| matches!(
            b,
            MdBlock::Table { rows, .. } if rows.first().is_some_and(|r| r == &vec!["`a | b`".to_string(), "A | B".to_string()])
        )));

        let pango = inline_to_pango(
            "第一行<br/>第二行 ![截图](/v1/attachments/a.png) [源码](src/markdown.rs) [安全](javascript:alert(1)) [步骤1](已完成)",
            &pal,
        );
        assert!(pango.contains("第一行\n第二行"), "{pango}");
        assert!(!pango.contains("&lt;br"), "{pango}");
        assert!(!pango.contains("!截图"), "{pango}");
        assert!(pango.contains("截图"), "{pango}");
        assert!(pango.contains("源码"), "{pango}");
        assert!(!pango.contains("src/markdown.rs"), "{pango}");
        assert!(pango.contains("安全"), "{pango}");
        assert!(!pango.contains("javascript:"), "{pango}");
        assert!(pango.contains("[步骤1](已完成)"), "{pango}");
        assert!(is_valid_gtk_label_markup(&pango), "Generated Pango markup must be valid: {pango}");

        let notif = strip_markdown_for_notification("| 表达式 | 说明 |\n| --- | --- |\n| `a | b` | A \\| B |");
        assert_eq!(notif, "表达式 说明 a | b A | B");
    }

    #[test]
    fn test_cjk_punctuation_bold_and_soft_newline_emphasis() {
        let pal = MiloPalette::resolve(false, ThemeColorPreset::OBSIDIAN, "");
        let sample = "大白话定调：今天这波跌，核心是**“上面有国安局按着脖子（NSA 管研究）”**。\n**Blackwell 合约价首次月度下滑：**SemiAnalysis，跌了**5%**后\n**第一行重点\n第二行延续**";
        let pango = inline_to_pango(sample, &pal);
        assert!(pango.contains("<b>“上面有国安局按着脖子（NSA 管研究）”</b>"), "{pango}");
        assert!(pango.contains("<b>Blackwell 合约价首次月度下滑：</b>SemiAnalysis"), "{pango}");
        assert!(pango.contains("<b>5%</b>后"), "{pango}");
        assert!(pango.contains("<b>第一行重点\n第二行延续</b>"), "{pango}");
        assert!(!pango.contains("**"), "No raw ** asterisks should leak: {pango}");
        assert!(is_valid_gtk_label_markup(&pango), "Generated Pango markup must be valid: {pango}");
    }

    #[test]
    fn test_streaming_markdown_stabilizer_and_ink_dissolve_tracker() {
        let pal = MiloPalette::resolve(true, ThemeColorPreset::OBSIDIAN, "");

        // 1. Mid-stream Markdown stabilization eliminates raw **, `, ~~, partial URLs, and bare openers
        assert_eq!(
            stabilize_streaming_markdown("核心结论是 **流畅渲染"),
            "核心结论是 **流畅渲染**"
        );
        assert_eq!(
            stabilize_streaming_markdown("调用 `StreamingInk"),
            "调用 `StreamingInk`"
        );
        assert_eq!(
            stabilize_streaming_markdown("旧方案 ~~打字机"),
            "旧方案 ~~打字机~~"
        );
        assert_eq!(stabilize_streaming_markdown("前文 **"), "前文 ");
        assert_eq!(stabilize_streaming_markdown("第一段\n``"), "第一段");
        assert_eq!(stabilize_streaming_markdown("第一段\n###"), "第一段");
        assert_eq!(
            stabilize_streaming_markdown("详见 [设计规范](https://example.com/docs/v2"),
            "详见 设计规范"
        );
        assert_eq!(
            stabilize_streaming_markdown("附图 ![预览图](/v1/attachments/img_12"),
            "附图 "
        );

        let open_code = "示例：\n```rust\nlet x = **notBold;\nlet u = \"[a](https://x\";";
        assert_eq!(stabilize_streaming_markdown(open_code), open_code);

        // Live streaming Pango markup formats headings, bold & unordered bullets cleanly without raw syntax
        let live_pango = streaming_markdown_to_pango("## 优雅渲染\n- 核心是 **墨水晕染", &pal);
        assert!(live_pango.contains("<b>墨水晕染</b>"), "{live_pango}");
        assert!(live_pango.contains("• "), "{live_pango}");
        assert!(!live_pango.contains("**"), "{live_pango}");
        assert!(!live_pango.contains("## "), "{live_pango}");
        assert!(is_valid_gtk_label_markup(&live_pango), "{live_pango}");

        // 2. Claude-grade 560ms smoothstep ink curve & Pango alpha mapping (never 0, monotonic, zero overshoot)
        assert_eq!(StreamingInkTracker::alpha_to_pango_u16(0.0), 1);
        assert_eq!(StreamingInkTracker::alpha_to_pango_u16(1.0), 65535);
        let dur = StreamingInkTracker::DEFAULT_FADE_DURATION_SEC;
        assert!((dur - 0.56).abs() < 1e-6);
        assert!(StreamingInkTracker::ink_alpha(dur * 0.10, dur) < 0.05);
        assert!((StreamingInkTracker::ink_alpha(dur * 0.50, dur) - 0.50).abs() < 1e-5);
        let mut prev = 0.0;
        for step in 1..=12 {
            let t = dur * (step as f64) / 12.0;
            let a = StreamingInkTracker::ink_alpha(t, dur);
            assert!(a > prev && a <= 1.0, "Non-monotonic or overshoot at t={t}: {a}");
            prev = a;
        }

        // 3. Wave tracker UTF-8 safety, staggered waves, mid-stream seed, and reduce-motion
        let mut tracker = StreamingInkTracker::new();
        let s1 = "优雅墨水晕染 🚀✨";
        tracker.ingest(s1, 1.0, false);
        assert_eq!(tracker.settled_bytes, 0);
        assert!(tracker.has_active_waves(1.0));
        for w in &tracker.waves {
            assert!(s1.is_char_boundary(w.start_byte));
            assert!(s1.is_char_boundary(w.end_byte));
        }

        let s2 = format!("{s1}，告别晃眼打字机。");
        tracker.ingest(&s2, 1.06, false);
        assert!(tracker.has_active_waves(1.45));
        assert!(!tracker.has_active_waves(1.95));
        assert_eq!(tracker.settled_bytes, s2.len());

        let mut mid = StreamingInkTracker::new();
        let existing = "已有正文段落。".repeat(32);
        mid.ingest(&existing, 5.0, false);
        assert!(!mid.has_active_waves(5.0));
        assert_eq!(mid.settled_bytes, existing.len());
        mid.ingest(&format!("{existing}新增内容"), 5.05, false);
        assert!(mid.has_active_waves(5.05));
        assert_eq!(mid.waves[0].start_byte, existing.len());

        let mut rm = StreamingInkTracker::new();
        rm.ingest("减少动态效果", 8.0, true);
        assert!(!rm.has_active_waves(8.0));
        assert_eq!(rm.settled_bytes, "减少动态效果".len());
    }

    #[test]
    fn test_pathological_unclosed_delimiters_and_huge_notification_bounded() {
        let pal = MiloPalette::resolve(true, ThemeColorPreset::OBSIDIAN, "");
        let mut multiline = String::with_capacity(64_000);
        for idx in 0..500 {
            multiline.push_str(&format!(
                "Line {idx}: **unclosed *ptr ~~tilde `tick [arr_{idx}]\nClean {idx}: **bold_{idx}**\n"
            ));
        }
        let markup = inline_to_pango(&multiline, &pal);
        assert!(markup.contains("<b>bold_0</b>"));
        assert!(is_valid_gtk_label_markup(&markup));

        let huge_notify = "**标题** *unclosed `tick [bracket (paren _under ".repeat(5_000);
        let cleaned = strip_markdown_for_notification(&huge_notify);
        assert!(cleaned.starts_with("标题"));
        assert!(cleaned.chars().count() <= MAX_NOTIFY_SANITIZE_CHARS);
    }

    #[test]
    fn test_runaway_390kb_unclosed_grounding_url_and_giant_single_line_chunked() {
        let pal = MiloPalette::resolve(true, ThemeColorPreset::OBSIDIAN, "");
        let runaway_loop = "FnB".repeat(131_000);
        let corrupted = format!(
            "参考来源：[Alpha](https://example.com/report) ｜ [TIKR](https://vertexaisearch.cloud.google.com/grounding-api-redirect/AUZIYQGFLG-{runaway_loop}\n\n截至台北时间 **2026-12-23 21:18**，核心指标保持稳健。"
        );

        let autolinked = autolink_bare_urls(&corrupted);
        assert!(!autolinked.contains("FnBFnBFnB"));
        assert!(autolinked.contains("[Alpha](https://example.com/report)"));
        assert!(autolinked.contains("TIKR"));

        let markup = inline_to_pango(&corrupted, &pal);
        assert!(!markup.contains("FnBFnBFnB"));
        assert!(is_valid_gtk_label_markup(&markup));

        let unbroken_40k = "甲乙丙丁戊己庚辛壬癸".repeat(4_000);
        let blocks = parse_blocks(&unbroken_40k);
        assert!(
            blocks.len() >= 16,
            "40k single-line prose must split into bounded blocks, got {}",
            blocks.len()
        );
        for blk in blocks {
            if let MdBlock::Paragraph(txt) = blk {
                assert!(txt.chars().count() <= MAX_PARAGRAPH_BLOCK_CHARS);
            }
        }
    }
}
