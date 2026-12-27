use crate::i18n::{is_english, localize_dynamic, t};
use chrono::{DateTime, Datelike, Local, TimeZone, Timelike};
use serde::{Deserialize, Deserializer, Serialize};
use std::collections::HashMap;

/// Helper that deserializes `null` or missing JSON fields into `T::default()`.
pub fn de_null_default<'de, D, T>(deserializer: D) -> Result<T, D::Error>
where
    D: Deserializer<'de>,
    T: Default + Deserialize<'de>,
{
    Ok(Option::<T>::deserialize(deserializer)?.unwrap_or_default())
}

// ============================================================================
// Wire Protocol DTOs (exact mirror of daemon/internal/proto/types.go)
// ============================================================================

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct PairedDevice {
    #[serde(default, deserialize_with = "de_null_default")]
    pub device_id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub device_name: String,
    #[serde(default)]
    pub platform: Option<String>,
    #[serde(default)]
    pub os_kind: Option<String>,
    #[serde(default)]
    pub client_pub_key: Option<String>,
    #[serde(default)]
    pub safety_fingerprint: Option<String>,
    #[serde(default)]
    pub transport: Option<String>,
    #[serde(default)]
    pub remote_addr: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub status: String, // APPROVED | PENDING | REVOKED
    #[serde(default)]
    pub approval_code: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub paired_at_ms: i64,
    #[serde(default, deserialize_with = "de_null_default")]
    pub last_seen_at_ms: i64,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct HostInfo {
    #[serde(default, deserialize_with = "de_null_default")]
    pub server_id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub platform: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub os_kind: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub listen_addr: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub port: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub endpoints: Vec<String>,
    #[serde(default)]
    pub relay_url: Option<String>,
    #[serde(default)]
    pub relay_public_key: Option<String>,
    #[serde(default)]
    pub host_public_key: Option<String>,
    #[serde(default)]
    pub pairing_offer_uri: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub tailscale_endpoints: Vec<String>,
    #[serde(default)]
    pub tunnel_url: Option<String>,
    #[serde(default)]
    pub tunnel_status: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub require_device_approval: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub paired_devices: Vec<PairedDevice>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub version: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct EmbeddedTailscaleStatus {
    #[serde(default, deserialize_with = "de_null_default")]
    pub enabled: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub running: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub backend_state: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub self_ip: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub dns_name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub tailnet_name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub login_name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub hostname: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub control_url: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub auth_url: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub endpoints: Vec<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub error: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ConnectedHost {
    #[serde(default, deserialize_with = "de_null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub platform: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub status_label: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_current: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub os_kind: String,
    #[serde(default)]
    pub endpoint: Option<String>,
    #[serde(default)]
    pub server_id: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct QuotaWindow {
    #[serde(default, deserialize_with = "de_null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub label: String,
    #[serde(default)]
    pub short_label: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub remaining_percent: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub reset_label: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum UsageStatsPeriod {
    Today,
    Week,
    Month,
    Total,
}

impl UsageStatsPeriod {
    pub fn all() -> &'static [Self] {
        &[Self::Today, Self::Week, Self::Month, Self::Total]
    }

    pub fn label_zh(self) -> &'static str {
        match self {
            Self::Today => "今日",
            Self::Week => "本周",
            Self::Month => "本月",
            Self::Total => "累计",
        }
    }

    pub fn label_en(self) -> &'static str {
        match self {
            Self::Today => "Today",
            Self::Week => "This Week",
            Self::Month => "This Month",
            Self::Total => "All Time",
        }
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct UsagePeriodMetrics {
    #[serde(default, deserialize_with = "de_null_default")]
    pub tokens: i64,
    #[serde(default, deserialize_with = "de_null_default")]
    pub cost_usd: f64,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ProviderUsageStats {
    #[serde(default)]
    pub today: UsagePeriodMetrics,
    #[serde(default)]
    pub week: UsagePeriodMetrics,
    #[serde(default)]
    pub month: UsagePeriodMetrics,
    #[serde(default)]
    pub total: UsagePeriodMetrics,
}

impl ProviderUsageStats {
    pub fn metrics(&self, period: UsageStatsPeriod) -> &UsagePeriodMetrics {
        match period {
            UsageStatsPeriod::Today => &self.today,
            UsageStatsPeriod::Week => &self.week,
            UsageStatsPeriod::Month => &self.month,
            UsageStatsPeriod::Total => &self.total,
        }
    }
}

pub fn compact_tokens_label(tokens: i64) -> String {
    let t = tokens.max(0);
    if t >= 1_000_000_000 {
        format!("{:.2}B", t as f64 / 1_000_000_000.0)
    } else if t >= 1_000_000 {
        format!("{:.2}M", t as f64 / 1_000_000.0)
    } else if t >= 1_000 {
        format!("{:.1}K", t as f64 / 1_000.0)
    } else {
        t.to_string()
    }
}

pub fn compact_cost_usd_label(cost: f64) -> String {
    if !cost.is_finite() || cost <= 0.0 {
        "$0.00".to_string()
    } else if cost < 0.01 {
        format!("${cost:.3}")
    } else {
        format!("${cost:.2}")
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ProviderSubscription {
    #[serde(default, deserialize_with = "de_null_default")]
    pub provider: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub cli_label: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub plan_label: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub window_remaining_percent: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub window_reset_label: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub quota_windows: Vec<QuotaWindow>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_enabled: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub installed: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub authenticated: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub has_quota_window: bool,
    #[serde(default)]
    pub binary_path: Option<String>,
    #[serde(default)]
    pub version_label: Option<String>,
    #[serde(default)]
    pub auth_detail: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub has_api_key: bool,
    #[serde(default)]
    pub base_url: Option<String>,
    #[serde(default)]
    pub auth_mode: Option<String>,
    #[serde(default)]
    pub cli_display_name: Option<String>,
    #[serde(default)]
    pub latest_version: Option<String>,
    #[serde(default)]
    pub update_status: Option<String>,
    #[serde(default)]
    pub usage_stats: Option<ProviderUsageStats>,
    #[serde(default)]
    pub balance_label: Option<String>,
}

impl ProviderSubscription {
    pub fn weekly_remaining_percent(&self) -> i32 {
        if !self.quota_windows.is_empty() {
            if let Some(primary) = self.quota_windows.iter().find(|w| {
                let id = w.id.trim().to_ascii_lowercase();
                id == "weekly" || id == "gemini_weekly"
            }) {
                return primary.remaining_percent.clamp(0, 100);
            }
            let mut fallback_3p: Option<i32> = None;
            for w in &self.quota_windows {
                let id = w.id.trim().to_ascii_lowercase();
                let label = w.label.trim().to_lowercase();
                let short_label = w.short_label.as_deref().unwrap_or("").trim().to_lowercase();
                let is_weekly = id.contains("weekly")
                    || id.contains("7d")
                    || id.contains("week")
                    || label.contains('周')
                    || label.contains("7 天")
                    || label.contains("7天")
                    || label.contains("week")
                    || short_label.contains('周')
                    || short_label.contains("7d");
                if !is_weekly {
                    continue;
                }
                if id != "3p_weekly" {
                    return w.remaining_percent.clamp(0, 100);
                }
                if fallback_3p.is_none() {
                    fallback_3p = Some(w.remaining_percent.clamp(0, 100));
                }
            }
            if let Some(pct) = fallback_3p {
                return pct;
            }
        }
        self.window_remaining_percent.clamp(0, 100)
    }
}

pub fn compact_plan_tier(provider: &str, raw_plan: &str) -> String {
    let mut s = raw_plan.trim().to_string();
    if s.is_empty() {
        return String::new();
    }
    if let Some((left, _)) = s.split_once(" · ") {
        let lt = left.trim();
        if !lt.is_empty() {
            s = lt.to_string();
        }
    }
    match s.to_lowercase().as_str() {
        "api key 按需" | "api key on-demand" => return "API".to_string(),
        "cli 已登录" | "cli signed in" | "codex cli" | "gemini cli" => return "CLI".to_string(),
        "本地 ollama" | "local ollama" | "本地" | "local" => {
            return crate::i18n::t("本地", "Local").to_string()
        }
        "byom 自定义" | "custom byom" => return "BYOM".to_string(),
        "opencode 免费" | "opencode free" | "免费" | "free" => {
            return crate::i18n::t("免费", "Free").to_string()
        }
        _ => {}
    }

    let prov_trim = provider.trim();
    let mut prefixes: Vec<String> = Vec::with_capacity(14);
    if !prov_trim.is_empty() {
        prefixes.push(format!("{} ", prov_trim.to_lowercase()));
    }
    for p in [
        "google one ai ",
        "google ai ",
        "google ",
        "antigravity ",
        "chatgpt ",
        "openai ",
        "claude ",
        "anthropic ",
        "opencode ",
        "deepseek ",
        "codex ",
        "gemini ",
        "ollama ",
    ] {
        prefixes.push(p.to_string());
    }

    loop {
        let lower = s.to_lowercase();
        let mut stripped = false;
        for pref in &prefixes {
            if lower.starts_with(pref.as_str()) {
                if let Some(rest) = s.get(pref.len()..) {
                    let next = rest.trim();
                    if !next.is_empty() {
                        s = next.to_string();
                        stripped = true;
                        break;
                    }
                }
            }
        }
        if !stripped {
            break;
        }
    }
    if !prov_trim.is_empty() && s.eq_ignore_ascii_case(prov_trim) {
        return String::new();
    }
    if s.eq_ignore_ascii_case("free") || s == "免费" {
        return crate::i18n::t("免费", "Free").to_string();
    }
    crate::i18n::localize_dynamic(&s)
}

pub fn compact_window_label(window_id: &str, raw_label: &str) -> String {
    match window_id.trim().to_ascii_lowercase().as_str() {
        "5h" => crate::i18n::t("5 小时", "5h").to_string(),
        "weekly" => crate::i18n::t("每周", "Weekly").to_string(),
        "opus_weekly" => crate::i18n::t("Opus 周", "Opus Weekly").to_string(),
        "sonnet_weekly" => crate::i18n::t("Sonnet 周", "Sonnet Weekly").to_string(),
        "gemini_5h" => "Gemini 5h".to_string(),
        "gemini_weekly" => crate::i18n::t("Gemini 周", "Gemini Weekly").to_string(),
        "3p_weekly" => crate::i18n::t("Claude/GPT 周", "Claude/GPT Weekly").to_string(),
        "3p_5h" => "Claude/GPT 5h".to_string(),
        _ => {
            let trimmed = raw_label.trim();
            match trimmed {
                "5 小时余量" | "5小时余量" | "5 小时" | "5h Remaining" => {
                    crate::i18n::t("5 小时", "5h").to_string()
                }
                "周余量" | "每周" | "Weekly Remaining" => {
                    crate::i18n::t("每周", "Weekly").to_string()
                }
                "Gemini 5 小时" | "Gemini 5小时" | "Gemini 5h" => "Gemini 5h".to_string(),
                "Gemini 周余量" | "Gemini 周" | "Gemini Weekly" => {
                    crate::i18n::t("Gemini 周", "Gemini Weekly").to_string()
                }
                "Claude/GPT 周余量" | "Claude/GPT 周" | "Claude/GPT Weekly" => {
                    crate::i18n::t("Claude/GPT 周", "Claude/GPT Weekly").to_string()
                }
                "Opus 周余量" | "Opus 周" | "Opus Weekly" => {
                    crate::i18n::t("Opus 周", "Opus Weekly").to_string()
                }
                "Sonnet 周余量" | "Sonnet 周" | "Sonnet Weekly" => {
                    crate::i18n::t("Sonnet 周", "Sonnet Weekly").to_string()
                }
                _ => {
                    let stripped = trimmed
                        .strip_suffix("余量")
                        .or_else(|| trimmed.strip_suffix(" Remaining"))
                        .map(str::trim)
                        .filter(|x| !x.is_empty())
                        .unwrap_or(trimmed);
                    crate::i18n::localize_dynamic(stripped)
                }
            }
        }
    }
}

fn parse_digits_before_suffix<'a>(s: &'a str, suffix: &str) -> Option<&'a str> {
    let head = s.trim().strip_suffix(suffix)?.trim();
    if !head.is_empty() && head.bytes().all(|b| b.is_ascii_digit()) {
        Some(head)
    } else {
        None
    }
}

fn parse_two_digits_pair<'a>(s: &'a str, mid: &str, suffix: &str) -> Option<(&'a str, &'a str)> {
    let body = s.trim().strip_suffix(suffix)?;
    let (left, right) = body.split_once(mid)?;
    let a = left.trim();
    let b = right.trim();
    if !a.is_empty()
        && !b.is_empty()
        && a.bytes().all(|x| x.is_ascii_digit())
        && b.bytes().all(|x| x.is_ascii_digit())
    {
        Some((a, b))
    } else {
        None
    }
}

pub fn compact_reset_countdown(raw_reset: &str) -> String {
    let trimmed = raw_reset.trim();
    if trimmed.is_empty() {
        return String::new();
    }
    match trimmed.to_lowercase().as_str() {
        "即将重置" | "resetting soon" | "待刷新" | "pending refresh" => {
            return String::new()
        }
        _ => {}
    }
    if let Some(head) = trimmed.get(..10) {
        if head.eq_ignore_ascii_case("resets in ") {
            return trimmed[10..].trim().to_string();
        }
    }
    if let Some(n) = parse_digits_before_suffix(trimmed, "秒后重置") {
        return format!("{n}s");
    }
    if let Some(n) = parse_digits_before_suffix(trimmed, "分钟后重置") {
        return format!("{n}m");
    }
    if let Some(n) = parse_digits_before_suffix(trimmed, "小时后重置") {
        return format!("{n}h");
    }
    if let Some((h, m)) = parse_two_digits_pair(trimmed, "小时", "分钟后重置")
        .or_else(|| parse_two_digits_pair(trimmed, "小时", "分后重置"))
    {
        return format!("{h}h {m}m");
    }
    if let Some(n) = parse_digits_before_suffix(trimmed, "天后重置") {
        return format!("{n}d");
    }
    if let Some((d, h)) = parse_two_digits_pair(trimmed, "天", "小时后重置") {
        return format!("{d}d {h}h");
    }
    crate::i18n::localize_dynamic(trimmed)
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ProviderUserConfig {
    #[serde(default, deserialize_with = "de_null_default")]
    pub provider: String,
    #[serde(default)]
    pub api_key: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub has_api_key: bool,
    #[serde(default)]
    pub base_url: Option<String>,
    #[serde(default)]
    pub default_model: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub custom_models: Vec<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub enabled: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct PluginItem {
    #[serde(default, deserialize_with = "de_null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub description: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub category: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_enabled: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub config: HashMap<String, String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct WorkspaceScript {
    #[serde(default, deserialize_with = "de_null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub command: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub icon: String,
    #[serde(default)]
    pub category: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub status: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_running: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub pid: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub port: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub recent_logs: Vec<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub last_output: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct GitStatusSummary {
    #[serde(default, deserialize_with = "de_null_default")]
    pub repo_dir: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_repo: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub branch: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub branches: Vec<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub dirty_count: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub ahead: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub behind: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub active_worktrees: i32,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct PullRequestSummary {
    #[serde(default, deserialize_with = "de_null_default")]
    pub number: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub title: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub state: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub branch: String,
    #[serde(default)]
    pub head_ref_name: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub url: String,
    #[serde(default)]
    pub updated_at: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct IssueSummary {
    #[serde(default, deserialize_with = "de_null_default")]
    pub number: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub title: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub state: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub labels: Vec<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub url: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ModelOption {
    #[serde(default, deserialize_with = "de_null_default")]
    pub provider: String,
    #[serde(default)]
    pub slug: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub tag: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub context_window_tokens: i64,
    #[serde(default, deserialize_with = "de_null_default")]
    pub supported_efforts: Vec<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub default_effort: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub supports_fast_mode: bool,
    #[serde(default)]
    pub fast_mode_hint: Option<String>,
}

impl ModelOption {
    pub fn effort_rank(raw: &str) -> Option<i32> {
        match raw.trim().to_ascii_uppercase().as_str() {
            "NONE" => Some(0),
            "MINIMAL" => Some(1),
            "LOW" => Some(2),
            "MEDIUM" => Some(3),
            "HIGH" => Some(4),
            "XHIGH" | "EXTRA" | "EXTRA_HIGH" | "EXTRA-HIGH" => Some(5),
            "MAX" => Some(6),
            "ULTRA" | "ULTRATHINK" => Some(7),
            _ => None,
        }
    }

    pub fn canonical_effort_token(raw: &str) -> Option<&'static str> {
        match raw.trim().to_ascii_uppercase().as_str() {
            "NONE" => Some("NONE"),
            "MINIMAL" => Some("MINIMAL"),
            "LOW" => Some("LOW"),
            "MEDIUM" => Some("MEDIUM"),
            "HIGH" => Some("HIGH"),
            "XHIGH" | "EXTRA" | "EXTRA_HIGH" | "EXTRA-HIGH" => Some("XHIGH"),
            "MAX" => Some("MAX"),
            "ULTRA" | "ULTRATHINK" => Some("ULTRA"),
            _ => None,
        }
    }

    pub fn is_legacy_agy_poisoned_tunable(provider: &str, slug: Option<&str>, name: &str) -> bool {
        if !provider.trim().eq_ignore_ascii_case("Antigravity") {
            return false;
        }
        !Self::has_default_no_effort_fallback(provider, slug, name)
    }

    pub fn has_default_no_effort_fallback(provider: &str, slug: Option<&str>, name: &str) -> bool {
        let ls = slug.unwrap_or("").trim().to_ascii_lowercase();
        let ln = name.trim().to_ascii_lowercase();
        if ls.contains("orchestrator") || ln.contains("orchestrator") {
            return true;
        }
        if ls.contains("gpt-oss-120b") || ln.contains("gpt-oss 120b") {
            return true;
        }
        if provider.eq_ignore_ascii_case("Claude")
            && (ls.contains("haiku-4-5") || ls.contains("haiku-4.5") || ln == "claude haiku 4.5")
        {
            return true;
        }
        false
    }

    pub fn fallback_supported_efforts(
        provider: &str,
        slug: Option<&str>,
        name: &str,
    ) -> (Vec<String>, String) {
        if Self::has_default_no_effort_fallback(provider, slug, name) {
            return (Vec::new(), "NONE".into());
        }
        let ls = slug.unwrap_or("").trim().to_ascii_lowercase();
        let ln = name.trim().to_ascii_lowercase();
        let has = |sub: &str| ls.contains(sub) || ln.contains(sub);
        let (effs, def): (&[&str], &str) = match provider.trim() {
            "Antigravity" => {
                if has("neon") {
                    (&["LOW", "MEDIUM", "HIGH", "XHIGH"], "HIGH")
                } else if has("hydrogen") {
                    (&["LOW", "MEDIUM", "HIGH", "XHIGH"], "MEDIUM")
                } else if has("3.1-flash") || has("3.1 flash") {
                    (&["NONE", "MINIMAL", "LOW", "MEDIUM", "HIGH"], "LOW")
                } else if has("flash") || has("claude") || has("opus") || has("sonnet") {
                    (&["LOW", "MEDIUM", "HIGH"], "MEDIUM")
                } else {
                    (&["LOW", "MEDIUM", "HIGH"], "HIGH")
                }
            }
            "Claude" => {
                if has("opus-5") || has("opus 5") || has("fable") {
                    (&["LOW", "MEDIUM", "HIGH", "XHIGH", "MAX"], "MEDIUM")
                } else if has("sonnet-5")
                    || has("sonnet 5")
                    || has("haiku-5")
                    || has("haiku 5")
                    || has("4-7")
                    || has("4.7")
                    || has("4-8")
                    || has("4.8")
                {
                    (&["LOW", "MEDIUM", "HIGH", "XHIGH", "MAX"], "HIGH")
                } else if has("sonnet-4-6") || has("sonnet 4.6") {
                    (&["NONE", "LOW", "MEDIUM", "HIGH", "MAX"], "HIGH")
                } else if has("4.6 sonnet") {
                    (&["NONE", "LOW", "MEDIUM", "HIGH"], "MEDIUM")
                } else if has("4.5 haiku") {
                    (&["NONE", "LOW", "MEDIUM"], "LOW")
                } else {
                    (&["LOW", "MEDIUM", "HIGH", "MAX"], "HIGH")
                }
            }
            "ChatGPT" => {
                if has("gpt-6") || has("gpt-5.6") {
                    (&["LOW", "MEDIUM", "HIGH", "XHIGH", "MAX", "ULTRA"], "MEDIUM")
                } else if has("gpt-5") {
                    (&["LOW", "MEDIUM", "HIGH", "MAX"], "HIGH")
                } else {
                    (&["LOW", "MEDIUM", "HIGH"], "HIGH")
                }
            }
            "OpenCode" => (&["NONE", "LOW", "MEDIUM", "HIGH"], "MEDIUM"),
            "DeepSeek" => {
                if has("chat") || has("v3") {
                    (&["NONE", "MEDIUM", "HIGH"], "MEDIUM")
                } else {
                    (&["MEDIUM", "HIGH", "MAX"], "HIGH")
                }
            }
            _ => (&["LOW", "MEDIUM", "HIGH"], "MEDIUM"),
        };
        (effs.iter().map(|s| (*s).to_string()).collect(), def.to_string())
    }

    pub fn sanitized(mut self) -> Self {
        let mut cleaned: Vec<String> = Vec::new();
        for raw in &self.supported_efforts {
            if let Some(tok) = Self::canonical_effort_token(raw) {
                if !cleaned.iter().any(|e| e == tok) {
                    cleaned.push(tok.to_string());
                }
            }
        }
        cleaned.sort_by_key(|e| Self::effort_rank(e).unwrap_or(4));
        let (fb_effs, fb_def) =
            Self::fallback_supported_efforts(&self.provider, self.slug.as_deref(), &self.name);
        if cleaned.is_empty() {
            let explicit_none = self.default_effort.trim().eq_ignore_ascii_case("NONE");
            if (explicit_none && !Self::is_legacy_agy_poisoned_tunable(&self.provider, self.slug.as_deref(), &self.name))
                || fb_effs.is_empty()
            {
                self.supported_efforts.clear();
                self.default_effort = "NONE".into();
                return self;
            }
            cleaned = fb_effs;
        }
        let def_tok = Self::canonical_effort_token(&self.default_effort).unwrap_or("");
        let resolved_def = if cleaned.iter().any(|e| e == def_tok) {
            def_tok.to_string()
        } else if cleaned.iter().any(|e| e == &fb_def) {
            fb_def
        } else {
            cleaned.last().cloned().unwrap_or_else(|| "HIGH".into())
        };
        self.supported_efforts = cleaned;
        self.default_effort = resolved_def;
        self
    }

    pub fn coerce_effort(&self, requested: &str) -> String {
        if self.supported_efforts.is_empty() {
            return "NONE".into();
        }
        let req = Self::canonical_effort_token(requested).unwrap_or("HIGH");
        if self.supported_efforts.iter().any(|e| e == req) {
            return req.to_string();
        }
        if req == "NONE" {
            return if self.supported_efforts.iter().any(|e| e == &self.default_effort) {
                self.default_effort.clone()
            } else {
                self.supported_efforts
                    .last()
                    .cloned()
                    .unwrap_or_else(|| "HIGH".into())
            };
        }
        let req_rank = Self::effort_rank(req).unwrap_or(4);
        self.supported_efforts
            .iter()
            .min_by_key(|cand| {
                let c_rank = Self::effort_rank(cand).unwrap_or(4);
                let dist = (c_rank - req_rank).abs();
                let not_def = if *cand == &self.default_effort { 0 } else { 1 };
                (dist, not_def, c_rank)
            })
            .cloned()
            .unwrap_or_else(|| self.default_effort.clone())
    }
}

pub fn format_token_count(tokens: i64) -> String {
    if tokens <= 0 {
        return String::new();
    }
    if tokens >= 1_000_000 {
        let tenths = (tokens / 100_000) % 10;
        if tenths == 0 {
            format!("{}M", tokens / 1_000_000)
        } else {
            format!("{}.{}M", tokens / 1_000_000, tenths)
        }
    } else if tokens >= 10_000 {
        format!("{}K", tokens / 1_000)
    } else if tokens >= 1_000 {
        let tenths = (tokens / 100) % 10;
        if tenths == 0 {
            format!("{}K", tokens / 1_000)
        } else {
            format!("{}.{}K", tokens / 1_000, tenths)
        }
    } else {
        tokens.to_string()
    }
}

pub fn sanitize_model_catalog(list: Vec<ModelOption>) -> Vec<ModelOption> {
    list.into_iter().map(ModelOption::sanitized).collect()
}

pub fn find_model_option<'a>(
    catalog: &'a [ModelOption],
    provider: &str,
    model: &str,
) -> Option<&'a ModelOption> {
    let m = model.trim();
    catalog
        .iter()
        .find(|o| {
            o.provider == provider
                && (o.name == m || o.slug.as_deref() == Some(m))
        })
        .or_else(|| {
            catalog
                .iter()
                .find(|o| o.name == m || o.slug.as_deref() == Some(m))
        })
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct QuotaSnapshot {
    #[serde(default, deserialize_with = "de_null_default")]
    pub plan_name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub remaining_percent: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub fast_requests_remaining: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub fast_requests_total: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub token_balance_label: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub drawing_credits: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub reset_countdown: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub tokens_used: i64,
}

#[allow(dead_code)]
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub enum AttachmentUploadStatus {
    #[default]
    Idle,
    Preparing,
    Uploading,
    Uploaded,
    Failed,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Attachment {
    #[serde(default, deserialize_with = "de_null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub kind: String, // IMAGE | FILE | VIDEO | CAMERA_PHOTO
    #[serde(default, deserialize_with = "de_null_default")]
    pub name: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub uri_string: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub remote_path: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub mime_type: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub size_bytes: i64,
    // Local-only transient upload fields (excluded from wire JSON)
    #[serde(skip)]
    pub upload_status: AttachmentUploadStatus,
    #[serde(skip)]
    pub upload_progress: f64,
    #[serde(skip)]
    pub uploaded_bytes: i64,
    #[serde(skip)]
    pub upload_error: Option<String>,
    #[serde(skip)]
    pub upload_id: Option<String>,
    #[serde(skip)]
    pub local_file_path: Option<String>,
}

impl Attachment {
    pub fn classify_kind_for_path(path: &std::path::Path) -> String {
        let ext = path
            .extension()
            .and_then(|e| e.to_str())
            .unwrap_or("")
            .to_ascii_lowercase();
        match ext.as_str() {
            "png" | "jpg" | "jpeg" | "webp" | "gif" | "bmp" | "heic" | "heif" | "avif" | "tif"
            | "tiff" => "IMAGE".into(),
            "mp4" | "mov" | "m4v" | "webm" | "mkv" | "avi" | "3gp" | "mpeg" | "mpg" => {
                "VIDEO".into()
            }
            _ => "FILE".into(),
        }
    }

    pub fn inferred_extension(&self) -> String {
        let check_ext = |raw: &str| -> Option<String> {
            let clean = raw.split('?').next().unwrap_or(raw).trim();
            let base = clean.rsplit('/').next().unwrap_or(clean);
            let dot = base.rfind('.')?;
            let ext = base[dot + 1..].trim();
            if !ext.is_empty() && ext.len() <= 10 && ext.chars().all(|c| c.is_ascii_alphanumeric())
            {
                Some(ext.to_ascii_uppercase())
            } else {
                None
            }
        };
        if let Some(ext) = check_ext(&self.name) {
            return ext;
        }
        if let Some(ref rp) = self.remote_path {
            if let Some(ext) = check_ext(rp) {
                return ext;
            }
        }
        if let Some(ref u) = self.uri_string {
            if let Some(ext) = check_ext(u) {
                return ext;
            }
        }
        if let Some(ref mt) = self.mime_type {
            let sub = mt
                .trim()
                .to_ascii_lowercase()
                .split('/')
                .nth(1)
                .unwrap_or("")
                .split(';')
                .next()
                .unwrap_or("")
                .trim()
                .to_string();
            let mapped = match sub.as_str() {
                "jpeg" => "JPG",
                "quicktime" => "MOV",
                "x-matroska" => "MKV",
                "plain" => "TXT",
                "svg+xml" => "SVG",
                "octet-stream" | "" => "",
                other => other,
            };
            if !mapped.is_empty() {
                return mapped.to_ascii_uppercase();
            }
        }
        match self.kind.to_ascii_uppercase().as_str() {
            "VIDEO" => "VIDEO".into(),
            "IMAGE" | "CAMERA_PHOTO" => "IMG".into(),
            _ => "FILE".into(),
        }
    }

    pub fn is_video(&self) -> bool {
        if self.kind.eq_ignore_ascii_case("VIDEO") {
            return true;
        }
        if self
            .mime_type
            .as_deref()
            .map(|m| m.to_ascii_lowercase().starts_with("video/"))
            .unwrap_or(false)
        {
            return true;
        }
        matches!(
            self.inferred_extension().to_ascii_lowercase().as_str(),
            "mp4" | "mov" | "m4v" | "webm" | "mkv" | "avi" | "3gp" | "mpeg" | "mpg"
        )
    }

    pub fn is_image(&self) -> bool {
        if self.is_video() {
            return false;
        }
        if self.kind.eq_ignore_ascii_case("IMAGE")
            || self.kind.eq_ignore_ascii_case("CAMERA_PHOTO")
        {
            return true;
        }
        if self
            .mime_type
            .as_deref()
            .map(|m| m.to_ascii_lowercase().starts_with("image/"))
            .unwrap_or(false)
        {
            return true;
        }
        matches!(
            self.inferred_extension().to_ascii_lowercase().as_str(),
            "png" | "jpg" | "jpeg" | "webp" | "gif" | "bmp" | "heic" | "heif" | "avif" | "tif"
                | "tiff"
        )
    }

    pub fn is_audio(&self) -> bool {
        if self
            .mime_type
            .as_deref()
            .map(|m| m.to_ascii_lowercase().starts_with("audio/"))
            .unwrap_or(false)
        {
            return true;
        }
        matches!(
            self.inferred_extension().to_ascii_lowercase().as_str(),
            "mp3" | "m4a" | "wav" | "ogg" | "flac" | "aac" | "opus" | "amr" | "wma"
        )
    }

    pub fn is_text_previewable(&self) -> bool {
        if self.is_image() || self.is_video() || self.is_audio() {
            return false;
        }
        if let Some(mt) = self.mime_type.as_deref() {
            let base = mt
                .split(';')
                .next()
                .unwrap_or("")
                .trim()
                .to_ascii_lowercase();
            if base.starts_with("text/")
                || base == "application/json"
                || base.ends_with("+json")
                || base == "application/xml"
                || (base.ends_with("+xml") && !base.starts_with("image/"))
                || base == "application/yaml"
                || base == "application/x-yaml"
                || base == "application/javascript"
                || base == "application/x-javascript"
                || base == "application/ecmascript"
                || base == "application/toml"
            {
                return true;
            }
        }
        matches!(
            self.inferred_extension().to_ascii_lowercase().as_str(),
            "txt" | "md"
                | "markdown"
                | "json"
                | "jsonl"
                | "yaml"
                | "yml"
                | "xml"
                | "csv"
                | "tsv"
                | "log"
                | "rs"
                | "go"
                | "py"
                | "kt"
                | "kts"
                | "java"
                | "swift"
                | "js"
                | "mjs"
                | "cjs"
                | "ts"
                | "tsx"
                | "jsx"
                | "c"
                | "cc"
                | "cpp"
                | "h"
                | "hpp"
                | "sh"
                | "zsh"
                | "bash"
                | "sql"
                | "html"
                | "htm"
                | "css"
                | "scss"
                | "toml"
                | "ini"
                | "env"
                | "cfg"
                | "conf"
                | "diff"
                | "patch"
                | "proto"
                | "graphql"
                | "rb"
                | "php"
                | "lua"
        )
    }

    pub fn format_duration_ms(ms: i64) -> Option<String> {
        if ms <= 0 {
            return None;
        }
        let total_sec = ms / 1000;
        let h = total_sec / 3600;
        let m = (total_sec % 3600) / 60;
        let s = total_sec % 60;
        if h > 0 {
            Some(format!("{h}:{m:02}:{s:02}"))
        } else {
            Some(format!("{m}:{s:02}"))
        }
    }

    pub fn format_byte_count(bytes: i64) -> String {
        if bytes < 1024 {
            format!("{bytes} B")
        } else if bytes < 1024 * 1024 {
            format!("{} KB", bytes / 1024)
        } else if bytes < 1024 * 1024 * 1024 {
            format!("{:.1} MB", bytes as f64 / (1024.0 * 1024.0))
        } else {
            format!("{:.2} GB", bytes as f64 / (1024.0 * 1024.0 * 1024.0))
        }
    }

    pub fn formatted_size_label(&self) -> Option<String> {
        if self.size_bytes <= 0 {
            None
        } else {
            Some(Self::format_byte_count(self.size_bytes))
        }
    }

    pub fn formatted_upload_progress_label(&self) -> Option<String> {
        match self.upload_status {
            AttachmentUploadStatus::Idle => None,
            AttachmentUploadStatus::Preparing => Some(t("准备中…", "Preparing…").into()),
            AttachmentUploadStatus::Uploading => {
                let pct = (self.upload_progress.clamp(0.0, 1.0) * 100.0).round() as i32;
                if self.size_bytes > 0 && self.uploaded_bytes > 0 {
                    Some(format!(
                        "{pct}% · {}/{}",
                        Self::format_byte_count(self.uploaded_bytes),
                        Self::format_byte_count(self.size_bytes)
                    ))
                } else {
                    Some(format!("{} {pct}%", t("上传中", "Uploading")))
                }
            }
            AttachmentUploadStatus::Uploaded => Some(t("已上传", "Uploaded").into()),
            AttachmentUploadStatus::Failed => Some(
                self.upload_error
                    .as_deref()
                    .map(|s| s.trim())
                    .filter(|s| !s.is_empty())
                    .unwrap_or_else(|| t("上传失败", "Upload failed"))
                    .to_string(),
            ),
        }
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ProjectDiffFile {
    #[serde(default)]
    pub uid: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub path: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub status: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub additions: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub deletions: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub turn_scope: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub hunk: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Project {
    #[serde(default, deserialize_with = "de_null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub branch: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub subtitle: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub accent_color: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_pinned: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub workspace_path: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub diff_files: Vec<ProjectDiffFile>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub section_name: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ProcessStepArg {
    #[serde(default, deserialize_with = "de_null_default")]
    pub key: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub value: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct BotProcessStep {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub uid: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub title: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub command: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub duration_label: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub output_log: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_warning: bool,
    #[serde(default, skip_serializing_if = "String::is_empty", deserialize_with = "de_null_default")]
    pub status: String,
    #[serde(default, skip_serializing_if = "String::is_empty", deserialize_with = "de_null_default")]
    pub tool_kind: String,
    #[serde(default, skip_serializing_if = "String::is_empty", deserialize_with = "de_null_default")]
    pub tool_name: String,
    #[serde(default, skip_serializing_if = "String::is_empty", deserialize_with = "de_null_default")]
    pub target: String,
    #[serde(default, skip_serializing_if = "Vec::is_empty", deserialize_with = "de_null_default")]
    pub args_summary: Vec<ProcessStepArg>,
    #[serde(default, skip_serializing_if = "is_zero_i64", deserialize_with = "de_null_default")]
    pub started_at_ms: i64,
    #[serde(default, skip_serializing_if = "is_zero_i64", deserialize_with = "de_null_default")]
    pub duration_ms: i64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub after_text_offset: Option<i32>,
}

fn is_zero_i64(v: &i64) -> bool {
    *v == 0
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct BotApprovalCard {
    #[serde(default, deserialize_with = "de_null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub title: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub host_name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub command_preview: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub risk_label: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub decision: String, // PENDING | APPROVED | REJECTED
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct BotQuestionCard {
    #[serde(default, deserialize_with = "de_null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub question: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub options: Vec<String>,
    #[serde(default)]
    pub selected_option: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct BotDiffFile {
    #[serde(default)]
    pub uid: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub path: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub additions: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub deletions: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub diff_snippet: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct BotRunDiffCard {
    #[serde(default, deserialize_with = "de_null_default")]
    pub summary: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub files: Vec<BotDiffFile>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct BotTakeoverCard {
    #[serde(default, deserialize_with = "de_null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub title: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub host_name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub detail: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_resolved: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub kind: Option<String>,
    #[serde(default, alias = "browserSessionId", skip_serializing_if = "Option::is_none")]
    pub session_id: Option<String>,
    #[serde(default, alias = "browserUrl", skip_serializing_if = "Option::is_none")]
    pub page_url: Option<String>,
    #[serde(default, alias = "browserTitle", skip_serializing_if = "Option::is_none")]
    pub page_title: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub viewport_mode: Option<String>,
    #[serde(default, alias = "browserViewportWidth", skip_serializing_if = "Option::is_none")]
    pub viewport_width: Option<i32>,
    #[serde(default, alias = "browserViewportHeight", skip_serializing_if = "Option::is_none")]
    pub viewport_height: Option<i32>,
    #[serde(default, alias = "browserFrameB64", skip_serializing_if = "Option::is_none")]
    pub preview_base64: Option<String>,
}

impl BotTakeoverCard {
    pub fn is_browser_takeover(&self) -> bool {
        self.kind
            .as_deref()
            .map(|k| k.eq_ignore_ascii_case("BROWSER"))
            .unwrap_or(false)
            || self.session_id.as_deref().map(|s| !s.is_empty()).unwrap_or(false)
            || self.page_url.as_deref().map(|s| !s.is_empty()).unwrap_or(false)
            || self.preview_base64.as_deref().map(|s| !s.is_empty()).unwrap_or(false)
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct BrowserFrameEvent {
    #[serde(default, deserialize_with = "de_null_default")]
    pub session_id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub seq: u64,
    #[serde(default, deserialize_with = "de_null_default")]
    pub data: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub width: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub height: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub viewport_width: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub viewport_height: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub viewport_mode: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub control_mode: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub page_url: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub page_title: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub focused_input_kind: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub focused_input_label: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub has_password_field: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub can_go_back: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub can_go_forward: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_loading: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub timestamp_ms: i64,
    #[serde(skip)]
    pub raw_jpeg: Option<std::sync::Arc<Vec<u8>>>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct BotReplyQuote {
    #[serde(default, deserialize_with = "de_null_default")]
    pub bubble_id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub sender_name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub excerpt: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct BotForwardRecord {
    #[serde(default, deserialize_with = "de_null_default")]
    pub title: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub lines: Vec<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct BotBubbleReaction {
    #[serde(default, deserialize_with = "de_null_default")]
    pub emoji: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub actor_id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_from_user: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub created_at_ms: i64,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ChatMessage {
    #[serde(default, deserialize_with = "de_null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_user: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub text: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub timestamp: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub code_snippet: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub code_language: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub model_tag: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub attachments: Vec<Attachment>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub provider_name: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub model_name: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub effort_label: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub thinking_text: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub process_steps: Vec<BotProcessStep>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub approval_card: Option<BotApprovalCard>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub run_diff_card: Option<BotRunDiffCard>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct BotQueuedPrompt {
    #[serde(default, deserialize_with = "de_null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub text: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub created_at: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_locked_dispatched: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub bubble_id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub side_chat_id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub topic_id: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub attachments: Vec<Attachment>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reply_quote: Option<BotReplyQuote>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ChatSession {
    #[serde(default, deserialize_with = "de_null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub title: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub project_id: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub group_label: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub model_name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub updated_at: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub updated_at_ms: i64,
    #[serde(default, deserialize_with = "de_null_default")]
    pub messages: Vec<ChatMessage>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub provider_name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub reasoning_effort: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub permission: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub fast_mode: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub plan_mode: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub multi_agent_mode: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub forked_from_label: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub compacted_tokens_saved: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_pinned: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_archived: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_locked: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_running: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub active_message_id: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub has_unread_completion: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub parent_session_id: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub subagent_status: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub subagent_role_badge: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub isolation_badge: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub diff_added: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub diff_removed: i32,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub duration_label: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub draft_text: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub staged_attachments: Vec<Attachment>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub has_custom_title: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub message_seq: i64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub section_name: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub provider_session_id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub worktree_path: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub worktree_branch: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub worktree_strategy: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub queued_prompts: Vec<BotQueuedPrompt>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub diff_files: Vec<ProjectDiffFile>,
}

impl ChatSession {
    #[allow(dead_code)]
    pub fn can_regenerate_at(&self, index: usize) -> bool {
        if self.is_locked || self.is_archived || index == 0 || index >= self.messages.len() {
            return false;
        }
        let prompt = &self.messages[index - 1];
        !self.messages[index].is_user
            && prompt.is_user
            && (!prompt.text.trim().is_empty() || !prompt.attachments.is_empty())
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct BotChatBubble {
    #[serde(default, deserialize_with = "de_null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_from_user: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub text: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub timestamp: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub mini_program_tag: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub speaker_bot_id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub engine_badge: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub delivery_status: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub thinking_text: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub activity_label: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub reactions: Vec<BotBubbleReaction>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub process_steps: Vec<BotProcessStep>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_process_expanded: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub approval_card: Option<BotApprovalCard>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub question_card: Option<BotQuestionCard>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub run_diff_card: Option<BotRunDiffCard>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub takeover_card: Option<BotTakeoverCard>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_context_reset_marker: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub attachments: Vec<Attachment>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reply_quote: Option<BotReplyQuote>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub forward_record: Option<BotForwardRecord>,
    #[serde(default, deserialize_with = "de_null_default", skip_serializing_if = "String::is_empty")]
    pub proactive_kind: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub created_at_ms: i64,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct BotGroupTopic {
    #[serde(default, deserialize_with = "de_null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub title: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub messages: Vec<BotChatBubble>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub draft_text: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub has_unread: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct BotSideChat {
    #[serde(default, deserialize_with = "de_null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub title: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub messages: Vec<BotChatBubble>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub draft_text: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub soul_prompt: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub has_unread: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub provider_session_id: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct BotTicketItem {
    #[serde(default, deserialize_with = "de_null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub title: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub engine_name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub status: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub summary: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct BotContact {
    #[serde(default, deserialize_with = "de_null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub role_tag: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub category: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub model: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub avatar_color: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub avatar_glyph: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_starred: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub status_text: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub handle: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub host_id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub provider_name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub fallback_model: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub effort: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub permission: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub role_kind: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub workspace_path: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub run_state: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub skills: Vec<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub memories: Vec<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub cron_label: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub authorized_peer_ids: Vec<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub avatar_style: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub soul_prompt: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub fast_mode: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub memory_markdown: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub auto_update_memory: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub memory_updated_at: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub reply_rhythm: String,
    #[serde(default, deserialize_with = "de_null_default", skip_serializing_if = "String::is_empty")]
    pub proactive_mode: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub proactive_daily_limit: i32,
    #[serde(default, deserialize_with = "de_null_default", skip_serializing_if = "String::is_empty")]
    pub proactive_scout_provider: String,
    #[serde(default, deserialize_with = "de_null_default", skip_serializing_if = "String::is_empty")]
    pub proactive_scout_model: String,
    #[serde(default, deserialize_with = "de_null_default", skip_serializing_if = "String::is_empty")]
    pub proactive_scout_effort: String,
    #[serde(default, deserialize_with = "de_null_default", skip_serializing_if = "String::is_empty")]
    pub proactive_scout_permission: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub proactive_scout_fast_mode: bool,
    #[serde(default, deserialize_with = "de_null_default", skip_serializing_if = "String::is_empty")]
    pub proactive_quiet_hours: String,
    #[serde(default, deserialize_with = "de_null_default", skip_serializing_if = "String::is_empty")]
    pub proactive_focus: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub proactive_today_sent: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub proactive_last_sent_at_ms: i64,
    #[serde(default, deserialize_with = "de_null_default", skip_serializing_if = "String::is_empty")]
    pub proactive_last_status: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct BotConversation {
    #[serde(default, deserialize_with = "de_null_default")]
    pub bot_id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub unread_count: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub last_time: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub updated_at_ms: i64,
    #[serde(default, deserialize_with = "de_null_default")]
    pub messages: Vec<BotChatBubble>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub title: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub kind: String, // DIRECT | DISPATCHER | GROUP
    #[serde(default, deserialize_with = "de_null_default")]
    pub member_bot_ids: Vec<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub host_id: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub project_id: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_pinned: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_muted: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub run_state: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub live_status_text: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub discussion_mode: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub topics: Vec<BotGroupTopic>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub active_topic_id: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub tickets: Vec<BotTicketItem>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub queued_prompts: Vec<BotQueuedPrompt>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub draft_text: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub session_model_override: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub session_effort_override: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub order_seq: i32,
    #[serde(default, deserialize_with = "de_null_default")]
    pub soul_prompt: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub has_custom_title: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub side_chats: Vec<BotSideChat>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub active_side_chat_id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub session_provider_override: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub session_permission_override: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub session_fast_mode_override: Option<bool>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub provider_session_id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub read_seq: i64,
    #[serde(default, deserialize_with = "de_null_default")]
    pub last_read_bubble_id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub message_seq: i64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub live_emoji: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub live_action: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub live_eye: Option<String>,
}

impl BotConversation {
    /// Strips conversation-level model/effort/permission overrides from GROUP conversations so every
    /// member Bot always uses its own default model configuration.
    pub fn clear_group_session_overrides(&mut self) -> bool {
        if !self.kind.trim().eq_ignore_ascii_case("GROUP") {
            return false;
        }
        let mut changed = false;
        if self.session_provider_override.take().is_some() {
            changed = true;
        }
        if self.session_model_override.take().is_some() {
            changed = true;
        }
        if self.session_effort_override.take().is_some() {
            changed = true;
        }
        if self.session_permission_override.take().is_some() {
            changed = true;
        }
        if self.session_fast_mode_override.take().is_some() {
            changed = true;
        }
        changed
    }

    /// Returns a copy with all local UI draft fields (and any stale group session overrides) cleared for wire transmission.
    pub fn without_drafts(&self) -> Self {
        let mut copy = self.clone();
        copy.clear_group_session_overrides();
        copy.draft_text.clear();
        for t in &mut copy.topics {
            t.draft_text.clear();
        }
        for s in &mut copy.side_chats {
            s.draft_text.clear();
        }
        copy
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ScheduledTask {
    #[serde(default, deserialize_with = "de_null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub session_id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub title: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub prompt: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub cadence: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub time_label: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub model_name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_enabled: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub next_run_label: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub last_run_label: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ExecutionSettings {
    #[serde(default, deserialize_with = "de_null_default")]
    pub default_workspace_isolation: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub default_projects_root_path: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub worktree_location_mode: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub default_branch_prefix: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub auto_init_git_on_create: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub auto_pull_before_worktree: bool,
    #[serde(default, deserialize_with = "de_null_default")]
    pub mid_turn_send_mode: String, // QUEUE | STEER
    #[serde(default, deserialize_with = "de_null_default")]
    pub default_provider_name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub default_model_name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub default_reasoning_effort: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub default_model_permission: String,
    #[serde(default)]
    pub default_fast_mode: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub app_language: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct StudioArtwork {
    #[serde(default, deserialize_with = "de_null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub prompt: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub style: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub ratio: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub file_name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub download_path: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub local_path: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub provider_used: Option<String>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub created_at_ms: i64,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WorkspaceSyncSnapshot {
    #[serde(default, deserialize_with = "de_null_default")]
    pub rev: u64,
    #[serde(default, deserialize_with = "de_null_default")]
    pub state_hash: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub host_info: HostInfo,
    #[serde(default, deserialize_with = "de_null_default")]
    pub projects: Vec<Project>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub sessions: Vec<ChatSession>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub bots: Vec<BotContact>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub bot_conversations: Vec<BotConversation>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub scheduled_tasks: Vec<ScheduledTask>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub provider_subscriptions: Vec<ProviderSubscription>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub model_catalog: Vec<ModelOption>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub quota: QuotaSnapshot,
    #[serde(default, deserialize_with = "de_null_default")]
    pub connected_hosts: Vec<ConnectedHost>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub settings: ExecutionSettings,
    #[serde(default, deserialize_with = "de_null_default")]
    pub plugins: Vec<PluginItem>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub provider_configs: HashMap<String, ProviderUserConfig>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub studio_artworks: Vec<StudioArtwork>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeltaPatch {
    #[serde(default, deserialize_with = "de_null_default")]
    pub rev: u64,
    #[serde(default, deserialize_with = "de_null_default")]
    pub kind: String,
    #[serde(default)]
    pub session: Option<ChatSession>,
    #[serde(default)]
    pub sessions: Option<Vec<ChatSession>>,
    #[serde(default)]
    pub deleted_session_id: Option<String>,
    #[serde(default)]
    pub session_id: Option<String>,
    #[serde(default)]
    pub message_id: Option<String>,
    #[serde(default)]
    pub text_append: Option<String>,
    #[serde(default)]
    pub text_replace: Option<String>,
    #[serde(default)]
    pub is_running: Option<bool>,
    #[serde(default)]
    pub project: Option<Project>,
    #[serde(default)]
    pub deleted_project_id: Option<String>,
    #[serde(default)]
    pub bot: Option<BotContact>,
    #[serde(default)]
    pub deleted_bot_id: Option<String>,
    #[serde(default)]
    pub bot_conv: Option<BotConversation>,
    #[serde(default)]
    pub deleted_bot_conv_id: Option<String>,
    #[serde(default)]
    pub bot_conv_id: Option<String>,
    #[serde(default)]
    pub topic_id: Option<String>,
    #[serde(default)]
    pub side_chat_id: Option<String>,
    #[serde(default)]
    pub bubble_id: Option<String>,
    #[serde(default)]
    pub activity_label: Option<String>,
    #[serde(default)]
    pub live_status_text: Option<String>,
    #[serde(default)]
    pub live_emoji: Option<String>,
    #[serde(default)]
    pub live_action: Option<String>,
    #[serde(default)]
    pub live_eye: Option<String>,
    #[serde(default)]
    pub process_step: Option<BotProcessStep>,
    #[serde(default)]
    pub attachment: Option<Attachment>,
    #[serde(default)]
    pub scheduled_task: Option<ScheduledTask>,
    #[serde(default)]
    pub deleted_task_id: Option<String>,
    #[serde(default)]
    pub provider_subscriptions: Option<Vec<ProviderSubscription>>,
    #[serde(default)]
    pub model_catalog: Option<Vec<ModelOption>>,
    #[serde(default)]
    pub connected_hosts: Option<Vec<ConnectedHost>>,
    #[serde(default)]
    pub quota: Option<QuotaSnapshot>,
    #[serde(default)]
    pub plugins: Option<Vec<PluginItem>>,
    #[serde(default)]
    pub settings: Option<ExecutionSettings>,
    #[serde(default)]
    pub provider_configs: Option<HashMap<String, ProviderUserConfig>>,
    #[serde(default)]
    pub studio_artwork: Option<StudioArtwork>,
    #[serde(default)]
    pub studio_artworks: Option<Vec<StudioArtwork>>,
    #[serde(default)]
    pub deleted_artwork_id: Option<String>,
    #[serde(default)]
    pub host_info: Option<HostInfo>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct NotifyEvent {
    #[serde(default, deserialize_with = "de_null_default")]
    pub kind: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub title: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub body: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub target_id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub target_type: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub sender_id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub sender_name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub sender_avatar_style: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub sender_avatar_color: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub conversation_name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub topic_id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub side_chat_id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub bubble_id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub project_id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub is_group: bool,
}

impl NotifyEvent {
    pub fn is_navigable(&self) -> bool {
        !self.target_id.trim().is_empty()
            || self.target_type.eq_ignore_ascii_case("device")
            || self.kind == "deviceApprovalRequired"
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct TurnPhaseEvent {
    #[serde(default)]
    pub target_type: String,
    #[serde(default)]
    pub phase: String,
    #[serde(default)]
    pub session_id: String,
    #[serde(default)]
    pub message_id: String,
    #[serde(default)]
    pub bot_conv_id: String,
    #[serde(default)]
    pub topic_id: String,
    #[serde(default)]
    pub side_chat_id: String,
    #[serde(default)]
    pub bubble_id: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RpcEnvelope {
    #[serde(default)]
    pub id: Option<String>,
    #[serde(default, rename = "type")]
    pub kind: Option<String>,
    #[serde(default)]
    pub method: Option<String>,
    #[serde(default)]
    pub ok: Option<bool>,
    #[serde(default)]
    pub error: Option<String>,
    #[serde(default)]
    pub result: Option<serde_json::Value>,
    #[serde(default)]
    pub delta: Option<DeltaPatch>,
    #[serde(default)]
    pub deltas: Option<Vec<DeltaPatch>>,
    #[serde(default)]
    pub notify: Option<NotifyEvent>,
    #[serde(default)]
    pub snapshot: Option<WorkspaceSyncSnapshot>,
    #[serde(default)]
    pub browser_frame: Option<BrowserFrameEvent>,
    #[serde(default)]
    pub turn_phase: Option<TurnPhaseEvent>,
    #[serde(default)]
    pub timestamp_ms: Option<i64>,
}

impl RpcEnvelope {
    pub fn parse_browser_frame(&self, raw: &[u8]) -> Option<BrowserFrameEvent> {
        if self.kind.as_deref() != Some("browser.frame") {
            return None;
        }
        if let Some(ref bf) = self.browser_frame {
            return Some(bf.clone());
        }
        serde_json::from_slice::<BrowserFrameEvent>(raw).ok()
    }
}

// ============================================================================
// Local Desktop Preferences & Navigation State
// ============================================================================

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}

impl Default for ThemeMode {
    fn default() -> Self {
        Self::SYSTEM
    }
}

#[allow(non_camel_case_types)]
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum AppLanguage {
    SYSTEM,
    ZH_CN,
    EN,
}

impl Default for AppLanguage {
    fn default() -> Self {
        Self::ZH_CN
    }
}

impl AppLanguage {
    pub const ALL: &'static [AppLanguage] = &[Self::SYSTEM, Self::ZH_CN, Self::EN];

    pub fn label(self) -> &'static str {
        match self {
            Self::SYSTEM => t("跟随系统", "Follow System"),
            Self::ZH_CN => "简体中文",
            Self::EN => "English",
        }
    }

    #[allow(dead_code)]
    pub fn wire_code(self) -> &'static str {
        match self {
            Self::SYSTEM => "SYSTEM",
            Self::ZH_CN => "ZH_CN",
            Self::EN => "EN",
        }
    }

    pub fn resolved_wire_code(self, sys_en: bool) -> &'static str {
        match self {
            Self::EN => "EN",
            Self::ZH_CN => "ZH_CN",
            Self::SYSTEM => {
                if sys_en {
                    "EN"
                } else {
                    "ZH_CN"
                }
            }
        }
    }
}

#[allow(non_camel_case_types)]
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum ThemeColorPreset {
    OBSIDIAN,
    OCEAN_BLUE,
    EMERALD,
    TWILIGHT_PURPLE,
    WARM_AMBER,
    CRIMSON_ROSE,
    MIST_SLATE,
    CUSTOM,
}

impl Default for ThemeColorPreset {
    fn default() -> Self {
        Self::OBSIDIAN
    }
}

impl ThemeColorPreset {
    pub const ALL: &'static [ThemeColorPreset] = &[
        Self::OBSIDIAN,
        Self::OCEAN_BLUE,
        Self::EMERALD,
        Self::TWILIGHT_PURPLE,
        Self::WARM_AMBER,
        Self::CRIMSON_ROSE,
        Self::MIST_SLATE,
        Self::CUSTOM,
    ];

    pub fn label(self) -> &'static str {
        match self {
            Self::OBSIDIAN => t("曜石黑", "Obsidian"),
            Self::OCEAN_BLUE => t("深海蓝", "Ocean Blue"),
            Self::EMERALD => t("松石绿", "Emerald"),
            Self::TWILIGHT_PURPLE => t("暮光紫", "Twilight"),
            Self::WARM_AMBER => t("琥珀橙", "Amber"),
            Self::CRIMSON_ROSE => t("绯红", "Crimson"),
            Self::MIST_SLATE => t("雾岩灰", "Mist Slate"),
            Self::CUSTOM => t("自定义", "Custom"),
        }
    }

    pub fn swatch_hex(self, is_dark: bool, custom_hex: &str) -> String {
        match self {
            Self::OBSIDIAN => if is_dark { "#2F2F2F" } else { "#171717" }.to_string(),
            Self::OCEAN_BLUE => if is_dark { "#2563EB" } else { "#1A56DB" }.to_string(),
            Self::EMERALD => if is_dark { "#109872" } else { "#0F8A68" }.to_string(),
            Self::TWILIGHT_PURPLE => if is_dark { "#6350EC" } else { "#5B46E5" }.to_string(),
            Self::WARM_AMBER => if is_dark { "#C25E0E" } else { "#B45309" }.to_string(),
            Self::CRIMSON_ROSE => if is_dark { "#CA1B46" } else { "#BE123C" }.to_string(),
            Self::MIST_SLATE => if is_dark { "#3A3A3A" } else { "#E8E8E8" }.to_string(),
            Self::CUSTOM => {
                let s = custom_hex.trim();
                if is_valid_hex_color(s) {
                    s.to_string()
                } else {
                    "#2563EB".to_string()
                }
            }
        }
    }
}

pub fn is_valid_hex_color(s: &str) -> bool {
    let t = s.trim();
    t.len() == 7 && t.starts_with('#') && t[1..].chars().all(|c| c.is_ascii_hexdigit())
}

pub fn ticket_status_label(status: &str) -> &'static str {
    match status.trim().to_uppercase().as_str() {
        "RUNNING" => t("执行中", "Running"),
        "DONE" | "COMPLETED" => t("已完成", "Completed"),
        "FAILED" | "ERROR" => t("已失败", "Failed"),
        _ => t("排队中", "Queued"),
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum ChatFontScale {
    COMPACT,
    STANDARD,
    LARGE,
}

impl Default for ChatFontScale {
    fn default() -> Self {
        Self::STANDARD
    }
}

impl ChatFontScale {
    pub fn body_px(self) -> f64 {
        match self {
            Self::COMPACT => 14.5,
            Self::STANDARD => 15.5,
            Self::LARGE => 17.5,
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Self::COMPACT => t("紧凑", "Compact"),
            Self::STANDARD => t("标准", "Standard"),
            Self::LARGE => t("大号", "Large"),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum ActiveDock {
    Chat,
    Bot,
    Panel,
}

impl Default for ActiveDock {
    fn default() -> Self {
        Self::Chat
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ChatSubPage {
    Chat,
    ProjectsHub,
    ProjectOverview,
    ScheduledTasks,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BotSubTab {
    Messages,
    Contacts,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BotViewMode {
    Chat,
    Profile,
    CreateBot,
    CreateGroup,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PanelSection {
    Overview,
    Quota,
    Workspaces,
    Plugins,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum InspectorTab {
    Diff,
    Agents,
    Info,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SettingsCategory {
    Language,
    Appearance,
    Notifications,
    Interaction,
    Hosts,
    Subscriptions,
    ProjectManagement,
    Execution,
    DataStorage,
    About,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum SettingsSubRoute {
    None,
    WorktreeLocation,
    ProjectDetail(String),
    DefaultModel,
    DefaultPermission,
    ArchivedSessions,
}

impl Default for SettingsSubRoute {
    fn default() -> Self {
        Self::None
    }
}

#[allow(non_camel_case_types)]
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum HapticConnectStyle {
    MAGNETIC,
    WARM_PULSE,
    CHARGE_LOCK,
}

impl Default for HapticConnectStyle {
    fn default() -> Self {
        Self::MAGNETIC
    }
}

impl HapticConnectStyle {
    pub const ALL: &'static [Self] = &[Self::MAGNETIC, Self::WARM_PULSE, Self::CHARGE_LOCK];

    pub fn label(self) -> &'static str {
        match self {
            Self::MAGNETIC => t("磁吸", "Magnetic"),
            Self::WARM_PULSE => t("温润", "Warm"),
            Self::CHARGE_LOCK => t("蓄力", "Surge"),
        }
    }
}

#[allow(non_camel_case_types)]
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum MiniProgramScheme {
    DUAL_ACTIVE,
    SCHEME_1_BOT_PULL,
    SCHEME_2_PANEL_FIXED,
}

impl Default for MiniProgramScheme {
    fn default() -> Self {
        Self::DUAL_ACTIVE
    }
}

impl MiniProgramScheme {
    pub const ALL: &'static [Self] = &[
        Self::DUAL_ACTIVE,
        Self::SCHEME_1_BOT_PULL,
        Self::SCHEME_2_PANEL_FIXED,
    ];

    pub fn label(self) -> &'static str {
        match self {
            Self::DUAL_ACTIVE => t("双入口", "Dual Entry"),
            Self::SCHEME_1_BOT_PULL => t("Bot 下拉", "Bot Pull-Down"),
            Self::SCHEME_2_PANEL_FIXED => t("面板常驻", "Panel Pinned"),
        }
    }

    pub fn description(self) -> &'static str {
        match self {
            Self::DUAL_ACTIVE => t(
                "Bot 消息下拉与面板小程序卡片均可唤起",
                "Launch from both Bot pull-down shelf and Panel cards",
            ),
            Self::SCHEME_1_BOT_PULL => t(
                "在 Bot 消息页下拉唤出小程序，面板保持极简",
                "Open mini-apps via Bot pull-down; keep Panel minimal",
            ),
            Self::SCHEME_2_PANEL_FIXED => t(
                "面板小程序卡片常驻，关闭 Bot 下拉入口",
                "Pin mini-apps in Panel; disable Bot pull-down",
            ),
        }
    }
}

#[allow(non_camel_case_types)]
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum WorktreeLocationMode {
    CENTRAL_CACHE,
    SIBLING_DIR,
    REPO_HIDDEN,
}

impl Default for WorktreeLocationMode {
    fn default() -> Self {
        Self::CENTRAL_CACHE
    }
}

impl WorktreeLocationMode {
    pub const ALL: &'static [Self] = &[Self::CENTRAL_CACHE, Self::SIBLING_DIR, Self::REPO_HIDDEN];

    pub fn from_wire(raw: &str) -> Self {
        match raw.trim().to_ascii_uppercase().as_str() {
            "SIBLING_DIR" => Self::SIBLING_DIR,
            "REPO_HIDDEN" => Self::REPO_HIDDEN,
            _ => Self::CENTRAL_CACHE,
        }
    }

    pub fn wire_code(self) -> &'static str {
        match self {
            Self::CENTRAL_CACHE => "CENTRAL_CACHE",
            Self::SIBLING_DIR => "SIBLING_DIR",
            Self::REPO_HIDDEN => "REPO_HIDDEN",
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Self::CENTRAL_CACHE => t("独立缓存目录", "Central Cache"),
            Self::SIBLING_DIR => t("项目同级目录", "Sibling Directory"),
            Self::REPO_HIDDEN => t("仓库内子目录", "Hidden Repo Subdir"),
        }
    }

    pub fn path_hint(self) -> &'static str {
        match self {
            Self::CENTRAL_CACHE => "~/.milo/worktrees/<project>",
            Self::SIBLING_DIR => "../<project>-worktrees",
            Self::REPO_HIDDEN => "<project>/.worktrees",
        }
    }

    pub fn description(self) -> &'static str {
        match self {
            Self::CENTRAL_CACHE => t(
                "集中存放在用户隐藏缓存目录，保持主工作区目录整洁",
                "Store centrally in a hidden cache directory to keep your workspace clean",
            ),
            Self::SIBLING_DIR => t(
                "在项目文件夹旁创建同级目录，便于宿主机终端就近切换",
                "Create sibling directories next to your project for easy IDE comparison",
            ),
            Self::REPO_HIDDEN => t(
                "收纳在仓库内部隐藏子目录并自动写入本地忽略规则",
                "Keep inside a hidden repo subfolder with automatic gitignore rules",
            ),
        }
    }
}

pub fn build_default_project_path(root_path: &str, project_name: &str) -> String {
    let base = root_path.trim().trim_end_matches('/');
    let effective_base = if base.is_empty() { "~/Workspace" } else { base };
    let slug: String = project_name
        .trim()
        .chars()
        .map(|c| if c == '/' || c == '\\' { '-' } else { c })
        .collect();
    if slug.is_empty() {
        effective_base.to_string()
    } else {
        format!("{effective_base}/{slug}")
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct SavedRemoteHost {
    #[serde(default, deserialize_with = "de_null_default")]
    pub server_id: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub name: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub os_kind: String,
    #[serde(default, deserialize_with = "de_null_default")]
    pub ws_url: String,
    #[serde(default)]
    pub device_token: Option<String>,
    #[serde(default)]
    pub host_pub_key: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct DesktopPrefs {
    pub app_language: AppLanguage,
    pub theme_mode: ThemeMode,
    /// OS dark-mode state recorded when the user explicitly picked a manual LIGHT/DARK override.
    /// If the OS switches away from this baseline (live or while closed), system takes highest
    /// priority and automatically restores ThemeMode::SYSTEM.
    #[serde(default)]
    pub theme_override_system_is_dark: Option<bool>,
    pub theme_color_preset: ThemeColorPreset,
    pub custom_theme_color_hex: String,
    pub chat_font_scale: ChatFontScale,
    #[serde(default = "default_true_pref")]
    pub code_word_wrap: bool,
    pub sidebar_open: bool,
    pub right_pane_open: bool,
    pub daemon_ws_url: String,
    pub remote_device_token: Option<String>,
    pub remote_host_pub_key: Option<String>,
    pub remote_host_name: Option<String>,
    #[serde(default)]
    pub saved_remote_hosts: Vec<SavedRemoteHost>,
    pub show_archived: bool,
    pub notify_on_approval: bool,
    pub notify_on_complete: bool,
    #[serde(default = "default_true_pref")]
    pub keep_background_stream_alive: bool,
    #[serde(default = "default_true_pref")]
    pub haptics_enabled: bool,
    #[serde(default)]
    pub haptic_connect_style: HapticConnectStyle,
    #[serde(default)]
    pub mini_program_scheme: MiniProgramScheme,
    #[serde(default)]
    pub show_other_devices: bool,
    #[serde(default)]
    pub recent_searches: Vec<String>,
}

fn default_true_pref() -> bool {
    true
}

impl Default for DesktopPrefs {
    fn default() -> Self {
        Self {
            app_language: AppLanguage::ZH_CN,
            theme_mode: ThemeMode::SYSTEM,
            theme_override_system_is_dark: None,
            theme_color_preset: ThemeColorPreset::OBSIDIAN,
            custom_theme_color_hex: "#2563EB".to_string(),
            chat_font_scale: ChatFontScale::STANDARD,
            code_word_wrap: true,
            sidebar_open: true,
            right_pane_open: false,
            daemon_ws_url: "ws://127.0.0.1:8787/ws".to_string(),
            remote_device_token: None,
            remote_host_pub_key: None,
            remote_host_name: None,
            saved_remote_hosts: Vec::new(),
            show_archived: false,
            notify_on_approval: true,
            notify_on_complete: true,
            keep_background_stream_alive: true,
            haptics_enabled: true,
            haptic_connect_style: HapticConnectStyle::MAGNETIC,
            mini_program_scheme: MiniProgramScheme::DUAL_ACTIVE,
            show_other_devices: false,
            recent_searches: Vec::new(),
        }
    }
}

// ============================================================================
// Unified 9-Category Global Search Models (Parity with Android & macOS)
// ============================================================================

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SearchCategory {
    All,
    Chats,
    Bots,
    Images,
    Documents,
    Projects,
    Tasks,
    MiniPrograms,
    Tools,
}

impl SearchCategory {
    pub const ALL: &'static [SearchCategory] = &[
        SearchCategory::All,
        SearchCategory::Chats,
        SearchCategory::Bots,
        SearchCategory::Images,
        SearchCategory::Documents,
        SearchCategory::Projects,
        SearchCategory::Tasks,
        SearchCategory::MiniPrograms,
        SearchCategory::Tools,
    ];

    pub fn label(&self) -> &'static str {
        match self {
            SearchCategory::All => t("全部", "All"),
            SearchCategory::Chats => t("聊天", "Chats"),
            SearchCategory::Bots => "Bot",
            SearchCategory::Images => t("图像", "Images"),
            SearchCategory::Documents => t("文档", "Documents"),
            SearchCategory::Projects => t("项目", "Projects"),
            SearchCategory::Tasks => t("任务", "Tasks"),
            SearchCategory::MiniPrograms => t("小程序", "Mini Apps"),
            SearchCategory::Tools => t("工具", "Tools"),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SearchImageSource {
    StudioArtwork,
    ChatAttachment,
    BotAttachment,
}

impl SearchImageSource {
    pub fn label(&self) -> &'static str {
        match self {
            SearchImageSource::StudioArtwork => t("AI 绘画", "AI Drawing"),
            SearchImageSource::ChatAttachment => t("聊天图片", "Chat Image"),
            SearchImageSource::BotAttachment => t("Bot 图片", "Bot Image"),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SearchImageScopeFilter {
    All,
    StudioOnly,
    ConversationOnly,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SearchBotScopeFilter {
    All,
    ContactsOnly,
    MessagesOnly,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SearchToolScopeFilter {
    All,
    StudiosOnly,
    EnabledPluginsOnly,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SearchFilterOptions {
    pub include_archived_chats: bool,
    pub image_scope: SearchImageScopeFilter,
    pub bot_scope: SearchBotScopeFilter,
    pub tool_scope: SearchToolScopeFilter,
}

impl Default for SearchFilterOptions {
    fn default() -> Self {
        Self {
            include_archived_chats: true,
            image_scope: SearchImageScopeFilter::All,
            bot_scope: SearchBotScopeFilter::All,
            tool_scope: SearchToolScopeFilter::All,
        }
    }
}

#[derive(Debug, Clone, PartialEq)]
pub struct SearchBotMessageHit {
    pub id: String,
    pub conversation_id: String,
    pub conversation_title: String,
    pub is_group: bool,
    pub topic_id: Option<String>,
    pub topic_title: Option<String>,
    pub side_chat_id: Option<String>,
    pub side_chat_title: Option<String>,
    pub bubble_id: String,
    pub sender_name: String,
    pub speaker_bot: Option<BotContact>,
    pub snippet: String,
    pub timestamp: String,
    pub created_at_ms: i64,
}

#[derive(Debug, Clone, PartialEq)]
pub struct SearchImageHit {
    pub id: String,
    pub title: String,
    pub subtitle: String,
    pub source: SearchImageSource,
    pub file_name: String,
    pub local_path: Option<String>,
    pub remote_path: Option<String>,
    pub session_id: Option<String>,
    pub bot_conversation_id: Option<String>,
    pub bot_topic_id: Option<String>,
    pub bot_side_chat_id: Option<String>,
    pub created_at_ms: i64,
}

#[derive(Debug, Clone, PartialEq)]
pub struct SearchDocumentHit {
    pub id: String,
    pub title: String,
    pub subtitle: String,
    pub extension_badge: String,
    pub local_path: Option<String>,
    pub remote_path: Option<String>,
    pub diff_path: Option<String>,
    pub session_id: Option<String>,
    pub bot_conversation_id: Option<String>,
    pub bot_topic_id: Option<String>,
    pub bot_side_chat_id: Option<String>,
    pub created_at_ms: i64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MiniProgramCatalogItem {
    pub id: String,
    pub name_zh: &'static str,
    pub name_en: &'static str,
    pub category_zh: &'static str,
    pub category_en: &'static str,
    pub summary_zh: &'static str,
    pub summary_en: &'static str,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SearchToolKind {
    Studio,
    Plugin,
}

#[derive(Debug, Clone, PartialEq)]
pub struct SearchToolHit {
    pub id: String,
    pub kind: SearchToolKind,
    pub target_id: String,
    pub title: String,
    pub subtitle: String,
    pub badge: String,
    pub is_enabled: bool,
}

#[derive(Debug, Clone, Default)]
pub struct WorkspaceSearchResult {
    pub sessions: Vec<ChatSession>,
    pub session_snippets: HashMap<String, String>,
    pub bots: Vec<BotContact>,
    pub bot_messages: Vec<SearchBotMessageHit>,
    pub images: Vec<SearchImageHit>,
    pub documents: Vec<SearchDocumentHit>,
    pub projects: Vec<Project>,
    pub scheduled_tasks: Vec<ScheduledTask>,
    pub mini_programs: Vec<MiniProgramCatalogItem>,
    pub tools: Vec<SearchToolHit>,
}

impl WorkspaceSearchResult {
    pub fn is_empty(&self) -> bool {
        self.sessions.is_empty()
            && self.bots.is_empty()
            && self.bot_messages.is_empty()
            && self.images.is_empty()
            && self.documents.is_empty()
            && self.projects.is_empty()
            && self.scheduled_tasks.is_empty()
            && self.mini_programs.is_empty()
            && self.tools.is_empty()
    }
}

// ============================================================================
// Localized Labels & Constants (aligned with SeedData.swift & DESIGN_SYSTEM.md)
// ============================================================================

pub fn effort_label(effort: &str) -> &'static str {
    match effort.to_uppercase().as_str() {
        "NONE" => t("无思考", "Off"),
        "MINIMAL" => t("极简", "Minimal"),
        "LOW" => t("低", "Low"),
        "MEDIUM" => t("中", "Medium"),
        "HIGH" => t("高", "High"),
        "XHIGH" => t("超高", "Extra High"),
        "MAX" => t("最高", "Max"),
        "ULTRA" => t("极限", "Ultra"),
        _ => t("中", "Medium"),
    }
}

pub fn effort_hint(effort: &str) -> &'static str {
    match effort.to_uppercase().as_str() {
        "NONE" => t(
            "关闭扩展思考，直出即时响应",
            "Skip extended thinking for instant answers",
        ),
        "MINIMAL" => t(
            "极轻量思考预算，优先毫秒级首字延迟",
            "Minimal budget prioritizing fastest first token",
        ),
        "LOW" => t(
            "轻量思考链，适合日常问答与快速修改",
            "Light reasoning for quick Q&A and small edits",
        ),
        "MEDIUM" => t(
            "均衡思考深度，兼顾响应速度与推理质量",
            "Balanced speed and reasoning quality",
        ),
        "HIGH" => t(
            "深度多步思考，适合复杂工程分析与调试",
            "Deep multi-step reasoning for complex engineering",
        ),
        "XHIGH" => t(
            "超深推理预算，系统级架构推演与多步长程验证",
            "Extra-deep reasoning for system architecture & verification",
        ),
        "MAX" => t(
            "最大思考预算，全面审查复杂依赖与并发路径",
            "Maximum budget for complex dependencies & concurrency",
        ),
        "ULTRA" => t(
            "突破常规限制的极致思考预算，全力攻克高难度推理",
            "Extreme thinking budget for the toughest problems",
        ),
        _ => t(
            "均衡思考深度，兼顾响应速度与推理质量",
            "Balanced speed and reasoning quality",
        ),
    }
}

pub fn permission_label(perm: &str) -> (&'static str, &'static str) {
    match perm.to_uppercase().as_str() {
        "READ_ONLY" => (
            t("只读", "Read-Only"),
            t("仅阅读，不改文件或执行命令", "Read only; no edits or shell"),
        ),
        "APPROVAL" => (
            t("需审批", "Ask Approval"),
            t(
                "改文件或执行命令前先确认",
                "Ask before editing files or running shell",
            ),
        ),
        "AUTO_EDIT" => (
            t("自动编辑", "Auto Edit"),
            t("仅读改文件，不执行命令", "Edit files only; no shell"),
        ),
        "FULL_ACCESS" => (
            t("完全访问", "Full Access"),
            t(
                "允许读写文件与执行命令",
                "Allow file edits and shell commands",
            ),
        ),
        _ => (
            t("需审批", "Ask Approval"),
            t(
                "改文件或执行命令前先确认",
                "Ask before editing files or running shell",
            ),
        ),
    }
}

pub fn discussion_mode_label(mode: &str) -> (&'static str, &'static str) {
    match mode.to_uppercase().as_str() {
        "PARALLEL" => (
            t("并行会诊", "Parallel"),
            t(
                "全员各自独立输出视角方案",
                "Every bot answers independently in parallel",
            ),
        ),
        "ROUNDTABLE" => (
            t("圆桌轮流", "Roundtable"),
            t(
                "按顺序接力讨论推进共识",
                "Bots take turns building consensus",
            ),
        ),
        "BLIND_REVIEW" => (
            t("独立盲评", "Blind Review"),
            t(
                "首轮独立审阅后再交叉复核",
                "Independent first pass, then cross-review",
            ),
        ),
        _ => (
            t("指定回应", "Mention Only"),
            t(
                "仅被 @ 或点选的助手回应",
                "Only @mentioned or selected bots reply",
            ),
        ),
    }
}

pub fn default_model_catalog() -> Vec<ModelOption> {
    vec![
        ModelOption {
            provider: "Antigravity".into(),
            slug: Some("gemini-3-pro".into()),
            name: "Gemini 3 Pro".into(),
            tag: "旗舰推理".into(),
            context_window_tokens: 1_000_000,
            supported_efforts: vec!["LOW".into(), "MEDIUM".into(), "HIGH".into(), "XHIGH".into()],
            default_effort: "HIGH".into(),
            supports_fast_mode: false,
            fast_mode_hint: None,
        },
        ModelOption {
            provider: "Claude".into(),
            slug: Some("claude-opus-4-6".into()),
            name: "Claude 4.6 Opus".into(),
            tag: "旗舰深度".into(),
            context_window_tokens: 200_000,
            supported_efforts: vec!["LOW".into(), "MEDIUM".into(), "HIGH".into(), "MAX".into()],
            default_effort: "HIGH".into(),
            supports_fast_mode: true,
            fast_mode_hint: Some("Claude 极速输出通道".into()),
        },
        ModelOption {
            provider: "Claude".into(),
            slug: Some("claude-sonnet-4-6".into()),
            name: "Claude 4.6 Sonnet".into(),
            tag: "主力高速".into(),
            context_window_tokens: 200_000,
            supported_efforts: vec!["NONE".into(), "LOW".into(), "MEDIUM".into(), "HIGH".into()],
            default_effort: "MEDIUM".into(),
            supports_fast_mode: false,
            fast_mode_hint: None,
        },
        ModelOption {
            provider: "ChatGPT".into(),
            slug: Some("gpt-5.4".into()),
            name: "GPT-5.4".into(),
            tag: "全能均衡".into(),
            context_window_tokens: 256_000,
            supported_efforts: vec!["LOW".into(), "MEDIUM".into(), "HIGH".into(), "MAX".into()],
            default_effort: "MEDIUM".into(),
            supports_fast_mode: true,
            fast_mode_hint: Some("ChatGPT 优先算力通道".into()),
        },
        ModelOption {
            provider: "DeepSeek".into(),
            slug: Some("deepseek-reasoner".into()),
            name: "DeepSeek R1".into(),
            tag: "深度思考".into(),
            context_window_tokens: 128_000,
            supported_efforts: vec!["MEDIUM".into(), "HIGH".into()],
            default_effort: "HIGH".into(),
            supports_fast_mode: false,
            fast_mode_hint: None,
        },
    ]
}

pub fn slash_commands() -> Vec<(&'static str, &'static str, &'static str)> {
    vec![
        (
            "/plan",
            t("计划模式", "Plan Mode"),
            t("开启/关闭只读规划模式", "Toggle read-only planning mode"),
        ),
        (
            "/agents",
            t("多 Agent 协同", "Multi-Agent"),
            t(
                "开启/关闭多子代理并行协作",
                "Toggle parallel subagent collaboration",
            ),
        ),
        (
            "/compact",
            t("压缩上下文", "Compact Context"),
            t(
                "提炼摘要并释放上下文 Token",
                "Summarize history to free context tokens",
            ),
        ),
        (
            "/new",
            t("新对话", "New Chat"),
            t("创建一条空白对话", "Start a fresh blank conversation"),
        ),
        (
            "/model",
            t("切换模型", "Switch Model"),
            t("打开模型与思考深度选择器", "Open model & reasoning selector"),
        ),
        (
            "/fast",
            t("Fast 模式", "Fast Mode"),
            t("切换极速生成通道", "Toggle fast generation lane"),
        ),
        (
            "/schedule",
            t("定时任务", "Scheduled Task"),
            t(
                "为当前会话创建定时执行任务",
                "Create a recurring task for this chat",
            ),
        ),
        (
            "/fork",
            t("分叉对话", "Fork Chat"),
            t("从当前对话复制新分支", "Branch a new conversation from here"),
        ),
        (
            "/clear",
            t("清空消息", "Clear Messages"),
            t(
                "清空当前会话所有历史消息",
                "Clear all messages in this chat",
            ),
        ),
    ]
}

pub fn estimate_tokens(text: &str) -> usize {
    if text.is_empty() {
        return 0;
    }
    let mut cjk = 0usize;
    let mut ascii_bytes = 0usize;
    for ch in text.chars() {
        if ('\u{4E00}'..='\u{9FFF}').contains(&ch)
            || ('\u{3000}'..='\u{303F}').contains(&ch)
            || ('\u{FF00}'..='\u{FFEF}').contains(&ch)
        {
            cjk += 1;
        } else {
            ascii_bytes += ch.len_utf8();
        }
    }
    (cjk * 3 / 2) + (ascii_bytes / 4) + 1
}

fn is_cron_field_token(tok: &str) -> bool {
    !tok.is_empty()
        && tok
            .chars()
            .all(|c| c.is_ascii_digit() || matches!(c, '*' | '/' | '-' | ','))
}

fn is_five_field_cron(expr: &str) -> bool {
    let parts: Vec<&str> = expr.split_whitespace().collect();
    parts.len() == 5 && parts.iter().all(|t| is_cron_field_token(t))
}

fn humanize_five_field_cron(expr: &str, english: bool) -> String {
    let parts: Vec<&str> = expr.split_whitespace().collect();
    if parts.len() != 5 || !parts.iter().all(|t| is_cron_field_token(t)) {
        return expr.trim().to_string();
    }
    let (min_f, hour_f, dom_f, mon_f, dow_f) = (parts[0], parts[1], parts[2], parts[3], parts[4]);

    if let Some(step_s) = min_f.strip_prefix("*/") {
        if hour_f == "*" && dom_f == "*" && mon_f == "*" && dow_f == "*" {
            if let Ok(n) = step_s.parse::<u32>() {
                if n > 0 {
                    return if english {
                        format!("Every {n}m")
                    } else {
                        format!("每 {n} 分钟")
                    };
                }
            }
        }
    }
    let min_val = min_f.parse::<u32>().ok();
    if let Some(step_s) = hour_f.strip_prefix("*/") {
        if dom_f == "*" && mon_f == "*" && dow_f == "*" {
            if let Ok(n) = step_s.parse::<u32>() {
                if n > 0 {
                    if let Some(m) = min_val.filter(|&m| m > 0 && m < 60) {
                        return if english {
                            format!("Every {n}h (:{m:02})")
                        } else {
                            format!("每 {n} 小时 (:{m:02})")
                        };
                    }
                    return if english {
                        format!("Every {n}h")
                    } else {
                        format!("每 {n} 小时")
                    };
                }
            }
        }
    }
    if hour_f == "*" && dom_f == "*" && mon_f == "*" && dow_f == "*" {
        return match min_val {
            Some(0) => {
                if english {
                    "Hourly".to_string()
                } else {
                    "每小时整点".to_string()
                }
            }
            Some(m) if m < 60 => {
                if english {
                    format!("Hourly (:{m:02})")
                } else {
                    format!("每小时 :{m:02}")
                }
            }
            _ => {
                if english {
                    "Hourly".to_string()
                } else {
                    "每小时".to_string()
                }
            }
        };
    }
    if let (Some(m), Ok(h)) = (min_val, hour_f.parse::<u32>()) {
        if m < 60 && h < 24 {
            let hm = format!("{h:02}:{m:02}");
            if dom_f == "*" && mon_f == "*" {
                if dow_f == "*" {
                    return if english {
                        format!("Daily {hm}")
                    } else {
                        format!("每天 {hm}")
                    };
                }
                if dow_f == "1-5" {
                    return if english {
                        format!("Weekdays {hm}")
                    } else {
                        format!("工作日 {hm}")
                    };
                }
                if matches!(dow_f, "0,6" | "6,0" | "6,7" | "7,6" | "6-7") {
                    return if english {
                        format!("Weekends {hm}")
                    } else {
                        format!("周末 {hm}")
                    };
                }
                let raw_parts: Vec<&str> = dow_f.split(',').map(str::trim).collect();
                let mut names: Vec<&str> = Vec::new();
                let mut all_ok = !raw_parts.is_empty();
                for rp in raw_parts {
                    let mapped = match rp.parse::<u32>() {
                        Ok(0) | Ok(7) => Some(if english { "Sun" } else { "日" }),
                        Ok(1) => Some(if english { "Mon" } else { "一" }),
                        Ok(2) => Some(if english { "Tue" } else { "二" }),
                        Ok(3) => Some(if english { "Wed" } else { "三" }),
                        Ok(4) => Some(if english { "Thu" } else { "四" }),
                        Ok(5) => Some(if english { "Fri" } else { "五" }),
                        Ok(6) => Some(if english { "Sat" } else { "六" }),
                        _ => None,
                    };
                    if let Some(nm) = mapped {
                        names.push(nm);
                    } else {
                        all_ok = false;
                        break;
                    }
                }
                if all_ok && !names.is_empty() {
                    return if english {
                        format!("{} {hm}", names.join("/"))
                    } else {
                        format!("每周{} {hm}", names.join("、"))
                    };
                }
            }
            if let Ok(dom_val) = dom_f.parse::<u32>() {
                if (1..=31).contains(&dom_val) && dow_f == "*" {
                    if mon_f == "*" {
                        return if english {
                            format!("Monthly Day {dom_val} {hm}")
                        } else {
                            format!("每月 {dom_val} 日 {hm}")
                        };
                    }
                    if let Ok(mon_val) = mon_f.parse::<u32>() {
                        if (1..=12).contains(&mon_val) {
                            return if english {
                                format!("Yearly {mon_val}/{dom_val} {hm}")
                            } else {
                                format!("每年 {mon_val} 月 {dom_val} 日 {hm}")
                            };
                        }
                    }
                }
            }
            return if english {
                format!("Scheduled {hm}")
            } else {
                format!("定时 {hm}")
            };
        }
    }
    if english {
        "Scheduled".to_string()
    } else {
        "定时计划".to_string()
    }
}

/// Converts raw 5-field cron expressions (including `<cron> · <title>` compound strings)
/// into human-readable schedule descriptions with zero asterisks.
pub fn format_cron_label_for_display(raw: &str, english: bool) -> String {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return String::new();
    }
    if is_five_field_cron(trimmed) {
        return humanize_five_field_cron(trimmed, english);
    }
    for sep in [" · ", "·", " - ", " — "] {
        if let Some((left, right)) = trimmed.split_once(sep) {
            let l = left.trim();
            let r = right.trim();
            if is_five_field_cron(l) {
                let human = humanize_five_field_cron(l, english);
                return if r.is_empty() {
                    human
                } else {
                    format!("{human} · {r}")
                };
            }
        }
    }
    let tokens: Vec<&str> = trimmed.split_whitespace().collect();
    if tokens.len() > 5 {
        let prefix = tokens[..5].join(" ");
        if is_five_field_cron(&prefix) {
            let rest = tokens[5..]
                .join(" ")
                .trim_start_matches(['·', '-', '—', ' '])
                .to_string();
            let human = humanize_five_field_cron(&prefix, english);
            return if rest.is_empty() {
                human
            } else {
                format!("{human} · {rest}")
            };
        }
    }
    if !english {
        return trimmed.to_string();
    }
    match trimmed {
        "每天 09:30 晨间简报" => "Daily 09:30 Morning Briefing".to_string(),
        "每天 18:00 日终总结" => "Daily 18:00 Daily Summary".to_string(),
        "每 4 小时健康巡检" => "Every 4h Health Check".to_string(),
        "工作日 09:30 晨间拆解" => "Weekdays 09:30 Morning Plan".to_string(),
        _ => trimmed.to_string(),
    }
}

pub fn proactive_effective_today_sent(count: i32, last_sent_at_ms: i64) -> i32 {
    if count <= 0 || last_sent_at_ms <= 0 {
        return 0;
    }
    let Some(sent_utc) = chrono::DateTime::<chrono::Utc>::from_timestamp_millis(last_sent_at_ms) else {
        return 0;
    };
    let sent_local = sent_utc.with_timezone(&chrono::Local);
    let now_local = chrono::Local::now();
    if sent_local.date_naive() == now_local.date_naive() {
        count
    } else {
        0
    }
}

pub fn proactive_estimated_gap_label(daily_limit: i32, quiet_hours: &str, english: bool) -> String {
    let limit = daily_limit.clamp(1, 12);
    let mut active_min: i32 = 24 * 60;
    let trimmed = quiet_hours.trim();
    if !trimmed.is_empty()
        && !trimmed.eq_ignore_ascii_case("OFF")
        && !trimmed.eq_ignore_ascii_case("NONE")
        && trimmed != "关闭"
    {
        if let Some((a, b)) = trimmed.split_once('-') {
            let parse_hm = |raw: &str| -> Option<i32> {
                let (hs, ms) = raw.trim().split_once(':')?;
                let h: i32 = hs.trim().parse().ok()?;
                let m: i32 = ms.trim().parse().ok()?;
                if (0..=23).contains(&h) && (0..=59).contains(&m) {
                    Some(h * 60 + m)
                } else {
                    None
                }
            };
            if let (Some(sm), Some(em)) = (parse_hm(a), parse_hm(b)) {
                if sm != em {
                    let quiet = if sm < em { em - sm } else { 24 * 60 - sm + em };
                    active_min = (24 * 60 - quiet).max(120);
                }
            }
        }
    }
    let gap_min = (((active_min as f64) / (limit as f64)) * 0.65).round() as i32;
    let gap_min = gap_min.clamp(30, 360);
    if gap_min < 60 {
        return if english {
            format!("~{gap_min}m gap")
        } else {
            format!("约每 {gap_min} 分钟")
        };
    }
    let h = gap_min / 60;
    let m = gap_min % 60;
    if m == 0 {
        if english {
            format!("~{h}h gap")
        } else {
            format!("约每 {h} 小时")
        }
    } else if english {
        format!("~{h}h {m}m gap")
    } else {
        format!("约每 {h} 小时 {m} 分")
    }
}

/// Builds a concise single-line quote excerpt (<= 56 chars) from any BotChatBubble,
/// falling back across ForwardRecord, QuestionCard, ApprovalCard, TakeoverCard, RunDiffCard,
/// and Attachments so quote-replies always carry meaningful preview metadata.
pub const MILO_REF_CONTEXT_OPEN: &str = "<milo_ref_context>";
pub const MILO_REF_CONTEXT_CLOSE: &str = "</milo_ref_context>";

pub fn strip_milo_ref_context(raw: &str) -> String {
    let trimmed = raw.trim();
    let steer_prefix = "[引导当前任务] ";
    let has_steer = trimmed.starts_with(steer_prefix);
    let rest = if has_steer {
        trimmed.trim_start_matches(steer_prefix).trim()
    } else {
        trimmed
    };
    if !rest.starts_with(MILO_REF_CONTEXT_OPEN) {
        return raw.to_string();
    }
    let Some(end_idx) = rest.find(MILO_REF_CONTEXT_CLOSE) else {
        return raw.to_string();
    };
    let after = rest[end_idx + MILO_REF_CONTEXT_CLOSE.len()..].trim();
    if has_steer && !after.is_empty() && !after.starts_with(steer_prefix) {
        format!("{steer_prefix}{after}")
    } else {
        after.to_string()
    }
}

pub fn is_milo_version_at_least(raw: &str, min_major: u32, min_minor: u32, min_patch: u32) -> bool {
    let clean = raw
        .trim()
        .trim_start_matches('v')
        .trim_start_matches('V');
    if clean.is_empty() {
        return false;
    }
    let nums: Vec<u32> = clean
        .split(['.', '-'])
        .take(3)
        .filter_map(|p| p.parse::<u32>().ok())
        .collect();
    if nums.len() < 3 {
        return false;
    }
    if nums[0] != min_major {
        return nums[0] > min_major;
    }
    if nums[1] != min_minor {
        return nums[1] > min_minor;
    }
    nums[2] >= min_patch
}

pub fn format_bot_bubble_body_for_model(b: &BotChatBubble) -> String {
    let mut body = strip_milo_ref_context(&b.text).trim().to_string();
    if let Some(ref fw) = b.forward_record {
        if !fw.lines.is_empty() {
            let title = if fw.title.trim().is_empty() {
                "聊天记录"
            } else {
                fw.title.trim()
            };
            let lines_txt: Vec<String> = fw
                .lines
                .iter()
                .take(30)
                .map(|l| l.trim())
                .filter(|l| !l.is_empty())
                .map(|l| format!("- {l}"))
                .collect();
            let suffix = if fw.lines.len() > 30 {
                format!("\n…（共 {} 条）", fw.lines.len())
            } else {
                String::new()
            };
            let block: String = format!("[转发聊天记录 · {title}]\n{}{suffix}", lines_txt.join("\n"))
                .chars()
                .take(1800)
                .collect();
            let placeholder = format!("[聊天记录] {title}");
            body = if body.is_empty() || body == placeholder {
                block
            } else {
                format!("{body}\n\n{block}")
            };
        }
    }
    if !b.is_from_user {
        if let Some(ref qc) = b.question_card {
            if !qc.question.trim().is_empty() {
                let opts = if qc.options.is_empty() {
                    String::new()
                } else {
                    format!("（选项：{}）", qc.options.join(" / "))
                };
                let chosen = qc
                    .selected_option
                    .as_deref()
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .map(|s| format!("，用户已选：{s}"))
                    .unwrap_or_default();
                let qline = format!("[附确认问题：{}{opts}{chosen}]", qc.question.trim());
                body = if body.is_empty() {
                    qline
                } else {
                    format!("{body}\n{qline}")
                };
            }
        }
    }
    if body.is_empty() && !b.attachments.is_empty() {
        let names: Vec<&str> = b
            .attachments
            .iter()
            .map(|a| a.name.trim())
            .filter(|n| !n.is_empty())
            .collect();
        if !names.is_empty() {
            body = format!("[附件：{}]", names.join("、"));
        }
    }
    body
}

pub fn build_legacy_remote_ref_context_envelope(
    user_text: &str,
    conv: &BotConversation,
    bots: &[BotContact],
    reply_quote: Option<&BotReplyQuote>,
) -> String {
    let clean_user = strip_milo_ref_context(user_text).trim().to_string();
    let scope_msgs: &[BotChatBubble] = if let Some(ref tid) = conv.active_topic_id {
        conv.topics
            .iter()
            .find(|t| &t.id == tid)
            .map(|t| t.messages.as_slice())
            .unwrap_or(conv.messages.as_slice())
    } else if let Some(ref sid) = conv.active_side_chat_id {
        conv.side_chats
            .iter()
            .find(|s| &s.id == sid)
            .map(|s| s.messages.as_slice())
            .unwrap_or(conv.messages.as_slice())
    } else {
        conv.messages.as_slice()
    };

    let find_bubble = |bid: &str| -> Option<&BotChatBubble> {
        let target_id = bid.trim();
        if target_id.is_empty() {
            return None;
        }
        scope_msgs
            .iter()
            .rev()
            .find(|m| m.id == target_id)
            .or_else(|| conv.messages.iter().rev().find(|m| m.id == target_id))
            .or_else(|| {
                conv.topics
                    .iter()
                    .flat_map(|t| t.messages.iter().rev())
                    .find(|m| m.id == target_id)
            })
            .or_else(|| {
                conv.side_chats
                    .iter()
                    .flat_map(|s| s.messages.iter().rev())
                    .find(|m| m.id == target_id)
            })
    };

    let is_oob = |b: &BotChatBubble| -> bool {
        if !b.proactive_kind.trim().is_empty() {
            return true;
        }
        let id = b.id.trim();
        id.starts_with("ba_pr")
            || id.starts_with("ba_rt")
            || id.starts_with("ba_tk")
            || id.starts_with("ba_btk")
            || id.starts_with("bu_fw")
            || b.forward_record.is_some()
    };

    let mut blocks: Vec<String> = Vec::new();
    let quoted_id = reply_quote.map(|r| r.bubble_id.trim()).unwrap_or("");
    let mut oob: Vec<&BotChatBubble> = Vec::new();
    for b in scope_msgs.iter().rev() {
        if b.is_context_reset_marker {
            break;
        }
        if !b.is_from_user && !is_oob(b) && b.delivery_status == "REPLIED" {
            break;
        }
        if is_oob(b) || b.is_from_user {
            if !quoted_id.is_empty() && b.id == quoted_id {
                continue;
            }
            oob.push(b);
            if oob.len() >= 8 {
                break;
            }
        }
    }
    if !oob.is_empty() {
        oob.reverse();
        let bot_name = bots
            .iter()
            .find(|bt| bt.id == conv.bot_id)
            .map(|bt| bt.name.as_str())
            .filter(|n| !n.trim().is_empty())
            .unwrap_or(if conv.title.trim().is_empty() {
                "助手"
            } else {
                conv.title.as_str()
            });
        let mut lines = vec![
            "[会话增量上下文同步：以下消息是在上一轮已完成会话之后新增的主动消息、转发记录或尚未完成的提问，当前会话历史尚未包含其原文，请结合这些原文回应用户]".to_string(),
        ];
        let mut has_entry = false;
        for b in oob {
            let body: String = format_bot_bubble_body_for_model(b).chars().take(2000).collect();
            if body.trim().is_empty() {
                continue;
            }
            has_entry = true;
            if b.is_from_user && (b.forward_record.is_some() || b.id.starts_with("bu_fw")) {
                lines.push("- 用户刚才转发进对话的记录：".to_string());
            } else if b.is_from_user {
                lines.push("- 用户上一条尚未执行完的消息：".to_string());
            } else if !b.proactive_kind.trim().is_empty() || b.id.starts_with("ba_pr") {
                lines.push(format!("- 你（{bot_name}）刚才主动发给用户的消息："));
            } else if b.id.starts_with("ba_rt") {
                lines.push(format!("- 你（{bot_name}）刚才发送给用户的定时巡检提醒："));
            } else {
                lines.push(format!("- 你（{bot_name}）刚才发送的系统消息："));
            }
            for l in body.replace("\r\n", "\n").split('\n') {
                lines.push(format!("  > {l}"));
            }
        }
        if has_entry {
            blocks.push(lines.join("\n"));
        }
    }

    if let Some(rq) = reply_quote {
        let target = find_bubble(&rq.bubble_id);
        let raw_sender = rq.sender_name.trim();
        let sender = if raw_sender == "我" || raw_sender.eq_ignore_ascii_case("me") {
            "用户".to_string()
        } else if !raw_sender.is_empty() {
            raw_sender.to_string()
        } else if let Some(t) = target {
            if t.is_from_user {
                "用户".to_string()
            } else {
                let spk = t.speaker_bot_id.as_deref().unwrap_or(&conv.bot_id);
                bots.iter()
                    .find(|bt| bt.id == spk)
                    .map(|bt| bt.name.clone())
                    .unwrap_or_else(|| "助手".to_string())
            }
        } else {
            String::new()
        };
        let origin_tag = if let Some(t) = target {
            if !t.proactive_kind.trim().is_empty() || t.id.starts_with("ba_pr") {
                "（主动消息）"
            } else if t.id.starts_with("ba_rt") {
                "（定时巡检消息）"
            } else {
                ""
            }
        } else {
            ""
        };
        let quoted_txt = if let Some(t) = target {
            let full: String = format_bot_bubble_body_for_model(t).chars().take(2400).collect();
            let exc = rq.excerpt.trim();
            if !exc.is_empty() && !full.contains(exc.trim_end_matches('…')) {
                if full.is_empty() {
                    exc.to_string()
                } else {
                    format!("{full}\n[引用焦点：{exc}]")
                }
            } else {
                full
            }
        } else {
            rq.excerpt.trim().to_string()
        };
        if !quoted_txt.is_empty() || !sender.is_empty() {
            let mut qlines = Vec::new();
            if sender.is_empty() {
                qlines.push(format!("[引用回复原文{origin_tag}]"));
            } else {
                qlines.push(format!("[引用回复 {sender}{origin_tag} 的原文]"));
            }
            for l in quoted_txt.replace("\r\n", "\n").split('\n') {
                qlines.push(format!("> {l}"));
            }
            blocks.push(qlines.join("\n"));
        }
    }

    if blocks.is_empty() {
        return clean_user;
    }
    let header = format!(
        "{MILO_REF_CONTEXT_OPEN}\n{}\n{MILO_REF_CONTEXT_CLOSE}",
        blocks.join("\n\n")
    );
    if clean_user.is_empty() {
        header
    } else {
        format!("{header}\n{clean_user}")
    }
}

pub fn bot_bubble_quote_excerpt(b: &BotChatBubble, english: bool) -> String {
    let raw = if let Some(ref fw) = b.forward_record {
        if !fw.title.trim().is_empty() {
            if english {
                format!("[Chat History] {}", fw.title.trim())
            } else {
                format!("[聊天记录] {}", fw.title.trim())
            }
        } else {
            String::new()
        }
    } else {
        String::new()
    };
    let candidate = if !raw.is_empty() {
        raw
    } else {
        let peeled = strip_milo_ref_context(&b.text);
        let bounded = crate::markdown::truncate_preview_chars(&peeled, 4_096);
        let plain = crate::markdown::sanitize_runaway_inline_urls_in_prose(bounded)
            .replace("**", "")
            .replace('`', "")
            .split_whitespace()
            .collect::<Vec<_>>()
            .join(" ");
        let plain = crate::markdown::truncate_preview_chars(&plain, 320).to_string();
        if !plain.is_empty() {
            plain
        } else if let Some(ref q) = b.question_card {
            if english {
                format!("[Question] {}", q.question.trim())
            } else {
                format!("[待确认] {}", q.question.trim())
            }
        } else if let Some(ref ap) = b.approval_card {
            if english {
                format!("[Approval] {}", ap.title.trim())
            } else {
                format!("[审批] {}", ap.title.trim())
            }
        } else if let Some(ref tk) = b.takeover_card {
            if english {
                format!("[Takeover] {}", tk.title.trim())
            } else {
                format!("[需接管] {}", tk.title.trim())
            }
        } else if let Some(ref rd) = b.run_diff_card {
            if english {
                format!("[Changes] {}", rd.summary.trim())
            } else {
                format!("[代码变更] {}", rd.summary.trim())
            }
        } else if let Some(att) = b.attachments.first() {
            if english {
                format!("[Attachment] {}", att.name.trim())
            } else {
                format!("[附件] {}", att.name.trim())
            }
        } else if english {
            "Message".to_string()
        } else {
            "消息".to_string()
        }
    };
    let chars: Vec<char> = candidate.chars().collect();
    if chars.len() <= 56 {
        candidate
    } else {
        let mut s: String = chars.into_iter().take(56).collect();
        s.push('…');
        s
    }
}

#[cfg(test)]
mod proactive_model_tests {
    use super::*;

    #[test]
    fn bot_contact_and_bubble_proactive_fields_round_trip() {
        let bot_json = r#"{
            "id": "bot_chief",
            "name": "幕僚长",
            "roleKind": "DISPATCHER",
            "proactiveMode": "SMART",
            "proactiveDailyLimit": 5,
            "proactiveScoutProvider": "Gemini",
            "proactiveScoutModel": "Gemini 3.1 Flash",
            "proactiveScoutEffort": "HIGH",
            "proactiveScoutPermission": "AUTO_EDIT",
            "proactiveScoutFastMode": true,
            "proactiveQuietHours": "23:00-08:00",
            "proactiveFocus": "关注仓库进展与 AI 开源动态",
            "proactiveTodaySent": 3,
            "proactiveLastSentAtMs": 1764840000000,
            "proactiveLastStatus": "已发送 · 灵感火花"
        }"#;
        let bot: BotContact = serde_json::from_str(bot_json).expect("decode BotContact");
        assert_eq!(bot.proactive_mode, "SMART");
        assert_eq!(bot.proactive_daily_limit, 5);
        assert_eq!(bot.proactive_scout_provider, "Gemini");
        assert_eq!(bot.proactive_scout_model, "Gemini 3.1 Flash");
        assert_eq!(bot.proactive_scout_effort, "HIGH");
        assert_eq!(bot.proactive_scout_permission, "AUTO_EDIT");
        assert!(bot.proactive_scout_fast_mode);
        assert_eq!(bot.proactive_quiet_hours, "23:00-08:00");
        assert_eq!(bot.proactive_focus, "关注仓库进展与 AI 开源动态");
        assert_eq!(bot.proactive_today_sent, 3);
        assert_eq!(bot.proactive_last_sent_at_ms, 1764840000000);
        assert_eq!(bot.proactive_last_status, "已发送 · 灵感火花");

        let re = serde_json::to_value(&bot).expect("encode BotContact");
        assert_eq!(re["proactiveDailyLimit"], 5);
        assert_eq!(re["proactiveScoutModel"], "Gemini 3.1 Flash");
        assert_eq!(re["proactiveScoutEffort"], "HIGH");
        assert_eq!(re["proactiveScoutPermission"], "AUTO_EDIT");
        assert_eq!(re["proactiveScoutFastMode"], true);
        assert_eq!(re["proactiveFocus"], "关注仓库进展与 AI 开源动态");
        assert_eq!(re["proactiveTodaySent"], 3);
        assert_eq!(re["proactiveLastStatus"], "已发送 · 灵感火花");

        // Dynamic gap hint scales cleanly for 8/day instead of being stuck at 4h.
        let gap8 = proactive_estimated_gap_label(8, "22:30-08:30", false);
        assert!(gap8.contains("1 小时"), "expected ~1h gap for 8/day, got {gap8}");

        let bubble_json = r#"{
            "id": "ba_pr_1",
            "isFromUser": false,
            "text": "跨线发现",
            "proactiveKind": "ceo_radar"
        }"#;
        let bub: BotChatBubble = serde_json::from_str(bubble_json).expect("decode BotChatBubble");
        assert_eq!(bub.proactive_kind, "ceo_radar");
        assert_eq!(bot_bubble_quote_excerpt(&bub, false), "跨线发现");

        let q_only = BotChatBubble {
            id: "ba_pr_q".into(),
            question_card: Some(BotQuestionCard {
                id: "qc_1".into(),
                question: "要怎么处理这条隐患？".into(),
                options: vec!["展开聊聊".into(), "帮我推进".into()],
                selected_option: None,
            }),
            ..Default::default()
        };
        assert_eq!(
            bot_bubble_quote_excerpt(&q_only, false),
            "[待确认] 要怎么处理这条隐患？"
        );

        let fw_only = BotChatBubble {
            id: "bu_fw_1".into(),
            is_from_user: true,
            forward_record: Some(BotForwardRecord {
                title: "架构评审纪要".into(),
                lines: vec!["A: ok".into()],
            }),
            ..Default::default()
        };
        assert_eq!(
            bot_bubble_quote_excerpt(&fw_only, false),
            "[聊天记录] 架构评审纪要"
        );

        let quote = BotReplyQuote {
            bubble_id: "ba_pr_1".into(),
            sender_name: "幕僚长".into(),
            excerpt: "跨线发现".into(),
        };
        let wire_q = serde_json::to_value(&quote).expect("encode BotReplyQuote");
        assert_eq!(wire_q["bubbleId"], "ba_pr_1");
        assert_eq!(wire_q["senderName"], "幕僚长");
        assert_eq!(wire_q["excerpt"], "跨线发现");

        assert!(!is_milo_version_at_least("2.35.12", 2, 35, 14));
        assert!(is_milo_version_at_least("2.35.14", 2, 35, 14));
        let conv = BotConversation {
            id: "bconv_mail".into(),
            bot_id: "bot_chief".into(),
            title: "邮箱管理员".into(),
            messages: vec![q_only.clone()],
            ..Default::default()
        };
        let env = build_legacy_remote_ref_context_envelope(
            "直接全部改好",
            &conv,
            &[bot],
            Some(&BotReplyQuote {
                bubble_id: "ba_pr_q".into(),
                sender_name: "邮箱管理员".into(),
                excerpt: "[待确认]".into(),
            }),
        );
        assert!(env.contains("要怎么处理这条隐患？"));
        assert_eq!(strip_milo_ref_context(&env), "直接全部改好");
    }

    #[test]
    fn format_cron_label_humanizes_five_field_cron_without_asterisks() {
        let zh = format_cron_label_for_display(
            "0 5 * * * · 每日下属工作总结 (台北时间 05:00)",
            false,
        );
        assert_eq!(zh, "每天 05:00 · 每日下属工作总结 (台北时间 05:00)");
        assert!(!zh.contains('*'));

        let en = format_cron_label_for_display("0 5 * * * · Daily Team Summary", true);
        assert_eq!(en, "Daily 05:00 · Daily Team Summary");
        assert!(!en.contains('*'));

        assert_eq!(
            format_cron_label_for_display("30 9 * * 1-5", false),
            "工作日 09:30"
        );
        assert_eq!(
            format_cron_label_for_display("30 9 * * 1-5", true),
            "Weekdays 09:30"
        );
        assert_eq!(
            format_cron_label_for_display("0 */4 * * *", false),
            "每 4 小时"
        );
        assert_eq!(
            format_cron_label_for_display("每天 09:30 晨间简报", false),
            "每天 09:30 晨间简报"
        );
    }

    #[test]
    fn provider_subscription_weekly_remaining_percent_prefers_weekly_window() {
        let claude = ProviderSubscription {
            provider: "Claude".into(),
            window_remaining_percent: 42,
            has_quota_window: true,
            authenticated: true,
            is_enabled: true,
            quota_windows: vec![
                QuotaWindow {
                    id: "5h".into(),
                    label: "5 小时余量".into(),
                    short_label: Some("5h".into()),
                    remaining_percent: 42,
                    reset_label: "2 小时后重置".into(),
                },
                QuotaWindow {
                    id: "weekly".into(),
                    label: "周余量".into(),
                    short_label: Some("周".into()),
                    remaining_percent: 87,
                    reset_label: "5 天后重置".into(),
                },
            ],
            ..Default::default()
        };
        assert_eq!(claude.weekly_remaining_percent(), 87);

        let agy = ProviderSubscription {
            provider: "Antigravity".into(),
            window_remaining_percent: 30,
            has_quota_window: true,
            authenticated: true,
            is_enabled: true,
            quota_windows: vec![
                QuotaWindow {
                    id: "gemini_5h".into(),
                    label: "Gemini 5 小时".into(),
                    short_label: Some("5h".into()),
                    remaining_percent: 30,
                    reset_label: String::new(),
                },
                QuotaWindow {
                    id: "gemini_weekly".into(),
                    label: "Gemini 周余量".into(),
                    short_label: Some("周".into()),
                    remaining_percent: 76,
                    reset_label: String::new(),
                },
                QuotaWindow {
                    id: "3p_weekly".into(),
                    label: "Claude/GPT 周余量".into(),
                    short_label: Some("3P 周".into()),
                    remaining_percent: 12,
                    reset_label: String::new(),
                },
            ],
            ..Default::default()
        };
        assert_eq!(agy.weekly_remaining_percent(), 76);

        let fallback = ProviderSubscription {
            provider: "ChatGPT".into(),
            window_remaining_percent: 64,
            has_quota_window: true,
            ..Default::default()
        };
        assert_eq!(fallback.weekly_remaining_percent(), 64);
    }

    #[test]
    fn quota_display_formatters_strip_prefixes_and_never_emit_resetting_soon() {
        let _guard = crate::i18n::TEST_I18N_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        crate::i18n::sync_from_pref(AppLanguage::ZH_CN);
        assert_eq!(compact_plan_tier("Claude", "Claude Pro"), "Pro");
        assert_eq!(compact_plan_tier("Claude", "Claude Max 20x"), "Max 20x");
        assert_eq!(compact_plan_tier("ChatGPT", "ChatGPT Plus"), "Plus");
        assert_eq!(compact_plan_tier("Antigravity", "Google AI Ultra"), "Ultra");
        assert_eq!(compact_plan_tier("Antigravity", "Antigravity"), "");
        assert_eq!(compact_plan_tier("OpenCode", "OpenCode 免费"), "免费");
        assert_eq!(compact_plan_tier("DeepSeek", "API Key 按需"), "API");

        assert_eq!(compact_window_label("5h", "5 小时余量"), "5 小时");
        assert_eq!(compact_window_label("weekly", "周余量"), "每周");
        assert_eq!(compact_window_label("gemini_5h", "Gemini 5 小时"), "Gemini 5h");
        assert_eq!(compact_window_label("gemini_weekly", "Gemini 周余量"), "Gemini 周");
        assert_eq!(compact_window_label("3p_weekly", "Claude/GPT 周余量"), "Claude/GPT 周");

        assert_eq!(compact_reset_countdown("即将重置"), "");
        assert_eq!(compact_reset_countdown("Resetting soon"), "");
        assert_eq!(compact_reset_countdown("待刷新"), "");
        assert_eq!(compact_reset_countdown("9 小时 2 分后重置"), "9h 2m");
        assert_eq!(compact_reset_countdown("6 天 16 小时后重置"), "6d 16h");
        assert_eq!(compact_reset_countdown("42s"), "42s");
        assert_eq!(compact_reset_countdown("Resets in 4d 14h"), "4d 14h");

        crate::i18n::sync_from_pref(AppLanguage::EN);
        assert_eq!(compact_plan_tier("OpenCode", "OpenCode 免费"), "Free");
        assert_eq!(compact_window_label("5h", "5 小时"), "5h");
        assert_eq!(compact_window_label("weekly", "每周"), "Weekly");
        assert_eq!(
            compact_window_label("3p_weekly", "Claude/GPT 周"),
            "Claude/GPT Weekly"
        );
        crate::i18n::sync_from_pref(AppLanguage::ZH_CN);
    }

    #[test]
    fn attachment_media_classification_and_duration_formatting() {
        let vid = Attachment {
            id: "v1".into(),
            kind: "VIDEO".into(),
            name: "demo.mp4".into(),
            ..Default::default()
        };
        assert!(vid.is_video());
        assert!(!vid.is_image());
        assert!(!vid.is_audio());
        assert!(!vid.is_text_previewable());

        let audio = Attachment {
            id: "a1".into(),
            kind: "FILE".into(),
            name: "voice.m4a".into(),
            ..Default::default()
        };
        assert!(audio.is_audio());
        assert!(!audio.is_text_previewable());

        let md = Attachment {
            id: "f1".into(),
            kind: "FILE".into(),
            name: "README.md".into(),
            ..Default::default()
        };
        assert!(md.is_text_previewable());

        let pdf = Attachment {
            id: "p1".into(),
            kind: "FILE".into(),
            name: "spec.pdf".into(),
            mime_type: Some("application/pdf".into()),
            ..Default::default()
        };
        assert!(!pdf.is_text_previewable());

        // OOXML Office MIME types contain "xml" substring ("openxmlformats") and must NOT be treated as plain text
        let docx = Attachment {
            id: "d1".into(),
            kind: "FILE".into(),
            name: "brief.docx".into(),
            mime_type: Some("application/vnd.openxmlformats-officedocument.wordprocessingml.document".into()),
            ..Default::default()
        };
        assert!(!docx.is_text_previewable());

        let xml_doc = Attachment {
            id: "x1".into(),
            kind: "FILE".into(),
            name: "manifest".into(),
            mime_type: Some("application/xml; charset=utf-8".into()),
            ..Default::default()
        };
        assert!(xml_doc.is_text_previewable());

        assert_eq!(Attachment::format_duration_ms(0), None);
        assert_eq!(Attachment::format_duration_ms(66_000).as_deref(), Some("1:06"));
        assert_eq!(Attachment::format_duration_ms(3_665_000).as_deref(), Some("1:01:05"));
    }

    #[test]
    fn bot_takeover_card_and_browser_frame_wire_parity() {
        let raw_card = r#"{
            "id": "tc_qq_1",
            "title": "请登录 QQ 邮箱",
            "hostName": "Ubuntu-Host",
            "detail": "请在实时网页中完成授权",
            "isResolved": false,
            "kind": "BROWSER",
            "sessionId": "bot_mail",
            "pageUrl": "https://xui.ptlogin2.qq.com/cgi-bin/xlogin",
            "pageTitle": "QQ 授权登录",
            "viewportMode": "MOBILE",
            "viewportWidth": 390,
            "viewportHeight": 760,
            "previewBase64": "dGVzdA=="
        }"#;
        let card: BotTakeoverCard = serde_json::from_str(raw_card).expect("decode BotTakeoverCard");
        assert!(card.is_browser_takeover());
        assert_eq!(card.session_id.as_deref(), Some("bot_mail"));
        assert_eq!(
            card.page_url.as_deref(),
            Some("https://xui.ptlogin2.qq.com/cgi-bin/xlogin")
        );
        assert_eq!(card.viewport_width, Some(390));
        assert_eq!(card.viewport_height, Some(760));
        assert_eq!(card.preview_base64.as_deref(), Some("dGVzdA=="));

        // Legacy field aliases also deserialize cleanly.
        let legacy_card: BotTakeoverCard = serde_json::from_str(
            r#"{"id":"tc_old","browserSessionId":"bot_legacy","browserUrl":"https://example.com"}"#,
        )
        .expect("decode legacy BotTakeoverCard");
        assert!(legacy_card.is_browser_takeover());
        assert_eq!(legacy_card.session_id.as_deref(), Some("bot_legacy"));
        assert_eq!(legacy_card.page_url.as_deref(), Some("https://example.com"));

        let raw_frame = r#"{
            "type": "browser.frame",
            "sessionId": "bot_mail",
            "seq": 99,
            "data": "dGVzdA==",
            "width": 390,
            "height": 760,
            "viewportWidth": 390,
            "viewportHeight": 760,
            "viewportMode": "MOBILE",
            "controlMode": "USER",
            "pageUrl": "https://xui.ptlogin2.qq.com/cgi-bin/xlogin",
            "pageTitle": "QQ 授权登录",
            "focusedInputKind": "password",
            "hasPasswordField": true
        }"#;
        let env: RpcEnvelope = serde_json::from_str(raw_frame).expect("decode browser.frame RpcEnvelope");
        assert_eq!(env.kind.as_deref(), Some("browser.frame"));
        let bf = env
            .parse_browser_frame(raw_frame.as_bytes())
            .expect("browser_frame populated");
        assert_eq!(bf.session_id, "bot_mail");
        assert_eq!(bf.seq, 99);
        assert_eq!(bf.control_mode, "USER");
        assert_eq!(bf.focused_input_kind, "password");
        assert!(bf.has_password_field);

        let raw_phase = r#"{
            "type": "turn.phase",
            "turnPhase": {
                "targetType": "bot",
                "phase": "connected",
                "botConvId": "bconv_1",
                "bubbleId": "bb_42"
            },
            "timestampMs": 1733350000000
        }"#;
        let phase_env: RpcEnvelope = serde_json::from_str(raw_phase).expect("decode turn.phase RpcEnvelope");
        assert_eq!(phase_env.kind.as_deref(), Some("turn.phase"));
        let tp = phase_env.turn_phase.expect("turn_phase populated");
        assert_eq!(tp.target_type, "bot");
        assert_eq!(tp.phase, "connected");
        assert_eq!(tp.bot_conv_id, "bconv_1");
        assert_eq!(tp.bubble_id, "bb_42");
    }

    #[test]
    fn sidebar_and_bot_time_formatter_handles_relative_and_calendar_labels() {
        let _guard = crate::i18n::TEST_I18N_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        crate::i18n::set_english(false);

        let now_ms = Local
            .with_ymd_and_hms(2026, 11, 30, 17, 30, 0)
            .single()
            .expect("valid local datetime")
            .timestamp_millis();

        assert_eq!(format_epoch_for_sidebar(now_ms - 25_000, now_ms), "刚刚");
        assert_eq!(
            format_epoch_for_sidebar(now_ms - 12 * 60_000, now_ms),
            "12分钟前"
        );

        let today_1405 = Local
            .with_ymd_and_hms(2026, 11, 30, 14, 5, 0)
            .single()
            .unwrap()
            .timestamp_millis();
        assert_eq!(format_epoch_for_sidebar(today_1405, now_ms), "14:05");

        let yesterday_2120 = Local
            .with_ymd_and_hms(2026, 11, 29, 21, 20, 0)
            .single()
            .unwrap()
            .timestamp_millis();
        assert_eq!(
            format_epoch_for_sidebar(yesterday_2120, now_ms),
            "昨天 21:20"
        );

        let conv = BotConversation {
            id: "bconv_chief".into(),
            last_time: "刚刚".into(),
            messages: vec![BotChatBubble {
                id: format!("ba_1_{yesterday_2120}"),
                timestamp: "刚刚".into(),
                created_at_ms: 0,
                ..Default::default()
            }],
            ..Default::default()
        };
        assert_eq!(format_bot_conv_sidebar_time(&conv, now_ms), "昨天 21:20");

        let ready_conv = BotConversation {
            id: "bconv_arch".into(),
            last_time: "就绪".into(),
            ..Default::default()
        };
        assert_eq!(format_bot_conv_sidebar_time(&ready_conv, now_ms), "就绪");
    }
}

const MIN_VALID_EPOCH_MS: i64 = 1_577_836_800_000; // 2020-01-01T00:00:00Z
const MAX_FUTURE_SLACK_MS: i64 = 7 * 86_400_000;
const ONE_MINUTE_MS: i64 = 60_000;
const ONE_HOUR_MS: i64 = 3_600_000;

pub fn is_valid_epoch_ms(ms: i64, now_ms: i64) -> bool {
    let upper = now_ms.max(MIN_VALID_EPOCH_MS) + MAX_FUTURE_SLACK_MS;
    (MIN_VALID_EPOCH_MS..=upper).contains(&ms)
}

pub fn extract_epoch_ms_from_id(id: &str, now_ms: i64) -> i64 {
    if id.is_empty() {
        return 0;
    }
    for tok in id.rsplit('_') {
        if tok.len() == 13 && tok.bytes().all(|b| b.is_ascii_digit()) {
            if let Ok(parsed) = tok.parse::<i64>() {
                if is_valid_epoch_ms(parsed, now_ms) {
                    return parsed;
                }
            }
        }
    }
    0
}

pub fn parse_raw_timestamp_ms(raw: &str, now_ms: i64) -> i64 {
    let trimmed = raw.trim();
    if trimmed.is_empty() || !trimmed.as_bytes()[0].is_ascii_digit() {
        return 0;
    }
    if trimmed.len() == 13 && trimmed.bytes().all(|b| b.is_ascii_digit()) {
        if let Ok(ms) = trimmed.parse::<i64>() {
            if is_valid_epoch_ms(ms, now_ms) {
                return ms;
            }
        }
    }
    if trimmed.len() == 10 && trimmed.bytes().all(|b| b.is_ascii_digit()) {
        if let Ok(sec) = trimmed.parse::<i64>() {
            let ms = sec * 1000;
            if is_valid_epoch_ms(ms, now_ms) {
                return ms;
            }
        }
    }
    if trimmed.contains('T') || trimmed.ends_with('Z') {
        if let Ok(dt) = DateTime::parse_from_rfc3339(trimmed) {
            let ms = dt.timestamp_millis();
            if is_valid_epoch_ms(ms, now_ms) {
                return ms;
            }
        }
    }
    0
}

pub fn format_epoch_for_sidebar(ts_ms: i64, now_ms: i64) -> String {
    let diff_ms = now_ms - ts_ms;
    if (-2 * ONE_MINUTE_MS..ONE_MINUTE_MS).contains(&diff_ms) {
        return t("刚刚", "Just now").to_string();
    }
    if (ONE_MINUTE_MS..ONE_HOUR_MS).contains(&diff_ms) {
        let mins = (diff_ms / ONE_MINUTE_MS).max(1);
        return if is_english() {
            format!("{mins}m ago")
        } else {
            format!("{mins}分钟前")
        };
    }
    let Some(ts_dt) = Local.timestamp_millis_opt(ts_ms).single() else {
        return t("刚刚", "Just now").to_string();
    };
    let Some(now_dt) = Local.timestamp_millis_opt(now_ms).single() else {
        return t("刚刚", "Just now").to_string();
    };
    let hhmm = format!("{:02}:{:02}", ts_dt.hour(), ts_dt.minute());
    let day_diff = now_dt
        .date_naive()
        .signed_duration_since(ts_dt.date_naive())
        .num_days();
    let mo = ts_dt.month();
    let d = ts_dt.day();
    let y = ts_dt.year();
    if is_english() {
        const MONTHS: [&str; 12] = [
            "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
        ];
        let mon = MONTHS.get((mo.saturating_sub(1)) as usize).copied().unwrap_or("Jan");
        if day_diff <= 0 && ts_dt.date_naive() == now_dt.date_naive() {
            return hhmm;
        }
        if day_diff == 1 {
            return format!("Yesterday {hhmm}");
        }
        if y == now_dt.year() {
            return format!("{mon} {d}");
        }
        return format!("{y}/{mo}/{d}");
    }
    if day_diff <= 0 && ts_dt.date_naive() == now_dt.date_naive() {
        return hhmm;
    }
    if day_diff == 1 {
        return format!("昨天 {hhmm}");
    }
    if y == now_dt.year() {
        return format!("{mo}月{d}日");
    }
    format!("{y}/{mo}/{d}")
}

pub fn resolve_session_updated_at_ms(sess: &ChatSession, now_ms: i64) -> i64 {
    if is_valid_epoch_ms(sess.updated_at_ms, now_ms) {
        return sess.updated_at_ms;
    }
    for msg in sess.messages.iter().rev() {
        let from_id = extract_epoch_ms_from_id(&msg.id, now_ms);
        if from_id > 0 {
            return from_id;
        }
        let from_ts = parse_raw_timestamp_ms(&msg.timestamp, now_ms);
        if from_ts > 0 {
            return from_ts;
        }
        for att in msg.attachments.iter().rev() {
            let from_att = extract_epoch_ms_from_id(&att.id, now_ms);
            if from_att > 0 {
                return from_att;
            }
        }
    }
    for q in sess.queued_prompts.iter().rev() {
        let from_qid = extract_epoch_ms_from_id(&q.id, now_ms);
        if from_qid > 0 {
            return from_qid;
        }
        let from_qts = parse_raw_timestamp_ms(&q.created_at, now_ms);
        if from_qts > 0 {
            return from_qts;
        }
    }
    let from_updated = parse_raw_timestamp_ms(&sess.updated_at, now_ms);
    if from_updated > 0 {
        return from_updated;
    }
    extract_epoch_ms_from_id(&sess.id, now_ms)
}

pub fn format_session_sidebar_time(sess: &ChatSession, is_running: bool, now_ms: i64) -> String {
    if is_running {
        return t("进行中", "Running").to_string();
    }
    let raw = sess.updated_at.trim();
    if raw == "已中断" || raw == "未连接" || raw == "出错" {
        return localize_dynamic(raw);
    }
    let resolved = resolve_session_updated_at_ms(sess, now_ms);
    if resolved > 0 {
        return format_epoch_for_sidebar(resolved, now_ms);
    }
    let clean = if raw == "进行中" || raw == "Running" {
        ""
    } else {
        raw
    };
    let candidate = if clean.is_empty() {
        t("刚刚", "Just now")
    } else {
        clean.strip_prefix("今天 ").map(str::trim).unwrap_or(clean)
    };
    localize_dynamic(candidate)
}

pub fn resolve_bot_bubble_created_at_ms(b: &BotChatBubble, now_ms: i64) -> i64 {
    if is_valid_epoch_ms(b.created_at_ms, now_ms) {
        return b.created_at_ms;
    }
    let from_id = extract_epoch_ms_from_id(&b.id, now_ms);
    if from_id > 0 {
        return from_id;
    }
    let from_ts = parse_raw_timestamp_ms(&b.timestamp, now_ms);
    if from_ts > 0 {
        return from_ts;
    }
    for att in b.attachments.iter().rev() {
        let from_att = extract_epoch_ms_from_id(&att.id, now_ms);
        if from_att > 0 {
            return from_att;
        }
    }
    0
}

pub fn resolve_bot_conv_updated_at_ms(conv: &BotConversation, now_ms: i64) -> i64 {
    let mut best = if is_valid_epoch_ms(conv.updated_at_ms, now_ms) {
        conv.updated_at_ms
    } else {
        0
    };
    for b in &conv.messages {
        best = best.max(resolve_bot_bubble_created_at_ms(b, now_ms));
    }
    for tp in &conv.topics {
        for b in &tp.messages {
            best = best.max(resolve_bot_bubble_created_at_ms(b, now_ms));
        }
    }
    for sc in &conv.side_chats {
        for b in &sc.messages {
            best = best.max(resolve_bot_bubble_created_at_ms(b, now_ms));
        }
    }
    for q in &conv.queued_prompts {
        let q_ms = {
            let from_id = extract_epoch_ms_from_id(&q.id, now_ms);
            if from_id > 0 {
                from_id
            } else {
                parse_raw_timestamp_ms(&q.created_at, now_ms)
            }
        };
        best = best.max(q_ms);
    }
    if best > 0 {
        return best;
    }
    let from_last = parse_raw_timestamp_ms(&conv.last_time, now_ms);
    if from_last > 0 {
        return from_last;
    }
    extract_epoch_ms_from_id(&conv.id, now_ms)
}

pub fn format_bot_conv_sidebar_time(conv: &BotConversation, now_ms: i64) -> String {
    let raw = conv.last_time.trim();
    if raw == "未连接" {
        return localize_dynamic(raw);
    }
    let has_activity = !conv.messages.is_empty()
        || conv.topics.iter().any(|t| !t.messages.is_empty())
        || conv.side_chats.iter().any(|s| !s.messages.is_empty())
        || !conv.queued_prompts.is_empty();
    if !has_activity && conv.updated_at_ms <= 0 && raw == "就绪" {
        return localize_dynamic(raw);
    }
    let resolved = resolve_bot_conv_updated_at_ms(conv, now_ms);
    if resolved > 0 {
        return format_epoch_for_sidebar(resolved, now_ms);
    }
    let clean = if raw.is_empty() {
        t("刚刚", "Just now")
    } else {
        raw.strip_prefix("今天 ").map(str::trim).unwrap_or(raw)
    };
    localize_dynamic(clean)
}

pub fn format_message_time(timestamp: &str, created_at_ms: i64, id: &str, now_ms: i64) -> String {
    let resolved = if is_valid_epoch_ms(created_at_ms, now_ms) {
        created_at_ms
    } else {
        let from_id = extract_epoch_ms_from_id(id, now_ms);
        if from_id > 0 {
            from_id
        } else {
            parse_raw_timestamp_ms(timestamp, now_ms)
        }
    };
    if resolved > 0 {
        return format_epoch_for_sidebar(resolved, now_ms);
    }
    localize_dynamic(timestamp.trim())
}

#[cfg(test)]
mod embedded_tailscale_tests {
    use super::EmbeddedTailscaleStatus;

    #[test]
    fn parses_embedded_tailscale_status_with_null_and_optional_fields() {
        let raw = r#"{
            "enabled": true,
            "running": true,
            "backendState": "Running",
            "selfIp": "100.64.9.18",
            "dnsName": "milo-linux.tail99.ts.net",
            "endpoints": ["ws://100.64.9.18:8787/ws"],
            "authUrl": null
        }"#;
        let parsed: EmbeddedTailscaleStatus = serde_json::from_str(raw).expect("valid embedded ts json");
        assert!(parsed.enabled);
        assert!(parsed.running);
        assert_eq!(parsed.self_ip, "100.64.9.18");
        assert_eq!(parsed.endpoints, vec!["ws://100.64.9.18:8787/ws"]);
        assert!(parsed.auth_url.is_empty());
    }
}
