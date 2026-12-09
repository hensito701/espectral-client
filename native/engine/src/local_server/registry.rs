//! Local singleplayer server backend registry, trust-first release resolver,
//! dual SHA-256 verification, atomic versioned installs, and 1-click rollback.
//!
//! Layout under `<data>/runtimes/local-servers/`:
//! - `registry.json` — policy, EULA consent, installed versions, active pin per
//!   `(backend, mc_version)`, cached release checks (6h TTL), optional custom
//!   local binary path override (dev mode).
//! - `<backend>/versions/<tag>/<binary>` + `.espectral-install-complete`
//! - `beichenmc/vanilla-data/<mc_version>/` — shared Mojang extracted data
//! - `calcite/game-jars/<mc_version>/versions/<mc_version>/server-<mc_version>.jar`
//! - `sessions/<key>/` — ephemeral per-session run dirs
//! - `backups/<instance>/<world>/` — pre-flight / pre-upgrade zip backups

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::Duration;

use indexmap::IndexMap;
use regex::Regex;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

use crate::download::{DownloadOptions, FetchOptions, USER_AGENT};
use crate::engine::Engine;
use crate::error::{EngineError, EngineResult};

/// Marker written LAST inside a staged version directory before atomic rename.
pub const COMPLETE_MARKER: &str = ".espectral-install-complete";

/// Minimum age between automatic `notify` metadata checks (6 hours).
pub const UPDATE_CHECK_TTL_MS: i64 = 6 * 60 * 60 * 1000;

/// GitHub API release check timeout.
const API_TIMEOUT: Duration = Duration::from_secs(15);

/// Binary download timeout (binaries are 40–70 MB).
const DOWNLOAD_TIMEOUT: Duration = Duration::from_secs(15 * 60);

/// Maximum accepted release binary size (256 MiB safety cap).
const MAX_BINARY_BYTES: u64 = 256 * 1024 * 1024;

/// Supported local singleplayer server backends.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum BackendId {
    #[serde(rename = "beichenmc")]
    BeichenMc,
    #[serde(rename = "calcite")]
    Calcite,
}

impl BackendId {
    pub const ALL: [BackendId; 2] = [BackendId::BeichenMc, BackendId::Calcite];

    pub fn as_str(self) -> &'static str {
        match self {
            BackendId::BeichenMc => "beichenmc",
            BackendId::Calcite => "calcite",
        }
    }

    pub fn display_name(self) -> &'static str {
        match self {
            BackendId::BeichenMc => "BeichenMC",
            BackendId::Calcite => "Calcite",
        }
    }

    pub fn license(self) -> &'static str {
        match self {
            BackendId::BeichenMc => "MIT",
            BackendId::Calcite => "AGPL-3.0",
        }
    }

    pub fn repo(self) -> &'static str {
        match self {
            BackendId::BeichenMc => "beichenmc/beichenmc",
            BackendId::Calcite => "tinuxongit/calcite",
        }
    }

    pub fn executable_name(self) -> &'static str {
        match (self, cfg!(windows)) {
            (BackendId::BeichenMc, true) => "beichenmc.exe",
            (BackendId::BeichenMc, false) => "beichenmc",
            (BackendId::Calcite, true) => "calcite-server.exe",
            (BackendId::Calcite, false) => "calcite-server",
        }
    }

    pub fn parse(raw: &str) -> Option<Self> {
        match raw.trim().to_ascii_lowercase().as_str() {
            "beichenmc" | "beichen" => Some(BackendId::BeichenMc),
            "calcite" => Some(BackendId::Calcite),
            _ => None,
        }
    }
}

/// Update policy for fast-moving Rust server binaries.
/// Default is `Notify` — never silently overwrites or runs unverified binaries.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum UpdatePolicy {
    /// Zero background release checks; updates only on explicit click.
    Manual,
    /// Cached 6h metadata check when Settings or Singleplayer opens; user clicks Install.
    #[default]
    Notify,
    /// Opt-in fast-track for enabled backends; still installs side-by-side and backs up worlds.
    Auto,
}

impl UpdatePolicy {
    pub fn as_str(self) -> &'static str {
        match self {
            UpdatePolicy::Manual => "manual",
            UpdatePolicy::Notify => "notify",
            UpdatePolicy::Auto => "auto",
        }
    }

    pub fn parse(s: &str) -> Option<Self> {
        match s.trim().to_ascii_lowercase().as_str() {
            "manual" => Some(UpdatePolicy::Manual),
            "notify" => Some(UpdatePolicy::Notify),
            "auto" => Some(UpdatePolicy::Auto),
            _ => None,
        }
    }
}

/// Metadata written inside `.espectral-install-complete` and mirrored in `registry.json`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct InstalledVersion {
    pub tag: String,
    pub mc_version: String,
    pub sha256: String,
    pub size_bytes: u64,
    pub installed_at: i64,
    pub source_url: String,
}

