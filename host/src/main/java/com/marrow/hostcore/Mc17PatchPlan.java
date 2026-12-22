package com.marrow.hostcore;

import com.marrow.hostcore.ClassFilePatcherV2.Arg;
import com.marrow.hostcore.ClassFilePatcherV2.InjectField;
import com.marrow.hostcore.ClassFilePatcherV2.MethodHook;
import com.marrow.hostcore.ClassFilePatcherV2.Point;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Pure Java 8 bytecode hook plan for unmodified vanilla Minecraft 1.7.10.
 *
 * <p>Every Minecraft class, method, field, and invocation target descriptor is resolved
 * strictly from a checksummed {@link SymbolTable} ({@code MVMAP} v1) using canonical
 * Mojang/MCP internal names. Zero obfuscated names or third-party mod-loader
 * symbols are referenced here.
 *
 * <p>All resolved hooks target the unified bootstrap trampoline
 * {@code com/marrow/bridge/MarrowBridge} and emit {@link ClassFilePatcherV2.MethodHook}
 * descriptors suitable for transforming {@code major == 50} (Java 6) framed and frameless
 * vanilla 1.7.10 classfiles.
 */
public final class Mc17PatchPlan {
    /** Internal name of the unified bootstrap trampoline class. */
    public static final String BRIDGE_CLASS = "com/marrow/bridge/MarrowBridge";

    /** OpenGL {@code GL_DEPTH_BUFFER_BIT} constant matched before {@code renderHand}. */
    public static final int GL_DEPTH_BUFFER_BIT = 256;

    /** Canonical Mojang internal name for {@code Minecraft}. */
    public static final String MC_MINECRAFT = "net/minecraft/client/Minecraft";
    /** Canonical Mojang internal name for {@code EntityRenderer}. */
    public static final String MC_ENTITY_RENDERER = "net/minecraft/client/renderer/EntityRenderer";
    /** Canonical Mojang internal name for {@code GuiIngame}. */
    public static final String MC_GUI_INGAME = "net/minecraft/client/gui/GuiIngame";
    /** Canonical Mojang internal name for {@code GuiScreen}. */
    public static final String MC_GUI_SCREEN = "net/minecraft/client/gui/GuiScreen";
    /** Canonical Mojang internal name for {@code Chunk}. */
    public static final String MC_CHUNK = "net/minecraft/world/chunk/Chunk";
    /** Canonical Mojang internal name for {@code ServerConfigurationManager}. */
    public static final String MC_SERVER_CONFIG_MANAGER =
        "net/minecraft/server/management/ServerConfigurationManager";
    /** Canonical Mojang internal name for {@code NetHandlerPlayServer}. */
    public static final String MC_NET_HANDLER_PLAY_SERVER =
        "net/minecraft/network/NetHandlerPlayServer";
    /** Canonical Mojang internal name for {@code ItemInWorldManager}. */
    public static final String MC_ITEM_IN_WORLD_MANAGER =
        "net/minecraft/server/management/ItemInWorldManager";
    /** Canonical Mojang internal name for {@code Block}. */
    public static final String MC_BLOCK = "net/minecraft/block/Block";
    /** Canonical Mojang internal name for {@code Item}. */
    public static final String MC_ITEM = "net/minecraft/item/Item";
    /** Canonical Mojang internal name for {@code SimpleReloadableResourceManager}. */
    public static final String MC_SIMPLE_RELOADABLE_RESOURCE_MANAGER =
        "net/minecraft/client/resources/SimpleReloadableResourceManager";
    /** Canonical Mojang internal name for {@code DefaultResourcePack}. */
    public static final String MC_DEFAULT_RESOURCE_PACK =
        "net/minecraft/client/resources/DefaultResourcePack";
    /** Canonical Mojang internal name for {@code MinecraftServer}. */
    public static final String MC_MINECRAFT_SERVER = "net/minecraft/server/MinecraftServer";
    /** Canonical Mojang internal name for {@code IntegratedServer}. */
    public static final String MC_INTEGRATED_SERVER = "net/minecraft/server/integrated/IntegratedServer";
    /** Canonical Mojang internal name for {@code RenderGlobal}. */
    public static final String MC_RENDER_GLOBAL = "net/minecraft/client/renderer/RenderGlobal";
    /** Canonical Mojang internal name for {@code ChunkProviderServer}. */
    public static final String MC_CHUNK_PROVIDER_SERVER =
        "net/minecraft/world/gen/ChunkProviderServer";
    /** Canonical Mojang internal name for {@code CommandHandler}. */
    public static final String MC_COMMAND_HANDLER = "net/minecraft/command/CommandHandler";
    /** Canonical Mojang internal name for {@code EntityLivingBase}. */
    public static final String MC_ENTITY_LIVING_BASE = "net/minecraft/entity/EntityLivingBase";
    /** Canonical Mojang internal name for {@code NetHandlerPlayClient}. */
    public static final String MC_NET_HANDLER_PLAY_CLIENT =
        "net/minecraft/client/network/NetHandlerPlayClient";

    private static final String LWJGL_DISPLAY = "org/lwjgl/opengl/Display";
    private static final String LWJGL_GL11 = "org/lwjgl/opengl/GL11";
    private static final String LWJGL_KEYBOARD = "org/lwjgl/input/Keyboard";

    /** All canonical 1.7.10 hook-domain classes resolved eagerly into {@link #resolvedClasses()}. */
    private static final String[] TRACKED_CLASSES = {
        MC_MINECRAFT,
        MC_ENTITY_RENDERER,
        MC_GUI_INGAME,
        MC_GUI_SCREEN,
        MC_CHUNK,
        MC_SERVER_CONFIG_MANAGER,
        MC_NET_HANDLER_PLAY_SERVER,
        MC_ITEM_IN_WORLD_MANAGER,
        MC_BLOCK,
        MC_ITEM,
        MC_SIMPLE_RELOADABLE_RESOURCE_MANAGER,
        MC_DEFAULT_RESOURCE_PACK,
        MC_MINECRAFT_SERVER,
        MC_RENDER_GLOBAL,
        MC_CHUNK_PROVIDER_SERVER,
        MC_COMMAND_HANDLER
    };

    private static final int WORLD_EVENT_LOAD_BIT = 25;
    private static final int WORLD_EVENT_SAVE_BIT = 26;

    /** Immutable record describing one logical 1.7.10 hook and its resolved bytecode descriptor. */
    public static final class HookSpec {
        public final String id;
        public final String mojangOwner;
        public final String mojangMethod;
        public final String mojangDesc;
        public final boolean clientOnly;
        public final boolean optional;
        public final Point point;
        public final String runtimeOwner;
        public final String runtimeMethod;
        public final String runtimeDesc;
        public final MethodHook methodHook;
        public final String unresolvedReason;

