package com.marrow.hostcore;

import com.marrow.hostcore.SyntheticMvmap.MvEntry;
import com.marrow.hostcore.ComponentInternBridge.ComponentEntry;
import com.marrow.hostcore.HostWorldActions.ChunkForceCommand;
import com.marrow.hostcore.HostWorldActions.DropEnqueueResult;
import com.marrow.hostcore.HostWorldActions.EntityDespawnCommand;
import com.marrow.hostcore.HostWorldActions.EntitySpawnCommand;
import com.marrow.hostcore.HostWorldActions.EntitySyncCommand;
import com.marrow.hostcore.HostWorldActions.EntityTypeResolver;
import com.marrow.hostcore.HostWorldActions.DropItemsCommand;
import com.marrow.hostcore.HostWorldActions.DropOutcome;
import com.marrow.hostcore.HostWorldActions.DropStack;
import com.marrow.hostcore.HostWorldActions.LegacyNbtReader;
import com.marrow.hostcore.HostWorldActions.ReflectiveItemStackResolver;
import com.marrow.hostcore.HostWorldActions.SynthMouseCommand;
import com.marrow.hostcore.HostWorldActions.TeleportCommand;
import com.marrow.hostcore.McComponentSerializers.HostPatchBridge;
import com.marrow.hostcore.McComponentSerializers.ModernComponentSerializer;
import com.marrow.hostcore.JavaNbtMutf8.ByteTag;
import com.marrow.hostcore.JavaNbtMutf8.IntTag;
import com.marrow.hostcore.JavaNbtMutf8.Tag;
import com.marrow.hostcore.McComponentSerializers.NbtOpsCodec;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/**
 * Pure Java 8 test suite for {@link HostWorldActions} covering {@code CMD_DROP_ITEMS (10)},
 * {@code CMD_TELEPORT (4)}, and {@code CMD_SYNTH_MOUSE (36)} across Minecraft {@code 1.7.10},
 * {@code 1.21.1}, and {@code 26.1.2} via synthetic {@link SymbolTable}-mapped stubs.
 */
public final class HostWorldActionsTest {
    private static int passed;
    private static int failed;

    private HostWorldActionsTest() {}

    // =========================================================================
    // 1.21.1 / 26.1.2 modern stubs (non-trivial mapped names in 1.21.1 table)
    // =========================================================================

    public interface StubModItemLike {}

    public static final class StubModItem implements StubModItemLike {
        public final String id;
        public final int maxStack;

        public StubModItem(String id, int maxStack) {
            this.id = id;
            this.maxStack = maxStack;
        }
    }

    public static final class StubModPatch {
        public final Map<String, Optional<Object>> entries;

        public StubModPatch(Map<String, Optional<Object>> entries) {
            this.entries = entries;
        }

        public boolean isEmpty() {
            return entries == null || entries.isEmpty();
        }
    }

    public static final class StubModStack {
        public static boolean throwOnApply;
        public final StubModItemLike item;
        public int count;
        public final int maxStack;
        public StubModPatch appliedPatch;

        public StubModStack(StubModItemLike item, int count) {
            this.item = item;
            this.count = count;
            this.maxStack = (item instanceof StubModItem) ? ((StubModItem) item).maxStack : 64;
        }

        public int maxStackVal() {
            return maxStack;
        }

        public void setStackCount(int c) {
            this.count = c;
        }

        public void applyPatch(StubModPatch patch) {
            if (throwOnApply) {
                throw new IllegalStateException("simulated patch apply failure");
            }
            this.appliedPatch = patch;
        }
    }

    public static final class StubModLoc {
        public final String value;

        public StubModLoc(String value) {
            this.value = value;
        }

        @Override
        public String toString() {
            return value;
        }
    }

    public static final class StubModResKey {
        public final StubModLoc loc;

        public StubModResKey(String loc) {
            this.loc = new StubModLoc(loc);
        }

        public StubModLoc getLoc() {
            return loc;
        }
    }

    public static final class StubModRegistry implements Iterable<StubModItem> {
        private final List<StubModItem> list = new ArrayList<StubModItem>();

        public StubModRegistry() {}

        public void clear() {
            list.clear();
        }

        public void add(StubModItem item) {
            list.add(item);
        }

        public StubModLoc keyOf(Object item) {
            return (item instanceof StubModItem) ? new StubModLoc(((StubModItem) item).id) : null;
        }

        @Override
        public Iterator<StubModItem> iterator() {
            return list.iterator();
        }
    }

    public static final class StubModBuiltIn {
        public static StubModRegistry ITEMS = new StubModRegistry();

        private StubModBuiltIn() {}
    }

    public static class StubModEntity {
        public int id;
        public StubModLevel level;
        public double vx;
        public double vy;
        public double vz;
        public boolean velocitySet;
        public float headYaw;
        public double absX;
        public double absY;
        public double absZ;
        public float absYaw;
        public float absPitch;
        public int absMoveCalls;

        public StubModEntity() {}

        public int entityId() {
            if (throwOnGetId != null) {
                throw throwOnGetId;
            }
            return id;
        }

        public StubModLevel curLevel() {
            return level;
        }

        public void setVel(double vx, double vy, double vz) {
            if (throwOnVel != null) {
                throw throwOnVel;
            }
            this.vx = vx;
            this.vy = vy;
            this.vz = vz;
            this.velocitySet = true;
        }

        public void setHeadYaw(float y) {
            this.headYaw = y;
        }

        public boolean discarded;
        public int discardCalls;
        public int setPosCalls;
        public int setYRotCalls;
        public int setXRotCalls;
        public int moveToCalls;
        public int snapToCalls;
        public float yRot;
        public float xRot;
        public boolean movedBeforeAdd;
        public Error throwOnMove;
        public Error throwOnVel;
        public Error throwOnDiscard;
        public Error throwOnGetId;

        public void moveAbs(double x, double y, double z, float yaw, float pitch) {
            if (throwOnMove != null) {
                throw throwOnMove;
            }
            this.absX = x;
            this.absY = y;
            this.absZ = z;
            this.absYaw = yaw;
            this.absPitch = pitch;
            this.yRot = yaw;
            this.xRot = pitch;
            this.absMoveCalls++;
        }

        public void moveToStub(double x, double y, double z, float yaw, float pitch) {
            moveToCalls++;
            moveAbs(x, y, z, yaw, pitch);
        }

        public void snapToStub(double x, double y, double z, float yaw, float pitch) {
            snapToCalls++;
            moveAbs(x, y, z, yaw, pitch);
        }

        public void setPosStub(double x, double y, double z) {
            if (throwOnMove != null) {
                throw throwOnMove;
            }
            this.absX = x;
            this.absY = y;
            this.absZ = z;
            this.setPosCalls++;
        }

        public float getYRotStub() {
            return yRot;
        }

        public float getXRotStub() {
            return xRot;
        }

        public void setYRotStub(float y) {
            this.yRot = y;
            this.absYaw = y;
            this.setYRotCalls++;
        }

        public void setXRotStub(float p) {
            this.xRot = p;
            this.absPitch = p;
            this.setXRotCalls++;
        }

        public void discardStub() {
            if (throwOnDiscard != null) {
                throw throwOnDiscard;
            }
            this.discarded = true;
            this.discardCalls++;
        }
    }

    public enum StubSpawnReason {
        COMMAND,
        EVENT
    }

    public enum StubSpawnReasonEventOnly {
        EVENT
    }

    public enum StubSpawnReasonOther {
        NATURAL
    }

    public static final class StubEntityType {
        public final int nextId;
        public boolean returnNull;
        public Error throwOnCreate;
        public int create1Calls;
        public int create2Calls;
        public Object lastReason;
        public StubModEntity lastCreated;

        public StubEntityType(int nextId) {
            this.nextId = nextId;
        }

        public StubModEntity create1(StubModLevel lvl) {
            create1Calls++;
            if (throwOnCreate != null) {
                throw throwOnCreate;
            }
            if (returnNull) {
                return null;
            }
            StubModEntity e = new StubModEntity();
            e.id = nextId;
            e.level = lvl;
            lastCreated = e;
            return e;
        }

        public StubModEntity create2(StubModLevel lvl, StubSpawnReason reason) {
            create2Calls++;
            lastReason = reason;
            return make(lvl);
        }

        public StubModEntity create2Event(StubModLevel lvl, StubSpawnReasonEventOnly reason) {
            create2Calls++;
            lastReason = reason;
            return make(lvl);
        }

        public StubModEntity create2Other(StubModLevel lvl, StubSpawnReasonOther reason) {
            create2Calls++;
            lastReason = reason;
            return make(lvl);
        }

        private StubModEntity make(StubModLevel lvl) {
            if (throwOnCreate != null) {
                throw throwOnCreate;
            }
            if (returnNull) {
                return null;
            }
            StubModEntity e = new StubModEntity();
            e.id = nextId;
            e.level = lvl;
            lastCreated = e;
            return e;
        }
    }

    public static final class StubModItemEntity extends StubModEntity {
        public final double x;
        public final double y;
        public final double z;
        public final StubModStack stack;
        public int pickupDelay = -1;
        public boolean defaultPickupCalled;

        public StubModItemEntity(StubModLevel level, double x, double y, double z, StubModStack stack) {
            this.level = level;
            this.x = x;
            this.y = y;
            this.z = z;
            this.stack = stack;
            this.vx = 0.05;
            this.vy = 0.20;
            this.vz = -0.05;
        }

        public void defaultDelay() {
            this.pickupDelay = 10;
            this.defaultPickupCalled = true;
        }

        public void delayTicks(int ticks) {
            this.pickupDelay = ticks;
        }
    }

    public static final class StubModChunk {
        public StubModChunk() {}
    }

    public static class StubModLevel {
        public static final StubModResKey OW = new StubModResKey("minecraft:overworld");
        public static final StubModResKey NETHER = new StubModResKey("minecraft:the_nether");
        public static final StubModResKey END = new StubModResKey("minecraft:the_end");

        public final StubModResKey dimKey;
        public final List<StubModEntity> spawned = new ArrayList<StubModEntity>();
        public boolean rejectSpawn;
        public boolean throwOnAddEntity;
        public int rejectOnAddCall = -1;
        public int addCalls;
        public Runnable onAddEntity;
        public final Set<Long> unloadedChunks = new HashSet<Long>();

        public static long chunkKey(int cx, int cz) {
            return (((long) cx) << 32) ^ (cz & 0xFFFFFFFFL);
        }

        public void setChunkLoaded(int cx, int cz, boolean loaded) {
            Long key = Long.valueOf(chunkKey(cx, cz));
            if (loaded) {
                unloadedChunks.remove(key);
            } else {
                unloadedChunks.add(key);
            }
        }

        public boolean nullChunkSource;
        public boolean throwOnChunkProbe;

        public StubModLevel chunkSource() {
            return nullChunkSource ? null : this;
        }

        public StubModChunk chunkNow(int cx, int cz) {
            if (throwOnChunkProbe) {
                throw new RuntimeException("simulated chunk probe failure");
            }
            return unloadedChunks.contains(Long.valueOf(chunkKey(cx, cz))) ? null : new StubModChunk();
        }

        public StubModLevel(StubModResKey dimKey) {
            this.dimKey = dimKey;
        }

        public StubModResKey dim() {
            return dimKey;
        }

        public final Map<Integer, StubModEntity> byId = new HashMap<Integer, StubModEntity>();
        public Error errorOnAddEntity;
        public Error errorOnGetEntity;

        public void registerEntity(StubModEntity e) {
            byId.put(Integer.valueOf(e.id), e);
        }

        public StubModEntity entityById(int id) {
            if (errorOnGetEntity != null) {
                throw errorOnGetEntity;
            }
            StubModEntity e = byId.get(Integer.valueOf(id));
            return (e != null && !e.discarded) ? e : null;
        }

        public boolean addEntity(StubModEntity e) {
            addCalls++;
            if (e != null && (e.absMoveCalls > 0 || e.setPosCalls > 0)) {
                e.movedBeforeAdd = true;
            }
            if (onAddEntity != null) {
                onAddEntity.run();
            }
            if (errorOnAddEntity != null) {
                throw errorOnAddEntity;
            }
            if (throwOnAddEntity) {
                throw new IllegalStateException("simulated addEntity failure");
            }
            if (rejectSpawn || (rejectOnAddCall > 0 && addCalls == rejectOnAddCall)) {
                return false;
            }
            spawned.add(e);
            if (e != null && e.id > 0) {
                byId.put(Integer.valueOf(e.id), e);
            }
            return true;
        }
    }

    public static final class StubModServerLevel extends StubModLevel {
        public final Set<Long> forcedChunks = new HashSet<Long>();
        public final List<ChunkForceCommand> forceHistory = new ArrayList<ChunkForceCommand>();
        public int forceCalls;
        public int throwOnForceCx = Integer.MIN_VALUE;
        public Error errorOnForce;
        public Runnable onForceChunk;

        public StubModServerLevel(StubModResKey dimKey) {
            super(dimKey);
        }

        public boolean forceChunk(int cx, int cz, boolean force) {
            forceCalls++;
            if (onForceChunk != null) {
                onForceChunk.run();
            }
            if (errorOnForce != null) {
                throw errorOnForce;
            }
            if (cx == throwOnForceCx) {
                throw new IllegalStateException("simulated setChunkForced failure cx=" + cx);
            }
            forceHistory.add(ChunkForceCommand.of(0, cx, cz, force));
            Long key = Long.valueOf(chunkKey(cx, cz));
            return force ? forcedChunks.add(key) : forcedChunks.remove(key);
        }
    }

    public static final class StubModConn {
        public double x;
        public double y;
        public double z;
        public float yaw;
        public float pitch;
        public int calls;

        public StubModConn() {}

