package com.marrow.host;

import java.lang.classfile.*;
import java.lang.constant.*;
import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.ToIntFunction;
import static com.marrow.host.ClotContentReader.*;
import static com.marrow.host.HostAbi.*;
import static java.lang.constant.ConstantDescs.*;

// Generic Block/Item/BlockItem proxy generator, CmdRing dispatcher, and lazy 1024x1024 uItemSheet baker.
public final class ContentBridge {
    private static final ClassDesc CD_BRIDGE = ClassDesc.of("com.marrow.bridge.MarrowBridge");
    private static final int MAX_VOICES = 64, SHEET_SIZE = 1024, CELL_SIZE = 64;

    public record BakeReq(int cell, int kind, int flags, int metaId, String itemId) {}
    private record Voice(long id, long hash, float x, float y, float z, float vol, float pitch, boolean loop) {}

    private final NativeRuntime rt;
    private final Map<Integer, Object> blocksByDef = new ConcurrentHashMap<>();
    private final Map<String, Object> blocksById = new ConcurrentHashMap<>(), itemsById = new ConcurrentHashMap<>();
    private final Map<Long, Voice> voices = new LinkedHashMap<>();
    private final Map<Integer, BakeReq> pendingBakes = new LinkedHashMap<>();
    private final long[] bakedMask = new long[4];
    private volatile ContentPack pack = EMPTY;
    private boolean registered, glChecked, glReady;
    private int itemSheetFbo, itemSheetTex, itemSheetGen;
    public int commandsHandled, lastCmdOp, dirtyChunkCount, soundCount, bakedCount, activeScreenId;
    public String lastExecCmd, lastChatMsg;
    public double lastTpX, lastTpY, lastTpZ;
    public long lastStorageMoved;
    private Method mGenTex, mBindTex, mTexParam, mTexImg, mGenFbo, mBindFbo, mFboTex, mCheckFbo;
    private Method mGetInt, mGetIntV, mIsEn, mEn, mDis, mVp, mScis, mClearCol, mClear;