/// A release discovered from GitHub (or built-in seed metadata) matching the host OS/arch.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DiscoveredRelease {
    pub tag: String,
    pub name: String,
    pub mc_version: String,
    pub published_at: String,
    pub html_url: String,
    pub asset_name: String,
    pub download_url: String,
    pub size_bytes: u64,
    /// Lowercase 64-hex SHA-256 from GitHub's `asset.digest` (required).
    pub sha256: String,
    /// Optional sidecar checksum URL (BeichenMC `SHA256SUMS*.txt`).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub checksums_url: Option<String>,
    /// Optional secondary SHA-256 parsed from the release body table (Calcite).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub body_sha256: Option<String>,
}

/// Persisted per-backend registry state.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct BackendEntry {
    /// Active tag per MC version (e.g. `"26.4" -> "v0.3.0"`).
    #[serde(default)]
    pub active_by_mc: IndexMap<String, String>,
    /// Installed versions keyed by tag (side-by-side for instant rollback).
    #[serde(default)]
    pub installed: IndexMap<String, InstalledVersion>,
    /// Optional local developer binary path override (e.g. `.../target/release/beichenmc.exe`).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub custom_binary: Option<String>,
    /// Optional target MC version for `custom_binary` (empty = allow any 26.x).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub custom_mc_version: Option<String>,
    /// Cached compatible releases from last GitHub check (newest first).
    #[serde(default)]
    pub cached_releases: Vec<DiscoveredRelease>,
    /// Timestamp (ms epoch) of last successful release check.
    #[serde(default)]
    pub last_checked_at: Option<i64>,
    /// Opt-in per-backend auto-update (only active when global policy == `Auto`).
    #[serde(default)]
    pub auto_update: bool,
}

/// Top-level persisted `<data>/runtimes/local-servers/registry.json`.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RegistryDoc {
    #[serde(default = "default_engine_vanilla")]
    pub default_engine: String,
    #[serde(default)]
    pub update_policy: UpdatePolicy,
    #[serde(default = "default_true")]
    pub auto_backup: bool,
    #[serde(default)]
    pub eula_accepted: bool,
    #[serde(default)]
    pub eula_accepted_at: Option<i64>,
    #[serde(default)]
    pub backends: IndexMap<String, BackendEntry>,
    /// Last-chosen engine per `<instance>/<world_id>` (`"vanilla"` | `"beichenmc"` | `"calcite"`).
    #[serde(default)]
    pub world_engines: IndexMap<String, String>,
}

fn default_engine_vanilla() -> String {
    "vanilla".into()
}

fn default_true() -> bool {
    true
}

impl Default for RegistryDoc {
    fn default() -> Self {
        RegistryDoc {
            default_engine: default_engine_vanilla(),
            update_policy: UpdatePolicy::Notify,
            auto_backup: true,
            eula_accepted: false,
            eula_accepted_at: None,
            backends: IndexMap::new(),
            world_engines: IndexMap::new(),
        }
    }
}

/// Overridable release API endpoints (defaults to GitHub API; tests point at `MockServer`).
#[derive(Debug, Clone)]
pub struct ReleaseEndpoints {
    pub beichenmc_releases_url: String,
    pub calcite_releases_url: String,
    /// Allow loopback HTTP URLs (enabled automatically for tests).
    pub allow_loopback: bool,
}

impl Default for ReleaseEndpoints {
    fn default() -> Self {
        ReleaseEndpoints {
            beichenmc_releases_url: "https://api.github.com/repos/beichenmc/beichenmc/releases?per_page=10".into(),
            calcite_releases_url: "https://api.github.com/repos/tinuxongit/calcite/releases?per_page=10".into(),
            allow_loopback: false,
        }
    }
}

impl ReleaseEndpoints {
    pub fn url_for(&self, backend: BackendId) -> &str {
        match backend {
            BackendId::BeichenMc => &self.beichenmc_releases_url,
            BackendId::Calcite => &self.calcite_releases_url,
        }
    }
}

// ---------------------------------------------------------------------------
// Path helpers
// ---------------------------------------------------------------------------

pub fn root_dir(engine: &Engine) -> PathBuf {
    engine.paths().data_dir().join("runtimes").join("local-servers")
}

pub fn registry_path(engine: &Engine) -> PathBuf {
    root_dir(engine).join("registry.json")
}

pub fn backend_dir(engine: &Engine, backend: BackendId) -> PathBuf {
    root_dir(engine).join(backend.as_str())
}

pub fn version_dir(engine: &Engine, backend: BackendId, tag: &str) -> PathBuf {
    backend_dir(engine, backend).join("versions").join(sanitize_tag(tag))
}

pub fn version_binary_path(engine: &Engine, backend: BackendId, tag: &str) -> PathBuf {
    version_dir(engine, backend, tag).join(backend.executable_name())
}

pub fn beichen_vanilla_data_dir(engine: &Engine, mc_version: &str) -> PathBuf {
    backend_dir(engine, BackendId::BeichenMc).join("vanilla-data").join(sanitize_tag(mc_version))
}

pub fn calcite_game_jars_dir(engine: &Engine, mc_version: &str) -> PathBuf {
    backend_dir(engine, BackendId::Calcite).join("game-jars").join(sanitize_tag(mc_version))
}

