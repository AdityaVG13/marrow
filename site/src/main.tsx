import { StrictMode } from "react";
import { createRoot, hydrateRoot } from "react-dom/client";
import "./styles/tokens.css";
import "./styles/global.css";
import "./styles/pages.css";
import { App } from "./App";

function normalizePathname(raw: string | null): string {
  if (!raw) return "";
  const pathname = raw.startsWith("/") ? raw : `/${raw}`;
  return pathname.length > 1 && pathname.endsWith("/") ? pathname.slice(0, -1) : pathname;
}

function hasNonDefaultApiSelection(search: string, hash: string): boolean {
  const params = new URLSearchParams(search);
  const pkg = params.get("pkg");
  if (pkg !== null && pkg !== "" && pkg !== "marrow") return true;
  const tier = params.get("tier");
  if (tier !== null && tier.trim() !== "") return true;
  let fragment = hash.startsWith("#") ? hash.slice(1) : hash;
  if (fragment) {
    try {
      fragment = decodeURIComponent(fragment);
    } catch {
      // Keep raw fragment when percent-encoding is malformed.
    }
    const colonIdx = fragment.indexOf(":");
    if (colonIdx > 0 && fragment.slice(0, colonIdx) !== "marrow") return true;
  }
  return false;
}

function watchApiPendingRelease(rootEl: HTMLElement): void {
  const docEl = document.documentElement;
  const release = () => {
    docEl.removeAttribute("data-api-pending");
    attrObserver?.disconnect();
    rootObserver?.disconnect();
    window.removeEventListener("popstate", checkRoute);
    window.removeEventListener("error", release);
    window.removeEventListener("unhandledrejection", release);
  };
  const checkRoute = () => {
    if (!docEl.hasAttribute("data-api-pending") || normalizePathname(window.location.pathname) !== "/api") {
      release();
    }
  };
  const attrObserver =
    typeof MutationObserver !== "undefined"
      ? new MutationObserver(() => {
          if (!docEl.hasAttribute("data-api-pending")) release();
        })
      : null;
  const rootObserver =
    typeof MutationObserver !== "undefined" ? new MutationObserver(checkRoute) : null;
  attrObserver?.observe(docEl, { attributes: true, attributeFilter: ["data-api-pending"] });
  rootObserver?.observe(rootEl, { childList: true, subtree: true });
  window.addEventListener("popstate", checkRoute);
  window.addEventListener("error", release);
  window.addEventListener("unhandledrejection", release);
}

const rootEl = document.getElementById("root")!;
const tree = (
  <StrictMode>
    <App />
  </StrictMode>
);

const ssrPath = normalizePathname(rootEl.getAttribute("data-ssr-path"));
const currentPath = normalizePathname(window.location.pathname);
const hasPrerenderedDom = rootEl.hasChildNodes() && rootEl.innerHTML.trim() !== "<!--app-html-->";
const isNonDefaultApi =
  currentPath === "/api" && hasNonDefaultApiSelection(window.location.search, window.location.hash);

if (hasPrerenderedDom && ssrPath !== "" && ssrPath === currentPath && !isNonDefaultApi) {
  document.documentElement.removeAttribute("data-api-pending");
  hydrateRoot(rootEl, tree);
} else {
  if (isNonDefaultApi) {
    document.documentElement.setAttribute("data-api-pending", "1");
    watchApiPendingRelease(rootEl);
  } else {
    document.documentElement.removeAttribute("data-api-pending");
  }
  createRoot(rootEl).render(tree);
}