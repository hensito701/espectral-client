//! Staff Event Instances catalog (`#/instances`) and 1-click deep-link modal
//! (`espectral://install-pack/<slug>`).

use std::cell::RefCell;

use espectral_engine::event_packs::{EventPackSummary, InstallEventPackRequest};
use espectral_engine::types::InstanceSummary;
use slint::{ComponentHandle, ModelRc, VecModel};

use super::hub::cx;
use crate::router::{self, Route};
use crate::{i18n, store, toast, util, AppWindow, HiEventPack, HomeBridge, Page};

thread_local! {
    static PACKS: RefCell<Vec<EventPackSummary>> = const { RefCell::new(Vec::new()) };
    static MODAL_PACK: RefCell<Option<EventPackSummary>> = const { RefCell::new(None) };
}

pub fn loader_display(loader: &str, version: &str) -> String {
    let lower = loader.to_ascii_lowercase();
    let base = match lower.as_str() {
        "fabric" => "Fabric",
        "neoforge" => "NeoForge",
        "forge" => "Forge",
        "quilt" => "Quilt",
        "vanilla" => "Vanilla",
        other => other,
    };
    if version.trim().is_empty() {
        base.to_string()
    } else {
        format!("{base} {}", version.trim())
    }
}

fn to_row(p: &EventPackSummary, instances: &[InstanceSummary]) -> HiEventPack {
    let installed =
        instances.iter().find(|i| i.event_pack_slug.as_deref().is_some_and(|s| s.eq_ignore_ascii_case(&p.slug)));
    let installed_instance = installed.map(|i| i.name.clone()).unwrap_or_default();
    let installed_version = installed.and_then(|i| i.event_pack_version).unwrap_or(0);
    let update_available = installed.is_some() && p.pack_version > installed_version;
    HiEventPack {
        slug: p.slug.as_str().into(),
        name: p.name.as_str().into(),
        description: p.description.as_str().into(),
        mc_version: p.mc_version.as_str().into(),
        loader: p.loader.as_str().into(),
        loader_label: loader_display(&p.loader, &p.loader_version).into(),
        mod_count: p.mod_count as i32,
        pack_version: p.pack_version as i32,
        size_label: if p.size_bytes > 0 { util::format_bytes(p.size_bytes as f64).into() } else { "".into() },
        author_name: p.author_name.as_str().into(),
        featured: p.featured,
        share_url: p.share_url.as_str().into(),
        installed_instance: installed_instance.into(),
        installed_version: installed_version as i32,
        update_available,
    }
}

/// Recompute UI rows whenever the cached catalog or installed instances change.
pub fn rebuild(ui: &AppWindow) {
    let instances = store::instances();
    let rows: Vec<HiEventPack> = PACKS.with(|p| p.borrow().iter().map(|ep| to_row(ep, &instances)).collect());
    let hb = ui.global::<HomeBridge>();
    hb.set_event_packs(ModelRc::new(VecModel::from(rows)));
    if hb.get_ep_modal_open() {
        MODAL_PACK.with(|m| {
            if let Some(ep) = m.borrow().as_ref() {
                hb.set_ep_modal_pack(to_row(ep, &instances));
            }
        });
    }
}

/// Fetch the published event catalog from `espectral-id` (with offline cache fallback).
pub fn refresh() {
    let Some(c) = cx() else { return };
    if let Some(ui) = c.ui() {
        ui.global::<HomeBridge>().set_event_packs_loading(true);
    }
    c.call_with(
        |e| async move { e.list_event_packs().await },
        |ui, list| {
            PACKS.with(|p| *p.borrow_mut() = list);
            let hb = ui.global::<HomeBridge>();
            hb.set_event_packs_loading(false);
            hb.set_event_pack_confirm_delete("".into());
            rebuild(ui);
        },
        |ui, e| {
            ui.global::<HomeBridge>().set_event_packs_loading(false);
            tracing::debug!("[events] catalog fetch failed: {e}");
        },
    );
}

