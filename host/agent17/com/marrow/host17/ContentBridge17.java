package com.marrow.host17;

import com.marrow.bridge.MarrowBridge;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;

import static com.marrow.host17.Host17Abi.*;

/**
 * Pure Java 8 {@code MCNT} v1 decoder, vanilla 1.7.10 {@code Block}/{@code Item}
 * proxy registrar, and server-thread command executor.
 *
 * <p>Because 1.7.10 {@code Item.getItemFromBlock(Block)} ({@code adb.a(aji)}) looks up
 * {@code adb.d(aji.b(block))}, every custom block shares its numeric ID with its
 * {@code ItemBlock}. Free block IDs are allocated from {@code 176..255},
 * {@code 423..2255}, and {@code 2268..4095} (skipping vanilla blocks {@code 0..175}
 * and vanilla items {@code 256..422}, {@code 2256..2267}). Standalone items use
 * {@code 4096..31999}.
 */
public final class ContentBridge17 {
    public static final int MCNT_MAGIC = 0x4D434E54;
    public static final int MCNT_VERSION = 1;
    public static final int TABLE_COUNT = 16;
    public static final int HEADER_BYTES = 64;
    public static final int DIR_ENTRY_BYTES = 16;
    public static final int HEADER_AND_DIR_BYTES = 320;
    public static final int CONTENT_FLAG_BLOCK_SHAPES = 1 << 1;
    public static final int MSHP_MAGIC = 0x4D534850;
    public static final int MSHP_HEADER_BYTES = 16;
    public static final int MSHP_STRIDE = 16;
    public static final int TBL_BLOCK = 0;
    public static final int TBL_ITEM = 1;
    public static final int[] EXPECTED_STRIDES = { 48, 88, 56, 48, 56, 40, 32, 32, 40, 40, 64, 48, 32, 32, 56, 32 };
    public static final int BLK_OPAQUE = 2;
    public static final int RENDER_TRANSLUCENT = 2;
    public static final int ITEM_GLINT = 2;
    public static final int ITEM_CAT_BLOCK = 10;

    public static final class BlockEntry {
        public final int defId;
        public final long idHash;
        public final String id;
        public final float hardness;
        public final float blastRes;
        public final int lightLevel;
        public final int renderLayer;
        public final int flags;
        public final double[] shapeBox;

        public BlockEntry(int defId, long idHash, String id, float hardness, float blastRes,
                int lightLevel, int renderLayer, int flags, double[] shapeBox) {
            this.defId = defId;
            this.idHash = idHash;
            this.id = id;
            this.hardness = hardness;
            this.blastRes = blastRes;
            this.lightLevel = lightLevel;
            this.renderLayer = renderLayer;
            this.flags = flags;
            this.shapeBox = shapeBox;
        }
    }

    public static final class ItemEntry {
        public final int defId;
        public final long idHash;
        public final String id;
        public final int maxStack;
        public final int durability;
        public final int category;
        public final int flags;
        public final int blockId;

        public ItemEntry(int defId, long idHash, String id, int maxStack, int durability,
                int category, int flags, int blockId) {
            this.defId = defId;
            this.idHash = idHash;
            this.id = id;
            this.maxStack = maxStack;
            this.durability = durability;
            this.category = category;
            this.flags = flags;
            this.blockId = blockId;
        }
    }

    public static final class ContentPack {
        public final BlockEntry[] blocks;
        public final ItemEntry[] items;

        public ContentPack(BlockEntry[] blocks, ItemEntry[] items) {
            this.blocks = blocks;
            this.items = items;
        }

        public boolean isEmpty() {
            return blocks.length == 0 && items.length == 0;
        }

        public Set<String> namespaces() {
            Set<String> ns = new LinkedHashSet<String>();
            for (BlockEntry b : blocks) {
                addNs(ns, b.id);
            }
            for (ItemEntry it : items) {
                addNs(ns, it.id);
            }
            return ns;
        }

        private static void addNs(Set<String> ns, String id) {
            int c = id != null ? id.indexOf(':') : -1;
            if (c > 0) {
                ns.add(id.substring(0, c));
            }
        }
    }

    public static final ContentPack EMPTY = new ContentPack(new BlockEntry[0], new ItemEntry[0]);

    public interface IdOccupancy {
        boolean isUsed(int id);
    }

