import {
  MARROW_SDK_SEED,
  type ApiItem,
  type ApiKind,
  type ApiSearchTuple,
} from "../generated/apiManifest";

export interface ApiSearchEntry {
  id: string;
  pkg: string;
  kind: ApiKind;
  name: string;
  sigShort: string;
  pkgLow: string;
  nameLow: string;
  labelLow: string;
  sigLow: string;
}

interface PkgChunkPayload {
  pkg?: string;
  items?: ApiItem[];
}

const VALID_KINDS = new Set<ApiKind>(["service", "fn", "struct", "enum", "const"]);

const pkgDataCache = new Map<string, ApiItem[]>([["marrow", MARROW_SDK_SEED]]);
const pkgPromiseCache = new Map<string, Promise<ApiItem[]>>();

let searchIndexData: ApiSearchEntry[] | null = null;
let searchIndexPromise: Promise<ApiSearchEntry[]> | null = null;

function isBrowser(): boolean {
  return typeof window !== "undefined" && typeof fetch === "function";
}

/**
 * Returns synchronously cached API items for a package when available.
 * `"marrow"` is always pre-seeded for zero-waterfall SSR and initial `/api` hydration.
 */
export function getCachedPackageApi(pkg: string): ApiItem[] | undefined {
  return pkgDataCache.get(pkg);
}

/**
 * Loads `/data/api/pkg/<pkg>.json` with deduplicated in-memory promise caching.
 * Safe under SSR (returns `MARROW_SDK_SEED` for `"marrow"` and `[]` for other packages).
 */
export function loadPackageApi(pkg: string): Promise<ApiItem[]> {
  const cached = pkgDataCache.get(pkg);
  if (cached !== undefined) {
    return Promise.resolve(cached);
  }
  if (!isBrowser()) {
    return Promise.resolve([]);
  }
  const inflight = pkgPromiseCache.get(pkg);
  if (inflight) {
    return inflight;
  }

  const url = `/data/api/pkg/${encodeURIComponent(pkg)}.json`;
  const req = fetch(url, { credentials: "same-origin" })
    .then(async (res) => {
      if (!res.ok) {
        throw new Error(`Failed to load ${url} (HTTP ${res.status})`);
      }
      const raw = (await res.json()) as PkgChunkPayload | ApiItem[];
      const items = Array.isArray(raw) ? raw : Array.isArray(raw?.items) ? raw.items : [];
      pkgDataCache.set(pkg, items);
      pkgPromiseCache.delete(pkg);
      return items;
    })
    .catch((err) => {
      pkgPromiseCache.delete(pkg);
      throw err;
    });

  pkgPromiseCache.set(pkg, req);
  return req;
}

/** Returns the cached cross-package search index, or `null` if not fetched yet. */
export function getCachedSearchIndex(): ApiSearchEntry[] | null {
  return searchIndexData;
}

function normalizeTuple(tuple: ApiSearchTuple): ApiSearchEntry | null {
  if (!Array.isArray(tuple) || tuple.length < 4) return null;
  const [pkg, kind, name, sigShort] = tuple;
  if (typeof pkg !== "string" || typeof name !== "string" || typeof sigShort !== "string") return null;
  if (!VALID_KINDS.has(kind)) return null;
  const pkgLow = pkg.toLowerCase();
  const nameLow = name.toLowerCase();
  return {
    id: `${pkg}:${kind}:${name}`,
    pkg,
    kind,
    name,
    sigShort,
    pkgLow,
    nameLow,
    labelLow: `${pkgLow}.${nameLow}`,
    sigLow: sigShort.toLowerCase(),
  };
}

/**
 * Fetches `/data/api/search-index.json` once on demand and caches normalized entries.
 * Safe under SSR (returns `[]` without making network calls).
 */
export function loadSearchIndex(): Promise<ApiSearchEntry[]> {
  if (searchIndexData !== null) {
    return Promise.resolve(searchIndexData);
  }
  if (!isBrowser()) {
    return Promise.resolve([]);
  }
  if (searchIndexPromise) {
    return searchIndexPromise;
  }

  const url = "/data/api/search-index.json";
  searchIndexPromise = fetch(url, { credentials: "same-origin" })
    .then(async (res) => {
      if (!res.ok) {
        throw new Error(`Failed to load ${url} (HTTP ${res.status})`);
      }
      const raw = (await res.json()) as ApiSearchTuple[];
      const entries: ApiSearchEntry[] = [];
      if (Array.isArray(raw)) {
        for (let i = 0; i < raw.length; i++) {
          const entry = normalizeTuple(raw[i]);
          if (entry) entries.push(entry);
        }
      }
      searchIndexData = entries;
      searchIndexPromise = null;
      return entries;
    })
    .catch((err) => {
      searchIndexPromise = null;
      throw err;
    });

  return searchIndexPromise;
}