fn install_pack(slug: String, from_modal: bool) {
    let Some(c) = cx() else { return };
    let Some(ui) = c.ui() else { return };
    let hb = ui.global::<HomeBridge>();
    if from_modal {
        if hb.get_ep_modal_busy() {
            return;
        }
        hb.set_ep_modal_busy(true);
        hb.set_ep_modal_error("".into());
    } else {
        if !hb.get_event_pack_busy().is_empty() {
            return;
        }
        hb.set_event_pack_busy(slug.as_str().into());
    }

    let slug_req = slug.clone();
    c.call_with(
        move |e| async move {
            e.install_event_pack(InstallEventPackRequest {
                slug: slug_req,
                instance_name: None,
                memory_mb: None,
                update_existing: true,
            })
            .await
        },
        move |ui, reply| {
            let hb = ui.global::<HomeBridge>();
            if from_modal {
                hb.set_ep_modal_busy(false);
                hb.set_ep_modal_open(false);
            } else {
                hb.set_event_pack_busy("".into());
            }
            store::refresh_instances();
            let msg = if reply.already_up_to_date {
                i18n::tf("home.eventsUpToDate", &[("name", &reply.summary.name)])
            } else if reply.updated {
                i18n::tf("home.eventsUpdating", &[("name", &reply.summary.name)])
            } else {
                i18n::tf("home.eventsInstalling", &[("name", &reply.summary.name)])
            };
            toast::ok(msg);
            router::navigate(ui, &router::instance_route(&reply.summary.name));
        },
        move |ui, e| {
            let hb = ui.global::<HomeBridge>();
            if from_modal {
                hb.set_ep_modal_busy(false);
                hb.set_ep_modal_error(e.envelope().message.into());
            } else {
                hb.set_event_pack_busy("".into());
                toast::engine_error(&e);
            }
        },
    );
}

fn open_modal_for_slug(slug: String) {
    let Some(c) = cx() else { return };
    let Some(ui) = c.ui() else { return };
    let hb = ui.global::<HomeBridge>();
    MODAL_PACK.with(|m| *m.borrow_mut() = None);
    hb.set_ep_modal_error("".into());
    hb.set_ep_modal_busy(false);
    hb.set_ep_modal_loading(true);
    hb.set_ep_modal_pack(HiEventPack { slug: slug.as_str().into(), ..Default::default() });
    hb.set_ep_modal_open(true);

    c.call_with(
        move |e| async move { e.get_event_pack(&slug).await },
        |ui, pack| {
            let instances = store::instances();
            let row = to_row(&pack, &instances);
            MODAL_PACK.with(|m| *m.borrow_mut() = Some(pack));
            let hb = ui.global::<HomeBridge>();
            hb.set_ep_modal_loading(false);
            hb.set_ep_modal_error("".into());
            hb.set_ep_modal_pack(row);
        },
        |ui, e| {
            let hb = ui.global::<HomeBridge>();
            hb.set_ep_modal_loading(false);
            hb.set_ep_modal_error(e.envelope().message.into());
        },
    );
}

pub fn init(ui: &AppWindow) {
    let hb = ui.global::<HomeBridge>();

    hb.on_event_packs_refresh(|| {
        refresh();
    });

    hb.on_event_pack_install(|slug| {
        install_pack(slug.to_string(), false);
    });

    let w = ui.as_weak();
    hb.on_event_pack_open(move |instance| {
        if let Some(ui) = w.upgrade() {
            router::navigate(&ui, &router::instance_route(instance.as_str()));
        }
    });

    hb.on_event_pack_copy_link(|url| {
        util::copy_text(url.as_str());
        toast::ok(i18n::t("instance.pubLinkCopied"));
    });

    hb.on_event_pack_delete(|slug| {
        let Some(c) = cx() else { return };
        let Some(ui) = c.ui() else { return };
        let hb = ui.global::<HomeBridge>();
        if !hb.get_event_pack_busy().is_empty() {
            return;
        }
        let slug_s = slug.to_string();
        let display_name = PACKS
            .with(|p| p.borrow().iter().find(|x| x.slug == slug_s).map(|x| x.name.clone()))
            .unwrap_or_else(|| slug_s.clone());
        hb.set_event_pack_busy(slug_s.as_str().into());
        hb.set_event_pack_confirm_delete("".into());
        let s2 = slug_s.clone();
        c.call_with(
            move |e| async move { e.delete_event_pack(&s2).await },
            move |ui, _| {
                ui.global::<HomeBridge>().set_event_pack_busy("".into());
                PACKS.with(|p| p.borrow_mut().retain(|x| x.slug != slug_s));
                rebuild(ui);
                toast::ok(i18n::tf("home.eventsDeleted", &[("name", &display_name)]));
            },
            |ui, e| {
                ui.global::<HomeBridge>().set_event_pack_busy("".into());
                toast::engine_error(&e);
            },
        );
    });

    hb.on_open_event_pack(|slug| {
        open_modal_for_slug(slug.to_string());
    });

    let w = ui.as_weak();
    hb.on_ep_modal_confirm(move || {
        let Some(ui) = w.upgrade() else { return };
        let hb = ui.global::<HomeBridge>();
        let pack = hb.get_ep_modal_pack();
        if !pack.installed_instance.is_empty() && !pack.update_available {
            hb.set_ep_modal_open(false);
            router::navigate(&ui, &router::instance_route(pack.installed_instance.as_str()));
            return;
        }
        if !pack.slug.is_empty() {
            install_pack(pack.slug.to_string(), true);
        }
    });

    router::on_route(|ui, route: &Route| {
        if route.page == Page::Instances {
            ui.global::<HomeBridge>().set_event_pack_confirm_delete("".into());
            refresh();
        }
    });
}
