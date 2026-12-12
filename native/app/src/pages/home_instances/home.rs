//! Home (rail selection, server strip, MOTD), the telemetry capsule (launch /
//! stop / account / AOT chip), the dry-run inspector, the instance wizard and
//! the .mrpack import modal (now the shared library-mods MrpackModal).

use std::cell::RefCell;
use std::collections::HashSet;

use espectral_engine::api::game_launch::{LaunchOutcome, LaunchRequest};
use espectral_engine::events::EngineEvent;
use espectral_engine::fabric_compat::{CompatFix, CompatIssueKind, CompatSeverity, ModCompatIssue, ModCompatReport};
use espectral_engine::types::{AotStatus, CreateInstanceRequest, Loader, VersionManifest};
use slint::{ComponentHandle, Model, ModelRc, SharedString, VecModel};

use super::launchlog;
use crate::bridge::Ctx;
use crate::pages::library_mods::fix_summary;
use crate::router::{self, Route};
use crate::{dialogs, i18n, store, toast, util};
use crate::{AppState, AppWindow, HiVersion, HomeBridge, Page, SelectOption, ServerRow, Shell};

/// Free space on the data volume below which Play warns first.
const LOW_DISK_BYTES: u64 = 2 * 1024 * 1024 * 1024;

thread_local! {
    static MANIFEST: RefCell<Option<VersionManifest>> = const { RefCell::new(None) };
    /// Instances with an AOT train in flight (train-progress seen, no train-done yet).
    static TRAINING: RefCell<HashSet<String>> = RefCell::new(HashSet::new());
    static AOT: RefCell<Option<(String, Option<AotStatus>)>> = const { RefCell::new(None) };
    static CTX: RefCell<Option<Ctx>> = const { RefCell::new(None) };
}

fn cx() -> Option<Ctx> {
    CTX.with(|c| c.borrow().clone())
}

pub fn loader_str(l: Loader) -> &'static str {
    l.as_str()
}

pub fn parse_loader(s: &str) -> Loader {
    Loader::parse(s).unwrap_or(Loader::Vanilla)
}

pub fn active_username(ui: &AppWindow) -> String {
    let s = ui.global::<AppState>();
    if s.get_has_active_account() {
        s.get_active_account().username.to_string()
    } else {
        String::new()
    }
}

