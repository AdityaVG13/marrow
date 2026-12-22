package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import com.marrow.hostcore.ComponentInternBridge.ComponentEntry;
import com.marrow.hostcore.InputDpiNormalizer.Viewport;
import com.marrow.hostcore.PlayerInvSync.MutableSlot;
import com.marrow.hostcore.PlayerInvSync.SlotReader;
import com.marrow.hostcore.PlayerInvSync.ValidatedCommand;
import com.marrow.hostcore.RenderFrameSync.CameraOverride;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInput;
import java.io.DataInputStream;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.IntSupplier;

/**
 * Pure Java 8 {@link SymbolTable}-driven {@link MethodHandle} adapter wiring unmodified vanilla
 * Minecraft 1.7.10 (LWJGL 2.9.4, compatibility OpenGL) into {@link HostCoreRuntime}.
 *
 * <p>Every Minecraft class, field, method, and constructor is resolved via {@link SymbolTable}
 * ({@code MVMAP} v1) using canonical Mojang/MCP names. Zero obfuscated names or third-party
 * mod-loader dependencies are referenced.
 */
public final class MinecraftAdapter17 implements
    MarrowBridge.Dispatcher,
    MarrowBridge.Hooks17,
    MarrowBridge.ErrorSink,
    HostCoreRuntime.ServerCommandListener,
    HostCoreRuntime.ClientCommandListener {

    /** Canonical `.clot` section index for {@code SECT_RECIPE_GRAPH} ({@code MRCP} v2). */
    public static final int SECT_RECIPE_GRAPH = 11;
    /** Little-endian magic {@code "MRC2"} ({@code 0x3243524D}) for {@code MRCP} v2 blobs. */
    public static final int MRCP_MAGIC = 0x3243524D;
    /** Wire version for {@code MRCP} v2 blobs. */
    public static final int MRCP_VERSION = 2;
    /** Fixed {@code MRCP} v2 header size in bytes. */
    public static final int MRCP_HEADER_BYTES = 128;
    /** Byte alignment required for non-empty {@code MRCP} v2 sub-tables and total length. */
    public static final int MRCP_ALIGN_BYTES = 64;
    /** Serialized stride of one {@code MRCP} v2 recipe record. */
    public static final int MRCP_RECIPE_STRIDE = 64;
    /** Serialized stride of one {@code MRCP} v2 ingredient record. */
    public static final int MRCP_INGREDIENT_STRIDE = 32;
    /** Serialized stride of one {@code MRCP} v2 output record. */
    public static final int MRCP_OUTPUT_STRIDE = 24;
    /** Serialized stride of one {@code MRCP} v2 shaped pattern record. */
    public static final int MRCP_PATTERN_STRIDE = 80;
    /** Sentinel {@code pattern_idx} when a recipe has no shaped pattern. */
    public static final int MRCP_NO_PATTERN = 0xFFFFFFFF;
    /** Header flag indicating a BLAKE3-256 digest at bytes {@code 96..127}. */
    public static final int MRCP_FLAG_BLAKE3 = 1;
    /** Ingredient flag indicating {@code key_or_tag} is a tag identifier. */
    public static final int MRCP_ING_FLAG_IS_TAG = 1;
    /** Wire recipe type for {@code minecraft:crafting_shaped}. */
    public static final int MRCP_TYPE_SHAPED = 0;
    /** Wire recipe type for {@code minecraft:crafting_shapeless}. */
    public static final int MRCP_TYPE_SHAPELESS = 1;
    /** Wire recipe type for {@code minecraft:smelting}. */
    public static final int MRCP_TYPE_SMELTING = 2;
    /** Offset of the 32-byte BLAKE3 digest in an {@code MRCP} v2 header. */
    public static final int MRCP_DIGEST_OFF = 96;

    /** Legacy 1.7.10 {@code MCNT} v1 block table index and stride. */
    private static final int MCNT_TBL_BLOCK = 0;
    private static final int MCNT_BLOCK_STRIDE = 48;
    private static final int MCNT_CONTENT_FLAG_SHAPES_V1 = 1 << 1;
    private static final int MSHP_MAGIC = 0x4D534850;
    private static final int BLK_FLAG_OPAQUE = 1 << 1;
    private static final int RENDER_LAYER_TRANSLUCENT = 2;

    /** 1.7.10 movement override flags ({@code HostAbi.HF_OUT_MOVE_FLAGS}). */
    public static final int MOVE_ALLOW_FLIGHT = 1 << 0;
    public static final int MOVE_FLYING = 1 << 1;
    public static final int MOVE_SET_THRUST = 1 << 2;
    public static final int MOVE_FORWARD = 1 << 4;
    public static final int MOVE_BACK = 1 << 5;
    public static final int MOVE_LEFT = 1 << 6;
    public static final int MOVE_RIGHT = 1 << 7;
    public static final int MOVE_JUMP = 1 << 8;
    public static final int MOVE_SNEAK = 1 << 9;
    public static final int MOVE_SPRINT = 1 << 10;
    public static final int MOVE_ATTACK = 1 << 11;
    public static final int MOVE_USE = 1 << 12;
    public static final int MOVE_SET_ANGLES = 1 << 13;

    private static final int FACE_NONE = 0xFF;
    private static final int INTERACT_FLAG_SNEAKING = 1 << 0;
    private static final int GL_MODELVIEW_MATRIX = 0x0BA6;
    private static final int GL_PROJECTION_MATRIX = 0x0BA7;
    private static final int MAX_RECIPE_STACK_COUNT = 64;

    // Canonical Mojang/MCP internal class names (100% resolved via SymbolTable).
    private static final String MC_MINECRAFT = Mc17PatchPlan.MC_MINECRAFT;
    private static final String MC_TIMER = "net/minecraft/util/Timer";
    private static final String MC_FRAMEBUFFER = "net/minecraft/client/shader/Framebuffer";
    private static final String MC_ENTITY_RENDERER = Mc17PatchPlan.MC_ENTITY_RENDERER;
    private static final String MC_GUI_SCREEN = Mc17PatchPlan.MC_GUI_SCREEN;
    private static final String MC_GAME_SETTINGS = "net/minecraft/client/settings/GameSettings";
    private static final String MC_KEY_BINDING = "net/minecraft/client/settings/KeyBinding";
    private static final String MC_BLOCK = Mc17PatchPlan.MC_BLOCK;
    private static final String MC_ITEM = Mc17PatchPlan.MC_ITEM;
    private static final String MC_ITEM_BLOCK = "net/minecraft/item/ItemBlock";
    private static final String MC_ITEM_STACK = "net/minecraft/item/ItemStack";
    private static final String MC_MATERIAL = "net/minecraft/block/material/Material";
    private static final String MC_CREATIVE_TABS = "net/minecraft/creativetab/CreativeTabs";
    private static final String MC_REGISTRY_NAMESPACED = "net/minecraft/util/RegistryNamespaced";
    private static final String MC_TEXTURE_MAP = "net/minecraft/client/renderer/texture/TextureMap";
    private static final String MC_ABSTRACT_TEXTURE = "net/minecraft/client/renderer/texture/AbstractTexture";
    private static final String MC_ITEXTURE_OBJECT = "net/minecraft/client/renderer/texture/ITextureObject";
    private static final String MC_DYNAMIC_TEXTURE = "net/minecraft/client/renderer/texture/DynamicTexture";
    private static final String MC_MINECRAFT_SERVER = Mc17PatchPlan.MC_MINECRAFT_SERVER;
    private static final String MC_WORLD = "net/minecraft/world/World";
    private static final String MC_WORLD_PROVIDER = "net/minecraft/world/WorldProvider";
    private static final String MC_WORLD_SERVER = "net/minecraft/world/WorldServer";
    private static final String MC_SAVE_HANDLER = "net/minecraft/world/storage/ISaveHandler";
    private static final String MC_CHUNK = Mc17PatchPlan.MC_CHUNK;
    private static final String MC_SCM = Mc17PatchPlan.MC_SERVER_CONFIG_MANAGER;
    private static final String MC_IIWM = Mc17PatchPlan.MC_ITEM_IN_WORLD_MANAGER;
    private static final String MC_GAME_TYPE = "net/minecraft/world/WorldSettings$GameType";
    private static final String MC_NET_HANDLER = Mc17PatchPlan.MC_NET_HANDLER_PLAY_SERVER;
    private static final String MC_ENTITY = "net/minecraft/entity/Entity";
    private static final String MC_ENTITY_LIVING = "net/minecraft/entity/EntityLivingBase";
    private static final String MC_ENTITY_PLAYER = "net/minecraft/entity/player/EntityPlayer";
    private static final String MC_ENTITY_PLAYER_MP = "net/minecraft/entity/player/EntityPlayerMP";
    private static final String MC_ENTITY_PLAYER_SP = "net/minecraft/client/entity/EntityPlayerSP";
    private static final String MC_ENTITY_CLIENT_PLAYER_MP = "net/minecraft/client/entity/EntityClientPlayerMP";
    private static final String MC_INVENTORY_PLAYER = "net/minecraft/entity/player/InventoryPlayer";
    private static final String MC_CAPABILITIES = "net/minecraft/entity/player/PlayerCapabilities";
    private static final String MC_FOOD_STATS = "net/minecraft/util/FoodStats";
    private static final String MC_CHAT_TEXT = "net/minecraft/util/ChatComponentText";
    private static final String MC_ICHAT = "net/minecraft/util/IChatComponent";
    private static final String MC_CMD_MANAGER = "net/minecraft/command/ICommandManager";
    private static final String MC_CMD_SENDER = "net/minecraft/command/ICommandSender";
    private static final String MC_NBT_COMPOUND = "net/minecraft/nbt/NBTTagCompound";
    private static final String MC_NBT_TOOLS = "net/minecraft/nbt/CompressedStreamTools";
    private static final String MC_NBT_TRACKER = "net/minecraft/nbt/NBTSizeTracker";
    private static final String MC_CRAFTING_MANAGER = "net/minecraft/item/crafting/CraftingManager";
    private static final String MC_FURNACE_RECIPES = "net/minecraft/item/crafting/FurnaceRecipes";
    private static final String MC_SHAPED_RECIPES = "net/minecraft/item/crafting/ShapedRecipes";
    private static final String MC_SHAPELESS_RECIPES = "net/minecraft/item/crafting/ShapelessRecipes";

    private static final String[] BOT_KEY_FIELDS = {
        "keyBindForward", "keyBindBack", "keyBindLeft", "keyBindRight",
        "keyBindJump", "keyBindSneak", "keyBindSprint", "keyBindAttack", "keyBindUseItem"
    };

    private static final int[] LWJGL2_TO_GLFW = buildLwjgl2ToGlfw();

    /** Pluggable LWJGL 2 input/display provider (defaults to MethodHandles on {@code org.lwjgl.*}). */
    public interface Lwjgl2Backend {
        boolean isDisplayCreated();
        float getPixelScaleFactor();
        void setDisplayLocation(int x, int y);
        boolean isMouseCreated();
        int getMouseX();
        int getMouseY();
        int getDWheel();
        boolean isMouseButtonDown(int button);
        boolean isMouseGrabbed();
        void setMouseGrabbed(boolean grabbed);
        boolean isKeyboardCreated();
        boolean isKeyDown(int lwjglKey);
        boolean getEventKeyState();
        int getEventKey();
        char getEventCharacter();
        long getEventNanoseconds();
    }

    /** Pluggable 1.7.10 {@code NBTTagCompound} serializer (defaults to {@code CompressedStreamTools}). */
    public interface NbtCodec17 {
        byte[] writeCompound(Object nbtCompound) throws IOException;
        Object readCompound(byte[] bytes) throws IOException;
    }

    /** Pluggable recipe sink receiving decoded {@code MRCP} v2 shaped, shapeless, and smelting recipes. */
    public interface RecipeRegistrar17 {
        boolean addShaped(int recipeId, int width, int height, long[] cellItemHashes, long outItemHash, int outCount);
        boolean addShapeless(int recipeId, long[] inputItemHashes, long outItemHash, int outCount);
        boolean addSmelting(int recipeId, long inputItemHash, long outItemHash, int outCount, float experience);
    }

    /** Immutable summary returned after registering recipes from an {@code MRCP} v2 blob. */
    public static final class RecipeLoadResult {
        public final int totalRecipes;
        public final int shapedRegistered;
        public final int shapelessRegistered;
        public final int smeltingRegistered;
        public final int skipped;

        public RecipeLoadResult(
            int totalRecipes,
            int shapedRegistered,
            int shapelessRegistered,
            int smeltingRegistered,
            int skipped
        ) {
            this.totalRecipes = totalRecipes;
            this.shapedRegistered = shapedRegistered;
            this.shapelessRegistered = shapelessRegistered;
            this.smeltingRegistered = smeltingRegistered;
            this.skipped = skipped;
        }

        public int totalRegistered() {
            return shapedRegistered + shapelessRegistered + smeltingRegistered;
        }
    }

    /** Decoded block definition from an {@code MCNT} v1 section. */
    public static final class BlockDef17 {
        public final int defId;
        public final long idHash;
        public final String id;
        public final float hardness;
        public final float blastRes;
        public final int lightLevel;
        public final int renderLayer;
        public final int flags;
        public final double[] shapeBox;

        public BlockDef17(
            int defId, long idHash, String id, float hardness, float blastRes,
            int lightLevel, int renderLayer, int flags, double[] shapeBox
        ) {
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

    /** Pluggable item-object-to-registry-ID resolver (used for unit tests or custom item registries). */
    public interface ItemIdLookup {
        String idOf(Object item);
    }

    private interface ServerTask {
        void run(Object server);
    }

    private static final class RegisteredBinding {
        final int defId;
        final String name;
        final int numericId;
        final Object obj;

        RegisteredBinding(int defId, String name, int numericId, Object obj) {
            this.defId = defId;
            this.name = name;
            this.numericId = numericId;
            this.obj = obj;
        }
    }

    private final HostCoreRuntime rt;
    private final SymbolTable symbols;
    private final HostDiagRing diag;
    private final SymHandles h;

    private final long[] prevKeys = new long[8];
    private final long[] curKeysScratch = new long[8];
    private final byte[] clientEventScratch = new byte[InputDpiNormalizer.EVENT_RECORD_BYTES];
    private final byte[] serverEventScratch = new byte[(int) HostAbi.EVENT_RECORD_BYTES];
    private final byte[] invSnapScratch = new byte[PlayerInvSync.PLAYER_INV_SNAPSHOT_BYTES];
    private final FloatBuffer mvGlBuf = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final FloatBuffer projGlBuf = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final float[] mvArr = new float[16];
    private final float[] projArr = new float[16];
    private final float[] invArr = new float[16];
    private final ConcurrentLinkedQueue<ServerTask> serverTasks = new ConcurrentLinkedQueue<ServerTask>();

    // Runtime registries & lookup caches.
    private final Map<Integer, RegisteredBinding> blockBindings = new ConcurrentHashMap<Integer, RegisteredBinding>();
    private final Map<Integer, RegisteredBinding> itemBindings = new ConcurrentHashMap<Integer, RegisteredBinding>();
    private final Map<Object, Integer> blockObjToDefId =
        Collections.synchronizedMap(new IdentityHashMap<Object, Integer>());
    private final Map<Long, Object> itemHashToObj = new ConcurrentHashMap<Long, Object>();
    private final Map<Object, String> itemObjToName =
        Collections.synchronizedMap(new IdentityHashMap<Object, String>());
    private final Map<Long, Object> trackedPlayers = new ConcurrentHashMap<Long, Object>();
    private final Set<Long> seenPlayerIdsScratch = new HashSet<Long>();
    private final Set<String> loggedDiagKeys = ConcurrentHashMap.newKeySet();

    private volatile Object mc;
    private volatile Object serverRef;
    private volatile ClassLoader loader;
    private volatile Lwjgl2Backend lwjgl;
    private volatile NbtCodec17 nbtCodecOverride;
    private volatile RecipeRegistrar17 recipeRegistrarOverride;
    private volatile ItemIdLookup itemIdLookupOverride;
    private volatile boolean installed;
    private volatile boolean blocksRegistered;
    private volatile boolean itemsRegistered;
    private volatile boolean itemRegistryIndexed;
    private volatile byte[] lastMrcpDigest;
    private volatile int activeScreenId;
    private volatile long localPlayerEntityId;
    private volatile OffHeapRegion localPlayerInvRegion;

    private Object cursorScreen;
    private Class<?> proxyBlockClass;
    private Class<?> proxyItemClass;
    private Class<?> proxyBlockItemClass;
    private Class<?> cursorScreenClass;

    private boolean handlesReady;
    private boolean splashDone;
    private boolean serverFlagSet;
    private boolean virtualInputActive;
    private boolean prevBotAtk;
    private boolean prevBotUse;
    private boolean camOverrideApplied;
    private Object camOverrideEntity;
    private double savedCamX;
    private double savedCamY;
    private double savedCamZ;
    private double savedPrevCamX;
    private double savedPrevCamY;
    private double savedPrevCamZ;
    private float savedCamYaw;
    private float savedCamPitch;
    private float savedPrevCamYaw;
    private float savedPrevCamPitch;

    private int prevButtons;
    private int readyFrames;
    private int lastFrameFog;
    private long lastFrameNs;
    private long lastWorldFrame;
    private long frameSeq;
    private long lastKeyEventNanos = Long.MIN_VALUE;
    private int lastKeyEventKey = -1;
    private char lastKeyEventChar;
    private boolean lastKeyEventState;
    private char pendingHighSurrogate;

    // Telemetry fields readable by diagnostics and unit tests.
    private volatile int explicitTerrainAtlasTexId = -1;
    private volatile int explicitLightmapTexId = -1;
    public volatile boolean quitRequested;
    public volatile int lastHotbarSlot = -1;
    public volatile int lastMoveFlags;
    public volatile int lastBotKeys;
    public volatile int lastClickedFace = -1;
    public volatile boolean lastInteractCancelled;
    public volatile int registeredBlockCount;
    public volatile int registeredItemCount;
    public volatile int blocksPlacedCount;
    public volatile int blockedUnboundPlacements;

    private final IntSupplier wheelSupplier = new IntSupplier() {
        @Override
        public int getAsInt() {
            Lwjgl2Backend in = lwjgl;
            return (in != null && in.isMouseCreated()) ? in.getDWheel() : 0;
        }
    };

    private final ReusableSlotReader slotReader = new ReusableSlotReader();
    private final ComponentInternBridge.StackSerializer<Object> stackSerializer =
        new ComponentInternBridge.StackSerializer<Object>() {
            @Override
            public byte[] encodeComponents(Object stack) {
                return encodeItemStackComponents(stack);
            }

            @Override
            public Object decodeStack(long itemHash, int count, int metaId, byte[] canonicalMcp1) {
                return decodeItemStack(itemHash, count, metaId, canonicalMcp1);
            }
        };

    private final WorldEventGate.DefIdResolver blockDefIdResolver = new WorldEventGate.DefIdResolver() {
        @Override
        public int resolveDefId(Object blockObj) {
            return lookupBlockDefId(blockObj);
        }
    };

    /** Creates a 1.7.10 adapter bound to {@code runtime} and its active {@link SymbolTable}. */
    public MinecraftAdapter17(HostCoreRuntime runtime) {
        this(runtime, Objects.requireNonNull(runtime, "runtime").symbolTable());
    }

    /** Creates a 1.7.10 adapter bound to {@code runtime} and an explicit {@link SymbolTable}. */
    public MinecraftAdapter17(HostCoreRuntime runtime, SymbolTable symbols) {
        this.rt = Objects.requireNonNull(runtime, "runtime");
        this.symbols = Objects.requireNonNull(symbols, "symbols");
        this.diag = runtime.diagnostics();
        this.h = new SymHandles(symbols, diag, loggedDiagKeys);
        this.nbtCodecOverride = null;
        this.recipeRegistrarOverride = null;
    }

    /** Returns the backing {@link HostCoreRuntime}. */
    public HostCoreRuntime runtime() {
        return rt;
    }

    /** Returns the active {@link SymbolTable}. */
    public SymbolTable symbols() {
        return symbols;
    }

    /** Returns the active {@link WorldIdMap17} owned by {@link HostCoreRuntime}. */
    public WorldIdMap17 worldIdMap() {
        return rt.worldIdMap17();
    }

    /** Returns the shared 1.7.10 {@link ComponentInternBridge.StackSerializer}. */
    public ComponentInternBridge.StackSerializer<Object> stackSerializer() {
        return stackSerializer;
    }

    /** Builds the resolved {@link Mc17PatchPlan} matching this runtime's mode and mappings. */
    public Mc17PatchPlan buildPatchPlan() {
        return Mc17PatchPlan.resolve(symbols, rt.isHeadless(), rt.isDedicatedServer(), diag);
    }

    /** Installs a custom {@link Lwjgl2Backend} (primarily for headless unit tests). */
    public void setLwjgl2Backend(Lwjgl2Backend backend) {
        this.lwjgl = backend;
    }

    /** Installs a custom {@link NbtCodec17} (defaults to {@code CompressedStreamTools} via {@link SymbolTable}). */
    public void setNbtCodec(NbtCodec17 codec) {
        this.nbtCodecOverride = codec;
    }

    /** Installs a custom {@link RecipeRegistrar17} (defaults to {@code CraftingManager}/{@code FurnaceRecipes}). */
    public void setRecipeRegistrar(RecipeRegistrar17 registrar) {
        this.recipeRegistrarOverride = registrar;
    }

    /** Installs a custom {@link ItemIdLookup} (defaults to {@code Item.itemRegistry} via {@link SymbolTable}). */
    public void setItemIdLookup(ItemIdLookup lookup) {
        this.itemIdLookupOverride = lookup;
    }

    /** Sets explicit {@code ClassLoader} for binding Minecraft classes before {@link #onInit} runs. */
    public void bindClassLoader(ClassLoader cl) {
        if (cl != null) {
            this.loader = cl;
            ensureHandles(cl);
        }
    }

    /** Overrides the reported terrain atlas and lightmap GL texture IDs (pass {@code -1} to clear override). */
    public void setExplicitTextureIds(int terrainAtlasTexId, int lightmapTexId) {
        this.explicitTerrainAtlasTexId = terrainAtlasTexId;
        this.explicitLightmapTexId = lightmapTexId;
    }

    /** Returns the currently active Marrow screen ID ({@code 0} when no Marrow screen is open). */
    public int activeScreenId() {
        return activeScreenId;
    }

    /** Sets the local player entity ID used to mirror the 42-slot inventory into {@code HF_PLAYER_INV_ADDR}. */
    public void setLocalPlayerEntityId(long entityId) {
        this.localPlayerEntityId = entityId;
    }

    /** Returns {@code true} if {@code OUT_CAMERA_OVERRIDE} is currently applied to the view entity. */
    public boolean isCameraOverrideApplied() {
        return camOverrideApplied;
    }

    /** Wires this adapter into {@link HostCoreRuntime} and the bootstrap {@link MarrowBridge}. */
    public synchronized void install() {
        rt.setBlockDefIdResolver(blockDefIdResolver);
        rt.setServerCommandListener(this);
        rt.setClientCommandListener(this);
        rt.installIntoBridge();
        MarrowBridge.errorSink = this;
        MarrowBridge.dispatcher = this;
        MarrowBridge.hooks17 = this;
        syncBridgeState();
        installed = true;
    }

    /** Detaches this adapter from {@link MarrowBridge} and {@link HostCoreRuntime}. */
    public synchronized void uninstall() {
        installed = false;
        restoreCameraOverrideIfActive();
        if (MarrowBridge.dispatcher == this) {
            MarrowBridge.dispatcher = null;
        }
        if (MarrowBridge.hooks17 == this) {
            MarrowBridge.hooks17 = null;
        }
        if (MarrowBridge.errorSink == this) {
            MarrowBridge.errorSink = null;
        }
        rt.setServerCommandListener(null);
        rt.setClientCommandListener(null);
        rt.uninstallFromBridge();
    }

    /** Returns {@code true} when this adapter is actively installed on {@link MarrowBridge}. */
    public boolean isInstalled() {
        return installed;
    }

    @Override
    public void onHookError(String hook, Throwable error) {
        diag.error("MC17_BRIDGE_" + (hook != null ? hook : "UNKNOWN"), String.valueOf(error));
    }

    @Override
    public int onHook(long hookBit) {
        if (hookBit == HostAbi.HOOK_INPUT) {
            sampleKeyboardEventChar();
            if ((rt.activeHooksMask() & HostAbi.HOOK_INPUT) == 0L) {
                return 0;
            }
        }
        return applyOut(rt.dispatchIfActive(hookBit));
    }

    @Override
    public void onInit(Object mcInst, int versionTag) {
        if (mcInst == null) {
            return;
        }
        this.mc = mcInst;
        ClassLoader cl = mcInst.getClass().getClassLoader();
        this.loader = cl;
        ensureHandles(cl);

        OffHeapRegion frame = rt.hostFrame();
        int flags = frame.getInt(HostAbi.HF_HOST_FLAGS)
            | (rt.isHeadless() ? HostAbi.HOST_FLAG_HEADLESS : 0)
            | (rt.isAgentEnabled() ? HostAbi.HOST_FLAG_AGENT : 0)
            | (isMacOs() ? HostAbi.HOST_FLAG_MACOS : 0);
        // 1.7.10 runs compatibility OpenGL; never set HOST_FLAG_CORE_GL.
        flags &= ~HostAbi.HOST_FLAG_CORE_GL;
        frame.putInt(HostAbi.HF_MC_VERSION_ID, HostAbi.MC_1_7_10);
        frame.putInt(HostAbi.HF_HOST_FLAGS, flags);

        if (rt.isAgentEnabled()) {
            disablePauseOnLostFocus();
        }
        extractTarget(mcInst, null);
        rt.flushInputToHostFrame();
        rt.flushRenderToHostFrame();

        // Explicit gl_loader = 0L: gl_dispatch.c resolves wgl/glX/dlsym directly on 1.7.10.
        if (rt.backend().isBound() && !rt.isInitialized()) {
            rt.init(0L);
        }
        syncBridgeState();
        lastFrameNs = System.nanoTime();
    }

    @Override
    public void onTick(Object mcInst, int versionTag) {
        if (mc == null && mcInst != null) {
            onInit(mcInst, versionTag);
        }
        if (rt.isAgentEnabled()) {
            disablePauseOnLostFocus();
        }
        if (!rt.isInitialized()) {
            return;
        }
        pollInput();
        rt.flushInputToHostFrame();
        int pending = consumeFrameOut();
        int out = pending | rt.onClientTick(mcInst, HostAbi.MC_1_7_10) | consumeFrameOut();
        applyOut(out);
        if (virtualInputActive && (out & HostAbi.OUT_MOVEMENT_OVERRIDE) == 0) {
            releaseVirtualInput();
        }
    }

    @Override
    public void onShutdown(Object mcInst) {
        restoreCameraOverrideIfActive();
        rt.shutdown();
    }

    @Override
    public void onResize(Object target, int width, int height) {
        int rawGuiScale = readRawGuiScale(mc);
        float pixelScale = readPixelScale();
        int dw = width > 0 ? width : readIntField(h.mcDisplayWidth, mc, 0);
        int dh = height > 0 ? height : readIntField(h.mcDisplayHeight, mc, 0);
        if (dw > 0 && dh > 0) {
            Viewport vp = rt.inputNormalizer().updateLwjgl2Viewport(dw, dh, pixelScale, rawGuiScale);
            rt.flushInputToHostFrame();
            rt.onResize(target, vp.fbWidth, vp.fbHeight);
            applyOut(rt.dispatchIfActive(HostAbi.HOOK_RESIZE));
        }
    }

    /**
     * Start-of-frame render hook.
     *
     * <p>Intentionally NEVER invokes {@code pollControl} so 1.7.10 cold HUD capture remains
     * deterministic (10/10) with {@code fboEnable:true}.
     */
    @Override
    public void onFrameBegin(Object mcInst) {
        if (mc == null && mcInst != null) {
            this.mc = mcInst;
            this.loader = mcInst.getClass().getClassLoader();
            ensureHandles(this.loader);
        }
        frameSeq++;
        long now = System.nanoTime();
        float dt = lastFrameNs == 0L ? 0.0f : (float) ((now - lastFrameNs) * 1e-9d);
        lastFrameNs = now;
        rt.hostFrame().putFloat(HostAbi.HF_DT_SEC, dt);

        float pt = readPartialTick();
        if (pt >= 0.0f) {
            rt.renderFrameSync().setPartialTick(pt);
        }
        extractTarget(mcInst != null ? mcInst : mc, null);
        // HostCoreRuntime.onFrameBegin resets the per-frame wheel latch, flushes input/render,
        // dispatches HOOK_FRAME_BEGIN, syncs client outputs, and drains client commands
        // without calling backend.pollControl.
        int out = rt.onFrameBegin(mcInst);
        applyOut(out);
    }

    @Override
    public void onFrameEnd(Object mcInst) {
        int out = rt.onFrameEnd(mcInst);
        applyOut(out);
    }

    @Override
    public void onWorldPre(Object entityRenderer, float partialTick) {
        if (!rt.isInitialized()) {
            return;
        }
        rt.renderFrameSync().setPartialTick(partialTick);
        rt.syncClientOutputs(0);
        extractTarget(mc, entityRenderer);
        extractWorld(partialTick);
        applyActiveCameraOverrideFromFrame();
        captureGlMatrices();
        rt.flushRenderToHostFrame();
        applyOut(rt.dispatchIfActive(HostAbi.HOOK_WORLD_GBUFFER));
    }

    @Override
    public void onWorldPost(Object target, Object mv, Object proj, int versionTag) {
        if (!rt.isInitialized()) {
            return;
        }
        float pt = readPartialTick();
        if (pt >= 0.0f) {
            rt.renderFrameSync().setPartialTick(pt);
        }
        rt.syncClientOutputs(0);
        extractTarget(mc, target);
        extractWorld(pt >= 0.0f ? pt : 0.0f);
        applyActiveCameraOverrideFromFrame();
        captureGlMatrices();
        rt.flushRenderToHostFrame();
        applyOut(rt.dispatchIfActive(HostAbi.HOOK_WORLD_RENDER_INSTANCED));
        int out = rt.onWorldPost(target, mv, proj, HostAbi.MC_1_7_10);
        applyOut(out);
    }

    @Override
    public void onFogColor(Object entityRenderer, int rgba) {
        if (entityRenderer == null || (rgba & 0xFF) == 0) {
            return;
        }
        ensureHandles(entityRenderer.getClass().getClassLoader());
        if (h.erFogRGet == null || h.erFogGGet == null || h.erFogBGet == null
            || h.erFogRSet == null || h.erFogGSet == null || h.erFogBSet == null) {
            return;
        }
        float r = MarrowBridge.blendFog(readFloatField(h.erFogRGet, entityRenderer, 0.0f), rgba, 24);
        float g = MarrowBridge.blendFog(readFloatField(h.erFogGGet, entityRenderer, 0.0f), rgba, 16);
        float b = MarrowBridge.blendFog(readFloatField(h.erFogBGet, entityRenderer, 0.0f), rgba, 8);
        writeFloatField(h.erFogRSet, entityRenderer, r);
        writeFloatField(h.erFogGSet, entityRenderer, g);
        writeFloatField(h.erFogBSet, entityRenderer, b);
        if (h.glClearColor != null) {
            try {
                h.glClearColor.invoke(r, g, b, 0.0f);
            } catch (Throwable t) {
                reportInvokeError("glClearColor", t);
            }
        }
    }

    @Override
    public void onScreenOverlay(Object screen, Object gfx, int mx, int my, float pt, int versionTag) {
        if (!rt.isInitialized()) {
            return;
        }
        rt.renderFrameSync().setPartialTick(pt);
        rt.hostFrame().putFloat(HostAbi.HF_PARTIAL_TICK, pt);
        Object scr = readObjField(h.mcCurrentScreen, mc);
        rt.hostFrame().putInt(HostAbi.HF_MC_SCREEN_OPEN, (scr != null && scr != cursorScreen) ? 1 : 0);
        sampleKeyboardEventChar();
    }

    @Override
    public void onHud(Object target, float partialTick, int versionTag) {
        if (!rt.isInitialized()) {
            return;
        }
        float actualPt = partialTick > 0.0f ? partialTick : readPartialTick();
        if (actualPt >= 0.0f) {
            rt.renderFrameSync().setPartialTick(actualPt);
        }
        extractTarget(mc, null);
        if (lastWorldFrame != frameSeq) {
            extractWorld(actualPt >= 0.0f ? actualPt : 0.0f);
        }
        pollInput();
        rt.flushInputToHostFrame();
        rt.flushRenderToHostFrame();
        checkSplashDone();
        int out = rt.onHud2d(target, actualPt >= 0.0f ? actualPt : 0.0f, HostAbi.MC_1_7_10);
        applyOut(out);
    }

    @Override
    public void onBeforeDisplayCreate() {
        if (!rt.isHeadless()) {
            return;
        }
        ClassLoader cl = loader != null ? loader : Thread.currentThread().getContextClassLoader();
        ensureHandles(cl);
        Lwjgl2Backend in = lwjgl;
        if (in != null) {
            in.setDisplayLocation(-10000, -10000);
        }
    }

    @Override
    public void onReloadResources(Object resourceManager, Object packList) {
        rt.beginResourceReload();
        try {
            ClassLoader cl = loader;
            if (cl == null && resourceManager != null) {
                cl = resourceManager.getClass().getClassLoader();
                loader = cl;
            }
            if (cl != null) {
                ensureHandles(cl);
            }
        } finally {
            rt.endResourceReload();
        }
    }

    /** Extracts physical-pixel viewport, FBO handles, FOV, and terrain/lightmap texture IDs. */
    public void extractTarget(Object mcInst, Object entityRendererHint) {
        Object inst = mcInst != null ? mcInst : mc;
        RenderFrameSync rfs = rt.renderFrameSync();
        int fboId = 0;
        int colorTex = 0;
        int depthTex = 0;
        boolean useDepth = false;
        int dw = 0;
        int dh = 0;

        if (inst != null) {
            ensureHandles(inst.getClass().getClassLoader());
            dw = readIntField(h.mcDisplayWidth, inst, 0);
            dh = readIntField(h.mcDisplayHeight, inst, 0);

            Object fbo = readObjField(h.mcFramebuffer, inst);
            if (fbo != null) {
                fboId = Math.max(0, readIntField(h.fboId, fbo, 0));
                colorTex = Math.max(0, readIntField(h.fboColor, fbo, 0));
                depthTex = Math.max(0, readIntField(h.fboDepth, fbo, 0));
                useDepth = readBoolField(h.fboUseDepth, fbo, false);
                if (dw <= 0 || dh <= 0) {
                    dw = readIntField(h.fboWidth, fbo, dw);
                    dh = readIntField(h.fboHeight, fbo, dh);
                }
            }

            if (dw > 0 && dh > 0) {
                // Physical-pixel DPI via InputDpiNormalizer (fixes ScaledResolution double-division HJ-14).
                int rawGuiScale = readRawGuiScale(inst);
                float pixelScale = readPixelScale();
                rt.inputNormalizer().updateLwjgl2Viewport(dw, dh, pixelScale, rawGuiScale);
            }

            Object opt = readObjField(h.mcGameSettings, inst);
            if (opt != null) {
                float fov = readFloatField(h.optFov, opt, 0.0f);
                if (Float.isFinite(fov) && fov > 0.0f) {
                    rfs.setFovDeg(fov);
                }
                int rd = readIntField(h.optRenderDistance, opt, 0);
                if (rd > 0) {
                    rfs.setDepthRange(
                        RenderFrameSync.DEFAULT_DEPTH_NEAR,
                        RenderFrameSync.computeDepthFarFromRenderDistance(rd));
                }
            }

            Object scr = readObjField(h.mcCurrentScreen, inst);
            rt.hostFrame().putInt(HostAbi.HF_MC_SCREEN_OPEN, (scr != null && scr != cursorScreen) ? 1 : 0);
        }

        int terrainTex = explicitTerrainAtlasTexId >= 0
            ? explicitTerrainAtlasTexId
            : readTerrainAtlasTexId(inst);
        Object er = entityRendererHint != null ? entityRendererHint : readObjField(h.mcEntityRenderer, inst);
        int lightmapTex = explicitLightmapTexId >= 0
            ? explicitLightmapTexId
            : readLightmapTexId(er);

        rfs.setTargets(fboId, terrainTex, lightmapTex);
        OffHeapRegion frame = rt.hostFrame();
        frame.putInt(HostAbi.HF_MAIN_FBO_ID, fboId);
        frame.putInt(HostAbi.HF_MAIN_COLOR_TEX, colorTex);
        frame.putInt(HostAbi.HF_MAIN_DEPTH_TEX, depthTex);
        frame.putInt(HostAbi.HF_DEPTH_IS_RBO, (useDepth && depthTex > 0) ? 1 : 0);
        frame.putInt(HostAbi.HF_TERRAIN_ATLAS_TEX, Math.max(0, terrainTex));
        frame.putInt(HostAbi.HF_LIGHTMAP_TEX_ID, Math.max(0, lightmapTex));
    }

    private int readTerrainAtlasTexId(Object mcInst) {
        if (mcInst == null) {
            return 0;
        }
        Object texMap = readObjField(h.mcTextureMapBlocks, mcInst);
        return readGlTextureId(texMap);
    }

    private int readLightmapTexId(Object entityRenderer) {
        if (entityRenderer == null) {
            return 0;
        }
        Object lmTex = readObjField(h.erLightmapTexture, entityRenderer);
        return readGlTextureId(lmTex);
    }

    private int readGlTextureId(Object texObj) {
        if (texObj == null) {
            return 0;
        }
        if (h.texGetGlId != null) {
            try {
                Object v = h.texGetGlId.invoke(texObj);
                if (v instanceof Number) {
                    return Math.max(0, ((Number) v).intValue());
                }
            } catch (Throwable t) {
                reportInvokeErrorOnce("texGetGlId", t);
            }
        }
        if (h.texGlIdField != null) {
            return Math.max(0, readIntField(h.texGlIdField, texObj, 0));
        }
        return 0;
    }

    private void extractWorld(float pt) {
        if (frameSeq != 0L && lastWorldFrame == frameSeq) {
            return;
        }
        Object inst = mc;
        if (inst == null) {
            return;
        }
        Object world = readObjField(h.mcTheWorld, inst);
        if (world == null) {
            return;
        }
        lastWorldFrame = frameSeq;

        OffHeapRegion frame = rt.hostFrame();
        RenderFrameSync rfs = rt.renderFrameSync();
        long worldTime = invokeLong0(h.worldGetTime, world, 0L);
        frame.putLong(HostAbi.HF_WORLD_TIME_TICKS, worldTime);
        frame.putFloat(HostAbi.HF_RAIN_STRENGTH, invokeFloat1(h.worldGetRain, world, pt, 0.0f));
        frame.putFloat(HostAbi.HF_THUNDER_STRENGTH, invokeFloat1(h.worldGetThunder, world, pt, 0.0f));
        frame.putInt(HostAbi.HF_DIMENSION_ID, readWorldDimId(world));

        Object view = readObjField(h.mcRenderViewEntity, inst);
        Object player = readObjField(h.mcThePlayer, inst);
        Object cam = view != null ? view : player;
        if (cam != null) {
            if (!rfs.isCameraOverrideActive()) {
                double px = lerp(readDoubleField(h.entPrevX, cam, 0.0d), readDoubleField(h.entPosX, cam, 0.0d), pt);
                double py = lerp(readDoubleField(h.entPrevY, cam, 0.0d), readDoubleField(h.entPosY, cam, 0.0d), pt);
                double pz = lerp(readDoubleField(h.entPrevZ, cam, 0.0d), readDoubleField(h.entPosZ, cam, 0.0d), pt);
                float yaw = lerpF(readFloatField(h.entPrevYaw, cam, 0.0f), readFloatField(h.entYaw, cam, 0.0f), pt);
                float pitch = lerpF(readFloatField(h.entPrevPitch, cam, 0.0f), readFloatField(h.entPitch, cam, 0.0f), pt);
                rfs.setCamera(px, py, pz, yaw, pitch);
                frame.putInt(HostAbi.HF_PLAYER_BLOCK_POS, (int) Math.floor(px));
                frame.putInt(HostAbi.HF_PLAYER_BLOCK_POS + 4L, (int) Math.floor(py));
                frame.putInt(HostAbi.HF_PLAYER_BLOCK_POS + 8L, (int) Math.floor(pz));
            }
            rfs.setEyeInWater(readEyeInWater(cam));
        }
        if (player != null) {
            long pid = readEntityId(player);
            if (pid != 0L) {
                this.localPlayerEntityId = pid;
            }
            frame.putLong(HostAbi.HF_LOCAL_PLAYER_ENTITY, pid);
            frame.putFloat(HostAbi.HF_PLAYER_HEALTH, invokeFloat0(h.livingGetHealth, player, 0.0f));
            Object fs = invokeObj0(h.playerGetFoodStats, player);
            if (fs != null) {
                frame.putFloat(HostAbi.HF_PLAYER_FOOD, (float) invokeInt0(h.foodGetLevel, fs, 0));
            }
            syncHeldItem(player, null);
        }
    }

    private int readEyeInWater(Object entity) {
        if (entity == null || h.entIsInsideMaterial == null) {
            return RenderFrameSync.EYE_IN_AIR;
        }
        try {
            if (h.matLava != null && Boolean.TRUE.equals(h.entIsInsideMaterial.invoke(entity, h.matLava))) {
                return RenderFrameSync.EYE_IN_LAVA;
            }
            if (h.matWater != null && Boolean.TRUE.equals(h.entIsInsideMaterial.invoke(entity, h.matWater))) {
                return RenderFrameSync.EYE_IN_WATER;
            }
        } catch (Throwable t) {
            reportInvokeErrorOnce("entIsInsideMaterial", t);
        }
        return RenderFrameSync.EYE_IN_AIR;
    }

    private void captureGlMatrices() {
        if (h.glGetFloat == null) {
            return;
        }
        try {
            mvGlBuf.clear();
            projGlBuf.clear();
            h.glGetFloat.invoke(GL_MODELVIEW_MATRIX, mvGlBuf);
            h.glGetFloat.invoke(GL_PROJECTION_MATRIX, projGlBuf);
            mvGlBuf.position(0);
            mvGlBuf.get(mvArr);
            projGlBuf.position(0);
            projGlBuf.get(projArr);
            RenderFrameSync rfs = rt.renderFrameSync();
            rfs.setModelView(mvArr);
            rfs.setProjection(projArr);
            OffHeapRegion frame = rt.hostFrame();
            writeMat(frame, mvArr, HostAbi.HF_GBUFFER_MV, HostAbi.HF_UBO);
            if (invert4x4(mvArr, invArr)) {
                writeMat(frame, invArr, HostAbi.HF_GBUFFER_MV_INV, HostAbi.HF_UBO + 64L);
            }
            writeMat(frame, projArr, HostAbi.HF_GBUFFER_PROJ, HostAbi.HF_UBO + 128L);
            if (invert4x4(projArr, invArr)) {
                writeMat(frame, invArr, HostAbi.HF_GBUFFER_PROJ_INV, HostAbi.HF_UBO + 192L);
            }
            int w = Math.max(1, rfs.getMainFboId() >= 0 ? rt.inputNormalizer().getCurrentViewport().fbWidth : 1);
            int hh = Math.max(1, rt.inputNormalizer().getCurrentViewport().fbHeight);
            frame.putFloat(HostAbi.HF_UBO + 544L, (float) w);
            frame.putFloat(HostAbi.HF_UBO + 548L, (float) hh);
            frame.putFloat(HostAbi.HF_UBO + 552L, 1.0f / (float) w);
            frame.putFloat(HostAbi.HF_UBO + 556L, 1.0f / (float) hh);
        } catch (Throwable t) {
            reportInvokeErrorOnce("glGetFloat", t);
        }
    }

    private static void writeMat(OffHeapRegion frame, float[] m, long hfOff, long uboOff) {
        for (int i = 0; i < 16; i++) {
            float v = m[i];
            frame.putFloat(hfOff + i * 4L, v);
            frame.putFloat(uboOff + i * 4L, v);
        }
    }

    /**
     * Polls LWJGL 2 mouse position, buttons, single-sample wheel delta, keyboard state, modifiers,
     * and active keyboard event character into {@link InputDpiNormalizer} and {@code clientEvent}.
     */
    public void pollInput() {
        Lwjgl2Backend in = lwjgl;
        if (in == null) {
            return;
        }
        InputDpiNormalizer norm = rt.inputNormalizer();
        boolean kbReady = in.isKeyboardCreated();
        if (kbReady) {
            boolean shift = in.isKeyDown(0x2A) || in.isKeyDown(0x36);
            boolean ctrl = in.isKeyDown(0x1D) || in.isKeyDown(0x9D);
            boolean alt = in.isKeyDown(0x38) || in.isKeyDown(0xB8);
            boolean meta = in.isKeyDown(0xDB) || in.isKeyDown(0xDC);
            norm.setKeyMods(shift, ctrl, alt, meta);
        }
        int mods = norm.getKeyModsMask();

        if (in.isMouseCreated()) {
            norm.updateLwjgl2Mouse(in.getMouseX(), in.getMouseY());
            rt.hostFrame().putInt(HostAbi.HF_CURSOR_GRABBED, in.isMouseGrabbed() ? 1 : 0);

            // Single-sample Mouse.getDWheel() / 120.0f per frame (fixes +121 scroll bug).
            float dy = norm.sampleLwjgl2WheelOnce(wheelSupplier);
            if (dy != 0.0f
                && InputDpiNormalizer.encodeScrollEvent(0.0f, dy, mods, clientEventScratch, 0)) {
                rt.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
            }

            int btns = 0;
            for (int b = 0; b < 5; b++) {
                if (in.isMouseButtonDown(b)) {
                    btns |= (1 << b);
                }
            }
            rt.hostFrame().putInt(HostAbi.HF_MOUSE_BUTTONS, btns);
            int diff = btns ^ prevButtons;
            for (int b = 0; b < 5; b++) {
                if ((diff & (1 << b)) != 0) {
                    int action = (btns >> b) & 1;
                    if (InputDpiNormalizer.encodeMouseButtonEvent(b, action, mods, clientEventScratch, 0)) {
                        rt.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
                    }
                }
            }
            prevButtons = btns;
        }

        if (kbReady) {
            Arrays.fill(curKeysScratch, 0L);
            for (int dik = 1; dik < LWJGL2_TO_GLFW.length; dik++) {
                int glfw = LWJGL2_TO_GLFW[dik];
                if (glfw <= 0 || glfw >= 512) {
                    continue;
                }
                if (in.isKeyDown(dik)) {
                    curKeysScratch[glfw >>> 6] |= (1L << (glfw & 63));
                }
            }
            OffHeapRegion frame = rt.hostFrame();
            for (int i = 0; i < 8; i++) {
                long diff = curKeysScratch[i] ^ prevKeys[i];
                if (diff != 0L) {
                    prevKeys[i] = curKeysScratch[i];
                    frame.putLong(HostAbi.HF_KEY_BITMAP + i * 8L, curKeysScratch[i]);
                    int base = i << 6;
                    for (int bit = 0; bit < 64; bit++) {
                        if ((diff & (1L << bit)) != 0L) {
                            int glfw = base + bit;
                            int action = (int) ((curKeysScratch[i] >>> bit) & 1L);
                            if (glfw == InputDpiNormalizer.KEY_ESCAPE
                                && (activeScreenId != 0 || action == InputDpiNormalizer.KEY_ACTION_RELEASE)) {
                                norm.onEscapeKeyEvent(action);
                            }
                            if (InputDpiNormalizer.encodeKeyEvent(glfw, action, 0, mods, clientEventScratch, 0)) {
                                rt.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
                            }
                        }
                    }
                }
            }
            sampleKeyboardEventChar();
        }
    }

    /**
     * Captures the active LWJGL 2 {@code Keyboard.getEventCharacter()} as an {@code EV_CHAR}
     * event without calling {@code Keyboard.next()} (preserving vanilla's input queue).
     * Deduplicates repeated observations of the same event via {@code Keyboard.getEventNanoseconds()}.
     */
    public boolean sampleKeyboardEventChar() {
        Lwjgl2Backend in = lwjgl;
        if (in == null || !in.isKeyboardCreated()) {
            return false;
        }
        boolean pressed = in.getEventKeyState();
        int key = in.getEventKey();
        char ch = in.getEventCharacter();
        long nanos = in.getEventNanoseconds();
        if (nanos != 0L && nanos == lastKeyEventNanos
            && key == lastKeyEventKey && ch == lastKeyEventChar && pressed == lastKeyEventState) {
            return false;
        }
        if (nanos == 0L && key == lastKeyEventKey && ch == lastKeyEventChar && pressed == lastKeyEventState) {
            return false;
        }
        lastKeyEventNanos = nanos;
        lastKeyEventKey = key;
        lastKeyEventChar = ch;
        lastKeyEventState = pressed;
        return onKeyChar(ch, pressed, rt.inputNormalizer().getKeyModsMask());
    }

    /**
     * Encodes a single typed UTF-16 character (combining surrogate pairs when supplied) as an
     * {@code EV_CHAR} record on {@code clientEvent}. Rejects release events and control characters.
     */
    public boolean onKeyChar(char ch, boolean pressed, int mods) {
        if (!pressed) {
            return false;
        }
        int codepoint;
        if (Character.isHighSurrogate(ch)) {
            pendingHighSurrogate = ch;
            return false;
        }
        if (Character.isLowSurrogate(ch)) {
            if (pendingHighSurrogate != 0) {
                codepoint = Character.toCodePoint(pendingHighSurrogate, ch);
                pendingHighSurrogate = 0;
            } else {
                return false;
            }
        } else {
            pendingHighSurrogate = 0;
            codepoint = ch;
        }
        if (!InputDpiNormalizer.encodeCharEvent(codepoint, mods, clientEventScratch, 0)) {
            return false;
        }
        return rt.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
    }

    private void checkSplashDone() {
        if (splashDone || mc == null) {
            return;
        }
        Object scr = readObjField(h.mcCurrentScreen, mc);
        if (scr != null && scr != cursorScreen && ++readyFrames >= 5) {
            splashDone = true;
            OffHeapRegion frame = rt.hostFrame();
            frame.putInt(HostAbi.HF_HOST_FLAGS, frame.getInt(HostAbi.HF_HOST_FLAGS) | HostAbi.HOST_FLAG_SPLASH_DONE);
            diag.info("MC17_SPLASH_DONE", "screen=" + scr.getClass().getName() + " frame=" + frameSeq);
        }
    }

    private void disablePauseOnLostFocus() {
        Object opt = readObjField(h.mcGameSettings, mc);
        if (opt != null && h.optPauseSet != null) {
            writeBoolField(h.optPauseSet, opt, false);
        }
    }

    private float readPartialTick() {
        Object timer = readObjField(h.mcTimer, mc);
        if (timer == null || h.timerPartialTick == null) {
            return -1.0f;
        }
        return readFloatField(h.timerPartialTick, timer, -1.0f);
    }

    private int readRawGuiScale(Object mcInst) {
        Object opt = readObjField(h.mcGameSettings, mcInst);
        if (opt == null || h.optGuiScale == null) {
            return InputDpiNormalizer.GUI_SCALE_AUTO;
        }
        return readIntField(h.optGuiScale, opt, InputDpiNormalizer.GUI_SCALE_AUTO);
    }

    private float readPixelScale() {
        Lwjgl2Backend in = lwjgl;
        if (in != null && in.isDisplayCreated()) {
            float s = in.getPixelScaleFactor();
            if (Float.isFinite(s) && s > 0.0f) {
                return s;
            }
        }
        return 1.0f;
    }

    /** Applies native output flags (fog, cursor grab, {@code OUT_CAMERA_OVERRIDE}, movement, angles, quit). */
    public int applyOut(int flags) {
        OffHeapRegion frame = rt.hostFrame();
        int fog = frame.getInt(HostAbi.HF_OUT_FOG_RGBA);
        if (fog != lastFrameFog) {
            lastFrameFog = fog;
            if (installed) {
                MarrowBridge.fogOverrideRgba = fog;
            }
        }
        if (installed) {
            MarrowBridge.activeHooksMask = rt.activeHooksMask();
        }
        int combined = flags | frame.getInt(HostAbi.HF_OUT_FLAGS);
        if ((combined & HostAbi.OUT_CAMERA_OVERRIDE) != 0 || camOverrideApplied) {
            rt.syncClientOutputs(flags);
            applyActiveCameraOverrideFromFrame();
        }
        if ((flags & HostAbi.OUT_UNGRAB_CURSOR) != 0) {
            setCursorGrab(false);
        } else if ((flags & HostAbi.OUT_GRAB_CURSOR) != 0) {
            setCursorGrab(true);
        }
        boolean moveOvr = (flags & HostAbi.OUT_MOVEMENT_OVERRIDE) != 0;
        int mf = moveOvr ? frame.getInt(HostAbi.HF_OUT_MOVE_FLAGS) : 0;
        if (moveOvr) {
            applyVirtualMovement(mf);
        }
        if ((flags & HostAbi.OUT_SET_ANGLES) != 0 || (mf & MOVE_SET_ANGLES) != 0) {
            applyPlayerAngles(
                frame.getFloat(HostAbi.HF_OUT_FREECAM_YAW_PITCH),
                frame.getFloat(HostAbi.HF_OUT_FREECAM_YAW_PITCH + 4L));
        }
        if ((flags & HostAbi.OUT_QUIT) != 0) {
            quitRequested = true;
            if (h.mcShutdown != null && mc != null) {
                invokeVoid0(h.mcShutdown, mc, "mcShutdown");
            } else if (h.srvInitiateShutdown != null && serverRef != null) {
                invokeVoid0(h.srvInitiateShutdown, serverRef, "srvInitiateShutdown");
            }
        }
        return flags;
    }

    private void applyActiveCameraOverrideFromFrame() {
        RenderFrameSync rfs = rt.renderFrameSync();
        CameraOverride ov = rfs.getActiveOverride();
        if (ov == null || !ov.active || !ov.isValid()) {
            restoreCameraOverrideIfActive();
            return;
        }
        Object inst = mc;
        Object cam = inst != null ? readObjField(h.mcRenderViewEntity, inst) : null;
        if (cam == null && inst != null) {
            cam = readObjField(h.mcThePlayer, inst);
        }
        if (cam == null) {
            return;
        }
        if (!camOverrideApplied || camOverrideEntity != cam) {
            restoreCameraOverrideIfActive();
            camOverrideEntity = cam;
            savedCamX = readDoubleField(h.entPosX, cam, 0.0d);
            savedCamY = readDoubleField(h.entPosY, cam, 0.0d);
            savedCamZ = readDoubleField(h.entPosZ, cam, 0.0d);
            savedPrevCamX = readDoubleField(h.entPrevX, cam, savedCamX);
            savedPrevCamY = readDoubleField(h.entPrevY, cam, savedCamY);
            savedPrevCamZ = readDoubleField(h.entPrevZ, cam, savedCamZ);
            savedCamYaw = readFloatField(h.entYaw, cam, 0.0f);
            savedCamPitch = readFloatField(h.entPitch, cam, 0.0f);
            savedPrevCamYaw = readFloatField(h.entPrevYaw, cam, savedCamYaw);
            savedPrevCamPitch = readFloatField(h.entPrevPitch, cam, savedCamPitch);
            camOverrideApplied = true;
        }
        writeDoubleField(h.entPosXSet, cam, ov.x);
        writeDoubleField(h.entPosYSet, cam, ov.y);
        writeDoubleField(h.entPosZSet, cam, ov.z);
        writeDoubleField(h.entPrevXSet, cam, ov.x);
        writeDoubleField(h.entPrevYSet, cam, ov.y);
        writeDoubleField(h.entPrevZSet, cam, ov.z);
        writeFloatField(h.entYawSet, cam, ov.yaw);
        writeFloatField(h.entPitchSet, cam, ov.pitch);
        writeFloatField(h.entPrevYawSet, cam, ov.yaw);
        writeFloatField(h.entPrevPitchSet, cam, ov.pitch);
    }

    /** Restores the original view-entity pose if {@code OUT_CAMERA_OVERRIDE} was applied. */
    public void restoreCameraOverrideIfActive() {
        if (!camOverrideApplied) {
            return;
        }
        Object cam = camOverrideEntity;
        camOverrideApplied = false;
        camOverrideEntity = null;
        if (cam == null) {
            return;
        }
        writeDoubleField(h.entPosXSet, cam, savedCamX);
        writeDoubleField(h.entPosYSet, cam, savedCamY);
        writeDoubleField(h.entPosZSet, cam, savedCamZ);
        writeDoubleField(h.entPrevXSet, cam, savedPrevCamX);
        writeDoubleField(h.entPrevYSet, cam, savedPrevCamY);
        writeDoubleField(h.entPrevZSet, cam, savedPrevCamZ);
        writeFloatField(h.entYawSet, cam, savedCamYaw);
        writeFloatField(h.entPitchSet, cam, savedCamPitch);
        writeFloatField(h.entPrevYawSet, cam, savedPrevCamYaw);
        writeFloatField(h.entPrevPitchSet, cam, savedPrevCamPitch);
    }

    private int consumeFrameOut() {
        OffHeapRegion frame = rt.hostFrame();
        int cur = frame.getInt(HostAbi.HF_OUT_FLAGS);
        int bits = cur & (HostAbi.OUT_MOVEMENT_OVERRIDE | HostAbi.OUT_SET_ANGLES);
        if (bits != 0) {
            frame.putInt(HostAbi.HF_OUT_FLAGS, cur & ~bits);
        }
        return bits;
    }

    private boolean synthKey(int glfw) {
        int w = glfw >>> 6;
        return ((rt.hostFrame().getLong(HostAbi.HF_KEY_BITMAP + w * 8L) & ~prevKeys[w])
            & (1L << (glfw & 63))) != 0L;
    }

    private void applyVirtualMovement(int mf) {
        lastMoveFlags = mf;
        OffHeapRegion frame = rt.hostFrame();
        Object pl = readObjField(h.mcThePlayer, mc);
        if (pl != null) {
            float fs = frame.getFloat(HostAbi.HF_OUT_MOVE_FLY_SPEED);
            if ((mf & (MOVE_ALLOW_FLIGHT | MOVE_FLYING)) != 0 || fs > 0.0f) {
                Object cap = readObjField(h.playerCapabilities, pl);
                if (cap != null) {
                    if ((mf & MOVE_ALLOW_FLIGHT) != 0) {
                        writeBoolField(h.capAllowFlyingSet, cap, true);
                    }
                    if ((mf & MOVE_FLYING) != 0) {
                        writeBoolField(h.capIsFlyingSet, cap, true);
                    }
                    if (fs > 0.0f && Float.isFinite(fs) && h.capSetFlySpeed != null) {
                        invokeVoidFloat(h.capSetFlySpeed, cap, fs, "capSetFlySpeed");
                    }
                }
            }
            if ((mf & MOVE_SET_THRUST) != 0) {
                float tx = frame.getFloat(HostAbi.HF_OUT_MOVE_THRUST);
                float ty = frame.getFloat(HostAbi.HF_OUT_MOVE_THRUST + 4L);
                float tz = frame.getFloat(HostAbi.HF_OUT_MOVE_THRUST + 8L);
                if (Float.isFinite(tx) && Float.isFinite(ty) && Float.isFinite(tz)) {
                    writeDoubleField(h.entMotionXSet, pl, tx);
                    writeDoubleField(h.entMotionYSet, pl, ty);
                    writeDoubleField(h.entMotionZSet, pl, tz);
                }
            }
        }
        int mb = frame.getInt(HostAbi.HF_MOUSE_BUTTONS) & ~prevButtons;
        int mask = (((mf & MOVE_FORWARD) != 0 || synthKey(87)) ? 1 : 0)
            | (((mf & MOVE_BACK) != 0 || synthKey(83)) ? 2 : 0)
            | (((mf & MOVE_LEFT) != 0 || synthKey(65)) ? 4 : 0)
            | (((mf & MOVE_RIGHT) != 0 || synthKey(68)) ? 8 : 0)
            | (((mf & MOVE_JUMP) != 0 || synthKey(32)) ? 16 : 0)
            | (((mf & MOVE_SNEAK) != 0 || synthKey(340)) ? 32 : 0)
            | (((mf & MOVE_SPRINT) != 0 || synthKey(341)) ? 64 : 0)
            | (((mf & MOVE_ATTACK) != 0 || (mb & 1) != 0) ? 128 : 0)
            | (((mf & MOVE_USE) != 0 || (mb & 2) != 0) ? 256 : 0);
        if (mask != 0 || virtualInputActive) {
            setBotKeys(mask, pl);
            virtualInputActive = (mask != 0);
        }
        for (int s = 0; s < 9; s++) {
            if (synthKey(49 + s)) {
                selectHotbar(mc, s);
                break;
            }
        }
    }

    private void setBotKeys(int mask, Object pl) {
        lastBotKeys = mask;
        Object opt = readObjField(h.mcGameSettings, mc);
        if (opt != null && h.kbPressedSet != null) {
            for (int i = 0; i < h.botKeyGetters.length; i++) {
                MethodHandle getter = h.botKeyGetters[i];
                if (getter == null) {
                    continue;
                }
                Object kb = readObjField(getter, opt);
                if (kb != null) {
                    writeBoolField(h.kbPressedSet, kb, (mask & (1 << i)) != 0);
                }
            }
        }
        boolean atk = (mask & 128) != 0;
        boolean use = (mask & 256) != 0;
        if (pl != null && readObjField(h.mcCurrentScreen, mc) == null) {
            if (atk && !prevBotAtk && h.mcClickMouse != null) {
                invokeVoid0(h.mcClickMouse, mc, "mcClickMouse");
            }
            if (use && !prevBotUse && h.mcRightClick != null) {
                invokeVoid0(h.mcRightClick, mc, "mcRightClick");
            }
        }
        prevBotAtk = atk;
        prevBotUse = use;
    }

    private void releaseVirtualInput() {
        virtualInputActive = false;
        setBotKeys(0, null);
        OffHeapRegion frame = rt.hostFrame();
        for (int i = 0; i < 8; i++) {
            frame.putLong(HostAbi.HF_KEY_BITMAP + i * 8L, prevKeys[i]);
        }
        frame.putInt(HostAbi.HF_MOUSE_BUTTONS, prevButtons);
    }

    private void applyPlayerAngles(float yaw, float pitch) {
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            return;
        }
        float p = Math.max(-90.0f, Math.min(90.0f, pitch));
        Object pl = readObjField(h.mcThePlayer, mc);
        if (pl == null) {
            return;
        }
        writeFloatField(h.entYawSet, pl, yaw);
        writeFloatField(h.entPitchSet, pl, p);
        if (h.livingSetYawHead != null) {
            invokeVoidFloat(h.livingSetYawHead, pl, yaw, "livingSetYawHead");
        }
    }

    private void setCursorGrab(boolean grab) {
        Object inst = mc;
        if (inst == null) {
            return;
        }
        Object cur = readObjField(h.mcCurrentScreen, inst);
        Lwjgl2Backend in = lwjgl;
        if (!grab) {
            if (cur == null && readObjField(h.mcTheWorld, inst) != null && h.mcDisplayScreen != null) {
                Object screen = ensureCursorScreen();
                if (screen != null) {
                    invokeVoid1(h.mcDisplayScreen, inst, screen, "mcDisplayScreen");
                    return;
                }
            }
            if (h.mcSetNoFocus != null && readBoolField(h.mcInGameHasFocus, inst, false)) {
                invokeVoid0(h.mcSetNoFocus, inst, "mcSetNoFocus");
            } else if (in != null && in.isMouseCreated()) {
                in.setMouseGrabbed(false);
            }
        } else if (cursorScreen != null && cur == cursorScreen && h.mcDisplayScreen != null) {
            invokeVoid1(h.mcDisplayScreen, inst, null, "mcDisplayScreen");
        } else if (cur == null) {
            if (h.mcSetFocus != null && readObjField(h.mcTheWorld, inst) != null) {
                invokeVoid0(h.mcSetFocus, inst, "mcSetFocus");
            } else if (in != null && in.isMouseCreated()) {
                in.setMouseGrabbed(true);
            }
        }
    }

    private Object ensureCursorScreen() {
        if (cursorScreen != null) {
            return cursorScreen;
        }
        ClassLoader cl = loader;
        if (cl == null) {
            return null;
        }
        try {
            if (cursorScreenClass == null) {
                byte[] bytes = generateCursorScreen17(symbols);
                if (bytes == null) {
                    return null;
                }
                cursorScreenClass = defineClass(cl, "com.marrow.hostcore.MarrowCursorScreen17", bytes);
            }
            cursorScreen = cursorScreenClass.getConstructor().newInstance();
            return cursorScreen;
        } catch (Throwable t) {
            reportInvokeErrorOnce("ensureCursorScreen", t);
            return null;
        }
    }

    // -----------------------------------------------------------------------
    // Server lifecycle, chunks, players, PlayerInvSync (42 slots), WorldEventGate
    // -----------------------------------------------------------------------

    @Override
    public void onServerTick(Object server) {
        if (server != null) {
            this.serverRef = server;
            if (this.loader == null) {
                this.loader = server.getClass().getClassLoader();
            }
            ensureHandles(this.loader);
        }
        if (!serverFlagSet && server != null) {
            serverFlagSet = true;
            OffHeapRegion frame = rt.hostFrame();
            int flags = frame.getInt(HostAbi.HF_HOST_FLAGS) | HostAbi.HOST_FLAG_SERVER
                | (rt.isHeadless() ? HostAbi.HOST_FLAG_HEADLESS : 0)
                | (rt.isAgentEnabled() ? HostAbi.HOST_FLAG_AGENT : 0);
            frame.putInt(HostAbi.HF_HOST_FLAGS, flags);
            if (frame.getInt(HostAbi.HF_MC_VERSION_ID) == 0) {
                frame.putInt(HostAbi.HF_MC_VERSION_ID, HostAbi.MC_1_7_10);
            }
        }
        if (!rt.isInitialized() && rt.backend().isBound() && mc == null) {
            rt.init(0L);
            syncBridgeState();
        }
        syncAllPlayers(server);
        drainServerTasks(server);
        int out = rt.onServerTick(server);
        applyOut(out);
    }

    /** Synchronizes header pose and all 42 inventory slots for every online {@code EntityPlayerMP}. */
    public int syncAllPlayers(Object server) {
        if (server == null) {
            return 0;
        }
        List<?> players = readOnlinePlayers(server);
        PlayerInvSync invSync = rt.playerInvSync();
        seenPlayerIdsScratch.clear();
        int synced = 0;

        if (players != null) {
            for (int i = 0; i < players.size(); i++) {
                Object player = players.get(i);
                if (player == null) {
                    continue;
                }
                long entityId = readEntityId(player);
                if (entityId == 0L) {
                    continue;
                }
                seenPlayerIdsScratch.add(Long.valueOf(entityId));
                trackedPlayers.put(Long.valueOf(entityId), player);
                syncSinglePlayer(invSync, player, entityId);
                synced++;
            }
        }

        if (!trackedPlayers.isEmpty()) {
            List<Long> stale = null;
            for (Long id : trackedPlayers.keySet()) {
                if (!seenPlayerIdsScratch.contains(id)) {
                    if (stale == null) {
                        stale = new ArrayList<Long>(4);
                    }
                    stale.add(id);
                }
            }
            if (stale != null) {
                for (int i = 0; i < stale.size(); i++) {
                    Long id = stale.get(i);
                    trackedPlayers.remove(id);
                    invSync.removePlayer(id.longValue());
                }
            }
        }
        return synced;
    }

    /** Synchronizes one {@code EntityPlayerMP}'s header and all 42 slots (0..35 main, 36..39 armor, 40 empty, 41 carried). */
    public boolean syncSinglePlayer(PlayerInvSync invSync, Object player, long entityId) {
        if (invSync == null || player == null || entityId == 0L) {
            return false;
        }
        ensureHandles(player.getClass().getClassLoader());
        UUID uuid = readPlayerUuid(player);
        long uuidHi = uuid != null ? uuid.getMostSignificantBits() : 0L;
        long uuidLo = uuid != null ? uuid.getLeastSignificantBits() : entityId;
        String name = readPlayerName(player, entityId);
        int dim = readWorldDimId(readObjField(h.entWorldObj, player));
        double x = finiteOrZero(readDoubleField(h.entPosX, player, 0.0d));
        double y = finiteOrZero(readDoubleField(h.entPosY, player, 0.0d));
        double z = finiteOrZero(readDoubleField(h.entPosZ, player, 0.0d));
        float yaw = finiteOrZeroF(readFloatField(h.entYaw, player, 0.0f));
        float pitch = finiteOrZeroF(readFloatField(h.entPitch, player, 0.0f));
        Object inv = readObjField(h.playerInventory, player);
        int selectedSlot = inv != null ? readIntField(h.invCurrentItem, inv, 0) : 0;
        int gameMode = readPlayerGameMode(player);

        if (!invSync.upsertPlayer(entityId, uuidHi, uuidLo, name, dim, x, y, z, yaw, pitch, selectedSlot, gameMode)) {
            return false;
        }

        Object[] mainArr = inv != null ? asObjectArray(readObjField(h.invMain, inv)) : null;
        Object[] armorArr = inv != null ? asObjectArray(readObjField(h.invArmor, inv)) : null;
        Object carried = inv != null ? readObjField(h.invCarried, inv) : null;
        slotReader.bind(mainArr, armorArr, carried);
        boolean changed;
        try {
            changed = invSync.syncInventory(entityId, slotReader);
        } finally {
            slotReader.clear();
        }
        if (changed) {
            if (entityId == localPlayerEntityId) {
                mirrorLocalPlayerInventory(invSync, entityId);
            }
            pushServerEvent(HostAbi.EV_INVENTORY_DELTA, 0, (int) entityId, invSync.getInvGen(entityId), 0);
        }
        return changed;
    }

    private void mirrorLocalPlayerInventory(PlayerInvSync invSync, long entityId) {
        OffHeapRegion region = this.localPlayerInvRegion;
        if (region == null) {
            region = rt.backend().allocAligned(PlayerInvSync.PLAYER_INV_SNAPSHOT_BYTES, HostAbi.ALIGNMENT);
            this.localPlayerInvRegion = region;
            rt.hostFrame().putLong(HostAbi.HF_PLAYER_INV_ADDR, region.address());
        }
        int written = invSync.encodeInventorySnapshot(entityId, invSnapScratch, 0);
        if (written == PlayerInvSync.PLAYER_INV_SNAPSHOT_BYTES) {
            region.putBytes(0L, invSnapScratch, 0, written);
            rt.hostFrame().putInt(HostAbi.HF_PLAYER_INV_GEN, invSync.getInvGen(entityId));
        }
    }

    private final class ReusableSlotReader implements SlotReader {
        private Object[] main;
        private Object[] armor;
        private Object carried;

        void bind(Object[] main, Object[] armor, Object carried) {
            this.main = main;
            this.armor = armor;
            this.carried = carried;
        }

        void clear() {
            this.main = null;
            this.armor = null;
            this.carried = null;
        }

        @Override
        public void read(int slot, MutableSlot out) {
            Object stack = null;
            if (slot >= 0 && slot < 36) {
                if (main != null && slot < main.length) {
                    stack = main[slot];
                }
            } else if (slot >= 36 && slot < 40) {
                int idx = slot - 36;
                if (armor != null && idx < armor.length) {
                    stack = armor[idx];
                }
            } else if (slot == PlayerInvSync.PLAYER_CARRIED_SLOT) {
                stack = carried;
            }
            // Slot 40 is offhand: absent in Minecraft 1.7.10, stays cleared.
            if (stack == null) {
                out.clear();
                return;
            }
            int count = readIntField(h.stackSize, stack, 0);
            if (count <= 0) {
                out.clear();
                return;
            }
            Object item = invokeObj0(h.stackGetItem, stack);
            if (item == null) {
                item = readObjField(h.stackItemField, stack);
            }
            if (item == null) {
                out.clear();
                return;
            }
            String id = resolveItemId(item);
            if (id == null || id.isEmpty()) {
                out.clear();
                return;
            }
            long itemHash = Xxh64.hash(id);
            itemHashToObj.put(Long.valueOf(itemHash), item);
            int maxStack = readStackMaxSize(stack, itemHash);
            int metaId = rt.componentBridge().internStack(stack, stackSerializer);
            if (metaId == ComponentInternBridge.META_ID_INVALID) {
                diag.warn("MC17_META_INTERN_FAIL", "Failed interning stack metadata for " + id + " at slot=" + slot);
                metaId = ComponentInternBridge.META_ID_EMPTY;
            }
            out.set(itemHash, count, maxStack, metaId);
        }
    }

    private int readStackMaxSize(Object stack, long itemHash) {
        if (h.stackGetMaxStackSize != null) {
            int v = invokeInt0(h.stackGetMaxStackSize, stack, 0);
            if (v > 0 && v <= 64) {
                return v;
            }
        }
        ItemDef88[] defs = rt.itemDefs();
        for (int i = 0; i < defs.length; i++) {
            if (defs[i].idHash == itemHash && defs[i].maxStack > 0) {
                return Math.min(64, defs[i].maxStack);
            }
        }
        return PlayerInvSync.DEFAULT_MAX_STACK;
    }

    /** Encodes a 1.7.10 {@code ItemStack}'s {@code itemDamage} and {@code stackTagCompound} into canonical MCP1 bytes. */
    public byte[] encodeItemStackComponents(Object stack) {
        if (stack == null) {
            return null;
        }
        int damage = readIntField(h.stackDamageGet, stack, 0);
        Object tag = readObjField(h.stackTagGet, stack);
        if (damage == 0 && tag == null) {
            return null;
        }
        List<ComponentEntry> entries = new ArrayList<ComponentEntry>(2);
        if (damage != 0) {
            entries.add(ComponentEntry.present(
                ComponentInternBridge.KEY_DAMAGE,
                ComponentInternBridge.encodeI32Payload(damage)));
        }
        if (tag != null) {
            byte[] nbtBytes = serializeNbtCompound(tag);
            if (nbtBytes != null && nbtBytes.length > 0) {
                entries.add(ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_DATA, nbtBytes));
            }
        }
        if (entries.isEmpty()) {
            return null;
        }
        return ComponentInternBridge.encodePatchChecked(entries);
    }

    /** Reconstructs a 1.7.10 {@code ItemStack} with {@code itemDamage} and {@code stackTagCompound} from MCP1 bytes. */
    public Object decodeItemStack(long itemHash, int count, int metaId, byte[] canonicalMcp1) {
        if (itemHash == 0L || count <= 0) {
            return null;
        }
        Object item = resolveItemByHash(itemHash);
        if (item == null) {
            diag.warn("MC17_ITEM_HASH_MISS", "Cannot decode ItemStack for unknown itemHash=0x" + Long.toHexString(itemHash));
            return null;
        }
        int damage = 0;
        Object tag = null;
        if (canonicalMcp1 != null && canonicalMcp1.length > ComponentInternBridge.PATCH_HEADER_BYTES) {
            List<ComponentEntry> entries = ComponentInternBridge.decodePatch(canonicalMcp1, 0, canonicalMcp1.length);
            if (entries == null) {
                diag.warn("MC17_MCP1_DECODE_FAIL", "Malformed canonical MCP1 payload for metaId=" + metaId);
                return null;
            }
            for (int i = 0; i < entries.size(); i++) {
                ComponentEntry e = entries.get(i);
                if (e.isRemoved()) {
                    continue;
                }
                if (ComponentInternBridge.KEY_DAMAGE.equals(e.keyId())) {
                    Integer d = ComponentInternBridge.decodeI32Payload(e.payload());
                    if (d != null) {
                        damage = d.intValue();
                    }
                } else if (ComponentInternBridge.KEY_CUSTOM_DATA.equals(e.keyId())) {
                    tag = deserializeNbtCompound(e.payload());
                    if (tag == null) {
                        diag.warn("MC17_NBT_DECODE_FAIL", "Failed decoding NBTTagCompound for metaId=" + metaId);
                        return null;
                    }
                }
            }
        }
        Object stack = constructItemStack(item, count, damage);
        if (stack != null && tag != null && h.stackTagSet != null) {
            writeObjField(h.stackTagSet, stack, tag);
        }
        return stack;
    }

    private byte[] serializeNbtCompound(Object nbt) {
        NbtCodec17 override = this.nbtCodecOverride;
        if (override != null) {
            try {
                return override.writeCompound(nbt);
            } catch (IOException e) {
                diag.warn("MC17_NBT_ENCODE_IO", "NbtCodec17.writeCompound failed: " + e.getMessage());
                return null;
            }
        }
        if (h.nbtWriteDataOut == null) {
            logOnce("nbtWriteDataOut", "CompressedStreamTools.write(NBTTagCompound, DataOutput) not mapped in SymbolTable");
            return null;
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
            DataOutputStream dos = new DataOutputStream(baos);
            h.nbtWriteDataOut.invoke(nbt, (DataOutput) dos);
            dos.flush();
            return baos.toByteArray();
        } catch (Throwable t) {
            reportInvokeErrorOnce("nbtWriteDataOut", t);
            return null;
        }
    }

    private Object deserializeNbtCompound(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        NbtCodec17 override = this.nbtCodecOverride;
        if (override != null) {
            try {
                return override.readCompound(bytes);
            } catch (IOException e) {
                diag.warn("MC17_NBT_DECODE_IO", "NbtCodec17.readCompound failed: " + e.getMessage());
                return null;
            }
        }
        if (h.nbtReadDataIn == null) {
            logOnce("nbtReadDataIn", "CompressedStreamTools.read(DataInput, NBTSizeTracker) not mapped in SymbolTable");
            return null;
        }
        try {
            Object tracker = null;
            if (h.nbtTrackerCtor != null) {
                tracker = h.nbtTrackerCtor.invoke((long) ComponentInternBridge.MAX_PAYLOAD_BYTES);
            } else if (h.nbtTrackerInfinite != null) {
                tracker = h.nbtTrackerInfinite.invoke();
            }
            if (tracker == null) {
                logOnce("nbtTracker", "NBTSizeTracker unavailable in SymbolTable");
                return null;
            }
            DataInputStream dis = new DataInputStream(new ByteArrayInputStream(bytes));
            return h.nbtReadDataIn.invoke((DataInput) dis, tracker);
        } catch (Throwable t) {
            reportInvokeErrorOnce("nbtReadDataIn", t);
            return null;
        }
    }

    private Object constructItemStack(Object item, int count, int damage) {
        if (h.stackCtorItemIntInt != null) {
            try {
                return h.stackCtorItemIntInt.invoke(item, count, damage);
            } catch (Throwable t) {
                reportInvokeErrorOnce("stackCtorItemIntInt", t);
            }
        }
        if (h.stackCtorItemInt != null) {
            try {
                Object st = h.stackCtorItemInt.invoke(item, count);
                if (st != null && damage != 0 && h.stackDamageSet != null) {
                    writeIntField(h.stackDamageSet, st, damage);
                }
                return st;
            } catch (Throwable t) {
                reportInvokeErrorOnce("stackCtorItemInt", t);
            }
        }
        logOnce("stackCtor", "ItemStack(Item, int, int) constructor unavailable");
        return null;
    }

    @Override
    public void onPlayerJoin(Object player) {
        long pid = readEntityId(player);
        if (player != null && pid != 0L) {
            trackedPlayers.put(Long.valueOf(pid), player);
            syncSinglePlayer(rt.playerInvSync(), player, pid);
        }
        pushServerEvent(HostAbi.EV_PLAYER_JOIN, 0, (int) pid, 0, 0);
        applyOut(rt.dispatchIfActive(HostAbi.HOOK_PLAYER_JOIN));
    }

    @Override
    public void onPlayerLeave(Object player) {
        long pid = readEntityId(player);
        pushServerEvent(HostAbi.EV_PLAYER_LEAVE, 0, (int) pid, 0, 0);
        applyOut(rt.dispatchIfActive(HostAbi.HOOK_PLAYER_LEAVE));
        if (pid != 0L) {
            trackedPlayers.remove(Long.valueOf(pid));
            rt.playerInvSync().removePlayer(pid);
        }
    }

    @Override
    public void onNetC2S(Object packet) {
        applyOut(rt.dispatchIfActive(HostAbi.HOOK_NET_C2S));
    }

    @Override
    public void onChunkLoad(Object chunk) {
        emitChunk(HostAbi.EV_CHUNK_LOAD, HostAbi.HOOK_CHUNK_LOAD, chunk);
    }

    @Override
    public void onChunkUnload(Object chunk) {
        emitChunk(HostAbi.EV_CHUNK_UNLOAD, HostAbi.HOOK_CHUNK_UNLOAD, chunk);
    }

    private void emitChunk(int kind, long hookBit, Object chunk) {
        int cx = 0;
        int cz = 0;
        int dim = 0;
        if (chunk != null) {
            ensureHandles(chunk.getClass().getClassLoader());
            cx = readIntField(h.chunkX, chunk, 0);
            cz = readIntField(h.chunkZ, chunk, 0);
            dim = readWorldDimId(readObjField(h.chunkWorldObj, chunk));
        }
        pushServerEvent(kind, 0, cx, cz, dim);
        applyOut(rt.dispatchIfActive(hookBit));
    }

    @Override
    public void onWorldEvent(int hookBitIdx, Object server, int versionTag) {
        if (server != null) {
            this.serverRef = server;
            if (this.loader == null) {
                this.loader = server.getClass().getClassLoader();
            }
            ensureHandles(this.loader);
        }
        if (hookBitIdx == 25) {
            handleWorldLoad(server, resolveWorldDirectory(server));
        } else if (hookBitIdx == 26) {
            handleWorldSave(server, resolveWorldDirectory(server));
        } else {
            applyOut(rt.dispatchIfActive(1L << (hookBitIdx & 63)));
        }
    }

    /**
     * Loads and reconciles {@code <world>/data/marrow/registry_remap.msav}, preserves runtime
     * {@code defId -> defToBlockObj} bindings across the reloaded {@link WorldIdMap17}, and
     * atomically writes the remap file when newly assigned IDs are present.
     */
    public int handleWorldLoad(Object server, Path explicitWorldDir) {
        if (server != null) {
            this.serverRef = server;
        }
        Path dir = explicitWorldDir != null ? explicitWorldDir.toAbsolutePath() : rt.worldDir();
        int out = rt.onWorldLoad(dir);
        WorldIdMap17 map = rt.worldIdMap17();

        boolean changed = false;
        if (!blockBindings.isEmpty()) {
            List<String> names = new ArrayList<String>(blockBindings.size());
            for (RegisteredBinding b : blockBindings.values()) {
                if (b.name != null && !b.name.isEmpty()) {
                    names.add(b.name);
                }
            }
            WorldIdMap17.Diff diff = map.reconcileBlocks(names);
            if (diff.added > 0) {
                changed = true;
            }
            if (diff.missing > 0 || diff.overflow > 0) {
                diag.warn(
                    "MC17_BLOCK_REMAP_DIFF",
                    "Block remap reconcile: preserved=" + diff.preserved + " added=" + diff.added
                        + " missing=" + diff.missing + " overflow=" + diff.overflow);
            }
            for (RegisteredBinding b : blockBindings.values()) {
                int numId = b.name != null ? map.blockId(b.name) : -1;
                int bindId = (numId >= 0 && numId <= WorldIdMap17.BLOCK_ID_MAX) ? numId : b.numericId;
                map.bindBlock(b.defId, bindId, b.obj);
            }
        }
        if (!itemBindings.isEmpty()) {
            List<String> names = new ArrayList<String>(itemBindings.size());
            for (RegisteredBinding b : itemBindings.values()) {
                if (b.name != null && !b.name.isEmpty() && !blockBindings.containsKey(Integer.valueOf(b.defId))) {
                    names.add(b.name);
                }
            }
            if (!names.isEmpty()) {
                WorldIdMap17.Diff diff = map.reconcileItems(names);
                if (diff.added > 0) {
                    changed = true;
                }
                if (diff.missing > 0 || diff.overflow > 0) {
                    diag.warn(
                        "MC17_ITEM_REMAP_DIFF",
                        "Item remap reconcile: preserved=" + diff.preserved + " added=" + diff.added
                            + " missing=" + diff.missing + " overflow=" + diff.overflow);
                }
            }
            for (RegisteredBinding b : itemBindings.values()) {
                int numId = b.name != null ? map.itemId(b.name) : -1;
                int bindId = (numId >= 0 && numId <= WorldIdMap17.ITEM_ID_MAX) ? numId : b.numericId;
                map.bindItem(b.defId, bindId, b.obj);
            }
        }

        if (dir != null) {
            Path remapPath = java.nio.file.Paths.get(WorldIdMap17.buildRemapPath(dir.toString()));
            if (changed || !Files.isRegularFile(remapPath)) {
                try {
                    map.writeFile(remapPath);
                } catch (IOException e) {
                    diag.error("MC17_REMAP_SAVE_FAIL", "Failed writing " + remapPath + ": " + e.getMessage());
                }
            }
        }

        registerMrcpRecipesFromClot();
        return applyOut(out);
    }

    /** Atomically saves {@code <world>/data/marrow/registry_remap.msav} and dispatches {@code HOOK_WORLD_SAVE}. */
    public int handleWorldSave(Object server, Path explicitWorldDir) {
        if (server != null) {
            this.serverRef = server;
        }
        Path dir = explicitWorldDir != null ? explicitWorldDir.toAbsolutePath() : rt.worldDir();
        return applyOut(rt.onWorldSave(dir));
    }

    private Path resolveWorldDirectory(Object server) {
        if (server == null) {
            return rt.worldDir();
        }
        if (h.srvWorldForDim != null) {
            try {
                Object overworld = h.srvWorldForDim.invoke(server, 0);
                if (overworld != null) {
                    Object saveHandler = h.worldGetSaveHandler != null
                        ? h.worldGetSaveHandler.invoke(overworld)
                        : readObjField(h.worldSaveHandlerField, overworld);
                    if (saveHandler != null && h.saveHandlerGetWorldDir != null) {
                        Object fileObj = h.saveHandlerGetWorldDir.invoke(saveHandler);
                        if (fileObj instanceof File) {
                            return ((File) fileObj).toPath().toAbsolutePath();
                        }
                    }
                }
            } catch (Throwable t) {
                reportInvokeErrorOnce("resolveWorldDirectory", t);
            }
        }
        return rt.worldDir();
    }

    @Override
    public void onCommandExec(Object source, String cmd, int versionTag) {
        byte[] b = cmd != null ? cmd.getBytes(StandardCharsets.UTF_8) : new byte[0];
        int n = Math.min(b.length, (int) HostAbi.STATUS_MAX_BYTES);
        OffHeapRegion frame = rt.hostFrame();
        frame.putInt(HostAbi.HF_STATUS_LEN, n);
        if (n > 0) {
            frame.putBytes(HostAbi.HF_STATUS_DATA, b, 0, n);
        }
        int senderId = source != null ? (int) readEntityId(source) : 0;
        int cmdHash = (int) Xxh64.hash(cmd != null ? cmd : "");
        pushServerEvent(HostAbi.EV_COMMAND_EXEC, 0, senderId, cmdHash, (int) HostAbi.HF_STATUS_DATA);
        applyOut(rt.dispatchIfActive(HostAbi.HOOK_COMMAND_EXEC));
    }

    @Override
    public int onBlockInteract(Object player, Object world, Object stack, int x, int y, int z, int face) {
        if (world != null) {
            ensureHandles(world.getClass().getClassLoader());
        } else if (player != null) {
            ensureHandles(player.getClass().getClassLoader());
        }
        boolean isClient = isWorldRemote(world);
        int validFace = (face >= 0 && face <= 5) ? face : -1;
        boolean sneaking = isSneaking(player);
        Object blockObj = readBlockAt(world, x, y, z);

        syncHeldItem(player, stack);
        OffHeapRegion frame = rt.hostFrame();
        frame.putInt(HostAbi.HF_CLICKED_FACE, validFace);
        frame.putByte(HostAbi.HF_TARGET_BLOCK_FACE, (byte) (validFace >= 0 ? validFace : FACE_NONE));
        frame.putInt(HostAbi.HF_INTERACT_FLAGS, sneaking ? INTERACT_FLAG_SNEAKING : 0);
        lastClickedFace = validFace;

        int cancelMask = HostAbi.OUT_CANCEL_EVENT | HostAbi.OUT_CANCEL_INTERACT;
        int prevOut = frame.getInt(HostAbi.HF_OUT_FLAGS);
        if ((prevOut & cancelMask) != 0) {
            frame.putInt(HostAbi.HF_OUT_FLAGS, prevOut & ~cancelMask);
        }

        int out = rt.onBlockEvent(
            isClient,
            false,
            WorldEventGate.EV_BLOCK_INTERACT,
            readEntityId(player),
            readWorldDimId(world),
            x,
            y,
            z,
            validFace >= 0 ? validFace : 0,
            blockObj,
            0,
            sneaking,
            stack);

        int postOut = frame.getInt(HostAbi.HF_OUT_FLAGS);
        int frameCancel = postOut & cancelMask;
        if (frameCancel != 0) {
            frame.putInt(HostAbi.HF_OUT_FLAGS, postOut & ~frameCancel);
            out |= frameCancel;
        }
        out = applyOut(out);
        lastInteractCancelled = WorldEventGate.isVetoed(out);
        return out;
    }

    @Override
    public int onBlockUse(int defId, Object state, Object level, Object pos, Object player, Object hit, int tag) {
        int[] xyz = unpackPosArg(pos);
        int face = (hit instanceof Integer) ? ((Integer) hit).intValue() : -1;
        return onBlockInteract(player, level, null, xyz[0], xyz[1], xyz[2], face);
    }

    @Override
    public void onBlockPlace(int defId, Object state, Object level, Object pos, Object placer, Object stack, int tag) {
        int[] xyz = unpackPosArg(pos);
        long pos64 = WorldEventGate.packBlockPos(xyz[0], xyz[1], xyz[2]);
        int out = rt.onBlockEvent(
            isWorldRemote(level),
            false,
            WorldEventGate.EV_BLOCK_PLACE,
            readEntityId(placer),
            readWorldDimId(level),
            pos64,
            0,
            defId,
            0,
            0,
            false,
            stack);
        applyOut(out);
    }

    @Override
    public void onBlockBreak(int defId, Object state, Object level, Object pos, boolean moved, int tag) {
        int[] xyz = unpackPosArg(pos);
        long pos64 = WorldEventGate.packBlockPos(xyz[0], xyz[1], xyz[2]);
        boolean fromPassive = rt.worldEventGate().isInPlayerDestroy();
        int out = rt.onBlockEvent(
            isWorldRemote(level),
            fromPassive,
            WorldEventGate.EV_BLOCK_BREAK,
            0L,
            readWorldDimId(level),
            pos64,
            0,
            defId,
            0,
            0,
            false,
            null);
        applyOut(out);
    }

    /**
     * Fires an authoritative player-initiated block break while marking the {@link WorldEventGate}
     * destroy guard so nested passive {@link #onBlockBreak} callbacks are deduplicated cleanly.
     */
    public int onPlayerBlockBreak(Object player, Object world, int x, int y, int z, int defId) {
        WorldEventGate gate = rt.worldEventGate();
        gate.enterPlayerDestroy();
        long pos64 = WorldEventGate.packBlockPos(x, y, z);
        return applyOut(rt.onBlockEvent(
            isWorldRemote(world),
            false,
            WorldEventGate.EV_BLOCK_BREAK,
            readEntityId(player),
            readWorldDimId(world),
            pos64,
            0,
            defId,
            0,
            0,
            false,
            null));
    }

    /** Exits the active player-destroy scope paired with {@link #onPlayerBlockBreak}. */
    public void exitPlayerBlockBreak() {
        rt.worldEventGate().exitPlayerDestroy();
    }

    private void syncHeldItem(Object player, Object explicitStack) {
        int slot = 0;
        Object stack = explicitStack;
        if (player != null) {
            Object inv = readObjField(h.playerInventory, player);
            if (inv != null) {
                int s = readIntField(h.invCurrentItem, inv, 0);
                if (s >= 0 && s <= 8) {
                    slot = s;
                }
                if (stack == null && h.invGetCurrentItem != null) {
                    stack = invokeObj0(h.invGetCurrentItem, inv);
                }
            }
            if (stack == null && h.playerGetEquipped != null) {
                stack = invokeObj0(h.playerGetEquipped, player);
            }
            if (stack == null && h.livingGetHeldItem != null) {
                stack = invokeObj0(h.livingGetHeldItem, player);
            }
        }
        long hash = 0L;
        int count = 0;
        if (stack != null) {
            int rawCount = readIntField(h.stackSize, stack, 0);
            if (rawCount > 0) {
                Object item = invokeObj0(h.stackGetItem, stack);
                if (item == null) {
                    item = readObjField(h.stackItemField, stack);
                }
                String id = resolveItemId(item);
                if (id != null && !id.isEmpty()) {
                    hash = Xxh64.hash(id);
                    count = rawCount;
                }
            }
        }
        OffHeapRegion frame = rt.hostFrame();
        frame.putLong(HostAbi.HF_HELD_ITEM_HASH, hash);
        frame.putInt(HostAbi.HF_HELD_ITEM_COUNT, count);
        frame.putInt(HostAbi.HF_HELD_SLOT_FLAGS, slot);
    }

    // -----------------------------------------------------------------------
    // Content registration, WorldIdMap17 bindings, and defId -> defToBlockObj
    // -----------------------------------------------------------------------

    /**
     * Records a block binding in {@link WorldIdMap17} and reverse lookup tables so
     * {@code CMD_SET_BLOCK} resolves 0-based {@code defId} via {@code defToBlockObj} rather
     * than passing {@code defId} directly to {@code Block.blockRegistry.getObjectById}.
     */
    public void registerBlockBinding(int defId, String name, int numericId, Object blockObj) {
        Objects.requireNonNull(blockObj, "blockObj");
        String norm = normalizeResourceId(name);
        blockBindings.put(Integer.valueOf(defId), new RegisteredBinding(defId, norm, numericId, blockObj));
        if (norm != null) {
            List<String> all = new ArrayList<String>(blockBindings.size());
            for (RegisteredBinding b : blockBindings.values()) {
                if (b.name != null) {
                    all.add(b.name);
                }
            }
            rt.worldIdMap17().reconcileBlocks(all);
        }
        rt.worldIdMap17().bindBlock(defId, numericId, blockObj);
        blockObjToDefId.put(blockObj, Integer.valueOf(defId));
    }

    /** Records an item binding in {@link WorldIdMap17} and item-hash lookup tables. */
    public void registerItemBinding(int defId, String name, int numericId, Object itemObj) {
        Objects.requireNonNull(itemObj, "itemObj");
        String norm = normalizeResourceId(name);
        rt.worldIdMap17().bindItem(defId, numericId, itemObj);
        itemBindings.put(Integer.valueOf(defId), new RegisteredBinding(defId, norm, numericId, itemObj));
        if (norm != null) {
            itemHashToObj.put(Long.valueOf(Xxh64.hash(norm)), itemObj);
            itemObjToName.put(itemObj, norm);
        }
    }

    /**
     * Resolves a {@code Block} object for placement from either an explicit {@code blockName}
     * or a 0-based Marrow {@code defId} via {@link WorldIdMap17#defToBlockObj()}.
     *
     * <p>Never passes a raw 0-based {@code defId} directly to {@code Block.blockRegistry.getObjectById}.
     * Returns {@code null} and records {@code MC17_UNBOUND_BLOCK_DEF} when unbound.
     */
    public Object resolveBlockForPlacement(int stateOrDefId, String blockName, ClassLoader cl) {
        if (cl != null) {
            ensureHandles(cl);
        }
        if (blockName != null && !blockName.isEmpty()) {
            Object reg = readStaticObj(h.blockRegistryGet);
            if (reg != null && h.regGetObject != null) {
                Object found = invokeObj1(h.regGetObject, reg, blockName);
                if (found != null) {
                    return found;
                }
            }
        }
        WorldIdMap17 map = rt.worldIdMap17();
        Map<Integer, Object> byDef = map.defToBlockObj();
        Object bound = byDef.get(Integer.valueOf(stateOrDefId));
        if (bound != null) {
            return bound;
        }
        int maskedDef = stateOrDefId & 0xFFFFF;
        if (maskedDef != stateOrDefId) {
            bound = byDef.get(Integer.valueOf(maskedDef));
            if (bound != null) {
                return bound;
            }
        }
        int numericId = map.getBlockNumericId(stateOrDefId);
        if (numericId < 0 && maskedDef != stateOrDefId) {
            numericId = map.getBlockNumericId(maskedDef);
        }
        if (numericId >= 0) {
            Object reg = readStaticObj(h.blockRegistryGet);
            if (reg != null && h.regGetObjectById != null) {
                return invokeObjInt(h.regGetObjectById, reg, numericId);
            }
        }
        blockedUnboundPlacements++;
        diag.warn(
            "MC17_UNBOUND_BLOCK_DEF",
            "Refusing raw Block.getObjectById lookup for unbound defId=" + stateOrDefId
                + (blockName != null ? " name=" + blockName : ""));
        return null;
    }

    /** Allocates the next free 1.7.10 block ID (skipping vanilla item IDs 256..422 and 2256..2267). */
    public static int allocateFreeBlockId(int preferred, Set<Integer> usedIds) {
        if (preferred >= WorldIdMap17.BLOCK_ID_MIN && preferred <= WorldIdMap17.BLOCK_ID_MAX
            && !isReservedVanillaItemId(preferred)
            && (usedIds == null || !usedIds.contains(Integer.valueOf(preferred)))) {
            return preferred;
        }
        int[][] ranges = { { 176, 255 }, { 423, 2255 }, { 2268, 4095 } };
        for (int r = 0; r < ranges.length; r++) {
            for (int id = ranges[r][0]; id <= ranges[r][1]; id++) {
                if (usedIds == null || !usedIds.contains(Integer.valueOf(id))) {
                    return id;
                }
            }
        }
        return -1;
    }

    /** Allocates the next free 1.7.10 standalone item ID ({@code 4096..31999}). */
    public static int allocateFreeItemId(int preferred, Set<Integer> usedIds) {
        if (preferred >= WorldIdMap17.ITEM_ID_MIN && preferred <= WorldIdMap17.ITEM_ID_MAX
            && (usedIds == null || !usedIds.contains(Integer.valueOf(preferred)))) {
            return preferred;
        }
        for (int id = WorldIdMap17.ITEM_ID_MIN; id <= WorldIdMap17.ITEM_ID_MAX; id++) {
            if (usedIds == null || !usedIds.contains(Integer.valueOf(id))) {
                return id;
            }
        }
        return -1;
    }

    private static boolean isReservedVanillaItemId(int id) {
        return (id >= 256 && id <= 422) || (id >= 2256 && id <= 2267);
    }

    @Override
    public synchronized void onRegisterBlocks(ClassLoader cl) {
        if (blocksRegistered) {
            return;
        }
        ClassLoader use = loader != null ? loader : cl;
        if (use == null) {
            use = MinecraftAdapter17.class.getClassLoader();
        }
        this.loader = use;
        ensureHandles(use);
        byte[] mcnt = readClotSectionBytes(HostCoreRuntime.SECT_CONTENT_DEFS);
        BlockDef17[] blocks = parseMcntBlocks(mcnt);
        if (blocks.length == 0) {
            blocksRegistered = true;
            return;
        }
        Object blkReg = readStaticObj(h.blockRegistryGet);
        Object itemReg = readStaticObj(h.itemRegistryGet);
        if (blkReg == null || itemReg == null || h.regAddObject == null || h.regContainsId == null) {
            diag.warn("MC17_REG_BLOCKS_SKIP", "Block/Item registry handles unavailable in SymbolTable");
            return;
        }
        try {
            if (proxyBlockClass == null) {
                byte[] bytes = generateProxyBlock17(symbols);
                if (bytes == null) {
                    diag.warn("MC17_PROXY_BLOCK_GEN_FAIL", "Could not generate MarrowProxyBlock17 from SymbolTable");
                    return;
                }
                proxyBlockClass = defineClass(use, "com.marrow.hostcore.MarrowProxyBlock17", bytes);
            }
            Class<?> matCls = h.clsMaterial;
            if (matCls == null) {
                return;
            }
            Constructor<?> ctor = proxyBlockClass.getConstructor(matCls, int.class, boolean.class, int.class);
            Set<Integer> used = collectOccupiedIds(blkReg, itemReg, 176, 4095);
            WorldIdMap17 map = rt.worldIdMap17();
            List<String> names = new ArrayList<String>(blocks.length);
            for (int i = 0; i < blocks.length; i++) {
                String norm = normalizeResourceId(blocks[i].id);
                if (norm != null) {
                    names.add(norm);
                }
            }
            map.reconcileBlocks(names);

            for (int i = 0; i < blocks.length; i++) {
                BlockDef17 e = blocks[i];
                String norm = normalizeResourceId(e.id);
                if (norm == null || invokeBool1(h.regContainsKey, blkReg, norm)) {
                    continue;
                }
                int numId = allocateFreeBlockId(map.blockId(norm), used);
                if (numId < 0) {
                    diag.error("MC17_BLOCK_ID_EXHAUSTED", "Exhausted 1.7.10 block IDs at " + norm);
                    break;
                }
                boolean opaque = (e.flags & BLK_FLAG_OPAQUE) != 0 && e.renderLayer == 0;
                int pass = e.renderLayer == RENDER_LAYER_TRANSLUCENT ? 1 : 0;
                Object mat = (e.renderLayer == RENDER_LAYER_TRANSLUCENT && h.matGlass != null) ? h.matGlass : h.matRock;
                if (mat == null) {
                    diag.warn("MC17_MAT_MISSING", "Material.rock unavailable; skipping " + norm);
                    continue;
                }
                Object blk = ctor.newInstance(mat, Integer.valueOf(e.defId), Boolean.valueOf(opaque), Integer.valueOf(pass));
                configureProxyBlock(blk, e, norm);
                h.regAddObject.invoke(blkReg, numId, norm, blk);
                used.add(Integer.valueOf(numId));
                map.bindBlock(e.defId, numId, blk);
                blockBindings.put(Integer.valueOf(e.defId), new RegisteredBinding(e.defId, norm, numId, blk));
                blockObjToDefId.put(blk, Integer.valueOf(e.defId));
                registeredBlockCount++;
            }
            blocksRegistered = true;
            if (registeredBlockCount > 0) {
                diag.info("MC17_BLOCKS_REGISTERED", "Registered " + registeredBlockCount + " proxy blocks");
            }
        } catch (Throwable t) {
            reportInvokeError("onRegisterBlocks", t);
        }
    }

    private void configureProxyBlock(Object blk, BlockDef17 e, String normId) throws Throwable {
        if (Float.isFinite(e.hardness) && h.blkSetHardness != null) {
            h.blkSetHardness.invoke(blk, e.hardness);
        }
        if (Float.isFinite(e.blastRes) && h.blkSetResistance != null) {
            h.blkSetResistance.invoke(blk, e.blastRes);
        }
        if (e.lightLevel > 0 && h.blkSetLightLevel != null) {
            h.blkSetLightLevel.invoke(blk, Math.min(15, e.lightLevel) / 15.0f);
        }
        if (h.blkSetBlockName != null) {
            h.blkSetBlockName.invoke(blk, normId.replace(':', '.'));
        }
        if (h.blkSetTexName != null) {
            h.blkSetTexName.invoke(blk, normId);
        }
        if (e.shapeBox != null && e.shapeBox.length == 6 && h.blkSetBounds != null) {
            double[] s = e.shapeBox;
            h.blkSetBounds.invoke(
                blk,
                (float) (s[0] / 16.0d), (float) (s[1] / 16.0d), (float) (s[2] / 16.0d),
                (float) (s[3] / 16.0d), (float) (s[4] / 16.0d), (float) (s[5] / 16.0d));
            MarrowBridge.registerBlockShape(e.defId, s[0], s[1], s[2], s[3], s[4], s[5]);
        }
        if (h.tabBlock != null && h.blkSetCreativeTab != null) {
            h.blkSetCreativeTab.invoke(blk, h.tabBlock);
        }
    }

    @Override
    public synchronized void onRegisterItems(ClassLoader cl) {
        if (itemsRegistered) {
            return;
        }
        ClassLoader use = loader != null ? loader : cl;
        if (use == null) {
            use = MinecraftAdapter17.class.getClassLoader();
        }
        this.loader = use;
        ensureHandles(use);
        Object itemReg = readStaticObj(h.itemRegistryGet);
        ItemDef88[] items = rt.itemDefs();
        if (itemReg != null && h.regAddObject != null && h.regContainsId != null
            && (!blockBindings.isEmpty() || items.length > 0)) {
            try {
                WorldIdMap17 map = rt.worldIdMap17();
                if (!blockBindings.isEmpty() && h.clsBlock != null) {
                    if (proxyBlockItemClass == null) {
                        byte[] bytes = generateProxyBlockItem17(symbols);
                        if (bytes != null) {
                            proxyBlockItemClass = defineClass(use, "com.marrow.hostcore.MarrowProxyBlockItem17", bytes);
                        }
                    }
                    Constructor<?> biCtor = proxyBlockItemClass != null
                        ? proxyBlockItemClass.getConstructor(h.clsBlock, int.class)
                        : null;
                    if (biCtor != null) {
                        for (RegisteredBinding b : blockBindings.values()) {
                            if (b.name == null || invokeBoolInt(h.regContainsId, itemReg, b.numericId)) {
                                continue;
                            }
                            Object bi = biCtor.newInstance(b.obj, Integer.valueOf(b.defId));
                            h.regAddObject.invoke(itemReg, b.numericId, b.name, bi);
                            map.bindItem(b.defId, b.numericId, bi);
                            itemBindings.put(Integer.valueOf(b.defId), new RegisteredBinding(b.defId, b.name, b.numericId, bi));
                            itemHashToObj.put(Long.valueOf(Xxh64.hash(b.name)), bi);
                            itemObjToName.put(bi, b.name);
                            registeredItemCount++;
                        }
                    }
                }
                if (items.length > 0) {
                    if (proxyItemClass == null) {
                        byte[] bytes = generateProxyItem17(symbols);
                        if (bytes != null) {
                            proxyItemClass = defineClass(use, "com.marrow.hostcore.MarrowProxyItem17", bytes);
                        }
                    }
                    Constructor<?> itCtor = proxyItemClass != null
                        ? proxyItemClass.getConstructor(int.class, boolean.class)
                        : null;
                    if (itCtor != null) {
                        Set<Integer> used = collectOccupiedIds(null, itemReg, WorldIdMap17.ITEM_ID_MIN, WorldIdMap17.ITEM_ID_MAX);
                        for (int i = 0; i < items.length; i++) {
                            ItemDef88 it = items[i];
                            String norm = normalizeResourceId(it.id);
                            if (norm == null || invokeBool1(h.regContainsKey, itemReg, norm)) {
                                continue;
                            }
                            if (it.category == ItemDef88.ITEM_BLOCK_ITEM
                                && blockBindings.containsKey(Integer.valueOf(it.blockId))) {
                                continue;
                            }
                            int numId = allocateFreeItemId(map.itemId(norm), used);
                            if (numId < 0) {
                                diag.error("MC17_ITEM_ID_EXHAUSTED", "Exhausted 1.7.10 item IDs at " + norm);
                                break;
                            }
                            Object obj = itCtor.newInstance(Integer.valueOf(it.defId), Boolean.valueOf(it.hasGlint()));
                            int maxStack = it.maxStack > 0 ? Math.min(64, it.maxStack) : 64;
                            if (h.itemSetMaxStack != null) {
                                h.itemSetMaxStack.invoke(obj, maxStack);
                            }
                            if (it.durability > 0 && h.itemSetMaxDamage != null) {
                                h.itemSetMaxDamage.invoke(obj, it.durability);
                            }
                            if (h.itemSetUnlocName != null) {
                                h.itemSetUnlocName.invoke(obj, norm.replace(':', '.'));
                            }
                            if (h.itemSetTexName != null) {
                                h.itemSetTexName.invoke(obj, norm);
                            }
                            if (h.tabMisc != null && h.itemSetCreativeTab != null) {
                                h.itemSetCreativeTab.invoke(obj, h.tabMisc);
                            }
                            h.regAddObject.invoke(itemReg, numId, norm, obj);
                            used.add(Integer.valueOf(numId));
                            registerItemBinding(it.defId, norm, numId, obj);
                            registeredItemCount++;
                        }
                    }
                }
            } catch (Throwable t) {
                reportInvokeError("onRegisterItems", t);
            }
        }
        itemsRegistered = true;
        indexVanillaItemRegistry();
        registerMrcpRecipesFromClot();
        applyOut(rt.dispatchIfActive(HostAbi.HOOK_REGISTER_CONTENT));
    }

    private Set<Integer> collectOccupiedIds(Object blkReg, Object itemReg, int min, int max) {
        Set<Integer> used = new HashSet<Integer>();
        for (int id = min; id <= max; id++) {
            if ((blkReg != null && invokeBoolInt(h.regContainsId, blkReg, id))
                || (itemReg != null && invokeBoolInt(h.regContainsId, itemReg, id))) {
                used.add(Integer.valueOf(id));
            }
        }
        return used;
    }

    /** Decodes block definitions from an {@code MCNT} v1 section buffer (stride 48). */
    public static BlockDef17[] parseMcntBlocks(byte[] raw) {
        if (raw == null || raw.length < ItemDef88.MCNT_HEADER_AND_DIR_BYTES) {
            return new BlockDef17[0];
        }
        if (Xxh64.le32(raw, 0) != ItemDef88.MCNT_MAGIC
            || Xxh64.le32(raw, 4) != ItemDef88.MCNT_VERSION
            || Xxh64.le32(raw, 12) != ItemDef88.MCNT_TABLE_COUNT) {
            return new BlockDef17[0];
        }
        int hdrFlags = Xxh64.le32(raw, 8);
        long total = Xxh64.le64(raw, 16);
        long poolOff = Integer.toUnsignedLong(Xxh64.le32(raw, 24));
        long poolLen = Integer.toUnsignedLong(Xxh64.le32(raw, 28));
        if (total < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || total > raw.length) {
            return new BlockDef17[0];
        }
        int dirBase = ItemDef88.MCNT_HEADER_BYTES + MCNT_TBL_BLOCK * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        long blkOff = Integer.toUnsignedLong(Xxh64.le32(raw, dirBase));
        long blkCnt = Integer.toUnsignedLong(Xxh64.le32(raw, dirBase + 4));
        int stride = Xxh64.le32(raw, dirBase + 8);
        if (stride != MCNT_BLOCK_STRIDE || blkCnt == 0L || blkCnt > 1_000_000L) {
            return new BlockDef17[0];
        }
        long byteLen = blkCnt * (long) stride;
        if (blkOff < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || blkOff > total || byteLen > total - blkOff) {
            return new BlockDef17[0];
        }
        if (poolLen > 0L && (poolOff < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || poolOff > total || poolLen > total - poolOff)) {
            return new BlockDef17[0];
        }
        int count = (int) blkCnt;
        double[][] shapes = new double[count][];
        if ((hdrFlags & MCNT_CONTENT_FLAG_SHAPES_V1) != 0) {
            long extOff = Integer.toUnsignedLong(Xxh64.le32(raw, ItemDef88.MCNT_HEADER_BYTES + 12));
            if (extOff >= ItemDef88.MCNT_HEADER_AND_DIR_BYTES && extOff + 16L <= total
                && Xxh64.le32(raw, (int) extOff) == MSHP_MAGIC) {
                long sCnt = Integer.toUnsignedLong(Xxh64.le32(raw, (int) extOff + 4));
                int sStride = Xxh64.le32(raw, (int) extOff + 8);
                if (sStride == 16 && sCnt <= count && extOff + 16L + sCnt * 16L <= total) {
                    for (int i = 0; i < (int) sCnt; i++) {
                        int o = (int) extOff + 16 + i * 16;
                        long defIdx = Integer.toUnsignedLong(Xxh64.le32(raw, o));
                        if (defIdx < count) {
                            long packed = Xxh64.le64(raw, o + 8);
                            int x0 = Math.min((int) (packed & 0xFFL), 16);
                            int y0 = Math.min((int) ((packed >>> 8) & 0xFFL), 16);
                            int z0 = Math.min((int) ((packed >>> 16) & 0xFFL), 16);
                            int x1 = 16 - Math.min((int) ((packed >>> 24) & 0xFFL), 16);
                            int y1 = 16 - Math.min((int) ((packed >>> 32) & 0xFFL), 16);
                            int z1 = 16 - Math.min((int) ((packed >>> 40) & 0xFFL), 16);
                            shapes[(int) defIdx] = new double[] {
                                Math.min(x0, x1), Math.min(y0, y1), Math.min(z0, z1),
                                Math.max(x0, x1), Math.max(y0, y1), Math.max(z0, z1)
                            };
                        }
                    }
                }
            }
        }
        int po = (int) poolOff;
        int pl = (int) poolLen;
        BlockDef17[] out = new BlockDef17[count];
        for (int i = 0; i < count; i++) {
            int a = (int) blkOff + i * MCNT_BLOCK_STRIDE;
            int nameOff = Xxh64.le32(raw, a + 8);
            int nameLen = Xxh64.le32(raw, a + 12);
            String id = (nameLen > 0 && nameOff >= 0 && nameOff <= pl && nameLen <= pl - nameOff)
                ? new String(raw, po + nameOff, nameLen, StandardCharsets.UTF_8)
                : "";
            out[i] = new BlockDef17(
                i,
                Xxh64.le64(raw, a),
                id,
                Float.intBitsToFloat(Xxh64.le32(raw, a + 16)),
                Float.intBitsToFloat(Xxh64.le32(raw, a + 20)),
                raw[a + 24] & 0xFF,
                raw[a + 26] & 0xFF,
                Xxh64.le32(raw, a + 32),
                shapes[i]);
        }
        return out;
    }

    // -----------------------------------------------------------------------
    // MRCP v2 recipe registration (CraftingManager / FurnaceRecipes)
    // -----------------------------------------------------------------------

    /**
     * Reads {@code SECT_RECIPE_GRAPH} ({@code 11}, {@code MRCP} v2) from the runtime or mounted
     * {@code .clot} files and registers shaped, shapeless, and smelting recipes.
     */
    public synchronized RecipeLoadResult registerMrcpRecipesFromClot() {
        byte[] raw = readClotSectionBytes(SECT_RECIPE_GRAPH);
        if (raw == null || raw.length == 0) {
            return new RecipeLoadResult(0, 0, 0, 0, 0);
        }
        if (raw.length >= MRCP_HEADER_BYTES && lastMrcpDigest != null
            && Blake3.constantTimeEquals(lastMrcpDigest, 0, raw, MRCP_DIGEST_OFF, Blake3.DIGEST_LEN)) {
            return new RecipeLoadResult(0, 0, 0, 0, 0);
        }
        try {
            RecipeRegistrar17 registrar = recipeRegistrarOverride != null
                ? recipeRegistrarOverride
                : new VanillaRecipeRegistrar17();
            RecipeLoadResult res = registerMrcpRecipes(raw, registrar);
            lastMrcpDigest = Arrays.copyOfRange(raw, MRCP_DIGEST_OFF, MRCP_DIGEST_OFF + Blake3.DIGEST_LEN);
            diag.info(
                "MC17_MRCP_LOADED",
                "MRCP v2 recipes=" + res.totalRecipes + " shaped=" + res.shapedRegistered
                    + " shapeless=" + res.shapelessRegistered + " smelting=" + res.smeltingRegistered
                    + " skipped=" + res.skipped);
            return res;
        } catch (IllegalArgumentException e) {
            diag.error("MC17_MRCP_INVALID", "Rejected MRCP v2 section: " + e.getMessage());
            return new RecipeLoadResult(0, 0, 0, 0, 0);
        }
    }

    /**
     * Validates (including BLAKE3-256 digest) an {@code MRCP} v2 ({@code "MRC2"}) blob matching
     * {@code packages/game/craft/mrcp_loader.blood} and registers all 1.7.10-compatible shaped,
     * shapeless, and smelting recipes through {@code registrar}.
     */
    public static RecipeLoadResult registerMrcpRecipes(byte[] raw, RecipeRegistrar17 registrar) {
        Objects.requireNonNull(registrar, "registrar");
        if (raw == null || raw.length < MRCP_HEADER_BYTES) {
            throw new IllegalArgumentException("MRCP v2 blob truncated (< 128 bytes)");
        }
        if (Xxh64.le32(raw, 0) != MRCP_MAGIC) {
            throw new IllegalArgumentException("MRCP v2 bad magic");
        }
        if (Xxh64.le32(raw, 4) != MRCP_VERSION) {
            throw new IllegalArgumentException("MRCP v2 bad version: " + Xxh64.le32(raw, 4));
        }
        int recipesCnt = Xxh64.le32(raw, 8);
        int flags = Xxh64.le32(raw, 12);
        long total = Xxh64.le64(raw, 16);
        if (total < MRCP_HEADER_BYTES || (total & (MRCP_ALIGN_BYTES - 1L)) != 0L) {
            throw new IllegalArgumentException("MRCP v2 malformed total length: " + total);
        }
        if (raw.length < total) {
            throw new IllegalArgumentException("MRCP v2 truncated: have " + raw.length + ", need " + total);
        }
        if (raw.length > total) {
            throw new IllegalArgumentException("MRCP v2 trailing bytes: have " + raw.length + ", need " + total);
        }
        if (flags != MRCP_FLAG_BLAKE3 || Xxh64.le32(raw, 84) != 0 || Xxh64.le64(raw, 88) != 0L) {
            throw new IllegalArgumentException("MRCP v2 malformed flags or reserved header bytes");
        }
        Blake3.Hasher hasher = new Blake3.Hasher();
        hasher.update(raw, 0, MRCP_DIGEST_OFF);
        if (raw.length > MRCP_HEADER_BYTES) {
            hasher.update(raw, MRCP_HEADER_BYTES, raw.length - MRCP_HEADER_BYTES);
        }
        byte[] digest = hasher.digest();
        if (!Blake3.constantTimeEquals(digest, 0, raw, MRCP_DIGEST_OFF, Blake3.DIGEST_LEN)) {
            throw new IllegalArgumentException("MRCP v2 BLAKE3-256 digest mismatch");
        }

        long ingsCnt = Integer.toUnsignedLong(Xxh64.le32(raw, 24));
        long outsCnt = Integer.toUnsignedLong(Xxh64.le32(raw, 28));
        long recipesOff = Integer.toUnsignedLong(Xxh64.le32(raw, 32));
        long ingsOff = Integer.toUnsignedLong(Xxh64.le32(raw, 36));
        long outsOff = Integer.toUnsignedLong(Xxh64.le32(raw, 40));
        long patternsOff = Integer.toUnsignedLong(Xxh64.le32(raw, 44));
        long patternsCnt = Integer.toUnsignedLong(Xxh64.le32(raw, 48));
        long recCntU = Integer.toUnsignedLong(recipesCnt);

        checkMrcpSpan(recipesOff, recCntU, MRCP_RECIPE_STRIDE, total, "recipes");
        checkMrcpSpan(ingsOff, ingsCnt, MRCP_INGREDIENT_STRIDE, total, "ingredients");
        checkMrcpSpan(outsOff, outsCnt, MRCP_OUTPUT_STRIDE, total, "outputs");
        checkMrcpSpan(patternsOff, patternsCnt, MRCP_PATTERN_STRIDE, total, "patterns");

        int shaped = 0;
        int shapeless = 0;
        int smelting = 0;
        int skipped = 0;

        for (int i = 0; i < (int) recCntU; i++) {
            int ro = (int) recipesOff + i * MRCP_RECIPE_STRIDE;
            int recipeId = Xxh64.le32(raw, ro);
            int rtype = raw[ro + 14] & 0xFF;
            long inOff = Integer.toUnsignedLong(Xxh64.le32(raw, ro + 32));
            int inLen = (raw[ro + 36] & 0xFF) | ((raw[ro + 37] & 0xFF) << 8);
            int outLen = (raw[ro + 38] & 0xFF) | ((raw[ro + 39] & 0xFF) << 8);
            long outOff = Integer.toUnsignedLong(Xxh64.le32(raw, ro + 40));
            int patternIdx = Xxh64.le32(raw, ro + 44);
            long xpX1000 = Integer.toUnsignedLong(Xxh64.le32(raw, ro + 56));

            if (outLen <= 0 || outOff + outLen > outsCnt || inOff + inLen > ingsCnt) {
                throw new IllegalArgumentException("MRCP v2 recipe " + i + " span out of bounds");
            }
            int oo = (int) outsOff + (int) outOff * MRCP_OUTPUT_STRIDE;
            long outKey = Xxh64.le64(raw, oo);
            long outCountL = Xxh64.le64(raw, oo + 8);
            if (outKey == 0L || outCountL <= 0L) {
                skipped++;
                continue;
            }
            int outCount = (int) Math.min((long) MAX_RECIPE_STACK_COUNT, outCountL);

            if (rtype == MRCP_TYPE_SHAPED) {
                long patIdxU = Integer.toUnsignedLong(patternIdx);
                if (patternIdx == MRCP_NO_PATTERN || patIdxU >= patternsCnt) {
                    skipped++;
                    continue;
                }
                int po = (int) patternsOff + patternIdx * MRCP_PATTERN_STRIDE;
                int gw = raw[po] & 0xFF;
                int gh = raw[po + 1] & 0xFF;
                int tagMask = (raw[po + 4] & 0xFF) | ((raw[po + 5] & 0xFF) << 8);
                if (gw < 1 || gw > 3 || gh < 1 || gh > 3) {
                    throw new IllegalArgumentException("MRCP v2 invalid shaped grid " + gw + "x" + gh);
                }
                int cellsN = gw * gh;
                boolean hasTag = false;
                long[] cells = new long[cellsN];
                for (int c = 0; c < cellsN; c++) {
                    if ((tagMask & (1 << c)) != 0) {
                        hasTag = true;
                        break;
                    }
                    cells[c] = Xxh64.le64(raw, po + 8 + c * 8);
                }
                if (!hasTag && registrar.addShaped(recipeId, gw, gh, cells, outKey, outCount)) {
                    shaped++;
                } else {
                    skipped++;
                }
            } else if (rtype == MRCP_TYPE_SHAPELESS) {
                if (inLen == 0) {
                    skipped++;
                    continue;
                }
                long[] inputs = new long[inLen];
                boolean ok = true;
                for (int k = 0; k < inLen; k++) {
                    int io = (int) ingsOff + ((int) inOff + k) * MRCP_INGREDIENT_STRIDE;
                    int iflags = raw[io + 16] & 0xFF;
                    if ((iflags & MRCP_ING_FLAG_IS_TAG) != 0) {
                        ok = false;
                        break;
                    }
                    long key = Xxh64.le64(raw, io);
                    if (key == 0L) {
                        ok = false;
                        break;
                    }
                    inputs[k] = key;
                }
                if (ok && registrar.addShapeless(recipeId, inputs, outKey, outCount)) {
                    shapeless++;
                } else {
                    skipped++;
                }
            } else if (rtype == MRCP_TYPE_SMELTING) {
                if (inLen <= 0) {
                    skipped++;
                    continue;
                }
                int io = (int) ingsOff + (int) inOff * MRCP_INGREDIENT_STRIDE;
                int iflags = raw[io + 16] & 0xFF;
                long inKey = Xxh64.le64(raw, io);
                if ((iflags & MRCP_ING_FLAG_IS_TAG) != 0 || inKey == 0L) {
                    skipped++;
                    continue;
                }
                float xp = (float) xpX1000 / 1000.0f;
                if (registrar.addSmelting(recipeId, inKey, outKey, outCount, xp)) {
                    smelting++;
                } else {
                    skipped++;
                }
            } else {
                skipped++;
            }
        }

        return new RecipeLoadResult((int) recCntU, shaped, shapeless, smelting, skipped);
    }

    private static void checkMrcpSpan(long off, long count, int stride, long total, String label) {
        if (count == 0L) {
            if (off != 0L && (off < MRCP_HEADER_BYTES || (off & (MRCP_ALIGN_BYTES - 1L)) != 0L || off > total)) {
                throw new IllegalArgumentException("MRCP v2 empty " + label + " offset invalid: " + off);
            }
            return;
        }
        if (count > 1_000_000L || off < MRCP_HEADER_BYTES || (off & (MRCP_ALIGN_BYTES - 1L)) != 0L) {
            throw new IllegalArgumentException("MRCP v2 " + label + " span misaligned or too large");
        }
        long bytes = count * (long) stride;
        if (off > total || bytes > total - off) {
            throw new IllegalArgumentException("MRCP v2 " + label + " span out of bounds");
        }
    }

    private final class VanillaRecipeRegistrar17 implements RecipeRegistrar17 {
        @Override
        @SuppressWarnings("unchecked")
        public boolean addShaped(int recipeId, int width, int height, long[] cellItemHashes, long outItemHash, int outCount) {
            if (h.craftGetInstance == null || h.craftGetRecipeList == null
                || h.shapedRecipeCtor == null || h.clsItemStack == null) {
                logOnce("craftShaped", "CraftingManager/ShapedRecipes handles not mapped in SymbolTable");
                return false;
            }
            Object outItem = resolveItemByHash(outItemHash);
            if (outItem == null) {
                return false;
            }
            Object outStack = constructItemStack(outItem, outCount, 0);
            if (outStack == null) {
                return false;
            }
            Object gridArr = Array.newInstance(h.clsItemStack, cellItemHashes.length);
            for (int i = 0; i < cellItemHashes.length; i++) {
                long ih = cellItemHashes[i];
                if (ih == 0L) {
                    continue;
                }
                Object inItem = resolveItemByHash(ih);
                if (inItem == null) {
                    return false;
                }
                Object inStack = constructItemStack(inItem, 1, 0);
                if (inStack == null) {
                    return false;
                }
                Array.set(gridArr, i, inStack);
            }
            try {
                Object mgr = h.craftGetInstance.invoke();
                Object listObj = mgr != null ? h.craftGetRecipeList.invoke(mgr) : null;
                if (!(listObj instanceof List)) {
                    return false;
                }
                Object recipe = h.shapedRecipeCtor.invoke(width, height, gridArr, outStack);
                ((List<Object>) listObj).add(recipe);
                return true;
            } catch (Throwable t) {
                reportInvokeErrorOnce("addShaped", t);
                return false;
            }
        }

        @Override
        @SuppressWarnings("unchecked")
        public boolean addShapeless(int recipeId, long[] inputItemHashes, long outItemHash, int outCount) {
            if (h.craftGetInstance == null || h.craftGetRecipeList == null || h.shapelessRecipeCtor == null) {
                logOnce("craftShapeless", "CraftingManager/ShapelessRecipes handles not mapped in SymbolTable");
                return false;
            }
            Object outItem = resolveItemByHash(outItemHash);
            if (outItem == null) {
                return false;
            }
            Object outStack = constructItemStack(outItem, outCount, 0);
            if (outStack == null) {
                return false;
            }
            List<Object> inputs = new ArrayList<Object>(inputItemHashes.length);
            for (int i = 0; i < inputItemHashes.length; i++) {
                Object inItem = resolveItemByHash(inputItemHashes[i]);
                if (inItem == null) {
                    return false;
                }
                Object inStack = constructItemStack(inItem, 1, 0);
                if (inStack == null) {
                    return false;
                }
                inputs.add(inStack);
            }
            try {
                Object mgr = h.craftGetInstance.invoke();
                Object listObj = mgr != null ? h.craftGetRecipeList.invoke(mgr) : null;
                if (!(listObj instanceof List)) {
                    return false;
                }
                Object recipe = h.shapelessRecipeCtor.invoke(outStack, inputs);
                ((List<Object>) listObj).add(recipe);
                return true;
            } catch (Throwable t) {
                reportInvokeErrorOnce("addShapeless", t);
                return false;
            }
        }

        @Override
        public boolean addSmelting(int recipeId, long inputItemHash, long outItemHash, int outCount, float experience) {
            if (h.furnaceSmelting == null || h.furnaceAddSmelting == null) {
                logOnce("furnaceSmelt", "FurnaceRecipes handles not mapped in SymbolTable");
                return false;
            }
            Object inItem = resolveItemByHash(inputItemHash);
            Object outItem = resolveItemByHash(outItemHash);
            if (inItem == null || outItem == null) {
                return false;
            }
            Object inStack = constructItemStack(inItem, 1, 0);
            Object outStack = constructItemStack(outItem, outCount, 0);
            if (inStack == null || outStack == null) {
                return false;
            }
            try {
                Object mgr = h.furnaceSmelting.invoke();
                if (mgr == null) {
                    return false;
                }
                h.furnaceAddSmelting.invoke(mgr, inStack, outStack, experience);
                return true;
            } catch (Throwable t) {
                reportInvokeErrorOnce("addSmelting", t);
                return false;
            }
        }
    }

    // -----------------------------------------------------------------------
    // HostCoreRuntime ServerCommandListener & ClientCommandListener
    // -----------------------------------------------------------------------

    @Override
    public void onValidatedInventoryCommand(ValidatedCommand cmd) {
        if (cmd == null || !cmd.isAccepted()) {
            return;
        }
        Object player = trackedPlayers.get(Long.valueOf(cmd.playerEntityId()));
        if (player == null) {
            diag.warn("MC17_INV_PLAYER_MISS", "No tracked EntityPlayerMP for entityId=" + cmd.playerEntityId());
            return;
        }
        Object stack = null;
        if (!cmd.isEmptyStack()) {
            stack = rt.componentBridge().decodeStack(cmd.itemHash(), cmd.count(), cmd.metaId(), stackSerializer);
            if (stack == null) {
                diag.warn(
                    "MC17_INV_DECODE_FAIL",
                    "Refusing inventory mutation opcode=" + cmd.opcode()
                        + " player=" + cmd.playerEntityId() + " metaId=" + cmd.metaId());
                return;
            }
        }
        Object inv = readObjField(h.playerInventory, player);
        int op = cmd.opcode();
        if (op == HostAbi.CMD_SET_PLAYER_SLOT) {
            int slot = cmd.slot();
            if (inv == null) {
                return;
            }
            if (slot >= 0 && slot < 36) {
                Object[] main = asObjectArray(readObjField(h.invMain, inv));
                if (main != null && slot < main.length) {
                    main[slot] = stack;
                }
            } else if (slot >= 36 && slot < 40) {
                Object[] armor = asObjectArray(readObjField(h.invArmor, inv));
                int idx = slot - 36;
                if (armor != null && idx < armor.length) {
                    armor[idx] = stack;
                }
            } else {
                diag.warn("MC17_INV_OFFHAND_UNSUPPORTED", "1.7.10 has no offhand slot (slot=" + slot + ")");
            }
        } else if (op == HostAbi.CMD_SET_CARRIED) {
            if (inv != null && h.invCarriedSet != null) {
                writeObjField(h.invCarriedSet, inv, stack);
            }
        } else if (op == HostAbi.CMD_DROP_ITEM) {
            if (stack != null && h.playerDropItem != null) {
                try {
                    h.playerDropItem.invoke(player, stack, false);
                } catch (Throwable t) {
                    reportInvokeErrorOnce("playerDropItem", t);
                }
            } else if (stack != null) {
                logOnce("playerDropItem", "EntityPlayer.dropPlayerItemWithRandomChoice not mapped in SymbolTable");
            }
        }
    }

    @Override
    public boolean onServerCommand(int opcode, int flags, byte[] payload, int offset, int length) {
        Object srv = activeServer();
        switch (opcode) {
            case HostAbi.CMD_SET_BLOCK: {
                if (length < 20) {
                    return false;
                }
                final int dim = Xxh64.le32(payload, offset);
                final int x = Xxh64.le32(payload, offset + 4);
                final int y = Xxh64.le32(payload, offset + 8);
                final int z = Xxh64.le32(payload, offset + 12);
                final int stateId = Xxh64.le32(payload, offset + 16);
                final String bid = length > 20
                    ? trimNull(new String(payload, offset + 20, length - 20, StandardCharsets.UTF_8))
                    : null;
                if (srv != null) {
                    setBlockOnServer(srv, dim, x, y, z, stateId, bid);
                } else {
                    serverTasks.add(new ServerTask() {
                        @Override public void run(Object s) { setBlockOnServer(s, dim, x, y, z, stateId, bid); }
                    });
                }
                return true;
            }
            case HostAbi.CMD_BLOCK_BATCH: {
                if (length < 16) {
                    return false;
                }
                final int dim = Xxh64.le32(payload, offset);
                int rawN = Xxh64.le32(payload, offset + 4);
                final int n = rawN > 0 ? Math.min(rawN, (length - 16) / 16) : 0;
                if (n <= 0) {
                    return true;
                }
                final int[] xs = new int[n];
                final int[] ys = new int[n];
                final int[] zs = new int[n];
                final int[] ids = new int[n];
                for (int i = 0; i < n; i++) {
                    int o = offset + 16 + i * 16;
                    long bp = Xxh64.le64(payload, o);
                    xs[i] = WorldEventGate.unpackX(bp);
                    ys[i] = WorldEventGate.unpackY(bp);
                    zs[i] = WorldEventGate.unpackZ(bp);
                    ids[i] = Xxh64.le32(payload, o + 8);
                }
                if (srv != null) {
                    for (int i = 0; i < n; i++) {
                        setBlockOnServer(srv, dim, xs[i], ys[i], zs[i], ids[i], null);
                    }
                } else {
                    serverTasks.add(new ServerTask() {
                        @Override
                        public void run(Object s) {
                            for (int i = 0; i < n; i++) {
                                setBlockOnServer(s, dim, xs[i], ys[i], zs[i], ids[i], null);
                            }
                        }
                    });
                }
                return true;
            }
            case HostAbi.CMD_TELEPORT: {
                if (length < 40) {
                    return false;
                }
                final double x = Double.longBitsToDouble(Xxh64.le64(payload, offset));
                final double y = Double.longBitsToDouble(Xxh64.le64(payload, offset + 8));
                final double z = Double.longBitsToDouble(Xxh64.le64(payload, offset + 16));
                final int dim = Xxh64.le32(payload, offset + 24);
                final float yaw = Float.intBitsToFloat(Xxh64.le32(payload, offset + 28));
                final float pitch = Float.intBitsToFloat(Xxh64.le32(payload, offset + 32));
                final int playerId = Xxh64.le32(payload, offset + 36);
                if (srv != null) {
                    teleportOnServer(srv, x, y, z, dim, yaw, pitch, playerId);
                } else {
                    serverTasks.add(new ServerTask() {
                        @Override
                        public void run(Object s) {
                            teleportOnServer(s, x, y, z, dim, yaw, pitch, playerId);
                        }
                    });
                }
                return true;
            }
            case HostAbi.CMD_EXEC: {
                String raw = trimNull(new String(payload, offset, length, StandardCharsets.UTF_8));
                final String cmd = raw.startsWith("/") ? raw.substring(1) : raw;
                if (cmd.isEmpty()) {
                    return true;
                }
                if (srv != null) {
                    execServerCommand(srv, cmd);
                } else if (mc != null) {
                    sendClientChat(mc, "/" + cmd, true);
                } else {
                    serverTasks.add(new ServerTask() {
                        @Override public void run(Object s) { execServerCommand(s, cmd); }
                    });
                }
                return true;
            }
            case HostAbi.CMD_CONSUME_HELD: {
                if (length < 8) {
                    return false;
                }
                int count = Xxh64.le32(payload, offset);
                int hand = Xxh64.le32(payload, offset + 4);
                if (hand != 0) {
                    diag.warn("MC17_OFFHAND_CONSUME", "Ignoring CMD_CONSUME_HELD for offhand=" + hand);
                    return true;
                }
                if (count > 0 && srv != null) {
                    consumeHeldOnServer(srv, count);
                }
                return true;
            }
            default:
                return false;
        }
    }

    @Override
    public boolean onClientCommand(int opcode, int flags, byte[] payload, int offset, int length) {
        switch (opcode) {
            case HostAbi.CMD_CHAT:
                sendClientChat(mc, new String(payload, offset, length, StandardCharsets.UTF_8), false);
                return true;
            case HostAbi.CMD_CURSOR:
                setCursorGrab((flags & 1) == 0);
                return true;
            case HostAbi.CMD_OPEN_SCREEN: {
                int sid = length >= 4
                    ? ((payload[offset + 2] & 0xFF) | ((payload[offset + 3] & 0xFF) << 8))
                    : (flags != 0 ? 1 : 0);
                activeScreenId = sid;
                setCursorGrab(sid == 0);
                return true;
            }
            case HostAbi.CMD_SELECT_HOTBAR: {
                if (length < 4) {
                    return false;
                }
                int slot = Xxh64.le32(payload, offset);
                if (slot >= 0 && slot <= 8) {
                    lastHotbarSlot = slot;
                    selectHotbar(mc, slot);
                }
                return true;
            }
            case HostAbi.CMD_CLIPBOARD: {
                if (length >= 4 && payload[offset] == 1 && h.guiSetClipboard != null) {
                    String text = new String(payload, offset + 4, length - 4, StandardCharsets.UTF_8);
                    try {
                        h.guiSetClipboard.invoke(text);
                    } catch (Throwable t) {
                        reportInvokeErrorOnce("guiSetClipboard", t);
                    }
                }
                return true;
            }
            default:
                return false;
        }
    }

    private void drainServerTasks(Object server) {
        if (server == null) {
            return;
        }
        int n = 0;
        ServerTask task;
        while (n < 256 && (task = serverTasks.poll()) != null) {
            try {
                task.run(server);
            } catch (Throwable t) {
                reportInvokeError("serverTask", t);
            }
            n++;
        }
    }

    private void setBlockOnServer(Object server, int dim, int x, int y, int z, int stateOrDefId, String blockName) {
        if (server == null || h.srvWorldForDim == null || h.worldSetBlock == null) {
            return;
        }
        ClassLoader cl = server.getClass().getClassLoader();
        Object block = resolveBlockForPlacement(stateOrDefId, blockName, cl);
        if (block == null) {
            return;
        }
        try {
            Object world = h.srvWorldForDim.invoke(server, dim);
            if (world == null) {
                return;
            }
            h.worldSetBlock.invoke(world, x, y, z, block, 0, 3);
            blocksPlacedCount++;
        } catch (Throwable t) {
            reportInvokeErrorOnce("worldSetBlock", t);
        }
    }

    private void execServerCommand(Object server, String cmd) {
        if (server == null || cmd == null || cmd.isEmpty()
            || h.srvGetCommandManager == null || h.cmdExecute == null) {
            return;
        }
        try {
            Object mgr = h.srvGetCommandManager.invoke(server);
            if (mgr != null) {
                h.cmdExecute.invoke(mgr, server, cmd);
            }
        } catch (Throwable t) {
            reportInvokeErrorOnce("cmdExecute", t);
        }
    }

    private void teleportOnServer(
        Object server, double x, double y, double z, int dim, float yaw, float pitch, int playerId
    ) {
        if (server == null || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return;
        }
        Object cfgMgr = invokeObj0(h.srvGetConfigManager, server);
        if (cfgMgr == null) {
            return;
        }
        Object player = playerId != 0 ? trackedPlayers.get(Long.valueOf(Integer.toUnsignedLong(playerId))) : null;
        if (player == null) {
            List<?> list = asList(readObjField(h.scmPlayerList, cfgMgr));
            if (list == null || list.isEmpty()) {
                return;
            }
            player = list.get(0);
        }
        if (player == null) {
            return;
        }
        int curDim = readWorldDimId(readObjField(h.entWorldObj, player));
        if (curDim != dim && h.scmTransferDim != null) {
            try {
                h.scmTransferDim.invoke(cfgMgr, player, dim);
            } catch (Throwable t) {
                reportInvokeErrorOnce("scmTransferDim", t);
            }
        }
        float yRot = Float.isFinite(yaw) ? yaw : readFloatField(h.entYaw, player, 0.0f);
        float xRot = Float.isFinite(pitch)
            ? Math.max(-90.0f, Math.min(90.0f, pitch))
            : readFloatField(h.entPitch, player, 0.0f);
        Object netHandler = readObjField(h.mpNetHandler, player);
        if (netHandler != null && h.netSetPlayerLoc != null) {
            try {
                h.netSetPlayerLoc.invoke(netHandler, x, y, z, yRot, xRot);
                return;
            } catch (Throwable t) {
                reportInvokeErrorOnce("netSetPlayerLoc", t);
            }
        }
        if (h.mpSetPosAndUpdate != null) {
            try {
                h.mpSetPosAndUpdate.invoke(player, x, y, z);
            } catch (Throwable t) {
                reportInvokeErrorOnce("mpSetPosAndUpdate", t);
            }
        }
    }

    private void consumeHeldOnServer(Object server, int count) {
        List<?> players = readOnlinePlayers(server);
        if (players == null || players.isEmpty()) {
            return;
        }
        Object player = players.get(0);
        if (player == null) {
            return;
        }
        Object inv = readObjField(h.playerInventory, player);
        if (inv == null) {
            return;
        }
        int slot = readIntField(h.invCurrentItem, inv, 0);
        Object[] main = asObjectArray(readObjField(h.invMain, inv));
        if (main == null || slot < 0 || slot >= main.length || main[slot] == null) {
            return;
        }
        int cur = readIntField(h.stackSize, main[slot], 0);
        int next = cur - count;
        if (next <= 0) {
            main[slot] = null;
        } else if (h.stackSizeSet != null) {
            writeIntField(h.stackSizeSet, main[slot], next);
        }
    }

    private void sendClientChat(Object mcInst, String msg, boolean asCommand) {
        if (mcInst == null || msg == null) {
            return;
        }
        Object player = readObjField(h.mcThePlayer, mcInst);
        if (player == null) {
            return;
        }
        if (asCommand) {
            if (h.clientPlayerSendChat != null) {
                invokeVoid1(h.clientPlayerSendChat, player, msg, "clientPlayerSendChat");
            }
        } else if (h.chatTextCtor != null && h.playerSpAddChat != null) {
            try {
                Object comp = h.chatTextCtor.invoke(msg);
                if (comp != null) {
                    h.playerSpAddChat.invoke(player, comp);
                }
            } catch (Throwable t) {
                reportInvokeErrorOnce("playerSpAddChat", t);
            }
        }
    }

    private void selectHotbar(Object mcInst, int slot) {
        if (mcInst == null || slot < 0 || slot > 8) {
            return;
        }
        Object player = readObjField(h.mcThePlayer, mcInst);
        Object inv = player != null ? readObjField(h.playerInventory, player) : null;
        if (inv != null && h.invCurrentItemSet != null) {
            writeIntField(h.invCurrentItemSet, inv, slot);
        }
    }

    // -----------------------------------------------------------------------
    // Registry, asset, and entity inspection helpers
    // -----------------------------------------------------------------------

    private Object activeServer() {
        Object inst = mc;
        if (inst != null && h.mcGetIntegratedServer != null) {
            Object sp = invokeObj0(h.mcGetIntegratedServer, inst);
            if (sp != null) {
                return sp;
            }
        }
        return serverRef;
    }

    private List<?> readOnlinePlayers(Object server) {
        if (server == null || h.srvGetConfigManager == null || h.scmPlayerList == null) {
            return null;
        }
        Object cfg = invokeObj0(h.srvGetConfigManager, server);
        if (cfg == null) {
            return null;
        }
        return asList(readObjField(h.scmPlayerList, cfg));
    }

    private byte[] readClotSectionBytes(int sectIdx) {
        byte[] queried = rt.queryBytes(HostAbi.QUERY_CLOT_SECTION, sectIdx);
        if (queried != null && queried.length > 0) {
            return queried;
        }
        List<Path> clots = rt.activeClotPaths();
        for (int i = 0; i < clots.size(); i++) {
            Path clot = clots.get(i);
            try {
                byte[] sec = HostCoreRuntime.ClotReader.readSection(clot, sectIdx);
                if (sec != null && sec.length > 0) {
                    return sec;
                }
            } catch (IOException | IllegalArgumentException e) {
                diag.warn("MC17_CLOT_SECT_READ_FAIL", "Failed reading section " + sectIdx + " from " + clot + ": " + e.getMessage());
            }
        }
        return null;
    }

    private void indexVanillaItemRegistry() {
        if (itemRegistryIndexed) {
            return;
        }
        Object reg = readStaticObj(h.itemRegistryGet);
        if (!(reg instanceof Iterable<?>) || h.regGetNameForObject == null) {
            return;
        }
        itemRegistryIndexed = true;
        for (Object item : (Iterable<?>) reg) {
            if (item == null) {
                continue;
            }
            Object raw = invokeObj1(h.regGetNameForObject, reg, item);
            if (raw instanceof String) {
                String norm = normalizeResourceId((String) raw);
                if (norm != null) {
                    itemHashToObj.putIfAbsent(Long.valueOf(Xxh64.hash(norm)), item);
                    itemObjToName.putIfAbsent(item, norm);
                }
            }
        }
    }

    private Object resolveItemByHash(long itemHash) {
        Object cached = itemHashToObj.get(Long.valueOf(itemHash));
        if (cached != null) {
            return cached;
        }
        indexVanillaItemRegistry();
        return itemHashToObj.get(Long.valueOf(itemHash));
    }

    private String resolveItemId(Object item) {
        if (item == null) {
            return null;
        }
        ItemIdLookup custom = this.itemIdLookupOverride;
        if (custom != null) {
            return normalizeResourceId(custom.idOf(item));
        }
        String cached = itemObjToName.get(item);
        if (cached != null) {
            return cached;
        }
        Object reg = readStaticObj(h.itemRegistryGet);
        if (reg != null && h.regGetNameForObject != null) {
            Object raw = invokeObj1(h.regGetNameForObject, reg, item);
            if (raw instanceof String) {
                String norm = normalizeResourceId((String) raw);
                if (norm != null) {
                    itemObjToName.put(item, norm);
                    return norm;
                }
            }
        }
        return null;
    }

    private Object readBlockAt(Object world, int x, int y, int z) {
        if (world == null || h.worldGetBlock == null) {
            return null;
        }
        try {
            return h.worldGetBlock.invoke(world, x, y, z);
        } catch (Throwable t) {
            reportInvokeErrorOnce("worldGetBlock", t);
            return null;
        }
    }

    private int lookupBlockDefId(Object blockObj) {
        if (blockObj == null) {
            return 0;
        }
        Integer cached = blockObjToDefId.get(blockObj);
        if (cached != null) {
            return cached.intValue();
        }
        try {
            Field f = blockObj.getClass().getField("marrowDefId");
            int id = f.getInt(blockObj);
            blockObjToDefId.put(blockObj, Integer.valueOf(id));
            return id;
        } catch (NoSuchFieldException notProxy) {
            return 0;
        } catch (IllegalAccessException e) {
            diag.warn("MC17_PROXY_DEFID_ACCESS", "Cannot read marrowDefId on " + blockObj.getClass().getName());
            return 0;
        }
    }

    private int readWorldDimId(Object world) {
        if (world == null) {
            return 0;
        }
        Object provider = readObjField(h.worldProvider, world);
        if (provider == null) {
            return 0;
        }
        return readIntField(h.providerDimId, provider, 0);
    }

    private boolean isWorldRemote(Object world) {
        if (world == null || h.worldIsRemote == null) {
            return false;
        }
        return readBoolField(h.worldIsRemote, world, false);
    }

    private long readEntityId(Object entity) {
        if (entity == null) {
            return 0L;
        }
        int id = invokeInt0(h.entGetEntityId, entity, 0);
        if (id != 0) {
            return Integer.toUnsignedLong(id);
        }
        return Integer.toUnsignedLong(System.identityHashCode(entity));
    }

    private boolean isSneaking(Object entity) {
        if (entity == null || h.entIsSneaking == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(h.entIsSneaking.invoke(entity));
        } catch (Throwable t) {
            reportInvokeErrorOnce("entIsSneaking", t);
            return false;
        }
    }

    private UUID readPlayerUuid(Object player) {
        if (h.entGetUniqueId != null) {
            Object u = invokeObj0(h.entGetUniqueId, player);
            if (u instanceof UUID) {
                return (UUID) u;
            }
        }
        if (h.playerGetGameProfile != null && h.profileGetId != null) {
            Object gp = invokeObj0(h.playerGetGameProfile, player);
            Object u = gp != null ? invokeObj0(h.profileGetId, gp) : null;
            if (u instanceof UUID) {
                return (UUID) u;
            }
        }
        return null;
    }

    private String readPlayerName(Object player, long entityId) {
        if (h.playerGetName != null) {
            Object n = invokeObj0(h.playerGetName, player);
            if (n instanceof String && !((String) n).isEmpty()) {
                return (String) n;
            }
        }
        if (h.playerGetGameProfile != null && h.profileGetName != null) {
            Object gp = invokeObj0(h.playerGetGameProfile, player);
            Object n = gp != null ? invokeObj0(h.profileGetName, gp) : null;
            if (n instanceof String && !((String) n).isEmpty()) {
                return (String) n;
            }
        }
        return "player_" + entityId;
    }

    private int readPlayerGameMode(Object player) {
        Object iiwm = readObjField(h.mpItemInWorldManager, player);
        if (iiwm == null || h.iiwmGetGameType == null) {
            return PlayerInvSync.GAME_MODE_SURVIVAL;
        }
        Object gt = invokeObj0(h.iiwmGetGameType, iiwm);
        if (gt == null || h.gameTypeGetId == null) {
            return PlayerInvSync.GAME_MODE_SURVIVAL;
        }
        int id = invokeInt0(h.gameTypeGetId, gt, 0);
        return (id >= 0 && id <= 3) ? id : PlayerInvSync.GAME_MODE_SURVIVAL;
    }

    @Override
    public byte[] queryAsset(long pathHash) {
        return rt.queryBytes(HostAbi.QUERY_ASSET_BYTES, pathHash);
    }

    @Override
    public byte[] queryClotSection(long sectionId) {
        return rt.queryBytes(HostAbi.QUERY_CLOT_SECTION, sectionId);
    }

    @Override
    public double[] getBlockShapeBox(int defId) {
        Msh2ShapeReader reader = rt.shapeReader();
        if (reader == null) {
            return null;
        }
        double[][] boxes = reader.lookupOutline(defId, Msh2ShapeReader.STATE_DEFAULT);
        if (boxes != null && boxes.length > 0 && boxes[0] != null && boxes[0].length >= 6) {
            double[] b = boxes[0];
            return new double[] {
                b[0] * 16.0d, b[1] * 16.0d, b[2] * 16.0d,
                b[3] * 16.0d, b[4] * 16.0d, b[5] * 16.0d
            };
        }
        return null;
    }

    private void pushServerEvent(int kind, int mods, int a, int b, int c) {
        HostCoreRuntime.encodeEventRecord(serverEventScratch, 0, kind, mods, a, b, c);
        if (!rt.rings().serverEvent.tryPush(serverEventScratch, 0, serverEventScratch.length)) {
            diag.warn("MC17_SERVER_EVENT_FULL", "Dropped server event kind=" + kind);
        }
    }

    private void syncBridgeState() {
        if (installed) {
            MarrowBridge.activeHooksMask = rt.activeHooksMask();
            MarrowBridge.fogOverrideRgba = rt.hostFrame().getInt(HostAbi.HF_OUT_FOG_RGBA);
        }
    }

    private void ensureHandles(ClassLoader cl) {
        if (handlesReady || cl == null) {
            return;
        }
        handlesReady = true;
        h.bindAll(cl);
        if (this.lwjgl == null) {
            this.lwjgl = DefaultLwjgl2Backend.tryCreate(cl, diag, loggedDiagKeys);
        }
    }

    private void logOnce(String key, String message) {
        if (loggedDiagKeys.add(key)) {
            diag.info("MC17_SYM_INFO", message);
        }
    }

    private void reportInvokeError(String site, Throwable t) {
        if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
        }
        diag.warn("MC17_INVOKE_" + site, String.valueOf(t));
    }

    private void reportInvokeErrorOnce(String site, Throwable t) {
        if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
        }
        if (loggedDiagKeys.add("inv:" + site)) {
            diag.warn("MC17_INVOKE_" + site, String.valueOf(t));
        }
    }

    private Object readStaticObj(MethodHandle mh) {
        if (mh == null) {
            return null;
        }
        try {
            return mh.invoke();
        } catch (Throwable t) {
            reportInvokeErrorOnce("staticGet", t);
            return null;
        }
    }

    private Object readObjField(MethodHandle mh, Object target) {
        if (mh == null || target == null) {
            return null;
        }
        try {
            return mh.invoke(target);
        } catch (Throwable t) {
            reportInvokeErrorOnce("fieldGetObj", t);
            return null;
        }
    }

    private int readIntField(MethodHandle mh, Object target, int fallback) {
        if (mh == null || target == null) {
            return fallback;
        }
        try {
            Object v = mh.invoke(target);
            return v instanceof Number ? ((Number) v).intValue() : fallback;
        } catch (Throwable t) {
            reportInvokeErrorOnce("fieldGetInt", t);
            return fallback;
        }
    }

    private float readFloatField(MethodHandle mh, Object target, float fallback) {
        if (mh == null || target == null) {
            return fallback;
        }
        try {
            Object v = mh.invoke(target);
            return v instanceof Number ? ((Number) v).floatValue() : fallback;
        } catch (Throwable t) {
            reportInvokeErrorOnce("fieldGetFloat", t);
            return fallback;
        }
    }

    private double readDoubleField(MethodHandle mh, Object target, double fallback) {
        if (mh == null || target == null) {
            return fallback;
        }
        try {
            Object v = mh.invoke(target);
            return v instanceof Number ? ((Number) v).doubleValue() : fallback;
        } catch (Throwable t) {
            reportInvokeErrorOnce("fieldGetDouble", t);
            return fallback;
        }
    }

    private boolean readBoolField(MethodHandle mh, Object target, boolean fallback) {
        if (mh == null || target == null) {
            return fallback;
        }
        try {
            Object v = mh.invoke(target);
            return v instanceof Boolean ? ((Boolean) v).booleanValue() : fallback;
        } catch (Throwable t) {
            reportInvokeErrorOnce("fieldGetBool", t);
            return fallback;
        }
    }

    private void writeObjField(MethodHandle mh, Object target, Object value) {
        if (mh == null || target == null) {
            return;
        }
        try {
            mh.invoke(target, value);
        } catch (Throwable t) {
            reportInvokeErrorOnce("fieldSetObj", t);
        }
    }

    private void writeIntField(MethodHandle mh, Object target, int value) {
        if (mh == null || target == null) {
            return;
        }
        try {
            mh.invoke(target, value);
        } catch (Throwable t) {
            reportInvokeErrorOnce("fieldSetInt", t);
        }
    }

    private void writeFloatField(MethodHandle mh, Object target, float value) {
        if (mh == null || target == null) {
            return;
        }
        try {
            mh.invoke(target, value);
        } catch (Throwable t) {
            reportInvokeErrorOnce("fieldSetFloat", t);
        }
    }

    private void writeDoubleField(MethodHandle mh, Object target, double value) {
        if (mh == null || target == null) {
            return;
        }
        try {
            mh.invoke(target, value);
        } catch (Throwable t) {
            reportInvokeErrorOnce("fieldSetDouble", t);
        }
    }

    private void writeBoolField(MethodHandle mh, Object target, boolean value) {
        if (mh == null || target == null) {
            return;
        }
        try {
            mh.invoke(target, value);
        } catch (Throwable t) {
            reportInvokeErrorOnce("fieldSetBool", t);
        }
    }

    private void invokeVoid0(MethodHandle mh, Object target, String site) {
        try {
            mh.invoke(target);
        } catch (Throwable t) {
            reportInvokeErrorOnce(site, t);
        }
    }

    private void invokeVoid1(MethodHandle mh, Object target, Object arg, String site) {
        try {
            mh.invoke(target, arg);
        } catch (Throwable t) {
            reportInvokeErrorOnce(site, t);
        }
    }

    private void invokeVoidFloat(MethodHandle mh, Object target, float arg, String site) {
        try {
            mh.invoke(target, arg);
        } catch (Throwable t) {
            reportInvokeErrorOnce(site, t);
        }
    }

    private Object invokeObj0(MethodHandle mh, Object target) {
        if (mh == null || target == null) {
            return null;
        }
        try {
            return mh.invoke(target);
        } catch (Throwable t) {
            reportInvokeErrorOnce("invokeObj0", t);
            return null;
        }
    }

    private Object invokeObj1(MethodHandle mh, Object target, Object arg) {
        if (mh == null || target == null) {
            return null;
        }
        try {
            return mh.invoke(target, arg);
        } catch (Throwable t) {
            reportInvokeErrorOnce("invokeObj1", t);
            return null;
        }
    }

    private Object invokeObjInt(MethodHandle mh, Object target, int arg) {
        if (mh == null || target == null) {
            return null;
        }
        try {
            return mh.invoke(target, arg);
        } catch (Throwable t) {
            reportInvokeErrorOnce("invokeObjInt", t);
            return null;
        }
    }

    private int invokeInt0(MethodHandle mh, Object target, int fallback) {
        if (mh == null || target == null) {
            return fallback;
        }
        try {
            Object v = mh.invoke(target);
            return v instanceof Number ? ((Number) v).intValue() : fallback;
        } catch (Throwable t) {
            reportInvokeErrorOnce("invokeInt0", t);
            return fallback;
        }
    }

    private long invokeLong0(MethodHandle mh, Object target, long fallback) {
        if (mh == null || target == null) {
            return fallback;
        }
        try {
            Object v = mh.invoke(target);
            return v instanceof Number ? ((Number) v).longValue() : fallback;
        } catch (Throwable t) {
            reportInvokeErrorOnce("invokeLong0", t);
            return fallback;
        }
    }

    private float invokeFloat0(MethodHandle mh, Object target, float fallback) {
        if (mh == null || target == null) {
            return fallback;
        }
        try {
            Object v = mh.invoke(target);
            return v instanceof Number ? ((Number) v).floatValue() : fallback;
        } catch (Throwable t) {
            reportInvokeErrorOnce("invokeFloat0", t);
            return fallback;
        }
    }

    private float invokeFloat1(MethodHandle mh, Object target, float arg, float fallback) {
        if (mh == null || target == null) {
            return fallback;
        }
        try {
            Object v = mh.invoke(target, arg);
            return v instanceof Number ? ((Number) v).floatValue() : fallback;
        } catch (Throwable t) {
            reportInvokeErrorOnce("invokeFloat1", t);
            return fallback;
        }
    }

    private boolean invokeBool1(MethodHandle mh, Object target, Object arg) {
        if (mh == null || target == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(mh.invoke(target, arg));
        } catch (Throwable t) {
            reportInvokeErrorOnce("invokeBool1", t);
            return false;
        }
    }

    private boolean invokeBoolInt(MethodHandle mh, Object target, int arg) {
        if (mh == null || target == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(mh.invoke(target, arg));
        } catch (Throwable t) {
            reportInvokeErrorOnce("invokeBoolInt", t);
            return false;
        }
    }

    /** Normalizes a resource ID by prepending {@code "minecraft:"} when no namespace colon is present. */
    public static String normalizeResourceId(String id) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        return id.indexOf(':') < 0 ? ("minecraft:" + id) : id;
    }

    /** Translates an LWJGL 2 DIK scan code to its GLFW key code, or {@code 0} if unmapped. */
    public static int lwjgl2ToGlfw(int dik) {
        return (dik >= 0 && dik < LWJGL2_TO_GLFW.length) ? LWJGL2_TO_GLFW[dik] : 0;
    }

    private static int[] unpackPosArg(Object pos) {
        if (pos instanceof int[]) {
            int[] p = (int[]) pos;
            if (p.length >= 3) {
                return p;
            }
        }
        return new int[] { 0, 0, 0 };
    }

    private static Object[] asObjectArray(Object v) {
        return (v instanceof Object[]) ? (Object[]) v : null;
    }

    private static List<?> asList(Object v) {
        return (v instanceof List<?>) ? (List<?>) v : null;
    }

    private static String trimNull(String s) {
        int z = s.indexOf('\0');
        return z >= 0 ? s.substring(0, z) : s;
    }

    private static boolean isMacOs() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
    }

    private static double lerp(double a, double b, float t) {
        return a + (b - a) * t;
    }

    private static float lerpF(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static double finiteOrZero(double v) {
        return Double.isFinite(v) ? v : 0.0d;
    }

    private static float finiteOrZeroF(float v) {
        return Float.isFinite(v) ? v : 0.0f;
    }

    /** Standard cofactor inversion for a 4x4 column-major matrix (pure Java 8, no JOML). */
    public static boolean invert4x4(float[] m, float[] out) {
        float[] inv = new float[16];
        inv[0] = m[5] * m[10] * m[15] - m[5] * m[11] * m[14] - m[9] * m[6] * m[15]
            + m[9] * m[7] * m[14] + m[13] * m[6] * m[11] - m[13] * m[7] * m[10];
        inv[4] = -m[4] * m[10] * m[15] + m[4] * m[11] * m[14] + m[8] * m[6] * m[15]
            - m[8] * m[7] * m[14] - m[12] * m[6] * m[11] + m[12] * m[7] * m[10];
        inv[8] = m[4] * m[9] * m[15] - m[4] * m[11] * m[13] - m[8] * m[5] * m[15]
            + m[8] * m[7] * m[13] + m[12] * m[5] * m[11] - m[12] * m[7] * m[9];
        inv[12] = -m[4] * m[9] * m[14] + m[4] * m[10] * m[13] + m[8] * m[5] * m[14]
            - m[8] * m[6] * m[13] - m[12] * m[5] * m[10] + m[12] * m[6] * m[9];
        inv[1] = -m[1] * m[10] * m[15] + m[1] * m[11] * m[14] + m[9] * m[2] * m[15]
            - m[9] * m[3] * m[14] - m[13] * m[2] * m[11] + m[13] * m[3] * m[10];
        inv[5] = m[0] * m[10] * m[15] - m[0] * m[11] * m[14] - m[8] * m[2] * m[15]
            + m[8] * m[3] * m[14] + m[12] * m[2] * m[11] - m[12] * m[3] * m[10];
        inv[9] = -m[0] * m[9] * m[15] + m[0] * m[11] * m[13] + m[8] * m[1] * m[15]
            - m[8] * m[3] * m[13] - m[12] * m[1] * m[11] + m[12] * m[3] * m[9];
        inv[13] = m[0] * m[9] * m[14] - m[0] * m[10] * m[13] - m[8] * m[1] * m[14]
            + m[8] * m[2] * m[13] + m[12] * m[1] * m[10] - m[12] * m[2] * m[9];
        inv[2] = m[1] * m[6] * m[15] - m[1] * m[7] * m[14] - m[5] * m[2] * m[15]
            + m[5] * m[3] * m[14] + m[13] * m[2] * m[7] - m[13] * m[3] * m[6];
        inv[6] = -m[0] * m[6] * m[15] + m[0] * m[7] * m[14] + m[4] * m[2] * m[15]
            - m[4] * m[3] * m[14] - m[12] * m[2] * m[7] + m[12] * m[3] * m[6];
        inv[10] = m[0] * m[5] * m[15] - m[0] * m[7] * m[13] - m[4] * m[1] * m[15]
            + m[4] * m[3] * m[13] + m[12] * m[1] * m[7] - m[12] * m[3] * m[5];
        inv[14] = -m[0] * m[5] * m[14] + m[0] * m[6] * m[13] + m[4] * m[1] * m[14]
            - m[4] * m[2] * m[13] - m[12] * m[1] * m[6] + m[12] * m[2] * m[5];
        inv[3] = -m[1] * m[6] * m[11] + m[1] * m[7] * m[10] + m[5] * m[2] * m[11]
            - m[5] * m[3] * m[10] - m[9] * m[2] * m[7] + m[9] * m[3] * m[6];
        inv[7] = m[0] * m[6] * m[11] - m[0] * m[7] * m[10] - m[4] * m[2] * m[11]
            + m[4] * m[3] * m[10] + m[8] * m[2] * m[7] - m[8] * m[3] * m[6];
        inv[11] = -m[0] * m[5] * m[11] + m[0] * m[7] * m[9] + m[4] * m[1] * m[11]
            - m[4] * m[3] * m[9] - m[8] * m[1] * m[7] + m[8] * m[3] * m[5];
        inv[15] = m[0] * m[5] * m[10] - m[0] * m[6] * m[9] - m[4] * m[1] * m[10]
            + m[4] * m[2] * m[9] + m[8] * m[1] * m[6] - m[8] * m[2] * m[5];
        float det = m[0] * inv[0] + m[1] * inv[4] + m[2] * inv[8] + m[3] * inv[12];
        if (Math.abs(det) < 1e-12f || !Float.isFinite(det)) {
            return false;
        }
        float invDet = 1.0f / det;
        for (int i = 0; i < 16; i++) {
            out[i] = inv[i] * invDet;
        }
        return true;
    }

    private static int[] buildLwjgl2ToGlfw() {
        int[] t = new int[256];
        t[0x01] = 256;
        t[0x02] = 49; t[0x03] = 50; t[0x04] = 51; t[0x05] = 52; t[0x06] = 53;
        t[0x07] = 54; t[0x08] = 55; t[0x09] = 56; t[0x0A] = 57; t[0x0B] = 48;
        t[0x0C] = 45; t[0x0D] = 61; t[0x0E] = 259; t[0x0F] = 258;
        t[0x10] = 81; t[0x11] = 87; t[0x12] = 69; t[0x13] = 82; t[0x14] = 84;
        t[0x15] = 89; t[0x16] = 85; t[0x17] = 73; t[0x18] = 79; t[0x19] = 80;
        t[0x1A] = 91; t[0x1B] = 93; t[0x1C] = 257; t[0x1D] = 341;
        t[0x1E] = 65; t[0x1F] = 83; t[0x20] = 68; t[0x21] = 70; t[0x22] = 71;
        t[0x23] = 72; t[0x24] = 74; t[0x25] = 75; t[0x26] = 76;
        t[0x27] = 59; t[0x28] = 39; t[0x29] = 96; t[0x2A] = 340; t[0x2B] = 92;
        t[0x2C] = 90; t[0x2D] = 88; t[0x2E] = 67; t[0x2F] = 86; t[0x30] = 66;
        t[0x31] = 78; t[0x32] = 77;
        t[0x33] = 44; t[0x34] = 46; t[0x35] = 47; t[0x36] = 344;
        t[0x38] = 342; t[0x39] = 32; t[0x3A] = 280;
        t[0x3B] = 290; t[0x3C] = 291; t[0x3D] = 292; t[0x3E] = 293; t[0x3F] = 294;
        t[0x40] = 295; t[0x41] = 296; t[0x42] = 297; t[0x43] = 298; t[0x44] = 299;
        t[0x57] = 300; t[0x58] = 301;
        t[0x9D] = 345; t[0xB8] = 346;
        t[0xC7] = 268; t[0xC8] = 265; t[0xC9] = 266;
        t[0xCB] = 263; t[0xCD] = 262;
        t[0xCF] = 269; t[0xD0] = 264; t[0xD1] = 267;
        t[0xD2] = 260; t[0xD3] = 261;
        t[0xDB] = 343; t[0xDC] = 347;
        return t;
    }

    private static Class<?> defineClass(ClassLoader parent, final String binaryName, final byte[] bytes) {
        return new ClassLoader(parent) {
            Class<?> define() {
                return defineClass(binaryName, bytes, 0, bytes.length);
            }
        }.define();
    }

    // -----------------------------------------------------------------------
    // SymbolTable-driven MethodHandle table (zero hardcoded obfuscated names)
    // -----------------------------------------------------------------------

    private static final class SymHandles {
        private final SymbolTable symbols;
        private final HostDiagRing diag;
        private final Set<String> logged;
        private final MethodHandles.Lookup lookup = MethodHandles.lookup();

        Class<?> clsBlock, clsItemStack, clsMaterial;
        Object matRock, matGlass, matWater, matLava, tabBlock, tabMisc;

        MethodHandle mcDisplayWidth, mcDisplayHeight, mcTheWorld, mcThePlayer, mcRenderViewEntity;
        MethodHandle mcCurrentScreen, mcEntityRenderer, mcGameSettings, mcTimer, mcFramebuffer;
        MethodHandle mcInGameHasFocus, mcTextureMapBlocks;
        MethodHandle mcShutdown, mcSetFocus, mcSetNoFocus, mcDisplayScreen, mcClickMouse, mcRightClick;
        MethodHandle mcGetIntegratedServer;

        MethodHandle timerPartialTick;
        MethodHandle fboWidth, fboHeight, fboUseDepth, fboId, fboColor, fboDepth;
        MethodHandle erFogRGet, erFogGGet, erFogBGet, erFogRSet, erFogGSet, erFogBSet, erLightmapTexture;
        MethodHandle texGetGlId, texGlIdField;

        MethodHandle optPauseSet, optFov, optGuiScale, optRenderDistance;
        final MethodHandle[] botKeyGetters = new MethodHandle[BOT_KEY_FIELDS.length];
        MethodHandle kbPressedSet;

        MethodHandle blockRegistryGet, itemRegistryGet;
        MethodHandle regAddObject, regGetObject, regGetObjectById, regContainsKey, regContainsId, regGetNameForObject;

        MethodHandle blkSetHardness, blkSetResistance, blkSetLightLevel, blkSetBlockName;
        MethodHandle blkSetTexName, blkSetBounds, blkSetCreativeTab;
        MethodHandle itemSetMaxStack, itemSetMaxDamage, itemSetUnlocName, itemSetTexName, itemSetCreativeTab;

        MethodHandle stackSize, stackSizeSet, stackItemField, stackGetItem;
        MethodHandle stackDamageGet, stackDamageSet, stackTagGet, stackTagSet;
        MethodHandle stackGetMaxStackSize, stackCtorItemInt, stackCtorItemIntInt;

        MethodHandle worldProvider, providerDimId, worldIsRemote;
        MethodHandle worldGetBlock, worldSetBlock, worldGetTime, worldGetRain, worldGetThunder;
        MethodHandle worldGetSaveHandler, worldSaveHandlerField, saveHandlerGetWorldDir;
        MethodHandle chunkWorldObj, chunkX, chunkZ;

        MethodHandle srvInitiateShutdown, srvWorldForDim, srvGetCommandManager, srvGetConfigManager;
        MethodHandle scmPlayerList, scmTransferDim, cmdExecute;

        MethodHandle entWorldObj, entPrevX, entPrevY, entPrevZ, entPosX, entPosY, entPosZ;
        MethodHandle entPrevXSet, entPrevYSet, entPrevZSet, entPosXSet, entPosYSet, entPosZSet;
        MethodHandle entMotionXSet, entMotionYSet, entMotionZSet;
        MethodHandle entYaw, entPitch, entPrevYaw, entPrevPitch;
        MethodHandle entYawSet, entPitchSet, entPrevYawSet, entPrevPitchSet;
        MethodHandle entGetEntityId, entIsSneaking, entGetUniqueId, entIsInsideMaterial;
        MethodHandle livingGetHealth, livingSetYawHead, livingGetHeldItem;
        MethodHandle playerInventory, playerCapabilities, playerGetEquipped, playerGetFoodStats;
        MethodHandle playerGetGameProfile, playerGetName, playerDropItem;
        MethodHandle profileGetId, profileGetName;
        MethodHandle mpNetHandler, mpSetPosAndUpdate, mpItemInWorldManager;
        MethodHandle iiwmGetGameType, gameTypeGetId, netSetPlayerLoc;
        MethodHandle clientPlayerSendChat, playerSpAddChat, chatTextCtor, foodGetLevel;
        MethodHandle invMain, invArmor, invCurrentItem, invCurrentItemSet, invCarried, invCarriedSet, invGetCurrentItem;
        MethodHandle capIsFlyingSet, capAllowFlyingSet, capSetFlySpeed, guiSetClipboard;

        MethodHandle nbtWriteDataOut, nbtReadDataIn, nbtTrackerCtor, nbtTrackerInfinite;
        MethodHandle craftGetInstance, craftGetRecipeList, shapedRecipeCtor, shapelessRecipeCtor;
        MethodHandle furnaceSmelting, furnaceAddSmelting;
        MethodHandle glGetFloat, glClearColor;

        SymHandles(SymbolTable symbols, HostDiagRing diag, Set<String> logged) {
            this.symbols = symbols;
            this.diag = diag;
            this.logged = logged;
        }

        void bindAll(ClassLoader cl) {
            clsBlock = loadMappedClass(cl, MC_BLOCK, false);
            clsItemStack = loadMappedClass(cl, MC_ITEM_STACK, false);
            clsMaterial = loadMappedClass(cl, MC_MATERIAL, false);
            matRock = readStaticMapped(cl, MC_MATERIAL, "rock");
            matGlass = readStaticMapped(cl, MC_MATERIAL, "glass");
            matWater = readStaticMapped(cl, MC_MATERIAL, "water");
            matLava = readStaticMapped(cl, MC_MATERIAL, "lava");
            tabBlock = readStaticMapped(cl, MC_CREATIVE_TABS, "tabBlock");
            tabMisc = readStaticMapped(cl, MC_CREATIVE_TABS, "tabMisc");

            mcDisplayWidth = fieldGet(cl, MC_MINECRAFT, "displayWidth", false);
            mcDisplayHeight = fieldGet(cl, MC_MINECRAFT, "displayHeight", false);
            mcTheWorld = fieldGet(cl, MC_MINECRAFT, "theWorld", false);
            mcThePlayer = fieldGet(cl, MC_MINECRAFT, "thePlayer", false);
            mcRenderViewEntity = fieldGet(cl, MC_MINECRAFT, "renderViewEntity", false);
            mcCurrentScreen = fieldGet(cl, MC_MINECRAFT, "currentScreen", false);
            mcEntityRenderer = fieldGet(cl, MC_MINECRAFT, "entityRenderer", false);
            mcGameSettings = fieldGet(cl, MC_MINECRAFT, "gameSettings", false);
            mcTimer = fieldGet(cl, MC_MINECRAFT, "timer", false);
            mcFramebuffer = fieldGet(cl, MC_MINECRAFT, "framebufferMc", false);
            mcInGameHasFocus = fieldGet(cl, MC_MINECRAFT, "inGameHasFocus", false);
            mcTextureMapBlocks = fieldGet(cl, MC_MINECRAFT, "textureMapBlocks", false);

            mcShutdown = method(cl, MC_MINECRAFT, "shutdown", "()V", false);
            mcSetFocus = method(cl, MC_MINECRAFT, "setIngameFocus", "()V", false);
            mcSetNoFocus = method(cl, MC_MINECRAFT, "setIngameNotInFocus", "()V", false);
            mcDisplayScreen = method(cl, MC_MINECRAFT, "displayGuiScreen", "(L" + MC_GUI_SCREEN + ";)V", false);
            mcClickMouse = method(cl, MC_MINECRAFT, "func_147116_af", "()V", false);
            mcRightClick = method(cl, MC_MINECRAFT, "func_147121_ag", "()V", false);
            mcGetIntegratedServer = method(
                cl, MC_MINECRAFT, "getIntegratedServer",
                "()Lnet/minecraft/server/integrated/IntegratedServer;", false);

            timerPartialTick = fieldGet(cl, MC_TIMER, "renderPartialTicks", false);
            fboWidth = fieldGet(cl, MC_FRAMEBUFFER, "framebufferWidth", false);
            fboHeight = fieldGet(cl, MC_FRAMEBUFFER, "framebufferHeight", false);
            fboUseDepth = fieldGet(cl, MC_FRAMEBUFFER, "useDepth", false);
            fboId = fieldGet(cl, MC_FRAMEBUFFER, "framebufferObject", false);
            fboColor = fieldGet(cl, MC_FRAMEBUFFER, "framebufferTexture", false);
            fboDepth = fieldGet(cl, MC_FRAMEBUFFER, "depthBuffer", false);

            erFogRGet = fieldGet(cl, MC_ENTITY_RENDERER, "fogColorRed", false);
            erFogGGet = fieldGet(cl, MC_ENTITY_RENDERER, "fogColorGreen", false);
            erFogBGet = fieldGet(cl, MC_ENTITY_RENDERER, "fogColorBlue", false);
            erFogRSet = fieldSet(cl, MC_ENTITY_RENDERER, "fogColorRed", false);
            erFogGSet = fieldSet(cl, MC_ENTITY_RENDERER, "fogColorGreen", false);
            erFogBSet = fieldSet(cl, MC_ENTITY_RENDERER, "fogColorBlue", false);
            erLightmapTexture = fieldGet(cl, MC_ENTITY_RENDERER, "lightmapTexture", false);

            texGetGlId = firstNonNull(
                method(cl, MC_ABSTRACT_TEXTURE, "getGlTextureId", "()I", false),
                method(cl, MC_ITEXTURE_OBJECT, "getGlTextureId", "()I", false),
                method(cl, MC_TEXTURE_MAP, "getGlTextureId", "()I", false));
            texGlIdField = firstNonNull(
                fieldGet(cl, MC_ABSTRACT_TEXTURE, "glTextureId", false),
                fieldGet(cl, MC_DYNAMIC_TEXTURE, "glTextureId", false),
                fieldGet(cl, MC_TEXTURE_MAP, "glTextureId", false));

            optPauseSet = fieldSet(cl, MC_GAME_SETTINGS, "pauseOnLostFocus", false);
            optFov = fieldGet(cl, MC_GAME_SETTINGS, "fovSetting", false);
            optGuiScale = fieldGet(cl, MC_GAME_SETTINGS, "guiScale", false);
            optRenderDistance = fieldGet(cl, MC_GAME_SETTINGS, "renderDistanceChunks", false);
            for (int i = 0; i < BOT_KEY_FIELDS.length; i++) {
                botKeyGetters[i] = fieldGet(cl, MC_GAME_SETTINGS, BOT_KEY_FIELDS[i], false);
            }
            kbPressedSet = fieldSet(cl, MC_KEY_BINDING, "pressed", false);

            blockRegistryGet = fieldGet(cl, MC_BLOCK, "blockRegistry", true);
            itemRegistryGet = fieldGet(cl, MC_ITEM, "itemRegistry", true);
            regAddObject = method(cl, MC_REGISTRY_NAMESPACED, "addObject", "(ILjava/lang/String;Ljava/lang/Object;)V", false);
            regGetObject = method(cl, MC_REGISTRY_NAMESPACED, "getObject", "(Ljava/lang/String;)Ljava/lang/Object;", false);
            regGetObjectById = method(cl, MC_REGISTRY_NAMESPACED, "getObjectById", "(I)Ljava/lang/Object;", false);
            regContainsKey = method(cl, MC_REGISTRY_NAMESPACED, "containsKey", "(Ljava/lang/String;)Z", false);
            regContainsId = method(cl, MC_REGISTRY_NAMESPACED, "containsId", "(I)Z", false);
            regGetNameForObject = method(cl, MC_REGISTRY_NAMESPACED, "getNameForObject", "(Ljava/lang/Object;)Ljava/lang/String;", false);

            blkSetHardness = method(cl, MC_BLOCK, "setHardness", "(F)L" + MC_BLOCK + ";", false);
            blkSetResistance = method(cl, MC_BLOCK, "setResistance", "(F)L" + MC_BLOCK + ";", false);
            blkSetLightLevel = method(cl, MC_BLOCK, "setLightLevel", "(F)L" + MC_BLOCK + ";", false);
            blkSetBlockName = method(cl, MC_BLOCK, "setBlockName", "(Ljava/lang/String;)L" + MC_BLOCK + ";", false);
            blkSetTexName = method(cl, MC_BLOCK, "setBlockTextureName", "(Ljava/lang/String;)L" + MC_BLOCK + ";", false);
            blkSetBounds = method(cl, MC_BLOCK, "setBlockBounds", "(FFFFFF)V", false);
            blkSetCreativeTab = method(cl, MC_BLOCK, "setCreativeTab", "(L" + MC_CREATIVE_TABS + ";)L" + MC_BLOCK + ";", false);

            itemSetMaxStack = method(cl, MC_ITEM, "setMaxStackSize", "(I)L" + MC_ITEM + ";", false);
            itemSetMaxDamage = method(cl, MC_ITEM, "setMaxDamage", "(I)L" + MC_ITEM + ";", false);
            itemSetUnlocName = method(cl, MC_ITEM, "setUnlocalizedName", "(Ljava/lang/String;)L" + MC_ITEM + ";", false);
            itemSetTexName = method(cl, MC_ITEM, "setTextureName", "(Ljava/lang/String;)L" + MC_ITEM + ";", false);
            itemSetCreativeTab = method(cl, MC_ITEM, "setCreativeTab", "(L" + MC_CREATIVE_TABS + ";)L" + MC_ITEM + ";", false);

            stackSize = fieldGet(cl, MC_ITEM_STACK, "stackSize", false);
            stackSizeSet = fieldSet(cl, MC_ITEM_STACK, "stackSize", false);
            stackItemField = fieldGet(cl, MC_ITEM_STACK, "field_151002_e", false);
            stackGetItem = method(cl, MC_ITEM_STACK, "getItem", "()L" + MC_ITEM + ";", false);
            stackDamageGet = fieldGet(cl, MC_ITEM_STACK, "itemDamage", false);
            stackDamageSet = fieldSet(cl, MC_ITEM_STACK, "itemDamage", false);
            stackTagGet = fieldGet(cl, MC_ITEM_STACK, "stackTagCompound", false);
            stackTagSet = fieldSet(cl, MC_ITEM_STACK, "stackTagCompound", false);
            stackGetMaxStackSize = method(cl, MC_ITEM_STACK, "getMaxStackSize", "()I", false);
            stackCtorItemIntInt = ctor(cl, MC_ITEM_STACK, "(L" + MC_ITEM + ";II)V");
            stackCtorItemInt = ctor(cl, MC_ITEM_STACK, "(L" + MC_ITEM + ";I)V");

            worldProvider = fieldGet(cl, MC_WORLD, "provider", false);
            providerDimId = fieldGet(cl, MC_WORLD_PROVIDER, "dimensionId", false);
            worldIsRemote = fieldGet(cl, MC_WORLD, "isRemote", false);
            worldGetBlock = method(cl, MC_WORLD, "getBlock", "(III)L" + MC_BLOCK + ";", false);
            worldSetBlock = method(cl, MC_WORLD, "setBlock", "(IIIL" + MC_BLOCK + ";II)Z", false);
            worldGetTime = method(cl, MC_WORLD, "getWorldTime", "()J", false);
            worldGetRain = method(cl, MC_WORLD, "getRainStrength", "(F)F", false);
            worldGetThunder = method(cl, MC_WORLD, "getWeightedThunderStrength", "(F)F", false);
            worldGetSaveHandler = method(cl, MC_WORLD, "getSaveHandler", "()L" + MC_SAVE_HANDLER + ";", false);
            worldSaveHandlerField = fieldGet(cl, MC_WORLD, "saveHandler", false);
            saveHandlerGetWorldDir = method(cl, MC_SAVE_HANDLER, "getWorldDirectory", "()Ljava/io/File;", false);

            chunkWorldObj = fieldGet(cl, MC_CHUNK, "worldObj", false);
            chunkX = fieldGet(cl, MC_CHUNK, "xPosition", false);
            chunkZ = fieldGet(cl, MC_CHUNK, "zPosition", false);

            srvInitiateShutdown = method(cl, MC_MINECRAFT_SERVER, "initiateShutdown", "()V", false);
            srvWorldForDim = method(cl, MC_MINECRAFT_SERVER, "worldServerForDimension", "(I)L" + MC_WORLD_SERVER + ";", false);
            srvGetCommandManager = method(cl, MC_MINECRAFT_SERVER, "getCommandManager", "()L" + MC_CMD_MANAGER + ";", false);
            srvGetConfigManager = method(cl, MC_MINECRAFT_SERVER, "getConfigurationManager", "()L" + MC_SCM + ";", false);
            scmPlayerList = fieldGet(cl, MC_SCM, "playerEntityList", false);
            scmTransferDim = method(cl, MC_SCM, "transferPlayerToDimension", "(L" + MC_ENTITY_PLAYER_MP + ";I)V", false);
            cmdExecute = firstNonNull(
                method(cl, MC_CMD_MANAGER, "executeCommand", "(L" + MC_CMD_SENDER + ";Ljava/lang/String;)I", false),
                method(cl, Mc17PatchPlan.MC_COMMAND_HANDLER, "executeCommand", "(L" + MC_CMD_SENDER + ";Ljava/lang/String;)I", false),
                null);

            entWorldObj = fieldGet(cl, MC_ENTITY, "worldObj", false);
            entPrevX = fieldGet(cl, MC_ENTITY, "prevPosX", false);
            entPrevY = fieldGet(cl, MC_ENTITY, "prevPosY", false);
            entPrevZ = fieldGet(cl, MC_ENTITY, "prevPosZ", false);
            entPosX = fieldGet(cl, MC_ENTITY, "posX", false);
            entPosY = fieldGet(cl, MC_ENTITY, "posY", false);
            entPosZ = fieldGet(cl, MC_ENTITY, "posZ", false);
            entPrevXSet = fieldSet(cl, MC_ENTITY, "prevPosX", false);
            entPrevYSet = fieldSet(cl, MC_ENTITY, "prevPosY", false);
            entPrevZSet = fieldSet(cl, MC_ENTITY, "prevPosZ", false);
            entPosXSet = fieldSet(cl, MC_ENTITY, "posX", false);
            entPosYSet = fieldSet(cl, MC_ENTITY, "posY", false);
            entPosZSet = fieldSet(cl, MC_ENTITY, "posZ", false);
            entMotionXSet = fieldSet(cl, MC_ENTITY, "motionX", false);
            entMotionYSet = fieldSet(cl, MC_ENTITY, "motionY", false);
            entMotionZSet = fieldSet(cl, MC_ENTITY, "motionZ", false);
            entYaw = fieldGet(cl, MC_ENTITY, "rotationYaw", false);
            entPitch = fieldGet(cl, MC_ENTITY, "rotationPitch", false);
            entPrevYaw = fieldGet(cl, MC_ENTITY, "prevRotationYaw", false);
            entPrevPitch = fieldGet(cl, MC_ENTITY, "prevRotationPitch", false);
            entYawSet = fieldSet(cl, MC_ENTITY, "rotationYaw", false);
            entPitchSet = fieldSet(cl, MC_ENTITY, "rotationPitch", false);
            entPrevYawSet = fieldSet(cl, MC_ENTITY, "prevRotationYaw", false);
            entPrevPitchSet = fieldSet(cl, MC_ENTITY, "prevRotationPitch", false);
            entGetEntityId = method(cl, MC_ENTITY, "getEntityId", "()I", false);
            entIsSneaking = method(cl, MC_ENTITY, "isSneaking", "()Z", false);
            entGetUniqueId = method(cl, MC_ENTITY, "getUniqueID", "()Ljava/util/UUID;", false);
            entIsInsideMaterial = method(cl, MC_ENTITY, "isInsideOfMaterial", "(L" + MC_MATERIAL + ";)Z", false);

            livingGetHealth = method(cl, MC_ENTITY_LIVING, "getHealth", "()F", false);
            livingSetYawHead = method(cl, MC_ENTITY_LIVING, "setRotationYawHead", "(F)V", false);
            livingGetHeldItem = method(cl, MC_ENTITY_LIVING, "getHeldItem", "()L" + MC_ITEM_STACK + ";", false);

            playerInventory = fieldGet(cl, MC_ENTITY_PLAYER, "inventory", false);
            playerCapabilities = fieldGet(cl, MC_ENTITY_PLAYER, "capabilities", false);
            playerGetEquipped = method(cl, MC_ENTITY_PLAYER, "getCurrentEquippedItem", "()L" + MC_ITEM_STACK + ";", false);
            playerGetFoodStats = method(cl, MC_ENTITY_PLAYER, "getFoodStats", "()L" + MC_FOOD_STATS + ";", false);
            playerGetGameProfile = method(cl, MC_ENTITY_PLAYER, "getGameProfile", "()Lcom/mojang/authlib/GameProfile;", false);
            playerGetName = method(cl, MC_ENTITY_PLAYER, "getCommandSenderName", "()Ljava/lang/String;", false);
            playerDropItem = method(
                cl, MC_ENTITY_PLAYER, "dropPlayerItemWithRandomChoice",
                "(L" + MC_ITEM_STACK + ";Z)Lnet/minecraft/entity/item/EntityItem;", false);
            try {
                Class<?> gpCls = Class.forName("com.mojang.authlib.GameProfile", false, cl);
                profileGetId = lookup.findVirtual(gpCls, "getId", MethodType.methodType(UUID.class));
                profileGetName = lookup.findVirtual(gpCls, "getName", MethodType.methodType(String.class));
            } catch (ClassNotFoundException | NoSuchMethodException | IllegalAccessException missing) {
                logMiss("com.mojang.authlib.GameProfile", missing.toString());
            }

            mpNetHandler = fieldGet(cl, MC_ENTITY_PLAYER_MP, "playerNetServerHandler", false);
            mpSetPosAndUpdate = method(cl, MC_ENTITY_PLAYER_MP, "setPositionAndUpdate", "(DDD)V", false);
            mpItemInWorldManager = fieldGet(cl, MC_ENTITY_PLAYER_MP, "theItemInWorldManager", false);
            iiwmGetGameType = method(cl, MC_IIWM, "getGameType", "()L" + MC_GAME_TYPE + ";", false);
            gameTypeGetId = method(cl, MC_GAME_TYPE, "getID", "()I", false);
            netSetPlayerLoc = method(cl, MC_NET_HANDLER, "setPlayerLocation", "(DDDFF)V", false);

            clientPlayerSendChat = method(cl, MC_ENTITY_CLIENT_PLAYER_MP, "sendChatMessage", "(Ljava/lang/String;)V", false);
            playerSpAddChat = method(cl, MC_ENTITY_PLAYER_SP, "addChatComponentMessage", "(L" + MC_ICHAT + ";)V", false);
            chatTextCtor = ctor(cl, MC_CHAT_TEXT, "(Ljava/lang/String;)V");
            foodGetLevel = method(cl, MC_FOOD_STATS, "getFoodLevel", "()I", false);

            invMain = fieldGet(cl, MC_INVENTORY_PLAYER, "mainInventory", false);
            invArmor = fieldGet(cl, MC_INVENTORY_PLAYER, "armorInventory", false);
            invCurrentItem = fieldGet(cl, MC_INVENTORY_PLAYER, "currentItem", false);
            invCurrentItemSet = fieldSet(cl, MC_INVENTORY_PLAYER, "currentItem", false);
            invCarried = fieldGet(cl, MC_INVENTORY_PLAYER, "itemStack", false);
            invCarriedSet = fieldSet(cl, MC_INVENTORY_PLAYER, "itemStack", false);
            invGetCurrentItem = method(cl, MC_INVENTORY_PLAYER, "getCurrentItem", "()L" + MC_ITEM_STACK + ";", false);

            capIsFlyingSet = fieldSet(cl, MC_CAPABILITIES, "isFlying", false);
            capAllowFlyingSet = fieldSet(cl, MC_CAPABILITIES, "allowFlying", false);
            capSetFlySpeed = method(cl, MC_CAPABILITIES, "setFlySpeed", "(F)V", false);
            guiSetClipboard = method(cl, MC_GUI_SCREEN, "setClipboardString", "(Ljava/lang/String;)V", true);

            nbtWriteDataOut = method(cl, MC_NBT_TOOLS, "write", "(L" + MC_NBT_COMPOUND + ";Ljava/io/DataOutput;)V", true);
            nbtReadDataIn = firstNonNull(
                method(cl, MC_NBT_TOOLS, "func_152456_a", "(Ljava/io/DataInput;L" + MC_NBT_TRACKER + ";)L" + MC_NBT_COMPOUND + ";", true),
                method(cl, MC_NBT_TOOLS, "read", "(Ljava/io/DataInput;L" + MC_NBT_TRACKER + ";)L" + MC_NBT_COMPOUND + ";", true),
                null);
            nbtTrackerCtor = ctor(cl, MC_NBT_TRACKER, "(J)V");
            nbtTrackerInfinite = fieldGet(cl, MC_NBT_TRACKER, "INFINITE", true);

            craftGetInstance = method(cl, MC_CRAFTING_MANAGER, "getInstance", "()L" + MC_CRAFTING_MANAGER + ";", true);
            craftGetRecipeList = method(cl, MC_CRAFTING_MANAGER, "getRecipeList", "()Ljava/util/List;", false);
            shapedRecipeCtor = ctor(cl, MC_SHAPED_RECIPES, "(II[L" + MC_ITEM_STACK + ";L" + MC_ITEM_STACK + ";)V");
            shapelessRecipeCtor = ctor(cl, MC_SHAPELESS_RECIPES, "(L" + MC_ITEM_STACK + ";Ljava/util/List;)V");
            furnaceSmelting = method(cl, MC_FURNACE_RECIPES, "smelting", "()L" + MC_FURNACE_RECIPES + ";", true);
            furnaceAddSmelting = firstNonNull(
                method(cl, MC_FURNACE_RECIPES, "addSmelting", "(L" + MC_ITEM_STACK + ";L" + MC_ITEM_STACK + ";F)V", false),
                method(cl, MC_FURNACE_RECIPES, "func_151394_a", "(L" + MC_ITEM_STACK + ";L" + MC_ITEM_STACK + ";F)V", false),
                null);

            try {
                Class<?> gl11 = Class.forName("org.lwjgl.opengl.GL11", false, cl);
                glGetFloat = lookup.findStatic(gl11, "glGetFloat", MethodType.methodType(void.class, int.class, FloatBuffer.class));
                glClearColor = lookup.findStatic(gl11, "glClearColor", MethodType.methodType(void.class, float.class, float.class, float.class, float.class));
            } catch (ClassNotFoundException | NoSuchMethodException | IllegalAccessException missing) {
                logMiss("org.lwjgl.opengl.GL11", missing.toString());
            }
        }

        private static MethodHandle firstNonNull(MethodHandle a, MethodHandle b, MethodHandle c) {
            return a != null ? a : (b != null ? b : c);
        }

        private Object readStaticMapped(ClassLoader cl, String owner, String field) {
            MethodHandle mh = fieldGet(cl, owner, field, true);
            if (mh == null) {
                return null;
            }
            try {
                return mh.invoke();
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logMiss(owner + "." + field, String.valueOf(t));
                return null;
            }
        }

        private Class<?> loadMappedClass(ClassLoader cl, String mojangOwner, boolean initialize) {
            String obf = symbols.findClass(mojangOwner);
            if (obf == null || obf.isEmpty()) {
                return null;
            }
            try {
                return Class.forName(obf.replace('/', '.'), initialize, cl);
            } catch (ClassNotFoundException | LinkageError e) {
                logMiss(mojangOwner, e.toString());
                return null;
            }
        }

        private MethodHandle fieldGet(ClassLoader cl, String owner, String name, boolean isStatic) {
            return bindField(cl, owner, name, isStatic, true);
        }

        private MethodHandle fieldSet(ClassLoader cl, String owner, String name, boolean isStatic) {
            return bindField(cl, owner, name, isStatic, false);
        }

        private MethodHandle bindField(ClassLoader cl, String owner, String name, boolean isStatic, boolean getter) {
            SymbolTable.Entry entry = symbols.findField(owner, name);
            if (entry == null) {
                return null;
            }
            Class<?> ownerCls = loadMappedClass(cl, owner, false);
            if (ownerCls == null) {
                return null;
            }
            try {
                return getter
                    ? symbols.bindFieldGetter(cl, lookup, owner, name, isStatic)
                    : symbols.bindFieldSetter(cl, lookup, owner, name, isStatic);
            } catch (IllegalStateException accessOrInherited) {
                Field f = findDeclaredField(ownerCls, entry.name(), isStatic);
                if (f == null) {
                    logMiss(owner + "." + name, accessOrInherited.getMessage());
                    return null;
                }
                try {
                    f.setAccessible(true);
                    return getter ? lookup.unreflectGetter(f) : lookup.unreflectSetter(f);
                } catch (IllegalAccessException | SecurityException e) {
                    logMiss(owner + "." + name, e.toString());
                    return null;
                }
            }
        }

        private MethodHandle method(ClassLoader cl, String owner, String name, String mojangDesc, boolean isStatic) {
            SymbolTable.Entry entry = symbols.findMethod(owner, name, mojangDesc);
            if (entry == null) {
                return null;
            }
            Class<?> ownerCls = loadMappedClass(cl, owner, false);
            if (ownerCls == null) {
                return null;
            }
            try {
                return symbols.bindMethod(cl, lookup, owner, name, mojangDesc, isStatic);
            } catch (IllegalStateException accessOrInherited) {
                String obfDesc = (entry.desc() != null && !entry.desc().isEmpty())
                    ? entry.desc()
                    : HostCoreAgent.remapDescriptor(mojangDesc, symbols);
                try {
                    MethodType mt = MethodType.fromMethodDescriptorString(obfDesc, cl);
                    Method m = findDeclaredMethod(ownerCls, entry.name(), mt.parameterArray(), isStatic);
                    if (m == null) {
                        logMiss(owner + "." + name + mojangDesc, accessOrInherited.getMessage());
                        return null;
                    }
                    m.setAccessible(true);
                    return lookup.unreflect(m);
                } catch (IllegalAccessException | IllegalArgumentException | TypeNotPresentException | SecurityException e) {
                    logMiss(owner + "." + name + mojangDesc, e.toString());
                    return null;
                }
            }
        }

        private MethodHandle ctor(ClassLoader cl, String owner, String mojangDesc) {
            Class<?> ownerCls = loadMappedClass(cl, owner, false);
            if (ownerCls == null) {
                return null;
            }
            String obfDesc = HostCoreAgent.remapDescriptor(mojangDesc, symbols);
            try {
                MethodType mt = MethodType.fromMethodDescriptorString(obfDesc, cl);
                Constructor<?> c = ownerCls.getDeclaredConstructor(mt.parameterArray());
                c.setAccessible(true);
                return lookup.unreflectConstructor(c);
            } catch (NoSuchMethodException | IllegalAccessException | IllegalArgumentException
                | TypeNotPresentException | SecurityException e) {
                logMiss(owner + ".<init>" + mojangDesc, e.toString());
                return null;
            }
        }

        private static Field findDeclaredField(Class<?> cls, String name, boolean isStatic) {
            for (Class<?> k = cls; k != null; k = k.getSuperclass()) {
                try {
                    Field f = k.getDeclaredField(name);
                    if (Modifier.isStatic(f.getModifiers()) == isStatic) {
                        return f;
                    }
                } catch (NoSuchFieldException notHere) {
                    // Continue scanning superclass chain.
                }
            }
            return null;
        }

        private static Method findDeclaredMethod(Class<?> cls, String name, Class<?>[] params, boolean isStatic) {
            for (Class<?> k = cls; k != null; k = k.getSuperclass()) {
                try {
                    Method m = k.getDeclaredMethod(name, params);
                    if (Modifier.isStatic(m.getModifiers()) == isStatic) {
                        return m;
                    }
                } catch (NoSuchMethodException notHere) {
                    // Continue scanning superclass chain.
                }
            }
            return null;
        }

        private void logMiss(String sym, String detail) {
            if (logged.add("bind:" + sym)) {
                diag.info("MC17_BIND_UNAVAILABLE", sym + ": " + detail);
            }
        }
    }

    /** Default {@link Lwjgl2Backend} backed by {@link MethodHandle}s on {@code org.lwjgl.*}. */
    private static final class DefaultLwjgl2Backend implements Lwjgl2Backend {
        private final HostDiagRing diag;
        private final Set<String> logged;
        private final MethodHandle dispCreated, dispPixelScale, dispSetLoc;
        private final MethodHandle mouseCreated, mouseX, mouseY, mouseWheel, mouseDown, mouseGrabbed, mouseSetGrab;
        private final MethodHandle kbCreated, kbDown, kbEventState, kbEventKey, kbEventChar, kbEventNanos;

        private DefaultLwjgl2Backend(
            HostDiagRing diag, Set<String> logged,
            MethodHandle dc, MethodHandle ds, MethodHandle dl,
            MethodHandle mc, MethodHandle mx, MethodHandle my, MethodHandle mw,
            MethodHandle md, MethodHandle mg, MethodHandle ms,
            MethodHandle kc, MethodHandle kd, MethodHandle kes, MethodHandle kek, MethodHandle kec, MethodHandle ken
        ) {
            this.diag = diag; this.logged = logged;
            this.dispCreated = dc; this.dispPixelScale = ds; this.dispSetLoc = dl;
            this.mouseCreated = mc; this.mouseX = mx; this.mouseY = my; this.mouseWheel = mw;
            this.mouseDown = md; this.mouseGrabbed = mg; this.mouseSetGrab = ms;
            this.kbCreated = kc; this.kbDown = kd; this.kbEventState = kes;
            this.kbEventKey = kek; this.kbEventChar = kec; this.kbEventNanos = ken;
        }

        static DefaultLwjgl2Backend tryCreate(ClassLoader cl, HostDiagRing diag, Set<String> logged) {
            MethodHandles.Lookup lk = MethodHandles.publicLookup();
            MethodHandle dc = optStatic(lk, cl, "org.lwjgl.opengl.Display", "isCreated", MethodType.methodType(boolean.class));
            MethodHandle ds = optStatic(lk, cl, "org.lwjgl.opengl.Display", "getPixelScaleFactor", MethodType.methodType(float.class));
            MethodHandle dl = optStatic(lk, cl, "org.lwjgl.opengl.Display", "setLocation", MethodType.methodType(void.class, int.class, int.class));
            MethodHandle mc = optStatic(lk, cl, "org.lwjgl.input.Mouse", "isCreated", MethodType.methodType(boolean.class));
            MethodHandle mx = optStatic(lk, cl, "org.lwjgl.input.Mouse", "getX", MethodType.methodType(int.class));
            MethodHandle my = optStatic(lk, cl, "org.lwjgl.input.Mouse", "getY", MethodType.methodType(int.class));
            MethodHandle mw = optStatic(lk, cl, "org.lwjgl.input.Mouse", "getDWheel", MethodType.methodType(int.class));
            MethodHandle md = optStatic(lk, cl, "org.lwjgl.input.Mouse", "isButtonDown", MethodType.methodType(boolean.class, int.class));
            MethodHandle mg = optStatic(lk, cl, "org.lwjgl.input.Mouse", "isGrabbed", MethodType.methodType(boolean.class));
            MethodHandle ms = optStatic(lk, cl, "org.lwjgl.input.Mouse", "setGrabbed", MethodType.methodType(void.class, boolean.class));
            MethodHandle kc = optStatic(lk, cl, "org.lwjgl.input.Keyboard", "isCreated", MethodType.methodType(boolean.class));
            MethodHandle kd = optStatic(lk, cl, "org.lwjgl.input.Keyboard", "isKeyDown", MethodType.methodType(boolean.class, int.class));
            MethodHandle kes = optStatic(lk, cl, "org.lwjgl.input.Keyboard", "getEventKeyState", MethodType.methodType(boolean.class));
            MethodHandle kek = optStatic(lk, cl, "org.lwjgl.input.Keyboard", "getEventKey", MethodType.methodType(int.class));
            MethodHandle kec = optStatic(lk, cl, "org.lwjgl.input.Keyboard", "getEventCharacter", MethodType.methodType(char.class));
            MethodHandle ken = optStatic(lk, cl, "org.lwjgl.input.Keyboard", "getEventNanoseconds", MethodType.methodType(long.class));
            if (dc == null && mc == null && kc == null) {
                if (logged.add("lwjgl2:absent")) {
                    diag.info("MC17_LWJGL2_ABSENT", "LWJGL 2 classes not on classpath; input polling inactive");
                }
                return null;
            }
            return new DefaultLwjgl2Backend(diag, logged, dc, ds, dl, mc, mx, my, mw, md, mg, ms, kc, kd, kes, kek, kec, ken);
        }

        private static MethodHandle optStatic(MethodHandles.Lookup lk, ClassLoader cl, String cls, String name, MethodType mt) {
            try {
                return lk.findStatic(Class.forName(cls, false, cl), name, mt);
            } catch (ClassNotFoundException | NoSuchMethodException | IllegalAccessException | LinkageError e) {
                return null;
            }
        }

        private void err(String op, Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            if (logged.add("lwjgl:" + op)) {
                diag.warn("MC17_LWJGL_" + op, String.valueOf(t));
            }
        }

        @Override public boolean isDisplayCreated() { return callBool(dispCreated, "dispCreated"); }
        @Override public float getPixelScaleFactor() {
            if (dispPixelScale == null) { return 1.0f; }
            try { return (float) dispPixelScale.invokeExact(); } catch (Throwable t) { err("dispPixelScale", t); return 1.0f; }
        }
        @Override public void setDisplayLocation(int x, int y) {
            if (dispSetLoc == null) { return; }
            try { dispSetLoc.invokeExact(x, y); } catch (Throwable t) { err("dispSetLoc", t); }
        }
        @Override public boolean isMouseCreated() { return callBool(mouseCreated, "mouseCreated"); }
        @Override public int getMouseX() { return callInt(mouseX, "mouseX"); }
        @Override public int getMouseY() { return callInt(mouseY, "mouseY"); }
        @Override public int getDWheel() { return callInt(mouseWheel, "mouseWheel"); }
        @Override public boolean isMouseButtonDown(int b) {
            if (mouseDown == null) { return false; }
            try { return (boolean) mouseDown.invokeExact(b); } catch (Throwable t) { err("mouseDown", t); return false; }
        }
        @Override public boolean isMouseGrabbed() { return callBool(mouseGrabbed, "mouseGrabbed"); }
        @Override public void setMouseGrabbed(boolean g) {
            if (mouseSetGrab == null) { return; }
            try { mouseSetGrab.invokeExact(g); } catch (Throwable t) { err("mouseSetGrab", t); }
        }
        @Override public boolean isKeyboardCreated() { return callBool(kbCreated, "kbCreated"); }
        @Override public boolean isKeyDown(int k) {
            if (kbDown == null) { return false; }
            try { return (boolean) kbDown.invokeExact(k); } catch (Throwable t) { err("kbDown", t); return false; }
        }
        @Override public boolean getEventKeyState() { return callBool(kbEventState, "kbEventState"); }
        @Override public int getEventKey() { return callInt(kbEventKey, "kbEventKey"); }
        @Override public char getEventCharacter() {
            if (kbEventChar == null) { return '\0'; }
            try { return (char) kbEventChar.invokeExact(); } catch (Throwable t) { err("kbEventChar", t); return '\0'; }
        }
        @Override public long getEventNanoseconds() {
            if (kbEventNanos == null) { return 0L; }
            try { return (long) kbEventNanos.invokeExact(); } catch (Throwable t) { err("kbEventNanos", t); return 0L; }
        }
        private boolean callBool(MethodHandle mh, String op) {
            if (mh == null) { return false; }
            try { return (boolean) mh.invokeExact(); } catch (Throwable t) { err(op, t); return false; }
        }
        private int callInt(MethodHandle mh, String op) {
            if (mh == null) { return 0; }
            try { return (int) mh.invokeExact(); } catch (Throwable t) { err(op, t); return 0; }
        }
    }

    // -----------------------------------------------------------------------
    // SymbolTable-resolved major-50 proxy class generators (zero obf literals)
    // -----------------------------------------------------------------------

    /** Generates {@code com.marrow.hostcore.MarrowProxyBlock17} extending the mapped {@code Block}. */
    public static byte[] generateProxyBlock17(SymbolTable symbols) throws IOException {
        String blk = symbols.findClass(MC_BLOCK);
        String mat = symbols.findClass(MC_MATERIAL);
        if (blk == null || mat == null) {
            return null;
        }
        MiniClassGen cb = new MiniClassGen("com/marrow/hostcore/MarrowProxyBlock17", blk);
        int fDef = cb.addField(0x0011, "marrowDefId", "I");
        int fOpaque = cb.addField(0x0012, "marrowOpaque", "Z");
        int fPass = cb.addField(0x0012, "marrowRenderPass", "I");
        int mSuperInit = cb.addMethodref(blk, "<init>", "(L" + mat + ";)V");
        cb.addMethod(0x0001, "<init>", "(L" + mat + ";IZI)V", 2, 5, new MiniCode()
            .op(0x2A).op(0x2B).opU2(0xB7, mSuperInit)
            .op(0x2A).op(0x1C).opU2(0xB5, fDef)
            .op(0x2A).op(0x1D).opU2(0xB5, fOpaque)
            .op(0x2A).opU1(0x15, 4).opU2(0xB5, fPass)
            .op(0xB1).toBytes());
        SymbolTable.Entry eOpaque = symbols.findMethod(MC_BLOCK, "isOpaqueCube", "()Z");
        if (eOpaque != null) {
            cb.addMethod(0x0001, eOpaque.name(), "()Z", 1, 1, new MiniCode().op(0x2A).opU2(0xB4, fOpaque).op(0xAC).toBytes());
        }
        SymbolTable.Entry eNormal = symbols.findMethod(MC_BLOCK, "renderAsNormalBlock", "()Z");
        if (eNormal != null) {
            cb.addMethod(0x0001, eNormal.name(), "()Z", 1, 1, new MiniCode().op(0x2A).opU2(0xB4, fOpaque).op(0xAC).toBytes());
        }
        SymbolTable.Entry ePass = symbols.findMethod(MC_BLOCK, "getRenderBlockPass", "()I");
        if (ePass != null) {
            cb.addMethod(0x0001, ePass.name(), "()I", 1, 1, new MiniCode().op(0x2A).opU2(0xB4, fPass).op(0xAC).toBytes());
        }
        String world = symbols.findClass(MC_WORLD);
        if (world != null) {
            String bridge = Mc17PatchPlan.BRIDGE_CLASS;
            SymbolTable.Entry eAdded = symbols.findMethod(MC_BLOCK, "onBlockAdded", "(L" + MC_WORLD + ";III)V");
            if (eAdded != null) {
                int mPlace = cb.addMethodref(bridge, "onBlockPlace",
                    "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)V");
                cb.addMethod(0x0001, eAdded.name(), "(L" + world + ";III)V", 7, 5, new MiniCode()
                    .op(0x2A).opU2(0xB4, fDef).op(0x01).op(0x2B).pushPosArray234()
                    .op(0x01).op(0x01).opU2(0x11, HostAbi.MC_1_7_10).opU2(0xB8, mPlace).op(0xB1).toBytes());
            }
            SymbolTable.Entry eBreak = symbols.findMethod(MC_BLOCK, "breakBlock", "(L" + MC_WORLD + ";IIIL" + MC_BLOCK + ";I)V");
            if (eBreak != null) {
                String bDesc = "(L" + world + ";IIIL" + blk + ";I)V";
                int mSuperBreak = cb.addMethodref(blk, eBreak.name(), bDesc);
                int mBreak = cb.addMethodref(bridge, "onBlockBreak",
                    "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;ZI)V");
                cb.addMethod(0x0001, eBreak.name(), bDesc, 7, 7, new MiniCode()
                    .op(0x2A).opU2(0xB4, fDef).opU1(0x19, 5).op(0x2B).pushPosArray234()
                    .op(0x03).opU2(0x11, HostAbi.MC_1_7_10).opU2(0xB8, mBreak)
                    .op(0x2A).op(0x2B).op(0x1C).op(0x1D).opU1(0x15, 4).opU1(0x19, 5).opU1(0x15, 6)
                    .opU2(0xB7, mSuperBreak).op(0xB1).toBytes());
            }
        }
        return cb.build();
    }

    /** Generates {@code com.marrow.hostcore.MarrowProxyItem17} extending the mapped {@code Item}. */
    public static byte[] generateProxyItem17(SymbolTable symbols) throws IOException {
        String item = symbols.findClass(MC_ITEM);
        if (item == null) {
            return null;
        }
        MiniClassGen cb = new MiniClassGen("com/marrow/hostcore/MarrowProxyItem17", item);
        int fDef = cb.addField(0x0011, "marrowDefId", "I");
        int fGlint = cb.addField(0x0012, "marrowGlint", "Z");
        int mSuperInit = cb.addMethodref(item, "<init>", "()V");
        cb.addMethod(0x0001, "<init>", "(IZ)V", 2, 3, new MiniCode()
            .op(0x2A).opU2(0xB7, mSuperInit)
            .op(0x2A).op(0x1B).opU2(0xB5, fDef)
            .op(0x2A).op(0x1C).opU2(0xB5, fGlint)
            .op(0xB1).toBytes());
        return cb.build();
    }

    /** Generates {@code com.marrow.hostcore.MarrowProxyBlockItem17} extending the mapped {@code ItemBlock}. */
    public static byte[] generateProxyBlockItem17(SymbolTable symbols) throws IOException {
        String ib = symbols.findClass(MC_ITEM_BLOCK);
        String blk = symbols.findClass(MC_BLOCK);
        if (ib == null || blk == null) {
            return null;
        }
        MiniClassGen cb = new MiniClassGen("com/marrow/hostcore/MarrowProxyBlockItem17", ib);
        int fDef = cb.addField(0x0011, "marrowDefId", "I");
        int mSuperInit = cb.addMethodref(ib, "<init>", "(L" + blk + ";)V");
        cb.addMethod(0x0001, "<init>", "(L" + blk + ";I)V", 2, 3, new MiniCode()
            .op(0x2A).op(0x2B).opU2(0xB7, mSuperInit)
            .op(0x2A).op(0x1C).opU2(0xB5, fDef)
            .op(0xB1).toBytes());
        return cb.build();
    }

    /** Generates {@code com.marrow.hostcore.MarrowCursorScreen17} extending the mapped {@code GuiScreen}. */
    public static byte[] generateCursorScreen17(SymbolTable symbols) throws IOException {
        String scr = symbols.findClass(MC_GUI_SCREEN);
        if (scr == null) {
            return null;
        }
        MiniClassGen cb = new MiniClassGen("com/marrow/hostcore/MarrowCursorScreen17", scr);
        int mSuperInit = cb.addMethodref(scr, "<init>", "()V");
        cb.addMethod(0x0001, "<init>", "()V", 1, 1, new MiniCode().op(0x2A).opU2(0xB7, mSuperInit).op(0xB1).toBytes());
        SymbolTable.Entry ePause = symbols.findMethod(MC_GUI_SCREEN, "doesGuiPauseGame", "()Z");
        if (ePause != null) {
            cb.addMethod(0x0001, ePause.name(), "()Z", 1, 1, new MiniCode().op(0x03).op(0xAC).toBytes());
        }
        SymbolTable.Entry eDraw = symbols.findMethod(MC_GUI_SCREEN, "drawScreen", "(IIF)V");
        if (eDraw != null) {
            cb.addMethod(0x0001, eDraw.name(), "(IIF)V", 0, 4, new MiniCode().op(0xB1).toBytes());
        }
        return cb.build();
    }

    private static final class MiniCode {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream(32);
        MiniCode op(int b) { out.write(b); return this; }
        MiniCode opU1(int b, int v) { out.write(b); out.write(v & 0xFF); return this; }
        MiniCode opU2(int b, int v) { out.write(b); out.write((v >>> 8) & 0xFF); out.write(v & 0xFF); return this; }
        MiniCode pushPosArray234() {
            return op(0x06).opU1(0xBC, 10)
                .op(0x59).op(0x03).op(0x1C).op(0x4F)
                .op(0x59).op(0x04).op(0x1D).op(0x4F)
                .op(0x59).op(0x05).opU1(0x15, 4).op(0x4F);
        }
        byte[] toBytes() { return out.toByteArray(); }
    }

    private static final class MiniClassGen {
        private final ByteArrayOutputStream cpBytes = new ByteArrayOutputStream(256);
        private final DataOutputStream cpOut = new DataOutputStream(cpBytes);
        private final Map<String, Integer> cpMap = new LinkedHashMap<String, Integer>();
        private int cpCount = 1;
        private final int thisIdx, superIdx, codeUtfIdx;
        private final List<int[]> fields = new ArrayList<int[]>();
        private final List<byte[]> methods = new ArrayList<byte[]>();

        MiniClassGen(String thisName, String superName) throws IOException {
            this.thisIdx = addClass(thisName);
            this.superIdx = addClass(superName);
            this.codeUtfIdx = addUtf8("Code");
        }

        int addUtf8(String s) throws IOException {
            String k = "U:" + s;
            Integer cur = cpMap.get(k);
            if (cur != null) { return cur.intValue(); }
            cpOut.writeByte(1); cpOut.writeUTF(s);
            int id = cpCount++; cpMap.put(k, Integer.valueOf(id)); return id;
        }

        int addClass(String name) throws IOException {
            String k = "C:" + name;
            Integer cur = cpMap.get(k);
            if (cur != null) { return cur.intValue(); }
            int u = addUtf8(name);
            cpOut.writeByte(7); cpOut.writeShort(u);
            int id = cpCount++; cpMap.put(k, Integer.valueOf(id)); return id;
        }

        int addNat(String name, String desc) throws IOException {
            String k = "N:" + name + ":" + desc;
            Integer cur = cpMap.get(k);
            if (cur != null) { return cur.intValue(); }
            int nu = addUtf8(name); int du = addUtf8(desc);
            cpOut.writeByte(12); cpOut.writeShort(nu); cpOut.writeShort(du);
            int id = cpCount++; cpMap.put(k, Integer.valueOf(id)); return id;
        }

        int addField(int flags, String name, String desc) throws IOException {
            int nu = addUtf8(name); int du = addUtf8(desc);
            fields.add(new int[] { flags, nu, du });
            int nat = addNat(name, desc);
            cpOut.writeByte(9); cpOut.writeShort(thisIdx); cpOut.writeShort(nat);
            return cpCount++;
        }

        int addMethodref(String owner, String name, String desc) throws IOException {
            String k = "M:" + owner + ":" + name + ":" + desc;
            Integer cur = cpMap.get(k);
            if (cur != null) { return cur.intValue(); }
            int c = addClass(owner); int nat = addNat(name, desc);
            cpOut.writeByte(10); cpOut.writeShort(c); cpOut.writeShort(nat);
            int id = cpCount++; cpMap.put(k, Integer.valueOf(id)); return id;
        }

        void addMethod(int flags, String name, String desc, int maxStack, int maxLocals, byte[] code) throws IOException {
            int nu = addUtf8(name); int du = addUtf8(desc);
            ByteArrayOutputStream mb = new ByteArrayOutputStream(32 + code.length);
            DataOutputStream md = new DataOutputStream(mb);
            md.writeShort(flags); md.writeShort(nu); md.writeShort(du);
            md.writeShort(1); md.writeShort(codeUtfIdx); md.writeInt(12 + code.length);
            md.writeShort(maxStack); md.writeShort(maxLocals); md.writeInt(code.length);
            md.write(code); md.writeShort(0); md.writeShort(0);
            methods.add(mb.toByteArray());
        }

        byte[] build() throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream(512);
            DataOutputStream d = new DataOutputStream(out);
            d.writeInt(0xCAFEBABE); d.writeShort(0); d.writeShort(50);
            d.writeShort(cpCount); d.write(cpBytes.toByteArray());
            d.writeShort(0x0021); d.writeShort(thisIdx); d.writeShort(superIdx); d.writeShort(0);
            d.writeShort(fields.size());
            for (int i = 0; i < fields.size(); i++) {
                int[] f = fields.get(i);
                d.writeShort(f[0]); d.writeShort(f[1]); d.writeShort(f[2]); d.writeShort(0);
            }
            d.writeShort(methods.size());
            for (int i = 0; i < methods.size(); i++) {
                d.write(methods.get(i));
            }
            d.writeShort(0);
            return out.toByteArray();
        }
    }
}
