"""All /v1 endpoints for espectral-id (see cosmetics contract)."""
from __future__ import annotations

import hashlib
import json
import os
import re
import secrets
import tempfile
import time
from pathlib import Path

from fastapi import APIRouter, Depends, Query, Request
from fastapi.responses import FileResponse, HTMLResponse, JSONResponse
from pydantic import BaseModel, Field

from . import catalog, config, external, packs, signing
from .auth import RateLimiter, client_key, get_discord_identity, get_session, hash_token
from .errors import ApiError

router = APIRouter(prefix="/v1")
web_router = APIRouter()

_USERNAME_RE = re.compile(r"^[A-Za-z0-9_]{1,16}$")
_UUID32_RE = re.compile(r"^[0-9a-f]{32}$")


class VerifyBody(BaseModel):
    challenge_id: str
    username: str


class DiscordCodeBody(BaseModel):
    code: str
    redirect_uri: str


class PresenceBody(BaseModel):
    loadout: dict = Field(default_factory=dict)


class QueryBody(BaseModel):
    uuids: list[str] = Field(default_factory=list)


def _limit(request: Request, bucket: str, limit: int, window: int = 60):
    limiter: RateLimiter = request.app.state.limiter
    limiter.check(bucket, client_key(request), limit, window)


async def _async_flags_for_session(request: Request, session: dict) -> list[str]:
    discord_id = session.get("discord_id")
    if not discord_id:
        return []
    settings = request.app.state.settings
    roles = await request.app.state.member_cache.roles(
        request.app.state.http, settings.discord_bot_token, discord_id)
    return external.flags_from_roles(roles)


@router.get("/healthz")
async def healthz():
    return {"ok": True, "kid": config.GRANT_KID}


@router.post("/auth/challenge", status_code=201)
async def auth_challenge(request: Request):
    _limit(request, "auth.challenge", 20)
    challenge_id = secrets.token_urlsafe(24)
    server_id = secrets.token_hex(20)  # 40 lowercase hex chars
    request.app.state.db.create_challenge(
        challenge_id, server_id, config.CHALLENGE_TTL_SECONDS)
    return {
        "challenge_id": challenge_id,
        "server_id": server_id,
        "expires_in": config.CHALLENGE_TTL_SECONDS,
    }


@router.post("/auth/verify")
async def auth_verify(request: Request, body: VerifyBody):
    _limit(request, "auth.verify", 10)
    if not body.challenge_id or not body.username:
        raise ApiError(400, "bad_request", "challenge_id and username required")
    if not _USERNAME_RE.match(body.username):
        raise ApiError(400, "bad_username", "Invalid Minecraft username")

    server_id = request.app.state.db.consume_challenge(body.challenge_id)
    if server_id is None:
        raise ApiError(401, "challenge_invalid",
                       "Unknown, used, or expired challenge")

    profile = await external.mojang_has_joined(
        request.app.state.http, body.username, server_id)
    if profile is None:
        raise ApiError(401, "not_joined",
                       "Mojang reports no joined session for this username")

    uuid32 = str(profile.get("id", "")).lower()
    name = profile.get("name", body.username)
    if not _UUID32_RE.match(uuid32):
        raise ApiError(502, "upstream_error", "Malformed Mojang profile id")

    token = secrets.token_urlsafe(32)
    expires_at = request.app.state.db.create_session(
        hash_token(token), uuid32, name, config.SESSION_TTL_SECONDS)
    return {"token": token, "uuid": uuid32, "name": name,
            "expires_at": expires_at}


@router.post("/discord/identify")
async def discord_identify(request: Request, body: DiscordCodeBody):
    _limit(request, "discord", 10)
    settings = request.app.state.settings
    if not body.code:
        raise ApiError(400, "bad_request", "code required")
    result = await external.discord_exchange_code(
        request.app.state.http, body.code, body.redirect_uri,
        settings.discord_client_id, settings.discord_client_secret)
    discord_info = result.get("discord") or {}
    discord_id = str(discord_info.get("id") or "")
    if not discord_id:
        raise ApiError(502, "upstream_error", "Discord returned no user id")
    display_name = str(
        discord_info.get("globalName")
        or discord_info.get("username")
        or "Discord"
    )[:64]
    avatar = discord_info.get("avatar")
    token = secrets.token_urlsafe(32)
    expires_at = request.app.state.db.create_discord_session(
        hash_token(token), discord_id, display_name, avatar,
        config.SESSION_TTL_SECONDS,
    )
    try:
        roles = await request.app.state.member_cache.roles(
            request.app.state.http, settings.discord_bot_token, discord_id)
        flags = external.flags_from_roles(roles)
    except ApiError:
        flags = []
    return {**result, "token": token, "expires_at": expires_at, "flags": flags}


