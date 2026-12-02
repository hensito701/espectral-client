"""Staff Event Packs validation, serialization, and /pack/<slug> landing page."""
from __future__ import annotations

import html
import json
import os
import re
import zipfile
from pathlib import Path

from . import config
from .errors import ApiError

SLUG_RE = re.compile(r"^[a-z0-9][a-z0-9-]{1,47}$")

_FORBIDDEN_BASENAMES = frozenset({
    "espectral-cosmetics.json",
    "identity.json",
    "config.json",
    "discord-users.json",
    "accounts.json",
})

_LOADER_LABELS = {
    "fabric": "Fabric",
    "forge": "Forge",
    "neoforge": "NeoForge",
    "quilt": "Quilt",
    "vanilla": "Vanilla",
}


def validate_slug(slug: str) -> str:
    s = (slug or "").strip().lower()
    if not SLUG_RE.match(s):
        raise ApiError(
            400,
            "invalid_slug",
            "Slug must be 2-48 lowercase letters, digits, or hyphens",
        )
    return s


def _safe_zip_member(name: str) -> None:
    if not name or "\x00" in name:
        raise ApiError(400, "invalid_mrpack", "Malformed path in .mrpack")
    if name.startswith("/") or name.startswith("\\"):
        raise ApiError(400, "invalid_mrpack", "Absolute path in .mrpack")
    norm = name.replace("\\", "/")
    parts = norm.split("/")
    if ":" in parts[0] or any(p == ".." for p in parts):
        raise ApiError(400, "invalid_mrpack", "Unsafe path traversal in .mrpack")
    base = parts[-1].lower()
    if base in _FORBIDDEN_BASENAMES:
        raise ApiError(
            400,
            "forbidden_file",
            f"Archive contains private launcher file: {base}",
        )


def _mod_display_name(path_str: str) -> str | None:
    norm = path_str.replace("\\", "/").strip("/")
    parts = norm.split("/")
    if not parts:
        return None
    base = parts[-1]
    if not base.lower().endswith(".jar"):
        return None
    stem = base[:-4].strip()
    return stem or None


def inspect_and_validate_mrpack(path: Path) -> dict:
    """Validate a .mrpack archive on disk and extract pack metadata."""
    try:
        zf = zipfile.ZipFile(path, "r")
    except (zipfile.BadZipFile, OSError) as exc:
        raise ApiError(400, "invalid_mrpack", f"Not a valid ZIP/.mrpack: {exc}") from exc

    with zf:
        total_uncompressed = 0
        has_index = False
        override_mods: list[str] = []

        for info in zf.infolist():
            _safe_zip_member(info.filename)
            total_uncompressed += max(0, info.file_size)
            if total_uncompressed > config.MAX_PACK_UNCOMPRESSED_BYTES:
                raise ApiError(
                    413,
                    "pack_too_large",
                    "Uncompressed .mrpack contents exceed safety limit",
                )
            norm = info.filename.replace("\\", "/")
            if norm == "modrinth.index.json":
                if info.file_size > 4 * 1024 * 1024:
                    raise ApiError(400, "invalid_mrpack", "modrinth.index.json too large")
                has_index = True
            elif norm.startswith("overrides/mods/") or norm.startswith("client-overrides/mods/"):
                name = _mod_display_name(norm)
                if name:
                    override_mods.append(name)

        if not has_index:
            raise ApiError(400, "invalid_mrpack", "Archive is missing modrinth.index.json")

        try:
            index = json.loads(zf.read("modrinth.index.json").decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError, KeyError) as exc:
            raise ApiError(400, "invalid_mrpack", f"Invalid modrinth.index.json: {exc}") from exc

    if not isinstance(index, dict):
        raise ApiError(400, "invalid_mrpack", "modrinth.index.json must be a JSON object")

    deps = index.get("dependencies")
    if not isinstance(deps, dict):
        raise ApiError(400, "invalid_mrpack", "modrinth.index.json missing dependencies")

    mc_version = str(deps.get("minecraft") or "").strip()
    if not mc_version or len(mc_version) > 32:
        raise ApiError(400, "invalid_mrpack", "modrinth.index.json missing dependencies.minecraft")

    loader = "vanilla"
    loader_version = ""
    for dep_key, loader_id in (
        ("fabric-loader", "fabric"),
        ("neoforge", "neoforge"),
        ("forge", "forge"),
        ("quilt-loader", "quilt"),
    ):
        val = deps.get(dep_key)
        if isinstance(val, str) and val.strip():
            loader = loader_id
            loader_version = val.strip()[:64]
            break

    mod_names: list[str] = []
    seen: set[str] = set()

    files = index.get("files")
    if isinstance(files, list):
        for entry in files:
            if not isinstance(entry, dict):
                continue
            fpath = str(entry.get("path") or "").replace("\\", "/")
            if fpath.lower().startswith("mods/"):
                name = _mod_display_name(fpath)
                if name and name.lower() not in seen:
                    seen.add(name.lower())
                    mod_names.append(name)

    for name in override_mods:
        if name.lower() not in seen:
            seen.add(name.lower())
            mod_names.append(name)

    mod_count = len(mod_names)
    return {
        "mc_version": mc_version,
        "loader": loader,
        "loader_version": loader_version,
        "mod_count": mod_count,
        "mod_names": mod_names[:200],
        "index_name": str(index.get("name") or "").strip(),
        "index_summary": str(index.get("summary") or "").strip(),
    }


