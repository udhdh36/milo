package com.nexusai.app.ui.panel

import com.nexusai.app.model.ProviderSubscriptionState
import com.nexusai.app.model.QuotaSnapshot
import com.nexusai.app.model.QuotaWindowItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HeroQuotaCardPresentationTest {

    @Test
    fun multiWindowedSubscriptionsPickWeeklyQuotaRowsWithoutAveragesOrTiers() {
        val quota = QuotaSnapshot(
            planName = "3 个订阅",
            remainingPercent = 50,
            fastRequestsRemaining = 4,
            fastRequestsTotal = 4,
            tokenBalanceLabel = "12.98M",
            drawingCredits = 0,
            resetCountdown = "各模型周余量",
        )
        val subs = listOf(
            ProviderSubscriptionState(
                provider = "Claude",
                cliLabel = "claude",
                planLabel = "Claude Pro",
                windowRemainingPercent = 62,
                windowResetLabel = "5h 余 62%",
                isEnabled = true,
                authenticated = true,
                hasQuotaWindow = true,
                quotaWindows = listOf(
                    QuotaWindowItem(id = "5h", label = "5 小时余量", remainingPercent = 62, resetLabel = "2 小时后重置"),
                    QuotaWindowItem(id = "weekly", label = "周余量", remainingPercent = 88, resetLabel = "5 天后重置"),
                    QuotaWindowItem(id = "opus_weekly", label = "Opus 周余量", remainingPercent = 41, resetLabel = "5 天后重置"),
                ),
            ),
            ProviderSubscriptionState(
                provider = "ChatGPT",
                cliLabel = "codex",
                planLabel = "ChatGPT Plus",
                windowRemainingPercent = 63,
                windowResetLabel = "5h 余 63%",
                isEnabled = true,
                authenticated = true,
                hasQuotaWindow = true,
                quotaWindows = listOf(
                    QuotaWindowItem(id = "5h", label = "5 小时余量", remainingPercent = 63, resetLabel = "3 小时后重置"),
                    QuotaWindowItem(id = "weekly", label = "周余量", remainingPercent = 91, resetLabel = "6 天后重置"),
                ),
            ),
            ProviderSubscriptionState(
                provider = "Antigravity",
                cliLabel = "agy",
                planLabel = "Google AI Ultra",
                windowRemainingPercent = 50,
                windowResetLabel = "Gemini 周余 74%",
                isEnabled = true,
                authenticated = true,
                hasQuotaWindow = true,
                quotaWindows = listOf(
                    QuotaWindowItem(id = "gemini_5h", label = "Gemini 5 小时", remainingPercent = 50, resetLabel = "1 小时后重置"),
                    QuotaWindowItem(id = "gemini_weekly", label = "Gemini 周余量", remainingPercent = 74, resetLabel = "4 天后重置"),
                    QuotaWindowItem(id = "3p_weekly", label = "Claude/GPT 周余量", remainingPercent = 30, resetLabel = "4 天后重置"),
                ),
            ),
            ProviderSubscriptionState(
                provider = "OpenCode",
                cliLabel = "opencode",
                planLabel = "OpenCode 免费",
                windowRemainingPercent = 100,
                windowResetLabel = "无固定上限",
                isEnabled = true,
                authenticated = true,
                hasQuotaWindow = false,
            ),
        )

        val pres = buildHeroQuotaCardPresentation(quota, subs)
        assertEquals(
            listOf(
                HeroQuotaProviderRow("Claude", 88),
                HeroQuotaProviderRow("ChatGPT", 91),
                HeroQuotaProviderRow("Antigravity", 74),
            ),
            pres.providerRows,
        )
        assertEquals("", pres.emptyStateLabel)
    }

    @Test
    fun singleWindowedSubscriptionStillRendersWeeklyRowInsteadOfAggregateNumber() {
        val quota = QuotaSnapshot(
            planName = "Claude Pro",
            remainingPercent = 84,
            fastRequestsRemaining = 1,
            fastRequestsTotal = 1,
            tokenBalanceLabel = "12.3K",
            drawingCredits = 0,
            resetCountdown = "4 天后重置",
        )
        val subs = listOf(
            ProviderSubscriptionState(
                provider = "Claude",
                cliLabel = "claude",
                planLabel = "Claude Pro",
                windowRemainingPercent = 84,
                windowResetLabel = "5h 余 84%",
                isEnabled = true,
                authenticated = true,
                hasQuotaWindow = true,
                quotaWindows = listOf(
                    QuotaWindowItem(id = "5h", label = "5 小时余量", remainingPercent = 84, resetLabel = "2 小时后重置"),
                    QuotaWindowItem(id = "weekly", label = "周余量", remainingPercent = 95, resetLabel = "4 天后重置"),
                ),
            ),
        )

        val pres = buildHeroQuotaCardPresentation(quota, subs)
        assertEquals(listOf(HeroQuotaProviderRow("Claude", 95)), pres.providerRows)
    }

    @Test
    fun resolveWeeklyRemainingPercentFallsBackGracefullyWhenPrimaryWeeklyAbsent() {
        val onlyThirdPartyWeekly = ProviderSubscriptionState(
            provider = "Antigravity",
            cliLabel = "agy",
            planLabel = "Google AI Ultra",
            windowRemainingPercent = 20,
            windowResetLabel = "",
            isEnabled = true,
            authenticated = true,
            hasQuotaWindow = true,
            quotaWindows = listOf(
                QuotaWindowItem(id = "gemini_5h", label = "Gemini 5 小时", remainingPercent = 20, resetLabel = ""),
                QuotaWindowItem(id = "3p_weekly", label = "Claude/GPT 周余量", remainingPercent = 66, resetLabel = ""),
            ),
        )
        assertEquals(66, resolveWeeklyRemainingPercent(onlyThirdPartyWeekly))

        val noWindows = ProviderSubscriptionState(
            provider = "Claude",
            cliLabel = "claude",
            planLabel = "Claude Pro",
            windowRemainingPercent = 73,
            windowResetLabel = "",
            isEnabled = true,
            authenticated = true,
            hasQuotaWindow = true,
            quotaWindows = emptyList(),
        )
        assertEquals(73, resolveWeeklyRemainingPercent(noWindows))
    }

    @Test
    fun legacyCachedMultiProviderStringsStillRenderCleanRows() {
        val legacyQuota = QuotaSnapshot(
            planName = "Claude Pro · ChatGPT Plus · Google AI Ultra",
            remainingPercent = 86,
            fastRequestsRemaining = 4,
            fastRequestsTotal = 4,
            tokenBalanceLabel = "540.6K",
            drawingCredits = 0,
            resetCountdown = "Claude 84% · ChatGPT 82% · Antigravity 93%",
        )

        val pres = buildHeroQuotaCardPresentation(legacyQuota, emptyList())
        assertEquals(
            listOf(
                HeroQuotaProviderRow("Claude", 84),
                HeroQuotaProviderRow("ChatGPT", 82),
                HeroQuotaProviderRow("Antigravity", 93),
            ),
            pres.providerRows,
        )
    }

    @Test
    fun onDemandAndUnconfiguredStatesReturnMinimalEmptyStateLabel() {
        val emptyQuota = QuotaSnapshot(
            planName = "按需通道",
            remainingPercent = 100,
            fastRequestsRemaining = 1,
            fastRequestsTotal = 1,
            tokenBalanceLabel = "0",
            drawingCredits = 0,
            resetCountdown = "无固定时间窗上限",
        )
        val onDemand = listOf(
            ProviderSubscriptionState(
                provider = "DeepSeek",
                cliLabel = "deepseek",
                planLabel = "API Key",
                windowRemainingPercent = 100,
                windowResetLabel = "",
                isEnabled = true,
                authenticated = true,
                hasQuotaWindow = false,
            ),
        )
        val onDemandPres = buildHeroQuotaCardPresentation(emptyQuota, onDemand)
        assertTrue(onDemandPres.providerRows.isEmpty())
        assertEquals("按需通道", onDemandPres.emptyStateLabel)

        val nonePres = buildHeroQuotaCardPresentation(
            emptyQuota.copy(resetCountdown = "请先登录 CLI 或配置 API Key"),
            emptyList(),
        )
        assertTrue(nonePres.providerRows.isEmpty())
        assertEquals("订阅详情", nonePres.emptyStateLabel)
    }
}
