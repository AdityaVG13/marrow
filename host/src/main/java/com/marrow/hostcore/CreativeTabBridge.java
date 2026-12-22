package com.marrow.hostcore;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Pure Java 8 reflection and {@link MethodHandle} helper that exposes registered Marrow items
 * (such as generated {@code ProxyItem}, {@code ProxyBlockItem}, and {@code Block} instances) in
 * vanilla-compatible Creative mode tabs across Minecraft 1.7.10, 1.21.1, and 26.1.2.
 *
 * <p>Uses zero hardcoded obfuscated literals: every class, field, and method is resolved through
 * {@link SymbolTable} using Mojang names, falling back only to unambiguous structural signatures
 * (such as matching {@code BuiltInRegistries}'s static {@code Registry} field whose key is
 * {@code minecraft:creative_mode_tab}, or {@code CreativeModeTab}'s unique two-argument
 * {@code DisplayItemsGenerator} functional interface field).
 *
 * <p>All operations are idempotent: repeated calls with overlapping item lists never insert
 * duplicate entries, never double-wrap a tab's {@code DisplayItemsGenerator}, and only invalidate
 * cached tab parameters or refresh client search trees when new entries are added.
 */
public final class CreativeTabBridge {
    /** Diagnostic code emitted when required Creative tab or item classes cannot be resolved. */
    public static final String DIAG_CLASS_MISSING = "CREATIVE_TAB_CLASS_MISSING";

    /** Diagnostic code emitted when the Creative tab registry or tab list cannot be located. */
    public static final String DIAG_REGISTRY_MISSING = "CREATIVE_TAB_REGISTRY_MISSING";

    /** Diagnostic code emitted when no usable Creative tab target exists. */
    public static final String DIAG_TARGET_MISSING = "CREATIVE_TAB_TARGET_MISSING";

    /** Diagnostic code emitted when a tab item or generator operation fails. */
    public static final String DIAG_POPULATE_WARN = "CREATIVE_TAB_POPULATE_WARN";

    /** Diagnostic code emitted after newly registered items are added to Creative tabs. */
    public static final String DIAG_POPULATED = "CREATIVE_TAB_POPULATED";

    private static final String MC17_CREATIVE_TABS = "net/minecraft/creativetab/CreativeTabs";
    private static final String MC17_ITEM = "net/minecraft/item/Item";
    private static final String MC17_ITEM_BLOCK = "net/minecraft/item/ItemBlock";
    private static final String MC17_BLOCK = "net/minecraft/block/Block";
    private static final String MC17_ITEM_STACK = "net/minecraft/item/ItemStack";

    private static final String MC_BUILT_IN_REGISTRIES = "net/minecraft/core/registries/BuiltInRegistries";
    private static final String MC_REGISTRY = "net/minecraft/core/Registry";
    private static final String MC_RESOURCE_KEY = "net/minecraft/resources/ResourceKey";
    private static final String MC_RESOURCE_LOC = "net/minecraft/resources/ResourceLocation";
    private static final String MC_IDENTIFIER = "net/minecraft/resources/Identifier";
    private static final String MC_CREATIVE_MODE_TAB = "net/minecraft/world/item/CreativeModeTab";
    private static final String MC_CREATIVE_MODE_TABS = "net/minecraft/world/item/CreativeModeTabs";
    private static final String MC_ITEM = "net/minecraft/world/item/Item";
    private static final String MC_BLOCK_ITEM = "net/minecraft/world/item/BlockItem";
    private static final String MC_ITEM_LIKE = "net/minecraft/world/level/ItemLike";
    private static final String MC_ITEM_STACK = "net/minecraft/world/item/ItemStack";
    private static final String MC_MINECRAFT = "net/minecraft/client/Minecraft";
    private static final String MC_CLIENT_PACKET_LISTENER = "net/minecraft/client/multiplayer/ClientPacketListener";
    private static final String MC_SESSION_SEARCH_TREES = "net/minecraft/client/multiplayer/SessionSearchTrees";
    private static final String MC_HOLDER_LOOKUP_PROVIDER = "net/minecraft/core/HolderLookup$Provider";

    private static final String TAB_KEY_CREATIVE_REGISTRY = "creative_mode_tab";
    private static final String TAB_FUNCTIONAL = "functional_blocks";
    private static final String TAB_BUILDING = "building_blocks";
    private static final String TAB_REDSTONE = "redstone_blocks";
    private static final String TAB_TOOLS = "tools_and_utilities";
    private static final String TAB_COMBAT = "combat";
    private static final String TAB_FOOD = "food_and_drinks";
    private static final String TAB_INGREDIENTS = "ingredients";
    private static final String TAB_SEARCH = "search";
    private static final String TAB_HOTBAR = "hotbar";
    private static final String TAB_INVENTORY = "inventory";
    private static final String TAB_OP_BLOCKS = "op_blocks";

    private static final AtomicLong CONNECTION_SYNC_EPOCH = new AtomicLong(0L);
    private static final AtomicLong LAST_REFRESHED_SYNC_EPOCH = new AtomicLong(0L);

    private CreativeTabBridge() {}

    /**
     * Advances the client connection sync epoch so the next modern {@link #populateCreativeTabs}
     * call refreshes cached tab parameters and client search trees (tags and tooltips) even when
     * zero new items are added.
     *
     * @return the updated monotonic connection sync epoch.
     */
    public static long markConnectionSynced() {
        return CONNECTION_SYNC_EPOCH.incrementAndGet();
    }

    private static void advanceRefreshedSyncEpoch(long epoch) {
        while (true) {
            long cur = LAST_REFRESHED_SYNC_EPOCH.get();
            if (epoch <= cur) {
                return;
            }
            if (LAST_REFRESHED_SYNC_EPOCH.compareAndSet(cur, epoch)) {
                return;
            }
        }
    }

    /**
     * Appends every supplied item (such as {@code ProxyItem}, {@code ProxyBlockItem}, or
     * {@code Block}) to a usable vanilla-compatible Creative tab and refreshes display lists and
     * search trees when new items are added.
     *
     * <p>The target {@link ClassLoader} is inferred from the first non-null element of
     * {@code items}, falling back to the thread context classloader and this class's classloader.
     *
     * @param mcVersion packed Minecraft version code (for example {@link HostAbi#MC_1_7_10},
     *                  {@link HostAbi#MC_1_21_1}, or {@link HostAbi#MC_26_1_2}).
     * @param syms      active {@link SymbolTable} for resolving Mojang names.
     * @param items     registered items, block items, blocks, or item stacks to expose.
     * @param diag      optional diagnostic ring for structured warnings and status info.
     * @return number of items newly added to Creative tabs during this call.
     */
    public static int populateCreativeTabs(
        int mcVersion,
        SymbolTable syms,
        List<Object> items,
        HostDiagRing diag
    ) {
        ClassLoader inferred = inferClassLoader(items);
        return populateCreativeTabs(mcVersion, syms, items, diag, inferred);
    }

    /**
     * Overload of {@link #populateCreativeTabs(int, SymbolTable, List, HostDiagRing)} accepting an
     * explicit {@link ClassLoader} for loading Minecraft registry and tab classes.
     */
    public static int populateCreativeTabs(
        int mcVersion,
        SymbolTable syms,
        List<Object> items,
        HostDiagRing diag,
        ClassLoader loader
    ) {
        return populateCreativeTabs(mcVersion, syms, items, diag, loader, false);
    }

    /**
     * Overload of {@link #populateCreativeTabs(int, SymbolTable, List, HostDiagRing, ClassLoader)}
     * that optionally forces a refresh of cached tab parameters and client search trees (tags and
     * tooltips) even when zero new items are added.
     */
    public static int populateCreativeTabs(
        int mcVersion,
        SymbolTable syms,
        List<Object> items,
        HostDiagRing diag,
        ClassLoader loader,
        boolean forceRefresh
    ) {
        if (items == null || items.isEmpty()) {
            return 0;
        }
        if (syms == null) {
            warn(diag, DIAG_CLASS_MISSING, "Cannot populate Creative tabs: SymbolTable is null (mc=" + mcVersion + ")");
            return 0;
        }
        List<Object> unique = deduplicateByIdentity(items);
        if (unique.isEmpty()) {
            return 0;
        }
        ClassLoader cl = loader != null ? loader : inferClassLoader(unique);
        if (mcVersion == HostAbi.MC_1_7_10) {
            return populateLegacy17(mcVersion, syms, unique, diag, cl);
        }
        return populateModern(mcVersion, syms, unique, diag, cl, forceRefresh);
    }

    // -------------------------------------------------------------------------
    // Minecraft 1.7.10 (CreativeTabs)
    // -------------------------------------------------------------------------

