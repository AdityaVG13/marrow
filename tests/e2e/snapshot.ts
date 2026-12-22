#!/usr/bin/env bun
/**
 * Pure-Bun PNG decoder/encoder and keyframe snapshot comparator (zero native deps).
 *
 * Supports PNG color types 0 (Gray), 2 (RGB), 3 (Indexed PLTE+tRNS), 4 (Gray+Alpha),
 * and 6 (RGBA); bit depths 1, 2, 4, 8, and 16; all 5 scanline filters (None, Sub, Up,
 * Average, Paeth); multi-IDAT streams; and Adam7 interlacing.
 *
 * Usage:
 *   bun tests/e2e/snapshot.ts --self-test
 *   bun tests/e2e/snapshot.ts compare <actual.png> <expected.png> [--diff <out.png>] [--threshold 0.015]
 *   bun tests/e2e/snapshot.ts info <file.png>
 */

import {
  lstatSync,
  mkdirSync,
  readFileSync,
  realpathSync,
  rmSync,
  statSync,
  writeFileSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { basename, dirname, isAbsolute, join, relative, resolve } from "node:path";
import { deflateSync, inflateSync } from "node:zlib";

export interface RgbaImage {
  width: number;
  height: number;
  data: Uint8Array;
}

export interface PngInfo {
  width: number;
  height: number;
  bitDepth: number;
  colorType: number;
  interlace: number;
}

export interface SnapshotDiff {
  width: number;
  height: number;
  expectedWidth: number;
  expectedHeight: number;
  dimensionMismatch: boolean;
  mae: number;
  maePct: number;
  maeRgb: number;
  maeRgbPct: number;
  rmse: number;
  rmsePct: number;
  rmse255: number;
  maxChannelDelta: number;
  changedPixels: number;
  totalPixels: number;
  changedPixelPct: number;
  threshold: number;
  passed: boolean;
  diffPath: string | null;
}

export const DEFAULT_THRESHOLD = 0.015;
export const DEFAULT_AMPLIFY = 5;

const E2E_DIR = dirname(resolve(import.meta.path));
const REPO_ROOT = resolve(E2E_DIR, "..", "..");
const TEMP_BASE =
  process.platform === "win32"
    ? "C:\\Users\\Lukem\\AppData\\Local\\Temp\\opencode"
    : join(tmpdir(), "opencode");

export const DEFAULT_DIFF_DIR = join(TEMP_BASE, "marrow-e2e-diffs");

const MAX_PNG_DIM = 32768;
const MAX_PNG_PIXELS = 64_000_000;
const MAX_IDAT_BYTES = 128 * 1024 * 1024;

function normalizeForCompare(p: string): string {
  const r = resolve(p);
  return process.platform === "win32" ? r.toLowerCase() : r;
}

function isWithinDir(candidate: string, root: string, allowEqual = false): boolean {
  const c = normalizeForCompare(candidate);
  const r = normalizeForCompare(root);
  if (c === r) return allowEqual;
  const rel = relative(r, c);
  return rel.length > 0 && !rel.startsWith("..") && !isAbsolute(rel);
}

function canonicalizeExisting(target: string, label: string): string {
  const resolved = resolve(target);
  const tail: string[] = [];
  let cur = resolved;
  while (true) {
    try {
      const st = lstatSync(cur);
      if (st.isSymbolicLink()) {
        // Throws ENOENT for dangling symlinks so callers never traverse or create through them.
        const real = realpathSync(cur);
        return tail.length === 0 ? real : join(real, ...tail.reverse());
      }
      const realBase = realpathSync(cur);
      return tail.length === 0 ? realBase : join(realBase, ...tail.reverse());
    } catch (err) {
      const code = (err as NodeJS.ErrnoException | null)?.code;
      if (code === "ENOENT") {
        // Distinguish a dangling symlink at `cur` from a merely missing path component.
        let isDanglingLink = false;
        try {
          isDanglingLink = lstatSync(cur).isSymbolicLink();
        } catch {
          isDanglingLink = false;
        }
        if (isDanglingLink) {
          throw new Error(`Dangling symlink rejected in ${label}: '${target}'`);
        }
        const parent = dirname(cur);
        if (parent === cur) return resolved;
        tail.push(basename(cur));
        cur = parent;
        continue;
      }
      throw new Error(
        `Cannot resolve ${label} '${target}': ${code ?? (err instanceof Error ? err.message : String(err))}`
      );
    }
  }
}

function assertNoTraversalSyntax(rawPath: string, label: string): string {
  if (typeof rawPath !== "string" || rawPath.trim().length === 0) {
    throw new Error(`Invalid ${label}: path must be a non-empty string`);
  }
  if (/[\x00-\x1f\x7f]/.test(rawPath)) {
    throw new Error(`Invalid ${label}: path contains control or NUL characters`);
  }
  const trimmed = rawPath.trim();
  if (/^(?:\\\\|\/\/)/.test(trimmed)) {
    throw new Error(`Invalid ${label}: UNC and device paths are not allowed ('${trimmed}')`);
  }
  const hasDrivePrefix = /^[A-Za-z]:/.test(trimmed);
  if (hasDrivePrefix && !/^[A-Za-z]:[\\/]/.test(trimmed)) {
    throw new Error(`Invalid ${label}: drive-relative paths are not allowed ('${trimmed}')`);
  }
  if (trimmed.indexOf(":", hasDrivePrefix ? 2 : 0) !== -1) {
    throw new Error(`Invalid ${label}: unexpected ':' in path ('${trimmed}')`);
  }
  const withoutDrive = hasDrivePrefix ? trimmed.slice(2) : trimmed;
  for (const seg of withoutDrive.split(/[\\/]+/)) {
    if (seg === "..") {
      throw new Error(`Path traversal rejected in ${label}: '${trimmed}' contains '..'`);
    }
  }
  return trimmed;
}

function defaultAllowedRoots(): string[] {
  const unique = new Map<string, string>();
  for (const dir of [DEFAULT_DIFF_DIR, TEMP_BASE, process.cwd(), REPO_ROOT, tmpdir()]) {
    const resolved = resolve(dir);
    unique.set(normalizeForCompare(resolved), resolved);
  }
  // Check deepest roots first so a symlink inside a narrow root cannot escape to a broader ancestor.
  return [...unique.values()].sort((a, b) => b.length - a.length);
}

function matchAllowedRoot(
  resolved: string,
  rawPath: string,
  label: string,
  allowedRoot?: string
): string {
  if (allowedRoot !== undefined) {
    const root = resolve(allowedRoot);
    if (!isWithinDir(resolved, root, false)) {
      throw new Error(`Path traversal rejected in ${label}: '${rawPath}' escapes '${root}'`);
    }
    return root;
  }
  const matched = defaultAllowedRoots().find((r) => isWithinDir(resolved, r, false));
  if (!matched) {
    throw new Error(`Path traversal rejected in ${label}: '${rawPath}' is outside allowed roots`);
  }
  return matched;
}

export function resolveSafeReadPath(
  rawPath: string,
  label = "input path",
  allowedRoot?: string
): string {
  const cleaned = assertNoTraversalSyntax(rawPath, label);
  const resolved = resolve(allowedRoot ?? process.cwd(), cleaned);
  const root = matchAllowedRoot(resolved, rawPath, label, allowedRoot);
  if (!isWithinDir(canonicalizeExisting(resolved, label), canonicalizeExisting(root, label), false)) {
    throw new Error(`Symlink escape rejected in ${label}: '${rawPath}' resolves outside '${root}'`);
  }
  return resolved;
}

export function resolveSafeWritePath(
  rawPath: string,
  label = "output path",
  allowedRoot?: string
): string {
  const cleaned = assertNoTraversalSyntax(rawPath, label);
  if (/[\\/]$/.test(cleaned)) {
    throw new Error(`Invalid ${label}: output path must name a file, not a directory ('${cleaned}')`);
  }
  const resolved = resolve(allowedRoot ?? process.cwd(), cleaned);
  const root = matchAllowedRoot(resolved, rawPath, label, allowedRoot);
  try {
    const st = lstatSync(resolved);
    if (st.isSymbolicLink()) {
      throw new Error(`Symlink target rejected in ${label}: '${rawPath}'`);
    }
    if (st.isDirectory()) {
      throw new Error(`Invalid ${label}: output path is an existing directory ('${rawPath}')`);
    }
  } catch (err) {
    const code = (err as NodeJS.ErrnoException | null)?.code;
    if (code !== "ENOENT") throw err;
  }
  if (!isWithinDir(canonicalizeExisting(resolved, label), canonicalizeExisting(root, label), false)) {
    throw new Error(`Symlink escape rejected in ${label}: '${rawPath}' resolves outside '${root}'`);
  }
  return resolved;
}

function safeDiffFileName(expectedPath: string): string {
  const base = basename(expectedPath).replace(/\.png$/i, "");
  const cleaned = base.replace(/[^A-Za-z0-9._-]+/g, "_").replace(/^\.+/, "");
  const stem = cleaned.length > 0 && cleaned !== "." && cleaned !== ".." ? cleaned : "snapshot";
  return `${stem}-diff.png`;
}

function readPngFileSafe(
  rawPath: string,
  label: string,
  allowedRoot?: string
): { path: string; bytes: Uint8Array } {
  const resolved = resolveSafeReadPath(rawPath, label, allowedRoot);
  let st: ReturnType<typeof statSync>;
  try {
    st = statSync(resolved);
  } catch (err) {
    const e = err as NodeJS.ErrnoException;
    throw new Error(`Cannot read ${label} '${resolved}': ${e.code ?? e.message}`);
  }
  if (!st.isFile()) {
    throw new Error(`Invalid ${label} '${resolved}': not a regular file`);
  }
  try {
    return { path: resolved, bytes: new Uint8Array(readFileSync(resolved)) };
  } catch (err) {
    const e = err as NodeJS.ErrnoException;
    throw new Error(`Cannot read ${label} '${resolved}': ${e.code ?? e.message}`);
  }
}

function expectedInflatedLength(
  width: number,
  height: number,
  bitDepth: number,
  channels: number,
  interlace: number
): number {
  const passBytes = (pw: number, ph: number): number => {
    if (pw <= 0 || ph <= 0) return 0;
    return ph * (1 + Math.ceil((pw * bitDepth * channels) / 8));
  };
  if (interlace === 0) return passBytes(width, height);
  let total = 0;
  for (let p = 0; p < 7; p++) {
    const pw = Math.floor((width - ADAM7_X0[p]! + ADAM7_DX[p]! - 1) / ADAM7_DX[p]!);
    const ph = Math.floor((height - ADAM7_Y0[p]! + ADAM7_DY[p]! - 1) / ADAM7_DY[p]!);
    total += passBytes(pw, ph);
  }
  return total;
}

function validateRgbaImage(img: RgbaImage, label: string): void {
  if (
    !Number.isInteger(img.width) ||
    !Number.isInteger(img.height) ||
    img.width < 0 ||
    img.height < 0 ||
    img.width > MAX_PNG_DIM ||
    img.height > MAX_PNG_DIM
  ) {
    throw new Error(`Invalid ${label} dimensions: ${img.width}x${img.height}`);
  }
  const pixels = img.width * img.height;
  if (pixels > MAX_PNG_PIXELS) {
    throw new Error(`Invalid ${label}: pixel count ${pixels} exceeds limit ${MAX_PNG_PIXELS}`);
  }
  const expectedBytes = pixels * 4;
  if (!(img.data instanceof Uint8Array) || img.data.length !== expectedBytes) {
    throw new Error(
      `Invalid ${label} buffer: expected ${expectedBytes} RGBA bytes, got ${img.data?.length ?? "none"}`
    );
  }
}

const PNG_SIG = new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
const ADAM7_X0 = [0, 4, 0, 2, 0, 1, 0];
const ADAM7_Y0 = [0, 0, 4, 0, 2, 0, 1];
const ADAM7_DX = [8, 8, 4, 4, 2, 2, 1];
const ADAM7_DY = [8, 8, 8, 4, 4, 2, 2];

const CRC_TABLE = (() => {
  const t = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) {
      c = (c & 1) !== 0 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    }
    t[n] = c >>> 0;
  }
  return t;
})();