    public interface ServerTask {
        void run(Object server);
    }

    private final Host17Runtime rt;
    private final ConcurrentLinkedQueue<ServerTask> serverQueue = new ConcurrentLinkedQueue<ServerTask>();
    private final Map<Integer, Integer> defToBlockNumericId = new HashMap<Integer, Integer>();
    private final Map<Integer, Object> defToBlockObj = new HashMap<Integer, Object>();
    private volatile ContentPack cachedPack;
    private boolean blocksRegistered;
    private boolean itemsRegistered;
    private Class<?> proxyBlockClass;
    private Class<?> proxyItemClass;
    private Class<?> proxyBlockItemClass;

    // Telemetry exposed for self-tests.
    public int commandsHandled;
    public int lastCmdOp;
    public int lastBlockX, lastBlockY, lastBlockZ, lastBlockId, blocksSetCount;
    public String lastBlockName, lastChatMsg, lastExecCmd;
    public double lastTpX, lastTpY, lastTpZ;
    public int lastTpDim, activeScreenId;
    public int lastHotbarSlot = -1;
    public int registeredBlockCount, registeredItemCount;

    public ContentBridge17(Host17Runtime rt) {
        this.rt = rt;
    }

    public synchronized ContentPack pack() {
        if (cachedPack != null) {
            return cachedPack;
        }
        if (rt == null || !rt.isBound() || !rt.hasClot()) {
            return cachedPack = EMPTY;
        }
        try {
            cachedPack = parseMcnt(rt.queryBytes(QUERY_CLOT_SECTION, SECT_CONTENT_DEFS));
        } catch (IllegalArgumentException e) {
            System.err.println("[Marrow17] invalid MCNT section: " + e.getMessage());
            cachedPack = EMPTY;
        }
        return cachedPack;
    }

    public static ContentPack parseMcnt(byte[] raw) {
        if (raw == null || raw.length == 0) {
            return EMPTY;
        }
        if (raw.length < 4) {
            throw new IllegalArgumentException("truncated");
        }
        if (le32(raw, 0) != MCNT_MAGIC) {
            throw new IllegalArgumentException("bad magic");
        }
        if (raw.length < HEADER_AND_DIR_BYTES) {
            throw new IllegalArgumentException("truncated header");
        }
        if (le32(raw, 4) != MCNT_VERSION) {
            throw new IllegalArgumentException("bad version");
        }
        int hdrFlags = le32(raw, 8);
        if (le32(raw, 12) != TABLE_COUNT) {
            throw new IllegalArgumentException("bad table count");
        }
        long total = le64(raw, 16);
        long poolOff = Integer.toUnsignedLong(le32(raw, 24));
        long poolLen = Integer.toUnsignedLong(le32(raw, 28));
        if (total < HEADER_AND_DIR_BYTES || total > raw.length) {
            throw new IllegalArgumentException("bad total length");
        }
        checkRange(poolOff, poolLen, total, "pool");
        long maxEnd = poolLen > 0L ? poolOff + poolLen : HEADER_AND_DIR_BYTES;
        int[] tOff = new int[TABLE_COUNT];
        int[] tCnt = new int[TABLE_COUNT];
        for (int t = 0; t < TABLE_COUNT; t++) {
            int base = HEADER_BYTES + t * DIR_ENTRY_BYTES;
            long off = Integer.toUnsignedLong(le32(raw, base));
            long cnt = Integer.toUnsignedLong(le32(raw, base + 4));
            int stride = le32(raw, base + 8);
            if (stride != EXPECTED_STRIDES[t]) {
                throw new IllegalArgumentException("bad stride at table " + t);
            }
            if (cnt > 1000000L) {
                throw new IllegalArgumentException("table too large: " + t);
            }
            checkRange(off, cnt * stride, total, "table " + t);
            if (cnt > 0L) {
                maxEnd = Math.max(maxEnd, off + cnt * stride);
            }
            tOff[t] = (int) off;
            tCnt[t] = (int) cnt;
        }
        double[][] shapes = new double[tCnt[TBL_BLOCK]][];
        if ((hdrFlags & CONTENT_FLAG_BLOCK_SHAPES) != 0) {
            parseShapes(raw, total, maxEnd, shapes);
        }
        int po = (int) poolOff;
        int pl = (int) poolLen;
        BlockEntry[] blocks = new BlockEntry[tCnt[TBL_BLOCK]];
        for (int i = 0; i < blocks.length; i++) {
            int a = tOff[TBL_BLOCK] + i * 48;
            blocks[i] = new BlockEntry(
                i,
                le64(raw, a),
                poolStr(raw, po, pl, le32(raw, a + 8), le32(raw, a + 12)),
                Float.intBitsToFloat(le32(raw, a + 16)),
                Float.intBitsToFloat(le32(raw, a + 20)),
                raw[a + 24] & 0xFF,
                raw[a + 26] & 0xFF,
                le32(raw, a + 32),
                shapes[i]
            );
        }
        ItemEntry[] items = new ItemEntry[tCnt[TBL_ITEM]];
        for (int i = 0; i < items.length; i++) {
            int a = tOff[TBL_ITEM] + i * 88;
            items[i] = new ItemEntry(
                i,
                le64(raw, a),
                poolStr(raw, po, pl, le32(raw, a + 8), le32(raw, a + 12)),
                le16(raw, a + 16),
                le32(raw, a + 20),
                raw[a + 25] & 0xFF,
                le32(raw, a + 60),
                le32(raw, a + 72)
            );
        }
        return new ContentPack(blocks, items);
    }