pub fn init(ctx: &Ctx, ui: &AppWindow) {
    CTX.with(|c| *c.borrow_mut() = Some(ctx.clone()));
    let hb = ui.global::<HomeBridge>();

    // ---- picker / rail selection ----
    let w = ui.as_weak();
    hb.on_select_instance(move |name| {
        if let Some(ui) = w.upgrade() {
            ui.global::<HomeBridge>().set_selected_instance(name);
        }
    });
    let w = ui.as_weak();
    hb.on_open_instance(move |name| {
        if let Some(ui) = w.upgrade() {
            router::navigate(&ui, &router::instance_route(&name));
        }
    });

    // ---- capsule ----
    let w = ui.as_weak();
    hb.on_capsule_target(move |name| {
        let Some(ui) = w.upgrade() else { return };
        let hb = ui.global::<HomeBridge>();
        if hb.get_capsule_instance() != name {
            hb.set_capsule_instance(name.clone());
            hb.set_aot_chip_kind("".into());
            hb.set_compat_error_count(0);
            hb.set_compat_summary("".into());
        }
        launchlog::set_capsule_instance(&ui, &name);
        update_capsule_running(&ui);
        refresh_aot(name.as_str());
        refresh_compat(name.as_str());
    });
    let c = ctx.clone();
    hb.on_launch(move |name| launch(&c, name.to_string(), false));
    let c = ctx.clone();
    hb.on_compat_launch_anyway(move |name| launch(&c, name.to_string(), true));
    let c = ctx.clone();
    hb.on_compat_auto_fix_launch(move |name| auto_fix_and_launch(&c, name.to_string()));
    let w = ui.as_weak();
    hb.on_compat_open_mods(move |name| {
        if let Some(ui) = w.upgrade() {
            let route = if name.is_empty() {
                "#/mods".to_string()
            } else {
                format!("#/mods?instance={}", router::encode_component(&name))
            };
            router::navigate(&ui, &route);
        }
    });
    let c = ctx.clone();
    hb.on_stop(move |name| {
        let name = name.to_string();
        let Some(ui) = c.ui() else { return };
        let hb = ui.global::<HomeBridge>();
        if !hb.get_stopping().is_empty() {
            return;
        }
        hb.set_stopping(name.as_str().into());
        let n2 = name.clone();
        c.call_with(
            move |e| async move { e.stop_instance(&n2).await },
            move |ui, _| {
                ui.global::<HomeBridge>().set_stopping("".into());
                store::refresh_launches();
                store::refresh_instances();
                toast::info(format!("Instancia {name} detenida."));
            },
            |ui, e| {
                ui.global::<HomeBridge>().set_stopping("".into());
                toast::engine_error(&e);
            },
        );
    });
    let c = ctx.clone();
    hb.on_select_account(move |username| {
        let u = username.to_string();
        c.call(move |e| async move { e.set_active_account(&u).await }, |_ui, _| store::refresh_accounts());
    });

    // ---- dry run ----
    let c = ctx.clone();
    hb.on_dryrun(move |name| dryrun(&c, name.to_string()));

    // ---- wizard ----
    let c = ctx.clone();
    hb.on_wiz_opened(move || wizard_opened(&c));
    let w = ui.as_weak();
    hb.on_wiz_filter(move |q, f| {
        if let Some(ui) = w.upgrade() {
            apply_version_filter(&ui, &q, &f);
        }
    });
    hb.on_wiz_loader_offered(|version, loader| {
        espectral_engine::instances::loader_offered(parse_loader(&loader), &version)
    });
    let c = ctx.clone();
    hb.on_wiz_suite_supported(move |version, loader| {
        espectral_engine::mods::supports_suite(c.engine(), &version, parse_loader(&loader))
    });
    let c = ctx.clone();
    hb.on_wiz_load_sources(move || {
        let Some(ui) = c.ui() else { return };
        if ui.global::<HomeBridge>().get_wiz_sources_loaded() {
            return;
        }
        c.call_with(
            |e| async move { e.import_sources().await },
            |ui, list| {
                let rows: Vec<SelectOption> = list
                    .iter()
                    .map(|s| {
                        let kind = serde_json::to_value(s.kind)
                            .ok()
                            .and_then(|v| v.as_str().map(str::to_string))
                            .unwrap_or_default();
                        SelectOption { value: s.id.as_str().into(), label: format!("{} ({kind})", s.label).into() }
                    })
                    .collect();
                let hb = ui.global::<HomeBridge>();
                hb.set_wiz_sources(ModelRc::new(VecModel::from(rows)));
                hb.set_wiz_sources_loaded(true);
            },
            |_ui, e| tracing::warn!(error = %e, "import sources failed"),
        );
    });
    let c = ctx.clone();
    hb.on_wiz_pick_dir(move || {
        let Some(ui) = c.ui() else { return };
        let hb = ui.global::<HomeBridge>();
        if hb.get_wiz_picking() {
            return;
        }
        hb.set_wiz_picking(true);
        let title = i18n::t("home.wizardGameDirTitle");
        c.call(
            move |_e| async move { Ok(dialogs::pick_folder(&title).await) },
            |ui, picked| {
                let hb = ui.global::<HomeBridge>();
                hb.set_wiz_picking(false);
                if let Some(p) = picked {
                    hb.set_wiz_game_dir(p.to_string_lossy().as_ref().into());
                }
            },
        );
    });
    let c = ctx.clone();
    hb.on_wiz_create(move |name, version, loader, memory, game_dir, hue, source| {
        let Some(ui) = c.ui() else { return };
        let hb = ui.global::<HomeBridge>();
        let name = name.trim().to_string();
        if name.is_empty() {
            hb.set_wiz_error(i18n::t("home.wizardErrorName").into());
            return;
        }
        if version.is_empty() {
            hb.set_wiz_error(i18n::t("home.wizardErrorVersion").into());
            return;
        }
        hb.set_wiz_creating(true);
        hb.set_wiz_error("".into());
        let src = source.to_string();
        let gd = game_dir.trim().to_string();
        let req = CreateInstanceRequest {
            name,
            version: version.to_string(),
            loader: Some(parse_loader(&loader)),
            memory_mb: (memory > 0).then_some(memory as u32),
            import_from: (!src.is_empty()).then(|| src.clone()),
            merge_optionslc: !src.is_empty(),
            hue: Some(hue as i64),
            game_dir: (!gd.is_empty()).then_some(gd),
            ..Default::default()
        };
        c.call_with(
            move |e| async move { e.create_instance(req).await },
            |ui, summary| {
                let hb = ui.global::<HomeBridge>();
                hb.set_wiz_creating(false);
                store::refresh_instances();
                toast::ok(i18n::tf("home.wizardSuccess", &[("name", &summary.name)]));
                ui.global::<Shell>().set_wizard_open(false);
                hb.set_selected_instance(summary.name.as_str().into());
                router::navigate(ui, &router::instance_route(&summary.name));
            },
            |ui, e| {
                let hb = ui.global::<HomeBridge>();
                hb.set_wiz_creating(false);
                hb.set_wiz_error(e.envelope().message.into());
            },
        );
    });

    // ---- route enter ----
    router::on_route(|ui, route: &Route| {
        match route.page {
            Page::Home => {
                let hb = ui.global::<HomeBridge>();
                hb.set_greeting(greeting_bucket());
                ensure_selection(ui);
                update_servers(ui);
                let sel = hb.get_selected_instance().to_string();
                if !sel.is_empty() {
                    refresh_compat(&sel);
                }
            }
            // the instances grid picks its tile through the same selection
            Page::Instances | Page::Instance => {
                ensure_selection(ui);
                if route.page == Page::Instance && !route.instance.is_empty() {
                    refresh_compat(&route.instance);
                }
            }
            _ => {}
        }
    });
}

