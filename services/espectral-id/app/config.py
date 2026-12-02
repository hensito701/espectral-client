"""Environment-driven configuration for espectral-id."""
from __future__ import annotations

import os
from dataclasses import dataclass


# Discord guild and role facts (queried live 2026-09-28, see cosmetics contract).
GUILD_ID = "648307511648321536"
DONOR_ROLE_IDS = frozenset({
    "648324691659849754",   # VIP  [Vip-Donador]
    "1190433903698268211",  # VIP+
    "1190433806499446895",  # MVP
    "1189380795744387182",  # MVP+
})
MVP_ROLE_IDS = frozenset({
    "1190433806499446895",  # MVP
    "1189380795744387182",  # MVP+
})
STAFF_ROLE_IDS = frozenset({
    "851208474527662130",   # Helper
    "648316171140988948",   # Mod
    "928490000692162591",   # Admin
    "648349308608839693",   # Admin
})

PACK_SHARE_BASE_URL = "https://espectral.uhce.top/pack"
PACK_DOWNLOAD_BASE_URL = "https://id.uhce.top/v1/packs"
MAX_PACK_BYTES = 100 * 1024 * 1024             # 100 MiB compressed .mrpack cap
MAX_PACK_UNCOMPRESSED_BYTES = 512 * 1024 * 1024  # 512 MiB zip-bomb guard

GRANT_TTL_SECONDS = 86400          # grant exp = iat + 24 h
GRANT_AUD = "espectral-client"
GRANT_ISS = "https://id.uhce.top"  # 2026-11-13: id.espectral.es was re-registered by a third party
GRANT_KID = "eid1"

CHALLENGE_TTL_SECONDS = 120        # contract: challenge expires_in 120
SESSION_TTL_SECONDS = 30 * 86400   # session token TTL 30 d
PRESENCE_TTL_SECONDS = 600         # in-memory presence TTL
MEMBER_ROLES_CACHE_SECONDS = 60    # Discord member-role cache <= 60 s

MOJANG_HASJOINED_URL = (
    "https://sessionserver.mojang.com/session/minecraft/hasJoined"
)
DISCORD_API = "https://discord.com/api/v10"
DISCORD_TOKEN_URL = "https://discord.com/api/oauth2/token"


@dataclass(frozen=True)
class Settings:
    discord_bot_token: str
    discord_client_id: str
    discord_client_secret: str
    signing_key_b64: str          # PKCS8 DER base64, server-only
    db_path: str
    packs_dir: str = ""           # empty -> <dirname(db_path)>/packs
    bind_host: str = "127.0.0.1"
    bind_port: int = 8091
    log_level: str = "info"

    def resolved_packs_dir(self) -> str:
        if self.packs_dir:
            return self.packs_dir
        if self.db_path == ":memory:":
            return os.path.abspath("data/packs")
        return os.path.join(os.path.dirname(os.path.abspath(self.db_path)), "packs")


def load_settings() -> Settings:
    return Settings(
        discord_bot_token=os.environ.get("DISCORD_TOKEN", ""),
        discord_client_id=os.environ.get("DISCORD_CLIENT_ID", ""),
        discord_client_secret=os.environ.get("DISCORD_CLIENT_SECRET", ""),
        signing_key_b64=os.environ.get("ESPECTRAL_ID_SIGNING_KEY", ""),
        db_path=os.environ.get("ESPECTRAL_ID_DB", "data/espectral-id.db"),
        packs_dir=os.environ.get("ESPECTRAL_ID_PACKS_DIR", ""),
        bind_host=os.environ.get("ESPECTRAL_ID_HOST", "127.0.0.1"),
        bind_port=int(os.environ.get("ESPECTRAL_ID_PORT", "8091")),
        log_level=os.environ.get("ESPECTRAL_ID_LOG", "info"),
    )