        public void sendTp(double x, double y, double z, float yaw, float pitch) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.calls++;
        }
    }

    public static final class StubModPlayer extends StubModEntity {
        public StubModConn conn = new StubModConn();
        public StubModServerLevel tpLevel;
        public double tpX;
        public double tpY;
        public double tpZ;
        public float tpYaw;
        public float tpPitch;
        public Set<?> tpRel;
        public boolean tpResetCam;
        public int tp6Calls;
        public int tp8Calls;
        public boolean tp8Return = true;

        public StubModPlayer(int id, StubModLevel level) {
            this.id = id;
            this.level = level;
        }

        public void tp6(StubModServerLevel lvl, double x, double y, double z, float yaw, float pitch) {
            this.tpLevel = lvl;
            this.level = lvl;
            this.tpX = x;
            this.tpY = y;
            this.tpZ = z;
            this.tpYaw = yaw;
            this.tpPitch = pitch;
            this.tp6Calls++;
        }

        public boolean tp8(
                StubModServerLevel lvl, double x, double y, double z,
                Set<?> rel, float yaw, float pitch, boolean resetCam) {
            this.tpLevel = lvl;
            this.tpX = x;
            this.tpY = y;
            this.tpZ = z;
            this.tpRel = rel;
            this.tpYaw = yaw;
            this.tpPitch = pitch;
            this.tpResetCam = resetCam;
            this.tp8Calls++;
            if (tp8Return) {
                this.level = lvl;
            }
            return tp8Return;
        }
    }

    public static final class StubModPlayerList {
        public final List<StubModPlayer> players = new ArrayList<StubModPlayer>();

        public StubModPlayerList() {}

        public List<StubModPlayer> allPlayers() {
            return players;
        }
    }

    public static final class StubModServer {
        public StubModServerLevel overworld;
        public final Map<StubModResKey, StubModServerLevel> byKey = new HashMap<StubModResKey, StubModServerLevel>();
        public final List<StubModServerLevel> all = new ArrayList<StubModServerLevel>();
        public final StubModPlayerList playerList = new StubModPlayerList();

        public StubModServer() {}

        public void putLevel(StubModServerLevel lvl) {
            if (lvl.dimKey == StubModLevel.OW) {
                this.overworld = lvl;
            }
            this.byKey.put(lvl.dimKey, lvl);
            if (!this.all.contains(lvl)) {
                this.all.add(lvl);
            }
        }

        public StubModServerLevel getOw() {
            return overworld;
        }

        public Runnable onLevelFor;

        public StubModServerLevel levelFor(StubModResKey key) {
            Runnable cb = this.onLevelFor;
            if (cb != null) {
                cb.run();
            }
            return byKey.get(key);
        }

        public Iterable<StubModServerLevel> levels() {
            return all;
        }

        public StubModPlayerList listPlayers() {
            return playerList;
        }
    }

    public static final class Stub21Window {
        public long handle = 0x11223344L;
        public double guiScale = 2.0;
        public int fbW = 1920;
        public int fbH = 1080;
        public int winW = 1920;
        public int winH = 1080;

        public Stub21Window() {}

        public long winHandle() { return handle; }
        public double scale() { return guiScale; }
        public int width() { return fbW; }
        public int height() { return fbH; }
        public int screenW() { return winW; }
        public int screenH() { return winH; }
    }

    public static final class Stub26Window {
        public long handleVal = 0x55667788L;
        public int guiScale = 3;
        public int fbW = 1920;
        public int fbH = 1080;
        public int winW = 1920;
        public int winH = 1080;

        public Stub26Window() {}

        public long handle() { return handleVal; }
        public int getGuiScale() { return guiScale; }
        public int getWidth() { return fbW; }
        public int getHeight() { return fbH; }
        public int getScreenWidth() { return winW; }
        public int getScreenHeight() { return winH; }
    }

    public static final class Stub26BtnInfo {
        public final int button;
        public final int modifiers;

        public Stub26BtnInfo(int button, int modifiers) {
            this.button = button;
            this.modifiers = modifiers;
        }
    }

    public static final class StubModMouseHandler {
        public final List<String> events = new ArrayList<String>();
        public Runnable onPressHook;
        public boolean throwOnPress;

        public StubModMouseHandler() {}

        @SuppressWarnings("unused")
        private void onMove(long win, double x, double y) {
            events.add("move:" + win + ":" + x + ":" + y);
        }

        @SuppressWarnings("unused")
        private void onPress(long win, int button, int action, int mods) {
            events.add("press:" + win + ":" + button + ":" + action + ":" + mods);
            if (onPressHook != null) {
                onPressHook.run();
            }
            if (throwOnPress) {
                throw new RuntimeException("boom in onPress");
            }
        }

        @SuppressWarnings("unused")
        private void onButton(long win, Stub26BtnInfo info, int action) {
            events.add("btn:" + win + ":" + info.button + ":" + info.modifiers + ":" + action);
            if (onPressHook != null) {
                onPressHook.run();
            }
            if (throwOnPress) {
                throw new RuntimeException("boom in onButton");
            }
        }
    }

    public static final class Stub21Minecraft {
        public Stub21Window window = new Stub21Window();
        @SuppressWarnings("unused")
        private StubModMouseHandler mouseHandler = new StubModMouseHandler();

        public Stub21Minecraft() {}

        public Stub21Window getWin() {
            return window;
        }

        public StubModMouseHandler mouse() {
            return mouseHandler;
        }
    }

    public static final class Stub26Minecraft {
        public Stub26Window window = new Stub26Window();
        public StubModMouseHandler mouseHandler = new StubModMouseHandler();

        public Stub26Minecraft() {}

        public Stub26Window getWindow() {
            return window;
        }
    }

    // =========================================================================
    // 1.7.10 legacy stubs
    // =========================================================================

    public static final class Stub17Item {
        public final String id;
        public final int maxStack;

        public Stub17Item(String id, int maxStack) {
            this.id = id;
            this.maxStack = maxStack;
        }
    }

    public static final class Stub17Nbt {
        public final byte[] raw;

        public Stub17Nbt(byte[] raw) {
            this.raw = raw;
        }
    }

    public static final class Stub17Stack {
        public final Stub17Item item;
        public int stackSize;
        public int itemDamage;
        public Stub17Nbt tag;

        public Stub17Stack(Stub17Item item, int count, int damage) {
            this.item = item;
            this.stackSize = count;
            this.itemDamage = damage;
        }

        public Stub17Stack(Stub17Item item, int count) {
            this(item, count, 0);
        }

        public int maxStack() {
            return item.maxStack;
        }

        public void setTag(Stub17Nbt t) {
            this.tag = t;
        }
    }

    public static final class Stub17Provider {
        public int dimId;

        public Stub17Provider(int dimId) {
            this.dimId = dimId;
        }
    }

    public static class Stub17Entity {
        public int entityId;
        public Stub17World worldObj;
        public double posX;
        public double posY;
        public double posZ;
        public double motionX = 0.02;
        public double motionY = 0.20;
        public double motionZ = -0.02;
        public float yaw;
        public float pitch;
        public boolean dead;

        public Stub17Entity() {}

        public int getEid() {
            return entityId;
        }

        public void setDeadStub() {
            this.dead = true;
        }
    }

    public static final class Stub17EntityItem extends Stub17Entity {
        public final double x;
        public final double y;
        public final double z;
        public final Stub17Stack stack;
        public int delay = -1;

        public Stub17EntityItem(Stub17World world, double x, double y, double z, Stub17Stack stack) {
            this.worldObj = world;
            this.x = x;
            this.y = y;
            this.z = z;
            this.stack = stack;
        }
    }

    public static class Stub17World {
        public final Stub17Provider provider;
        public final List<Stub17Entity> spawned = new ArrayList<Stub17Entity>();
        public final Set<Long> unloadedChunks = new HashSet<Long>();

        public void setChunkLoaded(int cx, int cz, boolean loaded) {
            Long key = Long.valueOf(StubModLevel.chunkKey(cx, cz));
            if (loaded) {
                unloadedChunks.remove(key);
            } else {
                unloadedChunks.add(key);
            }
        }

        public boolean throwOnChunkExists;

        public boolean chunkExists(int cx, int cz) {
            if (throwOnChunkExists) {
                throw new RuntimeException("simulated 1.7.10 chunkExists failure");
            }
            return !unloadedChunks.contains(Long.valueOf(StubModLevel.chunkKey(cx, cz)));
        }

        public Stub17World(int dimId) {
            this.provider = new Stub17Provider(dimId);
        }

        public final Map<Integer, Stub17Entity> byId = new HashMap<Integer, Stub17Entity>();

        public Stub17Entity entityById(int id) {
            Stub17Entity e = byId.get(Integer.valueOf(id));
            return (e != null && !e.dead) ? e : null;
        }

        public boolean spawnEnt(Stub17Entity e) {
            spawned.add(e);
            if (e != null && e.entityId > 0) {
                byId.put(Integer.valueOf(e.entityId), e);
            }
            return true;
        }
    }

    public static final class Stub17WorldServer extends Stub17World {
        public Stub17WorldServer(int dimId) {
            super(dimId);
        }
    }

    public static final class Stub17NetHandler {
        public double x;
        public double y;
        public double z;
        public float yaw;
        public float pitch;
        public int calls;

        public Stub17NetHandler() {}

        public void setLoc(double x, double y, double z, float yaw, float pitch) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.calls++;
        }
    }

    public static final class Stub17Player extends Stub17Entity {
        public Stub17NetHandler netHandler = new Stub17NetHandler();
        public double posX;
        public double posY;
        public double posZ;
        public int setPosCalls;

        public Stub17Player(int id, Stub17World world) {
            this.entityId = id;
            this.worldObj = world;
        }

        public void setPosUpd(double x, double y, double z) {
            this.posX = x;
            this.posY = y;
            this.posZ = z;
            this.setPosCalls++;
        }
    }

    public static final class Stub17CfgMgr {
        public final List<Stub17Player> players = new ArrayList<Stub17Player>();
        public int lastTransferDim = Integer.MIN_VALUE;
        public int transferCalls;
        public final Stub17Server server;

        public Stub17CfgMgr(Stub17Server server) {
            this.server = server;
        }

        public void transfer(Stub17Player p, int dim) {
            this.lastTransferDim = dim;
            this.transferCalls++;
            Stub17WorldServer target = server.worlds.get(Integer.valueOf(dim));
            if (target != null) {
                p.worldObj = target;
            }
        }
    }

    public static final class Stub17Server {
        public final Map<Integer, Stub17WorldServer> worlds = new HashMap<Integer, Stub17WorldServer>();
        public final Stub17CfgMgr cfg = new Stub17CfgMgr(this);

        public Stub17Server() {}

        public Stub17WorldServer worldFor(int dim) {
            return worlds.get(Integer.valueOf(dim));
        }

        public Stub17CfgMgr cfgMgr() {
            return cfg;
        }
    }

    public static final class Stub17Settings {
        public int guiScale = 2;

        public Stub17Settings() {}
    }

    public static class Stub17GuiScreen {
        public int width;
        public int height;
        public int eventButton = -1;
        public long lastMouseEvent;
        public final List<String> events = new ArrayList<String>();
        public Runnable clickHook;

        public Stub17GuiScreen(int width, int height) {
            this.width = width;
            this.height = height;
        }

        protected void onClicked(int gx, int gy, int button) {
            events.add("down:" + gx + ":" + gy + ":" + button);
            if (clickHook != null) {
                clickHook.run();
            }
        }

        protected void onMovedOrUp(int gx, int gy, int state) {
            events.add("upOrMove:" + gx + ":" + gy + ":" + state);
        }

        protected void onClickMove(int gx, int gy, int button, long elapsedMs) {
            events.add("drag:" + gx + ":" + gy + ":" + button + ":" + elapsedMs);
        }
    }

    public static final class Stub17MainMenu extends Stub17GuiScreen {
        public Stub17MainMenu(int width, int height) {
            super(width, height);
        }

        @Override
        protected void onClicked(int gx, int gy, int button) {
            events.add("menuDown:" + gx + ":" + gy + ":" + button);
            super.onClicked(gx, gy, button);
        }
    }

    public static final class Stub17Minecraft {
        public Stub17GuiScreen currentScreen;
        public int displayWidth = 1280;
        public int displayHeight = 720;
        public Stub17Settings gameSettings = new Stub17Settings();

        public Stub17Minecraft() {}
    }

    // =========================================================================
    // Test runner
    // =========================================================================

    public static void main(String[] args) throws Exception {
        HostSuite.expectHostErrors("simulated ", "boom in onPress", "HWA_META_UNKNOWN: ", "HWA_META_NO_BRIDGE: ",
            "HWA_META_NO_HOST_PATCH: ", "HWA_META_PATCH_APPLY_FAIL: ", "HWA_META_NBT_FAIL: ", "HWA_META_NBT_ATTACH_FAIL: ",
            "HWA_TP_CROSSDIM_UNBOUND: ", "HWA_TP_CROSSDIM_UNBOUND_17: ");
        testResourceKeyAndVelocityCodecs();
        testDropItemsInvalidPayloads();
        testDropItemsMultiStackAndVersions();
        testDropItemsMetadataAndFailClosed();
        testDropItemsProxyItemDefAndRegistry();
        testDropItemsRetryQueueAndOverflow();
        testDropItemsRequeueOnlyWhatDidNotSpawn();
        testDropItemsQueueCapacityAndHardening();
        testDropItemsPoisonedMetaFilter();
        testDropItemsCanonicalXxh64Hashes();
        testTeleport121();
        testTeleport26();
        testTeleport17();
        testTeleportValidation();
        testSynthMouse121();
        testSynthMouse26();
        testSynthMouse17();
        testSynthMouseValidationAndReentrancy();
        testUnifiedDispatch();
        testDropBatchUnresolvedCapRetention();
        testChunkForce();
        testChunkForceFullFlushOverwriteAndConcurrency();
        testEntityLifecycle();

        System.out.println("[HostWorldActionsTest] passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    // =========================================================================
    // Tests
    // =========================================================================

    private static void testResourceKeyAndVelocityCodecs() {
        checkEq(1, HostWorldActions.foldId28(0L), "foldId28(0) == 1");
        checkEq(1, HostWorldActions.foldId28(0x1234_5678L << 56), "foldId28(high-only zero) == 1");
        long h = Xxh64.hash("minecraft:diamond_sword");
        int f = HostWorldActions.foldId28(h);
        check(f >= 1 && f <= 0x0FFFFFFF, "foldId28 range");
        long packed = HostWorldActions.packItemKey(h, 0x8000_0042);
        checkEq(0, HostWorldActions.unpackResourceKind(packed), "kind item");
        checkEq(f, HostWorldActions.unpackResourceId(packed), "id28 roundtrip");
        checkEq(0x8000_0042, HostWorldActions.unpackMetaId(packed), "metaId roundtrip");
        checkEq(0L, HostWorldActions.packItemKey(0L, 123), "zero hash returns 0");

        int v0 = HostWorldActions.packVelocity(0.0, 0.0, 0.0);
        checkEq(0, v0, "zero velocity packs to 0");
        int vp = HostWorldActions.packVelocity(0.25, -0.5, 1.0);
        double[] uv = HostWorldActions.unpackVelocity(vp);
        checkNear(0.25, uv[0], 1e-6, "vel vx");
        checkNear(-0.5, uv[1], 1e-6, "vel vy");
        checkNear(1.0, uv[2], 1e-6, "vel vz");

        int vClamp = HostWorldActions.packVelocity(99.0, -99.0, Double.NaN);
        double[] uc = HostWorldActions.unpackVelocity(vClamp);
        checkNear(511.0 / 256.0, uc[0], 1e-6, "vel clamp max");
        checkNear(-512.0 / 256.0, uc[1], 1e-6, "vel clamp min");
        checkNear(0.0, uc[2], 1e-6, "vel NaN -> 0");

        // Pad bytes ignored on CMD_SYNTH_MOUSE decode (matching Blood wire codec).
        byte[] raw = HostWorldActions.encodeSynthMouse(128.0f, 256.5f, 1, 0, HostAbi.SYNTH_MOUSE_FLAG_FRAMEBUFFER);
        raw[HostAbi.CMD_SYNTH_MOUSE_OFF_PAD] = (byte) 0xAB;
        raw[HostAbi.CMD_SYNTH_MOUSE_OFF_PAD + 1] = (byte) 0xCD;
        SynthMouseCommand dec = HostWorldActions.decodeSynthMouse(raw, 0, raw.length);
        check(dec != null, "synth mouse ignores pad");
        checkNear(128.0, dec.x, 1e-6, "synth x");
        checkNear(256.5, dec.y, 1e-6, "synth y");
        checkEq(1, dec.button, "synth btn");
        checkEq(0, dec.action, "synth act");
        check(dec.isFramebufferCoords(), "synth fb flag");
    }

    private static void testDropItemsInvalidPayloads() throws Exception {
        SymbolTable sym = buildSym21(true, true, true, true);
        HostWorldActions act = new HostWorldActions(HostAbi.MC_1_21_1, sym, loader(), null);
        long validKey = HostWorldActions.packItemKey(Xxh64.hash("minecraft:stone"), 0);

        check(!act.handleDropItems(null, null, 0, 0), "drop null payload");
        check(!act.handleDropItems(null, new byte[0], 0, 0), "drop empty payload");
        check(!act.handleDropItems(null, new byte[15], 0, 15), "drop 15 B");
        check(!act.handleDropItems(null, new byte[17], 0, 17), "drop 17 B trailing byte for count=0");
        byte[] count2Short = new byte[32];
        count2Short[2] = 2; // count = 2 needs 48 B
        check(!act.handleDropItems(null, count2Short, 0, 32), "drop count=2 truncated");
        byte[] valid = HostWorldActions.encodeDropItems(0, 0, 1, 2, 3, validKey, 1);
        check(!act.handleDropItems(null, valid, -1, 32), "drop negative offset");
        check(!act.handleDropItems(null, valid, 1, 32), "drop offset overflow");
        check(!act.handleDropItems(null, HostWorldActions.encodeDropItems(0, 0, 0, 0, 0, 0L, 1), 0, 32),
                "drop empty keyBits");
        check(!act.handleDropItems(null, HostWorldActions.encodeDropItems(0, 0, 0, 0, 0,
                HostWorldActions.packResourceKey(1, 5, 0), 1), 0, 32), "drop non-item fluid kind");
        check(!act.handleDropItems(null, HostWorldActions.encodeDropItems(0, 0, 0, 0, 0,
                HostWorldActions.packResourceKey(0, 0, 7), 1), 0, 32), "drop zero id28");
        check(!act.handleDropItems(null, HostWorldActions.encodeDropItems(0, 0, 0, 0, 0,
                HostWorldActions.packResourceKey(0, 5, ComponentInternBridge.META_ID_INVALID), 1), 0, 32),
                "drop META_ID_INVALID");
        check(!act.handleDropItems(null, HostWorldActions.encodeDropItems(0, 0, 0, 0, 0, validKey, 0L), 0, 32),
                "drop zero amount");
        check(!act.handleDropItems(null, HostWorldActions.encodeDropItems(0, 0, 0, 0, 0, validKey, -5L), 0, 32),
                "drop negative amount");
        check(!act.handleDropItems(null, HostWorldActions.encodeDropItems(0, 0, 0, 0, 0,
                validKey, (long) Integer.MAX_VALUE + 1L), 0, 32), "drop > Integer.MAX_VALUE");
        checkEq(0, act.pendingDropCount(), "invalid payloads never enqueue");

        // count == 0 is valid no-op.
        byte[] emptyDrop = HostWorldActions.encodeDropItems(0, 0, 0, 0, 0, new long[0], new long[0]);
        checkEq(16, emptyDrop.length, "empty drop is 16 B");
        check(act.handleDropItems(null, emptyDrop, 0, emptyDrop.length), "count=0 returns true");
        checkEq(0, act.pendingDropCount(), "count=0 does not enqueue");
    }

    private static void testDropItemsMultiStackAndVersions() throws Exception {
        long stoneHash = Xxh64.hash("minecraft:stone");
        long pearlHash = Xxh64.hash("minecraft:ender_pearl");
        long swordHash = Xxh64.hash("minecraft:diamond_sword");
        long stoneKey = HostWorldActions.packItemKey(stoneHash, 0);
        long pearlKey = HostWorldActions.packItemKey(pearlHash, 0);
        long swordKey = HostWorldActions.packItemKey(swordHash, 0);

        // --- 1.21.1 ---
        StubModServer srv21 = new StubModServer();
        StubModServerLevel ow21 = new StubModServerLevel(StubModLevel.OW);
        StubModServerLevel nether21 = new StubModServerLevel(StubModLevel.NETHER);
        srv21.putLevel(ow21);
        srv21.putLevel(nether21);
        final StubModItem stone21 = new StubModItem("minecraft:stone", 64);
        final StubModItem pearl21 = new StubModItem("minecraft:ender_pearl", 16);
        final StubModItem sword21 = new StubModItem("minecraft:diamond_sword", 1);

        SymbolTable sym21 = buildSym21(true, true, true, true);
        ReflectiveItemStackResolver res21 = new ReflectiveItemStackResolver(
                HostAbi.MC_1_21_1, sym21, loader(), null, null, null, null);
        res21.registerItem("minecraft:stone", stone21);
        res21.registerItem("minecraft:ender_pearl", pearl21);
        res21.registerItem("minecraft:diamond_sword", sword21);
        HostWorldActions act21 = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res21, null);

        // 200 -> 64 + 64 + 64 + 8 at negative block coords in Nether (dim = -1).
        byte[] p200 = HostWorldActions.encodeDropItems(-1, 0, -17, -64, 300, stoneKey, 200L);
        check(act21.handleDropItems(srv21, p200, 0, p200.length), "21 drop 200 ok");
        checkEq(0, ow21.spawned.size(), "21 overworld untouched");
        checkEq(4, nether21.spawned.size(), "21 nether spawned 4 entities");
        int[] expected200 = { 64, 64, 64, 8 };
        Set<Object> seenStacks = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        for (int i = 0; i < 4; i++) {
            StubModItemEntity ie = (StubModItemEntity) nether21.spawned.get(i);
            checkEq(expected200[i], ie.stack.count, "21 split[" + i + "]");
            check(seenStacks.add(ie.stack), "21 distinct stack instance " + i);
            checkNear(-16.5, ie.x, 1e-9, "21 center x");
            checkNear(-63.5, ie.y, 1e-9, "21 center y");
            checkNear(300.5, ie.z, 1e-9, "21 center z");
            check(ie.defaultPickupCalled && ie.pickupDelay == 10, "21 default pickup delay");
            check(!ie.velocitySet, "21 velPacked=0 keeps default ctor velocity");
        }

        // maxStack=16: 50 -> 16 + 16 + 16 + 2 with explicit velocity, sliced with offset.
        int vel = HostWorldActions.packVelocity(0.5, 0.25, -0.125);
        byte[] p50 = HostWorldActions.encodeDropItems(0, vel, 10, 70, -5, pearlKey, 50L);
        byte[] padded = new byte[p50.length + 7];
        System.arraycopy(p50, 0, padded, 3, p50.length);
        check(act21.handleDropItems(srv21, padded, 3, p50.length), "21 drop 50 pearls ok");
        checkEq(4, ow21.spawned.size(), "21 pearls split into 4");
        int[] exp50 = { 16, 16, 16, 2 };
        for (int i = 0; i < 4; i++) {
            StubModItemEntity ie = (StubModItemEntity) ow21.spawned.get(i);
            checkEq(exp50[i], ie.stack.count, "21 pearl split[" + i + "]");
            check(ie.velocitySet, "21 vel applied");
            checkNear(0.5, ie.vx, 1e-6, "21 vx");
            checkNear(0.25, ie.vy, 1e-6, "21 vy");
            checkNear(-0.125, ie.vz, 1e-6, "21 vz");
        }

        // Multi-entry + maxStack=1 (3 swords + 70 stone -> 3 + 2 = 5 entities).
        ow21.spawned.clear();
        byte[] multi = HostWorldActions.encodeDropItems(0, 0, 1, 2, 3,
                new long[] { swordKey, stoneKey }, new long[] { 3L, 70L });
        check(act21.handleDropItems(srv21, multi, 0, multi.length), "21 multi drop ok");
        checkEq(5, ow21.spawned.size(), "21 multi spawned 5");
        checkEq(1, ((StubModItemEntity) ow21.spawned.get(0)).stack.count, "21 sword 0");
        checkEq(1, ((StubModItemEntity) ow21.spawned.get(1)).stack.count, "21 sword 1");
        checkEq(1, ((StubModItemEntity) ow21.spawned.get(2)).stack.count, "21 sword 2");
        checkEq(64, ((StubModItemEntity) ow21.spawned.get(3)).stack.count, "21 stone 0");
        checkEq(6, ((StubModItemEntity) ow21.spawned.get(4)).stack.count, "21 stone 1");

        // Cap guard: > MAX_ENTITIES_PER_DROP rejected.
        ow21.spawned.clear();
        byte[] huge = HostWorldActions.encodeDropItems(0, 0, 0, 0, 0,
                swordKey, HostWorldActions.MAX_ENTITIES_PER_DROP + 1L);
        check(!act21.handleDropItems(srv21, huge, 0, huge.length), "21 entity cap rejected");
        checkEq(0, ow21.spawned.size(), "21 entity cap spawned 0");

        // --- 26.1.2 (using setPickUpDelay(10) fallback when setDefaultPickUpDelay omitted) ---
        SymbolTable sym26 = buildSym26(true);
        StubModServer srv26 = new StubModServer();
        StubModServerLevel ow26 = new StubModServerLevel(StubModLevel.OW);
        srv26.putLevel(ow26);
        ReflectiveItemStackResolver res26 = new ReflectiveItemStackResolver(
                HostAbi.MC_26_1_2, sym26, loader(), null, null, null, null);
        res26.registerItem("minecraft:stone", stone21);
        HostWorldActions act26 = new HostWorldActions(HostAbi.MC_26_1_2, sym26, loader(), res26, null);
        byte[] p200Ow = HostWorldActions.encodeDropItems(0, 0, 0, 64, 0, stoneKey, 200L);
        check(act26.handleDropItems(srv26, p200Ow, 0, p200Ow.length), "26 drop 200 ok");
        checkEq(4, ow26.spawned.size(), "26 spawned 4");
        checkEq(8, ((StubModItemEntity) ow26.spawned.get(3)).stack.count, "26 remainder 8");
        checkEq(10, ((StubModItemEntity) ow26.spawned.get(0)).pickupDelay, "26 pickupDelay=10");

        // --- 1.7.10 ---
        SymbolTable sym17 = buildSym17(true, true);
        Stub17Server srv17 = new Stub17Server();
        Stub17WorldServer ow17 = new Stub17WorldServer(0);
        srv17.worlds.put(Integer.valueOf(0), ow17);
        ReflectiveItemStackResolver res17 = new ReflectiveItemStackResolver(
                HostAbi.MC_1_7_10, sym17, loader(), null, null, null, null);
        res17.registerItem("stone", new Stub17Item("minecraft:stone", 64));
        HostWorldActions act17 = new HostWorldActions(HostAbi.MC_1_7_10, sym17, loader(), res17, null);
        byte[] p200Vel = HostWorldActions.encodeDropItems(0, vel, 4, 65, -2, stoneKey, 200L);
        check(act17.handleDropItems(srv17, p200Vel, 0, p200Vel.length), "17 drop 200 ok");
        checkEq(4, ow17.spawned.size(), "17 spawned 4");
        for (int i = 0; i < 4; i++) {
            Stub17EntityItem ei = (Stub17EntityItem) ow17.spawned.get(i);
            checkEq(expected200[i], ei.stack.stackSize, "17 split[" + i + "]");
            checkEq(10, ei.delay, "17 delayBeforeCanPickup == 10");
            checkNear(4.5, ei.x, 1e-9, "17 center x");
            checkNear(0.5, ei.motionX, 1e-6, "17 motionX");
            checkNear(0.25, ei.motionY, 1e-6, "17 motionY");
            checkNear(-0.125, ei.motionZ, 1e-6, "17 motionZ");
        }
        checkEq(4L, act17.spawnedEntityCount(), "17 spawned count");
    }

    private static void testDropItemsMetadataAndFailClosed() throws Exception {
        long cardHash = Xxh64.hash("laserio:card_item");
        ComponentInternBridge bridge = new ComponentInternBridge();
        int metaId = bridge.internPatch(Arrays.asList(
                ComponentEntry.present(ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(17)),
                ComponentEntry.present(ComponentInternBridge.KEY_UNBREAKABLE,
                        ComponentInternBridge.encodeBoolPayload(true))));
        check(metaId != 0, "interned metaId != 0");
        long cardMetaKey = HostWorldActions.packItemKey(cardHash, metaId);
        long cardPlainKey = HostWorldActions.packItemKey(cardHash, 0);
        long cardUnknownMeta = HostWorldActions.packItemKey(cardHash, metaId + 999);

        StubModItem cardItem = new StubModItem("laserio:card_item", 64);
        HostPatchBridge patchBridge = new HostPatchBridge() {
            @Override
            public Object getComponentsPatch(Object hostStack) {
                return ((StubModStack) hostStack).appliedPatch;
            }
            @Override
            public boolean isPatchEmpty(Object hostPatch) {
                return hostPatch == null || ((StubModPatch) hostPatch).isEmpty();
            }
            @Override
            public Map<String, Optional<Object>> readPatchEntries(Object hostPatch) {
                return ((StubModPatch) hostPatch).entries;
            }
            @Override
            public Object buildPatch(Map<String, Optional<Object>> entries) {
                return new StubModPatch(new HashMap<String, Optional<Object>>(entries));
            }
            @Override
            public Object createStack(long itemHash, int count, Object hostPatch) {
                // Return null so ReflectiveItemStackResolver uses the applyComponentsAndValidate path.
                return null;
            }
        };
        NbtOpsCodec stubCodec = new NbtOpsCodec() {
            @Override
            public Tag encodeToNbt(String keyId, Object value) throws IOException {
                return NbtOpsCodec.DEFAULT.encodeToNbt(keyId, value);
            }
            @Override
            public Object decodeFromNbt(String keyId, Tag tag) {
                if (tag instanceof IntTag) {
                    return Integer.valueOf(((IntTag) tag).value());
                }
                if (tag instanceof ByteTag) {
                    return Boolean.valueOf(((ByteTag) tag).value() != 0);
                }
                return tag != null ? tag.toString() : null;
            }
        };
        ModernComponentSerializer modSer = new ModernComponentSerializer(stubCodec, patchBridge);

        // 1.21.1 success: MCP1 patch restored on every split stack (130 -> 64 + 64 + 2).
        SymbolTable sym21 = buildSym21(true, true, true, true);
        StubModServer srv21 = new StubModServer();
        StubModServerLevel ow21 = new StubModServerLevel(StubModLevel.OW);
        srv21.putLevel(ow21);
        ReflectiveItemStackResolver res21 = new ReflectiveItemStackResolver(
                HostAbi.MC_1_21_1, sym21, loader(), bridge, modSer, null, null);
        res21.registerItem("laserio:card_item", cardItem);
        HostWorldActions act21 = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res21, null);

        byte[] p130 = HostWorldActions.encodeDropItems(0, 0, 2, 64, 2, cardMetaKey, 130L);
        check(act21.handleDropItems(srv21, p130, 0, p130.length), "21 MCP1 drop ok");
        checkEq(3, ow21.spawned.size(), "21 MCP1 spawned 3");
        for (int i = 0; i < 3; i++) {
            StubModStack st = ((StubModItemEntity) ow21.spawned.get(i)).stack;
            check(st.appliedPatch != null, "21 MCP1 patch applied on chunk " + i);
            check(st.appliedPatch.entries.containsKey(ComponentInternBridge.KEY_DAMAGE), "21 damage present");
            check(st.appliedPatch.entries.containsKey(ComponentInternBridge.KEY_UNBREAKABLE), "21 unbreakable present");
        }

        // Fail closed 1: unknown metaId -> false, 0 spawned (no bare stack).
        ow21.spawned.clear();
        byte[] pUnk = HostWorldActions.encodeDropItems(0, 0, 2, 64, 2, cardUnknownMeta, 1L);
        check(!act21.handleDropItems(srv21, pUnk, 0, pUnk.length), "21 unknown metaId rejected");
        checkEq(0, ow21.spawned.size(), "21 unknown metaId spawned 0");

        // Fail closed 2: multi-entry atomicity (valid plain + failing meta -> 0 spawned).
        byte[] pMixed = HostWorldActions.encodeDropItems(0, 0, 2, 64, 2,
                new long[] { cardPlainKey, cardUnknownMeta }, new long[] { 5L, 1L });
        check(!act21.handleDropItems(srv21, pMixed, 0, pMixed.length), "21 mixed invalid meta rejected");
        checkEq(0, ow21.spawned.size(), "21 mixed drop spawned 0 (atomic)");

        // Fail closed 3: no ComponentInternBridge -> false, 0 spawned.
        ReflectiveItemStackResolver noBridge = new ReflectiveItemStackResolver(
                HostAbi.MC_1_21_1, sym21, loader(), null, modSer, null, null);
        noBridge.registerItem("laserio:card_item", cardItem);
        HostWorldActions actNoBridge = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), noBridge, null);
        check(!actNoBridge.handleDropItems(srv21, p130, 0, p130.length), "21 no bridge rejects metaId");
        checkEq(0, ow21.spawned.size(), "21 no bridge spawned 0");

        // Fail closed 4: ModernComponentSerializer without HostPatchBridge -> false, 0 spawned.
        ReflectiveItemStackResolver noPatchBridge = new ReflectiveItemStackResolver(
                HostAbi.MC_1_21_1, sym21, loader(), bridge, ModernComponentSerializer.INSTANCE, null, null);
        noPatchBridge.registerItem("laserio:card_item", cardItem);
        HostWorldActions actNoPb = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), noPatchBridge, null);
        check(!actNoPb.handleDropItems(srv21, p130, 0, p130.length), "21 no host patch bridge rejects metaId");
        checkEq(0, ow21.spawned.size(), "21 no host patch bridge spawned 0");

        // Fail closed 5: applyComponents throws -> false, 0 spawned.
        StubModStack.throwOnApply = true;
        try {
            check(!act21.handleDropItems(srv21, p130, 0, p130.length), "21 throwing applyPatch rejects metaId");
            checkEq(0, ow21.spawned.size(), "21 throwing applyPatch spawned 0");
        } finally {
            StubModStack.throwOnApply = false;
        }

        // Fail closed 6: applyComponents unbound -> false, 0 spawned.
        SymbolTable symNoApply = buildSym21(true, true, true, false);
        ReflectiveItemStackResolver resNoApply = new ReflectiveItemStackResolver(
                HostAbi.MC_1_21_1, symNoApply, loader(), bridge, modSer, null, null);
        resNoApply.registerItem("laserio:card_item", cardItem);
        HostWorldActions actNoApply = new HostWorldActions(HostAbi.MC_1_21_1, symNoApply, loader(), resNoApply, null);
        check(!actNoApply.handleDropItems(srv21, p130, 0, p130.length), "21 unbound applyPatch rejects metaId");
        checkEq(0, ow21.spawned.size(), "21 unbound applyPatch spawned 0");

        // 26.1.2 direct hostStack return from HostPatchBridge.
        HostPatchBridge directBridge = new HostPatchBridge() {
            @Override public Object getComponentsPatch(Object s) { return ((StubModStack) s).appliedPatch; }
            @Override public boolean isPatchEmpty(Object p) { return ((StubModPatch) p).isEmpty(); }
            @Override public Map<String, Optional<Object>> readPatchEntries(Object p) { return ((StubModPatch) p).entries; }
            @Override public Object buildPatch(Map<String, Optional<Object>> e) { return new StubModPatch(e); }
            @Override
            public Object createStack(long ih, int cnt, Object hp) {
                StubModStack s = new StubModStack(cardItem, cnt);
                s.appliedPatch = (StubModPatch) hp;
                return s;
            }
        };
        SymbolTable sym26 = buildSym26(true);
        StubModServer srv26 = new StubModServer();
        StubModServerLevel ow26 = new StubModServerLevel(StubModLevel.OW);
        srv26.putLevel(ow26);
        ReflectiveItemStackResolver res26 = new ReflectiveItemStackResolver(
                HostAbi.MC_26_1_2, sym26, loader(), bridge,
                new ModernComponentSerializer(stubCodec, directBridge), null, null);
        res26.registerItem("laserio:card_item", cardItem);
        HostWorldActions act26 = new HostWorldActions(HostAbi.MC_26_1_2, sym26, loader(), res26, null);
        check(act26.handleDropItems(srv26, p130, 0, p130.length), "26 MCP1 direct hostStack ok");
        checkEq(3, ow26.spawned.size(), "26 MCP1 spawned 3");
        check(((StubModItemEntity) ow26.spawned.get(0)).stack.appliedPatch != null, "26 patch preserved");

        // 1.7.10 MCP1 metadata preserved (damage + NBT) and fail-closed on NBT failure.
        SymbolTable sym17 = buildSym17(true, true);
        Stub17Server srv17 = new Stub17Server();
        Stub17WorldServer ow17 = new Stub17WorldServer(0);
        srv17.worlds.put(Integer.valueOf(0), ow17);
        Stub17Item card17 = new Stub17Item("laserio:card_item", 64);
        ReflectiveItemStackResolver res17 = new ReflectiveItemStackResolver(
                HostAbi.MC_1_7_10, sym17, loader(), bridge, null, null, null);
        res17.registerItem("laserio:card_item", card17);
        final AtomicBoolean failNbt = new AtomicBoolean(false);
        res17.setLegacyNbtReader(new LegacyNbtReader() {
            @Override
            public Object readCompound(byte[] nbtBytes) throws IOException {
                if (failNbt.get()) {
                    throw new IOException("corrupt nbt");
                }
                return new Stub17Nbt(nbtBytes);
            }
        });
        HostWorldActions act17 = new HostWorldActions(HostAbi.MC_1_7_10, sym17, loader(), res17, null);
        check(act17.handleDropItems(srv17, p130, 0, p130.length), "17 MCP1 drop ok");
        checkEq(3, ow17.spawned.size(), "17 MCP1 spawned 3");
        Stub17Stack s17 = ((Stub17EntityItem) ow17.spawned.get(0)).stack;
        checkEq(17, s17.itemDamage, "17 damage restored");
        check(s17.tag != null && s17.tag.raw.length > 0, "17 NBT tag restored");

        // 1.7.10 fail closed when NBT reader fails.
        ow17.spawned.clear();
        failNbt.set(true);
        check(!act17.handleDropItems(srv17, p130, 0, p130.length), "17 NBT read failure rejects metaId");
        checkEq(0, ow17.spawned.size(), "17 NBT failure spawned 0");

        // 1.7.10 fail closed when setTagCompound is unbound.
        failNbt.set(false);
        SymbolTable sym17NoTag = buildSym17(true, false);
        ReflectiveItemStackResolver res17NoTag = new ReflectiveItemStackResolver(
                HostAbi.MC_1_7_10, sym17NoTag, loader(), bridge, null, null, null);
        res17NoTag.registerItem("laserio:card_item", card17);
        res17NoTag.setLegacyNbtReader(new LegacyNbtReader() {
            @Override public Object readCompound(byte[] b) { return new Stub17Nbt(b); }
        });
        HostWorldActions act17NoTag = new HostWorldActions(HostAbi.MC_1_7_10, sym17NoTag, loader(), res17NoTag, null);
        check(!act17NoTag.handleDropItems(srv17, p130, 0, p130.length), "17 unbound setTag rejects metaId");
        checkEq(0, ow17.spawned.size(), "17 unbound setTag spawned 0");
    }

    private static void testDropItemsProxyItemDefAndRegistry() throws Exception {
        String id = "enderio:conduit_energy";
        long hash = Xxh64.hash(id);
        StubModItem item = new StubModItem(id, 64);
        StubModBuiltIn.ITEMS.clear();
        StubModBuiltIn.ITEMS.add(item);

        byte[] rawDef = new byte[ItemDef88.STRIDE];
        putLe64(rawDef, ItemDef88.OFF_ID_HASH, hash);
        rawDef[ItemDef88.OFF_MAX_STACK] = 64;
        ItemDef88 def = ItemDef88.decodeRecord(rawDef, 0, 777, id);
        ProxyItemFactory.registerItemDef(def);
        try {
            SymbolTable sym21 = buildSym21(true, true, true, true);
            StubModServer srv = new StubModServer();
            StubModServerLevel ow = new StubModServerLevel(StubModLevel.OW);
            srv.putLevel(ow);
            // Default constructor resolver must lazily scan BuiltInRegistries.ITEM and resolve raw defId 777 via wire id28=778 (and raw defId 0 via wire id28=1).
            ItemDef88 def0 = ItemDef88.decodeRecord(rawDef, 0, 0, id);
            ProxyItemFactory.registerItemDef(def0);
            HostWorldActions act = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), null);
            long defKey = HostWorldActions.packResourceKey(HostWorldActions.RESOURCE_KIND_ITEM, 778, 0);
            byte[] payload = HostWorldActions.encodeDropItems(0, 0, 5, 65, 5, defKey, 12L);
            check(act.handleDropItems(srv, payload, 0, payload.length), "proxy defId drop ok");
            checkEq(1, ow.spawned.size(), "proxy defId spawned 1");
            StubModItemEntity ie = (StubModItemEntity) ow.spawned.get(0);
            check(ie.stack.item == item, "proxy defId resolved exact registry item");
            checkEq(12, ie.stack.count, "proxy defId count 12");

            long defKey0 = HostWorldActions.packResourceKey(HostWorldActions.RESOURCE_KIND_ITEM, 1, 0);
            byte[] payload0 = HostWorldActions.encodeDropItems(0, 0, 5, 65, 5, defKey0, 4L);
            check(act.handleDropItems(srv, payload0, 0, payload0.length), "proxy rawDefId=0 (wire id28=1) drop ok");
            checkEq(2, ow.spawned.size(), "proxy rawDefId=0 spawned 2nd stack");
        } finally {
            ProxyItemFactory.clearItemDefs();
            StubModBuiltIn.ITEMS.clear();
        }
    }

    private static void testDropItemsRetryQueueAndOverflow() throws Exception {
        long stoneHash = Xxh64.hash("minecraft:stone");
        long stoneKey = HostWorldActions.packItemKey(stoneHash, 0);
        StubModItem stone = new StubModItem("minecraft:stone", 64);

        SymbolTable sym21 = buildSym21(true, true, true, true);
        ReflectiveItemStackResolver res = new ReflectiveItemStackResolver(
                HostAbi.MC_1_21_1, sym21, loader(), null, null, null, null);
        res.registerItem("minecraft:stone", stone);
        HostWorldActions act = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res, null);

        StubModServer srv = new StubModServer();
        byte[] owDrop = HostWorldActions.encodeDropItems(0, 0, 1, 64, 1, stoneKey, 10L);
        byte[] netherDrop = HostWorldActions.encodeDropItems(-1, 0, 2, 64, 2, stoneKey, 20L);

        check(act.handleDropItems(null, owDrop, 0, owDrop.length), "null server queues owDrop");
        check(act.handleDropItems(srv, netherDrop, 0, netherDrop.length), "unloaded nether queues netherDrop");
        checkEq(2, act.pendingDropCount(), "2 pending drops");
        checkEq(0, act.flushPendingDrops(srv), "flush with no levels loaded returns 0");
        checkEq(2, act.pendingDropCount(), "both remain queued");

        // Load overworld only: owDrop flushes, netherDrop stays.
        StubModServerLevel ow = new StubModServerLevel(StubModLevel.OW);
        srv.putLevel(ow);
        checkEq(1, act.flushPendingDrops(srv), "flush drains overworld only");
        checkEq(1, act.pendingDropCount(), "nether still pending");
        checkEq(1, ow.spawned.size(), "overworld received 1 entity");
        checkEq(10, ((StubModItemEntity) ow.spawned.get(0)).stack.count, "owDrop count 10");

        // Load nether: netherDrop flushes.
        StubModServerLevel nether = new StubModServerLevel(StubModLevel.NETHER);
        srv.putLevel(nether);
        checkEq(1, act.flushPendingDrops(srv), "flush drains nether");
        checkEq(0, act.pendingDropCount(), "queue empty");
        checkEq(1, nether.spawned.size(), "nether received 1 entity");

        // Fill queue to exact MAX_PENDING_DROPS = 256, verify 257th returns false.
        byte[] endDrop = HostWorldActions.encodeDropItems(1, 0, 0, 64, 0, stoneKey, 1L);
        for (int i = 0; i < HostWorldActions.MAX_PENDING_DROPS; i++) {
            check(act.handleDropItems(srv, endDrop, 0, endDrop.length), "enqueue #" + i);
        }
        checkEq(HostWorldActions.MAX_PENDING_DROPS, act.pendingDropCount(), "queue at exact cap 256");
        check(!act.handleDropItems(srv, endDrop, 0, endDrop.length), "257th rejected");
        checkEq(HostWorldActions.MAX_PENDING_DROPS, act.pendingDropCount(), "queue stays 256");
        checkEq(1L, act.pendingOverflowCount(), "overflow count == 1");
        act.clearPendingDrops();
        checkEq(0, act.pendingDropCount(), "cleared");
    }

    private static void testDropItemsRequeueOnlyWhatDidNotSpawn() throws Exception {
        SymbolTable sym21 = buildSym21(true, true, true, true);
        StubModItem stone = new StubModItem("minecraft:stone", 64);
        StubModItem dirt = new StubModItem("minecraft:dirt", 64);
        StubModItem card = new StubModItem("laserio:card_item", 64);
        long stoneHash = Xxh64.hash("minecraft:stone");
        long dirtHash = Xxh64.hash("minecraft:dirt");
        long cardHash = Xxh64.hash("laserio:card_item");
        long stoneKey = HostWorldActions.packItemKey(stoneHash, 0);
        long dirtKey = HostWorldActions.packItemKey(dirtHash, 0);

        // 1a. Cached MCP1 patch fallback when ModernComponentSerializer has no bound HostPatchBridge.
        ComponentInternBridge bridge = new ComponentInternBridge();
        int metaId = bridge.internPatch(Arrays.asList(
                ComponentEntry.present(ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(7))));
        int otherMetaId = bridge.internPatch(Arrays.asList(
                ComponentEntry.present(ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(9))));
        check(metaId != 0 && otherMetaId != 0 && metaId != otherMetaId, "distinct interned metaIds");

        Map<String, Optional<Object>> cachedEntries = new HashMap<String, Optional<Object>>();
        cachedEntries.put(ComponentInternBridge.KEY_DAMAGE, Optional.<Object>of(Integer.valueOf(7)));
        StubModPatch cachedPatch = new StubModPatch(cachedEntries);

        ReflectiveItemStackResolver fallbackRes = new ReflectiveItemStackResolver(
                HostAbi.MC_1_21_1, sym21, loader(), bridge, ModernComponentSerializer.INSTANCE, null, null);
        fallbackRes.registerItem("laserio:card_item", card);
        fallbackRes.registerHostPatch(metaId, cachedPatch);
        // Also pre-register an unknown metaId (never interned in bridge); must remain rejected.
        int unknownMetaId = metaId ^ 0x55555;
        if (unknownMetaId == 0 || unknownMetaId == metaId || unknownMetaId == otherMetaId) {
            unknownMetaId = 0x1234567;
        }
        fallbackRes.registerHostPatch(unknownMetaId, cachedPatch);

        StubModServer srv = new StubModServer();
        StubModServerLevel ow = new StubModServerLevel(StubModLevel.OW);
        srv.putLevel(ow);
        HostWorldActions actMeta = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), fallbackRes, null);

        byte[] pCard130 = HostWorldActions.encodeDropItems(
                0, 0, 1, 64, 1, HostWorldActions.packItemKey(cardHash, metaId), 130L);
        check(actMeta.handleDropItems(srv, pCard130, 0, pCard130.length), "cached MCP1 fallback spawns 130");
        checkEq(3, ow.spawned.size(), "cached MCP1 fallback spawned 3 chunks");
        for (int i = 0; i < 3; i++) {
            StubModStack st = ((StubModItemEntity) ow.spawned.get(i)).stack;
            check(st.appliedPatch == cachedPatch, "cached MCP1 patch applied to chunk " + i);
        }

        ow.spawned.clear();
        byte[] pOther = HostWorldActions.encodeDropItems(
                0, 0, 1, 64, 1, HostWorldActions.packItemKey(cardHash, otherMetaId), 1L);
        check(!actMeta.handleDropItems(srv, pOther, 0, pOther.length), "uncached metaId still rejected");
        checkEq(0, ow.spawned.size(), "uncached metaId spawned 0");

        byte[] pUnknown = HostWorldActions.encodeDropItems(
                0, 0, 1, 64, 1, HostWorldActions.packItemKey(cardHash, unknownMetaId), 1L);
        check(!actMeta.handleDropItems(srv, pUnknown, 0, pUnknown.length), "unknown metaId rejected despite cached entry");
        checkEq(0, ow.spawned.size(), "unknown metaId spawned 0");

        // Clearing the intern bridge resets IDs; recycled metaId must not inherit the old cached patch.
        long oldEpoch = bridge.clearEpoch();
        bridge.clear();
        check(bridge.clearEpoch() > oldEpoch, "bridge.clear increments clearEpoch");
        int recycledMetaId = bridge.internPatch(Arrays.asList(
                ComponentEntry.present(ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(99))));
        checkEq(metaId, recycledMetaId, "bridge.clear recycles metaId 1 for new patch");
        byte[] pRecycled = HostWorldActions.encodeDropItems(
                0, 0, 1, 64, 1, HostWorldActions.packItemKey(cardHash, recycledMetaId), 1L);
        check(!actMeta.handleDropItems(srv, pRecycled, 0, pRecycled.length),
                "recycled metaId rejects instead of applying stale cached patch");
        checkEq(0, ow.spawned.size(), "recycled metaId spawned 0");
        check(fallbackRes.resolveItemStack(0L, HostWorldActions.foldId28(cardHash), 1, recycledMetaId) == null,
                "resolver fails closed on recycled metaId across bridge clear");

        // Stale-epoch registration is ignored, while current-epoch registration and explicit clearHostPatches work.
        fallbackRes.registerHostPatch(recycledMetaId, cachedPatch, oldEpoch);
        check(fallbackRes.resolveItemStack(0L, HostWorldActions.foldId28(cardHash), 1, recycledMetaId) == null,
                "stale-epoch registerHostPatch is ignored");
        Map<String, Optional<Object>> nextEntries = new HashMap<String, Optional<Object>>();
        nextEntries.put(ComponentInternBridge.KEY_DAMAGE, Optional.<Object>of(Integer.valueOf(99)));
        StubModPatch nextPatch = new StubModPatch(nextEntries);
        fallbackRes.registerHostPatch(recycledMetaId, nextPatch);
        check(actMeta.handleDropItems(srv, pRecycled, 0, pRecycled.length), "new cached patch spawns after clear");
        checkEq(1, ow.spawned.size(), "new cached patch spawned 1 entity");
        check(((StubModItemEntity) ow.spawned.get(0)).stack.appliedPatch == nextPatch,
                "new cached patch applied instead of stale patch");
        ow.spawned.clear();
        fallbackRes.clearHostPatches();
        check(!actMeta.handleDropItems(srv, pRecycled, 0, pRecycled.length),
                "clearHostPatches drops cached patch immediately");
        checkEq(0, ow.spawned.size(), "clearHostPatches spawned 0");

        // 1b. Atomic split-drop tracking: 65 (64 + 1) failing on 2nd entity requeues only 1.
        ReflectiveItemStackResolver res = new ReflectiveItemStackResolver(
                HostAbi.MC_1_21_1, sym21, loader(), null, null, null, null);
        res.registerItem("minecraft:stone", stone);
        res.registerItem("minecraft:dirt", dirt);
        HostWorldActions act = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res, null);

        ow.spawned.clear();
        ow.addCalls = 0;
        ow.rejectOnAddCall = 2;
        byte[] p65 = HostWorldActions.encodeDropItems(0, 0, 2, 64, 2, stoneKey, 65L);
        check(act.handleDropItems(srv, p65, 0, p65.length), "partial 65 drop returns true after queuing remainder");
        checkEq(1, ow.spawned.size(), "first chunk (64) spawned");
        checkEq(64, ((StubModItemEntity) ow.spawned.get(0)).stack.count, "first chunk count == 64");
        checkEq(1, act.pendingDropCount(), "only remainder queued");

        ow.rejectOnAddCall = -1;
        checkEq(1, act.flushPendingDrops(srv), "flush spawns remaining 1");
        checkEq(0, act.pendingDropCount(), "queue empty after remainder flush");
        checkEq(2, ow.spawned.size(), "total 2 entities spawned (no duplication)");
        checkEq(1, ((StubModItemEntity) ow.spawned.get(1)).stack.count, "second chunk count == 1");
        checkEq(0L, act.failedFlushCount(), "no failed flush on partial recovery");

        // Multi-entry partial drop [stone 65, dirt 10] failing on 2nd entity requeues [stone 1, dirt 10].
        ow.spawned.clear();
        ow.addCalls = 0;
        ow.rejectOnAddCall = 2;
        byte[] pMulti = HostWorldActions.encodeDropItems(
                0, 0, 2, 64, 2, new long[] { stoneKey, dirtKey }, new long[] { 65L, 10L });
        check(act.handleDropItems(srv, pMulti, 0, pMulti.length), "multi partial queued");
        checkEq(1, ow.spawned.size(), "multi spawned stone 64");
        checkEq(1, act.pendingDropCount(), "multi remainder queued");
        ow.rejectOnAddCall = -1;
        checkEq(1, act.flushPendingDrops(srv), "multi flush completed");
        checkEq(3, ow.spawned.size(), "multi total 3 entities");
        checkEq(1, ((StubModItemEntity) ow.spawned.get(1)).stack.count, "multi remainder stone 1");
        checkEq(10, ((StubModItemEntity) ow.spawned.get(2)).stack.count, "multi remainder dirt 10");

        // Failure on 1st entity spawns 0, returns false, and does not queue.
        ow.spawned.clear();
        ow.rejectSpawn = true;
        check(!act.handleDropItems(srv, p65, 0, p65.length), "first-entity failure returns false");
        checkEq(0, ow.spawned.size(), "first-entity failure spawned 0");
        checkEq(0, act.pendingDropCount(), "first-entity failure not queued");
        ow.rejectSpawn = false;

        // Partial drop during flushPendingDrops (queued while unloaded) requeues only remainder 1.
        StubModServer srvPartial = new StubModServer();
        check(act.handleDropItems(srvPartial, p65, 0, p65.length), "queue 65 while unloaded");
        StubModServerLevel owPartial = new StubModServerLevel(StubModLevel.OW);
        owPartial.rejectOnAddCall = 2;
        srvPartial.putLevel(owPartial);
        checkEq(0, act.flushPendingDrops(srvPartial), "partial flush returns 0 completed");
        checkEq(1, owPartial.spawned.size(), "partial flush spawned 64");
        checkEq(1, act.pendingDropCount(), "partial flush kept remainder queued");
        checkEq(0L, act.failedFlushCount(), "partial flush not discarded");
        owPartial.rejectOnAddCall = -1;
        checkEq(1, act.flushPendingDrops(srvPartial), "second flush spawns remaining 1");
        checkEq(2, owPartial.spawned.size(), "partial flush total 2 entities");
        checkEq(1, ((StubModItemEntity) owPartial.spawned.get(1)).stack.count, "partial flush remainder == 1");
        checkEq(0, act.pendingDropCount(), "partial flush queue empty");

        // 1c. In-flight flush capacity reservation prevents concurrent enqueue from crowding out 256 queued drops.
        final HostWorldActions actCap = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res, null);
        final StubModServer srvCap = new StubModServer();
        long expectedSum = 0L;
        for (int i = 0; i < HostWorldActions.MAX_PENDING_DROPS; i++) {
            int cnt = (i % 63) + 1; // 1..63 (never 64)
            expectedSum += cnt;
            byte[] drop = HostWorldActions.encodeDropItems(1, 0, i, 64, 0, stoneKey, cnt);
            check(actCap.handleDropItems(srvCap, drop, 0, drop.length), "cap enqueue #" + i);
        }
        checkEq(HostWorldActions.MAX_PENDING_DROPS, actCap.pendingDropCount(), "cap at 256");

        final AtomicBoolean injectedAttempted = new AtomicBoolean(false);
        final AtomicBoolean intruderAccepted = new AtomicBoolean(true);
        final AtomicLong observedPendingDuringFlush = new AtomicLong(-1L);
        final byte[] intruder = HostWorldActions.encodeDropItems(1, 0, 999, 64, 0, stoneKey, 64L);
        srvCap.onLevelFor = new Runnable() {
            @Override
            public void run() {
                if (injectedAttempted.compareAndSet(false, true)) {
                    observedPendingDuringFlush.set(actCap.pendingDropCount());
                    intruderAccepted.set(actCap.handleDropItems(null, intruder, 0, intruder.length));
                }
            }
        };
        checkEq(0, actCap.flushPendingDrops(srvCap), "unloaded flush returns 0");
        srvCap.onLevelFor = null;
        check(injectedAttempted.get(), "concurrent enqueue attempted mid-flush");
        checkEq(HostWorldActions.MAX_PENDING_DROPS, observedPendingDuringFlush.get(), "in-flight count visible mid-flush");
        check(!intruderAccepted.get(), "257th enqueue rejected while 256 in flight");
        checkEq(HostWorldActions.MAX_PENDING_DROPS, actCap.pendingDropCount(), "all 256 original drops retained");
        checkEq(1L, actCap.pendingOverflowCount(), "only intruder counted as overflow (zero requeue drops)");

        StubModServerLevel end = new StubModServerLevel(StubModLevel.END);
        srvCap.putLevel(end);
        checkEq(HostWorldActions.MAX_PENDING_DROPS, actCap.flushPendingDrops(srvCap), "all 256 originals flushed");
        checkEq(0, actCap.pendingDropCount(), "queue empty after flushing 256");
        long actualSum = 0L;
        for (int i = 0; i < end.spawned.size(); i++) {
            int c = ((StubModItemEntity) end.spawned.get(i)).stack.count;
            check(c != 64, "intruder drop never evicted an original");
            actualSum += c;
        }
        checkEq(expectedSum, actualSum, "exact sum of all 256 original drops preserved");

        // 1d. Live split drop (64 + 1) reserves a pending slot before spawning the first entity.
        HostWorldActions actFull = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res, null);
        StubModServer srvFull = new StubModServer();
        StubModServerLevel owFull = new StubModServerLevel(StubModLevel.OW);
        srvFull.putLevel(owFull);
        for (int i = 0; i < HostWorldActions.MAX_PENDING_DROPS; i++) {
            byte[] filler = HostWorldActions.encodeDropItems(1, 0, i, 64, 0, stoneKey, 1L);
            check(actFull.handleDropItems(srvFull, filler, 0, filler.length), "fill 256 slot #" + i);
        }
        checkEq(HostWorldActions.MAX_PENDING_DROPS, actFull.pendingDropCount(), "full queue at 256");
        check(!actFull.handleDropItems(srvFull, p65, 0, p65.length),
                "65-item split drop rejected at 256/256 before spawning");
        checkEq(0, owFull.spawned.size(), "0 entities spawned when split drop rejected at 256/256");
        checkEq(0, owFull.addCalls, "addEntity never called when split drop rejected at 256/256");
        checkEq(HostWorldActions.MAX_PENDING_DROPS, actFull.pendingDropCount(), "queue stays 256");
        checkEq(1L, actFull.pendingOverflowCount(), "overflow incremented once on split drop rejection");

        // Single-entity drop (64) needs no reservation and still spawns at 256/256.
        byte[] p64 = HostWorldActions.encodeDropItems(0, 0, 2, 64, 2, stoneKey, 64L);
        check(actFull.handleDropItems(srvFull, p64, 0, p64.length), "single 64 drop still succeeds at 256/256");
        checkEq(1, owFull.spawned.size(), "single 64 drop spawned 1 entity");
        checkEq(HostWorldActions.MAX_PENDING_DROPS, actFull.pendingDropCount(), "queue still 256");

        // At 255/256, split drop 65 (64 + 1) reserves slot 256, blocks concurrent intruder, and queues 1 remainder.
        final HostWorldActions act255 = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res, null);
        StubModServer srv255 = new StubModServer();
        final StubModServerLevel ow255 = new StubModServerLevel(StubModLevel.OW);
        srv255.putLevel(ow255);
        for (int i = 0; i < HostWorldActions.MAX_PENDING_DROPS - 1; i++) {
            byte[] filler = HostWorldActions.encodeDropItems(1, 0, i, 64, 0, stoneKey, 1L);
            check(act255.handleDropItems(srv255, filler, 0, filler.length), "fill 255 slot #" + i);
        }
        checkEq(HostWorldActions.MAX_PENDING_DROPS - 1, act255.pendingDropCount(), "queue at 255/256");
        final AtomicLong seenDuringSplit = new AtomicLong(-1L);
        final AtomicBoolean intruderDuringSplit = new AtomicBoolean(true);
        final byte[] splitIntruder = HostWorldActions.encodeDropItems(1, 0, 500, 64, 0, stoneKey, 7L);
        ow255.rejectOnAddCall = 2;
        ow255.onAddEntity = new Runnable() {
            @Override
            public void run() {
                if (ow255.addCalls == 1) {
                    seenDuringSplit.set(act255.pendingDropCount());
                    intruderDuringSplit.set(
                            act255.handleDropItems(null, splitIntruder, 0, splitIntruder.length));
                }
            }
        };
        check(act255.handleDropItems(srv255, p65, 0, p65.length),
                "65-item split drop at 255/256 returns true with remainder queued");
        ow255.onAddEntity = null;
        checkEq(HostWorldActions.MAX_PENDING_DROPS, seenDuringSplit.get(),
                "reserved slot visible as 256/256 during live split spawn");
        check(!intruderDuringSplit.get(), "concurrent intruder rejected while 256th slot reserved");
        checkEq(1, ow255.spawned.size(), "64 chunk spawned at 255/256");
        checkEq(64, ((StubModItemEntity) ow255.spawned.get(0)).stack.count, "first chunk == 64");
        checkEq(HostWorldActions.MAX_PENDING_DROPS, act255.pendingDropCount(),
                "reserved slot converted into 256th queued remainder");
        checkEq(1L, act255.pendingOverflowCount(), "only intruder incremented overflow");

        ow255.rejectOnAddCall = -1;
        checkEq(1, act255.flushPendingDrops(srv255), "flushing loaded overworld spawns queued remainder 1");
        checkEq(2, ow255.spawned.size(), "total 2 entities spawned after flush");
        checkEq(1, ((StubModItemEntity) ow255.spawned.get(1)).stack.count, "remainder count == 1");
        checkEq(HostWorldActions.MAX_PENDING_DROPS - 1, act255.pendingDropCount(),
                "255 unloaded-dim fillers remain queued");

        // Full success and first-entity failure both release the reserved slot back to 255/256.
        ow255.addCalls = 0;
        ow255.rejectSpawn = true;
        check(!act255.handleDropItems(srv255, p65, 0, p65.length), "first-entity fail returns false at 255/256");
        checkEq(HostWorldActions.MAX_PENDING_DROPS - 1, act255.pendingDropCount(), "slot released after first fail");
        ow255.rejectSpawn = false;
        check(act255.handleDropItems(srv255, p65, 0, p65.length), "full 65 drop succeeds at 255/256");
        checkEq(HostWorldActions.MAX_PENDING_DROPS - 1, act255.pendingDropCount(), "slot released after full spawn");

        // clearPendingDrops() mid-spawn preserves the clear, discards the 1-item remainder,
        // and reports DROP_PARTIAL_CANCELLED distinctly from a 0-spawn rejection.
        final HostWorldActions actClr = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res, null);
        checkEq(DropOutcome.Kind.NONE, actClr.lastDropOutcome().kind(), "initial lastDropOutcome is NONE");
        checkEq(0L, actClr.partialCancelledCount(), "initial partialCancelledCount is 0");
        StubModServer srvClr = new StubModServer();
        final StubModServerLevel owClr = new StubModServerLevel(StubModLevel.OW);
        srvClr.putLevel(owClr);
        owClr.rejectOnAddCall = 2;
        owClr.onAddEntity = new Runnable() {
            @Override
            public void run() {
                if (owClr.addCalls == 2) {
                    actClr.clearPendingDrops();
                }
            }
        };
        check(!actClr.handleDropItems(srvClr, p65, 0, p65.length),
                "split drop returns false when pending queue cleared mid-spawn");
        checkEq(0, actClr.pendingDropCount(), "pendingDropCount == 0 after mid-spawn clear (no underflow or leak)");
        checkEq(1, owClr.spawned.size(), "64 chunk already spawned before mid-spawn clear");
        checkEq(64, ((StubModItemEntity) owClr.spawned.get(0)).stack.count, "spawned chunk count == 64");
        checkEq(1L, actClr.partialCancelledCount(), "partialCancelledCount incremented to 1");
        DropOutcome clrOut = actClr.lastDropOutcome();
        checkEq(DropOutcome.Kind.PARTIAL_CANCELLED, clrOut.kind(), "lastDropOutcome is PARTIAL_CANCELLED");
        check(clrOut.isPartial(), "PARTIAL_CANCELLED isPartial");
        check(clrOut.isPartialCancelled(), "PARTIAL_CANCELLED isPartialCancelled");
        check(!clrOut.safeToRetryWholeCommand(), "PARTIAL_CANCELLED must not retry whole command");
        checkEq(64L, clrOut.spawnedItems(), "PARTIAL_CANCELLED spawnedItems == 64");
        checkEq(1L, clrOut.unspawnedItems(), "PARTIAL_CANCELLED unspawnedItems == 1");
        checkEq(1, clrOut.spawnedEntities(), "PARTIAL_CANCELLED spawnedEntities == 1");
        checkEq(1, clrOut.unspawnedEntities(), "PARTIAL_CANCELLED unspawnedEntities == 1");
        boolean sawPartialCancelledWarn = false;
        for (HostDiagRing.Entry entry : actClr.diagnostics().snapshot()) {
            if (entry.severity() == HostDiagRing.Severity.WARN
                    && "DROP_PARTIAL_CANCELLED".equals(entry.code())
                    && entry.message().contains("spawned=64")
                    && entry.message().contains("unspawned=1")) {
                sawPartialCancelledWarn = true;
            }
        }
        check(sawPartialCancelledWarn, "WARN DROP_PARTIAL_CANCELLED recorded with spawned=64 unspawned=1");

        // Contrast with a 0-spawn rejection: distinct REJECTED outcome, safe to retry, counter unchanged.
        owClr.onAddEntity = null;
        owClr.rejectOnAddCall = -1;
        owClr.rejectSpawn = true;
        check(!actClr.handleDropItems(srvClr, p65, 0, p65.length), "0-spawn rejection returns false");
        checkEq(DropOutcome.Kind.REJECTED, actClr.lastDropOutcome().kind(), "0-spawn rejection kind is REJECTED");
        check(actClr.lastDropOutcome().safeToRetryWholeCommand(), "0-spawn rejection safe to retry whole command");
        checkEq(0L, actClr.lastDropOutcome().spawnedItems(), "0-spawn rejection spawnedItems == 0");
        checkEq(65L, actClr.lastDropOutcome().unspawnedItems(), "0-spawn rejection unspawnedItems == 65");
        checkEq(1L, actClr.partialCancelledCount(), "0-spawn rejection did not increment partialCancelledCount");

        // Verify SPAWNED_ALL and QUEUED outcomes as well.
        owClr.rejectSpawn = false;
        check(actClr.handleDropItems(srvClr, p65, 0, p65.length), "full 65 drop succeeds");
        checkEq(DropOutcome.Kind.SPAWNED_ALL, actClr.lastDropOutcome().kind(), "full drop kind is SPAWNED_ALL");
        checkEq(65L, actClr.lastDropOutcome().spawnedItems(), "full drop spawnedItems == 65");
        check(actClr.handleDropItems(null, p65, 0, p65.length), "null server queues drop");
        checkEq(DropOutcome.Kind.QUEUED, actClr.lastDropOutcome().kind(), "queued drop kind is QUEUED");
        actClr.clearPendingDrops();

        // clearPendingDrops() mid-flush after partial spawn also records DROP_PARTIAL_CANCELLED.
        final HostWorldActions actFlushClr = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res, null);
        StubModServer srvFlushClr = new StubModServer();
        check(actFlushClr.handleDropItems(srvFlushClr, p65, 0, p65.length), "queue 65 for flush-clear test");
        final StubModServerLevel owFlushClr = new StubModServerLevel(StubModLevel.OW);
        owFlushClr.rejectOnAddCall = 2;
        owFlushClr.onAddEntity = new Runnable() {
            @Override
            public void run() {
                if (owFlushClr.addCalls == 2) {
                    actFlushClr.clearPendingDrops();
                }
            }
        };
        srvFlushClr.putLevel(owFlushClr);
        checkEq(0, actFlushClr.flushPendingDrops(srvFlushClr), "flush-clear returns 0 completed");
        checkEq(0, actFlushClr.pendingDropCount(), "flush-clear discarded remainder");
        checkEq(1L, actFlushClr.partialCancelledCount(), "flush-clear incremented partialCancelledCount");

        // 1d. VirtualMachineError on 2nd chunk of a 65-item flush requeues ONLY the 1-item suffix
        // (preserving trailing queued commands in order) and immediately rethrows the error.
        final HostWorldActions actVme = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res, null);
        StubModServer srvVme = new StubModServer();
        byte[] pDirt10 = HostWorldActions.encodeDropItems(0, 0, 2, 64, 2, dirtKey, 10L);
        check(actVme.handleDropItems(srvVme, p65, 0, p65.length), "queue 65 stone before VME flush");
        check(actVme.handleDropItems(srvVme, pDirt10, 0, pDirt10.length), "queue 10 dirt behind 65 stone");
        final StubModServerLevel owVme = new StubModServerLevel(StubModLevel.OW);
        final InternalError boom = new InternalError("simulated vm error on 2nd chunk");
        owVme.onAddEntity = new Runnable() {
            @Override
            public void run() {
                if (owVme.addCalls == 2) {
                    throw boom;
                }
            }
        };
        srvVme.putLevel(owVme);
        Throwable caughtVme = null;
        try {
            actVme.flushPendingDrops(srvVme);
        } catch (VirtualMachineError e) {
            caughtVme = e;
        }
        check(caughtVme == boom, "flushPendingDrops immediately rethrew exact VirtualMachineError");
        checkEq(1, owVme.spawned.size(), "only 1st chunk (64) spawned before VME");
        checkEq(64, ((StubModItemEntity) owVme.spawned.get(0)).stack.count, "1st chunk count == 64 before VME");
        checkEq(2, actVme.pendingDropCount(), "only 1-item suffix + trailing 10-dirt remain queued");

        owVme.onAddEntity = null;
        checkEq(2, actVme.flushPendingDrops(srvVme), "retry flush spawns 1-item suffix and trailing 10-dirt");
        checkEq(0, actVme.pendingDropCount(), "queue empty after VME recovery flush");
        checkEq(3, owVme.spawned.size(), "total 3 entities spawned with zero duplication");
        checkEq(1, ((StubModItemEntity) owVme.spawned.get(1)).stack.count, "requeued suffix count == 1 (not 65)");
        checkEq(10, ((StubModItemEntity) owVme.spawned.get(2)).stack.count, "trailing dirt count == 10 preserved");

        // Direct handleDropItems VME on 2nd chunk of 65 converts reserved slot into 1-item suffix and rethrows.
        final HostWorldActions actDirVme = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res, null);
        StubModServer srvDirVme = new StubModServer();
        final StubModServerLevel owDirVme = new StubModServerLevel(StubModLevel.OW);
        final InternalError dirBoom = new InternalError("simulated direct vm error on 2nd chunk");
        owDirVme.onAddEntity = new Runnable() {
            @Override
            public void run() {
                if (owDirVme.addCalls == 2) {
                    throw dirBoom;
                }
            }
        };
        srvDirVme.putLevel(owDirVme);
        Throwable caughtDirVme = null;
        try {
            actDirVme.handleDropItems(srvDirVme, p65, 0, p65.length);
        } catch (VirtualMachineError e) {
            caughtDirVme = e;
        }
        check(caughtDirVme == dirBoom, "direct handleDropItems immediately rethrew exact VirtualMachineError");
        checkEq(1, owDirVme.spawned.size(), "direct VME spawned 64 chunk");
        checkEq(1, actDirVme.pendingDropCount(), "direct VME converted reserved slot into 1-item suffix");
        checkEq(DropOutcome.Kind.PARTIAL_ERROR, actDirVme.lastDropOutcome().kind(), "direct VME outcome PARTIAL_ERROR");
        checkEq(64L, actDirVme.lastDropOutcome().spawnedItems(), "direct VME spawnedItems == 64");
        checkEq(1L, actDirVme.lastDropOutcome().unspawnedItems(), "direct VME unspawnedItems == 1");
        check(actDirVme.lastDropOutcome().remainderQueued(), "direct VME remainderQueued == true");
        check(!actDirVme.lastDropOutcome().safeToRetryWholeCommand(), "direct VME not safe to retry whole command");
        owDirVme.onAddEntity = null;
        checkEq(1, actDirVme.flushPendingDrops(srvDirVme), "direct VME recovery flush spawns remaining 1");
        checkEq(1, ((StubModItemEntity) owDirVme.spawned.get(1)).stack.count, "direct VME suffix count == 1");
        checkEq(0, actDirVme.pendingDropCount(), "direct VME queue empty after recovery");

        // 1e. InternalError thrown by HostDiagRing clock while logging HWA_DROP_PARTIAL_REQUEUE
        // (after HWA_DROP_SPAWN_FALSE) must leave strictly the 1-item suffix pending, not 1 + 65.
        final InternalError logBoom = new InternalError("simulated clock error on HWA_DROP_PARTIAL_REQUEUE");
        final AtomicBoolean logThrewOnce = new AtomicBoolean(false);
        final HostDiagRing[] logRingRef = new HostDiagRing[1];
        LongSupplier throwingMonoClock = new LongSupplier() {
            private long tick = 1L;

            @Override
            public long getAsLong() {
                HostDiagRing ring = logRingRef[0];
                if (!logThrewOnce.get() && ring != null) {
                    for (HostDiagRing.Entry entry : ring.snapshot()) {
                        if ("HWA_DROP_SPAWN_FALSE".equals(entry.code())) {
                            logThrewOnce.set(true);
                            throw logBoom;
                        }
                    }
                }
                return tick++;
            }
        };
        HostDiagRing logRing = new HostDiagRing(
                HostDiagRing.DEFAULT_CAPACITY,
                0L,
                new LongSupplier() {
                    @Override
                    public long getAsLong() {
                        return 1_700_000_000_000L;
                    }
                },
                throwingMonoClock);
        logRingRef[0] = logRing;
        HostWorldActions actLogVme = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res, logRing);
        StubModServer srvLogVme = new StubModServer();
        check(actLogVme.handleDropItems(srvLogVme, p65, 0, p65.length), "queue 65 before partial-requeue log error");
        StubModServerLevel owLogVme = new StubModServerLevel(StubModLevel.OW);
        owLogVme.rejectOnAddCall = 2;
        srvLogVme.putLevel(owLogVme);
        Throwable caughtLogVme = null;
        try {
            actLogVme.flushPendingDrops(srvLogVme);
        } catch (InternalError e) {
            caughtLogVme = e;
        }
        check(caughtLogVme == logBoom, "flushPendingDrops rethrew InternalError from HWA_DROP_PARTIAL_REQUEUE log");
        check(logThrewOnce.get(), "throwing clock triggered once after HWA_DROP_SPAWN_FALSE");
        checkEq(1, owLogVme.spawned.size(), "64 chunk spawned before partial-requeue log error");
        checkEq(64, ((StubModItemEntity) owLogVme.spawned.get(0)).stack.count, "first spawned chunk is 64");
        checkEq(1, actLogVme.pendingDropCount(), "strictly 1 pending command remains after log error");

        owLogVme.rejectOnAddCall = -1;
        checkEq(1, actLogVme.flushPendingDrops(srvLogVme), "recovery flush completes strictly 1 remaining command");
        checkEq(0, actLogVme.pendingDropCount(), "queue empty after partial-requeue log error recovery");
        checkEq(2, owLogVme.spawned.size(), "total 2 entities spawned across both flushes (not 3)");
        long totalSpawnedLogVme = 0L;
        for (Object ent : owLogVme.spawned) {
            totalSpawnedLogVme += ((StubModItemEntity) ent).stack.count;
        }
        checkEq(65L, totalSpawnedLogVme, "total spawned items across both flushes == 65 (not 130)");
        checkEq(1, ((StubModItemEntity) owLogVme.spawned.get(1)).stack.count, "recovery spawned strictly 1 item");

        // Also ensure an aliased duplicate DropItemsCommand queued right behind batch[0] is not
        // truncated by stale activeProgress when HWA_DROP_PARTIAL_REQUEUE throws InternalError.
        final InternalError aliasBoom = new InternalError("simulated clock error with aliased trailing drop");
        final AtomicBoolean aliasThrewOnce = new AtomicBoolean(false);
        final HostDiagRing[] aliasRingRef = new HostDiagRing[1];
        HostDiagRing aliasRing = new HostDiagRing(
                HostDiagRing.DEFAULT_CAPACITY,
                0L,
                new LongSupplier() {
                    @Override
                    public long getAsLong() {
                        return 1_700_000_000_000L;
                    }
                },
                new LongSupplier() {
                    private long tick = 1L;

                    @Override
                    public long getAsLong() {
                        HostDiagRing ring = aliasRingRef[0];
                        if (!aliasThrewOnce.get() && ring != null) {
                            for (HostDiagRing.Entry entry : ring.snapshot()) {
                                if ("HWA_DROP_SPAWN_FALSE".equals(entry.code())) {
                                    aliasThrewOnce.set(true);
                                    throw aliasBoom;
                                }
                            }
                        }
                        return tick++;
                    }
                });
        aliasRingRef[0] = aliasRing;
        HostWorldActions actAlias = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res, aliasRing);
        StubModServer srvAlias = new StubModServer();
        HostWorldActions.DropItemsCommand sharedCmd65 = HostWorldActions.decodeDropItems(p65, 0, p65.length);
        check(actAlias.handleDropItems(srvAlias, sharedCmd65), "queue first aliased 65 command");
        check(actAlias.handleDropItems(srvAlias, sharedCmd65), "queue second identical 65 command reference");
        StubModServerLevel owAlias = new StubModServerLevel(StubModLevel.OW);
        owAlias.rejectOnAddCall = 2;
        srvAlias.putLevel(owAlias);
        Throwable caughtAlias = null;
        try {
            actAlias.flushPendingDrops(srvAlias);
        } catch (InternalError e) {
            caughtAlias = e;
        }
        check(caughtAlias == aliasBoom, "aliased flush rethrew InternalError");
        checkEq(2, actAlias.pendingDropCount(), "1-item suffix plus full second 65 command remain pending");
        owAlias.rejectOnAddCall = -1;
        checkEq(2, actAlias.flushPendingDrops(srvAlias), "aliased recovery flush spawns both commands");
        long totalAliasItems = 0L;
        for (Object ent : owAlias.spawned) {
            totalAliasItems += ((StubModItemEntity) ent).stack.count;
        }
        checkEq(130L, totalAliasItems, "aliased trailing 65 command preserved in full (64 + 1 + 64 + 1 = 130)");
    }

    private static void testDropItemsQueueCapacityAndHardening() throws Exception {
        SymbolTable sym21 = buildSym21(true, true, true, true);
        SymbolTable sym21Chunks = buildSym21(true, true, true, true, true);
        SymbolTable sym17Chunks = buildSym17(true, true, true);

        StubModItem stone = new StubModItem("minecraft:stone", 64);
        long stoneHash = Xxh64.hash("minecraft:stone");
        long stoneKey = HostWorldActions.packItemKey(stoneHash, 0);
        long unknownKey = HostWorldActions.packItemKey(Xxh64.hash("minecraft:unknown_widget"), 0);

        ReflectiveItemStackResolver res21 = new ReflectiveItemStackResolver(
                HostAbi.MC_1_21_1, sym21, loader(), null, null, null, null);
        res21.registerItem("minecraft:stone", stone);

        // 1. Capacity inspection, in-flight accounting, and counter alias parity.
        final HostWorldActions actCap = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res21, null);
        checkEq(HostWorldActions.MAX_PENDING_DROPS, actCap.pendingDropCapacity(), "pendingDropCapacity == 256");
        checkEq(0, actCap.pendingDropCount(), "initial pendingDropCount == 0");
        checkEq(256, actCap.pendingDropRemaining(), "initial pendingDropRemaining == 256");
        checkEq(0L, actCap.droppedOverflowCount(), "initial droppedOverflowCount == 0");

        byte[] endOne = HostWorldActions.encodeDropItems(1, 0, 0, 64, 0, stoneKey, 1L);
        for (int i = 0; i < 10; i++) {
            checkEq(DropEnqueueResult.QUEUED, actCap.spawnWorldItemDetailed(null, endOne, 0, endOne.length),
                    "queue #" + i + " returns QUEUED");
        }
        checkEq(10, actCap.pendingDropCount(), "pendingDropCount == 10");
        checkEq(246, actCap.pendingDropRemaining(), "pendingDropRemaining == 246");

        final StubModServer srvEmpty = new StubModServer();
        final AtomicInteger remDuringFlush = new AtomicInteger(-1);
        final AtomicInteger cntDuringFlush = new AtomicInteger(-1);
        srvEmpty.onLevelFor = new Runnable() {
            @Override
            public void run() {
                if (remDuringFlush.get() < 0) {
                    remDuringFlush.set(actCap.pendingDropRemaining());
                    cntDuringFlush.set(actCap.pendingDropCount());
                }
            }
        };
        checkEq(0, actCap.flushPendingDrops(srvEmpty), "flush with unloaded dim returns 0");
        srvEmpty.onLevelFor = null;
        checkEq(10, cntDuringFlush.get(), "pendingDropCount includes in-flight entries during flush");
        checkEq(246, remDuringFlush.get(), "pendingDropRemaining reserves in-flight entries during flush");

        StubModServer srvLive = new StubModServer();
        final StubModServerLevel owLive = new StubModServerLevel(StubModLevel.OW);
        srvLive.putLevel(owLive);
        final AtomicInteger remDuringSplit = new AtomicInteger(-1);
        owLive.onAddEntity = new Runnable() {
            @Override
            public void run() {
                if (owLive.addCalls == 1) {
                    remDuringSplit.set(actCap.pendingDropRemaining());
                }
            }
        };
        checkEq(DropEnqueueResult.SPAWNED,
                actCap.spawnWorldItemDetailed(srvLive, 0, 0, 1, 64, 1, stoneKey, 65L),
                "split 65 spawn returns SPAWNED");
        owLive.onAddEntity = null;
        checkEq(245, remDuringSplit.get(), "pendingDropRemaining drops by 1 while split slot reserved");
        checkEq(246, actCap.pendingDropRemaining(), "pendingDropRemaining restored after split completes");

        actCap.clearPendingDrops();
        checkEq(0, actCap.pendingDropCount(), "clearPendingDrops resets count to 0");
        checkEq(256, actCap.pendingDropRemaining(), "clearPendingDrops restores remaining to 256");

        // 2. Full enum coverage: SPAWNED, QUEUED, REJECTED_FULL, REJECTED_INVALID, REJECTED_UNLOADED, FAILED_SPAWN.
        HostWorldActions actEnum = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res21, null);
        byte[] emptyPayload = HostWorldActions.encodeDropItems(0, 0, 0, 0, 0, new long[0], new long[0]);
        checkEq(DropEnqueueResult.SPAWNED, actEnum.spawnWorldItemDetailed(null, emptyPayload, 0, emptyPayload.length),
                "empty payload returns SPAWNED");
        checkEq(DropEnqueueResult.REJECTED_INVALID, actEnum.spawnWorldItemDetailed(null, (byte[]) null, 0, 0),
                "null payload returns REJECTED_INVALID");
        checkEq(DropEnqueueResult.REJECTED_INVALID, actEnum.spawnWorldItemDetailed(null, (DropItemsCommand) null),
                "null command returns REJECTED_INVALID");
        DropItemsCommand nullStackCmd = new DropItemsCommand(0, 0, 0L, 0, 64, 0, new DropStack[] { null });
        checkEq(DropEnqueueResult.REJECTED_INVALID, actEnum.spawnWorldItemDetailed(null, nullStackCmd),
                "command with null DropStack returns REJECTED_INVALID");
        DropItemsCommand zeroAmtCmd = new DropItemsCommand(
                0, 0, 0L, 0, 64, 0, new DropStack[] { new DropStack(stoneKey, 0, HostWorldActions.unpackResourceId(stoneKey), 0, 0L) });
        checkEq(DropEnqueueResult.REJECTED_INVALID, actEnum.spawnWorldItemDetailed(null, zeroAmtCmd),
                "command with zero amount returns REJECTED_INVALID");
        checkEq(DropEnqueueResult.REJECTED_INVALID,
                actEnum.spawnWorldItemDetailed(null, 0, 0, 0, 64, 0, 0L, 1L),
                "primitive overload zero key returns REJECTED_INVALID");
        check(!actEnum.spawnWorldItem(null, 0, 0, 0, 64, 0, stoneKey, -3L),
                "spawnWorldItem boolean returns false for negative amount");
        long hugeAmount = (long) (HostWorldActions.MAX_ENTITIES_PER_DROP + 1) * 64L;
        checkEq(DropEnqueueResult.REJECTED_INVALID,
                actEnum.spawnWorldItemDetailed(srvLive, 0, 0, 0, 64, 0, stoneKey, hugeAmount),
                "entity cap breach returns REJECTED_INVALID");
        StubModServer srvCap = new StubModServer();
        StubModServerLevel owCap = new StubModServerLevel(StubModLevel.OW);
        srvCap.putLevel(owCap);
        checkEq(DropEnqueueResult.SPAWNED,
                actEnum.spawnWorldItemDetailed(srvCap, 0, 0, 0, 64, 0, stoneKey, hugeAmount - 64L),
                "a drop of exactly the entity cap spawns");
        checkEq(HostWorldActions.MAX_ENTITIES_PER_DROP, owCap.spawned.size(), "one entity per full stack");
        checkEq(DropEnqueueResult.REJECTED_UNLOADED,
                actEnum.spawnWorldItemDetailed(null, 0, 0, 0, 64, 0, stoneKey, 1L, false),
                "null server with queueIfUnloaded=false returns REJECTED_UNLOADED");
        checkEq(DropEnqueueResult.REJECTED_UNLOADED,
                actEnum.spawnWorldItemDetailed(srvLive, 1, 0, 0, 64, 0, stoneKey, 1L, false),
                "unloaded dim with queueIfUnloaded=false returns REJECTED_UNLOADED");
        checkEq(0, actEnum.pendingDropCount(), "REJECTED_UNLOADED does not enqueue");
        checkEq(0L, actEnum.droppedOverflowCount(), "REJECTED_UNLOADED does not increment overflow");
        checkEq(DropEnqueueResult.FAILED_SPAWN,
                actEnum.spawnWorldItemDetailed(srvLive, 0, 0, 0, 64, 0, unknownKey, 1L),
                "unresolvable item returns FAILED_SPAWN");
        checkEq(DropEnqueueResult.FAILED_SPAWN, actEnum.lastDropOutcome().enqueueResult(),
                "lastDropOutcome records FAILED_SPAWN");
        owLive.rejectSpawn = true;
        checkEq(DropEnqueueResult.FAILED_SPAWN,
                actEnum.spawnWorldItemDetailed(srvLive, 0, 0, 0, 64, 0, stoneKey, 5L),
                "refused entity spawn returns FAILED_SPAWN");
        owLive.rejectSpawn = false;
        checkEq(DropEnqueueResult.SPAWNED,
                actEnum.spawnWorldItemDetailed(srvLive, 0, 0, 0, 64, 0, stoneKey, 5L),
                "live single spawn returns SPAWNED");
        check(actEnum.spawnWorldItem(srvLive, 0, 0, 0, 64, 0, stoneKey, 3L),
                "spawnWorldItem boolean returns true on SPAWNED");
        check(DropEnqueueResult.SPAWNED.isAccepted() && DropEnqueueResult.QUEUED.isAccepted(),
                "SPAWNED and QUEUED are accepted");
        check(!DropEnqueueResult.REJECTED_FULL.isAccepted()
                && !DropEnqueueResult.REJECTED_INVALID.isAccepted()
                && !DropEnqueueResult.REJECTED_UNLOADED.isAccepted()
                && !DropEnqueueResult.FAILED_SPAWN.isAccepted(),
                "rejection/failure results are not accepted");

        // 3. Full-queue REJECTED_FULL preserves FIFO order and throttles structured WARN messages.
        final AtomicLong fakeClock = new AtomicLong(1_000L);
        final AtomicLong diagMono = new AtomicLong(1L);
        HostDiagRing noDedupeRing = new HostDiagRing(
                HostDiagRing.DEFAULT_CAPACITY,
                0L,
                fakeClock::get,
                diagMono::getAndIncrement);
        HostWorldActions actFull = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res21, noDedupeRing);
        actFull.setClockMillis(fakeClock::get);

        long expectedSum = 0L;
        for (int i = 0; i < HostWorldActions.MAX_PENDING_DROPS; i++) {
            int cnt = (i % 63) + 1; // 1..63 (never 64)
            expectedSum += cnt;
            checkEq(DropEnqueueResult.QUEUED,
                    actFull.spawnWorldItemDetailed(null, 1, 0, i, 64, 0, stoneKey, cnt),
                    "fill distinct #" + i);
        }
        checkEq(256, actFull.pendingDropCount(), "queue full at 256");
        checkEq(0, actFull.pendingDropRemaining(), "remaining == 0 when full");

        for (int i = 0; i < 50; i++) {
            if (i == 25) {
                fakeClock.set(2_000L);
            } else if (i == 49) {
                fakeClock.set(1_000L + HostWorldActions.OVERFLOW_WARN_INTERVAL_MS - 1L);
            }
            checkEq(DropEnqueueResult.REJECTED_FULL,
                    actFull.spawnWorldItemDetailed(null, 1, 0, 999, 64, 0, stoneKey, 64L),
                    "overflow #" + i + " returns REJECTED_FULL");
            check(!actFull.spawnWorldItem(null, 1, 0, 999, 64, 0, stoneKey, 64L),
                    "overflow boolean #" + i + " returns false");
        }
        checkEq(100L, actFull.droppedOverflowCount(), "droppedOverflowCount == 100");
        checkEq(100L, actFull.pendingOverflowCount(), "pendingOverflowCount matches droppedOverflowCount");
        checkEq(DropEnqueueResult.REJECTED_FULL, actFull.lastDropOutcome().enqueueResult(),
                "lastDropOutcome records REJECTED_FULL");

        List<HostDiagRing.Entry> warnsBeforeWindow = new ArrayList<HostDiagRing.Entry>();
        for (HostDiagRing.Entry e : noDedupeRing.snapshot()) {
            if (e.severity() == HostDiagRing.Severity.WARN && "HWA_DROP_QUEUE_FULL".equals(e.code())) {
                warnsBeforeWindow.add(e);
            }
        }
        checkEq(1, warnsBeforeWindow.size(), "100 overflows inside 5s window emit exactly 1 WARN");
        String firstMsg = warnsBeforeWindow.get(0).message();
        check(firstMsg.contains("cap=256")
                && firstMsg.contains("remaining=0")
                && firstMsg.contains("needed=1")
                && firstMsg.contains("droppedTotal=1")
                && firstMsg.contains("suppressed=0"),
                "first overflow WARN carries structured fields: " + firstMsg);

        // Live split-drop 257 at 256/256 returns REJECTED_FULL without spawning or corrupting queue.
        owLive.spawned.clear();
        owLive.addCalls = 0;
        checkEq(DropEnqueueResult.REJECTED_FULL,
                actFull.spawnWorldItemDetailed(srvLive, 0, 0, 5, 64, 5, stoneKey, 257L),
                "live split 257 at 256/256 returns REJECTED_FULL");
        checkEq(0, owLive.spawned.size(), "live split 257 at 256/256 spawns 0");
        checkEq(0, owLive.addCalls, "live split 257 at 256/256 never calls addEntity");
        checkEq(101L, actFull.droppedOverflowCount(), "droppedOverflowCount == 101 after split reject");

        // Advance past throttle window and verify suppressed count is reported.
        fakeClock.set(1_000L + HostWorldActions.OVERFLOW_WARN_INTERVAL_MS);
        checkEq(DropEnqueueResult.REJECTED_FULL,
                actFull.spawnWorldItemDetailed(null, 1, 0, 999, 64, 0, stoneKey, 64L),
                "overflow #102 after window returns REJECTED_FULL");
        List<HostDiagRing.Entry> warnsAfterWindow = new ArrayList<HostDiagRing.Entry>();
        for (HostDiagRing.Entry e : noDedupeRing.snapshot()) {
            if (e.severity() == HostDiagRing.Severity.WARN && "HWA_DROP_QUEUE_FULL".equals(e.code())) {
                warnsAfterWindow.add(e);
            }
        }
        checkEq(2, warnsAfterWindow.size(), "overflow after 5s window emits 2nd WARN");
        String secondMsg = warnsAfterWindow.get(1).message();
        check(secondMsg.contains("droppedTotal=102") && secondMsg.contains("suppressed=100"),
                "second overflow WARN reports droppedTotal=102 and suppressed=100: " + secondMsg);

        // Verify all 256 original drops remain in exact FIFO order with zero intruders.
        StubModServer srvEnd = new StubModServer();
        StubModServerLevel endLvl = new StubModServerLevel(StubModLevel.END);
        srvEnd.putLevel(endLvl);
        checkEq(256, actFull.flushPendingDrops(srvEnd), "flush all 256 preserved entries");
        checkEq(0, actFull.pendingDropCount(), "queue empty after flush");
        checkEq(256, actFull.pendingDropRemaining(), "remaining 256 after flush");
        long actualSum = 0L;
        for (int i = 0; i < 256; i++) {
            StubModItemEntity ent = (StubModItemEntity) endLvl.spawned.get(i);
            checkEq((long) i, (long) Math.floor(ent.x), "FIFO x preserved at #" + i);
            int expectedCnt = (i % 63) + 1;
            checkEq(expectedCnt, ent.stack.count, "FIFO count preserved at #" + i);
            actualSum += ent.stack.count;
        }
        checkEq(expectedSum, actualSum, "exact total items preserved");

        // 4. Multi-stack overflow: pre-split 5-command batch (257 = 64*4 + 1) and single 257 command.
        List<DropItemsCommand> batch257Unloaded = new ArrayList<DropItemsCommand>(5);
        List<DropItemsCommand> batch257Loaded = new ArrayList<DropItemsCommand>(5);
        int[] splitCounts = new int[] { 64, 64, 64, 64, 1 };
        for (int c : splitCounts) {
            byte[] bu = HostWorldActions.encodeDropItems(1, 0, 10, 64, 10, stoneKey, c);
            batch257Unloaded.add(HostWorldActions.decodeDropItems(bu, 0, bu.length));
            byte[] bl = HostWorldActions.encodeDropItems(0, 0, 10, 64, 10, stoneKey, c);
            batch257Loaded.add(HostWorldActions.decodeDropItems(bl, 0, bl.length));
        }

        HostWorldActions actBatch = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res21, null);
        for (int i = 0; i < 254; i++) {
            checkEq(DropEnqueueResult.QUEUED,
                    actBatch.spawnWorldItemDetailed(null, 1, 0, i, 64, 0, stoneKey, 11L),
                    "batch filler #" + i);
        }
        checkEq(2, actBatch.pendingDropRemaining(), "2 slots remain before 5-command batch");
        checkEq(DropEnqueueResult.REJECTED_FULL,
                actBatch.spawnWorldItemBatchDetailed(srvLive, batch257Unloaded),
                "unloaded 5-command batch rejected all-or-nothing with 2 slots left");
        checkEq(254, actBatch.pendingDropCount(), "0 of 5 unloaded batch commands queued");
        checkEq(2, actBatch.pendingDropRemaining(), "remaining stays 2");
        checkEq(5L, actBatch.droppedOverflowCount(), "overflow increments by 5 for rejected batch");

        owLive.spawned.clear();
        owLive.addCalls = 0;
        checkEq(DropEnqueueResult.REJECTED_FULL,
                actBatch.spawnWorldItemBatchDetailed(srvLive, batch257Loaded),
                "loaded 5-command batch rejected all-or-nothing with 2 slots left");
        checkEq(0, owLive.spawned.size(), "0 of 5 loaded batch commands spawned");
        checkEq(254, actBatch.pendingDropCount(), "queue stays 254 after loaded batch reject");
        checkEq(10L, actBatch.droppedOverflowCount(), "overflow increments by 5 again");

        // Single 257-item command queues in 1 slot when 2 slots remain and flushes all 5 stacks intact.
        checkEq(DropEnqueueResult.QUEUED,
                actBatch.spawnWorldItemDetailed(srvLive, 1, 0, 77, 64, 77, stoneKey, 257L),
                "single 257 command fits in 1 of 2 remaining slots");
        checkEq(255, actBatch.pendingDropCount(), "queue at 255/256");
        checkEq(1, actBatch.pendingDropRemaining(), "remaining == 1");

        // Live single 257-item command at 255/256 failing on 3rd entity spawns 128 and queues 129 in slot 256.
        owLive.spawned.clear();
        owLive.addCalls = 0;
        owLive.rejectOnAddCall = 3;
        checkEq(DropEnqueueResult.QUEUED,
                actBatch.spawnWorldItemDetailed(srvLive, 0, 0, 88, 64, 88, stoneKey, 257L),
                "live 257 at 255/256 failing on 3rd entity returns QUEUED");
        owLive.rejectOnAddCall = -1;
        checkEq(2, owLive.spawned.size(), "2 chunks (128) spawned before failure");
        checkEq(DropOutcome.Kind.PARTIAL_QUEUED, actBatch.lastDropOutcome().kind(), "outcome PARTIAL_QUEUED");
        checkEq(128L, actBatch.lastDropOutcome().spawnedItems(), "spawnedItems == 128");
        checkEq(129L, actBatch.lastDropOutcome().unspawnedItems(), "unspawnedItems == 129");
        checkEq(256, actBatch.pendingDropCount(), "remainder stored in 256th slot");
        checkEq(0, actBatch.pendingDropRemaining(), "remaining == 0");

        // Flush overworld: spawns remaining 129 (64 + 64 + 1) of live 257 without duplicating.
        checkEq(1, actBatch.flushPendingDrops(srvLive), "flush spawns queued 129 remainder");
        long owSum = 0L;
        for (StubModEntity e : owLive.spawned) {
            owSum += ((StubModItemEntity) e).stack.count;
        }
        checkEq(257L, owSum, "live 257 exact total after recovery flush");
        checkEq(255, actBatch.pendingDropCount(), "254 markers + 1 queued 257 remain");

        // Flush End: verifies 254 markers (11 each) + queued 257 (64*4 + 1), zero leaked rejected batch items.
        StubModServer srvBatchEnd = new StubModServer();
        StubModServerLevel batchEndLvl = new StubModServerLevel(StubModLevel.END);
        srvBatchEnd.putLevel(batchEndLvl);
        checkEq(255, actBatch.flushPendingDrops(srvBatchEnd), "flush 254 markers + 1 queued 257");
        checkEq(254 + 5, batchEndLvl.spawned.size(), "254 marker entities + 5 split entities");
        for (int i = 0; i < 254; i++) {
            checkEq(11, ((StubModItemEntity) batchEndLvl.spawned.get(i)).stack.count, "marker #" + i + " untouched");
        }
        long queued257Sum = 0L;
        for (int i = 254; i < 259; i++) {
            queued257Sum += ((StubModItemEntity) batchEndLvl.spawned.get(i)).stack.count;
        }
        checkEq(257L, queued257Sum, "queued 257 flushed cleanly as 5 entities");

        // Batch of 5 succeeds all-or-nothing when exactly 5 slots remain, and preserves tail on mid-batch fail.
        for (int i = 0; i < 251; i++) {
            actBatch.spawnWorldItemDetailed(null, 1, 0, i, 64, 0, stoneKey, 1L);
        }
        checkEq(5, actBatch.pendingDropRemaining(), "exactly 5 slots remain");
        checkEq(DropEnqueueResult.QUEUED,
                actBatch.spawnWorldItemBatchDetailed(null, batch257Unloaded),
                "5-command unloaded batch succeeds when exactly 5 slots remain");
        checkEq(256, actBatch.pendingDropCount(), "queue at 256/256");
        checkEq(0, actBatch.pendingDropRemaining(), "remaining == 0");
        actBatch.clearPendingDrops();

        // Loaded 5-command batch failing on 3rd entity spawns 128 and queues [64, 64, 1], releasing 2 unused slots.
        for (int i = 0; i < 251; i++) {
            actBatch.spawnWorldItemDetailed(null, 1, 0, i, 64, 0, stoneKey, 1L);
        }
        owLive.spawned.clear();
        owLive.addCalls = 0;
        owLive.rejectOnAddCall = 3;
        checkEq(DropEnqueueResult.QUEUED,
                actBatch.spawnWorldItemBatchDetailed(srvLive, batch257Loaded),
                "loaded 5-command batch partial failure returns QUEUED");
        owLive.rejectOnAddCall = -1;
        checkEq(2, owLive.spawned.size(), "2 entities spawned before batch fail");
        checkEq(254, actBatch.pendingDropCount(), "251 fillers + 3 tail commands queued");
        checkEq(2, actBatch.pendingDropRemaining(), "2 unused reserved slots released");
        checkEq(128L, actBatch.lastDropOutcome().spawnedItems(), "batch partial spawnedItems == 128");
        checkEq(129L, actBatch.lastDropOutcome().unspawnedItems(), "batch partial unspawnedItems == 129");
        checkEq(3, actBatch.flushPendingDrops(srvLive), "flush spawns 3 queued tail commands");
        long batchRecoverySum = 0L;
        for (StubModEntity e : owLive.spawned) {
            batchRecoverySum += ((StubModItemEntity) e).stack.count;
        }
        checkEq(257L, batchRecoverySum, "loaded batch recovery exact total == 257");
        checkEq(5, actBatch.pendingDropRemaining(), "remaining back to 5");

        // Loaded 5-command batch failing on 1st entity returns FAILED_SPAWN and releases all 5 slots.
        owLive.rejectSpawn = true;
        checkEq(DropEnqueueResult.FAILED_SPAWN,
                actBatch.spawnWorldItemBatchDetailed(srvLive, batch257Loaded),
                "loaded batch failing on 1st entity returns FAILED_SPAWN");
        owLive.rejectSpawn = false;
        checkEq(251, actBatch.pendingDropCount(), "failed 1st-entity batch queued nothing");
        checkEq(5, actBatch.pendingDropRemaining(), "all 5 reserved slots released");

        // Invalid batch entry or queueIfUnloaded=false rejects before mutating world or queue.
        List<DropItemsCommand> badBatch = new ArrayList<DropItemsCommand>(batch257Loaded);
        badBatch.set(2, zeroAmtCmd);
        checkEq(DropEnqueueResult.REJECTED_INVALID,
                actBatch.spawnWorldItemBatchDetailed(srvLive, badBatch),
                "invalid batch entry returns REJECTED_INVALID");
        checkEq(DropEnqueueResult.REJECTED_UNLOADED,
                actBatch.spawnWorldItemBatchDetailed(srvLive, batch257Unloaded, false),
                "unloaded batch with queueIfUnloaded=false returns REJECTED_UNLOADED");
        checkEq(251, actBatch.pendingDropCount(), "rejected batches left queue untouched");

        // Over-cap batch tail [1, 262145] stone (4097 > 4096 entities at maxStack=64) must reject
        // the entire batch with REJECTED_INVALID before spawning entity 1 or enqueueing anything.
        actBatch.clearPendingDrops();
        long overflowBeforeCap = actBatch.droppedOverflowCount();
        owLive.spawned.clear();
        owLive.addCalls = 0;
        byte[] oneStoneRaw = HostWorldActions.encodeDropItems(0, 0, 12, 64, 12, stoneKey, 1L);
        byte[] capBreachRaw = HostWorldActions.encodeDropItems(0, 0, 12, 64, 12, stoneKey, 262_145L);
        List<DropItemsCommand> capBreachBatch = Arrays.asList(
                HostWorldActions.decodeDropItems(oneStoneRaw, 0, oneStoneRaw.length),
                HostWorldActions.decodeDropItems(capBreachRaw, 0, capBreachRaw.length));
        checkEq(DropEnqueueResult.REJECTED_INVALID,
                actBatch.spawnWorldItemBatchDetailed(srvLive, capBreachBatch),
                "[1, 262145] stone batch rejected with REJECTED_INVALID before spawning entity 1");
        checkEq(DropOutcome.Kind.REJECTED, actBatch.lastDropOutcome().kind(),
                "over-cap batch outcome kind is REJECTED");
        checkEq(DropEnqueueResult.REJECTED_INVALID, actBatch.lastDropOutcome().enqueueResult(),
                "over-cap batch outcome enqueueResult is REJECTED_INVALID");
        checkEq(0, owLive.addCalls, "over-cap batch never invoked addEntity for leading entry");
        checkEq(0, owLive.spawned.size(), "over-cap batch spawned 0 entities");
        checkEq(0, actBatch.pendingDropCount(), "over-cap batch enqueued 0 commands");
        checkEq(HostWorldActions.MAX_PENDING_DROPS, actBatch.pendingDropRemaining(),
                "over-cap batch left full queue capacity untouched");
        checkEq(overflowBeforeCap, actBatch.droppedOverflowCount(),
                "over-cap batch did not increment overflow counter");

        // Mixed [unloaded 1, loaded 262145] batch also rejects before enqueueing entry 1.
        byte[] unloadedOneRaw = HostWorldActions.encodeDropItems(1, 0, 12, 64, 12, stoneKey, 1L);
        List<DropItemsCommand> mixedCapBatch = Arrays.asList(
                HostWorldActions.decodeDropItems(unloadedOneRaw, 0, unloadedOneRaw.length),
                HostWorldActions.decodeDropItems(capBreachRaw, 0, capBreachRaw.length));
        checkEq(DropEnqueueResult.REJECTED_INVALID,
                actBatch.spawnWorldItemBatchDetailed(srvLive, mixedCapBatch),
                "[unloaded 1, loaded 262145] batch rejected with REJECTED_INVALID");
        checkEq(0, actBatch.pendingDropCount(), "mixed over-cap batch enqueued 0 commands");

        // Null-server batch [1, 262145] stone with cached server handles rejects at admission.
        owLive.spawned.clear();
        owLive.addCalls = 0;
        checkEq(DropEnqueueResult.REJECTED_INVALID,
                actBatch.spawnWorldItemBatchDetailed(null, capBreachBatch, true),
                "null-server [1, 262145] batch rejected at admission when cached stack limits exist");
        checkEq(0, actBatch.pendingDropCount(), "rejected null-server batch enqueued 0 commands");
        checkEq(0, owLive.addCalls, "rejected null-server batch never invoked addEntity");

        // Fresh instance with no cached server handles (stack limits unavailable when server == null):
        // [1, 262145] stone queues atomically with shared batchId and is rejected in full on flush
        // before spawning entity 1.
        HostWorldActions actFreshNull = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res21, null);
        owLive.spawned.clear();
        owLive.addCalls = 0;
        checkEq(DropEnqueueResult.QUEUED,
                actFreshNull.spawnWorldItemBatchDetailed(null, capBreachBatch, true),
                "fresh null-server [1, 262145] batch queues while stack limits unavailable");
        checkEq(2, actFreshNull.pendingDropCount(), "fresh null-server batch occupies 2 pending slots");
        checkEq(0, actFreshNull.flushPendingDrops(srvLive),
                "flush rejects entire over-cap null-server batch with 0 completed");
        checkEq(0, owLive.addCalls, "flush never invoked addEntity for leading entry of over-cap batch");
        checkEq(0, owLive.spawned.size(), "flush spawned 0 entities for over-cap batch");
        checkEq(0, actFreshNull.pendingDropCount(), "flush discarded both entries of over-cap batch");
        checkEq(2L, actFreshNull.failedFlushCount(), "failedFlushCount incremented for both rejected entries");

        // Mixed [unloaded 1, loaded 262145] batch queued on a fresh instance with server == null also
        // rejects atomically on flush without leaving entry 1 queued or spawning either entry.
        HostWorldActions actFreshMixed = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res21, null);
        checkEq(DropEnqueueResult.QUEUED,
                actFreshMixed.spawnWorldItemBatchDetailed(null, mixedCapBatch, true),
                "fresh null-server mixed over-cap batch queues");
        checkEq(0, actFreshMixed.flushPendingDrops(srvLive),
                "flush rejects mixed over-cap null-server batch with 0 completed");
        checkEq(0, actFreshMixed.pendingDropCount(),
                "flush discarded unloaded head of over-cap null-server batch");
        checkEq(2L, actFreshMixed.failedFlushCount(),
                "mixed over-cap batch incremented failedFlushCount by 2");

        // Valid [1, 5000] stone batch (1 + 79 entities <= 4096) queued on a fresh instance with
        // server == null passes atomic flush validation and spawns all 80 entities alongside a
        // standalone drop.
        HostWorldActions actFreshValid = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res21, null);
        byte[] validLargeRaw = HostWorldActions.encodeDropItems(0, 0, 12, 64, 12, stoneKey, 5_000L);
        List<DropItemsCommand> validLargeBatch = Arrays.asList(
                HostWorldActions.decodeDropItems(oneStoneRaw, 0, oneStoneRaw.length),
                HostWorldActions.decodeDropItems(validLargeRaw, 0, validLargeRaw.length));
        owLive.spawned.clear();
        checkEq(DropEnqueueResult.QUEUED,
                actFreshValid.spawnWorldItemBatchDetailed(null, validLargeBatch, true),
                "fresh null-server valid [1, 5000] batch queues");
        checkEq(2, actFreshValid.flushPendingDrops(srvLive),
                "valid null-server [1, 5000] batch passes flush validation and completes 2 commands");
        checkEq(80, owLive.spawned.size(), "valid null-server [1, 5000] batch spawned 1 + 79 entities");
        checkEq(0L, actFreshValid.failedFlushCount(), "valid null-server batch had 0 failed flushes");

        // Custom resolver supplying explicit maxStackSize while server == null rejects at admission.
        HostWorldActions.ItemStackResolver sizedRes = new HostWorldActions.ItemStackResolver() {
            @Override
            public Object resolveItemStack(long resourceKeyBits, int id28, int count, int metaId) {
                return res21.resolveItemStack(resourceKeyBits, id28, count, metaId);
            }

            @Override
            public int maxStackSize(Object stack) {
                return 64;
            }
        };
        HostWorldActions actSizedNull = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), sizedRes, null);
        checkEq(DropEnqueueResult.REJECTED_INVALID,
                actSizedNull.spawnWorldItemBatchDetailed(null, capBreachBatch, true),
                "resolver-provided maxStackSize rejects [1, 262145] batch at admission when server == null");
        checkEq(0, actSizedNull.pendingDropCount(), "resolver-rejected batch enqueued 0 commands");

        actBatch.clearPendingDrops();

        // 5. Unloaded-chunk retention during enqueue and flushPendingDrops (1.21.1 + 1.7.10).
        ReflectiveItemStackResolver res21c = new ReflectiveItemStackResolver(
                HostAbi.MC_1_21_1, sym21Chunks, loader(), null, null, null, null);
        res21c.registerItem("minecraft:stone", stone);
        HostWorldActions actChunk = new HostWorldActions(HostAbi.MC_1_21_1, sym21Chunks, loader(), res21c, null);
        StubModServer srvChunk = new StubModServer();
        StubModServerLevel owChunk = new StubModServerLevel(StubModLevel.OW);
        owChunk.setChunkLoaded(5, -2, false); // block (80, 64, -17) -> chunk (5, -2)
        srvChunk.putLevel(owChunk);

        checkEq(DropEnqueueResult.REJECTED_UNLOADED,
                actChunk.spawnWorldItemDetailed(srvChunk, 0, 0, 80, 64, -17, stoneKey, 12L, false),
                "1.21 unloaded chunk with queueIfUnloaded=false returns REJECTED_UNLOADED");
        checkEq(0, actChunk.pendingDropCount(), "unloaded chunk reject does not enqueue");
        checkEq(0, owChunk.addCalls, "unloaded chunk never invokes addEntity");

        checkEq(DropEnqueueResult.QUEUED,
                actChunk.spawnWorldItemDetailed(srvChunk, 0, 0, 80, 64, -17, stoneKey, 12L, true),
                "1.21 unloaded chunk #1 queues");
        checkEq(DropEnqueueResult.QUEUED,
                actChunk.spawnWorldItemDetailed(null, 0, 0, 4, 64, 4, stoneKey, 9L, true),
                "1.21 loaded chunk drop queued while server null");
        checkEq(DropEnqueueResult.QUEUED,
                actChunk.spawnWorldItemDetailed(srvChunk, 0, 0, 85, 64, -32, stoneKey, 17L, true),
                "1.21 unloaded chunk #2 queues");
        checkEq(3, actChunk.pendingDropCount(), "3 pending before flush");

        checkEq(0, actChunk.flushPendingDrops(null), "flush(null) leaves all 3 queued");
        checkEq(3, actChunk.pendingDropCount(), "still 3 after flush(null)");

        checkEq(1, actChunk.flushPendingDrops(srvChunk), "flush spawns only loaded chunk (0,0)");
        checkEq(2, actChunk.pendingDropCount(), "2 unloaded-chunk drops retained");
        checkEq(0L, actChunk.failedFlushCount(), "unloaded-chunk drops not counted as failedFlush");
        checkEq(1, owChunk.spawned.size(), "only 1 entity spawned");
        checkEq(9, ((StubModItemEntity) owChunk.spawned.get(0)).stack.count, "loaded chunk drop count == 9");

        owChunk.setChunkLoaded(5, -2, true);
        checkEq(2, actChunk.flushPendingDrops(srvChunk), "flush spawns both once chunk (5,-2) loads");
        checkEq(0, actChunk.pendingDropCount(), "queue empty after chunk load");
        checkEq(12, ((StubModItemEntity) owChunk.spawned.get(1)).stack.count, "unloaded chunk #1 FIFO");
        checkEq(17, ((StubModItemEntity) owChunk.spawned.get(2)).stack.count, "unloaded chunk #2 FIFO");
        checkEq(0L, actChunk.failedFlushCount(), "failedFlushCount stays 0");

        // Bound 1.21 probe returning null chunkSource or throwing fails closed (UNLOADED).
        owChunk.addCalls = 0;
        owChunk.nullChunkSource = true;
        checkEq(DropEnqueueResult.REJECTED_UNLOADED,
                actChunk.spawnWorldItemDetailed(srvChunk, 0, 0, 0, 64, 0, stoneKey, 3L, false),
                "null chunkSource rejects with REJECTED_UNLOADED when queueIfUnloaded=false");
        checkEq(DropEnqueueResult.QUEUED,
                actChunk.spawnWorldItemDetailed(srvChunk, 0, 0, 0, 64, 0, stoneKey, 3L, true),
                "null chunkSource queues drop");
        checkEq(0, actChunk.flushPendingDrops(srvChunk), "flush retains drop while chunkSource is null");
        owChunk.nullChunkSource = false;
        owChunk.throwOnChunkProbe = true;
        checkEq(DropEnqueueResult.REJECTED_UNLOADED,
                actChunk.spawnWorldItemDetailed(srvChunk, 0, 0, 0, 64, 0, stoneKey, 2L, false),
                "throwing chunk probe rejects with REJECTED_UNLOADED when queueIfUnloaded=false");
        checkEq(0, actChunk.flushPendingDrops(srvChunk), "flush retains drop while chunk probe throws");
        checkEq(0, owChunk.addCalls, "failed-closed probe never invokes addEntity");
        owChunk.throwOnChunkProbe = false;
        checkEq(1, actChunk.flushPendingDrops(srvChunk), "flush spawns drop once probe recovers");
        checkEq(0L, actChunk.failedFlushCount(), "failed-closed probe drops are not discarded");

        // When no chunk probe is bound (UNKNOWN), flushPendingDrops retains valid refused spawns
        // instead of discarding them, while still discarding permanently invalid queued drops.
        HostWorldActions actNoProbe = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res21, null);
        StubModServer srvNoProbe = new StubModServer();
        StubModServerLevel owNoProbe = new StubModServerLevel(StubModLevel.OW);
        owNoProbe.rejectSpawn = true;
        srvNoProbe.putLevel(owNoProbe);
        checkEq(DropEnqueueResult.QUEUED,
                actNoProbe.spawnWorldItemDetailed(null, 0, 0, 4, 64, 4, stoneKey, 8L, true),
                "valid drop queued while server null");
        checkEq(DropEnqueueResult.QUEUED,
                actNoProbe.spawnWorldItemDetailed(null, 0, 0, 4, 64, 4, stoneKey, 262_145L, true),
                "over-cap drop queued while server null");
        checkEq(0, actNoProbe.flushPendingDrops(srvNoProbe), "refused spawn completes 0 drops");
        checkEq(1, actNoProbe.pendingDropCount(),
                "valid refused drop retained under unknown chunk state; over-cap drop discarded");
        checkEq(1L, actNoProbe.failedFlushCount(), "only over-cap drop incremented failedFlushCount");
        owNoProbe.rejectSpawn = false;
        checkEq(1, actNoProbe.flushPendingDrops(srvNoProbe), "retained drop spawns once refusal clears");
        checkEq(0, actNoProbe.pendingDropCount(), "queue empty after retry flush");
        checkEq(1, owNoProbe.spawned.size(), "exact 1 entity spawned after retry");
        checkEq(8, ((StubModItemEntity) owNoProbe.spawned.get(0)).stack.count, "retained count == 8");

        // Under unknown chunk load state, spawn exceptions (throwing IllegalStateException) must be
        // distinguished from explicit addEntity() == false refusals so they release queue capacity
        // instead of permanently clogging all 256 slots.
        HostWorldActions actExc = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res21, null);
        StubModServer srvExc = new StubModServer();
        StubModServerLevel owExc = new StubModServerLevel(StubModLevel.OW);
        srvExc.putLevel(owExc);
        for (int i = 0; i < HostWorldActions.MAX_PENDING_DROPS; i++) {
            checkEq(DropEnqueueResult.QUEUED,
                    actExc.spawnWorldItemDetailed(null, 0, 0, i, 64, 0, stoneKey, 1L, true),
                    "queue drop #" + i + " before throwing flush");
        }
        checkEq(HostWorldActions.MAX_PENDING_DROPS, actExc.pendingDropCount(), "queue full at 256");
        owExc.throwOnAddEntity = true;
        checkEq(0, actExc.flushPendingDrops(srvExc), "throwing flush completes 0 drops");
        checkEq(HostWorldActions.MAX_PENDING_DROPS, owExc.addCalls, "addEntity called for all 256 drops");
        checkEq(0, owExc.spawned.size(), "throwing flush spawned 0 entities");
        checkEq(0, actExc.pendingDropCount(), "throwing drops discarded and released all 256 slots");
        checkEq(HostWorldActions.MAX_PENDING_DROPS, actExc.pendingDropRemaining(), "remaining capacity restored to 256");
        checkEq((long) HostWorldActions.MAX_PENDING_DROPS, actExc.failedFlushCount(),
                "all 256 throwing drops counted as failedFlush");
        checkEq(DropEnqueueResult.QUEUED,
                actExc.spawnWorldItemDetailed(null, 1, 0, 999, 64, 0, stoneKey, 3L, true),
                "new unloaded drop accepted after throwing flush released capacity");
        checkEq(1, actExc.pendingDropCount(), "only new unloaded drop remains queued");
        actExc.clearPendingDrops();

        // Mixed explicit refusal and throwing exception under unknown chunk state: only refusal stays.
        owExc.throwOnAddEntity = false;
        owExc.addCalls = 0;
        owExc.onAddEntity = new Runnable() {
            @Override
            public void run() {
                if (owExc.addCalls == 1) {
                    throw new IllegalStateException("first drop throws");
                }
            }
        };
        owExc.rejectOnAddCall = 2;
        checkEq(DropEnqueueResult.QUEUED,
                actExc.spawnWorldItemDetailed(null, 0, 0, 1, 64, 0, stoneKey, 2L, true),
                "queue throwing drop");
        checkEq(DropEnqueueResult.QUEUED,
                actExc.spawnWorldItemDetailed(null, 0, 0, 2, 64, 0, stoneKey, 5L, true),
                "queue refused drop");
        checkEq(0, actExc.flushPendingDrops(srvExc), "mixed throw/refuse flush completes 0");
        checkEq(1, actExc.pendingDropCount(), "only explicitly refused drop retained");
        owExc.onAddEntity = null;
        owExc.rejectOnAddCall = -1;
        checkEq(1, actExc.flushPendingDrops(srvExc), "retained refused drop spawns on retry");
        checkEq(1, owExc.spawned.size(), "exact 1 entity spawned from retained refusal");
        checkEq(5, ((StubModItemEntity) owExc.spawned.get(0)).stack.count, "retained refusal count == 5");

        // 1.7.10 chunkExists probe (negative coordinates (-1, -1) -> chunk (-1, -1)).
        Stub17Item stone17 = new Stub17Item("minecraft:stone", 64);
        ReflectiveItemStackResolver res17c = new ReflectiveItemStackResolver(
                HostAbi.MC_1_7_10, sym17Chunks, loader(), null, null, null, null);
        res17c.registerItem("minecraft:stone", stone17);
        HostWorldActions actChunk17 = new HostWorldActions(HostAbi.MC_1_7_10, sym17Chunks, loader(), res17c, null);
        Stub17Server srv17 = new Stub17Server();
        Stub17WorldServer ow17 = new Stub17WorldServer(0);
        ow17.setChunkLoaded(-1, -1, false);
        srv17.worlds.put(Integer.valueOf(0), ow17);

        checkEq(DropEnqueueResult.REJECTED_UNLOADED,
                actChunk17.spawnWorldItemDetailed(srv17, 0, 0, -1, 64, -1, stoneKey, 4L, false),
                "1.7.10 unloaded chunk returns REJECTED_UNLOADED when queueIfUnloaded=false");
        checkEq(DropEnqueueResult.QUEUED,
                actChunk17.spawnWorldItemDetailed(srv17, 0, 0, -1, 64, -1, stoneKey, 4L, true),
                "1.7.10 unloaded chunk queues");
        checkEq(0, actChunk17.flushPendingDrops(srv17), "1.7.10 flush retains unloaded chunk drop");
        checkEq(1, actChunk17.pendingDropCount(), "1.7.10 drop still queued");
        checkEq(0L, actChunk17.failedFlushCount(), "1.7.10 failedFlushCount == 0");
        ow17.setChunkLoaded(-1, -1, true);
        checkEq(1, actChunk17.flushPendingDrops(srv17), "1.7.10 flush spawns once chunk loads");
        checkEq(0, actChunk17.pendingDropCount(), "1.7.10 queue empty");
        checkEq(1, ow17.spawned.size(), "1.7.10 spawned 1 entity");
        checkEq(4, ((Stub17EntityItem) ow17.spawned.get(0)).stack.stackSize, "1.7.10 spawned count == 4");
        ow17.throwOnChunkExists = true;
        checkEq(DropEnqueueResult.REJECTED_UNLOADED,
                actChunk17.spawnWorldItemDetailed(srv17, 0, 0, -1, 64, -1, stoneKey, 4L, false),
                "1.7.10 throwing chunkExists fails closed with REJECTED_UNLOADED");
        ow17.throwOnChunkExists = false;

        // 6. onWorldUnload() cleanup (idle queue, mid-flush, and mid-split-spawn).
        final HostWorldActions actUnload = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res21, null);
        for (int i = 0; i < 5; i++) {
            actUnload.spawnWorldItemDetailed(null, 0, 0, i, 64, 0, stoneKey, 2L);
        }
        checkEq(5, actUnload.pendingDropCount(), "5 queued before onWorldUnload");
        actUnload.onWorldUnload();
        checkEq(0, actUnload.pendingDropCount(), "onWorldUnload clears queue");
        checkEq(256, actUnload.pendingDropRemaining(), "onWorldUnload restores remaining to 256");
        owLive.spawned.clear();
        checkEq(0, actUnload.flushPendingDrops(srvLive), "flush after onWorldUnload spawns 0");
        checkEq(0, owLive.spawned.size(), "no entities spawned after onWorldUnload");

        // Mid-flush onWorldUnload prevents requeuing unloaded drops.
        actUnload.spawnWorldItemDetailed(null, 1, 0, 0, 64, 0, stoneKey, 3L);
        actUnload.spawnWorldItemDetailed(null, 1, 0, 1, 64, 0, stoneKey, 4L);
        final StubModServer srvUnloadFlush = new StubModServer();
        final AtomicBoolean unloadedMidFlush = new AtomicBoolean(false);
        srvUnloadFlush.onLevelFor = new Runnable() {
            @Override
            public void run() {
                if (unloadedMidFlush.compareAndSet(false, true)) {
                    actUnload.onWorldUnload();
                }
            }
        };
        checkEq(0, actUnload.flushPendingDrops(srvUnloadFlush), "mid-flush unload returns 0");
        srvUnloadFlush.onLevelFor = null;
        check(unloadedMidFlush.get(), "onWorldUnload ran mid-flush");
        checkEq(0, actUnload.pendingDropCount(), "mid-flush unload prevents requeue");
        checkEq(256, actUnload.pendingDropRemaining(), "mid-flush unload restores remaining to 256");

        // Mid-split-spawn onWorldUnload cancels remainder and returns FAILED_SPAWN.
        owLive.spawned.clear();
        owLive.addCalls = 0;
        owLive.rejectOnAddCall = 2;
        owLive.onAddEntity = new Runnable() {
            @Override
            public void run() {
                if (owLive.addCalls == 2) {
                    actUnload.onWorldUnload();
                }
            }
        };
        checkEq(DropEnqueueResult.FAILED_SPAWN,
                actUnload.spawnWorldItemDetailed(srvLive, 0, 0, 2, 64, 2, stoneKey, 65L),
                "mid-split-spawn onWorldUnload returns FAILED_SPAWN");
        owLive.onAddEntity = null;
        owLive.rejectOnAddCall = -1;
        checkEq(DropOutcome.Kind.PARTIAL_CANCELLED, actUnload.lastDropOutcome().kind(),
                "mid-split-spawn onWorldUnload records PARTIAL_CANCELLED");
        checkEq(0, actUnload.pendingDropCount(), "mid-split-spawn onWorldUnload leaves queue empty");
        checkEq(256, actUnload.pendingDropRemaining(), "mid-split-spawn onWorldUnload restores remaining to 256");

        // 7. Concurrent thread-safety smoke test (8 threads x 64 = 512 attempts -> 256 QUEUED + 256 REJECTED_FULL).
        final HostWorldActions actConc = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), res21, null);
        final int threads = 8;
        final int perThread = 64;
        final CountDownLatch ready = new CountDownLatch(threads);
        final CountDownLatch start = new CountDownLatch(1);
        final AtomicInteger queuedConc = new AtomicInteger();
        final AtomicInteger rejectedConc = new AtomicInteger();
        final AtomicInteger otherConc = new AtomicInteger();
        Thread[] workers = new Thread[threads];
        for (int t = 0; t < threads; t++) {
            final int tid = t;
            workers[t] = new Thread(new Runnable() {
                @Override
                public void run() {
                    ready.countDown();
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        otherConc.incrementAndGet();
                        return;
                    }
                    for (int j = 0; j < perThread; j++) {
                        DropEnqueueResult r = actConc.spawnWorldItemDetailed(
                                null, 1, 0, tid, 64, j, stoneKey, 1L);
                        if (r == DropEnqueueResult.QUEUED) {
                            queuedConc.incrementAndGet();
                        } else if (r == DropEnqueueResult.REJECTED_FULL) {
                            rejectedConc.incrementAndGet();
                        } else {
                            otherConc.incrementAndGet();
                        }
                    }
                }
            }, "hwa-drop-conc-" + t);
            workers[t].start();
        }
        ready.await();
        start.countDown();
        for (Thread w : workers) {
            w.join(HostSuite.HANG_SECONDS * 1_000L);
            check(!w.isAlive(), "concurrent worker exited cleanly: " + w.getName());
        }
        checkEq(0, otherConc.get(), "no unexpected concurrent result");
        checkEq(256, queuedConc.get(), "exactly 256 concurrent QUEUED");
        checkEq(256, rejectedConc.get(), "exactly 256 concurrent REJECTED_FULL");
        checkEq(256, actConc.pendingDropCount(), "concurrent pendingDropCount == 256");
        checkEq(0, actConc.pendingDropRemaining(), "concurrent pendingDropRemaining == 0");
        checkEq(256L, actConc.droppedOverflowCount(), "concurrent droppedOverflowCount == 256");
    }

    private static void testTeleport121() throws Exception {
        StubModServer srv = new StubModServer();
        StubModServerLevel ow = new StubModServerLevel(StubModLevel.OW);
        StubModServerLevel nether = new StubModServerLevel(StubModLevel.NETHER);
        srv.putLevel(ow);
        srv.putLevel(nether);
        StubModPlayer p1 = new StubModPlayer(10, ow);
        StubModPlayer p2 = new StubModPlayer(20, ow);
        srv.playerList.players.add(p1);
        srv.playerList.players.add(p2);

        SymbolTable sym = buildSym21(true, true, true, true);
        HostWorldActions act = new HostWorldActions(HostAbi.MC_1_21_1, sym, loader(), null);

        // Same-dim, playerId=0 picks first player, pitch clamped to 90.
        byte[] tpSame = HostWorldActions.encodeTeleport(12.5, 64.0, -3.25, 0, 135.0f, 120.0f, 0);
        check(act.handleTeleport(srv, 0, tpSame, 0, tpSame.length), "21 same-dim tp ok");
        checkEq(1, p1.tp6Calls, "21 p1 tp6 called");
        check(p1.tpLevel == ow, "21 p1 stays in ow");
        checkNear(12.5, p1.tpX, 1e-9, "21 p1 x");
        checkNear(64.0, p1.tpY, 1e-9, "21 p1 y");
        checkNear(-3.25, p1.tpZ, 1e-9, "21 p1 z");
        checkNear(135.0, p1.tpYaw, 1e-6, "21 p1 yaw");
        checkNear(90.0, p1.tpPitch, 1e-6, "21 p1 pitch clamped");

        // Cross-dim targeting explicit playerId=20.
        byte[] tpCross = HostWorldActions.encodeTeleport(100.0, 70.0, 200.0, -1, -45.0f, -150.0f, 20);
        check(act.handleTeleport(srv, 0, tpCross, 0, tpCross.length), "21 cross-dim tp ok");
        checkEq(1, p2.tp6Calls, "21 p2 tp6 called");
        check(p2.tpLevel == nether, "21 p2 moved to nether");
        checkNear(-90.0, p2.tpPitch, 1e-6, "21 p2 pitch clamped -90");

        // Unknown playerId rejected.
        byte[] tpMissing = HostWorldActions.encodeTeleport(0, 64, 0, 0, 0, 0, 999);
        check(!act.handleTeleport(srv, 0, tpMissing, 0, tpMissing.length), "21 unknown player rejected");

        // Unloaded cross-dim rejected.
        byte[] tpEnd = HostWorldActions.encodeTeleport(0, 64, 0, 1, 0, 0, 10);
        check(!act.handleTeleport(srv, 0, tpEnd, 0, tpEnd.length), "21 unloaded dim rejected");

        // Fallback to connection.teleport when teleportTo is unbound (same-dim).
        SymbolTable symConn = buildSym21(false, true, true, true);
        HostWorldActions actConn = new HostWorldActions(HostAbi.MC_1_21_1, symConn, loader(), null);
        check(actConn.handleTeleport(srv, 0, tpSame, 0, tpSame.length), "21 same-dim conn.teleport ok");
        checkEq(1, p1.conn.calls, "21 conn.teleport called");
        checkNear(135.0, p1.headYaw, 1e-6, "21 setYHeadRot called");
        // Cross-dim without teleportTo must fail.
        byte[] tpCrossP1 = HostWorldActions.encodeTeleport(1, 2, 3, -1, 0, 0, 10);
        check(!actConn.handleTeleport(srv, 0, tpCrossP1, 0, tpCrossP1.length), "21 cross-dim fails without tp6");

        // Fallback to absMoveTo when both teleportTo and connection.teleport are unbound.
        SymbolTable symAbs = buildSym21(false, false, true, true);
        HostWorldActions actAbs = new HostWorldActions(HostAbi.MC_1_21_1, symAbs, loader(), null);
        check(actAbs.handleTeleport(srv, 0, tpSame, 0, tpSame.length), "21 same-dim absMoveTo ok");
        checkEq(1, p1.absMoveCalls, "21 absMoveTo called");
        checkNear(12.5, p1.absX, 1e-9, "21 absX");
    }

    private static void testTeleport26() throws Exception {
        StubModServer srv = new StubModServer();
        StubModServerLevel ow = new StubModServerLevel(StubModLevel.OW);
        StubModServerLevel end = new StubModServerLevel(StubModLevel.END);
        srv.putLevel(ow);
        srv.putLevel(end);
        StubModPlayer p = new StubModPlayer(42, ow);
        srv.playerList.players.add(p);

        SymbolTable sym26 = buildSym26(true);
        HostWorldActions act = new HostWorldActions(HostAbi.MC_26_1_2, sym26, loader(), null);
        byte[] tp = HostWorldActions.encodeTeleport(5.0, 80.0, 9.0, 1, 90.0f, -15.0f, 42);
        check(act.handleTeleport(srv, 0, tp, 0, tp.length), "26 tp8 cross-dim ok");
        checkEq(1, p.tp8Calls, "26 tp8 called");
        check(p.tpLevel == end, "26 moved to end");
        check(p.tpRel != null && p.tpRel.isEmpty(), "26 Set<Relative> empty");
        check(!p.tpResetCam, "26 resetCamera false");
        checkNear(90.0, p.tpYaw, 1e-6, "26 yaw");
        checkNear(-15.0, p.tpPitch, 1e-6, "26 pitch");

        p.tp8Return = false;
        check(!act.handleTeleport(srv, 0, tp, 0, tp.length), "26 tp8 false propagates");
    }

    private static void testTeleport17() throws Exception {
        Stub17Server srv = new Stub17Server();
        Stub17WorldServer ow = new Stub17WorldServer(0);
        Stub17WorldServer nether = new Stub17WorldServer(-1);
        srv.worlds.put(Integer.valueOf(0), ow);
        srv.worlds.put(Integer.valueOf(-1), nether);
        Stub17Player p = new Stub17Player(7, ow);
        srv.cfg.players.add(p);

        SymbolTable sym17 = buildSym17(true, true);
        HostWorldActions act = new HostWorldActions(HostAbi.MC_1_7_10, sym17, loader(), null);
        byte[] tpSame = HostWorldActions.encodeTeleport(3.0, 70.0, -4.0, 0, 45.0f, 30.0f, 7);
        check(act.handleTeleport(srv, 0, tpSame, 0, tpSame.length), "17 same-dim setPlayerLocation ok");
        checkEq(1, p.netHandler.calls, "17 setPlayerLocation called");
        checkEq(0, p.setPosCalls, "17 setPositionAndUpdate not double-called");
        checkNear(45.0, p.netHandler.yaw, 1e-6, "17 yaw");
        checkNear(30.0, p.netHandler.pitch, 1e-6, "17 pitch");

        // Cross-dim calls transferPlayerToDimension then setPlayerLocation.
        byte[] tpNether = HostWorldActions.encodeTeleport(10.0, 60.0, 20.0, -1, 180.0f, 0.0f, 7);
        check(act.handleTeleport(srv, 0, tpNether, 0, tpNether.length), "17 cross-dim ok");
        checkEq(1, srv.cfg.transferCalls, "17 transfer called");
        checkEq(-1, srv.cfg.lastTransferDim, "17 transferred to -1");
        checkEq(2, p.netHandler.calls, "17 setPlayerLocation called after transfer");

        // Fallback to setPositionAndUpdate when netHandler is null.
        p.netHandler = null;
        byte[] tpFb = HostWorldActions.encodeTeleport(8.0, 65.0, 9.0, -1, 22.0f, -12.0f, 0);
        check(act.handleTeleport(srv, 0, tpFb, 0, tpFb.length), "17 fallback setPositionAndUpdate ok");
        checkEq(1, p.setPosCalls, "17 setPositionAndUpdate called");
        checkNear(22.0, p.yaw, 1e-6, "17 yaw written");
        checkNear(-12.0, p.pitch, 1e-6, "17 pitch written");

        // Cross-dim fails when transferPlayerToDimension unbound.
        SymbolTable symNoXfer = buildSym17(false, true);
        HostWorldActions actNoXfer = new HostWorldActions(HostAbi.MC_1_7_10, symNoXfer, loader(), null);
        check(!actNoXfer.handleTeleport(srv, 0, tpSame, 0, tpSame.length), "17 cross-dim without transfer fails");
    }

    private static void testTeleportValidation() throws Exception {
        SymbolTable sym = buildSym21(true, true, true, true);
        StubModServer srv = new StubModServer();
        StubModServerLevel ow = new StubModServerLevel(StubModLevel.OW);
        srv.putLevel(ow);
        StubModPlayer p = new StubModPlayer(1, ow);
        srv.playerList.players.add(p);
        HostWorldActions act = new HostWorldActions(HostAbi.MC_1_21_1, sym, loader(), null);

        check(!act.handleTeleport(srv, 0, null, 0, 0), "tp null");
        check(!act.handleTeleport(srv, 0, new byte[39], 0, 39), "tp 39 B");
        check(!act.handleTeleport(srv, 0, new byte[41], 0, 41), "tp 41 B");
        check(!act.handleTeleport(null, 0, HostWorldActions.encodeTeleport(0, 0, 0, 0, 0, 0, 0), 0, 40), "tp null srv");

        double[] badD = { Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY };
        for (int i = 0; i < badD.length; i++) {
            double b = badD[i];
            check(!act.handleTeleport(srv, 0, HostWorldActions.encodeTeleport(b, 0, 0, 0, 0, 0, 0), 0, 40), "tp bad x");
            check(!act.handleTeleport(srv, 0, HostWorldActions.encodeTeleport(0, b, 0, 0, 0, 0, 0), 0, 40), "tp bad y");
            check(!act.handleTeleport(srv, 0, HostWorldActions.encodeTeleport(0, 0, b, 0, 0, 0, 0), 0, 40), "tp bad z");
        }
        float[] badF = { Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY };
        for (int i = 0; i < badF.length; i++) {
            float b = badF[i];
            check(!act.handleTeleport(srv, 0, HostWorldActions.encodeTeleport(0, 0, 0, 0, b, 0, 0), 0, 40), "tp bad yaw");
            check(!act.handleTeleport(srv, 0, HostWorldActions.encodeTeleport(0, 0, 0, 0, 0, b, 0), 0, 40), "tp bad pitch");
        }
        checkEq(0, p.tp6Calls, "no tp called on invalid payloads");
        check(!act.handleTeleport(srv, new TeleportCommand(Double.NaN, 0, 0, 0, 0, 0, 0, 0)), "direct cmd NaN x");
        check(!act.handleTeleport(srv, new TeleportCommand(0, Double.NaN, 0, 0, 0, 0, 0, 0)), "direct cmd NaN y");
        check(!act.handleTeleport(srv, new TeleportCommand(0, 0, Double.NaN, 0, 0, 0, 0, 0)), "direct cmd NaN z");
        check(!act.handleTeleport(srv, new TeleportCommand(0, 0, 0, 0, Float.NaN, 0, 0, 0)), "direct cmd NaN yaw");
        check(!act.handleTeleport(srv, new TeleportCommand(0, 0, 0, 0, 0, Float.NaN, 0, 0)), "direct cmd NaN pitch");
        checkEq(0, p.tp6Calls, "no tp called on direct commands with a bad number");
        check(act.handleTeleport(srv, new TeleportCommand(1, 2, 3, 0, 0, 0, 0, 0)), "the same command with good numbers");
        checkEq(1, p.tp6Calls, "one tp for the good command");
    }

    private static void testSynthMouse121() throws Exception {
        SymbolTable sym = buildSym21(true, true, true, true);
        Stub21Minecraft mc = new Stub21Minecraft();
        mc.window.handle = 12345L;
        mc.window.guiScale = 2.0;
        mc.window.fbW = 1920;
        mc.window.fbH = 1080;
        mc.window.winW = 1920;
        mc.window.winH = 1080;

        HostWorldActions act = new HostWorldActions(HostAbi.MC_1_21_1, sym, loader(), null);
        // Logical GUI (100, 50) * scale 2 -> window (200, 100), MOVE only invokes onMove.
        byte[] move = HostWorldActions.encodeSynthMouse(100.0f, 50.0f, 0, HostAbi.SYNTH_MOUSE_ACTION_MOVE, 0);
        check(act.handleSynthMouse(mc, move, 0, move.length), "21 mouse move ok");
        checkEq(1, mc.mouse().events.size(), "21 move only 1 event");
        checkEq("move:12345:200.0:100.0", mc.mouse().events.get(0), "21 move scaled");

        // DOWN invokes onMove then private onPress; reserved upper flag bits must NOT leak into mods.
        mc.mouse().events.clear();
        byte[] down = HostWorldActions.encodeSynthMouse(
                100.0f, 50.0f, 1, HostAbi.SYNTH_MOUSE_ACTION_DOWN, 0xA55A0000);
        check(act.handleSynthMouse(mc, down, 0, down.length), "21 mouse down ok");
        checkEq(2, mc.mouse().events.size(), "21 down emits move+press");
        checkEq("move:12345:200.0:100.0", mc.mouse().events.get(0), "21 down move");
        checkEq("press:12345:1:1:0", mc.mouse().events.get(1), "21 down press mods=0");
        checkEq(1 << 1, act.synthMouseButtonsMask(), "21 button mask");

        // 2x HiDPI Retina: fb=1920x1080, win=960x540, guiScale=4.0.
        // Logical (100, 50) -> fb (400, 200) -> win (200, 100).
        // Framebuffer (400, 200) -> win (200, 100).
        mc.window.fbW = 1920;
        mc.window.fbH = 1080;
        mc.window.winW = 960;
        mc.window.winH = 540;
        mc.window.guiScale = 4.0;
        mc.mouse().events.clear();
        byte[] logRetina = HostWorldActions.encodeSynthMouse(100.0f, 50.0f, 0, HostAbi.SYNTH_MOUSE_ACTION_MOVE, 0);
        check(act.handleSynthMouse(mc, logRetina, 0, 16), "21 retina logical ok");
        checkEq("move:12345:200.0:100.0", mc.mouse().events.get(0), "21 retina logical -> win");

        mc.mouse().events.clear();
        byte[] fbRetina = HostWorldActions.encodeSynthMouse(
                400.0f, 200.0f, 0, HostAbi.SYNTH_MOUSE_ACTION_MOVE, HostAbi.SYNTH_MOUSE_FLAG_FRAMEBUFFER);
        check(act.handleSynthMouse(mc, fbRetina, 0, 16), "21 retina fb ok");
        checkEq("move:12345:200.0:100.0", mc.mouse().events.get(0), "21 retina fb -> win");
        checkNear(100.0, act.lastGuiMouseX(), 1e-4, "21 retina lastGuiX");
        checkNear(50.0, act.lastGuiMouseY(), 1e-4, "21 retina lastGuiY");
    }

    private static void testSynthMouse26() throws Exception {
        SymbolTable sym = buildSym26(true);
        Stub26Minecraft mc = new Stub26Minecraft();
        mc.window.handleVal = 98765L;
        mc.window.guiScale = 3;
        mc.window.fbW = 1280;
        mc.window.fbH = 720;
        mc.window.winW = 1280;
        mc.window.winH = 720;

        HostWorldActions act = new HostWorldActions(HostAbi.MC_26_1_2, sym, loader(), null);
        byte[] down = HostWorldActions.encodeSynthMouse(40.0f, 30.0f, 0, HostAbi.SYNTH_MOUSE_ACTION_DOWN, 0);
        check(act.handleSynthMouse(mc, down, 0, 16), "26 mouse down ok");
        checkEq(2, mc.mouseHandler.events.size(), "26 move+btn");
        checkEq("move:98765:120.0:90.0", mc.mouseHandler.events.get(0), "26 move scaled by 3");
        checkEq("btn:98765:0:0:1", mc.mouseHandler.events.get(1), "26 MouseButtonInfo dispatched");

        mc.mouseHandler.events.clear();
        byte[] upFb = HostWorldActions.encodeSynthMouse(
                300.0f, 150.0f, 0, HostAbi.SYNTH_MOUSE_ACTION_UP, HostAbi.SYNTH_MOUSE_FLAG_FRAMEBUFFER);
        check(act.handleSynthMouse(mc, upFb, 0, 16), "26 mouse up fb ok");
        checkEq("move:98765:300.0:150.0", mc.mouseHandler.events.get(0), "26 fb 1x move");
        checkEq("btn:98765:0:0:0", mc.mouseHandler.events.get(1), "26 fb up");
    }

    private static void testSynthMouse17() throws Exception {
        SymbolTable sym = buildSym17(true, true);
        Stub17Minecraft mc = new Stub17Minecraft();
        mc.displayWidth = 1280;
        mc.displayHeight = 720;
        mc.gameSettings.guiScale = 2;

        final AtomicLong clock = new AtomicLong(1000L);
        HostWorldActions act = new HostWorldActions(HostAbi.MC_1_7_10, sym, loader(), null);
        act.setClockMillis(new LongSupplier() {
            @Override public long getAsLong() { return clock.get(); }
        });

        // No currentScreen -> false.
        byte[] down = HostWorldActions.encodeSynthMouse(200.0f, 120.0f, 0, HostAbi.SYNTH_MOUSE_ACTION_DOWN, 0);
        check(!act.handleSynthMouse(mc, down, 0, 16), "17 null screen returns false");

        // Subclass GuiMainMenu verifies virtual dispatch of protected GuiScreen methods.
        Stub17MainMenu menu = new Stub17MainMenu(640, 360);
        mc.currentScreen = menu;
        check(act.handleSynthMouse(mc, down, 0, 16), "17 down ok");
        checkEq("menuDown:200:120:0", menu.events.get(0), "17 virtual override invoked");
        checkEq("down:200:120:0", menu.events.get(1), "17 super mouseClicked invoked");
        checkEq(0, menu.eventButton, "17 eventButton set");
        checkEq(1000L, menu.lastMouseEvent, "17 lastMouseEvent set");

        // MOVE while button 0 held -> mouseClickMove with elapsed ms.
        clock.set(1250L);
        byte[] drag = HostWorldActions.encodeSynthMouse(220.0f, 140.0f, 0, HostAbi.SYNTH_MOUSE_ACTION_MOVE, 0);
        check(act.handleSynthMouse(mc, drag, 0, 16), "17 drag ok");
        checkEq("drag:220:140:0:250", menu.events.get(2), "17 mouseClickMove elapsed=250");

        // UP -> mouseMovedOrUp with button 0.
        clock.set(1300L);
        byte[] up = HostWorldActions.encodeSynthMouse(220.0f, 140.0f, 0, HostAbi.SYNTH_MOUSE_ACTION_UP, 0);
        check(act.handleSynthMouse(mc, up, 0, 16), "17 up ok");
        checkEq("upOrMove:220:140:0", menu.events.get(3), "17 mouseMovedOrUp release");
        checkEq(-1, menu.eventButton, "17 eventButton cleared");

        // MOVE while released, framebuffer coords (640, 360) in 1280x720 -> GUI (320, 180), state -1.
        byte[] moveFb = HostWorldActions.encodeSynthMouse(
                640.0f, 360.0f, 0, HostAbi.SYNTH_MOUSE_ACTION_MOVE, HostAbi.SYNTH_MOUSE_FLAG_FRAMEBUFFER);
        check(act.handleSynthMouse(mc, moveFb, 0, 16), "17 move fb ok");
        checkEq("upOrMove:320:180:-1", menu.events.get(4), "17 fb scaled to 320x180");
        checkNear(320.0, act.lastGuiMouseX(), 1e-6, "17 lastGuiX");
        checkNear(180.0, act.lastGuiMouseY(), 1e-6, "17 lastGuiY");

        // Releasing one of two held buttons keeps dragging with the other one.
        Stub17MainMenu twoButtons = new Stub17MainMenu(640, 360);
        mc.currentScreen = twoButtons;
        int[][] buttonThenAction = {
            { 2, HostAbi.SYNTH_MOUSE_ACTION_DOWN }, { 0, HostAbi.SYNTH_MOUSE_ACTION_DOWN },
            { 0, HostAbi.SYNTH_MOUSE_ACTION_UP }, { 0, HostAbi.SYNTH_MOUSE_ACTION_MOVE }
        };
        for (int[] step : buttonThenAction) {
            act.handleSynthMouse(mc, HostWorldActions.encodeSynthMouse(5.0f, 6.0f, step[0], step[1], 0), 0, 16);
        }
        checkEq("drag:5:6:2:0", twoButtons.events.get(twoButtons.events.size() - 1), "17 drag with button 2");
        act.handleSynthMouse(mc, HostWorldActions.encodeSynthMouse(
                5.0f, 6.0f, 2, HostAbi.SYNTH_MOUSE_ACTION_UP, 0), 0, 16);

        // Fallback when screen.width/height are 0: uses InputDpiNormalizer.computeIntGuiScale (scale=2).
        Stub17GuiScreen zeroSize = new Stub17GuiScreen(0, 0);
        mc.currentScreen = zeroSize;
        check(act.handleSynthMouse(mc, moveFb, 0, 16), "17 move fb fallback ok");
        checkEq("upOrMove:320:180:-1", zeroSize.events.get(0), "17 fb fallback scaled by guiScale=2");

        // Re-entrancy guard on 1.7.10.
        final AtomicBoolean nested17 = new AtomicBoolean(true);
        final AtomicBoolean saw17 = new AtomicBoolean(false);
        zeroSize.clickHook = new Runnable() {
            @Override
            public void run() {
                saw17.set(act.isDispatchingSyntheticMouse());
                nested17.set(act.handleSynthMouse(mc, down, 0, 16));
            }
        };
        check(act.handleSynthMouse(mc, down, 0, 16), "17 outer click ok");
        check(saw17.get(), "17 guard true inside click");
        check(!nested17.get(), "17 nested click rejected");
        check(!act.isDispatchingSyntheticMouse(), "17 guard reset");
    }

    private static void testSynthMouseValidationAndReentrancy() throws Exception {
        SymbolTable sym = buildSym21(true, true, true, true);
        final Stub21Minecraft mc = new Stub21Minecraft();
        final HostWorldActions act = new HostWorldActions(HostAbi.MC_1_21_1, sym, loader(), null);

        check(!act.handleSynthMouse(mc, null, 0, 0), "mouse null");
        check(!act.handleSynthMouse(mc, new byte[15], 0, 15), "mouse 15 B");
        check(!act.handleSynthMouse(mc, new byte[17], 0, 17), "mouse 17 B");
        check(!act.handleSynthMouse(null, HostWorldActions.encodeSynthMouse(0, 0, 0, 0, 0), 0, 16), "mouse null mc");
        check(!act.handleSynthMouse(mc, HostWorldActions.encodeSynthMouse(Float.NaN, 0, 0, 0, 0), 0, 16), "mouse NaN x");
        check(!act.handleSynthMouse(mc, HostWorldActions.encodeSynthMouse(0, Float.POSITIVE_INFINITY, 0, 0, 0), 0, 16), "mouse Inf y");
        check(!act.handleSynthMouse(mc, HostWorldActions.encodeSynthMouse(0, 0, 3, 1, 0), 0, 16), "mouse button=3");
        check(!act.handleSynthMouse(mc, HostWorldActions.encodeSynthMouse(0, 0, 255, 1, 0), 0, 16), "mouse button=255");
        check(!act.handleSynthMouse(mc, HostWorldActions.encodeSynthMouse(0, 0, 0, 3, 0), 0, 16), "mouse action=3");
        check(!act.handleSynthMouse(mc, HostWorldActions.encodeSynthMouse(0, 0, 0, 255, 0), 0, 16), "mouse action=255");
        check(!act.handleSynthMouse(mc, new SynthMouseCommand(0, 0, -1, 1, 0)), "mouse direct button=-1");

        // Re-entrancy guard: flag true inside callback, nested call rejected, reset in finally.
        final AtomicBoolean sawFlag = new AtomicBoolean(false);
        final AtomicBoolean sawThreadFlag = new AtomicBoolean(false);
        final AtomicBoolean nestedResult = new AtomicBoolean(true);
        final byte[] click = HostWorldActions.encodeSynthMouse(10.0f, 10.0f, 0, HostAbi.SYNTH_MOUSE_ACTION_DOWN, 0);
        mc.mouse().onPressHook = new Runnable() {
            @Override
            public void run() {
                sawFlag.set(act.isDispatchingSyntheticMouse());
                sawThreadFlag.set(HostWorldActions.isCurrentThreadDispatchingSyntheticMouse());
                nestedResult.set(act.handleSynthMouse(mc, click, 0, 16));
            }
        };
        check(!act.isDispatchingSyntheticMouse(), "guard initially false");
        check(act.handleSynthMouse(mc, click, 0, 16), "outer click ok");
        check(sawFlag.get(), "guard true inside callback");
        check(sawThreadFlag.get(), "thread guard true inside callback");
        check(!nestedResult.get(), "nested re-entrant click rejected");
        check(!act.isDispatchingSyntheticMouse(), "guard reset after return");
        check(!HostWorldActions.isCurrentThreadDispatchingSyntheticMouse(), "thread guard reset");

        // Throwing callback resets guard and records diagnostic error (no silent swallow).
        mc.mouse().onPressHook = null;
        mc.mouse().throwOnPress = true;
        long beforeErr = act.errorCount();
        check(!act.handleSynthMouse(mc, click, 0, 16), "throwing callback returns false");
        check(!act.isDispatchingSyntheticMouse(), "guard reset after throw");
        check(act.errorCount() == beforeErr + 1L, "error counted on throw");
        check(act.diagnostics().totalRecorded() > 0L, "error logged to HostDiagRing");
    }

    private static void testUnifiedDispatch() throws Exception {
        SymbolTable sym = buildSym21(true, true, true, true);
        StubModServer srv = new StubModServer();
        StubModServerLevel ow = new StubModServerLevel(StubModLevel.OW);
        srv.putLevel(ow);
        StubModPlayer p = new StubModPlayer(1, ow);
        srv.playerList.players.add(p);
        Stub21Minecraft mc = new Stub21Minecraft();
        HostWorldActions act = new HostWorldActions(HostAbi.MC_1_21_1, sym, loader(), null);

        byte[] tp = HostWorldActions.encodeTeleport(1, 2, 3, 0, 0, 0, 0);
        check(act.dispatchServerCommand(srv, HostAbi.CMD_TELEPORT, 0, tp, 0, 40), "dispatch CMD_TELEPORT");
        byte[] emptyDrop = HostWorldActions.encodeDropItems(0, 0, 0, 0, 0, new long[0], new long[0]);
        check(act.dispatchServerCommand(srv, HostAbi.CMD_DROP_ITEMS, 0, emptyDrop, 0, 16), "dispatch CMD_DROP_ITEMS");
        check(!act.dispatchServerCommand(srv, HostAbi.CMD_SYNTH_MOUSE, 0, new byte[16], 0, 16), "server rejects mouse");

        byte[] mv = HostWorldActions.encodeSynthMouse(5, 5, 0, HostAbi.SYNTH_MOUSE_ACTION_MOVE, 0);
        check(act.dispatchClientCommand(mc, HostAbi.CMD_SYNTH_MOUSE, 0, mv, 0, 16), "dispatch CMD_SYNTH_MOUSE");
        check(!act.dispatchClientCommand(mc, HostAbi.CMD_TELEPORT, 0, tp, 0, 40), "client rejects tp");
    }

    private static void testDropBatchUnresolvedCapRetention() throws Exception {
        SymbolTable sym21 = buildSym21(true, true, true, true);
        StubModItem stone = new StubModItem("minecraft:stone", 64);
        long stoneKey = HostWorldActions.packItemKey(Xxh64.hash("minecraft:stone"), 0);
        long otherKey = HostWorldActions.packItemKey(Xxh64.hash("minecraft:cobblestone"), 0);

        byte[] oneStoneRaw = HostWorldActions.encodeDropItems(0, 0, 12, 64, 12, stoneKey, 1L);
        byte[] capBreachRaw = HostWorldActions.encodeDropItems(0, 0, 12, 64, 12, stoneKey, 262_145L);
        byte[] validLargeRaw = HostWorldActions.encodeDropItems(0, 0, 12, 64, 12, stoneKey, 5_000L);
        byte[] unresolvedMidRaw = HostWorldActions.encodeDropItems(0, 0, 12, 64, 12, otherKey, 5_000L);

        // 1. Unvalidated [1, 262145] batch: if entry 1 lookup returns null during flush 1 preflight
        // and would succeed immediately afterward, neither entry spawns on flush 1; both are
        // retained with their shared unvalidatedBatchId, and flush 2 confirms EXCEEDS_CAP and
        // discards the entire batch with 0 spawns.
        final AtomicInteger probeCount64Calls = new AtomicInteger();
        HostWorldActions.ItemStackResolver flakyRes = new HostWorldActions.ItemStackResolver() {
            @Override
            public Object resolveItemStack(long resourceKeyBits, int id28, int count, int metaId) {
                if (count == 64 && probeCount64Calls.incrementAndGet() <= 1) {
                    return null;
                }
                if (resourceKeyBits == stoneKey) {
                    return new StubModStack(stone, count);
                }
                return null;
            }
        };
        HostWorldActions actOver = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), flakyRes, null);
        StubModServer srv = new StubModServer();
        StubModServerLevel ow = new StubModServerLevel(StubModLevel.OW);
        srv.putLevel(ow);
        List<DropItemsCommand> overBatch = Arrays.asList(
                HostWorldActions.decodeDropItems(oneStoneRaw, 0, oneStoneRaw.length),
                HostWorldActions.decodeDropItems(capBreachRaw, 0, capBreachRaw.length));
        checkEq(DropEnqueueResult.QUEUED, actOver.spawnWorldItemBatchDetailed(null, overBatch, true),
                "unresolved [1, 262145] batch queues while server == null");
        checkEq(2, actOver.pendingDropCount(), "unresolved [1, 262145] occupies 2 slots");
        // Reset counter so flush 1 preflight sees null for 262145 while any immediate spawn call
        // would have returned a valid stack if UNKNOWN had been collapsed to false.
        probeCount64Calls.set(0);
        checkEq(0, actOver.flushPendingDrops(srv),
                "flush 1 retains unresolved [1, 262145] batch without spawning entry 1");
        checkEq(0, ow.addCalls, "flush 1 never called addEntity for unresolved batch");
        checkEq(0, ow.spawned.size(), "flush 1 spawned 0 entities for unresolved batch");
        checkEq(2, actOver.pendingDropCount(), "flush 1 retained both entries with unvalidatedBatchId");
        checkEq(0L, actOver.failedFlushCount(), "flush 1 did not increment failedFlushCount for UNKNOWN");
        // Flush 2: lookup now succeeds with maxStack=64 -> 4097 > 4096 -> discard whole batch.
        checkEq(0, actOver.flushPendingDrops(srv),
                "flush 2 rejects confirmed over-cap [1, 262145] batch");
        checkEq(0, ow.addCalls, "flush 2 never called addEntity for over-cap batch");
        checkEq(0, ow.spawned.size(), "flush 2 spawned 0 entities");
        checkEq(0, actOver.pendingDropCount(), "flush 2 discarded both entries of over-cap batch");
        checkEq(2L, actOver.failedFlushCount(), "flush 2 incremented failedFlushCount by 2");

        // 2. Unvalidated [1, 5000] batch: retained when UNKNOWN on flush 1, spawns all 80 on flush 2
        // once resolved as WITHIN_CAP.
        probeCount64Calls.set(0);
        HostWorldActions actValid = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), flakyRes, null);
        List<DropItemsCommand> validBatch = Arrays.asList(
                HostWorldActions.decodeDropItems(oneStoneRaw, 0, oneStoneRaw.length),
                HostWorldActions.decodeDropItems(validLargeRaw, 0, validLargeRaw.length));
        checkEq(DropEnqueueResult.QUEUED, actValid.spawnWorldItemBatchDetailed(null, validBatch, true),
                "unresolved [1, 5000] batch queues");
        probeCount64Calls.set(0);
        checkEq(0, actValid.flushPendingDrops(srv), "flush 1 retains unresolved [1, 5000] batch");
        checkEq(2, actValid.pendingDropCount(), "flush 1 kept both [1, 5000] entries");
        checkEq(0, ow.spawned.size(), "flush 1 spawned 0 for [1, 5000]");
        checkEq(2, actValid.flushPendingDrops(srv), "flush 2 spawns resolved [1, 5000] batch");
        checkEq(80, ow.spawned.size(), "flush 2 spawned 1 + 79 entities");
        checkEq(0, actValid.pendingDropCount(), "flush 2 emptied queue");
        checkEq(0L, actValid.failedFlushCount(), "flush 2 recorded 0 failures");

        // 3. [1, unknown 5000, 262145]: UNKNOWN member does not mask later EXCEEDS_CAP breach.
        ow.spawned.clear();
        ow.addCalls = 0;
        HostWorldActions.ItemStackResolver stoneOnlyRes = new HostWorldActions.ItemStackResolver() {
            @Override
            public Object resolveItemStack(long resourceKeyBits, int id28, int count, int metaId) {
                return resourceKeyBits == stoneKey ? new StubModStack(stone, count) : null;
            }
        };
        HostWorldActions actMix = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), stoneOnlyRes, null);
        List<DropItemsCommand> mixBatch = Arrays.asList(
                HostWorldActions.decodeDropItems(oneStoneRaw, 0, oneStoneRaw.length),
                HostWorldActions.decodeDropItems(unresolvedMidRaw, 0, unresolvedMidRaw.length),
                HostWorldActions.decodeDropItems(capBreachRaw, 0, capBreachRaw.length));
        checkEq(DropEnqueueResult.QUEUED, actMix.spawnWorldItemBatchDetailed(null, mixBatch, true),
                "[1, unknown 5000, 262145] queues on fresh null-server instance");
        checkEq(0, actMix.flushPendingDrops(srv),
                "UNKNOWN middle member does not prevent EXCEEDS_CAP discard of entire 3-entry batch");
        checkEq(0, ow.addCalls, "0 addEntity calls for mixed UNKNOWN + EXCEEDS_CAP batch");
        checkEq(0, actMix.pendingDropCount(), "all 3 entries discarded");
        checkEq(3L, actMix.failedFlushCount(), "failedFlushCount == 3");
    }

    private static void testChunkForce() throws Exception {
        // 1. Codec roundtrip & validation (16-byte LE wire layout, pad ignored).
        byte[] enc = ChunkForceCommand.encode(-1, -42, 999, true);
        checkEq(16, enc.length, "ChunkForceCommand wire bytes == 16");
        enc[13] = (byte) 0xAA;
        enc[14] = (byte) 0x55;
        enc[15] = (byte) 0xFF;
        byte[] padded = new byte[20];
        System.arraycopy(enc, 0, padded, 3, 16);
        ChunkForceCommand dec = ChunkForceCommand.decode(padded, 3, 16);
        check(dec != null, "decode chunk force slice");
        checkEq(-1, dec.dim, "chunk force dim");
        checkEq(-42, dec.cx, "chunk force cx");
        checkEq(999, dec.cz, "chunk force cz");
        check(dec.force, "chunk force true");

        byte[] encFalse = ChunkForceCommand.encode(0, 7, -8, false);
        ByteBuffer bb = ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN);
        bb.position(4);
        bb.put(encFalse);
        bb.flip();
        bb.position(4);
        ChunkForceCommand decBb = ChunkForceCommand.decode(bb);
        check(decBb != null && !decBb.force && decBb.cx == 7 && decBb.cz == -8, "decode chunk force ByteBuffer");
        checkEq(4, bb.position(), "ByteBuffer position preserved");
        checkEq(20, bb.limit(), "ByteBuffer limit preserved");
        checkEq(ByteOrder.BIG_ENDIAN, bb.order(), "ByteBuffer order preserved");

        encFalse[12] = 0x7F;
        check(ChunkForceCommand.decode(encFalse).force, "non-zero force byte decodes true");
        check(ChunkForceCommand.decode((byte[]) null) == null, "null byte[] rejected");
        check(ChunkForceCommand.decode((ByteBuffer) null) == null, "null ByteBuffer rejected");
        check(ChunkForceCommand.decode(new byte[15], 0, 15) == null, "short 15-byte payload rejected");
        check(ChunkForceCommand.decode(new byte[17], 0, 17) == null, "long 17-byte payload rejected");
        check(ChunkForceCommand.decode(padded, -1, 16) == null, "negative offset rejected");
        check(ChunkForceCommand.decode(padded, 5, 16) == null, "overflow offset rejected");

        // 2. Live dispatch on 1.21.1 and 26.1.2 (including idempotent repeat returning false from vanilla).
        SymbolTable sym21 = buildSym21WithWorldOps(true, true, true);
        StubModServer srv21 = new StubModServer();
        StubModServerLevel ow21 = new StubModServerLevel(StubModLevel.OW);
        StubModServerLevel nether21 = new StubModServerLevel(StubModLevel.NETHER);
        srv21.putLevel(ow21);
        srv21.putLevel(nether21);
        HostWorldActions act21 = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), null);
        check(!act21.executeChunkForce(null, ChunkForceCommand.of(0, 1, 1, true)), "null server returns false");
        check(!act21.executeChunkForce(srv21, null), "null cmd returns false");
        check(act21.executeChunkForce(srv21, ChunkForceCommand.of(0, 3, -5, true)), "1.21.1 force succeeds");
        check(ow21.forcedChunks.contains(Long.valueOf(StubModLevel.chunkKey(3, -5))), "chunk marked forced");
        check(act21.executeChunkForce(srv21, ChunkForceCommand.of(0, 3, -5, true)),
                "1.21.1 idempotent re-force returns true");
        check(act21.executeChunkForce(srv21, ChunkForceCommand.of(0, 3, -5, false)), "1.21.1 unforce succeeds");
        check(!ow21.forcedChunks.contains(Long.valueOf(StubModLevel.chunkKey(3, -5))), "chunk unmarked forced");
        check(act21.executeChunkForce(srv21, ChunkForceCommand.of(-1, 2, 4, true)), "1.21.1 nether force succeeds");
        check(!act21.executeChunkForce(srv21, ChunkForceCommand.of(1, 0, 0, true)), "unloaded end returns false");

        SymbolTable sym26 = buildSym26WithWorldOps(true, true, StubSpawnReason.class, "create2");
        StubModServer srv26 = new StubModServer();
        StubModServerLevel ow26 = new StubModServerLevel(StubModLevel.OW);
        srv26.putLevel(ow26);
        HostWorldActions act26 = new HostWorldActions(HostAbi.MC_26_1_2, sym26, loader(), null);
        check(act26.executeChunkForce(srv26, ChunkForceCommand.of(0, -1, 9, true)), "26.1.2 force succeeds");
        check(ow26.forcedChunks.contains(Long.valueOf(StubModLevel.chunkKey(-1, 9))), "26.1.2 chunk marked forced");

        // 3. Coalescing by (dim, cx, cz) and 4096 cap.
        HostDiagRing capRing = new HostDiagRing();
        HostWorldActions actQ = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), capRing);
        check(!actQ.enqueueChunkForce(null), "enqueue null rejected");
        check(actQ.enqueueChunkForce(ChunkForceCommand.of(0, 1, 2, true)), "enqueue true");
        check(actQ.enqueueChunkForce(ChunkForceCommand.of(0, 1, 2, false)), "coalesce toggle to false");
        check(actQ.enqueueChunkForce(ChunkForceCommand.of(-1, 1, 2, true)), "distinct dim does not coalesce");
        checkEq(2, actQ.pendingChunkForceCount(), "2 distinct pending entries after coalesce");
        ow21.forceHistory.clear();
        nether21.forceHistory.clear();
        checkEq(0, actQ.flushPendingChunkForces(null), "flush(null) returns 0 and keeps queue");
        checkEq(2, actQ.pendingChunkForceCount(), "queue intact after flush(null)");
        checkEq(2, actQ.flushPendingChunkForces(srv21), "flush applies 2 entries");
        checkEq(0, actQ.pendingChunkForceCount(), "queue empty after flush");
        checkEq(1, ow21.forceHistory.size(), "coalesced key invoked once on overworld");
        check(!ow21.forceHistory.get(0).force, "coalesced key delivered latest force=false");
        checkEq(1, nether21.forceHistory.size(), "nether key invoked once");

        for (int i = 0; i < HostWorldActions.MAX_PENDING_CHUNK_FORCES; i++) {
            if (!actQ.enqueueChunkForce(ChunkForceCommand.of(0, i, 0, true))) {
                check(false, "enqueue failed before cap at i=" + i);
                break;
            }
        }
        checkEq(4096, actQ.pendingChunkForceCount(), "exact 4096 cap reached");
        check(!actQ.enqueueChunkForce(ChunkForceCommand.of(0, 4096, 0, true)), "4097th distinct entry rejected");
        checkEq(4096, actQ.pendingChunkForceCount(), "count remains 4096");
        checkEq(1L, actQ.pendingChunkForceOverflowCount(), "overflow counter incremented");
        boolean sawFullWarn = false;
        for (HostDiagRing.Entry e : capRing.snapshot()) {
            if ("HWA_CHUNK_FORCE_QUEUE_FULL".equals(e.code())) {
                sawFullWarn = true;
            }
        }
        check(sawFullWarn, "HWA_CHUNK_FORCE_QUEUE_FULL warning recorded");
        check(actQ.enqueueChunkForce(ChunkForceCommand.of(0, 0, 0, false)),
                "in-place coalesce allowed while at 4096 cap");
        checkEq(4096, actQ.pendingChunkForceCount(), "count stays 4096 after in-place coalesce");
        actQ.clearPendingChunkForces();
        checkEq(0, actQ.pendingChunkForceCount(), "clearPendingChunkForces empties queue");

        // 4. Unloaded dimension retention vs exception discard vs concurrent overwrite & onWorldUnload.
        ow21.throwOnForceCx = 10;
        long errsBefore = actQ.errorCount();
        check(actQ.enqueueChunkForce(ChunkForceCommand.of(0, 10, 0, true)), "enqueue throwing entry");
        check(actQ.enqueueChunkForce(ChunkForceCommand.of(0, 11, 0, true)), "enqueue ok entry");
        check(actQ.enqueueChunkForce(ChunkForceCommand.of(1, 12, 0, true)), "enqueue unloaded end entry");
        ow21.onForceChunk = new Runnable() {
            @Override
            public void run() {
                if (ow21.forceCalls == 2) {
                    // Newer update for unloaded dim 1 must not be overwritten by older retained entry.
                    actQ.enqueueChunkForce(ChunkForceCommand.of(1, 12, 0, false));
                }
            }
        };
        ow21.forceCalls = 0;
        checkEq(1, actQ.flushPendingChunkForces(srv21), "only non-throwing loaded entry flushed");
        ow21.onForceChunk = null;
        ow21.throwOnForceCx = Integer.MIN_VALUE;
        checkEq(errsBefore + 1L, actQ.errorCount(), "throwing entry recorded error");
        checkEq(1, actQ.pendingChunkForceCount(), "only unloaded entry retained (throwing entry discarded)");
        StubModServerLevel end21 = new StubModServerLevel(StubModLevel.END);
        srv21.putLevel(end21);
        checkEq(1, actQ.flushPendingChunkForces(srv21), "unloaded entry flushed after dim loads");
        checkEq(1, end21.forceHistory.size(), "end received 1 force call");
        check(!end21.forceHistory.get(0).force, "concurrent newer force=false won over older retained true");

        check(actQ.enqueueChunkForce(ChunkForceCommand.of(99, 1, 1, true)), "enqueue for onWorldUnload");
        actQ.onWorldUnload();
        checkEq(0, actQ.pendingChunkForceCount(), "onWorldUnload clears pending chunk forces");

        // 5. Missing-symbol fail-closed (1.21.1 and 26.1.2) and 1.7.10 fail-closed.
        SymbolTable sym21NoCf = buildSym21(true, true, true, true);
        HostWorldActions actNoCf21 = new HostWorldActions(HostAbi.MC_1_21_1, sym21NoCf, loader(), null);
        check(!actNoCf21.executeChunkForce(srv21, ChunkForceCommand.of(0, 1, 1, true)),
                "1.21.1 missing setChunkForced fails closed");
        actNoCf21.enqueueChunkForce(ChunkForceCommand.of(0, 1, 1, true));
        checkEq(0, actNoCf21.flushPendingChunkForces(srv21), "1.21.1 missing symbol flush returns 0");
        checkEq(0, actNoCf21.pendingChunkForceCount(), "1.21.1 missing symbol discards queued entries");

        SymbolTable sym26NoCf = buildSym26(true);
        HostWorldActions actNoCf26 = new HostWorldActions(HostAbi.MC_26_1_2, sym26NoCf, loader(), null);
        check(!actNoCf26.executeChunkForce(srv26, ChunkForceCommand.of(0, 1, 1, true)),
                "26.1.2 missing setChunkForced fails closed");

        SymbolTable sym17 = buildSym17(true, true);
        Stub17Server srv17 = new Stub17Server();
        srv17.worlds.put(Integer.valueOf(0), new Stub17WorldServer(0));
        HostWorldActions act17 = new HostWorldActions(HostAbi.MC_1_7_10, sym17, loader(), null);
        check(!act17.executeChunkForce(srv17, ChunkForceCommand.of(0, 1, 1, true)), "1.7.10 chunk force returns false");
        act17.enqueueChunkForce(ChunkForceCommand.of(0, 1, 1, true));
        checkEq(0, act17.flushPendingChunkForces(srv17), "1.7.10 flush returns 0");
        checkEq(0, act17.pendingChunkForceCount(), "1.7.10 flush discards queued entries");

        // 6. VirtualMachineError propagation on execute and flush.
        ow21.errorOnForce = new OutOfMemoryError("sim chunk force oom");
        boolean caughtExecVme = false;
        try {
            act21.executeChunkForce(srv21, ChunkForceCommand.of(0, 5, 5, true));
        } catch (OutOfMemoryError e) {
            caughtExecVme = true;
        }
        check(caughtExecVme, "executeChunkForce propagates VirtualMachineError");
        actQ.enqueueChunkForce(ChunkForceCommand.of(0, 6, 6, true));
        actQ.enqueueChunkForce(ChunkForceCommand.of(0, 7, 7, true));
        boolean caughtFlushVme = false;
        try {
            actQ.flushPendingChunkForces(srv21);
        } catch (OutOfMemoryError e) {
            caughtFlushVme = true;
        }
        ow21.errorOnForce = null;
        check(caughtFlushVme, "flushPendingChunkForces propagates VirtualMachineError");
        checkEq(2, actQ.pendingChunkForceCount(), "unprocessed entries retained after VME in flush");
        actQ.clearPendingChunkForces();
    }

    private static void testChunkForceFullFlushOverwriteAndConcurrency() throws Exception {
        final SymbolTable sym21 = buildSym21WithWorldOps(true, true, true);
        final ClassLoader cl = loader();
        final int cap = HostWorldActions.MAX_PENDING_CHUNK_FORCES;

        // 1. Full 4096-entry flush paused on unloaded dimension: overwriting in-flight keys succeeds
        //    without consuming an extra slot, while a 4097th distinct key is rejected and the newer
        //    force=false values survive requeue (and in-flight keys are cleared in finally).
        {
            final StubModServer srv = new StubModServer();
            final HostWorldActions act = new HostWorldActions(HostAbi.MC_1_21_1, sym21, cl, null);
            for (int i = 0; i < cap; i++) {
                if (!act.enqueueChunkForce(ChunkForceCommand.of(1, i, 0, true))) {
                    check(false, "full-flush enqueue failed at i=" + i);
                    break;
                }
            }
            checkEq(cap, act.pendingChunkForceCount(), "full-flush initial count is cap");

            final CountDownLatch entered = new CountDownLatch(1);
            final CountDownLatch resume = new CountDownLatch(1);
            final AtomicBoolean pausedOnce = new AtomicBoolean(false);
            final AtomicInteger flushed = new AtomicInteger(-1);
            final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
            srv.onLevelFor = new Runnable() {
                @Override
                public void run() {
                    if (pausedOnce.compareAndSet(false, true)) {
                        entered.countDown();
                        try {
                            if (!resume.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS)) {
                                err.set(new AssertionError("timed out waiting to resume full flush"));
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            err.set(e);
                        }
                    }
                }
            };
            Thread flushThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        flushed.set(act.flushPendingChunkForces(srv));
                    } catch (Throwable t) {
                        err.set(t);
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                    } finally {
                        entered.countDown();
                    }
                }
            }, "hwa-cf-full-flush");
            flushThread.start();
            try {
                check(entered.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "full flush entered levelFor");
                check(act.enqueueChunkForce(ChunkForceCommand.of(1, 0, 0, false)),
                        "overwrite first in-flight key accepted at cap");
                check(act.enqueueChunkForce(ChunkForceCommand.of(1, 2048, 0, false)),
                        "overwrite middle in-flight key accepted at cap");
                checkEq(cap, act.pendingChunkForceCount(), "distinct count remains cap after in-flight overwrites");
                checkEq(0L, act.pendingChunkForceOverflowCount(), "no overflow on in-flight overwrites");
                check(!act.enqueueChunkForce(ChunkForceCommand.of(1, cap, 0, true)),
                        "new 4097th distinct key rejected while full flush is in flight");
                checkEq(cap, act.pendingChunkForceCount(), "distinct count remains cap after 4097th rejection");
                checkEq(1L, act.pendingChunkForceOverflowCount(), "overflow incremented for 4097th key");
                check(act.enqueueChunkForce(ChunkForceCommand.of(1, 2048, 0, true)),
                        "re-overwrite pending key to true while in flight accepted");
                check(act.enqueueChunkForce(ChunkForceCommand.of(1, 2048, 0, false)),
                        "re-overwrite pending key back to false while in flight accepted");
                checkEq(cap, act.pendingChunkForceCount(), "distinct count remains cap after repeated overwrites");
            } finally {
                resume.countDown();
            }
            flushThread.join(HostSuite.HANG_SECONDS * 1_000L);
            srv.onLevelFor = null;
            check(!flushThread.isAlive(), "full flush thread exited");
            check(err.get() == null, "full flush thread error: " + err.get());
            checkEq(0, flushed.get(), "unloaded full flush applied 0 entries");
            checkEq(cap, act.pendingChunkForceCount(), "all 4096 distinct keys retained after unloaded flush");
            checkEq(1L, act.pendingChunkForceOverflowCount(), "no requeue overflow after unloaded flush");

            StubModServerLevel end = new StubModServerLevel(StubModLevel.END);
            srv.putLevel(end);
            checkEq(cap, act.flushPendingChunkForces(srv), "all 4096 entries applied once end loads");
            checkEq(0, act.pendingChunkForceCount(), "queue empty after end loads and flushes");
            checkEq(cap - 2, end.forcedChunks.size(), "two overwritten keys stayed unforced");
            check(!end.forcedChunks.contains(Long.valueOf(StubModLevel.chunkKey(0, 0))),
                    "key (0,0) delivered newer force=false");
            check(!end.forcedChunks.contains(Long.valueOf(StubModLevel.chunkKey(2048, 0))),
                    "key (2048,0) delivered newer force=false");
            check(end.forcedChunks.contains(Long.valueOf(StubModLevel.chunkKey(1, 0))),
                    "untouched key (1,0) delivered force=true");
            check(end.forcedChunks.contains(Long.valueOf(StubModLevel.chunkKey(cap - 1, 0))),
                    "untouched key (4095,0) delivered force=true");
            check(act.enqueueChunkForce(ChunkForceCommand.of(1, cap, 0, true)),
                    "new key accepted after in-flight set cleared in finally");
            act.clearPendingChunkForces();
        }

        // 2. Overlapping concurrent flush (newer Flush B finishes unloaded while older Flush A is paused):
        //    newer force=false is retained without extra slot usage and is not overwritten when A finishes.
        {
            final StubModServer srv = new StubModServer();
            final HostWorldActions act = new HostWorldActions(HostAbi.MC_1_21_1, sym21, cl, null);
            for (int i = 0; i < cap; i++) {
                act.enqueueChunkForce(ChunkForceCommand.of(1, i, 0, true));
            }
            final CountDownLatch aEntered = new CountDownLatch(1);
            final CountDownLatch aResume = new CountDownLatch(1);
            final AtomicBoolean aPaused = new AtomicBoolean(false);
            final AtomicReference<Thread> aRef = new AtomicReference<Thread>();
            final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
            srv.onLevelFor = new Runnable() {
                @Override
                public void run() {
                    if (Thread.currentThread() == aRef.get() && aPaused.compareAndSet(false, true)) {
                        aEntered.countDown();
                        try {
                            if (!aResume.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS)) {
                                err.set(new AssertionError("timed out resuming Flush A (case 2)"));
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            err.set(e);
                        }
                    }
                }
            };
            Thread threadA = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        act.flushPendingChunkForces(srv);
                    } catch (Throwable t) {
                        err.set(t);
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                    } finally {
                        aEntered.countDown();
                    }
                }
            }, "hwa-cf-overlap-a1");
            aRef.set(threadA);
            threadA.start();
            try {
                check(aEntered.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "overlap case 2: Flush A entered");
                check(act.enqueueChunkForce(ChunkForceCommand.of(1, 5, 0, false)),
                        "overlap case 2: overwrite (1,5,0) to false accepted");
                checkEq(0, act.flushPendingChunkForces(srv),
                        "overlap case 2: Flush B returns 0 while end unloaded");
                checkEq(cap, act.pendingChunkForceCount(),
                        "overlap case 2: count stays cap after Flush B finishes");
                checkEq(0L, act.pendingChunkForceOverflowCount(),
                        "overlap case 2: no overflow after Flush B requeues over in-flight A");
            } finally {
                aResume.countDown();
            }
            threadA.join(HostSuite.HANG_SECONDS * 1_000L);
            srv.onLevelFor = null;
            check(!threadA.isAlive() && err.get() == null, "overlap case 2: Flush A exited cleanly");
            checkEq(cap, act.pendingChunkForceCount(), "overlap case 2: count stays cap after Flush A finishes");
            checkEq(0L, act.pendingChunkForceOverflowCount(), "overlap case 2: no overflow after Flush A");

            StubModServerLevel end = new StubModServerLevel(StubModLevel.END);
            srv.putLevel(end);
            checkEq(cap, act.flushPendingChunkForces(srv), "overlap case 2: flush applies all 4096");
            checkEq(cap - 1, end.forcedChunks.size(), "overlap case 2: (1,5,0) stayed unforced");
            check(!end.forcedChunks.contains(Long.valueOf(StubModLevel.chunkKey(5, 0))),
                    "overlap case 2: newer Flush B force=false won over older Flush A");
        }

        // 3. Per-key serialization across overlapping concurrent flushes: Flush B leaves in-flight
        //    key (1,7,0) pending for Flush A while concurrently claiming distinct key (1,cap-1,0).
        //    Flush A exits unloaded before Flush B resumes without restoring stale force=true.
        {
            final StubModServer srv = new StubModServer();
            final HostWorldActions act = new HostWorldActions(HostAbi.MC_1_21_1, sym21, cl, null);
            for (int i = 0; i < cap - 1; i++) {
                act.enqueueChunkForce(ChunkForceCommand.of(1, i, 0, true));
            }
            final CountDownLatch aEntered = new CountDownLatch(1);
            final CountDownLatch aResume = new CountDownLatch(1);
            final CountDownLatch bEntered = new CountDownLatch(1);
            final CountDownLatch bResume = new CountDownLatch(1);
            final AtomicBoolean aPaused = new AtomicBoolean(false);
            final AtomicBoolean bPaused = new AtomicBoolean(false);
            final AtomicReference<Thread> aRef = new AtomicReference<Thread>();
            final AtomicReference<Thread> bRef = new AtomicReference<Thread>();
            final AtomicInteger bFlushed = new AtomicInteger(-1);
            final AtomicInteger bLevelCalls = new AtomicInteger(0);
            final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
            srv.onLevelFor = new Runnable() {
                @Override
                public void run() {
                    Thread cur = Thread.currentThread();
                    if (cur == aRef.get() && aPaused.compareAndSet(false, true)) {
                        aEntered.countDown();
                        try {
                            if (!aResume.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS)) {
                                err.set(new AssertionError("timed out resuming Flush A (case 3)"));
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            err.set(e);
                        }
                    } else if (cur == bRef.get()) {
                        bLevelCalls.incrementAndGet();
                        if (bPaused.compareAndSet(false, true)) {
                            bEntered.countDown();
                            try {
                                if (!bResume.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS)) {
                                    err.set(new AssertionError("timed out resuming Flush B (case 3)"));
                                }
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                err.set(e);
                            }
                        }
                    }
                }
            };
            Thread threadA = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        act.flushPendingChunkForces(srv);
                    } catch (Throwable t) {
                        err.set(t);
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                    } finally {
                        aEntered.countDown();
                    }
                }
            }, "hwa-cf-overlap-a2");
            Thread threadB = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        bFlushed.set(act.flushPendingChunkForces(srv));
                    } catch (Throwable t) {
                        err.set(t);
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                    } finally {
                        bEntered.countDown();
                    }
                }
            }, "hwa-cf-overlap-b2");
            aRef.set(threadA);
            bRef.set(threadB);
            threadA.start();
            StubModServerLevel end = new StubModServerLevel(StubModLevel.END);
            try {
                check(aEntered.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "overlap case 3: Flush A entered");
                check(act.enqueueChunkForce(ChunkForceCommand.of(1, 7, 0, false)),
                        "overlap case 3: overwrite (1,7,0) to false accepted");
                check(act.enqueueChunkForce(ChunkForceCommand.of(1, cap - 1, 0, true)),
                        "overlap case 3: distinct key (1,cap-1,0) accepted at cap");
                check(!act.enqueueChunkForce(ChunkForceCommand.of(1, cap, 0, true)),
                        "overlap case 3: 4097th distinct key rejected");
                threadB.start();
                check(bEntered.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "overlap case 3: Flush B entered for distinct key");
                aResume.countDown();
                threadA.join(HostSuite.HANG_SECONDS * 1_000L);
                check(!threadA.isAlive(), "overlap case 3: Flush A exited before Flush B resumed");
                checkEq(cap, act.pendingChunkForceCount(),
                        "overlap case 3: count is 4096 (4095 pending + 1 in-flight B)");
                checkEq(1L, act.pendingChunkForceOverflowCount(), "overlap case 3: no requeue overflow");
                srv.putLevel(end);
            } finally {
                aResume.countDown();
                bResume.countDown();
            }
            threadB.join(HostSuite.HANG_SECONDS * 1_000L);
            srv.onLevelFor = null;
            check(!threadB.isAlive() && err.get() == null, "overlap case 3: Flush B exited cleanly");
            checkEq(1, bLevelCalls.get(), "overlap case 3: Flush B touched only the 1 distinct key");
            checkEq(1, bFlushed.get(), "overlap case 3: Flush B applied distinct (1,cap-1,0,true)");
            checkEq(cap - 1, act.pendingChunkForceCount(),
                    "overlap case 3: 4095 remaining keys pending");
            checkEq(cap - 1, act.flushPendingChunkForces(srv), "overlap case 3: flush remaining 4095");
            checkEq(0, act.pendingChunkForceCount(), "overlap case 3: queue empty");
            checkEq(cap - 1, end.forcedChunks.size(), "overlap case 3: (1,7,0) not forced");
            check(!end.forcedChunks.contains(Long.valueOf(StubModLevel.chunkKey(7, 0))),
                    "overlap case 3: stale (1,7,0,true) was never restored");
            check(end.forcedChunks.contains(Long.valueOf(StubModLevel.chunkKey(cap - 1, 0))),
                    "overlap case 3: distinct (1,cap-1,0) stayed forced");
        }

        // 4. VirtualMachineError during full flush after in-flight overwrite clears in-flight tracking
        //    in finally and retains the newer overwritten value without overflow.
        {
            final StubModServer srv = new StubModServer();
            final StubModServerLevel ow = new StubModServerLevel(StubModLevel.OW);
            srv.putLevel(ow);
            final HostWorldActions act = new HostWorldActions(HostAbi.MC_1_21_1, sym21, cl, null);
            for (int i = 0; i < cap; i++) {
                act.enqueueChunkForce(ChunkForceCommand.of(0, i, 0, true));
            }
            final CountDownLatch entered = new CountDownLatch(1);
            final CountDownLatch resume = new CountDownLatch(1);
            final AtomicBoolean pausedOnce = new AtomicBoolean(false);
            final AtomicBoolean caughtOom = new AtomicBoolean(false);
            final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
            ow.onForceChunk = new Runnable() {
                @Override
                public void run() {
                    if (pausedOnce.compareAndSet(false, true)) {
                        entered.countDown();
                        try {
                            if (!resume.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS)) {
                                err.set(new AssertionError("timed out resuming VME flush"));
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            err.set(e);
                        }
                        throw new OutOfMemoryError("sim full flush oom");
                    }
                }
            };
            Thread vmeThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        act.flushPendingChunkForces(srv);
                    } catch (OutOfMemoryError expected) {
                        caughtOom.set(true);
                    } catch (Throwable t) {
                        err.set(t);
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                    } finally {
                        entered.countDown();
                    }
                }
            }, "hwa-cf-vme-flush");
            vmeThread.start();
            try {
                check(entered.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "vme full flush entered forceChunk");
                check(act.enqueueChunkForce(ChunkForceCommand.of(0, 1, 0, false)),
                        "vme full flush overwrite (0,1,0) to false accepted");
                check(!act.enqueueChunkForce(ChunkForceCommand.of(0, cap, 0, true)),
                        "vme full flush rejects 4097th key");
            } finally {
                resume.countDown();
            }
            vmeThread.join(HostSuite.HANG_SECONDS * 1_000L);
            ow.onForceChunk = null;
            check(!vmeThread.isAlive() && err.get() == null, "vme full flush thread exited cleanly");
            check(caughtOom.get(), "vme full flush propagated OutOfMemoryError");
            checkEq(cap, act.pendingChunkForceCount(), "vme full flush retained 4096 distinct keys");
            checkEq(1L, act.pendingChunkForceOverflowCount(), "vme full flush had no requeue overflow");
            checkEq(cap, act.flushPendingChunkForces(srv), "post-vme flush applies all 4096");
            checkEq(0, act.pendingChunkForceCount(), "post-vme queue empty");
            checkEq(cap - 1, ow.forcedChunks.size(), "post-vme overwritten key (0,1,0) stayed unforced");
            check(!ow.forcedChunks.contains(Long.valueOf(StubModLevel.chunkKey(1, 0))),
                    "post-vme key (0,1,0) delivered newer force=false");
            check(act.enqueueChunkForce(ChunkForceCommand.of(0, cap, 0, true)),
                    "post-vme in-flight tracking cleared so new key is accepted");
            act.clearPendingChunkForces();
        }

        // 5. Loaded chunk toggle ordering: Flush A pauses before applying force=true, newer force=false
        //    is enqueued and Flush B runs. Flush B leaves force=false pending and returns 0 without
        //    blocking; when Flush A resumes, it applies true then drains false so final state is false.
        {
            final StubModServer srv = new StubModServer();
            final StubModServerLevel ow = new StubModServerLevel(StubModLevel.OW);
            srv.putLevel(ow);
            final HostWorldActions act = new HostWorldActions(HostAbi.MC_1_21_1, sym21, cl, null);
            check(act.enqueueChunkForce(ChunkForceCommand.of(0, 5, 0, true)), "case 5: enqueue true");
            final CountDownLatch aEntered = new CountDownLatch(1);
            final CountDownLatch aResume = new CountDownLatch(1);
            final AtomicBoolean aPaused = new AtomicBoolean(false);
            final AtomicInteger aFlushed = new AtomicInteger(-1);
            final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
            ow.onForceChunk = new Runnable() {
                @Override
                public void run() {
                    if (aPaused.compareAndSet(false, true)) {
                        aEntered.countDown();
                        try {
                            if (!aResume.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS)) {
                                err.set(new AssertionError("timed out resuming Flush A (case 5)"));
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            err.set(e);
                        }
                    }
                }
            };
            Thread threadA = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        aFlushed.set(act.flushPendingChunkForces(srv));
                    } catch (Throwable t) {
                        err.set(t);
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                    } finally {
                        aEntered.countDown();
                    }
                }
            }, "hwa-cf-loaded-order-a");
            threadA.start();
            try {
                check(aEntered.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "case 5: Flush A paused before apply");
                check(act.enqueueChunkForce(ChunkForceCommand.of(0, 5, 0, false)), "case 5: enqueue false");
                checkEq(0, act.flushPendingChunkForces(srv),
                        "case 5: Flush B defers in-flight key and returns 0 without blocking");
                checkEq(0, ow.forceHistory.size(), "case 5: Flush B did not apply force=false ahead of A");
                checkEq(1, act.pendingChunkForceCount(), "case 5: newer force=false remains tracked");
            } finally {
                aResume.countDown();
            }
            threadA.join(HostSuite.HANG_SECONDS * 1_000L);
            ow.onForceChunk = null;
            check(!threadA.isAlive() && err.get() == null, "case 5: Flush A exited cleanly: " + err.get());
            checkEq(2, aFlushed.get(), "case 5: Flush A applied true then drained deferred false");
            checkEq(0, act.pendingChunkForceCount(), "case 5: queue empty after Flush A finished");
            checkEq(2, ow.forceHistory.size(), "case 5: exactly 2 ordered forceChunk calls");
            check(ow.forceHistory.get(0).force, "case 5: first call was true");
            check(!ow.forceHistory.get(1).force, "case 5: second call was false");
            check(!ow.forcedChunks.contains(Long.valueOf(StubModLevel.chunkKey(5, 0))),
                    "case 5: final state reflects force=false");
        }

        // 6. Loaded dim mixed batch: Flush B applies distinct key immediately while deferring in-flight
        //    overwrite to Flush A, and multiple toggles coalesce into one follow-up apply.
        {
            final StubModServer srv = new StubModServer();
            final StubModServerLevel ow = new StubModServerLevel(StubModLevel.OW);
            srv.putLevel(ow);
            final HostWorldActions act = new HostWorldActions(HostAbi.MC_1_21_1, sym21, cl, null);
            check(act.enqueueChunkForce(ChunkForceCommand.of(0, 10, 0, true)), "case 6: enqueue (10,0,true)");
            final CountDownLatch aEntered = new CountDownLatch(1);
            final CountDownLatch aResume = new CountDownLatch(1);
            final AtomicBoolean aPaused = new AtomicBoolean(false);
            final AtomicReference<Thread> aRef = new AtomicReference<Thread>();
            final AtomicInteger aFlushed = new AtomicInteger(-1);
            final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
            ow.onForceChunk = new Runnable() {
                @Override
                public void run() {
                    if (Thread.currentThread() == aRef.get() && aPaused.compareAndSet(false, true)) {
                        aEntered.countDown();
                        try {
                            if (!aResume.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS)) {
                                err.set(new AssertionError("timed out resuming Flush A (case 6)"));
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            err.set(e);
                        }
                    }
                }
            };
            Thread threadA = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        aFlushed.set(act.flushPendingChunkForces(srv));
                    } catch (Throwable t) {
                        err.set(t);
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                    } finally {
                        aEntered.countDown();
                    }
                }
            }, "hwa-cf-loaded-mixed-a");
            aRef.set(threadA);
            threadA.start();
            try {
                check(aEntered.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "case 6: Flush A paused");
                check(act.enqueueChunkForce(ChunkForceCommand.of(0, 10, 0, false)), "case 6: toggle (10,0) false");
                check(act.enqueueChunkForce(ChunkForceCommand.of(0, 11, 0, true)), "case 6: enqueue (11,0,true)");
                checkEq(1, act.flushPendingChunkForces(srv), "case 6: Flush B applied only distinct (11,0)");
                check(ow.forcedChunks.contains(Long.valueOf(StubModLevel.chunkKey(11, 0))),
                        "case 6: (11,0) already forced by Flush B");
                check(!ow.forcedChunks.contains(Long.valueOf(StubModLevel.chunkKey(10, 0))),
                        "case 6: (10,0) untouched while Flush A paused");
                check(act.enqueueChunkForce(ChunkForceCommand.of(0, 10, 0, true)), "case 6: toggle (10,0) true");
                check(act.enqueueChunkForce(ChunkForceCommand.of(0, 10, 0, false)), "case 6: toggle (10,0) false");
                checkEq(0, act.flushPendingChunkForces(srv), "case 6: Flush C defers coalesced (10,0)");
            } finally {
                aResume.countDown();
            }
            threadA.join(HostSuite.HANG_SECONDS * 1_000L);
            ow.onForceChunk = null;
            check(!threadA.isAlive() && err.get() == null, "case 6: Flush A exited cleanly: " + err.get());
            checkEq(2, aFlushed.get(), "case 6: Flush A applied true then single coalesced false");
            checkEq(0, act.pendingChunkForceCount(), "case 6: queue empty");
            check(!ow.forcedChunks.contains(Long.valueOf(StubModLevel.chunkKey(10, 0))),
                    "case 6: (10,0) final state is false");
            check(ow.forcedChunks.contains(Long.valueOf(StubModLevel.chunkKey(11, 0))),
                    "case 6: (11,0) final state is true");
        }

        // 7. clearPendingChunkForces cancels a pre-clear deferred flush request so a post-clear
        //    enqueue waits for an explicit post-clear flush, and a non-VM failure in pass 1 does not
        //    drop a deferred follow-up in pass 2.
        {
            final StubModServer srv = new StubModServer();
            final StubModServerLevel ow = new StubModServerLevel(StubModLevel.OW);
            srv.putLevel(ow);
            final HostWorldActions act = new HostWorldActions(HostAbi.MC_1_21_1, sym21, cl, null);
            check(act.enqueueChunkForce(ChunkForceCommand.of(0, 20, 0, true)), "case 7a: enqueue true");
            final CountDownLatch aEntered = new CountDownLatch(1);
            final CountDownLatch aResume = new CountDownLatch(1);
            final AtomicBoolean aPaused = new AtomicBoolean(false);
            final AtomicInteger aFlushed = new AtomicInteger(-1);
            final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
            ow.onForceChunk = new Runnable() {
                @Override
                public void run() {
                    if (aPaused.compareAndSet(false, true)) {
                        aEntered.countDown();
                        try {
                            if (!aResume.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS)) {
                                err.set(new AssertionError("timed out resuming Flush A (case 7a)"));
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            err.set(e);
                        }
                    }
                }
            };
            Thread threadA = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        aFlushed.set(act.flushPendingChunkForces(srv));
                    } catch (Throwable t) {
                        err.set(t);
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                    } finally {
                        aEntered.countDown();
                    }
                }
            }, "hwa-cf-clear-epoch-a");
            threadA.start();
            try {
                check(aEntered.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "case 7a: Flush A paused");
                check(act.enqueueChunkForce(ChunkForceCommand.of(0, 20, 0, false)), "case 7a: enqueue pre-clear false");
                checkEq(0, act.flushPendingChunkForces(srv), "case 7a: pre-clear Flush B deferred");
                act.clearPendingChunkForces();
                check(act.enqueueChunkForce(ChunkForceCommand.of(0, 20, 0, false)),
                        "case 7a: enqueue post-clear false without flushing");
            } finally {
                aResume.countDown();
            }
            threadA.join(HostSuite.HANG_SECONDS * 1_000L);
            ow.onForceChunk = null;
            check(!threadA.isAlive() && err.get() == null, "case 7a: Flush A exited cleanly: " + err.get());
            checkEq(1, aFlushed.get(), "case 7a: pre-clear flush request canceled by clearPendingChunkForces");
            checkEq(1, act.pendingChunkForceCount(), "case 7a: post-clear enqueue remains pending");
            checkEq(1, act.flushPendingChunkForces(srv), "case 7a: explicit flush delivers post-clear false");
            check(!ow.forcedChunks.contains(Long.valueOf(StubModLevel.chunkKey(20, 0))),
                    "case 7a: post-clear false applied");
        }
        {
            final StubModServer srv = new StubModServer();
            final StubModServerLevel ow = new StubModServerLevel(StubModLevel.OW);
            srv.putLevel(ow);
            ow.throwOnForceCx = 40;
            final HostWorldActions act = new HostWorldActions(HostAbi.MC_1_21_1, sym21, cl, null);
            check(act.enqueueChunkForce(ChunkForceCommand.of(0, 40, 0, true)), "case 7b: enqueue throwing true");
            final CountDownLatch aEntered = new CountDownLatch(1);
            final CountDownLatch aResume = new CountDownLatch(1);
            final AtomicBoolean aPaused = new AtomicBoolean(false);
            final AtomicInteger aFlushed = new AtomicInteger(-1);
            final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
            ow.onForceChunk = new Runnable() {
                @Override
                public void run() {
                    if (aPaused.compareAndSet(false, true)) {
                        aEntered.countDown();
                        try {
                            if (!aResume.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS)) {
                                err.set(new AssertionError("timed out resuming Flush A (case 7b)"));
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            err.set(e);
                        }
                    }
                }
            };
            Thread threadA = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        aFlushed.set(act.flushPendingChunkForces(srv));
                    } catch (Throwable t) {
                        err.set(t);
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                    } finally {
                        aEntered.countDown();
                    }
                }
            }, "hwa-cf-throw-followup-a");
            threadA.start();
            try {
                check(aEntered.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "case 7b: Flush A paused on throwing pass");
                check(act.enqueueChunkForce(ChunkForceCommand.of(0, 40, 0, true)), "case 7b: enqueue retry true");
                checkEq(0, act.flushPendingChunkForces(srv), "case 7b: Flush B deferred follow-up");
                ow.onForceChunk = new Runnable() {
                    @Override
                    public void run() {
                        ow.throwOnForceCx = Integer.MIN_VALUE;
                    }
                };
            } finally {
                aResume.countDown();
            }
            threadA.join(HostSuite.HANG_SECONDS * 1_000L);
            ow.onForceChunk = null;
            ow.throwOnForceCx = Integer.MIN_VALUE;
            check(!threadA.isAlive() && err.get() == null, "case 7b: Flush A exited cleanly: " + err.get());
            checkEq(1, aFlushed.get(), "case 7b: pass 1 threw and pass 2 delivered deferred follow-up");
            checkEq(0, act.pendingChunkForceCount(), "case 7b: queue empty");
            check(ow.forcedChunks.contains(Long.valueOf(StubModLevel.chunkKey(40, 0))),
                    "case 7b: pass 2 forced (40,0)");
        }

        // 8. A new world's chunk toggle enqueued and flushed after onWorldUnload while the previous
        //    server's flush is still blocked on the same key must never run on the old server; the
        //    old flush releases ownership and leaves the new entry pending for the new server's next tick.
        {
            final StubModServer srvA = new StubModServer();
            final StubModServerLevel owA = new StubModServerLevel(StubModLevel.OW);
            srvA.putLevel(owA);
            final StubModServer srvB = new StubModServer();
            final StubModServerLevel owB = new StubModServerLevel(StubModLevel.OW);
            srvB.putLevel(owB);
            final HostWorldActions act = new HostWorldActions(HostAbi.MC_1_21_1, sym21, cl, null);
            check(act.enqueueChunkForce(ChunkForceCommand.of(0, 60, 0, true)), "case 8: enqueue old world true");
            final CountDownLatch aEntered = new CountDownLatch(1);
            final CountDownLatch aResume = new CountDownLatch(1);
            final AtomicBoolean aPaused = new AtomicBoolean(false);
            final AtomicInteger aFlushed = new AtomicInteger(-1);
            final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
            owA.onForceChunk = new Runnable() {
                @Override
                public void run() {
                    if (aPaused.compareAndSet(false, true)) {
                        aEntered.countDown();
                        try {
                            if (!aResume.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS)) {
                                err.set(new AssertionError("timed out resuming Flush A (case 8)"));
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            err.set(e);
                        }
                    }
                }
            };
            Thread threadA = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        aFlushed.set(act.flushPendingChunkForces(srvA));
                    } catch (Throwable t) {
                        err.set(t);
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                    } finally {
                        aEntered.countDown();
                    }
                }
            }, "hwa-cf-cross-world-a");
            threadA.start();
            try {
                check(aEntered.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "case 8: Flush A paused on old server");
                act.onWorldUnload();
                check(act.enqueueChunkForce(ChunkForceCommand.of(0, 60, 0, false)),
                        "case 8: enqueue new world false for same key");
                checkEq(0, act.flushPendingChunkForces(srvB),
                        "case 8: new server flush defers while old server still holds key");
                checkEq(0, owB.forceCalls, "case 8: new server not yet called while key is in flight");
            } finally {
                aResume.countDown();
            }
            threadA.join(HostSuite.HANG_SECONDS * 1_000L);
            owA.onForceChunk = null;
            check(!threadA.isAlive() && err.get() == null, "case 8: Flush A exited cleanly: " + err.get());
            checkEq(1, aFlushed.get(), "case 8: old server flushed only its own pre-unload entry");
            checkEq(1, owA.forceCalls, "case 8: old server did not execute new world's toggle");
            checkEq(1, owA.forceHistory.size(), "case 8: old server history has single entry");
            check(owA.forceHistory.get(0).force, "case 8: old server entry remains true");
            check(owA.forcedChunks.contains(Long.valueOf(StubModLevel.chunkKey(60, 0))),
                    "case 8: old server forced set unchanged");
            checkEq(0, owB.forceCalls, "case 8: new world entry waits for next tick");
            checkEq(1, act.pendingChunkForceCount(), "case 8: new world entry remains pending");
            checkEq(1, act.flushPendingChunkForces(srvB), "case 8: next tick applies entry on new server");
            checkEq(0, act.pendingChunkForceCount(), "case 8: queue empty after new server flush");
            checkEq(1, owB.forceCalls, "case 8: new server called once");
            checkEq(1, owB.forceHistory.size(), "case 8: new server history has single entry");
            check(!owB.forceHistory.get(0).force, "case 8: new server received false toggle");
            checkEq(1, owA.forceCalls, "case 8: old server untouched after new server flush");
        }
    }

    private static void testDropItemsCanonicalXxh64Hashes() throws Exception {
        String[] sampleIds = new String[] {
            "laserio:card_item",
            "minecraft:cobblestone",
            "enderio:vibrant_alloy_ingot"
        };
        SymbolTable sym21 = buildSym21(true, true, true, true);
        StubModServer srv = new StubModServer();
        StubModServerLevel ow = new StubModServerLevel(StubModLevel.OW);
        srv.putLevel(ow);

        // No ComponentInternBridge attached: raw XXH64 hashes must resolve as bare stacks (metaId = 0)
        // and never fail with HWA_META_NO_BRIDGE / HWA_META_UNKNOWN.
        ReflectiveItemStackResolver res = new ReflectiveItemStackResolver(
                HostAbi.MC_1_21_1, sym21, loader(), null, null, null, null);
        StubModItem[] items = new StubModItem[sampleIds.length];
        long[] hashes = new long[sampleIds.length];
        int nonZeroNibbleCount = 0;
        long firstNonZeroHash = 0L;
        for (int i = 0; i < sampleIds.length; i++) {
            hashes[i] = Xxh64.hash(sampleIds[i]);
            items[i] = new StubModItem(sampleIds[i], 64);
            res.registerItem(sampleIds[i], items[i]);
            if (HostWorldActions.unpackResourceKind(hashes[i]) != 0) {
                nonZeroNibbleCount++;
                if (firstNonZeroHash == 0L) {
                    firstNonZeroHash = hashes[i];
                }
            }
        }
        check(nonZeroNibbleCount > 0, "at least one canonical XXH64 sample has non-zero top nibble");

        // Also include a non-zero-top-nibble raw hash whose low 32 bits equal META_ID_INVALID
        // and a zero-top-nibble raw hash with non-zero low 32 bits.
        long highInvalidLowHash = 0x9ABC_DEF0_FFFF_FFFFL;
        long zeroNibbleRawHash = 0x05A3_B1C2_D4E5_F607L;
        StubModItem highInvalidItem = new StubModItem("test:high_invalid_low", 64);
        StubModItem zeroNibbleItem = new StubModItem("test:zero_nibble_raw", 64);
        res.registerItemByHash(highInvalidLowHash, highInvalidItem);
        res.registerItemByHash(zeroNibbleRawHash, zeroNibbleItem);

        final List<Integer> seenMetaIds = new ArrayList<Integer>();
        HostWorldActions.ItemStackResolver spyingRes = new HostWorldActions.ItemStackResolver() {
            @Override
            public Object resolveItemStack(long resourceKeyBits, int id28, int count, int metaId) {
                seenMetaIds.add(Integer.valueOf(metaId));
                return res.resolveItemStack(resourceKeyBits, id28, count, metaId);
            }
        };
        HostWorldActions act = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), spyingRes, null);

        for (int i = 0; i < sampleIds.length; i++) {
            long h = hashes[i];
            byte[] payload = HostWorldActions.encodeDropItems(0, 0, 1 + i, 64, 1, h, 3L);
            DropItemsCommand dec = HostWorldActions.decodeDropItems(payload, 0, payload.length);
            check(dec != null, "xxh64 decode ok: " + sampleIds[i]);
            if (dec != null) {
                checkEq(h, dec.stack(0).keyBits, "xxh64 preserves raw keyBits: " + sampleIds[i]);
                checkEq(0, dec.stack(0).kind, "xxh64 normalized kind=0: " + sampleIds[i]);
                if (HostWorldActions.unpackResourceKind(h) != 0) {
                    checkEq(0, dec.stack(0).metaId, "xxh64 non-zero nibble sets metaId=0: " + sampleIds[i]);
                    checkEq(HostWorldActions.foldId28(h), dec.stack(0).id28,
                            "xxh64 non-zero nibble sets foldId28: " + sampleIds[i]);
                }
            }
            ow.spawned.clear();
            seenMetaIds.clear();
            check(act.handleDropItems(srv, payload, 0, payload.length), "xxh64 drop ok: " + sampleIds[i]);
            checkEq(1, ow.spawned.size(), "xxh64 spawned 1: " + sampleIds[i]);
            StubModStack spawned = ((StubModItemEntity) ow.spawned.get(0)).stack;
            check(spawned.item == items[i], "xxh64 resolved exact item: " + sampleIds[i]);
            checkEq(3, spawned.count, "xxh64 count 3: " + sampleIds[i]);
            check(spawned.appliedPatch == null, "xxh64 bare stack (no patch): " + sampleIds[i]);
            if (HostWorldActions.unpackResourceKind(h) != 0) {
                checkEq(Collections.singletonList(Integer.valueOf(0)), seenMetaIds,
                        "xxh64 resolver saw metaId=0: " + sampleIds[i]);
            }
        }

        // Non-zero top nibble with low 32 bits == 0xFFFFFFFF still drops with metaId = 0.
        ow.spawned.clear();
        byte[] pHigh = HostWorldActions.encodeDropItems(0, 0, 10, 64, 1, highInvalidLowHash, 2L);
        DropItemsCommand decHigh = HostWorldActions.decodeDropItems(pHigh, 0, pHigh.length);
        check(decHigh != null && decHigh.stack(0).metaId == 0, "xxh64 low=0xFFFFFFFF decodes with metaId=0");
        check(act.handleDropItems(srv, pHigh, 0, pHigh.length), "xxh64 low=0xFFFFFFFF drop ok");
        checkEq(1, ow.spawned.size(), "xxh64 low=0xFFFFFFFF spawned 1");
        check(((StubModItemEntity) ow.spawned.get(0)).stack.item == highInvalidItem, "xxh64 low=0xFFFFFFFF exact item");

        // Zero top nibble raw 64-bit hash drops as bare stack even without ComponentInternBridge.
        ow.spawned.clear();
        byte[] pZeroNib = HostWorldActions.encodeDropItems(0, 0, 11, 64, 1, zeroNibbleRawHash, 4L);
        check(act.handleDropItems(srv, pZeroNib, 0, pZeroNib.length), "xxh64 zero-nibble raw drop ok");
        checkEq(1, ow.spawned.size(), "xxh64 zero-nibble raw spawned 1");
        check(((StubModItemEntity) ow.spawned.get(0)).stack.item == zeroNibbleItem, "xxh64 zero-nibble exact item");
        check(((StubModItemEntity) ow.spawned.get(0)).stack.appliedPatch == null, "xxh64 zero-nibble bare stack");

        // Raw non-zero-nibble hash whose low 32 bits happen to match a poisoned metaId is not poisoned.
        ow.spawned.clear();
        final int lowBits = HostWorldActions.unpackMetaId(firstNonZeroHash);
        byte[] pPoisonCheck = HostWorldActions.encodeDropItems(0, 0, 12, 64, 1, firstNonZeroHash, 1L);
        checkEq(DropEnqueueResult.SPAWNED,
                act.handleDropItemsDetailed(srv, pPoisonCheck, 0, pPoisonCheck.length, false, m -> m == lowBits),
                "xxh64 non-zero nibble not falsely flagged by poisonedMetaFilter");

        // Packed non-item resource keys (metaId == 0) remain strictly rejected.
        long[] badPacked = new long[] {
            HostWorldActions.packResourceKey(1, 5, 0),
            HostWorldActions.packResourceKey(2, 42, 0),
            HostWorldActions.packResourceKey(1, HostWorldActions.foldId28(hashes[0]), 0),
            HostWorldActions.packResourceKey(0, 0, 7),
            HostWorldActions.packResourceKey(0, 5, ComponentInternBridge.META_ID_INVALID)
        };
        for (int i = 0; i < badPacked.length; i++) {
            byte[] bad = HostWorldActions.encodeDropItems(0, 0, 0, 64, 0, badPacked[i], 1L);
            check(HostWorldActions.decodeDropItems(bad, 0, bad.length) == null,
                    "bad packed key decode rejected idx=" + i);
            check(!act.handleDropItems(null, bad, 0, bad.length), "bad packed key handle rejected idx=" + i);
        }
        DropItemsCommand spoofFluid = new DropItemsCommand(
                0, 0, 0L, 0, 64, 0,
                new DropStack[] { new DropStack(HostWorldActions.packResourceKey(1, 5, 0), 0, 5, 0, 1L) });
        checkEq(DropEnqueueResult.REJECTED_INVALID, act.handleDropItemsDetailed(srv, spoofFluid, false, null),
                "spoofed DropStack wrapping packResourceKey(1, 5, 0) rejected");

        // Unregistered non-zero-nibble fluid key with non-zero meta must never resolve an item via id28.
        ow.spawned.clear();
        long fluidWithMeta = HostWorldActions.packResourceKey(1, HostWorldActions.foldId28(hashes[0]), 7);
        byte[] pFluidMeta = HostWorldActions.encodeDropItems(0, 0, 13, 64, 1, fluidWithMeta, 1L);
        check(!act.handleDropItems(srv, pFluidMeta, 0, pFluidMeta.length),
                "unregistered fluid key with meta does not match registered item via id28");
        checkEq(0, ow.spawned.size(), "unregistered fluid key spawned 0");

        // Explicit DropStack.metaId on a raw XXH64 hash still forwards to ComponentInternBridge (and fails closed if unknown).
        ComponentInternBridge bridge = new ComponentInternBridge();
        int metaId = bridge.internPatch(Collections.singletonList(
                ComponentEntry.present(ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(5))));
        HostPatchBridge patchBridge = new HostPatchBridge() {
            @Override public Object getComponentsPatch(Object hostStack) { return ((StubModStack) hostStack).appliedPatch; }
            @Override public boolean isPatchEmpty(Object p) { return p == null || ((StubModPatch) p).isEmpty(); }
            @Override public Map<String, Optional<Object>> readPatchEntries(Object p) { return ((StubModPatch) p).entries; }
            @Override public Object buildPatch(Map<String, Optional<Object>> e) { return new StubModPatch(new HashMap<String, Optional<Object>>(e)); }
            @Override public Object createStack(long itemHash, int count, Object hostPatch) { return null; }
        };
        NbtOpsCodec codec = new NbtOpsCodec() {
            @Override public Tag encodeToNbt(String k, Object v) throws IOException { return NbtOpsCodec.DEFAULT.encodeToNbt(k, v); }
            @Override public Object decodeFromNbt(String k, Tag t) { return (t instanceof IntTag) ? Integer.valueOf(((IntTag) t).value()) : null; }
        };
        ReflectiveItemStackResolver metaRes = new ReflectiveItemStackResolver(
                HostAbi.MC_1_21_1, sym21, loader(), bridge, new ModernComponentSerializer(codec, patchBridge), null, null);
        for (int i = 0; i < sampleIds.length; i++) {
            metaRes.registerItem(sampleIds[i], items[i]);
        }
        HostWorldActions metaAct = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), metaRes, null);
        ow.spawned.clear();
        DropItemsCommand explicitMetaCmd = new DropItemsCommand(
                0, 0, WorldEventGate.packBlockPos(14, 64, 1), 14, 64, 1,
                new DropStack[] { new DropStack(firstNonZeroHash, 0, HostWorldActions.foldId28(firstNonZeroHash), metaId, 1L) });
        checkEq(DropEnqueueResult.SPAWNED, metaAct.handleDropItemsDetailed(srv, explicitMetaCmd, false, null),
                "explicit DropStack.metaId on raw XXH64 applies MCP1 patch");
        checkEq(1, ow.spawned.size(), "explicit meta raw XXH64 spawned 1");
        check(((StubModItemEntity) ow.spawned.get(0)).stack.appliedPatch != null,
                "explicit meta raw XXH64 patch attached");
        ow.spawned.clear();
        DropItemsCommand unknownMetaCmd = new DropItemsCommand(
                0, 0, WorldEventGate.packBlockPos(15, 64, 1), 15, 64, 1,
                new DropStack[] { new DropStack(firstNonZeroHash, 0, HostWorldActions.foldId28(firstNonZeroHash), metaId + 77, 1L) });
        check(!metaAct.handleDropItems(srv, unknownMetaCmd), "unknown explicit DropStack.metaId fails closed");
        checkEq(0, ow.spawned.size(), "unknown explicit DropStack.metaId spawned 0");
    }

    private static void testDropItemsPoisonedMetaFilter() throws Exception {
        final long stoneHash = Xxh64.hash("minecraft:stone");
        final StubModItem stone = new StubModItem("minecraft:stone", 64);
        final int cleanMeta = 0x80000301;
        final int poisonedMeta = 0x80000302;
        final AtomicInteger resolveCalls = new AtomicInteger();

        HostWorldActions.ItemStackResolver resolver = new HostWorldActions.ItemStackResolver() {
            @Override
            public Object resolveItemStack(long resourceKeyBits, int id28, int count, int metaId) {
                resolveCalls.incrementAndGet();
                return new StubModStack(stone, count);
            }
        };
        SymbolTable sym21 = buildSym21(true, true, true, true);
        HostDiagRing diag = new HostDiagRing();
        HostWorldActions act = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), resolver, diag);

        StubModServer srv = new StubModServer();
        StubModServerLevel ow = new StubModServerLevel(StubModLevel.OW);
        srv.putLevel(ow);

        PlayerInvSync.IntMetaPredicate onlyPoisoned = new PlayerInvSync.IntMetaPredicate() {
            @Override
            public boolean test(int metaId) {
                return metaId == poisonedMeta;
            }
        };
        PlayerInvSync.IntMetaPredicate poisonAll = new PlayerInvSync.IntMetaPredicate() {
            @Override
            public boolean test(int metaId) {
                return true;
            }
        };

        // Mixed stack (clean + poisoned) on a loaded chunk must reject whole command with zero spawns or queues.
        byte[] mixed = HostWorldActions.encodeDropItems(
                0, 0, 1, 64, 1,
                new long[] {
                    HostWorldActions.packItemKey(stoneHash, cleanMeta),
                    HostWorldActions.packItemKey(stoneHash, poisonedMeta)
                },
                new long[] { 3L, 5L });
        DropEnqueueResult rMixed = act.handleDropItemsDetailed(srv, mixed, 0, mixed.length, true, onlyPoisoned);
        checkEq(DropEnqueueResult.REJECTED_INVALID, rMixed, "poisoned mixed drop rejected on loaded chunk");
        checkEq(DropOutcome.Kind.REJECTED, act.lastDropOutcome().kind(), "lastDropOutcome kind REJECTED");
        checkEq(DropEnqueueResult.REJECTED_INVALID, act.lastDropOutcome().enqueueResult(), "lastDropOutcome reason REJECTED_INVALID");
        checkEq(8L, act.lastDropOutcome().unspawnedItems(), "lastDropOutcome reports full 8 unspawned items");
        checkEq(0, ow.spawned.size(), "zero partial stacks spawned for poisoned mixed drop");
        checkEq(0, act.pendingDropCount(), "poisoned mixed drop never queued");
        checkEq(0, resolveCalls.get(), "resolver never called for poisoned mixed drop");
        boolean sawPoisonDiag = false;
        for (HostDiagRing.Entry e : diag.snapshot()) {
            if (e.severity() == HostDiagRing.Severity.WARN && "CMD_DROP_POISONED_META".equals(e.code())) {
                sawPoisonDiag = true;
                break;
            }
        }
        check(sawPoisonDiag, "CMD_DROP_POISONED_META warning emitted");

        // Poisoned drop on unloaded server/dimension must NOT enter pendingDrops even when queueIfUnloaded is true.
        byte[] poisonedSingle = HostWorldActions.encodeDropItems(
                0, 0, 2, 64, 2, HostWorldActions.packItemKey(stoneHash, poisonedMeta), 4L);
        checkEq(DropEnqueueResult.REJECTED_INVALID,
                act.handleDropItemsDetailed(null, poisonedSingle, 0, poisonedSingle.length, true, onlyPoisoned),
                "poisoned drop rejected when server is null");
        checkEq(0, act.pendingDropCount(), "null-server poisoned drop not queued");
        byte[] poisonedNether = HostWorldActions.encodeDropItems(
                -1, 0, 2, 64, 2, HostWorldActions.packItemKey(stoneHash, poisonedMeta), 2L);
        checkEq(DropEnqueueResult.REJECTED_INVALID,
                act.handleDropItemsDetailed(srv, poisonedNether, 0, poisonedNether.length, true, onlyPoisoned),
                "poisoned drop rejected when dimension is unloaded");
        checkEq(0, act.pendingDropCount(), "unloaded-dim poisoned drop not queued");

        // Plain meta_id == 0 is never rejected even when the predicate returns true for all IDs.
        byte[] plain = HostWorldActions.encodeDropItems(
                0, 0, 3, 64, 3, HostWorldActions.packItemKey(stoneHash, 0), 2L);
        checkEq(DropEnqueueResult.SPAWNED,
                act.handleDropItemsDetailed(srv, plain, 0, plain.length, true, poisonAll),
                "plain meta_id=0 allowed under poison-all predicate");
        checkEq(1, ow.spawned.size(), "plain drop spawned");

        // Unrelated non-empty meta_id spawns normally under onlyPoisoned.
        byte[] clean = HostWorldActions.encodeDropItems(
                0, 0, 4, 64, 4, HostWorldActions.packItemKey(stoneHash, cleanMeta), 6L);
        checkEq(DropEnqueueResult.SPAWNED,
                act.handleDropItemsDetailed(srv, clean, 0, clean.length, true, onlyPoisoned),
                "unrelated clean meta_id allowed");
        checkEq(2, ow.spawned.size(), "clean drop spawned");

        // Null predicate permits the previously poisoned meta_id.
        checkEq(DropEnqueueResult.SPAWNED,
                act.handleDropItemsDetailed(srv, poisonedSingle, 0, poisonedSingle.length, true, null),
                "null predicate permits drop");
        checkEq(3, ow.spawned.size(), "drop spawned with null predicate");

        // Malformed payload still returns REJECTED_INVALID.
        checkEq(DropEnqueueResult.REJECTED_INVALID,
                act.handleDropItemsDetailed(srv, new byte[] { 1, 2, 3 }, 0, 3, true, onlyPoisoned),
                "short drop payload rejected");
    }

    private static void testEntityLifecycle() throws Exception {
        // 1. EntitySpawnCommand codec (40 B: def_id:u32, dim:i32, x:f64, y:f64, z:f64, entity_id:u64).
        long genEid = (0x8000_0000L << 32) | 7L;
        byte[] spRaw = EntitySpawnCommand.encode(0x8000_0005, -1, 12.5, -32.25, 30_000_000.0, genEid);
        checkEq(40, spRaw.length, "CMD_ENTITY_SPAWN wire bytes == 40");
        EntitySpawnCommand sp = EntitySpawnCommand.decode(spRaw);
        check(sp != null, "decode EntitySpawnCommand");
        checkEq(0x8000_0005, sp.defId, "spawn defId");
        checkEq(-1, sp.dim, "spawn dim");
        checkNear(12.5, sp.x, 1e-9, "spawn x");
        checkNear(-32.25, sp.y, 1e-9, "spawn y");
        checkNear(30_000_000.0, sp.z, 1e-9, "spawn z at exact horizontal max");
        checkEq(genEid, sp.entityId, "spawn entityId");
        ByteBuffer spBb = ByteBuffer.wrap(spRaw).order(ByteOrder.BIG_ENDIAN);
        check(EntitySpawnCommand.decode(spBb) != null, "spawn ByteBuffer decode ignores caller byte order");
        checkEq(0, spBb.position(), "spawn ByteBuffer position preserved");
        checkEq(ByteOrder.BIG_ENDIAN, spBb.order(), "spawn ByteBuffer order preserved");

        check(EntitySpawnCommand.decode(new byte[39]) == null, "spawn 39 B rejected");
        check(EntitySpawnCommand.decode(new byte[41]) == null, "spawn 41 B rejected");
        check(EntitySpawnCommand.decode((ByteBuffer) null) == null, "spawn null ByteBuffer rejected");
        check(EntitySpawnCommand.decode(EntitySpawnCommand.encode(1, 0, Double.NaN, 0, 0, 0)) == null, "spawn NaN x");
        check(EntitySpawnCommand.decode(EntitySpawnCommand.encode(1, 0, 0, Double.POSITIVE_INFINITY, 0, 0)) == null, "spawn +Inf y");
        check(EntitySpawnCommand.decode(EntitySpawnCommand.encode(1, 0, 0, 0, Double.NEGATIVE_INFINITY, 0)) == null, "spawn -Inf z");
        check(EntitySpawnCommand.decode(EntitySpawnCommand.encode(1, 0, 30_000_000.1, 0, 0, 0)) == null, "spawn OOB x");
        check(EntitySpawnCommand.decode(EntitySpawnCommand.encode(1, 0, 0, 0, -30_000_000.1, 0)) == null, "spawn OOB z");
        check(EntitySpawnCommand.decode(EntitySpawnCommand.encode(1, 0, 0, 10_000.1, 0, 0)) == null, "spawn OOB y");
        check(EntitySpawnCommand.decode(EntitySpawnCommand.encode(1, 0, 0, -10_000.1, 0, 0)) == null, "spawn OOB -y");

        // 2. EntityDespawnCommand codec (8 B: entity_id:u64).
        byte[] dsRaw = EntityDespawnCommand.encode(genEid);
        checkEq(8, dsRaw.length, "CMD_ENTITY_DESPAWN wire bytes == 8");
        EntityDespawnCommand ds = EntityDespawnCommand.decode(ByteBuffer.wrap(dsRaw));
        check(ds != null && ds.entityId == genEid && ds.entityIndex() == 7 && ds.entityGen() == 0x8000_0000,
                "despawn ByteBuffer decode");
        check(EntityDespawnCommand.decode(new byte[7]) == null, "despawn 7 B rejected");
        check(EntityDespawnCommand.decode(new byte[9]) == null, "despawn 9 B rejected");

        // 3. EntitySyncCommand codec (6 B header + dirty fields).
        byte[] sy0 = EntitySyncCommand.encode(42, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        checkEq(6, sy0.length, "sync mask=0 is 6 B");
        byte[] syPos = EntitySyncCommand.encode(42, HostWorldActions.ENTITY_SYNC_DIRTY_POS, 1, 2, 3, 0, 0, 0, 0, 0);
        checkEq(30, syPos.length, "sync POS is 30 B");
        byte[] syVel = EntitySyncCommand.encode(42, HostWorldActions.ENTITY_SYNC_DIRTY_VEL, 0, 0, 0, 1.5f, -0.5f, 2.0f, 0, 0);
        checkEq(18, syVel.length, "sync VEL is 18 B");
        byte[] syRot = EntitySyncCommand.encode(42, HostWorldActions.ENTITY_SYNC_DIRTY_ROT, 0, 0, 0, 0, 0, 0, 90.0f, -15.0f);
        checkEq(14, syRot.length, "sync ROT is 14 B");
        byte[] syAll = EntitySyncCommand.encode(42, HostWorldActions.ENTITY_SYNC_SUPPORTED_MASK,
                10.0, 64.0, -5.0, 0.25f, 0.5f, -0.25f, 45.0f, 120.0f);
        checkEq(50, syAll.length, "sync POS|VEL|ROT is 50 B");
        EntitySyncCommand decAll = EntitySyncCommand.decode(ByteBuffer.wrap(syAll).order(ByteOrder.BIG_ENDIAN));
        check(decAll != null && decAll.entityId == 42 && decAll.hasPosition() && decAll.hasVelocity() && decAll.hasRotation(),
                "sync all ByteBuffer decode");
        check(EntitySyncCommand.decode(ByteBuffer.wrap(sy0)) != null, "sync mask=0 ByteBuffer decode");
        ByteBuffer framed = ByteBuffer.allocate(syAll.length + 7);
        framed.position(3);
        framed.put(syAll);
        framed.flip();
        framed.position(3);
        EntitySyncCommand[] decoded = {
            decAll, EntitySyncCommand.decode(syAll), EntitySyncCommand.decode(framed)
        };
        for (EntitySyncCommand sync : decoded) {
            double[] fields = { sync.x, sync.y, sync.z, sync.vx, sync.vy, sync.vz, sync.yaw, sync.pitch };
            checkEq("[10.0, 64.0, -5.0, 0.25, 0.5, -0.25, 45.0, 120.0]", Arrays.toString(fields), "sync fields");
        }
        check(EntitySyncCommand.decode(syPos, 0, 29) == null, "sync truncated POS rejected");
        byte[] syExtra = Arrays.copyOf(syPos, 31);
        check(EntitySyncCommand.decode(syExtra) == null, "sync trailing byte rejected");
        byte[] badMask = Arrays.copyOf(sy0, 6);
        badMask[4] = 8; // unsupported DIRTY_HP bit
        check(EntitySyncCommand.decode(badMask) == null, "sync unsupported mask bit rejected");
        check(EntitySyncCommand.decode(EntitySyncCommand.encode(42, HostWorldActions.ENTITY_SYNC_DIRTY_VEL,
                0, 0, 0, Float.NaN, 0, 0, 0, 0)) == null, "sync NaN vel rejected");
        check(EntitySyncCommand.decode(EntitySyncCommand.encode(42, HostWorldActions.ENTITY_SYNC_DIRTY_VEL,
                0, 0, 0, 1025.0f, 0, 0, 0, 0)) == null, "sync OOB vel rejected");
        check(EntitySyncCommand.decode(EntitySyncCommand.encode(42, HostWorldActions.ENTITY_SYNC_DIRTY_ROT,
                0, 0, 0, 0, 0, 0, Float.POSITIVE_INFINITY, 0)) == null, "sync Inf rot rejected");
        check(EntitySyncCommand.decode(EntitySyncCommand.encode(42, HostWorldActions.ENTITY_SYNC_DIRTY_POS,
                30_000_001.0, 0, 0, 0, 0, 0, 0, 0)) == null, "sync OOB pos rejected");

        // 4. 1.21.1 spawn (1-arg EntityType.create(Level)), sync, despawn (direct + generational).
        SymbolTable sym21 = buildSym21WithWorldOps(true, true, false);
        StubModServer srv21 = new StubModServer();
        StubModServerLevel ow21 = new StubModServerLevel(StubModLevel.OW);
        StubModServerLevel nether21 = new StubModServerLevel(StubModLevel.NETHER);
        srv21.putLevel(ow21);
        srv21.putLevel(nether21);
        final StubEntityType zombieType = new StubEntityType(55);
        EntityTypeResolver resolver = new EntityTypeResolver() {
            @Override
            public Object resolveEntityType(int defId) {
                return defId == 10 ? zombieType : null;
            }
        };
        HostWorldActions act21 = new HostWorldActions(HostAbi.MC_1_21_1, sym21, loader(), null);
        EntitySpawnCommand spawn21 = new EntitySpawnCommand(10, 0, 4.5, 65.0, -9.5, genEid, 135.0f, 110.0f);
        int assigned = act21.executeEntitySpawn(srv21, spawn21, resolver);
        checkEq(55, assigned, "1.21.1 spawn returns assigned id 55");
        checkEq(1, zombieType.create1Calls, "1.21.1 called 1-arg EntityType.create");
        checkEq(0, zombieType.create2Calls, "1.21.1 did not call 2-arg create");
        StubModEntity spawned = zombieType.lastCreated;
        check(spawned.movedBeforeAdd, "entity positioned before addFreshEntity");
        checkEq(1, spawned.moveToCalls, "1.21.1 used moveTo");
        checkNear(4.5, spawned.absX, 1e-9, "spawned x");
        checkNear(65.0, spawned.absY, 1e-9, "spawned y");
        checkNear(-9.5, spawned.absZ, 1e-9, "spawned z");
        checkNear(135.0, spawned.absYaw, 1e-6, "spawned yaw");
        checkNear(90.0, spawned.absPitch, 1e-6, "spawned pitch clamped to 90");

        // Sync POS only (without setPos mapped -> preserves existing yaw/pitch via getYRot/getXRot).
        check(act21.executeEntitySync(srv21, EntitySyncCommand.decode(
                EntitySyncCommand.encode(55, HostWorldActions.ENTITY_SYNC_DIRTY_POS, 20.0, 70.0, 30.0, 0, 0, 0, 0, 0))),
                "1.21.1 sync POS only succeeds");
        checkNear(20.0, spawned.absX, 1e-9, "synced x");
        checkNear(135.0, spawned.yRot, 1e-6, "POS-only sync preserved yaw");
        checkNear(90.0, spawned.xRot, 1e-6, "POS-only sync preserved pitch");

        // Sync ROT only and VEL only.
        int movesBeforeRot = spawned.moveToCalls;
        check(act21.executeEntitySync(srv21, EntitySyncCommand.decode(
                EntitySyncCommand.encode(55, HostWorldActions.ENTITY_SYNC_DIRTY_ROT, 0, 0, 0, 0, 0, 0, -45.0f, -120.0f))),
                "1.21.1 sync ROT only succeeds");
        checkEq(movesBeforeRot, spawned.moveToCalls, "ROT-only sync did not call moveTo");
        checkNear(-45.0, spawned.yRot, 1e-6, "ROT-only yaw");
        checkNear(-90.0, spawned.xRot, 1e-6, "ROT-only pitch clamped");
        checkNear(-45.0, spawned.headYaw, 1e-6, "ROT-only head yaw updated");

        check(act21.executeEntitySync(srv21, EntitySyncCommand.decode(
                EntitySyncCommand.encode(55, HostWorldActions.ENTITY_SYNC_DIRTY_VEL, 0, 0, 0, 1.0f, 0.5f, -2.0f, 0, 0))),
                "1.21.1 sync VEL only succeeds");
        checkNear(1.0, spawned.vx, 1e-6, "VEL vx");
        checkNear(0.5, spawned.vy, 1e-6, "VEL vy");
        checkNear(-2.0, spawned.vz, 1e-6, "VEL vz");

        // Sync combined POS|VEL|ROT.
        check(act21.executeEntitySync(srv21, EntitySyncCommand.decode(
                EntitySyncCommand.encode(55, HostWorldActions.ENTITY_SYNC_SUPPORTED_MASK,
                        1.0, 2.0, 3.0, -1.0f, 0.0f, 1.0f, 15.0f, 30.0f))),
                "1.21.1 sync combined succeeds");
        checkNear(1.0, spawned.absX, 1e-9, "combined x");
        checkNear(15.0, spawned.yRot, 1e-6, "combined yaw");
        checkNear(-1.0, spawned.vx, 1e-6, "combined vx");

        // Sync mask=0 (no-op) and missing entity.
        check(act21.executeEntitySync(srv21, new EntitySyncCommand(55, 0, 0, 0, 0, 0, 0, 0, 0, 0)),
                "sync mask=0 on existing entity returns true");
        check(!act21.executeEntitySync(srv21, new EntitySyncCommand(999, 0, 0, 0, 0, 0, 0, 0, 0, 0)),
                "sync on missing entity returns false");
        check(!act21.executeEntitySync(srv21, new EntitySyncCommand(0, 0, 0, 0, 0, 0, 0, 0, 0, 0)),
                "sync entityId=0 returns false");
        check(!act21.executeEntitySync(srv21, new EntitySyncCommand(55, HostWorldActions.ENTITY_SYNC_DIRTY_POS,
                Double.NaN, 0, 0, 0, 0, 0, 0, 0)), "sync direct NaN rejected");

        // Sync with setPos mapped uses setPos directly.
        SymbolTable sym21SetPos = buildSym21WithWorldOps(true, true, true);
        HostWorldActions act21SetPos = new HostWorldActions(HostAbi.MC_1_21_1, sym21SetPos, loader(), null);
        check(act21SetPos.executeEntitySync(srv21, EntitySyncCommand.decode(
                EntitySyncCommand.encode(55, HostWorldActions.ENTITY_SYNC_DIRTY_POS, 7.0, 8.0, 9.0, 0, 0, 0, 0, 0))),
                "sync POS with setPos bound succeeds");
        checkEq(1, spawned.setPosCalls, "setPos invoked directly");

        // Generational despawn safety: register bystander entity id=7 (matching low 32 bits of genEid).
        StubModEntity bystander = new StubModEntity();
        bystander.id = 7;
        ow21.registerEntity(bystander);
        long unknownGen = (2L << 32) | 7L;
        check(!act21.executeEntityDespawn(srv21, EntityDespawnCommand.of(unknownGen)),
                "unknown generational id fails closed");
        check(!bystander.discarded, "unknown generational id did NOT discard bystander entity 7");
        check(act21.executeEntityDespawn(srv21, EntityDespawnCommand.of(genEid)),
                "tracked generational id despawns entity 55");
        check(spawned.discarded, "entity 55 discarded");
        check(!bystander.discarded, "bystander entity 7 untouched");
        check(!act21.executeEntityDespawn(srv21, EntityDespawnCommand.of(genEid)),
                "second despawn of same generational id returns false");

        // Direct Minecraft id despawn in Nether + invalid ids.
        StubModEntity netherMob = new StubModEntity();
        netherMob.id = 88;
        nether21.registerEntity(netherMob);
        check(act21.executeEntityDespawn(srv21, EntityDespawnCommand.of(88L)), "direct id despawns nether entity");
        check(netherMob.discarded, "nether entity discarded");
        check(!act21.executeEntityDespawn(srv21, EntityDespawnCommand.of(0L)), "despawn 0L rejected");
        check(!act21.executeEntityDespawn(srv21, EntityDespawnCommand.of(0x0000_0000_FFFF_FFFFL)),
                "despawn > Integer.MAX_VALUE rejected");

        // onWorldUnload clears tracked generational id mapping.
        long genEid2 = (3L << 32) | 7L;
        final StubEntityType t2 = new StubEntityType(56);
        int id56 = act21.executeEntitySpawn(srv21, new EntitySpawnCommand(1, 0, 0, 64, 0, genEid2),
                new EntityTypeResolver() {
                    @Override
                    public Object resolveEntityType(int defId) {
                        return t2;
                    }
                });
        checkEq(56, id56, "spawn entity 56");
        act21.onWorldUnload();
        check(!act21.executeEntityDespawn(srv21, EntityDespawnCommand.of(genEid2)),
                "onWorldUnload cleared tracked generational mapping");
        check(!t2.lastCreated.discarded && !bystander.discarded, "neither entity 56 nor 7 discarded after unload");

        // Spawn failure paths: unknown type, addFreshEntity==false, null create, non-positive id, unloaded dim, NaN/OOB.
        checkEq(-1, act21.executeEntitySpawn(srv21, new EntitySpawnCommand(999, 0, 0, 64, 0, 0), resolver),
                "unknown entity type fails closed");
        checkEq(-1, act21.executeEntitySpawn(srv21, new EntitySpawnCommand(10, 1, 0, 64, 0, 0), resolver),
                "unloaded dim spawn returns -1");
        checkEq(-1, act21.executeEntitySpawn(srv21, new EntitySpawnCommand(10, 0, 0, 64, 0, 0, Float.NaN, 0), resolver),
                "non-finite yaw spawn returns -1");
        ow21.rejectSpawn = true;
        checkEq(-1, act21.executeEntitySpawn(srv21, new EntitySpawnCommand(10, 0, 0, 64, 0, 0), resolver),
                "addFreshEntity == false returns -1");
        ow21.rejectSpawn = false;
        zombieType.returnNull = true;
        checkEq(-1, act21.executeEntitySpawn(srv21, new EntitySpawnCommand(10, 0, 0, 64, 0, 0), resolver),
                "EntityType.create returning null returns -1");
        zombieType.returnNull = false;
        final StubEntityType zeroIdType = new StubEntityType(0);
        checkEq(-1, act21.executeEntitySpawn(srv21, new EntitySpawnCommand(1, 0, 0, 64, 0, 0),
                new EntityTypeResolver() {
                    @Override
                    public Object resolveEntityType(int defId) {
                        return zeroIdType;
                    }
                }), "non-positive assigned id returns -1");

        // 5. 26.1.2 spawn (2-arg EntityType.create(Level, EntitySpawnReason) -> COMMAND, EVENT, missing).
        SymbolTable sym26Cmd = buildSym26WithWorldOps(true, true, StubSpawnReason.class, "create2");
        StubModServer srv26 = new StubModServer();
        StubModServerLevel ow26 = new StubModServerLevel(StubModLevel.OW);
        srv26.putLevel(ow26);
        HostWorldActions act26Cmd = new HostWorldActions(HostAbi.MC_26_1_2, sym26Cmd, loader(), null);
        final StubEntityType type26 = new StubEntityType(77);
        int id77 = act26Cmd.executeEntitySpawn(srv26, new EntitySpawnCommand(2, 0, 1, 70, 2, 0),
                new EntityTypeResolver() {
                    @Override
                    public Object resolveEntityType(int defId) {
                        return type26;
                    }
                });
        checkEq(77, id77, "26.1.2 spawn returns assigned id 77");
        checkEq(1, type26.create2Calls, "26.1.2 called 2-arg create");
        checkEq(StubSpawnReason.COMMAND, type26.lastReason, "26.1.2 passed EntitySpawnReason.COMMAND");
        checkEq(1, type26.lastCreated.snapToCalls, "26.1.2 used snapTo");

        SymbolTable sym26Ev = buildSym26WithWorldOps(true, true, StubSpawnReasonEventOnly.class, "create2Event");
        HostWorldActions act26Ev = new HostWorldActions(HostAbi.MC_26_1_2, sym26Ev, loader(), null);
        final StubEntityType type26Ev = new StubEntityType(78);
        checkEq(78, act26Ev.executeEntitySpawn(srv26, new EntitySpawnCommand(2, 0, 1, 70, 2, 0),
                new EntityTypeResolver() {
                    @Override
                    public Object resolveEntityType(int defId) {
                        return type26Ev;
                    }
                }), "26.1.2 EVENT fallback spawn succeeds");
        checkEq(StubSpawnReasonEventOnly.EVENT, type26Ev.lastReason, "26.1.2 passed EntitySpawnReason.EVENT");

        SymbolTable sym26NoReason = buildSym26WithWorldOps(true, true, StubSpawnReasonOther.class, "create2Other");
        HostWorldActions act26NoReason = new HostWorldActions(HostAbi.MC_26_1_2, sym26NoReason, loader(), null);
        checkEq(-1, act26NoReason.executeEntitySpawn(srv26, new EntitySpawnCommand(2, 0, 1, 70, 2, 0),
                new EntityTypeResolver() {
                    @Override
                    public Object resolveEntityType(int defId) {
                        return type26Ev;
                    }
                }), "26.1.2 fails closed when neither COMMAND nor EVENT exists");

        // 6. 1.7.10 despawn (setDead) + sync (posX/Y/Z, yaw/pitch, motionX/Y/Z) + spawn fail-closed.
        SymbolTable sym17 = buildSym17WithEntityOps();
        Stub17Server srv17 = new Stub17Server();
        Stub17WorldServer w17 = new Stub17WorldServer(0);
        Stub17Entity e17 = new Stub17Entity();
        e17.entityId = 31;
        w17.byId.put(Integer.valueOf(31), e17);
        srv17.worlds.put(Integer.valueOf(0), w17);
        HostWorldActions act17 = new HostWorldActions(HostAbi.MC_1_7_10, sym17, loader(), null);
        checkEq(-1, act17.executeEntitySpawn(srv17, new EntitySpawnCommand(1, 0, 0, 64, 0, 0), resolver),
                "1.7.10 spawn fails closed");
        check(act17.executeEntitySync(srv17, EntitySyncCommand.decode(
                EntitySyncCommand.encode(31, HostWorldActions.ENTITY_SYNC_SUPPORTED_MASK,
                        3.0, 60.0, -4.0, 0.5f, -0.25f, 0.75f, 60.0f, 15.0f))),
                "1.7.10 sync succeeds");
        checkNear(3.0, e17.posX, 1e-9, "1.7.10 posX");
        checkNear(60.0, e17.posY, 1e-9, "1.7.10 posY");
        checkNear(-4.0, e17.posZ, 1e-9, "1.7.10 posZ");
        checkNear(0.5, e17.motionX, 1e-6, "1.7.10 motionX");
        checkNear(60.0, e17.yaw, 1e-6, "1.7.10 yaw");
        check(act17.executeEntityDespawn(srv17, EntityDespawnCommand.of(31L)), "1.7.10 despawn succeeds");
        check(e17.dead, "1.7.10 setDead called");

        // 7. Missing entity symbols fail-closed.
        SymbolTable sym21Bare = buildSym21(true, true, true, true);
        HostWorldActions actBare = new HostWorldActions(HostAbi.MC_1_21_1, sym21Bare, loader(), null);
        checkEq(-1, actBare.executeEntitySpawn(srv21, new EntitySpawnCommand(10, 0, 0, 64, 0, 0), resolver),
                "missing EntityType.create fails closed");
        check(!actBare.executeEntityDespawn(srv21, EntityDespawnCommand.of(7L)),
                "missing getEntity/discard fails closed");
        check(!actBare.executeEntitySync(srv21, new EntitySyncCommand(7, HostWorldActions.ENTITY_SYNC_DIRTY_VEL,
                0, 0, 0, 1, 0, 0, 0, 0)), "missing getEntity fails closed on sync");

        // 8. VirtualMachineError propagation across spawn, despawn, and sync.
        boolean vme;
        vme = false;
        try {
            act21.executeEntitySpawn(srv21, new EntitySpawnCommand(10, 0, 0, 64, 0, 0),
                    new EntityTypeResolver() {
                        @Override
                        public Object resolveEntityType(int defId) {
                            throw new OutOfMemoryError("sim resolver oom");
                        }
                    });
        } catch (OutOfMemoryError e) {
            vme = true;
        }
        check(vme, "spawn propagates resolver VirtualMachineError");

        zombieType.throwOnCreate = new OutOfMemoryError("sim create oom");
        vme = false;
        try {
            act21.executeEntitySpawn(srv21, new EntitySpawnCommand(10, 0, 0, 64, 0, 0), resolver);
        } catch (OutOfMemoryError e) {
            vme = true;
        }
        zombieType.throwOnCreate = null;
        check(vme, "spawn propagates create VirtualMachineError");

        ow21.errorOnAddEntity = new OutOfMemoryError("sim add oom");
        vme = false;
        try {
            act21.executeEntitySpawn(srv21, new EntitySpawnCommand(10, 0, 0, 64, 0, 0), resolver);
        } catch (OutOfMemoryError e) {
            vme = true;
        }
        ow21.errorOnAddEntity = null;
        check(vme, "spawn propagates addFreshEntity VirtualMachineError");

        bystander.throwOnDiscard = new OutOfMemoryError("sim discard oom");
        vme = false;
        try {
            act21.executeEntityDespawn(srv21, EntityDespawnCommand.of(7L));
        } catch (OutOfMemoryError e) {
            vme = true;
        }
        bystander.throwOnDiscard = null;
        check(vme, "despawn propagates discard VirtualMachineError");

        bystander.throwOnVel = new OutOfMemoryError("sim vel oom");
        vme = false;
        try {
            act21.executeEntitySync(srv21, new EntitySyncCommand(7, HostWorldActions.ENTITY_SYNC_DIRTY_VEL,
                    0, 0, 0, 1, 0, 0, 0, 0));
        } catch (OutOfMemoryError e) {
            vme = true;
        }
        bystander.throwOnVel = null;
        check(vme, "sync propagates setDeltaMovement VirtualMachineError");

        ow21.errorOnGetEntity = new OutOfMemoryError("sim getEntity oom");
        vme = false;
        try {
            act21.executeEntitySync(srv21, new EntitySyncCommand(7, 0, 0, 0, 0, 0, 0, 0, 0, 0));
        } catch (OutOfMemoryError e) {
            vme = true;
        }
        ow21.errorOnGetEntity = null;
        check(vme, "sync propagates getEntity VirtualMachineError");
    }

    private static SymbolTable buildSym21WithWorldOps(
            boolean includeChunkForce, boolean includeEntityOps, boolean includeSetPos) throws IOException {
        MapBuilder b = new MapBuilder(HostAbi.MC_1_21_1);
        b.cls("net/minecraft/server/MinecraftServer", StubModServer.class);
        b.cls("net/minecraft/server/level/ServerLevel", StubModServerLevel.class);
        b.cls("net/minecraft/world/level/Level", StubModLevel.class);
        b.cls("net/minecraft/resources/ResourceKey", StubModResKey.class);
        b.cls("net/minecraft/resources/ResourceLocation", StubModLoc.class);
        b.cls("net/minecraft/world/entity/Entity", StubModEntity.class);
        b.cls("net/minecraft/world/entity/EntityType", StubEntityType.class);
        b.mtd("net/minecraft/server/MinecraftServer", "overworld", "()Lnet/minecraft/server/level/ServerLevel;", "getOw");
        b.mtd("net/minecraft/server/MinecraftServer", "getLevel",
                "(Lnet/minecraft/resources/ResourceKey;)Lnet/minecraft/server/level/ServerLevel;", "levelFor");
        b.mtd("net/minecraft/server/MinecraftServer", "getAllLevels", "()Ljava/lang/Iterable;", "levels");
        b.mtd("net/minecraft/world/level/Level", "dimension", "()Lnet/minecraft/resources/ResourceKey;", "dim");
        b.mtd("net/minecraft/resources/ResourceKey", "location", "()Lnet/minecraft/resources/ResourceLocation;", "getLoc");
        b.fld("net/minecraft/world/level/Level", "OVERWORLD", "OW", StubModResKey.class);
        b.fld("net/minecraft/world/level/Level", "NETHER", "NETHER", StubModResKey.class);
        b.fld("net/minecraft/world/level/Level", "END", "END", StubModResKey.class);
        if (includeChunkForce) {
            b.mtd("net/minecraft/server/level/ServerLevel", "setChunkForced", "(IIZ)Z", "forceChunk");
        }
        if (includeEntityOps) {
            b.mtd("net/minecraft/world/entity/EntityType", "create",
                    "(Lnet/minecraft/world/level/Level;)Lnet/minecraft/world/entity/Entity;", "create1");
            b.mtd("net/minecraft/server/level/ServerLevel", "addFreshEntity",
                    "(Lnet/minecraft/world/entity/Entity;)Z", "addEntity");
            b.mtd("net/minecraft/server/level/ServerLevel", "getEntity",
                    "(I)Lnet/minecraft/world/entity/Entity;", "entityById");
            b.mtd("net/minecraft/world/entity/Entity", "getId", "()I", "entityId");
            b.mtd("net/minecraft/world/entity/Entity", "moveTo", "(DDDFF)V", "moveToStub");
            if (includeSetPos) {
                b.mtd("net/minecraft/world/entity/Entity", "setPos", "(DDD)V", "setPosStub");
            }
            b.mtd("net/minecraft/world/entity/Entity", "getYRot", "()F", "getYRotStub");
            b.mtd("net/minecraft/world/entity/Entity", "getXRot", "()F", "getXRotStub");
            b.mtd("net/minecraft/world/entity/Entity", "setYRot", "(F)V", "setYRotStub");
            b.mtd("net/minecraft/world/entity/Entity", "setXRot", "(F)V", "setXRotStub");
            b.mtd("net/minecraft/world/entity/Entity", "setYHeadRot", "(F)V", "setHeadYaw");
            b.mtd("net/minecraft/world/entity/Entity", "setDeltaMovement", "(DDD)V", "setVel");
            b.mtd("net/minecraft/world/entity/Entity", "discard", "()V", "discardStub");
        }
        return b.build();
    }

    private static SymbolTable buildSym26WithWorldOps(
            boolean includeChunkForce, boolean includeEntityOps, Class<?> reasonCls, String create2Name)
            throws IOException {
        MapBuilder b = new MapBuilder(HostAbi.MC_26_1_2);
        b.cls("net/minecraft/server/MinecraftServer", StubModServer.class);
        b.cls("net/minecraft/server/level/ServerLevel", StubModServerLevel.class);
        b.cls("net/minecraft/world/level/Level", StubModLevel.class);
        b.cls("net/minecraft/resources/ResourceKey", StubModResKey.class);
        b.cls("net/minecraft/resources/Identifier", StubModLoc.class);
        b.cls("net/minecraft/world/entity/Entity", StubModEntity.class);
        b.cls("net/minecraft/world/entity/EntityType", StubEntityType.class);
        b.cls("net/minecraft/world/entity/EntitySpawnReason", reasonCls);
        b.mtd("net/minecraft/server/MinecraftServer", "overworld", "()Lnet/minecraft/server/level/ServerLevel;", "getOw");
        b.mtd("net/minecraft/server/MinecraftServer", "getLevel",
                "(Lnet/minecraft/resources/ResourceKey;)Lnet/minecraft/server/level/ServerLevel;", "levelFor");
        b.mtd("net/minecraft/server/MinecraftServer", "getAllLevels", "()Ljava/lang/Iterable;", "levels");
        b.mtd("net/minecraft/world/level/Level", "dimension", "()Lnet/minecraft/resources/ResourceKey;", "dim");
        b.mtd("net/minecraft/resources/ResourceKey", "identifier", "()Lnet/minecraft/resources/Identifier;", "getLoc");
        b.fld("net/minecraft/world/level/Level", "OVERWORLD", "OW", StubModResKey.class);
        b.fld("net/minecraft/world/level/Level", "NETHER", "NETHER", StubModResKey.class);
        b.fld("net/minecraft/world/level/Level", "END", "END", StubModResKey.class);
        if (includeChunkForce) {
            b.mtd("net/minecraft/server/level/ServerLevel", "setChunkForced", "(IIZ)Z", "forceChunk");
        }
        if (includeEntityOps) {
            b.mtd("net/minecraft/world/entity/EntityType", "create",
                    "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/EntitySpawnReason;)Lnet/minecraft/world/entity/Entity;",
                    create2Name);
            b.mtd("net/minecraft/server/level/ServerLevel", "addFreshEntity",
                    "(Lnet/minecraft/world/entity/Entity;)Z", "addEntity");
            b.mtd("net/minecraft/server/level/ServerLevel", "getEntity",
                    "(I)Lnet/minecraft/world/entity/Entity;", "entityById");
            b.mtd("net/minecraft/world/entity/Entity", "getId", "()I", "entityId");
            b.mtd("net/minecraft/world/entity/Entity", "snapTo", "(DDDFF)V", "snapToStub");
            b.mtd("net/minecraft/world/entity/Entity", "getYRot", "()F", "getYRotStub");
            b.mtd("net/minecraft/world/entity/Entity", "getXRot", "()F", "getXRotStub");
            b.mtd("net/minecraft/world/entity/Entity", "setYRot", "(F)V", "setYRotStub");
            b.mtd("net/minecraft/world/entity/Entity", "setXRot", "(F)V", "setXRotStub");
            b.mtd("net/minecraft/world/entity/Entity", "setYHeadRot", "(F)V", "setHeadYaw");
            b.mtd("net/minecraft/world/entity/Entity", "setDeltaMovement", "(DDD)V", "setVel");
            b.mtd("net/minecraft/world/entity/Entity", "discard", "()V", "discardStub");
        }
        return b.build();
    }

    private static SymbolTable buildSym17WithEntityOps() throws IOException {
        MapBuilder b = new MapBuilder(HostAbi.MC_1_7_10);
        b.cls("net/minecraft/server/MinecraftServer", Stub17Server.class);
        b.cls("net/minecraft/world/World", Stub17World.class);
        b.cls("net/minecraft/world/WorldServer", Stub17WorldServer.class);
        b.cls("net/minecraft/world/WorldProvider", Stub17Provider.class);
        b.cls("net/minecraft/entity/Entity", Stub17Entity.class);
        b.mtd("net/minecraft/server/MinecraftServer", "worldServerForDimension",
                "(I)Lnet/minecraft/world/WorldServer;", "worldFor");
        b.fld("net/minecraft/world/World", "provider", "provider", Stub17Provider.class);
        b.fldRaw("net/minecraft/world/WorldProvider", "dimensionId", "dimId", "I");
        b.mtd("net/minecraft/world/World", "getEntityByID", "(I)Lnet/minecraft/entity/Entity;", "entityById");
        b.mtd("net/minecraft/entity/Entity", "getEntityId", "()I", "getEid");
        b.mtd("net/minecraft/entity/Entity", "setDead", "()V", "setDeadStub");
        b.fldRaw("net/minecraft/entity/Entity", "posX", "posX", "D");
        b.fldRaw("net/minecraft/entity/Entity", "posY", "posY", "D");
        b.fldRaw("net/minecraft/entity/Entity", "posZ", "posZ", "D");
        b.fldRaw("net/minecraft/entity/Entity", "motionX", "motionX", "D");
        b.fldRaw("net/minecraft/entity/Entity", "motionY", "motionY", "D");
        b.fldRaw("net/minecraft/entity/Entity", "motionZ", "motionZ", "D");
        b.fldRaw("net/minecraft/entity/Entity", "rotationYaw", "yaw", "F");
        b.fldRaw("net/minecraft/entity/Entity", "rotationPitch", "pitch", "F");
        return b.build();
    }

    // =========================================================================
    // Synthetic MVMAP builders (100% SymbolTable-driven)
    // =========================================================================

    private static ClassLoader loader() {
        return HostWorldActionsTest.class.getClassLoader();
    }

    private static String in(Class<?> c) {
        return c.getName().replace('.', '/');
    }

    private static SymbolTable buildSym21(
            boolean includeTp6, boolean includeConnTp, boolean includeAbsMove, boolean includeApplyPatch)
            throws IOException {
        return buildSym21(includeTp6, includeConnTp, includeAbsMove, includeApplyPatch, false);
    }

    private static SymbolTable buildSym21(
            boolean includeTp6,
            boolean includeConnTp,
            boolean includeAbsMove,
            boolean includeApplyPatch,
            boolean includeChunkSource)
            throws IOException {
        MapBuilder b = new MapBuilder(HostAbi.MC_1_21_1);
        if (includeChunkSource) {
            b.cls("net/minecraft/world/level/LevelAccessor", StubModLevel.class);
            b.cls("net/minecraft/world/level/chunk/ChunkSource", StubModLevel.class);
            b.cls("net/minecraft/world/level/chunk/LevelChunk", StubModChunk.class);
            b.mtd("net/minecraft/world/level/LevelAccessor", "getChunkSource",
                    "()Lnet/minecraft/world/level/chunk/ChunkSource;", "chunkSource");
            b.mtd("net/minecraft/world/level/chunk/ChunkSource", "getChunkNow",
                    "(II)Lnet/minecraft/world/level/chunk/LevelChunk;", "chunkNow");
        }
        b.cls("net/minecraft/client/Minecraft", Stub21Minecraft.class);
        b.cls("com/mojang/blaze3d/platform/Window", Stub21Window.class);
        b.cls("net/minecraft/client/MouseHandler", StubModMouseHandler.class);
        b.cls("net/minecraft/server/MinecraftServer", StubModServer.class);
        b.cls("net/minecraft/server/level/ServerLevel", StubModServerLevel.class);
        b.cls("net/minecraft/world/level/Level", StubModLevel.class);
        b.cls("net/minecraft/server/players/PlayerList", StubModPlayerList.class);
        b.cls("net/minecraft/server/level/ServerPlayer", StubModPlayer.class);
        b.cls("net/minecraft/server/network/ServerGamePacketListenerImpl", StubModConn.class);
        b.cls("net/minecraft/world/entity/Entity", StubModEntity.class);
        b.cls("net/minecraft/world/entity/item/ItemEntity", StubModItemEntity.class);
        b.cls("net/minecraft/world/item/ItemStack", StubModStack.class);
        b.cls("net/minecraft/world/item/Item", StubModItem.class);
        b.cls("net/minecraft/world/level/ItemLike", StubModItemLike.class);
        b.cls("net/minecraft/core/component/DataComponentPatch", StubModPatch.class);
        b.cls("net/minecraft/core/registries/BuiltInRegistries", StubModBuiltIn.class);
        b.cls("net/minecraft/core/Registry", StubModRegistry.class);
        b.cls("net/minecraft/resources/ResourceKey", StubModResKey.class);
        b.cls("net/minecraft/resources/ResourceLocation", StubModLoc.class);

        b.mtd("net/minecraft/client/Minecraft", "getWindow", "()Lcom/mojang/blaze3d/platform/Window;", "getWin");
        b.fld("net/minecraft/client/Minecraft", "mouseHandler", "mouseHandler", StubModMouseHandler.class);
        b.mtd("com/mojang/blaze3d/platform/Window", "getWindow", "()J", "winHandle");
        b.mtd("com/mojang/blaze3d/platform/Window", "getGuiScale", "()D", "scale");
        b.mtd("com/mojang/blaze3d/platform/Window", "getWidth", "()I", "width");
        b.mtd("com/mojang/blaze3d/platform/Window", "getHeight", "()I", "height");
        b.mtd("com/mojang/blaze3d/platform/Window", "getScreenWidth", "()I", "screenW");
        b.mtd("com/mojang/blaze3d/platform/Window", "getScreenHeight", "()I", "screenH");
        b.mtd("net/minecraft/client/MouseHandler", "onMove", "(JDD)V", "onMove");
        b.mtd("net/minecraft/client/MouseHandler", "onPress", "(JIII)V", "onPress");

        b.mtd("net/minecraft/server/MinecraftServer", "overworld", "()Lnet/minecraft/server/level/ServerLevel;", "getOw");
        b.mtd("net/minecraft/server/MinecraftServer", "getLevel",
                "(Lnet/minecraft/resources/ResourceKey;)Lnet/minecraft/server/level/ServerLevel;", "levelFor");
        b.mtd("net/minecraft/server/MinecraftServer", "getAllLevels", "()Ljava/lang/Iterable;", "levels");
        b.mtd("net/minecraft/server/MinecraftServer", "getPlayerList",
                "()Lnet/minecraft/server/players/PlayerList;", "listPlayers");
        b.mtd("net/minecraft/server/players/PlayerList", "getPlayers", "()Ljava/util/List;", "allPlayers");
        b.mtd("net/minecraft/world/level/Level", "dimension", "()Lnet/minecraft/resources/ResourceKey;", "dim");
        b.mtd("net/minecraft/resources/ResourceKey", "location", "()Lnet/minecraft/resources/ResourceLocation;", "getLoc");
        b.fld("net/minecraft/world/level/Level", "OVERWORLD", "OW", StubModResKey.class);
        b.fld("net/minecraft/world/level/Level", "NETHER", "NETHER", StubModResKey.class);
        b.fld("net/minecraft/world/level/Level", "END", "END", StubModResKey.class);
        b.mtd("net/minecraft/world/entity/Entity", "getId", "()I", "entityId");
        b.mtd("net/minecraft/world/entity/Entity", "level", "()Lnet/minecraft/world/level/Level;", "curLevel");
        b.mtd("net/minecraft/world/entity/Entity", "setDeltaMovement", "(DDD)V", "setVel");
        b.mtd("net/minecraft/world/entity/Entity", "setYHeadRot", "(F)V", "setHeadYaw");
        if (includeAbsMove) {
            b.mtd("net/minecraft/world/entity/Entity", "absMoveTo", "(DDDFF)V", "moveAbs");
        }
        b.fld("net/minecraft/server/level/ServerPlayer", "connection", "conn", StubModConn.class);
        if (includeConnTp) {
            b.mtd("net/minecraft/server/network/ServerGamePacketListenerImpl", "teleport", "(DDDFF)V", "sendTp");
        }
        if (includeTp6) {
            b.mtd("net/minecraft/server/level/ServerPlayer", "teleportTo",
                    "(Lnet/minecraft/server/level/ServerLevel;DDDFF)V", "tp6");
        }
        b.mtd("net/minecraft/world/entity/item/ItemEntity", "setDefaultPickUpDelay", "()V", "defaultDelay");
        b.mtd("net/minecraft/server/level/ServerLevel", "addFreshEntity",
                "(Lnet/minecraft/world/entity/Entity;)Z", "addEntity");
        b.mtd("net/minecraft/world/item/ItemStack", "getMaxStackSize", "()I", "maxStackVal");
        b.mtd("net/minecraft/world/item/ItemStack", "setCount", "(I)V", "setStackCount");
        if (includeApplyPatch) {
            b.mtd("net/minecraft/world/item/ItemStack", "applyComponentsAndValidate",
                    "(Lnet/minecraft/core/component/DataComponentPatch;)V", "applyPatch");
        }
        b.mtd("net/minecraft/core/component/DataComponentPatch", "isEmpty", "()Z", "isEmpty");
        b.fld("net/minecraft/core/registries/BuiltInRegistries", "ITEM", "ITEMS", StubModRegistry.class);
        b.mtd("net/minecraft/core/Registry", "getKey",
                "(Ljava/lang/Object;)Lnet/minecraft/resources/ResourceLocation;", "keyOf");
        return b.build();
    }

    private static SymbolTable buildSym26(boolean includeTp8) throws IOException {
        MapBuilder b = new MapBuilder(HostAbi.MC_26_1_2);
        b.cls("net/minecraft/client/Minecraft", Stub26Minecraft.class);
        b.cls("com/mojang/blaze3d/platform/Window", Stub26Window.class);
        b.cls("net/minecraft/client/MouseHandler", StubModMouseHandler.class);
        b.cls("net/minecraft/client/input/MouseButtonInfo", Stub26BtnInfo.class);
        b.cls("net/minecraft/server/MinecraftServer", StubModServer.class);
        b.cls("net/minecraft/server/level/ServerLevel", StubModServerLevel.class);
        b.cls("net/minecraft/world/level/Level", StubModLevel.class);
        b.cls("net/minecraft/server/players/PlayerList", StubModPlayerList.class);
        b.cls("net/minecraft/server/level/ServerPlayer", StubModPlayer.class);
        b.cls("net/minecraft/server/network/ServerGamePacketListenerImpl", StubModConn.class);
        b.cls("net/minecraft/world/entity/Entity", StubModEntity.class);
        b.cls("net/minecraft/world/entity/item/ItemEntity", StubModItemEntity.class);
        b.cls("net/minecraft/world/item/ItemStack", StubModStack.class);
        b.cls("net/minecraft/world/item/Item", StubModItem.class);
        b.cls("net/minecraft/world/level/ItemLike", StubModItemLike.class);
        b.cls("net/minecraft/core/component/DataComponentPatch", StubModPatch.class);
        b.cls("net/minecraft/core/registries/BuiltInRegistries", StubModBuiltIn.class);
        b.cls("net/minecraft/core/Registry", StubModRegistry.class);
        b.cls("net/minecraft/resources/ResourceKey", StubModResKey.class);
        b.cls("net/minecraft/resources/Identifier", StubModLoc.class);

        b.mtd("net/minecraft/server/MinecraftServer", "overworld", "()Lnet/minecraft/server/level/ServerLevel;", "getOw");
        b.mtd("net/minecraft/server/MinecraftServer", "getLevel",
                "(Lnet/minecraft/resources/ResourceKey;)Lnet/minecraft/server/level/ServerLevel;", "levelFor");
        b.mtd("net/minecraft/server/MinecraftServer", "getAllLevels", "()Ljava/lang/Iterable;", "levels");
        b.mtd("net/minecraft/server/MinecraftServer", "getPlayerList",
                "()Lnet/minecraft/server/players/PlayerList;", "listPlayers");
        b.mtd("net/minecraft/server/players/PlayerList", "getPlayers", "()Ljava/util/List;", "allPlayers");
        b.mtd("net/minecraft/world/level/Level", "dimension", "()Lnet/minecraft/resources/ResourceKey;", "dim");
        b.mtd("net/minecraft/resources/ResourceKey", "identifier", "()Lnet/minecraft/resources/Identifier;", "getLoc");
        b.fld("net/minecraft/world/level/Level", "OVERWORLD", "OW", StubModResKey.class);
        b.fld("net/minecraft/world/level/Level", "NETHER", "NETHER", StubModResKey.class);
        b.fld("net/minecraft/world/level/Level", "END", "END", StubModResKey.class);
        b.mtd("net/minecraft/world/entity/Entity", "getId", "()I", "entityId");
        b.mtd("net/minecraft/world/entity/Entity", "level", "()Lnet/minecraft/world/level/Level;", "curLevel");
        if (includeTp8) {
            b.mtd("net/minecraft/server/level/ServerPlayer", "teleportTo",
                    "(Lnet/minecraft/server/level/ServerLevel;DDDLjava/util/Set;FFZ)Z", "tp8");
        }
        // Only map setPickUpDelay(I)V (not setDefaultPickUpDelay) to exercise fallback.
        b.mtd("net/minecraft/world/entity/item/ItemEntity", "setPickUpDelay", "(I)V", "delayTicks");
        b.mtd("net/minecraft/server/level/ServerLevel", "addFreshEntity",
                "(Lnet/minecraft/world/entity/Entity;)Z", "addEntity");
        b.mtd("net/minecraft/world/item/ItemStack", "getMaxStackSize", "()I", "maxStackVal");
        b.mtd("net/minecraft/world/item/ItemStack", "setCount", "(I)V", "setStackCount");
        return b.build();
    }

    private static SymbolTable buildSym17(boolean includeTransfer, boolean includeSetTag) throws IOException {
        return buildSym17(includeTransfer, includeSetTag, false);
    }

    private static SymbolTable buildSym17(
            boolean includeTransfer, boolean includeSetTag, boolean includeChunkExists) throws IOException {
        MapBuilder b = new MapBuilder(HostAbi.MC_1_7_10);
        if (includeChunkExists) {
            b.cls("net/minecraft/world/World", Stub17World.class);
            b.mtd("net/minecraft/world/World", "chunkExists", "(II)Z", "chunkExists");
        }
        b.cls("net/minecraft/client/Minecraft", Stub17Minecraft.class);
        b.cls("net/minecraft/client/gui/GuiScreen", Stub17GuiScreen.class);
        b.cls("net/minecraft/client/settings/GameSettings", Stub17Settings.class);
        b.cls("net/minecraft/server/MinecraftServer", Stub17Server.class);
        if (!includeChunkExists) {
            b.cls("net/minecraft/world/World", Stub17World.class);
        }
        b.cls("net/minecraft/world/WorldServer", Stub17WorldServer.class);
        b.cls("net/minecraft/world/WorldProvider", Stub17Provider.class);
        b.cls("net/minecraft/server/management/ServerConfigurationManager", Stub17CfgMgr.class);
        b.cls("net/minecraft/entity/player/EntityPlayerMP", Stub17Player.class);
        b.cls("net/minecraft/network/NetHandlerPlayServer", Stub17NetHandler.class);
        b.cls("net/minecraft/entity/Entity", Stub17Entity.class);
        b.cls("net/minecraft/entity/item/EntityItem", Stub17EntityItem.class);
        b.cls("net/minecraft/item/ItemStack", Stub17Stack.class);
        b.cls("net/minecraft/item/Item", Stub17Item.class);
        b.cls("net/minecraft/nbt/NBTTagCompound", Stub17Nbt.class);

        b.fld("net/minecraft/client/Minecraft", "currentScreen", "currentScreen", Stub17GuiScreen.class);
        b.fldRaw("net/minecraft/client/Minecraft", "displayWidth", "displayWidth", "I");
        b.fldRaw("net/minecraft/client/Minecraft", "displayHeight", "displayHeight", "I");
        b.fld("net/minecraft/client/Minecraft", "gameSettings", "gameSettings", Stub17Settings.class);
        b.fldRaw("net/minecraft/client/settings/GameSettings", "guiScale", "guiScale", "I");
        b.fldRaw("net/minecraft/client/gui/GuiScreen", "width", "width", "I");
        b.fldRaw("net/minecraft/client/gui/GuiScreen", "height", "height", "I");
        b.fldRaw("net/minecraft/client/gui/GuiScreen", "eventButton", "eventButton", "I");
        b.fldRaw("net/minecraft/client/gui/GuiScreen", "lastMouseEvent", "lastMouseEvent", "J");
        b.mtd("net/minecraft/client/gui/GuiScreen", "mouseClicked", "(III)V", "onClicked");
        b.mtd("net/minecraft/client/gui/GuiScreen", "mouseMovedOrUp", "(III)V", "onMovedOrUp");
        b.mtd("net/minecraft/client/gui/GuiScreen", "mouseClickMove", "(IIIJ)V", "onClickMove");

        b.mtd("net/minecraft/server/MinecraftServer", "worldServerForDimension",
                "(I)Lnet/minecraft/world/WorldServer;", "worldFor");
        b.mtd("net/minecraft/server/MinecraftServer", "getConfigurationManager",
                "()Lnet/minecraft/server/management/ServerConfigurationManager;", "cfgMgr");
        b.fld("net/minecraft/server/management/ServerConfigurationManager", "playerEntityList", "players", List.class);
        if (includeTransfer) {
            b.mtd("net/minecraft/server/management/ServerConfigurationManager", "transferPlayerToDimension",
                    "(Lnet/minecraft/entity/player/EntityPlayerMP;I)V", "transfer");
        }
        b.fld("net/minecraft/world/World", "provider", "provider", Stub17Provider.class);
        b.fldRaw("net/minecraft/world/WorldProvider", "dimensionId", "dimId", "I");
        b.mtd("net/minecraft/entity/Entity", "getEntityId", "()I", "getEid");
        b.fld("net/minecraft/entity/Entity", "worldObj", "worldObj", Stub17World.class);
        b.fldRaw("net/minecraft/entity/Entity", "motionX", "motionX", "D");
        b.fldRaw("net/minecraft/entity/Entity", "motionY", "motionY", "D");
        b.fldRaw("net/minecraft/entity/Entity", "motionZ", "motionZ", "D");
        b.fldRaw("net/minecraft/entity/Entity", "rotationYaw", "yaw", "F");
        b.fldRaw("net/minecraft/entity/Entity", "rotationPitch", "pitch", "F");
        b.fld("net/minecraft/entity/player/EntityPlayerMP", "playerNetServerHandler", "netHandler", Stub17NetHandler.class);
        b.mtd("net/minecraft/network/NetHandlerPlayServer", "setPlayerLocation", "(DDDFF)V", "setLoc");
        b.mtd("net/minecraft/entity/player/EntityPlayerMP", "setPositionAndUpdate", "(DDD)V", "setPosUpd");
        b.fldRaw("net/minecraft/entity/item/EntityItem", "delayBeforeCanPickup", "delay", "I");
        b.mtd("net/minecraft/world/World", "spawnEntityInWorld", "(Lnet/minecraft/entity/Entity;)Z", "spawnEnt");
        b.mtd("net/minecraft/item/ItemStack", "getMaxStackSize", "()I", "maxStack");
        b.fldRaw("net/minecraft/item/ItemStack", "stackSize", "stackSize", "I");
        if (includeSetTag) {
            b.mtd("net/minecraft/item/ItemStack", "setTagCompound",
                    "(Lnet/minecraft/nbt/NBTTagCompound;)V", "setTag");
        }
        return b.build();
    }

    private static final class MapBuilder {
        private final int mcCode;
        private final Map<String, String> classMap = new HashMap<String, String>();
        private final List<MvEntry> entries = new ArrayList<MvEntry>();

        MapBuilder(int mcCode) {
            this.mcCode = mcCode;
        }

        void cls(String mojang, Class<?> target) {
            String obf = in(target);
            classMap.put(mojang, obf);
            entries.add(new MvEntry("C\t" + mojang, obf, "", SymbolTable.KIND_CLASS));
        }

        void fld(String owner, String name, String obfName, Class<?> type) {
            fldRaw(owner, name, obfName, "L" + in(type) + ";");
        }

        void fldRaw(String owner, String name, String obfName, String obfDesc) {
            entries.add(new MvEntry("F\t" + owner + "\t" + name, obfName, obfDesc, SymbolTable.KIND_FIELD));
        }

        void mtd(String owner, String name, String mojangDesc, String obfName) {
            entries.add(new MvEntry("M\t" + owner + "\t" + name + "\t" + mojangDesc,
                    obfName, remapDesc(mojangDesc), SymbolTable.KIND_METHOD));
        }

        private String remapDesc(String desc) {
            StringBuilder sb = new StringBuilder();
            int i = 0;
            while (i < desc.length()) {
                char c = desc.charAt(i);
                if (c == 'L') {
                    int semi = desc.indexOf(';', i + 1);
                    String orig = desc.substring(i + 1, semi);
                    String mapped = classMap.get(orig);
                    sb.append('L').append(mapped != null ? mapped : orig).append(';');
                    i = semi + 1;
                } else {
                    sb.append(c);
                    i++;
                }
            }
            return sb.toString();
        }

        SymbolTable build() {
            return SymbolTable.parse(SyntheticMvmap.encode(mcCode, entries));
        }
    }

    private static void putLe64(byte[] d, int i, long v) {
        Xxh64.putLe32(d, i, (int) v);
        Xxh64.putLe32(d, i + 4, (int) (v >>> 32));
    }

    private static void check(boolean cond, String msg) {
        if (cond) {
            passed++;
        } else {
            failed++;
            System.err.println("FAIL: " + msg);
        }
    }

    private static void checkEq(long expected, long actual, String msg) {
        if (expected == actual) {
            passed++;
        } else {
            failed++;
            System.err.println("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
    }

    private static void checkEq(Object expected, Object actual, String msg) {
        if (expected == null ? actual == null : expected.equals(actual)) {
            passed++;
        } else {
            failed++;
            System.err.println("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
    }

    private static void checkNear(double expected, double actual, double eps, String msg) {
        if (Double.isFinite(actual) && Math.abs(expected - actual) <= eps) {
            passed++;
        } else {
            failed++;
            System.err.println("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
    }
}
