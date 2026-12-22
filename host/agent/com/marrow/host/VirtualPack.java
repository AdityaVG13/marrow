package com.marrow.host;

import java.io.ByteArrayInputStream;
import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;
import java.util.function.*;
import static com.marrow.host.HostAbi.*;

// Virtual in-memory PackResources backed by .clot SECT_ASSET_VFS via java.lang.reflect.Proxy.
public final class VirtualPack {
    private static final byte[] DEFAULT_META = "{\"pack\":{\"description\":\"Marrow\",\"pack_format\":34}}".getBytes(StandardCharsets.UTF_8);
    private record Index(String[] keys, Set<String> clientNs, Set<String> serverNs) {}
    private final LongFunction<byte[]> assetLookup; private final Supplier<byte[]> listLookup; private final Supplier<Set<String>> extraNs;
    private volatile Index index; public volatile Runnable onReload;

    public VirtualPack(NativeRuntime rt, Supplier<Set<String>> extraNs) {
        this(h -> rt.queryBytes(QUERY_ASSET_BYTES, h), () -> rt.queryBytes(QUERY_ASSET_LIST, 0L), extraNs);
    }
    public VirtualPack(LongFunction<byte[]> assetLookup, Supplier<byte[]> listLookup, Supplier<Set<String>> extraNs) {
        this.assetLookup = assetLookup; this.listLookup = listLookup; this.extraNs = extraNs;
    }

    private Index index() { Index cur = index; return cur != null ? cur : loadIndex(); }
    private synchronized Index loadIndex() {
        Index cur = index; if (cur != null) return cur;
        List<String> keys = new ArrayList<>();
        Set<String> cns = new LinkedHashSet<>(), sns = new LinkedHashSet<>();
        if (extraNs != null) { Set<String> ex = extraNs.get(); if (ex != null) for (String x : ex) if (safeNs(x)) { cns.add(x); sns.add(x); } }
        byte[] raw = listLookup != null ? listLookup.get() : null;
        if (raw != null && raw.length > 0) {
            CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
            for (int i = 0, s = 0; i <= raw.length; i++) if (i == raw.length || raw[i] == 0) {
                if (i > s) try {
                    String k = dec.reset().decode(ByteBuffer.wrap(raw, s, i - s)).toString();
                    boolean data = k.startsWith("data/");
                    int sep = (data || k.startsWith("assets/")) ? k.indexOf('/', data ? 5 : 7) : k.indexOf(':');
                    if (sep > 0) {
                        String ns = k.substring(data ? 5 : k.startsWith("assets/") ? 7 : 0, sep), rel = k.substring(sep + 1);
                        if (safeNs(ns) && safePath(rel)) { keys.add(k); (data ? sns : cns).add(ns); }
                    }
                } catch (CharacterCodingException ignored) {}
                s = i + 1;
            }
            Collections.sort(keys);
        }
        Index next = new Index(keys.toArray(new String[0]), Collections.unmodifiableSet(cns), Collections.unmodifiableSet(sns));
        return index = next;
    }

    public byte[] getAssetBytes(boolean isData, String ns, String path) {
        if (assetLookup == null || !safeNs(ns) || !safePath(path)) return null;
        byte[] b = assetLookup.apply(xxh64((isData ? "data/" : "assets/") + ns + "/" + path));
        if ((b == null || b.length == 0) && !isData) b = assetLookup.apply(xxh64(ns + ":" + path));
        return (b != null && b.length > 0) ? b : null;
    }

    public byte[] getRootBytes(String[] names) {
        if (names == null || names.length == 0) return null;
        for (String n : names) if (!safeSeg(n)) return null;
        String j = String.join("/", names);
        byte[] b = assetLookup != null ? assetLookup.apply(xxh64(j)) : null;
        return (b != null && b.length > 0) ? b : ("pack.mcmeta".equals(j) ? DEFAULT_META : null);
    }

    public Set<String> namespaces(boolean isData) { Index idx = index(); return isData ? idx.serverNs : idx.clientNs; }

    public List<String> listPaths(boolean isData, String ns, String prefix) {
        if (!safeNs(ns)) return List.of();
        String pfx = (prefix != null && prefix.length() > 1 && prefix.endsWith("/")) ? prefix.substring(0, prefix.length() - 1) : prefix;
        if (pfx != null && !pfx.isEmpty() && !safePath(pfx)) return List.of();
        String[] keys = index().keys; if (keys.length == 0) return List.of();
        String p1 = (isData ? "data/" : "assets/") + ns + "/", p2 = isData ? null : (ns + ":");
        String want = (pfx == null || pfx.isEmpty()) ? "" : pfx + "/";
        List<String> out = new ArrayList<>();
        for (String k : keys) {
            String rel = k.startsWith(p1) ? k.substring(p1.length()) : (p2 != null && k.startsWith(p2) ? k.substring(p2.length()) : null);
            if (rel != null && (want.isEmpty() || rel.startsWith(want) || rel.equals(prefix))) out.add(rel);
        }
        return out;
    }

