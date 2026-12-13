//! Port of `src/engine/mods.mjs` — mod listing / enable-disable, pinned
//! presets (performance / QoL / branding), Modrinth search + dependency
//! planning + install, version-change mod planning.
//!
//! **Owner: content.** Status: PORTED.
//!
//! Modrinth version metadata stays raw JSON (`serde_json::Value`) like the JS:
//! only a handful of fields are read and the schema is Modrinth's. Every
//! download is SHA-1 verified by `HttpClient::download_all`. The Modrinth base
//! URL comes from `ContentSettings::modrinth_api` (tests: a mock server).
//!
//! Bundled branding jars: `<exe dir>/branding` (Windows installer),
//! `<exe dir>/resources/branding`, `<exe dir>/../branding`,
//! `<exe dir>/../lib/Espectral Client/branding` (Linux .deb), then the repo's
//! `assets/branding` (dev) — or `ContentSettings::branding_dir`.
//!
//! Error codes from routes/mods.mjs are lowercase and VERBATIM (see
//! `api::content::send_error`).
//!
//! CONTRACT (called by onboarding, game-launch launch/version-change):
//! install_preset, ensure_branding_seeded, plan_mods_for_target, apply_mods_plan.

use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

use indexmap::{IndexMap, IndexSet};
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};

use crate::api::content::ModrinthSearchQuery;
use crate::download::{DownloadAllOptions, DownloadItem, FetchOptions};
use crate::engine::Engine;
use crate::error::{EngineError, EngineResult, HttpError, HttpErrorKind};
use crate::events::{EngineEvent, ProgressChannel, ProgressEvent};
use crate::instances::effective_mods_dir;
use crate::types::{
    CompanionChange, CompatBatchFixResult, CopyModsPlan, CopyModsPlanItem, CopyModsResult, InstanceMeta, Loader,
    ModDependencyRef, ModEntry, ModError, ModInstallPlan, ModInstallPreview, ModInstallUpgrade, ModPreset, ModRef,
    ModRename, ModVersionItem, ModVersionSwitchPlan, ModVersionSwitchResult, ModVersionsReply, ModrinthCategory,
    ModrinthGalleryItem, ModrinthProject, ModrinthProjectDetail, ModrinthSearchResult, OrphanLib, PresetInstallResult,
    ReleaseChannel, VersionTarget,
};

pub const MODRINTH_API: &str = "https://api.modrinth.com/v2";
pub const PERFORMANCE_PRESET: &str = "performance";
pub const BRANDING_PRESET: &str = "branding";
pub const QOL_PRESET: &str = "qol";
pub const SODIUM_PROJECT_ID: &str = "AANobbMI";
pub const IRIS_PROJECT_ID: &str = "YL57xq9U";

pub const PINNED_VERSIONS: [&str; 4] = ["1.21.11", "26.2", "26.3", "26.4"];
pub const PINNED_VERSION: &str = "1.21.11";

/// One researched Modrinth pin.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Pin {
    pub slug: String,
    pub project_id: String,
    pub version_id: String,
    pub version_number: String,
}

type PinRow = (&'static str, &'static str, &'static str, &'static str);

// Performance pin set — researched 2026-11-11 against Modrinth (releases only,
// `loaders=["fabric"]`). Every row is the newest RELEASE build of that project
// for the MC version; betas/alphas are never pinned (Sodium 0.9.3 is beta, so
// 26.3 stays on 0.9.2 — the exact build Iris 1.11.7 declares as its Sodium
// dependency). The sha1 install verifies is the one Modrinth publishes for the
// pinned version id (immutable per version), checked live for every row below:
//   1.21.11: sodium 4a8733fe…, iris acfbe6d0…, immediatelyfast 43e45146…,
//            lithium 203bdcb2…, ferrite eac76ff0…, krypton 94ddaeea…,
//            modmenu d5612d70…, fabric-api c98467cb…
//   26.2:    sodium 62a70961…, iris bd0b2473…, immediatelyfast 02862602…,
//            lithium 435ad028…, ferrite eac76ff0…, krypton c83ed92c…,
//            modmenu 9fc3816…,  fabric-api 332da34e…
//   26.3:    sodium 9acfe851…, iris fa03640b…, immediatelyfast f565bbeb…,
//            lithium 2d3afe9d…, ferrite eac76ff0…, krypton 21b21cb8…,
//            modmenu 66ec40f1…, fabric-api 7f16cfcd…
//   26.4:    sodium db5d21e7…, iris 3f99d19c…, immediatelyfast 36d1c9a9…,
//            lithium c7ce10c4…, fabric-api 76cd786b… (ferrite-core, krypton and
//            modmenu do not yet have 26.4 release builds on Modrinth as of
//            2026-12-09; add them here once published).
//
// Why these eight for a PvP/UHC client (Sodium+Iris+the rest of the bundle),
// and why the tempting alternatives are not here:
// - ImmediatelyFast (LGPL-3.0-or-later) batches immediate-mode GUI/text draw
//   calls. It is the one addition with clear, upstream-documented client FPS
//   value at every pinned version and it ships in Fabulously Optimized on both
//   the 1.21.11 and 26.3 lanes. Its mixins touch GuiRenderer / GuiGraphics,
//   FontTexture, FeatureRenderDispatcher, RenderTypes, SignText, MapRenderer
//   and Minecraft (§constructor / level change). We share only Minecraft and
//   RenderTypes with it, and never the same method: our MinecraftMixin injects
//   at the tail of tick(), our HUD/cosmetic path goes through Hud, Gui, Screen,
//   ChatComponent, LivingEntityRenderer and AvatarRenderer — none of them
//   mixed by ImmediatelyFast.
// - EntityCulling rejected: not open source (tr7zw Protective
//   License forbids commercial advantage) and it rewrites the entity renderer
//   path our cosmetic layers live on.
// - ModernFix rejected: the canonical project publishes no Fabric builds for
//   26.x (they moved to the ModernFix-mVUS fork), and it is a heap/boot mod.
// - Dynamic FPS rejected: it throttles fps precisely when nobody is looking,
//   which fights AgentThrottleMixin (agent launches must never be throttled).
// - More Culling rejected: needs Cloth Config and has release gaps for 1.21.6
//   through 1.21.10, which would break dynamic resolution for those versions.
// - BadOptimizations rejected: it cancels vanilla lightmap extraction, which is
//   the exact tail our LightmapFullbrightMixin writes the fullbright factor on.
// - ScalableLux (no 26.3 release), C2ME (betas only, server chunk-gen), Noisium
//   (no 26.x, client unsupported), Sodium Extra (a video-options expansion,
//   not an optimization) rejected.
// - Krypton stays: it is LGPL-3.0, tiny, has releases for all three pins, and
//   still consolidates the client's outbound Netty flush path. It targets
//   Connection#createFrameEncoder and the compression/encryption handlers —
//   never the Bootstrap.connect / channelActive hooks Ruta Espectral uses.
//
// fabric-api is pinned to the newest release for each MC version, which is one
// patch ahead of the dev runtime in branding-mod/mc26*/build.gradle
// (0.165.0 / 0.156.0 / 0.141.6). That direction is safe — the branding mod is
// compiled against the older API and Fabric API keeps its modules stable within
// a Minecraft version — but the dev runtime should be bumped to match so the
// compile-time and ship-time surfaces stop drifting.
const PINS_1_21_11: [PinRow; 8] = [
    ("sodium", "AANobbMI", "rkdTcxoT", "mc1.21.11-0.8.14-fabric"),
    ("iris", "YL57xq9U", "ka9PDlsN", "1.10.8+1.21.11-fabric"),
    ("immediatelyfast", "5ZwdcRci", "4EwhsTu7", "1.14.3+1.21.11-fabric"),
    ("lithium", "gvQqBUqZ", "Ow7wA0kG", "mc1.21.11-0.21.4-fabric"),
    ("ferrite-core", "uXXizFIs", "Ii0gP3D8", "8.2.0-fabric"),
    ("krypton", "fQEb0iXm", "O9LmWYR7", "0.2.10"),
    ("modmenu", "mOgUt4GM", "cLkYaVuL", "17.0.1"),
    ("fabric-api", "P7dR8mSH", "6qAuTtLR", "0.141.6+1.21.11"),
];
const PINS_26_2: [PinRow; 8] = [
    ("sodium", "AANobbMI", "xJZxADzI", "mc26.2-0.9.2-fabric"),
    ("iris", "YL57xq9U", "gxZWWnKH", "1.11.4+26.2-fabric"),
    ("immediatelyfast", "5ZwdcRci", "pMWERcSu", "1.16.5+26.2-fabric"),
    ("lithium", "gvQqBUqZ", "f7vZ0VWU", "mc26.2-0.25.3-fabric"),
    ("ferrite-core", "uXXizFIs", "d5ddUdiB", "9.0.0-fabric"),
    ("krypton", "fQEb0iXm", "5WeL0Nkz", "0.3.1"),
    // modmenu 20.0.x lists placeholder-api on Modrinth as a required dependency
    // but ships no copy of it and does not declare it in fabric.mod.json's
    // `depends` (17.0.1 and 21.0.0 bundle it). JAR_IN_JAR therefore skips it —
    // the install note is expected — and the loader graph stays satisfied.
    ("modmenu", "mOgUt4GM", "iRo7AZXf", "20.0.3"),
    ("fabric-api", "P7dR8mSH", "ewUK83HI", "0.161.0+26.2"),
];
// Iris 1.11.7 requires exactly Sodium 0.9.2 (bAZQdGpg); Sodium 0.9.3 is still beta.
const PINS_26_3: [PinRow; 8] = [
    ("sodium", "AANobbMI", "bAZQdGpg", "mc26.3-0.9.2-fabric"),
    ("iris", "YL57xq9U", "vTN4NRGW", "1.11.7+26.3-fabric"),
    ("immediatelyfast", "5ZwdcRci", "3MP9UR23", "1.17.1+26.3-fabric"),
    ("lithium", "gvQqBUqZ", "fWv5bnZk", "mc26.3-0.26.3-fabric"),
    ("ferrite-core", "uXXizFIs", "d5ddUdiB", "9.0.0-fabric"),
    ("krypton", "fQEb0iXm", "UugdIYJw", "0.3.2"),
    ("modmenu", "mOgUt4GM", "kyy7dbrZ", "21.0.0"),
    ("fabric-api", "P7dR8mSH", "998R2rNP", "0.166.0+26.3"),
];
// 26.4 released 2026-12-08: core performance stack (Iris 1.12.3 requires Sodium
// >=0.9.3-, satisfied by Sodium 0.9.4). FerriteCore, Krypton and Mod Menu have
// no 26.4 release builds yet; add them when published.
const PINS_26_4: [PinRow; 5] = [
    ("sodium", "AANobbMI", "Q5eO2uNw", "mc26.4-0.9.4-fabric"),
    ("iris", "YL57xq9U", "azsy2hvt", "1.12.3+26.4-fabric"),
    ("immediatelyfast", "5ZwdcRci", "VMPIPJjH", "1.18.0+26.4-fabric"),
    ("lithium", "gvQqBUqZ", "TeGISspc", "mc26.4-0.27.0-fabric"),
    ("fabric-api", "P7dR8mSH", "6dNjdXKe", "0.169.2+26.4"),
];
/// Legacy-optional QoL pins (gamma-utils / clear-fog).
const QOL_1_21_11: [PinRow; 2] =
    [("gamma-utils", "wdLuzzEP", "aVJkWMQl", "2.5.10"), ("clear-fog", "46n24c6r", "CjWMitqz", "1.21.11_Fabric")];
const QOL_26_2: [PinRow; 2] =
    [("gamma-utils", "wdLuzzEP", "bR4tEPFq", "3.1.1+Fabric"), ("clear-fog", "46n24c6r", "GZ2Uiwgv", "26.2_Fabric")];
const QOL_26_3: [PinRow; 2] =
    [("gamma-utils", "wdLuzzEP", "k6ywOirE", "3.2.2+Fabric"), ("clear-fog", "46n24c6r", "C8eOUsdr", "26.3_Fabric")];

/// The eight canonical performance projects (dynamic resolution for versions
/// without an exact pin table — every one has a release build for 1.21 through
/// 26.x, which is what keeps this list safe to resolve at runtime).
const PERFORMANCE_PROJECTS: [(&str, &str); 8] = [
    ("sodium", "AANobbMI"),
    ("iris", "YL57xq9U"),
    ("immediatelyfast", "5ZwdcRci"),
    ("lithium", "gvQqBUqZ"),
    ("ferrite-core", "uXXizFIs"),
    ("krypton", "fQEb0iXm"),
    ("modmenu", "mOgUt4GM"),
    ("fabric-api", "P7dR8mSH"),
];
const QOL_PROJECTS: [(&str, &str); 2] = [("gamma-utils", "wdLuzzEP"), ("clear-fog", "46n24c6r")];

/// Jar-in-jar bundled dependencies (placeholder-api inside modmenu).
const JAR_IN_JAR: [&str; 1] = ["eXts2L7r"];

fn to_pins(rows: &[PinRow]) -> Vec<Pin> {
    rows.iter()
        .map(|(s, p, v, n)| Pin {
            slug: s.to_string(),
            project_id: p.to_string(),
            version_id: v.to_string(),
            version_number: n.to_string(),
        })
        .collect()
}

/// PINS_BY_VERSION[version] (exact researched performance pins).
pub fn pins_by_version(version: &str) -> Option<Vec<Pin>> {
    match version {
        "1.21.11" => Some(to_pins(&PINS_1_21_11)),
        "26.2" => Some(to_pins(&PINS_26_2)),
        "26.3" => Some(to_pins(&PINS_26_3)),
        "26.4" => Some(to_pins(&PINS_26_4)),
        _ => None,
    }
}

/// PINS_QOL_BY_VERSION[version].
pub fn qol_pins_by_version(version: &str) -> Option<Vec<Pin>> {
    match version {
        "1.21.11" => Some(to_pins(&QOL_1_21_11)),
        "26.2" => Some(to_pins(&QOL_26_2)),
        "26.3" => Some(to_pins(&QOL_26_3)),
        _ => None,
    }
}

fn mod_progress(engine: &Engine, p: ProgressEvent) {
    engine.emit(EngineEvent::ModProgress(p));
}

/// JS `encodeURIComponent`.
pub fn encode_uri_component(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for b in s.as_bytes() {
        let c = *b as char;
        if c.is_ascii_alphanumeric() || "-_.!~*'()".contains(c) {
            out.push(c);
        } else {
            out.push_str(&format!("%{b:02X}"));
        }
    }
    out
}

pub(crate) fn api(engine: &Engine) -> String {
    engine.content_settings().modrinth_api.trim_end_matches('/').to_string()
}

pub(crate) fn code_err(status: u16, code: &str, message: impl Into<String>) -> EngineError {
    EngineError::api(status, code, message)
}

// ---------------------------------------------------------------------------
// Version support (pure)
// ---------------------------------------------------------------------------

/// Release ids in [1.21, 26.x]: `1.2X[.patch]` (minor 21..=26) or `NN[.minor]` (21..=26).
pub fn supports_performance_bundle(version: &str) -> bool {
    if version.is_empty() {
        return false;
    }
    let b = version.as_bytes();
    if b.len() >= 4 && b[0].is_ascii_digit() && b[1].is_ascii_digit() && b[2] == b'w' && b[3].is_ascii_digit() {
        return false; // snapshots (25w11a)
    }
    let parts: Vec<&str> = version.split('.').collect();
    if parts.iter().any(|p| p.is_empty() || !p.bytes().all(|c| c.is_ascii_digit())) {
        return false;
    }
    let num = |s: &str| s.parse::<u64>().unwrap_or(u64::MAX);
    if parts[0] == "1" && parts.len() >= 2 {
        let minor = num(parts[1]);
        return (21..=26).contains(&minor);
    }
    (21..=26).contains(&num(parts[0]))
}

pub fn pin_note_for_version(version: &str) -> Option<String> {
    if supports_performance_bundle(version) {
        None
    } else {
        Some(format!("no performance mod bundle for {version}; the bundle covers release versions 1.21 through 26.x"))
    }
}

/// Pin set for a version: exact pins, or dynamically resolved (None when
/// unsupported or any project lacks a build; never fails).
pub async fn pins_for_version(engine: &Engine, version: &str) -> Option<Vec<Pin>> {
    if let Some(p) = pins_by_version(version) {
        return Some(p);
    }
    if !supports_performance_bundle(version) {
        return None;
    }
    resolve_dynamic_performance_pins(engine, version).await
}

/// QoL bundle pins (exact or dynamic).
pub async fn qol_pins_for_version(engine: &Engine, version: &str) -> Option<Vec<Pin>> {
    if let Some(p) = qol_pins_by_version(version) {
        return Some(p);
    }
    if !supports_performance_bundle(version) {
        return None;
    }
    resolve_dynamic_pins(engine, version, &QOL_PROJECTS).await
}

/// Dynamic resolution for unpinned performance versions: tolerate optional mods
/// lagging behind a fresh Minecraft release as long as the core pair
/// (`fabric-api` + `sodium`) is available.
async fn resolve_dynamic_performance_pins(engine: &Engine, version: &str) -> Option<Vec<Pin>> {
    let resolved: Vec<Pin> =
        futures_util::future::join_all(PERFORMANCE_PROJECTS.iter().map(|(slug, pid)| async move {
            let meta = best_version_for_cached(engine, pid, version, "fabric").await?;
            Some(Pin {
                slug: slug.to_string(),
                project_id: pid.to_string(),
                version_id: s(&meta, "id")?,
                version_number: s(&meta, "version_number").unwrap_or_default(),
            })
        }))
        .await
        .into_iter()
        .flatten()
        .collect();
    let has_core = resolved.iter().any(|p| p.slug == "fabric-api") && resolved.iter().any(|p| p.slug == "sodium");
    has_core.then_some(resolved)
}

async fn resolve_dynamic_pins(engine: &Engine, version: &str, projects: &[(&str, &str)]) -> Option<Vec<Pin>> {
    let resolved = futures_util::future::join_all(projects.iter().map(|(slug, pid)| async move {
        let meta = best_version_for_cached(engine, pid, version, "fabric").await?;
        Some(Pin {
            slug: slug.to_string(),
            project_id: pid.to_string(),
            version_id: s(&meta, "id")?,
            version_number: s(&meta, "version_number").unwrap_or_default(),
        })
    }))
    .await;
    resolved.into_iter().collect()
}

// ---------------------------------------------------------------------------
// Branding preset (bundled jars)
// ---------------------------------------------------------------------------

/// Pin-shaped branding entry.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BrandingPin {
    pub slug: String,
    pub filename: String,
    pub sha1: Option<String>,
    pub size: Option<u64>,
    pub version_number: Option<String>,
}

/// The bundled branding jars dir (first existing candidate, else the last).
pub fn branding_dir(engine: &Engine) -> PathBuf {
    if let Some(d) = engine.content_settings().branding_dir {
        return d;
    }
    let mut candidates = vec![];
    if let Some(exe_dir) = std::env::current_exe().ok().and_then(|p| p.parent().map(Path::to_path_buf)) {
        candidates.push(exe_dir.join("branding"));
        candidates.push(exe_dir.join("resources").join("branding"));
        if let Some(up) = exe_dir.parent() {
            candidates.push(up.join("branding"));
            // Linux .deb: /usr/bin/espectral-client + /usr/lib/Espectral Client/branding
            candidates.push(up.join("lib").join("Espectral Client").join("branding"));
        }
    }
    let repo = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("..").join("..");
    candidates.push(repo.join("resources").join("branding"));
    candidates.push(repo.join("assets").join("branding"));
    candidates.iter().find(|d| d.join("branding.json").exists()).cloned().unwrap_or_else(|| candidates.pop().unwrap())
}

fn branding_manifest(engine: &Engine) -> Option<Value> {
    let dir = branding_dir(engine);
    let state = engine.content_state();
    if let Some(m) = state.branding_manifest.lock().unwrap_or_else(|p| p.into_inner()).get(&dir) {
        return m.clone();
    }
    let m = std::fs::read(dir.join("branding.json")).ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok());
    state.branding_manifest.lock().unwrap_or_else(|p| p.into_inner()).insert(dir, m.clone());
    m
}

/// Minecraft versions covered by the bundled brand jars (any loader).
pub fn branding_versions(engine: &Engine) -> Vec<String> {
    let Some(manifest) = branding_manifest(engine) else { return vec![] };
    let mut out: IndexSet<String> = IndexSet::new();
    if let Some(entries) = manifest.get("entries").and_then(Value::as_array) {
        for entry in entries {
            for v in string_list(entry, "game_versions") {
                out.insert(v);
            }
        }
    }
    if let Some(mods) = manifest.get("mods").and_then(Value::as_object) {
        for k in mods.keys() {
            out.insert(k.clone());
        }
    }
    out.into_iter().collect()
}

fn entry_loaders(entry: &Value) -> Vec<String> {
    match entry.get("loaders").and_then(Value::as_array) {
        Some(a) => a.iter().filter_map(|v| v.as_str().map(str::to_string)).collect(),
        None => vec!["fabric".into()],
    }
}

fn pin_from_entry(manifest: &Value, entry: &Value) -> Option<BrandingPin> {
    Some(BrandingPin {
        slug: s(entry, "mod_id").or_else(|| s(manifest, "mod_id")).unwrap_or_default(),
        filename: s(entry, "filename")?,
        sha1: s(entry, "sha1"),
        size: entry.get("size").and_then(Value::as_u64),
        version_number: s(manifest, "mod_version"),
    })
}

/// Branding pin for version + loader (None when unsupported).
/// Checks multi-loader/version-range `entries` first, falling back to the legacy `mods[version]` map.
pub fn branding_pin_for_version(engine: &Engine, version: &str, loader: Loader) -> Option<BrandingPin> {
    let manifest = branding_manifest(engine)?;
    if let Some(entries) = manifest.get("entries").and_then(Value::as_array) {
        for entry in entries {
            if !entry_loaders(entry).iter().any(|l| l == loader.as_str()) {
                continue;
            }
            if string_list(entry, "game_versions").iter().any(|v| v == version) {
                return pin_from_entry(&manifest, entry);
            }
        }
    }
    let entry = manifest.get("mods")?.get(version)?;
    if !entry_loaders(entry).iter().any(|l| l == loader.as_str()) {
        return None;
    }
    pin_from_entry(&manifest, entry)
}

/// True when a bundled brand jar exists for this version + loader.
pub fn supports_branding(engine: &Engine, version: &str, loader: Loader) -> bool {
    branding_pin_for_version(engine, version, loader).is_some()
}

/// Mod id of the full Espectral mod: the Suite (Right Shift), zoom,
/// fullbright, no fog, HUD, cosmetics and the title menu. The NeoForge jar is
/// `espectral-brand`, a brand handshake with none of those features.
pub const SUITE_MOD_ID: &str = "espectral-menu";

/// True when this version + loader gets the full Espectral mod.
pub fn supports_suite(engine: &Engine, version: &str, loader: Loader) -> bool {
    branding_pin_for_version(engine, version, loader).is_some_and(|p| p.slug == SUITE_MOD_ID)
}

/// Every (loader, version) the bundled jars give the full Espectral mod,
/// grouped by loader (Fabric, Forge, NeoForge), newest version first.
pub fn suite_targets(engine: &Engine) -> Vec<(Loader, String)> {
    let Some(manifest) = branding_manifest(engine) else { return vec![] };
    let top_id = s(&manifest, "mod_id");
    let mut seen: IndexSet<(Loader, String)> = IndexSet::new();
    if let Some(entries) = manifest.get("entries").and_then(Value::as_array) {
        for entry in entries {
            if s(entry, "mod_id").or_else(|| top_id.clone()).as_deref() != Some(SUITE_MOD_ID) {
                continue;
            }
            let loaders: Vec<Loader> = entry_loaders(entry).into_iter().filter_map(|l| Loader::parse(&l)).collect();
            for version in string_list(entry, "game_versions") {
                for &l in &loaders {
                    seen.insert((l, version.clone()));
                }
            }
        }
    } else if let Some(mods) = manifest.get("mods").and_then(Value::as_object) {
        for (version, entry) in mods {
            if s(entry, "mod_id").or_else(|| top_id.clone()).as_deref() != Some(SUITE_MOD_ID) {
                continue;
            }
            for l in entry_loaders(entry).into_iter().filter_map(|l| Loader::parse(&l)) {
                seen.insert((l, version.clone()));
            }
        }
    }
    let mut out: Vec<(Loader, String)> = seen.into_iter().collect();
    let loader_rank = |l: Loader| match l {
        Loader::Fabric => 0,
        Loader::Forge => 1,
        Loader::Neoforge => 2,
        Loader::Vanilla => 3,
        Loader::Mako => 4,
    };
    let numeric = |v: &str| v.split('.').map(|p| p.parse::<u32>().unwrap_or(0)).collect::<Vec<_>>();
    out.sort_by(|a, b| loader_rank(a.0).cmp(&loader_rank(b.0)).then_with(|| numeric(&b.1).cmp(&numeric(&a.1))));
    out
}

fn branding_note(engine: &Engine, version: &str, loader: Loader) -> String {
    let versions = branding_versions(engine).join(", ");
    let covers = if versions.is_empty() { "nothing".to_string() } else { versions };
    format!("no bundled brand mod for {version} on {loader}; branding covers {covers}")
}

fn is_in_use(e: &std::io::Error) -> bool {
    if e.kind() == std::io::ErrorKind::PermissionDenied {
        return true;
    }
    match e.raw_os_error() {
        #[cfg(windows)]
        Some(5 | 32 | 33) => true,
        #[cfg(unix)]
        Some(1 | 13 | 16) => true,
        _ => false,
    }
}

async fn install_branding_preset(
    engine: &Engine,
    instance: &InstanceMeta,
    mods_dir: &Path,
) -> EngineResult<PresetInstallResult> {
    let ev = |phase: &str| ProgressEvent {
        preset: Some(BRANDING_PRESET.into()),
        ..ProgressEvent::for_instance(&instance.name).phase(phase).total(1)
    };
    let Some(pin) = branding_pin_for_version(engine, &instance.version, instance.loader) else {
        let note = branding_note(engine, &instance.version, instance.loader);
        tracing::warn!("[mods] {note}");
        mod_progress(
            engine,
            ProgressEvent { note: Some(note.clone()), done: Some(1), ..ev("error").index(1).message(&note) },
        );
        return Ok(PresetInstallResult { installed: vec![], notes: vec![note] });
    };
    let src = branding_dir(engine).join(&pin.filename);
    let dest = mods_dir.join(&pin.filename);
    mod_progress(
        engine,
        ProgressEvent {
            done: Some(0),
            ..ev("start").filename(&pin.filename).index(0).message(format!("installing {}", pin.filename))
        },
    );
    let _ = std::fs::remove_file(format!("{}.disabled", dest.to_string_lossy()));
    let data = std::fs::read(&src)?;
    let src_sha1 = crate::download::sha1_hex(&data);
    if let Some(expected) = &pin.sha1 {
        if &src_sha1 != expected {
            return Err(code_err(
                500,
                "branding_sha1_mismatch",
                format!("branding source sha1 mismatch for {}: {src_sha1} != {expected}", pin.filename),
            ));
        }
    }
    // Write beside the jar and rename over it — never in place: a running
    // game holds the jar open and an in-place write swaps bytes under the JVM.
    let tmp = PathBuf::from(format!("{}.{}.tmp", dest.to_string_lossy(), std::process::id()));
    std::fs::write(&tmp, &data)?;
    let tmp_sha1 = crate::download::sha1_file(&tmp).await?;
    if tmp_sha1 != src_sha1 {
        let _ = std::fs::remove_file(&tmp);
        return Err(code_err(
            500,
            "branding_sha1_mismatch",
            format!("branding install failed sha1 verification: {tmp_sha1}"),
        ));
    }
    if let Err(e) = std::fs::rename(&tmp, &dest) {
        let _ = std::fs::remove_file(&tmp);
        if is_in_use(&e) {
            return Err(code_err(
                500,
                "branding_in_use",
                format!("{} is in use by a running game; it will be updated on the next launch", pin.filename),
            ));
        }
        return Err(e.into());
    }
    mod_progress(
        engine,
        ProgressEvent {
            done: Some(1),
            ..ev("done").filename(&pin.filename).index(1).message(format!("installed {}", pin.filename))
        },
    );
    Ok(PresetInstallResult { installed: vec![pin.filename], notes: vec![] })
}

/// Retro-seed the branding jar for instances that predate the preset (best-effort, never fails).
pub async fn ensure_branding_seeded(engine: &Engine, instance: &InstanceMeta) -> EngineResult<()> {
    if let Err(e) = ensure_branding_seeded_inner(engine, instance).await {
        tracing::warn!("[mods] ensureBrandingSeeded failed for {}: {e}", instance.name);
    }
    Ok(())
}

pub(crate) fn is_brand_jar(f: &str) -> bool {
    let l = f.to_ascii_lowercase();
    (l.starts_with("espectral-menu-") || l.starts_with("espectral-brand-"))
        && (l.ends_with(".jar") || l.ends_with(".jar.disabled"))
}

/// True when a Vanilla instance uses an isolated Fabric Loader bootstrap
/// (`.espectral-suite/` + `-Despectral.brand.loader=vanilla`) to run the
/// self-contained Espectral Suite without loading user mods.
pub fn uses_vanilla_suite_bootstrap(engine: &Engine, instance: &InstanceMeta) -> bool {
    instance.loader == Loader::Vanilla && supports_suite(engine, &instance.version, Loader::Vanilla)
}

/// Isolated mod folder holding ONLY the bundled Espectral Suite jar for a
/// Vanilla-suite instance (never exposes the user's `mods/` directory).
pub fn vanilla_suite_mods_dir(engine: &Engine, instance: &InstanceMeta) -> PathBuf {
    engine.paths().instance_dir(&instance.name).join(".espectral-suite")
}

async fn ensure_branding_seeded_inner(engine: &Engine, instance: &InstanceMeta) -> EngineResult<()> {
    let vanilla_suite = uses_vanilla_suite_bootstrap(engine, instance);
    if !vanilla_suite && !matches!(instance.loader, Loader::Fabric | Loader::Neoforge | Loader::Forge) {
        return Ok(());
    }
    let Some(pin) = branding_pin_for_version(engine, &instance.version, instance.loader) else { return Ok(()) };
    let mods_dir =
        if vanilla_suite { vanilla_suite_mods_dir(engine, instance) } else { effective_mods_dir(engine, instance) };
    std::fs::create_dir_all(&mods_dir)?;
    let dest = mods_dir.join(&pin.filename);
    let disabled_twin = format!("{}.disabled", pin.filename);
    let stale: Vec<String> = read_names(&mods_dir)
        .into_iter()
        .filter(|f| *f != pin.filename && *f != disabled_twin && is_brand_jar(f))
        .collect();
    let fresh = if dest.exists() {
        match crate::download::sha1_file(&dest).await {
            Ok(h) => pin.sha1.as_ref().map(|p| *p == h).unwrap_or(true),
            Err(_) => false,
        }
    } else {
        false
    };
    if !fresh {
        install_branding_preset(engine, instance, &mods_dir).await?;
    }
    for f in stale {
        let _ = std::fs::remove_file(mods_dir.join(&f));
        tracing::info!("[mods] pruned stale branding jar {f} from {}", instance.name);
    }
    Ok(())
}

// ---------------------------------------------------------------------------
// Modrinth fetch helpers
// ---------------------------------------------------------------------------

pub(crate) fn s(v: &Value, k: &str) -> Option<String> {
    v.get(k).and_then(Value::as_str).map(str::to_string)
}

/// fetchJsonWithRetry: 2 retries with linear backoff on top of the engine's
/// own retrying fetch; the final error carries the last status (else 502).
pub(crate) async fn fetch_json_with_retry(engine: &Engine, url: &str, retries: u32) -> EngineResult<Value> {
    let backoff = engine.content_settings().modrinth_retry_backoff;
    let opts = FetchOptions { timeout: std::time::Duration::from_secs(30), ..Default::default() };
    let mut last: Option<EngineError> = None;
    for attempt in 0..=retries {
        match engine.http().fetch_json::<Value>(url, &opts).await {
            Ok(v) => return Ok(v),
            Err(e) => {
                last = Some(e);
                if attempt < retries {
                    tokio::time::sleep(backoff * (attempt + 1)).await;
                }
            }
        }
    }
    let last = last.expect("at least one attempt");
    let status = match &last {
        EngineError::Http(h) => h.status(),
        EngineError::Api { status, .. } => Some(*status),
        _ => None,
    }
    .unwrap_or(502);
    Err(EngineError::Http(HttpError {
        kind: HttpErrorKind::Status(status),
        url: url.to_string(),
        message: format!("fetch failed for {url}: {last}"),
    }))
}

/// Modrinth version metadata (cached per process).
pub(crate) async fn version_meta(engine: &Engine, version_id: &str) -> EngineResult<Value> {
    if let Some(v) = engine.content_state().version_meta.lock().unwrap_or_else(|p| p.into_inner()).get(version_id) {
        return Ok(v.clone());
    }
    let url = format!("{}/version/{}", api(engine), encode_uri_component(version_id));
    let meta = fetch_json_with_retry(engine, &url, 2).await?;
    engine
        .content_state()
        .version_meta
        .lock()
        .unwrap_or_else(|p| p.into_inner())
        .insert(version_id.into(), meta.clone());
    Ok(meta)
}

/// Newest listed/approved version of a project for game version + loader.
async fn best_version_for(
    engine: &Engine,
    project_id: &str,
    game_version: &str,
    loader: &str,
) -> EngineResult<Option<Value>> {
    best_version_for_channel(engine, project_id, game_version, loader, ReleaseChannel::Release).await
}

/// `best_version_for` on a release channel: the channel's own tier first,
/// then the remaining tiers by stability so something always installs.
pub async fn best_version_for_channel(
    engine: &Engine,
    project_id: &str,
    game_version: &str,
    loader: &str,
    channel: ReleaseChannel,
) -> EngineResult<Option<Value>> {
    let q = format!(
        "game_versions={}&loaders={}",
        encode_uri_component(&json!([game_version]).to_string()),
        encode_uri_component(&json!([loader]).to_string())
    );
    let url = format!("{}/project/{}/version?{q}", api(engine), encode_uri_component(project_id));
    let list = fetch_json_with_retry(engine, &url, 2).await?;
    Ok(list.as_array().and_then(|a| {
        a.iter()
            .filter(|v| {
                matches!(v.get("status").and_then(Value::as_str), Some("listed") | Some("approved"))
                    && primary_file(v).is_some()
            })
            .min_by_key(|v| channel_tier_rank(channel, s(v, "version_type").as_deref().unwrap_or("release")))
            .cloned()
    }))
}

/// Rank of a Modrinth `version_type` under `channel`: the channel's tier
/// wins, then the rest fall back by stability (release < beta < alpha).
pub(crate) fn channel_tier_rank(channel: ReleaseChannel, version_type: &str) -> u8 {
    let wanted = match channel {
        ReleaseChannel::Release => "release",
        ReleaseChannel::Beta => "beta",
        ReleaseChannel::Alpha => "alpha",
    };
    if version_type == wanted {
        return 0;
    }
    version_tier_rank(version_type) + 1
}

/// Cached best_version_for; fetch failures are NOT cached (returns None).
async fn best_version_for_cached(engine: &Engine, project_id: &str, game_version: &str, loader: &str) -> Option<Value> {
    let key = format!("{project_id}\u{0}{game_version}\u{0}{loader}");
    if let Some(v) = engine.content_state().best_version.lock().unwrap_or_else(|p| p.into_inner()).get(&key) {
        return v.clone();
    }
    let meta = best_version_for(engine, project_id, game_version, loader).await.ok()?;
    engine.content_state().best_version.lock().unwrap_or_else(|p| p.into_inner()).insert(key, meta.clone());
    meta
}

/// The primary file of a version (else the first).
pub(crate) fn primary_file(meta: &Value) -> Option<&Value> {
    let files = meta.get("files")?.as_array()?;
    files.iter().find(|f| f.get("primary") == Some(&Value::Bool(true))).or_else(|| files.first())
}

