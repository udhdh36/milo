package com.nexusai.app

import com.nexusai.app.model.BotProcessStep
import com.nexusai.app.ui.chat.executionLogSubtitle
import com.nexusai.app.ui.chat.resolveEffectiveStepStatus
import com.nexusai.app.ui.chat.summarizeToolGroup
import com.nexusai.app.ui.chat.timelineRuns
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.Assert.assertTrue
import java.io.File

class TimelinePreviewTest {
    private val reads = (1..12).map {
        BotProcessStep("读取文件", "", "200ms", "读取完成", status = "completed",
            target = "src/Report$it.kt", toolKind = "read", durationMs = 200)
    }

    @Test fun groupsOnlyConsecutiveCompletedReadsWithoutDroppingOriginalSteps() {
        assertEquals(listOf(0..11), timelineRuns(reads, false))
        assertEquals(12, timelineRuns(reads, true).size)
        assertEquals("已读取 12 个文件", summarizeToolGroup(reads, false))
        val sample = reads.first()
        for (barrier in listOf(
            sample.copy(isWarning = true), sample.copy(status = "failed"),
            sample.copy(status = "approval"), sample.copy(status = "running"),
            sample.copy(toolKind = "edit"), sample.copy(target = ""),
            sample.copy(toolName = "list_dir"),
        )) {
            val steps = reads.toMutableList().apply { set(4, barrier) }
            val runs = timelineRuns(steps, false)
            assertEquals(listOf(0..3, 4..4, 5..11), runs)
            assertEquals(steps, runs.flatMap { steps.slice(it) })
        }
        assertEquals("blocked", resolveEffectiveStepStatus(sample.copy(status = "approval"), true))
    }

    @Test fun primaryAndInlineTimelinesKeepReadableLogActions() {
        for (file in listOf("ToolTimelineComponents", "ReasoningTraceCardView")) {
            val path = File("src/main/java/com/nexusai/app/ui/chat/$file.kt")
            val source = (if (path.exists()) path else File("app", path.path)).readText()
            assertTrue(source.substringAfter("private val headerRow =").substringBefore("\n    }")
                .contains("minimumHeight = dp(44f)"))
            assertTrue(source.substringAfter("private val logLinkTv =").substringBefore("\n    }")
                .contains("minHeight = dp(44f)"))
            assertTrue(source.contains("logLinkTv.setTextColor(palette.textSecondary)"))
        }
    }

    @Test fun logPrioritizesStepCountAndOmitsIncompleteTotals() {
        assertEquals("12 步 · 2.4 秒", executionLogSubtitle(reads))
        assertEquals("13 步", executionLogSubtitle(reads + reads.first().copy(durationMs = 0)))
        assertEquals("13 步", executionLogSubtitle(reads + reads.first().copy(status = "running")))
        assertEquals("思考过程", executionLogSubtitle(emptyList()))
    }

    @Test fun fullLogEntryRemainsVisibleDuringLiveStreamingAndSupportsInlinePreviewTap() {
        fun readUiFile(rel: String): String {
            val p = File("src/main/java/com/nexusai/app/ui/$rel")
            return (if (p.exists()) p else File("app", p.path)).readText()
        }
        val traceSrc = readUiFile("chat/ReasoningTraceCardView.kt")
        val timelineSrc = readUiFile("chat/ToolTimelineComponents.kt")
        val botSrc = readUiFile("bot/BotChatDetailView.kt")

        // 1. Never hide "查看完整日志" behind !isStreaming or !isLive while a task is actively running
        assertTrue(traceSrc.contains("val showLogLink = hasSteps || hasThinking"))
        org.junit.Assert.assertFalse(traceSrc.contains("!isStreaming && (hasSteps || hasThinking)"))
        assertTrue(traceSrc.contains("""L("查看完整日志", "View full log")"""))
        assertTrue(traceSrc.contains("bodyHost.invalidateMeasuredContent()"))

        assertTrue(timelineSrc.contains("val showLog = steps.isNotEmpty()"))
        org.junit.Assert.assertFalse(timelineSrc.contains("!isLive && steps.isNotEmpty()"))
        assertTrue(timelineSrc.contains("""L("查看完整日志", "View full log")"""))
        assertTrue(timelineSrc.contains("onOpenFullLog: (() -> Unit)? = null"))
        assertTrue(timelineSrc.contains("setOnClickListener { onOpenFullLog() }"))

        assertTrue(botSrc.contains("val showBotLog = visibleSteps.isNotEmpty() || trimmedThinking.isNotEmpty()"))
        assertTrue(botSrc.contains("""L("查看完整日志 ▸", "View full log ▸")"""))
    }
}
