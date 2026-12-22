package com.marrow.host17;

import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.InputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static com.marrow.host17.Host17Abi.*;

/**
 * Pure Java 8 virtual {@code IResourcePack} ({@code bra}) proxy backed by
 * {@code .clot} {@code SECT_ASSET_VFS}. Serves {@code pack.mcmeta} with
 * {@code pack_format: 1}, maps 1.7.10 plural texture lookups
 * ({@code textures/items/}, {@code textures/blocks/}) to 1.13+ singular paths
 * ({@code textures/item/}, {@code textures/block/}) when missing, and translates
 * modern {@code lang/*.json} files to 1.7.10 {@code key=value} {@code .lang}
 * format on demand.
 */
public final class VirtualPack17 {
    public static final String PACK_NAME = "marrow:clot";
    public static final byte[] DEFAULT_META =
        "{\"pack\":{\"description\":\"Marrow\",\"pack_format\":1}}".getBytes(StandardCharsets.UTF_8);
    private static final String PFX_TEX_ITEMS = "textures/items/";
    private static final String PFX_TEX_BLOCKS = "textures/blocks/";
    private static final String PFX_TEX_ITEM = "textures/item/";
    private static final String PFX_TEX_BLOCK = "textures/block/";

    public interface AssetLookup {
        byte[] get(long pathHash);
    }

    public interface ListLookup {
        byte[] list();
    }

    public interface NamespaceSupplier {
        Set<String> get();
    }

    private static final class Index {
        final String[] keys;
        final Set<String> clientNs;

        Index(String[] keys, Set<String> clientNs) {
            this.keys = keys;
            this.clientNs = clientNs;
        }
    }

    private final AssetLookup assetLookup;
    private final ListLookup listLookup;
    private final NamespaceSupplier extraNs;
    private volatile Index index;

    public VirtualPack17(final Host17Runtime rt, NamespaceSupplier extraNs) {
        this(
            new AssetLookup() {
                @Override public byte[] get(long h) { return rt != null ? rt.queryBytes(QUERY_ASSET_BYTES, h) : null; }
            },
            new ListLookup() {
                @Override public byte[] list() { return rt != null ? rt.queryBytes(QUERY_ASSET_LIST, 0L) : null; }
            },
            extraNs
        );
    }

    public VirtualPack17(AssetLookup assetLookup, ListLookup listLookup, NamespaceSupplier extraNs) {
        this.assetLookup = assetLookup;
        this.listLookup = listLookup;
        this.extraNs = extraNs;
    }

    public synchronized void invalidate() {
        this.index = null;
    }

    private Index index() {
        Index cur = index;
        return cur != null ? cur : loadIndex();
    }

    private synchronized Index loadIndex() {
        Index cur = index;
        if (cur != null) {
            return cur;
        }
        List<String> keys = new ArrayList<String>();
        Set<String> cns = new LinkedHashSet<String>();
        if (extraNs != null) {
            Set<String> ex = extraNs.get();
            if (ex != null) {
                for (String x : ex) {
                    if (safeNs(x)) {
                        cns.add(x);
                    }
                }
            }
        }
        byte[] raw = listLookup != null ? listLookup.list() : null;
        if (raw != null && raw.length > 0) {
            CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
            for (int i = 0, s = 0; i <= raw.length; i++) {
                if (i == raw.length || raw[i] == 0) {
                    if (i > s) {
                        try {
                            String k = dec.reset().decode(ByteBuffer.wrap(raw, s, i - s)).toString();
                            boolean isAssets = k.startsWith("assets/");
                            boolean isData = k.startsWith("data/");
                            if (!isData) {
                                int sep = isAssets ? k.indexOf('/', 7) : k.indexOf(':');
                                if (sep > 0) {
                                    String ns = k.substring(isAssets ? 7 : 0, sep);
                                    String rel = k.substring(sep + 1);
                                    if (safeNs(ns) && safePath(rel)) {
                                        keys.add(k);
                                        cns.add(ns);
                                    }
                                }
                            }
                        } catch (CharacterCodingException ignored) {
                        }
                    }
                    s = i + 1;
                }
            }
            Collections.sort(keys);
        }
        Index next = new Index(keys.toArray(new String[0]), Collections.unmodifiableSet(cns));
        this.index = next;
        return next;
    }

    public Set<String> getResourceDomains() {
        return index().clientNs;
    }

    public boolean resourceExists(String domain, String path) {
        return getResourceBytes(domain, path) != null;
    }