        HookSpec(
            String id,
            String mojangOwner,
            String mojangMethod,
            String mojangDesc,
            boolean clientOnly,
            boolean optional,
            Point point,
            String runtimeOwner,
            String runtimeMethod,
            String runtimeDesc,
            MethodHook methodHook,
            String unresolvedReason
        ) {
            this.id = id;
            this.mojangOwner = mojangOwner;
            this.mojangMethod = mojangMethod;
            this.mojangDesc = mojangDesc;
            this.clientOnly = clientOnly;
            this.optional = optional;
            this.point = point;
            this.runtimeOwner = runtimeOwner;
            this.runtimeMethod = runtimeMethod;
            this.runtimeDesc = runtimeDesc;
            this.methodHook = methodHook;
            this.unresolvedReason = unresolvedReason;
        }

        /** Returns {@code true} when this hook resolved to a concrete {@link MethodHook}. */
        public boolean isResolved() {
            return methodHook != null;
        }

        @Override
        public String toString() {
            String mojang = mojangOwner + "." + mojangMethod + mojangDesc;
            if (methodHook != null) {
                return id + "[" + point + " " + mojang + " -> "
                    + runtimeOwner + "." + runtimeMethod + runtimeDesc + "]";
            }
            return id + "[UNRESOLVED " + mojang + ": " + unresolvedReason + "]";
        }
    }

    /** Internal blueprint for resolving one logical hook against a {@link SymbolTable}. */
    private static final class HookBlueprint {
        final String id;
        final String owner;
        final String method;
        final String desc;
        final boolean clientOnly;
        final boolean optional;
        final Point point;
        final String matchOwner;
        final String matchMethod;
        final String matchDesc;
        final boolean matchIsMinecraft;
        final boolean hasSipush;
        final int sipushVal;
        final boolean vetoReturnTrue;
        final String helperOwner;
        final String helperMethod;
        final String helperDesc;
        final Arg[] args;

        HookBlueprint(
            String id,
            String owner,
            String method,
            String desc,
            boolean clientOnly,
            boolean optional,
            Point point,
            String matchOwner,
            String matchMethod,
            String matchDesc,
            boolean matchIsMinecraft,
            boolean hasSipush,
            int sipushVal,
            boolean vetoReturnTrue,
            String helperOwner,
            String helperMethod,
            String helperDesc,
            Arg... args
        ) {
            this.id = id;
            this.owner = owner;
            this.method = method;
            this.desc = desc;
            this.clientOnly = clientOnly;
            this.optional = optional;
            this.point = point;
            this.matchOwner = matchOwner;
            this.matchMethod = matchMethod;
            this.matchDesc = matchDesc;
            this.matchIsMinecraft = matchIsMinecraft;
            this.hasSipush = hasSipush;
            this.sipushVal = sipushVal;
            this.vetoReturnTrue = vetoReturnTrue;
            this.helperOwner = helperOwner;
            this.helperMethod = helperMethod;
            this.helperDesc = helperDesc;
            this.args = args != null ? args.clone() : new Arg[0];
        }
    }

    private final SymbolTable symbols;
    private final boolean headless;
    private final boolean dedicatedServer;
    private final HostDiagRing diag;
    private final Map<String, String> resolvedClasses;
    private final Map<String, List<MethodHook>> hooksByRuntimeOwner;
    private final Map<String, List<InjectField>> fieldsByRuntimeOwner;
    private final List<HookSpec> allSpecs;
    private final List<HookSpec> requiredUnresolved;
    private final List<HookSpec> optionalUnresolved;
    private static final String MC_BLOCK_HARVEST_DESC =
        "(Lnet/minecraft/world/World;Lnet/minecraft/entity/player/EntityPlayer;IIII)V";

    private final List<HookSpec> auxHooks;
    private final int totalResolvedHooks;
    private final String harvestBlockOwner;
    private final String harvestBlockMethod;
    private final String harvestBlockDesc;

    private Mc17PatchPlan(
        SymbolTable symbols,
        boolean headless,
        boolean dedicatedServer,
        HostDiagRing diag,
        Map<String, String> resolvedClasses,
        Map<String, List<MethodHook>> hooksByRuntimeOwner,
        Map<String, List<InjectField>> fieldsByRuntimeOwner,
        List<HookSpec> allSpecs,
        List<HookSpec> requiredUnresolved,
        List<HookSpec> optionalUnresolved,
        List<HookSpec> auxHooks,
        int totalResolvedHooks,
        String harvestBlockOwner,
        String harvestBlockMethod,
        String harvestBlockDesc
    ) {
        this.symbols = symbols;
        this.headless = headless;
        this.dedicatedServer = dedicatedServer;
        this.diag = diag;
        this.resolvedClasses = resolvedClasses;
        this.hooksByRuntimeOwner = hooksByRuntimeOwner;
        this.fieldsByRuntimeOwner = fieldsByRuntimeOwner;
        this.allSpecs = allSpecs;
        this.requiredUnresolved = requiredUnresolved;
        this.optionalUnresolved = optionalUnresolved;
        this.auxHooks = auxHooks;
        this.totalResolvedHooks = totalResolvedHooks;
        this.harvestBlockOwner = harvestBlockOwner;
        this.harvestBlockMethod = harvestBlockMethod;
        this.harvestBlockDesc = harvestBlockDesc;
    }

