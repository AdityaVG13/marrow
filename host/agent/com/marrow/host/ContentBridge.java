package com.marrow.host;

import java.lang.classfile.*;
import java.lang.constant.*;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.VarHandle;
import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.ToIntFunction;
import static com.marrow.host.ClotContentReader.*;
import static com.marrow.host.HostAbi.*;
import static java.lang.constant.ConstantDescs.*;

// Generic Block/Item/BlockItem proxy generator, CmdRing dispatcher, and lazy 1024x1024 uItemSheet baker.
public final class ContentBridge {
    private static final ClassDesc CD_BRIDGE = ClassDesc.of("com.marrow.bridge.MarrowBridge");
    private static final int MAX_VOICES = 64, SHEET_SIZE = 1024, CELL_SIZE = 64;
    private static final int[] STATE_ORDER = { STATE_FACING_6, STATE_FACING, STATE_LIT, STATE_POWERED, STATE_WATERLOGGED };
    private static final String[] PROP_121 = { "P", "R", "r", "w", "C" }, PROP_26 = { "FACING", "HORIZONTAL_FACING", "LIT", "POWERED", "WATERLOGGED" };
    private static final String[] ARMOR_SLOTS = { null, "HEAD", "CHEST", "LEGS", "FEET" }, ARMOR_SUFFIXES = { "_helmet", "_chestplate", "_leggings", "_boots" };

    public record BakeReq(int cell, int kind, int flags, int metaId, String itemId) {}
    private record Voice(long id, long hash, float x, float y, float z, float vol, float pitch, boolean loop) {}
    private record EqApi(Object dc, Object root, Method bld, Method setAsset, Method build, Method comp, Method idNs, Object[] slots) {}
    private record InvApi(ClassLoader cl, boolean is121, Object itmReg, Object emptyStk, Object emptyPatch, Class<?> stkC, Constructor<?> cStk, Method mRegKey, Method mStkEmpty, Method mStkItem, Method mStkCnt, Method mStkMax, Method mStkShrink, Method mStkPatch, Method mPatchEmpty) {}

    private final NativeRuntime rt;
    private final Map<Integer, Object> blocksByDef = new ConcurrentHashMap<>();
    private final Map<String, Object> blocksById = new ConcurrentHashMap<>(), itemsById = new ConcurrentHashMap<>();
    private final Map<Long, Object> itemsByHash = new ConcurrentHashMap<>();
    private final Map<Object, Long> hashByItem = new ConcurrentHashMap<>();
    private final Object invLock = new Object();
    private final Map<Long, Voice> voices = new LinkedHashMap<>();
    private final Map<Integer, BakeReq> pendingBakes = new LinkedHashMap<>();
    private final Map<Integer, Object> particlesByHash = new ConcurrentHashMap<>();
    private final ThreadLocal<Integer> pendingStateBits = ThreadLocal.withInitial(() -> 0);
    private final long[] bakedMask = new long[4];
    private volatile ContentPack pack = EMPTY;
    private volatile Map<Object, Integer> renderLayers = Map.of();
    private volatile InvApi cachedInvApi;
    private volatile ClassLoader itemHashCl;
    private boolean registered, renderLayersApplied, glChecked, glReady;
    private ClassLoader particleCl, clientCl;
    private int itemSheetFbo, itemSheetTex, itemSheetGen, playerInvGen;
    public int commandsHandled, lastCmdOp, dirtyChunkCount, soundCount, bakedCount, activeScreenId;
    public int serverExecCount, serverQueuedCount, blocksSetCount, particleCount, lastParticleId, lastBlockX, lastBlockY, lastBlockZ, lastBlockId, lastTpDim, lastHotbarSlot = -1;
    public float lastTpYaw, lastTpPitch; public String lastExecCmd, lastChatMsg, lastBlockName; public double lastTpX, lastTpY, lastTpZ; public long lastStorageMoved;
    private Method mGenTex, mBindTex, mTexParam, mTexImg, mGenFbo, mBindFbo, mFboTex, mCheckFbo;
    private Method mGetInt, mGetIntV, mIsEn, mEn, mDis, mVp, mScis, mClearCol, mClear, mGetSd, mPoss, mInitCache;

    public ContentBridge(NativeRuntime rt) { this.rt = rt; }
    public ContentPack pack() { return pack; }
    public int blockRenderLayer(Object block) { return block == null ? 0 : renderLayers.getOrDefault(block, 0); }
    public boolean needsIconBake() { return !pendingBakes.isEmpty(); }
    public int pendingBakeCount() { return pendingBakes.size(); }
    public int activeVoiceCount() { return voices.size(); }
    public void stopAllVoices() { voices.clear(); }

    public synchronized void registerContent(boolean is121, ClassLoader cl) {
        if (registered) return;
        registered = true;
        ContentPack loaded = ClotContentReader.load(rt); this.pack = loaded;
        if (loaded.isEmpty()) { rt.dispatchIfActive(HOOK_REGISTER_CONTENT); return; }
        if (cl == null) cl = Thread.currentThread().getContextClassLoader();
        int nBlk = 0, nItm = 0;
        try {
            var def = new ClassLoader(cl) { Class<?> d(String n, byte[] b) { return defineClass(n, b, 0, b.length); } };
            Class<?> blkC = c(cl, is121, "dfy", "net.minecraft.world.level.block.Block"), bpC = c(cl, is121, "dtb$d", "net.minecraft.world.level.block.state.BlockBehaviour$Properties");
            Class<?> ipC = c(cl, is121, "cul$a", "net.minecraft.world.item.Item$Properties"), regC = c(cl, is121, "jz", "net.minecraft.core.Registry");
            Class<?> birC = c(cl, is121, "lt", "net.minecraft.core.registries.BuiltInRegistries"), idC = c(cl, is121, "akr", "net.minecraft.resources.Identifier");
            Object blkReg = birC.getField(is121 ? "e" : "BLOCK").get(null), itmReg = birC.getField(is121 ? "g" : "ITEM").get(null);
            Object stMap = blkC.getField(is121 ? "q" : "BLOCK_STATE_REGISTRY").get(null);
            Class<?> rkC = is121 ? null : Class.forName("net.minecraft.resources.ResourceKey", true, cl), regsC = is121 ? null : Class.forName("net.minecraft.core.registries.Registries", true, cl);
            Method mId = idC.getMethod(is121 ? "a" : "parse", String.class), mHas = regC.getMethod(is121 ? "d" : "containsKey", idC);
            Method mDefSt = blkC.getMethod(is121 ? "o" : "defaultBlockState"), mStId = stMap.getClass().getMethod(is121 ? "a" : "getId", Object.class), mStAdd = stMap.getClass().getMethod(is121 ? "b" : "add", Object.class);
            Method mRk = is121 ? null : rkC.getMethod("create", rkC, idC), mReg = regC.getMethod(is121 ? "a" : "register", regC, is121 ? idC : rkC, Object.class);
            Object rkB = is121 ? null : regsC.getField("BLOCK").get(null), rkI = is121 ? null : regsC.getField("ITEM").get(null);
            Constructor<?> cBlk = def.d("com.marrow.host.MarrowProxyBlock", generateProxyBlock(is121)).getConstructor(bpC, int.class);
            Constructor<?> cItm = def.d("com.marrow.host.MarrowProxyItem", generateProxyItem(is121)).getConstructor(ipC, int.class);
            Constructor<?> cBi = def.d("com.marrow.host.MarrowProxyBlockItem", generateProxyBlockItem(is121)).getConstructor(blkC, ipC, int.class);
            Method mOf = bpC.getMethod(is121 ? "a" : "of"), mStr = bpC.getMethod(is121 ? "a" : "strength", float.class, float.class), mLt = bpC.getMethod(is121 ? "a" : "lightLevel", ToIntFunction.class);
            Method mNo = bpC.getMethod(is121 ? "c" : "noOcclusion"), mRt = bpC.getMethod(is121 ? "m" : "requiresCorrectToolForDrops"), mBId = is121 ? null : bpC.getMethod("setId", rkC);
            Method mStk = ipC.getMethod(is121 ? "a" : "stacksTo", int.class), mDur = ipC.getMethod(is121 ? "b" : "durability", int.class), mFire = ipC.getMethod(is121 ? "a" : "fireResistant");
            Class<?> rarC = c(cl, is121, "cvo", "net.minecraft.world.item.Rarity"); Object[] rarVals = rarC.getEnumConstants(); Method mRar = ipC.getMethod(is121 ? "a" : "rarity", rarC);
            Method mIId = is121 ? null : ipC.getMethod("setId", rkC), mUseB = is121 ? null : ipC.getMethod("useBlockDescriptionPrefix");
            Class<?> stC = c(cl, is121, "dtc", "net.minecraft.world.level.block.state.BlockState"), sdC = c(cl, is121, "dtd", "net.minecraft.world.level.block.state.StateDefinition");
            Class<?> propC = c(cl, is121, "duf", "net.minecraft.world.level.block.state.properties.Property"), bspC = c(cl, is121, "dts", "net.minecraft.world.level.block.state.properties.BlockStateProperties");
            Method mGetSd = blkC.getMethod(is121 ? "l" : "getStateDefinition"), mPoss = sdC.getMethod(is121 ? "a" : "getPossibleStates"), mInitCache = stC.getMethod(is121 ? "a" : "initCache");
            this.mGetSd = mGetSd; this.mPoss = mPoss; this.mInitCache = mInitCache;
            Method mRegDef = blkC.getDeclaredMethod(is121 ? "k" : "registerDefaultState", stC), mSetVal = stC.getMethod(is121 ? "a" : "setValue", propC, Comparable.class), mGetVal = stC.getMethod(is121 ? "c" : "getValue", propC);
            mRegDef.setAccessible(true);
            Object[] bspProps = new Object[STATE_ORDER.length]; Map<Object, Integer> layers = new IdentityHashMap<>();
            Object north = c(cl, is121, "ji", "net.minecraft.core.Direction").getField(is121 ? "c" : "NORTH").get(null);
            for (BlockEntry b : loaded.blocks()) {
                double[] sh = b.shapeBox();
                if (sh != null && sh.length >= 6 && !b.id().isEmpty() && !(boolean) mHas.invoke(blkReg, mId.invoke(null, b.id())))
                    com.marrow.bridge.MarrowBridge.registerBlockShape(b.defId(), sh[0], sh[1], sh[2], sh[3], sh[4], sh[5]);
            }
            for (BlockEntry b : loaded.blocks()) {
                if (b.id().isEmpty()) continue;
                Object rid = mId.invoke(null, b.id()); if ((boolean) mHas.invoke(blkReg, rid)) continue;
                Object props = mOf.invoke(null); mStr.invoke(props, b.hardness(), b.blastRes());
                int sb = normalizeStateBits(b.stateBits() | ((b.flags() & BLK_WATERLOGGABLE) != 0 ? STATE_WATERLOGGED : 0));
                int rl = b.renderLayer(); boolean nonSolid = rl == RENDER_CUTOUT || rl == RENDER_TRANSLUCENT;
                if (b.lightLevel() > 0) {
                    int lv = Math.min(15, b.lightLevel());
                    if ((sb & STATE_LIT) != 0) {
                        if (bspProps[2] == null) bspProps[2] = bspC.getField(is121 ? PROP_121[2] : PROP_26[2]).get(null);
                        Object litP = bspProps[2];
                        mLt.invoke(props, (ToIntFunction<Object>) s -> { try { return Boolean.TRUE.equals(mGetVal.invoke(s, litP)) ? lv : 0; } catch (Throwable t) { return 0; } });
                    } else mLt.invoke(props, (ToIntFunction<Object>) s -> lv);
                }
                if ((b.flags() & BLK_OPAQUE) == 0 || (b.flags() & BLK_SUB_BOX_SHAPE) != 0 || nonSolid) mNo.invoke(props);
                if ((b.flags() & BLK_REQUIRES_TOOL) != 0) mRt.invoke(props);
                Object key = is121 ? rid : mRk.invoke(null, rkB, rid); if (!is121) mBId.invoke(props, key);
                Object blk;
                pendingStateBits.set(sb); try { blk = cBlk.newInstance(props, b.defId()); } finally { pendingStateBits.remove(); }
                if (sb != 0) {
                    Object ds = mDefSt.invoke(blk);
                    for (int i = 0; i < STATE_ORDER.length; i++) if ((sb & STATE_ORDER[i]) != 0) {
                        if (bspProps[i] == null) bspProps[i] = bspC.getField(is121 ? PROP_121[i] : PROP_26[i]).get(null);
                        ds = mSetVal.invoke(ds, bspProps[i], i < 2 ? north : Boolean.FALSE);
                    }
                    mRegDef.invoke(blk, ds);
                }
                mReg.invoke(null, blkReg, key, blk);
                Object sd = mGetSd.invoke(blk);
                if (sd != null && mPoss.invoke(sd) instanceof Iterable<?> all) { for (Object st : all) addAndInitState(st, stMap, mStId, mStAdd, mInitCache); }
                else addAndInitState(mDefSt.invoke(blk), stMap, mStId, mStAdd, mInitCache);
                if (nonSolid) layers.put(blk, rl);
                blocksByDef.put(b.defId(), blk); blocksById.put(b.id(), blk); nBlk++;
            }
            this.renderLayers = layers;
            com.marrow.bridge.MarrowBridge.hasRenderLayers = !is121 && !layers.isEmpty();
            if (is121 && clientCl != null && !layers.isEmpty()) applyClientRenderLayers(true, clientCl);
            EqApi eqApi = null;
            for (ItemEntry it : loaded.items()) {
                if (it.id().isEmpty()) continue;
                Object rid = mId.invoke(null, it.id()); if ((boolean) mHas.invoke(itmReg, rid)) continue;
                Object props = ipC.getConstructor().newInstance();
                if (it.durability() > 0) mDur.invoke(props, it.durability()); else if (it.maxStack() > 0) mStk.invoke(props, Math.min(99, it.maxStack()));
                int r = it.rarity(); if (r > 0 && rarVals != null && r < rarVals.length) mRar.invoke(props, rarVals[r]);
                if ((it.flags() & ITEM_FIREPROOF) != 0) mFire.invoke(props);
                Object key = is121 ? rid : mRk.invoke(null, rkI, rid); if (!is121) mIId.invoke(props, key);
                if (!is121 && it.category() == ITEM_CAT_ARMOR && it.armorSlot() >= ARMOR_HEAD && it.armorSlot() <= ARMOR_FEET) {
                    if (eqApi == null) eqApi = loadEqApi(cl, ipC, rkC, idC);
                    int col = it.id().indexOf(':'); String ns = col > 0 ? it.id().substring(0, col) : "minecraft"; String asset = armorAssetName(it.id());
                    Object bld = eqApi.bld.invoke(null, eqApi.slots[it.armorSlot()]);
                    if (!asset.isEmpty()) bld = eqApi.setAsset.invoke(bld, mRk.invoke(null, eqApi.root, eqApi.idNs.invoke(null, ns, asset)));
                    eqApi.comp.invoke(props, eqApi.dc, eqApi.build.invoke(bld));
                }
                Object blk = (it.category() == ITEM_CAT_BLOCK) ? blocksById.getOrDefault(it.id(), blocksByDef.get(it.blockId())) : null;
                Object item; if (blk != null) { if (!is121) mUseB.invoke(props); item = cBi.newInstance(blk, props, it.defId()); } else item = cItm.newInstance(props, it.defId());
                mReg.invoke(null, itmReg, key, item); itemsById.put(it.id(), item); long ih = xxh64(it.id()); itemsByHash.put(ih, item); hashByItem.put(item, ih); nItm++;
            }
            if (nBlk + nItm > 0) System.out.println("[Marrow] registered content: blocks=" + nBlk + " items=" + nItm);
        } catch (Throwable t) { System.err.println("[Marrow] content registration failed: " + t); }
        rt.dispatchIfActive(HOOK_REGISTER_CONTENT);
    }

