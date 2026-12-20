package com.bloodstream.v2;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.Library;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.SharedLibrary;
import org.lwjgl.system.libffi.FFICIF;
import org.lwjgl.system.libffi.FFIType;
import org.lwjgl.system.libffi.LibFFI;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Bloodstream v2 native bridge (LWJGL 3.3.3 LibFFI, direct imports, zero reflection).
 *
 * Every argument is stored in its own native storage slot and the ffi_call avalues array holds
 * pointers to those slots (never raw scalar values), matching the verified cdylib POC pattern.
 * Each call uses a private MemoryStack so concurrent Sodium worker threads never share storage.
 * All calls are crash-safe: when the native library is unavailable or a call fails, the pure-Java
 * fallback (bit-exact port of the Blood v2 reference) runs instead and the method never throws.
 */
public final class NativeBloodV2 {
    private static volatile NativeBloodV2 INSTANCE;

    private final boolean available;
    private final SharedLibrary lib;
    private final long fnClassifyBlock;
    private final long fnEvalShadowMats;
    private final long fnPlanFrame;
    private final long fnPatchGlsl;
    private final long fnParseProps;
    private final long fnV2Version;
    private final long fnThreadEnter;
    private final long fnEmitForwardShader;
    private final long fnShouldRefreshShadow;
    private final long fnEaseTransition;
    private final long fnEvalWorldLockedShadow;
    private final String libPath;
    private final String lastError;
    private final ThreadLocal<Boolean> entered = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private NativeBloodV2(boolean available, SharedLibrary lib, long classifyBlock, long evalShadowMats, long planFrame,
                          long patchGlsl, long parseProps, long v2Version, long threadEnter,
                          long emitForwardShader, long shouldRefreshShadow, long easeTransition, long evalWorldLockedShadow,
                          String libPath, String lastError) {
        this.available = available;
        this.lib = lib;
        this.fnClassifyBlock = classifyBlock;
        this.fnEvalShadowMats = evalShadowMats;
        this.fnPlanFrame = planFrame;
        this.fnPatchGlsl = patchGlsl;
        this.fnParseProps = parseProps;
        this.fnV2Version = v2Version;
        this.fnThreadEnter = threadEnter;
        this.fnEmitForwardShader = emitForwardShader;
        this.fnShouldRefreshShadow = shouldRefreshShadow;
        this.fnEaseTransition = easeTransition;
        this.fnEvalWorldLockedShadow = evalWorldLockedShadow;
        this.libPath = libPath == null ? "" : libPath;
        this.lastError = lastError == null ? "" : lastError;
    }

    /** Lazily loads the bridge from disk / classpath. Never throws. */
    public static NativeBloodV2 get() {
        NativeBloodV2 local = INSTANCE;
        if (local != null) return local;
        synchronized (NativeBloodV2.class) {
            if (INSTANCE == null) INSTANCE = load(null);
            return INSTANCE;
        }
    }

    /** Loads from an explicit extracted path (falls back to disk/classpath search). */
    public static synchronized void initFromPath(Path extractedPath) {
        if (INSTANCE == null) INSTANCE = load(extractedPath);
    }

    public boolean available() { return available; }
    public String libraryPath() { return libPath; }
    public String lastError() { return lastError; }