function crc32Update(crc: number, bytes: Uint8Array, start = 0, len = bytes.length - start): number {
  let c = crc ^ 0xffffffff;
  const end = start + len;
  for (let i = start; i < end; i++) {
    c = CRC_TABLE[(c ^ bytes[i]!) & 0xff]! ^ (c >>> 8);
  }
  return (c ^ 0xffffffff) >>> 0;
}

function readU16BE(b: Uint8Array, off: number): number {
  return ((b[off]! << 8) | b[off + 1]!) >>> 0;
}

function readU32BE(b: Uint8Array, off: number): number {
  return (
    ((b[off]! << 24) | (b[off + 1]! << 16) | (b[off + 2]! << 8) | b[off + 3]!) >>> 0
  );
}

function writeU32BE(b: Uint8Array, off: number, val: number): void {
  b[off] = (val >>> 24) & 0xff;
  b[off + 1] = (val >>> 16) & 0xff;
  b[off + 2] = (val >>> 8) & 0xff;
  b[off + 3] = val & 0xff;
}

function paeth(a: number, b: number, c: number): number {
  const p = a + b - c;
  const pa = Math.abs(p - a);
  const pb = Math.abs(p - b);
  const pc = Math.abs(p - c);
  if (pa <= pb && pa <= pc) return a;
  if (pb <= pc) return b;
  return c;
}

function channelsForColorType(colorType: number): number {
  switch (colorType) {
    case 0: return 1;
    case 2: return 3;
    case 3: return 1;
    case 4: return 2;
    case 6: return 4;
    default: throw new Error(`Unsupported PNG color type: ${colorType}`);
  }
}

function scaleSampleTo8(raw: number, bitDepth: number): number {
  switch (bitDepth) {
    case 1: return raw * 255;
    case 2: return raw * 85;
    case 4: return raw * 17;
    case 8: return raw;
    case 16: return raw >>> 8;
    default: throw new Error(`Unsupported PNG bit depth: ${bitDepth}`);
  }
}

function unfilterPass(
  raw: Uint8Array,
  offset: number,
  width: number,
  height: number,
  bitDepth: number,
  channels: number
): { pixels: Uint8Array; nextOffset: number; rowBytes: number } {
  const bitsPerPixel = bitDepth * channels;
  const rowBytes = Math.ceil((width * bitsPerPixel) / 8);
  const bpp = Math.max(1, Math.ceil(bitsPerPixel / 8));
  const need = height * (1 + rowBytes);
  if (offset + need > raw.length) {
    throw new Error(
      `Truncated PNG image data: need ${offset + need} bytes, got ${raw.length}`
    );
  }
  const out = new Uint8Array(height * rowBytes);
  let src = offset;
  for (let y = 0; y < height; y++) {
    const filter = raw[src++]!;
    const rowStart = y * rowBytes;
    const prevStart = (y - 1) * rowBytes;
    for (let x = 0; x < rowBytes; x++) {
      const f = raw[src++]!;
      const a = x >= bpp ? out[rowStart + x - bpp]! : 0;
      const b = y > 0 ? out[prevStart + x]! : 0;
      const c = x >= bpp && y > 0 ? out[prevStart + x - bpp]! : 0;
      let v: number;
      switch (filter) {
        case 0: v = f; break;
        case 1: v = (f + a) & 0xff; break;
        case 2: v = (f + b) & 0xff; break;
        case 3: v = (f + ((a + b) >>> 1)) & 0xff; break;
        case 4: v = (f + paeth(a, b, c)) & 0xff; break;
        default: throw new Error(`Invalid PNG filter byte ${filter} at row ${y}`);
      }
      out[rowStart + x] = v;
    }
  }
  return { pixels: out, nextOffset: src, rowBytes };
}

