//! Backend-specific command builders & Mojang asset preparation for
//! **BeichenMC** (MIT) and **Calcite** (AGPL-3.0).
//!
//! Both backends run strictly as independent external child processes bound
//! exclusively to `127.0.0.1:<ephemeral_port>` with `max-players=1` and
//! `white-list=true` restricted to the launching player.

use std::net::TcpListener;
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use serde_json::json;
use tokio::io::{AsyncBufReadExt, BufReader};

use crate::engine::Engine;
use crate::error::{EngineError, EngineResult};

use super::registry::{beichen_vanilla_data_dir, calcite_game_jars_dir, BackendId};
use super::world_sync::{ClientDistances, WorldMeta};

/// Parameters required to materialize config files and spawn a local server.
#[derive(Debug, Clone)]
pub struct SpawnRequest {
    pub backend: BackendId,
    pub binary: PathBuf,
    pub mc_version: String,
    pub session_dir: PathBuf,
    pub saves_dir: PathBuf,
    pub world_id: String,
    pub world_dir: PathBuf,
    pub player_name: String,
    /// Canonical lowercase dashed UUID (`8-4-4-4-12`).
    pub player_uuid: String,
    pub online_mode: bool,
    pub world_meta: WorldMeta,
    pub distances: ClientDistances,
}

/// Ready-to-spawn child specification produced by a backend adapter.
#[derive(Debug, Clone)]
pub struct SpawnSpec {
    pub binary: PathBuf,
    pub args: Vec<String>,
    pub cwd: PathBuf,
    pub env: Vec<(String, String)>,
    pub port: u16,
    /// If Calcite creates `<saves_dir>/usercache.json` where none existed before, clean it on stop.
    pub cleanup_usercache: Option<PathBuf>,
    /// If Calcite downloads `<session>/versions/<mc>/server-<mc>.jar`, persist it back here on stop.
    pub cache_calcite_jar_dst: Option<PathBuf>,
    pub cache_calcite_jar_src: Option<PathBuf>,
}

/// Pick an unused ephemeral TCP port on `127.0.0.1`.
pub fn allocate_loopback_port() -> EngineResult<u16> {
    let listener = TcpListener::bind(("127.0.0.1", 0))
        .map_err(|e| EngineError::other(format!("failed to bind ephemeral loopback port: {e}")))?;
    let port = listener.local_addr()?.port();
    drop(listener);
    Ok(port)
}

/// True when `backend` still needs one-time Mojang server-jar extraction / download.
pub fn needs_asset_prepare(engine: &Engine, backend: BackendId, mc_version: &str) -> bool {
    match backend {
        BackendId::BeichenMc => !beichen_vanilla_data_dir(engine, mc_version).join("meta.json").is_file(),
        BackendId::Calcite => !calcite_cached_jar_path(engine, mc_version).is_file(),
    }
}

pub fn calcite_cached_jar_path(engine: &Engine, mc_version: &str) -> PathBuf {
    calcite_game_jars_dir(engine, mc_version).join("versions").join(mc_version).join(format!("server-{mc_version}.jar"))
}

