package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

/**
 * Pure Java 8, {@link SymbolTable}-driven {@link MethodHandle} adapter wiring
 * real Minecraft 1.21.1 hooks into {@link HostCoreRuntime}.
 *
 * <p>Every Minecraft class, field, and method lookup runs strictly through the
 * active {@link SymbolTable} ({@code MVMAP} v1); zero inline obfuscated names
 * or version ternaries exist here. Covers:
 * <ul>
 *   <li>Real {@code HF_TERRAIN_ATLAS_TEX}, {@code HF_LIGHTMAP_TEX_ID},
 *       {@code HF_EYE_IN_WATER}, framebuffer, depth-far, and camera matrices
 *       via {@link RenderFrameSync}.</li>
 *   <li>{@code EV_KEY}, {@code EV_CHAR}, {@code EV_MOUSE_BTN}, and
 *       {@code EV_SCROLL} transport plus DPI normalization via
 *       {@link InputDpiNormalizer}.</li>
 *   <li>Multi-player tracking keyed by {@code entityId} via
 *       {@link PlayerInvSync} (never indexing {@code players.get(0)}).</li>
 *   <li>Authoritative single-fire block events via {@link WorldEventGate}.</li>
 *   <li>{@code OUT_CAMERA_OVERRIDE}, {@code OUT_SET_ANGLES}, cursor grab, and
 *       fog color tinting.</li>
 *   <li>ABI v2 {@code CMD_SET_BLOCK} and {@code CMD_BLOCK_BATCH} (with
 *       {@code dim} and {@code stateMeta}) plus {@code CMD_MARK_SECTION_DIRTY}
 *       and {@code CMD_DIRTY_CHUNK}.</li>
 * </ul>
 */