def pack_to_public_dict(row: dict) -> dict:
    slug = row["slug"]
    try:
        mod_names = json.loads(row.get("mod_names_json") or "[]")
        if not isinstance(mod_names, list):
            mod_names = []
    except json.JSONDecodeError:
        mod_names = []
    return {
        "slug": slug,
        "name": row["name"],
        "description": row["description"],
        "mc_version": row["mc_version"],
        "loader": row["loader"],
        "loader_version": row["loader_version"],
        "mod_count": int(row["mod_count"]),
        "mod_names": mod_names,
        "pack_version": int(row["pack_version"]),
        "sha256": row["sha256"],
        "size_bytes": int(row["size_bytes"]),
        "author_discord_id": row["author_discord_id"],
        "author_name": row["author_name"],
        "featured": bool(row["featured"]),
        "created_at": int(row["created_at"]),
        "updated_at": int(row["updated_at"]),
        "share_url": f"{config.PACK_SHARE_BASE_URL}/{slug}",
        "deep_link": f"espectral://install-pack/{slug}",
        "download_url": f"{config.PACK_DOWNLOAD_BASE_URL}/{slug}/download",
    }


def format_size(size_bytes: int) -> str:
    if size_bytes >= 1024 * 1024:
        return f"{size_bytes / (1024 * 1024):.1f} MB"
    if size_bytes >= 1024:
        return f"{max(1, round(size_bytes / 1024))} KB"
    return f"{size_bytes} B"


def safe_pack_file_path(packs_dir: str, file_name: str) -> Path:
    base = Path(packs_dir).resolve()
    candidate = (base / os.path.basename(file_name)).resolve()
    if candidate.parent != base:
        raise ApiError(500, "internal", "Invalid pack path")
    return candidate


