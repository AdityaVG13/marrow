package com.marrow.host;

import java.io.*;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.*;
import java.lang.instrument.*;
import java.nio.file.*;
import java.security.ProtectionDomain;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.jar.JarFile;
import static com.marrow.host.HostAbi.*;
import static java.lang.constant.ConstantDescs.*;

// Kept free of static references to com.marrow.bridge.* so premain appends marrow-bridge.jar before linking.
public final class MarrowAgent {
    private MarrowAgent() {}

    public static void premain(String args, Instrumentation inst) {
        try {
            Path gameDir = Path.of(System.getProperty("marrow.gamedir", System.getProperty("user.dir", ".")));
            Path agentJar = locateAgentJar();
            Path bridgeJar = resolveBridgeJar(agentJar, gameDir);
            if (bridgeJar == null) { System.err.println("[Marrow] marrow-bridge.jar missing; agent disabled"); return; }
            inst.appendToBootstrapClassLoaderSearch(new JarFile(bridgeJar.toFile()));
            Class.forName("com.marrow.host.MarrowAgent$Boot")
                .getMethod("install", Instrumentation.class, Path.class, Path.class)
                .invoke(null, inst, agentJar != null && agentJar.getParent() != null ? agentJar.getParent() : gameDir, gameDir);
        } catch (Throwable t) {
            System.err.println("[Marrow] premain failed: " + t);
        }
    }

    public static void agentmain(String args, Instrumentation inst) { premain(args, inst); }

    private static Path locateAgentJar() {
        try { var s = MarrowAgent.class.getProtectionDomain().getCodeSource(); return s != null ? Path.of(s.getLocation().toURI()) : null; }
        catch (Throwable ignored) { return null; }
    }

    private static Path resolveBridgeJar(Path agentJar, Path gameDir) throws IOException {
        if (agentJar != null && agentJar.getParent() != null) {
            Path sibling = agentJar.getParent().resolve("marrow-bridge.jar");
            if (Files.isRegularFile(sibling)) return sibling;
        }
        try (InputStream in = MarrowAgent.class.getResourceAsStream("/META-INF/marrow-bridge.jar")) {
            if (in == null) return null;
            Path dst = gameDir.resolve(".marrow").resolve("marrow-bridge.jar");
            Files.createDirectories(dst.getParent());
            Files.write(dst, in.readAllBytes());
            return dst;
        }
    }

    public static final class Boot {
        public static void install(Instrumentation inst, Path agentDir, Path gameDir) {
            boolean headless = Boolean.getBoolean("marrow.headless"), agent = Boolean.getBoolean("marrow.agent");
            NativeRuntime rt = new NativeRuntime(agentDir, gameDir, System.getProperty("marrow.dll"), System.getProperty("marrow.clot"), headless, agent);
            if (rt.isBound()) com.marrow.bridge.MarrowBridge.dispatcher = new AdapterRegistry(rt);
            if (rt.isBound() || headless) inst.addTransformer(new Transformer(inst, rt, gameDir.resolve(".marrow").resolve("class-cache"), headless), false);
        }
    }

