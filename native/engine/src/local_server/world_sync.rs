//! Singleplayer world data safety & vanilla parity helpers:
//! - Bidirectional `level.dat` (`Data.Player`) <-> `players/data/<uuid>.dat`
//!   (and legacy `playerdata/<uuid>.dat`) synchronization.
//! - World metadata extraction (`allowCommands`, `GameType`, `Difficulty`,
//!   `hardcore`, `LevelName`) + client `options.txt` view/simulation distances.
//! - Automatic pre-flight & pre-upgrade compressed `.zip` backups (LRU cap: 3).
//! - Client-only vs server-side Fabric mod inspection.
//! - `session.lock` contention check.

use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::time::UNIX_EPOCH;

use serde::{Deserialize, Serialize};
use zip::write::SimpleFileOptions;

use crate::engine::Engine;
use crate::error::{EngineError, EngineResult};
use crate::nbt::{self, FullTag};

use super::registry::{backups_dir, sanitize_tag, BackendId};

/// Sidecar written inside `<world>/.espectral-local-server.json` to track which
/// engine last ran the world so we know when Vanilla SP edited `level.dat` or
/// when a backend version upgrade requires a fresh backup.
pub const SIDECAR_NAME: &str = ".espectral-local-server.json";

/// Maximum automatic zip backups retained per world (oldest deleted first).
pub const MAX_BACKUPS_PER_WORLD: usize = 3;

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct WorldSidecar {
    pub last_engine: String,
    pub last_version: String,
    pub last_synced_at: i64,
    pub last_level_dat_mtime_ms: Option<i64>,
    pub last_player_dat_mtime_ms: Option<i64>,
}

/// Vanilla world properties parsed from `<world>/level.dat`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WorldMeta {
    pub level_name: String,
    pub allow_commands: bool,
    pub gamemode: String,
    pub difficulty: String,
    pub hardcore: bool,
    pub data_version: Option<i32>,
}

impl Default for WorldMeta {
    fn default() -> Self {
        WorldMeta {
            level_name: "world".into(),
            allow_commands: false,
            gamemode: "survival".into(),
            difficulty: "normal".into(),
            hardcore: false,
            data_version: None,
        }
    }
}

/// Client `options.txt` chunk distance settings.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ClientDistances {
    pub view_distance: i32,
    pub simulation_distance: i32,
}

impl Default for ClientDistances {
    fn default() -> Self {
        ClientDistances { view_distance: 12, simulation_distance: 12 }
    }
}

/// Format a 32-hex or dashed UUID as lowercase canonical dashed `8-4-4-4-12`.
pub fn dashed_uuid(raw: &str) -> Option<String> {
    let flat: String = raw.chars().filter(|c| c.is_ascii_hexdigit()).collect::<String>().to_ascii_lowercase();
    if flat.len() != 32 {
        return None;
    }
    Some(format!("{}-{}-{}-{}-{}", &flat[0..8], &flat[8..12], &flat[12..16], &flat[16..20], &flat[20..32]))
}

/// Compute Minecraft's offline v3 UUID (`UUID.nameUUIDFromBytes("OfflinePlayer:" + name)`),
/// dashed lowercase. Used when launching with an offline/local account.
pub fn offline_player_uuid(username: &str) -> String {
    use md5::{Digest, Md5};
    let mut hash = Md5::digest(format!("OfflinePlayer:{username}").as_bytes());
    hash[6] = (hash[6] & 0x0f) | 0x30; // version 3
    hash[8] = (hash[8] & 0x3f) | 0x80; // RFC 4122 variant
    let h = hex::encode(hash);
    format!("{}-{}-{}-{}-{}", &h[0..8], &h[8..12], &h[12..16], &h[16..20], &h[20..32])
}

/// True for Minecraft 26.x (`26.1`, `26.3`, `26.4`, `26w...`) which moved player
/// data from `<world>/playerdata/<uuid>.dat` to `<world>/players/data/<uuid>.dat`.
pub fn uses_26x_player_layout(mc_version: &str) -> bool {
    let trimmed = mc_version.trim();
    if trimmed.starts_with("26.") || trimmed.starts_with("26w") {
        return true;
    }
    trimmed.split('.').next().and_then(|major| major.parse::<u32>().ok()).is_some_and(|major| major >= 26)
}

