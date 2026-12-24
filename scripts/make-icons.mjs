#!/usr/bin/env node
/* ==========================================================================
 * make-icons.mjs — PNG-in-ICO writer (Node builtins only, no ImageMagick).
 *
 * The app icon lives in assets/icon/<size>.png, exported from the SVGs next to
 * them: icon.svg for 64px and up, icon-32-48.svg (heavier rings) and one
 * pixel-exact SVG each for 16, 20 and 24px. From those PNGs this script writes:
 *   blood/assets/images/icon.ico  every size in ICO_SIZES. build-windows.sh
 *                                 embeds it in the exe and installer-blood.nsi
 *                                 uses it for the installer.
 *   the fixed-name copies in COPIES, read by the launcher UI and the site.
 *
 * The .deb does not read the .ico: build-linux-deb.sh installs assets/icon.
 *
 * ICO layout: 6-byte ICONDIR (reserved=0, type=1, count=N) + N x 16-byte
 * ICONDIRENTRY (width, height, 0=256, colors=0, reserved=0, planes=1, bpp=32,
 * bytesInRes, imageOffset) + raw PNG bytes.
 *
 * Run: node scripts/make-icons.mjs
 * ========================================================================== */

import { copyFileSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const ICON_DIR = join(ROOT, 'assets', 'icon');
const OUT_DIR = join(ROOT, 'blood', 'assets', 'images');

const ICO_SIZES = [16, 20, 24, 32, 40, 48, 64, 128, 256];

const COPIES = [
  { from: '32.png', to: 'blood/assets/images/favicon.png' },
  { from: '256.png', to: 'blood/assets/images/logo_circle.png' },
  { from: 'small-256.png', to: 'blood/assets/images/logo_small.png' }, // top bar: icon-32-48.svg at 256px
  { from: '32.png', to: 'assets/site/favicon.png' },
  { from: '180.png', to: 'assets/site/apple-touch-icon.png' },
  { from: '256.png', to: 'assets/site/logo_circle.png' },
];

/** Reads a PNG's width/height from the IHDR chunk (bytes 16..24). */
function pngSize(buf) {
  if (buf.length < 24 || buf.toString('latin1', 1, 4) !== 'PNG') {
    throw new Error(`no es un PNG válido (${buf.length} bytes)`);
  }
  return { width: buf.readUInt32BE(16), height: buf.readUInt32BE(20) };
}

/** Builds a complete .ico buffer embedding the given PNGs. */
function buildIco(images) {
  const count = images.length;

  const header = Buffer.alloc(6);
  header.writeUInt16LE(0, 0); // reserved
  header.writeUInt16LE(1, 2); // type: 1 = icon
  header.writeUInt16LE(count, 4);

  const entries = Buffer.alloc(16 * count);
  const body = [];
  let offset = header.length + entries.length;

  images.forEach(({ png, size }, i) => {
    const e = entries.subarray(i * 16, i * 16 + 16);
    const dim = size === 256 ? 0 : size; // 0 encodes 256
    e.writeUInt8(dim, 0); // width
    e.writeUInt8(dim, 1); // height
    e.writeUInt8(0, 2); // palette count
    e.writeUInt8(0, 3); // reserved
    e.writeUInt16LE(1, 4); // color planes
    e.writeUInt16LE(32, 6); // bits per pixel
    e.writeUInt32LE(png.length, 8); // bytes in resource
    e.writeUInt32LE(offset, 12); // image offset
    body.push(png);
    offset += png.length;
  });

  return Buffer.concat([header, entries, ...body]);
}

function main() {
  mkdirSync(OUT_DIR, { recursive: true });

  const images = ICO_SIZES.map((size) => {
    const file = `${size}.png`;
    const png = readFileSync(join(ICON_DIR, file));
    const { width, height } = pngSize(png);
    if (width !== size || height !== size) {
      console.warn(
        `[make-icons] aviso: ${file} es ${width}x${height}, se esperaba ${size}x${size} — se incrusta tal cual (entrada forzada a ${size}).`,
      );
    } else {
      console.log(`[make-icons] ${file}: ${width}x${height} (${png.length} bytes)`);
    }
    return { png, size };
  });

  const ico = buildIco(images);
  writeFileSync(join(OUT_DIR, 'icon.ico'), ico);
  console.log(`[make-icons] escribió blood/assets/images/icon.ico (${ico.length} bytes, ${images.length} entradas)`);

  for (const { from, to } of COPIES) {
    copyFileSync(join(ICON_DIR, from), join(ROOT, to));
    console.log(`[make-icons] escribió ${to} (${from})`);
  }
}

main();
