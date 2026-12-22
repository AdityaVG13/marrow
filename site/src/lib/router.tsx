import { createContext, useCallback, useContext, useEffect, useState, type AnchorHTMLAttributes, type MouseEvent, type ReactNode, type Ref } from "react";

interface RouterState {
  path: string;
  hash: string;
  navigate: (to: string, opts?: { replace?: boolean }) => void;
}

const RouterCtx = createContext<RouterState>({
  path: "/",
  hash: "",
  navigate: () => {},
});

function normalizePath(raw: string): { path: string; hash: string; url: string } {
  const splitIdx = raw.search(/[?#]/);
  const rawPathname = splitIdx >= 0 ? raw.slice(0, splitIdx) : raw;
  const suffix = splitIdx >= 0 ? raw.slice(splitIdx) : "";
  const hashIdx = suffix.indexOf("#");
  const query = hashIdx >= 0 ? suffix.slice(0, hashIdx) : suffix;
  const hash = hashIdx >= 0 && hashIdx + 1 < suffix.length ? suffix.slice(hashIdx) : "";
  let pathname = rawPathname || "/";
  if (!pathname.startsWith("/")) pathname = "/" + pathname;
  const publicPath = pathname;
  if (pathname.length > 1 && pathname.endsWith("/")) pathname = pathname.slice(0, -1);
  return { path: pathname + query, hash, url: publicPath + query + hash };
}

export function RouterProvider({ initialUrl, children }: { initialUrl?: string; children: ReactNode }) {
  const [loc, setLoc] = useState<{ path: string; hash: string }>(() => {
    if (initialUrl) {
      const { path, hash } = normalizePath(initialUrl);
      return { path, hash };
    }
    if (typeof window !== "undefined") {
      const { path, hash } = normalizePath(window.location.pathname + window.location.search + window.location.hash);
      return { path, hash };
    }
    return { path: "/", hash: "" };
  });

  const scrollToHash = useCallback((hash: string) => {
    if (!hash || typeof document === "undefined") return;
    const id = hash.slice(1);
    requestAnimationFrame(() => {
      const el = document.getElementById(id);
      if (el) el.scrollIntoView({ behavior: "smooth", block: "start" });
    });
  }, []);

  const navigate = useCallback(
    (to: string, opts?: { replace?: boolean }) => {
      if (typeof window === "undefined") return;
      const next = normalizePath(to);
      const samePath = next.path === loc.path;
      if (opts?.replace) window.history.replaceState(null, "", next.url);
      else window.history.pushState(null, "", next.url);
      setLoc({ path: next.path, hash: next.hash });
      if (next.hash) {
        scrollToHash(next.hash);
      } else if (!samePath) {
        window.scrollTo({ top: 0, behavior: "instant" as ScrollBehavior });
      }
    },
    [loc.path, scrollToHash]
  );

  useEffect(() => {
    const onPop = () => {
      const { path, hash } = normalizePath(window.location.pathname + window.location.search + window.location.hash);
      setLoc({ path, hash });
    };
    window.addEventListener("popstate", onPop);
    return () => window.removeEventListener("popstate", onPop);
  }, []);

  useEffect(() => {
    if (loc.hash) scrollToHash(loc.hash);
  }, [loc.hash, scrollToHash]);

  return <RouterCtx.Provider value={{ ...loc, navigate }}>{children}</RouterCtx.Provider>;
}

export function useRoute() {
  return useContext(RouterCtx);
}

export function Link({
  href,
  onClick,
  children,
  ref,
  ...rest
}: AnchorHTMLAttributes<HTMLAnchorElement> & { href: string; ref?: Ref<HTMLAnchorElement> }) {
  const { navigate } = useRoute();
  const handleClick = (e: MouseEvent<HTMLAnchorElement>) => {
    onClick?.(e);
    if (
      e.defaultPrevented ||
      e.button !== 0 ||
      e.metaKey ||
      e.ctrlKey ||
      e.shiftKey ||
      e.altKey ||
      rest.target === "_blank" ||
      /^https?:|^mailto:/.test(href)
    ) {
      return;
    }
    e.preventDefault();
    navigate(href);
  };
  return (
    <a ref={ref} href={href} onClick={handleClick} {...rest}>
      {children}
    </a>
  );
}