/// Canonical player `.dat` path for `player_uuid` inside `world_dir`.
pub fn player_dat_path(world_dir: &Path, dashed_player_uuid: &str, is_26x: bool) -> PathBuf {
    if is_26x {
        world_dir.join("players").join("data").join(format!("{dashed_player_uuid}.dat"))
    } else {
        world_dir.join("playerdata").join(format!("{dashed_player_uuid}.dat"))
    }
}

/// Locate an existing player `.dat`, checking the preferred layout first and
/// falling back to the alternate layout (covers older migrated worlds).
pub fn find_existing_player_dat(world_dir: &Path, dashed_player_uuid: &str, is_26x: bool) -> Option<PathBuf> {
    let primary = player_dat_path(world_dir, dashed_player_uuid, is_26x);
    if primary.is_file() {
        return Some(primary);
    }
    let fallback = player_dat_path(world_dir, dashed_player_uuid, !is_26x);
    if fallback.is_file() {
        return Some(fallback);
    }
    None
}

fn file_mtime_ms(path: &Path) -> Option<i64> {
    let m = std::fs::metadata(path).ok()?.modified().ok()?;
    let d = m.duration_since(UNIX_EPOCH).ok()?;
    Some(d.as_millis() as i64)
}

pub fn read_sidecar(world_dir: &Path) -> Option<WorldSidecar> {
    let text = std::fs::read_to_string(world_dir.join(SIDECAR_NAME)).ok()?;
    serde_json::from_str(&text).ok()
}

pub fn write_sidecar(world_dir: &Path, sidecar: &WorldSidecar) -> EngineResult<()> {
    let v = serde_json::to_value(sidecar)?;
    crate::paths::write_json_atomic(&world_dir.join(SIDECAR_NAME), &v)?;
    Ok(())
}

/// Best-effort check whether `<world>/session.lock` is currently locked by
/// another process (e.g., Vanilla IntegratedServer or another local server).
pub fn is_session_locked(world_dir: &Path) -> bool {
    let lock_path = world_dir.join("session.lock");
    if !lock_path.exists() {
        return false;
    }
    #[cfg(windows)]
    {
        use std::os::windows::fs::OpenOptionsExt;
        // FILE_SHARE_NONE (0): fails with sharing violation if another process holds session.lock open.
        std::fs::OpenOptions::new().read(true).write(true).share_mode(0).open(&lock_path).is_err()
    }
    #[cfg(unix)]
    {
        use std::os::unix::io::AsRawFd;
        let Ok(file) = std::fs::OpenOptions::new().read(true).write(true).open(&lock_path) else {
            return false;
        };
        let mut fl: libc::flock = unsafe { std::mem::zeroed() };
        fl.l_type = libc::F_WRLCK as _;
        fl.l_whence = libc::SEEK_SET as _;
        fl.l_start = 0;
        fl.l_len = 0;
        // SAFETY: valid open fd and properly initialized flock struct.
        let rc = unsafe { libc::fcntl(file.as_raw_fd(), libc::F_GETLK, &mut fl) };
        rc == 0 && fl.l_type != (libc::F_UNLCK as libc::c_short)
    }
}

/// Parse a UUID stored in NBT as either an `IntArray[4]` (modern MC 1.16+/26.x
/// `singleplayer_uuid`) or a canonical hex/dashed string.
fn nbt_uuid(tag: &FullTag) -> Option<String> {
    match tag {
        FullTag::IntArray(words) if words.len() == 4 => {
            let hex_str =
                format!("{:08x}{:08x}{:08x}{:08x}", words[0] as u32, words[1] as u32, words[2] as u32, words[3] as u32);
            dashed_uuid(&hex_str)
        }
        FullTag::String(s) => dashed_uuid(s),
        _ => None,
    }
}

