//! Staff Event Instances — publish `.mrpack` packs to `espectral-id`,
//! browse the published event catalog, verify SHA-256 on download, and
//! install/update instances in 1 click (including via `espectral://install-pack/<slug>`).

use std::path::{Path, PathBuf};
use std::time::Duration;

use serde::{Deserialize, Serialize};
use serde_json::Value;
use sha2::{Digest, Sha256};

use crate::engine::Engine;
use crate::error::{EngineError, EngineResult};
use crate::events::{EngineEvent, ImportDoneEvent};
use crate::mrpack_export::ExportMrpackOptions;
use crate::types::{CreateInstanceRequest, InstanceSummary, Loader};

const REQUEST_TIMEOUT: Duration = Duration::from_secs(15);
const TRANSFER_TIMEOUT: Duration = Duration::from_secs(120);
const MAX_DOWNLOAD_BYTES: u64 = 120 * 1024 * 1024;

/// A published Staff Event Instance as returned by `espectral-id` `/v1/packs`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct EventPackSummary {
    pub slug: String,
    pub name: String,
    #[serde(default)]
    pub description: String,
    pub mc_version: String,
    pub loader: String,
    #[serde(default)]
    pub loader_version: String,
    #[serde(default)]
    pub mod_count: u32,
    #[serde(default)]
    pub mod_names: Vec<String>,
    #[serde(default = "default_one")]
    pub pack_version: u32,
    pub sha256: String,
    #[serde(default)]
    pub size_bytes: u64,
    #[serde(default)]
    pub author_discord_id: String,
    #[serde(default)]
    pub author_name: String,
    #[serde(default)]
    pub featured: bool,
    #[serde(default)]
    pub created_at: i64,
    #[serde(default)]
    pub updated_at: i64,
    pub share_url: String,
    pub deep_link: String,
    pub download_url: String,
}

fn default_one() -> u32 {
    1
}

/// Result of checking whether the current user has a Staff Discord role.
#[derive(Debug, Clone, PartialEq, Eq, Default, Serialize, Deserialize)]
pub struct StaffStatusReply {
    pub is_staff: bool,
    pub discord_id: Option<String>,
    pub discord_name: Option<String>,
    /// True when the launcher has no live espectral-id Discord bearer token
    /// (e.g. an older Discord login before v1.11.0).
    pub needs_relogin: bool,
}

/// Request to publish (or update) an instance as a Staff Event Instance.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PublishEventPackRequest {
    pub instance_name: String,
    pub slug: String,
    pub name: String,
    #[serde(default)]
    pub description: String,
    #[serde(default = "default_true")]
    pub config: bool,
    #[serde(default = "default_true")]
    pub resource_packs: bool,
    #[serde(default = "default_true")]
    pub shaders: bool,
    #[serde(default)]
    pub options: bool,
    #[serde(default)]
    pub servers: bool,
    #[serde(default)]
    pub featured: bool,
}

fn default_true() -> bool {
    true
}

/// Response from publishing a Staff Event Instance.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct PublishEventPackReply {
    pub pack: EventPackSummary,
    pub share_url: String,
    pub deep_link: String,
    pub created: bool,
}

/// Request to install or update a published Staff Event Instance by slug.
#[derive(Debug, Clone, PartialEq, Eq, Default, Serialize, Deserialize)]
pub struct InstallEventPackRequest {
    pub slug: String,
    pub instance_name: Option<String>,
    pub memory_mb: Option<u32>,
    #[serde(default)]
    pub update_existing: bool,
}

/// Outcome of installing or updating a Staff Event Instance.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct InstallEventPackReply {
    pub summary: InstanceSummary,
    pub pack: EventPackSummary,
    pub updated: bool,
    pub already_up_to_date: bool,
}

/// Validate a pack slug (`^[a-z0-9][a-z0-9-]{1,47}$`).
pub fn validate_slug(raw: &str) -> EngineResult<String> {
    let s = raw.trim().to_ascii_lowercase();
    let b = s.as_bytes();
    let ok = (2..=48).contains(&b.len())
        && (b[0].is_ascii_lowercase() || b[0].is_ascii_digit())
        && b.iter().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || *c == b'-');
    if !ok {
        return Err(EngineError::bad_request(
            "INVALID_SLUG",
            "El identificador (slug) debe tener 2–48 caracteres en minúsculas, números o guiones",
        ));
    }
    Ok(s)
}

