package com.nexusai.app

import com.nexusai.app.model.*
import com.nexusai.app.runtime.*
import com.nexusai.app.state.AppStore
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ChatStreamRegressionTest {
    @Test
    fun errorFramesAndNullContentAreNotSuccessfulTokens() {
        assertTrue(runCatching { parseDirectStreamEvent("""{"error":{"message":"failed"}}""") }.isFailure)
        assertTrue(runCatching { parseDirectStreamEvent("""{"error":"rate_limit"}""") }.isFailure)
        assertTrue(runCatching { parseDirectStreamEvent("""{"type":"error"}""") }.isFailure)
        val event = parseDirectStreamEvent("""{"content":null,"error":null,"thinking":"  "}""")!!
        assertEquals("", event.streamText("content"))
        assertEquals("  ", event.streamText("thinking"))
        assertNotNull(parseDirectStreamEvent("""{"error":"","choices":[]}"""))
        assertNotNull(parseDirectStreamEvent("""{"error":false,"choices":[]}"""))
        assertNotNull(parseDirectStreamEvent("""{"error":{},"choices":[]}"""))
    }

    @Test
    fun mainThreadBotChunksAreNotDroppedWhenViewingSideChat() {
        val conv = AppStore.botConversations.first()
        val prevSide = conv.activeSideChatId
        val scId = "sc_stream_regression"
        val mainBid = "main_stream_regression"
        val sideChat = BotSideChat(id = scId, title = "Side", messages = mutableListOf())
        conv.messages.add(BotChatBubble(id = mainBid, isFromUser = false, text = "hi", timestamp = ""))
        conv.sideChats.add(sideChat)
        conv.activeSideChatId = scId
        MiloRemoteClient.clearInMemorySessionForTests()
        AppStore.installRemoteSyncListener()
        try {
            val delta = JSONObject()
                .put("kind", "botBubbleChunk")
                .put("botConvId", conv.id)
                .put("bubbleId", mainBid)
                .put("textAppend", " there")
            MiloRemoteClient.applySyncEnvelope(JSONObject().put("type", "sync.delta").put("delta", delta))
            assertEquals("hi there", conv.messages.first { it.id == mainBid }.text)
        } finally {
            conv.activeSideChatId = prevSide
            conv.sideChats.removeAll { it.id == scId }
            conv.messages.removeAll { it.id == mainBid }
            MiloRemoteClient.clearInMemorySessionForTests()
        }
    }

    @Test
    fun replacementSurvivesRemoteCoalescing() {
        val session = AppStore.sessions.first()
        val conv = AppStore.botConversations.first()
        val mid = "chat_stream_regression"
        val bid = "bot_stream_regression"
        MiloRemoteClient.clearInMemorySessionForTests()
        AppStore.installRemoteSyncListener()
        session.messages.add(ChatMessage(id = mid, isUser = false, text = "", timestamp = ""))
        conv.messages.add(BotChatBubble(id = bid, isFromUser = false, text = "", timestamp = ""))
        try {
            for (kind in listOf("thinkingChunk", "botThinkingChunk")) {
                val delta = JSONObject().put("kind", kind).put("sessionId", session.id).put("messageId", mid)
                    .put("botConvId", conv.id).put("bubbleId", bid).put("textAppend", "discard").put("textReplace", "correct")
                val frame = JSONObject().put("type", "sync.delta").put("delta", delta)
                MiloRemoteClient.applySyncEnvelope(frame)
                delta.remove("textReplace")
                delta.put("textAppend", " +")
                MiloRemoteClient.applySyncEnvelope(frame)
            }
            assertEquals("correct +", session.messages.first { it.id == mid }.thinkingText)
            assertEquals("correct +", conv.messages.first { it.id == bid }.thinkingText)
        } finally {
            session.messages.removeAll { it.id == mid }
            conv.messages.removeAll { it.id == bid }
            MiloRemoteClient.clearInMemorySessionForTests()
        }
    }

    @Test
    fun stoppingAndRestartingInvalidatesOlderRequestsAndInterruptsEveryPendingBot() {
        val session = AppStore.sessions.first()
        val conv = AppStore.botConversations.first()
        val initial = conv.runState
        val replies = (1..2).map { BotChatBubble(id = "pending-$it", isFromUser = false, text = "", timestamp = "",
            deliveryStatus = BotDeliveryStatus.REPLYING) }.toMutableList()
        try {
            AppStore.sessions[0] = session.copy(isRunning = true, activeMessageId = "test")
            val old = AppStore.beginDirectStream(session.id)
            val fresh = AppStore.beginDirectStream(session.id)
            assertTrue(old.cancelled)
            assertFalse(fresh.cancelled)
            assertTrue(AppStore.stopSessionGeneration(session.id))
            assertTrue(fresh.cancelled)
            conv.runState = BotRunState.RUNNING
            val group = AppStore.beginDirectStream(conv.id, replies)
            assertTrue(AppStore.stopBotConversationRun(conv.id))
            assertTrue(group.cancelled)
            assertTrue(replies.take(2).all { it.deliveryStatus == BotDeliveryStatus.INTERRUPTED })
            assertTrue(replies.last().isContextResetMarker)
        } finally {
            AppStore.sessions[0] = session
            conv.runState = initial
        }
    }
}