    public Object[] wrapSources(Object[] sources, boolean is121) {
        if (sources == null) return null;
        try {
            Class<?> srcIf = sources.getClass().getComponentType(); ClassLoader cl = srcIf.getClassLoader();
            Class<?> ptCls = Class.forName(is121 ? "ass" : "net.minecraft.server.packs.PackType", false, cl);
            Object cli = ptCls.getField(is121 ? "a" : "CLIENT_RESOURCES").get(null), det = detectPackType(sources, ptCls), pt = det != null ? det : cli;
            Object proxy = Proxy.newProxyInstance(cl, new Class<?>[] { srcIf }, (p, m, a) -> {
                if ("loadPacks".equals(m.getName()) && a != null && a.length == 1 && a[0] instanceof Consumer<?> c) {
                    synchronized (this) { index = null; } if (pt == cli && onReload != null) onReload.run(); Object pk = buildPack(cl, is121, pt); if (pk != null) accept(c, pk); return null;
                }
                return objMethod(p, m, a);
            });
            Object[] out = (Object[]) Array.newInstance(srcIf, sources.length + 1);
            System.arraycopy(sources, 0, out, 0, sources.length); out[sources.length] = proxy; return out;
        } catch (Throwable ignored) { return sources; }
    }

    private Object buildPack(ClassLoader cl, boolean is121, Object pt) {
        try {
            Class<?> comp = c(cl, is121, "wz", "net.minecraft.network.chat.Component"), ps = c(cl, is121, "atq", "net.minecraft.server.packs.repository.PackSource");
            Class<?> locC = c(cl, is121, "asp", "net.minecraft.server.packs.PackLocationInfo"), supIf = c(cl, is121, "atm$c", "net.minecraft.server.packs.repository.Pack$ResourcesSupplier");
            Class<?> posC = c(cl, is121, "atm$b", "net.minecraft.server.packs.repository.Pack$Position"), selC = c(cl, is121, "asr", "net.minecraft.server.packs.PackSelectionConfig");
            Class<?> ptC = c(cl, is121, "ass", "net.minecraft.server.packs.PackType"), pkC = c(cl, is121, "atm", "net.minecraft.server.packs.repository.Pack");
            Object title = comp.getMethod(is121 ? "b" : "literal", String.class).invoke(null, "Marrow");
            Object loc = locC.getConstructor(String.class, comp, ps, Optional.class).newInstance("marrow:clot", title, ps.getField(is121 ? "c" : "BUILT_IN").get(null), Optional.empty());
            Object res = buildPackResources(cl, is121, loc, title, pt);
            Object sup = Proxy.newProxyInstance(cl, new Class<?>[] { supIf }, (p, m, a) -> (m.getDeclaringClass() != Object.class && a != null && a.length >= 1) ? res : objMethod(p, m, a));
            Object sel = selC.getConstructor(boolean.class, posC, boolean.class).newInstance(true, posC.getField(is121 ? "a" : "TOP").get(null), true);
            return pkC.getMethod(is121 ? "a" : "readMetaAndCreate", locC, supIf, ptC, selC).invoke(null, loc, sup, pt, sel);
        } catch (Throwable ignored) { return null; }
    }
    public Object buildPackResources(ClassLoader cl, boolean is121, Object loc, Object title, Object pt) throws Exception {
        Class<?> prIf = c(cl, is121, "asq", "net.minecraft.server.packs.PackResources"), ioIf = c(cl, is121, "atw", "net.minecraft.server.packs.resources.IoSupplier");
        Class<?> ptC = c(cl, is121, "ass", "net.minecraft.server.packs.PackType"), idC = c(cl, is121, "akr", "net.minecraft.resources.Identifier");
        Method mNs = idC.getMethod(is121 ? "b" : "getNamespace"), mPath = idC.getMethod(is121 ? "a" : "getPath");
        Method mId = idC.getMethod(is121 ? "a" : "fromNamespaceAndPath", String.class, String.class), mDir = ptC.getMethod(is121 ? "a" : "getDirectory");
        return Proxy.newProxyInstance(cl, new Class<?>[] { prIf }, (p, m, a) -> {
            if (m.getDeclaringClass() == Object.class) return objMethod(p, m, a);
            String n = m.getName(); int pc = m.getParameterCount();
            if ("close".equals(n)) return null;
            if (pc == 0) return ("location".equals(n) || "a".equals(n)) ? loc : ("packId".equals(n) || "b".equals(n)) ? "marrow:clot" : ("knownPackInfo".equals(n) || "c".equals(n)) ? Optional.empty() : null;
            if (pc == 1 && m.getParameterTypes()[0] == String[].class) return io(cl, ioIf, getRootBytes((String[]) a[0]));
            if (pc == 1 && m.getParameterTypes()[0] == ptC) return a[0] == null ? Set.of() : namespaces("data".equals(mDir.invoke(a[0])));
            if (pc == 1) return readMeta(cl, is121, a[0], title, pt);
            if (pc == 2) return (a[0] == null || a[1] == null) ? null : io(cl, ioIf, getAssetBytes("data".equals(mDir.invoke(a[0])), (String) mNs.invoke(a[1]), (String) mPath.invoke(a[1])));
            if (pc == 4 && a[0] != null && a[3] instanceof BiConsumer<?, ?> out) {
                boolean data = "data".equals(mDir.invoke(a[0])); String ns = (String) a[1];
                for (String rel : listPaths(data, ns, (String) a[2])) { Object s = io(cl, ioIf, getAssetBytes(data, ns, rel)); if (s != null) accept2(out, mId.invoke(null, ns, rel), s); }
                return null;
            }
            return null;
        });
    }

