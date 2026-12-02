"""Tests for Staff roles, Discord launcher sessions, Event Packs API, and /pack/<slug>."""
from __future__ import annotations

import hashlib
import io
import json
import uuid as uuidlib
import zipfile

import pytest

from app import config, external


def _make_mrpack(
    *,
    mc_version: str = "1.12.2",
    loader_key: str = "forge",
    loader_version: str = "14.23.5.2860",
    name: str = "UHC Twilight Forest",
    summary: str = "UHC especial en la dimension Twilight Forest",
    files: list[dict] | None = None,
    extra_entries: dict[str, bytes] | None = None,
    include_index: bool = True,
) -> bytes:
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        if include_index:
            deps = {"minecraft": mc_version}
            if loader_key:
                deps[loader_key] = loader_version
            index = {
                "formatVersion": 1,
                "game": "minecraft",
                "versionId": "1.0.0",
                "name": name,
                "summary": summary,
                "files": files if files is not None else [
                    {
                        "path": "mods/twilightforest-1.12.2-3.11.1021-universal.jar",
                        "hashes": {"sha1": "0" * 40, "sha512": "0" * 128},
                        "downloads": ["https://cdn.modrinth.com/data/x/tf.jar"],
                        "fileSize": 1234,
                    }
                ],
                "dependencies": deps,
            }
            zf.writestr("modrinth.index.json", json.dumps(index))
        for k, v in (extra_entries or {}).items():
            zf.writestr(k, v)
    return buf.getvalue()


def _identify_discord(client, monkeypatch, *, discord_id: str, username: str, roles):
    async def fake_exchange(http, code, redirect_uri, cid, secret):
        return {
            "discord": {
                "id": discord_id,
                "username": username,
                "globalName": username,
                "avatar": None,
            }
        }

    async def fake_roles(http, bot_token, did):
        return roles

    monkeypatch.setattr(external, "discord_exchange_code", fake_exchange)
    monkeypatch.setattr(external, "discord_member_roles", fake_roles)
    r = client.post(
        "/v1/discord/identify",
        json={"code": "oauth-code", "redirect_uri": "http://127.0.0.1/cb"},
    )
    assert r.status_code == 200, r.text
    return r.json()


@pytest.mark.parametrize("role_id", sorted(config.STAFF_ROLE_IDS))
def test_all_four_staff_roles_grant_staff_flag(client, monkeypatch, role_id):
    data = _identify_discord(
        client, monkeypatch, discord_id=f"staff-{role_id}", username="StaffUser", roles=[role_id]
    )
    assert "staff" in data["flags"]
    token = data["token"]
    sess = client.get("/v1/discord/session", headers={"Authorization": f"Bearer {token}"})
    assert sess.status_code == 200
    assert sess.json()["is_staff"] is True
    assert "staff" in sess.json()["flags"]


@pytest.mark.parametrize("roles", [
    [],
    None,
    ["648324691659849754"],   # VIP donor only, NOT staff
    ["1189380795744387182"],  # MVP+ donor only, NOT staff
])
def test_non_staff_cannot_publish(client, monkeypatch, roles):
    data = _identify_discord(
        client, monkeypatch, discord_id="player-1", username="Player", roles=roles
    )
    assert "staff" not in data["flags"]
    token = data["token"]
    sess = client.get("/v1/discord/session", headers={"Authorization": f"Bearer {token}"})
    assert sess.status_code == 200
    assert sess.json()["is_staff"] is False

    mrpack = _make_mrpack()
    pub = client.put(
        "/v1/packs/uhc-twilight",
        params={"name": "UHC Twilight"},
        content=mrpack,
        headers={
            "Authorization": f"Bearer {token}",
            "Content-Type": "application/x-modrinth-modpack+zip",
        },
    )
    assert pub.status_code == 403
    assert pub.json()["error"]["code"] == "staff_required"


