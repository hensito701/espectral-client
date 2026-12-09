//! SettingsDashboard -> "Local Singleplayer Servers" section (BeichenMC / Calcite).

use espectral_engine::local_server::{
    BackendId, LocalServerSettingsPatch, LocalServerSettingsView, SettingsBackendView,
};
use slint::{ComponentHandle, ModelRc, SharedString, VecModel};

use super::err_text;
use crate::bridge::Ctx;
use crate::router::{self, Route};
use crate::{i18n, toast, AppWindow, LocalServerBackendRow, Page, SettingsBridge};

pub fn init(ctx: &Ctx, ui: &AppWindow) {
    let b = ui.global::<SettingsBridge>();

    let c = ctx.clone();
    b.on_ls_set_default_engine(move |idx| {
        let eng = match idx {
            1 => "beichenmc",
            2 => "calcite",
            _ => "vanilla",
        };
        patch(
            &c,
            LocalServerSettingsPatch { default_engine: Some(eng.into()), ..Default::default() },
            i18n::t("dash.localServers.flashSaved"),
        );
    });

    let c = ctx.clone();
    b.on_ls_set_update_policy(move |idx| {
        let pol = match idx {
            0 => "manual",
            2 => "auto",
            _ => "notify",
        };
        patch(
            &c,
            LocalServerSettingsPatch { update_policy: Some(pol.into()), ..Default::default() },
            i18n::t("dash.localServers.flashSaved"),
        );
    });

    let c = ctx.clone();
    b.on_ls_set_auto_backup(move |on| {
        patch(
            &c,
            LocalServerSettingsPatch { auto_backup: Some(on), ..Default::default() },
            i18n::t("dash.localServers.flashSaved"),
        );
    });

    let c = ctx.clone();
    b.on_ls_check_updates(move || {
        if let Some(ui) = c.ui() {
            ui.global::<SettingsBridge>().set_ls_checking(true);
        }
        c.call_with(
            |e| async move { e.local_server_settings(true).await },
            |ui, view| {
                ui.global::<SettingsBridge>().set_ls_checking(false);
                apply(ui, &view);
                toast::ok(i18n::t("dash.localServers.flashChecked"));
            },
            |ui, e| {
                ui.global::<SettingsBridge>().set_ls_checking(false);
                toast::err(err_text(&e));
            },
        );
    });

    let c = ctx.clone();
    b.on_ls_open_backups(move || {
        let Some(ui) = c.ui() else { return };
        let path = ui.global::<SettingsBridge>().get_ls_backups_dir().to_string();
        if path.is_empty() {
            return;
        }
        c.call_with(
            move |e| async move {
                let _ = tokio::fs::create_dir_all(&path).await;
                e.open_folder(&path).await
            },
            |_ui, _| {},
            |_ui, _| toast::err(i18n::t("settings.openFolderError")),
        );
    });

    let c = ctx.clone();
    b.on_ls_install(move |id, tag| {
        let Some(backend) = BackendId::parse(id.as_str()) else { return };
        let tag_str = tag.trim().to_string();
        if let Some(ui) = c.ui() {
            ui.global::<SettingsBridge>().set_ls_busy_backend(id.clone());
        }
        c.call_with(
            move |e| async move {
                let want = (!tag_str.is_empty()).then_some(tag_str.as_str());
                e.install_local_server(backend, want, None).await?;
                e.local_server_settings(false).await
            },
            |ui, view| {
                ui.global::<SettingsBridge>().set_ls_busy_backend("".into());
                apply(ui, &view);
                toast::ok(i18n::t("dash.localServers.flashInstalled"));
            },
            |ui, e| {
                ui.global::<SettingsBridge>().set_ls_busy_backend("".into());
                toast::err(err_text(&e));
            },
        );
    });

    let c = ctx.clone();
    b.on_ls_activate(move |id, tag| {
        let Some(backend) = BackendId::parse(id.as_str()) else { return };
        let tag = tag.to_string();
        c.call_with(
            move |e| async move {
                e.activate_local_server(backend, &tag)?;
                e.local_server_settings(false).await
            },
            |ui, view| {
                apply(ui, &view);
                toast::ok(i18n::t("dash.localServers.flashRollback"));
            },
            |_ui, e| toast::err(err_text(&e)),
        );
    });

    let c = ctx.clone();
    b.on_ls_uninstall(move |id, tag| {
        let Some(backend) = BackendId::parse(id.as_str()) else { return };
        let tag = tag.to_string();
        if tag.is_empty() {
            return;
        }
        if let Some(ui) = c.ui() {
            ui.global::<SettingsBridge>().set_ls_busy_backend(id.clone());
        }
        c.call_with(
            move |e| async move {
                e.uninstall_local_server(backend, &tag).await?;
                e.local_server_settings(false).await
            },
            |ui, view| {
                ui.global::<SettingsBridge>().set_ls_busy_backend("".into());
                apply(ui, &view);
                toast::ok(i18n::t("dash.localServers.flashRemoved"));
            },
            |ui, e| {
                ui.global::<SettingsBridge>().set_ls_busy_backend("".into());
                toast::err(err_text(&e));
            },
        );
    });

    let c = ctx.clone();
    b.on_ls_save_custom_binary(move |id, path| {
        let Some(backend) = BackendId::parse(id.as_str()) else { return };
        patch(
            &c,
            LocalServerSettingsPatch { custom_binary: Some((backend, path.to_string())), ..Default::default() },
            i18n::t("dash.localServers.flashSaved"),
        );
    });

    let c = ctx.clone();
    b.on_ls_set_auto_update(move |id, on| {
        let Some(backend) = BackendId::parse(id.as_str()) else { return };
        patch(
            &c,
            LocalServerSettingsPatch { auto_update: Some((backend, on)), ..Default::default() },
            i18n::t("dash.localServers.flashSaved"),
        );
    });

    let c = ctx.clone();
    router::on_route(move |_ui, route: &Route| {
        if route.page == Page::Settings {
            load(&c);
        }
    });
}

