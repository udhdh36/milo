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
            AttachmentUploadStatus::Preparing => Some("准备中…".into()),
            AttachmentUploadStatus::Uploading => {
                let pct = (self.upload_progress.clamp(0.0, 1.0) * 100.0).round() as i32;
                if self.size_bytes > 0 && self.uploaded_bytes > 0 {
                    Some(format!(
                        "{pct}% · {}/{}",
                        Self::format_byte_count(self.uploaded_bytes),
                        Self::format_byte_count(self.size_bytes)
                    ))
                } else {
                    Some(format!("上传中 {pct}%"))
                }
            }
            AttachmentUploadStatus::Uploaded => Some("已上传".into()),
            AttachmentUploadStatus::Failed => Some(
                self.upload_error
                    .as_deref()
                    .map(|s| s.trim())
                    .filter(|s| !s.is_empty())
                    .unwrap_or("上传失败")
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
    pub browser_session_id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub browser_url: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub browser_title: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub browser_frame_b64: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub browser_frame_seq: Option<i64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub browser_frame_mime: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub browser_viewport_width: Option<i32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub browser_viewport_height: Option<i32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub browser_can_go_back: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub browser_can_go_forward: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub browser_is_loading: Option<bool>,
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
    pub message_seq: i32,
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
    #[serde(default)]
    pub read_seq: i64,
    #[serde(default, deserialize_with = "de_null_default")]
    pub last_read_bubble_id: String,
    #[serde(default)]
    pub message_seq: i64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub live_emoji: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub live_action: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub live_eye: Option<String>,
}

impl BotConversation {
    /// Returns a copy with all local UI draft fields cleared for wire transmission.
    pub fn without_drafts(&self) -> Self {
        let mut copy = self.clone();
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
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WorkspaceSyncSnapshot {
    #[serde(default, deserialize_with = "de_null_default")]
    pub rev: u64,
    #[serde(default, deserialize_with = "de_null_default")]
    pub state_hash: String,
    #[serde(default)]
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
    #[serde(default)]
    pub quota: QuotaSnapshot,
    #[serde(default, deserialize_with = "de_null_default")]
    pub connected_hosts: Vec<ConnectedHost>,
    #[serde(default)]
    pub settings: ExecutionSettings,
    #[serde(default, deserialize_with = "de_null_default")]
    pub plugins: Vec<PluginItem>,
    #[serde(default, deserialize_with = "de_null_default")]
    pub provider_configs: HashMap<String, ProviderUserConfig>,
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
    pub host_info: Option<HostInfo>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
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
    pub timestamp_ms: Option<i64>,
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
            Self::OBSIDIAN => "曜石黑",
            Self::OCEAN_BLUE => "深海蓝",
            Self::EMERALD => "翡翠绿",
            Self::TWILIGHT_PURPLE => "暮光紫",
            Self::WARM_AMBER => "暖琥珀",
            Self::CRIMSON_ROSE => "绯红玫瑰",
            Self::MIST_SLATE => "雾灰岩",
            Self::CUSTOM => "自定义",
        }
    }