    /**
     * Resolves the full Minecraft 1.7.10 hook plan against {@code symbols}.
     *
     * @param symbols verified {@code MVMAP} v1 table for Minecraft 1.7.10
     * @param headless {@code true} to include the pre-{@code Display.create} off-screen positioning hook
     * @param dedicatedServer {@code true} to omit client-only classes and hooks
     * @param diag optional diagnostic ring for reporting unresolved hooks (never silent)
     * @return immutable resolved {@link Mc17PatchPlan}
     * @throws IllegalArgumentException if {@code symbols} is null or targets a non-1.7.10 version
     */
    public static Mc17PatchPlan resolve(
        SymbolTable symbols,
        boolean headless,
        boolean dedicatedServer,
        HostDiagRing diag
    ) {
        Objects.requireNonNull(symbols, "symbols");
        if (!symbols.isIdentityMode() && symbols.mcCode() != HostAbi.MC_1_7_10) {
            throw new IllegalArgumentException(
                "Mc17PatchPlan requires MC 1.7.10 (" + HostAbi.MC_1_7_10
                    + ") SymbolTable, got mc_code=" + Integer.toUnsignedString(symbols.mcCode()));
        }

        Map<String, String> classMap = new LinkedHashMap<String, String>();
        for (int i = 0; i < TRACKED_CLASSES.length; i++) {
            String mojang = TRACKED_CLASSES[i];
            String runtime = symbols.findClass(mojang);
            if (runtime != null && !runtime.isEmpty()) {
                classMap.put(mojang, runtime);
            }
        }

        List<HookBlueprint> blueprints = buildBlueprints(headless);
        Map<String, List<MethodHook>> byOwner = new LinkedHashMap<String, List<MethodHook>>();
        List<HookSpec> specs = new ArrayList<HookSpec>(blueprints.size());
        List<HookSpec> reqMiss = new ArrayList<HookSpec>();
        List<HookSpec> optMiss = new ArrayList<HookSpec>();
        int resolvedCount = 0;

        for (int i = 0; i < blueprints.size(); i++) {
            HookBlueprint bp = blueprints.get(i);
            if (dedicatedServer && bp.clientOnly) {
                continue;
            }
            HookSpec spec = resolveBlueprint(symbols, bp);
            specs.add(spec);
            if (spec.isResolved()) {
                List<MethodHook> bucket = byOwner.get(spec.runtimeOwner);
                if (bucket == null) {
                    bucket = new ArrayList<MethodHook>(4);
                    byOwner.put(spec.runtimeOwner, bucket);
                }
                bucket.add(spec.methodHook);
                resolvedCount++;
            } else if (bp.optional) {
                optMiss.add(spec);
                if (diag != null) {
                    diag.info("MC17_HOOK_OPTIONAL_UNMAPPED", spec.toString());
                }
            } else {
                reqMiss.add(spec);
                if (diag != null) {
                    diag.warn("MC17_HOOK_UNRESOLVED", spec.toString());
                }
            }
        }

        List<HookBlueprint> auxBlueprints = buildAuxBlueprints();
        List<HookSpec> auxSpecs = new ArrayList<HookSpec>(auxBlueprints.size());
        for (int i = 0; i < auxBlueprints.size(); i++) {
            HookBlueprint bp = auxBlueprints.get(i);
            if (dedicatedServer && bp.clientOnly) {
                continue;
            }
            HookSpec spec = resolveBlueprint(symbols, bp);
            auxSpecs.add(spec);
            if (spec.isResolved()) {
                List<MethodHook> bucket = byOwner.get(spec.runtimeOwner);
                if (bucket == null) {
                    bucket = new ArrayList<MethodHook>(2);
                    byOwner.put(spec.runtimeOwner, bucket);
                }
                bucket.add(spec.methodHook);
                resolvedCount++;
            } else if (diag != null) {
                diag.info("MC17_HOOK_AUX_UNMAPPED", spec.toString());
            }
        }

        Map<String, List<MethodHook>> frozenHooks = new LinkedHashMap<String, List<MethodHook>>(byOwner.size() * 2);
        for (Map.Entry<String, List<MethodHook>> e : byOwner.entrySet()) {
            frozenHooks.put(e.getKey(), Collections.unmodifiableList(e.getValue()));
        }
        Map<String, List<InjectField>> frozenFields = Collections.emptyMap();

        // Resolve Block.harvestBlock separately so drop suppression is inserted after
        // EntityPlayer.addStat and EntityPlayer.addExhaustion rather than vetoing method entry.
        String harvestOwner = null;
        String harvestMethod = null;
        String harvestDesc = null;
        String rtBlock = symbols.findClass(MC_BLOCK);
        if (rtBlock != null && !rtBlock.isEmpty()) {
            SymbolTable.Entry he = symbols.findMethod(MC_BLOCK, "harvestBlock", MC_BLOCK_HARVEST_DESC);
            if (he != null && he.name() != null && !he.name().isEmpty()) {
                String hd = (he.desc() != null && !he.desc().isEmpty())
                    ? he.desc()
                    : resolveDescriptor(MC_BLOCK_HARVEST_DESC, symbols);
                if (hd != null && !hd.isEmpty()) {
                    harvestOwner = rtBlock;
                    harvestMethod = he.name();
                    harvestDesc = hd;
                }
            }
        }

        return new Mc17PatchPlan(
            symbols,
            headless,
            dedicatedServer,
            diag,
            Collections.unmodifiableMap(classMap),
            Collections.unmodifiableMap(frozenHooks),
            frozenFields,
            Collections.unmodifiableList(specs),
            Collections.unmodifiableList(reqMiss),
            Collections.unmodifiableList(optMiss),
            Collections.unmodifiableList(auxSpecs),
            resolvedCount,
            harvestOwner,
            harvestMethod,
            harvestDesc
        );
    }

    /** Convenience overload using a private {@link HostDiagRing} when no runtime ring is supplied. */
    public static Mc17PatchPlan resolve(SymbolTable symbols, boolean headless, boolean dedicatedServer) {
        return resolve(symbols, headless, dedicatedServer, null);
    }

    /** Remaps a Mojang JVM method or field descriptor using {@code symbols}. */
    public static String resolveDescriptor(String mojangDesc, SymbolTable symbols) {
        return HostCoreAgent.remapDescriptor(mojangDesc, symbols);
    }