def test_mc_linked_discord_staff_can_publish(client, monkeypatch):
    uid = uuidlib.uuid4().hex

    async def fake_has_joined(http, username, server_id):
        return {"id": uid, "name": username, "properties": []}

    async def fake_exchange(http, code, redirect_uri, cid, secret):
        return {"discord": {"id": "777", "username": "henMV", "avatar": None}}

    async def fake_roles(http, bot_token, did):
        return ["648316171140988948"]  # Mod

    monkeypatch.setattr(external, "mojang_has_joined", fake_has_joined)
    monkeypatch.setattr(external, "discord_exchange_code", fake_exchange)
    monkeypatch.setattr(external, "discord_member_roles", fake_roles)

    ch = client.post("/v1/auth/challenge").json()
    mc_tok = client.post(
        "/v1/auth/verify",
        json={"challenge_id": ch["challenge_id"], "username": "henMV"},
    ).json()["token"]

    # Before Discord link -> 403 discord_not_linked
    unlinked = client.get("/v1/discord/session", headers={"Authorization": f"Bearer {mc_tok}"})
    assert unlinked.status_code == 403
    assert unlinked.json()["error"]["code"] == "discord_not_linked"

    # Link Discord
    lnk = client.post(
        "/v1/discord/link",
        headers={"Authorization": f"Bearer {mc_tok}"},
        json={"code": "abc", "redirect_uri": "http://127.0.0.1/cb"},
    )
    assert lnk.status_code == 200
    assert "staff" in lnk.json()["flags"]

    # Publish via MC bearer token
    pub = client.put(
        "/v1/packs/twilight-uhc",
        params={"name": "Twilight UHC", "description": "Modded UHC 1.12.2"},
        content=_make_mrpack(),
        headers={"Authorization": f"Bearer {mc_tok}"},
    )
    assert pub.status_code == 201, pub.text
    assert pub.json()["share_url"] == "https://espectral.uhce.top/pack/twilight-uhc"
    assert pub.json()["deep_link"] == "espectral://install-pack/twilight-uhc"