pub fn sessions_dir(engine: &Engine) -> PathBuf {
    root_dir(engine).join("sessions")
}

pub fn backups_dir(engine: &Engine) -> PathBuf {
    root_dir(engine).join("backups")
}

pub fn sanitize_tag(raw: &str) -> String {
    let cleaned: String = raw
        .trim()
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_' | '+') { c } else { '_' })
        .collect();
    if cleaned.is_empty() || cleaned == "." || cleaned == ".." {
        "unknown".into()
    } else {
        cleaned
    }
}

/// True only when a version directory contains BOTH the commit marker and the executable.
pub fn version_install_complete(dir: &Path, backend: BackendId) -> bool {
    dir.join(COMPLETE_MARKER).is_file() && dir.join(backend.executable_name()).is_file()
}

// ---------------------------------------------------------------------------
// Persistence
// ---------------------------------------------------------------------------

pub fn load_registry(engine: &Engine) -> RegistryDoc {
    let path = registry_path(engine);
    let mut doc: RegistryDoc =
        std::fs::read_to_string(&path).ok().and_then(|s| serde_json::from_str(&s).ok()).unwrap_or_default();
    // Reconcile disk state: drop entries whose directory or marker disappeared.
    for backend in BackendId::ALL {
        if let Some(entry) = doc.backends.get_mut(backend.as_str()) {
            entry.installed.retain(|tag, _| version_install_complete(&version_dir(engine, backend, tag), backend));
            entry.active_by_mc.retain(|_, tag| entry.installed.contains_key(tag));
        }
    }
    doc
}

pub fn save_registry(engine: &Engine, doc: &RegistryDoc) -> EngineResult<()> {
    let path = registry_path(engine);
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent)?;
    }
    let value = serde_json::to_value(doc)?;
    crate::paths::write_json_atomic(&path, &value)?;
    Ok(())
}

pub fn update_registry<R>(engine: &Engine, f: impl FnOnce(&mut RegistryDoc) -> R) -> EngineResult<R> {
    let _g = engine.local_server_state().registry_lock.lock().unwrap_or_else(|p| p.into_inner());
    let mut doc = load_registry(engine);
    let out = f(&mut doc);
    save_registry(engine, &doc)?;
    Ok(out)
}

// ---------------------------------------------------------------------------
// Origin allowlist & host target matching
// ---------------------------------------------------------------------------

/// Ensure a download/API URL points only at an allowed release origin.
pub fn validate_origin(raw_url: &str, allow_loopback: bool) -> EngineResult<()> {
    let parsed =
        url::Url::parse(raw_url).map_err(|e| EngineError::bad_request("BAD_URL", format!("invalid URL: {e}")))?;
    let host = parsed.host_str().unwrap_or("").to_ascii_lowercase();
    if allow_loopback && (host == "127.0.0.1" || host == "localhost") && matches!(parsed.scheme(), "http" | "https") {
        return Ok(());
    }
    if parsed.scheme() != "https" {
        return Err(EngineError::bad_request("UNTRUSTED_ORIGIN", format!("refusing non-HTTPS URL: {raw_url}")));
    }
    let allowed = matches!(
        host.as_str(),
        "api.github.com"
            | "github.com"
            | "objects.githubusercontent.com"
            | "release-assets.githubusercontent.com"
            | "beichen.uhce.top"
            | "espectral.uhce.top"
    );
    if !allowed {
        return Err(EngineError::bad_request(
            "UNTRUSTED_ORIGIN",
            format!("refusing local server download from untrusted host: {host}"),
        ));
    }
    Ok(())
}

/// Host target token used to match GitHub release asset filenames.
pub fn host_os_arch() -> (&'static str, &'static str) {
    let os = if cfg!(windows) {
        "windows"
    } else if cfg!(target_os = "macos") {
        "macos"
    } else {
        "linux"
    };
    (os, std::env::consts::ARCH)
}

/// Known release tag → Minecraft version mapping for releases whose GitHub body
/// omits the MC version (e.g. BeichenMC `v0.3.0` has only a compare link).
pub fn seed_mc_version(backend: BackendId, tag: &str) -> Option<&'static str> {
    match (backend, tag) {
        (BackendId::BeichenMc, "v0.3.0") => Some("26.4"),
        (BackendId::BeichenMc, "v0.2.4" | "v0.2.3") => Some("26.3"),
        (BackendId::Calcite, "beta-3" | "beta-2" | "beta-1") => Some("26.3"),
        _ => None,
    }
}

/// Infer target Minecraft version from seed table, release name, or body.
pub fn infer_mc_version(backend: BackendId, tag: &str, name: &str, body: &str) -> Option<String> {
    if let Some(v) = seed_mc_version(backend, tag) {
        return Some(v.to_string());
    }
    let patterns = [r"(?i)Minecraft(?::\s*Java Edition)?\s+(\d+\.\d+(?:\.\d+)?)", r"(?i)\bMC\s+(\d+\.\d+(?:\.\d+)?)"];
    for pat in patterns {
        let re = Regex::new(pat).expect("regex");
        if let Some(c) = re.captures(name).or_else(|| re.captures(body)) {
            return Some(c[1].to_string());
        }
    }
    None
}