public final class MinecraftAdapter21
    implements MarrowBridge.Dispatcher,
        HostCoreRuntime.ServerCommandListener,
        HostCoreRuntime.ClientCommandListener,
        MarrowBridge.ErrorSink {

    /** Numeric version tag for Minecraft 1.21.1 ({@code 12101}). */
    public static final int MC_VERSION = HostAbi.MC_1_21_1;

    /** ABI v2 {@code CMD_SET_BLOCK} fixed header length in bytes. */
    public static final int CMD_SET_BLOCK_HEADER_BYTES = 20;

    /** ABI v2 {@code CMD_BLOCK_BATCH} fixed header length in bytes. */
    public static final int CMD_BLOCK_BATCH_HEADER_BYTES = 16;

    /** ABI v2 {@code CMD_BLOCK_BATCH} per-edit stride in bytes ({@code BlockEdit}). */
    public static final int CMD_BLOCK_EDIT_BYTES = 16;

    /** ABI v2 {@code CMD_MARK_SECTION_DIRTY} payload length in bytes. */
    public static final int CMD_MARK_SECTION_DIRTY_BYTES = 12;

    /** ABI v2 {@code CMD_DIRTY_CHUNK} payload length in bytes. */
    public static final int CMD_DIRTY_CHUNK_BYTES = 16;

    /** Default Minecraft near clip plane in blocks. */
    public static final float DEFAULT_NEAR_PLANE = 0.05f;

    /** Canonical resource location for the 1.21.1 terrain block texture atlas. */
    public static final String BLOCKS_ATLAS_ID = "minecraft:textures/atlas/blocks.png";

    /** Optional hook applying a 16-bit Marrow {@code stateMeta} value to a {@code BlockState}. */
    public interface StateMetaMapper {
        /** Returns the target {@code BlockState} for {@code (block, baseState, stateMeta)}. */
        Object apply(Object block, Object baseState, int stateMeta);
    }

    /** Optional hook resolving a Marrow block {@code defId} or {@code stateId} to a {@code BlockState}. */
    public interface BlockStateResolver {
        /** Returns a host {@code BlockState} for {@code stateId}, or {@code null} to fall back to vanilla lookup. */
        Object resolve(int stateId, int stateMeta);
    }

    /** Optional hook bridging non-empty 1.21.1 {@code DataComponentPatch} values to {@code ComponentInternBridge} IDs. */
    public interface ComponentMetaCodec {
        /** Interns a non-empty {@code DataComponentPatch} and returns its {@code metaId} (or {@code 0}). */
        int internPatch(Object componentPatch, ComponentInternBridge bridge);
    }

    // Additional Mojang class names used by runtime MethodHandle binding.
    private static final String MOJANG_RENDER_SYSTEM = "com/mojang/blaze3d/systems/RenderSystem";
    private static final String MOJANG_TEXTURE_MANAGER = "net/minecraft/client/renderer/texture/TextureManager";
    private static final String MOJANG_ABSTRACT_TEXTURE = "net/minecraft/client/renderer/texture/AbstractTexture";
    private static final String MOJANG_TEXTURE_ATLAS = "net/minecraft/client/renderer/texture/TextureAtlas";
    private static final String MOJANG_FOG_TYPE = "net/minecraft/world/level/material/FogType";
    private static final String MOJANG_VEC3 = "net/minecraft/world/phys/Vec3";
    private static final String MOJANG_ENTITY = "net/minecraft/world/entity/Entity";
    private static final String MOJANG_LIVING_ENTITY = "net/minecraft/world/entity/LivingEntity";
    private static final String MOJANG_PLAYER = "net/minecraft/world/entity/player/Player";
    private static final String MOJANG_INVENTORY = "net/minecraft/world/entity/player/Inventory";
    private static final String MOJANG_ABSTRACT_MENU = "net/minecraft/world/inventory/AbstractContainerMenu";
    private static final String MOJANG_GAME_TYPE = "net/minecraft/world/level/GameType";
    private static final String MOJANG_ITEM = "net/minecraft/world/item/Item";
    private static final String MOJANG_ITEM_LIKE = "net/minecraft/world/level/ItemLike";
    private static final String MOJANG_ITEM_ENTITY = "net/minecraft/world/entity/item/ItemEntity";
    private static final String MOJANG_DATA_COMPONENT_PATCH = "net/minecraft/core/component/DataComponentPatch";
    private static final String MOJANG_BLOCK = "net/minecraft/world/level/block/Block";
    private static final String MOJANG_BLOCK_STATE = "net/minecraft/world/level/block/state/BlockState";
    private static final String MOJANG_BLOCK_STATE_BASE =
        "net/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase";
    private static final String MOJANG_STATE_DEFINITION = "net/minecraft/world/level/block/state/StateDefinition";
    private static final String MOJANG_REGISTRY = "net/minecraft/core/Registry";
    private static final String MOJANG_ID_MAP = "net/minecraft/core/IdMap";
    private static final String MOJANG_RESOURCE_LOCATION = "net/minecraft/resources/ResourceLocation";
    private static final String MOJANG_RESOURCE_KEY = "net/minecraft/resources/ResourceKey";
    private static final String MOJANG_DIRECTION = "net/minecraft/core/Direction";
    private static final String MOJANG_CHUNK_ACCESS = "net/minecraft/world/level/chunk/ChunkAccess";
    private static final String MOJANG_USE_ON_CONTEXT = "net/minecraft/world/item/context/UseOnContext";
    private static final String MOJANG_BLOCKABLE_EVENT_LOOP = "net/minecraft/util/thread/BlockableEventLoop";
    private static final String GAME_PROFILE_INTERNAL = "com/mojang/authlib/GameProfile";

    private static final int HOOK_BIT_WORLD_LOAD = 25;
    private static final int HOOK_BIT_WORLD_SAVE = 26;
    private static final int SET_BLOCK_NOTIFY_AND_CLIENT = 3;
    private static final int SET_BLOCK_CLIENT_ONLY = 2;
    private static final int MAX_HOTBAR_SLOT = 8;
    private static final int MAX_TRACKED_MOUSE_BUTTON = 31;

    private final HostCoreRuntime runtime;
    private final HostDiagRing diag;
    private final MethodHandles.Lookup lookup = MethodHandles.lookup();
    private final Set<String> loggedOnce = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private final ConcurrentHashMap<Long, Object> playersById = new ConcurrentHashMap<Long, Object>();
    private final ConcurrentHashMap<Long, Object> itemsByHash = new ConcurrentHashMap<Long, Object>();
    private final ConcurrentHashMap<Object, Long> itemHashCache = new ConcurrentHashMap<Object, Long>();
    private final MarrowBridge.Hooks17 fogHooks = new FogBridgeHooks();

    // Thread-confined client scratch buffers (zero heap allocation on hot paths).
    private final byte[] clientEventScratch = new byte[(int) HostAbi.EVENT_RECORD_BYTES];
    private final float[] mvScratch = new float[RenderFrameSync.MATRIX_FLOATS];
    private final float[] projScratch = new float[RenderFrameSync.MATRIX_FLOATS];
    private final float[] invScratch = new float[RenderFrameSync.MATRIX_FLOATS];
    private Object invMatrixTmp;
    private MethodHandle mhMatGet;
    private MethodHandle mhMatInvert;
    private Class<?> boundMatClass;
    private int mouseButtonsMask;
    private long lastWorldSyncFrame = -1L;

    // Thread-confined server scratch buffers.
    private final byte[] serverEventScratch = new byte[(int) HostAbi.EVENT_RECORD_BYTES];
    private final Set<Long> seenOnlineIds = new HashSet<Long>();

    // Cached host references and extension hooks.
    private volatile Object minecraftInstance;
    private volatile Object serverInstance;
    private volatile long windowHandle;
    private volatile Handles handles;
    private volatile Object cachedBlocksAtlasLoc;
    private volatile boolean itemIndexBuilt;
    private volatile StateMetaMapper stateMetaMapper;
    private volatile BlockStateResolver blockStateResolver;
    private volatile ComponentMetaCodec componentMetaCodec;
    private volatile boolean installed;

    // Counters for telemetry and testing.
    private volatile long netC2sCount;
    private volatile Object lastNetPacket;
    private volatile long dirtySectionEvents;
    private volatile long blocksSetCount;
    private volatile long dirtySectionCommands;

    /** Creates an adapter bound to {@code runtime}. Call {@link #install()} to wire into {@link MarrowBridge}. */
    public MinecraftAdapter21(HostCoreRuntime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.diag = runtime.diagnostics();
    }

    public HostCoreRuntime runtime() { return runtime; }
    public boolean isInstalled() { return installed; }
    public Object minecraft() { return minecraftInstance; }
    public Object server() { return serverInstance; }
    public long windowHandle() { return windowHandle; }
    public long netC2sCount() { return netC2sCount; }
    public Object lastNetPacket() { return lastNetPacket; }
    public long dirtySectionEvents() { return dirtySectionEvents; }
    public long blocksSetCount() { return blocksSetCount; }
    public long dirtySectionCommands() { return dirtySectionCommands; }

    public void setMinecraft(Object mc) { this.minecraftInstance = mc; }
    public void setServer(Object server) { this.serverInstance = server; }
    public void setStateMetaMapper(StateMetaMapper mapper) { this.stateMetaMapper = mapper; }
    public void setBlockStateResolver(BlockStateResolver resolver) { this.blockStateResolver = resolver; }
    public void setComponentMetaCodec(ComponentMetaCodec codec) { this.componentMetaCodec = codec; }

    /** Clears cached {@link MethodHandle} bindings so the next hook re-binds against the current {@link SymbolTable}. */
    public void invalidateBindings() {
        this.handles = null;
        this.cachedBlocksAtlasLoc = null;
        this.itemIndexBuilt = false;
        this.itemsByHash.clear();
        this.itemHashCache.clear();
    }

    /** Resolves the 1.21.1 bytecode hook plan from {@link HostCoreRuntime#symbolTable()}. */
    public Mc21PatchPlan buildPatchPlan(boolean headless) {
        return Mc21PatchPlan.resolve(runtime.symbolTable(), headless, runtime.isDedicatedServer(), diag);
    }

    /** Wires this adapter into {@link MarrowBridge} and {@link HostCoreRuntime}'s command listeners. */
    public synchronized void install() {
        runtime.installIntoBridge();
        MarrowBridge.errorSink = this;
        MarrowBridge.dispatcher = this;
        MarrowBridge.hooks17 = fogHooks;
        runtime.setServerCommandListener(this);
        runtime.setClientCommandListener(this);
        installed = true;
    }

    /** Detaches this adapter from {@link MarrowBridge} and {@link HostCoreRuntime}. */
    public synchronized void uninstall() {
        installed = false;
        if (MarrowBridge.dispatcher == this) {
            MarrowBridge.dispatcher = null;
        }
        if (MarrowBridge.hooks17 == fogHooks) {
            MarrowBridge.hooks17 = null;
        }
        if (MarrowBridge.errorSink == this) {
            MarrowBridge.errorSink = null;
        }
        runtime.setServerCommandListener(null);
        runtime.setClientCommandListener(null);
        runtime.uninstallFromBridge();
    }

    /** Encodes a canonical Minecraft dimension identifier into the Marrow 32-bit wire {@code dim} ID. */
    public static int encodeDimId(String dim) {
        if (dim == null || "minecraft:overworld".equals(dim)) {
            return 0;
        }
        if ("minecraft:the_nether".equals(dim)) {
            return -1;
        }
        if ("minecraft:the_end".equals(dim)) {
            return 1;
        }
        return (int) Xxh64.hash(dim);
    }

    /** Maps a 1.21.1 {@code FogType} enum instance to the {@link RenderFrameSync} eye submersion code. */
    public static int mapFogType(Object fogType) {
        if (fogType == null) {
            return RenderFrameSync.EYE_IN_AIR;
        }
        String name = (fogType instanceof Enum<?>) ? ((Enum<?>) fogType).name() : fogType.toString();
        if ("WATER".equals(name)) {
            return RenderFrameSync.EYE_IN_WATER;
        }
        if ("LAVA".equals(name)) {
            return RenderFrameSync.EYE_IN_LAVA;
        }
        if ("POWDER_SNOW".equals(name)) {
            return RenderFrameSync.EYE_IN_POWDER_SNOW;
        }
        return RenderFrameSync.EYE_IN_AIR;
    }

    // -------------------------------------------------------------------------
    // MarrowBridge.ErrorSink & lifecycle hooks
    // -------------------------------------------------------------------------

    @Override
    public void onHookError(String hook, Throwable error) {
        diag.error("MC21_BRIDGE_" + (hook == null ? "UNKNOWN" : hook), String.valueOf(error));
    }

    @Override
    public int onHook(long hookBit) {
        return runtime.dispatchIfActive(hookBit);
    }

    @Override
    public void onInit(Object mc, int versionTag) {
        if (mc != null) {
            this.minecraftInstance = mc;
            ensureHandles(mc);
        }
        if (runtime.backend().isBound() && !runtime.isInitialized()) {
            runtime.init(0L);
        }
    }

    @Override
    public void onTick(Object mc, int versionTag) {
        if (mc != null) {
            this.minecraftInstance = mc;
            ensureHandles(mc);
        }
        int out = runtime.onClientTick(mc, versionTag);
        applyClientControlOutputs(mc, out);
    }

    @Override
    public void onShutdown(Object mc) {
        playersById.clear();
        runtime.playerInvSync().clearAll();
        runtime.shutdown();
    }

    @Override
    public void onResize(Object target, int w, int h) {
        if (w > 0 && h > 0) {
            Handles hnd = handles;
            Object mc = minecraftInstance;
            if (hnd != null && mc != null) {
                syncViewport(hnd, mc);
                runtime.flushInputToHostFrame();
            } else {
                runtime.inputNormalizer().updateGlfwViewport(w, h, w, h, 0);
            }
        }
        runtime.onResize(target, w, h);
    }

    @Override
    public void onFrameBegin(Object mc) {
        if (mc != null) {
            this.minecraftInstance = mc;
        }
        Handles hnd = ensureHandles(mc);
        float pt = readPartialTick(hnd, mc, runtime.renderFrameSync().getPartialTick());
        if (hnd != null && mc != null) {
            syncFrameTargetsAndInput(hnd, mc);
            syncWorldAndCamera(hnd, mc, null, pt, true);
        }
        int out = runtime.onFrameBegin(mc);
        applyClientControlOutputs(mc, out);
    }

    @Override
    public void onWorldRenderInstanced(Object target, Object mv, Object proj, int tag) {
        Handles hnd = ensureHandles(target != null ? target : minecraftInstance);
        if (hnd != null) {
            syncWorldAndCamera(hnd, minecraftInstance, target, runtime.renderFrameSync().getPartialTick(), false);
        }
        syncWorldMatrices(mv, proj);
        runtime.flushRenderToHostFrame();
        runtime.dispatchIfActive(HostAbi.HOOK_WORLD_RENDER_INSTANCED);
    }

    @Override
    public void onWorldPost(Object target, Object mv, Object proj, int tag) {
        Handles hnd = ensureHandles(target != null ? target : minecraftInstance);
        if (hnd != null) {
            syncWorldAndCamera(hnd, minecraftInstance, target, runtime.renderFrameSync().getPartialTick(), false);
        }
        syncWorldMatrices(mv, proj);
        int out = runtime.onWorldPost(target, mv, proj, tag);
        applyCameraOverrideIfActive(hnd, minecraftInstance, out);
    }

    @Override
    public void onHud(Object target, float partialTick, int tag) {
        Object mc = minecraftInstance;
        Handles hnd = ensureHandles(target != null ? target : mc);
        float pt = partialTick != 0.0f ? partialTick : readPartialTick(hnd, mc, runtime.renderFrameSync().getPartialTick());
        int out = runtime.onHud2d(target, pt, tag);
        applyClientControlOutputs(mc, out);
    }

    /** Callback for {@code Gui.render(GuiGraphics, DeltaTracker)} keeping partial tick synchronized. */
    public void onGuiRender(Object gui, Object guiGraphics, Object deltaTracker, int tag) {
        Handles hnd = ensureHandles(gui != null ? gui : minecraftInstance);
        if (hnd != null && deltaTracker != null && hnd.mDeltaPartial != null) {
            try {
                float pt = (float) hnd.mDeltaPartial.invoke(deltaTracker, Boolean.FALSE);
                runtime.renderFrameSync().setPartialTick(pt);
            } catch (Throwable t) {
                handleInvokeError("DeltaTracker.getGameTimeDeltaPartialTick", t);
            }
        }
        runtime.dispatchIfActive(HostAbi.HOOK_HUD_CACHE);
    }

    @Override
    public void onFrameEnd(Object mc) {
        int out = runtime.onFrameEnd(mc);
        applyClientControlOutputs(mc != null ? mc : minecraftInstance, out);
    }

    @Override
    public void onScreenOverlay(Object screen, Object gfx, int mx, int my, float pt, int tag) {
        runtime.renderFrameSync().setPartialTick(pt);
        runtime.hostFrame().putInt(HostAbi.HF_MC_SCREEN_OPEN, screen != null ? 1 : 0);
    }

    /**
     * Terrain-pass {@code HEAD_VETO} callback for {@code LevelRenderer.renderSectionLayer}.
     * Returns {@code true} to skip vanilla section rendering when a mod sets {@code OUT_CANCEL_EVENT}.
     */
    public boolean onTerrainDraw(
        Object levelRenderer,
        Object renderType,
        double camX,
        double camY,
        double camZ,
        Object frustumMat,
        Object projMat,
        int versionTag
    ) {
        if ((runtime.activeHooksMask() & HostAbi.HOOK_TERRAIN_DRAW) == 0L) {
            return false;
        }
        syncWorldMatrices(frustumMat, projMat);
        runtime.flushRenderToHostFrame();
        int out = runtime.dispatchIfActive(HostAbi.HOOK_TERRAIN_DRAW);
        return (out & HostAbi.OUT_CANCEL_EVENT) != 0;
    }

    /** Notification fired after {@code LevelRenderer.setSectionDirty(int, int, int)}. */
    public void onSectionDirty(Object levelRenderer, int sx, int sy, int sz, int versionTag) {
        dirtySectionEvents++;
        runtime.hostFrame().putInt(HostAbi.HF_CHUNK_DIRTY, 1);
        runtime.dispatchIfActive(HostAbi.HOOK_TERRAIN_REBUILD);
    }

    /** Applies {@link MarrowBridge#fogOverrideRgba} to {@code FogRenderer}'s RGB channels and {@code RenderSystem.clearColor}. */
    public void applyFogOverride(int rgba) {
        if ((rgba & 0xFF) == 0) {
            return;
        }
        Handles hnd = ensureHandles(minecraftInstance);
        if (hnd == null || hnd.gFogRed == null || hnd.gFogGreen == null || hnd.gFogBlue == null
            || hnd.sFogRed == null || hnd.sFogGreen == null || hnd.sFogBlue == null) {
            return;
        }
        try {
            float r = MarrowBridge.blendFog((float) hnd.gFogRed.invoke(), rgba, 24);
            float g = MarrowBridge.blendFog((float) hnd.gFogGreen.invoke(), rgba, 16);
            float b = MarrowBridge.blendFog((float) hnd.gFogBlue.invoke(), rgba, 8);
            hnd.sFogRed.invoke(r);
            hnd.sFogGreen.invoke(g);
            hnd.sFogBlue.invoke(b);
            if (hnd.mRsClearColor != null) {
                hnd.mRsClearColor.invoke(r, g, b, 0.0f);
            }
        } catch (Throwable t) {
            handleInvokeError("FogRenderer.applyFogOverride", t);
        }
    }

    // -------------------------------------------------------------------------
    // Input hooks (EV_KEY, EV_CHAR, EV_MOUSE_BTN, EV_SCROLL)
    // -------------------------------------------------------------------------

    private boolean isForeignWindow(long window) {
        long active = this.windowHandle;
        return window != 0L && active != 0L && window != active;
    }

    /** Handles {@code KeyboardHandler.keyPress(long, int, int, int, int)}. Returns {@code true} to veto vanilla. */
    public boolean onKey(long window, int key, int scancode, int action, int mods) {
        if (isForeignWindow(window)) {
            return false;
        }
        InputDpiNormalizer norm = runtime.inputNormalizer();
        norm.setKeyModsMask(mods);
        if (InputDpiNormalizer.encodeKeyEvent(key, action, scancode, mods, clientEventScratch, 0)) {
            runtime.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
        }
        runtime.hostFrame().putByte(HostAbi.HF_KEY_MODS_MASK, (byte) norm.getKeyModsMask());
        int out = runtime.dispatchIfActive(HostAbi.HOOK_INPUT);
        boolean cancel = (out & HostAbi.OUT_CANCEL_EVENT) != 0;
        if (key == InputDpiNormalizer.KEY_ESCAPE) {
            if (action == InputDpiNormalizer.KEY_ACTION_RELEASE) {
                norm.onEscapeKeyEvent(action);
                return cancel;
            }
            if (cancel) {
                norm.onEscapeKeyEvent(action);
                return true;
            }
            return norm.shouldSuppressVanillaEscape(action);
        }
        return cancel;
    }

    /** Handles {@code KeyboardHandler.charTyped(long, int, int)}. Returns {@code true} to veto vanilla. */
    public boolean onChar(long window, int codepoint, int mods) {
        if (isForeignWindow(window)) {
            return false;
        }
        InputDpiNormalizer norm = runtime.inputNormalizer();
        norm.setKeyModsMask(mods);
        if (!InputDpiNormalizer.encodeCharEvent(codepoint, mods, clientEventScratch, 0)) {
            return false;
        }
        runtime.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
        int out = runtime.dispatchIfActive(HostAbi.HOOK_INPUT);
        return (out & HostAbi.OUT_CANCEL_EVENT) != 0;
    }

    /** Handles {@code MouseHandler.onMove(long, double, double)}. */
    public void onMouseMove(long window, double xpos, double ypos) {
        if (isForeignWindow(window)) {
            return;
        }
        InputDpiNormalizer.MousePos pos = runtime.inputNormalizer().updateGlfwMouse(xpos, ypos);
        OffHeapRegion frame = runtime.hostFrame();
        frame.putFloat(HostAbi.HF_MOUSE_X, pos.x);
        frame.putFloat(HostAbi.HF_MOUSE_Y, pos.y);
    }

    /** Handles {@code MouseHandler.onPress(long, int, int, int)}. Returns {@code true} to veto vanilla. */
    public boolean onMouseButton(long window, int button, int action, int mods) {
        if (isForeignWindow(window)) {
            return false;
        }
        InputDpiNormalizer norm = runtime.inputNormalizer();
        norm.setKeyModsMask(mods);
        if (button >= 0 && button <= MAX_TRACKED_MOUSE_BUTTON) {
            if (action == InputDpiNormalizer.KEY_ACTION_PRESS) {
                mouseButtonsMask |= (1 << button);
            } else if (action == InputDpiNormalizer.KEY_ACTION_RELEASE) {
                mouseButtonsMask &= ~(1 << button);
            }
            runtime.hostFrame().putInt(HostAbi.HF_MOUSE_BUTTONS, mouseButtonsMask);
        }
        if (InputDpiNormalizer.encodeMouseButtonEvent(button, action, mods, clientEventScratch, 0)) {
            runtime.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
        }
        int out = runtime.dispatchIfActive(HostAbi.HOOK_INPUT);
        return (out & HostAbi.OUT_CANCEL_EVENT) != 0;
    }

    /** Handles {@code MouseHandler.onScroll(long, double, double)}. Returns {@code true} to veto vanilla. */
    public boolean onScroll(long window, double dx, double dy) {
        if (isForeignWindow(window)) {
            return false;
        }
        int mods = runtime.inputNormalizer().getKeyModsMask();
        if (!InputDpiNormalizer.encodeScrollEvent((float) dx, (float) dy, mods, clientEventScratch, 0)) {
            return false;
        }
        runtime.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
        int out = runtime.dispatchIfActive(HostAbi.HOOK_INPUT);
        return (out & HostAbi.OUT_CANCEL_EVENT) != 0;
    }

    // -------------------------------------------------------------------------
    // Server lifecycle, multi-player PlayerInvSync, networking, world events
    // -------------------------------------------------------------------------

    @Override
    public void onServerTick(Object server) {
        if (server != null) {
            this.serverInstance = server;
            Handles hnd = ensureHandles(server);
            if (hnd != null) {
                syncAllPlayers(hnd, server);
            }
        }
        runtime.onServerTick(server);
    }

    @Override
    public void onRegisterContent(int tag) {
        runtime.dispatchIfActive(HostAbi.HOOK_REGISTER_CONTENT);
    }

    @Override
    public void onWorldEvent(int hookBitIdx, Object server, int tag) {
        if (server != null) {
            this.serverInstance = server;
        }
        if (hookBitIdx == HOOK_BIT_WORLD_LOAD) {
            runtime.onWorldLoad(server);
        } else if (hookBitIdx == HOOK_BIT_WORLD_SAVE) {
            runtime.onWorldSave();
        } else {
            runtime.dispatchIfActive(1L << (hookBitIdx & 63));
        }
    }

    @Override
    public void onChunkEvent(int kind, Object level, Object chunkOrPos, int tag) {
        Handles hnd = ensureHandles(level != null ? level : chunkOrPos);
        int cx = 0;
        int cz = 0;
        int dim = 0;
        if (hnd != null) {
            dim = readDimensionId(hnd, level);
            Object pos = chunkOrPos;
            if (pos != null && hnd.clsChunkPos != null && !hnd.clsChunkPos.isInstance(pos) && hnd.mChunkGetPos != null) {
                try {
                    pos = hnd.mChunkGetPos.invoke(pos);
                } catch (Throwable t) {
                    handleInvokeError("ChunkAccess.getPos", t);
                    pos = null;
                }
            }
            if (pos != null && hnd.gChunkPosX != null && hnd.gChunkPosZ != null) {
                try {
                    cx = (int) hnd.gChunkPosX.invoke(pos);
                    cz = (int) hnd.gChunkPosZ.invoke(pos);
                } catch (Throwable t) {
                    handleInvokeError("ChunkPos.x/z", t);
                }
            }
        }
        pushServerEvent(kind, 0, cx, cz, dim);
        long bit = kind == HostAbi.EV_CHUNK_LOAD ? HostAbi.HOOK_CHUNK_LOAD : HostAbi.HOOK_CHUNK_UNLOAD;
        runtime.dispatchIfActive(bit);
    }

    @Override
    public void onPlayerJoin(Object player) {
        if (player == null) {
            return;
        }
        Handles hnd = ensureHandles(player);
        long entityId = readEntityId(hnd, player);
        if (entityId != 0L) {
            playersById.put(Long.valueOf(entityId), player);
            if (hnd != null) {
                syncSinglePlayer(hnd, entityId, player);
            } else {
                runtime.playerInvSync().registerPlayer(entityId);
            }
            pushServerEvent(HostAbi.EV_PLAYER_JOIN, 0, (int) entityId, 0, 0);
        }
        runtime.dispatchIfActive(HostAbi.HOOK_PLAYER_JOIN);
    }

    @Override
    public void onPlayerLeave(Object player) {
        if (player == null) {
            return;
        }
        Handles hnd = ensureHandles(player);
        long entityId = readEntityId(hnd, player);
        if (entityId != 0L) {
            playersById.remove(Long.valueOf(entityId));
            runtime.playerInvSync().removePlayer(entityId);
            pushServerEvent(HostAbi.EV_PLAYER_LEAVE, 0, (int) entityId, 0, 0);
        }
        runtime.dispatchIfActive(HostAbi.HOOK_PLAYER_LEAVE);
    }

    @Override
    public void onNetC2S(Object packet) {
        netC2sCount++;
        lastNetPacket = packet;
        runtime.dispatchIfActive(HostAbi.HOOK_NET_C2S);
        runtime.drainServerCommands();
    }

    @Override
    public void onCommandExec(Object source, String cmd, int tag) {
        runtime.dispatchIfActive(HostAbi.HOOK_COMMAND_EXEC);
    }

    @Override
    public byte[] queryAsset(long pathHash) {
        return runtime.queryBytes(HostAbi.QUERY_ASSET_BYTES, pathHash);
    }

    @Override
    public byte[] queryClotSection(long sectionId) {
        return runtime.queryBytes(HostAbi.QUERY_CLOT_SECTION, sectionId);
    }

    @Override
    public double[] getBlockShapeBox(int defId) {
        double[][] boxes = runtime.shapeReader().lookupOutline(defId, Msh2ShapeReader.STATE_DEFAULT);
        if (boxes != null && boxes.length > 0 && boxes[0] != null && boxes[0].length >= 6) {
            double[] b = boxes[0];
            return new double[] {
                b[0] * 16.0d, b[1] * 16.0d, b[2] * 16.0d,
                b[3] * 16.0d, b[4] * 16.0d, b[5] * 16.0d
            };
        }
        return null;
    }

    /** Enters a player-initiated destroy scope on {@link WorldEventGate} to suppress nested passive removals. */
    public void enterPlayerDestroy() {
        runtime.worldEventGate().enterPlayerDestroy();
    }

    /** Exits the active player-initiated destroy scope on {@link WorldEventGate}. */
    public void exitPlayerDestroy() {
        runtime.worldEventGate().exitPlayerDestroy();
    }

    /** Routes a passive block removal through {@link WorldEventGate} so breaks nested in {@code destroyBlock} drop. */
    public int onPassiveBlockRemove(Object blockState, Object level, Object blockPos) {
        Handles hnd = ensureHandles(level != null ? level : blockPos);
        boolean clientSide = isClientSide(hnd, level);
        int dim = readDimensionId(hnd, level);
        long pos64 = readBlockPos64(hnd, blockPos);
        return runtime.onBlockEvent(
            clientSide,
            true,
            WorldEventGate.EV_BLOCK_BREAK,
            0L,
            dim,
            WorldEventGate.unpackX(pos64),
            WorldEventGate.unpackY(pos64),
            WorldEventGate.unpackZ(pos64),
            0,
            blockState,
            0,
            false,
            null
        );
    }

    @Override
    public int onBlockEvent(int kind, Object a, Object b, Object c, Object d0, int tag) {
        Object seed = a != null ? a : (b != null ? b : (c != null ? c : d0));
        Handles hnd = ensureHandles(seed);
        if (hnd == null) {
            return 0;
        }
        Object level = null;
        Object player = null;
        Object blockPos = null;
        int face = 0;
        int handOrdinal = 0;

        try {
            if (kind == HostAbi.EV_BLOCK_BREAK) {
                // a = ServerPlayerGameMode, b = BlockPos
                blockPos = b;
                if (a != null) {
                    if (hnd.gSpgmLevel != null) {
                        level = hnd.gSpgmLevel.invoke(a);
                    }
                    if (hnd.gSpgmPlayer != null) {
                        player = hnd.gSpgmPlayer.invoke(a);
                    }
                }
            } else if (kind == HostAbi.EV_BLOCK_PLACE) {
                // a = BlockItem, b = BlockPlaceContext (extends UseOnContext)
                if (b != null) {
                    if (hnd.mUocLevel != null) {
                        level = hnd.mUocLevel.invoke(b);
                    }
                    if (hnd.mUocPlayer != null) {
                        player = hnd.mUocPlayer.invoke(b);
                    }
                    if (hnd.mUocPos != null) {
                        blockPos = hnd.mUocPos.invoke(b);
                    }
                    if (hnd.mUocHand != null) {
                        handOrdinal = enumOrdinal(hnd.mUocHand.invoke(b));
                    }
                }
            } else if (kind == HostAbi.EV_BLOCK_INTERACT) {
                // a = Level, b = BlockHitResult, c = ServerPlayer, d0 = InteractionHand
                level = a;
                player = c;
                handOrdinal = enumOrdinal(d0);
                if (b != null) {
                    if (hnd.mHitPos != null) {
                        blockPos = hnd.mHitPos.invoke(b);
                    }
                    if (hnd.mHitDir != null) {
                        Object dir = hnd.mHitDir.invoke(b);
                        if (dir != null && hnd.mDir3d != null) {
                            face = (int) hnd.mDir3d.invoke(dir);
                        }
                    }
                }
            } else {
                return 0;
            }
        } catch (Throwable t) {
            handleInvokeError("onBlockEvent.extract(" + kind + ")", t);
            return 0;
        }

        boolean clientSide = isClientSide(hnd, level);
        int dim = readDimensionId(hnd, level);
        long pos64 = readBlockPos64(hnd, blockPos);
        long playerId = readEntityId(hnd, player);
        boolean sneaking = readSneaking(hnd, player);
        Object blockState = readBlockState(hnd, level, blockPos);
        Object heldStack = readHeldStack(hnd, player, handOrdinal);

        int out = runtime.onBlockEvent(
            clientSide,
            false,
            kind,
            playerId,
            dim,
            WorldEventGate.unpackX(pos64),
            WorldEventGate.unpackY(pos64),
            WorldEventGate.unpackZ(pos64),
            face,
            blockState,
            handOrdinal,
            sneaking,
            heldStack
        );
        if (kind == HostAbi.EV_BLOCK_BREAK) {
            // HEAD_VETO on destroyBlock branches on any non-zero value; only forward actual cancel bits.
            return WorldEventGate.isVetoed(out) ? HostAbi.OUT_CANCEL_EVENT : 0;
        }
        return out;
    }

    // -------------------------------------------------------------------------
    // ServerCommandListener & ClientCommandListener
    // -------------------------------------------------------------------------

    @Override
    public void onValidatedInventoryCommand(PlayerInvSync.ValidatedCommand command) {
        if (command == null || !command.isAccepted()) {
            return;
        }
        final Object player = playersById.get(Long.valueOf(command.playerEntityId()));
        if (player == null) {
            diag.warn("MC21_INV_UNKNOWN_PLAYER", "Validated inventory command for untracked player=" + command.playerEntityId());
            return;
        }
        final Handles hnd = ensureHandles(player);
        if (hnd == null) {
            return;
        }
        Object srv = activeServer(hnd);
        if (srv == null) {
            applyInventoryCommand(hnd, player, command);
        } else {
            runOnServer(hnd, srv, new Runnable() {
                @Override
                public void run() {
                    applyInventoryCommand(hnd, player, command);
                }
            });
        }
    }

    @Override
    public boolean onServerCommand(int opcode, int flags, byte[] payload, int offset, int length) {
        switch (opcode) {
            case HostAbi.CMD_SET_BLOCK:
                return handleSetBlock(flags, payload, offset, length);
            case HostAbi.CMD_BLOCK_BATCH:
                return handleBlockBatch(payload, offset, length);
            default:
                return false;
        }
    }

    @Override
    public boolean onClientCommand(int opcode, int flags, byte[] payload, int offset, int length) {
        switch (opcode) {
            case HostAbi.CMD_MARK_SECTION_DIRTY:
                return handleMarkSectionDirty(payload, offset, length);
            case HostAbi.CMD_DIRTY_CHUNK:
                return handleDirtyChunk(payload, offset, length);
            case HostAbi.CMD_CURSOR:
                return handleCursor(flags);
            case HostAbi.CMD_SELECT_HOTBAR:
                return handleSelectHotbar(flags, payload, offset, length);
            default:
                return false;
        }
    }

    private boolean handleSetBlock(int flags, byte[] payload, int offset, int length) {
        if (length < CMD_SET_BLOCK_HEADER_BYTES) {
            diag.warn("MC21_SET_BLOCK_SHORT", "CMD_SET_BLOCK payload too short: " + length);
            return true;
        }
        final int dim = Xxh64.le32(payload, offset);
        final int x = Xxh64.le32(payload, offset + 4);
        final int y = Xxh64.le32(payload, offset + 8);
        final int z = Xxh64.le32(payload, offset + 12);
        final int stateId = Xxh64.le32(payload, offset + 16);
        final int stateMeta = flags & 0xFFFF;
        final String blockId = length > CMD_SET_BLOCK_HEADER_BYTES
            ? trimNull(new String(payload, offset + CMD_SET_BLOCK_HEADER_BYTES,
                length - CMD_SET_BLOCK_HEADER_BYTES, StandardCharsets.UTF_8))
            : "";

        final Handles hnd = ensureHandles(activeServerOrMc());
        final Object srv = activeServer(hnd);
        if (hnd == null || srv == null) {
            diag.warn("MC21_SET_BLOCK_NO_SERVER", "CMD_SET_BLOCK ignored: no active server for dim=" + dim);
            return true;
        }
        blocksSetCount++;
        runOnServer(hnd, srv, new Runnable() {
            @Override
            public void run() {
                applySingleBlock(hnd, srv, dim, x, y, z, stateId, stateMeta, blockId, false);
            }
        });
        return true;
    }

    private boolean handleBlockBatch(byte[] payload, int offset, int length) {
        if (length < CMD_BLOCK_BATCH_HEADER_BYTES) {
            diag.warn("MC21_BLOCK_BATCH_SHORT", "CMD_BLOCK_BATCH payload too short: " + length);
            return true;
        }
        final int dim = Xxh64.le32(payload, offset);
        int rawCount = Xxh64.le32(payload, offset + 4);
        int batchFlags = Xxh64.le32(payload, offset + 8);
        int available = (length - CMD_BLOCK_BATCH_HEADER_BYTES) / CMD_BLOCK_EDIT_BYTES;
        if (rawCount <= 0 || available <= 0) {
            return true;
        }
        final int count = Math.min(rawCount, available);
        final boolean visualOnly = (batchFlags & 1) != 0;
        final int[] xs = new int[count];
        final int[] ys = new int[count];
        final int[] zs = new int[count];
        final int[] ids = new int[count];
        final int[] metas = new int[count];
        for (int i = 0; i < count; i++) {
            int eo = offset + CMD_BLOCK_BATCH_HEADER_BYTES + i * CMD_BLOCK_EDIT_BYTES;
            long pos64 = Xxh64.le64(payload, eo);
            xs[i] = WorldEventGate.unpackX(pos64);
            ys[i] = WorldEventGate.unpackY(pos64);
            zs[i] = WorldEventGate.unpackZ(pos64);
            ids[i] = Xxh64.le32(payload, eo + 8);
            metas[i] = (payload[eo + 12] & 0xFF) | ((payload[eo + 13] & 0xFF) << 8);
        }
        final Handles hnd = ensureHandles(activeServerOrMc());
        final Object srv = activeServer(hnd);
        if (hnd == null || srv == null) {
            diag.warn("MC21_BLOCK_BATCH_NO_SERVER", "CMD_BLOCK_BATCH ignored: no active server for dim=" + dim);
            return true;
        }
        blocksSetCount += count;
        runOnServer(hnd, srv, new Runnable() {
            @Override
            public void run() {
                applyBlockBatch(hnd, srv, dim, xs, ys, zs, ids, metas, visualOnly);
            }
        });
        return true;
    }

    private boolean handleMarkSectionDirty(byte[] payload, int offset, int length) {
        if (length < CMD_MARK_SECTION_DIRTY_BYTES) {
            diag.warn("MC21_DIRTY_SECTION_SHORT", "CMD_MARK_SECTION_DIRTY payload too short: " + length);
            return true;
        }
        int sx = Xxh64.le32(payload, offset);
        int sy = Xxh64.le32(payload, offset + 4);
        int sz = Xxh64.le32(payload, offset + 8);
        markSectionDirty(sx, sy, sz, false);
        return true;
    }

    private boolean handleDirtyChunk(byte[] payload, int offset, int length) {
        if (length < CMD_DIRTY_CHUNK_BYTES) {
            diag.warn("MC21_DIRTY_CHUNK_SHORT", "CMD_DIRTY_CHUNK payload too short: " + length);
            return true;
        }
        int bx = Xxh64.le32(payload, offset + 4);
        int by = Xxh64.le32(payload, offset + 8);
        int bz = Xxh64.le32(payload, offset + 12);
        markSectionDirty(bx >> 4, by >> 4, bz >> 4, true);
        return true;
    }

    private void markSectionDirty(int sx, int sy, int sz, boolean withNeighbors) {
        Object mc = minecraftInstance;
        Handles hnd = ensureHandles(mc);
        if (mc == null || hnd == null || hnd.gMcLevelRenderer == null) {
            return;
        }
        MethodHandle mh = withNeighbors ? hnd.mLrSetSectionDirtyNeighbors : hnd.mLrSetSectionDirty;
        if (mh == null) {
            mh = hnd.mLrSetSectionDirty;
        }
        if (mh == null) {
            return;
        }
        try {
            Object lr = hnd.gMcLevelRenderer.invoke(mc);
            if (lr != null) {
                mh.invoke(lr, sx, sy, sz);
                dirtySectionCommands++;
            }
        } catch (Throwable t) {
            handleInvokeError("LevelRenderer.setSectionDirty", t);
        }
    }

    private boolean handleCursor(int flags) {
        Object mc = minecraftInstance;
        Handles hnd = ensureHandles(mc);
        if (mc == null || hnd == null || hnd.gMcMouse == null) {
            return true;
        }
        try {
            Object mouse = hnd.gMcMouse.invoke(mc);
            if (mouse != null) {
                if ((flags & 1) != 0) {
                    if (hnd.mMouseRelease != null) {
                        hnd.mMouseRelease.invoke(mouse);
                    }
                } else if (hnd.mMouseGrab != null) {
                    hnd.mMouseGrab.invoke(mouse);
                }
            }
        } catch (Throwable t) {
            handleInvokeError("MouseHandler.cursor", t);
        }
        return true;
    }

    private boolean handleSelectHotbar(int flags, byte[] payload, int offset, int length) {
        int slot = length >= 4 ? Xxh64.le32(payload, offset)
            : (length >= 1 ? (payload[offset] & 0xFF) : (flags & 0xFF));
        if (slot < 0 || slot > MAX_HOTBAR_SLOT) {
            return true;
        }
        Object mc = minecraftInstance;
        Handles hnd = ensureHandles(mc);
        if (mc == null || hnd == null || hnd.gMcPlayer == null || hnd.mPlayerGetInv == null || hnd.sInvSelected == null) {
            return true;
        }
        try {
            Object player = hnd.gMcPlayer.invoke(mc);
            if (player != null) {
                Object inv = hnd.mPlayerGetInv.invoke(player);
                if (inv != null) {
                    hnd.sInvSelected.invoke(inv, slot);
                }
            }
        } catch (Throwable t) {
            handleInvokeError("Inventory.selected", t);
        }
        return true;
    }

    // -------------------------------------------------------------------------
    // Render, texture, camera, and input extraction
    // -------------------------------------------------------------------------

    private void syncFrameTargetsAndInput(Handles hnd, Object mc) {
        syncViewport(hnd, mc);
        RenderFrameSync rfs = runtime.renderFrameSync();
        OffHeapRegion frame = runtime.hostFrame();
        try {
            if (hnd.mMcMainRt != null) {
                Object rt = hnd.mMcMainRt.invoke(mc);
                if (rt != null) {
                    if (hnd.gRtFboId != null) {
                        rfs.setMainFboId((int) hnd.gRtFboId.invoke(rt));
                    }
                    if (hnd.mRtColorTex != null) {
                        frame.putInt(HostAbi.HF_MAIN_COLOR_TEX, (int) hnd.mRtColorTex.invoke(rt));
                    }
                    if (hnd.mRtDepthTex != null) {
                        frame.putInt(HostAbi.HF_MAIN_DEPTH_TEX, (int) hnd.mRtDepthTex.invoke(rt));
                    }
                    if (frame.getInt(HostAbi.HF_FB_WIDTH) <= 0 && hnd.gRtWidth != null && hnd.gRtHeight != null) {
                        int rw = (int) hnd.gRtWidth.invoke(rt);
                        int rh = (int) hnd.gRtHeight.invoke(rt);
                        if (rw > 0 && rh > 0) {
                            runtime.inputNormalizer().updateGlfwViewport(rw, rh, rw, rh, 0);
                        }
                    }
                }
            }
            if (hnd.gMcScreen != null) {
                frame.putInt(HostAbi.HF_MC_SCREEN_OPEN, hnd.gMcScreen.invoke(mc) != null ? 1 : 0);
            }
            if (hnd.gMcMouse != null && hnd.mMouseGrabbed != null) {
                Object mouse = hnd.gMcMouse.invoke(mc);
                if (mouse != null) {
                    frame.putInt(HostAbi.HF_CURSOR_GRABBED, ((boolean) hnd.mMouseGrabbed.invoke(mouse)) ? 1 : 0);
                }
            }
            syncTextures(hnd, mc, rfs);
        } catch (Throwable t) {
            handleInvokeError("syncFrameTargetsAndInput", t);
        }
    }

    private void syncViewport(Handles hnd, Object mc) {
        if (hnd.mMcWindow == null) {
            return;
        }
        try {
            Object win = hnd.mMcWindow.invoke(mc);
            if (win == null) {
                return;
            }
            if (hnd.mWinHandle != null) {
                this.windowHandle = (long) hnd.mWinHandle.invoke(win);
            }
            if (hnd.mWinWidth != null && hnd.mWinHeight != null
                && hnd.mWinScreenWidth != null && hnd.mWinScreenHeight != null) {
                int fbW = (int) hnd.mWinWidth.invoke(win);
                int fbH = (int) hnd.mWinHeight.invoke(win);
                int winW = (int) hnd.mWinScreenWidth.invoke(win);
                int winH = (int) hnd.mWinScreenHeight.invoke(win);
                int scale = hnd.mWinGuiScale != null
                    ? (int) Math.max(0L, Math.round((double) hnd.mWinGuiScale.invoke(win)))
                    : 0;
                if (fbW > 0 && fbH > 0) {
                    runtime.inputNormalizer().updateGlfwViewport(fbW, fbH, winW > 0 ? winW : fbW, winH > 0 ? winH : fbH, scale);
                }
            }
        } catch (Throwable t) {
            handleInvokeError("Window.syncViewport", t);
        }
    }

    private void syncTextures(Handles hnd, Object mc, RenderFrameSync rfs) {
        try {
            Object texMgr = (hnd.mMcTextureManager != null) ? hnd.mMcTextureManager.invoke(mc) : null;
            if (texMgr != null && hnd.mTmGetTexture != null && hnd.mTexGetId != null) {
                Object atlasLoc = resolveBlocksAtlasLocation(hnd);
                if (atlasLoc != null) {
                    Object atlasTex = hnd.mTmGetTexture.invoke(texMgr, atlasLoc);
                    if (atlasTex != null) {
                        rfs.setTerrainAtlasTexId((int) hnd.mTexGetId.invoke(atlasTex));
                    }
                }
            }
            Object gr = hnd.gMcGameRenderer != null ? hnd.gMcGameRenderer.invoke(mc) : null;
            if (gr != null && hnd.mGrLightTexture != null) {
                Object lt = hnd.mGrLightTexture.invoke(gr);
                if (lt != null) {
                    int lmId = readLightmapTexId(hnd, texMgr, lt);
                    if (lmId >= 0) {
                        rfs.setLightmapTexId(lmId);
                    }
                }
            }
        } catch (Throwable t) {
            handleInvokeError("syncTextures", t);
        }
    }

    private Object resolveBlocksAtlasLocation(Handles hnd) throws Throwable {
        Object cached = cachedBlocksAtlasLoc;
        if (cached != null) {
            return cached;
        }
        Object loc = null;
        if (hnd.gAtlasLocationBlocks != null) {
            loc = hnd.gAtlasLocationBlocks.invoke();
        }
        if (loc == null && hnd.mRlTryParse != null) {
            loc = hnd.mRlTryParse.invoke(BLOCKS_ATLAS_ID);
        }
        if (loc != null) {
            cachedBlocksAtlasLoc = loc;
        }
        return loc;
    }

    private int readLightmapTexId(Handles hnd, Object texMgr, Object lightTexture) throws Throwable {
        if (hnd.gLtDynamicTex != null && hnd.mTexGetId != null) {
            Object dynTex = hnd.gLtDynamicTex.invoke(lightTexture);
            if (dynTex != null) {
                return (int) hnd.mTexGetId.invoke(dynTex);
            }
        }
        if (texMgr != null && hnd.gLtTexLoc != null && hnd.mTmGetTexture != null && hnd.mTexGetId != null) {
            Object loc = hnd.gLtTexLoc.invoke(lightTexture);
            if (loc != null) {
                Object tex = hnd.mTmGetTexture.invoke(texMgr, loc);
                if (tex != null) {
                    return (int) hnd.mTexGetId.invoke(tex);
                }
            }
        }
        return -1;
    }

    private void syncWorldAndCamera(Handles hnd, Object mc, Object hookTarget, float partialTick, boolean force) {
        long curFrame = runtime.frameCount();
        if (!force && curFrame == lastWorldSyncFrame) {
            return;
        }
        lastWorldSyncFrame = curFrame;
        RenderFrameSync rfs = runtime.renderFrameSync();
        OffHeapRegion frame = runtime.hostFrame();
        rfs.setPartialTick(partialTick);
        try {
            Object lvl = (mc != null && hnd.gMcLevel != null) ? hnd.gMcLevel.invoke(mc) : null;
            if (lvl != null) {
                if (hnd.mLevelDayTime != null) {
                    frame.putLong(HostAbi.HF_WORLD_TIME_TICKS, (long) hnd.mLevelDayTime.invoke(lvl));
                }
                if (hnd.mLevelRain != null) {
                    frame.putFloat(HostAbi.HF_RAIN_STRENGTH, (float) hnd.mLevelRain.invoke(lvl, partialTick));
                }
                if (hnd.mLevelThunder != null) {
                    frame.putFloat(HostAbi.HF_THUNDER_STRENGTH, (float) hnd.mLevelThunder.invoke(lvl, partialTick));
                }
                frame.putInt(HostAbi.HF_DIMENSION_ID, readDimensionId(hnd, lvl));
            }
            Object player = (mc != null && hnd.gMcPlayer != null) ? hnd.gMcPlayer.invoke(mc) : null;
            if (player != null) {
                long eid = readEntityId(hnd, player);
                if (eid != 0L) {
                    frame.putLong(HostAbi.HF_LOCAL_PLAYER_ENTITY, eid);
                }
                if (hnd.mLivingHealth != null) {
                    frame.putFloat(HostAbi.HF_PLAYER_HEALTH, (float) hnd.mLivingHealth.invoke(player));
                }
            }
            Object gr = (mc != null && hnd.gMcGameRenderer != null) ? hnd.gMcGameRenderer.invoke(mc) : null;
            if (gr == null && hookTarget != null && hnd.clsGameRenderer != null && hnd.clsGameRenderer.isInstance(hookTarget)) {
                gr = hookTarget;
            }
            if (gr != null) {
                if (hnd.mGrDepthFar != null) {
                    float df = (float) hnd.mGrDepthFar.invoke(gr);
                    if (df > DEFAULT_NEAR_PLANE) {
                        rfs.setDepthRange(DEFAULT_NEAR_PLANE, df);
                    }
                } else if (hnd.mGrRenderDistance != null) {
                    float rd = (float) hnd.mGrRenderDistance.invoke(gr);
                    if (rd > DEFAULT_NEAR_PLANE) {
                        rfs.setDepthRange(DEFAULT_NEAR_PLANE, rd * 4.0f);
                    }
                }
                if (hnd.mGrMainCamera != null) {
                    Object cam = hnd.mGrMainCamera.invoke(gr);
                    if (cam != null) {
                        syncCamera(hnd, cam, rfs, frame);
                    }
                }
            }
        } catch (Throwable t) {
            handleInvokeError("syncWorldAndCamera", t);
        }
    }

    private void syncCamera(Handles hnd, Object cam, RenderFrameSync rfs, OffHeapRegion frame) throws Throwable {
        if (hnd.mCamPos != null && hnd.gVecX != null && hnd.gVecY != null && hnd.gVecZ != null) {
            Object v = hnd.mCamPos.invoke(cam);
            if (v != null) {
                double x = (double) hnd.gVecX.invoke(v);
                double y = (double) hnd.gVecY.invoke(v);
                double z = (double) hnd.gVecZ.invoke(v);
                float pitch = hnd.mCamXRot != null ? (float) hnd.mCamXRot.invoke(cam) : 0.0f;
                float yaw = hnd.mCamYRot != null ? (float) hnd.mCamYRot.invoke(cam) : 0.0f;
                rfs.setCamera(x, y, z, yaw, pitch);
                frame.putInt(HostAbi.HF_PLAYER_BLOCK_POS, (int) Math.floor(x));
                frame.putInt(HostAbi.HF_PLAYER_BLOCK_POS + 4L, (int) Math.floor(y));
                frame.putInt(HostAbi.HF_PLAYER_BLOCK_POS + 8L, (int) Math.floor(z));
            }
        }
        if (hnd.mCamFluidInCamera != null) {
            rfs.setEyeInWater(mapFogType(hnd.mCamFluidInCamera.invoke(cam)));
        }
    }

    private void syncWorldMatrices(Object mv, Object proj) {
        RenderFrameSync rfs = runtime.renderFrameSync();
        OffHeapRegion frame = runtime.hostFrame();
        if (mv != null && readMatrix4f(mv, mvScratch)) {
            rfs.setModelView(mvScratch);
            if (invertMatrix4f(mv, invScratch)) {
                writeFloatArray(frame, HostAbi.HF_GBUFFER_MV_INV, invScratch);
            }
        }
        if (proj != null && readMatrix4f(proj, projScratch)) {
            rfs.setProjection(projScratch);
            if (invertMatrix4f(proj, invScratch)) {
                writeFloatArray(frame, HostAbi.HF_GBUFFER_PROJ_INV, invScratch);
            }
        }
    }

    private boolean readMatrix4f(Object mat, float[] dst) {
        try {
            Class<?> cls = mat.getClass();
            if (cls != boundMatClass) {
                Method mGet = cls.getMethod("get", float[].class);
                mhMatGet = lookup.unreflect(mGet);
                Method mInv = null;
                try {
                    mInv = cls.getMethod("invert", cls);
                } catch (NoSuchMethodException e) {
                    diag.info("MC21_MAT_NO_INVERT", "Matrix class " + cls.getName() + " lacks invert(self): " + e.getMessage());
                }
                mhMatInvert = mInv != null ? lookup.unreflect(mInv) : null;
                invMatrixTmp = mInv != null ? cls.getConstructor().newInstance() : null;
                boundMatClass = cls;
            }
            if (mhMatGet == null) {
                return false;
            }
            mhMatGet.invoke(mat, dst);
            return true;
        } catch (Throwable t) {
            handleInvokeError("Matrix4f.get", t);
            return false;
        }
    }

    private boolean invertMatrix4f(Object mat, float[] dst) {
        if (mhMatInvert == null || invMatrixTmp == null || mhMatGet == null) {
            return false;
        }
        try {
            Object inv = mhMatInvert.invoke(mat, invMatrixTmp);
            if (inv == null) {
                return false;
            }
            mhMatGet.invoke(inv, dst);
            return true;
        } catch (Throwable t) {
            handleInvokeError("Matrix4f.invert", t);
            return false;
        }
    }

    private static void writeFloatArray(OffHeapRegion frame, long baseOffset, float[] src) {
        for (int i = 0; i < src.length; i++) {
            frame.putFloat(baseOffset + (i * 4L), src[i]);
        }
    }

    private float readPartialTick(Handles hnd, Object mc, float fallback) {
        if (hnd == null || mc == null || hnd.mMcTimer == null || hnd.mDeltaPartial == null) {
            return fallback;
        }
        try {
            Object timer = hnd.mMcTimer.invoke(mc);
            if (timer != null) {
                return (float) hnd.mDeltaPartial.invoke(timer, Boolean.FALSE);
            }
        } catch (Throwable t) {
            handleInvokeError("Minecraft.getTimer", t);
        }
        return fallback;
    }

    private void applyClientControlOutputs(Object mc, int outFlags) {
        Handles hnd = handles;
        if (mc == null || hnd == null) {
            return;
        }
        applyCameraOverrideIfActive(hnd, mc, outFlags);
        if ((outFlags & HostAbi.OUT_GRAB_CURSOR) != 0) {
            handleCursor(0);
        } else if ((outFlags & HostAbi.OUT_UNGRAB_CURSOR) != 0) {
            handleCursor(1);
        }
        if ((outFlags & HostAbi.OUT_QUIT) != 0 && hnd.mMcStop != null) {
            try {
                hnd.mMcStop.invoke(mc);
            } catch (Throwable t) {
                handleInvokeError("Minecraft.stop", t);
            }
        }
    }

    private void applyCameraOverrideIfActive(Handles hnd, Object mc, int outFlags) {
        RenderFrameSync rfs = runtime.renderFrameSync();
        if (!rfs.isCameraOverrideActive() || hnd == null || mc == null) {
            return;
        }
        RenderFrameSync.CameraOverride ov = rfs.getActiveOverride();
        if (!ov.active || !ov.isValid()) {
            return;
        }
        try {
            if (hnd.gMcGameRenderer != null && hnd.mGrMainCamera != null) {
                Object gr = hnd.gMcGameRenderer.invoke(mc);
                Object cam = gr != null ? hnd.mGrMainCamera.invoke(gr) : null;
                if (cam != null) {
                    if (hnd.mCamSetPos != null) {
                        hnd.mCamSetPos.invoke(cam, ov.x, ov.y, ov.z);
                    }
                    if (hnd.mCamSetRot != null) {
                        // Camera.setRotation takes (yRot, xRot) = (yaw, pitch).
                        hnd.mCamSetRot.invoke(cam, ov.yaw, ov.pitch);
                    }
                }
            }
            if ((outFlags & HostAbi.OUT_SET_ANGLES) != 0 && hnd.gMcPlayer != null) {
                Object player = hnd.gMcPlayer.invoke(mc);
                if (player != null) {
                    if (hnd.mEntSetYRot != null) {
                        hnd.mEntSetYRot.invoke(player, ov.yaw);
                    }
                    if (hnd.mEntSetXRot != null) {
                        hnd.mEntSetXRot.invoke(player, ov.pitch);
                    }
                    if (hnd.mEntSetYHeadRot != null) {
                        hnd.mEntSetYHeadRot.invoke(player, ov.yaw);
                    }
                }
            }
        } catch (Throwable t) {
            handleInvokeError("applyCameraOverride", t);
        }
    }

    // -------------------------------------------------------------------------
    // Multi-player PlayerInvSync & inventory command helpers
    // -------------------------------------------------------------------------

    private void syncAllPlayers(Handles hnd, Object server) {
        if (hnd.mSrvPlayerList == null || hnd.mPlGetPlayers == null) {
            return;
        }
        try {
            Object plist = hnd.mSrvPlayerList.invoke(server);
            if (plist == null) {
                return;
            }
            Object listObj = hnd.mPlGetPlayers.invoke(plist);
            if (!(listObj instanceof List<?>)) {
                return;
            }
            List<?> players = (List<?>) listObj;
            seenOnlineIds.clear();
            for (int i = 0; i < players.size(); i++) {
                Object player = players.get(i);
                if (player == null) {
                    continue;
                }
                long eid = readEntityId(hnd, player);
                if (eid == 0L) {
                    continue;
                }
                Long key = Long.valueOf(eid);
                seenOnlineIds.add(key);
                playersById.put(key, player);
                syncSinglePlayer(hnd, eid, player);
            }
            Iterator<Long> it = playersById.keySet().iterator();
            while (it.hasNext()) {
                Long id = it.next();
                if (!seenOnlineIds.contains(id)) {
                    it.remove();
                    runtime.playerInvSync().removePlayer(id.longValue());
                }
            }
        } catch (Throwable t) {
            handleInvokeError("syncAllPlayers", t);
        }
    }

    private void syncSinglePlayer(final Handles hnd, long entityId, final Object player) {
        try {
            long uuidHi = 0L;
            long uuidLo = 0L;
            if (hnd.mEntGetUuid != null) {
                Object u = hnd.mEntGetUuid.invoke(player);
                if (u instanceof UUID) {
                    UUID uuid = (UUID) u;
                    uuidHi = uuid.getMostSignificantBits();
                    uuidLo = uuid.getLeastSignificantBits();
                }
            }
            String name = "";
            if (hnd.mPlayerGameProfile != null && hnd.mProfileGetName != null) {
                Object gp = hnd.mPlayerGameProfile.invoke(player);
                if (gp != null) {
                    Object n = hnd.mProfileGetName.invoke(gp);
                    if (n != null) {
                        name = n.toString();
                    }
                }
            }
            Object level = hnd.mEntLevel != null ? hnd.mEntLevel.invoke(player) : null;
            int dim = readDimensionId(hnd, level);
            double x = hnd.mEntGetX != null ? (double) hnd.mEntGetX.invoke(player) : 0.0d;
            double y = hnd.mEntGetY != null ? (double) hnd.mEntGetY.invoke(player) : 0.0d;
            double z = hnd.mEntGetZ != null ? (double) hnd.mEntGetZ.invoke(player) : 0.0d;
            float yaw = hnd.mEntGetYRot != null ? (float) hnd.mEntGetYRot.invoke(player) : 0.0f;
            float pitch = hnd.mEntGetXRot != null ? (float) hnd.mEntGetXRot.invoke(player) : 0.0f;
            final Object inv = hnd.mPlayerGetInv != null ? hnd.mPlayerGetInv.invoke(player) : null;
            int selected = (inv != null && hnd.gInvSelected != null) ? (int) hnd.gInvSelected.invoke(inv) : 0;
            int gameMode = readGameMode(hnd, player);

            PlayerInvSync sync = runtime.playerInvSync();
            sync.upsertPlayer(entityId, uuidHi, uuidLo, name, dim, x, y, z, yaw, pitch, selected, gameMode);

            if (inv == null || hnd.mInvGetItem == null) {
                return;
            }
            final int invSize = hnd.mInvSize != null
                ? Math.min(PlayerInvSync.PLAYER_INV_SLOTS, Math.max(0, (int) hnd.mInvSize.invoke(inv)))
                : PlayerInvSync.PLAYER_INV_SLOTS;
            final Object menu = activeMenu(hnd, player);
            final Object carried = (menu != null && hnd.mMenuGetCarried != null) ? hnd.mMenuGetCarried.invoke(menu) : null;

            sync.syncInventory(entityId, new PlayerInvSync.SlotReader() {
                @Override
                public void read(int slot, PlayerInvSync.MutableSlot out) {
                    if (slot == PlayerInvSync.PLAYER_CARRIED_SLOT) {
                        fillMutableSlot(hnd, carried, out);
                    } else if (slot < invSize) {
                        try {
                            fillMutableSlot(hnd, hnd.mInvGetItem.invoke(inv, slot), out);
                        } catch (Throwable t) {
                            handleInvokeError("Inventory.getItem", t);
                            out.clear();
                        }
                    } else {
                        out.clear();
                    }
                }
            });
        } catch (Throwable t) {
            handleInvokeError("syncSinglePlayer(" + entityId + ")", t);
        }
    }

    private void fillMutableSlot(Handles hnd, Object stack, PlayerInvSync.MutableSlot out) {
        if (stack == null) {
            out.clear();
            return;
        }
        try {
            if (hnd.mStackEmpty != null && (boolean) hnd.mStackEmpty.invoke(stack)) {
                out.clear();
                return;
            }
            Object item = hnd.mStackGetItem != null ? hnd.mStackGetItem.invoke(stack) : null;
            int count = hnd.mStackGetCount != null ? (int) hnd.mStackGetCount.invoke(stack) : 0;
            if (item == null || count <= 0) {
                out.clear();
                return;
            }
            long hash = resolveItemHash(hnd, item);
            if (hash == 0L) {
                out.clear();
                return;
            }
            int maxStack = hnd.mStackMaxSize != null
                ? (int) hnd.mStackMaxSize.invoke(stack)
                : PlayerInvSync.DEFAULT_MAX_STACK;
            int metaId = ComponentInternBridge.META_ID_EMPTY;
            ComponentMetaCodec codec = componentMetaCodec;
            if (codec != null && hnd.mStackPatch != null) {
                Object patch = hnd.mStackPatch.invoke(stack);
                if (patch != null && (hnd.mPatchEmpty == null || !(boolean) hnd.mPatchEmpty.invoke(patch))) {
                    metaId = codec.internPatch(patch, runtime.componentBridge());
                }
            }
            out.set(hash, count, maxStack > 0 ? maxStack : PlayerInvSync.DEFAULT_MAX_STACK, metaId);
        } catch (Throwable t) {
            handleInvokeError("fillMutableSlot", t);
            out.clear();
        }
    }

    private void applyInventoryCommand(Handles hnd, Object player, PlayerInvSync.ValidatedCommand cmd) {
        try {
            Object stack = buildItemStack(hnd, cmd.itemHash(), cmd.isEmptyStack() ? 0 : cmd.count());
            if (stack == null) {
                return;
            }
            int op = cmd.opcode();
            if (op == HostAbi.CMD_SET_PLAYER_SLOT) {
                Object inv = hnd.mPlayerGetInv != null ? hnd.mPlayerGetInv.invoke(player) : null;
                if (inv != null && hnd.mInvSetItem != null) {
                    hnd.mInvSetItem.invoke(inv, cmd.slot(), stack);
                    broadcastMenu(hnd, player);
                }
            } else if (op == HostAbi.CMD_SET_CARRIED) {
                Object menu = activeMenu(hnd, player);
                if (menu != null && hnd.mMenuSetCarried != null) {
                    hnd.mMenuSetCarried.invoke(menu, stack);
                    broadcastMenu(hnd, player);
                }
            } else if (op == HostAbi.CMD_DROP_ITEM) {
                if (!cmd.isEmptyStack() && hnd.mPlayerDrop != null) {
                    hnd.mPlayerDrop.invoke(player, stack, Boolean.FALSE);
                }
            }
        } catch (Throwable t) {
            handleInvokeError("applyInventoryCommand(" + cmd.opcode() + ")", t);
        }
    }

    private Object buildItemStack(Handles hnd, long itemHash, int count) throws Throwable {
        if (count <= 0 || itemHash == 0L) {
            return hnd.gStackEmpty != null ? hnd.gStackEmpty.invoke() : null;
        }
        ensureItemIndex(hnd);
        Object item = itemsByHash.get(Long.valueOf(itemHash));
        if (item == null) {
            diag.warn("MC21_ITEM_HASH_MISS", "Unknown item hash 0x" + Long.toHexString(itemHash));
            return null;
        }
        if (hnd.cItemStack != null) {
            return hnd.cItemStack.invoke(item, count);
        }
        if (hnd.mItemDefaultStack != null && hnd.mStackSetCount != null) {
            Object st = hnd.mItemDefaultStack.invoke(item);
            if (st != null) {
                hnd.mStackSetCount.invoke(st, count);
            }
            return st;
        }
        return null;
    }

    private void ensureItemIndex(Handles hnd) {
        if (itemIndexBuilt || hnd.gRegItem == null || hnd.mRegGetKey == null) {
            return;
        }
        try {
            Object reg = hnd.gRegItem.invoke();
            if (!(reg instanceof Iterable<?>)) {
                return;
            }
            for (Object item : (Iterable<?>) reg) {
                if (item == null) {
                    continue;
                }
                Object key = hnd.mRegGetKey.invoke(reg, item);
                if (key != null) {
                    long h = Xxh64.hash(key.toString());
                    itemsByHash.putIfAbsent(Long.valueOf(h), item);
                    itemHashCache.putIfAbsent(item, Long.valueOf(h));
                }
            }
            itemIndexBuilt = true;
        } catch (Throwable t) {
            handleInvokeError("ensureItemIndex", t);
        }
    }

    private long resolveItemHash(Handles hnd, Object item) throws Throwable {
        Long cached = itemHashCache.get(item);
        if (cached != null) {
            return cached.longValue();
        }
        if (hnd.gRegItem != null && hnd.mRegGetKey != null) {
            Object reg = hnd.gRegItem.invoke();
            if (reg != null) {
                Object key = hnd.mRegGetKey.invoke(reg, item);
                if (key != null) {
                    long h = Xxh64.hash(key.toString());
                    itemHashCache.putIfAbsent(item, Long.valueOf(h));
                    itemsByHash.putIfAbsent(Long.valueOf(h), item);
                    return h;
                }
            }
        }
        return 0L;
    }

    private Object activeMenu(Handles hnd, Object player) throws Throwable {
        Object menu = hnd.gPlayerContainerMenu != null ? hnd.gPlayerContainerMenu.invoke(player) : null;
        if (menu == null && hnd.gPlayerInvMenu != null) {
            menu = hnd.gPlayerInvMenu.invoke(player);
        }
        return menu;
    }

    private void broadcastMenu(Handles hnd, Object player) throws Throwable {
        Object menu = activeMenu(hnd, player);
        if (menu != null && hnd.mMenuBroadcast != null) {
            hnd.mMenuBroadcast.invoke(menu);
        }
    }

    // -------------------------------------------------------------------------
    // World mutation helpers (CMD_SET_BLOCK, CMD_BLOCK_BATCH)
    // -------------------------------------------------------------------------

    private void applySingleBlock(
        Handles hnd, Object server, int dim, int x, int y, int z,
        int stateId, int stateMeta, String blockId, boolean visualOnly
    ) {
        Object level = resolveLevel(hnd, server, dim);
        if (level == null || hnd.cBlockPos == null) {
            return;
        }
        try {
            Object pos = hnd.cBlockPos.invoke(x, y, z);
            String norm = normalizeBlockId(blockId);
            if ((norm != null && "minecraft:air".equals(norm)) || (norm == null && stateId == 0)) {
                if (hnd.mLevelRemoveBlock != null) {
                    hnd.mLevelRemoveBlock.invoke(level, pos, Boolean.FALSE);
                }
                return;
            }
            Object state = resolveBlockState(hnd, stateId, stateMeta, norm);
            if (state != null && hnd.mLevelSetBlock != null) {
                hnd.mLevelSetBlock.invoke(level, pos, state,
                    visualOnly ? SET_BLOCK_CLIENT_ONLY : SET_BLOCK_NOTIFY_AND_CLIENT);
            }
        } catch (Throwable t) {
            handleInvokeError("applySingleBlock", t);
        }
    }

    private void applyBlockBatch(
        Handles hnd, Object server, int dim,
        int[] xs, int[] ys, int[] zs, int[] ids, int[] metas, boolean visualOnly
    ) {
        Object level = resolveLevel(hnd, server, dim);
        if (level == null || hnd.cBlockPos == null) {
            return;
        }
        int setFlags = visualOnly ? SET_BLOCK_CLIENT_ONLY : SET_BLOCK_NOTIFY_AND_CLIENT;
        try {
            for (int i = 0; i < xs.length; i++) {
                Object pos = hnd.cBlockPos.invoke(xs[i], ys[i], zs[i]);
                if (ids[i] == 0) {
                    if (hnd.mLevelRemoveBlock != null) {
                        hnd.mLevelRemoveBlock.invoke(level, pos, Boolean.FALSE);
                    }
                    continue;
                }
                Object state = resolveBlockState(hnd, ids[i], metas[i], null);
                if (state != null && hnd.mLevelSetBlock != null) {
                    hnd.mLevelSetBlock.invoke(level, pos, state, setFlags);
                }
            }
        } catch (Throwable t) {
            handleInvokeError("applyBlockBatch", t);
        }
    }

    private Object resolveBlockState(Handles hnd, int stateId, int stateMeta, String normId) throws Throwable {
        if (normId != null) {
            if (hnd.gRegBlock == null || hnd.mRlTryParse == null || hnd.mRegContains == null || hnd.mRegGet == null) {
                return null;
            }
            Object reg = hnd.gRegBlock.invoke();
            Object rl = hnd.mRlTryParse.invoke(normId);
            if (reg == null || rl == null || !(boolean) hnd.mRegContains.invoke(reg, rl)) {
                diag.warn("MC21_BLOCK_ID_MISS", "Unknown block id: " + normId);
                return null;
            }
            Object blk = hnd.mRegGet.invoke(reg, rl);
            if (blk == null || hnd.mBlockDefaultState == null) {
                return null;
            }
            Object base = hnd.mBlockDefaultState.invoke(blk);
            return stateMeta != 0 ? applyStateMeta(hnd, blk, base, stateMeta) : base;
        }
        BlockStateResolver custom = blockStateResolver;
        if (custom != null) {
            Object resolved = custom.resolve(stateId, stateMeta);
            if (resolved != null) {
                return resolved;
            }
        }
        if (hnd.mBlockStateById != null) {
            Object st = hnd.mBlockStateById.invoke(stateId);
            if (st != null) {
                if (stateMeta != 0 && hnd.mStateGetBlock != null) {
                    Object blk = hnd.mStateGetBlock.invoke(st);
                    return applyStateMeta(hnd, blk, st, stateMeta);
                }
                return st;
            }
        }
        if (stateId > 0 && hnd.gRegBlock != null && hnd.mIdMapById != null && hnd.mBlockDefaultState != null) {
            Object reg = hnd.gRegBlock.invoke();
            Object blk = reg != null ? hnd.mIdMapById.invoke(reg, stateId) : null;
            if (blk != null) {
                Object base = hnd.mBlockDefaultState.invoke(blk);
                return stateMeta != 0 ? applyStateMeta(hnd, blk, base, stateMeta) : base;
            }
        }
        return null;
    }

    private Object applyStateMeta(Handles hnd, Object block, Object baseState, int stateMeta) throws Throwable {
        if (block == null || stateMeta == 0) {
            return baseState;
        }
        StateMetaMapper mapper = stateMetaMapper;
        if (mapper != null) {
            Object mapped = mapper.apply(block, baseState, stateMeta);
            if (mapped != null) {
                return mapped;
            }
        }
        if (hnd.mBlockStateDef != null && hnd.mStateDefPossible != null) {
            Object def = hnd.mBlockStateDef.invoke(block);
            if (def != null) {
                Object possible = hnd.mStateDefPossible.invoke(def);
                if (possible instanceof List<?>) {
                    List<?> list = (List<?>) possible;
                    if (stateMeta >= 0 && stateMeta < list.size()) {
                        Object chosen = list.get(stateMeta);
                        if (chosen != null) {
                            return chosen;
                        }
                    }
                }
            }
        }
        return baseState;
    }

    private Object resolveLevel(Handles hnd, Object server, int dim) {
        if (server == null) {
            return null;
        }
        try {
            if (dim == 0 && hnd.mSrvOverworld != null) {
                return hnd.mSrvOverworld.invoke(server);
            }
            if (hnd.mSrvAllLevels != null) {
                Object all = hnd.mSrvAllLevels.invoke(server);
                if (all instanceof Iterable<?>) {
                    for (Object lvl : (Iterable<?>) all) {
                        if (readDimensionId(hnd, lvl) == dim) {
                            return lvl;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            handleInvokeError("resolveLevel(" + dim + ")", t);
        }
        return null;
    }

    private void runOnServer(Handles hnd, Object server, Runnable task) {
        if (server == null) {
            return;
        }
        boolean sameThread = false;
        if (hnd != null && hnd.mLoopIsSameThread != null) {
            try {
                sameThread = (boolean) hnd.mLoopIsSameThread.invoke(server);
            } catch (Throwable t) {
                handleInvokeError("BlockableEventLoop.isSameThread", t);
            }
        }
        if (!sameThread && server instanceof Executor) {
            ((Executor) server).execute(task);
        } else {
            task.run();
        }
    }

    private Object activeServer(Handles hnd) {
        Object mc = minecraftInstance;
        if (mc != null && hnd != null && hnd.mMcSingleplayer != null) {
            try {
                Object sp = hnd.mMcSingleplayer.invoke(mc);
                if (sp != null) {
                    return sp;
                }
            } catch (Throwable t) {
                handleInvokeError("Minecraft.getSingleplayerServer", t);
            }
        }
        return serverInstance;
    }

    private Object activeServerOrMc() {
        Object srv = serverInstance;
        return srv != null ? srv : minecraftInstance;
    }

    // -------------------------------------------------------------------------
    // Small entity/level/event readers
    // -------------------------------------------------------------------------

    private void pushServerEvent(int kind, int mods, int a, int b, int c) {
        HostCoreRuntime.encodeEventRecord(serverEventScratch, 0, kind, mods, a, b, c);
        DualSpscRing ring = runtime.rings().serverEvent;
        if (!ring.tryPush(serverEventScratch, 0, serverEventScratch.length)) {
            diag.warn("MC21_SERVER_EVENT_FULL", "Dropped server event kind=" + kind + " dropped=" + ring.dropped());
        }
    }

    private long readEntityId(Handles hnd, Object entity) {
        if (hnd == null || entity == null || hnd.mEntGetId == null) {
            return 0L;
        }
        try {
            return Integer.toUnsignedLong((int) hnd.mEntGetId.invoke(entity));
        } catch (Throwable t) {
            handleInvokeError("Entity.getId", t);
            return 0L;
        }
    }

    private boolean readSneaking(Handles hnd, Object entity) {
        if (hnd == null || entity == null || hnd.mEntShiftDown == null) {
            return false;
        }
        try {
            return (boolean) hnd.mEntShiftDown.invoke(entity);
        } catch (Throwable t) {
            handleInvokeError("Entity.isShiftKeyDown", t);
            return false;
        }
    }

    private int readGameMode(Handles hnd, Object player) {
        if (hnd.gSpGameMode == null || hnd.mSpgmGameMode == null || hnd.mGameTypeId == null) {
            return PlayerInvSync.GAME_MODE_SURVIVAL;
        }
        try {
            Object gm = hnd.gSpGameMode.invoke(player);
            Object gt = gm != null ? hnd.mSpgmGameMode.invoke(gm) : null;
            return gt != null ? (int) hnd.mGameTypeId.invoke(gt) : PlayerInvSync.GAME_MODE_SURVIVAL;
        } catch (Throwable t) {
            handleInvokeError("ServerPlayerGameMode.getGameModeForPlayer", t);
            return PlayerInvSync.GAME_MODE_SURVIVAL;
        }
    }

    private int readDimensionId(Handles hnd, Object level) {
        if (hnd == null || level == null || hnd.mLevelDimension == null || hnd.mRkLocation == null) {
            return 0;
        }
        try {
            Object rk = hnd.mLevelDimension.invoke(level);
            Object loc = rk != null ? hnd.mRkLocation.invoke(rk) : null;
            return encodeDimId(loc != null ? loc.toString() : null);
        } catch (Throwable t) {
            handleInvokeError("Level.dimension", t);
            return 0;
        }
    }

    private boolean isClientSide(Handles hnd, Object level) {
        if (hnd == null || level == null) {
            return false;
        }
        if (hnd.gLevelClientSide != null) {
            try {
                return (boolean) hnd.gLevelClientSide.invoke(level);
            } catch (Throwable t) {
                handleInvokeError("Level.isClientSide", t);
            }
        }
        if (hnd.clsClientLevel != null && hnd.clsClientLevel.isInstance(level)) {
            return true;
        }
        if (hnd.clsServerLevel != null && hnd.clsServerLevel.isInstance(level)) {
            return false;
        }
        return false;
    }

    private long readBlockPos64(Handles hnd, Object blockPos) {
        if (hnd == null || blockPos == null || hnd.mPosAsLong == null) {
            return 0L;
        }
        try {
            return (long) hnd.mPosAsLong.invoke(blockPos);
        } catch (Throwable t) {
            handleInvokeError("BlockPos.asLong", t);
            return 0L;
        }
    }

    private Object readBlockState(Handles hnd, Object level, Object blockPos) {
        if (hnd == null || level == null || blockPos == null || hnd.mLevelGetBlockState == null) {
            return null;
        }
        try {
            return hnd.mLevelGetBlockState.invoke(level, blockPos);
        } catch (Throwable t) {
            handleInvokeError("Level.getBlockState", t);
            return null;
        }
    }

    private Object readHeldStack(Handles hnd, Object player, int handOrdinal) {
        if (hnd == null || player == null) {
            return null;
        }
        MethodHandle mh = handOrdinal == 1 ? hnd.mLivingOffhand : hnd.mLivingMainHand;
        if (mh == null) {
            return null;
        }
        try {
            return mh.invoke(player);
        } catch (Throwable t) {
            handleInvokeError("LivingEntity.getHandItem", t);
            return null;
        }
    }

    private static int enumOrdinal(Object enumObj) {
        return (enumObj instanceof Enum<?>) ? ((Enum<?>) enumObj).ordinal() : 0;
    }

    private static String trimNull(String s) {
        int z = s.indexOf('\0');
        return (z >= 0 ? s.substring(0, z) : s).trim();
    }

    private static String normalizeBlockId(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        return raw.indexOf(':') < 0 ? ("minecraft:" + raw) : raw;
    }

    private void handleInvokeError(String site, Throwable t) {
        if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
        }
        diag.error("MC21_INVOKE_FAIL", site + ": " + t);
    }

    private void logOnceInfo(String code, String message) {
        if (loggedOnce.add(code + ":" + message)) {
            diag.info(code, message);
        }
    }

    // -------------------------------------------------------------------------
    // Hooks17 bridge for MarrowBridge.onFogColor
    // -------------------------------------------------------------------------

    private final class FogBridgeHooks implements MarrowBridge.Hooks17 {
        @Override public void onReloadResources(Object resourceManager, Object packList) { runtime.endResourceReload(); }
        @Override public void onRegisterBlocks(ClassLoader loader) { runtime.dispatchIfActive(HostAbi.HOOK_REGISTER_CONTENT); }
        @Override public void onRegisterItems(ClassLoader loader) { runtime.dispatchIfActive(HostAbi.HOOK_REGISTER_CONTENT); }
        @Override public void onWorldPre(Object entityRenderer, float partialTick) { runtime.dispatchIfActive(HostAbi.HOOK_WORLD_GBUFFER); }
        @Override public void onFogColor(Object entityRenderer, int rgba) { applyFogOverride(rgba); }
        @Override public void onBeforeDisplayCreate() { diag.info("MC21_BEFORE_DISPLAY", "Before display create"); }
        @Override public void onChunkLoad(Object chunk) { runtime.dispatchIfActive(HostAbi.HOOK_CHUNK_LOAD); }
        @Override public void onChunkUnload(Object chunk) { runtime.dispatchIfActive(HostAbi.HOOK_CHUNK_UNLOAD); }
    }

    // -------------------------------------------------------------------------
    // Pure SymbolTable -> MethodHandle binder
    // -------------------------------------------------------------------------

    private Handles ensureHandles(Object sample) {
        SymbolTable symbols = runtime.symbolTable();
        if (symbols == null || sample == null) {
            return handles;
        }
        ClassLoader cl = sample.getClass().getClassLoader();
        Handles cur = handles;
        if (cur != null && cur.loader == cl && cur.symbols == symbols) {
            return cur;
        }
        synchronized (this) {
            cur = handles;
            if (cur != null && cur.loader == cl && cur.symbols == symbols) {
                return cur;
            }
            Handles built = new Handles(cl, symbols, this);
            handles = built;
            cachedBlocksAtlasLoc = null;
            itemIndexBuilt = false;
            itemsByHash.clear();
            itemHashCache.clear();
            return built;
        }
    }

    private Class<?> resolveClass(ClassLoader cl, SymbolTable symbols, String mojang) {
        String obf = symbols.findClass(mojang);
        if (obf == null || obf.isEmpty()) {
            logOnceInfo("MC21_CLASS_UNMAPPED", "Unmapped class: " + mojang);
            return null;
        }
        try {
            return Class.forName(obf.replace('/', '.'), false, cl);
        } catch (ClassNotFoundException | LinkageError e) {
            logOnceInfo("MC21_CLASS_LOAD_FAIL", "Cannot load " + mojang + " (" + obf + "): " + e);
            return null;
        }
    }

    private MethodHandle bindMethod(
        ClassLoader cl, SymbolTable symbols, String owner, String name, String mojangDesc, boolean isStatic
    ) {
        String obfOwner = symbols.findClass(owner);
        if (obfOwner == null || obfOwner.isEmpty()) {
            logOnceInfo("MC21_BIND_UNMAPPED", owner + "." + name);
            return null;
        }
        String obfName;
        String obfDesc;
        SymbolTable.Entry entry = symbols.findMethod(owner, name, mojangDesc);
        if (entry != null) {
            obfName = entry.name();
            obfDesc = (entry.desc() != null && !entry.desc().isEmpty())
                ? entry.desc()
                : Mc21PatchPlan.remapDescriptorStrict(mojangDesc, symbols);
        } else if ("<init>".equals(name)) {
            obfName = "<init>";
            obfDesc = Mc21PatchPlan.remapDescriptorStrict(mojangDesc, symbols);
        } else {
            logOnceInfo("MC21_BIND_UNMAPPED", owner + "." + name + mojangDesc);
            return null;
        }
        if (obfDesc == null) {
            logOnceInfo("MC21_BIND_UNMAPPED_DESC", owner + "." + name + mojangDesc);
            return null;
        }

        // Fast path via SymbolTable.bindMethod for public members.
        if (entry != null) {
            try {
                return symbols.bindMethod(cl, lookup, owner, name, mojangDesc, isStatic);
            } catch (IllegalStateException firstErr) {
                MethodHandle priv = unreflectMethod(cl, owner, name, obfOwner, obfName, obfDesc, isStatic);
                if (priv != null) {
                    return priv;
                }
                logOnceInfo("MC21_BIND_FAIL", firstErr.getMessage());
                return null;
            }
        }
        MethodHandle priv = unreflectMethod(cl, owner, name, obfOwner, obfName, obfDesc, isStatic);
        if (priv == null) {
            logOnceInfo("MC21_BIND_FAIL", "Cannot bind " + owner + "." + name + mojangDesc + " (" + obfOwner + "." + obfName + obfDesc + ")");
        }
        return priv;
    }

    private MethodHandle unreflectMethod(
        ClassLoader cl, String owner, String name, String obfOwner, String obfName, String obfDesc, boolean isStatic
    ) {
        try {
            Class<?> cls = Class.forName(obfOwner.replace('/', '.'), false, cl);
            MethodType mt = MethodType.fromMethodDescriptorString(obfDesc, cl);
            Class<?>[] params = mt.parameterArray();
            if ("<init>".equals(obfName)) {
                Constructor<?> ctor = cls.getDeclaredConstructor(params);
                ctor.setAccessible(true);
                return lookup.unreflectConstructor(ctor);
            }
            Method m = findDeclaredMethod(cls, obfName, params, isStatic);
            if (m == null) {
                return null;
            }
            m.setAccessible(true);
            return lookup.unreflect(m);
        } catch (ReflectiveOperationException | IllegalArgumentException | LinkageError | SecurityException e) {
            logOnceInfo("MC21_UNREFLECT_FAIL", owner + "." + name + ": " + e);
            return null;
        }
    }

    private MethodHandle bindExternalStaticMethod(ClassLoader cl, String internalOwner, String name, String desc) {
        try {
            Class<?> cls = Class.forName(internalOwner.replace('/', '.'), false, cl);
            MethodType mt = MethodType.fromMethodDescriptorString(desc, cl);
            Method m = findDeclaredMethod(cls, name, mt.parameterArray(), true);
            if (m == null) {
                return null;
            }
            m.setAccessible(true);
            return lookup.unreflect(m);
        } catch (ReflectiveOperationException | IllegalArgumentException | LinkageError | SecurityException e) {
            logOnceInfo("MC21_EXT_BIND_FAIL", internalOwner + "." + name + ": " + e);
            return null;
        }
    }

    private MethodHandle bindExternalVirtualMethod(ClassLoader cl, String internalOwner, String name, String desc) {
        try {
            Class<?> cls = Class.forName(internalOwner.replace('/', '.'), false, cl);
            MethodType mt = MethodType.fromMethodDescriptorString(desc, cl);
            Method m = findDeclaredMethod(cls, name, mt.parameterArray(), false);
            if (m == null) {
                return null;
            }
            m.setAccessible(true);
            return lookup.unreflect(m);
        } catch (ReflectiveOperationException | IllegalArgumentException | LinkageError | SecurityException e) {
            logOnceInfo("MC21_EXT_BIND_FAIL", internalOwner + "." + name + ": " + e);
            return null;
        }
    }

    private MethodHandle bindFieldGetter(ClassLoader cl, SymbolTable symbols, String owner, String name, boolean isStatic) {
        return bindField(cl, symbols, owner, name, isStatic, true);
    }

    private MethodHandle bindFieldSetter(ClassLoader cl, SymbolTable symbols, String owner, String name, boolean isStatic) {
        return bindField(cl, symbols, owner, name, isStatic, false);
    }

    private MethodHandle bindField(
        ClassLoader cl, SymbolTable symbols, String owner, String name, boolean isStatic, boolean getter
    ) {
        String obfOwner = symbols.findClass(owner);
        SymbolTable.Entry entry = symbols.findField(owner, name);
        if (obfOwner == null || entry == null) {
            logOnceInfo("MC21_FIELD_UNMAPPED", owner + "." + name);
            return null;
        }
        try {
            return getter
                ? symbols.bindFieldGetter(cl, lookup, owner, name, isStatic)
                : symbols.bindFieldSetter(cl, lookup, owner, name, isStatic);
        } catch (IllegalStateException firstErr) {
            try {
                Class<?> cls = Class.forName(obfOwner.replace('/', '.'), false, cl);
                Field f = findDeclaredField(cls, entry.name(), isStatic);
                if (f != null) {
                    f.setAccessible(true);
                    return getter ? lookup.unreflectGetter(f) : lookup.unreflectSetter(f);
                }
            } catch (ReflectiveOperationException | LinkageError | SecurityException e) {
                logOnceInfo("MC21_FIELD_UNREFLECT_FAIL", owner + "." + name + ": " + e);
                return null;
            }
            logOnceInfo("MC21_FIELD_BIND_FAIL", firstErr.getMessage());
            return null;
        }
    }

    private static Method findDeclaredMethod(Class<?> cls, String name, Class<?>[] params, boolean isStatic) {
        for (Class<?> cur = cls; cur != null; cur = cur.getSuperclass()) {
            try {
                Method m = cur.getDeclaredMethod(name, params);
                if (Modifier.isStatic(m.getModifiers()) == isStatic) {
                    return m;
                }
            } catch (NoSuchMethodException e) {
                // Walk superclass chain when not declared directly on cur.
            }
        }
        if (!isStatic) {
            try {
                Method m = cls.getMethod(name, params);
                if (!Modifier.isStatic(m.getModifiers())) {
                    return m;
                }
            } catch (NoSuchMethodException e) {
                return null;
            }
        }
        return null;
    }

    private static Field findDeclaredField(Class<?> cls, String name, boolean isStatic) {
        for (Class<?> cur = cls; cur != null; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(name);
                if (Modifier.isStatic(f.getModifiers()) == isStatic) {
                    return f;
                }
            } catch (NoSuchFieldException e) {
                // Walk superclass chain when not declared directly on cur.
            }
        }
        return null;
    }

    private static final class Handles {
        final ClassLoader loader;
        final SymbolTable symbols;

        final Class<?> clsGameRenderer;
        final Class<?> clsClientLevel;
        final Class<?> clsServerLevel;
        final Class<?> clsChunkPos;

        // Minecraft
        final MethodHandle gMcLevelRenderer;
        final MethodHandle gMcGameRenderer;
        final MethodHandle gMcMouse;
        final MethodHandle gMcLevel;
        final MethodHandle gMcPlayer;
        final MethodHandle gMcScreen;
        final MethodHandle mMcMainRt;
        final MethodHandle mMcWindow;
        final MethodHandle mMcStop;
        final MethodHandle mMcSingleplayer;
        final MethodHandle mMcTextureManager;
        final MethodHandle mMcTimer;

        // RenderTarget & Window
        final MethodHandle gRtWidth;
        final MethodHandle gRtHeight;
        final MethodHandle gRtFboId;
        final MethodHandle mRtColorTex;
        final MethodHandle mRtDepthTex;
        final MethodHandle mWinHandle;
        final MethodHandle mWinWidth;
        final MethodHandle mWinHeight;
        final MethodHandle mWinScreenWidth;
        final MethodHandle mWinScreenHeight;
        final MethodHandle mWinGuiScale;

        // MouseHandler
        final MethodHandle mMouseGrabbed;
        final MethodHandle mMouseGrab;
        final MethodHandle mMouseRelease;

        // GameRenderer, LevelRenderer, LightTexture, Textures, Camera, DeltaTracker, FogRenderer
        final MethodHandle mGrMainCamera;
        final MethodHandle mGrLightTexture;
        final MethodHandle mGrDepthFar;
        final MethodHandle mGrRenderDistance;
        final MethodHandle mLrSetSectionDirty;
        final MethodHandle mLrSetSectionDirtyNeighbors;
        final MethodHandle mTmGetTexture;
        final MethodHandle mTexGetId;
        final MethodHandle gAtlasLocationBlocks;
        final MethodHandle gLtDynamicTex;
        final MethodHandle gLtTexLoc;
        final MethodHandle mCamPos;
        final MethodHandle mCamXRot;
        final MethodHandle mCamYRot;
        final MethodHandle mCamSetPos;
        final MethodHandle mCamSetRot;
        final MethodHandle mCamFluidInCamera;
        final MethodHandle gVecX;
        final MethodHandle gVecY;
        final MethodHandle gVecZ;
        final MethodHandle mDeltaPartial;
        final MethodHandle gFogRed;
        final MethodHandle gFogGreen;
        final MethodHandle gFogBlue;
        final MethodHandle sFogRed;
        final MethodHandle sFogGreen;
        final MethodHandle sFogBlue;
        final MethodHandle mRsClearColor;

        // Server, PlayerList, Levels, Chunks
        final MethodHandle mSrvOverworld;
        final MethodHandle mSrvAllLevels;
        final MethodHandle mSrvPlayerList;
        final MethodHandle mLoopIsSameThread;
        final MethodHandle mPlGetPlayers;
        final MethodHandle mLevelDayTime;
        final MethodHandle mLevelRain;
        final MethodHandle mLevelThunder;
        final MethodHandle mLevelDimension;
        final MethodHandle mLevelSetBlock;
        final MethodHandle mLevelRemoveBlock;
        final MethodHandle mLevelGetBlockState;
        final MethodHandle gLevelClientSide;
        final MethodHandle mRkLocation;
        final MethodHandle mChunkGetPos;
        final MethodHandle gChunkPosX;
        final MethodHandle gChunkPosZ;

        // Entity, Player, ServerPlayer, Inventory, Menu, ItemStack, Item
        final MethodHandle mEntGetId;
        final MethodHandle mEntGetUuid;
        final MethodHandle mEntLevel;
        final MethodHandle mEntGetX;
        final MethodHandle mEntGetY;
        final MethodHandle mEntGetZ;
        final MethodHandle mEntGetYRot;
        final MethodHandle mEntGetXRot;
        final MethodHandle mEntSetYRot;
        final MethodHandle mEntSetXRot;
        final MethodHandle mEntSetYHeadRot;
        final MethodHandle mEntShiftDown;
        final MethodHandle mLivingHealth;
        final MethodHandle mLivingMainHand;
        final MethodHandle mLivingOffhand;
        final MethodHandle mPlayerGetInv;
        final MethodHandle mPlayerDrop;
        final MethodHandle mPlayerGameProfile;
        final MethodHandle mProfileGetName;
        final MethodHandle gPlayerInvMenu;
        final MethodHandle gPlayerContainerMenu;
        final MethodHandle gSpGameMode;
        final MethodHandle mSpgmGameMode;
        final MethodHandle gSpgmLevel;
        final MethodHandle gSpgmPlayer;
        final MethodHandle mGameTypeId;
        final MethodHandle gInvSelected;
        final MethodHandle sInvSelected;
        final MethodHandle mInvGetItem;
        final MethodHandle mInvSetItem;
        final MethodHandle mInvSize;
        final MethodHandle mMenuGetCarried;
        final MethodHandle mMenuSetCarried;
        final MethodHandle mMenuBroadcast;
        final MethodHandle gStackEmpty;
        final MethodHandle cItemStack;
        final MethodHandle mStackEmpty;
        final MethodHandle mStackGetItem;
        final MethodHandle mStackGetCount;
        final MethodHandle mStackMaxSize;
        final MethodHandle mStackSetCount;
        final MethodHandle mStackPatch;
        final MethodHandle mPatchEmpty;
        final MethodHandle mItemDefaultStack;

        // Blocks, BlockPos, HitResult, UseOnContext, Registries, ResourceLocation
        final MethodHandle cBlockPos;
        final MethodHandle mPosAsLong;
        final MethodHandle mHitPos;
        final MethodHandle mHitDir;
        final MethodHandle mDir3d;
        final MethodHandle mUocPos;
        final MethodHandle mUocPlayer;
        final MethodHandle mUocHand;
        final MethodHandle mUocLevel;
        final MethodHandle gRegBlock;
        final MethodHandle gRegItem;
        final MethodHandle mRegContains;
        final MethodHandle mRegGet;
        final MethodHandle mRegGetKey;
        final MethodHandle mIdMapById;
        final MethodHandle mRlTryParse;
        final MethodHandle mBlockDefaultState;
        final MethodHandle mBlockStateDef;
        final MethodHandle mBlockStateById;
        final MethodHandle mStateGetBlock;
        final MethodHandle mStateDefPossible;

        Handles(ClassLoader cl, SymbolTable s, MinecraftAdapter21 a) {
            this.loader = cl;
            this.symbols = s;

            clsGameRenderer = a.resolveClass(cl, s, Mc21PatchPlan.MOJANG_GAME_RENDERER);
            clsClientLevel = a.resolveClass(cl, s, Mc21PatchPlan.MOJANG_CLIENT_LEVEL);
            clsServerLevel = a.resolveClass(cl, s, Mc21PatchPlan.MOJANG_SERVER_LEVEL);
            clsChunkPos = a.resolveClass(cl, s, Mc21PatchPlan.MOJANG_CHUNK_POS);

            gMcLevelRenderer = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "levelRenderer", false);
            gMcGameRenderer = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "gameRenderer", false);
            gMcMouse = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "mouseHandler", false);
            gMcLevel = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "level", false);
            gMcPlayer = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "player", false);
            gMcScreen = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "screen", false);
            mMcMainRt = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "getMainRenderTarget",
                "()L" + Mc21PatchPlan.MOJANG_RENDER_TARGET + ";", false);
            mMcWindow = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "getWindow",
                "()L" + Mc21PatchPlan.MOJANG_WINDOW + ";", false);
            mMcStop = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "stop", "()V", false);
            mMcSingleplayer = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "getSingleplayerServer",
                "()Lnet/minecraft/client/server/IntegratedServer;", false);
            mMcTextureManager = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "getTextureManager",
                "()L" + MOJANG_TEXTURE_MANAGER + ";", false);
            mMcTimer = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "getTimer",
                "()L" + Mc21PatchPlan.MOJANG_DELTA_TRACKER + ";", false);

            gRtWidth = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_RENDER_TARGET, "width", false);
            gRtHeight = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_RENDER_TARGET, "height", false);
            gRtFboId = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_RENDER_TARGET, "frameBufferId", false);
            mRtColorTex = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_RENDER_TARGET, "getColorTextureId", "()I", false);
            mRtDepthTex = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_RENDER_TARGET, "getDepthTextureId", "()I", false);

            mWinHandle = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_WINDOW, "getWindow", "()J", false);
            mWinWidth = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_WINDOW, "getWidth", "()I", false);
            mWinHeight = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_WINDOW, "getHeight", "()I", false);
            mWinScreenWidth = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_WINDOW, "getScreenWidth", "()I", false);
            mWinScreenHeight = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_WINDOW, "getScreenHeight", "()I", false);
            mWinGuiScale = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_WINDOW, "getGuiScale", "()D", false);

            mMouseGrabbed = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MOUSE_HANDLER, "isMouseGrabbed", "()Z", false);
            mMouseGrab = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MOUSE_HANDLER, "grabMouse", "()V", false);
            mMouseRelease = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MOUSE_HANDLER, "releaseMouse", "()V", false);

            mGrMainCamera = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_GAME_RENDERER, "getMainCamera",
                "()L" + Mc21PatchPlan.MOJANG_CAMERA + ";", false);
            mGrLightTexture = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_GAME_RENDERER, "lightTexture",
                "()L" + Mc21PatchPlan.MOJANG_LIGHT_TEXTURE + ";", false);
            mGrDepthFar = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_GAME_RENDERER, "getDepthFar", "()F", false);
            mGrRenderDistance = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_GAME_RENDERER, "getRenderDistance", "()F", false);
            mLrSetSectionDirty = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL_RENDERER, "setSectionDirty", "(III)V", false);
            mLrSetSectionDirtyNeighbors = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL_RENDERER,
                "setSectionDirtyWithNeighbors", "(III)V", false);

            mTmGetTexture = a.bindMethod(cl, s, MOJANG_TEXTURE_MANAGER, "getTexture",
                "(L" + MOJANG_RESOURCE_LOCATION + ";)L" + MOJANG_ABSTRACT_TEXTURE + ";", false);
            mTexGetId = a.bindMethod(cl, s, MOJANG_ABSTRACT_TEXTURE, "getId", "()I", false);
            gAtlasLocationBlocks = a.bindFieldGetter(cl, s, MOJANG_TEXTURE_ATLAS, "LOCATION_BLOCKS", true);
            gLtDynamicTex = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_LIGHT_TEXTURE, "lightTexture", false);
            gLtTexLoc = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_LIGHT_TEXTURE, "lightTextureLocation", false);

            mCamPos = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_CAMERA, "getPosition", "()L" + MOJANG_VEC3 + ";", false);
            mCamXRot = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_CAMERA, "getXRot", "()F", false);
            mCamYRot = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_CAMERA, "getYRot", "()F", false);
            mCamSetPos = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_CAMERA, "setPosition", "(DDD)V", false);
            mCamSetRot = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_CAMERA, "setRotation", "(FF)V", false);
            mCamFluidInCamera = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_CAMERA, "getFluidInCamera",
                "()L" + MOJANG_FOG_TYPE + ";", false);
            gVecX = a.bindFieldGetter(cl, s, MOJANG_VEC3, "x", false);
            gVecY = a.bindFieldGetter(cl, s, MOJANG_VEC3, "y", false);
            gVecZ = a.bindFieldGetter(cl, s, MOJANG_VEC3, "z", false);
            mDeltaPartial = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_DELTA_TRACKER,
                "getGameTimeDeltaPartialTick", "(Z)F", false);

            gFogRed = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_FOG_RENDERER, "fogRed", true);
            gFogGreen = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_FOG_RENDERER, "fogGreen", true);
            gFogBlue = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_FOG_RENDERER, "fogBlue", true);
            sFogRed = a.bindFieldSetter(cl, s, Mc21PatchPlan.MOJANG_FOG_RENDERER, "fogRed", true);
            sFogGreen = a.bindFieldSetter(cl, s, Mc21PatchPlan.MOJANG_FOG_RENDERER, "fogGreen", true);
            sFogBlue = a.bindFieldSetter(cl, s, Mc21PatchPlan.MOJANG_FOG_RENDERER, "fogBlue", true);
            MethodHandle rsClear = a.bindMethod(cl, s, MOJANG_RENDER_SYSTEM, "clearColor", "(FFFF)V", true);
            mRsClearColor = rsClear != null ? rsClear
                : a.bindExternalStaticMethod(cl, MOJANG_RENDER_SYSTEM, "clearColor", "(FFFF)V");

            mSrvOverworld = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, "overworld",
                "()L" + Mc21PatchPlan.MOJANG_SERVER_LEVEL + ";", false);
            mSrvAllLevels = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, "getAllLevels",
                "()Ljava/lang/Iterable;", false);
            mSrvPlayerList = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, "getPlayerList",
                "()L" + Mc21PatchPlan.MOJANG_PLAYER_LIST + ";", false);
            mLoopIsSameThread = a.bindMethod(cl, s, MOJANG_BLOCKABLE_EVENT_LOOP, "isSameThread", "()Z", false);
            mPlGetPlayers = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_PLAYER_LIST, "getPlayers",
                "()Ljava/util/List;", false);

            mLevelDayTime = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "getDayTime", "()J", false);
            mLevelRain = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "getRainLevel", "(F)F", false);
            mLevelThunder = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "getThunderLevel", "(F)F", false);
            mLevelDimension = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "dimension",
                "()L" + MOJANG_RESOURCE_KEY + ";", false);
            mLevelSetBlock = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "setBlock",
                "(L" + Mc21PatchPlan.MOJANG_BLOCK_POS + ";L" + MOJANG_BLOCK_STATE + ";I)Z", false);
            mLevelRemoveBlock = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "removeBlock",
                "(L" + Mc21PatchPlan.MOJANG_BLOCK_POS + ";Z)Z", false);
            mLevelGetBlockState = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "getBlockState",
                "(L" + Mc21PatchPlan.MOJANG_BLOCK_POS + ";)L" + MOJANG_BLOCK_STATE + ";", false);
            gLevelClientSide = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "isClientSide", false);
            mRkLocation = a.bindMethod(cl, s, MOJANG_RESOURCE_KEY, "location",
                "()L" + MOJANG_RESOURCE_LOCATION + ";", false);
            mChunkGetPos = a.bindMethod(cl, s, MOJANG_CHUNK_ACCESS, "getPos",
                "()L" + Mc21PatchPlan.MOJANG_CHUNK_POS + ";", false);
            gChunkPosX = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_CHUNK_POS, "x", false);
            gChunkPosZ = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_CHUNK_POS, "z", false);

            mEntGetId = a.bindMethod(cl, s, MOJANG_ENTITY, "getId", "()I", false);
            mEntGetUuid = a.bindMethod(cl, s, MOJANG_ENTITY, "getUUID", "()Ljava/util/UUID;", false);
            mEntLevel = a.bindMethod(cl, s, MOJANG_ENTITY, "level", "()L" + Mc21PatchPlan.MOJANG_LEVEL + ";", false);
            mEntGetX = a.bindMethod(cl, s, MOJANG_ENTITY, "getX", "()D", false);
            mEntGetY = a.bindMethod(cl, s, MOJANG_ENTITY, "getY", "()D", false);
            mEntGetZ = a.bindMethod(cl, s, MOJANG_ENTITY, "getZ", "()D", false);
            mEntGetYRot = a.bindMethod(cl, s, MOJANG_ENTITY, "getYRot", "()F", false);
            mEntGetXRot = a.bindMethod(cl, s, MOJANG_ENTITY, "getXRot", "()F", false);
            mEntSetYRot = a.bindMethod(cl, s, MOJANG_ENTITY, "setYRot", "(F)V", false);
            mEntSetXRot = a.bindMethod(cl, s, MOJANG_ENTITY, "setXRot", "(F)V", false);
            mEntSetYHeadRot = a.bindMethod(cl, s, MOJANG_ENTITY, "setYHeadRot", "(F)V", false);
            mEntShiftDown = a.bindMethod(cl, s, MOJANG_ENTITY, "isShiftKeyDown", "()Z", false);

            mLivingHealth = a.bindMethod(cl, s, MOJANG_LIVING_ENTITY, "getHealth", "()F", false);
            mLivingMainHand = a.bindMethod(cl, s, MOJANG_LIVING_ENTITY, "getMainHandItem",
                "()L" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";", false);
            mLivingOffhand = a.bindMethod(cl, s, MOJANG_LIVING_ENTITY, "getOffhandItem",
                "()L" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";", false);

            mPlayerGetInv = a.bindMethod(cl, s, MOJANG_PLAYER, "getInventory",
                "()L" + MOJANG_INVENTORY + ";", false);
            mPlayerDrop = a.bindMethod(cl, s, MOJANG_PLAYER, "drop",
                "(L" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";Z)L" + MOJANG_ITEM_ENTITY + ";", false);
            mPlayerGameProfile = a.bindMethod(cl, s, MOJANG_PLAYER, "getGameProfile",
                "()L" + GAME_PROFILE_INTERNAL + ";", false);
            MethodHandle profName = null;
            if (mPlayerGameProfile != null) {
                Class<?> ret = mPlayerGameProfile.type().returnType();
                if (ret != void.class && !ret.isPrimitive()) {
                    profName = a.bindExternalVirtualMethod(cl, ret.getName().replace('.', '/'), "getName", "()Ljava/lang/String;");
                }
            }
            mProfileGetName = profName != null ? profName
                : a.bindExternalVirtualMethod(cl, GAME_PROFILE_INTERNAL, "getName", "()Ljava/lang/String;");
            gPlayerInvMenu = a.bindFieldGetter(cl, s, MOJANG_PLAYER, "inventoryMenu", false);
            gPlayerContainerMenu = a.bindFieldGetter(cl, s, MOJANG_PLAYER, "containerMenu", false);
            gSpGameMode = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_SERVER_PLAYER, "gameMode", false);
            mSpgmGameMode = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_SERVER_PLAYER_GAME_MODE, "getGameModeForPlayer",
                "()L" + MOJANG_GAME_TYPE + ";", false);
            gSpgmLevel = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_SERVER_PLAYER_GAME_MODE, "level", false);
            gSpgmPlayer = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_SERVER_PLAYER_GAME_MODE, "player", false);
            mGameTypeId = a.bindMethod(cl, s, MOJANG_GAME_TYPE, "getId", "()I", false);

            gInvSelected = a.bindFieldGetter(cl, s, MOJANG_INVENTORY, "selected", false);
            sInvSelected = a.bindFieldSetter(cl, s, MOJANG_INVENTORY, "selected", false);
            mInvGetItem = a.bindMethod(cl, s, MOJANG_INVENTORY, "getItem",
                "(I)L" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";", false);
            mInvSetItem = a.bindMethod(cl, s, MOJANG_INVENTORY, "setItem",
                "(IL" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";)V", false);
            mInvSize = a.bindMethod(cl, s, MOJANG_INVENTORY, "getContainerSize", "()I", false);

            mMenuGetCarried = a.bindMethod(cl, s, MOJANG_ABSTRACT_MENU, "getCarried",
                "()L" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";", false);
            mMenuSetCarried = a.bindMethod(cl, s, MOJANG_ABSTRACT_MENU, "setCarried",
                "(L" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";)V", false);
            mMenuBroadcast = a.bindMethod(cl, s, MOJANG_ABSTRACT_MENU, "broadcastChanges", "()V", false);

            gStackEmpty = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_ITEM_STACK, "EMPTY", true);
            cItemStack = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_ITEM_STACK, "<init>",
                "(L" + MOJANG_ITEM_LIKE + ";I)V", false);
            mStackEmpty = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_ITEM_STACK, "isEmpty", "()Z", false);
            mStackGetItem = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_ITEM_STACK, "getItem",
                "()L" + MOJANG_ITEM + ";", false);
            mStackGetCount = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_ITEM_STACK, "getCount", "()I", false);
            mStackMaxSize = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_ITEM_STACK, "getMaxStackSize", "()I", false);
            mStackSetCount = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_ITEM_STACK, "setCount", "(I)V", false);
            mStackPatch = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_ITEM_STACK, "getComponentsPatch",
                "()L" + MOJANG_DATA_COMPONENT_PATCH + ";", false);
            mPatchEmpty = a.bindMethod(cl, s, MOJANG_DATA_COMPONENT_PATCH, "isEmpty", "()Z", false);
            mItemDefaultStack = a.bindMethod(cl, s, MOJANG_ITEM, "getDefaultInstance",
                "()L" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";", false);

            cBlockPos = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_BLOCK_POS, "<init>", "(III)V", false);
            mPosAsLong = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_BLOCK_POS, "asLong", "()J", false);
            mHitPos = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_BLOCK_HIT_RESULT, "getBlockPos",
                "()L" + Mc21PatchPlan.MOJANG_BLOCK_POS + ";", false);
            mHitDir = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_BLOCK_HIT_RESULT, "getDirection",
                "()L" + MOJANG_DIRECTION + ";", false);
            mDir3d = a.bindMethod(cl, s, MOJANG_DIRECTION, "get3DDataValue", "()I", false);
            mUocPos = a.bindMethod(cl, s, MOJANG_USE_ON_CONTEXT, "getClickedPos",
                "()L" + Mc21PatchPlan.MOJANG_BLOCK_POS + ";", false);
            mUocPlayer = a.bindMethod(cl, s, MOJANG_USE_ON_CONTEXT, "getPlayer",
                "()L" + MOJANG_PLAYER + ";", false);
            mUocHand = a.bindMethod(cl, s, MOJANG_USE_ON_CONTEXT, "getHand",
                "()L" + Mc21PatchPlan.MOJANG_INTERACTION_HAND + ";", false);
            mUocLevel = a.bindMethod(cl, s, MOJANG_USE_ON_CONTEXT, "getLevel",
                "()L" + Mc21PatchPlan.MOJANG_LEVEL + ";", false);

            gRegBlock = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "BLOCK", true);
            gRegItem = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "ITEM", true);
            mRegContains = a.bindMethod(cl, s, MOJANG_REGISTRY, "containsKey",
                "(L" + MOJANG_RESOURCE_LOCATION + ";)Z", false);
            mRegGet = a.bindMethod(cl, s, MOJANG_REGISTRY, "get",
                "(L" + MOJANG_RESOURCE_LOCATION + ";)Ljava/lang/Object;", false);
            mRegGetKey = a.bindMethod(cl, s, MOJANG_REGISTRY, "getKey",
                "(Ljava/lang/Object;)L" + MOJANG_RESOURCE_LOCATION + ";", false);
            mIdMapById = a.bindMethod(cl, s, MOJANG_ID_MAP, "byId", "(I)Ljava/lang/Object;", false);
            mRlTryParse = a.bindMethod(cl, s, MOJANG_RESOURCE_LOCATION, "tryParse",
                "(Ljava/lang/String;)L" + MOJANG_RESOURCE_LOCATION + ";", true);
            mBlockDefaultState = a.bindMethod(cl, s, MOJANG_BLOCK, "defaultBlockState",
                "()L" + MOJANG_BLOCK_STATE + ";", false);
            mBlockStateDef = a.bindMethod(cl, s, MOJANG_BLOCK, "getStateDefinition",
                "()L" + MOJANG_STATE_DEFINITION + ";", false);
            mBlockStateById = a.bindMethod(cl, s, MOJANG_BLOCK, "stateById",
                "(I)L" + MOJANG_BLOCK_STATE + ";", true);
            mStateGetBlock = a.bindMethod(cl, s, MOJANG_BLOCK_STATE_BASE, "getBlock",
                "()L" + MOJANG_BLOCK + ";", false);
            mStateDefPossible = a.bindMethod(cl, s, MOJANG_STATE_DEFINITION, "getPossibleStates",
                "()Lcom/google/common/collect/ImmutableList;", false);
        }
    }
}