pub(crate) fn file_name(f: &Value) -> String {
    s(f, "filename").unwrap_or_default()
}

pub(crate) fn file_sha1(f: &Value) -> Option<String> {
    f.get("hashes").and_then(|h| s(h, "sha1"))
}

fn no_file_error(meta: &Value) -> EngineError {
    EngineError::other(format!("version {} has no downloadable file", s(meta, "id").unwrap_or_default()))
}

pub(crate) fn read_names(dir: &Path) -> Vec<String> {
    match std::fs::read_dir(dir) {
        Ok(rd) => rd.flatten().map(|e| e.file_name().to_string_lossy().into_owned()).collect(),
        Err(_) => vec![],
    }
}

pub(crate) fn is_mod_file(f: &str) -> bool {
    f.ends_with(".jar") || f.ends_with(".jar.disabled")
}

// ---------------------------------------------------------------------------
// List / enable-disable
// ---------------------------------------------------------------------------

/// ModEntry[] for an instance: on-disk jars joined with pin metadata, then
/// not-installed pins, branding jar tagged. Uninstalled-pin rows need Modrinth.
pub async fn list_mods(engine: &Engine, instance_name: &str) -> EngineResult<Vec<ModEntry>> {
    let instance = crate::resolver::load_instance_meta(engine, instance_name)?;
    let mods_dir = effective_mods_dir(engine, &instance);
    std::fs::create_dir_all(&mods_dir)?;

    let pins = pins_for_version(engine, &instance.version).await.unwrap_or_default();
    if pins.is_empty() {
        if let Some(note) = pin_note_for_version(&instance.version) {
            tracing::warn!("[mods] {note}");
        }
    }
    let metas: Vec<Option<Value>> =
        futures_util::future::join_all(pins.iter().map(|p| async { version_meta(engine, &p.version_id).await.ok() }))
            .await;
    let mut file_by_version: IndexMap<String, Value> = IndexMap::new();
    let mut pin_filename_to_version: IndexMap<String, String> = IndexMap::new();
    for (p, meta) in pins.iter().zip(&metas) {
        if let Some(file) = meta.as_ref().and_then(primary_file) {
            file_by_version.insert(p.version_id.clone(), file.clone());
            pin_filename_to_version.insert(file_name(file), p.version_id.clone());
        }
    }
    let meta_of = |vid: &str| pins.iter().position(|p| p.version_id == vid).and_then(|i| metas[i].clone());

    let mut on_disk: Vec<String> = read_names(&mods_dir).into_iter().filter(|f| is_mod_file(f)).collect();
    on_disk.sort();
    let mut entries = vec![];
    for file in on_disk.clone() {
        let disabled = file.ends_with(".jar.disabled");
        let base = if disabled { file[..file.len() - ".disabled".len()].to_string() } else { file.clone() };
        let abs = mods_dir.join(&file);
        let (mut sha1, mut size) = (None, None);
        if let Ok(st) = std::fs::metadata(&abs) {
            size = Some(st.len());
            sha1 = crate::download::sha1_file(&abs).await.ok();
        }
        // One multi-descriptor scan covers fabric.mod.json plus
        // mods.toml / neoforge.mods.toml / mcmod.info jars.
        let jar_scan = crate::loader_meta::scan_jar(&abs, &base, false);
        let version_id = pin_filename_to_version.get(&base).cloned();
        let pin = version_id.as_ref().and_then(|v| pins.iter().find(|p| &p.version_id == v));
        entries.push(ModEntry {
            filename: base,
            project_slug: pin.map(|p| p.slug.clone()),
            version_number: pin
                .map(|p| {
                    meta_of(&p.version_id)
                        .and_then(|m| s(&m, "version_number"))
                        .unwrap_or_else(|| p.version_number.clone())
                })
                .or_else(|| {
                    jar_scan.as_ref().and_then(|j| j.primary_version()).map(str::to_string).filter(|v| !v.is_empty())
                }),
            version_id,
            sha1,
            size,
            enabled: !disabled,
            installed: true,
            project_id: pin.map(|p| p.project_id.clone()),
            mod_id: jar_scan.as_ref().and_then(|j| j.primary_id()).map(str::to_string),
            display_name: jar_scan.as_ref().and_then(|j| j.primary_name()).map(str::to_string),
            pinned: false,
            icon_url: None,
        });
    }
    // Enrich on-disk non-branding jars with cached Modrinth project_id/version_id
    // (one batched POST /version_files for uncached hashes; gracefully skipped offline).
    let lookup_hashes: Vec<String> = entries
        .iter()
        .filter(|e| e.installed && !is_brand_jar(&e.filename) && e.project_id.is_none())
        .filter_map(|e| e.sha1.clone())
        .collect();
    if !lookup_hashes.is_empty() {
        let by_hash = cached_version_files(engine, &lookup_hashes).await;
        for e in &mut entries {
            if e.project_id.is_some() || is_brand_jar(&e.filename) {
                continue;
            }
            if let Some(Some(meta)) = e.sha1.as_deref().and_then(|h| by_hash.get(h)) {
                e.project_id = s(meta, "project_id");
                if e.version_id.is_none() {
                    e.version_id = s(meta, "id");
                }
                if let Some(vn) = s(meta, "version_number") {
                    e.version_number = Some(vn);
                }
            }
        }
    }
    let seen: HashSet<String> = entries.iter().filter_map(|e| e.version_id.clone()).collect();
    // A pin whose project is already on disk as another build (the set moved
    // from sodium 0.9.1 to 0.9.2) is not a missing mod: listing it as a
    // disabled row offered a switch for a file that doesn't exist.
    let missing: Vec<&Pin> = pins.iter().filter(|p| !seen.contains(&p.version_id)).collect();
    let present_projects = if missing.is_empty() {
        None
    } else {
        let jars: Vec<String> = on_disk.iter().filter(|f| !f.ends_with(".disabled")).cloned().collect();
        installed_project_ids(engine, &mods_dir, &jars).await
    };
    for p in missing {
        // By sha1 through Modrinth; the filename guess only when that lookup
        // is unavailable (offline).
        let on_disk_build = match &present_projects {
            Some(ids) => ids.contains(&p.project_id),
            None => on_disk.iter().any(|f| is_filename_for_slug(f, &p.slug)),
        };
        if on_disk_build {
            continue;
        }
        let meta = meta_of(&p.version_id);
        let file = file_by_version.get(&p.version_id);
        entries.push(ModEntry {
            filename: file.map(file_name).unwrap_or_else(|| format!("{}.jar", p.slug)),
            project_slug: Some(p.slug.clone()),
            version_number: Some(
                meta.and_then(|m| s(&m, "version_number")).unwrap_or_else(|| p.version_number.clone()),
            ),
            version_id: Some(p.version_id.clone()),
            sha1: file.and_then(file_sha1),
            size: file.and_then(|f| f.get("size").and_then(Value::as_u64)),
            enabled: false,
            installed: false,
            project_id: Some(p.project_id.clone()),
            mod_id: None,
            display_name: None,
            pinned: false,
            icon_url: None,
        });
    }
    if let Some(bp) = branding_pin_for_version(engine, &instance.version, instance.loader) {
        if let Some(e) = entries.iter_mut().find(|e| e.filename == bp.filename) {
            e.project_slug = Some(bp.slug.clone());
            e.version_number = bp.version_number.clone();
        }
    }
    // Pins + Modrinth icons: one batched GET /projects for every resolved
    // project id, cached per process (offline leaves icons empty, which the
    // app renders as its monogram tile).
    let project_ids: Vec<String> = entries.iter().filter_map(|e| e.project_id.clone()).collect();
    let projects = if project_ids.is_empty() {
        IndexMap::new()
    } else {
        crate::mod_updates::project_meta(engine, &project_ids).await
    };
    for e in &mut entries {
        e.pinned = crate::mod_updates::is_pinned(&instance.pinned_mods, e.project_id.as_deref(), &e.filename);
        e.icon_url = e.project_id.as_ref().and_then(|id| projects.get(id)).and_then(|p| s(p, "icon_url"));
    }
    Ok(entries)
}

/// `<base>` of a safe mod filename (400 `invalid_filename`).
pub(crate) fn assert_safe_filename(filename: &str) -> EngineResult<String> {
    let base = filename.strip_suffix(".jar.disabled").or_else(|| filename.strip_suffix(".jar"));
    let ok = base.map(|b| {
        !b.is_empty()
            && b.encode_utf16().count() <= 120
            && !b.contains("..")
            && b.chars().all(|c| c.is_ascii_alphanumeric() || " _.+@-".contains(c))
    });
    match (base, ok) {
        (Some(b), Some(true)) => Ok(b.to_string()),
        _ => Err(code_err(400, "invalid_filename", format!("invalid mod filename: {filename}"))),
    }
}

/// Rename `<base>.jar` <-> `<base>.jar.disabled` -> `(filename, enabled)`.
pub async fn set_mod_enabled(
    engine: &Engine,
    instance_name: &str,
    filename: &str,
    enabled: bool,
) -> EngineResult<String> {
    let instance = crate::resolver::load_instance_meta(engine, instance_name)?;
    let base = assert_safe_filename(filename)?;
    let mods_dir = effective_mods_dir(engine, &instance);
    let jar = mods_dir.join(format!("{base}.jar"));
    let disabled = mods_dir.join(format!("{base}.jar.disabled"));
    let (src, dst) = if enabled { (&disabled, &jar) } else { (&jar, &disabled) };
    let (src_exists, dst_exists) = (src.exists(), dst.exists());
    if !src_exists && !dst_exists {
        // A pinned mod listed as not installed: turning it on downloads it.
        if enabled && install_missing_pin(engine, &instance, &mods_dir, &format!("{base}.jar")).await? {
            return Ok(format!("{base}.jar"));
        }
        return Err(code_err(404, "mod_not_found", format!("mod not found: {filename}")));
    }
    if src_exists {
        if dst_exists {
            let _ = std::fs::remove_file(dst);
        }
        std::fs::rename(src, dst)?;
    }
    Ok(format!("{base}.jar"))
}

/// Download the pinned build of this version whose file is `fname` into
/// `mods_dir`; false when no pin has that file.
async fn install_missing_pin(
    engine: &Engine,
    instance: &InstanceMeta,
    mods_dir: &Path,
    fname: &str,
) -> EngineResult<bool> {
    let pins = pins_for_version(engine, &instance.version).await.unwrap_or_default();
    // Only pins whose slug appears in the file name (ignoring separators:
    // `ferritecore-…jar` is `ferrite-core`) cost a version lookup; any other
    // name is a plain 404 without touching the network.
    let squash = |t: &str| t.chars().filter(char::is_ascii_alphanumeric).collect::<String>().to_ascii_lowercase();
    let wanted = squash(fname);
    for p in pins.iter().filter(|p| wanted.contains(&squash(&p.slug))) {
        let Ok(meta) = version_meta(engine, &p.version_id).await else { continue };
        let Some(file) = primary_file(&meta) else { continue };
        if file_name(file) != fname {
            continue;
        }
        let name = safe_download_name(file)?;
        let item = DownloadItem::new(s(file, "url").unwrap_or_default(), mods_dir.join(&name))
            .sha1(file_sha1(file))
            .size(file.get("size").and_then(Value::as_u64))
            .event(ProgressChannel::Mod, ProgressEvent::for_instance(&instance.name).filename(&name).index(0).total(1));
        engine.http().download_all(vec![item], DownloadAllOptions::default()).await?;
        tracing::info!("[mods] installed pinned {name} in {}", instance.name);
        return Ok(true);
    }
    Ok(false)
}

// ---------------------------------------------------------------------------
// Presets
// ---------------------------------------------------------------------------

/// Install a preset into the instance's effective mods dir (mod-progress events).
pub async fn install_preset(
    engine: &Engine,
    instance_name: &str,
    preset: ModPreset,
) -> EngineResult<PresetInstallResult> {
    match install_preset_inner(engine, instance_name, preset).await {
        Ok(r) => Ok(r),
        Err(e) => {
            mod_progress(
                engine,
                ProgressEvent {
                    preset: Some(preset.as_str().into()),
                    error: Some(e.to_string()),
                    ..ProgressEvent::for_instance(instance_name).phase("error").message(e.to_string())
                },
            );
            Err(e)
        }
    }
}

async fn install_preset_inner(
    engine: &Engine,
    instance_name: &str,
    preset: ModPreset,
) -> EngineResult<PresetInstallResult> {
    let instance = crate::resolver::load_instance_meta(engine, instance_name)?;
    let pname = preset.as_str();
    let note_event = |note: &str| ProgressEvent {
        preset: Some(pname.into()),
        note: Some(note.into()),
        ..ProgressEvent::for_instance(instance_name).phase("error").message(note)
    };
    if preset != ModPreset::Branding && instance.loader != Loader::Fabric {
        let note = format!(
            "preset '{pname}' needs a Fabric instance (this one is '{}'); integrated fullbright/no-fog are available under Settings → Client",
            instance.loader
        );
        mod_progress(engine, note_event(&note));
        return Ok(PresetInstallResult { installed: vec![], notes: vec![note] });
    }
    let mods_dir = if preset == ModPreset::Branding && uses_vanilla_suite_bootstrap(engine, &instance) {
        vanilla_suite_mods_dir(engine, &instance)
    } else {
        effective_mods_dir(engine, &instance)
    };
    std::fs::create_dir_all(&mods_dir)?;
    if preset == ModPreset::Branding {
        return install_branding_preset(engine, &instance, &mods_dir).await;
    }

    let pins = if preset == ModPreset::Qol {
        qol_pins_for_version(engine, &instance.version).await
    } else {
        pins_for_version(engine, &instance.version).await
    };
    let Some(pins) = pins else {
        // Deliberate difference: the JS sent a null note for a supported
        // version whose dynamic pins could not be resolved.
        let note = pin_note_for_version(&instance.version).unwrap_or_else(|| {
            format!("could not resolve the {pname} mods for {} (Modrinth unreachable?)", instance.version)
        });
        tracing::warn!("[mods] {note}");
        mod_progress(engine, note_event(&note));
        return Ok(PresetInstallResult { installed: vec![], notes: vec![note] });
    };

    mod_progress(
        engine,
        ProgressEvent {
            preset: Some(pname.into()),
            ..ProgressEvent::for_instance(instance_name)
                .phase("start")
                .total(pins.len() as u64)
                .index(0)
                .message(format!("installing {} pinned mods", pins.len()))
        },
    );

    let metas = futures_util::future::try_join_all(pins.iter().map(|p| version_meta(engine, &p.version_id))).await?;
    let mut install_map: IndexMap<String, Value> = IndexMap::new();
    for (p, m) in pins.iter().zip(metas) {
        install_map.insert(p.version_id.clone(), m);
    }
    let mut notes = vec![];
    let mut qi = 0;
    while qi < install_map.len() {
        let meta = install_map[qi].clone();
        qi += 1;
        for dep in meta.get("dependencies").and_then(Value::as_array).cloned().unwrap_or_default() {
            if dep.get("dependency_type").and_then(Value::as_str) != Some("required") {
                continue;
            }
            // One build per project. Iris names the exact Sodium build it was
            // released against (1.9.6+1.21.8 -> 0.7.2) while the set pins the
            // newest one (0.7.3): adding the dependency's build as well put two
            // Sodium jars in mods/ and Fabric refuses to start with a duplicate
            // mod id. Iris itself only asks Fabric for `sodium 0.7.x`, so the
            // build already in the set satisfies it.
            let pid = s(&dep, "project_id").unwrap_or_default();
            if !pid.is_empty()
                && (pins.iter().any(|p| p.project_id == pid)
                    || install_map.values().any(|m| s(m, "project_id").as_deref() == Some(pid.as_str())))
            {
                continue;
            }
            if let Some(vid) = s(&dep, "version_id") {
                if !install_map.contains_key(&vid) {
                    let m = version_meta(engine, &vid).await?;
                    install_map.insert(vid, m);
                }
                continue;
            }
            if JAR_IN_JAR.contains(&pid.as_str()) {
                notes.push(format!("dependency {pid} is jar-in-jar bundled; skipped"));
                continue;
            }
            match best_version_for(engine, &pid, &instance.version, "fabric").await? {
                Some(best) => {
                    let id = s(&best, "id").unwrap_or_default();
                    install_map.entry(id).or_insert(best);
                }
                None => notes.push(format!("could not resolve dependency {pid} for {}", instance.version)),
            }
        }
    }

    let total = install_map.len();
    let mut items = vec![];
    let mut installed = vec![];
    for (i, meta) in install_map.values().enumerate() {
        let file = primary_file(meta).ok_or_else(|| no_file_error(meta))?;
        let fname = safe_download_name(file)?;
        installed.push(fname.clone());
        items.push(
            DownloadItem::new(s(file, "url").unwrap_or_default(), mods_dir.join(&fname))
                .sha1(file_sha1(file))
                .size(file.get("size").and_then(Value::as_u64))
                .event(
                    ProgressChannel::Mod,
                    ProgressEvent {
                        preset: Some(pname.into()),
                        ..ProgressEvent::for_instance(instance_name)
                            .filename(&fname)
                            .index(i as u64)
                            .total(total as u64)
                    },
                ),
        );
    }
    engine.http().download_all(items, DownloadAllOptions::default()).await?;
    // install_preset is authoritative for its own projects: a version bump
    // renames the jar (sodium-fabric-0.8.7… -> …-0.8.14…), and leaving the old
    // file enabled would load two Sodium jars (duplicate mod id -> hard crash).
    // Superseded jars are DISABLED, not deleted, so the player can re-enable a
    // build they installed themselves. They are identified by sha1 through
    // Modrinth, not by filename: `ferritecore-9.0.0-fabric.jar` does not
    // contain the `ferrite-core` slug, and a filename heuristic could touch a
    // jar that is not ours. When the lookup is unavailable nothing is touched —
    // a stale jar is annoying, a wrongly disabled mod is not.
    for name in &installed {
        let _ = std::fs::remove_file(mods_dir.join(format!("{name}.disabled")));
    }
    let mut candidates: Vec<(String, String)> = vec![];
    for file in read_names(&mods_dir).into_iter().filter(|f| is_mod_file(f)) {
        if file.ends_with(".disabled") {
            continue;
        }
        if installed.iter().any(|n| n == &file) {
            continue;
        }
        if let Ok(hash) = crate::download::sha1_file(&mods_dir.join(&file)).await {
            candidates.push((file, hash));
        }
    }
    if !candidates.is_empty() {
        let hashes: Vec<String> = candidates.iter().map(|(_, h)| h.clone()).collect();
        if let Ok(by_hash) = post_version_files(engine, &hashes).await {
            for file in superseded_pinned_jars(&candidates, &by_hash, &pins) {
                if std::fs::rename(mods_dir.join(file), mods_dir.join(format!("{file}.disabled"))).is_ok() {
                    tracing::info!("[mods] disabled superseded pinned jar {file} in {}", instance.name);
                }
            }
        }
    }
    mod_progress(
        engine,
        ProgressEvent {
            preset: Some(pname.into()),
            ..ProgressEvent::for_instance(instance_name)
                .phase("done")
                .total(total as u64)
                .index(total as u64)
                .message(format!("installed {total} mods"))
        },
    );
    Ok(PresetInstallResult { installed, notes })
}

/// Filenames among `candidates` (name, sha1) that belong to a project the
/// preset already installed a newer build of, given Modrinth's hash ->
/// version map. Pure so the rule can be tested without a download.
fn superseded_pinned_jars<'a>(
    candidates: &'a [(String, String)],
    by_hash: &Map<String, Value>,
    pins: &[Pin],
) -> Vec<&'a str> {
    candidates
        .iter()
        .filter(|(_, hash)| {
            by_hash
                .get(hash)
                .and_then(|v| s(v, "project_id"))
                .is_some_and(|pid| pins.iter().any(|p| p.project_id == pid))
        })
        .map(|(file, _)| file.as_str())
        .collect()
}

/// Fabric refuses to boot when two enabled jars in `mods/` declare the same
/// mod id. Launchers up to 1.8.3 put two Sodium builds into the dynamically
/// pinned 1.21.2–1.21.8 instances (the preset's newest plus the one Iris
/// names), so a launch disables every older duplicate and keeps the newest.
/// Only duplicates whose versions both parse as semver are touched; anything
/// else is left for Fabric to report. Reads only each jar's central directory
/// and `fabric.mod.json`. Returns `(disabled, kept)` filename pairs.
pub fn disable_duplicate_mod_ids(mods_dir: &Path) -> Vec<(String, String)> {
    let mut by_id: IndexMap<String, Vec<(semver::Version, String)>> = IndexMap::new();
    let mut names: Vec<String> = read_names(mods_dir).into_iter().filter(|f| f.ends_with(".jar")).collect();
    names.sort();
    for name in names {
        let Some((id, version)) = fabric_mod_identity(&mods_dir.join(&name)) else { continue };
        if let Ok(v) = semver::Version::parse(&version) {
            by_id.entry(id).or_default().push((v, name));
        }
    }
    let mut out = vec![];
    for (_, mut jars) in by_id.into_iter().filter(|(_, j)| j.len() > 1) {
        jars.sort_by(|a, b| b.0.cmp_precedence(&a.0));
        let kept = jars[0].1.clone();
        for (_, stale) in &jars[1..] {
            if std::fs::rename(mods_dir.join(stale), mods_dir.join(format!("{stale}.disabled"))).is_ok() {
                out.push((stale.clone(), kept.clone()));
            }
        }
    }
    out
}

/// `(id, version)` from a jar's `fabric.mod.json` (None when absent/unreadable).
fn fabric_mod_identity(jar: &Path) -> Option<(String, String)> {
    use std::io::Read;
    let mut zip = zip::ZipArchive::new(std::fs::File::open(jar).ok()?).ok()?;
    let mut raw = String::new();
    zip.by_name("fabric.mod.json").ok()?.take(1 << 20).read_to_string(&mut raw).ok()?;
    let meta: Value = serde_json::from_str(&raw).ok()?;
    Some((s(&meta, "id")?, s(&meta, "version")?))
}

// ---------------------------------------------------------------------------
// Capture tools: Replay Mod + performance pins + default shader pack
// ---------------------------------------------------------------------------
//
// Replay Mod is GPL-3: it is downloaded from Modrinth at install time and
// NEVER bundled into the MIT espectral-menu jar or the app payload.

/// Modrinth project id of Replay Mod.
pub const REPLAY_MOD_PROJECT: &str = "Nv2fQJo5";
/// Preset name the capture-tools progress events carry.
pub const CAPTURE_PRESET: &str = "capture";

/// One pinned Replay Mod build (sha1-verified, 2.6.28 builds).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ReplayModPin {
    pub version_id: String,
    pub sha1: String,
    pub filename: String,
    pub version_number: String,
}

type ReplayPinRow = (&'static str, &'static str, &'static str, &'static str);

/// version -> (version_id, sha1, filename, version_number).
const REPLAY_PIN_ROWS: [(&str, ReplayPinRow); 3] = [
    ("1.21.11", ("KJkQjrpd", "745cc0e46c36f11d377fd4a38ec268791462398a", "replaymod-1.21.11-2.6.28.jar", "2.6.28")),
    ("26.2", ("eHbYuA7P", "4c0a9b4fa4852af576c20083c4f07e4fea1a32f0", "replaymod-26.2-2.6.28.jar", "2.6.28")),
    ("26.3", ("7c5mnPyr", "6e6cc19cb5b5a88c2c37dfe567c3d36685ba591b", "replaymod-26.3-2.6.28.jar", "2.6.28")),
];

/// Versions that have a Replay Mod pin (`Object.keys(REPLAY_MOD_PINS_BY_VERSION)`).
pub const REPLAY_MOD_PINNED_VERSIONS: [&str; 3] = ["1.21.11", "26.2", "26.3"];

/// Replay Mod pin for a version, or None when the bundle has no build for it.
pub fn replay_mod_pin(version: &str) -> Option<ReplayModPin> {
    let (_, (version_id, sha1, filename, version_number)) = REPLAY_PIN_ROWS.iter().find(|(v, _)| *v == version)?;
    Some(ReplayModPin {
        version_id: (*version_id).to_string(),
        sha1: (*sha1).to_string(),
        filename: (*filename).to_string(),
        version_number: (*version_number).to_string(),
    })
}

/// Replay Mod pin honouring the engine's `capture_pins` override (tests point
/// the pinned build at a mock origin).
fn replay_pin_for(engine: &Engine, version: &str) -> Option<ReplayModPin> {
    match engine.content_settings().capture_pins {
        Some(pins) => pins.into_iter().find(|(v, _)| v == version).map(|(_, p)| p),
        None => replay_mod_pin(version),
    }
}

/// True when capture tools can be enabled (Fabric + a Replay Mod pin).
pub fn supports_capture_tools(engine: &Engine, instance: &InstanceMeta) -> bool {
    instance.loader == Loader::Fabric && replay_pin_for(engine, &instance.version).is_some()
}

/// A shader pack shipped into `<gameDir>/shaderpacks/` (licences vary per
/// pack — never bundled).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ShaderPack {
    pub slug: String,
    pub project_id: String,
    pub version_id: String,
    pub version_number: String,
    pub filename: String,
    pub sha1: String,
    pub size: u64,
    pub url: String,
}

/// Complementary Reimagined r5.9.3: supports Iris 1.11.x and stays playable
/// on the low-end iGPU test box. `CAPTURE_SHADER_PACKS` is prettiest-first.
pub fn default_shader_pack() -> ShaderPack {
    ShaderPack {
        slug: "complementary-reimagined".into(),
        project_id: "HVnmMxH1".into(),
        version_id: "Bqen1mJX".into(),
        version_number: "r5.9.3".into(),
        filename: "ComplementaryReimagined_r5.9.3.zip".into(),
        sha1: "838139b54cddb56b2e83cd260d8efd960ac536d6".into(),
        size: 553_397,
        url: "https://cdn.modrinth.com/data/HVnmMxH1/versions/Bqen1mJX/ComplementaryReimagined_r5.9.3.zip".into(),
    }
}

/// MakeUp Ultra Fast 9.6: the fast pack used by live play and `record_*`
/// (cinematic `clip_render` output is frame-locked, so it keeps the pretty one).
pub fn fast_shader_pack() -> ShaderPack {
    ShaderPack {
        slug: "makeup-ultra-fast".into(),
        project_id: "izsIPI7a".into(),
        version_id: "t4YRxQug".into(),
        version_number: "9.6".into(),
        filename: "MakeUp-UltraFast-9.6.zip".into(),
        sha1: "e2a930f1ffb7ca6a56cf466c13c9e36193425a38".into(),
        size: 406_830,
        url: "https://cdn.modrinth.com/data/izsIPI7a/versions/t4YRxQug/MakeUp-UltraFast-9.6.zip".into(),
    }
}

/// Every pack capture tools installs, prettiest first (`CAPTURE_SHADER_PACKS`).
pub fn capture_shader_packs() -> Vec<ShaderPack> {
    vec![default_shader_pack(), fast_shader_pack()]
}

/// `CAPTURE_SHADER_PACKS.length`.
pub const CAPTURE_SHADER_PACKS_LEN: usize = 2;

/// Result of [`install_capture_tools`].
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CaptureToolsResult {
    pub replay_mod: String,
    pub performance: Vec<String>,
    pub shaderpacks: Vec<String>,
    pub iris_pack: String,
    pub notes: Vec<String>,
}

/// `{applied, pack}` from [`select_default_shader_pack`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ShaderSelection {
    pub applied: bool,
    pub pack: String,
}

/// Test/future-pin seam (JS `installCaptureTools(instance, opts)`).
#[doc(hidden)]
#[derive(Debug, Clone)]
pub struct CaptureToolsOptions {
    /// Packs to download; default [`capture_shader_packs`].
    pub packs: Option<Vec<ShaderPack>>,
    /// Replay build to install; default [`replay_mod_pin`] of the instance version.
    pub replay_pin: Option<ReplayModPin>,
}

/// A pinned artifact is a plain basename — never a path that could leave the
/// target dir (no separators, `..`, drive/stream colon, control characters,
/// a trailing dot/space Windows would strip, or a Windows device name such
/// as `con.jar`).
fn assert_safe_pinned_file_name<'a>(name: &'a str, label: &str) -> EngineResult<&'a str> {
    let bad = name.is_empty()
        || name.contains("..")
        || name.contains('/')
        || name.contains('\\')
        || name.starts_with('.')
        || !crate::mrpack::is_portable_segment(name)
        || Path::new(name).is_absolute();
    if bad {
        return Err(code_err(400, "invalid_filename", format!("{label} pins an unsafe filename: {name}")));
    }
    Ok(name)
}

/// The download destination name a Modrinth version file names (400
/// `invalid_filename` unless it is a plain basename): the API response is
/// remote data and becomes a path under the mods dir.
pub(crate) fn safe_download_name(f: &Value) -> EngineResult<String> {
    let name = file_name(f);
    assert_safe_pinned_file_name(&name, "Modrinth file")?;
    Ok(name)
}

/// Resolve the pinned Replay Mod build, cross-checked against the pin. The pin
/// — not the Modrinth response — is the trust anchor: verifying a download
/// against a sha1 the server itself supplied would accept any substituted jar,
/// so a renamed artifact or a changed hash is refused outright.
async fn pinned_replay_file(engine: &Engine, pin: &ReplayModPin) -> EngineResult<Value> {
    let meta = version_meta(engine, &pin.version_id).await?;
    if let Some(pid) = s(&meta, "project_id") {
        if pid != REPLAY_MOD_PROJECT {
            return Err(EngineError::other(format!(
                "Modrinth version {} belongs to project {pid}, not Replay Mod ({REPLAY_MOD_PROJECT})",
                pin.version_id
            )));
        }
    }
    let file = primary_file(&meta)
        .ok_or_else(|| EngineError::other(format!("Replay Mod build {} has no downloadable file", pin.version_id)))?;
    let fname = file_name(file);
    if fname != pin.filename {
        return Err(EngineError::other(format!(
            "Replay Mod build {} is served as {fname} but the pin says {}; \
             re-verify the build and update the pin",
            pin.version_id, pin.filename
        )));
    }
    if let Some(served) = file_sha1(file) {
        if served != pin.sha1 {
            return Err(EngineError::other(format!(
                "Replay Mod build {} sha1 is {served} but the pin says {}; \
                 re-verify the build and update the pin",
                pin.version_id, pin.sha1
            )));
        }
    }
    Ok(file.clone())
}

/// Iris' own config file (written by the game; keys are Java properties).
pub fn iris_properties_path(game_dir: &Path) -> PathBuf {
    game_dir.join("config").join("iris.properties")
}

/// File lines, or empty when it does not exist yet (corrupt is read as-is).
fn read_properties_lines(file: &Path) -> Vec<String> {
    std::fs::read_to_string(file)
        .map(|s| s.split('\n').map(|l| l.strip_suffix('\r').unwrap_or(l).to_string()).collect())
        .unwrap_or_default()
}

/// `{key, value}` for a data line; None for blanks/comments/other.
fn parse_property_line(line: &str) -> Option<(&str, &str)> {
    if line.is_empty() || line.starts_with('#') || line.starts_with('!') {
        return None;
    }
    let i = line.find('=')?;
    if i == 0 {
        return None;
    }
    Some((line[..i].trim(), &line[i + 1..]))
}

/// `key=value` value from the lines, last occurrence winning (Java semantics).
fn property_value<'a>(lines: &'a [String], key: &str) -> Option<&'a str> {
    lines.iter().rev().find_map(|l| parse_property_line(l).filter(|(k, _)| *k == key).map(|(_, v)| v))
}

/// Set `key=value`, replacing the last existing occurrence in place (so the
/// player's ordering and comments survive) and appending when absent. Any
/// other occurrence is dropped: Java properties read last-wins, so a stale
/// earlier duplicate would otherwise win over the value we just wrote.
pub(crate) fn set_property(lines: &mut Vec<String>, key: &str, value: &str) {
    let mut last = None;
    for (i, line) in lines.iter().enumerate() {
        if parse_property_line(line).is_some_and(|(k, _)| k == key) {
            last = Some(i);
        }
    }
    match last {
        None => lines.push(format!("{key}={value}")),
        Some(idx) => {
            lines[idx] = format!("{key}={value}");
            for i in (0..lines.len()).rev() {
                if i != idx && parse_property_line(&lines[i]).is_some_and(|(k, _)| k == key) {
                    lines.remove(i);
                }
            }
        }
    }
}

/// Pick the default shader pack for Iris, but only when the player has not
/// chosen one: a non-empty `pack` value other than `off` means the user (or a
/// previous capture-tools install) already decided, and overwriting it would
/// silently change their graphics.
///
/// The game rewrites iris.properties on exit, so this is a seed, not state.
pub fn select_default_shader_pack(game_dir: &Path, pack: &ShaderPack) -> EngineResult<ShaderSelection> {
    let file = iris_properties_path(game_dir);
    let mut lines = read_properties_lines(&file);
    let current = property_value(&lines, "shaderPack").unwrap_or_default().trim().to_string();
    if !current.is_empty() && !current.eq_ignore_ascii_case("off") {
        return Ok(ShaderSelection { applied: false, pack: current });
    }
    set_property(&mut lines, "shaderPack", &pack.filename);
    set_property(&mut lines, "enableShaders", "true");
    if let Some(dir) = file.parent() {
        std::fs::create_dir_all(dir)?;
    }
    // Write beside the file and rename over it: Iris (or the game) rewrites
    // this config on exit, and an in-place write interrupted mid-way would
    // leave the player's other graphics settings truncated.
    let tmp = {
        let mut s = file.as_os_str().to_owned();
        s.push(format!(".{}.tmp", std::process::id()));
        PathBuf::from(s)
    };
    std::fs::write(&tmp, format!("{}\n", lines.join("\n")))?;
    std::fs::rename(&tmp, &file)?;
    Ok(ShaderSelection { applied: true, pack: pack.filename.clone() })
}

/// Enable capture tools on an instance: install the pinned Replay Mod build
/// (sha1-verified), make sure the performance pins (Iris/Sodium and friends)
/// are present so shaders can actually run, and download the shipped shader
/// packs into `<gameDir>/shaderpacks/`.
///
/// Nothing is bundled: every artifact comes from Modrinth at install time.
/// A partial failure rolls the Replay Mod jar back and throws.
pub async fn install_capture_tools(engine: &Engine, instance: &InstanceMeta) -> EngineResult<CaptureToolsResult> {
    install_capture_tools_with(engine, instance, &CaptureToolsOptions { packs: None, replay_pin: None }).await
}