/// Parse Calcite's markdown SHA-256 table (`| \`calcite-server-...\` | ... | \`<64hex>\` |`)
/// or generic `<64hex>  <filename>` lines from a release body or SHA256SUMS file.
pub fn parse_checksum_for_asset(text: &str, asset_name: &str) -> Option<String> {
    let hex_re = Regex::new(r"(?i)\b([0-9a-f]{64})\b").expect("regex");
    for line in text.lines() {
        if !line.contains(asset_name) {
            continue;
        }
        if let Some(c) = hex_re.captures(line) {
            return Some(c[1].to_ascii_lowercase());
        }
    }
    None
}

/// Select the best binary asset from a GitHub release for `(backend, os, arch)`.
fn pick_asset<'a>(backend: BackendId, assets: &'a [GhAsset], os: &str, arch: &str) -> Option<&'a GhAsset> {
    match backend {
        BackendId::BeichenMc => {
            // Never pick proxy, plugin-compile, .debug sidecars, or checksum files.
            let is_server = |n: &str| {
                n.starts_with("beichenmc-")
                    && !n.starts_with("beichenmc-proxy")
                    && !n.ends_with(".debug")
                    && !n.ends_with(".txt")
                    && !n.ends_with(".sig")
            };
            if os == "windows" && arch == "x86_64" {
                assets.iter().find(|a| is_server(&a.name) && a.name.ends_with("-windows-x86_64.exe"))
            } else if os == "linux" && arch == "x86_64" {
                // Prefer portable x86_64-v3 over v4 (v4 requires AVX-512).
                assets
                    .iter()
                    .find(|a| is_server(&a.name) && a.name.ends_with("-linux-x86_64-v3"))
                    .or_else(|| assets.iter().find(|a| is_server(&a.name) && a.name.ends_with("-linux-x86_64")))
            } else if os == "linux" && arch == "aarch64" {
                assets.iter().find(|a| is_server(&a.name) && a.name.ends_with("-linux-aarch64"))
            } else {
                None
            }
        }
        BackendId::Calcite => {
            let want = match (os, arch) {
                ("windows", "x86_64") => "calcite-server-windows-x86_64.exe",
                ("linux", "x86_64") => "calcite-server-linux-x86_64",
                ("linux", "aarch64") => "calcite-server-linux-aarch64",
                _ => return None,
            };
            assets.iter().find(|a| a.name == want)
        }
    }
}

fn pick_checksums_asset<'a>(backend: BackendId, assets: &'a [GhAsset], os: &str) -> Option<&'a GhAsset> {
    if backend != BackendId::BeichenMc {
        return None;
    }
    if os == "windows" {
        assets
            .iter()
            .find(|a| a.name == "SHA256SUMS-windows.txt")
            .or_else(|| assets.iter().find(|a| a.name == "SHA256SUMS.txt"))
    } else {
        assets.iter().find(|a| a.name == "SHA256SUMS.txt")
    }
}

fn parse_digest(raw: Option<&str>) -> Option<String> {
    let s = raw?.trim();
    let hex_part = s.strip_prefix("sha256:").or_else(|| s.strip_prefix("SHA256:")).unwrap_or(s);
    if hex_part.len() == 64 && hex_part.bytes().all(|b| b.is_ascii_hexdigit()) {
        Some(hex_part.to_ascii_lowercase())
    } else {
        None
    }
}

#[derive(Debug, Deserialize)]
struct GhRelease {
    #[serde(default)]
    tag_name: String,
    #[serde(default)]
    name: Option<String>,
    #[serde(default)]
    draft: bool,
    #[serde(default)]
    published_at: Option<String>,
    #[serde(default)]
    html_url: Option<String>,
    #[serde(default)]
    body: Option<String>,
    #[serde(default)]
    assets: Vec<GhAsset>,
}

#[derive(Debug, Deserialize)]
struct GhAsset {
    #[serde(default)]
    name: String,
    #[serde(default)]
    size: u64,
    #[serde(default)]
    browser_download_url: String,
    #[serde(default)]
    digest: Option<String>,
}

