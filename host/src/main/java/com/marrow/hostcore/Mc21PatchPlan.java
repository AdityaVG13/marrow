package com.marrow.hostcore;

import com.marrow.hostcore.ClassFilePatcherV2.Arg;
import com.marrow.hostcore.ClassFilePatcherV2.InjectField;
import com.marrow.hostcore.ClassFilePatcherV2.MethodHook;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Pure Java 8 Minecraft 1.21.1 bytecode hook plan resolved strictly through a
 * {@link SymbolTable} ({@code MVMAP} v1) into {@link ClassFilePatcherV2} hooks.
 *
 * <p>Zero obfuscated class, field, or method identifiers appear in this class.
 * Every target (including {@code PlayerList} and
 * {@code ServerCommonPacketListenerImpl}, fixing {@code HJ-02} where legacy
 * matching checked only unobfuscated 26.1.2 names) is looked up via
 * {@link SymbolTable}. Missing required entries are recorded cleanly in
 * {@link #unresolvedRequired()} and reported to {@link HostDiagRing} rather
 * than falling back to hardcoded guesses.
 */
public final class Mc21PatchPlan {
    /** Numeric version code for Minecraft 1.21.1 ({@code 12101}). */
    public static final int MC_VERSION = HostAbi.MC_1_21_1;

    /** Bootstrap bridge facade internal JVM class name. */
    public static final String BRIDGE_CLASS = "com/marrow/bridge/MarrowBridge";

    /** Bootstrap Vessel AOT runtime facade internal JVM class name. */
    public static final String VESSEL_RUNTIME_CLASS = "com/marrow/bridge/VesselRuntime";

    /** LWJGL 3 GLFW entry-point internal JVM class name. */
    public static final String GLFW_CLASS = "org/lwjgl/glfw/GLFW";

    /** GLFW window hint constant {@code GLFW_VISIBLE} ({@code 0x00020004}). */
    public static final int GLFW_VISIBLE = 0x00020004;

    // Canonical Mojang internal JVM class names.
    public static final String MOJANG_MINECRAFT = "net/minecraft/client/Minecraft";
    public static final String MOJANG_GAME_CONFIG = "net/minecraft/client/main/GameConfig";
    public static final String MOJANG_LEVEL_RENDERER = "net/minecraft/client/renderer/LevelRenderer";
    public static final String MOJANG_GAME_RENDERER = "net/minecraft/client/renderer/GameRenderer";
    public static final String MOJANG_LIGHT_TEXTURE = "net/minecraft/client/renderer/LightTexture";
    public static final String MOJANG_RENDER_TYPE = "net/minecraft/client/renderer/RenderType";
    public static final String MOJANG_POSE_STACK = "com/mojang/blaze3d/vertex/PoseStack";
    public static final String MOJANG_RENDER_TARGET = "com/mojang/blaze3d/pipeline/RenderTarget";
    public static final String MOJANG_WINDOW = "com/mojang/blaze3d/platform/Window";
    public static final String MOJANG_WINDOW_EVENT_HANDLER = "com/mojang/blaze3d/platform/WindowEventHandler";
    public static final String MOJANG_SCREEN_MANAGER = "com/mojang/blaze3d/platform/ScreenManager";
    public static final String MOJANG_DISPLAY_DATA = "com/mojang/blaze3d/platform/DisplayData";
    public static final String MOJANG_CAMERA = "net/minecraft/client/Camera";
    public static final String MOJANG_DELTA_TRACKER = "net/minecraft/client/DeltaTracker";
    public static final String MOJANG_GUI = "net/minecraft/client/gui/Gui";
    public static final String MOJANG_GUI_GRAPHICS = "net/minecraft/client/gui/GuiGraphics";
    public static final String MOJANG_SCREEN = "net/minecraft/client/gui/screens/Screen";
    public static final String MOJANG_KEYBOARD_HANDLER = "net/minecraft/client/KeyboardHandler";
    public static final String MOJANG_MOUSE_HANDLER = "net/minecraft/client/MouseHandler";
    public static final String MOJANG_FOG_RENDERER = "net/minecraft/client/renderer/FogRenderer";
    public static final String MOJANG_CLIENT_LEVEL = "net/minecraft/client/multiplayer/ClientLevel";
    public static final String MOJANG_MINECRAFT_SERVER = "net/minecraft/server/MinecraftServer";
    public static final String MOJANG_SERVER_LEVEL = "net/minecraft/server/level/ServerLevel";
    public static final String MOJANG_SERVER_PLAYER = "net/minecraft/server/level/ServerPlayer";
    public static final String MOJANG_SERVER_PLAYER_GAME_MODE = "net/minecraft/server/level/ServerPlayerGameMode";
    public static final String MOJANG_PLAYER_LIST = "net/minecraft/server/players/PlayerList";
    public static final String MOJANG_CONNECTION = "net/minecraft/network/Connection";
    public static final String MOJANG_COMMON_LISTENER_COOKIE = "net/minecraft/server/network/CommonListenerCookie";
    public static final String MOJANG_SERVER_COMMON_PACKET_LISTENER =
        "net/minecraft/server/network/ServerCommonPacketListenerImpl";
    public static final String MOJANG_SERVER_GAME_PACKET_LISTENER =
        "net/minecraft/server/network/ServerGamePacketListenerImpl";
    public static final String MOJANG_CUSTOM_PAYLOAD_PACKET =
        "net/minecraft/network/protocol/common/ServerboundCustomPayloadPacket";
    public static final String MOJANG_LEVEL = "net/minecraft/world/level/Level";
    public static final String MOJANG_LEVEL_CHUNK = "net/minecraft/world/level/chunk/LevelChunk";
    public static final String MOJANG_CHUNK_POS = "net/minecraft/world/level/ChunkPos";
    public static final String MOJANG_BLOCK_POS = "net/minecraft/core/BlockPos";
    public static final String MOJANG_ITEM_STACK = "net/minecraft/world/item/ItemStack";
    public static final String MOJANG_INTERACTION_HAND = "net/minecraft/world/InteractionHand";
    public static final String MOJANG_INTERACTION_RESULT = "net/minecraft/world/InteractionResult";
    public static final String MOJANG_BLOCK_HIT_RESULT = "net/minecraft/world/phys/BlockHitResult";
    public static final String MOJANG_BLOCK_ITEM = "net/minecraft/world/item/BlockItem";
    public static final String MOJANG_BLOCK_PLACE_CONTEXT = "net/minecraft/world/item/context/BlockPlaceContext";
    public static final String MOJANG_COMMANDS = "net/minecraft/commands/Commands";
    public static final String MOJANG_BUILT_IN_REGISTRIES = "net/minecraft/core/registries/BuiltInRegistries";
    public static final String MOJANG_MODEL_MANAGER = "net/minecraft/client/resources/model/ModelManager";
    public static final String MOJANG_MODEL_MANAGER_RELOAD_STATE =
        "net/minecraft/client/resources/model/ModelManager$ReloadState";
    public static final String MOJANG_PROFILER_FILLER = "net/minecraft/util/profiling/ProfilerFiller";
    public static final String MOJANG_DATA_FIXERS = "net/minecraft/util/datafix/DataFixers";
    public static final String MOJANG_STATE_HOLDER = "net/minecraft/world/level/block/state/StateHolder";
    public static final String MOJANG_PACK_REPOSITORY = "net/minecraft/server/packs/repository/PackRepository";
    public static final String MOJANG_REPOSITORY_SOURCE = "net/minecraft/server/packs/repository/RepositorySource";
    public static final String MOJANG_PREPARATION_BARRIER =
        "net/minecraft/server/packs/resources/PreparableReloadListener$PreparationBarrier";
    public static final String MOJANG_RESOURCE_MANAGER =
        "net/minecraft/server/packs/resources/ResourceManager";
    public static final String MOJANG_GL_STATE_MANAGER = "com/mojang/blaze3d/platform/GlStateManager";
    public static final String MOJANG_RENDER_SYSTEM = "com/mojang/blaze3d/systems/RenderSystem";
    public static final String MOJANG_DEFAULT_TOOLTIP_POSITIONER =
        "net/minecraft/client/gui/screens/inventory/tooltip/DefaultTooltipPositioner";
    public static final String MOJANG_MENU_TOOLTIP_POSITIONER =
        "net/minecraft/client/gui/screens/inventory/tooltip/MenuTooltipPositioner";

    private static final String DESC_POSITION_TOOLTIP = "(IIIIII)Lorg/joml/Vector2ic;";
    private static final String DESC_DRAW_ELEMENTS = "(IIIJ)V";

    private static final String DESC_MINECRAFT_INIT = "(L" + MOJANG_GAME_CONFIG + ";)V";
    private static final String DESC_RENDER_LEVEL =
        "(L" + MOJANG_DELTA_TRACKER + ";ZL" + MOJANG_CAMERA + ";L" + MOJANG_GAME_RENDERER
            + ";L" + MOJANG_LIGHT_TEXTURE + ";Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V";
    private static final String DESC_RENDER_SECTION_LAYER =
        "(L" + MOJANG_RENDER_TYPE + ";DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V";
    private static final String DESC_RENDER_SKY =
        "(Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;FL" + MOJANG_CAMERA + ";ZLjava/lang/Runnable;)V";
    private static final String DESC_RENDER_CLOUDS =
        "(L" + MOJANG_POSE_STACK + ";Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;FDDD)V";
    private static final String DESC_GUI_RENDER =
        "(L" + MOJANG_GUI_GRAPHICS + ";L" + MOJANG_DELTA_TRACKER + ";)V";
    private static final String DESC_SCREEN_RENDER = "(L" + MOJANG_GUI_GRAPHICS + ";IIF)V";
    private static final String DESC_WINDOW_INIT =
        "(L" + MOJANG_WINDOW_EVENT_HANDLER + ";L" + MOJANG_SCREEN_MANAGER
            + ";L" + MOJANG_DISPLAY_DATA + ";Ljava/lang/String;Ljava/lang/String;)V";
    private static final String DESC_TICK_SERVER = "(Ljava/util/function/BooleanSupplier;)V";
    private static final String DESC_LEVEL_CHUNK = "(L" + MOJANG_LEVEL_CHUNK + ";)V";
    private static final String DESC_CHUNK_POS = "(L" + MOJANG_CHUNK_POS + ";)V";
    private static final String DESC_PLACE_NEW_PLAYER =
        "(L" + MOJANG_CONNECTION + ";L" + MOJANG_SERVER_PLAYER + ";L" + MOJANG_COMMON_LISTENER_COOKIE + ";)V";
    private static final String DESC_REMOVE_PLAYER = "(L" + MOJANG_SERVER_PLAYER + ";)V";
    private static final String DESC_HANDLE_CUSTOM_PAYLOAD = "(L" + MOJANG_CUSTOM_PAYLOAD_PACKET + ";)V";
    private static final String DESC_DESTROY_BLOCK = "(L" + MOJANG_BLOCK_POS + ";)Z";
    private static final String DESC_USE_ITEM_ON =
        "(L" + MOJANG_SERVER_PLAYER + ";L" + MOJANG_LEVEL + ";L" + MOJANG_ITEM_STACK
            + ";L" + MOJANG_INTERACTION_HAND + ";L" + MOJANG_BLOCK_HIT_RESULT
            + ";)L" + MOJANG_INTERACTION_RESULT + ";";
    private static final String DESC_BLOCK_ITEM_PLACE =
        "(L" + MOJANG_BLOCK_PLACE_CONTEXT + ";)L" + MOJANG_INTERACTION_RESULT + ";";
    private static final String DESC_PERFORM_COMMAND =
        "(Lcom/mojang/brigadier/ParseResults;Ljava/lang/String;)V";
    private static final String DESC_MODEL_RELOAD =
        "(L" + MOJANG_PREPARATION_BARRIER + ";L" + MOJANG_RESOURCE_MANAGER
            + ";L" + MOJANG_PROFILER_FILLER + ";L" + MOJANG_PROFILER_FILLER
            + ";Ljava/util/concurrent/Executor;Ljava/util/concurrent/Executor;)"
            + "Ljava/util/concurrent/CompletableFuture;";
    private static final String DESC_MODEL_APPLY =
        "(L" + MOJANG_MODEL_MANAGER_RELOAD_STATE + ";L" + MOJANG_PROFILER_FILLER + ";)V";
    private static final String DESC_FOG_SETUP_COLOR =
        "(L" + MOJANG_CAMERA + ";FL" + MOJANG_CLIENT_LEVEL + ";IF)V";
    private static final String DESC_PACK_REPOSITORY_INIT =
        "([L" + MOJANG_REPOSITORY_SOURCE + ";)V";

    private static final String[] UNOBFUSCATED_PREFIXES = {
        "java/",
        "javax/",
        "jdk/",
        "sun/",
        "org/joml/",
        "org/lwjgl/",
        "org/slf4j/",
        "org/apache/",
        "com/mojang/brigadier/",
        "com/mojang/datafixers/",
        "com/mojang/authlib/",
        "com/mojang/serialization/",
        "com/google/",
        "it/unimi/",
        "io/netty/",
        "com/marrow/"
    };

    private static final Arg MC_VER_ARG = Arg.intConst(MC_VERSION);

    private static final int HOOK_BIT_WORLD_LOAD = 25;
    private static final int HOOK_BIT_WORLD_SAVE = 26;

    /** A single resolved bytecode hook together with both Mojang and runtime identifiers. */
    public static final class ResolvedHook {
        private final String mojangOwner;
        private final String mojangMember;
        private final String mojangDesc;
        private final String runtimeOwner;
        private final String runtimeMember;
        private final String runtimeDesc;
        private final boolean required;
        private final boolean clientOnly;
        private final MethodHook hook;

        ResolvedHook(
            String mojangOwner,
            String mojangMember,
            String mojangDesc,
            String runtimeOwner,
            String runtimeMember,
            String runtimeDesc,
            boolean required,
            boolean clientOnly,
            MethodHook hook
        ) {
            this.mojangOwner = mojangOwner;
            this.mojangMember = mojangMember;
            this.mojangDesc = mojangDesc;
            this.runtimeOwner = runtimeOwner;
            this.runtimeMember = runtimeMember;
            this.runtimeDesc = runtimeDesc;
            this.required = required;
            this.clientOnly = clientOnly;
            this.hook = hook;
        }

        public String mojangOwner() { return mojangOwner; }
        public String mojangMember() { return mojangMember; }
        public String mojangDesc() { return mojangDesc; }
        public String runtimeOwner() { return runtimeOwner; }
        public String runtimeMember() { return runtimeMember; }
        public String runtimeDesc() { return runtimeDesc; }
        public boolean isRequired() { return required; }
        public boolean isClientOnly() { return clientOnly; }
        public MethodHook hook() { return hook; }

        @Override
        public String toString() {
            return mojangOwner + "." + mojangMember + " -> "
                + runtimeOwner + "." + runtimeMember + runtimeDesc
                + " [" + hook.point + " -> " + hook.targetOwner + "." + hook.targetName + "]";
        }
    }

    /** A hook that could not be resolved from the active {@link SymbolTable}. */
    public static final class UnresolvedHook {
        private final String mojangOwner;
        private final String mojangMember;
        private final String mojangDesc;
        private final boolean required;
        private final boolean clientOnly;
        private final String reason;

        UnresolvedHook(
            String mojangOwner,
            String mojangMember,
            String mojangDesc,
            boolean required,
            boolean clientOnly,
            String reason
        ) {
            this.mojangOwner = mojangOwner;
            this.mojangMember = mojangMember;
            this.mojangDesc = mojangDesc;
            this.required = required;
            this.clientOnly = clientOnly;
            this.reason = reason;
        }

        public String mojangOwner() { return mojangOwner; }
        public String mojangMember() { return mojangMember; }
        public String mojangDesc() { return mojangDesc; }
        public boolean isRequired() { return required; }
        public boolean isClientOnly() { return clientOnly; }
        public String reason() { return reason; }

        @Override
        public String toString() {
            return (required ? "[REQUIRED] " : "[OPTIONAL] ")
                + mojangOwner + "." + mojangMember + mojangDesc + ": " + reason;
        }
    }

    /** All resolved hooks and optional injected fields targeting one runtime class. */
    public static final class ClassPlan {
        private final String mojangOwner;
        private final String runtimeOwner;
        private final List<ResolvedHook> hooks;
        private final List<MethodHook> methodHooks;
        private final List<InjectField> injectedFields;

        ClassPlan(
            String mojangOwner,
            String runtimeOwner,
            List<ResolvedHook> hooks,
            List<InjectField> injectedFields
        ) {
            this.mojangOwner = mojangOwner;
            this.runtimeOwner = runtimeOwner;
            this.hooks = Collections.unmodifiableList(new ArrayList<ResolvedHook>(hooks));
            List<MethodHook> raw = new ArrayList<MethodHook>(hooks.size());
            for (int i = 0; i < hooks.size(); i++) {
                raw.add(hooks.get(i).hook());
            }
            this.methodHooks = Collections.unmodifiableList(raw);
            this.injectedFields = injectedFields == null || injectedFields.isEmpty()
                ? Collections.<InjectField>emptyList()
                : Collections.unmodifiableList(new ArrayList<InjectField>(injectedFields));
        }

        public String mojangOwner() { return mojangOwner; }
        public String runtimeOwner() { return runtimeOwner; }
        public List<ResolvedHook> hooks() { return hooks; }
        public List<MethodHook> methodHooks() { return methodHooks; }
        public List<InjectField> injectedFields() { return injectedFields; }

        /** Applies all hooks and injected fields to {@code classBytes}, returning {@code null} if unchanged. */
        public byte[] patch(byte[] classBytes) {
            if (classBytes == null) {
                return null;
            }
            if (MOJANG_PACK_REPOSITORY.equals(mojangOwner)) {
                String initDesc = null;
                List<MethodHook> otherHooks = null;
                for (int i = 0; i < hooks.size(); i++) {
                    ResolvedHook rh = hooks.get(i);
                    if ("<init>".equals(rh.mojangMember()) && DESC_PACK_REPOSITORY_INIT.equals(rh.mojangDesc())) {
                        initDesc = rh.runtimeDesc();
                    } else {
                        if (otherHooks == null) {
                            otherHooks = new ArrayList<MethodHook>();
                        }
                        otherHooks.add(rh.hook());
                    }
                }
                byte[] cur = classBytes;
                boolean changed = false;
                if (initDesc != null) {
                    byte[] wrapped = patchPackRepositoryInit(cur, initDesc, MC_VERSION);
                    if (wrapped != null) {
                        cur = wrapped;
                        changed = true;
                    }
                }
                if ((otherHooks != null && !otherHooks.isEmpty()) || !injectedFields.isEmpty()) {
                    byte[] patched = ClassFilePatcherV2.patch(
                        cur, otherHooks != null ? otherHooks : Collections.<MethodHook>emptyList(), injectedFields);
                    if (patched != null) {
                        cur = patched;
                        changed = true;
                    }
                }
                return changed ? cur : null;
            }
            byte[] patched = ClassFilePatcherV2.patch(classBytes, methodHooks, injectedFields);
            if (MOJANG_GL_STATE_MANAGER.equals(mojangOwner)) {
                String drawRuntimeName = null;
                boolean hasDrawHead = false;
                boolean hasDrawTail = false;
                for (int i = 0; i < hooks.size(); i++) {
                    ResolvedHook rh = hooks.get(i);
                    if ("_drawElements".equals(rh.mojangMember()) && DESC_DRAW_ELEMENTS.equals(rh.mojangDesc())) {
                        drawRuntimeName = rh.runtimeMember();
                        if ("onBeforeDraw".equals(rh.hook().targetName)) {
                            hasDrawHead = true;
                        } else if ("onAfterDraw".equals(rh.hook().targetName)) {
                            hasDrawTail = true;
                        }
                    }
                }
                if (hasDrawHead && hasDrawTail && drawRuntimeName != null) {
                    byte[] wrapped = patchDrawElementsFinally(
                        patched != null ? patched : classBytes, drawRuntimeName);
                    if (wrapped != null) {
                        return wrapped;
                    }
                }
            }
            return patched;
        }

        @Override
        public String toString() {
            return mojangOwner + " (" + runtimeOwner + "): " + hooks.size() + " hooks, "
                + injectedFields.size() + " fields";
        }
    }

    /** Resolved {@link ClassFileTransformer} backed by this plan and an optional {@link TransformCache}. */
    public static final class PlanTransformer implements ClassFileTransformer {
        private final Mc21PatchPlan plan;
        private final TransformCache cache;
        private final HostDiagRing diag;
        private final AtomicLong transformedCount = new AtomicLong();
        private final AtomicLong skippedCount = new AtomicLong();
        private final AtomicLong errorCount = new AtomicLong();

        PlanTransformer(Mc21PatchPlan plan, TransformCache cache, HostDiagRing diag) {
            this.plan = plan;
            this.cache = cache;
            this.diag = diag;
        }

        public long transformedCount() { return transformedCount.get(); }
        public long skippedCount() { return skippedCount.get(); }
        public long errorCount() { return errorCount.get(); }

        /** Returns the stage- and mode-scoped {@link TransformCache} key for {@code className}. */
        public String cacheKey(String className) {
            return "mc21|h=" + (plan.headless ? '1' : '0')
                + "|s=" + (plan.dedicatedServer ? '1' : '0')
                + '|' + className;
        }

        @Override
        public byte[] transform(
            ClassLoader loader,
            String className,
            Class<?> classBeingRedefined,
            ProtectionDomain protectionDomain,
            byte[] classfileBuffer
        ) {
            if (className == null || classfileBuffer == null || HostCoreAgent.isExcludedClass(className)) {
                return null;
            }
            ClassPlan cp = plan.byRuntime.get(className);
            if (cp == null) {
                return null;
            }
            try {
                String key = cache != null ? cacheKey(className) : null;
                if (cache != null) {
                    byte[] cached = cache.get(key, classfileBuffer);
                    if (cached != null) {
                        transformedCount.incrementAndGet();
                        return cached;
                    }
                }
                byte[] patched = cp.patch(classfileBuffer);
                if (patched == null) {
                    skippedCount.incrementAndGet();
                    return null;
                }
                if (cache != null) {
                    cache.put(key, classfileBuffer, patched);
                }
                transformedCount.incrementAndGet();
                return patched;
            } catch (Throwable t) {
                errorCount.incrementAndGet();
                if (diag != null) {
                    diag.error("MC21_TRANSFORM_ERROR", "Failed patching " + className + " (" + cp.mojangOwner() + "): " + t);
                }
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                return null;
            }
        }
    }

    private final boolean headless;
    private final boolean dedicatedServer;
    private final Map<String, ClassPlan> byRuntime;
    private final Map<String, ClassPlan> byMojang;
    private final List<ClassPlan> classPlans;
    private final List<UnresolvedHook> unresolvedRequired;
    private final List<UnresolvedHook> unresolvedOptional;
    private final int totalHooks;

    private Mc21PatchPlan(
        boolean headless,
        boolean dedicatedServer,
        Map<String, ClassPlan> byRuntime,
        Map<String, ClassPlan> byMojang,
        List<UnresolvedHook> unresolvedRequired,
        List<UnresolvedHook> unresolvedOptional,
        int totalHooks
    ) {
        this.headless = headless;
        this.dedicatedServer = dedicatedServer;
        this.byRuntime = Collections.unmodifiableMap(byRuntime);
        this.byMojang = Collections.unmodifiableMap(byMojang);
        this.classPlans = Collections.unmodifiableList(new ArrayList<ClassPlan>(byRuntime.values()));
        this.unresolvedRequired = Collections.unmodifiableList(unresolvedRequired);
        this.unresolvedOptional = Collections.unmodifiableList(unresolvedOptional);
        this.totalHooks = totalHooks;
    }

    /** Resolves the full client+server 1.21.1 hook plan from {@code symbols}. */
    public static Mc21PatchPlan resolve(SymbolTable symbols, boolean headless) {
        return resolve(symbols, headless, false, null);
    }

    /**
     * Resolves the 1.21.1 hook plan from {@code symbols}.
     *
     * @param symbols         parsed {@code MVMAP} v1 table for Minecraft 1.21.1
     * @param headless        when {@code true}, injects {@code GLFW_VISIBLE = 0} before {@code glfwCreateWindow}
     * @param dedicatedServer when {@code true}, skips all client-only hooks
     * @param diag            optional diagnostic ring receiving unresolved-entry records
     */
    public static Mc21PatchPlan resolve(
        SymbolTable symbols,
        boolean headless,
        boolean dedicatedServer,
        HostDiagRing diag
    ) {
        Objects.requireNonNull(symbols, "symbols");
        if (symbols.mcCode() != MC_VERSION && diag != null) {
            diag.warn(
                "MC21_MVMAP_VERSION",
                "Expected MVMAP mc_code=" + MC_VERSION + " for 1.21.1 plan, got "
                    + Integer.toUnsignedString(symbols.mcCode())
            );
        }

        Builder b = new Builder(symbols, dedicatedServer, diag);
        if (!dedicatedServer) {
            SymbolTable.Entry rtFboField = symbols.findField(MOJANG_RENDER_TARGET, "frameBufferId");
            if (rtFboField != null && rtFboField.name() != null && !rtFboField.name().isEmpty()) {
                ShaderGbufferBridge.registerRenderTargetFboField(rtFboField.name());
            }
        }

        // 1. Minecraft lifecycle & frame loop.
        b.tail(true, true, MOJANG_MINECRAFT, "<init>", DESC_MINECRAFT_INIT,
            BRIDGE_CLASS, "onInit", "(Ljava/lang/Object;I)V", Arg.ALOAD_0, MC_VER_ARG);
        b.tail(true, true, MOJANG_MINECRAFT, "tick", "()V",
            BRIDGE_CLASS, "onTick", "(Ljava/lang/Object;I)V", Arg.ALOAD_0, MC_VER_ARG);
        b.head(true, true, MOJANG_MINECRAFT, "close", "()V",
            BRIDGE_CLASS, "onShutdown", "(Ljava/lang/Object;)V", Arg.ALOAD_0);
        b.head(true, true, MOJANG_MINECRAFT, "runTick", "(Z)V",
            BRIDGE_CLASS, "onFrameBegin", "(Ljava/lang/Object;)V", Arg.ALOAD_0);
        b.beforeInvokeMapped(true, true, MOJANG_MINECRAFT, "runTick", "(Z)V",
            MOJANG_WINDOW, "updateDisplay", "()V",
            BRIDGE_CLASS, "onHud", "(Ljava/lang/Object;FI)V", Arg.ALOAD_0, Arg.FCONST_0, MC_VER_ARG);
        b.tail(true, true, MOJANG_MINECRAFT, "runTick", "(Z)V",
            BRIDGE_CLASS, "onFrameEnd", "(Ljava/lang/Object;)V", Arg.ALOAD_0);

        // 2. LevelRenderer: renderLevel, renderSectionLayer (HEAD_VETO), setSectionDirty.
        // Start G-buffer FBO redirection immediately after vanilla's initial fog-color clear
        // (RenderSystem.clear) so untouched auxiliary attachments keep their zero clear,
        // releasing strictly before onWorldPost.
        b.afterInvokeRaw(false, true, MOJANG_LEVEL_RENDERER, "renderLevel", DESC_RENDER_LEVEL,
            MOJANG_RENDER_SYSTEM, "clear", "(IZ)V",
            BRIDGE_CLASS, "onRenderLevelBegin", "()V");
        b.tail(true, true, MOJANG_LEVEL_RENDERER, "renderLevel", DESC_RENDER_LEVEL,
            BRIDGE_CLASS, "onWorldRenderInstanced", "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)V",
            Arg.ALOAD_0, Arg.aload(6), Arg.aload(7), MC_VER_ARG);
        b.tail(false, true, MOJANG_LEVEL_RENDERER, "renderLevel", DESC_RENDER_LEVEL,
            BRIDGE_CLASS, "onRenderLevelEnd", "()V");
        b.tail(true, true, MOJANG_LEVEL_RENDERER, "renderLevel", DESC_RENDER_LEVEL,
            BRIDGE_CLASS, "onWorldPost", "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)V",
            Arg.ALOAD_0, Arg.aload(6), Arg.aload(7), MC_VER_ARG);
        b.headVeto(false, true, MOJANG_LEVEL_RENDERER, "renderSectionLayer", DESC_RENDER_SECTION_LAYER,
            BRIDGE_CLASS, "onTerrainDraw",
            "(Ljava/lang/Object;Ljava/lang/Object;DDDLjava/lang/Object;Ljava/lang/Object;I)Z",
            Arg.ALOAD_0, Arg.ALOAD_1, Arg.dload(2), Arg.dload(4), Arg.dload(6),
            Arg.aload(8), Arg.aload(9), MC_VER_ARG);
        // Optional G-buffer stage hooks (ordered after HEAD_VETO so vetoed draws never enter a stage).
        b.head(false, true, MOJANG_LEVEL_RENDERER, "renderSectionLayer", DESC_RENDER_SECTION_LAYER,
            BRIDGE_CLASS, "onGbufferRenderType", "(Ljava/lang/Object;Z)V",
            Arg.ALOAD_1, Arg.intConst(1));
        b.tail(false, true, MOJANG_LEVEL_RENDERER, "renderSectionLayer", DESC_RENDER_SECTION_LAYER,
            BRIDGE_CLASS, "onGbufferRenderType", "(Ljava/lang/Object;Z)V",
            Arg.ALOAD_1, Arg.intConst(0));
        b.head(false, true, MOJANG_LEVEL_RENDERER, "renderSky", DESC_RENDER_SKY,
            BRIDGE_CLASS, "onGbufferPhase", "(IZ)V",
            Arg.intConst(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC), Arg.intConst(1));
        b.tail(false, true, MOJANG_LEVEL_RENDERER, "renderSky", DESC_RENDER_SKY,
            BRIDGE_CLASS, "onGbufferPhase", "(IZ)V",
            Arg.intConst(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC), Arg.intConst(0));
        // Vanilla cloud veto ordered strictly before renderClouds gbuffer HEAD so skipped clouds never enter a stage.
        b.headVeto(false, true, MOJANG_LEVEL_RENDERER, "renderClouds", DESC_RENDER_CLOUDS,
            BRIDGE_CLASS, "shouldSkipVanillaClouds", "()Z");
        b.head(false, true, MOJANG_LEVEL_RENDERER, "renderClouds", DESC_RENDER_CLOUDS,
            BRIDGE_CLASS, "onGbufferPhase", "(IZ)V",
            Arg.intConst(ShaderGbufferBridge.STAGE_GBUFFERS_CLOUDS), Arg.intConst(1));
        b.tail(false, true, MOJANG_LEVEL_RENDERER, "renderClouds", DESC_RENDER_CLOUDS,
            BRIDGE_CLASS, "onGbufferPhase", "(IZ)V",
            Arg.intConst(ShaderGbufferBridge.STAGE_GBUFFERS_CLOUDS), Arg.intConst(0));
        b.tail(true, true, MOJANG_LEVEL_RENDERER, "setSectionDirty", "(III)V",
            BRIDGE_CLASS, "onSectionDirty", "(Ljava/lang/Object;IIII)V",
            Arg.ALOAD_0, Arg.ILOAD_1, Arg.ILOAD_2, Arg.ILOAD_3, MC_VER_ARG);

        // 3. GameRenderer & RenderTarget resize.
        b.tail(true, true, MOJANG_GAME_RENDERER, "resize", "(II)V",
            BRIDGE_CLASS, "onResize", "(Ljava/lang/Object;II)V", Arg.ALOAD_0, Arg.ILOAD_1, Arg.ILOAD_2);
        b.tail(true, true, MOJANG_RENDER_TARGET, "resize", "(IIZ)V",
            BRIDGE_CLASS, "onResize", "(Ljava/lang/Object;II)V", Arg.ALOAD_0, Arg.ILOAD_1, Arg.ILOAD_2);

        // 4. Gui & Screen.
        b.tail(true, true, MOJANG_GUI, "render", DESC_GUI_RENDER,
            BRIDGE_CLASS, "onGuiRender", "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)V",
            Arg.ALOAD_0, Arg.ALOAD_1, Arg.ALOAD_2, MC_VER_ARG);
        b.tail(true, true, MOJANG_SCREEN, "renderWithTooltip", DESC_SCREEN_RENDER,
            BRIDGE_CLASS, "onScreenOverlay", "(Ljava/lang/Object;Ljava/lang/Object;IIFI)V",
            Arg.ALOAD_0, Arg.ALOAD_1, Arg.ILOAD_2, Arg.ILOAD_3, Arg.fload(4), MC_VER_ARG);
        // Clamp tooltip screenWidth so vanilla tooltips flip left past right-anchored overlays (optional for older MVMAPs).
        b.headFilterIntArg0(false, true, MOJANG_DEFAULT_TOOLTIP_POSITIONER, "positionTooltip",
            DESC_POSITION_TOOLTIP, BRIDGE_CLASS, "clampTooltipScreenWidth", "(I)I");
        b.headFilterIntArg0(false, true, MOJANG_MENU_TOOLTIP_POSITIONER, "positionTooltip",
            DESC_POSITION_TOOLTIP, BRIDGE_CLASS, "clampTooltipScreenWidth", "(I)I");

        // 5. KeyboardHandler: keyPress & charTyped.
        b.headVeto(true, true, MOJANG_KEYBOARD_HANDLER, "keyPress", "(JIIII)V",
            BRIDGE_CLASS, "onKey", "(JIIII)Z",
            Arg.lload(1), Arg.iload(3), Arg.iload(4), Arg.iload(5), Arg.iload(6));
        b.headVeto(true, true, MOJANG_KEYBOARD_HANDLER, "charTyped", "(JII)V",
            BRIDGE_CLASS, "onChar", "(JII)Z",
            Arg.lload(1), Arg.iload(3), Arg.iload(4));

        // 6. MouseHandler: onMove, onPress, onScroll.
        b.head(true, true, MOJANG_MOUSE_HANDLER, "onMove", "(JDD)V",
            BRIDGE_CLASS, "onMouseMove", "(JDD)V",
            Arg.lload(1), Arg.dload(3), Arg.dload(5));
        b.headVeto(true, true, MOJANG_MOUSE_HANDLER, "onPress", "(JIII)V",
            BRIDGE_CLASS, "onMouseButton", "(JIII)Z",
            Arg.lload(1), Arg.iload(3), Arg.iload(4), Arg.iload(5));
        b.headVeto(true, true, MOJANG_MOUSE_HANDLER, "onScroll", "(JDD)V",
            BRIDGE_CLASS, "onScroll", "(JDD)Z",
            Arg.lload(1), Arg.dload(3), Arg.dload(5));

        // 7. Window: headless GLFW_VISIBLE hint & framebuffer resize callback.
        if (headless) {
            b.beforeInvokeRaw(false, true, MOJANG_WINDOW, "<init>", DESC_WINDOW_INIT,
                GLFW_CLASS, "glfwCreateWindow", "(IILjava/lang/CharSequence;JJ)J",
                GLFW_CLASS, "glfwWindowHint", "(II)V", Arg.intConst(GLFW_VISIBLE), Arg.intConst(0));
        }
        b.tail(false, true, MOJANG_WINDOW, "onFramebufferResize", "(JII)V",
            BRIDGE_CLASS, "onResize", "(Ljava/lang/Object;II)V", Arg.ALOAD_0, Arg.iload(3), Arg.iload(4));

        // 8. FogRenderer (static setupColor; slot 0 is Camera).
        b.tail(true, true, MOJANG_FOG_RENDERER, "setupColor", DESC_FOG_SETUP_COLOR,
            BRIDGE_CLASS, "onFogColor", "(Ljava/lang/Object;)V", Arg.ALOAD_0);

        // 9. MinecraftServer lifecycle.
        b.tail(true, false, MOJANG_MINECRAFT_SERVER, "tickServer", DESC_TICK_SERVER,
            BRIDGE_CLASS, "onServerTick", "(Ljava/lang/Object;)V", Arg.ALOAD_0);
        b.tail(true, false, MOJANG_MINECRAFT_SERVER, "loadLevel", "()V",
            BRIDGE_CLASS, "onWorldEvent", "(ILjava/lang/Object;I)V",
            Arg.intConst(HOOK_BIT_WORLD_LOAD), Arg.ALOAD_0, MC_VER_ARG);
        b.head(true, false, MOJANG_MINECRAFT_SERVER, "saveAllChunks", "(ZZZ)Z",
            BRIDGE_CLASS, "onWorldEvent", "(ILjava/lang/Object;I)V",
            Arg.intConst(HOOK_BIT_WORLD_SAVE), Arg.ALOAD_0, MC_VER_ARG);

        // 10. ServerLevel & ClientLevel chunk events.
        b.tail(true, false, MOJANG_SERVER_LEVEL, "startTickingChunk", DESC_LEVEL_CHUNK,
            BRIDGE_CLASS, "onChunkEvent", "(ILjava/lang/Object;Ljava/lang/Object;I)V",
            Arg.intConst(HostAbi.EV_CHUNK_LOAD), Arg.ALOAD_0, Arg.ALOAD_1, MC_VER_ARG);
        b.head(true, false, MOJANG_SERVER_LEVEL, "unload", DESC_LEVEL_CHUNK,
            BRIDGE_CLASS, "onChunkEvent", "(ILjava/lang/Object;Ljava/lang/Object;I)V",
            Arg.intConst(HostAbi.EV_CHUNK_UNLOAD), Arg.ALOAD_0, Arg.ALOAD_1, MC_VER_ARG);
        b.tail(true, true, MOJANG_CLIENT_LEVEL, "onChunkLoaded", DESC_CHUNK_POS,
            BRIDGE_CLASS, "onChunkEvent", "(ILjava/lang/Object;Ljava/lang/Object;I)V",
            Arg.intConst(HostAbi.EV_CHUNK_LOAD), Arg.ALOAD_0, Arg.ALOAD_1, MC_VER_ARG);
        b.head(true, true, MOJANG_CLIENT_LEVEL, "unload", DESC_LEVEL_CHUNK,
            BRIDGE_CLASS, "onChunkEvent", "(ILjava/lang/Object;Ljava/lang/Object;I)V",
            Arg.intConst(HostAbi.EV_CHUNK_UNLOAD), Arg.ALOAD_0, Arg.ALOAD_1, MC_VER_ARG);

        // 11. PlayerList & ServerCommonPacketListenerImpl (HJ-02 fix: resolved via SymbolTable).
        b.tail(true, false, MOJANG_PLAYER_LIST, "placeNewPlayer", DESC_PLACE_NEW_PLAYER,
            BRIDGE_CLASS, "onPlayerJoin", "(Ljava/lang/Object;)V", Arg.ALOAD_2);
        b.head(true, false, MOJANG_PLAYER_LIST, "remove", DESC_REMOVE_PLAYER,
            BRIDGE_CLASS, "onPlayerLeave", "(Ljava/lang/Object;)V", Arg.ALOAD_1);
        b.head(true, false, MOJANG_SERVER_COMMON_PACKET_LISTENER, "handleCustomPayload", DESC_HANDLE_CUSTOM_PAYLOAD,
            BRIDGE_CLASS, "onNetC2S", "(Ljava/lang/Object;)V", Arg.ALOAD_1);

        // 12. ServerPlayerGameMode, BlockItem, Commands, BuiltInRegistries.
        // destroyBlock returns boolean so HEAD_VETO returns false cleanly on cancel.
        b.headVeto(true, false, MOJANG_SERVER_PLAYER_GAME_MODE, "destroyBlock", DESC_DESTROY_BLOCK,
            BRIDGE_CLASS, "onBlockEvent",
            "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)I",
            Arg.intConst(HostAbi.EV_BLOCK_BREAK), Arg.ALOAD_0, Arg.ALOAD_1,
            Arg.ACONST_NULL, Arg.ACONST_NULL, MC_VER_ARG);
        // useItemOn and BlockItem.place return InteractionResult; use non-vetoing HEAD so null is never returned.
        b.head(true, false, MOJANG_SERVER_PLAYER_GAME_MODE, "useItemOn", DESC_USE_ITEM_ON,
            BRIDGE_CLASS, "onBlockEvent",
            "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)I",
            Arg.intConst(HostAbi.EV_BLOCK_INTERACT), Arg.ALOAD_2, Arg.aload(5),
            Arg.ALOAD_1, Arg.aload(4), MC_VER_ARG);
        b.head(true, false, MOJANG_BLOCK_ITEM, "place", DESC_BLOCK_ITEM_PLACE,
            BRIDGE_CLASS, "onBlockEvent",
            "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)I",
            Arg.intConst(HostAbi.EV_BLOCK_PLACE), Arg.ALOAD_0, Arg.ALOAD_1,
            Arg.ACONST_NULL, Arg.ACONST_NULL, MC_VER_ARG);
        b.head(true, false, MOJANG_COMMANDS, "performCommand", DESC_PERFORM_COMMAND,
            BRIDGE_CLASS, "onCommandExec", "(Ljava/lang/Object;Ljava/lang/String;I)V",
            Arg.ALOAD_1, Arg.ALOAD_2, MC_VER_ARG);
        b.head(true, false, MOJANG_BUILT_IN_REGISTRIES, "freeze", "()V",
            BRIDGE_CLASS, "onRegisterContent", "(I)V", MC_VER_ARG);
        // Wrap PackRepository.<init>(RepositorySource...) so VirtualPackV2 is injected on both client and server.
        b.head(true, false, MOJANG_PACK_REPOSITORY, "<init>", DESC_PACK_REPOSITORY_INIT,
            BRIDGE_CLASS, WRAP_PACK_METHOD, WRAP_PACK_DESC, Arg.ALOAD_1, MC_VER_ARG);

        // 13. Vessel AOT hooks: ModelManager (DataFixers and StateHolder belong strictly in MCPT1 / McptLowerer
        // so vessel.mcpt and vanilla-parity profiles control them without double-patching).
        b.head(false, true, MOJANG_MODEL_MANAGER, "reload", DESC_MODEL_RELOAD,
            BRIDGE_CLASS, "onModelReloadBegin", "()V");
        b.tail(false, true, MOJANG_MODEL_MANAGER, "apply", DESC_MODEL_APPLY,
            VESSEL_RUNTIME_CLASS, "endReload", "()V");

        // 14. Live G-buffer/shadow GL interceptors (verified uncached in 1.21.1 GlStateManager).
        // _drawElements is the sole draw entry point in vanilla 1.21.1; when mapped, program swaps
        // are scoped strictly around each draw so ShaderInstance.apply and Uniform.upload write
        // cleanly to the vanilla program with zero GL_INVALID_OPERATION errors.
        b.headFilterIntArg0(false, true, MOJANG_GL_STATE_MANAGER, "_glUseProgram", "(I)V",
            BRIDGE_CLASS, "onGlUseProgram", "(I)I");
        b.headFilterIntArg1From01(false, true, MOJANG_GL_STATE_MANAGER, "_glBindFramebuffer", "(II)V",
            BRIDGE_CLASS, "onGlBindFramebuffer", "(II)I");
        b.headVeto(false, true, MOJANG_RENDER_TARGET, "_bindWrite", "(Z)V",
            BRIDGE_CLASS, "shouldSuppressBindWrite", "(Ljava/lang/Object;)Z", Arg.ALOAD_0);
        boolean hasDrawHead = b.head(false, true, MOJANG_GL_STATE_MANAGER, "_drawElements", "(IIIJ)V",
            BRIDGE_CLASS, "onBeforeDraw", "()V");
        boolean hasDrawTail = b.tail(false, true, MOJANG_GL_STATE_MANAGER, "_drawElements", "(IIIJ)V",
            BRIDGE_CLASS, "onAfterDraw", "()V");
        if (hasDrawHead && hasDrawTail) {
            b.head(false, true, MOJANG_GL_STATE_MANAGER, "<clinit>", "()V",
                BRIDGE_CLASS, "enableDrawScopedSwap", "()V");
        }
        b.head(false, true, MOJANG_GL_STATE_MANAGER, "_glUniform1i", "(II)V",
            BRIDGE_CLASS, "onGlUniform1i", "(II)V", Arg.ILOAD_0, Arg.ILOAD_1);
        b.head(false, true, MOJANG_GL_STATE_MANAGER, "_glUniform3", "(ILjava/nio/FloatBuffer;)V",
            BRIDGE_CLASS, "onGlUniform3f", "(ILjava/nio/FloatBuffer;)V", Arg.ILOAD_0, Arg.ALOAD_1);
        b.head(false, true, MOJANG_GL_STATE_MANAGER, "_glUniform4", "(ILjava/nio/FloatBuffer;)V",
            BRIDGE_CLASS, "onGlUniform4f", "(ILjava/nio/FloatBuffer;)V", Arg.ILOAD_0, Arg.ALOAD_1);
        b.head(false, true, MOJANG_GL_STATE_MANAGER, "_glUniformMatrix4", "(IZLjava/nio/FloatBuffer;)V",
            BRIDGE_CLASS, "onGlUniformMatrix4fv", "(IZLjava/nio/FloatBuffer;)V",
            Arg.ILOAD_0, Arg.ILOAD_1, Arg.ALOAD_2);

        return b.build(headless);
    }

    public boolean isHeadless() { return headless; }
    public boolean isDedicatedServer() { return dedicatedServer; }
    public List<ClassPlan> classPlans() { return classPlans; }
    public int targetClassCount() { return classPlans.size(); }
    public int totalHooks() { return totalHooks; }
    public List<UnresolvedHook> unresolvedRequired() { return unresolvedRequired; }
    public List<UnresolvedHook> unresolvedOptional() { return unresolvedOptional; }
    public boolean hasMissingRequired() { return !unresolvedRequired.isEmpty(); }

    public boolean targetsClass(String runtimeInternalName) {
        return runtimeInternalName != null && byRuntime.containsKey(runtimeInternalName);
    }

    public ClassPlan classPlanByRuntime(String runtimeInternalName) {
        return runtimeInternalName == null ? null : byRuntime.get(runtimeInternalName);
    }

    public ClassPlan classPlanByMojang(String mojangInternalName) {
        return mojangInternalName == null ? null : byMojang.get(mojangInternalName);
    }

    /** Returns the resolved runtime internal class name for {@code mojangInternalName}, or {@code null}. */
    public String runtimeClassName(String mojangInternalName) {
        ClassPlan cp = classPlanByMojang(mojangInternalName);
        return cp == null ? null : cp.runtimeOwner();
    }

    /** Patches {@code classBytes} for {@code runtimeInternalName}, returning {@code null} if untargeted or unchanged. */
    public byte[] patch(String runtimeInternalName, byte[] classBytes) {
        ClassPlan cp = classPlanByRuntime(runtimeInternalName);
        return cp == null ? null : cp.patch(classBytes);
    }

    /** Wraps this plan in a {@link ClassFileTransformer} backed by an optional {@link TransformCache}. */
    public PlanTransformer toClassFileTransformer(TransformCache cache, HostDiagRing diag) {
        return new PlanTransformer(this, cache, diag);
    }
    private static final String JAVA_LANG_THROWABLE = "java/lang/Throwable";
    private static final String DRAW_BEFORE_METHOD = "onBeforeDraw";
    private static final String DRAW_AFTER_METHOD = "onAfterDraw";
    private static final String DRAW_HOOK_DESC = "()V";

    /**
     * Appends an idempotent catch-all exception handler to a patched static
     * {@code GlStateManager._drawElements(IIIJ)V} method so {@code MarrowBridge.onAfterDraw()}
     * executes on exceptional exits as well as normal returns.
     *
     * <p>Expects {@link ClassFilePatcherV2} to have already inserted {@code onBeforeDraw()} at
     * PC 0 and {@code onAfterDraw()} immediately before the single trailing {@code return}.
     * Returns {@code null} when the method is absent, already has an exception handler, or does
     * not match the straight-line, non-mutating bytecode layout.
     */
    static byte[] patchDrawElementsFinally(byte[] classBytes, String methodName) {
        if (classBytes == null || classBytes.length < 24 || methodName == null || methodName.isEmpty()) {
            return null;
        }
        if (readU32(classBytes, 0) != 0xCAFEBABE) {
            throw new IllegalArgumentException("Bad classfile magic");
        }
        int major = readU16(classBytes, 6);
        int origCpCount = readU16(classBytes, 8);
        if (origCpCount < 1) {
            throw new IllegalArgumentException("Invalid constant pool count: " + origCpCount);
        }
        int cpStart = 10;
        String[] utf8ByIdx = new String[origCpCount];
        int[] classNameByIdx = new int[origCpCount];
        int[] mrClassByIdx = new int[origCpCount];
        int[] mrNatByIdx = new int[origCpCount];
        int[] natNameByIdx = new int[origCpCount];
        int[] natDescByIdx = new int[origCpCount];
        int pos = cpStart;
        int throwableUtfIdx = -1;
        int smtUtfIdx = -1;
        for (int i = 1; i < origCpCount; i++) {
            int tag = classBytes[pos++] & 0xFF;
            switch (tag) {
                case 1: {
                    int len = readU16(classBytes, pos);
                    pos += 2;
                    String s = new String(classBytes, pos, len, java.nio.charset.StandardCharsets.UTF_8);
                    utf8ByIdx[i] = s;
                    if (throwableUtfIdx < 0 && JAVA_LANG_THROWABLE.equals(s)) {
                        throwableUtfIdx = i;
                    } else if (smtUtfIdx < 0 && "StackMapTable".equals(s)) {
                        smtUtfIdx = i;
                    }
                    pos += len;
                    break;
                }
                case 3:
                case 4:
                    pos += 4;
                    break;
                case 5:
                case 6:
                    pos += 8;
                    i++;
                    break;
                case 7:
                    classNameByIdx[i] = readU16(classBytes, pos);
                    pos += 2;
                    break;
                case 8:
                case 16:
                case 19:
                case 20:
                    pos += 2;
                    break;
                case 10:
                    mrClassByIdx[i] = readU16(classBytes, pos);
                    mrNatByIdx[i] = readU16(classBytes, pos + 2);
                    pos += 4;
                    break;
                case 9:
                case 11:
                case 17:
                case 18:
                    pos += 4;
                    break;
                case 12:
                    natNameByIdx[i] = readU16(classBytes, pos);
                    natDescByIdx[i] = readU16(classBytes, pos + 2);
                    pos += 4;
                    break;
                case 15:
                    pos += 3;
                    break;
                default:
                    throw new IllegalArgumentException("Unsupported constant pool tag " + tag + " at index " + i);
            }
        }
        int cpEnd = pos;
        int beforeMrIdx = -1;
        int afterMrIdx = -1;
        int throwableClsIdx = -1;
        for (int i = 1; i < origCpCount; i++) {
            int ci = classNameByIdx[i];
            if (throwableClsIdx < 0 && ci > 0 && ci < origCpCount && JAVA_LANG_THROWABLE.equals(utf8ByIdx[ci])) {
                throwableClsIdx = i;
            }
            int mc = mrClassByIdx[i];
            int mn = mrNatByIdx[i];
            if (mc > 0 && mc < origCpCount && mn > 0 && mn < origCpCount) {
                int mci = classNameByIdx[mc];
                int mni = natNameByIdx[mn];
                int mdi = natDescByIdx[mn];
                String own = (mci > 0 && mci < origCpCount) ? utf8ByIdx[mci] : null;
                String nm = (mni > 0 && mni < origCpCount) ? utf8ByIdx[mni] : null;
                String ds = (mdi > 0 && mdi < origCpCount) ? utf8ByIdx[mdi] : null;
                if (BRIDGE_CLASS.equals(own) && DRAW_HOOK_DESC.equals(ds)) {
                    if (beforeMrIdx < 0 && DRAW_BEFORE_METHOD.equals(nm)) {
                        beforeMrIdx = i;
                    } else if (afterMrIdx < 0 && DRAW_AFTER_METHOD.equals(nm)) {
                        afterMrIdx = i;
                    }
                }
            }
        }
        if (beforeMrIdx < 0 || afterMrIdx < 0) {
            return null;
        }
        boolean needStackMap = major >= 50;
        java.io.ByteArrayOutputStream cpExtra = new java.io.ByteArrayOutputStream(64);
        int nextIdx = origCpCount;
        if (needStackMap) {
            if (origCpCount > MAX_U2 - 3) {
                return null;
            }
            if (throwableClsIdx < 0) {
                if (throwableUtfIdx < 0) {
                    throwableUtfIdx = nextIdx++;
                    writeUtf8Cp(cpExtra, JAVA_LANG_THROWABLE);
                }
                throwableClsIdx = nextIdx++;
                cpExtra.write(7);
                writeU16(cpExtra, throwableUtfIdx);
            }
            if (smtUtfIdx < 0) {
                smtUtfIdx = nextIdx++;
                writeUtf8Cp(cpExtra, "StackMapTable");
            }
        }

        int headerAndFieldsStart = pos;
        pos += 6;
        int ifCount = readU16(classBytes, pos);
        pos += 2 + ifCount * 2;
        int fieldCount = readU16(classBytes, pos);
        pos += 2;
        for (int i = 0; i < fieldCount; i++) {
            pos += 6;
            pos = skipClassAttributes(classBytes, pos);
        }
        int methodsStart = pos;
        int methodCount = readU16(classBytes, pos);
        pos += 2;
        java.io.ByteArrayOutputStream methodsOut =
            new java.io.ByteArrayOutputStream(classBytes.length - methodsStart + 48);
        writeU16(methodsOut, methodCount);
        boolean modified = false;
        for (int i = 0; i < methodCount; i++) {
            int mStart = pos;
            int accessFlags = readU16(classBytes, pos);
            int mNameIdx = readU16(classBytes, pos + 2);
            int mDescIdx = readU16(classBytes, pos + 4);
            int attrCount = readU16(classBytes, pos + 6);
            String mName = mNameIdx < origCpCount ? utf8ByIdx[mNameIdx] : null;
            String mDesc = mDescIdx < origCpCount ? utf8ByIdx[mDescIdx] : null;
            boolean match = (accessFlags & 0x0008) != 0
                && methodName.equals(mName) && DESC_DRAW_ELEMENTS.equals(mDesc);
            if (!match) {
                pos = skipClassAttributes(classBytes, pos + 6);
                methodsOut.write(classBytes, mStart, pos - mStart);
                continue;
            }
            methodsOut.write(classBytes, mStart, 8);
            pos += 8;
            for (int a = 0; a < attrCount; a++) {
                int aNameIdx = readU16(classBytes, pos);
                int aLen = readU32(classBytes, pos + 2);
                int aBody = pos + 6;
                String aName = aNameIdx < origCpCount ? utf8ByIdx[aNameIdx] : null;
                if ("Code".equals(aName)) {
                    byte[] rewritten = appendDrawFinallyToCode(
                        classBytes, aBody, aLen, beforeMrIdx, afterMrIdx,
                        needStackMap, smtUtfIdx, throwableClsIdx, utf8ByIdx);
                    if (rewritten != null) {
                        writeU16(methodsOut, aNameIdx);
                        writeU32(methodsOut, rewritten.length);
                        methodsOut.write(rewritten, 0, rewritten.length);
                        modified = true;
                    } else {
                        methodsOut.write(classBytes, pos, 6 + aLen);
                    }
                } else {
                    methodsOut.write(classBytes, pos, 6 + aLen);
                }
                pos = aBody + aLen;
            }
        }
        if (!modified) {
            return null;
        }
        int classAttrsStart = pos;
        java.io.ByteArrayOutputStream out =
            new java.io.ByteArrayOutputStream(classBytes.length + cpExtra.size() + 48);
        out.write(classBytes, 0, 8);
        writeU16(out, nextIdx);
        out.write(classBytes, cpStart, cpEnd - cpStart);
        byte[] cpExtraBytes = cpExtra.toByteArray();
        out.write(cpExtraBytes, 0, cpExtraBytes.length);
        out.write(classBytes, headerAndFieldsStart, methodsStart - headerAndFieldsStart);
        byte[] methodsBytes = methodsOut.toByteArray();
        out.write(methodsBytes, 0, methodsBytes.length);
        out.write(classBytes, classAttrsStart, classBytes.length - classAttrsStart);
        return out.toByteArray();
    }

    private static byte[] appendDrawFinallyToCode(
        byte[] b, int body, int bodyLen,
        int beforeMrIdx, int afterMrIdx,
        boolean needStackMap, int smtUtfIdx, int throwableClsIdx,
        String[] utf8ByIdx
    ) {
        if (bodyLen < 12) {
            return null;
        }
        int maxStack = readU16(b, body);
        int maxLocals = readU16(b, body + 2);
        int codeLen = readU32(b, body + 4);
        int codeOff = body + 8;
        // Need strictly non-empty body between invokestatic onBeforeDraw (3 B) and
        // trailing invokestatic onAfterDraw + return (4 B).
        if (codeLen <= 7 || codeLen > bodyLen - 12) {
            return null;
        }
        if ((b[codeOff] & 0xFF) != 0xB8 || readU16(b, codeOff + 1) != beforeMrIdx) {
            return null;
        }
        int tryStart = 3;
        int tryEnd = codeLen - 4;
        if ((b[codeOff + tryEnd] & 0xFF) != 0xB8
            || readU16(b, codeOff + tryEnd + 1) != afterMrIdx
            || (b[codeOff + codeLen - 1] & 0xFF) != 0xB1) {
            return null;
        }
        int exPos = codeOff + codeLen;
        int exCount = readU16(b, exPos);
        if (exCount != 0) {
            return null;
        }
        int subPos = exPos + 2;
        int subCount = readU16(b, subPos);
        int scan = subPos + 2;
        for (int s = 0; s < subCount; s++) {
            int sNameIdx = readU16(b, scan);
            int sLen = readU32(b, scan + 2);
            if (sNameIdx < utf8ByIdx.length && "StackMapTable".equals(utf8ByIdx[sNameIdx])) {
                return null;
            }
            scan += 6 + sLen;
        }
        if (!isStraightLineNoLocalStore(b, codeOff, tryStart, tryEnd)) {
            return null;
        }
        int exSlot = Math.max(maxLocals, 5);
        if (exSlot >= MAX_U2) {
            return null;
        }
        byte[] handler;
        if (exSlot <= 255) {
            handler = new byte[] {
                (byte) 0x3A, (byte) exSlot,
                (byte) 0xB8, (byte) ((afterMrIdx >>> 8) & 0xFF), (byte) (afterMrIdx & 0xFF),
                (byte) 0x19, (byte) exSlot,
                (byte) 0xBF
            };
        } else {
            handler = new byte[] {
                (byte) 0xC4, (byte) 0x3A, (byte) ((exSlot >>> 8) & 0xFF), (byte) (exSlot & 0xFF),
                (byte) 0xB8, (byte) ((afterMrIdx >>> 8) & 0xFF), (byte) (afterMrIdx & 0xFF),
                (byte) 0xC4, (byte) 0x19, (byte) ((exSlot >>> 8) & 0xFF), (byte) (exSlot & 0xFF),
                (byte) 0xBF
            };
        }
        if (codeLen > MAX_U2 - handler.length) {
            return null;
        }
        int handlerPc = codeLen;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(bodyLen + handler.length + 24);
        writeU16(out, Math.max(maxStack, 1));
        writeU16(out, exSlot + 1);
        writeU32(out, codeLen + handler.length);
        out.write(b, codeOff, codeLen);
        out.write(handler, 0, handler.length);
        writeU16(out, 1);
        writeU16(out, tryStart);
        writeU16(out, tryEnd);
        writeU16(out, handlerPc);
        writeU16(out, 0);
        writeU16(out, subCount + (needStackMap ? 1 : 0));
        out.write(b, subPos + 2, body + bodyLen - (subPos + 2));
        if (needStackMap) {
            int smtLen = handlerPc <= 63 ? 6 : 8;
            writeU16(out, smtUtfIdx);
            writeU32(out, smtLen);
            writeU16(out, 1);
            if (handlerPc <= 63) {
                out.write(64 + handlerPc);
            } else {
                out.write(247);
                writeU16(out, handlerPc);
            }
            out.write(7);
            writeU16(out, throwableClsIdx);
        }
        return out.toByteArray();
    }

    private static boolean isStraightLineNoLocalStore(byte[] b, int codeOff, int from, int to) {
        int pc = from;
        while (pc < to) {
            int op = b[codeOff + pc] & 0xFF;
            int len;
            if (op <= 0x0F || (op >= 0x1A && op <= 0x35) || (op >= 0x4F && op <= 0x83)
                || (op >= 0x85 && op <= 0x98) || op == 0xBE || op == 0xBF || op == 0xC2 || op == 0xC3) {
                len = 1;
            } else if (op == 0x10 || op == 0x12 || (op >= 0x15 && op <= 0x19) || op == 0xBC) {
                len = 2;
            } else if (op == 0x11 || op == 0x13 || op == 0x14 || (op >= 0xB2 && op <= 0xB8)
                || op == 0xBB || op == 0xBD || op == 0xC0 || op == 0xC1) {
                len = 3;
            } else if (op == 0xB9 || op == 0xBA) {
                len = 5;
            } else {
                return false;
            }
            pc += len;
        }
        return pc == to;
    }

    private static final String WRAP_PACK_METHOD = "wrapPackSources";
    private static final String WRAP_PACK_DESC = "([Ljava/lang/Object;I)[Ljava/lang/Object;";
    private static final int PACK_PROLOGUE_LEN = 12;
    private static final int MAX_U2 = 65535;

    /**
     * Prepends an idempotent 12-byte (4-byte aligned) argument-replacement prologue at PC 0 of
     * {@code <init>(initDesc)} that rewrites local 1 ({@code RepositorySource[]}) via
     * {@code MarrowBridge.wrapPackSources(Object[], int)} before {@code PackRepository} stores
     * {@code this.sources}.
     *
     * <p>Emitted bytecode:
     * {@code aload_1; ldc_w versionTag; invokestatic MarrowBridge.wrapPackSources; checkcast [L...;; astore_1; nop}.
     *
     * @return patched classfile bytes, or {@code null} if {@code classBytes} is null, the constructor
     *         is absent, or the prologue is already present.
     */
    static byte[] patchPackRepositoryInit(byte[] classBytes, String initDesc, int versionTag) {
        if (classBytes == null || classBytes.length < 24 || initDesc == null) {
            return null;
        }
        if (!initDesc.startsWith("([") || !initDesc.endsWith(")V")) {
            throw new IllegalArgumentException("Expected single array-parameter constructor descriptor: " + initDesc);
        }
        if (readU32(classBytes, 0) != 0xCAFEBABE) {
            throw new IllegalArgumentException("Bad classfile magic");
        }
        String arrayDesc = initDesc.substring(1, initDesc.length() - 2);

        int origCpCount = readU16(classBytes, 8);
        if (origCpCount < 1) {
            throw new IllegalArgumentException("Invalid constant pool count: " + origCpCount);
        }
        int cpStart = 10;
        String[] utf8ByIdx = new String[origCpCount];
        int[] classNameByIdx = new int[origCpCount];
        int[] mrClassByIdx = new int[origCpCount];
        int[] mrNatByIdx = new int[origCpCount];
        int[] natNameByIdx = new int[origCpCount];
        int[] natDescByIdx = new int[origCpCount];
        int pos = cpStart;
        for (int i = 1; i < origCpCount; i++) {
            int tag = classBytes[pos++] & 0xFF;
            switch (tag) {
                case 1: {
                    int len = readU16(classBytes, pos);
                    pos += 2;
                    utf8ByIdx[i] = new String(classBytes, pos, len, java.nio.charset.StandardCharsets.UTF_8);
                    pos += len;
                    break;
                }
                case 3:
                case 4:
                    pos += 4;
                    break;
                case 5:
                case 6:
                    pos += 8;
                    i++;
                    break;
                case 7:
                    classNameByIdx[i] = readU16(classBytes, pos);
                    pos += 2;
                    break;
                case 8:
                case 16:
                case 19:
                case 20:
                    pos += 2;
                    break;
                case 10:
                    mrClassByIdx[i] = readU16(classBytes, pos);
                    mrNatByIdx[i] = readU16(classBytes, pos + 2);
                    pos += 4;
                    break;
                case 9:
                case 11:
                case 17:
                case 18:
                    pos += 4;
                    break;
                case 12:
                    natNameByIdx[i] = readU16(classBytes, pos);
                    natDescByIdx[i] = readU16(classBytes, pos + 2);
                    pos += 4;
                    break;
                case 15:
                    pos += 3;
                    break;
                default:
                    throw new IllegalArgumentException("Unsupported constant pool tag " + tag + " at index " + i);
            }
        }
        int cpEnd = pos;
        if (origCpCount > 65535 - 9) {
            throw new IllegalArgumentException("Constant pool too full for PackRepository prologue");
        }

        // Skip access_flags, this_class, super_class, interfaces, and fields.
        int headerAndFieldsStart = pos;
        pos += 6;
        int ifCount = readU16(classBytes, pos);
        pos += 2 + ifCount * 2;
        int fieldCount = readU16(classBytes, pos);
        pos += 2;
        for (int i = 0; i < fieldCount; i++) {
            pos += 6;
            pos = skipClassAttributes(classBytes, pos);
        }
        int methodsStart = pos;

        // Append the 9 new constant pool entries (Integer, Utf8 x4, Class x2, NameAndType, Methodref).
        java.io.ByteArrayOutputStream cpExtra = new java.io.ByteArrayOutputStream(160);
        int nextIdx = origCpCount;
        int intIdx = nextIdx++;
        cpExtra.write(3);
        writeU32(cpExtra, versionTag);
        int bridgeUtfIdx = nextIdx++;
        writeUtf8Cp(cpExtra, BRIDGE_CLASS);
        int bridgeClsIdx = nextIdx++;
        cpExtra.write(7);
        writeU16(cpExtra, bridgeUtfIdx);
        int nameUtfIdx = nextIdx++;
        writeUtf8Cp(cpExtra, WRAP_PACK_METHOD);
        int descUtfIdx = nextIdx++;
        writeUtf8Cp(cpExtra, WRAP_PACK_DESC);
        int natIdx = nextIdx++;
        cpExtra.write(12);
        writeU16(cpExtra, nameUtfIdx);
        writeU16(cpExtra, descUtfIdx);
        int methodRefIdx = nextIdx++;
        cpExtra.write(10);
        writeU16(cpExtra, bridgeClsIdx);
        writeU16(cpExtra, natIdx);
        int arrUtfIdx = nextIdx++;
        writeUtf8Cp(cpExtra, arrayDesc);
        int arrClsIdx = nextIdx++;
        cpExtra.write(7);
        writeU16(cpExtra, arrUtfIdx);

        byte[] prologue = new byte[] {
            (byte) 0x2B, // aload_1
            (byte) 0x13, (byte) ((intIdx >>> 8) & 0xFF), (byte) (intIdx & 0xFF), // ldc_w versionTag
            (byte) 0xB8, (byte) ((methodRefIdx >>> 8) & 0xFF), (byte) (methodRefIdx & 0xFF), // invokestatic
            (byte) 0xC0, (byte) ((arrClsIdx >>> 8) & 0xFF), (byte) (arrClsIdx & 0xFF), // checkcast [L...;
            (byte) 0x4C, // astore_1
            (byte) 0x00  // nop (keeps prologue 4-byte aligned for switch padding)
        };

        int methodCount = readU16(classBytes, pos);
        pos += 2;
        java.io.ByteArrayOutputStream methodsOut = new java.io.ByteArrayOutputStream(classBytes.length - methodsStart + 64);
        writeU16(methodsOut, methodCount);
        boolean modified = false;
        for (int i = 0; i < methodCount; i++) {
            int mStart = pos;
            int mNameIdx = readU16(classBytes, pos + 2);
            int mDescIdx = readU16(classBytes, pos + 4);
            int attrCount = readU16(classBytes, pos + 6);
            String mName = mNameIdx < origCpCount ? utf8ByIdx[mNameIdx] : null;
            String mDesc = mDescIdx < origCpCount ? utf8ByIdx[mDescIdx] : null;
            boolean match = "<init>".equals(mName) && initDesc.equals(mDesc);
            if (!match) {
                pos = skipClassAttributes(classBytes, pos + 6);
                methodsOut.write(classBytes, mStart, pos - mStart);
                continue;
            }
            methodsOut.write(classBytes, mStart, 8);
            pos += 8;
            for (int a = 0; a < attrCount; a++) {
                int aNameIdx = readU16(classBytes, pos);
                int aLen = readU32(classBytes, pos + 2);
                int aBody = pos + 6;
                String aName = aNameIdx < origCpCount ? utf8ByIdx[aNameIdx] : null;
                if ("Code".equals(aName)) {
                    byte[] rewritten = prependPrologueToCode(
                        classBytes, aBody, aLen, prologue,
                        utf8ByIdx, classNameByIdx, mrClassByIdx, mrNatByIdx, natNameByIdx, natDescByIdx
                    );
                    if (rewritten != null) {
                        writeU16(methodsOut, aNameIdx);
                        writeU32(methodsOut, rewritten.length);
                        methodsOut.write(rewritten, 0, rewritten.length);
                        modified = true;
                    } else {
                        methodsOut.write(classBytes, pos, 6 + aLen);
                    }
                } else {
                    methodsOut.write(classBytes, pos, 6 + aLen);
                }
                pos = aBody + aLen;
            }
        }
        if (!modified) {
            return null;
        }
        int classAttrsStart = pos;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(classBytes.length + cpExtra.size() + 64);
        out.write(classBytes, 0, 8);
        writeU16(out, nextIdx);
        out.write(classBytes, cpStart, cpEnd - cpStart);
        byte[] cpExtraBytes = cpExtra.toByteArray();
        out.write(cpExtraBytes, 0, cpExtraBytes.length);
        out.write(classBytes, headerAndFieldsStart, methodsStart - headerAndFieldsStart);
        byte[] methodsBytes = methodsOut.toByteArray();
        out.write(methodsBytes, 0, methodsBytes.length);
        out.write(classBytes, classAttrsStart, classBytes.length - classAttrsStart);
        return out.toByteArray();
    }

    private static byte[] prependPrologueToCode(
        byte[] b, int body, int bodyLen, byte[] prologue,
        String[] utf8ByIdx, int[] classNameByIdx, int[] mrClassByIdx,
        int[] mrNatByIdx, int[] natNameByIdx, int[] natDescByIdx
    ) {
        int maxStack = readU16(b, body);
        int maxLocals = readU16(b, body + 2);
        int codeLen = readU32(b, body + 4);
        int codeOff = body + 8;
        if (bodyLen < 8 || codeLen <= 0 || codeLen > MAX_U2 - prologue.length || codeLen > bodyLen - 8) {
            return null;
        }
        // Idempotency: if the constructor already opens with aload_1; ldc/ldc_w; invokestatic MarrowBridge.wrapPackSources.
        if (codeLen >= 11 && (b[codeOff] & 0xFF) == 0x2B && (b[codeOff + 1] & 0xFF) == 0x13
            && (b[codeOff + 4] & 0xFF) == 0xB8) {
            int mr = readU16(b, codeOff + 5);
            if (mr > 0 && mr < mrClassByIdx.length) {
                int ci = mrClassByIdx[mr];
                int ni = mrNatByIdx[mr];
                String own = (ci > 0 && classNameByIdx[ci] > 0) ? utf8ByIdx[classNameByIdx[ci]] : null;
                String nm = (ni > 0 && natNameByIdx[ni] > 0) ? utf8ByIdx[natNameByIdx[ni]] : null;
                String ds = (ni > 0 && natDescByIdx[ni] > 0) ? utf8ByIdx[natDescByIdx[ni]] : null;
                if (BRIDGE_CLASS.equals(own) && WRAP_PACK_METHOD.equals(nm) && WRAP_PACK_DESC.equals(ds)) {
                    return null;
                }
            }
        }
        int p = PACK_PROLOGUE_LEN;
        int newCodeLen = codeLen + p;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(bodyLen + p + 16);
        writeU16(out, Math.max(maxStack, 2));
        writeU16(out, Math.max(maxLocals, 2));
        writeU32(out, newCodeLen);
        out.write(prologue, 0, prologue.length);
        out.write(b, codeOff, codeLen);

        int pos = codeOff + codeLen;
        int exCount = readU16(b, pos);
        pos += 2;
        writeU16(out, exCount);
        for (int i = 0; i < exCount; i++) {
            writeU16(out, readU16(b, pos) + p);
            writeU16(out, readU16(b, pos + 2) + p);
            writeU16(out, readU16(b, pos + 4) + p);
            writeU16(out, readU16(b, pos + 6));
            pos += 8;
        }

        int subCount = readU16(b, pos);
        pos += 2;
        writeU16(out, subCount);
        for (int i = 0; i < subCount; i++) {
            int aNameIdx = readU16(b, pos);
            int aLen = readU32(b, pos + 2);
            int aBody = pos + 6;
            if (aLen < 0 || aLen > (body + bodyLen) - aBody) {
                throw new IllegalArgumentException("truncated Code sub-attribute body");
            }
            String aName = aNameIdx < utf8ByIdx.length ? utf8ByIdx[aNameIdx] : null;
            if ("LineNumberTable".equals(aName) && aLen >= 2) {
                writeU16(out, aNameIdx);
                writeU32(out, aLen);
                int n = readU16(b, aBody);
                writeU16(out, n);
                int q = aBody + 2;
                for (int k = 0; k < n; k++) {
                    writeU16(out, readU16(b, q) + p);
                    writeU16(out, readU16(b, q + 2));
                    q += 4;
                }
            } else if (("LocalVariableTable".equals(aName) || "LocalVariableTypeTable".equals(aName)) && aLen >= 2) {
                writeU16(out, aNameIdx);
                writeU32(out, aLen);
                int n = readU16(b, aBody);
                writeU16(out, n);
                int q = aBody + 2;
                for (int k = 0; k < n; k++) {
                    int startPc = readU16(b, q);
                    int len = readU16(b, q + 2);
                    if (startPc == 0) {
                        writeU16(out, 0);
                        writeU16(out, len + p);
                    } else {
                        writeU16(out, startPc + p);
                        writeU16(out, len);
                    }
                    out.write(b, q + 4, 6);
                    q += 10;
                }
            } else if ("StackMapTable".equals(aName)) {
                byte[] shifted = shiftFirstStackMapFrame(b, aBody, aLen, p);
                writeU16(out, aNameIdx);
                writeU32(out, shifted.length);
                out.write(shifted, 0, shifted.length);
            } else {
                out.write(b, pos, 6 + aLen);
            }
            pos = aBody + aLen;
        }
        return out.toByteArray();
    }

    static byte[] shiftFirstStackMapFrame(byte[] b, int aBody, int aLen, int delta) {
        return shiftStackMapTable(b, aBody, aLen, 0, delta);
    }

    static byte[] shiftStackMapTable(byte[] b, int aBody, int aLen, int insertPc, int delta) {
        if (b == null || aBody < 0 || aLen < 2 || aLen > b.length - aBody) {
            throw new IllegalArgumentException("truncated StackMapTable");
        }
        if (insertPc < 0 || delta < 0) {
            throw new IllegalArgumentException(
                "negative StackMapTable shift: insertPc=" + insertPc + ", delta=" + delta);
        }
        int end = aBody + aLen;
        int n = readU16(b, aBody);
        int p = aBody + 2;
        if (n == 0) {
            if (aLen != 2) {
                throw new IllegalArgumentException("trailing bytes in empty StackMapTable: " + (aLen - 2));
            }
            return new byte[] { 0, 0 };
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(aLen + 2);
        writeU16(out, n);
        int prevOld = -1;
        int prevNew = -1;
        for (int i = 0; i < n; i++) {
            if (p >= end) {
                throw new IllegalArgumentException("truncated StackMapTable frame " + i);
            }
            int tag = b[p++] & 0xFF;
            int oldDelta;
            if (tag <= 63) {
                oldDelta = tag;
            } else if (tag <= 127) {
                oldDelta = tag - 64;
            } else if (tag == 247 || (tag >= 248 && tag <= 255)) {
                if (p > end - 2) {
                    throw new IllegalArgumentException("truncated StackMapTable delta");
                }
                oldDelta = readU16(b, p);
                p += 2;
            } else {
                throw new IllegalArgumentException("reserved StackMapTable frame_type: " + tag);
            }

            long oldOffsetLong = (i == 0) ? (long) oldDelta : ((long) prevOld + (long) oldDelta + 1L);
            long newOffsetLong = (oldOffsetLong >= (long) insertPc) ? (oldOffsetLong + (long) delta) : oldOffsetLong;
            if (newOffsetLong < 0L || newOffsetLong >= MAX_U2) {
                throw new IllegalArgumentException("StackMapTable frame offset overflow: " + newOffsetLong);
            }
            int newOffset = (int) newOffsetLong;
            int newDelta = (prevNew < 0) ? newOffset : (newOffset - prevNew - 1);
            if (newDelta < 0 || newDelta >= MAX_U2) {
                throw new IllegalArgumentException("StackMapTable offset_delta overflow: " + newDelta);
            }
            prevOld = (int) oldOffsetLong;
            prevNew = newOffset;

            if (tag <= 63) {
                if (newDelta <= 63) {
                    out.write(newDelta);
                } else {
                    out.write(251);
                    writeU16(out, newDelta);
                }
            } else if (tag <= 127) {
                if (newDelta <= 63) {
                    out.write(64 + newDelta);
                } else {
                    out.write(247);
                    writeU16(out, newDelta);
                }
                p = copyAndShiftVerifType(b, p, end, insertPc, delta, out);
            } else if (tag == 247) {
                out.write(247);
                writeU16(out, newDelta);
                p = copyAndShiftVerifType(b, p, end, insertPc, delta, out);
            } else if (tag >= 248 && tag <= 251) {
                out.write(tag);
                writeU16(out, newDelta);
            } else if (tag >= 252 && tag <= 254) {
                out.write(tag);
                writeU16(out, newDelta);
                int k = tag - 251;
                for (int j = 0; j < k; j++) {
                    p = copyAndShiftVerifType(b, p, end, insertPc, delta, out);
                }
            } else {
                out.write(255);
                writeU16(out, newDelta);
                if (p > end - 2) {
                    throw new IllegalArgumentException("truncated full_frame locals");
                }
                int nLocals = readU16(b, p);
                p += 2;
                writeU16(out, nLocals);
                for (int j = 0; j < nLocals; j++) {
                    p = copyAndShiftVerifType(b, p, end, insertPc, delta, out);
                }
                if (p > end - 2) {
                    throw new IllegalArgumentException("truncated full_frame stack");
                }
                int nStack = readU16(b, p);
                p += 2;
                writeU16(out, nStack);
                for (int j = 0; j < nStack; j++) {
                    p = copyAndShiftVerifType(b, p, end, insertPc, delta, out);
                }
            }
        }
        if (p != end) {
            throw new IllegalArgumentException("trailing bytes in StackMapTable: " + (end - p));
        }
        return out.toByteArray();
    }

    private static int copyAndShiftVerifType(
            byte[] b, int p, int end, int insertPc, int delta, java.io.ByteArrayOutputStream out) {
        if (p >= end) {
            throw new IllegalArgumentException("truncated verification_type_info");
        }
        int vt = b[p++] & 0xFF;
        out.write(vt);
        if (vt <= 6) {
            return p;
        }
        if (vt == 7) {
            if (p > end - 2) {
                throw new IllegalArgumentException("truncated Object_variable_info");
            }
            writeU16(out, readU16(b, p));
            return p + 2;
        }
        if (vt == 8) {
            if (p > end - 2) {
                throw new IllegalArgumentException("truncated Uninitialized_variable_info");
            }
            int off = readU16(b, p);
            long mapped = (off >= insertPc) ? ((long) off + (long) delta) : (long) off;
            if (mapped < 0L || mapped >= MAX_U2) {
                throw new IllegalArgumentException("Uninitialized_variable_info offset overflow: " + mapped);
            }
            writeU16(out, (int) mapped);
            return p + 2;
        }
        throw new IllegalArgumentException("invalid verification_type_info tag: " + vt);
    }

    private static int skipClassAttributes(byte[] b, int countPos) {
        int count = readU16(b, countPos);
        int pos = countPos + 2;
        for (int i = 0; i < count; i++) {
            int len = readU32(b, pos + 2);
            pos += 6 + len;
        }
        return pos;
    }

    private static int readU16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    private static int readU32(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24)
            | ((b[off + 1] & 0xFF) << 16)
            | ((b[off + 2] & 0xFF) << 8)
            | (b[off + 3] & 0xFF);
    }

    private static void writeU16(java.io.ByteArrayOutputStream out, int v) {
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private static void writeU32(java.io.ByteArrayOutputStream out, int v) {
        out.write((v >>> 24) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private static void writeUtf8Cp(java.io.ByteArrayOutputStream out, String s) {
        byte[] bytes = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        out.write(1);
        writeU16(out, bytes.length);
        out.write(bytes, 0, bytes.length);
    }

    /**
     * Remaps every {@code Lowner/Name;} in {@code mojangDesc} via {@code symbols}.
     * Returns {@code null} if any non-library Minecraft class cannot be mapped in
     * obfuscated mode (preventing Mojang descriptors from leaking into patched hooks).
     */
    static String remapDescriptorStrict(String mojangDesc, SymbolTable symbols) {
        if (mojangDesc == null || mojangDesc.isEmpty()) {
            return mojangDesc;
        }
        int len = mojangDesc.length();
        StringBuilder sb = new StringBuilder(len + 8);
        int i = 0;
        while (i < len) {
            char c = mojangDesc.charAt(i);
            if (c == 'L') {
                int semi = mojangDesc.indexOf(';', i + 1);
                if (semi < 0) {
                    return null;
                }
                String orig = mojangDesc.substring(i + 1, semi);
                String mapped = symbols.findClass(orig);
                if (mapped != null && !mapped.isEmpty()) {
                    sb.append('L').append(mapped).append(';');
                } else if (isUnobfuscatedExternal(orig)) {
                    sb.append('L').append(orig).append(';');
                } else {
                    return null;
                }
                i = semi + 1;
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    static boolean isUnobfuscatedExternal(String internalName) {
        for (int i = 0; i < UNOBFUSCATED_PREFIXES.length; i++) {
            if (internalName.startsWith(UNOBFUSCATED_PREFIXES[i])) {
                return true;
            }
        }
        return false;
    }

    private static final class ResolvedMethod {
        final String runtimeOwner;
        final String runtimeName;
        final String runtimeDesc;

        ResolvedMethod(String runtimeOwner, String runtimeName, String runtimeDesc) {
            this.runtimeOwner = runtimeOwner;
            this.runtimeName = runtimeName;
            this.runtimeDesc = runtimeDesc;
        }
    }

    private static final class ClassBucket {
        final String mojangOwner;
        final String runtimeOwner;
        final List<ResolvedHook> hooks = new ArrayList<ResolvedHook>(4);
        final List<InjectField> fields = new ArrayList<InjectField>(1);

        ClassBucket(String mojangOwner, String runtimeOwner) {
            this.mojangOwner = mojangOwner;
            this.runtimeOwner = runtimeOwner;
        }
    }

    private static final class Builder {
        private final SymbolTable symbols;
        private final boolean dedicatedServer;
        private final HostDiagRing diag;
        private final Map<String, ClassBucket> buckets = new LinkedHashMap<String, ClassBucket>();
        private final List<UnresolvedHook> unresolvedReq = new ArrayList<UnresolvedHook>();
        private final List<UnresolvedHook> unresolvedOpt = new ArrayList<UnresolvedHook>();
        private int totalHooks;

        Builder(SymbolTable symbols, boolean dedicatedServer, HostDiagRing diag) {
            this.symbols = symbols;
            this.dedicatedServer = dedicatedServer;
            this.diag = diag;
        }

        boolean head(
            boolean required, boolean clientOnly,
            String owner, String member, String desc,
            String targetOwner, String targetName, String targetDesc, Arg... args
        ) {
            if (skip(clientOnly)) {
                return false;
            }
            ResolvedMethod rm = resolveMethod(required, clientOnly, owner, member, desc);
            if (rm != null) {
                add(owner, member, desc, rm, required, clientOnly,
                    MethodHook.head(rm.runtimeName, rm.runtimeDesc, targetOwner, targetName, targetDesc, args));
                return true;
            }
            return false;
        }

        void headVeto(
            boolean required, boolean clientOnly,
            String owner, String member, String desc,
            String targetOwner, String targetName, String targetDesc, Arg... args
        ) {
            if (skip(clientOnly)) {
                return;
            }
            ResolvedMethod rm = resolveMethod(required, clientOnly, owner, member, desc);
            if (rm != null) {
                add(owner, member, desc, rm, required, clientOnly,
                    MethodHook.headVeto(rm.runtimeName, rm.runtimeDesc, targetOwner, targetName, targetDesc, args));
            }
        }

        void headFilterIntArg0(
            boolean required, boolean clientOnly,
            String owner, String member, String desc,
            String targetOwner, String targetName, String targetDesc
        ) {
            if (skip(clientOnly)) {
                return;
            }
            ResolvedMethod rm = resolveMethod(required, clientOnly, owner, member, desc);
            if (rm != null) {
                add(owner, member, desc, rm, required, clientOnly,
                    MethodHook.headFilterIntArg0(rm.runtimeName, rm.runtimeDesc, targetOwner, targetName, targetDesc));
            }
        }

        void headFilterIntArg1From01(
            boolean required, boolean clientOnly,
            String owner, String member, String desc,
            String targetOwner, String targetName, String targetDesc
        ) {
            if (skip(clientOnly)) {
                return;
            }
            ResolvedMethod rm = resolveMethod(required, clientOnly, owner, member, desc);
            if (rm != null) {
                add(owner, member, desc, rm, required, clientOnly,
                    MethodHook.headFilterIntArg1From01(
                        rm.runtimeName, rm.runtimeDesc, targetOwner, targetName, targetDesc));
            }
        }

        boolean tail(
            boolean required, boolean clientOnly,
            String owner, String member, String desc,
            String targetOwner, String targetName, String targetDesc, Arg... args
        ) {
            if (skip(clientOnly)) {
                return false;
            }
            ResolvedMethod rm = resolveMethod(required, clientOnly, owner, member, desc);
            if (rm != null) {
                add(owner, member, desc, rm, required, clientOnly,
                    MethodHook.tail(rm.runtimeName, rm.runtimeDesc, targetOwner, targetName, targetDesc, args));
                return true;
            }
            return false;
        }

        void beforeInvokeMapped(
            boolean required, boolean clientOnly,
            String owner, String member, String desc,
            String matchMojangOwner, String matchMojangMember, String matchMojangDesc,
            String targetOwner, String targetName, String targetDesc, Arg... args
        ) {
            if (skip(clientOnly)) {
                return;
            }
            ResolvedMethod rm = resolveMethod(required, clientOnly, owner, member, desc);
            if (rm == null) {
                return;
            }
            ResolvedMethod mm = resolveMethod(required, clientOnly, matchMojangOwner, matchMojangMember, matchMojangDesc);
            if (mm == null) {
                return;
            }
            add(owner, member, desc, rm, required, clientOnly,
                MethodHook.beforeInvoke(
                    rm.runtimeName, rm.runtimeDesc,
                    mm.runtimeOwner, mm.runtimeName, mm.runtimeDesc,
                    targetOwner, targetName, targetDesc, args));
        }

        void beforeInvokeRaw(
            boolean required, boolean clientOnly,
            String owner, String member, String desc,
            String matchOwner, String matchName, String matchDesc,
            String targetOwner, String targetName, String targetDesc, Arg... args
        ) {
            if (skip(clientOnly)) {
                return;
            }
            ResolvedMethod rm = resolveMethod(required, clientOnly, owner, member, desc);
            if (rm != null) {
                add(owner, member, desc, rm, required, clientOnly,
                    MethodHook.beforeInvoke(
                        rm.runtimeName, rm.runtimeDesc,
                        matchOwner, matchName, matchDesc,
                        targetOwner, targetName, targetDesc, args));
            }
        }

        void afterInvokeRaw(
            boolean required, boolean clientOnly,
            String owner, String member, String desc,
            String matchOwner, String matchName, String matchDesc,
            String targetOwner, String targetName, String targetDesc, Arg... args
        ) {
            if (skip(clientOnly)) {
                return;
            }
            ResolvedMethod rm = resolveMethod(required, clientOnly, owner, member, desc);
            if (rm != null) {
                add(owner, member, desc, rm, required, clientOnly,
                    MethodHook.afterInvoke(
                        rm.runtimeName, rm.runtimeDesc,
                        matchOwner, matchName, matchDesc,
                        targetOwner, targetName, targetDesc, args));
            }
        }

        private boolean skip(boolean clientOnly) {
            return dedicatedServer && clientOnly;
        }

        private ResolvedMethod resolveMethod(
            boolean required, boolean clientOnly, String owner, String member, String desc
        ) {
            String rtOwner = symbols.findClass(owner);
            if (rtOwner == null || rtOwner.isEmpty()) {
                recordUnresolved(owner, member, desc, required, clientOnly, "unmapped owner class");
                return null;
            }
            if ("<clinit>".equals(member) && "()V".equals(desc)) {
                return new ResolvedMethod(rtOwner, "<clinit>", "()V");
            }
            SymbolTable.Entry entry = symbols.findMethod(owner, member, desc);
            if (entry != null) {
                String rtDesc = (entry.desc() != null && !entry.desc().isEmpty())
                    ? entry.desc()
                    : remapDescriptorStrict(desc, symbols);
                if (rtDesc == null) {
                    recordUnresolved(owner, member, desc, required, clientOnly, "unmapped descriptor type");
                    return null;
                }
                return new ResolvedMethod(rtOwner, entry.name(), rtDesc);
            }
            // Constructors keep the JVM name <init>; derive the descriptor when all referenced types map.
            if ("<init>".equals(member)) {
                String rtDesc = remapDescriptorStrict(desc, symbols);
                if (rtDesc != null) {
                    return new ResolvedMethod(rtOwner, "<init>", rtDesc);
                }
                recordUnresolved(owner, member, desc, required, clientOnly, "unmapped constructor parameter class");
                return null;
            }
            recordUnresolved(owner, member, desc, required, clientOnly,
                "unmapped method on runtime class " + rtOwner);
            return null;
        }

        private void recordUnresolved(
            String owner, String member, String desc, boolean required, boolean clientOnly, String reason
        ) {
            UnresolvedHook uh = new UnresolvedHook(owner, member, desc, required, clientOnly, reason);
            if (required) {
                unresolvedReq.add(uh);
                if (diag != null) {
                    diag.warn("MC21_HOOK_UNRESOLVED", uh.toString());
                }
            } else {
                unresolvedOpt.add(uh);
                if (diag != null) {
                    diag.info("MC21_HOOK_OPTIONAL_MISS", uh.toString());
                }
            }
        }

        private void add(
            String mojangOwner,
            String mojangMember,
            String mojangDesc,
            ResolvedMethod rm,
            boolean required,
            boolean clientOnly,
            MethodHook hook
        ) {
            ClassBucket bucket = buckets.get(rm.runtimeOwner);
            if (bucket == null) {
                bucket = new ClassBucket(mojangOwner, rm.runtimeOwner);
                buckets.put(rm.runtimeOwner, bucket);
            }
            bucket.hooks.add(new ResolvedHook(
                mojangOwner, mojangMember, mojangDesc,
                rm.runtimeOwner, rm.runtimeName, rm.runtimeDesc,
                required, clientOnly, hook));
            totalHooks++;
        }

        Mc21PatchPlan build(boolean headless) {
            Map<String, ClassPlan> byRt = new LinkedHashMap<String, ClassPlan>(buckets.size() * 2);
            Map<String, ClassPlan> byMj = new LinkedHashMap<String, ClassPlan>(buckets.size() * 2);
            for (ClassBucket bucket : buckets.values()) {
                ClassPlan cp = new ClassPlan(bucket.mojangOwner, bucket.runtimeOwner, bucket.hooks, bucket.fields);
                byRt.put(cp.runtimeOwner(), cp);
                byMj.put(cp.mojangOwner(), cp);
            }
            return new Mc21PatchPlan(
                headless, dedicatedServer, byRt, byMj, unresolvedReq, unresolvedOpt, totalHooks);
        }
    }
}