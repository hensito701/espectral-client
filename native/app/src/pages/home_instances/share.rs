//! InstanceHub header actions: duplicate the instance, export it as a
//! `.mrpack` (Modrinth modpack) file, or publish it as a Staff Event Instance.

use std::cell::Cell;

use espectral_engine::event_packs::{slugify, PublishEventPackRequest};
use espectral_engine::mrpack_export::ExportMrpackOptions;
use slint::ComponentHandle;

use super::events::{loader_display, refresh as refresh_event_packs};
use super::hub::{cx, hub_name};
use crate::router;
use crate::{dialogs, i18n, store, toast, util, AppWindow, HomeBridge};

thread_local! {
    static SLUG_CUSTOM: Cell<bool> = const { Cell::new(false) };
}

/// Longest instance name the engine accepts.
const NAME_MAX: usize = 40;

/// "<name> copia", "<name> copia 2", … — the first one no instance uses
/// (compared without case: instance folders live on case-insensitive disks too).
fn copy_name(source: &str, suffix: &str, existing: &[String]) -> String {
    let taken = |n: &str| existing.iter().any(|e| e.eq_ignore_ascii_case(n));
    for n in 1..1000 {
        let tail = if n == 1 { format!(" {suffix}") } else { format!(" {suffix} {n}") };
        let keep = NAME_MAX.saturating_sub(tail.chars().count());
        let base: String = source.chars().take(keep).collect();
        let candidate = format!("{}{tail}", base.trim_end());
        if !taken(&candidate) {
            return candidate;
        }
    }
    String::new()
}

/// A file name for the save dialog: the instance name is already limited to
/// letters, digits, space, `.`, `_` and `-`.
fn pack_file_name(instance: &str) -> String {
    format!("{}.mrpack", instance.trim())
}

