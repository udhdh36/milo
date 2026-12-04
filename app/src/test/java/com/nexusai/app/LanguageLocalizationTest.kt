package com.nexusai.app

import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.ResolvedLanguage
import com.nexusai.app.core.SessionTimeFormatter
import com.nexusai.app.model.AppLanguage
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.MidTurnSendMode
import com.nexusai.app.model.ModelPermission
import com.nexusai.app.model.SettingsRoute
import com.nexusai.app.model.ThemeMode
import com.nexusai.app.runtime.MiloWireCodec
import com.nexusai.app.state.AppStore
import com.nexusai.app.state.ChatPersistence
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale

class LanguageLocalizationTest {

    @After
    fun resetLanguage() {
        AppStore.syncSystemLanguage(Locale.SIMPLIFIED_CHINESE)
        AppStore.setAppLanguage(AppLanguage.ZH_CN)
        MiloL10n.setCurrent(ResolvedLanguage.ZH_CN)
    }

    @Test
    fun languageDetectionResolutionAndEnumLabelsSwitchDynamically() {
        assertEquals(ResolvedLanguage.EN, MiloL10n.detectSystemLanguage(Locale.US))
        assertEquals(ResolvedLanguage.ZH_CN, MiloL10n.detectSystemLanguage(Locale.SIMPLIFIED_CHINESE))
        assertEquals(ResolvedLanguage.EN, MiloL10n.detectSystemLanguage(Locale.FRENCH))

        // Default Chinese
        AppStore.setAppLanguage(AppLanguage.ZH_CN)
        assertFalse(MiloL10n.isEnglish)
        assertEquals("设置", SettingsRoute.ROOT.title)
        assertEquals("语言", SettingsRoute.LANGUAGE.title)
        assertEquals("跟随系统", ThemeMode.SYSTEM.label)
        assertEquals("自动编辑", ModelPermission.AUTO_EDIT.label)
        assertEquals("加入队列", MidTurnSendMode.QUEUE.label)

        // Switch to English
        AppStore.setAppLanguage(AppLanguage.EN)
        assertTrue(MiloL10n.isEnglish)
        assertEquals("Settings", SettingsRoute.ROOT.title)
        assertEquals("Language", SettingsRoute.LANGUAGE.title)
        assertEquals("Follow System", ThemeMode.SYSTEM.label)
        assertEquals("Auto Edit", ModelPermission.AUTO_EDIT.label)
        assertEquals("Queue", MidTurnSendMode.QUEUE.label)
        assertEquals("Chat", MiloL10n.localize("会话"))
        assertEquals("Panel", MiloL10n.localize("面板"))
        assertEquals("Resets in 2h 30m", MiloL10n.localize("2 小时 30 分后重置"))
        assertEquals("Blocked: ls", MiloL10n.localize("已拦截：ls"))

        // Host transport, quota windows, usage notes, panel cards, daemon plugins & bot presence
        assertEquals("1ms · USB Direct", MiloL10n.localize("1ms · USB 直连"))
        assertEquals("Connecting · SSH Tunnel", MiloL10n.localize("连接中 · SSH 隧道"))
        assertEquals("Instant Switch · 1ms", MiloL10n.localize("秒切就绪 · 1ms"))
        assertEquals("5h Remaining", MiloL10n.localize("5 小时余量"))
        assertEquals("Weekly Remaining", MiloL10n.localize("周余量"))
        assertEquals("Gemini 5h", MiloL10n.localize("Gemini 5 小时"))
        assertEquals("Gemini Weekly", MiloL10n.localize("Gemini 周余量"))
        assertEquals("Claude/GPT Weekly", MiloL10n.localize("Claude/GPT 周余量"))
        assertEquals("OpenCode Free", MiloL10n.localize("OpenCode 免费"))
        assertEquals(
            "OpenCode Free · In 225.2K / Out 1.7K",
            MiloL10n.localize("OpenCode 免费按需 · 输入 225.2K / 输出 1.7K"),
        )
        assertEquals("API Key On-Demand", MiloL10n.localize("API Key 按需"))
        assertEquals("Balance $42.80", MiloL10n.localize("账户余额 $42.80"))
        assertEquals("Ollama (3 local models)", MiloL10n.localize("Ollama (3 个本地模型)"))
        assertEquals(
            "5h 99% (Resets in 3h 3m) · Weekly 98%",
            MiloL10n.localize("5h 余 99% (3 小时 3 分后重置) · 周余 98%"),
        )
        assertEquals("Long-press to pin · Instant studio", MiloL10n.localize("长按拖入底栏 · 即时创作"))
        assertEquals("GitHub Connector", MiloL10n.localize("GitHub 连接器"))
        assertEquals(
            "Link repo PRs, issues, and CI status",
            MiloL10n.localize("关联仓库 PR、Issues 与 CI 状态"),
        )
        assertEquals(
            "Mount local or remote MCP tools",
            MiloL10n.localize("挂载本地或远程 Model Context Protocol 工具"),
        )
        assertEquals("MacBook Pro · Ready", MiloL10n.localize("MacBook Pro · 就绪"))
        assertEquals("3 bots thinking…", MiloL10n.localize("3 位队友正在思考…"))
        assertEquals("Architect, Chief of Staff thinking…", MiloL10n.localize("Architect、Chief of Staff 正在思考…"))
        assertEquals("Architect is typing…", MiloL10n.localize("Architect 正在输入…"))
        assertEquals("Architect is thinking…", MiloL10n.localize("Architect 正在思考…"))

        // SessionTimeFormatter respects English
        val now = 1_796_021_154_238L
        assertEquals("Just now", SessionTimeFormatter.formatEpochForSidebar(now - 10_000L, nowMs = now))
        assertEquals("5m ago", SessionTimeFormatter.formatEpochForSidebar(now - 5 * 60_000L, nowMs = now))
        val dummySession = ChatSession(
            id = "s_lang",
            title = "Test",
            projectId = null,
            groupLabel = "今天",
            modelName = "Claude",
            updatedAt = "进行中",
            messages = mutableListOf(),
        )
        assertEquals("Running", SessionTimeFormatter.formatSessionSidebarTime(dummySession, isRunning = true, nowMs = now))

        // System mode follows system locale
        AppStore.syncSystemLanguage(Locale.US)
        AppStore.setAppLanguage(AppLanguage.SYSTEM)
        assertEquals(ResolvedLanguage.EN, AppStore.effectiveLanguage)
        AppStore.syncSystemLanguage(Locale.SIMPLIFIED_CHINESE)
        assertEquals(ResolvedLanguage.ZH_CN, AppStore.effectiveLanguage)
    }

