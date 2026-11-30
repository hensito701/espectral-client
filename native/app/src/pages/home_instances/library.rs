//! Instances page (#/instances): the searchable, sortable view of the
//! instance list with favourites first, and the Papelera of deleted instances.

use std::cmp::Ordering;

use espectral_engine::types::{InstancePatch, TrashedInstance};
use slint::{ComponentHandle, Model, ModelRc, VecModel};

use super::home::loader_str;
use super::hub::cx;
use crate::router::{self, Route};
use crate::{i18n, prefs, store, toast, util, AppState, AppWindow, HiTrash, HomeBridge, InstanceRow, Page};

/// ui-prefs.json: 0 = last played first, 1 = by name.
const PREF_SORT: &str = "instances.sort";

/// Favourites first; then last played (newest first, never played last) or
/// name. The name breaks every tie so the order is stable.
fn compare(a: &InstanceRow, b: &InstanceRow, by_name: bool) -> Ordering {
    let name = || a.name.to_lowercase().cmp(&b.name.to_lowercase()).then_with(|| a.name.cmp(&b.name));
    b.favorite.cmp(&a.favorite).then_with(|| {
        if by_name {
            return name();
        }
        // ISO dates compare as text; "" (never played) sorts after any date.
        b.last_played_at.as_str().cmp(a.last_played_at.as_str()).then_with(name)
    })
}

fn matches(row: &InstanceRow, query: &str) -> bool {
    let q = query.trim().to_lowercase();
    q.is_empty()
        || row.name.to_lowercase().contains(&q)
        || row.loader.to_lowercase().contains(&q)
        || row.version.to_lowercase().contains(&q)
        || row.modpack.to_lowercase().contains(&q)
}

/// The view of `rows` for a query and a sort.
fn view(rows: impl Iterator<Item = InstanceRow>, query: &str, by_name: bool) -> Vec<InstanceRow> {
    let mut out: Vec<InstanceRow> = rows.filter(|r| matches(r, query)).collect();
    out.sort_by(|a, b| compare(a, b, by_name));
    out
}

/// Rebuild `instances-view` from the shared list (UI thread).
pub fn rebuild(ui: &AppWindow) {
    let hb = ui.global::<HomeBridge>();
    let rows =
        view(ui.global::<AppState>().get_instances().iter(), hb.get_inst_query().as_str(), hb.get_inst_sort() == 1);
    hb.set_instances_view(ModelRc::new(VecModel::from(rows)));
}

fn trash_row(t: &TrashedInstance) -> HiTrash {
    let mut loader = loader_str(t.loader).to_string();
    if let Some(first) = loader.get_mut(..1) {
        first.make_ascii_uppercase();
    }
    let what = if t.version.is_empty() { loader } else { format!("{loader} {}", t.version) };
    HiTrash {
        id: t.id.as_str().into(),
        name: t.name.as_str().into(),
        detail: format!("{what} · {}", util::format_bytes(t.size as f64)).into(),
        deleted_at: t.deleted_at_ms.to_string().into(),
    }
}

/// Read the trash again (any thread through the UI context).
pub fn refresh_trash() {
    let Some(c) = cx() else { return };
    c.call(
        |e| async move { e.list_trash().await },
        |ui, list| {
            let hb = ui.global::<HomeBridge>();
            let total: u64 = list.iter().map(|t| t.size).sum();
            hb.set_trash_size(if list.is_empty() { "".into() } else { util::format_bytes(total as f64).into() });
            if list.is_empty() {
                hb.set_trash_open(false);
            }
            hb.set_trash(ModelRc::new(VecModel::from(list.iter().map(trash_row).collect::<Vec<_>>())));
            hb.set_trash_busy("".into());
            hb.set_trash_confirm("".into());
        },
    );
}

/// Run one trash action with the busy marker set; `done` builds the toast.
fn trash_action<T: Send + 'static, Fut>(
    busy: String,
    call: impl FnOnce(espectral_engine::Engine) -> Fut + Send + 'static,
    done: impl FnOnce(T) -> String + Send + 'static,
) where
    Fut: std::future::Future<Output = espectral_engine::EngineResult<T>> + Send + 'static,
{
    let Some(c) = cx() else { return };
    let Some(ui) = c.ui() else { return };
    let hb = ui.global::<HomeBridge>();
    if !hb.get_trash_busy().is_empty() {
        return;
    }
    hb.set_trash_busy(busy.into());
    c.call_with(
        call,
        move |_ui, r| {
            toast::ok(done(r));
            store::refresh_instances();
            refresh_trash();
        },
        |ui, e| {
            ui.global::<HomeBridge>().set_trash_busy("".into());
            toast::engine_error(&e);
            refresh_trash();
        },
    );
}