    // 1.21.1 puts cutout/translucent blocks in ItemBlockRenderTypes (geu.a); 26.1.2 removed that class and uses the SectionCompiler hook.
    public synchronized void applyClientRenderLayers(boolean is121, ClassLoader cl) {
        if (cl != null) this.clientCl = cl;
        if (!is121 || renderLayersApplied || renderLayers.isEmpty() || this.clientCl == null) return;
        try {
            Field f = Class.forName("geu", true, this.clientCl).getDeclaredField("a"); f.setAccessible(true);
            @SuppressWarnings("unchecked") Map<Object, Object> map = (Map<Object, Object>) f.get(null);
            Class<?> rtC = Class.forName("gfh", true, this.clientCl);
            Object cut = null, trans = null;
            for (var e : renderLayers.entrySet()) {
                map.put(e.getKey(), e.getValue() == RENDER_TRANSLUCENT
                    ? (trans != null ? trans : (trans = rtC.getMethod("f").invoke(null)))
                    : (cut != null ? cut : (cut = rtC.getMethod("e").invoke(null))));
            }
            renderLayersApplied = true;
        } catch (ClassNotFoundException | NoClassDefFoundError ignored) { renderLayersApplied = true; }
        catch (Throwable t) { System.err.println("[Marrow] render layer registration failed: " + t); }
    }
    private static void addAndInitState(Object st, Object stMap, Method mStId, Method mStAdd, Method mInitCache) throws Throwable {
        if ((int) mStId.invoke(stMap, st) < 0) mStAdd.invoke(stMap, st);
        mInitCache.invoke(st);
    }
    public static int normalizeStateBits(int sb) {
        int m = sb & (STATE_FACING | STATE_LIT | STATE_POWERED | STATE_WATERLOGGED | STATE_FACING_6);
        return (m & STATE_FACING_6) != 0 ? (m & ~STATE_FACING) : m;
    }
    public static String armorAssetName(String id) {
        int c = id != null ? id.indexOf(':') : -1; String p = id == null ? "" : (c >= 0 ? id.substring(c + 1) : id);
        for (String suf : ARMOR_SUFFIXES) if (p.endsWith(suf) && p.length() > suf.length()) return p.substring(0, p.length() - suf.length());
        return p;
    }
    // 26.1.2 only: 1.21.1 lacks DataComponents.EQUIPPABLE (uses ArmorItem + ArmorMaterial registry).
    private static EqApi loadEqApi(ClassLoader cl, Class<?> ipC, Class<?> rkC, Class<?> idC) throws Throwable {
        Class<?> eqC = Class.forName("net.minecraft.world.item.equipment.Equippable", true, cl), slotC = Class.forName("net.minecraft.world.entity.EquipmentSlot", true, cl), dctC = Class.forName("net.minecraft.core.component.DataComponentType", true, cl);
        Method bld = eqC.getMethod("builder", slotC); Class<?> bc = bld.getReturnType();
        Object[] slots = new Object[ARMOR_SLOTS.length]; for (int i = ARMOR_HEAD; i <= ARMOR_FEET; i++) slots[i] = slotC.getField(ARMOR_SLOTS[i]).get(null);
        return new EqApi(Class.forName("net.minecraft.core.component.DataComponents", true, cl).getField("EQUIPPABLE").get(null), Class.forName("net.minecraft.world.item.equipment.EquipmentAssets", true, cl).getField("ROOT_ID").get(null), bld, bc.getMethod("setAsset", rkC), bc.getMethod("build"), ipC.getMethod("component", dctC, Object.class), idC.getMethod("fromNamespaceAndPath", String.class, String.class), slots);
    }
    public void registerBlockShape(int defId, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        com.marrow.bridge.MarrowBridge.registerBlockShape(defId, minX, minY, minZ, maxX, maxY, maxZ);
        Object blk = blocksByDef.get(defId);
        if (blk == null || mGetSd == null || mPoss == null || mInitCache == null) return;
        try {
            blk.getClass().getMethod("marrowShape").invoke(blk);
            Object sd = mGetSd.invoke(blk);
            if (sd != null && mPoss.invoke(sd) instanceof Iterable<?> all) for (Object st : all) mInitCache.invoke(st);
        } catch (Throwable t) { System.err.println("[Marrow] registerBlockShape refresh failed: " + t); }
    }
    public void setPendingStateBits(int bits) { if (bits == 0) pendingStateBits.remove(); else pendingStateBits.set(bits); }
    public void initBlockState(Object builder, boolean is121) {
        int mask = normalizeStateBits(pendingStateBits.get()); if (builder == null || mask == 0) return;
        try {
            ClassLoader cl = builder.getClass().getClassLoader();
            Class<?> propC = c(cl, is121, "duf", "net.minecraft.world.level.block.state.properties.Property"), bspC = c(cl, is121, "dts", "net.minecraft.world.level.block.state.properties.BlockStateProperties");
            Object arr = Array.newInstance(propC, Integer.bitCount(mask)); int k = 0;
            for (int i = 0; i < STATE_ORDER.length; i++) if ((mask & STATE_ORDER[i]) != 0) Array.set(arr, k++, bspC.getField(is121 ? PROP_121[i] : PROP_26[i]).get(null));
            builder.getClass().getMethod(is121 ? "a" : "add", arr.getClass()).invoke(builder, arr);
        } catch (Throwable t) { System.err.println("[Marrow] initBlockState failed: " + t); }
    }

