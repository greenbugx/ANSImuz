use std::time::SystemTime;

/// Direct audio stream URL and metadata resolved from yt-dlp
#[derive(Clone, Debug, PartialEq)]
pub struct ResolvedStream {
    pub url: String,
    pub headers: Vec<(String, String)>,
    pub expires_at: Option<SystemTime>,
    pub ext: Option<String>,
    pub acodec: Option<String>,
    pub abr: Option<f64>,
    pub duration_s: Option<f64>,
    pub video_id: Option<String>,
    pub title: Option<String>,
    pub ytdlp_version: String,
    pub js_runtime: String,
}

/// Snapshot of the embedded yt-dlp resolver and active JS runtime
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ResolverStatus {
    pub version: String,
    pub bundle_age: Option<String>,
    pub js_runtime: String,
    pub js_runtime_path: Option<String>,
}

/// Offline self-test report covering yt-dlp, yt-dlp-ejs, and the active JS runtime
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SelfTestReport {
    pub ytdlp_version: String,
    pub ejs_version: String,
    pub js_runtime: String,
    pub js_runtime_path: String,
    pub solver_output: String,
    pub ytdlp_binary_needed: bool,
}

/// Result of checking or applying a yt-dlp overlay update
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct UpdateCheckResult {
    pub checked: bool,
    pub update_available: bool,
    pub current_version: String,
    pub latest_version: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct UpdateInstallResult {
    pub updated: bool,
    pub version: String,
    pub restart_required: bool,
    pub message: String,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum UpdateEvent {
    Check(Result<UpdateCheckResult, String>),
    Install(Result<UpdateInstallResult, String>),
}

/// Abstraction over YouTube stream URL extraction for testing without Python
pub trait StreamResolver: Send + Sync {
    fn resolve(&self, watch_url: &str, background: bool) -> Result<ResolvedStream, String>;
}