    private static Object io(ClassLoader cl, Class<?> ioIf, byte[] b) { return b == null ? null : Proxy.newProxyInstance(cl, new Class<?>[] { ioIf }, (p, m, a) -> "get".equals(m.getName()) ? new ByteArrayInputStream(b) : objMethod(p, m, a)); }

    private static Object readMeta(ClassLoader cl, boolean is121, Object sec, Object title, Object pt) {
        try {
            if (is121) {
                Class<?> mc = Class.forName("atf", true, cl);
                if (sec != mc.getField("b").get(null)) return null;
                Object v = Class.forName("ab", true, cl).getMethod("b").invoke(null);
                int fmt = (int) Class.forName("ae", true, cl).getMethod("a", Class.forName("ass", true, cl)).invoke(v, pt);
                return mc.getConstructor(Class.forName("wz", true, cl), int.class, Optional.class).newInstance(title, fmt, Optional.empty());
            }
            Class<?> mc = Class.forName("net.minecraft.server.packs.metadata.pack.PackMetadataSection", true, cl);
            if (sec != mc.getField("CLIENT_TYPE").get(null) && sec != mc.getField("SERVER_TYPE").get(null) && sec != mc.getField("FALLBACK_TYPE").get(null)) return null;
            Object wv = Class.forName("net.minecraft.SharedConstants", true, cl).getMethod("getCurrentVersion").invoke(null);
            Object pf = Class.forName("net.minecraft.WorldVersion", true, cl).getMethod("packVersion", Class.forName("net.minecraft.server.packs.PackType", true, cl)).invoke(wv, pt);
            Class<?> ir = Class.forName("net.minecraft.util.InclusiveRange", true, cl);
            return mc.getConstructor(Class.forName("net.minecraft.network.chat.Component", true, cl), ir).newInstance(title, ir.getConstructor(Comparable.class, Comparable.class).newInstance(pf, pf));
        } catch (Throwable ignored) { return null; }
    }

    private static Object detectPackType(Object[] sources, Class<?> ptC) {
        for (Object s : sources) if (s != null) for (Class<?> k = s.getClass(); k != null; k = k.getSuperclass())
            for (Field f : k.getDeclaredFields()) if (f.getType() == ptC) try { f.setAccessible(true); Object v = f.get(s); if (v != null) return v; } catch (Throwable ignored) {}
        return null;
    }
    private static boolean safeSeg(String s) {
        if (s == null || s.isEmpty() || ".".equals(s) || "..".equals(s)) return false;
        for (int i = 0; i < s.length(); i++) { char ch = s.charAt(i); if (ch == 0 || ch == '/' || ch == '\\' || Character.isSurrogate(ch)) return false; }
        return true;
    }
    private static boolean safeNs(String s) { return safeSeg(s) && s.indexOf(':') < 0; }
    private static boolean safePath(String s) {
        if (s == null || s.isEmpty() || s.charAt(0) == '/' || s.charAt(s.length() - 1) == '/') return false;
        for (int i = 0, st = 0; i <= s.length(); i++) if (i == s.length() || s.charAt(i) == '/') {
            int n = i - st; if (n == 0 || (n == 1 && s.charAt(st) == '.') || (n == 2 && s.charAt(st) == '.' && s.charAt(st + 1) == '.')) return false;
            st = i + 1;
        } else { char ch = s.charAt(i); if (ch == 0 || ch == '\\' || Character.isSurrogate(ch)) return false; }
        return true;
    }
    private static Class<?> c(ClassLoader cl, boolean v121, String a, String b) throws ClassNotFoundException { return Class.forName(v121 ? a : b, true, cl); }
    private static Object objMethod(Object p, Method m, Object[] a) { return "toString".equals(m.getName()) ? "MarrowVirtualPack" : "hashCode".equals(m.getName()) ? System.identityHashCode(p) : "equals".equals(m.getName()) ? (a != null && a.length == 1 && p == a[0]) : null; }
    @SuppressWarnings("unchecked") private static <T> void accept(Consumer<?> c, Object v) { ((Consumer<T>) c).accept((T) v); }
    @SuppressWarnings("unchecked") private static <K, V> void accept2(BiConsumer<?, ?> c, Object k, Object v) { ((BiConsumer<K, V>) c).accept((K) k, (V) v); }
}
