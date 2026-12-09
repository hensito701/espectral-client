//! Loopback HTTP listener (NEW — no JS module): the only HTTP the native
//! engine still serves, because external processes call it:
//!
//! - `POST /api/bridge/visible` — the in-game Espectral mod (header
//!   `x-espectral-client: 1` plus the signed-request headers of
//!   [`crate::proof`], body `{ uuids: [...] }`) -> [`crate::bridge::visible`]
//!   for the launch that signed it; the answer carries `x-espectral-proof`;
//! - `POST /api/bridge/cosmetics` — the same signed handshake, body `{}` or
//!   `{ patch: {...} }`: the Cosméticos screen reads the wardrobe of the
//!   launch's own account and applies a `PUT /api/cosmetics` patch through
//!   [`crate::cosmetics::patch_cosmetics`] (all of it signed back);
//! - `GET /api/discord/callback` — Discord's OAuth redirect (registered as
//!   `http://127.0.0.1:4199/api/discord/callback`) -> `Engine::discord_callback`,
//!   answering the completion / error HTML from routes/discord.mjs;
//! - `GET|POST /api/agent/*` and `POST /api/bridge/agent/*` — agent access
//!   (routes/agent.mjs, upstream c22767f): the Bearer-token agent API and the
//!   mod long-poll relay, backed by [`crate::agent`].
//!
//! **Owner: game-launch (agent access).** Status: PORTED.
//!
//! Binds 127.0.0.1 only, port `ESPECTRAL_PORT` or 4199. Keeps the JS guards:
//! the Host header must be `127.0.0.1|localhost[:port]` (DNS-rebinding), and
//! every non-GET needs `x-espectral-client: 1` (CSRF) — including the agent
//! API and the mod relay, which is why the MCP shim sends it. Errors use the
//! JS envelope `{ error: { code, message } }`. Stops on `Engine::cancel_token()`.
//!
//! Agent routes answer 403 `AGENT_DISABLED` while `agent.enabled` is off
//! (before any auth so a disabled engine never confirms a token), then 401
//! `AGENT_AUTH` for a bad Bearer token. `GET /api/agent/proof` lets the MCP
//! shim check it is talking to this engine before it sends the token. The
//! relay authenticates with a MAC made with the per-launch bridge token (never
//! sent) and every authenticated relay answer is signed back (crate::proof).
//!
//! Not served here: the session cookie on the Discord callback (the native UI
//! claims the session via `discord_claim`).

use std::collections::HashMap;
use std::net::SocketAddr;
use std::sync::Mutex;
use std::time::Duration;

use axum::body::Bytes;
use axum::extract::{Query, State};
use axum::http::{header, HeaderMap, HeaderValue, Method, StatusCode, Uri};
use axum::response::{Html, IntoResponse, Response};
use axum::routing::{get, post};
use axum::Router;
use serde_json::{json, Value};

use crate::agent;
use crate::api::identity_discord::DiscordUser;
use crate::engine::Engine;
use crate::error::{EngineError, EngineResult};
use crate::proof;

/// JS DEFAULT_PORT.
pub const DEFAULT_PORT: u16 = 4199;

/// The custom header every state-changing request must carry.
pub const CLIENT_HEADER: &str = "x-espectral-client";

/// `ESPECTRAL_PORT` env or 4199.
pub fn configured_port() -> u16 {
    std::env::var("ESPECTRAL_PORT").ok().and_then(|p| p.parse().ok()).filter(|p| *p > 0).unwrap_or(DEFAULT_PORT)
}

/// Bound listener address (None until started / when the bind failed).
#[derive(Debug, Default)]
pub struct LoopbackState {
    addr: Mutex<Option<SocketAddr>>,
}

/// The address the loopback listener is bound to, if running.
pub fn bound_addr(engine: &Engine) -> Option<SocketAddr> {
    *engine.identity_discord_state().loopback.addr.lock().unwrap_or_else(|p| p.into_inner())
}

/// Test hook: record a listener address without binding (the Discord flow
/// only starts when this engine owns the registered callback port).
#[doc(hidden)]
pub fn set_bound_addr_for_tests(engine: &Engine, addr: Option<SocketAddr>) {
    *engine.identity_discord_state().loopback.addr.lock().unwrap_or_else(|p| p.into_inner()) = addr;
}

/// `http://127.0.0.1:<port>/api/bridge` — the value game-launch passes as
/// `-Despectral.bridge.url` (bound port when running, else the configured one).
pub fn bridge_url(engine: &Engine) -> String {
    let port = bound_addr(engine).map(|a| a.port()).unwrap_or_else(configured_port);
    format!("http://127.0.0.1:{port}/api/bridge")
}

fn host_ok(headers: &HeaderMap) -> bool {
    let Some(h) = headers.get(header::HOST) else { return true };
    let h = h.to_str().unwrap_or("").to_ascii_lowercase();
    if h.is_empty() {
        return true;
    }
    let (name, port) = match h.split_once(':') {
        Some((n, p)) => (n, Some(p)),
        None => (h.as_str(), None),
    };
    (name == "127.0.0.1" || name == "localhost")
        && port.is_none_or(|p| !p.is_empty() && p.bytes().all(|b| b.is_ascii_digit()))
}

fn json_error(status: u16, code: &str, message: &str) -> Response {
    let s = StatusCode::from_u16(status).unwrap_or(StatusCode::INTERNAL_SERVER_ERROR);
    (s, axum::Json(json!({ "error": { "code": code, "message": message } }))).into_response()
}

fn engine_error(e: &EngineError) -> Response {
    let env = e.envelope();
    json_error(env.status, &env.code, &env.message)
}

async fn bridge_visible(
    State(engine): State<Engine>,
    method: Method,
    uri: Uri,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    if let Some(r) = guard(&headers, true) {
        return r;
    }
    let (owner, nonce) = match bridge_owner(&engine, &method, &uri, &headers, &body) {
        Ok(o) => o,
        Err(r) => return *r,
    };
    let parsed: Value = if String::from_utf8_lossy(&body).trim().is_empty() {
        Value::Null
    } else {
        match serde_json::from_slice(&body) {
            Ok(v) => v,
            Err(_) => {
                return prove(json_error(400, "BAD_JSON", "request body is not valid JSON"), &owner, &nonce).await
            }
        }
    };
    // Non-strings keep their slot (the JS slices to 1000 before filtering).
    let uuids: Vec<String> = parsed
        .get("uuids")
        .and_then(Value::as_array)
        .map(|a| a.iter().map(|u| u.as_str().unwrap_or_default().to_string()).collect())
        .unwrap_or_default();
    let reply = axum::Json(crate::bridge::visible(&engine, &owner, &uuids)).into_response();
    prove(reply, &owner, &nonce).await
}

/// `POST /api/bridge/cosmetics` — the in-game Cosméticos screen's wardrobe:
/// `{}` reads the view of the account that owns the launch, `{"patch": {...}}`
/// applies a `PUT /api/cosmetics/:uuid` patch through
/// [`crate::cosmetics::patch_cosmetics`] (same validation and error codes)
/// and answers the resulting view. A launch with no signed-in account is 409
/// `BRIDGE_NO_ACCOUNT`.
async fn bridge_cosmetics(
    State(engine): State<Engine>,
    method: Method,
    uri: Uri,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    if let Some(r) = guard(&headers, true) {
        return r;
    }
    let (owner, nonce) = match bridge_owner(&engine, &method, &uri, &headers, &body) {
        Ok(o) => o,
        Err(r) => return *r,
    };
    let parsed = match parse_body(&body) {
        Ok(v) => v,
        Err(r) => return prove(*r, &owner, &nonce).await,
    };
    let patch = parsed.get("patch").filter(|p| !p.is_null());
    let reply = match crate::cosmetics::bridge_view(&engine, &owner.uuid, patch) {
        Ok(view) => axum::Json(view).into_response(),
        Err(e) => engine_error(&e),
    };
    prove(reply, &owner, &nonce).await
}

