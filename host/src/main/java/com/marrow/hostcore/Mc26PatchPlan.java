package com.marrow.hostcore;

import com.marrow.hostcore.ClassFilePatcherV2.Arg;
import com.marrow.hostcore.ClassFilePatcherV2.MethodHook;
import com.marrow.hostcore.ClassFilePatcherV2.Point;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Declarative {@link ClassFilePatcherV2} hook plan for unmodified vanilla Minecraft 26.1.2
 * (unobfuscated Mojang names, verified against {@code minecraft-26.1.2-client.jar}).
 *
 * <p>All injected calls invoke {@code public static} trampoline methods on
 * {@link MinecraftAdapter26} by default, or on the bootstrap-classloader facade
 * {@link #BRIDGE_OWNER} when {@code useBootstrapBridge} is {@code true} (for isolated game
 * classloaders that can resolve only {@code marrow-bridge-core.jar}). All trampolines use only
 * {@code java.lang.Object} and JVM primitive types so patched vanilla classes require zero
 * compile-time coupling to Minecraft classes inside Marrow and zero non-standard loader hooks.
 *
 * <p>Notable vanilla 26.1.2 method locations captured directly here:
 * <ul>
 *   <li>{@code Minecraft.renderFrame(Z)V} replaces {@code runRender}.</li>
 *   <li>{@code Minecraft.resizeGui()V} replaces {@code resizeDisplay}.</li>
 *   <li>{@code Gui.extractRenderState(GuiGraphicsExtractor, DeltaTracker)V} replaces {@code Gui.render}.</li>
 *   <li>{@code MouseHandler.onButton(J, MouseButtonInfo, I)V} replaces {@code onPress}.</li>
 *   <li>{@code Camera.getFov()F} and {@code Camera.setupPerspective(FFFFF)V} replace {@code GameRenderer.getFov}.</li>
 *   <li>{@code Level.setBlock(BlockPos, BlockState, I, I)Z} is inherited by {@code ServerLevel}, and
 *       {@code ServerLevel.updatePOIOnBlockStateChange(BlockPos, BlockState, BlockState)V} replaces
 *       {@code onBlockStateChange}.</li>
 *   <li>{@code FogRenderer.computeFogColor} replaces {@code setupColor} alongside {@code setupFog}.</li>
 * </ul>
 */
public final class Mc26PatchPlan {
    /** Internal JVM name of the direct static hook trampoline owner. */
    public static final String ADAPTER_OWNER = "com/marrow/hostcore/MinecraftAdapter26";

    /** Internal JVM name of the bootstrap-classloader hook trampoline facade. */
    public static final String BRIDGE_OWNER = "com/marrow/bridge/MarrowBridge";

    /** LWJGL 3 GLFW entry-point internal JVM class name. */
    public static final String GLFW_CLASS = "org/lwjgl/glfw/GLFW";

    /** GLFW window hint constant {@code GLFW_VISIBLE} ({@code 0x00020004}). */
    public static final int GLFW_VISIBLE = 0x00020004;

    /** Descriptor of {@code Window.createGlfwWindow} (invoked by {@code Window.<init>} in 26.1.2). */
    public static final String DESC_WINDOW_CREATE_GLFW =
        "(IILjava/lang/String;JLcom/mojang/blaze3d/systems/GpuBackend;)J";

    // Target vanilla 26.1.2 internal JVM class names.
    public static final String CLS_MINECRAFT = "net/minecraft/client/Minecraft";
    public static final String CLS_LEVEL_RENDERER = "net/minecraft/client/renderer/LevelRenderer";
    public static final String CLS_CHUNK_SECTIONS_TO_RENDER =
        "net/minecraft/client/renderer/chunk/ChunkSectionsToRender";
    public static final String CLS_SKY_RENDERER = "net/minecraft/client/renderer/SkyRenderer";
    public static final String CLS_CLOUD_RENDERER = "net/minecraft/client/renderer/CloudRenderer";
    public static final String CLS_GAME_RENDERER = "net/minecraft/client/renderer/GameRenderer";
    public static final String CLS_CAMERA = "net/minecraft/client/Camera";
    public static final String CLS_PROJECTION = "net/minecraft/client/renderer/Projection";
    public static final String CLS_GUI = "net/minecraft/client/gui/Gui";
    public static final String CLS_KEYBOARD_HANDLER = "net/minecraft/client/KeyboardHandler";
    public static final String CLS_MOUSE_HANDLER = "net/minecraft/client/MouseHandler";
    public static final String CLS_WINDOW = "com/mojang/blaze3d/platform/Window";
    public static final String CLS_MINECRAFT_SERVER = "net/minecraft/server/MinecraftServer";
    public static final String CLS_CLIENT_LEVEL = "net/minecraft/client/multiplayer/ClientLevel";
    public static final String CLS_SERVER_LEVEL = "net/minecraft/server/level/ServerLevel";
    public static final String CLS_LEVEL = "net/minecraft/world/level/Level";
    public static final String DESC_CHUNK_POS_VOID = "(Lnet/minecraft/world/level/ChunkPos;)V";
    /** Vanilla 26.1.2 directional block-shading record (replaces 1.21.1 {@code ClientLevel.getShade}). */
    public static final String CLS_CARDINAL_LIGHTING = "net/minecraft/world/level/CardinalLighting";
    public static final String DESC_CARDINAL_LIGHTING_BY_FACE = "(Lnet/minecraft/core/Direction;)F";
    private static final String[] CARDINAL_LIGHTING_METHODS = {
        "byFace", "down", "up", "north", "south", "west", "east"
    };
    private static final String[] CARDINAL_LIGHTING_DESCS = {
        DESC_CARDINAL_LIGHTING_BY_FACE, "()F", "()F", "()F", "()F", "()F", "()F"
    };
    public static final String CLS_PLAYER_LIST = "net/minecraft/server/players/PlayerList";
    public static final String CLS_SERVER_GAME_PACKET_LISTENER =
        "net/minecraft/server/network/ServerGamePacketListenerImpl";
    public static final String CLS_SERVER_PLAYER_GAME_MODE =
        "net/minecraft/server/level/ServerPlayerGameMode";
    public static final String CLS_BUILT_IN_REGISTRIES =
        "net/minecraft/core/registries/BuiltInRegistries";
    public static final String CLS_MODEL_MANAGER = "net/minecraft/client/resources/model/ModelManager";
    public static final String CLS_FOG_RENDERER = "net/minecraft/client/renderer/fog/FogRenderer";
    public static final String CLS_RENDER_SYSTEM = "com/mojang/blaze3d/systems/RenderSystem";
    public static final String CLS_PACK_REPOSITORY = "net/minecraft/server/packs/repository/PackRepository";
    public static final String CLS_REPOSITORY_SOURCE = "net/minecraft/server/packs/repository/RepositorySource";
    public static final String CLS_COMMANDS = "net/minecraft/commands/Commands";
    public static final String CLS_LIVING_ENTITY = "net/minecraft/world/entity/LivingEntity";
    public static final String CLS_CUSTOM_PACKET_PAYLOAD =
        "net/minecraft/network/protocol/common/custom/CustomPacketPayload";
    public static final String CLS_CLIENT_COMMON_PACKET_LISTENER =
        "net/minecraft/client/multiplayer/ClientCommonPacketListenerImpl";
    public static final String CLS_BLOCK = "net/minecraft/world/level/block/Block";
    public static final String CLS_DEFAULT_TOOLTIP_POSITIONER =
        "net/minecraft/client/gui/screens/inventory/tooltip/DefaultTooltipPositioner";
    public static final String CLS_MENU_TOOLTIP_POSITIONER =
        "net/minecraft/client/gui/screens/inventory/tooltip/MenuTooltipPositioner";

