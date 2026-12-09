//! Local singleplayer server hosting (`BeichenMC` & `Calcite`).
//!
//! Supervises external standalone Rust Minecraft servers on behalf of the
//! in-game Singleplayer menu over the HMAC-signed loopback bridge
//! (`/api/bridge/local-server/*`) and exposes management APIs for the Slint
//! Settings UI.
//!
//! Guarantees:
//! - Loopback only (`127.0.0.1:<ephemeral>`), `max-players=1`, `white-list=true`.
//! - Microsoft accounts run `online-mode=true` (preserving Mojang UUIDs for
//!   tamed pets, advancements, and stats); offline accounts run `online-mode=false`.
//! - Bidirectional `level.dat` (`Data.Player`) <-> `players/data/<uuid>.dat` sync.
//! - Automatic pre-flight / pre-upgrade zip backups (LRU cap 3 per world).
//! - Trust-first updates (default `notify`, never silent overwrite, dual SHA-256
//!   verification, side-by-side versions with 1-click rollback, dev binary override).
//! - Clean teardown on disconnect, game exit (`handle_exit`), launcher shutdown,
//!   and stale-PID orphan sweep on next startup.

pub mod backend;
pub mod registry;
pub mod world_sync;

use std::collections::{HashMap, VecDeque};
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use indexmap::IndexMap;
use serde::{Deserialize, Serialize};
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::process::{Child, ChildStdin};
use tokio::sync::oneshot;

use crate::engine::Engine;
use crate::error::{EngineError, EngineResult};

pub use registry::{BackendId, DiscoveredRelease, InstalledVersion, ReleaseEndpoints, UpdatePolicy};

/// Maximum time to wait for a newly spawned server to print its ready line.
/// First-time Calcite launch downloads Mojang's ~50 MB `server.jar`, so allow 180 s.
const READY_TIMEOUT: Duration = Duration::from_secs(180);

/// Graceful stop wait after writing `stop\n` to stdin before killing.
const STOP_GRACE_TIMEOUT: Duration = Duration::from_secs(15);

/// Last N log lines retained per running local server for diagnostics.
const LOG_TAIL_CAP: usize = 60;

/// Ready marker printed by both BeichenMC (`boot::print()`) and Calcite (`server.rs:345`).
const READY_MARKER: &str = ")! For help, type ";