function readSample(row: Uint8Array, rowStart: number, sampleIdx: number, bitDepth: number): number {
  if (bitDepth === 8) return row[rowStart + sampleIdx]!;
  if (bitDepth === 16) return readU16BE(row, rowStart + sampleIdx * 2);
  const bitPos = sampleIdx * bitDepth;
  const byteVal = row[rowStart + (bitPos >>> 3)]!;
  const shift = 8 - bitDepth - (bitPos & 7);
  const mask = (1 << bitDepth) - 1;
  return (byteVal >>> shift) & mask;
}

function decodePassToRgba(
  unfiltered: Uint8Array,
  rowBytes: number,
  passW: number,
  passH: number,
  bitDepth: number,
  colorType: number,
  palette: Uint8Array | null,
  trns: Uint8Array | null,
  dst: Uint8Array,
  fullW: number,
  x0: number,
  y0: number,
  dx: number,
  dy: number
): void {
  const trnsGray = colorType === 0 && trns && trns.length >= 2 ? readU16BE(trns, 0) : -1;
  const trnsR = colorType === 2 && trns && trns.length >= 6 ? readU16BE(trns, 0) : -1;
  const trnsG = colorType === 2 && trns && trns.length >= 6 ? readU16BE(trns, 2) : -1;
  const trnsB = colorType === 2 && trns && trns.length >= 6 ? readU16BE(trns, 4) : -1;

  for (let py = 0; py < passH; py++) {
    const rowStart = py * rowBytes;
    const fy = y0 + py * dy;
    for (let px = 0; px < passW; px++) {
      const fx = x0 + px * dx;
      const di = (fy * fullW + fx) * 4;
      if (colorType === 0) {
        const gRaw = readSample(unfiltered, rowStart, px, bitDepth);
        const g = scaleSampleTo8(gRaw, bitDepth);
        dst[di] = g;
        dst[di + 1] = g;
        dst[di + 2] = g;
        dst[di + 3] = gRaw === trnsGray ? 0 : 255;
      } else if (colorType === 2) {
        const rRaw = readSample(unfiltered, rowStart, px * 3, bitDepth);
        const gRaw = readSample(unfiltered, rowStart, px * 3 + 1, bitDepth);
        const bRaw = readSample(unfiltered, rowStart, px * 3 + 2, bitDepth);
        dst[di] = scaleSampleTo8(rRaw, bitDepth);
        dst[di + 1] = scaleSampleTo8(gRaw, bitDepth);
        dst[di + 2] = scaleSampleTo8(bRaw, bitDepth);
        dst[di + 3] = rRaw === trnsR && gRaw === trnsG && bRaw === trnsB ? 0 : 255;
      } else if (colorType === 3) {
        if (!palette) throw new Error("Indexed PNG missing PLTE chunk");
        const idx = readSample(unfiltered, rowStart, px, bitDepth);
        const pi = idx * 3;
        if (pi + 2 >= palette.length) {
          throw new Error(`PNG palette index ${idx} out of range`);
        }
        dst[di] = palette[pi]!;
        dst[di + 1] = palette[pi + 1]!;
        dst[di + 2] = palette[pi + 2]!;
        dst[di + 3] = trns && idx < trns.length ? trns[idx]! : 255;
      } else if (colorType === 4) {
        const gRaw = readSample(unfiltered, rowStart, px * 2, bitDepth);
        const aRaw = readSample(unfiltered, rowStart, px * 2 + 1, bitDepth);
        const g = scaleSampleTo8(gRaw, bitDepth);
        dst[di] = g;
        dst[di + 1] = g;
        dst[di + 2] = g;
        dst[di + 3] = scaleSampleTo8(aRaw, bitDepth);
      } else {
        dst[di] = scaleSampleTo8(readSample(unfiltered, rowStart, px * 4, bitDepth), bitDepth);
        dst[di + 1] = scaleSampleTo8(readSample(unfiltered, rowStart, px * 4 + 1, bitDepth), bitDepth);
        dst[di + 2] = scaleSampleTo8(readSample(unfiltered, rowStart, px * 4 + 2, bitDepth), bitDepth);
        dst[di + 3] = scaleSampleTo8(readSample(unfiltered, rowStart, px * 4 + 3, bitDepth), bitDepth);
      }
    }
  }
}

function validateSignature(buf: Uint8Array): void {
  if (buf.length < 33) throw new Error(`PNG too small (${buf.length} bytes)`);
  for (let i = 0; i < 8; i++) {
    if (buf[i] !== PNG_SIG[i]) throw new Error("Invalid PNG signature");
  }
}

export function inspectPng(buf: Uint8Array): PngInfo {
  validateSignature(buf);
  const len = readU32BE(buf, 8);
  const tag = String.fromCharCode(buf[12]!, buf[13]!, buf[14]!, buf[15]!);
  if (tag !== "IHDR" || len !== 13) throw new Error(`Expected 13-byte IHDR, got ${tag} (${len})`);
  return {
    width: readU32BE(buf, 16),
    height: readU32BE(buf, 20),
    bitDepth: buf[24]!,
    colorType: buf[25]!,
    interlace: buf[28]!,
  };
}

