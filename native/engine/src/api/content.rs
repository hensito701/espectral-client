//! Facade — cluster **content** (routes/instances.mjs, mods.mjs, mrpack.mjs,
//! import.mjs, servers.mjs, client.mjs, and the instance-icon routes of
//! misc.mjs).
//!
//! | JS route                                               | method |
//! |--------------------------------------------------------|--------|
//! | GET    /api/instances                                  | [`Engine::list_instances`] |
//! | POST   /api/instances                                  | [`Engine::create_instance`] |
//! | GET    /api/instances/:name                            | [`Engine::get_instance_detail`] |
//! | DELETE /api/instances/:name                            | [`Engine::delete_instance`] |
//! | PATCH  /api/instances/:name                            | [`Engine::patch_instance`] |
//! | GET    /api/instances/:name/servers                    | [`Engine::instance_servers`] |
//! | PUT    /api/instances/:name/servers                    | [`Engine::put_instance_servers`] |
//! | GET    /api/instances/:name/options                    | [`Engine::instance_options`] |
//! | POST   /api/instances/:name/options/import             | [`Engine::import_instance_options`] |
//! | POST   /api/instances/:name/icon                       | [`Engine::upload_instance_icon`] |
//! | DELETE /api/instances/:name/icon                       | [`Engine::remove_instance_icon`] |
//! | GET    /api/instances/:name/icon                       | [`Engine::instance_icon`] |
//! | GET    /api/instances/:name/mods                       | [`Engine::list_mods`] |
//! | GET    /api/instances/:name/mods-dir                   | [`Engine::mods_dir`] |
//! | POST   /api/instances/:name/mods/:filename/enable      | [`Engine::set_mod_enabled`] (true) |
//! | POST   /api/instances/:name/mods/:filename/disable     | [`Engine::set_mod_enabled`] (false) |
//! | POST   /api/instances/:name/mods/install               | [`Engine::install_mod_preset`] |
//! | GET    /api/instances/:name/mods/preset                | [`Engine::mod_preset_info`] |
//! | GET    /api/modrinth/search                            | [`Engine::search_modrinth`] |
//! | POST   /api/instances/:name/mods/install-modrinth      | [`Engine::install_modrinth_mod`] |
//! | POST   /api/instances/import-mrpack                    | [`Engine::import_mrpack`] |
//! | GET    /api/import/sources                             | [`Engine::import_sources`] |
//! | POST   /api/instances/:name/import                     | [`Engine::import_profile`] |
//! | GET    /api/servers                                    | [`Engine::server_statuses`] |
//! | GET    /api/news (native-only, no JS route)              | [`Engine::fetch_news`] |
//! | GET    /api/instances/:name/client                     | [`Engine::get_client_info`] |
//! | PATCH  /api/instances/:name/client                     | [`Engine::patch_client`] |
//!
//! Guards that read game-launch state use `Engine::active_instances()`
//! (rename / delete-while-running → 409 ALREADY_RUNNING; `running` flags).
//! routes/mods.mjs codes are lowercase and verbatim (EngineError::api_verbatim).

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Mutex, OnceLock, RwLock};
use std::time::{Duration, Instant};

use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::engine::Engine;
use crate::error::{EngineError, EngineResult};
use crate::fabric_compat::ModCompatReport;
use crate::packs::{
    PackCopyResult, PackInstallResult, PackKind, PackUnwrapResult, PackUpdate, ResourcePackEntry, ServerPackCacheInfo,
    ShadersState, ZipPackKind,
};
use crate::types::{
    ClientInfo, ClientPatch, CompatBatchFixResult, CopyModsPlan, CopyModsResult, CreateInstanceRequest, ImportResult,
    ImportSource, InstanceDetail, InstanceMeta, InstancePatch, InstanceSummary, Loader, ModBatchUpdateResult, ModEntry,
    ModInstallPlan, ModInstallPreview, ModPinReply, ModPreset, ModPresetInfo, ModRef, ModUndoResult, ModUpdatesReport,
    ModVersionItem, ModVersionSwitchPlan, ModVersionSwitchResult, ModVersionsReply, ModrinthCategory,
    ModrinthProjectDetail, ModrinthSearchResult, OptionsPair, OrphanLib, OverwritePolicy, ReleaseChannel, ServerEntry,
    ServerStatus,
};

use super::{DeletedReply, PathReply, QueuedReply};

/// Tunables / endpoints of the content cluster. Defaults are the JS
/// constants; tests point the endpoints at a loopback `MockServer` and
/// inject the import roots so nothing touches the real network or home dir.
#[derive(Debug, Clone)]
pub struct ContentSettings {
    /// #noticias feed export (BalasGPT bot); news.rs FETCH_TIMEOUT applies.
    pub news_url: String,
    /// mods.mjs MODRINTH_API.
    pub modrinth_api: String,
    /// servers.mjs status API base (`<base>/3/<host>`).
    pub mcsrvstat_api: String,
    /// mrpack.mjs PACK_FILE_HOSTS (`host` or `host:port`).
    pub pack_file_hosts: Vec<String>,
    /// Accept `http:` pack-file URLs (tests only; the JS requires https).
    pub pack_file_allow_http: bool,
    /// Bundled branding jars dir (None = resolve next to the exe / repo assets).
    pub branding_dir: Option<PathBuf>,
    /// Import detection roots (None = from the environment, like the JS).
    pub import_roots: Option<crate::import::ImportRoots>,
    /// createInstance background work: library seeding + Fabric performance preset.
    pub background_on_create: bool,
    /// mods.mjs fetchJsonWithRetry backoff base (JS 1000 ms * attempt).
    pub modrinth_retry_backoff: Duration,
    /// servers.mjs FETCH_TIMEOUT_MS.
    pub server_status_timeout: Duration,
    /// `REPLAY_MOD_PINS_BY_VERSION` override: version -> pin. None = the
    /// built-in table (tests point it at a mock origin).
    pub capture_pins: Option<Vec<(String, crate::mods::ReplayModPin)>>,
    /// `CAPTURE_SHADER_PACKS` override. None = the built-in packs.
    pub capture_shader_packs: Option<Vec<crate::mods::ShaderPack>>,
}

impl Default for ContentSettings {
    fn default() -> Self {
        ContentSettings {
            news_url: crate::news::NEWS_API.to_string(),
            modrinth_api: crate::mods::MODRINTH_API.to_string(),
            mcsrvstat_api: crate::servers::MCSRVSTAT_API.to_string(),
            pack_file_hosts: crate::mrpack::PACK_FILE_HOSTS.iter().map(|s| s.to_string()).collect(),
            pack_file_allow_http: false,
            branding_dir: None,
            import_roots: None,
            background_on_create: true,
            modrinth_retry_backoff: Duration::from_millis(1000),
            server_status_timeout: Duration::from_millis(10_000),
            capture_pins: None,
            capture_shader_packs: None,
        }
    }
}

/// `GET /v2/tag/category` snapshot: when it was fetched, and (project type, category) pairs.
pub(crate) type CategoryTags = (Instant, Vec<(String, ModrinthCategory)>);