    private static String platformTag() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("mac") || os.contains("darwin")) return "macos-arm64";
        if (os.contains("win")) return "windows-x64";
        return "linux-x64";
    }

    private static String primaryLibName() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) return "bloodstream.dll";
        if (os.contains("mac") || os.contains("darwin")) return "libbloodstream.dylib";
        return "libbloodstream.so";
    }

    private static String[] candidateNames() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) return new String[]{"bloodstream.dll", "libbloodstream.dll"};
        if (os.contains("mac") || os.contains("darwin")) return new String[]{"libbloodstream.dylib", "bloodstream.dylib"};
        return new String[]{"libbloodstream.so", "bloodstream.so"};
    }

    private static NativeBloodV2 load(Path preferred) {
        try {
            Path found = null;
            if (preferred != null && Files.isRegularFile(preferred)) found = preferred;
            if (found == null) found = findOnDisk();
            String absPath;
            if (found != null) {
                absPath = found.toAbsolutePath().toString();
            } else {
                // Classpath fallback: /natives/<platform>/<lib> or /natives/<lib>
                String plat = platformTag();
                String name = primaryLibName();
                byte[] bytes = readResource("/natives/" + plat + "/" + name);
                if (bytes == null) bytes = readResource("/natives/" + name);
                if (bytes == null) bytes = readResource("/" + name);
                if (bytes == null) {
                    return new NativeBloodV2(false, null, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, "", "native library not found");
                }
                String suffix = name.endsWith(".dll") ? ".dll" : (name.endsWith(".dylib") ? ".dylib" : ".so");
                Path tmp = Files.createTempFile("bloodstream-v2-", suffix);
                tmp.toFile().deleteOnExit();
                Files.write(tmp, bytes);
                absPath = tmp.toAbsolutePath().toString();
            }
            SharedLibrary lib = Library.loadNative("bloodstream", absPath);
            long fnClassify = lib.getFunctionAddress("bshader_classify_block");
            long fnShadow = lib.getFunctionAddress("bshader_eval_shadow_mats");
            long fnPlan = lib.getFunctionAddress("bshader_plan_frame");
            long fnPatch = lib.getFunctionAddress("bshader_patch_glsl");
            long fnProps = lib.getFunctionAddress("bshader_parse_props");
            long fnV2 = lib.getFunctionAddress("bshader_v2_version");
            long fnEnter = 0L;
            try {
                fnEnter = lib.getFunctionAddress("blood_thread_enter");
            } catch (Throwable ignored) {
                // optional runtime symbol
            }
            long fnEmitFwd = optionalSymbol(lib, "bshader_emit_forward_shader");
            long fnRefresh = optionalSymbol(lib, "bshader_should_refresh_shadow");
            long fnEase = optionalSymbol(lib, "bshader_ease_transition");
            long fnWorldShadow = optionalSymbol(lib, "bshader_eval_world_locked_shadow");
            List<String> missing = new ArrayList<>();
            if (fnClassify == 0L) missing.add("bshader_classify_block");
            if (fnShadow == 0L) missing.add("bshader_eval_shadow_mats");
            if (fnPlan == 0L) missing.add("bshader_plan_frame");
            if (fnPatch == 0L) missing.add("bshader_patch_glsl");
            if (fnProps == 0L) missing.add("bshader_parse_props");
            if (fnV2 == 0L) missing.add("bshader_v2_version");
            if (!missing.isEmpty()) {
                return new NativeBloodV2(false, lib, fnClassify, fnShadow, fnPlan, fnPatch, fnProps, fnV2, fnEnter,
                        fnEmitFwd, fnRefresh, fnEase, fnWorldShadow,
                        absPath, "missing v2 symbols in native library: " + String.join(",", missing));
            }
            return new NativeBloodV2(true, lib, fnClassify, fnShadow, fnPlan, fnPatch, fnProps, fnV2, fnEnter,
                    fnEmitFwd, fnRefresh, fnEase, fnWorldShadow, absPath, "");
        } catch (Throwable t) {
            return new NativeBloodV2(false, null, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, "",
                    "native load failed: " + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    private static long optionalSymbol(SharedLibrary lib, String name) {
        try {
            return lib.getFunctionAddress(name);
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static Path findOnDisk() {
        List<Path> dirs = new ArrayList<>();
        String explicit = System.getProperty("bloodstream.native.path", System.getenv("BLOODSTREAM_NATIVE"));
        if (explicit != null && !explicit.isBlank()) {
            Path p = Path.of(explicit);
            if (Files.isRegularFile(p)) return p;
        }
        String dirProp = System.getProperty("bloodstream.native.dir", System.getenv("BLOODSTREAM_NATIVE_DIR"));
        if (dirProp != null && !dirProp.isBlank()) dirs.add(Path.of(dirProp));
        Path cwd = Path.of(System.getProperty("user.dir", ".")).toAbsolutePath();
        dirs.add(cwd.resolve("natives"));
        dirs.add(cwd);
        dirs.add(cwd.resolve("compiler/build"));
        dirs.add(cwd.resolve("../compiler/build"));
        dirs.add(cwd.resolve("../../compiler/build"));
        dirs.add(cwd.resolve("../../../compiler/build"));
        dirs.add(cwd.resolve("build/natives"));
        dirs.add(cwd.resolve("run/natives"));
        try {
            Path code = Path.of(NativeBloodV2.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path base = Files.isDirectory(code) ? code : code.getParent();
            if (base != null) {
                dirs.add(base.resolve("natives"));
                dirs.add(base);
                dirs.add(base.resolve("../../compiler/build"));
                dirs.add(base.resolve("../../../compiler/build"));
            }
        } catch (Throwable ignored) {
            // code source unavailable
        }
        for (String name : candidateNames()) {
            for (Path d : dirs) {
                if (d == null) continue;
                try {
                    Path p = d.resolve(name).normalize();
                    if (Files.isRegularFile(p)) return p;
                } catch (Exception ignored) {
                    // skip malformed path
                }
            }
        }
        return null;
    }

    private static byte[] readResource(String name) {
        try {
            InputStream in = NativeBloodV2.class.getResourceAsStream(name);
            if (in == null) {
                ClassLoader cl = Thread.currentThread().getContextClassLoader();
                if (cl != null) in = cl.getResourceAsStream(name.startsWith("/") ? name.substring(1) : name);
            }
            if (in == null) return null;
            try (InputStream s = in) {
                return s.readAllBytes();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // FFI plumbing
    // ------------------------------------------------------------------

    private void ensureThread(MemoryStack stack) {
        if (fnThreadEnter == 0L || Boolean.TRUE.equals(entered.get())) return;
        FFICIF cif = prepCif(stack, LibFFI.ffi_type_uint32, null);
        ByteBuffer ret = stack.malloc(8).order(ByteOrder.nativeOrder());
        LibFFI.ffi_call(cif, fnThreadEnter, ret, null);
        entered.set(Boolean.TRUE);
    }

    private static FFICIF prepCif(MemoryStack stack, FFIType retType, PointerBuffer argTypes) {
        FFICIF cif = FFICIF.calloc(stack);
        int rc = LibFFI.ffi_prep_cif(cif, LibFFI.FFI_DEFAULT_ABI, retType, argTypes);
        if (rc != LibFFI.FFI_OK) throw new IllegalStateException("ffi_prep_cif failed: " + rc);
        return cif;
    }

    private static PointerBuffer argTypes(MemoryStack stack, FFIType... types) {
        PointerBuffer pb = stack.mallocPointer(types.length);
        for (int i = 0; i < types.length; i++) pb.put(i, types[i].address());
        pb.position(0).limit(types.length);
        return pb;
    }

    private static long addr(ByteBuffer b) { return MemoryUtil.memAddress(b); }
    private static long addr(FloatBuffer b) { return MemoryUtil.memAddress(b); }
    private static long addr(DoubleBuffer b) { return MemoryUtil.memAddress(b); }
    private static long addr(LongBuffer b) { return MemoryUtil.memAddress(b); }
    private static long addr(PointerBuffer b) { return MemoryUtil.memAddress(b); }

    // ------------------------------------------------------------------
    // 1. classifyBlock
    // ------------------------------------------------------------------

    /** 5-bit material id (0..31) for a block registry name ("minecraft:oak_leaves" or bare). */
    public int classifyBlock(String regName) {
        if (regName == null || regName.isEmpty()) return 0;
        if (available) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ensureThread(stack);
                byte[] utf8 = regName.getBytes(StandardCharsets.UTF_8);
                ByteBuffer sBuf = stack.malloc(utf8.length);
                sBuf.put(0, utf8);
                PointerBuffer sPtr = stack.mallocPointer(1).put(0, addr(sBuf));
                LongBuffer sLen = stack.mallocLong(1).put(0, (long) utf8.length);
                PointerBuffer args = stack.mallocPointer(2);
                args.put(0, addr(sPtr)).put(1, addr(sLen));
                args.position(0).limit(2);
                FFICIF cif = prepCif(stack, LibFFI.ffi_type_uint32,
                        argTypes(stack, LibFFI.ffi_type_pointer, LibFFI.ffi_type_uint64));
                ByteBuffer ret = stack.malloc(8).order(ByteOrder.nativeOrder());
                LibFFI.ffi_call(cif, fnClassifyBlock, ret, args);
                return ret.getInt(0) & 0x1F;
            } catch (Throwable ignored) {
                // fall through to Java classifier
            }
        }
        return classifyBlockJava(regName) & 0x1F;
    }

    /** Pure-Java fallback: exact port of block_ids.blood classify_block_name. */
    public static int classifyBlockJava(String name) {
        if (name == null || name.isEmpty()) return 0;
        String n = name.startsWith("minecraft:") ? name.substring(10) : name;
        if (n.equals("water") || n.equals("bubble_column") || n.equals("flowing_water")) return 1;
        if (n.equals("lava") || n.equals("magma_block") || n.equals("flowing_lava")) return 7;
        if (n.endsWith("_leaves") || n.equals("azalea") || n.equals("flowering_azalea")) return 2;
        if (n.equals("glowstone") || n.equals("shroomlight") || n.equals("jack_o_lantern")
                || n.equals("redstone_lamp") || n.equals("ochre_froglight")
                || n.equals("crying_obsidian") || n.equals("respawn_anchor")) return 9;
        if (n.equals("sea_lantern") || n.equals("beacon") || n.equals("conduit")
                || n.equals("soul_torch") || n.equals("soul_wall_torch") || n.equals("soul_lantern")
                || n.equals("soul_fire") || n.equals("soul_campfire") || n.equals("verdant_froglight")) return 10;
        if (n.equals("end_rod") || n.equals("pearlescent_froglight")) return 28;
        if (n.endsWith("_ore") || n.equals("ancient_debris")
                || (n.startsWith("raw_") && n.endsWith("_block"))) return 11;
        if (n.equals("ice") || n.equals("packed_ice") || n.equals("blue_ice") || n.equals("frosted_ice")) return 12;
        if (n.contains("glass")) return 13;
        if (n.equals("nether_portal") || n.equals("end_portal") || n.equals("end_gateway")) return 14;
        if (n.contains("iron") || n.contains("copper") || n.contains("quartz")
                || n.startsWith("gold_") || n.startsWith("waxed_")
                || n.startsWith("exposed_") || n.startsWith("weathered_") || n.startsWith("oxidized_")
                || n.equals("diamond_block") || n.equals("emerald_block")
                || n.equals("netherite_block") || n.equals("lapis_block")
                || n.contains("anvil") || n.contains("cauldron")
                || n.equals("chain") || n.contains("hopper")
                || n.equals("bell") || n.contains("lightning_rod")
                || n.equals("heavy_core")) return 15;
        if (n.equals("snow") || n.equals("snow_block") || n.equals("powder_snow")) return 18;
        if (n.equals("grass_block") || n.equals("moss_block") || n.equals("mycelium")
                || n.equals("podzol") || n.equals("rooted_dirt") || n.equals("dirt_path")
                || n.equals("dirt") || n.equals("coarse_dirt") || n.equals("farmland")) return 17;
        if (n.equals("redstone_wire") || n.equals("redstone_torch") || n.equals("redstone_wall_torch")
                || n.equals("repeater") || n.equals("comparator") || n.equals("redstone_block")) return 26;
        if (n.contains("sculk")) return 27;
        if (n.equals("kelp") || n.equals("kelp_plant") || n.equals("seagrass") || n.equals("tall_seagrass")
                || n.equals("sea_pickle") || n.equals("lily_pad") || n.contains("coral")) return 21;
        if (n.equals("slime_block") || n.equals("honey_block")) return 25;
        if (n.endsWith("_grass") || n.equals("fern") || n.equals("large_fern")
                || n.equals("dead_bush") || n.equals("bush") || n.equals("moss_carpet")
                || n.equals("pink_petals") || n.equals("spore_blossom") || n.contains("dripleaf")) return 3;
        if (n.equals("wheat") || n.equals("carrots") || n.equals("potatoes") || n.equals("beetroots")
                || n.equals("sugar_cane") || n.equals("bamboo") || n.equals("bamboo_sapling")
                || n.equals("nether_wart") || n.equals("sweet_berry_bush")
                || n.equals("melon_stem") || n.equals("pumpkin_stem")
                || n.equals("attached_melon_stem") || n.equals("attached_pumpkin_stem")
                || n.equals("cocoa") || n.equals("torchflower_crop") || n.equals("pitcher_crop")) return 5;
        if (n.endsWith("_sapling") || n.equals("mangrove_propagule")
                || n.equals("poppy") || n.equals("dandelion") || n.equals("allium")
                || n.equals("cornflower") || n.equals("wither_rose") || n.equals("torchflower")
                || n.equals("sunflower") || n.equals("lilac") || n.equals("rose_bush")
                || n.equals("peony") || n.equals("lily_of_the_valley")
                || n.contains("pitcher_plant")
                || n.endsWith("_orchid") || n.endsWith("_bluet")
                || n.endsWith("_tulip") || n.endsWith("_daisy")
                || n.equals("crimson_roots") || n.equals("warped_roots")
                || n.equals("nether_sprouts") || n.equals("crimson_fungus") || n.equals("warped_fungus")
                || n.contains("mushroom")) return 4;
        if (n.contains("vine") || n.contains("lichen") || n.equals("hanging_roots")) return 6;
        if (n.equals("torch") || n.endsWith("_torch")
                || n.equals("lantern") || n.endsWith("_lantern")
                || n.equals("campfire") || n.endsWith("_campfire")
                || n.equals("fire") || n.equals("candle") || n.endsWith("_candle")
                || n.equals("candle_cake")) return 8;
        if (n.contains("amethyst") || n.contains("prismarine")) return 22;
        if (n.contains("end_stone") || n.startsWith("purpur_")
                || n.equals("obsidian") || n.equals("bedrock")) return 23;
        if (n.contains("netherrack") || n.contains("nether_brick")
                || n.endsWith("_nylium") || n.equals("soul_sand") || n.equals("soul_soil")
                || n.equals("nether_wart_block") || n.equals("warped_wart_block")) return 24;
        if (n.equals("sand") || n.equals("red_sand") || n.endsWith("_sand")
                || n.contains("sandstone") || n.equals("gravel")) return 16;
        if (n.contains("terracotta") || n.contains("concrete")) return 30;
        if (n.equals("stone") || n.startsWith("stone_") || n.equals("deepslate")
                || n.equals("cobblestone") || n.equals("granite") || n.equals("diorite")
                || n.equals("andesite") || n.equals("tuff") || n.equals("basalt")
                || n.equals("blackstone") || n.equals("calcite") || n.equals("dripstone")
                || n.contains("cobblestone") || n.contains("deepslate")
                || n.contains("granite") || n.contains("diorite")
                || n.contains("andesite") || n.contains("tuff")
                || n.contains("basalt") || n.contains("blackstone")
                || n.contains("calcite") || n.contains("dripstone")
                || n.contains("brick")) return 20;
        if (n.endsWith("_log") || n.endsWith("_wood") || n.endsWith("_planks")
                || n.endsWith("_stem") || n.endsWith("_hyphae")
                || n.endsWith("_stairs") || n.endsWith("_slab")
                || n.endsWith("_fence") || n.endsWith("_fence_gate")
                || n.endsWith("_door") || n.endsWith("_trapdoor")
                || n.endsWith("_sign") || n.endsWith("_button")
                || n.endsWith("_pressure_plate")
                || n.startsWith("oak_") || n.startsWith("spruce_")
                || n.startsWith("birch_") || n.startsWith("jungle_")
                || n.startsWith("acacia_") || n.startsWith("dark_oak_")
                || n.startsWith("mangrove_") || n.startsWith("cherry_")
                || n.startsWith("bamboo_")) return 19;
        if (n.endsWith("_wool") || n.endsWith("_carpet") || n.endsWith("_bed")) return 29;
        if (n.equals("enchanting_table") || n.equals("ender_chest") || n.equals("brewing_stand")
                || n.equals("dragon_egg") || n.equals("trial_spawner") || n.equals("vault")) return 31;
        return 0;
    }

    // ------------------------------------------------------------------
    // 2. evalShadowMats
    // ------------------------------------------------------------------

    /**
     * Writes 64 floats (4 column-major 4x4 matrices in order: shadowModelView, shadowProjection,
     * shadowMatrix, shadowMatrixInverse). Always fills out64; returns true when native succeeded.
     */
    public boolean evalShadowMats(float sx, float sy, float sz, float rotDeg, float dist, float res,
                                  double cx, double cy, double cz, float[] out64) {
        if (out64 == null || out64.length < 64) return false;
        boolean ok = false;
        if (available) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ensureThread(stack);
                FloatBuffer s0 = stack.mallocFloat(1).put(0, sx);
                FloatBuffer s1 = stack.mallocFloat(1).put(0, sy);
                FloatBuffer s2 = stack.mallocFloat(1).put(0, sz);
                FloatBuffer s3 = stack.mallocFloat(1).put(0, rotDeg);
                FloatBuffer s4 = stack.mallocFloat(1).put(0, dist);
                FloatBuffer s5 = stack.mallocFloat(1).put(0, res);
                DoubleBuffer d0 = stack.mallocDouble(1).put(0, cx);
                DoubleBuffer d1 = stack.mallocDouble(1).put(0, cy);
                DoubleBuffer d2 = stack.mallocDouble(1).put(0, cz);
                ByteBuffer outBuf = stack.malloc(256).order(ByteOrder.LITTLE_ENDIAN);
                PointerBuffer outPtr = stack.mallocPointer(1).put(0, addr(outBuf));
                LongBuffer outLen = stack.mallocLong(1).put(0, 256L);
                PointerBuffer args = stack.mallocPointer(11);
                args.put(0, addr(s0)).put(1, addr(s1)).put(2, addr(s2)).put(3, addr(s3))
                        .put(4, addr(s4)).put(5, addr(s5))
                        .put(6, addr(d0)).put(7, addr(d1)).put(8, addr(d2))
                        .put(9, addr(outPtr)).put(10, addr(outLen));
                args.position(0).limit(11);
                FFICIF cif = prepCif(stack, LibFFI.ffi_type_sint64, argTypes(stack,
                        LibFFI.ffi_type_float, LibFFI.ffi_type_float, LibFFI.ffi_type_float,
                        LibFFI.ffi_type_float, LibFFI.ffi_type_float, LibFFI.ffi_type_float,
                        LibFFI.ffi_type_double, LibFFI.ffi_type_double, LibFFI.ffi_type_double,
                        LibFFI.ffi_type_pointer, LibFFI.ffi_type_uint64));
                ByteBuffer ret = stack.malloc(8).order(ByteOrder.nativeOrder());
                LibFFI.ffi_call(cif, fnEvalShadowMats, ret, args);
                if (ret.getLong(0) == 256L) {
                    for (int i = 0; i < 64; i++) out64[i] = outBuf.getFloat(i * 4);
                    ok = true;
                }
            } catch (Throwable ignored) {
                ok = false;
            }
        }
        if (!ok) fallbackShadowMats(sx, sy, sz, rotDeg, dist, res, cx, cy, cz, out64);
        return ok;
    }

    private static double bloodRound(double v) {
        return v >= 0.0 ? Math.floor(v + 0.5) : Math.ceil(v - 0.5);
    }

    /** Pure-Java fallback: exact port of mat4.blood build_shadow_matrices. */
    public static void fallbackShadowMats(float sx, float sy, float sz, float rotDeg, float dist, float res,
                                          double camX, double camY, double camZ, float[] out) {
        double lx = sx, ly = sy, lz = sz;
        double l2 = lx * lx + ly * ly + lz * lz;
        if (!(l2 > 1.0e-30) || !Double.isFinite(l2)) {
            lx = 0.0; ly = 1.0; lz = 0.0;
        } else {
            double inv = 1.0 / Math.sqrt(l2);
            lx *= inv; ly *= inv; lz *= inv;
        }
        double rx, ry, rz, ux, uy, uz;
        if (1.0 + lz > 1.0e-6) {
            double invW = 1.0 / (1.0 + lz);
            rx = lz + ly * ly * invW;
            ry = -lx * ly * invW;
            rz = -lx;
            ux = -lx * ly * invW;
            uy = lz + lx * lx * invW;
            uz = -ly;
        } else {
            rx = 1.0; ry = 0.0; rz = 0.0;
            ux = 0.0; uy = -1.0; uz = 0.0;
        }
        double roll = Math.toRadians(rotDeg);
        double cr = Math.cos(roll), sr = Math.sin(roll);
        double r0x = rx * cr + ux * sr, r0y = ry * cr + uy * sr, r0z = rz * cr + uz * sr;
        double u0x = -rx * sr + ux * cr, u0y = -ry * sr + uy * cr, u0z = -rz * sr + uz * cr;
        float bx = (float) lx, by = (float) ly, bz = (float) lz;
        float rX = (float) r0x, rY = (float) r0y, rZ = (float) r0z;
        float uX = (float) u0x, uY = (float) u0y, uZ = (float) u0z;
        // Column-major [shadowModelView] (same layout as mat4.blood M4 fields m0..m15)
        float[] mv = {
                rX, uX, bx, 0f,
                rY, uY, by, 0f,
                rZ, uZ, bz, 0f,
                0f, 0f, 0f, 1f
        };
        double d64 = (dist > 0.0f && Float.isFinite(dist)) ? dist : 1.0;
        double res64 = (res >= 1.0f && Float.isFinite(res)) ? res : 1.0;
        double texel = (2.0 * d64) / res64;
        double sxc = (double) rX * camX + (double) rY * camY + (double) rZ * camZ;
        double syc = (double) uX * camX + (double) uY * camY + (double) uZ * camZ;
        float dx = (float) (sxc - bloodRound(sxc / texel) * texel);
        float dy = (float) (syc - bloodRound(syc / texel) * texel);
        float d32 = (float) d64;
        float l = -d32 - dx, r = d32 - dx, b = -d32 - dy, t = d32 - dy, n = -d32, f = d32;
        float rl = r - l, tb = t - b, fnv = f - n;
        float[] proj = {
                2f / rl, 0f, 0f, 0f,
                0f, 2f / tb, 0f, 0f,
                0f, 0f, -2f / fnv, 0f,
                -(r + l) / rl, -(t + b) / tb, -(f + n) / fnv, 1f
        };
        float[] mat = mul4(proj, mv);
        float[] inv = new float[16];
        try {
            org.joml.Matrix4f m = new org.joml.Matrix4f().set(mat);
            m.invert();
            m.get(inv);
        } catch (Throwable t2) {
            System.arraycopy(identity4(), 0, inv, 0, 16);
        }
        System.arraycopy(mv, 0, out, 0, 16);
        System.arraycopy(proj, 0, out, 16, 16);
        System.arraycopy(mat, 0, out, 32, 16);
        System.arraycopy(inv, 0, out, 48, 16);
    }

    private static float[] identity4() {
        return new float[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
    }

    /** Column-major matrix product a * b (identical to mat4.blood m4_mul). */
    public static float[] mul4(float[] a, float[] b) {
        float[] o = new float[16];
        for (int c = 0; c < 4; c++) {
            for (int r = 0; r < 4; r++) {
                float s = 0f;
                for (int k = 0; k < 4; k++) s += a[k * 4 + r] * b[c * 4 + k];
                o[c * 4 + r] = s;
            }
        }
        return o;
    }

    // ------------------------------------------------------------------
    // 3. planFrame
    // ------------------------------------------------------------------

    /**
     * Writes 16 little-endian 32-bit plan words (64-byte FramePlan) into out16.
     * Returns true when native succeeded; out16 is always filled (Java fallback).
     */
    public boolean planFrame(int profile, int w, int h, int dim, float shadowStrength, boolean isVanilla, int[] out16) {
        if (out16 == null || out16.length < 16) return false;
        boolean ok = false;
        if (available) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ensureThread(stack);
                ByteBuffer profileSlot = stack.malloc(4).order(ByteOrder.nativeOrder()).putInt(0, profile);
                ByteBuffer wSlot = stack.malloc(4).order(ByteOrder.nativeOrder()).putInt(0, w);
                ByteBuffer hSlot = stack.malloc(4).order(ByteOrder.nativeOrder()).putInt(0, h);
                ByteBuffer dimSlot = stack.malloc(4).order(ByteOrder.nativeOrder()).putInt(0, dim);
                FloatBuffer strSlot = stack.mallocFloat(1).put(0, shadowStrength);
                ByteBuffer vanillaSlot = stack.malloc(4).order(ByteOrder.nativeOrder()).putInt(0, isVanilla ? 1 : 0);
                ByteBuffer outBuf = stack.malloc(64).order(ByteOrder.LITTLE_ENDIAN);
                PointerBuffer outPtr = stack.mallocPointer(1).put(0, addr(outBuf));
                LongBuffer outLen = stack.mallocLong(1).put(0, 64L);
                PointerBuffer args = stack.mallocPointer(8);
                args.put(0, addr(profileSlot)).put(1, addr(wSlot)).put(2, addr(hSlot)).put(3, addr(dimSlot))
                        .put(4, addr(strSlot)).put(5, addr(vanillaSlot)).put(6, addr(outPtr)).put(7, addr(outLen));
                args.position(0).limit(8);
                FFICIF cif = prepCif(stack, LibFFI.ffi_type_sint64, argTypes(stack,
                        LibFFI.ffi_type_uint32, LibFFI.ffi_type_uint32, LibFFI.ffi_type_uint32,
                        LibFFI.ffi_type_sint32, LibFFI.ffi_type_float, LibFFI.ffi_type_uint32,
                        LibFFI.ffi_type_pointer, LibFFI.ffi_type_uint64));
                ByteBuffer ret = stack.malloc(8).order(ByteOrder.nativeOrder());
                LibFFI.ffi_call(cif, fnPlanFrame, ret, args);
                if (ret.getLong(0) == 64L) {
                    for (int i = 0; i < 16; i++) out16[i] = outBuf.getInt(i * 4);
                    ok = true;
                }
            } catch (Throwable ignored) {
                ok = false;
            }
        }
        if (!ok) fallbackPlan(profile, w, h, dim, shadowStrength, isVanilla, out16);
        return ok;
    }

    private static int fbits(float f) { return Float.floatToRawIntBits(f); }

    private static int gbufferScale(int w, int h) {
        return (w > 1920 || h > 1920) ? 75 : 100;
    }

    /** Pure-Java fallback: exact scheduler.blood profile table. */
    public static void fallbackPlan(int profile, int w, int h, int dim, float shadowStrength, boolean isVanilla, int[] o) {
        java.util.Arrays.fill(o, 0, 16, 0);
        if (isVanilla) return;
        int tier = (profile > 4 || profile < 0) ? 1 : profile;
        int shadowOk = (dim == 0 && shadowStrength > 0f) ? 1 : 0;
        switch (tier) {
            case 0 -> {
                o[0] = 0;
                o[8] = gbufferScale(w, h);
                o[13] = 1;
                o[14] = 1;
            }
            case 2 -> {
                o[0] = 2; o[1] = 1536; o[2] = fbits(128.0f); o[3] = shadowOk; o[4] = 0; o[5] = 8;
                o[6] = fbits(0.85f); o[7] = fbits(0.045f); o[8] = 100; o[9] = 2; o[10] = 6;
                o[11] = 8; o[12] = 6; o[13] = 1; o[14] = 1; o[15] = 1;
            }
            case 3 -> {
                o[0] = 3; o[1] = 2048; o[2] = fbits(160.0f); o[3] = shadowOk; o[4] = 1; o[5] = 12;
                o[6] = fbits(0.86f); o[7] = fbits(0.035f); o[8] = 100; o[9] = 3; o[10] = 8;
                o[11] = 12; o[12] = 8; o[13] = 1; o[14] = 1; o[15] = 1;
            }
            case 4 -> {
                o[0] = 4; o[1] = 4096; o[2] = fbits(256.0f); o[3] = shadowOk; o[4] = 1; o[5] = 16;
                o[6] = fbits(0.88f); o[7] = fbits(0.02f); o[8] = 100; o[9] = 3; o[10] = 12;
                o[11] = 16; o[12] = 12; o[13] = 1; o[14] = 1; o[15] = 1;
            }
            default -> {
                o[0] = 1; o[1] = 1024; o[2] = fbits(96.0f); o[3] = shadowOk; o[4] = 0; o[5] = 1;
                o[6] = fbits(0.82f); o[7] = fbits(0.06f); o[8] = gbufferScale(w, h); o[9] = 2;
                o[10] = 0; o[11] = 4; o[12] = 0; o[13] = 1; o[14] = 1; o[15] = 0;
            }
        }
    }

    // ------------------------------------------------------------------
    // 4. patchGlsl
    // ------------------------------------------------------------------

    /** Returns patched GLSL 410/330 source, or null on failure/unavailable. */
    public String patchGlsl(String src, boolean isVertex, boolean isSodium) {
        if (!available || src == null) return null;
        ByteBuffer srcBuf = null;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ensureThread(stack);
            byte[] utf8 = src.getBytes(StandardCharsets.UTF_8);
            srcBuf = MemoryUtil.memAlloc(utf8.length);
            srcBuf.put(0, utf8);
            PointerBuffer srcPtr = stack.mallocPointer(1).put(0, addr(srcBuf));
            LongBuffer srcLen = stack.mallocLong(1).put(0, (long) utf8.length);
            ByteBuffer isV = stack.malloc(4).order(ByteOrder.nativeOrder()).putInt(0, isVertex ? 1 : 0);
            ByteBuffer isS = stack.malloc(4).order(ByteOrder.nativeOrder()).putInt(0, isSodium ? 1 : 0);
            PointerBuffer outPtr = stack.mallocPointer(1).put(0, 0L);
            LongBuffer outLen = stack.mallocLong(1).put(0, 0L);
            PointerBuffer args = stack.mallocPointer(6);
            args.put(0, addr(srcPtr)).put(1, addr(srcLen)).put(2, addr(isV)).put(3, addr(isS))
                    .put(4, addr(outPtr)).put(5, addr(outLen));
            args.position(0).limit(6);
            FFICIF cif = prepCif(stack, LibFFI.ffi_type_sint64, argTypes(stack,
                    LibFFI.ffi_type_pointer, LibFFI.ffi_type_uint64, LibFFI.ffi_type_uint32,
                    LibFFI.ffi_type_uint32, LibFFI.ffi_type_pointer, LibFFI.ffi_type_uint64));
            ByteBuffer ret = stack.malloc(8).order(ByteOrder.nativeOrder());
            LibFFI.ffi_call(cif, fnPatchGlsl, ret, args);
            long total = ret.getLong(0);
            if (total <= 0L || total > (64L << 20)) return null;
            ByteBuffer out = MemoryUtil.memAlloc((int) total);
            try {
                outPtr.put(0, addr(out));
                outLen.put(0, total);
                LibFFI.ffi_call(cif, fnPatchGlsl, ret, args);
                long n = ret.getLong(0);
                if (n <= 0L) return null;
                int copy = (int) Math.min(n, total);
                byte[] bytes = new byte[copy];
                out.get(0, bytes);
                return new String(bytes, StandardCharsets.UTF_8);
            } finally {
                MemoryUtil.memFree(out);
            }
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (srcBuf != null) MemoryUtil.memFree(srcBuf);
        }
    }

    // ------------------------------------------------------------------
    // 5. parseProps
    // ------------------------------------------------------------------

    /** Parses shaders.properties into JSON, or null on failure/unavailable. */
    public String parseProps(String src) {
        if (!available || src == null) return null;
        ByteBuffer srcBuf = null;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ensureThread(stack);
            byte[] utf8 = src.getBytes(StandardCharsets.UTF_8);
            srcBuf = MemoryUtil.memAlloc(utf8.length);
            srcBuf.put(0, utf8);
            PointerBuffer srcPtr = stack.mallocPointer(1).put(0, addr(srcBuf));
            LongBuffer srcLen = stack.mallocLong(1).put(0, (long) utf8.length);
            PointerBuffer outPtr = stack.mallocPointer(1).put(0, 0L);
            LongBuffer outLen = stack.mallocLong(1).put(0, 0L);
            PointerBuffer args = stack.mallocPointer(4);
            args.put(0, addr(srcPtr)).put(1, addr(srcLen)).put(2, addr(outPtr)).put(3, addr(outLen));
            args.position(0).limit(4);
            FFICIF cif = prepCif(stack, LibFFI.ffi_type_sint64, argTypes(stack,
                    LibFFI.ffi_type_pointer, LibFFI.ffi_type_uint64, LibFFI.ffi_type_pointer, LibFFI.ffi_type_uint64));
            ByteBuffer ret = stack.malloc(8).order(ByteOrder.nativeOrder());
            LibFFI.ffi_call(cif, fnParseProps, ret, args);
            long total = ret.getLong(0);
            if (total <= 0L || total > (16L << 20)) return null;
            ByteBuffer out = MemoryUtil.memAlloc((int) total);
            try {
                outPtr.put(0, addr(out));
                outLen.put(0, total);
                LibFFI.ffi_call(cif, fnParseProps, ret, args);
                long n = ret.getLong(0);
                if (n <= 0L) return null;
                int copy = (int) Math.min(n, total);
                byte[] bytes = new byte[copy];
                out.get(0, bytes);
                return new String(bytes, StandardCharsets.UTF_8);
            } finally {
                MemoryUtil.memFree(out);
            }
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (srcBuf != null) MemoryUtil.memFree(srcBuf);
        }
    }

    // ------------------------------------------------------------------
    // 6. v2Version
    // ------------------------------------------------------------------

    public int v2Version() {
        if (!available) return 2;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ensureThread(stack);
            FFICIF cif = prepCif(stack, LibFFI.ffi_type_uint32, null);
            ByteBuffer ret = stack.malloc(8).order(ByteOrder.nativeOrder());
            LibFFI.ffi_call(cif, fnV2Version, ret, null);
            return ret.getInt(0);
        } catch (Throwable ignored) {
            return 2;
        }
    }

    // ------------------------------------------------------------------
    // 7. Forward+ shader emitter (bshader_emit_forward_shader)
    // ------------------------------------------------------------------

    private static final String[] FORWARD_SHADER_FILES = {
            "sodium_forward.vsh", "sodium_forward.fsh",
            "sodium_water_forward.vsh", "sodium_water_forward.fsh",
            "sky_dome.vsh", "sky_dome.fsh"
    };

    public static String forwardShaderName(int kind) {
        return (kind >= 0 && kind < FORWARD_SHADER_FILES.length) ? FORWARD_SHADER_FILES[kind] : null;
    }

    /**
     * Emits one of the six forward+ GLSL sources (0..5: sodium_forward.vsh/.fsh,
     * sodium_water_forward.vsh/.fsh, sky_dome.vsh/.fsh). Uses a (NULL, 0) sizing probe on the
     * native export, then falls back to the packaged classpath / disk copy when unavailable.
     */
    public String emitForwardShader(int kind) {
        String file = forwardShaderName(kind);
        if (available && fnEmitForwardShader != 0L) {
            ByteBuffer out = null;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ensureThread(stack);
                ByteBuffer kindSlot = stack.malloc(4).order(ByteOrder.nativeOrder()).putInt(0, kind);
                PointerBuffer outPtr = stack.mallocPointer(1).put(0, 0L);
                LongBuffer outLen = stack.mallocLong(1).put(0, 0L);
                PointerBuffer args = stack.mallocPointer(3);
                args.put(0, addr(kindSlot)).put(1, addr(outPtr)).put(2, addr(outLen));
                args.position(0).limit(3);
                FFICIF cif = prepCif(stack, LibFFI.ffi_type_sint64, argTypes(stack,
                        LibFFI.ffi_type_uint32, LibFFI.ffi_type_pointer, LibFFI.ffi_type_uint64));
                ByteBuffer ret = stack.malloc(8).order(ByteOrder.nativeOrder());
                // Sizing probe with (NULL, 0).
                LibFFI.ffi_call(cif, fnEmitForwardShader, ret, args);
                long total = ret.getLong(0);
                if (total > 0L && total <= (64L << 20)) {
                    out = MemoryUtil.memAlloc((int) total);
                    outPtr.put(0, addr(out));
                    outLen.put(0, total);
                    LibFFI.ffi_call(cif, fnEmitForwardShader, ret, args);
                    long n = ret.getLong(0);
                    if (n > 0L) {
                        int copy = (int) Math.min(n, total);
                        byte[] bytes = new byte[copy];
                        out.get(0, bytes);
                        return new String(bytes, StandardCharsets.UTF_8);
                    }
                }
            } catch (Throwable ignored) {
                // fall through to Java/disk fallback
            } finally {
                if (out != null) MemoryUtil.memFree(out);
            }
        }
        return readForwardFallback(file);
    }

    private static String readForwardFallback(String file) {
        if (file == null) return null;
        byte[] res = readResource("/assets/bloodstream/shaders-fwd/" + file);
        if (res != null) return new String(res, StandardCharsets.UTF_8);
        List<Path> dirs = new ArrayList<>();
        String explicit = System.getProperty("bloodstream.shadersFwdDir", System.getenv("BLOODSTREAM_SHADERS_FWD"));
        if (explicit != null && !explicit.isBlank()) dirs.add(Path.of(explicit));
        Path cwd = Path.of(System.getProperty("user.dir", ".")).toAbsolutePath();
        dirs.add(cwd.resolve("bloodstream-atlas").resolve("shaders-fwd"));
        dirs.add(cwd.resolve("bench").resolve("mc-run").resolve("bloodstream-atlas").resolve("shaders-fwd"));
        dirs.add(cwd.resolve("shaders-fwd"));
        dirs.add(cwd.resolve("..").resolve("..").resolve("shaders-fwd"));
        for (Path d : dirs) {
            try {
                Path p = d.resolve(file).normalize();
                if (Files.isRegularFile(p)) return Files.readString(p, StandardCharsets.UTF_8);
            } catch (Throwable ignored) {
                // skip malformed path
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 8. Shadow cache policy (bshader_should_refresh_shadow)
    // ------------------------------------------------------------------

    /** Returns 0 = reuse cached shadow map, 1 = refresh, 2 = skip (Nether/End/underground). */
    public int shouldRefreshShadow(int mode, int valid, int dirty, int frameIdx, int lastFrame, int dim,
                                   int eyeSkyLight, double camY, int shadowRes, int cachedRes,
                                   double dx, double dy, double dz, float dSun) {
        if (available && fnShouldRefreshShadow != 0L) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ensureThread(stack);
                ByteBuffer a0 = stack.malloc(4).order(ByteOrder.nativeOrder()).putInt(0, mode);
                ByteBuffer a1 = stack.malloc(4).order(ByteOrder.nativeOrder()).putInt(0, valid);
                ByteBuffer a2 = stack.malloc(4).order(ByteOrder.nativeOrder()).putInt(0, dirty);
                ByteBuffer a3 = stack.malloc(4).order(ByteOrder.nativeOrder()).putInt(0, frameIdx);
                ByteBuffer a4 = stack.malloc(4).order(ByteOrder.nativeOrder()).putInt(0, lastFrame);
                ByteBuffer a5 = stack.malloc(4).order(ByteOrder.nativeOrder()).putInt(0, dim);
                ByteBuffer a6 = stack.malloc(4).order(ByteOrder.nativeOrder()).putInt(0, eyeSkyLight);
                DoubleBuffer a7 = stack.mallocDouble(1).put(0, camY);
                ByteBuffer a8 = stack.malloc(4).order(ByteOrder.nativeOrder()).putInt(0, shadowRes);
                ByteBuffer a9 = stack.malloc(4).order(ByteOrder.nativeOrder()).putInt(0, cachedRes);
                DoubleBuffer a10 = stack.mallocDouble(1).put(0, dx);
                DoubleBuffer a11 = stack.mallocDouble(1).put(0, dy);
                DoubleBuffer a12 = stack.mallocDouble(1).put(0, dz);
                FloatBuffer a13 = stack.mallocFloat(1).put(0, dSun);
                PointerBuffer args = stack.mallocPointer(14);
                args.put(0, addr(a0)).put(1, addr(a1)).put(2, addr(a2)).put(3, addr(a3))
                        .put(4, addr(a4)).put(5, addr(a5)).put(6, addr(a6)).put(7, addr(a7))
                        .put(8, addr(a8)).put(9, addr(a9)).put(10, addr(a10)).put(11, addr(a11))
                        .put(12, addr(a12)).put(13, addr(a13));
                args.position(0).limit(14);
                FFICIF cif = prepCif(stack, LibFFI.ffi_type_uint32, argTypes(stack,
                        LibFFI.ffi_type_uint32, LibFFI.ffi_type_uint32, LibFFI.ffi_type_uint32,
                        LibFFI.ffi_type_uint32, LibFFI.ffi_type_uint32, LibFFI.ffi_type_sint32,
                        LibFFI.ffi_type_uint32, LibFFI.ffi_type_double, LibFFI.ffi_type_uint32,
                        LibFFI.ffi_type_uint32, LibFFI.ffi_type_double, LibFFI.ffi_type_double,
                        LibFFI.ffi_type_double, LibFFI.ffi_type_float));
                ByteBuffer ret = stack.malloc(8).order(ByteOrder.nativeOrder());
                LibFFI.ffi_call(cif, fnShouldRefreshShadow, ret, args);
                return ret.getInt(0);
            } catch (Throwable ignored) {
                // fall through to Java port
            }
        }
        return fallbackShouldRefreshShadow(mode, valid, dirty, frameIdx, lastFrame, dim, eyeSkyLight, camY,
                shadowRes, cachedRes, dx, dy, dz, dSun);
    }

    /** Pure-Java fallback: exact port of ubo_build.blood should_refresh_shadow. */
    public static int fallbackShouldRefreshShadow(int mode, int shadowValid, int chunkDirty, int frameIdx,
                                                  int lastFrame, int dim, int eyeSkyLight, double camY,
                                                  int shadowRes, int cachedRes, double dx, double dy, double dz,
                                                  float dSun) {
        if (dim != 0) return 2;
        if (eyeSkyLight == 0 && camY < 0.0) return 2;
        if (shadowRes == 0) return 0;
        if (shadowValid == 0) return 1;
        if (shadowRes != cachedRes) return 1;
        if (chunkDirty != 0) return 1;
        if (frameIdx == lastFrame) return 0;
        if (Integer.compareUnsigned(frameIdx, lastFrame) < 0) return 1;
        if (Math.abs(dx) >= 4.0 || Math.abs(dy) >= 4.0 || Math.abs(dz) >= 4.0) return 1;
        if (Math.abs(dSun) > 0.002f) return 1;
        if (mode == 1) return 1;
        if (mode >= 2) {
            int since = frameIdx - lastFrame;
            if (Integer.compareUnsigned(since, mode) >= 0) return 1;
        }
        return 0;
    }

    // ------------------------------------------------------------------
    // 9. Transition easing (bshader_ease_transition)
    // ------------------------------------------------------------------

    public float easeTransition(float elapsedSec, float durationSec, int mode) {
        if (available && fnEaseTransition != 0L) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ensureThread(stack);
                FloatBuffer a0 = stack.mallocFloat(1).put(0, elapsedSec);
                FloatBuffer a1 = stack.mallocFloat(1).put(0, durationSec);
                ByteBuffer a2 = stack.malloc(4).order(ByteOrder.nativeOrder()).putInt(0, mode);
                PointerBuffer args = stack.mallocPointer(3);
                args.put(0, addr(a0)).put(1, addr(a1)).put(2, addr(a2));
                args.position(0).limit(3);
                FFICIF cif = prepCif(stack, LibFFI.ffi_type_float, argTypes(stack,
                        LibFFI.ffi_type_float, LibFFI.ffi_type_float, LibFFI.ffi_type_uint32));
                ByteBuffer ret = stack.malloc(8).order(ByteOrder.nativeOrder());
                LibFFI.ffi_call(cif, fnEaseTransition, ret, args);
                return ret.getFloat(0);
            } catch (Throwable ignored) {
                // fall through to Java port
            }
        }
        return fallbackEaseTransition(elapsedSec, durationSec, mode);
    }

    /** Pure-Java fallback: exact port of ubo_build.blood ease_transition. */
    public static float fallbackEaseTransition(float elapsedSec, float durationSec, int mode) {
        if (mode == 0) return 1.0f;
        if (durationSec <= 0.0f) return 1.0f;
        float t = elapsedSec / durationSec;
        if (t < 0.0f) t = 0.0f;
        if (t > 1.0f) t = 1.0f;
        float inv = 1.0f - t;
        return 1.0f - inv * inv * inv;
    }

    // ------------------------------------------------------------------
    // 10. World-locked shadow matrix (bshader_eval_world_locked_shadow)
    // ------------------------------------------------------------------

    /**
     * Writes cachedMat16 * T(dx, dy, dz) (column-major) into outMat16.
     * Returns true when the native export succeeded; outMat16 is always filled.
     */
    public boolean evalWorldLockedShadow(float[] cachedMat16, float dx, float dy, float dz, float[] outMat16) {
        if (outMat16 == null || outMat16.length < 16) return false;
        boolean ok = false;
        if (available && fnEvalWorldLockedShadow != 0L && cachedMat16 != null && cachedMat16.length >= 16) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ensureThread(stack);
                ByteBuffer inBuf = stack.malloc(64).order(ByteOrder.LITTLE_ENDIAN);
                for (int i = 0; i < 16; i++) inBuf.putFloat(i * 4, cachedMat16[i]);
                PointerBuffer inPtr = stack.mallocPointer(1).put(0, addr(inBuf));
                LongBuffer inLen = stack.mallocLong(1).put(0, 64L);
                FloatBuffer dxS = stack.mallocFloat(1).put(0, dx);
                FloatBuffer dyS = stack.mallocFloat(1).put(0, dy);
                FloatBuffer dzS = stack.mallocFloat(1).put(0, dz);
                ByteBuffer outBuf = stack.malloc(64).order(ByteOrder.LITTLE_ENDIAN);
                PointerBuffer outPtr = stack.mallocPointer(1).put(0, addr(outBuf));
                LongBuffer outLen = stack.mallocLong(1).put(0, 64L);
                PointerBuffer args = stack.mallocPointer(7);
                args.put(0, addr(inPtr)).put(1, addr(inLen))
                        .put(2, addr(dxS)).put(3, addr(dyS)).put(4, addr(dzS))
                        .put(5, addr(outPtr)).put(6, addr(outLen));
                args.position(0).limit(7);
                FFICIF cif = prepCif(stack, LibFFI.ffi_type_uint64, argTypes(stack,
                        LibFFI.ffi_type_pointer, LibFFI.ffi_type_uint64,
                        LibFFI.ffi_type_float, LibFFI.ffi_type_float, LibFFI.ffi_type_float,
                        LibFFI.ffi_type_pointer, LibFFI.ffi_type_uint64));
                ByteBuffer ret = stack.malloc(8).order(ByteOrder.nativeOrder());
                LibFFI.ffi_call(cif, fnEvalWorldLockedShadow, ret, args);
                if (ret.getLong(0) == 64L) {
                    for (int i = 0; i < 16; i++) outMat16[i] = outBuf.getFloat(i * 4);
                    ok = true;
                }
            } catch (Throwable ignored) {
                ok = false;
            }
        }
        if (!ok) {
            if (cachedMat16 == null || cachedMat16.length < 16) {
                java.util.Arrays.fill(outMat16, 0f);
                outMat16[0] = outMat16[5] = outMat16[10] = outMat16[15] = 1f;
                return false;
            }
            System.arraycopy(cachedMat16, 0, outMat16, 0, 16);
            for (int r = 0; r < 4; r++) {
                outMat16[12 + r] = cachedMat16[r] * dx + cachedMat16[4 + r] * dy
                        + cachedMat16[8 + r] * dz + cachedMat16[12 + r];
            }
        }
        return ok;
    }
}