    // Commonly referenced vanilla 26.1.2 method descriptors.
    public static final String DESC_MC_INIT = "(Lnet/minecraft/client/main/GameConfig;)V";
    public static final String DESC_MC_SET_LEVEL = "(Lnet/minecraft/client/multiplayer/ClientLevel;)V";
    public static final String DESC_CUSTOM_PAYLOAD_CODEC =
        "(Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload$FallbackProvider;"
            + "Ljava/util/List;)Lnet/minecraft/network/codec/StreamCodec;";
    public static final String DESC_CLIENTBOUND_CUSTOM_PAYLOAD =
        "(Lnet/minecraft/network/protocol/common/ClientboundCustomPayloadPacket;)V";
    public static final String DESC_BLOCK_PLAYER_DESTROY =
        "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/player/Player;"
            + "Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;"
            + "Lnet/minecraft/world/level/block/entity/BlockEntity;Lnet/minecraft/world/item/ItemStack;)V";
    private static final String DESC_BLOCK_DROP_RESOURCES =
        "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;"
            + "Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/entity/BlockEntity;"
            + "Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/item/ItemStack;)V";
    public static final String DESC_FLIP_FRAME = "(Lcom/mojang/blaze3d/TracyFrameCapture;)V";
    public static final String DESC_LEVEL_RENDERER_RENDER_LEVEL =
        "(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;"
            + "Lnet/minecraft/client/DeltaTracker;"
            + "Z"
            + "Lnet/minecraft/client/renderer/state/level/CameraRenderState;"
            + "Lorg/joml/Matrix4fc;"
            + "Lcom/mojang/blaze3d/buffers/GpuBufferSlice;"
            + "Lorg/joml/Vector4f;"
            + "Z"
            + "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;)V";
    public static final String DESC_CHUNK_RENDER_GROUP =
        "(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;"
            + "Lcom/mojang/blaze3d/textures/GpuSampler;)V";
    public static final String DESC_SKY_RENDER_DISC = "(I)V";
    public static final String DESC_CLOUD_RENDER =
        "(ILnet/minecraft/client/CloudStatus;FILnet/minecraft/world/phys/Vec3;JF)V";
    public static final String DESC_GAME_RENDERER_RENDER_LEVEL =
        "(Lnet/minecraft/client/DeltaTracker;)V";
    public static final String DESC_GAME_RENDERER_EXTRACT_CAMERA =
        "(Lnet/minecraft/client/DeltaTracker;FF)V";
    public static final String DESC_CAMERA_UPDATE = "(Lnet/minecraft/client/DeltaTracker;)V";
    public static final String DESC_CAMERA_EXTRACT =
        "(Lnet/minecraft/client/renderer/state/level/CameraRenderState;F)V";
    public static final String DESC_GUI_EXTRACT =
        "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V";
    public static final String DESC_KEY_PRESS = "(JILnet/minecraft/client/input/KeyEvent;)V";
    public static final String DESC_CHAR_TYPED = "(JLnet/minecraft/client/input/CharacterEvent;)V";
    public static final String DESC_MOUSE_BUTTON =
        "(JLnet/minecraft/client/input/MouseButtonInfo;I)V";
    public static final String DESC_BOOL_SUPPLIER_VOID = "(Ljava/util/function/BooleanSupplier;)V";
    public static final String DESC_LEVEL_SET_BLOCK_4 =
        "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z";
    public static final String DESC_BLOCK_STATE_CHANGE =
        "(Lnet/minecraft/core/BlockPos;"
            + "Lnet/minecraft/world/level/block/state/BlockState;"
            + "Lnet/minecraft/world/level/block/state/BlockState;)V";
    public static final String DESC_LEVEL_CHUNK_VOID =
        "(Lnet/minecraft/world/level/chunk/LevelChunk;)V";
    public static final String DESC_PLACE_NEW_PLAYER =
        "(Lnet/minecraft/network/Connection;"
            + "Lnet/minecraft/server/level/ServerPlayer;"
            + "Lnet/minecraft/server/network/CommonListenerCookie;)V";
    public static final String DESC_SERVER_PLAYER_VOID =
        "(Lnet/minecraft/server/level/ServerPlayer;)V";
    public static final String DESC_CUSTOM_PAYLOAD =
        "(Lnet/minecraft/network/protocol/common/ServerboundCustomPayloadPacket;)V";
    public static final String DESC_HANDLE_USE_ITEM_ON =
        "(Lnet/minecraft/network/protocol/game/ServerboundUseItemOnPacket;)V";
    public static final String DESC_USE_ITEM_ON =
        "(Lnet/minecraft/server/level/ServerPlayer;"
            + "Lnet/minecraft/world/level/Level;"
            + "Lnet/minecraft/world/item/ItemStack;"
            + "Lnet/minecraft/world/InteractionHand;"
            + "Lnet/minecraft/world/phys/BlockHitResult;)"
            + "Lnet/minecraft/world/InteractionResult;";
    public static final String DESC_DESTROY_BLOCK = "(Lnet/minecraft/core/BlockPos;)Z";
    public static final String DESC_MODEL_RELOAD =
        "(Lnet/minecraft/server/packs/resources/PreparableReloadListener$SharedState;"
            + "Ljava/util/concurrent/Executor;"
            + "Lnet/minecraft/server/packs/resources/PreparableReloadListener$PreparationBarrier;"
            + "Ljava/util/concurrent/Executor;)"
            + "Ljava/util/concurrent/CompletableFuture;";
    public static final String DESC_MODEL_APPLY =
        "(Lnet/minecraft/client/resources/model/ModelManager$ReloadState;)V";
    public static final String DESC_COMPUTE_FOG_COLOR =
        "(Lnet/minecraft/client/Camera;F"
            + "Lnet/minecraft/client/multiplayer/ClientLevel;IF"
            + "Lorg/joml/Vector4f;)V";
    public static final String DESC_SETUP_FOG =
        "(Lnet/minecraft/client/Camera;I"
            + "Lnet/minecraft/client/DeltaTracker;F"
            + "Lnet/minecraft/client/multiplayer/ClientLevel;)"
            + "Lnet/minecraft/client/renderer/fog/FogData;";
    public static final String DESC_PACK_REPOSITORY_INIT =
        "([L" + CLS_REPOSITORY_SOURCE + ";)V";
    public static final String DESC_PERFORM_PREFIXED_COMMAND =
        "(Lnet/minecraft/commands/CommandSourceStack;Ljava/lang/String;)V";
    public static final String DESC_PERFORM_COMMAND =
        "(Lcom/mojang/brigadier/ParseResults;Ljava/lang/String;)V";
    public static final String DESC_HURT_SERVER =
        "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Z";
    public static final String DESC_POSITION_TOOLTIP = "(IIIIII)Lorg/joml/Vector2ic;";

    /** Runtime side where a hook is installed. */
    public enum Domain {
        /** Installed on client processes (including integrated server clients). */
        CLIENT,
        /** Installed on both client (integrated server) and dedicated server processes. */
        SERVER,
        /** Installed on all processes (bootstrap and shared world classes). */
        SHARED
    }

    /** One immutable hook declaration bound to a vanilla 26.1.2 owner class. */
    public static final class HookSpec {
        private final String id;
        private final String owner;
        private final Domain domain;
        private final MethodHook hook;
        private final String note;

        public HookSpec(String id, String owner, Domain domain, MethodHook hook, String note) {
            this.id = Objects.requireNonNull(id, "id");
            this.owner = Objects.requireNonNull(owner, "owner");
            this.domain = Objects.requireNonNull(domain, "domain");
            this.hook = Objects.requireNonNull(hook, "hook");
            this.note = note != null ? note : "";
        }

        /** Stable unique identifier for diagnostics and test assertions. */
        public String id() {
            return id;
        }

        /** Internal JVM name of the vanilla 26.1.2 class containing the target method. */
        public String owner() {
            return owner;
        }

        /** Process domain determining whether dedicated servers apply this hook. */
        public Domain domain() {
            return domain;
        }

        /** Underlying {@link ClassFilePatcherV2.MethodHook} specification. */
        public MethodHook hook() {
            return hook;
        }

        /** Brief note describing the hook purpose and any 26.1.2 rename. */
        public String note() {
            return note;
        }

        /** Returns {@code true} if this hook applies under the given process mode. */
        public boolean appliesTo(boolean dedicatedServer) {
            return !dedicatedServer || domain != Domain.CLIENT;
        }

        @Override
        public String toString() {
            return id + " [" + domain + "] " + owner + "." + hook.methodName + hook.methodDesc
                + " (" + hook.point + ") -> " + hook.targetOwner + "." + hook.targetName + hook.targetDesc;
        }
    }

    private static final List<HookSpec> ALL_SPECS;
    private static final List<HookSpec> BRIDGE_ALL_SPECS;
    private static final Map<String, List<HookSpec>> SPECS_BY_OWNER;
    private static final Map<String, List<MethodHook>> HOOKS_BY_OWNER;
    private static final Map<String, List<MethodHook>> SERVER_HOOKS_BY_OWNER;
    private static final Map<String, List<MethodHook>> BRIDGE_HOOKS_BY_OWNER;
    private static final Map<String, List<MethodHook>> BRIDGE_SERVER_HOOKS_BY_OWNER;
    private static final MethodHook HEADLESS_WINDOW_HOOK;
    private static final MethodHook PACK_REPOSITORY_HOOK;
    private static final List<MethodHook> PACK_REPOSITORY_HOOKS;
    private static final MethodHook COMMANDS_HOOK;
    private static final MethodHook COMMAND_VETO_HOOK;
    private static final MethodHook COMBAT_DAMAGE_HOOK;
    private static final List<MethodHook> COMBAT_AND_COMMAND_HOOKS;
    private static final List<MethodHook> GBUFFER_HOOKS;
    private static final List<MethodHook> TOOLTIP_HOOKS;
    private static final List<MethodHook> CLIENT_CHUNK_HOOKS;
    private static final List<MethodHook> CLIENT_WINDOW_HEADLESS_HOOKS;
    private static final List<MethodHook> BRIDGE_CLIENT_WINDOW_HEADLESS_HOOKS;
    private static final Set<String> TARGET_CLASSES;
    private static final Set<String> SERVER_TARGET_CLASSES;

