//! Port of `src/engine/mrpack.mjs` — Modrinth modpack (.mrpack or unpacked
//! dir) import: index parse, instance creation, background pack-file
//! download (host allowlist / SSRF guard), overrides extraction.
//!
//! **Owner: content.** Status: PORTED.
//!
//! import_mrpack() returns once the instance exists (validated pack, unique
//! name, loader seeded by createInstance); pack files + overrides land in the
//! background and report over `import-progress` / `import-done` — never as an
//! error to the caller. File downloads report `mod-progress` kind 'mrpack'
//! through `HttpClient::download_all`.

use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

use serde_json::Value;

use crate::download::{DownloadAllOptions, DownloadItem, ItemOutcome};
use crate::engine::Engine;
use crate::error::{EngineError, EngineResult};
use crate::events::{EngineEvent, ImportDoneEvent, ImportProgressEvent, ProgressChannel, ProgressEvent};
use crate::types::{CreateInstanceRequest, InstanceSummary, Loader};

const OVERRIDES_PREFIX: &str = "overrides/";
const CLIENT_OVERRIDES_PREFIX: &str = "client-overrides/";

/// Hosts a pack index may download from (SSRF guard; every redirect hop is checked).
pub const PACK_FILE_HOSTS: [&str; 4] =
    ["cdn.modrinth.com", "github.com", "raw.githubusercontent.com", "objects.githubusercontent.com"];
const MAX_PACK_FILE_REDIRECTS: usize = 5;

fn bad_path(msg: impl Into<String>) -> EngineError {
    EngineError::bad_request("BAD_PATH", msg)
}

// ---------------------------------------------------------------------------
// Index parsing
// ---------------------------------------------------------------------------

/// The parsed modrinth.index.json.
#[derive(Debug, Clone, PartialEq)]
pub struct MrpackIndex {
    pub name: Option<Value>,
    pub version_id: Option<Value>,
    pub summary: Option<Value>,
    pub dependencies: serde_json::Map<String, Value>,
    pub files: Vec<Value>,
    pub format_version: Option<Value>,
}

impl MrpackIndex {
    fn from_object(o: &serde_json::Map<String, Value>) -> MrpackIndex {
        MrpackIndex {
            name: o.get("name").cloned(),
            version_id: o.get("versionId").cloned(),
            summary: o.get("summary").cloned(),
            dependencies: o.get("dependencies").and_then(Value::as_object).cloned().unwrap_or_default(),
            files: o.get("files").and_then(Value::as_array).cloned().unwrap_or_default(),
            format_version: o.get("formatVersion").cloned(),
        }
    }

    /// `index.name` when it is a string.
    pub fn name_str(&self) -> Option<&str> {
        self.name.as_ref().and_then(Value::as_str)
    }
}

/// Largest `modrinth.index.json` accepted (real ones are a few hundred KB).
const MAX_INDEX_BYTES: u64 = 16 * 1024 * 1024;
/// Largest single override file, and all overrides of one import together.
const MAX_OVERRIDE_BYTES: u64 = 1024 * 1024 * 1024;
const MAX_OVERRIDES_TOTAL: u64 = 8 * 1024 * 1024 * 1024;

/// Parse modrinth.index.json inside a .mrpack zip (400 NOT_MRPACK, 502 BAD_MRPACK).
pub fn parse_mrpack_index(zip_path: &Path) -> EngineResult<MrpackIndex> {
    let not_mrpack = || {
        EngineError::bad_request(
            "NOT_MRPACK",
            format!("'{}' no es un .mrpack válido (sin modrinth.index.json)", zip_path.display()),
        )
    };
    let bad =
        || EngineError::api(502, "BAD_MRPACK", format!("modrinth.index.json corrupto en '{}'", zip_path.display()));
    let buf = match crate::ziputil::read_zip_entry_capped(zip_path, "modrinth.index.json", MAX_INDEX_BYTES) {
        Ok(b) => b.ok_or_else(not_mrpack)?,
        // Readable archive, but the index blows past the limit.
        Err(crate::ziputil::ZipError::Corrupt(m)) if m.contains("expands past") => return Err(bad()),
        Err(_) => return Err(not_mrpack()),
    };
    match serde_json::from_slice::<Value>(&buf) {
        Ok(Value::Object(o)) => Ok(MrpackIndex::from_object(&o)),
        _ => Err(bad()),
    }
}

/// Parse an unpacked pack folder's modrinth.index.json (502 BAD_MRPACK).
pub fn parse_mrpack_index_from_dir(dir: &Path) -> EngineResult<MrpackIndex> {
    let bad = || EngineError::api(502, "BAD_MRPACK", format!("modrinth.index.json corrupto en '{}'", dir.display()));
    let file = dir.join("modrinth.index.json");
    if std::fs::metadata(&file).map_err(|_| bad())?.len() > MAX_INDEX_BYTES {
        return Err(bad());
    }
    let raw = std::fs::read(file).map_err(|_| bad())?;
    match serde_json::from_slice::<Value>(&raw) {
        Ok(Value::Object(o)) => Ok(MrpackIndex::from_object(&o)),
        _ => Err(bad()),
    }
}

/// What an import path points at.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum MrpackInput {
    Zip(PathBuf),
    Dir(PathBuf),
}

/// A file (any extension) = zip; a folder with modrinth.index.json = dir; a
/// folder with exactly one top-level .mrpack = that zip.
pub fn resolve_mrpack_input(input: &str) -> EngineResult<MrpackInput> {
    if input.trim().is_empty() {
        return Err(bad_path("path is required and must be a non-empty string"));
    }
    let p = PathBuf::from(input);
    let st = match std::fs::metadata(&p) {
        Ok(st) => st,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
            return Err(EngineError::not_found("FILE_NOT_FOUND", format!("'{input}' no existe")));
        }
        Err(e) => return Err(e.into()),
    };
    if !st.is_dir() {
        return Ok(MrpackInput::Zip(p));
    }
    match std::fs::metadata(p.join("modrinth.index.json")) {
        Ok(_) => return Ok(MrpackInput::Dir(p)),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {}
        Err(e) => return Err(e.into()),
    }
    let mut mrpacks: Vec<String> = std::fs::read_dir(&p)?
        .flatten()
        .map(|e| e.file_name().to_string_lossy().into_owned())
        .filter(|n| n.to_lowercase().ends_with(".mrpack"))
        .collect();
    mrpacks.sort();
    match mrpacks.len() {
        1 => Ok(MrpackInput::Zip(p.join(&mrpacks[0]))),
        0 => Err(EngineError::bad_request(
            "NOT_MRPACK",
            format!("'{input}' es una carpeta sin modrinth.index.json ni archivos .mrpack"),
        )),
        _ => Err(EngineError::bad_request(
            "NOT_MRPACK",
            format!("'{input}' contiene varios archivos .mrpack — indica el archivo exacto"),
        )),
    }
}