// ---------------------------------------------------------------------------
// Public DTOs (Loopback Bridge + Slint Settings UI)
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BackendLaunchStatus {
    pub id: String,
    pub name: String,
    pub license: String,
    pub compatible: bool,
    pub reason: Option<String>,
    pub installed_version: Option<String>,
    pub latest_version: Option<String>,
    pub latest_mc_version: Option<String>,
    pub update_available: bool,
    pub needs_extract: bool,
    pub using_custom_binary: bool,
    pub installed_versions: Vec<InstalledVersion>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ActiveSessionView {
    pub backend: String,
    pub version: String,
    pub world_id: String,
    pub port: u16,
    pub paused: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LaunchLocalServerStatus {
    pub mc_version: String,
    pub eula_accepted: bool,
    pub default_engine: String,
    pub update_policy: String,
    pub auto_backup: bool,
    pub world_engines: IndexMap<String, String>,
    pub backends: Vec<BackendLaunchStatus>,
    pub active_session: Option<ActiveSessionView>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SettingsBackendView {
    pub id: String,
    pub name: String,
    pub license: String,
    pub repo_url: String,
    pub installed_versions: Vec<InstalledVersion>,
    pub active_by_mc: IndexMap<String, String>,
    pub latest_release: Option<DiscoveredRelease>,
    pub cached_releases: Vec<DiscoveredRelease>,
    pub update_available: bool,
    pub custom_binary: String,
    pub custom_mc_version: String,
    pub auto_update: bool,
    pub disk_bytes: u64,
    pub last_checked_at: Option<i64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LocalServerSettingsView {
    pub default_engine: String,
    pub update_policy: String,
    pub auto_backup: bool,
    pub eula_accepted: bool,
    pub backups_dir: String,
    pub active_count: usize,
    pub backends: Vec<SettingsBackendView>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct LocalServerSettingsPatch {
    pub default_engine: Option<String>,
    pub update_policy: Option<String>,
    pub auto_backup: Option<bool>,
    pub eula_accepted: Option<bool>,
    pub custom_binary: Option<(BackendId, String)>,
    pub custom_mc_version: Option<(BackendId, String)>,
    pub auto_update: Option<(BackendId, bool)>,
}

#[derive(Debug, Clone)]
pub struct StartRequest {
    pub instance: String,
    pub game_dir: PathBuf,
    pub mc_version: String,
    pub backend: BackendId,
    pub world_id: String,
    pub player_name: String,
    /// Raw account UUID (32 hex or dashed) for Microsoft accounts, or empty for offline accounts.
    pub account_uuid: Option<String>,
    /// True when the launch uses an authenticated Microsoft account.
    pub is_microsoft_account: bool,
    pub render_distance: Option<i32>,
    pub simulation_distance: Option<i32>,
    pub accept_eula: bool,
    pub game_pid: Option<u32>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct JobSnapshot {
    pub job_id: String,
    /// `"downloading" | "extracting" | "backing_up" | "starting" | "ready" | "failed" | "cancelled"`
    pub state: String,
    pub progress_pct: Option<u8>,
    pub message: String,
    pub backend: String,
    pub version: Option<String>,
    pub port: Option<u16>,
    pub world_id: String,
    pub server_mods_warning: Vec<String>,
    pub error: Option<String>,
    pub error_code: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StopReply {
    pub ok: bool,
    pub stopped: bool,
    pub synced: bool,
}

// ---------------------------------------------------------------------------
// Internal state
// ---------------------------------------------------------------------------

struct JobEntry {
    snapshot: JobSnapshot,
    cancelled: Arc<AtomicBool>,
    updated_at: i64,
}

struct ActiveLocalServer {
    backend: BackendId,
    version: String,
    world_id: String,
    world_dir: PathBuf,
    player_uuid: String,
    is_26x: bool,
    port: u16,
    paused: bool,
    session_dir: PathBuf,
    cleanup_usercache: Option<PathBuf>,
    cache_calcite_jar_dst: Option<PathBuf>,
    cache_calcite_jar_src: Option<PathBuf>,
    child: Child,
    stdin: Option<ChildStdin>,
    log_tail: Arc<Mutex<VecDeque<String>>>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct PersistedSessionMeta {
    instance: String,
    backend: String,
    version: String,
    server_pid: u32,
    game_pid: Option<u32>,
    world_dir: String,
    started_at: i64,
}

/// Engine-owned in-memory state for local singleplayer servers.
#[derive(Default)]
pub struct LocalServerState {
    pub(crate) registry_lock: Mutex<()>,
    endpoints: Mutex<ReleaseEndpoints>,
    jobs: Mutex<HashMap<String, JobEntry>>,
    active: tokio::sync::Mutex<HashMap<String, ActiveLocalServer>>,
    active_count: AtomicUsize,
    skip_asset_prepare_for_tests: AtomicBool,
}

impl std::fmt::Debug for LocalServerState {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("LocalServerState").field("active_count", &self.active_count.load(Ordering::Relaxed)).finish()
    }
}

impl LocalServerState {
    pub fn endpoints(&self) -> ReleaseEndpoints {
        self.endpoints.lock().unwrap_or_else(|p| p.into_inner()).clone()
    }

    #[doc(hidden)]
    pub fn set_endpoints(&self, endpoints: ReleaseEndpoints) {
        *self.endpoints.lock().unwrap_or_else(|p| p.into_inner()) = endpoints;
    }

    #[doc(hidden)]
    pub fn set_skip_asset_prepare_for_tests(&self, skip: bool) {
        self.skip_asset_prepare_for_tests.store(skip, Ordering::Relaxed);
    }

    pub fn has_active(&self) -> bool {
        self.active_count.load(Ordering::Relaxed) > 0
    }
}

/// True when at least one local singleplayer server is currently running.
pub fn has_active_server(engine: &Engine) -> bool {
    engine.local_server_state().has_active()
}

// ---------------------------------------------------------------------------
// Status & Settings APIs
// ---------------------------------------------------------------------------

/// Compute status for an active Minecraft launch's Singleplayer screen.
pub async fn status_for_launch(
    engine: &Engine,
    instance: &str,
    mc_version: &str,
    check_updates: bool,
) -> LaunchLocalServerStatus {
    let initial = registry::load_registry(engine);
    if check_updates && initial.update_policy != UpdatePolicy::Manual {
        for backend in BackendId::ALL {
            if let Err(e) = registry::refresh_releases(engine, backend, false).await {
                tracing::debug!("[local-server] cached/offline release check for {}: {e}", backend.as_str());
            }
        }
    }

    let doc = registry::load_registry(engine);
    let mut backends = Vec::with_capacity(BackendId::ALL.len());
    for backend in BackendId::ALL {
        let entry = doc.backends.get(backend.as_str());
        let resolved = registry::resolve_installed_binary(engine, &doc, backend, mc_version);
        let (installed_version, using_custom_binary) = match resolved {
            Some((_, tag, custom)) => (Some(tag), custom),
            None => (None, false),
        };
        let cached = entry.map(|e| e.cached_releases.as_slice()).unwrap_or(&[]);
        let compat_release = registry::latest_compatible(cached, mc_version);
        let latest_overall = cached.first();

        let (compatible, reason) = if using_custom_binary || installed_version.is_some() || compat_release.is_some() {
            (true, None)
        } else if let Some(rel) = latest_overall {
            (
                false,
                Some(format!(
                    "{} {} targets Minecraft {} (this instance is {})",
                    backend.display_name(),
                    rel.tag,
                    rel.mc_version,
                    mc_version
                )),
            )
        } else if let Some(seed) = fallback_seed_mc_version(backend) {
            if seed == mc_version {
                (true, None)
            } else {
                (
                    false,
                    Some(format!(
                        "{} currently targets Minecraft {} (this instance is {})",
                        backend.display_name(),
                        seed,
                        mc_version
                    )),
                )
            }
        } else {
            (false, Some(format!("No {} release available for Minecraft {mc_version}", backend.display_name())))
        };

        let update_available = match (&installed_version, compat_release, using_custom_binary) {
            (Some(cur), Some(latest), false) => cur != &latest.tag,
            _ => false,
        };
        let installed_versions = entry
            .map(|e| e.installed.values().filter(|v| v.mc_version == mc_version).cloned().collect())
            .unwrap_or_default();

        backends.push(BackendLaunchStatus {
            id: backend.as_str().into(),
            name: backend.display_name().into(),
            license: backend.license().into(),
            compatible,
            reason,
            installed_version,
            latest_version: compat_release.map(|r| r.tag.clone()),
            latest_mc_version: compat_release.or(latest_overall).map(|r| r.mc_version.clone()),
            update_available,
            needs_extract: backend::needs_asset_prepare(engine, backend, mc_version),
            using_custom_binary,
            installed_versions,
        });
    }

    let active_session = {
        let map = engine.local_server_state().active.lock().await;
        map.get(instance).map(|s| ActiveSessionView {
            backend: s.backend.as_str().into(),
            version: s.version.clone(),
            world_id: s.world_id.clone(),
            port: s.port,
            paused: s.paused,
        })
    };

    // Filter world_engines down to entries for this instance (stripped to world_id -> engine).
    let prefix = format!("{instance}/");
    let world_engines = doc
        .world_engines
        .iter()
        .filter_map(|(k, v)| k.strip_prefix(&prefix).map(|wid| (wid.to_string(), v.clone())))
        .collect();

    LaunchLocalServerStatus {
        mc_version: mc_version.to_string(),
        eula_accepted: doc.eula_accepted,
        default_engine: doc.default_engine,
        update_policy: doc.update_policy.as_str().into(),
        auto_backup: doc.auto_backup,
        world_engines,
        backends,
        active_session,
    }
}

fn fallback_seed_mc_version(backend: BackendId) -> Option<&'static str> {
    match backend {
        BackendId::BeichenMc => Some("26.4"),
        BackendId::Calcite => Some("26.3"),
    }
}

/// Snapshot for the Launcher Settings UI card.
pub async fn settings_snapshot(engine: &Engine, force_check: bool) -> EngineResult<LocalServerSettingsView> {
    let initial = registry::load_registry(engine);
    if force_check || initial.update_policy != UpdatePolicy::Manual {
        for backend in BackendId::ALL {
            if let Err(e) = registry::refresh_releases(engine, backend, force_check).await {
                if force_check {
                    return Err(e);
                }
                tracing::debug!("[local-server] settings release check for {} skipped: {e}", backend.as_str());
            }
        }
    }

    let doc = registry::load_registry(engine);
    let mut backends = Vec::with_capacity(BackendId::ALL.len());
    for backend in BackendId::ALL {
        let entry = doc.backends.get(backend.as_str()).cloned().unwrap_or_default();
        let latest_release = entry.cached_releases.first().cloned();
        let update_available = entry.cached_releases.iter().any(|rel| {
            entry.active_by_mc.get(&rel.mc_version).is_some_and(|active_tag| active_tag != &rel.tag)
                && registry::latest_compatible(&entry.cached_releases, &rel.mc_version)
                    .is_some_and(|l| l.tag == rel.tag)
        });
        let disk_bytes = dir_size_bytes(&registry::backend_dir(engine, backend));
        let mut installed_versions: Vec<InstalledVersion> = entry.installed.values().cloned().collect();
        installed_versions.sort_by_key(|a| std::cmp::Reverse(a.installed_at));

        backends.push(SettingsBackendView {
            id: backend.as_str().into(),
            name: backend.display_name().into(),
            license: backend.license().into(),
            repo_url: format!("https://github.com/{}", backend.repo()),
            installed_versions,
            active_by_mc: entry.active_by_mc,
            latest_release,
            cached_releases: entry.cached_releases,
            update_available,
            custom_binary: entry.custom_binary.unwrap_or_default(),
            custom_mc_version: entry.custom_mc_version.unwrap_or_default(),
            auto_update: entry.auto_update,
            disk_bytes,
            last_checked_at: entry.last_checked_at,
        });
    }

    Ok(LocalServerSettingsView {
        default_engine: doc.default_engine,
        update_policy: doc.update_policy.as_str().into(),
        auto_backup: doc.auto_backup,
        eula_accepted: doc.eula_accepted,
        backups_dir: registry::backups_dir(engine).to_string_lossy().into_owned(),
        active_count: engine.local_server_state().active_count.load(Ordering::Relaxed),
        backends,
    })
}

fn dir_size_bytes(path: &Path) -> u64 {
    if !path.exists() {
        return 0;
    }
    let mut total = 0u64;
    let mut stack = vec![path.to_path_buf()];
    while let Some(dir) = stack.pop() {
        let Ok(rd) = std::fs::read_dir(&dir) else { continue };
        for entry in rd.flatten() {
            let Ok(ft) = entry.file_type() else { continue };
            if ft.is_symlink() {
                continue;
            }
            if ft.is_dir() {
                stack.push(entry.path());
            } else if ft.is_file() {
                total = total.saturating_add(entry.metadata().map(|m| m.len()).unwrap_or(0));
            }
        }
    }
    total
}

/// Apply a settings patch from the Launcher UI and persist `registry.json`.
pub async fn update_settings(
    engine: &Engine,
    patch: LocalServerSettingsPatch,
) -> EngineResult<LocalServerSettingsView> {
    registry::update_registry(engine, |reg| {
        if let Some(eng) = patch.default_engine {
            let norm = eng.trim().to_ascii_lowercase();
            if matches!(norm.as_str(), "vanilla" | "beichenmc" | "calcite") {
                reg.default_engine = norm;
            }
        }
        if let Some(pol) = patch.update_policy.as_deref().and_then(UpdatePolicy::parse) {
            reg.update_policy = pol;
        }
        if let Some(b) = patch.auto_backup {
            reg.auto_backup = b;
        }
        if let Some(accepted) = patch.eula_accepted {
            reg.eula_accepted = accepted;
            reg.eula_accepted_at = accepted.then(crate::platform::now_ms);
        }
        if let Some((backend, path)) = patch.custom_binary {
            let entry = reg.backends.entry(backend.as_str().into()).or_default();
            let trimmed = path.trim().to_string();
            entry.custom_binary = (!trimmed.is_empty()).then_some(trimmed);
        }
        if let Some((backend, mc)) = patch.custom_mc_version {
            let entry = reg.backends.entry(backend.as_str().into()).or_default();
            let trimmed = mc.trim().to_string();
            entry.custom_mc_version = (!trimmed.is_empty()).then_some(trimmed);
        }
        if let Some((backend, on)) = patch.auto_update {
            let entry = reg.backends.entry(backend.as_str().into()).or_default();
            entry.auto_update = on;
        }
    })?;
    settings_snapshot(engine, false).await
}

/// Persist one-time Minecraft EULA consent for local server asset extraction.
pub fn accept_eula(engine: &Engine) -> EngineResult<()> {
    registry::update_registry(engine, |reg| {
        reg.eula_accepted = true;
        reg.eula_accepted_at = Some(crate::platform::now_ms());
    })
}

/// Explicitly install either a named tag or the latest release (optionally filtered by MC version).
pub async fn install_backend_version(
    engine: &Engine,
    backend: BackendId,
    tag: Option<&str>,
    mc_version_hint: Option<&str>,
) -> EngineResult<InstalledVersion> {
    let releases = registry::refresh_releases(engine, backend, true).await?;
    let chosen = if let Some(wanted) = tag.filter(|t| !t.trim().is_empty()) {
        releases.iter().find(|r| r.tag == wanted).ok_or_else(|| {
            EngineError::not_found(
                "RELEASE_NOT_FOUND",
                format!("{} release {wanted} not found for this OS/arch", backend.display_name()),
            )
        })?
    } else if let Some(mc) = mc_version_hint.filter(|m| !m.trim().is_empty()) {
        registry::latest_compatible(&releases, mc).ok_or_else(|| {
            EngineError::not_found(
                "INCOMPATIBLE_MC_VERSION",
                format!("No {} release supports Minecraft {mc} on this platform", backend.display_name()),
            )
        })?
    } else {
        releases.first().ok_or_else(|| {
            EngineError::not_found(
                "RELEASE_NOT_FOUND",
                format!("No {} release available for this platform", backend.display_name()),
            )
        })?
    };
    registry::install_release(engine, backend, chosen).await
}

// ---------------------------------------------------------------------------
// Start / Poll / Cancel / Pause / Stop lifecycle
// ---------------------------------------------------------------------------

fn validate_world_id(world_id: &str) -> EngineResult<()> {
    let trimmed = world_id.trim();
    if trimmed.is_empty()
        || trimmed == "."
        || trimmed == ".."
        || trimmed.contains('/')
        || trimmed.contains('\\')
        || trimmed.contains('\0')
    {
        return Err(EngineError::bad_request("BAD_WORLD_ID", "world_id must be a single folder name"));
    }
    Ok(())
}

fn mint_job_id() -> String {
    use rand::Rng;
    let mut b = [0u8; 8];
    rand::rng().fill_bytes(&mut b);
    format!("ls-{}", hex::encode(b))
}

fn update_job(engine: &Engine, job_id: &str, f: impl FnOnce(&mut JobSnapshot)) {
    let mut jobs = engine.local_server_state().jobs.lock().unwrap_or_else(|p| p.into_inner());
    if let Some(entry) = jobs.get_mut(job_id) {
        f(&mut entry.snapshot);
        entry.updated_at = crate::platform::now_ms();
    }
}

fn is_job_cancelled(engine: &Engine, job_id: &str) -> bool {
    let jobs = engine.local_server_state().jobs.lock().unwrap_or_else(|p| p.into_inner());
    jobs.get(job_id).is_none_or(|e| e.cancelled.load(Ordering::Relaxed))
}

fn prune_old_jobs(jobs: &mut HashMap<String, JobEntry>) {
    let now = crate::platform::now_ms();
    jobs.retain(|_, v| {
        matches!(v.snapshot.state.as_str(), "downloading" | "extracting" | "backing_up" | "starting")
            || now - v.updated_at < 10 * 60 * 1000
    });
}

/// Start preparing and booting a local singleplayer server asynchronously.
/// Returns a `job_id` the client polls via [`poll_job`].
pub async fn start_job(engine: &Engine, req: StartRequest) -> EngineResult<String> {
    validate_world_id(&req.world_id)?;
    let saves_dir = req.game_dir.join("saves");
    let world_dir = saves_dir.join(&req.world_id);
    if !world_dir.is_dir() {
        return Err(EngineError::not_found(
            "WORLD_NOT_FOUND",
            format!("world folder does not exist: {}", world_dir.display()),
        ));
    }

    if req.accept_eula {
        accept_eula(engine)?;
    }
    let reg = registry::load_registry(engine);
    if !reg.eula_accepted {
        return Err(EngineError::api(
            412,
            "EULA_REQUIRED",
            "Minecraft EULA acceptance is required before extracting vanilla server data",
        ));
    }
    if world_sync::is_session_locked(&world_dir) {
        return Err(EngineError::conflict(
            "WORLD_LOCKED",
            "This world is currently locked by another process (session.lock)",
        ));
    }

    let server_mods_warning = world_sync::scan_server_side_mods(&req.game_dir);
    let job_id = mint_job_id();
    let cancelled = Arc::new(AtomicBool::new(false));
    let snapshot = JobSnapshot {
        job_id: job_id.clone(),
        state: "starting".into(),
        progress_pct: Some(5),
        message: format!("Preparing {}...", req.backend.display_name()),
        backend: req.backend.as_str().into(),
        version: None,
        port: None,
        world_id: req.world_id.clone(),
        server_mods_warning,
        error: None,
        error_code: None,
    };
    {
        let mut jobs = engine.local_server_state().jobs.lock().unwrap_or_else(|p| p.into_inner());
        prune_old_jobs(&mut jobs);
        jobs.insert(
            job_id.clone(),
            JobEntry { snapshot, cancelled: cancelled.clone(), updated_at: crate::platform::now_ms() },
        );
    }

    let e = engine.clone();
    let jid = job_id.clone();
    tokio::spawn(async move {
        if let Err(err) = run_start_job(&e, &jid, req, cancelled).await {
            if !is_job_cancelled(&e, &jid) {
                let env = err.envelope();
                tracing::warn!("[local-server] start job {jid} failed ({}): {}", env.code, env.message);
                update_job(&e, &jid, |s| {
                    s.state = "failed".into();
                    s.error_code = Some(env.code);
                    s.error = Some(env.message.clone());
                    s.message = env.message;
                });
            }
        }
    });

    Ok(job_id)
}

pub fn poll_job(engine: &Engine, job_id: &str) -> EngineResult<JobSnapshot> {
    let jobs = engine.local_server_state().jobs.lock().unwrap_or_else(|p| p.into_inner());
    jobs.get(job_id)
        .map(|e| e.snapshot.clone())
        .ok_or_else(|| EngineError::not_found("JOB_NOT_FOUND", format!("unknown local-server job: {job_id}")))
}

pub async fn cancel_job(engine: &Engine, job_id: &str, instance: &str) -> EngineResult<()> {
    {
        let mut jobs = engine.local_server_state().jobs.lock().unwrap_or_else(|p| p.into_inner());
        if let Some(entry) = jobs.get_mut(job_id) {
            entry.cancelled.store(true, Ordering::Relaxed);
            if !matches!(entry.snapshot.state.as_str(), "ready" | "failed") {
                entry.snapshot.state = "cancelled".into();
                entry.snapshot.message = "Cancelled".into();
            }
        }
    }
    let _ = stop_for_instance(engine, instance).await;
    Ok(())
}

async fn run_start_job(
    engine: &Engine,
    job_id: &str,
    req: StartRequest,
    cancelled: Arc<AtomicBool>,
) -> EngineResult<()> {
    let check_cancelled = || -> EngineResult<()> {
        if cancelled.load(Ordering::Relaxed) {
            return Err(EngineError::other("cancelled"));
        }
        Ok(())
    };

    // Stop any previous local server for this instance before starting a new one.
    let _ = stop_for_instance(engine, &req.instance).await;
    check_cancelled()?;

    // 1. Resolve (or download & verify) the backend binary.
    let mut doc = registry::load_registry(engine);
    let backend_auto = doc.update_policy == UpdatePolicy::Auto
        && doc.backends.get(req.backend.as_str()).is_some_and(|b| b.auto_update);
    let mut resolved = registry::resolve_installed_binary(engine, &doc, req.backend, &req.mc_version);

    let should_auto_upgrade = if let Some((_, ref cur_tag, false)) = resolved {
        if backend_auto {
            if let Ok(rels) = registry::refresh_releases(engine, req.backend, false).await {
                registry::latest_compatible(&rels, &req.mc_version).is_some_and(|l| &l.tag != cur_tag)
            } else {
                false
            }
        } else {
            false
        }
    } else {
        false
    };

    if resolved.is_none() || should_auto_upgrade {
        update_job(engine, job_id, |s| {
            s.state = "downloading".into();
            s.progress_pct = Some(15);
            s.message = format!("Downloading {} for Minecraft {}...", req.backend.display_name(), req.mc_version);
        });
        let installed = install_backend_version(engine, req.backend, None, Some(&req.mc_version)).await?;
        check_cancelled()?;
        doc = registry::load_registry(engine);
        resolved = registry::resolve_installed_binary(engine, &doc, req.backend, &req.mc_version);
        if resolved.is_none() {
            return Err(EngineError::other(format!(
                "{} {} installed but executable not found",
                req.backend.display_name(),
                installed.tag
            )));
        }
    }

    let (binary, version_tag, _is_custom) = resolved.expect("resolved above");
    update_job(engine, job_id, |s| {
        s.version = Some(version_tag.clone());
    });
    check_cancelled()?;

    // 2. One-time Mojang vanilla asset extraction (BeichenMC --extract with Temurin JDK 25).
    let skip_prepare = engine.local_server_state().skip_asset_prepare_for_tests.load(Ordering::Relaxed);
    if !skip_prepare && backend::needs_asset_prepare(engine, req.backend, &req.mc_version) {
        update_job(engine, job_id, |s| {
            s.state = "extracting".into();
            s.progress_pct = Some(35);
            s.message = format!(
                "Preparing Minecraft {} vanilla data for {} (one-time, ~30-60s)...",
                req.mc_version,
                req.backend.display_name()
            );
        });
        backend::prepare_backend_assets(engine, req.backend, &binary, &req.mc_version, &cancelled, |pct, msg| {
            update_job(engine, job_id, |s| {
                s.progress_pct = Some(pct);
                s.message = msg;
            });
        })
        .await?;
        check_cancelled()?;
    }

    let saves_dir = req.game_dir.join("saves");
    let world_dir = saves_dir.join(&req.world_id);

    // 3. Automatic pre-flight / pre-upgrade world backup.
    if doc.auto_backup && world_sync::needs_backup(&world_dir, req.backend, &version_tag) {
        update_job(engine, job_id, |s| {
            s.state = "backing_up".into();
            s.progress_pct = Some(55);
            s.message = format!(
                "Backing up '{}' before launching {} {}...",
                req.world_id,
                req.backend.display_name(),
                version_tag
            );
        });
        match world_sync::backup_world_zip(engine, &req.instance, &req.world_id, &world_dir, req.backend, &version_tag)
            .await
        {
            Ok(zip_path) => tracing::info!("[local-server] world backup created: {}", zip_path.display()),
            Err(e) => {
                return Err(EngineError::other(format!("World backup failed (aborting launch for safety): {e}")));
            }
        }
        check_cancelled()?;
    }

    // 4. Sync SP Data.Player -> dedicated players/data/<uuid>.dat + read world & video settings.
    update_job(engine, job_id, |s| {
        s.state = "starting".into();
        s.progress_pct = Some(75);
        s.message = format!("Starting {} {}...", req.backend.display_name(), version_tag);
    });

    let online_mode = req.is_microsoft_account;
    let player_uuid = if online_mode {
        req.account_uuid
            .as_deref()
            .and_then(world_sync::dashed_uuid)
            .ok_or_else(|| EngineError::bad_request("NO_PLAYER_UUID", "Microsoft launch is missing a valid UUID"))?
    } else {
        world_sync::offline_player_uuid(&req.player_name)
    };
    let is_26x = world_sync::uses_26x_player_layout(&req.mc_version);

    let world_meta = world_sync::read_world_meta(&world_dir)?;
    let _synced_in = world_sync::sync_sp_to_dedicated(&world_dir, &player_uuid, is_26x)?;

    let mut distances = world_sync::read_client_distances(&req.game_dir);
    if let Some(rd) = req.render_distance {
        distances.view_distance = rd.clamp(2, 32);
    }
    if let Some(sd) = req.simulation_distance {
        distances.simulation_distance = sd.clamp(5, 32);
    }

    let session_dir = registry::sessions_dir(engine).join(format!(
        "{}-{}",
        registry::sanitize_tag(&req.instance),
        registry::sanitize_tag(job_id)
    ));
    let spawn_req = backend::SpawnRequest {
        backend: req.backend,
        binary: binary.clone(),
        mc_version: req.mc_version.clone(),
        session_dir: session_dir.clone(),
        saves_dir: saves_dir.clone(),
        world_id: req.world_id.clone(),
        world_dir: world_dir.clone(),
        player_name: req.player_name.clone(),
        player_uuid: player_uuid.clone(),
        online_mode,
        world_meta,
        distances,
    };
    let spec = backend::build_spawn_spec(engine, &spawn_req)?;
    check_cancelled()?;

    // 5. Spawn child process with piped stdin/stdout/stderr and hidden console window.
    let mut cmd = tokio::process::Command::new(&spec.binary);
    cmd.args(&spec.args)
        .current_dir(&spec.cwd)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .kill_on_drop(false);
    for (k, v) in &spec.env {
        cmd.env(k, v);
    }
    #[cfg(windows)]
    {
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }

    let mut child = cmd.spawn().map_err(|e| {
        EngineError::other(format!("failed to start {} ({}): {e}", req.backend.display_name(), spec.binary.display()))
    })?;
    let server_pid = child.id().unwrap_or(0);
    let stdin = child.stdin.take();
    let stdout = child.stdout.take();
    let stderr = child.stderr.take();

    // Persist PID meta for orphan recovery if the launcher is ever hard-killed.
    let meta = PersistedSessionMeta {
        instance: req.instance.clone(),
        backend: req.backend.as_str().into(),
        version: version_tag.clone(),
        server_pid,
        game_pid: req.game_pid,
        world_dir: world_dir.to_string_lossy().into_owned(),
        started_at: crate::platform::now_ms(),
    };
    let _ = crate::paths::write_json_atomic(&session_dir.join("session.json"), &meta);

    let log_tail = Arc::new(Mutex::new(VecDeque::<String>::with_capacity(LOG_TAIL_CAP)));
    let (ready_tx, ready_rx) = oneshot::channel::<()>();
    let ready_tx = Arc::new(Mutex::new(Some(ready_tx)));

    if let Some(out) = stdout {
        spawn_log_reader(out, log_tail.clone(), ready_tx.clone(), req.backend);
    }
    if let Some(err_stream) = stderr {
        spawn_log_reader(err_stream, log_tail.clone(), ready_tx.clone(), req.backend);
    }

    // Wait for ready line, child early exit, cancellation, or timeout.
    let wait_res = wait_until_ready(&mut child, ready_rx, spec.port, &cancelled, &log_tail).await;
    if let Err(e) = wait_res {
        let _ = kill_child(&mut child).await;
        let _ = tokio::fs::remove_dir_all(&session_dir).await;
        return Err(e);
    }

    if cancelled.load(Ordering::Relaxed) {
        let _ = stop_child_gracefully(&mut child, stdin).await;
        let _ = tokio::fs::remove_dir_all(&session_dir).await;
        return Err(EngineError::other("cancelled"));
    }

    // Persist Calcite's downloaded server.jar right away if this was its first boot.
    persist_calcite_jar_cache(spec.cache_calcite_jar_src.as_deref(), spec.cache_calcite_jar_dst.as_deref());

    // Remember this world's preferred engine in registry.json.
    let _ = registry::update_registry(engine, |reg| {
        reg.world_engines.insert(format!("{}/{}", req.instance, req.world_id), req.backend.as_str().into());
    });

    // Register active server!
    {
        let mut active = engine.local_server_state().active.lock().await;
        active.insert(
            req.instance.clone(),
            ActiveLocalServer {
                backend: req.backend,
                version: version_tag.clone(),
                world_id: req.world_id.clone(),
                world_dir,
                player_uuid,
                is_26x,
                port: spec.port,
                paused: false,
                session_dir,
                cleanup_usercache: spec.cleanup_usercache,
                cache_calcite_jar_dst: spec.cache_calcite_jar_dst,
                cache_calcite_jar_src: spec.cache_calcite_jar_src,
                child,
                stdin,
                log_tail,
            },
        );
        engine.local_server_state().active_count.store(active.len(), Ordering::Relaxed);
    }

    tracing::info!(
        "[local-server] {} {} ready for '{}' (world '{}') on 127.0.0.1:{}",
        req.backend.display_name(),
        version_tag,
        req.instance,
        req.world_id,
        spec.port
    );

    update_job(engine, job_id, |s| {
        s.state = "ready".into();
        s.progress_pct = Some(100);
        s.port = Some(spec.port);
        s.message = format!("{} {} ready on 127.0.0.1:{}", req.backend.display_name(), version_tag, spec.port);
    });
    Ok(())
}

fn spawn_log_reader<R>(
    stream: R,
    tail: Arc<Mutex<VecDeque<String>>>,
    ready_tx: Arc<Mutex<Option<oneshot::Sender<()>>>>,
    backend: BackendId,
) where
    R: tokio::io::AsyncRead + Unpin + Send + 'static,
{
    tokio::spawn(async move {
        let mut lines = BufReader::new(stream).lines();
        while let Ok(Some(line)) = lines.next_line().await {
            tracing::debug!("[local-server:{}] {line}", backend.as_str());
            if line.contains(READY_MARKER) {
                if let Some(tx) = ready_tx.lock().unwrap_or_else(|p| p.into_inner()).take() {
                    let _ = tx.send(());
                }
            }
            let mut g = tail.lock().unwrap_or_else(|p| p.into_inner());
            if g.len() >= LOG_TAIL_CAP {
                g.pop_front();
            }
            g.push_back(line);
        }
    });
}

async fn wait_until_ready(
    child: &mut Child,
    mut ready_rx: oneshot::Receiver<()>,
    port: u16,
    cancelled: &AtomicBool,
    log_tail: &Arc<Mutex<VecDeque<String>>>,
) -> EngineResult<()> {
    let deadline = tokio::time::Instant::now() + READY_TIMEOUT;
    let mut poll = tokio::time::interval(Duration::from_millis(250));
    let mut elapsed_ticks: u32 = 0;

    loop {
        tokio::select! {
            res = &mut ready_rx => {
                if res.is_ok() {
                    return Ok(());
                }
                // Channel closed without ready: fall through to child exit check on next tick.
            }
            status = child.wait() => {
                let st = status.ok();
                let tail_text = format_log_tail(log_tail);
                // Windows STATUS_ILLEGAL_INSTRUCTION (0xC000001D / -1073741795 / 3221225501),
                // e.g. Calcite beta-3 prebuilt Windows binary compiled with AVX-512 on non-AVX-512 CPUs.
                let is_illegal_insn = st
                    .and_then(|s| s.code())
                    .is_some_and(|c| c as u32 == 0xC000_001D);
                if is_illegal_insn {
                    return Err(EngineError::other(format!(
                        "Local server crashed with Illegal Instruction (0xC000001D) — this release binary requires CPU instructions (such as AVX-512) unsupported on this PC. Wait for the next backend release or set a custom local build in Launcher Settings.\n{tail_text}"
                    )));
                }
                return Err(EngineError::other(format!(
                    "Local server exited before becoming ready ({st:?}).\n{tail_text}"
                )));
            }
            _ = poll.tick() => {
                if cancelled.load(Ordering::Relaxed) {
                    return Err(EngineError::other("cancelled"));
                }
                if tokio::time::Instant::now() >= deadline {
                    let tail_text = format_log_tail(log_tail);
                    return Err(EngineError::other(format!(
                        "Timed out waiting for local server on 127.0.0.1:{port}.\n{tail_text}"
                    )));
                }
                // Secondary readiness check after 3 seconds in case a custom binary logs a different ready phrase.
                elapsed_ticks += 1;
                if elapsed_ticks >= 12
                    && elapsed_ticks % 4 == 0
                    && tokio::time::timeout(
                        Duration::from_millis(120),
                        tokio::net::TcpStream::connect(("127.0.0.1", port)),
                    )
                    .await
                    .is_ok_and(|r| r.is_ok())
                {
                    return Ok(());
                }
            }
        }
    }
}

fn format_log_tail(log_tail: &Arc<Mutex<VecDeque<String>>>) -> String {
    let g = log_tail.lock().unwrap_or_else(|p| p.into_inner());
    g.iter().rev().take(10).cloned().collect::<Vec<_>>().into_iter().rev().collect::<Vec<_>>().join("\n")
}

/// Toggle singleplayer pause parity via `/tick freeze` / `/tick unfreeze` on server stdin.
pub async fn set_paused(engine: &Engine, instance: &str, paused: bool) -> EngineResult<bool> {
    let mut map = engine.local_server_state().active.lock().await;
    let Some(srv) = map.get_mut(instance) else {
        return Ok(false);
    };
    if srv.paused == paused {
        return Ok(true);
    }
    let cmd = if paused { "tick freeze\n" } else { "tick unfreeze\n" };
    if let Some(stdin) = srv.stdin.as_mut() {
        stdin.write_all(cmd.as_bytes()).await?;
        let _ = stdin.flush().await;
        srv.paused = paused;
        return Ok(true);
    }
    Ok(false)
}

/// Gracefully stop the active local server for `instance`, wait for world flush,
/// sync `players/data/<uuid>.dat` back into `level.dat` (`Data.Player`), and clean up.
pub async fn stop_for_instance(engine: &Engine, instance: &str) -> EngineResult<StopReply> {
    let removed = {
        let mut map = engine.local_server_state().active.lock().await;
        let srv = map.remove(instance);
        engine.local_server_state().active_count.store(map.len(), Ordering::Relaxed);
        srv
    };
    let Some(mut srv) = removed else {
        return Ok(StopReply { ok: true, stopped: false, synced: false });
    };

    tracing::info!(
        "[local-server] stopping {} {} for '{}' (world '{}')",
        srv.backend.display_name(),
        srv.version,
        instance,
        srv.world_id
    );

    let stdin = srv.stdin.take();
    let _ = stop_child_gracefully(&mut srv.child, stdin).await;
    let _ = &srv.log_tail;

    // Persist Calcite's downloaded Mojang server jar back into the shared cache if needed.
    persist_calcite_jar_cache(srv.cache_calcite_jar_src.as_deref(), srv.cache_calcite_jar_dst.as_deref());

    // Remove `<saves>/usercache.json` if Calcite created it where none existed before.
    if let Some(uc) = srv.cleanup_usercache.as_deref() {
        if uc.is_file() {
            let _ = std::fs::remove_file(uc);
        }
    }

    // Sync dedicated player `.dat` back into `level.dat` (`Data.Player`) so Vanilla SP stays in sync.
    let synced =
        match world_sync::sync_dedicated_to_sp(&srv.world_dir, &srv.player_uuid, srv.is_26x, srv.backend, &srv.version)
        {
            Ok(did) => did,
            Err(e) => {
                tracing::warn!("[local-server] post-stop player NBT sync failed for '{}': {e}", srv.world_id);
                false
            }
        };

    let _ = tokio::fs::remove_file(srv.session_dir.join("session.json")).await;
    let _ = tokio::fs::remove_dir_all(&srv.session_dir).await;
    Ok(StopReply { ok: true, stopped: true, synced })
}

/// Stop every active local singleplayer server cleanly (called on launcher shutdown).
pub async fn stop_all(engine: &Engine) {
    let names: Vec<String> = {
        let map = engine.local_server_state().active.lock().await;
        map.keys().cloned().collect()
    };
    for name in names {
        if let Err(e) = stop_for_instance(engine, &name).await {
            tracing::warn!("[local-server] shutdown stop failed for '{name}': {e}");
        }
    }
}

/// Sweep orphaned local server processes left over from a previous hard-killed launcher.
pub async fn sweep_orphans(engine: &Engine) {
    let sdir = registry::sessions_dir(engine);
    let Ok(rd) = std::fs::read_dir(&sdir) else { return };
    for entry in rd.flatten() {
        let dir = entry.path();
        if !dir.is_dir() {
            continue;
        }
        let meta_path = dir.join("session.json");
        let Ok(text) = std::fs::read_to_string(&meta_path) else {
            let _ = std::fs::remove_dir_all(&dir);
            continue;
        };
        let Ok(meta) = serde_json::from_str::<PersistedSessionMeta>(&text) else {
            let _ = std::fs::remove_dir_all(&dir);
            continue;
        };
        let game_alive = meta.game_pid.is_some_and(crate::platform::is_pid_alive);
        if game_alive {
            continue;
        }
        if meta.server_pid > 0 && crate::platform::is_pid_alive(meta.server_pid) {
            tracing::warn!(
                "[local-server] terminating orphaned {} (pid {}) for '{}'",
                meta.backend,
                meta.server_pid,
                meta.instance
            );
            terminate_pid(meta.server_pid).await;
        }
        let _ = std::fs::remove_dir_all(&dir);
    }
}

fn persist_calcite_jar_cache(src: Option<&Path>, dst: Option<&Path>) {
    let (Some(s), Some(d)) = (src, dst) else { return };
    if s.is_file() && !d.is_file() {
        if let Some(parent) = d.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        let tmp = d.with_extension("jar.part");
        if std::fs::copy(s, &tmp).is_ok() && std::fs::rename(&tmp, d).is_err() {
            let _ = std::fs::remove_file(&tmp);
        }
    }
}

async fn stop_child_gracefully(child: &mut Child, mut stdin: Option<ChildStdin>) -> EngineResult<()> {
    if let Some(ref mut sin) = stdin {
        let _ = sin.write_all(b"stop\n").await;
        let _ = sin.flush().await;
    }
    drop(stdin);
    match tokio::time::timeout(STOP_GRACE_TIMEOUT, child.wait()).await {
        Ok(_) => Ok(()),
        Err(_) => {
            tracing::warn!(
                "[local-server] server did not exit within {}s after `stop`; killing",
                STOP_GRACE_TIMEOUT.as_secs()
            );
            kill_child(child).await
        }
    }
}

async fn kill_child(child: &mut Child) -> EngineResult<()> {
    let _ = child.start_kill();
    let _ = tokio::time::timeout(Duration::from_secs(5), child.wait()).await;
    Ok(())
}

async fn terminate_pid(pid: u32) {
    #[cfg(windows)]
    {
        let mut cmd = tokio::process::Command::new("taskkill");
        cmd.args(["/T", "/F", "/PID", &pid.to_string()]).stdout(Stdio::null()).stderr(Stdio::null());
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        cmd.creation_flags(CREATE_NO_WINDOW);
        let _ = cmd.status().await;
    }
    #[cfg(unix)]
    {
        // SAFETY: sending SIGTERM to an orphaned child PID recorded by this launcher.
        unsafe {
            libc::kill(pid as i32, libc::SIGTERM);
        }
        tokio::time::sleep(Duration::from_millis(500)).await;
        if crate::platform::is_pid_alive(pid) {
            unsafe {
                libc::kill(pid as i32, libc::SIGKILL);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::nbt::{self, FullTag};
    use crate::test_support::temp_engine;

    fn write_test_world(game_dir: &Path, world_id: &str) -> PathBuf {
        let world = game_dir.join("saves").join(world_id);
        std::fs::create_dir_all(&world).unwrap();
        let mut player = IndexMap::new();
        player.insert("XpLevel".into(), FullTag::Int(12));
        let mut data = IndexMap::new();
        data.insert("LevelName".into(), FullTag::String(world_id.into()));
        data.insert("allowCommands".into(), FullTag::Byte(1));
        data.insert("Player".into(), FullTag::Compound(player));
        let mut root = IndexMap::new();
        root.insert("Data".into(), FullTag::Compound(data));
        nbt::write_gzip_nbt_atomic(&world.join("level.dat"), "", &root, false).unwrap();
        world
    }

    #[cfg(unix)]
    fn create_mock_server_binary(dir: &Path, cmd_log: &Path) -> PathBuf {
        use std::os::unix::fs::PermissionsExt;
        let script = dir.join("mock-beichenmc");
        let body = format!(
            "#!/bin/sh\necho 'Done (0.010s)! For help, type \"help\"'\nwhile IFS= read -r line; do\n  echo \"$line\" >> \"{}\"\n  if [ \"$line\" = \"stop\" ]; then exit 0; fi\ndone\n",
            cmd_log.display()
        );
        std::fs::write(&script, body).unwrap();
        std::fs::set_permissions(&script, std::fs::Permissions::from_mode(0o755)).unwrap();
        script
    }

    #[cfg(windows)]
    fn create_mock_server_binary(dir: &Path, cmd_log: &Path) -> PathBuf {
        let ps1 = dir.join("mock-beichenmc.ps1");
        let ps1_body = format!(
            "[Console]::Out.WriteLine('Done (0.010s)! For help, type \"help\"')\r\n\
             [Console]::Out.Flush()\r\n\
             while ($null -ne ($line = [Console]::In.ReadLine())) {{\r\n\
               [System.IO.File]::AppendAllText('{}', $line + \"`n\")\r\n\
               if ($line -eq 'stop') {{ exit 0 }}\r\n\
             }}\r\n",
            cmd_log.display().to_string().replace('\'', "''")
        );
        std::fs::write(&ps1, ps1_body).unwrap();
        let script = dir.join("mock-beichenmc.cmd");
        let body =
            format!("@echo off\r\npowershell -NoProfile -ExecutionPolicy Bypass -File \"{}\"\r\n", ps1.display());
        std::fs::write(&script, body).unwrap();
        script
    }

    #[tokio::test]
    async fn full_lifecycle_start_pause_stop_syncs_world_and_guards_eula() {
        let (d, e) = temp_engine();
        e.local_server_state().set_skip_asset_prepare_for_tests(true);
        let game_dir = d.path().join("instance");
        let world_dir = write_test_world(&game_dir, "Alpha");
        let cmd_log = d.path().join("stdin.log");
        let mock_bin = create_mock_server_binary(d.path(), &cmd_log);

        // Configure custom local binary override for BeichenMC.
        update_settings(
            &e,
            LocalServerSettingsPatch {
                custom_binary: Some((BackendId::BeichenMc, mock_bin.to_string_lossy().into_owned())),
                custom_mc_version: Some((BackendId::BeichenMc, "26.4".into())),
                ..Default::default()
            },
        )
        .await
        .unwrap();

        let mk_req = |accept_eula: bool| StartRequest {
            instance: "default".into(),
            game_dir: game_dir.clone(),
            mc_version: "26.4".into(),
            backend: BackendId::BeichenMc,
            world_id: "Alpha".into(),
            player_name: "Alex".into(),
            account_uuid: Some("11111111222233334444555566667777".into()),
            is_microsoft_account: true,
            render_distance: Some(12),
            simulation_distance: Some(8),
            accept_eula,
            game_pid: None,
        };

        // Refused until EULA is accepted.
        let err = start_job(&e, mk_req(false)).await.unwrap_err();
        assert_eq!(err.raw_code(), Some("EULA_REQUIRED"));

        // Path traversal in world_id is refused.
        let mut bad = mk_req(true);
        bad.world_id = "../escape".into();
        assert_eq!(start_job(&e, bad).await.unwrap_err().raw_code(), Some("BAD_WORLD_ID"));

        // Start with EULA accepted -> polls to ready.
        let job_id = start_job(&e, mk_req(true)).await.unwrap();
        let deadline = tokio::time::Instant::now() + Duration::from_secs(10);
        let snap = loop {
            let s = poll_job(&e, &job_id).unwrap();
            if s.state == "ready" || s.state == "failed" {
                break s;
            }
            assert!(tokio::time::Instant::now() < deadline, "timed out waiting for mock server: {s:?}");
            tokio::time::sleep(Duration::from_millis(50)).await;
        };
        assert_eq!(snap.state, "ready", "job failed: {snap:?}");
        assert!(snap.port.is_some());
        assert!(has_active_server(&e));

        // Pre-flight backup was automatically created.
        let backup_dir = registry::backups_dir(&e).join("default").join("Alpha");
        assert!(std::fs::read_dir(&backup_dir).unwrap().count() == 1);

        // Pause & unfreeze write commands to stdin.
        assert!(set_paused(&e, "default", true).await.unwrap());
        assert!(set_paused(&e, "default", false).await.unwrap());

        // Simulate server modifying player XP before stopping.
        let pdat = world_sync::player_dat_path(&world_dir, "11111111-2222-3333-4444-555566667777", true);
        assert!(pdat.is_file());
        let (_, mut pmap) = nbt::read_gzip_nbt(&pdat).unwrap();
        pmap.insert("XpLevel".into(), FullTag::Int(77));
        nbt::write_gzip_nbt_atomic(&pdat, "", &pmap, false).unwrap();

        let stopped = stop_for_instance(&e, "default").await.unwrap();
        assert!(stopped.stopped);
        assert!(stopped.synced);
        assert!(!has_active_server(&e));

        // Verify stdin commands reached the server process.
        let cmds = std::fs::read_to_string(&cmd_log).unwrap();
        assert!(cmds.contains("tick freeze"), "cmds: {cmds}");
        assert!(cmds.contains("tick unfreeze"), "cmds: {cmds}");
        assert!(cmds.contains("stop"), "cmds: {cmds}");

        // Verify Data.Player synced back into level.dat!
        let (_, lvl) = nbt::read_gzip_nbt(&world_dir.join("level.dat")).unwrap();
        assert_eq!(
            lvl["Data"].as_compound().unwrap()["Player"].as_compound().unwrap().get("XpLevel"),
            Some(&FullTag::Int(77))
        );
    }
}