/// [`install_capture_tools`] with explicit pins (tests, future per-instance pins).
#[doc(hidden)]
pub async fn install_capture_tools_with(
    engine: &Engine,
    instance: &InstanceMeta,
    opts: &CaptureToolsOptions,
) -> EngineResult<CaptureToolsResult> {
    let packs = opts
        .packs
        .clone()
        .or_else(|| engine.content_settings().capture_shader_packs)
        .unwrap_or_else(capture_shader_packs);
    let pin = opts.replay_pin.clone().or_else(|| replay_pin_for(engine, &instance.version));
    let Some(pin) = pin.filter(|_| instance.loader == Loader::Fabric) else {
        return Err(code_err(
            400,
            "CAPTURE_TOOLS_UNSUPPORTED",
            format!(
                "capture tools need a Fabric instance on a version with a Replay Mod pin ({})",
                REPLAY_MOD_PINNED_VERSIONS.join(", ")
            ),
        ));
    };
    let game_dir = crate::instances::effective_game_dir(engine, instance);
    let mods_dir = game_dir.join("mods");
    let shader_dir = game_dir.join("shaderpacks");
    std::fs::create_dir_all(&mods_dir)?;

    mod_progress(
        engine,
        ProgressEvent {
            preset: Some(CAPTURE_PRESET.into()),
            ..ProgressEvent::for_instance(&instance.name)
                .phase("start")
                .total(3)
                .index(0)
                .message("installing capture tools (Replay Mod + shaders)")
        },
    );

    let mut installed_replay: Option<PathBuf> = None; // set once THIS call installed the jar
    let outcome = async {
        // 1. Replay Mod pin — exact build, sha1 verified against the PIN (not
        //    against the hash the same server handed us alongside the URL).
        let file = pinned_replay_file(engine, &pin).await?;
        let fname = assert_safe_pinned_file_name(&file_name(&file), "Replay Mod pin")?.to_string();
        let replay_dest = mods_dir.join(&fname);
        let already_pinned = replay_dest.exists()
            && crate::download::sha1_file(&replay_dest).await.ok().as_deref() == Some(pin.sha1.as_str());
        // A leftover `.disabled` twin would show as a second row in the mod
        // list and could be re-enabled over the verified jar.
        let disabled_twin = {
            let mut s = replay_dest.as_os_str().to_owned();
            s.push(".disabled");
            PathBuf::from(s)
        };
        let _ = std::fs::remove_file(disabled_twin);
        // A single artifact: download_file directly, so a sha1/size failure
        // reaches the PATCH response as "sha1 mismatch for <url>".
        let dl = crate::download::DownloadOptions {
            sha1: Some(pin.sha1.clone()),
            size: file.get("size").and_then(Value::as_u64),
            ..Default::default()
        };
        engine.http().download_file(&s(&file, "url").unwrap_or_default(), &replay_dest, &dl).await?;
        // download_file unlinks a mismatching .part and throws, so a bad hash
        // never reaches `dest`; assert it once more so a pre-existing jar with
        // the right name and the wrong bytes cannot be mistaken for the pin.
        if crate::download::sha1_file(&replay_dest).await.ok().as_deref() != Some(pin.sha1.as_str()) {
            let _ = std::fs::remove_file(&replay_dest);
            return Err(EngineError::other(format!(
                "Replay Mod {} failed sha1 verification after download",
                pin.version_number
            )));
        }
        if !already_pinned {
            installed_replay = Some(replay_dest);
        }
        let mut notes = vec![format!("replaymod {} installed", pin.version_number)];

        // 2. Performance pins (Iris + Sodium + friends). install_preset skips
        //    jars that already verify, so a second enable is a cheap no-op.
        let preset = install_preset(engine, &instance.name, ModPreset::Performance).await?;
        if !preset.installed.is_empty() {
            notes.push(format!("performance pins installed: {}", preset.installed.len()));
        }
        notes.extend(preset.notes.iter().cloned());

        // 3. Both shipped packs — plain zips in shaderpacks/, sha1-verified.
        std::fs::create_dir_all(&shader_dir)?;
        for pack in &packs {
            assert_safe_pinned_file_name(&pack.filename, "shader pack")?;
        }
        let items = packs
            .iter()
            .map(|pack| {
                DownloadItem::new(pack.url.clone(), shader_dir.join(&pack.filename))
                    .sha1(Some(pack.sha1.clone()))
                    .size(Some(pack.size))
                    .event(
                        ProgressChannel::Mod,
                        ProgressEvent {
                            preset: Some(CAPTURE_PRESET.into()),
                            ..ProgressEvent::for_instance(&instance.name).filename(&pack.filename)
                        },
                    )
            })
            .collect();
        engine.http().download_all(items, DownloadAllOptions { concurrency: Some(2), on_item: None }).await?;

        // 4. Iris selection: only when the player has no pack chosen yet.
        //    Prettiest-first, so [0] is the cinematic one.
        let preferred = packs.first().cloned().unwrap_or_else(default_shader_pack);
        let selection = select_default_shader_pack(&game_dir, &preferred)?;
        if selection.applied {
            notes.push(format!("iris shader pack set to {}", preferred.filename));
        }

        mod_progress(
            engine,
            ProgressEvent {
                preset: Some(CAPTURE_PRESET.into()),
                ..ProgressEvent::for_instance(&instance.name)
                    .phase("done")
                    .total(3)
                    .index(3)
                    .message("capture tools ready")
            },
        );
        Ok(CaptureToolsResult {
            replay_mod: fname,
            performance: preset.installed,
            shaderpacks: packs.iter().map(|p| p.filename.clone()).collect(),
            iris_pack: selection.pack,
            notes,
        })
    }
    .await;

    match outcome {
        Ok(r) => Ok(r),
        Err(err) => {
            // A jar this call installed but could not finish provisioning for
            // must not outlive the failure: the PATCH leaves `capture_tools`
            // false, so a leftover Replay Mod would record with the flag
            // reported off.
            if let Some(path) = installed_replay {
                let _ = std::fs::remove_file(path);
            }
            let msg = err.to_string();
            mod_progress(
                engine,
                ProgressEvent {
                    preset: Some(CAPTURE_PRESET.into()),
                    error: Some(msg.clone()),
                    ..ProgressEvent::for_instance(&instance.name).phase("error").message(msg)
                },
            );
            Err(err)
        }
    }
}

/// `replaymod*.jar[.disabled]`, case-insensitive.
static REPLAY_JAR_RE: std::sync::LazyLock<regex::Regex> =
    std::sync::LazyLock::new(|| regex::Regex::new(r"(?i)^replaymod([-.].*)?\.jar(\.disabled)?$").expect("valid regex"));

/// Disable capture tools: remove the Replay Mod jar only. Shader packs and the
/// Iris/Sodium performance pins stay — disabling captures should not strip the
/// user's graphics setup.
///
/// Matches the mod's own filename prefix rather than the single pinned
/// filename: an instance upgraded from an older Replay Mod build still holds
/// `replaymod-<ver>-<older>.jar`, and leaving it behind would keep recording
/// active after the user switched capture tools off.
pub async fn remove_capture_tools(engine: &Engine, instance: &InstanceMeta) -> EngineResult<Vec<String>> {
    let mods_dir = crate::instances::effective_mods_dir(engine, instance);
    let entries = match std::fs::read_dir(&mods_dir) {
        Ok(rd) => rd,
        // No mods dir yet is the normal "nothing installed" case. Any other
        // failure must surface: reporting success while the jar stays in place
        // would leave Replay Mod recording after the user turned captures off.
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(vec![]),
        Err(e) => return Err(e.into()),
    };
    let mut removed = vec![];
    for entry in entries {
        let entry = entry?;
        let name = entry.file_name().to_string_lossy().into_owned();
        if !REPLAY_JAR_RE.is_match(&name) {
            continue;
        }
        match std::fs::remove_file(entry.path()) {
            Ok(()) => removed.push(name),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {}
            Err(e) => return Err(e.into()),
        }
    }
    Ok(removed)
}

// ---------------------------------------------------------------------------
// Installed-mod detection (pure)
// ---------------------------------------------------------------------------

/// Filename plausibly belongs to the project slug (whole token / prefix, case-insensitive).
pub fn is_filename_for_slug(filename: &str, slug: &str) -> bool {
    let mut base = filename.to_lowercase();
    if let Some(b) = base.strip_suffix(".jar.disabled") {
        base = b.to_string();
    } else if let Some(b) = base.strip_suffix(".jar") {
        base = b.to_string();
    }
    let target = slug.to_lowercase();
    if base == target || base.starts_with(&format!("{target}-")) || base.starts_with(&format!("{target}_")) {
        return true;
    }
    base.split(['.', '_', '+', '-']).any(|t| t == target)
}

/// 'Ferrite Core' -> 'ferrite-core'.
pub fn slugify_title(title: &str) -> String {
    let mut out = String::new();
    let mut dash = false;
    for c in title.to_lowercase().chars() {
        if c.is_ascii_lowercase() || c.is_ascii_digit() {
            if dash && !out.is_empty() {
                out.push('-');
            }
            dash = false;
            out.push(c);
        } else {
            dash = true;
        }
    }
    out
}

/// *.jar / *.jar.disabled basenames ('.disabled' stripped); no network.
pub fn installed_mod_filenames(engine: &Engine, instance_name: &str) -> EngineResult<Vec<String>> {
    if !crate::util::is_valid_instance_name(instance_name) {
        return Err(code_err(409, "invalid_instance_name", format!("invalid instance name: {instance_name}")));
    }
    let dir = crate::instances::effective_game_dir_by_name(engine, instance_name).join("mods");
    Ok(read_names(&dir)
        .into_iter()
        .filter_map(|e| {
            if e.ends_with(".jar") {
                Some(e)
            } else {
                e.strip_suffix(".disabled").filter(|b| b.ends_with(".jar")).map(str::to_string)
            }
        })
        .collect())
}

// ---------------------------------------------------------------------------
// Modrinth search
// ---------------------------------------------------------------------------

/// Sort values Modrinth's `index` parameter accepts.
const SEARCH_SORTS: [&str; 5] = ["relevance", "downloads", "follows", "newest", "updated"];

/// Project types the browser searches, in the order the UI lists them.
const SEARCH_PROJECT_TYPES: [&str; 4] = ["mod", "resourcepack", "shader", "modpack"];

/// Loaders Iris runs on: shader searches narrow to Iris packs only for these.
const IRIS_LOADERS: [&str; 4] = ["fabric", "quilt", "forge", "neoforge"];

/// Project types a modrinth.com project link can name.
const MODRINTH_URL_TYPES: [&str; 6] = ["mod", "resourcepack", "shader", "modpack", "datapack", "plugin"];

/// How long a Modrinth search response is reused, and how many responses are kept.
const SEARCH_CACHE_TTL: std::time::Duration = std::time::Duration::from_secs(60);
const SEARCH_CACHE_MAX: usize = 32;

/// Category tags are refetched after this long.
const CATEGORY_TTL: std::time::Duration = std::time::Duration::from_secs(24 * 60 * 60);

/// Built-in category list, used when Modrinth cannot be reached (`modrinth_categories`). Captured
/// from `GET /v2/tag/category` on 2026-11-22, for the four browsable project types.
const STATIC_CATEGORIES: &[(&str, &str, &str)] = &[
    ("resourcepack", "128x", "resolutions"),
    ("resourcepack", "16x", "resolutions"),
    ("resourcepack", "256x", "resolutions"),
    ("resourcepack", "32x", "resolutions"),
    ("resourcepack", "48x", "resolutions"),
    ("resourcepack", "512x+", "resolutions"),
    ("resourcepack", "64x", "resolutions"),
    ("resourcepack", "8x-", "resolutions"),
    ("mod", "adventure", "categories"),
    ("modpack", "adventure", "categories"),
    ("shader", "atmosphere", "features"),
    ("resourcepack", "audio", "features"),
    ("resourcepack", "blocks", "features"),
    ("shader", "bloom", "features"),
    ("shader", "cartoon", "categories"),
    ("modpack", "challenging", "categories"),
    ("shader", "colored-lighting", "features"),
    ("modpack", "combat", "categories"),
    ("resourcepack", "combat", "categories"),
    ("resourcepack", "core-shaders", "features"),
    ("shader", "cursed", "categories"),
    ("resourcepack", "cursed", "categories"),
    ("mod", "cursed", "categories"),
    ("mod", "decoration", "categories"),
    ("resourcepack", "decoration", "categories"),
    ("mod", "economy", "categories"),
    ("resourcepack", "entities", "features"),
    ("resourcepack", "environment", "features"),
    ("mod", "equipment", "categories"),
    ("resourcepack", "equipment", "features"),
    ("shader", "fantasy", "categories"),
    ("shader", "foliage", "features"),
    ("resourcepack", "fonts", "features"),
    ("mod", "food", "categories"),
    ("mod", "game-mechanics", "categories"),
    ("resourcepack", "gui", "features"),
    ("shader", "high", "performance impact"),
    ("resourcepack", "items", "features"),
    ("modpack", "kitchen-sink", "categories"),
    ("mod", "library", "categories"),
    ("modpack", "lightweight", "categories"),
    ("resourcepack", "locale", "features"),
    ("shader", "low", "performance impact"),
    ("mod", "magic", "categories"),
    ("modpack", "magic", "categories"),
    ("mod", "management", "categories"),
    ("shader", "medium", "performance impact"),
    ("mod", "minigame", "categories"),
    ("mod", "mobs", "categories"),
    ("resourcepack", "modded", "categories"),
    ("resourcepack", "models", "features"),
    ("modpack", "multiplayer", "categories"),
    ("modpack", "optimization", "categories"),
    ("mod", "optimization", "categories"),
    ("shader", "path-tracing", "features"),
    ("shader", "pbr", "features"),
    ("shader", "potato", "performance impact"),
    ("modpack", "quests", "categories"),
    ("shader", "realistic", "categories"),
    ("resourcepack", "realistic", "categories"),
    ("shader", "reflections", "features"),
    ("shader", "screenshot", "performance impact"),
    ("shader", "semi-realistic", "categories"),
    ("shader", "shadows", "features"),
    ("resourcepack", "simplistic", "categories"),
    ("mod", "social", "categories"),
    ("mod", "storage", "categories"),
    ("modpack", "technology", "categories"),
    ("mod", "technology", "categories"),
    ("resourcepack", "themed", "categories"),
    ("mod", "transportation", "categories"),
    ("resourcepack", "tweaks", "categories"),
    ("mod", "utility", "categories"),
    ("resourcepack", "utility", "categories"),
    ("resourcepack", "vanilla-like", "categories"),
    ("shader", "vanilla-like", "categories"),
    ("mod", "worldgen", "categories"),
];

/// Installed-project lookup of an instance: resolved project ids, plus the jar names that could not
/// be resolved (those fall back to slug/title matching).
type InstalledSet = (HashSet<String>, Vec<String>);

/// Validate a browser project type; None or empty means `mod`.
fn normalize_project_type(raw: Option<&str>) -> EngineResult<&'static str> {
    let wanted = raw.map(str::trim).filter(|t| !t.is_empty()).unwrap_or("mod");
    SEARCH_PROJECT_TYPES
        .iter()
        .copied()
        .find(|t| *t == wanted)
        .ok_or_else(|| code_err(400, "invalid_project_type", format!("unknown project type: {wanted}")))
}

/// Modrinth search facets. Groups are ANDed; a group with several entries is ORed (the category
/// selection). Mods filter by loader and hide server-only mods, modpacks filter by loader, shaders
/// narrow to Iris packs on Iris-capable loaders, and resource packs have no loader facet at all.
fn search_facets(
    project_type: &str,
    loader: Option<&str>,
    version: Option<&str>,
    any_version: bool,
    include_server_only: bool,
    categories: &[String],
) -> Value {
    let mut groups = vec![json!([format!("project_type:{project_type}")])];
    match project_type {
        "mod" | "modpack" => {
            if let Some(l) = loader {
                groups.push(json!([format!("categories:{l}")]));
            }
            if project_type == "mod" && !include_server_only {
                groups.push(json!(["client_side!=unsupported"]));
            }
        }
        "shader" if loader.is_some_and(|l| IRIS_LOADERS.contains(&l)) => {
            groups.push(json!(["categories:iris"]));
        }
        _ => {}
    }
    if !any_version {
        if let Some(v) = version {
            groups.push(json!([format!("versions:{v}")]));
        }
    }
    if !categories.is_empty() {
        groups.push(Value::Array(categories.iter().map(|c| Value::String(format!("categories:{c}"))).collect()));
    }
    Value::Array(groups)
}

/// String entries of `v[key]` (absent or not an array = empty).
fn string_list(v: &Value, key: &str) -> Vec<String> {
    v.get(key)
        .and_then(Value::as_array)
        .map(|a| a.iter().filter_map(|x| x.as_str().map(str::to_string)).collect())
        .unwrap_or_default()
}

/// Card data of one Modrinth search hit (`installed` is filled in by the caller).
fn search_hit_project(hit: &Value) -> ModrinthProject {
    ModrinthProject {
        project_id: s(hit, "project_id").unwrap_or_default(),
        slug: s(hit, "slug").unwrap_or_default(),
        title: s(hit, "title").unwrap_or_default(),
        description: s(hit, "description").unwrap_or_default(),
        icon_url: s(hit, "icon_url"),
        downloads: hit.get("downloads").and_then(Value::as_u64).unwrap_or(0),
        game_versions: string_list(hit, "versions"),
        latest_version_number: s(hit, "latest_version").unwrap_or_default(),
        installed: None,
        client_side: s(hit, "client_side"),
        server_side: s(hit, "server_side"),
        project_type: s(hit, "project_type").unwrap_or_default(),
        author: s(hit, "author").unwrap_or_default(),
        categories: string_list(hit, "categories"),
        date_modified: s(hit, "date_modified").unwrap_or_default(),
        follows: hit.get("follows").and_then(Value::as_u64).unwrap_or(0),
        pinned: false,
    }
}

/// Whether a project is installed: its id is among the resolved jars, or an unresolved jar's name
/// matches the project's slug or title.
fn installed_match(installed: &InstalledSet, project_id: &str, slug: &str, title: &str) -> bool {
    let (pids, unresolved) = installed;
    if pids.contains(project_id) {
        return true;
    }
    let slug_t = slugify_title(title);
    unresolved.iter().any(|f| is_filename_for_slug(f, slug) || is_filename_for_slug(f, &slug_t))
}

fn search_cache_get(engine: &Engine, url: &str) -> Option<Value> {
    let mut cache = engine.content_state().search_cache.lock().unwrap_or_else(|p| p.into_inner());
    cache.retain(|(_, at, _)| at.elapsed() < SEARCH_CACHE_TTL);
    let pos = cache.iter().position(|(key, _, _)| key.as_str() == url)?;
    let entry = cache.remove(pos);
    let data = entry.2.clone();
    cache.insert(0, entry);
    Some(data)
}

fn search_cache_put(engine: &Engine, url: String, data: Value) {
    let mut cache = engine.content_state().search_cache.lock().unwrap_or_else(|p| p.into_inner());
    cache.retain(|(key, at, _)| *key != url && at.elapsed() < SEARCH_CACHE_TTL);
    cache.insert(0, (url, std::time::Instant::now(), data));
    cache.truncate(SEARCH_CACHE_MAX);
}

/// Official Espectral mod pinned to the top of Modrinth explore / matching search.
pub const PINNED_MODRINTH_SEARCH_SLUG: &str = "espectral-overlays";

fn should_pin_espectral_overlays(query: &str) -> bool {
    let q = query.trim().to_lowercase();
    if q.is_empty() {
        return true;
    }
    const HAYSTACK: &str = "espectral-overlays espectral overlays ribbons cintas resourcepack uhc";
    q.split_whitespace().all(|tok| HAYSTACK.contains(tok))
}

async fn fetch_pinned_modrinth_project(
    engine: &Engine,
    version: Option<&str>,
    any_version: bool,
    loader: Option<&str>,
    categories: &[String],
) -> Option<ModrinthProject> {
    let url = format!("{}/project/{PINNED_MODRINTH_SEARCH_SLUG}", api(engine));
    let data = match search_cache_get(engine, &url) {
        Some(cached) => cached,
        None => {
            let fresh = fetch_json_with_retry(engine, &url, 0).await.ok()?;
            search_cache_put(engine, url, fresh.clone());
            fresh
        }
    };
    if let Some(pt) = s(&data, "project_type") {
        if pt != "mod" {
            return None;
        }
    }
    let loaders = string_list(&data, "loaders");
    if let Some(l) = loader.filter(|l| !l.is_empty()) {
        if !loaders.iter().any(|x| x.eq_ignore_ascii_case(l)) {
            return None;
        }
    }
    let game_versions = string_list(&data, "game_versions");
    if !any_version {
        if let Some(v) = version.filter(|v| !v.is_empty()) {
            if !game_versions.iter().any(|x| x == v) {
                return None;
            }
        }
    }
    let mut project_cats = string_list(&data, "categories");
    for extra in string_list(&data, "additional_categories") {
        if !project_cats.contains(&extra) {
            project_cats.push(extra);
        }
    }
    if !categories.iter().all(|c| project_cats.iter().any(|p| p.eq_ignore_ascii_case(c))) {
        return None;
    }
    let project_id = s(&data, "id")?;
    let slug = s(&data, "slug").unwrap_or_else(|| PINNED_MODRINTH_SEARCH_SLUG.to_string());
    let title = s(&data, "title")?;
    Some(ModrinthProject {
        project_id,
        slug,
        title,
        description: s(&data, "description").unwrap_or_default(),
        icon_url: s(&data, "icon_url"),
        downloads: data.get("downloads").and_then(Value::as_u64).unwrap_or(0),
        game_versions,
        latest_version_number: String::new(),
        installed: None,
        client_side: s(&data, "client_side"),
        server_side: s(&data, "server_side"),
        project_type: "mod".to_string(),
        author: "Espectral".to_string(),
        categories: project_cats,
        date_modified: s(&data, "updated").unwrap_or_default(),
        follows: data.get("followers").and_then(Value::as_u64).unwrap_or(0),
        pinned: true,
    })
}

/// Browse Modrinth (12 per page). Empty query = explore (`index=downloads`); a real query ranks by
/// `index=relevance` unless `sort` names a valid index. Server-only mods are hidden unless
/// `include_server_only`. Raw responses are cached for `SEARCH_CACHE_TTL`; installed flags (mods
/// only) are computed after the cache, so they always reflect the disk.
pub async fn search_modrinth(engine: &Engine, query: &ModrinthSearchQuery) -> EngineResult<ModrinthSearchResult> {
    let project_type = normalize_project_type(query.project_type.as_deref())?;
    let text = query.q.trim();
    let version = query.version.as_deref().map(str::trim).filter(|v| !v.is_empty());
    let loader = query.loader.as_deref().map(str::trim).filter(|v| !v.is_empty());
    let instance = query.instance.as_deref().map(str::trim).filter(|v| !v.is_empty());
    // Sorted and de-duplicated so the same selection always produces the same request URL (cache key).
    let mut categories: Vec<String> =
        query.categories.iter().map(|c| c.trim().to_string()).filter(|c| !c.is_empty()).collect();
    categories.sort();
    categories.dedup();
    let facets =
        search_facets(project_type, loader, version, query.any_version, query.include_server_only, &categories);
    let index = match query.sort.as_deref().filter(|s| SEARCH_SORTS.contains(s)) {
        Some(s) => s,
        None if text.is_empty() => "downloads",
        None => "relevance",
    };
    let params = url::form_urlencoded::Serializer::new(String::new())
        .append_pair("query", text)
        .append_pair("facets", &facets.to_string())
        .append_pair("limit", "12")
        .append_pair("offset", &query.offset.to_string())
        .append_pair("index", index)
        .finish();
    let url = format!("{}/search?{params}", api(engine));
    let data = match search_cache_get(engine, &url) {
        Some(cached) => cached,
        None => {
            let fresh = match fetch_json_with_retry(engine, &url, 2).await {
                Ok(d) => d,
                Err(err) => {
                    let status = if let EngineError::Http(h) = &err { h.status().unwrap_or(502) } else { 502 };
                    return Err(EngineError::api(
                        status,
                        "MODRINTH_SEARCH_FAILED",
                        format!("Modrinth search failed: {err}"),
                    ));
                }
            };
            search_cache_put(engine, url, fresh.clone());
            fresh
        }
    };
    let mut results: Vec<ModrinthProject> = data
        .get("hits")
        .and_then(Value::as_array)
        .map(|hits| hits.iter().map(search_hit_project).collect())
        .unwrap_or_default();
    if project_type == "mod" && should_pin_espectral_overlays(text) {
        if query.offset == 0 {
            if let Some(pinned) =
                fetch_pinned_modrinth_project(engine, version, query.any_version, loader, &categories).await
            {
                results.retain(|h| {
                    h.project_id != pinned.project_id && !h.slug.eq_ignore_ascii_case(PINNED_MODRINTH_SEARCH_SLUG)
                });
                results.insert(0, pinned);
                if results.len() > 12 {
                    results.truncate(12);
                }
            }
        } else {
            results.retain(|h| !h.slug.eq_ignore_ascii_case(PINNED_MODRINTH_SEARCH_SLUG));
        }
    }
    if let Some(name) = instance.filter(|_| project_type == "mod") {
        let installed = installed_project_ids_fast(engine, name).await?;
        for hit in &mut results {
            hit.installed = Some(installed_match(&installed, &hit.project_id, &hit.slug, &hit.title));
        }
    }
    let total = data.get("total_hits").and_then(Value::as_u64).unwrap_or(0).max(results.len() as u64);
    Ok(ModrinthSearchResult { results, total, offset: query.offset, limit: 12 })
}

/// `GET /v2/tag/category` as (project type, category). None when Modrinth is unreachable or the
/// body is not a list; the caller then serves the built-in list.
async fn fetch_category_tags(engine: &Engine) -> Option<Vec<(String, ModrinthCategory)>> {
    let url = format!("{}/tag/category", api(engine));
    let Ok(Value::Array(items)) = fetch_json_with_retry(engine, &url, 1).await else {
        return None;
    };
    Some(
        items
            .iter()
            .filter_map(|item| {
                let name = s(item, "name")?;
                let project_type = s(item, "project_type")?;
                let icon_svg = s(item, "icon").filter(|i| !i.trim().is_empty());
                let header = s(item, "header").unwrap_or_default();
                Some((project_type, ModrinthCategory { name, icon_svg, header }))
            })
            .collect(),
    )
}

/// Modrinth tags of one project type. Cached for `CATEGORY_TTL`; a built-in list (not cached, so the
/// next call retries) when Modrinth is unreachable.
pub async fn modrinth_categories(engine: &Engine, project_type: &str) -> EngineResult<Vec<ModrinthCategory>> {
    let project_type = normalize_project_type(Some(project_type))?;
    let cached = engine
        .content_state()
        .category_tags
        .lock()
        .unwrap_or_else(|p| p.into_inner())
        .as_ref()
        .filter(|(at, _)| at.elapsed() < CATEGORY_TTL)
        .map(|(_, tags)| tags.clone());
    let tags = match cached {
        Some(tags) => tags,
        None => match fetch_category_tags(engine).await {
            Some(tags) => {
                *engine.content_state().category_tags.lock().unwrap_or_else(|p| p.into_inner()) =
                    Some((std::time::Instant::now(), tags.clone()));
                tags
            }
            None => return Ok(static_categories(project_type)),
        },
    };
    Ok(tags.into_iter().filter(|(t, _)| t.as_str() == project_type).map(|(_, c)| c).collect())
}

fn static_categories(project_type: &str) -> Vec<ModrinthCategory> {
    STATIC_CATEGORIES
        .iter()
        .filter(|(t, _, _)| *t == project_type)
        .map(|(_, name, header)| ModrinthCategory {
            name: name.to_string(),
            icon_svg: None,
            header: header.to_string(),
        })
        .collect()
}

/// Newest release of a project's listed versions (any Minecraft version); when it has no release,
/// the newest build of any type. Modrinth lists versions newest first.
async fn latest_modpack_version(engine: &Engine, project_id: &str) -> EngineResult<Value> {
    let url = format!("{}/project/{}/version", api(engine), encode_uri_component(project_id));
    let Value::Array(list) = fetch_json_with_retry(engine, &url, 2).await? else {
        return Err(code_err(502, "MODRINTH_PROJECT_FAILED", "unexpected version list from Modrinth"));
    };
    let listed: Vec<Value> = list
        .into_iter()
        .filter(|v| {
            matches!(v.get("status").and_then(Value::as_str), Some("listed") | Some("approved") | None)
                && primary_file(v).is_some()
        })
        .collect();
    listed
        .iter()
        .find(|v| s(v, "version_type").as_deref() == Some("release"))
        .or(listed.first())
        .cloned()
        .ok_or_else(|| code_err(404, "MODPACK_VERSION_NOT_FOUND", format!("no downloadable version of {project_id}")))
}

/// Install a Modrinth modpack as a new instance. `version_id` None = the newest release. The
/// `.mrpack` is downloaded SHA-1 verified into `cache/mrpacks/` and imported like a local file.
pub async fn install_modrinth_modpack(
    engine: &Engine,
    project_id: &str,
    version_id: Option<&str>,
    memory_mb: Option<u32>,
) -> EngineResult<crate::mrpack::MrpackImport> {
    let version = match version_id {
        Some(vid) => {
            let meta = version_meta(engine, vid).await?;
            if s(&meta, "project_id").as_deref() != Some(project_id) {
                return Err(code_err(
                    400,
                    "modpack_version_mismatch",
                    format!("version {vid} does not belong to project {project_id}"),
                ));
            }
            meta
        }
        None => latest_modpack_version(engine, project_id).await?,
    };
    let file = primary_file(&version).ok_or_else(|| no_file_error(&version))?;
    let fname = safe_download_name(file)?;
    if !fname.to_ascii_lowercase().ends_with(".mrpack") {
        return Err(code_err(400, "not_a_modpack", format!("{fname} is not a .mrpack file")));
    }
    let sha1 = file_sha1(file)
        .ok_or_else(|| code_err(502, "MODPACK_HASH_MISSING", "Modrinth gave no SHA-1 for the modpack file"))?;
    let size = file.get("size").and_then(Value::as_u64);
    let path = crate::mrpack::fetch_modrinth_mrpack(engine, &s(file, "url").unwrap_or_default(), &sha1, size).await?;
    crate::mrpack::import_mrpack(engine, &path.to_string_lossy(), memory_mb, None).await
}

/// `(project_type, slug)` of a pasted modrinth.com project link (`https://modrinth.com/mod/sodium`,
/// `www.` allowed). Anything after the slug (versions, query, fragment) is ignored.
pub fn parse_modrinth_url(text: &str) -> Option<(String, String)> {
    let url = url::Url::parse(text.trim()).ok()?;
    if !matches!(url.scheme(), "https" | "http") {
        return None;
    }
    if !matches!(url.host_str(), Some("modrinth.com") | Some("www.modrinth.com")) {
        return None;
    }
    let mut segments = url.path_segments()?;
    let project_type = segments.next()?;
    let slug = segments.next()?;
    let slug_ok = !slug.is_empty() && slug.chars().all(|c| c.is_ascii_alphanumeric() || "-_.".contains(c));
    (MODRINTH_URL_TYPES.contains(&project_type) && slug_ok).then(|| (project_type.to_string(), slug.to_string()))
}

/// Modrinth project detail for the modal. `instance_name` limits the versions to the instance's
/// Minecraft version (and loader for mods and modpacks) and fills the `installed` flags, which are
/// only tracked for mods.
pub async fn modrinth_project_detail(
    engine: &Engine,
    id_or_slug: &str,
    instance_name: Option<&str>,
) -> EngineResult<ModrinthProjectDetail> {
    let key = id_or_slug.trim();
    if key.is_empty() || !key.chars().all(|c| c.is_ascii_alphanumeric() || "-_.".contains(c)) {
        return Err(code_err(400, "invalid_project_id", format!("invalid project id or slug: {id_or_slug}")));
    }
    let project_url = format!("{}/project/{}", api(engine), encode_uri_component(key));
    let project = fetch_json_with_retry(engine, &project_url, 2).await.map_err(|err| {
        let status = if let EngineError::Http(h) = &err { h.status().unwrap_or(502) } else { 502 };
        code_err(status, "MODRINTH_PROJECT_FAILED", format!("Modrinth project lookup failed: {err}"))
    })?;
    let id = s(&project, "id").unwrap_or_else(|| key.to_string());
    let slug = s(&project, "slug").unwrap_or_default();
    let project_type = s(&project, "project_type").unwrap_or_default();
    let title = s(&project, "title").unwrap_or_default();
    // The author name is cosmetic: a failed team lookup leaves it empty, like project titles.
    let team_url = format!("{}/project/{}/team", api(engine), encode_uri_component(&id));
    let author = fetch_json_with_retry(engine, &team_url, 1)
        .await
        .ok()
        .and_then(|team| {
            let members = team.as_array()?;
            let owner = members.iter().find(|m| s(m, "role").as_deref() == Some("owner")).or(members.first())?;
            s(owner.get("user")?, "username")
        })
        .unwrap_or_default();

    let mut params: Vec<String> = Vec::new();
    let mut installed = false;
    let mut installed_version_ids: HashSet<String> = HashSet::new();
    if let Some(name) = instance_name {
        let inst = crate::resolver::load_instance_meta(engine, name)?;
        params.push(format!("game_versions={}", encode_uri_component(&json!([inst.version]).to_string())));
        if matches!(project_type.as_str(), "mod" | "modpack") {
            let loader = inst.loader.content_loader();
            params.push(format!("loaders={}", encode_uri_component(&json!([loader]).to_string())));
        }
        if project_type == "mod" {
            let set = installed_project_ids_fast(engine, name).await?;
            installed = installed_match(&set, &id, &slug, &title);
            let mods_dir = effective_mods_dir(engine, &inst);
            let files: Vec<String> = read_names(&mods_dir).into_iter().filter(|f| is_mod_file(f)).collect();
            installed_version_ids = installed_version_docs(engine, &mods_dir, &files)
                .await
                .unwrap_or_default()
                .iter()
                .filter_map(|d| s(d, "id"))
                .collect();
        }
    }
    let versions_url = format!(
        "{}/project/{}/version{}",
        api(engine),
        encode_uri_component(&id),
        if params.is_empty() { String::new() } else { format!("?{}", params.join("&")) }
    );
    let versions: Vec<ModVersionItem> = match fetch_json_with_retry(engine, &versions_url, 2).await? {
        Value::Array(list) => list
            .iter()
            .filter(|v| {
                matches!(v.get("status").and_then(Value::as_str), Some("listed") | Some("approved") | None)
                    && primary_file(v).is_some()
            })
            .map(|v| {
                let version_id = s(v, "id").unwrap_or_default();
                ModVersionItem {
                    installed: installed_version_ids.contains(&version_id),
                    version_number: s(v, "version_number").unwrap_or_default(),
                    name: s(v, "name").unwrap_or_default(),
                    version_type: s(v, "version_type").unwrap_or_else(|| "release".to_string()),
                    date_published: s(v, "date_published").unwrap_or_default(),
                    filename: primary_file(v).map(file_name).unwrap_or_default(),
                    version_id,
                }
            })
            .collect(),
        _ => Vec::new(),
    };
    let gallery = project
        .get("gallery")
        .and_then(Value::as_array)
        .map(|items| {
            items
                .iter()
                .filter_map(|g| {
                    Some(ModrinthGalleryItem {
                        url: s(g, "url")?,
                        title: s(g, "title").unwrap_or_default(),
                        description: s(g, "description").unwrap_or_default(),
                        featured: g.get("featured").and_then(Value::as_bool).unwrap_or(false),
                    })
                })
                .collect()
        })
        .unwrap_or_default();
    Ok(ModrinthProjectDetail {
        project_url: format!("https://modrinth.com/{project_type}/{slug}"),
        description: s(&project, "description").unwrap_or_default(),
        body: s(&project, "body").unwrap_or_default(),
        icon_url: s(&project, "icon_url").filter(|u| !u.is_empty()),
        downloads: project.get("downloads").and_then(Value::as_u64).unwrap_or(0),
        followers: project.get("followers").and_then(Value::as_u64).unwrap_or(0),
        updated: s(&project, "updated").unwrap_or_default(),
        license_id: project.pointer("/license/id").and_then(Value::as_str).unwrap_or_default().to_string(),
        client_side: s(&project, "client_side").unwrap_or_default(),
        server_side: s(&project, "server_side").unwrap_or_default(),
        categories: string_list(&project, "categories"),
        gallery,
        source_url: s(&project, "source_url"),
        issues_url: s(&project, "issues_url"),
        wiki_url: s(&project, "wiki_url"),
        versions,
        installed,
        project_id: id,
        slug,
        project_type,
        title,
        author,
    })
}

// ---------------------------------------------------------------------------
// Single-mod install with dependencies
// ---------------------------------------------------------------------------

async fn post_version_files(engine: &Engine, hashes: &[String]) -> Result<Map<String, Value>, Option<u16>> {
    let url = format!("{}/version_files", api(engine));
    let res = engine
        .http()
        .client()
        .post(&url)
        .header("Content-Type", "application/json")
        .body(json!({ "hashes": hashes, "algorithm": "sha1" }).to_string())
        .send()
        .await
        .map_err(|_| None)?;
    if !res.status().is_success() {
        return Err(Some(res.status().as_u16()));
    }
    match res.json::<Value>().await {
        Ok(Value::Object(m)) => Ok(m),
        Ok(_) => Ok(Map::new()),
        Err(_) => Err(None),
    }
}