    private static int populateLegacy17(
        int mcVersion,
        SymbolTable syms,
        List<Object> items,
        HostDiagRing diag,
        ClassLoader cl
    ) {
        Class<?> clsTabs = loadMappedClass(syms, cl, MC17_CREATIVE_TABS);
        Class<?> clsItem = loadMappedClass(syms, cl, MC17_ITEM);
        Class<?> clsBlock = loadMappedClass(syms, cl, MC17_BLOCK);
        if (clsTabs == null || (clsItem == null && clsBlock == null)) {
            warn(diag, DIAG_CLASS_MISSING,
                "Missing 1.7.10 CreativeTabs/Item/Block classes (tabs=" + (clsTabs != null)
                    + " item=" + (clsItem != null) + " block=" + (clsBlock != null) + ")");
            return 0;
        }
        Class<?> clsItemBlock = loadMappedClass(syms, cl, MC17_ITEM_BLOCK);
        Class<?> clsStack = loadMappedClass(syms, cl, MC17_ITEM_STACK);

        Object tabBlock = readMappedStaticField(syms, clsTabs, MC17_CREATIVE_TABS, "tabBlock", diag);
        Object tabMisc = readMappedStaticField(syms, clsTabs, MC17_CREATIVE_TABS, "tabMisc", diag);
        Object tabTools = readMappedStaticField(syms, clsTabs, MC17_CREATIVE_TABS, "tabTools", diag);
        Object tabCombat = readMappedStaticField(syms, clsTabs, MC17_CREATIVE_TABS, "tabCombat", diag);
        Object tabFood = readMappedStaticField(syms, clsTabs, MC17_CREATIVE_TABS, "tabFood", diag);
        Object tabFallback = firstNonNull(tabMisc, tabBlock, tabTools, tabCombat, tabFood);
        if (tabFallback == null) {
            warn(diag, DIAG_TARGET_MISSING, "No 1.7.10 CreativeTabs target fields could be resolved");
            return 0;
        }

        MethodHandle itemSetTab = bindLegacySetTab(syms, clsItem, MC17_ITEM, clsTabs, MC17_CREATIVE_TABS, diag);
        MethodHandle itemGetTab = bindLegacyGetTab(syms, clsItem, MC17_ITEM, "getCreativeTab", clsTabs, diag);
        MethodHandle blockSetTab = bindLegacySetTab(syms, clsBlock, MC17_BLOCK, clsTabs, MC17_CREATIVE_TABS, diag);
        MethodHandle blockGetTab = bindLegacyGetTab(syms, clsBlock, MC17_BLOCK, "getCreativeTabToDisplayOn", clsTabs, diag);
        if (blockGetTab == null) {
            blockGetTab = bindLegacyGetTab(syms, clsBlock, MC17_BLOCK, "getCreativeTab", clsTabs, diag);
        }
        MethodHandle stackGetItem = bindStackGetItem(syms, clsStack, MC17_ITEM_STACK, clsItem, MC17_ITEM, diag);

        int added = 0;
        for (int i = 0; i < items.size(); i++) {
            Object raw = items.get(i);
            try {
                if (clsStack != null && clsStack.isInstance(raw) && stackGetItem != null) {
                    raw = stackGetItem.invoke(raw);
                    if (raw == null) {
                        continue;
                    }
                }
                ItemDef88 def = readItemDef(raw);
                boolean isBlockObj = clsBlock != null && clsBlock.isInstance(raw);
                boolean isItemBlock = clsItemBlock != null && clsItemBlock.isInstance(raw)
                    || (def != null && def.category == ItemDef88.ITEM_BLOCK_ITEM);
                Object target = chooseLegacyTab(isBlockObj || isItemBlock, def,
                    tabBlock, tabTools, tabCombat, tabFood, tabMisc, tabFallback);

                if (clsItem != null && clsItem.isInstance(raw) && itemSetTab != null) {
                    Object existing = itemGetTab != null ? itemGetTab.invoke(raw) : null;
                    if (existing != target) {
                        itemSetTab.invoke(raw, target);
                        added++;
                    }
                } else if (isBlockObj && blockSetTab != null) {
                    Object existing = blockGetTab != null ? blockGetTab.invoke(raw) : null;
                    if (existing != target) {
                        blockSetTab.invoke(raw, target);
                        added++;
                    }
                }
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(diag, DIAG_POPULATE_WARN,
                    "Failed assigning 1.7.10 Creative tab for " + raw.getClass().getName() + ": " + t);
            }
        }
        if (added > 0) {
            info(diag, DIAG_POPULATED, "Assigned " + added + " item(s) to 1.7.10 Creative tabs (mc=" + mcVersion + ")");
        }
        return added;
    }

    private static MethodHandle bindLegacySetTab(
        SymbolTable syms,
        Class<?> owner,
        String mojangOwner,
        Class<?> clsTabs,
        String mojangTabs,
        HostDiagRing diag
    ) {
        if (owner == null || clsTabs == null) {
            return null;
        }
        String desc = "(L" + mojangTabs + ";)L" + mojangOwner + ";";
        Method m = findMappedMethod(syms, owner, mojangOwner, "setCreativeTab", desc, false, new Class<?>[] { clsTabs });
        if (m == null) {
            m = findUniqueMethodBySig(owner, false, owner, new Class<?>[] { clsTabs });
        }
        if (m == null) {
            m = findUniqueMethodBySig(owner, false, void.class, new Class<?>[] { clsTabs });
        }
        return unreflectOpt(m, diag);
    }

    private static MethodHandle bindLegacyGetTab(
        SymbolTable syms,
        Class<?> owner,
        String mojangOwner,
        String mojangName,
        Class<?> clsTabs,
        HostDiagRing diag
    ) {
        if (owner == null || clsTabs == null) {
            return null;
        }
        Method m = findMappedMethod(syms, owner, mojangOwner, mojangName,
            "()L" + MC17_CREATIVE_TABS + ";", false, new Class<?>[0]);
        if (m == null) {
            m = findUniqueMethodBySig(owner, false, clsTabs, new Class<?>[0]);
        }
        return unreflectOpt(m, diag);
    }

    private static Object chooseLegacyTab(
        boolean isBlock,
        ItemDef88 def,
        Object tabBlock,
        Object tabTools,
        Object tabCombat,
        Object tabFood,
        Object tabMisc,
        Object fallback
    ) {
        if (isBlock) {
            return firstNonNull(tabBlock, fallback);
        }
        if (def != null) {
            switch (def.category) {
                case ItemDef88.ITEM_WEAPON:
                case ItemDef88.ITEM_ARMOR:
                case ItemDef88.ITEM_BOW:
                case ItemDef88.ITEM_SHIELD:
                    return firstNonNull(tabCombat, tabMisc, fallback);
                case ItemDef88.ITEM_TOOL:
                case ItemDef88.ITEM_BUCKET:
                case ItemDef88.ITEM_DISK:
                case ItemDef88.ITEM_UPGRADE:
                    return firstNonNull(tabTools, tabMisc, fallback);
                case ItemDef88.ITEM_FOOD:
                    return firstNonNull(tabFood, tabMisc, fallback);
                default:
                    return firstNonNull(tabMisc, fallback);
            }
        }
        return firstNonNull(tabMisc, fallback);
    }

    // -------------------------------------------------------------------------
    // Minecraft 1.21.1 & 26.1.2 (CreativeModeTab / CreativeModeTabs)
    // -------------------------------------------------------------------------