/// One-time Mojang asset preparation (only runs when `needs_asset_prepare` is true).
/// For BeichenMC: invokes `beichenmc --extract --accept-eula --data-dir <shared>`
/// with `JAVA_HOME` pointed at Espectral's Temurin JDK 25.
/// For Calcite: creates the shared cache directory (Calcite downloads & verifies
/// Mojang's `server.jar` automatically on first boot and we persist it afterward).
pub async fn prepare_backend_assets<F>(
    engine: &Engine,
    backend: BackendId,
    binary: &Path,
    mc_version: &str,
    cancelled: &AtomicBool,
    mut on_progress: F,
) -> EngineResult<()>
where
    F: FnMut(u8, String) + Send,
{
    match backend {
        BackendId::BeichenMc => {
            let data_dir = beichen_vanilla_data_dir(engine, mc_version);
            if data_dir.join("meta.json").is_file() {
                return Ok(());
            }
            tokio::fs::create_dir_all(&data_dir).await?;

            // BeichenMC's `--extract` runs Mojang's official data generator via `JAVA_HOME/bin/java` + `javac`.
            let java_major = crate::runtimes::java_major_for_version_id(mc_version);
            let runtime = crate::runtimes::java_for_version(engine, java_major).await?;
            let java_exe = PathBuf::from(&runtime.path);
            let java_bin_dir = java_exe
                .parent()
                .ok_or_else(|| EngineError::other(format!("invalid Java binary path: {}", runtime.path)))?;
            let java_home = java_bin_dir
                .parent()
                .ok_or_else(|| EngineError::other(format!("invalid Java home path: {}", runtime.path)))?;

            let mut cmd = tokio::process::Command::new(binary);
            cmd.args(["--extract", "--accept-eula", "--data-dir"])
                .arg(&data_dir)
                .current_dir(&data_dir)
                .env("JAVA_HOME", java_home)
                .stdin(Stdio::null())
                .stdout(Stdio::piped())
                .stderr(Stdio::piped());

            // Prepend JDK bin dir to PATH as well so subtools resolve the exact same JDK.
            let existing_path = std::env::var_os("PATH").unwrap_or_default();
            let mut paths = vec![java_bin_dir.to_path_buf()];
            paths.extend(std::env::split_paths(&existing_path));
            if let Ok(joined) = std::env::join_paths(paths) {
                cmd.env("PATH", joined);
            }

            #[cfg(windows)]
            {
                const CREATE_NO_WINDOW: u32 = 0x0800_0000;
                cmd.creation_flags(CREATE_NO_WINDOW);
            }

            let mut child = cmd.spawn().map_err(|e| {
                EngineError::other(format!("failed to run BeichenMC --extract ({}): {e}", binary.display()))
            })?;

            let tail = Arc::new(Mutex::new(Vec::<String>::new()));
            let last_line = Arc::new(Mutex::new(Option::<String>::None));

            let spawn_reader = |stream: Box<dyn tokio::io::AsyncRead + Unpin + Send>,
                                tail_arc: Arc<Mutex<Vec<String>>>,
                                last_arc: Arc<Mutex<Option<String>>>| {
                tokio::spawn(async move {
                    let mut lines = BufReader::new(stream).lines();
                    while let Ok(Some(line)) = lines.next_line().await {
                        let trimmed = line.trim().to_string();
                        if trimmed.is_empty() {
                            continue;
                        }
                        tracing::debug!("[local-server:extract] {trimmed}");
                        {
                            let mut g = tail_arc.lock().unwrap_or_else(|p| p.into_inner());
                            g.push(trimmed.clone());
                            if g.len() > 24 {
                                let excess = g.len() - 24;
                                g.drain(0..excess);
                            }
                        }
                        *last_arc.lock().unwrap_or_else(|p| p.into_inner()) = Some(trimmed);
                    }
                });
            };

            if let Some(stdout) = child.stdout.take() {
                spawn_reader(Box::new(stdout), tail.clone(), last_line.clone());
            }
            if let Some(stderr) = child.stderr.take() {
                spawn_reader(Box::new(stderr), tail.clone(), last_line.clone());
            }

            let started = tokio::time::Instant::now();
            let mut ticker = tokio::time::interval(Duration::from_millis(500));
            let mut last_pct: u8 = 35;

            let status = loop {
                tokio::select! {
                    res = child.wait() => {
                        break res.map_err(|e| EngineError::other(format!("BeichenMC --extract wait failed: {e}")))?;
                    }
                    _ = ticker.tick() => {
                        if cancelled.load(Ordering::Relaxed) {
                            let _ = child.kill().await;
                            return Err(EngineError::other("cancelled"));
                        }
                        let elapsed = started.elapsed().as_secs();
                        // Advance smoothly 35% -> 53% over ~55s while extraction runs so the UI stays visibly alive.
                        let target_pct = (35u64 + (elapsed / 3).min(18)) as u8;
                        let latest = last_line.lock().unwrap_or_else(|p| p.into_inner()).clone();
                        let stage_msg = match latest.as_deref() {
                            Some(l) if l.to_ascii_lowercase().contains("download") => {
                                format!("Downloading official Minecraft {mc_version} server data for BeichenMC (one-time)...")
                            }
                            Some(l) if l.to_ascii_lowercase().contains("generat") || l.to_ascii_lowercase().contains("extract") => {
                                format!("Extracting Minecraft {mc_version} vanilla registries & worldgen (one-time, ~30-60s)...")
                            }
                            _ => format!("Preparing Minecraft {mc_version} vanilla data for BeichenMC (one-time, ~30-60s)..."),
                        };
                        if target_pct != last_pct || latest.is_some() {
                            last_pct = target_pct;
                            on_progress(target_pct, stage_msg);
                        }
                    }
                }
            };

            if !status.success() {
                let tail_text = {
                    let g = tail.lock().unwrap_or_else(|p| p.into_inner());
                    g.iter().rev().take(8).cloned().collect::<Vec<_>>().into_iter().rev().collect::<Vec<_>>().join("\n")
                };
                return Err(EngineError::other(format!(
                    "BeichenMC vanilla asset extraction failed ({status}):\n{tail_text}"
                )));
            }
            if !data_dir.join("meta.json").is_file() {
                return Err(EngineError::other("BeichenMC --extract finished without producing meta.json"));
            }
            Ok(())
        }
        BackendId::Calcite => {
            let shared = calcite_game_jars_dir(engine, mc_version).join("versions").join(mc_version);
            tokio::fs::create_dir_all(&shared).await?;
            Ok(())
        }
    }
}