/// Parse vanilla metadata (`allowCommands`, `GameType`, `Difficulty`/`difficulty_settings`,
/// `hardcore`, `LevelName`) from `<world>/level.dat`. Returns sensible defaults if
/// `level.dat` is missing (brand-new world).
pub fn read_world_meta(world_dir: &Path) -> EngineResult<WorldMeta> {
    let level_dat = world_dir.join("level.dat");
    if !level_dat.is_file() {
        let name = world_dir.file_name().and_then(|s| s.to_str()).unwrap_or("world").to_string();
        return Ok(WorldMeta { level_name: name, ..Default::default() });
    }
    let (_root_name, root) = nbt::read_gzip_nbt(&level_dat)?;
    let Some(data) = root.get("Data").and_then(FullTag::as_compound) else {
        return Ok(WorldMeta::default());
    };
    let level_name = data
        .get("LevelName")
        .and_then(FullTag::as_str)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .unwrap_or_else(|| world_dir.file_name().and_then(|s| s.to_str()).unwrap_or("world").to_string());
    let allow_commands = data.get("allowCommands").and_then(FullTag::as_i64).unwrap_or(0) != 0;

    // MC 26.3+ moved Difficulty + hardcore into `Data.difficulty_settings.{difficulty, hardcore}`.
    let diff_settings = data.get("difficulty_settings").and_then(FullTag::as_compound);
    let hardcore = diff_settings
        .and_then(|ds| ds.get("hardcore"))
        .and_then(FullTag::as_i64)
        .or_else(|| data.get("hardcore").and_then(FullTag::as_i64))
        .unwrap_or(0)
        != 0;
    let gamemode = match data.get("GameType").and_then(FullTag::as_i64).unwrap_or(0) {
        1 => "creative",
        2 => "adventure",
        3 => "spectator",
        _ => "survival",
    }
    .to_string();
    let difficulty = diff_settings
        .and_then(|ds| ds.get("difficulty"))
        .and_then(FullTag::as_str)
        .and_then(|s| match s.to_ascii_lowercase().as_str() {
            "peaceful" => Some("peaceful"),
            "easy" => Some("easy"),
            "normal" => Some("normal"),
            "hard" => Some("hard"),
            _ => None,
        })
        .unwrap_or_else(|| match data.get("Difficulty").and_then(FullTag::as_i64).unwrap_or(2) {
            0 => "peaceful",
            1 => "easy",
            3 => "hard",
            _ => "normal",
        })
        .to_string();
    let data_version = data.get("DataVersion").and_then(FullTag::as_i64).map(|v| v as i32);
    Ok(WorldMeta { level_name, allow_commands, gamemode, difficulty, hardcore, data_version })
}

/// Read `renderDistance` and `simulationDistance` from `<game_dir>/options.txt`.
pub fn read_client_distances(game_dir: &Path) -> ClientDistances {
    let mut out = ClientDistances::default();
    let Ok(text) = std::fs::read_to_string(game_dir.join("options.txt")) else {
        return out;
    };
    for line in text.lines() {
        let Some((k, v)) = line.split_once(':') else { continue };
        match k.trim() {
            "renderDistance" => {
                if let Ok(n) = v.trim().parse::<i32>() {
                    out.view_distance = n.clamp(2, 32);
                }
            }
            "simulationDistance" => {
                if let Ok(n) = v.trim().parse::<i32>() {
                    out.simulation_distance = n.clamp(5, 32);
                }
            }
            _ => {}
        }
    }
    out
}

