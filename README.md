# Espectral Client

Open-source Minecraft launcher for [Espectral](https://espectral.uhce.top). Built natively in **[Blood](https://github.com/anomalyco/blood)** (`blood/`, **Blood 0.0.30**, Direct3D 12 + DirectWrite on Windows, Vulkan/wgpu-native with automatic `--software` Mesa lavapipe fallback on Linux) in Spanish and English — no WebView, no Electron, no Node.js runtime, and an **~9.1 MiB** static-CRT Windows executable (**~9.5 MiB** installer, 8× smaller than the legacy v1.14 build).

Licensed **GPL-3.0** (see [LICENSE](LICENSE)). The legacy v1.14 release train was removed from `main` after the Blood cutover and remains archived at tag [`v1.14-rust-lts`](https://github.com/hensito701/espectral-client/releases/tag/v1.14-rust-lts).

---

## What it does

- **Launches Minecraft across loaders:** Vanilla, Fabric, NeoForge, and Forge (1.8.9 through 26.4), plus native engines **Mako** (1.8.9 PvP beta), **Horizon Native (WIP)** (Rust, 26.3 / 26.4.1), and **Falcon Native (C++20)** (26.3 / 26.4).
- **Self-contained provisioning:** downloads and SHA-1/SHA-256 verifies versions, libraries, assets, natives, and pinned FFmpeg directly from official manifests — no other launcher required.
- **Automatic Java management:** provisions the right Eclipse Temurin runtime (Java 8 / 16 / 17 / 21 / 25 per Minecraft version).
- **Mods, packs & shaders:** explores and installs Modrinth mods, resource packs, shaders, and `.mrpack` modpacks (with SHA-1 verification and export), plus one-click performance presets and in-place Minecraft version/loader upgrades with automatic backups.
- **Cross-instance settings transport:** carries over keybinds, mouse/control ergonomics, audio sliders, FOV/GUI/gamma, and your multiplayer `servers.dat` (lossless NBT merge preserving server icons) into new instances — including **Horizon (WIP)** — with optional pre-launch auto-sync, while leaving renderer/graphics configs untouched.
- **External launcher import:** imports instances, saves, mods, resource packs, `options.txt`, and `servers.dat` from `.minecraft`, Prism Launcher / MultiMC, Modrinth App, CurseForge, Lunar Client, and Feather.
- **Local Singleplayer Servers:** optionally host local 26.3/26.4 worlds on **BeichenMC** (MIT) or **Calcite** (AGPL-3.0) with atomic bidirectional world sync and pre-flight ZIP backups.
- **Accounts, presence & identity:** Microsoft accounts (device-code sign-in), offline accounts, Discord Rich Presence (native IPC), live Discord OAuth2 PKCE linking & `⚛` Espectral presence badges, 3D Skin Atelier, and server GeoIP region flags.
- **OS integration & safety:** `.mrpack` file association and `espectral://` deep links with single-instance handoff, 30-day instance trash, playtime tracking, screenshot gallery, desktop shortcuts (`espectral-client --launch <name>`), and audited update verification (Windows CNG `bcrypt.dll` + Cure53-audited Monocypher v4.0.2 on Windows; OpenSSL `libcrypto.so.3` on Linux).
- **Optional agent access (MCP):** a local stdio MCP server (`espectral-client --mcp`) for driving menus, captures, and tests safely on your machine. See [docs/agent-access.md](docs/agent-access.md).

### Faster boot on Java 25

On instances running on the Java 25 tier, the launcher trains and reuses an Ahead-of-Time cache ([JEP 483](https://openjdk.org/jeps/483) / [JEP 514](https://openjdk.org/jeps/514)), keyed by game version, Java build, JVM flags, and OS/architecture. A cache is only reused after a proof log confirms the JVM linked it, and it retrains automatically when the classpath changes.

Measured on a Windows machine, this cut time-to-main-menu by roughly 13–19% compared to the same instance without AOT. Boot time depends heavily on your hardware, disk, and installed mods — treat that figure as one data point, not a promise.

### Espectral client mod

`branding-mod/` is a small Fabric mod, built from this repo, that provides a title-screen hook, an in-game toggle menu, and a versioned config file shared with the launcher (`<instance>/config/espectral-client.json`). Zoom, fullbright, and no-fog are built into the mod and apply live — no third-party jars, no restart.

Plus `branding-mod-nf/`, a brand-only NeoForge companion (MC 1.21.1) that reports `espectral:neoforge:<version>` on the `minecraft:brand` handshake, and `branding-mod-forge189/`, the Espectral Menu port to Forge 1.8.9.

---

## Install

**Users:** download the installer from [espectral.uhce.top/client](https://espectral.uhce.top/client) and run it:
- **Windows:** `EspectralClient_<version>_x64-setup.exe` (~9.3 MiB, static CRT — no VC++ Redistributable, Node.js, or WebView2 needed)
- **Linux (Debian 12+ / Ubuntu 22.04+):** `espectral-client_<version>_amd64.deb` (~11.7 MiB, bundles `libwgpu_native.so` and `--software` Mesa lavapipe fallback)

The Windows installer is not Authenticode-signed, so Windows SmartScreen may warn on first run. In-app updates are cryptographically verified with Minisign Ed25519 signatures.

---

## Build from source

Requirements: **[Blood 0.0.30](https://github.com/anomalyco/blood/releases/tag/v0.0.30)**, **Clang 19 / LLD 19 / LLVM 19**, and on Linux: `wgpu-native` (`v29.0.1.1` headers + `libwgpu_native.so`), Wayland/X11/XKB/FreeType/HarfBuzz/Fontconfig/Vulkan dev libraries, `libcurl4`, and `libssl3`.

```bash
git clone https://github.com/hensito701/espectral-client.git
cd espectral-client
./blood/scripts/blood-run.sh check           # type & ownership check
./blood/scripts/blood-run.sh test --release  # full release test suite (273 tests)
./blood/scripts/build.sh                     # release binary -> blood/dist/espectral-blood
```

| Task | Command |
|---|---|
| Typecheck workspace | `./blood/scripts/blood-run.sh check` |
| Full release test suite | `./blood/scripts/blood-run.sh test --release` |
| Lint workspace packages | `./blood/scripts/blood-run.sh lint core/ skin3d/ launch/ platform/ resolve/ app/` |
| Build Linux binary | `./blood/scripts/build.sh` (`--dev` for dev build) |
| Cross-build Windows x64 D3D12 exe (static CRT, via `xwin` + `clang-19` + `lld-link-19`) | `./blood/scripts/build-windows.sh` |
| Windows NSIS installer | `./blood/scripts/build-windows-installer.sh --release-layout` (`--unsigned` without signing key) |
| Linux `.deb` package | `./blood/scripts/build-linux-deb.sh --release-layout` (or `build-linux-deb-compat.sh` for Debian 12 `glibc <= 2.36`) |
| Suite registry JS test | `node --test tests/suite-registry.test.mjs` |
| Client mod (Fabric, Java 21) | `cd branding-mod && ./gradlew build` |
| Brand companion (NeoForge, Java 21) | `cd branding-mod-nf && ./gradlew build` |
| Espectral Menu (Forge 1.8.9, JDK 17-21 + JDK 8 toolchain) | `cd branding-mod-forge189 && JAVA_HOME=<jdk-17-to-21> ./gradlew build -Porg.gradle.java.installations.paths=<jdk8>` |
| Rebuild + stage mod jars | `npm run deploy:mod` |

### Environment knobs

- `ESPECTRAL_DATA_DIR` — overrides the launcher data directory (`%LOCALAPPDATA%\espectral-client` on Windows, `~/.local/share/espectral-client` on Linux).
- `BLOOD_UI_FORCE_WARP=1` — forces Direct3D 12 WARP software rasterization on Windows.
- `espectral-client --software` — forces Mesa lavapipe software Vulkan on Linux.
- Logs are written to `<data>/logs/launcher.log`.

### Packaging & signing

| Platform | Script | Output |
|---|---|---|
| Windows | `blood/scripts/build-windows-installer.sh --release-layout` | `build/windows/EspectralClient_<ver>_x64-setup.exe` (+ `.sig`) |
| Linux | `blood/scripts/build-linux-deb.sh --release-layout` (CI builds inside `debian:bookworm` with `--max-glibc 2.36`) | `build/linux/espectral-client_<ver>_amd64.deb` (+ `.sig`) |
| Signing | `scripts/sign-update.sh <file>` | `<file>.sig` (Minisign Ed25519 signature) |

Both installers are drop-in upgrades for v1.7–v1.14 Rust + Slint installations: same install paths, same data directory, same update feed (`espectral.uhce.top/client/latest.json`), and the same Minisign public key.

---

## Architecture

```
┌────────────────────────────── blood/ (Blood 0.0.30 workspace) ─────────────────────────┐
│  app/       espectral.app      — Native GPU UI (D3D12 / wgpu), pages, worker, IPC, MCP │
│  resolve/   espectral.resolve  — Mojang/Fabric/NeoForge/Forge/Mako/Horizon (WIP),      │
│                                  Modrinth, .mrpack, imports, prefs sync, GeoIP,        │
│                                  FFmpeg, Discord OAuth2/presence, local servers,       │
│                                  loopback mod bridge (127.0.0.1:4199), updater         │
│  launch/    espectral.launch   — JVM argv builder, JEP 483 AOT training, runner, logs  │
│  core/      espectral.core     — Config, accounts, instances, paths, ES/EN i18n        │
│  skin3d/    espectral.skin3d   — CPU 3D skin renderer for the Skin Atelier             │
│  platform/  espectral.platform — WinHTTP / libcurl, native dialogs, Discord IPC,       │
│                                  LZMA, audited crypto (Win CNG + Monocypher / OpenSSL) │
└──────────────┬─────────────────────────────────────────────────────────────────────────┘
               │ spawns java / mako / horizon (game outlives the launcher)
┌──────────────▼──────────────┐     ┌────────────────────────────────────────────────────┐
│ Minecraft (Java / Native)   │◄───►│ Espectral client mod (branding-mod/)               │
└─────────────────────────────┘     └────────────────────────────────────────────────────┘
```

- **`blood/`** — the active v1.15.0+ native Blood codebase (`core/`, `platform/`, `skin3d/`, `resolve/`, `launch/`, `app/`).
- **`branding-mod/`** — shared Java source with per-version overlays behind a compatibility shim. Supporter cosmetics are built from `branding-mod/cosmetics/` via `npm run cosmetics:build`; see [docs/cosmetics-pipeline.md](docs/cosmetics-pipeline.md).
- **`branding-mod-nf/`** — brand-only NeoForge companion (MC 1.21.1).
- **`branding-mod-forge189/`** — Espectral Menu port for Forge 1.8.9.
- **`assets/shared/`** — shared Suite feature registry (`suite-registry.json`) and cosmetics catalog (`cosmetics-catalog.json`) consumed by the client mods, sync scripts, and `espectral-id`.

---

## Data directory

`%LOCALAPPDATA%\espectral-client` on Windows, `$XDG_DATA_HOME/espectral-client` (usually `~/.local/share/espectral-client`) on Linux. Override with `ESPECTRAL_DATA_DIR`. Accounts, instances, AOT caches, and settings carry over cleanly from previous versions.

```
data/
├── config.json              # settings + accounts
├── instances/<name>/        # one directory per instance (its gameDir)
│   ├── instance.json        # metadata (version, loader, RAM, sync_prefs_from)
│   ├── config/espectral-client.json
│   ├── mods/                # .jar / .jar.disabled
│   ├── options.txt
│   └── servers.dat
├── versions/  libraries/  assets/    # Mojang content
├── runtimes/jdk-<major>/    # downloaded Temurin JDKs, FFmpeg, local servers, Horizon/Mako
└── cache/                   # resolver + AOT caches (regenerable)
```

---

## Microsoft sign-in

The launcher ships with a public Azure application ID (a client ID is not a secret). Offline accounts always work, and power users can supply their own client ID — see [docs/msa-byo-client-id.md](docs/msa-byo-client-id.md).

Account credentials stay on your machine. See [SECURITY.md](SECURITY.md).

---

## Contributing

Issues and pull requests are welcome. Before opening a PR, run:

```sh
./blood/scripts/blood-run.sh check
./blood/scripts/blood-run.sh test --release
node --test tests/suite-registry.test.mjs
```

CI runs Linux `debian:bookworm` checks/tests/`.deb` packaging (verifying `libc6 <= 2.36`), Windows x64 static-CRT cross-builds + PE import audits + NSIS packaging, and the JS suite registry checks.

## License

GPL-3.0 — see [LICENSE](LICENSE). Bundled third-party mods and vendored Cure53-audited [Monocypher](https://monocypher.org) (CC0 / BSD-2-Clause) keep their own licenses; `fabric-loader` is Apache-2.0.