/// Write backend config files into `req.session_dir` and build the [`SpawnSpec`].
pub fn build_spawn_spec(engine: &Engine, req: &SpawnRequest) -> EngineResult<SpawnSpec> {
    std::fs::create_dir_all(&req.session_dir)?;
    let port = allocate_loopback_port()?;

    // Common single-player whitelist: ONLY the launching player can join.
    let whitelist = json!([{
        "uuid": req.player_uuid,
        "name": req.player_name,
    }]);
    std::fs::write(req.session_dir.join("whitelist.json"), serde_json::to_string_pretty(&whitelist)?)?;

    match req.backend {
        BackendId::BeichenMc => build_beichen_spec(engine, req, port),
        BackendId::Calcite => build_calcite_spec(engine, req, port),
    }
}

fn props_escape_path(p: &Path) -> String {
    // Forward slashes work identically on Windows and POSIX and avoid Java `.properties` backslash escaping.
    p.to_string_lossy().replace('\\', "/")
}

fn toml_escape_path(p: &Path) -> String {
    p.to_string_lossy().replace('\\', "/")
}

fn build_beichen_spec(engine: &Engine, req: &SpawnRequest, port: u16) -> EngineResult<SpawnSpec> {
    let plugins_dir = req.session_dir.join("plugins");
    std::fs::create_dir_all(&plugins_dir)?;

    let ops_path = req.session_dir.join("ops.toml");
    if req.world_meta.allow_commands {
        let ops_toml = format!(
            "[[ops]]\nname = {:?}\nuuid = {:?}\nlevel = 4\nbypasses_player_limit = true\n",
            req.player_name, req.player_uuid
        );
        std::fs::write(&ops_path, ops_toml)?;
    } else {
        std::fs::write(&ops_path, "")?;
    }

    // BeichenMC `server.toml` carries ONLY BeichenMC-specific keys (vanilla keys moved to `server.properties`).
    let server_toml_path = req.session_dir.join("server.toml");
    let server_toml = format!(
        "ops_file = {:?}\nserver_root = {:?}\nplugins_dir = {:?}\n",
        toml_escape_path(&ops_path),
        toml_escape_path(&req.session_dir),
        toml_escape_path(&plugins_dir),
    );
    std::fs::write(&server_toml_path, server_toml)?;

    let props = format!(
        concat!(
            "# Managed by Espectral Client (local singleplayer session)\n",
            "server-ip=127.0.0.1\n",
            "server-port={port}\n",
            "online-mode={online}\n",
            "prevent-proxy-connections=false\n",
            "level-name={level_path}\n",
            "motd=Espectral Local Singleplayer\n",
            "max-players=1\n",
            "white-list=true\n",
            "enforce-whitelist=true\n",
            "view-distance={view_dist}\n",
            "simulation-distance={sim_dist}\n",
            "gamemode={gamemode}\n",
            "difficulty={difficulty}\n",
            "hardcore={hardcore}\n",
            "allow-flight=true\n",
            "spawn-protection=0\n",
            "max-tick-time=0\n",
            "enable-rcon=false\n",
        ),
        port = port,
        online = req.online_mode,
        level_path = props_escape_path(&req.world_dir),
        view_dist = req.distances.view_distance,
        sim_dist = req.distances.simulation_distance,
        gamemode = req.world_meta.gamemode,
        difficulty = req.world_meta.difficulty,
        hardcore = req.world_meta.hardcore,
    );
    std::fs::write(req.session_dir.join("server.properties"), props)?;

    let data_dir = beichen_vanilla_data_dir(engine, &req.mc_version);
    Ok(SpawnSpec {
        binary: req.binary.clone(),
        args: vec![
            "--accept-eula".into(),
            "--data-dir".into(),
            data_dir.to_string_lossy().into_owned(),
            server_toml_path.to_string_lossy().into_owned(),
            "nogui".into(),
        ],
        cwd: req.session_dir.clone(),
        env: vec![("BEICHEN_ACCEPT_EULA".into(), "1".into())],
        port,
        cleanup_usercache: None,
        cache_calcite_jar_dst: None,
        cache_calcite_jar_src: None,
    })
}

