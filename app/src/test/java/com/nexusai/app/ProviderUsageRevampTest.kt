package com.nexusai.app

import com.nexusai.app.model.ProviderSubscriptionState
import com.nexusai.app.model.UsageStatsPeriod
import com.nexusai.app.runtime.MiloWireCodec
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.components.QuotaDisplayFormatter
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderUsageRevampTest {

    @Test
    fun decodeSubscriptionParsesUsageStatsVersionAndAuthMetadata() {
        val raw = JSONObject(
            """
            {
              "provider": "OpenCode",
              "cliLabel": "opencode (1.18.21)",
              "planLabel": "免费",
              "windowRemainingPercent": 100,
              "windowResetLabel": "本月 2.36M Tokens",
              "isEnabled": true,
              "installed": true,
              "authenticated": true,
              "hasQuotaWindow": false,
              "versionLabel": "1.18.21",
              "cliDisplayName": "OpenCode",
              "latestVersion": "1.19.6",
              "updateStatus": "available",
              "authMode": "本地 CLI",
              "usageStats": {
                "today": {"tokens": 12000, "costUsd": 0.0},
                "week": {"tokens": 350000, "costUsd": 0.0},
                "month": {"tokens": 2360000, "costUsd": 0.0},
                "total": {"tokens": 5800000, "costUsd": 0.0}
              }
            }
            """.trimIndent(),
        )
        val decoded = MiloWireCodec.decodeSubscription(raw)
        assertEquals("OpenCode", decoded.provider)
        assertEquals("1.18.21", decoded.versionLabel)
        assertEquals("1.19.6", decoded.latestVersion)
        assertEquals("available", decoded.updateStatus)
        assertEquals("OpenCode", decoded.cliDisplayName)
        assertEquals("本地 CLI", decoded.authMode)
        assertNotNull(decoded.usageStats)
        assertEquals(2_360_000L, decoded.usageStats!!.metrics(UsageStatsPeriod.MONTH).tokens)
        assertEquals(5_800_000L, decoded.usageStats!!.metrics(UsageStatsPeriod.TOTAL).tokens)
    }

    @Test
    fun compactTokensAndCostFormattersMatchReferenceUI() {
        assertEquals("0", QuotaDisplayFormatter.compactTokens(0L))
        assertEquals("24.5K", QuotaDisplayFormatter.compactTokens(24_500L))
        assertEquals("2.36M", QuotaDisplayFormatter.compactTokens(2_360_000L))
        assertEquals("12.84M", QuotaDisplayFormatter.compactTokens(12_840_000L))
        assertEquals("$0.00", QuotaDisplayFormatter.compactCostUSD(0.0))
        assertEquals("$3.26", QuotaDisplayFormatter.compactCostUSD(3.26))
    }

    @Test
    fun toggleProviderSubscriptionBlocksUnauthenticatedChannel() {
        val prev = AppStore.providerSubscriptions.toList()
        try {
            AppStore.providerSubscriptions.clear()
            AppStore.providerSubscriptions.add(
                ProviderSubscriptionState(
                    provider = "Claude",
                    cliLabel = "claude",
                    planLabel = "Pro",
                    windowRemainingPercent = 90,
                    windowResetLabel = "3h",
                    isEnabled = true,
                    authenticated = true,
                    hasQuotaWindow = true,
                ),
            )
            AppStore.providerSubscriptions.add(
                ProviderSubscriptionState(
                    provider = "DeepSeek",
                    cliLabel = "DeepSeek API",
                    planLabel = "API",
                    windowRemainingPercent = 0,
                    windowResetLabel = "未连接 API",
                    isEnabled = false,
                    authenticated = false,
                    hasQuotaWindow = false,
                ),
            )

            // Cannot turn on an unconnected API provider
            assertFalse(AppStore.toggleProviderSubscription("DeepSeek"))
            assertFalse(AppStore.providerSubscriptions.first { it.provider == "DeepSeek" }.isEnabled)
            // Cannot turn off the last enabled provider
            assertTrue(AppStore.toggleProviderSubscription("Claude"))
        } finally {
            AppStore.providerSubscriptions.clear()
            AppStore.providerSubscriptions.addAll(prev)
        }
    }
}
