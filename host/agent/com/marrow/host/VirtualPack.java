package com.marrow.host;

import java.io.ByteArrayInputStream;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.*;
import static com.marrow.host.HostAbi.*;

// Virtual in-memory PackResources backed by .clot SECT_ASSET_VFS via java.lang.reflect.Proxy.
public final class VirtualPack {
    private static final byte[] DEFAULT_META = "{\"pack\":{\"description\":\"Marrow\",\"pack_format\":34}}".getBytes(StandardCharsets.UTF_8);
    private final LongFunction<byte[]> assetLookup;
    private final Supplier<byte[]> listLookup;
    private final Supplier<Set<String>> extraNs;
    private volatile String[] index;
    private volatile Set<String> clientNs, serverNs;

    public VirtualPack(NativeRuntime rt, Supplier<Set<String>> extraNs) {
        this(h -> rt.queryBytes(QUERY_ASSET_BYTES, h), () -> rt.queryBytes(QUERY_ASSET_LIST, 0L), extraNs);
    }
    public VirtualPack(LongFunction<byte[]> assetLookup, Supplier<byte[]> listLookup, Supplier<Set<String>> extraNs) {
        this.assetLookup = assetLookup; this.listLookup = listLookup; this.extraNs = extraNs;
    }

    private void ensureIndex() {
        if (index != null) return;
        List<String> keys = new ArrayList<>();
        Set<String> cns = new LinkedHashSet<>(), sns = new LinkedHashSet<>();
        if (extraNs != null) { Set<String> ex = extraNs.get(); if (ex != null) { cns.addAll(ex); sns.addAll(ex); } }
        byte[] raw = listLookup != null ? listLookup.get() : null;
        if (raw != null && raw.length > 0) {
            for (int i = 0, s = 0; i <= raw.length; i++) if (i == raw.length || raw[i] == 0) {
                if (i > s) {
                    String k = new String(raw, s, i - s, StandardCharsets.UTF_8);
                    keys.add(k);
                    if (k.startsWith("assets/")) { int e = k.indexOf('/', 7); if (e > 7) cns.add(k.substring(7, e)); }
                    else if (k.startsWith("data/")) { int e = k.indexOf('/', 5); if (e > 5) sns.add(k.substring(5, e)); }
                    else { int c = k.indexOf(':'); if (c > 0) cns.add(k.substring(0, c)); }
                }
                s = i + 1;
            }
            Collections.sort(keys);
        }
        clientNs = Collections.unmodifiableSet(cns); serverNs = Collections.unmodifiableSet(sns);
        index = keys.toArray(new String[0]);
    }

    public byte[] getAssetBytes(boolean isData, String ns, String path) {
        if (assetLookup == null || ns == null || path == null) return null;
        byte[] b = assetLookup.apply(xxh64((isData ? "data/" : "assets/") + ns + "/" + path));
        if (b == null && !isData) b = assetLookup.apply(xxh64(ns + ":" + path));
        return (b != null && b.length > 0) ? b : null;
    }

    public byte[] getRootBytes(String[] names) {
        if (names == null || names.length == 0) return null;
        String j = String.join("/", names);
        byte[] b = assetLookup != null ? assetLookup.apply(xxh64(j)) : null;
        return (b != null && b.length > 0) ? b : ("pack.mcmeta".equals(j) ? DEFAULT_META : null);
    }

    public Set<String> namespaces(boolean isData) { ensureIndex(); return isData ? serverNs : clientNs; }

    public List<String> listPaths(boolean isData, String ns, String prefix) {
        ensureIndex();
        if (index.length == 0 || ns == null) return List.of();
        String p1 = (isData ? "data/" : "assets/") + ns + "/", p2 = isData ? null : (ns + ":");
        String want = (prefix == null || prefix.isEmpty()) ? "" : (prefix.endsWith("/") ? prefix : prefix + "/");
        List<String> out = new ArrayList<>();
        for (String k : index) {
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
            Object det = detectPackType(sources, ptCls), pt = det != null ? det : ptCls.getField(is121 ? "a" : "CLIENT_RESOURCES").get(null);
            Object proxy = Proxy.newProxyInstance(cl, new Class<?>[] { srcIf }, (p, m, a) -> {
                if ("loadPacks".equals(m.getName()) && a != null && a.length == 1 && a[0] instanceof Consumer<?> c) {
                    index = null; Object pk = buildPack(cl, is121, pt); if (pk != null) accept(c, pk); return null;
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
            Object sup = Proxy.newProxyInstance(cl, new Class<?>[] { supIf }, (p, m, a) -> (a != null && a.length >= 1) ? res : objMethod(p, m, a));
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
            String n = m.getName(); int pc = m.getParameterCount();
            if ("close".equals(n)) return null;
            if (pc == 0) return ("location".equals(n) || "a".equals(n)) ? loc : ("packId".equals(n) || "b".equals(n)) ? "marrow:clot" : ("knownPackInfo".equals(n) || "c".equals(n)) ? Optional.empty() : objMethod(p, m, a);
            if (pc == 1 && m.getParameterTypes()[0] == String[].class) return io(cl, ioIf, getRootBytes((String[]) a[0]));
            if (pc == 1 && m.getParameterTypes()[0] == ptC) return namespaces("data".equals(mDir.invoke(a[0])));
            if (pc == 1) return readMeta(cl, is121, a[0], title, pt);
            if (pc == 2) return io(cl, ioIf, getAssetBytes("data".equals(mDir.invoke(a[0])), (String) mNs.invoke(a[1]), (String) mPath.invoke(a[1])));
            if (pc == 4 && a[3] instanceof BiConsumer<?, ?> out) {
                boolean data = "data".equals(mDir.invoke(a[0])); String ns = (String) a[1];
                for (String rel : listPaths(data, ns, (String) a[2])) { Object s = io(cl, ioIf, getAssetBytes(data, ns, rel)); if (s != null) accept2(out, mId.invoke(null, ns, rel), s); }
                return null;
            }
            return objMethod(p, m, a);
        });
    }

    private static Object io(ClassLoader cl, Class<?> ioIf, byte[] b) {
        return b == null ? null : Proxy.newProxyInstance(cl, new Class<?>[] { ioIf }, (p, m, a) -> "get".equals(m.getName()) ? new ByteArrayInputStream(b) : objMethod(p, m, a));
    }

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
    private static Class<?> c(ClassLoader cl, boolean v121, String a, String b) throws ClassNotFoundException { return Class.forName(v121 ? a : b, true, cl); }
    private static Object objMethod(Object p, Method m, Object[] a) { return "toString".equals(m.getName()) ? "MarrowVirtualPack" : "hashCode".equals(m.getName()) ? System.identityHashCode(p) : "equals".equals(m.getName()) ? (a != null && a.length == 1 && p == a[0]) : null; }
    @SuppressWarnings("unchecked") private static <T> void accept(Consumer<?> c, Object v) { ((Consumer<T>) c).accept((T) v); }
    @SuppressWarnings("unchecked") private static <K, V> void accept2(BiConsumer<?, ?> c, Object k, Object v) { ((BiConsumer<K, V>) c).accept((K) k, (V) v); }
}