    private static HookSpec resolveBlueprint(SymbolTable symbols, HookBlueprint bp) {
        String runtimeOwner = symbols.findClass(bp.owner);
        if (runtimeOwner == null || runtimeOwner.isEmpty()) {
            return unresolved(bp, "missing class mapping for " + bp.owner);
        }
        SymbolTable.Entry methodEntry = symbols.findMethod(bp.owner, bp.method, bp.desc);
        if (methodEntry == null || methodEntry.name() == null || methodEntry.name().isEmpty()) {
            return unresolved(bp, "missing method mapping for " + bp.owner + "." + bp.method + bp.desc);
        }
        String runtimeMethod = methodEntry.name();
        String runtimeDesc = (methodEntry.desc() != null && !methodEntry.desc().isEmpty())
            ? methodEntry.desc()
            : resolveDescriptor(bp.desc, symbols);

        String resolvedMatchOwner = bp.matchOwner;
        String resolvedMatchMethod = bp.matchMethod;
        String resolvedMatchDesc = bp.matchDesc;
        if (bp.matchOwner != null && bp.matchIsMinecraft) {
            resolvedMatchOwner = symbols.findClass(bp.matchOwner);
            if (resolvedMatchOwner == null || resolvedMatchOwner.isEmpty()) {
                return unresolved(bp, "missing invoke target class mapping for " + bp.matchOwner);
            }
            if (bp.matchDesc != null) {
                SymbolTable.Entry targetEntry =
                    symbols.findMethod(bp.matchOwner, bp.matchMethod, bp.matchDesc);
                if (targetEntry == null || targetEntry.name() == null || targetEntry.name().isEmpty()) {
                    return unresolved(
                        bp,
                        "missing invoke target method mapping for "
                            + bp.matchOwner + "." + bp.matchMethod + bp.matchDesc);
                }
                resolvedMatchMethod = targetEntry.name();
                resolvedMatchDesc = (targetEntry.desc() != null && !targetEntry.desc().isEmpty())
                    ? targetEntry.desc()
                    : resolveDescriptor(bp.matchDesc, symbols);
            } else {
                return unresolved(bp, "Minecraft invoke target requires descriptor: " + bp.matchMethod);
            }
        }

        MethodHook hook;
        switch (bp.point) {
            case HEAD:
                hook = MethodHook.head(
                    runtimeMethod, runtimeDesc,
                    bp.helperOwner, bp.helperMethod, bp.helperDesc,
                    bp.args);
                break;
            case HEAD_VETO:
                hook = MethodHook.headVeto(
                    runtimeMethod, runtimeDesc,
                    bp.helperOwner, bp.helperMethod, bp.helperDesc,
                    bp.vetoReturnTrue,
                    bp.args);
                break;
            case TAIL:
                hook = MethodHook.tail(
                    runtimeMethod, runtimeDesc,
                    bp.helperOwner, bp.helperMethod, bp.helperDesc,
                    bp.args);
                break;
            case BEFORE_INVOKE:
                if (bp.hasSipush) {
                    hook = MethodHook.beforeInvokeWithSipush(
                        runtimeMethod, runtimeDesc,
                        resolvedMatchOwner, resolvedMatchMethod, resolvedMatchDesc,
                        bp.sipushVal,
                        bp.helperOwner, bp.helperMethod, bp.helperDesc,
                        bp.args);
                } else {
                    hook = MethodHook.beforeInvoke(
                        runtimeMethod, runtimeDesc,
                        resolvedMatchOwner, resolvedMatchMethod, resolvedMatchDesc,
                        bp.helperOwner, bp.helperMethod, bp.helperDesc,
                        bp.args);
                }
                break;
            case AFTER_INVOKE:
                hook = MethodHook.afterInvoke(
                    runtimeMethod, runtimeDesc,
                    resolvedMatchOwner, resolvedMatchMethod, resolvedMatchDesc,
                    bp.helperOwner, bp.helperMethod, bp.helperDesc,
                    bp.args);
                break;
            default:
                return unresolved(bp, "unsupported hook point: " + bp.point);
        }

        return new HookSpec(
            bp.id,
            bp.owner,
            bp.method,
            bp.desc,
            bp.clientOnly,
            bp.optional,
            bp.point,
            runtimeOwner,
            runtimeMethod,
            runtimeDesc,
            hook,
            null
        );
    }

    private static HookSpec unresolved(HookBlueprint bp, String reason) {
        return new HookSpec(
            bp.id,
            bp.owner,
            bp.method,
            bp.desc,
            bp.clientOnly,
            bp.optional,
            bp.point,
            null,
            null,
            null,
            null,
            reason
        );
    }