/// Convert an arbitrary instance or event name into a valid URL slug.
pub fn slugify(input: &str) -> String {
    let mut out = String::new();
    let mut last_dash = true;
    for ch in input.chars() {
        let mapped = match ch {
            'á' | 'à' | 'ä' | 'â' | 'Á' | 'À' | 'Ä' | 'Â' => Some('a'),
            'é' | 'è' | 'ë' | 'ê' | 'É' | 'È' | 'Ë' | 'Ê' => Some('e'),
            'í' | 'ì' | 'ï' | 'î' | 'Í' | 'Ì' | 'Ï' | 'Î' => Some('i'),
            'ó' | 'ò' | 'ö' | 'ô' | 'Ó' | 'Ò' | 'Ö' | 'Ô' => Some('o'),
            'ú' | 'ù' | 'ü' | 'û' | 'Ú' | 'Ù' | 'Ü' | 'Û' => Some('u'),
            'ñ' | 'Ñ' => Some('n'),
            c if c.is_ascii_alphanumeric() => Some(c.to_ascii_lowercase()),
            _ => None,
        };
        if let Some(c) = mapped {
            out.push(c);
            last_dash = false;
        } else if !last_dash && !out.is_empty() {
            out.push('-');
            last_dash = true;
        }
        if out.len() >= 48 {
            break;
        }
    }
    while out.ends_with('-') {
        out.pop();
    }
    if out.len() < 2 {
        "evento".into()
    } else {
        out
    }
}

fn parse_service_error(status: u16, body: &str, fallback: &str) -> EngineError {
    if let Ok(v) = serde_json::from_str::<Value>(body) {
        if let Some(err) = v.get("error").and_then(Value::as_object) {
            let code = err.get("code").and_then(Value::as_str).unwrap_or("EVENT_PACK_ERROR");
            let msg = err.get("message").and_then(Value::as_str).unwrap_or(fallback);
            return EngineError::api(status, code.to_ascii_uppercase(), msg);
        }
    }
    EngineError::api(status, "EVENT_PACK_ERROR", format!("{fallback} (HTTP {status})"))
}

fn catalog_cache_path(engine: &Engine) -> PathBuf {
    engine.paths().event_packs_cache_dir().join("catalog.json")
}

fn read_cached_catalog(engine: &Engine) -> Option<Vec<EventPackSummary>> {
    let raw = std::fs::read_to_string(catalog_cache_path(engine)).ok()?;
    serde_json::from_str(&raw).ok()
}

fn write_cached_catalog(engine: &Engine, packs: &[EventPackSummary]) {
    let path = catalog_cache_path(engine);
    if let Some(parent) = path.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    let _ = crate::paths::write_json_atomic(&path, &packs);
}

/// Check live Staff role status on `espectral-id` (`GET /v1/discord/session`).
pub async fn staff_status(engine: &Engine) -> StaffStatusReply {
    let Some(token) = crate::identity::best_discord_service_token(engine) else {
        return StaffStatusReply { is_staff: false, discord_id: None, discord_name: None, needs_relogin: true };
    };
    let url = format!("{}/v1/discord/session", crate::identity::identity_url(engine));
    let resp = match engine
        .http()
        .client()
        .get(&url)
        .timeout(REQUEST_TIMEOUT)
        .header("Authorization", format!("Bearer {token}"))
        .send()
        .await
    {
        Ok(r) => r,
        Err(e) => {
            tracing::debug!("[event_packs] staff_status request failed: {e}");
            // Soft offline fallback to cached session flags when unreachable.
            if let Some(sess) = crate::discord_auth::service_session_info(engine) {
                return StaffStatusReply {
                    is_staff: sess.flags.iter().any(|f| f == "staff"),
                    discord_id: Some(sess.discord_id),
                    discord_name: Some(sess.username),
                    needs_relogin: false,
                };
            }
            return StaffStatusReply::default();
        }
    };
    let status = resp.status().as_u16();
    if status == 401 {
        return StaffStatusReply { is_staff: false, discord_id: None, discord_name: None, needs_relogin: true };
    }
    if !(200..300).contains(&status) {
        return StaffStatusReply::default();
    }
    let Ok(v) = resp.json::<Value>().await else {
        return StaffStatusReply::default();
    };
    StaffStatusReply {
        is_staff: v.get("is_staff").and_then(Value::as_bool).unwrap_or(false),
        discord_id: v.get("discord_id").and_then(Value::as_str).map(str::to_string),
        discord_name: v.get("username").and_then(Value::as_str).map(str::to_string),
        needs_relogin: false,
    }
}