/// Called by HomeBridge.shared-changed (instances / launches / servers / accounts changed).
pub fn shared_changed(ui: &AppWindow) {
    ensure_selection(ui);
    if ui.global::<crate::Router>().get_page() == Page::Home {
        update_servers(ui);
    }
    update_capsule_running(ui);
}

pub fn on_event(ui: &AppWindow, ev: &EngineEvent) {
    let hb = ui.global::<HomeBridge>();
    let cap = hb.get_capsule_instance().to_string();
    match ev {
        EngineEvent::TrainProgress(p) => {
            TRAINING.with(|t| t.borrow_mut().insert(p.instance.clone()));
            if p.instance == cap {
                update_aot_chip(ui);
            }
        }
        EngineEvent::TrainDone(d) => {
            TRAINING.with(|t| t.borrow_mut().remove(&d.instance));
            if d.instance == cap {
                refresh_aot(&cap);
            }
        }
        EngineEvent::LaunchExit(x) if x.instance == cap => refresh_aot(&cap),
        _ => {}
    }
}

fn greeting_bucket() -> i32 {
    use chrono::Timelike;
    let h = chrono::Local::now().hour();
    if (6..13).contains(&h) {
        0
    } else if (13..21).contains(&h) {
        1
    } else {
        2
    }
}

/// HorizonRail: select the first instance when nothing (valid) is selected.
fn ensure_selection(ui: &AppWindow) {
    let hb = ui.global::<HomeBridge>();
    let sel = hb.get_selected_instance();
    let list = ui.global::<AppState>().get_instances();
    if list.row_count() == 0 {
        return;
    }
    if sel.is_empty() || !list.iter().any(|r| r.name == sel) {
        if let Some(first) = list.row_data(0) {
            hb.set_selected_instance(first.name);
        }
    }
}

fn update_servers(ui: &AppWindow) {
    let s = ui.global::<AppState>();
    let mut list: Vec<ServerRow> = s.get_servers().iter().collect();
    list.sort_by(|a, b| b.online.cmp(&a.online).then(b.players_online.cmp(&a.players_online)));
    let motd = list.iter().find(|s| s.online && (s.motd_raw.row_count() > 0 || s.motd_clean.row_count() > 0));
    let hb = ui.global::<HomeBridge>();
    match motd {
        Some(m) => {
            let line = m.motd_clean.row_data(0).or_else(|| m.motd_raw.row_data(0)).unwrap_or_default();
            hb.set_motd_text(strip_section(&line).into());
            hb.set_motd_server(if m.hostname.is_empty() { m.host.clone() } else { m.hostname.clone() });
        }
        None => {
            hb.set_motd_text("".into());
            hb.set_motd_server("Espectral Network".into());
        }
    }
    list.truncate(4);
    hb.set_top_servers(ModelRc::new(VecModel::from(list)));
}

