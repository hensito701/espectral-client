#!/usr/bin/env node
/**
 * verify-branding.mjs — verify assets/branding/branding.json against the
 * committed jars on disk (SHA-1, byte size, completeness, single mod_version,
 * and no duplicate (game_version, loader) entries). Zero external dependencies.
 *
 * Run: npm run branding:verify
 */
import { createHash } from 'node:crypto';
import { existsSync, readdirSync, readFileSync, statSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const BRANDING_DIR = path.join(ROOT, 'assets', 'branding');
const MANIFEST_PATH = path.join(BRANDING_DIR, 'branding.json');
const JAR_RE = /^(espectral-menu|espectral-brand)-.*\.jar$/;

function fail(msg) {
  console.error(`[branding:verify] FAIL: ${msg}`);
  process.exit(1);
}

if (!existsSync(MANIFEST_PATH)) fail(`missing manifest: ${MANIFEST_PATH}`);

let manifest;
try {
  manifest = JSON.parse(readFileSync(MANIFEST_PATH, 'utf8'));
} catch (err) {
  fail(`invalid JSON in ${MANIFEST_PATH}: ${err.message}`);
}

if (!Array.isArray(manifest.entries) || manifest.entries.length === 0) {
  fail('branding.json must contain a non-empty entries array');
}

const listed = new Set();
const seenPairs = new Map();
const seenVersions = new Set();
const byFile = new Map();

for (const entry of manifest.entries) {
  if (!entry || typeof entry.filename !== 'string' || !JAR_RE.test(entry.filename)) {
    fail(`invalid entry filename: ${JSON.stringify(entry?.filename)}`);
  }
  if (listed.has(entry.filename)) {
    fail(`duplicate manifest entry for ${entry.filename}`);
  }
  listed.add(entry.filename);
  byFile.set(entry.filename, entry);

  const abs = path.join(BRANDING_DIR, entry.filename);
  if (!existsSync(abs)) fail(`missing jar on disk: ${abs}`);

  const stat = statSync(abs);
  if (stat.size !== entry.size) {
    fail(`size mismatch for ${entry.filename}: manifest=${entry.size} disk=${stat.size}`);
  }
  const sha1 = createHash('sha1').update(readFileSync(abs)).digest('hex');
  if (sha1 !== entry.sha1) {
    fail(`sha1 mismatch for ${entry.filename}: manifest=${entry.sha1} disk=${sha1}`);
  }

  const verMatch = /-(\d+\.\d+\.\d+)\.jar$/.exec(entry.filename);
  if (verMatch) seenVersions.add(verMatch[1]);

  if (!Array.isArray(entry.loaders) || entry.loaders.length === 0) {
    fail(`missing loaders array for ${entry.filename}`);
  }
  if (!Array.isArray(entry.game_versions) || entry.game_versions.length === 0) {
    fail(`missing game_versions array for ${entry.filename}`);
  }
  for (const v of entry.game_versions) {
    for (const l of entry.loaders) {
      const key = `${v}/${l}`;
      if (seenPairs.has(key)) {
        fail(`duplicate coverage for ${key}: ${seenPairs.get(key)} and ${entry.filename}`);
      }
      seenPairs.set(key, entry.filename);
    }
  }
}

if (seenVersions.size > 1) {
  fail(`mixed mod versions in assets/branding: ${[...seenVersions].join(', ')}`);
}
if (manifest.mod_version && seenVersions.size === 1 && !seenVersions.has(manifest.mod_version)) {
  fail(`manifest mod_version=${manifest.mod_version} does not match jars (${[...seenVersions][0]})`);
}

for (const file of readdirSync(BRANDING_DIR)) {
  if (JAR_RE.test(file) && !listed.has(file)) {
    fail(`unlisted jar in assets/branding/: ${file} (run node scripts/update-branding-manifest.mjs)`);
  }
}

if (manifest.mods && typeof manifest.mods === 'object') {
  for (const [gv, mod] of Object.entries(manifest.mods)) {
    const entry = byFile.get(mod?.filename);
    if (!entry) fail(`mods[${gv}] references unknown jar: ${mod?.filename}`);
    if (mod.sha1 !== entry.sha1 || mod.size !== entry.size) {
      fail(`mods[${gv}] digest/size disagrees with entries[] for ${mod.filename}`);
    }
  }
}

console.log(
  `[branding:verify] OK (${manifest.entries.length} jars, ${seenPairs.size} version/loader targets, v${manifest.mod_version})`,
);