    public static byte[] generateProxyBlock(boolean is121) {
        ClassDesc sup = cd(is121, "dfy", "net/minecraft/world/level/block/Block"), prop = cd(is121, "dtb$d", "net/minecraft/world/level/block/state/BlockBehaviour$Properties");
        ClassDesc st = cd(is121, "dtc", "net/minecraft/world/level/block/state/BlockState"), pos = cd(is121, "jd", "net/minecraft/core/BlockPos");
        ClassDesc cont = cd(is121, "brd", "net/minecraft/world/WorldlyContainer"), self = ClassDesc.of("com.marrow.host.MarrowProxyBlock");
        ClassDesc bld = cd(is121, "dtd$a", "net/minecraft/world/level/block/state/StateDefinition$Builder"), vs = cd(is121, "exv", "net/minecraft/world/phys/shapes/VoxelShape");
        ClassDesc bg = cd(is121, "dcc", "net/minecraft/world/level/BlockGetter"), cc = cd(is121, "exh", "net/minecraft/world/phys/shapes/CollisionContext");
        ClassDesc lvl = cd(is121, "dcw", "net/minecraft/world/level/Level"), sl = cd(is121, "aqu", "net/minecraft/server/level/ServerLevel");
        ClassDesc pl = cd(is121, "cmx", "net/minecraft/world/entity/player/Player"), le = cd(is121, "btn", "net/minecraft/world/entity/LivingEntity");
        ClassDesc is = cd(is121, "cuq", "net/minecraft/world/item/ItemStack"), bhr = cd(is121, "ewy", "net/minecraft/world/phys/BlockHitResult"), ir = cd(is121, "bqr", "net/minecraft/world/InteractionResult");
        ClassDesc hand = cd(is121, "bqq", "net/minecraft/world/InteractionHand"), iir = cd(is121, "bqt", "net/minecraft/world/InteractionResult");
        int tag = is121 ? MC_1_21_1 : MC_26_1_2;
        MethodTypeDesc mtdMs = MethodTypeDesc.of(vs), mtdShape = MethodTypeDesc.of(vs, st, bg, pos, cc);
        MethodTypeDesc mtdUse = MethodTypeDesc.of(ir, st, lvl, pos, pl, bhr), mtdUseItem = MethodTypeDesc.of(iir, is, st, lvl, pos, pl, hand, bhr), mtdPlace = MethodTypeDesc.of(CD_void, lvl, pos, st, le, is);
        MethodTypeDesc mtdRem = is121 ? MethodTypeDesc.of(CD_void, st, lvl, pos, st, CD_boolean) : MethodTypeDesc.of(CD_void, st, sl, pos, CD_boolean);
        return buildProxy(self, sup, new ClassDesc[] { cd(is121, "bre", "net/minecraft/world/WorldlyContainerHolder") }, new ClassDesc[] { prop },
            b -> b.aload(0).invokevirtual(self, "marrowShape", mtdMs).pop(), cb -> {
            cb.withField("marrowShape", vs, ClassFile.ACC_PUBLIC | ClassFile.ACC_VOLATILE).withField("marrowShapeGen", CD_int, ClassFile.ACC_PRIVATE);
            cb.withMethodBody("marrowShape", mtdMs, ClassFile.ACC_PUBLIC, b -> {
                Label rebuild = b.newLabel(), done = b.newLabel();
                b.aload(0).getfield(self, "marrowShape", vs).astore(1).getstatic(CD_BRIDGE, "shapeGeneration", CD_int).istore(2)
                 .aload(1).ifnull(rebuild).aload(0).getfield(self, "marrowShapeGen", CD_int).iload(2).if_icmpeq(done)
                 .labelBinding(rebuild).getstatic(CD_BRIDGE, "shapeGeneration", CD_int).istore(2)
                 .aload(0).getfield(self, "marrowDefId", CD_int).invokestatic(CD_BRIDGE, "getBlockShapeBox", MethodTypeDesc.of(CD_double.arrayType(), CD_int)).astore(3);
                for (int i = 0; i < 6; i++) b.aload(3).loadConstant(i).daload();
                b.invokestatic(sup, is121 ? "a" : "box", MethodTypeDesc.of(vs, CD_double, CD_double, CD_double, CD_double, CD_double, CD_double)).astore(1)
                 .aload(0).iload(2).putfield(self, "marrowShapeGen", CD_int).aload(0).aload(1).putfield(self, "marrowShape", vs).labelBinding(done).aload(1).areturn();
            });
            cb.withMethodBody(is121 ? "a" : "getShape", mtdShape, ClassFile.ACC_PROTECTED, b -> b.aload(0).invokevirtual(self, "marrowShape", mtdMs).areturn());
            cb.withMethodBody(is121 ? "b" : "getCollisionShape", mtdShape, ClassFile.ACC_PROTECTED, b -> b.aload(0).invokevirtual(self, "marrowShape", mtdMs).areturn());
            cb.withMethodBody(is121 ? "a" : "getContainer", MethodTypeDesc.of(cont, st, cd(is121, "dcx", "net/minecraft/world/level/LevelAccessor"), pos), ClassFile.ACC_PUBLIC, b ->
                b.aload(0).getfield(self, "marrowDefId", CD_int).aload(1).aload(2).aload(3)
                 .invokestatic(CD_BRIDGE, "getProxyContainer", MethodTypeDesc.of(CD_Object, CD_int, CD_Object, CD_Object, CD_Object)).checkcast(cont).areturn());
            cb.withMethodBody(is121 ? "a" : "createBlockStateDefinition", MethodTypeDesc.of(CD_void, bld), ClassFile.ACC_PROTECTED, b ->
                b.aload(1).loadConstant(tag).invokestatic(CD_BRIDGE, "initBlockState", MethodTypeDesc.of(CD_void, CD_Object, CD_int)).return_());
            cb.withMethodBody(is121 ? "a" : "useWithoutItem", mtdUse, ClassFile.ACC_PROTECTED, b -> {
                Label pass = b.newLabel(), popPass = b.newLabel(), succ = b.newLabel(), ret = b.newLabel();
                b.getstatic(CD_BRIDGE, "activeHooksMask", CD_long).loadConstant(HOOK_BLOCK_INTERACT).land().lconst_0().lcmp().ifeq(pass)
                 .aload(0).getfield(self, "marrowDefId", CD_int).aload(1).aload(2).aload(3).aload(4).aload(5).loadConstant(tag)
                 .invokestatic(CD_BRIDGE, "onBlockUse", MethodTypeDesc.of(CD_int, CD_int, CD_Object, CD_Object, CD_Object, CD_Object, CD_Object, CD_int))
                 .dup().loadConstant(OUT_CANCEL_INTERACT).iand().ifne(succ)
                 .iconst_1().iand().ifeq(pass).iconst_0().goto_(ret)
                 .labelBinding(succ).pop().iconst_2()
                 .labelBinding(ret).loadConstant(tag).invokestatic(CD_BRIDGE, "interactionResult", MethodTypeDesc.of(CD_Object, CD_int, CD_int))
                 .dup().ifnull(popPass).checkcast(ir).areturn().labelBinding(popPass).pop()
                 .labelBinding(pass).aload(0).aload(1).aload(2).aload(3).aload(4).aload(5).invokespecial(sup, is121 ? "a" : "useWithoutItem", mtdUse).areturn();
            });
            cb.withMethodBody(is121 ? "a" : "useItemOn", mtdUseItem, ClassFile.ACC_PROTECTED, b -> {
                Label pass = b.newLabel(), popPass = b.newLabel();
                b.getstatic(CD_BRIDGE, "activeHooksMask", CD_long).loadConstant(HOOK_BLOCK_INTERACT).land().lconst_0().lcmp().ifeq(pass)
                 .aload(0).getfield(self, "marrowDefId", CD_int).aload(1).aload(2).aload(3).aload(4).aload(5).aload(6).aload(7).loadConstant(tag)
                 .invokestatic(CD_BRIDGE, "onBlockInteract", MethodTypeDesc.of(CD_int, CD_int, CD_Object, CD_Object, CD_Object, CD_Object, CD_Object, CD_Object, CD_Object, CD_int))
                 .loadConstant(OUT_CANCEL_INTERACT).iand().ifeq(pass).iconst_3().loadConstant(tag)
                 .invokestatic(CD_BRIDGE, "interactionResult", MethodTypeDesc.of(CD_Object, CD_int, CD_int))
                 .dup().ifnull(popPass).checkcast(iir).areturn().labelBinding(popPass).pop()
                 .labelBinding(pass).aload(0).aload(1).aload(2).aload(3).aload(4).aload(5).aload(6).aload(7).invokespecial(sup, is121 ? "a" : "useItemOn", mtdUseItem).areturn();
            });
            cb.withMethodBody(is121 ? "a" : "setPlacedBy", mtdPlace, ClassFile.ACC_PUBLIC, b -> {
                Label done = b.newLabel();
                b.getstatic(CD_BRIDGE, "activeHooksMask", CD_long).loadConstant(HOOK_BLOCK_PLACE).land().lconst_0().lcmp().ifeq(done)
                 .aload(0).getfield(self, "marrowDefId", CD_int).aload(3).aload(1).aload(2).aload(4).aload(5).loadConstant(tag)
                 .invokestatic(CD_BRIDGE, "onBlockPlace", MethodTypeDesc.of(CD_void, CD_int, CD_Object, CD_Object, CD_Object, CD_Object, CD_Object, CD_int))
                 .labelBinding(done).aload(0).aload(1).aload(2).aload(3).aload(4).aload(5).invokespecial(sup, is121 ? "a" : "setPlacedBy", mtdPlace).return_();
            });
            cb.withMethodBody(is121 ? "a" : "affectNeighborsAfterRemoval", mtdRem, ClassFile.ACC_PROTECTED, b -> {
                Label done = b.newLabel();
                b.getstatic(CD_BRIDGE, "activeHooksMask", CD_long).loadConstant(HOOK_BLOCK_BREAK).land().lconst_0().lcmp().ifeq(done);
                if (is121) { Label fire = b.newLabel(); b.aload(4).ifnull(fire).aload(4).invokevirtual(st, "b", MethodTypeDesc.of(sup)).aload(0).if_acmpeq(done).labelBinding(fire); }
                b.aload(0).getfield(self, "marrowDefId", CD_int).aload(1).aload(2).aload(3).iload(is121 ? 5 : 4).loadConstant(tag)
                 .invokestatic(CD_BRIDGE, "onBlockBreak", MethodTypeDesc.of(CD_void, CD_int, CD_Object, CD_Object, CD_Object, CD_boolean, CD_int))
                 .labelBinding(done).aload(0).aload(1).aload(2).aload(3);
                if (is121) b.aload(4).iload(5); else b.iload(4);
                b.invokespecial(sup, is121 ? "a" : "affectNeighborsAfterRemoval", mtdRem).return_();
            });
        });
    }
    public static byte[] generateProxyItem(boolean is121) {
        return buildProxy(ClassDesc.of("com.marrow.host.MarrowProxyItem"), cd(is121, "cul", "net/minecraft/world/item/Item"),
            new ClassDesc[0], new ClassDesc[] { cd(is121, "cul$a", "net/minecraft/world/item/Item$Properties") }, null, null);
    }
    public static byte[] generateProxyBlockItem(boolean is121) {
        return buildProxy(ClassDesc.of("com.marrow.host.MarrowProxyBlockItem"), cd(is121, "cso", "net/minecraft/world/item/BlockItem"),
            new ClassDesc[0], new ClassDesc[] { cd(is121, "dfy", "net/minecraft/world/level/block/Block"), cd(is121, "cul$a", "net/minecraft/world/item/Item$Properties") }, null, null);
    }
    private static byte[] buildProxy(ClassDesc self, ClassDesc sup, ClassDesc[] ifaces, ClassDesc[] superArgs, java.util.function.Consumer<CodeBuilder> ctorTail, java.util.function.Consumer<ClassBuilder> extra) {
        ClassDesc[] ctorArgs = Arrays.copyOf(superArgs, superArgs.length + 1); ctorArgs[superArgs.length] = CD_int;
        return ClassFile.of().build(self, cb -> {
            cb.withSuperclass(sup).withFlags(ClassFile.ACC_PUBLIC);
            if (ifaces.length > 0) cb.withInterfaceSymbols(ifaces);
            cb.withField("marrowDefId", CD_int, ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL);
            cb.withMethodBody("<init>", MethodTypeDesc.of(CD_void, ctorArgs), ClassFile.ACC_PUBLIC, b -> {
                b.aload(0); for (int i = 0; i < superArgs.length; i++) b.aload(i + 1);
                b.invokespecial(sup, "<init>", MethodTypeDesc.of(CD_void, superArgs)).aload(0).iload(superArgs.length + 1).putfield(self, "marrowDefId", CD_int);
                if (ctorTail != null) ctorTail.accept(b);
                b.return_();
            });
            if (extra != null) extra.accept(cb);
        });
    }