export function decodePng(buf: Uint8Array, opts?: { verifyCrc?: boolean }): RgbaImage {
  validateSignature(buf);
  const verifyCrc = opts?.verifyCrc ?? true;
  let pos = 8;
  let width = 0;
  let height = 0;
  let bitDepth = 0;
  let colorType = 0;
  let interlace = 0;
  let sawIhdr = false;
  let sawIend = false;
  let palette: Uint8Array | null = null;
  let trns: Uint8Array | null = null;
  const idats: Uint8Array[] = [];
  let idatTotal = 0;

  while (pos + 12 <= buf.length) {
    const len = readU32BE(buf, pos);
    const typeStart = pos + 4;
    const dataStart = pos + 8;
    const crcStart = dataStart + len;
    if (crcStart + 4 > buf.length) {
      throw new Error(`Truncated PNG chunk at offset ${pos}`);
    }
    const tag = String.fromCharCode(
      buf[typeStart]!,
      buf[typeStart + 1]!,
      buf[typeStart + 2]!,
      buf[typeStart + 3]!
    );
    if (verifyCrc) {
      const expectedCrc = readU32BE(buf, crcStart);
      const actualCrc = crc32Update(0, buf, typeStart, 4 + len);
      if (actualCrc !== expectedCrc) {
        throw new Error(`PNG CRC mismatch in ${tag} chunk at offset ${pos}`);
      }
    }
    const chunk = buf.subarray(dataStart, crcStart);
    if (tag === "IHDR") {
      if (sawIhdr || len !== 13) throw new Error("Invalid IHDR chunk");
      width = readU32BE(chunk, 0);
      height = readU32BE(chunk, 4);
      bitDepth = chunk[8]!;
      colorType = chunk[9]!;
      const comp = chunk[10]!;
      const filt = chunk[11]!;
      interlace = chunk[12]!;
      if (
        width === 0 ||
        height === 0 ||
        width > MAX_PNG_DIM ||
        height > MAX_PNG_DIM ||
        width * height > MAX_PNG_PIXELS
      ) {
        throw new Error(`Invalid PNG dimensions: ${width}x${height}`);
      }
      if (comp !== 0 || filt !== 0) {
        throw new Error(`Unsupported PNG compression=${comp} filterMethod=${filt}`);
      }
      if (interlace !== 0 && interlace !== 1) {
        throw new Error(`Unsupported PNG interlace method: ${interlace}`);
      }
      const validDepths: Record<number, number[]> = {
        0: [1, 2, 4, 8, 16],
        2: [8, 16],
        3: [1, 2, 4, 8],
        4: [8, 16],
        6: [8, 16],
      };
      if (!validDepths[colorType]?.includes(bitDepth)) {
        throw new Error(`Invalid PNG colorType=${colorType} bitDepth=${bitDepth}`);
      }
      sawIhdr = true;
    } else if (tag === "PLTE") {
      if (!sawIhdr) throw new Error("PNG PLTE chunk before IHDR");
      if (len % 3 !== 0 || len === 0 || len > 768) {
        throw new Error(`Invalid PLTE length: ${len}`);
      }
      palette = chunk;
    } else if (tag === "tRNS") {
      if (!sawIhdr) throw new Error("PNG tRNS chunk before IHDR");
      trns = chunk;
    } else if (tag === "IDAT") {
      if (!sawIhdr) throw new Error("PNG IDAT chunk before IHDR");
      if (idatTotal + len > MAX_IDAT_BYTES) {
        throw new Error(`PNG IDAT payload exceeds limit (${MAX_IDAT_BYTES} bytes)`);
      }
      idats.push(chunk);
      idatTotal += len;
    } else if (tag === "IEND") {
      if (len !== 0) throw new Error(`Invalid IEND length: ${len}`);
      sawIend = true;
      break;
    }
    pos = crcStart + 4;
  }

  if (!sawIhdr) throw new Error("PNG missing IHDR");
  if (!sawIend) throw new Error("PNG missing IEND");
  if (idats.length === 0) throw new Error("PNG missing IDAT");

  let compressed: Uint8Array;
  if (idats.length === 1) {
    compressed = idats[0]!;
  } else {
    compressed = new Uint8Array(idatTotal);
    let off = 0;
    for (const part of idats) {
      compressed.set(part, off);
      off += part.length;
    }
  }

  const channels = channelsForColorType(colorType);
  const maxInflated = expectedInflatedLength(width, height, bitDepth, channels, interlace);
  let inflated: Uint8Array;
  try {
    inflated = new Uint8Array(inflateSync(compressed, { maxOutputLength: maxInflated }));
  } catch (err) {
    const e = err as NodeJS.ErrnoException;
    throw new Error(`Failed to inflate PNG IDAT: ${e.code ?? e.message}`);
  }
  const rgba = new Uint8Array(width * height * 4);

  if (interlace === 0) {
    const pass = unfilterPass(inflated, 0, width, height, bitDepth, channels);
    decodePassToRgba(
      pass.pixels,
      pass.rowBytes,
      width,
      height,
      bitDepth,
      colorType,
      palette,
      trns,
      rgba,
      width,
      0,
      0,
      1,
      1
    );
  } else {
    let off = 0;
    for (let p = 0; p < 7; p++) {
      const pw = Math.floor((width - ADAM7_X0[p]! + ADAM7_DX[p]! - 1) / ADAM7_DX[p]!);
      const ph = Math.floor((height - ADAM7_Y0[p]! + ADAM7_DY[p]! - 1) / ADAM7_DY[p]!);
      if (pw <= 0 || ph <= 0) continue;
      const pass = unfilterPass(inflated, off, pw, ph, bitDepth, channels);
      off = pass.nextOffset;
      decodePassToRgba(
        pass.pixels,
        pass.rowBytes,
        pw,
        ph,
        bitDepth,
        colorType,
        palette,
        trns,
        rgba,
        width,
        ADAM7_X0[p]!,
        ADAM7_Y0[p]!,
        ADAM7_DX[p]!,
        ADAM7_DY[p]!
      );
    }
  }

  return { width, height, data: rgba };
}

function makeChunk(tag: string, data: Uint8Array): Uint8Array {
  const out = new Uint8Array(12 + data.length);
  writeU32BE(out, 0, data.length);
  out[4] = tag.charCodeAt(0);
  out[5] = tag.charCodeAt(1);
  out[6] = tag.charCodeAt(2);
  out[7] = tag.charCodeAt(3);
  out.set(data, 8);
  const crc = crc32Update(0, out, 4, 4 + data.length);
  writeU32BE(out, 8 + data.length, crc);
  return out;
}

function concatBytes(parts: Uint8Array[]): Uint8Array {
  let total = 0;
  for (const p of parts) total += p.length;
  const out = new Uint8Array(total);
  let off = 0;
  for (const p of parts) {
    out.set(p, off);
    off += p.length;
  }
  return out;
}

export function encodePng(
  img: RgbaImage,
  opts?: {
    filter?: 0 | 1 | 2 | 3 | 4;
    colorType?: 0 | 2 | 4 | 6;
    bitDepth?: 8 | 16;
    level?: number;
    chunkSize?: number;
  }
): Uint8Array {
  validateRgbaImage(img, "image");
  const { width, height, data } = img;
  if (width === 0 || height === 0) {
    throw new Error(`Cannot encode empty PNG: ${width}x${height}`);
  }
  const colorType = opts?.colorType ?? 6;
  const bitDepth = opts?.bitDepth ?? 8;
  const filter = opts?.filter ?? 0;
  const channels = channelsForColorType(colorType);
  const bytesPerSample = bitDepth === 16 ? 2 : 1;
  const bpp = channels * bytesPerSample;
  const rowBytes = width * bpp;

  const rawRows = new Uint8Array(height * rowBytes);
  for (let i = 0; i < width * height; i++) {
    const si = i * 4;
    const di = i * bpp;
    const r = data[si]!;
    const g = data[si + 1]!;
    const b = data[si + 2]!;
    const a = data[si + 3]!;
    const write = (slot: number, v8: number) => {
      if (bitDepth === 8) {
        rawRows[di + slot] = v8;
      } else {
        rawRows[di + slot * 2] = v8;
        rawRows[di + slot * 2 + 1] = v8;
      }
    };
    if (colorType === 0) {
      write(0, r);
    } else if (colorType === 2) {
      write(0, r);
      write(1, g);
      write(2, b);
    } else if (colorType === 4) {
      write(0, r);
      write(1, a);
    } else {
      write(0, r);
      write(1, g);
      write(2, b);
      write(3, a);
    }
  }

  const filtered = new Uint8Array(height * (1 + rowBytes));
  for (let y = 0; y < height; y++) {
    const srcStart = y * rowBytes;
    const prevStart = (y - 1) * rowBytes;
    const dstStart = y * (1 + rowBytes);
    filtered[dstStart] = filter;
    for (let x = 0; x < rowBytes; x++) {
      const cur = rawRows[srcStart + x]!;
      const a = x >= bpp ? rawRows[srcStart + x - bpp]! : 0;
      const b = y > 0 ? rawRows[prevStart + x]! : 0;
      const c = x >= bpp && y > 0 ? rawRows[prevStart + x - bpp]! : 0;
      let enc: number;
      switch (filter) {
        case 0: enc = cur; break;
        case 1: enc = (cur - a) & 0xff; break;
        case 2: enc = (cur - b) & 0xff; break;
        case 3: enc = (cur - ((a + b) >>> 1)) & 0xff; break;
        case 4: enc = (cur - paeth(a, b, c)) & 0xff; break;
      }
      filtered[dstStart + 1 + x] = enc;
    }
  }

  const ihdr = new Uint8Array(13);
  writeU32BE(ihdr, 0, width);
  writeU32BE(ihdr, 4, height);
  ihdr[8] = bitDepth;
  ihdr[9] = colorType;
  ihdr[10] = 0;
  ihdr[11] = 0;
  ihdr[12] = 0;

  const compressed = new Uint8Array(deflateSync(filtered, { level: opts?.level ?? 6 }));
  const parts: Uint8Array[] = [PNG_SIG, makeChunk("IHDR", ihdr)];
  const chunkSize = opts?.chunkSize && opts.chunkSize > 0 ? opts.chunkSize : compressed.length;
  for (let off = 0; off < compressed.length; off += chunkSize) {
    parts.push(makeChunk("IDAT", compressed.subarray(off, Math.min(compressed.length, off + chunkSize))));
  }
  parts.push(makeChunk("IEND", new Uint8Array(0)));
  return concatBytes(parts);
}