// ---------------------------------------------------------------------------
// Names
// ---------------------------------------------------------------------------

/// Pack name -> valid instance name (trim, collapse whitespace, keep
/// `[A-Za-z0-9 ._-]`, strip edge dots, cap 40). Fallback 'Modpack'.
pub fn sanitize_pack_name(name: Option<&str>) -> String {
    let collapsed = name.unwrap_or("").split_whitespace().collect::<Vec<_>>().join(" ");
    let kept: String =
        collapsed.chars().filter(|c| c.is_ascii_alphanumeric() || matches!(c, ' ' | '.' | '_' | '-')).collect();
    let mut cleaned = kept.trim_matches('.').trim().to_string();
    if cleaned.is_empty() || cleaned.chars().all(|c| c == '.') {
        cleaned = "Modpack".into();
    }
    cleaned.chars().take(40).collect()
}

/// sanitizePackName over a JSON value (`String(name ?? '')`).
fn sanitize_pack_value(v: Option<&Value>) -> String {
    match v {
        None | Some(Value::Null) => sanitize_pack_name(None),
        Some(Value::String(s)) => sanitize_pack_name(Some(s)),
        Some(other) => sanitize_pack_name(Some(&other.to_string())),
    }
}

/// First unused variant: base, base-2, base-3, … (case-insensitive).
pub fn unique_instance_name(base: &str, existing: &[String]) -> String {
    let lower: std::collections::HashSet<String> = existing.iter().map(|n| n.to_lowercase()).collect();
    if !lower.contains(&base.to_lowercase()) {
        return base.to_string();
    }
    (2..).map(|i| format!("{base}-{i}")).find(|c| !lower.contains(&c.to_lowercase())).expect("unbounded")
}

/// Existing instance for the same modpack (sanitized, case-insensitive; never on 'Modpack').
pub fn find_existing_pack_instance<'a>(
    existing: &'a [InstanceSummary],
    pack_name: Option<&str>,
) -> Option<&'a InstanceSummary> {
    let target = sanitize_pack_name(pack_name);
    if target == "Modpack" {
        return None;
    }
    existing.iter().find(|s| {
        s.modpack
            .as_deref()
            .map(|m| sanitize_pack_name(Some(m)).to_lowercase() == target.to_lowercase())
            .unwrap_or(false)
    })
}

// ---------------------------------------------------------------------------
// Path safety
// ---------------------------------------------------------------------------

/// Join `rel` onto `base`, rejecting absolute paths (incl. drive letters),
/// `..` segments, empty input and any segment that is not a portable file
/// name (400 BAD_PATH). `\` is treated as `/`. Every segment is checked: on
/// Windows a later `C:x` segment would otherwise replace the whole base.
pub fn safe_join(base: &Path, rel: &str) -> EngineResult<PathBuf> {
    if rel.is_empty() {
        return Err(bad_path("la ruta dentro del modpack está vacía"));
    }
    let norm = rel.replace('\\', "/");
    if norm.starts_with('/') {
        return Err(bad_path(format!("ruta absoluta no permitida dentro del modpack: '{rel}'")));
    }
    let segments: Vec<&str> = norm.split('/').filter(|s| !s.is_empty() && *s != ".").collect();
    if segments.is_empty() {
        return Err(bad_path("la ruta dentro del modpack está vacía"));
    }
    let mut out = base.to_path_buf();
    for s in segments {
        if s == ".." {
            return Err(bad_path(format!("la ruta '{rel}' se sale del directorio de la instancia")));
        }
        if !is_portable_segment(s) {
            return Err(bad_path(format!("nombre no permitido dentro del modpack: '{rel}'")));
        }
        out.push(s);
    }
    if !out.starts_with(base) {
        return Err(bad_path(format!("la ruta '{rel}' se sale del directorio de la instancia")));
    }
    Ok(out)
}

/// A file name every OS stores as-is: no drive/stream colon, no characters
/// Windows forbids, no trailing dot/space (Windows strips them, aliasing
/// another file), no device names (`CON`, `NUL`, `COM1`, `LPT¹`, `CONIN$`…).
pub(crate) fn is_portable_segment(s: &str) -> bool {
    if s.ends_with('.') || s.ends_with(' ') {
        return false;
    }
    if s.chars().any(|c| c.is_control() || matches!(c, ':' | '<' | '>' | '"' | '|' | '?' | '*')) {
        return false;
    }
    let stem = s.split('.').next().unwrap_or(s).trim_end().to_ascii_uppercase();
    let numbered = |prefix: &str| {
        stem.strip_prefix(prefix).is_some_and(|rest| {
            let mut chars = rest.chars();
            matches!((chars.next(), chars.next()), (Some('1'..='9' | '¹' | '²' | '³'), None))
        })
    };
    let device = matches!(stem.as_str(), "CON" | "PRN" | "AUX" | "NUL" | "CONIN$" | "CONOUT$")
        || numbered("COM")
        || numbered("LPT");
    !device
}

/// Launcher-owned files at the instance root a pack must never write.
/// Compared case-insensitively: Windows and macOS file systems are, so
/// `INSTANCE.JSON` is the same file as `instance.json` there. NTFS 8.3 short
/// names (`INSTAN~1.JSO`) open the same files too, so any root-level name in
/// that shape is refused.
const RESERVED_INSTANCE_FILES: [&str; 3] = ["instance.json", "resolved.json", "fabric-profile.json"];

fn is_reserved_instance_file(engine: &Engine, instance_name: &str, dest: &Path) -> bool {
    let dir = engine.paths().instance_dir(instance_name);
    dest.parent() == Some(dir.as_path())
        && dest.file_name().and_then(|n| n.to_str()).is_some_and(|n| {
            RESERVED_INSTANCE_FILES.iter().any(|r| r.eq_ignore_ascii_case(n)) || is_short_name_alias(n)
        })
}

/// `BASE~N.EXT` (1–6 chars, `~`, digits, optional 1–3 char extension): the
/// form Windows generates for 8.3 short names.
fn is_short_name_alias(name: &str) -> bool {
    let (base, ext) = name.split_once('.').unwrap_or((name, ""));
    let Some((head, num)) = base.rsplit_once('~') else { return false };
    (1..=6).contains(&head.len())
        && !num.is_empty()
        && num.bytes().all(|b| b.is_ascii_digit())
        && ext.len() <= 3
        && !ext.contains('.')
}

// ---------------------------------------------------------------------------
// Pack-file URL validation
// ---------------------------------------------------------------------------