/// List published Staff Event Instances (`GET /v1/packs`), falling back to the
/// on-disk catalog cache when offline.
pub async fn list_event_packs(engine: &Engine) -> EngineResult<Vec<EventPackSummary>> {
    let url = format!("{}/v1/packs", crate::identity::identity_url(engine));
    let resp = engine.http().client().get(&url).timeout(REQUEST_TIMEOUT).send().await;
    match resp {
        Ok(r) if r.status().is_success() => {
            let v: Value = r.json().await.map_err(|e| EngineError::api(502, "BAD_CATALOG", e.to_string()))?;
            let list: Vec<EventPackSummary> =
                serde_json::from_value(v.get("packs").cloned().unwrap_or_else(|| Value::Array(vec![])))
                    .map_err(|e| EngineError::api(502, "BAD_CATALOG", e.to_string()))?;
            write_cached_catalog(engine, &list);
            Ok(list)
        }
        Ok(r) => {
            let status = r.status().as_u16();
            let body = r.text().await.unwrap_or_default();
            if let Some(cached) = read_cached_catalog(engine) {
                return Ok(cached);
            }
            Err(parse_service_error(status, &body, "No se pudo cargar el catálogo de eventos"))
        }
        Err(e) => {
            if let Some(cached) = read_cached_catalog(engine) {
                return Ok(cached);
            }
            Err(EngineError::api(503, "EVENT_CATALOG_UNREACHABLE", format!("No se pudo conectar con el servidor: {e}")))
        }
    }
}

/// Fetch one Staff Event Instance by slug (`GET /v1/packs/{slug}`).
pub async fn get_event_pack(engine: &Engine, slug: &str) -> EngineResult<EventPackSummary> {
    let clean = validate_slug(slug)?;
    let url = format!("{}/v1/packs/{clean}", crate::identity::identity_url(engine));
    let resp = engine
        .http()
        .client()
        .get(&url)
        .timeout(REQUEST_TIMEOUT)
        .send()
        .await
        .map_err(|e| EngineError::api(503, "EVENT_PACK_UNREACHABLE", format!("No se pudo conectar: {e}")))?;
    let status = resp.status().as_u16();
    let body = resp.text().await.unwrap_or_default();
    if !(200..300).contains(&status) {
        return Err(parse_service_error(status, &body, "No se encontró la instancia de evento"));
    }
    serde_json::from_str(&body).map_err(|e| EngineError::api(502, "BAD_EVENT_PACK", e.to_string()))
}

