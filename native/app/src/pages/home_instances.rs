//! OWNER: home-instances agent. Rust side of Home / InstanceHub / PipLogDrawer (ui/pages/home-instances).
//!
//! * `launchlog` — per-launch ring buffers (lib/stores.ts launchLog) feeding
//!   the PiP drawer, the hub console and the capsule telemetry line.
//! * `home` — rail selection, server strip, capsule (launch / stop / account /
//!   AOT chip), dry-run, instance wizard, .mrpack import.
//! * `hub` — InstanceHub data + the actions of its config / servers / mods /
//!   danger tabs.
//! * `shots` — the screenshots tab and its viewer.
//! * `share` — duplicate an instance, export it as a `.mrpack`.
//! * `library` — the instances page: search, sort, favourites, trash.
//!
//! Contract with the shell: `pub fn init(ctx, ui)`.

mod events;
mod home;
mod hub;
mod launchlog;
mod library;
mod share;
mod shots;

use espectral_engine::events::EngineEvent;
use slint::ComponentHandle;

use crate::bridge::{self, Ctx};
use crate::{AppWindow, HomeBridge};

pub fn init(ctx: &Ctx, ui: &AppWindow) {
    launchlog::init(ctx, ui);
    home::init(ctx, ui);
    hub::init(ctx, ui);
    shots::init(ui);
    share::init(ui);
    events::init(ui);
    library::init(ui);

    // AppState lists changed (PipLogDrawer watches them: it is always mounted).
    let w = ui.as_weak();
    ui.global::<HomeBridge>().on_shared_changed(move || {
        let Some(ui) = w.upgrade() else { return };
        home::shared_changed(&ui);
        hub::shared_changed(&ui);
        library::rebuild(&ui);
        events::rebuild(&ui);
        launchlog::launches_changed(&ui);
    });

    // Engine events (UI thread, batched by the bridge pump).
    bridge::on_event(|ui, ev: &EngineEvent| {
        launchlog::on_event(ui, ev);
        home::on_event(ui, ev);
        hub::on_event(ui, ev);
    });
}
