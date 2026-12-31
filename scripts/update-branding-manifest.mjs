#!/usr/bin/env node
/* ==========================================================================
 * update-branding-manifest.mjs — (re)generate assets/branding/branding.json
 * from the built brand-mod jars.
 *
 * The branding preset installs the Espectral brand/suite mod from bundled jars
 * (assets/branding/*.jar) into an instance's mods/ dir — no Modrinth round
 * trip. Multiple loaders can coexist on the same Minecraft version (e.g.
 * 1.21.1 Fabric Suite + 1.21.1 NeoForge Brand), and a single jar can cover a
 * compatible range of point releases (e.g. 26.1..26.1.2, 1.21..1.21.1).
 *
 * Run: node scripts/update-branding-manifest.mjs   (after building the mods)
 * ========================================================================== */
import { createHash } from 'node:crypto';
import { readdirSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const BRANDING_DIR = path.join(ROOT, 'assets', 'branding');

const RE = /^(espectral-menu|espectral-brand)-(\d[\w.]*)-(\d+\.\d+\.\d+)\.jar$/;
const MOD_OF = {
  'espectral-menu': { mod_id: 'espectral-menu', mod_name: 'Espectral Menu' },
  'espectral-brand': { mod_id: 'espectral-brand', mod_name: 'Espectral Brand' },
};

// Explicit game-version coverage for multi-version Fabric Suite lanes.
// Keep aligned with each lane's fabric.mod.json minecraft dependency range.
const FABRIC_RANGE_OF = {
  '1.15.2': ['1.15.2'],
  '1.16.5': ['1.16.5'],
  '1.21.1': ['1.21', '1.21.1'],
  '1.21.4': ['1.21.2', '1.21.3', '1.21.4'],
  '1.21.5': ['1.21.5'],
  '1.21.8': ['1.21.6', '1.21.7', '1.21.8'],
  '1.21.10': ['1.21.9', '1.21.10'],
  '1.21.11': ['1.21.11'],
  '26.1': ['26.1', '26.1.1', '26.1.2'],
  '26.2': ['26.2'],
  '26.3': ['26.3'],
  '26.4': ['26.4', '26.4.1'],
};

// Versions whose self-contained Fabric Suite jar also backs Vanilla instances
// via an isolated Fabric Loader bootstrap (-Dfabric.modsFolder=.espectral-suite
// and -Despectral.brand.loader=vanilla).
const VANILLA_SUITE_VERSIONS = new Set(['1.15.2', '1.16.5']);

/** Entry names stored in a jar (central directory only — no extraction). */
function jarEntries(abs) {
  const buf = readFileSync(abs);
  const eocd = buf.lastIndexOf(Buffer.from([0x50, 0x4b, 0x05, 0x06]));
  if (eocd < 0) return new Set();
  const count = buf.readUInt16LE(eocd + 10);
  let off = buf.readUInt32LE(eocd + 16);
  const names = new Set();
  for (let i = 0; i < count && off + 46 <= buf.length; i++) {
    if (buf.readUInt32LE(off) !== 0x02014b50) break;
    const nlen = buf.readUInt16LE(off + 28);
    const elen = buf.readUInt16LE(off + 30);
    const clen = buf.readUInt16LE(off + 32);
    names.add(buf.toString('utf8', off + 46, off + 46 + nlen));
    off += 46 + nlen + elen + clen;
  }
  return names;
}

/** Loader a bundled jar targets, decided from its packaging. */
function loaderOf(abs, prefix) {
  if (prefix === 'espectral-brand') return 'neoforge';
  const entries = jarEntries(abs);
  if (entries.has('META-INF/neoforge.mods.toml') || entries.has('META-INF/mods.toml')) return 'neoforge';
  if (entries.has('fabric.mod.json')) return 'fabric';
  if (entries.has('mcmod.info')) return 'forge';
  return 'fabric';
}

function gameVersionsOf(jar) {
  if (jar.prefix === 'espectral-menu' && jar.loader === 'fabric' && FABRIC_RANGE_OF[jar.game_version]) {
    return FABRIC_RANGE_OF[jar.game_version];
  }
  return [jar.game_version];
}

function loadersOf(jar) {
  if (jar.prefix === 'espectral-menu' && jar.loader === 'fabric' && VANILLA_SUITE_VERSIONS.has(jar.game_version)) {
    return ['fabric', 'vanilla'];
  }
  return [jar.loader];
}

const jars = readdirSync(BRANDING_DIR)
  .filter((f) => RE.test(f))
  .map((f) => {
    const m = RE.exec(f);
    const abs = path.join(BRANDING_DIR, f);
    const data = readFileSync(abs);
    const jar = {
      filename: f,
      prefix: m[1],
      game_version: m[2],
      mod_version: m[3],
      loader: loaderOf(abs, m[1]),
      sha1: createHash('sha1').update(data).digest('hex'),
      size: data.length,
      mtimeMs: statSync(abs).mtimeMs,
    };
    jar.game_versions = gameVersionsOf(jar);
    jar.loaders = loadersOf(jar);
    return jar;
  })
  .sort((a, b) => a.game_version.localeCompare(b.game_version) || a.loader.localeCompare(b.loader));

// Fail loud if two jars claim the same (game_version, loader) pair.
const seenPairs = new Map();
for (const j of jars) {
  for (const v of j.game_versions) {
    for (const l of j.loaders) {
      const key = `${v}/${l}`;
      if (seenPairs.has(key)) {
        console.error(`[branding] duplicate coverage for ${key}: ${seenPairs.get(key)} and ${j.filename}`);
        process.exit(1);
      }
      seenPairs.set(key, j.filename);
    }
  }
}

// All jars ship one launcher release: the manifest pins a single mod_version.
const builtVersions = new Set(jars.map((j) => j.mod_version));
if (builtVersions.size > 1) {
  console.error(`[branding] mixed mod versions: ${[...builtVersions].join(', ')} — rebuild all jars from the same tree`);
  process.exit(1);
}

if (jars.length === 0) {
  console.error('[branding] no espectral-menu-*.jar / espectral-brand-*.jar found in assets/branding — build the mods first');
  process.exit(1);
}

const entries = jars.map((j) => ({
  filename: j.filename,
  sha1: j.sha1,
  size: j.size,
  loaders: j.loaders,
  game_versions: j.game_versions,
  mod_id: MOD_OF[j.prefix].mod_id,
  mod_name: MOD_OF[j.prefix].mod_name,
}));

// Backward-compatible `mods` map (keyed by game_version). When two loaders share
// a version (e.g. 1.21.1 Fabric + NeoForge), prefer the full Suite jar here;
// modern engine builds read `entries` directly for full multi-loader support.
const legacyMods = {};
for (const j of jars) {
  for (const v of j.game_versions) {
    if (legacyMods[v] && legacyMods[v].mod_id === 'espectral-menu') continue;
    legacyMods[v] = {
      filename: j.filename,
      sha1: j.sha1,
      size: j.size,
      loaders: j.loaders,
      mod_id: MOD_OF[j.prefix].mod_id,
      mod_name: MOD_OF[j.prefix].mod_name,
    };
  }
}

const manifest = {
  mod_id: 'espectral-menu',
  mod_name: 'Espectral Menu',
  mod_version: jars[0].mod_version,
  entries,
  mods: legacyMods,
};

writeFileSync(path.join(BRANDING_DIR, 'branding.json'), `${JSON.stringify(manifest, null, 2)}\n`);
console.log(
  `[branding] wrote branding.json (${entries.length} jars covering ${seenPairs.size} version/loader targets, v${jars[0].mod_version})`,
);
