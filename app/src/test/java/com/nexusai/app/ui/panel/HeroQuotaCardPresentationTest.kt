package com.nexusai.app.ui.panel

import com.nexusai.app.model.ProviderSubscriptionState
import com.nexusai.app.model.QuotaSnapshot
import com.nexusai.app.model.QuotaWindowItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HeroQuotaCardPresentationTest {

    @Test
    fun multiWindowedSubscriptionsEliminateDuplicateLabelsAndProvideStructuredRows() {
        val quota = QuotaSnapshot(
            planName = "Claude Pro · ChatGPT Plus · Google AI Ultra",
            remainingPercent = 86,
            fastRequestsRemaining = 4,
            fastRequestsTotal = 4,
            tokenBalanceLabel = "540.6K",
            drawingCredits = 0,
            resetCountdown = "Claude 84% · ChatGPT 82% · Antigravity 93%",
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
            ),
            ProviderSubscriptionState(
                provider = "ChatGPT",
                cliLabel = "codex",
                planLabel = "ChatGPT Plus",
                windowRemainingPercent = 82,
                windowResetLabel = "5h 余 82%",
                isEnabled = true,
                authenticated = true,
                hasQuotaWindow = true,
            ),
            ProviderSubscriptionState(
                provider = "Antigravity",
                cliLabel = "agy",
                planLabel = "Google AI Ultra",
                windowRemainingPercent = 93,
                windowResetLabel = "周余 93%",
                isEnabled = true,
                authenticated = true,
                hasQuotaWindow = true,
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
        assertEquals("订阅详情", pres.headerBadge)
        assertEquals(86, pres.remainingPercent)
        assertEquals("3 项订阅均值", pres.subtitle)
        assertEquals(3, pres.providerRows.size)
        assertEquals(HeroQuotaProviderRow("Claude", "Pro", 84), pres.providerRows[0])
        assertEquals(HeroQuotaProviderRow("ChatGPT", "Plus", 82), pres.providerRows[1])
        assertEquals(HeroQuotaProviderRow("Antigravity", "Google AI Ultra", 93), pres.providerRows[2])
    }

    @Test
    fun singleWindowedSubscriptionShowsPlanBadgeAndBottleneckResetCountdown() {
        val quota = QuotaSnapshot(
            planName = "Claude Pro",
            remainingPercent = 84,
            fastRequestsRemaining = 1,
            fastRequestsTotal = 1,
            tokenBalanceLabel = "12.3K",
            drawingCredits = 0,
            resetCountdown = "Claude 84%",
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
        assertEquals("Claude Pro", pres.headerBadge)
        assertEquals("2 小时后重置", pres.subtitle)
        assertTrue(pres.providerRows.isEmpty())
    }

    @Test
    fun legacyCachedMultiProviderStringsStillRenderWithoutDuplication() {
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
        assertEquals("订阅详情", pres.headerBadge)
        assertEquals("3 项订阅均值", pres.subtitle)
        assertEquals(
            listOf(
                HeroQuotaProviderRow("Claude", "Pro", 84),
                HeroQuotaProviderRow("ChatGPT", "Plus", 82),
                HeroQuotaProviderRow("Antigravity", "Google AI Ultra", 93),
            ),
            pres.providerRows,
        )
    }

    @Test
    fun compactSubscriptionTierStripsRedundantProviderPrefix() {
        assertEquals("Pro", compactSubscriptionTier("Claude", "Claude Pro"))
        assertEquals("Plus", compactSubscriptionTier("ChatGPT", "ChatGPT Plus"))
        assertEquals("Google AI Ultra", compactSubscriptionTier("Antigravity", "Google AI Ultra"))
        assertEquals("", compactSubscriptionTier("Antigravity", "Antigravity"))
        assertEquals("", compactSubscriptionTier("DeepSeek", "未登录"))
    }
}