fn no_redirect_client(engine: &Engine) -> reqwest::Client {
    engine
        .content_state()
        .no_redirect_client
        .get_or_init(|| {
            let mut b = reqwest::Client::builder()
                .redirect(reqwest::redirect::Policy::none())
                .user_agent(engine.http().options().user_agent.clone())
                .connect_timeout(std::time::Duration::from_secs(30));
            if !engine.http().options().use_system_proxy {
                b = b.no_proxy();
            }
            b.build().unwrap_or_else(|_| reqwest::Client::new())
        })
        .clone()
}

/// Validate one pack-file URL against the host allowlist, following redirects
/// manually (every hop checked). Returns the final URL.
async fn resolve_pack_file_url(engine: &Engine, raw: &str) -> EngineResult<String> {
    let settings = engine.content_settings();
    let mut url = url::Url::parse(raw).map_err(|_| {
        EngineError::bad_request("BAD_PACK_URL", format!("modpack file url is not a valid URL: '{raw}'"))
    })?;
    let client = no_redirect_client(engine);
    for _ in 0..=MAX_PACK_FILE_REDIRECTS {
        let host = crate::download::url_host(url.as_str());
        let hostname = url.host_str().unwrap_or("").to_string();
        let scheme_ok = url.scheme() == "https" || (settings.pack_file_allow_http && url.scheme() == "http");
        let host_ok = settings.pack_file_hosts.iter().any(|h| *h == hostname || *h == host);
        if !scheme_ok || !host_ok {
            return Err(EngineError::bad_request(
                "PACK_HOST_NOT_ALLOWED",
                format!("modpack file host not allowed: '{hostname}'"),
            ));
        }
        let res =
            client.head(url.clone()).send().await.map_err(|e| EngineError::other(format!("fetch failed: {e}")))?;
        let loc = res.headers().get("location").and_then(|v| v.to_str().ok()).map(str::to_string);
        if res.status().is_redirection() {
            if let Some(loc) = loc {
                url = url.join(&loc).map_err(|_| {
                    EngineError::bad_request("BAD_PACK_URL", format!("modpack file url is not a valid URL: '{loc}'"))
                })?;
                continue;
            }
        }
        return Ok(url.to_string());
    }
    Err(EngineError::bad_request(
        "PACK_HOST_NOT_ALLOWED",
        format!("modpack file url exceeded the redirect limit: '{raw}'"),
    ))
}

/// Download a Modrinth `.mrpack` into `<data>/cache/mrpacks/<sha1>.mrpack`, SHA-1 verified. The URL
/// goes through the same host allowlist as the pack's own files. A cached copy with the right hash
/// is reused.
pub(crate) async fn fetch_modrinth_mrpack(
    engine: &Engine,
    url: &str,
    sha1: &str,
    size: Option<u64>,
) -> EngineResult<PathBuf> {
    // The hash names the cache file: only a plain 40-digit hex digest can reach the filesystem.
    if sha1.len() != 40 || !sha1.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err(EngineError::api(502, "BAD_MRPACK_HASH", "modpack file hash is not a SHA-1 digest"));
    }
    let dest = engine.paths().data_dir().join("cache").join("mrpacks").join(format!("{sha1}.mrpack"));
    if dest.is_file() && crate::download::sha1_file(&dest).await.ok().as_deref() == Some(sha1) {
        return Ok(dest);
    }
    let final_url = resolve_pack_file_url(engine, url).await?;
    if let Some(parent) = dest.parent() {
        std::fs::create_dir_all(parent)?;
    }
    let opts = crate::download::DownloadOptions { sha1: Some(sha1.to_string()), size, ..Default::default() };
    engine.http().download_file(&final_url, &dest, &opts).await
}

/// Resolve every pack-file URL once (deduplicated, <= 8 concurrent). Every
/// `downloads[]` entry is validated so a dead mirror can fall back to the
/// next; the error text is kept beside the URL it belongs to.
async fn resolve_pack_file_urls(
    engine: &Engine,
    raws: &[String],
) -> std::collections::HashMap<String, Result<String, String>> {
    use futures_util::StreamExt;
    let mut unique: Vec<String> = vec![];
    for r in raws {
        if !unique.contains(r) {
            unique.push(r.clone());
        }
    }
    futures_util::stream::iter(unique)
        .map(|raw| async move {
            let r = resolve_pack_file_url(engine, &raw).await.map_err(|e| e.to_string());
            (raw, r)
        })
        .buffer_unordered(8)
        .collect()
        .await
}

// ---------------------------------------------------------------------------
// Pack files + overrides
// ---------------------------------------------------------------------------

fn import_progress(
    engine: &Engine,
    instance: &str,
    phase: &str,
    index: Option<u64>,
    total: u64,
    filename: Option<String>,
) {
    engine.emit(EngineEvent::ImportProgress(ImportProgressEvent {
        instance: instance.into(),
        phase: phase.into(),
        index,
        total,
        filename,
    }));
}

struct Pending {
    index: usize,
    file: Value,
    dest: PathBuf,
    sha1: Option<String>,
}

