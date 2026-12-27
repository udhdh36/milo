package com.nexusai.app

import com.nexusai.app.model.ChatMessage
import com.nexusai.app.model.ChatSession
import com.nexusai.app.runtime.MiloWireCodec
import com.nexusai.app.state.AppStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class BackendAuditTest {
    @Test fun preserveSummaryAndLockedChildOnRemoteDelete() {
        val sid = "audit_locked"
        val summary = ChatMessage(id = "summary", isUser = false, text = "summary", timestamp = "now")
        val session = ChatSession(
            id = sid, title = "Audit", groupLabel = "今天", projectId = null, modelName = "test",
            updatedAt = "now", messages = mutableListOf(summary), parentSessionId = "audit_parent",
        )
        AppStore.sessions.add(0, session)
        try {
            assertEquals(false, AppStore.regenerateAssistantMessage(sid, summary.id))
            assertEquals("summary", session.messages.single().text)
            AppStore.sessions[0] = session.copy(isLocked = true)
            val delete = JSONObject().put("rev", 5).put("kind", "sessionDelete").put("deletedSessionId", "audit_parent")
            AppStore.applyRemoteDelta(MiloWireCodec.decodeDelta(delete))
            val child = AppStore.sessions.first { it.id == sid }
            assertEquals(null, child.parentSessionId)
            assertEquals(true, child.isLocked)
            assertEquals("summary", child.messages.single().text)
        } finally {
            AppStore.sessions.removeAll { it.id == sid }
        }
    }

    @Test fun pinAfterStreamingUsesDaemonSequence() {
        val sid = "audit_s"
        val session = ChatSession(
            id = sid, title = "Audit", groupLabel = "今天", projectId = null,
            modelName = "test", updatedAt = "刚刚", messageSeq = 9, isRunning = true,
            messages = mutableListOf(ChatMessage(id = "a", isUser = false, text = "", timestamp = "刚刚")),
        )
        val prev = AppStore.remoteRpcObserverForTest
        AppStore.sessions.add(0, session)
        try {
            listOf("a","n","s").forEachIndexed { index, text ->
                val d = JSONObject().put("rev", index + 1).put("kind","messageChunk")
                    .put("sessionId", sid).put("messageId", "a").put("textAppend", text)
                AppStore.applyRemoteDelta(MiloWireCodec.decodeDelta(d))
            }
            val final = session.copy(isRunning = false, messageSeq = 10,
                messages = mutableListOf(ChatMessage(id = "a", isUser = false, text = "ans", timestamp = "刚刚")))
            val update = JSONObject().put("rev", 4).put("kind", "sessionUpsert")
                .put("session", MiloWireCodec.encodeSession(final))
            AppStore.applyRemoteDelta(MiloWireCodec.decodeDelta(update))
            var sent: JSONObject? = null
            AppStore.remoteRpcObserverForTest = { method, data -> if (method == "session.upsert") sent = data }
            AppStore.toggleSessionPinned(sid)
            assertEquals("ans", sent!!.getJSONArray("messages").getJSONObject(0).getString("text"))
            assertEquals("session.upsert should use the daemon version", 10, sent!!.getInt("messageSeq"))
        } finally {
            AppStore.remoteRpcObserverForTest = prev
            AppStore.sessions.removeAll { it.id == sid }
        }
    }
}