/// content in-memory state (caches that the JS kept at module level).
#[derive(Debug, Default)]
pub struct ContentState {
    pub(crate) settings: RwLock<ContentSettings>,
    /// instances.mjs modSetHashCache: game dir -> (stat key, hash).
    pub(crate) mod_set_hash: Mutex<HashMap<PathBuf, (String, String)>>,
    /// mods.mjs metaCache: Modrinth version id -> version JSON.
    pub(crate) version_meta: Mutex<HashMap<String, Value>>,
    /// mods.mjs bestVersionCache: `project\0version\0loader` -> best version (None = no listed build).
    pub(crate) best_version: Mutex<HashMap<String, Option<Value>>>,
    /// sha1 -> Modrinth version JSON (None = confirmed unknown on Modrinth).
    pub(crate) sha1_versions: Mutex<HashMap<String, Option<Value>>>,
    /// project id -> Modrinth project JSON (one batched GET /projects feeds
    /// the mod list icons and the updater titles).
    pub(crate) project_meta: Mutex<HashMap<String, Value>>,
    /// `sha1_versions` needs each jar's hash first; hashing every jar on every
    /// search is slow, so mod jars memoize by (path, mtime, len) -> sha1.
    pub(crate) jar_sha1: Mutex<HashMap<PathBuf, (std::time::SystemTime, u64, String)>>,
    /// mods.mjs brandingManifestCache: dir -> branding.json (None = absent/broken).
    pub(crate) branding_manifest: Mutex<HashMap<PathBuf, Option<Value>>>,
    /// Install previews by `instance\0project\0root version`, so committing right after a
    /// preview reuses its planned upgrades instead of repeating the network work.
    pub(crate) install_previews: Mutex<HashMap<String, (Instant, ModInstallPreview)>>,
    /// Modrinth search responses keyed by request URL (newest first, 60 s, at most 32 entries).
    /// The instance's installed flags are applied after the cache, so they are never stale.
    pub(crate) search_cache: Mutex<Vec<(String, Instant, Value)>>,
    /// `GET /v2/tag/category` as (project type, category), refetched after 24 h.
    pub(crate) category_tags: Mutex<Option<CategoryTags>>,
    /// servers.mjs cache: host -> (fetched_at ms, status).
    pub(crate) server_status: Mutex<HashMap<String, (i64, ServerStatus)>>,
    /// reqwest client that never follows redirects (mrpack pack-file host checks).
    /// news.rs memo: (Instant, shaped feed) for MEMO_TTL dedup.
    pub(crate) news_memo: Mutex<Option<(Instant, crate::news::NewsFeed)>>,
    pub(crate) no_redirect_client: OnceLock<reqwest::Client>,
    /// packs: resource-pack format read from a client jar (positive results only), per Minecraft version.
    pub(crate) pack_format: Mutex<HashMap<String, (u32, u32)>>,
    /// packs: texture scan per pack file, memoized by (path, mtime, size).
    pub(crate) pack_scans: Mutex<HashMap<crate::packs::PackStamp, std::sync::Arc<crate::packs::PackScan>>>,
    /// packs: SHA-1 per pack file, memoized by the same stamp.
    pub(crate) pack_sha1: Mutex<HashMap<crate::packs::PackStamp, String>>,
}

impl Engine {
    /// This cluster's in-memory state.
    pub(crate) fn content_state(&self) -> &ContentState {
        &self.inner.content
    }

    /// Current content settings (endpoints, import roots, background toggles).
    pub fn content_settings(&self) -> ContentSettings {
        self.inner.content.settings.read().unwrap_or_else(|p| p.into_inner()).clone()
    }

    /// Change the content settings (tests point endpoints at a mock server).
    #[doc(hidden)]
    pub fn update_content_settings(&self, f: impl FnOnce(&mut ContentSettings)) {
        let mut g = self.inner.content.settings.write().unwrap_or_else(|p| p.into_inner());
        f(&mut g);
    }
}

pub(crate) async fn on_engine_start(engine: &Engine) -> EngineResult<()> {
    // Deleted instances are kept for a month, then removed for good.
    let bg = engine.clone();
    engine.spawn_background("instances", async move {
        let (count, freed) = crate::instances::empty_trash(&bg, Some(crate::instances::TRASH_MAX_AGE_MS)).await?;
        if count > 0 {
            tracing::info!("[instances] removed {count} instance(s) deleted over 30 days ago ({freed} bytes)");
        }
        Ok(())
    });
    Ok(())
}

pub(crate) async fn on_engine_shutdown(_engine: &Engine) {}

/// routes/mods.mjs `sendError(err, fallbackStatus, fallbackCode)`: the
/// error's own integer status and code win, else the fallbacks; the code is
/// sent verbatim (no UPPER_SNAKE normalization).
pub(crate) fn send_error(err: EngineError, fallback_status: u16, fallback_code: &str) -> EngineError {
    match err {
        EngineError::NotImplemented(_) => err,
        EngineError::Api { status, code, message, .. } => EngineError::api_verbatim(status, code, message),
        EngineError::Http(ref h) => {
            let status = h.status().unwrap_or(fallback_status);
            let code = err.raw_code().unwrap_or(fallback_code).to_string();
            EngineError::api_verbatim(status, code, err.to_string())
        }
        other => EngineError::api_verbatim(fallback_status, fallback_code, other.to_string()),
    }
}

/// routes/import.mjs NAME_RE (no dots, unlike the instances regex).
fn is_import_route_name(name: &str) -> bool {
    let n = name.chars().count();
    (1..=40).contains(&n) && name.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, ' ' | '_' | '-'))
}

/// `{ servers }`
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ServersReply {
    pub servers: Vec<ServerEntry>,
}

/// PUT servers -> `{ count }`
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CountReply {
    pub count: usize,
}

/// `{ options }`
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct OptionsReply {
    pub options: Vec<OptionsPair>,
}

/// POST options/import -> `{ copied, count, options }`
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct OptionsImportReply {
    pub copied: bool,
    pub count: usize,
    pub options: Vec<OptionsPair>,
}

/// Icon upload/remove -> `{ ok, has_icon }`
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct IconReply {
    pub ok: bool,
    pub has_icon: bool,
}

/// Mod toggle -> `{ filename, enabled }`
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ModToggleReply {
    pub filename: String,
    pub enabled: bool,
}

/// GET /api/modrinth/search query (`q`, `version`, `loader`, `instance`, `offset`).
#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
pub struct ModrinthSearchQuery {
    /// Empty = explore mode (most downloaded).
    #[serde(default)]
    pub q: String,
    #[serde(default)]
    pub version: Option<String>,
    #[serde(default)]
    pub loader: Option<String>,
    #[serde(default)]
    pub instance: Option<String>,
    #[serde(default)]
    pub offset: u64,
    /// Modrinth `index` sort: "relevance" | "downloads" | "follows" |
    /// "newest" | "updated". None = `downloads` when `q` is empty (explore)
    /// and `relevance` for a real query.
    #[serde(default)]
    pub sort: Option<String>,
    /// Search excludes server-side-only mods by default
    /// (`["client_side!=unsupported"]` facet); true keeps them listed.
    #[serde(default)]
    pub include_server_only: bool,
    /// "mod" (default) | "resourcepack" | "shader" | "modpack"; other values are 400 `invalid_project_type`.
    #[serde(default)]
    pub project_type: Option<String>,
    /// Selected category slugs: OR within the list, AND with the other facets.
    #[serde(default)]
    pub categories: Vec<String>,
    /// Drop the Minecraft version facet (explore every version).
    #[serde(default)]
    pub any_version: bool,
}

/// POST install-modrinth body.
#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
pub struct InstallModrinthRequest {
    pub project_id: String,
    /// Install despite declared conflicts (else 409 `mod_conflicts`).
    #[serde(default)]
    pub force: bool,
}