/// Pre-launch sync: copy `level.dat`'s `Data.Player` into `<world>/players/data/<uuid>.dat`
/// (or `playerdata/<uuid>.dat`) whenever Vanilla SP touched the world more recently
/// than the dedicated server player file (or the player `.dat` does not yet exist).
/// Returns `true` if a sync write occurred.
pub fn sync_sp_to_dedicated(world_dir: &Path, dashed_player_uuid: &str, is_26x: bool) -> EngineResult<bool> {
    let level_dat = world_dir.join("level.dat");
    if !level_dat.is_file() {
        return Ok(false);
    }
    let target = player_dat_path(world_dir, dashed_player_uuid, is_26x);
    let existing = find_existing_player_dat(world_dir, dashed_player_uuid, is_26x);
    let sidecar = read_sidecar(world_dir);
    let level_mtime = file_mtime_ms(&level_dat);
    let player_mtime = existing.as_deref().and_then(file_mtime_ms);

    // Decide whether `Data.Player` in `level.dat` is authoritative:
    // 1. No player `.dat` exists yet at all (first time opening SP world on a Rust server).
    // 2. Sidecar is absent or records Vanilla SP.
    // 3. `level.dat` was modified strictly after our last sync (meaning Vanilla SP opened it).
    let vanilla_edited = match (&sidecar, level_mtime) {
        (None, _) => true,
        (Some(sc), _) if sc.last_engine == "vanilla" => true,
        (Some(sc), Some(lm)) => sc.last_level_dat_mtime_ms.is_none_or(|prev| lm > prev + 1000),
        (Some(_), None) => false,
    };
    let should_export = existing.is_none()
        || vanilla_edited
        || match (level_mtime, player_mtime) {
            (Some(lm), Some(pm)) => lm > pm + 1000,
            _ => false,
        };

    if !should_export {
        // Still ensure 26.x primary file exists if only legacy `playerdata/` had it.
        if let Some(ref ex) = existing {
            if ex != &target {
                if let Some(parent) = target.parent() {
                    std::fs::create_dir_all(parent)?;
                }
                std::fs::copy(ex, &target)?;
                return Ok(true);
            }
        }
        return Ok(false);
    }

    let (_root_name, root) = nbt::read_gzip_nbt(&level_dat)?;
    let Some(data) = root.get("Data").and_then(FullTag::as_compound) else {
        return Ok(false);
    };

    // MC 26.3+ Singleplayer stores the player in `players/data/<singleplayer_uuid>.dat`
    // rather than embedding `Data.Player` inside `level.dat`.
    if let Some(sp_uuid) = data.get("singleplayer_uuid").and_then(nbt_uuid) {
        if sp_uuid == dashed_player_uuid {
            // Same UUID -> Vanilla SP and the local server share `players/data/<uuid>.dat` natively.
            if let Some(ref ex) = existing {
                if ex != &target {
                    if let Some(parent) = target.parent() {
                        std::fs::create_dir_all(parent)?;
                    }
                    std::fs::copy(ex, &target)?;
                    return Ok(true);
                }
            }
            return Ok(false);
        }
        // Offline / mismatched UUID: mirror SP player file -> dedicated server player file.
        if let Some(sp_file) = find_existing_player_dat(world_dir, &sp_uuid, is_26x) {
            let sp_mtime = file_mtime_ms(&sp_file);
            let sp_newer = existing.is_none()
                || vanilla_edited
                || match (sp_mtime, player_mtime) {
                    (Some(sm), Some(pm)) => sm > pm + 1000,
                    _ => false,
                };
            if sp_newer {
                let (_, sp_nbt) = nbt::read_gzip_nbt(&sp_file)?;
                nbt::write_gzip_nbt_atomic(&target, "", &sp_nbt, true)?;
                return Ok(true);
            }
        }
        return Ok(false);
    }

    let Some(player) = data.get("Player").and_then(FullTag::as_compound) else {
        return Ok(false);
    };

    nbt::write_gzip_nbt_atomic(&target, "", player, true)?;
    Ok(true)
}

/// Post-stop sync: mirror `<world>/players/data/<uuid>.dat` (or legacy `playerdata/`)
/// back to Vanilla SP so reopening the world keeps exact inventory, XP, ender chest,
/// position, and dimension:
/// - On MC 26.3+ worlds (`Data.singleplayer_uuid` present): mirrors to
///   `players/data/<singleplayer_uuid>.dat` if the UUIDs differ (without injecting a
///   legacy `Data.Player` tag into `level.dat`).
/// - On legacy worlds: writes `Data.Player` back into `level.dat`.
pub fn sync_dedicated_to_sp(
    world_dir: &Path,
    dashed_player_uuid: &str,
    is_26x: bool,
    backend: BackendId,
    backend_version: &str,
) -> EngineResult<bool> {
    let level_dat = world_dir.join("level.dat");
    let Some(player_path) = find_existing_player_dat(world_dir, dashed_player_uuid, is_26x) else {
        return Ok(false);
    };
    if !level_dat.is_file() {
        return Ok(false);
    }

    let (_pname, player_root) = nbt::read_gzip_nbt(&player_path)?;
    let (root_name, mut level_root) = nbt::read_gzip_nbt(&level_dat)?;
    let Some(data) = level_root.get_mut("Data").and_then(FullTag::as_compound_mut) else {
        return Ok(false);
    };

    if let Some(sp_uuid) = data.get("singleplayer_uuid").and_then(nbt_uuid) {
        if sp_uuid != dashed_player_uuid {
            let sp_target = player_dat_path(world_dir, &sp_uuid, is_26x);
            nbt::write_gzip_nbt_atomic(&sp_target, "", &player_root, true)?;
        }
    } else {
        data.insert("Player".into(), FullTag::Compound(player_root));
        nbt::write_gzip_nbt_atomic(&level_dat, &root_name, &level_root, true)?;
    }

    let sidecar = WorldSidecar {
        last_engine: backend.as_str().into(),
        last_version: backend_version.to_string(),
        last_synced_at: crate::platform::now_ms(),
        last_level_dat_mtime_ms: file_mtime_ms(&level_dat),
        last_player_dat_mtime_ms: file_mtime_ms(&player_path),
    };
    write_sidecar(world_dir, &sidecar)?;
    Ok(true)
}