export function compareRgba(
  actual: RgbaImage,
  expected: RgbaImage,
  opts?: { threshold?: number; amplify?: number }
): { diff: Omit<SnapshotDiff, "diffPath">; diffImage: RgbaImage } {
  validateRgbaImage(actual, "actual image");
  validateRgbaImage(expected, "expected image");
  const threshold = opts?.threshold ?? DEFAULT_THRESHOLD;
  const amplify = opts?.amplify ?? DEFAULT_AMPLIFY;
  if (!Number.isFinite(threshold) || threshold < 0 || threshold > 1) {
    throw new Error(`Invalid threshold: expected finite normalized MAE in [0, 1], got ${threshold}`);
  }
  if (!Number.isFinite(amplify) || amplify <= 0 || amplify > 255) {
    throw new Error(`Invalid amplify factor: expected finite value in (0, 255], got ${amplify}`);
  }
  const dimensionMismatch = actual.width !== expected.width || actual.height !== expected.height;

  if (dimensionMismatch) {
    const dw = Math.max(actual.width, expected.width);
    const dh = Math.max(actual.height, expected.height);
    if (dw * dh > MAX_PNG_PIXELS) {
      throw new Error(
        `Dimension mismatch ${actual.width}x${actual.height} vs ${expected.width}x${expected.height} exceeds diff pixel limit (${MAX_PNG_PIXELS})`
      );
    }
    const diffData = new Uint8Array(dw * dh * 4);
    let changedPixels = 0;
    let maxChannelDelta = 255;
    for (let y = 0; y < dh; y++) {
      for (let x = 0; x < dw; x++) {
        const di = (y * dw + x) * 4;
        const inA = x < actual.width && y < actual.height;
        const inE = x < expected.width && y < expected.height;
        if (inA && inE) {
          const ai = (y * actual.width + x) * 4;
          const ei = (y * expected.width + x) * 4;
          const dr = Math.abs(actual.data[ai]! - expected.data[ei]!);
          const dg = Math.abs(actual.data[ai + 1]! - expected.data[ei + 1]!);
          const db = Math.abs(actual.data[ai + 2]! - expected.data[ei + 2]!);
          const da = Math.abs(actual.data[ai + 3]! - expected.data[ei + 3]!);
          if ((dr | dg | db | da) !== 0) changedPixels++;
          diffData[di] = Math.min(255, Math.round((dr + da) * amplify));
          diffData[di + 1] = Math.min(255, Math.round(dg * amplify));
          diffData[di + 2] = Math.min(255, Math.round((db + da) * amplify));
          diffData[di + 3] = 255;
        } else {
          changedPixels++;
          diffData[di] = 255;
          diffData[di + 1] = 0;
          diffData[di + 2] = 255;
          diffData[di + 3] = 255;
        }
      }
    }
    const totalPixels = dw * dh;
    return {
      diff: {
        width: actual.width,
        height: actual.height,
        expectedWidth: expected.width,
        expectedHeight: expected.height,
        dimensionMismatch: true,
        mae: 1,
        maePct: 100,
        maeRgb: 1,
        maeRgbPct: 100,
        rmse: 1,
        rmsePct: 100,
        rmse255: 255,
        maxChannelDelta,
        changedPixels,
        totalPixels,
        changedPixelPct: totalPixels > 0 ? (changedPixels / totalPixels) * 100 : 100,
        threshold,
        passed: false,
      },
      diffImage: { width: dw, height: dh, data: diffData },
    };
  }

  const w = actual.width;
  const h = actual.height;
  const totalPixels = w * h;
  const diffData = new Uint8Array(totalPixels * 4);
  let sumAbs = 0;
  let sumAbsRgb = 0;
  let sumSq = 0;
  let maxChannelDelta = 0;
  let changedPixels = 0;

  for (let i = 0; i < totalPixels; i++) {
    const o = i * 4;
    const dr = Math.abs(actual.data[o]! - expected.data[o]!);
    const dg = Math.abs(actual.data[o + 1]! - expected.data[o + 1]!);
    const db = Math.abs(actual.data[o + 2]! - expected.data[o + 2]!);
    const da = Math.abs(actual.data[o + 3]! - expected.data[o + 3]!);

    if ((dr | dg | db | da) !== 0) {
      changedPixels++;
      sumAbsRgb += dr + dg + db;
      sumAbs += dr + dg + db + da;
      sumSq += dr * dr + dg * dg + db * db + da * da;
      if (dr > maxChannelDelta) maxChannelDelta = dr;
      if (dg > maxChannelDelta) maxChannelDelta = dg;
      if (db > maxChannelDelta) maxChannelDelta = db;
      if (da > maxChannelDelta) maxChannelDelta = da;
    }

    diffData[o] = Math.min(255, Math.round((dr + da) * amplify));
    diffData[o + 1] = Math.min(255, Math.round(dg * amplify));
    diffData[o + 2] = Math.min(255, Math.round((db + da) * amplify));
    diffData[o + 3] = 255;
  }

  const totalChannels = totalPixels * 4;
  const totalRgbChannels = totalPixels * 3;
  const mae = totalChannels > 0 ? sumAbs / (totalChannels * 255) : 0;
  const maeRgb = totalRgbChannels > 0 ? sumAbsRgb / (totalRgbChannels * 255) : 0;
  const rmse255 = totalChannels > 0 ? Math.sqrt(sumSq / totalChannels) : 0;
  const rmse = rmse255 / 255;

  return {
    diff: {
      width: w,
      height: h,
      expectedWidth: w,
      expectedHeight: h,
      dimensionMismatch: false,
      mae,
      maePct: mae * 100,
      maeRgb,
      maeRgbPct: maeRgb * 100,
      rmse,
      rmsePct: rmse * 100,
      rmse255,
      maxChannelDelta,
      changedPixels,
      totalPixels,
      changedPixelPct: totalPixels > 0 ? (changedPixels / totalPixels) * 100 : 0,
      threshold,
      passed: mae <= threshold,
    },
    diffImage: { width: w, height: h, data: diffData },
  };
}