    public void handleCommand(int op, int flags, byte[] p, Object mc, Object srv, boolean is121, long win) {
        commandsHandled++; lastCmdOp = op; if (p == null) p = new byte[0];
        Object sp = singleplayerServer(mc, is121), server = sp != null ? sp : srv;
        switch (op) {
            case CMD_SET_BLOCK -> {
                if (p.length < 16) break;
                int dim = (short) flags, x = le32(p, 0), y = le32(p, 4), z = le32(p, 8), id = le32(p, 12);
                String bid = p.length > 16 ? trimNull(new String(p, 16, p.length - 16, StandardCharsets.UTF_8)) : null;
                lastBlockX = x; lastBlockY = y; lastBlockZ = z; lastBlockId = id; lastBlockName = bid; blocksSetCount++;
                runOnServer(server, is121, () -> applyBlocks(server, dim, is121, new int[] { x }, new int[] { y }, new int[] { z }, new int[] { id }, bid, false));
            }
            case CMD_BLOCK_BATCH -> {
                int rawN = p.length >= 8 ? le32(p, 0) : 0, n = rawN > 0 ? Math.min(rawN, (p.length - 8) / 16) : 0;
                if (n <= 0) break;
                int dim = (short) flags; boolean vis = (le32(p, 4) & 1) != 0;
                int[] xs = new int[n], ys = new int[n], zs = new int[n], ids = new int[n];
                for (int i = 0; i < n; i++) { int o = 8 + i * 16; long bp = le64(p, o); xs[i] = unpackX(bp); ys[i] = unpackY(bp); zs[i] = unpackZ(bp); ids[i] = le32(p, o + 8); }
                lastBlockX = xs[n - 1]; lastBlockY = ys[n - 1]; lastBlockZ = zs[n - 1]; lastBlockId = ids[n - 1]; lastBlockName = null; blocksSetCount += n;
                runOnServer(server, is121, () -> applyBlocks(server, dim, is121, xs, ys, zs, ids, null, vis));
            }
            case CMD_CHAT -> { lastChatMsg = new String(p, StandardCharsets.UTF_8); sendClientMsg(mc, lastChatMsg, false, is121); }
            case CMD_EXEC -> {
                String raw = trimNull(new String(p, StandardCharsets.UTF_8)), fc = raw.startsWith("/") ? raw.substring(1) : raw;
                lastExecCmd = fc;
                if (!fc.isEmpty()) { if (server != null) runOnServer(server, is121, () -> runServerCmd(server, fc, is121)); else sendClientMsg(mc, fc, true, is121); }
            }
            case CMD_SOUND -> handleSound(flags, p);
            case CMD_TELEPORT -> {
                if (p.length < 24) break;
                double x = Double.longBitsToDouble(le64(p, 0)), y = Double.longBitsToDouble(le64(p, 8)), z = Double.longBitsToDouble(le64(p, 16));
                boolean hDim = p.length >= 28, hRot = p.length >= 36;
                int dim = hDim ? le32(p, 24) : 0, pid = p.length >= 40 ? le32(p, 36) : 0;
                float yaw = hRot ? Float.intBitsToFloat(le32(p, 28)) : 0f, pitch = hRot ? Float.intBitsToFloat(le32(p, 32)) : 0f;
                lastTpX = x; lastTpY = y; lastTpZ = z; lastTpDim = dim; lastTpYaw = yaw; lastTpPitch = pitch;
                if (server != null) runOnServer(server, is121, () -> teleportServer(server, x, y, z, hDim, dim, hRot, yaw, pitch, pid, is121));
                else sendClientMsg(mc, "tp @s " + x + " " + y + " " + z, true, is121);
            }
            case CMD_OPEN_SCREEN -> activeScreenId = p.length >= 4 ? le16(p, 2) : (flags != 0 ? 1 : 0);
            case CMD_PARTICLE_BATCH -> {
                if (p.length < 24) break;
                int pid = le32(p, 0), cnt = le32(p, 4), avail = (p.length - 8) / 16, dim = (short) flags;
                if (cnt <= 0) break;
                lastParticleId = pid; particleCount += (avail == 1 ? cnt : Math.min(cnt, avail));
                byte[] copy = p.clone();
                if (server != null) runOnServer(server, is121, () -> spawnParticles(server, null, dim, pid, cnt, copy, is121));
                else if (mc != null) spawnParticles(null, mc, dim, pid, cnt, copy, is121);
            }
            case CMD_SELECT_HOTBAR -> { int slot = p.length >= 4 ? le32(p, 0) : (p.length >= 1 ? (p[0] & 0xFF) : (flags & 0xFF)); if (slot >= 0 && slot <= 8) { lastHotbarSlot = slot; selectHotbar(mc, slot, is121); } }
            case CMD_DIRTY_CHUNK -> { if (p.length >= 16) { dirtyChunkCount++; markDirty(mc, le32(p, 4) >> 4, le32(p, 8) >> 4, le32(p, 12) >> 4, is121, true); } }
            case CMD_SET_PLAYER_SLOT -> { if (p.length >= 16) { int sl = Math.max(0, Math.min(40, le32(p, 0))), amt = le32(p, 4); long h = le64(p, 8); runOnServer(server, is121, () -> setPlayerSlot(server, sl, amt, h, is121)); } }
            case CMD_SET_CARRIED -> { if (p.length >= 12) { int amt = le32(p, 0); long h = le64(p, 4); runOnServer(server, is121, () -> setPlayerCarried(server, amt, h, is121)); } }
            case CMD_CONSUME_HELD -> { if (p.length >= 8) { int cnt = le32(p, 0), h = le32(p, 4); if (cnt > 0 && (h == 0 || h == 1)) runOnServer(server, is121, () -> consumeHeld(server, cnt, h, is121)); } }
            case CMD_DROP_ITEM -> { if (p.length >= 12) { int amt = le32(p, 0); long h = le64(p, 4); if (amt > 0) runOnServer(server, is121, () -> dropPlayerItem(server, amt, h, is121)); } }
            case CMD_SPAWN_WORLD_ITEM -> { if (p.length >= 36) { double x = Double.longBitsToDouble(le64(p, 0)), y = Double.longBitsToDouble(le64(p, 8)), z = Double.longBitsToDouble(le64(p, 16)); int amt = le32(p, 24), dim = (short) flags; long h = le64(p, 28); if (amt > 0 && Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)) runOnServer(server, is121, () -> spawnWorldItem(server, dim, x, y, z, amt, h, is121)); } }
            case CMD_MARK_SECTION_DIRTY -> { if (p.length >= 12) { dirtyChunkCount++; markDirty(mc, le32(p, 0), le32(p, 4), le32(p, 8), is121, false); } }
            case CMD_BAKE_ICON -> enqueueBakeIcon(p);
            case CMD_STORAGE_TRANSFER -> {
                if (p.length < 28) break;
                int dim = le32(p, 0), x = le32(p, 4), y = le32(p, 8), z = le32(p, 12), face = p[16] & 0xFF, idLen = le16(p, 18), av = p.length - 28;
                int mf = p[17] | flags; boolean sim = (mf & STORAGE_FLAG_SIMULATE) != 0, exact = (mf & STORAGE_FLAG_EXACT_META) != 0;
                int n = (idLen > 0 && idLen <= av) ? idLen : av;
                String itemId = n > 0 ? new String(p, 28, n, StandardCharsets.UTF_8) : ""; long delta = le64(p, 20);
                runOnServer(server, is121, () -> lastStorageMoved = transferVanillaContainer(resolveLevel(server, dim, is121), dim, x, y, z, face, itemId, delta, sim, exact, is121));
            }
            case CMD_CLIPBOARD -> {
                if (p.length >= 4 && p[0] == 1 && win != 0L && mc != null) try {
                    Class.forName("org.lwjgl.glfw.GLFW", false, mc.getClass().getClassLoader()).getMethod("glfwSetClipboardString", long.class, CharSequence.class)
                        .invoke(null, win, new String(p, 4, p.length - 4, StandardCharsets.UTF_8));
                } catch (Throwable ignored) {}
            }
            default -> {}
        }
    }

    private void handleSound(int flags, byte[] p) {
        if (p.length < CMD_SOUND_BYTES) return;
        long hash = le64(p, 0), vid = le64(p, 8);
        if ((flags & SOUND_STOP) != 0) { if (vid == 0L) voices.clear(); else voices.remove(vid); return; }
        boolean loop = (flags & SOUND_LOOP) != 0;
        if (vid != 0L && (loop || (flags & SOUND_UPDATE) != 0)) {
            if (!voices.containsKey(vid) && voices.size() >= MAX_VOICES) voices.remove(voices.keySet().iterator().next());
            voices.put(vid, new Voice(vid, hash, Float.intBitsToFloat(le32(p, 16)), Float.intBitsToFloat(le32(p, 20)), Float.intBitsToFloat(le32(p, 24)), le16(p, 28) / 256f, le16(p, 30) / 256f, loop));
        }
        soundCount++;
    }

    public boolean enqueueBakeIcon(byte[] p) {
        if (p == null || p.length < 8) return false;
        int cell = le16(p, 0); if (cell >= BAKE_ICON_CAP) return false;
        pendingBakes.put(cell, new BakeReq(cell, p[2] & 0xFF, p[3] & 0xFF, le32(p, 4), p.length > 8 ? new String(p, 8, p.length - 8, StandardCharsets.UTF_8) : ""));
        return true;
    }

    public int flushIconBakes(ClassLoader cl, Object mc, boolean is121) {
        if (pendingBakes.isEmpty()) { rt.frame.set(INT_LE, OFF_OUT_FLAGS, rt.frame.get(INT_LE, OFF_OUT_FLAGS) & ~OUT_BAKE_ICONS); return 0; }
        int done = 0, prevFbo = 0, prevTex = 0; boolean prevScis = false, useGl = ensureItemSheetGl(cl); int[] prevVp = null;
        try {
            if (useGl) {
                prevFbo = (int) mGetInt.invoke(null, 0x8CA6); prevTex = (int) mGetInt.invoke(null, 0x8069); prevScis = (boolean) mIsEn.invoke(null, 0x0C11);
                prevVp = new int[4]; mGetIntV.invoke(null, 0x0BA2, prevVp);
                mBindFbo.invoke(null, 0x8D40, itemSheetFbo); mEn.invoke(null, 0x0C11); mClearCol.invoke(null, 0f, 0f, 0f, 0f);
            }
            for (BakeReq req : pendingBakes.values()) {
                int cell = req.cell();
                if (useGl) { int tx = (cell & 15) * CELL_SIZE, ty = ((cell >>> 4) & 15) * CELL_SIZE; mVp.invoke(null, tx, ty, CELL_SIZE, CELL_SIZE); mScis.invoke(null, tx, ty, CELL_SIZE, CELL_SIZE); mClear.invoke(null, 0x4000); }
                bakedMask[cell >>> 6] |= (1L << (cell & 63)); done++;
            }
        } catch (Throwable ignored) {}
        finally {
            if (useGl) try {
                if (!prevScis) mDis.invoke(null, 0x0C11);
                if (prevVp != null) mVp.invoke(null, prevVp[0], prevVp[1], prevVp[2], prevVp[3]);
                mBindTex.invoke(null, 0x0DE1, prevTex); mBindFbo.invoke(null, 0x8D40, prevFbo);
            } catch (Throwable ignored) {}
            pendingBakes.clear();
        }
        bakedCount = Long.bitCount(bakedMask[0]) + Long.bitCount(bakedMask[1]) + Long.bitCount(bakedMask[2]) + Long.bitCount(bakedMask[3]);
        rt.frame.set(INT_LE, HF_ITEM_SHEET_TEX, itemSheetTex); rt.frame.set(INT_LE, HF_ITEM_SHEET_GEN, ++itemSheetGen);
        rt.frame.set(SHORT_LE, HF_BAKE_ICON_COUNT, (short) bakedCount); rt.frame.set(SHORT_LE, HF_BAKE_ICON_CAP, (short) BAKE_ICON_CAP);
        rt.frame.set(INT_LE, OFF_OUT_FLAGS, rt.frame.get(INT_LE, OFF_OUT_FLAGS) & ~OUT_BAKE_ICONS);
        return done;
    }

    private boolean ensureItemSheetGl(ClassLoader cl) {
        if (glChecked) return glReady && itemSheetTex != 0;
        glChecked = true; if (cl == null) return false;
        try {
            Class<?> g11 = Class.forName("org.lwjgl.opengl.GL11", false, cl), g30 = Class.forName("org.lwjgl.opengl.GL30", false, cl);
            mGenTex = g11.getMethod("glGenTextures"); mBindTex = g11.getMethod("glBindTexture", int.class, int.class);
            mTexParam = g11.getMethod("glTexParameteri", int.class, int.class, int.class);
            mTexImg = g11.getMethod("glTexImage2D", int.class, int.class, int.class, int.class, int.class, int.class, int.class, int.class, ByteBuffer.class);
            mGetInt = g11.getMethod("glGetInteger", int.class); mGetIntV = g11.getMethod("glGetIntegerv", int.class, int[].class);
            mIsEn = g11.getMethod("glIsEnabled", int.class); mEn = g11.getMethod("glEnable", int.class); mDis = g11.getMethod("glDisable", int.class);
            mVp = g11.getMethod("glViewport", int.class, int.class, int.class, int.class); mScis = g11.getMethod("glScissor", int.class, int.class, int.class, int.class);
            mClearCol = g11.getMethod("glClearColor", float.class, float.class, float.class, float.class); mClear = g11.getMethod("glClear", int.class);
            mGenFbo = g30.getMethod("glGenFramebuffers"); mBindFbo = g30.getMethod("glBindFramebuffer", int.class, int.class);
            mFboTex = g30.getMethod("glFramebufferTexture2D", int.class, int.class, int.class, int.class, int.class); mCheckFbo = g30.getMethod("glCheckFramebufferStatus", int.class);
            int pf = (int) mGetInt.invoke(null, 0x8CA6), pt = (int) mGetInt.invoke(null, 0x8069), tex = (int) mGenTex.invoke(null), fbo = (int) mGenFbo.invoke(null);
            mBindTex.invoke(null, 0x0DE1, tex);
            mTexParam.invoke(null, 0x0DE1, 0x2801, 0x2600); mTexParam.invoke(null, 0x0DE1, 0x2800, 0x2600);
            mTexParam.invoke(null, 0x0DE1, 0x2802, 0x812F); mTexParam.invoke(null, 0x0DE1, 0x2803, 0x812F);
            mTexImg.invoke(null, 0x0DE1, 0, 0x8058, SHEET_SIZE, SHEET_SIZE, 0, 0x1908, 0x1401, null);
            mBindFbo.invoke(null, 0x8D40, fbo); mFboTex.invoke(null, 0x8D40, 0x8CE0, 0x0DE1, tex, 0);
            boolean ok = ((int) mCheckFbo.invoke(null, 0x8D40)) == 0x8CD5;
            mBindFbo.invoke(null, 0x8D40, pf); mBindTex.invoke(null, 0x0DE1, pt);
            if (ok && tex != 0 && fbo != 0) { itemSheetTex = tex; itemSheetFbo = fbo; glReady = true; }
        } catch (Throwable ignored) {}
        return glReady;
    }

    // Transfers items into (signedDelta > 0) or out of (signedDelta < 0) a vanilla Container or WorldlyContainer.
    // Returns signed count moved (or simulated). Calls setChanged only when !simulate && moved != 0.
    public long transferVanillaContainer(Object level, int dim, int x, int y, int z, int face, String itemIdStr, long signedDelta, boolean simulate) {
        return transferVanillaContainer(level, dim, x, y, z, face, itemIdStr, signedDelta, simulate, false);
    }
    public long transferVanillaContainer(Object level, int dim, int x, int y, int z, int face, String itemIdStr, long signedDelta, boolean simulate, boolean exactMeta) {
        if (level == null || signedDelta == 0L) return 0L;
        ClassLoader cl = level.getClass().getClassLoader(); boolean is121 = false;
        try { Class.forName("net.minecraft.world.Container", false, cl); } catch (ClassNotFoundException e) {
            try { Class.forName("bqk", false, cl); is121 = true; } catch (ClassNotFoundException e2) { return 0L; }
        }
        return transferVanillaContainer(level, dim, x, y, z, face, itemIdStr, signedDelta, simulate, exactMeta, is121);
    }

    private long transferVanillaContainer(Object level, int dim, int x, int y, int z, int face, String itemIdStr, long signedDelta, boolean simulate, boolean exactMeta, boolean is121) {
        boolean insert = signedDelta > 0L; String rawId = itemIdStr != null ? itemIdStr.trim() : "";
        if (level == null || signedDelta == 0L || (insert && rawId.isEmpty())) return 0L;
        try {
            ClassLoader cl = level.getClass().getClassLoader();
            Class<?> contC = c(cl, is121, "bqk", "net.minecraft.world.Container"), wContC = c(cl, is121, "brd", "net.minecraft.world.WorldlyContainer");
            Class<?> posC = c(cl, is121, "jd", "net.minecraft.core.BlockPos"); Object pos = posC.getConstructor(int.class, int.class, int.class).newInstance(x, y, z);
            Object cont = null;
            try {
                Class<?> lvlC = c(cl, is121, "dcw", "net.minecraft.world.level.Level");
                if (lvlC.isInstance(level)) cont = c(cl, is121, "drh", "net.minecraft.world.level.block.entity.HopperBlockEntity").getMethod(is121 ? "a" : "getContainerAt", lvlC, posC).invoke(null, level, pos);
            } catch (Throwable ignored) {}
            if (cont == null) { Object be = level.getClass().getMethod(is121 ? "c_" : "getBlockEntity", posC).invoke(level, pos); if (contC.isInstance(be)) cont = be; }
            int size = cont != null ? (int) contC.getMethod(is121 ? "b" : "getContainerSize").invoke(cont) : 0;
            if (size <= 0) return 0L;
            Class<?> dirC = c(cl, is121, "ji", "net.minecraft.core.Direction");
            Object dir = (face >= 0 && face <= 5) ? dirC.getMethod(is121 ? "a" : "from3DDataValue", int.class).invoke(null, face) : null;
            boolean worldly = wContC.isInstance(cont) && dir != null;
            int[] slots = worldly ? (int[]) wContC.getMethod(is121 ? "a" : "getSlotsForFace", dirC).invoke(cont, dir) : new int[size];
            if (slots == null || slots.length == 0) return 0L;
            if (!worldly) for (int i = 0; i < size; i++) slots[i] = i;
            Object targetItem = null;
            if (!rawId.isEmpty()) {
                String norm = rawId.indexOf(':') < 0 ? ("minecraft:" + rawId) : rawId;
                if ("minecraft:air".equals(norm)) return 0L;
                Class<?> regC = c(cl, is121, "jz", "net.minecraft.core.Registry"), idC = c(cl, is121, "akr", "net.minecraft.resources.Identifier");
                Object itmReg = c(cl, is121, "lt", "net.minecraft.core.registries.BuiltInRegistries").getField(is121 ? "g" : "ITEM").get(null);
                Object rid = idC.getMethod(is121 ? "c" : "tryParse", String.class).invoke(null, norm);
                if (rid == null || !(boolean) regC.getMethod(is121 ? "d" : "containsKey", idC).invoke(itmReg, rid)) return 0L;
                targetItem = regC.getMethod(is121 ? "a" : "getValue", idC).invoke(itmReg, rid);
                if (targetItem == null) return 0L;
            }
            Class<?> stkC = c(cl, is121, "cuq", "net.minecraft.world.item.ItemStack");
            Method mGet = contC.getMethod(is121 ? "a" : "getItem", int.class), mEmpty = stkC.getMethod(is121 ? "e" : "isEmpty"), mCnt = stkC.getMethod(is121 ? "H" : "getCount");
            int moved = 0;
            if (insert) {
                Constructor<?> cStk = stkC.getConstructor(c(cl, is121, "dcv", "net.minecraft.world.level.ItemLike"), int.class);
                Object probe = cStk.newInstance(targetItem, 1); if ((boolean) mEmpty.invoke(probe)) return 0L;
                Method mPlace = contC.getMethod(is121 ? "b" : "canPlaceItem", int.class, stkC), mPlaceF = worldly ? wContC.getMethod(is121 ? "a" : "canPlaceItemThroughFace", int.class, stkC, dirC) : null;
                Method mMax = contC.getMethod(is121 ? "e_" : "getMaxStackSize", stkC), mSame = stkC.getMethod(is121 ? "c" : "isSameItemSameComponents", stkC, stkC);
                Method mSetCnt = stkC.getMethod(is121 ? "e" : "setCount", int.class), mSet = contC.getMethod(is121 ? "a" : "setItem", int.class, stkC);
                int rem = (int) Math.min(signedDelta, Integer.MAX_VALUE);
                for (int pass = 0; pass < 2 && rem > 0; pass++) for (int slot : slots) {
                    if (rem <= 0) break; if (slot < 0 || slot >= size) continue;
                    Object cur = mGet.invoke(cont, slot); boolean empty = cur == null || (boolean) mEmpty.invoke(cur);
                    if ((pass == 0 && empty) || (pass == 1 && !empty) || !(boolean) mPlace.invoke(cont, slot, probe) || (worldly && !(boolean) mPlaceF.invoke(cont, slot, probe, dir))) continue;
                    int maxStk = (int) mMax.invoke(cont, probe); if (maxStk <= 0) continue;
                    if (pass == 0) {
                        if (!(boolean) mSame.invoke(null, cur, probe)) continue;
                        int have = (int) mCnt.invoke(cur), add = Math.min(rem, maxStk - have); if (add <= 0) continue;
                        if (!simulate) mSetCnt.invoke(cur, have + add); moved += add; rem -= add;
                    } else { int add = Math.min(rem, maxStk); if (!simulate) mSet.invoke(cont, slot, cStk.newInstance(targetItem, add)); moved += add; rem -= add; }
                }
            } else {
                Method mItm = stkC.getMethod(is121 ? "g" : "getItem"), mRem = contC.getMethod(is121 ? "a" : "removeItem", int.class, int.class);
                Method mTakeF = worldly ? wContC.getMethod(is121 ? "b" : "canTakeItemThroughFace", int.class, stkC, dirC) : null;
                // Wire payload carries item_id only (no component patch), so exactMeta skips stacks whose components differ from an unpatched stack.
                Constructor<?> cStk = exactMeta ? stkC.getConstructor(c(cl, is121, "dcv", "net.minecraft.world.level.ItemLike"), int.class) : null;
                Method mSame = exactMeta ? stkC.getMethod(is121 ? "c" : "isSameItemSameComponents", stkC, stkC) : null;
                Object probe = (exactMeta && targetItem != null) ? cStk.newInstance(targetItem, 1) : null;
                int rem = signedDelta == Long.MIN_VALUE ? Integer.MAX_VALUE : (int) Math.min(-signedDelta, Integer.MAX_VALUE);
                for (int slot : slots) {
                    if (rem <= 0) break; if (slot < 0 || slot >= size) continue;
                    Object cur = mGet.invoke(cont, slot); if (cur == null || (boolean) mEmpty.invoke(cur)) continue;
                    Object ci = mItm.invoke(cur);
                    if ((targetItem != null && !Objects.equals(ci, targetItem)) || (worldly && !(boolean) mTakeF.invoke(cont, slot, cur, dir))) continue;
                    if (exactMeta) {
                        Object cmp = probe != null ? probe : cStk.newInstance(ci, 1);
                        if (!(boolean) mSame.invoke(null, cur, cmp)) continue;
                        if (probe == null) probe = cmp;
                    }
                    if (targetItem == null) targetItem = ci;
                    int take = Math.min(rem, (int) mCnt.invoke(cur)); if (take <= 0) continue;
                    if (!simulate) { Object got = mRem.invoke(cont, slot, take); take = (got != null && !(boolean) mEmpty.invoke(got)) ? (int) mCnt.invoke(got) : 0; }
                    moved += take; rem -= take;
                }
            }
            if (!simulate && moved != 0) contC.getMethod(is121 ? "e" : "setChanged").invoke(cont);
            return insert ? (long) moved : -(long) moved;
        } catch (Throwable ignored) { return 0L; }
    }

    private static Object resolveLevel(Object srv, int dim, boolean is121) {
        if (srv == null) return null;
        try {
            if (dim == 0) return srv.getClass().getMethod(is121 ? "I" : "overworld").invoke(srv);
            if (srv.getClass().getMethod(is121 ? "K" : "getAllLevels").invoke(srv) instanceof Iterable<?> it) for (Object lvl : it) {
                Object rk = lvl.getClass().getMethod(is121 ? "af" : "dimension").invoke(lvl), id = rk != null ? rk.getClass().getMethod(is121 ? "a" : "identifier").invoke(rk) : null;
                if (encodeDimId(id != null ? id.toString() : null) == dim) return lvl;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private void runOnServer(Object srv, boolean is121, Runnable task) {
        if (srv == null) return;
        boolean same = false; try { same = Boolean.TRUE.equals(srv.getClass().getMethod(is121 ? "bx" : "isSameThread").invoke(srv)); } catch (Throwable ignored) {}
        if (srv instanceof Executor ex && !same) { serverQueuedCount++; ex.execute(task); } else task.run();
    }
    private static String trimNull(String s) { int z = s.indexOf('\0'); return (z >= 0 ? s.substring(0, z) : s).trim(); }
    private void applyBlocks(Object srv, int dim, boolean is121, int[] xs, int[] ys, int[] zs, int[] ids, String blkId, boolean vis) {
        Object lvl = resolveLevel(srv, dim, is121); if (lvl == null) return;
        try {
            ClassLoader cl = lvl.getClass().getClassLoader();
            Class<?> posC = c(cl, is121, "jd", "net.minecraft.core.BlockPos"), stC = c(cl, is121, "dtc", "net.minecraft.world.level.block.state.BlockState");
            Constructor<?> cPos = posC.getConstructor(int.class, int.class, int.class);
            Method mRem = lvl.getClass().getMethod(is121 ? "a" : "removeBlock", posC, boolean.class), mSet = lvl.getClass().getMethod(is121 ? "a" : "setBlock", posC, stC, int.class);
            String norm = (blkId != null && !blkId.isEmpty()) ? (blkId.indexOf(':') < 0 ? ("minecraft:" + blkId) : blkId) : null;
            for (int i = 0; i < xs.length; i++) {
                Object pos = cPos.newInstance(xs[i], ys[i], zs[i]);
                if (norm != null ? "minecraft:air".equals(norm) : ids[i] == 0) { mRem.invoke(lvl, pos, false); continue; }
                Object st = resolveBlockState(cl, is121, ids[i], norm); if (st != null) mSet.invoke(lvl, pos, st, vis ? 2 : 3);
            }
        } catch (Throwable ignored) {}
    }
    private Object resolveBlockState(ClassLoader cl, boolean is121, int id, String norm) throws Throwable {
        Class<?> blkC = c(cl, is121, "dfy", "net.minecraft.world.level.block.Block"); Method mDef = blkC.getMethod(is121 ? "o" : "defaultBlockState");
        if (norm != null) {
            Object blk = blocksById.get(norm);
            if (blk == null) {
                Class<?> regC = c(cl, is121, "jz", "net.minecraft.core.Registry"), idC = c(cl, is121, "akr", "net.minecraft.resources.Identifier");
                Object reg = c(cl, is121, "lt", "net.minecraft.core.registries.BuiltInRegistries").getField(is121 ? "e" : "BLOCK").get(null);
                Object rid = idC.getMethod(is121 ? "c" : "tryParse", String.class).invoke(null, norm);
                if (rid != null && (boolean) regC.getMethod(is121 ? "d" : "containsKey", idC).invoke(reg, rid)) blk = regC.getMethod(is121 ? "a" : "getValue", idC).invoke(reg, rid);
            }
            return blk != null ? mDef.invoke(blk) : null;
        }
        Object blk = blocksByDef.get(id); if (blk != null) return mDef.invoke(blk);
        Object st = null; try { st = blkC.getMethod(is121 ? "a" : "stateById", int.class).invoke(null, id); } catch (Throwable ignored) {}
        if (st != null || id <= 0) return st;
        Object reg = c(cl, is121, "lt", "net.minecraft.core.registries.BuiltInRegistries").getField(is121 ? "e" : "BLOCK").get(null);
        blk = c(cl, is121, "jr", "net.minecraft.core.IdMap").getMethod(is121 ? "a" : "byId", int.class).invoke(reg, id);
        return blk != null ? mDef.invoke(blk) : null;
    }
    private void spawnParticles(Object srv, Object mc, int dim, int partId, int cnt, byte[] p, boolean is121) {
        try {
            Object t = srv != null ? resolveLevel(srv, dim, is121) : mc.getClass().getField(is121 ? "r" : "level").get(mc); if (t == null) return;
            ClassLoader cl = t.getClass().getClassLoader(); Class<?> poC = c(cl, is121, "lk", "net.minecraft.core.particles.ParticleOptions");
            Object reg = c(cl, is121, "lt", "net.minecraft.core.registries.BuiltInRegistries").getField(is121 ? "i" : "PARTICLE_TYPE").get(null);
            if (particleCl != cl && reg instanceof Iterable<?> it) {
                particleCl = cl; particlesByHash.clear(); Method mKey = c(cl, is121, "jz", "net.minecraft.core.Registry").getMethod(is121 ? "b" : "getKey", Object.class);
                for (Object e : it) if (poC.isInstance(e)) { Object k = mKey.invoke(reg, e); if (k != null) particlesByHash.put((int) xxh64(k.toString()), e); }
            }
            Object opts = particlesByHash.get(partId);
            if (opts == null && partId >= 0) { Object r = c(cl, is121, "jr", "net.minecraft.core.IdMap").getMethod(is121 ? "a" : "byId", int.class).invoke(reg, partId); if (poC.isInstance(r)) opts = r; }
            if (opts == null) return;
            int av = (p.length - 8) / 16, n = av == 1 ? 1 : Math.min(cnt, av), burst = av == 1 ? Math.min(cnt, 256) : 1;
            Method m = srv != null ? t.getClass().getMethod(is121 ? "a" : "sendParticles", poC, double.class, double.class, double.class, int.class, double.class, double.class, double.class, double.class)
                : t.getClass().getMethod(is121 ? "a" : "addParticle", poC, double.class, double.class, double.class, double.class, double.class, double.class);
            for (int i = 0; i < n; i++) {
                int o = 8 + i * 16; double x = Float.intBitsToFloat(le32(p, o)), y = Float.intBitsToFloat(le32(p, o + 4)), z = Float.intBitsToFloat(le32(p, o + 8));
                if (srv != null) m.invoke(t, opts, x, y, z, burst, 0d, 0d, 0d, 0d); else m.invoke(t, opts, x, y, z, 0d, 0d, 0d);
            }
        } catch (Throwable ignored) {}
    }
    public static boolean selectHotbar(Object mc, int slot, boolean is121) {
        if (mc == null || slot < 0 || slot > 8) return false;
        try {
            Object pl = mc.getClass().getField(is121 ? "s" : "player").get(mc), inv = pl != null ? pl.getClass().getMethod(is121 ? "fY" : "getInventory").invoke(pl) : null;
            if (inv == null) return false;
            if (is121) inv.getClass().getField("k").setInt(inv, slot); else inv.getClass().getMethod("setSelectedSlot", int.class).invoke(inv, slot);
            return true;
        } catch (Throwable ignored) { return false; }
    }
    private static void markDirty(Object mc, int sx, int sy, int sz, boolean is121, boolean neighbors) {
        if (mc != null) try {
            Object lr = mc.getClass().getField(is121 ? "f" : "levelRenderer").get(mc);
            if (lr != null) lr.getClass().getMethod(neighbors ? (is121 ? "a" : "setSectionDirtyWithNeighbors") : (is121 ? "b" : "setSectionDirty"), int.class, int.class, int.class).invoke(lr, sx, sy, sz);
        } catch (Throwable ignored) {}
    }
    static Object findServerPlayer(Object srv, int pid, boolean is121) {
        if (srv == null) return null;
        try {
            Object plist = srv.getClass().getMethod(is121 ? "ah" : "getPlayerList").invoke(srv);
            if (plist == null || !(plist.getClass().getMethod(is121 ? "t" : "getPlayers").invoke(plist) instanceof List<?> ps) || ps.isEmpty()) return null;
            if (pid != 0) for (Object pl : ps) if (pl != null && ((Number) pl.getClass().getMethod(is121 ? "an" : "getId").invoke(pl)).intValue() == pid) return pl;
            return ps.get(0);
        } catch (Throwable ignored) { return null; }
    }
    private static void teleportServer(Object srv, double x, double y, double z, boolean hDim, int dim, boolean hRot, float yaw, float pitch, int pid, boolean is121) {
        try {
            Object sp = findServerPlayer(srv, pid, is121); if (sp == null) return;
            Object lvl = hDim ? resolveLevel(srv, dim, is121) : sp.getClass().getMethod(is121 ? "dO" : "level").invoke(sp);
            Class<?> slC = c(srv.getClass().getClassLoader(), is121, "aqu", "net.minecraft.server.level.ServerLevel"); if (lvl == null || !slC.isInstance(lvl)) return;
            float ry = hRot && Float.isFinite(yaw) ? yaw : ((Number) sp.getClass().getMethod(is121 ? "dE" : "getYRot").invoke(sp)).floatValue();
            float rp = hRot && Float.isFinite(pitch) ? Math.max(-90f, Math.min(90f, pitch)) : ((Number) sp.getClass().getMethod(is121 ? "dG" : "getXRot").invoke(sp)).floatValue();
            if (is121) sp.getClass().getMethod("a", slC, double.class, double.class, double.class, float.class, float.class).invoke(sp, lvl, x, y, z, ry, rp);
            else sp.getClass().getMethod("teleportTo", slC, double.class, double.class, double.class, Set.class, float.class, float.class, boolean.class).invoke(sp, lvl, x, y, z, Set.of(), ry, rp, true);
        } catch (Throwable ignored) {}
    }
    public void writeInteractSnapshot(Object stk, Object pl, int hand, int face, int sneak, boolean is121) {
        long hash = 0L; int count = 0;
        try {
            Object cur = stk != null ? stk : heldItem(pl, hand, is121);
            if (cur != null) {
                InvApi api = invApi(cur.getClass().getClassLoader(), is121);
                if (api.mStkEmpty == null || !Boolean.TRUE.equals(api.mStkEmpty.invoke(cur))) {
                    Object itm = api.mStkItem != null ? api.mStkItem.invoke(cur) : null;
                    int cnt = api.mStkCnt != null ? ((Number) api.mStkCnt.invoke(cur)).intValue() : 0;
                    if (itm != null && cnt > 0) { long h = itemHash(api, itm); if (h != 0L) { hash = h; count = cnt; } }
                }
            }
        } catch (Throwable ignored) {}
        rt.frame.set(LONG_LE, OFF_HELD_ITEM_HASH, hash); rt.frame.set(INT_LE, OFF_HELD_ITEM_COUNT, count);
        rt.frame.set(INT_LE, OFF_CLICKED_FACE, (face >= 0 && face <= 5) ? face : -1);
        rt.frame.set(INT_LE, OFF_INTERACT_FLAGS, (sneak != 0 ? INTERACT_FLAG_SNEAKING : 0) | ((hand & 1) != 0 ? INTERACT_FLAG_OFFHAND : 0));
    }
    public boolean syncServerPlayerInv(Object srv, boolean is121) { return syncPlayerInv(findServerPlayer(srv, 0, is121), is121); }
    public boolean syncPlayerInv(Object player, boolean is121) {
        if (player == null) return false;
        try {
            Object inv = callOpt0(player, is121 ? "fY" : "getInventory"); if (inv == null) return false;
            Method mGet = optM(inv.getClass(), is121 ? "a" : "getItem", int.class); if (mGet == null) return false;
            Method mSz = optM(inv.getClass(), is121 ? "b" : "getContainerSize");
            int sz = mSz != null ? Math.min(41, Math.max(0, ((Number) mSz.invoke(inv)).intValue())) : 41;
            InvApi api = invApi(player.getClass().getClassLoader(), is121);
            Object menu = getFieldObj(player, is121 ? "cd" : "containerMenu"); if (menu == null) menu = getFieldObj(player, is121 ? "cc" : "inventoryMenu");
            Object carried = menu != null ? callOpt0(menu, is121 ? "g" : "getCarried") : null;
            synchronized (invLock) {
                boolean changed = false; MemorySegment buf = rt.playerInv;
                for (int i = 0; i < 41; i++) changed |= writeInvSlot(api, buf, i, i < sz ? mGet.invoke(inv, i) : null);
                changed |= writeInvSlot(api, buf, 41, carried);
                if (changed) { VarHandle.releaseFence(); rt.frame.set(INT_LE, OFF_PLAYER_INV_GEN, ++playerInvGen); }
                return changed;
            }
        } catch (Throwable ignored) { return false; }
    }
    private boolean writeInvSlot(InvApi api, MemorySegment buf, int slot, Object stk) {
        long hash = 0L, meta = 0L; int count = 0, max = 0;
        if (stk != null) try {
            if (api.mStkEmpty == null || !Boolean.TRUE.equals(api.mStkEmpty.invoke(stk))) {
                Object itm = api.mStkItem != null ? api.mStkItem.invoke(stk) : null;
                int cnt = api.mStkCnt != null ? ((Number) api.mStkCnt.invoke(stk)).intValue() : 0;
                if (itm != null && cnt > 0) {
                    long h = itemHash(api, itm);
                    if (h != 0L) {
                        hash = h; count = cnt;
                        max = api.mStkMax != null ? ((Number) api.mStkMax.invoke(stk)).intValue() : 64;
                        if (api.mStkPatch != null) {
                            Object patch = api.mStkPatch.invoke(stk);
                            if (patch != null && patch != api.emptyPatch && (api.mPatchEmpty == null || !Boolean.TRUE.equals(api.mPatchEmpty.invoke(patch)))) {
                                long mh = Integer.toUnsignedLong(patch.hashCode()); meta = mh == 0L ? 1L : mh;
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        long off = slot * PLAYER_INV_STRIDE;
        if (buf.get(LONG_LE, off) == hash && buf.get(INT_LE, off + 8L) == count && buf.get(INT_LE, off + 12L) == max && buf.get(LONG_LE, off + 16L) == meta) return false;
        buf.set(LONG_LE, off, hash); buf.set(INT_LE, off + 8L, count); buf.set(INT_LE, off + 12L, max); buf.set(LONG_LE, off + 16L, meta);
        return true;
    }
    private void setPlayerSlot(Object srv, int slot, int amt, long hash, boolean is121) {
        try {
            Object sp = findServerPlayer(srv, 0, is121); if (sp == null) return;
            Object inv = callOpt0(sp, is121 ? "fY" : "getInventory"); if (inv == null) return;
            Method mSz = optM(inv.getClass(), is121 ? "b" : "getContainerSize");
            if (mSz != null && slot >= ((Number) mSz.invoke(inv)).intValue()) return;
            InvApi api = invApi(sp.getClass().getClassLoader(), is121);
            Object stk = buildStack(api, is121, hash, amt, true); if (stk == null || api.stkC == null) return;
            Method mSet = optM(inv.getClass(), is121 ? "a" : "setItem", int.class, api.stkC); if (mSet == null) return;
            mSet.invoke(inv, slot, stk); broadcastMenus(sp, is121); syncPlayerInv(sp, is121);
        } catch (Throwable ignored) {}
    }
    private void setPlayerCarried(Object srv, int amt, long hash, boolean is121) {
        try {
            Object sp = findServerPlayer(srv, 0, is121); if (sp == null) return;
            Object menu = getFieldObj(sp, is121 ? "cd" : "containerMenu"); if (menu == null) menu = getFieldObj(sp, is121 ? "cc" : "inventoryMenu");
            if (menu == null) return;
            InvApi api = invApi(sp.getClass().getClassLoader(), is121);
            Object stk = buildStack(api, is121, hash, amt, true); if (stk == null || api.stkC == null) return;
            Method mSet = optM(menu.getClass(), is121 ? "b" : "setCarried", api.stkC); if (mSet == null) return;
            mSet.invoke(menu, stk); callOpt0(menu, is121 ? "d" : "broadcastChanges"); syncPlayerInv(sp, is121);
        } catch (Throwable ignored) {}
    }
    private void consumeHeld(Object srv, int cnt, int hand, boolean is121) {
        try {
            Object sp = findServerPlayer(srv, 0, is121); if (sp == null) return;
            if (Boolean.TRUE.equals(callOpt0(sp, is121 ? "fL" : "hasInfiniteMaterials")) || Boolean.TRUE.equals(callOpt0(sp, is121 ? "f" : "isCreative"))) return;
            Object stk = heldItem(sp, hand, is121); if (stk == null) return;
            InvApi api = invApi(stk.getClass().getClassLoader(), is121);
            if ((api.mStkEmpty != null && Boolean.TRUE.equals(api.mStkEmpty.invoke(stk))) || api.mStkCnt == null || api.mStkShrink == null) return;
            int have = ((Number) api.mStkCnt.invoke(stk)).intValue(); if (have <= 0) return;
            api.mStkShrink.invoke(stk, Math.min(cnt, have)); broadcastMenus(sp, is121); syncPlayerInv(sp, is121);
        } catch (Throwable ignored) {}
    }
    private void dropPlayerItem(Object srv, int amt, long hash, boolean is121) {
        try {
            Object sp = findServerPlayer(srv, 0, is121); if (sp == null) return;
            InvApi api = invApi(sp.getClass().getClassLoader(), is121);
            Object stk = buildStack(api, is121, hash, amt, false); if (stk == null || api.stkC == null) return;
            Method mDrop = optM(sp.getClass(), is121 ? "a" : "drop", api.stkC, boolean.class);
            if (mDrop != null) mDrop.invoke(sp, stk, Boolean.FALSE);
        } catch (Throwable ignored) {}
    }
    private void spawnWorldItem(Object srv, int dim, double x, double y, double z, int amt, long hash, boolean is121) {
        try {
            Object lvl = resolveLevel(srv, dim, is121); if (lvl == null) return;
            ClassLoader cl = lvl.getClass().getClassLoader(); InvApi api = invApi(cl, is121);
            Object stk = buildStack(api, is121, hash, amt, false); if (stk == null || api.stkC == null) return;
            Class<?> lvlC = c(cl, is121, "dcw", "net.minecraft.world.level.Level"), ieC = c(cl, is121, "cjh", "net.minecraft.world.entity.item.ItemEntity"), entC = c(cl, is121, "bsr", "net.minecraft.world.entity.Entity");
            Object ie = ieC.getConstructor(lvlC, double.class, double.class, double.class, api.stkC).newInstance(lvl, x, y, z, stk);
            Method mDelay = optM(ieC, is121 ? "b" : "setPickUpDelay", int.class); if (mDelay != null) mDelay.invoke(ie, 10);
            lvl.getClass().getMethod(is121 ? "b" : "addFreshEntity", entC).invoke(lvl, ie);
        } catch (Throwable ignored) {}
    }
    private static void broadcastMenus(Object sp, boolean is121) {
        String bn = is121 ? "d" : "broadcastChanges";
        Object im = getFieldObj(sp, is121 ? "cc" : "inventoryMenu"), cm = getFieldObj(sp, is121 ? "cd" : "containerMenu");
        if (im != null) callOpt0(im, bn);
        if (cm != null && cm != im) callOpt0(cm, bn);
    }
    private static Object heldItem(Object pl, int hand, boolean is121) {
        return pl != null ? callOpt0(pl, (hand & 1) != 0 ? (is121 ? "eU" : "getOffhandItem") : (is121 ? "eT" : "getMainHandItem")) : null;
    }
    private Object buildStack(InvApi api, boolean is121, long hash, int amt, boolean allowEmpty) throws Throwable {
        if (amt <= 0) return allowEmpty ? api.emptyStk : null;
        Object item = resolveItemByHash(api.cl, is121, hash); if (item == null || api.cStk == null) return null;
        Object probe = api.cStk.newInstance(item, 1);
        if (api.mStkEmpty != null && Boolean.TRUE.equals(api.mStkEmpty.invoke(probe))) return allowEmpty ? api.emptyStk : null;
        int max = api.mStkMax != null ? Math.max(1, ((Number) api.mStkMax.invoke(probe)).intValue()) : 64;
        int clamped = Math.min(amt, max);
        return clamped == 1 ? probe : api.cStk.newInstance(item, clamped);
    }
    public Object resolveItemByHash(ClassLoader cl, boolean is121, long hash) {
        if (hash == 0L) return null;
        Object hit = itemsByHash.get(hash); if (hit != null || cl == null) return hit;
        InvApi api = invApi(cl, is121);
        if (api.itmReg != null && api.mRegKey != null && itemHashCl != cl && api.itmReg instanceof Iterable<?> it) synchronized (invLock) {
            if (itemHashCl != cl) {
                itemsByHash.clear(); hashByItem.clear();
                for (var e : itemsById.entrySet()) { long h = xxh64(e.getKey()); itemsByHash.put(h, e.getValue()); hashByItem.put(e.getValue(), h); }
                for (Object e : it) try { Object k = api.mRegKey.invoke(api.itmReg, e); if (k != null) { long h = xxh64(k.toString()); itemsByHash.put(h, e); hashByItem.put(e, h); } } catch (Throwable ignored) {}
                itemHashCl = cl;
            }
        }
        return itemsByHash.get(hash);
    }
    private long itemHash(InvApi api, Object itm) {
        Long cached = hashByItem.get(itm); if (cached != null) return cached;
        if (api.itmReg == null || api.mRegKey == null) return 0L;
        try {
            Object k = api.mRegKey.invoke(api.itmReg, itm); if (k == null) return 0L;
            long h = xxh64(k.toString()); hashByItem.put(itm, h); itemsByHash.put(h, itm); return h;
        } catch (Throwable ignored) { return 0L; }
    }
    private InvApi invApi(ClassLoader cl, boolean is121) {
        InvApi cur = cachedInvApi; if (cur != null && cur.cl == cl && cur.is121 == is121) return cur;
        Class<?> regC = optC(cl, is121, "jz", "net.minecraft.core.Registry"), birC = optC(cl, is121, "lt", "net.minecraft.core.registries.BuiltInRegistries");
        Class<?> stkC = optC(cl, is121, "cuq", "net.minecraft.world.item.ItemStack"), ilC = optC(cl, is121, "dcv", "net.minecraft.world.level.ItemLike");
        Class<?> patC = optC(cl, is121, "kn", "net.minecraft.core.component.DataComponentPatch");
        Object reg = birC != null ? getStaticObj(birC, is121 ? "g" : "ITEM") : null;
        Object empty = stkC != null ? getStaticObj(stkC, is121 ? "l" : "EMPTY") : null;
        Object emptyP = patC != null ? getStaticObj(patC, is121 ? "a" : "EMPTY") : null;
        Constructor<?> cStk = null; if (stkC != null && ilC != null) try { cStk = stkC.getConstructor(ilC, int.class); } catch (Throwable ignored) {}
        InvApi next = new InvApi(cl, is121, reg, empty, emptyP, stkC, cStk,
            regC != null ? optM(regC, is121 ? "b" : "getKey", Object.class) : null,
            stkC != null ? optM(stkC, is121 ? "e" : "isEmpty") : null, stkC != null ? optM(stkC, is121 ? "g" : "getItem") : null,
            stkC != null ? optM(stkC, is121 ? "H" : "getCount") : null, stkC != null ? optM(stkC, is121 ? "j" : "getMaxStackSize") : null,
            stkC != null ? optM(stkC, is121 ? "h" : "shrink", int.class) : null, stkC != null ? optM(stkC, is121 ? "d" : "getComponentsPatch") : null,
            patC != null ? optM(patC, is121 ? "d" : "isEmpty") : null);
        cachedInvApi = next; return next;
    }
    private static Class<?> optC(ClassLoader cl, boolean v121, String a, String b) { if (cl == null) return null; try { return Class.forName(v121 ? a : b, true, cl); } catch (Throwable ignored) { return null; } }
    private static Method optM(Class<?> c, String n, Class<?>... ps) { try { Method m = c.getMethod(n, ps); m.setAccessible(true); return m; } catch (Throwable ignored) { return null; } }
    private static Object callOpt0(Object o, String n) { if (o == null) return null; try { Method m = optM(o.getClass(), n); return m != null ? m.invoke(o) : null; } catch (Throwable ignored) { return null; } }
    private static Object getFieldObj(Object o, String n) { if (o == null) return null; try { Field f = o.getClass().getField(n); f.setAccessible(true); return f.get(o); } catch (Throwable ignored) { return null; } }
    private static Object getStaticObj(Class<?> c, String n) { try { Field f = c.getField(n); f.setAccessible(true); return f.get(null); } catch (Throwable ignored) { return null; } }
    static Object singleplayerServer(Object mc, boolean is121) { if (mc == null) return null; try { return mc.getClass().getMethod(is121 ? "V" : "getSingleplayerServer").invoke(mc); } catch (Throwable ignored) { return null; } }
    private boolean runServerCmd(Object srv, String cmd, boolean is121) {
        if (srv == null) return false;
        try {
            Class<?> cssC = c(srv.getClass().getClassLoader(), is121, "et", "net.minecraft.commands.CommandSourceStack");
            Object cmds = srv.getClass().getMethod(is121 ? "aH" : "getCommands").invoke(srv), src = cssC.getMethod(is121 ? "a" : "withSuppressedOutput").invoke(srv.getClass().getMethod(is121 ? "aI" : "createCommandSourceStack").invoke(srv));
            cmds.getClass().getMethod(is121 ? "a" : "performPrefixedCommand", cssC, String.class).invoke(cmds, src, cmd);
            serverExecCount++; return true;
        } catch (Throwable ignored) { return false; }
    }
    private static void sendClientMsg(Object mc, String text, boolean cmd, boolean is121) {
        if (mc != null && text != null && !text.isEmpty()) try { Object conn = mc.getClass().getMethod(is121 ? "L" : "getConnection").invoke(mc); if (conn != null) conn.getClass().getMethod(cmd ? (is121 ? "c" : "sendCommand") : (is121 ? "b" : "sendChat"), String.class).invoke(conn, text); } catch (Throwable ignored) {}
    }
    private static Class<?> c(ClassLoader cl, boolean v121, String a, String b) throws ClassNotFoundException { return Class.forName(v121 ? a : b, true, cl); }
    private static ClassDesc cd(boolean v121, String a, String b) { return ClassDesc.ofInternalName(v121 ? a : b); }
}