    private static void parseShapes(byte[] raw, long total, long maxEnd, double[][] shapes) {
        long extOff = Integer.toUnsignedLong(le32(raw, HEADER_BYTES + 12));
        if (extOff < maxEnd || extOff > total || MSHP_HEADER_BYTES > total - extOff) {
            throw new IllegalArgumentException("mshp out of bounds");
        }
        int base = (int) extOff;
        if (le32(raw, base) != MSHP_MAGIC) {
            throw new IllegalArgumentException("bad mshp magic");
        }
        long scnt = Integer.toUnsignedLong(le32(raw, base + 4));
        if (le32(raw, base + 8) != MSHP_STRIDE) {
            throw new IllegalArgumentException("bad mshp stride");
        }
        if (scnt > shapes.length || scnt * MSHP_STRIDE > total - (extOff + MSHP_HEADER_BYTES)) {
            throw new IllegalArgumentException("mshp body out of bounds");
        }
        long bodyOff = extOff + MSHP_HEADER_BYTES;
        long prev = -1L;
        for (int i = 0; i < scnt; i++) {
            int e = (int) (bodyOff + (long) i * MSHP_STRIDE);
            long idx = Integer.toUnsignedLong(le32(raw, e));
            if (idx >= shapes.length || idx <= prev) {
                throw new IllegalArgumentException("bad mshp block index");
            }
            prev = idx;
            shapes[(int) idx] = unpackShapeU48(le64(raw, e + 8));
        }
    }

    public static double[] unpackShapeU48(long packed) {
        int x0 = Math.min((int) (packed & 0xFFL), 16);
        int y0 = Math.min((int) ((packed >>> 8) & 0xFFL), 16);
        int z0 = Math.min((int) ((packed >>> 16) & 0xFFL), 16);
        int x1 = 16 - Math.min((int) ((packed >>> 24) & 0xFFL), 16);
        int y1 = 16 - Math.min((int) ((packed >>> 32) & 0xFFL), 16);
        int z1 = 16 - Math.min((int) ((packed >>> 40) & 0xFFL), 16);
        return new double[] {
            Math.min(x0, x1), Math.min(y0, y1), Math.min(z0, z1),
            Math.max(x0, x1), Math.max(y0, y1), Math.max(z0, z1)
        };
    }

    private static void checkRange(long off, long len, long total, String name) {
        if ((len > 0L && (off < HEADER_AND_DIR_BYTES || off > total || len > total - off))
                || (len == 0L && off != 0L && (off < HEADER_AND_DIR_BYTES || off > total))) {
            throw new IllegalArgumentException(name + " out of bounds");
        }
    }

    private static String poolStr(byte[] raw, int po, int pl, int off, int len) {
        if (len <= 0 || off < 0 || off > pl || len > pl - off) {
            return "";
        }
        return new String(raw, po + off, len, StandardCharsets.UTF_8);
    }