    public ContentBridge(NativeRuntime rt) { this.rt = rt; }
    public ContentPack pack() { return pack; }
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
            Method mIId = is121 ? null : ipC.getMethod("setId", rkC), mUseB = is121 ? null : ipC.getMethod("useBlockDescriptionPrefix");
            for (BlockEntry b : loaded.blocks()) {
                if (b.id().isEmpty()) continue;
                Object rid = mId.invoke(null, b.id()); if ((boolean) mHas.invoke(blkReg, rid)) continue;
                Object props = mOf.invoke(null); mStr.invoke(props, b.hardness(), b.blastRes());
                if (b.lightLevel() > 0) { int lv = b.lightLevel(); mLt.invoke(props, (ToIntFunction<Object>) s -> lv); }
                if ((b.flags() & BLK_OPAQUE) == 0) mNo.invoke(props);
                if ((b.flags() & BLK_REQUIRES_TOOL) != 0) mRt.invoke(props);
                Object key = is121 ? rid : mRk.invoke(null, rkB, rid); if (!is121) mBId.invoke(props, key);
                Object blk = cBlk.newInstance(props, b.defId()); mReg.invoke(null, blkReg, key, blk);
                Object st = mDefSt.invoke(blk); if ((int) mStId.invoke(stMap, st) < 0) mStAdd.invoke(stMap, st);
                blocksByDef.put(b.defId(), blk); blocksById.put(b.id(), blk); nBlk++;
            }
            for (ItemEntry it : loaded.items()) {
                if (it.id().isEmpty()) continue;
                Object rid = mId.invoke(null, it.id()); if ((boolean) mHas.invoke(itmReg, rid)) continue;
                Object props = ipC.getConstructor().newInstance();
                if (it.durability() > 0) mDur.invoke(props, it.durability()); else if (it.maxStack() > 0) mStk.invoke(props, Math.min(99, it.maxStack()));
                if ((it.flags() & ITEM_FIREPROOF) != 0) mFire.invoke(props);
                Object key = is121 ? rid : mRk.invoke(null, rkI, rid); if (!is121) mIId.invoke(props, key);
                Object blk = (it.category() == ITEM_CAT_BLOCK) ? blocksById.getOrDefault(it.id(), blocksByDef.get(it.blockId())) : null;
                Object item; if (blk != null) { if (!is121) mUseB.invoke(props); item = cBi.newInstance(blk, props, it.defId()); } else item = cItm.newInstance(props, it.defId());
                mReg.invoke(null, itmReg, key, item); itemsById.put(it.id(), item); nItm++;
            }
            if (nBlk + nItm > 0) System.out.println("[Marrow] registered content: blocks=" + nBlk + " items=" + nItm);
        } catch (Throwable t) { System.err.println("[Marrow] content registration failed: " + t); }
        rt.dispatchIfActive(HOOK_REGISTER_CONTENT);
    }

    public static byte[] generateProxyBlock(boolean is121) {
        ClassDesc sup = cd(is121, "dfy", "net/minecraft/world/level/block/Block"), prop = cd(is121, "dtb$d", "net/minecraft/world/level/block/state/BlockBehaviour$Properties");
        ClassDesc cont = cd(is121, "brd", "net/minecraft/world/WorldlyContainer"), self = ClassDesc.of("com.marrow.host.MarrowProxyBlock");
        return buildProxy(self, sup, new ClassDesc[] { cd(is121, "bre", "net/minecraft/world/WorldlyContainerHolder") }, new ClassDesc[] { prop }, cb ->
            cb.withMethodBody(is121 ? "a" : "getContainer", MethodTypeDesc.of(cont, cd(is121, "dtc", "net/minecraft/world/level/block/state/BlockState"),
                cd(is121, "dcx", "net/minecraft/world/level/LevelAccessor"), cd(is121, "jd", "net/minecraft/core/BlockPos")), ClassFile.ACC_PUBLIC, b ->
                b.aload(0).getfield(self, "marrowDefId", CD_int).aload(1).aload(2).aload(3)
                 .invokestatic(CD_BRIDGE, "getProxyContainer", MethodTypeDesc.of(CD_Object, CD_int, CD_Object, CD_Object, CD_Object)).checkcast(cont).areturn()));
    }
    public static byte[] generateProxyItem(boolean is121) {
        return buildProxy(ClassDesc.of("com.marrow.host.MarrowProxyItem"), cd(is121, "cul", "net/minecraft/world/item/Item"),
            new ClassDesc[0], new ClassDesc[] { cd(is121, "cul$a", "net/minecraft/world/item/Item$Properties") }, null);
    }
    public static byte[] generateProxyBlockItem(boolean is121) {
        return buildProxy(ClassDesc.of("com.marrow.host.MarrowProxyBlockItem"), cd(is121, "cso", "net/minecraft/world/item/BlockItem"),
            new ClassDesc[0], new ClassDesc[] { cd(is121, "dfy", "net/minecraft/world/level/block/Block"), cd(is121, "cul$a", "net/minecraft/world/item/Item$Properties") }, null);
    }
    private static byte[] buildProxy(ClassDesc self, ClassDesc sup, ClassDesc[] ifaces, ClassDesc[] superArgs, java.util.function.Consumer<ClassBuilder> extra) {
        ClassDesc[] ctorArgs = Arrays.copyOf(superArgs, superArgs.length + 1); ctorArgs[superArgs.length] = CD_int;
        return ClassFile.of().build(self, cb -> {
            cb.withSuperclass(sup).withFlags(ClassFile.ACC_PUBLIC);
            if (ifaces.length > 0) cb.withInterfaceSymbols(ifaces);
            cb.withField("marrowDefId", CD_int, ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL);
            cb.withMethodBody("<init>", MethodTypeDesc.of(CD_void, ctorArgs), ClassFile.ACC_PUBLIC, b -> {
                b.aload(0); for (int i = 0; i < superArgs.length; i++) b.aload(i + 1);
                b.invokespecial(sup, "<init>", MethodTypeDesc.of(CD_void, superArgs)).aload(0).iload(superArgs.length + 1).putfield(self, "marrowDefId", CD_int).return_();
            });
            if (extra != null) extra.accept(cb);
        });
    }

    public void handleCommand(int op, int flags, byte[] p, Object mc, Object srv, boolean is121, long win) {
        commandsHandled++; lastCmdOp = op;
        Object server = srv != null ? srv : singleplayerServer(mc, is121);
        switch (op) {
            case CMD_SET_BLOCK -> { if (p.length >= 16) setBlock(server, is121, le32(p, 0), le32(p, 4), le32(p, 8), le32(p, 12), false); }
            case CMD_BLOCK_BATCH -> {
                if (p.length >= 8) {
                    int n = Math.min(le32(p, 0), (p.length - 8) / 16); boolean vis = (le32(p, 4) & 1) != 0;
                    for (int i = 0; i < n; i++) { int o = 8 + i * 16; long pos = le64(p, o); setBlock(server, is121, unpackX(pos), unpackY(pos), unpackZ(pos), le32(p, o + 8), vis); }
                }
            }
            case CMD_CHAT -> { lastChatMsg = new String(p, StandardCharsets.UTF_8); sendClientMsg(mc, lastChatMsg, false, is121); }
            case CMD_EXEC -> {
                String cmd = new String(p, StandardCharsets.UTF_8).trim(); if (cmd.startsWith("/")) cmd = cmd.substring(1);
                lastExecCmd = cmd; if (!cmd.isEmpty() && !runServerCmd(server, cmd, is121)) sendClientMsg(mc, cmd, true, is121);
            }
            case CMD_SOUND -> handleSound(flags, p);
            case CMD_TELEPORT -> {
                if (p.length >= 24) {
                    lastTpX = Double.longBitsToDouble(le64(p, 0)); lastTpY = Double.longBitsToDouble(le64(p, 8)); lastTpZ = Double.longBitsToDouble(le64(p, 16));
                    teleport(mc, server, lastTpX, lastTpY, lastTpZ, is121);
                }
            }
            case CMD_OPEN_SCREEN -> { if (p.length >= 4) activeScreenId = le16(p, 2); }
            case CMD_DIRTY_CHUNK -> { if (p.length >= 16) { dirtyChunkCount++; markDirty(mc, le32(p, 4) >> 4, le32(p, 8) >> 4, le32(p, 12) >> 4, is121); } }
            case CMD_BAKE_ICON -> enqueueBakeIcon(p);
            // Payload (28 B LE header + UTF-8 item id): dim:i32 @0, x/y/z:i32 @4..12,
            // face:u8 @16, simFlags:u8 @17 (bit 0 = simulate), idLen:u16 @18, signedDelta:i64 @20, itemId @28.
            case CMD_STORAGE_TRANSFER -> {
                if (p.length >= 28) {
                    int dim = le32(p, 0), x = le32(p, 4), y = le32(p, 8), z = le32(p, 12), face = p[16] & 0xFF, idLen = le16(p, 18);
                    boolean sim = ((p[17] | flags) & 1) != 0;
                    int avail = p.length - 28, n = (idLen > 0 && idLen <= avail) ? idLen : avail;
                    String itemId = n > 0 ? new String(p, 28, n, StandardCharsets.UTF_8) : "";
                    lastStorageMoved = transferVanillaContainer(resolveLevel(server, dim, is121), dim, x, y, z, face, itemId, le64(p, 20), sim, is121);
                }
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
        if (level == null || signedDelta == 0L) return 0L;
        ClassLoader cl = level.getClass().getClassLoader(); boolean is121 = false;
        try { Class.forName("net.minecraft.world.Container", false, cl); } catch (ClassNotFoundException e) {
            try { Class.forName("bqk", false, cl); is121 = true; } catch (ClassNotFoundException e2) { return 0L; }
        }
        return transferVanillaContainer(level, dim, x, y, z, face, itemIdStr, signedDelta, simulate, is121);
    }

    private long transferVanillaContainer(Object level, int dim, int x, int y, int z, int face, String itemIdStr, long signedDelta, boolean simulate, boolean is121) {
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
                int rem = signedDelta == Long.MIN_VALUE ? Integer.MAX_VALUE : (int) Math.min(-signedDelta, Integer.MAX_VALUE);
                for (int slot : slots) {
                    if (rem <= 0) break; if (slot < 0 || slot >= size) continue;
                    Object cur = mGet.invoke(cont, slot); if (cur == null || (boolean) mEmpty.invoke(cur)) continue;
                    Object ci = mItm.invoke(cur);
                    if ((targetItem != null && !Objects.equals(ci, targetItem)) || (worldly && !(boolean) mTakeF.invoke(cont, slot, cur, dir))) continue;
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

    private void setBlock(Object srv, boolean is121, int x, int y, int z, int id, boolean vis) {
        if (srv == null) return;
        try {
            ClassLoader cl = srv.getClass().getClassLoader(); Object lvl = srv.getClass().getMethod(is121 ? "I" : "overworld").invoke(srv);
            if (lvl == null) return;
            Class<?> posC = c(cl, is121, "jd", "net.minecraft.core.BlockPos"); Object pos = posC.getConstructor(int.class, int.class, int.class).newInstance(x, y, z);
            if (id == 0) { lvl.getClass().getMethod(is121 ? "a" : "removeBlock", posC, boolean.class).invoke(lvl, pos, false); return; }
            Class<?> blkC = c(cl, is121, "dfy", "net.minecraft.world.level.block.Block"), stC = c(cl, is121, "dtc", "net.minecraft.world.level.block.state.BlockState");
            Object blk = blocksByDef.get(id), st = blk != null ? blkC.getMethod(is121 ? "o" : "defaultBlockState").invoke(blk) : blkC.getMethod(is121 ? "a" : "stateById", int.class).invoke(null, id);
            if (st != null) lvl.getClass().getMethod(is121 ? "a" : "setBlock", posC, stC, int.class).invoke(lvl, pos, st, vis ? 2 : 3);
        } catch (Throwable ignored) {}
    }

    private static void markDirty(Object mc, int sx, int sy, int sz, boolean is121) {
        if (mc != null) try { Object lr = mc.getClass().getField(is121 ? "f" : "levelRenderer").get(mc); if (lr != null) lr.getClass().getMethod(is121 ? "a" : "setSectionDirtyWithNeighbors", int.class, int.class, int.class).invoke(lr, sx, sy, sz); } catch (Throwable ignored) {}
    }
    private static void teleport(Object mc, Object srv, double x, double y, double z, boolean is121) {
        try {
            if (mc != null) { Object pl = mc.getClass().getField(is121 ? "s" : "player").get(mc); if (pl != null) { pl.getClass().getMethod(is121 ? "c" : "teleportTo", double.class, double.class, double.class).invoke(pl, x, y, z); return; } }
            if (srv != null) runServerCmd(srv, "tp @p " + x + " " + y + " " + z, is121);
        } catch (Throwable ignored) {}
    }
    private static Object singleplayerServer(Object mc, boolean is121) { if (mc == null) return null; try { return mc.getClass().getMethod(is121 ? "V" : "getSingleplayerServer").invoke(mc); } catch (Throwable ignored) { return null; } }
    private static boolean runServerCmd(Object srv, String cmd, boolean is121) {
        if (srv == null) return false;
        try {
            Object cmds = srv.getClass().getMethod(is121 ? "aH" : "getCommands").invoke(srv), src = srv.getClass().getMethod(is121 ? "aI" : "createCommandSourceStack").invoke(srv);
            cmds.getClass().getMethod(is121 ? "a" : "performPrefixedCommand", c(srv.getClass().getClassLoader(), is121, "et", "net.minecraft.commands.CommandSourceStack"), String.class).invoke(cmds, src, cmd);
            return true;
        } catch (Throwable ignored) { return false; }
    }
    private static void sendClientMsg(Object mc, String text, boolean cmd, boolean is121) {
        if (mc != null && text != null && !text.isEmpty()) try { Object conn = mc.getClass().getMethod(is121 ? "L" : "getConnection").invoke(mc); if (conn != null) conn.getClass().getMethod(cmd ? (is121 ? "c" : "sendCommand") : (is121 ? "b" : "sendChat"), String.class).invoke(conn, text); } catch (Throwable ignored) {}
    }
    private static Class<?> c(ClassLoader cl, boolean v121, String a, String b) throws ClassNotFoundException { return Class.forName(v121 ? a : b, true, cl); }
    private static ClassDesc cd(boolean v121, String a, String b) { return ClassDesc.ofInternalName(v121 ? a : b); }
}
