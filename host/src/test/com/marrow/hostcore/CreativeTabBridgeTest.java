package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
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
import java.util.Map;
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
        testReconnectWithExistingAndNewItemIncludesBothInSearch();
        testGeneratorPropagatesWrappedVirtualMachineError();
        testEmptyAndNullInputs();
        testKeybindGlfwToLwjgl2();
        testKeybindRegister1211AndCap();
        testKeybindRegister2612();
        testKeybindRegister1710();
        testKeybindMouseButtons1710();
        testKeybindDecodeMcnt();
        testKeybindFailClosedAndVmePropagation();
        testKeybindMapPreservationAndContextConflicts();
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

    private static SymbolTable buildModernCreativeSyms() throws IOException {
        String base = "com/marrow/hostcore/CreativeTabBridgeTest$";
        return SymbolTable.parse(buildMvmap(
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
    }

    private static boolean containsItem(Collection<?> stacks, FakeItem target) {
        if (stacks == null) {
            return false;
        }
        for (Object elem : stacks) {
            if (elem instanceof FakeStack && ((FakeStack) elem).item == target) {
                return true;
            }
        }
        return false;
    }

    private static void testReconnectWithExistingAndNewItemIncludesBothInSearch() throws Exception {
        ProxyItemFactory.resetRuntimeStateForTest();
        try {
            ProxyItemFactory.registerItemDef(makeDef(0, "testmod:wrench", ItemDef88.ITEM_TOOL));
            ProxyItemFactory.registerItemDef(makeDef(1, "testmod:ingot", ItemDef88.ITEM_PLAIN));
            ProxyItemFactory.registerItemDef(makeDef(2, "testmod:gear", ItemDef88.ITEM_PLAIN));
            ProxyItemFactory.registerItemDef(makeDef(3, "testmod:dust", ItemDef88.ITEM_PLAIN));

            final FakeItem vanilla = new FakeItem("minecraft:chest", -1);
            FakeItem wrench = new FakeItem("testmod:wrench", 0);
            FakeItem ingot = new FakeItem("testmod:ingot", 1);
            FakeItem gear = new FakeItem("testmod:gear", 2);
            FakeItem dust = new FakeItem("testmod:dust", 3);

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
            FakeMinecraft mc = new FakeMinecraft();
            mc.conn = new FakeConn();
            FakeMinecraft.INSTANCE = mc;

            SymbolTable syms = buildModernCreativeSyms();
            ClassLoader cl = CreativeTabBridgeTest.class.getClassLoader();
            HostDiagRing diag = new HostDiagRing();

            int added1 = CreativeTabBridge.populateCreativeTabs(
                HostAbi.MC_1_21_1, syms, Collections.<Object>singletonList(wrench), diag, cl);
            checkEq(1, added1, "initial populate adds wrench");

            // Reconnect resets search tab to vanilla while wrench remains in its category tab.
            FakeConn conn2 = new FakeConn();
            mc.conn = conn2;
            tabSearch.items.clear();
            tabSearch.searchItems.clear();
            tabSearch.items.add(new FakeStack(vanilla));
            FakeTabs.CACHED = params;
            CreativeTabBridge.markConnectionSynced();

            int added2 = CreativeTabBridge.populateCreativeTabs(
                HostAbi.MC_1_21_1, syms, Arrays.<Object>asList(wrench, ingot), diag, cl);
            checkEq(1, added2, "reconnect populate reports 1 newly added item");
            checkEq(3, tabSearch.items.size(), "reconnect search displayItems holds vanilla + existing + new");
            check(containsItem(tabSearch.items, vanilla), "reconnect search displayItems keeps vanilla");
            check(containsItem(tabSearch.items, wrench), "reconnect search displayItems keeps existing wrench");
            check(containsItem(tabSearch.items, ingot), "reconnect search displayItems adds new ingot");
            checkEq(2, tabSearch.searchItems.size(), "reconnect searchItems holds existing + new");
            check(containsItem(tabSearch.searchItems, wrench), "reconnect searchItems keeps existing wrench");
            check(containsItem(tabSearch.searchItems, ingot), "reconnect searchItems adds new ingot");
            checkEq(3, conn2.trees.lastTagList.size(), "reconnect search index contains all 3 items");
            check(containsItem(conn2.trees.lastTagList, wrench), "reconnect search index includes existing wrench");
            check(containsItem(conn2.trees.lastTagList, ingot), "reconnect search index includes new ingot");

            // Explicit forceRefresh with a mix of existing and new items also repopulates all resolved items.
            FakeConn conn3 = new FakeConn();
            mc.conn = conn3;
            tabSearch.items.clear();
            tabSearch.searchItems.clear();
            tabSearch.items.add(new FakeStack(vanilla));
            FakeTabs.CACHED = params;
            int added3 = CreativeTabBridge.populateCreativeTabs(
                HostAbi.MC_1_21_1, syms, Arrays.<Object>asList(wrench, ingot, gear), diag, cl, true);
            checkEq(1, added3, "forceRefresh populate reports 1 newly added item");
            checkEq(4, tabSearch.items.size(), "forceRefresh search displayItems holds vanilla + all 3 mod items");
            checkEq(3, tabSearch.searchItems.size(), "forceRefresh searchItems holds all 3 mod items");
            check(containsItem(tabSearch.items, wrench) && containsItem(tabSearch.items, ingot)
                && containsItem(tabSearch.items, gear), "forceRefresh search includes all resolved mod items");

            // Incremental add on the same sync epoch without refresh appends only newly added items.
            tabSearch.items.clear();
            tabSearch.searchItems.clear();
            tabSearch.items.add(new FakeStack(vanilla));
            int added4 = CreativeTabBridge.populateCreativeTabs(
                HostAbi.MC_1_21_1, syms, Arrays.<Object>asList(wrench, ingot, gear, dust), diag, cl, false);
            checkEq(1, added4, "incremental populate adds only dust");
            checkEq(2, tabSearch.items.size(), "incremental search append only adds new dust");
            check(containsItem(tabSearch.items, dust), "incremental search includes new dust");
        } finally {
            FakeBuiltIn.TABS = null;
            FakeTabs.CACHED = null;
            FakeTabs.SEARCH = null;
            FakeMinecraft.INSTANCE = null;
            ProxyItemFactory.resetRuntimeStateForTest();
        }
    }

    private static void testGeneratorPropagatesWrappedVirtualMachineError() throws Exception {
        ProxyItemFactory.resetRuntimeStateForTest();
        try {
            ProxyItemFactory.registerItemDef(makeDef(0, "testmod:wrench", ItemDef88.ITEM_TOOL));
            ProxyItemFactory.registerItemDef(makeDef(1, "testmod:hammer", ItemDef88.ITEM_TOOL));

            final FakeItem wrench = new FakeItem("testmod:wrench", 0);
            final FakeItem hammer = new FakeItem("testmod:hammer", 1);

            FakeTab tabTools = new FakeTab(new FakeGenerator() {
                @Override public void generate(FakeParams p, FakeOutput out) {}
            });
            FakeTab tabSearch = new FakeTab(new FakeGenerator() {
                @Override public void generate(FakeParams p, FakeOutput out) {}
            });

            FakeRegistry reg = new FakeRegistry("minecraft:creative_mode_tab");
            reg.put("minecraft:tools_and_utilities", tabTools);
            reg.put("minecraft:search", tabSearch);

            FakeBuiltIn.TABS = reg;
            FakeTabs.CACHED = null;
            FakeTabs.SEARCH = tabSearch;
            FakeMinecraft.INSTANCE = null;

            SymbolTable syms = buildModernCreativeSyms();
            ClassLoader cl = CreativeTabBridgeTest.class.getClassLoader();
            HostDiagRing diag = new HostDiagRing();

            int added = CreativeTabBridge.populateCreativeTabs(
                HostAbi.MC_1_21_1, syms, Arrays.<Object>asList(wrench, hammer), diag, cl);
            checkEq(2, added, "generator test populated 2 tool items");

            Field genField = FakeTab.class.getDeclaredField("generator");
            genField.setAccessible(true);
            FakeGenerator wrapped = (FakeGenerator) genField.get(tabTools);
            check(Proxy.isProxyClass(wrapped.getClass()), "tab generator wrapped in proxy");

            // Non-fatal RuntimeException wrapped by Method.invoke is logged and does not stop subsequent items.
            diag.clear();
            final boolean[] hammerSeenRuntime = new boolean[1];
            wrapped.generate(new FakeParams(), new FakeOutput() {
                @Override
                public void emit(FakeStack stack, FakeVis vis) {
                    if (stack.item == wrench) {
                        throw new IllegalStateException("non-fatal emit error");
                    }
                    if (stack.item == hammer) {
                        hammerSeenRuntime[0] = true;
                    }
                }
            });
            check(hammerSeenRuntime[0], "non-fatal emit error still emits subsequent items");
            checkEq(1, diag.size(), "non-fatal emit error logs one warning");

            // Fatal VirtualMachineError wrapped in InvocationTargetException must propagate unwrapped.
            diag.clear();
            final InternalError sentinel = new InternalError("simulated fatal output error");
            final boolean[] hammerSeenFatal = new boolean[1];
            InternalError caught = null;
            try {
                wrapped.generate(new FakeParams(), new FakeOutput() {
                    @Override
                    public void emit(FakeStack stack, FakeVis vis) {
                        if (stack.item == wrench) {
                            throw sentinel;
                        }
                        if (stack.item == hammer) {
                            hammerSeenFatal[0] = true;
                        }
                    }
                });
            } catch (InternalError e) {
                caught = e;
            }
            check(caught == sentinel, "wrapped InternalError propagates unwrapped");
            check(!hammerSeenFatal[0], "generator stops immediately on fatal VirtualMachineError");
            checkEq(0, diag.size(), "fatal VirtualMachineError is not logged and swallowed");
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

    // -----------------------------------------------------------------------
    // HostKeybindBridge tests
    // -----------------------------------------------------------------------

    private static void testKeybindGlfwToLwjgl2() {
        checkEq(0x1E, HostKeybindBridge.glfwToLwjgl2Key(65), "A -> 0x1E");
        checkEq(0x22, HostKeybindBridge.glfwToLwjgl2Key(71), "G -> 0x22");
        checkEq(0x2F, HostKeybindBridge.glfwToLwjgl2Key(86), "V -> 0x2F");
        checkEq(0x25, HostKeybindBridge.glfwToLwjgl2Key(75), "K -> 0x25");
        checkEq(0x2C, HostKeybindBridge.glfwToLwjgl2Key(90), "Z -> 0x2C");
        checkEq(0x0B, HostKeybindBridge.glfwToLwjgl2Key(48), "0 -> 0x0B");
        checkEq(0x02, HostKeybindBridge.glfwToLwjgl2Key(49), "1 -> 0x02");
        checkEq(0x0A, HostKeybindBridge.glfwToLwjgl2Key(57), "9 -> 0x0A");
        checkEq(0x3B, HostKeybindBridge.glfwToLwjgl2Key(290), "F1 -> 0x3B");
        checkEq(0x41, HostKeybindBridge.glfwToLwjgl2Key(296), "F7 -> 0x41");
        checkEq(0x43, HostKeybindBridge.glfwToLwjgl2Key(298), "F9 -> 0x43");
        checkEq(0x58, HostKeybindBridge.glfwToLwjgl2Key(301), "F12 -> 0x58");
        checkEq(0x0F, HostKeybindBridge.glfwToLwjgl2Key(258), "Tab -> 0x0F");
        checkEq(0x1C, HostKeybindBridge.glfwToLwjgl2Key(257), "Enter -> 0x1C");
        checkEq(0x01, HostKeybindBridge.glfwToLwjgl2Key(256), "Escape -> 0x01");
        checkEq(0x39, HostKeybindBridge.glfwToLwjgl2Key(32), "Space -> 0x39");
        checkEq(0x0E, HostKeybindBridge.glfwToLwjgl2Key(259), "Backspace -> 0x0E");
        checkEq(0x2B, HostKeybindBridge.glfwToLwjgl2Key(92), "Backslash -> 0x2B");
        checkEq(0xCB, HostKeybindBridge.glfwToLwjgl2Key(263), "Left -> 0xCB");
        checkEq(0xCD, HostKeybindBridge.glfwToLwjgl2Key(262), "Right -> 0xCD");
        checkEq(0xC8, HostKeybindBridge.glfwToLwjgl2Key(265), "Up -> 0xC8");
        checkEq(0xD0, HostKeybindBridge.glfwToLwjgl2Key(264), "Down -> 0xD0");
        checkEq(0x2A, HostKeybindBridge.glfwToLwjgl2Key(340), "LShift -> 0x2A");
        checkEq(0x36, HostKeybindBridge.glfwToLwjgl2Key(344), "RShift -> 0x36");
        checkEq(0x1D, HostKeybindBridge.glfwToLwjgl2Key(341), "LCtrl -> 0x1D");
        checkEq(0x9D, HostKeybindBridge.glfwToLwjgl2Key(345), "RCtrl -> 0x9D");
        checkEq(0x38, HostKeybindBridge.glfwToLwjgl2Key(342), "LAlt -> 0x38");
        checkEq(0xB8, HostKeybindBridge.glfwToLwjgl2Key(346), "RAlt -> 0xB8");
        checkEq(0xC9, HostKeybindBridge.glfwToLwjgl2Key(266), "PageUp -> 0xC9");
        checkEq(0xD1, HostKeybindBridge.glfwToLwjgl2Key(267), "PageDown -> 0xD1");
        checkEq(0xC7, HostKeybindBridge.glfwToLwjgl2Key(268), "Home -> 0xC7");
        checkEq(0xCF, HostKeybindBridge.glfwToLwjgl2Key(269), "End -> 0xCF");
        checkEq(0xD3, HostKeybindBridge.glfwToLwjgl2Key(261), "Delete -> 0xD3");

        checkEq(0, HostKeybindBridge.glfwToLwjgl2Key(0), "0 -> KEY_NONE");
        checkEq(0, HostKeybindBridge.glfwToLwjgl2Key(-1), "negative -> KEY_NONE");
        checkEq(0, HostKeybindBridge.glfwToLwjgl2Key(2), "mouse code 2 -> KEY_NONE");
        checkEq(0, HostKeybindBridge.glfwToLwjgl2Key(349), "unmapped 349 -> KEY_NONE");
        checkEq(0, HostKeybindBridge.glfwToLwjgl2Key(9999), "out-of-range -> KEY_NONE");

        checkEq(65, HostKeybindBridge.lwjgl2ToGlfwKey(0x1E), "LWJGL2 A -> GLFW 65");
        checkEq(301, HostKeybindBridge.lwjgl2ToGlfwKey(0x58), "LWJGL2 F12 -> GLFW 301");
        checkEq(0, HostKeybindBridge.lwjgl2ToGlfwKey(0), "LWJGL2 0 -> GLFW 0");
        checkEq(0, HostKeybindBridge.lwjgl2ToGlfwKey(-100), "LWJGL2 mouse -100 -> GLFW 0");
        checkEq(0, HostKeybindBridge.lwjgl2ToGlfwKey(999), "LWJGL2 out-of-range -> GLFW 0");
    }

    private static SymbolTable buildKeybindSyms21(boolean includeSortOrder, boolean includeInputType) throws IOException {
        String base = "com/marrow/hostcore/CreativeTabBridgeTest$";
        List<String[]> classes = new ArrayList<String[]>();
        classes.add(new String[] { "net/minecraft/client/Options", base + "FakeOptions21" });
        classes.add(new String[] { "net/minecraft/client/KeyMapping", base + "FakeKeyMapping21" });
        classes.add(new String[] { "com/mojang/blaze3d/platform/InputConstants$Key", base + "FakeInputKey21" });
        if (includeInputType) {
            classes.add(new String[] { "com/mojang/blaze3d/platform/InputConstants$Type", base + "FakeInputType21" });
        }

        List<String[]> fields = new ArrayList<String[]>();
        fields.add(new String[] { "net/minecraft/client/Options", "keyMappings", "W", "[L" + base + "FakeKeyMapping21;" });
        if (includeSortOrder) {
            fields.add(new String[] { "net/minecraft/client/KeyMapping", "CATEGORY_SORT_ORDER", "k", "Ljava/util/Map;" });
        }
        fields.add(new String[] { "net/minecraft/client/KeyMapping", "key", "o", "L" + base + "FakeInputKey21;" });
        if (includeInputType) {
            fields.add(new String[] { "com/mojang/blaze3d/platform/InputConstants$Type", "KEYSYM", "a", "L" + base + "FakeInputType21;" });
            fields.add(new String[] { "com/mojang/blaze3d/platform/InputConstants$Type", "MOUSE", "c", "L" + base + "FakeInputType21;" });
        }

        List<String[]> methods = new ArrayList<String[]>();
        methods.add(new String[] { "net/minecraft/client/KeyMapping", "getName", "()Ljava/lang/String;", "h", "()Ljava/lang/String;" });
        methods.add(new String[] { "net/minecraft/client/KeyMapping", "resetMapping", "()V", "d", "()V" });
        methods.add(new String[] { "com/mojang/blaze3d/platform/InputConstants$Key", "getValue", "()I", "b", "()I" });
        if (includeInputType) {
            methods.add(new String[] {
                "com/mojang/blaze3d/platform/InputConstants$Key", "getType",
                "()Lcom/mojang/blaze3d/platform/InputConstants$Type;",
                "a", "()L" + base + "FakeInputType21;"
            });
        }
        return SymbolTable.parse(buildMvmap(
            HostAbi.MC_1_21_1,
            classes.toArray(new String[0][]),
            fields.toArray(new String[0][]),
            methods.toArray(new String[0][])
        ));
    }

    private static void testKeybindRegister1211AndCap() throws Exception {
        FakeKeyMapping21.resetState();
        FakeKeyMapping21.k.put("key.categories.movement", Integer.valueOf(1));
        FakeKeyMapping21.k.put("key.categories.misc", Integer.valueOf(7));

        FakeKeyMapping21 vanilla = new FakeKeyMapping21("key.forward", 87, "key.categories.movement");
        FakeOptions21 opts = new FakeOptions21(new FakeKeyMapping21[] { vanilla });
        SymbolTable syms = buildKeybindSyms21(true, true);
        ClassLoader cl = CreativeTabBridgeTest.class.getClassLoader();
        HostDiagRing diag = new HostDiagRing();

        List<HostKeybindBridge.KeybindSpec> specs = Arrays.asList(
            new HostKeybindBridge.KeybindSpec("mc:forward", "key.forward", "key.categories.movement", 87, 0, 0),
            new HostKeybindBridge.KeybindSpec("refinedstorage:open_wireless_grid", "category.refinedstorage.key_bindings", 71, 0, 0),
            new HostKeybindBridge.KeybindSpec("refinedstorage:open_wireless_grid", "category.refinedstorage.key_bindings", 71, 0, 0),
            new HostKeybindBridge.KeybindSpec("jei:previous_page", "JEI", 0, 0, 1),
            new HostKeybindBridge.KeybindSpec("jei:clear_search_bar", "JEI", 2, 0, 1),
            new HostKeybindBridge.KeybindSpec("mekanism:mode", "constants.mekanism.mod_name", 78, 0, 0),
            null
        );

        int added = HostKeybindBridge.registerKeybinds(HostAbi.MC_1_21_1, opts, specs, syms, cl, diag);
        checkEq(4, added, "1.21.1 adds 4 unique keybinds (skips vanilla dup, inner dup, null)");
        checkEq(5, opts.W.length, "1.21.1 keyMappings length is 1 + 4");
        checkEq(1, FakeKeyMapping21.resetCalls, "1.21.1 resetMapping called once");
        checkEq(1, FakeKeyMapping21.k.get("key.categories.movement").intValue(), "1.21.1 preserves existing sort order");
        checkEq(7, FakeKeyMapping21.k.get("key.categories.misc").intValue(), "1.21.1 preserves misc sort order");
        checkEq(8, FakeKeyMapping21.k.get("category.refinedstorage.key_bindings").intValue(), "1.21.1 assigns sort order 8");
        checkEq(9, FakeKeyMapping21.k.get("JEI").intValue(), "1.21.1 assigns sort order 9");
        checkEq(10, FakeKeyMapping21.k.get("constants.mekanism.mod_name").intValue(), "1.21.1 assigns sort order 10");

        checkEq(71, opts.W[1].o.b(), "1.21.1 RS G keycode");
        checkEq(-1, opts.W[2].o.b(), "1.21.1 unbound 0 maps to -1 (InputConstants.UNKNOWN)");
        check(opts.W[3].o.a() == FakeInputType21.c, "1.21.1 MOUSE_2 binds with MOUSE type when mapped");
        checkEq(1, opts.W[3].o.b(), "1.21.1 MOUSE_2 maps to GLFW mouse button 1");

        checkEq(0, HostKeybindBridge.readCurrentKeyCode(HostAbi.MC_1_21_1, opts.W[2], syms), "1.21.1 readCurrentKeyCode unbound -> 0");
        checkEq(2, HostKeybindBridge.readCurrentKeyCode(HostAbi.MC_1_21_1, opts.W[3], syms), "1.21.1 readCurrentKeyCode mouse 1 -> 2");
        opts.W[1].rebind(new FakeInputKey21(FakeInputType21.a, 82));
        checkEq(82, HostKeybindBridge.readCurrentKeyCode(HostAbi.MC_1_21_1, opts.W[1], syms), "1.21.1 readCurrentKeyCode rebound R -> 82");

        int repeat = HostKeybindBridge.registerKeybinds(HostAbi.MC_1_21_1, opts, specs, syms, cl, diag);
        checkEq(0, repeat, "1.21.1 repeat registration adds 0");
        checkEq(1, FakeKeyMapping21.resetCalls, "1.21.1 repeat registration does not call resetMapping");

        // Without InputConstants$Type mapped, mouse code 2 falls back to unbound (-1).
        SymbolTable symsNoType = buildKeybindSyms21(true, false);
        int addedNoType = HostKeybindBridge.registerKeybinds(
            HostAbi.MC_1_21_1, opts,
            Collections.singletonList(new HostKeybindBridge.KeybindSpec("jei:alt_mouse", "JEI", 2, 0, 1)),
            symsNoType, cl, diag
        );
        checkEq(1, addedNoType, "1.21.1 without InputConstants$Type still registers");
        checkEq(-1, opts.W[5].o.b(), "1.21.1 without InputConstants$Type maps mouse code to -1");

        // MAX_KEYBINDS cap (512 total including existing entries).
        List<HostKeybindBridge.KeybindSpec> flood = new ArrayList<HostKeybindBridge.KeybindSpec>(600);
        for (int i = 0; i < 600; i++) {
            flood.add(new HostKeybindBridge.KeybindSpec("cap:k" + i, "category.cap.test", 65 + (i % 26), 0, 0));
        }
        int capped = HostKeybindBridge.registerKeybinds(HostAbi.MC_1_21_1, opts, flood, syms, cl, diag);
        checkEq(HostKeybindBridge.MAX_KEYBINDS - 6, capped, "1.21.1 caps added count at MAX_KEYBINDS - existing");
        checkEq(HostKeybindBridge.MAX_KEYBINDS, opts.W.length, "1.21.1 total array length equals MAX_KEYBINDS");
        int afterCap = HostKeybindBridge.registerKeybinds(
            HostAbi.MC_1_21_1, opts,
            Collections.singletonList(new HostKeybindBridge.KeybindSpec("cap:extra", "category.cap.test", 65, 0, 0)),
            syms, cl, diag
        );
        checkEq(0, afterCap, "1.21.1 adds 0 once MAX_KEYBINDS is reached");
    }

    private static SymbolTable buildKeybindSyms26(boolean includeCategory) throws IOException {
        String base = "com/marrow/hostcore/CreativeTabBridgeTest$";
        List<String[]> classes = new ArrayList<String[]>();
        classes.add(new String[] { "net/minecraft/client/Options", base + "FakeOptions26" });
        classes.add(new String[] { "net/minecraft/client/KeyMapping", base + "FakeKeyMapping26" });
        classes.add(new String[] { "net/minecraft/resources/Identifier", base + "FakeId26" });
        classes.add(new String[] { "com/mojang/blaze3d/platform/InputConstants$Key", base + "FakeInputKey21" });
        if (includeCategory) {
            classes.add(new String[] { "net/minecraft/client/KeyMapping$Category", base + "FakeCategory26" });
        }
        String[][] fields = new String[][] {
            { "net/minecraft/client/Options", "keyMappings", "keyMappings", "[L" + base + "FakeKeyMapping26;" },
            { "net/minecraft/client/KeyMapping", "key", "key", "L" + base + "FakeInputKey21;" },
            { "net/minecraft/client/KeyMapping$Category", "SORT_ORDER", "SORT_ORDER", "Ljava/util/List;" }
        };
        String[][] methods = new String[][] {
            { "net/minecraft/client/KeyMapping", "getName", "()Ljava/lang/String;", "getName", "()Ljava/lang/String;" },
            { "net/minecraft/client/KeyMapping", "getCategory", "()Lnet/minecraft/client/KeyMapping$Category;",
                "getCategory", "()L" + base + "FakeCategory26;" },
            { "net/minecraft/client/KeyMapping", "resetMapping", "()V", "resetMapping", "()V" },
            { "net/minecraft/resources/Identifier", "fromNamespaceAndPath",
                "(Ljava/lang/String;Ljava/lang/String;)Lnet/minecraft/resources/Identifier;",
                "fromNamespaceAndPath", "(Ljava/lang/String;Ljava/lang/String;)L" + base + "FakeId26;" },
            { "net/minecraft/client/KeyMapping$Category", "register",
                "(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/KeyMapping$Category;",
                "register", "(L" + base + "FakeId26;)L" + base + "FakeCategory26;" },
            { "net/minecraft/client/KeyMapping$Category", "id",
                "()Lnet/minecraft/resources/Identifier;",
                "id", "()L" + base + "FakeId26;" },
            { "com/mojang/blaze3d/platform/InputConstants$Key", "getValue", "()I", "b", "()I" }
        };
        return SymbolTable.parse(buildMvmap(HostAbi.MC_26_1_2, classes.toArray(new String[0][]), fields, methods));
    }

    private static void testKeybindRegister2612() throws Exception {
        FakeCategory26.resetState();
        FakeKeyMapping26.resetState();
        FakeCategory26 movement = FakeCategory26.register(FakeId26.fromNamespaceAndPath("minecraft", "movement"));
        FakeKeyMapping26 existing = new FakeKeyMapping26("key.jump", 32, movement);
        FakeOptions26 opts = new FakeOptions26(new FakeKeyMapping26[] { existing });
        SymbolTable syms = buildKeybindSyms26(true);
        ClassLoader cl = CreativeTabBridgeTest.class.getClassLoader();
        HostDiagRing diag = new HostDiagRing();

        List<HostKeybindBridge.KeybindSpec> specs = Arrays.asList(
            new HostKeybindBridge.KeybindSpec("mc:jump", "key.jump", "key.categories.movement", 32, 0, 0),
            new HostKeybindBridge.KeybindSpec("test:sprint2", "key.categories.movement", 74, 0, 0),
            new HostKeybindBridge.KeybindSpec("jei:show_recipes", "JEI", 82, 0, 1),
            new HostKeybindBridge.KeybindSpec("jei:show_uses", "JEI", 85, 0, 1),
            new HostKeybindBridge.KeybindSpec("refinedstorage:open_wireless_grid", "category.refinedstorage.key_bindings", 71, 0, 0),
            new HostKeybindBridge.KeybindSpec("mekanism:mode", "constants.mekanism.mod_name", 78, 0, 0)
        );
        int added = HostKeybindBridge.registerKeybinds(HostAbi.MC_26_1_2, opts, specs, syms, cl, diag);
        checkEq(5, added, "26.1.2 adds 5 unique keybinds");
        checkEq(6, opts.keyMappings.length, "26.1.2 keyMappings length is 1 + 5");
        checkEq(1, FakeKeyMapping26.resetCalls, "26.1.2 resetMapping called once");
        check(opts.keyMappings[1].category == movement, "26.1.2 reuses identical vanilla MOVEMENT instance");
        check(opts.keyMappings[2].category == opts.keyMappings[3].category, "26.1.2 shares Category instance across same mod");
        check("jei:jei".equals(opts.keyMappings[2].category.id.toString()), "26.1.2 sanitizes uppercase JEI -> jei:jei");
        check("refinedstorage:key_bindings".equals(opts.keyMappings[4].category.id.toString()),
            "26.1.2 maps category.refinedstorage.key_bindings -> refinedstorage:key_bindings");
        check("mekanism:constants.mekanism.mod_name".equals(opts.keyMappings[5].category.id.toString()),
            "26.1.2 maps constants.mekanism.mod_name with spec namespace");

        // Second call adding another JEI keybind reuses existing SORT_ORDER entry without throwing.
        FakeCategory26 jeiCat = opts.keyMappings[2].category;
        int added2 = HostKeybindBridge.registerKeybinds(
            HostAbi.MC_26_1_2, opts,
            Collections.singletonList(new HostKeybindBridge.KeybindSpec("jei:toggle_bookmark", "JEI", 65, 0, 1)),
            syms, cl, diag
        );
        checkEq(1, added2, "26.1.2 second call adds 1");
        check(opts.keyMappings[6].category == jeiCat, "26.1.2 second call reuses existing Category instance");

        opts.keyMappings[2].key = new FakeInputKey21(FakeInputType21.a, 84);
        checkEq(84, HostKeybindBridge.readCurrentKeyCode(HostAbi.MC_26_1_2, opts.keyMappings[2], syms),
            "26.1.2 readCurrentKeyCode rebound T -> 84");
    }

    private static SymbolTable buildKeybindSyms17(boolean includeReset) throws IOException {
        String base = "com/marrow/hostcore/CreativeTabBridgeTest$";
        String[][] classes = new String[][] {
            { "net/minecraft/client/settings/GameSettings", base + "FakeSettings17" },
            { "net/minecraft/client/settings/KeyBinding", base + "FakeKeyBinding17" }
        };
        String[][] fields = new String[][] {
            { "net/minecraft/client/settings/GameSettings", "keyBindings", "as", "[L" + base + "FakeKeyBinding17;" }
        };
        List<String[]> methods = new ArrayList<String[]>();
        methods.add(new String[] { "net/minecraft/client/settings/KeyBinding", "getKeyDescription", "()Ljava/lang/String;", "g", "()Ljava/lang/String;" });
        methods.add(new String[] { "net/minecraft/client/settings/KeyBinding", "getKeyCode", "()I", "i", "()I" });
        if (includeReset) {
            methods.add(new String[] { "net/minecraft/client/settings/KeyBinding", "resetKeyBindingArrayAndHash", "()V", "b", "()V" });
        }
        return SymbolTable.parse(buildMvmap(HostAbi.MC_1_7_10, classes, fields, methods.toArray(new String[0][])));
    }

    private static void testKeybindRegister1710() throws Exception {
        FakeKeyBinding17.resetState();
        FakeKeyBinding17 existing = new FakeKeyBinding17("key.inventory", 0x12, "key.categories.inventory");
        FakeSettings17 settings = new FakeSettings17(new FakeKeyBinding17[] { existing });
        SymbolTable syms = buildKeybindSyms17(true);
        ClassLoader cl = CreativeTabBridgeTest.class.getClassLoader();
        HostDiagRing diag = new HostDiagRing();

        List<HostKeybindBridge.KeybindSpec> specs = Arrays.asList(
            new HostKeybindBridge.KeybindSpec("mc:inv", "key.inventory", "key.categories.inventory", 69, 0, 0),
            new HostKeybindBridge.KeybindSpec("rs:grid", "category.refinedstorage.key_bindings", 71, 0, 0),
            new HostKeybindBridge.KeybindSpec("rs:search", "category.refinedstorage.key_bindings", 258, 0, 1),
            new HostKeybindBridge.KeybindSpec("jei:light", "JEI", 296, 0, 0),
            new HostKeybindBridge.KeybindSpec("jei:none", "JEI", 0, 0, 1)
        );
        int added = HostKeybindBridge.registerKeybinds(HostAbi.MC_1_7_10, settings, specs, syms, cl, diag);
        checkEq(4, added, "1.7.10 adds 4 unique keybinds");
        checkEq(5, settings.as.length, "1.7.10 keyBindings length is 1 + 4");
        checkEq(1, FakeKeyBinding17.resetCalls, "1.7.10 resetKeyBindingArrayAndHash called once");
        checkEq(0x22, settings.as[1].i(), "1.7.10 G -> LWJGL2 0x22");
        checkEq(0x0F, settings.as[2].i(), "1.7.10 Tab -> LWJGL2 0x0F");
        checkEq(0x41, settings.as[3].i(), "1.7.10 F7 -> LWJGL2 0x41");
        checkEq(0, settings.as[4].i(), "1.7.10 unbound -> LWJGL2 0");

        settings.as[1].code = 0x1E; // A
        checkEq(65, HostKeybindBridge.readCurrentKeyCode(HostAbi.MC_1_7_10, settings.as[1], syms),
            "1.7.10 readCurrentKeyCode rebound LWJGL2 A -> GLFW 65");
        checkEq(0, HostKeybindBridge.readCurrentKeyCode(HostAbi.MC_1_7_10, settings.as[4], syms),
            "1.7.10 readCurrentKeyCode unbound -> 0");
    }

    private static void testKeybindMouseButtons1710() throws Exception {
        FakeKeyBinding17.resetState();
        FakeSettings17 settings = new FakeSettings17(new FakeKeyBinding17[0]);
        SymbolTable syms = buildKeybindSyms17(true);
        ClassLoader cl = CreativeTabBridgeTest.class.getClassLoader();
        HostDiagRing diag = new HostDiagRing();

        List<HostKeybindBridge.KeybindSpec> specs = new ArrayList<HostKeybindBridge.KeybindSpec>();
        for (int button = 1; button <= 8; button++) {
            specs.add(new HostKeybindBridge.KeybindSpec("jei:mouse_" + button, "JEI", button, 0, 1));
        }
        specs.add(new HostKeybindBridge.KeybindSpec("jei:mouse_0", "JEI", 0, 0, 1));
        specs.add(new HostKeybindBridge.KeybindSpec("jei:mouse_9", "JEI", 9, 0, 1));
        specs.add(new HostKeybindBridge.KeybindSpec("jei:mouse_neg1", "JEI", -1, 0, 1));
        specs.add(new HostKeybindBridge.KeybindSpec("jei:mouse_neg100", "JEI", -100, 0, 1));

        int added = HostKeybindBridge.registerKeybinds(HostAbi.MC_1_7_10, settings, specs, syms, cl, diag);
        checkEq(12, added, "1.7.10 registers all 8 mouse buttons plus 4 boundary specs");
        checkEq(12, settings.as.length, "1.7.10 keyBindings length is 12");
        checkEq(1, FakeKeyBinding17.resetCalls, "1.7.10 resetKeyBindingArrayAndHash called once for mouse specs");

        for (int button = 1; button <= 8; button++) {
            int expectedLwjgl = button - 101;
            checkEq(expectedLwjgl, settings.as[button - 1].i(),
                "1.7.10 mouse button " + button + " -> LWJGL2 " + expectedLwjgl);
            checkEq(button, HostKeybindBridge.readCurrentKeyCode(HostAbi.MC_1_7_10, settings.as[button - 1], syms),
                "1.7.10 readCurrentKeyCode LWJGL2 " + expectedLwjgl + " -> mouse button " + button);
            checkEq(0, HostKeybindBridge.glfwToLwjgl2Key(button),
                "glfwToLwjgl2Key stays keyboard-only for mouse button " + button);
            checkEq(0, HostKeybindBridge.lwjgl2ToGlfwKey(expectedLwjgl),
                "lwjgl2ToGlfwKey stays keyboard-only for LWJGL2 " + expectedLwjgl);
        }

        checkEq(0, settings.as[8].i(), "1.7.10 code 0 registers as unbound 0");
        checkEq(0, settings.as[9].i(), "1.7.10 code 9 registers as unbound 0");
        checkEq(0, settings.as[10].i(), "1.7.10 code -1 registers as unbound 0");
        checkEq(0, settings.as[11].i(), "1.7.10 code -100 registers as unbound 0");

        FakeKeyBinding17 probe = new FakeKeyBinding17("key.jei.probe", 0, "JEI");
        int[] invalidCodes = new int[] { 0, -101, -92, -1, Integer.MIN_VALUE };
        for (int i = 0; i < invalidCodes.length; i++) {
            probe.code = invalidCodes[i];
            checkEq(0, HostKeybindBridge.readCurrentKeyCode(HostAbi.MC_1_7_10, probe, syms),
                "1.7.10 readCurrentKeyCode " + invalidCodes[i] + " -> 0");
        }
        probe.code = -99;
        checkEq(2, HostKeybindBridge.readCurrentKeyCode(HostAbi.MC_1_7_10, probe, syms),
            "1.7.10 readCurrentKeyCode rebound right-click -99 -> 2");
        probe.code = 0x1E;
        checkEq(65, HostKeybindBridge.readCurrentKeyCode(HostAbi.MC_1_7_10, probe, syms),
            "1.7.10 readCurrentKeyCode rebound keyboard A -> 65");
    }

    private static void testKeybindDecodeMcnt() {
        byte[] id0 = "jei:show_recipes".getBytes(StandardCharsets.UTF_8);
        byte[] cat0 = "JEI".getBytes(StandardCharsets.UTF_8);
        byte[] id1 = "mekanism:description".getBytes(StandardCharsets.UTF_8);
        byte[] cat1 = "constants.mekanism.mod_name".getBytes(StandardCharsets.UTF_8);
        int tblOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int tblLen = 2 * HostKeybindBridge.STRIDE_KEYBIND;
        int poolOff = tblOff + tblLen;
        int poolLen = id0.length + cat0.length + id1.length + cat1.length;
        int total = poolOff + poolLen;
        byte[] raw = new byte[total];
        Xxh64.putLe32(raw, 0, ItemDef88.MCNT_MAGIC);
        Xxh64.putLe32(raw, 4, ItemDef88.MCNT_VERSION);
        Xxh64.putLe32(raw, 12, ItemDef88.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(raw, 16, total);
        Xxh64.putLe32(raw, 24, poolOff);
        Xxh64.putLe32(raw, 28, poolLen);
        int dirBase = ItemDef88.MCNT_HEADER_BYTES + HostKeybindBridge.TBL_KEYBIND * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(raw, dirBase, tblOff);
        Xxh64.putLe32(raw, dirBase + 4, 2);
        Xxh64.putLe32(raw, dirBase + 8, HostKeybindBridge.STRIDE_KEYBIND);

        int p = 0;
        System.arraycopy(id0, 0, raw, poolOff + p, id0.length); int id0Off = p; p += id0.length;
        System.arraycopy(cat0, 0, raw, poolOff + p, cat0.length); int cat0Off = p; p += cat0.length;
        System.arraycopy(id1, 0, raw, poolOff + p, id1.length); int id1Off = p; p += id1.length;
        System.arraycopy(cat1, 0, raw, poolOff + p, cat1.length); int cat1Off = p;

        HostCoreRuntime.putLe64(raw, tblOff, Xxh64.hash("jei:show_recipes"));
        Xxh64.putLe32(raw, tblOff + 8, id0Off);
        Xxh64.putLe32(raw, tblOff + 12, id0.length);
        Xxh64.putLe32(raw, tblOff + 16, cat0Off);
        Xxh64.putLe32(raw, tblOff + 20, cat0.length);
        raw[tblOff + 24] = 82; raw[tblOff + 25] = 0;
        raw[tblOff + 26] = 0; raw[tblOff + 27] = 0;
        raw[tblOff + 28] = 1;

        int r1 = tblOff + HostKeybindBridge.STRIDE_KEYBIND;
        HostCoreRuntime.putLe64(raw, r1, Xxh64.hash("mekanism:description"));
        Xxh64.putLe32(raw, r1 + 8, id1Off);
        Xxh64.putLe32(raw, r1 + 12, id1.length);
        Xxh64.putLe32(raw, r1 + 16, cat1Off);
        Xxh64.putLe32(raw, r1 + 20, cat1.length);
        raw[r1 + 24] = 78; raw[r1 + 25] = 0;
        raw[r1 + 26] = 1; raw[r1 + 27] = 0;
        raw[r1 + 28] = 1;

        List<HostKeybindBridge.KeybindSpec> decoded = HostKeybindBridge.decodeTableFromMcnt(raw);
        checkEq(2, decoded.size(), "MCNT decodes 2 keybinds");
        check("jei:show_recipes".equals(decoded.get(0).id), "MCNT row 0 id");
        check("key.jei.show_recipes".equals(decoded.get(0).translationKey), "MCNT row 0 translationKey");
        check("JEI".equals(decoded.get(0).category), "MCNT row 0 category");
        checkEq(82, decoded.get(0).glfwKey, "MCNT row 0 glfwKey");
        checkEq(1, decoded.get(0).context, "MCNT row 0 context");
        check("mekanism:description".equals(decoded.get(1).id), "MCNT row 1 id");
        checkEq(1, decoded.get(1).mods, "MCNT row 1 mod_mask");

        boolean threw = false;
        try {
            HostKeybindBridge.decodeTableFromMcnt(new byte[16]);
        } catch (IllegalArgumentException expected) {
            threw = true;
        }
        check(threw, "MCNT truncated header throws IllegalArgumentException");
    }

    private static void testKeybindFailClosedAndVmePropagation() throws Exception {
        ClassLoader cl = CreativeTabBridgeTest.class.getClassLoader();
        HostDiagRing diag = new HostDiagRing();
        List<HostKeybindBridge.KeybindSpec> one = Collections.singletonList(
            new HostKeybindBridge.KeybindSpec("mod:a", "category.mod.a", 65, 0, 0)
        );
        SymbolTable empty21 = SymbolTable.parse(buildMvmap(HostAbi.MC_1_21_1, new String[0][], new String[0][], new String[0][]));
        checkEq(0, HostKeybindBridge.registerKeybinds(HostAbi.MC_1_21_1, null, one, empty21, cl, diag), "null options -> 0");
        checkEq(0, HostKeybindBridge.registerKeybinds(HostAbi.MC_1_21_1, new Object(), null, empty21, cl, diag), "null specs -> 0");
        checkEq(0, HostKeybindBridge.registerKeybinds(HostAbi.MC_1_21_1, new Object(),
            Collections.<HostKeybindBridge.KeybindSpec>emptyList(), empty21, cl, diag), "empty specs -> 0");
        checkEq(0, HostKeybindBridge.registerKeybinds(HostAbi.MC_1_21_1, new Object(), one, null, cl, diag), "null symbols -> 0");
        checkEq(0, HostKeybindBridge.registerKeybinds(99999, new Object(), one, empty21, cl, diag), "unsupported mcVersion -> 0");
        checkEq(0, HostKeybindBridge.readCurrentKeyCode(HostAbi.MC_1_21_1, null, empty21), "readCurrentKeyCode null -> 0");
        checkEq(0, HostKeybindBridge.readCurrentKeyCode(HostAbi.MC_1_21_1, new Object(), empty21), "readCurrentKeyCode missing syms -> 0");

        // 1.21.1 missing CATEGORY_SORT_ORDER fails closed without calling resetMapping.
        FakeKeyMapping21.resetState();
        FakeOptions21 opts21 = new FakeOptions21(new FakeKeyMapping21[0]);
        SymbolTable missingSort21 = buildKeybindSyms21(false, false);
        checkEq(0, HostKeybindBridge.registerKeybinds(HostAbi.MC_1_21_1, opts21, one, missingSort21, cl, diag),
            "1.21.1 missing CATEGORY_SORT_ORDER -> 0");
        checkEq(0, opts21.W.length, "1.21.1 missing symbol leaves array untouched");
        checkEq(0, FakeKeyMapping21.resetCalls, "1.21.1 missing symbol does not call resetMapping");

        // 1.7.10 missing resetKeyBindingArrayAndHash fails closed without mutating array.
        FakeKeyBinding17.resetState();
        FakeSettings17 settings17 = new FakeSettings17(new FakeKeyBinding17[0]);
        SymbolTable missingReset17 = buildKeybindSyms17(false);
        checkEq(0, HostKeybindBridge.registerKeybinds(HostAbi.MC_1_7_10, settings17, one, missingReset17, cl, diag),
            "1.7.10 missing resetKeyBindingArrayAndHash -> 0");
        checkEq(0, settings17.as.length, "1.7.10 missing symbol leaves array untouched");

        // 26.1.2 missing Category class fails closed without mutating array.
        FakeKeyMapping26.resetState();
        FakeOptions26 opts26 = new FakeOptions26(new FakeKeyMapping26[0]);
        SymbolTable missingCat26 = buildKeybindSyms26(false);
        checkEq(0, HostKeybindBridge.registerKeybinds(HostAbi.MC_26_1_2, opts26, one, missingCat26, cl, diag),
            "26.1.2 missing Category class -> 0");
        checkEq(0, opts26.keyMappings.length, "26.1.2 missing Category leaves array untouched");

        // VirtualMachineError propagation from getName(), constructor, resetMapping(), and getKeyCode().
        SymbolTable syms21 = buildKeybindSyms21(true, false);
        try {
            FakeKeyMapping21.resetState();
            FakeKeyMapping21.throwOnGetName = new InternalError("vme-name");
            FakeOptions21 o = new FakeOptions21(new FakeKeyMapping21[] { new FakeKeyMapping21("key.x", 88, "c") });
            boolean caught = false;
            try {
                HostKeybindBridge.registerKeybinds(HostAbi.MC_1_21_1, o, one, syms21, cl, diag);
            } catch (InternalError e) {
                caught = "vme-name".equals(e.getMessage());
            }
            check(caught, "VME from getName propagates");

            FakeKeyMapping21.resetState();
            FakeKeyMapping21.throwOnCtor = new InternalError("vme-ctor");
            caught = false;
            try {
                HostKeybindBridge.registerKeybinds(HostAbi.MC_1_21_1, new FakeOptions21(new FakeKeyMapping21[0]), one, syms21, cl, diag);
            } catch (InternalError e) {
                caught = "vme-ctor".equals(e.getMessage());
            }
            check(caught, "VME from constructor propagates");

            FakeKeyMapping21.resetState();
            FakeKeyMapping21.throwOnReset = new InternalError("vme-reset");
            caught = false;
            try {
                HostKeybindBridge.registerKeybinds(HostAbi.MC_1_21_1, new FakeOptions21(new FakeKeyMapping21[0]), one, syms21, cl, diag);
            } catch (InternalError e) {
                caught = "vme-reset".equals(e.getMessage());
            }
            check(caught, "VME from resetMapping propagates");
        } finally {
            FakeKeyMapping21.resetState();
        }

        SymbolTable syms17 = buildKeybindSyms17(true);
        try {
            FakeKeyBinding17.resetState();
            FakeKeyBinding17.throwOnGetCode = new InternalError("vme-code");
            boolean caught = false;
            try {
                HostKeybindBridge.readCurrentKeyCode(HostAbi.MC_1_7_10, new FakeKeyBinding17("k", 0x1E, "c"), syms17, diag);
            } catch (InternalError e) {
                caught = "vme-code".equals(e.getMessage());
            }
            check(caught, "VME from 1.7.10 getKeyCode propagates");
        } finally {
            FakeKeyBinding17.resetState();
        }
    }

    public enum FakeInputType21 { a, b, c }

    public static final class FakeInputKey21 {
        private final FakeInputType21 type;
        private final int value;
        public FakeInputKey21(FakeInputType21 type, int value) { this.type = type; this.value = value; }
        public FakeInputType21 a() { return type; }
        public int b() { return value; }
    }

    public static final class FakeKeyMapping21 {
        private static final LinkedHashMap<String, Integer> k = new LinkedHashMap<String, Integer>();
        static int resetCalls;
        static VirtualMachineError throwOnGetName;
        static VirtualMachineError throwOnCtor;
        static VirtualMachineError throwOnReset;

        private final String l;
        public FakeInputKey21 o;

        public FakeKeyMapping21(String name, int keyCode, String category) {
            this(name, FakeInputType21.a, keyCode, category);
        }

        public FakeKeyMapping21(String name, FakeInputType21 type, int keyCode, String category) {
            if (throwOnCtor != null) {
                throw throwOnCtor;
            }
            this.l = name;
            this.o = new FakeInputKey21(type, keyCode);
        }

        public String h() {
            if (throwOnGetName != null) {
                throw throwOnGetName;
            }
            return l;
        }

        public void rebind(FakeInputKey21 next) { this.o = next; }

        public static void d() {
            resetCalls++;
            if (throwOnReset != null) {
                throw throwOnReset;
            }
        }

        static void resetState() {
            k.clear();
            resetCalls = 0;
            throwOnGetName = null;
            throwOnCtor = null;
            throwOnReset = null;
        }
    }

    public static final class FakeOptions21 {
        public final FakeKeyMapping21[] W;
        public FakeOptions21(FakeKeyMapping21[] initial) { this.W = initial; }
    }

    public static final class FakeId26 {
        private final String ns;
        private final String path;
        private FakeId26(String ns, String path) { this.ns = ns; this.path = path; }
        public static FakeId26 fromNamespaceAndPath(String ns, String path) {
            for (int i = 0; i < ns.length(); i++) {
                char c = ns.charAt(i);
                if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '.' || c == '-')) {
                    throw new IllegalArgumentException("bad ns: " + ns);
                }
            }
            for (int i = 0; i < path.length(); i++) {
                char c = path.charAt(i);
                if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '/' || c == '.' || c == '_' || c == '-')) {
                    throw new IllegalArgumentException("bad path: " + path);
                }
            }
            return new FakeId26(ns, path);
        }
        @Override public String toString() { return ns + ":" + path; }
        @Override public boolean equals(Object o) { return o instanceof FakeId26 && toString().equals(o.toString()); }
        @Override public int hashCode() { return toString().hashCode(); }
    }

    public static final class FakeCategory26 {
        private static final List<FakeCategory26> SORT_ORDER = new ArrayList<FakeCategory26>();
        public final FakeId26 id;
        public FakeCategory26(FakeId26 id) { this.id = id; }
        public FakeId26 id() { return id; }
        public static FakeCategory26 register(FakeId26 id) {
            FakeCategory26 c = new FakeCategory26(id);
            if (SORT_ORDER.contains(c)) {
                throw new IllegalArgumentException("Category '" + id + "' is already registered.");
            }
            SORT_ORDER.add(c);
            return c;
        }
        static void resetState() { SORT_ORDER.clear(); }
        @Override public boolean equals(Object o) { return o instanceof FakeCategory26 && id.equals(((FakeCategory26) o).id); }
        @Override public int hashCode() { return id.hashCode(); }
    }

    public static final class FakeKeyMapping26 {
        static int resetCalls;
        private final String name;
        public final FakeCategory26 category;
        protected FakeInputKey21 key;
        public FakeKeyMapping26(String name, int keyCode, FakeCategory26 category) {
            this.name = name;
            this.category = category;
            this.key = new FakeInputKey21(FakeInputType21.a, keyCode);
        }
        public String getName() { return name; }
        public FakeCategory26 getCategory() { return category; }
        public static void resetMapping() { resetCalls++; }
        static void resetState() { resetCalls = 0; }
    }

    public static final class FakeOptions26 {
        public final FakeKeyMapping26[] keyMappings;
        public FakeOptions26(FakeKeyMapping26[] initial) { this.keyMappings = initial; }
    }

    public static final class FakeKeyBinding17 {
        static int resetCalls;
        static VirtualMachineError throwOnGetCode;
        private final String desc;
        public int code;
        public FakeKeyBinding17(String desc, int code, String category) {
            this.desc = desc;
            this.code = code;
        }
        public String g() { return desc; }
        public int i() {
            if (throwOnGetCode != null) {
                throw throwOnGetCode;
            }
            return code;
        }
        public static void b() { resetCalls++; }
        static void resetState() { resetCalls = 0; throwOnGetCode = null; }
    }

    public static final class FakeSettings17 {
        public FakeKeyBinding17[] as;
        public FakeSettings17(FakeKeyBinding17[] initial) { this.as = initial; }
    }

    private static void testKeybindMapPreservationAndContextConflicts() throws Exception {
        HostKeybindBridge.resetTrackingForTest();
        try {
            ClassLoader cl = CreativeTabBridgeTest.class.getClassLoader();
            HostDiagRing diag = new HostDiagRing();
            String base = "com/marrow/hostcore/CreativeTabBridgeTest$";

            // 1. 1.21.1: 1-to-1 KeyMapping.MAP preserves vanilla entries across registerKeybinds & resetMapping.
            FakeKmMap21.resetState();
            FakeKmMap21.k.put("key.categories.movement", Integer.valueOf(1));
            FakeKmMap21.k.put("key.categories.gameplay", Integer.valueOf(2));
            FakeKmMap21.k.put("key.categories.misc", Integer.valueOf(7));

            FakeKmMap21 vLeft = new FakeKmMap21("key.left", 65, "key.categories.movement");
            FakeKmMap21 vAttack = new FakeKmMap21("key.attack", FakeInputType21.c, 0, "key.categories.gameplay");
            FakeKmMap21 vUse = new FakeKmMap21("key.use", FakeInputType21.c, 1, "key.categories.gameplay");
            FakeKmMap21 vPick = new FakeKmMap21("key.pickItem", FakeInputType21.c, 2, "key.categories.gameplay");
            FakeKmMap21 vSneak = new FakeKmMap21("key.sneak", 340, "key.categories.movement");
            FakeKmMap21 vSwap = new FakeKmMap21("key.swapOffhand", 70, "key.categories.gameplay");
            FakeKmMap21 vCustomR = new FakeKmMap21("key.vanilla.r", 82, "key.categories.misc");
            FakeKmMap21 vOtherR = new FakeKmMap21("key.vanilla.r2", 82, "key.categories.misc");
            FakeKmMap21 vScreenshot = new FakeKmMap21("key.screenshot", 291, "key.categories.misc");

            FakeOptsMap21 opts21 = new FakeOptsMap21(new FakeKmMap21[] {
                vLeft, vAttack, vUse, vPick, vSneak, vSwap, vCustomR, vOtherR, vScreenshot
            });
            SymbolTable syms21 = SymbolTable.parse(buildMvmap(
                HostAbi.MC_1_21_1,
                new String[][] {
                    { "net/minecraft/client/Options", base + "FakeOptsMap21" },
                    { "net/minecraft/client/KeyMapping", base + "FakeKmMap21" },
                    { "com/mojang/blaze3d/platform/InputConstants$Key", base + "FakeInputKeyEq" },
                    { "com/mojang/blaze3d/platform/InputConstants$Type", base + "FakeInputType21" }
                },
                new String[][] {
                    { "net/minecraft/client/Options", "keyMappings", "W", "[L" + base + "FakeKmMap21;" },
                    { "net/minecraft/client/KeyMapping", "ALL", "h", "Ljava/util/Map;" },
                    { "net/minecraft/client/KeyMapping", "MAP", "i", "Ljava/util/Map;" },
                    { "net/minecraft/client/KeyMapping", "CATEGORY_SORT_ORDER", "k", "Ljava/util/Map;" },
                    { "net/minecraft/client/KeyMapping", "key", "o", "L" + base + "FakeInputKeyEq;" },
                    { "com/mojang/blaze3d/platform/InputConstants$Type", "KEYSYM", "a", "L" + base + "FakeInputType21;" },
                    { "com/mojang/blaze3d/platform/InputConstants$Type", "MOUSE", "c", "L" + base + "FakeInputType21;" }
                },
                new String[][] {
                    { "net/minecraft/client/KeyMapping", "getName", "()Ljava/lang/String;", "h", "()Ljava/lang/String;" },
                    { "net/minecraft/client/KeyMapping", "resetMapping", "()V", "d", "()V" },
                    { "com/mojang/blaze3d/platform/InputConstants$Key", "getValue", "()I", "b", "()I" },
                    { "com/mojang/blaze3d/platform/InputConstants$Key", "getType",
                        "()Lcom/mojang/blaze3d/platform/InputConstants$Type;", "a", "()L" + base + "FakeInputType21;" }
                }
            ));

            final int KEYMOD_CTRL = 1 << 1;
            List<HostKeybindBridge.KeybindSpec> specs21 = Arrays.asList(
                new HostKeybindBridge.KeybindSpec("jei:toggle_bookmark", "JEI", 65, 0, HostKeybindBridge.KEYCTX_GUI),
                new HostKeybindBridge.KeybindSpec("jei:show_recipe2", "JEI", 1, 0, HostKeybindBridge.KEYCTX_GUI),
                new HostKeybindBridge.KeybindSpec("jei:show_uses2", "JEI", 2, 0, HostKeybindBridge.KEYCTX_GUI),
                new HostKeybindBridge.KeybindSpec("jei:cheat_item_stack2", "JEI", 3, 0, HostKeybindBridge.KEYCTX_GUI),
                new HostKeybindBridge.KeybindSpec("jei:pause_recipe_cycling", "JEI", 340, 0, HostKeybindBridge.KEYCTX_GUI),
                new HostKeybindBridge.KeybindSpec("jei:focus_search", "JEI", 70, KEYMOD_CTRL, HostKeybindBridge.KEYCTX_UNIVERSAL),
                new HostKeybindBridge.KeybindSpec("test:ingame_r", "Test", 82, 0, HostKeybindBridge.KEYCTX_INGAME),
                new HostKeybindBridge.KeybindSpec("test:gui_f2", "Test", 291, 0, HostKeybindBridge.KEYCTX_GUI)
            );
            int added21 = HostKeybindBridge.registerKeybinds(HostAbi.MC_1_21_1, opts21, specs21, syms21, cl, diag);
            checkEq(8, added21, "1.21.1 map test registers 8 keybinds");
            check(FakeKmMap21.i.get(new FakeInputKeyEq(FakeInputType21.a, 65)) == vLeft, "MAP[A] stays vanilla key.left");
            check(FakeKmMap21.i.get(new FakeInputKeyEq(FakeInputType21.c, 0)) == vAttack, "MAP[LMB] stays vanilla key.attack");
            check(FakeKmMap21.i.get(new FakeInputKeyEq(FakeInputType21.c, 1)) == vUse, "MAP[RMB] stays vanilla key.use");
            check(FakeKmMap21.i.get(new FakeInputKeyEq(FakeInputType21.c, 2)) == vPick, "MAP[MMB] stays vanilla key.pickItem");
            check(FakeKmMap21.i.get(new FakeInputKeyEq(FakeInputType21.a, 340)) == vSneak, "MAP[LShift] stays vanilla key.sneak");
            check(FakeKmMap21.i.get(new FakeInputKeyEq(FakeInputType21.a, 70)) == vSwap, "MAP[F] stays vanilla key.swapOffhand");
            check(FakeKmMap21.i.get(new FakeInputKeyEq(FakeInputType21.a, 82)) == vOtherR
                || FakeKmMap21.i.get(new FakeInputKeyEq(FakeInputType21.a, 82)) == vCustomR,
                "MAP[R] stays a vanilla keybind even for INGAME Marrow keybind");

            // Simulate user rebinding and vanilla calling resetMapping() again, followed by tail hook.
            FakeKmMap21 mBookmark = opts21.W[9];
            FakeKmMap21 mUses2 = opts21.W[11];
            FakeKmMap21 mFocus = opts21.W[14];
            FakeKmMap21 mIngameR = opts21.W[15];
            FakeKmMap21 mGuiF2 = opts21.W[16];
            checkEq(65, HostKeybindBridge.readCurrentKeyCode(HostAbi.MC_1_21_1, mBookmark, syms21), "reads initial A");
            mBookmark.o = new FakeInputKeyEq(FakeInputType21.a, 70);
            checkEq(70, HostKeybindBridge.readCurrentKeyCode(HostAbi.MC_1_21_1, mBookmark, syms21), "reads rebound F");
            FakeKmMap21.d();
            HostKeybindBridge.onResetMapping();
            check(FakeKmMap21.i.get(new FakeInputKeyEq(FakeInputType21.a, 70)) == vSwap,
                "MAP[F] stays vanilla after rebind + resetMapping + onResetMapping");
            check(FakeKmMap21.i.get(new FakeInputKeyEq(FakeInputType21.c, 1)) == vUse,
                "MAP[RMB] stays vanilla after resetMapping + onResetMapping");

            // Context and modifier-aware conflict suppression.
            check(HostKeybindBridge.shouldSuppressConflict(mBookmark, vSwap), "GUI vs vanilla INGAME suppressed");
            check(HostKeybindBridge.shouldSuppressConflict(vSwap, mBookmark), "vanilla INGAME vs GUI suppressed");
            check(HostKeybindBridge.shouldSuppressConflict(mFocus, vSwap), "UNIVERSAL Ctrl+F vs vanilla F suppressed");
            check(HostKeybindBridge.shouldSuppressConflict(mUses2, vUse), "GUI RMB vs vanilla INGAME RMB suppressed");
            check(!HostKeybindBridge.shouldSuppressConflict(mIngameR, vCustomR), "INGAME R vs vanilla INGAME R NOT suppressed");
            check(!HostKeybindBridge.shouldSuppressConflict(vCustomR, vOtherR), "vanilla vs vanilla NOT suppressed");
            check(!HostKeybindBridge.shouldSuppressConflict(vLeft, vLeft), "self comparison NOT suppressed");
            check(!HostKeybindBridge.shouldSuppressConflict(mGuiF2, vScreenshot), "GUI F2 vs universal key.screenshot NOT suppressed");
            check(!HostKeybindBridge.contextsOverlap(HostKeybindBridge.KEYCTX_GUI, HostKeybindBridge.KEYCTX_INGAME),
                "GUI and INGAME are disjoint");
            check(HostKeybindBridge.contextsOverlap(HostKeybindBridge.KEYCTX_UNIVERSAL, HostKeybindBridge.KEYCTX_GUI),
                "UNIVERSAL overlaps GUI");
            check(HostKeybindBridge.contextsOverlap(HostKeybindBridge.KEYCTX_ANY, HostKeybindBridge.KEYCTX_INGAME),
                "ANY overlaps INGAME");

            // 2. 26.1.2: Map<Key, List<KeyMapping>> strips Marrow instances without breaking List values.
            FakeKmMap26.resetState();
            FakeCategory26.resetState();
            FakeCategory26 catMove = FakeCategory26.register(FakeId26.fromNamespaceAndPath("minecraft", "movement"));
            FakeKmMap26 v26Left = new FakeKmMap26("key.left", 65, catMove);
            FakeOptsMap26 opts26 = new FakeOptsMap26(new FakeKmMap26[] { v26Left });
            SymbolTable syms26 = SymbolTable.parse(buildMvmap(
                HostAbi.MC_26_1_2,
                new String[][] {
                    { "net/minecraft/client/Options", base + "FakeOptsMap26" },
                    { "net/minecraft/client/KeyMapping", base + "FakeKmMap26" },
                    { "net/minecraft/client/KeyMapping$Category", base + "FakeCategory26" },
                    { "net/minecraft/resources/Identifier", base + "FakeId26" },
                    { "com/mojang/blaze3d/platform/InputConstants$Key", base + "FakeInputKeyEq" },
                    { "com/mojang/blaze3d/platform/InputConstants$Type", base + "FakeInputType21" }
                },
                new String[][] {
                    { "net/minecraft/client/Options", "keyMappings", "keyMappings", "[L" + base + "FakeKmMap26;" },
                    { "net/minecraft/client/KeyMapping", "ALL", "ALL", "Ljava/util/Map;" },
                    { "net/minecraft/client/KeyMapping", "MAP", "MAP", "Ljava/util/Map;" },
                    { "net/minecraft/client/KeyMapping", "key", "key", "L" + base + "FakeInputKeyEq;" },
                    { "net/minecraft/client/KeyMapping$Category", "SORT_ORDER", "SORT_ORDER", "Ljava/util/List;" }
                },
                new String[][] {
                    { "net/minecraft/client/KeyMapping", "getName", "()Ljava/lang/String;", "getName", "()Ljava/lang/String;" },
                    { "net/minecraft/client/KeyMapping", "getCategory", "()Lnet/minecraft/client/KeyMapping$Category;",
                        "getCategory", "()L" + base + "FakeCategory26;" },
                    { "net/minecraft/client/KeyMapping", "resetMapping", "()V", "resetMapping", "()V" },
                    { "net/minecraft/resources/Identifier", "fromNamespaceAndPath",
                        "(Ljava/lang/String;Ljava/lang/String;)Lnet/minecraft/resources/Identifier;",
                        "fromNamespaceAndPath", "(Ljava/lang/String;Ljava/lang/String;)L" + base + "FakeId26;" },
                    { "net/minecraft/client/KeyMapping$Category", "register",
                        "(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/KeyMapping$Category;",
                        "register", "(L" + base + "FakeId26;)L" + base + "FakeCategory26;" },
                    { "net/minecraft/client/KeyMapping$Category", "id",
                        "()Lnet/minecraft/resources/Identifier;", "id", "()L" + base + "FakeId26;" }
                }
            ));
            List<HostKeybindBridge.KeybindSpec> specs26 = Arrays.asList(
                new HostKeybindBridge.KeybindSpec("jei:toggle_bookmark", "JEI", 65, 0, HostKeybindBridge.KEYCTX_GUI),
                new HostKeybindBridge.KeybindSpec("jei:only_x", "JEI", 88, 0, HostKeybindBridge.KEYCTX_GUI)
            );
            checkEq(2, HostKeybindBridge.registerKeybinds(HostAbi.MC_26_1_2, opts26, specs26, syms26, cl, diag),
                "26.1.2 registers 2 keybinds");
            List<FakeKmMap26> listA = FakeKmMap26.MAP.get(new FakeInputKeyEq(FakeInputType21.a, 65));
            check(listA != null && listA.size() == 1 && listA.get(0) == v26Left,
                "26.1.2 MAP[A] retains only vanilla List entry");
            check(!FakeKmMap26.MAP.containsKey(new FakeInputKeyEq(FakeInputType21.a, 88)),
                "26.1.2 MAP[X] removed when only Marrow keybind occupied it");
            FakeKmMap26.resetMapping();
            HostKeybindBridge.onResetMapping(FakeKmMap26.class);
            listA = FakeKmMap26.MAP.get(new FakeInputKeyEq(FakeInputType21.a, 65));
            check(listA != null && listA.size() == 1 && listA.get(0) == v26Left,
                "26.1.2 MAP[A] stays vanilla after resetMapping + onResetMapping(Class)");

            // 3. 1.7.10: KeyBinding.hash (IntHashMap) excludes Marrow KeyBindings.
            FakeKbHash17.resetState();
            FakeKbHash17 v17Left = new FakeKbHash17("key.left", 0x1E, "key.categories.movement");
            FakeSettingsHash17 s17 = new FakeSettingsHash17(new FakeKbHash17[] { v17Left });
            SymbolTable syms17 = SymbolTable.parse(buildMvmap(
                HostAbi.MC_1_7_10,
                new String[][] {
                    { "net/minecraft/client/settings/GameSettings", base + "FakeSettingsHash17" },
                    { "net/minecraft/client/settings/KeyBinding", base + "FakeKbHash17" },
                    { "net/minecraft/util/IntHashMap", base + "FakeIntHashMap17" }
                },
                new String[][] {
                    { "net/minecraft/client/settings/GameSettings", "keyBindings", "as", "[L" + base + "FakeKbHash17;" },
                    { "net/minecraft/client/settings/KeyBinding", "keybindArray", "a", "Ljava/util/List;" },
                    { "net/minecraft/client/settings/KeyBinding", "hash", "b", "L" + base + "FakeIntHashMap17;" }
                },
                new String[][] {
                    { "net/minecraft/client/settings/KeyBinding", "getKeyDescription", "()Ljava/lang/String;", "g", "()Ljava/lang/String;" },
                    { "net/minecraft/client/settings/KeyBinding", "getKeyCode", "()I", "i", "()I" },
                    { "net/minecraft/client/settings/KeyBinding", "resetKeyBindingArrayAndHash", "()V", "b", "()V" },
                    { "net/minecraft/util/IntHashMap", "clearMap", "()V", "c", "()V" },
                    { "net/minecraft/util/IntHashMap", "addKey", "(ILjava/lang/Object;)V", "a", "(ILjava/lang/Object;)V" }
                }
            ));
            checkEq(1, HostKeybindBridge.registerKeybinds(
                HostAbi.MC_1_7_10, s17,
                Collections.singletonList(new HostKeybindBridge.KeybindSpec("jei:toggle_bookmark", "JEI", 65, 0, HostKeybindBridge.KEYCTX_GUI)),
                syms17, cl, diag
            ), "1.7.10 registers 1 keybind");
            check(FakeKbHash17.b.lookup(0x1E) == v17Left, "1.7.10 hash[A] stays vanilla key.left");
            FakeKbHash17.b();
            HostKeybindBridge.onResetMapping();
            check(FakeKbHash17.b.lookup(0x1E) == v17Left, "1.7.10 hash[A] stays vanilla after reset + hook");
        } finally {
            HostKeybindBridge.resetTrackingForTest();
        }
    }

    public static final class FakeInputKeyEq {
        private final FakeInputType21 type;
        private final int value;
        public FakeInputKeyEq(FakeInputType21 type, int value) { this.type = type; this.value = value; }
        public FakeInputType21 a() { return type; }
        public int b() { return value; }
        @Override public boolean equals(Object o) {
            if (!(o instanceof FakeInputKeyEq)) { return false; }
            FakeInputKeyEq other = (FakeInputKeyEq) o;
            return type == other.type && value == other.value;
        }
        @Override public int hashCode() { return (type != null ? type.hashCode() * 31 : 0) + value; }
    }

    public static final class FakeKmMap21 {
        private static final Map<String, FakeKmMap21> h = new LinkedHashMap<String, FakeKmMap21>();
        private static final Map<FakeInputKeyEq, FakeKmMap21> i = new LinkedHashMap<FakeInputKeyEq, FakeKmMap21>();
        private static final Map<String, Integer> k = new LinkedHashMap<String, Integer>();
        private final String l;
        public FakeInputKeyEq o;
        public FakeKmMap21(String name, int code, String cat) { this(name, FakeInputType21.a, code, cat); }
        public FakeKmMap21(String name, FakeInputType21 type, int code, String cat) {
            this.l = name;
            this.o = new FakeInputKeyEq(type, code);
            h.put(name, this);
            i.put(this.o, this);
        }
        public String h() { return l; }
        public static void d() {
            i.clear();
            for (FakeKmMap21 km : h.values()) {
                i.put(km.o, km);
            }
        }
        static void resetState() { h.clear(); i.clear(); k.clear(); }
    }

    public static final class FakeOptsMap21 {
        public final FakeKmMap21[] W;
        public FakeOptsMap21(FakeKmMap21[] initial) { this.W = initial; }
    }

    public static final class FakeKmMap26 {
        private static final Map<String, FakeKmMap26> ALL = new LinkedHashMap<String, FakeKmMap26>();
        private static final Map<FakeInputKeyEq, List<FakeKmMap26>> MAP = new LinkedHashMap<FakeInputKeyEq, List<FakeKmMap26>>();
        private final String name;
        public final FakeCategory26 category;
        protected FakeInputKeyEq key;
        public FakeKmMap26(String name, int code, FakeCategory26 cat) {
            this.name = name;
            this.category = cat;
            this.key = new FakeInputKeyEq(FakeInputType21.a, code);
            ALL.put(name, this);
            registerMapping(this.key);
        }
        private void registerMapping(FakeInputKeyEq k) {
            List<FakeKmMap26> list = MAP.get(k);
            if (list == null) {
                list = new ArrayList<FakeKmMap26>();
                MAP.put(k, list);
            }
            list.add(this);
        }
        public String getName() { return name; }
        public FakeCategory26 getCategory() { return category; }
        public static void resetMapping() {
            MAP.clear();
            for (FakeKmMap26 km : ALL.values()) {
                km.registerMapping(km.key);
            }
        }
        static void resetState() { ALL.clear(); MAP.clear(); }
    }

    public static final class FakeOptsMap26 {
        public final FakeKmMap26[] keyMappings;
        public FakeOptsMap26(FakeKmMap26[] initial) { this.keyMappings = initial; }
    }

    public static final class FakeIntHashMap17 {
        private final Map<Integer, Object> inner = new LinkedHashMap<Integer, Object>();
        public void c() { inner.clear(); }
        public void a(int key, Object val) { inner.put(Integer.valueOf(key), val); }
        public Object lookup(int key) { return inner.get(Integer.valueOf(key)); }
    }

    public static final class FakeKbHash17 {
        private static final List<FakeKbHash17> a = new ArrayList<FakeKbHash17>();
        private static final FakeIntHashMap17 b = new FakeIntHashMap17();
        private final String d;
        private final int g;
        public FakeKbHash17(String desc, int code, String cat) {
            this.d = desc;
            this.g = code;
            a.add(this);
            b.a(code, this);
        }
        public String g() { return d; }
        public int i() { return g; }
        public static void b() {
            b.c();
            for (FakeKbHash17 kb : a) {
                b.a(kb.g, kb);
            }
        }
        static void resetState() { a.clear(); b.c(); }
    }

    public static final class FakeSettingsHash17 {
        public FakeKbHash17[] as;
        public FakeSettingsHash17(FakeKbHash17[] initial) { this.as = initial; }
    }
}