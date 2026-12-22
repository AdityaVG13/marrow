package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runtime Minecraft 26.1.2 host adapter wiring unmodified vanilla bytecode hooks (declared in
 * {@link Mc26PatchPlan}) into {@link HostCoreRuntime}.
 *
 * <p>Every Minecraft class, method, and field access is bound strictly through {@link SymbolTable}
 * into normalized {@link MethodHandle} instances once per {@link ClassLoader} at initialization.
 * Binding failures and hook errors are recorded into {@link HostDiagRing}; nothing is silently
 * swallowed. Hot paths invoke only pre-bound {@code MethodHandle}s with zero reflection and zero
 * version-branching ternaries.
 */
public final class MinecraftAdapter26
    implements MarrowBridge.Dispatcher,
        HostCoreRuntime.ServerCommandListener,
        HostCoreRuntime.ClientCommandListener {

    /** Optional observer invoked when a vanilla chunk section is marked dirty. */
    public interface SectionDirtyListener {
        void onSectionDirty(int sx, int sy, int sz, boolean immediate);
    }

    /** Optional callback invoked inside {@code BuiltInRegistries.bootStrap} right before {@code freeze()}. */
    public interface ContentRegistrationListener {
        void onRegisterContent(HostCoreRuntime runtime, ClassLoader loader);
    }

    /** Optional callback invoked on play-phase {@code ServerboundCustomPayloadPacket} receipt. */
    public interface CustomPayloadListener {
        void onCustomPayload(Object listener, Object player, String channelId, Object payload);
    }

    /** Optional callback notified whenever GLFW focus or iconify state changes (for dynamicfps). */
    public interface DynamicFpsListener {
        void onWindowStateChanged(boolean focused, boolean iconified);
    }

    /** Optional resolver overriding {@code BlockState} lookup for {@code CMD_SET_BLOCK}/{@code CMD_BLOCK_BATCH}. */
    public interface BlockStateResolver {
        Object resolve(int dim, int defId, int stateMeta, String blockId);
    }

    /** Optional serializer encoding a non-empty {@code DataComponentPatch} into canonical MCP1 bytes. */
    public interface ComponentPatchSerializer {
        byte[] encode(Object dataComponentPatch);
    }

    /** Optional callback invoked on client {@code Minecraft.setLevel(ClientLevel)}. */
    public interface ClientLevelListener {
        void onClientLevelChanged(Object clientLevel);
    }

    private static final int CMD_SET_BLOCK_MIN_BYTES = 20;
    private static final int CMD_BLOCK_BATCH_HEADER_BYTES = 16;
    private static final int CMD_BLOCK_BATCH_ENTRY_BYTES = 16;
    private static final int CMD_DIRTY_CHUNK_MIN_BYTES = 16;
    private static final int CMD_MARK_SECTION_DIRTY_MIN_BYTES = 12;
    private static final int MAX_BLOCK_BATCH_COUNT = 65536;
    private static final int SET_BLOCK_UPDATE_CLIENTS = 2;
    private static final int SET_BLOCK_UPDATE_ALL = 3;
    private static final String OPAQUE_PATCH_KEY = "marrow:opaque_patch";

    private static final int GLFW_KEY_PRESS = InputDpiNormalizer.KEY_ACTION_PRESS;
    private static final int GLFW_KEY_REPEAT = InputDpiNormalizer.KEY_ACTION_REPEAT;

    private static final MethodHandles.Lookup CALLER_LOOKUP = MethodHandles.lookup();
    private static final Method PRIVATE_LOOKUP_IN = resolvePrivateLookupIn();

    // Canonical adapted MethodTypes shared across bind calls.
    private static final MethodType MT_O_O = MethodType.methodType(Object.class, Object.class);
    private static final MethodType MT_O_OO = MethodType.methodType(Object.class, Object.class, Object.class);
    private static final MethodType MT_O_OOOOOO = MethodType.methodType(
        Object.class, Object.class, Object.class, Object.class, Object.class, Object.class, Object.class);
    private static final MethodType MT_O_OI = MethodType.methodType(Object.class, Object.class, int.class);
    private static final MethodType MT_O_OZ = MethodType.methodType(Object.class, Object.class, boolean.class);
    private static final MethodType MT_O_I = MethodType.methodType(Object.class, int.class);
    private static final MethodType MT_O_III = MethodType.methodType(Object.class, int.class, int.class, int.class);
    private static final MethodType MT_O_DDD = MethodType.methodType(Object.class, double.class, double.class, double.class);
    private static final MethodType MT_O_ = MethodType.methodType(Object.class);
    private static final MethodType MT_I_O = MethodType.methodType(int.class, Object.class);
    private static final MethodType MT_I_OO = MethodType.methodType(int.class, Object.class, Object.class);
    private static final MethodType MT_I_OOO = MethodType.methodType(int.class, Object.class, Object.class, Object.class);
    private static final MethodType MT_J_O = MethodType.methodType(long.class, Object.class);
    private static final MethodType MT_F_O = MethodType.methodType(float.class, Object.class);
    private static final MethodType MT_F_OF = MethodType.methodType(float.class, Object.class, float.class);
    private static final MethodType MT_F_OZ = MethodType.methodType(float.class, Object.class, boolean.class);
    private static final MethodType MT_D_O = MethodType.methodType(double.class, Object.class);
    private static final MethodType MT_Z_O = MethodType.methodType(boolean.class, Object.class);
    private static final MethodType MT_Z_OO = MethodType.methodType(boolean.class, Object.class, Object.class);
    private static final MethodType MT_Z_OOZ = MethodType.methodType(boolean.class, Object.class, Object.class, boolean.class);
    private static final MethodType MT_Z_OOOI =
        MethodType.methodType(boolean.class, Object.class, Object.class, Object.class, int.class);
    private static final MethodType MT_V_O = MethodType.methodType(void.class, Object.class);
    private static final MethodType MT_V_OO = MethodType.methodType(void.class, Object.class, Object.class);
    private static final MethodType MT_V_OI = MethodType.methodType(void.class, Object.class, int.class);
    private static final MethodType MT_V_OF = MethodType.methodType(void.class, Object.class, float.class);
    private static final MethodType MT_V_OFF = MethodType.methodType(void.class, Object.class, float.class, float.class);
    private static final MethodType MT_V_ODDD =
        MethodType.methodType(void.class, Object.class, double.class, double.class, double.class);
    private static final MethodType MT_V_OIII = MethodType.methodType(void.class, Object.class, int.class, int.class, int.class);
    private static final MethodType MT_V_OIO = MethodType.methodType(void.class, Object.class, int.class, Object.class);
    private static final MethodType MT_V_OFFFFF = MethodType.methodType(
        void.class, Object.class, float.class, float.class, float.class, float.class, float.class);
    private static final MethodType MT_FA_OFA = MethodType.methodType(float[].class, Object.class, float[].class);

    private static volatile MinecraftAdapter26 active;
    private static volatile FallbackRedirects fallbackRedirects;

    private final HostCoreRuntime runtime;
    private final HostDiagRing diag;

    private volatile boolean installed;
    private volatile MarrowBridge.Dispatcher previousDispatcher;

    private volatile ClientHandles clientHandles;
    private volatile ServerHandles serverHandles;

    private volatile Object minecraftInstance;
    private volatile Object serverInstance;
    private volatile boolean windowFocused = true;
    private volatile boolean windowIconified;
    private volatile boolean inRenderFrame;
    private volatile long hudDispatchedFrame = -1L;
    private volatile long lastFrameNs;
    private volatile int cachedTerrainAtlasTexId;
    private volatile int cachedLightmapTexId;
    private volatile boolean atlasDirty = true;

    private volatile SectionDirtyListener sectionDirtyListener;
    private volatile ContentRegistrationListener contentRegistrationListener;
    private volatile CustomPayloadListener customPayloadListener;
    private volatile DynamicFpsListener dynamicFpsListener;
    private volatile BlockStateResolver blockStateResolver;
    private volatile ComponentPatchSerializer componentPatchSerializer;
    private volatile ClientLevelListener clientLevelListener;

    // Client-thread scratch buffers (zero allocation on hot path).
    private final byte[] clientEventScratch = new byte[(int) HostAbi.EVENT_RECORD_BYTES];
    private final float[] mvScratch = new float[16];
    private final float[] projScratch = new float[16];
    private final float[] vpScratch = new float[16];
    private final float[] invScratch = new float[16];
    private final long[] keyBitmapWords = new long[8];
    private int mouseButtonsMask;
    private boolean clientInitDone;

    // Server-thread scratch buffers and tracking tables.
    private final byte[] serverEventScratch = new byte[(int) HostAbi.EVENT_RECORD_BYTES];
    private final long[] prevPlayerIdsScratch = new long[PlayerInvSync.MAX_PLAYERS];
    private final long[] seenPlayerIdsScratch = new long[PlayerInvSync.MAX_PLAYERS];
    private final Map<Long, Object> serverPlayers = new ConcurrentHashMap<Long, Object>();
    private final Map<Integer, Object> serverLevelsByDim = new ConcurrentHashMap<Integer, Object>();
    private final Map<Object, Integer> dimIdCache =
        Collections.synchronizedMap(new IdentityHashMap<Object, Integer>());
    private final Map<Object, Long> itemHashCache =
        Collections.synchronizedMap(new IdentityHashMap<Object, Long>());
    private final Map<Long, Object> itemByHash = new ConcurrentHashMap<Long, Object>();
    private final AtomicInteger globalInvGen = new AtomicInteger();
    private final ReusableSlotReader slotReader = new ReusableSlotReader();
    private volatile boolean registriesBootstrapped;
    private volatile boolean loggedPossibleStatesMissing;

    /** Creates a Minecraft 26.1.2 adapter backed by {@code runtime}. */
    public MinecraftAdapter26(HostCoreRuntime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.diag = runtime.diagnostics();
    }

    /** Returns the currently installed adapter, or {@code null} when none is active. */
    public static MinecraftAdapter26 active() {
        return active;
    }

    /** Returns the underlying {@link HostCoreRuntime}. */
    public HostCoreRuntime runtime() {
        return runtime;
    }

    /** Returns {@code true} while this adapter is installed as the active 26.1.2 receiver. */
    public boolean isInstalled() {
        return installed;
    }

    /** Installs this adapter as the active trampoline target, command handler, and bridge dispatcher. */
    public synchronized void install() {
        if (installed) {
            return;
        }
        if (!runtime.isBridgeInstalled()) {
            runtime.installIntoBridge();
        }
        this.previousDispatcher = MarrowBridge.dispatcher;
        MarrowBridge.dispatcher = this;
        runtime.setServerCommandListener(this);
        runtime.setClientCommandListener(this);

        OffHeapRegion frame = runtime.hostFrame();
        frame.putInt(HostAbi.HF_MC_VERSION_ID, HostAbi.MC_26_1_2);
        int flags = frame.getInt(HostAbi.HF_HOST_FLAGS) | HostAbi.HOST_FLAG_CORE_GL;
        frame.putInt(HostAbi.HF_HOST_FLAGS, flags);
        frame.putInt(HostAbi.HF_DEPTH_IS_RBO, 0);
        long caps = frame.getLong(HostAbi.HF_HOST_CAPS_MASK)
            | HostAbi.HCAP_TERRAIN_HOOK
            | HostAbi.HCAP_PLAYER_INV
            | HostAbi.HCAP_MULTIPLAYER;
        frame.putLong(HostAbi.HF_HOST_CAPS_MASK, caps);

        active = this;
        installed = true;
    }

    /** Uninstalls this adapter, restoring the prior {@link MarrowBridge} dispatcher. */
    public synchronized void uninstall() {
        if (!installed) {
            return;
        }
        installed = false;
        if (active == this) {
            active = null;
        }
        if (MarrowBridge.dispatcher == this) {
            MarrowBridge.dispatcher = previousDispatcher;
        }
        previousDispatcher = null;
        runtime.setServerCommandListener(null);
        runtime.setClientCommandListener(null);
    }

    /** Pre-binds client-side {@link MethodHandle}s strictly via {@link SymbolTable} against {@code loader}. */
    public synchronized boolean bindClientHandles(ClassLoader loader) {
        if (loader == null) {
            return false;
        }
        ClientHandles existing = clientHandles;
        if (existing != null && existing.loader == loader) {
            return true;
        }
        ClientHandles built = new ClientHandles(loader, runtime.symbolTable(), diag);
        clientHandles = built;
        return built.coreBound;
    }

    /** Pre-binds server-side {@link MethodHandle}s strictly via {@link SymbolTable} against {@code loader}. */
    public synchronized boolean bindServerHandles(ClassLoader loader) {
        if (loader == null) {
            return false;
        }
        ServerHandles existing = serverHandles;
        if (existing != null && existing.loader == loader) {
            return true;
        }
        ServerHandles built = new ServerHandles(loader, runtime.symbolTable(), diag);
        serverHandles = built;
        return built.coreBound;
    }

    // Optional observer setters.
    public void setSectionDirtyListener(SectionDirtyListener listener) {
        this.sectionDirtyListener = listener;
    }

    public void setContentRegistrationListener(ContentRegistrationListener listener) {
        this.contentRegistrationListener = listener;
    }

    public void setCustomPayloadListener(CustomPayloadListener listener) {
        this.customPayloadListener = listener;
    }

    public void setDynamicFpsListener(DynamicFpsListener listener) {
        this.dynamicFpsListener = listener;
    }

    public void setBlockStateResolver(BlockStateResolver resolver) {
        this.blockStateResolver = resolver;
    }

    public void setComponentPatchSerializer(ComponentPatchSerializer serializer) {
        this.componentPatchSerializer = serializer;
    }

    public void setClientLevelListener(ClientLevelListener listener) {
        this.clientLevelListener = listener;
    }

    /** Returns {@code true} when the GLFW window is focused (dynamicfps state). */
    public boolean isWindowFocused() {
        return windowFocused;
    }

    /** Returns {@code true} when the GLFW window is iconified/minimized (dynamicfps state). */
    public boolean isWindowIconified() {
        return windowIconified;
    }

    /** Returns {@code true} while executing inside {@code Minecraft.renderFrame(boolean)}. */
    public boolean isInRenderFrame() {
        return inRenderFrame;
    }

    /** Returns {@code true} when rendering should be throttled (unfocused or iconified). */
    public boolean shouldThrottleRender() {
        return !windowFocused || windowIconified;
    }

    /** Returns the most recently observed GL texture ID for the terrain atlas. */
    public int cachedTerrainAtlasTexId() {
        return cachedTerrainAtlasTexId;
    }

    /** Returns the most recently observed GL texture ID for the lightmap texture. */
    public int cachedLightmapTexId() {
        return cachedLightmapTexId;
    }

    /** Returns the tracked {@code ServerPlayer} instance for {@code entityId}, or {@code null}. */
    public Object getTrackedPlayer(long entityId) {
        return serverPlayers.get(Long.valueOf(entityId));
    }

    /** Returns the count of currently tracked online {@code ServerPlayer} instances. */
    public int trackedPlayerCount() {
        return serverPlayers.size();
    }

    /** Returns the tracked {@code ServerLevel} instance for {@code dim}, or {@code null}. */
    public Object getTrackedLevel(int dim) {
        return serverLevelsByDim.get(Integer.valueOf(dim));
    }

    /** Manually registers a {@code ServerLevel} for {@code dim} (useful when attaching mid-session or testing). */
    public void registerServerLevel(int dim, Object serverLevel) {
        if (serverLevel != null) {
            serverLevelsByDim.put(Integer.valueOf(dim), serverLevel);
        }
    }

    /** Registers a known item instance for {@code idString} so inventory commands can reconstruct stacks. */
    public long registerItem(String idString, Object item) {
        Objects.requireNonNull(idString, "idString");
        Objects.requireNonNull(item, "item");
        long hash = ComponentInternBridge.xxh64(idString);
        itemHashCache.put(item, Long.valueOf(hash));
        itemByHash.put(Long.valueOf(hash), item);
        return hash;
    }

    /** Sets the active {@code Minecraft} instance directly (for tests or early attach). */
    public void attachMinecraft(Object mc) {
        if (mc != null) {
            this.minecraftInstance = mc;
            ensureClientHandles(mc);
        }
    }

    /** Sets the active {@code MinecraftServer} instance directly (for tests or early attach). */
    public void attachServer(Object server) {
        if (server != null) {
            this.serverInstance = server;
            ensureServerHandles(server);
        }
    }

    // -------------------------------------------------------------------------
    // Public static trampolines referenced by Mc26PatchPlan
    // -------------------------------------------------------------------------

    public static void onMinecraftInit(Object mc) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleMinecraftInit(mc);
            } catch (Throwable t) {
                a.reportHookError("mc.init", t);
            }
        }
    }

    public static void onClientTickHook(Object mc) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleClientTick(mc);
            } catch (Throwable t) {
                a.reportHookError("mc.tick", t);
            }
        }
    }

    public static void onRunTickHead(Object mc, boolean advanceTime) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleRunTickHead(mc, advanceTime);
            } catch (Throwable t) {
                a.reportHookError("mc.runTick.head", t);
            }
        }
    }

    public static void onRunTickTail(Object mc, boolean advanceTime) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleRunTickTail(mc, advanceTime);
            } catch (Throwable t) {
                a.reportHookError("mc.runTick.tail", t);
            }
        }
    }

    public static void onRenderFrameHead(Object mc, boolean renderLevel) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleRenderFrameHead(mc, renderLevel);
            } catch (Throwable t) {
                a.reportHookError("mc.renderFrame.head", t);
            }
        }
    }

    public static void onPreFlipFrame(Object mc) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handlePreFlipFrame(mc);
            } catch (Throwable t) {
                a.reportHookError("mc.renderFrame.preFlip", t);
            }
        }
    }

    public static void onRenderFrameTail(Object mc, boolean renderLevel) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleRenderFrameTail(mc, renderLevel);
            } catch (Throwable t) {
                a.reportHookError("mc.renderFrame.tail", t);
            }
        }
    }

    public static void onResizeDisplay(Object mc) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleResizeDisplay(mc);
            } catch (Throwable t) {
                a.reportHookError("mc.resizeGui", t);
            }
        }
    }

    public static void onMinecraftClose(Object mc) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleShutdown(mc);
            } catch (Throwable t) {
                a.reportHookError("mc.close", t);
            }
        }
    }

    public static void onSetLevel(Object mc, Object level) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleSetLevel(mc, level);
            } catch (Throwable t) {
                a.reportHookError("mc.setLevel", t);
            }
        }
    }

    public static boolean onStartUseItem(Object mc) {
        MinecraftAdapter26 a = active;
        if (a == null) {
            return false;
        }
        try {
            return a.handleStartUseItem(mc);
        } catch (Throwable t) {
            a.reportHookError("mc.startUseItem", t);
            return false;
        }
    }

    public static void onLevelRenderTail(
        Object levelRenderer,
        Object deltaTracker,
        Object cameraRenderState,
        Object modelViewMatrix,
        Object chunkSectionsToRender
    ) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleLevelRenderTail(
                    levelRenderer, deltaTracker, cameraRenderState, modelViewMatrix, chunkSectionsToRender);
            } catch (Throwable t) {
                a.reportHookError("levelRenderer.renderLevel.tail", t);
            }
        }
    }

    public static void onSectionDirty(Object levelRenderer, int sx, int sy, int sz) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleSectionDirty(sx, sy, sz, false);
            } catch (Throwable t) {
                a.reportHookError("levelRenderer.setSectionDirty", t);
            }
        }
    }

    public static void onSectionDirtyImmediate(Object levelRenderer, int sx, int sy, int sz, boolean immediate) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleSectionDirty(sx, sy, sz, immediate);
            } catch (Throwable t) {
                a.reportHookError("levelRenderer.setSectionDirty4", t);
            }
        }
    }

    public static boolean onTerrainDraw(Object sections, Object group, Object sampler) {
        MinecraftAdapter26 a = active;
        if (a == null) {
            return false;
        }
        try {
            return a.handleTerrainDraw(sections, group, sampler);
        } catch (Throwable t) {
            a.reportHookError("chunkSections.renderGroup", t);
            return false;
        }
    }

    public static void onGameRenderLevelHead(Object gameRenderer, Object deltaTracker) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleGameRenderLevelHead(gameRenderer, deltaTracker);
            } catch (Throwable t) {
                a.reportHookError("gameRenderer.renderLevel.head", t);
            }
        }
    }

    public static void onGameRenderLevelTail(Object gameRenderer, Object deltaTracker) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleGameRenderLevelTail(gameRenderer, deltaTracker);
            } catch (Throwable t) {
                a.reportHookError("gameRenderer.renderLevel.tail", t);
            }
        }
    }

    public static void onExtractCamera(
        Object gameRenderer, Object deltaTracker, float partialTick, float fovPartialTick
    ) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleExtractCamera(gameRenderer, deltaTracker, partialTick);
            } catch (Throwable t) {
                a.reportHookError("gameRenderer.extractCamera.tail", t);
            }
        }
    }

    public static void onGameRendererResize(Object gameRenderer, int width, int height) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleGameRendererResize(gameRenderer, width, height);
            } catch (Throwable t) {
                a.reportHookError("gameRenderer.resize", t);
            }
        }
    }

    public static float redirectGetFov(Object camera) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                return a.handleRedirectGetFov(camera);
            } catch (Throwable t) {
                a.reportHookError("gameRenderer.getFovRedirect", t);
            }
        }
        return invokeFallbackGetFov(camera);
    }

    public static void onCameraUpdate(Object camera, Object deltaTracker) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleCameraUpdate(camera, deltaTracker);
            } catch (Throwable t) {
                a.reportHookError("camera.update.tail", t);
            }
        }
    }

    public static void onCameraExtractRenderState(Object camera, Object cameraRenderState, float partialTick) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleCameraExtractRenderState(camera, cameraRenderState, partialTick);
            } catch (Throwable t) {
                a.reportHookError("camera.extractRenderState.tail", t);
            }
        }
    }

    public static void redirectSetupPerspective(
        Object projection, float zNear, float zFar, float fov, float width, float height
    ) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleRedirectSetupPerspective(projection, zNear, zFar, fov, width, height);
                return;
            } catch (Throwable t) {
                a.reportHookError("camera.setupPerspective", t);
            }
        }
        invokeFallbackSetupPerspective(projection, zNear, zFar, fov, width, height);
    }

    public static void onHudCachePre(Object gui, Object graphics, Object deltaTracker) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleHudCachePre(gui, deltaTracker);
            } catch (Throwable t) {
                a.reportHookError("gui.extractRenderState.head", t);
            }
        }
    }

    public static void onGuiExtractTail(Object gui, Object graphics, Object deltaTracker) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleGuiExtractTail(gui, deltaTracker);
            } catch (Throwable t) {
                a.reportHookError("gui.extractRenderState.tail", t);
            }
        }
    }

    public static boolean onKeyPress(Object handler, long window, int action, Object keyEvent) {
        MinecraftAdapter26 a = active;
        if (a == null) {
            return false;
        }
        try {
            return a.handleKeyPress(handler, action, keyEvent);
        } catch (Throwable t) {
            a.reportHookError("keyboard.keyPress", t);
            return false;
        }
    }

    public static boolean onCharTyped(Object handler, long window, Object charEvent) {
        MinecraftAdapter26 a = active;
        if (a == null) {
            return false;
        }
        try {
            return a.handleCharTyped(handler, charEvent);
        } catch (Throwable t) {
            a.reportHookError("keyboard.charTyped", t);
            return false;
        }
    }

    public static void onMouseMove(Object handler, long window, double xpos, double ypos) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleMouseMove(xpos, ypos);
            } catch (Throwable t) {
                a.reportHookError("mouse.onMove", t);
            }
        }
    }

    public static boolean onMouseButton(Object handler, long window, Object buttonInfo, int action) {
        MinecraftAdapter26 a = active;
        if (a == null) {
            return false;
        }
        try {
            return a.handleMouseButton(handler, buttonInfo, action);
        } catch (Throwable t) {
            a.reportHookError("mouse.onButton", t);
            return false;
        }
    }

    public static boolean onMouseScroll(Object handler, long window, double xoffset, double yoffset) {
        MinecraftAdapter26 a = active;
        if (a == null) {
            return false;
        }
        try {
            return a.handleMouseScroll(xoffset, yoffset);
        } catch (Throwable t) {
            a.reportHookError("mouse.onScroll", t);
            return false;
        }
    }

    public static void onWindowFocus(Object window, long handle, boolean focused) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleWindowFocus(window, focused);
            } catch (Throwable t) {
                a.reportHookError("window.onFocus", t);
            }
        }
    }

    public static void onWindowIconify(Object window, long handle, boolean iconified) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleWindowIconify(window, iconified);
            } catch (Throwable t) {
                a.reportHookError("window.onIconify", t);
            }
        }
    }

    public static void onFramebufferResize(Object window, long handle, int width, int height) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleFramebufferResize(window, width, height);
            } catch (Throwable t) {
                a.reportHookError("window.onFramebufferResize", t);
            }
        }
    }

    public static void onServerLoadLevel(Object server) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleServerLoadLevel(server);
            } catch (Throwable t) {
                a.reportHookError("server.loadLevel", t);
            }
        }
    }

    public static void onServerTickHook(Object server, Object haveTime) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleServerTick(server);
            } catch (Throwable t) {
                a.reportHookError("server.tickServer", t);
            }
        }
    }

    public static void onSaveEverything(Object server, boolean suppressLog, boolean flush, boolean forced) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleSaveEverything(server);
            } catch (Throwable t) {
                a.reportHookError("server.saveEverything", t);
            }
        }
    }

    public static void onStopServer(Object server) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleStopServer(server);
            } catch (Throwable t) {
                a.reportHookError("server.stopServer", t);
            }
        }
    }

    public static void onServerLevelTick(Object serverLevel, Object haveTime) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleServerLevelTick(serverLevel);
            } catch (Throwable t) {
                a.reportHookError("serverLevel.tick", t);
            }
        }
    }

    public static void onBlockStateChange(Object serverLevel, Object pos, Object oldState, Object newState) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleBlockStateChange(serverLevel, pos, oldState, newState);
            } catch (Throwable t) {
                a.reportHookError("serverLevel.updatePOIOnBlockStateChange", t);
            }
        }
    }

    public static void onChunkLoad(Object serverLevel, Object chunk) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleChunkEvent(HostAbi.EV_CHUNK_LOAD, HostAbi.HOOK_CHUNK_LOAD, serverLevel, chunk);
            } catch (Throwable t) {
                a.reportHookError("serverLevel.startTickingChunk", t);
            }
        }
    }

    public static void onChunkUnload(Object serverLevel, Object chunk) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleChunkEvent(HostAbi.EV_CHUNK_UNLOAD, HostAbi.HOOK_CHUNK_UNLOAD, serverLevel, chunk);
            } catch (Throwable t) {
                a.reportHookError("serverLevel.unload", t);
            }
        }
    }

    public static void onLevelSetBlock(Object level, Object pos, Object newState, int flags, int recursionLeft) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleLevelSetBlock(level, pos, newState);
            } catch (Throwable t) {
                a.reportHookError("level.setBlock", t);
            }
        }
    }

    public static void onPlayerJoinHook(Object playerList, Object connection, Object serverPlayer, Object cookie) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handlePlayerJoin(serverPlayer);
            } catch (Throwable t) {
                a.reportHookError("playerList.placeNewPlayer", t);
            }
        }
    }

    public static void onPlayerLeaveHook(Object playerList, Object serverPlayer) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handlePlayerLeave(serverPlayer);
            } catch (Throwable t) {
                a.reportHookError("playerList.remove", t);
            }
        }
    }

    public static void onCustomPayload(Object listener, Object packet) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleCustomPayload(listener, packet);
            } catch (Throwable t) {
                a.reportHookError("net.handleCustomPayload", t);
            }
        }
    }

    public static Object redirectUseItemOn(
        Object gameMode, Object player, Object level, Object stack, Object hand, Object hitResult
    ) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                return a.handleRedirectUseItemOn(gameMode, player, level, stack, hand, hitResult);
            } catch (Throwable t) {
                a.reportHookError("net.redirectUseItemOn", t);
            }
        }
        return invokeFallbackUseItemOn(gameMode, player, level, stack, hand, hitResult);
    }

    public static void onUseItemOnHead(
        Object gameMode, Object player, Object level, Object stack, Object hand, Object hitResult
    ) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleUseItemOnHead(player, level, stack, hand, hitResult);
            } catch (Throwable t) {
                a.reportHookError("gameMode.useItemOn", t);
            }
        }
    }

    public static boolean onDestroyBlockHead(Object gameMode, Object pos) {
        MinecraftAdapter26 a = active;
        if (a == null) {
            return false;
        }
        try {
            return a.handleDestroyBlockHead(gameMode, pos);
        } catch (Throwable t) {
            a.reportHookError("gameMode.destroyBlock.head", t);
            return false;
        }
    }

    public static void onDestroyBlockTail(Object gameMode, Object pos) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleDestroyBlockTail();
            } catch (Throwable t) {
                a.reportHookError("gameMode.destroyBlock.tail", t);
            }
        }
    }

    public static void onRegisterContentHook() {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleRegisterContent();
            } catch (Throwable t) {
                a.reportHookError("registries.bootStrap", t);
            }
        }
    }

    public static void onModelReloadBegin(Object modelManager) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.runtime.beginResourceReload();
            } catch (Throwable t) {
                a.reportHookError("modelManager.reload", t);
            }
        }
    }

    public static void onModelApplyTail(Object modelManager, Object reloadState) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleModelApplyTail();
            } catch (Throwable t) {
                a.reportHookError("modelManager.apply", t);
            }
        }
    }

    public static void onComputeFogColor(
        Object fogRenderer,
        Object camera,
        float partialTick,
        Object level,
        int renderDistanceChunks,
        float darkenWorldAmount,
        Object outColor
    ) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleComputeFogColor(fogRenderer, camera, outColor);
            } catch (Throwable t) {
                a.reportHookError("fog.computeFogColor", t);
            }
        }
    }

    public static void onSetupFog(
        Object fogRenderer,
        Object camera,
        int renderDistanceChunks,
        Object deltaTracker,
        float darkenWorldAmount,
        Object level
    ) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleSetupFog(fogRenderer, camera, renderDistanceChunks);
            } catch (Throwable t) {
                a.reportHookError("fog.setupFog", t);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Client-side hook implementations
    // -------------------------------------------------------------------------

    private void handleMinecraftInit(Object mc) throws Throwable {
        if (mc != null) {
            this.minecraftInstance = mc;
            ensureClientHandles(mc);
            ensureServerHandles(mc);
        }
        clientInitDone = true;
        OffHeapRegion frame = runtime.hostFrame();
        frame.putInt(HostAbi.HF_MC_VERSION_ID, HostAbi.MC_26_1_2);
        frame.putInt(HostAbi.HF_HOST_FLAGS, frame.getInt(HostAbi.HF_HOST_FLAGS) | HostAbi.HOST_FLAG_CORE_GL);
        frame.putInt(HostAbi.HF_DEPTH_IS_RBO, 0);
        if (mc != null) {
            extractViewportAndTargets(mc);
            refreshTerrainAtlasFromMinecraft(mc);
            refreshLightmapFromMinecraft(mc);
        }
        if (runtime.backend().isBound() && !runtime.isInitialized()) {
            long procLoader = lookupGlfwProcLoader(mc != null ? mc.getClass().getClassLoader() : null);
            runtime.init(procLoader);
        }
        lastFrameNs = System.nanoTime();
    }

    private void handleRunTickHead(Object mc, boolean advanceTime) throws Throwable {
        if (!clientInitDone && mc != null) {
            handleMinecraftInit(mc);
        } else if (mc != null) {
            this.minecraftInstance = mc;
            ensureClientHandles(mc);
        }
        long now = System.nanoTime();
        float dt = lastFrameNs == 0L ? 0.0f : (float) ((now - lastFrameNs) * 1.0e-9d);
        lastFrameNs = now;
        runtime.hostFrame().putFloat(HostAbi.HF_DT_SEC, dt);
        if (mc != null) {
            extractViewportAndTargets(mc);
        }
        runtime.onFrameBegin(mc);
    }

    private void handleRunTickTail(Object mc, boolean advanceTime) {
        runtime.onFrameEnd(mc);
    }

    private void handleClientTick(Object mc) throws Throwable {
        if (mc != null) {
            this.minecraftInstance = mc;
            ensureClientHandles(mc);
            extractClientPlayerState(mc);
        }
        runtime.onClientTick(mc, HostAbi.MC_26_1_2);
    }

    private void handleRenderFrameHead(Object mc, boolean renderLevel) throws Throwable {
        inRenderFrame = true;
        if (mc != null) {
            this.minecraftInstance = mc;
            ensureClientHandles(mc);
            if (atlasDirty) {
                refreshTerrainAtlasFromMinecraft(mc);
            }
            refreshLightmapFromMinecraft(mc);
        }
    }

    private void handlePreFlipFrame(Object mc) throws Throwable {
        long curFrame = runtime.frameCount();
        if (hudDispatchedFrame != curFrame) {
            hudDispatchedFrame = curFrame;
            float pt = readPartialTickFromMinecraft(mc);
            runtime.onHud2d(mc, pt, HostAbi.MC_26_1_2);
        }
    }

    private void handleRenderFrameTail(Object mc, boolean renderLevel) {
        inRenderFrame = false;
    }

    private void handleResizeDisplay(Object mc) throws Throwable {
        if (mc != null) {
            this.minecraftInstance = mc;
            ensureClientHandles(mc);
            ClientHandles ch = clientHandles;
            Object win = (ch != null && ch.mcGetWindow != null) ? ch.mcGetWindow.invokeExact(mc) : null;
            if (win != null) {
                syncViewportFromWindow(win, mc);
                InputDpiNormalizer.Viewport vp = runtime.inputNormalizer().getCurrentViewport();
                runtime.onResize(win, vp.fbWidth, vp.fbHeight);
            }
        }
    }

    private void handleGameRendererResize(Object gameRenderer, int width, int height) throws Throwable {
        Object mc = minecraftInstance;
        if (mc != null) {
            ClientHandles ch = ensureClientHandles(mc);
            Object win = (ch != null && ch.mcGetWindow != null) ? ch.mcGetWindow.invokeExact(mc) : null;
            if (win != null) {
                syncViewportFromWindow(win, mc);
            }
        }
        runtime.onResize(gameRenderer, width, height);
    }

    private void handleFramebufferResize(Object window, int width, int height) throws Throwable {
        if (window != null) {
            ensureClientHandles(window);
            syncViewportFromWindow(window, minecraftInstance);
        }
        runtime.onResize(window, width, height);
    }

    private void handleShutdown(Object mc) {
        runtime.shutdown();
    }

    private void handleSetLevel(Object mc, Object level) {
        if (mc != null) {
            this.minecraftInstance = mc;
        }
        atlasDirty = true;
        ClientLevelListener listener = clientLevelListener;
        if (listener != null) {
            listener.onClientLevelChanged(level);
        }
    }

    private boolean handleStartUseItem(Object mc) {
        runtime.pushClientEvent(HostAbi.EV_ITEM_USE, runtime.inputNormalizer().getKeyModsMask(), 0, 0, 0);
        int out = runtime.dispatchIfActive(HostAbi.HOOK_ITEM_ACTION);
        runtime.syncClientOutputs(out);
        return (out & HostAbi.OUT_CANCEL_EVENT) != 0;
    }

    private void handleLevelRenderTail(
        Object levelRenderer,
        Object deltaTracker,
        Object cameraRenderState,
        Object modelViewMatrix,
        Object chunkSectionsToRender
    ) throws Throwable {
        ClientHandles ch = ensureClientHandles(levelRenderer);
        float pt = readPartialTick(ch, deltaTracker);
        if (pt >= 0.0f) {
            runtime.renderFrameSync().setPartialTick(pt);
        }
        if (chunkSectionsToRender != null) {
            captureTerrainAtlasFromSections(ch, chunkSectionsToRender);
        }
        Object mc = minecraftInstance;
        if (mc != null) {
            extractViewportAndTargets(mc);
            extractWorldEnvironment(mc, pt >= 0.0f ? pt : 0.0f);
            refreshLightmapFromMinecraft(mc);
        }
        if (cameraRenderState != null) {
            extractCameraRenderState(ch, cameraRenderState, modelViewMatrix);
        } else if (modelViewMatrix != null) {
            writeMatrices(ch, modelViewMatrix, null);
        }
        runtime.onWorldPost(levelRenderer, modelViewMatrix, null, HostAbi.MC_26_1_2);
    }

    private void handleSectionDirty(int sx, int sy, int sz, boolean immediate) {
        runtime.hostFrame().putInt(HostAbi.HF_CHUNK_DIRTY, 1);
        SectionDirtyListener listener = sectionDirtyListener;
        if (listener != null) {
            listener.onSectionDirty(sx, sy, sz, immediate);
        }
    }

    private boolean handleTerrainDraw(Object sections, Object group, Object sampler) throws Throwable {
        ClientHandles ch = ensureClientHandles(sections != null ? sections : group);
        if (sections != null) {
            captureTerrainAtlasFromSections(ch, sections);
        }
        if (cachedLightmapTexId <= 0 && minecraftInstance != null) {
            refreshLightmapFromMinecraft(minecraftInstance);
        }
        runtime.flushRenderToHostFrame();
        int out = runtime.dispatchIfActive(HostAbi.HOOK_TERRAIN_DRAW);
        runtime.syncClientOutputs(out);
        return (out & HostAbi.OUT_CANCEL_EVENT) != 0;
    }

    private void handleGameRenderLevelHead(Object gameRenderer, Object deltaTracker) throws Throwable {
        ClientHandles ch = ensureClientHandles(gameRenderer);
        float pt = readPartialTick(ch, deltaTracker);
        if (pt >= 0.0f) {
            runtime.renderFrameSync().setPartialTick(pt);
        }
        refreshLightmapFromGameRenderer(ch, gameRenderer);
        Object crs = getCameraRenderState(ch, gameRenderer);
        if (crs != null) {
            extractCameraRenderState(ch, crs, null);
            applyCameraOverrideToRenderState(ch, crs);
        }
        runtime.flushRenderToHostFrame();
    }

    private void handleGameRenderLevelTail(Object gameRenderer, Object deltaTracker) throws Throwable {
        ClientHandles ch = ensureClientHandles(gameRenderer);
        Object crs = getCameraRenderState(ch, gameRenderer);
        if (crs != null) {
            extractCameraRenderState(ch, crs, null);
        }
    }

    private void handleExtractCamera(Object gameRenderer, Object deltaTracker, float partialTick) throws Throwable {
        ClientHandles ch = ensureClientHandles(gameRenderer);
        runtime.renderFrameSync().setPartialTick(partialTick);
        Object cam = (ch != null && ch.grGetMainCamera != null) ? ch.grGetMainCamera.invokeExact(gameRenderer) : null;
        if (cam != null) {
            readCameraPoseAndFluid(ch, cam);
        }
        Object crs = getCameraRenderState(ch, gameRenderer);
        if (crs != null) {
            extractCameraRenderState(ch, crs, null);
            applyCameraOverrideToRenderState(ch, crs);
        }
        runtime.flushRenderToHostFrame();
    }

    private float handleRedirectGetFov(Object camera) throws Throwable {
        ClientHandles ch = ensureClientHandles(camera);
        float baseFov = (ch != null && ch.camGetFov != null)
            ? (float) ch.camGetFov.invokeExact(camera)
            : invokeFallbackGetFov(camera);
        if (Float.isFinite(baseFov) && baseFov > 0.0f) {
            runtime.renderFrameSync().setFovDeg(baseFov);
        }
        return RenderFrameSync.computeEffectiveFovDeg(baseFov, runtime.renderFrameSync().getFovScale());
    }

    private void handleCameraUpdate(Object camera, Object deltaTracker) throws Throwable {
        ClientHandles ch = ensureClientHandles(camera);
        readCameraPoseAndFluid(ch, camera);
        applyCameraOverrideToCamera(ch, camera);
    }

    private void handleCameraExtractRenderState(Object camera, Object crs, float partialTick) throws Throwable {
        ClientHandles ch = ensureClientHandles(camera != null ? camera : crs);
        runtime.renderFrameSync().setPartialTick(partialTick);
        if (camera != null) {
            readCameraPoseAndFluid(ch, camera);
        }
        if (crs != null) {
            extractCameraRenderState(ch, crs, null);
            applyCameraOverrideToRenderState(ch, crs);
        }
    }

    private void handleRedirectSetupPerspective(
        Object projection, float zNear, float zFar, float fov, float width, float height
    ) throws Throwable {
        ClientHandles ch = ensureClientHandles(projection);
        RenderFrameSync rfs = runtime.renderFrameSync();
        if (Float.isFinite(fov) && fov > 0.0f) {
            rfs.setFovDeg(fov);
        }
        if (Float.isFinite(zFar) && zFar > 0.05f) {
            rfs.setDepthRange(zNear > 0.0f ? zNear : RenderFrameSync.DEFAULT_DEPTH_NEAR, zFar);
        }
        float effectiveFov = RenderFrameSync.computeEffectiveFovDeg(fov, rfs.getFovScale());
        if (ch != null && ch.projSetupPerspective != null) {
            ch.projSetupPerspective.invokeExact(projection, zNear, zFar, effectiveFov, width, height);
        } else {
            invokeFallbackSetupPerspective(projection, zNear, zFar, effectiveFov, width, height);
        }
    }

    private void handleHudCachePre(Object gui, Object deltaTracker) throws Throwable {
        ClientHandles ch = ensureClientHandles(gui);
        float pt = readPartialTick(ch, deltaTracker);
        if (pt >= 0.0f) {
            runtime.renderFrameSync().setPartialTick(pt);
            runtime.hostFrame().putFloat(HostAbi.HF_PARTIAL_TICK, pt);
        }
        int out = runtime.dispatchIfActive(HostAbi.HOOK_HUD_CACHE);
        runtime.syncClientOutputs(out);
    }

    private void handleGuiExtractTail(Object gui, Object deltaTracker) throws Throwable {
        ClientHandles ch = ensureClientHandles(gui);
        float pt = readPartialTick(ch, deltaTracker);
        float effectivePt = pt >= 0.0f ? pt : runtime.renderFrameSync().getPartialTick();
        long curFrame = runtime.frameCount();
        if (hudDispatchedFrame != curFrame) {
            hudDispatchedFrame = curFrame;
            runtime.onHud2d(gui, effectivePt, HostAbi.MC_26_1_2);
        }
    }

    private boolean handleKeyPress(Object handler, int action, Object keyEvent) throws Throwable {
        if (keyEvent == null) {
            return false;
        }
        ClientHandles ch = ensureClientHandles(keyEvent);
        if (ch == null || ch.keyEventKey == null || ch.keyEventScancode == null || ch.keyEventModifiers == null) {
            return false;
        }
        int key = (int) ch.keyEventKey.invokeExact(keyEvent);
        int scancode = (int) ch.keyEventScancode.invokeExact(keyEvent);
        int rawMods = (int) ch.keyEventModifiers.invokeExact(keyEvent);

        InputDpiNormalizer input = runtime.inputNormalizer();
        input.setKeyModsMask(rawMods);
        if (key >= 0 && key < HostAbi.KEY_COUNT) {
            int wordIdx = key >>> 6;
            long bit = 1L << (key & 63);
            if (action == GLFW_KEY_PRESS || action == GLFW_KEY_REPEAT) {
                keyBitmapWords[wordIdx] |= bit;
            } else {
                keyBitmapWords[wordIdx] &= ~bit;
            }
            runtime.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) wordIdx * 8L, keyBitmapWords[wordIdx]);
        }

        boolean suppressEscape = false;
        if (key == InputDpiNormalizer.KEY_ESCAPE) {
            if (action == InputDpiNormalizer.KEY_ACTION_RELEASE) {
                input.onEscapeReleased();
            } else {
                suppressEscape = input.shouldSuppressVanillaEscape(action);
            }
        }

        if (InputDpiNormalizer.encodeKeyEvent(key, action, scancode, input.getKeyModsMask(), clientEventScratch, 0)) {
            runtime.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
        }
        runtime.flushInputToHostFrame();
        int out = runtime.dispatchIfActive(HostAbi.HOOK_INPUT);
        runtime.syncClientOutputs(out);
        boolean cancelled = (out & HostAbi.OUT_CANCEL_EVENT) != 0;
        if (key == InputDpiNormalizer.KEY_ESCAPE && cancelled && action == GLFW_KEY_PRESS) {
            input.tryConsumeEscapePress();
        }
        return cancelled || suppressEscape;
    }

    private boolean handleCharTyped(Object handler, Object charEvent) throws Throwable {
        if (charEvent == null) {
            return false;
        }
        ClientHandles ch = ensureClientHandles(charEvent);
        if (ch == null || ch.charEventCodepoint == null) {
            return false;
        }
        int codepoint = (int) ch.charEventCodepoint.invokeExact(charEvent);
        int mods = runtime.inputNormalizer().getKeyModsMask();
        if (!InputDpiNormalizer.encodeCharEvent(codepoint, mods, clientEventScratch, 0)) {
            return false;
        }
        runtime.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
        int out = runtime.dispatchIfActive(HostAbi.HOOK_INPUT);
        runtime.syncClientOutputs(out);
        return (out & HostAbi.OUT_CANCEL_EVENT) != 0;
    }

    private void handleMouseMove(double xpos, double ypos) {
        runtime.inputNormalizer().updateGlfwMouse(xpos, ypos);
        runtime.flushInputToHostFrame();
    }

    private boolean handleMouseButton(Object handler, Object buttonInfo, int action) throws Throwable {
        if (buttonInfo == null) {
            return false;
        }
        ClientHandles ch = ensureClientHandles(buttonInfo);
        if (ch == null || ch.mouseBtnButton == null || ch.mouseBtnModifiers == null) {
            return false;
        }
        int button = (int) ch.mouseBtnButton.invokeExact(buttonInfo);
        int rawMods = (int) ch.mouseBtnModifiers.invokeExact(buttonInfo);

        InputDpiNormalizer input = runtime.inputNormalizer();
        input.setKeyModsMask(rawMods);
        if (button >= 0 && button < 32) {
            if (action == GLFW_KEY_PRESS) {
                mouseButtonsMask |= (1 << button);
            } else {
                mouseButtonsMask &= ~(1 << button);
            }
            runtime.hostFrame().putInt(HostAbi.HF_MOUSE_BUTTONS, mouseButtonsMask);
        }
        if (InputDpiNormalizer.encodeMouseButtonEvent(button, action, input.getKeyModsMask(), clientEventScratch, 0)) {
            runtime.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
        }
        runtime.flushInputToHostFrame();
        int out = runtime.dispatchIfActive(HostAbi.HOOK_INPUT);
        runtime.syncClientOutputs(out);
        return (out & HostAbi.OUT_CANCEL_EVENT) != 0;
    }

    private boolean handleMouseScroll(double xoffset, double yoffset) {
        float dx = (float) xoffset;
        float dy = (float) yoffset;
        int mods = runtime.inputNormalizer().getKeyModsMask();
        if (!InputDpiNormalizer.encodeScrollEvent(dx, dy, mods, clientEventScratch, 0)) {
            return false;
        }
        OffHeapRegion frame = runtime.hostFrame();
        frame.putFloat(HostAbi.HF_SCROLL_DX, frame.getFloat(HostAbi.HF_SCROLL_DX) + dx);
        frame.putFloat(HostAbi.HF_SCROLL_DY, frame.getFloat(HostAbi.HF_SCROLL_DY) + dy);
        runtime.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
        int out = runtime.dispatchIfActive(HostAbi.HOOK_INPUT);
        runtime.syncClientOutputs(out);
        return (out & HostAbi.OUT_CANCEL_EVENT) != 0;
    }

    private void handleWindowFocus(Object window, boolean focused) {
        this.windowFocused = focused;
        if (!focused) {
            runtime.inputNormalizer().resetEscapeState();
        }
        notifyWindowStateChanged();
    }

    private void handleWindowIconify(Object window, boolean iconified) {
        this.windowIconified = iconified;
        notifyWindowStateChanged();
    }

    private void notifyWindowStateChanged() {
        boolean focused = this.windowFocused;
        boolean iconified = this.windowIconified;
        if (runtime.backend().isBound()) {
            runtime.backend().setConfig(0L, "window.focused", focused ? "1" : "0");
            runtime.backend().setConfig(0L, "window.iconified", iconified ? "1" : "0");
        }
        DynamicFpsListener listener = dynamicFpsListener;
        if (listener != null) {
            listener.onWindowStateChanged(focused, iconified);
        }
    }

    private void handleModelApplyTail() throws Throwable {
        atlasDirty = true;
        runtime.endResourceReload();
        Object mc = minecraftInstance;
        if (mc != null) {
            refreshTerrainAtlasFromMinecraft(mc);
            refreshLightmapFromMinecraft(mc);
        }
    }

    private void handleComputeFogColor(Object fogRenderer, Object camera, Object outColor) throws Throwable {
        ClientHandles ch = ensureClientHandles(fogRenderer != null ? fogRenderer : outColor);
        if (camera != null) {
            updateEyeInWaterFromCamera(ch, camera);
        }
        int rgba = MarrowBridge.fogOverrideRgba;
        if (rgba == 0) {
            rgba = runtime.hostFrame().getInt(HostAbi.HF_OUT_FOG_RGBA);
        }
        if ((rgba & 0xFF) == 0 || outColor == null || ch == null
            || ch.vec4fGetX == null || ch.vec4fGetY == null || ch.vec4fGetZ == null
            || ch.vec4fSetX == null || ch.vec4fSetY == null || ch.vec4fSetZ == null) {
            return;
        }
        float r = (float) ch.vec4fGetX.invokeExact(outColor);
        float g = (float) ch.vec4fGetY.invokeExact(outColor);
        float b = (float) ch.vec4fGetZ.invokeExact(outColor);
        ch.vec4fSetX.invokeExact(outColor, MarrowBridge.blendFog(r, rgba, 24));
        ch.vec4fSetY.invokeExact(outColor, MarrowBridge.blendFog(g, rgba, 16));
        ch.vec4fSetZ.invokeExact(outColor, MarrowBridge.blendFog(b, rgba, 8));
    }

    private void handleSetupFog(Object fogRenderer, Object camera, int renderDistanceChunks) throws Throwable {
        ClientHandles ch = ensureClientHandles(fogRenderer != null ? fogRenderer : camera);
        if (camera != null) {
            updateEyeInWaterFromCamera(ch, camera);
        }
        if (renderDistanceChunks > 0 && runtime.renderFrameSync().getDepthFar() <= RenderFrameSync.DEFAULT_DEPTH_NEAR) {
            float computed = RenderFrameSync.computeDepthFarFromRenderDistance(renderDistanceChunks);
            runtime.renderFrameSync().setDepthRange(RenderFrameSync.DEFAULT_DEPTH_NEAR, computed);
        }
        runtime.flushRenderToHostFrame();
    }

    // -------------------------------------------------------------------------
    // Server-side hook implementations
    // -------------------------------------------------------------------------

    private void handleServerLoadLevel(Object server) throws Throwable {
        if (server != null) {
            this.serverInstance = server;
            ServerHandles sh = ensureServerHandles(server);
            Path worldPath = resolveWorldRoot(sh, server);
            refreshServerLevels(sh, server);
            runtime.onWorldLoad(worldPath);
            return;
        }
        runtime.onWorldLoad(server);
    }

    private void handleServerTick(Object server) throws Throwable {
        // Recover from any unbalanced exception exit inside ServerPlayerGameMode.destroyBlock.
        WorldEventGate gate = runtime.worldEventGate();
        while (gate.isInPlayerDestroy()) {
            diag.warn("AD26_DESTROY_DEPTH_RECOVER", "Draining unbalanced WorldEventGate destroyDepth at tick boundary");
            gate.exitPlayerDestroy();
        }
        if (server != null) {
            this.serverInstance = server;
            ServerHandles sh = ensureServerHandles(server);
            syncAllServerPlayers(sh, server);
        }
        runtime.onServerTick(server);
    }

    private void handleSaveEverything(Object server) throws Throwable {
        if (server != null) {
            this.serverInstance = server;
            ServerHandles sh = ensureServerHandles(server);
            Path worldPath = resolveWorldRoot(sh, server);
            runtime.onWorldSave(worldPath);
            return;
        }
        runtime.onWorldSave();
    }

    private void handleStopServer(Object server) throws Throwable {
        if (server != null) {
            this.serverInstance = server;
        }
        runtime.onWorldSave();
        serverPlayers.clear();
        serverLevelsByDim.clear();
        runtime.playerInvSync().clearAll();
        if (runtime.isDedicatedServer()) {
            runtime.shutdown();
        }
        this.serverInstance = null;
    }

    private void handleServerLevelTick(Object serverLevel) throws Throwable {
        if (serverLevel == null) {
            return;
        }
        ServerHandles sh = ensureServerHandles(serverLevel);
        int dim = resolveDimensionId(sh, serverLevel);
        serverLevelsByDim.put(Integer.valueOf(dim), serverLevel);
        if (serverInstance == null && sh != null && sh.serverLevelGetServer != null) {
            Object srv = sh.serverLevelGetServer.invokeExact(serverLevel);
            if (srv != null) {
                serverInstance = srv;
            }
        }
    }

    private void handleBlockStateChange(Object serverLevel, Object pos, Object oldState, Object newState)
        throws Throwable {
        if (serverLevel == null || pos == null) {
            return;
        }
        ServerHandles sh = ensureServerHandles(serverLevel);
        boolean isClient = isClientSideLevel(sh, serverLevel);
        long pos64 = readBlockPosLong(sh, pos);
        int dim = resolveDimensionId(sh, serverLevel);
        int x = WorldEventGate.unpackX(pos64);
        int y = WorldEventGate.unpackY(pos64);
        int z = WorldEventGate.unpackZ(pos64);
        runtime.onBlockEvent(
            isClient, true, HostAbi.EV_NEIGHBOR_CHANGED, 0L, dim, x, y, z, 0, newState, 0, false, null);
    }

    private void handleLevelSetBlock(Object level, Object pos, Object newState) throws Throwable {
        if (level == null || pos == null) {
            return;
        }
        ServerHandles sh = ensureServerHandles(level);
        boolean isClient = isClientSideLevel(sh, level);
        if (isClient) {
            return;
        }
        boolean isAir = (newState != null && sh != null && sh.blockStateIsAir != null)
            && (boolean) sh.blockStateIsAir.invokeExact(newState);
        int kind = isAir ? HostAbi.EV_BLOCK_BREAK : HostAbi.EV_BLOCK_PLACE;
        long pos64 = readBlockPosLong(sh, pos);
        int dim = resolveDimensionId(sh, level);
        int x = WorldEventGate.unpackX(pos64);
        int y = WorldEventGate.unpackY(pos64);
        int z = WorldEventGate.unpackZ(pos64);
        runtime.onBlockEvent(false, true, kind, 0L, dim, x, y, z, 0, newState, 0, false, null);
    }

    private void handleChunkEvent(int eventKind, long hookBit, Object serverLevel, Object chunk) throws Throwable {
        if (serverLevel == null || chunk == null) {
            return;
        }
        ServerHandles sh = ensureServerHandles(serverLevel);
        int dim = resolveDimensionId(sh, serverLevel);
        int cx = 0;
        int cz = 0;
        if (sh != null && sh.chunkGetPos != null && sh.chunkPosX != null && sh.chunkPosZ != null) {
            Object cp = sh.chunkGetPos.invokeExact(chunk);
            if (cp != null) {
                cx = (int) sh.chunkPosX.invokeExact(cp);
                cz = (int) sh.chunkPosZ.invokeExact(cp);
            }
        }
        pushServerEvent(eventKind, 0, cx, cz, dim);
        runtime.dispatchIfActive(hookBit);
    }

    private void handlePlayerJoin(Object serverPlayer) throws Throwable {
        if (serverPlayer == null) {
            return;
        }
        ServerHandles sh = ensureServerHandles(serverPlayer);
        long entityId = readEntityId(sh, serverPlayer);
        if (entityId != 0L) {
            serverPlayers.put(Long.valueOf(entityId), serverPlayer);
            if (syncSinglePlayer(sh, serverPlayer, entityId)) {
                runtime.hostFrame().putInt(HostAbi.HF_PLAYER_INV_GEN, globalInvGen.incrementAndGet());
            }
        }
        pushServerEvent(HostAbi.EV_PLAYER_JOIN, 0, (int) entityId, (int) (entityId >>> 32), 0);
        runtime.dispatchIfActive(HostAbi.HOOK_PLAYER_JOIN);
    }

    private void handlePlayerLeave(Object serverPlayer) throws Throwable {
        if (serverPlayer == null) {
            return;
        }
        ServerHandles sh = ensureServerHandles(serverPlayer);
        long entityId = readEntityId(sh, serverPlayer);
        if (entityId != 0L) {
            serverPlayers.remove(Long.valueOf(entityId));
            runtime.playerInvSync().removePlayer(entityId);
        }
        pushServerEvent(HostAbi.EV_PLAYER_LEAVE, 0, (int) entityId, (int) (entityId >>> 32), 0);
        runtime.dispatchIfActive(HostAbi.HOOK_PLAYER_LEAVE);
    }

    private void handleCustomPayload(Object listener, Object packet) throws Throwable {
        ServerHandles sh = ensureServerHandles(listener != null ? listener : packet);
        Object player = (listener != null && sh != null && sh.sgplPlayer != null)
            ? sh.sgplPlayer.invokeExact(listener)
            : null;
        Object payload = (packet != null && sh != null && sh.pktCustomPayload != null)
            ? sh.pktCustomPayload.invokeExact(packet)
            : null;
        String channelId = "";
        if (payload != null && sh != null && sh.customPayloadType != null && sh.customPayloadTypeId != null) {
            Object typeObj = sh.customPayloadType.invokeExact(payload);
            if (typeObj != null) {
                Object idObj = sh.customPayloadTypeId.invokeExact(typeObj);
                if (idObj != null) {
                    channelId = idObj.toString();
                }
            }
        }
        runtime.dispatchIfActive(HostAbi.HOOK_NET_C2S);
        CustomPayloadListener cb = customPayloadListener;
        if (cb != null) {
            cb.onCustomPayload(listener, player, channelId, payload);
        }
    }

    private Object handleRedirectUseItemOn(
        Object gameMode, Object player, Object level, Object stack, Object hand, Object hitResult
    ) throws Throwable {
        ServerHandles sh = ensureServerHandles(gameMode != null ? gameMode : level);
        int out = fireUseItemOnEvent(sh, player, level, stack, hand, hitResult);
        if ((out & HostAbi.OUT_CANCEL_INTERACT) != 0 && sh != null && sh.resConsume != null) {
            return sh.resConsume;
        }
        if ((out & HostAbi.OUT_CANCEL_EVENT) != 0 && sh != null && sh.resFail != null) {
            return sh.resFail;
        }
        if (sh != null && sh.spgmUseItemOn != null) {
            return sh.spgmUseItemOn.invokeExact(gameMode, player, level, stack, hand, hitResult);
        }
        return invokeFallbackUseItemOn(gameMode, player, level, stack, hand, hitResult);
    }

    private void handleUseItemOnHead(
        Object player, Object level, Object stack, Object hand, Object hitResult
    ) throws Throwable {
        ServerHandles sh = ensureServerHandles(level != null ? level : player);
        fireUseItemOnEvent(sh, player, level, stack, hand, hitResult);
    }

    private int fireUseItemOnEvent(
        ServerHandles sh, Object player, Object level, Object stack, Object hand, Object hitResult
    ) throws Throwable {
        if (level == null || hitResult == null) {
            return 0;
        }
        boolean isClient = isClientSideLevel(sh, level);
        long playerId = readEntityId(sh, player);
        int dim = resolveDimensionId(sh, level);
        Object pos = (sh != null && sh.bhrGetBlockPos != null) ? sh.bhrGetBlockPos.invokeExact(hitResult) : null;
        if (pos == null) {
            return 0;
        }
        long pos64 = readBlockPosLong(sh, pos);
        int face = 0;
        if (sh != null && sh.bhrGetDirection != null) {
            Object dir = sh.bhrGetDirection.invokeExact(hitResult);
            if (dir != null) {
                face = (sh.dirGet3DDataValue != null)
                    ? (int) sh.dirGet3DDataValue.invokeExact(dir)
                    : (dir instanceof Enum<?> ? ((Enum<?>) dir).ordinal() : 0);
            }
        }
        int handOrd = (hand instanceof Enum<?>) ? (((Enum<?>) hand).ordinal() & 1) : 0;
        boolean sneaking = (player != null && sh != null && sh.entityIsShiftKeyDown != null)
            && (boolean) sh.entityIsShiftKeyDown.invokeExact(player);
        Object state = (sh != null && sh.levelGetBlockState != null)
            ? sh.levelGetBlockState.invokeExact(level, pos)
            : null;
        return runtime.onBlockEvent(
            isClient, false, HostAbi.EV_BLOCK_INTERACT, playerId, dim,
            WorldEventGate.unpackX(pos64), WorldEventGate.unpackY(pos64), WorldEventGate.unpackZ(pos64),
            face, state, handOrd, sneaking, stack);
    }

    private boolean handleDestroyBlockHead(Object gameMode, Object pos) throws Throwable {
        if (gameMode == null || pos == null) {
            return false;
        }
        ServerHandles sh = ensureServerHandles(gameMode);
        Object level = (sh != null && sh.spgmLevel != null) ? sh.spgmLevel.invokeExact(gameMode) : null;
        Object player = (sh != null && sh.spgmPlayer != null) ? sh.spgmPlayer.invokeExact(gameMode) : null;
        boolean isClient = level != null && isClientSideLevel(sh, level);
        long playerId = readEntityId(sh, player);
        int dim = level != null ? resolveDimensionId(sh, level) : 0;
        long pos64 = readBlockPosLong(sh, pos);
        Object state = (level != null && sh != null && sh.levelGetBlockState != null)
            ? sh.levelGetBlockState.invokeExact(level, pos)
            : null;
        boolean sneaking = (player != null && sh != null && sh.entityIsShiftKeyDown != null)
            && (boolean) sh.entityIsShiftKeyDown.invokeExact(player);
        int out = runtime.onBlockEvent(
            isClient, false, HostAbi.EV_BLOCK_BREAK, playerId, dim,
            WorldEventGate.unpackX(pos64), WorldEventGate.unpackY(pos64), WorldEventGate.unpackZ(pos64),
            0, state, 0, sneaking, null);
        if ((out & HostAbi.OUT_CANCEL_EVENT) != 0) {
            return true;
        }
        runtime.worldEventGate().enterPlayerDestroy();
        return false;
    }

    private void handleDestroyBlockTail() {
        WorldEventGate gate = runtime.worldEventGate();
        if (gate.isInPlayerDestroy()) {
            gate.exitPlayerDestroy();
        }
    }

    private void handleRegisterContent() {
        if (registriesBootstrapped) {
            return;
        }
        registriesBootstrapped = true;
        ClassLoader cl = null;
        Object src = serverInstance != null ? serverInstance : minecraftInstance;
        if (src != null) {
            cl = src.getClass().getClassLoader();
        }
        ContentRegistrationListener listener = contentRegistrationListener;
        if (listener != null) {
            listener.onRegisterContent(runtime, cl);
        }
        runtime.dispatchIfActive(HostAbi.HOOK_REGISTER_CONTENT);
    }

    // -------------------------------------------------------------------------
    // PlayerInvSync across ALL online ServerPlayers
    // -------------------------------------------------------------------------

    /**
     * Synchronizes headers and all 42 inventory slots (41 inventory + carried cursor stack)
     * across every online {@code ServerPlayer} in {@code server.getPlayerList().getPlayers()}.
     */
    public boolean syncAllServerPlayers(Object server) throws Throwable {
        if (server == null) {
            return false;
        }
        return syncAllServerPlayers(ensureServerHandles(server), server);
    }

    private boolean syncAllServerPlayers(ServerHandles sh, Object server) throws Throwable {
        if (sh == null || sh.serverGetPlayerList == null || sh.playerListGetPlayers == null) {
            return false;
        }
        Object playerList = sh.serverGetPlayerList.invokeExact(server);
        if (playerList == null) {
            return false;
        }
        Object rawList = sh.playerListGetPlayers.invokeExact(playerList);
        if (!(rawList instanceof List<?>)) {
            return false;
        }
        List<?> players = (List<?>) rawList;
        PlayerInvSync invSync = runtime.playerInvSync();
        int seenCount = 0;
        boolean anyChanged = false;

        int n = players.size();
        for (int i = 0; i < n; i++) {
            Object sp = players.get(i);
            if (sp == null) {
                continue;
            }
            long entityId = readEntityId(sh, sp);
            if (entityId == 0L) {
                diag.warn("AD26_PLAYER_ZERO_ID", "Skipping ServerPlayer with invalid entityId=0 at index " + i);
                continue;
            }
            if (seenCount < seenPlayerIdsScratch.length) {
                seenPlayerIdsScratch[seenCount++] = entityId;
            } else {
                diag.warn("AD26_PLAYER_CAP", "Exceeded MAX_PLAYERS=" + PlayerInvSync.MAX_PLAYERS + " during sync");
                break;
            }
            serverPlayers.put(Long.valueOf(entityId), sp);
            if (syncSinglePlayer(sh, sp, entityId)) {
                anyChanged = true;
            }
        }

        // Prune tracked players that are no longer present in the online list.
        int prevCount = invSync.listPlayerIds(prevPlayerIdsScratch);
        for (int i = 0; i < prevCount; i++) {
            long id = prevPlayerIdsScratch[i];
            if (!containsId(seenPlayerIdsScratch, seenCount, id)) {
                invSync.removePlayer(id);
                serverPlayers.remove(Long.valueOf(id));
            }
        }

        if (anyChanged) {
            runtime.hostFrame().putInt(HostAbi.HF_PLAYER_INV_GEN, globalInvGen.incrementAndGet());
        }
        return anyChanged;
    }

    private boolean syncSinglePlayer(ServerHandles sh, Object sp, long entityId) throws Throwable {
        long uuidHi = 0L;
        long uuidLo = 0L;
        if (sh.entityGetUuid != null) {
            Object u = sh.entityGetUuid.invokeExact(sp);
            if (u instanceof UUID) {
                UUID uuid = (UUID) u;
                uuidHi = uuid.getMostSignificantBits();
                uuidLo = uuid.getLeastSignificantBits();
            }
        }
        String name = "";
        if (sh.entityGetScoreboardName != null) {
            Object n = sh.entityGetScoreboardName.invokeExact(sp);
            if (n instanceof String) {
                name = (String) n;
            }
        }
        Object level = (sh.entityLevel != null) ? sh.entityLevel.invokeExact(sp) : null;
        int dim = level != null ? resolveDimensionId(sh, level) : 0;
        double x = (sh.entityGetX != null) ? (double) sh.entityGetX.invokeExact(sp) : 0.0d;
        double y = (sh.entityGetY != null) ? (double) sh.entityGetY.invokeExact(sp) : 0.0d;
        double z = (sh.entityGetZ != null) ? (double) sh.entityGetZ.invokeExact(sp) : 0.0d;
        float yaw = (sh.entityGetYRot != null) ? (float) sh.entityGetYRot.invokeExact(sp) : 0.0f;
        float pitch = (sh.entityGetXRot != null) ? (float) sh.entityGetXRot.invokeExact(sp) : 0.0f;

        Object inv = (sh.playerGetInventory != null) ? sh.playerGetInventory.invokeExact(sp) : null;
        int selectedSlot = (inv != null && sh.invGetSelectedSlot != null)
            ? (int) sh.invGetSelectedSlot.invokeExact(inv)
            : 0;
        int gameMode = 0;
        if (sh.spGameModeMethod != null && sh.gameTypeGetId != null) {
            Object gt = sh.spGameModeMethod.invokeExact(sp);
            if (gt != null) {
                gameMode = (int) sh.gameTypeGetId.invokeExact(gt);
            }
        }

        PlayerInvSync invSync = runtime.playerInvSync();
        if (!invSync.upsertPlayer(entityId, uuidHi, uuidLo, name, dim, x, y, z, yaw, pitch, selectedSlot, gameMode)) {
            diag.warn("AD26_PLAYER_UPSERT_FAIL", "PlayerInvSync rejected upsert for entityId=" + entityId);
            return false;
        }
        if (inv == null || sh.invGetItem == null) {
            return false;
        }
        int size = (sh.invGetContainerSize != null)
            ? Math.min(PlayerInvSync.PLAYER_INV_SLOTS, Math.max(0, (int) sh.invGetContainerSize.invokeExact(inv)))
            : PlayerInvSync.PLAYER_INV_SLOTS;
        Object menu = (sh.playerContainerMenu != null) ? sh.playerContainerMenu.invokeExact(sp) : null;
        if (menu == null && sh.playerInventoryMenu != null) {
            menu = sh.playerInventoryMenu.invokeExact(sp);
        }
        Object carried = (menu != null && sh.menuGetCarried != null) ? sh.menuGetCarried.invokeExact(menu) : null;
        slotReader.reset(sh, inv, size, carried);
        return invSync.syncInventory(entityId, slotReader);
    }

    private final class ReusableSlotReader implements PlayerInvSync.SlotReader {
        private ServerHandles sh;
        private Object inv;
        private int invSize;
        private Object carried;

        void reset(ServerHandles sh, Object inv, int invSize, Object carried) {
            this.sh = sh;
            this.inv = inv;
            this.invSize = invSize;
            this.carried = carried;
        }

        @Override
        public void read(int slot, PlayerInvSync.MutableSlot out) {
            try {
                Object stack;
                if (slot == PlayerInvSync.PLAYER_CARRIED_SLOT) {
                    stack = carried;
                } else if (slot >= 0 && slot < invSize) {
                    stack = sh.invGetItem.invokeExact(inv, slot);
                } else {
                    out.clear();
                    return;
                }
                populateMutableSlot(sh, stack, out);
            } catch (Throwable t) {
                out.clear();
                reportHookError("playerInvSync.read", t);
            }
        }
    }

    private void populateMutableSlot(ServerHandles sh, Object stack, PlayerInvSync.MutableSlot out) throws Throwable {
        if (stack == null || stack == sh.itemStackEmpty) {
            out.clear();
            return;
        }
        if (sh.itemStackIsEmpty != null && (boolean) sh.itemStackIsEmpty.invokeExact(stack)) {
            out.clear();
            return;
        }
        int count = (sh.itemStackGetCount != null) ? (int) sh.itemStackGetCount.invokeExact(stack) : 0;
        if (count <= 0) {
            out.clear();
            return;
        }
        Object item = (sh.itemStackGetItem != null) ? sh.itemStackGetItem.invokeExact(stack) : null;
        if (item == null) {
            out.clear();
            return;
        }
        long itemHash = resolveItemHash(sh, item);
        if (itemHash == 0L) {
            out.clear();
            return;
        }
        int maxStack = PlayerInvSync.DEFAULT_MAX_STACK;
        if (sh.itemInstanceGetMaxStack != null) {
            maxStack = (int) sh.itemInstanceGetMaxStack.invokeExact(stack);
        } else if (sh.itemGetDefaultMaxStack != null) {
            maxStack = (int) sh.itemGetDefaultMaxStack.invokeExact(item);
        }
        if (maxStack <= 0) {
            maxStack = 1;
        }
        int metaId = ComponentInternBridge.META_ID_EMPTY;
        if (sh.itemStackGetComponentsPatch != null) {
            Object patch = sh.itemStackGetComponentsPatch.invokeExact(stack);
            if (patch != null && patch != sh.dataComponentPatchEmpty) {
                boolean empty = (sh.dataComponentPatchIsEmpty != null)
                    && (boolean) sh.dataComponentPatchIsEmpty.invokeExact(patch);
                if (!empty) {
                    metaId = internComponentPatch(patch);
                }
            }
        }
        out.set(itemHash, count, maxStack, metaId);
    }

    private int internComponentPatch(Object patch) {
        ComponentInternBridge bridge = runtime.componentBridge();
        ComponentPatchSerializer ser = componentPatchSerializer;
        if (ser != null) {
            byte[] canonical = ser.encode(patch);
            if (canonical != null && canonical.length > 0) {
                return bridge.internCanonical(canonical);
            }
            return ComponentInternBridge.META_ID_EMPTY;
        }
        byte[] payload = patch.toString().getBytes(StandardCharsets.UTF_8);
        return bridge.internPatch(Collections.singletonList(
            ComponentInternBridge.ComponentEntry.present(OPAQUE_PATCH_KEY, payload)));
    }

    private long resolveItemHash(ServerHandles sh, Object item) throws Throwable {
        Long cached = itemHashCache.get(item);
        if (cached != null) {
            return cached.longValue();
        }
        if (sh.itemRegistry == null || sh.registryGetKey == null) {
            return 0L;
        }
        Object key = sh.registryGetKey.invokeExact(sh.itemRegistry, item);
        if (key == null) {
            return 0L;
        }
        String str = key.toString();
        long hash = ComponentInternBridge.xxh64(str);
        itemHashCache.put(item, Long.valueOf(hash));
        itemByHash.putIfAbsent(Long.valueOf(hash), item);
        return hash;
    }

    // -------------------------------------------------------------------------
    // HostCoreRuntime ServerCommandListener & ClientCommandListener
    // -------------------------------------------------------------------------

    @Override
    public void onValidatedInventoryCommand(PlayerInvSync.ValidatedCommand cmd) {
        if (cmd == null || !cmd.isAccepted()) {
            return;
        }
        Object sp = serverPlayers.get(Long.valueOf(cmd.playerEntityId()));
        if (sp == null) {
            diag.warn("AD26_CMD_INV_NO_PLAYER", "No tracked ServerPlayer for entityId=" + cmd.playerEntityId());
            return;
        }
        try {
            ServerHandles sh = ensureServerHandles(sp);
            Object stack = buildItemStack(sh, cmd);
            Object inv = (sh != null && sh.playerGetInventory != null) ? sh.playerGetInventory.invokeExact(sp) : null;
            Object menu = (sh != null && sh.playerContainerMenu != null) ? sh.playerContainerMenu.invokeExact(sp) : null;
            if (menu == null && sh != null && sh.playerInventoryMenu != null) {
                menu = sh.playerInventoryMenu.invokeExact(sp);
            }
            switch (cmd.opcode()) {
                case HostAbi.CMD_SET_PLAYER_SLOT:
                    if (inv != null && sh.invSetItem != null) {
                        sh.invSetItem.invokeExact(inv, cmd.slot(), stack);
                    }
                    break;
                case HostAbi.CMD_SET_CARRIED:
                    if (menu != null && sh.menuSetCarried != null) {
                        sh.menuSetCarried.invokeExact(menu, stack);
                    }
                    break;
                case HostAbi.CMD_DROP_ITEM:
                    if (!cmd.isEmptyStack() && sh != null && sh.playerDrop != null) {
                        Object ignored = sh.playerDrop.invokeExact(sp, stack, false);
                        if (ignored == null && diag != null) {
                            diag.info("AD26_CMD_DROP_EMPTY", "Player.drop returned null for entityId=" + cmd.playerEntityId());
                        }
                    }
                    break;
                default:
                    return;
            }
            if (menu != null && sh.menuBroadcastChanges != null) {
                sh.menuBroadcastChanges.invokeExact(menu);
            }
        } catch (Throwable t) {
            reportHookError("cmd.inventory", t);
        }
    }

    @Override
    public boolean onServerCommand(int opcode, int flags, byte[] payload, int offset, int length) {
        try {
            switch (opcode) {
                case HostAbi.CMD_SET_BLOCK:
                    return handleCmdSetBlock(flags, payload, offset, length);
                case HostAbi.CMD_BLOCK_BATCH:
                    return handleCmdBlockBatch(flags, payload, offset, length);
                default:
                    return false;
            }
        } catch (Throwable t) {
            reportHookError("cmd.server." + opcode, t);
            return true;
        }
    }

    @Override
    public boolean onClientCommand(int opcode, int flags, byte[] payload, int offset, int length) {
        try {
            switch (opcode) {
                case HostAbi.CMD_MARK_SECTION_DIRTY:
                    return handleCmdMarkSectionDirty(payload, offset, length);
                case HostAbi.CMD_DIRTY_CHUNK:
                    return handleCmdDirtyChunk(payload, offset, length);
                case HostAbi.CMD_CURSOR:
                    return handleCmdCursor(flags);
                case HostAbi.CMD_SELECT_HOTBAR:
                    return handleCmdSelectHotbar(payload, offset, length);
                default:
                    return false;
            }
        } catch (Throwable t) {
            reportHookError("cmd.client." + opcode, t);
            return true;
        }
    }

    private boolean handleCmdSetBlock(int flags, byte[] payload, int offset, int length) throws Throwable {
        if (payload == null || length < CMD_SET_BLOCK_MIN_BYTES) {
            diag.warn("AD26_CMD_SET_BLOCK_SHORT", "CMD_SET_BLOCK length=" + length + " < " + CMD_SET_BLOCK_MIN_BYTES);
            return true;
        }
        int dim = Xxh64.le32(payload, offset);
        int x = Xxh64.le32(payload, offset + 4);
        int y = Xxh64.le32(payload, offset + 8);
        int z = Xxh64.le32(payload, offset + 12);
        int stateId = Xxh64.le32(payload, offset + 16);
        int stateMeta = flags & 0xFFFF;
        String blockId = null;
        if (length > CMD_SET_BLOCK_MIN_BYTES) {
            blockId = trimTrailingNuls(
                new String(payload, offset + CMD_SET_BLOCK_MIN_BYTES, length - CMD_SET_BLOCK_MIN_BYTES,
                    StandardCharsets.UTF_8));
            if (blockId.isEmpty()) {
                blockId = null;
            }
        }
        Object level = resolveServerLevel(dim);
        if (level == null) {
            diag.warn("AD26_CMD_SET_BLOCK_NODIM", "CMD_SET_BLOCK unknown dim=" + dim);
            return true;
        }
        ServerHandles sh = ensureServerHandles(level);
        applySingleBlock(sh, level, dim, x, y, z, stateId, stateMeta, blockId, SET_BLOCK_UPDATE_ALL);
        return true;
    }

    private boolean handleCmdBlockBatch(int flags, byte[] payload, int offset, int length) throws Throwable {
        if (payload == null || length < CMD_BLOCK_BATCH_HEADER_BYTES) {
            diag.warn("AD26_CMD_BATCH_SHORT", "CMD_BLOCK_BATCH length=" + length + " < " + CMD_BLOCK_BATCH_HEADER_BYTES);
            return true;
        }
        int dim = Xxh64.le32(payload, offset);
        long rawCount = Integer.toUnsignedLong(Xxh64.le32(payload, offset + 4));
        int batchFlags = Xxh64.le32(payload, offset + 8);
        int available = (length - CMD_BLOCK_BATCH_HEADER_BYTES) / CMD_BLOCK_BATCH_ENTRY_BYTES;
        if (rawCount > MAX_BLOCK_BATCH_COUNT || rawCount > available) {
            diag.warn("AD26_CMD_BATCH_BOUNDS",
                "CMD_BLOCK_BATCH count=" + rawCount + " available=" + available + " cap=" + MAX_BLOCK_BATCH_COUNT);
            return true;
        }
        int count = (int) rawCount;
        if (count == 0) {
            return true;
        }
        Object level = resolveServerLevel(dim);
        if (level == null) {
            diag.warn("AD26_CMD_BATCH_NODIM", "CMD_BLOCK_BATCH unknown dim=" + dim);
            return true;
        }
        ServerHandles sh = ensureServerHandles(level);
        int updateFlags = ((batchFlags & 1) != 0) ? SET_BLOCK_UPDATE_CLIENTS : SET_BLOCK_UPDATE_ALL;
        for (int i = 0; i < count; i++) {
            int entryOff = offset + CMD_BLOCK_BATCH_HEADER_BYTES + i * CMD_BLOCK_BATCH_ENTRY_BYTES;
            long pos64 = Xxh64.le64(payload, entryOff);
            int defId = Xxh64.le32(payload, entryOff + 8);
            int stateMeta = (payload[entryOff + 12] & 0xFF) | ((payload[entryOff + 13] & 0xFF) << 8);
            int x = WorldEventGate.unpackX(pos64);
            int y = WorldEventGate.unpackY(pos64);
            int z = WorldEventGate.unpackZ(pos64);
            applySingleBlock(sh, level, dim, x, y, z, defId, stateMeta, null, updateFlags);
        }
        return true;
    }

    private void applySingleBlock(
        ServerHandles sh,
        Object level,
        int dim,
        int x,
        int y,
        int z,
        int defId,
        int stateMeta,
        String blockId,
        int updateFlags
    ) throws Throwable {
        if (sh == null || sh.blockPosCtor == null) {
            diag.warn("AD26_SET_BLOCK_UNBOUND", "BlockPos handle unbound");
            return;
        }
        Object pos = sh.blockPosCtor.invokeExact(x, y, z);
        String normId = normalizeId(blockId);
        if ("minecraft:air".equals(normId) || (normId == null && defId == 0 && stateMeta == 0)) {
            if (sh.levelRemoveBlock != null) {
                boolean removed = (boolean) sh.levelRemoveBlock.invokeExact(level, pos, false);
                if (!removed) {
                    diag.info("AD26_REMOVE_BLOCK_NOOP", "removeBlock returned false at " + x + "," + y + "," + z);
                }
            }
            return;
        }
        Object state = resolveTargetBlockState(sh, dim, defId, stateMeta, normId);
        if (state == null) {
            diag.warn("AD26_BLOCK_STATE_UNKNOWN",
                "Could not resolve BlockState dim=" + dim + " defId=" + defId + " meta=" + stateMeta + " id=" + normId);
            return;
        }
        if (sh.levelSetBlock3 != null) {
            boolean applied = (boolean) sh.levelSetBlock3.invokeExact(level, pos, state, updateFlags);
            if (!applied) {
                diag.info("AD26_SET_BLOCK_NOOP", "setBlock returned false at " + x + "," + y + "," + z);
            }
        }
    }

    private Object resolveTargetBlockState(ServerHandles sh, int dim, int defId, int stateMeta, String normId)
        throws Throwable {
        BlockStateResolver custom = blockStateResolver;
        if (custom != null) {
            Object resolved = custom.resolve(dim, defId, stateMeta, normId);
            if (resolved != null) {
                return resolved;
            }
        }
        Object block = null;
        Object baseState = null;
        if (normId != null) {
            if (sh.blockRegistry != null && sh.idTryParse != null && sh.registryGetValue != null) {
                Object rid = sh.idTryParse.invokeExact(normId);
                if (rid != null) {
                    boolean present = (sh.registryContainsKey == null)
                        || (boolean) sh.registryContainsKey.invokeExact(sh.blockRegistry, rid);
                    if (present) {
                        block = sh.registryGetValue.invokeExact(sh.blockRegistry, rid);
                    }
                }
            }
            if (block != null && sh.blockDefaultState != null) {
                baseState = sh.blockDefaultState.invokeExact(block);
            }
        } else {
            if (sh.blockStateById != null) {
                baseState = sh.blockStateById.invokeExact(defId);
            }
            if (baseState != null && sh.blockStateGetBlock != null) {
                block = sh.blockStateGetBlock.invokeExact(baseState);
            }
        }
        if (baseState != null && stateMeta != 0 && block != null) {
            return applyStateMeta(sh, block, baseState, stateMeta);
        }
        return baseState;
    }

    private Object applyStateMeta(ServerHandles sh, Object block, Object baseState, int stateMeta) throws Throwable {
        if (sh.blockGetStateDef != null && sh.stateDefPossibleStates != null) {
            Object def = sh.blockGetStateDef.invokeExact(block);
            if (def != null) {
                Object listObj = sh.stateDefPossibleStates.invokeExact(def);
                if (listObj instanceof List<?>) {
                    List<?> states = (List<?>) listObj;
                    if (stateMeta >= 0 && stateMeta < states.size()) {
                        return states.get(stateMeta);
                    }
                    diag.warn("AD26_STATE_META_OOB",
                        "stateMeta=" + stateMeta + " out of range for possibleStates=" + states.size());
                }
            }
        } else if (!loggedPossibleStatesMissing) {
            loggedPossibleStatesMissing = true;
            diag.info("AD26_STATE_META_UNBOUND", "StateDefinition.getPossibleStates unbound; keeping default state");
        }
        return baseState;
    }

    private boolean handleCmdMarkSectionDirty(byte[] payload, int offset, int length) throws Throwable {
        if (payload == null || length < CMD_MARK_SECTION_DIRTY_MIN_BYTES) {
            diag.warn("AD26_CMD_DIRTY_SHORT", "CMD_MARK_SECTION_DIRTY length=" + length);
            return true;
        }
        int sx = Xxh64.le32(payload, offset);
        int sy = Xxh64.le32(payload, offset + 4);
        int sz = Xxh64.le32(payload, offset + 8);
        Object mc = minecraftInstance;
        if (mc == null) {
            return true;
        }
        ClientHandles ch = ensureClientHandles(mc);
        Object lr = (ch != null && ch.mcLevelRenderer != null) ? ch.mcLevelRenderer.invokeExact(mc) : null;
        if (lr != null && ch.lrSetSectionDirty != null) {
            ch.lrSetSectionDirty.invokeExact(lr, sx, sy, sz);
        }
        return true;
    }

    private boolean handleCmdDirtyChunk(byte[] payload, int offset, int length) throws Throwable {
        if (payload == null || length < CMD_DIRTY_CHUNK_MIN_BYTES) {
            diag.warn("AD26_CMD_DIRTY_CHUNK_SHORT", "CMD_DIRTY_CHUNK length=" + length);
            return true;
        }
        int sx = Xxh64.le32(payload, offset + 4) >> 4;
        int sy = Xxh64.le32(payload, offset + 8) >> 4;
        int sz = Xxh64.le32(payload, offset + 12) >> 4;
        Object mc = minecraftInstance;
        if (mc == null) {
            return true;
        }
        ClientHandles ch = ensureClientHandles(mc);
        Object lr = (ch != null && ch.mcLevelRenderer != null) ? ch.mcLevelRenderer.invokeExact(mc) : null;
        if (lr != null && ch.lrSetSectionDirtyWithNeighbors != null) {
            ch.lrSetSectionDirtyWithNeighbors.invokeExact(lr, sx, sy, sz);
        } else if (lr != null && ch.lrSetSectionDirty != null) {
            ch.lrSetSectionDirty.invokeExact(lr, sx, sy, sz);
        }
        return true;
    }

    private boolean handleCmdCursor(int flags) throws Throwable {
        Object mc = minecraftInstance;
        if (mc == null) {
            return true;
        }
        ClientHandles ch = ensureClientHandles(mc);
        Object mh = (ch != null && ch.mcMouseHandler != null) ? ch.mcMouseHandler.invokeExact(mc) : null;
        if (mh == null) {
            return true;
        }
        boolean release = (flags & 1) != 0;
        if (release && ch.mouseRelease != null) {
            ch.mouseRelease.invokeExact(mh);
            runtime.hostFrame().putInt(HostAbi.HF_CURSOR_GRABBED, 0);
        } else if (!release && ch.mouseGrab != null) {
            ch.mouseGrab.invokeExact(mh);
            runtime.hostFrame().putInt(HostAbi.HF_CURSOR_GRABBED, 1);
        }
        return true;
    }

    private boolean handleCmdSelectHotbar(byte[] payload, int offset, int length) throws Throwable {
        if (payload == null || length < 4) {
            return true;
        }
        int slot = Xxh64.le32(payload, offset);
        if (slot < 0 || slot > PlayerInvSync.PLAYER_MAX_HOTBAR_SLOT) {
            return true;
        }
        Object mc = minecraftInstance;
        if (mc == null) {
            return true;
        }
        ClientHandles ch = ensureClientHandles(mc);
        ServerHandles sh = ensureServerHandles(mc);
        Object player = (ch != null && ch.mcPlayer != null) ? ch.mcPlayer.invokeExact(mc) : null;
        if (player == null || sh == null || sh.playerGetInventory == null || sh.invSetSelectedSlot == null) {
            return true;
        }
        Object inv = sh.playerGetInventory.invokeExact(player);
        if (inv != null) {
            sh.invSetSelectedSlot.invokeExact(inv, slot);
        }
        return true;
    }

    private Object buildItemStack(ServerHandles sh, PlayerInvSync.ValidatedCommand cmd) throws Throwable {
        if (sh == null) {
            return null;
        }
        if (cmd.isEmptyStack()) {
            return sh.itemStackEmpty;
        }
        Object item = itemByHash.get(Long.valueOf(cmd.itemHash()));
        if (item == null) {
            diag.warn("AD26_ITEM_HASH_UNKNOWN", "Unknown itemHash=0x" + Long.toHexString(cmd.itemHash()));
            return sh.itemStackEmpty;
        }
        if (sh.itemStackCtorItemCount != null) {
            return sh.itemStackCtorItemCount.invokeExact(item, cmd.count());
        }
        return sh.itemStackEmpty;
    }

    // -------------------------------------------------------------------------
    // Render, texture, camera, and viewport helpers (all MethodHandle-backed)
    // -------------------------------------------------------------------------

    private void extractViewportAndTargets(Object mc) throws Throwable {
        ClientHandles ch = clientHandles;
        if (ch == null) {
            return;
        }
        OffHeapRegion frame = runtime.hostFrame();
        if (ch.mcGetWindow != null) {
            Object win = ch.mcGetWindow.invokeExact(mc);
            if (win != null) {
                syncViewportFromWindow(win, mc);
            }
        }
        if (ch.mcGetMainRenderTarget != null) {
            Object rt = ch.mcGetMainRenderTarget.invokeExact(mc);
            if (rt != null) {
                Object col = (ch.rtGetColorTexture != null) ? ch.rtGetColorTexture.invokeExact(rt) : null;
                Object dep = (ch.rtGetDepthTexture != null) ? ch.rtGetDepthTexture.invokeExact(rt) : null;
                int colId = extractGlTextureId(ch, col);
                int depId = extractGlTextureId(ch, dep);
                int fboId = extractGlFboId(ch, col, dep);
                runtime.renderFrameSync().setMainFboId(fboId);
                frame.putInt(HostAbi.HF_MAIN_FBO_ID, fboId);
                frame.putInt(HostAbi.HF_MAIN_COLOR_TEX, colId);
                frame.putInt(HostAbi.HF_MAIN_DEPTH_TEX, depId);
            }
        }
        if (ch.mcScreen != null) {
            Object screen = ch.mcScreen.invokeExact(mc);
            frame.putInt(HostAbi.HF_MC_SCREEN_OPEN, screen != null ? 1 : 0);
        }
        if (ch.mcMouseHandler != null && ch.mouseIsGrabbed != null) {
            Object mh = ch.mcMouseHandler.invokeExact(mc);
            if (mh != null) {
                boolean grabbed = (boolean) ch.mouseIsGrabbed.invokeExact(mh);
                frame.putInt(HostAbi.HF_CURSOR_GRABBED, grabbed ? 1 : 0);
            }
        }
    }

    private void syncViewportFromWindow(Object win, Object mc) throws Throwable {
        ClientHandles ch = clientHandles;
        if (ch == null) {
            return;
        }
        int fbW = (ch.winGetWidth != null) ? (int) ch.winGetWidth.invokeExact(win) : 0;
        int fbH = (ch.winGetHeight != null) ? (int) ch.winGetHeight.invokeExact(win) : 0;
        int winW = (ch.winGetScreenWidth != null) ? (int) ch.winGetScreenWidth.invokeExact(win) : fbW;
        int winH = (ch.winGetScreenHeight != null) ? (int) ch.winGetScreenHeight.invokeExact(win) : fbH;
        int guiScale = (ch.winGetGuiScale != null) ? (int) ch.winGetGuiScale.invokeExact(win) : 0;
        if (fbW > 0 && fbH > 0) {
            runtime.inputNormalizer().updateGlfwViewport(fbW, fbH, winW > 0 ? winW : fbW, winH > 0 ? winH : fbH, guiScale);
            runtime.flushInputToHostFrame();
        }
    }

    private void captureTerrainAtlasFromSections(ClientHandles ch, Object sections) throws Throwable {
        if (ch == null || ch.sectionsTextureView == null) {
            return;
        }
        Object view = ch.sectionsTextureView.invokeExact(sections);
        int glId = extractGlTextureIdFromView(ch, view);
        if (glId > 0) {
            cachedTerrainAtlasTexId = glId;
            atlasDirty = false;
            runtime.renderFrameSync().setTerrainAtlasTexId(glId);
        }
    }

    private void refreshTerrainAtlasFromMinecraft(Object mc) throws Throwable {
        ClientHandles ch = clientHandles;
        if (ch == null) {
            return;
        }
        int glId = 0;
        if (ch.mcGetAtlasManager != null && ch.atlasMgrGetOrThrow != null && ch.atlasIdBlocks != null) {
            Object mgr = ch.mcGetAtlasManager.invokeExact(mc);
            if (mgr != null) {
                Object atlas = ch.atlasMgrGetOrThrow.invokeExact(mgr, ch.atlasIdBlocks);
                if (atlas != null && ch.absTexGetTexture != null) {
                    glId = extractGlTextureId(ch, ch.absTexGetTexture.invokeExact(atlas));
                }
            }
        }
        if (glId <= 0 && ch.mcGetTextureManager != null && ch.texMgrGetTexture != null && ch.atlasLocBlocks != null) {
            Object tm = ch.mcGetTextureManager.invokeExact(mc);
            if (tm != null) {
                Object tex = ch.texMgrGetTexture.invokeExact(tm, ch.atlasLocBlocks);
                if (tex != null && ch.absTexGetTexture != null) {
                    glId = extractGlTextureId(ch, ch.absTexGetTexture.invokeExact(tex));
                }
            }
        }
        if (glId > 0) {
            cachedTerrainAtlasTexId = glId;
            atlasDirty = false;
            runtime.renderFrameSync().setTerrainAtlasTexId(glId);
        }
    }

    private void refreshLightmapFromMinecraft(Object mc) throws Throwable {
        ClientHandles ch = clientHandles;
        if (ch == null || ch.mcGameRenderer == null) {
            return;
        }
        Object gr = ch.mcGameRenderer.invokeExact(mc);
        if (gr != null) {
            refreshLightmapFromGameRenderer(ch, gr);
        }
    }

    private void refreshLightmapFromGameRenderer(ClientHandles ch, Object gameRenderer) throws Throwable {
        if (ch == null || gameRenderer == null) {
            return;
        }
        Object view = null;
        if (ch.grLevelLightmap != null) {
            view = ch.grLevelLightmap.invokeExact(gameRenderer);
        }
        if (view == null && ch.grLightmap != null) {
            view = ch.grLightmap.invokeExact(gameRenderer);
        }
        int glId = extractGlTextureIdFromView(ch, view);
        if (glId > 0) {
            cachedLightmapTexId = glId;
            runtime.renderFrameSync().setLightmapTexId(glId);
        }
    }

    private int extractGlTextureIdFromView(ClientHandles ch, Object view) throws Throwable {
        if (ch == null || view == null || ch.gpuTexViewTexture == null) {
            return 0;
        }
        Object tex = ch.gpuTexViewTexture.invokeExact(view);
        return extractGlTextureId(ch, tex);
    }

    private int extractGlTextureId(ClientHandles ch, Object tex) throws Throwable {
        if (ch == null || tex == null || ch.glTextureGlId == null) {
            return 0;
        }
        if (ch.glTextureClass != null && !ch.glTextureClass.isInstance(tex)) {
            return 0;
        }
        return (int) ch.glTextureGlId.invokeExact(tex);
    }

    private int extractGlFboId(ClientHandles ch, Object colorTex, Object depthTex) throws Throwable {
        if (ch == null || colorTex == null || ch.renderSystemTryGetDevice == null
            || ch.glDeviceDirectStateAccess == null || ch.glTextureGetFbo == null) {
            return 0;
        }
        if (ch.glTextureClass != null && !ch.glTextureClass.isInstance(colorTex)) {
            return 0;
        }
        Object dev = ch.renderSystemTryGetDevice.invokeExact();
        if (dev == null || (ch.glDeviceClass != null && !ch.glDeviceClass.isInstance(dev))) {
            return 0;
        }
        Object dsa = ch.glDeviceDirectStateAccess.invokeExact(dev);
        if (dsa == null) {
            return 0;
        }
        return Math.max(0, (int) ch.glTextureGetFbo.invokeExact(colorTex, dsa, depthTex));
    }

    private Object getCameraRenderState(ClientHandles ch, Object gameRenderer) throws Throwable {
        if (ch == null || gameRenderer == null || ch.grGetGameRenderState == null
            || ch.grsLevelRenderState == null || ch.lrsCameraRenderState == null) {
            return null;
        }
        Object grs = ch.grGetGameRenderState.invokeExact(gameRenderer);
        if (grs == null) {
            return null;
        }
        Object lrs = ch.grsLevelRenderState.invokeExact(grs);
        if (lrs == null) {
            return null;
        }
        return ch.lrsCameraRenderState.invokeExact(lrs);
    }

    private void readCameraPoseAndFluid(ClientHandles ch, Object camera) throws Throwable {
        if (ch == null || camera == null) {
            return;
        }
        RenderFrameSync rfs = runtime.renderFrameSync();
        if (ch.camPosition != null && ch.vec3X != null && ch.vec3Y != null && ch.vec3Z != null) {
            Object pos = ch.camPosition.invokeExact(camera);
            if (pos != null) {
                double x = (double) ch.vec3X.invokeExact(pos);
                double y = (double) ch.vec3Y.invokeExact(pos);
                double z = (double) ch.vec3Z.invokeExact(pos);
                float yaw = (ch.camYRot != null) ? (float) ch.camYRot.invokeExact(camera) : 0.0f;
                float pitch = (ch.camXRot != null) ? (float) ch.camXRot.invokeExact(camera) : 0.0f;
                rfs.setCamera(x, y, z, yaw, pitch);
                OffHeapRegion frame = runtime.hostFrame();
                frame.putInt(HostAbi.HF_PLAYER_BLOCK_POS, (int) Math.floor(x));
                frame.putInt(HostAbi.HF_PLAYER_BLOCK_POS + 4L, (int) Math.floor(y));
                frame.putInt(HostAbi.HF_PLAYER_BLOCK_POS + 8L, (int) Math.floor(z));
            }
        }
        if (ch.camGetFov != null) {
            float fov = (float) ch.camGetFov.invokeExact(camera);
            if (Float.isFinite(fov) && fov > 0.0f) {
                rfs.setFovDeg(fov);
            }
        }
        if (ch.camDepthFar != null) {
            float df = (float) ch.camDepthFar.invokeExact(camera);
            if (Float.isFinite(df) && df > 0.05f) {
                rfs.setDepthRange(RenderFrameSync.DEFAULT_DEPTH_NEAR, df);
            }
        }
        updateEyeInWaterFromCamera(ch, camera);
    }

    private void updateEyeInWaterFromCamera(ClientHandles ch, Object camera) throws Throwable {
        if (ch == null || camera == null || ch.camGetFluidInCamera == null) {
            return;
        }
        Object fogType = ch.camGetFluidInCamera.invokeExact(camera);
        runtime.renderFrameSync().setEyeInWater(mapFogType(ch, fogType));
    }

    private void extractCameraRenderState(ClientHandles ch, Object crs, Object mvOverride) throws Throwable {
        if (ch == null || crs == null) {
            return;
        }
        RenderFrameSync rfs = runtime.renderFrameSync();
        if (ch.crsDepthFar != null) {
            float df = (float) ch.crsDepthFar.invokeExact(crs);
            if (Float.isFinite(df) && df > 0.05f) {
                rfs.setDepthRange(RenderFrameSync.DEFAULT_DEPTH_NEAR, df);
            }
        }
        if (ch.crsFogType != null) {
            Object fogType = ch.crsFogType.invokeExact(crs);
            rfs.setEyeInWater(mapFogType(ch, fogType));
        }
        if (ch.crsPos != null && ch.vec3X != null && ch.vec3Y != null && ch.vec3Z != null) {
            Object pos = ch.crsPos.invokeExact(crs);
            if (pos != null) {
                double x = (double) ch.vec3X.invokeExact(pos);
                double y = (double) ch.vec3Y.invokeExact(pos);
                double z = (double) ch.vec3Z.invokeExact(pos);
                float yaw = (ch.crsYRot != null) ? (float) ch.crsYRot.invokeExact(crs) : rfs.getYaw();
                float pitch = (ch.crsXRot != null) ? (float) ch.crsXRot.invokeExact(crs) : rfs.getPitch();
                rfs.setCamera(x, y, z, yaw, pitch);
            }
        }
        Object mv = mvOverride != null
            ? mvOverride
            : (ch.crsViewRotationMatrix != null ? ch.crsViewRotationMatrix.invokeExact(crs) : null);
        Object proj = (ch.crsProjectionMatrix != null) ? ch.crsProjectionMatrix.invokeExact(crs) : null;
        writeMatrices(ch, mv, proj);
    }

    private void writeMatrices(ClientHandles ch, Object mv, Object proj) throws Throwable {
        if (ch == null || ch.mat4fcGet == null) {
            return;
        }
        RenderFrameSync rfs = runtime.renderFrameSync();
        OffHeapRegion frame = runtime.hostFrame();
        boolean hasMv = false;
        boolean hasProj = false;
        if (mv != null) {
            float[] ignored = (float[]) ch.mat4fcGet.invokeExact(mv, mvScratch);
            if (ignored != null) {
                rfs.setModelView(mvScratch);
                writeMatrixToRegion(frame, HostAbi.HF_UBO, mvScratch);
                if (invertMat4(mvScratch, invScratch)) {
                    writeMatrixToRegion(frame, HostAbi.HF_GBUFFER_MV_INV, invScratch);
                    writeMatrixToRegion(frame, HostAbi.HF_UBO + 64L, invScratch);
                }
                hasMv = true;
            }
        }
        if (proj != null) {
            float[] ignored = (float[]) ch.mat4fcGet.invokeExact(proj, projScratch);
            if (ignored != null) {
                rfs.setProjection(projScratch);
                writeMatrixToRegion(frame, HostAbi.HF_UBO + 128L, projScratch);
                if (invertMat4(projScratch, invScratch)) {
                    writeMatrixToRegion(frame, HostAbi.HF_GBUFFER_PROJ_INV, invScratch);
                    writeMatrixToRegion(frame, HostAbi.HF_UBO + 192L, invScratch);
                }
                hasProj = true;
            }
        }
        if (hasMv && hasProj) {
            multiplyMat4(projScratch, mvScratch, vpScratch);
            rfs.setViewProj(vpScratch);
        }
        int w = Math.max(1, runtime.inputNormalizer().getCurrentViewport().fbWidth);
        int h = Math.max(1, runtime.inputNormalizer().getCurrentViewport().fbHeight);
        frame.putFloat(HostAbi.HF_UBO + 544L, (float) w);
        frame.putFloat(HostAbi.HF_UBO + 548L, (float) h);
        frame.putFloat(HostAbi.HF_UBO + 552L, 1.0f / (float) w);
        frame.putFloat(HostAbi.HF_UBO + 556L, 1.0f / (float) h);
    }

    private void applyCameraOverrideToCamera(ClientHandles ch, Object camera) throws Throwable {
        RenderFrameSync rfs = runtime.renderFrameSync();
        if (!rfs.isCameraOverrideActive() || ch == null || camera == null) {
            return;
        }
        RenderFrameSync.CameraOverride ov = rfs.getActiveOverride();
        if (!ov.isValid()) {
            return;
        }
        if (ch.camSetPosition != null) {
            ch.camSetPosition.invokeExact(camera, ov.x, ov.y, ov.z);
        }
        if (ch.camSetRotation != null) {
            ch.camSetRotation.invokeExact(camera, ov.yaw, ov.pitch);
        }
    }

    private void applyCameraOverrideToRenderState(ClientHandles ch, Object crs) throws Throwable {
        RenderFrameSync rfs = runtime.renderFrameSync();
        if (!rfs.isCameraOverrideActive() || ch == null || crs == null) {
            return;
        }
        RenderFrameSync.CameraOverride ov = rfs.getActiveOverride();
        if (!ov.isValid()) {
            return;
        }
        if (ch.crsSetPos != null && ch.vec3Ctor != null) {
            Object vec = ch.vec3Ctor.invokeExact(ov.x, ov.y, ov.z);
            ch.crsSetPos.invokeExact(crs, vec);
        }
        if (ch.crsSetYRot != null) {
            ch.crsSetYRot.invokeExact(crs, ov.yaw);
        }
        if (ch.crsSetXRot != null) {
            ch.crsSetXRot.invokeExact(crs, ov.pitch);
        }
    }

    private void extractWorldEnvironment(Object mc, float partialTick) throws Throwable {
        ClientHandles ch = clientHandles;
        ServerHandles sh = serverHandles;
        if (ch == null || ch.mcLevel == null) {
            return;
        }
        Object level = ch.mcLevel.invokeExact(mc);
        if (level == null) {
            return;
        }
        if (sh == null) {
            sh = ensureServerHandles(level);
        }
        OffHeapRegion frame = runtime.hostFrame();
        if (sh != null && sh.levelGetDefaultClockTime != null) {
            frame.putLong(HostAbi.HF_WORLD_TIME_TICKS, (long) sh.levelGetDefaultClockTime.invokeExact(level));
        }
        if (sh != null && sh.levelGetRainLevel != null) {
            frame.putFloat(HostAbi.HF_RAIN_STRENGTH, (float) sh.levelGetRainLevel.invokeExact(level, partialTick));
        }
        if (sh != null && sh.levelGetThunderLevel != null) {
            frame.putFloat(HostAbi.HF_THUNDER_STRENGTH, (float) sh.levelGetThunderLevel.invokeExact(level, partialTick));
        }
        if (sh != null) {
            frame.putInt(HostAbi.HF_DIMENSION_ID, resolveDimensionId(sh, level));
        }
    }

    private void extractClientPlayerState(Object mc) throws Throwable {
        ClientHandles ch = clientHandles;
        if (ch == null || ch.mcPlayer == null) {
            return;
        }
        Object player = ch.mcPlayer.invokeExact(mc);
        if (player == null) {
            return;
        }
        ServerHandles sh = ensureServerHandles(player);
        OffHeapRegion frame = runtime.hostFrame();
        long eid = readEntityId(sh, player);
        frame.putLong(HostAbi.HF_LOCAL_PLAYER_ENTITY, eid);
        if (ch.livingGetHealth != null) {
            frame.putFloat(HostAbi.HF_PLAYER_HEALTH, (float) ch.livingGetHealth.invokeExact(player));
        }
        if (ch.playerGetFoodData != null && ch.foodGetFoodLevel != null) {
            Object food = ch.playerGetFoodData.invokeExact(player);
            if (food != null) {
                frame.putInt(HostAbi.HF_PLAYER_FOOD, (int) ch.foodGetFoodLevel.invokeExact(food));
            }
        }
    }

    private float readPartialTickFromMinecraft(Object mc) throws Throwable {
        if (mc == null) {
            return runtime.renderFrameSync().getPartialTick();
        }
        ClientHandles ch = clientHandles;
        if (ch != null && ch.mcGetDeltaTracker != null) {
            Object dt = ch.mcGetDeltaTracker.invokeExact(mc);
            float pt = readPartialTick(ch, dt);
            if (pt >= 0.0f) {
                return pt;
            }
        }
        return runtime.renderFrameSync().getPartialTick();
    }

    private static float readPartialTick(ClientHandles ch, Object deltaTracker) throws Throwable {
        if (ch == null || deltaTracker == null || ch.deltaGetPartialTick == null) {
            return -1.0f;
        }
        return (float) ch.deltaGetPartialTick.invokeExact(deltaTracker, false);
    }

    private static int mapFogType(ClientHandles ch, Object fogType) {
        if (fogType == null) {
            return RenderFrameSync.EYE_IN_AIR;
        }
        if (ch != null) {
            if (fogType == ch.fogTypeWater) {
                return RenderFrameSync.EYE_IN_WATER;
            }
            if (fogType == ch.fogTypeLava) {
                return RenderFrameSync.EYE_IN_LAVA;
            }
            if (fogType == ch.fogTypePowderSnow) {
                return RenderFrameSync.EYE_IN_POWDER_SNOW;
            }
        }
        if (fogType instanceof Enum<?>) {
            String name = ((Enum<?>) fogType).name();
            if ("WATER".equals(name)) {
                return RenderFrameSync.EYE_IN_WATER;
            }
            if ("LAVA".equals(name)) {
                return RenderFrameSync.EYE_IN_LAVA;
            }
            if ("POWDER_SNOW".equals(name)) {
                return RenderFrameSync.EYE_IN_POWDER_SNOW;
            }
        }
        return RenderFrameSync.EYE_IN_AIR;
    }

    private Object resolveServerLevel(int dim) throws Throwable {
        Object cached = serverLevelsByDim.get(Integer.valueOf(dim));
        if (cached != null) {
            return cached;
        }
        Object srv = serverInstance;
        if (srv == null) {
            return null;
        }
        ServerHandles sh = ensureServerHandles(srv);
        if (sh == null) {
            return null;
        }
        Object resolved = null;
        if (dim == 0 && sh.serverOverworld != null) {
            resolved = sh.serverOverworld.invokeExact(srv);
        } else if (dim == 0 && sh.serverGetLevel != null && sh.levelKeyOverworld != null) {
            resolved = sh.serverGetLevel.invokeExact(srv, sh.levelKeyOverworld);
        } else if (dim == -1 && sh.serverGetLevel != null && sh.levelKeyNether != null) {
            resolved = sh.serverGetLevel.invokeExact(srv, sh.levelKeyNether);
        } else if (dim == 1 && sh.serverGetLevel != null && sh.levelKeyEnd != null) {
            resolved = sh.serverGetLevel.invokeExact(srv, sh.levelKeyEnd);
        }
        if (resolved == null) {
            refreshServerLevels(sh, srv);
            resolved = serverLevelsByDim.get(Integer.valueOf(dim));
        } else {
            serverLevelsByDim.put(Integer.valueOf(dim), resolved);
        }
        return resolved;
    }

    private void refreshServerLevels(ServerHandles sh, Object server) throws Throwable {
        if (sh == null || server == null || sh.serverGetAllLevels == null) {
            return;
        }
        Object all = sh.serverGetAllLevels.invokeExact(server);
        if (all instanceof Iterable<?>) {
            for (Object lvl : (Iterable<?>) all) {
                if (lvl != null) {
                    int dim = resolveDimensionId(sh, lvl);
                    serverLevelsByDim.put(Integer.valueOf(dim), lvl);
                }
            }
        }
    }

    private Path resolveWorldRoot(ServerHandles sh, Object server) throws Throwable {
        if (sh == null || server == null || sh.serverGetWorldPath == null || sh.levelResourceRoot == null) {
            return null;
        }
        Object p = sh.serverGetWorldPath.invokeExact(server, sh.levelResourceRoot);
        return (p instanceof Path) ? (Path) p : null;
    }

    private int resolveDimensionId(ServerHandles sh, Object level) throws Throwable {
        if (sh == null || level == null || sh.levelDimension == null) {
            return 0;
        }
        Object key = sh.levelDimension.invokeExact(level);
        if (key == null) {
            return 0;
        }
        if (key == sh.levelKeyOverworld) {
            return 0;
        }
        if (key == sh.levelKeyNether) {
            return -1;
        }
        if (key == sh.levelKeyEnd) {
            return 1;
        }
        Integer cached = dimIdCache.get(key);
        if (cached != null) {
            return cached.intValue();
        }
        int id = 0;
        if (sh.resourceKeyIdentifier != null) {
            Object ident = sh.resourceKeyIdentifier.invokeExact(key);
            if (ident != null) {
                String s = ident.toString();
                if ("minecraft:overworld".equals(s)) {
                    id = 0;
                } else if ("minecraft:the_nether".equals(s)) {
                    id = -1;
                } else if ("minecraft:the_end".equals(s)) {
                    id = 1;
                } else {
                    int h = (int) ComponentInternBridge.xxh64(s);
                    id = (h == -1 || h == 0 || h == 1) ? 2 : h;
                }
            }
        }
        dimIdCache.put(key, Integer.valueOf(id));
        return id;
    }

    private static boolean isClientSideLevel(ServerHandles sh, Object level) throws Throwable {
        return sh != null && sh.levelIsClientSide != null && (boolean) sh.levelIsClientSide.invokeExact(level);
    }

    private static long readBlockPosLong(ServerHandles sh, Object pos) throws Throwable {
        if (sh != null && pos != null && sh.blockPosAsLong != null) {
            return (long) sh.blockPosAsLong.invokeExact(pos);
        }
        return 0L;
    }

    private static long readEntityId(ServerHandles sh, Object entity) throws Throwable {
        if (sh != null && entity != null && sh.entityGetId != null) {
            return Integer.toUnsignedLong((int) sh.entityGetId.invokeExact(entity));
        }
        return 0L;
    }

    private void pushServerEvent(int kind, int mods, int a, int b, int c) {
        HostCoreRuntime.encodeEventRecord(serverEventScratch, 0, kind, mods, a, b, c);
        if (!runtime.rings().serverEvent.tryPush(serverEventScratch, 0, serverEventScratch.length)) {
            diag.warn("AD26_SERVER_EVENT_FULL", "Dropped server event kind=" + kind);
        }
    }

    private long lookupGlfwProcLoader(ClassLoader cl) {
        if (cl == null) {
            return 0L;
        }
        try {
            SymbolTable sym = runtime.symbolTable();
            MethodHandle getter = sym.bindFieldGetter(
                cl, MethodHandles.publicLookup(), "org/lwjgl/glfw/GLFW$Functions", "GetProcAddress", long.class, true);
            return (long) getter.invoke();
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.info("AD26_GLFW_LOADER_ABSENT", "GLFW$Functions.GetProcAddress unavailable: " + t.getMessage());
            return 0L;
        }
    }

    private ClientHandles ensureClientHandles(Object target) {
        ClientHandles existing = clientHandles;
        if (target == null) {
            return existing;
        }
        ClassLoader cl = target.getClass().getClassLoader();
        if (existing != null && existing.loader == cl) {
            return existing;
        }
        synchronized (this) {
            existing = clientHandles;
            if (existing != null && existing.loader == cl) {
                return existing;
            }
            ClientHandles built = new ClientHandles(cl, runtime.symbolTable(), diag);
            clientHandles = built;
            return built;
        }
    }

    private ServerHandles ensureServerHandles(Object target) {
        ServerHandles existing = serverHandles;
        if (target == null) {
            return existing;
        }
        ClassLoader cl = target.getClass().getClassLoader();
        if (existing != null && existing.loader == cl) {
            return existing;
        }
        synchronized (this) {
            existing = serverHandles;
            if (existing != null && existing.loader == cl) {
                return existing;
            }
            ServerHandles built = new ServerHandles(cl, runtime.symbolTable(), diag);
            serverHandles = built;
            return built;
        }
    }

    private void reportHookError(String hook, Throwable t) {
        if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
        }
        diag.error("AD26_HOOK_" + hook, String.valueOf(t));
    }

    // -------------------------------------------------------------------------
    // MarrowBridge.Dispatcher delegation (supports shared bridge entrypoints)
    // -------------------------------------------------------------------------

    @Override
    public int onHook(long hookBit) {
        return runtime.dispatchIfActive(hookBit);
    }

    @Override
    public void onInit(Object mc, int versionTag) {
        onMinecraftInit(mc);
    }

    @Override
    public void onTick(Object mc, int versionTag) {
        onClientTickHook(mc);
    }

    @Override
    public void onShutdown(Object mc) {
        onMinecraftClose(mc);
    }

    @Override
    public void onResize(Object target, int w, int h) {
        onGameRendererResize(target, w, h);
    }

    @Override
    public void onFrameBegin(Object mc) {
        onRunTickHead(mc, true);
    }

    @Override
    public void onFrameEnd(Object mc) {
        onRunTickTail(mc, true);
    }

    @Override
    public void onWorldPost(Object target, Object mv, Object proj, int versionTag) {
        try {
            ClientHandles ch = ensureClientHandles(target != null ? target : mv);
            writeMatrices(ch, mv, proj);
            runtime.onWorldPost(target, mv, proj, HostAbi.MC_26_1_2);
        } catch (Throwable t) {
            reportHookError("bridge.onWorldPost", t);
        }
    }

    @Override
    public void onHud(Object target, float partialTick, int versionTag) {
        runtime.onHud2d(target, partialTick, HostAbi.MC_26_1_2);
    }

    @Override
    public void onServerTick(Object server) {
        onServerTickHook(server, null);
    }

    @Override
    public void onPlayerJoin(Object player) {
        onPlayerJoinHook(null, null, player, null);
    }

    @Override
    public void onPlayerLeave(Object player) {
        onPlayerLeaveHook(null, player);
    }

    @Override
    public void onNetC2S(Object packet) {
        onCustomPayload(null, packet);
    }

    @Override
    public void onRegisterContent(int tag) {
        onRegisterContentHook();
    }

    @Override
    public void onWorldEvent(int hookBitIdx, Object server, int tag) {
        if (hookBitIdx == 25) {
            onServerLoadLevel(server);
        } else if (hookBitIdx == 26) {
            onSaveEverything(server, false, true, false);
        } else {
            runtime.dispatchIfActive(1L << (hookBitIdx & 63));
        }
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

    // -------------------------------------------------------------------------
    // Fallback redirect callers when no adapter is installed
    // -------------------------------------------------------------------------

    private static final class FallbackRedirects {
        final ClassLoader loader;
        final MethodHandle camGetFov;
        final MethodHandle projSetupPerspective;
        final MethodHandle spgmUseItemOn;

        FallbackRedirects(ClassLoader loader) {
            this.loader = loader;
            SymbolTable sym = SymbolTable.identity(HostAbi.MC_26_1_2);
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            HostDiagRing scratch = new HostDiagRing(16, 1000L);
            this.camGetFov = bindMethod(
                sym, loader, pub, scratch, Mc26PatchPlan.CLS_CAMERA, "getFov", "()F", false, MT_F_O, false);
            this.projSetupPerspective = bindMethod(
                sym, loader, pub, scratch, Mc26PatchPlan.CLS_PROJECTION, "setupPerspective", "(FFFFF)V",
                false, MT_V_OFFFFF, false);
            this.spgmUseItemOn = bindMethod(
                sym, loader, pub, scratch, Mc26PatchPlan.CLS_SERVER_PLAYER_GAME_MODE, "useItemOn",
                Mc26PatchPlan.DESC_USE_ITEM_ON, false, MT_O_OOOOOO, false);
        }
    }

    private static FallbackRedirects getFallbacks(Object target) {
        if (target == null) {
            return null;
        }
        ClassLoader cl = target.getClass().getClassLoader();
        FallbackRedirects cur = fallbackRedirects;
        if (cur != null && cur.loader == cl) {
            return cur;
        }
        synchronized (MinecraftAdapter26.class) {
            cur = fallbackRedirects;
            if (cur != null && cur.loader == cl) {
                return cur;
            }
            FallbackRedirects created = new FallbackRedirects(cl);
            fallbackRedirects = created;
            return created;
        }
    }

    private static float invokeFallbackGetFov(Object camera) {
        FallbackRedirects fb = getFallbacks(camera);
        if (fb != null && fb.camGetFov != null) {
            try {
                return (float) fb.camGetFov.invokeExact(camera);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                System.err.println("[Marrow] Fallback Camera.getFov failed: " + t);
            }
        }
        return RenderFrameSync.DEFAULT_FOV_DEG;
    }

    private static void invokeFallbackSetupPerspective(
        Object projection, float zNear, float zFar, float fov, float width, float height
    ) {
        FallbackRedirects fb = getFallbacks(projection);
        if (fb != null && fb.projSetupPerspective != null) {
            try {
                fb.projSetupPerspective.invokeExact(projection, zNear, zFar, fov, width, height);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                System.err.println("[Marrow] Fallback Projection.setupPerspective failed: " + t);
            }
        }
    }

    private static Object invokeFallbackUseItemOn(
        Object gameMode, Object player, Object level, Object stack, Object hand, Object hitResult
    ) {
        FallbackRedirects fb = getFallbacks(gameMode);
        if (fb != null && fb.spgmUseItemOn != null) {
            try {
                return fb.spgmUseItemOn.invokeExact(gameMode, player, level, stack, hand, hitResult);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                System.err.println("[Marrow] Fallback ServerPlayerGameMode.useItemOn failed: " + t);
            }
        }
        throw new IllegalStateException("ServerPlayerGameMode.useItemOn fallback unavailable");
    }

    // -------------------------------------------------------------------------
    // Pure Java 8 math and utility helpers
    // -------------------------------------------------------------------------

    private static boolean containsId(long[] arr, int count, long target) {
        for (int i = 0; i < count; i++) {
            if (arr[i] == target) {
                return true;
            }
        }
        return false;
    }

    private static String trimTrailingNuls(String s) {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '\0') {
            end--;
        }
        return end == s.length() ? s : s.substring(0, end);
    }

    private static String normalizeId(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        return raw.indexOf(':') < 0 ? ("minecraft:" + raw) : raw;
    }

    private static void writeMatrixToRegion(OffHeapRegion region, long baseOffset, float[] m) {
        for (int i = 0; i < 16; i++) {
            region.putFloat(baseOffset + (long) i * 4L, m[i]);
        }
    }

    /** Column-major 4x4 matrix multiplication: {@code dst = a * b} (all length 16, {@code dst} distinct from inputs). */
    public static void multiplyMat4(float[] a, float[] b, float[] dst) {
        for (int col = 0; col < 4; col++) {
            int c4 = col << 2;
            float b0 = b[c4];
            float b1 = b[c4 + 1];
            float b2 = b[c4 + 2];
            float b3 = b[c4 + 3];
            dst[c4] = a[0] * b0 + a[4] * b1 + a[8] * b2 + a[12] * b3;
            dst[c4 + 1] = a[1] * b0 + a[5] * b1 + a[9] * b2 + a[13] * b3;
            dst[c4 + 2] = a[2] * b0 + a[6] * b1 + a[10] * b2 + a[14] * b3;
            dst[c4 + 3] = a[3] * b0 + a[7] * b1 + a[11] * b2 + a[15] * b3;
        }
    }

    /** Zero-allocation column-major 4x4 matrix inverse. Returns {@code false} when singular. */
    public static boolean invertMat4(float[] m, float[] inv) {
        float s0 = m[0] * m[5] - m[4] * m[1];
        float s1 = m[0] * m[6] - m[4] * m[2];
        float s2 = m[0] * m[7] - m[4] * m[3];
        float s3 = m[1] * m[6] - m[5] * m[2];
        float s4 = m[1] * m[7] - m[5] * m[3];
        float s5 = m[2] * m[7] - m[6] * m[3];

        float c5 = m[10] * m[15] - m[14] * m[11];
        float c4 = m[9] * m[15] - m[13] * m[11];
        float c3 = m[9] * m[14] - m[13] * m[10];
        float c2 = m[8] * m[15] - m[12] * m[11];
        float c1 = m[8] * m[14] - m[12] * m[10];
        float c0 = m[8] * m[13] - m[12] * m[9];

        float det = s0 * c5 - s1 * c4 + s2 * c3 + s3 * c2 - s4 * c1 + s5 * c0;
        if (!Float.isFinite(det) || Math.abs(det) < 1.0e-20f) {
            return false;
        }
        float id = 1.0f / det;
        inv[0] = (m[5] * c5 - m[6] * c4 + m[7] * c3) * id;
        inv[1] = (-m[1] * c5 + m[2] * c4 - m[3] * c3) * id;
        inv[2] = (m[13] * s5 - m[14] * s4 + m[15] * s3) * id;
        inv[3] = (-m[9] * s5 + m[10] * s4 - m[11] * s3) * id;

        inv[4] = (-m[4] * c5 + m[6] * c2 - m[7] * c1) * id;
        inv[5] = (m[0] * c5 - m[2] * c2 + m[3] * c1) * id;
        inv[6] = (-m[12] * s5 + m[14] * s2 - m[15] * s1) * id;
        inv[7] = (m[8] * s5 - m[10] * s2 + m[11] * s1) * id;

        inv[8] = (m[4] * c4 - m[5] * c2 + m[7] * c0) * id;
        inv[9] = (-m[0] * c4 + m[1] * c2 - m[3] * c0) * id;
        inv[10] = (m[12] * s4 - m[13] * s2 + m[15] * s0) * id;
        inv[11] = (-m[8] * s4 + m[9] * s2 - m[11] * s0) * id;

        inv[12] = (-m[4] * c3 + m[5] * c1 - m[6] * c0) * id;
        inv[13] = (m[0] * c3 - m[1] * c1 + m[2] * c0) * id;
        inv[14] = (-m[12] * s3 + m[13] * s1 - m[14] * s0) * id;
        inv[15] = (m[8] * s3 - m[9] * s1 + m[10] * s0) * id;
        return true;
    }

    // -------------------------------------------------------------------------
    // SymbolTable init-time MethodHandle binding helpers
    // -------------------------------------------------------------------------

    private static Method resolvePrivateLookupIn() {
        try {
            return MethodHandles.class.getMethod("privateLookupIn", Class.class, MethodHandles.Lookup.class);
        } catch (NoSuchMethodException e) {
            // Running on Java 8; publicLookup handles public 26.1.2 members and stubs.
            return null;
        }
    }

    private static MethodHandles.Lookup privateLookupFor(
        SymbolTable sym, ClassLoader loader, String mojangInternal, HostDiagRing diag
    ) {
        if (PRIVATE_LOOKUP_IN == null) {
            return MethodHandles.publicLookup();
        }
        String mapped = sym.findClass(mojangInternal);
        if (mapped == null) {
            mapped = mojangInternal;
        }
        try {
            Class<?> target = Class.forName(mapped.replace('/', '.'), false, loader);
            return (MethodHandles.Lookup) PRIVATE_LOOKUP_IN.invoke(null, target, CALLER_LOOKUP);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.info("AD26_PRIVATE_LOOKUP_MISS", "privateLookupIn unavailable for " + mapped + ": " + t.getMessage());
            return MethodHandles.publicLookup();
        }
    }

    private static Class<?> loadClassOpt(SymbolTable sym, ClassLoader loader, String mojangInternal, HostDiagRing diag) {
        String mapped = sym.findClass(mojangInternal);
        if (mapped == null) {
            mapped = mojangInternal;
        }
        try {
            return Class.forName(mapped.replace('/', '.'), false, loader);
        } catch (ClassNotFoundException | LinkageError e) {
            diag.info("AD26_CLASS_MISS", "Optional class absent: " + mapped + " (" + e.getClass().getSimpleName() + ")");
            return null;
        }
    }

    private static MethodHandle bindMethod(
        SymbolTable sym,
        ClassLoader loader,
        MethodHandles.Lookup lookup,
        HostDiagRing diag,
        String owner,
        String name,
        String desc,
        boolean isStatic,
        MethodType adapted,
        boolean required
    ) {
        try {
            MethodHandle mh = sym.bindMethod(loader, lookup, owner, name, desc, isStatic);
            return mh.asType(adapted);
        } catch (RuntimeException e) {
            if (required) {
                diag.error("AD26_BIND_FAIL", "Required method " + owner + "." + name + desc + ": " + e.getMessage());
            } else {
                diag.info("AD26_BIND_MISS", "Optional method " + owner + "." + name + desc + ": " + e.getMessage());
            }
            return null;
        }
    }

    private static MethodHandle bindGetter(
        SymbolTable sym,
        ClassLoader loader,
        MethodHandles.Lookup lookup,
        HostDiagRing diag,
        String owner,
        String name,
        boolean isStatic,
        MethodType adapted,
        boolean required
    ) {
        try {
            MethodHandle mh = sym.bindFieldGetter(loader, lookup, owner, name, isStatic);
            return mh.asType(adapted);
        } catch (RuntimeException e) {
            if (required) {
                diag.error("AD26_BIND_FAIL", "Required field getter " + owner + "." + name + ": " + e.getMessage());
            } else {
                diag.info("AD26_BIND_MISS", "Optional field getter " + owner + "." + name + ": " + e.getMessage());
            }
            return null;
        }
    }

    private static MethodHandle bindSetter(
        SymbolTable sym,
        ClassLoader loader,
        MethodHandles.Lookup lookup,
        HostDiagRing diag,
        String owner,
        String name,
        boolean isStatic,
        MethodType adapted,
        boolean required
    ) {
        try {
            MethodHandle mh = sym.bindFieldSetter(loader, lookup, owner, name, isStatic);
            return mh.asType(adapted);
        } catch (RuntimeException e) {
            if (required) {
                diag.error("AD26_BIND_FAIL", "Required field setter " + owner + "." + name + ": " + e.getMessage());
            } else {
                diag.info("AD26_BIND_MISS", "Optional field setter " + owner + "." + name + ": " + e.getMessage());
            }
            return null;
        }
    }

    private static Object readStaticOpt(
        SymbolTable sym, ClassLoader loader, HostDiagRing diag, String owner, String fieldName
    ) {
        try {
            MethodHandle mh = sym.bindFieldGetter(loader, MethodHandles.publicLookup(), owner, fieldName, true);
            return mh.asType(MT_O_).invokeExact();
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.info("AD26_STATIC_MISS", "Optional static field " + owner + "." + fieldName + ": " + t.getMessage());
            return null;
        }
    }

    // -------------------------------------------------------------------------
    // Client-side pre-bound MethodHandle bundle
    // -------------------------------------------------------------------------

    private static final class ClientHandles {
        final ClassLoader loader;
        final boolean coreBound;

        final MethodHandle mcGetWindow;
        final MethodHandle mcGetMainRenderTarget;
        final MethodHandle mcGetAtlasManager;
        final MethodHandle mcGetTextureManager;
        final MethodHandle mcGetDeltaTracker;
        final MethodHandle mcLevelRenderer;
        final MethodHandle mcGameRenderer;
        final MethodHandle mcMouseHandler;
        final MethodHandle mcLevel;
        final MethodHandle mcPlayer;
        final MethodHandle mcScreen;

        final MethodHandle winGetWidth;
        final MethodHandle winGetHeight;
        final MethodHandle winGetScreenWidth;
        final MethodHandle winGetScreenHeight;
        final MethodHandle winGetGuiScale;

        final MethodHandle rtGetColorTexture;
        final MethodHandle rtGetDepthTexture;
        final MethodHandle gpuTexViewTexture;
        final MethodHandle sectionsTextureView;
        final Class<?> glTextureClass;
        final MethodHandle glTextureGlId;
        final MethodHandle glTextureGetFbo;
        final MethodHandle renderSystemTryGetDevice;
        final Class<?> glDeviceClass;
        final MethodHandle glDeviceDirectStateAccess;

        final MethodHandle atlasMgrGetOrThrow;
        final MethodHandle texMgrGetTexture;
        final MethodHandle absTexGetTexture;
        final Object atlasIdBlocks;
        final Object atlasLocBlocks;

        final MethodHandle grGetMainCamera;
        final MethodHandle grGetGameRenderState;
        final MethodHandle grLightmap;
        final MethodHandle grLevelLightmap;
        final MethodHandle grsLevelRenderState;
        final MethodHandle lrsCameraRenderState;
        final MethodHandle crsPos;
        final MethodHandle crsSetPos;
        final MethodHandle crsXRot;
        final MethodHandle crsSetXRot;
        final MethodHandle crsYRot;
        final MethodHandle crsSetYRot;
        final MethodHandle crsDepthFar;
        final MethodHandle crsFogType;
        final MethodHandle crsViewRotationMatrix;
        final MethodHandle crsProjectionMatrix;

        final MethodHandle camPosition;
        final MethodHandle camXRot;
        final MethodHandle camYRot;
        final MethodHandle camGetFov;
        final MethodHandle camGetFluidInCamera;
        final MethodHandle camDepthFar;
        final MethodHandle camSetPosition;
        final MethodHandle camSetRotation;
        final MethodHandle projSetupPerspective;

        final MethodHandle vec3Ctor;
        final MethodHandle vec3X;
        final MethodHandle vec3Y;
        final MethodHandle vec3Z;
        final MethodHandle mat4fcGet;
        final MethodHandle vec4fGetX;
        final MethodHandle vec4fGetY;
        final MethodHandle vec4fGetZ;
        final MethodHandle vec4fSetX;
        final MethodHandle vec4fSetY;
        final MethodHandle vec4fSetZ;

        final MethodHandle deltaGetPartialTick;
        final MethodHandle lrSetSectionDirty;
        final MethodHandle lrSetSectionDirtyWithNeighbors;

        final MethodHandle keyEventKey;
        final MethodHandle keyEventScancode;
        final MethodHandle keyEventModifiers;
        final MethodHandle charEventCodepoint;
        final MethodHandle mouseBtnButton;
        final MethodHandle mouseBtnModifiers;
        final MethodHandle mouseIsGrabbed;
        final MethodHandle mouseGrab;
        final MethodHandle mouseRelease;

        final Object fogTypeWater;
        final Object fogTypeLava;
        final Object fogTypePowderSnow;

        final MethodHandle livingGetHealth;
        final MethodHandle playerGetFoodData;
        final MethodHandle foodGetFoodLevel;

        ClientHandles(ClassLoader cl, SymbolTable sym, HostDiagRing diag) {
            this.loader = cl;
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            MethodHandles.Lookup camPriv = privateLookupFor(sym, cl, Mc26PatchPlan.CLS_CAMERA, diag);

            String mc = Mc26PatchPlan.CLS_MINECRAFT;
            mcGetWindow = bindMethod(sym, cl, pub, diag, mc, "getWindow",
                "()Lcom/mojang/blaze3d/platform/Window;", false, MT_O_O, false);
            mcGetMainRenderTarget = bindMethod(sym, cl, pub, diag, mc, "getMainRenderTarget",
                "()Lcom/mojang/blaze3d/pipeline/RenderTarget;", false, MT_O_O, false);
            mcGetAtlasManager = bindMethod(sym, cl, pub, diag, mc, "getAtlasManager",
                "()Lnet/minecraft/client/resources/model/sprite/AtlasManager;", false, MT_O_O, false);
            mcGetTextureManager = bindMethod(sym, cl, pub, diag, mc, "getTextureManager",
                "()Lnet/minecraft/client/renderer/texture/TextureManager;", false, MT_O_O, false);
            mcGetDeltaTracker = bindMethod(sym, cl, pub, diag, mc, "getDeltaTracker",
                "()Lnet/minecraft/client/DeltaTracker;", false, MT_O_O, false);
            mcLevelRenderer = bindGetter(sym, cl, pub, diag, mc, "levelRenderer", false, MT_O_O, false);
            mcGameRenderer = bindGetter(sym, cl, pub, diag, mc, "gameRenderer", false, MT_O_O, false);
            mcMouseHandler = bindGetter(sym, cl, pub, diag, mc, "mouseHandler", false, MT_O_O, false);
            mcLevel = bindGetter(sym, cl, pub, diag, mc, "level", false, MT_O_O, false);
            mcPlayer = bindGetter(sym, cl, pub, diag, mc, "player", false, MT_O_O, false);
            mcScreen = bindGetter(sym, cl, pub, diag, mc, "screen", false, MT_O_O, false);

            String win = Mc26PatchPlan.CLS_WINDOW;
            winGetWidth = bindMethod(sym, cl, pub, diag, win, "getWidth", "()I", false, MT_I_O, false);
            winGetHeight = bindMethod(sym, cl, pub, diag, win, "getHeight", "()I", false, MT_I_O, false);
            winGetScreenWidth = bindMethod(sym, cl, pub, diag, win, "getScreenWidth", "()I", false, MT_I_O, false);
            winGetScreenHeight = bindMethod(sym, cl, pub, diag, win, "getScreenHeight", "()I", false, MT_I_O, false);
            winGetGuiScale = bindMethod(sym, cl, pub, diag, win, "getGuiScale", "()I", false, MT_I_O, false);

            String rt = "com/mojang/blaze3d/pipeline/RenderTarget";
            rtGetColorTexture = bindMethod(sym, cl, pub, diag, rt, "getColorTexture",
                "()Lcom/mojang/blaze3d/textures/GpuTexture;", false, MT_O_O, false);
            rtGetDepthTexture = bindMethod(sym, cl, pub, diag, rt, "getDepthTexture",
                "()Lcom/mojang/blaze3d/textures/GpuTexture;", false, MT_O_O, false);
            gpuTexViewTexture = bindMethod(sym, cl, pub, diag, "com/mojang/blaze3d/textures/GpuTextureView",
                "texture", "()Lcom/mojang/blaze3d/textures/GpuTexture;", false, MT_O_O, false);
            sectionsTextureView = bindMethod(sym, cl, pub, diag, Mc26PatchPlan.CLS_CHUNK_SECTIONS_TO_RENDER,
                "textureView", "()Lcom/mojang/blaze3d/textures/GpuTextureView;", false, MT_O_O, false);

            String glTex = "com/mojang/blaze3d/opengl/GlTexture";
            glTextureClass = loadClassOpt(sym, cl, glTex, diag);
            glTextureGlId = bindMethod(sym, cl, pub, diag, glTex, "glId", "()I", false, MT_I_O, false);
            glTextureGetFbo = bindMethod(sym, cl, pub, diag, glTex, "getFbo",
                "(Lcom/mojang/blaze3d/opengl/DirectStateAccess;Lcom/mojang/blaze3d/textures/GpuTexture;)I",
                false, MT_I_OOO, false);
            renderSystemTryGetDevice = bindMethod(sym, cl, pub, diag, Mc26PatchPlan.CLS_RENDER_SYSTEM,
                "tryGetDevice", "()Lcom/mojang/blaze3d/systems/GpuDevice;", true, MT_O_, false);
            String glDev = "com/mojang/blaze3d/opengl/GlDevice";
            glDeviceClass = loadClassOpt(sym, cl, glDev, diag);
            glDeviceDirectStateAccess = bindMethod(sym, cl, pub, diag, glDev, "directStateAccess",
                "()Lcom/mojang/blaze3d/opengl/DirectStateAccess;", false, MT_O_O, false);

            atlasMgrGetOrThrow = bindMethod(sym, cl, pub, diag,
                "net/minecraft/client/resources/model/sprite/AtlasManager", "getAtlasOrThrow",
                "(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/texture/TextureAtlas;",
                false, MT_O_OO, false);
            texMgrGetTexture = bindMethod(sym, cl, pub, diag,
                "net/minecraft/client/renderer/texture/TextureManager", "getTexture",
                "(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/texture/AbstractTexture;",
                false, MT_O_OO, false);
            absTexGetTexture = bindMethod(sym, cl, pub, diag,
                "net/minecraft/client/renderer/texture/AbstractTexture", "getTexture",
                "()Lcom/mojang/blaze3d/textures/GpuTexture;", false, MT_O_O, false);
            atlasIdBlocks = readStaticOpt(sym, cl, diag, "net/minecraft/data/AtlasIds", "BLOCKS");
            atlasLocBlocks = readStaticOpt(
                sym, cl, diag, "net/minecraft/client/renderer/texture/TextureAtlas", "LOCATION_BLOCKS");

            String gr = Mc26PatchPlan.CLS_GAME_RENDERER;
            grGetMainCamera = bindMethod(sym, cl, pub, diag, gr, "getMainCamera",
                "()Lnet/minecraft/client/Camera;", false, MT_O_O, false);
            grGetGameRenderState = bindMethod(sym, cl, pub, diag, gr, "getGameRenderState",
                "()Lnet/minecraft/client/renderer/state/GameRenderState;", false, MT_O_O, false);
            grLightmap = bindMethod(sym, cl, pub, diag, gr, "lightmap",
                "()Lcom/mojang/blaze3d/textures/GpuTextureView;", false, MT_O_O, false);
            grLevelLightmap = bindMethod(sym, cl, pub, diag, gr, "levelLightmap",
                "()Lcom/mojang/blaze3d/textures/GpuTextureView;", false, MT_O_O, false);
            grsLevelRenderState = bindGetter(sym, cl, pub, diag,
                "net/minecraft/client/renderer/state/GameRenderState", "levelRenderState", false, MT_O_O, false);
            lrsCameraRenderState = bindGetter(sym, cl, pub, diag,
                "net/minecraft/client/renderer/state/level/LevelRenderState", "cameraRenderState", false, MT_O_O, false);

            String crs = "net/minecraft/client/renderer/state/level/CameraRenderState";
            crsPos = bindGetter(sym, cl, pub, diag, crs, "pos", false, MT_O_O, false);
            crsSetPos = bindSetter(sym, cl, pub, diag, crs, "pos", false, MT_V_OO, false);
            crsXRot = bindGetter(sym, cl, pub, diag, crs, "xRot", false, MT_F_O, false);
            crsSetXRot = bindSetter(sym, cl, pub, diag, crs, "xRot", false, MT_V_OF, false);
            crsYRot = bindGetter(sym, cl, pub, diag, crs, "yRot", false, MT_F_O, false);
            crsSetYRot = bindSetter(sym, cl, pub, diag, crs, "yRot", false, MT_V_OF, false);
            crsDepthFar = bindGetter(sym, cl, pub, diag, crs, "depthFar", false, MT_F_O, false);
            crsFogType = bindGetter(sym, cl, pub, diag, crs, "fogType", false, MT_O_O, false);
            crsViewRotationMatrix = bindGetter(sym, cl, pub, diag, crs, "viewRotationMatrix", false, MT_O_O, false);
            crsProjectionMatrix = bindGetter(sym, cl, pub, diag, crs, "projectionMatrix", false, MT_O_O, false);

            String cam = Mc26PatchPlan.CLS_CAMERA;
            camPosition = bindMethod(sym, cl, pub, diag, cam, "position",
                "()Lnet/minecraft/world/phys/Vec3;", false, MT_O_O, false);
            camXRot = bindMethod(sym, cl, pub, diag, cam, "xRot", "()F", false, MT_F_O, false);
            camYRot = bindMethod(sym, cl, pub, diag, cam, "yRot", "()F", false, MT_F_O, false);
            camGetFov = bindMethod(sym, cl, pub, diag, cam, "getFov", "()F", false, MT_F_O, false);
            camGetFluidInCamera = bindMethod(sym, cl, pub, diag, cam, "getFluidInCamera",
                "()Lnet/minecraft/world/level/material/FogType;", false, MT_O_O, false);
            camDepthFar = bindGetter(sym, cl, camPriv, diag, cam, "depthFar", false, MT_F_O, false);
            camSetPosition = bindMethod(sym, cl, camPriv, diag, cam, "setPosition", "(DDD)V", false, MT_V_ODDD, false);
            camSetRotation = bindMethod(sym, cl, camPriv, diag, cam, "setRotation", "(FF)V", false, MT_V_OFF, false);
            projSetupPerspective = bindMethod(sym, cl, pub, diag, Mc26PatchPlan.CLS_PROJECTION,
                "setupPerspective", "(FFFFF)V", false, MT_V_OFFFFF, false);

            String vec3 = "net/minecraft/world/phys/Vec3";
            vec3Ctor = bindMethod(sym, cl, pub, diag, vec3, "<init>", "(DDD)V", false, MT_O_DDD, false);
            vec3X = bindGetter(sym, cl, pub, diag, vec3, "x", false, MT_D_O, false);
            vec3Y = bindGetter(sym, cl, pub, diag, vec3, "y", false, MT_D_O, false);
            vec3Z = bindGetter(sym, cl, pub, diag, vec3, "z", false, MT_D_O, false);
            mat4fcGet = bindMethod(sym, cl, pub, diag, "org/joml/Matrix4fc", "get", "([F)[F", false, MT_FA_OFA, false);

            String vec4 = "org/joml/Vector4f";
            vec4fGetX = bindGetter(sym, cl, pub, diag, vec4, "x", false, MT_F_O, false);
            vec4fGetY = bindGetter(sym, cl, pub, diag, vec4, "y", false, MT_F_O, false);
            vec4fGetZ = bindGetter(sym, cl, pub, diag, vec4, "z", false, MT_F_O, false);
            vec4fSetX = bindSetter(sym, cl, pub, diag, vec4, "x", false, MT_V_OF, false);
            vec4fSetY = bindSetter(sym, cl, pub, diag, vec4, "y", false, MT_V_OF, false);
            vec4fSetZ = bindSetter(sym, cl, pub, diag, vec4, "z", false, MT_V_OF, false);

            deltaGetPartialTick = bindMethod(sym, cl, pub, diag, "net/minecraft/client/DeltaTracker",
                "getGameTimeDeltaPartialTick", "(Z)F", false, MT_F_OZ, false);
            lrSetSectionDirty = bindMethod(sym, cl, pub, diag, Mc26PatchPlan.CLS_LEVEL_RENDERER,
                "setSectionDirty", "(III)V", false, MT_V_OIII, false);
            lrSetSectionDirtyWithNeighbors = bindMethod(sym, cl, pub, diag, Mc26PatchPlan.CLS_LEVEL_RENDERER,
                "setSectionDirtyWithNeighbors", "(III)V", false, MT_V_OIII, false);

            String ke = "net/minecraft/client/input/KeyEvent";
            keyEventKey = bindMethod(sym, cl, pub, diag, ke, "key", "()I", false, MT_I_O, false);
            keyEventScancode = bindMethod(sym, cl, pub, diag, ke, "scancode", "()I", false, MT_I_O, false);
            keyEventModifiers = bindMethod(sym, cl, pub, diag, ke, "modifiers", "()I", false, MT_I_O, false);
            charEventCodepoint = bindMethod(sym, cl, pub, diag, "net/minecraft/client/input/CharacterEvent",
                "codepoint", "()I", false, MT_I_O, false);
            String mbi = "net/minecraft/client/input/MouseButtonInfo";
            mouseBtnButton = bindMethod(sym, cl, pub, diag, mbi, "button", "()I", false, MT_I_O, false);
            mouseBtnModifiers = bindMethod(sym, cl, pub, diag, mbi, "modifiers", "()I", false, MT_I_O, false);
            String mh = Mc26PatchPlan.CLS_MOUSE_HANDLER;
            mouseIsGrabbed = bindMethod(sym, cl, pub, diag, mh, "isMouseGrabbed", "()Z", false, MT_Z_O, false);
            mouseGrab = bindMethod(sym, cl, pub, diag, mh, "grabMouse", "()V", false, MT_V_O, false);
            mouseRelease = bindMethod(sym, cl, pub, diag, mh, "releaseMouse", "()V", false, MT_V_O, false);

            String ft = "net/minecraft/world/level/material/FogType";
            fogTypeWater = readStaticOpt(sym, cl, diag, ft, "WATER");
            fogTypeLava = readStaticOpt(sym, cl, diag, ft, "LAVA");
            fogTypePowderSnow = readStaticOpt(sym, cl, diag, ft, "POWDER_SNOW");

            livingGetHealth = bindMethod(sym, cl, pub, diag, "net/minecraft/world/entity/LivingEntity",
                "getHealth", "()F", false, MT_F_O, false);
            playerGetFoodData = bindMethod(sym, cl, pub, diag, "net/minecraft/world/entity/player/Player",
                "getFoodData", "()Lnet/minecraft/world/food/FoodData;", false, MT_O_O, false);
            foodGetFoodLevel = bindMethod(sym, cl, pub, diag, "net/minecraft/world/food/FoodData",
                "getFoodLevel", "()I", false, MT_I_O, false);

            coreBound = (mcGetWindow != null || camGetFov != null || crsDepthFar != null || glTextureGlId != null);
        }
    }

    // -------------------------------------------------------------------------
    // Server/shared pre-bound MethodHandle bundle
    // -------------------------------------------------------------------------

    private static final class ServerHandles {
        final ClassLoader loader;
        final boolean coreBound;

        final MethodHandle serverGetPlayerList;
        final MethodHandle serverOverworld;
        final MethodHandle serverGetLevel;
        final MethodHandle serverGetAllLevels;
        final MethodHandle serverGetWorldPath;
        final Object levelResourceRoot;
        final MethodHandle playerListGetPlayers;
        final MethodHandle serverLevelGetServer;

        final MethodHandle levelIsClientSide;
        final MethodHandle levelDimension;
        final MethodHandle levelGetBlockState;
        final MethodHandle levelSetBlock3;
        final MethodHandle levelRemoveBlock;
        final MethodHandle levelGetDefaultClockTime;
        final MethodHandle levelGetRainLevel;
        final MethodHandle levelGetThunderLevel;
        final Object levelKeyOverworld;
        final Object levelKeyNether;
        final Object levelKeyEnd;
        final MethodHandle resourceKeyIdentifier;

        final MethodHandle blockPosCtor;
        final MethodHandle blockPosAsLong;
        final MethodHandle blockStateGetBlock;
        final MethodHandle blockStateIsAir;
        final MethodHandle blockStateById;
        final MethodHandle blockDefaultState;
        final MethodHandle blockGetStateDef;
        final MethodHandle stateDefPossibleStates;
        final Object blockRegistry;
        final Object itemRegistry;
        final MethodHandle idTryParse;
        final MethodHandle registryContainsKey;
        final MethodHandle registryGetValue;
        final MethodHandle registryGetKey;

        final MethodHandle chunkGetPos;
        final MethodHandle chunkPosX;
        final MethodHandle chunkPosZ;

        final MethodHandle entityGetId;
        final MethodHandle entityGetUuid;
        final MethodHandle entityGetScoreboardName;
        final MethodHandle entityLevel;
        final MethodHandle entityGetX;
        final MethodHandle entityGetY;
        final MethodHandle entityGetZ;
        final MethodHandle entityGetYRot;
        final MethodHandle entityGetXRot;
        final MethodHandle entityIsShiftKeyDown;

        final MethodHandle playerGetInventory;
        final MethodHandle playerContainerMenu;
        final MethodHandle playerInventoryMenu;
        final MethodHandle playerDrop;
        final MethodHandle spGameModeMethod;
        final MethodHandle gameTypeGetId;

        final MethodHandle invGetSelectedSlot;
        final MethodHandle invSetSelectedSlot;
        final MethodHandle invGetContainerSize;
        final MethodHandle invGetItem;
        final MethodHandle invSetItem;
        final MethodHandle menuGetCarried;
        final MethodHandle menuSetCarried;
        final MethodHandle menuBroadcastChanges;

        final Object itemStackEmpty;
        final MethodHandle itemStackCtorItemCount;
        final MethodHandle itemStackIsEmpty;
        final MethodHandle itemStackGetItem;
        final MethodHandle itemStackGetCount;
        final MethodHandle itemStackGetComponentsPatch;
        final MethodHandle itemInstanceGetMaxStack;
        final MethodHandle itemGetDefaultMaxStack;
        final Object dataComponentPatchEmpty;
        final MethodHandle dataComponentPatchIsEmpty;

        final MethodHandle spgmLevel;
        final MethodHandle spgmPlayer;
        final MethodHandle spgmUseItemOn;
        final Object resConsume;
        final Object resFail;
        final MethodHandle bhrGetBlockPos;
        final MethodHandle bhrGetDirection;
        final MethodHandle dirGet3DDataValue;

        final MethodHandle sgplPlayer;
        final MethodHandle pktCustomPayload;
        final MethodHandle customPayloadType;
        final MethodHandle customPayloadTypeId;

        ServerHandles(ClassLoader cl, SymbolTable sym, HostDiagRing diag) {
            this.loader = cl;
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            MethodHandles.Lookup spgmPriv = privateLookupFor(sym, cl, Mc26PatchPlan.CLS_SERVER_PLAYER_GAME_MODE, diag);

            String srv = Mc26PatchPlan.CLS_MINECRAFT_SERVER;
            serverGetPlayerList = bindMethod(sym, cl, pub, diag, srv, "getPlayerList",
                "()Lnet/minecraft/server/players/PlayerList;", false, MT_O_O, false);
            serverOverworld = bindMethod(sym, cl, pub, diag, srv, "overworld",
                "()Lnet/minecraft/server/level/ServerLevel;", false, MT_O_O, false);
            serverGetLevel = bindMethod(sym, cl, pub, diag, srv, "getLevel",
                "(Lnet/minecraft/resources/ResourceKey;)Lnet/minecraft/server/level/ServerLevel;",
                false, MT_O_OO, false);
            serverGetAllLevels = bindMethod(sym, cl, pub, diag, srv, "getAllLevels",
                "()Ljava/lang/Iterable;", false, MT_O_O, false);
            serverGetWorldPath = bindMethod(sym, cl, pub, diag, srv, "getWorldPath",
                "(Lnet/minecraft/world/level/storage/LevelResource;)Ljava/nio/file/Path;", false, MT_O_OO, false);
            levelResourceRoot = readStaticOpt(sym, cl, diag, "net/minecraft/world/level/storage/LevelResource", "ROOT");
            playerListGetPlayers = bindMethod(sym, cl, pub, diag, Mc26PatchPlan.CLS_PLAYER_LIST,
                "getPlayers", "()Ljava/util/List;", false, MT_O_O, false);
            serverLevelGetServer = bindMethod(sym, cl, pub, diag, Mc26PatchPlan.CLS_SERVER_LEVEL,
                "getServer", "()Lnet/minecraft/server/MinecraftServer;", false, MT_O_O, false);

            String lvl = Mc26PatchPlan.CLS_LEVEL;
            levelIsClientSide = bindMethod(sym, cl, pub, diag, lvl, "isClientSide", "()Z", false, MT_Z_O, false);
            levelDimension = bindMethod(sym, cl, pub, diag, lvl, "dimension",
                "()Lnet/minecraft/resources/ResourceKey;", false, MT_O_O, false);
            levelGetBlockState = bindMethod(sym, cl, pub, diag, lvl, "getBlockState",
                "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;",
                false, MT_O_OO, false);
            levelSetBlock3 = bindMethod(sym, cl, pub, diag, lvl, "setBlock",
                "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z",
                false, MT_Z_OOOI, false);
            levelRemoveBlock = bindMethod(sym, cl, pub, diag, lvl, "removeBlock",
                "(Lnet/minecraft/core/BlockPos;Z)Z", false, MT_Z_OOZ, false);
            levelGetDefaultClockTime = bindMethod(sym, cl, pub, diag, lvl, "getDefaultClockTime",
                "()J", false, MT_J_O, false);
            levelGetRainLevel = bindMethod(sym, cl, pub, diag, lvl, "getRainLevel", "(F)F", false, MT_F_OF, false);
            levelGetThunderLevel = bindMethod(sym, cl, pub, diag, lvl, "getThunderLevel", "(F)F", false, MT_F_OF, false);
            levelKeyOverworld = readStaticOpt(sym, cl, diag, lvl, "OVERWORLD");
            levelKeyNether = readStaticOpt(sym, cl, diag, lvl, "NETHER");
            levelKeyEnd = readStaticOpt(sym, cl, diag, lvl, "END");
            resourceKeyIdentifier = bindMethod(sym, cl, pub, diag, "net/minecraft/resources/ResourceKey",
                "identifier", "()Lnet/minecraft/resources/Identifier;", false, MT_O_O, false);

            String bp = "net/minecraft/core/BlockPos";
            blockPosCtor = bindMethod(sym, cl, pub, diag, bp, "<init>", "(III)V", false, MT_O_III, false);
            blockPosAsLong = bindMethod(sym, cl, pub, diag, bp, "asLong", "()J", false, MT_J_O, false);

            String bsb = "net/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase";
            blockStateGetBlock = bindMethod(sym, cl, pub, diag, bsb, "getBlock",
                "()Lnet/minecraft/world/level/block/Block;", false, MT_O_O, false);
            blockStateIsAir = bindMethod(sym, cl, pub, diag, bsb, "isAir", "()Z", false, MT_Z_O, false);
            String blk = "net/minecraft/world/level/block/Block";
            blockStateById = bindMethod(sym, cl, pub, diag, blk, "stateById",
                "(I)Lnet/minecraft/world/level/block/state/BlockState;", true, MT_O_I, false);
            blockDefaultState = bindMethod(sym, cl, pub, diag, blk, "defaultBlockState",
                "()Lnet/minecraft/world/level/block/state/BlockState;", false, MT_O_O, false);
            blockGetStateDef = bindMethod(sym, cl, pub, diag, blk, "getStateDefinition",
                "()Lnet/minecraft/world/level/block/state/StateDefinition;", false, MT_O_O, false);
            stateDefPossibleStates = bindMethod(sym, cl, pub, diag,
                "net/minecraft/world/level/block/state/StateDefinition", "getPossibleStates",
                "()Lcom/google/common/collect/ImmutableList;", false, MT_O_O, false);

            blockRegistry = readStaticOpt(sym, cl, diag, Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, "BLOCK");
            itemRegistry = readStaticOpt(sym, cl, diag, Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, "ITEM");
            idTryParse = bindMethod(sym, cl, pub, diag, "net/minecraft/resources/Identifier", "tryParse",
                "(Ljava/lang/String;)Lnet/minecraft/resources/Identifier;", true, MT_O_O, false);
            String reg = "net/minecraft/core/Registry";
            registryContainsKey = bindMethod(sym, cl, pub, diag, reg, "containsKey",
                "(Lnet/minecraft/resources/Identifier;)Z", false, MT_Z_OO, false);
            registryGetValue = bindMethod(sym, cl, pub, diag, reg, "getValue",
                "(Lnet/minecraft/resources/Identifier;)Ljava/lang/Object;", false, MT_O_OO, false);
            registryGetKey = bindMethod(sym, cl, pub, diag, reg, "getKey",
                "(Ljava/lang/Object;)Lnet/minecraft/resources/Identifier;", false, MT_O_OO, false);

            chunkGetPos = bindMethod(sym, cl, pub, diag, "net/minecraft/world/level/chunk/ChunkAccess",
                "getPos", "()Lnet/minecraft/world/level/ChunkPos;", false, MT_O_O, false);
            chunkPosX = bindMethod(sym, cl, pub, diag, "net/minecraft/world/level/ChunkPos", "x", "()I", false, MT_I_O, false);
            chunkPosZ = bindMethod(sym, cl, pub, diag, "net/minecraft/world/level/ChunkPos", "z", "()I", false, MT_I_O, false);

            String ent = "net/minecraft/world/entity/Entity";
            entityGetId = bindMethod(sym, cl, pub, diag, ent, "getId", "()I", false, MT_I_O, false);
            entityGetUuid = bindMethod(sym, cl, pub, diag, ent, "getUUID", "()Ljava/util/UUID;", false, MT_O_O, false);
            entityGetScoreboardName = bindMethod(sym, cl, pub, diag, ent, "getScoreboardName",
                "()Ljava/lang/String;", false, MT_O_O, false);
            entityLevel = bindMethod(sym, cl, pub, diag, ent, "level",
                "()Lnet/minecraft/world/level/Level;", false, MT_O_O, false);
            entityGetX = bindMethod(sym, cl, pub, diag, ent, "getX", "()D", false, MT_D_O, false);
            entityGetY = bindMethod(sym, cl, pub, diag, ent, "getY", "()D", false, MT_D_O, false);
            entityGetZ = bindMethod(sym, cl, pub, diag, ent, "getZ", "()D", false, MT_D_O, false);
            entityGetYRot = bindMethod(sym, cl, pub, diag, ent, "getYRot", "()F", false, MT_F_O, false);
            entityGetXRot = bindMethod(sym, cl, pub, diag, ent, "getXRot", "()F", false, MT_F_O, false);
            entityIsShiftKeyDown = bindMethod(sym, cl, pub, diag, ent, "isShiftKeyDown", "()Z", false, MT_Z_O, false);

            String pl = "net/minecraft/world/entity/player/Player";
            playerGetInventory = bindMethod(sym, cl, pub, diag, pl, "getInventory",
                "()Lnet/minecraft/world/entity/player/Inventory;", false, MT_O_O, false);
            playerContainerMenu = bindGetter(sym, cl, pub, diag, pl, "containerMenu", false, MT_O_O, false);
            playerInventoryMenu = bindGetter(sym, cl, pub, diag, pl, "inventoryMenu", false, MT_O_O, false);
            playerDrop = bindMethod(sym, cl, pub, diag, pl, "drop",
                "(Lnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/entity/item/ItemEntity;",
                false, MT_O_OZ, false);
            spGameModeMethod = bindMethod(sym, cl, pub, diag, "net/minecraft/server/level/ServerPlayer",
                "gameMode", "()Lnet/minecraft/world/level/GameType;", false, MT_O_O, false);
            gameTypeGetId = bindMethod(sym, cl, pub, diag, "net/minecraft/world/level/GameType",
                "getId", "()I", false, MT_I_O, false);

            String inv = "net/minecraft/world/entity/player/Inventory";
            invGetSelectedSlot = bindMethod(sym, cl, pub, diag, inv, "getSelectedSlot", "()I", false, MT_I_O, false);
            invSetSelectedSlot = bindMethod(sym, cl, pub, diag, inv, "setSelectedSlot", "(I)V", false, MT_V_OI, false);
            invGetContainerSize = bindMethod(sym, cl, pub, diag, inv, "getContainerSize", "()I", false, MT_I_O, false);
            invGetItem = bindMethod(sym, cl, pub, diag, inv, "getItem",
                "(I)Lnet/minecraft/world/item/ItemStack;", false, MT_O_OI, false);
            invSetItem = bindMethod(sym, cl, pub, diag, inv, "setItem",
                "(ILnet/minecraft/world/item/ItemStack;)V", false, MT_V_OIO, false);

            String menu = "net/minecraft/world/inventory/AbstractContainerMenu";
            menuGetCarried = bindMethod(sym, cl, pub, diag, menu, "getCarried",
                "()Lnet/minecraft/world/item/ItemStack;", false, MT_O_O, false);
            menuSetCarried = bindMethod(sym, cl, pub, diag, menu, "setCarried",
                "(Lnet/minecraft/world/item/ItemStack;)V", false, MT_V_OO, false);
            menuBroadcastChanges = bindMethod(sym, cl, pub, diag, menu, "broadcastChanges",
                "()V", false, MT_V_O, false);

            String stk = "net/minecraft/world/item/ItemStack";
            itemStackEmpty = readStaticOpt(sym, cl, diag, stk, "EMPTY");
            itemStackCtorItemCount = bindMethod(sym, cl, pub, diag, stk, "<init>",
                "(Lnet/minecraft/world/level/ItemLike;I)V", false, MT_O_OI, false);
            itemStackIsEmpty = bindMethod(sym, cl, pub, diag, stk, "isEmpty", "()Z", false, MT_Z_O, false);
            itemStackGetItem = bindMethod(sym, cl, pub, diag, stk, "getItem",
                "()Lnet/minecraft/world/item/Item;", false, MT_O_O, false);
            itemStackGetCount = bindMethod(sym, cl, pub, diag, stk, "getCount", "()I", false, MT_I_O, false);
            itemStackGetComponentsPatch = bindMethod(sym, cl, pub, diag, stk, "getComponentsPatch",
                "()Lnet/minecraft/core/component/DataComponentPatch;", false, MT_O_O, false);
            itemInstanceGetMaxStack = bindMethod(sym, cl, pub, diag, "net/minecraft/world/item/ItemInstance",
                "getMaxStackSize", "()I", false, MT_I_O, false);
            itemGetDefaultMaxStack = bindMethod(sym, cl, pub, diag, "net/minecraft/world/item/Item",
                "getDefaultMaxStackSize", "()I", false, MT_I_O, false);
            String dcp = "net/minecraft/core/component/DataComponentPatch";
            dataComponentPatchEmpty = readStaticOpt(sym, cl, diag, dcp, "EMPTY");
            dataComponentPatchIsEmpty = bindMethod(sym, cl, pub, diag, dcp, "isEmpty", "()Z", false, MT_Z_O, false);

            String spgm = Mc26PatchPlan.CLS_SERVER_PLAYER_GAME_MODE;
            spgmLevel = bindGetter(sym, cl, spgmPriv, diag, spgm, "level", false, MT_O_O, false);
            spgmPlayer = bindGetter(sym, cl, spgmPriv, diag, spgm, "player", false, MT_O_O, false);
            spgmUseItemOn = bindMethod(sym, cl, pub, diag, spgm, "useItemOn",
                Mc26PatchPlan.DESC_USE_ITEM_ON, false, MT_O_OOOOOO, false);
            String ir = "net/minecraft/world/InteractionResult";
            resConsume = readStaticOpt(sym, cl, diag, ir, "CONSUME");
            resFail = readStaticOpt(sym, cl, diag, ir, "FAIL");
            String bhr = "net/minecraft/world/phys/BlockHitResult";
            bhrGetBlockPos = bindMethod(sym, cl, pub, diag, bhr, "getBlockPos",
                "()Lnet/minecraft/core/BlockPos;", false, MT_O_O, false);
            bhrGetDirection = bindMethod(sym, cl, pub, diag, bhr, "getDirection",
                "()Lnet/minecraft/core/Direction;", false, MT_O_O, false);
            dirGet3DDataValue = bindMethod(sym, cl, pub, diag, "net/minecraft/core/Direction",
                "get3DDataValue", "()I", false, MT_I_O, false);

            sgplPlayer = bindGetter(sym, cl, pub, diag, Mc26PatchPlan.CLS_SERVER_GAME_PACKET_LISTENER,
                "player", false, MT_O_O, false);
            pktCustomPayload = bindMethod(sym, cl, pub, diag,
                "net/minecraft/network/protocol/common/ServerboundCustomPayloadPacket", "payload",
                "()Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload;", false, MT_O_O, false);
            customPayloadType = bindMethod(sym, cl, pub, diag,
                "net/minecraft/network/protocol/common/custom/CustomPacketPayload", "type",
                "()Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload$Type;", false, MT_O_O, false);
            customPayloadTypeId = bindMethod(sym, cl, pub, diag,
                "net/minecraft/network/protocol/common/custom/CustomPacketPayload$Type", "id",
                "()Lnet/minecraft/resources/Identifier;", false, MT_O_O, false);

            coreBound = (serverGetPlayerList != null || levelSetBlock3 != null || blockPosAsLong != null);
        }
    }
}