    pub fn swatch_hex(self, is_dark: bool, custom_hex: &str) -> String {
        match self {
            Self::OBSIDIAN => if is_dark { "#282A36" } else { "#16171D" }.to_string(),
            Self::OCEAN_BLUE => if is_dark { "#2563EB" } else { "#1A56DB" }.to_string(),
            Self::EMERALD => if is_dark { "#0E9F7B" } else { "#0F8A68" }.to_string(),
            Self::TWILIGHT_PURPLE => if is_dark { "#6D5CE7" } else { "#5B46E5" }.to_string(),
            Self::WARM_AMBER => if is_dark { "#D97706" } else { "#B45309" }.to_string(),
            Self::CRIMSON_ROSE => if is_dark { "#E11D48" } else { "#BE123C" }.to_string(),
            Self::MIST_SLATE => if is_dark { "#475569" } else { "#334155" }.to_string(),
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
        "RUNNING" => "执行中",
        "DONE" | "COMPLETED" => "已完成",
        "FAILED" | "ERROR" => "已失败",
        _ => "排队中",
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
            Self::COMPACT => 14.0,
            Self::STANDARD => 15.0,
            Self::LARGE => 17.0,
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Self::COMPACT => "紧凑",
            Self::STANDARD => "标准",
            Self::LARGE => "大号",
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
    Appearance,
    Execution,
    Hosts,
    Subscriptions,
    ProjectManagement,
    About,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct DesktopPrefs {
    pub theme_mode: ThemeMode,
    pub theme_color_preset: ThemeColorPreset,
    pub custom_theme_color_hex: String,
    pub chat_font_scale: ChatFontScale,
    pub sidebar_open: bool,
    pub right_pane_open: bool,
    pub daemon_ws_url: String,
    pub remote_device_token: Option<String>,
    pub remote_host_pub_key: Option<String>,
    pub remote_host_name: Option<String>,
    pub show_archived: bool,
    pub notify_on_approval: bool,
    pub notify_on_complete: bool,
}

impl Default for DesktopPrefs {
    fn default() -> Self {
        Self {
            theme_mode: ThemeMode::SYSTEM,
            theme_color_preset: ThemeColorPreset::OBSIDIAN,
            custom_theme_color_hex: "#2563EB".to_string(),
            chat_font_scale: ChatFontScale::STANDARD,
            sidebar_open: true,
            right_pane_open: false,
            daemon_ws_url: "ws://127.0.0.1:8787/ws".to_string(),
            remote_device_token: None,
            remote_host_pub_key: None,
            remote_host_name: None,
            show_archived: false,
            notify_on_approval: true,
            notify_on_complete: true,
        }
    }
}

// ============================================================================
// Localized Labels & Constants (aligned with SeedData.swift & DESIGN_SYSTEM.md)
// ============================================================================

pub fn effort_label(effort: &str) -> &'static str {
    match effort.to_uppercase().as_str() {
        "NONE" => "无思考",
        "MINIMAL" => "极简",
        "LOW" => "低",
        "MEDIUM" => "中",
        "HIGH" => "高",
        "XHIGH" => "超高",
        "MAX" => "最高",
        "ULTRA" => "极限",
        _ => "中",
    }
}

pub fn permission_label(perm: &str) -> (&'static str, &'static str) {
    match perm.to_uppercase().as_str() {
        "READ_ONLY" => ("只读", "只读查看"),
        "APPROVAL" => ("需审批", "执行前询问"),
        "AUTO_EDIT" => ("自动改写", "仅读改文件，不执行命令"),
        "FULL_ACCESS" => ("完全放权", "自动执行命令"),
        _ => ("需审批", "执行前询问"),
    }
}

pub fn discussion_mode_label(mode: &str) -> (&'static str, &'static str) {
    match mode.to_uppercase().as_str() {
        "PARALLEL" => ("并行会诊", "全员各自独立输出视角方案"),
        "ROUNDTABLE" => ("圆桌轮流", "按顺序接力讨论推进共识"),
        "BLIND_REVIEW" => ("独立盲评", "首轮独立审阅后再交叉复核"),
        _ => ("指定回应", "仅被 @ 或点选的助手回应"),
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

pub const SLASH_COMMANDS: &[(&str, &str, &str)] = &[
    ("/plan", "计划模式", "开启/关闭只读规划模式"),
    ("/agents", "多 Agent 协同", "开启/关闭多子代理并行协作"),
    ("/compact", "压缩上下文", "提炼摘要并释放上下文 Token"),
    ("/new", "新建对话", "创建一条空白对话"),
    ("/fast", "Fast 模式", "切换极速生成通道"),
    ("/schedule", "定时任务", "为当前会话创建定时执行任务"),
    ("/fork", "分叉对话", "从当前对话复制新分支"),
    ("/clear", "清空消息", "清空当前会话所有历史消息"),
];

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
