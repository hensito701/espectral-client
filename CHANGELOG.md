# Changelog

All notable changes to Espectral Client. Format loosely follows [Keep a Changelog](https://keepachangelog.com/).

## [1.17.3] - 2026-12-31

### Added
- **In-game Liquid Glass toggle (`Espectral Suite` / `Right Shift`):** added a **Liquid Glass: ON / OFF** button beside **Suite: On** in the Suite header (`ClientConfig.setHudTheme`) that toggles `personalization.hud_theme` between `"liquido"` and `"cristal"` live without restarting (`1.21.1`–`26.4.1`; full blur/refraction on `26.3`–`26.4.1`).
- **Launcher in-game menu & HUD style picker (`Settings → Appearance`):** added a 5-option chip row (`Crystal`, `Gold`, `Minimal`, `Pixel`, **`Liquid Glass`**) that saves `hud_theme` in launcher config and immediately patches `config/espectral-client.json` across existing Fabric instances (live-reloading running games in ~1 s). On launch, the launcher only seeds `hud_theme` when unset so in-game toggles are never overwritten.

## [1.17.2] - 2026-12-31

### Changed
- **Launcher:** Home keeps wallpapers in proportion as you resize the window. Both themes now feature a frosted play dock, sharper pixel lettering and clearer controls. Open **Instances** directly from the top bar and spot the selected instance in a more compact grid.

## [1.17.1] - 2026-12-31

### Added
- **Real dropdown pickers & New Instance wizard polish:** replaced the click-to-cycle `▾` buttons in **New Instance (3/3)** and **Instance Hub → Config** with real translucent glass dropdown menus (monogram tiles, `loader · version`, active checkmark, **None / Ninguna** clear row, scroll cap, `Esc` and `×` close, plus click-outside dismissal in the wizard), dimmed empty wizard input placeholder text, and added **`26.4.1`** next to `26.4` in the step `1/3` version chips.
- **Visible draggable scrollbar overlay:** added a translucent scrollbar rail + thumb to the main scrollable viewports (including Instance Hub) supporting left-click track jumping and thumb dragging with hover/drag highlight and a `0.25` pt idle deadband. *(Note: browser-style middle-click drag auto-scroll awaits middle-button event support in Blood's `pkg/ui` desktop shells.)*

### Fixed
- **`espectral-menu` & `fabric-api` staging on Minecraft `26.4.1` Fabric:** added a Fabric-only year-drop fallback (`YY.N.P` → `YY.N` for `major >= 26`) so `26.4.1` resolves `espectral-menu-26.4-*.jar`, added `26.4.1` to `has_bundled_branding` and `branding.json`, and pinned 7 Modrinth-verified `26.4.1` Fabric mods (`sodium`, `iris`, `immediatelyfast`, `lithium`, `ferrite-core`, `modmenu`, `fabric-api` `0.170.1+26.4.1`).
- **Surprise second Minecraft window after exit (AOT auto-training):** gated automatic background AOT cache training (both clean-exit auto-train and refusal retrains) to Fabric instances with an enabled `espectral-menu-26.*.jar` and no enabled `antimatter*.jar`, since only `26.1`–`26.4` ship `AgentHiddenWindowMixin` and Antimatter calls `SDL_ShowWindow` directly during startup. The manual **Train AOT cache** button in the Hub remains available.

## [1.17.0] - 2026-12-31

### Added
- **Liquid Glass HUD & UI (`espectral-menu`):** added real-time Liquid Glass blur/refraction renderer and `liquido` HUD theme support for Minecraft `26.3` / `26.4`, along with matching backdrop and theme refinements across `1.15.2`–`26.4`.
- **Opt-in Antimatter `0.6.1` performance profile:** added a one-click **Install Antimatter** card in the Mods Presets tab for Minecraft `1.21.1` and `26.4.1` (Fabric & NeoForge). Downloads directly from `antimatter.rip` with strict SHA-256 verification (never bundled), non-destructively disables conflicting mods (Sodium, Iris, Lithium, FerriteCore, etc.), seeds `config/antimatter.properties` with `firstBoot=false` and `video.goal=custom` so user render/simulation distances are preserved, and adds Antimatter conflict warnings to the mod compatibility checker. *(Note: `26.4.1` Vulkan stability is still experimental on some GPUs.)*

### Fixed
- **`espectral-menu` `1.21.1` entrypoint:** fixed `fabric.mod.json` pointing to `EspectralMenu` instead of `EspectralClient` (`ClientModInitializer`). *(Note: `espectral-menu-1.21.1` still has a pre-existing missing mixin refmap affecting `LightmapFullbrightMixin` when staged on `1.21.1`.)*

## [1.16.5] - 2026-12-29

### Fixed
- **Broken main menu textures & raw translation keys on Fabric 26.4 (missing `fabric-api`):** `espectral-menu` relies on Fabric API's resource loader to expose its sprites (`scrim`, `glow`, `logo`) and `lang/*.json` files. The launcher now automatically installs the pinned `fabric-api` (when online and not manually disabled) before staging `espectral-menu` on Fabric launches, and skips/removes enabled `espectral-menu-*.jar` when `fabric-api` is absent (offline, unpinned, or user-disabled) so Minecraft never shows missing-texture checkerboards or raw `espectral.menu.*` keys.

## [1.16.4] - 2026-12-28

### Fixed
- **BeichenMC local singleplayer worlds (`Missing data asset 'registries.json'`):** the local-server supervisor now automatically runs `beichenmc --extract --accept-eula --data-dir <vanilla-data>` on first launch (using Espectral's managed Temurin JDK 25 via `JAVA_HOME` + `PATH`), verifies both `meta.json` and `data/registries.json`, and forwards `BEICHEN_ACCEPT_EULA=1` cleanly to BeichenMC.
- **Cross-instance options translation (Vanilla / Horizon ↔ Falcon):** settings sync now reads/writes `falcon_options.txt` for Falcon instances with full format translation (integer degree FOV `30..110`, indexed `soundCategory_0..10`, unquoted `mainHand`/`soundDevice`, integer enums, and pipe-separated `resourcePacks`), hardens Horizon targets with `version:5141` so legacy data-fixers never drop settings, and shows `falcon_options.txt` in the Hub Config inspector.

## [1.16.3] - 2026-12-28

### Fixed
- **Falcon data tables extraction (`EntryTooLarge`):** raised the ZIP entry inflation limit for `falcon-data-26.3.zip` from 32 MiB to 256 MiB (`gameplay-facts.json` inflates to 55.7 MB), and skip re-unpacking `client.jar` when `assets/minecraft/textures` and `data/minecraft` are already extracted.

## [1.16.2] - 2026-12-28

### Fixed
- **Portable `x86-64` CPU baseline for Windows and Linux release builds:** fixed an `Illegal instruction` (`SIGILL`) crash on non-AVX2 CPUs (such as Intel Celeron N3060 Chromebooks and older pre-Haswell laptops) by compiling release binaries with `BLOOD_CPU=x86-64` / `-march=x86-64` instead of `x86-64-v3`.

## [1.16.1] - 2026-12-28

### Changed
- Merged the `v1.15.1` stale `ui.port` startup fix into the `v1.16.x` Falcon Native release train so both Windows and Linux packages carry both updates.

## [1.16.0] - 2026-12-28

### Added
- **Falcon Native (C++20) support for Minecraft 26.3 / 26.4:** adds Falcon (`itarqos5/Falcon`) as a selectable zero-JVM native engine in the New Instance Wizard and Version Changer. Automatically downloads and SHA-256 verifies official Falcon releases (`v1.5.0`+), extracts the embedded licensed `Falcon` client cleanly in pure Blood (PE32+ `RT_RCDATA/FALCON_CLIENT` on Windows, embedded ELF64 on Linux), reuses Espectral's shared Mojang cache to unpack `assets/` and `data/` without needing a JDK, provisions Falcon's SHA-256-verified data tables, caches warm launches via `installed.json`, and hands off Microsoft sessions securely via `FALCON_MC_TOKEN` environment variable (never in `argv` or logs).

## [1.15.1] - 2026-12-24

### Fixed
- The launcher opens at normal speed again after a crash or a forced close. On Windows, the next start used to take about half a second longer while it tried to reach the copy that had died.

## [1.15.0] - 2026-12-24

### Changed
- **Full cutover to native Blood (`0.0.19`) engine & GPU UI.** Replaces the previous Rust + Slint desktop build (`v1.14-rust-lts`) with a single static-CRT Blood executable — **8.3× smaller Windows `.exe`** (`8.1 MiB` vs `67.0 MiB`), **2.5× smaller Windows installer** (`9.1 MiB` vs `22.4 MiB`), **2.4× smaller Linux `.deb`** (`11.4 MiB` vs `27 MiB`), `0.00%` idle CPU, Direct3D 12 + DirectWrite on Windows (with WARP software fallback), and Vulkan/`wgpu-native` on Linux (with `--software` Mesa lavapipe fallback).
- **Drop-in upgrade for `v1.14.x` users:** keeps the same install directory, `%LOCALAPPDATA%\espectral-client` / `~/.local/share/espectral-client` data layout, Minisign update feed, and all accounts, instances, and AOT caches untouched.

### Added
- **Horizon Native (WIP) support for Minecraft 26.3 / 26.4.1:** downloads and SHA-256 verifies Horizon releases, auto-downloads the required Mojang server jar for `horizon-prepare --server-jar`, uses fast zero-Java `--check` on warm launches, and passes sessions securely via `--session-stdin`.
- **Cross-instance settings & server list transport:** New Instance Wizard automatically offers to carry over keybinds, mouse/control settings, audio sliders, FOV/GUI/gamma, and your multiplayer `servers.dat` (lossless NBT merge preserving server icons) from your most recently played Minecraft instance — including into Horizon (WIP) while protecting renderer/graphics settings. Instance Hub → Config also adds a 1-click **Copy / Sync Settings** card with optional **Auto-sync before launch** (`sync_prefs_from`) and automatic `.bak` backups.
- **Audited Windows updater cryptography:** vendored Cure53-audited **Monocypher v4.0.2** (`BLAKE2b-512` + RFC 8032 `Ed25519`) paired with Windows CNG `bcrypt.dll` (`SHA-256`), and Linux OpenSSL `libcrypto.so.3` for all three primitives.
- **Full v1.14.2 feature parity in Blood:** live local BeichenMC / Calcite singleplayer server supervisor + atomic bidirectional world sync, live Discord OAuth2 PKCE + presence publisher/poller, external launcher importers (`.minecraft`, Prism/MultiMC, Modrinth App, CurseForge, Lunar, Feather), pinned FFmpeg provisioning, `ESPGEO1` GeoIP server flags, in-place Minecraft version/loader upgrades, `.mrpack` CLI handoff, and `espectral://` single-instance IPC.

## [1.14.2] - 2026-12-19

### Fixed
- Minecraft 26.4 with Fabric no longer pops up and closes when the launcher prepares its startup cache in the background. Hidden agent launches also stay hidden.

## [1.14.1] - 2026-12-15

### Fixed
- Fixed a startup crash on Minecraft 26.4 with Fabric when Espectral Menu tried to draw the HUD. Update the launcher and start your existing instance again.

## [1.14.0] - 2026-12-12

### Added
- **Mako Native (Beta) for Minecraft 1.8.9 PvP.** Choose Mako when creating a separate instance on x64 Windows or Linux. Forge stays selected by default. Espectral downloads and verifies Mako 0.1.27 on first play and reuses your Minecraft assets.
- Mako requires a Microsoft account that owns Minecraft Java Edition and a DX12 or Vulkan GPU. Use Java instances for Forge mods, Anvil worlds, Espectral Suite, MCP and FFmpeg capture.
- On machines with up to 8.5 GiB of RAM, Mako starts with VSync, a 60 FPS limit and a 128 MiB chunk cache. The cache is disabled at 4 GiB or less. You can change these defaults in Mako.

## [1.13.2] - 2026-12-09

### Fixed
- **`Connection refused: getsockopt` when joining a local Rust server.** Guarded the `ConnectScreen.startConnecting(...)` handoff so Mojang's internal synchronous `mc.disconnect(...)` no longer triggers local-server teardown 280 ms before the client opens the loopback TCP socket; also cleans up cleanly if the player cancels while connecting.
- **Frozen-looking `35%` progress during BeichenMC's first-run vanilla data extraction.** Streamed `beichenmc --extract` output with live progress (`35% → 53%`), cancellation support, and a per-second elapsed timer on the connecting screen so one-time extraction (`~30–60s`) stays visibly active.
- **Clearer error for `0xC000001D` (`STATUS_ILLEGAL_INSTRUCTION`) backend crashes.** Surfaces a readable CPU instruction / AVX-512 explanation (such as Calcite `beta-3` on non-AVX-512 CPUs) instead of a raw decimal exit code.

## [1.13.1] - 2026-12-09

### Improved
- **Local Singleplayer Server selector on Create New World & Select World (MC 26.3 / 26.4).**
  - Added a brand-styled 3-pill segmented toggle (**Vanilla** amber · **BeichenMC** crimson · **Calcite** emerald) directly inside Minecraft's **Create New World** screen (right above the footer buttons, visible across *Game / World / More* tabs even on fresh installs with 0 worlds) and upgraded **Select World** to the same centered 3-pill toggle below the search bar.
  - Creating a brand-new world with **BeichenMC** or **Calcite** selected now saves the full vanilla world configuration directly (`level.dat`, `world_gen_settings.dat`, `game_rules.dat`, and any selected `datapacks/`) and boots straight into the Rust server without spinning up Mojang's Java integrated server.

## [1.13.0] - 2026-12-09

### Added
- **Local Singleplayer Server Hosting (`BeichenMC` & `Calcite` — experimental, MC 26.3 / 26.4).**
  - **In-game Singleplayer engine selector:** host any local singleplayer world directly from Minecraft's Singleplayer screen on **BeichenMC** (MIT) or **Calcite** (AGPL-3.0) instead of Mojang's Java integrated server, with automatic loopback startup, one-time per-engine EULA consent, live boot status, Esc pause parity (`/tick freeze` / `/tick unfreeze`), automatic pre-flight zip backups (keeping the last 3), clean shutdown teardown, and bidirectional player data sync (`level.dat` / `singleplayer_uuid` & `players/data/*.dat`).
  - **Settings → Advanced → Local Servers:** download, update, and roll back local server engines with trust-first update policy (`Notify` by default, optional `Manual` / `Auto`), dual SHA-256 checksum verification, and a custom local binary override for development builds.
- **Minecraft 26.4 support.**
  - **Full Espectral Suite for Minecraft 26.4 (Fabric):** rebuilt `espectral-menu-26.4` against Minecraft 26.4 final (handling 26.4's `GuiPipeline`, protected `AbstractWidget.visible`, removed `isHoveredOrFocused`, and updated `SimpleSoundInstance.forUI`).
  - **26.4 Performance preset & default instance:** pinned the released 26.4 Fabric performance stack (Sodium 0.9.4, Iris 1.12.3, ImmediatelyFast 1.18.0, Lithium 0.27.0, Fabric API 0.169.2) and switched new default installs (`Espectral default`) to **Minecraft 26.4**. Unpinned dynamic resolution now also tolerates optional companion mods lagging behind a fresh Minecraft release as long as the core `fabric-api` + `sodium` pair is published.

### Fixed
- **JDK 25 AOT `EXCEPTION_ACCESS_VIOLATION` crash in G1 GC (`jvm.dll` / `TypeStackSlotEntries::clean_weak_klass_links`).**
  - Disabled JEP 515 AOT method-profile record/replay (`-XX:-AOTRecordTraining -XX:-AOTReplayTraining`) on JDK 25+ AOT launches while keeping JEP 483 AOT class loading & linking (`Using AOT-linked classes: true`). Existing AOT caches automatically mark stale and retrain cleanly without archived `MethodData` profiles.
  - Added automatic AOT cache self-healing on exit: if HotSpot ever crashes natively inside `jvm.dll`/`libjvm` while `-XX:AOTCache` is active, the launcher invalidates that cache immediately so the next launch never crash-loops, and crash diagnostics now identify AOT JVM crashes explicitly.
- **Version Armory Java badge for 26.x.** Modern 26.x releases and `26w*` snapshots now display Java **25** instead of 21 in the Versions view.

## [1.12.1] - 2026-12-04

### Improved
- **Invisible, self-maintaining AOT (zero setup required).** Players no longer need to know about or manually trigger AOT
  to get fast Minecraft 26.x boot times:
  - **Invisible background training.** On Minecraft 26.1–26.3, AOT training now hides the SDL3/GLFW window and exits
    cleanly once `LoadingOverlay` finishes (`espectral-menu`), writing the full cache in ~25 s with zero window popup or
    focus steal.
  - **Automatic startup self-healing.** Ten seconds after the launcher opens (when idle and no game is running), any
    locally installed JDK 25+ Fabric/Vanilla instance whose AOT cache is missing, stale (e.g. after a FreeType,
    Fabric Loader, or launcher update), or refused by the JVM is retrained silently at below-normal priority — yielding
    immediately if you press *Jugar*.
  - **Refusal detection & post-create warming.** If the JVM refuses an on-disk AOT cache at boot, the launcher now
    detects it from the proof log and schedules a retrain on exit. Newly created AOT-capable instances also train their
    cache automatically right after seeding (`resolver::install_instance` now defaults `aot_auto_train` to `true`).
  - **No Vanilla/Fabric cache collisions.** Vanilla and Fabric instances of the same Minecraft version now use separate
    AOT cache keys so they never clobber and ping-pong retrain each other (existing Fabric caches stay valid).
  - **Low-disk-space safety.** Training skips cleanly when the AOT volume has less than 512 MB free and cleans up any
    leftover `.aot.config` intermediate file.
- **Much faster pre-spawn (`Jugar` → Minecraft launching).**
  - **Granular fingerprint & fast asset verification.** Updating a single library, FreeType native, or Fabric Loader
    no longer re-hashes all 5,000+ unchanged game assets; and when assets do need verification, content-addressed
    objects already on disk with matching byte size are pre-filtered in ~115 ms instead of ~5–6 s (~45× faster;
    `force_verify` still checks full SHA-1s).
  - **Faster auth & identity on launch.** Concurrent MSA startup prewarm and launch now share a single-flight refresh,
    JDK/Fabric/account resolution overlap concurrently, identity grants prewarm in the background at startup, and a
    revoked `401` identity token no longer stalls every launch on a doomed HTTP round-trip.
  - **Cold-boot page-cache prewarm & earlier menu background decode.** On PCs with >8.5 GiB RAM, the launcher gently
    warms the OS page cache for the top instance's `game.aot`, client jar, and mods 2 s after startup; in-game,
    `MenuBackground` starts decoding on the first client tick instead of waiting for the title screen to appear.

## [1.12.0] - 2026-12-02

### Added
- **Full Espectral Suite for Minecraft 1.15.2 & 1.16.5 (Fabric & Vanilla).** All 18 Espectral Suite features —
  custom title screen, in-game Espectral Menu, live HUD editor (FPS, coordinates, armor, potions, keystrokes, CPS,
  reach, toggle sprint/sneak, ping, server, clock, session), 3D cosmetics & emotes wheel, in-game media player,
  macros, chat heads, tab heads, GeoIP server flags, Ruta Espectral relay support, Espectral badges, zoom,
  fullbright, no-fog, and standalone built-in assets (no Fabric API required) — are now bundled for both
  **1.15.2** and **1.16.5** on **Fabric** and **Vanilla**.
- **Isolated Vanilla Suite bootstrap.** Launching a Vanilla 1.15.2 or 1.16.5 instance with the Espectral Suite
  automatically boots Fabric Loader against an isolated `.espectral-suite/` folder while reporting the `vanilla`
  brand and keeping the instance's `mods/` directory untouched. Switching a Vanilla instance to a version without
  Vanilla Suite support cleans up `.espectral-suite/` automatically.

## [1.11.0] - 2026-12-02

### Added
- **Staff Event Instances (publish & instant chat link).** Discord staff members (Helper, Mod, and Admin guild roles)
  get a gold *Publicar evento* action right inside any instance page. Configure and test a modded instance locally
  (including Forge 1.12.2 + Twilight Forest or any supported Minecraft/loader combo), choose what to include, and
  publish it directly to Espectral. Immediately upon publishing, the share link (`https://espectral.uhce.top/pack/<slug>`)
  is copied to the clipboard alongside one-click buttons to copy the link or a formatted Discord announcement for
  `#uhcs-eventos`. Re-publishing the same slug bumps the revision automatically so players can update in place while
  keeping their worlds.
- **Event Instances catalog in `#/instances`.** All players see published official Staff Event Instances right inside
  the launcher with Minecraft version, loader, mod count, size, and author — ready to install or update in 1 click
  with SHA-256 verification against the official catalog.
- **1-click Discord chat links (`espectral://install-pack/<slug>`).** Sharing `https://espectral.uhce.top/pack/<slug>`
  renders a rich OpenGraph card in Discord and opens a landing page that automatically invokes Espectral Client
  (registered per-user on Windows by both the installer and launcher startup, and on Linux via `.desktop`), popping
  up a 1-click install/update dialog right inside the client.

## [1.10.0] - 2026-12-02

### Added
- **Screenshots tab.** Each instance page has a *Capturas* tab with the pictures you take in game (F2), newest
  first. Click one to see it large, move to the previous or next, open it in your system viewer, or delete it.
  Thumbnails load a page at a time, so an instance with hundreds of screenshots stays light.
- **Share an instance.** *Compartir* on the instance page saves a `.mrpack` file that anyone can import in Espectral
  Client or another launcher that reads Modrinth modpacks. Mods, resource packs and shaders found on Modrinth are
  stored as download links, so the file stays small; the rest travels inside it. You choose whether to include mod
  settings, resource packs, shaders, game settings and the server list. Your worlds, your account and your cosmetics
  are never included.
- **Duplicate an instance.** *Duplicar* makes a copy with its mods, settings, worlds and packs, to try changes
  without risking the original. Not available while that instance is running.
- **Playtime.** Instance tiles and the instance page show how long you have played and when you last did. The
  count starts with this version, runs from the moment the game opens, and also covers sessions that end while the
  launcher is closed.
- **Papelera.** A deleted instance used to stay on disk forever with no way back. The instances page now lists
  deleted instances with their size: *Restaurar* brings one back, *Borrar* and *Vaciar papelera* remove them for
  good. Anything deleted more than 30 days ago is removed automatically when the launcher starts, including
  instances deleted with earlier versions.
- **Desktop shortcut per instance.** *Acceso directo* on the instance page puts an icon on the desktop that opens
  the launcher and starts that instance (`espectral-client --launch <instance>`). It also works while the launcher
  is already open.
- **Find and sort instances.** With more than three instances the page shows a search box and a
  *Recientes / Nombre* switch. A star on each tile pins it to the top.
- **Disk space per instance.** The instance page shows what the instance uses, split into worlds, mods,
  screenshots, packs and logs, with a button that deletes old logs and crash reports.
- **A notice when a slow launch is ready.** When the game takes more than half a minute to open, a system
  notification says it is ready, or that it failed. *Ajustes → Avisarme cuando el juego esté listo* turns it off.
- **Screenshot viewer:** arrow keys move to the previous and next picture, *Copiar* puts the image on the
  clipboard, and *Usar como fondo* makes it the launcher's background.
- **Playtime this week, counted live.** The instance page adds the session in progress to the total and shows
  the last seven days.
- **Update mods on launch** (per instance, off by default; Mods tab). Pinned mods are left alone, and a failed
  update never blocks Play.
- **Low disk warning.** Play warns when the launcher's disk has less than 2 GB free.
- **`espectral-client --import-lunar-account`** imports a Microsoft account from Lunar Client
  (`[--accounts <accounts.json>] [--username <name>]`).

### Fixed
- **Crisp play bar, buttons, pills, cards, and launch log at 125%/150% scaling.** On the OpenGL (`femtovg`)
  renderer, rounded containers with `clip: true` rendered their children into an offscreen bilinear-filtered FBO
  and blitted them back without pixel-grid alignment — blurring text and icons (and double-blurring nested buttons
  like *Jugar* / *Detener* and buttons inside cards). Removed unnecessary rounded `clip: true` across the shell,
  play bar, buttons, cards, modals, popovers, and drawers; fixed the play bar's top sheen radius and the unread dot
  on *Novedades*; snapped floating chrome to whole physical pixels; and set 1-physical-pixel hairlines (`1px /
  ui-scale`) so borders and dividers stay sharp at fractional display scales.

### Removed
- **The last JavaScript of the old engine.** `scripts/import-lunar-account.mjs` and the three modules it kept alive
  (`src/engine/{accounts,config,error}.mjs`) are gone; the command above replaces the script.

## [1.9.9] - 2026-11-29

### Added
- **Espectral Suite for every Fabric version from `1.21` through `26.3`.** Bundled Espectral Suite
  (`espectral-menu`) now covers all 17 Fabric releases (`1.21`, `1.21.1`, `1.21.2`, `1.21.3`,
  `1.21.4`, `1.21.5`, `1.21.6`, `1.21.7`, `1.21.8`, `1.21.9`, `1.21.10`, `1.21.11`, `26.1`,
  `26.1.1`, `26.1.2`, `26.2`, `26.3`), alongside NeoForge `1.21.1` and Forge `1.8.9`, via a
  multi-loader version-range `branding.json` manifest.
- **Automatic `mods/` backup on Minecraft version change.** Switching an instance's Minecraft
  version or loader now snapshots your existing `mods/` folder to
  `backups/mods-<previous-version>-<timestamp>/` before auto-updating, downgrading, or disabling
  mods for the new version.
- **Copy mods from another instance.** New **Copiar de otra instancia** / **Copy from another
  instance** modal on the Mods page lets you pick another instance and migrate its Modrinth mods
  automatically to the destination instance's Minecraft version and loader (or direct-copy when
  versions match), skipping already-installed mods and bundled Suite jars.

## [1.9.8] - 2026-11-28

### Added
- **Espectral Overlays pinned in Explore Modrinth.** The official **Espectral Overlays** Fabric mod
  (Minecraft `1.21–26.3`) now appears pinned at the top of Modrinth Explore and matching searches on
  compatible Fabric instances, marked with a gold **Fijado / Pinned** badge.

## [1.9.7] - 2026-11-24

### Security
- **Resource-pack font exploit (minecraft2shell) blocked.** Minecraft 1.20.5 and newer draw resource-pack fonts with
  FreeType, and a crafted font in a server resource pack could run code on your PC once you accepted the pack. Every
  version now launches with Mojang's patched FreeType 2.15.0, including 1.20.5–1.21.11 and 26.1–26.2, which Mojang has
  not republished. The first launch of each instance after the update checks its files again.

## [1.9.6] - 2026-11-22

### Added
- **Resource Packs and Shaders tabs.** The Mods page now has five tabs: Mods, Resource Packs, Shaders, Presets and
  Explore Modrinth (`#/mods?tab=packs|shaders|presets|modrinth`).
  - Resource Packs: the active stack in priority order (move up/down, toggle, delete) with each pack's picture,
    version, a compatibility pill for the instance's Minecraft version (old `pack_format`, `supported_formats` and the
    26.x `min_format`/`max_format` styles), what it changes (items, blocks, GUI, sky, font…) and how many textures it
    overrides or loses to a higher pack. Zips wrapped in an extra folder get a one-click *Corregir ZIP anidado*. Copy packs
    from another instance, check for updates and clear a bloated server-pack cache.
  - Shaders: a master switch, pick the active shader, one-click *Instalar Iris + Sodium* on Fabric, check for updates
    and jump to shader search.
- **Explore Modrinth v2.** Pick what to browse (Mods, Resource Packs, Shaders, Modpacks), sort (Relevance, Downloads,
  Followers, Updated, Newest), filter by categories, search all Minecraft versions and include server-only mods.
  Cards show the author, tags, a Client / Client+Server / Server badge and when the project was updated. Clicking a card
  opens a project window with its gallery, description and versions (install a specific version). Pasting a
  modrinth.com link opens that project; modpacks install as a new instance.
- **Mod updates.** *Buscar actualizaciones* checks every mod in one request; *Actualizar todo* updates them (keeping
  Sodium and Iris in step) and *Deshacer última actualización* puts the previous jars back. Update a single mod from
  its row, pin mods so they keep their version, and see each mod's icon.
- **Safer installs.** The install preview lets you choose the version and opt into optional companions, checks the new
  mod together with its dependencies and with any upgrades it needs, and warns when an installed mod declares the new
  one incompatible.
- **Fix it for me.** *Arreglar todo* on the Mods page and *Arreglar y jugar* in the pre-launch warning apply only safe
  fixes (enable or install a missing dependency, update an incompatible one, refresh Fabric Loader, disable server-only
  mods and older duplicates) and launch when nothing blocking is left.
- **Forge, NeoForge and 1.8.9 Forge checks.** The compatibility check now reads `mods.toml`, `neoforge.mods.toml` and
  `mcmod.info`: missing or disabled dependencies, Minecraft and loader version ranges, incompatible mods, duplicates and
  server-only mods. A jar for the wrong loader is flagged with a one-click switch or disable.
- **Crash diagnosis.** When the game crashes, the launcher explains the likely cause (mod conflict, Mixin failure,
  missing class, out of memory, graphics driver, resource pack, wrong Java), names the suspected mods and offers a fix
  and relaunch (disable the mod, more RAM, shaders off, pack off). *Copiar enlace mclo.gs* uploads the log only when
  you click it, with your user name, tokens and IP addresses removed.
- **Drag and drop.** Drop `.jar` mods, `.zip` resource packs or shaders (detected automatically) and `.mrpack` modpacks
  anywhere on the window.
- Turning off a mod that other mods need asks first; deleting a mod offers to remove libraries nothing uses any more.
- Importing a profile can copy its active resource packs too.
- Changing an instance's version warns which active resource packs will not fit the new version.

### Changed
- Modrinth search puts exact matches first when you type a query, prefers stable releases over betas and alphas,
  recognises installed mods by project instead of by file name, and hides server-only mods unless you ask for them.
- Warnings for mods that clash with Espectral features: BadOptimizations (fullbright), EntityCulling (cosmetics) and
  Dynamic FPS (capture).
- `.mrpack` imports follow the Modrinth spec: server-only files are skipped, `client-overrides/` is applied and mirror
  URLs are tried when the first download fails.
- The mod download cache stays under 128 MiB.

### Fixed
- Settings → Opciones avanzadas: the *Acceso para agentes* cards were blank in windows wider than 1100 px.
- Donaciones: in narrower windows the Discord card ran into the *Catálogo de Rangos y Servicios* heading.
- The delete dialog's "other mods depend on this" warning never appeared.

### Developer
- Faster builds: mold/lld linking, two-stage release scripts, `espectral-client-ui` no longer rebuilds on a version bump,
  `cargo test --profile dev` reuses build artifacts, leaner Slint codegen (no duplicated responsive subtrees, `EmojiBtn`,
  plain `Text` for static chrome), parallel Gradle branding builds (`deploy:mod --fast/--serial/--only`), opt-in fast
  NSIS dev installers. CI: prebuilt cargo-audit, mold, clippy skips the generated UI crate.

## [1.9.5] - 2026-11-22

### Added
- **Delete mods from the Mods page.** Every installed mod row now has a delete button with a
  confirmation dialog. If other active mods depend on the mod you are deleting, the dialog warns
  you before removing it.
- **Change mod versions (with companion updates).** Modrinth-tracked mods can now switch between
  release, beta and alpha builds directly from the Mods page. When you switch a mod that another
  installed mod pairs with (such as changing Sodium while Iris is installed, or vice versa), the
  launcher detects the matching companion build and updates both together safely.
- **Pre-flight Fabric compatibility check.** The launcher reads each Fabric mod's
  `fabric.mod.json` (including embedded jar-in-jar modules) and checks dependencies, version
  ranges, Minecraft / Fabric Loader / Java requirements, duplicates and `breaks`/`conflicts`
  before you launch:
  - **Mods page:** problem mods show red or yellow notes in Spanish/English with one-click fix
    buttons (*Actualizar Sodium (+ Iris)*, *Activar*, *Instalar Fabric API*, *Cambiar versión* or
    *Desactivar*), plus a summary banner and a **Problemas** filter chip.
  - **Explorar Modrinth:** checks the mod before committing it to your instance, letting you
    update outdated dependencies (and companions like Iris) together or warning you about
    conflicts before anything crashes.
  - **Before launching:** if blocking mod issues are present, the play bar flags them with a
    direct link to the Mods page, and pressing **Jugar** shows a clear warning modal (with an
    option to go fix them or play anyway).

## [1.9.4] - 2026-11-22

### Fixed
- **Novedades cards click again.** A post's title and author line open and close the post
  from anywhere on the card; only the text of an opened post can be selected and copied.
  The Microsoft/Offline line in the account switcher and popup notifications click normally
  too.
- **Background picker lines up.** The pictures fill the card in even columns under the
  "Imágenes" / "Cristal líquido" tiles, with the same gap everywhere.

## [1.9.3] - 2026-11-21

### Added
- **Background pictures.** The launcher now shows a picture behind everything, shaded like the
  in-game Espectral menu (darker edges and top/bottom shade, a little dimmer outside Home so
  lists stay readable). Five Espectral screenshots ship with it; the arrows on Home move between
  them, and Ajustes → Apariencia → Fondo del launcher lets you pick one, add your own pictures,
  or go back to the liquid-glass look.
- **Novedades.** A "Novedades" button in the top bar opens a panel with the latest posts from
  the Discord #noticias channel: title (the post's `#` heading, or its first paragraph), date,
  and a preview image; click a post to read it whole with its pictures, or open it in Discord.
  A red dot marks posts you haven't seen, and Home shows the newest one as a "Nuevo: …" line.
  After a launcher update, the first card lists what changed in that version. Posts are cached,
  so the panel still shows the last ones offline.
- **Community links.** Round buttons next to the "Espectral" logo open the website, X
  (@GamesEspectral) and the Discord.

### Changed
- **Jugar sits higher.** Home is one centred column: logo, greeting, server line and the play
  bar right under them, so the bar stays clickable when the bottom of the window is behind the
  taskbar. The greeting shows your skin's head next to your name.
  Over a background picture the greeting and server line are bolder and have a soft shadow,
  so they stay readable on bright spots.
- **Microsoft sign-in button** is dark (light in the light theme) instead of bright blue, so
  the Microsoft logo no longer blends into it.
- **Simpler settings copy.** The memory card just says "En automático se adapta a tu PC", and
  "Cerrar el launcher al entrar al juego" says it frees RAM instead of quoting a number.
- **Selectable text.** Titles, descriptions, hints, values (versions, paths, IPs, UUIDs),
  errors, news posts and launch-log lines can be selected with the mouse and copied with
  Ctrl+C. Buttons, tabs and other clickable labels still just click.

### Fixed
- **"mod not found" when turning on a disabled mod.** When the recommended set moved to newer
  builds (Sodium 0.9.1 → 0.9.2), Mods listed the new builds as switched-off mods although the
  old ones were installed, and their switch failed. Those rows are gone; a recommended mod that
  really isn't installed downloads when you turn it on.

### Removed
- **"Brillo máximo al jugar"** setting: the Suite's Fullbright does this in game.
- **Hidden players** ("Jugadores ocultos"): the launcher, engine and the in-game mod no longer
  keep or apply a list of players whose badge and cosmetics you don't see. Old lists on disk
  are ignored.
- The **Cosméticos** card on the account page (cosmetics are chosen in game, in the Suite).

## [1.9.2] - 2026-11-21

### Changed
- **Real glass on Windows 11.** The launcher window is now see-through: Windows draws its
  acrylic (your desktop, blurred) behind it, and the launcher's charcoal and glows sit on top as
  a tint. The acrylic follows the launcher's light or dark theme. Needs Windows 11 22H2 or
  newer and the normal (OpenGL) renderer; elsewhere the window stays solid charcoal as before.

### Fixed
- **Launch log with many games.** With several launches the log's tabs pushed its buttons
  (pin, collapse, stop) off the panel, so it could not be closed. The tabs now scroll sideways
  and the buttons always stay visible; a finished launch's tab has an × that drops its log.

## [1.9.1] - 2026-11-21

### Fixed
- **Sharper text.** 1.9's body font (Space Grotesk) carried a do-nothing hinting stub, which
  kept the renderer's autohinter off, so letters fell between screen pixels and looked soft,
  worst at 125% scaling. With the stub removed, letters snap to whole pixels. Nothing is
  smaller than 12px anymore, small grey text is one weight heavier, and the grey is a touch
  lighter.
- **Crisper logo and wordmark.** The round logo is shrunk to its exact on-screen size for
  your display instead of being scaled down by the graphics card, and the "Espectral" wordmark
  in the header is bigger and sits on whole pixels (3 screen pixels per font pixel at 125%).
- **Smooth instance and mod icons.** Instance icons were drawn with hard pixel edges even when
  they were smooth art; only small pixel-art icons keep that now. Instance, Modrinth and
  menu-background thumbnails are shrunk to their drawn size with a high-quality filter.

## [1.9.0] - 2026-11-20

### Changed
- **A new look: dark glass.** The launcher drops the loud "poster" style (purple and gold
  blocks, 2px borders, hard offset shadows, pixel-font titles everywhere) for the palette of
  the in-game Espectral menu: a charcoal window lit by three soft glows (the accent, the logo's
  purple, a cool blue) that glide to a new arrangement as you change page, translucent glass
  panels with 1px hairlines and a faint top sheen, warm-white text, and the accent (gold by
  default) kept for the one main action and for what is selected. The pixel font now appears
  only in the "Espectral" wordmark. Light mode and the five accent colours follow the same
  rules.
- **Navigation is a floating pill.** Inicio · Mods · Cuenta · Ajustes sit in one glass pill at
  the top; the account chip is on the right. The language and theme switches live in Ajustes,
  and the command palette has no button anymore (Ctrl+K or "/" open it).
- **Home is just Jugar.** The logo, a greeting and the live server line, then one glass play
  bar: pick the instance and the account, press **Jugar**. The instance list opens from the
  picker ("Ver todas las instancias", "Nueva instancia").
- **Instances have their own page** (`#/instances`): every instance as a glass tile, with
  Nueva instancia and Importar modpack. The new-instance wizard and the modpack import work
  from any page.

## [1.8.5] - 2026-11-20

### Changed
- **Simple by default.** Players said the launcher felt "too complicated": every page showed
  every knob at once. Each page now shows what a player needs, and the rest sits behind one
  **Opciones avanzadas** bar. Opening it anywhere opens it everywhere, and it stays open
  after a restart. When something inside is not on its default value (your own Java, a custom
  game folder…), the closed bar shows a "Personalizadas: N" badge, so nothing changes out of
  sight. Nothing was removed: every option is still there with the same behaviour.
  - **Ajustes:** Apariencia, then *Juego* (memory, close the launcher when the game starts,
    show on Discord, maximum brightness). Downloads, Java, startup optimisations, agent access
    and folders/diagnostics are in the advanced section.
  - **Instance page:** Version, Memory, Appearance and the in-game Suite. Game folder, capture
    tools, Java, AOT and copying options from another instance are in the advanced section.
    The launch bar shows only the Play button; *Prueba de arranque* (was "Dry-Run") and the
    AOT chips appear with the advanced options.
  - **New instance:** step 3 asks only for name and memory; the custom game folder and
    importing options are in the advanced section. Release versions no longer each carry a
    "release" badge, and step 2 is now called *Plataforma*, as on the instance page.
  - **Cuenta:** the Microsoft Client ID setting appears only with the advanced options.
- **Plain words.** Jargon in titles and descriptions was rewritten across Ajustes, the instance
  page, the wizard and Cuenta, in Spanish and English: "Centro de Control y Ajustes" →
  "Ajustes", "Memoria RAM por Defecto" → "Memoria para el juego", "Concurrencia de Descargas" →
  "Descargas simultáneas", "Entorno Java (JVM)" → "Java (JDK)",
  "Forja de Identidades" → "Añadir cuenta", "Directorio de Cuentas" → "Tus cuentas",
  "Perfil Offline" / "Microsoft OAuth" → "Sin conexión" / "Microsoft", "Skin Atelier" →
  "Tu skin", "Lunar Token Shield" → "¿Vienes de Lunar o del launcher oficial?", and the home
  greeting no longer advertises "AOT FastBoot".
- **Suite features in Spanish.** The instance page listed the in-game features (Fullbright,
  No Fog…) in English even with the launcher in Spanish; they now use the player's language,
  and the zoom key reads "Z" instead of `key.keyboard.z`.

### Fixed
- **The instance page shows the saved Java override.** The per-instance "use another Java"
  field was always empty when the page opened, even with an override saved.
- **Ajustes no longer describes a stack the launcher stopped using.** About said "Tauri 2 ·
  Svelte 5 · Node 24" and Diagnóstico talked about a "local Node microservice"; the launcher is
  a native Rust + Slint app with its engine running inside it.

### Added
- **The new-instance wizard says when a version has no Espectral features.** Zoom, fullbright,
  no fog and the Right Shift menu come from our own mod, which only exists for some versions
  (today Fabric 1.21.11, 26.2, 26.3 and Forge 1.8.9). Picking anything else (Fabric 1.21.8,
  vanilla, NeoForge…) now shows a note listing where the features are, with a one-click
  "Use Fabric <newest>" button. Players were creating 1.21.x instances, finding no zoom or
  fullbright and installing replacement mods from Modrinth by hand.

## [1.8.4] - 2026-11-14

### Fixed
- **Fabric on 1.21.2 through 1.21.10 starts again.** Mojang's version files for those
  releases list their own copy of ASM (9.3 / 9.6) and Fabric Loader brings a newer one; with
  both on the classpath Fabric stopped right after launch with "duplicate ASM classes found on
  classpath" and the game exited with code 1. When the loader ships a library, its build now
  replaces vanilla's (1.21.11 and 26.x never listed ASM, which is why they kept working).
- **One Sodium per instance.** For versions without a curated mod set (1.21.2 through 1.21.10)
  the performance set took the newest Sodium and then added the older build Iris names on
  Modrinth, so 1.21.3 and 1.21.5–1.21.8 instances got two Sodium jars and Fabric refused to
  load. The set now installs a dependency only when it does not already contain that mod
  (Iris accepts any Sodium 0.6.x / 0.7.x). Instances that already have two copies of a mod
  are fixed on the next launch: the older jar is renamed to `.jar.disabled` and the launch
  log says which one.

### Security
- **`services/ruta-relay` closes unauthenticated connections and caps how many can exist.**
  Everything before `OK` (header line, grant check, upstream connect) now runs inside one
  `--pre-auth-timeout` / `RUTA_PRE_AUTH_TIMEOUT` deadline (default 10 s), so a peer that sends a
  valid-looking handshake and then stalls is closed instead of being held open; the per-stage
  header and connect timeouts still apply and are capped by whatever is left. Concurrently, at
  most `--pre-auth-max` / `RUTA_PRE_AUTH_MAX` connections (default 64) may sit in that phase
  across all listeners and the rest get `ERR busy` at accept; a connection leaves that pool as
  soon as its grant verifies, so established sessions are unaffected. Complements the existing
  per-source-IP cap (`--per-ip-concurrency`, default 8).
- **No infrastructure addresses left in the tree.** The relay unit no longer hard-codes the PROXY
  v2 front addresses (they live in the host drop-in), and the relay host, OVM3, NVH1 and the
  operator's home IP were removed from the docs, tests and the launcher's Discord presence
  table in favour of hostnames or documentation placeholders.

## [1.8.3] - 2026-11-11

### Added
- **Cosmetics are chosen in game now.** Right Shift opens the Suite; the
  Cosméticos row's gear button opens your wardrobe and lets you pick the piece
  in each slot (or nothing), switch sharing on or off and allow or block
  emotes, without leaving the game. Each choice goes to the launcher through
  the same signed connection the ⚛ presence already uses, so it is validated
  against your real rank, saved and applied to the running game immediately;
  a refusal (a piece that needs MVP, one incompatible with what you wear) shows
  on the same screen. The launcher no longer has its own cosmetic dropdowns;
  the Cuenta page points to the in-game screen.
- **`POST /api/bridge/cosmetics` on the launcher's loopback bridge.** The mod
  sends `{}` to read the wardrobe of the account the game runs as, or
  `{"patch": {...}}` to apply the same changes `PUT /api/cosmetics/:uuid`
  accepts; answers are signed like every other bridge answer.
- **ImmediatelyFast joins the performance set** (now eight mods). It batches
  the game's menu, HUD and text drawing, which Sodium does not touch. It has
  stable builds for 26.3, 26.2 and 1.21.11 and no conflict with our mod. Also
  looked at and left out: EntityCulling (licence does not allow it, and it
  rewrites the renderer our cosmetics use), ModernFix and ScalableLux (no
  stable 26.x Fabric builds), BadOptimizations (fights our fullbright), More
  Culling (needs Cloth Config, gaps in versions), Dynamic FPS (throttles the
  game when unfocused, which the agent relies on not happening).

### Changed
- **"Física de la tela" is now "Animación de los cosméticos".** The cloth items
  it was named after were removed in 1.8.2, but the switch itself still turns
  the motion of ears, wings and bandana tails on and off, so it stayed — with a
  name that says what it does.
- **Three tabs instead of six.** Armario is now part of Cuenta: your Espectral
  identity, Discord link, rank badges, the cosmetics pointer and hidden players
  sit under your accounts and skin, for whichever account is active.
  Servidores is gone (the server cards on Inicio stay; clicking one copies its
  address). Cliente is gone: every switch it had (Suite features, HUD theme,
  macros) is in the in-game Suite (Right Shift).
- **Performance set updated** to the newest stable builds for each version:
  26.3 uses Fabric API 0.166.0; 26.2 moves to Sodium 0.9.2, Iris 1.11.4, Mod
  Menu 20.0.3 and Fabric API 0.161.0; 1.21.11 moves to Sodium 0.8.14, Iris
  1.10.8 and Mod Menu 17.0.1. Installing or updating the set now switches off
  the older copy of a mod it replaces (renamed to `.disabled`, not deleted),
  so an update can no longer leave two Sodium jars that crash the game.

### Fixed
- **Armario: "No se pudo guardar: unknown cosmetic id" when equipping anything.**
  If your saved loadout still named one of the items removed in 1.8.2 (Manto
  Espectral, Capucha Errante, Jirones de Ceniza, Bufanda Llama de Alma), every
  change in the wardrobe was refused, including equipping a bandana. The
  launcher now drops a removed item when it reads your loadout.
- **Small labels no longer smudge.** Chips, key hints, eyebrows and version
  tags drawn in the pixel font at small sizes ended up with one-pixel strokes
  (the "/" in "8/8 mods" vanished). Below two screen pixels per font pixel they
  now use the regular bold font. Minecraft skin faces are drawn with hard
  pixels instead of being smoothed, the JUGAR button uses the bold pixel font,
  and the launch bar lines up with the page instead of floating centred.
- **Blurry pixel font on displays scaled to 125 % or 150 %.** The Minecraft
  title font is only sharp at sizes that are a multiple of 8 screen pixels. The
  launcher sized it for 100 % scaling, so at 125 % its blocks landed between
  pixels and smeared. Titles and pixel labels now snap to the nearest sharp
  size for the display the window is on (and again when it moves to another
  display). At 125 % the small labels and 16px titles are a little smaller
  than before and 24px titles a little larger.
- **Switch knobs sat 2 px up and to the left** in the instance settings and
  Mods pages.
- The header logo was drawn from a 256 px image at 44 px without smoothing; it
  now uses a 96 px copy.
- **Lowercase "m" and "w" in the bold title font read as "n" and "u"**
  ("Conpartir nis cosnéticos"). Both glyphs are redrawn one pixel wider with
  a visible middle stroke.

## [1.8.2] - 2026-11-10

### Added
- **Five bandanas (MVP cosmetics).** Pañuelo Rojo / Red Bandana, Pañuelo Pirata /
  Pirate Bandana and Cinta Espectral / Spectral Headband go in the *Cabeza*
  slot; Pañuelo Vaquero / Cowboy Neckerchief and Pañuelo de Forajido / Outlaw
  Mask go in the *Cuello* slot. They are box-built pixel-art items that hug the
  head and neck, and their tails swing with the wearer's movement and head
  turns. Worn like any other cosmetic from the Armario page.
- **Cosmetics are now authored as data.** Every item is a Blockbench-compatible
  model, a pixel-art texture and a small metadata file under
  `branding-mod/cosmetics/`, checked and compiled by `npm run cosmetics:build`
  — see [docs/cosmetics-pipeline.md](docs/cosmetics-pipeline.md). One generic
  renderer draws them all, so new items no longer need Java changes, and
  authors can preview an item on a player before it ships.

### Changed
- **Ears and wings are rendered from that data now.** Orejas Vulpinas, Orejas
  Felinas and Alas de Eco keep their look and their reactions (twitch, flop,
  flatten, open while falling, beat while sprinting); only the way they are
  defined changed. No action needed.
- **The faster-start cache is ready after half a minute instead of six.** After
  your first session on a Minecraft 26.x Fabric instance (and after every game
  or loader update) Espectral builds a cache that makes later starts quicker —
  about 2 seconds on our test PC (13.9 s → 11.9 s to the main menu). Building
  it used to keep one CPU core busy for about 6 minutes and hold about 2 GB of
  RAM after you closed the game, and starting the game again in the meantime
  threw the work away, so on a slow PC the cache might never get finished. It
  now takes about 32 seconds on the same PC and runs at low priority. The time
  went into Java reading the 5 MB signature list inside Mojang's game file;
  Fabric instances now hand that file to Fabric directly. Vanilla instances
  still build the cache the slow way, but at low priority too.
- **Less memory in game on Minecraft 26.x.** Vanilla and Fabric instances now
  use Java's compact object layout, the same option Mojang's own launcher turns
  on for these versions. On a PC with 8.5 GB of RAM or less the game also hands
  unused memory back sooner: in a world with the default 2 GB limit it used
  100–200 MB less on our test PC (about 1.8 GB → about 1.7 GB), with the same
  frame times. The first launch after the update rebuilds the faster-start
  cache once.
- **The launcher is lighter on PCs with 8.5 GB of RAM or less.** It draws its
  window without the graphics card there, which takes about 25 MB instead of
  about 150 MB — memory the game can use — and puts the window on screen about
  three times sooner. It looks the same. `SLINT_BACKEND=winit-femtovg` brings
  the graphics-card drawing back.
- **Play starts the game sooner when you are signed in to Espectral.** The
  launcher used to wait for the server to confirm your supporter perks before
  starting Java (0.6–0.8 s on every launch). It now starts with the perks it
  already has and applies any change a moment later.
- Opening the launcher does less at once: the server list is fetched after the
  window appears, the monthly country table for the server list waits 20
  seconds, and the accounts are loaded once instead of twice.
- Starting an older version (1.8.9, 1.16.5…) no longer runs up to two extra
  Java checks the first time in a session when its Java was already
  downloaded.

### Removed
- **Manto Espectral, Capucha Errante, Jirones de Ceniza and Bufanda Llama de
  Alma are gone.** Playtest rejected their smooth cloth look as unlike
  Minecraft, and cloth physics retires with them. A loadout that still names
  one simply drops the entry; nothing else changes for you. Their textures,
  models, the cloth simulation behind them and the cloak/scarf exclusivity rule
  they needed are all deleted.

### Fixed
- **26.3 crashing when joining big servers (MCC Island, CubeCraft…).** Vanilla
  and Fabric launches now pass the JVM options Mojang ships in the version
  JSON, most importantly `-XX:StackShadowPages=32`. Without it, Minecraft 26.3
  on Windows could die inside `jvm.dll` (`EXCEPTION_ACCESS_VIOLATION`, often
  "thread … also had an error") during a resource reload — a server resource
  pack on join, F3+T, or changing packs. Espectral's own servers send no pack,
  so they seemed unaffected. NeoForge/Forge already got these options from
  their merged profile.
- **The faster-start cache could go unused without the launcher noticing.**
  Java refuses a cache that was built with different Java options, and the
  launcher only checked that the game files were the same: it kept passing the
  refused cache and never rebuilt it, so the game started about 2 seconds
  slower from then on. The launcher now records the options a cache was built
  with and rebuilds it when they change — which this update does, because of
  the crash fix above.

## [1.8.0] - 2026-11-08

### Added
- **Media Player (Espectral Suite → Reproductor / Media Player).** Play your
  own MP3s in game, from one folder shared by every instance
  (`%LOCALAPPDATA%\espectral-client\music`, created for you; on Linux
  `~/.local/share/espectral-client/music`). The Suite row has a gear button that
  opens the library, playlists (create/rename/delete/add/remove/reorder), a
  play/pause/previous/next transport, shuffle, repeat (off/all/one), a volume
  slider independent of the game's, a now-playing line with elapsed/total time,
  a Refresh button and Open folder. Keys: **K** play/pause, **.** next, **,**
  previous (all free in vanilla; rebind them in Controls → Espectral). A short
  "♪ now playing" toast appears on track change, and the game's own music is
  muted while yours plays (both toggleable in the screen). Playback streams
  from disk with a fixed ~1.7 MB buffer, so a 10-minute track costs the same
  memory as a 10-second one, and it keeps playing across F3+T and audio-device
  changes. MP3 decoding by [JavaMP3](https://github.com/delthas/javamp3) (MIT);
  files with embedded cover art or other ID3v2 tags (what YouTube downloaders
  write) play too, and a long title is trimmed so the now-playing line stays
  inside the panel. No music is bundled or downloaded: only what you put in the
  folder is played.
- **Now-playing HUD card.** While a track is loaded, a small card shows the
  Espectral logo, the title and artist, play/pause/previous/next marks and a
  progress bar with elapsed and total time. Move it in the HUD editor like the
  other overlays, or switch it off in the Suite (Media HUD).
- The Suite's settings button is now a crisp pixel-art gear sprite instead of a
  font glyph that rendered as an empty box on some systems (all variants, all
  sub-screens).
- **Ruta Espectral (MVP and MVP+).** A route button to the right of each
  multiplayer server row (shown only to MVPs) sends that one server through
  Espectral's relay `ruta.uhce.top`. Use it to get around a bad route between
  your internet provider and a server (Espectral's own servers included), or to
  hide your IP from other servers; networks that block Minecraft's port can
  still connect. Espectral's servers still see your real IP through the relay,
  so bans and account limits work as usual. It is off by default and
  remembered per server; with it on, both the server-list ping and the join go
  through the relay, so the ping you see is the real one. If the relay refuses
  or is unreachable you get a message naming Ruta Espectral; the game never
  silently connects directly instead. It is not a VPN: only that game
  connection is relayed. The relay is in the US, so it can add latency to
  European servers. It only accepts active MVP passes and public servers, and
  has fair-use limits.
- **Ping in numbers and country flags in the server list.** Each multiplayer
  row now shows its ping as a number (`38 ms`, green under 80 ms, yellow under
  150 ms, red above) and, left of it, the server's country flag (16×11). Hover
  the flag for the country name in your language and the DB-IP credit; LAN,
  private and unresolved addresses show neither. The flag uses the address
  vanilla already resolved for its ping, so the list never waits on DNS.
- **Country data for the server list.** At start, and only once a month, the
  launcher downloads the free DB-IP country database in the background and
  keeps a ~25 MB file in `cache/geoip/`. It never delays a launch: if the
  download fails the launcher simply carries on without it, and the game is
  told where the file is only when it is complete and readable. IP
  geolocation by DB-IP (<https://db-ip.com>), used under CC BY 4.0.

## [1.7.4] - 2026-11-06

### Improved
- **Minecraft 1.8.9 runs faster.** Espectral now turns on *Use VBOs* (Video
  Settings) once for each 1.8.9 instance. Vanilla 1.8.9 ships it off for
  graphics drivers from 2015; on current PCs it draws the same picture
  faster. On our test laptop (Ryzen 7 5825U, integrated graphics) that was
  **about 25% more fps** looking over the landscape or at hidden mobs and
  chests, and about 8% more in crowds of mobs, with better 1% lows. If you
  switch it back off, Espectral leaves your choice alone.
- **Minecraft 1.8.9 starts about half a second sooner** (−8% to the main
  menu on the same laptop): Java 8 launches now get the startup settings the
  newer versions already had, plus room for Forge's class data so it no
  longer stops twice to clean memory while loading.
- The in-game HUD does a little less work on every frame when no HUD
  overlay (coordinates, FPS, armor…) is turned on (1.21.11, 26.2, 26.3).

### Fixed
- **The launcher opens instead of silently doing nothing.**
  - Opening it again right after closing it (while the previous one was
    still shutting down) did nothing; the new one now waits a moment and
    opens.
  - A launcher stuck in the background with no window swallowed every later
    attempt to open it. Now you are asked whether to close the stuck one and
    open a new one (a running Minecraft keeps running).
  - Opening it while it is already open brings its window to the front, also
    when it was minimized.
  - On PCs whose graphics driver fails with OpenGL, the window never
    appeared, appeared only some of the times, or the launcher closed by
    itself. The launcher now notices it (also when the driver crashed it
    before the window was drawn), switches that PC to software drawing and
    reopens. After each update it tries OpenGL again.
  - A crash of the launcher shows an error message with the location of the
    log instead of closing without a word.
- The Mods page no longer closes the launcher when a file in the mods folder
  has an accented letter or emoji just before its last characters.
- **A custom Java for one instance stays with that instance.** Setting a Java
  path on one instance quietly made it the launcher's Java for every
  instance — even after removing it. Minecraft 26.x instances also lost their
  startup cache that way, so they started about 2–3 seconds slower until it
  was rebuilt.

### Added
- **Launcher log:** `%LOCALAPPDATA%\espectral-client\logs\launcher.log`
  (`~/.local/share/espectral-client/logs/` on Linux) records each start, the
  renderer in use, why a window or start failed, and how each game ended —
  with the last 40 lines of the game's output when Minecraft closes with an
  error. Send it along with Minecraft's `logs/latest.log` and
  `crash-reports/` when reporting a problem.

## [1.7.2] - 2026-11-01

### Fixed
- **Linux: updating to 1.7 broke the system's package manager.** The 1.7.0
  and 1.7.1 `.deb` packages had Windows line endings in their install
  scripts, so the system could not run them: Espectral Client was left
  half-installed and the package manager refused to install, update or
  remove anything (*"The package espectral-client needs to be reinstalled,
  but I can't find an archive for it"*). 1.7.2 repairs it on install: update
  from the launcher, or run `sudo dpkg -i espectral-client_1.7.2_amd64.deb`.

## [1.7.1] - 2026-11-01

### Added
- **Throwable menu logo.** Left- or right-click the Espectral logo on the main
  menu and it drops out of its spot. Drag it and throw it: it bounces off the
  window edges and off menu buttons, and stays wherever you leave it as you move
  between menus (Multiplayer, Options, the Suite…). Joining a world or
  restarting the game puts it back. With reduced motion it only moves while you
  drag it. Fabric 1.21.11, 26.2 and 26.3.

### Security
- **A modpack can no longer write outside its own files.** A crafted Forge or
  NeoForge version inside a `.mrpack` could overwrite or delete the
  launcher's `config.json` (losing saved accounts). Loader and Minecraft
  versions are now checked before they are used anywhere. Modpack file names
  that Windows would read differently (`C:file`, `CON`, `INSTANCE.JSON`…)
  are refused, and so are file names from Modrinth that are not plain names.
- **Broken images and huge files no longer crash or fill the launcher.** A
  tiny PNG declaring a gigantic size (for example a pack's `icon.png`) made
  the launcher crash on every start; modpack archives, `servers.dat` files
  and update downloads now have size limits.
- **Your sign-in data is only readable by you.** `config.json`,
  `identity.json`, the Minecraft token cache, running-game data and UI
  settings are written owner-only, and the data folder is restricted to your
  user (Linux). Signing out also removes the cached Minecraft token and the
  Espectral identity session of that account. The identity session now
  really expires when the server says it does.
- **Updates can't be rolled back to an older version** (from this version
  on). The installed version must match the version named in the update's
  signature and be newer than yours.
- **Other programs on your PC can't pretend to be the launcher.** The agent
  MCP server checks the launcher's identity before sending its token; the
  in-game mod signs its requests (its token is no longer on the game's
  command line) and ignores answers that don't prove they come from the
  launcher; Discord sign-in only starts when the launcher really owns its
  callback port; a second launcher window can only hand over files with a
  private token. A game that was already running when the launcher updated
  keeps playing, but its cosmetics and agent access come back only after
  you restart it.
- **Agent access:** a server name that merely starts with `127.` is no
  longer treated as your own PC (it could get keyboard/mouse control).

## [1.7.0] - 2026-11-01

### Added
- **Forge instances** for Minecraft 1.8.9, 1.12.2, 1.21.x and 26.x: pick
  *Forge* when creating an instance (the recommended Forge build is chosen
  for you), import Forge `.mrpack` modpacks, and search/install Forge mods
  from Modrinth.
- **Minecraft 1.8.9**: vanilla and Forge 1.8.9 instances run on Java 8, with
  the Espectral menu for 1.8.9 Forge: Espectral title screen and menu look,
  the Suite (fullbright, no fog, low fire, clear water, 3D skin layers, HUD
  overlays, chat and tab heads, zoom, macros) and agent access. Cosmetics,
  emotes and recording on 1.8.9 come later.
- **"Editar en NovaSkin" opens the skin you are looking at**, already loaded
  in the editor (the file you just picked, the gallery skin you preview, or
  your account's skin). The skin is passed in the link; nothing is uploaded.
- **Agent access (opt-in): let your own AI agent use Espectral Client.**
  Settings → *Agent access* turns on a local MCP server (Claude Code, Codex,
  Cursor, Gemini CLI…): copy the ready-made config, paste it into your agent,
  and it can launch an instance (straight into a world or server, at a window
  size, or with a hidden window), read any screen as data — including
  Espectral's title menu, Suite and cosmetics — click, type, chat, take
  screenshots and leave the world. Everything goes through a private token
  file you can rotate; nothing listens beyond your own PC. See
  `docs/agent-access.md`.
- **Screenshots and videos with shaders and game audio for agents.**
  Screenshots at any size up to 7680 px (1080×1920 portrait, 4K) with or
  without HUD; shader pack switching; live MP4 recordings with the game's
  sound (hardware H.264 when available); and smooth 60 fps cinematic clips
  rendered from Replay Mod replays — an orbit or a camera path, shaders on,
  with the audio from when you played. A slow PC only renders slower: about
  5 s per second of 1080×1920 video with Complementary on an AMD laptop iGPU.
- **Capture tools per instance.** Instance → Config → *Capture tools*
  installs Replay Mod plus two shader packs (Complementary Reimagined for
  renders, MakeUp Ultra Fast for live play) on Fabric 1.21.11, 26.2 and 26.3.
- **F8 pauses agent control.** Pressing F8 shows a small `AGENT PAUSED (F8)`
  chip and refuses every input, chat and command tool until pressed again.
  The agent cannot press that key: its own key injection is refused.
- **Act tools never work on Espectral's servers.** The context classifier
  blocks `uhce.top` / `espectral.es` (and every IP they resolve to, even when
  connected by raw address); input and chat are refused there with a clear
  error, including on the kick screen. Singleplayer, replays, localhost and
  hosts you allowlist are unaffected.
- **A new look, matching espectral.uhce.top.** Flat purple and gold (cream
  and purple in light mode), hard shadows instead of glass and glow, titles
  in the Minecraft font with the purple shadow, gold pill buttons, the
  site's header bar and the "Espectral / Client" logo with the version tag.
  Home has a hero with the community photo, the live MOTD and quick actions;
  server cards show the address, version and MOTD like on the website.
- **In-game title screen: the ESPECTRAL title has the website's purple
  shadow** instead of the game's dark one.

### Changed
- **The launcher is new, and it is much lighter.** Espectral Client is now a
  native app written in Rust (the same engine, rewritten) instead of a web
  page inside a WebView. It starts in a fraction of the time, uses far less
  RAM (no Chromium/WebView2, no Node.js process sitting next to it), and no
  longer needs Node.js or WebView2 installed at all — the installer is the
  whole launcher. Everything you could do before is still there: same
  screens, same Spanish and English, same mods and modpacks, same Java and
  AOT handling, same Discord status, same agent access (MCP).
- **Your things stay where they are.** Accounts, instances, worlds, settings
  and the Espectral Suite config live in the same data folder, so they carry
  over untouched. The Windows installer replaces the old launcher in the same
  folder (one Start-menu shortcut, one entry in Apps & Features) and deletes
  the files the old version left behind.
- **Updates keep arriving the same way.** The launcher still checks the same
  update channel, verifies the download with the same signature before
  installing it, and updates itself in place (`/P /R /UPDATE` on Windows,
  `pkexec dpkg -i` on Linux). No action needed from you.
- **Agent users: re-copy your MCP config from Settings → Agent access.** The
  launcher is now one program instead of a Node script, so the command in the
  config changed: Windows `"command": "espectral-client.exe", "args":
  ["--mcp"]`, Linux `"command": "espectral-client", "args": ["--mcp"]` —
  instead of the old `node-bin\node.exe …\mcp.mjs`. Configs copied before
  this version still point at the old Node files and must be replaced (the
  launcher shows the new block with the rotate/copy buttons).

### Fixed
- Creating a NeoForge instance from the wizard no longer fails with
  "loader_version is required"; the newest stable NeoForge is picked.
- NeoForge 21.1.265 and newer refused the bundled Espectral brand mod.
- Old Minecraft versions (1.7–1.11) launch with Mojang's Log4Shell
  protection.

## [1.6.3] - 2026-10-31

### Fixed
- **Joining a server no longer reloads the menu background over and over.**
  The world-loading screen shown while joining still draws the menu art, but
  the mod freed it every tick as soon as a world existed, so each join
  decoded, uploaded and deleted a full-screen texture repeatedly — right as
  the world's first chunks reach the GPU, where 26.3 games on AMD cards were
  crashing to desktop. The art is now freed only once no screen has drawn it
  for a second.
- **Silent crashes to desktop on Windows (exit code 0xC0000005, no crash
  report).** A crash dump showed a Minecraft worker thread that had lost the
  Windows "guard page" that lets a thread's stack grow; the next time it
  needed more stack the game died instantly, too early for Java to write any
  report. Windows launches now commit each Java thread's whole stack when the
  thread starts (`-XX:+AlwaysPreTouchStacks`), so stacks never need to grow
  while playing. Costs about 1 MB of RAM per game thread (~80 MB).

## [1.6.2] - 2026-10-30

### Added
- **Closing the launcher no longer closes Minecraft.** The game now runs on
  its own, so players can close Espectral Client (about 500 MB of RAM) while
  they play — what low-RAM players did with Modrinth. Reopening the launcher
  finds the running game: Play is blocked for that instance, Stop works, and
  Discord presence returns. A stale record whose process id now belongs to
  another program is ignored (the game's folder must be on its command line).
- **Setting: "Cerrar el launcher al entrar al juego"** (Ajustes, off by
  default). Once Minecraft reaches its menu the launcher closes itself; it
  waits if another instance is still preparing.

## [1.6.1] - 2026-10-30

### Added
- **Change an instance's version and platform in place.** Configuración now
  has a "Versión y plataforma" card: pick a Minecraft version and Fabric,
  Vanilla or NeoForge, review what happens, then apply. Worlds, options,
  servers and mods stay in the same instance. Each mod is looked up on
  Modrinth and switched to its build for the new version (the performance set
  uses its researched pins); mods with no build, or not on Modrinth, are
  disabled rather than deleted, so switching back restores them. Moving to an
  older version warns and first copies `saves/` to the instance's `backups/`
  folder, because worlds opened in a newer version can be damaged. Not
  available while the game is running.

### Fixed
- **Espectral menu buttons did nothing on Minecraft 26.3.** 26.3 renumbered
  the mouse buttons (left click is 1 under SDL, 0 under GLFW), and the menu,
  emote wheel and HUD editor checked for a literal 0. They now use
  Minecraft's own button constants, correct on every version.
- **Instance settings no longer leave big blank gaps.** The Configuración tab
  laid its cards out in grid rows, so every short card (game directory,
  memory) sat next to the tall Appearance card with empty space below it.
  The cards now form two independent stacks (Memory, Game directory, Java,
  AOT | Appearance, Game options), and the Espectral Client Suite list runs
  full-width below them in up to three columns, which halves its height.

## [1.6.0] - 2026-10-30

### Added
- **Minecraft 26.3 support, and 26.3 is now the default.** The Espectral menu
  mod has a 26.3 build (Espectral servers moved to 26.3), so 26.3 Fabric
  instances get the Espectral title screen, Suite, HUD, cosmetics and macros
  instead of the vanilla menu. 26.3 replaced GLFW with SDL3 (different key
  codes): keys now go through Minecraft's own key names, so saved macros and
  keybinds mean the same key on 1.21.11, 26.2 and 26.3. New first-run
  instances are 26.3, and the performance set has researched 26.3 pins
  (Sodium 0.9.2, Iris 1.11.7, Lithium 0.26.3, Fabric API 0.165.0, …).

### Changed
- **Lighter on low-RAM PCs: memory now works like Modrinth's.** The game
  starts with a 512 MB heap and grows only when it needs to (`-Xms512M`)
  instead of reserving its whole allocation from the start (`-Xms` = `-Xmx`),
  which on PCs with 8 GB or less caused swapping and FPS drops while terrain
  generated. The maximum is now automatic by system RAM: 2 GB up to 8 GB,
  3 GB up to 16 GB, 4 GB above. Instances still on the old fixed defaults
  (3 GB / 4 GB) switch to automatic once; any other value is kept. Instance,
  Settings and modpack import get an "Automático" option, and new instances
  stay automatic unless the slider is moved.

### Fixed
- **Mid-game crash "Failed to load class file for 'es.spectral.menu.…'"**
  after updating the launcher while playing. The fresh launcher re-installs
  the Espectral mod jar when an instance page opens, and it overwrote the jar
  in place while the running game still had it open, so the game's next class
  load read garbage and crashed. The jar is now written beside the old one and
  swapped in: Windows refuses the swap while the game runs (the game keeps its
  copy; the new one goes in on the next launch).

## [1.5.2] - 2026-10-25

### Added
- **Discord presence knows which Espectral server you're on.** The launcher
  follows the game log live: joining MAIN shows "Espectral UHC · MAIN",
  MiniUHC "Espectral UHC · Mini" and Meetups 24/7 "Espectral Meetups 24/7"
  (with its own art), each with its address; worlds show "Jugando
  singleplayer", and leaving returns to "En el menú principal" (was
  "Jugando servidor multijugador" no matter what). Other servers stay
  generic so private addresses never reach your profile.

### Fixed
- **Fabric instances failed to launch in Spain on match days** ("could not
  reach meta.fabricmc.net … UND_ERR_CONNECT_TIMEOUT"). meta.fabricmc.net and
  maven.fabricmc.net are behind Cloudflare, whose IPs Spanish ISPs block
  during LaLiga matches. When they are unreachable the launcher now uses
  Fabric's own meta2/maven2 hosts (same data, not on Cloudflare) and keeps
  using them for 10 minutes so only the first request waits.
- **Chat heads on wrapped messages** sat on the message's last line instead
  of its first (vanilla flags the last visual line as the "end of entry",
  which was mistaken for the first). The head now always opens the message.
- **Fullbright did nothing** for anyone already at the vanilla maximum
  brightness: it only pushed the gamma option to 1.0 ("Bright"), which leaves
  caves dark. It now lights the lightmap like Night Vision — caves and nights
  fully lit — without touching your brightness setting.
- **No Fog did nothing with Sodium** (every Espectral instance): it flipped
  vanilla's global fog switch, which Sodium's terrain renderer ignores. It
  now pushes the atmospheric fog (Overworld/Nether/End haze, rain fog, sky
  and cloud fade) past the view distance through the same per-frame fog data
  Clear Water uses. Blindness, Darkness, lava and powder-snow fog stay.

## [1.5.1] - 2026-10-25

### Added
- **Your own main-menu tagline.** Instance → Apariencia de la instancia →
  "Frase del menú" sets the line under the ESPECTRAL logo (up to 40
  characters; § colour codes and control characters are refused). Leave it
  empty for the default, which is now **"Good luck, have fun!"** (was "Your
  game, your way"). A running game picks the change up within a second.

### Changed
- **The main-menu look follows you into every menu.** Multiplayer,
  Singleplayer, Options (and its sub-screens), add/edit server and the other
  menus outside a world now show your menu background — or the Espectral
  default — with the same slow drift as the title screen, instead of the
  blurred panorama and dirt texture. Buttons and sliders use the title
  screen's dark-glass style with the accent hover bar, server/world/option
  lists sit on a dark glass band between accent hairlines, and the selected
  row is outlined in the accent. Layout and controls are untouched vanilla;
  in a world every menu stays vanilla. The background stays loaded while you
  move between menus and is freed once you join a world.

## [1.3.19] - 2026-10-25

### Added
- **Installing a mod installs what it needs.** Installing from the Modrinth
  tab now also downloads the mod's required dependencies (and theirs), each
  for the instance's Minecraft version and loader — Sodium Extra brings
  Sodium, AppleSkin brings Fabric API. Mods already in the folder are
  recognised by file hash, so a hand-added Fabric API is not downloaded
  again. Embedded (jar-in-jar) dependencies are skipped. Afterwards the card
  offers the mod's optional dependencies one click each, a dependency with no
  build for your version is reported instead of crashing the game later, and
  a mod declared incompatible with one you already have asks before
  installing ("Instalar igualmente").

## [1.3.18] - 2026-10-25

### Fixed
- **26.2 no longer launches on Java 24.** Modern instances accepted any JDK
  21 or newer found on the machine, so a player with Java 24 installed saw
  Fabric refuse every mod ("necesita la versión 25 o posterior … tienes 24").
  The launcher now picks a runtime that meets the version's own requirement
  (26.2 → Java 25) and downloads Temurin 25 when the machine has none.
- **"Vincular Discord" works in one click.** The button stayed greyed out
  until the Minecraft account was verified, so players who had signed in to
  the launcher with Discord thought it was linked and stuck at "Discord sin
  vincular". Linking now runs the verification first when needed, and the
  hint says the launcher's Discord sign-in is a separate identity.

## [1.3.17] - 2026-10-25

### Fixed
- **Microsoft sign-in works again for new accounts.** Since 1.3.15 the
  launcher opened `microsoft.com/link?otc=<code>` with the code pre-filled,
  and Microsoft rejects that link for personal accounts ("The application is
  a first party application … users are not permitted to consent", 
  `invalid_request`). The launcher now opens the plain `microsoft.com/link`
  page and shows the code to type in, which signs in normally.

## [1.3.16] - 2026-10-25

### Fixed
- **"launch error: fetch failed" now says what failed, and retries first.**
  Metadata fetches (Fabric loader list, Mojang manifests, maven checksums)
  retry twice with backoff on connection errors, timeouts and 429/502/503/504.
  When every attempt fails, the error names the host and the network reason
  (for example `could not reach meta.fabricmc.net (UND_ERR_CONNECT_TIMEOUT)`)
  instead of Node's bare `fetch failed`.
- **Server radar and Discord status use the live server names.** The radar
  pinged `uhc.espectral.es`, `uhc2.espectral.es` and `24h.espectral.es`, which
  stopped resolving with the zone, so every card showed offline. It now shows
  MAIN (`main.uhce.top`, UHC and every swapper mode) and the 24/7 Meetups
  server (`24h.uhce.top`), and the Discord status says "Jugando en
  main.uhce.top" / "24h.uhce.top".

## [1.3.15] - 2026-10-25

### Changed
- **Arm wraps withdrawn (2026-10-25).** Playtest found the cloth forearm wraps
  read as clutter over the arms rather than a cosmetic. `vendas_runicas`, the
  whole `brazos` slot and its plumbing are gone: the three catalog copies (still
  byte-identical, now 10 items), the first-person `CosmeticHand` layer, the
  arm-band model, the wrist chains in `WearerSims`, the `ClientConfig` slot bit,
  the Suite submenu's slot button, `suite-registry`'s `slot_brazos` state key
  (regenerated), the `espectral.slot.brazos` / `wardrobe.slot.brazos` strings and
  the texture. Persisted loadouts that still name the slot are sanitized to drop
  it instead of erroring (covered by a test); `validateLoadout` still rejects a
  client that sends it.
- **Manto Espectral redesigned.** The mantle was a flat dark slab from shoulders
  to calves with a painted diagonal strap. It is now a real one-shoulder drape:
  the sheet is pinned high on the left shoulder (clasp side) and sweeps down to
  the opposite hip, its hem ends between hip and knee instead of past the knees,
  and it is drawn with three soft fold ridges that deepen toward the hem, so it
  reads as cloth from behind and from the side. The folds are applied at draw
  time rather than as a rest shape: the solver's in-plane links flatten any
  rest bulge, which is exactly why the old mantle resolved to a slab. The
  texture carries matching vertical fold shading, a woven twill grain, a round
  gold clasp boss on the clasp shoulder and a gold-mist hem that dissolves into
  light. `tools/MantleShapeTest.java` replays the sheet simulation and asserts
  the length, footprint, torso clearance and fold depth (29 checks).
- **Support/donations URL is `https://espectral.uhce.top/donaciones`.** The
  Donaciones page's store button, its "copy link" action and the label under
  the store title all use the `uhce.top` host now (the `espectral.es` name
  301-redirects to it). The label is derived from the link itself, so the two
  can no longer drift.
- **Cosmetic sharing is on by default.** New accounts show `⚛` (and their
  equipped cosmetics) without opting in; the Armario switch turns it off and
  no longer requires a verified account to toggle. Presence is still only
  published to `espectral-id` for verified accounts.
- **In-game Suite support URL moved to `uhce.top`.** `SuiteScreen.SUPPORT_URL`
  is `https://espectral.uhce.top/donaciones`, so the in-game *Apoyar ♥*
  confirmation opens the live host instead of the lapsed `espectral.es` zone.
- **Title menu polish.** The background PNG is decoded off the render thread
  (`MenuBackground`), uploaded once per session with linear filtering, and
  fades in when it is ready. It drifts in a smooth sub-pixel Ken Burns motion
  with a light mouse parallax. The hard-edged half-screen scrim is now a soft
  horizontal gradient, with bottom and top vignettes. The logo floats slowly
  over a breathing gold halo and a dark pool that keeps it readable. Other
  additions: gold motes, a localized tagline ("Tu juego, a tu manera"),
  animated hover (accent bar, chevron), Up/Down/Tab + Enter keyboard
  navigation, and icon tooltips. The camera icon opens the screenshots
  folder (it was a no-op before), and Esc no longer closes the root title
  screen.
- `assets/branding/branding.json` now pins the jars that actually ship. Its
  sha1s were stale, so the engine logged `branding_sha1_mismatch` on every
  launch and the pin test failed.

### Added
- **Orejas Felinas (`orejas_felinas`), a new head cosmetic.** Shorter and
  rounder than the vulpine pair: near-black fur with a pink inner ear, a fur
  cuff at the base, a gentle flick on head turns, a perk-up while sprinting and
  a flatter fold than the fox ears while sneaking. It ships in all three
  catalog copies (mod resources, engine, `espectral-id`) and its texture in the
  mod jar, so `espectral-id` needs a redeploy before the live service accepts
  the new id.
- **Fox ears are real ears.** `orejas_vulpinas` was two flat boxes on the
  skull. It is now three stacked, tapering boxes per ear (3 → 2 → 1 px wide)
  splayed outward from the top corners of the head with a proud cream inner-ear
  panel and a near-black tip: a tapered triangle from the front, an ear from the
  side. Rest splay, twitch on head turns, landing flop and the sneak flatten are
  all preserved.
- **Suite sub-screens: Cosméticos and Macros.** The Cosméticos and Macros
  feature rows now carry a `⚙` button that opens an in-game settings screen
  (same dark-glass sheet, keyboard navigable, `Volver`/Esc returns to the
  list). Cosméticos holds viewer-side toggles — show my cosmetics, show other
  players', per-slot visibility for Espalda/Cuello/Cabeza/Brazos/Élitros,
  emotes and cloth physics — stored under `features.cosmetics.*` in
  `config/espectral-client.json`; the emotes switch is ANDed with the
  launcher's `espectral-cosmetics.json` flag (that file is never written by
  the mod), and physics-off renders the same static pose as reduced motion.
  Macros gains a full editor: paginated list, add/edit/delete, a
  "Pulsa una tecla…" capture button (Esc cancels), layout-aware key labels
  (`ñ`, `ç`), a conflict check against `Options.keyMappings`, the Suite
  registry keybinds and other macros (duplicates are refused, vanilla/mod
  clashes need a second confirm), Esc/Right Shift rejected, 32 macros and 256
  chars per action. Each action still only ever sends chat or a vanilla
  command.
- **`branding-mod/lang-extra.json`.** Hand-maintained Suite UI strings (ES/EN)
  merged by `scripts/sync-suite-registry.mjs` on top of the generated lang
  files, so new screen text no longer has to live in registry-owned keys. The
  script hard-fails if an extra key redeclares a registry-derived one.
- **Free personalization for everyone.** Five client themes (Oro, Carmesí,
  Amatista, Esmeralda, Glaciar) recolour the launcher, the Suite and the title
  menu from one setting (`/api/accent`, `personalization.theme`). Menu
  background packs: import your own PNG or an animated frame pack (≤300
  frames, ≤1280×720) from the instance Appearance card; animated packs are
  decoded off the render thread and loop. HUD themes (Cristal, Oro, Mínimo,
  Píxel) restyle the HUD boxes and the HUD editor. A "Movimiento reducido"
  setting stills the title-menu motion, cosmetic physics and emotes. A
  background placed by hand at `config/espectral-menu-background.png` is
  imported once as the pack "Mi fondo" and selected.
- **⚛ Espectral badge and ★ supporter mark.** Players who share their
  cosmetics show `⚛` before their name in nametags and the tab list for other
  Espectral players; any donor Discord role adds `★`. Server names and
  LuckPerms prefixes are never rebuilt. The glyph ships as a bitmap font at
  Mojangles metrics, and the title/pause buttons use it instead of ★.
- **MVP cosmetics (client-only).** Manto Espectral, Capucha Errante and
  Jirones de Ceniza (cloth physics), Alas de Eco (react to falling, sneaking
  and sprinting), Bufanda Llama de Alma, Orejas Vulpinas, Vendas Rúnicas
  (also on your own first-person hands) and three elytra skins. They render
  only from a verified grant, never on invisible or spectating players, stay
  inside a fixed footprint, and simulate physics for at most the eight
  nearest wearers. The launcher's new Armario page (`#/armario`) verifies the
  account, links Discord, and holds the sharing consent, the loadout and the
  hidden-players list.
- **Local emotes for MVP.** Press B for the emote wheel (Saludo, Reverencia,
  Aplauso, Sentarse, Invocación). Only you see them; movement, attacking or
  taking damage cancels them.
- **`espectral-id` service** (`services/espectral-id/`, live at
  `https://id.espectral.es` on OVM3): Mojang ownership proof, Discord role
  resolution for guild `648307511648321536`, Ed25519 grants and in-memory
  presence. The record is DNS-only with a Let's Encrypt origin certificate,
  because the zone's Flexible SSL mode would send bearer tokens from
  Cloudflare to the origin in plaintext.
- **Supporter cosmetics + identity plumbing (Workstream 4, engine).** The
  engine now verifies Minecraft uuid ownership through `espectral-id`
  (`POST /api/identity/:uuid/verify` runs the Mojang `join`/`hasJoined`
  handshake), links Discord without shipping the OAuth client secret
  (`/v1/discord/identify` + `/v1/discord/link`), and keeps a per-uuid session
  in `<data>/identity.json`. Grants are Ed25519 JWS tokens verified against a
  pinned public key (`kid eid1`); a missing or invalid grant means no ★ and
  no cosmetics. `GET/PUT /api/cosmetics` validates loadouts against the
  bundled catalog (slot, flag requirement, scarf↔cloak exclusivity) and the
  engine writes `<gameDir>/config/espectral-cosmetics.json` at launch,
  mirrored into the per-account profile dir like `espectral-client.json`.
  The in-game mod reaches the engine through a per-launch authenticated
  loopback bridge (`POST /api/bridge/visible`, `x-espectral-bridge` token);
  uncached uuids are batched to `/v1/presence/query` in the background
  (≤1 req / 3 s, 60 s positive and negative cache). Presence publishing
  follows running instances: `PUT /v1/presence` every 240 s while `share` is
  on, `DELETE` on exit or share-off. Grant refresh at launch is capped at 2 s
  and never blocks or fails the launch.
- **Tab list heads (`tabheads`, on by default).** Vanilla only draws the face
  column when the server runs Mojang authentication (26.2:
  `ClientPacketListener#onlineMode`; 1.21.11: `isLocalServer() ||
  Connection#isEncrypted()`), so offline-mode servers behind AuthMe never got
  one. The new Suite feature forces that check on, which also widens each
  column by the 9 px face so names and the ⚛/★ badge shift together instead of
  overlapping. Skins come from each `PlayerInfo`, never from a network fetch of
  our own.

### Fixed
- **Sneaking no longer hides cosmetics.** `CosmeticLayer` bailed out on
  `AvatarRenderState.isDiscrete`, and in 26.2 `Entity#isDiscrete()` is defined
  as `isShiftKeyDown()` — so every cloak, ear and wrap vanished the moment the
  wearer held shift. The guard is now only invisible-to-viewer and spectator;
  sneaking renders everything, and the crouched body pose (0.5 rad torso tilt,
  lowered head) carries the cosmetics with it because each piece is entered
  from its real `ModelPart` transform. Ears still visibly flatten on sneak.
- **Cloaks no longer clip into the body.** The cloth sim now collides with the
  torso: an armor-aware box (2 px half depth + 0.4 px skin offset, plus 1 px
  chestplate inflation and vanilla's 1.1 px cape-layer offset when a chestplate
  is worn) pushes every non-anchor point to the nearer face, run inside the
  constraint iterations so the cloth slides along the chest instead of
  collapsing, and the box stops at the hip line once the torso hinged away
  (bow). Gravity and wind are rotated into the body frame before stepping, so a
  crouching wearer's cloak still hangs along world-down instead of along the
  tilted torso. The mantle sheet's top row is pinned to the shoulders, so the
  neck seam never detaches.
- **Cosmetics follow the emote pose.** The layer used to draw everything at a
  fixed model-root offset. It now starts from `model.root()` and enters the
  wearer's head (ears, hood), body (cloak, scarf, tatters, wings) or arm
  (runic bands) `ModelPart` before emitting, so the sit root drop (−11 px), the
  bow's hip hinge and the sneak drop move the cloth and ears with the posed
  body instead of leaving them at standing height.
- **Emotes read naturally and no longer clip the body.** The five local emotes
  are re-derived from the player model's real pivots in a new Minecraft-free
  `EmotePose` class (head at the neck, arms at (±5,2), hips at (±1.9,12)) and
  cross-fade in and out over 250 ms: *Saludo* raises the right arm out to the
  side (the old pose rotated it to −π+0.45 rad, i.e. across the face, so the
  hand waved inside the head) and looks towards it; *Aplauso* swings both arms
  forward so the palms actually meet on the centre line (solved contact angle)
  three times a second; *Reverencia* hinges at the hips (head, chest and arms
  rotate about the invariant hip point, so nothing folds); *Sentarse* drops the
  whole model 11 px through the root — cosmetics anchored to the part
  transforms follow — with the legs forward on the ground and arms on the lap;
  *Invocación* swings the arms forward then opens a V clear of the head with a
  0.5 px hover bob. Head and chest offsets stay additive so the player can keep
  looking around mid-emote. `branding-mod/tools/EmotePoseTest.java` samples
  every frame of every emote and asserts the clearances (532 checks).

- **"Vincular Discord" works on a stock install.** The engine had no default
  OAuth client id, so every real install failed with *Discord client id is not
  configured in config.json*. It now falls back to the public Espectral
  application id `1454618588659843072` — the same app `espectral-id` exchanges
  the code with, so `/v1/discord/link` accepts it. `config.json`
  (`discord.client_id`), `DISCORD_CLIENT_ID` and `ESPECTRAL_DISCORD_CLIENT_ID`
  still override it.
- **Identity service points at `id.uhce.top`.** The `espectral.es` zone lapsed
  around 2026-10-22 and `identity_url` still defaulted to
  `https://id.espectral.es` — including the literal value every existing
  install had persisted. The default is now `https://id.uhce.top`, and a
  persisted legacy value (with or without trailing slash) is migrated on config
  load. A custom self-hosted URL is left untouched and `ESPECTRAL_ID_URL` still
  wins.
- **Grants verify across the issuer flip.** Both `https://id.uhce.top` and the
  legacy `https://id.espectral.es` are accepted by the engine verifier and the
  mod's `GrantVerifier`; aud, kid, typ, alg, sub, exp and iat skew are
  unchanged. The service can flip `GRANT_ISS` on its own schedule without
  invalidating grants held by already-shipped clients.
- **Custom main menu now shows its background photo.** Vanilla's
  `blit(Identifier, x0, y0, x1, y1, …)` takes its floats as `u0, u1, v0, v1`
  (checked in the 26.2 and 1.21.11 bytecode). The mod passed `0, 0, 1, 1`,
  which drew one texel of the image (its dark bottom-left corner) across the
  whole screen. The helper is now `Compat.uiBlitUv`, which uses the correct
  order in both lanes.
- **Chat heads show up on plugin-formatted servers.** Servers running a chat
  plugin (the Espectral ones among them) broadcast player chat as a *system*
  message — `<[ADMIN] henMV> asd` — and the feature only mapped signed
  `PlayerChatMessage`s, so those lines never got a head. System lines now
  resolve a sender by matching an exact, whole-word tab-list profile name
  inside the line's sender prefix (the text before the first `>`, `:`, `»` or
  `|`), ignoring bracketed rank tags. Broadcasts with no separator
  (`¡Bienvenido a ESPECTRAL, henMV!`), names that only appear in the message
  body, and names that are a mere substring of a longer word stay headless,
  and signed player messages still take the exact path.
- **Chat heads stay visible while the chat is open.** The heads were drawn only
  in the unfocused HUD pass, so pressing T made them disappear while the text
  stayed. The focused pass (`DrawingFocusedGraphicsAccess`) now draws the head
  and shifts its line by the same 10 px, restoring the pose per line, so
  scrolled lines keep their own heads. The click/tooltip capture pass applies
  the same shift, so links stay clickable where they are drawn.
- **The ★ supporter mark renders as a star.** It inherited the badge font,
  which had no ★ glyph, so it showed as a missing-glyph box after the ⚛ in the
  tab list and nametags. ★ now ships in the badge bitmap font next to a
  redrawn 16 px ⚛ (nucleus and three orbits instead of a crossed circle).

 ## [1.3.14] - 2026-09-06

 ### Added
- **Linux compatibility (.deb for Ubuntu 24.04 / Debian 12+, x86_64).**
  Tauri shell resolves the staged `node-bin/` runtime on Linux, uses
  `$XDG_DATA_HOME` (else `~/.local/share`) for the data dir, and reclaims a
  stale engine port via `/proc` (socket-inode match + `cli.mjs`/node identity
  check). The bundle targets `deb` (with `libwebkit2gtk-4.1` runtime dep;
  release builds run on the oldest supported base for glibc compat), the
  staging script handles the Linux `tar.xz` Node artifact, and
  `scripts/build-linux-deb.sh` documents the native build. Engine: POSIX
  import sources (`~/.minecraft`, Flatpak variants, `~/.lunarclient`),
  JDK discovery skips the Windows-only FastClient path off-Windows, and
  Discord presence tries the Linux abstract socket. File/folder picking on
  Linux uses the native Tauri dialog from the UI (Windows keeps the
  PowerShell picker byte-identical); the engine pick endpoints answer 501
  `UNSUPPORTED_PLATFORM` off-Windows, which the UI surfaces as a cancel.
 - **Client identifies via the `minecraft:brand` handshake.** The bundled jars
   report `espectral:<loader>[:<version>]` (Espectral Menu on Fabric, new
   brand-only `espectral-brand` companion on NeoForge 1.21.1) instead of the
   loader default, so the server plugin can detect Espectral users on join.
   The preset/retro-seed pick the jar per version + loader. Mod versions track
   the launcher release automatically (single source: `package.json`), and the
   version segment is omitted — never faked — when unknown.
 - **Header earns its space: shortcuts + real logo.** The top bar's empty
   center now holds quick pills for the Skin Atelier (deep-links into
   `#/account?section=skin` and scrolls to the 3D visualizer) and the
   Catálogo de Mods, with active-state highlighting. The brand mark drops
   the `✦` glyph for the real Espectral apple logo. Also fixed the vault's
   hero `<section>` never being closed (the rest of the page nested inside
   it in the live DOM).
 
 ### Fixed
 - **Windows installer back to ~31 MB.** The new per-platform node staging
   (added for Linux) keyed off the host OS, so cross-building the NSIS
   installer from WSL staged the 116 MB Linux `node` next to `node.exe`
   and shipped both. Staging now targets `STAGE_NODE_PLATFORM`
   (`win32` in `build-windows-exe.sh`, `linux` in `build-linux-deb.sh`)
   and always prunes the other platform's binary.

 ## [1.3.13] - 2026-09-05

 ### Fixed
 - **Performance preset progress no longer sticks on "Instalando mods...".**
   The install endpoint queues in the background, but the UI read per-byte
   fields the engine never sends, freezing the bar at 0/100 with a premature
   success toast. Progress is now file-count based, the success toast fires
   only on the terminal SSE event, foreign-instance/library/mrpack traffic no
   longer drives the bar, and a fallback timer clears it if the event is lost.
 - **Client Suite feature toggles translate.** All 13 feature names and
   descriptions now have Spanish + English strings instead of hardcoded
   English from the engine registry.
 - **Play panel and "Cuenta Activa" track skin + color changes.** The Home
   account chip and the Play-dock account display used name-only tiles while
   TopChrome showed the fresh avatar. All three now render the skin-head
   avatar with the account color and refresh on profile changes (with a
   cache-buster so replaced bytes never show stale).
 - **Custom-folder instances install mods/configs in their own folder.**
   Mods, client config, `servers.dat`, `options.txt`, and game subdirs now
   resolve under the user-selected `game_dir` instead of leaking into the
   default profile dir, and "Abrir carpeta de mods" opens the effective
   folder (the open-folder guardrail now allows instance game dirs).
 - **Account popover avatars are clean circles.** The active-account card and
   switch-row wrappers painted rounded-square backings behind the circular
   avatar tiles (circle-on-a-rounded-square). Both wrappers are circular now,
   matching every other avatar in the app.

 ## [1.3.12] - 2026-09-05

 ### Added
 - **Skin Atelier: named skin gallery (vanilla workflow).** Save staged uploads
   with a name, import all named skins from the vanilla launcher
   (`launcher_custom_skins.json`, idempotent), rename / delete per card, and
   apply any entry to the active Microsoft account with **Usar**. New
   **Probar** button previews a gallery skin in the rotating 3D stage without
   touching Mojang (also available for offline accounts).
 - **Gallery cards render frozen 3D previews** instead of flat PNGs (paused,
   still draggable; boot lazily on scroll so hidden cards never claim a WebGL
   context). A PNG fallback with a note renders if WebGL is unavailable.
 - **Microsoft account icons follow the skin.** The avatar auto-syncs to the
   head of the account's Minecraft skin (face + hat layer, 64×64) on skin
   fetch / upload / gallery apply. User-uploaded avatars are never clobbered;
   resetting the skin drops only skin-derived avatars.

 ### Fixed
 - **Gallery "Usar" no longer dies with HTTP 405.** Mojang's gateway rings
   disagree on the upload method: at least one ring answers an authenticated
   `PUT /minecraft/profile/skins` with 405 METHOD_NOT_ALLOWED while POST
   succeeds (same token, same bytes). Uploads now go POST-first with a single
   PUT retry on 405 only. Mojang's own rejection reason is surfaced in the
   error message and the server log instead of a bare status.
 - **Skin viewer proportions.** The boot canvas is capped at 300px with the
   aspect ratio locked, so CSS scaling can no longer squeeze skins thin and
   tall. New square pause/play button pauses/resumes rotation.

## [1.3.11] - 2026-09-04

### Changed
- **Fullbright and nofog are now native owned features.** The in-game mod drives gamma live
  (fullbright) and removes fog live (nofog) — no Gamma Utils / Clear Fog jars, no restart.
  Leftover third-party jars are inert; the QoL preset stays installable but is no longer required.
- **Zoom key text fixed: Z, not C.** Hold-to-zoom was always bound to Z; the launcher registry
  said C. It now says Z (`key.keyboard.z`).
- **Launcher toggles reach a running game.** Client feature and macro PATCHes apply live in-game.
- **Macro key support widened.** More keybind forms are accepted, and unrecognized keybinds
  surface per-feature warnings instead of failing silently.
- **Reconcile errors surfaced in the UI.** PATCH responses carry an additive `errors` array; the
  Client Suite toasts them as warnings (listing the feature ids) instead of a blanket success
  toast, without reverting the persisted toggle.
- **Macro editor overhauled.** The keybind box now captures the pressed key (numpad 4 and row 4
  are distinct: `numpad.4` vs `4`); action rows put the value in a full-width box below the
  type selector, with per-type examples (commands need no leading `/`).
- **Page containers unified.** Client Suite, Server Radar, and Version Armory use the same
  centered content rule as the mod catalog, so non-maximized windows keep side margins and
  air under the header.

## [1.3.10] - 2026-09-03

### Fixed
- **Blank window on machines without the WebView2 runtime.** Two layers: the
  NSIS installer now embeds the WebView2 bootstrapper (`embedBootstrapper`)
  instead of downloading it silently at install time, so a failed download
  fails visibly instead of shipping a runtimeless app. As a backstop, the
  shell checks the EdgeUpdate Clients registry key at startup and — if the
  runtime is absent — shows a native dialog offering the official evergreen
  installer instead of booting into a permanent blank frame.

## [1.3.9] - 2026-09-03

### Fixed
- **Fresh 1.3.8 installs opened to a blank dark window.** The rewritten updater
  module called `isTauri()` without importing it, so the whole UI bundle threw
  during startup and nothing mounted. The file carries `// @ts-nocheck` (the
  Svelte 5 `.svelte.ts` parser can't take TS annotations), which is why the
  type-check stayed green. Fixed with the missing import; the packaged bundle
  is now boot-verified in a real browser before release.

## [1.3.8] - 2026-09-03

### Fixed
- **One-click updates failed with "Error opening file for writing … node.exe".**
  Two defects combined: the updater ran the NSIS installer twice
  (`downloadAndInstall()` already installs, then `install()` ran it again over
  the same files), and the engine — which runs on the bundled `node.exe` — was
  still alive when the installer tried to replace that file. The update now
  downloads once, shuts the engine down via a new `POST /api/shutdown`
  (running games are untouched), waits for the file lock to release, runs the
  installer exactly once, and relaunches. The health store's engine self-heal
  is suppressed during the install so it can't respawn `node.exe` mid-write;
  if the install fails, the app restarts the engine instead of staying offline.


## [1.3.7] - 2026-09-03

### Fixed
- **Booting an instance opened two Minecraft windows instead of one.** When the
  game reached the main menu, the engine spawned the AOT trainer immediately —
  a second full game in the same game directory, alongside the one being
  played (double RAM, both writing the same log). Auto-training now waits until
  you close the game, then trains alone, matching what the settings screen
  already promised ("after closing the game"). A manual "train now" click while
  the game runs defers the same way instead of opening a second window, and a
  relaunch during training aborts the trainer spawn (the new session's exit
  re-queues it).
- **The trainer window never closed itself and stayed on as a second instance.**
  The graceful-close step targeted the process "main window", but the training
  game reports no main window, so the close was a guaranteed no-op and the
  10-minute exit wait expired doing nothing. It now asks Windows to close every
  window of the game process (`taskkill` without force, i.e. a polite close
  request), with SIGTERM on other platforms. Force-kill is still never used —
  the cache is only written on a normal exit.


## [Unreleased]

### Added
- **Boot-time JVM flags.** Every launch on Java 21+ now runs with `-XX:-UsePerfData` and
  `-Xverify:none`. A new opt-in `fast_boot` setting (Settings → Engine & Client Features) adds
  `-XX:TieredStopAtLevel=1` (C1-only JIT), which measurably shortens time-to-menu on a modded
  instance at the cost of peak JIT quality once you are in-game. The tradeoff is stated in the UI.
- **In-game Suite UI with a master switch (client config schema 2).** The title, pause and Suite
  screens share one canonical feature registry (`src/engine/suite-registry.json`) that feeds the
  launcher API and is copied verbatim into the mod jar with its EN/ES strings
  (`scripts/sync-suite-registry.mjs`). Configs gain a `suite.enabled` master switch (on by
  default) gating every owned feature; v1 files upgrade in place without touching stored flags.
  Also resolves two defaults against the registry: No Fog defaults to off, and the fullbright
  gamma default is corrected to 1.0.

### Fixed
- Launching under a non-active account failed with a server error since 1.0.0 (a missing resolver
  helper). Launching as any saved account works again.

## [1.3.6] - 2026-09-01

### Fixed
- **The AOT cache was being invalidated on every launch, so the speed-up silently never applied.**
  Fabric's metadata publishes no checksum for two loader jars, so the launcher re-downloaded them
  during each verification pass. The content was identical but the file timestamps changed, and
  Java records path, size and timestamp for every classpath entry — so the JVM refused the 147 MB
  cache and the game paid the full slow boot forever. Fixed in three parts: missing checksums are
  now fetched from Maven and cached; a byte-identical re-download keeps the existing file untouched;
  and the launcher records the trained classpath's stamp, skips a stale cache, and retrains at the
  main menu instead of booting slowly. Caches trained before 1.3.6 retrain once.

### Added
- **Update button in the title bar.** When a signed release is available, an "Actualizar a X.Y.Z"
  chip downloads, installs and relaunches, with progress shown in the button. Replaces the floating
  banner. The launcher also re-checks every 6 hours, so a release published mid-session is noticed
  without a restart.
- The in-app update endpoint is now actually published, so in-app updating works for the first time.

## [1.3.5] - 2026-08-24

### Fixed
- **Microsoft sign-in failed for every browser sign-in** ("Minecraft login failed"): the launcher
  read the wrong field names from Minecraft's token response, so a fully successful sign-in still
  failed at the last step. Failed sign-ins now report the actual HTTP status and error text instead
  of a generic message.

## [1.3.4] - 2026-08-23

### Fixed
- **Discord login still hung**: the component that opens your browser was bundled but never
  registered, so nothing happened. It is now initialized, and if opening the browser fails, the
  launcher shows the URL for you to open manually.

## [1.3.3] - 2026-08-23

### Fixed
- **Discord login now opens in your system browser.** The app's embedded WebView blocks popups, so
  the button spun forever. Sign-in happens in your real browser and the app claims the session
  through a one-time link.
- **The density toggle (Compacto/Espacioso) did nothing** — a CSS scoping bug meant none of the
  compact rules could ever match. Instance tiles now visibly resize.
- **Server cards**: removed the decorative ping sparkline. It was derived from a hash, not measured,
  and it overlapped the server info.
- **Orphaned engine after a force-quit**: killing the app from Task Manager left the engine holding
  its port, and the next launch would talk to a stale process. The engine now exits with the app.

## [1.3.2] - 2026-08-23

### Fixed
- Discord sign-in failed with "Failed to fetch" in the desktop app: the engine omitted a required
  CORS header for credentialed requests.

## [1.3.1] - 2026-08-23

First public download build.

### Fixed
- **Fresh installs failed at "natives extraction timed out"** and could never launch the game. The
  bundled Node runtime is now pinned to a version that does not stall during archive extraction.
  Do not distribute 1.3.0 installers.
- The version reported by the launcher is now the real package version in both development and
  installed layouts.
- If Fabric's metadata service is unreachable, the launcher falls back to its cached copy instead of
  blocking launches.

## [1.3.0] - 2026-08-22

Interface rebuild and optional Discord identity.

### Added
- **New interface**: instance rail home screen, `Ctrl+K` command palette, picture-in-picture launch
  log, account popover, and an ambient backdrop that shifts hue to match the selected instance's
  loader. Every screen was rebuilt, and both dark and light themes re-tuned.
- **Optional Discord sign-in**: link your Discord name and avatar as an identity separate from your
  Minecraft accounts. Fully optional — anonymous use is supported everywhere. No Discord tokens are
  ever stored.
- New Fabric instances arrive pre-provisioned: the performance mod preset is queued on creation and
  the AOT cache shows as ready to train.

### Changed
- Zoom keybind moved from **C** to **Z**.
- "No Fog" now defaults to on.
- Instance tiles are about 30% shorter and sit directly on the backdrop.
- Copying a server address no longer shows a toast.
- Deleting an instance no longer asks for confirmation.
- AOT training retries transient download failures and reports the exact failing URL on give-up.

## [1.2.0] - 2026-08-21

Zoom is now built into the Espectral mod — no third-party jar needed.

### Added
- **Zoom**: hold the zoom key to ease the field of view to 0.25x, frame-rate independent, with
  smooth camera engaged while held. It applies live, without restarting the game, and the keybind
  appears in Minecraft's Controls screen.

### Changed
- Zoom is now provided by the Espectral mod itself; the launcher no longer manages an Ok Zoomer jar
  for it. The quality-of-life preset is fullbright and no-fog only. If an older instance still has
  Ok Zoomer installed, disable it on the Mods page to avoid a duplicate keybind.

## [1.1.1] — 2026-08-20

Visual polish. No new features.

### Changed
- Contrast and colour tokens reworked: lighter muted text, desaturated glass surfaces, tokenized
  shadows, a double focus ring, and a light-theme accent that meets WCAG AA on both light
  backgrounds.
- Layout: wider content ceiling, shorter title bar, tightened gaps, responsive card padding.
- Motion: softer glass sheen and orbs, and a `prefers-reduced-motion` guard.
- The pixel font is now limited to the play button and the instance monogram.

## [1.1.0] — 2026-08-20

Fix release.

### Fixed
- **Launching as a non-active account ignored the chosen account** — the account was only honoured
  in dry-run.
- **Native libraries were shared between accounts**; each account now gets its own natives and run
  directory, so concurrent launches cannot collide.
- **The in-game menu was unreachable on older Fabric instances**: the Espectral mod jar is now
  seeded into `mods/` automatically when it is missing.
- **The in-game menu keybind was undiscoverable**: it is now a real keybind, visible and remappable
  in Minecraft's Controls screen.
- **Instance detail had no log selector** when several games were running; it now matches the home
  screen.

### Changed
- Home-screen banners collapsed to a single prioritized slot, and toasts no longer cover the title
  bar on narrow windows.

## [1.0.0] — 2026-08-19

First public open-source release.

### Added — Espectral client mod
- The bundled Fabric mod gains an in-game toggle menu (keybind, plus a title-screen button), a
  versioned config file, and a feature list shared with the launcher.
- Launcher ↔ mod contract: one versioned file, `<instance>/config/espectral-client.json`, written by
  both sides with unknown fields preserved and atomic writes. The launcher seeds defaults; the mod
  writes on toggle.
- Features owned by the mod (macros) apply live in-game. Managed features (fullbright, no-fog, zoom)
  flip a flag that the launcher reconciles against `mods/` at the next launch.
- On Fabric instances the mod's fullbright takes precedence over the launcher's gamma seeding.

### Added — Client page
- A new **Client** page mirrors the in-game menu: per-instance feature toggles and a macro editor.

### Added — macros
- Keybind-triggered chat and command macros (for example `/hub`), with a per-key repeat guard.
  Deliberately limited: no auto-clicker, no CPS manipulation, no anti-AFK, no combat automation.

### Added — concurrent launches
- Launch the same instance several times at once, each under a different account.
- Non-active accounts get an isolated run directory (own options, logs and saves) while versions,
  libraries and mods stay shared and read-only.
- Per-game launch logs with a live selector.
- Discord presence follows the most recently started game and clears when the last one exits.

### Added — Microsoft sign-in
- Clear "pending Mojang approval" explanation instead of a raw Microsoft error code when using the
  default application ID.
- Documented bring-your-own client ID path — see `docs/msa-byo-client-id.md`.

### Notes
- The desktop shell is Windows-only: port reclaim shells out to `netstat`/`taskkill` and bundling is
  NSIS-only. The engine, UI and mod are portable.

## [0.9.0 and earlier]

Pre-release development: the vanilla, Fabric and NeoForge resolvers, `.mrpack` import, Modrinth
integration, Microsoft device-code sign-in, settings import from other launchers, AOT boot caching,
the Tauri desktop shell, and the espectral.es-styled interface.