@router.get("/discord/session")
async def discord_session_info(
    request: Request,
    ident: dict = Depends(get_discord_identity),
):
    _limit(request, "default", 60)
    settings = request.app.state.settings
    try:
        roles = await request.app.state.member_cache.roles(
            request.app.state.http, settings.discord_bot_token,
            ident["discord_id"],
        )
        flags = external.flags_from_roles(roles)
    except ApiError:
        flags = []
    return {
        "discord_id": ident["discord_id"],
        "username": ident["username"],
        "flags": flags,
        "is_staff": "staff" in flags,
    }


@router.post("/discord/link")
async def discord_link(request: Request, body: DiscordCodeBody,
                       session: dict = Depends(get_session)):
    _limit(request, "discord", 10)
    settings = request.app.state.settings
    if not body.code:
        raise ApiError(400, "bad_request", "code required")
    result = await external.discord_exchange_code(
        request.app.state.http, body.code, body.redirect_uri,
        settings.discord_client_id, settings.discord_client_secret)
    discord_id = result["discord"]["id"]
    if not discord_id:
        raise ApiError(502, "upstream_error", "Discord returned no user id")
    request.app.state.db.set_discord_link(session["uuid"], discord_id)
    session["discord_id"] = discord_id
    flags = await _async_flags_for_session(request, session)
    return {**result, "flags": flags}


@router.delete("/discord/link")
async def discord_unlink(request: Request, session: dict = Depends(get_session)):
    _limit(request, "default", 60)
    request.app.state.db.set_discord_link(session["uuid"], None)
    return {"ok": True}


@router.get("/grant")
async def grant(request: Request, session: dict = Depends(get_session)):
    _limit(request, "default", 60)
    try:
        flags = await _async_flags_for_session(request, session)
    except ApiError:
        flags = []  # grant is always issued, even on upstream failure
    grant, exp = _issue_grant(request, session["uuid"], flags)
    return {"grant": grant, "flags": flags, "exp": exp}

def _issue_grant(request: Request, uuid32: str, flags: list[str]):
    key = request.app.state.signing_key
    if key is None:
        raise ApiError(503, "signing_unavailable", "Signing key not configured")
    return signing.issue_grant(key, uuid32, flags)



@router.put("/presence")
async def presence_put(request: Request, body: PresenceBody,
                       session: dict = Depends(get_session)):
    _limit(request, "default", 60)
    flags = await _safe_flags(request, session)
    loadout = catalog.validate_loadout(body.loadout, flags)
    grant, _exp = _issue_grant(request, session["uuid"], flags)
    expires_at = request.app.state.presence.put(session["uuid"], loadout, grant)
    return {"ok": True, "expires_at": expires_at, "loadout": loadout}


@router.delete("/presence")
async def presence_delete(request: Request,
                          session: dict = Depends(get_session)):
    _limit(request, "default", 60)
    request.app.state.presence.delete(session["uuid"])
    return {"ok": True}


@router.post("/presence/query")
async def presence_query(request: Request, body: QueryBody,
                         session: dict = Depends(get_session)):
    _limit(request, "presence.query", 30)
    if len(body.uuids) > 100:
        raise ApiError(400, "too_many_uuids", "At most 100 uuids per query")
    uuids = [u.lower() for u in body.uuids
             if isinstance(u, str) and _UUID32_RE.match(u.lower())]
    players = request.app.state.presence.query(uuids)
    return {"players": players}


async def _safe_flags(request: Request, session: dict) -> list[str]:
    try:
        return await _async_flags_for_session(request, session)
    except ApiError:
        return []


async def _require_staff(request: Request, ident: dict) -> list[str]:
    settings = request.app.state.settings
    roles = await request.app.state.member_cache.roles(
        request.app.state.http, settings.discord_bot_token, ident["discord_id"],
    )
    flags = external.flags_from_roles(roles)
    if "staff" not in flags:
        raise ApiError(
            403,
            "staff_required",
            "Staff Discord role required to publish or manage event instances",
        )
    return flags


# -- Staff Event Packs ------------------------------------------------------


@router.get("/packs")
async def packs_list(request: Request):
    _limit(request, "default", 60)
    rows = request.app.state.db.list_event_packs()
    return {"packs": [packs.pack_to_public_dict(r) for r in rows]}


@router.get("/packs/{slug}")
async def packs_get(request: Request, slug: str):
    _limit(request, "default", 60)
    clean_slug = packs.validate_slug(slug)
    row = request.app.state.db.get_event_pack(clean_slug)
    if row is None:
        raise ApiError(404, "not_found", "Event pack not found")
    return packs.pack_to_public_dict(row)


