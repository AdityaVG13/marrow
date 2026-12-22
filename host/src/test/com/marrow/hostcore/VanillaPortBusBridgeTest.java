package com.marrow.hostcore;

import com.marrow.hostcore.VanillaPortBusBridge.ContainerOps;
import com.marrow.hostcore.VanillaPortBusBridge.ContainerResolver;
import com.marrow.hostcore.VanillaPortBusBridge.ContainerSummary;
import com.marrow.hostcore.VanillaPortBusBridge.DeltaListener;
import com.marrow.hostcore.VanillaPortBusBridge.EndpointKey;
import com.marrow.hostcore.VanillaPortBusBridge.InventoryDelta;
import com.marrow.hostcore.VanillaPortBusBridge.ItemResolver;
import com.marrow.hostcore.VanillaPortBusBridge.ReflectiveContainerOps;
import com.marrow.hostcore.VanillaPortBusBridge.RejectReason;
import com.marrow.hostcore.VanillaPortBusBridge.SlotDelta;
import com.marrow.hostcore.VanillaPortBusBridge.StackEntry;
import com.marrow.hostcore.VanillaPortBusBridge.StorageTransferRequest;
import com.marrow.hostcore.VanillaPortBusBridge.TransferResult;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;

/**
 * Pure Java 8 test suite for {@link VanillaPortBusBridge}.
 *
 * <p>Covers 27-slot Chests, 54-slot Double Chests, Barrels, Hoppers, Dispensers,
 * 3-slot Furnaces (face-aware {@code UP}/{@code NORTH}/{@code DOWN}), Shulker-in-Shulker
 * rejection, {@code simulate == true} zero mutation, partial-stack merge, {@code exactMeta}
 * separation via {@link ComponentInternBridge}, {@code maxStack} limits (1/16/64 and
 * container-capped), {@code setChanged}/{@code markDirty} only on mutation, Marrow
 * {@code ProxyBlock}/{@code ProxyTile} skipping, {@link InventoryDelta} tracking,
 * {@link SymbolTable} {@code MethodHandle} binding for 1.7.10, 1.21.1, and 26.1.2,
 * {@code CMD_STORAGE_TRANSFER} decoding, and exact item conservation across 1,500
 * randomized operations.
 */
public final class VanillaPortBusBridgeTest {
    private static int passed;
    private static int failed;

    private VanillaPortBusBridgeTest() {}