/// Install every pack file into the instance game dir. Present files with a
/// matching sha1 are skipped; with `source_dir` (unpacked pack) local copies
/// are used unless their sha1 mismatches. Per-file failures are isolated and
/// returned; only a total failure errors.
pub async fn install_mrpack_files(
    engine: &Engine,
    instance_name: &str,
    files: &[Value],
    source_dir: Option<&Path>,
) -> EngineResult<Vec<String>> {
    let total = files.len() as u64;
    let dest_base = crate::instances::effective_game_dir_by_name(engine, instance_name);
    let mut pending: Vec<Pending> = vec![];
    for (i, file) in files.iter().enumerate() {
        let filename = file.get("path").and_then(Value::as_str).unwrap_or("").to_string();
        if filename.is_empty() {
            continue;
        }
        // mrpack spec: `env.client == "unsupported"` files are server-only and
        // must not be installed on the client at all.
        if file.pointer("/env/client").and_then(Value::as_str) == Some("unsupported") {
            tracing::debug!("[mrpack] '{filename}' is unsupported on the client; skipped");
            continue;
        }
        let dest = safe_join(&dest_base, &filename)?;
        if is_reserved_instance_file(engine, instance_name, &dest) {
            return Err(bad_path(format!("la ruta '{filename}' colisiona con la metadata de la instancia")));
        }
        if let Some(parent) = dest.parent() {
            std::fs::create_dir_all(parent)?;
        }
        let sha1 = file.get("hashes").and_then(|h| h.get("sha1")).and_then(Value::as_str).map(str::to_string);
        if let Some(expected) = &sha1 {
            if dest.exists() && crate::download::sha1_file(&dest).await.ok().as_ref() == Some(expected) {
                import_progress(engine, instance_name, "files", Some(i as u64), total, Some(filename));
                continue;
            }
        }
        let pend = Pending { index: i, file: file.clone(), dest: dest.clone(), sha1: sha1.clone() };
        if let Some(src) = source_dir.map(|d| d.join(&filename)).filter(|p| p.exists()) {
            if let Some(expected) = &sha1 {
                if crate::download::sha1_file(&src).await.ok().as_ref() != Some(expected) {
                    pending.push(pend);
                    continue;
                }
            }
            if std::fs::copy(&src, &dest).is_err() {
                pending.push(pend);
                continue;
            }
            import_progress(engine, instance_name, "files", Some(i as u64), total, Some(filename));
            continue;
        }
        pending.push(pend);
    }
    if pending.is_empty() {
        return Ok(vec![]);
    }

    let failures = Arc::new(Mutex::new(Vec::<String>::new()));
    // Every `downloads[]` URL is validated so a dead mirror falls back to the
    // next one; only validated URLs are ever fetched.
    let all_raws: Vec<String> = pending
        .iter()
        .flat_map(|p| {
            p.file
                .get("downloads")
                .and_then(Value::as_array)
                .map(|a| a.iter().filter_map(|u| u.as_str().map(str::to_string)).collect::<Vec<_>>())
                .unwrap_or_default()
        })
        .collect();
    let resolved = resolve_pack_file_urls(engine, &all_raws).await;
    let mut mirrors: Vec<Vec<String>> = vec![];
    for p in &pending {
        let path = p.file.get("path").and_then(Value::as_str).unwrap_or("").to_string();
        let raws: Vec<String> = p
            .file
            .get("downloads")
            .and_then(Value::as_array)
            .map(|a| a.iter().filter_map(|u| u.as_str().map(str::to_string)).collect())
            .unwrap_or_default();
        if raws.is_empty() {
            failures.lock().unwrap_or_else(|e| e.into_inner()).push(format!("{path}: no download url"));
        }
        let mut ok_urls = vec![];
        for r in raws {
            match resolved.get(&r) {
                Some(Ok(u)) => ok_urls.push(u.clone()),
                Some(Err(e)) => {
                    failures.lock().unwrap_or_else(|f| f.into_inner()).push(format!("{path} (mirror): {e}"));
                }
                None => {}
            }
        }
        mirrors.push(ok_urls);
    }
    let dest_index: std::collections::HashMap<PathBuf, usize> =
        pending.iter().enumerate().map(|(i, p)| (p.dest.clone(), i)).collect();
    let succeeded_dests = Arc::new(Mutex::new(std::collections::HashSet::<PathBuf>::new()));
    let last_err = Arc::new(Mutex::new(std::collections::HashMap::<usize, String>::new()));
    let mut remaining: Vec<usize> =
        mirrors.iter().enumerate().filter_map(|(i, m)| (!m.is_empty()).then_some(i)).collect();
    // Mirror rounds: every still-failing file retries on its next validated
    // URL each round until it succeeds or runs out of mirrors.
    let mut round = 0usize;
    while !remaining.is_empty() {
        let mut items = vec![];
        for &i in &remaining {
            if let Some(u) = mirrors[i].get(round) {
                let p = &pending[i];
                let path = p.file.get("path").and_then(Value::as_str).unwrap_or("").to_string();
                items.push(
                    DownloadItem::new(u.clone(), p.dest.clone())
                        .sha1(p.sha1.clone())
                        .size(p.file.get("fileSize").and_then(Value::as_u64))
                        .event(
                            ProgressChannel::Mod,
                            ProgressEvent::for_instance(instance_name)
                                .kind("mrpack")
                                .index(p.index as u64)
                                .filename(path),
                        ),
                );
            }
        }
        if items.is_empty() {
            break;
        }
        let (eng, name, ok, errs, di) =
            (engine.clone(), instance_name.to_string(), succeeded_dests.clone(), last_err.clone(), dest_index.clone());
        let failed_this = Arc::new(Mutex::new(Vec::<usize>::new()));
        let ft = failed_this.clone();
        let on_item = Arc::new(move |o: &ItemOutcome| {
            let ctx = o.item.event.as_ref().map(|e| e.context.clone()).unwrap_or_default();
            if o.ok {
                ok.lock().unwrap_or_else(|p| p.into_inner()).insert(o.dest.clone());
            } else if let Some(&i) = di.get(&o.dest) {
                let err = o.error.clone().unwrap_or_else(|| "unknown error".into());
                let f = ctx.filename.clone().unwrap_or_else(|| "?".into());
                errs.lock().unwrap_or_else(|p| p.into_inner()).insert(i, format!("{f}: {err}"));
                ft.lock().unwrap_or_else(|p| p.into_inner()).push(i);
            }
            let index = ctx.index.as_ref().and_then(Value::as_u64);
            import_progress(&eng, &name, "files", index, total, ctx.filename.clone());
        });
        // Partial failures are collected per item; overrides must still run.
        let _ =
            engine.http().download_all(items, DownloadAllOptions { concurrency: None, on_item: Some(on_item) }).await;
        let mut failed = failed_this.lock().unwrap_or_else(|p| p.into_inner()).clone();
        failed.sort_unstable();
        failed.dedup();
        remaining.retain(|i| failed.contains(i) && mirrors[*i].len() > round + 1);
        round += 1;
    }
    {
        let mut f = failures.lock().unwrap_or_else(|p| p.into_inner());
        let errs = last_err.lock().unwrap_or_else(|p| p.into_inner());
        let mut keys: Vec<usize> = errs.keys().copied().collect();
        keys.sort_unstable();
        for i in keys {
            if let Some(e) = errs.get(&i) {
                f.push(e.clone());
            }
        }
    }
    let failures = failures.lock().unwrap_or_else(|p| p.into_inner()).clone();
    let succeeded = succeeded_dests.lock().unwrap_or_else(|p| p.into_inner()).len();
    if !failures.is_empty() && succeeded == 0 {
        return Err(EngineError::other(format!("could not download any modpack file: {}", failures[0])));
    }
    if !failures.is_empty() {
        tracing::warn!(
            "[mrpack] {} file(s) failed to download in '{instance_name}': {}",
            failures.len(),
            failures.join("; ")
        );
    }
    Ok(failures)
}

/// Shared override-writing loop (zip + folder sources). Returns how many
/// files were written; a listed-but-unwritable override warns, never fails,
/// unless the caller errors on a fully-empty write.
fn write_override_files(
    engine: &Engine,
    instance_name: &str,
    rels: &[String],
    mut write_one: impl FnMut(&str, &Path) -> EngineResult<bool>,
) -> EngineResult<usize> {
    let dest_base = crate::instances::effective_game_dir_by_name(engine, instance_name);
    let total = rels.len() as u64;
    let mut written = 0;
    for (index, rel) in rels.iter().enumerate() {
        let dest = safe_join(&dest_base, rel)?;
        if is_reserved_instance_file(engine, instance_name, &dest) {
            tracing::warn!("[mrpack] override '{rel}' collides with instance metadata; skipped");
            continue;
        }
        match write_one(rel, &dest) {
            Ok(true) => written += 1,
            Ok(false) => {}
            Err(e) => tracing::warn!("[mrpack] override '{rel}' not written: {e}"),
        }
        import_progress(engine, instance_name, "overrides", Some(index as u64), total, Some(rel.clone()));
    }
    Ok(written)
}