/// Fetch release metadata from GitHub for `backend` and update the cached list
/// in `registry.json`. Respects the 6h TTL unless `force` is true.
pub async fn refresh_releases(
    engine: &Engine,
    backend: BackendId,
    force: bool,
) -> EngineResult<Vec<DiscoveredRelease>> {
    let doc = load_registry(engine);
    let now = crate::platform::now_ms();
    if !force {
        if let Some(entry) = doc.backends.get(backend.as_str()) {
            if let Some(checked) = entry.last_checked_at {
                if now - checked < UPDATE_CHECK_TTL_MS && !entry.cached_releases.is_empty() {
                    return Ok(entry.cached_releases.clone());
                }
            }
        }
    }

    let endpoints = engine.local_server_state().endpoints();
    let url = endpoints.url_for(backend).to_string();
    validate_origin(&url, endpoints.allow_loopback)?;

    let opts = FetchOptions {
        headers: vec![
            ("User-Agent".into(), USER_AGENT.into()),
            ("Accept".into(), "application/vnd.github+json".into()),
        ],
        timeout: API_TIMEOUT,
    };
    let text = engine.http().fetch_text(&url, &opts).await?;
    let raw_releases: Vec<GhRelease> = serde_json::from_str(&text)
        .map_err(|e| EngineError::other(format!("invalid release JSON for {backend:?}: {e}")))?;

    let (os, arch) = host_os_arch();
    let discovered = parse_github_releases(backend, raw_releases, os, arch, endpoints.allow_loopback);

    update_registry(engine, |reg| {
        let entry = reg.backends.entry(backend.as_str().into()).or_default();
        entry.cached_releases = discovered.clone();
        entry.last_checked_at = Some(now);
    })?;

    Ok(discovered)
}

fn parse_github_releases(
    backend: BackendId,
    releases: Vec<GhRelease>,
    os: &str,
    arch: &str,
    allow_loopback: bool,
) -> Vec<DiscoveredRelease> {
    let mut out = Vec::new();
    for rel in releases {
        if rel.draft || rel.tag_name.trim().is_empty() {
            continue;
        }
        let Some(asset) = pick_asset(backend, &rel.assets, os, arch) else {
            continue;
        };
        if validate_origin(&asset.browser_download_url, allow_loopback).is_err() {
            continue;
        }
        let name = rel.name.clone().unwrap_or_else(|| rel.tag_name.clone());
        let body = rel.body.as_deref().unwrap_or("");
        let Some(mc_version) = infer_mc_version(backend, &rel.tag_name, &name, body) else {
            continue;
        };
        let body_sha256 = parse_checksum_for_asset(body, &asset.name);
        // Require GitHub digest (or fallback to release-body SHA-256 only if GitHub omitted digest).
        let Some(sha256) = parse_digest(asset.digest.as_deref()).or_else(|| body_sha256.clone()) else {
            tracing::warn!("[local-server] skipping {} {} (no SHA-256 digest)", backend.as_str(), rel.tag_name);
            continue;
        };
        if let Some(ref bsha) = body_sha256 {
            if bsha != &sha256 {
                tracing::warn!(
                    "[local-server] skipping {} {}: digest mismatch between GitHub API ({sha256}) and release notes ({bsha})",
                    backend.as_str(),
                    rel.tag_name
                );
                continue;
            }
        }
        let checksums_url = pick_checksums_asset(backend, &rel.assets, os)
            .filter(|a| validate_origin(&a.browser_download_url, allow_loopback).is_ok())
            .map(|a| a.browser_download_url.clone());

        out.push(DiscoveredRelease {
            tag: rel.tag_name,
            name: name.to_string(),
            mc_version,
            published_at: rel.published_at.unwrap_or_default(),
            html_url: rel.html_url.unwrap_or_default(),
            asset_name: asset.name.clone(),
            download_url: asset.browser_download_url.clone(),
            size_bytes: asset.size,
            sha256,
            checksums_url,
            body_sha256,
        });
    }
    out
}

/// Find the newest cached/discovered release compatible with `mc_version`.
pub fn latest_compatible<'a>(releases: &'a [DiscoveredRelease], mc_version: &str) -> Option<&'a DiscoveredRelease> {
    releases.iter().find(|r| r.mc_version == mc_version)
}