    public static final class Transformer implements ClassFileTransformer {
        private static final ClassDesc CD_BRIDGE = ClassDesc.of("com.marrow.bridge.MarrowBridge");
        private static final ClassDesc CD_GLFW = ClassDesc.of("org.lwjgl.glfw.GLFW");
        private static final MethodTypeDesc MTD_I = MethodTypeDesc.of(CD_void, CD_int), MTD_VI = MethodTypeDesc.of(CD_int);
        private static final MethodTypeDesc MTD_O = MethodTypeDesc.of(CD_void, CD_Object), MTD_OI_R = MethodTypeDesc.of(CD_int, CD_Object), MTD_OI = MethodTypeDesc.of(CD_void, CD_Object, CD_int);
        private static final MethodTypeDesc MTD_IOI = MethodTypeDesc.of(CD_void, CD_int, CD_Object, CD_int);
        private static final MethodTypeDesc MTD_IOOI = MethodTypeDesc.of(CD_void, CD_int, CD_Object, CD_Object, CD_int);
        private static final MethodTypeDesc MTD_OII = MethodTypeDesc.of(CD_void, CD_Object, CD_int, CD_int);
        private static final MethodTypeDesc MTD_OSI = MethodTypeDesc.of(CD_void, CD_Object, CD_String, CD_int);
        private static final MethodTypeDesc MTD_WORLD = MethodTypeDesc.of(CD_void, CD_Object, CD_Object, CD_Object, CD_int);
        private static final MethodTypeDesc MTD_HUD = MethodTypeDesc.of(CD_void, CD_Object, CD_float, CD_int);
        private static final MethodTypeDesc MTD_SCR = MethodTypeDesc.of(CD_void, CD_Object, CD_Object, CD_int, CD_int, CD_float, CD_int);
        private static final MethodTypeDesc MTD_BLOCK = MethodTypeDesc.of(CD_int, CD_int, CD_Object, CD_Object, CD_Object, CD_Object, CD_int);
        private static final MethodTypeDesc MTD_IRES = MethodTypeDesc.of(CD_Object, CD_int, CD_int);
        private static final MethodTypeDesc MTD_WRAP = MethodTypeDesc.of(CD_Object.arrayType(), CD_Object.arrayType(), CD_int);
        private static final MethodTypeDesc MTD_II = MethodTypeDesc.of(CD_void, CD_int, CD_int);
        private static final MethodTypeDesc MTD_FOG = MethodTypeDesc.of(CD_float, CD_float, CD_int, CD_int);
        private static final MethodTypeDesc MTD_FFFF = MethodTypeDesc.of(CD_void, CD_float, CD_float, CD_float, CD_float);

        private final Instrumentation inst; private final NativeRuntime rt; private final Path cacheDir; private final boolean headless;
        private final Set<Module> opened = ConcurrentHashMap.newKeySet();
        public final AtomicInteger transformCount = new AtomicInteger();

        public Transformer(Instrumentation inst, NativeRuntime rt, Path cacheDir, boolean headless) {
            this.inst = inst; this.rt = rt; this.cacheDir = cacheDir; this.headless = headless;
        }

        @Override
        public byte[] transform(Module module, ClassLoader loader, String name, Class<?> redefining, ProtectionDomain pd, byte[] orig) {
            if (name == null || orig == null || name.startsWith("java/") || name.startsWith("jdk/")
                    || name.startsWith("sun/") || name.startsWith("com/marrow/")) return null;
            boolean target = isTarget(name), hasClot = rt != null && rt.hasClot();
            if (!target && !hasClot) return null;
            long hash = xxh64(name);
            if (hasClot) {
                byte[] patch = rt.queryBytes(QUERY_CLASS_PATCH, hash);
                if (patch != null && patch.length > 0) { openModule(module); return patch; }
            }
            if (!target) return null;
            long ch = (headless && ("com/mojang/blaze3d/platform/Window".equals(name) || "fam".equals(name))) ? (hash ^ 0x484541444C455353L) : hash;
            Path cf = cacheDir != null ? cacheDir.resolve(String.format("%016x_%d.class", ch, orig.length)) : null;
            if (cf != null && Files.isRegularFile(cf)) {
                try { openModule(module); return Files.readAllBytes(cf); } catch (IOException ignored) {}
            }
            try {
                byte[] out = applyTransform(name, orig, loader);
                if (out == null) return null;
                openModule(module);
                transformCount.incrementAndGet();
                if (cf != null) try { Files.createDirectories(cacheDir); Files.write(cf, out); } catch (IOException ignored) {}
                return out;
            } catch (Throwable t) {
                System.err.println("[Marrow] transform failed for " + name + ": " + t);
                return null;
            }
        }

        private void openModule(Module m) {
            if (inst != null && m != null && m.isNamed() && opened.add(m)) {
                try { inst.redefineModule(m, Set.of(com.marrow.bridge.MarrowBridge.class.getModule()), Map.of(), Map.of(), Set.of(), Map.of()); }
                catch (Throwable ignored) {}
            }
        }

