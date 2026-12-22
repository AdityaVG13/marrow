package com.marrow.hostcore;

import com.marrow.hostcore.ShaderGbufferBridge.GlCallbacks;
import com.marrow.hostcore.VanillaRegistryCatalog.CatalogEntry;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pure Java 8 unit tests for {@link HostCoreRuntime}, {@link ItemDef88}, and
 * {@link ProxyItemFactory} covering N2 cumulative {@code baseDefIndex}, 1.7.10
 * {@code gl_loader == 0} font missing diagnostics and stale-glyph clearing, N8 depth snapshot FBO
 * and shader frame boundary helpers, {@link VanillaRegistryCatalog} publishing and deduplication,
 * and {@code portBusBridge()} / {@code shaderGbufferBridge()} getters.
 */
public final class HostCoreRuntimeTest {
    private static int passed;

    private HostCoreRuntimeTest() {}

    /** Runs all HostCoreRuntime unit tests and exits cleanly on success. */
    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("marrow-hc-rt-test-");
        try {
            testN2CumulativeBaseDefIndex(tmp);
            testFontsMissingGate17AndStaleClear(tmp);
            testN8DepthSnapshotAndShaderFrameHelpers(tmp);
            testPublishVanillaCatalogDedupAndReload(tmp);
            testPortBusBridgeGetterAndRefresh(tmp);
            System.out.println("[HostCoreRuntimeTest] PASS (" + passed + " checks)");
        } finally {
            deleteRecursive(tmp);
        }
    }

    // -------------------------------------------------------------------------
    // 1. N2 cumulative baseDefIndex across multiple MCNT sections
    // -------------------------------------------------------------------------

    private static void testN2CumulativeBaseDefIndex(Path tmp) throws Exception {
        ProxyItemFactory.resetRuntimeStateForTest();
        try {
            byte[] sec1 = buildMcnt(new String[] { "alpha:a", "alpha:b" });
            byte[] sec2 = buildMcnt(new String[] { "beta:c", "beta:d", "beta:e" });

            ItemDef88[] d1 = ItemDef88.decodeTableFromMcnt(sec1);
            checkEq(2, d1.length, "sec1 count");
            checkEq(0, d1[0].defId, "sec1[0] defId 0");
            checkEq(1, d1[1].defId, "sec1[1] defId 1");

            ItemDef88[] d2 = ItemDef88.decodeTableFromMcnt(sec2, d1.length);
            checkEq(3, d2.length, "sec2 count");
            checkEq(2, d2[0].defId, "sec2[0] defId 2");
            checkEq(3, d2[1].defId, "sec2[1] defId 3");
            checkEq(4, d2[2].defId, "sec2[2] defId 4");
            checkEq("beta:c", d2[0].id, "sec2[0] id");

            expectIllegalArg(new Runnable() {
                @Override public void run() { ItemDef88.decodeTableFromMcnt(new byte[320], -1); }
            }, "negative baseDefIndex rejected");
            expectIllegalArg(new Runnable() {
                @Override public void run() { ItemDef88.decodeTableFromMcnt(buildMcnt(new String[] { "x:y", "x:z" }), Integer.MAX_VALUE); }
            }, "overflow baseDefIndex rejected");

            // ProxyItemFactory registerItemDef / registerItemDefs overloads.
            ProxyItemFactory.clearItemDefs();
            ItemDef88[] d2Zero = ItemDef88.decodeTableFromMcnt(sec2);
            ProxyItemFactory.registerItemDef(d1[0]);
            ProxyItemFactory.registerItemDef(d1[1], 0);
            ProxyItemFactory.registerItemDef(d2Zero[0], 2);
            checkEq("alpha:a", ProxyItemFactory.getItemDef(0).id, "index 0 preserved");
            checkEq("alpha:b", ProxyItemFactory.getItemDef(1).id, "index 1 preserved");
            checkEq("beta:c", ProxyItemFactory.getItemDef(2).id, "index 2 offset without overwriting 0");
            checkEq(2, ProxyItemFactory.getItemDef(2).defId, "rebased defId stored");

            ProxyItemFactory.clearItemDefs();
            int next1 = ProxyItemFactory.registerItemDefs(d1, 0);
            checkEq(2, next1, "registerItemDefs returns 2");
            int next2 = ProxyItemFactory.registerItemDefs(d2Zero, next1);
            checkEq(5, next2, "registerItemDefs returns 5");
            for (int i = 0; i < 5; i++) {
                ItemDef88 got = ProxyItemFactory.getItemDef(i);
                check(got != null, "ProxyItemFactory has defId " + i);
                checkEq(i, got.defId, "ProxyItemFactory defId matches " + i);
            }
            expectIllegalArg(new Runnable() {
                @Override public void run() { ProxyItemFactory.registerItemDef(ItemDef88.decodeTableFromMcnt(buildMcnt(new String[] { "a:b" }))[0], -1); }
            }, "ProxyItemFactory negative baseDefIndex rejected");
            expectIllegalArg(new Runnable() {
                @Override public void run() {
                    ItemDef88 standalone = new ItemDef88(-1, "a:b", 1L, 0, 0, 1, 0, 0, 0, 0, 0, 0,
                        0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0f, 0, 0L, 0, 0, 0, 0);
                    ProxyItemFactory.registerItemDef(standalone, 1);
                }
            }, "ProxyItemFactory negative defId with positive baseDefIndex rejected");

            // HostCoreRuntime.loadContentDefsFromMountedClots reads 2+ unmerged .clot files with cumulative offsets.
            Path clot1 = tmp.resolve("alpha.clot");
            Path clot2 = tmp.resolve("beta.clot");
            Files.write(clot1, buildClotWithMcnt(sec1));
            Files.write(clot2, buildClotWithMcnt(sec2));
            MockBackend backend = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("n2-game"), HostAbi.MC_1_21_1, true, false, false);
            try {
                ProxyItemFactory.clearItemDefs();
                checkEq(2, rt.mountClots(Arrays.asList(clot1, clot2)), "mounted 2 clots");
                check(rt.ensureContentLoaded(), "ensureContentLoaded true");
                ItemDef88[] all = rt.itemDefs();
                checkEq(5, all.length, "all 5 items loaded across 2 unmerged clots");
                String[] want = { "alpha:a", "alpha:b", "beta:c", "beta:d", "beta:e" };
                for (int i = 0; i < want.length; i++) {
                    checkEq(i, all[i].defId, "all[" + i + "].defId");
                    checkEq(want[i], all[i].id, "all[" + i + "].id");
                    checkEq(want[i], ProxyItemFactory.getItemDef(i).id, "proxy[" + i + "].id");
                }

                // Direct loadContentDefs(sec, baseDefIndex) and loadItemDefs(defs, baseDefIndex).
                int b1 = rt.loadContentDefs(sec1, 0);
                checkEq(2, b1, "loadContentDefs sec1 returns 2");
                int b2 = rt.loadContentDefs(sec2, b1);
                checkEq(5, b2, "loadContentDefs sec2 returns 5");
                checkEq(5, rt.itemDefs().length, "5 defs after sequential loadContentDefs");

                int b3 = rt.loadItemDefs(d2Zero, 0);
                checkEq(3, b3, "loadItemDefs base 0 returns 3");
                int b4 = rt.loadItemDefs(d1, b3);
                checkEq(5, b4, "loadItemDefs base 3 returns 5");
                checkEq(3, rt.itemDefs()[3].defId, "appended d1[0] shifted to 3");
                checkEq("alpha:a", ProxyItemFactory.getItemDef(3).id, "proxy[3] is alpha:a");
            } finally {
                rt.shutdown();
            }
        } finally {
            ProxyItemFactory.resetRuntimeStateForTest();
        }
    }

    // -------------------------------------------------------------------------
    // 2. Fonts: 1.7.10 gl_loader == 0 MC_FONT_MISSING + reload stale clear
    // -------------------------------------------------------------------------

    private static void testFontsMissingGate17AndStaleClear(Path tmp) throws Exception {
        // Case A: init(0L) without client -> no MC_FONT_MISSING; then setClientInstance -> logs MC_FONT_MISSING.
        MockBackend b1 = new MockBackend();
        HostCoreRuntime rt17 = new HostCoreRuntime(b1, tmp.resolve("f17-a"), HostAbi.MC_1_7_10, true, false, false);
        try {
            rt17.init(0L);
            checkEq(0, countDiag(rt17.diagnostics(), "MC_FONT_MISSING"), "no MC_FONT_MISSING before client on gl_loader=0");
            rt17.setClientInstance(new Object());
            check(countDiag(rt17.diagnostics(), "MC_FONT_MISSING") >= 1,
                "1.7.10 logs MC_FONT_MISSING when clientInstance != null even with gl_loader=0");
        } finally {
            rt17.shutdown();
        }

        // Case B: setClientInstance BEFORE init(0L) -> logs MC_FONT_MISSING on init(0L).
        MockBackend b2 = new MockBackend();
        HostCoreRuntime rt17Pre = new HostCoreRuntime(b2, tmp.resolve("f17-b"), HostAbi.MC_1_7_10, true, false, false);
        try {
            rt17Pre.setClientInstance(new Object());
            rt17Pre.init(0L);
            check(countDiag(rt17Pre.diagnostics(), "MC_FONT_MISSING") >= 1,
                "setClientInstance before init(0L) logs MC_FONT_MISSING");
        } finally {
            rt17Pre.shutdown();
        }

        // Case B2: onFrameBegin(mc) on 1.7.10 with gl_loader=0 logs MC_FONT_MISSING at ERROR;
        // 1.21.1 with gl_loader=0 and clientInstance != null logs MC_FONT_MISSING at WARN (0 ERROR).
        MockBackend bFrame = new MockBackend();
        HostCoreRuntime rt17Frame = new HostCoreRuntime(bFrame, tmp.resolve("f17-frame"), HostAbi.MC_1_7_10, true, false, false);
        try {
            rt17Frame.init(0L);
            rt17Frame.onFrameBegin(new Object());
            check(hasDiag(rt17Frame.diagnostics(), HostDiagRing.Severity.ERROR, "MC_FONT_MISSING"),
                "1.7.10 onFrameBegin(mc) logs MC_FONT_MISSING at ERROR with gl_loader=0");
        } finally {
            rt17Frame.shutdown();
        }
        MockBackend b21 = new MockBackend();
        HostCoreRuntime rt21 = new HostCoreRuntime(b21, tmp.resolve("f21-nogl"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rt21.init(0L);
            rt21.setClientInstance(new Object());
            check(hasDiag(rt21.diagnostics(), HostDiagRing.Severity.WARN, "MC_FONT_MISSING"),
                "1.21.1 gl_loader=0 logs MC_FONT_MISSING at WARN when clientInstance != null");
            check(!hasDiag(rt21.diagnostics(), HostDiagRing.Severity.ERROR, "MC_FONT_MISSING"),
                "1.21.1 gl_loader=0 does not emit ERROR severity for MC_FONT_MISSING");
        } finally {
            rt21.shutdown();
        }

        // Case C: dedicated server never logs MC_FONT_MISSING.
        MockBackend bSrv = new MockBackend();
        HostCoreRuntime rtSrv = new HostCoreRuntime(bSrv, tmp.resolve("f17-srv"), HostAbi.MC_1_7_10, true, false, true);
        try {
            rtSrv.init(0L);
            rtSrv.setClientInstance(new Object());
            checkEq(0, countDiag(rtSrv.diagnostics(), "MC_FONT_MISSING"), "dedicated server skips MC_FONT_MISSING");
        } finally {
            rtSrv.shutdown();
        }

        // Case D: previously loaded font disappears on reload -> log MC_FONT_MISSING + clear stale hash/config.
        String base = "com/marrow/hostcore/HostCoreRuntimeTest$";
        byte[] mvmap = buildMvmap(
            HostAbi.MC_26_1_2,
            new String[][] {
                { "net/minecraft/resources/Identifier", base + "FakeFontId" },
                { "net/minecraft/server/packs/resources/Resource", base + "FakeFontResource" },
                { "net/minecraft/server/packs/resources/ResourceManager", base + "FakeFontResourceManager" }
            },
            new String[0][],
            new String[0][]
        );
        MockBackend b3 = new MockBackend();
        HostCoreRuntime rtReload = new HostCoreRuntime(b3, tmp.resolve("f-reload"), HostAbi.MC_26_1_2, true, false, false);
        try {
            rtReload.loadMappings(mvmap);
            rtReload.init(0L);
            FakeFontResourceManager rm = new FakeFontResourceManager();
            byte[] ascii = new byte[] { (byte) 0x89, 0x50, 0x4E, 0x47, 0x11, 0x22 };
            byte[] nonlatin = new byte[] { (byte) 0x89, 0x50, 0x4E, 0x47, 0x33, 0x44 };
            byte[] defJson = "{\"providers\":[]}".getBytes(StandardCharsets.UTF_8);
            rm.entries.put("minecraft:textures/font/ascii.png", ascii);
            rm.entries.put("minecraft:textures/font/nonlatin_european.png", nonlatin);
            rm.entries.put("minecraft:font/default.json", defJson);
            FakeMcClient mc = new FakeMcClient(rm);
            rtReload.setClientInstance(mc);
            checkEq("89504e471122", b3.configs.get(HostCoreRuntime.CFG_MC_FONT_ASCII_HEX), "initial ascii uploaded");
            checkEq("89504e473344", b3.configs.get(HostCoreRuntime.CFG_MC_FONT_NONLATIN_HEX), "initial nonlatin uploaded");
            check(b3.configs.get(HostCoreRuntime.CFG_MC_FONT_DEFAULT_JSON_HEX) != null, "initial default.json uploaded");

            // Drop all 3 assets and trigger reload.
            int missingBefore = countDiag(rtReload.diagnostics(), "MC_FONT_MISSING");
            rm.entries.clear();
            rtReload.onResourceReloadComplete();
            check(countDiag(rtReload.diagnostics(), "MC_FONT_MISSING") > missingBefore,
                "reload with missing previously loaded fonts logs MC_FONT_MISSING");
            checkEq("", b3.configs.get(HostCoreRuntime.CFG_MC_FONT_ASCII_HEX), "stale ascii config cleared");
            checkEq("", b3.configs.get(HostCoreRuntime.CFG_MC_FONT_NONLATIN_HEX), "stale nonlatin config cleared");
            checkEq("", b3.configs.get(HostCoreRuntime.CFG_MC_FONT_DEFAULT_JSON_HEX), "stale default.json config cleared");

            // Second reload with fonts still absent does not rewrite empty configs again.
            int writesBefore = b3.setConfigCalls.get();
            rtReload.onResourceReloadComplete();
            checkEq(writesBefore, b3.setConfigCalls.get(), "repeat reload while already cleared performs 0 setConfig writes");

            // Restoring the exact same ascii.png bytes re-uploads because the stale hash was cleared.
            rm.entries.put("minecraft:textures/font/ascii.png", ascii);
            rtReload.onResourceReloadComplete();
            checkEq("89504e471122", b3.configs.get(HostCoreRuntime.CFG_MC_FONT_ASCII_HEX),
                "identical ascii.png re-uploaded after stale hash clear");
        } finally {
            rtReload.shutdown();
        }
    }

    // -------------------------------------------------------------------------
    // 3. N8 depth snapshot FBO + shader frame boundary helpers
    // -------------------------------------------------------------------------

    private static void testN8DepthSnapshotAndShaderFrameHelpers(Path tmp) {
        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("n8-game"), HostAbi.MC_1_21_1, true, false, false);
        try {
            check(rt.shaderGbufferBridge() == rt.gbufferBridge(), "shaderGbufferBridge aliases gbufferBridge");
            StubGl gl = new StubGl();
            rt.setGbufferGlCallbacksForTest(gl);

            // Disabled: helpers are zero-call no-ops.
            rt.onShaderFrameBegin(rt.hostFrame().address());
            rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            rt.onShaderFrameEnd();
            checkEq(0, gl.blitCount, "disabled helpers do not blit");

            // Explicit depthSnapshotFbo = 77 via 9-arg overload.
            int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 101;
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_WATER] = 102;
            rt.hostFrame().putInt(HostAbi.HF_FB_WIDTH, 800);
            rt.hostFrame().putInt(HostAbi.HF_FB_HEIGHT, 600);
            rt.setGbufferShaderPrograms(true, progs, 10, 20, 2048, 30, 31, 32, 77);
            checkEq(77, rt.shaderGbufferBridge().getDepthtex1Fbo(), "explicit depthSnapshotFbo forwarded");
            checkEq(32, rt.shaderGbufferBridge().getDepthtex1Texture(), "depthtex1 texture forwarded");

            gl.drawFbo = 3;
            gl.readFbo = 14;
            rt.onShaderFrameBegin(rt.hostFrame().address());
            check(rt.shaderGbufferBridge().isInFrame(), "onShaderFrameBegin entered frame");
            rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, rt.shaderGbufferBridge().getCurrentStage(), "entered terrain");
            rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
            checkEq(1, gl.blitCount, "explicit depthSnapshotFbo blitted once");
            checkEq(10, gl.lastBlitSrc, "blit src is 10");
            checkEq(77, gl.lastBlitDst, "blit dst is explicit 77");
            rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_NONE);
            checkEq(ShaderGbufferBridge.STAGE_NONE, rt.shaderGbufferBridge().getCurrentStage(), "STAGE_NONE exited stage");
            rt.onShaderFrameEnd();
            check(!rt.shaderGbufferBridge().isInFrame(), "onShaderFrameEnd exited frame");
            checkEq(3, gl.drawFbo, "draw FBO restored");
            checkEq(14, gl.readFbo, "read FBO restored");

            // Lazy scratch FBO when depthSnapshotFbo == 0 and depthTex1 == 99; destroyed on shutdown.
            rt.setGbufferShaderPrograms(true, progs, 10, 20, 2048, 30, 31, 99);
            checkEq(0, rt.shaderGbufferBridge().getDepthtex1Fbo(), "8-arg keeps explicit depthSnapshotFbo at 0");
            rt.onShaderFrameBegin(rt.hostFrame().address());
            rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
            checkEq(1, gl.genFboCount, "lazy scratch FBO allocated on GL thread");
            checkEq(500, gl.lastBlitDst, "blitted into lazy scratch FBO 500");
            checkEq(99, gl.lastAttachedTex, "attached depthTex1 99");
            rt.onShaderFrameEnd();

            rt.shutdown();
            checkEq(1, gl.deletedFbos.size(), "scratch FBO destroyed on shutdown");
            checkEq(500, gl.deletedFbos.get(0).intValue(), "destroyed scratch FBO 500");
        } finally {
            rt.shutdown();
        }
    }

    // -------------------------------------------------------------------------
    // 4. publishVanillaCatalog hex push + dedup + onResourceReloadComplete
    // -------------------------------------------------------------------------

    private static void testPublishVanillaCatalogDedupAndReload(Path tmp) throws Exception {
        FakeVcatReg<FakeVcatItem> items = new FakeVcatReg<FakeVcatItem>("item");
        items.add("minecraft", "stone", new FakeVcatItem(64, "Stone"));
        items.add("minecraft", "diamond", new FakeVcatItem(64, "Diamond"));
        FakeVcatReg<FakeVcatFluid> fluids = new FakeVcatReg<FakeVcatFluid>("fluid");
        fluids.add("minecraft", "water", new FakeVcatFluid("Water"));
        FakeVcatBuiltIn.ITEMS = items;
        FakeVcatBuiltIn.FLUIDS = fluids;

        String base = "com/marrow/hostcore/HostCoreRuntimeTest$";
        byte[] mvmap = buildMvmap(
            HostAbi.MC_1_21_1,
            new String[][] {
                { "net/minecraft/core/registries/BuiltInRegistries", base + "FakeVcatBuiltIn" },
                { "net/minecraft/core/Registry", base + "FakeVcatReg" },
                { "net/minecraft/resources/ResourceLocation", base + "FakeVcatLoc" },
                { "net/minecraft/resources/ResourceKey", base + "FakeVcatKey" },
                { "net/minecraft/network/chat/Component", base + "FakeVcatComp" },
                { "net/minecraft/world/item/Item", base + "FakeVcatItem" },
                { "net/minecraft/world/item/ItemStack", base + "FakeVcatStack" },
                { "net/minecraft/world/level/material/Fluid", base + "FakeVcatFluid" }
            },
            new String[][] {
                { "net/minecraft/core/registries/BuiltInRegistries", "ITEM", "ITEMS", "L" + base + "FakeVcatReg;" },
                { "net/minecraft/core/registries/BuiltInRegistries", "FLUID", "FLUIDS", "L" + base + "FakeVcatReg;" }
            },
            new String[][] {
                { "net/minecraft/resources/ResourceLocation", "getNamespace", "()Ljava/lang/String;", "ns", "()Ljava/lang/String;" },
                { "net/minecraft/resources/ResourceLocation", "getPath", "()Ljava/lang/String;", "path", "()Ljava/lang/String;" },
                { "net/minecraft/resources/ResourceKey", "location", "()Lnet/minecraft/resources/ResourceLocation;", "loc", "()L" + base + "FakeVcatLoc;" },
                { "net/minecraft/core/Registry", "key", "()Lnet/minecraft/resources/ResourceKey;", "regKey", "()L" + base + "FakeVcatKey;" },
                { "net/minecraft/core/Registry", "keySet", "()Ljava/util/Set;", "keys", "()Ljava/util/Set;" },
                { "net/minecraft/core/Registry", "get", "(Lnet/minecraft/resources/ResourceLocation;)Ljava/lang/Object;", "getVal", "(L" + base + "FakeVcatLoc;)Ljava/lang/Object;" },
                { "net/minecraft/network/chat/Component", "getString", "()Ljava/lang/String;", "str", "()Ljava/lang/String;" },
                { "net/minecraft/world/item/Item", "getDefaultMaxStackSize", "()I", "maxStack", "()I" },
                { "net/minecraft/world/item/Item", "getDefaultInstance", "()Lnet/minecraft/world/item/ItemStack;", "defStack", "()L" + base + "FakeVcatStack;" },
                { "net/minecraft/world/item/Item", "getDescription", "()Lnet/minecraft/network/chat/Component;", "desc", "()L" + base + "FakeVcatComp;" },
                { "net/minecraft/world/level/material/Fluid", "getDescription", "()Lnet/minecraft/network/chat/Component;", "desc", "()L" + base + "FakeVcatComp;" },
                { "net/minecraft/world/item/ItemStack", "getItem", "()Lnet/minecraft/world/item/Item;", "item", "()L" + base + "FakeVcatItem;" },
                { "net/minecraft/world/item/ItemStack", "getMaxStackSize", "()I", "maxStack", "()I" },
                { "net/minecraft/world/item/ItemStack", "getMaxDamage", "()I", "maxDmg", "()I" }
            }
        );
        SymbolTable syms = SymbolTable.parse(mvmap);
        ClassLoader cl = HostCoreRuntimeTest.class.getClassLoader();

        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("vcat-game"), HostAbi.MC_1_21_1, true, false, false);
        try {
            // Unbound backend -> returns 0 without writing.
            backend.bound = false;
            checkEq(0, rt.publishVanillaCatalog(HostAbi.MC_1_21_1, syms, cl), "unbound backend returns 0");
            checkEq(0, backend.setConfigCalls.get(), "unbound backend does not write");

            // Bound -> publishes 3 entries as lowercase hex under ui.vanilla_catalog_vcat_hex.
            backend.bound = true;
            int n1 = rt.publishVanillaCatalog(HostAbi.MC_1_21_1, syms, cl);
            checkEq(3, n1, "first publish returns 3");
            int writesAfterFirst = backend.setConfigCalls.get();
            checkEq(1, writesAfterFirst, "exactly 1 setConfig write");
            String hex = backend.configs.get(VanillaRegistryCatalog.CONFIG_KEY_VCAT_HEX);
            check(hex != null && hex.equals(hex.toLowerCase(Locale.ROOT)), "VCAT hex is lowercase");
            List<CatalogEntry> decoded = VanillaRegistryCatalog.decode(VanillaRegistryCatalog.decodeHex(hex));
            checkEq(3, decoded.size(), "decoded 3 entries from published hex");

            // Repeat unchanged -> deduplicated (0 writes).
            int n2 = rt.publishVanillaCatalog(HostAbi.MC_1_21_1, syms, cl);
            checkEq(0, n2, "repeat publish deduplicated to 0");
            checkEq(writesAfterFirst, backend.setConfigCalls.get(), "no extra setConfig write on dedup");

            // Add 4th entry -> re-publishes via onResourceReloadComplete when initialized + client registered.
            rt.loadMappings(mvmap);
            rt.init(0L);
            rt.setClientInstance(new Object());
            items.add("minecraft", "iron_ingot", new FakeVcatItem(64, "Iron Ingot"));
            rt.onResourceReloadComplete();
            String hex2 = backend.configs.get(VanillaRegistryCatalog.CONFIG_KEY_VCAT_HEX);
            List<CatalogEntry> decoded2 = VanillaRegistryCatalog.decode(VanillaRegistryCatalog.decodeHex(hex2));
            checkEq(4, decoded2.size(), "onResourceReloadComplete published updated 4-entry VCAT");
        } finally {
            FakeVcatBuiltIn.ITEMS = null;
            FakeVcatBuiltIn.FLUIDS = null;
            rt.shutdown();
        }
    }

    // -------------------------------------------------------------------------
    // 5. portBusBridge() getter caching and rebinding on mappings update
    // -------------------------------------------------------------------------

    private static void testPortBusBridgeGetterAndRefresh(Path tmp) throws Exception {
        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("pb-game"), HostAbi.MC_1_21_1, true, false, false);
        try {
            VanillaPortBusBridge b1 = rt.portBusBridge();
            check(b1 != null, "portBusBridge returns non-null");
            check(b1 == rt.portBusBridge(), "portBusBridge cached across calls");
            check(b1.componentBridge() == rt.componentBridge(), "portBusBridge shares runtime ComponentInternBridge");

            rt.loadMappings(buildMvmap(HostAbi.MC_1_21_1, new String[0][], new String[0][], new String[0][]));
            VanillaPortBusBridge b2 = rt.portBusBridge();
            check(b2 != null && b2 != b1, "portBusBridge rebinds after loadMappings");
        } finally {
            rt.shutdown();
        }
    }

    // -------------------------------------------------------------------------
    // Test doubles & helpers
    // -------------------------------------------------------------------------

    private static final class StubGl implements GlCallbacks {
        int drawFbo;
        int readFbo;
        int prog;
        int blitCount;
        int lastBlitSrc;
        int lastBlitDst;
        int nextGenFbo = 500;
        int genFboCount;
        int lastAttachedTex;
        final List<Integer> deletedFbos = new ArrayList<Integer>();

        @Override
        public void bindFramebuffer(int target, int framebuffer) {
            if (target == ShaderGbufferBridge.GL_READ_FRAMEBUFFER) {
                readFbo = framebuffer;
            } else if (target == ShaderGbufferBridge.GL_DRAW_FRAMEBUFFER) {
                drawFbo = framebuffer;
            } else {
                readFbo = framebuffer;
                drawFbo = framebuffer;
            }
        }
        @Override public void drawBuffers(int[] buffers) {}
        @Override public void useProgram(int program) { prog = program; }
        @Override public void viewport(int x, int y, int width, int height) {}
        @Override public void activeTexture(int textureUnit) {}
        @Override public void bindTexture2D(int texture) {}
        @Override public void blitDepth(int srcFbo, int dstFbo, int sw, int sh, int dw, int dh) {
            blitCount++;
            lastBlitSrc = srcFbo;
            lastBlitDst = dstFbo;
        }
        @Override public int getBoundFramebuffer() { return drawFbo; }
        @Override public int getBoundReadFramebuffer() { return readFbo; }
        @Override public int getBoundProgram() { return prog; }
        @Override public int genFramebuffer() { genFboCount++; return nextGenFbo++; }
        @Override public void deleteFramebuffer(int fbo) { deletedFbos.add(Integer.valueOf(fbo)); }
        @Override public void framebufferTexture2D(int t, int a, int tt, int tex, int lvl) { lastAttachedTex = tex; }
    }

    public static final class FakeFontId {
        public final String full;
        private FakeFontId(String full) { this.full = full; }
        public static FakeFontId fromNamespaceAndPath(String ns, String path) { return new FakeFontId(ns + ":" + path); }
    }

    public static final class FakeFontResource {
        private final byte[] data;
        public FakeFontResource(byte[] data) { this.data = data; }
        public InputStream open() { return new ByteArrayInputStream(data); }
    }

    public static final class FakeFontResourceManager {
        public final Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
        public Optional<FakeFontResource> getResource(FakeFontId id) {
            byte[] d = id == null ? null : entries.get(id.full);
            return d == null ? Optional.<FakeFontResource>empty() : Optional.of(new FakeFontResource(d));
        }
    }

    public static final class FakeMcClient {
        private final FakeFontResourceManager rm;
        public FakeMcClient(FakeFontResourceManager rm) { this.rm = rm; }
        public FakeFontResourceManager getResourceManager() { return rm; }
    }

    public static final class FakeVcatLoc {
        private final String ns, path;
        public FakeVcatLoc(String ns, String path) { this.ns = ns; this.path = path; }
        public String ns() { return ns; }
        public String path() { return path; }
    }

    public static final class FakeVcatKey {
        private final FakeVcatLoc loc;
        public FakeVcatKey(String path) { this.loc = new FakeVcatLoc("minecraft", path); }
        public FakeVcatLoc loc() { return loc; }
    }

    public static final class FakeVcatComp {
        private final String text;
        public FakeVcatComp(String text) { this.text = text; }
        public String str() { return text; }
    }

    public static final class FakeVcatStack {
        private final FakeVcatItem item;
        public FakeVcatStack(FakeVcatItem item) { this.item = item; }
        public FakeVcatItem item() { return item; }
        public int maxStack() { return item.maxStack; }
        public int maxDmg() { return 0; }
    }

    public static final class FakeVcatItem {
        final int maxStack;
        final String name;
        public FakeVcatItem(int maxStack, String name) { this.maxStack = maxStack; this.name = name; }
        public int maxStack() { return maxStack; }
        public FakeVcatStack defStack() { return new FakeVcatStack(this); }
        public FakeVcatComp desc() { return new FakeVcatComp(name); }
    }

    public static final class FakeVcatFluid {
        final String name;
        public FakeVcatFluid(String name) { this.name = name; }
        public FakeVcatComp desc() { return new FakeVcatComp(name); }
    }

    public static final class FakeVcatReg<T> implements Iterable<T> {
        private final FakeVcatKey key;
        private final LinkedHashMap<FakeVcatLoc, T> map = new LinkedHashMap<FakeVcatLoc, T>();
        public FakeVcatReg(String path) { this.key = new FakeVcatKey(path); }
        public void add(String ns, String path, T val) { map.put(new FakeVcatLoc(ns, path), val); }
        public FakeVcatKey regKey() { return key; }
        public Set<FakeVcatLoc> keys() { return map.keySet(); }
        public Object getVal(FakeVcatLoc loc) { return map.get(loc); }
        @Override public Iterator<T> iterator() { return map.values().iterator(); }
    }

    public static final class FakeVcatBuiltIn {
        public static FakeVcatReg<FakeVcatItem> ITEMS;
        public static FakeVcatReg<FakeVcatFluid> FLUIDS;
    }

    private static byte[] buildMcnt(String[] ids) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] offs = new int[ids.length];
        int[] lens = new int[ids.length];
        for (int i = 0; i < ids.length; i++) {
            byte[] b = ids[i].getBytes(StandardCharsets.UTF_8);
            offs[i] = pool.size();
            lens[i] = b.length;
            pool.write(b, 0, b.length);
        }
        byte[] poolBytes = pool.toByteArray();
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int itemOff = poolOff + poolBytes.length;
        int total = itemOff + ids.length * ItemDef88.STRIDE;
        byte[] raw = new byte[total];
        Xxh64.putLe32(raw, 0, ItemDef88.MCNT_MAGIC);
        Xxh64.putLe32(raw, 4, ItemDef88.MCNT_VERSION);
        Xxh64.putLe32(raw, 12, ItemDef88.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(raw, 16, total);
        Xxh64.putLe32(raw, 24, poolOff);
        Xxh64.putLe32(raw, 28, poolBytes.length);
        int dirBase = ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(raw, dirBase, itemOff);
        Xxh64.putLe32(raw, dirBase + 4, ids.length);
        Xxh64.putLe32(raw, dirBase + 8, ItemDef88.STRIDE);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        for (int i = 0; i < ids.length; i++) {
            ItemDef88 def = new ItemDef88(
                i, ids[i], Xxh64.hash(ids[i]), offs[i], lens[i],
                64, 0, 0, ItemDef88.RARITY_COMMON, ItemDef88.ITEM_PLAIN,
                0, ItemDef88.ARMOR_NONE, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0f, 0, 0L, 0, 0, 0, 0
            );
            def.encodeRecord(raw, itemOff + i * ItemDef88.STRIDE);
        }
        return raw;
    }

    private static byte[] buildClotWithMcnt(byte[] mcnt) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[HostCoreRuntime.CLOT_HEADER_AND_DIR_BYTES]);
        pad64(out);
        int offGran = out.size() >>> 6;
        out.write(mcnt);
        pad64(out);
        byte[] img = out.toByteArray();
        System.arraycopy("CLOTIMG1".getBytes(StandardCharsets.US_ASCII), 0, img, 0, 8);
        Xxh64.putLe32(img, 8, 1);
        Xxh64.putLe32(img, 12, 1);
        HostCoreRuntime.putLe64(img, 16, img.length);
        Xxh64.putLe32(img, 24, 0);
        Xxh64.putLe32(img, 28, HostCoreRuntime.SECT_CONTENT_DEFS + 1);
        int base = HostCoreRuntime.CLOT_HEADER_BYTES + HostCoreRuntime.SECT_CONTENT_DEFS * 16;
        Xxh64.putLe32(img, base, offGran);
        Xxh64.putLe32(img, base + 4, 1);
        HostCoreRuntime.putLe64(img, base + 8, mcnt.length);
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(img, 0, 32);
        h.update(img, HostCoreRuntime.CLOT_HEADER_BYTES, img.length - HostCoreRuntime.CLOT_HEADER_BYTES);
        System.arraycopy(h.digest(), 0, img, 32, 32);
        return img;
    }

    private static void pad64(ByteArrayOutputStream out) {
        int rem = out.size() & 63;
        if (rem != 0) {
            byte[] zeros = new byte[64 - rem];
            out.write(zeros, 0, zeros.length);
        }
    }

    private static final class Rec {
        final long hash;
        final byte[] key, name, desc;
        final int flags;
        Rec(long hash, byte[] key, byte[] name, byte[] desc, int flags) {
            this.hash = hash; this.key = key; this.name = name; this.desc = desc; this.flags = flags;
        }
    }

    private static byte[] buildMvmap(int mcCode, String[][] classes, String[][] fields, String[][] methods) throws IOException {
        List<Rec> recs = new ArrayList<Rec>();
        for (String[] c : classes) {
            byte[] k = ("C\t" + c[0]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, c[1].getBytes(StandardCharsets.UTF_8), new byte[0], SymbolTable.KIND_CLASS));
        }
        for (String[] f : fields) {
            byte[] k = ("F\t" + f[0] + "\t" + f[1]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, f[2].getBytes(StandardCharsets.UTF_8),
                f[3].getBytes(StandardCharsets.UTF_8), SymbolTable.KIND_FIELD | SymbolTable.FLAG_STATIC));
        }
        for (String[] m : methods) {
            byte[] k = ("M\t" + m[0] + "\t" + m[1] + "\t" + m[2]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, m[3].getBytes(StandardCharsets.UTF_8),
                m[4].getBytes(StandardCharsets.UTF_8), SymbolTable.KIND_METHOD));
        }
        Collections.sort(recs, new Comparator<Rec>() {
            @Override
            public int compare(Rec a, Rec b) {
                int c = Long.compareUnsigned(a.hash, b.hash);
                if (c != 0) return c;
                int min = Math.min(a.key.length, b.key.length);
                for (int i = 0; i < min; i++) {
                    int d = (a.key[i] & 0xFF) - (b.key[i] & 0xFF);
                    if (d != 0) return d;
                }
                return Integer.compare(a.key.length, b.key.length);
            }
        });
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int n = recs.size();
        byte[] out = new byte[SymbolTable.HEADER_BYTES + n * SymbolTable.ENTRY_BYTES];
        System.arraycopy(new byte[] { 'M', 'V', 'M', 'A', 'P', 0, 0, 1 }, 0, out, 0, 8);
        Xxh64.putLe32(out, 8, mcCode);
        Xxh64.putLe32(out, 12, classes.length);
        Xxh64.putLe32(out, 16, fields.length);
        Xxh64.putLe32(out, 20, methods.length);
        for (int i = 0; i < n; i++) {
            Rec r = recs.get(i);
            int ko = pool.size(); pool.write(r.key);
            int no = pool.size(); pool.write(r.name);
            int dOff = pool.size(); pool.write(r.desc);
            int off = SymbolTable.HEADER_BYTES + i * SymbolTable.ENTRY_BYTES;
            HostCoreRuntime.putLe64(out, off, r.hash);
            Xxh64.putLe32(out, off + 8, ko);
            Xxh64.putLe32(out, off + 12, r.key.length);
            Xxh64.putLe32(out, off + 16, no);
            Xxh64.putLe32(out, off + 20, r.name.length);
            Xxh64.putLe32(out, off + 24, dOff);
            Xxh64.putLe32(out, off + 28, r.desc.length);
            Xxh64.putLe32(out, off + 32, r.flags);
        }
        byte[] poolBytes = pool.toByteArray();
        Xxh64.putLe32(out, 24, poolBytes.length);
        byte[] full = new byte[out.length + poolBytes.length + SymbolTable.CHECKSUM_BYTES];
        System.arraycopy(out, 0, full, 0, out.length);
        System.arraycopy(poolBytes, 0, full, out.length, poolBytes.length);
        System.arraycopy(Blake3.hash(full, 0, out.length + poolBytes.length), 0, full,
            out.length + poolBytes.length, SymbolTable.CHECKSUM_BYTES);
        return full;
    }

    private static final class HeapRegion implements OffHeapRegion {
        private final long addr;
        private final byte[] data;
        private final ByteBuffer buf;
        HeapRegion(long addr, int size) {
            this.addr = addr;
            this.data = new byte[size];
            this.buf = ByteBuffer.wrap(this.data).order(ByteOrder.LITTLE_ENDIAN);
        }
        @Override public long address() { return addr; }
        @Override public long byteSize() { return data.length; }
        @Override public synchronized byte getByte(long o) { return buf.get((int) o); }
        @Override public synchronized short getShort(long o) { return buf.getShort((int) o); }
        @Override public synchronized int getInt(long o) { return buf.getInt((int) o); }
        @Override public synchronized long getLong(long o) { return buf.getLong((int) o); }
        @Override public synchronized float getFloat(long o) { return buf.getFloat((int) o); }
        @Override public synchronized double getDouble(long o) { return buf.getDouble((int) o); }
        @Override public synchronized void putByte(long o, byte v) { buf.put((int) o, v); }
        @Override public synchronized void putShort(long o, short v) { buf.putShort((int) o, v); }
        @Override public synchronized void putInt(long o, int v) { buf.putInt((int) o, v); }
        @Override public synchronized void putLong(long o, long v) { buf.putLong((int) o, v); }
        @Override public synchronized void putFloat(long o, float v) { buf.putFloat((int) o, v); }
        @Override public synchronized void putDouble(long o, double v) { buf.putDouble((int) o, v); }
        @Override public synchronized void getBytes(long o, byte[] dst, int dOff, int len) { System.arraycopy(data, (int) o, dst, dOff, len); }
        @Override public synchronized void putBytes(long o, byte[] src, int sOff, int len) { System.arraycopy(src, sOff, data, (int) o, len); }
        @Override public synchronized long loadLongAcquire(long o) { return buf.getLong((int) o); }
        @Override public synchronized void storeLongRelease(long o, long v) { buf.putLong((int) o, v); }
        @Override public synchronized void fillZero(long o, long len) { Arrays.fill(data, (int) o, (int) (o + len), (byte) 0); }
    }

    private static final class MockBackend implements NativeBackend {
        private long nextAddr = 0x20000000L;
        private final Map<Long, HeapRegion> regions = new LinkedHashMap<Long, HeapRegion>();
        final Map<String, String> configs = Collections.synchronizedMap(new LinkedHashMap<String, String>());
        final AtomicInteger setConfigCalls = new AtomicInteger();
        volatile boolean bound = true;

        @Override public String backendName() { return "mock"; }
        @Override public long hostCapBit() { return HostAbi.HCAP_JNI_8; }
        @Override public boolean bind(String absDllPath) { bound = true; return true; }
        @Override public boolean isBound() { return bound; }
        @Override public synchronized OffHeapRegion allocAligned(long bytes, long align) {
            long rem = nextAddr % align;
            if (rem != 0L) nextAddr += (align - rem);
            long addr = nextAddr;
            nextAddr += ((bytes + align - 1L) / align) * align;
            HeapRegion r = new HeapRegion(addr, (int) bytes);
            regions.put(Long.valueOf(addr), r);
            return r;
        }
        @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
        @Override public int init(long frameAddr, long glLoaderAddr) { return 0; }
        @Override public void shutdown() {}
        @Override public int dispatch(long frameAddr, long hookBit) { return 0; }
        @Override public int pollControl(long frameAddr) { return 0; }
        @Override public void onResize(long frameAddr, int width, int height) {}
        @Override public long mmapClot(long slot, String clotPath) { return 4096L; }
        @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
        @Override public int setConfig(long flags, String key, String val) {
            setConfigCalls.incrementAndGet();
            configs.put(key, val);
            return 0;
        }
        @Override public synchronized long query(long kind, long arg, long outAddr, long outCap) {
            if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH) {
                HeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null && outCap >= 8L) {
                    dst.putLong(0L, HostAbi.ABI_SCHEMA_HASH);
                }
                return 8L;
            }
            return -1L;
        }
        @Override public int threadEnter() { return 0; }
        @Override public void threadLeave() {}
        @Override public int lastTrap() { return 0; }
        @Override public void releaseFence() {}
        @Override public void acquireFence() {}
        @Override public long loadLongAcquire(long addr) { return 0L; }
        @Override public void storeLongRelease(long addr, long value) {}
    }

    private static boolean hasDiag(HostDiagRing ring, HostDiagRing.Severity sev, String code) {
        for (HostDiagRing.Entry e : ring.snapshot()) {
            if (e.severity() == sev && code.equals(e.code())) {
                return true;
            }
        }
        return false;
    }

    private static int countDiag(HostDiagRing ring, String code) {
        int count = 0;
        for (HostDiagRing.Entry e : ring.snapshot()) {
            if (code.equals(e.code())) {
                count++;
            }
        }
        return count;
    }

    private static void expectIllegalArg(Runnable r, String msg) {
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            passed++;
            return;
        }
        throw new AssertionError("FAIL: " + msg + " (expected IllegalArgumentException)");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void checkEq(int expected, int actual, String msg) {
        if (expected != actual) throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        passed++;
    }

    private static void checkEq(String expected, String actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("FAIL: " + msg + " expected='" + expected + "' actual='" + actual + "'");
        }
        passed++;
    }

    private static void deleteRecursive(Path root) throws IOException {
        if (root == null || !Files.exists(root)) return;
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }
            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.deleteIfExists(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}