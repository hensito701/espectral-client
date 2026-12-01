//! Desktop notifications for launches that kept the player waiting: "the game
//! is ready" and "the game could not start". A launch that is quick shows
//! nothing — the game window itself is the notification.
//!
//! On by default; `launch.notify` in ui-prefs.json turns it off (Ajustes).

use std::cell::RefCell;
use std::collections::HashMap;
use std::time::{Duration, Instant};

use espectral_engine::events::EngineEvent;

use crate::{i18n, prefs};

/// ui-prefs.json key (bool, default true).
pub const PREF: &str = "launch.notify";
/// Waits shorter than this are not worth a notification.
const MIN_WAIT: Duration = Duration::from_secs(30);

thread_local! {
    /// Instance -> when Play was pressed (UI thread).
    static STARTED: RefCell<HashMap<String, Instant>> = RefCell::new(HashMap::new());
}

pub fn enabled() -> bool {
    prefs::get(PREF).and_then(|v| v.as_bool()).unwrap_or(true)
}

/// Play was pressed for `instance` (UI thread).
pub fn launch_started(instance: &str) {
    STARTED.with(|s| s.borrow_mut().insert(instance.to_string(), Instant::now()));
}

/// The launch of `instance` was refused before it began (UI thread).
pub fn launch_cancelled(instance: &str) {
    STARTED.with(|s| s.borrow_mut().remove(instance));
}

/// What to show for an event of a launch that began `waited` ago, if anything:
/// (title, body) i18n keys.
fn decide(ev: &EngineEvent, waited: Duration) -> Option<(&'static str, &'static str)> {
    if waited < MIN_WAIT {
        return None;
    }
    match ev {
        EngineEvent::LaunchReady(_) => Some(("notify.readyTitle", "notify.readyBody")),
        // It ended before reaching the menu, and not because the player closed it.
        EngineEvent::LaunchExit(x) if x.marker != Some(true) && (x.error.is_some() || x.code != Some(0)) => {
            Some(("notify.failedTitle", "notify.failedBody"))
        }
        _ => None,
    }
}

/// Engine events (UI thread).
pub fn on_event(ev: &EngineEvent) {
    let instance = match ev {
        EngineEvent::LaunchReady(r) => &r.instance,
        EngineEvent::LaunchExit(x) => &x.instance,
        _ => return,
    };
    let Some(started) = STARTED.with(|s| s.borrow_mut().remove(instance)) else { return };
    if !enabled() {
        return;
    }
    if let Some((title, body)) = decide(ev, started.elapsed()) {
        show(i18n::tf(title, &[("name", instance)]), i18n::t(body));
    }
}

/// Show one notification, off the UI thread (the D-Bus call may block).
fn show(title: String, body: String) {
    std::thread::spawn(move || {
        let mut n = notify_rust::Notification::new();
        n.appname("Espectral Client").summary(&title).body(&body);
        #[cfg(not(windows))]
        n.icon("espectral-client");
        if let Err(e) = n.show() {
            tracing::debug!("notification not shown: {e}");
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;
    use espectral_engine::events::{LaunchExitEvent, LaunchReadyEvent};

    fn exit(code: Option<i32>, marker: Option<bool>, error: Option<&str>) -> EngineEvent {
        let x: LaunchExitEvent = serde_json::from_value(serde_json::json!({
            "key": "k", "instance": "i", "account": null, "code": code, "signal": null, "marker": marker,
            "error": error, "menu_ms": null, "played_ms": null, "spawn_ms": null, "boot_ms": null,
        }))
        .unwrap();
        EngineEvent::LaunchExit(x)
    }

    #[test]
    fn only_long_waits_notify_and_only_for_ready_or_a_failed_start() {
        let long = Duration::from_secs(120);
        let ready = EngineEvent::LaunchReady(LaunchReadyEvent { key: "k".into(), instance: "i".into() });
        assert_eq!(decide(&ready, Duration::from_secs(5)), None);
        assert_eq!(decide(&ready, long).map(|d| d.0), Some("notify.readyTitle"));
        // prepare failed (no process), or the game died before the menu
        assert_eq!(decide(&exit(None, None, Some("download failed")), long).map(|d| d.0), Some("notify.failedTitle"));
        assert_eq!(decide(&exit(Some(1), Some(false), None), long).map(|d| d.0), Some("notify.failedTitle"));
        assert_eq!(decide(&exit(Some(1), None, None), Duration::from_secs(3)), None);
        // the game ran and was closed, or crashed after the menu: the player saw it
        assert_eq!(decide(&exit(Some(0), Some(true), None), long), None);
        assert_eq!(decide(&exit(Some(1), Some(true), None), long), None);
        // closed before the menu with a clean exit code
        assert_eq!(decide(&exit(Some(0), Some(false), None), long), None);
    }
}