    static {
        List<HookSpec> specs = new ArrayList<HookSpec>(48);

        // 1. Minecraft lifecycle, tick, renderFrame (26.1.2 runRender), resizeGui (26.1.2 resizeDisplay).
        add(specs, "mc.init", CLS_MINECRAFT, Domain.CLIENT,
            MethodHook.tail("<init>", DESC_MC_INIT,
                ADAPTER_OWNER, "onMinecraftInit", "(Ljava/lang/Object;)V",
                Arg.ALOAD_0),
            "Client bootstrap tail after Minecraft construction.");
        add(specs, "mc.tick", CLS_MINECRAFT, Domain.CLIENT,
            MethodHook.tail("tick", "()V",
                ADAPTER_OWNER, "onClientTickHook", "(Ljava/lang/Object;)V",
                Arg.ALOAD_0),
            "Fixed-rate 20 Hz client tick.");
        add(specs, "mc.runTick.head", CLS_MINECRAFT, Domain.CLIENT,
            MethodHook.head("runTick", "(Z)V",
                ADAPTER_OWNER, "onRunTickHead", "(Ljava/lang/Object;Z)V",
                Arg.ALOAD_0, Arg.ILOAD_1),
            "Outer client loop begin (frame begin, timing, input beginFrame).");
        add(specs, "mc.runTick.tail", CLS_MINECRAFT, Domain.CLIENT,
            MethodHook.tail("runTick", "(Z)V",
                ADAPTER_OWNER, "onRunTickTail", "(Ljava/lang/Object;Z)V",
                Arg.ALOAD_0, Arg.ILOAD_1),
            "Outer client loop end (frame end).");
        add(specs, "mc.renderFrame.head", CLS_MINECRAFT, Domain.CLIENT,
            MethodHook.head("renderFrame", "(Z)V",
                ADAPTER_OWNER, "onRenderFrameHead", "(Ljava/lang/Object;Z)V",
                Arg.ALOAD_0, Arg.ILOAD_1),
            "26.1.2 renderFrame (replaces runRender) begin.");
        add(specs, "mc.renderFrame.preFlip", CLS_MINECRAFT, Domain.CLIENT,
            MethodHook.beforeInvoke("renderFrame", "(Z)V",
                CLS_RENDER_SYSTEM, "flipFrame", DESC_FLIP_FRAME,
                ADAPTER_OWNER, "onPreFlipFrame", "(Ljava/lang/Object;)V",
                Arg.ALOAD_0),
            "Pre-swap HUD fallback before RenderSystem.flipFrame.");
        add(specs, "mc.renderFrame.tail", CLS_MINECRAFT, Domain.CLIENT,
            MethodHook.tail("renderFrame", "(Z)V",
                ADAPTER_OWNER, "onRenderFrameTail", "(Ljava/lang/Object;Z)V",
                Arg.ALOAD_0, Arg.ILOAD_1),
            "26.1.2 renderFrame end.");
        add(specs, "mc.resizeGui", CLS_MINECRAFT, Domain.CLIENT,
            MethodHook.tail("resizeGui", "()V",
                ADAPTER_OWNER, "onResizeDisplay", "(Ljava/lang/Object;)V",
                Arg.ALOAD_0),
            "26.1.2 resizeGui (replaces resizeDisplay).");
        add(specs, "mc.close", CLS_MINECRAFT, Domain.CLIENT,
            MethodHook.head("close", "()V",
                ADAPTER_OWNER, "onMinecraftClose", "(Ljava/lang/Object;)V",
                Arg.ALOAD_0),
            "Client shutdown before native/window teardown.");
        add(specs, "mc.setLevel", CLS_MINECRAFT, Domain.CLIENT,
            MethodHook.tail("setLevel", DESC_MC_SET_LEVEL,
                ADAPTER_OWNER, "onSetLevel", "(Ljava/lang/Object;Ljava/lang/Object;)V",
                Arg.ALOAD_0, Arg.ALOAD_1),
            "Client level transition.");
        add(specs, "mc.startUseItem", CLS_MINECRAFT, Domain.CLIENT,
            MethodHook.headVeto("startUseItem", "()V",
                ADAPTER_OWNER, "onStartUseItem", "(Ljava/lang/Object;)Z",
                Arg.ALOAD_0),
            "Client item-use initiation (vetoable via OUT_CANCEL_EVENT).");

        // 2. LevelRenderer: post-world 3D render and dirty section notifications.
        add(specs, "levelRenderer.renderLevel.tail", CLS_LEVEL_RENDERER, Domain.CLIENT,
            MethodHook.tail("renderLevel", DESC_LEVEL_RENDERER_RENDER_LEVEL,
                ADAPTER_OWNER, "onLevelRenderTail",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V",
                Arg.ALOAD_0, Arg.ALOAD_2, Arg.aload(4), Arg.aload(5), Arg.aload(9)),
            "Post-world renderLevel tail -> onWorldPost.");
        add(specs, "levelRenderer.setSectionDirty", CLS_LEVEL_RENDERER, Domain.CLIENT,
            MethodHook.head("setSectionDirty", "(III)V",
                ADAPTER_OWNER, "onSectionDirty", "(Ljava/lang/Object;III)V",
                Arg.ALOAD_0, Arg.ILOAD_1, Arg.ILOAD_2, Arg.ILOAD_3),
            "Public chunk section dirty invalidation.");
        add(specs, "levelRenderer.setSectionDirty4", CLS_LEVEL_RENDERER, Domain.CLIENT,
            MethodHook.head("setSectionDirty", "(IIIZ)V",
                ADAPTER_OWNER, "onSectionDirtyImmediate", "(Ljava/lang/Object;IIIZ)V",
                Arg.ALOAD_0, Arg.ILOAD_1, Arg.ILOAD_2, Arg.ILOAD_3, Arg.iload(4)),
            "Internal 4-arg chunk section dirty invalidation.");

        // 3. ChunkSectionsToRender.renderGroup: HEAD_VETO strictly before Blaze3D RenderPass open (pc 111).
        add(specs, "chunkSections.renderGroup", CLS_CHUNK_SECTIONS_TO_RENDER, Domain.CLIENT,
            MethodHook.headVeto("renderGroup", DESC_CHUNK_RENDER_GROUP,
                ADAPTER_OWNER, "onTerrainDraw",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Z",
                Arg.ALOAD_0, Arg.ALOAD_1, Arg.ALOAD_2),
            "HEAD_VETO strictly before CommandEncoder.createRenderPass.");

        // 4. GameRenderer & Camera: camera matrices, resize, and 26.1.2 FOV hooks.
        add(specs, "gameRenderer.renderLevel.head", CLS_GAME_RENDERER, Domain.CLIENT,
            MethodHook.head("renderLevel", DESC_GAME_RENDERER_RENDER_LEVEL,
                ADAPTER_OWNER, "onGameRenderLevelHead", "(Ljava/lang/Object;Ljava/lang/Object;)V",
                Arg.ALOAD_0, Arg.ALOAD_1),
            "GameRenderer.renderLevel entry (matrices, lightmap, camera override).");
        add(specs, "gameRenderer.renderLevel.tail", CLS_GAME_RENDERER, Domain.CLIENT,
            MethodHook.tail("renderLevel", DESC_GAME_RENDERER_RENDER_LEVEL,
                ADAPTER_OWNER, "onGameRenderLevelTail", "(Ljava/lang/Object;Ljava/lang/Object;)V",
                Arg.ALOAD_0, Arg.ALOAD_1),
            "GameRenderer.renderLevel exit.");
        add(specs, "gameRenderer.extractCamera.tail", CLS_GAME_RENDERER, Domain.CLIENT,
            MethodHook.tail("extractCamera", DESC_GAME_RENDERER_EXTRACT_CAMERA,
                ADAPTER_OWNER, "onExtractCamera", "(Ljava/lang/Object;Ljava/lang/Object;FF)V",
                Arg.ALOAD_0, Arg.ALOAD_1, Arg.FLOAD_2, Arg.FLOAD_3),
            "Post-CameraRenderState extraction for matrices, depthFar, and OUT_CAMERA_OVERRIDE.");
        add(specs, "gameRenderer.resize", CLS_GAME_RENDERER, Domain.CLIENT,
            MethodHook.tail("resize", "(II)V",
                ADAPTER_OWNER, "onGameRendererResize", "(Ljava/lang/Object;II)V",
                Arg.ALOAD_0, Arg.ILOAD_1, Arg.ILOAD_2),
            "Framebuffer resize propagation.");
        add(specs, "gameRenderer.getFovRedirect", CLS_GAME_RENDERER, Domain.CLIENT,
            MethodHook.redirectInvoke("projectHorizonToScreen", "()D",
                CLS_CAMERA, "getFov", "()F",
                ADAPTER_OWNER, "redirectGetFov", "(Ljava/lang/Object;)F"),
            "26.1.2 Camera.getFov redirect inside GameRenderer.");
        add(specs, "camera.update.tail", CLS_CAMERA, Domain.CLIENT,
            MethodHook.tail("update", DESC_CAMERA_UPDATE,
                ADAPTER_OWNER, "onCameraUpdate", "(Ljava/lang/Object;Ljava/lang/Object;)V",
                Arg.ALOAD_0, Arg.ALOAD_1),
            "26.1.2 Camera.update tail (reads FOV/pose/fluid, applies OUT_CAMERA_OVERRIDE).");
        add(specs, "camera.extractRenderState.tail", CLS_CAMERA, Domain.CLIENT,
            MethodHook.tail("extractRenderState", DESC_CAMERA_EXTRACT,
                ADAPTER_OWNER, "onCameraExtractRenderState",
                "(Ljava/lang/Object;Ljava/lang/Object;F)V",
                Arg.ALOAD_0, Arg.ALOAD_1, Arg.FLOAD_2),
            "26.1.2 Camera.extractRenderState tail.");
        add(specs, "camera.setupPerspective", CLS_CAMERA, Domain.CLIENT,
            MethodHook.redirectInvoke("setupPerspective", "(FFFFF)V",
                CLS_PROJECTION, "setupPerspective", "(FFFFF)V",
                ADAPTER_OWNER, "redirectSetupPerspective", "(Ljava/lang/Object;FFFFF)V"),
            "26.1.2 Projection.setupPerspective redirect applying fovScale/OUT_CAMERA_OVERRIDE.");

        // 5. Gui: 26.1.2 extractRenderState (replaces Gui.render) -> HOOK_HUD_CACHE + onHud2d.
        add(specs, "gui.extractRenderState.head", CLS_GUI, Domain.CLIENT,
            MethodHook.head("extractRenderState", DESC_GUI_EXTRACT,
                ADAPTER_OWNER, "onHudCachePre",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V",
                Arg.ALOAD_0, Arg.ALOAD_1, Arg.ALOAD_2),
            "26.1.2 Gui.extractRenderState head -> HOOK_HUD_CACHE pre-pass.");
        add(specs, "gui.extractRenderState.tail", CLS_GUI, Domain.CLIENT,
            MethodHook.tail("extractRenderState", DESC_GUI_EXTRACT,
                ADAPTER_OWNER, "onGuiExtractTail",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V",
                Arg.ALOAD_0, Arg.ALOAD_1, Arg.ALOAD_2),
            "26.1.2 Gui.extractRenderState tail -> onHud2d.");

        // 6. KeyboardHandler: keyPress and charTyped (EV_CHAR).
        add(specs, "keyboard.keyPress", CLS_KEYBOARD_HANDLER, Domain.CLIENT,
            MethodHook.headVeto("keyPress", DESC_KEY_PRESS,
                ADAPTER_OWNER, "onKeyPress",
                "(Ljava/lang/Object;JILjava/lang/Object;)Z",
                Arg.ALOAD_0, Arg.LLOAD_1, Arg.ILOAD_3, Arg.aload(4)),
            "Key press/release/repeat with veto and Escape latch.");
        add(specs, "keyboard.charTyped", CLS_KEYBOARD_HANDLER, Domain.CLIENT,
            MethodHook.headVeto("charTyped", DESC_CHAR_TYPED,
                ADAPTER_OWNER, "onCharTyped",
                "(Ljava/lang/Object;JLjava/lang/Object;)Z",
                Arg.ALOAD_0, Arg.LLOAD_1, Arg.ALOAD_3),
            "Unicode character input -> EV_CHAR.");

        // 7. MouseHandler: onMove, onButton (26.1.2 onPress), onScroll (EV_SCROLL).
        add(specs, "mouse.onMove", CLS_MOUSE_HANDLER, Domain.CLIENT,
            MethodHook.head("onMove", "(JDD)V",
                ADAPTER_OWNER, "onMouseMove", "(Ljava/lang/Object;JDD)V",
                Arg.ALOAD_0, Arg.LLOAD_1, Arg.DLOAD_3, Arg.dload(5)),
            "Cursor movement normalized via InputDpiNormalizer.");
        add(specs, "mouse.onButton", CLS_MOUSE_HANDLER, Domain.CLIENT,
            MethodHook.headVeto("onButton", DESC_MOUSE_BUTTON,
                ADAPTER_OWNER, "onMouseButton",
                "(Ljava/lang/Object;JLjava/lang/Object;I)Z",
                Arg.ALOAD_0, Arg.LLOAD_1, Arg.ALOAD_3, Arg.iload(4)),
            "26.1.2 MouseHandler.onButton (replaces onPress).");
        add(specs, "mouse.onScroll", CLS_MOUSE_HANDLER, Domain.CLIENT,
            MethodHook.headVeto("onScroll", "(JDD)V",
                ADAPTER_OWNER, "onMouseScroll", "(Ljava/lang/Object;JDD)Z",
                Arg.ALOAD_0, Arg.LLOAD_1, Arg.DLOAD_3, Arg.dload(5)),
            "Scroll wheel deltas -> EV_SCROLL.");

        // 8. Window: focus, iconify (dynamicfps), and framebuffer resize.
        add(specs, "window.onFocus", CLS_WINDOW, Domain.CLIENT,
            MethodHook.tail("onFocus", "(JZ)V",
                ADAPTER_OWNER, "onWindowFocus", "(Ljava/lang/Object;JZ)V",
                Arg.ALOAD_0, Arg.LLOAD_1, Arg.ILOAD_3),
            "Window focus change for dynamicfps.");
        add(specs, "window.onIconify", CLS_WINDOW, Domain.CLIENT,
            MethodHook.tail("onIconify", "(JZ)V",
                ADAPTER_OWNER, "onWindowIconify", "(Ljava/lang/Object;JZ)V",
                Arg.ALOAD_0, Arg.LLOAD_1, Arg.ILOAD_3),
            "Window iconify/minimize change for dynamicfps.");
        add(specs, "window.onFramebufferResize", CLS_WINDOW, Domain.CLIENT,
            MethodHook.tail("onFramebufferResize", "(JII)V",
                ADAPTER_OWNER, "onFramebufferResize", "(Ljava/lang/Object;JII)V",
                Arg.ALOAD_0, Arg.LLOAD_1, Arg.ILOAD_3, Arg.iload(4)),
            "GLFW framebuffer resize callback.");

        // 9. MinecraftServer: loadLevel, tickServer, saveEverything, stopServer.
        add(specs, "server.loadLevel", CLS_MINECRAFT_SERVER, Domain.SERVER,
            MethodHook.tail("loadLevel", "()V",
                ADAPTER_OWNER, "onServerLoadLevel", "(Ljava/lang/Object;)V",
                Arg.ALOAD_0),
            "Server world load completion -> onWorldLoad.");
        add(specs, "server.tickServer", CLS_MINECRAFT_SERVER, Domain.SERVER,
            MethodHook.tail("tickServer", DESC_BOOL_SUPPLIER_VOID,
                ADAPTER_OWNER, "onServerTickHook", "(Ljava/lang/Object;Ljava/lang/Object;)V",
                Arg.ALOAD_0, Arg.ALOAD_1),
            "Authoritative server tick (syncs all ServerPlayers, drains serverCmd).");
        add(specs, "server.saveEverything", CLS_MINECRAFT_SERVER, Domain.SERVER,
            MethodHook.head("saveEverything", "(ZZZ)Z",
                ADAPTER_OWNER, "onSaveEverything", "(Ljava/lang/Object;ZZZ)V",
                Arg.ALOAD_0, Arg.ILOAD_1, Arg.ILOAD_2, Arg.ILOAD_3),
            "World save entry -> onWorldSave.");
        add(specs, "server.stopServer", CLS_MINECRAFT_SERVER, Domain.SERVER,
            MethodHook.head("stopServer", "()V",
                ADAPTER_OWNER, "onStopServer", "(Ljava/lang/Object;)V",
                Arg.ALOAD_0),
            "Server shutdown entry.");

        // 10. ServerLevel & Level: tick, setBlock (declared on Level), block state change, chunks.
        add(specs, "serverLevel.tick", CLS_SERVER_LEVEL, Domain.SERVER,
            MethodHook.tail("tick", DESC_BOOL_SUPPLIER_VOID,
                ADAPTER_OWNER, "onServerLevelTick", "(Ljava/lang/Object;Ljava/lang/Object;)V",
                Arg.ALOAD_0, Arg.ALOAD_1),
            "Per-dimension server level tick.");
        add(specs, "serverLevel.updatePOIOnBlockStateChange", CLS_SERVER_LEVEL, Domain.SERVER,
            MethodHook.tail("updatePOIOnBlockStateChange", DESC_BLOCK_STATE_CHANGE,
                ADAPTER_OWNER, "onBlockStateChange",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V",
                Arg.ALOAD_0, Arg.ALOAD_1, Arg.ALOAD_2, Arg.ALOAD_3),
            "26.1.2 updatePOIOnBlockStateChange (replaces onBlockStateChange).");
        add(specs, "serverLevel.startTickingChunk", CLS_SERVER_LEVEL, Domain.SERVER,
            MethodHook.tail("startTickingChunk", DESC_LEVEL_CHUNK_VOID,
                ADAPTER_OWNER, "onChunkLoad", "(Ljava/lang/Object;Ljava/lang/Object;)V",
                Arg.ALOAD_0, Arg.ALOAD_1),
            "Server chunk load -> EV_CHUNK_LOAD.");
        add(specs, "serverLevel.unload", CLS_SERVER_LEVEL, Domain.SERVER,
            MethodHook.head("unload", DESC_LEVEL_CHUNK_VOID,
                ADAPTER_OWNER, "onChunkUnload", "(Ljava/lang/Object;Ljava/lang/Object;)V",
                Arg.ALOAD_0, Arg.ALOAD_1),
            "Server chunk unload -> EV_CHUNK_UNLOAD.");
        add(specs, "level.setBlock", CLS_LEVEL, Domain.SHARED,
            MethodHook.tail("setBlock", DESC_LEVEL_SET_BLOCK_4,
                ADAPTER_OWNER, "onLevelSetBlock",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;II)V",
                Arg.ALOAD_0, Arg.ALOAD_1, Arg.ALOAD_2, Arg.ILOAD_3, Arg.iload(4)),
            "ServerLevel inherits Level.setBlock(BlockPos, BlockState, I, I)Z in 26.1.2; client filtered via WorldEventGate.");