fn build_calcite_spec(engine: &Engine, req: &SpawnRequest, port: u16) -> EngineResult<SpawnSpec> {
    // Explicit EULA acceptance + telemetry explicitly off by default for user privacy.
    std::fs::write(
        req.session_dir.join("eula.txt"),
        concat!(
            "# Accepted via Espectral Client (https://aka.ms/MinecraftEULA)\n",
            "eula=true\n",
            "calcite-usage-stats=false\n",
            "calcite-crash-reports=false\n",
        ),
    )?;

    let ops_json = if req.world_meta.allow_commands {
        json!([{
            "uuid": req.player_uuid,
            "name": req.player_name,
            "level": 4,
            "bypassesPlayerLimit": true,
        }])
    } else {
        json!([])
    };
    std::fs::write(req.session_dir.join("ops.json"), serde_json::to_string_pretty(&ops_json)?)?;

    let props = format!(
        concat!(
            "# Managed by Espectral Client (local singleplayer session)\n",
            "server-ip=127.0.0.1\n",
            "server-port={port}\n",
            "online-mode={online}\n",
            "prevent-proxy-connections=false\n",
            "level-name={world_id}\n",
            "motd=Espectral Local Singleplayer\n",
            "max-players=1\n",
            "white-list=true\n",
            "enforce-whitelist=true\n",
            "view-distance={view_dist}\n",
            "simulation-distance={sim_dist}\n",
            "gamemode={gamemode}\n",
            "difficulty={difficulty}\n",
            "hardcore={hardcore}\n",
            "allow-flight=true\n",
            "spawn-protection=0\n",
            "max-tick-time=0\n",
            "enable-rcon=false\n",
            "enable-query=false\n",
        ),
        port = port,
        online = req.online_mode,
        world_id = req.world_id,
        view_dist = req.distances.view_distance,
        sim_dist = req.distances.simulation_distance,
        gamemode = req.world_meta.gamemode,
        difficulty = req.world_meta.difficulty,
        hardcore = req.world_meta.hardcore,
    );
    std::fs::write(req.session_dir.join("server.properties"), props)?;

    // Reuse cached Mojang server JAR if previously fetched by Calcite (hardlink -> fallback copy).
    let cached_jar = calcite_cached_jar_path(engine, &req.mc_version);
    let session_jar =
        req.session_dir.join("versions").join(&req.mc_version).join(format!("server-{}.jar", req.mc_version));
    if cached_jar.is_file() {
        if let Some(parent) = session_jar.parent() {
            std::fs::create_dir_all(parent)?;
        }
        if std::fs::hard_link(&cached_jar, &session_jar).is_err() {
            let _ = std::fs::copy(&cached_jar, &session_jar);
        }
    }

    // Track whether `<saves_dir>/usercache.json` already existed (Calcite writes it in `--universe`).
    let usercache_path = req.saves_dir.join("usercache.json");
    let cleanup_usercache = (!usercache_path.exists()).then_some(usercache_path);

    let pid_file = req.session_dir.join("server.pid");
    Ok(SpawnSpec {
        binary: req.binary.clone(),
        args: vec![
            "nogui".into(),
            "--port".into(),
            port.to_string(),
            "--universe".into(),
            req.saves_dir.to_string_lossy().into_owned(),
            "--world".into(),
            req.world_id.clone(),
            "--pidFile".into(),
            pid_file.to_string_lossy().into_owned(),
        ],
        cwd: req.session_dir.clone(),
        env: Vec::new(),
        port,
        cleanup_usercache,
        cache_calcite_jar_dst: Some(cached_jar),
        cache_calcite_jar_src: Some(session_jar),
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::test_support::temp_engine;

    #[test]
    fn builds_valid_beichen_and_calcite_configs() {
        let (d, e) = temp_engine();
        let saves = d.path().join("saves");
        let world = saves.join("Survival");
        std::fs::create_dir_all(&world).unwrap();

        let base_req = SpawnRequest {
            backend: BackendId::BeichenMc,
            binary: d.path().join("beichenmc.exe"),
            mc_version: "26.4".into(),
            session_dir: d.path().join("sess-bc"),
            saves_dir: saves.clone(),
            world_id: "Survival".into(),
            world_dir: world.clone(),
            player_name: "Steve".into(),
            player_uuid: "11111111-1111-1111-1111-111111111111".into(),
            online_mode: true,
            world_meta: WorldMeta { allow_commands: true, gamemode: "survival".into(), ..Default::default() },
            distances: ClientDistances { view_distance: 14, simulation_distance: 10 },
        };

        let bc = build_spawn_spec(&e, &base_req).unwrap();
        assert!(bc.port > 0);
        assert!(bc.args.iter().any(|a| a == "--accept-eula"));
        assert!(bc.args.iter().any(|a| a == "--data-dir"));
        let props = std::fs::read_to_string(base_req.session_dir.join("server.properties")).unwrap();
        assert!(props.contains("server-ip=127.0.0.1"));
        assert!(props.contains("online-mode=true"));
        assert!(props.contains("white-list=true"));
        assert!(props.contains("max-players=1"));
        let ops = std::fs::read_to_string(base_req.session_dir.join("ops.toml")).unwrap();
        assert!(ops.contains("[[ops]]") && ops.contains("Steve"));

        let ca_req = SpawnRequest {
            backend: BackendId::Calcite,
            binary: d.path().join("calcite-server.exe"),
            mc_version: "26.3".into(),
            session_dir: d.path().join("sess-ca"),
            ..base_req
        };
        let ca = build_spawn_spec(&e, &ca_req).unwrap();
        assert!(ca.args.iter().any(|a| a == "--universe"));
        assert!(ca.args.iter().any(|a| a == "--world"));
        let eula = std::fs::read_to_string(ca_req.session_dir.join("eula.txt")).unwrap();
        assert!(eula.contains("eula=true"));
        assert!(eula.contains("calcite-usage-stats=false"));
        assert!(eula.contains("calcite-crash-reports=false"));
        let ops_json: serde_json::Value =
            serde_json::from_str(&std::fs::read_to_string(ca_req.session_dir.join("ops.json")).unwrap()).unwrap();
        assert_eq!(ops_json[0]["name"], "Steve");
    }
}