    public byte[] getResourceBytes(String domain, String path) {
        if (assetLookup == null || !safeNs(domain) || !safePath(path)) {
            return null;
        }
        byte[] direct = lookupRaw(domain, path);
        if (direct != null) {
            return direct;
        }
        String modernTex = mapLegacyTexturePath(path);
        if (modernTex != null) {
            byte[] mapped = lookupRaw(domain, modernTex);
            if (mapped != null) {
                return mapped;
            }
        }
        if (path.startsWith("lang/") && path.endsWith(".lang")) {
            String lower = path.toLowerCase(Locale.ROOT);
            if (!lower.equals(path)) {
                byte[] lc = lookupRaw(domain, lower);
                if (lc != null) {
                    return lc;
                }
            }
            String jsonPath = lower.substring(0, lower.length() - 5) + ".json";
            byte[] json = lookupRaw(domain, jsonPath);
            if (json != null) {
                return translateJsonToLang(json);
            }
        }
        return null;
    }

    /**
     * Maps Minecraft 1.7.10 plural texture directories ({@code textures/items/},
     * {@code textures/blocks/}) to 1.13+ singular directories ({@code textures/item/},
     * {@code textures/block/}). Returns {@code null} for all other paths.
     */
    public static String mapLegacyTexturePath(String path) {
        if (path == null) {
            return null;
        }
        if (path.startsWith(PFX_TEX_ITEMS) && path.length() > PFX_TEX_ITEMS.length()) {
            return PFX_TEX_ITEM + path.substring(PFX_TEX_ITEMS.length());
        }
        if (path.startsWith(PFX_TEX_BLOCKS) && path.length() > PFX_TEX_BLOCKS.length()) {
            return PFX_TEX_BLOCK + path.substring(PFX_TEX_BLOCKS.length());
        }
        return null;
    }

    private byte[] lookupRaw(String domain, String path) {
        byte[] b = assetLookup.get(xxh64("assets/" + domain + "/" + path));
        if (b == null || b.length == 0) {
            b = assetLookup.get(xxh64(domain + ":" + path));
        }
        return (b != null && b.length > 0) ? b : null;
    }

    public byte[] getPackMcmeta() {
        if (assetLookup != null) {
            byte[] b = assetLookup.get(xxh64("pack.mcmeta"));
            if (b != null && b.length > 0) {
                return b;
            }
        }
        return DEFAULT_META;
    }

