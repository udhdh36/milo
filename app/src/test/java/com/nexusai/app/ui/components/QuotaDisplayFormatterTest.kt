package com.nexusai.app.ui.components

import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.ResolvedLanguage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class QuotaDisplayFormatterTest {

    @After
    fun restoreLanguage() {
        MiloL10n.setCurrent(ResolvedLanguage.ZH_CN)
    }

    @Test
    fun compactPlanTierStripsProviderPrefixesAndKeepsTierName() {
        MiloL10n.setCurrent(ResolvedLanguage.ZH_CN)
        assertEquals("Pro", QuotaDisplayFormatter.compactPlanTier("Claude", "Claude Pro"))
        assertEquals("Max 20x", QuotaDisplayFormatter.compactPlanTier("Claude", "Claude Max 20x"))
        assertEquals("Plus", QuotaDisplayFormatter.compactPlanTier("ChatGPT", "ChatGPT Plus"))
        assertEquals("Ultra", QuotaDisplayFormatter.compactPlanTier("Antigravity", "Google AI Ultra"))
        assertEquals("Pro", QuotaDisplayFormatter.compactPlanTier("Antigravity", "Google One AI Pro"))
        assertEquals("", QuotaDisplayFormatter.compactPlanTier("Antigravity", "Antigravity"))
        assertEquals("免费", QuotaDisplayFormatter.compactPlanTier("OpenCode", "OpenCode 免费"))
        assertEquals("API", QuotaDisplayFormatter.compactPlanTier("DeepSeek", "API Key 按需"))
        assertEquals("本地", QuotaDisplayFormatter.compactPlanTier("Ollama", "本地 Ollama"))
        assertEquals("Ultra", QuotaDisplayFormatter.compactPlanTier("Antigravity", "Ultra"))

        MiloL10n.setCurrent(ResolvedLanguage.EN)
        assertEquals("Free", QuotaDisplayFormatter.compactPlanTier("OpenCode", "OpenCode 免费"))
        assertEquals("Local", QuotaDisplayFormatter.compactPlanTier("Ollama", "本地 Ollama"))
        assertEquals("Ultra", QuotaDisplayFormatter.compactPlanTier("Antigravity", "Google AI Ultra"))
    }

    @Test
    fun compactWindowLabelSimplifiesVerboseQuotaTitles() {
        MiloL10n.setCurrent(ResolvedLanguage.ZH_CN)
        assertEquals("5 小时", QuotaDisplayFormatter.compactWindowLabel("5h", "5 小时余量"))
        assertEquals("每周", QuotaDisplayFormatter.compactWindowLabel("weekly", "周余量"))
        assertEquals("Gemini 5h", QuotaDisplayFormatter.compactWindowLabel("gemini_5h", "Gemini 5 小时"))
        assertEquals("Gemini 周", QuotaDisplayFormatter.compactWindowLabel("gemini_weekly", "Gemini 周余量"))
        assertEquals("Claude/GPT 周", QuotaDisplayFormatter.compactWindowLabel("3p_weekly", "Claude/GPT 周余量"))
        assertEquals("Opus 周", QuotaDisplayFormatter.compactWindowLabel("opus_weekly", "Opus 周余量"))

        MiloL10n.setCurrent(ResolvedLanguage.EN)
        assertEquals("5h", QuotaDisplayFormatter.compactWindowLabel("5h", "5 小时"))
        assertEquals("Weekly", QuotaDisplayFormatter.compactWindowLabel("weekly", "每周"))
        assertEquals("Gemini 5h", QuotaDisplayFormatter.compactWindowLabel("gemini_5h", "Gemini 5h"))
        assertEquals("Gemini Weekly", QuotaDisplayFormatter.compactWindowLabel("gemini_weekly", "Gemini 周"))
        assertEquals("Claude/GPT Weekly", QuotaDisplayFormatter.compactWindowLabel("3p_weekly", "Claude/GPT 周"))
    }

    @Test
    fun compactResetCountdownEliminatesResettingSoonAndFormatsExactTime() {
        MiloL10n.setCurrent(ResolvedLanguage.ZH_CN)
        assertEquals("", QuotaDisplayFormatter.compactResetCountdown("即将重置"))
        assertEquals("", QuotaDisplayFormatter.compactResetCountdown("Resetting soon"))
        assertEquals("", QuotaDisplayFormatter.compactResetCountdown("待刷新"))
        assertEquals("", QuotaDisplayFormatter.compactResetCountdown("Pending Refresh"))
        assertEquals("", QuotaDisplayFormatter.compactResetCountdown(""))

        assertEquals("42s", QuotaDisplayFormatter.compactResetCountdown("42s"))
        assertEquals("15m", QuotaDisplayFormatter.compactResetCountdown("15 分钟后重置"))
        assertEquals("9h 2m", QuotaDisplayFormatter.compactResetCountdown("9 小时 2 分后重置"))
        assertEquals("2h 59m", QuotaDisplayFormatter.compactResetCountdown("2小时59分后重置"))
        assertEquals("6d 16h", QuotaDisplayFormatter.compactResetCountdown("6 天 16 小时后重置"))
        assertEquals("5d", QuotaDisplayFormatter.compactResetCountdown("5 天后重置"))
        assertEquals("4d 14h", QuotaDisplayFormatter.compactResetCountdown("Resets in 4d 14h"))
        assertEquals("2h 19m", QuotaDisplayFormatter.compactResetCountdown("2h 19m"))
    }
}