    private static int populateModern(
        int mcVersion,
        SymbolTable syms,
        List<Object> items,
        HostDiagRing diag,
        ClassLoader cl,
        boolean forceRefresh
    ) {
        Class<?> clsBuiltIn = loadMappedClass(syms, cl, MC_BUILT_IN_REGISTRIES);
        Class<?> clsRegistry = loadMappedClass(syms, cl, MC_REGISTRY);
        Class<?> clsResourceKey = loadMappedClass(syms, cl, MC_RESOURCE_KEY);
        Class<?> clsTab = loadMappedClass(syms, cl, MC_CREATIVE_MODE_TAB);
        Class<?> clsTabs = loadMappedClass(syms, cl, MC_CREATIVE_MODE_TABS);
        Class<?> clsItem = loadMappedClass(syms, cl, MC_ITEM);
        Class<?> clsBlockItem = loadMappedClass(syms, cl, MC_BLOCK_ITEM);
        Class<?> clsItemLike = loadMappedClass(syms, cl, MC_ITEM_LIKE);
        Class<?> clsItemStack = loadMappedClass(syms, cl, MC_ITEM_STACK);

        Object tabRegistry = resolveCreativeTabRegistry(syms, clsBuiltIn, clsRegistry, clsResourceKey, diag);
        List<Object> allTabs = collectTabs(syms, tabRegistry, clsTabs, clsTab, diag);
        if (allTabs.isEmpty()) {
            warn(diag, DIAG_REGISTRY_MISSING,
                "Could not locate CreativeModeTab entries (mc=" + mcVersion
                    + ", builtIn=" + (clsBuiltIn != null)
                    + ", registry=" + (tabRegistry != null)
                    + ", tabsClass=" + (clsTabs != null) + ")");
            return 0;
        }
        if (clsTab == null) {
            clsTab = commonBaseClass(allTabs);
        }
        if (clsItem == null && clsItemLike == null && clsItemStack == null) {
            warn(diag, DIAG_CLASS_MISSING,
                "Missing modern Item/ItemLike/ItemStack classes (mc=" + mcVersion + ")");
            return 0;
        }

        StackFactory stackFactory = StackFactory.bind(syms, clsItem, clsItemLike, clsItemStack, diag);
        if (stackFactory == null) {
            warn(diag, DIAG_CLASS_MISSING,
                "Could not bind ItemStack construction helpers (mc=" + mcVersion + ")");
            return 0;
        }
        MethodHandle stackGetItem = bindStackGetItem(syms, clsItemStack, MC_ITEM_STACK, clsItem, MC_ITEM, diag);

        Method regGetKey = resolveRegistryGetKey(syms, clsRegistry, cl);
        ModernTabTargets targets = classifyModernTabs(syms, allTabs, tabRegistry, regGetKey, clsTabs, clsTab, diag);
        if (targets.fallback == null) {
            warn(diag, DIAG_TARGET_MISSING, "No usable CreativeModeTab category tab found (mc=" + mcVersion + ")");
            return 0;
        }

        TabLayout layout = TabLayout.inspect(syms, clsTab, clsItemStack, diag);
        if (layout.displayItemsField == null && layout.displayItemsSearchField == null && layout.generatorField == null) {
            warn(diag, DIAG_TARGET_MISSING,
                "Could not locate displayItems or displayItemsGenerator fields on " + clsTab.getName());
            return 0;
        }

        Map<Object, List<Object>> buckets = new IdentityHashMap<Object, List<Object>>();
        List<Object> allResolvedItems = new ArrayList<Object>(items.size());
        for (int i = 0; i < items.size(); i++) {
            Object raw = items.get(i);
            Object item = unwrapItem(raw, clsItem, clsItemLike, clsItemStack, stackGetItem, stackFactory, diag);
            if (item == null) {
                continue;
            }
            allResolvedItems.add(item);
            ItemDef88 def = readItemDef(item);
            boolean isBlockItem = (clsBlockItem != null && clsBlockItem.isInstance(item))
                || (def != null && def.category == ItemDef88.ITEM_BLOCK_ITEM);
            Object target = targets.choose(isBlockItem, def);
            List<Object> bucket = buckets.get(target);
            if (bucket == null) {
                bucket = new ArrayList<Object>();
                buckets.put(target, bucket);
            }
            bucket.add(item);
        }
        if (buckets.isEmpty()) {
            return 0;
        }

        long syncEpoch = CONNECTION_SYNC_EPOCH.get();
        boolean shouldRefresh = forceRefresh || (syncEpoch != LAST_REFRESHED_SYNC_EPOCH.get());
        boolean searchTabHadItems = hasExistingDisplayItems(targets.search, layout.displayItemsField);
        int totalAdded = 0;
        List<Object> allAddedItems = new ArrayList<Object>();

        // Preserve deterministic ordering by iterating targets in registry/allTabs order.
        for (int tIdx = 0; tIdx < allTabs.size(); tIdx++) {
            Object tab = allTabs.get(tIdx);
            List<Object> bucket = buckets.get(tab);
            if (bucket == null || bucket.isEmpty()) {
                continue;
            }
            Set<Object> newlyAddedForTab = populateSingleModernTab(
                tab, bucket, layout, clsItemStack, stackGetItem, stackFactory, diag);
            if (!newlyAddedForTab.isEmpty()) {
                totalAdded += newlyAddedForTab.size();
                allAddedItems.addAll(newlyAddedForTab);
            }
        }

        if (totalAdded == 0 && !shouldRefresh) {
            return 0;
        }

        if (targets.search != null) {
            List<Object> searchItems = shouldRefresh ? allResolvedItems : allAddedItems;
            appendItemsToCollectionField(
                targets.search, layout.displayItemsField, searchItems,
                clsItemStack, stackGetItem, stackFactory, diag);
            appendItemsToCollectionField(
                targets.search, layout.displayItemsSearchField, searchItems,
                clsItemStack, stackGetItem, stackFactory, diag);
        }

        boolean hadCachedParams = clearCachedTabParameters(syms, clsTabs, layout.paramsType, diag);
        if (shouldRefresh || hadCachedParams || searchTabHadItems) {
            refreshClientSearchTrees(syms, cl, targets.search, layout.displayItemsField, diag);
        }
        advanceRefreshedSyncEpoch(syncEpoch);

        if (totalAdded > 0) {
            info(diag, DIAG_POPULATED,
                "Added " + totalAdded + " item(s) to Creative tabs (mc=" + mcVersion + ")");
        }
        return totalAdded;
    }

    private static Set<Object> populateSingleModernTab(
        Object tab,
        List<Object> items,
        TabLayout layout,
        Class<?> clsItemStack,
        MethodHandle stackGetItem,
        StackFactory stackFactory,
        HostDiagRing diag
    ) {
        Map<Object, Boolean> added = new IdentityHashMap<Object, Boolean>();

        if (layout.generatorField != null && layout.generatorInterface != null
            && (layout.outputAcceptStack != null || layout.outputAcceptStackVis != null)) {
            List<Object> addedToGen = installOrAppendGenerator(
                tab, items, layout, clsItemStack, stackGetItem, stackFactory, diag);
            for (int i = 0; i < addedToGen.size(); i++) {
                added.put(addedToGen.get(i), Boolean.TRUE);
            }
        }

        List<Object> addedToDisplay = appendItemsToCollectionField(
            tab, layout.displayItemsField, items, clsItemStack, stackGetItem, stackFactory, diag);
        for (int i = 0; i < addedToDisplay.size(); i++) {
            added.put(addedToDisplay.get(i), Boolean.TRUE);
        }

        List<Object> addedToSearch = appendItemsToCollectionField(
            tab, layout.displayItemsSearchField, items, clsItemStack, stackGetItem, stackFactory, diag);
        for (int i = 0; i < addedToSearch.size(); i++) {
            added.put(addedToSearch.get(i), Boolean.TRUE);
        }

        return added.keySet();
    }

    private static List<Object> installOrAppendGenerator(
        Object tab,
        List<Object> items,
        TabLayout layout,
        Class<?> clsItemStack,
        MethodHandle stackGetItem,
        StackFactory stackFactory,
        HostDiagRing diag
    ) {
        try {
            Object current = layout.generatorField.get(tab);
            if (current == null) {
                return java.util.Collections.emptyList();
            }
            if (Proxy.isProxyClass(current.getClass())) {
                InvocationHandler ih = Proxy.getInvocationHandler(current);
                if (ih instanceof AppendingGeneratorHandler) {
                    return ((AppendingGeneratorHandler) ih).addItems(items);
                }
            }
            AppendingGeneratorHandler handler = new AppendingGeneratorHandler(
                current,
                layout.generatorAcceptMethod,
                layout.outputAcceptStack,
                layout.outputAcceptStackVis,
                layout.defaultTabVisibility,
                clsItemStack,
                stackGetItem,
                stackFactory,
                diag
            );
            List<Object> newlyAdded = handler.addItems(items);
            ClassLoader proxyLoader = layout.generatorInterface.getClassLoader();
            if (proxyLoader == null) {
                proxyLoader = CreativeTabBridge.class.getClassLoader();
            }
            Object proxy = Proxy.newProxyInstance(
                proxyLoader,
                new Class<?>[] { layout.generatorInterface },
                handler
            );
            layout.generatorField.set(tab, proxy);
            return newlyAdded;
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_POPULATE_WARN,
                "Could not wrap CreativeModeTab.displayItemsGenerator; relying on displayItems append: " + t);
            return java.util.Collections.emptyList();
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Object> appendItemsToCollectionField(
        Object tab,
        Field field,
        List<Object> items,
        Class<?> clsItemStack,
        MethodHandle stackGetItem,
        StackFactory stackFactory,
        HostDiagRing diag
    ) {
        if (field == null || items.isEmpty()) {
            return java.util.Collections.emptyList();
        }
        List<Object> newlyAdded = new ArrayList<Object>();
        try {
            Object val = field.get(tab);
            if (!(val instanceof Collection<?>)) {
                return java.util.Collections.emptyList();
            }
            Collection<Object> col = (Collection<Object>) val;
            IdentityHashMap<Object, Boolean> present = collectPresentItems(col, clsItemStack, stackGetItem, diag);
            List<Object> stacksToAdd = new ArrayList<Object>();
            List<Object> itemsToAdd = new ArrayList<Object>();
            for (int i = 0; i < items.size(); i++) {
                Object item = items.get(i);
                if (item == null || present.containsKey(item)) {
                    continue;
                }
                Object stack = stackFactory.create(item, diag);
                if (stack != null) {
                    stacksToAdd.add(stack);
                    itemsToAdd.add(item);
                    present.put(item, Boolean.TRUE);
                }
            }
            if (stacksToAdd.isEmpty()) {
                return java.util.Collections.emptyList();
            }
            try {
                for (int i = 0; i < stacksToAdd.size(); i++) {
                    col.add(stacksToAdd.get(i));
                }
                newlyAdded.addAll(itemsToAdd);
            } catch (UnsupportedOperationException immutable) {
                Collection<Object> copy = (val instanceof Set<?>)
                    ? new LinkedHashSet<Object>(col)
                    : new ArrayList<Object>(col);
                copy.addAll(stacksToAdd);
                field.set(tab, copy);
                newlyAdded.addAll(itemsToAdd);
            }
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_POPULATE_WARN,
                "Failed appending Creative items to field " + field.getName() + ": " + t);
        }
        return newlyAdded;
    }