pub fn init(ui: &AppWindow) {
    let hb = ui.global::<HomeBridge>();

    // ---- duplicate ----
    let w = ui.as_weak();
    hb.on_dup_start(move || {
        let Some(ui) = w.upgrade() else { return };
        let name = hub_name();
        if name.is_empty() {
            return;
        }
        let existing: Vec<String> = store::instances().into_iter().map(|i| i.name).collect();
        let hb = ui.global::<HomeBridge>();
        hb.set_dup_name(copy_name(&name, &i18n::t("instance.dupCopySuffix"), &existing).into());
        hb.set_dup_error("".into());
        hb.set_dup_busy(false);
        hb.set_dup_open(true);
    });
    hb.on_dup_confirm(|name| {
        let Some(c) = cx() else { return };
        let Some(ui) = c.ui() else { return };
        let hb = ui.global::<HomeBridge>();
        let (source, target) = (hub_name(), name.trim().to_string());
        if hb.get_dup_busy() || source.is_empty() || target.is_empty() {
            return;
        }
        hb.set_dup_busy(true);
        hb.set_dup_error("".into());
        c.call_with(
            move |e| async move { e.duplicate_instance(&source, &target).await },
            |ui, s| {
                let hb = ui.global::<HomeBridge>();
                hb.set_dup_busy(false);
                hb.set_dup_open(false);
                store::refresh_instances();
                toast::ok(i18n::tf("instance.dupSuccess", &[("name", &s.name)]));
                router::navigate(ui, &router::instance_route(&s.name));
            },
            |ui, e| {
                let hb = ui.global::<HomeBridge>();
                hb.set_dup_busy(false);
                let env = e.envelope();
                let text = match env.code.as_str() {
                    "ALREADY_EXISTS" => i18n::t("instance.renameConflict"),
                    "ALREADY_RUNNING" => i18n::t("instance.dupRunning"),
                    "INVALID_NAME" => i18n::t("instance.renameInvalid"),
                    _ => env.message,
                };
                hb.set_dup_error(text.into());
            },
        );
    });

    // ---- share ----
    let w = ui.as_weak();
    hb.on_share_start(move || {
        let Some(ui) = w.upgrade() else { return };
        let hb = ui.global::<HomeBridge>();
        hb.set_share_config(true);
        hb.set_share_packs(true);
        hb.set_share_shaders(true);
        hb.set_share_options(false);
        hb.set_share_servers(false);
        hb.set_share_busy(false);
        hb.set_share_open(true);
    });
    hb.on_share_export(|| {
        let Some(c) = cx() else { return };
        let Some(ui) = c.ui() else { return };
        let hb = ui.global::<HomeBridge>();
        let name = hub_name();
        if hb.get_share_busy() || name.is_empty() {
            return;
        }
        let options = ExportMrpackOptions {
            config: hb.get_share_config(),
            resource_packs: hb.get_share_packs(),
            shaders: hb.get_share_shaders(),
            options: hb.get_share_options(),
            servers: hb.get_share_servers(),
            version_id: None,
        };
        hb.set_share_busy(true);
        let title = i18n::t("instance.shareSaveTitle");
        c.call_with(
            move |e| async move {
                let picked =
                    dialogs::save_file(&title, &pack_file_name(&name), &[("Modrinth modpack", &["mrpack"])]).await;
                let Some(mut dest) = picked else { return Ok(None) };
                if !dest.extension().is_some_and(|x| x.eq_ignore_ascii_case("mrpack")) {
                    let mut with_ext = dest.into_os_string();
                    with_ext.push(".mrpack");
                    dest = with_ext.into();
                }
                e.export_instance_mrpack(&name, &dest, options).await.map(Some)
            },
            |ui, done| {
                let hb = ui.global::<HomeBridge>();
                hb.set_share_busy(false);
                // None = the save dialog was cancelled: keep the choices on screen.
                let Some(r) = done else { return };
                hb.set_share_open(false);
                let file = std::path::Path::new(&r.path)
                    .file_name()
                    .map(|n| n.to_string_lossy().into_owned())
                    .unwrap_or_else(|| r.path.clone());
                toast::ok(i18n::tf(
                    "instance.shareSuccess",
                    &[("file", &file), ("size", &util::format_bytes(r.bytes as f64))],
                ));
            },
            |ui, e| {
                ui.global::<HomeBridge>().set_share_busy(false);
                toast::engine_error(&e);
            },
        );
    });

    // ---- Staff Event Instance publish ----
    let w = ui.as_weak();
    hb.on_pub_start(move || {
        let Some(ui) = w.upgrade() else { return };
        let name = hub_name();
        if name.is_empty() {
            return;
        }
        let existing_slug = store::instances().into_iter().find(|i| i.name == name).and_then(|i| i.event_pack_slug);
        SLUG_CUSTOM.with(|f| f.set(existing_slug.is_some()));
        let slug = existing_slug.unwrap_or_else(|| slugify(&name));

        let hb = ui.global::<HomeBridge>();
        hb.set_pub_name(name.as_str().into());
        hb.set_pub_slug(slug.as_str().into());
        hb.set_pub_desc("".into());
        hb.set_pub_config(true);
        hb.set_pub_packs(true);
        hb.set_pub_shaders(true);
        hb.set_pub_options(false);
        hb.set_pub_servers(false);
        hb.set_pub_featured(false);
        hb.set_pub_error("".into());
        hb.set_pub_done(false);
        hb.set_pub_busy(false);
        hb.set_pub_share_url("".into());
        hb.set_pub_discord_msg("".into());
        hb.set_pub_pack_version(1);
        hb.set_pub_open(true);
    });

    let w = ui.as_weak();
    hb.on_pub_name_edited(move |text| {
        let Some(ui) = w.upgrade() else { return };
        let hb = ui.global::<HomeBridge>();
        hb.set_pub_error("".into());
        if !SLUG_CUSTOM.with(Cell::get) {
            hb.set_pub_slug(slugify(text.as_str()).into());
        }
    });

    let w = ui.as_weak();
    hb.on_pub_slug_edited(move |_text| {
        SLUG_CUSTOM.with(|f| f.set(true));
        if let Some(ui) = w.upgrade() {
            ui.global::<HomeBridge>().set_pub_error("".into());
        }
    });

    hb.on_pub_confirm(|| {
        let Some(c) = cx() else { return };
        let Some(ui) = c.ui() else { return };
        let hb = ui.global::<HomeBridge>();
        let instance_name = hub_name();
        if hb.get_pub_busy() || instance_name.is_empty() {
            return;
        }
        let req = PublishEventPackRequest {
            instance_name,
            slug: hb.get_pub_slug().trim().to_ascii_lowercase(),
            name: hb.get_pub_name().trim().to_string(),
            description: hb.get_pub_desc().trim().to_string(),
            config: hb.get_pub_config(),
            resource_packs: hb.get_pub_packs(),
            shaders: hb.get_pub_shaders(),
            options: hb.get_pub_options(),
            servers: hb.get_pub_servers(),
            featured: hb.get_pub_featured(),
        };
        hb.set_pub_busy(true);
        hb.set_pub_error("".into());

        c.call_with(
            move |e| async move { e.publish_event_pack(req).await },
            |ui, reply| {
                let hb = ui.global::<HomeBridge>();
                hb.set_pub_busy(false);
                hb.set_pub_done(true);
                hb.set_pub_share_url(reply.share_url.as_str().into());
                hb.set_pub_pack_version(reply.pack.pack_version as i32);

                let loader = loader_display(&reply.pack.loader, &reply.pack.loader_version);
                let mut msg = format!(
                    "🎮 **{}** (Minecraft {} · {} · {} mods)\nInstálala en 1 clic con Espectral Client:\n{}",
                    reply.pack.name, reply.pack.mc_version, loader, reply.pack.mod_count, reply.share_url
                );
                if !reply.pack.description.trim().is_empty() {
                    msg = format!(
                        "🎮 **{}** (Minecraft {} · {} · {} mods)\n{}\n\nInstálala en 1 clic con Espectral Client:\n{}",
                        reply.pack.name,
                        reply.pack.mc_version,
                        loader,
                        reply.pack.mod_count,
                        reply.pack.description.trim(),
                        reply.share_url
                    );
                }
                hb.set_pub_discord_msg(msg.into());

                // Copy the share link immediately so staff can paste it in chat right away.
                util::copy_text(&reply.share_url);
                toast::ok(i18n::tf("instance.pubPublishedToast", &[("ver", &reply.pack.pack_version.to_string())]));
                refresh_event_packs();
            },
            |ui, e| {
                let hb = ui.global::<HomeBridge>();
                hb.set_pub_busy(false);
                hb.set_pub_error(e.envelope().message.into());
            },
        );
    });

    let w = ui.as_weak();
    hb.on_pub_copy_link(move || {
        let Some(ui) = w.upgrade() else { return };
        let url = ui.global::<HomeBridge>().get_pub_share_url();
        if !url.is_empty() {
            util::copy_text(url.as_str());
            toast::ok(i18n::t("instance.pubLinkCopied"));
        }
    });

    let w = ui.as_weak();
    hb.on_pub_copy_discord(move || {
        let Some(ui) = w.upgrade() else { return };
        let msg = ui.global::<HomeBridge>().get_pub_discord_msg();
        if !msg.is_empty() {
            util::copy_text(msg.as_str());
            toast::ok(i18n::t("instance.pubDiscordCopied"));
        }
    });

    let w = ui.as_weak();
    hb.on_pub_open_web(move || {
        let Some(ui) = w.upgrade() else { return };
        let url = ui.global::<HomeBridge>().get_pub_share_url();
        if !url.is_empty() {
            util::open_url(url.as_str());
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn copy_name_is_unique_and_fits() {
        let none: Vec<String> = vec![];
        assert_eq!(copy_name("Survival", "copia", &none), "Survival copia");
        let taken = vec!["survival COPIA".to_string(), "Survival copia 2".to_string()];
        assert_eq!(copy_name("Survival", "copia", &taken), "Survival copia 3");
        let long = "x".repeat(40);
        let c = copy_name(&long, "copy", &none);
        assert_eq!(c.chars().count(), 40);
        assert!(c.ends_with(" copy"));
        // trimming never leaves a double space before the suffix
        assert_eq!(copy_name(&format!("{} y", "a".repeat(33)), "copia", &none), format!("{} copia", "a".repeat(33)));
    }

    #[test]
    fn pack_file_name_adds_the_extension() {
        assert_eq!(pack_file_name(" My Pack 1.0 "), "My Pack 1.0.mrpack");
    }
}