/// Drop `§x` formatting codes (lib/motd.ts renders them as colors).
fn strip_section(s: &str) -> String {
    let mut out = String::new();
    let mut it = s.chars();
    while let Some(c) = it.next() {
        if c == '§' {
            it.next();
        } else {
            out.push(c);
        }
    }
    out
}

fn update_capsule_running(ui: &AppWindow) {
    let hb = ui.global::<HomeBridge>();
    let name = hb.get_capsule_instance();
    let running = !name.is_empty()
        && (ui.global::<AppState>().get_instances().iter().any(|r| r.name == name && r.running)
            || store::launches().iter().any(|l| l.instance == name.as_str() && l.running));
    hb.set_capsule_running(running);
}

/// (Re)load the AOT status of the capsule instance.
pub fn refresh_aot(name: &str) {
    let Some(c) = cx() else { return };
    if name.is_empty() {
        AOT.with(|a| *a.borrow_mut() = None);
        if let Some(ui) = c.ui() {
            update_aot_chip(&ui);
        }
        return;
    }
    let n = name.to_string();
    c.call_with(
        move |e| async move { Ok((n.clone(), e.instance_aot_status(&n).await.ok())) },
        |ui, (n, st)| {
            if ui.global::<HomeBridge>().get_capsule_instance() != n.as_str() {
                return;
            }
            AOT.with(|a| *a.borrow_mut() = Some((n, st)));
            update_aot_chip(ui);
        },
        |_ui, _e| {},
    );
}

fn update_aot_chip(ui: &AppWindow) {
    let hb = ui.global::<HomeBridge>();
    let cap = hb.get_capsule_instance().to_string();
    let (kind, key, title) = AOT.with(|a| {
        let a = a.borrow();
        let Some((n, Some(st))) = a.as_ref() else { return ("", "", String::new()) };
        if *n != cap || st.ready_to_train == Some(false) {
            return ("", "", String::new());
        }
        if TRAINING.with(|t| t.borrow().contains(&cap)) {
            return ("warn", "home.aotChipTraining", i18n::t("home.aotChipTrainingTitle"));
        }
        let path = st.cache_path.clone().unwrap_or_default();
        match &st.proof {
            Some(p) if st.cache_exists && p.using_aot_linked_classes => {
                let t = match &p.log_path {
                    Some(l) => format!("{path} — {l}"),
                    None => path,
                };
                ("ok", "home.aotChipActive", t)
            }
            Some(p) if st.cache_exists && p.refusal.is_some() => {
                ("warn", "home.aotChipRefused", p.refusal.clone().unwrap_or_default())
            }
            _ if st.cache_exists && st.stale == Some(true) => {
                ("warn", "home.aotChipStale", i18n::t("home.aotChipStaleTitle"))
            }
            _ if st.cache_exists => ("ok", "home.aotChipTrained", path),
            _ => ("off", "home.aotChipMissing", i18n::t("home.aotChipMissingTitle")),
        }
    });
    hb.set_aot_chip_kind(kind.into());
    hb.set_aot_chip_key(key.into());
    hb.set_aot_chip_title(title.into());
}