    /** Allocates the next free 1.7.10 block ID (skipping vanilla item IDs 256..422 and 2256..2267). */
    public static int allocateBlockId(IdOccupancy blockUsed, IdOccupancy itemUsed) {
        int[][] ranges = { { 176, 255 }, { 423, 2255 }, { 2268, 4095 } };
        for (int[] r : ranges) {
            for (int id = r[0]; id <= r[1]; id++) {
                if ((blockUsed == null || !blockUsed.isUsed(id)) && (itemUsed == null || !itemUsed.isUsed(id))) {
                    return id;
                }
            }
        }
        return -1;
    }

    /** Allocates the next free 1.7.10 standalone item ID ({@code 4096..31999}). */
    public static int allocateItemId(IdOccupancy itemUsed) {
        for (int id = 4096; id <= 31999; id++) {
            if (itemUsed == null || !itemUsed.isUsed(id)) {
                return id;
            }
        }
        return -1;
    }

    public synchronized void registerBlocks(ClassLoader loader) {
        if (blocksRegistered || loader == null) {
            return;
        }
        ContentPack p = pack();
        if (p.blocks.length == 0) {
            blocksRegistered = true;
            return;
        }
        try {
            Class<?> blkCls = Class.forName("aji", true, loader);
            Class<?> itemCls = Class.forName("adb", true, loader);
            Class<?> regCls = Class.forName("cw", true, loader);
            Class<?> matCls = Class.forName("awt", true, loader);
            Class<?> tabCls = Class.forName("abt", true, loader);
            final Object blkReg = blkCls.getField("c").get(null);
            final Object itemReg = itemCls.getField("e").get(null);
            final Method mHasId = regCls.getMethod("b", int.class);
            Method mHasKey = regCls.getMethod("b", String.class);
            Method mPut = regCls.getMethod("a", int.class, String.class, Object.class);

            Method mHard = blkCls.getDeclaredMethod("c", float.class); mHard.setAccessible(true);
            Method mRes = blkCls.getDeclaredMethod("b", float.class); mRes.setAccessible(true);
            Method mLight = blkCls.getDeclaredMethod("a", float.class); mLight.setAccessible(true);
            Method mName = blkCls.getMethod("c", String.class);
            Method mTex = blkCls.getDeclaredMethod("d", String.class); mTex.setAccessible(true);
            Method mBounds = blkCls.getDeclaredMethod("a", float.class, float.class, float.class, float.class, float.class, float.class);
            mBounds.setAccessible(true);
            Method mTab = blkCls.getMethod("a", tabCls);

            Object matRock = matCls.getField("e").get(null);
            Object matGlass = matCls.getField("s").get(null);
            Object defaultTab = tabCls.getField("b").get(null);

            if (proxyBlockClass == null) {
                proxyBlockClass = defineClass(loader, "com.marrow.host17.MarrowProxyBlock17",
                    ClassFilePatcher.generateProxyBlock17());
            }
            Constructor<?> ctor = proxyBlockClass.getConstructor(matCls, int.class, boolean.class, int.class);

            IdOccupancy bUsed = new IdOccupancy() {
                @Override public boolean isUsed(int id) { return callHasId(mHasId, blkReg, id) || isReservedVanillaItem(id); }
            };
            IdOccupancy iUsed = new IdOccupancy() {
                @Override public boolean isUsed(int id) { return callHasId(mHasId, itemReg, id); }
            };

            for (BlockEntry e : p.blocks) {
                if (e.id == null || e.id.isEmpty() || Boolean.TRUE.equals(mHasKey.invoke(blkReg, e.id))) {
                    continue;
                }
                int numId = allocateBlockId(bUsed, iUsed);
                if (numId < 0) {
                    System.err.println("[Marrow17] exhausted 1.7.10 block IDs at " + e.id);
                    break;
                }
                boolean opaque = (e.flags & BLK_OPAQUE) != 0 && e.renderLayer == 0;
                int pass = e.renderLayer == RENDER_TRANSLUCENT ? 1 : 0;
                Object mat = e.renderLayer == RENDER_TRANSLUCENT ? matGlass : matRock;
                Object blk = ctor.newInstance(mat, Integer.valueOf(e.defId), Boolean.valueOf(opaque), Integer.valueOf(pass));
                if (Float.isFinite(e.hardness)) {
                    mHard.invoke(blk, Float.valueOf(e.hardness));
                }
                if (Float.isFinite(e.blastRes)) {
                    mRes.invoke(blk, Float.valueOf(e.blastRes));
                }
                if (e.lightLevel > 0) {
                    mLight.invoke(blk, Float.valueOf(Math.min(15, e.lightLevel) / 15f));
                }
                mName.invoke(blk, e.id.replace(':', '.'));
                mTex.invoke(blk, e.id);
                if (e.shapeBox != null && e.shapeBox.length == 6) {
                    double[] s = e.shapeBox;
                    mBounds.invoke(blk,
                        Float.valueOf((float) (s[0] / 16.0)), Float.valueOf((float) (s[1] / 16.0)),
                        Float.valueOf((float) (s[2] / 16.0)), Float.valueOf((float) (s[3] / 16.0)),
                        Float.valueOf((float) (s[4] / 16.0)), Float.valueOf((float) (s[5] / 16.0)));
                    MarrowBridge.registerBlockShape(e.defId, s[0], s[1], s[2], s[3], s[4], s[5]);
                }
                mTab.invoke(blk, defaultTab);
                mPut.invoke(blkReg, Integer.valueOf(numId), e.id, blk);
                defToBlockNumericId.put(Integer.valueOf(e.defId), Integer.valueOf(numId));
                defToBlockObj.put(Integer.valueOf(e.defId), blk);
                registeredBlockCount++;
            }
            blocksRegistered = true;
            if (registeredBlockCount > 0) {
                System.out.println("[Marrow17] registered " + registeredBlockCount + " proxy blocks");
            }
        } catch (Throwable t) {
            System.err.println("[Marrow17] registerBlocks failed: " + t);
        }
    }