    public static void main(String[] args) throws Throwable {
        testChest27AndPartialStackMerge();
        testDoubleChest54AndCommonContainers();
        testFurnaceSidedFacesAndBuggySlots();
        testSimulateZeroMutation();
        testExactMetaSeparation();
        testMaxStackLimits();
        testShulkerInShulkerRejection();
        testSetChangedOnlyOnMutation();
        testProxyBlockAndProxyTileSkipped();
        testInventoryDeltaDetectionAndPortMirrorSync();
        testNonEmptyMetaRejectedWithoutSerializer();
        testReflectiveBinding121Obfuscated();
        testReflectiveMinimal121BuiltinProfile();
        testReflectiveBinding2612();
        testReflectiveBinding1710Obfuscated();
        testReflectiveIdentityMissingClasses();
        testStorageTransferRequestCodec();
        testRandomConservation1500Ops();
        testN10SimulateLootChestAndInternBridgeReadOnly();
        testHardeningAndAntiDupeRollback();
        testOmittedSerializerSkipsUnreadableStacks();
        testTrackedAndTemporaryMetaRefsBalanced();
        testKeyedTransferFlushesExternalEditsBeforeRefresh();
        testKeyedTransferRejectsOnPreTransferPollReadFailure();
        testEpochStackSerializerOwningVsReadOnly();
        testTrackedEndpointsAtUntrackChunkAndForceRepublish();

        System.out.println("[VanillaPortBusBridgeTest] passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    // -------------------------------------------------------------------------
    // Assertion helpers
    // -------------------------------------------------------------------------

    private static void check(boolean cond, String msg) {
        if (cond) {
            passed++;
        } else {
            failed++;
            System.err.println("FAIL: " + msg);
            new Throwable(msg).printStackTrace(System.err);
        }
    }

    private static void eq(long expected, long actual, String msg) {
        check(expected == actual, msg + " (expected=" + expected + ", actual=" + actual + ")");
    }

    private static void eq(Object expected, Object actual, String msg) {
        check(Objects.equals(expected, actual), msg + " (expected=" + expected + ", actual=" + actual + ")");
    }

    private static void eqInts(int[] expected, int[] actual, String msg) {
        check(Arrays.equals(expected, actual),
            msg + " (expected=" + Arrays.toString(expected) + ", actual=" + Arrays.toString(actual) + ")");
    }

    // -------------------------------------------------------------------------
    // In-memory mock model for direct ContainerOps tests
    // -------------------------------------------------------------------------

    private static final class MockStack {
        final String itemId;
        final int count;
        final int maxStack;
        final byte[] mcp1; // null when plain

        MockStack(String itemId, int count, int maxStack, byte[] mcp1) {
            this.itemId = itemId;
            this.count = count;
            this.maxStack = maxStack;
            this.mcp1 = mcp1 != null ? mcp1.clone() : null;
        }

        boolean isEmpty() {
            return count <= 0 || itemId == null || itemId.isEmpty();
        }
    }

    private interface MockContainer {
        int size();
        MockStack get(int slot);
        void set(int slot, MockStack stack);
        int maxStack();
        boolean canPlace(int slot, MockStack stack);
        boolean isSided();
        int[] slotsForFace(int face);
        boolean canPlaceThroughFace(int slot, MockStack stack, int face);
        boolean canTakeThroughFace(int slot, MockStack stack, int face);
        void markChanged();
        int changedCount();
    }

    private static class SimpleMockContainer implements MockContainer {
        final MockStack[] slots;
        final int maxStack;
        int setCalls;
        int changedCalls;

        SimpleMockContainer(int size) {
            this(size, 64);
        }

        SimpleMockContainer(int size, int maxStack) {
            this.slots = new MockStack[size];
            this.maxStack = maxStack;
        }

        @Override public int size() { return slots.length; }
        @Override public MockStack get(int slot) { return slots[slot]; }
        @Override public void set(int slot, MockStack stack) {
            setCalls++;
            slots[slot] = (stack == null || stack.isEmpty()) ? null : stack;
        }
        @Override public int maxStack() { return maxStack; }
        @Override public boolean canPlace(int slot, MockStack stack) { return true; }
        @Override public boolean isSided() { return false; }
        @Override public int[] slotsForFace(int face) { return null; }
        @Override public boolean canPlaceThroughFace(int slot, MockStack stack, int face) { return true; }
        @Override public boolean canTakeThroughFace(int slot, MockStack stack, int face) { return true; }
        @Override public void markChanged() { changedCalls++; }
        @Override public int changedCount() { return changedCalls; }

        void putRaw(int slot, MockStack stack) {
            slots[slot] = (stack == null || stack.isEmpty()) ? null : stack;
        }
    }

    private static final class MockDoubleChest implements MockContainer {
        final SimpleMockContainer left;
        final SimpleMockContainer right;
        int changedCalls;

        MockDoubleChest(SimpleMockContainer left, SimpleMockContainer right) {
            this.left = left;
            this.right = right;
        }

        @Override public int size() { return left.size() + right.size(); }
        @Override public MockStack get(int slot) {
            return slot < left.size() ? left.get(slot) : right.get(slot - left.size());
        }
        @Override public void set(int slot, MockStack stack) {
            if (slot < left.size()) {
                left.set(slot, stack);
            } else {
                right.set(slot - left.size(), stack);
            }
        }
        @Override public int maxStack() { return left.maxStack(); }
        @Override public boolean canPlace(int slot, MockStack stack) { return true; }
        @Override public boolean isSided() { return false; }
        @Override public int[] slotsForFace(int face) { return null; }
        @Override public boolean canPlaceThroughFace(int slot, MockStack stack, int face) { return true; }
        @Override public boolean canTakeThroughFace(int slot, MockStack stack, int face) { return true; }
        @Override public void markChanged() {
            changedCalls++;
            left.markChanged();
            right.markChanged();
        }
        @Override public int changedCount() { return changedCalls; }
    }

    private static class MockFurnace extends SimpleMockContainer {
        private static final int[] SLOTS_UP = { 0 };
        private static final int[] SLOTS_DOWN = { 2, 1 };
        private static final int[] SLOTS_SIDES = { 1 };
        final boolean blastOnly;

        MockFurnace() {
            this(false);
        }

        MockFurnace(boolean blastOnly) {
            super(3, 64);
            this.blastOnly = blastOnly;
        }

        static boolean isFuel(MockStack stack) {
            if (stack == null || stack.isEmpty()) {
                return false;
            }
            return "minecraft:coal".equals(stack.itemId)
                || "minecraft:charcoal".equals(stack.itemId)
                || "minecraft:lava_bucket".equals(stack.itemId);
        }

        @Override
        public boolean canPlace(int slot, MockStack stack) {
            if (slot == 2) {
                return false;
            }
            if (slot == 1) {
                return isFuel(stack) || ("minecraft:bucket".equals(stack.itemId)
                    && (slots[1] == null || !"minecraft:bucket".equals(slots[1].itemId)));
            }
            if (blastOnly && "minecraft:beef".equals(stack.itemId)) {
                return false;
            }
            return true;
        }

        @Override public boolean isSided() { return true; }

        @Override
        public int[] slotsForFace(int face) {
            if (face == VanillaPortBusBridge.FACE_UP) {
                return SLOTS_UP;
            }
            if (face == VanillaPortBusBridge.FACE_DOWN) {
                return SLOTS_DOWN;
            }
            return SLOTS_SIDES;
        }

        @Override
        public boolean canPlaceThroughFace(int slot, MockStack stack, int face) {
            if (face == VanillaPortBusBridge.FACE_DOWN) {
                return false;
            }
            return canPlace(slot, stack);
        }

        @Override
        public boolean canTakeThroughFace(int slot, MockStack stack, int face) {
            if (face == VanillaPortBusBridge.FACE_DOWN && slot == 1) {
                return "minecraft:bucket".equals(stack.itemId) || "minecraft:water_bucket".equals(stack.itemId);
            }
            return true;
        }
    }

    private static final class MockShulkerBox extends SimpleMockContainer {
        MockShulkerBox() {
            super(27, 64);
        }

        @Override
        public boolean canPlace(int slot, MockStack stack) {
            return stack != null && stack.itemId != null && !stack.itemId.endsWith("shulker_box");
        }
    }

    private static final class MockProxyTile extends SimpleMockContainer {
        @SuppressWarnings("unused")
        public int marrowDefId = 42;

        MockProxyTile() {
            super(9, 64);
        }
    }

    private static final class MockWorld {
        final Map<String, Object> blocks = new HashMap<String, Object>();

        void put(int x, int y, int z, Object containerOrProxy) {
            blocks.put(x + "," + y + "," + z, containerOrProxy);
        }

        Object get(int x, int y, int z) {
            return blocks.get(x + "," + y + "," + z);
        }
    }

    private static final class MockOps implements ContainerOps {
        final Map<String, Integer> itemMaxStacks = new HashMap<String, Integer>();
        final Map<Long, String> hashToId = new HashMap<Long, String>();
        int copyCalls;
        int shrinkCalls;
        int failNextGetItemCalls;
        int skipIsProxyFailures;
        int failNextIsProxyCalls;

        MockOps() {
            registerItem("minecraft:cobblestone", 64);
            registerItem("minecraft:stone", 64);
            registerItem("minecraft:iron_ingot", 64);
            registerItem("minecraft:raw_iron", 64);
            registerItem("minecraft:coal", 64);
            registerItem("minecraft:charcoal", 64);
            registerItem("minecraft:diamond", 64);
            registerItem("minecraft:paper", 64);
            registerItem("minecraft:beef", 64);
            registerItem("minecraft:ender_pearl", 16);
            registerItem("minecraft:bucket", 16);
            registerItem("minecraft:lava_bucket", 1);
            registerItem("minecraft:water_bucket", 1);
            registerItem("minecraft:diamond_sword", 1);
            registerItem("minecraft:shulker_box", 1);
            registerItem("minecraft:blue_shulker_box", 1);
            registerItem("minecraft:red_shulker_box", 1);
        }

        void registerItem(String id, int maxStack) {
            itemMaxStacks.put(id, Integer.valueOf(maxStack));
            hashToId.put(Long.valueOf(Xxh64.hash(id)), id);
        }

        int maxStackFor(String id) {
            Integer v = itemMaxStacks.get(id);
            return v != null ? v.intValue() : 64;
        }

        ComponentInternBridge.StackSerializer<Object> serializer() {
            return new ComponentInternBridge.StackSerializer<Object>() {
                @Override
                public byte[] encodeComponents(Object stack) {
                    if (!(stack instanceof MockStack)) {
                        return null;
                    }
                    return ((MockStack) stack).mcp1;
                }

                @Override
                public Object decodeStack(long itemHash, int count, int metaId, byte[] canonicalMcp1) {
                    String id = hashToId.get(Long.valueOf(itemHash));
                    if (id == null) {
                        return null;
                    }
                    byte[] raw = (metaId == ComponentInternBridge.META_ID_EMPTY) ? null : canonicalMcp1;
                    return new MockStack(id, count, maxStackFor(id), raw);
                }
            };
        }

        @Override public boolean isProxy(Object obj) {
            if (skipIsProxyFailures > 0) {
                skipIsProxyFailures--;
                return VanillaPortBusBridge.isMarrowProxy(obj);
            }
            if (failNextIsProxyCalls > 0) {
                failNextIsProxyCalls--;
                throw new RuntimeException("transient proxy check failure");
            }
            return VanillaPortBusBridge.isMarrowProxy(obj);
        }

        @Override
        public Object resolveContainer(Object level, int x, int y, int z) {
            if (!(level instanceof MockWorld)) {
                return null;
            }
            Object o = ((MockWorld) level).get(x, y, z);
            if (o == null || isProxy(o)) {
                return null;
            }
            return o;
        }

        @Override public boolean isSided(Object c) { return ((MockContainer) c).isSided(); }
        @Override public int getContainerSize(Object c) { return ((MockContainer) c).size(); }
        @Override public int[] getSlotsForFace(Object c, int face) { return ((MockContainer) c).slotsForFace(face); }
        @Override public Object getItem(Object c, int slot) {
            if (failNextGetItemCalls > 0) {
                failNextGetItemCalls--;
                throw new RuntimeException("transient getItem failure");
            }
            return ((MockContainer) c).get(slot);
        }
        @Override public void setItem(Object c, int slot, Object stack) { ((MockContainer) c).set(slot, (MockStack) stack); }
        @Override public int getMaxStackSize(Object c) { return ((MockContainer) c).maxStack(); }
        @Override public boolean canPlaceItem(Object c, int slot, Object stack) { return ((MockContainer) c).canPlace(slot, (MockStack) stack); }
        @Override public boolean canPlaceItemThroughFace(Object c, int slot, Object stack, int face) { return ((MockContainer) c).canPlaceThroughFace(slot, (MockStack) stack, face); }
        @Override public boolean canTakeItemThroughFace(Object c, int slot, Object stack, int face) { return ((MockContainer) c).canTakeThroughFace(slot, (MockStack) stack, face); }
        @Override public void setChanged(Object c) { ((MockContainer) c).markChanged(); }
        @Override public boolean isStackEmpty(Object s) { return s == null || ((MockStack) s).isEmpty(); }
        @Override public int getStackCount(Object s) { return s == null ? 0 : ((MockStack) s).count; }
        @Override public int getStackMaxSize(Object s) { return s == null ? 64 : ((MockStack) s).maxStack; }

        @Override
        public Object copyStackWithCount(Object stack, int newCount) {
            copyCalls++;
            MockStack ms = (MockStack) stack;
            return new MockStack(ms.itemId, newCount, ms.maxStack, ms.mcp1);
        }

        @Override
        public int shrinkSlot(Object container, int slot, Object currentStack, int amount) {
            shrinkCalls++;
            return ContainerOps.super.shrinkSlot(container, slot, currentStack, amount);
        }

        @Override public String getStackItemId(Object s) { return s == null ? null : ((MockStack) s).itemId; }
        @Override public Object emptyStack() { return null; }

        @Override
        public Object createStack(String itemId, int count, int metaId, byte[] canonicalMcp1) {
            if (!itemMaxStacks.containsKey(itemId)) {
                return null;
            }
            if (metaId != ComponentInternBridge.META_ID_EMPTY && canonicalMcp1 == null) {
                return null;
            }
            return new MockStack(itemId, count, maxStackFor(itemId),
                metaId == ComponentInternBridge.META_ID_EMPTY ? null : canonicalMcp1);
        }
    }

    private static final ComponentInternBridge.StackSerializer<Object> PLAIN_STACK_SERIALIZER =
        new ComponentInternBridge.StackSerializer<Object>() {
            @Override public byte[] encodeComponents(Object stack) { return null; }
            @Override public Object decodeStack(long h, int c, int m, byte[] mcp1) { return null; }
        };

    private static final ComponentInternBridge.StackSerializer<Object> OBF_STACK_SERIALIZER =
        new ComponentInternBridge.StackSerializer<Object>() {
            @Override public byte[] encodeComponents(Object stack) { return ((ObfStack) stack).patch; }
            @Override public Object decodeStack(long h, int c, int m, byte[] mcp1) { return null; }
        };

    private static VanillaPortBusBridge newObfBridge(ContainerOps ops) {
        return new VanillaPortBusBridge(ops, new ComponentInternBridge(), OBF_STACK_SERIALIZER, null);
    }

    private static VanillaPortBusBridge newObfBridge(ContainerOps ops, HostDiagRing diag) {
        return new VanillaPortBusBridge(ops, new ComponentInternBridge(), OBF_STACK_SERIALIZER, diag);
    }

    private static VanillaPortBusBridge newMockBridge(MockOps ops, ComponentInternBridge cib, HostDiagRing diag) {
        return new VanillaPortBusBridge(ops, cib, ops.serializer(), diag);
    }

    private static byte[] makePatch(String name, int damage) {
        List<ComponentInternBridge.ComponentEntry> entries = new ArrayList<ComponentInternBridge.ComponentEntry>();
        entries.add(ComponentInternBridge.ComponentEntry.present(
            ComponentInternBridge.KEY_CUSTOM_NAME, name.getBytes(StandardCharsets.UTF_8)));
        entries.add(ComponentInternBridge.ComponentEntry.present(
            ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(damage)));
        return ComponentInternBridge.encodePatchChecked(entries);
    }

    // -------------------------------------------------------------------------
    // Test 1: 27-slot Chest & partial-stack merge
    // -------------------------------------------------------------------------

    private static void testChest27AndPartialStackMerge() {
        MockOps ops = new MockOps();
        ComponentInternBridge cib = new ComponentInternBridge();
        VanillaPortBusBridge bridge = newMockBridge(ops, cib, new HostDiagRing());
        SimpleMockContainer chest = new SimpleMockContainer(27);

        chest.putRaw(5, new MockStack("minecraft:cobblestone", 10, 64, null));
        TransferResult r1 = bridge.insertItem(chest, VanillaPortBusBridge.FACE_NORTH, "cobblestone", 0, 20, false, true);
        eq(20, r1.moved, "partial merge moved");
        eq(0, r1.remaining, "partial merge remaining");
        check(r1.mutated, "partial merge mutated");
        eq(1, r1.slotsTouched, "partial merge touched 1 slot");
        check(chest.get(0) == null, "slot 0 untouched when partial stack exists");
        eq(30, chest.get(5).count, "slot 5 merged to 30");

        chest.putRaw(2, new MockStack("minecraft:cobblestone", 50, 64, null));
        chest.putRaw(5, new MockStack("minecraft:cobblestone", 60, 64, null));
        TransferResult r2 = bridge.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:cobblestone", 0, 30, false, true);
        eq(30, r2.moved, "multi-partial + empty moved");
        eq(3, r2.slotsTouched, "touched slots 2, 5, 0");
        eq(64, chest.get(2).count, "slot 2 filled to 64");
        eq(64, chest.get(5).count, "slot 5 filled to 64");
        eq(12, chest.get(0).count, "slot 0 gets remainder 12");

        ContainerSummary sum = bridge.querySummary(chest, VanillaPortBusBridge.FACE_SOUTH);
        check(sum.present && !sum.sided, "chest summary present unsided");
        eq(27, sum.totalSlots, "chest total slots");
        eq(3, sum.nonEmptyAccessibleSlots, "chest non-empty slots");
        eq(24, sum.emptyAccessibleSlots, "chest empty slots");
        eq(140, sum.totalItemCount, "chest total items");
        eq(140, sum.countMatching("minecraft:cobblestone", 0, true), "chest countMatching");
        eq(27, sum.toPortSlots().length, "chest port slots length");

        // Fill completely
        for (int i = 0; i < 27; i++) {
            chest.putRaw(i, new MockStack("minecraft:stone", 64, 64, null));
        }
        int beforeChanged = chest.changedCalls;
        TransferResult rFull = bridge.insertItem(chest, VanillaPortBusBridge.FACE_DOWN, "minecraft:cobblestone", 0, 10, false, true);
        eq(0, rFull.moved, "full chest moved 0");
        check(rFull.rejected, "full chest rejected");
        eq(RejectReason.FULL, rFull.rejectReason, "full chest reason");
        eq(beforeChanged, chest.changedCalls, "full chest no setChanged");
    }

    // -------------------------------------------------------------------------
    // Test 2: 54-slot Double Chest, Barrel, Hopper, Dispenser
    // -------------------------------------------------------------------------

    private static void testDoubleChest54AndCommonContainers() {
        MockOps ops = new MockOps();
        VanillaPortBusBridge bridge = newMockBridge(ops, new ComponentInternBridge(), new HostDiagRing());

        SimpleMockContainer left = new SimpleMockContainer(27);
        SimpleMockContainer right = new SimpleMockContainer(27);
        MockDoubleChest dbl = new MockDoubleChest(left, right);

        TransferResult ins = bridge.insertItem(dbl, VanillaPortBusBridge.FACE_EAST, "minecraft:iron_ingot", 0, 27 * 64 + 17, false, true);
        eq(27 * 64 + 17, ins.moved, "double chest insert across halves");
        eq(28, ins.slotsTouched, "double chest slots touched");
        eq(64, left.get(26).count, "left half last slot full");
        eq(17, right.get(0).count, "right half first slot gets overflow");
        eq(1, dbl.changedCalls, "double chest setChanged once");

        ContainerSummary sum = bridge.querySummary(dbl, VanillaPortBusBridge.FACE_WEST);
        eq(54, sum.totalSlots, "double chest totalSlots 54");
        eq(54, sum.accessibleSlotCount(), "double chest accessible 54");
        eq(27 * 64 + 17, sum.totalItemCount, "double chest item count");

        // Overflow beyond 54 * 64
        TransferResult fillRest = bridge.insertItem(dbl, VanillaPortBusBridge.FACE_WEST, "minecraft:iron_ingot", 0, 10_000, false, true);
        eq(54 * 64 - (27 * 64 + 17), fillRest.moved, "double chest caps at 3456");

        // Extract across halves
        TransferResult ext = bridge.extractItem(dbl, VanillaPortBusBridge.FACE_DOWN, "minecraft:iron_ingot", 0, 3000, false, true);
        eq(3000, ext.moved, "double chest extract across halves");
        eq(54 * 64 - 3000, bridge.querySummary(dbl, VanillaPortBusBridge.FACE_NONE).totalItemCount, "double chest remaining after extract");

        // Barrel (27), Hopper (5), Dispenser/Dropper (9)
        SimpleMockContainer barrel = new SimpleMockContainer(27);
        SimpleMockContainer hopper = new SimpleMockContainer(5);
        SimpleMockContainer dispenser = new SimpleMockContainer(9);
        eq(27 * 64, bridge.insertItem(barrel, VanillaPortBusBridge.FACE_UP, "minecraft:diamond", 0, 5000, false, true).moved, "barrel cap");
        eq(5 * 64, bridge.insertItem(hopper, VanillaPortBusBridge.FACE_UP, "minecraft:diamond", 0, 5000, false, true).moved, "hopper cap");
        eq(9 * 64, bridge.insertItem(dispenser, VanillaPortBusBridge.FACE_UP, "minecraft:diamond", 0, 5000, false, true).moved, "dispenser cap");
    }

    // -------------------------------------------------------------------------
    // Test 3: 3-slot Furnace (UP=input, NORTH=fuel, DOWN=output)
    // -------------------------------------------------------------------------

    private static void testFurnaceSidedFacesAndBuggySlots() {
        MockOps ops = new MockOps();
        VanillaPortBusBridge bridge = newMockBridge(ops, new ComponentInternBridge(), new HostDiagRing());
        MockFurnace furnace = new MockFurnace();

        // UP -> input slot 0
        TransferResult rUp = bridge.insertItem(furnace, VanillaPortBusBridge.FACE_UP, "minecraft:raw_iron", 0, 16, false, true);
        eq(16, rUp.moved, "furnace UP accepts raw_iron");
        eq("minecraft:raw_iron", furnace.get(0).itemId, "furnace slot 0 has raw_iron");
        check(furnace.get(1) == null && furnace.get(2) == null, "furnace slots 1,2 empty");

        // NORTH -> fuel slot 1: rejects raw_iron, accepts coal
        int chBefore = furnace.changedCalls;
        TransferResult rNorthBad = bridge.insertItem(furnace, VanillaPortBusBridge.FACE_NORTH, "minecraft:raw_iron", 0, 4, false, true);
        eq(0, rNorthBad.moved, "furnace NORTH rejects raw_iron");
        eq(RejectReason.ITEM_NOT_ALLOWED, rNorthBad.rejectReason, "furnace NORTH reject reason");
        eq(chBefore, furnace.changedCalls, "furnace NORTH bad insert no setChanged");

        TransferResult rNorthFuel = bridge.insertItem(furnace, VanillaPortBusBridge.FACE_NORTH, "minecraft:coal", 0, 8, false, true);
        eq(8, rNorthFuel.moved, "furnace NORTH accepts coal");
        eq("minecraft:coal", furnace.get(1).itemId, "furnace slot 1 has coal");
        eq(chBefore + 1, furnace.changedCalls, "furnace NORTH coal setChanged");

        // DOWN -> rejects all inserts (coal, raw_iron, iron_ingot)
        chBefore = furnace.changedCalls;
        for (String item : new String[] { "minecraft:coal", "minecraft:raw_iron", "minecraft:iron_ingot" }) {
            TransferResult rDown = bridge.insertItem(furnace, VanillaPortBusBridge.FACE_DOWN, item, 0, 1, false, true);
            eq(0, rDown.moved, "furnace DOWN rejects " + item);
            eq(RejectReason.ITEM_NOT_ALLOWED, rDown.rejectReason, "furnace DOWN reason for " + item);
        }
        eq(chBefore, furnace.changedCalls, "furnace DOWN rejects never call setChanged");

        // Put smelted iron_ingot in output slot 2
        furnace.putRaw(2, new MockStack("minecraft:iron_ingot", 12, 64, null));

        // DOWN extract: rejects raw_iron (not in accessible slots), rejects coal (canTake=false), allows iron_ingot
        TransferResult extRaw = bridge.extractItem(furnace, VanillaPortBusBridge.FACE_DOWN, "minecraft:raw_iron", 0, 10, false, true);
        eq(0, extRaw.moved, "furnace DOWN cannot extract raw_iron");
        eq(RejectReason.NOT_FOUND, extRaw.rejectReason, "furnace DOWN raw_iron not in accessible slots");

        TransferResult extCoal = bridge.extractItem(furnace, VanillaPortBusBridge.FACE_DOWN, "minecraft:coal", 0, 10, false, true);
        eq(0, extCoal.moved, "furnace DOWN cannot extract coal");
        eq(RejectReason.ITEM_NOT_ALLOWED, extCoal.rejectReason, "furnace DOWN coal blocked by canTake");

        TransferResult extWild = bridge.extractItem(furnace, VanillaPortBusBridge.FACE_DOWN, "", 0, 64, false, false);
        eq(12, extWild.moved, "furnace DOWN wildcard extracts ONLY 12 smelted ingots");
        eq("minecraft:iron_ingot", extWild.itemId, "furnace DOWN wildcard item is iron_ingot");
        eq(16, furnace.get(0).count, "furnace raw_iron untouched");
        eq(8, furnace.get(1).count, "furnace coal untouched");
        check(furnace.get(2) == null, "furnace output emptied");

        // Empty bucket in fuel slot IS extractable from DOWN
        furnace.putRaw(1, new MockStack("minecraft:bucket", 1, 16, null));
        TransferResult extBucket = bridge.extractItem(furnace, VanillaPortBusBridge.FACE_DOWN, "", 0, 16, false, false);
        eq(1, extBucket.moved, "furnace DOWN extracts empty bucket");
        eq("minecraft:bucket", extBucket.itemId, "furnace DOWN extracted bucket");

        // Blast furnace rejects beef in UP
        MockFurnace blast = new MockFurnace(true);
        TransferResult blastBeef = bridge.insertItem(blast, VanillaPortBusBridge.FACE_UP, "minecraft:beef", 0, 1, false, true);
        eq(RejectReason.ITEM_NOT_ALLOWED, blastBeef.rejectReason, "blast furnace rejects beef");
        eq(4, bridge.insertItem(blast, VanillaPortBusBridge.FACE_UP, "minecraft:raw_iron", 0, 4, false, true).moved, "blast furnace accepts raw_iron");

        // Buggy container returning duplicate and out-of-range slot indices
        SimpleMockContainer buggy = new SimpleMockContainer(2) {
            @Override public boolean isSided() { return true; }
            @Override public int[] slotsForFace(int face) { return new int[] { -1, 0, 0, 99, 1, 1 }; }
        };
        ContainerSummary bSum = bridge.querySummary(buggy, VanillaPortBusBridge.FACE_NORTH);
        eqInts(new int[] { 0, 1 }, bSum.accessibleSlots(), "deduplicated and clamped slots");
        eq(128, bridge.insertItem(buggy, VanillaPortBusBridge.FACE_NORTH, "minecraft:stone", 0, 500, true, true).moved, "simulate does not double-count duplicate slots");
        eq(128, bridge.insertItem(buggy, VanillaPortBusBridge.FACE_NORTH, "minecraft:stone", 0, 500, false, true).moved, "real insert caps at 2 slots");
    }

    // -------------------------------------------------------------------------
    // Test 4: simulate == true zero mutation
    // -------------------------------------------------------------------------

    private static void testSimulateZeroMutation() {
        MockOps ops = new MockOps();
        VanillaPortBusBridge bridge = newMockBridge(ops, new ComponentInternBridge(), new HostDiagRing());
        SimpleMockContainer chest = new SimpleMockContainer(4);
        MockStack initial = new MockStack("minecraft:diamond", 20, 64, null);
        chest.putRaw(1, initial);
        chest.putRaw(3, new MockStack("minecraft:diamond", 15, 64, null));

        ops.copyCalls = 0;
        ops.shrinkCalls = 0;
        chest.setCalls = 0;
        chest.changedCalls = 0;

        TransferResult simIns = bridge.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:diamond", 0, 100, true, true);
        eq(100, simIns.moved, "sim insert moved");
        check(simIns.simulate && !simIns.mutated, "sim insert flags");
        eq(3, simIns.slotsTouched, "sim insert touches 1 (44), 3 (49), 0 (7)");
        eq(0, chest.setCalls, "sim insert 0 setCalls");
        eq(0, chest.changedCalls, "sim insert 0 changedCalls");
        eq(0, ops.copyCalls, "sim insert 0 copyCalls");
        check(chest.get(1) == initial && chest.get(1).count == 20, "sim insert preserves exact stack instance");
        check(chest.get(0) == null && chest.get(2) == null, "sim insert leaves empty slots null");

        TransferResult realIns = bridge.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:diamond", 0, 100, false, true);
        eq(simIns.moved, realIns.moved, "real insert matches sim moved");
        eq(simIns.slotsTouched, realIns.slotsTouched, "real insert matches sim slotsTouched");

        ops.copyCalls = 0;
        ops.shrinkCalls = 0;
        chest.setCalls = 0;
        chest.changedCalls = 0;
        MockStack[] snap = chest.slots.clone();

        TransferResult simExt = bridge.extractItem(chest, VanillaPortBusBridge.FACE_DOWN, "minecraft:diamond", 0, 80, true, true);
        eq(80, simExt.moved, "sim extract moved");
        check(simExt.simulate && !simExt.mutated, "sim extract flags");
        eq(0, chest.setCalls, "sim extract 0 setCalls");
        eq(0, chest.changedCalls, "sim extract 0 changedCalls");
        eq(0, ops.copyCalls, "sim extract 0 copyCalls");
        eq(0, ops.shrinkCalls, "sim extract 0 shrinkCalls");
        for (int i = 0; i < 4; i++) {
            check(chest.get(i) == snap[i], "sim extract slot " + i + " identity preserved");
        }

        TransferResult realExt = bridge.extractItem(chest, VanillaPortBusBridge.FACE_DOWN, "minecraft:diamond", 0, 80, false, true);
        eq(simExt.moved, realExt.moved, "real extract matches sim moved");
        eq(simExt.slotsTouched, realExt.slotsTouched, "real extract matches sim slotsTouched");
    }

    // -------------------------------------------------------------------------
    // Test 5: exactMeta separation via ComponentInternBridge
    // -------------------------------------------------------------------------

    private static void testExactMetaSeparation() {
        MockOps ops = new MockOps();
        ComponentInternBridge cib = new ComponentInternBridge();
        VanillaPortBusBridge bridge = newMockBridge(ops, cib, new HostDiagRing());

        int metaA = cib.internCanonical(makePatch("Ticket A", 1));
        int metaB = cib.internCanonical(makePatch("Ticket B", 2));
        check(metaA > 0 && metaB > 0 && metaA != metaB, "distinct meta IDs interned");

        SimpleMockContainer chest = new SimpleMockContainer(9);
        eq(10, bridge.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:paper", metaA, 10, false, true).moved, "insert metaA");
        eq(10, bridge.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:paper", metaB, 10, false, true).moved, "insert metaB");
        eq(10, bridge.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:paper", 0, 10, false, true).moved, "insert plain");

        ContainerSummary s = bridge.querySummary(chest, VanillaPortBusBridge.FACE_UP);
        eq(3, s.nonEmptyAccessibleSlots, "3 distinct meta stacks occupy 3 separate slots");
        eq(10, s.countMatching("minecraft:paper", metaA, true), "count metaA");
        eq(10, s.countMatching("minecraft:paper", metaB, true), "count metaB");
        eq(10, s.countMatching("minecraft:paper", 0, true), "count plain");
        eq(30, s.countMatching("minecraft:paper", 0, false), "fuzzy count all paper");

        // Merging respects exact meta even when exactMeta flag is false (never corrupt components)
        eq(5, bridge.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:paper", metaA, 5, false, false).moved, "merge metaA");
        eq(15, chest.get(0).count, "metaA slot merged to 15");
        eq(10, chest.get(1).count, "metaB slot untouched");
        eq(10, chest.get(2).count, "plain slot untouched");

        // Strict exactMeta extraction
        TransferResult extA = bridge.extractItem(chest, VanillaPortBusBridge.FACE_DOWN, "minecraft:paper", metaA, 100, false, true);
        eq(15, extA.moved, "exactMeta extracts only metaA (15)");
        eq(metaA, extA.metaId, "exactMeta result metaId");
        check(extA.isHomogeneousMeta(), "exactMeta result homogeneous");

        TransferResult extPlain = bridge.extractItem(chest, VanillaPortBusBridge.FACE_DOWN, "minecraft:paper", 0, 100, false, true);
        eq(10, extPlain.moved, "exactMeta extracts only plain (10)");
        eq(10, bridge.querySummary(chest, VanillaPortBusBridge.FACE_DOWN).totalItemCount, "metaB still untouched");

        // Fuzzy extraction across mixed metas reports exact breakdown
        eq(6, bridge.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:paper", metaA, 6, false, true).moved, "re-insert metaA");
        TransferResult extFuzzy = bridge.extractItem(chest, VanillaPortBusBridge.FACE_DOWN, "minecraft:paper", 0, 12, false, false);
        eq(12, extFuzzy.moved, "fuzzy extract moves 12 across metaA + metaB");
        check(!extFuzzy.isHomogeneousMeta(), "fuzzy extract heterogeneous");
        long sumBreakdown = 0;
        for (StackEntry e : extFuzzy.extractedStacks()) {
            sumBreakdown += e.count;
        }
        eq(12, sumBreakdown, "fuzzy extract breakdown sums to 12");

        // Invalid / unknown metaId rejected cleanly
        int ch = chest.changedCalls;
        eq(RejectReason.INVALID_META, bridge.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:paper", 99999, 1, false, true).rejectReason, "unknown metaId rejected on insert");
        eq(RejectReason.INVALID_META, bridge.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:paper", ComponentInternBridge.META_ID_INVALID, 1, false, true).rejectReason, "META_ID_INVALID rejected on insert");
        eq(RejectReason.INVALID_META, bridge.extractItem(chest, VanillaPortBusBridge.FACE_DOWN, "minecraft:paper", ComponentInternBridge.META_ID_INVALID, 1, false, true).rejectReason, "META_ID_INVALID rejected on extract");
        eq(ch, chest.changedCalls, "invalid meta never mutates");
    }

    // -------------------------------------------------------------------------
    // Test 6: maxStack = 1 / 16 / 64 + container cap + overstuffed slot
    // -------------------------------------------------------------------------

    private static void testMaxStackLimits() {
        MockOps ops = new MockOps();
        VanillaPortBusBridge bridge = newMockBridge(ops, new ComponentInternBridge(), new HostDiagRing());

        SimpleMockContainer chest1 = new SimpleMockContainer(5, 64);
        eq(3, bridge.insertItem(chest1, VanillaPortBusBridge.FACE_UP, "minecraft:diamond_sword", 0, 3, false, true).moved, "maxStack=1 insert 3");
        eq(1, chest1.get(0).count, "sword slot 0 = 1");
        eq(1, chest1.get(1).count, "sword slot 1 = 1");
        eq(1, chest1.get(2).count, "sword slot 2 = 1");

        SimpleMockContainer chest16 = new SimpleMockContainer(5, 64);
        eq(40, bridge.insertItem(chest16, VanillaPortBusBridge.FACE_UP, "minecraft:ender_pearl", 0, 40, false, true).moved, "maxStack=16 insert 40");
        eq(16, chest16.get(0).count, "pearl slot 0 = 16");
        eq(16, chest16.get(1).count, "pearl slot 1 = 16");
        eq(8, chest16.get(2).count, "pearl slot 2 = 8");

        SimpleMockContainer chest64 = new SimpleMockContainer(5, 64);
        eq(130, bridge.insertItem(chest64, VanillaPortBusBridge.FACE_UP, "minecraft:cobblestone", 0, 130, false, true).moved, "maxStack=64 insert 130");
        eq(64, chest64.get(0).count, "cobble slot 0 = 64");
        eq(64, chest64.get(1).count, "cobble slot 1 = 64");
        eq(2, chest64.get(2).count, "cobble slot 2 = 2");

        // Tight container limit = 16 overrides item maxStack = 64
        SimpleMockContainer capped16 = new SimpleMockContainer(3, 16);
        eq(40, bridge.insertItem(capped16, VanillaPortBusBridge.FACE_UP, "minecraft:cobblestone", 0, 40, false, true).moved, "container cap 16");
        eq(16, capped16.get(0).count, "capped16 slot 0 = 16");
        eq(16, capped16.get(1).count, "capped16 slot 1 = 16");
        eq(8, capped16.get(2).count, "capped16 slot 2 = 8");

        // Container limit = 1
        SimpleMockContainer capped1 = new SimpleMockContainer(2, 1);
        eq(2, bridge.insertItem(capped1, VanillaPortBusBridge.FACE_UP, "minecraft:cobblestone", 0, 5, false, true).moved, "container cap 1");

        // Overstuffed slot (externally 70 in max-64 container) skipped cleanly
        SimpleMockContainer over = new SimpleMockContainer(2, 64);
        over.putRaw(0, new MockStack("minecraft:cobblestone", 70, 64, null));
        eq(10, bridge.insertItem(over, VanillaPortBusBridge.FACE_UP, "minecraft:cobblestone", 0, 10, false, true).moved, "overstuffed skipped");
        eq(70, over.get(0).count, "overstuffed slot 0 untouched");
        eq(10, over.get(1).count, "slot 1 receives 10");
    }

    // -------------------------------------------------------------------------
    // Test 7: Shulker-in-Shulker rejection
    // -------------------------------------------------------------------------

    private static void testShulkerInShulkerRejection() {
        MockOps ops = new MockOps();
        VanillaPortBusBridge bridge = newMockBridge(ops, new ComponentInternBridge(), new HostDiagRing());

        MockShulkerBox shulker = new MockShulkerBox();
        TransferResult r1 = bridge.insertItem(shulker, VanillaPortBusBridge.FACE_UP, "minecraft:shulker_box", 0, 1, false, true);
        eq(0, r1.moved, "shulker rejected in shulker");
        eq(RejectReason.ITEM_NOT_ALLOWED, r1.rejectReason, "shulker reject reason");
        TransferResult r2 = bridge.insertItem(shulker, VanillaPortBusBridge.FACE_NORTH, "minecraft:blue_shulker_box", 0, 1, false, true);
        eq(0, r2.moved, "dyed shulker rejected in shulker");
        eq(0, shulker.changedCalls, "shulker rejection does not call setChanged");

        // Normal item works inside shulker
        eq(5, bridge.insertItem(shulker, VanillaPortBusBridge.FACE_UP, "minecraft:diamond", 0, 5, false, true).moved, "diamond allowed in shulker");
        eq(1, shulker.changedCalls, "diamond insert calls setChanged");

        // Shulker box works inside a normal chest
        SimpleMockContainer chest = new SimpleMockContainer(27);
        eq(1, bridge.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:red_shulker_box", 0, 1, false, true).moved, "shulker allowed in chest");
    }

    // -------------------------------------------------------------------------
    // Test 8: setChanged only on actual mutation
    // -------------------------------------------------------------------------

    private static void testSetChangedOnlyOnMutation() {
        MockOps ops = new MockOps();
        VanillaPortBusBridge bridge = newMockBridge(ops, new ComponentInternBridge(), new HostDiagRing());
        SimpleMockContainer chest = new SimpleMockContainer(4);

        bridge.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:stone", 0, 0, false, true);
        bridge.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:stone", 0, 10, true, true);
        bridge.insertItem(chest, 42, "minecraft:stone", 0, 10, false, true);
        bridge.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:air", 0, 10, false, true);
        bridge.insertItem(chest, VanillaPortBusBridge.FACE_UP, "", 0, 10, false, true);
        bridge.extractItem(chest, VanillaPortBusBridge.FACE_DOWN, "minecraft:stone", 0, 0, false, true);
        bridge.extractItem(chest, VanillaPortBusBridge.FACE_DOWN, "minecraft:stone", 0, 10, true, true);
        bridge.extractItem(chest, VanillaPortBusBridge.FACE_DOWN, "minecraft:stone", 0, 10, false, true);
        bridge.querySummary(chest, VanillaPortBusBridge.FACE_UP);
        bridge.pollEndpoint(0, 0, 64, 0, VanillaPortBusBridge.FACE_UP, chest);
        eq(0, chest.changedCalls, "zero setChanged calls on non-mutating ops");

        bridge.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:stone", 0, 100, false, true);
        eq(1, chest.changedCalls, "one setChanged call for multi-slot insert");

        bridge.extractItem(chest, VanillaPortBusBridge.FACE_DOWN, "minecraft:stone", 0, 100, false, true);
        eq(2, chest.changedCalls, "one setChanged call for multi-slot extract");
    }

    // -------------------------------------------------------------------------
    // Test 9: Marrow ProxyBlock / ProxyTile / PortMirrorContainer skipped
    // -------------------------------------------------------------------------

    private static void testProxyBlockAndProxyTileSkipped() {
        MockOps ops = new MockOps();
        VanillaPortBusBridge bridge = newMockBridge(ops, new ComponentInternBridge(), new HostDiagRing());

        MockProxyTile proxyTile = new MockProxyTile();
        PortMirrorContainer portMirror = new PortMirrorContainer(0, 1, 2, 3, VanillaPortBusBridge.FACE_UP, 1, 4);
        MockWorld world = new MockWorld();
        world.put(1, 2, 3, proxyTile);
        world.put(4, 5, 6, portMirror);

        check(VanillaPortBusBridge.isMarrowProxy(proxyTile), "MockProxyTile detected as proxy");
        check(VanillaPortBusBridge.isMarrowProxy(portMirror), "PortMirrorContainer detected as proxy");
        check(!VanillaPortBusBridge.isMarrowProxy(new SimpleMockContainer(9)), "vanilla mock not proxy");

        check(bridge.resolveContainer(world, 1, 2, 3) == null, "resolveContainer skips ProxyTile");
        check(bridge.resolveContainer(world, 4, 5, 6) == null, "resolveContainer skips PortMirrorContainer");

        eq(RejectReason.PROXY_SKIPPED, bridge.insertItem(proxyTile, VanillaPortBusBridge.FACE_UP, "minecraft:stone", 0, 1, false, true).rejectReason, "direct insert skips ProxyTile");
        eq(RejectReason.PROXY_SKIPPED, bridge.extractItem(proxyTile, VanillaPortBusBridge.FACE_DOWN, "", 0, 1, false, false).rejectReason, "direct extract skips ProxyTile");
        check(bridge.querySummary(proxyTile, VanillaPortBusBridge.FACE_UP).proxySkipped, "querySummary marks proxySkipped");
        eq(0, proxyTile.changedCalls, "ProxyTile never mutated");
        check(bridge.pollEndpoint(0, 1, 2, 3, VanillaPortBusBridge.FACE_UP, proxyTile) == null, "pollEndpoint ignores ProxyTile");

        // Dynamic com.marrow.generated.ProxyBlock_* defined via ProxyBlockFactory.generate + defineClass
        byte[] genBytes = ProxyBlockFactory.generatePassiveTile17(SymbolTable.identity(HostAbi.MC_26_1_2));
        check(genBytes != null && genBytes.length > 0, "generated proxy tile bytecode sanity");
    }

    // -------------------------------------------------------------------------
    // Test 10: InventoryDelta detection & PortMirrorContainer sync
    // -------------------------------------------------------------------------

    private static void testInventoryDeltaDetectionAndPortMirrorSync() {
        MockOps ops = new MockOps();
        ComponentInternBridge cib = new ComponentInternBridge();
        VanillaPortBusBridge bridge = newMockBridge(ops, cib, new HostDiagRing());

        final List<InventoryDelta> events = new ArrayList<InventoryDelta>();
        bridge.setDeltaListener(new DeltaListener() {
            @Override
            public void onInventoryDelta(InventoryDelta delta) {
                events.add(delta);
            }
        });

        EndpointKey key = new EndpointKey(0, 10, 64, -5, VanillaPortBusBridge.FACE_UP);
        SimpleMockContainer chest = new SimpleMockContainer(27);
        PortMirrorContainer.Store store = new PortMirrorContainer.Store();

        InventoryDelta d1 = bridge.pollEndpoint(key, chest);
        check(d1 != null && d1.kind == InventoryDelta.Kind.ADDED && d1.generation == 1, "initial ADDED gen=1");
        eq(0, d1.slotDeltas().size(), "empty chest initial slotDeltas empty");
        check(VanillaPortBusBridge.syncPortMirror(store, d1), "syncPortMirror ADDED");
        eq(1, store.portCount(), "store has 1 port");

        // Unchanged poll emits nothing
        check(bridge.pollEndpoint(key, chest) == null, "unchanged poll returns null");
        eq(1, events.size(), "listener still 1");

        // External hopper places coal
        chest.putRaw(3, new MockStack("minecraft:coal", 5, 64, null));
        InventoryDelta d2 = bridge.pollEndpoint(key, chest);
        check(d2 != null && d2.kind == InventoryDelta.Kind.MODIFIED && d2.previousGeneration == 1 && d2.generation == 2, "external insert MODIFIED gen 1->2");
        check(d2.previousFingerprint != d2.fingerprint, "fingerprint changed");
        eq(1, d2.slotDeltas().size(), "1 slot delta");
        SlotDelta sd = d2.slotDeltas().get(0);
        eq(3, sd.slot, "delta slot 3");
        eq(0, sd.oldCount, "delta old count 0");
        eq(5, sd.newCount, "delta new count 5");

        // Encode CMD_PORT_MIRROR_SYNC payload
        byte[] payload = d2.toPortMirrorSyncPayload();
        eq(HostCoreRuntime.CMD_PORT_MIRROR_HEADER_BYTES + 27 * PortMirrorContainer.PORT_SLOT_LE_BYTES, payload.length, "encoded port mirror sync payload length");

        // External metadata swap on same item/count
        byte[] pA = makePatch("A", 1);
        byte[] pB = makePatch("B", 2);
        int metaA = cib.internCanonical(pA);
        int metaB = cib.internCanonical(pB);
        chest.putRaw(0, new MockStack("minecraft:paper", 1, 64, pA));
        InventoryDelta d3 = bridge.pollEndpoint(key, chest);
        eq(3, d3.generation, "gen 3 after adding paper A");
        chest.putRaw(0, new MockStack("minecraft:paper", 1, 64, pB));
        InventoryDelta d4 = bridge.pollEndpoint(key, chest);
        check(d4 != null && d4.kind == InventoryDelta.Kind.MODIFIED && d4.generation == 4, "meta swap detected gen 4");
        eq(metaA, d4.slotDeltas().get(0).oldMetaId, "delta old metaA");
        eq(metaB, d4.slotDeltas().get(0).newMetaId, "delta new metaB");

        // Bridge-initiated EndpointKey mutation updates baseline without firing external listener
        int eventsBefore = events.size();
        bridge.insertItem(key, chest, "minecraft:coal", 0, 7, false, true);
        eq(5, bridge.endpointGeneration(key), "bridge mutation bumps generation to 5");
        eq(eventsBefore, events.size(), "bridge mutation does not fire external listener");
        check(bridge.pollEndpoint(key, chest) == null, "poll after bridge mutation returns null");

        // Single -> Double chest expansion detected
        SimpleMockContainer right = new SimpleMockContainer(27);
        right.putRaw(0, new MockStack("minecraft:diamond", 2, 64, null));
        MockDoubleChest dbl = new MockDoubleChest(chest, right);
        InventoryDelta d6 = bridge.pollEndpoint(key, dbl);
        check(d6 != null && d6.kind == InventoryDelta.Kind.MODIFIED && d6.generation == 6, "double chest upgrade gen 6");
        eq(54, d6.summary.totalSlots, "upgraded summary 54 slots");
        eq(1, d6.slotDeltas().size(), "only new slot 27 changed");
        eq(27, d6.slotDeltas().get(0).slot, "new slot index 27");

        // Container removed
        InventoryDelta d7 = bridge.pollEndpoint(key, null);
        check(d7 != null && d7.kind == InventoryDelta.Kind.REMOVED && d7.generation == 7, "removed gen 7");
        check(d7.slotDeltas().size() >= 3, "removed reports cleared non-empty slots");
        check(VanillaPortBusBridge.syncPortMirror(store, d7), "syncPortMirror REMOVED");
        eq(0, store.portCount(), "store empty after remove");
        check(bridge.pollEndpoint(key, null) == null, "second removed poll returns null");

        // Bulk poll + clearDimension + capacity bound
        VanillaPortBusBridge capped = new VanillaPortBusBridge(ops, cib, ops.serializer(), new HostDiagRing(), 2);
        EndpointKey k0 = new EndpointKey(0, 0, 0, 0, VanillaPortBusBridge.FACE_UP);
        EndpointKey k1 = new EndpointKey(-1, 0, 0, 0, VanillaPortBusBridge.FACE_UP);
        EndpointKey k2 = new EndpointKey(1, 0, 0, 0, VanillaPortBusBridge.FACE_UP);
        final SimpleMockContainer c0 = new SimpleMockContainer(1);
        final SimpleMockContainer c1 = new SimpleMockContainer(1);
        check(capped.pollEndpoint(k0, c0) != null, "cap track 1");
        check(capped.pollEndpoint(k1, c1) != null, "cap track 2");
        check(capped.pollEndpoint(k2, new SimpleMockContainer(1)) == null, "cap track 3 rejected");
        eq(2, capped.trackedCount(), "trackedCount capped at 2");
        c1.putRaw(0, new MockStack("minecraft:stone", 1, 64, null));
        List<InventoryDelta> bulk = capped.pollAllTracked(new ContainerResolver() {
            @Override
            public Object resolve(EndpointKey k) {
                return k.equals(k0) ? c0 : (k.equals(k1) ? c1 : null);
            }
        });
        eq(1, bulk.size(), "bulk poll returns 1 changed");
        eq(k1, bulk.get(0).endpoint, "bulk poll changed k1");
        eq(1, capped.clearDimension(-1), "clearDimension removes 1");
        eq(1, capped.trackedCount(), "1 tracked remains");

        // Per-face InventoryDelta isolation on a 3-slot Furnace
        MockFurnace furn = new MockFurnace();
        EndpointKey fUp = new EndpointKey(0, 20, 64, 0, VanillaPortBusBridge.FACE_UP);
        EndpointKey fNorth = new EndpointKey(0, 20, 64, 0, VanillaPortBusBridge.FACE_NORTH);
        EndpointKey fDown = new EndpointKey(0, 20, 64, 0, VanillaPortBusBridge.FACE_DOWN);
        check(bridge.pollEndpoint(fUp, furn) != null, "furnace UP ADDED");
        check(bridge.pollEndpoint(fNorth, furn) != null, "furnace NORTH ADDED");
        check(bridge.pollEndpoint(fDown, furn) != null, "furnace DOWN ADDED");
        furn.putRaw(0, new MockStack("minecraft:raw_iron", 4, 64, null));
        check(bridge.pollEndpoint(fUp, furn) != null, "furnace UP sees slot 0 change");
        check(bridge.pollEndpoint(fNorth, furn) == null, "furnace NORTH ignores slot 0 change");
        check(bridge.pollEndpoint(fDown, furn) == null, "furnace DOWN ignores slot 0 change");
        furn.putRaw(2, new MockStack("minecraft:iron_ingot", 2, 64, null));
        check(bridge.pollEndpoint(fUp, furn) == null, "furnace UP ignores slot 2 change");
        check(bridge.pollEndpoint(fNorth, furn) == null, "furnace NORTH ignores slot 2 change");
        InventoryDelta fDownDelta = bridge.pollEndpoint(fDown, furn);
        check(fDownDelta != null && fDownDelta.slotDeltas().size() == 1 && fDownDelta.slotDeltas().get(0).slot == 2,
            "furnace DOWN sees slot 2 output change");
    }

    // -------------------------------------------------------------------------
    // Test 10b: Non-empty metaId rejected when no StackSerializer is installed
    // -------------------------------------------------------------------------

    private static void testNonEmptyMetaRejectedWithoutSerializer() {
        MockOps ops = new MockOps();
        ComponentInternBridge cib = new ComponentInternBridge();
        HostDiagRing diag = new HostDiagRing();
        VanillaPortBusBridge noSer = new VanillaPortBusBridge(ops, cib, null, diag);
        int metaA = cib.internCanonical(makePatch("Unreadable", 1));
        SimpleMockContainer chest = new SimpleMockContainer(9);
        TransferResult res = noSer.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:paper", metaA, 1, false, true);
        eq(0, res.moved, "no-serializer rejects non-empty metaId");
        eq(RejectReason.INVALID_META, res.rejectReason, "no-serializer reject reason INVALID_META");
        eq(0, chest.changedCalls, "no-serializer does not mutate");
        check(diag.size() > 0, "no-serializer emits diagnostic warning");
        // Plain metaId == 0 still works
        eq(3, noSer.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:paper", 0, 3, false, true).moved,
            "no-serializer still accepts plain items");
    }

    // -------------------------------------------------------------------------
    // Synthetic MVMAP builder for reflective SymbolTable tests
    // -------------------------------------------------------------------------

    private static final class RawSym {
        final String key;
        final long hash;
        final String name;
        final String desc;
        final int flags;

        RawSym(String key, String name, String desc, int flags) {
            this.key = key;
            this.hash = Xxh64.hash(key);
            this.name = name;
            this.desc = desc;
            this.flags = flags;
        }
    }

    private static void addClass(List<RawSym> list, String mojang, Class<?> cls) {
        list.add(new RawSym("C\t" + mojang, internal(cls), "", SymbolTable.KIND_CLASS));
    }

    private static void addMethod(List<RawSym> list, String owner, String mojangName, String mojangDesc,
            String obfName, String obfDesc) {
        list.add(new RawSym("M\t" + owner + "\t" + mojangName + "\t" + mojangDesc,
            obfName, obfDesc, SymbolTable.KIND_METHOD));
    }

    private static void addField(List<RawSym> list, String owner, String mojangName, String obfName, String obfDesc) {
        list.add(new RawSym("F\t" + owner + "\t" + mojangName, obfName, obfDesc, SymbolTable.KIND_FIELD));
    }

    private static String internal(Class<?> cls) {
        return cls.getName().replace('.', '/');
    }

    private static String desc(Class<?> cls) {
        return "L" + internal(cls) + ";";
    }

    private static SymbolTable buildSymbolTable(int mcCode, List<RawSym> input) throws IOException {
        List<RawSym> list = new ArrayList<RawSym>(input);
        Collections.sort(list, new Comparator<RawSym>() {
            @Override
            public int compare(RawSym a, RawSym b) {
                int c = Long.compareUnsigned(a.hash, b.hash);
                return c != 0 ? c : a.key.compareTo(b.key);
            }
        });
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int n = list.size();
        int[] ko = new int[n], kl = new int[n], no = new int[n], nl = new int[n], doff = new int[n], dl = new int[n];
        int cc = 0, fc = 0, mc = 0;
        for (int i = 0; i < n; i++) {
            RawSym e = list.get(i);
            byte[] kb = e.key.getBytes(StandardCharsets.UTF_8);
            byte[] nb = e.name.getBytes(StandardCharsets.UTF_8);
            byte[] db = e.desc.getBytes(StandardCharsets.UTF_8);
            ko[i] = pool.size(); kl[i] = kb.length; pool.write(kb);
            no[i] = pool.size(); nl[i] = nb.length; pool.write(nb);
            if (db.length > 0) {
                doff[i] = pool.size(); dl[i] = db.length; pool.write(db);
            }
            int kind = e.flags & SymbolTable.KIND_MASK;
            if (kind == SymbolTable.KIND_CLASS) {
                cc++;
            } else if (kind == SymbolTable.KIND_FIELD) {
                fc++;
            } else {
                mc++;
            }
        }
        byte[] poolBytes = pool.toByteArray();
        int bodyLen = SymbolTable.HEADER_BYTES + n * SymbolTable.ENTRY_BYTES + poolBytes.length;
        byte[] out = new byte[bodyLen + SymbolTable.CHECKSUM_BYTES];
        byte[] magic = { 'M', 'V', 'M', 'A', 'P', 0, 0, 1 };
        System.arraycopy(magic, 0, out, 0, 8);
        Xxh64.putLe32(out, 8, mcCode);
        Xxh64.putLe32(out, 12, cc);
        Xxh64.putLe32(out, 16, fc);
        Xxh64.putLe32(out, 20, mc);
        Xxh64.putLe32(out, 24, poolBytes.length);
        for (int i = 0; i < n; i++) {
            RawSym e = list.get(i);
            int off = SymbolTable.HEADER_BYTES + i * SymbolTable.ENTRY_BYTES;
            Xxh64.putLe32(out, off, (int) e.hash);
            Xxh64.putLe32(out, off + 4, (int) (e.hash >>> 32));
            Xxh64.putLe32(out, off + 8, ko[i]);
            Xxh64.putLe32(out, off + 12, kl[i]);
            Xxh64.putLe32(out, off + 16, no[i]);
            Xxh64.putLe32(out, off + 20, nl[i]);
            Xxh64.putLe32(out, off + 24, doff[i]);
            Xxh64.putLe32(out, off + 28, dl[i]);
            Xxh64.putLe32(out, off + 32, e.flags);
        }
        System.arraycopy(poolBytes, 0, out, SymbolTable.HEADER_BYTES + n * SymbolTable.ENTRY_BYTES, poolBytes.length);
        byte[] digest = Blake3.hash(out, 0, bodyLen);
        System.arraycopy(digest, 0, out, bodyLen, SymbolTable.CHECKSUM_BYTES);
        return SymbolTable.parse(out);
    }

    // -------------------------------------------------------------------------
    // Test 11: Reflective binding for 1.21.1 (obfuscated-style non-identity MVMAP)
    // -------------------------------------------------------------------------

    public enum ObfDir {
        D0(0), D1(1), D2(2), D3(3), D4(4), D5(5);
        final int idx;
        ObfDir(int idx) { this.idx = idx; }
        public static ObfDir fromVal(int v) { return values()[v]; }
    }

    public static final class ObfItem {
        final String id;
        final int maxStack;
        ObfItem(String id, int maxStack) { this.id = id; this.maxStack = maxStack; }
    }

    public static final class ObfStack {
        public static final ObfStack NONE = new ObfStack(null, 0, null);
        final ObfItem item;
        int count;
        final byte[] patch;
        public ObfStack(ObfItem item, int count) { this(item, count, null); }
        ObfStack(ObfItem item, int count, byte[] patch) {
            this.item = item; this.count = count; this.patch = patch;
        }
        public boolean mEmpty() { return item == null || count <= 0; }
        public int mCnt() { return count; }
        public void mSetCnt(int c) { this.count = c; }
        public ObfStack mCopy() { return new ObfStack(item, count, patch != null ? patch.clone() : null); }
        public int mMax() { return item != null ? item.maxStack : 64; }
        public ObfItem mItem() { return item; }
    }

    public interface ObfCont {
        int mSz();
        ObfStack mGet(int slot);
        void mSet(int slot, ObfStack stack);
        int mMax();
        boolean mCanPlace(int slot, ObfStack stack);
        void mChanged();
    }

    public interface ObfWCont extends ObfCont {
        int[] mSlots(ObfDir dir);
        boolean mCanIn(int slot, ObfStack stack, ObfDir dir);
        boolean mCanOut(int slot, ObfStack stack, ObfDir dir);
    }

    public static final class ObfPos {
        final int x, y, z;
        public ObfPos(int x, int y, int z) { this.x = x; this.y = y; this.z = z; }
    }

    public static class ObfBlock {}

    public static final class ObfProxyBlock extends ObfBlock {
        @SuppressWarnings("unused")
        public int marrowDefId = 11;
    }

    public static final class ObfChestBlock extends ObfBlock {
        public static ObfCont mResolveChest(ObfChestBlock blk, ObfState st, ObfLevel lvl, ObfPos pos, boolean ignoreBlocked) {
            return lvl.doubleChests.get(pos.x + "," + pos.y + "," + pos.z);
        }
    }

    public static final class ObfState {
        final ObfBlock block;
        ObfState(ObfBlock block) { this.block = block; }
        public ObfBlock mBlk() { return block; }
    }

    public static class ObfBe {}

    public static final class ObfLevel {
        final Map<String, ObfState> states = new HashMap<String, ObfState>();
        final Map<String, ObfBe> bes = new HashMap<String, ObfBe>();
        final Map<String, ObfCont> doubleChests = new HashMap<String, ObfCont>();
        public ObfState mGetState(ObfPos p) { return states.get(p.x + "," + p.y + "," + p.z); }
        public ObfBe mGetBe(ObfPos p) { return bes.get(p.x + "," + p.y + "," + p.z); }
    }

    public static final class ObfChestBe extends ObfBe implements ObfCont {
        final ObfStack[] slots;
        int changed;
        ObfChestBe(int n) {
            slots = new ObfStack[n];
            Arrays.fill(slots, ObfStack.NONE);
        }
        @Override public int mSz() { return slots.length; }
        @Override public ObfStack mGet(int s) { return slots[s]; }
        @Override public void mSet(int s, ObfStack st) { slots[s] = st != null ? st : ObfStack.NONE; }
        @Override public int mMax() { return 64; }
        @Override public boolean mCanPlace(int s, ObfStack st) { return true; }
        @Override public void mChanged() { changed++; }
    }

    public static final class ObfFurnaceBe extends ObfBe implements ObfWCont {
        final ObfStack[] slots = { ObfStack.NONE, ObfStack.NONE, ObfStack.NONE };
        int changed;
        @Override public int mSz() { return 3; }
        @Override public ObfStack mGet(int s) { return slots[s]; }
        @Override public void mSet(int s, ObfStack st) { slots[s] = st != null ? st : ObfStack.NONE; }
        @Override public int mMax() { return 64; }
        @Override public boolean mCanPlace(int s, ObfStack st) {
            if (s == 2) return false;
            if (s == 1) return "minecraft:coal".equals(st.item.id);
            return true;
        }
        @Override public void mChanged() { changed++; }
        @Override public int[] mSlots(ObfDir dir) {
            if (dir == ObfDir.D1) return new int[] { 0 };
            if (dir == ObfDir.D0) return new int[] { 2 };
            return new int[] { 1 };
        }
        @Override public boolean mCanIn(int s, ObfStack st, ObfDir dir) { return dir != ObfDir.D0 && mCanPlace(s, st); }
        @Override public boolean mCanOut(int s, ObfStack st, ObfDir dir) { return true; }
    }

    private static void testReflectiveBinding121Obfuscated() throws Throwable {
        List<RawSym> syms = new ArrayList<RawSym>();
        addClass(syms, "net/minecraft/world/Container", ObfCont.class);
        addClass(syms, "net/minecraft/world/WorldlyContainer", ObfWCont.class);
        addClass(syms, "net/minecraft/world/level/block/ChestBlock", ObfChestBlock.class);
        addClass(syms, "net/minecraft/world/level/block/Block", ObfBlock.class);
        addClass(syms, "net/minecraft/world/level/block/state/BlockState", ObfState.class);
        addClass(syms, "net/minecraft/world/level/block/entity/BlockEntity", ObfBe.class);
        addClass(syms, "net/minecraft/world/level/Level", ObfLevel.class);
        addClass(syms, "net/minecraft/core/BlockPos", ObfPos.class);
        addClass(syms, "net/minecraft/core/Direction", ObfDir.class);
        addClass(syms, "net/minecraft/world/item/ItemStack", ObfStack.class);
        addClass(syms, "net/minecraft/world/item/Item", ObfItem.class);

        addMethod(syms, "net/minecraft/world/level/Level", "getBlockState",
            "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;",
            "mGetState", "(" + desc(ObfPos.class) + ")" + desc(ObfState.class));
        addMethod(syms, "net/minecraft/world/level/Level", "getBlockEntity",
            "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/entity/BlockEntity;",
            "mGetBe", "(" + desc(ObfPos.class) + ")" + desc(ObfBe.class));
        addMethod(syms, "net/minecraft/world/level/block/state/BlockState", "getBlock",
            "()Lnet/minecraft/world/level/block/Block;", "mBlk", "()" + desc(ObfBlock.class));
        addMethod(syms, "net/minecraft/world/level/block/ChestBlock", "getContainer",
            "(Lnet/minecraft/world/level/block/ChestBlock;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Z)Lnet/minecraft/world/Container;",
            "mResolveChest", "(" + desc(ObfChestBlock.class) + desc(ObfState.class) + desc(ObfLevel.class) + desc(ObfPos.class) + "Z)" + desc(ObfCont.class));
        addMethod(syms, "net/minecraft/world/Container", "getContainerSize", "()I", "mSz", "()I");
        addMethod(syms, "net/minecraft/world/Container", "getItem", "(I)Lnet/minecraft/world/item/ItemStack;", "mGet", "(I)" + desc(ObfStack.class));
        addMethod(syms, "net/minecraft/world/Container", "setItem", "(ILnet/minecraft/world/item/ItemStack;)V", "mSet", "(I" + desc(ObfStack.class) + ")V");
        addMethod(syms, "net/minecraft/world/Container", "getMaxStackSize", "()I", "mMax", "()I");
        addMethod(syms, "net/minecraft/world/Container", "canPlaceItem", "(ILnet/minecraft/world/item/ItemStack;)Z", "mCanPlace", "(I" + desc(ObfStack.class) + ")Z");
        addMethod(syms, "net/minecraft/world/Container", "setChanged", "()V", "mChanged", "()V");
        addMethod(syms, "net/minecraft/world/WorldlyContainer", "getSlotsForFace", "(Lnet/minecraft/core/Direction;)[I", "mSlots", "(" + desc(ObfDir.class) + ")[I");
        addMethod(syms, "net/minecraft/world/WorldlyContainer", "canPlaceItemThroughFace", "(ILnet/minecraft/world/item/ItemStack;Lnet/minecraft/core/Direction;)Z", "mCanIn", "(I" + desc(ObfStack.class) + desc(ObfDir.class) + ")Z");
        addMethod(syms, "net/minecraft/world/WorldlyContainer", "canTakeItemThroughFace", "(ILnet/minecraft/world/item/ItemStack;Lnet/minecraft/core/Direction;)Z", "mCanOut", "(I" + desc(ObfStack.class) + desc(ObfDir.class) + ")Z");
        addMethod(syms, "net/minecraft/core/Direction", "from3DDataValue", "(I)Lnet/minecraft/core/Direction;", "fromVal", "(I)" + desc(ObfDir.class));
        addField(syms, "net/minecraft/world/item/ItemStack", "EMPTY", "NONE", desc(ObfStack.class));
        addMethod(syms, "net/minecraft/world/item/ItemStack", "isEmpty", "()Z", "mEmpty", "()Z");
        addMethod(syms, "net/minecraft/world/item/ItemStack", "getCount", "()I", "mCnt", "()I");
        addMethod(syms, "net/minecraft/world/item/ItemStack", "setCount", "(I)V", "mSetCnt", "(I)V");
        addMethod(syms, "net/minecraft/world/item/ItemStack", "copy", "()Lnet/minecraft/world/item/ItemStack;", "mCopy", "()" + desc(ObfStack.class));
        addMethod(syms, "net/minecraft/world/item/ItemStack", "getMaxStackSize", "()I", "mMax", "()I");
        addMethod(syms, "net/minecraft/world/item/ItemStack", "getItem", "()Lnet/minecraft/world/item/Item;", "mItem", "()" + desc(ObfItem.class));

        SymbolTable st = buildSymbolTable(HostAbi.MC_1_21_1, syms);
        check(!st.isIdentityMode(), "1.21.1 SymbolTable is non-identity");

        final Map<String, ObfItem> items = new HashMap<String, ObfItem>();
        items.put("minecraft:coal", new ObfItem("minecraft:coal", 64));
        items.put("minecraft:raw_iron", new ObfItem("minecraft:raw_iron", 64));
        items.put("minecraft:iron_ingot", new ObfItem("minecraft:iron_ingot", 64));
        items.put("minecraft:paper", new ObfItem("minecraft:paper", 64));

        ItemResolver resolver = new ItemResolver() {
            @Override public String getItemId(Object item) { return ((ObfItem) item).id; }
            @Override public Object resolveItem(String itemId) { return items.get(itemId); }
            @Override public Object createStack(Object item, String itemId, int count, int metaId, byte[] mcp1) {
                return new ObfStack((ObfItem) item, count, metaId == 0 ? null : mcp1.clone());
            }
        };
        ComponentInternBridge.StackSerializer<Object> ser = new ComponentInternBridge.StackSerializer<Object>() {
            @Override public byte[] encodeComponents(Object stack) { return ((ObfStack) stack).patch; }
            @Override public Object decodeStack(long h, int c, int m, byte[] mcp1) { return null; }
        };

        HostDiagRing diag = new HostDiagRing();
        ComponentInternBridge cib = new ComponentInternBridge();
        VanillaPortBusBridge bridge = VanillaPortBusBridge.createReflective(
            HostAbi.MC_1_21_1, st, VanillaPortBusBridgeTest.class.getClassLoader(), resolver, cib, ser, diag);
        ReflectiveContainerOps rops = (ReflectiveContainerOps) bridge.ops();
        check(rops.isCoreBound() && rops.isSidedBound() && rops.isDoubleChestBound(), "1.21.1 reflective fully bound");
        eq(HostAbi.MC_1_21_1, rops.mcVersion(), "1.21.1 mcVersion");

        ObfLevel lvl = new ObfLevel();
        ObfChestBe dbl = new ObfChestBe(54);
        lvl.states.put("1,64,2", new ObfState(new ObfChestBlock()));
        lvl.doubleChests.put("1,64,2", dbl);
        ObfFurnaceBe furn = new ObfFurnaceBe();
        lvl.states.put("2,64,2", new ObfState(new ObfBlock()));
        lvl.bes.put("2,64,2", furn);
        lvl.states.put("3,64,2", new ObfState(new ObfProxyBlock()));
        lvl.bes.put("3,64,2", new ObfChestBe(27));

        check(bridge.resolveContainer(lvl, 1, 64, 2) == dbl, "1.21.1 double chest resolved via ChestBlock.getContainer");
        check(bridge.resolveContainer(lvl, 3, 64, 2) == null, "1.21.1 ProxyBlock skipped");
        eq(54, bridge.queryWorldSummary(lvl, 1, 64, 2, VanillaPortBusBridge.FACE_UP).totalSlots, "1.21.1 double chest 54 slots");

        // Furnace sided ops + exactMeta round-trip
        eq(10, bridge.insertItem(furn, VanillaPortBusBridge.FACE_UP, "minecraft:raw_iron", 0, 10, false, true).moved, "1.21.1 furnace UP");
        eq(5, bridge.insertItem(furn, VanillaPortBusBridge.FACE_NORTH, "minecraft:coal", 0, 5, false, true).moved, "1.21.1 furnace NORTH coal");
        eq(0, bridge.insertItem(furn, VanillaPortBusBridge.FACE_NORTH, "minecraft:raw_iron", 0, 5, false, true).moved, "1.21.1 furnace NORTH rejects ore");
        eq(0, bridge.insertItem(furn, VanillaPortBusBridge.FACE_DOWN, "minecraft:coal", 0, 1, false, true).moved, "1.21.1 furnace DOWN rejects");
        furn.mSet(2, new ObfStack(items.get("minecraft:iron_ingot"), 4));
        eq(4, bridge.extractItem(furn, VanillaPortBusBridge.FACE_DOWN, "minecraft:iron_ingot", 0, 10, false, true).moved, "1.21.1 furnace DOWN extracts output");
        check(furn.mGet(2) == ObfStack.NONE, "1.21.1 cleared slot uses ItemStack.EMPTY");

        int m1 = cib.internCanonical(makePatch("Note", 3));
        eq(2, bridge.insertItem(dbl, VanillaPortBusBridge.FACE_UP, "minecraft:paper", m1, 2, false, true).moved, "1.21.1 insert with meta");
        eq(2, bridge.insertItem(dbl, VanillaPortBusBridge.FACE_UP, "minecraft:paper", 0, 2, false, true).moved, "1.21.1 insert plain paper");
        eq(2, bridge.querySummary(dbl, VanillaPortBusBridge.FACE_UP).nonEmptyAccessibleSlots, "1.21.1 meta separated");
    }

    public static final class MinHopper {
        public static ObfCont findCont(ObfLevel lvl, ObfPos pos) {
            return lvl.doubleChests.get(pos.x + "," + pos.y + "," + pos.z);
        }
    }

    public static final class MinStack {
        public static final MinStack EMPTY = new MinStack(null, 0);
        final ObfItem item;
        int count;
        public MinStack(ObfItem item, int count) { this.item = item; this.count = count; }
        public boolean e() { return item == null || count <= 0; }
        public int c() { return count; }
        public void sc(int v) { this.count = v; }
        public int m() { return 64; }
        public ObfItem i() { return item; }
    }

    public interface MinCont {
        int sz();
        MinStack gi(int slot);
        void si(int slot, MinStack st);
        MinStack ri(int slot, int amt);
        boolean cp(int slot, MinStack st);
        void ch();
    }

    public static final class MinBe implements MinCont {
        final MinStack[] slots = new MinStack[9];
        int changed;
        int removeCalls;
        MinBe() { Arrays.fill(slots, MinStack.EMPTY); }
        @Override public int sz() { return 9; }
        @Override public MinStack gi(int s) { return slots[s]; }
        @Override public void si(int s, MinStack st) { slots[s] = st != null ? st : MinStack.EMPTY; }
        @Override public MinStack ri(int s, int amt) {
            removeCalls++;
            MinStack cur = slots[s];
            int take = Math.min(cur.count, amt);
            cur.count -= take;
            if (cur.count <= 0) slots[s] = MinStack.EMPTY;
            return new MinStack(cur.item, take);
        }
        @Override public boolean cp(int s, MinStack st) { return true; }
        @Override public void ch() { changed++; }
    }

    private static void testReflectiveMinimal121BuiltinProfile() throws Throwable {
        // Simulates minimal 1.21.1 builtin MVMAP: no copy/copyWithCount, no getMaxStackSize, uses removeItem + setCount.
        List<RawSym> syms = new ArrayList<RawSym>();
        addClass(syms, "net/minecraft/world/Container", MinCont.class);
        addClass(syms, "net/minecraft/world/item/ItemStack", MinStack.class);
        addClass(syms, "net/minecraft/world/item/Item", ObfItem.class);
        addClass(syms, "net/minecraft/world/level/Level", ObfLevel.class);
        addClass(syms, "net/minecraft/core/BlockPos", ObfPos.class);
        addMethod(syms, "net/minecraft/world/Container", "getContainerSize", "()I", "sz", "()I");
        addMethod(syms, "net/minecraft/world/Container", "getItem", "(I)Lnet/minecraft/world/item/ItemStack;", "gi", "(I)" + desc(MinStack.class));
        addMethod(syms, "net/minecraft/world/Container", "setItem", "(ILnet/minecraft/world/item/ItemStack;)V", "si", "(I" + desc(MinStack.class) + ")V");
        addMethod(syms, "net/minecraft/world/Container", "removeItem", "(II)Lnet/minecraft/world/item/ItemStack;", "ri", "(II)" + desc(MinStack.class));
        addMethod(syms, "net/minecraft/world/Container", "canPlaceItem", "(ILnet/minecraft/world/item/ItemStack;)Z", "cp", "(I" + desc(MinStack.class) + ")Z");
        addMethod(syms, "net/minecraft/world/Container", "setChanged", "()V", "ch", "()V");
        addField(syms, "net/minecraft/world/item/ItemStack", "EMPTY", "EMPTY", desc(MinStack.class));
        addMethod(syms, "net/minecraft/world/item/ItemStack", "isEmpty", "()Z", "e", "()Z");
        addMethod(syms, "net/minecraft/world/item/ItemStack", "getCount", "()I", "c", "()I");
        addMethod(syms, "net/minecraft/world/item/ItemStack", "setCount", "(I)V", "sc", "(I)V");
        addMethod(syms, "net/minecraft/world/item/ItemStack", "getMaxStackSize", "()I", "m", "()I");
        addMethod(syms, "net/minecraft/world/item/ItemStack", "getItem", "()Lnet/minecraft/world/item/Item;", "i", "()" + desc(ObfItem.class));

        final ObfItem cobble = new ObfItem("minecraft:cobblestone", 64);
        ItemResolver res = new ItemResolver() {
            @Override public String getItemId(Object item) { return ((ObfItem) item).id; }
            @Override public Object resolveItem(String id) { return "minecraft:cobblestone".equals(id) ? cobble : null; }
        };
        VanillaPortBusBridge bridge = VanillaPortBusBridge.createReflective(
            HostAbi.MC_1_21_1, buildSymbolTable(HostAbi.MC_1_21_1, syms),
            VanillaPortBusBridgeTest.class.getClassLoader(), res, null, PLAIN_STACK_SERIALIZER, new HostDiagRing());

        MinBe be = new MinBe();
        eq(10, bridge.insertItem(be, VanillaPortBusBridge.FACE_UP, "minecraft:cobblestone", 0, 10, false, true).moved, "min121 insert 10");
        // Merge in-place when copy/copyWithCount unbound
        eq(5, bridge.insertItem(be, VanillaPortBusBridge.FACE_UP, "minecraft:cobblestone", 0, 5, true, true).moved, "min121 sim merge 5");
        eq(10, be.gi(0).c(), "min121 sim merge did NOT mutate stack in place");
        eq(5, bridge.insertItem(be, VanillaPortBusBridge.FACE_UP, "minecraft:cobblestone", 0, 5, false, true).moved, "min121 real merge 5");
        eq(15, be.gi(0).c(), "min121 slot 0 now 15");
        // Extract via removeItem when copy/copyWithCount unbound
        eq(7, bridge.extractItem(be, VanillaPortBusBridge.FACE_DOWN, "minecraft:cobblestone", 0, 7, false, true).moved, "min121 extract 7");
        eq(1, be.removeCalls, "min121 used removeItem fallback");
        eq(8, be.gi(0).c(), "min121 slot 0 now 8");

        // Also verify HopperBlockEntity.getContainerAt path (when ChestBlock is unmapped)
        List<RawSym> hopSyms = new ArrayList<RawSym>();
        addClass(hopSyms, "net/minecraft/world/Container", ObfCont.class);
        addClass(hopSyms, "net/minecraft/world/level/block/entity/HopperBlockEntity", MinHopper.class);
        addClass(hopSyms, "net/minecraft/world/level/Level", ObfLevel.class);
        addClass(hopSyms, "net/minecraft/core/BlockPos", ObfPos.class);
        addMethod(hopSyms, "net/minecraft/world/level/block/entity/HopperBlockEntity", "getContainerAt",
            "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/Container;",
            "findCont", "(" + desc(ObfLevel.class) + desc(ObfPos.class) + ")" + desc(ObfCont.class));
        ReflectiveContainerOps hopOps = VanillaPortBusBridge.bindReflective(
            HostAbi.MC_1_21_1, buildSymbolTable(HostAbi.MC_1_21_1, hopSyms),
            VanillaPortBusBridgeTest.class.getClassLoader(), null, new HostDiagRing());
        check(hopOps.isDoubleChestBound(), "HopperBlockEntity.getContainerAt marks double chest bound");
        ObfLevel lvl = new ObfLevel();
        ObfChestBe dbl = new ObfChestBe(54);
        lvl.doubleChests.put("7,64,8", dbl);
        check(hopOps.resolveContainer(lvl, 7, 64, 8) == dbl, "HopperBlockEntity.getContainerAt resolves double chest");
    }

    // -------------------------------------------------------------------------
    // Test 12: Reflective binding for 26.1.2 (Mojang method names)
    // -------------------------------------------------------------------------

    public enum Mod26Dir {
        DOWN, UP, NORTH, SOUTH, WEST, EAST;
        public static Mod26Dir from3DDataValue(int v) { return values()[v]; }
    }

    public static final class Mod26Item {
        final String id;
        Mod26Item(String id) { this.id = id; }
    }

    public static final class Mod26Stack {
        public static final Mod26Stack EMPTY = new Mod26Stack(null, 0);
        final Mod26Item item;
        final int count;
        public Mod26Stack(Mod26Item item, int count) { this.item = item; this.count = count; }
        public boolean isEmpty() { return item == null || count <= 0; }
        public int getCount() { return count; }
        public Mod26Stack copyWithCount(int c) { return new Mod26Stack(item, c); }
        public int getMaxStackSize() { return 64; }
        public Mod26Item getItem() { return item; }
    }

    public interface Mod26Cont {
        int getContainerSize();
        Mod26Stack getItem(int slot);
        void setItem(int slot, Mod26Stack stack);
        int getMaxStackSize();
        boolean canPlaceItem(int slot, Mod26Stack stack);
        void setChanged();
    }

    public static final class Mod26Chest implements Mod26Cont {
        final Mod26Stack[] slots = new Mod26Stack[27];
        int changed;
        Mod26Chest() { Arrays.fill(slots, Mod26Stack.EMPTY); }
        @Override public int getContainerSize() { return 27; }
        @Override public Mod26Stack getItem(int s) { return slots[s]; }
        @Override public void setItem(int s, Mod26Stack st) { slots[s] = st; }
        @Override public int getMaxStackSize() { return 64; }
        @Override public boolean canPlaceItem(int s, Mod26Stack st) { return true; }
        @Override public void setChanged() { changed++; }
    }

    private static void testReflectiveBinding2612() throws Throwable {
        List<RawSym> syms = new ArrayList<RawSym>();
        addClass(syms, "net/minecraft/world/Container", Mod26Cont.class);
        addClass(syms, "net/minecraft/core/Direction", Mod26Dir.class);
        addClass(syms, "net/minecraft/world/item/ItemStack", Mod26Stack.class);
        addClass(syms, "net/minecraft/world/item/Item", Mod26Item.class);
        SymbolTable st = buildSymbolTable(HostAbi.MC_26_1_2, syms);
        check(st.isIdentityMode(), "26.1.2 SymbolTable is identity mode");

        final Mod26Item stone = new Mod26Item("minecraft:stone");
        ItemResolver res = new ItemResolver() {
            @Override public String getItemId(Object item) { return ((Mod26Item) item).id; }
            @Override public Object resolveItem(String id) { return "minecraft:stone".equals(id) ? stone : null; }
        };
        VanillaPortBusBridge bridge = VanillaPortBusBridge.createReflective(
            HostAbi.MC_26_1_2, st, VanillaPortBusBridgeTest.class.getClassLoader(), res, null, PLAIN_STACK_SERIALIZER, new HostDiagRing());
        check(((ReflectiveContainerOps) bridge.ops()).isCoreBound(), "26.1.2 core bound via identity method pass-through");

        Mod26Chest chest = new Mod26Chest();
        eq(70, bridge.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:stone", 0, 70, false, true).moved, "26.1.2 insert 70");
        eq(64, chest.getItem(0).getCount(), "26.1.2 slot 0 = 64");
        eq(6, chest.getItem(1).getCount(), "26.1.2 slot 1 = 6");
        eq(64, bridge.extractItem(chest, VanillaPortBusBridge.FACE_DOWN, "minecraft:stone", 0, 64, false, true).moved, "26.1.2 extract 64");
        check(chest.getItem(0) == Mod26Stack.EMPTY, "26.1.2 slot 0 cleared to EMPTY");
        eq(2, chest.changed, "26.1.2 setChanged called twice");
    }

    public static class Mod26LootChest implements Mod26Cont {
        public Object lootTable;
        public final Mod26Stack[] slots = new Mod26Stack[27];
        public int unpackCalls;
        public int getItemCalls;
        private final Mod26Item lootItem;

        Mod26LootChest(Object lootTable, Mod26Item lootItem) {
            this.lootTable = lootTable;
            this.lootItem = lootItem;
            Arrays.fill(slots, Mod26Stack.EMPTY);
        }

        public Object getLootTable() {
            return lootTable;
        }

        private void unpackIfNeeded() {
            if (lootTable != null) {
                unpackCalls++;
                lootTable = null;
                slots[0] = new Mod26Stack(lootItem, 3);
            }
        }

        @Override public int getContainerSize() { return 27; }
        @Override public Mod26Stack getItem(int s) { getItemCalls++; unpackIfNeeded(); return slots[s]; }
        @Override public void setItem(int s, Mod26Stack st) { unpackIfNeeded(); slots[s] = st; }
        @Override public int getMaxStackSize() { return 64; }
        @Override public boolean canPlaceItem(int s, Mod26Stack st) { return true; }
        @Override public void setChanged() {}
    }

    public static final class Mod26FieldOnlyLootChest implements Mod26Cont {
        private Object lootTable;
        public int getItemCalls;
        Mod26FieldOnlyLootChest(Object lootTable) { this.lootTable = lootTable; }
        @Override public int getContainerSize() { return 9; }
        @Override public Mod26Stack getItem(int s) { getItemCalls++; return Mod26Stack.EMPTY; }
        @Override public void setItem(int s, Mod26Stack st) {}
        @Override public int getMaxStackSize() { return 64; }
        @Override public boolean canPlaceItem(int s, Mod26Stack st) { return true; }
        @Override public void setChanged() {}
    }

    public static final class Mod26ResKey {
        final String id;
        Mod26ResKey(String id) { this.id = id; }
    }

    public static final class ObfLootChest implements Mod26Cont {
        public Mod26ResKey lt;
        public int getItemCalls;
        ObfLootChest(Mod26ResKey lt) { this.lt = lt; }
        public Mod26ResKey k() { return lt; }
        @Override public int getContainerSize() { return 9; }
        @Override public Mod26Stack getItem(int s) { getItemCalls++; return Mod26Stack.EMPTY; }
        @Override public void setItem(int s, Mod26Stack st) {}
        @Override public int getMaxStackSize() { return 64; }
        @Override public boolean canPlaceItem(int s, Mod26Stack st) { return true; }
        @Override public void setChanged() {}
    }

    public static final class Mod26Compound implements Mod26Cont {
        private final Mod26Cont container1;
        private final Mod26Cont container2;
        Mod26Compound(Mod26Cont a, Mod26Cont b) { this.container1 = a; this.container2 = b; }
        @Override public int getContainerSize() { return container1.getContainerSize() + container2.getContainerSize(); }
        @Override public Mod26Stack getItem(int s) {
            return s < container1.getContainerSize() ? container1.getItem(s) : container2.getItem(s - container1.getContainerSize());
        }
        @Override public void setItem(int s, Mod26Stack st) {}
        @Override public int getMaxStackSize() { return 64; }
        @Override public boolean canPlaceItem(int s, Mod26Stack st) { return true; }
        @Override public void setChanged() {}
    }

    private static void testN10SimulateLootChestAndInternBridgeReadOnly() throws Throwable {
        // 1. Un-unpacked loot chest via ReflectiveContainerOps (26.1.2 Mojang names + field-only + CompoundContainer).
        List<RawSym> syms = new ArrayList<RawSym>();
        addClass(syms, "net/minecraft/world/Container", Mod26Cont.class);
        addClass(syms, "net/minecraft/world/CompoundContainer", Mod26Compound.class);
        addClass(syms, "net/minecraft/core/Direction", Mod26Dir.class);
        addClass(syms, "net/minecraft/world/item/ItemStack", Mod26Stack.class);
        addClass(syms, "net/minecraft/world/item/Item", Mod26Item.class);
        SymbolTable st = buildSymbolTable(HostAbi.MC_26_1_2, syms);
        final Mod26Item diamond = new Mod26Item("minecraft:diamond");
        final Mod26Item stone = new Mod26Item("minecraft:stone");
        ItemResolver res = new ItemResolver() {
            @Override public String getItemId(Object item) { return ((Mod26Item) item).id; }
            @Override public Object resolveItem(String id) {
                if ("minecraft:diamond".equals(id)) return diamond;
                if ("minecraft:stone".equals(id)) return stone;
                return null;
            }
        };
        VanillaPortBusBridge bridge = VanillaPortBusBridge.createReflective(
            HostAbi.MC_26_1_2, st, VanillaPortBusBridgeTest.class.getClassLoader(), res, null, PLAIN_STACK_SERIALIZER, new HostDiagRing());

        Mod26LootChest lootChest = new Mod26LootChest("minecraft:chests/simple_dungeon", diamond);
        TransferResult simExt = bridge.extractItem(lootChest, VanillaPortBusBridge.FACE_DOWN, "minecraft:diamond", 0, 5, true, true);
        eq(0L, simExt.moved, "sim extract on unopened loot chest moves 0");
        eq(RejectReason.NOT_FOUND, simExt.rejectReason, "sim extract on unopened loot chest reports NOT_FOUND");
        eq(0, lootChest.getItemCalls, "sim extract made 0 getItem calls on unopened loot chest");
        eq(0, lootChest.unpackCalls, "sim extract made 0 unpackLootTable calls");

        TransferResult simIns = bridge.insertItem(lootChest, VanillaPortBusBridge.FACE_UP, "minecraft:stone", 0, 10, true, true);
        eq(10L, simIns.moved, "sim insert treats unopened loot chest slots as empty");
        eq(0, lootChest.getItemCalls, "sim insert made 0 getItem calls on unopened loot chest");
        eq(0, lootChest.unpackCalls, "sim insert made 0 unpackLootTable calls");

        ContainerSummary sum = bridge.querySummary(lootChest, VanillaPortBusBridge.FACE_UP);
        eq(0L, sum.totalItemCount, "querySummary on unopened loot chest reports empty");
        eq(0, lootChest.getItemCalls, "querySummary made 0 getItem calls on unopened loot chest");
        eq(0, lootChest.unpackCalls, "querySummary made 0 unpackLootTable calls");

        // Field-only lootTable variant (no getLootTable getter).
        Mod26FieldOnlyLootChest fieldOnly = new Mod26FieldOnlyLootChest("minecraft:chests/abandoned_mineshaft");
        bridge.extractItem(fieldOnly, VanillaPortBusBridge.FACE_DOWN, "", 0, 1, true, false);
        bridge.insertItem(fieldOnly, VanillaPortBusBridge.FACE_UP, "minecraft:stone", 0, 1, true, true);
        eq(0, fieldOnly.getItemCalls, "field-only lootTable skipped getItem on simulate");

        // CompoundContainer double chest where second half is unopened.
        Mod26Chest openHalf = new Mod26Chest();
        Mod26Compound dblLoot = new Mod26Compound(openHalf, lootChest);
        bridge.extractItem(dblLoot, VanillaPortBusBridge.FACE_DOWN, "", 0, 1, true, false);
        eq(0, lootChest.getItemCalls, "double chest with unopened half skipped getItem on simulate");
        eq(0, lootChest.unpackCalls, "double chest with unopened half did not unpack");

        // Real (simulate == false) extract unpacks and pulls the 3 diamonds.
        TransferResult realExt = bridge.extractItem(lootChest, VanillaPortBusBridge.FACE_DOWN, "minecraft:diamond", 0, 5, false, true);
        eq(3L, realExt.moved, "real extract unpacked 3 diamonds");
        eq(1, lootChest.unpackCalls, "real extract unpacked exactly once");

        // Obfuscated RandomizableContainerBlockEntity mapped via SymbolTable (1.21.1).
        List<RawSym> obfSyms = new ArrayList<RawSym>();
        addClass(obfSyms, "net/minecraft/world/Container", Mod26Cont.class);
        addClass(obfSyms, "net/minecraft/world/level/block/entity/RandomizableContainerBlockEntity", ObfLootChest.class);
        addClass(obfSyms, "net/minecraft/resources/ResourceKey", Mod26ResKey.class);
        addClass(obfSyms, "net/minecraft/world/item/ItemStack", Mod26Stack.class);
        addClass(obfSyms, "net/minecraft/world/item/Item", Mod26Item.class);
        addMethod(obfSyms, "net/minecraft/world/Container", "getContainerSize", "()I", "getContainerSize", "()I");
        addMethod(obfSyms, "net/minecraft/world/Container", "getItem", "(I)Lnet/minecraft/world/item/ItemStack;", "getItem", "(I)" + desc(Mod26Stack.class));
        addMethod(obfSyms, "net/minecraft/world/Container", "setItem", "(ILnet/minecraft/world/item/ItemStack;)V", "setItem", "(I" + desc(Mod26Stack.class) + ")V");
        addMethod(obfSyms, "net/minecraft/world/Container", "getMaxStackSize", "()I", "getMaxStackSize", "()I");
        addMethod(obfSyms, "net/minecraft/world/Container", "canPlaceItem", "(ILnet/minecraft/world/item/ItemStack;)Z", "canPlaceItem", "(I" + desc(Mod26Stack.class) + ")Z");
        addMethod(obfSyms, "net/minecraft/world/Container", "setChanged", "()V", "setChanged", "()V");
        addMethod(obfSyms, "net/minecraft/world/level/block/entity/RandomizableContainerBlockEntity", "getLootTable",
            "()Lnet/minecraft/resources/ResourceKey;", "k", "()" + desc(Mod26ResKey.class));
        addField(obfSyms, "net/minecraft/world/item/ItemStack", "EMPTY", "EMPTY", desc(Mod26Stack.class));
        addMethod(obfSyms, "net/minecraft/world/item/ItemStack", "isEmpty", "()Z", "isEmpty", "()Z");
        addMethod(obfSyms, "net/minecraft/world/item/ItemStack", "getCount", "()I", "getCount", "()I");
        addMethod(obfSyms, "net/minecraft/world/item/ItemStack", "getMaxStackSize", "()I", "getMaxStackSize", "()I");
        addMethod(obfSyms, "net/minecraft/world/item/ItemStack", "getItem", "()Lnet/minecraft/world/item/Item;", "getItem", "()" + desc(Mod26Item.class));
        VanillaPortBusBridge obfBridge = VanillaPortBusBridge.createReflective(
            HostAbi.MC_1_21_1, buildSymbolTable(HostAbi.MC_1_21_1, obfSyms),
            VanillaPortBusBridgeTest.class.getClassLoader(), res, null, PLAIN_STACK_SERIALIZER, new HostDiagRing());
        ObfLootChest obfChest = new ObfLootChest(new Mod26ResKey("minecraft:chests/end_city"));
        obfBridge.extractItem(obfChest, VanillaPortBusBridge.FACE_DOWN, "", 0, 1, true, false);
        eq(0, obfChest.getItemCalls, "obfuscated mapped RandomizableContainerBlockEntity skipped getItem on simulate");
        obfChest.lt = null;
        obfBridge.extractItem(obfChest, VanillaPortBusBridge.FACE_DOWN, "", 0, 1, true, false);
        check(obfChest.getItemCalls > 0, "once lootTable is null, getItem runs normally");

        // 2. ComponentInternBridge receives 0 new entries and 0 delta emissions on simulate == true.
        final int[] deltas = { 0 };
        ComponentInternBridge cib = new ComponentInternBridge(new ComponentInternBridge.DeltaSink() {
            @Override
            public boolean onDelta(long channelHash, int metaId, byte[] frame, int off, int len) {
                deltas[0]++;
                return true;
            }
        });
        int knownMeta = cib.internCanonical(makePatch("Known Ticket", 1));
        int knownRefsBefore = cib.refCount(knownMeta);
        int sizeBefore = cib.size();
        int deltasBefore = deltas[0];

        MockOps ops = new MockOps();
        VanillaPortBusBridge metaBridge = newMockBridge(ops, cib, new HostDiagRing());
        SimpleMockContainer chest = new SimpleMockContainer(4);
        chest.putRaw(0, new MockStack("minecraft:paper", 5, 64, makePatch("Uninterned Relic", 77)));
        chest.putRaw(1, new MockStack("minecraft:paper", 4, 64, makePatch("Known Ticket", 1)));

        TransferResult sInsPlain = metaBridge.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:paper", 0, 10, true, true);
        eq(10L, sInsPlain.moved, "sim insert plain into remaining empty slots");
        eq(sizeBefore, cib.size(), "sim insert plain added 0 ComponentInternBridge entries");
        eq(deltasBefore, deltas[0], "sim insert plain emitted 0 deltas");
        eq(knownRefsBefore, cib.refCount(knownMeta), "sim insert plain left knownMeta refCount unchanged");

        TransferResult sInsKnown = metaBridge.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:paper", knownMeta, 10, true, true);
        eq(10L, sInsKnown.moved, "sim insert knownMeta merges into slot 1");
        eq(sizeBefore, cib.size(), "sim insert knownMeta added 0 entries");
        eq(deltasBefore, deltas[0], "sim insert knownMeta emitted 0 deltas");
        eq(knownRefsBefore, cib.refCount(knownMeta), "sim insert knownMeta left refCount unchanged");

        TransferResult sExtExact = metaBridge.extractItem(chest, VanillaPortBusBridge.FACE_DOWN, "minecraft:paper", 0, 10, true, true);
        eq(0L, sExtExact.moved, "sim extract exact plain skips both meta stacks");
        eq(sizeBefore, cib.size(), "sim extract exact added 0 entries");

        TransferResult sExtKnown = metaBridge.extractItem(chest, VanillaPortBusBridge.FACE_DOWN, "minecraft:paper", knownMeta, 10, true, true);
        eq(4L, sExtKnown.moved, "sim extract exact knownMeta finds 4");
        eq(sizeBefore, cib.size(), "sim extract exact knownMeta added 0 entries");

        TransferResult sExtFuzzy = metaBridge.extractItem(chest, VanillaPortBusBridge.FACE_DOWN, "minecraft:paper", 0, 10, true, false);
        eq(9L, sExtFuzzy.moved, "sim extract fuzzy counts both stacks without interning");
        eq(sizeBefore, cib.size(), "sim extract fuzzy added 0 entries");
        eq(deltasBefore, deltas[0], "sim extract fuzzy emitted 0 deltas");

        ContainerSummary roSum = metaBridge.querySummary(chest, VanillaPortBusBridge.FACE_UP, true);
        eq(9L, roSum.totalItemCount, "read-only querySummary counts both stacks");
        eq(sizeBefore, cib.size(), "read-only querySummary added 0 entries");

        // Real extract interns the previously un-interned stack.
        TransferResult rExtFuzzy = metaBridge.extractItem(chest, VanillaPortBusBridge.FACE_DOWN, "minecraft:paper", 0, 5, false, false);
        eq(5L, rExtFuzzy.moved, "real extract moved 5");
        eq(sizeBefore + 1, cib.size(), "real extract interned the new stack");
    }

    // -------------------------------------------------------------------------
    // Test 13: Reflective binding for 1.7.10 (IInventory + ISidedInventory + BlockChest)
    // -------------------------------------------------------------------------

    public static final class L17Item {
        final String id;
        L17Item(String id) { this.id = id; }
    }

    public static final class L17Stack {
        public final L17Item item;
        public int sz;
        public L17Stack(L17Item item, int sz) { this.item = item; this.sz = sz; }
        public L17Item gi() { return item; }
        public int gm() { return 64; }
        public L17Stack cp() { return new L17Stack(item, sz); }
    }

    public interface L17Inv {
        int aSz();
        L17Stack aGet(int slot);
        void aSet(int slot, L17Stack stack);
        int aLim();
        boolean aValid(int slot, L17Stack stack);
        void aDirty();
    }

    public interface L17Sided extends L17Inv {
        int[] sSlots(int side);
        boolean sIn(int slot, L17Stack stack, int side);
        boolean sOut(int slot, L17Stack stack, int side);
    }

    public static class L17Block {}
    public static class L17Tile {}

    public static final class L17BlockChest extends L17Block {
        public L17Inv mergedInv(L17World w, int x, int y, int z) {
            return w.doubleChests.get(x + "," + y + "," + z);
        }
    }

    public static final class L17World {
        final Map<String, L17Block> blocks = new HashMap<String, L17Block>();
        final Map<String, L17Tile> tiles = new HashMap<String, L17Tile>();
        final Map<String, L17Inv> doubleChests = new HashMap<String, L17Inv>();
        public L17Block gb(int x, int y, int z) { return blocks.get(x + "," + y + "," + z); }
        public L17Tile gt(int x, int y, int z) { return tiles.get(x + "," + y + "," + z); }
    }

    public static final class L17LargeChest implements L17Inv {
        final L17Stack[] slots = new L17Stack[54];
        int dirty;
        @Override public int aSz() { return 54; }
        @Override public L17Stack aGet(int s) { return slots[s]; }
        @Override public void aSet(int s, L17Stack st) { slots[s] = st; }
        @Override public int aLim() { return 64; }
        @Override public boolean aValid(int s, L17Stack st) { return true; }
        @Override public void aDirty() { dirty++; }
    }

    public static final class L17Furnace extends L17Tile implements L17Sided {
        final L17Stack[] slots = new L17Stack[3];
        int dirty;
        @Override public int aSz() { return 3; }
        @Override public L17Stack aGet(int s) { return slots[s]; }
        @Override public void aSet(int s, L17Stack st) { slots[s] = st; }
        @Override public int aLim() { return 64; }
        @Override public boolean aValid(int s, L17Stack st) {
            if (s == 2) return false;
            return s != 1 || "minecraft:coal".equals(st.item.id);
        }
        @Override public void aDirty() { dirty++; }
        @Override public int[] sSlots(int side) {
            if (side == 1) return new int[] { 0 };
            if (side == 0) return new int[] { 2 };
            return new int[] { 1 };
        }
        @Override public boolean sIn(int s, L17Stack st, int side) { return side != 0 && aValid(s, st); }
        @Override public boolean sOut(int s, L17Stack st, int side) { return true; }
    }

    public static final class L17ProxyTile extends L17Tile implements L17Inv {
        @SuppressWarnings("unused")
        public int marrowDefId = 9;
        @Override public int aSz() { return 1; }
        @Override public L17Stack aGet(int s) { return null; }
        @Override public void aSet(int s, L17Stack st) {}
        @Override public int aLim() { return 64; }
        @Override public boolean aValid(int s, L17Stack st) { return true; }
        @Override public void aDirty() {}
    }

    private static void testReflectiveBinding1710Obfuscated() throws Throwable {
        List<RawSym> syms = new ArrayList<RawSym>();
        addClass(syms, "net/minecraft/inventory/IInventory", L17Inv.class);
        addClass(syms, "net/minecraft/inventory/ISidedInventory", L17Sided.class);
        addClass(syms, "net/minecraft/block/BlockChest", L17BlockChest.class);
        addClass(syms, "net/minecraft/block/Block", L17Block.class);
        addClass(syms, "net/minecraft/tileentity/TileEntity", L17Tile.class);
        addClass(syms, "net/minecraft/world/World", L17World.class);
        addClass(syms, "net/minecraft/item/ItemStack", L17Stack.class);
        addClass(syms, "net/minecraft/item/Item", L17Item.class);

        addMethod(syms, "net/minecraft/world/World", "getBlock", "(III)Lnet/minecraft/block/Block;", "gb", "(III)" + desc(L17Block.class));
        addMethod(syms, "net/minecraft/world/World", "getTileEntity", "(III)Lnet/minecraft/tileentity/TileEntity;", "gt", "(III)" + desc(L17Tile.class));
        addMethod(syms, "net/minecraft/inventory/IInventory", "getSizeInventory", "()I", "aSz", "()I");
        addMethod(syms, "net/minecraft/inventory/IInventory", "getStackInSlot", "(I)Lnet/minecraft/item/ItemStack;", "aGet", "(I)" + desc(L17Stack.class));
        addMethod(syms, "net/minecraft/inventory/IInventory", "setInventorySlotContents", "(ILnet/minecraft/item/ItemStack;)V", "aSet", "(I" + desc(L17Stack.class) + ")V");
        addMethod(syms, "net/minecraft/inventory/IInventory", "getInventoryStackLimit", "()I", "aLim", "()I");
        addMethod(syms, "net/minecraft/inventory/IInventory", "isItemValidForSlot", "(ILnet/minecraft/item/ItemStack;)Z", "aValid", "(I" + desc(L17Stack.class) + ")Z");
        addMethod(syms, "net/minecraft/inventory/IInventory", "markDirty", "()V", "aDirty", "()V");
        addMethod(syms, "net/minecraft/inventory/ISidedInventory", "getAccessibleSlotsFromSide", "(I)[I", "sSlots", "(I)[I");
        addMethod(syms, "net/minecraft/inventory/ISidedInventory", "canInsertItem", "(ILnet/minecraft/item/ItemStack;I)Z", "sIn", "(I" + desc(L17Stack.class) + "I)Z");
        addMethod(syms, "net/minecraft/inventory/ISidedInventory", "canExtractItem", "(ILnet/minecraft/item/ItemStack;I)Z", "sOut", "(I" + desc(L17Stack.class) + "I)Z");
        addField(syms, "net/minecraft/item/ItemStack", "stackSize", "sz", "I");
        addMethod(syms, "net/minecraft/item/ItemStack", "getItem", "()Lnet/minecraft/item/Item;", "gi", "()" + desc(L17Item.class));
        addMethod(syms, "net/minecraft/item/ItemStack", "getMaxStackSize", "()I", "gm", "()I");
        addMethod(syms, "net/minecraft/item/ItemStack", "copy", "()Lnet/minecraft/item/ItemStack;", "cp", "()" + desc(L17Stack.class));
        // Note: BlockChest.mergedInv intentionally unmapped to verify unambiguous (World,int,int,int)->IInventory fallback.

        SymbolTable st = buildSymbolTable(HostAbi.MC_1_7_10, syms);
        final Map<String, L17Item> items = new HashMap<String, L17Item>();
        items.put("minecraft:coal", new L17Item("minecraft:coal"));
        items.put("minecraft:iron_ore", new L17Item("minecraft:iron_ore"));
        items.put("minecraft:iron_ingot", new L17Item("minecraft:iron_ingot"));
        ItemResolver res = new ItemResolver() {
            @Override public String getItemId(Object item) { return ((L17Item) item).id; }
            @Override public Object resolveItem(String id) { return items.get(id); }
        };
        VanillaPortBusBridge bridge = VanillaPortBusBridge.createReflective(
            HostAbi.MC_1_7_10, st, VanillaPortBusBridgeTest.class.getClassLoader(), res, null, PLAIN_STACK_SERIALIZER, new HostDiagRing());
        ReflectiveContainerOps rops = (ReflectiveContainerOps) bridge.ops();
        check(rops.isCoreBound() && rops.isSidedBound() && rops.isDoubleChestBound(), "1.7.10 reflective fully bound");

        L17World w = new L17World();
        L17LargeChest large = new L17LargeChest();
        w.blocks.put("0,64,0", new L17BlockChest());
        w.doubleChests.put("0,64,0", large);
        L17Furnace furn = new L17Furnace();
        w.tiles.put("1,64,0", furn);
        w.tiles.put("2,64,0", new L17ProxyTile());

        check(bridge.resolveContainer(w, 0, 64, 0) == large, "1.7.10 double chest resolved");
        check(bridge.resolveContainer(w, 2, 64, 0) == null, "1.7.10 ProxyTile skipped");
        eq(54, bridge.queryWorldSummary(w, 0, 64, 0, VanillaPortBusBridge.FACE_UP).totalSlots, "1.7.10 54 slots");

        eq(6, bridge.insertItem(furn, VanillaPortBusBridge.FACE_NORTH, "minecraft:coal", 0, 6, false, true).moved, "1.7.10 furnace NORTH coal");
        eq(0, bridge.insertItem(furn, VanillaPortBusBridge.FACE_DOWN, "minecraft:coal", 0, 1, false, true).moved, "1.7.10 furnace DOWN rejects");
        eq(1, furn.dirty, "1.7.10 markDirty called once");
        furn.aSet(2, new L17Stack(items.get("minecraft:iron_ingot"), 3));
        eq(3, bridge.extractItem(furn, VanillaPortBusBridge.FACE_DOWN, "minecraft:iron_ingot", 0, 10, false, true).moved, "1.7.10 furnace DOWN extract");
        check(furn.aGet(2) == null, "1.7.10 cleared slot is null");
        eq(2, furn.dirty, "1.7.10 markDirty called on extract");
    }

    // -------------------------------------------------------------------------
    // Test 14: Graceful unbound identity SymbolTable
    // -------------------------------------------------------------------------

    private static void testReflectiveIdentityMissingClasses() {
        HostDiagRing diag = new HostDiagRing();
        ReflectiveContainerOps ops = VanillaPortBusBridge.bindReflective(
            HostAbi.MC_26_1_2, SymbolTable.identity(HostAbi.MC_26_1_2),
            VanillaPortBusBridgeTest.class.getClassLoader(), null, diag);
        check(!ops.isCoreBound(), "identity without MC classes not bound");
        check(diag.size() > 0, "diagnostic emitted when unbound");
    }

    // -------------------------------------------------------------------------
    // Test 15: CMD_STORAGE_TRANSFER codec & edge cases
    // -------------------------------------------------------------------------

    private static void testStorageTransferRequestCodec() {
        check(StorageTransferRequest.decode(null, 0, 0, 0) == null, "null payload -> null");
        check(StorageTransferRequest.decode(new byte[39], 0, 39, 0) == null, "short payload -> null");

        byte[] idBytes = "minecraft:iron_ingot\0\0".getBytes(StandardCharsets.UTF_8);
        byte[] pkt = new byte[40 + idBytes.length];
        Xxh64.putLe32(pkt, 0, 0);
        Xxh64.putLe32(pkt, 4, 12);
        Xxh64.putLe32(pkt, 8, 65);
        Xxh64.putLe32(pkt, 12, -3);
        pkt[16] = (byte) VanillaPortBusBridge.FACE_UP;
        pkt[17] = (byte) VanillaPortBusBridge.STORAGE_FLAG_EXACT_META;
        pkt[18] = (byte) idBytes.length;
        pkt[19] = (byte) (idBytes.length >>> 8);
        Xxh64.putLe32(pkt, 20, 0);
        long delta = 25L;
        Xxh64.putLe32(pkt, 24, (int) delta);
        Xxh64.putLe32(pkt, 28, (int) (delta >>> 32));
        System.arraycopy(idBytes, 0, pkt, 40, idBytes.length);

        StorageTransferRequest req = StorageTransferRequest.decode(pkt, 0, pkt.length, VanillaPortBusBridge.STORAGE_FLAG_SIMULATE);
        check(req != null && req.simulate && req.exactMeta, "decoded flags");
        eq("minecraft:iron_ingot", req.itemId, "decoded itemId trimmed of NULs");
        eq(25L, req.delta, "decoded delta");
        eq(12, req.x, "decoded x");

        MockOps ops = new MockOps();
        VanillaPortBusBridge bridge = newMockBridge(ops, new ComponentInternBridge(), new HostDiagRing());
        MockWorld world = new MockWorld();
        SimpleMockContainer chest = new SimpleMockContainer(9);
        world.put(12, 65, -3, chest);
        eq(25L, bridge.executeStorageTransfer(world, req).moved, "executeStorageTransfer simulate");
        eq(0L, bridge.querySummary(chest, VanillaPortBusBridge.FACE_UP).totalItemCount, "simulate did not modify");

        StorageTransferRequest realReq = StorageTransferRequest.decode(pkt, 0, pkt.length, 0);
        eq(25L, bridge.executeStorageTransfer(world, realReq).moved, "executeStorageTransfer real");
        eq(25L, bridge.querySummary(chest, VanillaPortBusBridge.FACE_UP).totalItemCount, "real inserted 25");

        // Long.MIN_VALUE safe clamp (no overflow)
        TransferResult extMin = bridge.transfer(chest, VanillaPortBusBridge.FACE_DOWN, "minecraft:iron_ingot", 0, Long.MIN_VALUE, false, true);
        eq(25L, extMin.moved, "Long.MIN_VALUE extract drains cleanly");
    }

    // -------------------------------------------------------------------------
    // Test 16: Exact item conservation across 1,500 random insert/extract ops
    // -------------------------------------------------------------------------

    private static final class ItemMeta {
        final String id;
        final int meta;

        ItemMeta(String id, int meta) {
            this.id = id;
            this.meta = meta;
        }

        @Override public boolean equals(Object o) {
            if (!(o instanceof ItemMeta)) return false;
            ItemMeta m = (ItemMeta) o;
            return meta == m.meta && id.equals(m.id);
        }

        @Override public int hashCode() { return 31 * id.hashCode() + meta; }
    }

    private static void testRandomConservation1500Ops() {
        MockOps ops = new MockOps();
        ComponentInternBridge cib = new ComponentInternBridge();
        VanillaPortBusBridge bridge = newMockBridge(ops, cib, new HostDiagRing());
        int metaA = cib.internCanonical(makePatch("Alpha", 1));
        int metaB = cib.internCanonical(makePatch("Beta", 2));

        List<ItemMeta> catalog = Arrays.asList(
            new ItemMeta("minecraft:cobblestone", 0),
            new ItemMeta("minecraft:coal", 0),
            new ItemMeta("minecraft:raw_iron", 0),
            new ItemMeta("minecraft:iron_ingot", 0),
            new ItemMeta("minecraft:ender_pearl", 0),
            new ItemMeta("minecraft:diamond_sword", 0),
            new ItemMeta("minecraft:paper", 0),
            new ItemMeta("minecraft:paper", metaA),
            new ItemMeta("minecraft:paper", metaB),
            new ItemMeta("minecraft:shulker_box", 0)
        );

        SimpleMockContainer chest = new SimpleMockContainer(27, 64);
        MockDoubleChest dbl = new MockDoubleChest(new SimpleMockContainer(27), new SimpleMockContainer(27));
        MockFurnace furnace = new MockFurnace();
        MockShulkerBox shulker = new MockShulkerBox();
        SimpleMockContainer hopper16 = new SimpleMockContainer(5, 16);
        List<MockContainer> containers = Arrays.asList(chest, dbl, furnace, shulker, hopper16);

        final long initialEach = 10_000L;
        Map<ItemMeta, Long> bank = new LinkedHashMap<ItemMeta, Long>();
        for (ItemMeta im : catalog) {
            bank.put(im, Long.valueOf(initialEach));
        }

        Random rng = new Random(0x5650425553L);
        int[] faces = {
            VanillaPortBusBridge.FACE_DOWN, VanillaPortBusBridge.FACE_UP,
            VanillaPortBusBridge.FACE_NORTH, VanillaPortBusBridge.FACE_SOUTH,
            VanillaPortBusBridge.FACE_WEST, VanillaPortBusBridge.FACE_EAST
        };
        ComponentInternBridge.StackSerializer<Object> ser = ops.serializer();
        boolean ok = true;

        for (int step = 0; step < 1500 && ok; step++) {
            MockContainer c = containers.get(rng.nextInt(containers.size()));
            int face = faces[rng.nextInt(faces.length)];
            ItemMeta im = catalog.get(rng.nextInt(catalog.size()));
            long amount = 1 + rng.nextInt(130);
            boolean doInsert = rng.nextBoolean();

            if (doInsert) {
                long avail = bank.get(im).longValue();
                if (avail <= 0) {
                    continue;
                }
                long req = Math.min(amount, avail);
                long fpBefore = bridge.querySummary(c, VanillaPortBusBridge.FACE_NONE).fingerprint;
                int chBefore = c.changedCount();
                TransferResult sim = bridge.insertItem(c, face, im.id, im.meta, req, true, true);
                if (bridge.querySummary(c, VanillaPortBusBridge.FACE_NONE).fingerprint != fpBefore
                        || c.changedCount() != chBefore) {
                    check(false, "step " + step + " sim insert mutated container");
                    ok = false;
                    break;
                }
                TransferResult real = bridge.insertItem(c, face, im.id, im.meta, req, false, true);
                if (real.moved != sim.moved) {
                    check(false, "step " + step + " sim/real insert mismatch: " + sim.moved + " vs " + real.moved);
                    ok = false;
                    break;
                }
                if (c.changedCount() != chBefore + (real.moved > 0 ? 1 : 0)) {
                    check(false, "step " + step + " setChanged mismatch on insert");
                    ok = false;
                    break;
                }
                if (c == furnace && face == VanillaPortBusBridge.FACE_DOWN && real.moved > 0) {
                    check(false, "step " + step + " inserted into furnace DOWN");
                    ok = false;
                    break;
                }
                bank.put(im, Long.valueOf(avail - real.moved));
            } else {
                boolean exact = rng.nextBoolean();
                boolean wildcard = rng.nextInt(5) == 0;
                String reqId = wildcard ? "" : im.id;
                long fpBefore = bridge.querySummary(c, VanillaPortBusBridge.FACE_NONE).fingerprint;
                int chBefore = c.changedCount();
                TransferResult sim = bridge.extractItem(c, face, reqId, im.meta, amount, true, exact);
                if (bridge.querySummary(c, VanillaPortBusBridge.FACE_NONE).fingerprint != fpBefore
                        || c.changedCount() != chBefore) {
                    check(false, "step " + step + " sim extract mutated container");
                    ok = false;
                    break;
                }
                TransferResult real = bridge.extractItem(c, face, reqId, im.meta, amount, false, exact);
                if (real.moved != sim.moved) {
                    check(false, "step " + step + " sim/real extract mismatch: " + sim.moved + " vs " + real.moved);
                    ok = false;
                    break;
                }
                if (c.changedCount() != chBefore + (real.moved > 0 ? 1 : 0)) {
                    check(false, "step " + step + " setChanged mismatch on extract");
                    ok = false;
                    break;
                }
                long breakdownSum = 0L;
                for (StackEntry se : real.extractedStacks()) {
                    ItemMeta key = new ItemMeta(se.itemId, se.metaId);
                    bank.put(key, Long.valueOf(bank.get(key).longValue() + se.count));
                    breakdownSum += se.count;
                }
                if (breakdownSum != real.moved) {
                    check(false, "step " + step + " extractedStacks sum mismatch");
                    ok = false;
                    break;
                }
            }

            // Check per-slot bounds and domain invariants every step
            for (MockContainer mc : containers) {
                for (int s = 0; s < mc.size(); s++) {
                    MockStack st = mc.get(s);
                    if (st == null) continue;
                    int cap = Math.min(mc.maxStack(), st.maxStack);
                    if (st.count <= 0 || st.count > cap) {
                        check(false, "step " + step + " slot count out of bounds: " + st.count + " cap=" + cap);
                        ok = false;
                        break;
                    }
                    if (mc == shulker && st.itemId.endsWith("shulker_box")) {
                        check(false, "step " + step + " shulker found inside shulker");
                        ok = false;
                        break;
                    }
                    if (mc == furnace && s == 1 && !MockFurnace.isFuel(st) && !"minecraft:bucket".equals(st.itemId)) {
                        check(false, "step " + step + " non-fuel in furnace slot 1: " + st.itemId);
                        ok = false;
                        break;
                    }
                }
            }
        }

        // Verify exact conservation across bank + all 5 containers
        Map<ItemMeta, Long> totals = new LinkedHashMap<ItemMeta, Long>(bank);
        for (MockContainer mc : containers) {
            for (int s = 0; s < mc.size(); s++) {
                MockStack st = mc.get(s);
                if (st == null || st.isEmpty()) continue;
                int meta = cib.internStack(st, ser);
                ItemMeta key = new ItemMeta(st.itemId, meta);
                totals.put(key, Long.valueOf(totals.get(key).longValue() + st.count));
            }
        }
        boolean conserved = true;
        for (ItemMeta im : catalog) {
            if (totals.get(im).longValue() != initialEach) {
                conserved = false;
                check(false, "conservation failed for " + im.id + " meta=" + im.meta + ": got " + totals.get(im));
            }
        }
        check(ok && conserved, "1,500 random insert/extract ops conserved every (itemId, metaId) exactly");
    }

    public static final class FailingObfChest implements ObfCont {
        final ObfStack[] slots;
        int failSlot = -1;
        int changed;
        FailingObfChest(int n) {
            slots = new ObfStack[n];
            Arrays.fill(slots, ObfStack.NONE);
        }
        @Override public int mSz() { return slots.length; }
        @Override public ObfStack mGet(int s) { return slots[s]; }
        @Override public void mSet(int s, ObfStack st) {
            if (s == failSlot) {
                throw new RuntimeException("simulated setItem failure on slot " + s);
            }
            slots[s] = st != null ? st : ObfStack.NONE;
        }
        @Override public int mMax() { return 64; }
        @Override public boolean mCanPlace(int s, ObfStack st) { return true; }
        @Override public void mChanged() { changed++; }
    }

    private static void testHardeningAndAntiDupeRollback() throws Throwable {
        // 1. StorageTransferRequest.decode rejects truncated idLen > avail and invalid UTF-8.
        byte[] trunc = new byte[44];
        trunc[16] = (byte) VanillaPortBusBridge.FACE_UP;
        trunc[18] = 10; // declares 10 bytes, only 4 available
        trunc[19] = 0;
        check(StorageTransferRequest.decode(trunc, 0, trunc.length, 0) == null,
            "StorageTransferRequest.decode rejects idLen > avail");

        byte[] badUtf8 = new byte[42];
        badUtf8[16] = (byte) VanillaPortBusBridge.FACE_UP;
        badUtf8[18] = 2;
        badUtf8[19] = 0;
        badUtf8[40] = (byte) 0xFF;
        badUtf8[41] = (byte) 0xFE;
        check(StorageTransferRequest.decode(badUtf8, 0, badUtf8.length, 0) == null,
            "StorageTransferRequest.decode rejects invalid UTF-8");

        // 2. Negative amounts rejected cleanly on insertItem and extractItem.
        MockOps mockOps = new MockOps();
        VanillaPortBusBridge mockBridge = newMockBridge(mockOps, new ComponentInternBridge(), new HostDiagRing());
        SimpleMockContainer simple = new SimpleMockContainer(4);
        simple.putRaw(0, new MockStack("minecraft:stone", 16, 64, null));
        TransferResult negIn = mockBridge.insertItem(simple, VanillaPortBusBridge.FACE_UP, "minecraft:stone", 0, -5L, false, true);
        eq(0L, negIn.moved, "negative insert moved == 0");
        eq(RejectReason.ZERO_AMOUNT, negIn.rejectReason, "negative insert rejectReason == ZERO_AMOUNT");
        TransferResult negOut = mockBridge.extractItem(simple, VanillaPortBusBridge.FACE_DOWN, "minecraft:stone", 0, Long.MIN_VALUE, false, true);
        eq(0L, negOut.moved, "Long.MIN_VALUE extractItem moved == 0");
        eq(RejectReason.ZERO_AMOUNT, negOut.rejectReason, "Long.MIN_VALUE extractItem rejectReason == ZERO_AMOUNT");
        eq(16L, mockBridge.querySummary(simple, VanillaPortBusBridge.FACE_NONE).totalItemCount, "negative ops do not mutate");

        // 3. Unbound ReflectiveContainerOps.setItem throws instead of silently no-oping.
        ReflectiveContainerOps unbound = VanillaPortBusBridge.bindReflective(
            HostAbi.MC_26_1_2, SymbolTable.identity(HostAbi.MC_26_1_2),
            VanillaPortBusBridgeTest.class.getClassLoader(), null, new HostDiagRing());
        boolean threwUnbound = false;
        try {
            unbound.setItem(new Object(), 0, null);
        } catch (IllegalStateException expected) {
            threwUnbound = true;
        }
        check(threwUnbound, "unbound ReflectiveContainerOps.setItem throws IllegalStateException");

        // 4. ReflectiveContainerOps.setItem failure propagates so partial insert does not void
        //    and partial extract does not dupe.
        List<RawSym> syms = new ArrayList<RawSym>();
        addClass(syms, "net/minecraft/world/Container", ObfCont.class);
        addClass(syms, "net/minecraft/world/item/ItemStack", ObfStack.class);
        addClass(syms, "net/minecraft/world/item/Item", ObfItem.class);
        addMethod(syms, "net/minecraft/world/Container", "getContainerSize", "()I", "mSz", "()I");
        addMethod(syms, "net/minecraft/world/Container", "getItem", "(I)Lnet/minecraft/world/item/ItemStack;", "mGet", "(I)" + desc(ObfStack.class));
        addMethod(syms, "net/minecraft/world/Container", "setItem", "(ILnet/minecraft/world/item/ItemStack;)V", "mSet", "(I" + desc(ObfStack.class) + ")V");
        addMethod(syms, "net/minecraft/world/Container", "getMaxStackSize", "()I", "mMax", "()I");
        addMethod(syms, "net/minecraft/world/Container", "canPlaceItem", "(ILnet/minecraft/world/item/ItemStack;)Z", "mCanPlace", "(I" + desc(ObfStack.class) + ")Z");
        addMethod(syms, "net/minecraft/world/Container", "setChanged", "()V", "mChanged", "()V");
        addField(syms, "net/minecraft/world/item/ItemStack", "EMPTY", "NONE", desc(ObfStack.class));
        addMethod(syms, "net/minecraft/world/item/ItemStack", "isEmpty", "()Z", "mEmpty", "()Z");
        addMethod(syms, "net/minecraft/world/item/ItemStack", "getCount", "()I", "mCnt", "()I");
        addMethod(syms, "net/minecraft/world/item/ItemStack", "setCount", "(I)V", "mSetCnt", "(I)V");
        addMethod(syms, "net/minecraft/world/item/ItemStack", "copy", "()Lnet/minecraft/world/item/ItemStack;", "mCopy", "()" + desc(ObfStack.class));
        addMethod(syms, "net/minecraft/world/item/ItemStack", "getMaxStackSize", "()I", "mMax", "()I");
        addMethod(syms, "net/minecraft/world/item/ItemStack", "getItem", "()Lnet/minecraft/world/item/Item;", "mItem", "()" + desc(ObfItem.class));

        final ObfItem iron = new ObfItem("minecraft:iron_ingot", 64);
        ItemResolver res = new ItemResolver() {
            @Override public String getItemId(Object item) { return ((ObfItem) item).id; }
            @Override public Object resolveItem(String id) { return "minecraft:iron_ingot".equals(id) ? iron : null; }
        };
        VanillaPortBusBridge refBridge = VanillaPortBusBridge.createReflective(
            HostAbi.MC_1_21_1, buildSymbolTable(HostAbi.MC_1_21_1, syms),
            VanillaPortBusBridgeTest.class.getClassLoader(), res, null, OBF_STACK_SERIALIZER, new HostDiagRing());

        FailingObfChest chest = new FailingObfChest(2);
        chest.failSlot = 1;
        TransferResult partIn = refBridge.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:iron_ingot", 0, 100L, false, true);
        eq(64L, partIn.moved, "partial insert reports only slot 0 (no void)");
        eq(64, chest.slots[0].count, "slot 0 filled to 64");
        check(chest.slots[1] == ObfStack.NONE, "slot 1 untouched after setItem failure");
        check(refBridge.errorCount() > 0L, "insert setItem failure recorded in errorCount");

        chest.slots[1] = new ObfStack(iron, 30);
        TransferResult partOut = refBridge.extractItem(chest, VanillaPortBusBridge.FACE_DOWN, "minecraft:iron_ingot", 0, 80L, false, true);
        eq(64L, partOut.moved, "partial extract reports only slot 0 (no dupe)");
        check(chest.slots[0] == ObfStack.NONE, "slot 0 drained");
        eq(30, chest.slots[1].count, "slot 1 intact after setItem failure (no dupe)");

        // 5. In-place copyStackWithCount (updated == cur) rolls back count if setItem throws.
        final ObfItem stone = new ObfItem("minecraft:stone", 64);
        final ObfStack shared = new ObfStack(stone, 10);
        ContainerOps inPlaceOps = new ContainerOps() {
            @Override public boolean isProxy(Object o) { return false; }
            @Override public Object resolveContainer(Object l, int x, int y, int z) { return null; }
            @Override public boolean isSided(Object c) { return false; }
            @Override public int getContainerSize(Object c) { return 1; }
            @Override public int[] getSlotsForFace(Object c, int f) { return null; }
            @Override public Object getItem(Object c, int s) { return shared; }
            @Override public void setItem(Object c, int s, Object st) { throw new IllegalStateException("boom"); }
            @Override public int getMaxStackSize(Object c) { return 64; }
            @Override public boolean canPlaceItem(Object c, int s, Object st) { return true; }
            @Override public boolean canPlaceItemThroughFace(Object c, int s, Object st, int f) { return true; }
            @Override public boolean canTakeItemThroughFace(Object c, int s, Object st, int f) { return true; }
            @Override public void setChanged(Object c) {}
            @Override public boolean isStackEmpty(Object s) { return s == null || ((ObfStack) s).count <= 0; }
            @Override public int getStackCount(Object s) { return s == null ? 0 : ((ObfStack) s).count; }
            @Override public int getStackMaxSize(Object s) { return 64; }
            @Override public Object copyStackWithCount(Object s, int n) {
                ObfStack os = (ObfStack) s;
                os.count = n;
                return os;
            }
            @Override public String getStackItemId(Object s) { return s == null ? null : ((ObfStack) s).item.id; }
            @Override public Object emptyStack() { return ObfStack.NONE; }
            @Override public Object createStack(String id, int n, int m, byte[] p) { return new ObfStack(stone, n); }
        };
        VanillaPortBusBridge ipBridge = newObfBridge(inPlaceOps);
        Object ipChest = new Object();
        TransferResult ipIn = ipBridge.insertItem(ipChest, VanillaPortBusBridge.FACE_UP, "minecraft:stone", 0, 5L, false, true);
        eq(0L, ipIn.moved, "in-place failed merge moved == 0");
        eq(10, shared.count, "in-place failed merge rolled back count to 10");
        TransferResult ipOut = ipBridge.extractItem(ipChest, VanillaPortBusBridge.FACE_DOWN, "minecraft:stone", 0, 4L, false, true);
        eq(0L, ipOut.moved, "in-place failed shrink moved == 0");
        eq(10, shared.count, "in-place failed shrink rolled back count to 10");

        // 6. Real !exactMeta extract skips stack whose metadata fails to intern (full bridge).
        ComponentInternBridge fullCib = new ComponentInternBridge(0, 0L);
        VanillaPortBusBridge fullBridge = newMockBridge(mockOps, fullCib, new HostDiagRing());
        SimpleMockContainer metaChest = new SimpleMockContainer(1);
        metaChest.putRaw(0, new MockStack("minecraft:paper", 3, 64, makePatch("Uninternable", 9)));
        TransferResult skipRes = fullBridge.extractItem(metaChest, VanillaPortBusBridge.FACE_DOWN, "minecraft:paper", 0, 3L, false, false);
        eq(0L, skipRes.moved, "un-internable stack skipped on real !exactMeta extract");
        eq(3, metaChest.get(0).count, "un-internable stack remains intact in chest");

        testReflectiveReadFailurePropagation();
        testSetItemFailureReconciliationAndResync();
    }

    public static final class FaultyObfStack {
        public static final FaultyObfStack NONE = new FaultyObfStack(null, 0);
        final ObfItem item;
        int count;
        boolean throwEmpty;
        boolean throwCount;
        int emptyCalls;
        int countCalls;
        int throwEmptyOnCall;
        int throwCountOnCall;
        public FaultyObfStack(ObfItem item, int count) { this.item = item; this.count = count; }
        public boolean mEmpty() {
            emptyCalls++;
            if (throwEmpty || (throwEmptyOnCall > 0 && emptyCalls == throwEmptyOnCall)) {
                throw new RuntimeException("simulated isEmpty failure");
            }
            return item == null || count <= 0;
        }
        public int mCnt() {
            countCalls++;
            if (throwCount || (throwCountOnCall > 0 && countCalls == throwCountOnCall)) {
                throw new RuntimeException("simulated getCount failure");
            }
            return count;
        }
        public void mSetCnt(int c) { this.count = c; }
        public FaultyObfStack mCopy() { return new FaultyObfStack(item, count); }
        public int mMax() { return item != null ? item.maxStack : 64; }
        public ObfItem mItem() { return item; }
    }

    public static final class FaultyObfCont {
        final FaultyObfStack[] slots;
        int failGetSlot = -1;
        int failGetOnCall;
        int getCalls;
        int setCalls;
        FaultyObfCont(int n) {
            slots = new FaultyObfStack[n];
            Arrays.fill(slots, FaultyObfStack.NONE);
        }
        public int mSz() { return slots.length; }
        public FaultyObfStack mGet(int s) {
            if (s == failGetSlot) {
                getCalls++;
                if (failGetOnCall == 0 || getCalls == failGetOnCall) {
                    throw new RuntimeException("simulated getItem failure on slot " + s);
                }
            }
            return slots[s];
        }
        public void mSet(int s, FaultyObfStack st) {
            setCalls++;
            slots[s] = st != null ? st : FaultyObfStack.NONE;
        }
        public int mMax() { return 64; }
        public boolean mCanPlace(int s, FaultyObfStack st) { return true; }
        public void mChanged() {}
    }

    private static void testReflectiveReadFailurePropagation() throws Throwable {
        // 1. Unbound getItem and getStackCount throw IllegalStateException; null stack remains empty/0.
        ReflectiveContainerOps unbound = VanillaPortBusBridge.bindReflective(
            HostAbi.MC_26_1_2, SymbolTable.identity(HostAbi.MC_26_1_2),
            VanillaPortBusBridgeTest.class.getClassLoader(), null, new HostDiagRing());
        boolean threwGet = false;
        try { unbound.getItem(new Object(), 0); } catch (IllegalStateException e) { threwGet = true; }
        check(threwGet, "unbound ReflectiveContainerOps.getItem throws IllegalStateException");
        boolean threwCnt = false;
        try { unbound.getStackCount(new Object()); } catch (IllegalStateException e) { threwCnt = true; }
        check(threwCnt, "unbound ReflectiveContainerOps.getStackCount throws IllegalStateException");
        boolean threwEmpty = false;
        try { unbound.isStackEmpty(new Object()); } catch (IllegalStateException e) { threwEmpty = true; }
        check(threwEmpty, "unbound ReflectiveContainerOps.isStackEmpty(nonNull) throws IllegalStateException");
        check(unbound.isStackEmpty(null), "isStackEmpty(null) returns true");
        eq(0, unbound.getStackCount(null), "getStackCount(null) returns 0");

        List<RawSym> syms = new ArrayList<RawSym>();
        addClass(syms, "net/minecraft/world/Container", FaultyObfCont.class);
        addClass(syms, "net/minecraft/world/item/ItemStack", FaultyObfStack.class);
        addClass(syms, "net/minecraft/world/item/Item", ObfItem.class);
        addMethod(syms, "net/minecraft/world/Container", "getContainerSize", "()I", "mSz", "()I");
        addMethod(syms, "net/minecraft/world/Container", "getItem", "(I)Lnet/minecraft/world/item/ItemStack;", "mGet", "(I)" + desc(FaultyObfStack.class));
        addMethod(syms, "net/minecraft/world/Container", "setItem", "(ILnet/minecraft/world/item/ItemStack;)V", "mSet", "(I" + desc(FaultyObfStack.class) + ")V");
        addMethod(syms, "net/minecraft/world/Container", "getMaxStackSize", "()I", "mMax", "()I");
        addMethod(syms, "net/minecraft/world/Container", "canPlaceItem", "(ILnet/minecraft/world/item/ItemStack;)Z", "mCanPlace", "(I" + desc(FaultyObfStack.class) + ")Z");
        addMethod(syms, "net/minecraft/world/Container", "setChanged", "()V", "mChanged", "()V");
        addField(syms, "net/minecraft/world/item/ItemStack", "EMPTY", "NONE", desc(FaultyObfStack.class));
        addMethod(syms, "net/minecraft/world/item/ItemStack", "isEmpty", "()Z", "mEmpty", "()Z");
        addMethod(syms, "net/minecraft/world/item/ItemStack", "getCount", "()I", "mCnt", "()I");
        addMethod(syms, "net/minecraft/world/item/ItemStack", "setCount", "(I)V", "mSetCnt", "(I)V");
        addMethod(syms, "net/minecraft/world/item/ItemStack", "copy", "()Lnet/minecraft/world/item/ItemStack;", "mCopy", "()" + desc(FaultyObfStack.class));
        addMethod(syms, "net/minecraft/world/item/ItemStack", "getMaxStackSize", "()I", "mMax", "()I");
        addMethod(syms, "net/minecraft/world/item/ItemStack", "getItem", "()Lnet/minecraft/world/item/Item;", "mItem", "()" + desc(ObfItem.class));

        final ObfItem iron = new ObfItem("minecraft:iron_ingot", 64);
        final ObfItem diamond = new ObfItem("minecraft:diamond", 64);
        ItemResolver res = new ItemResolver() {
            @Override public String getItemId(Object item) { return ((ObfItem) item).id; }
            @Override public Object resolveItem(String id) {
                if ("minecraft:iron_ingot".equals(id)) return iron;
                if ("minecraft:diamond".equals(id)) return diamond;
                return null;
            }
        };
        VanillaPortBusBridge bridge = VanillaPortBusBridge.createReflective(
            HostAbi.MC_1_21_1, buildSymbolTable(HostAbi.MC_1_21_1, syms),
            VanillaPortBusBridgeTest.class.getClassLoader(), res, null, PLAIN_STACK_SERIALIZER, new HostDiagRing());

        // 2. getItem throwing during empty-slot pass (2nd call on slot 0) never overwrites occupied diamonds.
        FaultyObfCont cGet = new FaultyObfCont(2);
        cGet.slots[0] = new FaultyObfStack(diamond, 32);
        cGet.failGetSlot = 0;
        cGet.failGetOnCall = 2; // Pass 0 sees diamond, Pass 1 throws.
        TransferResult rGet = bridge.insertItem(cGet, VanillaPortBusBridge.FACE_UP, "minecraft:iron_ingot", 0, 8L, false, true);
        eq(0L, rGet.moved, "getItem throw in Pass 1 aborts insert with moved == 0");
        eq(RejectReason.CONTAINER_ERROR, rGet.rejectReason, "getItem throw returns CONTAINER_ERROR");
        eq(0, cGet.setCalls, "getItem throw performs 0 setItem writes");
        check(cGet.slots[0].item == diamond && cGet.slots[0].count == 32, "occupied diamond slot preserved");

        // 3. isEmpty throwing during Pass 1 never treats an occupied slot as empty.
        FaultyObfCont cEmpty = new FaultyObfCont(1);
        FaultyObfStack dEmpty = new FaultyObfStack(diamond, 16);
        dEmpty.throwEmptyOnCall = 2; // Pass 0 ok, Pass 1 throws.
        cEmpty.slots[0] = dEmpty;
        TransferResult rEmpty = bridge.insertItem(cEmpty, VanillaPortBusBridge.FACE_UP, "minecraft:iron_ingot", 0, 4L, false, true);
        eq(0L, rEmpty.moved, "isEmpty throw aborts insert with moved == 0");
        eq(RejectReason.CONTAINER_ERROR, rEmpty.rejectReason, "isEmpty throw returns CONTAINER_ERROR");
        eq(0, cEmpty.setCalls, "isEmpty throw performs 0 setItem writes");
        check(cEmpty.slots[0] == dEmpty && dEmpty.count == 16, "occupied slot preserved when isEmpty throws");

        // 4. getCount throwing propagates in isStackEmpty (after mEmpty returns false) and in merge/extract.
        FaultyObfCont cCnt = new FaultyObfCont(1);
        FaultyObfStack iCnt = new FaultyObfStack(iron, 10);
        iCnt.throwCount = true;
        cCnt.slots[0] = iCnt;
        TransferResult rCntIn = bridge.insertItem(cCnt, VanillaPortBusBridge.FACE_UP, "minecraft:iron_ingot", 0, 5L, false, true);
        eq(0L, rCntIn.moved, "getCount throw aborts insert");
        eq(RejectReason.CONTAINER_ERROR, rCntIn.rejectReason, "getCount throw insert returns CONTAINER_ERROR");
        eq(0, cCnt.setCalls, "getCount throw performs 0 setItem writes");
        TransferResult rCntOut = bridge.extractItem(cCnt, VanillaPortBusBridge.FACE_DOWN, "minecraft:iron_ingot", 0, 5L, false, true);
        eq(0L, rCntOut.moved, "getCount throw aborts extract");
        eq(RejectReason.CONTAINER_ERROR, rCntOut.rejectReason, "getCount throw extract returns CONTAINER_ERROR");
        eq(10, iCnt.count, "occupied slot count unchanged when getCount throws");
    }

    private static final class ReconcileOps implements ContainerOps {
        final ObfStack[] slots;
        int getCalls;
        int setCalls;
        boolean inPlaceCopy;
        boolean throwOnGet;
        int throwOnGetSlot = -1;
        int throwOnGetAfterSet = -1;
        int failSetSlot = -1;
        boolean sided;
        int[][] faceSlots;
        boolean pendingLootTable;
        boolean storeBeforeThrow;
        boolean throwOnceOnSet;
        boolean restoreReturnsNull;
        boolean restoreReturnsDetached;
        boolean restoreThrows;
        ObfStack replaceOnThrow;
        final ObfItem iron = new ObfItem("minecraft:iron_ingot", 64);

        ReconcileOps(int n) {
            this.slots = new ObfStack[n];
            Arrays.fill(this.slots, ObfStack.NONE);
        }

        @Override public boolean isProxy(Object o) { return false; }
        @Override public Object resolveContainer(Object l, int x, int y, int z) { return null; }
        @Override public boolean isSided(Object c) { return sided; }
        @Override public int getContainerSize(Object c) { return slots.length; }
        @Override public int[] getSlotsForFace(Object c, int f) {
            if (!sided || faceSlots == null || f < 0 || f >= faceSlots.length) {
                return null;
            }
            return faceSlots[f];
        }
        @Override public boolean hasPendingLootTable(Object c) { return pendingLootTable; }
        @Override public Object getItem(Object c, int s) {
            getCalls++;
            if (throwOnGet || s == throwOnGetSlot || (throwOnGetAfterSet >= 0 && setCalls >= throwOnGetAfterSet)) {
                throw new IllegalStateException("simulated getItem failure");
            }
            return slots[s];
        }
        @Override public void setItem(Object c, int s, Object st) {
            setCalls++;
            if (s == failSetSlot) {
                if (throwOnceOnSet) {
                    failSetSlot = -1;
                }
                if (replaceOnThrow != null) {
                    slots[s] = replaceOnThrow;
                } else if (storeBeforeThrow) {
                    slots[s] = st != null ? (ObfStack) st : ObfStack.NONE;
                }
                throw new IllegalStateException("simulated setItem failure on slot " + s);
            }
            slots[s] = st != null ? (ObfStack) st : ObfStack.NONE;
        }
        @Override public int getMaxStackSize(Object c) { return 64; }
        @Override public boolean canPlaceItem(Object c, int s, Object st) { return true; }
        @Override public boolean canPlaceItemThroughFace(Object c, int s, Object st, int f) { return true; }
        @Override public boolean canTakeItemThroughFace(Object c, int s, Object st, int f) { return true; }
        @Override public void setChanged(Object c) {}
        @Override public boolean isStackEmpty(Object s) { return s == null || ((ObfStack) s).mEmpty(); }
        @Override public int getStackCount(Object s) { return s == null ? 0 : ((ObfStack) s).count; }
        @Override public int getStackMaxSize(Object s) { return 64; }
        @Override public Object copyStackWithCount(Object s, int n) {
            ObfStack os = (ObfStack) s;
            if (inPlaceCopy) {
                if (setCalls > 0) {
                    if (restoreThrows) {
                        throw new IllegalStateException("simulated restore failure");
                    }
                    if (restoreReturnsNull) {
                        return null;
                    }
                    if (restoreReturnsDetached) {
                        return new ObfStack(os.item, n, os.patch);
                    }
                }
                os.count = n;
                return os;
            }
            return new ObfStack(os.item, n, os.patch);
        }
        @Override public String getStackItemId(Object s) { return s == null || ((ObfStack) s).item == null ? null : ((ObfStack) s).item.id; }
        @Override public Object emptyStack() { return ObfStack.NONE; }
        @Override public Object createStack(String id, int n, int m, byte[] p) { return new ObfStack(iron, n, p); }
    }

    private static void testSetItemFailureReconciliationAndResync() {
        Object chest = new Object();

        // 1. Insert Pass 1 (empty slot): stores stack then throws -> accounts for 64, stops before slot 1.
        ReconcileOps o1 = new ReconcileOps(2);
        o1.failSetSlot = 0;
        o1.storeBeforeThrow = true;
        VanillaPortBusBridge b1 = newObfBridge(o1);
        TransferResult r1 = b1.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:iron_ingot", 0, 100L, false, true);
        eq(64L, r1.moved, "Pass 1 store-then-throw accounts for committed 64");
        eq(64, o1.slots[0].count, "slot 0 holds 64");
        check(o1.slots[1].mEmpty(), "slot 1 untouched after Pass 1 throw");
        check(!r1.indeterminate && !b1.needsResync(chest), "verified commit is not indeterminate");
        check(b1.errorCount() > 0L, "store-then-throw recorded error");

        // 2. Insert Pass 0 (merge): stores detached copy then throws -> accounts for 10, skips Pass 1.
        ReconcileOps o2 = new ReconcileOps(2);
        o2.slots[0] = new ObfStack(o2.iron, 10);
        o2.failSetSlot = 0;
        o2.storeBeforeThrow = true;
        VanillaPortBusBridge b2 = newObfBridge(o2);
        TransferResult r2 = b2.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:iron_ingot", 0, 50L, false, true);
        eq(50L, r2.moved, "Pass 0 store-then-throw accounts for committed 50");
        eq(60, o2.slots[0].count, "slot 0 holds 60");
        check(o2.slots[1].mEmpty(), "Pass 1 skipped after Pass 0 throw");
        check(!r2.indeterminate && !b2.needsResync(chest), "Pass 0 verified commit is not indeterminate");

        // 3. Extract partial shrink & full clear: store-then-throw accounts for removed count and stops.
        ReconcileOps o3 = new ReconcileOps(2);
        o3.slots[0] = new ObfStack(o3.iron, 20);
        o3.slots[1] = new ObfStack(o3.iron, 20);
        o3.failSetSlot = 0;
        o3.storeBeforeThrow = true;
        VanillaPortBusBridge b3 = newObfBridge(o3);
        TransferResult r3p = b3.extractItem(chest, VanillaPortBusBridge.FACE_DOWN, "minecraft:iron_ingot", 0, 5L, false, true);
        eq(5L, r3p.moved, "partial extract store-then-throw accounts for 5");
        eq(15, o3.slots[0].count, "slot 0 now 15");
        check(!r3p.indeterminate, "partial extract verified commit not indeterminate");
        TransferResult r3f = b3.extractItem(chest, VanillaPortBusBridge.FACE_DOWN, "minecraft:iron_ingot", 0, 30L, false, true);
        eq(15L, r3f.moved, "full-slot clear store-then-throw accounts for 15");
        check(o3.slots[0].mEmpty(), "slot 0 cleared");
        eq(20, o3.slots[1].count, "slot 1 untouched after slot 0 clear-then-throw");
        check(!r3f.indeterminate, "full-slot clear verified commit not indeterminate");

        // 4. In-place live stack where restore returns null, throws, or returns detached (while setItem throws) -> indeterminate.
        for (int mode = 0; mode < 3; mode++) {
            ReconcileOps oi = new ReconcileOps(1);
            oi.slots[0] = new ObfStack(oi.iron, 10);
            oi.inPlaceCopy = true;
            oi.failSetSlot = 0;
            if (mode == 0) oi.restoreReturnsNull = true;
            if (mode == 1) oi.restoreThrows = true;
            if (mode == 2) oi.restoreReturnsDetached = true;
            HostDiagRing diag = new HostDiagRing();
            VanillaPortBusBridge bi = newObfBridge(oi, diag);
            TransferResult ri = bi.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:iron_ingot", 0, 5L, false, true);
            eq(0L, ri.moved, "in-place failed restore mode=" + mode + " moved == 0");
            eq(RejectReason.CONTAINER_ERROR, ri.rejectReason, "in-place failed restore mode=" + mode + " CONTAINER_ERROR");
            check(ri.indeterminate && bi.needsResync(chest), "in-place failed restore mode=" + mode + " flags indeterminate");
            check(bi.indeterminateCount() == 1L, "indeterminateCount incremented for mode=" + mode);
            check(diag.toJson().contains(VanillaPortBusBridge.DIAG_INDETERMINATE_STATE), "DIAG_INDETERMINATE_STATE emitted");
            int getsBefore = oi.getCalls;
            int setsBefore = oi.setCalls;
            TransferResult blocked = bi.extractItem(chest, VanillaPortBusBridge.FACE_DOWN, "minecraft:iron_ingot", 0, 1L, false, true);
            check(blocked.moved == 0L && blocked.indeterminate && blocked.rejectReason == RejectReason.CONTAINER_ERROR,
                "subsequent transfer blocked while pending resync mode=" + mode);
            eq(getsBefore, oi.getCalls, "blocked transfer performs 0 getItem calls");
            eq(setsBefore, oi.setCalls, "blocked transfer performs 0 setItem calls");
            check(bi.clearResync(chest) && !bi.clearResync(chest), "clearResync clears once");
        }

        // 5. In-place live stack where restore returns detached and transient setItem succeeds -> verified rollback.
        ReconcileOps od = new ReconcileOps(1);
        od.slots[0] = new ObfStack(od.iron, 10);
        od.inPlaceCopy = true;
        od.failSetSlot = 0;
        od.throwOnceOnSet = true;
        od.restoreReturnsDetached = true;
        VanillaPortBusBridge bd = newObfBridge(od);
        TransferResult rd = bd.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:iron_ingot", 0, 5L, false, true);
        eq(0L, rd.moved, "detached restore with succeeding setItem moved == 0");
        check(!rd.indeterminate && !bd.needsResync(chest), "verified detached rollback is not indeterminate");
        eq(10, od.slots[0].count, "slot restored to 10 via detached copy");

        // 6. Callback replaces slot during in-place throw with unrelated item -> indeterminate (does not clobber).
        ReconcileOps oc = new ReconcileOps(1);
        oc.slots[0] = new ObfStack(oc.iron, 10);
        oc.inPlaceCopy = true;
        oc.failSetSlot = 0;
        ObfStack swapped = new ObfStack(new ObfItem("minecraft:diamond", 64), 3);
        oc.replaceOnThrow = swapped;
        VanillaPortBusBridge bc = newObfBridge(oc);
        TransferResult rc = bc.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:iron_ingot", 0, 5L, false, true);
        eq(0L, rc.moved, "callback slot swap on throw moved == 0");
        check(rc.indeterminate && bc.needsResync(chest), "callback slot swap on throw marks indeterminate");
        check(oc.slots[0] == swapped, "unrelated replacement stack preserved");

        // 7. Re-read failure after setItem throw -> indeterminate; pollEndpoint resync clears only once readable.
        ReconcileOps or = new ReconcileOps(1);
        or.failSetSlot = 0;
        or.throwOnGetAfterSet = 1;
        VanillaPortBusBridge br = newObfBridge(or);
        EndpointKey ep = new EndpointKey(0, 1, 2, 3, VanillaPortBusBridge.FACE_UP);
        br.pollEndpoint(ep, chest);
        TransferResult rr = br.insertItem(ep, chest, "minecraft:iron_ingot", 0, 4L, false, true);
        check(rr.indeterminate && br.needsResync(chest), "re-read failure marks indeterminate");
        InventoryDelta failDelta = br.pollEndpoint(ep, chest);
        check(failDelta == null, "pollEndpoint while unreadable emits no REMOVED delta");
        check(br.isTracked(ep), "endpoint remains tracked during unreadable poll");
        check(br.needsResync(chest), "pollEndpoint while still unreadable keeps needsResync true");
        or.throwOnGetAfterSet = -1;
        or.failSetSlot = -1;
        or.slots[0] = new ObfStack(or.iron, 4);
        InventoryDelta resyncDelta = br.pollEndpoint(ep, chest);
        check(resyncDelta != null && resyncDelta.kind == InventoryDelta.Kind.MODIFIED && !br.needsResync(chest),
            "successful pollEndpoint resyncs with MODIFIED and clears needsResync");
        TransferResult afterResync = br.insertItem(chest, VanillaPortBusBridge.FACE_UP, "minecraft:iron_ingot", 0, 2L, false, true);
        eq(2L, afterResync.moved, "transfers resume after resync");
        eq(6, or.slots[0].count, "slot now 6 after resumed transfer");

        // 8. Transient getItem throw on a populated chest preserves baseline (no REMOVED or ADDED).
        final ReconcileOps ot = new ReconcileOps(2);
        ot.slots[0] = new ObfStack(ot.iron, 12);
        final VanillaPortBusBridge bt = newObfBridge(ot);
        final List<InventoryDelta> observed = new ArrayList<InventoryDelta>();
        bt.setDeltaListener(new DeltaListener() {
            @Override
            public void onInventoryDelta(InventoryDelta delta) {
                observed.add(delta);
            }
        });
        EndpointKey epT = new EndpointKey(0, 4, 5, 6, VanillaPortBusBridge.FACE_UP);
        InventoryDelta initT = bt.pollEndpoint(epT, chest);
        check(initT != null && initT.kind == InventoryDelta.Kind.ADDED, "initial populated poll emits ADDED");
        long fpT = bt.endpointFingerprint(epT);
        long genT = bt.endpointGeneration(epT);
        ot.throwOnGet = true;
        check(!bt.querySummary(chest, VanillaPortBusBridge.FACE_UP).present, "querySummary reports absent on throw");
        check(bt.pollEndpoint(epT, chest) == null, "transient getItem throw emits no REMOVED delta");
        check(bt.isTracked(epT), "populated endpoint stays tracked after transient getItem throw");
        eq(genT, bt.endpointGeneration(epT), "generation unchanged after transient getItem throw");
        eq(fpT, bt.endpointFingerprint(epT), "fingerprint unchanged after transient getItem throw");
        check(!bt.refreshTrackedBaseline(epT, chest), "refreshTrackedBaseline skips baseline removal on throw");
        check(bt.isTracked(epT), "populated endpoint stays tracked after failed refreshTrackedBaseline");
        List<InventoryDelta> bulkThrow = bt.pollAllTracked(new ContainerResolver() {
            @Override
            public Object resolve(EndpointKey k) {
                throw new IllegalStateException("simulated resolver failure");
            }
        });
        eq(0, bulkThrow.size(), "pollAllTracked resolver throw emits no REMOVED delta");
        check(bt.isTracked(epT), "endpoint stays tracked after resolver throw");
        ot.throwOnGet = false;
        check(bt.pollEndpoint(epT, chest) == null, "recovery poll with unchanged contents emits no ADDED/MODIFIED");
        eq(genT, bt.endpointGeneration(epT), "generation unchanged on recovery poll");
        eq(1, observed.size(), "listener saw only initial ADDED across transient throw");
        InventoryDelta remT = bt.pollEndpoint(epT, null);
        check(remT != null && remT.kind == InventoryDelta.Kind.REMOVED, "confirmed null container emits REMOVED");
        check(!bt.isTracked(epT), "confirmed null container untracks endpoint");
        eq(2, observed.size(), "listener saw ADDED then REMOVED only");

        // 9. Sided furnace: indeterminate write on UP slot 0 is not cleared by polling NORTH/DOWN or loot skip.
        ReconcileOps of = new ReconcileOps(3);
        of.sided = true;
        of.faceSlots = new int[6][];
        of.faceSlots[VanillaPortBusBridge.FACE_DOWN] = new int[] { 2 };
        of.faceSlots[VanillaPortBusBridge.FACE_UP] = new int[] { 0 };
        of.faceSlots[VanillaPortBusBridge.FACE_NORTH] = new int[] { 1 };
        of.faceSlots[VanillaPortBusBridge.FACE_SOUTH] = new int[] { 1 };
        of.faceSlots[VanillaPortBusBridge.FACE_WEST] = new int[] { 1 };
        of.faceSlots[VanillaPortBusBridge.FACE_EAST] = new int[] { 1 };
        Object furnace = new Object();
        of.failSetSlot = 0;
        of.throwOnGetAfterSet = 1;
        VanillaPortBusBridge bf = newObfBridge(of);
        EndpointKey fUp = new EndpointKey(0, 7, 8, 9, VanillaPortBusBridge.FACE_UP);
        EndpointKey fNorth = new EndpointKey(0, 7, 8, 9, VanillaPortBusBridge.FACE_NORTH);
        EndpointKey fDown = new EndpointKey(0, 7, 8, 9, VanillaPortBusBridge.FACE_DOWN);
        check(bf.pollEndpoint(fUp, furnace) != null, "furnace UP initial ADDED");
        check(bf.pollEndpoint(fNorth, furnace) != null, "furnace NORTH initial ADDED");
        check(bf.pollEndpoint(fDown, furnace) != null, "furnace DOWN initial ADDED");
        TransferResult fFail = bf.insertItem(fUp, furnace, "minecraft:iron_ingot", 0, 3L, false, true);
        check(fFail.indeterminate && bf.needsResync(furnace), "furnace slot 0 write failure marks indeterminate");
        // Allow reading fuel slot 1 and output slot 2 while slot 0 remains unreadable.
        of.throwOnGetAfterSet = -1;
        of.throwOnGetSlot = 0;
        of.failSetSlot = -1;
        of.slots[1] = new ObfStack(of.iron, 2);
        InventoryDelta northDelta = bf.pollEndpoint(fNorth, furnace);
        check(northDelta != null && northDelta.kind == InventoryDelta.Kind.MODIFIED, "NORTH still sees fuel update");
        check(bf.needsResync(furnace), "polling NORTH (slot 1) must NOT clear indeterminate slot 0");
        of.slots[1] = new ObfStack(of.iron, 5);
        check(bf.refreshTrackedBaseline(fNorth, furnace), "refreshTrackedBaseline on NORTH refreshes slot 1");
        check(bf.needsResync(furnace), "refreshTrackedBaseline on NORTH must NOT clear indeterminate slot 0");
        check(bf.pollEndpoint(fDown, furnace) == null, "DOWN unchanged");
        check(bf.needsResync(furnace), "polling DOWN (slot 2) must NOT clear indeterminate slot 0");
        TransferResult blockedNorth = bf.insertItem(furnace, VanillaPortBusBridge.FACE_NORTH, "minecraft:iron_ingot", 0, 1L, false, true);
        check(blockedNorth.indeterminate && blockedNorth.moved == 0L, "NORTH transfer stays paused while slot 0 indeterminate");
        TransferResult blockedUp = bf.insertItem(furnace, VanillaPortBusBridge.FACE_UP, "minecraft:iron_ingot", 0, 1L, false, true);
        check(blockedUp.indeterminate && blockedUp.moved == 0L, "UP transfer stays paused while slot 0 indeterminate");
        check(bf.pollEndpoint(fUp, furnace) == null, "polling unreadable UP returns null without REMOVED");
        check(bf.isTracked(fUp) && bf.needsResync(furnace), "UP stays tracked and indeterminate while slot 0 throws");
        // Pending loot table skips slot reads, so it must not clear indeterminate state either.
        of.throwOnGetSlot = -1;
        of.pendingLootTable = true;
        check(bf.pollEndpoint(fUp, furnace) == null, "pending loot UP poll leaves baseline unchanged");
        check(bf.needsResync(furnace), "pending loot UP poll must NOT clear indeterminate slot 0");
        of.pendingLootTable = false;
        of.slots[0] = new ObfStack(of.iron, 3);
        InventoryDelta upRecovered = bf.pollEndpoint(fUp, furnace);
        check(upRecovered != null && upRecovered.kind == InventoryDelta.Kind.MODIFIED, "readable UP poll emits MODIFIED");
        check(!bf.needsResync(furnace), "readable UP poll covering slot 0 clears needsResync");
        TransferResult resumed = bf.insertItem(furnace, VanillaPortBusBridge.FACE_NORTH, "minecraft:iron_ingot", 0, 1L, false, true);
        eq(1L, resumed.moved, "NORTH transfer resumes after slot 0 resync");
        eq(6, of.slots[1].count, "fuel slot now 6 after resumed transfer");
    }

    private static void testOmittedSerializerSkipsUnreadableStacks() {
        MockOps ops = new MockOps();
        VanillaPortBusBridge noSer = new VanillaPortBusBridge(ops);
        byte[] namedPatch = makePatch("Secret Note", 7);

        SimpleMockContainer oneSlot = new SimpleMockContainer(1);
        MockStack named = new MockStack("minecraft:paper", 2, 64, namedPatch);
        oneSlot.putRaw(0, named);

        // Exact plain extract leaves named paper untouched when metadata cannot be inspected.
        TransferResult extExact = noSer.extractItem(
            oneSlot, VanillaPortBusBridge.FACE_DOWN, "minecraft:paper", 0, 1L, false, true);
        eq(0L, extExact.moved, "no-serializer exact plain extract skips named paper");
        eq(RejectReason.NOT_FOUND, extExact.rejectReason, "no-serializer exact plain extract reports NOT_FOUND");
        check(oneSlot.get(0) == named && oneSlot.get(0).count == 2, "named paper instance and count untouched");
        eq(0, oneSlot.changedCalls, "no-serializer exact extract does not mark container changed");

        // Simulated and fuzzy extracts also skip unreadable stacks.
        eq(0L, noSer.extractItem(oneSlot, VanillaPortBusBridge.FACE_DOWN, "minecraft:paper", 0, 1L, true, true).moved,
            "no-serializer sim exact extract skips unreadable stack");
        eq(0L, noSer.extractItem(oneSlot, VanillaPortBusBridge.FACE_DOWN, "minecraft:paper", 0, 1L, false, false).moved,
            "no-serializer real fuzzy extract skips unreadable stack");
        eq(0L, noSer.extractItem(oneSlot, VanillaPortBusBridge.FACE_DOWN, "minecraft:paper", 0, 1L, true, false).moved,
            "no-serializer sim fuzzy extract skips unreadable stack");

        // Even a physically plain stack cannot be extracted without proof of empty components.
        SimpleMockContainer plainChest = new SimpleMockContainer(1);
        plainChest.putRaw(0, new MockStack("minecraft:paper", 3, 64, null));
        eq(0L, noSer.extractItem(plainChest, VanillaPortBusBridge.FACE_DOWN, "minecraft:paper", 0, 1L, false, true).moved,
            "no-serializer skips unverified stack on exact extract");
        eq(3, plainChest.get(0).count, "unverified stack remains intact");

        // Merging into existing stacks is skipped; inserting into an empty slot still works.
        TransferResult mergeBlocked = noSer.insertItem(
            oneSlot, VanillaPortBusBridge.FACE_UP, "minecraft:paper", 0, 1L, false, true);
        eq(0L, mergeBlocked.moved, "no-serializer does not merge into unreadable stack");
        eq(RejectReason.FULL, mergeBlocked.rejectReason, "no-serializer merge skip reports FULL");
        eq(2, oneSlot.get(0).count, "named paper count unchanged after skipped merge");
        eq(0L, noSer.insertItem(oneSlot, VanillaPortBusBridge.FACE_UP, "minecraft:paper", 0, 1L, false, false).moved,
            "no-serializer fuzzy insert does not merge into unreadable stack");
        eq(0L, noSer.insertItem(oneSlot, VanillaPortBusBridge.FACE_UP, "minecraft:paper", 0, 1L, true, true).moved,
            "no-serializer sim insert does not merge into unreadable stack");

        SimpleMockContainer twoSlot = new SimpleMockContainer(2);
        twoSlot.putRaw(0, named);
        TransferResult toEmpty = noSer.insertItem(
            twoSlot, VanillaPortBusBridge.FACE_UP, "minecraft:paper", 0, 3L, false, true);
        eq(3L, toEmpty.moved, "no-serializer inserts plain stack into empty slot");
        check(twoSlot.get(0) == named && twoSlot.get(0).count == 2, "slot 0 named paper untouched");
        check(twoSlot.get(1) != null && twoSlot.get(1).count == 3 && twoSlot.get(1).mcp1 == null,
            "slot 1 receives 3 plain paper");

        ContainerSummary sum = noSer.querySummary(oneSlot, VanillaPortBusBridge.FACE_UP);
        eq(ComponentInternBridge.META_ID_INVALID, sum.slots().get(0).metaId,
            "querySummary reports META_ID_INVALID when serializer is omitted");
        eq(0L, sum.countMatching("minecraft:paper", 0, true),
            "querySummary exact plain count excludes unreadable stack");
        eq(2L, sum.countMatching("minecraft:paper", 0, false),
            "querySummary fuzzy count still reports total items");
    }

    private static void testTrackedAndTemporaryMetaRefsBalanced() {
        final MockOps ops = new MockOps();
        byte[] patchA = makePatch("Alpha", 1);
        byte[] patchB = makePatch("Beta", 2);

        // One-entry table: polling twice pins once, and clearDimension allows patchB to replace patchA.
        ComponentInternBridge one = new ComponentInternBridge(1, 4096L);
        VanillaPortBusBridge bridge = new VanillaPortBusBridge(ops, one, ops.serializer(), new HostDiagRing(), 1);
        SimpleMockContainer chest = new SimpleMockContainer(2);
        chest.putRaw(0, new MockStack("minecraft:paper", 1, 64, patchA));
        EndpointKey k0 = new EndpointKey(7, 1, 64, 2, VanillaPortBusBridge.FACE_UP);

        InventoryDelta d1 = bridge.pollEndpoint(k0, chest);
        check(d1 != null && d1.kind == InventoryDelta.Kind.ADDED, "initial poll emits ADDED");
        int metaA = d1.summary.slots().get(0).metaId;
        check(metaA != ComponentInternBridge.META_ID_EMPTY && metaA != ComponentInternBridge.META_ID_INVALID,
            "patchA interned");
        eq(1, one.refCount(metaA), "first poll retains patchA once");
        check(bridge.pollEndpoint(k0, chest) == null, "second unchanged poll returns null");
        eq(1, one.refCount(metaA), "second unchanged poll keeps refCount at 1");

        // Overflowing tracked cap releases temporary retain on the skipped endpoint.
        SimpleMockContainer other = new SimpleMockContainer(1);
        other.putRaw(0, new MockStack("minecraft:paper", 1, 64, patchA));
        EndpointKey kOverflow = new EndpointKey(7, 9, 64, 9, VanillaPortBusBridge.FACE_UP);
        check(bridge.pollEndpoint(kOverflow, other) == null, "overflow endpoint rejected");
        eq(1, one.refCount(metaA), "overflow poll balances temporary retain");

        eq(1, bridge.clearDimension(7), "clearDimension removes tracked endpoint");
        eq(0, one.refCount(metaA), "clearDimension releases patchA reference");
        eq(0, one.pinnedCount(), "zero pinned entries after clearDimension");

        int metaB = one.internCanonical(patchB);
        check(metaB != ComponentInternBridge.META_ID_INVALID, "patchB replaces unpinned patchA in one-entry table");
        check(!one.contains(metaA) && one.contains(metaB), "patchA evicted and patchB resident");
        one.release(metaB);
        eq(0, one.pinnedCount(), "caller release clears pinnedCount");

        // untrackEndpoint, clearTracked, and REMOVED poll all release on a one-entry table.
        InventoryDelta d2 = bridge.pollEndpoint(k0, chest);
        check(d2 != null, "re-poll tracks endpoint again");
        int metaA2 = d2.summary.slots().get(0).metaId;
        eq(1, one.refCount(metaA2), "re-poll retains once");
        check(bridge.untrackEndpoint(k0), "untrackEndpoint succeeds");
        eq(0, one.refCount(metaA2), "untrackEndpoint releases reference");

        bridge.pollEndpoint(k0, chest);
        eq(1, one.refCount(metaA2), "poll after untrack retains once");
        bridge.clearTracked();
        eq(0, one.refCount(metaA2), "clearTracked releases reference");

        bridge.pollEndpoint(k0, chest);
        eq(1, one.refCount(metaA2), "poll before removal retains once");
        check(bridge.pollEndpoint(k0, null) != null, "null container emits REMOVED");
        eq(0, one.refCount(metaA2), "REMOVED poll releases reference");

        // Two-entry table: replacement, multi-slot ownership, refreshTrackedBaseline, querySummary, insert, extract.
        ComponentInternBridge two = new ComponentInternBridge(2, 4096L);
        VanillaPortBusBridge b2 = newMockBridge(ops, two, new HostDiagRing());
        SimpleMockContainer c2 = new SimpleMockContainer(3);
        c2.putRaw(0, new MockStack("minecraft:paper", 4, 64, patchA));
        c2.putRaw(1, new MockStack("minecraft:paper", 4, 64, patchA));
        EndpointKey k2 = new EndpointKey(0, 3, 64, 4, VanillaPortBusBridge.FACE_UP);

        InventoryDelta init = b2.pollEndpoint(k2, c2);
        int idA = init.summary.slots().get(0).metaId;
        eq(2, two.refCount(idA), "two tracked slots retain idA twice");

        // Unchanged refreshTrackedBaseline does not leak.
        check(!b2.refreshTrackedBaseline(k2, c2), "unchanged refresh returns false");
        eq(2, two.refCount(idA), "unchanged refresh preserves refCount 2");

        // Replacing slot 0 with patchB releases one ref on idA and retains idB once.
        c2.putRaw(0, new MockStack("minecraft:paper", 4, 64, patchB));
        InventoryDelta mod = b2.pollEndpoint(k2, c2);
        check(mod != null && mod.kind == InventoryDelta.Kind.MODIFIED, "slot swap emits MODIFIED");
        int idB = mod.summary.slots().get(0).metaId;
        eq(1, two.refCount(idA), "slot swap releases replaced idA");
        eq(1, two.refCount(idB), "slot swap retains new idB");

        // querySummary, insertItem merge, and extractItem (exact + fuzzy) balance temporary retains.
        b2.querySummary(c2, VanillaPortBusBridge.FACE_UP, false);
        eq(1, two.refCount(idA), "querySummary balances idA");
        eq(1, two.refCount(idB), "querySummary balances idB");

        eq(2L, b2.insertItem(c2, VanillaPortBusBridge.FACE_UP, "minecraft:paper", idA, 2L, false, true).moved,
            "insert merges into idA");
        eq(1, two.refCount(idA), "insert merge balances idA");
        eq(1, two.refCount(idB), "insert merge balances idB");

        eq(1L, b2.extractItem(c2, VanillaPortBusBridge.FACE_DOWN, "minecraft:paper", idA, 1L, false, true).moved,
            "exact extract takes 1 idA");
        eq(1, two.refCount(idA), "exact extract balances idA");

        eq(5L, b2.extractItem(c2, VanillaPortBusBridge.FACE_DOWN, "minecraft:paper", 0, 5L, false, false).moved,
            "fuzzy extract spans idB and idA");
        eq(1, two.refCount(idA), "fuzzy extract balances idA");
        eq(1, two.refCount(idB), "fuzzy extract balances idB");

        // refreshTrackedBaseline updates from (empty, idA) -> (empty, empty) and releases idA.
        c2.putRaw(1, null);
        check(b2.refreshTrackedBaseline(k2, c2), "refresh detects cleared slot");
        eq(0, two.refCount(idA), "refresh releases idA when slot cleared");
        eq(0, two.refCount(idB), "refresh releases idB when slot cleared");
        eq(0, two.pinnedCount(), "zero pinned after clearing tracked contents");

        // Mid-scan exception inside querySummary releases refs acquired for earlier slots.
        final SimpleMockContainer throwingChest = new SimpleMockContainer(2);
        throwingChest.putRaw(0, new MockStack("minecraft:paper", 1, 64, patchA));
        ContainerOps failAtSlot1 = new ContainerOps() {
            @Override public boolean isProxy(Object o) { return false; }
            @Override public Object resolveContainer(Object l, int x, int y, int z) { return null; }
            @Override public boolean isSided(Object c) { return false; }
            @Override public int getContainerSize(Object c) { return 2; }
            @Override public int[] getSlotsForFace(Object c, int f) { return null; }
            @Override public Object getItem(Object c, int s) {
                if (s == 1) {
                    throw new IllegalStateException("slot 1 unreadable");
                }
                return throwingChest.get(s);
            }
            @Override public void setItem(Object c, int s, Object st) {}
            @Override public int getMaxStackSize(Object c) { return 64; }
            @Override public boolean canPlaceItem(Object c, int s, Object st) { return true; }
            @Override public boolean canPlaceItemThroughFace(Object c, int s, Object st, int f) { return true; }
            @Override public boolean canTakeItemThroughFace(Object c, int s, Object st, int f) { return true; }
            @Override public void setChanged(Object c) {}
            @Override public boolean isStackEmpty(Object s) { return ops.isStackEmpty(s); }
            @Override public int getStackCount(Object s) { return ops.getStackCount(s); }
            @Override public int getStackMaxSize(Object s) { return ops.getStackMaxSize(s); }
            @Override public Object copyStackWithCount(Object s, int n) { return ops.copyStackWithCount(s, n); }
            @Override public String getStackItemId(Object s) { return ops.getStackItemId(s); }
            @Override public Object emptyStack() { return ops.emptyStack(); }
            @Override public Object createStack(String id, int n, int m, byte[] p) { return ops.createStack(id, n, m, p); }
        };
        VanillaPortBusBridge failBridge = new VanillaPortBusBridge(failAtSlot1, two, ops.serializer(), new HostDiagRing());
        check(!failBridge.querySummary(throwingChest, VanillaPortBusBridge.FACE_UP, false).present,
            "mid-scan throw returns absent summary");
        eq(0, two.refCount(idA), "mid-scan throw releases earlier slot retain");
        eq(0, two.pinnedCount(), "mid-scan throw leaves pinnedCount at 0");
    }

    private static void testKeyedTransferFlushesExternalEditsBeforeRefresh() {
        MockOps ops = new MockOps();
        VanillaPortBusBridge bridge = newMockBridge(ops, new ComponentInternBridge(), new HostDiagRing());
        final List<InventoryDelta> events = new ArrayList<InventoryDelta>();
        bridge.setDeltaListener(new DeltaListener() {
            @Override
            public void onInventoryDelta(InventoryDelta delta) {
                events.add(delta);
            }
        });

        EndpointKey key = new EndpointKey(0, 12, 64, 34, VanillaPortBusBridge.FACE_UP);
        SimpleMockContainer chest = new SimpleMockContainer(4);
        check(bridge.pollEndpoint(key, chest) != null, "initial ADDED emitted");
        events.clear();

        // Hopper writes slot 0, then keyed insert writes slot 1 before next poll.
        chest.putRaw(0, new MockStack("minecraft:cobblestone", 4, 64, null));
        TransferResult ins = bridge.insertItem(key, chest, "minecraft:stone", 0, 5L, false, true);
        eq(5L, ins.moved, "keyed insert moved 5 stone into slot 1");
        eq(1, events.size(), "listener received hopper edit before insert baseline refresh");
        InventoryDelta insEvt = events.get(0);
        eq(InventoryDelta.Kind.MODIFIED, insEvt.kind, "hopper edit event is MODIFIED");
        eq(1, insEvt.slotDeltas().size(), "hopper edit reports only slot 0");
        eq(0, insEvt.slotDeltas().get(0).slot, "hopper edit slot index is 0");
        eq(0, insEvt.slotDeltas().get(0).oldCount, "hopper edit old count is 0");
        eq(4, insEvt.slotDeltas().get(0).newCount, "hopper edit new count is 4");
        check(bridge.pollEndpoint(key, chest) == null, "subsequent poll returns null after refreshed baseline");
        eq(1, events.size(), "no duplicate event on subsequent poll");

        // Hopper edits slot 0 again, then keyed extract removes from slot 1.
        chest.putRaw(0, new MockStack("minecraft:cobblestone", 9, 64, null));
        TransferResult ext = bridge.extractItem(key, chest, "minecraft:stone", 0, 2L, false, true);
        eq(2L, ext.moved, "keyed extract moved 2 stone from slot 1");
        eq(2, events.size(), "listener received hopper edit before extract baseline refresh");
        InventoryDelta extEvt = events.get(1);
        eq(1, extEvt.slotDeltas().size(), "extract pre-poll reports only slot 0");
        eq(0, extEvt.slotDeltas().get(0).slot, "extract pre-poll slot index is 0");
        eq(4, extEvt.slotDeltas().get(0).oldCount, "extract pre-poll old count is 4");
        eq(9, extEvt.slotDeltas().get(0).newCount, "extract pre-poll new count is 9");
        check(bridge.pollEndpoint(key, chest) == null, "poll after keyed extract returns null");

        // Simulated keyed transfer does not poll or emit external edits.
        chest.putRaw(0, new MockStack("minecraft:cobblestone", 12, 64, null));
        eq(3L, bridge.insertItem(key, chest, "minecraft:stone", 0, 3L, true, true).moved, "sim keyed insert");
        eq(2, events.size(), "sim keyed insert does not emit pending hopper edit");
        InventoryDelta afterSim = bridge.pollEndpoint(key, chest);
        check(afterSim != null && afterSim.slotDeltas().size() == 1 && afterSim.slotDeltas().get(0).newCount == 12,
            "pending hopper edit still emitted on next poll after simulate");

        // Untracked key is not auto-tracked by keyed transfer.
        EndpointKey untracked = new EndpointKey(0, 99, 64, 99, VanillaPortBusBridge.FACE_UP);
        SimpleMockContainer other = new SimpleMockContainer(2);
        int eventsBeforeUntracked = events.size();
        eq(1L, bridge.insertItem(untracked, other, "minecraft:stone", 0, 1L, false, true).moved,
            "untracked keyed insert succeeds");
        check(!bridge.isTracked(untracked), "untracked key remains untracked after keyed insert");
        eq(eventsBeforeUntracked, events.size(), "untracked keyed insert emits no delta");

        // Indeterminate tracked container is not prematurely cleared by a keyed transfer.
        ReconcileOps ro = new ReconcileOps(1);
        ro.failSetSlot = 0;
        ro.throwOnGetAfterSet = 1;
        VanillaPortBusBridge rb = newObfBridge(ro);
        Object indetChest = new Object();
        EndpointKey indetKey = new EndpointKey(0, 5, 64, 5, VanillaPortBusBridge.FACE_UP);
        rb.pollEndpoint(indetKey, indetChest);
        TransferResult failedWrite = rb.insertItem(indetKey, indetChest, "minecraft:iron_ingot", 0, 2L, false, true);
        check(failedWrite.indeterminate && rb.needsResync(indetChest), "container marked indeterminate");
        ro.failSetSlot = -1;
        ro.throwOnGetAfterSet = -1;
        ro.slots[0] = new ObfStack(ro.iron, 2);
        TransferResult blocked = rb.insertItem(indetKey, indetChest, "minecraft:iron_ingot", 0, 1L, false, true);
        check(blocked.indeterminate && blocked.moved == 0L, "keyed insert stays blocked while indeterminate");
        check(rb.needsResync(indetChest), "keyed insert pre-poll does not clear needsResync");
    }

    private static void testKeyedTransferRejectsOnPreTransferPollReadFailure() {
        MockOps ops = new MockOps();
        VanillaPortBusBridge bridge = newMockBridge(ops, new ComponentInternBridge(), new HostDiagRing());
        final List<InventoryDelta> events = new ArrayList<InventoryDelta>();
        bridge.setDeltaListener(new DeltaListener() {
            @Override
            public void onInventoryDelta(InventoryDelta delta) {
                events.add(delta);
            }
        });

        EndpointKey key = new EndpointKey(0, 20, 64, 40, VanillaPortBusBridge.FACE_UP);
        SimpleMockContainer chest = new SimpleMockContainer(4);
        check(bridge.pollEndpoint(key, chest) != null, "initial tracked poll emits ADDED");
        events.clear();

        // External hopper writes slot 0, then pre-transfer read throws once during keyed insert.
        chest.putRaw(0, new MockStack("minecraft:cobblestone", 4, 64, null));
        ops.failNextGetItemCalls = 1;
        TransferResult failedIns = bridge.insertItem(key, chest, "minecraft:stone", 0, 5L, false, true);
        eq(0L, failedIns.moved, "failed pre-transfer insert moves zero items");
        check(!failedIns.mutated, "failed pre-transfer insert does not mutate");
        check(!failedIns.indeterminate, "failed pre-transfer insert stays determinate");
        eq(RejectReason.CONTAINER_ERROR, failedIns.rejectReason, "failed pre-transfer insert returns CONTAINER_ERROR");
        check(chest.get(1) == null || chest.get(1).isEmpty(), "slot 1 untouched when pre-transfer read fails");
        check(!bridge.needsResync(chest), "failed pre-transfer read does not mark container indeterminate");
        eq(0, events.size(), "hopper edit not emitted or dropped while pre-transfer poll fails");

        // Proxy check throw during pre-transfer poll also rejects without mutating.
        ops.failNextIsProxyCalls = 1;
        TransferResult failedProxyIns = bridge.insertItem(key, chest, "minecraft:stone", 0, 5L, false, true);
        eq(0L, failedProxyIns.moved, "proxy-check failure insert moves zero items");
        eq(RejectReason.CONTAINER_ERROR, failedProxyIns.rejectReason, "proxy-check failure returns CONTAINER_ERROR");
        check(chest.get(1) == null || chest.get(1).isEmpty(), "slot 1 untouched on proxy-check failure");
        eq(0, events.size(), "hopper edit still pending after proxy-check failure");

        // Proxy check throw on the second (pollEndpointInternal) and third (querySummaryInternal) calls also reject.
        ops.skipIsProxyFailures = 1;
        ops.failNextIsProxyCalls = 1;
        TransferResult failedProxyIns2 = bridge.insertItem(key, chest, "minecraft:stone", 0, 5L, false, true);
        eq(0, ops.skipIsProxyFailures, "second proxy-check insert consumed skipped call");
        eq(0, ops.failNextIsProxyCalls, "second proxy-check insert triggered throw");
        eq(0L, failedProxyIns2.moved, "second proxy-check failure insert moves zero items");
        check(!failedProxyIns2.mutated, "second proxy-check failure insert does not mutate");
        check(!failedProxyIns2.indeterminate, "second proxy-check failure insert stays determinate");
        eq(RejectReason.CONTAINER_ERROR, failedProxyIns2.rejectReason, "second proxy-check failure returns CONTAINER_ERROR");
        check(chest.get(1) == null || chest.get(1).isEmpty(), "slot 1 untouched on second proxy-check failure");
        eq(0, events.size(), "hopper edit still pending after second proxy-check failure");

        ops.skipIsProxyFailures = 2;
        ops.failNextIsProxyCalls = 1;
        TransferResult failedProxyIns3 = bridge.insertItem(key, chest, "minecraft:stone", 0, 5L, false, true);
        eq(0, ops.skipIsProxyFailures, "third proxy-check insert consumed two skipped calls");
        eq(0, ops.failNextIsProxyCalls, "third proxy-check insert triggered throw inside querySummaryInternal");
        eq(0L, failedProxyIns3.moved, "third proxy-check failure insert moves zero items");
        check(!failedProxyIns3.mutated, "third proxy-check failure insert does not mutate");
        check(!failedProxyIns3.indeterminate, "third proxy-check failure insert stays determinate");
        eq(RejectReason.CONTAINER_ERROR, failedProxyIns3.rejectReason, "third proxy-check failure returns CONTAINER_ERROR");
        check(chest.get(1) == null || chest.get(1).isEmpty(), "slot 1 untouched on third proxy-check failure");
        eq(0, events.size(), "hopper edit still pending after third proxy-check failure");

        ops.skipIsProxyFailures = 1;
        ops.failNextIsProxyCalls = 1;
        check(!bridge.refreshTrackedBaseline(key, chest), "refreshTrackedBaseline returns false on querySummaryInternal proxy throw");
        eq(0, ops.failNextIsProxyCalls, "refreshTrackedBaseline triggered querySummaryInternal proxy throw");

        ops.failNextIsProxyCalls = 1;
        ContainerSummary failedSummary = bridge.querySummary(chest, VanillaPortBusBridge.FACE_UP);
        check(!failedSummary.present && !failedSummary.proxySkipped, "querySummary returns absent non-proxy on proxy-check throw");

        ops.failNextGetItemCalls = 1;
        check(bridge.pollEndpoint(key, chest) == null, "direct poll returns null on transient read failure");
        eq(0, events.size(), "direct failed poll emits no delta");

        // Retry succeeds: hopper edit in slot 0 is emitted before slot 1 insert baseline refresh.
        TransferResult okIns = bridge.insertItem(key, chest, "minecraft:stone", 0, 5L, false, true);
        eq(5L, okIns.moved, "retry keyed insert moves 5 stone into slot 1");
        eq(RejectReason.NONE, okIns.rejectReason, "retry keyed insert succeeds");
        eq(1, events.size(), "listener receives deferred slot 0 hopper edit on retry");
        InventoryDelta insEvt = events.get(0);
        eq(InventoryDelta.Kind.MODIFIED, insEvt.kind, "deferred hopper edit is MODIFIED");
        eq(1, insEvt.slotDeltas().size(), "deferred hopper edit contains only slot 0");
        eq(0, insEvt.slotDeltas().get(0).slot, "deferred hopper edit slot is 0");
        eq(0, insEvt.slotDeltas().get(0).oldCount, "deferred hopper edit old count is 0");
        eq(4, insEvt.slotDeltas().get(0).newCount, "deferred hopper edit new count is 4");
        check(bridge.pollEndpoint(key, chest) == null, "subsequent poll sees refreshed baseline with slot 1");

        // Same guarantee for keyed extractItem.
        chest.putRaw(0, new MockStack("minecraft:cobblestone", 9, 64, null));
        ops.failNextGetItemCalls = 1;
        TransferResult failedExt = bridge.extractItem(key, chest, "minecraft:stone", 0, 2L, false, true);
        eq(0L, failedExt.moved, "failed pre-transfer extract moves zero items");
        check(!failedExt.mutated, "failed pre-transfer extract does not mutate");
        check(!failedExt.indeterminate, "failed pre-transfer extract stays determinate");
        eq(RejectReason.CONTAINER_ERROR, failedExt.rejectReason, "failed pre-transfer extract returns CONTAINER_ERROR");
        eq(5, chest.get(1).count, "slot 1 count unchanged when extract pre-transfer read fails");
        eq(1, events.size(), "second hopper edit still pending after failed extract poll");

        ops.failNextIsProxyCalls = 1;
        TransferResult failedProxyExt = bridge.extractItem(key, chest, "minecraft:stone", 0, 2L, false, true);
        eq(RejectReason.CONTAINER_ERROR, failedProxyExt.rejectReason, "extract proxy-check failure returns CONTAINER_ERROR");
        eq(5, chest.get(1).count, "slot 1 count unchanged on extract proxy-check failure");

        ops.skipIsProxyFailures = 2;
        ops.failNextIsProxyCalls = 1;
        TransferResult failedProxyExt3 = bridge.extractItem(key, chest, "minecraft:stone", 0, 2L, false, true);
        eq(0, ops.skipIsProxyFailures, "third proxy-check extract consumed two skipped calls");
        eq(0, ops.failNextIsProxyCalls, "third proxy-check extract triggered throw inside querySummaryInternal");
        eq(0L, failedProxyExt3.moved, "third proxy-check failure extract moves zero items");
        check(!failedProxyExt3.mutated, "third proxy-check failure extract does not mutate");
        check(!failedProxyExt3.indeterminate, "third proxy-check failure extract stays determinate");
        eq(RejectReason.CONTAINER_ERROR, failedProxyExt3.rejectReason, "third proxy-check failure extract returns CONTAINER_ERROR");
        eq(5, chest.get(1).count, "slot 1 count unchanged on third extract proxy-check failure");
        eq(1, events.size(), "second hopper edit still pending after third extract proxy-check failure");

        TransferResult okExt = bridge.extractItem(key, chest, "minecraft:stone", 0, 2L, false, true);
        eq(2L, okExt.moved, "retry keyed extract moves 2 stone");
        eq(RejectReason.NONE, okExt.rejectReason, "retry keyed extract succeeds");
        eq(2, events.size(), "listener receives deferred slot 0 edit before extract refresh");
        InventoryDelta extEvt = events.get(1);
        eq(1, extEvt.slotDeltas().size(), "extract deferred edit contains only slot 0");
        eq(0, extEvt.slotDeltas().get(0).slot, "extract deferred edit slot is 0");
        eq(4, extEvt.slotDeltas().get(0).oldCount, "extract deferred edit old count is 4");
        eq(9, extEvt.slotDeltas().get(0).newCount, "extract deferred edit new count is 9");
        check(bridge.pollEndpoint(key, chest) == null, "poll after retry extract sees refreshed baseline");
    }

    private static void testEpochStackSerializerOwningVsReadOnly() {
        MockOps ops = new MockOps();
        ComponentInternBridge intern = new ComponentInternBridge();
        final ComponentInternBridge.StackSerializer<Object> base = ops.serializer();
        final int[] onInternedCalls = new int[] { 0 };
        final int[] lastMetaId = new int[] { ComponentInternBridge.META_ID_EMPTY };
        final long[] lastEpoch = new long[] { -1L };
        final ComponentInternBridge[] lastBridge = new ComponentInternBridge[] { null };
        final Map<Integer, Object> cachedByMeta = new HashMap<Integer, Object>();
        ComponentInternBridge.EpochStackSerializer<Object> ser =
            new ComponentInternBridge.EpochStackSerializer<Object>() {
                @Override
                public byte[] encodeComponents(Object stack) {
                    return base.encodeComponents(stack);
                }

                @Override
                public Object decodeStack(long itemHash, int count, int metaId, byte[] canonicalMcp1) {
                    if (metaId != ComponentInternBridge.META_ID_EMPTY && !cachedByMeta.containsKey(Integer.valueOf(metaId))) {
                        return null;
                    }
                    return base.decodeStack(itemHash, count, metaId, canonicalMcp1);
                }

                @Override
                public void onInterned(ComponentInternBridge b, Object stack, int metaId, long clearEpoch) {
                    onInternedCalls[0]++;
                    lastBridge[0] = b;
                    lastMetaId[0] = metaId;
                    lastEpoch[0] = clearEpoch;
                    cachedByMeta.put(Integer.valueOf(metaId), stack);
                }
            };
        VanillaPortBusBridge bridge = new VanillaPortBusBridge(ops, intern, ser, null);
        byte[] opaque = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
            ComponentInternBridge.ComponentEntry.present("marrow:opaque_patch", "tag=1".getBytes(StandardCharsets.UTF_8))));
        SimpleMockContainer chest = new SimpleMockContainer(2, 64);
        MockStack sword = new MockStack("minecraft:diamond_sword", 1, 1, opaque);
        chest.putRaw(0, sword);

        // Read-only scan and simulated extract must not invoke onInterned or write to the cache.
        bridge.querySummary(chest, VanillaPortBusBridge.FACE_NONE, true);
        eq(0, onInternedCalls[0], "read-only querySummary skips onInterned");
        eq(0, intern.size(), "read-only querySummary does not insert into intern bridge");
        check(cachedByMeta.isEmpty(), "read-only querySummary writes no host patch cache");

        TransferResult simExt = bridge.extractItem(chest, VanillaPortBusBridge.FACE_NONE, "minecraft:diamond_sword", 0, 1L, true, false);
        eq(1L, simExt.moved, "simulated extract sees sword");
        eq(0, onInternedCalls[0], "simulated extract skips onInterned");
        eq(0, intern.size(), "simulated extract does not insert into intern bridge");

        // Owning querySummary invokes onInterned once without adding an extra retain.
        ContainerSummary sum = bridge.querySummary(chest, VanillaPortBusBridge.FACE_NONE, false);
        eq(1, onInternedCalls[0], "owning querySummary invokes onInterned once");
        check(lastBridge[0] == intern, "onInterned receives owning bridge");
        eq(intern.clearEpoch(), lastEpoch[0], "onInterned receives active clearEpoch");
        int metaId = sum.slots().get(0).metaId;
        eq(metaId, lastMetaId[0], "onInterned receives returned metaId");
        check(metaId != ComponentInternBridge.META_ID_EMPTY && metaId != ComponentInternBridge.META_ID_INVALID,
            "owning querySummary assigns valid metaId");
        eq(0, intern.refCount(metaId), "querySummary releases its ref with no extra retain from onInterned");

        // Real extract + reinsert uses the cached entry instead of STACK_CREATE_FAILED.
        TransferResult ext = bridge.extractItem(chest, VanillaPortBusBridge.FACE_NONE, "minecraft:diamond_sword", 0, 1L, false, false);
        eq(1L, ext.moved, "owning extract takes 1 sword");
        eq(metaId, ext.metaId, "owning extract preserves metaId");
        eq(0, intern.refCount(metaId), "owning extract releases its temporary ref with no extra retain");

        int callsBeforeInsert = onInternedCalls[0];
        TransferResult ins = bridge.insertItem(chest, VanillaPortBusBridge.FACE_NONE, "minecraft:diamond_sword", metaId, 1L, false, true);
        eq(RejectReason.NONE, ins.rejectReason, "reinsert of newly interned opaque item succeeds");
        eq(1L, ins.moved, "reinsert moved 1 sword");
        eq(callsBeforeInsert, onInternedCalls[0], "insertItem read-only slot probe skips onInterned");

        // Direct owning internStack acquires refCount 1 (no extra retain) and release drops back to 0.
        int directId = intern.internStack(sword, ser);
        eq(metaId, directId, "direct internStack returns same metaId");
        eq(1, intern.refCount(metaId), "direct internStack holds exactly 1 ref");
        check(intern.release(metaId), "caller releases direct metaId");
        eq(0, intern.refCount(metaId), "refCount drops to 0 after caller release");
    }

    private static void testTrackedEndpointsAtUntrackChunkAndForceRepublish() {
        MockOps ops = new MockOps();
        VanillaPortBusBridge bridge = new VanillaPortBusBridge(ops, new ComponentInternBridge(), ops.serializer(), null);
        final List<InventoryDelta> events = new ArrayList<InventoryDelta>();
        bridge.setDeltaListener(new DeltaListener() {
            @Override public void onInventoryDelta(InventoryDelta delta) { events.add(delta); }
        });
        SimpleMockContainer chestA = new SimpleMockContainer(3, 64);
        chestA.putRaw(0, new MockStack("minecraft:iron_ingot", 8, 64, null));
        SimpleMockContainer chestB = new SimpleMockContainer(3, 64);
        chestB.putRaw(0, new MockStack("minecraft:oak_planks", 4, 64, null));

        EndpointKey aWest = new EndpointKey(0, 5, 64, 7, VanillaPortBusBridge.FACE_WEST);
        EndpointKey aEast = new EndpointKey(0, 5, 64, 7, VanillaPortBusBridge.FACE_EAST);
        EndpointKey bUp = new EndpointKey(0, 20, 64, 7, VanillaPortBusBridge.FACE_UP);

        check(bridge.pollEndpoint(aWest, chestA) != null, "poll aWest emits ADDED");
        check(bridge.pollEndpoint(aEast, chestA) != null, "poll aEast emits ADDED");
        check(bridge.pollEndpoint(bUp, chestB) != null, "poll bUp emits ADDED");
        eq(3, events.size(), "3 ADDED deltas emitted");

        List<EndpointKey> siblings = bridge.trackedEndpointsAt(0, 5, 64, 7, VanillaPortBusBridge.FACE_WEST);
        eq(1, siblings.size(), "trackedEndpointsAt excludes requested face");
        eq(aEast, siblings.get(0), "trackedEndpointsAt returns sibling face");

        // Unchanged poll emits null, while forceRepublishEndpoint emits a fresh snapshot for reconciliation.
        check(bridge.pollEndpoint(aWest, chestA) == null, "unchanged poll emits null");
        InventoryDelta forced = bridge.forceRepublishEndpoint(aWest, chestA);
        check(forced != null && forced.summary != null && forced.summary.totalItemCount == 8L,
            "forceRepublishEndpoint republishes snapshot even when baseline matches");
        eq(4, events.size(), "forceRepublishEndpoint notifies DeltaListener");

        // untrackChunk(0, 0, 0) removes aWest & aEast and leaves bUp (chunk 1, 0) intact.
        List<InventoryDelta> removed = bridge.untrackChunk(0, 0, 0);
        eq(2, removed.size(), "untrackChunk removed both endpoints in chunk (0,0)");
        for (int i = 0; i < removed.size(); i++) {
            eq(InventoryDelta.Kind.REMOVED, removed.get(i).kind, "untrackChunk delta kind is REMOVED");
        }
        check(!bridge.isTracked(aWest) && !bridge.isTracked(aEast), "chunk (0,0) endpoints untracked");
        check(bridge.isTracked(bUp), "chunk (1,0) endpoint preserved");
        eq(6, events.size(), "untrackChunk notified DeltaListener twice");

        // forceRepublishEndpoint on removed container emits REMOVED.
        InventoryDelta gone = bridge.forceRepublishEndpoint(bUp, null);
        check(gone != null && gone.kind == InventoryDelta.Kind.REMOVED, "forceRepublishEndpoint emits REMOVED when absent");
        check(!bridge.isTracked(bUp), "absent endpoint removed");
    }
}