pub(super) fn launch(c: &Ctx, name: String, force_compat: bool) {
    let Some(ui) = c.ui() else { return };
    let hb = ui.global::<HomeBridge>();
    if name.is_empty()
        || !hb.get_launching().is_empty()
        || hb.get_capsule_running() && hb.get_capsule_instance() == name.as_str()
    {
        return;
    }
    if !force_compat && !store::instances().iter().any(|i| i.name == name && i.loader == Loader::Mako) {
        let c_ok = c.clone();
        let c_err = c.clone();
        let n_check = name.clone();
        let n_err = name.clone();
        c.call_with(
            move |e| async move { e.check_mods_compat(&n_check).await },
            move |ui, report| {
                let hb = ui.global::<HomeBridge>();
                hb.set_compat_instance(name.as_str().into());
                hb.set_compat_error_count(report.error_count as i32);
                if report.error_count > 0 {
                    show_compat_modal(ui, &name, &report);
                    return;
                }
                start_launch(&c_ok, name);
            },
            move |_ui, _err| {
                // Never block launch if the local compat scan unexpectedly fails.
                start_launch(&c_err, n_err);
            },
        );
        return;
    }
    start_launch(c, name);
}

/// Fill the pre-launch modal with the blocking issues and say whether the batch fix can clear them.
fn show_compat_modal(ui: &AppWindow, name: &str, report: &ModCompatReport) {
    let hb = ui.global::<HomeBridge>();
    let errors: Vec<&ModCompatIssue> = report.issues.iter().filter(|i| i.severity == CompatSeverity::Error).collect();
    let lines: Vec<SharedString> = errors
        .iter()
        .map(|i| SharedString::from(format!("{}: {}", i.mod_name, format_compat_issue_short(i))))
        .collect();
    hb.set_compat_modal_instance(name.into());
    hb.set_compat_modal_issues(ModelRc::new(VecModel::from(lines)));
    hb.set_compat_modal_has_auto_fix(errors.iter().any(|i| is_safe_fix(i)));
    hb.set_compat_modal_all_auto_fixable(!errors.is_empty() && errors.iter().all(|i| is_safe_fix(i)));
    hb.set_compat_modal_open(true);
}

/// A blocking issue the batch fix resolves without the player's choice (the rules of
/// `apply_safe_compat_fixes`). A missing dependency with no install target is not one.
fn is_safe_fix(i: &ModCompatIssue) -> bool {
    matches!(
        (i.kind, &i.fix),
        (_, Some(CompatFix::Enable { .. }))
            | (CompatIssueKind::MissingDep, Some(CompatFix::InstallMod { .. }))
            | (CompatIssueKind::IncompatibleDep, Some(CompatFix::UpdateMod { .. }))
            | (CompatIssueKind::LoaderVersion, Some(CompatFix::UpdateFabricLoader { .. }))
            | (CompatIssueKind::ServerOnly, Some(CompatFix::Disable { .. }))
    )
}

/// "Auto-fix & Launch" in the pre-launch modal: run the batch fix, launch once nothing blocks,
/// otherwise show what is left.
fn auto_fix_and_launch(c: &Ctx, name: String) {
    let Some(ui) = c.ui() else { return };
    let hb = ui.global::<HomeBridge>();
    if hb.get_compat_modal_busy() {
        return;
    }
    hb.set_compat_modal_busy(true);
    let (fix_name, relaunch) = (name.clone(), c.clone());
    c.call_with(
        move |e| async move {
            let fixed = e.apply_safe_compat_fixes(&fix_name).await?;
            let report = e.check_mods_compat(&fix_name).await?;
            Ok::<_, espectral_engine::EngineError>((fixed, report))
        },
        move |ui, (fixed, report)| {
            ui.global::<HomeBridge>().set_compat_modal_busy(false);
            let summary = fix_summary(&fixed);
            if fixed.remaining_errors == 0 {
                ui.global::<HomeBridge>().set_compat_modal_open(false);
                toast::ok(summary);
                start_launch(&relaunch, name);
            } else {
                toast::err(summary);
                show_compat_modal(ui, &name, &report);
            }
        },
        |ui, e| {
            ui.global::<HomeBridge>().set_compat_modal_busy(false);
            toast::engine_error(&e);
        },
    );
}