/// Export an instance to a temporary `.mrpack` and upload it to `espectral-id`
/// (`PUT /v1/packs/{slug}`). Requires a Staff Discord role.
pub async fn publish_event_pack(engine: &Engine, req: PublishEventPackRequest) -> EngineResult<PublishEventPackReply> {
    let clean_slug = validate_slug(&req.slug)?;
    let clean_name = req.name.trim();
    if clean_name.is_empty() {
        return Err(EngineError::bad_request("NAME_REQUIRED", "El nombre del evento es obligatorio"));
    }
    let Some(token) = crate::identity::best_discord_service_token(engine) else {
        return Err(EngineError::api(
            401,
            "DISCORD_RELOGIN_REQUIRED",
            "Vuelve a iniciar sesión con Discord (o vincula Discord en Cuenta) para publicar instancias de evento",
        ));
    };

    let tmp_dir = engine.paths().event_packs_cache_dir();
    std::fs::create_dir_all(&tmp_dir)?;
    let tmp_file = tmp_dir.join(format!(".publish-{clean_slug}-{}.mrpack", crate::platform::now_ms()));

    let opts = ExportMrpackOptions {
        config: req.config,
        resource_packs: req.resource_packs,
        shaders: req.shaders,
        options: req.options,
        servers: req.servers,
        version_id: Some("1.0.0".into()),
    };
    let export_res = crate::mrpack_export::export_mrpack(engine, &req.instance_name, &tmp_file, &opts).await;
    if let Err(e) = export_res {
        let _ = std::fs::remove_file(&tmp_file);
        return Err(e);
    }

    let bytes = match std::fs::read(&tmp_file) {
        Ok(b) => {
            let _ = std::fs::remove_file(&tmp_file);
            b
        }
        Err(e) => {
            let _ = std::fs::remove_file(&tmp_file);
            return Err(e.into());
        }
    };

    let mut url = url::Url::parse(&format!("{}/v1/packs/{clean_slug}", crate::identity::identity_url(engine)))
        .map_err(|e| EngineError::other(e.to_string()))?;
    url.query_pairs_mut()
        .append_pair("name", clean_name)
        .append_pair("description", req.description.trim())
        .append_pair("featured", if req.featured { "true" } else { "false" });

    let resp = engine
        .http()
        .client()
        .put(url)
        .timeout(TRANSFER_TIMEOUT)
        .header("Authorization", format!("Bearer {token}"))
        .header("Content-Type", "application/x-modrinth-modpack+zip")
        .body(bytes)
        .send()
        .await
        .map_err(|e| EngineError::api(503, "PUBLISH_FAILED", format!("Error de red al publicar: {e}")))?;

    let status = resp.status().as_u16();
    let body = resp.text().await.unwrap_or_default();
    if !(200..300).contains(&status) {
        return Err(parse_service_error(status, &body, "No se pudo publicar la instancia de evento"));
    }
    let reply: PublishEventPackReply =
        serde_json::from_str(&body).map_err(|e| EngineError::api(502, "BAD_PUBLISH_REPLY", e.to_string()))?;
    Ok(reply)
}

/// Remove a published Staff Event Instance (`DELETE /v1/packs/{slug}`).
pub async fn delete_event_pack(engine: &Engine, slug: &str) -> EngineResult<()> {
    let clean = validate_slug(slug)?;
    let Some(token) = crate::identity::best_discord_service_token(engine) else {
        return Err(EngineError::api(
            401,
            "DISCORD_RELOGIN_REQUIRED",
            "Vuelve a iniciar sesión con Discord para gestionar instancias de evento",
        ));
    };
    let url = format!("{}/v1/packs/{clean}", crate::identity::identity_url(engine));
    let resp = engine
        .http()
        .client()
        .delete(&url)
        .timeout(REQUEST_TIMEOUT)
        .header("Authorization", format!("Bearer {token}"))
        .send()
        .await
        .map_err(|e| EngineError::api(503, "DELETE_FAILED", format!("Error de red: {e}")))?;
    let status = resp.status().as_u16();
    let body = resp.text().await.unwrap_or_default();
    if !(200..300).contains(&status) {
        return Err(parse_service_error(status, &body, "No se pudo eliminar la instancia de evento"));
    }
    Ok(())
}

fn sha256_file_hex(path: &Path) -> std::io::Result<String> {
    let mut f = std::fs::File::open(path)?;
    let mut hasher = Sha256::new();
    std::io::copy(&mut f, &mut hasher)?;
    Ok(hex::encode(hasher.finalize()))
}

