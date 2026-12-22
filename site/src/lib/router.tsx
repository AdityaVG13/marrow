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

function normalizePath(raw: string): { path: string; hash: string } {
  const [pPart, hPart] = raw.split("#");
  let path = pPart || "/";
  if (!path.startsWith("/")) path = "/" + path;
  if (path.length > 1 && path.endsWith("/")) path = path.slice(0, -1);
  return { path, hash: hPart ? "#" + hPart : "" };
}

export function RouterProvider({ initialUrl, children }: { initialUrl?: string; children: ReactNode }) {
  const [loc, setLoc] = useState<{ path: string; hash: string }>(() => {
    if (initialUrl) return normalizePath(initialUrl);
    if (typeof window !== "undefined") {
      return normalizePath(window.location.pathname + window.location.hash);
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
      const url = next.path + next.hash;
      const samePath = next.path === loc.path;
      if (opts?.replace) window.history.replaceState(null, "", url);
      else window.history.pushState(null, "", url);
      setLoc(next);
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
      setLoc(normalizePath(window.location.pathname + window.location.hash));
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