/// Download, dual-verify SHA-256, atomically commit into `versions/<tag>/`, and
/// mark active for its `mc_version`. Never overwrites other installed versions.
pub async fn install_release(
    engine: &Engine,
    backend: BackendId,
    release: &DiscoveredRelease,
) -> EngineResult<InstalledVersion> {
    let endpoints = engine.local_server_state().endpoints();
    validate_origin(&release.download_url, endpoints.allow_loopback)?;
    if release.size_bytes > MAX_BINARY_BYTES {
        return Err(EngineError::other(format!(
            "{} {} exceeds safety size cap ({} bytes)",
            backend.display_name(),
            release.tag,
            release.size_bytes
        )));
    }

    let dest_dir = version_dir(engine, backend, &release.tag);
    if version_install_complete(&dest_dir, backend) {
        let bin = dest_dir.join(backend.executable_name());
        let on_disk_sha = crate::ffmpeg::sha256_file(&bin).await.unwrap_or_default();
        if on_disk_sha == release.sha256 {
            let installed = InstalledVersion {
                tag: release.tag.clone(),
                mc_version: release.mc_version.clone(),
                sha256: release.sha256.clone(),
                size_bytes: std::fs::metadata(&bin).map(|m| m.len()).unwrap_or(release.size_bytes),
                installed_at: crate::platform::now_ms(),
                source_url: release.download_url.clone(),
            };
            record_installed(engine, backend, installed.clone())?;
            return Ok(installed);
        }
        // Corrupt binary on disk: clean and re-download.
        let _ = tokio::fs::remove_dir_all(&dest_dir).await;
    }

    // Secondary checksum lock (BeichenMC SHA256SUMS*.txt or Calcite body table).
    if let Some(ref sums_url) = release.checksums_url {
        validate_origin(sums_url, endpoints.allow_loopback)?;
        let opts = FetchOptions { headers: vec![("User-Agent".into(), USER_AGENT.into())], timeout: API_TIMEOUT };
        let text = engine.http().fetch_text(sums_url, &opts).await?;
        let Some(sidecar_sha) = parse_checksum_for_asset(&text, &release.asset_name) else {
            return Err(EngineError::other(format!(
                "{} checksum sidecar did not contain an entry for {}",
                backend.display_name(),
                release.asset_name
            )));
        };
        if sidecar_sha != release.sha256 {
            return Err(EngineError::other(format!(
                "SHA-256 mismatch between GitHub digest ({}) and checksum sidecar ({sidecar_sha}) for {} {}",
                release.sha256,
                backend.display_name(),
                release.tag
            )));
        }
    } else if backend == BackendId::Calcite {
        // Calcite releases publish a SHA-256 table in the release body: refuse if absent or mismatched.
        match release.body_sha256.as_deref() {
            Some(b) if b == release.sha256 => {}
            Some(b) => {
                return Err(EngineError::other(format!(
                    "Calcite {} SHA-256 mismatch between API ({}) and release notes ({b})",
                    release.tag, release.sha256
                )));
            }
            None => {
                return Err(EngineError::other(format!(
                    "Calcite {} release notes did not include a verifiable SHA-256 table for {}",
                    release.tag, release.asset_name
                )));
            }
        }
    }

    let versions_root = backend_dir(engine, backend).join("versions");
    tokio::fs::create_dir_all(&versions_root).await?;

    static STAGE_SEQ: AtomicU64 = AtomicU64::new(0);
    let seq = STAGE_SEQ.fetch_add(1, Ordering::Relaxed) + 1;
    let stage_dir = versions_root.join(format!(".staging-{}-{}-{seq}", sanitize_tag(&release.tag), std::process::id()));
    let _ = tokio::fs::remove_dir_all(&stage_dir).await;
    tokio::fs::create_dir_all(&stage_dir).await?;

    let outcome: EngineResult<InstalledVersion> = async {
        let bin_path = stage_dir.join(backend.executable_name());
        let dl_opts = DownloadOptions {
            headers: vec![("User-Agent".into(), USER_AGENT.into())],
            timeout: Some(DOWNLOAD_TIMEOUT),
            ..DownloadOptions::default()
        };
        engine.http().download_file(&release.download_url, &bin_path, &dl_opts).await?;

        let meta = tokio::fs::metadata(&bin_path).await?;
        if meta.len() > MAX_BINARY_BYTES || meta.len() == 0 {
            return Err(EngineError::other(format!(
                "downloaded {} binary has invalid size ({} bytes)",
                backend.display_name(),
                meta.len()
            )));
        }

        let got_sha = sha256_file_local(&bin_path).await?;
        if got_sha != release.sha256 {
            return Err(EngineError::other(format!(
                "SHA-256 verification failed for {} {} (got {got_sha}, expected {})",
                backend.display_name(),
                release.tag,
                release.sha256
            )));
        }

        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let mut perms = tokio::fs::metadata(&bin_path).await?.permissions();
            perms.set_mode(0o755);
            tokio::fs::set_permissions(&bin_path, perms).await?;
        }

        let installed = InstalledVersion {
            tag: release.tag.clone(),
            mc_version: release.mc_version.clone(),
            sha256: got_sha,
            size_bytes: meta.len(),
            installed_at: crate::platform::now_ms(),
            source_url: release.download_url.clone(),
        };
        let marker_json = serde_json::to_string_pretty(&installed)?;
        tokio::fs::write(stage_dir.join(COMPLETE_MARKER), format!("{marker_json}\n")).await?;

        if dest_dir.exists() {
            let _ = tokio::fs::remove_dir_all(&dest_dir).await;
        }
        tokio::fs::rename(&stage_dir, &dest_dir).await?;
        record_installed(engine, backend, installed.clone())?;
        Ok(installed)
    }
    .await;

    if outcome.is_err() {
        let _ = tokio::fs::remove_dir_all(&stage_dir).await;
    }
    outcome
}

fn record_installed(engine: &Engine, backend: BackendId, installed: InstalledVersion) -> EngineResult<()> {
    update_registry(engine, |reg| {
        let entry = reg.backends.entry(backend.as_str().into()).or_default();
        entry.active_by_mc.insert(installed.mc_version.clone(), installed.tag.clone());
        entry.installed.insert(installed.tag.clone(), installed);
    })
}