/// POST /api/instances/import-mrpack body.
#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
pub struct ImportMrpackRequest {
    /// .mrpack file or unpacked pack dir (400 BAD_PATH when empty).
    pub path: String,
    /// >= 512 (400 BAD_MEMORY).
    #[serde(default)]
    pub memory_mb: Option<u32>,
}

/// import-mrpack -> `{ summary, already_exists? }`
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ImportMrpackReply {
    pub summary: InstanceSummary,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub already_exists: Option<bool>,
}

/// POST /api/instances/:name/import body.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ImportProfileRequest {
    pub source_id: String,
    pub overwrite_policy: OverwritePolicy,
    /// Also copy the source's resource packs: the ones its options.txt enables, or every pack in
    /// its folder when options.txt names none (see `import::import_profile_with_packs`).
    #[serde(default)]
    pub include_resourcepacks: bool,
}

/// GET /api/servers -> `{ servers }`
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ServerStatusesReply {
    pub servers: Vec<ServerStatus>,
}

impl Engine {
    fn with_running(&self, mut s: InstanceSummary) -> InstanceSummary {
        s.running = Some(self.active_instances().contains(&s.name));
        s
    }

    /// GET /api/instances -> summaries with `running`.
    pub async fn list_instances(&self) -> EngineResult<Vec<InstanceSummary>> {
        let list = crate::instances::list_instances(self).await?;
        Ok(list.into_iter().map(|s| self.with_running(s)).collect())
    }

    /// The "Novedades" feed: #noticias via `ContentSettings::news_url`
    /// (`ESPECTRAL_NEWS_URL` env wins; `file://` reads a local document).
    /// `force` skips the short in-memory dedup. On fetch failure the result
    /// comes from `<data>/news-cache.json` with `stale` set; no cache = error.
    pub async fn fetch_news(&self, force: bool) -> EngineResult<crate::news::NewsFeed> {
        crate::news::fetch_news(self, force).await
    }

    /// POST /api/instances -> InstanceSummary (409 INVALID_NAME / ALREADY_EXISTS /
    /// FABRIC_UNAVAILABLE, 400 VERSION_REQUIRED / BAD_LOADER / LOADER_VERSION_REQUIRED / BAD_HUE / BAD_GAME_DIR).
    pub async fn create_instance(&self, req: CreateInstanceRequest) -> EngineResult<InstanceSummary> {
        crate::instances::create_instance(self, req).await
    }

    /// GET /api/instances/:name -> `{ summary(+running), mods, servers, options, aot }`
    /// (also retro-seeds branding in the background).
    pub async fn get_instance_detail(&self, name: &str) -> EngineResult<InstanceDetail> {
        let mut detail = crate::instances::get_instance_detail(self, name).await?;
        // Retro-seed branding for old instances that predate the preset.
        let bg = self.clone();
        let inst = InstanceMeta {
            name: detail.summary.name.clone(),
            version: detail.summary.version.clone(),
            loader: detail.summary.loader,
            game_dir: detail.summary.game_dir.clone(),
            ..Default::default()
        };
        self.spawn_background("mods", async move { crate::mods::ensure_branding_seeded(&bg, &inst).await });
        detail.summary.running = Some(self.active_instances().contains(name));
        Ok(detail)
    }

    /// DELETE /api/instances/:name -> `{ deleted, trash }` (moved to `<name>.deleted.<ms>`).
    pub async fn delete_instance(&self, name: &str) -> EngineResult<DeletedReply> {
        let (deleted, trash) = crate::instances::delete_instance(self, name).await?;
        Ok(DeletedReply { deleted, trash: Some(trash) })
    }

    /// Copy an instance (mods, config, worlds, packs, options, icon) into a
    /// new one named `new_name`. Blocked while the source is running (its
    /// worlds are being written): 409 ALREADY_RUNNING.
    pub async fn duplicate_instance(&self, name: &str, new_name: &str) -> EngineResult<InstanceSummary> {
        if self.active_instances().contains(name) {
            return Err(EngineError::conflict(
                "ALREADY_RUNNING",
                format!("instance '{name}' is running; stop it before duplicating"),
            ));
        }
        let s = crate::instances::duplicate_instance(self, name, new_name).await?;
        Ok(self.with_running(s))
    }

    /// Deleted instances still on disk, newest first.
    pub async fn list_trash(&self) -> EngineResult<Vec<crate::types::TrashedInstance>> {
        crate::instances::list_trash(self).await
    }

    /// Bring a deleted instance back (under a free name when its own was taken).
    pub async fn restore_trashed(&self, id: &str) -> EngineResult<InstanceSummary> {
        let s = crate::instances::restore_trashed(self, id).await?;
        Ok(self.with_running(s))
    }

    /// Remove one deleted instance for good -> bytes freed.
    pub async fn purge_trashed(&self, id: &str) -> EngineResult<u64> {
        crate::instances::purge_trashed(self, id).await
    }

    /// Remove every deleted instance for good -> (instances, bytes freed).
    pub async fn empty_trash(&self) -> EngineResult<(u32, u64)> {
        crate::instances::empty_trash(self, None).await
    }

    /// Disk used by the instance, by kind.
    pub async fn instance_disk_usage(&self, name: &str) -> EngineResult<crate::types::InstanceDiskUsage> {
        crate::instances::disk_usage(self, name).await
    }

    /// Delete the instance's old logs and crash reports -> bytes freed.
    pub async fn clean_instance(&self, name: &str) -> EngineResult<u64> {
        crate::instances::clean_instance(self, name).await
    }

    /// Bytes free on the volume that holds the launcher's data (None = unknown).
    pub fn free_disk_space(&self) -> Option<u64> {
        crate::platform::free_space(self.paths().data_dir())
    }

    /// Screenshots of the instance (`<game dir>/screenshots`), newest first.
    pub async fn list_screenshots(&self, name: &str) -> EngineResult<Vec<crate::screenshots::Screenshot>> {
        crate::screenshots::list_screenshots(self, name).await
    }

    /// Delete one screenshot of the instance by file name.
    pub async fn delete_screenshot(&self, name: &str, file: &str) -> EngineResult<()> {
        crate::screenshots::delete_screenshot(self, name, file).await
    }

    /// Write the instance to `dest` as a shareable `.mrpack`.
    pub async fn export_instance_mrpack(
        &self,
        name: &str,
        dest: &std::path::Path,
        options: crate::mrpack_export::ExportMrpackOptions,
    ) -> EngineResult<crate::mrpack_export::ExportMrpackResult> {
        crate::mrpack_export::export_mrpack(self, name, dest, &options).await
    }

    /// PATCH /api/instances/:name -> InstanceSummary (rename blocked while running: 409 ALREADY_RUNNING).
    pub async fn patch_instance(&self, name: &str, patch: InstancePatch) -> EngineResult<InstanceSummary> {
        let wants_rename = patch.rename_target().map(|r| r.trim()).map(|r| !r.is_empty() && r != name).unwrap_or(false);
        if wants_rename && self.active_instances().contains(name) {
            return Err(EngineError::conflict(
                "ALREADY_RUNNING",
                format!("instance '{name}' is running; stop it before renaming"),
            ));
        }
        // Toggling capture tools rewrites the mods dir (Replay Mod in/out). A
        // live JVM scans that directory at boot and crashes on a jar that
        // disappears mid-session, so the same guard as a rename applies.
        if patch.capture_tools.is_some() && self.active_instances().contains(name) {
            return Err(EngineError::conflict(
                "ALREADY_RUNNING",
                format!("instance '{name}' is running; stop it before changing capture tools"),
            ));
        }
        crate::instances::patch_instance(self, name, &patch).await
    }