    private static List<HookBlueprint> buildBlueprints(boolean headless) {
        List<HookBlueprint> list = new ArrayList<HookBlueprint>(32);

        // 1. Minecraft (client lifecycle, frame loop, FBO 0 HUD capture, tick, keyboard char, resize, shutdown).
        list.add(tail(
            "mc.startGame.init", MC_MINECRAFT, "startGame", "()V", true, false,
            "onInit", "(Ljava/lang/Object;I)V",
            Arg.ALOAD_0, Arg.intConst(HostAbi.MC_1_7_10)));
        if (headless) {
            list.add(beforeInvokeExternal(
                "mc.startGame.beforeDisplayCreate", MC_MINECRAFT, "startGame", "()V", true, false,
                LWJGL_DISPLAY, "create", null,
                "onBeforeDisplayCreate", "()V"));
        }
        list.add(head(
            "mc.runGameLoop.frameBegin", MC_MINECRAFT, "runGameLoop", "()V", true, false,
            "onFrameBegin", "(Ljava/lang/Object;)V",
            Arg.ALOAD_0));
        // Fire onHud on FBO 0 right before Display.update (func_147120_f) so fboEnable:true captures cleanly.
        list.add(beforeInvokeMc(
            "mc.runGameLoop.hudFbo0", MC_MINECRAFT, "runGameLoop", "()V", true, false,
            MC_MINECRAFT, "func_147120_f", "()V",
            "onHud", "(Ljava/lang/Object;FI)V",
            Arg.ALOAD_0, Arg.FCONST_0, Arg.intConst(HostAbi.MC_1_7_10)));
        list.add(tail(
            "mc.runGameLoop.frameEnd", MC_MINECRAFT, "runGameLoop", "()V", true, false,
            "onFrameEnd", "(Ljava/lang/Object;)V",
            Arg.ALOAD_0));
        // Observe each LWJGL 2 keyboard event inside runTick's Keyboard.next() loop for EV_CHAR without draining it.
        list.add(beforeInvokeExternal(
            "mc.runTick.keyboardChar", MC_MINECRAFT, "runTick", "()V", true, false,
            LWJGL_KEYBOARD, "getEventKey", "()I",
            "onHook", "(J)I",
            Arg.longConst(HostAbi.HOOK_INPUT)));
        list.add(tail(
            "mc.runTick.clientTick", MC_MINECRAFT, "runTick", "()V", true, false,
            "onTick", "(Ljava/lang/Object;I)V",
            Arg.ALOAD_0, Arg.intConst(HostAbi.MC_1_7_10)));
        list.add(tail(
            "mc.resize", MC_MINECRAFT, "resize", "(II)V", true, false,
            "onResize", "(Ljava/lang/Object;II)V",
            Arg.ALOAD_0, Arg.ILOAD_1, Arg.ILOAD_2));
        list.add(head(
            "mc.shutdown", MC_MINECRAFT, "shutdownMinecraftApplet", "()V", true, false,
            "onShutdown", "(Ljava/lang/Object;)V",
            Arg.ALOAD_0));

        // 2. EntityRenderer (screen overlay, worldPre, pre-hand worldPost, fog override).
        list.add(tail(
            "er.updateCameraAndRender.overlay", MC_ENTITY_RENDERER, "updateCameraAndRender", "(F)V", true, false,
            "onScreenOverlay", "(Ljava/lang/Object;Ljava/lang/Object;IIFI)V",
            Arg.ALOAD_0, Arg.ACONST_NULL, Arg.intConst(0), Arg.intConst(0),
            Arg.FLOAD_1, Arg.intConst(HostAbi.MC_1_7_10)));
        list.add(head(
            "er.renderWorld.worldPre", MC_ENTITY_RENDERER, "renderWorld", "(FJ)V", true, false,
            "onWorldPre", "(Ljava/lang/Object;F)V",
            Arg.ALOAD_0, Arg.FLOAD_1));
        list.add(beforeInvokeSipush(
            "er.renderWorld.worldPost", MC_ENTITY_RENDERER, "renderWorld", "(FJ)V", true, false,
            LWJGL_GL11, "glClear", "(I)V", GL_DEPTH_BUFFER_BIT,
            "onWorldPost", "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)V",
            Arg.ALOAD_0, Arg.ACONST_NULL, Arg.ACONST_NULL, Arg.intConst(HostAbi.MC_1_7_10)));
        list.add(tail(
            "er.updateFogColor", MC_ENTITY_RENDERER, "updateFogColor", "(F)V", true, false,
            "onFogColor", "(Ljava/lang/Object;)V",
            Arg.ALOAD_0));

        // 3. GuiIngame (HUD cache pre-pass; intentionally distinct from onHud so FBO 0 HUD never double-fires).
        list.add(head(
            "gui.renderGameOverlay.hudCache", MC_GUI_INGAME, "renderGameOverlay", "(FZII)V", true, false,
            "onHook", "(J)I",
            Arg.longConst(HostAbi.HOOK_HUD_CACHE)));

        // 4. Block & Item static registration boundaries.
        list.add(tail(
            "block.registerBlocks", MC_BLOCK, "registerBlocks", "()V", false, false,
            "onRegisterBlocks", "()V"));
        list.add(tail(
            "item.registerItems", MC_ITEM, "registerItems", "()V", false, false,
            "onRegisterItems", "()V"));

        // 5. SimpleReloadableResourceManager resource reload (injects virtual pack before DefaultResourcePack).
        // 1.7.10 has no ModelManager or BakedQuad, so reloadResources is the canonical reload entry point
        // mapped in builtin.blood (TextureMap.loadTextureAtlas is not mapped in builtin.blood; only the
        // TextureMap class and atlas location fields are mapped). MinecraftAdapter17.onReloadResources opens
        // beginResourceReload() at HEAD and currently closes endResourceReload() in its own finally block
        // (plus via a registered IResourceManagerReloadListener); a future reload-scoped 1.7.10 hook needing
        // the window open across listener execution should pair a TAIL hook with MinecraftAdapter17.
        list.add(head(
            "res.reloadResources", MC_SIMPLE_RELOADABLE_RESOURCE_MANAGER, "reloadResources",
            "(Ljava/util/List;)V", true, false,
            "onReloadResources", "(Ljava/lang/Object;Ljava/lang/Object;)V",
            Arg.ALOAD_0, Arg.ALOAD_1));

        // 6. Chunk load / unload.
        list.add(tail(
            "chunk.onChunkLoad", MC_CHUNK, "onChunkLoad", "()V", false, false,
            "onChunkLoad", "(Ljava/lang/Object;)V",
            Arg.ALOAD_0));
        list.add(head(
            "chunk.onChunkUnload", MC_CHUNK, "onChunkUnload", "()V", false, false,
            "onChunkUnload", "(Ljava/lang/Object;)V",
            Arg.ALOAD_0));

        // 7. MinecraftServer tick, world load, world save.
        list.add(tail(
            "server.tick", MC_MINECRAFT_SERVER, "tick", "()V", false, false,
            "onServerTick", "(Ljava/lang/Object;)V",
            Arg.ALOAD_0));
        list.add(head(
            "server.loadAllWorlds.beforeChunks", MC_MINECRAFT_SERVER, "loadAllWorlds",
            "(Ljava/lang/String;Ljava/lang/String;JLnet/minecraft/world/WorldType;Ljava/lang/String;)V",
            false, false,
            "onWorldBeforeChunksLoad", "(Ljava/lang/Object;Ljava/lang/String;)V",
            Arg.ALOAD_0, Arg.ALOAD_1));
        list.add(tail(
            "server.loadAllWorlds", MC_MINECRAFT_SERVER, "loadAllWorlds",
            "(Ljava/lang/String;Ljava/lang/String;JLnet/minecraft/world/WorldType;Ljava/lang/String;)V",
            false, false,
            "onWorldEvent", "(ILjava/lang/Object;I)V",
            Arg.intConst(WORLD_EVENT_LOAD_BIT), Arg.ALOAD_0, Arg.intConst(HostAbi.MC_1_7_10)));
        list.add(head(
            "integratedServer.loadAllWorlds.beforeChunks", MC_INTEGRATED_SERVER, "loadAllWorlds",
            "(Ljava/lang/String;Ljava/lang/String;JLnet/minecraft/world/WorldType;Ljava/lang/String;)V",
            true, false,
            "onWorldBeforeChunksLoad", "(Ljava/lang/Object;Ljava/lang/String;)V",
            Arg.ALOAD_0, Arg.ALOAD_1));
        list.add(tail(
            "integratedServer.loadAllWorlds", MC_INTEGRATED_SERVER, "loadAllWorlds",
            "(Ljava/lang/String;Ljava/lang/String;JLnet/minecraft/world/WorldType;Ljava/lang/String;)V",
            true, false,
            "onWorldEvent", "(ILjava/lang/Object;I)V",
            Arg.intConst(WORLD_EVENT_LOAD_BIT), Arg.ALOAD_0, Arg.intConst(HostAbi.MC_1_7_10)));
        list.add(head(
            "server.saveAllChunks", MC_MINECRAFT_SERVER, "saveAllChunks", "(Z)V", false, false,
            "onWorldEvent", "(ILjava/lang/Object;I)V",
            Arg.intConst(WORLD_EVENT_SAVE_BIT), Arg.ALOAD_0, Arg.intConst(HostAbi.MC_1_7_10)));

        // 8. ServerConfigurationManager player join / leave.
        list.add(tail(
            "scm.playerJoin", MC_SERVER_CONFIG_MANAGER, "initializeConnectionToPlayer",
            "(Lnet/minecraft/network/NetworkManager;Lnet/minecraft/entity/player/EntityPlayerMP;)V",
            false, false,
            "onPlayerJoin", "(Ljava/lang/Object;)V",
            Arg.ALOAD_2));
        list.add(head(
            "scm.playerLeave", MC_SERVER_CONFIG_MANAGER, "playerLoggedOut",
            "(Lnet/minecraft/entity/player/EntityPlayerMP;)V",
            false, false,
            "onPlayerLeave", "(Ljava/lang/Object;)V",
            Arg.ALOAD_1));

        // 9. ItemInWorldManager block interact (head veto returning true when cancelled).
        list.add(headVeto(
            "iiwm.activateBlockOrUseItem", MC_ITEM_IN_WORLD_MANAGER, "activateBlockOrUseItem",
            "(Lnet/minecraft/entity/player/EntityPlayer;Lnet/minecraft/world/World;"
                + "Lnet/minecraft/item/ItemStack;IIIIFFF)Z",
            false, false, true,
            "onBlockInteract", "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;IIII)Z",
            Arg.ALOAD_1, Arg.ALOAD_2, Arg.ALOAD_3,
            Arg.iload(4), Arg.iload(5), Arg.iload(6), Arg.iload(7)));

        // 9b. ItemInWorldManager tryHarvestBlock (head veto returning false on cancel + tail scope exit).
        // Block.harvestBlock drop suppression is patched after addExhaustion in patchClassWithExtra so
        // mining credit and exhaustion still run when OUT_SUPPRESS_VANILLA_DROPS is set.
        list.add(headVeto(
            "iiwm.tryHarvestBlock.head", MC_ITEM_IN_WORLD_MANAGER, "tryHarvestBlock", "(III)Z",
            false, false, false,
            "onTryHarvestBlock17Head", "(Ljava/lang/Object;III)Z",
            Arg.ALOAD_0, Arg.ILOAD_1, Arg.ILOAD_2, Arg.ILOAD_3));
        list.add(tail(
            "iiwm.tryHarvestBlock.tail", MC_ITEM_IN_WORLD_MANAGER, "tryHarvestBlock", "(III)Z",
            false, false,
            "onTryHarvestBlock17Tail", "()V"));

        // 10. CommandHandler executeCommand (head veto returning 1 when handled to suppress
        // CommandNotFoundException).
        list.add(headVeto(
            "cmd.executeCommand", MC_COMMAND_HANDLER, "executeCommand",
            "(Lnet/minecraft/command/ICommandSender;Ljava/lang/String;)I",
            false, false, true,
            "onCommandExecVeto", "(Ljava/lang/Object;Ljava/lang/String;)Z",
            Arg.ALOAD_1, Arg.ALOAD_2));

        // 10b. EntityLivingBase attackEntityFrom (head veto returning false when cancelled).
        // Kept outside TRACKED_CLASSES so resolvedClasses().size() stays 16 (matching MC_INTEGRATED_SERVER).
        list.add(headVeto(
            "entity.living.attackEntityFrom", MC_ENTITY_LIVING_BASE, "attackEntityFrom",
            "(Lnet/minecraft/util/DamageSource;F)Z",
            false, false, false,
            "onCombatDamage", "(Ljava/lang/Object;Ljava/lang/Object;F)Z",
            Arg.ALOAD_0, Arg.ALOAD_1, Arg.FLOAD_2));

        // 11. Optional overlay hooks (activated when an extended 1.7.10 MVMAP supplies these methods).
        list.add(head(
            "guiScreen.handleKeyboardInput", MC_GUI_SCREEN, "handleKeyboardInput", "()V", true, true,
            "onHook", "(J)I",
            Arg.longConst(HostAbi.HOOK_INPUT)));
        list.add(head(
            "rg.sortAndRender", MC_RENDER_GLOBAL, "sortAndRender",
            "(Lnet/minecraft/entity/EntityLivingBase;ID)I", true, true,
            "onHook", "(J)I",
            Arg.longConst(HostAbi.HOOK_TERRAIN_DRAW)));
        list.add(head(
            "rg.updateRenderers", MC_RENDER_GLOBAL, "updateRenderers",
            "(Lnet/minecraft/entity/EntityLivingBase;Z)Z", true, true,
            "onHook", "(J)I",
            Arg.longConst(HostAbi.HOOK_TERRAIN_REBUILD)));
        list.add(head(
            "cps.populate", MC_CHUNK_PROVIDER_SERVER, "populate",
            "(Lnet/minecraft/world/chunk/IChunkProvider;II)V", false, true,
            "onHook", "(J)I",
            Arg.longConst(HostAbi.HOOK_CHUNK_DECORATE)));
        list.add(head(
            "net.processVanilla250Packet", MC_NET_HANDLER_PLAY_SERVER, "processVanilla250Packet",
            "(Lnet/minecraft/network/play/client/C17PacketCustomPayload;)V", false, true,
            "onCustomPayloadC2sWithHandler", "(Ljava/lang/Object;Ljava/lang/Object;)V",
            Arg.ALOAD_0, Arg.ALOAD_1));

        // 12. Optional G-buffer stage hooks (single volatile null check when shaders are off).
        list.add(head(
            "rg.sortAndRender.gbufferHead", MC_RENDER_GLOBAL, "sortAndRender",
            "(Lnet/minecraft/entity/EntityLivingBase;ID)I", true, true,
            "onGbufferTerrainPass", "(IZ)V",
            Arg.ILOAD_2, Arg.intConst(1)));
        list.add(tail(
            "rg.sortAndRender.gbufferTail", MC_RENDER_GLOBAL, "sortAndRender",
            "(Lnet/minecraft/entity/EntityLivingBase;ID)I", true, true,
            "onGbufferTerrainPass", "(IZ)V",
            Arg.ILOAD_2, Arg.intConst(0)));
        list.add(head(
            "rg.renderSky.gbufferHead", MC_RENDER_GLOBAL, "renderSky",
            "(F)V", true, true,
            "onGbufferPhase", "(IZ)V",
            Arg.intConst(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC), Arg.intConst(1)));
        list.add(tail(
            "rg.renderSky.gbufferTail", MC_RENDER_GLOBAL, "renderSky",
            "(F)V", true, true,
            "onGbufferPhase", "(IZ)V",
            Arg.intConst(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC), Arg.intConst(0)));
        // Optional vanilla cloud veto ordered strictly before rg.renderClouds.gbufferHead so
        // skipped clouds never enter STAGE_GBUFFERS_CLOUDS (preserving TRACKED_CLASSES == 16).
        list.add(headVeto(
            "rg.renderClouds.skipVanilla", MC_RENDER_GLOBAL, "renderClouds",
            "(F)V", true, true, false,
            "shouldSkipVanillaClouds", "()Z"));
        list.add(head(
            "rg.renderClouds.gbufferHead", MC_RENDER_GLOBAL, "renderClouds",
            "(F)V", true, true,
            "onGbufferPhase", "(IZ)V",
            Arg.intConst(ShaderGbufferBridge.STAGE_GBUFFERS_CLOUDS), Arg.intConst(1)));
        list.add(tail(
            "rg.renderClouds.gbufferTail", MC_RENDER_GLOBAL, "renderClouds",
            "(F)V", true, true,
            "onGbufferPhase", "(IZ)V",
            Arg.intConst(ShaderGbufferBridge.STAGE_GBUFFERS_CLOUDS), Arg.intConst(0)));

        // 13. Optional tooltip width clamp hooks on GuiScreen.drawHoveringText(Ljava/util/List;II)V
        // (preserving TRACKED_CLASSES == 16).
        list.add(head(
            "guiScreen.drawHoveringText.tooltipHead", MC_GUI_SCREEN, "drawHoveringText",
            "(Ljava/util/List;II)V", true, true,
            "onTooltip17Head", "(Ljava/lang/Object;)V",
            Arg.ALOAD_0));
        list.add(tail(
            "guiScreen.drawHoveringText.tooltipTail", MC_GUI_SCREEN, "drawHoveringText",
            "(Ljava/util/List;II)V", true, true,
            "onTooltip17Tail", "(Ljava/lang/Object;)V",
            Arg.ALOAD_0));

        return list;
    }

