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
        private static final MethodTypeDesc MTD_O = MethodTypeDesc.of(CD_void, CD_Object);
        private static final MethodTypeDesc MTD_OI = MethodTypeDesc.of(CD_void, CD_Object, CD_int);
        private static final MethodTypeDesc MTD_OII = MethodTypeDesc.of(CD_void, CD_Object, CD_int, CD_int);
        private static final MethodTypeDesc MTD_WORLD = MethodTypeDesc.of(CD_void, CD_Object, CD_Object, CD_Object, CD_int);
        private static final MethodTypeDesc MTD_HUD = MethodTypeDesc.of(CD_void, CD_Object, CD_float, CD_int);
        private static final MethodTypeDesc MTD_II = MethodTypeDesc.of(CD_void, CD_int, CD_int);

        private final Instrumentation inst;
        private final NativeRuntime rt;
        private final Path cacheDir;
        private final boolean headless;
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
                     "com/mojang/blaze3d/pipeline/RenderTarget", "fgo", "ezv", "gex",
                     "net/minecraft/server/MinecraftServer", "net/minecraft/server/players/PlayerList",
                     "net/minecraft/server/network/ServerCommonPacketListenerImpl" -> true;
                case "com/mojang/blaze3d/platform/Window", "fam" -> headless;
                default -> false;
            };
        }

        private byte[] applyTransform(String cls, byte[] orig, ClassLoader loader) {
            ClassHierarchyResolver chr = ClassHierarchyResolver.defaultResolver();
            if (loader != null) chr = ClassHierarchyResolver.ofResourceParsing(loader).orElse(chr);
            ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(
                chr.orElse(cd -> ClassHierarchyResolver.ClassHierarchyInfo.ofClass(CD_Object))));
            boolean[] touched = { false };
            byte[] out = cf.transformClass(cf.parse(orig), (cb, ce) -> {
                if (ce instanceof MethodModel mm) {
                    CodeTransform mt = hookFor(cls, mm.methodName().stringValue(), mm.methodType().stringValue());
                    if (mt != null) { touched[0] = true; cb.transformMethod(mm, MethodTransform.transformingCode(mt)); return; }
                }
                cb.with(ce);
            });
            return touched[0] ? out : null;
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
                    ? atRet(b -> b.aload(0).aload(6).aload(7).loadConstant(MC_1_21_1).invokestatic(CD_BRIDGE, "onWorldPost", MTD_WORLD)) : null;
                case "com/mojang/blaze3d/platform/Window", "fam" -> (headless && (m.equals("<init>") || m.equals("createGlfwWindow")))
                    ? beforeInvoke(Opcode.INVOKESTATIC, "org/lwjgl/glfw/GLFW", "glfwCreateWindow",
                        b -> b.loadConstant(0x00020004).iconst_0().invokestatic(CD_GLFW, "glfwWindowHint", MTD_II)) : null;
                case "net/minecraft/server/MinecraftServer" -> (m.equals("tickServer") && d.equals("(Ljava/util/function/BooleanSupplier;)V"))
                    ? atRet(b -> callO(b, "onServerTick", 0)) : null;
                case "net/minecraft/server/players/PlayerList" -> m.equals("placeNewPlayer") ? atRet(b -> callO(b, "onPlayerJoin", 2))
                    : (m.equals("remove") && d.startsWith("(L") && d.endsWith(";)V")) ? atHead(b -> callO(b, "onPlayerLeave", 1)) : null;
                case "net/minecraft/server/network/ServerCommonPacketListenerImpl" -> m.equals("handleCustomPayload")
                    ? atHead(b -> callO(b, "onNetC2S", 1)) : null;
                default -> null;
            };
        }

        private static void callO(CodeBuilder b, String n, int s) { b.aload(s).invokestatic(CD_BRIDGE, n, MTD_O); }
        private static void callOI(CodeBuilder b, String n, int v) { b.aload(0).loadConstant(v).invokestatic(CD_BRIDGE, n, MTD_OI); }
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
                        && "renderLevel".equals(i.name().stringValue()))
                    b.aload(0).aconst_null().aconst_null().loadConstant(MC_26_1_2).invokestatic(CD_BRIDGE, "onWorldPost", MTD_WORLD);
            };
        }
    }
}