    /**
     * Translates a flat modern Minecraft {@code en_us.json} translation object into
     * 1.7.10 {@code key=value\n} {@code .lang} lines.
     */
    public static byte[] translateJsonToLang(byte[] jsonBytes) {
        if (jsonBytes == null || jsonBytes.length == 0) {
            return new byte[0];
        }
        String text = new String(jsonBytes, StandardCharsets.UTF_8);
        Map<String, String> entries = parseFlatJsonObject(text);
        if (entries.isEmpty()) {
            return new byte[0];
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (Map.Entry<String, String> e : entries.entrySet()) {
            String key17 = mapLangKey(e.getKey());
            String val = e.getValue().replace("\r", "").replace("\n", "\\n");
            sb.append(key17).append('=').append(val).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    public static String mapLangKey(String key) {
        if (key.startsWith("block.")) {
            return "tile." + key.substring(6) + ".name";
        }
        if (key.startsWith("item.") && !key.endsWith(".name")) {
            return key + ".name";
        }
        if (key.startsWith("entity.") && !key.endsWith(".name")) {
            return key + ".name";
        }
        if (key.startsWith("biome.") && !key.endsWith(".name")) {
            return key + ".name";
        }
        if (key.startsWith("effect.")) {
            return "potion." + key.substring(7);
        }
        return key;
    }

    static Map<String, String> parseFlatJsonObject(String s) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        int n = s.length();
        int[] pos = { skipWs(s, 0, n) };
        if (pos[0] >= n || s.charAt(pos[0]) != '{') {
            return out;
        }
        pos[0]++;
        while (pos[0] < n) {
            pos[0] = skipWs(s, pos[0], n);
            if (pos[0] >= n || s.charAt(pos[0]) == '}') {
                break;
            }
            if (s.charAt(pos[0]) != '"') {
                break;
            }
            String k = readJsonString(s, pos, n);
            if (k == null) {
                break;
            }
            pos[0] = skipWs(s, pos[0], n);
            if (pos[0] >= n || s.charAt(pos[0]) != ':') {
                break;
            }
            pos[0] = skipWs(s, pos[0] + 1, n);
            if (pos[0] >= n || s.charAt(pos[0]) != '"') {
                break;
            }
            String v = readJsonString(s, pos, n);
            if (v == null) {
                break;
            }
            if (!k.isEmpty()) {
                out.put(k, v);
            }
            pos[0] = skipWs(s, pos[0], n);
            if (pos[0] < n && s.charAt(pos[0]) == ',') {
                pos[0]++;
            }
        }
        return out;
    }

    private static int skipWs(String s, int i, int n) {
        while (i < n) {
            char c = s.charAt(i);
            if (c != ' ' && c != '\t' && c != '\r' && c != '\n') {
                break;
            }
            i++;
        }
        return i;
    }

    private static String readJsonString(String s, int[] pos, int n) {
        int i = pos[0] + 1;
        StringBuilder sb = new StringBuilder();
        while (i < n) {
            char c = s.charAt(i++);
            if (c == '"') {
                pos[0] = i;
                return sb.toString();
            }
            if (c == '\\') {
                if (i >= n) {
                    return null;
                }
                char esc = s.charAt(i++);
                switch (esc) {
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'u':
                        if (i + 4 > n) {
                            return null;
                        }
                        try {
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                        } catch (NumberFormatException e) {
                            return null;
                        }
                        break;
                    default:
                        sb.append(esc);
                        break;
                }
            } else {
                sb.append(c);
            }
        }
        return null;
    }

    /**
     * Injects (or refreshes) the {@code bra} ({@code IResourcePack}) proxy into the
     * mutable list passed to {@code SimpleReloadableResourceManager.a(List)}.
     */
    @SuppressWarnings("unchecked")
    public void injectInto(Object packListObj, ClassLoader loader) {
        if (!(packListObj instanceof List<?>) || loader == null) {
            return;
        }
        invalidate();
        Object proxy = buildResourcePackProxy(loader);
        if (proxy == null) {
            return;
        }
        try {
            List<Object> list = (List<Object>) packListObj;
            for (int i = list.size() - 1; i >= 0; i--) {
                Object existing = list.get(i);
                if (existing != null && PACK_NAME.equals(existing.toString())) {
                    list.remove(i);
                }
            }
            list.add(proxy);
        } catch (Throwable ignored) {
        }
    }

    public Object buildResourcePackProxy(final ClassLoader loader) {
        try {
            final Class<?> iPack = Class.forName("bra", true, loader);
            final Class<?> resLoc = Class.forName("bqx", true, loader);
            final Class<?> metaSer = Class.forName("brw", true, loader);
            final Class<?> absPack = Class.forName("bqn", true, loader);
            final Method mPath = resLoc.getMethod("a");
            final Method mDomain = resLoc.getMethod("b");
            final Method mReadMeta = absPack.getDeclaredMethod("a", metaSer, InputStream.class, String.class);
            mReadMeta.setAccessible(true);

            return Proxy.newProxyInstance(loader, new Class<?>[] { iPack }, new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method m, Object[] args) throws Throwable {
                    if (m.getDeclaringClass() == Object.class) {
                        return objMethod(proxy, m, args);
                    }
                    String name = m.getName();
                    int pc = args == null ? 0 : args.length;
                    if (pc == 1 && resLoc.isInstance(args[0])) {
                        String domain = (String) mDomain.invoke(args[0]);
                        String path = (String) mPath.invoke(args[0]);
                        if ("a".equals(name)) {
                            byte[] data = getResourceBytes(domain, path);
                            if (data == null) {
                                throw new FileNotFoundException(domain + ":" + path);
                            }
                            return new ByteArrayInputStream(data);
                        }
                        if ("b".equals(name)) {
                            return Boolean.valueOf(resourceExists(domain, path));
                        }
                    }
                    if (pc == 0) {
                        if ("c".equals(name)) {
                            return getResourceDomains();
                        }
                        if ("b".equals(name)) {
                            return PACK_NAME;
                        }
                        if ("a".equals(name)) {
                            return null;
                        }
                    }
                    if (pc == 2 && "a".equals(name) && metaSer.isInstance(args[0]) && args[1] instanceof String) {
                        try {
                            return mReadMeta.invoke(null, args[0], new ByteArrayInputStream(getPackMcmeta()), args[1]);
                        } catch (Throwable ignored) {
                            return null;
                        }
                    }
                    return null;
                }
            });
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object objMethod(Object p, Method m, Object[] a) {
        String n = m.getName();
        if ("toString".equals(n)) {
            return PACK_NAME;
        }
        if ("hashCode".equals(n)) {
            return Integer.valueOf(System.identityHashCode(p));
        }
        if ("equals".equals(n)) {
            return Boolean.valueOf(a != null && a.length == 1 && p == a[0]);
        }
        return null;
    }

    static boolean safeSeg(String s) {
        if (s == null || s.isEmpty() || ".".equals(s) || "..".equals(s)) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == 0 || ch == '/' || ch == '\\' || Character.isSurrogate(ch)) {
                return false;
            }
        }
        return true;
    }

    static boolean safeNs(String s) {
        return safeSeg(s) && s.indexOf(':') < 0;
    }

    static boolean safePath(String s) {
        if (s == null || s.isEmpty() || s.charAt(0) == '/' || s.charAt(s.length() - 1) == '/') {
            return false;
        }
        for (int i = 0, st = 0; i <= s.length(); i++) {
            if (i == s.length() || s.charAt(i) == '/') {
                int n = i - st;
                if (n == 0 || (n == 1 && s.charAt(st) == '.')
                        || (n == 2 && s.charAt(st) == '.' && s.charAt(st + 1) == '.')) {
                    return false;
                }
                st = i + 1;
            } else {
                char ch = s.charAt(i);
                if (ch == 0 || ch == '\\' || Character.isSurrogate(ch)) {
                    return false;
                }
            }
        }
        return true;
    }
}