def test_full_pack_lifecycle_and_web_page(client, monkeypatch):
    data = _identify_discord(
        client,
        monkeypatch,
        discord_id="999",
        username="MonitoLol",
        roles=["648316171140988948"],
    )
    token = data["token"]

    # Empty catalog initially
    assert client.get("/v1/packs").json() == {"packs": []}

    # Publish v1
    mrpack_v1 = _make_mrpack(
        extra_entries={"overrides/mods/extra-uhc-tweaks.jar": b"fakejar"},
    )
    sha_v1 = hashlib.sha256(mrpack_v1).hexdigest()
    r1 = client.put(
        "/v1/packs/uhc-twilight-s1",
        params={
            "name": "UHC Twilight Forest <S1>",
            "description": "Evento especial 1.12.2 con Twilight Forest",
            "featured": "true",
        },
        content=mrpack_v1,
        headers={"Authorization": f"Bearer {token}"},
    )
    assert r1.status_code == 201, r1.text
    j1 = r1.json()
    assert j1["created"] is True
    assert j1["share_url"] == "https://espectral.uhce.top/pack/uhc-twilight-s1"
    assert j1["deep_link"] == "espectral://install-pack/uhc-twilight-s1"
    p1 = j1["pack"]
    assert p1["pack_version"] == 1
    assert p1["mc_version"] == "1.12.2"
    assert p1["loader"] == "forge"
    assert p1["loader_version"] == "14.23.5.2860"
    assert p1["mod_count"] == 2
    assert p1["sha256"] == sha_v1
    assert p1["featured"] is True
    assert p1["author_name"] == "MonitoLol"

    # List & Get
    listed = client.get("/v1/packs").json()["packs"]
    assert len(listed) == 1
    assert listed[0]["slug"] == "uhc-twilight-s1"

    got = client.get("/v1/packs/uhc-twilight-s1")
    assert got.status_code == 200
    assert got.json()["sha256"] == sha_v1

    # Download matches exact bytes & ETag
    dl = client.get("/v1/packs/uhc-twilight-s1/download")
    assert dl.status_code == 200
    assert dl.content == mrpack_v1
    assert dl.headers["etag"] == f'"{sha_v1}"'

    # Web landing page renders OG metadata + escaped HTML + deep link
    web = client.get("/pack/uhc-twilight-s1")
    assert web.status_code == 200
    assert "text/html" in web.headers["content-type"]
    html_body = web.text
    assert 'property="og:title"' in html_body
    assert "UHC Twilight Forest &lt;S1&gt;" in html_body
    assert "espectral://install-pack/uhc-twilight-s1" in html_body
    assert "https://id.uhce.top/v1/packs/uhc-twilight-s1/download" in html_body
    assert "extra-uhc-tweaks" in html_body

    # Missing web page returns clean 404 HTML
    web404 = client.get("/pack/does-not-exist")
    assert web404.status_code == 404
    assert "text/html" in web404.headers["content-type"]

    # Update to v2
    mrpack_v2 = _make_mrpack(mc_version="1.20.1", loader_key="fabric-loader", loader_version="0.16.10")
    sha_v2 = hashlib.sha256(mrpack_v2).hexdigest()
    r2 = client.put(
        "/v1/packs/uhc-twilight-s1",
        params={"name": "UHC Twilight Forest S1"},
        content=mrpack_v2,
        headers={"Authorization": f"Bearer {token}"},
    )
    assert r2.status_code == 200, r2.text
    assert r2.json()["created"] is False
    assert r2.json()["pack"]["pack_version"] == 2
    assert r2.json()["pack"]["mc_version"] == "1.20.1"
    assert r2.json()["pack"]["loader"] == "fabric"
    assert r2.json()["pack"]["sha256"] == sha_v2

    # Download returns v2 bytes
    dl2 = client.get("/v1/packs/uhc-twilight-s1/download")
    assert dl2.status_code == 200
    assert dl2.content == mrpack_v2

    # Delete
    d = client.delete(
        "/v1/packs/uhc-twilight-s1",
        headers={"Authorization": f"Bearer {token}"},
    )
    assert d.status_code == 200
    assert d.json() == {"ok": True, "slug": "uhc-twilight-s1"}
    assert client.get("/v1/packs/uhc-twilight-s1").status_code == 404
    assert client.get("/v1/packs/uhc-twilight-s1/download").status_code == 404


def test_pack_validation_rejects_bad_archives(client, monkeypatch):
    token = _identify_discord(
        client, monkeypatch, discord_id="888", username="Admin", roles=["928490000692162591"]
    )["token"]
    hdr = {"Authorization": f"Bearer {token}"}

    # Bad slug
    r = client.put("/v1/packs/BAD_SLUG!", content=_make_mrpack(), headers=hdr)
    assert r.status_code == 400
    assert r.json()["error"]["code"] == "invalid_slug"

    # Not a zip
    r = client.put("/v1/packs/not-zip", content=b"hello world", headers=hdr)
    assert r.status_code == 400
    assert r.json()["error"]["code"] == "invalid_mrpack"

    # Missing modrinth.index.json
    r = client.put("/v1/packs/no-index", content=_make_mrpack(include_index=False), headers=hdr)
    assert r.status_code == 400
    assert r.json()["error"]["code"] == "invalid_mrpack"

    # Path traversal (zip-slip)
    r = client.put(
        "/v1/packs/zip-slip",
        content=_make_mrpack(extra_entries={"overrides/../../etc/passwd": b"nope"}),
        headers=hdr,
    )
    assert r.status_code == 400
    assert r.json()["error"]["code"] == "invalid_mrpack"

    # Forbidden private launcher file
    r = client.put(
        "/v1/packs/leaked-secret",
        content=_make_mrpack(extra_entries={"overrides/identity.json": b"{}"}),
        headers=hdr,
    )
    assert r.status_code == 400
    assert r.json()["error"]["code"] == "forbidden_file"