        // Unmodified vanilla Minecraft only: 26.1.2 (Mojang-mapped), 1.21.1 (obfuscated), and dedicated server.
        private boolean isTarget(String n) {
            return switch (n) {
                case "net/minecraft/client/Minecraft", "net/minecraft/client/renderer/GameRenderer",
                     "com/mojang/blaze3d/pipeline/RenderTarget", "net/minecraft/core/registries/BuiltInRegistries",
                     "net/minecraft/server/packs/repository/PackRepository", "net/minecraft/server/level/ServerLevel",
                     "net/minecraft/client/multiplayer/ClientLevel", "net/minecraft/server/level/ServerPlayerGameMode",
                     "net/minecraft/world/item/BlockItem", "net/minecraft/commands/Commands",
                     "net/minecraft/client/gui/screens/Screen", "net/minecraft/client/renderer/fog/FogRenderer", "net/minecraft/client/renderer/chunk/SectionCompiler",
                     "fgo", "ezv", "ger", "gex", "lt", "atp", "aqu", "fzf", "aqw", "cso", "eu", "fod",
                     "net/minecraft/server/MinecraftServer", "net/minecraft/server/players/PlayerList",
                     "net/minecraft/server/network/ServerCommonPacketListenerImpl" -> true;
                case "com/mojang/blaze3d/platform/Window", "fam" -> headless;
                default -> false;
            };
        }

        private byte[] applyTransform(String cls, byte[] orig, ClassLoader loader) {
            ClassHierarchyResolver chr = ClassHierarchyResolver.defaultResolver();
            if (loader != null) chr = ClassHierarchyResolver.ofResourceParsing(loader).orElse(chr);
            ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(chr.orElse(cd -> ClassHierarchyResolver.ClassHierarchyInfo.ofClass(CD_Object))));
            boolean[] touched = { false };
            byte[] out = cf.transformClass(cf.parse(orig), (cb, ce) -> {
                if (ce instanceof MethodModel mm) {
                    CodeTransform mt = hookFor(cls, mm.methodName().stringValue(), mm.methodType().stringValue());
                    if (mt != null) { touched[0] = true; cb.transformMethod(mm, MethodTransform.transformingCode(mt)); return; }
                }
                cb.with(ce);
            });
            if (!touched[0]) return null;
            var errs = cf.verify(out);
            if (!errs.isEmpty()) { System.err.println("[Marrow] verify failed for " + cls + ": " + errs.get(0)); return null; }
            return out;
        }