    /// GET /api/instances/:name/servers -> `{ servers }` (servers.dat via crate::nbt).
    pub async fn instance_servers(&self, name: &str) -> EngineResult<ServersReply> {
        Ok(ServersReply { servers: crate::instances::read_servers_dat(self, name).await? })
    }

    /// PUT /api/instances/:name/servers `{ servers }` -> `{ count }`.
    pub async fn put_instance_servers(&self, name: &str, servers: Vec<ServerEntry>) -> EngineResult<CountReply> {
        Ok(CountReply { count: crate::instances::write_servers(self, name, &servers).await? })
    }

    /// GET /api/instances/:name/options -> `{ options: [[key, value]…] }`.
    pub async fn instance_options(&self, name: &str) -> EngineResult<OptionsReply> {
        Ok(OptionsReply { options: crate::instances::read_options(self, name).await? })
    }

    /// POST /api/instances/:name/options/import `{ source }` (400 BAD_REQUEST when empty).
    pub async fn import_instance_options(&self, name: &str, source: &str) -> EngineResult<OptionsImportReply> {
        let source = source.trim();
        if source.is_empty() {
            return Err(EngineError::bad_request("BAD_REQUEST", "source is required"));
        }
        let (copied, count, options) = crate::instances::import_options_from_instance(self, name, source).await?;
        Ok(OptionsImportReply { copied, count, options })
    }

    /// POST /api/instances/:name/icon `{ image_base64 }` (util::decode_png_image).
    pub async fn upload_instance_icon(&self, name: &str, image_base64: &str) -> EngineResult<IconReply> {
        let png = crate::util::decode_png_image(Some(image_base64))?;
        crate::instances::write_instance_icon(self, name, &png).await?;
        Ok(IconReply { ok: true, has_icon: true })
    }

    /// DELETE /api/instances/:name/icon -> `{ ok, has_icon: false }`.
    pub async fn remove_instance_icon(&self, name: &str) -> EngineResult<IconReply> {
        crate::instances::remove_instance_icon(self, name).await?;
        Ok(IconReply { ok: true, has_icon: false })
    }

    /// GET /api/instances/:name/icon -> PNG bytes (404 NOT_FOUND when absent).
    pub async fn instance_icon(&self, name: &str) -> EngineResult<Vec<u8>> {
        crate::instances::read_instance_icon(self, name).await
    }

    /// GET /api/instances/:name/mods -> ModEntry[] (500 `mods_list_failed`).
    pub async fn list_mods(&self, name: &str) -> EngineResult<Vec<ModEntry>> {
        crate::mods::list_mods(self, name).await.map_err(|e| send_error(e, 500, "mods_list_failed"))
    }

    /// GET /api/instances/:name/mods-dir -> `{ path }` (effective dir, created).
    pub async fn mods_dir(&self, name: &str) -> EngineResult<PathReply> {
        let r: EngineResult<PathReply> = async {
            let inst = crate::instances::get_instance(self, name).await?;
            let dir = crate::instances::effective_mods_dir(self, &inst);
            std::fs::create_dir_all(&dir)?;
            Ok(PathReply { path: dir.to_string_lossy().into_owned() })
        }
        .await;
        r.map_err(|e| send_error(e, 500, "mods_dir_failed"))
    }

    /// POST .../mods/:filename/enable|disable -> `{ filename, enabled }`.
    pub async fn set_mod_enabled(&self, name: &str, filename: &str, enabled: bool) -> EngineResult<ModToggleReply> {
        let fallback = if enabled { "mod_enable_failed" } else { "mod_disable_failed" };
        let filename = crate::mods::set_mod_enabled(self, name, filename, enabled)
            .await
            .map_err(|e| send_error(e, 500, fallback))?;
        Ok(ModToggleReply { filename, enabled })
    }

    /// DELETE .../mods/:filename -> `{ deleted }` (409 `ALREADY_RUNNING`, 400 `branding_protected`).
    pub async fn delete_mod(&self, name: &str, filename: &str) -> EngineResult<DeletedReply> {
        if self.active_instances().contains(name) {
            return Err(EngineError::conflict(
                "ALREADY_RUNNING",
                format!("instance '{name}' is running; stop it before deleting mods"),
            ));
        }
        let deleted =
            crate::mods::delete_mod(self, name, filename).await.map_err(|e| send_error(e, 500, "mod_delete_failed"))?;
        Ok(DeletedReply { deleted, trash: None })
    }

    /// Local Fabric compatibility check (`fabric.mod.json` + nested jars, zero network).
    pub async fn check_mods_compat(&self, name: &str) -> EngineResult<ModCompatReport> {
        crate::fabric_compat::check_instance_mods_compat(self, name)
            .await
            .map_err(|e| send_error(e, 500, "mods_compat_failed"))
    }

    /// List available Modrinth versions for an installed mod (release/beta/alpha).
    pub async fn list_mod_versions(&self, name: &str, filename: &str) -> EngineResult<ModVersionsReply> {
        crate::mods::list_mod_versions(self, name, filename)
            .await
            .map_err(|e| send_error(e, 500, "mod_versions_failed"))
    }

    /// Preview switching an installed mod to `target_version_id`, including
    /// companion updates (e.g. Iris when Sodium changes).
    pub async fn plan_mod_version_switch(
        &self,
        name: &str,
        filename: &str,
        target_version_id: &str,
    ) -> EngineResult<ModVersionSwitchPlan> {
        crate::mods::plan_mod_version_switch(self, name, filename, target_version_id)
            .await
            .map_err(|e| send_error(e, 500, "mod_switch_plan_failed"))
    }

    /// Find the best Modrinth version of an installed mod that satisfies a Fabric version predicate.
    pub async fn find_mod_version_for_predicate(
        &self,
        name: &str,
        filename: &str,
        predicate: &str,
    ) -> EngineResult<Option<ModVersionItem>> {
        crate::mods::find_mod_version_for_predicate(self, name, filename, predicate)
            .await
            .map_err(|e| send_error(e, 500, "mod_versions_failed"))
    }

    /// Apply a mod version switch (+ optional companion updates). Blocked while running.
    pub async fn apply_mod_version_switch(
        &self,
        name: &str,
        filename: &str,
        target_version_id: &str,
        include_companions: bool,
    ) -> EngineResult<ModVersionSwitchResult> {
        if self.active_instances().contains(name) {
            return Err(EngineError::conflict(
                "ALREADY_RUNNING",
                format!("instance '{name}' is running; stop it before changing mod versions"),
            ));
        }
        crate::mods::apply_mod_version_switch(self, name, filename, target_version_id, include_companions)
            .await
            .map_err(|e| send_error(e, 500, "mod_switch_failed"))
    }

    /// Pin or unpin a mod against "Update all" (project id or base filename).
    pub async fn set_mod_pinned(&self, name: &str, filename_or_pid: &str, pinned: bool) -> EngineResult<ModPinReply> {
        crate::mod_updates::set_mod_pinned(self, name, filename_or_pid, pinned)
            .await
            .map_err(|e| send_error(e, 500, "mod_pin_failed"))
    }