    private static boolean hasExistingDisplayItems(Object tab, Field displayItemsField) {
        if (tab == null || displayItemsField == null) {
            return false;
        }
        try {
            Object val = displayItemsField.get(tab);
            return (val instanceof Collection<?>) && !((Collection<?>) val).isEmpty();
        } catch (IllegalAccessException e) {
            return false;
        }
    }

    private static boolean clearCachedTabParameters(
        SymbolTable syms,
        Class<?> clsTabs,
        Class<?> paramsType,
        HostDiagRing diag
    ) {
        if (clsTabs == null) {
            return false;
        }
        Field cached = findMappedField(syms, clsTabs, MC_CREATIVE_MODE_TABS, "CACHED_PARAMETERS", true);
        if (cached == null && paramsType != null) {
            Field[] fields = clsTabs.getDeclaredFields();
            for (int i = 0; i < fields.length; i++) {
                Field f = fields[i];
                int mod = f.getModifiers();
                if (Modifier.isStatic(mod) && !Modifier.isFinal(mod) && f.getType() == paramsType) {
                    cached = f;
                    break;
                }
            }
        }
        if (cached == null) {
            return false;
        }
        try {
            makeAccessible(cached);
            Object prev = cached.get(null);
            if (prev != null) {
                cached.set(null, null);
                return true;
            }
            return false;
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_POPULATE_WARN, "Failed clearing CreativeModeTabs.CACHED_PARAMETERS: " + t);
            return false;
        }
    }

    private static void refreshClientSearchTrees(
        SymbolTable syms,
        ClassLoader cl,
        Object searchTab,
        Field displayItemsField,
        HostDiagRing diag
    ) {
        Class<?> clsMc = loadMappedClass(syms, cl, MC_MINECRAFT);
        if (clsMc == null) {
            return;
        }
        try {
            Method getInst = findMappedMethod(syms, clsMc, MC_MINECRAFT, "getInstance",
                "()L" + MC_MINECRAFT + ";", true, new Class<?>[0]);
            if (getInst == null) {
                getInst = findUniqueMethodBySig(clsMc, true, clsMc, new Class<?>[0]);
            }
            if (getInst == null) {
                return;
            }
            Object mc = getInst.invoke(null);
            if (mc == null) {
                return;
            }
            Class<?> clsConn = loadMappedClass(syms, cl, MC_CLIENT_PACKET_LISTENER);
            if (clsConn == null) {
                return;
            }
            Method getConn = findMappedMethod(syms, clsMc, MC_MINECRAFT, "getConnection",
                "()L" + MC_CLIENT_PACKET_LISTENER + ";", false, new Class<?>[0]);
            if (getConn == null) {
                getConn = findUniqueMethodBySig(clsMc, false, clsConn, new Class<?>[0]);
            }
            if (getConn == null) {
                return;
            }
            Object conn = getConn.invoke(mc);
            if (conn == null) {
                return;
            }

            Class<?> clsTrees = loadMappedClass(syms, cl, MC_SESSION_SEARCH_TREES);
            Object trees = resolveSearchTreesObject(syms, conn, clsConn, clsTrees);
            if (trees == null) {
                return;
            }
            clsTrees = trees.getClass();

            List<Object> searchItems = snapshotDisplayItems(searchTab, displayItemsField);
            if (searchItems.isEmpty()) {
                return;
            }

            Method updateTags = findMappedMethod(syms, clsTrees, MC_SESSION_SEARCH_TREES,
                "updateCreativeTags", "(Ljava/util/List;)V", false, new Class<?>[] { List.class });
            if (updateTags == null) {
                updateTags = findUniquePublicMethodBySig(clsTrees, void.class, new Class<?>[] { List.class });
            }

            Method updateTooltips = null;
            Class<?> clsHolders = loadMappedClass(syms, cl, MC_HOLDER_LOOKUP_PROVIDER);
            if (clsHolders != null) {
                updateTooltips = findMappedMethod(syms, clsTrees, MC_SESSION_SEARCH_TREES,
                    "updateCreativeTooltips",
                    "(L" + MC_HOLDER_LOOKUP_PROVIDER + ";Ljava/util/List;)V",
                    false, new Class<?>[] { clsHolders, List.class });
                if (updateTooltips == null) {
                    updateTooltips = findUniquePublicMethodBySig(
                        clsTrees, void.class, new Class<?>[] { clsHolders, List.class });
                }
            }
            if (updateTooltips == null) {
                updateTooltips = findUniqueTwoArgListUpdater(clsTrees);
            }

            if (updateTooltips != null) {
                Class<?> paramHolders = updateTooltips.getParameterTypes()[0];
                Object holders = resolveRegistryAccess(syms, conn, clsConn, paramHolders);
                if (holders != null) {
                    updateTooltips.invoke(trees, holders, searchItems);
                }
            }
            if (updateTags != null) {
                updateTags.invoke(trees, searchItems);
            }
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_POPULATE_WARN, "Failed refreshing client Creative searchTrees: " + t);
        }
    }

    private static Object resolveSearchTreesObject(
        SymbolTable syms,
        Object conn,
        Class<?> clsConn,
        Class<?> clsTrees
    ) throws IllegalAccessException, InvocationTargetException {
        if (clsTrees != null) {
            Method m = findMappedMethod(syms, clsConn, MC_CLIENT_PACKET_LISTENER, "searchTrees",
                "()L" + MC_SESSION_SEARCH_TREES + ";", false, new Class<?>[0]);
            if (m == null) {
                m = findUniqueMethodBySig(clsConn, false, clsTrees, new Class<?>[0]);
            }
            if (m != null) {
                return m.invoke(conn);
            }
        }
        // Structural lookup for obfuscated 1.21.1 when SessionSearchTrees is not mapped:
        // find the unique instance field whose type exposes public void(List) and public void(X, List).
        Object matched = null;
        for (Class<?> c = conn.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            Field[] fields = c.getDeclaredFields();
            for (int i = 0; i < fields.length; i++) {
                Field f = fields[i];
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Class<?> ft = f.getType();
                if (ft.isPrimitive() || ft.isArray() || ft.isInterface()
                    || ft.getName().startsWith("java.")) {
                    continue;
                }
                if (findUniquePublicMethodBySig(ft, void.class, new Class<?>[] { List.class }) != null
                    && findUniqueTwoArgListUpdater(ft) != null) {
                    makeAccessible(f);
                    Object val = f.get(conn);
                    if (val != null) {
                        if (matched != null && matched != val) {
                            return null;
                        }
                        matched = val;
                    }
                }
            }
        }
        return matched;
    }

    private static Object resolveRegistryAccess(
        SymbolTable syms,
        Object conn,
        Class<?> clsConn,
        Class<?> holderType
    ) throws IllegalAccessException, InvocationTargetException {
        Method mapped = findMappedMethod(syms, clsConn, MC_CLIENT_PACKET_LISTENER, "registryAccess",
            "()Lnet/minecraft/core/RegistryAccess$Frozen;", false, new Class<?>[0]);
        if (mapped != null) {
            return mapped.invoke(conn);
        }
        Method match = null;
        Method[] methods = clsConn.getMethods();
        for (int i = 0; i < methods.length; i++) {
            Method m = methods[i];
            if (!Modifier.isStatic(m.getModifiers())
                && m.getParameterCount() == 0
                && holderType.isAssignableFrom(m.getReturnType())) {
                if (match != null && !match.equals(m)) {
                    return null;
                }
                match = m;
            }
        }
        if (match != null) {
            return match.invoke(conn);
        }
        for (Class<?> c = conn.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            Field[] fields = c.getDeclaredFields();
            for (int i = 0; i < fields.length; i++) {
                Field f = fields[i];
                if (!Modifier.isStatic(f.getModifiers()) && holderType.isAssignableFrom(f.getType())) {
                    makeAccessible(f);
                    Object val = f.get(conn);
                    if (val != null) {
                        return val;
                    }
                }
            }
        }
        return null;
    }

    private static Method findUniqueTwoArgListUpdater(Class<?> owner) {
        Method found = null;
        Method[] methods = owner.getMethods();
        for (int i = 0; i < methods.length; i++) {
            Method m = methods[i];
            if (Modifier.isStatic(m.getModifiers()) || m.getReturnType() != void.class || m.getParameterCount() != 2) {
                continue;
            }
            Class<?>[] pt = m.getParameterTypes();
            if (pt[1] == List.class && !pt[0].isPrimitive() && pt[0] != Object.class && pt[0] != String.class) {
                if (found != null) {
                    return null;
                }
                found = m;
            }
        }
        return found;
    }

    private static List<Object> snapshotDisplayItems(Object tab, Field displayItemsField) {
        if (tab == null || displayItemsField == null) {
            return java.util.Collections.emptyList();
        }
        try {
            Object val = displayItemsField.get(tab);
            if (!(val instanceof Collection<?>)) {
                return java.util.Collections.emptyList();
            }
            Collection<?> col = (Collection<?>) val;
            List<Object> out = new ArrayList<Object>(col.size());
            for (Object elem : col) {
                if (elem != null) {
                    out.add(elem);
                }
            }
            return out;
        } catch (IllegalAccessException e) {
            return java.util.Collections.emptyList();
        }
    }

    private static Object resolveCreativeTabRegistry(
        SymbolTable syms,
        Class<?> clsBuiltIn,
        Class<?> clsRegistry,
        Class<?> clsResourceKey,
        HostDiagRing diag
    ) {
        if (clsBuiltIn == null) {
            return null;
        }
        Object direct = readMappedStaticField(syms, clsBuiltIn, MC_BUILT_IN_REGISTRIES, "CREATIVE_MODE_TAB", diag);
        if (direct != null) {
            return direct;
        }
        if (clsRegistry == null) {
            return null;
        }
        Method regKeyMethod = resolveRegistryKeyMethod(syms, clsRegistry, clsResourceKey);
        Method rkLocMethod = resolveResourceKeyLocationMethod(syms, clsResourceKey);
        Field[] fields = clsBuiltIn.getDeclaredFields();
        for (int i = 0; i < fields.length; i++) {
            Field f = fields[i];
            if (!Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            if (!clsRegistry.isAssignableFrom(f.getType())) {
                continue;
            }
            try {
                makeAccessible(f);
                Object candidate = f.get(null);
                if (candidate == null) {
                    continue;
                }
                String path = readRegistryKeyPath(candidate, regKeyMethod, rkLocMethod);
                if (TAB_KEY_CREATIVE_REGISTRY.equals(path)) {
                    return candidate;
                }
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(diag, DIAG_POPULATE_WARN,
                    "Failed inspecting BuiltInRegistries field " + f.getName() + ": " + t);
            }
        }
        return null;
    }

    private static Method resolveRegistryKeyMethod(SymbolTable syms, Class<?> clsRegistry, Class<?> clsResourceKey) {
        if (clsRegistry == null || clsResourceKey == null) {
            return null;
        }
        Method m = findMappedMethod(syms, clsRegistry, MC_REGISTRY, "key",
            "()L" + MC_RESOURCE_KEY + ";", false, new Class<?>[0]);
        if (m == null) {
            m = findUniqueMethodBySig(clsRegistry, false, clsResourceKey, new Class<?>[0]);
        }
        return m;
    }

    private static Method resolveResourceKeyLocationMethod(SymbolTable syms, Class<?> clsResourceKey) {
        if (clsResourceKey == null) {
            return null;
        }
        Method m = findMappedMethod(syms, clsResourceKey, MC_RESOURCE_KEY, "identifier",
            "()L" + MC_IDENTIFIER + ";", false, new Class<?>[0]);
        if (m == null) {
            m = findMappedMethod(syms, clsResourceKey, MC_RESOURCE_KEY, "location",
                "()L" + MC_RESOURCE_LOC + ";", false, new Class<?>[0]);
        }
        return m;
    }

    private static String readRegistryKeyPath(Object registry, Method regKeyMethod, Method rkLocMethod)
        throws IllegalAccessException, InvocationTargetException {
        if (regKeyMethod == null) {
            return null;
        }
        Object rk = regKeyMethod.invoke(registry);
        if (rk == null) {
            return null;
        }
        if (rkLocMethod != null) {
            Object loc = rkLocMethod.invoke(rk);
            if (loc != null) {
                return stripNamespace(loc.toString());
            }
        }
        // Fallback: ResourceKey.toString() is "ResourceKey[minecraft:root / minecraft:creative_mode_tab]".
        String s = rk.toString();
        int slash = s.lastIndexOf('/');
        int end = s.lastIndexOf(']');
        if (slash >= 0 && end > slash) {
            return stripNamespace(s.substring(slash + 1, end).trim());
        }
        return stripNamespace(s.trim());
    }

    private static Method resolveRegistryGetKey(SymbolTable syms, Class<?> clsRegistry, ClassLoader cl) {
        if (clsRegistry == null) {
            return null;
        }
        Method m = findMappedMethod(syms, clsRegistry, MC_REGISTRY, "getKey",
            "(Ljava/lang/Object;)L" + MC_IDENTIFIER + ";", false, new Class<?>[] { Object.class });
        if (m == null) {
            m = findMappedMethod(syms, clsRegistry, MC_REGISTRY, "getKey",
                "(Ljava/lang/Object;)L" + MC_RESOURCE_LOC + ";", false, new Class<?>[] { Object.class });
        }
        if (m == null) {
            Class<?> clsId = loadMappedClass(syms, cl, MC_IDENTIFIER);
            if (clsId == null) {
                clsId = loadMappedClass(syms, cl, MC_RESOURCE_LOC);
            }
            if (clsId != null) {
                m = findUniqueMethodBySig(clsRegistry, false, clsId, new Class<?>[] { Object.class });
            }
        }
        return m;
    }

    private static List<Object> collectTabs(
        SymbolTable syms,
        Object tabRegistry,
        Class<?> clsTabs,
        Class<?> clsTab,
        HostDiagRing diag
    ) {
        List<Object> out = new ArrayList<Object>();
        IdentityHashMap<Object, Boolean> seen = new IdentityHashMap<Object, Boolean>();
        if (tabRegistry instanceof Iterable<?>) {
            for (Object tab : (Iterable<?>) tabRegistry) {
                if (tab != null && seen.put(tab, Boolean.TRUE) == null) {
                    out.add(tab);
                }
            }
            if (!out.isEmpty()) {
                return out;
            }
        }
        if (clsTabs != null) {
            Method allTabs = findMappedMethod(syms, clsTabs, MC_CREATIVE_MODE_TABS, "allTabs",
                "()Ljava/util/List;", true, new Class<?>[0]);
            if (allTabs == null) {
                allTabs = findMappedMethod(syms, clsTabs, MC_CREATIVE_MODE_TABS, "tabs",
                    "()Ljava/util/List;", true, new Class<?>[0]);
            }
            if (allTabs != null) {
                try {
                    Object res = allTabs.invoke(null);
                    if (res instanceof Iterable<?>) {
                        for (Object tab : (Iterable<?>) res) {
                            if (tab != null && seen.put(tab, Boolean.TRUE) == null) {
                                out.add(tab);
                            }
                        }
                    }
                } catch (Throwable t) {
                    rethrowIfFatal(t);
                    warn(diag, DIAG_POPULATE_WARN, "Failed calling CreativeModeTabs.allTabs(): " + t);
                }
            }
        }
        return out;
    }

    private static ModernTabTargets classifyModernTabs(
        SymbolTable syms,
        List<Object> allTabs,
        Object tabRegistry,
        Method regGetKey,
        Class<?> clsTabs,
        Class<?> clsTab,
        HostDiagRing diag
    ) {
        ModernTabTargets targets = new ModernTabTargets();
        if (clsTabs != null && clsTab != null) {
            Method searchMethod = findMappedMethod(syms, clsTabs, MC_CREATIVE_MODE_TABS, "searchTab",
                "()L" + MC_CREATIVE_MODE_TAB + ";", true, new Class<?>[0]);
            if (searchMethod != null) {
                try {
                    targets.search = searchMethod.invoke(null);
                } catch (Throwable t) {
                    rethrowIfFatal(t);
                    warn(diag, DIAG_POPULATE_WARN, "CreativeModeTabs.searchTab() threw: " + t);
                }
            }
        }

        Object firstCategory = null;
        for (int i = 0; i < allTabs.size(); i++) {
            Object tab = allTabs.get(i);
            String path = null;
            if (tabRegistry != null && regGetKey != null) {
                try {
                    Object key = regGetKey.invoke(tabRegistry, tab);
                    if (key != null) {
                        path = stripNamespace(key.toString());
                    }
                } catch (Throwable t) {
                    rethrowIfFatal(t);
                    warn(diag, DIAG_POPULATE_WARN, "Registry.getKey failed for CreativeModeTab: " + t);
                }
            }
            if (TAB_SEARCH.equals(path) || tab == targets.search) {
                targets.search = tab;
                continue;
            }
            if (TAB_HOTBAR.equals(path) || TAB_INVENTORY.equals(path) || TAB_OP_BLOCKS.equals(path)) {
                continue;
            }
            if (firstCategory == null) {
                firstCategory = tab;
            }
            if (TAB_FUNCTIONAL.equals(path)) {
                targets.functional = tab;
            } else if (TAB_BUILDING.equals(path)) {
                targets.building = tab;
            } else if (TAB_REDSTONE.equals(path)) {
                targets.redstone = tab;
            } else if (TAB_TOOLS.equals(path)) {
                targets.tools = tab;
            } else if (TAB_COMBAT.equals(path)) {
                targets.combat = tab;
            } else if (TAB_FOOD.equals(path)) {
                targets.food = tab;
            } else if (TAB_INGREDIENTS.equals(path)) {
                targets.ingredients = tab;
            }
        }
        targets.fallback = firstNonNull(
            targets.functional, targets.building, targets.ingredients, targets.tools, firstCategory);
        return targets;
    }

    private static final class ModernTabTargets {
        Object functional;
        Object building;
        Object redstone;
        Object tools;
        Object combat;
        Object food;
        Object ingredients;
        Object search;
        Object fallback;

        Object choose(boolean isBlockItem, ItemDef88 def) {
            if (isBlockItem) {
                return firstNonNull(functional, building, redstone, fallback);
            }
            if (def != null) {
                switch (def.category) {
                    case ItemDef88.ITEM_WEAPON:
                    case ItemDef88.ITEM_ARMOR:
                    case ItemDef88.ITEM_BOW:
                    case ItemDef88.ITEM_SHIELD:
                        return firstNonNull(combat, fallback);
                    case ItemDef88.ITEM_TOOL:
                    case ItemDef88.ITEM_BUCKET:
                    case ItemDef88.ITEM_DISK:
                        return firstNonNull(tools, fallback);
                    case ItemDef88.ITEM_UPGRADE:
                        return firstNonNull(tools, ingredients, fallback);
                    case ItemDef88.ITEM_FOOD:
                        return firstNonNull(food, fallback);
                    default:
                        return firstNonNull(ingredients, tools, fallback);
                }
            }
            return firstNonNull(ingredients, functional, fallback);
        }
    }

    private static final class TabLayout {
        final Field displayItemsField;
        final Field displayItemsSearchField;
        final Field generatorField;
        final Class<?> generatorInterface;
        final Method generatorAcceptMethod;
        final Class<?> paramsType;
        final Method outputAcceptStack;
        final Method outputAcceptStackVis;
        final Object defaultTabVisibility;

        TabLayout(
            Field displayItemsField,
            Field displayItemsSearchField,
            Field generatorField,
            Class<?> generatorInterface,
            Method generatorAcceptMethod,
            Class<?> paramsType,
            Method outputAcceptStack,
            Method outputAcceptStackVis,
            Object defaultTabVisibility
        ) {
            this.displayItemsField = displayItemsField;
            this.displayItemsSearchField = displayItemsSearchField;
            this.generatorField = generatorField;
            this.generatorInterface = generatorInterface;
            this.generatorAcceptMethod = generatorAcceptMethod;
            this.paramsType = paramsType;
            this.outputAcceptStack = outputAcceptStack;
            this.outputAcceptStackVis = outputAcceptStackVis;
            this.defaultTabVisibility = defaultTabVisibility;
        }

        static TabLayout inspect(SymbolTable syms, Class<?> clsTab, Class<?> clsItemStack, HostDiagRing diag) {
            Field display = findMappedField(syms, clsTab, MC_CREATIVE_MODE_TAB, "displayItems", false);
            Field search = findMappedField(syms, clsTab, MC_CREATIVE_MODE_TAB, "displayItemsSearchTab", false);
            Field gen = findMappedField(syms, clsTab, MC_CREATIVE_MODE_TAB, "displayItemsGenerator", false);

            for (Class<?> c = clsTab; c != null && c != Object.class; c = c.getSuperclass()) {
                Field[] fields = c.getDeclaredFields();
                for (int i = 0; i < fields.length; i++) {
                    Field f = fields[i];
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    Class<?> ft = f.getType();
                    if (search == null && Set.class.isAssignableFrom(ft)) {
                        search = f;
                    } else if (display == null && ft == Collection.class) {
                        display = f;
                    } else if (display == null && List.class.isAssignableFrom(ft)) {
                        display = f;
                    }
                }
            }
            if (display == null && search != null) {
                display = search;
                search = null;
            }
            tryMakeAccessible(display, diag);
            tryMakeAccessible(search, diag);

            Class<?> genIface = null;
            Method genAccept = null;
            Class<?> paramsType = null;
            Method outStack = null;
            Method outStackVis = null;
            Object defaultVis = null;

            if (gen == null) {
                for (Class<?> c = clsTab; c != null && c != Object.class; c = c.getSuperclass()) {
                    Field[] fields = c.getDeclaredFields();
                    for (int i = 0; i < fields.length; i++) {
                        Field f = fields[i];
                        if (Modifier.isStatic(f.getModifiers())) {
                            continue;
                        }
                        Method sam = findTwoArgVoidSam(f.getType());
                        if (sam != null && sam.getParameterTypes()[1].isInterface()) {
                            gen = f;
                            genIface = f.getType();
                            genAccept = sam;
                            break;
                        }
                    }
                    if (gen != null) {
                        break;
                    }
                }
            } else {
                genIface = gen.getType();
                genAccept = findTwoArgVoidSam(genIface);
            }

            if (gen != null && genIface != null && genAccept != null) {
                tryMakeAccessible(gen, diag);
                paramsType = genAccept.getParameterTypes()[0];
                Class<?> outIface = genAccept.getParameterTypes()[1];
                if (clsItemStack != null) {
                    outStack = findUniquePublicMethodBySig(outIface, void.class, new Class<?>[] { clsItemStack });
                    Method[] oms = outIface.getMethods();
                    for (int i = 0; i < oms.length; i++) {
                        Method m = oms[i];
                        if (!Modifier.isStatic(m.getModifiers())
                            && m.getReturnType() == void.class
                            && m.getParameterCount() == 2
                            && m.getParameterTypes()[0] == clsItemStack
                            && m.getParameterTypes()[1].isEnum()) {
                            outStackVis = m;
                            Object[] constants = m.getParameterTypes()[1].getEnumConstants();
                            if (constants != null && constants.length > 0) {
                                // Ordinal 0 is PARENT_AND_SEARCH_TABS in both 1.21.1 and 26.1.2.
                                defaultVis = constants[0];
                            }
                            break;
                        }
                    }
                }
            }

            return new TabLayout(display, search, gen, genIface, genAccept, paramsType, outStack, outStackVis, defaultVis);
        }

        private static Method findTwoArgVoidSam(Class<?> type) {
            if (!type.isInterface() || type.getName().startsWith("java.")) {
                return null;
            }
            Method sam = null;
            Method[] methods = type.getMethods();
            for (int i = 0; i < methods.length; i++) {
                Method m = methods[i];
                if (!Modifier.isAbstract(m.getModifiers()) || isObjectMethod(m)) {
                    continue;
                }
                if (sam != null) {
                    return null;
                }
                sam = m;
            }
            if (sam != null && sam.getReturnType() == void.class && sam.getParameterCount() == 2) {
                return sam;
            }
            return null;
        }
    }

    private static final class AppendingGeneratorHandler implements InvocationHandler {
        private final Object delegate;
        private final Method acceptMethod;
        private final Method outputAcceptStack;
        private final Method outputAcceptStackVis;
        private final Object defaultTabVisibility;
        private final Class<?> clsItemStack;
        private final MethodHandle stackGetItem;
        private final StackFactory stackFactory;
        private final HostDiagRing diag;

        private final Object lock = new Object();
        private final List<Object> extraItems = new ArrayList<Object>();
        private final IdentityHashMap<Object, Boolean> seen = new IdentityHashMap<Object, Boolean>();

        AppendingGeneratorHandler(
            Object delegate,
            Method acceptMethod,
            Method outputAcceptStack,
            Method outputAcceptStackVis,
            Object defaultTabVisibility,
            Class<?> clsItemStack,
            MethodHandle stackGetItem,
            StackFactory stackFactory,
            HostDiagRing diag
        ) {
            this.delegate = delegate;
            this.acceptMethod = acceptMethod;
            this.outputAcceptStack = outputAcceptStack;
            this.outputAcceptStackVis = outputAcceptStackVis;
            this.defaultTabVisibility = defaultTabVisibility;
            this.clsItemStack = clsItemStack;
            this.stackGetItem = stackGetItem;
            this.stackFactory = stackFactory;
            this.diag = diag;
        }

        List<Object> addItems(List<Object> candidates) {
            List<Object> added = new ArrayList<Object>();
            synchronized (lock) {
                for (int i = 0; i < candidates.size(); i++) {
                    Object item = candidates.get(i);
                    if (item != null && seen.put(item, Boolean.TRUE) == null) {
                        extraItems.add(item);
                        added.add(item);
                    }
                }
            }
            return added;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (method.getDeclaringClass() == Object.class) {
                String name = method.getName();
                if ("equals".equals(name)) {
                    return Boolean.valueOf(proxy == (args != null && args.length == 1 ? args[0] : null));
                }
                if ("hashCode".equals(name)) {
                    return Integer.valueOf(System.identityHashCode(proxy));
                }
                if ("toString".equals(name)) {
                    return "MarrowCreativeGeneratorProxy(" + delegate + ")";
                }
            }
            Object result;
            try {
                result = method.invoke(delegate, args);
            } catch (InvocationTargetException e) {
                throw e.getTargetException();
            }
            if (args != null && args.length == 2
                && method.getName().equals(acceptMethod.getName())
                && args[1] != null) {
                emitExtras(args[1]);
            }
            return result;
        }

        private void emitExtras(Object output) {
            List<Object> snapshot;
            synchronized (lock) {
                if (extraItems.isEmpty()) {
                    return;
                }
                snapshot = new ArrayList<Object>(extraItems);
            }
            IdentityHashMap<Object, Boolean> existing = inspectOutputExistingItems(
                output, clsItemStack, stackGetItem, diag);
            for (int i = 0; i < snapshot.size(); i++) {
                Object item = snapshot.get(i);
                if (existing.containsKey(item)) {
                    continue;
                }
                try {
                    Object stack = stackFactory.create(item, diag);
                    if (stack == null) {
                        continue;
                    }
                    if (outputAcceptStackVis != null && defaultTabVisibility != null) {
                        outputAcceptStackVis.invoke(output, stack, defaultTabVisibility);
                    } else if (outputAcceptStack != null) {
                        outputAcceptStack.invoke(output, stack);
                    }
                    existing.put(item, Boolean.TRUE);
                } catch (Throwable t) {
                    rethrowIfFatal(t);
                    warn(diag, DIAG_POPULATE_WARN,
                        "Failed emitting Creative item " + item.getClass().getName() + " into tab output: " + t);
                }
            }
        }
    }

    private static IdentityHashMap<Object, Boolean> inspectOutputExistingItems(
        Object output,
        Class<?> clsItemStack,
        MethodHandle stackGetItem,
        HostDiagRing diag
    ) {
        IdentityHashMap<Object, Boolean> present = new IdentityHashMap<Object, Boolean>();
        for (Class<?> c = output.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            Field[] fields = c.getDeclaredFields();
            for (int i = 0; i < fields.length; i++) {
                Field f = fields[i];
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Class<?> ft = f.getType();
                if (ft == Collection.class || List.class.isAssignableFrom(ft)) {
                    try {
                        makeAccessible(f);
                        Object val = f.get(output);
                        if (val instanceof Collection<?>) {
                            present.putAll(collectPresentItems((Collection<?>) val, clsItemStack, stackGetItem, diag));
                        }
                    } catch (Throwable t) {
                        rethrowIfFatal(t);
                        warn(diag, DIAG_POPULATE_WARN,
                            "Could not inspect Creative output collection field " + f.getName() + ": " + t);
                    }
                }
            }
        }
        return present;
    }

    private static IdentityHashMap<Object, Boolean> collectPresentItems(
        Collection<?> col,
        Class<?> clsItemStack,
        MethodHandle stackGetItem,
        HostDiagRing diag
    ) {
        IdentityHashMap<Object, Boolean> present = new IdentityHashMap<Object, Boolean>();
        for (Object elem : col) {
            if (elem == null) {
                continue;
            }
            if (clsItemStack != null && clsItemStack.isInstance(elem) && stackGetItem != null) {
                try {
                    Object item = stackGetItem.invoke(elem);
                    if (item != null) {
                        present.put(item, Boolean.TRUE);
                    }
                } catch (Throwable t) {
                    rethrowIfFatal(t);
                    warn(diag, DIAG_POPULATE_WARN, "ItemStack.getItem() failed while scanning tab: " + t);
                }
            } else {
                present.put(elem, Boolean.TRUE);
            }
        }
        return present;
    }

    private static final class StackFactory {
        private final Class<?> clsItem;
        private final MethodHandle getDefaultInstance;
        private final Constructor<?> ctorItemLike;
        private final Constructor<?> ctorItemLikeCount;
        private final MethodHandle isEmpty;
        private final Object emptyStack;
        private final MethodHandle asItem;

        private StackFactory(
            Class<?> clsItem,
            MethodHandle getDefaultInstance,
            Constructor<?> ctorItemLike,
            Constructor<?> ctorItemLikeCount,
            MethodHandle isEmpty,
            Object emptyStack,
            MethodHandle asItem
        ) {
            this.clsItem = clsItem;
            this.getDefaultInstance = getDefaultInstance;
            this.ctorItemLike = ctorItemLike;
            this.ctorItemLikeCount = ctorItemLikeCount;
            this.isEmpty = isEmpty;
            this.emptyStack = emptyStack;
            this.asItem = asItem;
        }

        static StackFactory bind(
            SymbolTable syms,
            Class<?> clsItem,
            Class<?> clsItemLike,
            Class<?> clsItemStack,
            HostDiagRing diag
        ) {
            if (clsItemStack == null) {
                return null;
            }
            MethodHandle defInst = null;
            if (clsItem != null) {
                Method m = findMappedMethod(syms, clsItem, MC_ITEM, "getDefaultInstance",
                    "()L" + MC_ITEM_STACK + ";", false, new Class<?>[0]);
                if (m == null) {
                    m = findUniqueMethodBySig(clsItem, false, clsItemStack, new Class<?>[0]);
                }
                defInst = unreflectOpt(m, diag);
            }
            Class<?> param = clsItemLike != null ? clsItemLike : clsItem;
            Constructor<?> c1 = null;
            Constructor<?> c2 = null;
            if (param != null) {
                c1 = findCtor(clsItemStack, param);
                c2 = findCtor(clsItemStack, param, int.class);
            }
            if (c1 == null && clsItem != null && clsItem != param) {
                c1 = findCtor(clsItemStack, clsItem);
            }
            if (c2 == null && clsItem != null && clsItem != param) {
                c2 = findCtor(clsItemStack, clsItem, int.class);
            }
            if (defInst == null && c1 == null && c2 == null) {
                return null;
            }
            Method mEmpty = findMappedMethod(syms, clsItemStack, MC_ITEM_STACK, "isEmpty",
                "()Z", false, new Class<?>[0]);
            MethodHandle mhEmpty = unreflectOpt(mEmpty, diag);
            Object empty = readMappedStaticField(syms, clsItemStack, MC_ITEM_STACK, "EMPTY", diag);
            MethodHandle mhAsItem = null;
            if (clsItemLike != null && clsItem != null) {
                Method mAs = findMappedMethod(syms, clsItemLike, MC_ITEM_LIKE, "asItem",
                    "()L" + MC_ITEM + ";", false, new Class<?>[0]);
                if (mAs == null) {
                    mAs = findUniqueMethodBySig(clsItemLike, false, clsItem, new Class<?>[0]);
                }
                mhAsItem = unreflectOpt(mAs, diag);
            }
            return new StackFactory(clsItem, defInst, c1, c2, mhEmpty, empty, mhAsItem);
        }

        Object create(Object item, HostDiagRing diag) {
            try {
                Object stack = null;
                if (getDefaultInstance != null && clsItem != null && clsItem.isInstance(item)) {
                    stack = getDefaultInstance.invoke(item);
                }
                if (stack == null && ctorItemLike != null && ctorItemLike.getParameterTypes()[0].isInstance(item)) {
                    stack = ctorItemLike.newInstance(item);
                }
                if (stack == null && ctorItemLikeCount != null
                    && ctorItemLikeCount.getParameterTypes()[0].isInstance(item)) {
                    stack = ctorItemLikeCount.newInstance(item, Integer.valueOf(1));
                }
                if (stack == null || stack == emptyStack) {
                    return null;
                }
                if (isEmpty != null && (boolean) isEmpty.invoke(stack)) {
                    return null;
                }
                return stack;
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(diag, DIAG_POPULATE_WARN,
                    "Failed constructing ItemStack for " + item.getClass().getName() + ": " + t);
                return null;
            }
        }
    }

    private static Object unwrapItem(
        Object raw,
        Class<?> clsItem,
        Class<?> clsItemLike,
        Class<?> clsItemStack,
        MethodHandle stackGetItem,
        StackFactory stackFactory,
        HostDiagRing diag
    ) {
        if (raw == null) {
            return null;
        }
        try {
            if (clsItemStack != null && clsItemStack.isInstance(raw) && stackGetItem != null) {
                Object inner = stackGetItem.invoke(raw);
                return inner != null ? inner : null;
            }
            if (clsItem != null && clsItem.isInstance(raw)) {
                return raw;
            }
            if (clsItemLike != null && clsItemLike.isInstance(raw)) {
                if (stackFactory.asItem != null) {
                    return stackFactory.asItem.invoke(raw);
                }
                return raw;
            }
            return null;
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_POPULATE_WARN,
                "Failed unwrapping item from " + raw.getClass().getName() + ": " + t);
            return null;
        }
    }

    private static MethodHandle bindStackGetItem(
        SymbolTable syms,
        Class<?> clsStack,
        String mojangStack,
        Class<?> clsItem,
        String mojangItem,
        HostDiagRing diag
    ) {
        if (clsStack == null || clsItem == null) {
            return null;
        }
        Method m = findMappedMethod(syms, clsStack, mojangStack, "getItem",
            "()L" + mojangItem + ";", false, new Class<?>[0]);
        if (m == null) {
            m = findUniqueMethodBySig(clsStack, false, clsItem, new Class<?>[0]);
        }
        return unreflectOpt(m, diag);
    }

    // -------------------------------------------------------------------------
    // Reflection & SymbolTable utilities (zero hardcoded obfuscated literals)
    // -------------------------------------------------------------------------

    private static ItemDef88 readItemDef(Object obj) {
        if (obj == null) {
            return null;
        }
        try {
            Field f = obj.getClass().getField(ProxyBlockFactory.FIELD_DEF_ID);
            if (f.getType() == int.class && !Modifier.isStatic(f.getModifiers())) {
                int defId = f.getInt(obj);
                if (defId >= 0) {
                    return ProxyItemFactory.getItemDef(defId);
                }
            }
        } catch (NoSuchFieldException | IllegalAccessException notProxyItem) {
            // Non-proxy Item instances do not declare marrowDefId; route via BlockItem/default.
        }
        return null;
    }

    private static Class<?> loadMappedClass(SymbolTable syms, ClassLoader cl, String mojangInternal) {
        String runtime = syms.findClass(mojangInternal);
        if (runtime == null || runtime.isEmpty()) {
            return null;
        }
        String binary = runtime.replace('/', '.');
        try {
            return Class.forName(binary, false, cl);
        } catch (ClassNotFoundException | LinkageError notFound) {
            return null;
        }
    }

    private static Field findMappedField(
        SymbolTable syms,
        Class<?> owner,
        String mojangOwner,
        String mojangName,
        boolean expectStatic
    ) {
        if (owner == null) {
            return null;
        }
        SymbolTable.Entry entry = syms.findField(mojangOwner, mojangName);
        if (entry == null || entry.name() == null || entry.name().isEmpty()) {
            return null;
        }
        String name = entry.name();
        for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                if (Modifier.isStatic(f.getModifiers()) == expectStatic) {
                    return f;
                }
            } catch (NoSuchFieldException miss) {
                // Continue walking superclass chain.
            }
        }
        return null;
    }

    private static Object readMappedStaticField(
        SymbolTable syms,
        Class<?> owner,
        String mojangOwner,
        String mojangName,
        HostDiagRing diag
    ) {
        Field f = findMappedField(syms, owner, mojangOwner, mojangName, true);
        if (f == null) {
            return null;
        }
        try {
            makeAccessible(f);
            return f.get(null);
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_POPULATE_WARN,
                "Failed reading static field " + mojangOwner + "." + mojangName + ": " + t);
            return null;
        }
    }

    private static Method findMappedMethod(
        SymbolTable syms,
        Class<?> owner,
        String mojangOwner,
        String mojangName,
        String mojangDesc,
        boolean expectStatic,
        Class<?>[] paramTypes
    ) {
        if (owner == null) {
            return null;
        }
        SymbolTable.Entry entry = syms.findMethod(mojangOwner, mojangName, mojangDesc);
        if (entry == null || entry.name() == null || entry.name().isEmpty()) {
            return null;
        }
        String name = entry.name();
        for (Class<?> c = owner; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, paramTypes);
                if (Modifier.isStatic(m.getModifiers()) == expectStatic) {
                    tryMakeAccessible(m);
                    return m;
                }
            } catch (NoSuchMethodException miss) {
                // Continue walking hierarchy.
            }
        }
        if (owner.isInterface()) {
            try {
                Method m = owner.getMethod(name, paramTypes);
                if (Modifier.isStatic(m.getModifiers()) == expectStatic) {
                    tryMakeAccessible(m);
                    return m;
                }
            } catch (NoSuchMethodException miss) {
                return null;
            }
        }
        return null;
    }

    private static Method findUniqueMethodBySig(
        Class<?> owner,
        boolean expectStatic,
        Class<?> returnType,
        Class<?>[] paramTypes
    ) {
        if (owner == null) {
            return null;
        }
        Map<String, Method> found = new LinkedHashMap<String, Method>();
        for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
            collectMatchingMethods(c.getDeclaredMethods(), expectStatic, false, returnType, paramTypes, found);
        }
        if (owner.isInterface()) {
            collectMatchingMethods(owner.getMethods(), expectStatic, false, returnType, paramTypes, found);
        }
        if (found.size() == 1) {
            Method m = found.values().iterator().next();
            tryMakeAccessible(m);
            return m;
        }
        return null;
    }

    private static Method findUniquePublicMethodBySig(
        Class<?> owner,
        Class<?> returnType,
        Class<?>[] paramTypes
    ) {
        if (owner == null) {
            return null;
        }
        Map<String, Method> found = new LinkedHashMap<String, Method>();
        collectMatchingMethods(owner.getMethods(), false, true, returnType, paramTypes, found);
        if (found.size() == 1) {
            Method m = found.values().iterator().next();
            tryMakeAccessible(m);
            return m;
        }
        return null;
    }

    private static void collectMatchingMethods(
        Method[] methods,
        boolean expectStatic,
        boolean publicOnly,
        Class<?> returnType,
        Class<?>[] paramTypes,
        Map<String, Method> found
    ) {
        for (int i = 0; i < methods.length; i++) {
            Method m = methods[i];
            int mod = m.getModifiers();
            if (m.isSynthetic() || m.isBridge() || Modifier.isStatic(mod) != expectStatic) {
                continue;
            }
            if (publicOnly && !Modifier.isPublic(mod)) {
                continue;
            }
            if (m.getReturnType() != returnType || m.getParameterCount() != paramTypes.length) {
                continue;
            }
            Class<?>[] pt = m.getParameterTypes();
            boolean match = true;
            for (int j = 0; j < paramTypes.length; j++) {
                if (pt[j] != paramTypes[j]) {
                    match = false;
                    break;
                }
            }
            if (match) {
                found.putIfAbsent(m.getName(), m);
            }
        }
    }

    private static Constructor<?> findCtor(Class<?> owner, Class<?>... params) {
        try {
            Constructor<?> c = owner.getDeclaredConstructor(params);
            c.setAccessible(true);
            return c;
        } catch (NoSuchMethodException | RuntimeException miss) {
            return null;
        }
    }

    private static MethodHandle unreflectOpt(Method m, HostDiagRing diag) {
        if (m == null) {
            return null;
        }
        try {
            tryMakeAccessible(m);
            return MethodHandles.lookup().unreflect(m);
        } catch (IllegalAccessException | RuntimeException e) {
            warn(diag, DIAG_POPULATE_WARN, "Could not unreflect method " + m.getName() + ": " + e);
            return null;
        }
    }

    private static void makeAccessible(Field f) {
        if (!Modifier.isPublic(f.getModifiers()) || !Modifier.isPublic(f.getDeclaringClass().getModifiers())
            || Modifier.isFinal(f.getModifiers())) {
            f.setAccessible(true);
        }
    }

    private static void tryMakeAccessible(Field f, HostDiagRing diag) {
        if (f == null) {
            return;
        }
        try {
            makeAccessible(f);
        } catch (RuntimeException e) {
            warn(diag, DIAG_POPULATE_WARN, "Could not make field " + f.getName() + " accessible: " + e);
        }
    }

    private static void tryMakeAccessible(Method m) {
        if (m != null && (!Modifier.isPublic(m.getModifiers())
            || !Modifier.isPublic(m.getDeclaringClass().getModifiers()))) {
            m.setAccessible(true);
        }
    }

    private static boolean isObjectMethod(Method m) {
        if (m.getDeclaringClass() == Object.class) {
            return true;
        }
        String n = m.getName();
        int pc = m.getParameterCount();
        return (pc == 0 && ("toString".equals(n) || "hashCode".equals(n)))
            || (pc == 1 && "equals".equals(n) && m.getParameterTypes()[0] == Object.class);
    }

    private static Class<?> commonBaseClass(List<Object> items) {
        Class<?> base = items.get(0).getClass();
        while (base.isAnonymousClass() && base.getSuperclass() != null && base.getSuperclass() != Object.class) {
            base = base.getSuperclass();
        }
        for (int i = 1; i < items.size(); i++) {
            Class<?> c = items.get(i).getClass();
            while (!base.isAssignableFrom(c) && base.getSuperclass() != null) {
                base = base.getSuperclass();
            }
        }
        return base;
    }

    private static ClassLoader inferClassLoader(List<Object> items) {
        if (items != null) {
            for (int i = 0; i < items.size(); i++) {
                Object o = items.get(i);
                if (o != null && o.getClass().getClassLoader() != null) {
                    return o.getClass().getClassLoader();
                }
            }
        }
        ClassLoader ctx = Thread.currentThread().getContextClassLoader();
        return ctx != null ? ctx : CreativeTabBridge.class.getClassLoader();
    }

    private static List<Object> deduplicateByIdentity(List<Object> items) {
        List<Object> out = new ArrayList<Object>(items.size());
        IdentityHashMap<Object, Boolean> seen = new IdentityHashMap<Object, Boolean>(items.size());
        for (int i = 0; i < items.size(); i++) {
            Object o = items.get(i);
            if (o != null && seen.put(o, Boolean.TRUE) == null) {
                out.add(o);
            }
        }
        return out;
    }

    private static String stripNamespace(String id) {
        if (id == null) {
            return null;
        }
        int colon = id.indexOf(':');
        return colon >= 0 ? id.substring(colon + 1) : id;
    }

    private static Object firstNonNull(Object... vals) {
        for (int i = 0; i < vals.length; i++) {
            if (vals[i] != null) {
                return vals[i];
            }
        }
        return null;
    }

    private static void rethrowIfFatal(Throwable t) {
        Throwable cur = t;
        for (int depth = 0; cur instanceof InvocationTargetException && depth < 16; depth++) {
            cur = ((InvocationTargetException) cur).getTargetException();
        }
        if (cur instanceof VirtualMachineError) {
            throw (VirtualMachineError) cur;
        }
    }

    private static void info(HostDiagRing diag, String code, String message) {
        if (diag != null) {
            diag.info(code, message);
        }
    }

    private static void warn(HostDiagRing diag, String code, String message) {
        if (diag != null) {
            diag.warn(code, message);
        }
    }
}