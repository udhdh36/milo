package proto

import (
	"strings"
	"testing"
)

func TestStripMarkdownForNotification(t *testing.T) {
	cases := []struct {
		name string
		in   string
		want string
	}{
		{
			name: "user screenshot raw markdown",
			in:   "收到，这是截至 **台北时间今天(12月3日) 16:50** 的全员进度汇总：\n\n### 📋 各模块进展\n- **后端**：已完成",
			want: "收到，这是截至 台北时间今天(12月3日) 16:50 的全员进度汇总： 📋 各模块进展 后端：已完成",
		},
		{
			name: "user screenshot legacy already flattened",
			in:   "收到，这是截至 **台北时间今天(12月3日) 16:50** 的全员进度汇总：   ### 📋 ...",
			want: "收到，这是截至 台北时间今天(12月3日) 16:50 的全员进度汇总： 📋 ...",
		},
		{
			name: "nested bold and italic variations",
			in:   "***紧急*** 与 **外层 *内层*** 与 *外层 **内层*** 与 **foo****bar**",
			want: "紧急 与 外层 内层 与 外层 内层 与 foobar",
		},
		{
			name: "headings lists checkboxes blockquotes rules tables",
			in:   "> ## **今日汇报** ##\n---\n- [x] **任务A**\n* *任务B*\n1. ~~旧步骤~~ 新步骤\n| 成员 | 状态 |\n| --- | :---: |\n| Alice | **完成** |",
			want: "今日汇报 任务A 任务B 1. 旧步骤 新步骤 成员 状态 Alice 完成",
		},
		{
			name: "fenced code and inline code preserve inner symbols",
			in:   "已修复 `foo_bar` 中的 `2 * 3` 问题：\n```go\nfmt.Println(\"ok\")\n```\n详见 `__init__`",
			want: "已修复 foo_bar 中的 2 * 3 问题： fmt.Println(\"ok\") 详见 __init__",
		},
		{
			name: "links images balanced parens and non-link chinese parens",
			in:   "查看 [Rust 文档](https://en.wikipedia.org/wiki/Rust_(programming_language) \"Wiki\")、![架构图](/v1/attachments/arch.png)、![](https://example.com/empty.png) 与 [步骤1](已完成)",
			want: "查看 Rust 文档、架构图、 与 [步骤1](已完成)",
		},
		{
			name: "legacy truncated bold and link",
			in:   "已完成检查，**核心改动包括重构认证模块和详见 [完整周报](https://docs.example.com/rep…",
			want: "已完成检查，核心改动包括重构认证模块和详见 完整周报…",
		},
		{
			name: "preserves math globs snake_case and hashtags",
			in:   "结果 2 * 3 = 6，2**10 = 1024，检查 *.go、*.ts、**/*.tmp、src/**/dist、user_profile_id 与 #42 (C#)",
			want: "结果 2 * 3 = 6，2**10 = 1024，检查 *.go、*.ts、**/*.tmp、src/**/dist、user_profile_id 与 #42 (C#)",
		},
		{
			name: "underscore emphasis and html br and backslash escapes",
			in:   "这是 __重要__ 与 _斜体_<br/>以及 foo\\_bar 和 \\*星号",
			want: "这是 重要 与 斜体 以及 foo_bar 和 *星号",
		},
		{
			name: "bold adjacent to slash path",
			in:   "**注意：**/etc/hosts 和 **/var/log/app.log**",
			want: "注意：/etc/hosts 和 /var/log/app.log",
		},
		{
			name: "italic wrapping a glob",
			in:   "*注：请检查 *.go 文件*",
			want: "注：请检查 *.go 文件",
		},
		{
			name: "table row preserves escaped pipe and inline code pipe",
			in:   "| 表达式 | 说明 |\n| --- | --- |\n| `a | b` | A \\| B |",
			want: "表达式 说明 a | b A | B",
		},
		{
			name: "empty and whitespace only",
			in:   "  \n\t  \n---",
			want: "",
		},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			got := StripMarkdownForNotification(tc.in)
			if got != tc.want {
				t.Fatalf("StripMarkdownForNotification(%q)\n got: %q\nwant: %q", tc.in, got, tc.want)
			}
			// Idempotence check: running a second time on already-clean text must be stable
			// (except escaped literal \* which becomes literal *).
			if tc.name != "underscore emphasis and html br and backslash escapes" {
				if again := StripMarkdownForNotification(got); again != got {
					t.Fatalf("not idempotent:\nfirst: %q\nagain: %q", got, again)
				}
			}
		})
	}
}

func TestFormatNotificationTextTruncatesAfterStripping(t *testing.T) {
	// Markdown wrappers must not consume the rune budget before truncation.
	raw := "**一二三四五** [六七八九十](https://example.com/very/long/url/that/would/otherwise/truncate/content)"
	got := FormatNotificationText(raw, 12)
	want := "一二三四五 六七八九十"
	if got != want {
		t.Fatalf("got %q, want %q", got, want)
	}

	truncated := FormatNotificationText("**一二三四五** 六七八九十十一", 8)
	if truncated != "一二三四五 六七…" {
		t.Fatalf("got %q, want %q", truncated, "一二三四五 六七…")
	}
}

func TestFormatAndStripNotificationTextBoundedOnHugePathologicalInput(t *testing.T) {
	chunk := "**标题** *unclosed_star `unclosed_tick [unclosed_bracket (unclosed_paren _unclosed_under "
	huge := strings.Repeat(chunk, 3000) // >240 KB single-line pathological input
	short := FormatNotificationText(huge, 90)
	if short == "" {
		t.Fatal("expected non-empty formatted notification preview")
	}
	if len([]rune(short)) > 91 {
		t.Fatalf("expected <= 91 runes including ellipsis, got %d", len([]rune(short)))
	}
	stripped := StripMarkdownForNotification(huge)
	if !strings.HasPrefix(stripped, "标题") {
		t.Fatalf("expected leading bold stripped cleanly, got prefix %q", stripped[:min(20, len(stripped))])
	}
}