    /// Batched "check for updates": one `POST /version_files/update` plus a
    /// project-version fallback for projects it answered with beta/alpha.
    pub async fn check_mod_updates(&self, name: &str, channel: ReleaseChannel) -> EngineResult<ModUpdatesReport> {
        crate::mod_updates::check_mod_updates(self, name, channel)
            .await
            .map_err(|e| send_error(e, 500, "mod_updates_failed"))
    }

    /// "Update all" (or a chosen subset): aligned companion targets, every
    /// download SHA-1 verified before any jar is swapped, rollback manifest
    /// under `backups/`. Blocked while running.
    pub async fn apply_mod_updates(
        &self,
        name: &str,
        filenames: Option<Vec<String>>,
    ) -> EngineResult<ModBatchUpdateResult> {
        if self.active_instances().contains(name) {
            return Err(EngineError::conflict(
                "ALREADY_RUNNING",
                format!("instance '{name}' is running; stop it before updating mods"),
            ));
        }
        crate::mod_updates::apply_mod_updates(self, name, filenames)
            .await
            .map_err(|e| send_error(e, 500, "mod_update_failed"))
    }

    /// Restore the jars saved by the last batch update. Blocked while running.
    pub async fn undo_last_mod_update(&self, name: &str) -> EngineResult<ModUndoResult> {
        if self.active_instances().contains(name) {
            return Err(EngineError::conflict(
                "ALREADY_RUNNING",
                format!("instance '{name}' is running; stop it before undoing a mod update"),
            ));
        }
        crate::mod_updates::undo_last_mod_update(self, name)
            .await
            .map_err(|e| send_error(e, 500, "mod_update_undo_failed"))
    }

    /// Enabled mods that require this jar (disable guard: `(filename, name)`).
    pub async fn dependents_of_mod(&self, name: &str, filename: &str) -> EngineResult<Vec<(String, String)>> {
        crate::mod_updates::dependents_of_mod(self, name, filename)
            .await
            .map_err(|e| send_error(e, 500, "mod_dependents_failed"))
    }

    /// Libraries the deleted mod was the last dependent of (orphan cleanup).
    pub async fn orphaned_libraries_after_delete(&self, name: &str, filename: &str) -> EngineResult<Vec<OrphanLib>> {
        crate::mods::orphaned_libraries_after_delete(self, name, filename)
            .await
            .map_err(|e| send_error(e, 500, "mod_orphans_failed"))
    }

    /// Icon declared inside the jar (fabric.mod.json `icon` / mods.toml
    /// `logoFile`), for local mods with no Modrinth project.
    pub async fn mod_embedded_icon(&self, name: &str, filename: &str) -> EngineResult<Option<Vec<u8>>> {
        crate::mod_updates::mod_embedded_icon(self, name, filename)
            .await
            .map_err(|e| send_error(e, 500, "mod_icon_failed"))
    }

    /// Pre-install compatibility & upgrade preview for installing a Modrinth
    /// project. `version_id` selects a specific build (None = newest for this
    /// instance) and `include_optional` lists optional dependency project ids
    /// the player checked (they become installs instead of suggestions).
    pub async fn preview_modrinth_install(
        &self,
        name: &str,
        project_id: &str,
        version_id: Option<String>,
        include_optional: Vec<String>,
    ) -> EngineResult<ModInstallPreview> {
        if project_id.is_empty() {
            return Err(EngineError::api_verbatim(400, "modrinth_project_id_required", "missing project_id"));
        }
        crate::mods::preview_modrinth_install(self, name, project_id, version_id.as_deref(), &include_optional)
            .await
            .map_err(|e| send_error(e, 500, "mod_preview_failed"))
    }

    /// Commit a Modrinth install, optionally applying dependency/companion
    /// upgrades first. Same `version_id` / `include_optional` selections as
    /// the preview.
    pub async fn commit_modrinth_install(
        &self,
        name: &str,
        project_id: &str,
        apply_upgrades: bool,
        force: bool,
        version_id: Option<String>,
        include_optional: Vec<String>,
    ) -> EngineResult<ModInstallPlan> {
        if project_id.is_empty() {
            return Err(EngineError::api_verbatim(400, "modrinth_project_id_required", "missing project_id"));
        }
        if self.active_instances().contains(name) {
            return Err(EngineError::conflict(
                "ALREADY_RUNNING",
                format!("instance '{name}' is running; stop it before installing mods"),
            ));
        }
        crate::mods::commit_modrinth_install(
            self,
            name,
            project_id,
            apply_upgrades,
            force,
            version_id.as_deref(),
            &include_optional,
        )
        .await
        .map_err(|e| send_error(e, 500, "mod_install_modrinth_failed"))
    }

    /// Batch "Fix all safe issues" for a stopped instance (409 ALREADY_RUNNING while running).
    pub async fn apply_safe_compat_fixes(&self, name: &str) -> EngineResult<CompatBatchFixResult> {
        if self.active_instances().contains(name) {
            return Err(EngineError::conflict(
                "ALREADY_RUNNING",
                format!("instance '{name}' is running; stop it before fixing mods"),
            ));
        }
        crate::mods::apply_safe_compat_fixes(self, name).await.map_err(|e| send_error(e, 500, "mod_compat_fix_failed"))
    }

    /// Resolve a Fabric mod id (e.g. `fabric-api`, `cloth-config`) to a Modrinth project.
    pub async fn resolve_modrinth_for_mod_id(&self, name: &str, mod_id: &str) -> EngineResult<Option<ModRef>> {
        crate::mods::resolve_modrinth_for_mod_id(self, name, mod_id)
            .await
            .map_err(|e| send_error(e, 502, "modrinth_lookup_failed"))
    }

    /// POST .../mods/install `{ preset }` -> `{ queued: true }` (background install).
    pub async fn install_mod_preset(&self, name: &str, preset: ModPreset) -> EngineResult<QueuedReply> {
        crate::resolver::load_instance_meta(self, name).map_err(|e| send_error(e, 500, "mod_install_failed"))?;
        let bg = self.clone();
        let n = name.to_string();
        self.spawn_background("mods", async move {
            if let Err(e) = crate::mods::install_preset(&bg, &n, preset).await {
                tracing::error!("[mods] install failed for {n}: {e}");
            }
            Ok(())
        });
        Ok(QueuedReply { queued: true })
    }

    /// GET .../mods/preset -> `{ supported, loader, note, branding }`.
    pub async fn mod_preset_info(&self, name: &str) -> EngineResult<ModPresetInfo> {
        let inst =
            crate::resolver::load_instance_meta(self, name).map_err(|e| send_error(e, 404, "instance_not_found"))?;
        let note = match inst.loader {
            Loader::Mako => Some("Mako Native does not load Java mods".into()),
            Loader::Neoforge | Loader::Forge => Some("Conjunto de rendimiento solo disponible en Fabric".to_string()),
            Loader::Vanilla => {
                Some("vanilla instances use integrated no-fog/fullbright (Settings → Client)".to_string())
            }
            Loader::Fabric => crate::mods::pin_note_for_version(&inst.version),
        };
        let branding = crate::mods::supports_branding(self, &inst.version, inst.loader);
        let versions = crate::mods::branding_versions(self).join(", ");
        Ok(ModPresetInfo {
            supported: inst.loader == Loader::Fabric && crate::mods::supports_performance_bundle(&inst.version),
            loader: inst.loader,
            note,
            branding: crate::types::BrandingPresetInfo {
                supported: branding,
                note: if branding {
                    None
                } else {
                    Some(format!(
                        "no bundled brand mod for {} on {}; branding covers {}",
                        inst.version,
                        inst.loader,
                        if versions.is_empty() { "nothing" } else { versions.as_str() }
                    ))
                },
            },
        })
    }