    private static List<HookBlueprint> buildAuxBlueprints() {
        List<HookBlueprint> list = new ArrayList<HookBlueprint>(1);
        // Client S3FPacketCustomPayload reception. Kept in auxHooks() (outside allSpecs(),
        // optionalUnresolved(), and TRACKED_CLASSES) because NetHandlerPlayClient is not yet
        // present in builtin 1.7.10 mappings; activates automatically when supplied in MVMAP.
        list.add(head(
            "net.handleCustomPayload", MC_NET_HANDLER_PLAY_CLIENT, "handleCustomPayload",
            "(Lnet/minecraft/network/play/server/S3FPacketCustomPayload;)V", true, true,
            "onCustomPayloadS2c17", "(Ljava/lang/Object;Ljava/lang/Object;)V",
            Arg.ALOAD_0, Arg.ALOAD_1));
        return list;
    }

    private static HookBlueprint head(
        String id, String owner, String method, String desc, boolean clientOnly, boolean optional,
        String helperMethod, String helperDesc, Arg... args
    ) {
        return new HookBlueprint(
            id, owner, method, desc, clientOnly, optional, Point.HEAD,
            null, null, null, false, false, 0, false,
            BRIDGE_CLASS, helperMethod, helperDesc, args);
    }

    private static HookBlueprint headVeto(
        String id, String owner, String method, String desc, boolean clientOnly, boolean optional,
        boolean returnTrueOnVeto, String helperMethod, String helperDesc, Arg... args
    ) {
        return new HookBlueprint(
            id, owner, method, desc, clientOnly, optional, Point.HEAD_VETO,
            null, null, null, false, false, 0, returnTrueOnVeto,
            BRIDGE_CLASS, helperMethod, helperDesc, args);
    }

