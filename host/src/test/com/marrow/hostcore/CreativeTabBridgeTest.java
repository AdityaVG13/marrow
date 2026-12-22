package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure Java 8 unit tests for {@link CreativeTabBridge}, verifying connection-sync epoch
 * invalidation ({@link CreativeTabBridge#markConnectionSynced()}) and explicit
 * {@code forceRefresh} behavior when zero new items are added.
 */
public final class CreativeTabBridgeTest {
    private static int passed;

    private CreativeTabBridgeTest() {}

    /** Runs all CreativeTabBridge tests and exits cleanly on success. */
    public static void main(String[] args) throws Exception {
        testRepeatRefreshAfterMarkConnectionSyncedAndForceRefresh();
        testEmptyAndNullInputs();
        System.out.println("[CreativeTabBridgeTest] PASS (" + passed + " checks)");
    }

    private static void testEmptyAndNullInputs() {
        HostDiagRing diag = new HostDiagRing();
        checkEq(0, CreativeTabBridge.populateCreativeTabs(HostAbi.MC_1_21_1, null, Collections.<Object>emptyList(), diag),
            "empty list returns 0");
        checkEq(0, CreativeTabBridge.populateCreativeTabs(HostAbi.MC_1_21_1, null, null, diag, null, true),
            "null list returns 0");
        long e1 = CreativeTabBridge.markConnectionSynced();
        long e2 = CreativeTabBridge.markConnectionSynced();
        check(e2 > e1, "markConnectionSynced advances monotonically");
    }

    private static void testRepeatRefreshAfterMarkConnectionSyncedAndForceRefresh() throws Exception {
        ProxyItemFactory.resetRuntimeStateForTest();
        try {
            ProxyItemFactory.registerItemDef(makeDef(0, "testmod:wrench", ItemDef88.ITEM_TOOL));
            ProxyItemFactory.registerItemDef(makeDef(1, "testmod:ingot", ItemDef88.ITEM_PLAIN));

            final FakeItem vanilla = new FakeItem("minecraft:chest", -1);
            FakeItem wrench = new FakeItem("testmod:wrench", 0);
            FakeItem ingot = new FakeItem("testmod:ingot", 1);

            FakeTab tabTools = new FakeTab(new FakeGenerator() {
                @Override
                public void generate(FakeParams p, FakeOutput out) {
                    out.emit(new FakeStack(vanilla), FakeVis.PARENT_AND_SEARCH_TABS);
                }
            });
            FakeTab tabIng = new FakeTab(new FakeGenerator() {
                @Override public void generate(FakeParams p, FakeOutput out) {}
            });
            FakeTab tabSearch = new FakeTab(new FakeGenerator() {
                @Override public void generate(FakeParams p, FakeOutput out) {}
            });

            FakeParams params = new FakeParams();
            tabTools.rebuild(params);
            tabSearch.items.add(new FakeStack(vanilla));

            FakeRegistry reg = new FakeRegistry("minecraft:creative_mode_tab");
            reg.put("minecraft:tools_and_utilities", tabTools);
            reg.put("minecraft:ingredients", tabIng);
            reg.put("minecraft:search", tabSearch);

            FakeBuiltIn.TABS = reg;
            FakeTabs.CACHED = params;
            FakeTabs.SEARCH = tabSearch;
            FakeConn conn = new FakeConn();
            FakeMinecraft mc = new FakeMinecraft();
            mc.conn = conn;
            FakeMinecraft.INSTANCE = mc;

            String base = "com/marrow/hostcore/CreativeTabBridgeTest$";
            SymbolTable syms = SymbolTable.parse(buildMvmap(
                HostAbi.MC_1_21_1,
                new String[][] {
                    { "net/minecraft/core/registries/BuiltInRegistries", base + "FakeBuiltIn" },
                    { "net/minecraft/core/Registry", base + "FakeRegistry" },
                    { "net/minecraft/resources/ResourceKey", base + "FakeResourceKey" },
                    { "net/minecraft/resources/ResourceLocation", base + "FakeId" },
                    { "net/minecraft/world/item/CreativeModeTabs", base + "FakeTabs" },
                    { "net/minecraft/world/item/Item", base + "FakeItem" },
                    { "net/minecraft/world/level/ItemLike", base + "FakeItemLike" },
                    { "net/minecraft/world/item/ItemStack", base + "FakeStack" },
                    { "net/minecraft/client/Minecraft", base + "FakeMinecraft" },
                    { "net/minecraft/client/multiplayer/ClientPacketListener", base + "FakeConn" }
                },
                new String[][] {
                    { "net/minecraft/world/item/ItemStack", "EMPTY", "EMPTY", "L" + base + "FakeStack;" }
                },
                new String[][] {
                    { "net/minecraft/resources/ResourceKey", "location", "()Lnet/minecraft/resources/ResourceLocation;",
                        "loc", "()L" + base + "FakeId;" },
                    { "net/minecraft/core/Registry", "getKey", "(Ljava/lang/Object;)Lnet/minecraft/resources/ResourceLocation;",
                        "keyOf", "(Ljava/lang/Object;)L" + base + "FakeId;" },
                    { "net/minecraft/world/item/Item", "getDefaultInstance", "()Lnet/minecraft/world/item/ItemStack;",
                        "defaultStack", "()L" + base + "FakeStack;" },
                    { "net/minecraft/world/item/ItemStack", "getItem", "()Lnet/minecraft/world/item/Item;",
                        "itemOf", "()L" + base + "FakeItem;" },
                    { "net/minecraft/world/item/ItemStack", "isEmpty", "()Z", "empty", "()Z" },
                    { "net/minecraft/client/Minecraft", "getInstance", "()Lnet/minecraft/client/Minecraft;",
                        "get", "()L" + base + "FakeMinecraft;" },
                    { "net/minecraft/client/Minecraft", "getConnection", "()Lnet/minecraft/client/multiplayer/ClientPacketListener;",
                        "connection", "()L" + base + "FakeConn;" }
                }
            ));
            ClassLoader cl = CreativeTabBridgeTest.class.getClassLoader();
            List<Object> items = Arrays.<Object>asList(wrench, ingot);
            HostDiagRing diag = new HostDiagRing();

            // 1. Initial population adds both items and refreshes search trees once.
            int added1 = CreativeTabBridge.populateCreativeTabs(HostAbi.MC_1_21_1, syms, items, diag, cl);
            checkEq(2, added1, "initial call adds 2 items");
            check(FakeTabs.CACHED == null, "initial call cleared CACHED_PARAMETERS");
            checkEq(1, conn.trees.tooltipUpdates, "initial tooltip refresh");
            checkEq(1, conn.trees.tagUpdates, "initial tag refresh");

            // 2. Repeat call with no new items and no sync bump skips refresh.
            FakeTabs.CACHED = params;
            int added2 = CreativeTabBridge.populateCreativeTabs(HostAbi.MC_1_21_1, syms, items, diag, cl);
            checkEq(0, added2, "repeat call adds 0 items");
            check(FakeTabs.CACHED == params, "repeat call without sync leaves CACHED_PARAMETERS intact");
            checkEq(1, conn.trees.tooltipUpdates, "repeat call skips tooltip refresh");
            checkEq(1, conn.trees.tagUpdates, "repeat call skips tag refresh");

            // 3. Reconnect clears search tab and calls markConnectionSynced(): repeat refreshes with 0 new items.
            FakeConn conn2 = new FakeConn();
            mc.conn = conn2;
            tabSearch.items.clear();
            tabSearch.searchItems.clear();
            tabSearch.items.add(new FakeStack(vanilla));
            FakeTabs.CACHED = params;
            CreativeTabBridge.markConnectionSynced();
            int added3 = CreativeTabBridge.populateCreativeTabs(HostAbi.MC_1_21_1, syms, items, diag, cl);
            checkEq(0, added3, "post-sync repeat still reports 0 newly added tab items");
            check(FakeTabs.CACHED == null, "post-sync repeat cleared CACHED_PARAMETERS");
            checkEq(3, tabSearch.items.size(), "post-sync repeat ensured search tab contains vanilla + 2 mod items");
            checkEq(1, conn2.trees.tooltipUpdates, "post-sync repeat refreshed tooltips on new connection");
            checkEq(1, conn2.trees.tagUpdates, "post-sync repeat refreshed tags on new connection");
            checkEq(3, conn2.trees.lastTagList.size(), "tag refresh indexed all 3 items");

            // 4. Subsequent repeat on the same epoch does not redundantly refresh.
            FakeTabs.CACHED = params;
            int added4 = CreativeTabBridge.populateCreativeTabs(HostAbi.MC_1_21_1, syms, items, diag, cl);
            checkEq(0, added4, "second repeat adds 0");
            check(FakeTabs.CACHED == params, "second repeat leaves CACHED_PARAMETERS intact");
            checkEq(1, conn2.trees.tooltipUpdates, "second repeat skipped tooltip refresh");
            checkEq(1, conn2.trees.tagUpdates, "second repeat skipped tag refresh");

            // 5. Explicit forceRefresh == true refreshes even without a new sync epoch.
            FakeTabs.CACHED = params;
            int added5 = CreativeTabBridge.populateCreativeTabs(HostAbi.MC_1_21_1, syms, items, diag, cl, true);
            checkEq(0, added5, "forceRefresh repeat adds 0");
            check(FakeTabs.CACHED == null, "forceRefresh cleared CACHED_PARAMETERS");
            checkEq(2, conn2.trees.tooltipUpdates, "forceRefresh incremented tooltip refresh");
            checkEq(2, conn2.trees.tagUpdates, "forceRefresh incremented tag refresh");
        } finally {
            FakeBuiltIn.TABS = null;
            FakeTabs.CACHED = null;
            FakeTabs.SEARCH = null;
            FakeMinecraft.INSTANCE = null;
            ProxyItemFactory.resetRuntimeStateForTest();
        }
    }

    private static ItemDef88 makeDef(int defId, String id, int category) {
        return new ItemDef88(
            defId, id, Xxh64.hash(id), 0, 0,
            64, 0, 0, ItemDef88.RARITY_COMMON, category,
            0, ItemDef88.ARMOR_NONE, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0f, 0, 0L, 0, 0, 0, 0
        );
    }

    public interface FakeItemLike {}

    public static class FakeItem implements FakeItemLike {
        public final String name;
        public final int marrowDefId;
        public FakeItem(String name, int defId) { this.name = name; this.marrowDefId = defId; }
        public FakeStack defaultStack() { return new FakeStack(this); }
    }

    public static final class FakeStack {
        public static final FakeStack EMPTY = new FakeStack(null);
        public final FakeItem item;
        public FakeStack(FakeItem item) { this.item = item; }
        public FakeItem itemOf() { return item; }
        public boolean empty() { return item == null; }
    }

    public static final class FakeId {
        public final String value;
        public FakeId(String value) { this.value = value; }
        @Override public String toString() { return value; }
    }

    public static final class FakeResourceKey {
        public final FakeId id;
        public FakeResourceKey(String id) { this.id = new FakeId(id); }
        public FakeId loc() { return id; }
    }

    public static final class FakeRegistry implements Iterable<FakeTab> {
        private final FakeResourceKey key;
        private final LinkedHashMap<String, FakeTab> entries = new LinkedHashMap<String, FakeTab>();
        private final IdentityHashMap<Object, FakeId> reverse = new IdentityHashMap<Object, FakeId>();
        public FakeRegistry(String key) { this.key = new FakeResourceKey(key); }
        public void put(String id, FakeTab tab) {
            entries.put(id, tab);
            reverse.put(tab, new FakeId(id));
        }
        public FakeResourceKey regKey() { return key; }
        public FakeId keyOf(Object value) { return reverse.get(value); }
        @Override public Iterator<FakeTab> iterator() { return entries.values().iterator(); }
    }

    public enum FakeVis { PARENT_AND_SEARCH_TABS, PARENT_TAB_ONLY, SEARCH_TAB_ONLY }
    public static final class FakeParams {}
    public interface FakeOutput { void emit(FakeStack stack, FakeVis vis); }
    public interface FakeGenerator { void generate(FakeParams params, FakeOutput output); }

    public static final class FakeTab {
        public Collection<FakeStack> items = new ArrayList<FakeStack>();
        public Set<FakeStack> searchItems = new LinkedHashSet<FakeStack>();
        private final FakeGenerator generator;
        public FakeTab(FakeGenerator generator) { this.generator = generator; }
        public void rebuild(FakeParams params) {
            final List<FakeStack> tc = new ArrayList<FakeStack>();
            final Set<FakeStack> sc = new LinkedHashSet<FakeStack>();
            generator.generate(params, new FakeOutput() {
                @Override
                public void emit(FakeStack stack, FakeVis vis) {
                    tc.add(stack);
                    if (vis != FakeVis.PARENT_TAB_ONLY) {
                        sc.add(stack);
                    }
                }
            });
            this.items = tc;
            this.searchItems = sc;
        }
    }

    public static final class FakeBuiltIn {
        public static FakeRegistry OTHER = new FakeRegistry("minecraft:sound_event");
        public static FakeRegistry TABS;
    }

    public static final class FakeTabs {
        public static FakeParams CACHED;
        public static FakeTab SEARCH;
    }

    public static final class FakeHolders {}

    public static final class FakeSearchTrees {
        public int tooltipUpdates;
        public int tagUpdates;
        public List<?> lastTagList;
        public void updateTags(List<FakeStack> list) { tagUpdates++; lastTagList = list; }
        public void updateTooltips(FakeHolders holders, List<FakeStack> list) { tooltipUpdates++; }
    }

    public static final class FakeConn {
        public final FakeHolders holders = new FakeHolders();
        public final FakeSearchTrees trees = new FakeSearchTrees();
        public FakeHolders holders() { return holders; }
    }

    public static final class FakeMinecraft {
        public static FakeMinecraft INSTANCE;
        public FakeConn conn;
        public static FakeMinecraft get() { return INSTANCE; }
        public FakeConn connection() { return conn; }
    }

    private static final class Rec {
        final long hash;
        final byte[] key, name, desc;
        final int flags;
        Rec(long hash, byte[] key, byte[] name, byte[] desc, int flags) {
            this.hash = hash; this.key = key; this.name = name; this.desc = desc; this.flags = flags;
        }
    }

    private static byte[] buildMvmap(int mcCode, String[][] classes, String[][] fields, String[][] methods) throws IOException {
        List<Rec> recs = new ArrayList<Rec>();
        for (String[] c : classes) {
            byte[] k = ("C\t" + c[0]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, c[1].getBytes(StandardCharsets.UTF_8), new byte[0], SymbolTable.KIND_CLASS));
        }
        for (String[] f : fields) {
            byte[] k = ("F\t" + f[0] + "\t" + f[1]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, f[2].getBytes(StandardCharsets.UTF_8),
                f[3].getBytes(StandardCharsets.UTF_8), SymbolTable.KIND_FIELD | SymbolTable.FLAG_STATIC));
        }
        for (String[] m : methods) {
            byte[] k = ("M\t" + m[0] + "\t" + m[1] + "\t" + m[2]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, m[3].getBytes(StandardCharsets.UTF_8),
                m[4].getBytes(StandardCharsets.UTF_8), SymbolTable.KIND_METHOD));
        }
        Collections.sort(recs, new Comparator<Rec>() {
            @Override
            public int compare(Rec a, Rec b) {
                int c = Long.compareUnsigned(a.hash, b.hash);
                if (c != 0) return c;
                int min = Math.min(a.key.length, b.key.length);
                for (int i = 0; i < min; i++) {
                    int d = (a.key[i] & 0xFF) - (b.key[i] & 0xFF);
                    if (d != 0) return d;
                }
                return Integer.compare(a.key.length, b.key.length);
            }
        });
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int n = recs.size();
        byte[] out = new byte[SymbolTable.HEADER_BYTES + n * SymbolTable.ENTRY_BYTES];
        System.arraycopy(new byte[] { 'M', 'V', 'M', 'A', 'P', 0, 0, 1 }, 0, out, 0, 8);
        Xxh64.putLe32(out, 8, mcCode);
        Xxh64.putLe32(out, 12, classes.length);
        Xxh64.putLe32(out, 16, fields.length);
        Xxh64.putLe32(out, 20, methods.length);
        for (int i = 0; i < n; i++) {
            Rec r = recs.get(i);
            int ko = pool.size(); pool.write(r.key);
            int no = pool.size(); pool.write(r.name);
            int dOff = pool.size(); pool.write(r.desc);
            int off = SymbolTable.HEADER_BYTES + i * SymbolTable.ENTRY_BYTES;
            HostCoreRuntime.putLe64(out, off, r.hash);
            Xxh64.putLe32(out, off + 8, ko);
            Xxh64.putLe32(out, off + 12, r.key.length);
            Xxh64.putLe32(out, off + 16, no);
            Xxh64.putLe32(out, off + 20, r.name.length);
            Xxh64.putLe32(out, off + 24, dOff);
            Xxh64.putLe32(out, off + 28, r.desc.length);
            Xxh64.putLe32(out, off + 32, r.flags);
        }
        byte[] poolBytes = pool.toByteArray();
        Xxh64.putLe32(out, 24, poolBytes.length);
        byte[] full = new byte[out.length + poolBytes.length + SymbolTable.CHECKSUM_BYTES];
        System.arraycopy(out, 0, full, 0, out.length);
        System.arraycopy(poolBytes, 0, full, out.length, poolBytes.length);
        System.arraycopy(Blake3.hash(full, 0, out.length + poolBytes.length), 0, full,
            out.length + poolBytes.length, SymbolTable.CHECKSUM_BYTES);
        return full;
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void checkEq(int expected, int actual, String msg) {
        if (expected != actual) throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        passed++;
    }
}