fn load(ctx: &Ctx) {
    ctx.call_with(|e| async move { e.local_server_settings(false).await }, |ui, view| apply(ui, &view), |_ui, _e| {});
}

fn patch(ctx: &Ctx, p: LocalServerSettingsPatch, ok_msg: String) {
    ctx.call_with(
        move |e| async move { e.update_local_server_settings(p).await },
        move |ui, view| {
            apply(ui, &view);
            toast::ok(ok_msg);
        },
        |_ui, e| toast::err(err_text(&e)),
    );
}

fn apply(ui: &AppWindow, view: &LocalServerSettingsView) {
    let b = ui.global::<SettingsBridge>();
    b.set_ls_default_engine(match view.default_engine.as_str() {
        "beichenmc" => 1,
        "calcite" => 2,
        _ => 0,
    });
    b.set_ls_update_policy(match view.update_policy.as_str() {
        "manual" => 0,
        "auto" => 2,
        _ => 1,
    });
    b.set_ls_auto_backup(view.auto_backup);
    b.set_ls_eula_accepted(view.eula_accepted);
    b.set_ls_backups_dir(SharedString::from(view.backups_dir.as_str()));
    let rows: Vec<LocalServerBackendRow> = view.backends.iter().map(backend_row).collect();
    b.set_ls_backends(ModelRc::new(VecModel::from(rows)));
    b.set_ls_loaded(true);
}

fn backend_row(v: &SettingsBackendView) -> LocalServerBackendRow {
    let active_tag = v
        .active_by_mc
        .values()
        .next()
        .cloned()
        .or_else(|| v.installed_versions.first().map(|i| i.tag.clone()))
        .unwrap_or_default();

    let installed_label = if !v.custom_binary.is_empty() {
        format!("Custom binary: {}", v.custom_binary)
    } else if let Some(first) =
        v.installed_versions.iter().find(|i| i.tag == active_tag).or(v.installed_versions.first())
    {
        format!("Active: {} (MC {})", first.tag, first.mc_version)
    } else {
        "Not installed (downloads on demand)".into()
    };

    let (latest_tag, latest_label) = match &v.latest_release {
        Some(rel) => (rel.tag.clone(), format!("Latest: {} (MC {})", rel.tag, rel.mc_version)),
        None => (String::new(), String::new()),
    };

    let rollback = v.installed_versions.iter().find(|i| i.tag != active_tag);
    let (rollback_tag, rollback_label) = match rollback {
        Some(prev) => (prev.tag.clone(), format!("Rollback {}", prev.tag)),
        None => (String::new(), String::new()),
    };

    let versions_summary = if v.installed_versions.len() > 1 {
        let tags: Vec<String> = v.installed_versions.iter().map(|i| format!("{} ({})", i.tag, i.mc_version)).collect();
        format!("Cached versions: {}", tags.join(" · "))
    } else {
        String::new()
    };

    let disk_label =
        if v.disk_bytes > 0 { format!("{:.1} MB", v.disk_bytes as f64 / (1024.0 * 1024.0)) } else { String::new() };

    LocalServerBackendRow {
        id: v.id.as_str().into(),
        name: v.name.as_str().into(),
        license: v.license.as_str().into(),
        installed_label: installed_label.into(),
        latest_label: latest_label.into(),
        latest_tag: latest_tag.into(),
        update_available: v.update_available,
        disk_label: disk_label.into(),
        custom_binary: v.custom_binary.as_str().into(),
        auto_update: v.auto_update,
        has_installed: !v.installed_versions.is_empty(),
        active_tag: active_tag.into(),
        rollback_tag: rollback_tag.into(),
        rollback_label: rollback_label.into(),
        versions_summary: versions_summary.into(),
    }
}
