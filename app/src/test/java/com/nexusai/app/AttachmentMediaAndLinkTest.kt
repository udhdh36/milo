package com.nexusai.app

import com.nexusai.app.model.AttachmentKind
import com.nexusai.app.model.AttachmentUploadStatus
import com.nexusai.app.model.BotChatBubble
import com.nexusai.app.model.BotConvKind
import com.nexusai.app.model.BotConversation
import com.nexusai.app.model.ChatMessage
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.ComposerAttachment
import com.nexusai.app.runtime.MiloWireCodec
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.chat.ChatMarkdownRenderer
import com.nexusai.app.ui.chat.MdBlock
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentMediaAndLinkTest {

    @Test
    fun normalizeLinkUrlHandlesSchemesDomainsAttachmentsAndBlocksUnsafe() {
        assertEquals("https://www.example.com/docs", ChatMarkdownRenderer.normalizeLinkUrl("www.example.com/docs"))
        assertEquals("https://docs.kotlinlang.org/api", ChatMarkdownRenderer.normalizeLinkUrl("docs.kotlinlang.org/api"))
        assertEquals("https://example.com/Path", ChatMarkdownRenderer.normalizeLinkUrl("HTTPS://example.com/Path"))
        assertEquals(
            "https://en.wikipedia.org/wiki/Kotlin_(programming_language)",
            ChatMarkdownRenderer.normalizeLinkUrl("<https://en.wikipedia.org/wiki/Kotlin_(programming_language)>"),
        )
        assertEquals("mailto:dev@example.com", ChatMarkdownRenderer.normalizeLinkUrl("MAILTO:dev@example.com"))
        assertEquals(
            "/v1/attachments/up_demo.png?v=1",
            ChatMarkdownRenderer.normalizeLinkUrl("https://127.0.0.1:8787/v1/attachments/up_demo.png?v=1"),
        )
        assertEquals("/v1/attachments/up_chart.png", ChatMarkdownRenderer.normalizeLinkUrl("/v1/attachments/up_chart.png"))

        // Unsafe schemes & source file names must be rejected
        assertNull(ChatMarkdownRenderer.normalizeLinkUrl("javascript:alert(1)"))
        assertNull(ChatMarkdownRenderer.normalizeLinkUrl("vbscript:msgbox(1)"))
        assertNull(ChatMarkdownRenderer.normalizeLinkUrl("data:text/html,<h1>x</h1>"))
        assertNull(ChatMarkdownRenderer.normalizeLinkUrl("MainActivity.kt"))
        assertNull(ChatMarkdownRenderer.normalizeLinkUrl("AppStore.swift"))
    }

    @Test
    fun autolinkAndExtractMarkdownLinksHandleBareUrlsBalancedParensTitlesAndCode() {
        val md = """
            请查看 https://en.wikipedia.org/wiki/Kotlin_(programming_language)，以及 www.example.com/test。
            保留行内代码 `https://ignored.example.com/raw` 不变。
            参考 [官方文档](https://kotlinlang.org/docs/home.html "Kotlin Docs") 和 <https://android.com>。
        """.trimIndent()

        val autolinked = ChatMarkdownRenderer.autolinkBareUrls(md)
        assertTrue(autolinked.contains("[https://en.wikipedia.org/wiki/Kotlin_(programming_language)](https://en.wikipedia.org/wiki/Kotlin_(programming_language))"))
        assertTrue(autolinked.contains("[www.example.com/test](https://www.example.com/test)"))
        assertTrue(autolinked.contains("`https://ignored.example.com/raw`"))
        assertFalse(autolinked.contains("[https://ignored.example.com/raw]("))

        val links = ChatMarkdownRenderer.extractMarkdownLinks(md)
        val urls = links.map { it.second }
        assertTrue(urls.contains("https://en.wikipedia.org/wiki/Kotlin_(programming_language)"))
        assertTrue(urls.contains("https://www.example.com/test"))
        assertTrue(urls.contains("https://kotlinlang.org/docs/home.html"))
        assertTrue(urls.contains("https://android.com"))
        assertFalse(urls.contains("https://ignored.example.com/raw"))
    }

    @Test
    fun tokenizeBlocksExtractsMediaInsideListItems() {
        val md = """
            生成了以下结果：
            - ![性能图表](/v1/attachments/up_perf.png)
            1. ![演示视频](/v1/attachments/up_demo.mp4)
        """.trimIndent()
        val blocks = ChatMarkdownRenderer.tokenizeBlocks(md)
        val mediaBlocks = blocks.filterIsInstance<MdBlock.MediaBlock>()
        assertEquals(2, mediaBlocks.size)
        assertEquals("/v1/attachments/up_perf.png", mediaBlocks[0].url)
        assertEquals("性能图表", mediaBlocks[0].alt)
        assertEquals("/v1/attachments/up_demo.mp4", mediaBlocks[1].url)
    }

    @Test
    fun composerAttachmentProgressLabelsAndInferredExtension() {
        val uploading = ComposerAttachment(
            id = "att_u1",
            kind = AttachmentKind.VIDEO,
            name = "clip",
            remotePath = "/v1/attachments/up_clip.mp4?token=1",
            mimeType = "video/mp4",
            sizeBytes = 2L * 1024L * 1024L,
            uploadStatus = AttachmentUploadStatus.UPLOADING,
            uploadProgress = 0.5f,
            uploadedBytes = 1024L * 1024L,
        )
        assertEquals("MP4", uploading.inferredExtension())
        val progressLabel = uploading.formattedUploadProgressLabel()
        assertNotNull(progressLabel)
        assertTrue(progressLabel!!.contains("50%"))

        val mimeOnly = ComposerAttachment(
            id = "att_u2",
            kind = AttachmentKind.IMAGE,
            name = "photo",
            mimeType = "image/jpeg",
            uploadStatus = AttachmentUploadStatus.FAILED,
            uploadError = "网络已断开",
        )
        assertEquals("JPG", mimeOnly.inferredExtension())
        assertEquals("网络已断开", mimeOnly.formattedUploadProgressLabel())
    }

    @Test
    fun wireCodecAndAppStoreApplySessionAndBotAttachmentDeltasWithDeduplication() {
        val sessId = "sess_att_test_${System.nanoTime()}"
        val msgId = "msg_att_test_1"
        val botConvId = "bconv_att_test_${System.nanoTime()}"
        val bubbleId = "bb_att_test_1"

        val sess = ChatSession(
            id = sessId,
            title = "Attachment Delta Test",
            groupLabel = "今天",
            modelName = "Claude 4.6 Opus",
            projectId = null,
            updatedAt = "刚刚",
            messages = mutableListOf(
                ChatMessage(id = msgId, isUser = false, text = "生成中…", timestamp = "刚刚"),
            ),
        )
        val conv = BotConversation(
            id = botConvId,
            botId = "bot_1",
            hostId = "host_1",
            kind = BotConvKind.DIRECT,
            title = "Bot Media Test",
            unreadCount = 0,
            lastTime = "刚刚",
            messages = mutableListOf(
                BotChatBubble(id = bubbleId, isFromUser = false, text = "准备视频…", timestamp = "刚刚"),
            ),
        )
        AppStore.sessions.add(0, sess)
        AppStore.botConversations.add(0, conv)
        try {
            val chatDeltaJson = JSONObject(
                """
                {
                  "rev": 501,
                  "kind": "sessionAttachment",
                  "sessionId": "$sessId",
                  "messageId": "$msgId",
                  "attachment": {
                    "id": "att_s1",
                    "kind": "IMAGE",
                    "name": "result.png",
                    "remotePath": "/v1/attachments/up_result.png",
                    "mimeType": "image/png",
                    "sizeBytes": 4096
                  }
                }
                """.trimIndent(),
            )
            val chatDelta = MiloWireCodec.decodeDelta(chatDeltaJson)
            assertNotNull(chatDelta.attachment)
            AppStore.applyRemoteDelta(chatDelta)
            AppStore.applyRemoteDelta(chatDelta) // duplicate ignored
            val updatedMsg = AppStore.sessions.first { it.id == sessId }.messages.first { it.id == msgId }
            assertEquals(1, updatedMsg.attachments.size)
            assertEquals("/v1/attachments/up_result.png", updatedMsg.attachments[0].remotePath)

            val botDeltaJson = JSONObject(
                """
                {
                  "rev": 502,
                  "kind": "botBubbleAttachment",
                  "botConvId": "$botConvId",
                  "bubbleId": "$bubbleId",
                  "attachment": {
                    "id": "att_b1",
                    "kind": "VIDEO",
                    "name": "demo.mp4",
                    "remotePath": "/v1/attachments/up_demo.mp4",
                    "mimeType": "video/mp4",
                    "sizeBytes": 8192
                  }
                }
                """.trimIndent(),
            )
            val botDelta = MiloWireCodec.decodeDelta(botDeltaJson)
            assertNotNull(botDelta.attachment)
            AppStore.applyRemoteDelta(botDelta)
            AppStore.applyRemoteDelta(botDelta) // duplicate ignored
            val updatedBubble = AppStore.botConversations.first { it.id == botConvId }.messages.first { it.id == bubbleId }
            assertEquals(1, updatedBubble.attachments.size)
            assertEquals("demo.mp4", updatedBubble.attachments[0].name)
        } finally {
            AppStore.sessions.removeAll { it.id == sessId }
            AppStore.botConversations.removeAll { it.id == botConvId }
        }
    }
}
