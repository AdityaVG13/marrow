package com.marrow.hostcore;

import com.marrow.hostcore.ClassFilePatcherV2.Arg;
import com.marrow.hostcore.ClassFilePatcherV2.InjectField;
import com.marrow.hostcore.ClassFilePatcherV2.MethodHook;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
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
    public static final String MOJANG_SECTION_REBUILD_TASK =
        "net/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection$RebuildTask";
    public static final String MOJANG_SECTION_BUFFER_BUILDER_PACK =
        "net/minecraft/client/renderer/SectionBufferBuilderPack";
    public static final String MOJANG_SECTION_COMPILER =
        "net/minecraft/client/renderer/chunk/SectionCompiler";
    public static final String MOJANG_SECTION_COMPILER_RESULTS =
        "net/minecraft/client/renderer/chunk/SectionCompiler$Results";
    public static final String MOJANG_BLOCK_RENDER_DISPATCHER =
        "net/minecraft/client/renderer/block/BlockRenderDispatcher";
    public static final String MOJANG_BUFFER_BUILDER =
        VanillaChunkEntityAttrib21.MOJANG_BUFFER_BUILDER;
    public static final String MOJANG_VERTEX_BUFFER =
        VanillaChunkEntityAttrib21.MOJANG_VERTEX_BUFFER;
    public static final String MOJANG_MESH_DATA =
        "com/mojang/blaze3d/vertex/MeshData";
    public static final String MOJANG_FLUID_STATE =
        "net/minecraft/world/level/material/FluidState";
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
    public static final String MOJANG_CLIENTBOUND_CUSTOM_PAYLOAD_PACKET =
        "net/minecraft/network/protocol/common/ClientboundCustomPayloadPacket";
    public static final String MOJANG_CLIENT_COMMON_PACKET_LISTENER =
        "net/minecraft/client/multiplayer/ClientCommonPacketListenerImpl";
    public static final String MOJANG_CUSTOM_PACKET_PAYLOAD =
        "net/minecraft/network/protocol/common/custom/CustomPacketPayload";
    public static final String MOJANG_BLOCK = "net/minecraft/world/level/block/Block";
    public static final String MOJANG_LEVEL = "net/minecraft/world/level/Level";
    public static final String MOJANG_LEVEL_CHUNK = "net/minecraft/world/level/chunk/LevelChunk";
    public static final String MOJANG_CHUNK_POS = "net/minecraft/world/level/ChunkPos";
    public static final String MOJANG_BLOCK_POS = "net/minecraft/core/BlockPos";
    public static final String MOJANG_DIRECTION = "net/minecraft/core/Direction";
    public static final String MOJANG_ITEM_STACK = "net/minecraft/world/item/ItemStack";
    public static final String MOJANG_INTERACTION_HAND = "net/minecraft/world/InteractionHand";
    public static final String MOJANG_INTERACTION_RESULT = "net/minecraft/world/InteractionResult";
    public static final String MOJANG_BLOCK_HIT_RESULT = "net/minecraft/world/phys/BlockHitResult";
    public static final String MOJANG_BLOCK_ITEM = "net/minecraft/world/item/BlockItem";
    public static final String MOJANG_BLOCK_PLACE_CONTEXT = "net/minecraft/world/item/context/BlockPlaceContext";
    public static final String MOJANG_COMMANDS = "net/minecraft/commands/Commands";
    public static final String MOJANG_LIVING_ENTITY = "net/minecraft/world/entity/LivingEntity";
    public static final String MOJANG_DAMAGE_SOURCE = "net/minecraft/world/damagesource/DamageSource";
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
    private static final String DESC_LIVING_HURT =
        "(L" + MOJANG_DAMAGE_SOURCE + ";F)Z";
    private static final String COMMAND_VETO_METHOD = "onCommandExecVeto";
    private static final String COMMAND_VETO_DESC = "(Ljava/lang/Object;Ljava/lang/String;)Z";
    private static final String COMBAT_DAMAGE_METHOD = "onCombatDamage";
    private static final String COMBAT_DAMAGE_DESC = "(Ljava/lang/Object;Ljava/lang/Object;F)Z";
    private static final String GET_SHADE_METHOD = "getShade";
    private static final String DESC_CLIENT_LEVEL_GET_SHADE = "(L" + MOJANG_DIRECTION + ";Z)F";
    private static final String OLD_LIGHTING_METHOD = "isShaderDisableOldLighting";
    private static final String OLD_LIGHTING_DESC = "()Z";
    private static final int SHADE_PROLOGUE_LEN = 8;
    private static final String REBUILD_DO_TASK_METHOD = "doTask";
    private static final String DESC_REBUILD_DO_TASK =
        "(L" + MOJANG_SECTION_BUFFER_BUILDER_PACK + ";)Ljava/util/concurrent/CompletableFuture;";
    private static final String REBUILD_CANCEL_METHOD = "cancel";
    private static final String DESC_REBUILD_CANCEL = "()V";
    private static final String DESC_COMPLETABLE_FUTURE_RET = ";)Ljava/util/concurrent/CompletableFuture;";
    private static final String SECTION_TASK_STARTED_METHOD = "notifySectionTaskStarted";
    private static final String SECTION_TASK_CANCELLED_METHOD = "notifySectionTaskCancelled";
    private static final String SECTION_TASK_COMPLETED_METHOD = "notifySectionTaskCompleted";
    private static final String SECTION_TASK_NOTIFY_DESC = "(Ljava/lang/Object;)V";
    private static final String SECTION_TASK_RETURN_METHOD = "onSectionTaskReturn";
    private static final String SECTION_TASK_RETURN_DESC =
        "(Ljava/util/concurrent/CompletableFuture;Ljava/lang/Object;)Ljava/util/concurrent/CompletableFuture;";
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
    private static final String DESC_CUSTOM_PAYLOAD_CODEC =
        "(Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload$FallbackProvider;"
            + "Ljava/util/List;)Lnet/minecraft/network/codec/StreamCodec;";
    private static final String DESC_HANDLE_CLIENTBOUND_CUSTOM_PAYLOAD =
        "(L" + MOJANG_CLIENTBOUND_CUSTOM_PAYLOAD_PACKET + ";)V";
    static final String DESC_SECTION_COMPILE =
        "(Lnet/minecraft/core/SectionPos;"
            + "Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;"
            + "Lcom/mojang/blaze3d/vertex/VertexSorting;"
            + "L" + MOJANG_SECTION_BUFFER_BUILDER_PACK + ";)"
            + "L" + MOJANG_SECTION_COMPILER_RESULTS + ";";
    static final String DESC_RENDER_LIQUID =
        "(L" + MOJANG_BLOCK_POS + ";"
            + "Lnet/minecraft/world/level/BlockAndTintGetter;"
            + "Lcom/mojang/blaze3d/vertex/VertexConsumer;"
            + "Lnet/minecraft/world/level/block/state/BlockState;"
            + "L" + MOJANG_FLUID_STATE + ";)V";
    static final String DESC_RENDER_BATCHED =
        "(Lnet/minecraft/world/level/block/state/BlockState;"
            + "L" + MOJANG_BLOCK_POS + ";"
            + "Lnet/minecraft/world/level/BlockAndTintGetter;"
            + "L" + MOJANG_POSE_STACK + ";"
            + "Lcom/mojang/blaze3d/vertex/VertexConsumer;"
            + "Z"
            + "Lnet/minecraft/util/RandomSource;)V";
    static final String DESC_BUFFER_BUILDER_BUILD =
        "()L" + MOJANG_MESH_DATA + ";";
    static final String DESC_VERTEX_BUFFER_UPLOAD =
        "(L" + MOJANG_MESH_DATA + ";)V";
    static final String DESC_FLUID_CREATE_LEGACY_BLOCK =
        "()Lnet/minecraft/world/level/block/state/BlockState;";
    private static final String DESC_BLOCK_DROP_RESOURCES =
        "(Lnet/minecraft/world/level/block/state/BlockState;L" + MOJANG_LEVEL + ";L" + MOJANG_BLOCK_POS
            + ";Lnet/minecraft/world/level/block/entity/BlockEntity;"
            + "Lnet/minecraft/world/entity/Entity;L" + MOJANG_ITEM_STACK + ";)V";
    private static final String HARVEST_SUPPRESS_METHOD_17 = "shouldSuppressBlockDrops17";
    private static final String HARVEST_SUPPRESS_DESC_17 = "(Ljava/lang/Object;III)Z";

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
        private final String skySunField;
        private final String skyMoonField;
        private final String shadeRuntimeName;
        private final String shadeRuntimeDesc;
        private final String rebuildDoTaskName;
        private final String rebuildDoTaskDesc;
        private final String rebuildCancelName;
        private final List<MethodHook> extraMethodHooks;

        ClassPlan(
            String mojangOwner,
            String runtimeOwner,
            List<ResolvedHook> hooks,
            List<InjectField> injectedFields
        ) {
            this(mojangOwner, runtimeOwner, hooks, injectedFields, null, null, null, null, null, null, null);
        }

        ClassPlan(
            String mojangOwner,
            String runtimeOwner,
            List<ResolvedHook> hooks,
            List<InjectField> injectedFields,
            String skySunField,
            String skyMoonField
        ) {
            this(mojangOwner, runtimeOwner, hooks, injectedFields, skySunField, skyMoonField,
                null, null, null, null, null);
        }

        ClassPlan(
            String mojangOwner,
            String runtimeOwner,
            List<ResolvedHook> hooks,
            List<InjectField> injectedFields,
            String skySunField,
            String skyMoonField,
            String shadeRuntimeName,
            String shadeRuntimeDesc
        ) {
            this(mojangOwner, runtimeOwner, hooks, injectedFields, skySunField, skyMoonField,
                shadeRuntimeName, shadeRuntimeDesc, null, null, null);
        }

        ClassPlan(
            String mojangOwner,
            String runtimeOwner,
            List<ResolvedHook> hooks,
            List<InjectField> injectedFields,
            String skySunField,
            String skyMoonField,
            String shadeRuntimeName,
            String shadeRuntimeDesc,
            String rebuildDoTaskName,
            String rebuildDoTaskDesc,
            String rebuildCancelName
        ) {
            this(mojangOwner, runtimeOwner, hooks, injectedFields, skySunField, skyMoonField,
                shadeRuntimeName, shadeRuntimeDesc, rebuildDoTaskName, rebuildDoTaskDesc, rebuildCancelName, null);
        }

        ClassPlan(
            String mojangOwner,
            String runtimeOwner,
            List<ResolvedHook> hooks,
            List<InjectField> injectedFields,
            String skySunField,
            String skyMoonField,
            String shadeRuntimeName,
            String shadeRuntimeDesc,
            String rebuildDoTaskName,
            String rebuildDoTaskDesc,
            String rebuildCancelName,
            List<MethodHook> extraMethodHooks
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
            this.skySunField = skySunField;
            this.skyMoonField = skyMoonField;
            this.shadeRuntimeName = shadeRuntimeName;
            this.shadeRuntimeDesc = shadeRuntimeDesc;
            this.rebuildDoTaskName = rebuildDoTaskName;
            this.rebuildDoTaskDesc = rebuildDoTaskDesc;
            this.rebuildCancelName = rebuildCancelName;
            this.extraMethodHooks = extraMethodHooks == null || extraMethodHooks.isEmpty()
                ? Collections.<MethodHook>emptyList()
                : Collections.unmodifiableList(new ArrayList<MethodHook>(extraMethodHooks));
        }

        public String mojangOwner() { return mojangOwner; }
        public String runtimeOwner() { return runtimeOwner; }
        public List<ResolvedHook> hooks() { return hooks; }
        public List<MethodHook> methodHooks() { return methodHooks; }
        public List<InjectField> injectedFields() { return injectedFields; }
        List<MethodHook> extraMethodHooks() { return extraMethodHooks; }

        /** Applies all hooks and injected fields to {@code classBytes}, returning {@code null} if unchanged. */
        public byte[] patch(byte[] classBytes) {
            if (classBytes == null) {
                return null;
            }
            if (MOJANG_SECTION_REBUILD_TASK.equals(mojangOwner)
                && rebuildDoTaskName != null && rebuildDoTaskDesc != null) {
                return patchSectionRebuildTask(
                    classBytes, rebuildDoTaskName, rebuildDoTaskDesc, rebuildCancelName);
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
            List<MethodHook> activeHooks = methodHooks;
            if ((MOJANG_COMMANDS.equals(mojangOwner)
                    || MOJANG_LIVING_ENTITY.equals(mojangOwner)
                    || MOJANG_BLOCK.equals(mojangOwner)
                    || MOJANG_CLIENT_COMMON_PACKET_LISTENER.equals(mojangOwner))
                && !methodHooks.isEmpty()) {
                activeHooks = filterUnappliedHeadVetos(classBytes, methodHooks);
                if (activeHooks.isEmpty() && extraMethodHooks.isEmpty() && injectedFields.isEmpty()) {
                    return null;
                }
            }
            if (!extraMethodHooks.isEmpty()) {
                List<MethodHook> combined = new ArrayList<MethodHook>(activeHooks.size() + extraMethodHooks.size());
                combined.addAll(activeHooks);
                combined.addAll(extraMethodHooks);
                activeHooks = combined;
            }
            byte[] patched = ClassFilePatcherV2.patch(classBytes, activeHooks, injectedFields);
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
            } else if (MOJANG_LEVEL_RENDERER.equals(mojangOwner)) {
                String skyRuntimeName = null;
                String skyRuntimeDesc = null;
                for (int i = 0; i < hooks.size(); i++) {
                    ResolvedHook rh = hooks.get(i);
                    if ("renderSky".equals(rh.mojangMember())
                        && DESC_RENDER_SKY.equals(rh.mojangDesc())
                        && GBUFFER_PHASE_METHOD.equals(rh.hook().targetName)
                        && rh.hook().point == ClassFilePatcherV2.Point.HEAD) {
                        skyRuntimeName = rh.runtimeMember();
                        skyRuntimeDesc = rh.runtimeDesc();
                        break;
                    }
                }
                if (skyRuntimeName != null && skyRuntimeDesc != null) {
                    byte[] split = patchRenderSkySubStages(
                        patched != null ? patched : classBytes,
                        skyRuntimeName, skyRuntimeDesc, skySunField, skyMoonField);
                    if (split != null) {
                        return split;
                    }
                }
            } else if (MOJANG_CLIENT_LEVEL.equals(mojangOwner)
                && shadeRuntimeName != null && shadeRuntimeDesc != null) {
                byte[] withShade = patchClientLevelGetShade(
                    patched != null ? patched : classBytes, shadeRuntimeName, shadeRuntimeDesc);
                if (withShade != null) {
                    return withShade;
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
            ClassPlan cp = plan.transformPlanByRuntime(className);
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
    private final Map<String, ClassPlan> auxByRuntime;
    private final Map<String, ClassPlan> auxByMojang;
    private final List<ClassPlan> auxClassPlans;
    private final Map<String, ClassPlan> extraByRuntime;
    private final Map<String, ClassPlan> extraByMojang;
    private final List<ClassPlan> extraClassPlans;
    private final List<UnresolvedHook> unresolvedRequired;
    private final List<UnresolvedHook> unresolvedOptional;
    private final int totalHooks;

    private Mc21PatchPlan(
        boolean headless,
        boolean dedicatedServer,
        Map<String, ClassPlan> byRuntime,
        Map<String, ClassPlan> byMojang,
        Map<String, ClassPlan> auxByRuntime,
        Map<String, ClassPlan> auxByMojang,
        Map<String, ClassPlan> extraByRuntime,
        Map<String, ClassPlan> extraByMojang,
        List<UnresolvedHook> unresolvedRequired,
        List<UnresolvedHook> unresolvedOptional,
        int totalHooks
    ) {
        this.headless = headless;
        this.dedicatedServer = dedicatedServer;
        this.byRuntime = Collections.unmodifiableMap(byRuntime);
        this.byMojang = Collections.unmodifiableMap(byMojang);
        this.classPlans = Collections.unmodifiableList(new ArrayList<ClassPlan>(byRuntime.values()));
        this.auxByRuntime = auxByRuntime.isEmpty()
            ? Collections.<String, ClassPlan>emptyMap()
            : Collections.unmodifiableMap(auxByRuntime);
        this.auxByMojang = auxByMojang.isEmpty()
            ? Collections.<String, ClassPlan>emptyMap()
            : Collections.unmodifiableMap(auxByMojang);
        this.auxClassPlans = auxByRuntime.isEmpty()
            ? Collections.<ClassPlan>emptyList()
            : Collections.unmodifiableList(new ArrayList<ClassPlan>(auxByRuntime.values()));
        this.extraByRuntime = extraByRuntime.isEmpty()
            ? Collections.<String, ClassPlan>emptyMap()
            : Collections.unmodifiableMap(extraByRuntime);
        this.extraByMojang = extraByMojang.isEmpty()
            ? Collections.<String, ClassPlan>emptyMap()
            : Collections.unmodifiableMap(extraByMojang);
        this.extraClassPlans = extraByRuntime.isEmpty()
            ? Collections.<ClassPlan>emptyList()
            : Collections.unmodifiableList(new ArrayList<ClassPlan>(extraByRuntime.values()));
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
        // HEAD_VETO lets mod-handled commands return early before Brigadier reports an unknown command.
        b.headVeto(true, false, MOJANG_COMMANDS, "performCommand", DESC_PERFORM_COMMAND,
            BRIDGE_CLASS, COMMAND_VETO_METHOD, COMMAND_VETO_DESC,
            Arg.ALOAD_1, Arg.ALOAD_2);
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
        b.headIdentityIfClassMapped(true, MOJANG_GL_STATE_MANAGER, "_glBindVertexArray", "(I)V",
            BRIDGE_CLASS, "onGlBindVertexArray", "(I)V", Arg.ILOAD_0);
        b.headIdentityIfClassMapped(true, MOJANG_GL_STATE_MANAGER, "_glBindBuffer", "(II)V",
            BRIDGE_CLASS, "onGlBindBuffer", "(II)V", Arg.ILOAD_0, Arg.ILOAD_1);
        b.headIdentityIfClassMapped(true, MOJANG_GL_STATE_MANAGER, "_blendEquation", "(I)V",
            BRIDGE_CLASS, "onGlBlendEquation", "(I)V", Arg.ILOAD_0);
        b.headIdentityIfClassMapped(true, MOJANG_GL_STATE_MANAGER, "_activeTexture", "(I)V",
            BRIDGE_CLASS, "onGlActiveTexture", "(I)V", Arg.ILOAD_0);
        b.headIdentityIfClassMapped(true, MOJANG_GL_STATE_MANAGER, "_bindTexture", "(I)V",
            BRIDGE_CLASS, "onGlBindTexture", "(I)V", Arg.ILOAD_0);
        b.headIdentityIfClassMapped(true, MOJANG_GL_STATE_MANAGER, "_deleteTexture", "(I)V",
            BRIDGE_CLASS, "onGlDeleteTexture", "(I)V", Arg.ILOAD_0);
        b.headIdentityIfClassMapped(true, MOJANG_GL_STATE_MANAGER, "_glDeleteVertexArrays", "(I)V",
            BRIDGE_CLASS, "onGlDeleteVertexArrays", "(I)V", Arg.ILOAD_0);
        b.headIdentityIfClassMapped(true, MOJANG_GL_STATE_MANAGER, "_glDeleteBuffers", "(I)V",
            BRIDGE_CLASS, "onGlDeleteBuffers", "(I)V", Arg.ILOAD_0);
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

    /** Returns resolved auxiliary class plans applied alongside {@link #classPlans()}. */
    public List<ClassPlan> auxiliaryClassPlans() { return auxClassPlans; }

    /** Returns the auxiliary {@link ClassPlan} for {@code runtimeInternalName}, or {@code null}. */
    public ClassPlan auxiliaryClassPlanByRuntime(String runtimeInternalName) {
        return runtimeInternalName == null ? null : auxByRuntime.get(runtimeInternalName);
    }

    /** Returns the auxiliary {@link ClassPlan} for {@code mojangInternalName}, or {@code null}. */
    public ClassPlan auxiliaryClassPlanByMojang(String mojangInternalName) {
        return mojangInternalName == null ? null : auxByMojang.get(mojangInternalName);
    }

    /**
     * Returns supplemental class plans (custom payload codec wrap, play-phase C2S/S2C reception,
     * scoped block-drop suppression, and client-only {@code SectionCompiler}/{@code VertexBuffer}
     * {@code mc_Entity} sidecar hooks) applied alongside {@link #classPlans()} and
     * {@link #auxiliaryClassPlans()} without altering primary or auxiliary class counts.
     */
    List<ClassPlan> supplementalClassPlans() { return extraClassPlans; }

    /** Returns the supplemental {@link ClassPlan} for {@code mojangInternalName}, or {@code null}. */
    ClassPlan supplementalClassPlanByMojang(String mojangInternalName) {
        return mojangInternalName == null ? null : extraByMojang.get(mojangInternalName);
    }

    /** Returns the supplemental {@link ClassPlan} for {@code runtimeInternalName}, or {@code null}. */
    ClassPlan supplementalClassPlanByRuntime(String runtimeInternalName) {
        return runtimeInternalName == null ? null : extraByRuntime.get(runtimeInternalName);
    }

    ClassPlan transformPlanByRuntime(String runtimeInternalName) {
        if (runtimeInternalName == null) {
            return null;
        }
        ClassPlan cp = byRuntime.get(runtimeInternalName);
        if (cp != null) {
            return cp;
        }
        cp = auxByRuntime.get(runtimeInternalName);
        return cp != null ? cp : extraByRuntime.get(runtimeInternalName);
    }

    /** Patches {@code classBytes} for {@code runtimeInternalName}, returning {@code null} if untargeted or unchanged. */
    public byte[] patch(String runtimeInternalName, byte[] classBytes) {
        ClassPlan cp = transformPlanByRuntime(runtimeInternalName);
        return cp == null ? null : cp.patch(classBytes);
    }

    /**
     * Resolves an idempotent auxiliary {@link ClassPlan} for
     * {@code LivingEntity.hurt(DamageSource, float)Z} targeting
     * {@code MarrowBridge.onCombatDamage(Object, Object, float)}, or {@code null} if unmapped.
     */
    private static String[] resolveMappedMethod(
        SymbolTable symbols, String mojangOwner, String mojangMethod, String mojangDesc
    ) {
        if (symbols == null) {
            return null;
        }
        String rtOwner = symbols.findClass(mojangOwner);
        if (rtOwner == null || rtOwner.isEmpty()) {
            return null;
        }
        SymbolTable.Entry entry = symbols.findMethod(mojangOwner, mojangMethod, mojangDesc);
        if (entry == null || entry.name() == null || entry.name().isEmpty()) {
            return null;
        }
        String rtDesc = (entry.desc() != null && !entry.desc().isEmpty())
            ? entry.desc()
            : remapDescriptorStrict(mojangDesc, symbols);
        if (rtDesc == null || rtDesc.isEmpty()) {
            return null;
        }
        return new String[] { rtOwner, entry.name(), rtDesc };
    }

    static ClassPlan resolveCustomPacketPayloadCodecPlan(SymbolTable symbols) {
        String[] m = resolveMappedMethod(symbols, MOJANG_CUSTOM_PACKET_PAYLOAD, "codec", DESC_CUSTOM_PAYLOAD_CODEC);
        if (m == null) {
            return null;
        }
        MethodHook hook = MethodHook.redirectInvoke(
            m[1], m[2],
            "java/util/stream/Stream", "collect", "(Ljava/util/stream/Collector;)Ljava/lang/Object;",
            BRIDGE_CLASS, "wrapCustomPayloadCodecMap",
            "(Ljava/util/stream/Stream;Ljava/util/stream/Collector;)Ljava/lang/Object;"
        );
        ResolvedHook rh = new ResolvedHook(
            MOJANG_CUSTOM_PACKET_PAYLOAD, "codec", DESC_CUSTOM_PAYLOAD_CODEC,
            m[0], m[1], m[2], false, false, hook);
        return new ClassPlan(
            MOJANG_CUSTOM_PACKET_PAYLOAD, m[0],
            Collections.singletonList(rh), Collections.<InjectField>emptyList());
    }

    static ClassPlan resolveServerGameCustomPayloadPlan(SymbolTable symbols) {
        String[] m = resolveMappedMethod(
            symbols, MOJANG_SERVER_GAME_PACKET_LISTENER, "handleCustomPayload", DESC_HANDLE_CUSTOM_PAYLOAD);
        if (m == null) {
            return null;
        }
        MethodHook hook = MethodHook.head(
            m[1], m[2],
            BRIDGE_CLASS, "onNetC2SWithListener", "(Ljava/lang/Object;Ljava/lang/Object;)V",
            Arg.ALOAD_0, Arg.ALOAD_1);
        ResolvedHook rh = new ResolvedHook(
            MOJANG_SERVER_GAME_PACKET_LISTENER, "handleCustomPayload", DESC_HANDLE_CUSTOM_PAYLOAD,
            m[0], m[1], m[2], false, false, hook);
        return new ClassPlan(
            MOJANG_SERVER_GAME_PACKET_LISTENER, m[0],
            Collections.singletonList(rh), Collections.<InjectField>emptyList());
    }

    static ClassPlan resolveClientCommonCustomPayloadPlan(SymbolTable symbols) {
        String[] m = resolveMappedMethod(
            symbols, MOJANG_CLIENT_COMMON_PACKET_LISTENER, "handleCustomPayload", DESC_HANDLE_CLIENTBOUND_CUSTOM_PAYLOAD);
        if (m == null) {
            return null;
        }
        MethodHook hook = MethodHook.headVeto(
            m[1], m[2],
            BRIDGE_CLASS, "onNetS2C", "(Ljava/lang/Object;Ljava/lang/Object;)Z",
            Arg.ALOAD_0, Arg.ALOAD_1);
        ResolvedHook rh = new ResolvedHook(
            MOJANG_CLIENT_COMMON_PACKET_LISTENER, "handleCustomPayload", DESC_HANDLE_CLIENTBOUND_CUSTOM_PAYLOAD,
            m[0], m[1], m[2], false, true, hook);
        return new ClassPlan(
            MOJANG_CLIENT_COMMON_PACKET_LISTENER, m[0],
            Collections.singletonList(rh), Collections.<InjectField>emptyList());
    }

    static ClassPlan resolveSectionCompilerPlan(SymbolTable symbols) {
        String[] compile = resolveMappedMethod(
            symbols, MOJANG_SECTION_COMPILER, "compile", DESC_SECTION_COMPILE);
        if (compile == null) {
            return null;
        }
        String[] renderLiquid = resolveMappedMethod(
            symbols, MOJANG_BLOCK_RENDER_DISPATCHER, "renderLiquid", DESC_RENDER_LIQUID);
        String[] renderBatched = resolveMappedMethod(
            symbols, MOJANG_BLOCK_RENDER_DISPATCHER, "renderBatched", DESC_RENDER_BATCHED);
        String[] buildMesh = resolveMappedMethod(
            symbols, MOJANG_BUFFER_BUILDER, "build", DESC_BUFFER_BUILDER_BUILD);
        if (renderLiquid == null || renderBatched == null || buildMesh == null) {
            return null;
        }
        List<ResolvedHook> hooks = new ArrayList<ResolvedHook>(3);
        hooks.add(new ResolvedHook(
            MOJANG_SECTION_COMPILER, "compile", DESC_SECTION_COMPILE,
            compile[0], compile[1], compile[2], false, true,
            MethodHook.redirectInvoke(
                compile[1], compile[2],
                renderLiquid[0], renderLiquid[1], renderLiquid[2],
                BRIDGE_CLASS, "redirectSectionRenderLiquid",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V")));
        hooks.add(new ResolvedHook(
            MOJANG_SECTION_COMPILER, "compile", DESC_SECTION_COMPILE,
            compile[0], compile[1], compile[2], false, true,
            MethodHook.redirectInvoke(
                compile[1], compile[2],
                renderBatched[0], renderBatched[1], renderBatched[2],
                BRIDGE_CLASS, "redirectSectionRenderBatched",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;ZLjava/lang/Object;)V")));
        hooks.add(new ResolvedHook(
            MOJANG_SECTION_COMPILER, "compile", DESC_SECTION_COMPILE,
            compile[0], compile[1], compile[2], false, true,
            MethodHook.redirectInvoke(
                compile[1], compile[2],
                buildMesh[0], buildMesh[1], buildMesh[2],
                BRIDGE_CLASS, "redirectSectionBuildMesh",
                "(Ljava/lang/Object;)Ljava/lang/Object;")));
        return new ClassPlan(
            MOJANG_SECTION_COMPILER, compile[0], hooks, Collections.<InjectField>emptyList());
    }

    static ClassPlan resolveVertexBufferPlan(SymbolTable symbols) {
        String[] upload = resolveMappedMethod(
            symbols, MOJANG_VERTEX_BUFFER, "upload", DESC_VERTEX_BUFFER_UPLOAD);
        String[] close = resolveMappedMethod(
            symbols, MOJANG_VERTEX_BUFFER, "close", "()V");
        if (upload == null || close == null || !upload[0].equals(close[0])) {
            return null;
        }
        List<ResolvedHook> hooks = new ArrayList<ResolvedHook>(3);
        hooks.add(new ResolvedHook(
            MOJANG_VERTEX_BUFFER, "upload", DESC_VERTEX_BUFFER_UPLOAD,
            upload[0], upload[1], upload[2], false, true,
            MethodHook.head(
                upload[1], upload[2],
                BRIDGE_CLASS, "onVertexBufferUploadHead",
                "(Ljava/lang/Object;Ljava/lang/Object;)V",
                Arg.ALOAD_0, Arg.ALOAD_1)));
        hooks.add(new ResolvedHook(
            MOJANG_VERTEX_BUFFER, "upload", DESC_VERTEX_BUFFER_UPLOAD,
            upload[0], upload[1], upload[2], false, true,
            MethodHook.tail(
                upload[1], upload[2],
                BRIDGE_CLASS, "onVertexBufferUploadTail",
                "(Ljava/lang/Object;)V",
                Arg.ALOAD_0)));
        hooks.add(new ResolvedHook(
            MOJANG_VERTEX_BUFFER, "close", "()V",
            close[0], close[1], close[2], false, true,
            MethodHook.head(
                close[1], close[2],
                BRIDGE_CLASS, "onVertexBufferClose",
                "(Ljava/lang/Object;)V",
                Arg.ALOAD_0)));
        return new ClassPlan(
            MOJANG_VERTEX_BUFFER, upload[0], hooks, Collections.<InjectField>emptyList());
    }

    static ClassPlan resolveBlockPlayerDestroyPlan(SymbolTable symbols) {
        // Guard static Block.dropResources rather than Block.playerDestroy so mining statistics
        // (Stats.BLOCK_MINED) and food exhaustion still run when vanilla drops are suppressed.
        String[] m = resolveMappedMethod(symbols, MOJANG_BLOCK, "dropResources", DESC_BLOCK_DROP_RESOURCES);
        if (m == null) {
            return null;
        }
        MethodHook hook = MethodHook.headVeto(
            m[1], m[2],
            BRIDGE_CLASS, "shouldSuppressPlayerDestroy", "(Ljava/lang/Object;Ljava/lang/Object;I)Z",
            Arg.ALOAD_1, Arg.ALOAD_2, MC_VER_ARG);
        ResolvedHook rh = new ResolvedHook(
            MOJANG_BLOCK, "dropResources", DESC_BLOCK_DROP_RESOURCES,
            m[0], m[1], m[2], false, false, hook);
        return new ClassPlan(
            MOJANG_BLOCK, m[0],
            Collections.singletonList(rh), Collections.<InjectField>emptyList());
    }

    private static void putSupplemental(
        Map<String, ClassPlan> extraByRt,
        Map<String, ClassPlan> extraByMj,
        Map<String, ClassPlan> byRt,
        Map<String, ClassPlan> auxByRt,
        ClassPlan cp
    ) {
        if (cp != null && !byRt.containsKey(cp.runtimeOwner())
                && !auxByRt.containsKey(cp.runtimeOwner())
                && !extraByRt.containsKey(cp.runtimeOwner())) {
            extraByRt.put(cp.runtimeOwner(), cp);
            extraByMj.put(cp.mojangOwner(), cp);
        }
    }

    static ClassPlan resolveLivingEntityHurtPlan(SymbolTable symbols) {
        if (symbols == null) {
            return null;
        }
        String rtOwner = symbols.findClass(MOJANG_LIVING_ENTITY);
        if (rtOwner == null || rtOwner.isEmpty()) {
            return null;
        }
        SymbolTable.Entry entry = symbols.findMethod(MOJANG_LIVING_ENTITY, "hurt", DESC_LIVING_HURT);
        if (entry == null || entry.name() == null || entry.name().isEmpty()) {
            return null;
        }
        String rtDesc = (entry.desc() != null && !entry.desc().isEmpty())
            ? entry.desc()
            : remapDescriptorStrict(DESC_LIVING_HURT, symbols);
        if (!isSingleRefFloatBoolDesc(rtDesc)) {
            return null;
        }
        MethodHook hook = MethodHook.headVeto(
            entry.name(), rtDesc,
            BRIDGE_CLASS, COMBAT_DAMAGE_METHOD, COMBAT_DAMAGE_DESC,
            Arg.ALOAD_0, Arg.ALOAD_1, Arg.FLOAD_2
        );
        ResolvedHook rh = new ResolvedHook(
            MOJANG_LIVING_ENTITY, "hurt", DESC_LIVING_HURT,
            rtOwner, entry.name(), rtDesc,
            false, false, hook
        );
        return new ClassPlan(
            MOJANG_LIVING_ENTITY, rtOwner,
            Collections.singletonList(rh),
            Collections.<InjectField>emptyList()
        );
    }

    /**
     * Idempotently applies the {@code LivingEntity.hurt(DamageSource, float)Z} {@code HEAD_VETO}
     * hook targeting {@code MarrowBridge.onCombatDamage(Object, Object, float)} using {@code symbols}.
     *
     * @return patched classfile bytes, or {@code null} when unmapped, unmatched, or already patched.
     */
    public static byte[] patchLivingEntityHurt(byte[] classBytes, SymbolTable symbols) {
        if (classBytes == null || symbols == null) {
            return null;
        }
        ClassPlan cp = resolveLivingEntityHurtPlan(symbols);
        return cp == null ? null : cp.patch(classBytes);
    }

    /**
     * Idempotently applies the {@code LivingEntity.hurt} {@code HEAD_VETO} hook for an explicit
     * runtime method name and {@code (L...;F)Z} descriptor.
     *
     * @return patched classfile bytes, or {@code null} when invalid, unmatched, or already patched.
     */
    public static byte[] patchLivingEntityHurt(byte[] classBytes, String methodName, String methodDesc) {
        if (classBytes == null || methodName == null || methodName.isEmpty()
            || !isSingleRefFloatBoolDesc(methodDesc)) {
            return null;
        }
        MethodHook hook = MethodHook.headVeto(
            methodName, methodDesc,
            BRIDGE_CLASS, COMBAT_DAMAGE_METHOD, COMBAT_DAMAGE_DESC,
            Arg.ALOAD_0, Arg.ALOAD_1, Arg.FLOAD_2
        );
        ResolvedHook rh = new ResolvedHook(
            MOJANG_LIVING_ENTITY, "hurt", DESC_LIVING_HURT,
            MOJANG_LIVING_ENTITY, methodName, methodDesc,
            false, false, hook
        );
        ClassPlan cp = new ClassPlan(
            MOJANG_LIVING_ENTITY, MOJANG_LIVING_ENTITY,
            Collections.singletonList(rh),
            Collections.<InjectField>emptyList()
        );
        return cp.patch(classBytes);
    }

    /**
     * Idempotently prepends the {@code oldLighting == false} bypass prologue
     * ({@code if (MarrowBridge.isShaderDisableOldLighting()) return 1.0f;}) to
     * {@code ClientLevel.getShade(Direction, boolean)F} resolved via {@code symbols}.
     *
     * @return patched classfile bytes, or {@code null} when unmapped, unmatched, or already patched.
     */
    public static byte[] patchClientLevelGetShade(byte[] classBytes, SymbolTable symbols) {
        if (classBytes == null || symbols == null) {
            return null;
        }
        String[] target = resolveClientLevelGetShade(symbols);
        return target == null ? null : patchClientLevelGetShade(classBytes, target[0], target[1]);
    }

    /**
     * Idempotently prepends the 8-byte {@code oldLighting == false} bypass prologue
     * ({@code invokestatic MarrowBridge.isShaderDisableOldLighting()Z; ifeq +5; fconst_1; freturn})
     * to {@code ClientLevel.getShade} for an explicit runtime method name and {@code (L...;Z)F} descriptor.
     *
     * @return patched classfile bytes, or {@code null} when invalid, unmatched, or already patched.
     */
    public static byte[] patchClientLevelGetShade(byte[] classBytes, String methodName, String methodDesc) {
        if (classBytes == null || methodName == null || methodName.isEmpty()
            || !isSingleRefBoolFloatDesc(methodDesc)) {
            return null;
        }
        return patchFloatReturnOneWhenOldLightingDisabled(
            classBytes, new String[] { methodName }, new String[] { methodDesc });
    }

    private static String[] resolveClientLevelGetShade(SymbolTable symbols) {
        if (symbols == null) {
            return null;
        }
        SymbolTable.Entry entry = symbols.findMethod(
            MOJANG_CLIENT_LEVEL, GET_SHADE_METHOD, DESC_CLIENT_LEVEL_GET_SHADE);
        if (entry == null || entry.name() == null || entry.name().isEmpty()) {
            return null;
        }
        String rtDesc = (entry.desc() != null && !entry.desc().isEmpty())
            ? entry.desc()
            : remapDescriptorStrict(DESC_CLIENT_LEVEL_GET_SHADE, symbols);
        if (!isSingleRefBoolFloatDesc(rtDesc)) {
            return null;
        }
        return new String[] { entry.name(), rtDesc };
    }

    private static boolean isSingleRefFloatBoolDesc(String desc) {
        return desc != null
            && desc.length() > 6
            && desc.startsWith("(L")
            && desc.endsWith(";F)Z")
            && desc.indexOf(';') == desc.length() - 4;
    }

    private static boolean isSingleRefBoolFloatDesc(String desc) {
        return desc != null
            && desc.length() > 6
            && desc.startsWith("(L")
            && desc.endsWith(";Z)F")
            && desc.indexOf(';') == desc.length() - 4;
    }

    private static boolean isSingleRefCompletableFutureDesc(String desc) {
        if (desc == null || !desc.startsWith("(L") || !desc.endsWith(DESC_COMPLETABLE_FUTURE_RET)) {
            return false;
        }
        int semi = desc.indexOf(';');
        return semi > 2 && semi == desc.length() - DESC_COMPLETABLE_FUTURE_RET.length();
    }

    /**
     * Resolves an optional idempotent client-only auxiliary {@link ClassPlan} for
     * {@code SectionRenderDispatcher$RenderSection$RebuildTask} lifecycle notifications
     * ({@code doTask} start, {@code CompletableFuture} return completion, synchronous throw
     * completion, and optional {@code cancel} exit), or {@code null} when {@code doTask} is
     * unmapped.
     */
    static ClassPlan resolveRebuildTaskPlan(SymbolTable symbols) {
        if (symbols == null) {
            return null;
        }
        String rtOwner = symbols.findClass(MOJANG_SECTION_REBUILD_TASK);
        if (rtOwner == null || rtOwner.isEmpty()) {
            return null;
        }
        SymbolTable.Entry doEntry = symbols.findMethod(
            MOJANG_SECTION_REBUILD_TASK, REBUILD_DO_TASK_METHOD, DESC_REBUILD_DO_TASK);
        if (doEntry == null || doEntry.name() == null || doEntry.name().isEmpty()) {
            return null;
        }
        String doRtDesc = (doEntry.desc() != null && !doEntry.desc().isEmpty())
            ? doEntry.desc()
            : remapDescriptorStrict(DESC_REBUILD_DO_TASK, symbols);
        if (!isSingleRefCompletableFutureDesc(doRtDesc)) {
            return null;
        }
        String cancelRtName = null;
        SymbolTable.Entry cancelEntry = symbols.findMethod(
            MOJANG_SECTION_REBUILD_TASK, REBUILD_CANCEL_METHOD, DESC_REBUILD_CANCEL);
        if (cancelEntry != null && cancelEntry.name() != null && !cancelEntry.name().isEmpty()) {
            String cancelRtDesc = (cancelEntry.desc() != null && !cancelEntry.desc().isEmpty())
                ? cancelEntry.desc()
                : DESC_REBUILD_CANCEL;
            if (DESC_REBUILD_CANCEL.equals(cancelRtDesc)) {
                cancelRtName = cancelEntry.name();
            }
        }
        return new ClassPlan(
            MOJANG_SECTION_REBUILD_TASK,
            rtOwner,
            Collections.<ResolvedHook>emptyList(),
            Collections.<InjectField>emptyList(),
            null, null, null, null,
            doEntry.name(), doRtDesc, cancelRtName
        );
    }

    /**
     * Idempotently instruments {@code SectionRenderDispatcher$RenderSection$RebuildTask} resolved
     * via {@code symbols} to notify {@link com.marrow.bridge.VesselRuntime} on {@code doTask}
     * entry, terminal {@code CompletableFuture} completion, synchronous exception, and optional
     * {@code cancel} exit.
     *
     * @return patched classfile bytes, or {@code null} when unmapped, unmatched, invalid, or
     *     already patched.
     */
    public static byte[] patchSectionRebuildTask(byte[] classBytes, SymbolTable symbols) {
        if (classBytes == null || symbols == null) {
            return null;
        }
        ClassPlan cp = resolveRebuildTaskPlan(symbols);
        return cp == null ? null : cp.patch(classBytes);
    }

    /**
     * Idempotently instruments {@code RebuildTask.doTask} (and optionally {@code cancel()V}) for
     * explicit runtime names and a {@code (L...;)Ljava/util/concurrent/CompletableFuture;}
     * {@code doTask} descriptor. Never instruments {@code cancel} unless {@code doTask} is also
     * present and instrumented (so pre-start cancellation cannot unblock an active worker).
     *
     * @return patched classfile bytes, or {@code null} when invalid, unmatched, or already patched.
     */
    public static byte[] patchSectionRebuildTask(
        byte[] classBytes,
        String doTaskName,
        String doTaskDesc,
        String cancelName
    ) {
        if (classBytes == null || classBytes.length < 24 || readU32(classBytes, 0) != 0xCAFEBABE) {
            return null;
        }
        if (doTaskName == null || doTaskName.isEmpty() || !isSingleRefCompletableFutureDesc(doTaskDesc)) {
            return null;
        }
        String resolvedCancel = (cancelName != null && !cancelName.isEmpty()) ? cancelName : null;
        if (!hasSafeInstanceMethodCode(classBytes, doTaskName, doTaskDesc)) {
            return null;
        }
        if (resolvedCancel != null && !hasSafeInstanceMethodCode(classBytes, resolvedCancel, DESC_REBUILD_CANCEL)) {
            resolvedCancel = null;
        }
        boolean doHasStarted = methodInvokesStatic(
            classBytes, doTaskName, doTaskDesc,
            VESSEL_RUNTIME_CLASS, SECTION_TASK_STARTED_METHOD, SECTION_TASK_NOTIFY_DESC);
        boolean doHasReturn = methodInvokesStatic(
            classBytes, doTaskName, doTaskDesc,
            VESSEL_RUNTIME_CLASS, SECTION_TASK_RETURN_METHOD, SECTION_TASK_RETURN_DESC);
        boolean doHasCompleted = methodInvokesStatic(
            classBytes, doTaskName, doTaskDesc,
            VESSEL_RUNTIME_CLASS, SECTION_TASK_COMPLETED_METHOD, SECTION_TASK_NOTIFY_DESC);
        boolean doAlready = doHasStarted || doHasReturn || doHasCompleted;
        if (doAlready && !doHasStarted) {
            return null;
        }
        boolean cancelAlready = resolvedCancel != null && methodInvokesStatic(
            classBytes, resolvedCancel, DESC_REBUILD_CANCEL,
            VESSEL_RUNTIME_CLASS, SECTION_TASK_CANCELLED_METHOD, SECTION_TASK_NOTIFY_DESC);
        boolean patchDo = !doAlready;
        boolean patchCancel = resolvedCancel != null && !cancelAlready;
        if (!patchDo && !patchCancel) {
            return null;
        }

        List<MethodHook> hooks = new ArrayList<MethodHook>(3);
        if (patchDo) {
            hooks.add(MethodHook.head(
                doTaskName, doTaskDesc,
                VESSEL_RUNTIME_CLASS, SECTION_TASK_STARTED_METHOD, SECTION_TASK_NOTIFY_DESC,
                Arg.ALOAD_0));
            // Insert an equal-width (4 B) TAIL snippet before every areturn so ClassFilePatcherV2
            // handles branch/switch remapping, max_stack, and local-0 StackMapTable pinning;
            // finalizeSectionRebuildTaskBytecode retargets each TAIL invokestatic in place to
            // onSectionTaskReturn(CompletableFuture, Object)CompletableFuture and appends the
            // catch-all exception handler.
            hooks.add(MethodHook.tail(
                doTaskName, doTaskDesc,
                VESSEL_RUNTIME_CLASS, SECTION_TASK_COMPLETED_METHOD, SECTION_TASK_NOTIFY_DESC,
                Arg.ALOAD_0));
        }
        if (patchCancel) {
            hooks.add(MethodHook.tail(
                resolvedCancel, DESC_REBUILD_CANCEL,
                VESSEL_RUNTIME_CLASS, SECTION_TASK_CANCELLED_METHOD, SECTION_TASK_NOTIFY_DESC,
                Arg.ALOAD_0));
        }

        final byte[] step1;
        try {
            step1 = ClassFilePatcherV2.patch(classBytes, hooks);
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (step1 == null) {
            return null;
        }
        return finalizeSectionRebuildTaskBytecode(
            step1,
            patchDo ? doTaskName : null,
            doTaskDesc,
            patchCancel ? resolvedCancel : null
        );
    }

    private static boolean hasSafeInstanceMethodCode(byte[] b, String methodName, String methodDesc) {
        int cpCount = readU16(b, 8);
        if (cpCount < 1) {
            return false;
        }
        String[] utf8ByIdx = new String[cpCount];
        int pos = 10;
        for (int i = 1; i < cpCount; i++) {
            if (pos >= b.length) {
                return false;
            }
            int tag = b[pos++] & 0xFF;
            switch (tag) {
                case 1: {
                    if (pos + 2 > b.length) {
                        return false;
                    }
                    int len = readU16(b, pos);
                    pos += 2;
                    if (len > b.length - pos) {
                        return false;
                    }
                    utf8ByIdx[i] = new String(b, pos, len, java.nio.charset.StandardCharsets.UTF_8);
                    pos += len;
                    break;
                }
                case 3:
                case 4:
                case 9:
                case 10:
                case 11:
                case 12:
                case 17:
                case 18:
                    if (pos + 4 > b.length) {
                        return false;
                    }
                    pos += 4;
                    break;
                case 5:
                case 6:
                    if (i + 1 >= cpCount || pos + 8 > b.length) {
                        return false;
                    }
                    pos += 8;
                    i++;
                    break;
                case 7:
                case 8:
                case 16:
                case 19:
                case 20:
                    if (pos + 2 > b.length) {
                        return false;
                    }
                    pos += 2;
                    break;
                case 15:
                    if (pos + 3 > b.length) {
                        return false;
                    }
                    pos += 3;
                    break;
                default:
                    return false;
            }
        }
        if (pos + 8 > b.length) {
            return false;
        }
        pos += 6;
        int ifCount = readU16(b, pos);
        pos += 2;
        if (ifCount * 2 > b.length - pos) {
            return false;
        }
        pos += ifCount * 2;
        if (pos + 2 > b.length) {
            return false;
        }
        int fieldCount = readU16(b, pos);
        pos += 2;
        for (int i = 0; i < fieldCount; i++) {
            if (pos + 8 > b.length) {
                return false;
            }
            pos = skipClassAttributesChecked(b, pos + 6);
            if (pos < 0) {
                return false;
            }
        }
        if (pos + 2 > b.length) {
            return false;
        }
        int methodCount = readU16(b, pos);
        pos += 2;
        for (int i = 0; i < methodCount; i++) {
            if (pos + 8 > b.length) {
                return false;
            }
            int flags = readU16(b, pos);
            int nameIdx = readU16(b, pos + 2);
            int descIdx = readU16(b, pos + 4);
            int attrCount = readU16(b, pos + 6);
            String mn = (nameIdx > 0 && nameIdx < cpCount) ? utf8ByIdx[nameIdx] : null;
            String md = (descIdx > 0 && descIdx < cpCount) ? utf8ByIdx[descIdx] : null;
            if ((flags & 0x0508) == 0 && methodName.equals(mn) && methodDesc.equals(md)) {
                int ap = pos + 8;
                for (int a = 0; a < attrCount; a++) {
                    if (ap + 6 > b.length) {
                        return false;
                    }
                    int aNameIdx = readU16(b, ap);
                    int aLen = readU32(b, ap + 2);
                    int aBody = ap + 6;
                    if (aLen < 0 || aLen > b.length - aBody) {
                        return false;
                    }
                    String an = (aNameIdx > 0 && aNameIdx < cpCount) ? utf8ByIdx[aNameIdx] : null;
                    if ("Code".equals(an)) {
                        if (aLen < 12) {
                            return false;
                        }
                        int codeLen = readU32(b, aBody + 4);
                        int codeOff = aBody + 8;
                        if (codeLen <= 0 || codeLen > aLen - 12 || codeLen > MAX_U2) {
                            return false;
                        }
                        for (int pc = 0; pc < codeLen; ) {
                            int op = b[codeOff + pc] & 0xFF;
                            int step = skyInstrLength(b, codeOff, pc, codeLen);
                            if (step <= 0 || step > codeLen - pc || writesLocalZero(b, codeOff, pc, op)) {
                                return false;
                            }
                            pc += step;
                        }
                        return true;
                    }
                    ap = aBody + aLen;
                }
                return false;
            }
            pos = skipClassAttributesChecked(b, pos + 6);
            if (pos < 0) {
                return false;
            }
        }
        return false;
    }

    private static boolean writesLocalZero(byte[] b, int codeOff, int pc, int op) {
        if (op == 0x3B || op == 0x3F || op == 0x43 || op == 0x47 || op == 0x4B) {
            return true;
        }
        if ((op >= 0x36 && op <= 0x3A) || op == 0x84) {
            return (b[codeOff + pc + 1] & 0xFF) == 0;
        }
        if (op == 0xC4) {
            int sub = b[codeOff + pc + 1] & 0xFF;
            if ((sub >= 0x36 && sub <= 0x3A) || sub == 0x84) {
                return readU16(b, codeOff + pc + 2) == 0;
            }
        }
        return false;
    }

    private static final class CpAppender {
        final String[] utf8ByIdx;
        final int[] classNameByIdx;
        final int[] refTagByIdx;
        final int[] refClassByIdx;
        final int[] refNatByIdx;
        final int[] natNameByIdx;
        final int[] natDescByIdx;
        final int origCpCount;
        final java.io.ByteArrayOutputStream extra = new java.io.ByteArrayOutputStream(96);
        final Map<String, Integer> utf8Added = new java.util.HashMap<String, Integer>(8);
        final Map<String, Integer> classAdded = new java.util.HashMap<String, Integer>(4);
        final Map<String, Integer> natAdded = new java.util.HashMap<String, Integer>(8);
        final Map<String, Integer> mrefAdded = new java.util.HashMap<String, Integer>(8);
        int nextIdx;

        CpAppender(
            int origCpCount,
            String[] utf8ByIdx,
            int[] classNameByIdx,
            int[] refTagByIdx,
            int[] refClassByIdx,
            int[] refNatByIdx,
            int[] natNameByIdx,
            int[] natDescByIdx
        ) {
            this.origCpCount = origCpCount;
            this.nextIdx = origCpCount;
            this.utf8ByIdx = utf8ByIdx;
            this.classNameByIdx = classNameByIdx;
            this.refTagByIdx = refTagByIdx;
            this.refClassByIdx = refClassByIdx;
            this.refNatByIdx = refNatByIdx;
            this.natNameByIdx = natNameByIdx;
            this.natDescByIdx = natDescByIdx;
        }

        int ensureUtf8(String value) {
            for (int i = 1; i < origCpCount; i++) {
                if (value.equals(utf8ByIdx[i])) {
                    return i;
                }
            }
            Integer ex = utf8Added.get(value);
            if (ex != null) {
                return ex.intValue();
            }
            if (nextIdx >= MAX_U2) {
                return -1;
            }
            int idx = nextIdx++;
            writeUtf8Cp(extra, value);
            utf8Added.put(value, Integer.valueOf(idx));
            return idx;
        }

        int ensureClass(String internalName) {
            for (int i = 1; i < origCpCount; i++) {
                int ni = classNameByIdx[i];
                if (ni > 0 && ni < origCpCount && internalName.equals(utf8ByIdx[ni])) {
                    return i;
                }
            }
            Integer ex = classAdded.get(internalName);
            if (ex != null) {
                return ex.intValue();
            }
            int ui = ensureUtf8(internalName);
            if (ui < 0 || nextIdx >= MAX_U2) {
                return -1;
            }
            int idx = nextIdx++;
            extra.write(7);
            writeU16(extra, ui);
            classAdded.put(internalName, Integer.valueOf(idx));
            return idx;
        }

        int ensureNameAndType(String name, String desc) {
            for (int i = 1; i < origCpCount; i++) {
                int ni = natNameByIdx[i];
                int di = natDescByIdx[i];
                if (ni > 0 && ni < origCpCount && di > 0 && di < origCpCount
                    && name.equals(utf8ByIdx[ni]) && desc.equals(utf8ByIdx[di])) {
                    return i;
                }
            }
            String key = name + '\0' + desc;
            Integer ex = natAdded.get(key);
            if (ex != null) {
                return ex.intValue();
            }
            int ni = ensureUtf8(name);
            int di = ensureUtf8(desc);
            if (ni < 0 || di < 0 || nextIdx >= MAX_U2) {
                return -1;
            }
            int idx = nextIdx++;
            extra.write(12);
            writeU16(extra, ni);
            writeU16(extra, di);
            natAdded.put(key, Integer.valueOf(idx));
            return idx;
        }

        int ensureMethodRef(String owner, String name, String desc) {
            for (int i = 1; i < origCpCount; i++) {
                if (refTagByIdx[i] == 10) {
                    String own = cpClassName(refClassByIdx[i], classNameByIdx, utf8ByIdx);
                    int nat = refNatByIdx[i];
                    if (nat > 0 && nat < origCpCount) {
                        int ni = natNameByIdx[nat];
                        int di = natDescByIdx[nat];
                        if (ni > 0 && ni < origCpCount && di > 0 && di < origCpCount
                            && owner.equals(own) && name.equals(utf8ByIdx[ni]) && desc.equals(utf8ByIdx[di])) {
                            return i;
                        }
                    }
                }
            }
            String key = owner + '\0' + name + '\0' + desc;
            Integer ex = mrefAdded.get(key);
            if (ex != null) {
                return ex.intValue();
            }
            int ci = ensureClass(owner);
            int nat = ensureNameAndType(name, desc);
            if (ci < 0 || nat < 0 || nextIdx >= MAX_U2) {
                return -1;
            }
            int idx = nextIdx++;
            extra.write(10);
            writeU16(extra, ci);
            writeU16(extra, nat);
            mrefAdded.put(key, Integer.valueOf(idx));
            return idx;
        }
    }

    private static byte[] finalizeSectionRebuildTaskBytecode(
        byte[] b,
        String doTaskName,
        String doTaskDesc,
        String cancelName
    ) {
        if (b == null || b.length < 24 || readU32(b, 0) != 0xCAFEBABE) {
            return null;
        }
        int major = readU16(b, 6);
        int origCpCount = readU16(b, 8);
        if (origCpCount < 1) {
            return null;
        }
        String[] utf8ByIdx = new String[origCpCount];
        int[] classNameByIdx = new int[origCpCount];
        int[] refTagByIdx = new int[origCpCount];
        int[] refClassByIdx = new int[origCpCount];
        int[] refNatByIdx = new int[origCpCount];
        int[] natNameByIdx = new int[origCpCount];
        int[] natDescByIdx = new int[origCpCount];
        int pos = 10;
        for (int i = 1; i < origCpCount; i++) {
            if (pos >= b.length) {
                return null;
            }
            int tag = b[pos++] & 0xFF;
            switch (tag) {
                case 1: {
                    if (pos + 2 > b.length) {
                        return null;
                    }
                    int len = readU16(b, pos);
                    pos += 2;
                    if (len > b.length - pos) {
                        return null;
                    }
                    utf8ByIdx[i] = new String(b, pos, len, java.nio.charset.StandardCharsets.UTF_8);
                    pos += len;
                    break;
                }
                case 3:
                case 4:
                case 17:
                case 18:
                    if (pos + 4 > b.length) {
                        return null;
                    }
                    pos += 4;
                    break;
                case 5:
                case 6:
                    if (i + 1 >= origCpCount || pos + 8 > b.length) {
                        return null;
                    }
                    pos += 8;
                    i++;
                    break;
                case 7:
                    if (pos + 2 > b.length) {
                        return null;
                    }
                    classNameByIdx[i] = readU16(b, pos);
                    pos += 2;
                    break;
                case 8:
                case 16:
                case 19:
                case 20:
                    if (pos + 2 > b.length) {
                        return null;
                    }
                    pos += 2;
                    break;
                case 9:
                case 10:
                case 11:
                    if (pos + 4 > b.length) {
                        return null;
                    }
                    refTagByIdx[i] = tag;
                    refClassByIdx[i] = readU16(b, pos);
                    refNatByIdx[i] = readU16(b, pos + 2);
                    pos += 4;
                    break;
                case 12:
                    if (pos + 4 > b.length) {
                        return null;
                    }
                    natNameByIdx[i] = readU16(b, pos);
                    natDescByIdx[i] = readU16(b, pos + 2);
                    pos += 4;
                    break;
                case 15:
                    if (pos + 3 > b.length) {
                        return null;
                    }
                    pos += 3;
                    break;
                default:
                    return null;
            }
        }
        int cpEnd = pos;
        if (pos + 8 > b.length) {
            return null;
        }
        int headerAndFieldsStart = pos;
        int thisClassIdx = readU16(b, pos + 2);
        String thisClassName = cpClassName(thisClassIdx, classNameByIdx, utf8ByIdx);
        if (thisClassName == null || thisClassName.isEmpty()) {
            return null;
        }
        pos += 6;
        int ifCount = readU16(b, pos);
        pos += 2;
        if (ifCount * 2 > b.length - pos) {
            return null;
        }
        pos += ifCount * 2;
        if (pos + 2 > b.length) {
            return null;
        }
        int fieldCount = readU16(b, pos);
        pos += 2;
        for (int i = 0; i < fieldCount; i++) {
            if (pos + 8 > b.length) {
                return null;
            }
            pos = skipClassAttributesChecked(b, pos + 6);
            if (pos < 0) {
                return null;
            }
        }
        if (pos + 2 > b.length) {
            return null;
        }
        int methodsStart = pos;
        int methodCount = readU16(b, pos);
        pos += 2;

        CpAppender cp = new CpAppender(
            origCpCount, utf8ByIdx, classNameByIdx, refTagByIdx, refClassByIdx, refNatByIdx,
            natNameByIdx, natDescByIdx);
        boolean needStackMap = major >= 50;
        java.io.ByteArrayOutputStream methodsOut =
            new java.io.ByteArrayOutputStream(b.length - methodsStart + 96);
        writeU16(methodsOut, methodCount);

        boolean doRewritten = false;
        boolean cancelRewritten = false;
        for (int i = 0; i < methodCount; i++) {
            if (pos + 8 > b.length) {
                return null;
            }
            int mStart = pos;
            int mFlags = readU16(b, pos);
            int mNameIdx = readU16(b, pos + 2);
            int mDescIdx = readU16(b, pos + 4);
            int attrCount = readU16(b, pos + 6);
            String mn = (mNameIdx > 0 && mNameIdx < origCpCount) ? utf8ByIdx[mNameIdx] : null;
            String md = (mDescIdx > 0 && mDescIdx < origCpCount) ? utf8ByIdx[mDescIdx] : null;
            boolean isDo = (mFlags & 0x0508) == 0 && doTaskName != null
                && doTaskName.equals(mn) && doTaskDesc.equals(md);
            boolean isCancel = (mFlags & 0x0508) == 0 && cancelName != null
                && cancelName.equals(mn) && DESC_REBUILD_CANCEL.equals(md);
            if (!isDo && !isCancel) {
                int nextPos = skipClassAttributesChecked(b, pos + 6);
                if (nextPos < 0) {
                    return null;
                }
                methodsOut.write(b, mStart, nextPos - mStart);
                pos = nextPos;
                continue;
            }
            methodsOut.write(b, mStart, 8);
            pos += 8;
            for (int a = 0; a < attrCount; a++) {
                if (pos + 6 > b.length) {
                    return null;
                }
                int aNameIdx = readU16(b, pos);
                int aLen = readU32(b, pos + 2);
                int aBody = pos + 6;
                if (aLen < 0 || aLen > b.length - aBody) {
                    return null;
                }
                String an = (aNameIdx > 0 && aNameIdx < origCpCount) ? utf8ByIdx[aNameIdx] : null;
                if ("Code".equals(an)) {
                    byte[] rewritten = rewriteSectionRebuildTaskCode(
                        b, aBody, aLen, isDo, needStackMap, thisClassIdx, thisClassName, cp);
                    if (rewritten == null) {
                        if (isDo) {
                            return null;
                        }
                        methodsOut.write(b, pos, 6 + aLen);
                    } else {
                        writeU16(methodsOut, aNameIdx);
                        writeU32(methodsOut, rewritten.length);
                        methodsOut.write(rewritten, 0, rewritten.length);
                        if (isDo) {
                            doRewritten = true;
                        } else {
                            cancelRewritten = true;
                        }
                    }
                } else {
                    methodsOut.write(b, pos, 6 + aLen);
                }
                pos = aBody + aLen;
            }
        }
        if (doTaskName != null && !doRewritten) {
            return null;
        }
        if (!doRewritten && !cancelRewritten) {
            return null;
        }
        int classAttrsStart = pos;
        byte[] cpExtraBytes = cp.extra.toByteArray();
        byte[] methodsBytes = methodsOut.toByteArray();
        java.io.ByteArrayOutputStream out =
            new java.io.ByteArrayOutputStream(b.length + cpExtraBytes.length + 96);
        out.write(b, 0, 8);
        writeU16(out, cp.nextIdx);
        out.write(b, 10, cpEnd - 10);
        out.write(cpExtraBytes, 0, cpExtraBytes.length);
        out.write(b, headerAndFieldsStart, methodsStart - headerAndFieldsStart);
        out.write(methodsBytes, 0, methodsBytes.length);
        out.write(b, classAttrsStart, b.length - classAttrsStart);
        return out.toByteArray();
    }

    private static byte[] rewriteSectionRebuildTaskCode(
        byte[] b,
        int body,
        int bodyLen,
        boolean isDoTask,
        boolean needStackMap,
        int thisClassIdx,
        String thisClassName,
        CpAppender cp
    ) {
        if (bodyLen < 12) {
            return null;
        }
        int maxStack = readU16(b, body);
        int maxLocals = readU16(b, body + 2);
        int codeLen = readU32(b, body + 4);
        int codeOff = body + 8;
        int tryStart = isDoTask ? 4 : 0;
        int initialLocals = isDoTask ? 2 : 1;
        if (codeLen <= tryStart || codeLen > bodyLen - 12) {
            return null;
        }
        if (isDoTask) {
            if ((b[codeOff] & 0xFF) != 0x2A || (b[codeOff + 1] & 0xFF) != 0xB8
                || !isMethodRef(b, codeOff + 2, VESSEL_RUNTIME_CLASS,
                    SECTION_TASK_STARTED_METHOD, SECTION_TASK_NOTIFY_DESC,
                    cp.refTagByIdx, cp.refClassByIdx, cp.refNatByIdx,
                    cp.classNameByIdx, cp.natNameByIdx, cp.natDescByIdx, cp.utf8ByIdx)) {
                return null;
            }
        }
        List<Integer> returnHookPcs = new ArrayList<Integer>(8);
        int prev2Op = -1;
        int prevOp = -1;
        int prevPc = -1;
        for (int pc = 0; pc < codeLen; ) {
            int op = b[codeOff + pc] & 0xFF;
            int step = skyInstrLength(b, codeOff, pc, codeLen);
            if (step <= 0 || step > codeLen - pc || writesLocalZero(b, codeOff, pc, op)) {
                return null;
            }
            if ((isDoTask && op == 0xB0) || (!isDoTask && op == 0xB1)) {
                String expectedMethod =
                    isDoTask ? SECTION_TASK_COMPLETED_METHOD : SECTION_TASK_CANCELLED_METHOD;
                if (prev2Op != 0x2A || prevOp != 0xB8 || prevPc < tryStart + 1
                    || !isMethodRef(b, codeOff + prevPc + 1, VESSEL_RUNTIME_CLASS,
                        expectedMethod, SECTION_TASK_NOTIFY_DESC,
                        cp.refTagByIdx, cp.refClassByIdx, cp.refNatByIdx,
                        cp.classNameByIdx, cp.natNameByIdx, cp.natDescByIdx, cp.utf8ByIdx)) {
                    return null;
                }
                returnHookPcs.add(Integer.valueOf(prevPc));
            }
            prev2Op = prevOp;
            prevOp = op;
            prevPc = pc;
            pc += step;
        }

        // Split [tryStart, codeLen) around every injected 5-byte return sequence
        // (aload_0; invokestatic; (a)return) so exceptions rethrown from a return hook
        // do not re-enter the catch-all handler and notify listeners twice.
        int[] protectedRanges = new int[(returnHookPcs.size() + 1) * 2];
        int rangeCount = 0;
        int rangeCursor = tryStart;
        for (int i = 0; i < returnHookPcs.size(); i++) {
            int rpc = returnHookPcs.get(i).intValue();
            int hookStart = rpc - 1;
            int hookEnd = rpc + 4;
            if (hookStart > rangeCursor) {
                protectedRanges[rangeCount * 2] = rangeCursor;
                protectedRanges[rangeCount * 2 + 1] = hookStart;
                rangeCount++;
            }
            if (hookEnd > rangeCursor) {
                rangeCursor = hookEnd;
            }
        }
        if (rangeCursor < codeLen) {
            protectedRanges[rangeCount * 2] = rangeCursor;
            protectedRanges[rangeCount * 2 + 1] = codeLen;
            rangeCount++;
        }

        int exPos = codeOff + codeLen;
        if (exPos + 2 > body + bodyLen) {
            return null;
        }
        int exCount = readU16(b, exPos);
        if (exPos + 2 + exCount * 8 + 2 > body + bodyLen) {
            return null;
        }
        if (rangeCount == 0) {
            return isDoTask ? null : Arrays.copyOfRange(b, body, body + bodyLen);
        }
        if (rangeCount > MAX_U2 - exCount) {
            return null;
        }

        int exSlot = Math.max(maxLocals, initialLocals);
        if (exSlot >= MAX_U2) {
            return null;
        }
        int handlerLen = exSlot <= 255 ? 9 : 13;
        if (codeLen > MAX_U2 - handlerLen) {
            return null;
        }
        int subPos = exPos + 2 + exCount * 8;
        int subCount = readU16(b, subPos);
        int handlerPc = codeLen;

        // Validate existing sub-attributes and locate StackMapTable before mutating CP.
        int smtAttrOffset = -1;
        int smtAttrLen = -1;
        int smtLastPc = -2;
        int smtOrigCount = 0;
        int scan = subPos + 2;
        int bodyEnd = body + bodyLen;
        for (int s = 0; s < subCount; s++) {
            if (scan + 6 > bodyEnd) {
                return null;
            }
            int sNameIdx = readU16(b, scan);
            int sLen = readU32(b, scan + 2);
            int sBody = scan + 6;
            if (sLen < 0 || sLen > bodyEnd - sBody) {
                return null;
            }
            String sName = (sNameIdx > 0 && sNameIdx < cp.origCpCount) ? cp.utf8ByIdx[sNameIdx] : null;
            if (needStackMap && "StackMapTable".equals(sName)) {
                if (smtAttrOffset >= 0 || sLen < 2) {
                    return null;
                }
                smtOrigCount = readU16(b, sBody);
                if (smtOrigCount >= MAX_U2) {
                    return null;
                }
                smtLastPc = inspectStackMapTableForThis(
                    b, sBody, sLen, thisClassName, cp.classNameByIdx, cp.utf8ByIdx,
                    initialLocals, handlerPc);
                if (smtLastPc == -1) {
                    return null;
                }
                smtAttrOffset = scan;
                smtAttrLen = sLen;
            }
            scan = sBody + sLen;
        }
        if (scan != bodyEnd) {
            return null;
        }
        if (needStackMap && smtAttrOffset < 0 && subCount >= MAX_U2) {
            return null;
        }
        int frameDelta = smtLastPc == -2 ? handlerPc : (handlerPc - smtLastPc - 1);
        if (needStackMap && (frameDelta < 0 || frameDelta > MAX_U2)) {
            return null;
        }

        int handlerMrIdx = cp.ensureMethodRef(
            VESSEL_RUNTIME_CLASS,
            isDoTask ? SECTION_TASK_COMPLETED_METHOD : SECTION_TASK_CANCELLED_METHOD,
            SECTION_TASK_NOTIFY_DESC);
        if (handlerMrIdx < 0) {
            return null;
        }
        int returnMrIdx = -1;
        if (isDoTask && !returnHookPcs.isEmpty()) {
            returnMrIdx = cp.ensureMethodRef(
                VESSEL_RUNTIME_CLASS, SECTION_TASK_RETURN_METHOD, SECTION_TASK_RETURN_DESC);
            if (returnMrIdx < 0) {
                return null;
            }
        }
        int throwableClsIdx = -1;
        int smtUtfIdx = -1;
        if (needStackMap) {
            throwableClsIdx = cp.ensureClass(JAVA_LANG_THROWABLE);
            if (throwableClsIdx < 0) {
                return null;
            }
            if (smtAttrOffset < 0) {
                smtUtfIdx = cp.ensureUtf8("StackMapTable");
                if (smtUtfIdx < 0) {
                    return null;
                }
            }
        }

        byte[] patchedCode = new byte[codeLen];
        System.arraycopy(b, codeOff, patchedCode, 0, codeLen);
        if (isDoTask) {
            for (int i = 0; i < returnHookPcs.size(); i++) {
                int rpc = returnHookPcs.get(i).intValue();
                patchedCode[rpc + 1] = (byte) ((returnMrIdx >>> 8) & 0xFF);
                patchedCode[rpc + 2] = (byte) (returnMrIdx & 0xFF);
            }
        }

        byte[] handler;
        if (exSlot <= 255) {
            handler = new byte[] {
                (byte) 0x3A, (byte) exSlot,
                (byte) 0x2A,
                (byte) 0xB8, (byte) ((handlerMrIdx >>> 8) & 0xFF), (byte) (handlerMrIdx & 0xFF),
                (byte) 0x19, (byte) exSlot,
                (byte) 0xBF
            };
        } else {
            handler = new byte[] {
                (byte) 0xC4, (byte) 0x3A, (byte) ((exSlot >>> 8) & 0xFF), (byte) (exSlot & 0xFF),
                (byte) 0x2A,
                (byte) 0xB8, (byte) ((handlerMrIdx >>> 8) & 0xFF), (byte) (handlerMrIdx & 0xFF),
                (byte) 0xC4, (byte) 0x19, (byte) ((exSlot >>> 8) & 0xFF), (byte) (exSlot & 0xFF),
                (byte) 0xBF
            };
        }

        // full_frame (1 + 2 + 2 + 3 + 2 + 3 = 13 B): locals=[this], stack=[Throwable].
        java.io.ByteArrayOutputStream out =
            new java.io.ByteArrayOutputStream(bodyLen + handler.length + rangeCount * 8 + 24);
        writeU16(out, Math.max(maxStack, 1));
        writeU16(out, exSlot + 1);
        writeU32(out, codeLen + handler.length);
        out.write(patchedCode, 0, codeLen);
        out.write(handler, 0, handler.length);

        writeU16(out, exCount + rangeCount);
        if (exCount > 0) {
            out.write(b, exPos + 2, exCount * 8);
        }
        for (int i = 0; i < rangeCount; i++) {
            writeU16(out, protectedRanges[i * 2]);
            writeU16(out, protectedRanges[i * 2 + 1]);
            writeU16(out, handlerPc);
            writeU16(out, 0);
        }

        boolean appendNewSmt = needStackMap && smtAttrOffset < 0;
        writeU16(out, subCount + (appendNewSmt ? 1 : 0));
        scan = subPos + 2;
        for (int s = 0; s < subCount; s++) {
            int sLen = readU32(b, scan + 2);
            if (scan == smtAttrOffset) {
                writeU16(out, readU16(b, scan));
                writeU32(out, smtAttrLen + 13);
                writeU16(out, smtOrigCount + 1);
                if (smtAttrLen > 2) {
                    out.write(b, scan + 8, smtAttrLen - 2);
                }
                writeFullCatchThisFrame(out, frameDelta, thisClassIdx, throwableClsIdx);
            } else {
                out.write(b, scan, 6 + sLen);
            }
            scan += 6 + sLen;
        }
        if (appendNewSmt) {
            writeU16(out, smtUtfIdx);
            writeU32(out, 15);
            writeU16(out, 1);
            writeFullCatchThisFrame(out, frameDelta, thisClassIdx, throwableClsIdx);
        }
        return out.toByteArray();
    }

    private static void writeFullCatchThisFrame(
        java.io.ByteArrayOutputStream out,
        int offsetDelta,
        int thisClassIdx,
        int throwableClsIdx
    ) {
        out.write(255);
        writeU16(out, offsetDelta);
        writeU16(out, 1);
        out.write(7);
        writeU16(out, thisClassIdx);
        writeU16(out, 1);
        out.write(7);
        writeU16(out, throwableClsIdx);
    }

    private static int inspectStackMapTableForThis(
        byte[] b,
        int aBody,
        int aLen,
        String thisClassName,
        int[] classNameByIdx,
        String[] utf8ByIdx,
        int initialLocals,
        int handlerPc
    ) {
        if (aLen < 2) {
            return -1;
        }
        int end = aBody + aLen;
        int n = readU16(b, aBody);
        if (n == 0) {
            return aLen == 2 ? -2 : -1;
        }
        int p = aBody + 2;
        int curOffset = -1;
        int numLocals = initialLocals;
        for (int i = 0; i < n; i++) {
            if (p >= end) {
                return -1;
            }
            int tag = b[p++] & 0xFF;
            int delta;
            if (tag <= 63) {
                delta = tag;
            } else if (tag <= 127) {
                delta = tag - 64;
                p = skipVerificationTypeChecked(b, p, end);
                if (p < 0) {
                    return -1;
                }
            } else if (tag == 247) {
                if (end - p < 2) {
                    return -1;
                }
                delta = readU16(b, p);
                p += 2;
                p = skipVerificationTypeChecked(b, p, end);
                if (p < 0) {
                    return -1;
                }
            } else if (tag >= 248 && tag <= 250) {
                if (end - p < 2) {
                    return -1;
                }
                delta = readU16(b, p);
                p += 2;
                numLocals -= (251 - tag);
                if (numLocals < 1) {
                    return -1;
                }
            } else if (tag == 251) {
                if (end - p < 2) {
                    return -1;
                }
                delta = readU16(b, p);
                p += 2;
            } else if (tag >= 252 && tag <= 254) {
                if (end - p < 2) {
                    return -1;
                }
                delta = readU16(b, p);
                p += 2;
                int k = tag - 251;
                for (int j = 0; j < k; j++) {
                    p = skipVerificationTypeChecked(b, p, end);
                    if (p < 0) {
                        return -1;
                    }
                }
                numLocals += k;
            } else if (tag == 255) {
                if (end - p < 4) {
                    return -1;
                }
                delta = readU16(b, p);
                int nl = readU16(b, p + 2);
                p += 4;
                if (nl < 1 || end - p < 3 || (b[p] & 0xFF) != 7) {
                    return -1;
                }
                int loc0Cls = readU16(b, p + 1);
                if (!thisClassName.equals(cpClassName(loc0Cls, classNameByIdx, utf8ByIdx))) {
                    return -1;
                }
                p += 3;
                for (int j = 1; j < nl; j++) {
                    p = skipVerificationTypeChecked(b, p, end);
                    if (p < 0) {
                        return -1;
                    }
                }
                if (end - p < 2) {
                    return -1;
                }
                int ns = readU16(b, p);
                p += 2;
                for (int j = 0; j < ns; j++) {
                    p = skipVerificationTypeChecked(b, p, end);
                    if (p < 0) {
                        return -1;
                    }
                }
                numLocals = nl;
            } else {
                return -1;
            }
            curOffset = (i == 0) ? delta : (curOffset + delta + 1);
            if (curOffset < 0 || curOffset >= handlerPc) {
                return -1;
            }
        }
        return p == end ? curOffset : -1;
    }

    private static int skipVerificationTypeChecked(byte[] b, int p, int end) {
        if (p >= end) {
            return -1;
        }
        int vt = b[p++] & 0xFF;
        if (vt <= 6) {
            return p;
        }
        if (vt == 7 || vt == 8) {
            return (end - p >= 2) ? (p + 2) : -1;
        }
        return -1;
    }

    /**
     * Shared idempotent helper used by {@link #patchClientLevelGetShade(byte[], String, String)}
     * (1.21.1) and {@link Mc26PatchPlan} (26.1.2 {@code CardinalLighting}). Prepends the 4-byte
     * aligned 8-byte prologue {@code invokestatic MarrowBridge.isShaderDisableOldLighting()Z;
     * ifeq +5; fconst_1; freturn} to each matching float-returning method that does not already
     * invoke {@code MarrowBridge.isShaderDisableOldLighting()Z}.
     *
     * @return patched classfile bytes, or {@code null} when invalid, unmatched, or already patched.
     */
    static byte[] patchFloatReturnOneWhenOldLightingDisabled(
        byte[] classBytes,
        String[] methodNames,
        String[] methodDescs
    ) {
        if (classBytes == null || classBytes.length < 24 || readU32(classBytes, 0) != 0xCAFEBABE) {
            return null;
        }
        if (methodNames == null || methodDescs == null
            || methodNames.length == 0 || methodNames.length != methodDescs.length) {
            return null;
        }
        for (int i = 0; i < methodNames.length; i++) {
            String mn = methodNames[i];
            String md = methodDescs[i];
            if (mn == null || mn.isEmpty() || md == null || !md.startsWith("(") || !md.endsWith(")F")) {
                return null;
            }
        }
        int major = readU16(classBytes, 6);
        int origCpCount = readU16(classBytes, 8);
        if (origCpCount < 1) {
            return null;
        }
        int cpStart = 10;
        String[] utf8ByIdx = new String[origCpCount];
        int[] classNameByIdx = new int[origCpCount];
        int[] refTagByIdx = new int[origCpCount];
        int[] refClassByIdx = new int[origCpCount];
        int[] refNatByIdx = new int[origCpCount];
        int[] natNameByIdx = new int[origCpCount];
        int[] natDescByIdx = new int[origCpCount];
        int pos = cpStart;
        for (int i = 1; i < origCpCount; i++) {
            if (pos >= classBytes.length) {
                return null;
            }
            int tag = classBytes[pos++] & 0xFF;
            switch (tag) {
                case 1: {
                    if (pos + 2 > classBytes.length) {
                        return null;
                    }
                    int len = readU16(classBytes, pos);
                    pos += 2;
                    if (len > classBytes.length - pos) {
                        return null;
                    }
                    utf8ByIdx[i] = new String(classBytes, pos, len, java.nio.charset.StandardCharsets.UTF_8);
                    pos += len;
                    break;
                }
                case 3:
                case 4:
                case 17:
                case 18:
                    if (pos + 4 > classBytes.length) {
                        return null;
                    }
                    pos += 4;
                    break;
                case 5:
                case 6:
                    if (i + 1 >= origCpCount || pos + 8 > classBytes.length) {
                        return null;
                    }
                    pos += 8;
                    i++;
                    break;
                case 7:
                    if (pos + 2 > classBytes.length) {
                        return null;
                    }
                    classNameByIdx[i] = readU16(classBytes, pos);
                    pos += 2;
                    break;
                case 8:
                case 16:
                case 19:
                case 20:
                    if (pos + 2 > classBytes.length) {
                        return null;
                    }
                    pos += 2;
                    break;
                case 9:
                case 10:
                case 11:
                    if (pos + 4 > classBytes.length) {
                        return null;
                    }
                    refTagByIdx[i] = tag;
                    refClassByIdx[i] = readU16(classBytes, pos);
                    refNatByIdx[i] = readU16(classBytes, pos + 2);
                    pos += 4;
                    break;
                case 12:
                    if (pos + 4 > classBytes.length) {
                        return null;
                    }
                    natNameByIdx[i] = readU16(classBytes, pos);
                    natDescByIdx[i] = readU16(classBytes, pos + 2);
                    pos += 4;
                    break;
                case 15:
                    if (pos + 3 > classBytes.length) {
                        return null;
                    }
                    pos += 3;
                    break;
                default:
                    return null;
            }
        }
        int cpEnd = pos;
        if (pos + 8 > classBytes.length) {
            return null;
        }
        int headerAndFieldsStart = pos;
        pos += 6;
        int ifCount = readU16(classBytes, pos);
        pos += 2;
        if (ifCount * 2 > classBytes.length - pos) {
            return null;
        }
        pos += ifCount * 2;
        if (pos + 2 > classBytes.length) {
            return null;
        }
        int fieldCount = readU16(classBytes, pos);
        pos += 2;
        for (int i = 0; i < fieldCount; i++) {
            if (pos + 8 > classBytes.length) {
                return null;
            }
            pos = skipClassAttributesChecked(classBytes, pos + 6);
            if (pos < 0) {
                return null;
            }
        }
        if (pos + 2 > classBytes.length) {
            return null;
        }
        int methodsStart = pos;

        // Reuse existing constant pool entries when present.
        int bridgeUtfIdx = -1;
        int bridgeClsIdx = -1;
        int nameUtfIdx = -1;
        int descUtfIdx = -1;
        int natIdx = -1;
        int methodRefIdx = -1;
        int smtUtfIdx = -1;
        for (int i = 1; i < origCpCount; i++) {
            String s = utf8ByIdx[i];
            if (s != null) {
                if (bridgeUtfIdx < 0 && BRIDGE_CLASS.equals(s)) {
                    bridgeUtfIdx = i;
                } else if (nameUtfIdx < 0 && OLD_LIGHTING_METHOD.equals(s)) {
                    nameUtfIdx = i;
                } else if (descUtfIdx < 0 && OLD_LIGHTING_DESC.equals(s)) {
                    descUtfIdx = i;
                } else if (smtUtfIdx < 0 && "StackMapTable".equals(s)) {
                    smtUtfIdx = i;
                }
            } else if (bridgeClsIdx < 0 && classNameByIdx[i] > 0 && classNameByIdx[i] < origCpCount
                && BRIDGE_CLASS.equals(utf8ByIdx[classNameByIdx[i]])) {
                bridgeClsIdx = i;
            } else if (natIdx < 0 && natNameByIdx[i] > 0 && natNameByIdx[i] < origCpCount
                && natDescByIdx[i] > 0 && natDescByIdx[i] < origCpCount
                && OLD_LIGHTING_METHOD.equals(utf8ByIdx[natNameByIdx[i]])
                && OLD_LIGHTING_DESC.equals(utf8ByIdx[natDescByIdx[i]])) {
                natIdx = i;
            } else if (methodRefIdx < 0 && refTagByIdx[i] == 10) {
                int ci = refClassByIdx[i];
                int ni = refNatByIdx[i];
                if (ci > 0 && ci < origCpCount && classNameByIdx[ci] > 0 && classNameByIdx[ci] < origCpCount
                    && BRIDGE_CLASS.equals(utf8ByIdx[classNameByIdx[ci]])
                    && ni > 0 && ni < origCpCount
                    && natNameByIdx[ni] > 0 && natNameByIdx[ni] < origCpCount
                    && natDescByIdx[ni] > 0 && natDescByIdx[ni] < origCpCount
                    && OLD_LIGHTING_METHOD.equals(utf8ByIdx[natNameByIdx[ni]])
                    && OLD_LIGHTING_DESC.equals(utf8ByIdx[natDescByIdx[ni]])) {
                    methodRefIdx = i;
                }
            }
        }

        // cpState[0] = nextIdx, cpState[1] = smtUtfIdx (allocated lazily if a patched method lacks StackMapTable).
        java.io.ByteArrayOutputStream cpExtra = new java.io.ByteArrayOutputStream(160);
        int nextIdx = origCpCount;
        if (methodRefIdx < 0) {
            if (bridgeClsIdx < 0) {
                if (bridgeUtfIdx < 0) {
                    if (nextIdx >= MAX_U2) {
                        return null;
                    }
                    bridgeUtfIdx = nextIdx++;
                    writeUtf8Cp(cpExtra, BRIDGE_CLASS);
                }
                if (nextIdx >= MAX_U2) {
                    return null;
                }
                bridgeClsIdx = nextIdx++;
                cpExtra.write(7);
                writeU16(cpExtra, bridgeUtfIdx);
            }
            if (natIdx < 0) {
                if (nameUtfIdx < 0) {
                    if (nextIdx >= MAX_U2) {
                        return null;
                    }
                    nameUtfIdx = nextIdx++;
                    writeUtf8Cp(cpExtra, OLD_LIGHTING_METHOD);
                }
                if (descUtfIdx < 0) {
                    if (nextIdx >= MAX_U2) {
                        return null;
                    }
                    descUtfIdx = nextIdx++;
                    writeUtf8Cp(cpExtra, OLD_LIGHTING_DESC);
                }
                if (nextIdx >= MAX_U2) {
                    return null;
                }
                natIdx = nextIdx++;
                cpExtra.write(12);
                writeU16(cpExtra, nameUtfIdx);
                writeU16(cpExtra, descUtfIdx);
            }
            if (nextIdx >= MAX_U2) {
                return null;
            }
            methodRefIdx = nextIdx++;
            cpExtra.write(10);
            writeU16(cpExtra, bridgeClsIdx);
            writeU16(cpExtra, natIdx);
        }
        int[] cpState = new int[] { nextIdx, smtUtfIdx };

        // 8-byte (4-byte aligned) prologue preserves tableswitch/lookupswitch padding and all relative offsets.
        byte[] prologue = new byte[] {
            (byte) 0xB8, (byte) ((methodRefIdx >>> 8) & 0xFF), (byte) (methodRefIdx & 0xFF), // invokestatic
            (byte) 0x99, 0x00, 0x05, // ifeq +5 (branch target PC 8)
            (byte) 0x0C,             // fconst_1
            (byte) 0xAE              // freturn
        };

        int methodCount = readU16(classBytes, pos);
        pos += 2;
        java.io.ByteArrayOutputStream methodsOut = new java.io.ByteArrayOutputStream(
            classBytes.length - methodsStart + 64);
        writeU16(methodsOut, methodCount);
        boolean modified = false;
        for (int i = 0; i < methodCount; i++) {
            if (pos + 8 > classBytes.length) {
                return null;
            }
            int mStart = pos;
            int mFlags = readU16(classBytes, pos);
            int mNameIdx = readU16(classBytes, pos + 2);
            int mDescIdx = readU16(classBytes, pos + 4);
            int attrCount = readU16(classBytes, pos + 6);
            String mName = (mNameIdx > 0 && mNameIdx < origCpCount) ? utf8ByIdx[mNameIdx] : null;
            String mDesc = (mDescIdx > 0 && mDescIdx < origCpCount) ? utf8ByIdx[mDescIdx] : null;
            boolean match = (mFlags & 0x0500) == 0 && matchesAnyMethod(mName, mDesc, methodNames, methodDescs);
            if (!match) {
                int nextPos = skipClassAttributesChecked(classBytes, pos + 6);
                if (nextPos < 0) {
                    return null;
                }
                methodsOut.write(classBytes, mStart, nextPos - mStart);
                pos = nextPos;
                continue;
            }
            methodsOut.write(classBytes, mStart, 8);
            pos += 8;
            for (int a = 0; a < attrCount; a++) {
                if (pos + 6 > classBytes.length) {
                    return null;
                }
                int aNameIdx = readU16(classBytes, pos);
                int aLen = readU32(classBytes, pos + 2);
                int aBody = pos + 6;
                if (aLen < 0 || aLen > classBytes.length - aBody) {
                    return null;
                }
                String aName = (aNameIdx > 0 && aNameIdx < origCpCount) ? utf8ByIdx[aNameIdx] : null;
                if ("Code".equals(aName)) {
                    byte[] rewritten = prependShadePrologueToCode(
                        classBytes, aBody, aLen, major, prologue, cpState, cpExtra,
                        utf8ByIdx, classNameByIdx, refTagByIdx, refClassByIdx, refNatByIdx,
                        natNameByIdx, natDescByIdx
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
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(
            classBytes.length + cpExtra.size() + 64);
        out.write(classBytes, 0, 8);
        writeU16(out, cpState[0]);
        out.write(classBytes, cpStart, cpEnd - cpStart);
        byte[] cpExtraBytes = cpExtra.toByteArray();
        out.write(cpExtraBytes, 0, cpExtraBytes.length);
        out.write(classBytes, headerAndFieldsStart, methodsStart - headerAndFieldsStart);
        byte[] methodsBytes = methodsOut.toByteArray();
        out.write(methodsBytes, 0, methodsBytes.length);
        out.write(classBytes, classAttrsStart, classBytes.length - classAttrsStart);
        return out.toByteArray();
    }

    /**
     * Inserts a {@code if (MarrowBridge.shouldSuppressBlockDrops17(world, x, y, z)) return;}
     * guard inside Minecraft 1.7.10 {@code Block.harvestBlock(World, EntityPlayer, int, int, int, int)}
     * immediately after the {@code EntityPlayer.addExhaustion(float)} call so mining credit and
     * exhaustion still run when vanilla drops are suppressed.
     *
     * <p>Reuses {@link #rewriteStackMapTable} when a {@code StackMapTable} is present, synthesizes a
     * single {@code same_frame} only for {@code major >= 51} (keeping frameless {@code major == 50}
     * classfiles frameless), and returns {@code null} when unmatched, unsafe, or already patched.
     */
    static byte[] patchHarvestBlockDropGuard17(byte[] classBytes, String methodName, String methodDesc) {
        if (classBytes == null || classBytes.length < 24 || readU32(classBytes, 0) != 0xCAFEBABE) {
            return null;
        }
        if (methodName == null || methodName.isEmpty() || methodDesc == null) {
            return null;
        }
        final String suffix = ";IIII)V";
        if (!methodDesc.startsWith("(L") || !methodDesc.endsWith(suffix)) {
            return null;
        }
        int semi1 = methodDesc.indexOf(';', 2);
        if (semi1 <= 2 || semi1 + 1 >= methodDesc.length() || methodDesc.charAt(semi1 + 1) != 'L') {
            return null;
        }
        int semi2 = methodDesc.indexOf(';', semi1 + 2);
        if (semi2 <= semi1 + 2 || semi2 != methodDesc.length() - suffix.length()) {
            return null;
        }
        String playerInternal = methodDesc.substring(semi1 + 2, semi2);

        int major = readU16(classBytes, 6);
        int origCpCount = readU16(classBytes, 8);
        if (origCpCount < 1) {
            return null;
        }
        int cpStart = 10;
        String[] utf8ByIdx = new String[origCpCount];
        int[] classNameByIdx = new int[origCpCount];
        int[] refTagByIdx = new int[origCpCount];
        int[] refClassByIdx = new int[origCpCount];
        int[] refNatByIdx = new int[origCpCount];
        int[] natNameByIdx = new int[origCpCount];
        int[] natDescByIdx = new int[origCpCount];
        int pos = cpStart;
        for (int i = 1; i < origCpCount; i++) {
            if (pos >= classBytes.length) {
                return null;
            }
            int tag = classBytes[pos++] & 0xFF;
            switch (tag) {
                case 1: {
                    if (pos + 2 > classBytes.length) {
                        return null;
                    }
                    int len = readU16(classBytes, pos);
                    pos += 2;
                    if (len > classBytes.length - pos) {
                        return null;
                    }
                    utf8ByIdx[i] = new String(classBytes, pos, len, java.nio.charset.StandardCharsets.UTF_8);
                    pos += len;
                    break;
                }
                case 3:
                case 4:
                case 17:
                case 18:
                    if (pos + 4 > classBytes.length) {
                        return null;
                    }
                    pos += 4;
                    break;
                case 5:
                case 6:
                    if (i + 1 >= origCpCount || pos + 8 > classBytes.length) {
                        return null;
                    }
                    pos += 8;
                    i++;
                    break;
                case 7:
                    if (pos + 2 > classBytes.length) {
                        return null;
                    }
                    classNameByIdx[i] = readU16(classBytes, pos);
                    pos += 2;
                    break;
                case 8:
                case 16:
                case 19:
                case 20:
                    if (pos + 2 > classBytes.length) {
                        return null;
                    }
                    pos += 2;
                    break;
                case 9:
                case 10:
                case 11:
                    if (pos + 4 > classBytes.length) {
                        return null;
                    }
                    refTagByIdx[i] = tag;
                    refClassByIdx[i] = readU16(classBytes, pos);
                    refNatByIdx[i] = readU16(classBytes, pos + 2);
                    pos += 4;
                    break;
                case 12:
                    if (pos + 4 > classBytes.length) {
                        return null;
                    }
                    natNameByIdx[i] = readU16(classBytes, pos);
                    natDescByIdx[i] = readU16(classBytes, pos + 2);
                    pos += 4;
                    break;
                case 15:
                    if (pos + 3 > classBytes.length) {
                        return null;
                    }
                    pos += 3;
                    break;
                default:
                    return null;
            }
        }
        int cpEnd = pos;
        if (pos + 8 > classBytes.length) {
            return null;
        }
        int headerAndFieldsStart = pos;
        pos += 6;
        int ifCount = readU16(classBytes, pos);
        pos += 2;
        if (ifCount * 2 > classBytes.length - pos) {
            return null;
        }
        pos += ifCount * 2;
        if (pos + 2 > classBytes.length) {
            return null;
        }
        int fieldCount = readU16(classBytes, pos);
        pos += 2;
        for (int i = 0; i < fieldCount; i++) {
            if (pos + 8 > classBytes.length) {
                return null;
            }
            pos = skipClassAttributesChecked(classBytes, pos + 6);
            if (pos < 0) {
                return null;
            }
        }
        if (pos + 2 > classBytes.length) {
            return null;
        }
        int methodsStart = pos;

        int bridgeUtfIdx = -1;
        int bridgeClsIdx = -1;
        int nameUtfIdx = -1;
        int descUtfIdx = -1;
        int natIdx = -1;
        int methodRefIdx = -1;
        int smtUtfIdx = -1;
        for (int i = 1; i < origCpCount; i++) {
            String s = utf8ByIdx[i];
            if (s != null) {
                if (bridgeUtfIdx < 0 && BRIDGE_CLASS.equals(s)) {
                    bridgeUtfIdx = i;
                } else if (nameUtfIdx < 0 && HARVEST_SUPPRESS_METHOD_17.equals(s)) {
                    nameUtfIdx = i;
                } else if (descUtfIdx < 0 && HARVEST_SUPPRESS_DESC_17.equals(s)) {
                    descUtfIdx = i;
                } else if (smtUtfIdx < 0 && "StackMapTable".equals(s)) {
                    smtUtfIdx = i;
                }
            } else if (bridgeClsIdx < 0 && classNameByIdx[i] > 0 && classNameByIdx[i] < origCpCount
                && BRIDGE_CLASS.equals(utf8ByIdx[classNameByIdx[i]])) {
                bridgeClsIdx = i;
            } else if (natIdx < 0 && natNameByIdx[i] > 0 && natNameByIdx[i] < origCpCount
                && natDescByIdx[i] > 0 && natDescByIdx[i] < origCpCount
                && HARVEST_SUPPRESS_METHOD_17.equals(utf8ByIdx[natNameByIdx[i]])
                && HARVEST_SUPPRESS_DESC_17.equals(utf8ByIdx[natDescByIdx[i]])) {
                natIdx = i;
            } else if (methodRefIdx < 0 && refTagByIdx[i] == 10) {
                int ci = refClassByIdx[i];
                int ni = refNatByIdx[i];
                if (ci > 0 && ci < origCpCount && classNameByIdx[ci] > 0 && classNameByIdx[ci] < origCpCount
                    && BRIDGE_CLASS.equals(utf8ByIdx[classNameByIdx[ci]])
                    && ni > 0 && ni < origCpCount
                    && natNameByIdx[ni] > 0 && natNameByIdx[ni] < origCpCount
                    && natDescByIdx[ni] > 0 && natDescByIdx[ni] < origCpCount
                    && HARVEST_SUPPRESS_METHOD_17.equals(utf8ByIdx[natNameByIdx[ni]])
                    && HARVEST_SUPPRESS_DESC_17.equals(utf8ByIdx[natDescByIdx[ni]])) {
                    methodRefIdx = i;
                }
            }
        }

        java.io.ByteArrayOutputStream cpExtra = new java.io.ByteArrayOutputStream(160);
        int nextIdx = origCpCount;
        if (methodRefIdx < 0) {
            if (bridgeClsIdx < 0) {
                if (bridgeUtfIdx < 0) {
                    if (nextIdx >= MAX_U2) {
                        return null;
                    }
                    bridgeUtfIdx = nextIdx++;
                    writeUtf8Cp(cpExtra, BRIDGE_CLASS);
                }
                if (nextIdx >= MAX_U2) {
                    return null;
                }
                bridgeClsIdx = nextIdx++;
                cpExtra.write(7);
                writeU16(cpExtra, bridgeUtfIdx);
            }
            if (natIdx < 0) {
                if (nameUtfIdx < 0) {
                    if (nextIdx >= MAX_U2) {
                        return null;
                    }
                    nameUtfIdx = nextIdx++;
                    writeUtf8Cp(cpExtra, HARVEST_SUPPRESS_METHOD_17);
                }
                if (descUtfIdx < 0) {
                    if (nextIdx >= MAX_U2) {
                        return null;
                    }
                    descUtfIdx = nextIdx++;
                    writeUtf8Cp(cpExtra, HARVEST_SUPPRESS_DESC_17);
                }
                if (nextIdx >= MAX_U2) {
                    return null;
                }
                natIdx = nextIdx++;
                cpExtra.write(12);
                writeU16(cpExtra, nameUtfIdx);
                writeU16(cpExtra, descUtfIdx);
            }
            if (nextIdx >= MAX_U2) {
                return null;
            }
            methodRefIdx = nextIdx++;
            cpExtra.write(10);
            writeU16(cpExtra, bridgeClsIdx);
            writeU16(cpExtra, natIdx);
        }
        int[] cpState = new int[] { nextIdx, smtUtfIdx };
        byte[] guard = new byte[] {
            (byte) 0x2B,                                                           // aload_1 (world)
            (byte) 0x1D,                                                           // iload_3 (x)
            (byte) 0x15, 0x04,                                                     // iload 4 (y)
            (byte) 0x15, 0x05,                                                     // iload 5 (z)
            (byte) 0xB8, (byte) ((methodRefIdx >>> 8) & 0xFF), (byte) (methodRefIdx & 0xFF), // invokestatic
            (byte) 0x99, 0x00, 0x04,                                               // ifeq +4 -> insertPc + 13
            (byte) 0xB1                                                            // return
        };

        int methodCount = readU16(classBytes, pos);
        pos += 2;
        java.io.ByteArrayOutputStream methodsOut = new java.io.ByteArrayOutputStream(
            classBytes.length - methodsStart + 64);
        writeU16(methodsOut, methodCount);
        boolean modified = false;
        for (int i = 0; i < methodCount; i++) {
            if (pos + 8 > classBytes.length) {
                return null;
            }
            int mStart = pos;
            int mFlags = readU16(classBytes, pos);
            int mNameIdx = readU16(classBytes, pos + 2);
            int mDescIdx = readU16(classBytes, pos + 4);
            int attrCount = readU16(classBytes, pos + 6);
            String mName = (mNameIdx > 0 && mNameIdx < origCpCount) ? utf8ByIdx[mNameIdx] : null;
            String mDesc = (mDescIdx > 0 && mDescIdx < origCpCount) ? utf8ByIdx[mDescIdx] : null;
            // Instance, concrete method (exclude static=0x0008, native=0x0100, abstract=0x0400).
            boolean match = (mFlags & 0x0508) == 0 && methodName.equals(mName) && methodDesc.equals(mDesc);
            if (!match) {
                int nextPos = skipClassAttributesChecked(classBytes, pos + 6);
                if (nextPos < 0) {
                    return null;
                }
                methodsOut.write(classBytes, mStart, nextPos - mStart);
                pos = nextPos;
                continue;
            }
            methodsOut.write(classBytes, mStart, 8);
            pos += 8;
            for (int a = 0; a < attrCount; a++) {
                if (pos + 6 > classBytes.length) {
                    return null;
                }
                int aNameIdx = readU16(classBytes, pos);
                int aLen = readU32(classBytes, pos + 2);
                int aBody = pos + 6;
                if (aLen < 0 || aLen > classBytes.length - aBody) {
                    return null;
                }
                String aName = (aNameIdx > 0 && aNameIdx < origCpCount) ? utf8ByIdx[aNameIdx] : null;
                if ("Code".equals(aName)) {
                    byte[] rewritten = insertHarvestDropGuardInCode17(
                        classBytes, aBody, aLen, major, playerInternal, guard, cpState, cpExtra,
                        utf8ByIdx, classNameByIdx, refTagByIdx, refClassByIdx,
                        refNatByIdx, natNameByIdx, natDescByIdx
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
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(
            classBytes.length + cpExtra.size() + 64);
        out.write(classBytes, 0, 8);
        writeU16(out, cpState[0]);
        out.write(classBytes, cpStart, cpEnd - cpStart);
        byte[] cpExtraBytes = cpExtra.toByteArray();
        out.write(cpExtraBytes, 0, cpExtraBytes.length);
        out.write(classBytes, headerAndFieldsStart, methodsStart - headerAndFieldsStart);
        byte[] methodsBytes = methodsOut.toByteArray();
        out.write(methodsBytes, 0, methodsBytes.length);
        out.write(classBytes, classAttrsStart, classBytes.length - classAttrsStart);
        return out.toByteArray();
    }

    private static byte[] insertHarvestDropGuardInCode17(
        byte[] b, int body, int bodyLen, int major, String playerInternal, byte[] guard,
        int[] cpState, java.io.ByteArrayOutputStream cpExtra,
        String[] utf8ByIdx, int[] classNameByIdx, int[] refTagByIdx, int[] refClassByIdx,
        int[] refNatByIdx, int[] natNameByIdx, int[] natDescByIdx
    ) {
        int end = body + bodyLen;
        if (bodyLen < 12) {
            return null;
        }
        int maxStack = readU16(b, body);
        int maxLocals = readU16(b, body + 2);
        int codeLen = readU32(b, body + 4);
        int codeOff = body + 8;
        int delta = guard.length;
        if (codeLen <= 0 || codeLen > end - codeOff || codeLen + delta > 65534) {
            return null;
        }
        int cpCount = utf8ByIdx.length;
        int insertPc = findPostExhaustionInsertPc17(
            b, codeOff, codeLen, playerInternal,
            utf8ByIdx, classNameByIdx, refTagByIdx, refClassByIdx, refNatByIdx, natDescByIdx);
        if (insertPc <= 0 || insertPc > codeLen) {
            return null;
        }
        // Idempotent: skip when the exact guard sequence is already present at insertPc.
        if (insertPc + delta <= codeLen) {
            boolean already = true;
            for (int k = 0; k < delta; k++) {
                if (b[codeOff + insertPc + k] != guard[k]) {
                    already = false;
                    break;
                }
            }
            if (already) {
                return null;
            }
        }
        // Validate exception_table: no handler may enter before insertPc.
        int pos = codeOff + codeLen;
        if (pos + 2 > end) {
            return null;
        }
        int exCount = readU16(b, pos);
        pos += 2;
        if ((long) exCount * 8L + 2L > (long) (end - pos)) {
            return null;
        }
        int exTablePos = pos;
        for (int i = 0; i < exCount; i++) {
            int sp = readU16(b, pos);
            int ep = readU16(b, pos + 2);
            int hp = readU16(b, pos + 4);
            if (sp > codeLen || ep > codeLen || sp > ep || hp >= codeLen || hp < insertPc) {
                return null;
            }
            pos += 8;
        }

        int subCount = readU16(b, pos);
        pos += 2;
        boolean hasSmt = false;
        int targetPc = insertPc + delta;
        java.io.ByteArrayOutputStream subOut = new java.io.ByteArrayOutputStream(Math.max(16, (end - pos) + 16));
        for (int i = 0; i < subCount; i++) {
            if (pos + 6 > end) {
                return null;
            }
            int aNameIdx = readU16(b, pos);
            int aLen = readU32(b, pos + 2);
            int aBody = pos + 6;
            if (aLen < 0 || aLen > end - aBody) {
                return null;
            }
            String aName = (aNameIdx > 0 && aNameIdx < cpCount) ? utf8ByIdx[aNameIdx] : null;
            if ("LineNumberTable".equals(aName)) {
                if (aLen < 2) {
                    return null;
                }
                int n = readU16(b, aBody);
                if (2 + n * 4 != aLen) {
                    return null;
                }
                writeU16(subOut, aNameIdx);
                writeU32(subOut, aLen);
                writeU16(subOut, n);
                int q = aBody + 2;
                for (int k = 0; k < n; k++) {
                    int sp = readU16(b, q);
                    if (sp >= codeLen) {
                        return null;
                    }
                    writeU16(subOut, sp >= insertPc ? (sp + delta) : sp);
                    writeU16(subOut, readU16(b, q + 2));
                    q += 4;
                }
            } else if ("LocalVariableTable".equals(aName) || "LocalVariableTypeTable".equals(aName)) {
                if (aLen < 2) {
                    return null;
                }
                int n = readU16(b, aBody);
                if (2 + n * 10 != aLen) {
                    return null;
                }
                writeU16(subOut, aNameIdx);
                writeU32(subOut, aLen);
                writeU16(subOut, n);
                int q = aBody + 2;
                for (int k = 0; k < n; k++) {
                    int sp = readU16(b, q);
                    int ln = readU16(b, q + 2);
                    if (sp > codeLen || ln > codeLen - sp) {
                        return null;
                    }
                    if (sp >= insertPc) {
                        writeU16(subOut, sp + delta);
                        writeU16(subOut, ln);
                    } else if (sp + ln > insertPc) {
                        writeU16(subOut, sp);
                        writeU16(subOut, ln + delta);
                    } else {
                        writeU16(subOut, sp);
                        writeU16(subOut, ln);
                    }
                    subOut.write(b, q + 4, 6);
                    q += 10;
                }
            } else if ("StackMapTable".equals(aName)) {
                if (hasSmt) {
                    return null;
                }
                hasSmt = true;
                byte[] rewrittenSmt;
                try {
                    rewrittenSmt = rewriteStackMapTable(b, aBody, aLen, insertPc, delta, targetPc);
                } catch (IllegalArgumentException invalidSmt) {
                    return null;
                }
                writeU16(subOut, aNameIdx);
                writeU32(subOut, rewrittenSmt.length);
                subOut.write(rewrittenSmt, 0, rewrittenSmt.length);
            } else if ("RuntimeVisibleTypeAnnotations".equals(aName)
                || "RuntimeInvisibleTypeAnnotations".equals(aName)
                || "CharacterRangeTable".equals(aName)) {
                return null;
            } else {
                subOut.write(b, pos, 6 + aLen);
            }
            pos = aBody + aLen;
        }
        if (pos != end) {
            return null;
        }
        int finalSubCount = subCount;
        // Synthesize StackMapTable only for major >= 51; keep frameless major == 50 classfiles frameless.
        if (!hasSmt && major >= 51) {
            if (subCount >= MAX_U2) {
                return null;
            }
            int smtIdx = cpState[1];
            if (smtIdx < 0) {
                if (cpState[0] >= MAX_U2) {
                    return null;
                }
                smtIdx = cpState[0]++;
                cpState[1] = smtIdx;
                writeUtf8Cp(cpExtra, "StackMapTable");
            }
            java.io.ByteArrayOutputStream smtBody = new java.io.ByteArrayOutputStream(5);
            writeU16(smtBody, 1);
            writeSameFrame(smtBody, targetPc);
            byte[] smtBytes = smtBody.toByteArray();
            writeU16(subOut, smtIdx);
            writeU32(subOut, smtBytes.length);
            subOut.write(smtBytes, 0, smtBytes.length);
            finalSubCount = subCount + 1;
        }

        int newCodeLen = codeLen + delta;
        byte[] subBytes = subOut.toByteArray();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(
            8 + newCodeLen + 2 + exCount * 8 + 2 + subBytes.length);
        writeU16(out, Math.max(maxStack, 4));
        writeU16(out, Math.max(maxLocals, 7));
        writeU32(out, newCodeLen);
        out.write(b, codeOff, insertPc);
        out.write(guard, 0, delta);
        out.write(b, codeOff + insertPc, codeLen - insertPc);
        writeU16(out, exCount);
        for (int i = 0; i < exCount; i++) {
            int q = exTablePos + i * 8;
            int sp = readU16(b, q);
            int ep = readU16(b, q + 2);
            int hp = readU16(b, q + 4);
            writeU16(out, sp >= insertPc ? (sp + delta) : sp);
            writeU16(out, ep > insertPc ? (ep + delta) : ep);
            writeU16(out, hp >= insertPc ? (hp + delta) : hp);
            writeU16(out, readU16(b, q + 6));
        }
        writeU16(out, finalSubCount);
        out.write(subBytes, 0, subBytes.length);
        return out.toByteArray();
    }

    private static int findPostExhaustionInsertPc17(
        byte[] b, int codeOff, int codeLen, String playerInternal,
        String[] utf8ByIdx, int[] classNameByIdx, int[] refTagByIdx, int[] refClassByIdx,
        int[] refNatByIdx, int[] natDescByIdx
    ) {
        int cpCount = utf8ByIdx.length;
        int insertPc = -1;
        int pc = 0;
        while (pc < codeLen) {
            int op = b[codeOff + pc] & 0xFF;
            int len = simpleInstrLengthNoSwitch(b, codeOff, codeLen, pc, op);
            if (len <= 0 || pc + len > codeLen) {
                return -1;
            }
            if (insertPc < 0) {
                if (op == 0xB6) {
                    int refIdx = readU16(b, codeOff + pc + 1);
                    if (refIdx > 0 && refIdx < cpCount && refTagByIdx[refIdx] == 10) {
                        int ci = refClassByIdx[refIdx];
                        int ni = refNatByIdx[refIdx];
                        if (ci > 0 && ci < cpCount && classNameByIdx[ci] > 0 && classNameByIdx[ci] < cpCount
                            && playerInternal.equals(utf8ByIdx[classNameByIdx[ci]])
                            && ni > 0 && ni < cpCount && natDescByIdx[ni] > 0 && natDescByIdx[ni] < cpCount
                            && "(F)V".equals(utf8ByIdx[natDescByIdx[ni]])) {
                            insertPc = pc + len;
                        }
                    }
                } else if ((op >= 0x36 && op <= 0x4E) || op == 0x84
                    || (op >= 0x99 && op <= 0xB1) || op == 0xBF
                    || (op >= 0xC6 && op <= 0xC9)) {
                    // Require straight-line entry with unmodified parameter locals before addExhaustion.
                    return -1;
                } else if (op == 0xC4) {
                    int sub = b[codeOff + pc + 1] & 0xFF;
                    if ((sub >= 0x36 && sub <= 0x3A) || sub == 0x84 || sub == 0xA9) {
                        return -1;
                    }
                }
            } else {
                if ((op >= 0x99 && op <= 0xA7) || op == 0xC6 || op == 0xC7) {
                    int target = pc + (short) readU16(b, codeOff + pc + 1);
                    if (target < insertPc || target >= codeLen) {
                        return -1;
                    }
                } else if (op == 0xC8) {
                    int target = pc + readU32(b, codeOff + pc + 1);
                    if (target < insertPc || target >= codeLen) {
                        return -1;
                    }
                }
            }
            pc += len;
        }
        return insertPc;
    }

    private static int simpleInstrLengthNoSwitch(byte[] b, int base, int codeLen, int pc, int op) {
        if (op <= 0x0F || (op >= 0x1A && op <= 0x35) || (op >= 0x3B && op <= 0x83)
            || (op >= 0x85 && op <= 0x98) || (op >= 0xAC && op <= 0xB1)
            || op == 0xBE || op == 0xBF || op == 0xC2 || op == 0xC3) {
            return 1;
        }
        if (op == 0x10 || op == 0x12 || (op >= 0x15 && op <= 0x19)
            || (op >= 0x36 && op <= 0x3A) || op == 0xBC) {
            return 2;
        }
        if (op == 0x11 || op == 0x13 || op == 0x14 || op == 0x84
            || (op >= 0x99 && op <= 0xA7) || (op >= 0xB2 && op <= 0xB8)
            || op == 0xBB || op == 0xBD || op == 0xC0 || op == 0xC1
            || op == 0xC6 || op == 0xC7) {
            return 3;
        }
        if (op == 0xC5) {
            return 4;
        }
        if (op == 0xB9 || op == 0xBA || op == 0xC8) {
            return 5;
        }
        if (op == 0xC4) {
            if (pc + 1 >= codeLen) {
                return -1;
            }
            int sub = b[base + pc + 1] & 0xFF;
            if (sub == 0x84) {
                return 6;
            }
            if ((sub >= 0x15 && sub <= 0x19) || (sub >= 0x36 && sub <= 0x3A)) {
                return 4;
            }
            return -1;
        }
        // Reject jsr/ret/tableswitch/lookupswitch/jsr_w and reserved opcodes.
        return -1;
    }

    private static boolean matchesAnyMethod(String name, String desc, String[] names, String[] descs) {
        if (name == null || desc == null) {
            return false;
        }
        for (int i = 0; i < names.length; i++) {
            if (name.equals(names[i]) && desc.equals(descs[i])) {
                return true;
            }
        }
        return false;
    }

    private static byte[] prependShadePrologueToCode(
        byte[] b, int body, int bodyLen, int major, byte[] prologue,
        int[] cpState, java.io.ByteArrayOutputStream cpExtra,
        String[] utf8ByIdx, int[] classNameByIdx, int[] refTagByIdx, int[] refClassByIdx,
        int[] refNatByIdx, int[] natNameByIdx, int[] natDescByIdx
    ) {
        int end = body + bodyLen;
        if (bodyLen < 12) {
            return null;
        }
        int maxStack = readU16(b, body);
        int maxLocals = readU16(b, body + 2);
        int codeLen = readU32(b, body + 4);
        int codeOff = body + 8;
        if (codeLen <= 0 || codeLen > bodyLen - 12 || codeLen > MAX_U2 - SHADE_PROLOGUE_LEN) {
            return null;
        }
        int cpCount = utf8ByIdx.length;
        for (int pc = 0; pc < codeLen; ) {
            int op = b[codeOff + pc] & 0xFF;
            int step = skyInstrLength(b, codeOff, pc, codeLen);
            if (step <= 0 || step > codeLen - pc) {
                return null;
            }
            if (op == 0xB8 && step == 3) {
                int mr = readU16(b, codeOff + pc + 1);
                if (mr > 0 && mr < cpCount && refTagByIdx[mr] == 10) {
                    int ci = refClassByIdx[mr];
                    int ni = refNatByIdx[mr];
                    if (ci > 0 && ci < cpCount && classNameByIdx[ci] > 0 && classNameByIdx[ci] < cpCount
                        && ni > 0 && ni < cpCount
                        && natNameByIdx[ni] > 0 && natNameByIdx[ni] < cpCount
                        && natDescByIdx[ni] > 0 && natDescByIdx[ni] < cpCount
                        && isMethodRef(b, codeOff + pc + 1, BRIDGE_CLASS, OLD_LIGHTING_METHOD, OLD_LIGHTING_DESC,
                            refTagByIdx, refClassByIdx, refNatByIdx,
                            classNameByIdx, natNameByIdx, natDescByIdx, utf8ByIdx)) {
                        return null;
                    }
                }
            }
            pc += step;
        }

        int p = SHADE_PROLOGUE_LEN;
        int newCodeLen = codeLen + p;
        int pos = codeOff + codeLen;
        if (pos + 2 > end) {
            return null;
        }
        int exCount = readU16(b, pos);
        pos += 2;
        if ((long) exCount * 8L + 2L > (long) (end - pos)) {
            return null;
        }
        int exTablePos = pos;
        for (int i = 0; i < exCount; i++) {
            int sp = readU16(b, pos);
            int ep = readU16(b, pos + 2);
            int hp = readU16(b, pos + 4);
            if (sp > codeLen || ep > codeLen || sp > ep || hp >= codeLen) {
                return null;
            }
            pos += 8;
        }

        int subCount = readU16(b, pos);
        pos += 2;
        boolean hasSmt = false;
        java.io.ByteArrayOutputStream subOut = new java.io.ByteArrayOutputStream(Math.max(16, (end - pos) + 16));
        for (int i = 0; i < subCount; i++) {
            if (pos + 6 > end) {
                return null;
            }
            int aNameIdx = readU16(b, pos);
            int aLen = readU32(b, pos + 2);
            int aBody = pos + 6;
            if (aLen < 0 || aLen > end - aBody) {
                return null;
            }
            String aName = (aNameIdx > 0 && aNameIdx < cpCount) ? utf8ByIdx[aNameIdx] : null;
            if ("LineNumberTable".equals(aName)) {
                if (aLen < 2) {
                    return null;
                }
                int n = readU16(b, aBody);
                if (2 + n * 4 != aLen) {
                    return null;
                }
                writeU16(subOut, aNameIdx);
                writeU32(subOut, aLen);
                writeU16(subOut, n);
                int q = aBody + 2;
                for (int k = 0; k < n; k++) {
                    int sp = readU16(b, q);
                    if (sp >= codeLen) {
                        return null;
                    }
                    writeU16(subOut, sp + p);
                    writeU16(subOut, readU16(b, q + 2));
                    q += 4;
                }
            } else if ("LocalVariableTable".equals(aName) || "LocalVariableTypeTable".equals(aName)) {
                if (aLen < 2) {
                    return null;
                }
                int n = readU16(b, aBody);
                if (2 + n * 10 != aLen) {
                    return null;
                }
                writeU16(subOut, aNameIdx);
                writeU32(subOut, aLen);
                writeU16(subOut, n);
                int q = aBody + 2;
                for (int k = 0; k < n; k++) {
                    int sp = readU16(b, q);
                    int ln = readU16(b, q + 2);
                    if (sp > codeLen || ln > codeLen - sp) {
                        return null;
                    }
                    if (sp == 0) {
                        writeU16(subOut, 0);
                        writeU16(subOut, ln + p);
                    } else {
                        writeU16(subOut, sp + p);
                        writeU16(subOut, ln);
                    }
                    subOut.write(b, q + 4, 6);
                    q += 10;
                }
            } else if ("StackMapTable".equals(aName)) {
                if (hasSmt) {
                    return null;
                }
                hasSmt = true;
                byte[] rewrittenSmt;
                try {
                    rewrittenSmt = rewriteStackMapTable(b, aBody, aLen, 0, p, p);
                } catch (IllegalArgumentException invalidSmt) {
                    return null;
                }
                writeU16(subOut, aNameIdx);
                writeU32(subOut, rewrittenSmt.length);
                subOut.write(rewrittenSmt, 0, rewrittenSmt.length);
            } else if ("RuntimeVisibleTypeAnnotations".equals(aName)
                || "RuntimeInvisibleTypeAnnotations".equals(aName)
                || "CharacterRangeTable".equals(aName)) {
                return null;
            } else {
                subOut.write(b, pos, 6 + aLen);
            }
            pos = aBody + aLen;
        }
        if (pos != end) {
            return null;
        }
        int finalSubCount = subCount;
        if (!hasSmt && major >= 50) {
            if (subCount >= MAX_U2) {
                return null;
            }
            int smtIdx = cpState[1];
            if (smtIdx < 0) {
                if (cpState[0] >= MAX_U2) {
                    return null;
                }
                smtIdx = cpState[0]++;
                cpState[1] = smtIdx;
                writeUtf8Cp(cpExtra, "StackMapTable");
            }
            writeU16(subOut, smtIdx);
            writeU32(subOut, 3);
            writeU16(subOut, 1);
            subOut.write(p);
            finalSubCount = subCount + 1;
        }

        byte[] subBytes = subOut.toByteArray();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(
            8 + newCodeLen + 2 + exCount * 8 + 2 + subBytes.length);
        writeU16(out, Math.max(maxStack, 1));
        writeU16(out, maxLocals);
        writeU32(out, newCodeLen);
        out.write(prologue, 0, prologue.length);
        out.write(b, codeOff, codeLen);
        writeU16(out, exCount);
        for (int i = 0; i < exCount; i++) {
            int q = exTablePos + i * 8;
            writeU16(out, readU16(b, q) + p);
            writeU16(out, readU16(b, q + 2) + p);
            writeU16(out, readU16(b, q + 4) + p);
            writeU16(out, readU16(b, q + 6));
        }
        writeU16(out, finalSubCount);
        out.write(subBytes, 0, subBytes.length);
        return out.toByteArray();
    }

    private static List<MethodHook> filterUnappliedHeadVetos(byte[] classBytes, List<MethodHook> hooks) {
        List<MethodHook> filtered = null;
        for (int i = 0; i < hooks.size(); i++) {
            MethodHook h = hooks.get(i);
            boolean guardable = h.point == ClassFilePatcherV2.Point.HEAD_VETO
                && BRIDGE_CLASS.equals(h.targetOwner)
                && ((COMMAND_VETO_METHOD.equals(h.targetName) && COMMAND_VETO_DESC.equals(h.targetDesc))
                    || (COMBAT_DAMAGE_METHOD.equals(h.targetName) && COMBAT_DAMAGE_DESC.equals(h.targetDesc))
                    || ("shouldSuppressPlayerDestroy".equals(h.targetName)
                        && "(Ljava/lang/Object;Ljava/lang/Object;I)Z".equals(h.targetDesc)));
            boolean alreadyApplied = guardable
                && methodInvokesStatic(classBytes, h.methodName, h.methodDesc, h.targetOwner, h.targetName, h.targetDesc);
            if (alreadyApplied) {
                if (filtered == null) {
                    filtered = new ArrayList<MethodHook>(hooks.size() - 1);
                    for (int j = 0; j < i; j++) {
                        filtered.add(hooks.get(j));
                    }
                }
            } else if (filtered != null) {
                filtered.add(h);
            }
        }
        return filtered != null ? filtered : hooks;
    }

    private static boolean methodInvokesStatic(
        byte[] b,
        String methodName,
        String methodDesc,
        String targetOwner,
        String targetName,
        String targetDesc
    ) {
        if (b == null || b.length < 24 || readU32(b, 0) != 0xCAFEBABE) {
            return false;
        }
        int cpCount = readU16(b, 8);
        if (cpCount < 1) {
            return false;
        }
        String[] utf8ByIdx = new String[cpCount];
        int[] classNameByIdx = new int[cpCount];
        int[] refTagByIdx = new int[cpCount];
        int[] refClassByIdx = new int[cpCount];
        int[] refNatByIdx = new int[cpCount];
        int[] natNameByIdx = new int[cpCount];
        int[] natDescByIdx = new int[cpCount];
        int pos = 10;
        for (int i = 1; i < cpCount; i++) {
            if (pos >= b.length) {
                return false;
            }
            int tag = b[pos++] & 0xFF;
            switch (tag) {
                case 1: {
                    if (pos + 2 > b.length) {
                        return false;
                    }
                    int len = readU16(b, pos);
                    pos += 2;
                    if (len > b.length - pos) {
                        return false;
                    }
                    utf8ByIdx[i] = new String(b, pos, len, java.nio.charset.StandardCharsets.UTF_8);
                    pos += len;
                    break;
                }
                case 3:
                case 4:
                case 17:
                case 18:
                    if (pos + 4 > b.length) {
                        return false;
                    }
                    pos += 4;
                    break;
                case 5:
                case 6:
                    if (i + 1 >= cpCount || pos + 8 > b.length) {
                        return false;
                    }
                    pos += 8;
                    i++;
                    break;
                case 7:
                    if (pos + 2 > b.length) {
                        return false;
                    }
                    classNameByIdx[i] = readU16(b, pos);
                    pos += 2;
                    break;
                case 8:
                case 16:
                case 19:
                case 20:
                    if (pos + 2 > b.length) {
                        return false;
                    }
                    pos += 2;
                    break;
                case 9:
                case 10:
                case 11:
                    if (pos + 4 > b.length) {
                        return false;
                    }
                    refTagByIdx[i] = tag;
                    refClassByIdx[i] = readU16(b, pos);
                    refNatByIdx[i] = readU16(b, pos + 2);
                    pos += 4;
                    break;
                case 12:
                    if (pos + 4 > b.length) {
                        return false;
                    }
                    natNameByIdx[i] = readU16(b, pos);
                    natDescByIdx[i] = readU16(b, pos + 2);
                    pos += 4;
                    break;
                case 15:
                    if (pos + 3 > b.length) {
                        return false;
                    }
                    pos += 3;
                    break;
                default:
                    return false;
            }
        }
        if (pos + 8 > b.length) {
            return false;
        }
        pos += 6;
        int ifaceCount = readU16(b, pos);
        pos += 2;
        if (ifaceCount * 2 > b.length - pos) {
            return false;
        }
        pos += ifaceCount * 2;
        if (pos + 2 > b.length) {
            return false;
        }
        int fieldCount = readU16(b, pos);
        pos += 2;
        for (int i = 0; i < fieldCount; i++) {
            if (pos + 8 > b.length) {
                return false;
            }
            pos = skipClassAttributesChecked(b, pos + 6);
            if (pos < 0) {
                return false;
            }
        }
        if (pos + 2 > b.length) {
            return false;
        }
        int methodCount = readU16(b, pos);
        pos += 2;
        for (int i = 0; i < methodCount; i++) {
            if (pos + 8 > b.length) {
                return false;
            }
            int nameIdx = readU16(b, pos + 2);
            int descIdx = readU16(b, pos + 4);
            int attrCount = readU16(b, pos + 6);
            pos += 8;
            boolean match = nameIdx > 0 && nameIdx < cpCount && descIdx > 0 && descIdx < cpCount
                && methodName.equals(utf8ByIdx[nameIdx]) && methodDesc.equals(utf8ByIdx[descIdx]);
            for (int a = 0; a < attrCount; a++) {
                if (pos + 6 > b.length) {
                    return false;
                }
                int aNameIdx = readU16(b, pos);
                int aLen = readU32(b, pos + 2);
                int aBody = pos + 6;
                if (aLen < 0 || aLen > b.length - aBody) {
                    return false;
                }
                if (match && aNameIdx > 0 && aNameIdx < cpCount && "Code".equals(utf8ByIdx[aNameIdx])
                    && aLen >= 12) {
                    int codeLen = readU32(b, aBody + 4);
                    int codeOff = aBody + 8;
                    if (codeLen > 0 && codeLen <= aLen - 8) {
                        for (int pc = 0; pc < codeLen; ) {
                            int op = b[codeOff + pc] & 0xFF;
                            int step = skyInstrLength(b, codeOff, pc, codeLen);
                            if (step <= 0 || step > codeLen - pc) {
                                return false;
                            }
                            if (op == 0xB8 && step == 3) {
                                int mr = readU16(b, codeOff + pc + 1);
                                if (mr > 0 && mr < cpCount && refTagByIdx[mr] == 10) {
                                    int ni = refNatByIdx[mr];
                                    if (ni > 0 && ni < cpCount
                                        && natNameByIdx[ni] > 0 && natNameByIdx[ni] < cpCount
                                        && natDescByIdx[ni] > 0 && natDescByIdx[ni] < cpCount
                                        && isMethodRef(b, codeOff + pc + 1, targetOwner, targetName, targetDesc,
                                            refTagByIdx, refClassByIdx, refNatByIdx,
                                            classNameByIdx, natNameByIdx, natDescByIdx, utf8ByIdx)) {
                                        return true;
                                    }
                                }
                            }
                            pc += step;
                        }
                    }
                    return false;
                }
                pos = aBody + aLen;
            }
        }
        return false;
    }

    private static int skipClassAttributesChecked(byte[] b, int countPos) {
        if (countPos + 2 > b.length) {
            return -1;
        }
        int count = readU16(b, countPos);
        int pos = countPos + 2;
        for (int i = 0; i < count; i++) {
            if (pos + 6 > b.length) {
                return -1;
            }
            int len = readU32(b, pos + 2);
            pos += 6;
            if (len < 0 || len > b.length - pos) {
                return -1;
            }
            pos += len;
        }
        return pos;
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

    private static final String GBUFFER_PHASE_METHOD = "onGbufferPhase";
    private static final String GBUFFER_PHASE_DESC = "(IZ)V";
    private static final String RENDER_STAGE_METHOD = "onRenderStage";
    private static final String RENDER_STAGE_DESC = "(I)V";
    private static final String SUN_TEXTURE_PATH = "textures/environment/sun.png";
    private static final String MOON_TEXTURE_PATH = "textures/environment/moon_phases.png";
    private static final String SUPPLIER_SHADER_DESC = "(Ljava/util/function/Supplier;)V";
    private static final String DEPTH_MASK_DESC = "(Z)V";
    private static final String SHADER_COLOR_DESC = "(FFFF)V";

    /**
     * Convenience wrapper resolving {@code LevelRenderer.renderSky} and optional
     * {@code SUN_LOCATION}/{@code MOON_LOCATION} fields through {@code symbols}.
     *
     * @return patched classfile bytes, or {@code null} when unchanged, already patched, or unmatched.
     */
    static byte[] patchRenderSkySubStages(byte[] classBytes, SymbolTable symbols) {
        if (classBytes == null || symbols == null) {
            return null;
        }
        SymbolTable.Entry sky = symbols.findMethod(MOJANG_LEVEL_RENDERER, "renderSky", DESC_RENDER_SKY);
        if (sky == null || sky.name() == null || sky.name().isEmpty()) {
            return null;
        }
        String rtDesc = (sky.desc() != null && !sky.desc().isEmpty())
            ? sky.desc()
            : remapDescriptorStrict(DESC_RENDER_SKY, symbols);
        if (rtDesc == null) {
            return null;
        }
        SymbolTable.Entry sunF = symbols.findField(MOJANG_LEVEL_RENDERER, "SUN_LOCATION");
        SymbolTable.Entry moonF = symbols.findField(MOJANG_LEVEL_RENDERER, "MOON_LOCATION");
        return patchRenderSkySubStages(
            classBytes,
            sky.name(),
            rtDesc,
            sunF != null && !sunF.name().isEmpty() ? sunF.name() : null,
            moonF != null && !moonF.name().isEmpty() ? moonF.name() : null
        );
    }

    /**
     * Idempotently splits Minecraft 1.21.1 {@code LevelRenderer.renderSky} into its canonical
     * G-buffer stage and {@code MC_RENDER_STAGE_*} sub-stages using unobfuscated
     * {@code RenderSystem} call boundaries and {@code <clinit>}-discovered sun/moon texture fields.
     *
     * @return patched classfile bytes, or {@code null} when absent, already patched, or unmatched.
     */
    static byte[] patchRenderSkySubStages(byte[] classBytes, String methodName, String methodDesc) {
        return patchRenderSkySubStages(classBytes, methodName, methodDesc, null, null);
    }

    /**
     * Idempotently inserts {@code MarrowBridge.onRenderStage(int)} and
     * {@code MarrowBridge.onGbufferPhase(int, boolean)} transitions into {@code LevelRenderer.renderSky}
     * ({@code SKY}, {@code SUNSET}, {@code SKYTEXTURED} + {@code SUN}, {@code MOON}, return to
     * {@code SKYBASIC}, {@code STARS}, {@code VOID}, and {@code -1} reset before exit).
     *
     * <p>All insertion boundaries are resolved strictly from unobfuscated
     * {@code com/mojang/blaze3d/systems/RenderSystem} invocations, matching {@code <clinit>} texture
     * path constants (or explicit {@code SymbolTable} field overrides), and structured control flow.
     * Fails closed (returns {@code null}) when any anchor is missing or an unsupported Code
     * sub-attribute is present.
     */
    static byte[] patchRenderSkySubStages(
        byte[] classBytes,
        String methodName,
        String methodDesc,
        String sunFieldOverride,
        String moonFieldOverride
    ) {
        if (classBytes == null || classBytes.length < 24
            || methodName == null || methodName.isEmpty()
            || methodDesc == null || methodDesc.isEmpty()) {
            return null;
        }
        if (readU32(classBytes, 0) != 0xCAFEBABE) {
            throw new IllegalArgumentException("Bad classfile magic");
        }
        int origCpCount = readU16(classBytes, 8);
        if (origCpCount < 1) {
            throw new IllegalArgumentException("Invalid constant pool count: " + origCpCount);
        }
        int cpStart = 10;
        String[] utf8ByIdx = new String[origCpCount];
        int[] classNameByIdx = new int[origCpCount];
        int[] stringUtfByIdx = new int[origCpCount];
        int[] refClassByIdx = new int[origCpCount];
        int[] refNatByIdx = new int[origCpCount];
        int[] refTagByIdx = new int[origCpCount];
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
                    stringUtfByIdx[i] = readU16(classBytes, pos);
                    pos += 2;
                    break;
                case 9:
                case 10:
                case 11:
                    refTagByIdx[i] = tag;
                    refClassByIdx[i] = readU16(classBytes, pos);
                    refNatByIdx[i] = readU16(classBytes, pos + 2);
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
                case 16:
                case 19:
                case 20:
                    pos += 2;
                    break;
                case 17:
                case 18:
                    pos += 4;
                    break;
                default:
                    throw new IllegalArgumentException("Unsupported constant pool tag " + tag + " at index " + i);
            }
        }
        int cpEnd = pos;
        int headerAndFieldsStart = pos;
        int thisClassIdx = readU16(classBytes, pos + 2);
        String thisClassName = cpClassName(thisClassIdx, classNameByIdx, utf8ByIdx);
        if (thisClassName == null || thisClassName.isEmpty()) {
            return null;
        }
        pos += 6; // access_flags, this_class, super_class
        int ifaceCount = readU16(classBytes, pos);
        pos += 2 + ifaceCount * 2;
        int fieldCount = readU16(classBytes, pos);
        pos += 2;
        for (int i = 0; i < fieldCount; i++) {
            pos = skipClassAttributes(classBytes, pos + 6);
        }
        int methodsStart = pos;
        int methodCount = readU16(classBytes, pos);
        pos += 2;

        // First scan method table to find <clinit> (for sun/moon texture fields) and target renderSky.
        int clinitCodeBody = -1;
        int targetMethodIdx = -1;
        int targetCodeAttrPos = -1;
        int scan = pos;
        for (int i = 0; i < methodCount; i++) {
            int nameIdx = readU16(classBytes, scan + 2);
            int descIdx = readU16(classBytes, scan + 4);
            String mName = nameIdx < utf8ByIdx.length ? utf8ByIdx[nameIdx] : null;
            String mDesc = descIdx < utf8ByIdx.length ? utf8ByIdx[descIdx] : null;
            int attrCount = readU16(classBytes, scan + 6);
            int ap = scan + 8;
            boolean isClinit = "<clinit>".equals(mName) && "()V".equals(mDesc);
            boolean isTarget = targetMethodIdx < 0 && methodName.equals(mName) && methodDesc.equals(mDesc);
            for (int a = 0; a < attrCount; a++) {
                int aNameIdx = readU16(classBytes, ap);
                int aLen = readU32(classBytes, ap + 2);
                String aName = aNameIdx < utf8ByIdx.length ? utf8ByIdx[aNameIdx] : null;
                if ("Code".equals(aName)) {
                    if (isClinit && clinitCodeBody < 0 && aLen >= 8) {
                        clinitCodeBody = ap + 6;
                    } else if (isTarget && targetCodeAttrPos < 0 && aLen >= 8) {
                        targetMethodIdx = i;
                        targetCodeAttrPos = ap;
                    }
                }
                ap += 6 + aLen;
            }
            scan = ap;
        }
        if (targetMethodIdx < 0 || targetCodeAttrPos < 0) {
            return null;
        }

        String sunField = sunFieldOverride;
        String moonField = moonFieldOverride;
        if ((sunField == null || moonField == null) && clinitCodeBody >= 0) {
            String[] discovered = findSkyTextureFieldsInClinit(
                classBytes, clinitCodeBody, thisClassName,
                utf8ByIdx, classNameByIdx, stringUtfByIdx, refTagByIdx,
                refClassByIdx, refNatByIdx, natNameByIdx, natDescByIdx
            );
            if (sunField == null) {
                sunField = discovered[0];
            }
            if (moonField == null) {
                moonField = discovered[1];
            }
        }
        if (sunField == null || moonField == null) {
            return null;
        }

        // Reuse existing MarrowBridge constant-pool entries when present.
        int bridgeUtfIdx = -1;
        int bridgeClsIdx = -1;
        int phaseMrIdx = -1;
        int stageMrIdx = -1;
        for (int i = 1; i < origCpCount; i++) {
            if (bridgeUtfIdx < 0 && BRIDGE_CLASS.equals(utf8ByIdx[i])) {
                bridgeUtfIdx = i;
            }
            if (bridgeClsIdx < 0 && BRIDGE_CLASS.equals(cpClassName(i, classNameByIdx, utf8ByIdx))) {
                bridgeClsIdx = i;
            }
            if (refTagByIdx[i] == 10) {
                String own = cpClassName(refClassByIdx[i], classNameByIdx, utf8ByIdx);
                if (BRIDGE_CLASS.equals(own)) {
                    int ni = refNatByIdx[i];
                    String nm = (ni > 0 && ni < natNameByIdx.length) ? utf8ByIdx[natNameByIdx[ni]] : null;
                    String ds = (ni > 0 && ni < natDescByIdx.length) ? utf8ByIdx[natDescByIdx[ni]] : null;
                    if (phaseMrIdx < 0 && GBUFFER_PHASE_METHOD.equals(nm) && GBUFFER_PHASE_DESC.equals(ds)) {
                        phaseMrIdx = i;
                    } else if (stageMrIdx < 0 && RENDER_STAGE_METHOD.equals(nm) && RENDER_STAGE_DESC.equals(ds)) {
                        stageMrIdx = i;
                    }
                }
            }
        }

        int codeBody = targetCodeAttrPos + 6;
        int codeBodyLen = readU32(classBytes, targetCodeAttrPos + 2);
        int maxStack = readU16(classBytes, codeBody);
        int maxLocals = readU16(classBytes, codeBody + 2);
        int codeLen = readU32(classBytes, codeBody + 4);
        int codeOff = codeBody + 8;
        if (codeLen <= 0 || codeLen > codeBodyLen - 8 || maxStack > MAX_U2 - 2) {
            return null;
        }

        // Decode instruction stream of renderSky.
        int[] oldPc = new int[Math.max(16, codeLen / 2)];
        int[] oldLen = new int[oldPc.length];
        int[] oldOp = new int[oldPc.length];
        int instrCount = 0;
        int pc = 0;
        while (pc < codeLen) {
            int op = classBytes[codeOff + pc] & 0xFF;
            int len = skyInstrLength(classBytes, codeOff, pc, codeLen);
            if (len <= 0 || pc + len > codeLen) {
                return null;
            }
            if (instrCount == oldPc.length) {
                int grow = oldPc.length * 2;
                oldPc = java.util.Arrays.copyOf(oldPc, grow);
                oldLen = java.util.Arrays.copyOf(oldLen, grow);
                oldOp = java.util.Arrays.copyOf(oldOp, grow);
            }
            oldPc[instrCount] = pc;
            oldLen[instrCount] = len;
            oldOp[instrCount] = op;
            instrCount++;
            pc += len;
        }

        // Idempotency: return null if renderSky already calls MarrowBridge.onRenderStage(int).
        if (stageMrIdx > 0) {
            for (int i = 0; i < instrCount; i++) {
                if (oldOp[i] == 0xB8 && readU16(classBytes, codeOff + oldPc[i] + 1) == stageMrIdx) {
                    return null;
                }
            }
        }

        // Locate all 8 canonical renderSky boundaries in strict control-flow order.
        int skyIdx = -1;
        for (int i = 1; i < instrCount; i++) {
            if (oldOp[i] == 0xB8 && oldOp[i - 1] == 0x03
                && isMethodRef(classBytes, codeOff + oldPc[i] + 1, MOJANG_RENDER_SYSTEM, "depthMask",
                    DEPTH_MASK_DESC, refTagByIdx, refClassByIdx, refNatByIdx, classNameByIdx,
                    natNameByIdx, natDescByIdx, utf8ByIdx)) {
                skyIdx = i;
                break;
            }
        }
        int enableBlendIdx = findInvokeStaticAfter(
            classBytes, codeOff, oldPc, oldOp, instrCount, skyIdx + 1,
            MOJANG_RENDER_SYSTEM, "enableBlend", "()V",
            refTagByIdx, refClassByIdx, refNatByIdx, classNameByIdx, natNameByIdx, natDescByIdx, utf8ByIdx);
        int blendSepIdx = findInvokeStaticAfter(
            classBytes, codeOff, oldPc, oldOp, instrCount, enableBlendIdx + 1,
            MOJANG_RENDER_SYSTEM, "blendFuncSeparate", null,
            refTagByIdx, refClassByIdx, refNatByIdx, classNameByIdx, natNameByIdx, natDescByIdx, utf8ByIdx);
        if (skyIdx < 0 || enableBlendIdx < 0 || blendSepIdx < 0) {
            return null;
        }
        int sunsetIdx = findInvokeStaticBetween(
            classBytes, codeOff, oldPc, oldOp, enableBlendIdx + 1, blendSepIdx,
            MOJANG_RENDER_SYSTEM, "setShader", SUPPLIER_SHADER_DESC,
            refTagByIdx, refClassByIdx, refNatByIdx, classNameByIdx, natNameByIdx, natDescByIdx, utf8ByIdx);
        int sunIdx = findSetShaderTextureForField(
            classBytes, codeOff, oldPc, oldOp, instrCount, blendSepIdx + 1,
            thisClassName, sunField,
            refTagByIdx, refClassByIdx, refNatByIdx, classNameByIdx, natNameByIdx, natDescByIdx, utf8ByIdx);
        int moonIdx = findSetShaderTextureForField(
            classBytes, codeOff, oldPc, oldOp, instrCount, sunIdx + 1,
            thisClassName, moonField,
            refTagByIdx, refClassByIdx, refNatByIdx, classNameByIdx, natNameByIdx, natDescByIdx, utf8ByIdx);
        if (sunsetIdx < 0 || sunIdx < 0 || moonIdx < 0) {
            return null;
        }

        // Identify the single-argument void static draw call (BufferUploader.drawWithShader) between
        // sun and moon, then locate its matching invocation right after the moon quad setup.
        String sunDrawOwner = null;
        String sunDrawName = null;
        String sunDrawDesc = null;
        for (int i = sunIdx + 1; i < moonIdx; i++) {
            if (oldOp[i] == 0xB8) {
                int mr = readU16(classBytes, codeOff + oldPc[i] + 1);
                if (mr > 0 && mr < refTagByIdx.length && refTagByIdx[mr] == 10) {
                    String own = cpClassName(refClassByIdx[mr], classNameByIdx, utf8ByIdx);
                    int ni = refNatByIdx[mr];
                    String nm = (ni > 0 && ni < natNameByIdx.length) ? utf8ByIdx[natNameByIdx[ni]] : null;
                    String ds = (ni > 0 && ni < natDescByIdx.length) ? utf8ByIdx[natDescByIdx[ni]] : null;
                    if (own != null && nm != null && ds != null
                        && !MOJANG_RENDER_SYSTEM.equals(own) && !BRIDGE_CLASS.equals(own)
                        && ds.startsWith("(L") && ds.endsWith(";)V") && ds.indexOf(';') == ds.length() - 3) {
                        sunDrawOwner = own;
                        sunDrawName = nm;
                        sunDrawDesc = ds;
                        break;
                    }
                }
            }
        }
        int moonDrawIdx = sunDrawOwner == null ? -1 : findInvokeStaticAfter(
            classBytes, codeOff, oldPc, oldOp, instrCount, moonIdx + 1,
            sunDrawOwner, sunDrawName, sunDrawDesc,
            refTagByIdx, refClassByIdx, refNatByIdx, classNameByIdx, natNameByIdx, natDescByIdx, utf8ByIdx);
        int disableBlendIdx = moonDrawIdx < 0 ? -1 : findInvokeStaticAfter(
            classBytes, codeOff, oldPc, oldOp, instrCount, moonDrawIdx + 1,
            MOJANG_RENDER_SYSTEM, "disableBlend", "()V",
            refTagByIdx, refClassByIdx, refNatByIdx, classNameByIdx, natNameByIdx, natDescByIdx, utf8ByIdx);
        if (moonDrawIdx < 0 || disableBlendIdx < 0) {
            return null;
        }

        // Stars branch: ifle skipping past the star draw block, with setShaderColor inside.
        int starsIdx = -1;
        for (int i = moonDrawIdx + 1; i < disableBlendIdx; i++) {
            if (oldOp[i] == 0x9E) { // ifle
                int skipPc = oldPc[i] + readS16(classBytes, codeOff + oldPc[i] + 1);
                if (skipPc > oldPc[i] && skipPc <= oldPc[disableBlendIdx]) {
                    for (int j = i + 1; j < disableBlendIdx && oldPc[j] < skipPc; j++) {
                        if (oldOp[j] == 0xB8
                            && isMethodRef(classBytes, codeOff + oldPc[j] + 1, MOJANG_RENDER_SYSTEM,
                                "setShaderColor", SHADER_COLOR_DESC, refTagByIdx, refClassByIdx,
                                refNatByIdx, classNameByIdx, natNameByIdx, natDescByIdx, utf8ByIdx)) {
                            starsIdx = j;
                            break;
                        }
                    }
                    break;
                }
            }
        }

        int depthMaskTrueIdx = -1;
        for (int i = disableBlendIdx + 1; i < instrCount; i++) {
            if (oldOp[i] == 0xB8 && oldOp[i - 1] == 0x04
                && isMethodRef(classBytes, codeOff + oldPc[i] + 1, MOJANG_RENDER_SYSTEM, "depthMask",
                    DEPTH_MASK_DESC, refTagByIdx, refClassByIdx, refNatByIdx, classNameByIdx,
                    natNameByIdx, natDescByIdx, utf8ByIdx)) {
                depthMaskTrueIdx = i;
                break;
            }
        }
        if (starsIdx < 0 || depthMaskTrueIdx < 0) {
            return null;
        }

        // Void disc branch: dcmpg/dcmpl + ifge skipping past the dark lower-hemisphere draw.
        int voidIdx = -1;
        for (int i = disableBlendIdx + 1; i < depthMaskTrueIdx; i++) {
            if (oldOp[i] == 0x9C && (oldOp[i - 1] == 0x98 || oldOp[i - 1] == 0x97)) { // ifge after dcmpg/dcmpl
                int skipPc = oldPc[i] + readS16(classBytes, codeOff + oldPc[i] + 1);
                if (skipPc > oldPc[i] && skipPc <= oldPc[depthMaskTrueIdx]) {
                    voidIdx = i;
                    break;
                }
            }
        }
        if (voidIdx < 0) {
            return null;
        }

        // Append only the missing MarrowBridge constant-pool entries.
        java.io.ByteArrayOutputStream cpExtra = new java.io.ByteArrayOutputStream(96);
        int nextIdx = origCpCount;
        if (bridgeClsIdx < 0) {
            if (bridgeUtfIdx < 0) {
                bridgeUtfIdx = nextIdx++;
                writeUtf8Cp(cpExtra, BRIDGE_CLASS);
            }
            bridgeClsIdx = nextIdx++;
            cpExtra.write(7);
            writeU16(cpExtra, bridgeUtfIdx);
        }
        if (phaseMrIdx < 0) {
            int nmIdx = nextIdx++;
            writeUtf8Cp(cpExtra, GBUFFER_PHASE_METHOD);
            int dsIdx = nextIdx++;
            writeUtf8Cp(cpExtra, GBUFFER_PHASE_DESC);
            int natIdx = nextIdx++;
            cpExtra.write(12);
            writeU16(cpExtra, nmIdx);
            writeU16(cpExtra, dsIdx);
            phaseMrIdx = nextIdx++;
            cpExtra.write(10);
            writeU16(cpExtra, bridgeClsIdx);
            writeU16(cpExtra, natIdx);
        }
        if (stageMrIdx < 0) {
            int nmIdx = nextIdx++;
            writeUtf8Cp(cpExtra, RENDER_STAGE_METHOD);
            int dsIdx = nextIdx++;
            writeUtf8Cp(cpExtra, RENDER_STAGE_DESC);
            int natIdx = nextIdx++;
            cpExtra.write(12);
            writeU16(cpExtra, nmIdx);
            writeU16(cpExtra, dsIdx);
            stageMrIdx = nextIdx++;
            cpExtra.write(10);
            writeU16(cpExtra, bridgeClsIdx);
            writeU16(cpExtra, natIdx);
        }
        if (nextIdx > MAX_U2) {
            return null;
        }

        byte[][] afterSnippet = new byte[instrCount][];
        afterSnippet[skyIdx] = encodeRenderStageCall(stageMrIdx, ShaderGbufferBridge.MC_RENDER_STAGE_SKY);
        afterSnippet[sunsetIdx] = encodeRenderStageCall(stageMrIdx, ShaderGbufferBridge.MC_RENDER_STAGE_SUNSET);
        afterSnippet[sunIdx] = concatBytes(
            encodeGbufferPhaseCall(phaseMrIdx, ShaderGbufferBridge.STAGE_GBUFFERS_SKYTEXTURED, true),
            encodeRenderStageCall(stageMrIdx, ShaderGbufferBridge.MC_RENDER_STAGE_SUN)
        );
        afterSnippet[moonIdx] = encodeRenderStageCall(stageMrIdx, ShaderGbufferBridge.MC_RENDER_STAGE_MOON);
        afterSnippet[moonDrawIdx] = encodeGbufferPhaseCall(
            phaseMrIdx, ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, true);
        afterSnippet[starsIdx] = encodeRenderStageCall(stageMrIdx, ShaderGbufferBridge.MC_RENDER_STAGE_STARS);
        afterSnippet[voidIdx] = encodeRenderStageCall(stageMrIdx, ShaderGbufferBridge.MC_RENDER_STAGE_VOID);
        afterSnippet[depthMaskTrueIdx] = encodeRenderStageCall(stageMrIdx, -1);

        byte[] newCodeBody = rewriteCodeWithAfterSnippets(
            classBytes, codeBody, codeBodyLen, maxStack + 2, maxLocals,
            codeOff, codeLen, oldPc, oldLen, oldOp, instrCount, afterSnippet, utf8ByIdx
        );
        if (newCodeBody == null) {
            return null;
        }

        java.io.ByteArrayOutputStream methodsOut = new java.io.ByteArrayOutputStream(
            classBytes.length - methodsStart + newCodeBody.length);
        writeU16(methodsOut, methodCount);
        int mp = pos;
        for (int i = 0; i < methodCount; i++) {
            methodsOut.write(classBytes, mp, 6);
            int attrCount = readU16(classBytes, mp + 6);
            writeU16(methodsOut, attrCount);
            mp += 8;
            for (int a = 0; a < attrCount; a++) {
                int aNameIdx = readU16(classBytes, mp);
                int aLen = readU32(classBytes, mp + 2);
                if (mp == targetCodeAttrPos) {
                    writeU16(methodsOut, aNameIdx);
                    writeU32(methodsOut, newCodeBody.length);
                    methodsOut.write(newCodeBody, 0, newCodeBody.length);
                } else {
                    methodsOut.write(classBytes, mp, 6 + aLen);
                }
                mp += 6 + aLen;
            }
        }
        int classAttrsStart = mp;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(
            classBytes.length + cpExtra.size() + 128);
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

    private static String[] findSkyTextureFieldsInClinit(
        byte[] b, int codeBody, String thisClassName,
        String[] utf8ByIdx, int[] classNameByIdx, int[] stringUtfByIdx,
        int[] refTagByIdx, int[] refClassByIdx, int[] refNatByIdx,
        int[] natNameByIdx, int[] natDescByIdx
    ) {
        String[] out = new String[2];
        int codeLen = readU32(b, codeBody + 4);
        int codeOff = codeBody + 8;
        if (codeLen <= 0 || codeOff + codeLen > b.length) {
            return out;
        }
        int pendingSlot = -1;
        int stepsSinceLdc = 0;
        int pc = 0;
        while (pc < codeLen) {
            int op = b[codeOff + pc] & 0xFF;
            int len = skyInstrLength(b, codeOff, pc, codeLen);
            if (len <= 0 || pc + len > codeLen) {
                break;
            }
            if (op == 0x12 || op == 0x13) { // ldc / ldc_w
                int idx = op == 0x12 ? (b[codeOff + pc + 1] & 0xFF) : readU16(b, codeOff + pc + 1);
                String lit = (idx > 0 && idx < stringUtfByIdx.length && stringUtfByIdx[idx] > 0)
                    ? utf8ByIdx[stringUtfByIdx[idx]] : null;
                if (SUN_TEXTURE_PATH.equals(lit)) {
                    pendingSlot = 0;
                    stepsSinceLdc = 0;
                } else if (MOON_TEXTURE_PATH.equals(lit)) {
                    pendingSlot = 1;
                    stepsSinceLdc = 0;
                } else {
                    pendingSlot = -1;
                }
            } else if (pendingSlot >= 0) {
                stepsSinceLdc++;
                if (op == 0xB3 && stepsSinceLdc <= 3) { // putstatic
                    int fr = readU16(b, codeOff + pc + 1);
                    if (fr > 0 && fr < refTagByIdx.length && refTagByIdx[fr] == 9) {
                        String own = cpClassName(refClassByIdx[fr], classNameByIdx, utf8ByIdx);
                        int ni = refNatByIdx[fr];
                        String nm = (ni > 0 && ni < natNameByIdx.length) ? utf8ByIdx[natNameByIdx[ni]] : null;
                        String ds = (ni > 0 && ni < natDescByIdx.length) ? utf8ByIdx[natDescByIdx[ni]] : null;
                        if (thisClassName.equals(own) && nm != null && ds != null
                            && ds.startsWith("L") && ds.endsWith(";")) {
                            out[pendingSlot] = nm;
                        }
                    }
                    pendingSlot = -1;
                } else if (op != 0xB8 || stepsSinceLdc > 3) {
                    pendingSlot = -1;
                }
            }
            pc += len;
        }
        return out;
    }

    private static int findSetShaderTextureForField(
        byte[] b, int codeOff, int[] oldPc, int[] oldOp, int instrCount, int fromIdx,
        String thisClassName, String fieldName,
        int[] refTagByIdx, int[] refClassByIdx, int[] refNatByIdx,
        int[] classNameByIdx, int[] natNameByIdx, int[] natDescByIdx, String[] utf8ByIdx
    ) {
        if (fromIdx < 1 || fieldName == null) {
            return -1;
        }
        for (int i = fromIdx; i < instrCount; i++) {
            if (oldOp[i] == 0xB8 && oldOp[i - 1] == 0xB2) { // getstatic; invokestatic
                int fr = readU16(b, codeOff + oldPc[i - 1] + 1);
                if (fr <= 0 || fr >= refTagByIdx.length || refTagByIdx[fr] != 9) {
                    continue;
                }
                String fOwn = cpClassName(refClassByIdx[fr], classNameByIdx, utf8ByIdx);
                int fNi = refNatByIdx[fr];
                String fNm = (fNi > 0 && fNi < natNameByIdx.length) ? utf8ByIdx[natNameByIdx[fNi]] : null;
                String fDs = (fNi > 0 && fNi < natDescByIdx.length) ? utf8ByIdx[natDescByIdx[fNi]] : null;
                if (!thisClassName.equals(fOwn) || !fieldName.equals(fNm) || fDs == null) {
                    continue;
                }
                String expectedDesc = "(I" + fDs + ")V";
                if (isMethodRef(b, codeOff + oldPc[i] + 1, MOJANG_RENDER_SYSTEM, "setShaderTexture",
                    expectedDesc, refTagByIdx, refClassByIdx, refNatByIdx, classNameByIdx,
                    natNameByIdx, natDescByIdx, utf8ByIdx)) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static int findInvokeStaticAfter(
        byte[] b, int codeOff, int[] oldPc, int[] oldOp, int instrCount, int fromIdx,
        String owner, String name, String descOrNull,
        int[] refTagByIdx, int[] refClassByIdx, int[] refNatByIdx,
        int[] classNameByIdx, int[] natNameByIdx, int[] natDescByIdx, String[] utf8ByIdx
    ) {
        return findInvokeStaticBetween(
            b, codeOff, oldPc, oldOp, fromIdx, instrCount, owner, name, descOrNull,
            refTagByIdx, refClassByIdx, refNatByIdx, classNameByIdx, natNameByIdx, natDescByIdx, utf8ByIdx);
    }

    private static int findInvokeStaticBetween(
        byte[] b, int codeOff, int[] oldPc, int[] oldOp, int fromIdx, int toExclusive,
        String owner, String name, String descOrNull,
        int[] refTagByIdx, int[] refClassByIdx, int[] refNatByIdx,
        int[] classNameByIdx, int[] natNameByIdx, int[] natDescByIdx, String[] utf8ByIdx
    ) {
        if (fromIdx < 0 || fromIdx >= toExclusive) {
            return -1;
        }
        for (int i = fromIdx; i < toExclusive; i++) {
            if (oldOp[i] == 0xB8 && isMethodRef(
                b, codeOff + oldPc[i] + 1, owner, name, descOrNull,
                refTagByIdx, refClassByIdx, refNatByIdx, classNameByIdx, natNameByIdx, natDescByIdx, utf8ByIdx)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isMethodRef(
        byte[] b, int cpIdxOff, String owner, String name, String descOrNull,
        int[] refTagByIdx, int[] refClassByIdx, int[] refNatByIdx,
        int[] classNameByIdx, int[] natNameByIdx, int[] natDescByIdx, String[] utf8ByIdx
    ) {
        int mr = readU16(b, cpIdxOff);
        if (mr <= 0 || mr >= refTagByIdx.length || refTagByIdx[mr] != 10) {
            return false;
        }
        String own = cpClassName(refClassByIdx[mr], classNameByIdx, utf8ByIdx);
        int ni = refNatByIdx[mr];
        String nm = (ni > 0 && ni < natNameByIdx.length) ? utf8ByIdx[natNameByIdx[ni]] : null;
        String ds = (ni > 0 && ni < natDescByIdx.length) ? utf8ByIdx[natDescByIdx[ni]] : null;
        if (!owner.equals(own) || !name.equals(nm) || ds == null) {
            return false;
        }
        return descOrNull == null ? ds.endsWith(")V") : descOrNull.equals(ds);
    }

    private static String cpClassName(int classIdx, int[] classNameByIdx, String[] utf8ByIdx) {
        if (classIdx <= 0 || classIdx >= classNameByIdx.length) {
            return null;
        }
        int ni = classNameByIdx[classIdx];
        return (ni > 0 && ni < utf8ByIdx.length) ? utf8ByIdx[ni] : null;
    }

    private static byte[] encodeRenderStageCall(int stageMrIdx, int mcRenderStage) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(6);
        emitPushInt(out, mcRenderStage);
        out.write(0xB8);
        writeU16(out, stageMrIdx);
        return out.toByteArray();
    }

    private static byte[] encodeGbufferPhaseCall(int phaseMrIdx, int stage, boolean enter) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(8);
        emitPushInt(out, stage);
        emitPushInt(out, enter ? 1 : 0);
        out.write(0xB8);
        writeU16(out, phaseMrIdx);
        return out.toByteArray();
    }

    private static void emitPushInt(java.io.ByteArrayOutputStream out, int v) {
        if (v >= -1 && v <= 5) {
            out.write(0x03 + v);
        } else if (v >= Byte.MIN_VALUE && v <= Byte.MAX_VALUE) {
            out.write(0x10);
            out.write(v & 0xFF);
        } else {
            out.write(0x11);
            writeU16(out, v & 0xFFFF);
        }
    }

    private static byte[] concatBytes(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static byte[] rewriteCodeWithAfterSnippets(
        byte[] b, int body, int bodyLen, int newMaxStack, int maxLocals,
        int codeOff, int codeLen, int[] oldPc, int[] oldLen, int[] oldOp,
        int instrCount, byte[][] afterSnippet, String[] utf8ByIdx
    ) {
        int[] newPc = new int[instrCount];
        boolean changed = true;
        int newCodeLen = 0;
        for (int iter = 0; iter < 8 && changed; iter++) {
            changed = false;
            int cur = 0;
            for (int i = 0; i < instrCount; i++) {
                if (newPc[i] != cur) {
                    newPc[i] = cur;
                    changed = true;
                }
                int op = oldOp[i];
                int rLen = oldLen[i];
                if (op == 0xAA || op == 0xAB) {
                    int oldPad = (4 - ((oldPc[i] + 1) & 3)) & 3;
                    int newPad = (4 - ((cur + 1) & 3)) & 3;
                    rLen = oldLen[i] - oldPad + newPad;
                }
                cur += rLen;
                byte[] snip = afterSnippet[i];
                if (snip != null) {
                    cur += snip.length;
                }
            }
            newCodeLen = cur;
        }
        if (changed || newCodeLen <= 0 || newCodeLen >= MAX_U2) {
            return null;
        }
        int[] oldToNew = new int[codeLen + 1];
        java.util.Arrays.fill(oldToNew, -1);
        for (int i = 0; i < instrCount; i++) {
            oldToNew[oldPc[i]] = newPc[i];
        }
        oldToNew[codeLen] = newCodeLen;

        java.io.ByteArrayOutputStream codeOut = new java.io.ByteArrayOutputStream(newCodeLen);
        for (int i = 0; i < instrCount; i++) {
            int pc = oldPc[i];
            int len = oldLen[i];
            int op = oldOp[i];
            int nPc = newPc[i];
            if ((op >= 0x99 && op <= 0xA8) || op == 0xC6 || op == 0xC7) {
                int target = pc + readS16(b, codeOff + pc + 1);
                if (target < 0 || target >= codeLen || oldToNew[target] < 0) {
                    return null;
                }
                int delta = oldToNew[target] - nPc;
                if (delta < Short.MIN_VALUE || delta > Short.MAX_VALUE) {
                    return null;
                }
                codeOut.write(op);
                writeU16(codeOut, delta & 0xFFFF);
            } else if (op == 0xC8 || op == 0xC9) {
                int target = pc + readU32(b, codeOff + pc + 1);
                if (target < 0 || target >= codeLen || oldToNew[target] < 0) {
                    return null;
                }
                codeOut.write(op);
                writeU32(codeOut, oldToNew[target] - nPc);
            } else if (op == 0xAA) { // tableswitch
                int oldPad = (4 - ((pc + 1) & 3)) & 3;
                int newPad = (4 - ((nPc + 1) & 3)) & 3;
                int sOff = codeOff + pc + 1 + oldPad;
                int defTarget = pc + readU32(b, sOff);
                int low = readU32(b, sOff + 4);
                int high = readU32(b, sOff + 8);
                if (defTarget < 0 || defTarget >= codeLen || oldToNew[defTarget] < 0) {
                    return null;
                }
                codeOut.write(op);
                for (int k = 0; k < newPad; k++) {
                    codeOut.write(0);
                }
                writeU32(codeOut, oldToNew[defTarget] - nPc);
                writeU32(codeOut, low);
                writeU32(codeOut, high);
                int count = high - low + 1;
                for (int k = 0; k < count; k++) {
                    int t = pc + readU32(b, sOff + 12 + k * 4);
                    if (t < 0 || t >= codeLen || oldToNew[t] < 0) {
                        return null;
                    }
                    writeU32(codeOut, oldToNew[t] - nPc);
                }
            } else if (op == 0xAB) { // lookupswitch
                int oldPad = (4 - ((pc + 1) & 3)) & 3;
                int newPad = (4 - ((nPc + 1) & 3)) & 3;
                int sOff = codeOff + pc + 1 + oldPad;
                int defTarget = pc + readU32(b, sOff);
                int npairs = readU32(b, sOff + 4);
                if (defTarget < 0 || defTarget >= codeLen || oldToNew[defTarget] < 0) {
                    return null;
                }
                codeOut.write(op);
                for (int k = 0; k < newPad; k++) {
                    codeOut.write(0);
                }
                writeU32(codeOut, oldToNew[defTarget] - nPc);
                writeU32(codeOut, npairs);
                for (int k = 0; k < npairs; k++) {
                    int match = readU32(b, sOff + 8 + k * 8);
                    int t = pc + readU32(b, sOff + 12 + k * 8);
                    if (t < 0 || t >= codeLen || oldToNew[t] < 0) {
                        return null;
                    }
                    writeU32(codeOut, match);
                    writeU32(codeOut, oldToNew[t] - nPc);
                }
            } else {
                codeOut.write(b, codeOff + pc, len);
            }
            byte[] snip = afterSnippet[i];
            if (snip != null) {
                codeOut.write(snip, 0, snip.length);
            }
        }
        byte[] newCode = codeOut.toByteArray();
        if (newCode.length != newCodeLen) {
            return null;
        }

        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(bodyLen + (newCodeLen - codeLen) + 32);
        writeU16(out, newMaxStack);
        writeU16(out, maxLocals);
        writeU32(out, newCodeLen);
        out.write(newCode, 0, newCodeLen);

        int pos = codeOff + codeLen;
        int exCount = readU16(b, pos);
        pos += 2;
        writeU16(out, exCount);
        for (int i = 0; i < exCount; i++) {
            int sp = readU16(b, pos);
            int ep = readU16(b, pos + 2);
            int hp = readU16(b, pos + 4);
            int ct = readU16(b, pos + 6);
            if (sp > codeLen || ep > codeLen || hp >= codeLen
                || oldToNew[sp] < 0 || oldToNew[ep] < 0 || oldToNew[hp] < 0) {
                return null;
            }
            writeU16(out, oldToNew[sp]);
            writeU16(out, oldToNew[ep]);
            writeU16(out, oldToNew[hp]);
            writeU16(out, ct);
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
                return null;
            }
            String aName = aNameIdx < utf8ByIdx.length ? utf8ByIdx[aNameIdx] : null;
            if ("StackMapTable".equals(aName)) {
                byte[] remapped = remapStackMapTable(b, aBody, aLen, oldToNew, codeLen);
                if (remapped == null) {
                    return null;
                }
                writeU16(out, aNameIdx);
                writeU32(out, remapped.length);
                out.write(remapped, 0, remapped.length);
            } else if ("LineNumberTable".equals(aName) && aLen >= 2) {
                int n = readU16(b, aBody);
                if (2 + n * 4 != aLen) {
                    return null;
                }
                writeU16(out, aNameIdx);
                writeU32(out, aLen);
                writeU16(out, n);
                for (int k = 0; k < n; k++) {
                    int sp = readU16(b, aBody + 2 + k * 4);
                    if (sp > codeLen || oldToNew[sp] < 0) {
                        return null;
                    }
                    writeU16(out, oldToNew[sp]);
                    writeU16(out, readU16(b, aBody + 4 + k * 4));
                }
            } else if (("LocalVariableTable".equals(aName) || "LocalVariableTypeTable".equals(aName)) && aLen >= 2) {
                int n = readU16(b, aBody);
                if (2 + n * 10 != aLen) {
                    return null;
                }
                writeU16(out, aNameIdx);
                writeU32(out, aLen);
                writeU16(out, n);
                for (int k = 0; k < n; k++) {
                    int q = aBody + 2 + k * 10;
                    int sp = readU16(b, q);
                    int ln = readU16(b, q + 2);
                    int ep = sp + ln;
                    if (sp > codeLen || ep > codeLen || oldToNew[sp] < 0 || oldToNew[ep] < oldToNew[sp]) {
                        return null;
                    }
                    writeU16(out, oldToNew[sp]);
                    writeU16(out, oldToNew[ep] - oldToNew[sp]);
                    out.write(b, q + 4, 6);
                }
            } else if ("RuntimeVisibleTypeAnnotations".equals(aName)
                || "RuntimeInvisibleTypeAnnotations".equals(aName)
                || "CharacterRangeTable".equals(aName)) {
                return null;
            } else {
                out.write(b, pos, 6 + aLen);
            }
            pos = aBody + aLen;
        }
        return out.toByteArray();
    }

    private static byte[] remapStackMapTable(byte[] b, int aBody, int aLen, int[] oldToNew, int codeLen) {
        if (aLen < 2) {
            return null;
        }
        int end = aBody + aLen;
        int count = readU16(b, aBody);
        int p = aBody + 2;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(aLen + 16);
        writeU16(out, count);
        int prevOld = -1;
        int prevNew = -1;
        for (int i = 0; i < count; i++) {
            if (p >= end) {
                return null;
            }
            int tag = b[p++] & 0xFF;
            int rawDelta;
            if (tag <= 63) {
                rawDelta = tag;
            } else if (tag <= 127) {
                rawDelta = tag - 64;
            } else if (tag == 247 || (tag >= 248 && tag <= 255)) {
                if (p > end - 2) {
                    return null;
                }
                rawDelta = readU16(b, p);
                p += 2;
            } else {
                return null;
            }
            int oldOff = (i == 0) ? rawDelta : (prevOld + 1 + rawDelta);
            if (oldOff < 0 || oldOff >= codeLen || oldToNew[oldOff] < 0) {
                return null;
            }
            int newOff = oldToNew[oldOff];
            int newDelta = (i == 0) ? newOff : (newOff - prevNew - 1);
            if (newDelta < 0 || newDelta > MAX_U2) {
                return null;
            }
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
                p = copyRemappedVerifType(b, p, end, oldToNew, codeLen, out);
                if (p < 0) {
                    return null;
                }
            } else if (tag == 247) {
                out.write(247);
                writeU16(out, newDelta);
                p = copyRemappedVerifType(b, p, end, oldToNew, codeLen, out);
                if (p < 0) {
                    return null;
                }
            } else if (tag <= 251) {
                out.write(tag);
                writeU16(out, newDelta);
            } else if (tag <= 254) {
                out.write(tag);
                writeU16(out, newDelta);
                int nLoc = tag - 251;
                for (int k = 0; k < nLoc; k++) {
                    p = copyRemappedVerifType(b, p, end, oldToNew, codeLen, out);
                    if (p < 0) {
                        return null;
                    }
                }
            } else {
                out.write(255);
                writeU16(out, newDelta);
                if (p > end - 2) {
                    return null;
                }
                int nLoc = readU16(b, p);
                p += 2;
                writeU16(out, nLoc);
                for (int k = 0; k < nLoc; k++) {
                    p = copyRemappedVerifType(b, p, end, oldToNew, codeLen, out);
                    if (p < 0) {
                        return null;
                    }
                }
                if (p > end - 2) {
                    return null;
                }
                int nStk = readU16(b, p);
                p += 2;
                writeU16(out, nStk);
                for (int k = 0; k < nStk; k++) {
                    p = copyRemappedVerifType(b, p, end, oldToNew, codeLen, out);
                    if (p < 0) {
                        return null;
                    }
                }
            }
            prevOld = oldOff;
            prevNew = newOff;
        }
        return p == end ? out.toByteArray() : null;
    }

    private static int copyRemappedVerifType(
        byte[] b, int p, int end, int[] oldToNew, int codeLen, java.io.ByteArrayOutputStream out
    ) {
        if (p >= end) {
            return -1;
        }
        int vt = b[p++] & 0xFF;
        out.write(vt);
        if (vt <= 6) {
            return p;
        }
        if (vt == 7) {
            if (p > end - 2) {
                return -1;
            }
            writeU16(out, readU16(b, p));
            return p + 2;
        }
        if (vt == 8) {
            if (p > end - 2) {
                return -1;
            }
            int off = readU16(b, p);
            if (off >= codeLen || oldToNew[off] < 0 || oldToNew[off] >= MAX_U2) {
                return -1;
            }
            writeU16(out, oldToNew[off]);
            return p + 2;
        }
        return -1;
    }

    private static int skyInstrLength(byte[] b, int codeOff, int pc, int codeLen) {
        int op = b[codeOff + pc] & 0xFF;
        if (op <= 0x0F || (op >= 0x1A && op <= 0x35) || (op >= 0x3B && op <= 0x83)
            || (op >= 0x85 && op <= 0x98) || (op >= 0xAC && op <= 0xB1)
            || op == 0xBE || op == 0xBF || op == 0xC2 || op == 0xC3) {
            return 1;
        }
        if (op == 0x10 || op == 0x12 || (op >= 0x15 && op <= 0x19)
            || (op >= 0x36 && op <= 0x3A) || op == 0xA9 || op == 0xBC) {
            return 2;
        }
        if (op == 0x11 || op == 0x13 || op == 0x14 || op == 0x84
            || (op >= 0x99 && op <= 0xA8) || (op >= 0xB2 && op <= 0xB8)
            || op == 0xBB || op == 0xBD || op == 0xC0 || op == 0xC1
            || op == 0xC6 || op == 0xC7) {
            return 3;
        }
        if (op == 0xC5) {
            return 4;
        }
        if (op == 0xB9 || op == 0xBA || op == 0xC8 || op == 0xC9) {
            return 5;
        }
        if (op == 0xAA) { // tableswitch
            int pad = (4 - ((pc + 1) & 3)) & 3;
            int off = pc + 1 + pad;
            if (off > codeLen - 12) {
                return -1;
            }
            int low = readU32(b, codeOff + off + 4);
            int high = readU32(b, codeOff + off + 8);
            if (high < low) {
                return -1;
            }
            long count = (long) high - (long) low + 1L;
            long total = 1L + pad + 12L + count * 4L;
            return total > codeLen - pc ? -1 : (int) total;
        }
        if (op == 0xAB) { // lookupswitch
            int pad = (4 - ((pc + 1) & 3)) & 3;
            int off = pc + 1 + pad;
            if (off > codeLen - 8) {
                return -1;
            }
            int npairs = readU32(b, codeOff + off + 4);
            if (npairs < 0) {
                return -1;
            }
            long total = 1L + pad + 8L + (long) npairs * 8L;
            return total > codeLen - pc ? -1 : (int) total;
        }
        if (op == 0xC4) { // wide
            if (pc + 1 >= codeLen) {
                return -1;
            }
            int sub = b[codeOff + pc + 1] & 0xFF;
            if (sub == 0x84) {
                return 6;
            }
            if ((sub >= 0x15 && sub <= 0x19) || (sub >= 0x36 && sub <= 0x3A) || sub == 0xA9) {
                return 4;
            }
            return -1;
        }
        return -1;
    }

    private static int readS16(byte[] b, int off) {
        return (short) readU16(b, off);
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
        return rewriteStackMapTable(b, aBody, aLen, insertPc, delta, -1);
    }

    private static byte[] rewriteStackMapTable(
        byte[] b, int aBody, int aLen, int insertPc, int delta, int leadingSameFramePc
    ) {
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
        boolean wantLeading = leadingSameFramePc >= 0;
        if (wantLeading && leadingSameFramePc >= MAX_U2) {
            throw new IllegalArgumentException("leading StackMapTable offset overflow: " + leadingSameFramePc);
        }
        if (n == 0) {
            if (aLen != 2) {
                throw new IllegalArgumentException("trailing bytes in empty StackMapTable: " + (aLen - 2));
            }
            if (!wantLeading) {
                return new byte[] { 0, 0 };
            }
            java.io.ByteArrayOutputStream emptyOut = new java.io.ByteArrayOutputStream(5);
            writeU16(emptyOut, 1);
            writeSameFrame(emptyOut, leadingSameFramePc);
            return emptyOut.toByteArray();
        }
        boolean emitLeading = false;
        if (wantLeading) {
            if (p >= end) {
                throw new IllegalArgumentException("truncated StackMapTable frame 0");
            }
            int tag0 = b[p] & 0xFF;
            int firstOldDelta;
            if (tag0 <= 63) {
                firstOldDelta = tag0;
            } else if (tag0 <= 127) {
                firstOldDelta = tag0 - 64;
            } else if (tag0 == 247 || (tag0 >= 248 && tag0 <= 255)) {
                if (end - p < 3) {
                    throw new IllegalArgumentException("truncated StackMapTable delta");
                }
                firstOldDelta = readU16(b, p + 1);
            } else {
                throw new IllegalArgumentException("reserved StackMapTable frame_type: " + tag0);
            }
            long firstNewOffset = (firstOldDelta >= insertPc)
                ? ((long) firstOldDelta + (long) delta)
                : (long) firstOldDelta;
            if (firstNewOffset > (long) leadingSameFramePc) {
                emitLeading = true;
            } else if (firstNewOffset < (long) leadingSameFramePc) {
                throw new IllegalArgumentException(
                    "existing StackMapTable frame precedes leading target: " + firstNewOffset);
            }
        }
        int outCount = emitLeading ? (n + 1) : n;
        if (outCount > MAX_U2) {
            throw new IllegalArgumentException("StackMapTable entry count overflow: " + outCount);
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(aLen + (emitLeading ? 5 : 2));
        writeU16(out, outCount);
        int prevOld = -1;
        int prevNew = -1;
        if (emitLeading) {
            writeSameFrame(out, leadingSameFramePc);
            prevNew = leadingSameFramePc;
        }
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

    private static void writeSameFrame(java.io.ByteArrayOutputStream out, int delta) {
        if (delta <= 63) {
            out.write(delta);
        } else {
            out.write(251);
            writeU16(out, delta);
        }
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

        boolean headIdentityIfClassMapped(
            boolean clientOnly,
            String owner, String member, String desc,
            String targetOwner, String targetName, String targetDesc, Arg... args
        ) {
            if (skip(clientOnly)) {
                return false;
            }
            String rtOwner = symbols.findClass(owner);
            if (rtOwner == null || !rtOwner.equals(owner)) {
                return false;
            }
            ResolvedMethod rm = new ResolvedMethod(rtOwner, member, desc);
            add(owner, member, desc, rm, false, clientOnly,
                MethodHook.head(member, desc, targetOwner, targetName, targetDesc, args));
            return true;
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
            SymbolTable.Entry sunLoc = symbols.findField(MOJANG_LEVEL_RENDERER, "SUN_LOCATION");
            SymbolTable.Entry moonLoc = symbols.findField(MOJANG_LEVEL_RENDERER, "MOON_LOCATION");
            String sunName = (sunLoc != null && sunLoc.name() != null && !sunLoc.name().isEmpty()) ? sunLoc.name() : null;
            String moonName = (moonLoc != null && moonLoc.name() != null && !moonLoc.name().isEmpty()) ? moonLoc.name() : null;
            String shadeName = null;
            String shadeDesc = null;
            String clientLevelRt = null;
            if (!dedicatedServer) {
                String[] shadeTarget = resolveClientLevelGetShade(symbols);
                if (shadeTarget != null) {
                    shadeName = shadeTarget[0];
                    shadeDesc = shadeTarget[1];
                    clientLevelRt = symbols.findClass(MOJANG_CLIENT_LEVEL);
                }
            }
            for (ClassBucket bucket : buckets.values()) {
                ClassPlan cp;
                if (MOJANG_LEVEL_RENDERER.equals(bucket.mojangOwner)) {
                    List<MethodHook> extra = null;
                    if (!dedicatedServer) {
                        String[] sd4 = resolveMappedMethod(symbols, MOJANG_LEVEL_RENDERER, "setSectionDirty", "(IIIZ)V");
                        if (sd4 != null) {
                            extra = Collections.singletonList(MethodHook.tail(
                                sd4[1], sd4[2],
                                BRIDGE_CLASS, "onSectionDirty", "(Ljava/lang/Object;IIII)V",
                                Arg.ALOAD_0, Arg.ILOAD_1, Arg.ILOAD_2, Arg.ILOAD_3, MC_VER_ARG));
                        }
                    }
                    cp = new ClassPlan(bucket.mojangOwner, bucket.runtimeOwner, bucket.hooks, bucket.fields,
                        sunName, moonName, null, null, null, null, null, extra);
                } else if (MOJANG_CLIENT_LEVEL.equals(bucket.mojangOwner)) {
                    cp = new ClassPlan(bucket.mojangOwner, bucket.runtimeOwner, bucket.hooks, bucket.fields,
                        null, null, shadeName, shadeDesc);
                } else if (MOJANG_SERVER_PLAYER_GAME_MODE.equals(bucket.mojangOwner)) {
                    List<MethodHook> extra = null;
                    for (int i = 0; i < bucket.hooks.size(); i++) {
                        ResolvedHook rh = bucket.hooks.get(i);
                        if ("destroyBlock".equals(rh.mojangMember()) && DESC_DESTROY_BLOCK.equals(rh.mojangDesc())) {
                            extra = Collections.singletonList(MethodHook.tail(
                                rh.runtimeMember(), rh.runtimeDesc(),
                                BRIDGE_CLASS, "onDestroyBlockTail", "(I)V", MC_VER_ARG));
                            break;
                        }
                    }
                    cp = new ClassPlan(bucket.mojangOwner, bucket.runtimeOwner, bucket.hooks, bucket.fields,
                        null, null, null, null, null, null, null, extra);
                } else if (MOJANG_MINECRAFT_SERVER.equals(bucket.mojangOwner)) {
                    List<MethodHook> extra = null;
                    for (int i = 0; i < bucket.hooks.size(); i++) {
                        ResolvedHook rh = bucket.hooks.get(i);
                        if ("loadLevel".equals(rh.mojangMember()) && "()V".equals(rh.mojangDesc())) {
                            extra = Collections.singletonList(MethodHook.head(
                                rh.runtimeMember(), rh.runtimeDesc(),
                                BRIDGE_CLASS, "onBeforeWorldLoad", "(Ljava/lang/Object;I)V",
                                Arg.ALOAD_0, MC_VER_ARG));
                            break;
                        }
                    }
                    cp = new ClassPlan(bucket.mojangOwner, bucket.runtimeOwner, bucket.hooks, bucket.fields,
                        null, null, null, null, null, null, null, extra);
                } else {
                    cp = new ClassPlan(bucket.mojangOwner, bucket.runtimeOwner, bucket.hooks, bucket.fields);
                }
                byRt.put(cp.runtimeOwner(), cp);
                byMj.put(cp.mojangOwner(), cp);
            }
            Map<String, ClassPlan> auxByRt = new LinkedHashMap<String, ClassPlan>(2);
            Map<String, ClassPlan> auxByMj = new LinkedHashMap<String, ClassPlan>(2);
            ClassPlan livingHurt = resolveLivingEntityHurtPlan(symbols);
            if (livingHurt != null && !byRt.containsKey(livingHurt.runtimeOwner())) {
                auxByRt.put(livingHurt.runtimeOwner(), livingHurt);
                auxByMj.put(livingHurt.mojangOwner(), livingHurt);
            }
            if (!dedicatedServer && shadeName != null && clientLevelRt != null && !clientLevelRt.isEmpty()
                && !byRt.containsKey(clientLevelRt)) {
                ClassPlan clientShade = new ClassPlan(
                    MOJANG_CLIENT_LEVEL, clientLevelRt,
                    Collections.<ResolvedHook>emptyList(),
                    Collections.<InjectField>emptyList(),
                    null, null, shadeName, shadeDesc);
                auxByRt.put(clientShade.runtimeOwner(), clientShade);
                auxByMj.put(clientShade.mojangOwner(), clientShade);
            }
            if (!dedicatedServer) {
                ClassPlan rebuildTask = resolveRebuildTaskPlan(symbols);
                if (rebuildTask != null && !byRt.containsKey(rebuildTask.runtimeOwner())
                    && !auxByRt.containsKey(rebuildTask.runtimeOwner())) {
                    auxByRt.put(rebuildTask.runtimeOwner(), rebuildTask);
                    auxByMj.put(rebuildTask.mojangOwner(), rebuildTask);
                }
            }
            Map<String, ClassPlan> extraByRt = new LinkedHashMap<String, ClassPlan>(6);
            Map<String, ClassPlan> extraByMj = new LinkedHashMap<String, ClassPlan>(6);
            putSupplemental(extraByRt, extraByMj, byRt, auxByRt, resolveCustomPacketPayloadCodecPlan(symbols));
            putSupplemental(extraByRt, extraByMj, byRt, auxByRt, resolveServerGameCustomPayloadPlan(symbols));
            if (!dedicatedServer) {
                putSupplemental(extraByRt, extraByMj, byRt, auxByRt, resolveClientCommonCustomPayloadPlan(symbols));
                putSupplemental(extraByRt, extraByMj, byRt, auxByRt, resolveSectionCompilerPlan(symbols));
                putSupplemental(extraByRt, extraByMj, byRt, auxByRt, resolveVertexBufferPlan(symbols));
            }
            putSupplemental(extraByRt, extraByMj, byRt, auxByRt, resolveBlockPlayerDestroyPlan(symbols));
            return new Mc21PatchPlan(
                headless, dedicatedServer, byRt, byMj, auxByRt, auxByMj, extraByRt, extraByMj,
                unresolvedReq, unresolvedOpt, totalHooks);
        }
    }
}