/// Download the official `.mrpack` for `pack` from `identity_url` and verify
/// its SHA-256 against `pack.sha256` before returning the cached file path.
async fn download_verified_pack(engine: &Engine, pack: &EventPackSummary) -> EngineResult<PathBuf> {
    let cache_dir = engine.paths().event_packs_cache_dir();
    std::fs::create_dir_all(&cache_dir)?;
    let dest = cache_dir.join(format!("{}-v{}.mrpack", pack.slug, pack.pack_version));
    let expected = pack.sha256.trim().to_ascii_lowercase();

    if dest.is_file() {
        if let Ok(actual) = sha256_file_hex(&dest) {
            if actual == expected {
                return Ok(dest);
            }
        }
        let _ = std::fs::remove_file(&dest);
    }

    // Always download from the configured official identity_url, never an arbitrary URL.
    let url = format!("{}/v1/packs/{}/download", crate::identity::identity_url(engine), pack.slug);
    let mut resp = engine
        .http()
        .client()
        .get(&url)
        .timeout(TRANSFER_TIMEOUT)
        .send()
        .await
        .map_err(|e| EngineError::api(503, "PACK_DOWNLOAD_FAILED", format!("No se pudo descargar el pack: {e}")))?;

    let status = resp.status().as_u16();
    if !(200..300).contains(&status) {
        let body = resp.text().await.unwrap_or_default();
        return Err(parse_service_error(status, &body, "Error al descargar el archivo del evento"));
    }

    let part = dest.with_extension("mrpack.part");
    let mut out = std::fs::File::create(&part)?;
    let mut hasher = Sha256::new();
    let mut total: u64 = 0;

    let write_res: EngineResult<()> = async {
        use std::io::Write;
        while let Some(chunk) = resp
            .chunk()
            .await
            .map_err(|e| EngineError::api(502, "PACK_DOWNLOAD_FAILED", format!("Descarga interrumpida: {e}")))?
        {
            total += chunk.len() as u64;
            if total > MAX_DOWNLOAD_BYTES {
                return Err(EngineError::api(413, "PACK_TOO_LARGE", "El paquete supera el tamaño máximo permitido"));
            }
            hasher.update(&chunk);
            out.write_all(&chunk)?;
        }
        out.sync_all()?;
        Ok(())
    }
    .await;

    drop(out);
    if let Err(e) = write_res {
        let _ = std::fs::remove_file(&part);
        return Err(e);
    }

    let actual = hex::encode(hasher.finalize());
    if !expected.is_empty() && actual != expected {
        let _ = std::fs::remove_file(&part);
        return Err(EngineError::api(
            502,
            "PACK_SHA256_MISMATCH",
            "La verificación SHA-256 del paquete de evento falló — descarga descartada",
        ));
    }

    std::fs::rename(&part, &dest)?;
    Ok(dest)
}

fn parse_mc_and_loader(index: &crate::mrpack::MrpackIndex) -> EngineResult<(String, Loader, Option<String>)> {
    let deps = &index.dependencies;
    let dep = |k: &str| {
        deps.get(k).filter(|v| match v {
            Value::Null | Value::Bool(false) => false,
            Value::String(s) => !s.is_empty(),
            Value::Number(n) => n.as_f64() != Some(0.0),
            _ => true,
        })
    };
    let mc = deps.get("minecraft").and_then(Value::as_str).filter(|s| !s.is_empty()).map(str::to_string).ok_or_else(
        || EngineError::bad_request("MC_VERSION_REQUIRED", "el modpack no declara una versión de Minecraft compatible"),
    )?;
    let as_string = |v: &Value| v.as_str().map(str::to_string).unwrap_or_else(|| v.to_string());
    let (loader, loader_version) = if let Some(v) = dep("neoforge") {
        (Loader::Neoforge, Some(as_string(v)))
    } else if let Some(v) = dep("forge") {
        (Loader::Forge, Some(as_string(v)))
    } else if let Some(v) = dep("fabric-loader").or_else(|| dep("fabric")) {
        (Loader::Fabric, Some(as_string(v)))
    } else if dep("quilt-loader").or_else(|| dep("quilt")).is_some() {
        return Err(EngineError::bad_request("QUILT_UNSUPPORTED", "Quilt no está soportado"));
    } else {
        (Loader::Vanilla, None)
    };
    if loader == Loader::Forge && !crate::forge::forge_supported(&mc) {
        return Err(EngineError::conflict(
            "FORGE_UNAVAILABLE",
            format!("Forge is not available for Minecraft {mc} (supported: {})", crate::forge::SUPPORTED_MC_SUMMARY),
        ));
    }
    Ok((mc, loader, loader_version))
}

fn clear_non_brand_mods(mods_dir: &Path) {
    let Ok(rd) = std::fs::read_dir(mods_dir) else {
        return;
    };
    for entry in rd.flatten() {
        let name = entry.file_name().to_string_lossy().into_owned();
        let lower = name.to_ascii_lowercase();
        if (lower.ends_with(".jar") || lower.ends_with(".jar.disabled")) && !crate::mods::is_brand_jar(&name) {
            let _ = std::fs::remove_file(entry.path());
        }
    }
}