    public synchronized void registerItems(ClassLoader loader) {
        if (itemsRegistered || loader == null) {
            return;
        }
        ContentPack p = pack();
        if (p.blocks.length == 0 && p.items.length == 0) {
            itemsRegistered = true;
            return;
        }
        try {
            Class<?> blkCls = Class.forName("aji", true, loader);
            Class<?> itemCls = Class.forName("adb", true, loader);
            Class<?> regCls = Class.forName("cw", true, loader);
            Class<?> tabCls = Class.forName("abt", true, loader);
            final Object itemReg = itemCls.getField("e").get(null);
            final Method mHasId = regCls.getMethod("b", int.class);
            Method mHasKey = regCls.getMethod("b", String.class);
            Method mPut = regCls.getMethod("a", int.class, String.class, Object.class);

            Method mStack = itemCls.getMethod("e", int.class);
            Method mDmg = itemCls.getDeclaredMethod("f", int.class); mDmg.setAccessible(true);
            Method mName = itemCls.getMethod("c", String.class);
            Method mTex = itemCls.getDeclaredMethod("f", String.class); mTex.setAccessible(true);
            Method mTab = itemCls.getMethod("a", tabCls);
            Object defaultTab = tabCls.getField("f").get(null);

            if (proxyBlockItemClass == null) {
                proxyBlockItemClass = defineClass(loader, "com.marrow.host17.MarrowProxyBlockItem17",
                    ClassFilePatcher.generateProxyBlockItem17());
            }
            Constructor<?> biCtor = proxyBlockItemClass.getConstructor(blkCls, int.class);

            for (BlockEntry b : p.blocks) {
                Integer numId = defToBlockNumericId.get(Integer.valueOf(b.defId));
                Object blkObj = defToBlockObj.get(Integer.valueOf(b.defId));
                if (numId != null && blkObj != null && !callHasId(mHasId, itemReg, numId.intValue())) {
                    Object bi = biCtor.newInstance(blkObj, Integer.valueOf(b.defId));
                    mPut.invoke(itemReg, numId, b.id, bi);
                    registeredItemCount++;
                }
            }

            if (proxyItemClass == null && p.items.length > 0) {
                proxyItemClass = defineClass(loader, "com.marrow.host17.MarrowProxyItem17",
                    ClassFilePatcher.generateProxyItem17());
            }
            Constructor<?> itCtor = proxyItemClass != null
                ? proxyItemClass.getConstructor(int.class, boolean.class) : null;

            IdOccupancy iUsed = new IdOccupancy() {
                @Override public boolean isUsed(int id) { return callHasId(mHasId, itemReg, id); }
            };

            for (ItemEntry it : p.items) {
                if (itCtor == null || it.id == null || it.id.isEmpty()) {
                    continue;
                }
                if (it.category == ITEM_CAT_BLOCK && defToBlockNumericId.containsKey(Integer.valueOf(it.blockId))) {
                    continue;
                }
                if (Boolean.TRUE.equals(mHasKey.invoke(itemReg, it.id))) {
                    continue;
                }
                int numId = allocateItemId(iUsed);
                if (numId < 0) {
                    System.err.println("[Marrow17] exhausted 1.7.10 item IDs at " + it.id);
                    break;
                }
                boolean glint = (it.flags & ITEM_GLINT) != 0;
                Object obj = itCtor.newInstance(Integer.valueOf(it.defId), Boolean.valueOf(glint));
                int maxStack = it.maxStack > 0 ? Math.min(64, it.maxStack) : 64;
                mStack.invoke(obj, Integer.valueOf(maxStack));
                if (it.durability > 0) {
                    mDmg.invoke(obj, Integer.valueOf(it.durability));
                }
                mName.invoke(obj, it.id.replace(':', '.'));
                mTex.invoke(obj, it.id);
                mTab.invoke(obj, defaultTab);
                mPut.invoke(itemReg, Integer.valueOf(numId), it.id, obj);
                registeredItemCount++;
            }
            itemsRegistered = true;
            if (registeredItemCount > 0) {
                System.out.println("[Marrow17] registered " + registeredItemCount + " proxy items");
            }
        } catch (Throwable t) {
            System.err.println("[Marrow17] registerItems failed: " + t);
        }
    }