export function comparePngBuffers(
  actualBuf: Uint8Array,
  expectedBuf: Uint8Array,
  opts?: {
    threshold?: number;
    amplify?: number;
    diffOutPath?: string | null;
    alwaysWriteDiff?: boolean;
    allowedRoot?: string;
    actualLabel?: string;
    expectedLabel?: string;
  }
): SnapshotDiff {
  const amplify = opts?.amplify ?? DEFAULT_AMPLIFY;
  const safeDiffPath =
    opts?.diffOutPath !== undefined && opts.diffOutPath !== null
      ? resolveSafeWritePath(opts.diffOutPath, "diff output path", opts.allowedRoot)
      : null;

  let actual: RgbaImage;
  try {
    actual = decodePng(actualBuf);
  } catch (err) {
    const label = opts?.actualLabel ? `actual PNG '${opts.actualLabel}'` : "actual PNG";
    throw new Error(`Invalid ${label}: ${err instanceof Error ? err.message : String(err)}`);
  }

  let expected: RgbaImage;
  try {
    expected = decodePng(expectedBuf);
  } catch (err) {
    const label = opts?.expectedLabel ? `expected PNG '${opts.expectedLabel}'` : "expected PNG";
    throw new Error(`Invalid ${label}: ${err instanceof Error ? err.message : String(err)}`);
  }

  const { diff, diffImage } = compareRgba(actual, expected, {
    threshold: opts?.threshold,
    amplify,
  });
  let writtenPath: string | null = null;
  if ((!diff.passed || opts?.alwaysWriteDiff) && safeDiffPath !== null) {
    const encoded = encodePng(diffImage, { filter: 0, colorType: 6, bitDepth: 8, level: 6 });
    try {
      mkdirSync(dirname(safeDiffPath), { recursive: true });
      writeFileSync(safeDiffPath, encoded);
    } catch (err) {
      const e = err as NodeJS.ErrnoException;
      throw new Error(
        `Failed to write ${amplify}x diff PNG to '${safeDiffPath}': ${e.code ?? e.message}`
      );
    }
    writtenPath = safeDiffPath;
  }
  return { ...diff, diffPath: writtenPath };
}

export function comparePngFiles(
  actualPath: string,
  expectedPath: string,
  opts?: {
    threshold?: number;
    amplify?: number;
    diffOutPath?: string | null;
    alwaysWriteDiff?: boolean;
    allowedRoot?: string;
  }
): SnapshotDiff {
  const actual = readPngFileSafe(actualPath, "actual PNG path", opts?.allowedRoot);
  const expected = readPngFileSafe(expectedPath, "expected PNG path", opts?.allowedRoot);
  const usingDefaultDiff = opts?.diffOutPath === undefined;
  const diffOutPath = usingDefaultDiff
    ? join(DEFAULT_DIFF_DIR, safeDiffFileName(expected.path))
    : opts.diffOutPath;
  return comparePngBuffers(actual.bytes, expected.bytes, {
    threshold: opts?.threshold,
    amplify: opts?.amplify,
    diffOutPath,
    alwaysWriteDiff: opts?.alwaysWriteDiff,
    allowedRoot: usingDefaultDiff ? DEFAULT_DIFF_DIR : opts?.allowedRoot,
    actualLabel: actual.path,
    expectedLabel: expected.path,
  });
}

function assert(cond: boolean, msg: string): void {
  if (!cond) throw new Error(`Self-test assertion failed: ${msg}`);
}

function buildIndexedPngWithTrns(): Uint8Array {
  const ihdr = new Uint8Array(13);
  writeU32BE(ihdr, 0, 2);
  writeU32BE(ihdr, 4, 1);
  ihdr[8] = 8;
  ihdr[9] = 3;
  const plte = new Uint8Array([10, 20, 30, 200, 150, 100]);
  const trns = new Uint8Array([128]);
  const scan = new Uint8Array([0, 0, 1]);
  const idat = new Uint8Array(deflateSync(scan));
  return concatBytes([
    PNG_SIG,
    makeChunk("IHDR", ihdr),
    makeChunk("PLTE", plte),
    makeChunk("tRNS", trns),
    makeChunk("IDAT", idat),
    makeChunk("IEND", new Uint8Array(0)),
  ]);
}

function buildAdam7Png(img: RgbaImage): Uint8Array {
  const { width, height, data } = img;
  const parts: number[] = [];
  for (let p = 0; p < 7; p++) {
    const pw = Math.floor((width - ADAM7_X0[p]! + ADAM7_DX[p]! - 1) / ADAM7_DX[p]!);
    const ph = Math.floor((height - ADAM7_Y0[p]! + ADAM7_DY[p]! - 1) / ADAM7_DY[p]!);
    if (pw <= 0 || ph <= 0) continue;
    for (let py = 0; py < ph; py++) {
      parts.push(0);
      const fy = ADAM7_Y0[p]! + py * ADAM7_DY[p]!;
      for (let px = 0; px < pw; px++) {
        const fx = ADAM7_X0[p]! + px * ADAM7_DX[p]!;
        const o = (fy * width + fx) * 4;
        parts.push(data[o]!, data[o + 1]!, data[o + 2]!, data[o + 3]!);
      }
    }
  }
  const ihdr = new Uint8Array(13);
  writeU32BE(ihdr, 0, width);
  writeU32BE(ihdr, 4, height);
  ihdr[8] = 8;
  ihdr[9] = 6;
  ihdr[12] = 1;
  return concatBytes([
    PNG_SIG,
    makeChunk("IHDR", ihdr),
    makeChunk("IDAT", new Uint8Array(deflateSync(new Uint8Array(parts)))),
    makeChunk("IEND", new Uint8Array(0)),
  ]);
}

function buildLowBitGrayPng(): Uint8Array {
  // 4x1 2-bit grayscale: samples [0, 1, 2, 3] -> [0, 85, 170, 255]
  const ihdr = new Uint8Array(13);
  writeU32BE(ihdr, 0, 4);
  writeU32BE(ihdr, 4, 1);
  ihdr[8] = 2;
  ihdr[9] = 0;
  const packed = (0 << 6) | (1 << 4) | (2 << 2) | 3;
  const scan = new Uint8Array([0, packed]);
  return concatBytes([
    PNG_SIG,
    makeChunk("IHDR", ihdr),
    makeChunk("IDAT", new Uint8Array(deflateSync(scan))),
    makeChunk("IEND", new Uint8Array(0)),
  ]);
}