@router.get("/packs/{slug}/download")
async def packs_download(request: Request, slug: str):
    _limit(request, "packs.download", 30)
    clean_slug = packs.validate_slug(slug)
    row = request.app.state.db.get_event_pack(clean_slug)
    if row is None:
        raise ApiError(404, "not_found", "Event pack not found")
    file_path = packs.safe_pack_file_path(
        request.app.state.settings.resolved_packs_dir(), row["file_name"],
    )
    if not file_path.is_file():
        raise ApiError(404, "pack_file_missing", "Event pack archive is unavailable")
    download_name = f"{clean_slug}-v{row['pack_version']}.mrpack"
    return FileResponse(
        path=str(file_path),
        media_type="application/x-modrinth-modpack+zip",
        filename=download_name,
        headers={
            "ETag": f'"{row["sha256"]}"',
            "Cache-Control": "public, max-age=300",
        },
    )


@router.put("/packs/{slug}")
async def packs_publish(
    request: Request,
    slug: str,
    name: str = Query(default=""),
    description: str = Query(default=""),
    featured: bool = Query(default=False),
    ident: dict = Depends(get_discord_identity),
):
    _limit(request, "packs.publish", 10, 300)
    await _require_staff(request, ident)
    clean_slug = packs.validate_slug(slug)

    packs_dir = Path(request.app.state.settings.resolved_packs_dir())
    packs_dir.mkdir(parents=True, exist_ok=True)

    fd, tmp_str = tempfile.mkstemp(prefix=f".{clean_slug}-", suffix=".mrpack.tmp", dir=str(packs_dir))
    tmp_path = Path(tmp_str)
    hasher = hashlib.sha256()
    size_bytes = 0
    try:
        with os.fdopen(fd, "wb") as f:
            async for chunk in request.stream():
                if not chunk:
                    continue
                size_bytes += len(chunk)
                if size_bytes > config.MAX_PACK_BYTES:
                    raise ApiError(
                        413,
                        "pack_too_large",
                        f"Event pack exceeds {config.MAX_PACK_BYTES // (1024 * 1024)} MiB limit",
                    )
                hasher.update(chunk)
                f.write(chunk)
        if size_bytes == 0:
            raise ApiError(400, "empty_pack", "Request body is empty")

        meta = packs.inspect_and_validate_mrpack(tmp_path)
        sha256 = hasher.hexdigest()
        clean_name = (name.strip() or meta["index_name"] or clean_slug)[:80]
        clean_desc = (description.strip() or meta["index_summary"] or "")[:500]
        file_name = f"{clean_slug}-{sha256[:12]}.mrpack"
        final_path = packs.safe_pack_file_path(str(packs_dir), file_name)
        os.replace(tmp_path, final_path)
    except Exception:
        try:
            tmp_path.unlink(missing_ok=True)
        except OSError:
            pass
        raise

    row, created, prev_file = request.app.state.db.upsert_event_pack(
        slug=clean_slug,
        name=clean_name,
        description=clean_desc,
        mc_version=meta["mc_version"],
        loader=meta["loader"],
        loader_version=meta["loader_version"],
        mod_count=meta["mod_count"],
        mod_names_json=json.dumps(meta["mod_names"], ensure_ascii=False),
        sha256=sha256,
        size_bytes=size_bytes,
        file_name=file_name,
        author_discord_id=ident["discord_id"],
        author_name=ident["username"],
        featured=featured,
    )
    if prev_file and prev_file != file_name:
        try:
            packs.safe_pack_file_path(str(packs_dir), prev_file).unlink(missing_ok=True)
        except (ApiError, OSError):
            pass

    pub = packs.pack_to_public_dict(row)
    return JSONResponse(
        {
            "pack": pub,
            "share_url": pub["share_url"],
            "deep_link": pub["deep_link"],
            "created": created,
        },
        status_code=201 if created else 200,
    )


@router.delete("/packs/{slug}")
async def packs_delete(
    request: Request,
    slug: str,
    ident: dict = Depends(get_discord_identity),
):
    _limit(request, "packs.publish", 20, 300)
    await _require_staff(request, ident)
    clean_slug = packs.validate_slug(slug)
    row = request.app.state.db.delete_event_pack(clean_slug)
    if row is None:
        raise ApiError(404, "not_found", "Event pack not found")
    try:
        packs.safe_pack_file_path(
            request.app.state.settings.resolved_packs_dir(), row["file_name"],
        ).unlink(missing_ok=True)
    except (ApiError, OSError):
        pass
    return {"ok": True, "slug": clean_slug}


# -- Public web landing page for Discord / browser links --------------------


@web_router.get("/pack/{slug}")
@web_router.get("/pack/{slug}/")
async def pack_web_page(request: Request, slug: str):
    _limit(request, "web.pack", 120)
    clean = (slug or "").strip().lower()
    pack_dict = None
    if packs.SLUG_RE.match(clean):
        row = request.app.state.db.get_event_pack(clean)
        if row is not None:
            pack_dict = packs.pack_to_public_dict(row)
    body, status = packs.render_pack_html(pack_dict, clean or slug)
    return HTMLResponse(
        content=body,
        status_code=status,
        headers={"Cache-Control": "public, max-age=60"},
    )