    @Test
    fun chatPersistenceRoundTripsAppLanguageAndWireCodecDecodesAppLanguage() {
        AppStore.setAppLanguage(AppLanguage.EN)
        val snap = ChatPersistence.captureCurrentSnapshot()
        assertEquals(AppLanguage.EN, snap.appLanguage)

        val baos = ByteArrayOutputStream()
        ChatPersistence.saveToStream(baos, snap)
        val loaded = ChatPersistence.loadFromStream(ByteArrayInputStream(baos.toByteArray()))
        assertNotNull(loaded)
        assertEquals(AppLanguage.EN, loaded!!.appLanguage)

        // Wire codec parses appLanguage from daemon delta/snapshot
        val deltaJson = JSONObject().apply {
            put("rev", 42)
            put("kind", "settingsUpdate")
            put(
                "settings",
                JSONObject().apply {
                    put("defaultWorkspaceIsolation", "WORKTREE")
                    put("defaultProjectsRootPath", "~/Workspace")
                    put("worktreeLocationMode", "CENTRAL_CACHE")
                    put("defaultBranchPrefix", "feat/")
                    put("autoInitGitOnCreate", true)
                    put("autoPullBeforeWorktree", true)
                    put("midTurnSendMode", "QUEUE")
                    put("appLanguage", "EN")
                },
            )
        }
        val decoded = MiloWireCodec.decodeDelta(deltaJson)
        assertEquals("EN", decoded.settings?.appLanguage)
    }
}