/// Download, SHA-256 verify, and install (or update in place) a published Staff
/// Event Instance by slug. Pack files + overrides finish in the background and
/// report via the standard `ImportProgress` / `ImportDone` events.
pub async fn install_event_pack(engine: &Engine, req: InstallEventPackRequest) -> EngineResult<InstallEventPackReply> {
    let pack = get_event_pack(engine, &req.slug).await?;
    let zip_path = download_verified_pack(engine, &pack).await?;
    let index = crate::mrpack::parse_mrpack_index(&zip_path)?;
    let (mc, loader, loader_version) = parse_mc_and_loader(&index)?;

    let info = crate::resolver::resolve_version(engine, &mc).await?;
    if !info.supported {
        return Err(EngineError::conflict(
            "JDK_UNSUPPORTED",
            format!("Minecraft {mc} no es compatible con este launcher (requiere JDK {})", info.java_major),
        ));
    }

    let instances = crate::instances::list_instances(engine).await?;
    let existing = instances
        .iter()
        .find(|i| i.event_pack_slug.as_deref().is_some_and(|s| s.eq_ignore_ascii_case(&pack.slug)))
        .cloned();

    if let Some(ex) = existing {
        let installed_v = ex.event_pack_version.unwrap_or(0);
        if installed_v >= pack.pack_version && !req.update_existing {
            engine.emit(EngineEvent::ImportDone(ImportDoneEvent {
                instance: ex.name.clone(),
                ok: true,
                error: None,
                already_exists: Some(true),
            }));
            return Ok(InstallEventPackReply { summary: ex, pack, updated: false, already_up_to_date: true });
        }

        if engine.active_instances().contains(&ex.name) {
            return Err(EngineError::conflict(
                "ALREADY_RUNNING",
                format!("Cierra '{}' antes de actualizar esta instancia de evento", ex.name),
            ));
        }

        let inst_meta = crate::instances::get_instance(engine, &ex.name).await?;
        let mods_dir = crate::instances::effective_mods_dir(engine, &inst_meta);
        clear_non_brand_mods(&mods_dir);
        crate::instances::update_event_pack_meta(
            engine,
            &ex.name,
            &pack.slug,
            pack.pack_version,
            &pack.name,
            Some((&mc, loader, loader_version.as_deref())),
        )?;
        let summary = crate::instances::get_summary(engine, &ex.name).await?;
        spawn_pack_install(engine, ex.name.clone(), index.files, zip_path);
        return Ok(InstallEventPackReply { summary, pack, updated: true, already_up_to_date: false });
    }

    let names: Vec<String> = instances.iter().map(|i| i.name.clone()).collect();
    let desired = req.instance_name.as_deref().filter(|s| !s.trim().is_empty()).unwrap_or(&pack.name);
    let clean_base = crate::mrpack::sanitize_pack_name(Some(desired));
    let name = crate::mrpack::unique_instance_name(&clean_base, &names);

    let _created = crate::instances::create_instance(
        engine,
        CreateInstanceRequest {
            name: name.clone(),
            version: mc,
            loader: Some(loader),
            loader_version,
            modpack: Some(pack.name.clone()),
            modpack_version: Some(format!("v{}", pack.pack_version)),
            memory_mb: req.memory_mb,
            ..Default::default()
        },
    )
    .await?;

    crate::instances::update_event_pack_meta(engine, &name, &pack.slug, pack.pack_version, &pack.name, None)?;
    let summary = crate::instances::get_summary(engine, &name).await?;
    spawn_pack_install(engine, name, index.files, zip_path);

    Ok(InstallEventPackReply { summary, pack, updated: false, already_up_to_date: false })
}