fn start_launch(c: &Ctx, name: String) {
    let Some(ui) = c.ui() else { return };
    let hb = ui.global::<HomeBridge>();
    if name.is_empty()
        || !hb.get_launching().is_empty()
        || hb.get_capsule_running() && hb.get_capsule_instance() == name.as_str()
    {
        return;
    }
    hb.set_launching(name.as_str().into());
    crate::notify::launch_started(&name);
    let account = active_username(&ui);
    let acc = account.clone();
    let n = name.clone();
    let auto_update = store::instances().iter().any(|i| i.name == name && i.auto_update_mods);
    let n_err = name.clone();
    c.call_with(
        move |e| async move {
            // Little room left: say so now, before a download fails halfway.
            if let Some(free) = e.free_disk_space().filter(|f| *f < LOW_DISK_BYTES) {
                toast::info(i18n::tf("home.lowDisk", &[("free", &util::format_bytes(free as f64))]));
            }
            // "Actualizar mods al abrir": best effort, a failed update never blocks Play.
            if auto_update {
                match e.apply_mod_updates(&n, None).await {
                    Ok(r) if !r.updated.is_empty() => {
                        toast::ok(i18n::tf("home.modsAutoUpdated", &[("count", &r.updated.len().to_string())]))
                    }
                    Ok(_) => {}
                    Err(err) => tracing::warn!("mods of '{n}' not updated before launch: {err}"),
                }
            }
            e.launch_instance(&n, LaunchRequest { account: (!acc.is_empty()).then_some(acc), ..Default::default() })
                .await
        },
        move |ui, outcome| {
            ui.global::<HomeBridge>().set_launching("".into());
            if let LaunchOutcome::Started(reply) = outcome {
                launchlog::start(ui, &reply.key, &name, &account);
            }
            store::refresh_launches();
            store::refresh_instances();
            toast::ok(format!("Lanzando {name}..."));
        },
        move |ui, e| {
            ui.global::<HomeBridge>().set_launching("".into());
            crate::notify::launch_cancelled(&n_err);
            if e.has_code("MAKO_ACCOUNT_REQUIRED") {
                toast::err(i18n::t("home.makoAccountRequired"));
            } else {
                toast::engine_error(&e);
            }
        },
    );
}

/// Re-run the local Fabric compatibility check for the capsule instance.
pub fn refresh_compat(name: &str) {
    let Some(c) = cx() else { return };
    if name.is_empty() {
        if let Some(ui) = c.ui() {
            let hb = ui.global::<HomeBridge>();
            hb.set_compat_instance("".into());
            hb.set_compat_error_count(0);
            hb.set_compat_summary("".into());
        }
        return;
    }
    let n = name.to_string();
    c.call_with(
        move |e| async move { Ok((n.clone(), e.check_mods_compat(&n).await.ok())) },
        |ui, (n, report)| {
            let hb = ui.global::<HomeBridge>();
            if hb.get_capsule_instance() != n.as_str() {
                return;
            }
            hb.set_compat_instance(n.as_str().into());
            match report {
                Some(r) if r.error_count > 0 => {
                    hb.set_compat_error_count(r.error_count as i32);
                    let first = r
                        .issues
                        .iter()
                        .find(|i| i.severity == espectral_engine::fabric_compat::CompatSeverity::Error)
                        .map(|i| format!("{}: {}", i.mod_name, format_compat_issue_short(i)))
                        .unwrap_or_default();
                    hb.set_compat_summary(first.into());
                }
                _ => {
                    hb.set_compat_error_count(0);
                    hb.set_compat_summary("".into());
                }
            }
        },
        |_ui, _e| {},
    );
}