/// The launch that signed this bridge request, and its nonce (403
/// BRIDGE_AUTH otherwise). The token itself never travels (crate::proof).
///
/// A 1.7.0 mod (a game still running across the launcher update) sends only
/// the plaintext `x-espectral-bridge` header. It gets 503 instead: its agent
/// relay treated every answer below 500 as success and re-polled with no
/// delay, so a 403 would spin it; on 5xx it backs off.
fn bridge_owner(
    engine: &Engine,
    method: &Method,
    uri: &Uri,
    headers: &HeaderMap,
    body: &[u8],
) -> Result<(crate::bridge::BridgeLaunch, String), Box<Response>> {
    let h = |name: &str| headers.get(name).and_then(|v| v.to_str().ok()).unwrap_or("");
    let nonce = h(proof::NONCE_HEADER);
    let target = uri.path_and_query().map(|p| p.as_str()).unwrap_or_else(|| uri.path());
    crate::bridge::authenticate_request(
        engine,
        h(proof::BRIDGE_ID_HEADER),
        nonce,
        h(proof::MAC_HEADER),
        method.as_str(),
        target,
        body,
    )
    .map(|owner| (owner, nonce.to_string()))
    .ok_or_else(|| {
        if h(proof::BRIDGE_ID_HEADER).is_empty() && headers.contains_key(LEGACY_BRIDGE_HEADER) {
            Box::new(json_error(
                503,
                "BRIDGE_OUTDATED",
                "this game's Espectral mod predates the launcher; restart the game",
            ))
        } else {
            Box::new(json_error(403, "BRIDGE_AUTH", "missing or invalid bridge request signature"))
        }
    })
}

/// The 1.7.0 mod's plaintext token header (see [`bridge_owner`]).
const LEGACY_BRIDGE_HEADER: &str = "x-espectral-bridge";

/// Sign an authenticated bridge answer: `x-espectral-proof` over its exact
/// body, so the mod can tell this engine from anything else on the port.
async fn prove(resp: Response, owner: &crate::bridge::BridgeLaunch, nonce: &str) -> Response {
    let (mut parts, body) = resp.into_parts();
    let bytes = axum::body::to_bytes(body, usize::MAX).await.unwrap_or_default();
    if let Ok(v) = HeaderValue::from_str(&proof::response_proof(&owner.token, nonce, &bytes)) {
        parts.headers.insert(proof::PROOF_HEADER, v);
    }
    Response::from_parts(parts, axum::body::Body::from(bytes))
}

/// HTML escape (routes/discord.mjs `esc`).
pub fn esc(v: &str) -> String {
    v.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;").replace('"', "&quot;")
}