/// Modrinth version records of the jars already in the mods dir (one batched lookup by sha1);
/// None when the lookup fails. Each record carries `project_id` and `dependencies`.
async fn installed_version_docs(engine: &Engine, mods_dir: &Path, files: &[String]) -> Option<Vec<Value>> {
    let mut hashes = vec![];
    for f in files {
        if let Ok(h) = crate::download::sha1_file(&mods_dir.join(f)).await {
            hashes.push(h);
        }
    }
    if hashes.is_empty() {
        return Some(vec![]);
    }
    let by_hash = post_version_files(engine, &hashes).await.ok()?;
    Some(by_hash.values().cloned().collect())
}

/// Project ids of the jars already in the mods dir; None when the lookup fails.
async fn installed_project_ids(engine: &Engine, mods_dir: &Path, files: &[String]) -> Option<HashSet<String>> {
    let docs = installed_version_docs(engine, mods_dir, files).await?;
    Some(docs.iter().filter_map(|v| s(v, "project_id")).collect())
}

/// sha1 of a mod jar, memoized on `ContentState::jar_sha1` by
/// (path, mtime, len) so repeated searches skip re-hashing unchanged jars.
async fn jar_sha1_cached(engine: &Engine, path: &Path) -> Option<String> {
    let meta = std::fs::metadata(path).ok()?;
    let mtime = meta.modified().ok()?;
    let len = meta.len();
    if let Some(hit) = engine
        .content_state()
        .jar_sha1
        .lock()
        .unwrap_or_else(|p| p.into_inner())
        .get(path)
        .filter(|cached| (cached.0, cached.1) == (mtime, len))
    {
        return Some(hit.2.clone());
    }
    let sha1 = crate::download::sha1_file(path).await.ok()?;
    engine
        .content_state()
        .jar_sha1
        .lock()
        .unwrap_or_else(|p| p.into_inner())
        .insert(path.to_path_buf(), (mtime, len, sha1.clone()));
    Some(sha1)
}

/// Project ids of the jars already in the instance's mods dir, plus the base
/// filenames that could NOT be resolved (callers fall back to slug matching
/// only for those). Resolution order: cached sha1 -> `POST /version_files`
/// (`ContentState::sha1_versions`), then the offline `fabric.mod.json` id ->
/// `KNOWN_MODRINTH_IDS` map. Everything is error-tolerant: a failed lookup
/// leaves the jar unresolved instead of dropping it.
async fn installed_project_ids_fast(
    engine: &Engine,
    instance_name: &str,
) -> EngineResult<(HashSet<String>, Vec<String>)> {
    if !crate::util::is_valid_instance_name(instance_name) {
        return Err(code_err(409, "invalid_instance_name", format!("invalid instance name: {instance_name}")));
    }
    let mods_dir = crate::instances::effective_game_dir_by_name(engine, instance_name).join("mods");
    let on_disk: Vec<String> = read_names(&mods_dir).into_iter().filter(|f| is_mod_file(f)).collect();
    let mut pairs: Vec<(String, String, String)> = vec![]; // (sha1, on-disk name, base filename)
    let mut unresolved: Vec<String> = vec![];
    for file in &on_disk {
        let base = file.strip_suffix(".disabled").unwrap_or(file).to_string();
        match jar_sha1_cached(engine, &mods_dir.join(file)).await {
            Some(h) => pairs.push((h, file.clone(), base)),
            None => unresolved.push(base),
        }
    }
    let by_hash = cached_version_files(engine, &pairs.iter().map(|(h, ..)| h.clone()).collect::<Vec<_>>()).await;
    let mut pids = HashSet::new();
    for (hash, file, base) in pairs {
        let pid = by_hash.get(&hash).and_then(|v| v.as_ref()).and_then(|m| s(m, "project_id"));
        match pid {
            Some(p) => {
                pids.insert(p);
            }
            // Offline or unknown on Modrinth: the jar's own mod id may still
            // map to a known project; whatever remains falls back to slugs.
            None => {
                let known = crate::fabric_compat::read_fabric_jar(&mods_dir.join(&file), &base, true)
                    .and_then(|jar| crate::fabric_compat::known_modrinth_for_id(&jar.root.id))
                    .map(|(pid, _)| pid.to_string());
                match known {
                    Some(p) => {
                        pids.insert(p);
                    }
                    None => unresolved.push(base),
                }
            }
        }
    }
    Ok((pids, unresolved))
}
/// project id -> title (cosmetic; never fails).
async fn project_titles(engine: &Engine, ids: &[String]) -> IndexMap<String, String> {
    let mut unique: IndexSet<String> = IndexSet::new();
    for id in ids.iter().filter(|i| !i.is_empty()) {
        unique.insert(id.clone());
    }
    let mut out = IndexMap::new();
    if unique.is_empty() {
        return out;
    }
    let list: Vec<&String> = unique.iter().collect();
    let url = format!("{}/projects?ids={}", api(engine), encode_uri_component(&json!(list).to_string()));
    if let Ok(Value::Array(projects)) = fetch_json_with_retry(engine, &url, 1).await {
        for p in projects {
            if let (Some(id), Some(title)) = (s(&p, "id"), s(&p, "title")) {
                out.insert(id, title);
            }
        }
    }
    out
}

/// planModInstall() result.
#[derive(Debug, Clone)]
pub struct ModPlan {
    pub root: Value,
    /// (project id, version meta), root first.
    pub installs: Vec<(String, Value)>,
    pub project: ModRef,
    pub dependencies: Vec<ModDependencyRef>,
    pub missing: Vec<ModRef>,
    pub optional: Vec<ModRef>,
    pub conflicts: Vec<ModRef>,
}

/// Work out what installing `project_id` means (installs / missing / optional / conflicts).
pub async fn plan_mod_install(
    engine: &Engine,
    instance: &InstanceMeta,
    project_id: &str,
    loader: &str,
) -> EngineResult<ModPlan> {
    plan_mod_install_opts(engine, instance, project_id, loader, None, &[]).await
}

fn require_java_mods(instance: &InstanceMeta) -> EngineResult<()> {
    if instance.loader == Loader::Mako {
        return Err(code_err(400, "MAKO_NO_MODS", "Mako Native does not load Java mods"));
    }
    Ok(())
}

/// `plan_mod_install` with the pre-install modal's selections:
/// `version_id` pins the root build (it must belong to `project_id`) and
/// `include_optional` lists the optional dependency project ids the player
/// checked, which then become installs instead of suggestions.
async fn plan_mod_install_opts(
    engine: &Engine,
    instance: &InstanceMeta,
    project_id: &str,
    loader: &str,
    version_id: Option<&str>,
    include_optional: &[String],
) -> EngineResult<ModPlan> {
    require_java_mods(instance)?;
    let not_found = |msg: String| code_err(404, "MOD_NOT_FOUND_FOR_VERSION", msg);
    let root = match version_id {
        Some(vid) => {
            let Ok(meta) = version_meta(engine, vid).await else {
                return Err(not_found(format!("version {vid} not found")));
            };
            if s(&meta, "project_id").is_some_and(|p| p != project_id) {
                return Err(not_found(format!("version {vid} does not belong to project {project_id}")));
            }
            meta
        }
        None => best_version_for_cached(engine, project_id, &instance.version, loader)
            .await
            .ok_or_else(|| not_found(format!("no {loader} build of project {project_id} for {}", instance.version)))?,
    };
    if primary_file(&root).is_none() {
        return Err(not_found(format!("project {project_id} has no downloadable file")));
    }
    let mods_dir = effective_mods_dir(engine, instance);
    let files: Vec<String> = read_names(&mods_dir).into_iter().filter(|f| is_mod_file(f)).collect();
    let installed_docs = installed_version_docs(engine, &mods_dir, &files).await;
    let installed_ids: Option<HashSet<String>> =
        installed_docs.as_ref().map(|docs| docs.iter().filter_map(|v| s(v, "project_id")).collect());
    let on_disk: HashSet<String> = files.iter().map(|f| f.strip_suffix(".disabled").unwrap_or(f).to_string()).collect();
    let installed_has = |pid: &str| installed_ids.as_ref().map(|s| s.contains(pid)).unwrap_or(false);
    let already_installed = |pid: &str, meta: &Value| match &installed_ids {
        Some(ids) => ids.contains(pid),
        None => primary_file(meta).map(|f| on_disk.contains(&file_name(f))).unwrap_or(false),
    };

    let root_id = s(&root, "project_id").unwrap_or_else(|| project_id.to_string());
    let mut installs: IndexMap<String, Value> = IndexMap::new();
    installs.insert(root_id.clone(), root.clone());
    let mut missing: IndexSet<String> = IndexSet::new();
    let mut optional: IndexSet<String> = IndexSet::new();
    let mut conflicts: IndexSet<String> = IndexSet::new();
    let mut qi = 0;
    while qi < installs.len() {
        let meta = installs[qi].clone();
        let is_root = qi == 0;
        qi += 1;
        for dep in meta.get("dependencies").and_then(Value::as_array).cloned().unwrap_or_default() {
            let pid = s(&dep, "project_id");
            let mut force_install = false;
            match dep.get("dependency_type").and_then(Value::as_str) {
                Some("incompatible") => {
                    if let Some(p) = pid.filter(|p| installed_has(p)) {
                        conflicts.insert(p);
                    }
                    continue;
                }
                Some("optional") => {
                    let Some(p) = pid
                        .as_ref()
                        .filter(|p| is_root && !installs.contains_key(p.as_str()) && !installed_has(p.as_str()))
                    else {
                        continue;
                    };
                    if include_optional.iter().any(|id| id.as_str() == p.as_str()) {
                        // Checked in the pre-install modal: resolve it exactly
                        // like a required dependency, below.
                        force_install = true;
                    } else {
                        optional.insert(p.clone());
                        continue;
                    }
                }
                Some("required") => {}
                _ => continue, // embedded ships inside the parent
            }
            if let Some(p) = &pid {
                let covered = installs.contains_key(p) || JAR_IN_JAR.contains(&p.as_str()) || installed_has(p);
                if !force_install && covered {
                    continue;
                }
            }
            let mut dep_meta = None;
            if let Some(vid) = s(&dep, "version_id") {
                dep_meta = version_meta(engine, &vid).await.ok();
            }
            if dep_meta.is_none() {
                if let Some(p) = &pid {
                    dep_meta = best_version_for_cached(engine, p, &instance.version, loader).await;
                }
            }
            let Some(dep_meta) = dep_meta.filter(|m| primary_file(m).is_some()) else {
                if let Some(id) = pid.clone().or_else(|| s(&dep, "version_id")) {
                    missing.insert(id);
                }
                continue;
            };
            let dep_id = s(&dep_meta, "project_id").or(pid).unwrap_or_default();
            if installs.contains_key(&dep_id) || already_installed(&dep_id, &dep_meta) {
                continue;
            }
            installs.insert(dep_id, dep_meta);
        }
    }
    // Reverse direction: an installed jar whose Modrinth record lists a planned project as
    // incompatible would break once the new mod is in, even though the new mod says nothing.
    for doc in installed_docs.iter().flatten() {
        let Some(owner) = s(doc, "project_id") else { continue };
        if installs.contains_key(&owner) {
            continue;
        }
        let breaks_plan = doc.get("dependencies").and_then(Value::as_array).is_some_and(|deps| {
            deps.iter().any(|d| {
                d.get("dependency_type").and_then(Value::as_str) == Some("incompatible")
                    && s(d, "project_id").is_some_and(|p| installs.contains_key(&p))
            })
        });
        if breaks_plan {
            conflicts.insert(owner);
        }
    }
    for m in &missing {
        optional.shift_remove(m);
    }

    let mut all_ids: Vec<String> = installs.keys().cloned().collect();
    all_ids.extend(missing.iter().cloned());
    all_ids.extend(optional.iter().cloned());
    all_ids.extend(conflicts.iter().cloned());
    let titles = project_titles(engine, &all_ids).await;
    let label = |pid: &str| ModRef {
        project_id: pid.to_string(),
        title: titles.get(pid).cloned().unwrap_or_else(|| pid.to_string()),
    };
    Ok(ModPlan {
        project: label(&root_id),
        dependencies: installs
            .iter()
            .filter(|(pid, _)| **pid != root_id)
            .map(|(pid, meta)| {
                let l = label(pid);
                ModDependencyRef {
                    project_id: l.project_id,
                    title: l.title,
                    filename: primary_file(meta).map(file_name).unwrap_or_default(),
                }
            })
            .collect(),
        missing: missing.iter().map(|p| label(p)).collect(),
        optional: optional.iter().map(|p| label(p)).collect(),
        conflicts: conflicts.iter().map(|p| label(p)).collect(),
        installs: installs.into_iter().collect(),
        root,
    })
}

/// installModrinthMod() result: installed filenames (+ the plan summary).
#[derive(Debug, Clone)]
pub struct ModrinthInstallResult {
    pub installed: Vec<String>,
    pub plan: ModPlan,
}

/// Install a Modrinth project plus its missing required dependencies.
pub async fn install_modrinth_mod(
    engine: &Engine,
    instance_name: &str,
    project_id: &str,
    loader: Option<&str>,
    plan: Option<ModPlan>,
) -> EngineResult<ModrinthInstallResult> {
    let instance = crate::resolver::load_instance_meta(engine, instance_name)?;
    require_java_mods(&instance)?;
    let loader = loader.unwrap_or_else(|| instance.loader.content_loader());
    let plan = match plan {
        Some(p) => p,
        None => plan_mod_install(engine, &instance, project_id, loader).await?,
    };
    let mods_dir = effective_mods_dir(engine, &instance);
    std::fs::create_dir_all(&mods_dir)?;
    let root_file = primary_file(&plan.root).map(file_name).unwrap_or_default();
    let total = plan.installs.len();
    let deps = if total > 1 { format!(" + {} dependencies", total - 1) } else { String::new() };
    mod_progress(
        engine,
        ProgressEvent::for_instance(instance_name)
            .phase("start")
            .filename(&root_file)
            .index(0)
            .total(total as u64)
            .message(format!("installing {root_file}{deps}")),
    );
    let mut items = vec![];
    let mut installed = vec![];
    for (i, (_, meta)) in plan.installs.iter().enumerate() {
        let file = primary_file(meta).ok_or_else(|| no_file_error(meta))?;
        let fname = safe_download_name(file)?;
        installed.push(fname.clone());
        items.push(
            DownloadItem::new(s(file, "url").unwrap_or_default(), mods_dir.join(&fname))
                .sha1(file_sha1(file))
                .size(file.get("size").and_then(Value::as_u64))
                .event(
                    ProgressChannel::Mod,
                    ProgressEvent::for_instance(instance_name).filename(&fname).index(i as u64).total(total as u64),
                ),
        );
    }
    if let Err(err) = engine.http().download_all(items, DownloadAllOptions::default()).await {
        let e: EngineError = err.into();
        mod_progress(
            engine,
            ProgressEvent {
                error: Some(e.to_string()),
                ..ProgressEvent::for_instance(instance_name).phase("error").filename(&root_file)
            },
        );
        return Err(e);
    }
    mod_progress(
        engine,
        ProgressEvent::for_instance(instance_name)
            .phase("done")
            .filename(&root_file)
            .index(total as u64)
            .total(total as u64)
            .message(format!("installed {root_file}")),
    );
    Ok(ModrinthInstallResult { installed, plan })
}

// ---------------------------------------------------------------------------
// Delete mod / Version switcher (with companions) / Pre-install compat check
// ---------------------------------------------------------------------------

/// Delete an installed mod jar (enabled and/or disabled twin). Refuses bundled
/// Espectral branding jars (`400 branding_protected`).
pub async fn delete_mod(engine: &Engine, instance_name: &str, filename: &str) -> EngineResult<String> {
    let instance = crate::resolver::load_instance_meta(engine, instance_name)?;
    let base = assert_safe_filename(filename)?;
    let jar_name = format!("{base}.jar");
    if is_brand_jar(&jar_name) {
        return Err(code_err(400, "branding_protected", "cannot delete the bundled Espectral mod"));
    }
    let mods_dir = effective_mods_dir(engine, &instance);
    let jar = mods_dir.join(&jar_name);
    let disabled = mods_dir.join(format!("{base}.jar.disabled"));
    let mut removed = false;
    for path in [&jar, &disabled] {
        if path.exists() {
            std::fs::remove_file(path)?;
            removed = true;
        }
    }
    if !removed {
        return Err(code_err(404, "mod_not_found", format!("mod not found: {filename}")));
    }
    tracing::info!("[mods] deleted {jar_name} from {}", instance.name);
    Ok(jar_name)
}

/// Libraries the deleted mod was the last dependent of (delete confirm UI:
/// "No longer needed by any mod: remove too?"). The library heuristic and the
/// dependency scan live in `mod_updates`.
pub async fn orphaned_libraries_after_delete(
    engine: &Engine,
    instance_name: &str,
    filename: &str,
) -> EngineResult<Vec<OrphanLib>> {
    crate::mod_updates::orphaned_libraries_after_delete(engine, instance_name, filename).await
}

/// Batched `POST /version_files` backed by `ContentState::sha1_versions`.
/// Network failures leave uncached hashes absent (never poisoned as None).
pub(crate) async fn cached_version_files(engine: &Engine, hashes: &[String]) -> IndexMap<String, Option<Value>> {
    let mut out = IndexMap::new();
    let mut missing = Vec::new();
    {
        let cache = engine.content_state().sha1_versions.lock().unwrap_or_else(|p| p.into_inner());
        for h in hashes {
            if let Some(entry) = cache.get(h) {
                out.insert(h.clone(), entry.clone());
            } else if !missing.contains(h) {
                missing.push(h.clone());
            }
        }
    }
    if !missing.is_empty() {
        if let Ok(by_hash) = post_version_files(engine, &missing).await {
            let mut cache = engine.content_state().sha1_versions.lock().unwrap_or_else(|p| p.into_inner());
            for h in missing {
                let val = by_hash.get(&h).cloned();
                cache.insert(h.clone(), val.clone());
                out.insert(h, val);
            }
        }
    }
    out
}

/// All listed/approved Modrinth versions of `project_id` for `(game_version, loader)`.
pub(crate) async fn list_project_versions(
    engine: &Engine,
    project_id: &str,
    game_version: &str,
    loader: &str,
) -> EngineResult<Vec<Value>> {
    let q = format!(
        "game_versions={}&loaders={}",
        encode_uri_component(&json!([game_version]).to_string()),
        encode_uri_component(&json!([loader]).to_string())
    );
    let url = format!("{}/project/{}/version?{q}", api(engine), encode_uri_component(project_id));
    let list = fetch_json_with_retry(engine, &url, 2).await?;
    let versions: Vec<Value> = list
        .as_array()
        .map(|a| {
            a.iter()
                .filter(|v| {
                    matches!(v.get("status").and_then(Value::as_str), Some("listed") | Some("approved") | None)
                        && primary_file(v).is_some()
                })
                .cloned()
                .collect()
        })
        .unwrap_or_default();
    // Populate version_meta cache so subsequent lookups are instant.
    {
        let mut cache = engine.content_state().version_meta.lock().unwrap_or_else(|p| p.into_inner());
        for v in &versions {
            if let Some(id) = s(v, "id") {
                cache.insert(id, v.clone());
            }
        }
    }
    Ok(versions)
}

pub(crate) struct ResolvedInstalledMod {
    pub(crate) base_filename: String,
    pub(crate) sha1: Option<String>,
    pub(crate) project_id: Option<String>,
    pub(crate) version_id: Option<String>,
    pub(crate) version_number: Option<String>,
    pub(crate) mod_id: Option<String>,
    pub(crate) display_name: Option<String>,
}

pub(crate) async fn resolve_installed_mod(
    engine: &Engine,
    instance: &InstanceMeta,
    mods_dir: &Path,
    filename: &str,
) -> EngineResult<ResolvedInstalledMod> {
    let base = assert_safe_filename(filename)?;
    let jar_name = format!("{base}.jar");
    let enabled_path = mods_dir.join(&jar_name);
    let disabled_path = mods_dir.join(format!("{base}.jar.disabled"));
    let actual_path = if enabled_path.exists() {
        enabled_path
    } else if disabled_path.exists() {
        disabled_path
    } else {
        return Err(code_err(404, "mod_not_found", format!("mod not found: {filename}")));
    };

    let sha1 = crate::download::sha1_file(&actual_path).await.ok();
    let fabric = crate::fabric_compat::read_fabric_jar(&actual_path, &jar_name, false);
    let mod_id = fabric.as_ref().map(|f| f.root.id.clone());
    let display_name = fabric.as_ref().map(|f| f.root.name.clone());
    let mut version_number = fabric
        .as_ref()
        .map(|f| crate::fabric_compat::clean_version_display(&f.root.version).to_string())
        .filter(|v| !v.is_empty());
    let mut project_id: Option<String> = None;
    let mut version_id: Option<String> = None;

    if let Some(ref h) = sha1 {
        let map = cached_version_files(engine, std::slice::from_ref(h)).await;
        if let Some(Some(meta)) = map.get(h) {
            project_id = s(meta, "project_id");
            version_id = s(meta, "id");
            if let Some(vn) = s(meta, "version_number") {
                version_number = Some(vn);
            }
        }
    }
    if project_id.is_none() {
        if let Some(ref mid) = mod_id {
            if let Some((pid, _)) = crate::fabric_compat::known_modrinth_for_id(mid) {
                project_id = Some(pid.to_string());
            }
        }
    }
    if project_id.is_none() {
        let pins = pins_for_version(engine, &instance.version).await.unwrap_or_default();
        if let Some(pin) = pins.iter().find(|p| is_filename_for_slug(&jar_name, &p.slug)) {
            project_id = Some(pin.project_id.clone());
        }
    }
    Ok(ResolvedInstalledMod {
        base_filename: jar_name,
        sha1,
        project_id,
        version_id,
        version_number,
        mod_id,
        display_name,
    })
}

/// List all Modrinth versions (release / beta / alpha) of an installed mod for
/// this instance's Minecraft version + loader.
pub async fn list_mod_versions(engine: &Engine, instance_name: &str, filename: &str) -> EngineResult<ModVersionsReply> {
    let instance = crate::resolver::load_instance_meta(engine, instance_name)?;
    let mods_dir = effective_mods_dir(engine, &instance);
    let info = resolve_installed_mod(engine, &instance, &mods_dir, filename).await?;
    if is_brand_jar(&info.base_filename) {
        return Err(code_err(400, "branding_protected", "cannot switch version of bundled Espectral mod"));
    }
    let Some(project_id) = info.project_id else {
        return Err(code_err(404, "mod_not_on_modrinth", format!("{} is not tracked on Modrinth", info.base_filename)));
    };
    let loader = instance.loader.content_loader();
    let raw_versions = list_project_versions(engine, &project_id, &instance.version, loader).await?;
    let titles = project_titles(engine, std::slice::from_ref(&project_id)).await;
    let title = titles.get(&project_id).cloned().or(info.display_name).unwrap_or_else(|| info.base_filename.clone());

    let versions: Vec<ModVersionItem> = raw_versions
        .into_iter()
        .filter_map(|v| {
            let vid = s(&v, "id")?;
            let f = primary_file(&v)?;
            let fname = file_name(f);
            let fsha = file_sha1(f);
            let is_current = info.version_id.as_deref() == Some(vid.as_str())
                || (info.sha1.is_some() && info.sha1 == fsha)
                || fname == info.base_filename;
            Some(ModVersionItem {
                version_id: vid,
                version_number: s(&v, "version_number").unwrap_or_default(),
                name: s(&v, "name").unwrap_or_default(),
                version_type: s(&v, "version_type").unwrap_or_else(|| "release".into()),
                date_published: s(&v, "date_published").unwrap_or_default(),
                filename: fname,
                installed: is_current,
            })
        })
        .collect();

    Ok(ModVersionsReply {
        project_id,
        title,
        current_version_id: info.version_id,
        current_version_number: info.version_number,
        versions,
    })
}

/// Find the best Modrinth version for `filename` that satisfies a Fabric version
/// predicate (e.g. `>=0.9.3`), preferring release > beta > alpha, newest first.
pub async fn find_mod_version_for_predicate(
    engine: &Engine,
    instance_name: &str,
    filename: &str,
    predicate: &str,
) -> EngineResult<Option<ModVersionItem>> {
    let reply = list_mod_versions(engine, instance_name, filename).await?;
    let pred = crate::fabric_compat::VersionPredicate::parse_str(predicate);
    for tier in ["release", "beta", "alpha"] {
        for item in &reply.versions {
            if item.version_type != tier {
                continue;
            }
            if let Some(sv) = crate::fabric_compat::extract_mod_semver(&item.version_number) {
                if pred.matches(&sv) {
                    return Ok(Some(item.clone()));
                }
            }
        }
    }
    Ok(None)
}

fn version_tier_rank(version_type: &str) -> u8 {
    match version_type {
        "release" => 0,
        "beta" => 1,
        _ => 2,
    }
}

/// True if a Modrinth version JSON's `dependencies` array lists `version_id`.
fn modrinth_version_pins(meta: &Value, target_version_id: &str) -> bool {
    meta.get("dependencies").and_then(Value::as_array).is_some_and(|deps| {
        deps.iter().any(|d| {
            d.get("dependency_type").and_then(Value::as_str) == Some("required")
                && d.get("version_id").and_then(Value::as_str) == Some(target_version_id)
        })
    })
}

/// Plan switching an installed mod to `target_version_id`, bringing along
/// companion mods (especially Iris <-> Sodium, plus any other installed mod
/// whose required dependency or `fabric.mod.json` moves with it).
pub async fn plan_mod_version_switch(
    engine: &Engine,
    instance_name: &str,
    filename: &str,
    target_version_id: &str,
) -> EngineResult<ModVersionSwitchPlan> {
    let instance = crate::resolver::load_instance_meta(engine, instance_name)?;
    let mods_dir = effective_mods_dir(engine, &instance);
    let primary = resolve_installed_mod(engine, &instance, &mods_dir, filename).await?;
    let Some(primary_pid) = primary.project_id.clone() else {
        return Err(code_err(
            404,
            "mod_not_on_modrinth",
            format!("{} is not tracked on Modrinth", primary.base_filename),
        ));
    };
    let target_meta = version_meta(engine, target_version_id).await?;
    let target_file = primary_file(&target_meta).ok_or_else(|| no_file_error(&target_meta))?;
    let to_filename = safe_download_name(target_file)?;
    let to_version_number = s(&target_meta, "version_number").unwrap_or_default();
    let target_semver = crate::fabric_compat::extract_mod_semver(&to_version_number);

    // Scan all other installed jars + resolve their Modrinth project/version IDs in one batch.
    let scanned = crate::fabric_compat::scan_mods_dir(&mods_dir);
    let mut disk_files: Vec<(String, bool, Option<String>)> = Vec::new();
    let mut hashes = Vec::new();
    for f in read_names(&mods_dir).into_iter().filter(|f| is_mod_file(f) && !is_brand_jar(f)) {
        let enabled = f.ends_with(".jar");
        let base = if enabled { f.clone() } else { f[..f.len() - ".disabled".len()].to_string() };
        if base == primary.base_filename {
            continue;
        }
        let h = crate::download::sha1_file(&mods_dir.join(&f)).await.ok();
        if let Some(ref hs) = h {
            hashes.push(hs.clone());
        }
        disk_files.push((base, enabled, h));
    }
    let by_hash = cached_version_files(engine, &hashes).await;
    let loader = instance.loader.content_loader();

    // Build lookup of other installed mods by project_id.
    struct OtherMod {
        filename: String,
        enabled: bool,
        project_id: String,
        version_id: Option<String>,
        version_number: String,
        scanned_idx: Option<usize>,
        modrinth_meta: Option<Value>,
    }
    let mut others: Vec<OtherMod> = Vec::new();
    for (base, enabled, h) in disk_files {
        let meta = h.as_deref().and_then(|hs| by_hash.get(hs)).and_then(|o| o.clone());
        let scanned_idx = scanned.iter().position(|j| j.filename == base);
        let pid = meta.as_ref().and_then(|m| s(m, "project_id")).or_else(|| {
            scanned_idx
                .and_then(|i| crate::fabric_compat::known_modrinth_for_id(&scanned[i].root.id))
                .map(|(p, _)| p.to_string())
        });
        let Some(pid) = pid else { continue };
        let vid = meta.as_ref().and_then(|m| s(m, "id"));
        let vnum = meta
            .as_ref()
            .and_then(|m| s(m, "version_number"))
            .or_else(|| scanned_idx.map(|i| scanned[i].root.version.clone()))
            .unwrap_or_default();
        others.push(OtherMod {
            filename: base,
            enabled,
            project_id: pid,
            version_id: vid,
            version_number: vnum,
            scanned_idx,
            modrinth_meta: meta,
        });
    }

    let mut companions: Vec<CompanionChange> = Vec::new();
    let mut warnings: Vec<String> = Vec::new();
    let mut handled_pids: HashSet<String> = HashSet::new();
    handled_pids.insert(primary_pid.clone());

    // Direction 1: Outgoing required deps of `target_meta` that pin a specific
    // `version_id` for an already-installed mod (e.g. Iris -> Sodium).
    if let Some(deps) = target_meta.get("dependencies").and_then(Value::as_array) {
        for dep in deps {
            if dep.get("dependency_type").and_then(Value::as_str) != Some("required") {
                continue;
            }
            let Some(dep_vid) = s(dep, "version_id") else { continue };
            let dep_pid = s(dep, "project_id");
            let dep_meta = match version_meta(engine, &dep_vid).await {
                Ok(m) => m,
                Err(_) => continue,
            };
            let resolved_pid = s(&dep_meta, "project_id").or(dep_pid).unwrap_or_default();
            if resolved_pid.is_empty() || handled_pids.contains(&resolved_pid) {
                continue;
            }
            let Some(other) = others.iter().find(|o| o.project_id == resolved_pid) else { continue };
            if other.version_id.as_deref() == Some(dep_vid.as_str()) {
                continue;
            }
            let Some(f) = primary_file(&dep_meta) else { continue };
            let Ok(to_f) = safe_download_name(f) else { continue };
            handled_pids.insert(resolved_pid.clone());
            companions.push(CompanionChange {
                filename: other.filename.clone(),
                project_id: resolved_pid,
                title: other
                    .scanned_idx
                    .map(|i| scanned[i].root.name.clone())
                    .unwrap_or_else(|| other.filename.clone()),
                from_version: other.version_number.clone(),
                to_version_id: dep_vid,
                to_version_number: s(&dep_meta, "version_number").unwrap_or_default(),
                to_filename: to_f,
                reason: "required".into(),
            });
        }
    }

    // Direction 2: Incoming companions & dependents (Sodium -> Iris, plus any
    // other enabled mod that depends on `primary`).
    let mut primary_ids: HashSet<String> = HashSet::new();
    if let Some(ref mid) = primary.mod_id {
        primary_ids.insert(mid.clone());
    }
    if let Some(j) = scanned.iter().find(|j| j.filename == primary.base_filename) {
        primary_ids.insert(j.root.id.clone());
        for p in &j.root.provides {
            primary_ids.insert(p.clone());
        }
    }

    for other in &others {
        if !other.enabled || handled_pids.contains(&other.project_id) {
            continue;
        }
        let is_iris_for_sodium = primary_pid == SODIUM_PROJECT_ID && other.project_id == IRIS_PROJECT_ID;
        let fabric_dep_clauses: Option<Vec<String>> = other.scanned_idx.and_then(|idx| {
            let j = &scanned[idx];
            primary_ids.iter().find_map(|pid| j.root.depends.get(pid).cloned())
        });
        let modrinth_depends_on_primary =
            other.modrinth_meta.as_ref().and_then(|m| m.get("dependencies")).and_then(Value::as_array).is_some_and(
                |deps| {
                    deps.iter().any(|d| {
                        d.get("dependency_type").and_then(Value::as_str) == Some("required")
                            && d.get("project_id").and_then(Value::as_str) == Some(primary_pid.as_str())
                    })
                },
            );

        if !is_iris_for_sodium && fabric_dep_clauses.is_none() && !modrinth_depends_on_primary {
            continue;
        }

        let current_satisfies = match (&fabric_dep_clauses, &target_semver) {
            (Some(clauses), Some(sv)) => crate::fabric_compat::VersionPredicate::parse_list(clauses).matches(sv),
            _ => true,
        };

        let other_name =
            other.scanned_idx.map(|i| scanned[i].root.name.clone()).unwrap_or_else(|| other.filename.clone());

        let other_versions =
            list_project_versions(engine, &other.project_id, &instance.version, loader).await.unwrap_or_default();

        // First preference: a build of `other` that explicitly pins `target_version_id`
        // in Modrinth dependencies (exact Iris <-> Sodium pairing!).
        let mut exact_matches: Vec<&Value> =
            other_versions.iter().filter(|v| modrinth_version_pins(v, target_version_id)).collect();
        exact_matches.sort_by_key(|v| version_tier_rank(s(v, "version_type").as_deref().unwrap_or("release")));

        if let Some(best) = exact_matches.first() {
            let best_id = s(best, "id").unwrap_or_default();
            if other.version_id.as_deref() != Some(best_id.as_str()) {
                if let Some(f) = primary_file(best) {
                    if let Ok(to_f) = safe_download_name(f) {
                        handled_pids.insert(other.project_id.clone());
                        companions.push(CompanionChange {
                            filename: other.filename.clone(),
                            project_id: other.project_id.clone(),
                            title: other_name,
                            from_version: other.version_number.clone(),
                            to_version_id: best_id,
                            to_version_number: s(best, "version_number").unwrap_or_default(),
                            to_filename: to_f,
                            reason: "companion".into(),
                        });
                        continue;
                    }
                }
            } else {
                continue;
            }
        }

        // If the current installed version of `other` will break against `target_semver`
        // (or is Iris with a different Sodium build that no Iris pins yet):
        if !current_satisfies {
            // Try newest release/beta of `other` that doesn't pin a DIFFERENT version of `primary_pid`.
            let fallback = other_versions
                .iter()
                .filter(|v| {
                    let pins_other = v.get("dependencies").and_then(Value::as_array).is_some_and(|deps| {
                        deps.iter().any(|d| {
                            d.get("dependency_type").and_then(Value::as_str) == Some("required")
                                && d.get("project_id").and_then(Value::as_str) == Some(primary_pid.as_str())
                                && d.get("version_id")
                                    .and_then(Value::as_str)
                                    .is_some_and(|vid| vid != target_version_id)
                        })
                    });
                    !pins_other && s(v, "id").as_deref() != other.version_id.as_deref()
                })
                .min_by_key(|v| version_tier_rank(s(v, "version_type").as_deref().unwrap_or("release")));

            if let Some(best) = fallback {
                if let (Some(best_id), Some(f)) = (s(best, "id"), primary_file(best)) {
                    if let Ok(to_f) = safe_download_name(f) {
                        handled_pids.insert(other.project_id.clone());
                        companions.push(CompanionChange {
                            filename: other.filename.clone(),
                            project_id: other.project_id.clone(),
                            title: other_name,
                            from_version: other.version_number.clone(),
                            to_version_id: best_id,
                            to_version_number: s(best, "version_number").unwrap_or_default(),
                            to_filename: to_f,
                            reason: "compat".into(),
                        });
                        continue;
                    }
                }
            }
            warnings.push(other_name);
        } else if is_iris_for_sodium
            && exact_matches.is_empty()
            && primary.version_id.as_deref() != Some(target_version_id)
        {
            // Check if current Iris explicitly pins the OLD Sodium version (even if fabric.mod.json says 0.9.x).
            let pins_different = other
                .modrinth_meta
                .as_ref()
                .and_then(|m| m.get("dependencies"))
                .and_then(Value::as_array)
                .is_some_and(|deps| {
                    deps.iter().any(|d| {
                        d.get("project_id").and_then(Value::as_str) == Some(SODIUM_PROJECT_ID)
                            && d.get("version_id").and_then(Value::as_str).is_some_and(|vid| vid != target_version_id)
                    })
                });
            if pins_different {
                warnings.push(other_name);
            }
        }
    }

    // Resolve friendly project titles for primary + companions.
    let mut title_ids = vec![primary_pid.clone()];
    title_ids.extend(companions.iter().map(|c| c.project_id.clone()));
    let titles = project_titles(engine, &title_ids).await;
    let primary_title =
        titles.get(&primary_pid).cloned().or(primary.display_name).unwrap_or_else(|| primary.base_filename.clone());
    for c in &mut companions {
        if let Some(t) = titles.get(&c.project_id) {
            c.title = t.clone();
        }
    }

    Ok(ModVersionSwitchPlan {
        filename: primary.base_filename,
        project_id: primary_pid,
        title: primary_title,
        from_version: primary.version_number.unwrap_or_default(),
        to_version_id: target_version_id.to_string(),
        to_version_number,
        to_filename,
        companions,
        warnings,
    })
}

