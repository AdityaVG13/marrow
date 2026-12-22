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

    private static final String DFU_RESULT = "com/mojang/datafixers/DataFixerBuilder$Result";
    private static final String DFU_RESULT_DESC = "L" + DFU_RESULT + ";";
    private static final String COMP_FUTURE_DESC = "Ljava/util/concurrent/CompletableFuture;";

    private static final String DESC_MINECRAFT_INIT = "(L" + MOJANG_GAME_CONFIG + ";)V";
    private static final String DESC_RENDER_LEVEL =
        "(L" + MOJANG_DELTA_TRACKER + ";ZL" + MOJANG_CAMERA + ";L" + MOJANG_GAME_RENDERER
            + ";L" + MOJANG_LIGHT_TEXTURE + ";Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V";
    private static final String DESC_RENDER_SECTION_LAYER =
        "(L" + MOJANG_RENDER_TYPE + ";DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V";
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
    private static final String DESC_MODEL_APPLY =
        "(L" + MOJANG_MODEL_MANAGER_RELOAD_STATE + ";L" + MOJANG_PROFILER_FILLER + ";)V";
    private static final String DESC_DFU_CREATE = "()" + DFU_RESULT_DESC;
    private static final String DESC_DFU_OPTIMIZE = "(Ljava/util/Set;)" + COMP_FUTURE_DESC;
    private static final String DESC_DFU_RESULT_OPTIMIZE =
        "(Ljava/util/Set;Ljava/util/concurrent/Executor;)" + COMP_FUTURE_DESC;
    private static final String DESC_POPULATE_NEIGHBOURS = "(Ljava/util/Map;)V";
    private static final String DESC_FOG_SETUP_COLOR =
        "(L" + MOJANG_CAMERA + ";FL" + MOJANG_CLIENT_LEVEL + ";IF)V";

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
            return ClassFilePatcherV2.patch(classBytes, methodHooks, injectedFields);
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
                if (cache != null) {
                    byte[] cached = cache.get(className, classfileBuffer);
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
                    cache.put(className, classfileBuffer, patched);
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
        b.tail(true, true, MOJANG_LEVEL_RENDERER, "renderLevel", DESC_RENDER_LEVEL,
            BRIDGE_CLASS, "onWorldRenderInstanced", "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)V",
            Arg.ALOAD_0, Arg.aload(6), Arg.aload(7), MC_VER_ARG);
        b.tail(true, true, MOJANG_LEVEL_RENDERER, "renderLevel", DESC_RENDER_LEVEL,
            BRIDGE_CLASS, "onWorldPost", "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)V",
            Arg.ALOAD_0, Arg.aload(6), Arg.aload(7), MC_VER_ARG);
        b.headVeto(false, true, MOJANG_LEVEL_RENDERER, "renderSectionLayer", DESC_RENDER_SECTION_LAYER,
            BRIDGE_CLASS, "onTerrainDraw",
            "(Ljava/lang/Object;Ljava/lang/Object;DDDLjava/lang/Object;Ljava/lang/Object;I)Z",
            Arg.ALOAD_0, Arg.ALOAD_1, Arg.dload(2), Arg.dload(4), Arg.dload(6),
            Arg.aload(8), Arg.aload(9), MC_VER_ARG);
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

        // 13. Vessel AOT hooks: ModelManager, DataFixers (createFixerUpper + optimize), StateHolder.
        b.tail(false, true, MOJANG_MODEL_MANAGER, "apply", DESC_MODEL_APPLY,
            VESSEL_RUNTIME_CLASS, "endReload", "()V");
        b.redirectInvokeInClinitMapped(false, false, MOJANG_DATA_FIXERS,
            MOJANG_DATA_FIXERS, "createFixerUpper", DESC_DFU_CREATE,
            VESSEL_RUNTIME_CLASS, "lazyDataFixer", "()Ljava/lang/Object;");
        b.redirectInvokeRaw(false, false, MOJANG_DATA_FIXERS, "optimize", DESC_DFU_OPTIMIZE,
            DFU_RESULT, "optimize", DESC_DFU_RESULT_OPTIMIZE,
            VESSEL_RUNTIME_CLASS, "deferDataFixerOptimize",
            "(Ljava/lang/Object;Ljava/util/Set;Ljava/util/concurrent/Executor;)" + COMP_FUTURE_DESC);
        b.tail(false, false, MOJANG_STATE_HOLDER, "populateNeighbours", DESC_POPULATE_NEIGHBOURS,
            VESSEL_RUNTIME_CLASS, "installCompactNeighbours", "(Ljava/lang/Object;Ljava/util/Map;)V",
            Arg.ALOAD_0, Arg.ALOAD_1);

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

        void head(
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
                    MethodHook.head(rm.runtimeName, rm.runtimeDesc, targetOwner, targetName, targetDesc, args));
            }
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

        void tail(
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
                    MethodHook.tail(rm.runtimeName, rm.runtimeDesc, targetOwner, targetName, targetDesc, args));
            }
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

        void redirectInvokeInClinitMapped(
            boolean required, boolean clientOnly,
            String owner,
            String matchMojangOwner, String matchMojangMember, String matchMojangDesc,
            String targetOwner, String targetName, String targetDesc
        ) {
            if (skip(clientOnly)) {
                return;
            }
            String rtOwner = symbols.findClass(owner);
            if (rtOwner == null || rtOwner.isEmpty()) {
                recordUnresolved(owner, "<clinit>", "()V", required, clientOnly, "unmapped owner class");
                return;
            }
            ResolvedMethod mm = resolveMethod(required, clientOnly, matchMojangOwner, matchMojangMember, matchMojangDesc);
            if (mm == null) {
                return;
            }
            ResolvedMethod clinit = new ResolvedMethod(rtOwner, "<clinit>", "()V");
            add(owner, "<clinit>", "()V", clinit, required, clientOnly,
                MethodHook.redirectInvoke(
                    "<clinit>", "()V",
                    mm.runtimeOwner, mm.runtimeName, mm.runtimeDesc,
                    targetOwner, targetName, targetDesc));
        }

        void redirectInvokeRaw(
            boolean required, boolean clientOnly,
            String owner, String member, String desc,
            String matchOwner, String matchName, String matchDesc,
            String targetOwner, String targetName, String targetDesc
        ) {
            if (skip(clientOnly)) {
                return;
            }
            ResolvedMethod rm = resolveMethod(required, clientOnly, owner, member, desc);
            if (rm != null) {
                add(owner, member, desc, rm, required, clientOnly,
                    MethodHook.redirectInvoke(
                        rm.runtimeName, rm.runtimeDesc,
                        matchOwner, matchName, matchDesc,
                        targetOwner, targetName, targetDesc));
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