fn spawn_pack_install(engine: &Engine, instance_name: String, files: Vec<Value>, zip_path: PathBuf) {
    let bg = engine.clone();
    engine.spawn_background("event-pack", async move {
        let r = async {
            crate::mrpack::install_mrpack_files(&bg, &instance_name, &files, None).await?;
            crate::mrpack::extract_overrides(&bg, &zip_path, &instance_name)
        }
        .await;
        let done = match r {
            Ok(()) => ImportDoneEvent { instance: instance_name.clone(), ok: true, error: None, already_exists: None },
            Err(e) => {
                tracing::warn!("[event_packs] background install failed for '{instance_name}': {e}");
                ImportDoneEvent {
                    instance: instance_name.clone(),
                    ok: false,
                    error: Some(e.to_string()),
                    already_exists: None,
                }
            }
        };
        bg.emit(EngineEvent::ImportDone(done));
        Ok(())
    });
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::identity_discord::DiscordUser;
    use crate::test_support::{temp_engine, MockResponse, MockServer};
    use serde_json::{json, Map};
    use std::io::Write;
    use std::sync::{Arc, Mutex};

    fn make_test_mrpack(mc: &str, override_content: &[u8]) -> Vec<u8> {
        let mut cursor = std::io::Cursor::new(Vec::new());
        {
            let mut zip = zip::ZipWriter::new(&mut cursor);
            let opts = zip::write::SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);
            let index = json!({
                "formatVersion": 1,
                "game": "minecraft",
                "versionId": "1.0.0",
                "name": "UHC Twilight",
                "dependencies": { "minecraft": mc },
                "files": [],
            });
            zip.start_file("modrinth.index.json", opts).unwrap();
            zip.write_all(index.to_string().as_bytes()).unwrap();
            zip.start_file("overrides/mods/twilight-test.jar", opts).unwrap();
            zip.write_all(override_content).unwrap();
            zip.finish().unwrap();
        }
        cursor.into_inner()
    }

    fn seed_staff_session(engine: &Engine, token: &str) {
        let user = DiscordUser { id: "12345".into(), name: "henMV".into(), avatar: None, extra: Map::new() };
        crate::discord_auth::save_service_session(
            engine,
            &user,
            token,
            crate::platform::now_ms() / 1000 + 86_400,
            vec!["staff".into()],
        );
    }

    #[test]
    fn slugify_and_validate() {
        assert_eq!(slugify("UHC Twilight Forest (1.12.2)!"), "uhc-twilight-forest-1-12-2");
        assert_eq!(slugify("Evento Ñandú Ágil"), "evento-nandu-agil");
        assert!(validate_slug("uhc-twilight").is_ok());
        assert!(validate_slug("a").is_err());
        assert!(validate_slug("../bad").is_err());
    }

    #[tokio::test]
    async fn staff_status_publish_list_delete_and_sha_check() {
        let (_d, e) = temp_engine();
        e.update_content_settings(|s| s.background_on_create = false);

        let uploaded = Arc::new(Mutex::new(Vec::<u8>::new()));
        let up_c = uploaded.clone();
        let pack_bytes = make_test_mrpack("1.21.1", b"jar-v1");
        let pack_sha = hex::encode(Sha256::digest(&pack_bytes));
        let pack_bytes_c = pack_bytes.clone();
        let pack_sha_c = pack_sha.clone();

        let srv = MockServer::start(move |req| match (req.method.as_str(), req.path.split('?').next().unwrap_or("")) {
            ("GET", "/v1/discord/session") => {
                if req.header("authorization").as_deref() == Some("Bearer staff-tok") {
                    MockResponse::json(&json!({
                        "discord_id": "12345", "username": "henMV", "flags": ["staff"], "is_staff": true
                    }))
                } else {
                    MockResponse::json(&json!({ "error": { "code": "unauthorized", "message": "bad" } }))
                        .with_status(401)
                }
            }
            ("PUT", "/v1/packs/uhc-twilight") => {
                *up_c.lock().unwrap() = req.body.clone();
                let sha = hex::encode(Sha256::digest(&req.body));
                MockResponse::json(&json!({
                    "created": true,
                    "share_url": "https://espectral.uhce.top/pack/uhc-twilight",
                    "deep_link": "espectral://install-pack/uhc-twilight",
                    "pack": {
                        "slug": "uhc-twilight",
                        "name": "UHC Twilight",
                        "description": "Evento UHC",
                        "mc_version": "1.21.1",
                        "loader": "vanilla",
                        "loader_version": "",
                        "mod_count": 0,
                        "mod_names": [],
                        "pack_version": 1,
                        "sha256": sha,
                        "size_bytes": req.body.len(),
                        "author_discord_id": "12345",
                        "author_name": "henMV",
                        "featured": false,
                        "created_at": 100,
                        "updated_at": 100,
                        "share_url": "https://espectral.uhce.top/pack/uhc-twilight",
                        "deep_link": "espectral://install-pack/uhc-twilight",
                        "download_url": "https://id.uhce.top/v1/packs/uhc-twilight/download"
                    }
                }))
                .with_status(201)
            }
            ("GET", "/v1/packs") => MockResponse::json(&json!({
                "packs": [{
                    "slug": "uhc-twilight",
                    "name": "UHC Twilight",
                    "description": "Evento UHC",
                    "mc_version": "1.21.1",
                    "loader": "vanilla",
                    "loader_version": "",
                    "mod_count": 1,
                    "mod_names": ["twilight-test"],
                    "pack_version": 1,
                    "sha256": pack_sha_c,
                    "size_bytes": pack_bytes_c.len(),
                    "author_discord_id": "12345",
                    "author_name": "henMV",
                    "featured": false,
                    "created_at": 100,
                    "updated_at": 100,
                    "share_url": "https://espectral.uhce.top/pack/uhc-twilight",
                    "deep_link": "espectral://install-pack/uhc-twilight",
                    "download_url": "https://id.uhce.top/v1/packs/uhc-twilight/download"
                }]
            })),
            ("GET", "/v1/packs/bad-sha") => MockResponse::json(&json!({
                "slug": "bad-sha",
                "name": "Corrupt Pack",
                "description": "",
                "mc_version": "1.21.1",
                "loader": "vanilla",
                "loader_version": "",
                "mod_count": 0,
                "mod_names": [],
                "pack_version": 1,
                "sha256": "0000000000000000000000000000000000000000000000000000000000000000",
                "size_bytes": pack_bytes_c.len(),
                "author_discord_id": "12345",
                "author_name": "henMV",
                "featured": false,
                "created_at": 100,
                "updated_at": 100,
                "share_url": "https://espectral.uhce.top/pack/bad-sha",
                "deep_link": "espectral://install-pack/bad-sha",
                "download_url": "https://id.uhce.top/v1/packs/bad-sha/download"
            })),
            ("GET", "/v1/packs/bad-sha/download") => MockResponse::bytes(pack_bytes_c.clone()),
            ("DELETE", "/v1/packs/uhc-twilight") => MockResponse::json(&json!({ "ok": true, "slug": "uhc-twilight" })),
            _ => MockResponse::status(404),
        })
        .await;

        e.identity_discord_state().set_overrides(|o| o.identity_url = Some(srv.url("")));

        // Without session -> needs_relogin
        let st0 = staff_status(&e).await;
        assert!(!st0.is_staff);
        assert!(st0.needs_relogin);

        // With staff session -> is_staff = true
        seed_staff_session(&e, "staff-tok");
        let st1 = staff_status(&e).await;
        assert!(st1.is_staff);
        assert!(!st1.needs_relogin);

        // Create a local instance & publish it
        e.create_instance(CreateInstanceRequest {
            name: "TestEvent".into(),
            version: "1.21.1".into(),
            ..Default::default()
        })
        .await
        .unwrap();
        let pub_res = publish_event_pack(
            &e,
            PublishEventPackRequest {
                instance_name: "TestEvent".into(),
                slug: "uhc-twilight".into(),
                name: "UHC Twilight".into(),
                description: "Evento UHC".into(),
                config: true,
                resource_packs: false,
                shaders: false,
                options: false,
                servers: false,
                featured: false,
            },
        )
        .await
        .unwrap();
        assert_eq!(pub_res.share_url, "https://espectral.uhce.top/pack/uhc-twilight");
        assert!(!uploaded.lock().unwrap().is_empty());

        // List catalog
        let listed = list_event_packs(&e).await.unwrap();
        assert_eq!(listed.len(), 1);
        assert_eq!(listed[0].slug, "uhc-twilight");

        // SHA-256 mismatch is rejected before import
        let err = install_event_pack(&e, InstallEventPackRequest { slug: "bad-sha".into(), ..Default::default() })
            .await
            .unwrap_err();
        assert!(err.has_code("PACK_SHA256_MISMATCH"), "unexpected err: {err}");

        // Delete
        delete_event_pack(&e, "uhc-twilight").await.unwrap();
    }
}