export function runSelfTest(): {
  ok: boolean;
  checks: number;
  diffPath: string;
  identicalMaePct: number;
  singlePixelMaePct: number;
  singlePixelRmse255: number;
  singlePixelMaxDelta: number;
} {
  let checks = 0;
  const w = 16;
  const h = 16;
  const baseData = new Uint8Array(w * h * 4);
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      const o = (y * w + x) * 4;
      baseData[o] = (x * 13 + y * 7) & 0xff;
      baseData[o + 1] = (x * 5 + y * 19 + 40) & 0xff;
      baseData[o + 2] = (x * 11 + y * 3 + 90) & 0xff;
      baseData[o + 3] = 255;
    }
  }
  const baseImg: RgbaImage = { width: w, height: h, data: baseData };
  const basePng = encodePng(baseImg);

  // 1. Identical PNGs -> exact 0.00% MAE
  const eq = comparePngBuffers(basePng, basePng, { threshold: 0 });
  assert(eq.passed, "identical PNGs must pass");
  assert(eq.mae === 0 && eq.maePct === 0, `expected 0 MAE, got ${eq.mae}`);
  assert(eq.rmse === 0 && eq.rmse255 === 0, `expected 0 RMSE, got ${eq.rmse}`);
  assert(eq.maxChannelDelta === 0, `expected 0 maxChannelDelta, got ${eq.maxChannelDelta}`);
  assert(eq.changedPixels === 0, `expected 0 changedPixels, got ${eq.changedPixels}`);
  assert(eq.diffPath === null, "identical PNG should not emit diff");
  checks += 5;

  // 2. Single modified pixel (+20 in R at (3, 5)) -> exact metrics + 5x diff PNG
  const modData = new Uint8Array(baseData);
  const pxIdx = (5 * w + 3) * 4;
  modData[pxIdx] = Math.min(255, baseData[pxIdx]! + 20);
  const delta = Math.abs(modData[pxIdx]! - baseData[pxIdx]!);
  assert(delta === 20, `expected delta 20, got ${delta}`);
  const modPng = encodePng({ width: w, height: h, data: modData });
  const diffPath = join(DEFAULT_DIFF_DIR, "self-test-diff.png");
  const sp = comparePngBuffers(modPng, basePng, {
    threshold: 0,
    diffOutPath: diffPath,
  });
  const expectedMae = 20 / (w * h * 4 * 255);
  const expectedRmse255 = Math.sqrt(400 / (w * h * 4));
  assert(!sp.passed, "modified pixel must fail threshold=0");
  assert(Math.abs(sp.mae - expectedMae) < 1e-12, `mae mismatch: ${sp.mae} vs ${expectedMae}`);
  assert(Math.abs(sp.rmse255 - expectedRmse255) < 1e-12, `rmse255 mismatch: ${sp.rmse255}`);
  assert(sp.maxChannelDelta === 20, `maxChannelDelta mismatch: ${sp.maxChannelDelta}`);
  assert(sp.changedPixels === 1, `changedPixels mismatch: ${sp.changedPixels}`);
  assert(sp.diffPath === diffPath, "diff PNG path must be returned");

  const diffDecoded = decodePng(new Uint8Array(readFileSync(diffPath)));
  assert(diffDecoded.width === w && diffDecoded.height === h, "diff dimensions match");
  assert(
    diffDecoded.data[pxIdx] === 100 &&
      diffDecoded.data[pxIdx + 1] === 0 &&
      diffDecoded.data[pxIdx + 2] === 0 &&
      diffDecoded.data[pxIdx + 3] === 255,
    `expected 5x amplified (100,0,0,255), got (${diffDecoded.data[pxIdx]},${diffDecoded.data[pxIdx + 1]},${diffDecoded.data[pxIdx + 2]},${diffDecoded.data[pxIdx + 3]})`
  );
  assert(
    diffDecoded.data[0] === 0 && diffDecoded.data[1] === 0 && diffDecoded.data[2] === 0 && diffDecoded.data[3] === 255,
    "unchanged pixel in diff must be opaque black"
  );
  checks += 9;

  // 3. Saturation clamp at 255 (+100 * 5 -> 255) and alpha delta (+10 -> magenta 50,0,50,255)
  const clampA = new Uint8Array([0, 0, 0, 255, 10, 20, 30, 200]);
  const clampB = new Uint8Array([100, 0, 0, 255, 10, 20, 30, 210]);
  const cr = compareRgba({ width: 2, height: 1, data: clampA }, { width: 2, height: 1, data: clampB });
  assert(cr.diffImage.data[0] === 255, "5x diff must clamp at 255");
  assert(
    cr.diffImage.data[4] === 50 && cr.diffImage.data[5] === 0 && cr.diffImage.data[6] === 50,
    "alpha delta must tint magenta in diff"
  );
  checks += 2;

  // 4. All 5 PNG scanline filters round-trip + multi-IDAT
  for (const filter of [0, 1, 2, 3, 4] as const) {
    const encoded = encodePng(baseImg, { filter, chunkSize: 37 });
    const decoded = decodePng(encoded);
    const cmp = compareRgba(decoded, baseImg);
    assert(cmp.diff.mae === 0, `filter ${filter} round-trip failed`);
    checks++;
  }

  // 5. Color types 0, 2, 4, 6 and 16-bit depth
  for (const colorType of [0, 2, 4, 6] as const) {
    const src = new Uint8Array(w * h * 4);
    for (let i = 0; i < w * h; i++) {
      const o = i * 4;
      const g = (i * 17) & 0xff;
      src[o] = g;
      src[o + 1] = colorType === 0 || colorType === 4 ? g : (g + 40) & 0xff;
      src[o + 2] = colorType === 0 || colorType === 4 ? g : (g + 80) & 0xff;
      src[o + 3] = colorType === 0 || colorType === 2 ? 255 : (g + 120) & 0xff;
    }
    const img: RgbaImage = { width: w, height: h, data: src };
    for (const bitDepth of [8, 16] as const) {
      const dec = decodePng(encodePng(img, { colorType, bitDepth, filter: 4 }));
      assert(compareRgba(dec, img).diff.mae === 0, `ct=${colorType} bd=${bitDepth} failed`);
      checks++;
    }
  }

  // 6. Indexed PLTE + tRNS
  const idxDec = decodePng(buildIndexedPngWithTrns());
  assert(
    idxDec.data[0] === 10 &&
      idxDec.data[1] === 20 &&
      idxDec.data[2] === 30 &&
      idxDec.data[3] === 128 &&
      idxDec.data[4] === 200 &&
      idxDec.data[7] === 255,
    "indexed PLTE+tRNS decode mismatch"
  );
  checks++;

  // 7. Sub-byte 2-bit grayscale
  const g2 = decodePng(buildLowBitGrayPng());
  assert(
    g2.data[0] === 0 && g2.data[4] === 85 && g2.data[8] === 170 && g2.data[12] === 255,
    "2-bit grayscale decode mismatch"
  );
  checks++;

  // 8. Adam7 interlacing (non-multiple-of-8 dimensions)
  const a7W = 13;
  const a7H = 11;
  const a7Data = new Uint8Array(a7W * a7H * 4);
  for (let i = 0; i < a7Data.length; i++) a7Data[i] = (i * 31 + 7) & 0xff;
  const a7Img: RgbaImage = { width: a7W, height: a7H, data: a7Data };
  const a7Dec = decodePng(buildAdam7Png(a7Img));
  assert(compareRgba(a7Dec, a7Img).diff.mae === 0, "Adam7 round-trip failed");
  checks++;

  // 9. Dimension mismatch reports failed + 100% MAE + diff image
  const smallPng = encodePng({ width: 4, height: 4, data: new Uint8Array(64) });
  const dmDiffPath = join(DEFAULT_DIFF_DIR, "self-test-dim-mismatch.png");
  const dm = comparePngBuffers(smallPng, basePng, { diffOutPath: dmDiffPath });
  assert(!dm.passed && dm.dimensionMismatch && dm.maePct === 100 && dm.diffPath === dmDiffPath, "dimension mismatch failed");
  checks++;

  // 10. Corrupted CRC throws
  const corrupt = new Uint8Array(basePng);
  corrupt[20] ^= 0x01;
  let threw = false;
  try {
    decodePng(corrupt);
  } catch {
    threw = true;
  }
  assert(threw, "corrupted PNG byte must trigger CRC failure");
  checks++;

  // 11. 5x diff PNG output is deterministic (byte-identical across runs)
  const detPath = join(DEFAULT_DIFF_DIR, "self-test-diff-det.png");
  try {
    const sp2 = comparePngBuffers(modPng, basePng, { threshold: 0, diffOutPath: detPath });
    assert(sp2.diffPath === detPath, "determinism diff PNG path mismatch");
    const bytes1 = new Uint8Array(readFileSync(diffPath));
    const bytes2 = new Uint8Array(readFileSync(detPath));
    assert(bytes1.length === bytes2.length, "5x diff PNG byte length drifted");
    let same = true;
    for (let i = 0; i < bytes1.length; i++) {
      if (bytes1[i] !== bytes2[i]) { same = false; break; }
    }
    assert(same, "5x diff PNG output must be byte-identical across runs");
    checks++;
  } finally {
    rmSync(detPath, { force: true });
  }

  // 12. Path traversal, control bytes, empty diffOutPath, and outside-root targets are rejected
  const expectThrows = (fn: () => void, needle: string, label: string): void => {
    let errMsg: string | null = null;
    try {
      fn();
    } catch (err) {
      errMsg = err instanceof Error ? err.message : String(err);
    }
    assert(errMsg !== null, `${label}: expected error`);
    assert(
      errMsg!.toLowerCase().includes(needle.toLowerCase()),
      `${label}: expected '${needle}' in '${errMsg}'`
    );
    checks++;
  };
  const outsideAbs = process.platform === "win32" ? "C:\\Windows\\System32\\marrow-nope.png" : "/etc/marrow-nope.png";
  expectThrows(
    () => comparePngBuffers(basePng, basePng, { diffOutPath: "../escape.png" }),
    "traversal",
    "relative .. diffOutPath"
  );
  expectThrows(
    () => comparePngBuffers(basePng, basePng, { diffOutPath: `${DEFAULT_DIFF_DIR}/../escape.png` }),
    "traversal",
    "embedded .. diffOutPath"
  );
  expectThrows(
    () => comparePngBuffers(basePng, basePng, { diffOutPath: "diff\0.png" }),
    "NUL",
    "NUL byte diffOutPath"
  );
  expectThrows(
    () => comparePngBuffers(basePng, basePng, { diffOutPath: "" }),
    "non-empty",
    "empty diffOutPath"
  );
  expectThrows(
    () => comparePngBuffers(basePng, basePng, { diffOutPath: outsideAbs }),
    "outside allowed roots",
    "outside-root diffOutPath"
  );
  expectThrows(
    () => resolveSafeWritePath(join(DEFAULT_DIFF_DIR, "ok.png"), "diff", join(DEFAULT_DIFF_DIR, "sub")),
    "escapes",
    "allowedRoot containment"
  );
  expectThrows(
    () => comparePngFiles("../missing.png", "../missing2.png"),
    "traversal",
    "relative .. actualPath"
  );
  if (process.platform === "win32") {
    expectThrows(
      () => resolveSafeWritePath(join(DEFAULT_DIFF_DIR, "diff.png:ads"), "diff"),
      "unexpected ':'",
      "Windows ADS colon"
    );
  }
  assert(safeDiffFileName("/tmp/.png") === "snapshot-diff.png", "empty stem fallback failed");
  checks++;

  // 13. Invalid threshold and missing file emit clean deterministic errors
  expectThrows(
    () => compareRgba(baseImg, baseImg, { threshold: Number.NaN }),
    "Invalid threshold",
    "NaN threshold"
  );
  expectThrows(
    () => compareRgba(baseImg, baseImg, { threshold: 1.5 }),
    "Invalid threshold",
    "out-of-range threshold"
  );
  expectThrows(
    () => comparePngBuffers(corrupt, basePng),
    "Invalid actual PNG",
    "corrupt actual PNG label"
  );
  expectThrows(
    () => comparePngFiles(join(DEFAULT_DIFF_DIR, "does-not-exist-a.png"), join(DEFAULT_DIFF_DIR, "does-not-exist-b.png")),
    "Cannot read actual PNG",
    "missing actual PNG error"
  );

  return {
    ok: true,
    checks,
    diffPath,
    identicalMaePct: eq.maePct,
    singlePixelMaePct: sp.maePct,
    singlePixelRmse255: sp.rmse255,
    singlePixelMaxDelta: sp.maxChannelDelta,
  };
}

