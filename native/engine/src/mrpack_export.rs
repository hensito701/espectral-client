//! Export an instance as a Modrinth modpack (`.mrpack`) so it can be shared:
//! any launcher that reads the format (this one included) rebuilds the same
//! instance from the file.
//!
//! Mods, resource packs and shaders that Modrinth knows by SHA-1 are listed
//! in `modrinth.index.json` with their CDN download, so the file stays small;
//! everything else travels inside the archive under `overrides/`. When
//! Modrinth cannot be reached every file is an override: bigger, still valid.
//!
//! Never exported: the launcher's own brand jar (each launcher installs its
//! own), disabled mods, and `config/espectral-cosmetics.json`, which carries
//! the player's signed cosmetics grant.

use std::io::Write;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};

use crate::engine::Engine;
use crate::error::{EngineError, EngineResult};
use crate::types::{InstanceMeta, Loader};

/// What goes into the pack besides the mods.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct ExportMrpackOptions {
    /// `config/` (mod settings).
    pub config: bool,
    /// `resourcepacks/`.
    pub resource_packs: bool,
    /// `shaderpacks/`.
    pub shaders: bool,
    /// `options.txt` (video, controls and other game settings).
    pub options: bool,
    /// `servers.dat` (the multiplayer list).
    pub servers: bool,
    /// Pack version shown by launchers; defaults to `1.0.0`.
    pub version_id: Option<String>,
}

impl Default for ExportMrpackOptions {
    fn default() -> Self {
        ExportMrpackOptions {
            config: true,
            resource_packs: true,
            shaders: true,
            options: false,
            servers: false,
            version_id: None,
        }
    }
}

/// Outcome of an export.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ExportMrpackResult {
    pub path: String,
    /// Files referenced by download link (not stored in the archive).
    pub linked_files: u32,
    /// Files stored inside the archive.
    pub bundled_files: u32,
    /// Size of the written `.mrpack` in bytes.
    pub bytes: u64,
}

/// Files in `config/` that belong to this player, not to the pack.
const PRIVATE_CONFIG_FILES: [&str; 1] = ["espectral-cosmetics.json"];

/// A file that may be referenced by link or bundled.
struct Candidate {
    /// Forward-slash path relative to the game dir (`mods/x.jar`).
    rel: String,
    abs: PathBuf,
}

fn dir_files(dir: &Path, rel_dir: &str, keep: impl Fn(&str) -> bool) -> Vec<Candidate> {
    let Ok(rd) = std::fs::read_dir(dir) else { return vec![] };
    let mut out: Vec<Candidate> = rd
        .filter_map(|e| e.ok())
        .filter(|e| e.metadata().map(|m| m.is_file()).unwrap_or(false))
        .filter_map(|e| {
            let name = e.file_name().to_string_lossy().into_owned();
            keep(&name).then(|| Candidate { rel: format!("{rel_dir}/{name}"), abs: e.path() })
        })
        .collect();
    out.sort_by(|a, b| a.rel.cmp(&b.rel));
    out
}

/// Every regular file under `dir`, as forward-slash paths below `rel_dir`.
/// Symlinks are not followed.
fn tree_files(dir: &Path, rel_dir: &str, out: &mut Vec<Candidate>) {
    let Ok(rd) = std::fs::read_dir(dir) else { return };
    let mut entries: Vec<_> = rd.filter_map(|e| e.ok()).collect();
    entries.sort_by_key(|e| e.file_name());
    for e in entries {
        let name = e.file_name().to_string_lossy().into_owned();
        let rel = format!("{rel_dir}/{name}");
        let Ok(ft) = e.file_type() else { continue };
        if ft.is_symlink() {
            continue;
        }
        if ft.is_dir() {
            tree_files(&e.path(), &rel, out);
        } else if ft.is_file() {
            out.push(Candidate { rel, abs: e.path() });
        }
    }
}

/// The `dependencies` object: Minecraft plus the loader build.
async fn dependencies(engine: &Engine, inst: &InstanceMeta) -> EngineResult<Map<String, Value>> {
    let mut deps = Map::new();
    deps.insert("minecraft".into(), Value::String(inst.version.clone()));
    let key = match inst.loader {
        Loader::Vanilla => return Ok(deps),
        Loader::Mako => {
            return Err(EngineError::conflict("MAKO_NO_MRPACK", "Mako Native cannot be exported as a Java modpack"))
        }
        Loader::Fabric => "fabric-loader",
        Loader::Forge => "forge",
        Loader::Neoforge => "neoforge",
    };
    let version = match inst.loader_version.clone().filter(|v| !v.is_empty()) {
        Some(v) => v,
        // A Fabric instance without a pinned build runs the newest stable
        // loader; the pack names that build.
        None if inst.loader == Loader::Fabric => {
            crate::resolver::get_fabric_loaders(engine, false).await.ok().and_then(|l| l.latest_stable).ok_or_else(
                || {
                    EngineError::api(
                        503,
                        "LOADER_VERSION_UNKNOWN",
                        "could not determine the Fabric loader version (no connection?)",
                    )
                },
            )?
        }
        None => {
            return Err(EngineError::conflict(
                "LOADER_VERSION_UNKNOWN",
                format!("instance '{}' has no loader version recorded", inst.name),
            ))
        }
    };
    deps.insert(key.into(), Value::String(version));
    Ok(deps)
}