        private CodeTransform hookFor(String cls, String m, String d) {
            return switch (cls) {
                case "net/minecraft/client/Minecraft" -> switch (m) {
                    case "<init>" -> d.equals("(Lnet/minecraft/client/main/GameConfig;)V") ? atRet(b -> callOI(b, "onInit", MC_26_1_2)) : null;
                    case "tick" -> d.equals("()V") ? atRet(b -> callOI(b, "onTick", MC_26_1_2)) : null;
                    case "close" -> d.equals("()V") ? atHead(b -> callO(b, "onShutdown", 0)) : null;
                    case "runTick" -> d.equals("(Z)V") ? atBoth(b -> callO(b, "onFrameBegin", 0), b -> callO(b, "onFrameEnd", 0)) : null;
                    case "renderFrame" -> d.equals("(Z)V") ? beforeInvoke(Opcode.INVOKESTATIC, "com/mojang/blaze3d/systems/RenderSystem", "flipFrame",
                        b -> b.aload(0).fconst_0().loadConstant(MC_26_1_2).invokestatic(CD_BRIDGE, "onHud", MTD_HUD)) : null;
                    default -> null;
                };
                case "net/minecraft/client/renderer/GameRenderer" -> switch (m) {
                    case "resize" -> d.equals("(II)V") ? atRet(b -> b.aload(0).iload(1).iload(2).invokestatic(CD_BRIDGE, "onResize", MTD_OII)) : null;
                    case "renderLevel" -> d.equals("(Lnet/minecraft/client/DeltaTracker;)V") ? afterLevelRender26() : null;
                    default -> null;
                };
                case "com/mojang/blaze3d/pipeline/RenderTarget" -> (m.equals("resize") && d.equals("(II)V"))
                    ? atRet(b -> b.aload(0).iload(1).iload(2).invokestatic(CD_BRIDGE, "onResize", MTD_OII)) : null;
                case "fgo" -> switch (m) {
                    case "<init>" -> d.equals("(Lfua;)V") ? atRet(b -> callOI(b, "onInit", MC_1_21_1)) : null;
                    case "t" -> d.equals("()V") ? atRet(b -> callOI(b, "onTick", MC_1_21_1)) : null;
                    case "close" -> d.equals("()V") ? atHead(b -> callO(b, "onShutdown", 0)) : null;
                    case "c" -> d.equals("(Z)V") ? frame121() : null;
                    default -> null;
                };
                case "ezv" -> (m.equals("a") && d.equals("(IIZ)V"))
                    ? atRet(b -> b.aload(0).iload(1).iload(2).invokestatic(CD_BRIDGE, "onResize", MTD_OII)) : null;
                case "gex" -> (m.equals("a") && d.equals("(Lfgf;ZLffy;Lges;Lgey;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V"))
                    ? atRet(b -> {
                        b.aload(0).aload(6).aload(7).loadConstant(MC_1_21_1).invokestatic(CD_BRIDGE, "onWorldRenderInstanced", MTD_WORLD);
                        b.aload(0).aload(6).aload(7).loadConstant(MC_1_21_1).invokestatic(CD_BRIDGE, "onWorldPost", MTD_WORLD);
                    }) : null;
                case "net/minecraft/core/registries/BuiltInRegistries" -> (m.equals("freeze") && d.equals("()V")) ? atHead(b -> b.loadConstant(MC_26_1_2).invokestatic(CD_BRIDGE, "onRegisterContent", MTD_I)) : null;
                case "lt" -> (m.equals("c") && d.equals("()V")) ? atHead(b -> b.loadConstant(MC_1_21_1).invokestatic(CD_BRIDGE, "onRegisterContent", MTD_I)) : null;
                case "net/minecraft/server/packs/repository/PackRepository" -> (m.equals("<init>") && d.equals("([Lnet/minecraft/server/packs/repository/RepositorySource;)V")) ? wrapPack("net/minecraft/server/packs/repository/RepositorySource", MC_26_1_2) : null;
                case "atp" -> (m.equals("<init>") && d.equals("([Latr;)V")) ? wrapPack("atr", MC_1_21_1) : null;
                case "net/minecraft/server/level/ServerLevel" -> (m.equals("startTickingChunk") && d.equals("(Lnet/minecraft/world/level/chunk/LevelChunk;)V")) ? atRet(b -> callChunk(b, EV_CHUNK_LOAD, MC_26_1_2)) : (m.equals("unload") && d.equals("(Lnet/minecraft/world/level/chunk/LevelChunk;)V")) ? atHead(b -> callChunk(b, EV_CHUNK_UNLOAD, MC_26_1_2)) : null;
                case "net/minecraft/client/multiplayer/ClientLevel" -> (m.equals("onChunkLoaded") && d.equals("(Lnet/minecraft/world/level/ChunkPos;)V")) ? atRet(b -> callChunk(b, EV_CHUNK_LOAD, MC_26_1_2)) : (m.equals("unload") && d.equals("(Lnet/minecraft/world/level/chunk/LevelChunk;)V")) ? atHead(b -> callChunk(b, EV_CHUNK_UNLOAD, MC_26_1_2)) : null;
                case "aqu" -> (m.equals("b") && d.equals("(Ldvi;)V")) ? atRet(b -> callChunk(b, EV_CHUNK_LOAD, MC_1_21_1)) : (m.equals("a") && d.equals("(Ldvi;)V")) ? atHead(b -> callChunk(b, EV_CHUNK_UNLOAD, MC_1_21_1)) : null;
                case "fzf" -> (m.equals("a") && d.equals("(Ldcd;)V")) ? atRet(b -> callChunk(b, EV_CHUNK_LOAD, MC_1_21_1)) : (m.equals("a") && d.equals("(Ldvi;)V")) ? atHead(b -> callChunk(b, EV_CHUNK_UNLOAD, MC_1_21_1)) : null;
                case "net/minecraft/server/level/ServerPlayerGameMode" -> (m.equals("destroyBlock") && d.equals("(Lnet/minecraft/core/BlockPos;)Z")) ? vetoBreak(MC_26_1_2) : (m.equals("useItemOn") && d.endsWith("Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;")) ? vetoInteract("net/minecraft/world/InteractionResult", MC_26_1_2) : null;
                case "aqw" -> (m.equals("a") && d.equals("(Ljd;)Z")) ? vetoBreak(MC_1_21_1) : (m.equals("a") && d.equals("(Laqv;Ldcw;Lcuq;Lbqq;Lewy;)Lbqr;")) ? vetoInteract("bqr", MC_1_21_1) : null;
                case "net/minecraft/world/item/BlockItem" -> (m.equals("place") && d.equals("(Lnet/minecraft/world/item/context/BlockPlaceContext;)Lnet/minecraft/world/InteractionResult;")) ? vetoPlace("net/minecraft/world/InteractionResult", MC_26_1_2) : null;
                case "cso" -> (m.equals("a") && d.equals("(Lcyd;)Lbqr;")) ? vetoPlace("bqr", MC_1_21_1) : null;
                case "net/minecraft/commands/Commands" -> (m.equals("performCommand") && d.equals("(Lcom/mojang/brigadier/ParseResults;Ljava/lang/String;)V")) ? atHead(b -> b.aload(1).aload(2).loadConstant(MC_26_1_2).invokestatic(CD_BRIDGE, "onCommandExec", MTD_OSI)) : null;
                case "eu" -> (m.equals("a") && d.equals("(Lcom/mojang/brigadier/ParseResults;Ljava/lang/String;)V")) ? atHead(b -> b.aload(1).aload(2).loadConstant(MC_1_21_1).invokestatic(CD_BRIDGE, "onCommandExec", MTD_OSI)) : null;
                case "net/minecraft/client/gui/screens/Screen" -> (m.equals("extractRenderStateWithTooltipAndSubtitles") && d.endsWith(";IIF)V")) ? atRet(b -> callScr(b, MC_26_1_2)) : null;
                case "fod" -> (m.equals("c") && d.equals("(Lfhz;IIF)V")) ? atRet(b -> callScr(b, MC_1_21_1)) : null;
                case "net/minecraft/client/renderer/fog/FogRenderer" -> (m.equals("computeFogColor") && d.equals("(Lnet/minecraft/client/Camera;FLnet/minecraft/client/multiplayer/ClientLevel;IFLorg/joml/Vector4f;)V")) ? tintFog(false) : null;
                case "net/minecraft/client/renderer/chunk/SectionCompiler" -> (m.equals("compile") && d.equals("(Lnet/minecraft/core/SectionPos;Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;)Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;")) ? sectionCompile26() : (m.equals("lambda$compile$0") && d.equals("(Ljava/util/Map;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;FFFLnet/minecraft/client/resources/model/geometry/BakedQuad;Lcom/mojang/blaze3d/vertex/QuadInstance;)V")) ? sectionLayer26() : null;
                case "ger" -> (m.equals("a") && d.equals("(Lffy;FLfzf;IF)V")) ? tintFog(true) : null;
                case "com/mojang/blaze3d/platform/Window", "fam" -> (headless && (m.equals("<init>") || m.equals("createGlfwWindow")))
                    ? beforeInvoke(Opcode.INVOKESTATIC, "org/lwjgl/glfw/GLFW", "glfwCreateWindow",
                        b -> b.loadConstant(0x00020004).iconst_0().invokestatic(CD_GLFW, "glfwWindowHint", MTD_II)) : null;
                case "net/minecraft/server/MinecraftServer" -> ((m.equals("tickServer") || m.equals("a")) && d.equals("(Ljava/util/function/BooleanSupplier;)V"))
                    ? atRet(b -> callO(b, "onServerTick", 0))
                    : (m.equals("loadLevel") && d.equals("()V")) ? atRet(b -> callWorldEv(b, 25, MC_26_1_2))
                    : (m.equals("t_") && d.equals("()V")) ? atRet(b -> callWorldEv(b, 25, MC_1_21_1))
                    : (m.equals("saveAllChunks") && d.equals("(ZZZ)Z")) ? atHead(b -> callWorldEv(b, 26, MC_26_1_2))
                    : (m.equals("a") && d.equals("(ZZZ)Z")) ? atHead(b -> callWorldEv(b, 26, MC_1_21_1)) : null;
                case "net/minecraft/server/players/PlayerList" -> m.equals("placeNewPlayer") ? atRet(b -> callO(b, "onPlayerJoin", 2))
                    : (m.equals("remove") && d.startsWith("(L") && d.endsWith(";)V")) ? atHead(b -> callO(b, "onPlayerLeave", 1)) : null;
                case "net/minecraft/server/network/ServerCommonPacketListenerImpl" -> m.equals("handleCustomPayload")
                    ? atHead(b -> callO(b, "onNetC2S", 1)) : null;
                default -> null;
            };
        }

