//! Mako is a native game process. Only Mojang's assets and the launch
//! lifecycle are shared with the Java path.
use std::path::Path;

use crate::launch::{self, LaunchAccountInput, ResolveLaunchOptions};
use crate::types::{InstanceMeta, LaunchAccount, LaunchMode, Loader, ResolvedLaunch, ResolvedVersionRef};
use crate::{Engine, EngineError, EngineResult};

#[cfg(any(target_os = "linux", windows))]
mod runtime;

pub(crate) fn supported(version: &str) -> bool {
    version == "1.8.9" && cfg!(all(target_arch = "x86_64", any(target_os = "linux", windows)))
}

pub(crate) fn validate(loader: Loader, version: &str) -> EngineResult<()> {
    if loader == Loader::Mako && !supported(version) {
        return Err(EngineError::conflict(
            "MAKO_UNAVAILABLE",
            "Mako Native requires Minecraft 1.8.9 on x64 Linux or Windows",
        ));
    }
    Ok(())
}

pub(crate) fn account_required() -> EngineError {
    EngineError::conflict(
        "MAKO_ACCOUNT_REQUIRED",
        "Sign in with a Microsoft account that owns Minecraft Java Edition to play Mako Native",
    )
}

pub(crate) fn check_options(agent: bool, join: Option<&crate::agent::JoinOption>, window: bool) -> EngineResult<()> {
    if agent || window || join.is_some_and(|j| j.world.is_some()) {
        return Err(EngineError::bad_request(
            "MAKO_UNSUPPORTED_OPTION",
            "Mako Native supports normal play and server joins only",
        ));
    }
    Ok(())
}

pub(crate) async fn resolve(
    engine: &Engine,
    instance: &InstanceMeta,
    opts: ResolveLaunchOptions,
) -> EngineResult<ResolvedLaunch> {
    validate(instance.loader, &instance.version)?;
    check_options(opts.agent, opts.join.as_ref(), opts.window.is_some())?;
    if opts.mode == LaunchMode::Train {
        return Err(EngineError::bad_request("AOT_UNAVAILABLE", "Mako Native does not use Java"));
    }
    // A preview never refreshes an account or downloads the game.
    let account = match opts.account {
        Some(LaunchAccountInput::Resolved(a)) => a,
        Some(LaunchAccountInput::Stored(a)) if opts.dry_run => {
            LaunchAccount { username: a.username, uuid: a.uuid, ..launch::default_account() }
        }
        _ if opts.dry_run => launch::pick_account(engine),
        Some(LaunchAccountInput::Stored(a)) => launch::resolve_account_for(engine, Some(&a)).await.0,
        None => launch::resolve_account(engine, None).await.0,
    };
    let mut warnings = Vec::new();
    if !opts.dry_run && (account.user_type != "msa" || account.access_token.is_empty() || account.access_token == "0") {
        return Err(account_required());
    }
    let (game_dir, natives_dir) =
        launch::select_game_dir(engine, instance, Some(&account), opts.dry_run, Some(&mut warnings));
    let json = if opts.dry_run {
        std::fs::read(game_dir.join("versions/1.8.9/1.8.9.json"))
            .ok()
            .and_then(|bytes| serde_json::from_slice(&bytes).ok())
            .unwrap_or_default()
    } else {
        let progress = |line: &str| {
            if let Some(send) = &opts.on_progress {
                send(line);
            }
        };
        progress("[espectral] Minecraft 1.8.9 assets…");
        let json = crate::resolver::get_version_json(engine, &instance.version).await?;
        crate::resolver::install_libraries(engine, instance, &json, Default::default()).await?;
        crate::resolver::install_assets_with(engine, instance, &json, opts.force_verify).await?;
        let paths = engine.paths().clone();
        let dest = game_dir.clone();
        tokio::task::spawn_blocking(move || stage_game_files(&paths, &dest, opts.force_verify))
            .await
            .map_err(std::io::Error::other)??;
        #[cfg(any(target_os = "linux", windows))]
        runtime::ensure(engine, &progress).await?;
        seed_options(&game_dir.join("mako"), crate::platform::total_memory_bytes())?;
        json
    };

    Ok(ResolvedLaunch {
        version: ResolvedVersionRef {
            id: instance.version.clone(),
            main_class: String::new(),
            asset_index_id: Some("1.8".into()),
            json,
        },
        account,
        game_dir,
        natives_dir,
        assets_dir: engine.paths().assets_dir(),
        mode: opts.mode,
        join: opts.join,
        warnings,
        java: Default::default(),
        loader: None,
        fabric_profile: None,
        classpath: Vec::new(),
        memory_mb: 0,
        bridge_token: None,
        aot_key: String::new(),
        aot_cache_path: Default::default(),
        aot_cache_exists: false,
        aot_cache_stale: false,
        aot_available: false,
        agent: false,
        window: None,
        ffmpeg_path: None,
    })
}