/// 1-click rollback / version switch among already-installed versions.
pub fn activate_version(engine: &Engine, backend: BackendId, tag: &str) -> EngineResult<InstalledVersion> {
    update_registry(engine, |reg| {
        let entry = reg.backends.get_mut(backend.as_str()).ok_or_else(|| {
            EngineError::not_found("NOT_INSTALLED", format!("{} has no installed versions", backend.display_name()))
        })?;
        let info = entry.installed.get(tag).cloned().ok_or_else(|| {
            EngineError::not_found("NOT_INSTALLED", format!("{} {tag} is not installed", backend.display_name()))
        })?;
        if !version_install_complete(&version_dir(engine, backend, tag), backend) {
            return Err(EngineError::other(format!("{} {tag} files are incomplete on disk", backend.display_name())));
        }
        entry.active_by_mc.insert(info.mc_version.clone(), info.tag.clone());
        Ok(info)
    })?
}

/// Remove an installed version directory and repoint active tag if another compatible version remains.
pub async fn uninstall_version(engine: &Engine, backend: BackendId, tag: &str) -> EngineResult<()> {
    let dir = version_dir(engine, backend, tag);
    // Update registry BEFORE removing files on disk so `load_registry`'s disk
    // reconciliation doesn't strip `tag` before we pick a fallback active version.
    update_registry(engine, |reg| {
        if let Some(entry) = reg.backends.get_mut(backend.as_str()) {
            let removed = entry.installed.shift_remove(tag);
            let removed_mc = removed.map(|i| i.mc_version);
            if let Some(mc_ver) = removed_mc {
                if entry.active_by_mc.get(&mc_ver).map(String::as_str) == Some(tag) {
                    let fallback = entry
                        .installed
                        .values()
                        .filter(|v| v.mc_version == mc_ver)
                        .max_by_key(|v| v.installed_at)
                        .map(|v| v.tag.clone());
                    match fallback {
                        Some(fb) => {
                            entry.active_by_mc.insert(mc_ver, fb);
                        }
                        None => {
                            entry.active_by_mc.shift_remove(&mc_ver);
                        }
                    }
                }
            }
        }
    })?;
    if dir.exists() {
        tokio::fs::remove_dir_all(&dir).await?;
    }
    Ok(())
}

/// Resolve the active executable path + version tag for `(backend, mc_version)`.
/// Custom local binary override wins when configured and present on disk.
pub fn resolve_installed_binary(
    engine: &Engine,
    doc: &RegistryDoc,
    backend: BackendId,
    mc_version: &str,
) -> Option<(PathBuf, String, bool)> {
    let entry = doc.backends.get(backend.as_str())?;
    if let Some(custom) = entry.custom_binary.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        let mc_ok =
            entry.custom_mc_version.as_deref().map(str::trim).filter(|s| !s.is_empty()).is_none_or(|v| v == mc_version);
        let p = PathBuf::from(custom);
        if mc_ok && p.is_file() {
            return Some((p, "custom".into(), true));
        }
    }
    let tag = entry.active_by_mc.get(mc_version)?;
    let dir = version_dir(engine, backend, tag);
    if version_install_complete(&dir, backend) {
        return Some((dir.join(backend.executable_name()), tag.clone(), false));
    }
    None
}