    /// GET /api/modrinth/search -> `{ results, total, offset, limit }` (502 `modrinth_search_failed`).
    pub async fn search_modrinth(&self, query: ModrinthSearchQuery) -> EngineResult<ModrinthSearchResult> {
        crate::mods::search_modrinth(self, &query).await.map_err(|e| send_error(e, 502, "modrinth_search_failed"))
    }

    /// Modrinth tags of one project type (`GET /v2/tag/category`, 24 h cache; a built-in list
    /// when Modrinth is unreachable). 400 `invalid_project_type` for unknown types.
    pub async fn modrinth_categories(&self, project_type: &str) -> EngineResult<Vec<ModrinthCategory>> {
        crate::mods::modrinth_categories(self, project_type)
            .await
            .map_err(|e| send_error(e, 502, "modrinth_categories_failed"))
    }

    /// Project detail for the Modrinth modal. `instance` limits the versions to its Minecraft
    /// version (and loader for mods/modpacks) and fills the `installed` flags.
    pub async fn modrinth_project_detail(
        &self,
        id_or_slug: &str,
        instance: Option<&str>,
    ) -> EngineResult<ModrinthProjectDetail> {
        crate::mods::modrinth_project_detail(self, id_or_slug, instance.filter(|i| !i.is_empty()))
            .await
            .map_err(|e| send_error(e, 502, "modrinth_project_failed"))
    }

    /// Install a Modrinth modpack as a new instance. `version_id` None = the newest release.
    /// The `.mrpack` is SHA-1 verified into `cache/mrpacks/` and imported like a local file
    /// (400 `modrinth_project_id_required`, 400 `BAD_MEMORY` below 512 MiB).
    pub async fn install_modrinth_modpack(
        &self,
        project_id: &str,
        version_id: Option<&str>,
        memory_mb: Option<u32>,
    ) -> EngineResult<ImportMrpackReply> {
        if project_id.is_empty() {
            return Err(EngineError::api_verbatim(400, "modrinth_project_id_required", "missing project_id"));
        }
        if let Some(mb) = memory_mb {
            if mb < 512 {
                return Err(EngineError::bad_request("BAD_MEMORY", "memory_mb must be an integer >= 512"));
            }
        }
        let version_id = version_id.filter(|v| !v.is_empty());
        let r = crate::mods::install_modrinth_modpack(self, project_id, version_id, memory_mb)
            .await
            .map_err(|e| send_error(e, 500, "modpack_install_failed"))?;
        Ok(ImportMrpackReply { summary: r.summary, already_exists: r.already_exists.then_some(true) })
    }

    /// A Modrinth project link (`modrinth.com/<type>/<slug>`) pasted into the search box:
    /// `(project_type, slug)`, or None for anything else.
    pub fn parse_modrinth_url(&self, text: &str) -> Option<(String, String)> {
        crate::mods::parse_modrinth_url(text)
    }

    /// POST .../mods/install-modrinth -> plan summary + `queued: true`
    /// (409 `mod_conflicts` unless force; 400 `modrinth_project_id_required`).
    pub async fn install_modrinth_mod(&self, name: &str, req: InstallModrinthRequest) -> EngineResult<ModInstallPlan> {
        if req.project_id.is_empty() {
            return Err(EngineError::api_verbatim(400, "modrinth_project_id_required", "missing project_id"));
        }
        let fail = |e| send_error(e, 500, "mod_install_modrinth_failed");
        let inst = crate::resolver::load_instance_meta(self, name).map_err(fail)?;
        let loader = inst.loader.content_loader();
        let plan = crate::mods::plan_mod_install(self, &inst, &req.project_id, loader).await.map_err(fail)?;
        if !plan.conflicts.is_empty() && !req.force {
            let titles: Vec<&str> = plan.conflicts.iter().map(|c| c.title.as_str()).collect();
            return Err(EngineError::api_verbatim(409, "mod_conflicts", titles.join(", ")));
        }
        let reply = ModInstallPlan {
            queued: true,
            project: plan.project.clone(),
            dependencies: plan.dependencies.clone(),
            missing: plan.missing.clone(),
            optional: plan.optional.clone(),
            conflicts: plan.conflicts.clone(),
        };
        let bg = self.clone();
        let (n, pid) = (name.to_string(), req.project_id.clone());
        self.spawn_background("mods", async move {
            if let Err(e) = crate::mods::install_modrinth_mod(&bg, &n, &pid, Some(loader), Some(plan)).await {
                tracing::error!("[mods] install-modrinth failed for {n}: {e}");
            }
            Ok(())
        });
        Ok(reply)
    }

    /// Preview copying / auto-migrating mods from `from_instance` into `to_instance`.
    pub async fn plan_copy_mods(&self, from_instance: &str, to_instance: &str) -> EngineResult<CopyModsPlan> {
        crate::mods::plan_copy_mods(self, from_instance, to_instance)
            .await
            .map_err(|e| send_error(e, 500, "copy_mods_plan_failed"))
    }

    /// Copy / auto-migrate selected mods from `from_instance` into `to_instance`.
    pub async fn apply_copy_mods(
        &self,
        from_instance: &str,
        to_instance: &str,
        filenames: &[String],
    ) -> EngineResult<CopyModsResult> {
        crate::mods::apply_copy_mods(self, from_instance, to_instance, filenames)
            .await
            .map_err(|e| send_error(e, 500, "copy_mods_failed"))
    }

    /// POST /api/instances/import-mrpack -> `{ summary, already_exists? }` (files land in the background).
    pub async fn import_mrpack(&self, req: ImportMrpackRequest) -> EngineResult<ImportMrpackReply> {
        if req.path.is_empty() {
            return Err(EngineError::bad_request("BAD_PATH", "path is required and must be a non-empty string"));
        }
        if let Some(mb) = req.memory_mb {
            if mb < 512 {
                return Err(EngineError::bad_request("BAD_MEMORY", "memory_mb must be an integer >= 512"));
            }
        }
        let r = crate::mrpack::import_mrpack(self, &req.path, req.memory_mb, None).await?;
        Ok(ImportMrpackReply { summary: r.summary, already_exists: r.already_exists.then_some(true) })
    }

    /// GET /api/import/sources -> ImportSource[].
    pub async fn import_sources(&self) -> EngineResult<Vec<ImportSource>> {
        crate::import::detect_import_sources(self).await
    }

    /// POST /api/instances/:name/import (409 INVALID_NAME, 404 NOT_FOUND, 400 BAD_REQUEST).
    pub async fn import_profile(&self, name: &str, req: ImportProfileRequest) -> EngineResult<ImportResult> {
        if !is_import_route_name(name) {
            return Err(EngineError::conflict("INVALID_NAME", format!("invalid instance name: {name}")));
        }
        let raw = std::fs::read(self.paths().instance_json(name))
            .ok()
            .and_then(|b| serde_json::from_slice::<Value>(&b).ok())
            .ok_or_else(|| EngineError::not_found("NOT_FOUND", format!("instance \"{name}\" not found")))?;
        let mut obj = raw.as_object().cloned().unwrap_or_default();
        obj.insert("name".into(), Value::String(name.to_string()));
        let instance = crate::instances::meta_from_raw(&obj);
        if req.source_id.is_empty() {
            return Err(EngineError::bad_request("BAD_REQUEST", "source_id is required"));
        }
        let merge = instance.merge_optionslc == Some(true);
        crate::import::import_profile_with_packs(
            self,
            &instance,
            &req.source_id,
            req.overwrite_policy,
            merge,
            req.include_resourcepacks,
        )
        .await
    }

