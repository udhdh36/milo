package com.nexusai.app

import com.nexusai.app.core.NotificationTextSanitizer
import com.nexusai.app.runtime.MiloStreamService
import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationTextSanitizerTest {

    @Test
    fun stripsMarkdownForNotificationAndPreservesCodeMathGlobs() {
        val cases = listOf(
            "收到，这是截至 **台北时间今天(12月3日) 16:50** 的全员进度汇总：\n\n### 📋 各模块进展\n- **后端**：已完成" to
                "收到，这是截至 台北时间今天(12月3日) 16:50 的全员进度汇总： 📋 各模块进展 后端：已完成",
            "收到，这是截至 **台北时间今天(12月3日) 16:50** 的全员进度汇总：   ### 📋 ..." to
                "收到，这是截至 台北时间今天(12月3日) 16:50 的全员进度汇总： 📋 ...",
            "***紧急*** 与 **外层 *内层*** 与 *外层 **内层*** 与 **foo****bar**" to
                "紧急 与 外层 内层 与 外层 内层 与 foobar",
            "> ## **今日汇报** ##\n---\n- [x] **任务A**\n* *任务B*\n1. ~~旧步骤~~ 新步骤\n| 成员 | 状态 |\n| --- | :---: |\n| Alice | **完成** |" to
                "今日汇报 任务A 任务B 1. 旧步骤 新步骤 成员 状态 Alice 完成",
            "已修复 `foo_bar` 中的 `2 * 3` 问题：\n```go\nfmt.Println(\"ok\")\n```\n详见 `__init__`" to
                "已修复 foo_bar 中的 2 * 3 问题： fmt.Println(\"ok\") 详见 __init__",
            "查看 [Rust 文档](https://en.wikipedia.org/wiki/Rust_(programming_language) \"Wiki\")、![架构图](/v1/attachments/arch.png)、![](https://example.com/empty.png) 与 [步骤1](已完成)" to
                "查看 Rust 文档、架构图、 与 [步骤1](已完成)",
            "已完成检查，**核心改动包括重构认证模块和详见 [完整周报](https://docs.example.com/rep…" to
                "已完成检查，核心改动包括重构认证模块和详见 完整周报…",
            "结果 2 * 3 = 6，2**10 = 1024，检查 *.go、*.ts、**/*.tmp、src/**/dist、user_profile_id 与 #42 (C#)" to
                "结果 2 * 3 = 6，2**10 = 1024，检查 *.go、*.ts、**/*.tmp、src/**/dist、user_profile_id 与 #42 (C#)",
            "**注意：**/etc/hosts 和 **/var/log/app.log**" to
                "注意：/etc/hosts 和 /var/log/app.log",
            "*注：请检查 *.go 文件*" to
                "注：请检查 *.go 文件",
            "  \n\t  \n---" to "",
        )

        for ((input, expected) in cases) {
            val actual = NotificationTextSanitizer.stripMarkdownForNotification(input)
            assertEquals("Failed for input: $input", expected, actual)
            assertEquals(
                "Sanitizer must be idempotent for: $actual",
                actual,
                NotificationTextSanitizer.stripMarkdownForNotification(actual),
            )
        }

        // Backslash-escaped markdown punctuation and HTML <br/>
        assertEquals(
            "这是 重要 与 斜体 以及 foo_bar 和 *星号",
            NotificationTextSanitizer.stripMarkdownForNotification("这是 __重要__ 与 _斜体_<br/>以及 foo\\_bar 和 \\*星号"),
        )
    }

    @Test
    fun streamServiceAndToastFormattersStripMarkdown() {
        val (title, body) = MiloStreamService.formatAlertContent(
            "**幕僚长** 已回复",
            "收到，这是截至 **台北时间今天(12月3日) 16:50** 的全员进度汇总：   ### 📋 ...",
        )
        assertEquals("幕僚长 已回复", title)
        assertEquals("收到，这是截至 台北时间今天(12月3日) 16:50 的全员进度汇总： 📋 ...", body)

        assertEquals(
            "幕僚长 已回复：收到，这是截至 台北时间今天(12月3日) 16:50 的全员进度汇总",
            NotificationTextSanitizer.formatToastMessage(
                "**幕僚长** 已回复",
                "收到，这是截至 **台北时间今天(12月3日) 16:50** 的全员进度汇总",
            ),
        )
        assertEquals(
            "幕僚长 已回复",
            NotificationTextSanitizer.formatToastMessage("幕僚长 已回复", "   ---\n"),
        )
    }
}
