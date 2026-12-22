package com.marrow.host17;

import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarFile;

import static com.marrow.host17.ClassFilePatcher.Arg.*;
import static com.marrow.host17.ClassFilePatcher.MethodHook;
import static com.marrow.host17.Host17Abi.*;

/**
 * Pure Java 8 {@code -javaagent} entrypoint for unmodified vanilla Minecraft 1.7.10.
 *
 * <p>Kept free of static references to {@code com.marrow.bridge.*} so
 * {@link #premain(String, Instrumentation)} appends {@code marrow-bridge17.jar}
 * to the bootstrap classloader search path before any bridge class links.
 */
public final class MarrowAgent17 {
    private MarrowAgent17() {}

    public static void premain(String args, Instrumentation inst) {
        try {
            Path gameDir = Paths.get(System.getProperty("marrow.gamedir", System.getProperty("user.dir", ".")));
            Path agentJar = locateAgentJar();
            Path bridgeJar = resolveBridgeJar(agentJar, gameDir);
            if (bridgeJar == null) {
                System.err.println("[Marrow17] marrow-bridge17.jar missing; agent disabled");
                return;
            }
            inst.appendToBootstrapClassLoaderSearch(new JarFile(bridgeJar.toFile()));
            Class.forName("com.marrow.host17.MarrowAgent17$Boot")
                .getMethod("install", Instrumentation.class, Path.class, Path.class)
                .invoke(null, inst,
                    agentJar != null && agentJar.getParent() != null ? agentJar.getParent() : gameDir,
                    gameDir);
        } catch (Throwable t) {
            System.err.println("[Marrow17] premain failed: " + t);
        }
    }

    public static void agentmain(String args, Instrumentation inst) {
        premain(args, inst);
    }