/// True when a pre-flight / pre-upgrade backup should run for `(world_dir, backend, version)`.
pub fn needs_backup(world_dir: &Path, backend: BackendId, backend_version: &str) -> bool {
    if !world_dir.join("level.dat").is_file() {
        return false; // brand-new empty folder has nothing to lose
    }
    match read_sidecar(world_dir) {
        None => true,
        Some(sc) => sc.last_engine != backend.as_str() || sc.last_version != backend_version,
    }
}

/// Create a compressed zip snapshot of `world_dir` under
/// `<data>/runtimes/local-servers/backups/<instance>/<world_id>/` and prune old
/// snapshots past [`MAX_BACKUPS_PER_WORLD`]. Runs blocking I/O off the async runtime.
pub async fn backup_world_zip(
    engine: &Engine,
    instance: &str,
    world_id: &str,
    world_dir: &Path,
    backend: BackendId,
    backend_version: &str,
) -> EngineResult<PathBuf> {
    let dest_dir = backups_dir(engine).join(sanitize_tag(instance)).join(sanitize_tag(world_id));
    let ts = chrono::Utc::now().format("%Y%m%d-%H%M%S");
    let filename = format!("{ts}-pre-{}-{}.zip", backend.as_str(), sanitize_tag(backend_version));
    let zip_path = dest_dir.join(filename);
    let src = world_dir.to_path_buf();
    let dst = zip_path.clone();

    tokio::task::spawn_blocking(move || create_world_zip_blocking(&src, &dst, &dest_dir))
        .await
        .map_err(|e| EngineError::other(format!("backup task failed: {e}")))??;

    Ok(zip_path)
}

fn create_world_zip_blocking(world_dir: &Path, zip_path: &Path, backups_folder: &Path) -> EngineResult<()> {
    std::fs::create_dir_all(backups_folder)?;
    let tmp = zip_path.with_extension("zip.part");
    let file = std::fs::File::create(&tmp)?;
    let mut zip = zip::ZipWriter::new(file);
    let opts = SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);

    let mut stack = vec![world_dir.to_path_buf()];
    let mut buf = vec![0u8; 64 * 1024];
    while let Some(dir) = stack.pop() {
        let Ok(rd) = std::fs::read_dir(&dir) else { continue };
        for entry in rd.flatten() {
            let p = entry.path();
            let name = entry.file_name();
            if name == "session.lock" {
                continue;
            }
            let Ok(ft) = entry.file_type() else { continue };
            if ft.is_symlink() {
                continue;
            }
            if ft.is_dir() {
                stack.push(p);
                continue;
            }
            if !ft.is_file() {
                continue;
            }
            let Ok(rel) = p.strip_prefix(world_dir) else { continue };
            let rel_str = rel.to_string_lossy().replace('\\', "/");
            zip.start_file(rel_str, opts).map_err(|e| EngineError::other(format!("zip backup error: {e}")))?;
            let mut src_f = std::fs::File::open(&p)?;
            loop {
                let n = src_f.read(&mut buf)?;
                if n == 0 {
                    break;
                }
                zip.write_all(&buf[..n])?;
            }
        }
    }
    zip.finish().map_err(|e| EngineError::other(format!("zip backup finish error: {e}")))?;
    if let Err(e) = std::fs::rename(&tmp, zip_path) {
        let _ = std::fs::remove_file(&tmp);
        return Err(e.into());
    }
    prune_old_backups(backups_folder, MAX_BACKUPS_PER_WORLD);
    Ok(())
}