pub fn init(ui: &AppWindow) {
    let hb = ui.global::<HomeBridge>();
    hb.set_inst_sort(if prefs::get(PREF_SORT).and_then(|v| v.as_i64()) == Some(1) { 1 } else { 0 });

    let w = ui.as_weak();
    hb.on_inst_view_changed(move || {
        let Some(ui) = w.upgrade() else { return };
        prefs::set(PREF_SORT, serde_json::json!(ui.global::<HomeBridge>().get_inst_sort()));
        rebuild(&ui);
    });

    hb.on_toggle_favorite(|name| {
        let Some(c) = cx() else { return };
        let name = name.to_string();
        let on = !store::instances().iter().any(|i| i.name == name && i.favorite);
        let n = name.clone();
        c.call(
            move |e| async move {
                e.patch_instance(&n, InstancePatch { favorite: Some(on), ..Default::default() }).await
            },
            move |_ui, _| {
                store::refresh_instances();
                toast::ok(i18n::tf(if on { "home.favoriteOn" } else { "home.favoriteOff" }, &[("name", &name)]));
            },
        );
    });

    hb.on_trash_restore(|id| {
        let id = id.to_string();
        trash_action(
            id.clone(),
            move |e| async move { e.restore_trashed(&id).await },
            |s| i18n::tf("home.trashRestored", &[("name", &s.name)]),
        );
    });
    hb.on_trash_purge(|id| {
        let id = id.to_string();
        trash_action(
            id.clone(),
            move |e| async move { e.purge_trashed(&id).await },
            |freed| i18n::tf("home.trashPurged", &[("size", &util::format_bytes(freed as f64))]),
        );
    });
    hb.on_trash_empty(|| {
        trash_action(
            "*".to_string(),
            |e| async move { e.empty_trash().await },
            |(_, freed)| i18n::tf("home.trashEmptied", &[("size", &util::format_bytes(freed as f64))]),
        );
    });

    router::on_route(|ui, route: &Route| {
        if route.page == Page::Instances {
            ui.global::<HomeBridge>().set_trash_confirm("".into());
            rebuild(ui);
            refresh_trash();
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    fn row(name: &str, last: &str, favorite: bool) -> InstanceRow {
        InstanceRow {
            name: name.into(),
            loader: "fabric".into(),
            version: "1.21.1".into(),
            last_played_at: last.into(),
            favorite,
            ..Default::default()
        }
    }

    fn names(rows: &[InstanceRow]) -> Vec<&str> {
        rows.iter().map(|r| r.name.as_str()).collect()
    }

    #[test]
    fn favourites_first_then_recent_or_name() {
        let rows = || {
            vec![
                row("beta", "2026-11-01T10:00:00.000Z", false),
                row("Alpha", "", false),
                row("gamma", "2026-11-20T10:00:00.000Z", false),
                row("zeta", "2026-10-01T10:00:00.000Z", true),
                row("delta", "", true),
            ]
        };
        // recent: favourites (played first), then by last played, never played last
        assert_eq!(names(&view(rows().into_iter(), "", false)), ["zeta", "delta", "gamma", "beta", "Alpha"]);
        // name: case-insensitive, favourites still first
        assert_eq!(names(&view(rows().into_iter(), "", true)), ["delta", "zeta", "Alpha", "beta", "gamma"]);
    }

    #[test]
    fn query_matches_name_loader_version_and_modpack() {
        let mut pack = row("Tech", "", false);
        pack.modpack = "All The Mods".into();
        let rows = || vec![row("Survival", "", false), row("Creative", "", false), pack.clone()];
        assert_eq!(names(&view(rows().into_iter(), "  SURV ", false)), ["Survival"]);
        assert_eq!(names(&view(rows().into_iter(), "the mods", false)), ["Tech"]);
        assert_eq!(view(rows().into_iter(), "1.21", false).len(), 3);
        assert_eq!(view(rows().into_iter(), "fabric", false).len(), 3);
        assert!(view(rows().into_iter(), "nothing", false).is_empty());
    }
}