    private static HookBlueprint tail(
        String id, String owner, String method, String desc, boolean clientOnly, boolean optional,
        String helperMethod, String helperDesc, Arg... args
    ) {
        return new HookBlueprint(
            id, owner, method, desc, clientOnly, optional, Point.TAIL,
            null, null, null, false, false, 0, false,
            BRIDGE_CLASS, helperMethod, helperDesc, args);
    }

    private static HookBlueprint beforeInvokeExternal(
        String id, String owner, String method, String desc, boolean clientOnly, boolean optional,
        String matchOwner, String matchMethod, String matchDesc,
        String helperMethod, String helperDesc, Arg... args
    ) {
        return new HookBlueprint(
            id, owner, method, desc, clientOnly, optional, Point.BEFORE_INVOKE,
            matchOwner, matchMethod, matchDesc, false, false, 0, false,
            BRIDGE_CLASS, helperMethod, helperDesc, args);
    }

    private static HookBlueprint beforeInvokeMc(
        String id, String owner, String method, String desc, boolean clientOnly, boolean optional,
        String matchOwner, String matchMethod, String matchDesc,
        String helperMethod, String helperDesc, Arg... args
    ) {
        return new HookBlueprint(
            id, owner, method, desc, clientOnly, optional, Point.BEFORE_INVOKE,
            matchOwner, matchMethod, matchDesc, true, false, 0, false,
            BRIDGE_CLASS, helperMethod, helperDesc, args);
    }

    private static HookBlueprint beforeInvokeSipush(
        String id, String owner, String method, String desc, boolean clientOnly, boolean optional,
        String matchOwner, String matchMethod, String matchDesc, int sipushVal,
        String helperMethod, String helperDesc, Arg... args
    ) {
        return new HookBlueprint(
            id, owner, method, desc, clientOnly, optional, Point.BEFORE_INVOKE,
            matchOwner, matchMethod, matchDesc, false, true, sipushVal, false,
            BRIDGE_CLASS, helperMethod, helperDesc, args);
    }

    /** Returns the backing {@link SymbolTable}. */
    public SymbolTable symbols() {
        return symbols;
    }

    /** Returns {@code true} if the headless pre-{@code Display.create} hook is enabled. */
    public boolean isHeadless() {
        return headless;
    }

    /** Returns {@code true} if client-only hooks were excluded. */
    public boolean isDedicatedServer() {
        return dedicatedServer;
    }

    /** Returns the runtime internal class name for a Mojang internal name, or {@code null} if unmapped. */
    public String resolvedClass(String mojangInternalName) {
        if (mojangInternalName == null) {
            return null;
        }
        String cached = resolvedClasses.get(mojangInternalName);
        if (cached != null) {
            return cached;
        }
        return symbols.findClass(mojangInternalName);
    }

    /** Returns an unmodifiable map from tracked Mojang internal class names to resolved runtime names. */
    public Map<String, String> resolvedClasses() {
        return resolvedClasses;
    }

    /** Returns the set of distinct runtime internal class names that have at least one active hook. */
    public Set<String> targetRuntimeClasses() {
        Set<String> set = new LinkedHashSet<String>(hooksByRuntimeOwner.keySet());
        set.addAll(fieldsByRuntimeOwner.keySet());
        if (harvestBlockOwner != null) {
            set.add(harvestBlockOwner);
        }
        return Collections.unmodifiableSet(set);
    }

    /** Returns {@code true} when {@code runtimeInternalName} has at least one active hook or injected field. */
    public boolean targetsClass(String runtimeInternalName) {
        if (runtimeInternalName == null) {
            return false;
        }
        if (runtimeInternalName.equals(harvestBlockOwner)) {
            return true;
        }
        List<MethodHook> h = hooksByRuntimeOwner.get(runtimeInternalName);
        if (h != null && !h.isEmpty()) {
            return true;
        }
        List<InjectField> f = fieldsByRuntimeOwner.get(runtimeInternalName);
        return f != null && !f.isEmpty();
    }

    /** Returns the resolved {@link MethodHook} list for {@code runtimeInternalName}, or an empty list. */
    public List<MethodHook> hooksFor(String runtimeInternalName) {
        List<MethodHook> list = hooksByRuntimeOwner.get(runtimeInternalName);
        return list != null ? list : Collections.<MethodHook>emptyList();
    }

    /** Returns the resolved {@link InjectField} list for {@code runtimeInternalName}, or an empty list. */
    public List<InjectField> fieldsFor(String runtimeInternalName) {
        List<InjectField> list = fieldsByRuntimeOwner.get(runtimeInternalName);
        return list != null ? list : Collections.<InjectField>emptyList();
    }

    /** Returns all evaluated {@link HookSpec} entries (excluding client-only entries in dedicated-server mode). */
    public List<HookSpec> allSpecs() {
        return allSpecs;
    }