const USAGE = [
  "usage:",
  "  bun tests/e2e/snapshot.ts --self-test [--json]",
  "  bun tests/e2e/snapshot.ts compare <actual.png> <expected.png> [--diff <out.png>] [--threshold 0.015] [--json]",
  "  bun tests/e2e/snapshot.ts info <file.png> [--json]",
].join("\n");

function cliFail(asJson: boolean, message: string, code = 2): never {
  if (asJson) {
    console.log(JSON.stringify({ ok: false, error: message }));
  } else {
    console.error(`[snapshot] ERROR: ${message}`);
  }
  process.exit(code);
}

if (import.meta.main) {
  const args = process.argv.slice(2);
  const asJson = args.includes("--json");

  if (args.length === 0) {
    console.error(USAGE);
    process.exit(2);
  }
  if (args.includes("-h") || args.includes("--help")) {
    console.log(USAGE);
    process.exit(0);
  }

  try {
    if (args.includes("--self-test")) {
      const res = runSelfTest();
      if (asJson) {
        console.log(JSON.stringify(res));
      } else {
        console.log(
          `[snapshot] self-test PASS (${res.checks} checks) | identical MAE=${res.identicalMaePct.toFixed(2)}% | 1px+20R MAE=${res.singlePixelMaePct.toFixed(6)}% RMSE=${res.singlePixelRmse255.toFixed(4)} max=${res.singlePixelMaxDelta} | diff=${res.diffPath}`
        );
      }
      process.exit(0);
    }

    const cmd = args[0];
    if (cmd === "info") {
      const fileArg = args[1];
      if (!fileArg || fileArg.startsWith("-")) {
        cliFail(asJson, "info requires <file.png>");
      }
      for (let i = 2; i < args.length; i++) {
        if (args[i] !== "--json") cliFail(asJson, `unknown argument: ${args[i]}`);
      }
      const file = readPngFileSafe(fileArg, "PNG file path");
      const info = inspectPng(file.bytes);
      console.log(JSON.stringify(asJson ? { ok: true, ...info } : info));
      process.exit(0);
    }

    if (cmd === "compare") {
      const actualArg = args[1];
      const expectedArg = args[2];
      if (!actualArg || !expectedArg || actualArg.startsWith("-") || expectedArg.startsWith("-")) {
        cliFail(asJson, "compare requires <actual.png> <expected.png>");
      }
      let diffOut: string | undefined;
      let threshold = DEFAULT_THRESHOLD;
      for (let i = 3; i < args.length; i++) {
        const a = args[i]!;
        if (a === "--diff") {
          const val = args[++i];
          if (val === undefined) cliFail(asJson, "missing value for --diff");
          diffOut = val;
        } else if (a === "--threshold") {
          const raw = args[++i];
          if (raw === undefined) cliFail(asJson, "missing value for --threshold");
          const parsed = Number(raw);
          if (!Number.isFinite(parsed) || parsed < 0 || parsed > 1) {
            cliFail(asJson, `invalid --threshold value (expected [0, 1]): ${raw}`);
          }
          threshold = parsed;
        } else if (a === "--json") {
          continue;
        } else {
          cliFail(asJson, `unknown argument: ${a}`);
        }
      }
      const res = comparePngFiles(actualArg, expectedArg, {
        diffOutPath: diffOut,
        threshold,
      });
      if (asJson) {
        console.log(JSON.stringify({ ok: res.passed, ...res }));
      } else {
        const dimNote = res.dimensionMismatch
          ? ` | dimension mismatch ${res.width}x${res.height} != ${res.expectedWidth}x${res.expectedHeight}`
          : "";
        const diffNote = res.diffPath ? ` | diff=${res.diffPath} (${DEFAULT_AMPLIFY}x)` : "";
        console.log(
          `[snapshot] ${res.passed ? "PASS" : "FAIL"}${dimNote} | MAE=${res.maePct.toFixed(4)}% (thr ${(res.threshold * 100).toFixed(3)}%) | RMSE=${res.rmse255.toFixed(3)} | max=${res.maxChannelDelta} | changed=${res.changedPixels}/${res.totalPixels}${diffNote}`
        );
      }
      process.exit(res.passed ? 0 : 1);
    }

    cliFail(asJson, `unknown command: ${cmd}`);
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    cliFail(asJson, message, args.includes("--self-test") ? 1 : 2);
  }
}