fn format_compat_issue_short(i: &espectral_engine::fabric_compat::ModCompatIssue) -> String {
    use espectral_engine::fabric_compat::{format_predicate_human, CompatIssueKind};
    let es = i18n::lang() == i18n::Lang::Es;
    let req = format_predicate_human(&i.required, es);
    let actual = i.actual.as_deref().unwrap_or("?");
    match i.kind {
        CompatIssueKind::MinecraftVersion => i18n::tf("mods.compatMc", &[("req", &req), ("actual", actual)]),
        CompatIssueKind::LoaderVersion => i18n::tf("mods.compatLoader", &[("req", &req), ("actual", actual)]),
        CompatIssueKind::JavaVersion => i18n::tf("mods.compatJava", &[("req", &req), ("actual", actual)]),
        CompatIssueKind::MissingDep => {
            if i.required.is_empty() || i.required == "*" {
                i18n::tf("mods.compatMissing", &[("mod", &i.target_name)])
            } else {
                i18n::tf("mods.compatMissingVer", &[("mod", &i.target_name), ("req", &req)])
            }
        }
        CompatIssueKind::DisabledDep => i18n::tf("mods.compatDisabled", &[("mod", &i.target_name)]),
        CompatIssueKind::IncompatibleDep => {
            i18n::tf("mods.compatIncompat", &[("mod", &i.target_name), ("req", &req), ("actual", actual)])
        }
        CompatIssueKind::BreaksMod => i18n::tf("mods.compatBreaks", &[("mod", &i.target_name)]),
        CompatIssueKind::ConflictsMod => i18n::tf("mods.compatConflicts", &[("mod", &i.target_name)]),
        CompatIssueKind::DuplicateMod => {
            i18n::tf("mods.compatDuplicate", &[("mod", &i.target_name), ("actual", actual)])
        }
        CompatIssueKind::ServerOnly => i18n::t("mods.compatServerOnly"),
        CompatIssueKind::EspectralConflict => {
            let key = format!("mods.espectralConflict.{}", i.reason.as_deref().unwrap_or("unknown"));
            i18n::tf(&key, &[("mod", &i.mod_name)])
        }
        CompatIssueKind::WrongLoader => i18n::tf("mods.compatWrongLoader", &[("req", &i.required), ("actual", actual)]),
    }
}

fn dryrun(c: &Ctx, name: String) {
    let Some(ui) = c.ui() else { return };
    if name.is_empty() {
        return;
    }
    let hb = ui.global::<HomeBridge>();
    hb.set_dryrun_instance(name.as_str().into());
    hb.set_dryrun_open(true);
    hb.set_dryrun_loading(true);
    hb.set_dryrun_error("".into());
    hb.set_dryrun_has_result(false);
    c.call_with(
        move |e| async move { e.launch_instance(&name, LaunchRequest { dry_run: true, ..Default::default() }).await },
        |ui, outcome| {
            let hb = ui.global::<HomeBridge>();
            hb.set_dryrun_loading(false);
            let LaunchOutcome::DryRun(r) = outcome else { return };
            let strs = |v: &[String]| {
                ModelRc::new(VecModel::from(v.iter().map(|s| SharedString::from(s.as_str())).collect::<Vec<_>>()))
            };
            let java = if r.java_path.is_empty() { "javaw.exe".to_string() } else { r.java_path.clone() };
            let args: Vec<String> =
                r.argv.iter().map(|a| if a.contains(' ') { format!("\"{a}\"") } else { a.clone() }).collect();
            hb.set_dryrun_command(format!("{java} {}", args.join(" ")).into());
            hb.set_dryrun_classpath_joined(r.classpath.join(";").into());
            hb.set_dryrun_argv(strs(&r.argv));
            hb.set_dryrun_classpath(strs(&r.classpath));
            hb.set_dryrun_missing(strs(&r.classpath_missing));
            hb.set_dryrun_warnings(strs(&r.warnings));
            hb.set_dryrun_java(r.java_path.as_str().into());
            hb.set_dryrun_natives(r.natives_dir.as_str().into());
            hb.set_dryrun_assets_ok(r.assets_ok);
            hb.set_dryrun_has_result(true);
        },
        |ui, e| {
            let hb = ui.global::<HomeBridge>();
            hb.set_dryrun_loading(false);
            hb.set_dryrun_error(e.envelope().message.into());
        },
    );
}