        private static void callO(CodeBuilder b, String n, int s) { b.aload(s).invokestatic(CD_BRIDGE, n, MTD_O); }
        private static void callOI(CodeBuilder b, String n, int v) { b.aload(0).loadConstant(v).invokestatic(CD_BRIDGE, n, MTD_OI); }
        private static void callChunk(CodeBuilder b, int k, int t) { b.loadConstant(k).aload(0).aload(1).loadConstant(t).invokestatic(CD_BRIDGE, "onChunkEvent", MTD_IOOI); }
        private static void callWorldEv(CodeBuilder b, int k, int t) { b.loadConstant(k).aload(0).loadConstant(t).invokestatic(CD_BRIDGE, "onWorldEvent", MTD_IOI); }
        private static void callScr(CodeBuilder b, int t) { b.aload(0).aload(1).iload(2).iload(3).fload(4).loadConstant(t).invokestatic(CD_BRIDGE, "onScreenOverlay", MTD_SCR); }
        private static CodeTransform wrapPack(String e, int t) { return atHead(b -> b.aload(1).loadConstant(t).invokestatic(CD_BRIDGE, "wrapPackSources", MTD_WRAP).checkcast(ClassDesc.ofDescriptor("[L" + e + ";")).astore(1)); }
        private static CodeTransform vetoBreak(int t) { return atHead(b -> { Label c = b.newLabel(); b.loadConstant(EV_BLOCK_BREAK).aload(0).aload(1).aconst_null().aconst_null().loadConstant(t).invokestatic(CD_BRIDGE, "onBlockEvent", MTD_BLOCK).iconst_1().iand().ifeq(c).iconst_0().ireturn().labelBinding(c); }); }
        private static CodeTransform vetoInteract(String r, int t) { return atHead(b -> { Label c = b.newLabel(), s = b.newLabel(), p = b.newLabel(), ret = b.newLabel(); b.loadConstant(EV_BLOCK_INTERACT).aload(2).aload(5).aload(1).aload(4).loadConstant(t).invokestatic(CD_BRIDGE, "onBlockEvent", MTD_BLOCK).dup().loadConstant(OUT_CANCEL_INTERACT).iand().ifne(s).iconst_1().iand().ifeq(c).iconst_0().goto_(ret).labelBinding(s).pop().iconst_2().labelBinding(ret).loadConstant(t).invokestatic(CD_BRIDGE, "interactionResult", MTD_IRES).dup().ifnull(p).checkcast(ClassDesc.ofInternalName(r)).areturn().labelBinding(p).pop().labelBinding(c); }); }
        private static CodeTransform vetoPlace(String r, int t) { return atHead(b -> { Label c = b.newLabel(); b.loadConstant(EV_BLOCK_PLACE).aload(0).aload(1).aconst_null().aconst_null().loadConstant(t).invokestatic(CD_BRIDGE, "onBlockEvent", MTD_BLOCK).iconst_1().iand().ifeq(c).iconst_1().loadConstant(t).invokestatic(CD_BRIDGE, "interactionResult", MTD_IRES).checkcast(ClassDesc.ofInternalName(r)).areturn().labelBinding(c); }); }
        private static CodeTransform tintFog(boolean is121) {
            ClassDesc own = ClassDesc.ofInternalName(is121 ? "ger" : "org/joml/Vector4f");
            String[] ch = is121 ? new String[] { "d", "e", "f" } : new String[] { "x", "y", "z" };
            return atRet(b -> {
                Label done = b.newLabel(); int rgba = b.allocateLocal(TypeKind.INT);
                b.getstatic(CD_BRIDGE, "fogOverrideRgba", CD_int).dup().istore(rgba).sipush(0xFF).iand().ifeq(done);
                for (int i = 0; i < 3; i++) {
                    if (!is121) b.aload(6).aload(6).getfield(own, ch[i], CD_float); else b.getstatic(own, ch[i], CD_float);
                    b.iload(rgba).loadConstant(24 - i * 8).invokestatic(CD_BRIDGE, "blendFog", MTD_FOG);
                    if (!is121) b.putfield(own, ch[i], CD_float); else b.putstatic(own, ch[i], CD_float);
                }
                if (is121) b.getstatic(own, "d", CD_float).getstatic(own, "e", CD_float).getstatic(own, "f", CD_float).fconst_0()
                    .invokestatic(ClassDesc.ofInternalName("com/mojang/blaze3d/systems/RenderSystem"), "clearColor", MTD_FFFF);
                b.labelBinding(done);
            });
        }
        private static CodeTransform sectionCompile26() {
            ClassDesc bs = ClassDesc.ofInternalName("net/minecraft/world/level/block/state/BlockState");
            MethodTypeDesc mBlk = MethodTypeDesc.of(ClassDesc.ofInternalName("net/minecraft/world/level/block/Block"));
            return CodeTransform.ofStateful(() -> new CodeTransform() {
                int lv;
                @Override public void atStart(CodeBuilder b) { lv = b.allocateLocal(TypeKind.INT); b.iconst_0().istore(lv); }
                @Override public void accept(CodeBuilder b, CodeElement e) {
                    if (e instanceof InvokeInstruction i) {
                        String own = i.owner().asInternalName(), nm = i.name().stringValue();
                        if ("net/minecraft/client/renderer/block/ModelBlockRenderer".equals(own) && "forceOpaque".equals(nm) && "(ZLnet/minecraft/world/level/block/state/BlockState;)Z".equals(i.type().stringValue())) {
                            Label sk = b.newLabel();
                            b.getstatic(CD_BRIDGE, "hasRenderLayers", CD_boolean).ifeq(sk).dup().invokevirtual(bs, "getBlock", mBlk).invokestatic(CD_BRIDGE, "setActiveRenderLayer", MTD_OI_R).istore(lv).labelBinding(sk);
                        }
                        else if ("net/minecraft/CrashReport".equals(own) && "forThrowable".equals(nm))
                            b.iload(lv).invokestatic(CD_BRIDGE, "clearActiveRenderLayer", MTD_I).iconst_0().istore(lv);
                        b.with(e);
                        if ("net/minecraft/client/renderer/block/ModelBlockRenderer".equals(own) && "tesselateBlock".equals(nm))
                            b.iload(lv).invokestatic(CD_BRIDGE, "clearActiveRenderLayer", MTD_I).iconst_0().istore(lv);
                        return;
                    }
                    b.with(e);
                }
            });
        }
        private static CodeTransform sectionLayer26() {
            ClassDesc csl = ClassDesc.ofInternalName("net/minecraft/client/renderer/chunk/ChunkSectionLayer");
            return (b, e) -> {
                b.with(e);
                if (e instanceof InvokeInstruction i && "net/minecraft/client/resources/model/geometry/BakedQuad$MaterialInfo".equals(i.owner().asInternalName()) && "layer".equals(i.name().stringValue())) {
                    Label keep = b.newLabel(), c2 = b.newLabel();
                    b.getstatic(CD_BRIDGE, "hasRenderLayers", CD_boolean).ifeq(keep).invokestatic(CD_BRIDGE, "activeRenderLayer", MTD_VI)
                     .dup().iconst_1().if_icmpne(c2).pop().pop().getstatic(csl, "CUTOUT", csl).goto_(keep)
                     .labelBinding(c2).iconst_2().if_icmpne(keep).pop().getstatic(csl, "TRANSLUCENT", csl).labelBinding(keep);
                }
            };
        }
        private static CodeTransform atRet(Consumer<CodeBuilder> fn) { return (b, e) -> { if (e instanceof ReturnInstruction r && r.opcode() == Opcode.RETURN) fn.accept(b); b.with(e); }; }
        private static CodeTransform atHead(Consumer<CodeBuilder> fn) { return atBoth(fn, null); }
        private static CodeTransform atBoth(Consumer<CodeBuilder> h, Consumer<CodeBuilder> r) {
            return CodeTransform.ofStateful(() -> new CodeTransform() {
                @Override public void atStart(CodeBuilder b) { if (h != null) h.accept(b); }
                @Override public void accept(CodeBuilder b, CodeElement e) {
                    if (r != null && e instanceof ReturnInstruction ri && ri.opcode() == Opcode.RETURN) r.accept(b);
                    b.with(e);
                }
            });
        }
        private static CodeTransform beforeInvoke(Opcode op, String owner, String name, Consumer<CodeBuilder> fn) {
            return (b, e) -> {
                if (e instanceof InvokeInstruction i && i.opcode() == op
                        && owner.equals(i.owner().asInternalName()) && name.equals(i.name().stringValue())) fn.accept(b);
                b.with(e);
            };
        }
        private static CodeTransform frame121() {
            return CodeTransform.ofStateful(() -> new CodeTransform() {
                @Override public void atStart(CodeBuilder b) { callO(b, "onFrameBegin", 0); }
                @Override public void accept(CodeBuilder b, CodeElement e) {
                    if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEVIRTUAL
                            && "fam".equals(i.owner().asInternalName()) && "f".equals(i.name().stringValue()) && "()V".equals(i.type().stringValue()))
                        b.aload(0).fconst_0().loadConstant(MC_1_21_1).invokestatic(CD_BRIDGE, "onHud", MTD_HUD);
                    else if (e instanceof ReturnInstruction ri && ri.opcode() == Opcode.RETURN)
                        callO(b, "onFrameEnd", 0);
                    b.with(e);
                }
            });
        }
        private static CodeTransform afterLevelRender26() {
            return (b, e) -> {
                b.with(e);
                if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEVIRTUAL
                        && "net/minecraft/client/renderer/LevelRenderer".equals(i.owner().asInternalName())
                        && "renderLevel".equals(i.name().stringValue())) {
                    boolean hasMats = i.type().stringValue().contains("CameraRenderState");
                    b.aload(0); if (hasMats) b.aload(9).aload(10); else b.aconst_null().aconst_null();
                    b.loadConstant(MC_26_1_2).invokestatic(CD_BRIDGE, "onWorldRenderInstanced", MTD_WORLD);
                    b.aload(0); if (hasMats) b.aload(9).aload(10); else b.aconst_null().aconst_null();
                    b.loadConstant(MC_26_1_2).invokestatic(CD_BRIDGE, "onWorldPost", MTD_WORLD);
                }
            };
        }
    }
}