    private static Path locateAgentJar() {
        try {
            CodeSource cs = MarrowAgent17.class.getProtectionDomain().getCodeSource();
            return cs != null && cs.getLocation() != null ? Paths.get(cs.getLocation().toURI()) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Path resolveBridgeJar(Path agentJar, Path gameDir) throws IOException {
        if (agentJar != null && agentJar.getParent() != null) {
            Path sibling = agentJar.getParent().resolve("marrow-bridge17.jar");
            if (Files.isRegularFile(sibling)) {
                return sibling;
            }
        }
        try (InputStream in = MarrowAgent17.class.getResourceAsStream("/META-INF/marrow-bridge17.jar")) {
            if (in == null) {
                return null;
            }
            Path dst = gameDir.resolve(".marrow").resolve("marrow-bridge17.jar");
            Files.createDirectories(dst.getParent());
            Files.copy(in, dst, StandardCopyOption.REPLACE_EXISTING);
            return dst;
        }
    }

    public static final class Boot {
        public static void install(Instrumentation inst, Path agentDir, Path gameDir) {
            boolean headless = Boolean.getBoolean("marrow.headless");
            boolean agent = Boolean.getBoolean("marrow.agent");
            Host17Runtime rt = new Host17Runtime(
                agentDir, gameDir,
                System.getProperty("marrow.dll"),
                System.getProperty("marrow.clot"),
                headless, agent);
            Adapter17 adapter = new Adapter17(rt);
            if (rt.isBound()) {
                com.marrow.bridge.MarrowBridge.dispatcher = adapter;
            }
            if (rt.isBound() || headless) {
                com.marrow.bridge.MarrowBridge17.hooks = adapter;
                inst.addTransformer(new Transformer17(rt, gameDir.resolve(".marrow").resolve("class-cache-17"), headless), false);
            }
        }
    }

    /** Java 8 5-argument {@link ClassFileTransformer} for unmodified vanilla MC 1.7.10. */
    public static final class Transformer17 implements ClassFileTransformer {
        private static final String BRIDGE = "com/marrow/bridge/MarrowBridge";
        private static final String BRIDGE17 = "com/marrow/bridge/MarrowBridge17";
        private static final int GL_DEPTH_BUFFER_BIT = 256;

        private final Host17Runtime rt;
        private final Path cacheDir;
        private final boolean headless;
        public final AtomicInteger transformCount = new AtomicInteger();

        public Transformer17(Host17Runtime rt, Path cacheDir, boolean headless) {
            this.rt = rt;
            this.cacheDir = cacheDir;
            this.headless = headless;
        }

        @Override
        public byte[] transform(ClassLoader loader, String name, Class<?> redefining, ProtectionDomain pd, byte[] orig) {
            if (name == null || orig == null
                    || name.startsWith("java/") || name.startsWith("javax/")
                    || name.startsWith("sun/") || name.startsWith("com/sun/")
                    || name.startsWith("com/marrow/")) {
                return null;
            }
            boolean target = isTarget(name);
            boolean hasClot = rt != null && rt.hasClot();
            if (!target && !hasClot) {
                return null;
            }
            long hash = xxh64(name);
            if (hasClot) {
                byte[] patch = rt.queryBytes(QUERY_CLASS_PATCH, hash);
                if (patch != null && patch.length > 0) {
                    return patch;
                }
            }
            if (!target) {
                return null;
            }
            long cacheKey = (headless && "bao".equals(name)) ? (hash ^ 0x484541444C455353L) : hash;
            Path cf = cacheDir != null ? cacheDir.resolve(String.format("%016x_%d.class", cacheKey, orig.length)) : null;
            if (cf != null && Files.isRegularFile(cf)) {
                try {
                    return Files.readAllBytes(cf);
                } catch (IOException ignored) {
                }
            }
            try {
                byte[] out = applyTransform(name, orig);
                if (out == null) {
                    return null;
                }
                transformCount.incrementAndGet();
                if (cf != null) {
                    try {
                        Files.createDirectories(cacheDir);
                        Files.write(cf, out);
                    } catch (IOException ignored) {
                    }
                }
                return out;
            } catch (Throwable t) {
                System.err.println("[Marrow17] transform failed for " + name + ": " + t);
                return null;
            }
        }

        public static boolean isTarget(String name) {
            return "bao".equals(name)
                || "blt".equals(name)
                || "aji".equals(name)
                || "adb".equals(name)
                || "brg".equals(name)
                || "apx".equals(name)
                || "net/minecraft/server/MinecraftServer".equals(name)
                || "oi".equals(name)
                || "mx".equals(name)
                || "z".equals(name);
        }

        public byte[] applyTransform(String name, byte[] orig) {
            List<MethodHook> hooks = hooksFor(name, headless);
            if (hooks.isEmpty()) {
                return null;
            }
            return ClassFilePatcher.patch(orig, hooks);
        }

        public static List<MethodHook> hooksFor(String name, boolean headless) {
            if ("bao".equals(name)) {
                List<MethodHook> list = new ArrayList<MethodHook>(10);
                // startGame() TAIL -> onInit
                list.add(MethodHook.tail("ag", "()V", BRIDGE, "onInit", "(Ljava/lang/Object;I)V",
                    ALOAD_0, intConst(MC_1_7_10)));
                if (headless) {
                    // Position LWJGL 2 window off-screen prior to Display.create.
                    list.add(MethodHook.beforeInvoke("ag", "()V",
                        "org/lwjgl/opengl/Display", "create", null,
                        BRIDGE17, "onBeforeDisplayCreate", "()V"));
                }
                // runGameLoop() HEAD -> onFrameBegin; pre-bao.g() (Display.update) on FBO 0 -> onHud; TAIL -> onFrameEnd
                list.add(MethodHook.head("ak", "()V", BRIDGE, "onFrameBegin", "(Ljava/lang/Object;)V", ALOAD_0));
                list.add(MethodHook.beforeInvoke("ak", "()V", "bao", "g", "()V",
                    BRIDGE, "onHud", "(Ljava/lang/Object;FI)V", ALOAD_0, FCONST_0, intConst(MC_1_7_10)));
                list.add(MethodHook.tail("ak", "()V", BRIDGE, "onFrameEnd", "(Ljava/lang/Object;)V", ALOAD_0));
                // runTick() TAIL -> onTick
                list.add(MethodHook.tail("p", "()V", BRIDGE, "onTick", "(Ljava/lang/Object;I)V",
                    ALOAD_0, intConst(MC_1_7_10)));
                // resize(II) TAIL -> onResize
                list.add(MethodHook.tail("a", "(II)V", BRIDGE, "onResize", "(Ljava/lang/Object;II)V",
                    ALOAD_0, ILOAD_1, ILOAD_2));
                // shutdownMinecraftApplet() HEAD -> onShutdown
                list.add(MethodHook.head("e", "()V", BRIDGE, "onShutdown", "(Ljava/lang/Object;)V", ALOAD_0));
                return list;
            }
            if ("blt".equals(name)) {
                return Arrays.asList(
                    // updateCameraAndRender(F) TAIL -> screen overlay/partialTick sync
                    MethodHook.tail("b", "(F)V", BRIDGE, "onScreenOverlay",
                        "(Ljava/lang/Object;Ljava/lang/Object;IIFI)V",
                        ALOAD_0, ACONST_NULL, intConst(0), intConst(0), FLOAD_1, intConst(MC_1_7_10)),
                    // renderWorld(FJ) HEAD -> worldPre
                    MethodHook.head("a", "(FJ)V", BRIDGE17, "onWorldPre", "(Ljava/lang/Object;F)V",
                        ALOAD_0, FLOAD_1),
                    // renderWorld(FJ) before GL11.glClear(GL_DEPTH_BUFFER_BIT) (pre-hand) -> worldPost
                    MethodHook.beforeInvokeWithSipush("a", "(FJ)V",
                        "org/lwjgl/opengl/GL11", "glClear", "(I)V", GL_DEPTH_BUFFER_BIT,
                        BRIDGE, "onWorldPost", "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)V",
                        ALOAD_0, ACONST_NULL, ACONST_NULL, intConst(MC_1_7_10)),
                    // updateFogColor(F) TAIL -> apply HF_OUT_FOG_RGBA override
                    MethodHook.tail("j", "(F)V", BRIDGE17, "onFogColor", "(Ljava/lang/Object;)V", ALOAD_0)
                );
            }
            if ("aji".equals(name)) {
                // Block.registerBlocks() TAIL
                return Collections.singletonList(
                    MethodHook.tail("p", "()V", BRIDGE17, "onRegisterBlocks", "()V"));
            }
            if ("adb".equals(name)) {
                // Item.registerItems() TAIL
                return Collections.singletonList(
                    MethodHook.tail("l", "()V", BRIDGE17, "onRegisterItems", "()V"));
            }
            if ("brg".equals(name)) {
                // SimpleReloadableResourceManager.reloadResources(List) HEAD
                return Collections.singletonList(
                    MethodHook.head("a", "(Ljava/util/List;)V", BRIDGE17, "onReloadResources",
                        "(Ljava/lang/Object;Ljava/lang/Object;)V", ALOAD_0, ALOAD_1));
            }
            if ("apx".equals(name)) {
                // Chunk.onChunkLoad() TAIL / Chunk.onChunkUnload() HEAD
                return Arrays.asList(
                    MethodHook.tail("c", "()V", BRIDGE17, "onChunkLoad", "(Ljava/lang/Object;)V", ALOAD_0),
                    MethodHook.head("d", "()V", BRIDGE17, "onChunkUnload", "(Ljava/lang/Object;)V", ALOAD_0));
            }
            if ("net/minecraft/server/MinecraftServer".equals(name)) {
                return Arrays.asList(
                    MethodHook.tail("u", "()V", BRIDGE, "onServerTick", "(Ljava/lang/Object;)V", ALOAD_0),
                    MethodHook.tail("a", "(Ljava/lang/String;Ljava/lang/String;JLahm;Ljava/lang/String;)V",
                        BRIDGE, "onWorldEvent", "(ILjava/lang/Object;I)V",
                        intConst(25), ALOAD_0, intConst(MC_1_7_10)),
                    MethodHook.head("a", "(Z)V", BRIDGE, "onWorldEvent", "(ILjava/lang/Object;I)V",
                        intConst(26), ALOAD_0, intConst(MC_1_7_10)));
            }
            if ("oi".equals(name)) {
                // ServerConfigurationManager.initializeConnectionToPlayer / playerLoggedOut
                return Arrays.asList(
                    MethodHook.tail("a", "(Lej;Lmw;)V", BRIDGE, "onPlayerJoin", "(Ljava/lang/Object;)V", ALOAD_2),
                    MethodHook.head("e", "(Lmw;)V", BRIDGE, "onPlayerLeave", "(Ljava/lang/Object;)V", ALOAD_1));
            }
            if ("mx".equals(name)) {
                // ItemInWorldManager.activateBlockOrUseItem(EntityPlayer, World, ItemStack, int, int, int, int, float, float, float)Z
                return Collections.singletonList(
                    MethodHook.headVeto("a", "(Lyz;Lahb;Ladd;IIIIFFF)Z",
                        BRIDGE17, "onBlockInteract",
                        "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;IIII)Z",
                        true,
                        ALOAD_1, ALOAD_2, ALOAD_3, iload(4), iload(5), iload(6), iload(7)));
            }
            if ("z".equals(name)) {
                // CommandHandler.executeCommand(ICommandSender, String) HEAD
                return Collections.singletonList(
                    MethodHook.head("a", "(Lac;Ljava/lang/String;)I", BRIDGE, "onCommandExec",
                        "(Ljava/lang/Object;Ljava/lang/String;I)V", ALOAD_1, ALOAD_2, intConst(MC_1_7_10)));
            }
            return Collections.emptyList();
        }
    }
}