fn prune_old_backups(backups_folder: &Path, keep: usize) {
    let Ok(rd) = std::fs::read_dir(backups_folder) else { return };
    let mut zips: Vec<(String, PathBuf)> = rd
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.extension().and_then(|s| s.to_str()) == Some("zip"))
        .map(|p| (p.file_name().unwrap_or_default().to_string_lossy().into_owned(), p))
        .collect();
    // Filename starts with YYYYMMDD-HHMMSS so lexicographic sort == chronological order.
    zips.sort_by(|a, b| a.0.cmp(&b.0));
    while zips.len() > keep {
        let (_, oldest) = zips.remove(0);
        let _ = std::fs::remove_file(oldest);
    }
}

/// Harmless library/client-side mod IDs that declare `"environment": "*"` in
/// `fabric.mod.json` even though they don't add server-side gameplay mechanics.
const IGNORED_UNIVERSAL_MOD_IDS: &[&str] = &[
    "fabric-api",
    "fabric",
    "fabricloader",
    "minecraft",
    "java",
    "espectral-menu",
    "modmenu",
    "cloth-config",
    "cloth-config2",
    "yet_another_config_lib_v3",
    "placeholder-api",
    "sodium",
    "iris",
    "immediatelyfast",
    "entityculling",
    "ferritecore",
    "reeses-sodium-options",
    "sodium-extra",
    "zoomify",
    "replaymod",
];