    /** Returns all unresolved required hooks. Empty when {@link #isComplete()} is {@code true}. */
    public List<HookSpec> requiredUnresolved() {
        return requiredUnresolved;
    }

    /** Returns all unresolved optional hooks (informative only). */
    public List<HookSpec> optionalUnresolved() {
        return optionalUnresolved;
    }

    /**
     * Returns evaluated auxiliary {@link HookSpec} entries kept outside {@link #allSpecs()} and
     * {@link #optionalUnresolved()} (excluding client-only entries in dedicated-server mode).
     * Resolved auxiliary hooks are also installed into {@link #hooksFor(String)} and
     * {@link #targetRuntimeClasses()}.
     */
    public List<HookSpec> auxHooks() {
        return auxHooks;
    }

    /** Returns {@code true} when every required hook for this mode resolved cleanly. */
    public boolean isComplete() {
        return requiredUnresolved.isEmpty();
    }

    /** Throws {@link IllegalStateException} listing every missing required hook if {@link #isComplete()} is false. */
    public void assertRequiredResolved() {
        if (requiredUnresolved.isEmpty()) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Mc17PatchPlan has ").append(requiredUnresolved.size())
            .append(" unresolved required hook(s):");
        for (int i = 0; i < requiredUnresolved.size(); i++) {
            sb.append("\n  - ").append(requiredUnresolved.get(i));
        }
        throw new IllegalStateException(sb.toString());
    }

    /** Returns the total number of resolved {@link MethodHook} descriptors across all target classes. */
    public int totalResolvedHooks() {
        return totalResolvedHooks;
    }

    /**
     * Patches {@code classBytes} for {@code runtimeInternalName} using {@link ClassFilePatcherV2}.
     * Returns {@code null} when the class is not targeted or no hook matched its bytecode.
     */
    public byte[] patchClass(String runtimeInternalName, byte[] classBytes) {
        return patchClassWithExtra(runtimeInternalName, classBytes, null, null);
    }

    /**
     * Patches {@code classBytes} for {@code runtimeInternalName} with this plan's hooks plus any
     * caller-supplied additional hooks or synthetic fields (for example merged {@code MCPT1} patches).
     */
    public byte[] patchClassWithExtra(
        String runtimeInternalName,
        byte[] classBytes,
        List<MethodHook> extraHooks,
        List<InjectField> extraFields
    ) {
        if (runtimeInternalName == null || classBytes == null || classBytes.length == 0) {
            return null;
        }
        List<MethodHook> baseHooks = hooksFor(runtimeInternalName);
        List<InjectField> baseFields = fieldsFor(runtimeInternalName);
        List<MethodHook> hooks;
        if (extraHooks == null || extraHooks.isEmpty()) {
            hooks = baseHooks;
        } else {
            hooks = new ArrayList<MethodHook>(baseHooks.size() + extraHooks.size());
            hooks.addAll(baseHooks);
            hooks.addAll(extraHooks);
        }
        List<InjectField> fields;
        if (extraFields == null || extraFields.isEmpty()) {
            fields = baseFields;
        } else {
            fields = new ArrayList<InjectField>(baseFields.size() + extraFields.size());
            fields.addAll(baseFields);
            fields.addAll(extraFields);
        }
        boolean patchHarvest = runtimeInternalName.equals(harvestBlockOwner)
            && harvestBlockMethod != null && harvestBlockDesc != null;
        if (hooks.isEmpty() && fields.isEmpty() && !patchHarvest) {
            return null;
        }
        // Mc17PatchPlan declares no <init> hooks and no local StackMapTable shifter; ClassFilePatcherV2
        // handles framed and frameless major == 50 bytecode and remaps ITEM_Uninitialized (tag 8) offsets
        // with strict < 65535 bounds checks. Block.harvestBlock drop suppression delegates to
        // Mc21PatchPlan.patchHarvestBlockDropGuard17 (post-addExhaustion guard).
        byte[] cur = classBytes;
        boolean changed = false;
        if (!hooks.isEmpty() || !fields.isEmpty()) {
            byte[] patched = ClassFilePatcherV2.patch(cur, hooks, fields);
            if (patched != null) {
                cur = patched;
                changed = true;
            }
        }
        if (patchHarvest) {
            byte[] guarded = Mc21PatchPlan.patchHarvestBlockDropGuard17(cur, harvestBlockMethod, harvestBlockDesc);
            if (guarded != null) {
                cur = guarded;
                changed = true;
            }
        }
        return changed ? cur : null;
    }

    /**
     * Creates a pure Java 8 {@link ClassFileTransformer} applying this plan via
     * {@link ClassFilePatcherV2}, optionally backed by a {@link TransformCache}.
     */
    public PlanTransformer createTransformer(TransformCache cache) {
        return new PlanTransformer(this, cache, diag);
    }

    /** {@link ClassFileTransformer} backed by a resolved {@link Mc17PatchPlan}. */
    public static final class PlanTransformer implements ClassFileTransformer {
        private final Mc17PatchPlan plan;
        private final TransformCache cache;
        private final HostDiagRing diag;
        private final AtomicLong transformedCount = new AtomicLong();
        private final AtomicLong skippedCount = new AtomicLong();
        private final AtomicLong errorCount = new AtomicLong();

        PlanTransformer(Mc17PatchPlan plan, TransformCache cache, HostDiagRing diag) {
            this.plan = plan;
            this.cache = cache;
            this.diag = diag;
        }

        /** Returns the number of classes transformed (including cache hits). */
        public long transformedCount() {
            return transformedCount.get();
        }

        /** Returns the number of targeted classes where patching produced no change. */
        public long skippedCount() {
            return skippedCount.get();
        }

        /** Returns the number of non-fatal transform failures recorded to {@link HostDiagRing}. */
        public long errorCount() {
            return errorCount.get();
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
            if (!plan.targetsClass(className)) {
                return null;
            }
            String cacheKey = HostCoreRuntime.cacheKey(
                HostCoreRuntime.CACHE_STAGE_MC17,
                plan.isHeadless(),
                plan.isDedicatedServer(),
                className
            );
            try {
                if (cache != null) {
                    byte[] cached = cache.get(cacheKey, classfileBuffer);
                    if (cached != null) {
                        transformedCount.incrementAndGet();
                        return cached;
                    }
                }
                byte[] patched = plan.patchClass(className, classfileBuffer);
                if (patched == null) {
                    skippedCount.incrementAndGet();
                    return null;
                }
                if (cache != null) {
                    cache.put(cacheKey, classfileBuffer, patched);
                }
                transformedCount.incrementAndGet();
                return patched;
            } catch (Throwable t) {
                errorCount.incrementAndGet();
                if (diag != null) {
                    diag.error("MC17_TRANSFORM_ERROR", "Failed transforming " + className + ": " + t);
                }
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                return null;
            }
        }
    }
}