    private static boolean isReservedVanillaItem(int id) {
        return (id >= 256 && id <= 422) || (id >= 2256 && id <= 2267);
    }

    private static boolean callHasId(Method m, Object reg, int id) {
        try {
            return Boolean.TRUE.equals(m.invoke(reg, Integer.valueOf(id)));
        } catch (Throwable t) {
            return true;
        }
    }

    public static Class<?> defineClass(ClassLoader parent, final String binaryName, final byte[] bytes) {
        return new ClassLoader(parent) {
            Class<?> define() {
                return defineClass(binaryName, bytes, 0, bytes.length);
            }
        }.define();
    }

    public void enqueueServerTask(ServerTask task) {
        if (task != null) {
            serverQueue.add(task);
        }
    }

    public int pendingServerTasks() {
        return serverQueue.size();
    }

    public int drainServerTasks(Object server) {
        int count = 0;
        ServerTask t;
        while (count < 256 && (t = serverQueue.poll()) != null) {
            try {
                t.run(server);
            } catch (Throwable err) {
                System.err.println("[Marrow17] server task error: " + err);
            }
            count++;
        }
        return count;
    }

    public void handleCommand(int op, int flags, byte[] p, Object mc, Object srv) {
        commandsHandled++;
        lastCmdOp = op;
        byte[] data = p != null ? p : new byte[0];
        Object sp = singleplayerServer(mc);
        Object server = sp != null ? sp : srv;

        switch (op) {
            case CMD_SET_BLOCK: {
                if (data.length < 16) {
                    break;
                }
                final int dim = (short) flags;
                final int x = le32(data, 0);
                final int y = le32(data, 4);
                final int z = le32(data, 8);
                final int id = le32(data, 12);
                final String bid = data.length > 16
                    ? trimNull(new String(data, 16, data.length - 16, StandardCharsets.UTF_8)) : null;
                lastBlockX = x; lastBlockY = y; lastBlockZ = z; lastBlockId = id; lastBlockName = bid;
                blocksSetCount++;
                enqueueServerTask(new ServerTask() {
                    @Override public void run(Object s) { setBlockOnServer(s, dim, x, y, z, id, bid); }
                });
                break;
            }
            case CMD_BLOCK_BATCH: {
                int rawN = data.length >= 8 ? le32(data, 0) : 0;
                final int n = rawN > 0 ? Math.min(rawN, (data.length - 8) / 16) : 0;
                if (n <= 0) {
                    break;
                }
                final int dim = (short) flags;
                final int[] xs = new int[n];
                final int[] ys = new int[n];
                final int[] zs = new int[n];
                final int[] ids = new int[n];
                for (int i = 0; i < n; i++) {
                    int o = 8 + i * 16;
                    long bp = le64(data, o);
                    xs[i] = unpackX(bp); ys[i] = unpackY(bp); zs[i] = unpackZ(bp);
                    ids[i] = le32(data, o + 8);
                }
                lastBlockX = xs[n - 1]; lastBlockY = ys[n - 1]; lastBlockZ = zs[n - 1];
                lastBlockId = ids[n - 1]; lastBlockName = null;
                blocksSetCount += n;
                enqueueServerTask(new ServerTask() {
                    @Override public void run(Object s) {
                        for (int i = 0; i < n; i++) {
                            setBlockOnServer(s, dim, xs[i], ys[i], zs[i], ids[i], null);
                        }
                    }
                });
                break;
            }
            case CMD_CHAT: {
                lastChatMsg = new String(data, StandardCharsets.UTF_8);
                sendClientChat(mc, lastChatMsg, false);
                break;
            }
            case CMD_EXEC: {
                String raw = trimNull(new String(data, StandardCharsets.UTF_8));
                final String fc = raw.startsWith("/") ? raw.substring(1) : raw;
                lastExecCmd = fc;
                if (!fc.isEmpty()) {
                    if (server != null) {
                        enqueueServerTask(new ServerTask() {
                            @Override public void run(Object s) { execServerCommand(s, fc); }
                        });
                    } else if (mc != null) {
                        sendClientChat(mc, "/" + fc, true);
                    } else {
                        enqueueServerTask(new ServerTask() {
                            @Override public void run(Object s) { execServerCommand(s, fc); }
                        });
                    }
                }
                break;
            }
            case CMD_TELEPORT: {
                if (data.length < 24) {
                    break;
                }
                final double x = Double.longBitsToDouble(le64(data, 0));
                final double y = Double.longBitsToDouble(le64(data, 8));
                final double z = Double.longBitsToDouble(le64(data, 16));
                final boolean hasDim = data.length >= 28;
                final boolean hasRot = data.length >= 36;
                final int dim = hasDim ? le32(data, 24) : 0;
                final float yaw = hasRot ? Float.intBitsToFloat(le32(data, 28)) : 0f;
                final float pitch = hasRot ? Float.intBitsToFloat(le32(data, 32)) : 0f;
                lastTpX = x; lastTpY = y; lastTpZ = z; lastTpDim = dim;
                enqueueServerTask(new ServerTask() {
                    @Override public void run(Object s) { teleportOnServer(s, x, y, z, hasDim, dim, hasRot, yaw, pitch); }
                });
                break;
            }
            case CMD_OPEN_SCREEN: {
                activeScreenId = data.length >= 4 ? le16(data, 2) : (flags != 0 ? 1 : 0);
                break;
            }
            case CMD_SELECT_HOTBAR: {
                int slot = data.length >= 4 ? le32(data, 0) : (data.length >= 1 ? (data[0] & 0xFF) : (flags & 0xFF));
                if (slot >= 0 && slot <= 8) {
                    lastHotbarSlot = slot;
                    selectHotbar(mc, slot);
                }
                break;
            }
            case CMD_CLIPBOARD: {
                if (data.length >= 4 && data[0] == 1 && mc != null) {
                    try {
                        String text = new String(data, 4, data.length - 4, StandardCharsets.UTF_8);
                        Class.forName("bdw", false, mc.getClass().getClassLoader())
                            .getMethod("e", String.class).invoke(null, text);
                    } catch (Throwable ignored) {
                    }
                }
                break;
            }
            default:
                break;
        }
    }