/// The OAuth completion page shown in the system browser.
pub fn render_auth_success_html(user: Option<&DiscordUser>) -> String {
    let safe_name = esc(user.map(|u| u.name.as_str()).filter(|n| !n.is_empty()).unwrap_or("Usuario"));
    let safe_avatar = esc(user.and_then(|u| u.avatar.as_deref()).unwrap_or(""));
    let user_json = serde_json::to_string(&user).unwrap_or_else(|_| "null".into()).replace('<', "\\u003c");
    let avatar_img = if safe_avatar.is_empty() {
        String::new()
    } else {
        format!(r#"<img src="{safe_avatar}" alt="Avatar" class="avatar" />"#)
    };
    format!(
        r#"<!DOCTYPE html>
<html lang="es">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>Espectral — Discord Login</title>
  <style>
    :root {{ --bg: #060a14; --card-bg: rgba(15, 23, 42, 0.88); --blurple: #5865f2; --blurple-glow: rgba(88, 101, 242, 0.35); --text: #e8ecf4; --text-muted: #94a3b8; --border: rgba(88, 101, 242, 0.3); }}
    * {{ box-sizing: border-box; }}
    body {{ margin: 0; padding: 24px; min-height: 100vh; display: flex; align-items: center; justify-content: center; background: var(--bg); color: var(--text); font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif; text-align: center; }}
    .card {{ max-width: 420px; width: 100%; background: var(--card-bg); border: 1px solid var(--border); border-radius: 20px; padding: 40px 32px; box-shadow: 0 20px 50px rgba(0, 0, 0, 0.6), 0 0 30px var(--blurple-glow); backdrop-filter: blur(16px); }}
    .avatar {{ width: 72px; height: 72px; border-radius: 50%; border: 2px solid var(--blurple); box-shadow: 0 0 16px var(--blurple-glow); margin: 0 auto 16px auto; display: block; object-fit: cover; background: #0f172a; }}
    .badge {{ display: inline-flex; align-items: center; gap: 6px; padding: 4px 12px; border-radius: 9999px; background: rgba(88, 101, 242, 0.15); border: 1px solid rgba(88, 101, 242, 0.4); color: #a5b4fc; font-size: 12px; font-weight: 600; margin-bottom: 12px; text-transform: uppercase; letter-spacing: 0.05em; }}
    h1 {{ margin: 0 0 8px 0; font-size: 22px; font-weight: 700; color: #fff; }}
    p {{ margin: 0 0 20px 0; font-size: 14px; color: var(--text-muted); line-height: 1.5; }}
    .hint {{ font-size: 12px; color: #64748b; }}
  </style>
  <script>
    try {{
      if (window.opener) {{
        window.opener.postMessage({{
          type: 'discord-auth-success',
          user: {user_json}
        }}, '*');
      }}
    }} catch (e) {{}}
    setTimeout(function() {{
      try {{ window.close(); }} catch (e) {{}}
    }}, 1400);
  </script>
</head>
<body>
  <div class="card">
    {avatar_img}
    <div class="badge">Identidad Espectral</div>
    <h1>¡Hola, {safe_name}!</h1>
    <p>Tu cuenta de Discord se ha vinculado correctamente con Espectral Client.</p>
    <div class="hint">Ya puedes volver a Espectral Client — la sesión se completará sola.</div>
  </div>
</body>
</html>"#
    )
}

/// The OAuth error page.
pub fn render_auth_error_html(message: &str) -> String {
    format!(
        r#"<!DOCTYPE html>
<html>
<head><meta charset="utf-8"><title>Error de autenticación</title>
<style>body{{background:#060a14;color:#ef4444;font-family:sans-serif;display:flex;align-items:center;justify-content:center;height:100vh;margin:0;text-align:center;}}h2{{margin-bottom:8px;}}p{{color:#94a3b8;}}</style>
</head>
<body><div><h2>Error de vinculación con Discord</h2><p>{}</p></div></body>
</html>"#,
        esc(message)
    )
}

async fn discord_callback(
    State(engine): State<Engine>,
    headers: HeaderMap,
    Query(query): Query<HashMap<String, String>>,
) -> Response {
    if !host_ok(&headers) {
        return json_error(403, "FORBIDDEN", "unexpected Host header");
    }
    let redirect = query.get("redirect").cloned();
    match engine.discord_callback(query).await {
        Ok(outcome) => {
            if matches!(redirect.as_deref(), Some("tauri") | Some("deep")) {
                return (StatusCode::FOUND, [(header::LOCATION, "tauri://localhost/#/")]).into_response();
            }
            Html(render_auth_success_html(outcome.user.as_ref())).into_response()
        }
        Err(e @ EngineError::Api { .. }) => {
            let s = StatusCode::from_u16(e.status()).unwrap_or(StatusCode::BAD_REQUEST);
            (s, Html(render_auth_error_html(&e.to_string()))).into_response()
        }
        Err(e) => engine_error(&e),
    }
}

// ---------------------------------------------------------------------------
// Agent access (routes/agent.mjs)
// ---------------------------------------------------------------------------

/// Host + CSRF guards shared by every route (JS `makeRequestHandler`):
/// `non_get` mirrors `typeof method !== 'GET'` — the agent API and the relay
/// carry `x-espectral-client: 1` too.
fn guard(headers: &HeaderMap, non_get: bool) -> Option<Response> {
    if !host_ok(headers) {
        return Some(json_error(403, "FORBIDDEN", "unexpected Host header"));
    }
    if non_get && headers.get(CLIENT_HEADER).and_then(|v| v.to_str().ok()) != Some("1") {
        return Some(json_error(403, "FORBIDDEN", "missing x-espectral-client header"));
    }
    None
}

/// JS `readJsonBody`: empty/blank -> null, malformed -> 400 BAD_JSON.
fn parse_body(body: &Bytes) -> Result<Value, Box<Response>> {
    let text = String::from_utf8_lossy(body);
    if text.trim().is_empty() {
        return Ok(Value::Null);
    }
    serde_json::from_str(&text).map_err(|_| Box::new(json_error(400, "BAD_JSON", "request body is not valid JSON")))
}

fn bad_request(message: &str) -> Response {
    json_error(400, "BAD_REQUEST", message)
}

fn string_field(body: &Value, key: &str) -> String {
    body.get(key).and_then(Value::as_str).unwrap_or("").to_string()
}

fn agent_auth(engine: &Engine, headers: &HeaderMap) -> EngineResult<()> {
    let header = headers.get(header::AUTHORIZATION).and_then(|v| v.to_str().ok());
    agent::authenticate(engine.config(), engine.paths().data_dir(), header)
}

/// 403 AGENT_DISABLED while agent access is off (JS `requireEnabled`).
fn require_enabled(engine: &Engine) -> EngineResult<()> {
    if !agent::agent_config(engine.config()).enabled {
        return Err(agent::disabled_error());
    }
    Ok(())
}

/// The `/api/launches` row for a key, or the registry entry when the buffer
/// was already pruned (an adopted agent game outlives its log ring). 404
/// NO_LAUNCH when neither knows the key.
async fn require_launch(engine: &Engine, key: &str) -> EngineResult<crate::types::LaunchHandle> {
    if key.is_empty() {
        return Err(EngineError::bad_request("BAD_REQUEST", "key is required"));
    }
    let rows = engine.list_launches().await?.launches;
    if let Some(row) = rows.into_iter().find(|r| r.key == key) {
        return Ok(row);
    }
    if let Some(entry) = agent::get_launch(engine.agent_state(), key) {
        return Ok(crate::types::LaunchHandle {
            key: key.to_string(),
            instance: entry.instance().to_string(),
            version: String::new(),
            account: None,
            running: entry.is_running(),
            agent: true,
            started_at: 0,
            menu_at: None,
            ended_at: None,
        });
    }
    Err(EngineError::not_found("NO_LAUNCH", format!("unknown launch key: {key}")))
}

/// Wait for the mod's state to satisfy `want` ('title' → phase title/in_world,
/// 'in_world' → phase in_world). Polls the registry: the mod reports over HTTP,
/// so there is no in-process event to subscribe to.
async fn wait_for_state(engine: &Engine, key: &str, want: &str, timeout: Duration) -> EngineResult<agent::AgentReport> {
    let deadline = tokio::time::Instant::now() + timeout;
    let wanted: &[&str] = if want == "in_world" { &["in_world"] } else { &["title", "in_world"] };
    loop {
        let Some(entry) = agent::get_launch(engine.agent_state(), key) else {
            return Err(EngineError::api(502, "GAME_GONE", "the game exited before reaching the requested state"));
        };
        let state = agent::state_of(&entry);
        if let Some(s) = state.as_ref().filter(|s| s.phase.as_deref().is_some_and(|p| wanted.contains(&p))) {
            return Ok(s.clone());
        }
        if tokio::time::Instant::now() >= deadline {
            let last = state.as_ref().and_then(|s| s.phase.clone()).unwrap_or_else(|| "none".into());
            return Err(EngineError::api(
                504,
                "AGENT_TIMEOUT",
                format!("game did not reach '{want}' within {} s (last phase: {last})", timeout.as_secs()),
            ));
        }
        tokio::time::sleep(Duration::from_millis(250)).await;
    }
}

/// `Number(v)` clamped, falling back to `default` when non-finite/≤0
/// (JS `Number(b.timeout_s ?? 180)` + the `isFinite` check).
fn timeout_s(body: &Value, default: f64) -> f64 {
    let n = match body.get("timeout_s") {
        None | Some(Value::Null) => default,
        v => agent::js_number(v),
    };
    if !n.is_finite() || n <= 0.0 {
        default
    } else {
        n
    }
}

async fn agent_instances(State(engine): State<Engine>, headers: HeaderMap) -> Response {
    if let Some(r) = guard(&headers, false) {
        return r;
    }
    if let Err(e) = agent_auth(&engine, &headers) {
        return engine_error(&e);
    }
    let list = match crate::instances::list_instances(&engine).await {
        Ok(l) => l,
        Err(e) => return engine_error(&e),
    };
    let instances: Vec<Value> = list
        .into_iter()
        .map(|inst| {
            json!({
                "name": inst.name,
                "version": inst.version,
                "loader": inst.loader.as_str(),
                "capture_tools": inst.capture_tools,
                "running": engine.active_instances().contains(&inst.name),
            })
        })
        .collect();
    axum::Json(json!({ "instances": instances })).into_response()
}

async fn agent_launches(State(engine): State<Engine>, headers: HeaderMap) -> Response {
    if let Some(r) = guard(&headers, false) {
        return r;
    }
    if let Err(e) = agent_auth(&engine, &headers) {
        return engine_error(&e);
    }
    let rows = match engine.list_launches().await {
        Ok(r) => r.launches,
        Err(e) => return engine_error(&e),
    };
    let out: Vec<Value> = rows
        .into_iter()
        .map(|row| {
            let state = agent::get_launch(engine.agent_state(), &row.key).and_then(|e| agent::state_of(&e));
            json!({
                "key": row.key,
                "instance": row.instance,
                "running": row.running,
                "agent": row.agent,
                "state": state,
            })
        })
        .collect();
    axum::Json(json!({ "launches": out })).into_response()
}

async fn agent_launch(State(engine): State<Engine>, headers: HeaderMap, body: Bytes) -> Response {
    if let Some(r) = guard(&headers, true) {
        return r;
    }
    if let Err(e) = agent_auth(&engine, &headers) {
        return engine_error(&e);
    }
    let parsed = match parse_body(&body) {
        Ok(v) => v,
        Err(r) => return *r,
    };
    let name = string_field(&parsed, "instance");
    if name.is_empty() {
        return bad_request("instance is required");
    }
    // Validate before the launch facade creates a buffer (the facade
    // re-validates with the same codes; this keeps the 400 ordering obvious).
    if let Err(e) = agent::normalize_launch_options(&parsed, true) {
        return engine_error(&e);
    }
    let wait_for = match parsed.get("wait_for") {
        None | Some(Value::Null) => None,
        Some(Value::String(s)) if s == "title" || s == "in_world" => Some(s.clone()),
        _ => return bad_request("wait_for must be 'title' or 'in_world'"),
    };
    let timeout = timeout_s(&parsed, 180.0).clamp(5.0, 600.0);

    // `account` is validated by startLaunch in the JS too: a non-string (or an
    // empty one) is a 400, not a silently ignored override.
    let account = match parsed.get("account") {
        None | Some(Value::Null) => None,
        Some(Value::String(s)) if !s.is_empty() => Some(s.clone()),
        Some(_) => return engine_error(&EngineError::bad_request("BAD_ACCOUNT", "account must be a non-empty string")),
    };
    let req = crate::api::game_launch::LaunchRequest {
        agent: true,
        account,
        join: parsed.get("join").cloned().filter(|v| !v.is_null()),
        window: parsed.get("window").cloned().filter(|v| !v.is_null()),
        ..Default::default()
    };
    let reply = match engine.launch_instance(&name, req).await {
        Ok(crate::api::game_launch::LaunchOutcome::Started(r)) => r,
        Ok(crate::api::game_launch::LaunchOutcome::DryRun(_)) => {
            return engine_error(&EngineError::other("unexpected dry-run reply"))
        }
        Err(e) => return engine_error(&e),
    };
    if let Some(want) = wait_for {
        return match wait_for_state(&engine, &reply.key, &want, Duration::from_secs_f64(timeout)).await {
            Ok(state) => axum::Json(json!({ "key": reply.key, "state": state })).into_response(),
            Err(e) => engine_error(&e),
        };
    }
    let state = agent::get_launch(engine.agent_state(), &reply.key).and_then(|e| agent::state_of(&e));
    axum::Json(json!({ "key": reply.key, "state": state })).into_response()
}

async fn agent_stop(State(engine): State<Engine>, headers: HeaderMap, body: Bytes) -> Response {
    if let Some(r) = guard(&headers, true) {
        return r;
    }
    if let Err(e) = agent_auth(&engine, &headers) {
        return engine_error(&e);
    }
    let parsed = match parse_body(&body) {
        Ok(v) => v,
        Err(r) => return *r,
    };
    let key = string_field(&parsed, "key");
    if key.is_empty() {
        return bad_request("key is required");
    }
    let row = match require_launch(&engine, &key).await {
        Ok(r) => r,
        Err(e) => return engine_error(&e),
    };
    // A key addresses ONE launch: once it has exited, the same instance may
    // already have been relaunched under a new key — stopping by the old key
    // must not kill the new game.
    if !row.running {
        return axum::Json(json!({ "ok": true, "already_stopped": true })).into_response();
    }
    match engine.stop_instance(&row.instance).await {
        Ok(_) => axum::Json(json!({ "ok": true })).into_response(),
        Err(e) => engine_error(&e),
    }
}

async fn agent_state_route(
    State(engine): State<Engine>,
    headers: HeaderMap,
    Query(query): Query<HashMap<String, String>>,
) -> Response {
    if let Some(r) = guard(&headers, false) {
        return r;
    }
    if let Err(e) = agent_auth(&engine, &headers) {
        return engine_error(&e);
    }
    let key = query.get("key").cloned().unwrap_or_default();
    let row = match require_launch(&engine, &key).await {
        Ok(r) => r,
        Err(e) => return engine_error(&e),
    };
    let state = agent::get_launch(engine.agent_state(), &key).and_then(|e| agent::state_of(&e));
    axum::Json(json!({ "key": key, "instance": row.instance, "running": row.running, "state": state })).into_response()
}

async fn agent_logs(
    State(engine): State<Engine>,
    headers: HeaderMap,
    Query(query): Query<HashMap<String, String>>,
) -> Response {
    if let Some(r) = guard(&headers, false) {
        return r;
    }
    if let Err(e) = agent_auth(&engine, &headers) {
        return engine_error(&e);
    }
    let key = query.get("key").cloned().unwrap_or_default();
    let row = match require_launch(&engine, &key).await {
        Ok(r) => r,
        Err(e) => return engine_error(&e),
    };
    // `Number(cursor)` then `Number.isInteger(cursor) && cursor >= 0`.
    let cursor = match query.get("cursor").filter(|c| !c.trim().is_empty()) {
        Some(raw) => match raw.trim().parse::<f64>() {
            Ok(n) if n.is_finite() && n.fract() == 0.0 && n >= 0.0 => n as u64,
            _ => 0,
        },
        None => 0,
    };
    let Some(view) = engine.launch_log(&key, cursor).await.ok() else {
        // A pruned buffer: answer the empty view, not an error (JS bufferView).
        return axum::Json(json!({ "lines": [], "cursor": cursor, "running": row.running })).into_response();
    };
    // The registry row is the authority on whether the game is still up: an
    // adopted agent game outlives its log ring, and the agent must not read
    // "exited" while /api/agent/state says it is running.
    let running = view.running || row.running;
    axum::Json(json!({ "lines": view.lines, "cursor": view.cursor, "running": running })).into_response()
}

async fn agent_call(State(engine): State<Engine>, headers: HeaderMap, body: Bytes) -> Response {
    if let Some(r) = guard(&headers, true) {
        return r;
    }
    if let Err(e) = agent_auth(&engine, &headers) {
        return engine_error(&e);
    }
    let parsed = match parse_body(&body) {
        Ok(v) => v,
        Err(r) => return *r,
    };
    let key = string_field(&parsed, "key");
    if key.is_empty() {
        return bad_request("key is required");
    }
    let st = engine.agent_state();
    let Some(entry) = agent::get_launch(st, &key) else {
        return engine_error(&EngineError::not_found("NO_LAUNCH", format!("unknown launch key: {key}")));
    };
    if !entry.is_agent() {
        return engine_error(&EngineError::api(
            409,
            "NOT_AGENT_LAUNCH",
            "this launch was not started with agent: true",
        ));
    }
    if !entry.is_running() {
        return engine_error(&EngineError::api(502, "GAME_GONE", "the game is no longer running"));
    }
    // Floor as well as ceiling: a sub-second timeout_s would abort a call
    // before the mod could answer (callTool clamps to >=1 s; keep both in sync).
    let secs = timeout_s(&parsed, agent::CALL_TIMEOUT_S as f64).clamp(1.0, agent::MAX_CALL_TIMEOUT_S as f64);
    let tool = string_field(&parsed, "tool");
    let args = parsed.get("args");
    let pending = match agent::call_tool(st, &key, &tool, args, (secs * 1000.0).round() as u64) {
        Ok(p) => p,
        Err(e) => return engine_error(&e),
    };
    match pending.wait().await {
        Ok(data) => {
            let data = agent::rewrite_file_results(&data, entry.game_dir().as_deref());
            axum::Json(json!({ "ok": true, "data": data })).into_response()
        }
        Err(e) => engine_error(&e),
    }
}

/// Agent-API peer proof for the MCP shim: `hmac(agent_token, "agent-proof\n" +
/// nonce)`. Gated like every agent route (Host, enabled); needs no bearer —
/// the shim calls it precisely so it never sends the bearer to an impostor.
async fn agent_proof(
    State(engine): State<Engine>,
    headers: HeaderMap,
    Query(query): Query<HashMap<String, String>>,
) -> Response {
    if let Some(r) = guard(&headers, false) {
        return r;
    }
    if let Err(e) = require_enabled(&engine) {
        return engine_error(&e);
    }
    let nonce = query.get("nonce").map(String::as_str).unwrap_or("");
    if !proof::is_nonce(nonce) {
        return bad_request("nonce must be 32 lowercase hex characters");
    }
    let Some(token) = agent::read_token(engine.paths().data_dir()) else {
        return json_error(401, "AGENT_AUTH", "no agent token exists yet");
    };
    axum::Json(json!({ "proof": proof::agent_proof(&token, nonce) })).into_response()
}

async fn bridge_agent_poll(
    State(engine): State<Engine>,
    method: Method,
    uri: Uri,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    if let Some(r) = guard(&headers, true) {
        return r;
    }
    let (owner, nonce) = match bridge_owner(&engine, &method, &uri, &headers, &body) {
        Ok(o) => o,
        Err(r) => return *r,
    };
    prove(relay_poll(&engine, &owner, &body).await, &owner, &nonce).await
}

async fn relay_poll(engine: &Engine, owner: &crate::bridge::BridgeLaunch, body: &Bytes) -> Response {
    if let Err(e) = require_enabled(engine) {
        return engine_error(&e);
    }
    let parsed = match parse_body(body) {
        Ok(v) => v,
        Err(r) => return *r,
    };
    let key = parsed.get("key").and_then(Value::as_str).filter(|k| !k.is_empty());
    let entry = match agent::launch_for_bridge(engine.agent_state(), Some(owner), key) {
        Ok(e) => e,
        Err(e) => return engine_error(&e),
    };
    // A parked poll is released when the client hangs up: axum drops the
    // handler future, which drops `await_commands`' guard and puts any
    // handed-over batch back in the queue (never swallowed).
    let commands = agent::await_commands(&entry, Duration::from_millis(agent::POLL_TIMEOUT_MS)).await;
    axum::Json(json!({ "commands": commands, "policy": agent::policy(engine.config()) })).into_response()
}

async fn bridge_agent_result(
    State(engine): State<Engine>,
    method: Method,
    uri: Uri,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    if let Some(r) = guard(&headers, true) {
        return r;
    }
    let (owner, nonce) = match bridge_owner(&engine, &method, &uri, &headers, &body) {
        Ok(o) => o,
        Err(r) => return *r,
    };
    prove(relay_result(&engine, &owner, &body), &owner, &nonce).await
}

fn relay_result(engine: &Engine, owner: &crate::bridge::BridgeLaunch, body: &Bytes) -> Response {
    if let Err(e) = require_enabled(engine) {
        return engine_error(&e);
    }
    let parsed = match parse_body(body) {
        Ok(v) => v,
        Err(r) => return *r,
    };
    let key = parsed.get("key").and_then(Value::as_str).filter(|k| !k.is_empty());
    let entry = match agent::launch_for_bridge(engine.agent_state(), Some(owner), key) {
        Ok(e) => e,
        Err(e) => return engine_error(&e),
    };
    let id = string_field(&parsed, "id");
    if id.is_empty() {
        return bad_request("id is required");
    }
    let accepted = agent::complete_command(
        &entry,
        &id,
        parsed.get("ok") == Some(&Value::Bool(true)),
        parsed.get("data"),
        parsed.get("error"),
    );
    axum::Json(json!({ "ok": true, "accepted": accepted })).into_response()
}

async fn bridge_agent_state(
    State(engine): State<Engine>,
    method: Method,
    uri: Uri,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    if let Some(r) = guard(&headers, true) {
        return r;
    }
    let (owner, nonce) = match bridge_owner(&engine, &method, &uri, &headers, &body) {
        Ok(o) => o,
        Err(r) => return *r,
    };
    prove(relay_state(&engine, &owner, &body), &owner, &nonce).await
}

fn relay_state(engine: &Engine, owner: &crate::bridge::BridgeLaunch, body: &Bytes) -> Response {
    if let Err(e) = require_enabled(engine) {
        return engine_error(&e);
    }
    let parsed = match parse_body(body) {
        Ok(v) => v,
        Err(r) => return *r,
    };
    let key = parsed.get("key").and_then(Value::as_str).filter(|k| !k.is_empty());
    let entry = match agent::launch_for_bridge(engine.agent_state(), Some(owner), key) {
        Ok(e) => e,
        Err(e) => return engine_error(&e),
    };
    let state = agent::set_state(&entry, &parsed);
    engine.emit(crate::events::EngineEvent::AgentState(crate::events::AgentStateEvent {
        key: entry.key().to_string(),
        instance: entry.instance().to_string(),
        phase: state.phase.clone(),
        screen: state.screen.clone(),
        server: state.server.clone(),
        world: state.world.clone(),
        context: state.context.clone(),
        paused: state.paused,
        recording: state.recording,
        updated_at: state.updated_at.unwrap_or_default(),
    }));
    axum::Json(json!({ "ok": true })).into_response()
}

// ---------------------------------------------------------------------------
// Local singleplayer server bridge (/api/bridge/local-server/*)
// ---------------------------------------------------------------------------

async fn resolve_launch_mc_version(engine: &Engine, owner: &crate::bridge::BridgeLaunch, body: &Value) -> String {
    if let Ok(inst) = crate::instances::get_instance(engine, &owner.instance).await {
        if !inst.version.trim().is_empty() {
            return inst.version;
        }
    }
    body.get("mc_version").and_then(Value::as_str).unwrap_or("").trim().to_string()
}

async fn bridge_local_server_status(
    State(engine): State<Engine>,
    method: Method,
    uri: Uri,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    if let Some(r) = guard(&headers, true) {
        return r;
    }
    let (owner, nonce) = match bridge_owner(&engine, &method, &uri, &headers, &body) {
        Ok(o) => o,
        Err(r) => return *r,
    };
    let parsed = match parse_body(&body) {
        Ok(v) => v,
        Err(r) => return prove(*r, &owner, &nonce).await,
    };
    let mc_version = resolve_launch_mc_version(&engine, &owner, &parsed).await;
    let check_updates = parsed.get("check_updates").and_then(Value::as_bool).unwrap_or(true);
    let status = crate::local_server::status_for_launch(&engine, &owner.instance, &mc_version, check_updates).await;
    prove(axum::Json(status).into_response(), &owner, &nonce).await
}

async fn bridge_local_server_eula(
    State(engine): State<Engine>,
    method: Method,
    uri: Uri,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    if let Some(r) = guard(&headers, true) {
        return r;
    }
    let (owner, nonce) = match bridge_owner(&engine, &method, &uri, &headers, &body) {
        Ok(o) => o,
        Err(r) => return *r,
    };
    let parsed = match parse_body(&body) {
        Ok(v) => v,
        Err(r) => return prove(*r, &owner, &nonce).await,
    };
    if parsed.get("accept") != Some(&Value::Bool(true)) {
        return prove(bad_request("accept: true is required"), &owner, &nonce).await;
    }
    let reply = match crate::local_server::accept_eula(&engine) {
        Ok(()) => axum::Json(json!({ "ok": true })).into_response(),
        Err(e) => engine_error(&e),
    };
    prove(reply, &owner, &nonce).await
}

async fn bridge_local_server_start(
    State(engine): State<Engine>,
    method: Method,
    uri: Uri,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    if let Some(r) = guard(&headers, true) {
        return r;
    }
    let (owner, nonce) = match bridge_owner(&engine, &method, &uri, &headers, &body) {
        Ok(o) => o,
        Err(r) => return *r,
    };
    let parsed = match parse_body(&body) {
        Ok(v) => v,
        Err(r) => return prove(*r, &owner, &nonce).await,
    };
    let Some(backend) = parsed.get("backend").and_then(Value::as_str).and_then(crate::local_server::BackendId::parse)
    else {
        return prove(bad_request("backend must be 'beichenmc' or 'calcite'"), &owner, &nonce).await;
    };
    let world_id = string_field(&parsed, "world_id");
    let mc_version = resolve_launch_mc_version(&engine, &owner, &parsed).await;
    if mc_version.is_empty() {
        return prove(bad_request("could not determine Minecraft version for launch"), &owner, &nonce).await;
    }

    // Resolve authoritative account info from config when owner.uuid matches a stored account.
    let accounts = engine.config().accounts();
    let matched_acc = if !owner.uuid.is_empty() {
        accounts.iter().find(|a| crate::identity::normalize_uuid(&a.uuid).as_deref() == Some(owner.uuid.as_str()))
    } else {
        None
    };
    let (player_name, account_uuid, is_microsoft_account) = match matched_acc {
        Some(acc) => (acc.username.clone(), Some(acc.uuid.clone()).filter(|u| !u.is_empty()), acc.microsoft.is_some()),
        None => {
            let fallback_name = parsed
                .get("player_name")
                .and_then(Value::as_str)
                .filter(|s| !s.trim().is_empty())
                .unwrap_or("Player")
                .to_string();
            let fallback_uuid = parsed
                .get("player_uuid")
                .and_then(Value::as_str)
                .filter(|s| !s.trim().is_empty())
                .map(str::to_string)
                .or_else(|| (!owner.uuid.is_empty()).then(|| owner.uuid.clone()));
            let is_msa = parsed.get("online_mode").and_then(Value::as_bool).unwrap_or(false) && fallback_uuid.is_some();
            (fallback_name, fallback_uuid, is_msa)
        }
    };

    let req = crate::local_server::StartRequest {
        instance: owner.instance.clone(),
        game_dir: owner.game_dir.clone(),
        mc_version,
        backend,
        world_id,
        player_name,
        account_uuid,
        is_microsoft_account,
        render_distance: parsed.get("render_distance").and_then(Value::as_i64).map(|v| v as i32),
        simulation_distance: parsed.get("simulation_distance").and_then(Value::as_i64).map(|v| v as i32),
        accept_eula: parsed.get("accept_eula") == Some(&Value::Bool(true)),
        game_pid: engine.game_launch_state().running_pid(&owner.instance),
    };
    let reply = match crate::local_server::start_job(&engine, req).await {
        Ok(job_id) => axum::Json(json!({ "job_id": job_id })).into_response(),
        Err(e) => engine_error(&e),
    };
    prove(reply, &owner, &nonce).await
}

async fn bridge_local_server_poll(
    State(engine): State<Engine>,
    method: Method,
    uri: Uri,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    if let Some(r) = guard(&headers, true) {
        return r;
    }
    let (owner, nonce) = match bridge_owner(&engine, &method, &uri, &headers, &body) {
        Ok(o) => o,
        Err(r) => return *r,
    };
    let parsed = match parse_body(&body) {
        Ok(v) => v,
        Err(r) => return prove(*r, &owner, &nonce).await,
    };
    let job_id = string_field(&parsed, "job_id");
    if job_id.is_empty() {
        return prove(bad_request("job_id is required"), &owner, &nonce).await;
    }
    let reply = match crate::local_server::poll_job(&engine, &job_id) {
        Ok(snap) => axum::Json(snap).into_response(),
        Err(e) => engine_error(&e),
    };
    prove(reply, &owner, &nonce).await
}

async fn bridge_local_server_cancel(
    State(engine): State<Engine>,
    method: Method,
    uri: Uri,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    if let Some(r) = guard(&headers, true) {
        return r;
    }
    let (owner, nonce) = match bridge_owner(&engine, &method, &uri, &headers, &body) {
        Ok(o) => o,
        Err(r) => return *r,
    };
    let parsed = match parse_body(&body) {
        Ok(v) => v,
        Err(r) => return prove(*r, &owner, &nonce).await,
    };
    let job_id = string_field(&parsed, "job_id");
    let reply = match crate::local_server::cancel_job(&engine, &job_id, &owner.instance).await {
        Ok(()) => axum::Json(json!({ "ok": true })).into_response(),
        Err(e) => engine_error(&e),
    };
    prove(reply, &owner, &nonce).await
}

async fn bridge_local_server_pause(
    State(engine): State<Engine>,
    method: Method,
    uri: Uri,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    if let Some(r) = guard(&headers, true) {
        return r;
    }
    let (owner, nonce) = match bridge_owner(&engine, &method, &uri, &headers, &body) {
        Ok(o) => o,
        Err(r) => return *r,
    };
    let parsed = match parse_body(&body) {
        Ok(v) => v,
        Err(r) => return prove(*r, &owner, &nonce).await,
    };
    let paused = parsed.get("paused") == Some(&Value::Bool(true));
    let reply = match crate::local_server::set_paused(&engine, &owner.instance, paused).await {
        Ok(applied) => axum::Json(json!({ "ok": true, "applied": applied, "paused": paused })).into_response(),
        Err(e) => engine_error(&e),
    };
    prove(reply, &owner, &nonce).await
}

async fn bridge_local_server_stop(
    State(engine): State<Engine>,
    method: Method,
    uri: Uri,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    if let Some(r) = guard(&headers, true) {
        return r;
    }
    let (owner, nonce) = match bridge_owner(&engine, &method, &uri, &headers, &body) {
        Ok(o) => o,
        Err(r) => return *r,
    };
    let reply = match crate::local_server::stop_for_instance(&engine, &owner.instance).await {
        Ok(r) => axum::Json(r).into_response(),
        Err(e) => engine_error(&e),
    };
    prove(reply, &owner, &nonce).await
}

async fn not_found(headers: HeaderMap) -> Response {
    if !host_ok(&headers) {
        return json_error(403, "FORBIDDEN", "unexpected Host header");
    }
    json_error(404, "NOT_FOUND", "no such route")
}

/// The loopback router (exposed for tests).
pub fn router(engine: Engine) -> Router {
    Router::new()
        .route("/api/bridge/visible", post(bridge_visible))
        .route("/api/bridge/cosmetics", post(bridge_cosmetics))
        .route("/api/discord/callback", get(discord_callback))
        // routes/agent.mjs — agent API (Bearer token) + the mod relay
        // (per-launch bridge token).
        .route("/api/agent/proof", get(agent_proof))
        .route("/api/agent/instances", get(agent_instances))
        .route("/api/agent/launches", get(agent_launches))
        .route("/api/agent/launch", post(agent_launch))
        .route("/api/agent/stop", post(agent_stop))
        .route("/api/agent/state", get(agent_state_route))
        .route("/api/agent/logs", get(agent_logs))
        .route("/api/agent/call", post(agent_call))
        .route("/api/bridge/agent/poll", post(bridge_agent_poll))
        .route("/api/bridge/agent/result", post(bridge_agent_result))
        .route("/api/bridge/agent/state", post(bridge_agent_state))
        // Local singleplayer server hosting (BeichenMC / Calcite)
        .route("/api/bridge/local-server/status", post(bridge_local_server_status))
        .route("/api/bridge/local-server/eula", post(bridge_local_server_eula))
        .route("/api/bridge/local-server/start", post(bridge_local_server_start))
        .route("/api/bridge/local-server/poll", post(bridge_local_server_poll))
        .route("/api/bridge/local-server/cancel", post(bridge_local_server_cancel))
        .route("/api/bridge/local-server/pause", post(bridge_local_server_pause))
        .route("/api/bridge/local-server/stop", post(bridge_local_server_stop))
        .fallback(not_found)
        .with_state(engine)
}

/// Bind 127.0.0.1:`port` (0 = ephemeral) and serve until engine shutdown.
pub async fn start(engine: &Engine, port: u16) -> EngineResult<SocketAddr> {
    let listener = tokio::net::TcpListener::bind(("127.0.0.1", port))
        .await
        .map_err(|e| EngineError::other(format!("[loopback] could not bind 127.0.0.1:{port}: {e}")))?;
    let addr = listener.local_addr()?;
    *engine.identity_discord_state().loopback.addr.lock().unwrap_or_else(|p| p.into_inner()) = Some(addr);
    let app = router(engine.clone());
    let cancel = engine.cancel_token().clone();
    tokio::spawn(async move {
        let r = axum::serve(listener, app).with_graceful_shutdown(async move { cancel.cancelled().await }).await;
        if let Err(e) = r {
            tracing::warn!("[loopback] server stopped: {e}");
        }
    });
    tracing::info!("[loopback] listening on http://{addr}");
    Ok(addr)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::test_support::temp_engine;

    fn no_proxy() -> reqwest::Client {
        reqwest::Client::builder().no_proxy().build().unwrap()
    }

    async fn post_raw(
        addr: SocketAddr,
        path: &str,
        headers: &[(&str, String)],
        body: &str,
    ) -> (u16, Option<String>, Vec<u8>) {
        let mut req = no_proxy().post(format!("http://{addr}{path}")).body(body.to_string());
        for (k, v) in headers {
            req = req.header(*k, v.as_str());
        }
        let res = req.send().await.unwrap();
        let status = res.status().as_u16();
        let proof = res.headers().get(proof::PROOF_HEADER).and_then(|v| v.to_str().ok()).map(str::to_string);
        (status, proof, res.bytes().await.unwrap().to_vec())
    }

    fn code(body: &[u8]) -> Option<String> {
        serde_json::from_slice::<Value>(body).ok()?["error"]["code"].as_str().map(str::to_string)
    }

    #[tokio::test]
    async fn bridge_route_guards_and_answers() {
        use crate::test_support::{bridge_headers, bridge_proof_ok};
        let (d, e) = temp_engine();
        let addr = start(&e, 0).await.unwrap();
        assert_eq!(bound_addr(&e), Some(addr));
        assert_eq!(bridge_url(&e), format!("http://127.0.0.1:{}/api/bridge", addr.port()));
        let token = crate::bridge::mint_token();
        crate::bridge::attach(&e, "inst", Some("11111111111111111111111111111111"), d.path().into(), &token);
        let path = "/api/bridge/visible";

        // Missing x-espectral-client beats bridge auth.
        let (mut h, _) = bridge_headers(&token, path, "{}");
        h.retain(|(k, _)| *k != "x-espectral-client");
        let (s, _, b) = post_raw(addr, path, &h, "{}").await;
        assert_eq!((s, code(&b).as_deref()), (403, Some("FORBIDDEN")));
        // The old bearer header (token on the wire) is not accepted any more;
        // it gets 503 so a 1.7.0 agent relay backs off instead of spinning.
        let bearer = [("x-espectral-client", "1".to_string()), ("x-espectral-bridge", token.clone())];
        let (s, proof, b) = post_raw(addr, path, &bearer, "{}").await;
        assert_eq!((s, code(&b).as_deref(), proof), (503, Some("BRIDGE_OUTDATED"), None));
        // A signature over a different body (or by another token) is refused.
        let (h, _) = bridge_headers(&token, path, r#"{"uuids":[]}"#);
        let (s, _, b) = post_raw(addr, path, &h, r#"{"uuids":["x"]}"#).await;
        assert_eq!((s, code(&b).as_deref()), (403, Some("BRIDGE_AUTH")));
        let (h, _) = bridge_headers(&crate::bridge::mint_token(), path, "{}");
        assert_eq!(post_raw(addr, path, &h, "{}").await.0, 403);
        // Bad JSON from an authenticated mod: signed error answer.
        let (h, nonce) = bridge_headers(&token, path, "{nope");
        let (s, proof, b) = post_raw(addr, path, &h, "{nope").await;
        assert_eq!((s, code(&b).as_deref()), (400, Some("BAD_JSON")));
        assert!(bridge_proof_ok(&token, &nonce, proof.as_deref(), &b));
        // Foreign Host header (DNS rebinding).
        let (mut h, _) = bridge_headers(&token, path, "{}");
        h.push(("host", "evil.example".into()));
        assert_eq!(post_raw(addr, path, &h, "{}").await.0, 403);

        crate::bridge::seed_cache(
            &e,
            "22222222222222222222222222222222",
            crate::bridge::CacheEntry {
                grant: Some("g".into()),
                loadout: None,
                absent: false,
                expires_at: crate::platform::now_ms() + 60_000,
            },
        );
        let body = r#"{"uuids":["22222222222222222222222222222222", 5]}"#;
        let (h, nonce) = bridge_headers(&token, path, body);
        let (s, proof, b) = post_raw(addr, path, &h, body).await;
        assert_eq!(s, 200);
        assert_eq!(
            serde_json::from_slice::<Value>(&b).unwrap(),
            json!({ "players": [{ "uuid": "22222222222222222222222222222222", "grant": "g", "loadout": null }] })
        );
        // The answer is signed for this request's nonce and exact body.
        assert!(bridge_proof_ok(&token, &nonce, proof.as_deref(), &b));
        assert!(!bridge_proof_ok(&token, &proof::mint_nonce(), proof.as_deref(), &b));
        e.shutdown().await;
    }

    #[tokio::test]
    async fn bridge_cosmetics_reads_and_patches_the_launch_account() {
        use crate::test_support::{bridge_headers, bridge_proof_ok};
        let (d, e) = temp_engine();
        let addr = start(&e, 0).await.unwrap();
        let uuid = "11111111111111111111111111111111";
        let token = crate::bridge::mint_token();
        crate::bridge::attach(&e, "inst", Some(uuid), d.path().into(), &token);
        let path = "/api/bridge/cosmetics";

        // An unsigned request is refused before anything is read.
        let (s, _, b) = post_raw(addr, path, &[("x-espectral-client", "1".to_string())], "{}").await;
        assert_eq!((s, code(&b).as_deref()), (403, Some("BRIDGE_AUTH")));
        // A MAC over another body is refused too.
        let (h, _) = bridge_headers(&token, path, "{}");
        let (s, _, b) = post_raw(addr, path, &h, r#"{"patch":{"share":false}}"#).await;
        assert_eq!((s, code(&b).as_deref()), (403, Some("BRIDGE_AUTH")));

        // Read: the pristine view of a launch whose account has no flags yet.
        let (h, nonce) = bridge_headers(&token, path, "{}");
        let (s, proof, b) = post_raw(addr, path, &h, "{}").await;
        assert_eq!(s, 200);
        let view: Value = serde_json::from_slice(&b).unwrap();
        assert_eq!(view["uuid"], uuid);
        assert_eq!(view["mvp"], false);
        assert_eq!(view["share"], true);
        assert_eq!(view["emotes"], true);
        assert_eq!(view["slots"][0]["slot"], "espalda");
        assert_eq!(view["slots"][0]["items"][0]["id"], "alas_eco");
        assert_eq!(view["slots"][0]["items"][0]["name"]["es"], "Alas de Eco");
        assert_eq!(view["slots"][2]["slot"], "cabeza");
        assert_eq!(view["slots"][2]["items"].as_array().unwrap().len(), 5);
        assert!(bridge_proof_ok(&token, &nonce, proof.as_deref(), &b));

        // A patch from a non-MVP account gets the engine's refusal, signed.
        let body = r#"{"patch":{"loadout":{"espalda":"alas_eco"}}}"#;
        let (h, nonce) = bridge_headers(&token, path, body);
        let (s, proof, b) = post_raw(addr, path, &h, body).await;
        assert_eq!((s, code(&b).as_deref()), (400, Some("FLAG_REQUIRED")));
        assert!(bridge_proof_ok(&token, &nonce, proof.as_deref(), &b));
        assert!(crate::cosmetics::get_cosmetics_state(&e, uuid).loadout.is_empty());

        // With a verified mvp grant the same body is accepted and stored.
        fn grant(uuid: &str) -> String {
            crate::grant::tests::sign_test_grant(uuid, &["supporter", "mvp"], 600)
        }
        let mut patch = serde_json::Map::new();
        patch.insert("grant".into(), json!(grant(uuid)));
        crate::identity::update_entry(&e, uuid, patch).unwrap();
        let body = r#"{"patch":{"loadout":{"espalda":"alas_eco","cabeza":"orejas_felinas"},"share":false}}"#;
        let (h, nonce) = bridge_headers(&token, path, body);
        let (s, proof, b) = post_raw(addr, path, &h, body).await;
        assert_eq!(s, 200, "{}", String::from_utf8_lossy(&b));
        let view: Value = serde_json::from_slice(&b).unwrap();
        assert_eq!(view["mvp"], true);
        assert_eq!(view["share"], false);
        assert_eq!(view["loadout"]["espalda"], "alas_eco");
        assert_eq!(view["loadout"]["cabeza"], "orejas_felinas");
        assert!(bridge_proof_ok(&token, &nonce, proof.as_deref(), &b));
        let stored = crate::cosmetics::get_cosmetics_state(&e, uuid);
        assert!(!stored.share);
        assert_eq!(stored.loadout["cabeza"].as_deref(), Some("orejas_felinas"));

        // A later read answers the new state.
        let (h, _) = bridge_headers(&token, path, "{}");
        let (s, _, b) = post_raw(addr, path, &h, "{}").await;
        assert_eq!(s, 200);
        let view: Value = serde_json::from_slice(&b).unwrap();
        assert_eq!(view["loadout"]["espalda"], "alas_eco");

        // Engine validation codes come back unchanged (and stay signed).
        let body = r#"{"patch":{"loadout":{"cuello":"alas_eco"}}}"#;
        let (h, nonce) = bridge_headers(&token, path, body);
        let (s, proof, b) = post_raw(addr, path, &h, body).await;
        assert_eq!((s, code(&b).as_deref()), (400, Some("WRONG_SLOT")));
        assert!(bridge_proof_ok(&token, &nonce, proof.as_deref(), &b));
        // And unknown patch keys are still BAD_PATCH.
        let body = r#"{"patch":{"cape":"alas_eco"}}"#;
        let (h, _) = bridge_headers(&token, path, body);
        let (s, _, b) = post_raw(addr, path, &h, body).await;
        assert_eq!((s, code(&b).as_deref()), (400, Some("BAD_PATCH")));

        e.shutdown().await;
    }

    #[tokio::test]
    async fn bridge_cosmetics_needs_an_account_on_the_launch() {
        use crate::test_support::bridge_headers;
        let (d, e) = temp_engine();
        let addr = start(&e, 0).await.unwrap();
        let token = crate::bridge::mint_token();
        // A launch registered without a uuid (an offline/forged account).
        crate::bridge::attach(&e, "inst", None, d.path().into(), &token);
        let path = "/api/bridge/cosmetics";
        let (h, _) = bridge_headers(&token, path, "{}");
        let (s, _, b) = post_raw(addr, path, &h, "{}").await;
        assert_eq!((s, code(&b).as_deref()), (409, Some("BRIDGE_NO_ACCOUNT")));
        e.shutdown().await;
    }

    #[tokio::test]
    async fn discord_callback_renders_html() {
        let (_d, e) = temp_engine();
        e.identity_discord_state().set_overrides(|o| o.discord_mock = Some(true));
        let addr = start(&e, 0).await.unwrap();
        let (_url, state) = crate::discord_auth::auth_start_url(&e, None);
        let res = no_proxy()
            .get(format!("http://{addr}/api/discord/callback?code=mock_code&state={state}"))
            .send()
            .await
            .unwrap();
        assert_eq!(res.status().as_u16(), 200);
        assert!(res.headers()["content-type"].to_str().unwrap().starts_with("text/html"));
        let html = res.text().await.unwrap();
        assert!(html.contains("¡Hola, TestPlayer!"));
        assert_eq!(crate::discord_auth::claim_session_user(&e, &state).status, "ok");

        let res = no_proxy()
            .get(format!("http://{addr}/api/discord/callback?error=x&error_description=%3Cscript%3E"))
            .send()
            .await
            .unwrap();
        assert_eq!(res.status().as_u16(), 400);
        let html = res.text().await.unwrap();
        assert!(html.contains("&lt;script&gt;") && !html.contains("<script>"));

        let (_url, state) = crate::discord_auth::auth_start_url(&e, None);
        let res = reqwest::Client::builder()
            .no_proxy()
            .redirect(reqwest::redirect::Policy::none())
            .build()
            .unwrap()
            .get(format!("http://{addr}/api/discord/callback?code=mock_code&state={state}&redirect=tauri"))
            .send()
            .await
            .unwrap();
        assert_eq!(res.status().as_u16(), 302);
        assert_eq!(res.headers()["location"], "tauri://localhost/#/");
        e.shutdown().await;
    }

    #[test]
    fn html_escaping_blocks_script_breakout() {
        let u = DiscordUser {
            id: "1".into(),
            name: "</script><b>".into(),
            avatar: Some("\"x".into()),
            extra: Default::default(),
        };
        let html = render_auth_success_html(Some(&u));
        assert!(!html.contains("</script><b>"));
        assert!(html.contains("&lt;/script&gt;&lt;b&gt;"));
        assert!(html.contains(r#"src="&quot;x""#));
        assert!(render_auth_success_html(None).contains("¡Hola, Usuario!"));
    }

    #[test]
    fn host_header_rules() {
        let mk = |h: &str| {
            let mut m = HeaderMap::new();
            m.insert(header::HOST, h.parse().unwrap());
            m
        };
        assert!(host_ok(&HeaderMap::new()));
        assert!(host_ok(&mk("127.0.0.1:4199")));
        assert!(host_ok(&mk("LOCALHOST")));
        assert!(!host_ok(&mk("127.0.0.1.evil.example")));
        assert!(!host_ok(&mk("localhost:abc")));
    }

    #[tokio::test]
    async fn bridge_local_server_status_and_eula_are_signed() {
        use crate::test_support::{bridge_headers, bridge_proof_ok};
        let (d, e) = temp_engine();
        let addr = start(&e, 0).await.unwrap();
        let token = crate::bridge::mint_token();
        crate::bridge::attach(&e, "inst-ls", Some("11111111111111111111111111111111"), d.path().into(), &token);

        let path = "/api/bridge/local-server/status";
        let body = r#"{"mc_version":"26.4","check_updates":false}"#;
        let (h, nonce) = bridge_headers(&token, path, body);
        let (s, proof, b) = post_raw(addr, path, &h, body).await;
        assert_eq!(s, 200, "{}", String::from_utf8_lossy(&b));
        assert!(bridge_proof_ok(&token, &nonce, proof.as_deref(), &b));
        let v: Value = serde_json::from_slice(&b).unwrap();
        assert_eq!(v["mc_version"], "26.4");
        assert_eq!(v["eula_accepted"], false);
        assert_eq!(v["backends"].as_array().unwrap().len(), 2);

        let eula_path = "/api/bridge/local-server/eula";
        let eula_body = r#"{"accept":true}"#;
        let (h, nonce) = bridge_headers(&token, eula_path, eula_body);
        let (s, proof, b) = post_raw(addr, eula_path, &h, eula_body).await;
        assert_eq!(s, 200);
        assert!(bridge_proof_ok(&token, &nonce, proof.as_deref(), &b));

        let (h, _) = bridge_headers(&token, path, body);
        let (s, _, b) = post_raw(addr, path, &h, body).await;
        assert_eq!(s, 200);
        let v: Value = serde_json::from_slice(&b).unwrap();
        assert_eq!(v["eula_accepted"], true);
        e.shutdown().await;
    }
}