/// Apply a version switch (and optionally its planned companion updates).
/// Downloads all target files with SHA-1 verification BEFORE deleting old jars.
pub async fn apply_mod_version_switch(
    engine: &Engine,
    instance_name: &str,
    filename: &str,
    target_version_id: &str,
    include_companions: bool,
) -> EngineResult<ModVersionSwitchResult> {
    let instance = crate::resolver::load_instance_meta(engine, instance_name)?;
    let mods_dir = effective_mods_dir(engine, &instance);
    std::fs::create_dir_all(&mods_dir)?;

    let plan = plan_mod_version_switch(engine, instance_name, filename, target_version_id).await?;
    struct Job {
        old_filename: String,
        was_enabled: bool,
        new_filename: String,
        title: String,
        is_companion: bool,
        meta: Value,
    }
    let mut jobs = Vec::new();
    let primary_enabled = mods_dir.join(&plan.filename).exists();
    jobs.push(Job {
        old_filename: plan.filename.clone(),
        was_enabled: primary_enabled,
        new_filename: plan.to_filename.clone(),
        title: plan.title.clone(),
        is_companion: false,
        meta: version_meta(engine, &plan.to_version_id).await?,
    });
    if include_companions {
        for c in &plan.companions {
            let was_enabled = mods_dir.join(&c.filename).exists();
            jobs.push(Job {
                old_filename: c.filename.clone(),
                was_enabled,
                new_filename: c.to_filename.clone(),
                title: c.title.clone(),
                is_companion: true,
                meta: version_meta(engine, &c.to_version_id).await?,
            });
        }
    }

    let total = jobs.len() as u64;
    let mut downloads = Vec::new();
    for (i, job) in jobs.iter().enumerate() {
        let file = primary_file(&job.meta).ok_or_else(|| no_file_error(&job.meta))?;
        let fname = safe_download_name(file)?;
        let dest = mods_dir.join(&fname);
        let expected_sha1 = file_sha1(file);
        let already_valid = dest.exists()
            && expected_sha1.as_deref().is_some_and(|exp| {
                std::fs::read(&dest).ok().map(|b| crate::download::sha1_hex(&b)).as_deref() == Some(exp)
            });
        if !already_valid {
            downloads.push(
                DownloadItem::new(s(file, "url").unwrap_or_default(), dest)
                    .sha1(expected_sha1)
                    .size(file.get("size").and_then(Value::as_u64))
                    .event(
                        ProgressChannel::Mod,
                        ProgressEvent::for_instance(instance_name).filename(&fname).index(i as u64).total(total),
                    ),
            );
        }
    }
    if !downloads.is_empty() {
        engine.http().download_all(downloads, DownloadAllOptions::default()).await?;
    }

    // All downloads succeeded — now swap old files out and preserve enabled state.
    let mut changed = Vec::new();
    let mut companions_changed = Vec::new();
    for job in jobs {
        if job.old_filename != job.new_filename {
            let _ = std::fs::remove_file(mods_dir.join(&job.old_filename));
            let _ = std::fs::remove_file(mods_dir.join(format!("{}.disabled", job.old_filename)));
        }
        if job.was_enabled {
            let _ = std::fs::remove_file(mods_dir.join(format!("{}.disabled", job.new_filename)));
        } else {
            let src = mods_dir.join(&job.new_filename);
            let dst = mods_dir.join(format!("{}.disabled", job.new_filename));
            if src.exists() {
                let _ = std::fs::rename(src, dst);
            }
        }
        changed.push(ModRename { from: job.old_filename, to: job.new_filename });
        if job.is_companion {
            companions_changed.push(job.title);
        }
    }
    Ok(ModVersionSwitchResult { changed, companions_changed })
}

const MAX_STAGE_BYTES: u64 = 15 * 1024 * 1024;

fn staging_path(engine: &Engine, sha1: &str) -> PathBuf {
    engine.paths().data_dir().join("cache").join("mod-staging").join(format!("{sha1}.jar"))
}

/// Most newly planned dependency jars a preview stages and checks (the rest are only listed).
const MAX_STAGED_DEPS: usize = 6;

/// How long an install preview stays reusable by the commit that follows it.
const INSTALL_PREVIEW_TTL: std::time::Duration = std::time::Duration::from_secs(300);

/// Stage a Modrinth file into `cache/mod-staging/` (SHA-1 verified, size capped) and parse its
/// `fabric.mod.json`. None when the file is too large, has no SHA-1, or cannot be fetched.
async fn stage_file_jar(engine: &Engine, file: &Value, fname: &str) -> Option<crate::fabric_compat::ScannedJar> {
    if file.get("size").and_then(Value::as_u64).unwrap_or(0) > MAX_STAGE_BYTES {
        return None;
    }
    let sha = file_sha1(file)?;
    let st = staging_path(engine, &sha);
    let cached = st.exists() && crate::download::sha1_file(&st).await.ok().as_deref() == Some(sha.as_str());
    if !cached {
        if let Some(parent) = st.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        let dl = crate::download::DownloadOptions {
            sha1: Some(sha.clone()),
            size: file.get("size").and_then(Value::as_u64),
            ..Default::default()
        };
        engine.http().download_file(&s(file, "url").unwrap_or_default(), &st, &dl).await.ok()?;
    }
    crate::fabric_compat::read_fabric_jar(&st, fname, true)
}

/// `stage_file_jar` for the primary file of a Modrinth version record.
async fn stage_meta_jar(engine: &Engine, meta: &Value) -> Option<crate::fabric_compat::ScannedJar> {
    let file = primary_file(meta)?;
    let fname = safe_download_name(file).ok()?;
    stage_file_jar(engine, file, &fname).await
}

/// `stage_meta_jar` for a Modrinth version id (upgrade targets).
async fn stage_version_jar(engine: &Engine, version_id: &str) -> Option<crate::fabric_compat::ScannedJar> {
    let meta = version_meta(engine, version_id).await.ok()?;
    stage_meta_jar(engine, &meta).await
}

/// Cache key of a preview: the planned root build plus the optional dependencies the user opted
/// into, since both change the plan the commit must reuse.
fn install_preview_key(
    instance_name: &str,
    project_id: &str,
    root_version_id: &str,
    include_optional: &[String],
) -> String {
    let mut optional = include_optional.to_vec();
    optional.sort();
    format!("{instance_name}\0{project_id}\0{root_version_id}\0{}", optional.join(","))
}

/// Take a cached preview (removing it, so a later commit re-plans) when it is still fresh.
fn take_cached_install_preview(engine: &Engine, key: &str) -> Option<ModInstallPreview> {
    let mut cache = engine.content_state().install_previews.lock().unwrap_or_else(|p| p.into_inner());
    let (at, preview) = cache.remove(key)?;
    (at.elapsed() < INSTALL_PREVIEW_TTL).then_some(preview)
}

/// Pre-install compatibility & upgrade preview for installing a Modrinth mod. The result is
/// kept for `INSTALL_PREVIEW_TTL` so the commit that follows reuses its planned upgrades.
pub async fn preview_modrinth_install(
    engine: &Engine,
    instance_name: &str,
    project_id: &str,
    version_id: Option<&str>,
    include_optional: &[String],
) -> EngineResult<ModInstallPreview> {
    let preview =
        preview_modrinth_install_uncached(engine, instance_name, project_id, version_id, include_optional).await?;
    let key = install_preview_key(instance_name, project_id, &preview.version_id, include_optional);
    let mut cache = engine.content_state().install_previews.lock().unwrap_or_else(|p| p.into_inner());
    cache.retain(|_, (at, _)| at.elapsed() < INSTALL_PREVIEW_TTL);
    cache.insert(key, (std::time::Instant::now(), preview.clone()));
    Ok(preview)
}

/// The preview work itself: stages the root jar and up to `MAX_STAGED_DEPS` new required
/// dependencies (in parallel) into a SHA-1 verified cache, runs the compatibility check with
/// them in place of `mods/`, then re-checks with each upgrade jar swapped in. Only the errors the
/// upgrades introduce are added on top, so the user sees the full blast radius before installing.
async fn preview_modrinth_install_uncached(
    engine: &Engine,
    instance_name: &str,
    project_id: &str,
    version_id: Option<&str>,
    include_optional: &[String],
) -> EngineResult<ModInstallPreview> {
    let instance = crate::resolver::load_instance_meta(engine, instance_name)?;
    let loader = instance.loader.content_loader();
    let plan = plan_mod_install_opts(engine, &instance, project_id, loader, version_id, include_optional).await?;
    let root_file = primary_file(&plan.root).ok_or_else(|| no_file_error(&plan.root))?;
    let root_fname = safe_download_name(root_file)?;
    let root_vid = s(&plan.root, "id").unwrap_or_default();
    let root_vnum = s(&plan.root, "version_number").unwrap_or_default();

    let mods_dir = effective_mods_dir(engine, &instance);
    let mut upgrades: Vec<ModInstallUpgrade> = Vec::new();
    let mut upgraded_files: HashSet<String> = HashSet::new();
    let mut enable_disabled: Vec<String> = Vec::new();
    let mut compat_issues: Vec<crate::fabric_compat::ModCompatIssue> = Vec::new();

    if instance.loader == Loader::Fabric {
        let env = crate::fabric_compat::discover_fabric_env(engine, &instance);
        let existing_jars = crate::fabric_compat::scan_mods_dir(&mods_dir);

        let dep_metas = plan.installs.iter().skip(1).take(MAX_STAGED_DEPS).map(|(_, meta)| meta);
        let mut staged = futures_util::future::join_all(
            std::iter::once(&plan.root).chain(dep_metas).map(|meta| stage_meta_jar(engine, meta)),
        )
        .await
        .into_iter();
        let root_candidate = staged.next().flatten();
        let dep_candidates: Vec<crate::fabric_compat::ScannedJar> = staged.flatten().collect();

        if let Some(candidate) = root_candidate {
            // Filenames of the jars this install adds: issues touching them are the install's own.
            let mut added: HashSet<String> = HashSet::from([root_fname.clone()]);
            added.extend(dep_candidates.iter().map(|j| j.filename.clone()));
            let mut sim_jars = existing_jars.clone();
            sim_jars.push(candidate);
            sim_jars.extend(dep_candidates);
            let sim_report = crate::fabric_compat::evaluate_fabric_compat(&env, &sim_jars);
            let baseline = sim_report.issues.clone();

            // Collect project ids of newly planned deps so we don't report them as missing.
            let planned_dep_files: HashSet<String> =
                plan.dependencies.iter().map(|d| d.filename.to_ascii_lowercase()).collect();
            let planned_dep_pids: HashSet<String> = plan.dependencies.iter().map(|d| d.project_id.clone()).collect();

            for issue in sim_report.issues {
                // Only surface issues caused by or targeting the jars this install adds.
                let touches_candidate = added.contains(&issue.filename)
                    || issue.target_filename.as_ref().is_some_and(|t| added.contains(t));
                if !touches_candidate {
                    continue;
                }
                match issue.kind {
                    crate::fabric_compat::CompatIssueKind::MissingDep => {
                        // Skip if plan.dependencies is already going to install this mod!
                        let covered = crate::fabric_compat::known_modrinth_for_id(&issue.target_id)
                            .is_some_and(|(pid, _)| planned_dep_pids.contains(pid))
                            || planned_dep_files.iter().any(|f| is_filename_for_slug(f, &issue.target_id));
                        if !covered {
                            compat_issues.push(issue);
                        }
                    }
                    crate::fabric_compat::CompatIssueKind::DisabledDep => {
                        if let Some(crate::fabric_compat::CompatFix::Enable { ref filename, .. }) = issue.fix {
                            if !enable_disabled.contains(filename) {
                                enable_disabled.push(filename.clone());
                            }
                        } else if let Some(crate::fabric_compat::CompatFix::UpdateMod {
                            ref filename,
                            ref required,
                            ..
                        }) = issue.fix
                        {
                            if !enable_disabled.contains(filename) {
                                enable_disabled.push(filename.clone());
                            }
                            if !try_plan_upgrade(
                                engine,
                                instance_name,
                                filename,
                                required,
                                &mut upgrades,
                                &mut upgraded_files,
                            )
                            .await
                            {
                                compat_issues.push(issue);
                            }
                        } else {
                            compat_issues.push(issue);
                        }
                    }
                    crate::fabric_compat::CompatIssueKind::IncompatibleDep => {
                        if let Some(crate::fabric_compat::CompatFix::UpdateMod { ref filename, ref required, .. }) =
                            issue.fix
                        {
                            if !try_plan_upgrade(
                                engine,
                                instance_name,
                                filename,
                                required,
                                &mut upgrades,
                                &mut upgraded_files,
                            )
                            .await
                            {
                                compat_issues.push(issue);
                            }
                        } else {
                            compat_issues.push(issue);
                        }
                    }
                    _ => compat_issues.push(issue),
                }
            }

            if !upgrades.is_empty() {
                // An upgrade that cannot be staged (too large or unreachable) keeps its old jar.
                let staged_up = futures_util::future::join_all(
                    upgrades.iter().map(|u| stage_version_jar(engine, &u.to_version_id)),
                )
                .await;
                let upgraded: Vec<(String, crate::fabric_compat::ScannedJar)> = upgrades
                    .iter()
                    .zip(staged_up)
                    .filter_map(|(up, jar)| {
                        let mut jar = jar?;
                        jar.enabled = sim_jars.iter().any(|j| j.filename == up.filename && j.enabled)
                            || enable_disabled.contains(&up.filename);
                        Some((up.filename.clone(), jar))
                    })
                    .collect();
                let mut after: Vec<crate::fabric_compat::ScannedJar> = {
                    let replaced: HashSet<&str> = upgraded.iter().map(|(old, _)| old.as_str()).collect();
                    sim_jars.iter().filter(|j| !replaced.contains(j.filename.as_str())).cloned().collect()
                };
                let mut new_names = added;
                for (_, jar) in &upgraded {
                    new_names.insert(jar.filename.clone());
                }
                after.extend(upgraded.into_iter().map(|(_, jar)| jar));
                for issue in crate::fabric_compat::evaluate_fabric_compat(&env, &after).issues {
                    let touches = new_names.contains(&issue.filename)
                        || issue.target_filename.as_ref().is_some_and(|t| new_names.contains(t));
                    if touches
                        && issue.severity == crate::fabric_compat::CompatSeverity::Error
                        && !baseline.contains(&issue)
                    {
                        compat_issues.push(issue);
                    }
                }
            }
        }
    }

    let has_blocking_compat = compat_issues.iter().any(|i| i.severity == crate::fabric_compat::CompatSeverity::Error);
    let needs_confirmation = !upgrades.is_empty()
        || !enable_disabled.is_empty()
        || !plan.conflicts.is_empty()
        || !plan.missing.is_empty()
        || has_blocking_compat;

    spawn_staging_prune(engine);
    Ok(ModInstallPreview {
        project_id: plan.project.project_id,
        title: plan.project.title,
        version_id: root_vid,
        version_number: root_vnum,
        filename: root_fname,
        dependencies: plan.dependencies,
        upgrades,
        enable_disabled,
        missing: plan.missing,
        optional: plan.optional,
        conflicts: plan.conflicts,
        compat_issues,
        needs_confirmation,
    })
}

const MAX_STAGING_TOTAL_BYTES: u64 = 128 * 1024 * 1024;
const MAX_STAGING_FILES: usize = 32;

/// Cap `cache/mod-staging/` at 128 MiB / 32 files, evicting the oldest-mtime
/// entries first. Spawned after preview/commit of a Modrinth install; best
/// effort (a file that resists removal is skipped, not fatal).
pub fn prune_staging_cache(engine: &Engine) {
    let dir = engine.paths().data_dir().join("cache").join("mod-staging");
    let Ok(rd) = std::fs::read_dir(&dir) else { return };
    let mut entries: Vec<(PathBuf, std::time::SystemTime, u64)> = rd
        .flatten()
        .filter_map(|e| {
            let p = e.path();
            if !p.is_file() {
                return None;
            }
            let meta = e.metadata().ok()?;
            Some((p, meta.modified().unwrap_or(std::time::SystemTime::UNIX_EPOCH), meta.len()))
        })
        .collect();
    entries.sort_by_key(|(_, mtime, _)| *mtime);
    let mut total: u64 = entries.iter().map(|(_, _, len)| *len).sum();
    let mut count = entries.len();
    for (path, _, len) in entries {
        if total <= MAX_STAGING_TOTAL_BYTES && count <= MAX_STAGING_FILES {
            break;
        }
        if std::fs::remove_file(&path).is_ok() {
            total = total.saturating_sub(len);
            count -= 1;
            tracing::debug!("[mods] evicted staged jar {}", path.display());
        }
    }
}

/// `prune_staging_cache` off the caller's path (fire-and-forget).
fn spawn_staging_prune(engine: &Engine) {
    let bg = engine.clone();
    engine.spawn_background("mods", async move {
        prune_staging_cache(&bg);
        Ok(())
    });
}

async fn try_plan_upgrade(
    engine: &Engine,
    instance_name: &str,
    filename: &str,
    required: &str,
    upgrades: &mut Vec<ModInstallUpgrade>,
    upgraded_files: &mut HashSet<String>,
) -> bool {
    if upgraded_files.contains(filename) {
        return true;
    }
    let Ok(Some(best)) = find_mod_version_for_predicate(engine, instance_name, filename, required).await else {
        return false;
    };
    let Ok(switch_plan) = plan_mod_version_switch(engine, instance_name, filename, &best.version_id).await else {
        return false;
    };
    upgraded_files.insert(switch_plan.filename.clone());
    upgrades.push(ModInstallUpgrade {
        filename: switch_plan.filename,
        project_id: switch_plan.project_id,
        title: switch_plan.title,
        from_version: switch_plan.from_version,
        to_version_id: switch_plan.to_version_id,
        to_version_number: switch_plan.to_version_number,
        to_filename: switch_plan.to_filename,
    });
    for c in switch_plan.companions {
        if upgraded_files.insert(c.filename.clone()) {
            upgrades.push(ModInstallUpgrade {
                filename: c.filename,
                project_id: c.project_id,
                title: c.title,
                from_version: c.from_version,
                to_version_id: c.to_version_id,
                to_version_number: c.to_version_number,
                to_filename: c.to_filename,
            });
        }
    }
    true
}

/// Commit a Modrinth install: optionally applies planned dependency/companion
/// upgrades and re-enables disabled deps first, reuses any SHA-1 verified staged
/// jar, then downloads and installs the mod + required dependencies.
pub async fn commit_modrinth_install(
    engine: &Engine,
    instance_name: &str,
    project_id: &str,
    apply_upgrades: bool,
    force: bool,
    version_id: Option<&str>,
    include_optional: &[String],
) -> EngineResult<ModInstallPlan> {
    let instance = crate::resolver::load_instance_meta(engine, instance_name)?;
    let loader = instance.loader.content_loader();
    let plan = plan_mod_install_opts(engine, &instance, project_id, loader, version_id, include_optional).await?;
    if !plan.conflicts.is_empty() && !force {
        let titles: Vec<&str> = plan.conflicts.iter().map(|c| c.title.as_str()).collect();
        return Err(EngineError::api_verbatim(409, "mod_conflicts", titles.join(", ")));
    }

    if apply_upgrades {
        // The preview the UI just showed already planned the upgrades; reuse it when fresh.
        let root_vid = s(&plan.root, "id").unwrap_or_default();
        let key = install_preview_key(instance_name, project_id, &root_vid, include_optional);
        let preview = match take_cached_install_preview(engine, &key) {
            Some(cached) => Some(cached),
            None => preview_modrinth_install_uncached(engine, instance_name, project_id, version_id, include_optional)
                .await
                .ok(),
        };
        if let Some(preview) = preview {
            for fname in &preview.enable_disabled {
                let _ = set_mod_enabled(engine, instance_name, fname, true).await;
            }
            for up in &preview.upgrades {
                apply_mod_version_switch(engine, instance_name, &up.filename, &up.to_version_id, false).await?;
            }
        }
    }

    // Reuse the staged root jar if present & hash-valid so we don't download it twice.
    let mods_dir = effective_mods_dir(engine, &instance);
    std::fs::create_dir_all(&mods_dir)?;
    if let Some(rf) = primary_file(&plan.root) {
        if let (Ok(fname), Some(sha)) = (safe_download_name(rf), file_sha1(rf)) {
            let st = staging_path(engine, &sha);
            let dest = mods_dir.join(&fname);
            if st.exists()
                && !dest.exists()
                && crate::download::sha1_file(&st).await.ok().as_deref() == Some(sha.as_str())
            {
                let _ = std::fs::copy(&st, &dest);
            }
        }
    }

    let reply = ModInstallPlan {
        queued: true,
        project: plan.project.clone(),
        dependencies: plan.dependencies.clone(),
        missing: plan.missing.clone(),
        optional: plan.optional.clone(),
        conflicts: plan.conflicts.clone(),
    };
    let bg = engine.clone();
    let n = instance_name.to_string();
    let pid = project_id.to_string();
    let l = loader.to_string();
    engine.spawn_background("mods", async move {
        if let Err(e) = install_modrinth_mod(&bg, &n, &pid, Some(&l), Some(plan)).await {
            tracing::error!("[mods] commit-modrinth failed for {n}: {e}");
        }
        Ok(())
    });
    spawn_staging_prune(engine);
    Ok(reply)
}

/// Batch "Fix all safe issues" (`Engine::apply_safe_compat_fixes`). Only fixes that cannot
/// cost a player a gameplay mod run: switching on disabled dependencies, installing missing
/// dependencies that resolve for this instance (skipped on a conflict), updating incompatible
/// dependencies with their companions, re-pinning the Fabric loader, and disabling server-only
/// mods and the older jar of a semver duplicate. Everything else stays in `remaining_errors`.
pub async fn apply_safe_compat_fixes(engine: &Engine, instance_name: &str) -> EngineResult<CompatBatchFixResult> {
    use crate::fabric_compat::{check_instance_mods_compat, CompatFix, CompatIssueKind, CompatSeverity};

    let instance = crate::resolver::load_instance_meta(engine, instance_name)?;
    let loader = instance.loader.content_loader();
    let issues = check_instance_mods_compat(engine, instance_name).await?.issues;
    let mut out = CompatBatchFixResult::default();

    for issue in &issues {
        let Some(CompatFix::Enable { filename, .. }) = &issue.fix else { continue };
        if out.enabled.contains(filename) {
            continue;
        }
        match set_mod_enabled(engine, instance_name, filename, true).await {
            Ok(_) => out.enabled.push(filename.clone()),
            Err(e) => out.notes.push(format!("could not enable {filename}: {e}")),
        }
    }

    let mut tried_ids: HashSet<String> = HashSet::new();
    for issue in issues.iter().filter(|i| i.kind == CompatIssueKind::MissingDep) {
        if !tried_ids.insert(issue.target_id.clone()) {
            continue;
        }
        let pid = match resolve_modrinth_for_mod_id(engine, instance_name, &issue.target_id).await {
            Ok(Some(found)) => found.project_id,
            Ok(None) => {
                out.notes.push(format!("no Modrinth build of {} for this instance", issue.target_id));
                continue;
            }
            Err(e) => {
                out.notes.push(format!("lookup of {} failed: {e}", issue.target_id));
                continue;
            }
        };
        let plan = match plan_mod_install(engine, &instance, &pid, loader).await {
            Ok(plan) => plan,
            Err(e) => {
                out.notes.push(format!("could not plan {}: {e}", issue.target_id));
                continue;
            }
        };
        if !plan.conflicts.is_empty() {
            out.notes.push(format!("{} conflicts with an installed mod; not installed", issue.target_id));
            continue;
        }
        match install_modrinth_mod(engine, instance_name, &pid, Some(loader), Some(plan)).await {
            Ok(res) => {
                for file in res.installed {
                    if !out.installed.contains(&file) {
                        out.installed.push(file);
                    }
                }
            }
            Err(e) => out.notes.push(format!("could not install {}: {e}", issue.target_id)),
        }
    }

    let mut attempted: HashSet<String> = HashSet::new();
    for issue in &issues {
        // Only incompatible dependencies: a disabled one needs its own enable step first.
        if issue.kind != CompatIssueKind::IncompatibleDep {
            continue;
        }
        let Some(CompatFix::UpdateMod { filename, required, .. }) = &issue.fix else { continue };
        if out.updated.iter().any(|r| r.from == *filename) || !attempted.insert(filename.clone()) {
            continue;
        }
        let target = match find_mod_version_for_predicate(engine, instance_name, filename, required).await {
            Ok(Some(target)) => target,
            Ok(None) => {
                out.notes.push(format!("no {filename} build satisfies {required}"));
                continue;
            }
            Err(e) => {
                out.notes.push(format!("version lookup for {filename} failed: {e}"));
                continue;
            }
        };
        match apply_mod_version_switch(engine, instance_name, filename, &target.version_id, true).await {
            Ok(switched) => out.updated.extend(switched.changed),
            Err(e) => out.notes.push(format!("could not update {filename}: {e}")),
        }
    }

    let mut loader_ranges: Vec<String> = Vec::new();
    for issue in &issues {
        if let Some(CompatFix::UpdateFabricLoader { required }) = &issue.fix {
            if !loader_ranges.contains(required) {
                loader_ranges.push(required.clone());
            }
        }
    }
    for required in &loader_ranges {
        match refresh_fabric_loader(engine, instance_name, required).await {
            Ok(changed) => out.loader_refreshed |= changed,
            Err(e) => out.notes.push(format!("Fabric Loader refresh failed: {e}")),
        }
    }

    for issue in &issues {
        let Some(CompatFix::Disable { filename }) = &issue.fix else { continue };
        let safe = match issue.kind {
            CompatIssueKind::ServerOnly => true,
            // Fabric reports only semver duplicates as warnings; non-semver ones are errors.
            CompatIssueKind::DuplicateMod => issue.severity == CompatSeverity::Warning,
            _ => false,
        };
        if !safe || out.disabled.contains(filename) {
            continue;
        }
        match set_mod_enabled(engine, instance_name, filename, false).await {
            Ok(_) => out.disabled.push(filename.clone()),
            Err(e) => out.notes.push(format!("could not disable {filename}: {e}")),
        }
    }

    let after = check_instance_mods_compat(engine, instance_name).await?;
    out.remaining_errors = after.issues.iter().filter(|i| i.severity == CompatSeverity::Error).count();
    Ok(out)
}

/// Re-pin the instance to the newest stable Fabric Loader satisfying `required`. The loader
/// list is refetched first so a stale cache cannot hide a newer build. False when nothing changed.
async fn refresh_fabric_loader(engine: &Engine, instance_name: &str, required: &str) -> EngineResult<bool> {
    let loaders = crate::resolver::get_fabric_loaders(engine, true).await?;
    let pred = crate::fabric_compat::VersionPredicate::parse_str(required);
    let version_of = |l: &Value| l.get("version").and_then(Value::as_str).map(str::to_string);
    let fits = |v: &String| pred.matches(&crate::fabric_compat::FabricVersion::parse(v));
    let stable = loaders
        .loaders
        .iter()
        .filter(|l| crate::config::json_truthy(l.get("stable")))
        .filter_map(version_of)
        .find(fits);
    let Some(target) = stable.or_else(|| loaders.loaders.iter().filter_map(version_of).find(fits)) else {
        return Ok(false);
    };
    let current = crate::resolver::load_instance_meta(engine, instance_name)?;
    if current.loader_version.as_deref() == Some(target.as_str()) {
        return Ok(false);
    }
    crate::instances::set_loader_version(engine, instance_name, &target)?;
    Ok(true)
}

/// Resolve a Fabric mod id (e.g. `fabric-api`, `cloth-config`) to a Modrinth
/// project that has a build for this instance's MC version + loader.
pub async fn resolve_modrinth_for_mod_id(
    engine: &Engine,
    instance_name: &str,
    mod_id: &str,
) -> EngineResult<Option<ModRef>> {
    let instance = crate::resolver::load_instance_meta(engine, instance_name)?;
    let loader = instance.loader.content_loader();
    if let Some((pid, name)) = crate::fabric_compat::known_modrinth_for_id(mod_id) {
        if best_version_for_cached(engine, pid, &instance.version, loader).await.is_some() {
            return Ok(Some(ModRef { project_id: pid.to_string(), title: name.to_string() }));
        }
    }
    // Fallback: try Modrinth slug lookup (`GET /v2/project/{mod_id}`).
    let url = format!("{}/project/{}", api(engine), encode_uri_component(mod_id));
    if let Ok(proj) = fetch_json_with_retry(engine, &url, 1).await {
        if s(&proj, "project_type").as_deref() == Some("mod") {
            if let Some(pid) = s(&proj, "id") {
                if best_version_for_cached(engine, &pid, &instance.version, loader).await.is_some() {
                    let title = s(&proj, "title").unwrap_or_else(|| mod_id.to_string());
                    return Ok(Some(ModRef { project_id: pid, title }));
                }
            }
        }
    }
    Ok(None)
}

// ---------------------------------------------------------------------------
// Version / platform change
// ---------------------------------------------------------------------------

fn obj(pairs: Vec<(&str, Value)>) -> Map<String, Value> {
    pairs.into_iter().map(|(k, v)| (k.to_string(), v)).collect()
}

/// Per-jar plan for a version/loader change (JS planModsForTarget). Rows:
/// keep / update / disable / idle / add (see the JS doc); brand jars excluded.
pub async fn plan_mods_for_target(
    engine: &Engine,
    instance: &InstanceMeta,
    target: &VersionTarget,
) -> EngineResult<Value> {
    let target_version = target.version.clone().unwrap_or_else(|| instance.version.clone());
    let target_loader = target.loader.unwrap_or(instance.loader);
    let from_loader = instance.loader;
    let mods_dir = effective_mods_dir(engine, instance);
    let mut files: Vec<String> =
        read_names(&mods_dir).into_iter().filter(|f| is_mod_file(f) && !is_brand_jar(f)).collect();
    files.sort();
    struct Row {
        filename: String,
        enabled: bool,
        sha1: String,
    }
    let mut rows = vec![];
    for file in files {
        let enabled = file.ends_with(".jar");
        let filename = if enabled { file.clone() } else { file[..file.len() - ".disabled".len()].to_string() };
        let Ok(sha1) = crate::download::sha1_file(&mods_dir.join(&file)).await else { continue };
        rows.push(Row { filename, enabled, sha1 });
    }
    if target_loader == Loader::Vanilla {
        return Ok(Value::Array(
            rows.into_iter()
                .map(|r| {
                    Value::Object(obj(vec![
                        ("filename", r.filename.clone().into()),
                        ("enabled", r.enabled.into()),
                        ("title", r.filename.into()),
                        ("action", "idle".into()),
                    ]))
                })
                .collect(),
        ));
    }
    let hashes: Vec<String> = rows.iter().map(|r| r.sha1.clone()).collect();
    let by_hash = if hashes.is_empty() {
        Map::new()
    } else {
        post_version_files(engine, &hashes).await.map_err(|status| match status {
            Some(st) => code_err(502, "MODRINTH_UNREACHABLE", format!("Modrinth version lookup failed (HTTP {st})")),
            None => {
                code_err(502, "MODRINTH_UNREACHABLE", "Modrinth is unreachable; cannot check mods for the new version")
            }
        })?
    };
    let pins = if target_loader == Loader::Fabric {
        pins_for_version(engine, &target_version).await.unwrap_or_default()
    } else {
        vec![]
    };
    let mut present = HashSet::new();
    let mut out: Vec<Map<String, Value>> = vec![];
    for row in &rows {
        let base = |extra: Vec<(&str, Value)>| {
            let mut m = obj(vec![
                ("filename", row.filename.clone().into()),
                ("enabled", row.enabled.into()),
                ("title", row.filename.clone().into()),
            ]);
            for (k, v) in extra {
                m.insert(k.into(), v);
            }
            m
        };
        let Some(pid) = by_hash.get(&row.sha1).and_then(|c| s(c, "project_id")) else {
            out.push(base(vec![("action", "disable".into()), ("reason", "unknown".into())]));
            continue;
        };
        present.insert(pid.clone());
        let pin = pins.iter().find(|p| p.project_id == pid);
        let mut next = None;
        if let Some(p) = pin {
            next = version_meta(engine, &p.version_id).await.ok();
        }
        if next.is_none() {
            next = best_version_for_cached(engine, &pid, &target_version, target_loader.as_str()).await;
        }
        let file = next.as_ref().and_then(primary_file);
        match (file, &next) {
            (Some(f), Some(n)) if file_sha1(f).as_deref() == Some(row.sha1.as_str()) => {
                let _ = n;
                out.push(base(vec![("project_id", pid.clone().into()), ("action", "keep".into())]));
            }
            (Some(f), Some(n)) => out.push(base(vec![
                ("project_id", pid.clone().into()),
                ("action", "update".into()),
                ("bundle", pin.is_some().into()),
                ("version_id", s(n, "id").map(Value::String).unwrap_or(Value::Null)),
                ("to", json!({ "filename": file_name(f), "version_number": n.get("version_number").cloned().unwrap_or(Value::Null) })),
            ])),
            _ => out.push(base(vec![
                ("project_id", pid.clone().into()),
                ("action", "disable".into()),
                ("reason", "no_build".into()),
            ])),
        }
    }
    if target_loader == Loader::Fabric && from_loader != Loader::Fabric {
        for pin in &pins {
            if present.contains(&pin.project_id) {
                continue;
            }
            let Ok(meta) = version_meta(engine, &pin.version_id).await else { continue };
            let Some(f) = primary_file(&meta) else { continue };
            out.push(obj(vec![
                ("filename", file_name(f).into()),
                ("enabled", true.into()),
                ("title", pin.slug.clone().into()),
                ("project_id", pin.project_id.clone().into()),
                ("action", "add".into()),
                ("bundle", true.into()),
                ("version_id", pin.version_id.clone().into()),
                ("to", json!({ "filename": file_name(f), "version_number": meta.get("version_number").cloned().unwrap_or(Value::Null) })),
            ]));
        }
    }
    let ids: Vec<String> =
        out.iter().filter_map(|e| e.get("project_id").and_then(Value::as_str).map(str::to_string)).collect();
    let titles = project_titles(engine, &ids).await;
    for e in &mut out {
        if let Some(t) = e.get("project_id").and_then(Value::as_str).and_then(|p| titles.get(p)).cloned() {
            e.insert("title".into(), Value::String(t));
        }
    }
    Ok(Value::Array(out.into_iter().map(Value::Object).collect()))
}