    public static void selectHotbar(Object mc, int slot) {
        if (mc == null || slot < 0 || slot > 8) {
            return;
        }
        try {
            Object player = mc.getClass().getField("h").get(mc);
            if (player == null) {
                return;
            }
            Object inv = player.getClass().getField("bm").get(player);
            if (inv != null) {
                inv.getClass().getField("c").setInt(inv, slot);
            }
        } catch (Throwable ignored) {
        }
    }

    private static Object singleplayerServer(Object mc) {
        if (mc == null) {
            return null;
        }
        try {
            return mc.getClass().getMethod("H").invoke(mc);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void setBlockOnServer(Object server, int dim, int x, int y, int z, int id, String bid) {
        if (server == null) {
            return;
        }
        try {
            ClassLoader cl = server.getClass().getClassLoader();
            Object world = server.getClass().getMethod("a", int.class).invoke(server, Integer.valueOf(dim));
            if (world == null) {
                return;
            }
            Class<?> blkCls = Class.forName("aji", false, cl);
            Object blkReg = blkCls.getField("c").get(null);
            Object block = (bid != null && !bid.isEmpty())
                ? blkReg.getClass().getMethod("a", String.class).invoke(blkReg, bid)
                : blkReg.getClass().getMethod("a", int.class).invoke(blkReg, Integer.valueOf(id));
            if (block == null) {
                return;
            }
            world.getClass().getMethod("d", int.class, int.class, int.class, blkCls, int.class, int.class)
                .invoke(world, Integer.valueOf(x), Integer.valueOf(y), Integer.valueOf(z),
                    block, Integer.valueOf(0), Integer.valueOf(3));
        } catch (Throwable ignored) {
        }
    }

    private static void execServerCommand(Object server, String cmd) {
        if (server == null || cmd == null || cmd.isEmpty()) {
            return;
        }
        try {
            ClassLoader cl = server.getClass().getClassLoader();
            Class<?> senderIf = Class.forName("ac", false, cl);
            Object mgr = server.getClass().getMethod("J").invoke(server);
            if (mgr != null) {
                mgr.getClass().getMethod("a", senderIf, String.class).invoke(mgr, server, cmd);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void teleportOnServer(
            Object server, double x, double y, double z,
            boolean hasDim, int dim, boolean hasRot, float yaw, float pitch) {
        if (server == null || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return;
        }
        try {
            ClassLoader cl = server.getClass().getClassLoader();
            Object cfgMgr = server.getClass().getMethod("ah").invoke(server);
            if (cfgMgr == null) {
                return;
            }
            Object listObj = cfgMgr.getClass().getField("e").get(cfgMgr);
            if (!(listObj instanceof List<?>)) {
                return;
            }
            List<?> players = (List<?>) listObj;
            if (players.isEmpty()) {
                return;
            }
            Object player = players.get(0);
            if (player == null) {
                return;
            }
            if (hasDim) {
                Field fWorld = player.getClass().getField("o");
                Object world = fWorld.get(player);
                int curDim = Adapter17.readWorldDimId(world);
                if (curDim != dim) {
                    Class<?> mpCls = Class.forName("mw", false, cl);
                    cfgMgr.getClass().getMethod("a", mpCls, int.class).invoke(cfgMgr, player, Integer.valueOf(dim));
                }
            }
            float yRot = hasRot && Float.isFinite(yaw) ? yaw : player.getClass().getField("y").getFloat(player);
            float xRot = hasRot && Float.isFinite(pitch)
                ? Math.max(-90f, Math.min(90f, pitch))
                : player.getClass().getField("z").getFloat(player);
            Object netHandler = player.getClass().getField("a").get(player);
            if (netHandler != null) {
                netHandler.getClass().getMethod("a", double.class, double.class, double.class, float.class, float.class)
                    .invoke(netHandler, Double.valueOf(x), Double.valueOf(y), Double.valueOf(z),
                        Float.valueOf(yRot), Float.valueOf(xRot));
            } else {
                player.getClass().getMethod("a", double.class, double.class, double.class)
                    .invoke(player, Double.valueOf(x), Double.valueOf(y), Double.valueOf(z));
            }
        } catch (Throwable ignored) {
        }
    }

    private static void sendClientChat(Object mc, String msg, boolean asCommand) {
        if (mc == null || msg == null) {
            return;
        }
        try {
            Object player = mc.getClass().getField("h").get(mc);
            if (player == null) {
                return;
            }
            if (asCommand) {
                player.getClass().getMethod("a", String.class).invoke(player, msg);
            } else {
                ClassLoader cl = mc.getClass().getClassLoader();
                Class<?> cct = Class.forName("fq", false, cl);
                Class<?> ichat = Class.forName("fj", false, cl);
                Object comp = cct.getConstructor(String.class).newInstance(msg);
                player.getClass().getMethod("b", ichat).invoke(player, comp);
            }
        } catch (Throwable ignored) {
        }
    }
}