async fn sha256_file_local(path: &Path) -> EngineResult<String> {
    let p = path.to_path_buf();
    tokio::task::spawn_blocking(move || {
        use std::io::Read;
        let mut f = std::fs::File::open(&p)?;
        let mut h = Sha256::new();
        let mut buf = vec![0u8; 64 * 1024];
        loop {
            let n = f.read(&mut buf)?;
            if n == 0 {
                break;
            }
            h.update(&buf[..n]);
        }
        Ok::<String, std::io::Error>(hex::encode(h.finalize()))
    })
    .await
    .map_err(|e| EngineError::other(format!("sha256 task failed: {e}")))?
    .map_err(EngineError::from)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::test_support::{temp_engine, MockResponse, MockServer};
    use serde_json::json;

    fn sha256_hex(bytes: &[u8]) -> String {
        hex::encode(Sha256::digest(bytes))
    }

    #[test]
    fn infer_mc_version_uses_seed_and_regex() {
        assert_eq!(infer_mc_version(BackendId::BeichenMc, "v0.3.0", "BeichenMC v0.3.0", ""), Some("26.4".into()));
        assert_eq!(
            infer_mc_version(BackendId::Calcite, "beta-4", "Calcite beta 4", "Minecraft: Java Edition 26.4\n"),
            Some("26.4".into())
        );
        assert_eq!(
            infer_mc_version(BackendId::BeichenMc, "v0.3.1", "BeichenMC v0.3.1 (MC 26.4)", ""),
            Some("26.4".into())
        );
    }

    #[test]
    fn origin_allowlist_blocks_untrusted_hosts() {
        assert!(validate_origin("https://github.com/beichenmc/beichenmc/releases/download/v0.3.0/x", false).is_ok());
        assert!(validate_origin("https://objects.githubusercontent.com/abc", false).is_ok());
        assert!(validate_origin("http://github.com/beichenmc/beichenmc/x", false).is_err());
        assert!(validate_origin("https://evil.example.com/beichenmc.exe", false).is_err());
        assert!(validate_origin("http://127.0.0.1:1234/x", false).is_err());
        assert!(validate_origin("http://127.0.0.1:1234/x", true).is_ok());
    }

    #[tokio::test]
    async fn install_verifies_dual_sha256_and_supports_rollback() {
        let (_d, e) = temp_engine();
        let bin_v1 = b"fake-beichen-binary-v1".to_vec();
        let bin_v2 = b"fake-beichen-binary-v2".to_vec();
        let sha_v1 = sha256_hex(&bin_v1);
        let sha_v2 = sha256_hex(&bin_v2);
        let (os, arch) = host_os_arch();
        let asset_suffix = match (os, arch) {
            ("windows", "x86_64") => "windows-x86_64.exe",
            ("linux", "x86_64") => "linux-x86_64-v3",
            ("linux", "aarch64") => "linux-aarch64",
            _ => return,
        };
        let name_v1 = format!("beichenmc-v0.3.0-{asset_suffix}");
        let name_v2 = format!("beichenmc-v0.3.1-{asset_suffix}");
        let sums_v1 = format!("{sha_v1}  {name_v1}\n");
        let sums_v2 = format!("{sha_v2}  {name_v2}\n");

        let (b1, b2, s1, s2, bad_name) =
            (bin_v1.clone(), bin_v2.clone(), sums_v1.clone(), sums_v2.clone(), name_v1.clone());
        let srv = MockServer::start(move |req| match req.path.as_str() {
            "/bin/v1" => MockResponse::bytes(b1.clone()),
            "/bin/v2" => MockResponse::bytes(b2.clone()),
            "/bin/tampered" => MockResponse::bytes(b"evil-tampered-bytes".to_vec()),
            "/sums/v1" => MockResponse::bytes(s1.as_bytes().to_vec()),
            "/sums/v2" => MockResponse::bytes(s2.as_bytes().to_vec()),
            "/sums/bad" => MockResponse::bytes(format!("{}  {bad_name}\n", "0".repeat(64)).into_bytes()),
            _ => MockResponse::status(404),
        })
        .await;

        let rel_v1 = DiscoveredRelease {
            tag: "v0.3.0".into(),
            name: "BeichenMC v0.3.0".into(),
            mc_version: "26.4".into(),
            published_at: "2026-12-08T00:00:00Z".into(),
            html_url: srv.url("/rel/v1"),
            asset_name: name_v1.clone(),
            download_url: srv.url("/bin/v1"),
            size_bytes: bin_v1.len() as u64,
            sha256: sha_v1.clone(),
            checksums_url: Some(srv.url("/sums/v1")),
            body_sha256: None,
        };
        let rel_v2 = DiscoveredRelease {
            tag: "v0.3.1".into(),
            name: "BeichenMC v0.3.1".into(),
            mc_version: "26.4".into(),
            published_at: "2026-12-09T00:00:00Z".into(),
            html_url: srv.url("/rel/v2"),
            asset_name: name_v2,
            download_url: srv.url("/bin/v2"),
            size_bytes: bin_v2.len() as u64,
            sha256: sha_v2.clone(),
            checksums_url: Some(srv.url("/sums/v2")),
            body_sha256: None,
        };

        e.local_server_state().set_endpoints(ReleaseEndpoints {
            beichenmc_releases_url: srv.url("/releases"),
            calcite_releases_url: srv.url("/calcite"),
            allow_loopback: true,
        });

        // Sidecar mismatch is refused before committing.
        let bad_sidecar = DiscoveredRelease { checksums_url: Some(srv.url("/sums/bad")), ..rel_v1.clone() };
        assert!(install_release(&e, BackendId::BeichenMc, &bad_sidecar).await.is_err());
        assert!(!version_dir(&e, BackendId::BeichenMc, "v0.3.0").exists());

        // Tampered binary is refused.
        let tampered = DiscoveredRelease { download_url: srv.url("/bin/tampered"), ..rel_v1.clone() };
        assert!(install_release(&e, BackendId::BeichenMc, &tampered).await.is_err());

        // Install v1 then v2 side-by-side.
        let i1 = install_release(&e, BackendId::BeichenMc, &rel_v1).await.unwrap();
        assert_eq!(i1.tag, "v0.3.0");
        let i2 = install_release(&e, BackendId::BeichenMc, &rel_v2).await.unwrap();
        assert_eq!(i2.tag, "v0.3.1");

        // Active is v0.3.1; 1-click rollback restores v0.3.0 instantaneously.
        let doc = load_registry(&e);
        assert_eq!(resolve_installed_binary(&e, &doc, BackendId::BeichenMc, "26.4").unwrap().1, "v0.3.1");
        activate_version(&e, BackendId::BeichenMc, "v0.3.0").unwrap();
        let doc = load_registry(&e);
        assert_eq!(resolve_installed_binary(&e, &doc, BackendId::BeichenMc, "26.4").unwrap().1, "v0.3.0");

        // Uninstalling active v0.3.0 falls back to remaining v0.3.1.
        uninstall_version(&e, BackendId::BeichenMc, "v0.3.0").await.unwrap();
        let doc = load_registry(&e);
        assert_eq!(resolve_installed_binary(&e, &doc, BackendId::BeichenMc, "26.4").unwrap().1, "v0.3.1");
        let _ = json!({});
    }
}