    /// GET /api/servers -> `{ servers }` (150 s cache).
    pub async fn server_statuses(&self) -> EngineResult<ServerStatusesReply> {
        Ok(ServerStatusesReply { servers: crate::servers::get_all_server_statuses(self).await })
    }

    /// GET /api/instances/:name/client -> `{ config, registry, supported }` (crate::client).
    pub async fn get_client_info(&self, name: &str) -> EngineResult<ClientInfo> {
        crate::client::get_client_info(self, name).await
    }

    /// PATCH /api/instances/:name/client -> `{ config, errors }` (crate::client::patch_client_config).
    pub async fn patch_client(&self, name: &str, patch: ClientPatch) -> EngineResult<ClientInfo> {
        crate::client::patch_client_config(self, name, patch).await
    }

    // ---- resource packs & shader packs (packs.rs) -------------------------

    /// GET .../resource-packs -> ResourcePackEntry[] (enabled packs first, by priority).
    pub async fn list_resource_packs(&self, name: &str) -> EngineResult<Vec<ResourcePackEntry>> {
        crate::packs::list_resource_packs(self, name)
            .await
            .map_err(|e| send_error(e, 500, "resource_packs_list_failed"))
    }

    /// GET .../shaders -> ShadersState (Iris state plus the shader packs).
    pub async fn shaders_state(&self, name: &str) -> EngineResult<ShadersState> {
        crate::packs::shaders_state(self, name).await.map_err(|e| send_error(e, 500, "shaders_state_failed"))
    }

    /// `pack.png` of a resource pack (root or nested), at most 2 MiB; None when it has none.
    pub async fn resource_pack_icon(&self, name: &str, filename: &str) -> EngineResult<Option<Vec<u8>>> {
        crate::packs::resource_pack_icon(self, name, filename).await.map_err(|e| send_error(e, 500, "pack_icon_failed"))
    }

    /// PUT .../resource-packs/order: active packs, highest priority first (409 `ALREADY_RUNNING`).
    pub async fn set_resource_packs_order(&self, name: &str, active_top_first: &[String]) -> EngineResult<()> {
        crate::packs::set_resource_packs_order(self, name, active_top_first)
            .await
            .map_err(|e| send_error(e, 500, "pack_order_failed"))
    }

    /// POST .../resource-packs/:filename/unwrap (409 `ALREADY_RUNNING`).
    pub async fn unwrap_nested_resource_pack(&self, name: &str, filename: &str) -> EngineResult<PackUnwrapResult> {
        crate::packs::unwrap_nested_resource_pack(self, name, filename)
            .await
            .map_err(|e| send_error(e, 500, "pack_unwrap_failed"))
    }

    /// POST .../packs/install-modrinth: SHA-1 verified install; `activated: false` + `note: "running"`
    /// when the instance runs.
    pub async fn install_modrinth_pack(
        &self,
        name: &str,
        project_id: &str,
        version_id: Option<String>,
        kind: PackKind,
        auto_activate: bool,
    ) -> EngineResult<PackInstallResult> {
        crate::packs::install_modrinth_pack(self, name, project_id, version_id.as_deref(), kind, auto_activate)
            .await
            .map_err(|e| send_error(e, 500, "pack_install_failed"))
    }

    /// POST .../shaders/active: the shader to use (`Some`) or shaders off (`None`).
    pub async fn set_active_shader(&self, name: &str, filename: Option<String>) -> EngineResult<ShadersState> {
        crate::packs::set_active_shader(self, name, filename.as_deref())
            .await
            .map_err(|e| send_error(e, 500, "shader_select_failed"))
    }

    /// DELETE .../resource-packs/:filename (409 `ALREADY_RUNNING`).
    pub async fn delete_resource_pack(&self, name: &str, filename: &str) -> EngineResult<DeletedReply> {
        let deleted = crate::packs::delete_resource_pack(self, name, filename)
            .await
            .map_err(|e| send_error(e, 500, "pack_delete_failed"))?;
        Ok(DeletedReply { deleted, trash: None })
    }

    /// DELETE .../shaders/:filename (409 `ALREADY_RUNNING`).
    pub async fn delete_shader_pack(&self, name: &str, filename: &str) -> EngineResult<DeletedReply> {
        let deleted = crate::packs::delete_shader_pack(self, name, filename)
            .await
            .map_err(|e| send_error(e, 500, "shader_delete_failed"))?;
        Ok(DeletedReply { deleted, trash: None })
    }

    /// Newer Modrinth builds of the installed resource packs or shaders (one batched request).
    pub async fn check_pack_updates(&self, name: &str, kind: PackKind) -> EngineResult<Vec<PackUpdate>> {
        crate::packs::check_pack_updates(self, name, kind).await.map_err(|e| send_error(e, 502, "pack_updates_failed"))
    }

    /// POST .../resource-packs/copy-from: copy packs from `source` (identical files skipped).
    pub async fn copy_resource_packs_from_instance(
        &self,
        target: &str,
        source: &str,
        filenames: Vec<String>,
        preserve_order: bool,
    ) -> EngineResult<PackCopyResult> {
        crate::packs::copy_resource_packs_from_instance(self, target, source, &filenames, preserve_order)
            .await
            .map_err(|e| send_error(e, 500, "pack_copy_failed"))
    }

    /// `<game dir>/downloads/` size (server resource-pack cache).
    pub async fn server_pack_cache_info(&self, name: &str) -> EngineResult<ServerPackCacheInfo> {
        crate::packs::server_pack_cache_info(self, name).await.map_err(|e| send_error(e, 500, "pack_cache_failed"))
    }

    /// Empties `<game dir>/downloads/` (409 `ALREADY_RUNNING`); returns what was removed.
    pub async fn clear_server_pack_cache(&self, name: &str) -> EngineResult<ServerPackCacheInfo> {
        crate::packs::clear_server_pack_cache(self, name).await.map_err(|e| send_error(e, 500, "pack_cache_failed"))
    }

    /// Classify a local `.zip` (resource pack, shader pack, modpack or unknown).
    pub fn classify_zip_pack(&self, path: &str) -> EngineResult<ZipPackKind> {
        crate::packs::classify_zip_pack(std::path::Path::new(path))
    }

    /// Copy a local `.zip` into the instance's `resourcepacks/` or `shaderpacks/`.
    pub async fn install_local_pack(&self, name: &str, path: &str) -> EngineResult<PackInstallResult> {
        crate::packs::install_local_pack(self, name, std::path::Path::new(path))
            .await
            .map_err(|e| send_error(e, 500, "pack_install_failed"))
    }

    /// Copy a dropped `.jar` into the instance's `mods/` (409 `ALREADY_RUNNING` while running).
    pub fn install_local_mod(&self, name: &str, path: &str) -> EngineResult<String> {
        crate::mods::install_local_mod(self, name, std::path::Path::new(path))
            .map_err(|e| send_error(e, 500, "mod_install_failed"))
    }

    // ---- Staff Event Instances ---------------------------------------------

    /// Check whether the signed-in / linked Discord account holds a Staff role.
    pub async fn staff_status(&self) -> crate::event_packs::StaffStatusReply {
        crate::event_packs::staff_status(self).await
    }