def render_pack_html(pack: dict | None, slug: str) -> tuple[str, int]:
    """Render the public /pack/<slug> landing page with Discord OpenGraph tags."""
    if pack is None:
        esc_slug = html.escape(slug, quote=True)
        body = f"""<!doctype html>
<html lang="es">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>Instancia no encontrada — Espectral Client</title>
  <meta name="theme-color" content="#d9a93b" />
  <style>
    :root {{ color-scheme: dark; }}
    body {{
      margin: 0; min-height: 100vh; display: grid; place-items: center; padding: 24px;
      background: radial-gradient(circle at top, #1b2235 0%, #0b0e15 65%);
      color: #eef2f8; font-family: system-ui, -apple-system, Segoe UI, Roboto, sans-serif;
    }}
    .card {{
      max-width: 480px; width: 100%; padding: 32px; border-radius: 18px;
      background: rgba(17, 22, 34, 0.88); border: 1px solid rgba(255,255,255,0.1);
      text-align: center; box-shadow: 0 24px 60px rgba(0,0,0,0.5);
    }}
    h1 {{ margin: 0 0 10px; font-size: 22px; }}
    p {{ color: #a7b2c7; margin: 0 0 22px; line-height: 1.5; }}
    a.btn {{
      display: inline-block; padding: 11px 20px; border-radius: 10px;
      background: #d9a93b; color: #12151f; font-weight: 700; text-decoration: none;
    }}
  </style>
</head>
<body>
  <main class="card">
    <h1>Instancia no encontrada</h1>
    <p>No existe ninguna instancia de evento publicada con el código <code>{esc_slug}</code> (o fue retirada por el staff).</p>
    <a class="btn" href="https://espectral.uhce.top">Ir a Espectral Client</a>
  </main>
</body>
</html>"""
        return body, 404

    name = html.escape(pack["name"], quote=True)
    desc_raw = (pack.get("description") or "").strip()
    desc = html.escape(desc_raw, quote=True)
    mc = html.escape(pack["mc_version"], quote=True)
    loader_key = str(pack.get("loader") or "vanilla").lower()
    loader_label = html.escape(_LOADER_LABELS.get(loader_key, loader_key.title()), quote=True)
    loader_ver = html.escape(pack.get("loader_version") or "", quote=True)
    author = html.escape(pack.get("author_name") or "Staff", quote=True)
    pack_ver = int(pack.get("pack_version") or 1)
    mod_count = int(pack.get("mod_count") or 0)
    size_label = html.escape(format_size(int(pack.get("size_bytes") or 0)), quote=True)
    share_url = html.escape(pack["share_url"], quote=True)
    deep_link = html.escape(pack["deep_link"], quote=True)
    download_url = html.escape(pack["download_url"], quote=True)

    meta_parts = [f"Minecraft {mc}", loader_label, f"{mod_count} mods", f"v{pack_ver}"]
    meta_summary = " · ".join(meta_parts)
    og_desc_raw = f"{meta_summary} — {desc_raw}" if desc_raw else f"{meta_summary} · Instancia oficial de evento para Espectral Client. Haz clic para instalarla en 1 clic."
    og_desc = html.escape(og_desc_raw[:280], quote=True)
    og_title = html.escape(f"{pack['name']} — Espectral Client", quote=True)

    mod_names = pack.get("mod_names") or []
    mods_html = ""
    if mod_names:
        items = "".join(f"<li>{html.escape(str(m), quote=True)}</li>" for m in mod_names)
        mods_html = f"""
      <details class="mods">
        <summary>Ver lista de mods ({mod_count})</summary>
        <ul>{items}</ul>
      </details>"""

    loader_badge = f"{loader_label} {loader_ver}".strip()
    desc_block = f'<p class="desc">{desc}</p>' if desc else ""
    deep_link_js = json.dumps(pack["deep_link"])

    page = f"""<!doctype html>
<html lang="es">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>{og_title}</title>
  <meta name="description" content="{og_desc}" />
  <meta name="theme-color" content="#d9a93b" />
  <meta property="og:site_name" content="Espectral Client" />
  <meta property="og:type" content="website" />
  <meta property="og:title" content="{og_title}" />
  <meta property="og:description" content="{og_desc}" />
  <meta property="og:url" content="{share_url}" />
  <meta property="og:image" content="https://espectral.uhce.top/logo_circle.png" />
  <meta name="twitter:card" content="summary" />
  <meta name="twitter:title" content="{og_title}" />
  <meta name="twitter:description" content="{og_desc}" />
  <meta name="twitter:image" content="https://espectral.uhce.top/logo_circle.png" />
  <style>
    :root {{ color-scheme: dark; }}
    * {{ box-sizing: border-box; }}
    body {{
      margin: 0; min-height: 100vh; display: flex; align-items: center; justify-content: center;
      padding: 24px;
      background: radial-gradient(circle at 20% 0%, rgba(217,169,59,0.16), transparent 45%),
                  radial-gradient(circle at 80% 100%, rgba(86,125,255,0.14), transparent 50%),
                  #0b0e15;
      color: #eef2f8;
      font-family: system-ui, -apple-system, "Segoe UI", Roboto, sans-serif;
    }}
    .card {{
      width: 100%; max-width: 560px; padding: 28px; border-radius: 20px;
      background: rgba(16, 21, 33, 0.9);
      border: 1px solid rgba(255, 255, 255, 0.11);
      box-shadow: 0 28px 70px rgba(0, 0, 0, 0.55);
    }}
    .brand {{
      display: flex; align-items: center; gap: 12px; margin-bottom: 18px;
    }}
    .brand img {{
      width: 38px; height: 38px; border-radius: 10px;
    }}
    .brand-tag {{
      font-size: 12px; font-weight: 700; letter-spacing: 0.08em; text-transform: uppercase;
      color: #e6be63;
    }}
    .brand-sub {{ font-size: 13px; color: #96a3ba; }}
    h1 {{ margin: 0 0 10px; font-size: 26px; line-height: 1.2; }}
    .desc {{ margin: 0 0 18px; color: #c4cde0; line-height: 1.55; font-size: 15px; }}
    .pills {{ display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 22px; }}
    .pill {{
      font-size: 12.5px; font-weight: 600; padding: 5px 10px; border-radius: 999px;
      background: rgba(255,255,255,0.06); border: 1px solid rgba(255,255,255,0.1);
      color: #dce4f4;
    }}
    .pill.gold {{
      background: rgba(217,169,59,0.14); border-color: rgba(217,169,59,0.38); color: #f2cf78;
    }}
    .actions {{ display: flex; flex-direction: column; gap: 10px; }}
    .btn {{
      display: flex; align-items: center; justify-content: center; gap: 8px;
      padding: 13px 18px; border-radius: 12px; font-weight: 700; font-size: 15px;
      text-decoration: none; cursor: pointer; transition: filter 0.15s ease;
    }}
    .btn:hover {{ filter: brightness(1.08); }}
    .btn-primary {{ background: #d9a93b; color: #12151f; }}
    .row {{ display: grid; grid-template-columns: 1fr 1fr; gap: 10px; }}
    .btn-secondary {{
      background: rgba(255,255,255,0.06); color: #e2e9f6;
      border: 1px solid rgba(255,255,255,0.12); font-size: 13.5px; padding: 11px 14px;
    }}
    .hint {{
      margin: 14px 0 0; font-size: 12.5px; color: #8c99b0; text-align: center;
    }}
    details.mods {{
      margin-top: 18px; padding: 12px 14px; border-radius: 12px;
      background: rgba(255,255,255,0.035); border: 1px solid rgba(255,255,255,0.08);
    }}
    details.mods summary {{ cursor: pointer; font-weight: 600; font-size: 13.5px; color: #d5def0; }}
    details.mods ul {{
      margin: 10px 0 0; padding-left: 18px; max-height: 200px; overflow: auto;
      font-size: 12.5px; color: #a7b4ca; line-height: 1.6;
    }}
    @media (max-width: 500px) {{ .row {{ grid-template-columns: 1fr; }} }}
  </style>
</head>
<body>
  <main class="card">
    <div class="brand">
      <img src="https://espectral.uhce.top/logo_circle.png" alt="Espectral Client" />
      <div>
        <div class="brand-tag">Instancia de Evento · Staff</div>
        <div class="brand-sub">Publicado por {author} · v{pack_ver}</div>
      </div>
    </div>
    <h1>{name}</h1>
    {desc_block}
    <div class="pills">
      <span class="pill gold">Minecraft {mc}</span>
      <span class="pill">{loader_badge}</span>
      <span class="pill">{mod_count} mods</span>
      <span class="pill">{size_label}</span>
    </div>
    <div class="actions">
      <a class="btn btn-primary" id="open-client" href="{deep_link}">Abrir e instalar en Espectral Client</a>
      <div class="row">
        <a class="btn btn-secondary" href="{download_url}">Descargar .mrpack</a>
        <a class="btn btn-secondary" href="https://espectral.uhce.top">Descargar Espectral Client</a>
      </div>
    </div>
    <p class="hint">Si tienes Espectral Client instalado, la ventana de instalación se abrirá automáticamente.</p>
    {mods_html}
  </main>
  <script>
    (function () {{
      var link = {deep_link_js};
      setTimeout(function () {{
        try {{ window.location.href = link; }} catch (e) {{}}
      }}, 180);
    }})();
  </script>
</body>
</html>"""
    return page, 200