/// Copy a dropped `.jar` into the instance's `mods/` under a safe, unused name (`name.jar`, then
/// `name-2.jar`, ...): an installed mod is never overwritten. Returns the stored filename.
/// 409 `ALREADY_RUNNING` while the instance runs.
pub fn install_local_mod(engine: &Engine, instance_name: &str, src: &std::path::Path) -> EngineResult<String> {
    if engine.active_instances().contains(instance_name) {
        return Err(code_err(
            409,
            "ALREADY_RUNNING",
            format!("instance '{instance_name}' is running; stop it before adding mods"),
        ));
    }
    let is_jar = src.extension().is_some_and(|e| e.eq_ignore_ascii_case("jar"));
    if !is_jar || !src.is_file() {
        return Err(code_err(400, "NOT_A_JAR", format!("not a .jar file: {}", src.display())));
    }
    let instance = crate::resolver::load_instance_meta(engine, instance_name)?;
    require_java_mods(&instance)?;
    let stem = src.file_stem().map(|s| s.to_string_lossy().into_owned()).unwrap_or_default();
    // Only the characters `assert_safe_filename` accepts survive; `..` would fail that check.
    let base: String = stem
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || " _.+@-".contains(c) { c } else { '_' })
        .take(100)
        .collect::<String>()
        .replace("..", "_");
    let base = base.trim_start_matches('.').trim().to_string();
    if base.is_empty() {
        return Err(code_err(400, "invalid_filename", format!("invalid mod filename: {}", src.display())));
    }
    let mods_dir = effective_mods_dir(engine, &instance);
    std::fs::create_dir_all(&mods_dir)?;
    let mut n = 1u32;
    let stored = loop {
        let name = if n == 1 { format!("{base}.jar") } else { format!("{base}-{n}.jar") };
        if !mods_dir.join(&name).exists() && !mods_dir.join(format!("{name}.disabled")).exists() {
            break name;
        }
        n += 1;
    };
    let tmp = mods_dir.join(format!("{stored}.{}.tmp", std::process::id()));
    std::fs::copy(src, &tmp)?;
    if let Err(e) = std::fs::rename(&tmp, mods_dir.join(&stored)) {
        let _ = std::fs::remove_file(&tmp);
        return Err(e.into());
    }
    tracing::info!("[mods] added {stored} to {}", instance.name);
    Ok(stored)
}

/// Apply a plan from plan_mods_for_target -> `{ updated, added, disabled, errors }`.
pub async fn apply_mods_plan(engine: &Engine, instance_name: &str, plan: &Value) -> EngineResult<Value> {
    let instance = crate::resolver::load_instance_meta(engine, instance_name)?;
    let mods_dir = effective_mods_dir(engine, &instance);
    std::fs::create_dir_all(&mods_dir)?;
    let mut updated = vec![];
    let mut added = vec![];
    let disabled = Arc::new(Mutex::new(Vec::<String>::new()));
    let mut errors = vec![];
    let disable = |filename: String| {
        let disabled = disabled.clone();
        let mods_dir = mods_dir.clone();
        async move {
            if mods_dir.join(&filename).exists() {
                set_mod_enabled(engine, instance_name, &filename, false).await?;
            }
            disabled.lock().unwrap_or_else(|p| p.into_inner()).push(filename);
            Ok::<_, EngineError>(())
        }
    };
    for entry in plan.as_array().cloned().unwrap_or_default() {
        let filename = s(&entry, "filename").unwrap_or_default();
        let action = s(&entry, "action").unwrap_or_default();
        let result: EngineResult<()> = async {
            match action.as_str() {
                "disable" => disable(filename.clone()).await?,
                "update" | "add" => {
                    let new_file = if entry.get("bundle") == Some(&Value::Bool(true)) {
                        let vid = s(&entry, "version_id").unwrap_or_default();
                        let meta = version_meta(engine, &vid).await?;
                        let file = primary_file(&meta).ok_or_else(|| no_file_error(&meta))?;
                        let fname = safe_download_name(file)?;
                        engine
                            .http()
                            .download_all(
                                vec![DownloadItem::new(s(file, "url").unwrap_or_default(), mods_dir.join(&fname))
                                    .sha1(file_sha1(file))
                                    .size(file.get("size").and_then(Value::as_u64))],
                                DownloadAllOptions { concurrency: Some(1), on_item: None },
                            )
                            .await?;
                        fname
                    } else {
                        let pid = s(&entry, "project_id").unwrap_or_default();
                        let res =
                            install_modrinth_mod(engine, instance_name, &pid, Some(instance.loader.as_str()), None)
                                .await?;
                        res.installed.first().cloned().unwrap_or_default()
                    };
                    if action == "update" {
                        if filename != new_file {
                            let _ = std::fs::remove_file(mods_dir.join(&filename));
                            let _ = std::fs::remove_file(mods_dir.join(format!("{filename}.disabled")));
                        }
                        if entry.get("enabled") == Some(&Value::Bool(false)) {
                            set_mod_enabled(engine, instance_name, &new_file, false).await?;
                        }
                        updated.push(json!({ "from": filename, "to": new_file }));
                    } else {
                        added.push(Value::String(new_file));
                    }
                }
                _ => {}
            }
            Ok(())
        }
        .await;
        if let Err(err) = result {
            errors.push(json!({ "filename": filename, "error": err.to_string() }));
            if action == "update" {
                let _ = disable(filename.clone()).await;
            }
        }
    }
    let disabled: Vec<Value> =
        disabled.lock().unwrap_or_else(|p| p.into_inner()).drain(..).map(Value::String).collect();
    Ok(json!({ "updated": updated, "added": added, "disabled": disabled, "errors": errors }))
}

/// Plan copying / auto-migrating mods from `from_instance` into `to_instance`.
/// Same version+loader copies jars directly; different version/loader resolves Modrinth builds
/// for the destination instance's version and loader.
pub async fn plan_copy_mods(engine: &Engine, from_instance: &str, to_instance: &str) -> EngineResult<CopyModsPlan> {
    if from_instance == to_instance {
        return Err(code_err(400, "SAME_INSTANCE", "source and target instance are the same"));
    }
    let from_inst = crate::resolver::load_instance_meta(engine, from_instance)?;
    let to_inst = crate::resolver::load_instance_meta(engine, to_instance)?;
    require_java_mods(&to_inst)?;
    if to_inst.loader == Loader::Vanilla {
        return Err(code_err(400, "VANILLA_NO_MODS", "vanilla instances cannot install mods"));
    }
    let same_target = from_inst.version == to_inst.version && from_inst.loader == to_inst.loader;
    let from_dir = effective_mods_dir(engine, &from_inst);
    let to_dir = effective_mods_dir(engine, &to_inst);

    let to_files: HashSet<String> = read_names(&to_dir)
        .into_iter()
        .filter(|f| is_mod_file(f) && !is_brand_jar(f))
        .map(|f| f.strip_suffix(".disabled").unwrap_or(&f).to_ascii_lowercase())
        .collect();
    let (to_pids, _) = installed_project_ids_fast(engine, to_instance).await.unwrap_or_default();

    let mut items = Vec::new();
    if same_target {
        let mut files: Vec<String> =
            read_names(&from_dir).into_iter().filter(|f| is_mod_file(f) && !is_brand_jar(f)).collect();
        files.sort();
        for file in files {
            let enabled = file.ends_with(".jar");
            let filename = file.strip_suffix(".disabled").unwrap_or(&file).to_string();
            let already = to_files.contains(&filename.to_ascii_lowercase());
            let title = filename.strip_suffix(".jar").unwrap_or(&filename).to_string();
            items.push(CopyModsPlanItem {
                filename,
                title,
                enabled,
                action: if already { "skip_installed" } else { "copy" }.to_string(),
                project_id: None,
                target_version_number: None,
                target_filename: None,
                reason: None,
            });
        }
    } else {
        let target = VersionTarget { version: Some(to_inst.version.clone()), loader: Some(to_inst.loader) };
        let planned = plan_mods_for_target(engine, &from_inst, &target).await?;
        for entry in planned.as_array().cloned().unwrap_or_default() {
            let raw_action = s(&entry, "action").unwrap_or_default();
            // Skip auto-added fabric preset entries — only copy mods actually present in `from_instance`.
            if raw_action == "add" {
                continue;
            }
            let filename = s(&entry, "filename").unwrap_or_default();
            let title = s(&entry, "title").unwrap_or_else(|| filename.clone());
            let enabled = entry.get("enabled").and_then(Value::as_bool).unwrap_or(true);
            let pid = s(&entry, "project_id");
            let reason = s(&entry, "reason");
            let to_obj = entry.get("to");
            let target_filename = to_obj.and_then(|t| s(t, "filename"));
            let target_version_number = to_obj.and_then(|t| s(t, "version_number"));
            let already = pid.as_ref().is_some_and(|p| to_pids.contains(p))
                || to_files.contains(&filename.to_ascii_lowercase())
                || target_filename.as_ref().is_some_and(|tf| to_files.contains(&tf.to_ascii_lowercase()));
            let action = if already {
                "skip_installed"
            } else {
                match raw_action.as_str() {
                    "keep" => "copy",
                    "update" => "migrate",
                    "disable" if reason.as_deref() == Some("unknown") => "local",
                    _ => "incompatible",
                }
            };
            items.push(CopyModsPlanItem {
                filename,
                title,
                enabled,
                action: action.to_string(),
                project_id: pid,
                target_version_number,
                target_filename,
                reason,
            });
        }
    }

    Ok(CopyModsPlan {
        from_instance: from_inst.name,
        from_version: from_inst.version,
        from_loader: from_inst.loader,
        to_instance: to_inst.name,
        to_version: to_inst.version,
        to_loader: to_inst.loader,
        same_target,
        items,
    })
}