    /// List published Staff Event Instances (cached offline fallback).
    pub async fn list_event_packs(&self) -> EngineResult<Vec<crate::event_packs::EventPackSummary>> {
        crate::event_packs::list_event_packs(self).await
    }

    /// Fetch metadata for one published Staff Event Instance by slug.
    pub async fn get_event_pack(&self, slug: &str) -> EngineResult<crate::event_packs::EventPackSummary> {
        crate::event_packs::get_event_pack(self, slug).await
    }

    /// Export a local instance as `.mrpack` and publish it (Staff only).
    pub async fn publish_event_pack(
        &self,
        req: crate::event_packs::PublishEventPackRequest,
    ) -> EngineResult<crate::event_packs::PublishEventPackReply> {
        crate::event_packs::publish_event_pack(self, req).await
    }

    /// Remove a published Staff Event Instance (Staff only).
    pub async fn delete_event_pack(&self, slug: &str) -> EngineResult<()> {
        crate::event_packs::delete_event_pack(self, slug).await
    }

    /// Download (SHA-256 verified) and install/update a Staff Event Instance.
    pub async fn install_event_pack(
        &self,
        req: crate::event_packs::InstallEventPackRequest,
    ) -> EngineResult<crate::event_packs::InstallEventPackReply> {
        crate::event_packs::install_event_pack(self, req).await
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::test_support::temp_engine;

    fn quiet() -> (tempfile::TempDir, Engine) {
        let (d, e) = temp_engine();
        e.update_content_settings(|s| {
            s.background_on_create = false;
            s.modrinth_api = "http://127.0.0.1:9/v2".into();
            s.modrinth_retry_backoff = Duration::from_millis(1);
        });
        (d, e)
    }

    fn req(name: &str) -> CreateInstanceRequest {
        CreateInstanceRequest { name: name.into(), version: "1.21.11".into(), ..Default::default() }
    }

    #[tokio::test]
    async fn running_flags_and_rename_guard() {
        let (_d, e) = quiet();
        e.create_instance(req("run")).await.unwrap();
        e.active_instances().insert("run");
        assert_eq!(e.list_instances().await.unwrap()[0].running, Some(true));
        let detail = e.get_instance_detail("run").await.unwrap();
        assert_eq!(detail.summary.running, Some(true));
        let p = InstancePatch { name: Some("other".into()), ..Default::default() };
        let err = e.patch_instance("run", p).await.unwrap_err().envelope();
        assert_eq!((err.status, err.code.as_str()), (409, "ALREADY_RUNNING"));
        // a no-op rename (same name) is allowed while running
        let p = InstancePatch { name: Some(" run ".into()), hue: Some(Some(7)), ..Default::default() };
        assert_eq!(e.patch_instance("run", p).await.unwrap().hue, Some(7));
        e.active_instances().remove("run");
        let del = e.delete_instance("run").await.unwrap();
        let v = serde_json::to_value(&del).unwrap();
        assert_eq!(v["deleted"], "run");
        assert!(v["trash"].as_str().unwrap().starts_with("run.deleted."));
    }

    #[tokio::test]
    async fn icons_options_and_route_validation() {
        let (_d, e) = quiet();
        e.create_instance(req("a")).await.unwrap();
        let tiny = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";
        assert_eq!(e.upload_instance_icon("a", tiny).await.unwrap(), IconReply { ok: true, has_icon: true });
        assert_eq!(e.instance_icon("a").await.unwrap()[..4], [0x89, b'P', b'N', b'G']);
        assert_eq!(e.upload_instance_icon("a", "nope").await.unwrap_err().envelope().code, "BAD_IMAGE");
        assert_eq!(e.remove_instance_icon("a").await.unwrap(), IconReply { ok: true, has_icon: false });
        assert_eq!(e.import_instance_options("a", "  ").await.unwrap_err().envelope().code, "BAD_REQUEST");
        assert_eq!(e.instance_options("a").await.unwrap().options.len(), 0);
        let err = e.import_mrpack(ImportMrpackRequest { path: "x".into(), memory_mb: Some(100) }).await.unwrap_err();
        assert_eq!(err.envelope().code, "BAD_MEMORY");
        let err = e.import_mrpack(ImportMrpackRequest::default()).await.unwrap_err();
        assert_eq!(err.envelope().code, "BAD_PATH");
        let r = ImportProfileRequest {
            source_id: "vanilla".into(),
            overwrite_policy: OverwritePolicy::Never,
            include_resourcepacks: false,
        };
        assert_eq!(e.import_profile("a.b", r.clone()).await.unwrap_err().envelope().code, "INVALID_NAME");
        assert_eq!(e.import_profile("zz", r.clone()).await.unwrap_err().status(), 404);
        let empty = ImportProfileRequest { source_id: String::new(), ..r };
        assert_eq!(e.import_profile("a", empty).await.unwrap_err().envelope().code, "BAD_REQUEST");
        let mods_dir = e.mods_dir("a").await.unwrap();
        assert!(std::path::Path::new(&mods_dir.path).is_dir());
        let err = e.mods_dir("missing").await.unwrap_err().envelope();
        assert_eq!((err.status, err.code.as_str()), (404, "NOT_FOUND"));
    }

    #[tokio::test]
    async fn mods_routes_use_verbatim_codes() {
        let (_d, e) = quiet();
        let err = e.list_mods("missing").await.unwrap_err().envelope();
        assert_eq!((err.status, err.code.as_str()), (404, "instance_not_found"));
        let err = e.set_mod_enabled("missing", "x.jar", true).await.unwrap_err().envelope();
        assert_eq!(err.code, "instance_not_found");
        let err = e.install_mod_preset("missing", ModPreset::Performance).await.unwrap_err().envelope();
        assert_eq!((err.status, err.code.as_str()), (404, "instance_not_found"));
        let err = e.mod_preset_info("bad/name").await.unwrap_err().envelope();
        assert_eq!((err.status, err.code.as_str()), (409, "invalid_instance_name"));
        let err = e.install_modrinth_mod("x", InstallModrinthRequest::default()).await.unwrap_err().envelope();
        assert_eq!((err.status, err.code.as_str()), (400, "modrinth_project_id_required"));
        let err = e.search_modrinth(ModrinthSearchQuery::default()).await.unwrap_err().envelope();
        assert_eq!((err.status, err.code.as_str()), (502, "MODRINTH_SEARCH_FAILED"));

        e.create_instance(CreateInstanceRequest { loader: Some(Loader::Vanilla), ..req("v") }).await.unwrap();
        let info = e.mod_preset_info("v").await.unwrap();
        assert!(!info.supported);
        assert!(info.note.unwrap().contains("vanilla"));
        assert!(!info.branding.supported);
        let v = serde_json::to_value(e.mod_preset_info("v").await.unwrap()).unwrap();
        assert_eq!(v["loader"], "vanilla");
        assert_eq!(e.install_mod_preset("v", ModPreset::Branding).await.unwrap(), QueuedReply { queued: true });
    }

    #[test]
    fn send_error_mapping() {
        let e = send_error(EngineError::other("boom"), 500, "mods_list_failed").envelope();
        assert_eq!((e.status, e.code.as_str(), e.message.as_str()), (500, "mods_list_failed", "boom"));
        let e = send_error(EngineError::api(404, "instance_not_found", "x"), 500, "f").envelope();
        assert_eq!((e.status, e.code.as_str()), (404, "instance_not_found"));
        assert!(is_import_route_name("a b_c-1") && !is_import_route_name("a.b") && !is_import_route_name(""));
    }
}