// Mako also writes screenshots and reads resource packs under MAKO_MINECRAFT_DIR.
// Give it the instance directory, sharing immutable Mojang files by hard link
// where possible (an external game folder may be on another volume).
fn stage_game_files(paths: &crate::paths::Paths, dir: &Path, verify: bool) -> EngineResult<()> {
    let stage = |src: &Path, dest: &Path| -> std::io::Result<()> {
        if src == dest {
            return Ok(());
        }
        if let Ok(meta) = dest.metadata() {
            if !verify && meta.len() == src.metadata()?.len() {
                return Ok(());
            }
        }
        let parent = dest.parent().expect("game file directory");
        std::fs::create_dir_all(parent)?;
        if std::fs::hard_link(src, dest).is_err() {
            let mut tmp = tempfile::NamedTempFile::new_in(parent)?;
            std::io::copy(&mut std::fs::File::open(src)?, &mut tmp)?;
            tmp.persist(dest).map_err(|e| e.error)?;
        }
        Ok(())
    };
    let local = crate::paths::Paths::new(dir);
    stage(&paths.versions_dir().join("1.8.9.json"), &local.version_json("1.8.9"))?;
    stage(&paths.client_jar("1.8.9"), &local.client_jar("1.8.9"))?;
    let index = paths.asset_index("1.8");
    stage(&index, &local.asset_index("1.8"))?;
    let data: serde_json::Value = serde_json::from_slice(&std::fs::read(index)?)?;
    let objects = data["objects"].as_object().ok_or_else(|| EngineError::other("Missing 1.8 assets"))?;
    for object in objects.values() {
        let hash = object["hash"].as_str().unwrap_or_default();
        if hash.len() != 40 || !hash.bytes().all(|b| b.is_ascii_hexdigit()) {
            return Err(EngineError::other("Invalid 1.8 asset hash"));
        }
        let rel = Path::new("objects").join(&hash[..2]).join(hash);
        stage(&paths.assets_dir().join(&rel), &local.assets_dir().join(&rel))?;
    }
    Ok(())
}

pub(crate) fn argv(engine: &Engine, resolved: &ResolvedLaunch) -> Vec<String> {
    #[cfg(any(target_os = "linux", windows))]
    let binary = runtime::executable(engine).to_string_lossy().into_owned();
    #[cfg(not(any(target_os = "linux", windows)))]
    let binary = String::new();
    let mut args = vec![
        binary,
        "--game-version".into(),
        "1.8.9".into(),
        "--session-from-stdin".into(),
        "--no-crash-reports".into(),
        // Mako reads MAKO_MINECRAFT_DIR and ignores launcher-specific flags.
        // live_sessions needs the directory in argv to re-adopt a detached game.
        format!("--espectral-game-dir={}", resolved.game_dir.display()),
    ];
    if let Some(server) = resolved.join.as_ref().and_then(|j| j.server.as_ref()) {
        args.extend(["--connect".into(), server.clone()]);
    }
    args
}

// The release build expects one JSON line on stdin. Never put this in
// arguments, the environment, a launch preview or a persisted session.
pub(crate) fn handoff(account: &LaunchAccount) -> EngineResult<Vec<u8>> {
    let uuid = crate::identity::normalize_uuid(&account.uuid).ok_or_else(account_required)?;
    let mut line = serde_json::to_vec(&serde_json::json!({
        "name": account.username, "uuid": uuid, "access_token": account.access_token
    }))?;
    line.push(b'\n');
    Ok(line)
}