/// The `files[]` entry for a file Modrinth knows by SHA-1, when its record
/// has a download on Modrinth's CDN for exactly these bytes.
fn linked_entry(rel: &str, sha1: &str, version: &Value) -> Option<Value> {
    let file = version
        .get("files")?
        .as_array()?
        .iter()
        .find(|f| f.pointer("/hashes/sha1").and_then(Value::as_str) == Some(sha1))?;
    let url = file.get("url").and_then(Value::as_str)?;
    let parsed = url::Url::parse(url).ok()?;
    if parsed.scheme() != "https" || parsed.host_str() != Some("cdn.modrinth.com") {
        return None;
    }
    let sha512 = file.pointer("/hashes/sha512").and_then(Value::as_str)?;
    let size = file.get("size").and_then(Value::as_u64)?;
    Some(json!({
        "path": rel,
        "hashes": { "sha1": sha1, "sha512": sha512 },
        "downloads": [url],
        "fileSize": size,
    }))
}

fn write_archive(dest: &Path, index: &Value, bundled: &[Candidate]) -> std::io::Result<u64> {
    let tmp = dest.with_extension("mrpack.part");
    let result = (|| -> std::io::Result<()> {
        let mut zip = zip::ZipWriter::new(std::fs::File::create(&tmp)?);
        let opts = zip::write::SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);
        zip.start_file("modrinth.index.json", opts).map_err(std::io::Error::other)?;
        zip.write_all(serde_json::to_string_pretty(index).unwrap_or_default().as_bytes())?;
        for c in bundled {
            zip.start_file(format!("overrides/{}", c.rel), opts.large_file(true)).map_err(std::io::Error::other)?;
            std::io::copy(&mut std::fs::File::open(&c.abs)?, &mut zip)?;
        }
        zip.finish().map_err(std::io::Error::other)?.sync_all()
    })();
    if let Err(e) = result {
        let _ = std::fs::remove_file(&tmp);
        return Err(e);
    }
    // Replace an existing file only once the new one is complete.
    if let Err(e) = std::fs::rename(&tmp, dest) {
        let _ = std::fs::remove_file(&tmp);
        return Err(e);
    }
    Ok(std::fs::metadata(dest).map(|m| m.len()).unwrap_or(0))
}