/// Apply a cross-instance mod copy / migration plan (recomputed on disk).
/// When `filenames` is non-empty, only those source filenames are copied/migrated.
pub async fn apply_copy_mods(
    engine: &Engine,
    from_instance: &str,
    to_instance: &str,
    filenames: &[String],
) -> EngineResult<CopyModsResult> {
    if engine.active_instances().contains(to_instance) {
        return Err(code_err(
            409,
            "ALREADY_RUNNING",
            format!("instance '{to_instance}' is running; stop it before adding mods"),
        ));
    }
    let plan = plan_copy_mods(engine, from_instance, to_instance).await?;
    let from_inst = crate::resolver::load_instance_meta(engine, from_instance)?;
    let to_inst = crate::resolver::load_instance_meta(engine, to_instance)?;
    let from_dir = effective_mods_dir(engine, &from_inst);
    let to_dir = effective_mods_dir(engine, &to_inst);
    std::fs::create_dir_all(&to_dir)?;

    let filter: HashSet<String> = filenames.iter().map(|f| f.to_ascii_lowercase()).collect();
    let mut res = CopyModsResult::default();
    for item in &plan.items {
        if !filter.is_empty() && !filter.contains(&item.filename.to_ascii_lowercase()) {
            continue;
        }
        match item.action.as_str() {
            "copy" => {
                let src_name = if item.enabled { item.filename.clone() } else { format!("{}.disabled", item.filename) };
                let src = from_dir.join(&src_name);
                let dst = to_dir.join(&src_name);
                if dst.exists() {
                    res.skipped.push(item.filename.clone());
                    continue;
                }
                match std::fs::copy(&src, &dst) {
                    Ok(_) => res.copied.push(item.filename.clone()),
                    Err(e) => res.errors.push(ModError { filename: item.filename.clone(), error: e.to_string() }),
                }
            }
            "migrate" => {
                let Some(pid) = item.project_id.as_deref() else {
                    res.skipped.push(item.filename.clone());
                    continue;
                };
                match install_modrinth_mod(engine, to_instance, pid, Some(to_inst.loader.as_str()), None).await {
                    Ok(r) => {
                        let new_file = r.installed.first().cloned().unwrap_or_default();
                        if !item.enabled && !new_file.is_empty() {
                            let _ = set_mod_enabled(engine, to_instance, &new_file, false).await;
                        }
                        res.migrated.push(ModRename { from: item.filename.clone(), to: new_file });
                    }
                    Err(e) => res.errors.push(ModError { filename: item.filename.clone(), error: e.to_string() }),
                }
            }
            _ => res.skipped.push(item.filename.clone()),
        }
    }
    if supports_branding(engine, &to_inst.version, to_inst.loader) {
        let _ = ensure_branding_seeded(engine, &to_inst).await;
    }
    Ok(res)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::test_support::{temp_engine, MockRequest, MockResponse, MockServer};

    fn branding_assets() -> PathBuf {
        PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("..").join("..").join("assets").join("branding")
    }

    fn engine_with(server: Option<&MockServer>) -> (tempfile::TempDir, Engine) {
        let (d, e) = temp_engine();
        let api = server.map(|s| s.url("/v2")).unwrap_or_else(|| "http://127.0.0.1:9/v2".into());
        e.update_content_settings(|s| {
            s.modrinth_api = api;
            s.modrinth_retry_backoff = std::time::Duration::from_millis(1);
            s.branding_dir = Some(branding_assets());
            s.background_on_create = false;
        });
        (d, e)
    }

    fn write_instance(e: &Engine, name: &str, version: &str, loader: &str) -> PathBuf {
        let dir = e.paths().instance_dir(name);
        std::fs::create_dir_all(dir.join("mods")).unwrap();
        std::fs::write(
            dir.join("instance.json"),
            json!({ "name": name, "version": version, "loader": loader }).to_string(),
        )
        .unwrap();
        dir.join("mods")
    }

    #[test]
    fn performance_bundle_support() {
        for v in ["1.21.11", "26.2", "1.22.4", "21.0", "1.21", "1.26", "21", "26"] {
            assert!(supports_performance_bundle(v), "{v}");
        }
        for v in ["1.20.4", "25w11a", "1.15.2", "27.0", "1.27.0", "27", "1.21.11-pre1", "", "not-a-version"] {
            assert!(!supports_performance_bundle(v), "{v}");
        }
        assert!(pin_note_for_version("1.20.4").unwrap().contains("1.21 through 26.x"));
    }

    #[tokio::test]
    async fn pins_exact_and_unsupported_offline() {
        let (_d, e) = engine_with(None);
        for v in PINNED_VERSIONS {
            let pins = pins_for_version(&e, v).await.unwrap();
            let expected_len = if v == "26.4" { 5 } else { 8 };
            assert_eq!(pins.len(), expected_len, "{v}");
            assert_eq!(pins, pins_by_version(v).unwrap());
            // Every pinned project is in the dynamic list too, so a version
            // without an exact table resolves the same set.
            for p in &pins {
                assert!(PERFORMANCE_PROJECTS.iter().any(|(_, pid)| *pid == p.project_id), "{v} {}", p.slug);
            }
        }
        for v in ["1.20.4", "1.15.2", "25w11a", "27.0"] {
            assert!(pins_for_version(&e, v).await.is_none(), "{v}");
        }
        assert_eq!(pins_by_version("26.3").unwrap()[0].version_id, "bAZQdGpg");
        assert_eq!(pins_by_version("26.4").unwrap()[0].version_id, "Q5eO2uNw");
    }

    /// Each table pins one build per project (a duplicated slug would download
    /// two jars of the same mod) and draws from the canonical performance set,
    /// always including the core rendering/optimization/API mods.
    #[test]
    fn pin_tables_are_unique_and_aligned() {
        let mut full_set: Option<Vec<String>> = None;
        for v in PINNED_VERSIONS {
            let pins = pins_by_version(v).unwrap();
            let mut slugs: Vec<String> = pins.iter().map(|p| p.slug.clone()).collect();
            slugs.sort();
            let before = slugs.len();
            slugs.dedup();
            assert_eq!(slugs.len(), before, "{v} pins a project twice");
            if v != "26.4" {
                match &full_set {
                    None => full_set = Some(slugs.clone()),
                    Some(e) => assert_eq!(&slugs, e, "{v} pins a different project set"),
                }
            }
            for core in ["sodium", "iris", "immediatelyfast", "lithium", "fabric-api"] {
                assert!(pins.iter().any(|p| p.slug == core), "{v} missing {core}");
            }
        }
    }

    /// A jar left over from a previous pin build is disabled (never deleted) so
    /// two builds of one mod cannot be loaded at once, and a jar that Modrinth
    /// does not attribute to a pinned project is left alone.
    #[test]
    fn superseded_pinned_jars_only_disables_known_old_pins() {
        let pins = pins_by_version("26.3").unwrap();
        let candidates = vec![
            ("sodium-fabric-0.9.1+mc26.3.jar".to_string(), "old-sodium".to_string()),
            ("my-own-pack.jar".to_string(), "unknown".to_string()),
        ];
        let mut by_hash = Map::new();
        by_hash.insert("old-sodium".into(), json!({ "project_id": "AANobbMI" }));
        let stale = superseded_pinned_jars(&candidates, &by_hash, &pins);
        assert_eq!(stale, vec!["sodium-fabric-0.9.1+mc26.3.jar"]);
    }

    #[test]
    fn branding_support_and_pins_match_bundled_jars() {
        let (_d, e) = engine_with(None);
        assert!(supports_branding(&e, "1.15.2", Loader::Fabric));
        assert!(supports_branding(&e, "1.15.2", Loader::Vanilla));
        assert!(supports_branding(&e, "1.16.5", Loader::Fabric));
        assert!(supports_branding(&e, "26.4", Loader::Fabric));
        assert!(supports_branding(&e, "1.16.5", Loader::Vanilla));
        assert!(supports_branding(&e, "1.21.11", Loader::Fabric));
        assert!(supports_branding(&e, "26.2", Loader::Fabric));
        assert!(supports_branding(&e, "1.21.1", Loader::Neoforge));
        assert!(supports_branding(&e, "1.8.9", Loader::Forge));
        assert!(!supports_branding(&e, "1.8.9", Loader::Vanilla));
        assert!(!supports_branding(&e, "1.12.2", Loader::Forge));
        assert!(supports_branding(&e, "1.21.1", Loader::Fabric));
        assert!(supports_branding(&e, "1.21", Loader::Fabric));
        assert!(supports_branding(&e, "26.1.2", Loader::Fabric));
        assert!(!supports_branding(&e, "1.20.4", Loader::Fabric));
        assert!(!supports_branding(&e, "1.21.11", Loader::Neoforge));
        assert!(!supports_branding(&e, "1.21.11", Loader::Vanilla));
        assert!(!supports_branding(&e, "1.22.4", Loader::Fabric));
        assert!(!supports_branding(&e, "", Loader::Fabric));
        let versions = branding_versions(&e);
        for v in ["1.15.2", "1.16.5", "1.21.11", "26.2", "1.21.1", "1.8.9"] {
            assert!(versions.iter().any(|x| x == v), "{v}");
        }
        for (v, loader, prefix) in [
            ("1.15.2", Loader::Fabric, "espectral-menu"),
            ("1.15.2", Loader::Vanilla, "espectral-menu"),
            ("1.16.5", Loader::Fabric, "espectral-menu"),
            ("1.16.5", Loader::Vanilla, "espectral-menu"),
            ("1.21.11", Loader::Fabric, "espectral-menu"),
            ("26.2", Loader::Fabric, "espectral-menu"),
            ("1.21.1", Loader::Neoforge, "espectral-brand"),
            ("1.8.9", Loader::Forge, "espectral-menu"),
        ] {
            let pin = branding_pin_for_version(&e, v, loader).unwrap();
            assert_eq!(pin.slug, prefix);
            assert_eq!(pin.filename, format!("{prefix}-{v}-{}.jar", pin.version_number.clone().unwrap()));
            let data = std::fs::read(branding_assets().join(&pin.filename)).unwrap();
            assert_eq!(pin.sha1.as_deref(), Some(crate::download::sha1_hex(&data).as_str()));
            assert_eq!(pin.size, Some(data.len() as u64));
        }
        assert!(branding_pin_for_version(&e, "1.20.4", Loader::Fabric).is_none());
    }

    #[tokio::test]
    async fn vanilla_suite_seeds_isolated_folder_not_mods() {
        let (_d, e) = engine_with(None);
        let inst = InstanceMeta {
            name: "v1165".into(),
            version: "1.16.5".into(),
            loader: Loader::Vanilla,
            ..Default::default()
        };
        assert!(uses_vanilla_suite_bootstrap(&e, &inst));
        std::fs::create_dir_all(e.paths().instance_mods_dir(&inst.name)).unwrap();
        ensure_branding_seeded(&e, &inst).await.unwrap();
        let suite_dir = vanilla_suite_mods_dir(&e, &inst);
        let pin = branding_pin_for_version(&e, "1.16.5", Loader::Vanilla).unwrap();
        assert!(suite_dir.join(&pin.filename).is_file(), "suite jar staged in .espectral-suite/");
        assert!(!e.paths().instance_mods_dir(&inst.name).join(&pin.filename).exists(), "mods/ untouched on Vanilla");
    }

    /// The NeoForge jar only carries the brand handshake: the wizard must not
    /// promise zoom/fullbright there, and the list it shows is newest-first.
    #[test]
    fn suite_coverage_excludes_brand_only_jars() {
        let (_d, e) = engine_with(None);
        assert!(supports_suite(&e, "1.15.2", Loader::Fabric));
        assert!(supports_suite(&e, "1.15.2", Loader::Vanilla));
        assert!(supports_suite(&e, "1.16.5", Loader::Fabric));
        assert!(supports_suite(&e, "1.16.5", Loader::Vanilla));
        assert!(supports_suite(&e, "1.21.11", Loader::Fabric));
        assert!(supports_suite(&e, "1.8.9", Loader::Forge));
        assert!(supports_branding(&e, "1.21.1", Loader::Neoforge));
        assert!(!supports_suite(&e, "1.21.1", Loader::Neoforge));
        assert!(supports_suite(&e, "1.21.8", Loader::Fabric));
        assert!(supports_suite(&e, "26.1.2", Loader::Fabric));
        assert!(!supports_suite(&e, "1.20.4", Loader::Fabric));
        let targets = suite_targets(&e);
        assert!(targets.contains(&(Loader::Fabric, "1.21.11".into())));
        assert!(targets.contains(&(Loader::Fabric, "1.16.5".into())));
        assert!(targets.contains(&(Loader::Fabric, "1.15.2".into())));
        assert!(targets.contains(&(Loader::Forge, "1.8.9".into())));
        assert!(targets.contains(&(Loader::Vanilla, "1.16.5".into())));
        assert!(targets.contains(&(Loader::Vanilla, "1.15.2".into())));
        assert!(!targets.iter().any(|(l, _)| *l == Loader::Neoforge));
        let fabric: Vec<&str> = targets.iter().filter(|(l, _)| *l == Loader::Fabric).map(|(_, v)| v.as_str()).collect();
        let pos = |v: &str| fabric.iter().position(|x| *x == v).unwrap();
        assert!(pos("26.2") < pos("1.21.11"), "newest first: {fabric:?}");
        assert!(pos("1.21.11") < pos("1.16.5") && pos("1.16.5") < pos("1.15.2"), "legacy newest first: {fabric:?}");
        assert_eq!(targets.last().unwrap().0, Loader::Vanilla, "{targets:?}");
    }

    #[tokio::test]
    async fn list_mods_tags_branding_even_offline() {
        let server = MockServer::start(|_| MockResponse::status(404)).await;
        let (_d, e) = engine_with(Some(&server));
        for (name, version, loader, slug) in [
            ("brand-fabric-test", "1.21.11", Loader::Fabric, "espectral-menu"),
            ("brand-neoforge-test", "1.21.1", Loader::Neoforge, "espectral-brand"),
        ] {
            let mods = write_instance(&e, name, version, loader.as_str());
            let pin = branding_pin_for_version(&e, version, loader).unwrap();
            std::fs::copy(branding_assets().join(&pin.filename), mods.join(&pin.filename)).unwrap();
            std::fs::write(mods.join("other.jar.disabled"), "x").unwrap();
            let rows = list_mods(&e, name).await.unwrap();
            let row = rows.iter().find(|r| r.filename == pin.filename).expect("branding jar listed");
            assert_eq!(row.project_slug.as_deref(), Some(slug));
            assert_eq!(row.version_number, pin.version_number);
            assert!(row.installed && row.enabled);
            assert_eq!(row.sha1, pin.sha1);
            let other = rows.iter().find(|r| r.filename == "other.jar").unwrap();
            assert!(!other.enabled && other.project_slug.is_none());
            if version == "1.21.11" {
                // the 8 pins are listed as not-installed rows even when Modrinth is down
                assert_eq!(rows.iter().filter(|r| !r.installed).count(), 8);
                assert!(rows
                    .iter()
                    .any(|r| r.filename == "sodium.jar"
                        && r.version_number.as_deref() == Some("mc1.21.11-0.8.14-fabric")));
            }
        }
        let err = list_mods(&e, "missing").await.unwrap_err();
        assert_eq!((err.status(), err.raw_code()), (404, Some("instance_not_found")));
    }

    #[tokio::test]
    async fn ensure_branding_seeded_never_rewrites_under_open_handle() {
        let (_d, e) = engine_with(None);
        let pin = branding_pin_for_version(&e, "26.2", Loader::Fabric).unwrap();
        let mods = e.paths().instance_dir("reseed-test").join("mods");
        std::fs::create_dir_all(&mods).unwrap();
        let jar = mods.join(&pin.filename);
        let stale = b"stale brand jar bytes from the previous launcher".to_vec();
        std::fs::write(&jar, &stale).unwrap();
        std::fs::write(mods.join("espectral-menu-26.2-0.0.1.jar"), "old").unwrap();
        let inst = InstanceMeta {
            name: "reseed-test".into(),
            version: "26.2".into(),
            loader: Loader::Fabric,
            ..Default::default()
        };
        {
            use std::io::Read;
            let mut fh = std::fs::File::open(&jar).unwrap();
            ensure_branding_seeded(&e, &inst).await.unwrap();
            if cfg!(unix) {
                let mut seen = vec![];
                fh.read_to_end(&mut seen).unwrap();
                assert_eq!(seen, stale, "the open handle still reads the bytes it opened");
            }
        }
        let names = read_names(&mods);
        assert!(names.iter().all(|n| !n.ends_with(".tmp")), "no temp file left: {names:?}");
        assert!(!mods.join("espectral-menu-26.2-0.0.1.jar").exists(), "stale brand jar pruned");
        ensure_branding_seeded(&e, &inst).await.unwrap();
        assert_eq!(crate::download::sha1_file(&jar).await.unwrap(), pin.sha1.unwrap());
    }

    #[tokio::test]
    async fn install_preset_codes_and_notes() {
        let (_d, e) = engine_with(None);
        assert_eq!(install_preset(&e, "Invalid!", ModPreset::Branding).await.unwrap_err().status(), 409);
        assert_eq!(install_preset(&e, "no-such-instance", ModPreset::Branding).await.unwrap_err().status(), 404);
        write_instance(&e, "vanilla", "1.21.11", "vanilla");
        let r = install_preset(&e, "vanilla", ModPreset::Performance).await.unwrap();
        assert!(r.installed.is_empty() && r.notes[0].contains("needs a Fabric instance"));
        write_instance(&e, "old", "1.20.4", "fabric");
        let r = install_preset(&e, "old", ModPreset::Performance).await.unwrap();
        assert!(r.notes[0].contains("no performance mod bundle"));
        let mods = write_instance(&e, "brand", "26.3", "fabric");
        let r = install_preset(&e, "brand", ModPreset::Branding).await.unwrap();
        // the jar name follows the bundled assets/branding/branding.json (bumped every release)
        let jar = branding_pin_for_version(&e, "26.3", Loader::Fabric).unwrap().filename;
        assert!(jar.starts_with("espectral-menu-26.3-"), "{jar}");
        assert_eq!(r.installed, vec![jar.clone()]);
        assert!(mods.join(&jar).exists());
    }

    /// Modrinth's `files[].filename` becomes `<mods>/<filename>`: a crafted or
    /// compromised response must not reach `../instance.json` or another drive.
    #[test]
    fn download_names_must_be_plain_basenames() {
        for bad in [
            "../instance.json",
            "a/b.jar",
            "a\\b.jar",
            "C:x.jar",
            "..",
            ".hidden.jar",
            "x.jar.",
            "",
            "x\n.jar",
            "con.jar",
            "COM1.jar",
        ] {
            assert!(safe_download_name(&json!({ "filename": bad })).is_err(), "{bad:?}");
        }
        assert_eq!(
            safe_download_name(&json!({ "filename": "sodium-fabric-0.8.7+mc1.21.jar" })).unwrap(),
            "sodium-fabric-0.8.7+mc1.21.jar"
        );
    }

    #[test]
    fn filename_slug_helpers() {
        assert!(is_filename_for_slug("sodium-fabric-0.8.7.jar", "sodium"));
        assert!(is_filename_for_slug("ferrite-core-8.2.0.jar", "ferrite-core"));
        assert!(is_filename_for_slug("iris-mc1.21.1.jar", "iris"));
        assert!(is_filename_for_slug("modmenu_1.0.jar", "modmenu"));
        assert!(is_filename_for_slug("lithium.jar", "lithium"));
        assert!(is_filename_for_slug("a.jar", "a"));
        assert!(!is_filename_for_slug("lithium.jar", "sodium"));
        assert!(!is_filename_for_slug("ab.jar", "a"));
        assert!(is_filename_for_slug("SODIUM-FABRIC-0.8.7.JAR", "sodium"));
        assert!(is_filename_for_slug("sodium-fabric-0.8.7.jar.disabled", "sodium"));
        assert!(is_filename_for_slug("ferrite-core-8.2.0.jar", "Ferrite-Core"));
        assert_eq!(slugify_title("Ferrite Core"), "ferrite-core");
        assert_eq!(slugify_title("Sodium Extra"), "sodium-extra");
        assert_eq!(slugify_title("  X Y Z  "), "x-y-z");
        assert_eq!(slugify_title(""), "");
        assert_eq!(encode_uri_component("[\"26.2\"]"), "%5B%2226.2%22%5D");
        assert!(assert_safe_filename("a b+c@1.jar").is_ok());
        for bad in ["../x.jar", "x.zip", ".jar", "a/b.jar"] {
            assert_eq!(assert_safe_filename(bad).unwrap_err().raw_code(), Some("invalid_filename"), "{bad}");
        }
    }

    #[tokio::test]
    async fn set_mod_enabled_renames() {
        let (_d, e) = engine_with(None);
        let mods = write_instance(&e, "toggle", "1.21.11", "fabric");
        std::fs::write(mods.join("x.jar"), "x").unwrap();
        assert_eq!(set_mod_enabled(&e, "toggle", "x.jar", false).await.unwrap(), "x.jar");
        assert!(mods.join("x.jar.disabled").exists() && !mods.join("x.jar").exists());
        set_mod_enabled(&e, "toggle", "x.jar.disabled", true).await.unwrap();
        assert!(mods.join("x.jar").exists());
        let err = set_mod_enabled(&e, "toggle", "nope.jar", true).await.unwrap_err();
        assert_eq!((err.status(), err.raw_code()), (404, Some("mod_not_found")));
    }

    /// The set moved to a newer build of a mod the instance already has: that
    /// pin is not listed as a switched-off row (its switch had no file and
    /// failed with "mod not found"). A pin that really is missing still is,
    /// and turning it on downloads it.
    #[tokio::test]
    async fn superseded_pins_are_hidden_and_missing_pins_install_on_enable() {
        let pins = pins_by_version("1.21.11").unwrap();
        let old = pins.iter().find(|p| p.slug == "sodium").unwrap();
        let missing = pins.iter().find(|p| p.slug == "lithium").unwrap();
        let scratch = tempfile::tempdir().unwrap();
        std::fs::write(scratch.path().join("old.jar"), "old sodium build").unwrap();
        let old_hash = crate::download::sha1_file(&scratch.path().join("old.jar")).await.unwrap();

        let srv = MockServer::start(fake_modrinth(json!({}), json!({}), json!({}))).await;
        let cdn = srv.url("/cdn");
        let pinned = json!({
            missing.version_id.clone(): modrinth_version("lithium", &missing.version_id, json!([]), &format!("{cdn}/lithium.jar")),
        });
        let server =
            MockServer::start(fake_modrinth(json!({}), pinned, json!({ old_hash: old.project_id.clone() }))).await;
        let (_d, e) = engine_with(Some(&server));
        let mods = write_instance(&e, "superseded", "1.21.11", "fabric");
        std::fs::copy(scratch.path().join("old.jar"), mods.join("sodium-fabric-0.0.1.jar")).unwrap();

        let rows = list_mods(&e, "superseded").await.unwrap();
        assert!(
            !rows.iter().any(|r| !r.installed && r.project_slug.as_deref() == Some("sodium")),
            "superseded sodium pin listed: {rows:?}"
        );
        let row = rows.iter().find(|r| !r.installed && r.project_slug.as_deref() == Some("lithium")).unwrap();
        assert_eq!(row.filename, "lithium-1.0.0.jar");

        assert_eq!(set_mod_enabled(&e, "superseded", &row.filename, true).await.unwrap(), "lithium-1.0.0.jar");
        assert_eq!(std::fs::read_to_string(mods.join("lithium-1.0.0.jar")).unwrap(), "jar:lithium.jar");
    }

    fn modrinth_version(project: &str, version: &str, deps: Value, file_url: &str) -> Value {
        json!({
            "id": version, "project_id": project, "version_number": "1.0.0", "status": "listed",
            "dependencies": deps,
            "files": [{ "primary": true, "filename": format!("{project}-1.0.0.jar"), "url": file_url, "hashes": {}, "size": null }]
        })
    }

    /// Fake Modrinth: versions per project, pinned versions, installed-by-hash, titles, jar bytes.
    fn fake_modrinth(
        versions: Value,
        pinned: Value,
        installed_by_hash: Value,
    ) -> impl Fn(&MockRequest) -> MockResponse + Send + Sync + 'static {
        move |req: &MockRequest| {
            let path = req.path.clone();
            if let Some(rest) = path.strip_prefix("/cdn/") {
                return MockResponse::ok(&format!("jar:{rest}"));
            }
            if path.ends_with("/version_files") && req.method == "POST" {
                let body = req.body_json().unwrap();
                let mut out = Map::new();
                for h in body["hashes"].as_array().unwrap() {
                    if let Some(p) = installed_by_hash.get(h.as_str().unwrap()) {
                        out.insert(h.as_str().unwrap().into(), json!({ "project_id": p }));
                    }
                }
                return MockResponse::json(&Value::Object(out));
            }
            if let Some(rest) = path.strip_prefix("/v2/project/") {
                let id = rest.split('/').next().unwrap();
                return MockResponse::json(&versions.get(id).cloned().unwrap_or(json!([])));
            }
            if let Some(id) = path.strip_prefix("/v2/version/") {
                if let Some(v) = pinned.get(id) {
                    return MockResponse::json(v);
                }
            }
            if let Some(q) = path.strip_prefix("/v2/projects?ids=") {
                let decoded = url::form_urlencoded::parse(format!("x={q}").as_bytes()).next().unwrap().1.into_owned();
                let ids: Vec<String> = serde_json::from_str(&decoded).unwrap();
                return MockResponse::json(&Value::Array(
                    ids.iter()
                        .map(|id| json!({ "id": id, "title": format!("Title {id}"), "slug": id.to_lowercase() }))
                        .collect(),
                ));
            }
            MockResponse::status(404)
        }
    }

    #[tokio::test]
    async fn plan_mod_install_classifies_dependencies() {
        let sha = crate::download::sha1_hex;
        let server = MockServer::start(fake_modrinth(
            json!({
                "PROOT1": [modrinth_version("PROOT1", "root-v", json!([
                    { "project_id": "PDEPB1", "dependency_type": "required" },
                    { "project_id": "PAPI01", "dependency_type": "required" },
                    { "project_id": "PEMB01", "dependency_type": "embedded" },
                    { "project_id": "PMISS1", "dependency_type": "required" },
                    { "project_id": "POPT01", "dependency_type": "optional" },
                    { "project_id": "PENEMY", "dependency_type": "incompatible" }
                ]), "http://x/cdn/r")],
                "PDEPB1": [modrinth_version("PDEPB1", "b-v", json!([{ "project_id": "PDEPC1", "version_id": "c-pinned", "dependency_type": "required" }]), "http://x/cdn/b")],
                "PMISS1": []
            }),
            json!({ "c-pinned": modrinth_version("PDEPC1", "c-pinned", json!([]), "http://x/cdn/c") }),
            json!({ sha(b"installed-api"): "PAPI01", sha(b"installed-enemy"): "PENEMY" }),
        ))
        .await;
        let (_d, e) = engine_with(Some(&server));
        let mods = write_instance(&e, "deps-plan", "26.2", "fabric");
        std::fs::write(mods.join("whatever-api.jar"), "installed-api").unwrap();
        std::fs::write(mods.join("old.jar"), "installed-enemy").unwrap();
        let inst = crate::resolver::load_instance_meta(&e, "deps-plan").unwrap();
        let plan = plan_mod_install(&e, &inst, "PROOT1", "fabric").await.unwrap();
        let ids = |v: &[ModRef]| v.iter().map(|r| r.project_id.clone()).collect::<Vec<_>>();
        assert_eq!(
            plan.installs.iter().map(|(p, _)| p.as_str()).collect::<Vec<_>>(),
            vec!["PROOT1", "PDEPB1", "PDEPC1"]
        );
        assert_eq!(
            plan.dependencies.iter().map(|d| d.title.as_str()).collect::<Vec<_>>(),
            vec!["Title PDEPB1", "Title PDEPC1"]
        );
        assert_eq!(ids(&plan.missing), vec!["PMISS1"]);
        assert_eq!(ids(&plan.optional), vec!["POPT01"]);
        assert_eq!(ids(&plan.conflicts), vec!["PENEMY"]);
        assert_eq!(plan.project.title, "Title PROOT1");
        let err = plan_mod_install(&e, &inst, "NOPE", "fabric").await.unwrap_err();
        assert_eq!((err.status(), err.raw_code()), (404, Some("MOD_NOT_FOUND_FOR_VERSION")));
    }

    #[tokio::test]
    async fn install_modrinth_mod_downloads_mod_and_missing_deps() {
        let srv = MockServer::start(fake_modrinth(json!({}), json!({}), json!({}))).await;
        let cdn = srv.url("/cdn");
        let server = MockServer::start(fake_modrinth(
            json!({
                "PROOT2": [modrinth_version("PROOT2", "root2-v", json!([{ "project_id": "PDEPB2", "dependency_type": "required" }]), &format!("{cdn}/PROOT2.jar"))],
                "PDEPB2": [modrinth_version("PDEPB2", "b2-v", json!([]), &format!("{cdn}/PDEPB2.jar"))]
            }),
            json!({}),
            json!({}),
        ))
        .await;
        let (_d, e) = engine_with(Some(&server));
        let mods = write_instance(&e, "deps-install", "26.2", "fabric");
        let mut rx = e.subscribe();
        let res = install_modrinth_mod(&e, "deps-install", "PROOT2", Some("fabric"), None).await.unwrap();
        let mut installed = res.installed.clone();
        installed.sort();
        assert_eq!(installed, vec!["PDEPB2-1.0.0.jar", "PROOT2-1.0.0.jar"]);
        let mut on_disk = read_names(&mods);
        on_disk.sort();
        assert_eq!(on_disk, installed);
        assert_eq!(std::fs::read_to_string(mods.join("PROOT2-1.0.0.jar")).unwrap(), "jar:PROOT2.jar");
        let mut phases = vec![];
        while let Ok(ev) = rx.try_recv() {
            if let EngineEvent::ModProgress(p) = ev {
                phases.push(p.phase.unwrap_or_default());
            }
        }
        assert_eq!(phases.first().map(String::as_str), Some("start"));
        assert_eq!(phases.last().map(String::as_str), Some("done"));
        assert_eq!(phases.iter().filter(|p| *p == "done").count(), 3, "{phases:?}");
    }

    #[test]
    fn duplicate_mod_ids_keep_the_newest_build() {
        use std::io::Write;
        let d = tempfile::tempdir().unwrap();
        let jar = |file: &str, fmj: &str| {
            let mut w = zip::ZipWriter::new(std::fs::File::create(d.path().join(file)).unwrap());
            w.start_file("fabric.mod.json", zip::write::SimpleFileOptions::default()).unwrap();
            w.write_all(fmj.as_bytes()).unwrap();
            w.finish().unwrap();
        };
        // Name order puts the newer Sodium first; versions decide, not names.
        jar("sodium-fabric-0.7.10+mc1.21.8.jar", r#"{"id":"sodium","version":"0.7.10+mc1.21.8"}"#);
        jar("sodium-fabric-0.7.2+mc1.21.8.jar", r#"{"id":"sodium","version":"0.7.2+mc1.21.8"}"#);
        jar("iris.jar", r#"{"id":"iris","version":"1.9.6+mc1.21.8"}"#);
        // Unparseable versions are Fabric's to report, never guessed at.
        jar("odd-a.jar", r#"{"id":"odd","version":"r12"}"#);
        jar("odd-b.jar", r#"{"id":"odd","version":"r13"}"#);
        let healed = disable_duplicate_mod_ids(d.path());
        assert_eq!(
            healed,
            vec![("sodium-fabric-0.7.2+mc1.21.8.jar".to_string(), "sodium-fabric-0.7.10+mc1.21.8.jar".to_string())]
        );
        assert!(d.path().join("sodium-fabric-0.7.2+mc1.21.8.jar.disabled").exists());
        assert!(d.path().join("odd-a.jar").exists() && d.path().join("odd-b.jar").exists());
        assert!(disable_duplicate_mod_ids(d.path()).is_empty(), "second launch finds nothing to do");
    }

    /// Dynamic pins (1.21.8): Iris names the exact Sodium build it shipped
    /// with (an older one than the set's newest). The set must keep ONE
    /// Sodium — two jars with mod id `sodium` stop Fabric at boot.
    #[tokio::test]
    async fn install_preset_keeps_one_build_per_pinned_project() {
        let srv = MockServer::start(fake_modrinth(json!({}), json!({}), json!({}))).await;
        let cdn = srv.url("/cdn");
        let mut versions = Map::new();
        let mut pinned = Map::new();
        for (slug, pid) in PERFORMANCE_PROJECTS {
            let deps = if slug == "iris" {
                json!([{ "project_id": "AANobbMI", "version_id": "sodium-old", "dependency_type": "required" }])
            } else {
                json!([])
            };
            let v = modrinth_version(pid, &format!("{slug}-new"), deps, &format!("{cdn}/{slug}.jar"));
            versions.insert(pid.into(), json!([v.clone()]));
            pinned.insert(format!("{slug}-new"), v);
        }
        let mut old = modrinth_version("AANobbMI", "sodium-old", json!([]), &format!("{cdn}/sodium-old.jar"));
        old["files"][0]["filename"] = json!("sodium-old.jar");
        pinned.insert("sodium-old".into(), old);
        let server = MockServer::start(fake_modrinth(Value::Object(versions), Value::Object(pinned), json!({}))).await;
        let (_d, e) = engine_with(Some(&server));
        let mods = write_instance(&e, "dyn", "1.21.8", "fabric");
        let r = install_preset(&e, "dyn", ModPreset::Performance).await.unwrap();
        assert_eq!(r.installed.len(), 8, "{:?}", r.installed);
        assert!(r.installed.contains(&"AANobbMI-1.0.0.jar".to_string()));
        assert!(!mods.join("sodium-old.jar").exists(), "{:?}", read_names(&mods));
    }

    #[tokio::test]
    async fn search_maps_hits_and_installed_flags() {
        let server = MockServer::start(|req| {
            if req.path.ends_with("/version_files") {
                return MockResponse::json(&json!({}));
            }
            assert!(req.path.starts_with("/v2/search?query="), "{}", req.path);
            MockResponse::json(&json!({
                "hits": [
                    { "project_id": "uXXizFIs", "slug": "ferrite-core", "title": "FerriteCore", "description": "d",
                      "icon_url": null, "downloads": 5, "versions": ["26.2"], "latest_version": "9.0.0",
                      "client_side": "required", "server_side": "optional" },
                    { "project_id": "x", "slug": "other", "title": "Ferrite Core", "description": "", "downloads": 1, "versions": [] }
                ],
                "total_hits": 40
            }))
        })
        .await;
        let (_d, e) = engine_with(Some(&server));
        let mods = write_instance(&e, "s", "26.2", "fabric");
        std::fs::write(mods.join("ferrite-core-9.0.0.jar.disabled"), "x").unwrap();
        let fer = ModrinthSearchQuery {
            q: "fer core".into(),
            version: Some("26.2".into()),
            loader: Some("fabric".into()),
            instance: Some("s".into()),
            offset: 12,
            ..Default::default()
        };
        let r = search_modrinth(&e, &fer).await.unwrap();
        assert_eq!((r.total, r.offset, r.limit), (40, 12, 12));
        assert_eq!(r.results[0].installed, Some(true));
        assert_eq!(r.results[1].installed, Some(true), "slugified title matches");
        assert_eq!(r.results[0].client_side.as_deref(), Some("required"));
        assert_eq!(r.results[0].server_side.as_deref(), Some("optional"));
        let facets = server.requests()[0].path.clone();
        assert!(facets.starts_with("/v2/search?query=fer+core&facets="), "{facets}");
        assert!(facets.contains("limit=12&offset=12&index=relevance"));
        let q: Vec<(String, String)> =
            url::form_urlencoded::parse(facets.split_once('?').unwrap().1.as_bytes()).into_owned().collect();
        let want = r#"[["project_type:mod"],["categories:fabric"],["client_side!=unsupported"],["versions:26.2"]]"#;
        assert_eq!(q[1].1, want);
        let bad = ModrinthSearchQuery { instance: Some("bad/name".into()), ..Default::default() };
        let err = search_modrinth(&e, &bad).await.unwrap_err();
        assert_eq!(err.status(), 409);
    }

    #[tokio::test]
    async fn search_failure_is_modrinth_search_failed() {
        let server = MockServer::start(|_| MockResponse::status(404)).await;
        let (_d, e) = engine_with(Some(&server));
        let err = search_modrinth(&e, &ModrinthSearchQuery::default()).await.unwrap_err();
        assert_eq!((err.status(), err.raw_code()), (404, Some("MODRINTH_SEARCH_FAILED")));
        assert_eq!(server.hits(), 3, "2 retries");
    }

    #[tokio::test]
    async fn version_change_plan_and_apply() {
        let sha = crate::download::sha1_hex;
        let srv = MockServer::start(|_| MockResponse::status(404)).await;
        let cdn = srv.url("/cdn");
        drop(srv);
        let server = MockServer::start(fake_modrinth(
            json!({
                "PKEEP": [{ "id": "k2", "project_id": "PKEEP", "version_number": "2", "status": "listed",
                            "files": [{ "primary": true, "filename": "keep.jar", "url": "u", "hashes": { "sha1": sha(b"keep") } }] }],
                "PUPD": [{ "id": "u2", "project_id": "PUPD", "version_number": "2.0", "status": "listed",
                           "files": [{ "primary": true, "filename": "upd-2.jar", "url": format!("{cdn}/upd"), "hashes": {} }] }]
            }),
            json!({}),
            json!({ sha(b"keep"): "PKEEP", sha(b"upd"): "PUPD", sha(b"gone"): "PGONE" }),
        ))
        .await;
        let (_d, e) = engine_with(Some(&server));
        let mods = write_instance(&e, "vc", "26.2", "fabric");
        std::fs::write(mods.join("keep.jar"), "keep").unwrap();
        std::fs::write(mods.join("upd-1.jar.disabled"), "upd").unwrap();
        std::fs::write(mods.join("gone.jar"), "gone").unwrap();
        std::fs::write(mods.join("random.jar"), "random").unwrap();
        std::fs::write(mods.join("espectral-menu-26.2-1.6.2.jar"), "brand").unwrap();
        let inst = crate::resolver::load_instance_meta(&e, "vc").unwrap();

        let idle = plan_mods_for_target(&e, &inst, &VersionTarget { version: None, loader: Some(Loader::Vanilla) })
            .await
            .unwrap();
        assert_eq!(idle.as_array().unwrap().len(), 4);
        assert!(idle.as_array().unwrap().iter().all(|r| r["action"] == "idle"));

        let target = VersionTarget { version: Some("1.21.5".into()), loader: Some(Loader::Neoforge) };
        let plan = plan_mods_for_target(&e, &inst, &target).await.unwrap();
        let by: std::collections::HashMap<String, Value> =
            plan.as_array().unwrap().iter().map(|r| (r["filename"].as_str().unwrap().to_string(), r.clone())).collect();
        assert_eq!(by["keep.jar"]["action"], "keep");
        assert_eq!(by["keep.jar"]["title"], "Title PKEEP");
        assert_eq!(by["upd-1.jar"]["action"], "update");
        assert_eq!(by["upd-1.jar"]["to"]["filename"], "upd-2.jar");
        assert_eq!(by["upd-1.jar"]["enabled"], false);
        assert_eq!(by["gone.jar"]["reason"], "no_build");
        assert_eq!(by["random.jar"]["reason"], "unknown");
        let keys: Vec<&String> = by["random.jar"].as_object().unwrap().keys().collect();
        assert_eq!(keys, vec!["filename", "enabled", "title", "action", "reason"]);

        // Version changes pass through the typed review plan before applying the downloads.
        let reviewed: Vec<crate::types::VersionChangeMod> = serde_json::from_value(plan.clone()).unwrap();
        let apply_plan = serde_json::to_value(reviewed).unwrap();
        assert_eq!(apply_plan, plan);

        // apply: the cdn is gone (dropped server), so the update fails and the old jar is disabled
        let res = apply_mods_plan(&e, "vc", &apply_plan).await.unwrap();
        assert_eq!(res["errors"].as_array().unwrap().len(), 1);
        assert_eq!(res["errors"][0]["filename"], "upd-1.jar");
        let disabled: Vec<&str> = res["disabled"].as_array().unwrap().iter().map(|v| v.as_str().unwrap()).collect();
        assert!(disabled.contains(&"gone.jar") && disabled.contains(&"random.jar") && disabled.contains(&"upd-1.jar"));
        assert!(mods.join("gone.jar.disabled").exists() && mods.join("random.jar.disabled").exists());
        assert!(mods.join("keep.jar").exists());
    }

    fn make_fabric_jar(meta: Value) -> Vec<u8> {
        use std::io::Write;
        let buf = std::io::Cursor::new(Vec::new());
        let mut zw = zip::ZipWriter::new(buf);
        zw.start_file("fabric.mod.json", zip::write::SimpleFileOptions::default()).unwrap();
        zw.write_all(meta.to_string().as_bytes()).unwrap();
        zw.finish().unwrap().into_inner()
    }

    #[tokio::test]
    async fn delete_mod_removes_enabled_disabled_and_protects_branding() {
        let (_d, e) = engine_with(None);
        let mods = write_instance(&e, "del", "26.3", "fabric");
        std::fs::write(mods.join("foo.jar"), b"abc").unwrap();
        std::fs::write(mods.join("bar.jar.disabled"), b"def").unwrap();
        std::fs::write(mods.join("espectral-menu-26.3-1.9.4.jar"), b"brand").unwrap();

        // Running instance refuses delete (409 ALREADY_RUNNING)
        e.active_instances().insert("del");
        let err = e.delete_mod("del", "foo.jar").await.unwrap_err().envelope();
        assert_eq!((err.status, err.code.as_str()), (409, "ALREADY_RUNNING"));
        e.active_instances().remove("del");

        // Branding jar is protected (400 branding_protected)
        let err = e.delete_mod("del", "espectral-menu-26.3-1.9.4.jar").await.unwrap_err().envelope();
        assert_eq!((err.status, err.code.as_str()), (400, "branding_protected"));

        // Enabled and disabled jars delete cleanly
        let r1 = e.delete_mod("del", "foo.jar").await.unwrap();
        assert_eq!(r1.deleted, "foo.jar");
        assert!(!mods.join("foo.jar").exists());

        let r2 = e.delete_mod("del", "bar.jar").await.unwrap();
        assert_eq!(r2.deleted, "bar.jar");
        assert!(!mods.join("bar.jar.disabled").exists());

        // Missing -> 404 mod_not_found
        let err = e.delete_mod("del", "missing.jar").await.unwrap_err().envelope();
        assert_eq!((err.status, err.code.as_str()), (404, "mod_not_found"));
    }

    #[tokio::test]
    async fn version_switch_and_modrinth_preview_bring_iris_along_with_sodium() {
        let sha = crate::download::sha1_hex;
        let sodium_092 = make_fabric_jar(json!({
            "id": "sodium", "name": "Sodium", "version": "0.9.2+mc26.3",
            "depends": { "minecraft": "26.3.x" }
        }));
        let sodium_093 = make_fabric_jar(json!({
            "id": "sodium", "name": "Sodium", "version": "0.9.3+mc26.3",
            "depends": { "minecraft": "26.3.x" }
        }));
        let iris_117 = make_fabric_jar(json!({
            "id": "iris", "name": "Iris", "version": "1.11.7+mc26.3",
            "depends": { "sodium": ["0.9.x"] }
        }));
        let iris_118 = make_fabric_jar(json!({
            "id": "iris", "name": "Iris", "version": "1.11.8+mc26.3",
            "depends": { "sodium": [">=0.9.3"] }
        }));
        let addon_jar = make_fabric_jar(json!({
            "id": "cool-addon", "name": "Cool Addon", "version": "1.0.0",
            "depends": { "minecraft": "26.3.x", "sodium": ">=0.9.3" }
        }));

        let s92_sha = sha(&sodium_092);
        let s93_sha = sha(&sodium_093);
        let i17_sha = sha(&iris_117);
        let i18_sha = sha(&iris_118);
        let add_sha = sha(&addon_jar);

        let cdn = MockServer::start({
            let s93 = sodium_093.clone();
            let i18 = iris_118.clone();
            let add = addon_jar.clone();
            move |req| match req.path.as_str() {
                "/sodium-093.jar" => MockResponse::bytes(s93.clone()),
                "/iris-118.jar" => MockResponse::bytes(i18.clone()),
                "/cool-addon.jar" => MockResponse::bytes(add.clone()),
                _ => MockResponse::status(404),
            }
        })
        .await;
        let cdn_url = cdn.url("");

        let (s92_len, s93_len, i17_len, i18_len, add_len) =
            (sodium_092.len(), sodium_093.len(), iris_117.len(), iris_118.len(), addon_jar.len());

        let api = MockServer::start(move |req| {
            let p = req.path.as_str();
            let s92_v = json!({
                "id": "vS92", "project_id": SODIUM_PROJECT_ID, "version_number": "mc26.3-0.9.2-fabric",
                "name": "Sodium 0.9.2", "version_type": "release", "status": "listed",
                "date_published": "2026-11-01T00:00:00Z", "dependencies": [],
                "files": [{ "primary": true, "filename": "sodium-fabric-0.9.2+mc26.3.jar",
                            "url": format!("{cdn_url}/sodium-092.jar"), "size": s92_len,
                            "hashes": { "sha1": s92_sha } }]
            });
            let s93_v = json!({
                "id": "vS93", "project_id": SODIUM_PROJECT_ID, "version_number": "mc26.3-0.9.3-fabric",
                "name": "Sodium 0.9.3", "version_type": "beta", "status": "listed",
                "date_published": "2026-11-15T00:00:00Z", "dependencies": [],
                "files": [{ "primary": true, "filename": "sodium-fabric-0.9.3+mc26.3.jar",
                            "url": format!("{cdn_url}/sodium-093.jar"), "size": s93_len,
                            "hashes": { "sha1": s93_sha } }]
            });
            let i17_v = json!({
                "id": "vI17", "project_id": IRIS_PROJECT_ID, "version_number": "1.11.7+26.3-fabric",
                "name": "Iris 1.11.7", "version_type": "release", "status": "listed",
                "date_published": "2026-11-01T00:00:00Z",
                "dependencies": [{ "dependency_type": "required", "project_id": SODIUM_PROJECT_ID, "version_id": "vS92" }],
                "files": [{ "primary": true, "filename": "iris-fabric-1.11.7+mc26.3.jar",
                            "url": format!("{cdn_url}/iris-117.jar"), "size": i17_len,
                            "hashes": { "sha1": i17_sha } }]
            });
            let i18_v = json!({
                "id": "vI18", "project_id": IRIS_PROJECT_ID, "version_number": "1.11.8+26.3-fabric",
                "name": "Iris 1.11.8", "version_type": "beta", "status": "listed",
                "date_published": "2026-11-15T00:00:00Z",
                "dependencies": [{ "dependency_type": "required", "project_id": SODIUM_PROJECT_ID, "version_id": "vS93" }],
                "files": [{ "primary": true, "filename": "iris-fabric-1.11.8+mc26.3.jar",
                            "url": format!("{cdn_url}/iris-118.jar"), "size": i18_len,
                            "hashes": { "sha1": i18_sha } }]
            });
            let add_v = json!({
                "id": "vADD", "project_id": "PADDON", "version_number": "1.0.0",
                "name": "Cool Addon 1.0", "version_type": "release", "status": "listed",
                "date_published": "2026-11-16T00:00:00Z",
                "dependencies": [{ "dependency_type": "required", "project_id": SODIUM_PROJECT_ID }],
                "files": [{ "primary": true, "filename": "cool-addon-1.0.0.jar",
                            "url": format!("{cdn_url}/cool-addon.jar"), "size": add_len,
                            "hashes": { "sha1": add_sha } }]
            });

            if p == "/v2/version_files" {
                let mut m = Map::new();
                m.insert(s92_sha.clone(), s92_v);
                m.insert(i17_sha.clone(), i17_v);
                return MockResponse::json(&Value::Object(m));
            }
            if p == "/v2/version/vS93" {
                return MockResponse::json(&s93_v);
            }
            if p == "/v2/version/vI18" {
                return MockResponse::json(&i18_v);
            }
            if p == "/v2/version/vADD" {
                return MockResponse::json(&add_v);
            }
            if p.starts_with(&format!("/v2/project/{SODIUM_PROJECT_ID}/version")) {
                return MockResponse::json(&json!([s93_v, s92_v]));
            }
            if p.starts_with(&format!("/v2/project/{IRIS_PROJECT_ID}/version")) {
                return MockResponse::json(&json!([i18_v, i17_v]));
            }
            if p.starts_with("/v2/project/PADDON/version") {
                return MockResponse::json(&json!([add_v]));
            }
            if p.starts_with("/v2/projects?ids=") {
                return MockResponse::json(&json!([
                    { "id": SODIUM_PROJECT_ID, "title": "Sodium" },
                    { "id": IRIS_PROJECT_ID, "title": "Iris Shaders" },
                    { "id": "PADDON", "title": "Cool Addon" }
                ]));
            }
            MockResponse::status(404)
        })
        .await;

        let (_d, e) = engine_with(Some(&api));
        let mods = write_instance(&e, "guaka", "26.3", "fabric");
        std::fs::write(mods.join("sodium-fabric-0.9.2+mc26.3.jar"), &sodium_092).unwrap();
        std::fs::write(mods.join("iris-fabric-1.11.7+mc26.3.jar"), &iris_117).unwrap();

        // 1. Version listing shows both 0.9.3 (beta) and 0.9.2 (release, installed)
        let vers = e.list_mod_versions("guaka", "sodium-fabric-0.9.2+mc26.3.jar").await.unwrap();
        assert_eq!(vers.versions.len(), 2);
        assert!(vers.versions.iter().any(|v| v.version_id == "vS92" && v.installed));
        assert!(vers.versions.iter().any(|v| v.version_id == "vS93" && v.version_type == "beta" && !v.installed));

        // 2. Switching Sodium -> 0.9.3 automatically plans Iris -> 1.11.8 as companion!
        let plan = e.plan_mod_version_switch("guaka", "sodium-fabric-0.9.2+mc26.3.jar", "vS93").await.unwrap();
        assert_eq!(plan.companions.len(), 1);
        assert_eq!(plan.companions[0].project_id, IRIS_PROJECT_ID);
        assert_eq!(plan.companions[0].to_version_id, "vI18");

        // 3. Previewing Cool Addon (requires sodium >=0.9.3 in fabric.mod.json)
        //    automatically detects Sodium needs upgrade AND brings Iris along!
        let preview = e.preview_modrinth_install("guaka", "PADDON", None, Vec::new()).await.unwrap();
        assert!(preview.needs_confirmation);
        assert_eq!(preview.upgrades.len(), 2, "upgrades: {:?}", preview.upgrades);
        assert!(preview.upgrades.iter().any(|u| u.project_id == SODIUM_PROJECT_ID && u.to_version_id == "vS93"));
        assert!(preview.upgrades.iter().any(|u| u.project_id == IRIS_PROJECT_ID && u.to_version_id == "vI18"));
        assert!(preview.compat_issues.is_empty(), "all issues resolved by upgrades: {:?}", preview.compat_issues);

        // 4. Applying Sodium switch (+ Iris companion) swaps both jars atomically!
        let applied =
            e.apply_mod_version_switch("guaka", "sodium-fabric-0.9.2+mc26.3.jar", "vS93", true).await.unwrap();
        assert_eq!(applied.changed.len(), 2);
        assert!(mods.join("sodium-fabric-0.9.3+mc26.3.jar").exists());
        assert!(!mods.join("sodium-fabric-0.9.2+mc26.3.jar").exists());
        assert!(mods.join("iris-fabric-1.11.8+mc26.3.jar").exists());
        assert!(!mods.join("iris-fabric-1.11.7+mc26.3.jar").exists());

        // 5. After upgrading, compatibility report is 100% clean!
        let compat = e.check_mods_compat("guaka").await.unwrap();
        assert_eq!(compat.error_count, 0, "issues: {:?}", compat.issues);
    }

    /// Versions arrive newest-first; `best_version_for` must still pick the
    /// newest release over newer betas/alphas, and only fall back to beta
    /// when the project publishes no release at all.
    #[tokio::test]
    async fn best_version_prefers_release_over_beta_alpha() {
        let v = |id: &str, vt: &str| {
            json!({
                "id": id, "project_id": "PCHAN", "version_number": id, "version_type": vt, "status": "listed",
                "files": [{ "primary": true, "filename": format!("p-{id}.jar"), "url": "u", "hashes": {} }]
            })
        };
        let server = MockServer::start(fake_modrinth(
            json!({ "PCHAN": [v("a3", "alpha"), v("b2", "beta"), v("r1", "release")], "PBETA": [v("b9", "beta")] }),
            json!({}),
            json!({}),
        ))
        .await;
        let (_d, e) = engine_with(Some(&server));
        let best = best_version_for(&e, "PCHAN", "26.3", "fabric").await.unwrap().unwrap();
        assert_eq!(s(&best, "id").as_deref(), Some("r1"));
        let best = best_version_for(&e, "PBETA", "26.3", "fabric").await.unwrap().unwrap();
        assert_eq!(s(&best, "id").as_deref(), Some("b9"), "beta fallback when no release");
        let beta =
            best_version_for_channel(&e, "PCHAN", "26.3", "fabric", ReleaseChannel::Beta).await.unwrap().unwrap();
        assert_eq!(s(&beta, "id").as_deref(), Some("b2"), "beta channel prefers the newest beta");
        let alpha =
            best_version_for_channel(&e, "PCHAN", "26.3", "fabric", ReleaseChannel::Alpha).await.unwrap().unwrap();
        assert_eq!(s(&alpha, "id").as_deref(), Some("a3"), "alpha channel prefers the newest alpha");
    }

    /// index=relevance for a real query, index=downloads for explore; a valid
    /// explicit sort wins and a bogus one falls back to the default.
    #[tokio::test]
    async fn search_uses_relevance_for_query_and_downloads_for_explore() {
        let server = MockServer::start(|_| MockResponse::json(&json!({ "hits": [], "total_hits": 0 }))).await;
        let (_d, e) = engine_with(Some(&server));
        let index_of = |i: usize| {
            let search_reqs: Vec<String> =
                server.requests().into_iter().filter(|r| r.path.starts_with("/v2/search")).map(|r| r.path).collect();
            let path = &search_reqs[i];
            url::form_urlencoded::parse(path.split_once('?').unwrap().1.as_bytes())
                .into_owned()
                .find(|(k, _)| k == "index")
                .map(|(_, v)| v)
                .unwrap_or_default()
        };
        // Identical URLs would be served from the search cache; clear it so every call hits the mock.
        let fresh = |e: &Engine| e.content_state().search_cache.lock().unwrap_or_else(|p| p.into_inner()).clear();
        let zoom = |sort: Option<&str>| ModrinthSearchQuery {
            q: "zoomify".into(),
            sort: sort.map(str::to_string),
            ..Default::default()
        };
        let explore = |sort: Option<&str>| ModrinthSearchQuery { sort: sort.map(str::to_string), ..Default::default() };
        fresh(&e);
        search_modrinth(&e, &zoom(None)).await.unwrap();
        assert_eq!(index_of(0), "relevance");
        fresh(&e);
        search_modrinth(&e, &explore(None)).await.unwrap();
        assert_eq!(index_of(1), "downloads");
        fresh(&e);
        search_modrinth(&e, &zoom(Some("newest"))).await.unwrap();
        assert_eq!(index_of(2), "newest");
        fresh(&e);
        search_modrinth(&e, &zoom(Some("bogus"))).await.unwrap();
        assert_eq!(index_of(3), "relevance", "invalid sort falls back to relevance");
        fresh(&e);
        search_modrinth(&e, &explore(Some("bogus"))).await.unwrap();
        assert_eq!(index_of(4), "downloads", "invalid sort falls back to downloads on explore");
    }

    /// `hit.installed` comes from the resolved Modrinth project id (sha1 ->
    /// /version_files): a jar whose filename matches a slug but hashes to a
    /// DIFFERENT project must not flag that slug installed; only jars that
    /// Modrinth does not know fall back to filename matching.
    #[tokio::test]
    async fn search_installed_matches_by_project_id_not_slug() {
        let hits = json!([
            { "project_id": "PFC", "slug": "ferrite-core", "title": "FerriteCore", "description": "", "downloads": 1, "versions": [] },
            { "project_id": "POTHER", "slug": "other-mod", "title": "Other", "description": "", "downloads": 1, "versions": [] },
            { "project_id": "PUNK", "slug": "unknown", "title": "Unknown Mod", "description": "", "downloads": 1, "versions": [] }
        ]);
        let hash_of = crate::download::sha1_hex(b"other-jar");
        let server = MockServer::start(move |req| {
            if req.path.starts_with("/v2/search") {
                return MockResponse::json(&json!({ "hits": hits.clone(), "total_hits": 3 }));
            }
            if req.path.ends_with("/version_files") && req.method == "POST" {
                let body = req.body_json().unwrap();
                let mut out = Map::new();
                for h in body["hashes"].as_array().unwrap() {
                    if h.as_str() == Some(hash_of.as_str()) {
                        out.insert(h.as_str().unwrap().into(), json!({ "project_id": "POTHER" }));
                    }
                }
                return MockResponse::json(&Value::Object(out));
            }
            MockResponse::status(404)
        })
        .await;
        let (_d, e) = engine_with(Some(&server));
        let mods = write_instance(&e, "inst", "26.3", "fabric");
        // The slug says ferrite-core but the jar is actually POTHER's file.
        std::fs::write(mods.join("ferrite-core-9.0.0.jar"), b"other-jar").unwrap();
        std::fs::write(mods.join("unknown-mod.jar"), b"not-on-modrinth").unwrap();
        let inst = ModrinthSearchQuery { q: "x".into(), instance: Some("inst".into()), ..Default::default() };
        let r = search_modrinth(&e, &inst).await.unwrap();
        let by_pid: std::collections::HashMap<String, Option<bool>> =
            r.results.iter().map(|p| (p.project_id.clone(), p.installed)).collect();
        assert_eq!(by_pid["POTHER"], Some(true), "project-id match despite odd filename");
        assert_eq!(by_pid["PFC"], Some(false), "slug guess must not flag a resolved jar");
        assert_eq!(by_pid["PUNK"], Some(true), "unresolved jar still matches by filename");
    }

    /// Server-only mods are filtered by the `client_side!=unsupported` facet
    /// unless the query opts in (verified live: Labrinth v2 honours `!=`).
    #[tokio::test]
    async fn search_filters_server_only_by_default() {
        let server = MockServer::start(|_| MockResponse::json(&json!({ "hits": [], "total_hits": 0 }))).await;
        let (_d, e) = engine_with(Some(&server));
        e.search_modrinth(crate::api::content::ModrinthSearchQuery { q: "x".into(), ..Default::default() })
            .await
            .unwrap();
        let facets_of = |i: usize| {
            let path = &server.requests()[i].path;
            let pairs: Vec<(String, String)> =
                url::form_urlencoded::parse(path.split_once('?').unwrap().1.as_bytes()).into_owned().collect();
            let raw = pairs.iter().find(|(k, _)| k == "facets").unwrap().1.clone();
            serde_json::from_str::<Value>(&raw).unwrap()
        };
        assert_eq!(facets_of(0), json!([["project_type:mod"], ["client_side!=unsupported"]]));
        e.search_modrinth(crate::api::content::ModrinthSearchQuery {
            q: "x".into(),
            include_server_only: true,
            ..Default::default()
        })
        .await
        .unwrap();
        assert_eq!(facets_of(1), json!([["project_type:mod"]]));
    }

    /// `cache/mod-staging/` stays under 128 MiB / 32 files, oldest mtime first.
    #[tokio::test]
    async fn staging_cache_prunes_oldest_over_cap() {
        let (_d, e) = engine_with(None);
        let dir = e.paths().data_dir().join("cache").join("mod-staging");
        std::fs::create_dir_all(&dir).unwrap();
        let base = std::time::SystemTime::UNIX_EPOCH;
        // 40 sparse 4 MiB files: 160 MiB > 128 MiB and 40 > 32; mtime i secs.
        for i in 0..40u64 {
            let p = dir.join(format!("{i:040x}.jar"));
            let f = std::fs::File::create(&p).unwrap();
            f.set_len(4 * 1024 * 1024).unwrap();
            f.set_modified(base + std::time::Duration::from_secs(i)).unwrap();
        }
        prune_staging_cache(&e);
        let left = read_names(&dir);
        assert_eq!(left.len(), 32, "{left:?}");
        for i in 0..8u64 {
            assert!(!left.contains(&format!("{i:040x}.jar")), "mtime-oldest evicted first");
        }
        assert!(left.contains(&format!("{:040x}.jar", 8)));
        // Under the caps, nothing is evicted.
        prune_staging_cache(&e);
        assert_eq!(read_names(&dir).len(), 32);
    }
}

#[cfg(test)]
mod compat_preview_tests {
    use super::*;
    use crate::fabric_compat::{CompatIssueKind, CompatSeverity};
    use crate::test_support::{temp_engine, MockResponse, MockServer};

    const ADDON: &str = "PADDON";
    const OLD_ADDON: &str = "POLDADDON";

    fn engine_with(server: &MockServer) -> (tempfile::TempDir, Engine) {
        let (d, e) = temp_engine();
        let api = server.url("/v2");
        e.update_content_settings(|s| {
            s.modrinth_api = api;
            s.modrinth_retry_backoff = std::time::Duration::from_millis(1);
            s.background_on_create = false;
        });
        (d, e)
    }

    fn write_instance(e: &Engine, name: &str, version: &str, loader: &str) -> PathBuf {
        let dir = e.paths().instance_dir(name);
        std::fs::create_dir_all(dir.join("mods")).unwrap();
        std::fs::write(
            dir.join("instance.json"),
            json!({ "name": name, "version": version, "loader": loader }).to_string(),
        )
        .unwrap();
        dir.join("mods")
    }

    fn make_fabric_jar(meta: Value) -> Vec<u8> {
        use std::io::Write;
        let buf = std::io::Cursor::new(Vec::new());
        let mut zw = zip::ZipWriter::new(buf);
        zw.start_file("fabric.mod.json", zip::write::SimpleFileOptions::default()).unwrap();
        zw.write_all(meta.to_string().as_bytes()).unwrap();
        zw.finish().unwrap().into_inner()
    }

    /// Modrinth records of Sodium 0.9.2 (release, installed) and 0.9.3 (beta).
    fn sodium_records(cdn: &str, s92_sha: &str, s93_sha: &str, s93_len: usize) -> (Value, Value) {
        let s92 = json!({
            "id": "vS92", "project_id": SODIUM_PROJECT_ID, "version_number": "mc26.3-0.9.2-fabric",
            "name": "Sodium 0.9.2", "version_type": "release", "status": "listed",
            "date_published": "2026-11-01T00:00:00Z", "dependencies": [],
            "files": [{ "primary": true, "filename": "sodium-fabric-0.9.2+mc26.3.jar",
                        "url": format!("{cdn}/sodium-092.jar"), "hashes": { "sha1": s92_sha } }]
        });
        let s93 = json!({
            "id": "vS93", "project_id": SODIUM_PROJECT_ID, "version_number": "mc26.3-0.9.3-fabric",
            "name": "Sodium 0.9.3", "version_type": "beta", "status": "listed",
            "date_published": "2026-11-15T00:00:00Z", "dependencies": [],
            "files": [{ "primary": true, "filename": "sodium-fabric-0.9.3+mc26.3.jar",
                        "url": format!("{cdn}/sodium-093.jar"), "size": s93_len, "hashes": { "sha1": s93_sha } }]
        });
        (s92, s93)
    }

    /// Installing an addon that needs Sodium >= 0.9.3 must show the blast radius before
    /// install: an installed jar that Modrinth lists as incompatible with the addon becomes a
    /// conflict, and an installed addon that tolerates only Sodium < 0.9.3 is reported broken
    /// by the planned upgrade (not by the current Sodium).
    #[tokio::test]
    async fn preview_catches_post_upgrade_break_and_reverse_incompatible() {
        let sha = crate::download::sha1_hex;
        let sodium_092 = make_fabric_jar(json!({
            "id": "sodium", "name": "Sodium", "version": "0.9.2+mc26.3", "depends": { "minecraft": "26.3.x" }
        }));
        let sodium_093 = make_fabric_jar(json!({
            "id": "sodium", "name": "Sodium", "version": "0.9.3+mc26.3", "depends": { "minecraft": "26.3.x" }
        }));
        let legacy_addon = make_fabric_jar(json!({
            "id": "legacy-addon", "name": "Legacy Addon", "version": "1.0.0",
            "depends": { "minecraft": "26.3.x", "sodium": "<0.9.3" }
        }));
        let cool_addon = make_fabric_jar(json!({
            "id": "cool-addon", "name": "Cool Addon", "version": "1.0.0",
            "depends": { "minecraft": "26.3.x", "sodium": ">=0.9.3" }
        }));
        let old_addon = b"not a fabric jar".to_vec();
        let (s92_sha, s93_sha, add_sha, old_sha) =
            (sha(&sodium_092), sha(&sodium_093), sha(&cool_addon), sha(&old_addon));
        let (s93_len, add_len) = (sodium_093.len(), cool_addon.len());

        let cdn = MockServer::start({
            let (s93, add) = (sodium_093.clone(), cool_addon.clone());
            move |req| match req.path.as_str() {
                "/sodium-093.jar" => MockResponse::bytes(s93.clone()),
                "/cool-addon.jar" => MockResponse::bytes(add.clone()),
                _ => MockResponse::status(404),
            }
        })
        .await;
        let cdn_url = cdn.url("");
        let api = MockServer::start(move |req| {
            let p = req.path.as_str();
            let (s92_v, s93_v) = sodium_records(&cdn_url, &s92_sha, &s93_sha, s93_len);
            let add_v = json!({
                "id": "vADD", "project_id": ADDON, "version_number": "1.0.0", "name": "Cool Addon 1.0",
                "version_type": "release", "status": "listed", "date_published": "2026-11-16T00:00:00Z",
                "dependencies": [{ "dependency_type": "required", "project_id": SODIUM_PROJECT_ID }],
                "files": [{ "primary": true, "filename": "cool-addon-1.0.0.jar",
                            "url": format!("{cdn_url}/cool-addon.jar"), "size": add_len, "hashes": { "sha1": add_sha } }]
            });
            let old_v = json!({
                "id": "vOLD", "project_id": OLD_ADDON, "version_number": "1.0.0", "version_type": "release",
                "status": "listed", "dependencies": [{ "dependency_type": "incompatible", "project_id": ADDON }],
                "files": []
            });
            if p == "/v2/version_files" {
                let mut m = Map::new();
                m.insert(s92_sha.clone(), s92_v);
                m.insert(old_sha.clone(), old_v);
                return MockResponse::json(&Value::Object(m));
            }
            if p == "/v2/version/vS93" {
                return MockResponse::json(&s93_v);
            }
            if p.starts_with(&format!("/v2/project/{SODIUM_PROJECT_ID}/version")) {
                return MockResponse::json(&json!([s93_v, s92_v]));
            }
            if p.starts_with(&format!("/v2/project/{ADDON}/version")) {
                return MockResponse::json(&json!([add_v]));
            }
            if p.starts_with("/v2/projects?ids=") {
                return MockResponse::json(&json!([
                    { "id": SODIUM_PROJECT_ID, "title": "Sodium" },
                    { "id": ADDON, "title": "Cool Addon" },
                    { "id": OLD_ADDON, "title": "Old Addon" }
                ]));
            }
            MockResponse::status(404)
        })
        .await;

        let (_d, e) = engine_with(&api);
        let mods = write_instance(&e, "post-upgrade", "26.3", "fabric");
        std::fs::write(mods.join("sodium-fabric-0.9.2+mc26.3.jar"), &sodium_092).unwrap();
        std::fs::write(mods.join("legacy-addon-1.0.jar"), &legacy_addon).unwrap();
        std::fs::write(mods.join("old-addon-1.0.jar"), &old_addon).unwrap();

        let preview = e.preview_modrinth_install("post-upgrade", ADDON, None, Vec::new()).await.unwrap();
        assert!(preview.conflicts.iter().any(|c| c.project_id == OLD_ADDON), "conflicts: {:?}", preview.conflicts);
        assert!(
            preview.upgrades.iter().any(|u| u.project_id == SODIUM_PROJECT_ID && u.to_version_id == "vS93"),
            "upgrades: {:?}",
            preview.upgrades
        );
        let broken = preview.compat_issues.iter().find(|i| i.filename == "legacy-addon-1.0.jar");
        assert!(
            broken.is_some_and(|i| i.kind == CompatIssueKind::IncompatibleDep
                && i.severity == CompatSeverity::Error
                && i.target_filename.as_deref() == Some("sodium-fabric-0.9.3+mc26.3.jar")),
            "issues: {:?}",
            preview.compat_issues
        );
        assert!(
            !preview.compat_issues.iter().any(|i| i.kind == CompatIssueKind::MissingDep),
            "{:?}",
            preview.compat_issues
        );
        assert!(preview.needs_confirmation);
        // The preview is cached for the commit that follows, keyed by the root version.
        assert!(take_cached_install_preview(&e, &install_preview_key("post-upgrade", ADDON, "vADD", &[])).is_some());
    }

    /// The batch fixes only what cannot cost a player a gameplay mod: a disabled dependency is
    /// switched on, a resolvable missing dependency is installed, an incompatible Sodium is
    /// updated, and the server-only mod is disabled. A breaking mod stays enabled and an
    /// unresolvable dependency stays in `remaining_errors`.
    #[tokio::test]
    async fn apply_safe_compat_fixes_resolves_deps_and_skips_unsafe() {
        let sha = crate::download::sha1_hex;
        let sodium_092 = make_fabric_jar(json!({
            "id": "sodium", "name": "Sodium", "version": "0.9.2+mc26.3", "depends": { "minecraft": "26.3.x" }
        }));
        let sodium_093 = make_fabric_jar(json!({
            "id": "sodium", "name": "Sodium", "version": "0.9.3+mc26.3", "depends": { "minecraft": "26.3.x" }
        }));
        let fabric_api = make_fabric_jar(json!({
            "id": "fabric-api", "name": "Fabric API", "version": "0.1.0+26.3", "depends": { "minecraft": "26.3.x" }
        }));
        let (s92_sha, s93_sha, api_sha) = (sha(&sodium_092), sha(&sodium_093), sha(&fabric_api));
        let (s93_len, api_len) = (sodium_093.len(), fabric_api.len());

        let cdn = MockServer::start({
            let (s93, fapi) = (sodium_093.clone(), fabric_api.clone());
            move |req| match req.path.as_str() {
                "/sodium-093.jar" => MockResponse::bytes(s93.clone()),
                "/fabric-api.jar" => MockResponse::bytes(fapi.clone()),
                _ => MockResponse::status(404),
            }
        })
        .await;
        let cdn_url = cdn.url("");
        let api = MockServer::start(move |req| {
            let p = req.path.as_str();
            let (s92_v, s93_v) = sodium_records(&cdn_url, &s92_sha, &s93_sha, s93_len);
            let fapi_v = json!({
                "id": "vFAPI", "project_id": "P7dR8mSH", "version_number": "0.1.0+26.3",
                "version_type": "release", "status": "listed", "date_published": "2026-11-01T00:00:00Z",
                "dependencies": [],
                "files": [{ "primary": true, "filename": "fabric-api-0.1.0+26.3.jar",
                            "url": format!("{cdn_url}/fabric-api.jar"), "size": api_len, "hashes": { "sha1": api_sha } }]
            });
            if p == "/v2/version_files" {
                let mut m = Map::new();
                m.insert(s92_sha.clone(), s92_v);
                return MockResponse::json(&Value::Object(m));
            }
            if p == "/v2/version/vS93" {
                return MockResponse::json(&s93_v);
            }
            if p.starts_with(&format!("/v2/project/{SODIUM_PROJECT_ID}/version")) {
                return MockResponse::json(&json!([s93_v, s92_v]));
            }
            if p.starts_with("/v2/project/P7dR8mSH/version") {
                return MockResponse::json(&json!([fapi_v]));
            }
            MockResponse::status(404)
        })
        .await;

        let (_d, e) = engine_with(&api);
        let mods = write_instance(&e, "safe-fix", "26.3", "fabric");
        std::fs::write(mods.join("sodium-fabric-0.9.2+mc26.3.jar"), &sodium_092).unwrap();
        std::fs::write(
            mods.join("dep-lib-1.0.jar.disabled"),
            make_fabric_jar(json!({ "id": "dep-lib", "name": "Dep Lib", "version": "1.0.0" })),
        )
        .unwrap();
        std::fs::write(
            mods.join("server-tool-1.0.jar"),
            make_fabric_jar(json!({
                "id": "server-tool", "name": "Server Tool", "version": "1.0.0", "environment": "server"
            })),
        )
        .unwrap();
        std::fs::write(
            mods.join("breaker-1.0.jar"),
            make_fabric_jar(json!({
                "id": "breaker", "name": "Breaker", "version": "1.0.0", "breaks": { "user-mod": "*" }
            })),
        )
        .unwrap();
        std::fs::write(
            mods.join("user-mod-1.0.jar"),
            make_fabric_jar(json!({
                "id": "user-mod", "name": "User Mod", "version": "1.0.0",
                "depends": {
                    "minecraft": "26.3.x", "dep-lib": "*", "fabric-api": ">=0.1.0",
                    "sodium": ">=0.9.3", "mystery-lib": "*"
                }
            })),
        )
        .unwrap();

        let res = e.apply_safe_compat_fixes("safe-fix").await.unwrap();
        assert_eq!(res.enabled, vec!["dep-lib-1.0.jar"], "{res:?}");
        assert_eq!(res.installed, vec!["fabric-api-0.1.0+26.3.jar"], "{res:?}");
        assert_eq!(
            res.updated,
            vec![ModRename {
                from: "sodium-fabric-0.9.2+mc26.3.jar".into(),
                to: "sodium-fabric-0.9.3+mc26.3.jar".into(),
            }],
            "{res:?}"
        );
        assert_eq!(res.disabled, vec!["server-tool-1.0.jar"], "{res:?}");
        assert!(!res.loader_refreshed, "{res:?}");
        assert!(mods.join("dep-lib-1.0.jar").exists());
        assert!(mods.join("fabric-api-0.1.0+26.3.jar").exists());
        assert!(mods.join("sodium-fabric-0.9.3+mc26.3.jar").exists());
        assert!(!mods.join("sodium-fabric-0.9.2+mc26.3.jar").exists());
        assert!(mods.join("server-tool-1.0.jar.disabled").exists());
        assert!(mods.join("breaker-1.0.jar").exists(), "a BreaksMod is never auto-disabled");

        let after = e.check_mods_compat("safe-fix").await.unwrap();
        assert_eq!(res.remaining_errors, after.error_count, "{:?}", after.issues);
        assert!(res.remaining_errors >= 2, "{res:?}");
        assert!(after.issues.iter().any(|i| i.kind == CompatIssueKind::BreaksMod), "{:?}", after.issues);
        assert!(
            after.issues.iter().any(|i| i.kind == CompatIssueKind::MissingDep && i.target_id == "mystery-lib"),
            "{:?}",
            after.issues
        );
        assert!(!after.issues.iter().any(|i| {
            matches!(
                i.kind,
                CompatIssueKind::IncompatibleDep | CompatIssueKind::DisabledDep | CompatIssueKind::ServerOnly
            )
        }));
    }
}

#[cfg(test)]
mod search_v2_tests {
    use super::*;
    use crate::test_support::{temp_engine, MockResponse, MockServer};

    fn engine_with(server: &MockServer) -> (tempfile::TempDir, Engine) {
        let (d, e) = temp_engine();
        let api = server.url("/v2");
        e.update_content_settings(|s| {
            s.modrinth_api = api;
            s.modrinth_retry_backoff = std::time::Duration::from_millis(1);
            s.background_on_create = false;
        });
        (d, e)
    }

    /// Decoded `facets` parameter of search request `i`.
    fn facets_at(server: &MockServer, i: usize) -> Value {
        let search_reqs: Vec<String> =
            server.requests().into_iter().filter(|r| r.path.starts_with("/v2/search")).map(|r| r.path).collect();
        let path = search_reqs[i].clone();
        let pairs: Vec<(String, String)> =
            url::form_urlencoded::parse(path.split_once('?').unwrap().1.as_bytes()).into_owned().collect();
        let raw = pairs.iter().find(|(k, _)| k == "facets").unwrap().1.clone();
        serde_json::from_str::<Value>(&raw).unwrap()
    }

    #[tokio::test]
    async fn search_modrinth_facets_for_resourcepack_shader_modpack_and_categories() {
        let server = MockServer::start(|_| MockResponse::json(&json!({ "hits": [], "total_hits": 0 }))).await;
        let (_d, e) = engine_with(&server);

        // Mods: loader facet, server-only filter, version, and the category group (sorted, de-duplicated).
        let mods = ModrinthSearchQuery {
            loader: Some("fabric".into()),
            version: Some("1.21.1".into()),
            categories: vec!["utility".into(), "optimization".into(), "utility".into()],
            ..Default::default()
        };
        e.search_modrinth(mods).await.unwrap();
        assert_eq!(
            facets_at(&server, 0),
            json!([
                ["project_type:mod"],
                ["categories:fabric"],
                ["client_side!=unsupported"],
                ["versions:1.21.1"],
                ["categories:optimization", "categories:utility"]
            ])
        );

        // Resource packs: no loader facet, even when the instance has one.
        let packs = ModrinthSearchQuery {
            project_type: Some("resourcepack".into()),
            loader: Some("fabric".into()),
            version: Some("1.21.1".into()),
            categories: vec!["16x".into()],
            ..Default::default()
        };
        e.search_modrinth(packs).await.unwrap();
        assert_eq!(
            facets_at(&server, 1),
            json!([["project_type:resourcepack"], ["versions:1.21.1"], ["categories:16x"]])
        );

        // Shaders on an Iris loader narrow to Iris packs; any_version drops the version facet.
        let shaders = ModrinthSearchQuery {
            project_type: Some("shader".into()),
            loader: Some("fabric".into()),
            version: Some("1.21.1".into()),
            any_version: true,
            ..Default::default()
        };
        e.search_modrinth(shaders).await.unwrap();
        assert_eq!(facets_at(&server, 2), json!([["project_type:shader"], ["categories:iris"]]));

        // Vanilla has no Iris: no loader facet, but the version facet stays.
        let vanilla_shaders = ModrinthSearchQuery {
            project_type: Some("shader".into()),
            loader: Some("vanilla".into()),
            version: Some("1.21.1".into()),
            ..Default::default()
        };
        e.search_modrinth(vanilla_shaders).await.unwrap();
        assert_eq!(facets_at(&server, 3), json!([["project_type:shader"], ["versions:1.21.1"]]));

        // Modpacks: loader facet and version; the server-only filter is mod-only.
        let modpacks = ModrinthSearchQuery {
            project_type: Some("modpack".into()),
            loader: Some("forge".into()),
            version: Some("1.21.1".into()),
            ..Default::default()
        };
        e.search_modrinth(modpacks).await.unwrap();
        assert_eq!(facets_at(&server, 4), json!([["project_type:modpack"], ["categories:forge"], ["versions:1.21.1"]]));

        // include_server_only drops the client_side facet from mod searches.
        let all_sides =
            ModrinthSearchQuery { loader: Some("fabric".into()), include_server_only: true, ..Default::default() };
        e.search_modrinth(all_sides).await.unwrap();
        assert_eq!(facets_at(&server, 5), json!([["project_type:mod"], ["categories:fabric"]]));

        let before_unknown = server.hits();
        let unknown = ModrinthSearchQuery { project_type: Some("datapack".into()), ..Default::default() };
        let err = e.search_modrinth(unknown).await.unwrap_err();
        assert_eq!((err.status(), err.raw_code()), (400, Some("invalid_project_type")));
        assert_eq!(server.hits(), before_unknown, "rejected types never reach Modrinth");
    }

    #[tokio::test]
    async fn search_results_are_cached_for_a_minute() {
        let server = MockServer::start(|_| MockResponse::json(&json!({ "hits": [], "total_hits": 0 }))).await;
        let (_d, e) = engine_with(&server);
        e.search_modrinth(ModrinthSearchQuery { q: "sodium".into(), ..Default::default() }).await.unwrap();
        e.search_modrinth(ModrinthSearchQuery { q: "sodium".into(), ..Default::default() }).await.unwrap();
        assert_eq!(server.hits(), 1, "an identical search within 60 s is served from the cache");
    }

    #[tokio::test]
    async fn modrinth_categories_filter_by_type_cache_and_fall_back_offline() {
        let server = MockServer::start(|req| match req.path.as_str() {
            "/v2/tag/category" => MockResponse::json(&json!([
                { "icon": "<svg/>", "name": "optimization", "project_type": "mod", "header": "categories" },
                { "icon": "", "name": "16x", "project_type": "resourcepack", "header": "resolutions" },
                { "icon": "", "name": "orphan", "header": "categories" }
            ])),
            _ => MockResponse::status(404),
        })
        .await;
        let (_d, e) = engine_with(&server);
        let mods = e.modrinth_categories("mod").await.unwrap();
        assert_eq!(
            mods,
            vec![ModrinthCategory {
                name: "optimization".into(),
                icon_svg: Some("<svg/>".into()),
                header: "categories".into(),
            }]
        );
        let packs = e.modrinth_categories("resourcepack").await.unwrap();
        assert_eq!(packs.iter().map(|c| c.name.as_str()).collect::<Vec<_>>(), vec!["16x"]);
        assert_eq!(server.hits(), 1, "one tag fetch serves every project type for 24 h");
        assert!(e.modrinth_categories("datapack").await.is_err());

        let (_d2, offline) = temp_engine();
        offline.update_content_settings(|s| {
            s.modrinth_api = "http://127.0.0.1:9/v2".into();
            s.modrinth_retry_backoff = std::time::Duration::from_millis(1);
        });
        let fallback = offline.modrinth_categories("mod").await.unwrap();
        assert!(fallback.iter().any(|c| c.name == "optimization" && c.header == "categories"));
        assert!(!fallback.iter().any(|c| c.name == "16x"), "only mod tags for a mod search");
    }

    #[test]
    fn modrinth_url_parser_extracts_type_and_slug() {
        let found = |t: &str, s: &str| Some((t.to_string(), s.to_string()));
        assert_eq!(parse_modrinth_url("https://modrinth.com/mod/sodium"), found("mod", "sodium"));
        assert_eq!(
            parse_modrinth_url("  https://www.modrinth.com/resourcepack/fresh-animations/versions?g=1#x  "),
            found("resourcepack", "fresh-animations")
        );
        assert_eq!(
            parse_modrinth_url("https://modrinth.com/shader/complementary-reimagined/"),
            found("shader", "complementary-reimagined")
        );
        assert_eq!(
            parse_modrinth_url("http://modrinth.com/modpack/all-the_mods.9"),
            found("modpack", "all-the_mods.9")
        );
        assert_eq!(parse_modrinth_url("https://modrinth.com/datapack/x"), found("datapack", "x"));
        assert_eq!(parse_modrinth_url("https://modrinth.com/plugin/y"), found("plugin", "y"));
        for bad in [
            "sodium",
            "ftp://modrinth.com/mod/sodium",
            "https://evil.example/mod/sodium",
            "https://modrinth.com.evil.test/mod/x",
            "https://modrinth.com/user/someone",
            "https://modrinth.com/mod/",
            "https://modrinth.com/mod/bad%2Fslug",
            "https://modrinth.com/mod/a b",
        ] {
            assert_eq!(parse_modrinth_url(bad), None, "{bad}");
        }
    }

    #[tokio::test]
    async fn install_modrinth_modpack_downloads_and_creates_instance() {
        use std::io::Write;
        let index = json!({
            "formatVersion": 1, "game": "minecraft", "versionId": "1.0.0", "name": "Test Pack", "files": [],
            "dependencies": { "minecraft": "1.21.1", "fabric-loader": "0.16.5" }
        });
        let pack_bytes = {
            let mut zw = zip::ZipWriter::new(std::io::Cursor::new(Vec::new()));
            zw.start_file("modrinth.index.json", zip::write::SimpleFileOptions::default()).unwrap();
            zw.write_all(index.to_string().as_bytes()).unwrap();
            zw.finish().unwrap().into_inner()
        };
        let sha = crate::download::sha1_hex(&pack_bytes);
        let size = pack_bytes.len();
        let cdn = MockServer::start({
            let bytes = pack_bytes.clone();
            move |req| match req.path.as_str() {
                "/test-pack.mrpack" => MockResponse::bytes(bytes.clone()),
                _ => MockResponse::status(404),
            }
        })
        .await;
        let pack_url = cdn.url("/test-pack.mrpack");
        let api = MockServer::start({
            let sha = sha.clone();
            move |req| {
                let version = json!({
                    "id": "vPACK", "project_id": "PACK01", "version_number": "1.0.0", "version_type": "release",
                    "status": "listed", "date_published": "2026-11-20T00:00:00Z", "dependencies": [],
                    "files": [{ "primary": true, "filename": "test-pack-1.0.0.mrpack", "url": pack_url,
                                "size": size, "hashes": { "sha1": sha } }]
                });
                match req.path.as_str() {
                    p if p.starts_with("/v2/project/PACK01/version") => MockResponse::json(&json!([version])),
                    "/v2/version/vPACK" => MockResponse::json(&version),
                    _ => MockResponse::status(404),
                }
            }
        })
        .await;
        let (_d, e) = engine_with(&api);
        e.update_content_settings(|s| {
            s.pack_file_hosts = vec![cdn.host()];
            s.pack_file_allow_http = true;
        });
        // The importer resolves the Minecraft version from the local manifest cache (no network).
        let versions = e.paths().versions_dir();
        std::fs::create_dir_all(&versions).unwrap();
        let version_json = json!({ "id": "1.21.1", "javaVersion": { "majorVersion": 21 } });
        std::fs::write(versions.join("1.21.1.json"), version_json.to_string()).unwrap();
        let manifest = json!({
            "fetched_at": crate::platform::now_ms(), "latest_release": "1.21.1", "latest_snapshot": "1.21.1",
            "versions": [{ "id": "1.21.1", "type": "release", "release_time": "2026-01-01T00:00:00+00:00",
                           "url": "http://127.0.0.1:9/1.21.1.json" }]
        });
        std::fs::write(e.paths().version_manifest_cache(), manifest.to_string()).unwrap();
        e.game_resolve_state().clear_manifest_memo();

        let mismatch = e.install_modrinth_modpack("OTHER", Some("vPACK"), None).await.unwrap_err();
        assert_eq!(mismatch.raw_code(), Some("modpack_version_mismatch"));

        let reply = e.install_modrinth_modpack("PACK01", None, None).await.unwrap();
        assert_eq!(reply.summary.loader, Loader::Fabric);
        assert_eq!(reply.already_exists, None);
        assert!(e.paths().instance_json(&reply.summary.name).is_file());
        let cached = e.paths().data_dir().join("cache").join("mrpacks").join(format!("{sha}.mrpack"));
        assert_eq!(std::fs::read(&cached).unwrap(), pack_bytes, "downloaded verbatim under its SHA-1");
    }

    #[tokio::test]
    async fn search_modrinth_pins_espectral_overlays_cleanly() {
        let api = MockServer::start(|req| {
            if req.path == "/v2/project/espectral-overlays" {
                return MockResponse::json(&json!({
                    "id": "EOV12345",
                    "slug": "espectral-overlays",
                    "project_type": "mod",
                    "title": "Espectral Overlays",
                    "description": "Animated HUD ribbons & death cards.",
                    "icon_url": "https://cdn.modrinth.com/icon.png",
                    "downloads": 42,
                    "followers": 9,
                    "updated": "2026-11-28T20:00:00Z",
                    "client_side": "required",
                    "server_side": "unsupported",
                    "categories": ["utility", "decoration"],
                    "loaders": ["fabric"],
                    "game_versions": ["1.21.1", "1.21.11", "26.3"]
                }));
            }
            if req.path.starts_with("/v2/search") {
                return MockResponse::json(&json!({
                    "total_hits": 25,
                    "hits": [
                        {
                            "project_id": "AANobbMI",
                            "slug": "sodium",
                            "project_type": "mod",
                            "title": "Sodium",
                            "description": "Fast renderer",
                            "downloads": 999999,
                            "versions": ["26.3"],
                            "latest_version": "0.9.2"
                        },
                        {
                            "project_id": "EOV12345",
                            "slug": "espectral-overlays",
                            "project_type": "mod",
                            "title": "Espectral Overlays",
                            "description": "Duplicate hit from search",
                            "downloads": 42,
                            "versions": ["26.3"],
                            "latest_version": "1.0.0"
                        }
                    ]
                }));
            }
            MockResponse::status(404)
        })
        .await;

        let (_d, e) = engine_with(&api);
        let inst_dir = e.paths().instance_dir("play");
        let mods = inst_dir.join("mods");
        std::fs::create_dir_all(&mods).unwrap();
        std::fs::write(
            inst_dir.join("instance.json"),
            json!({ "name": "play", "version": "26.3", "loader": "fabric" }).to_string(),
        )
        .unwrap();
        std::fs::write(mods.join("espectral-overlays-1.0.0+mc26.3.jar"), b"jar").unwrap();

        let mk_query =
            |q: &str, project_type: Option<&str>, loader: Option<&str>, version: Option<&str>, offset: u64| {
                ModrinthSearchQuery {
                    q: q.to_string(),
                    version: version.map(str::to_string),
                    loader: loader.map(str::to_string),
                    instance: Some("play".to_string()),
                    offset,
                    project_type: project_type.map(str::to_string),
                    categories: vec![],
                    sort: None,
                    any_version: false,
                    include_server_only: false,
                }
            };

        // 1. Explore mods (offset 0): pinned first, deduplicated, marked installed.
        let explore = search_modrinth(&e, &mk_query("", Some("mod"), Some("fabric"), Some("26.3"), 0)).await.unwrap();
        assert_eq!(explore.results.len(), 2);
        assert_eq!(explore.results[0].slug, "espectral-overlays");
        assert!(explore.results[0].pinned);
        assert_eq!(explore.results[0].installed, Some(true));
        assert_eq!(explore.results[0].author, "Espectral");
        assert_eq!(explore.results[1].slug, "sodium");
        assert!(!explore.results[1].pinned);

        // 2. Page 2 (offset > 0): deduplicates espectral-overlays.
        let page2 = search_modrinth(&e, &mk_query("", Some("mod"), Some("fabric"), Some("26.3"), 12)).await.unwrap();
        assert_eq!(page2.results.len(), 1);
        assert_eq!(page2.results[0].slug, "sodium");

        // 3. Non-mod tab (resourcepack) or incompatible loader/version: does not pin.
        let rps =
            search_modrinth(&e, &mk_query("", Some("resourcepack"), Some("fabric"), Some("26.3"), 0)).await.unwrap();
        assert!(rps.results.iter().all(|p| !p.pinned));
        let forge = search_modrinth(&e, &mk_query("", Some("mod"), Some("forge"), Some("1.8.9"), 0)).await.unwrap();
        assert!(forge.results.iter().all(|p| !p.pinned));

        // 4. Unrelated query ("sodium"): does not pin on top.
        let unrelated =
            search_modrinth(&e, &mk_query("sodium", Some("mod"), Some("fabric"), Some("26.3"), 0)).await.unwrap();
        assert_eq!(unrelated.results[0].slug, "sodium");
        assert!(!unrelated.results[0].pinned);

        // 5. Missing project (404 before Modrinth approval): degrades gracefully.
        let api_404 = MockServer::start(|req| {
            if req.path.starts_with("/v2/search") {
                return MockResponse::json(&json!({
                    "total_hits": 1,
                    "hits": [{
                        "project_id": "AANobbMI",
                        "slug": "sodium",
                        "project_type": "mod",
                        "title": "Sodium",
                        "description": "Fast renderer",
                        "downloads": 999999,
                        "versions": ["26.3"],
                        "latest_version": "0.9.2"
                    }]
                }));
            }
            MockResponse::status(404)
        })
        .await;
        let (_d2, e2) = engine_with(&api_404);
        let fallback = search_modrinth(&e2, &mk_query("", Some("mod"), Some("fabric"), Some("26.3"), 0)).await.unwrap();
        assert_eq!(fallback.results.len(), 1);
        assert_eq!(fallback.results[0].slug, "sodium");
    }

    #[test]
    fn branding_entries_support_ranges_and_multi_loader() {
        let (d, e) = temp_engine();
        let bdir = d.path().join("branding_test");
        std::fs::create_dir_all(&bdir).unwrap();
        std::fs::write(
            bdir.join("branding.json"),
            json!({
                "mod_id": "espectral-menu",
                "mod_name": "Espectral Menu",
                "mod_version": "1.9.9",
                "entries": [
                    {
                        "filename": "espectral-menu-1.21.1-1.9.9.jar",
                        "sha1": "aaa",
                        "size": 100,
                        "loaders": ["fabric"],
                        "game_versions": ["1.21", "1.21.1"],
                        "mod_id": "espectral-menu",
                        "mod_name": "Espectral Menu"
                    },
                    {
                        "filename": "espectral-brand-1.21.1-1.9.9.jar",
                        "sha1": "bbb",
                        "size": 50,
                        "loaders": ["neoforge"],
                        "game_versions": ["1.21.1"],
                        "mod_id": "espectral-brand",
                        "mod_name": "Espectral Brand"
                    },
                    {
                        "filename": "espectral-menu-26.1-1.9.9.jar",
                        "sha1": "ccc",
                        "size": 120,
                        "loaders": ["fabric"],
                        "game_versions": ["26.1", "26.1.1", "26.1.2"],
                        "mod_id": "espectral-menu",
                        "mod_name": "Espectral Menu"
                    }
                ]
            })
            .to_string(),
        )
        .unwrap();
        e.update_content_settings(|s| s.branding_dir = Some(bdir));

        let fab_1211 = branding_pin_for_version(&e, "1.21.1", Loader::Fabric).unwrap();
        assert_eq!(fab_1211.filename, "espectral-menu-1.21.1-1.9.9.jar");
        assert!(supports_suite(&e, "1.21.1", Loader::Fabric));
        assert!(supports_suite(&e, "1.21", Loader::Fabric));

        let nf_1211 = branding_pin_for_version(&e, "1.21.1", Loader::Neoforge).unwrap();
        assert_eq!(nf_1211.filename, "espectral-brand-1.21.1-1.9.9.jar");
        assert!(supports_branding(&e, "1.21.1", Loader::Neoforge));
        assert!(!supports_suite(&e, "1.21.1", Loader::Neoforge));

        let fab_2612 = branding_pin_for_version(&e, "26.1.2", Loader::Fabric).unwrap();
        assert_eq!(fab_2612.filename, "espectral-menu-26.1-1.9.9.jar");
        assert!(supports_suite(&e, "26.1.2", Loader::Fabric));
    }

    #[tokio::test]
    async fn copy_mods_same_version_and_cross_version_migrate() {
        let jar_263 = b"fake-zoom-26.3".to_vec();
        let jar_2612 = b"fake-zoom-26.1.2".to_vec();
        let sha_263 = crate::download::sha1_hex(&jar_263);
        let sha_2612 = crate::download::sha1_hex(&jar_2612);
        let cdn = MockServer::start({
            let bytes = jar_2612.clone();
            move |req| match req.path.as_str() {
                "/zoom-26.1.2.jar" => MockResponse::bytes(bytes.clone()),
                _ => MockResponse::status(404),
            }
        })
        .await;
        let dl_url = cdn.url("/zoom-26.1.2.jar");
        let api = MockServer::start({
            let sha_263 = sha_263.clone();
            let sha_2612 = sha_2612.clone();
            let dl_url = dl_url.clone();
            move |req| {
                if req.path == "/v2/version_files" {
                    return MockResponse::json(&json!({
                        sha_263.clone(): { "project_id": "PZOOM", "id": "v263" }
                    }));
                }
                if req.path.starts_with("/v2/project/PZOOM/version") {
                    return MockResponse::json(&json!([{
                        "id": "v2612",
                        "project_id": "PZOOM",
                        "version_number": "1.0.0+26.1.2",
                        "version_type": "release",
                        "status": "listed",
                        "date_published": "2026-11-01T00:00:00Z",
                        "loaders": ["fabric"],
                        "game_versions": ["26.1.2"],
                        "dependencies": [],
                        "files": [{
                            "primary": true,
                            "filename": "zoom-1.0.0+26.1.2.jar",
                            "url": dl_url,
                            "size": 16,
                            "hashes": { "sha1": sha_2612 }
                        }]
                    }]));
                }
                if req.path == "/v2/project/PZOOM" {
                    return MockResponse::json(&json!({ "id": "PZOOM", "title": "Zoom" }));
                }
                if req.path.starts_with("/v2/projects") {
                    return MockResponse::json(&json!([{ "id": "PZOOM", "title": "Zoom" }]));
                }
                MockResponse::status(404)
            }
        })
        .await;

        let (_d, e) = engine_with(&api);
        let mk = |name: &str, ver: &str| {
            let dir = e.paths().instance_dir(name);
            let mods = dir.join("mods");
            std::fs::create_dir_all(&mods).unwrap();
            std::fs::write(
                dir.join("instance.json"),
                json!({ "name": name, "version": ver, "loader": "fabric" }).to_string(),
            )
            .unwrap();
            mods
        };
        let src_mods = mk("src263", "26.3");
        let dst_same = mk("dst263", "26.3");
        let dst_old = mk("dst2612", "26.1.2");
        std::fs::write(src_mods.join("zoom-26.3.jar"), &jar_263).unwrap();
        std::fs::write(src_mods.join("local-custom.jar"), b"local").unwrap();

        // 1. Same version -> direct copy of both Modrinth & local jars.
        let p1 = plan_copy_mods(&e, "src263", "dst263").await.unwrap();
        assert!(p1.same_target);
        assert_eq!(p1.items.len(), 2);
        assert!(p1.items.iter().all(|i| i.action == "copy"));
        let r1 = apply_copy_mods(&e, "src263", "dst263", &[]).await.unwrap();
        assert_eq!(r1.copied.len(), 2);
        assert!(dst_same.join("zoom-26.3.jar").is_file());
        assert!(dst_same.join("local-custom.jar").is_file());

        // 2. Cross-version (26.3 -> 26.1.2) -> migrates Modrinth mod, skips local jar.
        let p2 = plan_copy_mods(&e, "src263", "dst2612").await.unwrap();
        assert!(!p2.same_target);
        let zoom_item = p2.items.iter().find(|i| i.filename == "zoom-26.3.jar").unwrap();
        assert_eq!(zoom_item.action, "migrate");
        assert_eq!(zoom_item.target_version_number.as_deref(), Some("1.0.0+26.1.2"));
        let local_item = p2.items.iter().find(|i| i.filename == "local-custom.jar").unwrap();
        assert_eq!(local_item.action, "local");

        let r2 = apply_copy_mods(&e, "src263", "dst2612", &["zoom-26.3.jar".into()]).await.unwrap();
        assert_eq!(r2.migrated.len(), 1);
        assert!(dst_old.join("zoom-1.0.0+26.1.2.jar").is_file());
    }
}