/// Rel paths under `prefix` inside a .mrpack zip (no directory entries).
fn zip_override_entries(zip_path: &Path, prefix: &str) -> EngineResult<Vec<String>> {
    Ok(crate::ziputil::list_zip_entries(zip_path)?
        .into_iter()
        .filter(|e| e.starts_with(prefix) && !e.ends_with('/'))
        .map(|e| e[prefix.len()..].to_string())
        .filter(|r| !r.is_empty())
        .collect())
}

/// Extract a .mrpack's `overrides/` tree into the instance game dir, then
/// `client-overrides/` on top of it (the spec gives client-overrides higher
/// precedence). Same `safe_join` / reserved-file / size caps for both trees.
pub fn extract_overrides(engine: &Engine, zip_path: &Path, instance_name: &str) -> EngineResult<()> {
    let buf = std::fs::read(zip_path)?;
    // Streamed to disk entry by entry, each capped, and all of them together.
    let mut budget = MAX_OVERRIDES_TOTAL;
    let mut listed = 0usize;
    let mut written = 0usize;
    for prefix in [OVERRIDES_PREFIX, CLIENT_OVERRIDES_PREFIX] {
        let entries = zip_override_entries(zip_path, prefix)?;
        listed += entries.len();
        written += write_override_files(engine, instance_name, &entries, |rel, dest| {
            let max = MAX_OVERRIDE_BYTES.min(budget);
            let Some(n) = crate::ziputil::extract_zip_entry_from(&buf, &format!("{prefix}{rel}"), dest, max)? else {
                return Ok(false);
            };
            budget -= n;
            Ok(true)
        })?;
    }
    if listed > 0 && written == 0 {
        return Err(EngineError::other("no override could be extracted from the modpack"));
    }
    Ok(())
}

fn walk_files(root: &Path, dir: &Path, out: &mut Vec<String>) -> std::io::Result<()> {
    let mut entries: Vec<_> = std::fs::read_dir(dir)?.flatten().collect();
    entries.sort_by_key(|e| e.file_name());
    for e in entries {
        let ft = e.file_type()?;
        if ft.is_dir() {
            walk_files(root, &e.path(), out)?;
        } else if ft.is_file() {
            if let Ok(rel) = e.path().strip_prefix(root) {
                out.push(rel.to_string_lossy().into_owned());
            }
        }
    }
    Ok(())
}

/// Copy an unpacked pack's `overrides/` folder into the instance game dir
/// (missing = no-op), then `client-overrides/` on top of it.
pub fn copy_overrides_from_dir(engine: &Engine, source_dir: &Path, instance_name: &str) -> EngineResult<()> {
    let mut listed = 0usize;
    let mut written = 0usize;
    for sub in ["overrides", "client-overrides"] {
        let root = source_dir.join(sub);
        let mut rels = vec![];
        match walk_files(&root, &root, &mut rels) {
            Ok(()) => {}
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => continue,
            Err(e) => return Err(e.into()),
        }
        listed += rels.len();
        written += write_override_files(engine, instance_name, &rels, |rel, dest| {
            if let Some(p) = dest.parent() {
                std::fs::create_dir_all(p)?;
            }
            std::fs::copy(root.join(rel), dest)?;
            Ok(true)
        })?;
    }
    if listed > 0 && written == 0 {
        return Err(EngineError::other("no override could be copied from the modpack"));
    }
    Ok(())
}

// ---------------------------------------------------------------------------
// Entry point
// ---------------------------------------------------------------------------

/// importMrpack() result.
#[derive(Debug, Clone, PartialEq)]
pub struct MrpackImport {
    pub summary: InstanceSummary,
    pub already_exists: bool,
}