/// Write `instance` to `dest` as a `.mrpack`. An existing file at `dest` is
/// replaced only after the new archive is complete.
pub async fn export_mrpack(
    engine: &Engine,
    instance: &str,
    dest: &Path,
    options: &ExportMrpackOptions,
) -> EngineResult<ExportMrpackResult> {
    let inst = crate::instances::get_instance(engine, instance).await?;
    let game_dir = crate::instances::effective_game_dir(engine, &inst);
    let deps = dependencies(engine, &inst).await?;

    // Files that may be referenced by link: enabled mods, packs, shaders.
    let mut linkable = dir_files(&game_dir.join("mods"), "mods", |n| {
        n.to_ascii_lowercase().ends_with(".jar") && !crate::mods::is_brand_jar(n)
    });
    let is_zip = |n: &str| n.to_ascii_lowercase().ends_with(".zip");
    if options.resource_packs {
        linkable.extend(dir_files(&game_dir.join("resourcepacks"), "resourcepacks", is_zip));
    }
    if options.shaders {
        linkable.extend(dir_files(&game_dir.join("shaderpacks"), "shaderpacks", is_zip));
    }
    let mut hashes = Vec::with_capacity(linkable.len());
    for c in &linkable {
        hashes.push(crate::download::sha1_file(&c.abs).await?);
    }
    let known = crate::mods::cached_version_files(engine, &hashes).await;

    let mut files = Vec::new();
    let mut bundled = Vec::new();
    for (c, sha1) in linkable.into_iter().zip(&hashes) {
        match known.get(sha1).and_then(Option::as_ref).and_then(|v| linked_entry(&c.rel, sha1, v)) {
            Some(entry) => files.push(entry),
            None => bundled.push(c),
        }
    }

    // Files that always travel inside the archive.
    if options.config {
        let mut config = Vec::new();
        tree_files(&game_dir.join("config"), "config", &mut config);
        bundled.extend(
            config
                .into_iter()
                .filter(|c| !PRIVATE_CONFIG_FILES.iter().any(|p| c.rel.eq_ignore_ascii_case(&format!("config/{p}")))),
        );
    }
    for (wanted, name) in [(options.options, "options.txt"), (options.servers, "servers.dat")] {
        let abs = game_dir.join(name);
        if wanted && abs.is_file() {
            bundled.push(Candidate { rel: name.to_string(), abs });
        }
    }

    let version_id = options.version_id.clone().filter(|v| !v.trim().is_empty()).unwrap_or_else(|| "1.0.0".into());
    let index = json!({
        "formatVersion": 1,
        "game": "minecraft",
        "versionId": version_id,
        "name": inst.name,
        "dependencies": deps,
        "files": files,
    });
    let linked_files = files.len() as u32;
    let bundled_files = bundled.len() as u32;
    let out = dest.to_path_buf();
    let bytes = tokio::task::spawn_blocking(move || write_archive(&out, &index, &bundled))
        .await
        .unwrap_or_else(|e| Err(std::io::Error::other(e)))?;
    Ok(ExportMrpackResult { path: dest.to_string_lossy().into_owned(), linked_files, bundled_files, bytes })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::test_support::{temp_engine, MockRequest, MockResponse, MockServer};
    use std::io::Read;

    fn make_instance(e: &Engine, name: &str, loader: &str, loader_version: Value) -> PathBuf {
        let dir = e.paths().instance_dir(name);
        for sub in ["mods", "config/deep", "resourcepacks", "shaderpacks"] {
            std::fs::create_dir_all(dir.join(sub)).unwrap();
        }
        std::fs::write(
            e.paths().instance_json(name),
            json!({ "name": name, "version": "1.21.1", "loader": loader, "loader_version": loader_version })
                .to_string(),
        )
        .unwrap();
        dir
    }

    fn read_pack(path: &Path) -> (Value, Vec<String>, zip::ZipArchive<std::fs::File>) {
        let mut zip = zip::ZipArchive::new(std::fs::File::open(path).unwrap()).unwrap();
        let mut index = String::new();
        zip.by_name("modrinth.index.json").unwrap().read_to_string(&mut index).unwrap();
        let mut names: Vec<String> =
            (0..zip.len()).map(|i| zip.by_index(i).unwrap().name().unwrap().into_owned()).collect();
        names.sort();
        (serde_json::from_str(&index).unwrap(), names, zip)
    }

    #[tokio::test]
    async fn known_files_are_linked_the_rest_bundled_and_private_files_stay_home() {
        let (d, e) = temp_engine();
        let dir = make_instance(&e, "share", "fabric", json!("0.16.9"));
        std::fs::write(dir.join("mods/known.jar"), "known mod").unwrap();
        std::fs::write(dir.join("mods/local.jar"), "local mod").unwrap();
        std::fs::write(dir.join("mods/off.jar.disabled"), "disabled").unwrap();
        std::fs::write(dir.join("mods/espectral-menu-1.21.1-1.9.7.jar"), "brand").unwrap();
        std::fs::write(dir.join("mods/elsewhere.jar"), "hosted elsewhere").unwrap();
        std::fs::write(dir.join("resourcepacks/pack.zip"), "pack").unwrap();
        std::fs::write(dir.join("shaderpacks/shader.zip"), "shader").unwrap();
        std::fs::write(dir.join("config/deep/mod.toml"), "a = 1").unwrap();
        std::fs::write(dir.join("config/espectral-cosmetics.json"), "{\"grant\":\"SECRET\"}").unwrap();
        std::fs::write(dir.join("options.txt"), "fov:1.0").unwrap();
        std::fs::write(dir.join("servers.dat"), "srv").unwrap();

        let known = crate::download::sha1_hex(b"known mod");
        let elsewhere = crate::download::sha1_hex(b"hosted elsewhere");
        let by_hash = json!({
            known.clone(): { "files": [
                { "hashes": { "sha1": "other", "sha512": "x" }, "url": "https://cdn.modrinth.com/other.jar", "size": 1 },
                { "hashes": { "sha1": known, "sha512": "ab12" }, "url": "https://cdn.modrinth.com/data/P/known.jar", "size": 9 },
            ] },
            // a record whose download is not on Modrinth's CDN is not linked
            elsewhere.clone(): { "files": [
                { "hashes": { "sha1": elsewhere, "sha512": "cd" }, "url": "https://evil.example/elsewhere.jar", "size": 16 },
            ] },
        });
        let server = MockServer::start(move |req: &MockRequest| {
            if req.path == "/v2/version_files" && req.method == "POST" {
                return MockResponse::json(&by_hash);
            }
            MockResponse::status(404)
        })
        .await;
        e.update_content_settings(|s| s.modrinth_api = server.url("/v2"));

        let dest = d.path().join("share.mrpack");
        std::fs::write(&dest, "previous export").unwrap();
        let r = export_mrpack(&e, "share", &dest, &ExportMrpackOptions::default()).await.unwrap();
        assert_eq!((r.linked_files, r.bundled_files), (1, 5));
        assert_eq!(r.bytes, std::fs::metadata(&dest).unwrap().len());
        assert!(!dest.with_extension("mrpack.part").exists());

        let (index, names, mut zip) = read_pack(&dest);
        assert_eq!(index["formatVersion"], 1);
        assert_eq!(index["game"], "minecraft");
        assert_eq!(index["name"], "share");
        assert_eq!(index["versionId"], "1.0.0");
        assert_eq!(index["dependencies"], json!({ "minecraft": "1.21.1", "fabric-loader": "0.16.9" }));
        assert_eq!(
            index["files"],
            json!([{
                "path": "mods/known.jar",
                "hashes": { "sha1": crate::download::sha1_hex(b"known mod"), "sha512": "ab12" },
                "downloads": ["https://cdn.modrinth.com/data/P/known.jar"],
                "fileSize": 9,
            }])
        );
        assert_eq!(
            names,
            [
                "modrinth.index.json",
                "overrides/config/deep/mod.toml",
                "overrides/mods/elsewhere.jar",
                "overrides/mods/local.jar",
                "overrides/resourcepacks/pack.zip",
                "overrides/shaderpacks/shader.zip",
            ]
        );
        let mut body = String::new();
        zip.by_name("overrides/mods/local.jar").unwrap().read_to_string(&mut body).unwrap();
        assert_eq!(body, "local mod");

        // the launcher's own importer accepts what it wrote
        let parsed = crate::mrpack::parse_mrpack_index(&dest).unwrap();
        assert_eq!(parsed.name_str(), Some("share"));
        assert_eq!(parsed.files.len(), 1);

        // opt-in extras, opt-out packs
        let opts = ExportMrpackOptions {
            config: false,
            resource_packs: false,
            shaders: false,
            options: true,
            servers: true,
            version_id: Some("2.1".into()),
        };
        let r = export_mrpack(&e, "share", &dest, &opts).await.unwrap();
        assert_eq!((r.linked_files, r.bundled_files), (1, 4));
        let (index, names, _) = read_pack(&dest);
        assert_eq!(index["versionId"], "2.1");
        assert_eq!(
            names,
            [
                "modrinth.index.json",
                "overrides/mods/elsewhere.jar",
                "overrides/mods/local.jar",
                "overrides/options.txt",
                "overrides/servers.dat",
            ]
        );
    }

    #[tokio::test]
    async fn offline_export_bundles_everything_and_names_the_loader() {
        let (d, e) = temp_engine();
        e.update_content_settings(|s| {
            s.modrinth_api = "http://127.0.0.1:9/v2".into();
            s.modrinth_retry_backoff = std::time::Duration::from_millis(1);
        });
        let dir = make_instance(&e, "nf", "neoforge", json!("21.1.242"));
        std::fs::write(dir.join("mods/a.jar"), "a").unwrap();
        let dest = d.path().join("nf.mrpack");
        let r = export_mrpack(&e, "nf", &dest, &ExportMrpackOptions::default()).await.unwrap();
        assert_eq!((r.linked_files, r.bundled_files), (0, 1));
        let (index, names, _) = read_pack(&dest);
        assert_eq!(index["dependencies"], json!({ "minecraft": "1.21.1", "neoforge": "21.1.242" }));
        assert_eq!(index["files"], json!([]));
        assert_eq!(names, ["modrinth.index.json", "overrides/mods/a.jar"]);

        make_instance(&e, "van", "vanilla", Value::Null);
        let r = export_mrpack(&e, "van", &d.path().join("van.mrpack"), &ExportMrpackOptions::default()).await.unwrap();
        assert_eq!((r.linked_files, r.bundled_files), (0, 0));
        assert_eq!(read_pack(&d.path().join("van.mrpack")).0["dependencies"], json!({ "minecraft": "1.21.1" }));

        // a loader with no recorded build cannot be described
        make_instance(&e, "forge-none", "forge", Value::Null);
        let err = export_mrpack(&e, "forge-none", &d.path().join("x.mrpack"), &ExportMrpackOptions::default())
            .await
            .unwrap_err()
            .envelope();
        assert_eq!(err.code, "LOADER_VERSION_UNKNOWN");
        assert!(!d.path().join("x.mrpack").exists());
        assert_eq!(
            export_mrpack(&e, "ghost", &dest, &ExportMrpackOptions::default()).await.unwrap_err().envelope().status,
            404
        );
    }
}