/// Scan `<game_dir>/mods/*.jar` for Fabric mods whose `fabric.mod.json`
/// declares `"environment": "*"` or `"server"` (excluding harmless APIs/libs),
/// returning display names for a concise warning in `LocalServerConnectingScreen`.
pub fn scan_server_side_mods(game_dir: &Path) -> Vec<String> {
    let mods_dir = game_dir.join("mods");
    let Ok(rd) = std::fs::read_dir(&mods_dir) else { return vec![] };
    let mut found = Vec::new();
    for entry in rd.flatten() {
        let path = entry.path();
        if path.extension().and_then(|s| s.to_str()).map(|s| s.eq_ignore_ascii_case("jar")) != Some(true) {
            continue;
        }
        let Ok(file) = std::fs::File::open(&path) else { continue };
        let Ok(mut zip) = zip::ZipArchive::new(file) else { continue };
        let Ok(mut fmj) = zip.by_name("fabric.mod.json") else { continue };
        let mut text = String::new();
        if fmj.read_to_string(&mut text).is_err() {
            continue;
        }
        let Ok(v) = serde_json::from_str::<serde_json::Value>(&text) else { continue };
        let env = v.get("environment").and_then(serde_json::Value::as_str).unwrap_or("*");
        if env.eq_ignore_ascii_case("client") {
            continue;
        }
        let id = v.get("id").and_then(serde_json::Value::as_str).unwrap_or("");
        if id.is_empty() || id.starts_with("fabric-") || IGNORED_UNIVERSAL_MOD_IDS.contains(&id) {
            continue;
        }
        let name = v.get("name").and_then(serde_json::Value::as_str).filter(|s| !s.is_empty()).unwrap_or(id);
        found.push(name.to_string());
    }
    found.sort();
    found.dedup();
    found
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::nbt::{FullTag, TAG_DOUBLE};
    use crate::test_support::temp_engine;
    use indexmap::IndexMap;

    fn write_sample_level(world: &Path, xp: i32, allow_commands: bool) {
        let mut player = IndexMap::new();
        player.insert("XpLevel".into(), FullTag::Int(xp));
        player.insert(
            "Pos".into(),
            FullTag::List {
                elem_type: TAG_DOUBLE,
                items: vec![FullTag::Double(1.0), FullTag::Double(64.0), FullTag::Double(2.0)],
            },
        );
        let mut data = IndexMap::new();
        data.insert("LevelName".into(), FullTag::String("Test World".into()));
        data.insert("allowCommands".into(), FullTag::Byte(i8::from(allow_commands)));
        data.insert("GameType".into(), FullTag::Int(1));
        data.insert("Difficulty".into(), FullTag::Byte(3));
        data.insert("hardcore".into(), FullTag::Byte(0));
        data.insert("Player".into(), FullTag::Compound(player));
        let mut root = IndexMap::new();
        root.insert("Data".into(), FullTag::Compound(data));
        nbt::write_gzip_nbt_atomic(&world.join("level.dat"), "", &root, false).unwrap();
    }

    #[test]
    fn round_trip_player_nbt_between_sp_and_dedicated() {
        let dir = tempfile::tempdir().unwrap();
        let world = dir.path().join("MyWorld");
        std::fs::create_dir_all(&world).unwrap();
        let uuid = dashed_uuid("11111111222233334444555566667777").unwrap();
        assert_eq!(uuid, "11111111-2222-3333-4444-555566667777");

        write_sample_level(&world, 7, true);
        let meta = read_world_meta(&world).unwrap();
        assert_eq!(meta.level_name, "Test World");
        assert!(meta.allow_commands);
        assert_eq!(meta.gamemode, "creative");
        assert_eq!(meta.difficulty, "hard");

        // Export SP Data.Player -> players/data/<uuid>.dat
        assert!(sync_sp_to_dedicated(&world, &uuid, true).unwrap());
        let pdat = player_dat_path(&world, &uuid, true);
        assert!(pdat.is_file());
        let (_, mut pmap) = nbt::read_gzip_nbt(&pdat).unwrap();
        assert_eq!(pmap.get("XpLevel"), Some(&FullTag::Int(7)));

        // Simulate Rust server modifying player XP to 99 and saving.
        pmap.insert("XpLevel".into(), FullTag::Int(99));
        nbt::write_gzip_nbt_atomic(&pdat, "", &pmap, false).unwrap();

        // Sync back dedicated -> SP level.dat
        assert!(sync_dedicated_to_sp(&world, &uuid, true, BackendId::BeichenMc, "v0.3.0").unwrap());
        let (_, lvl) = nbt::read_gzip_nbt(&world.join("level.dat")).unwrap();
        let xp = lvl["Data"].as_compound().unwrap()["Player"].as_compound().unwrap().get("XpLevel");
        assert_eq!(xp, Some(&FullTag::Int(99)));
        assert!(!needs_backup(&world, BackendId::BeichenMc, "v0.3.0"));
        assert!(needs_backup(&world, BackendId::BeichenMc, "v0.3.1"));
        assert!(needs_backup(&world, BackendId::Calcite, "beta-3"));
    }

    #[tokio::test]
    async fn backup_creates_zip_and_enforces_lru_cap() {
        let (_d, e) = temp_engine();
        let world_dir = tempfile::tempdir().unwrap();
        write_sample_level(world_dir.path(), 5, false);
        std::fs::write(world_dir.path().join("session.lock"), b"lock").unwrap();

        for i in 0..5 {
            let z =
                backup_world_zip(&e, "inst", "MyWorld", world_dir.path(), BackendId::BeichenMc, &format!("v0.3.{i}"))
                    .await
                    .unwrap();
            assert!(z.is_file());
            // Ensure distinct filenames even within same second via sleep or different tags
            let f = std::fs::File::open(&z).unwrap();
            let mut ar = zip::ZipArchive::new(f).unwrap();
            assert!(ar.by_name("level.dat").is_ok());
            assert!(ar.by_name("session.lock").is_err(), "session.lock must not be archived");
        }
        let bdir = backups_dir(&e).join("inst").join("MyWorld");
        let count = std::fs::read_dir(&bdir)
            .unwrap()
            .flatten()
            .filter(|p| p.path().extension().and_then(|s| s.to_str()) == Some("zip"))
            .count();
        assert_eq!(count, MAX_BACKUPS_PER_WORLD);
    }

    #[test]
    fn offline_uuid_matches_vanilla_v3_algorithm() {
        // Known vanilla OfflinePlayer:Notch v3 UUID
        assert_eq!(offline_player_uuid("Notch"), "b50ad385-829d-3141-a216-7e7d7539ba7f");
    }

    #[test]
    fn client_distances_and_mod_scanner_work() {
        let dir = tempfile::tempdir().unwrap();
        std::fs::write(dir.path().join("options.txt"), "renderDistance:18\nsimulationDistance:10\n").unwrap();
        let d = read_client_distances(dir.path());
        assert_eq!((d.view_distance, d.simulation_distance), (18, 10));

        let mods = dir.path().join("mods");
        std::fs::create_dir_all(&mods).unwrap();
        let write_jar = |name: &str, json: &str| {
            let f = std::fs::File::create(mods.join(name)).unwrap();
            let mut z = zip::ZipWriter::new(f);
            z.start_file("fabric.mod.json", SimpleFileOptions::default()).unwrap();
            z.write_all(json.as_bytes()).unwrap();
            z.finish().unwrap();
        };
        write_jar("sodium.jar", r#"{"id":"sodium","name":"Sodium","environment":"client"}"#);
        write_jar("create.jar", r#"{"id":"create","name":"Create","environment":"*"}"#);
        write_jar("carpet.jar", r#"{"id":"carpet","name":"Carpet Mod","environment":"server"}"#);
        let warns = scan_server_side_mods(dir.path());
        assert_eq!(warns, vec!["Carpet Mod".to_string(), "Create".to_string()]);
    }

    #[test]
    fn mc263_difficulty_settings_and_singleplayer_uuid_sync() {
        let dir = tempfile::tempdir().unwrap();
        let world = dir.path().join("World263");
        std::fs::create_dir_all(&world).unwrap();

        let sp_uuid = "11111111-2222-3333-4444-555566667777";
        let offline_uuid = offline_player_uuid("Alex");

        // Write a real MC 26.3+ style level.dat (difficulty_settings + singleplayer_uuid, no Data.Player).
        let mut diff_settings = IndexMap::new();
        diff_settings.insert("difficulty".into(), FullTag::String("hard".into()));
        diff_settings.insert("hardcore".into(), FullTag::Byte(1));
        let mut data = IndexMap::new();
        data.insert("LevelName".into(), FullTag::String("Hardcore 26.3".into()));
        data.insert("allowCommands".into(), FullTag::Byte(0));
        data.insert("GameType".into(), FullTag::Int(0));
        data.insert("difficulty_settings".into(), FullTag::Compound(diff_settings));
        data.insert(
            "singleplayer_uuid".into(),
            FullTag::IntArray(vec![
                0x1111_1111_u32 as i32,
                0x2222_3333_u32 as i32,
                0x4444_5555_u32 as i32,
                0x6666_7777_u32 as i32,
            ]),
        );
        let mut root = IndexMap::new();
        root.insert("Data".into(), FullTag::Compound(data));
        nbt::write_gzip_nbt_atomic(&world.join("level.dat"), "", &root, false).unwrap();

        let meta = read_world_meta(&world).unwrap();
        assert_eq!(meta.difficulty, "hard");
        assert!(meta.hardcore);
        assert!(!meta.allow_commands);

        // Seed Vanilla 26.3 SP player file at players/data/<sp_uuid>.dat
        let sp_file = player_dat_path(&world, sp_uuid, true);
        let mut p = IndexMap::new();
        p.insert("XpLevel".into(), FullTag::Int(21));
        nbt::write_gzip_nbt_atomic(&sp_file, "", &p, false).unwrap();

        // Pre-launch mirrors sp_uuid -> offline_uuid
        assert!(sync_sp_to_dedicated(&world, &offline_uuid, true).unwrap());
        let off_file = player_dat_path(&world, &offline_uuid, true);
        let (_, mut off_map) = nbt::read_gzip_nbt(&off_file).unwrap();
        assert_eq!(off_map.get("XpLevel"), Some(&FullTag::Int(21)));

        // Dedicated server updates XP to 42 -> post-stop mirrors back to sp_uuid without injecting Data.Player
        off_map.insert("XpLevel".into(), FullTag::Int(42));
        nbt::write_gzip_nbt_atomic(&off_file, "", &off_map, false).unwrap();
        assert!(sync_dedicated_to_sp(&world, &offline_uuid, true, BackendId::BeichenMc, "v0.2.4").unwrap());

        let (_, sp_after) = nbt::read_gzip_nbt(&sp_file).unwrap();
        assert_eq!(sp_after.get("XpLevel"), Some(&FullTag::Int(42)));
        let (_, lvl_after) = nbt::read_gzip_nbt(&world.join("level.dat")).unwrap();
        assert!(
            lvl_after["Data"].as_compound().unwrap().get("Player").is_none(),
            "MC 26.3+ level.dat must not gain a legacy Data.Player tag"
        );
    }
}