/// Import a modpack as a new instance (files land in the background).
pub async fn import_mrpack(
    engine: &Engine,
    file: &str,
    memory_mb: Option<u32>,
    jdk_path_override: Option<String>,
) -> EngineResult<MrpackImport> {
    let resolved = resolve_mrpack_input(file)?;
    let index = match &resolved {
        MrpackInput::Dir(d) => parse_mrpack_index_from_dir(d)?,
        MrpackInput::Zip(f) => parse_mrpack_index(f)?,
    };
    let deps = &index.dependencies;
    // JS truthiness: null / false / "" / 0 mean "not declared".
    let dep = |k: &str| {
        deps.get(k).filter(|v| match v {
            Value::Null | Value::Bool(false) => false,
            Value::String(s) => !s.is_empty(),
            Value::Number(n) => n.as_f64() != Some(0.0),
            _ => true,
        })
    };
    let mc = deps.get("minecraft").and_then(Value::as_str).filter(|s| !s.is_empty()).map(str::to_string);
    let Some(mc) = mc else {
        return Err(EngineError::bad_request(
            "MC_VERSION_REQUIRED",
            "el modpack no declara una versión de Minecraft compatible",
        ));
    };
    let as_string = |v: &Value| v.as_str().map(str::to_string).unwrap_or_else(|| v.to_string());
    let (loader, loader_version) = if let Some(v) = dep("neoforge") {
        (Loader::Neoforge, Some(as_string(v)))
    } else if let Some(v) = dep("forge") {
        // The pack names its Forge build; an unsupported Minecraft version is
        // refused by create_instance with the same 409 FORGE_UNAVAILABLE.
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

    let info = crate::resolver::resolve_version(engine, &mc).await?;
    if !info.supported {
        return Err(EngineError::conflict(
            "JDK_UNSUPPORTED",
            format!("Minecraft {mc} no es compatible con este launcher (requiere JDK {})", info.java_major),
        ));
    }

    let instances = crate::instances::list_instances(engine).await?;
    let pack_name = index.name_str().map(str::to_string);
    if let Some(existing) = find_existing_pack_instance(&instances, pack_name.as_deref()) {
        engine.emit(EngineEvent::ImportDone(ImportDoneEvent {
            instance: existing.name.clone(),
            ok: true,
            error: None,
            already_exists: Some(true),
        }));
        return Ok(MrpackImport { summary: existing.clone(), already_exists: true });
    }
    let names: Vec<String> = instances.iter().map(|i| i.name.clone()).collect();
    let name = unique_instance_name(&sanitize_pack_value(index.name.as_ref()), &names);
    let summary = crate::instances::create_instance(
        engine,
        CreateInstanceRequest {
            name: name.clone(),
            version: mc,
            loader: Some(loader),
            loader_version,
            modpack: pack_name,
            modpack_version: index.version_id.as_ref().and_then(Value::as_str).map(str::to_string),
            memory_mb,
            jdk_path_override,
            ..Default::default()
        },
    )
    .await?;

    let bg = engine.clone();
    let files = index.files.clone();
    engine.spawn_background("mrpack", async move {
        let r = async {
            match &resolved {
                MrpackInput::Dir(d) => {
                    install_mrpack_files(&bg, &name, &files, Some(d)).await?;
                    copy_overrides_from_dir(&bg, d, &name)
                }
                MrpackInput::Zip(f) => {
                    install_mrpack_files(&bg, &name, &files, None).await?;
                    extract_overrides(&bg, f, &name)
                }
            }
        }
        .await;
        let done = match r {
            Ok(()) => ImportDoneEvent { instance: name.clone(), ok: true, error: None, already_exists: None },
            Err(e) => {
                tracing::warn!("[mrpack] background install failed for '{name}': {e}");
                ImportDoneEvent { instance: name.clone(), ok: false, error: Some(e.to_string()), already_exists: None }
            }
        };
        bg.emit(EngineEvent::ImportDone(done));
        Ok(())
    });
    Ok(MrpackImport { summary, already_exists: false })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::test_support::{fixture, temp_engine, MockResponse, MockServer};
    use serde_json::json;

    fn summary(name: &str, modpack: Option<&str>) -> InstanceSummary {
        InstanceSummary {
            name: name.into(),
            version: "1.21.1".into(),
            loader: Loader::Vanilla,
            loader_version: None,
            modpack: modpack.map(str::to_string),
            modpack_version: None,
            memory_mb: 2048,
            memory_auto: true,
            hue: None,
            game_dir: None,
            has_icon: false,
            mod_count: 0,
            enabled_mod_count: 0,
            aot_key: None,
            aot_cache_exists: false,
            imported_from: None,
            capture_tools: false,
            created_at: None,
            playtime_ms: 0,
            last_played_at: None,
            playtime_week_ms: 0,
            session_started_at: None,
            favorite: false,
            auto_update_mods: false,
            event_pack_slug: None,
            event_pack_version: None,
            running: None,
        }
    }

    #[test]
    fn parses_fixture_index_and_rejects_non_mrpacks() {
        let index = parse_mrpack_index(&fixture("mrpack-mini.mrpack")).unwrap();
        assert_eq!(index.name_str(), Some("Pack de Prueba"));
        assert_eq!(index.version_id, Some(json!("1.0")));
        assert_eq!(index.dependencies["minecraft"], "1.21.1");
        assert_eq!(index.dependencies["neoforge"], "21.1.242");
        assert_eq!(index.files.len(), 2);
        assert_eq!(index.files[0]["path"], "mods/prueba-1.0.jar");
        assert!(index.files[0]["hashes"]["sha1"].is_string());
        let pkg = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("..").join("..").join("package.json");
        assert!(parse_mrpack_index(&pkg).unwrap_err().has_code("NOT_MRPACK"));
        assert!(parse_mrpack_index(&fixture("not-a-zip.bin")).unwrap_err().has_code("NOT_MRPACK"));
    }

    #[test]
    fn sanitize_names() {
        let s = |n: &str| sanitize_pack_name(Some(n));
        assert_eq!(s("Keke Cliente 1.0"), "Keke Cliente 1.0");
        assert_eq!(s("  Keke   Cliente 1.0!! "), "Keke Cliente 1.0");
        assert_eq!(s(""), "Modpack");
        assert_eq!(sanitize_pack_name(None), "Modpack");
        assert_eq!(s(&"x".repeat(60)), "x".repeat(40));
        assert_eq!(s("a/b\\c:d*e?f\"g<h>i|j"), "abcdefghij");
        assert_eq!(s(".."), "Modpack");
        assert_eq!(s("..."), "Modpack");
        assert_eq!(s(".Keke"), "Keke");
        assert_eq!(s("Keke."), "Keke");
    }

    #[test]
    fn unique_names() {
        assert_eq!(unique_instance_name("Keke", &[]), "Keke");
        assert_eq!(unique_instance_name("Keke", &["keke".into()]), "Keke-2");
        assert_eq!(unique_instance_name("Keke", &["Keke".into(), "Keke-2".into()]), "Keke-3");
    }

    #[test]
    fn safe_join_rules() {
        let base = Path::new("C:/instances/Keke");
        assert_eq!(safe_join(base, "mods/a.jar").unwrap(), base.join("mods").join("a.jar"));
        assert_eq!(safe_join(base, "config/foo/bar.toml").unwrap(), base.join("config").join("foo").join("bar.toml"));
        assert_eq!(safe_join(base, "resourcepacks\\pack.zip").unwrap(), base.join("resourcepacks").join("pack.zip"));
        for bad in ["../evil", "a/../../b", "/abs", "C:/abs", "C:\\abs", "C:rel", "c:foo", "", ".."] {
            assert!(safe_join(base, bad).unwrap_err().has_code("BAD_PATH"), "should reject '{bad}'");
        }
        // On Windows a later `C:x` segment replaced the whole instance path;
        // device names, trailing dots/spaces and stream colons alias other files.
        for bad in [
            "mods/C:sentinel.txt",
            "overrides/x/D:..\\y",
            "mods/con.txt",
            "mods\\COM1.log",
            "NUL",
            "a./b",
            "mods/x ",
            "mods/a?.jar",
            "config/f.txt:stream",
            "mods/COM¹",
            "mods/lpt³.txt",
            "overrides/CONOUT$",
            "conin$.log",
        ] {
            assert!(safe_join(base, bad).unwrap_err().has_code("BAD_PATH"), "should reject '{bad}'");
        }
        for ok in [
            "mods/com10.txt",
            "mods/COM0.txt",
            "mods/console.txt",
            "config/CONFIG.toml",
            "./mods/x.jar",
            "mods//y.jar",
            "a.b/c.d",
        ] {
            assert!(safe_join(base, ok).unwrap().starts_with(base), "{ok}");
        }
    }

    /// `INSTANCE.JSON` is the launcher's metadata file on Windows/macOS file
    /// systems: a pack must not be able to replace it (it can set `game_dir`).
    #[test]
    fn overrides_never_replace_launcher_files_in_any_case() {
        let (d, e) = temp_engine();
        make_instance(&e, "meta");
        let before = std::fs::read_to_string(e.paths().instance_json("meta")).unwrap();
        let src = d.path().join("unpacked");
        std::fs::create_dir_all(src.join("overrides")).unwrap();
        for f in ["INSTANCE.JSON", "Resolved.json", "ok.txt"] {
            std::fs::write(src.join("overrides").join(f), r#"{"game_dir":"/elsewhere"}"#).unwrap();
        }
        copy_overrides_from_dir(&e, &src, "meta").unwrap();
        let dir = e.paths().instance_dir("meta");
        // On case-insensitive volumes, probing INSTANCE.JSON finds the original instance.json.
        let mut names: Vec<_> = std::fs::read_dir(&dir).unwrap().map(|e| e.unwrap().file_name()).collect();
        names.sort();
        assert_eq!(names, ["instance.json", "ok.txt"]);
        assert!(dir.join("ok.txt").is_file());
        assert_eq!(std::fs::read_to_string(e.paths().instance_json("meta")).unwrap(), before);
        assert!(is_reserved_instance_file(&e, "meta", &dir.join("Instance.Json")));
        assert!(!is_reserved_instance_file(&e, "meta", &dir.join("config").join("instance.json")));
        assert!(is_reserved_instance_file(&e, "meta", &dir.join("INSTAN~1.JSO")));
        assert!(is_reserved_instance_file(&e, "meta", &dir.join("FABRIC~12")));
        assert!(!is_reserved_instance_file(&e, "meta", &dir.join("options.txt")));
        assert!(!is_reserved_instance_file(&e, "meta", &dir.join("config").join("INSTAN~1.JSO")));
        assert!(!is_reserved_instance_file(&e, "meta", &dir.join("mods~1.json")));
    }

    #[test]
    fn resolve_input_variants() {
        let d = tempfile::tempdir().unwrap();
        let dir = d.path().join("single");
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("pack.mrpack"), "").unwrap();
        assert_eq!(resolve_mrpack_input(dir.to_str().unwrap()).unwrap(), MrpackInput::Zip(dir.join("pack.mrpack")));
        let unpacked = d.path().join("unpacked");
        std::fs::create_dir_all(&unpacked).unwrap();
        std::fs::write(unpacked.join("modrinth.index.json"), r#"{"formatVersion":1,"name":"P"}"#).unwrap();
        assert_eq!(resolve_mrpack_input(unpacked.to_str().unwrap()).unwrap(), MrpackInput::Dir(unpacked.clone()));
        let neither = d.path().join("neither");
        std::fs::create_dir_all(&neither).unwrap();
        std::fs::write(neither.join("readme.txt"), "hi").unwrap();
        assert!(resolve_mrpack_input(neither.to_str().unwrap()).unwrap_err().has_code("NOT_MRPACK"));
        let two = d.path().join("two");
        std::fs::create_dir_all(&two).unwrap();
        std::fs::write(two.join("a.mrpack"), "").unwrap();
        std::fs::write(two.join("b.mrpack"), "").unwrap();
        assert!(resolve_mrpack_input(two.to_str().unwrap()).unwrap_err().has_code("NOT_MRPACK"));
        let missing = d.path().join("no-such-file.mrpack");
        assert!(resolve_mrpack_input(missing.to_str().unwrap()).unwrap_err().has_code("FILE_NOT_FOUND"));
        let f = d.path().join("pack.mrpack");
        std::fs::write(&f, "").unwrap();
        assert_eq!(resolve_mrpack_input(f.to_str().unwrap()).unwrap(), MrpackInput::Zip(f.clone()));
        for bad in ["", "   "] {
            assert!(resolve_mrpack_input(bad).unwrap_err().has_code("BAD_PATH"));
        }
    }

    #[test]
    fn existing_pack_matching() {
        let list = vec![
            summary("Alpha", Some("Keke Cliente 1.0")),
            summary("Beta", Some("Otro Pack")),
            summary("Gamma", None),
        ];
        assert_eq!(find_existing_pack_instance(&list, Some("Keke Cliente 1.0")).unwrap().name, "Alpha");
        assert_eq!(find_existing_pack_instance(&list, Some("keke cliente 1.0")).unwrap().name, "Alpha");
        assert_eq!(find_existing_pack_instance(&list, Some("  Keke   Cliente 1.0!! ")).unwrap().name, "Alpha");
        assert!(find_existing_pack_instance(&list, Some("Nada Que Ver")).is_none());
        assert!(find_existing_pack_instance(&[], Some("Cualquiera")).is_none());
        for bad in [Some(""), Some("!!"), Some("..."), Some("Modpack"), None] {
            assert!(find_existing_pack_instance(&list, bad).is_none(), "{bad:?}");
        }
    }

    fn make_instance(e: &Engine, name: &str) {
        crate::paths::write_json_atomic(&e.paths().instance_json(name), &json!({ "name": name, "version": "1.21.1" }))
            .unwrap();
    }

    #[tokio::test]
    async fn overrides_from_zip_and_dir() {
        let (d, e) = temp_engine();
        make_instance(&e, "pack");
        let mut rx = e.subscribe();
        extract_overrides(&e, &fixture("mrpack-mini.mrpack"), "pack").unwrap();
        let game = e.paths().instance_dir("pack");
        assert!(game.join("config").join("prueba.toml").is_file());
        assert!(game.join("mods").join("override-mod.jar").is_file());
        assert!(game.join("resourcepacks").join("override-pack").join("pack.mcmeta").is_file());
        let mut n = 0;
        while let Ok(EngineEvent::ImportProgress(p)) = rx.try_recv() {
            assert_eq!((p.phase.as_str(), p.total), ("overrides", 3));
            n += 1;
        }
        assert_eq!(n, 3);

        let src = d.path().join("unpacked");
        std::fs::create_dir_all(src.join("overrides").join("config").join("deep")).unwrap();
        std::fs::write(src.join("overrides").join("config").join("deep").join("x.toml"), "x").unwrap();
        make_instance(&e, "pack2");
        copy_overrides_from_dir(&e, &src, "pack2").unwrap();
        assert!(e.paths().instance_dir("pack2").join("config").join("deep").join("x.toml").is_file());
        copy_overrides_from_dir(&e, &d.path().join("none"), "pack2").unwrap();
    }

    #[tokio::test]
    async fn pack_files_download_with_host_guard_and_partial_failure() {
        let server = MockServer::start(|req| match req.path.as_str() {
            "/ok.jar" => MockResponse::ok("good jar"),
            "/redirect-out" => MockResponse::status(302).with_header("location", "http://evil.invalid/x"),
            _ => MockResponse::status(404),
        })
        .await;
        let (d, e) = temp_engine();
        e.update_content_settings(|s| {
            s.pack_file_hosts = vec![server.host()];
            s.pack_file_allow_http = true;
        });
        make_instance(&e, "pf");
        let good = crate::download::sha1_hex(b"good jar");
        let src = d.path().join("src");
        std::fs::create_dir_all(src.join("config")).unwrap();
        std::fs::write(src.join("config").join("local.toml"), "local").unwrap();
        let files = vec![
            json!({ "path": "mods/ok.jar", "downloads": [server.url("/ok.jar")], "hashes": { "sha1": good } }),
            json!({ "path": "mods/evil.jar", "downloads": ["https://evil.invalid/x.jar"] }),
            json!({ "path": "mods/redir.jar", "downloads": [server.url("/redirect-out")] }),
            json!({ "path": "mods/none.jar" }),
            json!({ "path": "config/local.toml" }),
            json!({ "downloads": ["x"] }),
        ];
        let failures = install_mrpack_files(&e, "pf", &files, Some(&src)).await.unwrap();
        let game = e.paths().instance_dir("pf");
        assert_eq!(std::fs::read_to_string(game.join("mods").join("ok.jar")).unwrap(), "good jar");
        assert_eq!(std::fs::read_to_string(game.join("config").join("local.toml")).unwrap(), "local");
        assert_eq!(failures.len(), 3, "{failures:?}");
        assert!(failures.iter().any(|f| f.contains("PACK_HOST_NOT_ALLOWED") || f.contains("not allowed")));
        assert!(failures.iter().any(|f| f.contains("no download url")));
        // already present with a matching sha1 -> skipped, nothing downloaded
        let hits = server.hits();
        install_mrpack_files(&e, "pf", &files[..1], None).await.unwrap();
        assert_eq!(server.hits(), hits);
        // every file failing is an error; escapes are rejected
        let err = install_mrpack_files(&e, "pf", &files[1..2], None).await.unwrap_err();
        assert!(err.to_string().contains("could not download any modpack file"));
        let esc = vec![json!({ "path": "../escape.jar", "downloads": ["x"] })];
        assert!(install_mrpack_files(&e, "pf", &esc, None).await.unwrap_err().has_code("BAD_PATH"));
        let meta = vec![json!({ "path": "instance.json" })];
        assert!(install_mrpack_files(&e, "pf", &meta, None).await.unwrap_err().has_code("BAD_PATH"));
    }

    #[tokio::test]
    async fn import_mrpack_validates_before_resolving() {
        let (d, e) = temp_engine();
        let dir = d.path().join("p");
        std::fs::create_dir_all(&dir).unwrap();
        let write = |deps: Value| {
            std::fs::write(dir.join("modrinth.index.json"), json!({ "name": "P", "dependencies": deps }).to_string())
                .unwrap()
        };
        let path = dir.to_string_lossy().into_owned();
        write(json!({}));
        assert!(import_mrpack(&e, &path, None, None).await.unwrap_err().has_code("MC_VERSION_REQUIRED"));
        // A Forge pack is supported only on the product's Forge versions.
        write(json!({ "minecraft": "1.20.1", "forge": "47.4.28" }));
        assert!(import_mrpack(&e, &path, None, None).await.unwrap_err().has_code("FORGE_UNAVAILABLE"));
        write(json!({ "minecraft": "1.12.2", "forge": "14.23.5.2859" }));
        let r = import_mrpack(&e, &path, None, None).await.expect("1.12.2 Forge packs are accepted");
        assert_eq!((r.summary.loader, r.summary.loader_version.as_deref()), (Loader::Forge, Some("14.23.5.2859")));
        write(json!({ "minecraft": "1.20.1", "quilt-loader": "0.2" }));
        assert!(import_mrpack(&e, &path, None, None).await.unwrap_err().has_code("QUILT_UNSUPPORTED"));
        std::fs::write(dir.join("modrinth.index.json"), "[1]").unwrap();
        assert!(import_mrpack(&e, &path, None, None).await.unwrap_err().has_code("BAD_MRPACK"));
    }

    /// mrpack spec compliance: `env.client == "unsupported"` files never land
    /// (and their URL is never even resolved), `downloads[1..]` mirrors take
    /// over when the first URL fails, and `client-overrides/` extracts after
    /// `overrides/` so it wins on duplicate paths.
    #[tokio::test]
    async fn skips_client_unsupported_extracts_client_overrides_and_falls_back_mirrors() {
        let server = MockServer::start(|req| match req.path.as_str() {
            "/good.jar" => MockResponse::ok("good jar"),
            _ => MockResponse::status(404),
        })
        .await;
        let (d, e) = temp_engine();
        e.update_content_settings(|s| {
            s.pack_file_hosts = vec![server.host()];
            s.pack_file_allow_http = true;
        });
        make_instance(&e, "spec");
        let good_sha = crate::download::sha1_hex(b"good jar");
        let files = vec![
            json!({ "path": "mods/server-lib.jar", "env": { "client": "unsupported", "server": "required" },
                    "downloads": [server.url("/server.jar")] }),
            json!({ "path": "mods/fallback.jar",
                    "downloads": [server.url("/dead.jar"), server.url("/good.jar")],
                    "hashes": { "sha1": good_sha } }),
        ];
        install_mrpack_files(&e, "spec", &files, None).await.unwrap();
        let game = e.paths().instance_dir("spec");
        assert!(!game.join("mods").join("server-lib.jar").exists(), "server-only file must be skipped");
        assert_eq!(std::fs::read_to_string(game.join("mods").join("fallback.jar")).unwrap(), "good jar");
        let paths: Vec<String> = server.requests().iter().map(|r| r.path.clone()).collect();
        assert!(!paths.iter().any(|p| p.contains("/server.jar")), "skipped file's URL never touched: {paths:?}");
        assert!(paths.iter().any(|p| p == "/dead.jar"), "first mirror attempted: {paths:?}");
        assert!(paths.iter().any(|p| p == "/good.jar"), "fell back to mirror 2: {paths:?}");

        // client-overrides/ wins over overrides/ for the same rel path.
        use std::io::Write;
        let zip_path = d.path().join("pack.mrpack");
        {
            let mut zw = zip::ZipWriter::new(std::fs::File::create(&zip_path).unwrap());
            for (name, body) in [
                ("overrides/config/shared.toml", "from-overrides"),
                ("overrides/config/only-over.toml", "only-overrides"),
                ("client-overrides/config/shared.toml", "from-client-overrides"),
                ("client-overrides/options.txt", "client-options"),
            ] {
                zw.start_file(name, zip::write::SimpleFileOptions::default()).unwrap();
                zw.write_all(body.as_bytes()).unwrap();
            }
            zw.finish().unwrap();
        }
        extract_overrides(&e, &zip_path, "spec").unwrap();
        assert_eq!(std::fs::read_to_string(game.join("config").join("shared.toml")).unwrap(), "from-client-overrides");
        assert_eq!(std::fs::read_to_string(game.join("config").join("only-over.toml")).unwrap(), "only-overrides");
        assert_eq!(std::fs::read_to_string(game.join("options.txt")).unwrap(), "client-options");
    }
}