// Defaults only. Mako saves the player's changes back to this file.
fn seed_options(dir: &Path, total: u64) -> std::io::Result<()> {
    use std::io::Write;
    const MIB: u64 = 1024 * 1024;
    std::fs::create_dir_all(dir)?;
    let path = dir.join("options.txt");
    if total == 0 || total > 8704 * MIB || path.exists() {
        return Ok(());
    }
    let cache = if total <= 4096 * MIB { 0 } else { 128 };
    let mut tmp = tempfile::NamedTempFile::new_in(dir)?;
    writeln!(tmp, "makoChunkCacheMiB:{cache}\nmaxFps:60\nenableVsync:true")?;
    match tmp.persist_noclobber(path) {
        Ok(_) => Ok(()),
        Err(e) if e.error.kind() == std::io::ErrorKind::AlreadyExists => Ok(()),
        Err(e) => Err(e.error),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    // Run on each release bump to catch changes in release packaging or Mojang's layout.
    #[cfg(all(target_arch = "x86_64", any(target_os = "linux", windows)))]
    #[tokio::test]
    #[ignore = "downloads the pinned Mako release and Minecraft 1.8.9 assets"]
    async fn live_mako_release_and_assets() {
        let root = tempfile::tempdir().unwrap();
        let engine = Engine::new(crate::EngineOptions {
            data_dir: Some(root.path().to_owned()),
            run_onboarding: false,
            start_background_tasks: false,
            ..Default::default()
        })
        .unwrap();
        runtime::ensure(&engine, &|_| {}).await.unwrap();
        runtime::ensure(&engine, &|_| panic!("failed to reuse")).await.unwrap();
        let instance =
            InstanceMeta { name: "pvp".into(), version: "1.8.9".into(), loader: Loader::Mako, ..Default::default() };
        let json = crate::resolver::get_version_json(&engine, "1.8.9").await.unwrap();
        crate::resolver::install_libraries(&engine, &instance, &json, Default::default()).await.unwrap();
        crate::resolver::install_assets_with(&engine, &instance, &json, false).await.unwrap();
        let dir = engine.paths().instance_dir("pvp");
        stage_game_files(engine.paths(), &dir, false).unwrap();
        assert!(dir.join("versions/1.8.9/1.8.9.jar").is_file());
        assert!(dir.join("assets/indexes/1.8.json").is_file());
        assert!(!engine.paths().libraries_dir().exists());
    }

    #[test]
    fn memory_defaults_respect_tier_boundaries_and_player_settings() {
        for (mb, cache) in [(0, None), (4096, Some(0)), (4097, Some(128)), (8704, Some(128)), (8705, None)] {
            let dir = tempfile::tempdir().unwrap();
            let path = dir.path().join("options.txt");
            seed_options(dir.path(), mb * 1024 * 1024).unwrap();
            assert_eq!(
                std::fs::read_to_string(&path).ok(),
                cache.map(|cap| { format!("makoChunkCacheMiB:{cap}\nmaxFps:60\nenableVsync:true\n") })
            );
            std::fs::write(&path, "maxFps:90").unwrap();
            seed_options(dir.path(), 4096 * 1024 * 1024).unwrap();
            assert_eq!(std::fs::read_to_string(path).unwrap(), "maxFps:90");
        }
    }

    #[cfg(all(target_arch = "x86_64", any(target_os = "linux", windows)))]
    #[tokio::test]
    async fn creation_preview_and_offline_rejection_never_provision_a_runtime() {
        use crate::api::game_launch::{LaunchOutcome, LaunchRequest};
        use crate::types::CreateInstanceRequest;
        let (_dir, engine) = crate::test_support::temp_engine();
        let req = CreateInstanceRequest {
            name: "pvp".into(),
            version: "1.8.9".into(),
            loader: Some(Loader::Mako),
            ..Default::default()
        };
        let summary = engine.create_instance(req).await.unwrap();
        assert_eq!(summary.loader, Loader::Mako);
        assert!(summary.aot_key.is_none());
        let preview = engine
            .launch_instance(
                "pvp",
                LaunchRequest {
                    dry_run: true,
                    join: Some(serde_json::json!({"server":"example.org:25565"})),
                    ..Default::default()
                },
            )
            .await
            .unwrap();
        let LaunchOutcome::DryRun(preview) = preview else { panic!("expected preview") };
        assert!(preview.java_path.is_empty() && preview.classpath.is_empty());
        assert!(preview.argv[0].contains("mako-client"));
        assert!(preview.argv.iter().any(|arg| arg == "--session-from-stdin"));
        let profile = engine.paths().instance_dir("pvp").join("profiles").join(launch::default_account().uuid);
        assert!(preview.argv.contains(&format!("--espectral-game-dir={}", profile.display())));
        assert!(preview.argv.ends_with(&["--connect".to_owned(), "example.org:25565".to_owned()]));
        let agent = LaunchRequest { agent: true, dry_run: true, ..Default::default() };
        assert!(engine.launch_instance("pvp", agent).await.unwrap_err().has_code("MAKO_UNSUPPORTED_OPTION"));
        let err = engine.launch_instance("pvp", LaunchRequest::default()).await.unwrap_err();
        assert!(err.has_code("MAKO_ACCOUNT_REQUIRED"));
        assert!(engine.train_instance("pvp").await.unwrap_err().has_code("AOT_UNAVAILABLE"));
        assert!(!runtime::executable(&engine).exists());
        assert!(!engine.paths().client_jar("1.8.9").exists());
    }

    #[test]
    fn session_is_one_json_line_with_an_undashed_uuid() {
        let account = LaunchAccount {
            username: "Player".into(),
            uuid: "AABBCCDD-0000-1111-2222-333333333333".into(),
            user_type: "msa".into(),
            access_token: "fixture".into(),
        };
        let line = handoff(&account).unwrap();
        assert!(line.ends_with(b"\n"));
        assert_eq!(
            serde_json::from_slice::<serde_json::Value>(&line).unwrap(),
            serde_json::json!({
                "name":"Player", "uuid":"aabbccdd000011112222333333333333", "access_token":"fixture"
            })
        );
    }
}