fn wizard_opened(c: &Ctx) {
    let Some(ui) = c.ui() else { return };
    let hb = ui.global::<HomeBridge>();
    // random accent hue for the new instance
    let nanos =
        std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.subsec_nanos()).unwrap_or(0);
    hb.set_wiz_hue((nanos % 360) as i32);
    hb.set_wiz_game_dir("".into());
    hb.set_wiz_error("".into());
    let (versions, suggest) = suite_coverage(c.engine());
    hb.set_wiz_suite_versions(versions.into());
    hb.set_wiz_suite_suggest(suggest.into());
    apply_version_filter(&ui, "", "release");
    c.call_with(
        |e| async move { e.get_config().await },
        |ui, cfg| {
            let hb = ui.global::<HomeBridge>();
            hb.set_wiz_default_memory(cfg.default_memory_mb as i32);
            hb.set_wiz_manifest_serial(hb.get_wiz_manifest_serial() + 1);
        },
        |_ui, _e| {},
    );
    if MANIFEST.with(|m| m.borrow().is_some()) {
        return;
    }
    c.call_with(
        |e| async move { e.list_versions().await },
        |ui, manifest| {
            let hb = ui.global::<HomeBridge>();
            hb.set_wiz_latest_release(manifest.latest_release.as_str().into());
            hb.set_wiz_latest_snapshot(manifest.latest_snapshot.as_str().into());
            MANIFEST.with(|m| *m.borrow_mut() = Some(manifest));
            apply_version_filter(ui, "", "release");
            hb.set_wiz_manifest_serial(hb.get_wiz_manifest_serial() + 1);
        },
        |_ui, e| tracing::warn!(error = %e, "version manifest unavailable"),
    );
}

/// Where the Espectral mod exists, as the wizard prints it
/// ("Fabric 26.3, 26.2, 1.21.11 · Forge 1.8.9"), and the newest Fabric
/// version to suggest ("" when no Fabric jar is bundled).
fn suite_coverage(engine: &espectral_engine::Engine) -> (String, String) {
    let targets = espectral_engine::mods::suite_targets(engine);
    let suggest = targets.iter().find(|(l, _)| *l == Loader::Fabric).map(|(_, v)| v.clone()).unwrap_or_default();
    let mut groups: Vec<(Loader, Vec<&str>)> = vec![];
    for (loader, version) in &targets {
        match groups.last_mut() {
            Some((l, vs)) if l == loader => vs.push(version),
            _ => groups.push((*loader, vec![version])),
        }
    }
    let name = |l: Loader| match l {
        Loader::Fabric => "Fabric",
        Loader::Forge => "Forge",
        Loader::Neoforge => "NeoForge",
        Loader::Vanilla => "Vanilla",
        Loader::Mako => "Mako Native",
    };
    let text = groups.iter().map(|(l, vs)| format!("{} {}", name(*l), vs.join(", "))).collect::<Vec<_>>().join(" · ");
    (text, suggest)
}

fn apply_version_filter(ui: &AppWindow, query: &str, filter: &str) {
    let q = query.trim().to_lowercase();
    let rows: Vec<HiVersion> = MANIFEST.with(|m| {
        let m = m.borrow();
        let Some(m) = m.as_ref() else { return Vec::new() };
        m.versions
            .iter()
            .filter(|v| match filter {
                "release" => v.kind == "release",
                "snapshot" => v.kind == "snapshot",
                "old" => v.kind == "old_beta" || v.kind == "old_alpha",
                _ => true,
            })
            .filter(|v| q.is_empty() || v.id.to_lowercase().contains(&q))
            .take(50)
            .map(|v| HiVersion { id: v.id.as_str().into(), kind: v.kind.as_str().into() })
            .collect()
    });
    ui.global::<HomeBridge>().set_wiz_versions(ModelRc::new(VecModel::from(rows)));
}

/// Cached manifest (InstanceHub's version-change select shares it).
pub fn manifest() -> Option<VersionManifest> {
    MANIFEST.with(|m| m.borrow().clone())
}

/// Load the manifest if needed, then run `then` on the UI thread.
pub fn with_manifest(c: &Ctx, then: impl FnOnce(&AppWindow, &VersionManifest) + Send + 'static) {
    if let Some(m) = manifest() {
        if let Some(ui) = c.ui() {
            then(&ui, &m);
        }
        return;
    }
    c.call_with(
        |e| async move { e.list_versions().await },
        move |ui, m| {
            let hb = ui.global::<HomeBridge>();
            hb.set_wiz_latest_release(m.latest_release.as_str().into());
            hb.set_wiz_latest_snapshot(m.latest_snapshot.as_str().into());
            MANIFEST.with(|x| *x.borrow_mut() = Some(m.clone()));
            then(ui, &m);
        },
        |_ui, e| tracing::warn!(error = %e, "version manifest unavailable"),
    );
}

#[allow(dead_code)]
fn _mem(mb: u32) -> String {
    util::mem_label(mb as f64)
}