        // 11. PlayerList: placeNewPlayer and remove.
        add(specs, "playerList.placeNewPlayer", CLS_PLAYER_LIST, Domain.SERVER,
            MethodHook.tail("placeNewPlayer", DESC_PLACE_NEW_PLAYER,
                ADAPTER_OWNER, "onPlayerJoinHook",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V",
                Arg.ALOAD_0, Arg.ALOAD_1, Arg.ALOAD_2, Arg.ALOAD_3),
            "Player join registration in PlayerInvSync + EV_PLAYER_JOIN.");
        add(specs, "playerList.remove", CLS_PLAYER_LIST, Domain.SERVER,
            MethodHook.head("remove", DESC_SERVER_PLAYER_VOID,
                ADAPTER_OWNER, "onPlayerLeaveHook", "(Ljava/lang/Object;Ljava/lang/Object;)V",
                Arg.ALOAD_0, Arg.ALOAD_1),
            "Player disconnect cleanup in PlayerInvSync + EV_PLAYER_LEAVE.");

        // 12. ServerGamePacketListenerImpl: handleCustomPayload + safe non-null useItemOn veto redirect.
        add(specs, "net.handleCustomPayload", CLS_SERVER_GAME_PACKET_LISTENER, Domain.SERVER,
            MethodHook.head("handleCustomPayload", DESC_CUSTOM_PAYLOAD,
                ADAPTER_OWNER, "onCustomPayload", "(Ljava/lang/Object;Ljava/lang/Object;)V",
                Arg.ALOAD_0, Arg.ALOAD_1),
            "Play-phase custom payload reception -> HOOK_NET_C2S.");
        add(specs, "net.redirectUseItemOn", CLS_SERVER_GAME_PACKET_LISTENER, Domain.SERVER,
            MethodHook.redirectInvoke("handleUseItemOn", DESC_HANDLE_USE_ITEM_ON,
                CLS_SERVER_PLAYER_GAME_MODE, "useItemOn", DESC_USE_ITEM_ON,
                ADAPTER_OWNER, "redirectUseItemOn",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)"
                    + "Ljava/lang/Object;"),
            "Vetoable useItemOn returning non-null InteractionResult (FAIL/CONSUME).");

        // 13. ServerPlayerGameMode: useItemOn (direct callers) and destroyBlock (veto + passive suppression).
        add(specs, "gameMode.useItemOn", CLS_SERVER_PLAYER_GAME_MODE, Domain.SERVER,
            MethodHook.head("useItemOn", DESC_USE_ITEM_ON,
                ADAPTER_OWNER, "onUseItemOnHead",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V",
                Arg.ALOAD_0, Arg.ALOAD_1, Arg.ALOAD_2, Arg.ALOAD_3, Arg.aload(4), Arg.aload(5)),
            "Direct useItemOn observer (deduplicated with net.redirectUseItemOn via WorldEventGate).");
        add(specs, "gameMode.destroyBlock.head", CLS_SERVER_PLAYER_GAME_MODE, Domain.SERVER,
            MethodHook.headVeto("destroyBlock", DESC_DESTROY_BLOCK,
                ADAPTER_OWNER, "onDestroyBlockHead", "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                Arg.ALOAD_0, Arg.ALOAD_1),
            "Vetoable player block break + WorldEventGate.enterPlayerDestroy.");
        add(specs, "gameMode.destroyBlock.tail", CLS_SERVER_PLAYER_GAME_MODE, Domain.SERVER,
            MethodHook.tail("destroyBlock", DESC_DESTROY_BLOCK,
                ADAPTER_OWNER, "onDestroyBlockTail", "(Ljava/lang/Object;Ljava/lang/Object;)V",
                Arg.ALOAD_0, Arg.ALOAD_1),
            "Balances WorldEventGate.exitPlayerDestroy on normal return.");

        // 14. BuiltInRegistries.bootStrap: strictly before freeze() to register custom blocks/items.
        add(specs, "registries.bootStrap", CLS_BUILT_IN_REGISTRIES, Domain.SHARED,
            MethodHook.beforeInvoke("bootStrap", "()V",
                CLS_BUILT_IN_REGISTRIES, "freeze", "()V",
                ADAPTER_OWNER, "onRegisterContentHook", "()V"),
            "Custom block/item registration after createContents() and strictly before freeze().");

        // 15. ModelManager: reload begin -> beginResourceReload -> VesselRuntime.beginReload(),
        // and apply tail -> endResourceReload -> VesselRuntime.endReload() (in both direct and
        // Bridge26 modes; MCPT1 spec.blood also emits ModelManager.apply -> VesselRuntime.endReload()).
        // Kept on the adapter/bridge trampoline so ALL_SPECS stays 1-to-1 with Bridge26 and
        // ModelManager.reload does not allocate reload dedup pools twice per reload.
        add(specs, "modelManager.reload", CLS_MODEL_MANAGER, Domain.CLIENT,
            MethodHook.head("reload", DESC_MODEL_RELOAD,
                ADAPTER_OWNER, "onModelReloadBegin", "(Ljava/lang/Object;)V",
                Arg.ALOAD_0),
            "Opens resource-reload deduplication window.");
        add(specs, "modelManager.apply", CLS_MODEL_MANAGER, Domain.CLIENT,
            MethodHook.tail("apply", DESC_MODEL_APPLY,
                ADAPTER_OWNER, "onModelApplyTail", "(Ljava/lang/Object;Ljava/lang/Object;)V",
                Arg.ALOAD_0, Arg.ALOAD_1),
            "Closes resource-reload window (endReload) and invalidates cached atlas GL handle.");

        // 16. FogRenderer: computeFogColor (26.1.2 setupColor) and setupFog.
        add(specs, "fog.computeFogColor", CLS_FOG_RENDERER, Domain.CLIENT,
            MethodHook.tail("computeFogColor", DESC_COMPUTE_FOG_COLOR,
                ADAPTER_OWNER, "onComputeFogColor",
                "(Ljava/lang/Object;Ljava/lang/Object;FLjava/lang/Object;IFLjava/lang/Object;)V",
                Arg.ALOAD_0, Arg.ALOAD_1, Arg.FLOAD_2, Arg.ALOAD_3, Arg.iload(4), Arg.fload(5), Arg.aload(6)),
            "26.1.2 computeFogColor (replaces setupColor) tint override.");
        add(specs, "fog.setupFog", CLS_FOG_RENDERER, Domain.CLIENT,
            MethodHook.head("setupFog", DESC_SETUP_FOG,
                ADAPTER_OWNER, "onSetupFog",
                "(Ljava/lang/Object;Ljava/lang/Object;ILjava/lang/Object;FLjava/lang/Object;)V",
                Arg.ALOAD_0, Arg.ALOAD_1, Arg.ILOAD_2, Arg.ALOAD_3, Arg.fload(4), Arg.aload(5)),
            "Fog setup entry (eye-in-fluid and render-distance depthFar capture).");

        // Build immutable lookup indices (direct adapter and bootstrap bridge) and enforce unique hook IDs.
        List<HookSpec> bridgeSpecs = new ArrayList<HookSpec>(specs.size());
        Map<String, List<HookSpec>> byOwner = new LinkedHashMap<String, List<HookSpec>>();
        Map<String, List<MethodHook>> hooksByOwner = new LinkedHashMap<String, List<MethodHook>>();
        Map<String, List<MethodHook>> serverHooksByOwner = new LinkedHashMap<String, List<MethodHook>>();
        Map<String, List<MethodHook>> bridgeHooksByOwner = new LinkedHashMap<String, List<MethodHook>>();
        Map<String, List<MethodHook>> bridgeServerHooksByOwner = new LinkedHashMap<String, List<MethodHook>>();
        Set<String> seenIds = new LinkedHashSet<String>();
        for (int i = 0; i < specs.size(); i++) {
            HookSpec s = specs.get(i);
            if (!seenIds.add(s.id())) {
                throw new IllegalStateException("Duplicate Mc26PatchPlan hook id: " + s.id());
            }
            MethodHook bridgeHook = retargetToBridge(s.hook());
            bridgeSpecs.add(new HookSpec(s.id(), s.owner(), s.domain(), bridgeHook, s.note()));

            List<HookSpec> specList = byOwner.get(s.owner());
            if (specList == null) {
                specList = new ArrayList<HookSpec>();
                byOwner.put(s.owner(), specList);
            }
            specList.add(s);

            appendHook(hooksByOwner, s.owner(), s.hook());
            appendHook(bridgeHooksByOwner, s.owner(), bridgeHook);

            if (s.appliesTo(true)) {
                appendHook(serverHooksByOwner, s.owner(), s.hook());
                appendHook(bridgeServerHooksByOwner, s.owner(), bridgeHook);
            }
        }

        Map<String, List<HookSpec>> frozenSpecs = new LinkedHashMap<String, List<HookSpec>>(byOwner.size());
        for (Map.Entry<String, List<HookSpec>> e : byOwner.entrySet()) {
            frozenSpecs.put(e.getKey(), Collections.unmodifiableList(e.getValue()));
        }
        // Client-only bootstrap G-buffer stage hooks. Kept outside ALL_SPECS so ALL_SPECS stays
        // strictly 1-to-1 with Bridge26 (54 specs), and appended after HEAD_VETO on renderGroup
        // so vetoed terrain draws never enter a stage.
        MethodHook gbRenderGroupHead = MethodHook.head(
            "renderGroup", DESC_CHUNK_RENDER_GROUP,
            BRIDGE_OWNER, "onGbufferRenderType", "(Ljava/lang/Object;Z)V",
            Arg.ALOAD_1, Arg.intConst(1));
        MethodHook gbRenderGroupTail = MethodHook.tail(
            "renderGroup", DESC_CHUNK_RENDER_GROUP,
            BRIDGE_OWNER, "onGbufferRenderType", "(Ljava/lang/Object;Z)V",
            Arg.ALOAD_1, Arg.intConst(0));
        MethodHook gbSkyHead = MethodHook.head(
            "renderSkyDisc", DESC_SKY_RENDER_DISC,
            BRIDGE_OWNER, "onGbufferPhase", "(IZ)V",
            Arg.intConst(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC), Arg.intConst(1));
        MethodHook gbSkyTail = MethodHook.tail(
            "renderSkyDisc", DESC_SKY_RENDER_DISC,
            BRIDGE_OWNER, "onGbufferPhase", "(IZ)V",
            Arg.intConst(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC), Arg.intConst(0));
        // Vanilla cloud veto ordered strictly before gbCloudsHead so skipped clouds never enter a stage.
        // Note: 26.1.2 GlStateManager caches readFbo/writeFbo and GlCommandEncoder caches lastProgram,
        // so GL HEAD_FILTER hooks remain scoped to 1.21.1 until 26.1.2 cache invalidation is wired.
        MethodHook gbCloudsSkip = MethodHook.headVeto(
            "render", DESC_CLOUD_RENDER,
            BRIDGE_OWNER, "shouldSkipVanillaClouds", "()Z");
        MethodHook gbCloudsHead = MethodHook.head(
            "render", DESC_CLOUD_RENDER,
            BRIDGE_OWNER, "onGbufferPhase", "(IZ)V",
            Arg.intConst(ShaderGbufferBridge.STAGE_GBUFFERS_CLOUDS), Arg.intConst(1));
        MethodHook gbCloudsTail = MethodHook.tail(
            "render", DESC_CLOUD_RENDER,
            BRIDGE_OWNER, "onGbufferPhase", "(IZ)V",
            Arg.intConst(ShaderGbufferBridge.STAGE_GBUFFERS_CLOUDS), Arg.intConst(0));
        appendHook(hooksByOwner, CLS_CHUNK_SECTIONS_TO_RENDER, gbRenderGroupHead);
        appendHook(hooksByOwner, CLS_CHUNK_SECTIONS_TO_RENDER, gbRenderGroupTail);
        appendHook(hooksByOwner, CLS_SKY_RENDERER, gbSkyHead);
        appendHook(hooksByOwner, CLS_SKY_RENDERER, gbSkyTail);
        appendHook(hooksByOwner, CLS_CLOUD_RENDERER, gbCloudsSkip);
        appendHook(hooksByOwner, CLS_CLOUD_RENDERER, gbCloudsHead);
        appendHook(hooksByOwner, CLS_CLOUD_RENDERER, gbCloudsTail);
        appendHook(bridgeHooksByOwner, CLS_CHUNK_SECTIONS_TO_RENDER, gbRenderGroupHead);
        appendHook(bridgeHooksByOwner, CLS_CHUNK_SECTIONS_TO_RENDER, gbRenderGroupTail);
        appendHook(bridgeHooksByOwner, CLS_SKY_RENDERER, gbSkyHead);
        appendHook(bridgeHooksByOwner, CLS_SKY_RENDERER, gbSkyTail);
        appendHook(bridgeHooksByOwner, CLS_CLOUD_RENDERER, gbCloudsSkip);
        appendHook(bridgeHooksByOwner, CLS_CLOUD_RENDERER, gbCloudsHead);
        appendHook(bridgeHooksByOwner, CLS_CLOUD_RENDERER, gbCloudsTail);
        List<MethodHook> gbufferList = new ArrayList<MethodHook>(7);
        gbufferList.add(gbRenderGroupHead);
        gbufferList.add(gbRenderGroupTail);
        gbufferList.add(gbSkyHead);
        gbufferList.add(gbSkyTail);
        gbufferList.add(gbCloudsSkip);
        gbufferList.add(gbCloudsHead);
        gbufferList.add(gbCloudsTail);
        GBUFFER_HOOKS = Collections.unmodifiableList(gbufferList);

        // Client-only bootstrap tooltip width clamp hooks on DefaultTooltipPositioner and
        // MenuTooltipPositioner.positionTooltip. Kept outside ALL_SPECS so ALL_SPECS stays 1-to-1 with Bridge26.
        MethodHook ttDefault = MethodHook.headFilterIntArg0(
            "positionTooltip", DESC_POSITION_TOOLTIP,
            BRIDGE_OWNER, "clampTooltipScreenWidth", "(I)I");
        MethodHook ttMenu = MethodHook.headFilterIntArg0(
            "positionTooltip", DESC_POSITION_TOOLTIP,
            BRIDGE_OWNER, "clampTooltipScreenWidth", "(I)I");
        appendHook(hooksByOwner, CLS_DEFAULT_TOOLTIP_POSITIONER, ttDefault);
        appendHook(hooksByOwner, CLS_MENU_TOOLTIP_POSITIONER, ttMenu);
        appendHook(bridgeHooksByOwner, CLS_DEFAULT_TOOLTIP_POSITIONER, ttDefault);
        appendHook(bridgeHooksByOwner, CLS_MENU_TOOLTIP_POSITIONER, ttMenu);
        List<MethodHook> tooltipList = new ArrayList<MethodHook>(2);
        tooltipList.add(ttDefault);
        tooltipList.add(ttMenu);
        TOOLTIP_HOOKS = Collections.unmodifiableList(tooltipList);

        // Client-only ClientLevel chunk load/unload hooks (for singleplayer and remote multiplayer
        // client terrain ingest). Kept outside ALL_SPECS so ALL_SPECS stays 1-to-1 with Bridge26 (54 specs),
        // reusing existing onChunkLoad/onChunkUnload trampolines on adapter/MarrowBridge.
        MethodHook clientChunkLoad = MethodHook.tail(
            "onChunkLoaded", DESC_CHUNK_POS_VOID,
            ADAPTER_OWNER, "onChunkLoad", "(Ljava/lang/Object;Ljava/lang/Object;)V",
            Arg.ALOAD_0, Arg.ALOAD_1);
        MethodHook clientChunkUnload = MethodHook.head(
            "unload", DESC_LEVEL_CHUNK_VOID,
            ADAPTER_OWNER, "onChunkUnload", "(Ljava/lang/Object;Ljava/lang/Object;)V",
            Arg.ALOAD_0, Arg.ALOAD_1);
        MethodHook bridgeClientChunkLoad = retargetToBridge(clientChunkLoad);
        MethodHook bridgeClientChunkUnload = retargetToBridge(clientChunkUnload);
        appendHook(hooksByOwner, CLS_CLIENT_LEVEL, clientChunkLoad);
        appendHook(hooksByOwner, CLS_CLIENT_LEVEL, clientChunkUnload);
        appendHook(bridgeHooksByOwner, CLS_CLIENT_LEVEL, bridgeClientChunkLoad);
        appendHook(bridgeHooksByOwner, CLS_CLIENT_LEVEL, bridgeClientChunkUnload);
        List<MethodHook> clientChunkList = new ArrayList<MethodHook>(2);
        clientChunkList.add(clientChunkLoad);
        clientChunkList.add(clientChunkUnload);
        CLIENT_CHUNK_HOOKS = Collections.unmodifiableList(clientChunkList);

        // Legacy bootstrap descriptor for Commands.performPrefixedCommand, retained on commandsHook()
        // for API compatibility. Active transformation installs COMMAND_VETO_HOOK on
        // Commands.performCommand instead so performPrefixedCommand -> performCommand does not
        // double-fire onCommandExec and all command entry points can veto cleanly.
        COMMANDS_HOOK = MethodHook.head(
            "performPrefixedCommand", DESC_PERFORM_PREFIXED_COMMAND,
            BRIDGE_OWNER, "onCommandExec", "(Ljava/lang/Object;Ljava/lang/String;I)V",
            Arg.ALOAD_1, Arg.ALOAD_2, Arg.intConst(HostAbi.MC_26_1_2));

        // Shared bootstrap command-veto and combat-damage HEAD_VETO hooks. Kept outside ALL_SPECS so
        // ALL_SPECS stays strictly 1-to-1 with Bridge26 (54 specs).
        COMMAND_VETO_HOOK = MethodHook.headVeto(
            "performCommand", DESC_PERFORM_COMMAND,
            BRIDGE_OWNER, "onCommandExecVeto", "(Ljava/lang/Object;Ljava/lang/String;)Z",
            Arg.ALOAD_1, Arg.ALOAD_2);
        COMBAT_DAMAGE_HOOK = MethodHook.headVeto(
            "hurtServer", DESC_HURT_SERVER,
            BRIDGE_OWNER, "onCombatDamageServer",
            "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;F)Z",
            false,
            Arg.ALOAD_0, Arg.ALOAD_1, Arg.ALOAD_2, Arg.FLOAD_3);
        List<MethodHook> combatCmdList = new ArrayList<MethodHook>(2);
        combatCmdList.add(COMMAND_VETO_HOOK);
        combatCmdList.add(COMBAT_DAMAGE_HOOK);
        COMBAT_AND_COMMAND_HOOKS = Collections.unmodifiableList(combatCmdList);

        appendHook(hooksByOwner, CLS_COMMANDS, COMMAND_VETO_HOOK);
        appendHook(serverHooksByOwner, CLS_COMMANDS, COMMAND_VETO_HOOK);
        appendHook(bridgeHooksByOwner, CLS_COMMANDS, COMMAND_VETO_HOOK);
        appendHook(bridgeServerHooksByOwner, CLS_COMMANDS, COMMAND_VETO_HOOK);
        appendHook(hooksByOwner, CLS_LIVING_ENTITY, COMBAT_DAMAGE_HOOK);
        appendHook(serverHooksByOwner, CLS_LIVING_ENTITY, COMBAT_DAMAGE_HOOK);
        appendHook(bridgeHooksByOwner, CLS_LIVING_ENTITY, COMBAT_DAMAGE_HOOK);
        appendHook(bridgeServerHooksByOwner, CLS_LIVING_ENTITY, COMBAT_DAMAGE_HOOK);

        // Bootstrap custom payload codec wrap, client S2C reception, scoped block-drop suppression,
        // and pre-world-load chunk-ingest discard hooks. Kept outside ALL_SPECS (54 specs).
        MethodHook customPayloadCodecHook = MethodHook.redirectInvoke(
            "codec", DESC_CUSTOM_PAYLOAD_CODEC,
            "java/util/stream/Stream", "collect", "(Ljava/util/stream/Collector;)Ljava/lang/Object;",
            BRIDGE_OWNER, "wrapCustomPayloadCodecMap",
            "(Ljava/util/stream/Stream;Ljava/util/stream/Collector;)Ljava/lang/Object;");
        MethodHook clientCustomPayloadHook = MethodHook.headVeto(
            "handleCustomPayload", DESC_CLIENTBOUND_CUSTOM_PAYLOAD,
            BRIDGE_OWNER, "onNetS2C", "(Ljava/lang/Object;Ljava/lang/Object;)Z",
            Arg.ALOAD_0, Arg.ALOAD_1);
        // Guard static Block.dropResources rather than Block.playerDestroy so mining statistics
        // (Stats.BLOCK_MINED) and food exhaustion still run when vanilla drops are suppressed.
        MethodHook blockPlayerDestroyHook = MethodHook.headVeto(
            "dropResources", DESC_BLOCK_DROP_RESOURCES,
            BRIDGE_OWNER, "shouldSuppressPlayerDestroy", "(Ljava/lang/Object;Ljava/lang/Object;I)Z",
            Arg.ALOAD_1, Arg.ALOAD_2, Arg.intConst(HostAbi.MC_26_1_2));
        MethodHook beforeLoadLevelHook = MethodHook.head(
            "loadLevel", "()V",
            BRIDGE_OWNER, "onBeforeWorldLoad", "(Ljava/lang/Object;I)V",
            Arg.ALOAD_0, Arg.intConst(HostAbi.MC_26_1_2));

        appendHook(hooksByOwner, CLS_CUSTOM_PACKET_PAYLOAD, customPayloadCodecHook);
        appendHook(serverHooksByOwner, CLS_CUSTOM_PACKET_PAYLOAD, customPayloadCodecHook);
        appendHook(bridgeHooksByOwner, CLS_CUSTOM_PACKET_PAYLOAD, customPayloadCodecHook);
        appendHook(bridgeServerHooksByOwner, CLS_CUSTOM_PACKET_PAYLOAD, customPayloadCodecHook);

        appendHook(hooksByOwner, CLS_CLIENT_COMMON_PACKET_LISTENER, clientCustomPayloadHook);
        appendHook(bridgeHooksByOwner, CLS_CLIENT_COMMON_PACKET_LISTENER, clientCustomPayloadHook);

        appendHook(hooksByOwner, CLS_BLOCK, blockPlayerDestroyHook);
        appendHook(serverHooksByOwner, CLS_BLOCK, blockPlayerDestroyHook);
        appendHook(bridgeHooksByOwner, CLS_BLOCK, blockPlayerDestroyHook);
        appendHook(bridgeServerHooksByOwner, CLS_BLOCK, blockPlayerDestroyHook);

        appendHook(hooksByOwner, CLS_MINECRAFT_SERVER, beforeLoadLevelHook);
        appendHook(serverHooksByOwner, CLS_MINECRAFT_SERVER, beforeLoadLevelHook);
        appendHook(bridgeHooksByOwner, CLS_MINECRAFT_SERVER, beforeLoadLevelHook);
        appendHook(bridgeServerHooksByOwner, CLS_MINECRAFT_SERVER, beforeLoadLevelHook);

        Map<String, List<MethodHook>> frozenHooks = freezeHookMap(hooksByOwner);
        Map<String, List<MethodHook>> frozenServerHooks = freezeHookMap(serverHooksByOwner);
        Map<String, List<MethodHook>> frozenBridgeHooks = freezeHookMap(bridgeHooksByOwner);
        Map<String, List<MethodHook>> frozenBridgeServerHooks = freezeHookMap(bridgeServerHooksByOwner);

        ALL_SPECS = Collections.unmodifiableList(specs);
        BRIDGE_ALL_SPECS = Collections.unmodifiableList(bridgeSpecs);
        SPECS_BY_OWNER = Collections.unmodifiableMap(frozenSpecs);
        HOOKS_BY_OWNER = Collections.unmodifiableMap(frozenHooks);
        SERVER_HOOKS_BY_OWNER = Collections.unmodifiableMap(frozenServerHooks);
        BRIDGE_HOOKS_BY_OWNER = Collections.unmodifiableMap(frozenBridgeHooks);
        BRIDGE_SERVER_HOOKS_BY_OWNER = Collections.unmodifiableMap(frozenBridgeServerHooks);
        // In 26.1.2, Window.<init> delegates GLFW.glfwCreateWindow into Window.createGlfwWindow
        // immediately after GpuBackend.setWindowHints(), so inserting GLFW_VISIBLE = 0 right
        // before glfwCreateWindow hides the window cleanly without losing to backend defaults.
        // Kept outside ALL_SPECS so ALL_SPECS remains strictly adapter/bridge trampolines.
        HEADLESS_WINDOW_HOOK = MethodHook.beforeInvoke(
            "createGlfwWindow", DESC_WINDOW_CREATE_GLFW,
            GLFW_CLASS, "glfwCreateWindow", "(IILjava/lang/CharSequence;JJ)J",
            GLFW_CLASS, "glfwWindowHint", "(II)V",
            Arg.intConst(GLFW_VISIBLE), Arg.intConst(0));
        CLIENT_WINDOW_HEADLESS_HOOKS = prependHook(HEADLESS_WINDOW_HOOK, frozenHooks.get(CLS_WINDOW));
        BRIDGE_CLIENT_WINDOW_HEADLESS_HOOKS = prependHook(HEADLESS_WINDOW_HOOK, frozenBridgeHooks.get(CLS_WINDOW));
        // Wrap PackRepository.<init>(RepositorySource...) via bootstrap MarrowBridge.wrapPackSources
        // so VirtualPackV2 is injected on both client resources and server datapacks (and works under
        // isolated classloaders). Kept outside ALL_SPECS so ALL_SPECS stays strictly 1-to-1 with Bridge26.
        PACK_REPOSITORY_HOOK = MethodHook.head(
            "<init>", DESC_PACK_REPOSITORY_INIT,
            BRIDGE_OWNER, "wrapPackSources", "([Ljava/lang/Object;I)[Ljava/lang/Object;",
            Arg.ALOAD_1, Arg.intConst(HostAbi.MC_26_1_2));
        PACK_REPOSITORY_HOOKS = Collections.singletonList(PACK_REPOSITORY_HOOK);
        Set<String> allTargets = new LinkedHashSet<String>(frozenHooks.keySet());
        allTargets.add(CLS_PACK_REPOSITORY);
        // Client-only directional shade bypass (oldLighting == false). Kept outside ALL_SPECS
        // and SERVER_TARGET_CLASSES so ALL_SPECS stays strictly 1-to-1 with Bridge26 (54 specs).
        allTargets.add(CLS_CARDINAL_LIGHTING);
        Set<String> srvTargets = new LinkedHashSet<String>(frozenServerHooks.keySet());
        srvTargets.add(CLS_PACK_REPOSITORY);
        TARGET_CLASSES = Collections.unmodifiableSet(allTargets);
        SERVER_TARGET_CLASSES = Collections.unmodifiableSet(srvTargets);
    }

    private Mc26PatchPlan() {}

    private static void add(
        List<HookSpec> out,
        String id,
        String owner,
        Domain domain,
        MethodHook hook,
        String note
    ) {
        out.add(new HookSpec(id, owner, domain, hook, note));
    }

    private static void appendHook(Map<String, List<MethodHook>> map, String owner, MethodHook hook) {
        List<MethodHook> list = map.get(owner);
        if (list == null) {
            list = new ArrayList<MethodHook>();
            map.put(owner, list);
        }
        list.add(hook);
    }

    private static Map<String, List<MethodHook>> freezeHookMap(Map<String, List<MethodHook>> src) {
        Map<String, List<MethodHook>> frozen = new LinkedHashMap<String, List<MethodHook>>(src.size());
        for (Map.Entry<String, List<MethodHook>> e : src.entrySet()) {
            frozen.put(e.getKey(), Collections.unmodifiableList(e.getValue()));
        }
        return frozen;
    }

    private static List<MethodHook> prependHook(MethodHook first, List<MethodHook> rest) {
        List<MethodHook> out = new ArrayList<MethodHook>((rest != null ? rest.size() : 0) + 1);
        out.add(first);
        if (rest != null) {
            out.addAll(rest);
        }
        return Collections.unmodifiableList(out);
    }

    static MethodHook retargetToBridge(MethodHook h) {
        if (!ADAPTER_OWNER.equals(h.targetOwner)) {
            return h;
        }
        if (h.point == Point.HEAD) {
            return MethodHook.head(h.methodName, h.methodDesc, BRIDGE_OWNER, h.targetName, h.targetDesc, h.args);
        }
        if (h.point == Point.HEAD_VETO) {
            return MethodHook.headVeto(
                h.methodName, h.methodDesc, BRIDGE_OWNER, h.targetName, h.targetDesc, h.vetoReturnTrue, h.args);
        }
        if (h.point == Point.TAIL) {
            return MethodHook.tail(h.methodName, h.methodDesc, BRIDGE_OWNER, h.targetName, h.targetDesc, h.args);
        }
        if (h.point == Point.BEFORE_INVOKE) {
            if (h.hasPrevSipush) {
                return MethodHook.beforeInvokeWithSipush(
                    h.methodName, h.methodDesc, h.matchOwner, h.matchName, h.matchDesc, h.prevSipush,
                    BRIDGE_OWNER, h.targetName, h.targetDesc, h.args);
            }
            return MethodHook.beforeInvoke(
                h.methodName, h.methodDesc, h.matchOwner, h.matchName, h.matchDesc,
                BRIDGE_OWNER, h.targetName, h.targetDesc, h.args);
        }
        if (h.point == Point.AFTER_INVOKE) {
            return MethodHook.afterInvoke(
                h.methodName, h.methodDesc, h.matchOwner, h.matchName, h.matchDesc,
                BRIDGE_OWNER, h.targetName, h.targetDesc, h.args);
        }
        if (h.point == Point.REDIRECT_INVOKE) {
            return MethodHook.redirectInvoke(
                h.methodName, h.methodDesc, h.matchOwner, h.matchName, h.matchDesc,
                BRIDGE_OWNER, h.targetName, h.targetDesc);
        }
        if (h.point == Point.HEAD_FILTER_INT_ARG0) {
            return MethodHook.headFilterIntArg0(
                h.methodName, h.methodDesc, BRIDGE_OWNER, h.targetName, h.targetDesc);
        }
        if (h.point == Point.HEAD_FILTER_INT_ARG1_FROM_01) {
            return MethodHook.headFilterIntArg1From01(
                h.methodName, h.methodDesc, BRIDGE_OWNER, h.targetName, h.targetDesc);
        }
        throw new IllegalStateException("Unsupported Mc26PatchPlan hook point: " + h.point);
    }

    /** Returns the full ordered, unmodifiable list of declarative 26.1.2 hook specs. */
    public static List<HookSpec> allSpecs() {
        return ALL_SPECS;
    }

    /**
     * Returns the full ordered, unmodifiable list of declarative 26.1.2 hook specs, targeting
     * {@link #BRIDGE_OWNER} when {@code useBootstrapBridge} is {@code true} or
     * {@link #ADAPTER_OWNER} when {@code false}.
     */
    public static List<HookSpec> allSpecs(boolean useBootstrapBridge) {
        return useBootstrapBridge ? BRIDGE_ALL_SPECS : ALL_SPECS;
    }

    /** Returns all unique vanilla 26.1.2 internal class names targeted on the client (including integrated server). */
    public static Set<String> targetClasses() {
        return TARGET_CLASSES;
    }

    /** Returns all unique vanilla 26.1.2 internal class names targeted for the requested process mode. */
    public static Set<String> targetClasses(boolean dedicatedServer) {
        return dedicatedServer ? SERVER_TARGET_CLASSES : TARGET_CLASSES;
    }

    /** Returns {@code true} when {@code internalName} has at least one hook in client/combined mode. */
    public static boolean isTargetClass(String internalName) {
        return internalName != null && TARGET_CLASSES.contains(internalName);
    }

    /** Returns {@code true} when {@code internalName} has at least one hook for the given process mode. */
    public static boolean isTargetClass(String internalName, boolean dedicatedServer) {
        if (internalName == null) {
            return false;
        }
        return dedicatedServer
            ? SERVER_TARGET_CLASSES.contains(internalName)
            : TARGET_CLASSES.contains(internalName);
    }

    /** Returns all {@link HookSpec} entries owned by {@code internalName}, or an empty list. */
    public static List<HookSpec> specsFor(String internalName) {
        if (internalName == null) {
            return Collections.emptyList();
        }
        List<HookSpec> list = SPECS_BY_OWNER.get(internalName);
        return list != null ? list : Collections.<HookSpec>emptyList();
    }

    /** Returns all {@link MethodHook} entries for {@code internalName} in client/combined mode. */
    public static List<MethodHook> hooksFor(String internalName) {
        return hooksFor(internalName, false);
    }

    /**
     * Returns {@code true} when headless window hiding is enabled via the {@code marrow.headless}
     * system property or the active {@link HostCoreRuntime}.
     */
    public static boolean isHeadless() {
        if (HostCoreAgent.boolOption("marrow.headless", null, null)) {
            return true;
        }
        HostCoreRuntime rt = HostCoreAgent.Boot.activeRuntime();
        return rt != null && rt.isHeadless();
    }

    /** Returns the conditional {@code GLFW_VISIBLE = 0} hook injected on {@code Window} when headless. */
    public static MethodHook headlessWindowHook() {
        return HEADLESS_WINDOW_HOOK;
    }

    /** Returns the bootstrap {@code PackRepository.<init>} argument-wrap hook descriptor. */
    public static MethodHook packRepositoryHook() {
        return PACK_REPOSITORY_HOOK;
    }

    /**
     * Returns the legacy bootstrap {@code Commands.performPrefixedCommand} hook descriptor.
     * Active {@link #CLS_COMMANDS} transformation uses {@link #commandVetoHook()}.
     */
    public static MethodHook commandsHook() {
        return COMMANDS_HOOK;
    }

    /** Returns the bootstrap {@code Commands.performCommand} {@code HEAD_VETO} hook descriptor. */
    public static MethodHook commandVetoHook() {
        return COMMAND_VETO_HOOK;
    }

    /** Returns the bootstrap {@code LivingEntity.hurtServer} {@code HEAD_VETO} hook descriptor. */
    public static MethodHook combatDamageHook() {
        return COMBAT_DAMAGE_HOOK;
    }

    /**
     * Returns the bootstrap {@code MarrowBridge} command-veto and combat-damage hooks (kept
     * outside {@link #allSpecs()}).
     */
    public static List<MethodHook> combatAndCommandHooks() {
        return COMBAT_AND_COMMAND_HOOKS;
    }

    /** Returns {@code true} when {@code hook} is a bootstrap command-veto or combat-damage hook. */
    public static boolean isCombatOrCommandHook(MethodHook hook) {
        if (hook == null || hook.point != Point.HEAD_VETO || hook.vetoReturnTrue || hook.invertVeto
            || !BRIDGE_OWNER.equals(hook.targetOwner)) {
            return false;
        }
        return ("onCommandExecVeto".equals(hook.targetName)
                && "(Ljava/lang/Object;Ljava/lang/String;)Z".equals(hook.targetDesc))
            || ("onCombatDamageServer".equals(hook.targetName)
                && "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;F)Z".equals(hook.targetDesc));
    }

    /** Returns the client-only bootstrap {@code MarrowBridge} G-buffer hooks (kept outside {@link #allSpecs()}). */
    public static List<MethodHook> gbufferHooks() {
        return GBUFFER_HOOKS;
    }

    /** Returns {@code true} when {@code hook} is one of the client-only bootstrap G-buffer hooks. */
    public static boolean isGbufferHook(MethodHook hook) {
        return hook != null && BRIDGE_OWNER.equals(hook.targetOwner)
            && ("onGbufferPhase".equals(hook.targetName)
                || "onGbufferRenderType".equals(hook.targetName)
                || "shouldSkipVanillaClouds".equals(hook.targetName));
    }

    /** Returns the client-only bootstrap {@code MarrowBridge} tooltip clamp hooks (kept outside {@link #allSpecs()}). */
    public static List<MethodHook> tooltipHooks() {
        return TOOLTIP_HOOKS;
    }

    /** Returns the client-only {@code ClientLevel} chunk load/unload hooks (kept outside {@link #allSpecs()}). */
    public static List<MethodHook> clientChunkHooks() {
        return CLIENT_CHUNK_HOOKS;
    }

    /**
     * Returns {@code true} when {@code hook} is one of the shared bootstrap payload, drop
     * suppression, or pre-world-load hooks targeting {@link #BRIDGE_OWNER} in both modes.
     */
    public static boolean isRuntimeBootstrapHook(MethodHook hook) {
        if (hook == null || !BRIDGE_OWNER.equals(hook.targetOwner)) {
            return false;
        }
        return "wrapCustomPayloadCodecMap".equals(hook.targetName)
            || "onNetS2C".equals(hook.targetName)
            || "shouldSuppressPlayerDestroy".equals(hook.targetName)
            || "onBeforeWorldLoad".equals(hook.targetName);
    }

    /** Returns {@code true} when {@code hook} is one of the client-only bootstrap tooltip clamp hooks. */
    public static boolean isTooltipHook(MethodHook hook) {
        return hook != null
            && hook.point == Point.HEAD_FILTER_INT_ARG0
            && BRIDGE_OWNER.equals(hook.targetOwner)
            && "clampTooltipScreenWidth".equals(hook.targetName)
            && "(I)I".equals(hook.targetDesc);
    }

    /**
     * Returns a stage- and mode-scoped {@link TransformCache} key for {@code internalName} so
     * switching headless or dedicated-server modes never reuses stale cached bytecode.
     */
    public static String cacheKey(String internalName, boolean dedicatedServer, boolean headless) {
        return cacheKey(internalName, dedicatedServer, headless, false);
    }

    /**
     * Returns a stage-, mode-, and bridge-scoped {@link TransformCache} key for
     * {@code internalName} so switching headless, dedicated-server, or bootstrap-bridge modes
     * never reuses stale cached bytecode.
     */
    public static String cacheKey(
        String internalName,
        boolean dedicatedServer,
        boolean headless,
        boolean useBootstrapBridge
    ) {
        Objects.requireNonNull(internalName, "internalName");
        return (useBootstrapBridge ? "mc26b|h=" : "mc26|h=") + (headless ? '1' : '0')
            + "|s=" + (dedicatedServer ? '1' : '0')
            + '|' + internalName;
    }

    /** Returns all {@link MethodHook} entries for {@code internalName} for the given process mode. */
    public static List<MethodHook> hooksFor(String internalName, boolean dedicatedServer) {
        return hooksFor(internalName, dedicatedServer, isHeadless());
    }

    /**
     * Returns all {@link MethodHook} entries for {@code internalName} for the given process mode,
     * including the {@code GLFW_VISIBLE = 0} hook on {@link #CLS_WINDOW} when {@code headless}
     * is {@code true} on a client process.
     */
    public static List<MethodHook> hooksFor(String internalName, boolean dedicatedServer, boolean headless) {
        return hooksFor(internalName, dedicatedServer, headless, false);
    }

    /**
     * Returns all {@link MethodHook} entries for {@code internalName} for the given process mode.
     * When {@code useBootstrapBridge} is {@code true}, adapter trampolines target
     * {@link #BRIDGE_OWNER} instead of {@link #ADAPTER_OWNER}; {@link #headlessWindowHook()}
     * remains targeted at {@link #GLFW_CLASS}.
     */
    public static List<MethodHook> hooksFor(
        String internalName,
        boolean dedicatedServer,
        boolean headless,
        boolean useBootstrapBridge
    ) {
        if (internalName == null) {
            return Collections.emptyList();
        }
        if (CLS_PACK_REPOSITORY.equals(internalName)) {
            return PACK_REPOSITORY_HOOKS;
        }
        if (!dedicatedServer && headless && CLS_WINDOW.equals(internalName)) {
            return useBootstrapBridge ? BRIDGE_CLIENT_WINDOW_HEADLESS_HOOKS : CLIENT_WINDOW_HEADLESS_HOOKS;
        }
        Map<String, List<MethodHook>> byOwner;
        if (useBootstrapBridge) {
            byOwner = dedicatedServer ? BRIDGE_SERVER_HOOKS_BY_OWNER : BRIDGE_HOOKS_BY_OWNER;
        } else {
            byOwner = dedicatedServer ? SERVER_HOOKS_BY_OWNER : HOOKS_BY_OWNER;
        }
        List<MethodHook> list = byOwner.get(internalName);
        return list != null ? list : Collections.<MethodHook>emptyList();
    }

    /**
     * Applies all client/combined hooks for {@code internalName} via {@link ClassFilePatcherV2},
     * returning {@code null} when the class is not targeted or no hook matched.
     */
    public static byte[] patchClass(String internalName, byte[] classBytes) {
        return patchClass(internalName, classBytes, false);
    }

    /**
     * Applies all hooks matching {@code dedicatedServer} for {@code internalName} via
     * {@link ClassFilePatcherV2}, returning {@code null} when untouched.
     */
    public static byte[] patchClass(String internalName, byte[] classBytes, boolean dedicatedServer) {
        return patchClass(internalName, classBytes, dedicatedServer, isHeadless());
    }

    /**
     * Applies all hooks matching {@code dedicatedServer} and {@code headless} for
     * {@code internalName} via {@link ClassFilePatcherV2}, returning {@code null} when untouched.
     */
    public static byte[] patchClass(
        String internalName,
        byte[] classBytes,
        boolean dedicatedServer,
        boolean headless
    ) {
        return patchClass(internalName, classBytes, dedicatedServer, headless, false);
    }

    /**
     * Applies all hooks matching {@code dedicatedServer}, {@code headless}, and
     * {@code useBootstrapBridge} for {@code internalName} via {@link ClassFilePatcherV2},
     * returning {@code null} when untouched.
     */
    public static byte[] patchClass(
        String internalName,
        byte[] classBytes,
        boolean dedicatedServer,
        boolean headless,
        boolean useBootstrapBridge
    ) {
        if (classBytes == null || internalName == null) {
            return null;
        }
        // Mc26PatchPlan has no local StackMapTable shifter: PackRepository.<init> delegates to
        // Mc21PatchPlan.patchPackRepositoryInit (vanilla 26.1.2 PackRepository.<init> has no
        // StackMapTable), and all other hooks (including Minecraft.<init> tail) use
        // ClassFilePatcherV2.patch, which remaps ITEM_Uninitialized (tag 8) offsets below 65535.
        if (CLS_PACK_REPOSITORY.equals(internalName)) {
            return Mc21PatchPlan.patchPackRepositoryInit(classBytes, DESC_PACK_REPOSITORY_INIT, HostAbi.MC_26_1_2);
        }
        if (!dedicatedServer && CLS_CARDINAL_LIGHTING.equals(internalName)) {
            // Minecraft 26.1.2 replaced ClientLevel.getShade(Direction, boolean)F with the
            // CardinalLighting record (private final face fields accessed via byFace and the six
            // accessors). Reuse Mc21PatchPlan's shared 8-byte StackMapTable-aware prologue helper.
            return Mc21PatchPlan.patchFloatReturnOneWhenOldLightingDisabled(
                classBytes, CARDINAL_LIGHTING_METHODS, CARDINAL_LIGHTING_DESCS);
        }
        List<MethodHook> hooks = hooksFor(internalName, dedicatedServer, headless, useBootstrapBridge);
        if (hooks.isEmpty()) {
            return null;
        }
        return ClassFilePatcherV2.patch(classBytes, hooks);
    }
}