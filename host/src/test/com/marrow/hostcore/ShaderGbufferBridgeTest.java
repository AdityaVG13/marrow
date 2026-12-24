package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import com.marrow.hostcore.ShaderGbufferBridge.GlCallbacks;
import com.marrow.hostcore.ShaderGbufferBridge.InterceptStats;
import com.marrow.hostcore.ShaderGbufferBridge.Lwjgl2GlCallbacks;
import com.marrow.hostcore.ShaderGbufferBridge.Lwjgl3GlCallbacks;
import com.marrow.hostcore.ShaderGbufferBridge.ManagedGlStateSync;
import com.marrow.hostcore.ShaderGbufferBridge.ShaderFrameUniforms;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Pure Java 8 standalone test suite for {@link ShaderGbufferBridge},
 * {@link ShaderFrameUniforms}, {@link Lwjgl3GlCallbacks}, and
 * {@link Lwjgl2GlCallbacks}.
 */
public final class ShaderGbufferBridgeTest {
    private static int passed;

    private ShaderGbufferBridgeTest() {
    }

    /** Runs all verification checks and exits with status 0 on success. */
    public static void main(String[] args) {
        testStageConstantsAndMetadata();
        testOptiFineFallbackChainAllStages();
        testClassifyRenderTypeName121And261();
        testMatrixInversionAndMultiply();
        testComputeShadowMatricesAndCelestial();
        testWetnessAndEyeBrightnessHalfLifeSmoothing();
        testPreviousFrameDoubleBuffering();
        testUniformSerializationDeterminismAndRoundTrip();
        testStateMachineFullFrameAndDepthtex1Once();
        testShadowPassResolutionsAndExceptionSafety();
        testDisabledZeroOverheadBypass();
        testReflectiveLwjgl3AndLwjgl2Callbacks();
        testDistinctReadDrawFramebufferRestore();
        testDepthScratchFboLazyCreateAndRelease();
        testFailedDepthBlitRetryBoundedAndLoggedOnce();
        testVertexAttrLocationsAndLightmapMatrix();
        testGbufferUniformUploadsAndCaching();
        testInterceptorsBypassAndUniformReapply();
        testFramebufferInterceptionAndZeroMainFbo();
        testGeometryDrawnFlagAndInterceptStats();
        testMidFrameDisableAndExceptionUnwind();
        testManagedGlStateSyncMc26AndCacheResync();
        testDrawScopedSwapAndUniformCapture();
        testBeginFrameGbufferClearAndAttachmentProbe();
        testStageFbosRenderLevelLockAndBindWriteSuppression();
        testConcurrentDisableRaces();
        testTooltipClampingAnd17FieldHooks();
        testUniformPopulatedFlagAndRenderDistance();
        testMidDrawAndRenderLevelOffThreadDisableCleanup();
        testVanillaFogClearAndStageDrawBuffersAndShadowChunkOffset();
        testRenderStageMappingOverrideAndDirtyUpload();
        testPendingRenderLevelReplacementTempOwnerAndRollbackRegressions();
        testFullyResolvedStageTableSkipsParentFallbackAndBindings();
        testUniformCacheInvalidationOnProgramIdReuseAndCrossPackReset();
        testShadowGeometryFlagSeparationAndRecycledFboAndUnwind();
        testSkippedShadowStageVanillaProgramPassthrough();
        testDefaultPbrFallbackTexturesAndActiveUnitRestore();
        testAtlasSizeUniformCachingAndEntityThreshold();
        testSkyVoidSkirtDrawOnceStateRestoreAndRelease();
        testStageAlphaTestRefLiveOverridePreservation();
        testLwjgl3AndLwjgl2AuxBindings();
        testDefaultPbrFallbackUnpackStateSaveResetAndRestore();
        testAtlasSizeInvalidateTextureDimensionCacheOffThread();
        testSkyVoidSkirtIndexedBlendSaveDisableRestoreAndFallback();
        testWarmFrameSkipsRedundantGlQueries();
        testWarmFrameZeroGlQueriesAndResizeInvalidation();
        testPackWaterEntityAttribSetRestoreAndDisable();
        System.out.println("[ShaderGbufferBridgeTest] PASS (" + passed + " checks)");
    }

    // -----------------------------------------------------------------------
    // 1. Stage constants & fallback chain
    // -----------------------------------------------------------------------

    private static void testStageConstantsAndMetadata() {
        checkEq(0, ShaderGbufferBridge.STAGE_NONE, "STAGE_NONE");
        checkEq(1, ShaderGbufferBridge.STAGE_SHADOW, "STAGE_SHADOW");
        checkEq(2, ShaderGbufferBridge.STAGE_SHADOW_SOLID, "STAGE_SHADOW_SOLID");
        checkEq(3, ShaderGbufferBridge.STAGE_SHADOW_CUTOUT, "STAGE_SHADOW_CUTOUT");
        checkEq(4, ShaderGbufferBridge.STAGE_SHADOW_WATER, "STAGE_SHADOW_WATER");
        checkEq(5, ShaderGbufferBridge.STAGE_SHADOW_ENTITIES, "STAGE_SHADOW_ENTITIES");
        checkEq(10, ShaderGbufferBridge.STAGE_GBUFFERS_BASIC, "STAGE_GBUFFERS_BASIC");
        checkEq(11, ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, "STAGE_GBUFFERS_SKYBASIC");
        checkEq(12, ShaderGbufferBridge.STAGE_GBUFFERS_SKYTEXTURED, "STAGE_GBUFFERS_SKYTEXTURED");
        checkEq(13, ShaderGbufferBridge.STAGE_GBUFFERS_CLOUDS, "STAGE_GBUFFERS_CLOUDS");
        checkEq(14, ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, "STAGE_GBUFFERS_TERRAIN");
        checkEq(15, ShaderGbufferBridge.STAGE_GBUFFERS_DAMAGEDBLOCK, "STAGE_GBUFFERS_DAMAGEDBLOCK");
        checkEq(16, ShaderGbufferBridge.STAGE_GBUFFERS_BLOCK, "STAGE_GBUFFERS_BLOCK");
        checkEq(17, ShaderGbufferBridge.STAGE_GBUFFERS_BEACONBEAM, "STAGE_GBUFFERS_BEACONBEAM");
        checkEq(18, ShaderGbufferBridge.STAGE_GBUFFERS_ITEM, "STAGE_GBUFFERS_ITEM");
        checkEq(19, ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES, "STAGE_GBUFFERS_ENTITIES");
        checkEq(20, ShaderGbufferBridge.STAGE_GBUFFERS_ARMOR_GLINT, "STAGE_GBUFFERS_ARMOR_GLINT");
        checkEq(21, ShaderGbufferBridge.STAGE_GBUFFERS_WEATHER, "STAGE_GBUFFERS_WEATHER");
        checkEq(22, ShaderGbufferBridge.STAGE_GBUFFERS_HAND, "STAGE_GBUFFERS_HAND");
        checkEq(23, ShaderGbufferBridge.STAGE_GBUFFERS_WATER, "STAGE_GBUFFERS_WATER");
        checkEq(24, ShaderGbufferBridge.STAGE_GBUFFERS_HAND_WATER, "STAGE_GBUFFERS_HAND_WATER");
        checkEq(25, ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED, "STAGE_GBUFFERS_TEXTURED");
        checkEq(26, ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED_LIT, "STAGE_GBUFFERS_TEXTURED_LIT");
        checkEq(27, ShaderGbufferBridge.STAGE_TABLE_SIZE, "STAGE_TABLE_SIZE");

        check(!ShaderGbufferBridge.isValidStage(0), "0 invalid");
        check(!ShaderGbufferBridge.isValidStage(-1), "-1 invalid");
        check(!ShaderGbufferBridge.isValidStage(6), "6 gap invalid");
        check(!ShaderGbufferBridge.isValidStage(9), "9 gap invalid");
        check(!ShaderGbufferBridge.isValidStage(27), "27 invalid");
        check(ShaderGbufferBridge.isShadowStage(ShaderGbufferBridge.STAGE_SHADOW_WATER), "shadow_water is shadow");
        check(!ShaderGbufferBridge.isGbufferStage(ShaderGbufferBridge.STAGE_SHADOW), "shadow not gbuffer");
        check(ShaderGbufferBridge.isGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER), "water is gbuffer");
        check(ShaderGbufferBridge.isOpaqueGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "terrain opaque");
        check(ShaderGbufferBridge.isOpaqueGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES), "entities opaque");
        check(ShaderGbufferBridge.isOpaqueGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_BLOCK), "block opaque");
        check(!ShaderGbufferBridge.isOpaqueGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER), "water not opaque");
        check(!ShaderGbufferBridge.isOpaqueGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC), "sky not opaque");
        check(ShaderGbufferBridge.isTranslucentWaterStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER), "water trans");
        check(ShaderGbufferBridge.isTranslucentWaterStage(ShaderGbufferBridge.STAGE_GBUFFERS_HAND_WATER), "hand_water trans");
        checkEq("gbuffers_water", ShaderGbufferBridge.stageName(ShaderGbufferBridge.STAGE_GBUFFERS_WATER), "stageName water");
        checkEq("shadow_solid", ShaderGbufferBridge.stageName(ShaderGbufferBridge.STAGE_SHADOW_SOLID), "stageName shadow_solid");
        checkEq("none", ShaderGbufferBridge.stageName(0), "stageName none");
        checkEq("unknown", ShaderGbufferBridge.stageName(99), "stageName unknown");
    }

    private static void testOptiFineFallbackChainAllStages() {
        // Explicit shadow chains.
        assertChain(ShaderGbufferBridge.STAGE_SHADOW,
                ShaderGbufferBridge.STAGE_SHADOW);
        assertChain(ShaderGbufferBridge.STAGE_SHADOW_SOLID,
                ShaderGbufferBridge.STAGE_SHADOW_SOLID,
                ShaderGbufferBridge.STAGE_SHADOW);
        assertChain(ShaderGbufferBridge.STAGE_SHADOW_CUTOUT,
                ShaderGbufferBridge.STAGE_SHADOW_CUTOUT,
                ShaderGbufferBridge.STAGE_SHADOW);
        assertChain(ShaderGbufferBridge.STAGE_SHADOW_WATER,
                ShaderGbufferBridge.STAGE_SHADOW_WATER,
                ShaderGbufferBridge.STAGE_SHADOW_SOLID,
                ShaderGbufferBridge.STAGE_SHADOW);
        assertChain(ShaderGbufferBridge.STAGE_SHADOW_ENTITIES,
                ShaderGbufferBridge.STAGE_SHADOW_ENTITIES,
                ShaderGbufferBridge.STAGE_SHADOW);

        // Explicit gbuffer chains.
        int basic = ShaderGbufferBridge.STAGE_GBUFFERS_BASIC;
        int tex = ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED;
        int texLit = ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED_LIT;
        int terrain = ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN;
        int water = ShaderGbufferBridge.STAGE_GBUFFERS_WATER;

        assertChain(basic, basic);
        assertChain(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC,
                ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, basic);
        assertChain(tex, tex, basic);
        assertChain(ShaderGbufferBridge.STAGE_GBUFFERS_SKYTEXTURED,
                ShaderGbufferBridge.STAGE_GBUFFERS_SKYTEXTURED, tex, basic);
        assertChain(ShaderGbufferBridge.STAGE_GBUFFERS_CLOUDS,
                ShaderGbufferBridge.STAGE_GBUFFERS_CLOUDS, tex, basic);
        assertChain(texLit, texLit, tex, basic);
        assertChain(ShaderGbufferBridge.STAGE_GBUFFERS_BEACONBEAM,
                ShaderGbufferBridge.STAGE_GBUFFERS_BEACONBEAM, tex, basic);
        assertChain(ShaderGbufferBridge.STAGE_GBUFFERS_ARMOR_GLINT,
                ShaderGbufferBridge.STAGE_GBUFFERS_ARMOR_GLINT, tex, basic);
        assertChain(terrain, terrain, texLit, tex, basic);
        assertChain(ShaderGbufferBridge.STAGE_GBUFFERS_DAMAGEDBLOCK,
                ShaderGbufferBridge.STAGE_GBUFFERS_DAMAGEDBLOCK, terrain, texLit, tex, basic);
        assertChain(ShaderGbufferBridge.STAGE_GBUFFERS_BLOCK,
                ShaderGbufferBridge.STAGE_GBUFFERS_BLOCK, terrain, texLit, tex, basic);
        assertChain(ShaderGbufferBridge.STAGE_GBUFFERS_ITEM,
                ShaderGbufferBridge.STAGE_GBUFFERS_ITEM, texLit, tex, basic);
        assertChain(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES,
                ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES, texLit, tex, basic);
        assertChain(ShaderGbufferBridge.STAGE_GBUFFERS_WEATHER,
                ShaderGbufferBridge.STAGE_GBUFFERS_WEATHER, texLit, tex, basic);
        assertChain(ShaderGbufferBridge.STAGE_GBUFFERS_HAND,
                ShaderGbufferBridge.STAGE_GBUFFERS_HAND, texLit, tex, basic);
        assertChain(water, water, terrain, texLit, tex, basic);
        assertChain(ShaderGbufferBridge.STAGE_GBUFFERS_HAND_WATER,
                ShaderGbufferBridge.STAGE_GBUFFERS_HAND_WATER, water, terrain, texLit, tex, basic);

        // Edge cases.
        int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
        progs[basic] = 100;
        checkEq(0, ShaderGbufferBridge.resolveProgramId(ShaderGbufferBridge.STAGE_NONE, progs), "none resolves 0");
        checkEq(0, ShaderGbufferBridge.resolveProgramId(-5, progs), "negative resolves 0");
        checkEq(0, ShaderGbufferBridge.resolveProgramId(7, progs), "gap stage resolves 0");
        checkEq(0, ShaderGbufferBridge.resolveProgramId(99, progs), "out-of-range resolves 0");
        checkEq(0, ShaderGbufferBridge.resolveProgramId(terrain, null), "null array resolves 0");
        int[] shortArr = new int[11];
        shortArr[basic] = 77;
        checkEq(77, ShaderGbufferBridge.resolveProgramId(water, shortArr), "short array resolves via parent");
        progs[terrain] = -3;
        checkEq(100, ShaderGbufferBridge.resolveProgramId(terrain, progs), "non-positive entry skipped");
    }

    private static void assertChain(int start, int... expected) {
        int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
        for (int s : expected) {
            progs[s] = 1000 + s;
        }
        String label = ShaderGbufferBridge.stageName(start);
        for (int i = 0; i < expected.length; i++) {
            int wantStage = expected[i];
            checkEq(1000 + wantStage, ShaderGbufferBridge.resolveProgramId(start, progs),
                    label + " hop " + i + " -> " + ShaderGbufferBridge.stageName(wantStage));
            progs[wantStage] = 0;
        }
        checkEq(0, ShaderGbufferBridge.resolveProgramId(start, progs), label + " exhausted -> 0");
    }

    // -----------------------------------------------------------------------
    // 2. RenderType (1.21.1) & RenderPipeline (26.1.2) classification
    // -----------------------------------------------------------------------

    private static void testClassifyRenderTypeName121And261() {
        // 1.21.1 RenderType names.
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, classify("solid"), "solid");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, classify("cutout_mipped"), "cutout_mipped");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, classify("cutout"), "cutout");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, classify("translucent"), "translucent");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, classify("tripwire"), "tripwire");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, classify("translucent_moving_block"), "translucent_moving_block");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES, classify("entity_solid"), "entity_solid");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES, classify("entity_cutout"), "entity_cutout");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES, classify("entity_cutout_no_cull"), "entity_cutout_no_cull");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES, classify("entity_cutout_no_cull_z_offset"), "entity_cutout_z");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES, classify("entity_smooth_cutout"), "entity_smooth_cutout");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES, classify("entity_translucent"), "entity_translucent");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES, classify("entity_translucent_cull"), "entity_translucent_cull");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES, classify("entity_translucent_emissive"), "entity_translucent_emissive");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_BEACONBEAM, classify("beacon_beam"), "beacon_beam");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_ARMOR_GLINT, classify("glint"), "glint");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_ARMOR_GLINT, classify("glint_translucent"), "glint_translucent");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_ARMOR_GLINT, classify("glint_direct"), "glint_direct");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_ARMOR_GLINT, classify("entity_glint"), "entity_glint");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_ARMOR_GLINT, classify("armor_entity_glint"), "armor_entity_glint");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_WEATHER, classify("weather_depth_write"), "weather_depth_write");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_WEATHER, classify("weather_no_depth_write"), "weather_no_depth_write");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_WEATHER, classify("weather"), "weather");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_CLOUDS, classify("clouds"), "clouds");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_CLOUDS, classify("flat_clouds"), "flat_clouds");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_CLOUDS, classify("fancy_clouds"), "fancy_clouds");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_DAMAGEDBLOCK, classify("crumbling"), "crumbling");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_ITEM, classify("item_entity_translucent_cull"), "item_entity");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_BLOCK, classify("end_portal"), "end_portal");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_BLOCK, classify("end_gateway"), "end_gateway");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, classify("stars"), "stars");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_SKYTEXTURED, classify("end_sky"), "end_sky");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED_LIT, classify("text_intensity"), "text_intensity");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED_LIT, classify("translucent_particle"), "translucent_particle");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED, classify("world_border"), "world_border");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_BASIC, classify("lines"), "lines");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_BASIC, classify("water_mask"), "water_mask");
        checkEq(ShaderGbufferBridge.STAGE_NONE, classify("gui"), "gui excluded");
        checkEq(ShaderGbufferBridge.STAGE_NONE, classify("gui_textured"), "gui_textured excluded");

        // 26.1.2 RenderPipeline locations & variants.
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, classify("minecraft:pipeline/solid"), "26 solid");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, classify("minecraft:pipeline/solid_terrain"), "26 solid_terrain");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, classify("minecraft:pipeline/cutout_mipped"), "26 cutout_mipped");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, classify("minecraft:pipeline/cutout_terrain"), "26 cutout_terrain");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, classify("minecraft:pipeline/translucent_terrain"), "26 translucent_terrain");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, classify("minecraft:pipeline/tripwire"), "26 tripwire");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES, classify("minecraft:pipeline/entity_cutout_no_cull"), "26 entity_cutout");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES, classify("minecraft:pipeline/entity_translucent_emissive"), "26 entity_trans");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_BEACONBEAM, classify("minecraft:pipeline/beacon_beam_translucent"), "26 beacon");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_ARMOR_GLINT, classify("minecraft:pipeline/glint"), "26 glint");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_ARMOR_GLINT, classify("minecraft:pipeline/entity_glint"), "26 entity_glint");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_WEATHER, classify("minecraft:pipeline/weather_depth_write"), "26 weather");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_CLOUDS, classify("minecraft:pipeline/clouds_depth_only"), "26 clouds");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_DAMAGEDBLOCK, classify("minecraft:pipeline/crumbling"), "26 crumbling");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, classify("minecraft:pipeline/sky"), "26 sky");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, classify("minecraft:pipeline/sunrise_sunset"), "26 sunrise");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_SKYTEXTURED, classify("minecraft:pipeline/celestial"), "26 celestial");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED_LIT, classify("minecraft:pipeline/opaque_particle"), "26 particle");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, classify("RenderType[solid:composite(foo)]"), "RenderType toString");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, classify("  minecraft:shaders/core/rendertype_cutout_mipped  "), "core shader path");
        checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES, classify("MODID:PIPELINE/ENTITY_SOLID"), "uppercase modid");
        checkEq(ShaderGbufferBridge.STAGE_NONE, classify(null), "null");
        checkEq(ShaderGbufferBridge.STAGE_NONE, classify(""), "empty");
        checkEq(ShaderGbufferBridge.STAGE_NONE, classify("   "), "blank");
        checkEq(ShaderGbufferBridge.STAGE_NONE, classify("minecraft:pipeline/completely_unknown"), "unknown");

        // Shadow pass classification.
        checkEq(ShaderGbufferBridge.STAGE_SHADOW_SOLID,
                ShaderGbufferBridge.classifyRenderTypeName("minecraft:pipeline/solid_terrain", true), "shadow solid");
        checkEq(ShaderGbufferBridge.STAGE_SHADOW_CUTOUT,
                ShaderGbufferBridge.classifyRenderTypeName("cutout_mipped", true), "shadow cutout");
        checkEq(ShaderGbufferBridge.STAGE_SHADOW_WATER,
                ShaderGbufferBridge.classifyRenderTypeName("translucent", true), "shadow water");
        checkEq(ShaderGbufferBridge.STAGE_SHADOW_ENTITIES,
                ShaderGbufferBridge.classifyRenderTypeName("entity_solid", true), "shadow entities");
        checkEq(ShaderGbufferBridge.STAGE_NONE,
                ShaderGbufferBridge.classifyRenderTypeName("clouds", true), "shadow excludes clouds");
        checkEq(ShaderGbufferBridge.STAGE_NONE,
                ShaderGbufferBridge.classifyRenderTypeName("sky", true), "shadow excludes sky");
    }

    private static int classify(String name) {
        return ShaderGbufferBridge.classifyRenderTypeName(name);
    }

    // -----------------------------------------------------------------------
    // 3. 4x4 matrix math
    // -----------------------------------------------------------------------

    private static void testMatrixInversionAndMultiply() {
        // Perspective projection matrix (FOV 70 deg, 16:9, near 0.05, far 512).
        float[] persp = makePerspective(70.0f, 16.0f / 9.0f, 0.05f, 512.0f);
        float[] perspInv = new float[16];
        check(ShaderGbufferBridge.invert4x4(persp, perspInv), "perspective invertible");
        float[] prod = new float[16];
        ShaderGbufferBridge.multiply4x4(persp, perspInv, prod);
        checkNearIdentity(prod, 1.0e-5f, "persp * persp^-1");
        ShaderGbufferBridge.multiply4x4(perspInv, persp, prod);
        checkNearIdentity(prod, 1.0e-5f, "persp^-1 * persp");

        // Look-at view matrix.
        float[] look = makeLookAt(12.5f, 68.25f, -34.75f, 18.0f, 64.0f, -20.0f, 0.0f, 1.0f, 0.0f);
        float[] lookInv = new float[16];
        check(ShaderGbufferBridge.invert4x4(look, lookInv), "lookAt invertible");
        ShaderGbufferBridge.multiply4x4(look, lookInv, prod);
        checkNearIdentity(prod, 1.0e-5f, "look * look^-1");
        ShaderGbufferBridge.multiply4x4(lookInv, look, prod);
        checkNearIdentity(prod, 1.0e-5f, "look^-1 * look");

        // In-place inversion (src == dst) with explicit scratch.
        float[] vp = new float[16];
        ShaderGbufferBridge.multiply4x4(persp, look, vp);
        float[] vpCopy = vp.clone();
        double[] scratch = new double[32];
        check(ShaderGbufferBridge.invert4x4(vpCopy, vpCopy, scratch), "in-place VP invertible");
        ShaderGbufferBridge.multiply4x4(vp, vpCopy, prod);
        checkNearIdentity(prod, 5.0e-4f, "vp * vp^-1");

        // Aliased multiply4x4(a, b, a).
        float[] alias = persp.clone();
        ShaderGbufferBridge.multiply4x4(alias, look, alias);
        for (int i = 0; i < 16; i++) {
            checkNear(vp[i], alias[i], 1.0e-6f, "alias mul[" + i + "]");
        }

        // Singular, NaN, Inf, overflow -> returns false and writes identity.
        float[] zero = new float[16];
        float[] out = new float[16];
        check(!ShaderGbufferBridge.invert4x4(zero, out), "zero matrix rejected");
        checkNearIdentity(out, 0.0f, "zero -> identity");

        float[] dup = look.clone();
        System.arraycopy(dup, 0, dup, 4, 4);
        check(!ShaderGbufferBridge.invert4x4(dup, out), "duplicate column rejected");
        checkNearIdentity(out, 0.0f, "dup -> identity");

        float[] withNan = look.clone();
        withNan[7] = Float.NaN;
        check(!ShaderGbufferBridge.invert4x4(withNan, out), "NaN rejected");
        checkNearIdentity(out, 0.0f, "NaN -> identity");

        float[] withInf = look.clone();
        withInf[2] = Float.POSITIVE_INFINITY;
        check(!ShaderGbufferBridge.invert4x4(withInf, out), "Inf rejected");
        checkNearIdentity(out, 0.0f, "Inf -> identity");

        float[] tiny = new float[16];
        tiny[0] = 1.0e-42f;
        tiny[5] = 1.0e-42f;
        tiny[10] = 1.0e-42f;
        tiny[15] = 1.0e-42f;
        check(!ShaderGbufferBridge.invert4x4(tiny, out), "overflow inverse rejected");
        checkNearIdentity(out, 0.0f, "overflow -> identity");
    }

    // -----------------------------------------------------------------------
    // 4. Shadow matrices (texel snapping & sweep) + celestial positions
    // -----------------------------------------------------------------------

    private static void testComputeShadowMatricesAndCelestial() {
        ShaderFrameUniforms u = new ShaderFrameUniforms();
        u.setCameraPosition(123.45, 64.25, -89.75);
        float[] rots = new float[] { 0.0f, -35.5f, 40.0f, 90.0f, -90.0f };
        float[] prod = new float[16];

        for (float rot : rots) {
            for (int step = 0; step <= 200; step++) {
                float sa = step / 200.0f;
                u.computeShadowMatrices(sa, rot, 160.0f, 2.0f);
                assertAllFinite(u.shadowModelView, "shadowMV sa=" + sa + " rot=" + rot);
                assertAllFinite(u.shadowModelViewInverse, "shadowMVInv sa=" + sa);
                assertAllFinite(u.shadowProjection, "shadowProj sa=" + sa);
                assertAllFinite(u.shadowProjectionInverse, "shadowProjInv sa=" + sa);
                check(u.shadowAngle >= 0.0f && u.shadowAngle < 0.5f, "shadowAngle in [0, 0.5)");
                assertOrthonormalDetPlus1(u.shadowModelView, "shadowMV basis sa=" + sa + " rot=" + rot);
            }
        }

        // Noon (sunAngle=0.25, rot=0): +Y -> +Z (toward sun), +Z -> -Y, +X -> +X.
        u.setCameraPosition(0.0, 0.0, 0.0);
        u.computeShadowMatrices(0.25f, 0.0f, 128.0f, 2.0f);
        checkNear(1.0f, u.shadowModelView[0], 1.0e-6f, "noon r.x");
        checkNear(0.0f, u.shadowModelView[4], 1.0e-6f, "noon r.y");
        checkNear(-1.0f, u.shadowModelView[9], 1.0e-6f, "noon u.z");
        checkNear(1.0f, u.shadowModelView[6], 1.0e-6f, "noon b.y");
        checkNear(1.0f / 128.0f, u.shadowProjection[0], 1.0e-7f, "proj m00");
        checkNear(1.0f / 128.0f, u.shadowProjection[5], 1.0e-7f, "proj m11");
        checkNear(-1.0f / 128.0f, u.shadowProjection[10], 1.0e-7f, "proj m22");
        ShaderGbufferBridge.multiply4x4(u.shadowModelView, u.shadowModelViewInverse, prod);
        checkNearIdentity(prod, 1.0e-5f, "shadowMV * inv");
        ShaderGbufferBridge.multiply4x4(u.shadowProjection, u.shadowProjectionInverse, prod);
        checkNearIdentity(prod, 1.0e-5f, "shadowProj * inv");

        // Texel/interval snapping: moving camera within one interval cell leaves world point P
        // projected to the exact same shadow NDC coordinate (zero shimmer).
        double px = 100.0;
        double py = 70.0;
        double pz = -40.0;
        float interval = 2.0f;
        float dist = 160.0f;
        u.setCameraPosition(10.05, 64.05, -20.05);
        u.computeShadowMatrices(0.18f, -30.0f, dist, interval);
        float[] ndc0 = projectShadowWorldPoint(u, px, py, pz);
        float tx0 = u.shadowModelView[12];
        float ty0 = u.shadowModelView[13];
        float tz0 = u.shadowModelView[14];
        check(Math.abs(tx0) <= interval * 0.5f + 1e-5f, "snap tx bounded by half interval");
        check(Math.abs(ty0) <= interval * 0.5f + 1e-5f, "snap ty bounded by half interval");
        check(Math.abs(tz0) <= interval * 0.5f + 1e-5f, "snap tz bounded by half interval");

        // Small sub-interval camera nudge stays in same snapped cell.
        u.setCameraPosition(10.12, 64.09, -20.01);
        u.computeShadowMatrices(0.18f, -30.0f, dist, interval);
        float[] ndc1 = projectShadowWorldPoint(u, px, py, pz);
        checkNear(ndc0[0], ndc1[0], 1.0e-5f, "snapped shadow NDC x unchanged");
        checkNear(ndc0[1], ndc1[1], 1.0e-5f, "snapped shadow NDC y unchanged");
        checkNear(ndc0[2], ndc1[2], 1.0e-5f, "snapped shadow NDC z unchanged");

        // Shifting camera by exactly +1 interval along the shadow right axis repeats tx identically
        // and steps shadow NDC x by exactly -interval / dist.
        u.setCameraPosition(10.05, 64.05, -20.05);
        u.computeShadowMatrices(0.18f, -30.0f, dist, interval);
        double rx = u.shadowModelView[0];
        double ry = u.shadowModelView[4];
        double rz = u.shadowModelView[8];
        u.setCameraPosition(10.05 + rx * interval, 64.05 + ry * interval, -20.05 + rz * interval);
        u.computeShadowMatrices(0.18f, -30.0f, dist, interval);
        checkNear(tx0, u.shadowModelView[12], 1.0e-4f, "tx periodic with intervalSize");
        float[] ndc2 = projectShadowWorldPoint(u, px, py, pz);
        checkNear(ndc0[0] - interval / dist, ndc2[0], 1.0e-5f, "NDC x steps by -interval/dist");

        // intervalSize == 0 disables snapping.
        u.computeShadowMatrices(0.18f, -30.0f, dist, 0.0f);
        checkNear(0.0f, u.shadowModelView[12], 0.0f, "interval 0 -> tx=0");
        checkNear(0.0f, u.shadowModelView[13], 0.0f, "interval 0 -> ty=0");
        checkNear(0.0f, u.shadowModelView[14], 0.0f, "interval 0 -> tz=0");

        // Non-finite and extreme inputs never produce NaN/Inf.
        u.setCameraPosition(1.0e20, -1.0e20, 1.0e308);
        u.computeShadowMatrices(Float.NaN, Float.POSITIVE_INFINITY, -5.0f, Float.NaN);
        assertAllFinite(u.shadowModelView, "extreme shadowMV");
        assertAllFinite(u.shadowProjection, "extreme shadowProj");
        u.computeShadowMatrices(-1.0e-10f, 0.0f, 160.0f, 2.0f);
        check(u.sunAngle >= 0.0f && u.sunAngle < 1.0f, "tiny negative sunAngle wraps cleanly");
        check(u.shadowAngle >= 0.0f && u.shadowAngle < 0.5f, "tiny negative shadowAngle in [0, 0.5)");
        assertAllFinite(u.shadowModelView, "tiny negative shadowMV");
        u.computeShadowMatrices(Math.nextDown(0.5f), 0.0f, 160.0f, 2.0f);
        check(u.shadowAngle >= 0.0f && u.shadowAngle < 0.5f, "nextDown(0.5) shadowAngle in [0, 0.5)");
        u.computeShadowMatrices(Math.nextDown(1.0f), 0.0f, 160.0f, 2.0f);
        check(u.sunAngle >= 0.0f && u.sunAngle < 1.0f, "nextDown(1.0) sunAngle in [0, 1)");
        check(u.shadowAngle >= 0.0f && u.shadowAngle < 0.5f, "nextDown(1.0) shadowAngle in [0, 0.5)");
        u.computeShadowMatrices(1.0f, 0.0f, 160.0f, 2.0f);
        checkNear(0.0f, u.sunAngle, 0.0f, "1.0 wraps to 0.0");

        // Celestial positions switch shadowLightPosition between sun (day) and moon (night).
        u.reset();
        u.computeCelestialPositions(0.25f, 0.0f);
        checkNear(0.0f, u.sunPosition[0], 1.0e-4f, "day sun x");
        checkNear(100.0f, u.sunPosition[1], 1.0e-4f, "day sun y");
        checkNear(-100.0f, u.moonPosition[1], 1.0e-4f, "day moon y");
        checkNear(u.sunPosition[1], u.shadowLightPosition[1], 1.0e-4f, "day shadowLight == sun");
        checkNear(100.0f, u.upPosition[1], 1.0e-4f, "up y == 100");
        u.computeCelestialPositions(0.75f, 0.0f);
        checkNear(-100.0f, u.sunPosition[1], 1.0e-4f, "night sun y");
        checkNear(100.0f, u.moonPosition[1], 1.0e-4f, "night moon y");
        checkNear(u.moonPosition[1], u.shadowLightPosition[1], 1.0e-4f, "night shadowLight == moon");

        // OptiFine/Iris sunPathRotation=-40 deg at dayTime=4500 (sunAngle=0.1875) tilts sun toward +Z (South).
        u.reset();
        u.computeCelestialPositions(0.1875f, -40.0f);
        u.computeShadowMatrices(0.1875f, -40.0f, 160.0f, 2.0f);
        check(u.sunPosition[2] > 50.0f, "negative sunPathRotation tilts daytime sun to +Z (South)");
        checkNear(u.sunPosition[2] / 100.0f, u.shadowModelView[10], 1.0e-4f, "shadowMV +Z light row matches sunPosition.z");
    }

    private static float[] projectShadowWorldPoint(ShaderFrameUniforms u, double px, double py, double pz) {
        double dx = px - u.cameraPosition[0];
        double dy = py - u.cameraPosition[1];
        double dz = pz - u.cameraPosition[2];
        float[] mv = u.shadowModelView;
        float[] pr = u.shadowProjection;
        double vx = mv[0] * dx + mv[4] * dy + mv[8] * dz + mv[12];
        double vy = mv[1] * dx + mv[5] * dy + mv[9] * dz + mv[13];
        double vz = mv[2] * dx + mv[6] * dy + mv[10] * dz + mv[14];
        return new float[] {
                (float) (pr[0] * vx + pr[4] * vy + pr[8] * vz + pr[12]),
                (float) (pr[1] * vx + pr[5] * vy + pr[9] * vz + pr[13]),
                (float) (pr[2] * vx + pr[6] * vy + pr[10] * vz + pr[14])
        };
    }

    // -----------------------------------------------------------------------
    // 5. Wetness & eye brightness half-life smoothing + double buffering
    // -----------------------------------------------------------------------

    private static void testWetnessAndEyeBrightnessHalfLifeSmoothing() {
        ShaderFrameUniforms u = new ShaderFrameUniforms();
        u.wetnessHalfLife = 600.0f;
        u.drynessHalfLife = 200.0f;
        u.rainStrength = 1.0f;
        u.updateWetness(600.0f);
        checkNear(0.5f, u.wetness, 1.0e-5f, "wetness after 1 half-life");
        u.updateWetness(600.0f);
        checkNear(0.75f, u.wetness, 1.0e-5f, "wetness after 2 half-lives");

        // Multi-step equivalence (600 x 1s == 1 x 600s).
        u.wetness = 0.0f;
        for (int i = 0; i < 600; i++) {
            u.updateWetness(1.0f);
        }
        checkNear(0.5f, u.wetness, 1.0e-4f, "wetness 600x1s == 0.5");

        // Asymmetric drying.
        u.wetness = 1.0f;
        u.rainStrength = 0.0f;
        u.updateWetness(200.0f);
        checkNear(0.5f, u.wetness, 1.0e-5f, "dryness after 1 half-life");

        // Zero half-life snaps immediately.
        u.wetnessHalfLife = 0.0f;
        u.rainStrength = 0.8f;
        u.updateWetness(0.016f);
        checkNear(0.8f, u.wetness, 1.0e-6f, "zero half-life snaps");

        // Non-positive or NaN dt leaves wetness unchanged; out-of-range rain clamped.
        u.updateWetness(0.0f);
        checkNear(0.8f, u.wetness, 1.0e-6f, "dt=0 unchanged");
        u.updateWetness(-10.0f);
        checkNear(0.8f, u.wetness, 1.0e-6f, "dt<0 unchanged");
        u.updateWetness(Float.NaN);
        checkNear(0.8f, u.wetness, 1.0e-6f, "dt=NaN unchanged");
        u.rainStrength = 5.0f;
        u.updateWetness(1.0f);
        checkNear(1.0f, u.wetness, 1.0e-6f, "rain clamped to 1");
        u.drynessHalfLife = 0.0f;
        u.rainStrength = Float.NaN;
        u.updateWetness(1.0f);
        checkNear(0.0f, u.wetness, 1.0e-6f, "NaN rain clamped to 0");

        // Eye brightness smoothing progresses smoothly even at 60 FPS without integer quantization stall.
        u.reset();
        u.eyeBrightness[0] = 240;
        u.eyeBrightness[1] = 0;
        u.eyeBrightnessHalfLife = 10.0f;
        for (int i = 0; i < 600; i++) {
            u.updateEyeBrightnessSmooth(1.0f / 60.0f);
        }
        checkEq(120, u.eyeBrightnessSmooth[0], "eyeBrightnessSmooth block after 10s");
        checkEq(120, u.eyeBrightnessSmooth[1], "eyeBrightnessSmooth sky after 10s");

        // frameTimeCounter wraps at 3600s.
        u.frameTimeCounter = 3599.5f;
        u.advanceFrame(1.25f);
        checkNear(0.75f, u.frameTimeCounter, 1.0e-4f, "frameTimeCounter wraps at 3600");
    }

    private static void testPreviousFrameDoubleBuffering() {
        FakeGl gl = new FakeGl();
        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setEnabled(true);
        ShaderFrameUniforms u = bridge.getUniforms();

        float[] mv1 = makeLookAt(1, 2, 3, 4, 5, 6, 0, 1, 0);
        float[] mv2 = makeLookAt(10, 20, 30, 40, 50, 60, 0, 1, 0);
        float[] mv3 = makeLookAt(-5, 7, 9, 0, 0, 0, 0, 1, 0);
        float[] p1 = makePerspective(70.0f, 16.0f / 9.0f, 0.05f, 256.0f);
        float[] p2 = makePerspective(90.0f, 4.0f / 3.0f, 0.05f, 512.0f);

        // Frame 0: previous seeded to current.
        u.setCameraPosition(100.0, 64.0, -50.0);
        u.setGbufferModelView(mv1);
        u.setGbufferProjection(p1);
        bridge.beginFrame(0.016f);
        checkEq(0, u.frameCounter, "frame 0 counter");
        check(Arrays.equals(mv1, u.gbufferPreviousModelView), "frame 0 prevMV == mv1");
        check(Arrays.equals(p1, u.gbufferPreviousProjection), "frame 0 prevProj == p1");
        checkNear(100.0, u.previousCameraPosition[0], 0.0, "frame 0 prevCam x");
        bridge.endFrame();

        // Frame 1 (set before beginFrame): previous retains frame 0.
        u.setCameraPosition(102.5, 64.0, -49.25);
        u.setGbufferModelView(mv2);
        u.setGbufferProjection(p2);
        bridge.beginFrame(0.016f);
        checkEq(1, u.frameCounter, "frame 1 counter");
        check(Arrays.equals(mv1, u.gbufferPreviousModelView), "frame 1 prevMV == mv1");
        check(Arrays.equals(mv2, u.gbufferModelView), "frame 1 curMV == mv2");
        check(Arrays.equals(p1, u.gbufferPreviousProjection), "frame 1 prevProj == p1");
        checkNear(100.0, u.previousCameraPosition[0], 0.0, "frame 1 prevCam x");
        checkNear(102.5, u.cameraPosition[0], 0.0, "frame 1 curCam x");
        bridge.endFrame();

        // Frame 2 (set after beginFrame): previous retains frame 1.
        bridge.beginFrame(0.016f);
        u.setCameraPosition(105.0, 65.0, -48.0);
        u.setGbufferModelView(mv3);
        checkEq(2, u.frameCounter, "frame 2 counter");
        check(Arrays.equals(mv2, u.gbufferPreviousModelView), "frame 2 prevMV == mv2");
        check(Arrays.equals(p2, u.gbufferPreviousProjection), "frame 2 prevProj == p2");
        checkNear(102.5, u.previousCameraPosition[0], 0.0, "frame 2 prevCam x");
        bridge.endFrame();
    }

    // -----------------------------------------------------------------------
    // 6. Deterministic little-endian serialization
    // -----------------------------------------------------------------------

    private static void testUniformSerializationDeterminismAndRoundTrip() {
        checkEq(992, ShaderFrameUniforms.SERIALIZED_BYTES, "SERIALIZED_BYTES == 992");
        checkEq(896, ShaderFrameUniforms.STD_UBO_BYTES, "STD_UBO_BYTES == 896");
        checkEq(0, ShaderFrameUniforms.SERIALIZED_BYTES % 16, "16-byte aligned total");
        checkEq(0, ShaderFrameUniforms.OFF_STD_UBO % 16, "16-byte aligned std140 base");

        ShaderFrameUniforms u = new ShaderFrameUniforms();
        u.setCameraPosition(12345678.901234567, 64.125, -9876543.210987654);
        u.setGbufferModelView(makeLookAt(1, 2, 3, 7, 8, 9, 0, 1, 0));
        u.setGbufferProjection(makePerspective(75.0f, 1.5f, 0.05f, 384.0f));
        u.rotatePrevious();
        u.setCameraPosition(12345679.123456789, 64.5, -9876543.0);
        u.setGbufferModelView(makeLookAt(2, 3, 4, 8, 9, 10, 0, 1, 0));
        u.computeShadowMatrices(0.31f, -25.0f, 192.0f, 2.0f);
        u.computeCelestialPositions(0.31f, -25.0f);
        u.fogColor[0] = 0.2f; u.fogColor[1] = 0.4f; u.fogColor[2] = 0.6f;
        u.skyColor[0] = 0.1f; u.skyColor[1] = 0.3f; u.skyColor[2] = 0.9f;
        u.entityColor[0] = 1.0f; u.entityColor[1] = 0.0f; u.entityColor[2] = 0.0f; u.entityColor[3] = 0.5f;
        u.worldTime = 7440;
        u.worldDay = 42;
        u.frameTimeCounter = 123.45f;
        u.frameTime = 0.0166f;
        u.frameCounter = 9999;
        u.rainStrength = 0.7f;
        u.wetness = 0.35f;
        u.eyeBrightness[0] = 144;
        u.eyeBrightness[1] = 224;
        u.eyeBrightnessSmooth[0] = 128;
        u.eyeBrightnessSmooth[1] = 200;
        u.nightVision = 0.25f;
        u.blindness = 0.1f;
        u.darknessFactor = 0.05f;
        u.isEyeInWater = 1;
        u.near = 0.05f;
        u.far = 384.0f;
        u.setViewport(1920.0f, 1080.0f);
        u.screenBrightness = 0.85f;
        u.heldItemId = 50;
        u.heldBlockLightValue = 14;
        u.heldItemId2 = 89;
        u.heldBlockLightValue2 = 15;
        u.moonPhase = 6;
        u.dimensionId = -1;

        int pad = 13;
        byte[] bufA = new byte[pad + ShaderFrameUniforms.SERIALIZED_BYTES + 11];
        byte[] bufB = new byte[pad + ShaderFrameUniforms.SERIALIZED_BYTES + 11];
        Arrays.fill(bufA, (byte) 0xAA);
        Arrays.fill(bufB, (byte) 0x55);

        checkEq(ShaderFrameUniforms.SERIALIZED_BYTES, u.serializeToLittleEndian(bufA, pad), "write size A");
        checkEq(ShaderFrameUniforms.SERIALIZED_BYTES, u.serializeToLittleEndian(bufB, pad), "write size B");
        for (int i = 0; i < pad; i++) {
            checkEq((byte) 0xAA, bufA[i], "leading guard intact");
        }
        for (int i = pad + ShaderFrameUniforms.SERIALIZED_BYTES; i < bufA.length; i++) {
            checkEq((byte) 0xAA, bufA[i], "trailing guard intact");
        }
        for (int i = 0; i < ShaderFrameUniforms.SERIALIZED_BYTES; i++) {
            checkEq(bufA[pad + i], bufB[pad + i], "deterministic byte[" + i + "]");
        }

        // Verify exact header and pass_graph_rt.blood std140 offsets via ByteBuffer LE.
        ByteBuffer bb = ByteBuffer.wrap(bufA, pad, ShaderFrameUniforms.SERIALIZED_BYTES).slice().order(ByteOrder.LITTLE_ENDIAN);
        checkEq(ShaderFrameUniforms.UNIFORMS_MAGIC, bb.getInt(0), "header magic");
        checkEq(1, bb.getShort(4) & 0xFFFF, "header version");
        checkEq(53, bb.getShort(6) & 0xFFFF, "header fieldCount");
        checkEq(992, bb.getInt(8), "header totalBytes");
        checkEq(ShaderFrameUniforms.FLAG_HAS_PREVIOUS, bb.getInt(12), "header flags");
        int std = 16;
        checkEq(Float.floatToIntBits(u.gbufferModelView[0]), bb.getInt(std), "std gbufferMV[0]");
        checkEq(Float.floatToIntBits(u.shadowProjection[0]), bb.getInt(std + 448), "std shadowProj[0]");
        checkEq(Float.floatToIntBits(u.shadowProjectionInverse[0]), bb.getInt(std + 576), "std shadowProjInv[0]");
        checkEq(0, bb.getInt(std + 640 + 12), "sunPosition pad zero");
        checkEq(0, bb.getInt(std + 704 + 12), "cameraPosition pad zero");
        checkEq(0, bb.getInt(std + 876), "std pad0 zero");
        checkEq(Float.floatToIntBits(64.5f), bb.getInt(std + 824), "eyeAltitude == (float)camY");
        checkEq(Float.floatToIntBits(0.35f), bb.getInt(std + 832), "std wetness offset");
        checkEq(144, bb.getInt(std + 880), "std eyeBrightness.x");
        checkEq(200, bb.getInt(std + 892), "std eyeBrightnessSmooth.y");
        checkEq(0, bb.getInt(ShaderFrameUniforms.OFF_EXT_PAD0), "ext pad0 zero");
        checkEq(-1, bb.getInt(ShaderFrameUniforms.OFF_EXT_DIMENSION_ID), "ext dimensionId");

        // Round-trip preserves full f64 camera precision.
        ShaderFrameUniforms rt = new ShaderFrameUniforms();
        rt.deserializeFromLittleEndian(bufA, pad);
        checkEq(Double.doubleToLongBits(12345679.123456789), Double.doubleToLongBits(rt.cameraPosition[0]), "f64 camX");
        checkEq(Double.doubleToLongBits(12345678.901234567), Double.doubleToLongBits(rt.previousCameraPosition[0]), "f64 prevCamX");
        checkEq(u.worldTime, rt.worldTime, "rt worldTime");
        checkEq(u.worldDay, rt.worldDay, "rt worldDay");
        checkEq(u.frameCounter, rt.frameCounter, "rt frameCounter");
        checkEq(u.isEyeInWater, rt.isEyeInWater, "rt isEyeInWater");
        checkEq(Float.floatToIntBits(u.screenBrightness), Float.floatToIntBits(rt.screenBrightness), "rt screenBrightness");
        checkEq(u.heldItemId, rt.heldItemId, "rt heldItemId");
        checkEq(u.heldBlockLightValue, rt.heldBlockLightValue, "rt heldBlockLightValue");
        checkEq(u.heldItemId2, rt.heldItemId2, "rt heldItemId2");
        checkEq(u.heldBlockLightValue2, rt.heldBlockLightValue2, "rt heldBlockLightValue2");
        checkEq(u.moonPhase, rt.moonPhase, "rt moonPhase");
        checkEq(u.dimensionId, rt.dimensionId, "rt dimensionId");
        check(rt.hasCommittedFrame(), "rt hasCommittedFrame");

        // NaN payload canonicalization.
        u.wetness = Float.intBitsToFloat(0x7fc01234);
        byte[] nanA = new byte[ShaderFrameUniforms.SERIALIZED_BYTES];
        byte[] nanB = new byte[ShaderFrameUniforms.SERIALIZED_BYTES];
        u.serializeToLittleEndian(nanA, 0);
        u.wetness = Float.intBitsToFloat(0x7fffffff);
        u.serializeToLittleEndian(nanB, 0);
        check(Arrays.equals(nanA, nanB), "NaN payloads canonicalized identically");

        // Invalid slices and headers rejected.
        expectIllegalArg(() -> u.serializeToLittleEndian(null, 0), "null dst");
        expectIllegalArg(() -> u.serializeToLittleEndian(nanA, -1), "negative offset");
        expectIllegalArg(() -> u.serializeToLittleEndian(new byte[100], 0), "short dst");
        expectIllegalArg(() -> u.serializeToLittleEndian(nanA, 1), "offset overflow");
        byte[] bad = Arrays.copyOfRange(bufA, pad, pad + ShaderFrameUniforms.SERIALIZED_BYTES);
        bad[0] ^= 1;
        expectIllegalArg(() -> rt.deserializeFromLittleEndian(bad, 0), "bad magic");
        bad[0] ^= 1;
        bad[4] = 2;
        expectIllegalArg(() -> rt.deserializeFromLittleEndian(bad, 0), "bad version");
    }

    // -----------------------------------------------------------------------
    // 7. State machine & depthtex1 snapshot semantics
    // -----------------------------------------------------------------------

    private static void testStateMachineFullFrameAndDepthtex1Once() {
        FakeGl gl = new FakeGl();
        gl.boundFbo = 7;
        gl.boundProgram = 3;
        gl.viewportX = 17;
        gl.viewportY = 29;
        gl.viewportW = 1280;
        gl.viewportH = 720;

        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.configureFramebuffers(10, 11, 20, ShaderGbufferBridge.SHADOW_RES_2048);
        bridge.setDefaultDrawBuffers(new int[] {
                ShaderGbufferBridge.GL_COLOR_ATTACHMENT0,
                ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 + 1
        });
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_SOLID, 51);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_BASIC, 100);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, 113);
        // hand_water intentionally unset -> resolves to water (113).
        bridge.setStageDrawBuffers(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, new int[] {
                ShaderGbufferBridge.GL_COLOR_ATTACHMENT0,
                ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 + 1,
                ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 + 2
        });
        bridge.setEnabled(true);

        // Frame 1: shadow -> terrain -> water (blit #1) -> hand_water (NO blit #2) -> water again (NO blit).
        bridge.beginFrame();
        check(bridge.isInFrame(), "inFrame true");
        checkEq(10, gl.boundFbo, "gbufferFbo bound");

        check(bridge.beginShadowPass(), "shadow pass entered");
        checkEq(20, gl.boundFbo, "shadowFbo bound");
        checkEq(2048, gl.viewportW, "shadow viewport w");
        checkEq(2048, gl.viewportH, "shadow viewport h");
        checkEq(50, gl.boundProgram, "shadow program bound");

        checkEq(51, bridge.beginStage(ShaderGbufferBridge.STAGE_SHADOW_SOLID), "shadow_solid prog");
        checkEq(51, gl.boundProgram, "shadow_solid bound");
        bridge.endStage();
        checkEq(50, gl.boundProgram, "shadow root restored after sub-stage");
        check(bridge.isInShadowPass(), "still in shadow pass");

        bridge.endShadowPass();
        check(!bridge.isInShadowPass(), "shadow pass ended");
        checkEq(10, gl.boundFbo, "gbufferFbo restored after shadow");
        checkEq(17, gl.viewportX, "viewport x restored after shadow");
        checkEq(29, gl.viewportY, "viewport y restored after shadow");
        checkEq(1280, gl.viewportW, "viewport w restored after shadow");
        checkEq(720, gl.viewportH, "viewport h restored after shadow");
        checkEq(3, gl.boundProgram, "program restored after shadow");

        checkEq(104, bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "terrain prog");
        checkEq(104, gl.boundProgram, "terrain bound");
        checkEq(0, gl.blitCount, "no blit during terrain");
        checkEq(3, gl.lastDrawBuffers.length, "terrain MRT draw buffers");
        bridge.endStage();
        checkEq(3, gl.boundProgram, "program restored after terrain");

        checkEq(113, bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER), "water prog");
        checkEq(1, gl.blitCount, "depthtex1 blit triggered ONCE on water");
        checkEq(10, gl.lastBlitSrcFbo, "blit src == gbufferFbo");
        checkEq(11, gl.lastBlitDstFbo, "blit dst == depthtex1Fbo");
        checkEq(1280, gl.lastBlitSrcW, "blit srcW");
        checkEq(720, gl.lastBlitSrcH, "blit srcH");
        check(bridge.isDepthtex1CopiedThisFrame(), "depthtex1CopiedThisFrame true");
        bridge.endStage();

        checkEq(113, bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_HAND_WATER), "hand_water falls back to water");
        checkEq(1, gl.blitCount, "NO 2nd blit on hand_water");
        bridge.endStage();

        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
        checkEq(1, gl.blitCount, "NO 3rd blit on repeated water");
        bridge.endStage();

        bridge.endFrame();
        check(!bridge.isInFrame(), "inFrame false");
        checkEq(7, gl.boundFbo, "host FBO restored on endFrame");
        checkEq(3, gl.boundProgram, "host program restored on endFrame");
        checkEq(17, gl.viewportX, "host viewportX restored");
        checkEq(29, gl.viewportY, "host viewportY restored");
        checkEq(1280, gl.viewportW, "host viewportW restored");
        checkEq(720, gl.viewportH, "host viewportH restored");
        checkEq(1L, bridge.getDepthtex1CopyCount(), "cumulative copy count 1");

        // Frame 2: water without prior opaque stage does NOT trigger blit; then entities -> hand_water triggers blit.
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
        checkEq(1, gl.blitCount, "no blit when only sky preceded water");
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES);
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_HAND_WATER);
        checkEq(2, gl.blitCount, "blit triggered once after entities -> hand_water");
        // Omit endStage() intentionally: endFrame() must restore program/FBO/viewport anyway.
        bridge.endFrame();
        checkEq(7, gl.boundFbo, "host FBO restored without explicit endStage");
        checkEq(3, gl.boundProgram, "host program restored without explicit endStage");
        checkEq(2L, bridge.getDepthtex1CopyCount(), "cumulative copy count 2");
    }

    private static void testShadowPassResolutionsAndExceptionSafety() {
        HostDiagRing diag = new HostDiagRing();
        FakeGl gl = new FakeGl();
        gl.boundFbo = 4;
        gl.boundProgram = 9;
        gl.viewportX = 0;
        gl.viewportY = 0;
        gl.viewportW = 800;
        gl.viewportH = 600;
        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl, new ShaderFrameUniforms(), diag);
        bridge.setShadowFbo(30);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 60);
        bridge.setEnabled(true);

        // Verify 1024, 2048, 4096 resolutions.
        for (int res : new int[] {
                ShaderGbufferBridge.SHADOW_RES_1024,
                ShaderGbufferBridge.SHADOW_RES_2048,
                ShaderGbufferBridge.SHADOW_RES_4096 }) {
            bridge.setShadowResolution(res);
            check(bridge.beginShadowPass(), "shadow pass enter res=" + res);
            checkEq(res, gl.viewportW, "shadow viewportW=" + res);
            checkEq(res, gl.viewportH, "shadow viewportH=" + res);
            bridge.endShadowPass();
            checkEq(4, gl.boundFbo, "FBO restored res=" + res);
            checkEq(800, gl.viewportW, "viewportW restored res=" + res);
            checkEq(600, gl.viewportH, "viewportH restored res=" + res);
            checkEq(9, gl.boundProgram, "program restored res=" + res);
        }

        // Exception inside shadow pass body restores state via try/finally.
        boolean caught = false;
        try {
            bridge.beginShadowPass();
            throw new IllegalStateException("simulated render error");
        } catch (IllegalStateException expected) {
            caught = true;
        } finally {
            bridge.endShadowPass();
        }
        check(caught, "body exception propagated");
        check(!bridge.isInShadowPass(), "inShadowPass cleared after body exception");
        checkEq(4, gl.boundFbo, "FBO restored after body exception");
        checkEq(800, gl.viewportW, "viewport restored after body exception");
        checkEq(9, gl.boundProgram, "program restored after body exception");

        // Exception mid-beginShadowPass (during useProgram) still restores FBO & viewport in finally.
        gl.throwOnUseProgram = 60;
        caught = false;
        try {
            bridge.beginShadowPass();
        } catch (RuntimeException expected) {
            caught = true;
        } finally {
            gl.throwOnUseProgram = -1;
            bridge.endShadowPass();
        }
        check(caught, "mid-setup exception propagated");
        check(!bridge.isInShadowPass(), "inShadowPass cleared after mid-setup exception");
        checkEq(4, gl.boundFbo, "FBO restored after mid-setup exception");
        checkEq(800, gl.viewportW, "viewport restored after mid-setup exception");

        // Failure inside endShadowPass.bindFramebuffer still restores viewport & program and logs warning.
        bridge.beginShadowPass();
        gl.throwOnBindFbo = 4;
        caught = false;
        try {
            bridge.endShadowPass();
        } catch (RuntimeException expected) {
            caught = true;
        } finally {
            gl.throwOnBindFbo = -1;
        }
        check(caught, "restore exception propagated");
        check(!bridge.isInShadowPass(), "inShadowPass cleared even on restore failure");
        checkEq(800, gl.viewportW, "viewport still restored despite bindFramebuffer failure");
        checkEq(9, gl.boundProgram, "program still restored despite bindFramebuffer failure");
        check(diag.totalRecorded() >= 1L, "diagnostic logged on restore failure");
        gl.boundFbo = 4;

        // Unclosed shadow pass inside beginFrame/endFrame is unwound automatically.
        bridge.setGbufferFbo(12);
        bridge.beginFrame();
        bridge.beginShadowPass();
        bridge.endFrame();
        check(!bridge.isInFrame(), "inFrame cleared");
        check(!bridge.isInShadowPass(), "unclosed shadow pass cleared by endFrame");
        checkEq(4, gl.boundFbo, "host FBO restored by endFrame");
        checkEq(800, gl.viewportW, "host viewport restored by endFrame");
        checkEq(9, gl.boundProgram, "host program restored by endFrame");

        // Minimal GlCallbacks (default getViewport returns false) falls back to setViewportSize.
        MinimalFakeGl minGl = new MinimalFakeGl();
        minGl.fbo = 2;
        minGl.prog = 1;
        ShaderGbufferBridge minBridge = new ShaderGbufferBridge(minGl);
        minBridge.setViewportSize(640, 480);
        minBridge.setShadowFbo(15);
        minBridge.setShadowResolution(1024);
        minBridge.setEnabled(true);
        minBridge.beginFrame();
        minBridge.beginShadowPass();
        checkEq(1024, minGl.vw, "minimal shadow vw");
        minBridge.endShadowPass();
        checkEq(640, minGl.vw, "minimal restored vw");
        checkEq(480, minGl.vh, "minimal restored vh");
        minBridge.endFrame();
    }

    // -----------------------------------------------------------------------
    // 8. Strict zero-overhead bypass when disabled
    // -----------------------------------------------------------------------

    private static void testDisabledZeroOverheadBypass() {
        FakeGl gl = new FakeGl();
        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.configureFramebuffers(10, 11, 20, 2048);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, 113);
        check(!bridge.isEnabled(), "disabled by default");

        runFullCycle(bridge);
        checkEq(0, gl.totalCalls, "0 GL calls when disabled initially");
        check(!bridge.isInFrame(), "not inFrame when disabled");
        check(!bridge.isInShadowPass(), "not inShadowPass when disabled");
        checkEq(ShaderGbufferBridge.STAGE_NONE, bridge.getCurrentStage(), "stage NONE when disabled");
        checkEq(0L, bridge.getDepthtex1CopyCount(), "0 copies when disabled");
        checkEq(0, bridge.getUniforms().frameCounter, "frameCounter unchanged when disabled");

        // Enable then disable again -> back to 0 GL calls.
        bridge.setEnabled(true);
        bridge.setEnabled(false);
        runFullCycle(bridge);
        checkEq(0, gl.totalCalls, "0 GL calls after toggling off");
    }

    private static void runFullCycle(ShaderGbufferBridge bridge) {
        bridge.beginFrame();
        bridge.beginFrame(0.016f);
        bridge.setChunkOffset(16.0f, 32.0f, -48.0f);
        bridge.setAlphaTestRef(0.5f);
        bridge.setEntityColor(1.0f, 0.0f, 0.0f, 0.3f);
        bridge.setEntityId(42);
        bridge.resetTextureMatrices();
        check(!bridge.beginShadowPass(), "beginShadowPass returns false when disabled");
        checkEq(0, bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "beginStage returns 0 when disabled");
        bridge.endStage();
        checkEq(0, bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER), "water returns 0 when disabled");
        bridge.endStage();
        bridge.endShadowPass();
        bridge.endFrame();
    }

    // -----------------------------------------------------------------------
    // 9. Reflective LWJGL 3 & LWJGL 2 MethodHandle callbacks
    // -----------------------------------------------------------------------

    private static void testReflectiveLwjgl3AndLwjgl2Callbacks() {
        HostDiagRing diag = new HostDiagRing();
        ClassLoader empty = new ClassLoader(null) {};
        check(Lwjgl3GlCallbacks.bind(empty, diag) == null, "LWJGL3 absent -> null");
        check(Lwjgl2GlCallbacks.bind(empty, diag) == null, "LWJGL2 absent -> null");
        check(diag.totalRecorded() >= 2L, "absent bindings logged to diag");

        FakeLwjgl3.reset();
        Lwjgl3GlCallbacks cb3 = Lwjgl3GlCallbacks.bindFromClasses(
                FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3.class, diag);
        check(cb3 != null, "LWJGL3 bound to fake");
        cb3.bindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 5);
        checkEq(5, cb3.getBoundFramebuffer(), "LWJGL3 boundFbo");
        cb3.useProgram(12);
        checkEq(12, cb3.getBoundProgram(), "LWJGL3 boundProg");
        cb3.viewport(1, 2, 300, 200);
        int[] vp = new int[4];
        check(cb3.getViewport(vp), "LWJGL3 getViewport");
        checkEq(300, vp[2], "LWJGL3 vp w");
        checkEq(200, vp[3], "LWJGL3 vp h");
        cb3.activeTexture(ShaderGbufferBridge.GL_TEXTURE0 + 3);
        cb3.bindTexture2D(77);
        checkEq(ShaderGbufferBridge.GL_TEXTURE0 + 3, FakeLwjgl3.activeTex, "LWJGL3 activeTex");
        checkEq(77, FakeLwjgl3.boundTex2D, "LWJGL3 bindTex2D");
        cb3.drawBuffers(null);
        checkEq(ShaderGbufferBridge.GL_NONE, FakeLwjgl3.drawBufs[0], "LWJGL3 null drawBuffers -> GL_NONE");
        FakeLwjgl3.readFbo = 8;
        FakeLwjgl3.drawFbo = 9;
        cb3.blitDepth(10, 11, 640, 480, 640, 480);
        checkEq(1, FakeLwjgl3.blits, "LWJGL3 blit called");
        checkEq(8, FakeLwjgl3.readFbo, "LWJGL3 readFbo restored");
        checkEq(9, FakeLwjgl3.drawFbo, "LWJGL3 drawFbo restored");
        checkEq(7, cb3.getUniformLocation(12, "marrow_TextureMatrix"), "LWJGL3 getUniformLocation");
        float[] mats3 = new float[ShaderGbufferBridge.TEXTURE_MATRIX_FLOATS];
        ShaderGbufferBridge.computeVanillaLightmapTextureMatrix(mats3, 16);
        cb3.uniformMatrix4fv(7, 8, false, mats3);
        checkEq(7, FakeLwjgl3.lastMatLoc, "LWJGL3 mat4 loc");
        check(!FakeLwjgl3.lastMatTranspose, "LWJGL3 mat4 transpose=false");
        checkEq(128, FakeLwjgl3.lastMatLen, "LWJGL3 mat4 length 128");
        checkNear(0.03125f, FakeLwjgl3.lastMat12Slot1, 1.0e-7f, "LWJGL3 mat4 slot1 bias");
        cb3.uniformMatrix4fv(7, 2, true, mats3);
        checkEq(32, FakeLwjgl3.lastMatLen, "LWJGL3 mat4 sliced length 32");
        check(FakeLwjgl3.lastMatTranspose, "LWJGL3 mat4 transpose=true");
        cb3.uniform1i(11, 10042);
        checkEq(10042, FakeLwjgl3.last1i, "LWJGL3 uniform1i");
        cb3.uniform1f(12, 0.5f);
        checkNear(0.5f, FakeLwjgl3.last1f, 1.0e-7f, "LWJGL3 uniform1f");
        cb3.uniform3f(13, 16.0f, -8.0f, 32.0f);
        checkNear(-8.0f, FakeLwjgl3.last3fY, 1.0e-7f, "LWJGL3 uniform3f");
        cb3.uniform4f(14, 1.0f, 0.2f, 0.3f, 0.4f);
        checkNear(0.4f, FakeLwjgl3.last4fW, 1.0e-7f, "LWJGL3 uniform4f");
        expectIllegalArg(() -> cb3.uniformMatrix4fv(7, 9, false, mats3), "LWJGL3 mat4 short array");

        FakeLwjgl2.reset();
        Lwjgl2GlCallbacks cb2 = Lwjgl2GlCallbacks.bindFromClasses(
                FakeLwjgl2.class, FakeLwjgl2.class, FakeLwjgl2.class,
                null, FakeLwjgl2Ext.class, FakeLwjgl2Ext.class, diag);
        check(cb2 != null, "LWJGL2 bound via EXT fallback");
        cb2.bindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 6);
        checkEq(6, cb2.getBoundFramebuffer(), "LWJGL2 boundFbo");
        cb2.useProgram(14);
        checkEq(14, cb2.getBoundProgram(), "LWJGL2 boundProg");
        cb2.viewport(3, 4, 500, 400);
        check(cb2.getViewport(vp), "LWJGL2 getViewport");
        check(FakeLwjgl2.lastIntBufWasDirectAnd16, "LWJGL2 IntBuffer direct & capacity >= 16");
        checkEq(500, vp[2], "LWJGL2 vp w");
        cb2.drawBuffers(new int[] { ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 });
        checkEq(ShaderGbufferBridge.GL_COLOR_ATTACHMENT0, FakeLwjgl2.lastDrawBuf0, "LWJGL2 drawBuf0");
        cb2.activeTexture(ShaderGbufferBridge.GL_TEXTURE0 + 1);
        cb2.bindTexture2D(88);
        checkEq(88, FakeLwjgl2.boundTex2D, "LWJGL2 bindTex2D");
        FakeLwjgl2.readFbo = 13;
        FakeLwjgl2.drawFbo = 15;
        cb2.blitDepth(20, 21, 320, 240, 320, 240);
        checkEq(1, FakeLwjgl2Ext.blits, "LWJGL2 EXT blit called");
        checkEq(13, FakeLwjgl2.readFbo, "LWJGL2 readFbo restored");
        checkEq(15, FakeLwjgl2.drawFbo, "LWJGL2 drawFbo restored");
        checkEq(9, cb2.getUniformLocation(14, "marrow_TextureMatrix"), "LWJGL2 getUniformLocation");
        cb2.uniformMatrix4fv(9, 8, false, mats3);
        checkEq(9, FakeLwjgl2.lastMatLoc, "LWJGL2 mat4 loc");
        check(FakeLwjgl2.lastMatBufDirect, "LWJGL2 mat4 FloatBuffer direct");
        checkEq(128, FakeLwjgl2.lastMatRemaining, "LWJGL2 mat4 remaining 128");
        checkNear(0.03125f, FakeLwjgl2.lastMat12Slot1, 1.0e-7f, "LWJGL2 mat4 slot1 bias");
        cb2.uniform1i(21, 77);
        checkEq(77, FakeLwjgl2.last1i, "LWJGL2 uniform1i");
        cb2.uniform1f(22, 0.1f);
        checkNear(0.1f, FakeLwjgl2.last1f, 1.0e-7f, "LWJGL2 uniform1f");
        cb2.uniform3f(23, 3.0f, 4.0f, 5.0f);
        checkNear(5.0f, FakeLwjgl2.last3fZ, 1.0e-7f, "LWJGL2 uniform3f");
        cb2.uniform4f(24, 0.5f, 0.6f, 0.7f, 0.8f);
        checkNear(0.8f, FakeLwjgl2.last4fW, 1.0e-7f, "LWJGL2 uniform4f");
        expectIllegalArg(() -> cb2.uniformMatrix4fv(9, 9, false, mats3), "LWJGL2 mat4 short array");
    }

    private static void testVertexAttrLocationsAndLightmapMatrix() {
        checkEq(0, ShaderGbufferBridge.ATTR_LOC_POSITION, "ATTR_LOC_POSITION");
        checkEq(1, ShaderGbufferBridge.ATTR_LOC_COLOR, "ATTR_LOC_COLOR");
        checkEq(2, ShaderGbufferBridge.ATTR_LOC_UV0, "ATTR_LOC_UV0");
        checkEq(3, ShaderGbufferBridge.ATTR_LOC_LIGHTMAP, "ATTR_LOC_LIGHTMAP");
        checkEq(4, ShaderGbufferBridge.ATTR_LOC_NORMAL, "ATTR_LOC_NORMAL");
        checkEq(5, ShaderGbufferBridge.ATTR_LOC_MC_ENTITY, "ATTR_LOC_MC_ENTITY");
        checkEq(6, ShaderGbufferBridge.ATTR_LOC_MC_MID_TEX_COORD, "ATTR_LOC_MC_MID_TEX_COORD");
        checkEq(7, ShaderGbufferBridge.ATTR_LOC_AT_TANGENT, "ATTR_LOC_AT_TANGENT");
        checkEq(8, ShaderGbufferBridge.ATTR_LOC_AT_MID_BLOCK, "ATTR_LOC_AT_MID_BLOCK");
        checkEq(9, ShaderGbufferBridge.ATTR_LOC_UV1, "ATTR_LOC_UV1");
        checkEq(10, ShaderGbufferBridge.ATTR_LOC_FOG_COORD, "ATTR_LOC_FOG_COORD");
        checkEq(11, ShaderGbufferBridge.ATTR_LOC_COUNT, "ATTR_LOC_COUNT");
        checkEq(27, ShaderGbufferBridge.STAGE_TABLE_SIZE, "STAGE_TABLE_SIZE == 27");
        checkEq(8, ShaderGbufferBridge.TEXTURE_MATRIX_COUNT, "TEXTURE_MATRIX_COUNT");
        checkEq(128, ShaderGbufferBridge.TEXTURE_MATRIX_FLOATS, "TEXTURE_MATRIX_FLOATS");

        float[] lm = new float[16];
        Arrays.fill(lm, 99.0f);
        ShaderGbufferBridge.computeVanillaLightmapTextureMatrix(lm, 0);
        checkNear(1.0f / 256.0f, lm[0], 0.0f, "lm m00");
        checkNear(1.0f / 256.0f, lm[5], 0.0f, "lm m11");
        checkNear(1.0f, lm[10], 0.0f, "lm m22");
        checkNear(0.03125f, lm[12], 0.0f, "lm m03");
        checkNear(0.03125f, lm[13], 0.0f, "lm m13");
        checkNear(0.0f, lm[14], 0.0f, "lm m23");
        checkNear(1.0f, lm[15], 0.0f, "lm m33");

        // Column-major transform of (0, 0, 0, 1) and (240, 240, 0, 1) plus all 16x16 texel centers.
        float u0 = lm[0] * 0.0f + lm[4] * 0.0f + lm[12];
        float v0 = lm[1] * 0.0f + lm[5] * 0.0f + lm[13];
        checkNear(0.03125f, u0, 0.0f, "(0,0) -> u=0.03125");
        checkNear(0.03125f, v0, 0.0f, "(0,0) -> v=0.03125");
        float uMax = lm[0] * 240.0f + lm[4] * 240.0f + lm[12];
        float vMax = lm[1] * 240.0f + lm[5] * 240.0f + lm[13];
        checkNear(0.96875f, uMax, 0.0f, "(240,240) -> u=0.96875");
        checkNear(0.96875f, vMax, 0.0f, "(240,240) -> v=0.96875");
        for (int bx = 0; bx < 16; bx++) {
            float want = (bx + 0.5f) / 16.0f;
            float got = lm[0] * (bx * 16.0f) + lm[12];
            checkNear(want, got, 1.0e-7f, "texel center level " + bx);
        }

        // Non-zero offset writes exactly [16..31] without touching sentinels.
        float[] padded = new float[40];
        Arrays.fill(padded, -7.0f);
        ShaderGbufferBridge.computeVanillaLightmapTextureMatrix(padded, 16);
        checkNear(-7.0f, padded[15], 0.0f, "sentinel before");
        checkNear(0.03125f, padded[28], 0.0f, "padded m03");
        checkNear(1.0f, padded[31], 0.0f, "padded m33");
        checkNear(-7.0f, padded[32], 0.0f, "sentinel after");

        expectIllegalArg(() -> ShaderGbufferBridge.computeVanillaLightmapTextureMatrix(null, 0), "null out16");
        expectIllegalArg(() -> ShaderGbufferBridge.computeVanillaLightmapTextureMatrix(lm, -1), "neg offset");
        expectIllegalArg(() -> ShaderGbufferBridge.computeVanillaLightmapTextureMatrix(lm, 1), "short out16");
        expectIllegalArg(() -> ShaderGbufferBridge.computeVanillaLightmapTextureMatrix(lm, Integer.MAX_VALUE), "max offset");
        expectIllegalArg(() -> ShaderGbufferBridge.computeVanillaLightmapTextureMatrix(new float[15], 0), "len 15");

        // Canonical cutout alphaTestRef helper.
        checkNear(0.1f, ShaderGbufferBridge.defaultAlphaTestRef("gbuffers_terrain_cutout"), 0.0f, "gbuffers_terrain_cutout");
        checkNear(0.5f, ShaderGbufferBridge.defaultAlphaTestRef("gbuffers_terrain_cutout_mip"), 0.0f, "gbuffers_terrain_cutout_mip");
        checkNear(0.5f, ShaderGbufferBridge.defaultAlphaTestRef("minecraft:pipeline/cutout_mipped"), 0.0f, "cutout_mipped");
        checkNear(0.1f, ShaderGbufferBridge.defaultAlphaTestRef("RenderType[cutout:composite(x)]"), 0.0f, "RenderType cutout");
        checkNear(0.1f, ShaderGbufferBridge.defaultAlphaTestRef("entity_cutout_no_cull"), 0.0f, "entity_cutout_no_cull");
        checkNear(0.0f, ShaderGbufferBridge.defaultAlphaTestRef("solid"), 0.0f, "solid");
        checkNear(0.0f, ShaderGbufferBridge.defaultAlphaTestRef(null), 0.0f, "null");
    }

    private static void testGbufferUniformUploadsAndCaching() {
        FakeGl gl = new FakeGl();
        gl.setUniformLocation(104, "marrow_TextureMatrix", 1);
        gl.setUniformLocation(104, "chunkOffset", 2);
        gl.setUniformLocation(104, "alphaTestRef", 3);
        gl.setUniformLocation(104, "entityColor", 4);
        gl.setUniformLocation(104, "entityId", 5);
        // Program 105 uses array element [0] name and exposes only marrow_TextureMatrix[0] + entityId.
        gl.setUniformLocation(105, "marrow_TextureMatrix[0]", 10);
        gl.setUniformLocation(105, "entityId", 11);
        // Shadow program 50 should not trigger gbuffer uniform uploads on bind.
        gl.setUniformLocation(50, "marrow_TextureMatrix", 20);

        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setShadowFbo(30);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES, 105);
        bridge.setEnabled(true);

        checkEq(-1, bridge.getEntityId(), "default entityId -1");
        checkNear(0.1f, bridge.getAlphaTestRef(), 0.0f, "default alphaTestRef 0.1");

        bridge.beginFrame();
        check(bridge.beginShadowPass(), "shadow entered");
        bridge.beginStage(ShaderGbufferBridge.STAGE_SHADOW_SOLID);
        checkEq(0, gl.mat4UploadCount, "no marrow_TextureMatrix upload during shadow");
        bridge.endStage();
        bridge.endShadowPass();

        // Bind gbuffers_terrain: uploads marrow_TextureMatrix[8], chunkOffset, alphaTestRef, entityColor, entityId.
        int lookupsBeforeTerrain = gl.uniformLookupCount;
        bridge.setChunkOffset(16.0f, 64.0f, -32.0f);
        bridge.setEntityColor(1.0f, 0.0f, 0.0f, 0.35f);
        bridge.setEntityId(1001);
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        checkEq(1, gl.mat4UploadCount, "mat4 uploaded once on terrain bind");
        checkEq(1, gl.lastMat4Loc, "mat4 loc 1");
        checkEq(8, gl.lastMat4Count, "mat4 count 8");
        check(!gl.lastMat4Transpose, "mat4 transpose false");
        checkNearIdentity(Arrays.copyOfRange(gl.lastMat4Data, 0, 16), 0.0f, "slot 0 identity");
        checkNear(1.0f / 256.0f, gl.lastMat4Data[16], 0.0f, "slot 1 m00");
        checkNear(0.03125f, gl.lastMat4Data[28], 0.0f, "slot 1 m03");
        checkNear(0.03125f, gl.lastMat4Data[29], 0.0f, "slot 1 m13");
        for (int s = 2; s < 8; s++) {
            checkNearIdentity(Arrays.copyOfRange(gl.lastMat4Data, s * 16, (s + 1) * 16), 0.0f, "slot " + s + " identity");
        }
        checkEq(2, gl.lastVec3Loc, "chunkOffset loc");
        checkNear(16.0f, gl.lastVec3[0], 0.0f, "chunkOffset x");
        checkNear(64.0f, gl.lastVec3[1], 0.0f, "chunkOffset y");
        checkNear(-32.0f, gl.lastVec3[2], 0.0f, "chunkOffset z");
        checkEq(3, gl.lastFloatLoc, "alphaTestRef loc");
        checkNear(0.1f, gl.lastFloatVal, 0.0f, "alphaTestRef 0.1");
        checkEq(4, gl.lastVec4Loc, "entityColor loc");
        checkNear(1.0f, gl.lastVec4[0], 0.0f, "entityColor r");
        checkNear(0.35f, gl.lastVec4[3], 1.0e-7f, "entityColor a");
        checkEq(5, gl.lastIntLoc, "entityId loc");
        checkEq(1001, gl.lastIntVal, "entityId 1001");

        // Live per-draw updates while terrain is active upload immediately with 0 extra lookups.
        int lookupsAfterFirstBind = gl.uniformLookupCount;
        checkEq(9, lookupsAfterFirstBind - lookupsBeforeTerrain, "9 uniform lookups on first bind of prog 104");
        bridge.setChunkOffset(Float.NaN, 12.0f, Float.POSITIVE_INFINITY);
        checkNear(0.0f, gl.lastVec3[0], 0.0f, "NaN chunkOffset x -> 0");
        checkNear(12.0f, gl.lastVec3[1], 0.0f, "live chunkOffset y");
        checkNear(0.0f, gl.lastVec3[2], 0.0f, "Inf chunkOffset z -> 0");
        float[] co = new float[3];
        bridge.getChunkOffset(co);
        checkNear(12.0f, co[1], 0.0f, "getChunkOffset y");

        bridge.setAlphaTestRef(0.5f);
        checkNear(0.5f, gl.lastFloatVal, 0.0f, "live alphaTestRef 0.5");
        bridge.setEntityColor(0.2f, 0.4f, 0.6f, 0.8f);
        checkNear(0.6f, gl.lastVec4[2], 1.0e-7f, "live entityColor b");
        bridge.setEntityId(2026);
        checkEq(2026, gl.lastIntVal, "live entityId 2026");

        float[] customTex0 = new float[16];
        ShaderGbufferBridge.setIdentity4x4(customTex0);
        customTex0[12] = 0.25f;
        bridge.setTextureMatrix(0, customTex0);
        checkNear(0.25f, gl.lastMat4Data[12], 0.0f, "live tex0 matrix m03");
        float[] readBack = new float[16];
        bridge.getTextureMatrix(0, readBack);
        checkNear(0.25f, readBack[12], 0.0f, "getTextureMatrix slot 0");
        bridge.resetTextureMatrices();
        checkNear(0.0f, gl.lastMat4Data[12], 0.0f, "resetTextureMatrices restores slot 0");
        checkNear(0.03125f, gl.lastMat4Data[28], 0.0f, "resetTextureMatrices keeps slot 1 lightmap");
        checkEq(lookupsAfterFirstBind, gl.uniformLookupCount, "0 extra lookups on live updates");
        bridge.endStage();

        // Per-stage alphaTestRef override and cache hit on re-bind.
        bridge.setStageAlphaTestRef(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 0.5f);
        bridge.setAlphaTestRef(0.1f);
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        checkNear(0.5f, gl.lastFloatVal, 0.0f, "stage alphaTestRef override 0.5");
        checkEq(lookupsAfterFirstBind, gl.uniformLookupCount, "0 extra lookups on re-bind");
        bridge.endStage();
        bridge.setStageAlphaTestRef(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, Float.NaN);

        // Unchanged setStagePrograms keeps cache intact; invalidateUniformLocationCache forces re-query.
        int[] sameProgs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
        sameProgs[ShaderGbufferBridge.STAGE_SHADOW] = 50;
        sameProgs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 104;
        sameProgs[ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES] = 105;
        bridge.setStagePrograms(sameProgs);
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        checkNear(0.1f, gl.lastFloatVal, 0.0f, "cleared stage override falls back to 0.1");
        checkEq(lookupsAfterFirstBind, gl.uniformLookupCount, "unchanged setStagePrograms keeps cache");
        bridge.endStage();

        bridge.invalidateUniformLocationCache();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        checkEq(lookupsAfterFirstBind + 9, gl.uniformLookupCount, "invalidate forces re-query");
        bridge.endStage();

        // Program 105 resolves marrow_TextureMatrix[0] fallback and entityId=2026.
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES);
        checkEq(10, gl.lastMat4Loc, "prog 105 marrow_TextureMatrix[0] fallback loc");
        checkEq(11, gl.lastIntLoc, "prog 105 entityId loc");
        checkEq(2026, gl.lastIntVal, "prog 105 entityId 2026");
        bridge.endStage();
        bridge.endFrame();

        // MinimalFakeGl (default no-op GlCallbacks) stays compatible.
        ShaderGbufferBridge minBridge = new ShaderGbufferBridge(new MinimalFakeGl());
        minBridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 1);
        minBridge.setEnabled(true);
        minBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        minBridge.setChunkOffset(1.0f, 2.0f, 3.0f);
        minBridge.setAlphaTestRef(0.5f);
        minBridge.setEntityColor(1.0f, 0.0f, 0.0f, 1.0f);
        minBridge.setEntityId(9);
        minBridge.endStage();

        expectIllegalArg(() -> bridge.setTextureMatrix(-1, customTex0), "slot -1");
        expectIllegalArg(() -> bridge.setTextureMatrix(8, customTex0), "slot 8");
        expectIllegalArg(() -> bridge.getTextureMatrix(8, readBack), "get slot 8");
        expectIllegalArg(() -> bridge.getChunkOffset(new float[2]), "out3 short");
        expectIllegalArg(() -> bridge.setStageAlphaTestRef(0, 0.5f), "invalid stage alphaTestRef");
    }

    private static void testDistinctReadDrawFramebufferRestore() {
        HostDiagRing diag = new HostDiagRing();
        FakeGl gl = new FakeGl();
        gl.boundFbo = 7;
        gl.boundReadFbo = 19;
        gl.boundProgram = 3;
        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl, new ShaderFrameUniforms(), diag);
        bridge.configureFramebuffers(11, 0, 23, 1024);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 41);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 42);
        bridge.setEnabled(true);

        bridge.beginFrame();
        checkEq(11, gl.boundFbo, "frame bound draw FBO");
        checkEq(11, gl.boundReadFbo, "frame bound read FBO");

        // Distinct read/draw right before shadow pass.
        gl.boundFbo = 11;
        gl.boundReadFbo = 29;
        check(bridge.beginShadowPass(), "entered shadow pass");
        checkEq(23, gl.boundFbo, "shadow bound draw FBO");
        checkEq(23, gl.boundReadFbo, "shadow bound read FBO");
        bridge.endShadowPass();
        checkEq(11, gl.boundFbo, "shadow restored draw FBO");
        checkEq(29, gl.boundReadFbo, "shadow restored distinct read FBO");

        // Exception when restoring read FBO still restores draw FBO.
        gl.boundFbo = 11;
        gl.boundReadFbo = 31;
        bridge.beginShadowPass();
        gl.throwOnBindFbo = 31;
        boolean threw = false;
        try {
            bridge.endShadowPass();
        } catch (RuntimeException expected) {
            threw = true;
        } finally {
            gl.throwOnBindFbo = -1;
        }
        check(threw, "read FBO restore failure propagated");
        checkEq(11, gl.boundFbo, "draw FBO still restored when read FBO restore throws");

        // endFrame restores original distinct frame read/draw FBOs even if useProgram throws.
        gl.throwOnUseProgram = 3;
        threw = false;
        try {
            bridge.endFrame();
        } catch (RuntimeException expected) {
            threw = true;
        } finally {
            gl.throwOnUseProgram = -1;
        }
        check(threw, "useProgram failure propagated from endFrame");
        check(!bridge.isInFrame(), "inFrame cleared in finally");
        checkEq(7, gl.boundFbo, "frame restored draw FBO in finally");
        checkEq(19, gl.boundReadFbo, "frame restored distinct read FBO in finally");

        // Verify LWJGL 3 and LWJGL 2 reflective callbacks report distinct read binding.
        FakeLwjgl3.reset();
        FakeLwjgl3.drawFbo = 12;
        FakeLwjgl3.readFbo = 34;
        Lwjgl3GlCallbacks cb3 = Lwjgl3GlCallbacks.bindFromClasses(
                FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3.class, diag);
        checkEq(12, cb3.getBoundFramebuffer(), "LWJGL3 draw binding");
        checkEq(34, cb3.getBoundReadFramebuffer(), "LWJGL3 read binding");

        FakeLwjgl2.reset();
        FakeLwjgl2.drawFbo = 15;
        FakeLwjgl2.readFbo = 47;
        Lwjgl2GlCallbacks cb2 = Lwjgl2GlCallbacks.bindFromClasses(
                FakeLwjgl2.class, FakeLwjgl2.class, FakeLwjgl2.class,
                null, FakeLwjgl2Ext.class, FakeLwjgl2Ext.class, diag);
        checkEq(15, cb2.getBoundFramebuffer(), "LWJGL2 draw binding");
        checkEq(47, cb2.getBoundReadFramebuffer(), "LWJGL2 read binding");
    }

    private static void testDepthScratchFboLazyCreateAndRelease() {
        HostDiagRing diag = new HostDiagRing();
        FakeGl gl = new FakeGl();
        gl.boundFbo = 5;
        gl.boundReadFbo = 17;
        gl.nextGenFbo = 90;
        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl, new ShaderFrameUniforms(), diag);
        bridge.configureFramebuffers(10, 0, 0, 1024);
        bridge.setDepthtex1Texture(55);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 101);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, 102);
        bridge.setEnabled(true);

        checkEq(0, bridge.getOwnedDepthScratchFbo(), "scratch FBO not created until translucent transition");
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        checkEq(0, gl.genFboCount, "no scratch FBO during opaque stage");
        gl.boundReadFbo = 44;
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
        checkEq(1, gl.genFboCount, "scratch FBO lazily created once");
        checkEq(90, bridge.getOwnedDepthScratchFbo(), "owned scratch FBO cached");
        checkEq(ShaderGbufferBridge.GL_DEPTH_ATTACHMENT, gl.lastAttachedPoint, "attached GL_DEPTH_ATTACHMENT");
        checkEq(55, gl.lastAttachedTex, "attached depthtex1 texture 55");
        checkEq(10, gl.boundFbo, "draw FBO restored after scratch FBO setup");
        checkEq(44, gl.boundReadFbo, "read FBO restored after scratch FBO setup");
        checkEq(1, gl.blitCount, "blit executed into scratch FBO");
        checkEq(10, gl.lastBlitSrcFbo, "blit src is gbuffer FBO");
        checkEq(90, gl.lastBlitDstFbo, "blit dst is scratch FBO");
        bridge.endFrame();

        // Frame 2 reuses cached scratch FBO without regenerating or re-attaching.
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
        checkEq(1, gl.genFboCount, "scratch FBO reused on frame 2");
        checkEq(1, gl.attachCount, "depth attachment reused when texture unchanged");
        checkEq(2, gl.blitCount, "second frame blitted");
        bridge.endFrame();

        // Changing depthtex1 texture re-attaches on existing scratch FBO.
        bridge.setDepthtex1Texture(66);
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
        checkEq(1, gl.genFboCount, "scratch FBO kept when texture swaps");
        checkEq(2, gl.attachCount, "depth attachment updated for new texture");
        checkEq(66, gl.lastAttachedTex, "new depthtex1 texture 66 attached");
        bridge.endFrame();

        // releaseGlResources destroys scratch FBO cleanly and is idempotent.
        bridge.releaseGlResources();
        checkEq(0, bridge.getOwnedDepthScratchFbo(), "owned scratch FBO cleared");
        checkEq(1, gl.deletedFbos.size(), "scratch FBO deleted once");
        checkEq(90, gl.deletedFbos.get(0).intValue(), "deleted scratch FBO 90");
        bridge.releaseGlResources();
        checkEq(1, gl.deletedFbos.size(), "second releaseGlResources is idempotent");

        // When genFramebuffer returns 0 (unsupported), fail gracefully without spamming.
        FakeGl noGen = new FakeGl();
        noGen.nextGenFbo = 0;
        HostDiagRing noGenDiag = new HostDiagRing();
        ShaderGbufferBridge noGenBridge = new ShaderGbufferBridge(noGen, new ShaderFrameUniforms(), noGenDiag);
        noGenBridge.configureFramebuffers(10, 0, 0, 1024);
        noGenBridge.setDepthtex1Texture(55);
        noGenBridge.setEnabled(true);
        noGenBridge.beginFrame();
        noGenBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        noGenBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
        noGenBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_HAND_WATER);
        noGenBridge.endFrame();
        checkEq(1, noGen.genFboCount, "genFramebuffer not spammed after returning 0");
        checkEq(0, noGen.blitCount, "no blit without scratch FBO");
    }

    private static void testFailedDepthBlitRetryBoundedAndLoggedOnce() {
        HostDiagRing diag = new HostDiagRing();
        FakeGl gl = new FakeGl();
        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl, new ShaderFrameUniforms(), diag);
        bridge.configureFramebuffers(10, 25, 0, 1024);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 101);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, 102);
        bridge.setEnabled(true);

        // Transient failure on attempt 1: guard NOT consumed; attempt 2 succeeds.
        gl.blitFailuresRemaining = 1;
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        checkEq(102, bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER), "stage still bound after blit fail");
        check(!bridge.isDepthtex1CopiedThisFrame(), "failed blit does NOT mark copied");
        checkEq(0L, bridge.getDepthtex1CopyCount(), "failed blit does NOT increment copy count");
        checkEq(1, bridge.getDepthtex1BlitFailuresThisFrame(), "failure counter is 1");
        bridge.endStage();

        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_HAND_WATER);
        check(bridge.isDepthtex1CopiedThisFrame(), "retry succeeded and marked copied");
        checkEq(1L, bridge.getDepthtex1CopyCount(), "copy count is 1 after retry success");
        checkEq(2, gl.blitCount, "total 2 blit calls (1 fail + 1 success)");
        bridge.endStage();

        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
        checkEq(2, gl.blitCount, "no 3rd blit after success");
        bridge.endFrame();

        // Persistent failure: bounded at MAX_DEPTH_BLIT_FAILURES_PER_FRAME (2) and logged once per frame.
        HostDiagRing diag2 = new HostDiagRing();
        FakeGl gl2 = new FakeGl();
        gl2.blitFailuresRemaining = 100;
        ShaderGbufferBridge b2 = new ShaderGbufferBridge(gl2, new ShaderFrameUniforms(), diag2);
        b2.configureFramebuffers(10, 25, 0, 1024);
        b2.setEnabled(true);
        b2.beginFrame();
        b2.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        for (int i = 0; i < 5; i++) {
            b2.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
            b2.endStage();
        }
        check(!b2.isDepthtex1CopiedThisFrame(), "still not copied after persistent failure");
        checkEq(ShaderGbufferBridge.MAX_DEPTH_BLIT_FAILURES_PER_FRAME, gl2.blitCount, "bounded at 2 attempts");
        checkEq(ShaderGbufferBridge.MAX_DEPTH_BLIT_FAILURES_PER_FRAME, b2.getDepthtex1BlitFailuresThisFrame(), "failures == 2");
        int blitWarns = 0;
        for (HostDiagRing.Entry e : diag2.snapshot()) {
            if ("GBUFFER_DEPTHTEX1_BLIT_FAILED".equals(e.code())) {
                blitWarns++;
            }
        }
        checkEq(1, blitWarns, "logged GBUFFER_DEPTHTEX1_BLIT_FAILED exactly once in frame");
        b2.endFrame();

        // Next frame resets failure counter and succeeds when blit stops throwing.
        gl2.blitFailuresRemaining = 0;
        b2.beginFrame();
        checkEq(0, b2.getDepthtex1BlitFailuresThisFrame(), "failure counter reset at beginFrame");
        b2.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        b2.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
        check(b2.isDepthtex1CopiedThisFrame(), "next frame succeeded");
        checkEq(1L, b2.getDepthtex1CopyCount(), "copy count 1 on next frame");
        b2.endFrame();
    }

    // -----------------------------------------------------------------------
    // 10. Interceptors, bypass guard, stats, and Finding #4 unwind safety
    // -----------------------------------------------------------------------

    private static void testInterceptorsBypassAndUniformReapply() {
        FakeGl gl = new FakeGl();
        gl.boundFbo = 7;
        gl.boundProgram = 3;
        gl.setUniformLocation(104, "marrow_TextureMatrix", 1);
        gl.setUniformLocation(105, "marrow_TextureMatrix", 2);
        gl.setUniformLocation(50, "marrow_TextureMatrix", 3);

        final ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.configureFramebuffers(10, 0, 20, 1024);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES, 105);

        // Inactive when disabled.
        check(!bridge.isInterceptActive(), "intercept inactive when disabled");
        checkEq(77, bridge.interceptUseProgram(77), "useProgram passthrough when disabled");
        checkEq(0, bridge.interceptUseProgram(0), "useProgram 0 passthrough when disabled");
        check(!bridge.isGeometryDrawnThisFrame(), "geometryDrawn false when disabled");

        // Inactive between beginFrame and beginStage.
        bridge.setEnabled(true);
        bridge.beginFrame();
        check(!bridge.isInterceptActive(), "intercept inactive outside stage");
        checkEq(77, bridge.interceptUseProgram(77), "useProgram passthrough outside stage");
        checkEq(7, bridge.getCapturedMainFbo(), "capturedMainFbo == savedFrameFbo (7)");

        // Enter terrain via beginRenderType: interceptActive becomes true, initial upload runs once.
        final int[] bypassObserved = new int[] { 0 };
        gl.onInternalGlCall = new Runnable() {
            @Override public void run() {
                if (bridge.isInterceptActive()) {
                    check(bridge.isBypassActive(), "internal GL call must run under bypassDepth > 0");
                    checkEq(88, bridge.interceptUseProgram(88), "internal bypass passes through useProgram");
                    checkEq(7, bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 7),
                            "internal bypass passes through bindFramebuffer");
                    check(!bridge.shouldSuppressBindWrite(7), "internal bypass does not suppress bindWrite");
                    bypassObserved[0]++;
                }
            }
        };
        checkEq(104, bridge.beginRenderType("minecraft:pipeline/solid_terrain"), "beginRenderType solid -> 104");
        check(bridge.isInterceptActive(), "interceptActive true inside terrain");
        checkEq(104, bridge.getActiveStageProgram(), "activeStageProgram == 104");
        checkEq(10, bridge.getActiveStageFbo(), "activeStageFbo == 10");
        checkEq(0, bridge.getBypassDepth(), "bypassDepth returns to 0 after beginStage");
        checkEq(1, gl.mat4UploadCount, "initial uniform upload on beginStage");

        // First vanilla redirect triggers lazy reapplyUniformsIfNeeded once under bypassDepth.
        checkEq(104, bridge.interceptUseProgram(77), "vanilla 77 redirected to 104");
        checkEq(2, gl.mat4UploadCount, "uniforms reapplied once on first redirect");
        check(bridge.isGeometryDrawnThisFrame(), "geometryDrawnThisFrame marked true");
        check(bypassObserved[0] > 0, "bypassDepth verified inside reapplyUniformsIfNeeded");

        // Repeated vanilla redirects inside the same stage do not duplicate uniform upload.
        checkEq(104, bridge.interceptUseProgram(77), "repeat 77 redirected to 104");
        checkEq(104, bridge.interceptUseProgram(78), "78 redirected to 104");
        checkEq(2, gl.mat4UploadCount, "no duplicate uniform upload within same stage");

        // Explicit bypass guard passes through without counting.
        long prevRedir = bridge.getInterceptStats().redirectedPrograms();
        bridge.beginBypass();
        try {
            checkEq(77, bridge.interceptUseProgram(77), "manual bypass passthrough");
            checkEq(1, bridge.getBypassDepth(), "bypassDepth == 1");
        } finally {
            bridge.endBypass();
        }
        checkEq(0, bridge.getBypassDepth(), "bypassDepth restored to 0");
        checkEq(prevRedir, bridge.getInterceptStats().redirectedPrograms(), "bypass call not counted");

        // Program 0 passes through and resets reapply state so next bind re-applies uniforms once.
        checkEq(0, bridge.interceptUseProgram(0), "program 0 passes through");
        checkEq(prevRedir, bridge.getInterceptStats().redirectedPrograms(), "program 0 not counted");
        checkEq(104, bridge.interceptUseProgram(77), "redirect after 0 returns 104");
        checkEq(3, gl.mat4UploadCount, "uniforms reapplied once after 0 reset");
        checkEq(104, gl.boundProgram, "program 104 rebound before uniform reapply after 0");

        // endPhase clears interceptActive and restores saved program.
        bridge.endPhase();
        check(!bridge.isInterceptActive(), "interceptActive false after endPhase");
        checkEq(0, bridge.getActiveStageProgram(), "activeStageProgram cleared");
        checkEq(0, bridge.getActiveStageFbo(), "activeStageFbo cleared");
        checkEq(3, gl.boundProgram, "saved program restored on endPhase");
        checkEq(77, bridge.interceptUseProgram(77), "passthrough after endPhase");

        // Shadow pass redirects to shadow program without uploading gbuffer uniforms.
        int mat4BeforeShadow = gl.mat4UploadCount;
        check(bridge.beginShadowPass(), "beginShadowPass entered");
        check(bridge.isInterceptActive(), "interceptActive true in shadow pass");
        checkEq(50, bridge.interceptUseProgram(91), "shadow redirect -> 50");
        checkEq(mat4BeforeShadow, gl.mat4UploadCount, "no gbuffer uniform upload in shadow pass");
        bridge.endShadowPass();
        check(!bridge.isInterceptActive(), "interceptActive false after endShadowPass");

        // Stage with activeStageFbo > 0 but activeStageProgram == 0 passes through useProgram.
        bridge.clearStagePrograms();
        checkEq(0, bridge.beginPhase(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "unresolved stage -> 0");
        check(bridge.isInterceptActive(), "interceptActive true because activeStageFbo > 0");
        checkEq(77, bridge.interceptUseProgram(77), "useProgram passthrough when activeStageProgram == 0");
        bridge.endPhase();

        gl.onInternalGlCall = null;
        bridge.endFrame();
        check(!bridge.isInterceptActive(), "interceptActive false after endFrame");
    }

    private static void testFramebufferInterceptionAndZeroMainFbo() {
        FakeGl gl = new FakeGl();
        gl.boundFbo = 7;
        gl.boundProgram = 2;
        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.configureFramebuffers(10, 0, 20, 1024);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
        bridge.setEnabled(true);

        bridge.beginFrame();
        // Outside stage: passthrough.
        checkEq(7, bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 7), "FBO passthrough outside stage");
        check(!bridge.shouldSuppressBindWrite(7), "bindWrite passthrough outside stage");

        bridge.beginPhase(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        checkEq(10, bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 7),
                "GL_FRAMEBUFFER capturedMainFbo 7 -> 10");
        checkEq(10, bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_DRAW_FRAMEBUFFER, 7),
                "GL_DRAW_FRAMEBUFFER capturedMainFbo 7 -> 10");
        checkEq(7, bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_READ_FRAMEBUFFER, 7),
                "GL_READ_FRAMEBUFFER 7 preserved");
        check(bridge.shouldSuppressBindWrite(7), "shouldSuppressBindWrite true while stage FBO 10 is bound");
        check(!bridge.shouldSuppressBindWrite(99), "shouldSuppressBindWrite false for scratch FBO 99");
        check(!bridge.shouldSuppressBindWrite(0), "shouldSuppressBindWrite false for 0 when capturedMainFbo == 7");
        checkEq(99, bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 99),
                "unrelated scratch FBO 99 preserved");
        gl.boundFbo = 99;
        check(!bridge.shouldSuppressBindWrite(7), "shouldSuppressBindWrite false after scratch FBO 99 bind");
        checkEq(0, bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 0),
                "default FBO 0 preserved when capturedMainFbo == 7");
        gl.boundFbo = 0;
        check(!bridge.shouldSuppressBindWrite(7), "shouldSuppressBindWrite false after FBO 0 bind");
        gl.boundFbo = bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 7);
        checkEq(10, gl.boundFbo, "rebind 7 redirected back to 10");
        check(bridge.shouldSuppressBindWrite(7), "shouldSuppressBindWrite true again after restoring 10");
        checkEq(5L, bridge.getInterceptStats().redirectedFbos(), "5 FBO redirects counted");
        bridge.endPhase();
        bridge.endFrame();

        // When capturedMainFbo == 0 (e.g. default framebuffer), vanillaFbo == 0 redirects to activeStageFbo.
        gl.boundFbo = 0;
        bridge.beginFrame();
        bridge.beginPhase(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        checkEq(0, bridge.getCapturedMainFbo(), "capturedMainFbo == 0");
        checkEq(10, bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 0),
                "GL_FRAMEBUFFER 0 -> 10 when capturedMainFbo == 0");
        check(bridge.shouldSuppressBindWrite(0), "shouldSuppressBindWrite true for 0 when capturedMainFbo == 0");
        checkEq(55, bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_DRAW_FRAMEBUFFER, 55),
                "unrelated FBO 55 preserved when capturedMainFbo == 0");
        bridge.endPhase();
        bridge.endFrame();

        // Standalone beginStage without beginFrame binds gbufferFbo and restores capturedMainFbo on endStage.
        gl.boundFbo = 12;
        gl.boundReadFbo = 13;
        gl.boundProgram = 4;
        bridge.beginPhase(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        checkEq(10, gl.boundFbo, "standalone stage binds gbufferFbo 10");
        checkEq(12, bridge.getCapturedMainFbo(), "standalone stage captures main FBO 12");
        checkEq(10, bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 12),
                "standalone stage redirects 12 -> 10");
        bridge.endPhase();
        check(!bridge.isInterceptActive(), "standalone endPhase clears interceptActive");
        checkEq(12, gl.boundFbo, "standalone endPhase restores draw FBO 12");
        checkEq(13, gl.boundReadFbo, "standalone endPhase restores read FBO 13");
        checkEq(4, gl.boundProgram, "standalone endPhase restores program 4");
        checkEq(0, bridge.getCapturedMainFbo(), "standalone endPhase clears capturedMainFbo");
    }

    private static void testGeometryDrawnFlagAndInterceptStats() {
        FakeGl gl = new FakeGl();
        gl.boundFbo = 5;
        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.configureFramebuffers(10, 0, 20, 1024);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
        bridge.setEnabled(true);

        bridge.beginFrame();
        check(!bridge.isGeometryDrawnThisFrame(), "fresh frame geometryDrawn == false");
        check(!bridge.isShadowDrawnThisFrame(), "fresh frame shadowDrawn == false");
        check(bridge.beginShadowPass(), "shadow pass started");
        bridge.interceptUseProgram(33);
        bridge.endShadowPass();
        check(!bridge.isGeometryDrawnThisFrame(), "shadow redirect does not mark geometryDrawn");
        check(!bridge.consumeGeometryDrawnThisFrame(), "consume geometry returns false after shadow-only redirect");
        check(bridge.isShadowDrawnThisFrame(), "shadow redirect marks shadowDrawnThisFrame");
        check(bridge.consumeShadowDrawnThisFrame(), "consume shadow returns true once");
        check(!bridge.consumeShadowDrawnThisFrame(), "second consume shadow returns false");

        bridge.beginPhase(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        bridge.interceptUseProgram(44);
        bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 5);
        bridge.endPhase();
        check(bridge.isGeometryDrawnThisFrame(), "geometryDrawn == true after terrain redirect");
        check(bridge.consumeGeometryDrawnThisFrame(), "consume geometry returns true once");
        check(!bridge.consumeGeometryDrawnThisFrame(), "second consume geometry returns false");
        bridge.endFrame();

        // beginFrame resets geometryDrawnThisFrame and shadowDrawnThisFrame.
        bridge.beginFrame();
        check(!bridge.isGeometryDrawnThisFrame(), "beginFrame resets geometryDrawnThisFrame");
        check(!bridge.isShadowDrawnThisFrame(), "beginFrame resets shadowDrawnThisFrame");
        bridge.beginPhase(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        bridge.interceptUseProgram(45);
        bridge.endPhase();
        check(bridge.isGeometryDrawnThisFrame(), "geometryDrawn set before applyDisabled");
        bridge.applyDisabled();
        check(!bridge.isGeometryDrawnThisFrame(), "applyDisabled resets geometryDrawnThisFrame");
        check(!bridge.isShadowDrawnThisFrame(), "applyDisabled resets shadowDrawnThisFrame");

        InterceptStats snap = bridge.getInterceptStats();
        checkEq(3L, snap.redirectedPrograms, "snap.redirectedPrograms == 3");
        checkEq(1L, snap.redirectedFbos, "snap.redirectedFbos == 1");
        checkEq(1L, snap.shadowPassesRun, "snap.shadowPassesRun == 1");
        checkEq(2L, snap.gbufferPhasesRun, "snap.gbufferPhasesRun == 2");
        check(snap.equals(new InterceptStats(3L, 1L, 1L, 2L)), "InterceptStats equals");
        checkEq(snap.hashCode(), new InterceptStats(3L, 1L, 1L, 2L).hashCode(), "InterceptStats hashCode");
        check(snap.toString().contains("redirectedPrograms=3"), "InterceptStats toString");

        bridge.resetInterceptStats();
        check(new InterceptStats(0L, 0L, 0L, 0L).equals(bridge.getInterceptStats()), "resetInterceptStats clears counters");
        // Previously captured snapshot remains immutable.
        checkEq(3L, snap.redirectedPrograms(), "snapshot immutable after reset");
    }

    private static void testMidFrameDisableAndExceptionUnwind() {
        // 1. Mid-frame setEnabled(false) on render thread restores draw/read FBOs, viewport, and program.
        HostDiagRing diag = new HostDiagRing();
        FakeGl gl = new FakeGl();
        gl.boundFbo = 7;
        gl.boundReadFbo = 19;
        gl.boundProgram = 3;
        gl.viewportX = 5;
        gl.viewportY = 11;
        gl.viewportW = 1280;
        gl.viewportH = 720;
        final ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl, new ShaderFrameUniforms(), diag);
        bridge.configureFramebuffers(10, 0, 20, 2048);
        bridge.setDefaultDrawBuffers(new int[] { ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 });
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
        bridge.setEnabled(true);

        bridge.beginFrame();
        bridge.beginShadowPass();
        checkEq(20, gl.boundFbo, "shadow FBO bound before mid-frame disable");
        checkEq(2048, gl.viewportW, "shadow viewport bound before mid-frame disable");
        bridge.setEnabled(false);
        check(!bridge.isEnabled(), "disabled after setEnabled(false)");
        check(!bridge.isInFrame(), "inFrame cleared after mid-frame disable");
        check(!bridge.isInShadowPass(), "inShadowPass cleared after mid-frame disable");
        check(!bridge.isInterceptActive(), "interceptActive cleared after mid-frame disable");
        checkEq(7, gl.boundFbo, "mid-frame disable restored draw FBO 7");
        checkEq(19, gl.boundReadFbo, "mid-frame disable restored read FBO 19");
        checkEq(3, gl.boundProgram, "mid-frame disable restored program 3");
        checkEq(5, gl.viewportX, "mid-frame disable restored viewportX");
        checkEq(11, gl.viewportY, "mid-frame disable restored viewportY");
        checkEq(1280, gl.viewportW, "mid-frame disable restored viewportW");
        checkEq(720, gl.viewportH, "mid-frame disable restored viewportH");
        int callsAfterDisable = gl.totalCalls;
        bridge.endFrame();
        checkEq(callsAfterDisable, gl.totalCalls, "subsequent endFrame is a no-op");

        // 2. Off-thread setEnabled(false) issues zero GL calls off-thread; render thread endFrame restores.
        gl.expectedThread = Thread.currentThread();
        gl.glCallsFromOtherThread = 0;
        bridge.setEnabled(true);
        bridge.beginFrame();
        bridge.beginPhase(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        checkEq(10, gl.boundFbo, "gbuffer FBO bound before off-thread disable");
        Thread bg = new Thread(new Runnable() {
            @Override public void run() {
                bridge.setEnabled(false);
            }
        }, "gbuf-offthread-disable");
        bg.start();
        try {
            bg.join(5000L);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted waiting for background thread", ie);
        }
        checkEq(0, gl.glCallsFromOtherThread, "zero GL calls from background thread");
        check(!bridge.isEnabled(), "enabled cleared immediately off-thread");
        check(!bridge.isInterceptActive(), "interceptActive cleared immediately off-thread");
        bridge.endFrame();
        check(!bridge.isInFrame(), "inFrame cleared after deferred render-thread endFrame");
        checkEq(7, gl.boundFbo, "deferred endFrame restored draw FBO 7");
        checkEq(19, gl.boundReadFbo, "deferred endFrame restored read FBO 19");
        checkEq(3, gl.boundProgram, "deferred endFrame restored program 3");
        gl.expectedThread = null;

        // 3. Exception during beginFrame (drawBuffers throws after bindFramebuffer) unwinds immediately.
        bridge.setEnabled(true);
        gl.throwOnDrawBuffers = true;
        boolean threw = false;
        try {
            bridge.beginFrame();
        } catch (RuntimeException expected) {
            threw = true;
        } finally {
            gl.throwOnDrawBuffers = false;
        }
        check(threw, "beginFrame drawBuffers throw propagated");
        check(!bridge.isInFrame(), "inFrame false after failed beginFrame");
        checkEq(7, gl.boundFbo, "failed beginFrame restored draw FBO 7");
        checkEq(19, gl.boundReadFbo, "failed beginFrame restored read FBO 19");
        checkEq(0, bridge.getBypassDepth(), "bypassDepth 0 after failed beginFrame");

        // 4. Exception during beginShadowPass unwinds immediately without caller calling endShadowPass.
        gl.throwOnUseProgram = 50;
        threw = false;
        try {
            bridge.beginShadowPass();
        } catch (RuntimeException expected) {
            threw = true;
        } finally {
            gl.throwOnUseProgram = -1;
        }
        check(threw, "beginShadowPass throw propagated");
        check(!bridge.isInShadowPass(), "inShadowPass false immediately after failed beginShadowPass");
        check(!bridge.isInterceptActive(), "interceptActive false after failed beginShadowPass");
        checkEq(7, gl.boundFbo, "failed beginShadowPass restored draw FBO 7 immediately");
        checkEq(19, gl.boundReadFbo, "failed beginShadowPass restored read FBO 19 immediately");
        checkEq(1280, gl.viewportW, "failed beginShadowPass restored viewportW immediately");
        checkEq(3, gl.boundProgram, "failed beginShadowPass restored program 3 immediately");

        // 5. Exception during beginPhase uniform upload rolls back program, standalone FBO, and interceptActive.
        gl.setUniformLocation(104, "marrow_TextureMatrix", 1);
        bridge.invalidateUniformLocationCache();
        gl.throwOnUniformMatrix4fv = true;
        threw = false;
        try {
            bridge.beginPhase(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        } catch (RuntimeException expected) {
            threw = true;
        } finally {
            gl.throwOnUniformMatrix4fv = false;
        }
        check(threw, "beginPhase uniform throw propagated");
        checkEq(ShaderGbufferBridge.STAGE_NONE, bridge.getCurrentStage(), "stage reset to NONE after uniform throw");
        check(!bridge.isInterceptActive(), "interceptActive false after uniform throw");
        checkEq(7, gl.boundFbo, "standalone FBO 7 restored after uniform throw");
        checkEq(19, gl.boundReadFbo, "standalone read FBO 19 restored after uniform throw");
        checkEq(3, gl.boundProgram, "program 3 restored after uniform throw");
        checkEq(0, bridge.getBypassDepth(), "bypassDepth 0 after uniform throw");

        // 6. Off-thread setEnabled(false) during beginFrame() snapshot aborts without GL mutation or deadlock.
        gl.expectedThread = Thread.currentThread();
        gl.glCallsFromOtherThread = 0;
        gl.boundFbo = 7;
        gl.boundReadFbo = 19;
        gl.boundProgram = 3;
        bridge.setEnabled(true);
        gl.onGetBoundFramebuffer = new Runnable() {
            @Override public void run() {
                gl.onGetBoundFramebuffer = null;
                Thread t = new Thread(new Runnable() {
                    @Override public void run() {
                        bridge.setEnabled(false);
                    }
                }, "gbuf-disable-during-snapshot");
                t.start();
                try {
                    t.join(5000L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("Interrupted waiting for disable-during-snapshot thread", ie);
                }
            }
        };
        bridge.beginFrame();
        checkEq(0, gl.glCallsFromOtherThread, "zero GL calls off-thread during snapshot disable");
        check(!bridge.isEnabled(), "disabled after off-thread disable during snapshot");
        check(!bridge.isInFrame(), "inFrame stays false when disabled during snapshot");
        checkEq(7, gl.boundFbo, "draw FBO never mutated when disabled during snapshot");
        checkEq(19, gl.boundReadFbo, "read FBO never mutated when disabled during snapshot");
        checkEq(0, bridge.getBypassDepth(), "bypassDepth 0 after aborted beginFrame");
        int callsAfterAbort = gl.totalCalls;
        bridge.endFrame();
        checkEq(callsAfterAbort, gl.totalCalls, "endFrame is no-op after aborted beginFrame");

        // 7. Off-thread setEnabled(false) right after beginFrame commits inFrame defers restore to owner endFrame.
        bridge.setEnabled(true);
        gl.glCallsFromOtherThread = 0;
        gl.onInternalGlCall = new Runnable() {
            @Override public void run() {
                gl.onInternalGlCall = null;
                Thread t = new Thread(new Runnable() {
                    @Override public void run() {
                        bridge.setEnabled(false);
                    }
                }, "gbuf-disable-during-bind");
                t.start();
                try {
                    t.join(5000L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("Interrupted waiting for disable-during-bind thread", ie);
                }
            }
        };
        bridge.beginFrame();
        checkEq(0, gl.glCallsFromOtherThread, "zero GL calls off-thread during bind disable");
        check(!bridge.isEnabled(), "disabled after off-thread disable during bind");
        check(bridge.isInFrame(), "inFrame remains true until owner endFrame restores");
        checkEq(10, gl.boundFbo, "gbuffer FBO bound on owner thread");
        final boolean[] sawInFrameDuringEnd = new boolean[] { true };
        final boolean[] sawBypassDuringEnd = new boolean[] { true };
        gl.onInternalGlCall = new Runnable() {
            @Override public void run() {
                if (!bridge.isInFrame()) {
                    sawInFrameDuringEnd[0] = false;
                }
                if (!bridge.isBypassActive()) {
                    sawBypassDuringEnd[0] = false;
                }
            }
        };
        bridge.endFrame();
        gl.onInternalGlCall = null;
        check(sawInFrameDuringEnd[0], "inFrame remained true throughout endFrame GL restores");
        check(sawBypassDuringEnd[0], "bypass remained active throughout endFrame GL restores");
        check(!bridge.isInFrame(), "inFrame false after deferred endFrame");
        checkEq(0, bridge.getBypassDepth(), "bypassDepth 0 after deferred endFrame");
        checkEq(ShaderGbufferBridge.STAGE_NONE, bridge.getCurrentStage(), "stage NONE after deferred endFrame");
        check(!bridge.isInShadowPass(), "inShadowPass false after deferred endFrame");
        check(!bridge.isInterceptActive(), "interceptActive false after deferred endFrame");
        checkEq(7, gl.boundFbo, "draw FBO 7 restored after deferred endFrame");
        checkEq(19, gl.boundReadFbo, "read FBO 19 restored after deferred endFrame");
        checkEq(3, gl.boundProgram, "program 3 restored after deferred endFrame");
        gl.expectedThread = null;
    }

    private static void testManagedGlStateSyncMc26AndCacheResync() {
        HostDiagRing diag = new HostDiagRing();
        ClassLoader empty = new ClassLoader(null) {};
        check(ShaderGbufferBridge.bindManagedGlStateSync(HostAbi.MC_1_7_10, empty, diag) == null,
                "1.7.10 has no managed GL state sync");
        check(ShaderGbufferBridge.bindManagedGlStateSync(HostAbi.MC_1_21_1, empty, diag) == null,
                "1.21.1 has no managed GL state sync");
        check(ShaderGbufferBridge.bindManagedGlStateSync(HostAbi.MC_26_1_2, empty, diag) == null,
                "26.1.2 returns null when GlStateManager class absent");

        // Confirm < 26.1.2 returns null before querying the ClassLoader at all.
        ClassLoader failIfQueried = new ClassLoader(null) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                throw new AssertionError("Should not query ClassLoader for " + name + " below 26.1.2");
            }
        };
        check(ShaderGbufferBridge.bindManagedGlStateSync(HostAbi.MC_1_7_10, failIfQueried, diag) == null,
                "1.7.10 skips ClassLoader lookup");
        check(ShaderGbufferBridge.bindManagedGlStateSync(HostAbi.MC_1_21_1, failIfQueried, diag) == null,
                "1.21.1 skips ClassLoader lookup");

        // Bind reflective 26.1.2 sync mirroring real public GpuDevice wrapper -> private final
        // GpuDeviceBackend backend -> non-public GlDevice -> non-public GlCommandEncoder.lastProgram.
        FakeLwjgl3.reset();
        FakeMc26GlStateManager.reset();
        FakeMc26GlCommandEncoder encoder = new FakeMc26GlCommandEncoder();
        FakeMc26GlDevice glDevice = new FakeMc26GlDevice(encoder);
        FakeMc26GpuDevice gpuDevice = new FakeMc26GpuDevice(glDevice);
        FakeMc26RenderSystem.device = gpuDevice;
        try {
            ManagedGlStateSync sync = ShaderGbufferBridge.bindManagedGlStateSyncFromClasses(
                    FakeMc26GlStateManager.class,
                    FakeMc26RenderSystem.class,
                    FakeMc26GpuDevice.class,
                    FakeMc26GpuDeviceBackend.class,
                    FakeMc26GlDevice.class,
                    FakeMc26GlCommandEncoder.class,
                    diag);
            check(sync != null, "reflective 26.1.2 ManagedGlStateSync bound");
            Lwjgl3GlCallbacks cb3 = Lwjgl3GlCallbacks.bindFromClasses(
                    FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3.class, sync, diag);
            check(cb3 != null, "LWJGL3 callbacks with 26.1.2 sync bound");
            check(cb3.managedGlStateSync() == sync, "managedGlStateSync exposed");

            ShaderGbufferBridge bridge = new ShaderGbufferBridge(cb3, new ShaderFrameUniforms(), diag);
            bridge.configureFramebuffers(10, 0, 30, 1024);
            bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
            bridge.setEnabled(true);

            // Start with distinct draw/read 7/19 in both raw GL and GlStateManager cache.
            FakeMc26GlStateManager._glBindFramebuffer(ShaderGbufferBridge.GL_READ_FRAMEBUFFER, 19);
            FakeMc26GlStateManager._glBindFramebuffer(ShaderGbufferBridge.GL_DRAW_FRAMEBUFFER, 7);
            FakeLwjgl3.prog = 3;
            encoder.lastProgram = "vanilla_main";

            check(bridge.beginShadowPass(7), "beginShadowPass entered");
            checkEq(30, FakeLwjgl3.drawFbo, "raw draw FBO == shadow 30");
            checkEq(30, FakeLwjgl3.readFbo, "raw read FBO == shadow 30");
            checkEq(30, FakeMc26GlStateManager.writeFbo, "cached writeFbo == shadow 30");
            checkEq(30, FakeMc26GlStateManager.readFbo, "cached readFbo == shadow 30");
            checkEq(50, FakeLwjgl3.prog, "raw program == 50");
            check(encoder.lastProgram == null, "lastProgram cleared on shadow program bind");

            // Simulate GlCommandEncoder.finishRenderPass binding 0 via GlStateManager and caching a program.
            FakeMc26GlStateManager._glBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 0);
            encoder.lastProgram = "shadow_vanilla_prog";
            checkEq(0, FakeMc26GlStateManager.readFbo, "finishRenderPass set cached readFbo 0");
            checkEq(0, FakeMc26GlStateManager.writeFbo, "finishRenderPass set cached writeFbo 0");

            bridge.endShadowPass();
            checkEq(19, FakeLwjgl3.readFbo, "raw read FBO restored to 19");
            checkEq(7, FakeLwjgl3.drawFbo, "raw draw FBO restored to 7");
            checkEq(19, FakeMc26GlStateManager.readFbo, "cached readFbo resynced to 19");
            checkEq(7, FakeMc26GlStateManager.writeFbo, "cached writeFbo resynced to 7");
            checkEq(3, FakeLwjgl3.prog, "raw program restored to 3");
            check(encoder.lastProgram == null, "lastProgram invalidated on shadow exit restore");

            // Next managed bind of 0 must NOT be skipped by a stale cache.
            FakeMc26GlStateManager._glBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 0);
            checkEq(0, FakeLwjgl3.readFbo, "subsequent managed bind(0) updated raw readFbo");
            checkEq(0, FakeLwjgl3.drawFbo, "subsequent managed bind(0) updated raw drawFbo");

            // Stale cache where GlStateManager already thinks readFbo == 19 while raw GL is 0 still binds raw 19.
            FakeMc26GlStateManager.readFbo = 19;
            FakeLwjgl3.readFbo = 0;
            cb3.bindFramebuffer(ShaderGbufferBridge.GL_READ_FRAMEBUFFER, 19);
            checkEq(19, FakeLwjgl3.readFbo, "stale cache hit still enforces raw GL readFbo 19");
            checkEq(19, FakeMc26GlStateManager.readFbo, "cached readFbo remains 19");

            // Explicit bridge.setManagedGlStateSync receives every bind/use under bypassDepth > 0.
            FakeGl fakeGl = new FakeGl();
            fakeGl.boundFbo = 7;
            fakeGl.boundReadFbo = 19;
            fakeGl.boundProgram = 3;
            final ShaderGbufferBridge hooked = new ShaderGbufferBridge(fakeGl, new ShaderFrameUniforms(), diag);
            final int[] counts = new int[4]; // bind, use, clear, bypassViolations
            ManagedGlStateSync hook = new ManagedGlStateSync() {
                @Override public void bindFramebuffer(int target, int framebuffer) {
                    counts[0]++;
                    if (!hooked.isBypassActive()) {
                        counts[3]++;
                    }
                }
                @Override public void useProgram(int program) {
                    counts[1]++;
                    if (!hooked.isBypassActive()) {
                        counts[3]++;
                    }
                }
                @Override public void clearCachedProgramIfNeeded(int previousProgram, int newProgram) {
                    counts[2]++;
                    if (!hooked.isBypassActive()) {
                        counts[3]++;
                    }
                }
            };
            hooked.setManagedGlStateSync(hook);
            check(hooked.getManagedGlStateSync() == hook, "getManagedGlStateSync matches installed hook");
            hooked.configureFramebuffers(10, 0, 30, 1024);
            hooked.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
            hooked.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
            hooked.setEnabled(true);
            hooked.beginFrame();
            hooked.beginShadowPass(7);
            hooked.endShadowPass();
            hooked.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            hooked.endStage();
            hooked.endFrame();
            check(counts[0] >= 4, "hook saw frame/shadow bindFramebuffer transitions");
            check(counts[1] >= 4, "hook saw frame/shadow/stage useProgram transitions");
            check(counts[2] >= 2, "hook saw clearCachedProgramIfNeeded on restores");
            checkEq(0, counts[3], "all ManagedGlStateSync calls ran with bypassDepth > 0");
            checkEq(0, hooked.getBypassDepth(), "bypassDepth balanced at 0");

            // Static helper guard.
            int beforeClear = counts[2];
            ShaderGbufferBridge.clearCachedProgramIfNeeded(null, 1, 2);
            ShaderGbufferBridge.clearCachedProgramIfNeeded(hook, 5, 5);
            checkEq(beforeClear, counts[2], "clearCachedProgramIfNeeded skips null and equal programs");
            hooked.beginBypass();
            try {
                ShaderGbufferBridge.clearCachedProgramIfNeeded(hook, 5, 6);
            } finally {
                hooked.endBypass();
            }
            checkEq(beforeClear + 1, counts[2], "clearCachedProgramIfNeeded invokes on changed program");

            // Non-GL backend inside GpuDevice wrapper is a safe no-op and does not disable reset.
            encoder.lastProgram = "keep_me";
            FakeMc26RenderSystem.device = new FakeMc26GpuDevice(new FakeMc26GpuDeviceBackend() {
                @Override public Object createCommandEncoder() {
                    return encoder;
                }
            });
            sync.clearCachedProgramIfNeeded(1, 2);
            check(encoder.lastProgram != null, "non-GL backend skipped without clearing GlCommandEncoder");
            FakeMc26RenderSystem.device = gpuDevice;
            sync.clearCachedProgramIfNeeded(1, 2);
            check(encoder.lastProgram == null, "reset stays enabled after non-GL backend");

            // Non-public direct GlDevice without GpuDevice wrapper or public interface also binds
            // via setAccessible(true) + MethodHandles.lookup().unreflect (not publicLookup()).
            FakeMc26GlCommandEncoder directEncoder = new FakeMc26GlCommandEncoder();
            directEncoder.lastProgram = "direct_prog";
            FakeMc26RenderSystemDirect.device = new FakeMc26DirectGlDevice(directEncoder);
            try {
                ManagedGlStateSync directSync = ShaderGbufferBridge.bindManagedGlStateSyncFromClasses(
                        FakeMc26GlStateManager.class,
                        FakeMc26RenderSystemDirect.class,
                        FakeMc26DirectGlDevice.class,
                        FakeMc26GlCommandEncoder.class,
                        diag);
                check(directSync != null, "direct non-public GlDevice sync bound");
                if (directSync != null) {
                    directSync.clearCachedProgramIfNeeded(1, 2);
                }
                check(directEncoder.lastProgram == null, "direct non-public GlDevice cleared lastProgram");
            } finally {
                FakeMc26RenderSystemDirect.device = null;
            }

            // Confirm zero skip/failure diagnostics were emitted for the valid 26.1.2 bindings.
            for (HostDiagRing.Entry entry : diag.snapshot()) {
                check(!"GBUFFER_MC26_ENCODER_SYNC_SKIPPED".equals(entry.code()),
                        "no GBUFFER_MC26_ENCODER_SYNC_SKIPPED: " + entry.message());
                check(!"GBUFFER_MC26_CLEAR_PROGRAM_FAILED".equals(entry.code()),
                        "no GBUFFER_MC26_CLEAR_PROGRAM_FAILED: " + entry.message());
            }
        } finally {
            FakeMc26RenderSystem.device = null;
            FakeMc26RenderSystemDirect.device = null;
            FakeMc26GlStateManager.reset();
        }
    }

    /** Public static fake mimicking Minecraft 26.1.2 GlStateManager readFbo/writeFbo caching. */
    public static final class FakeMc26GlStateManager {
        static int readFbo;
        static int writeFbo;
        static int bindCalls;
        static int useProgramCalls;

        static void reset() {
            readFbo = 0;
            writeFbo = 0;
            bindCalls = 0;
            useProgramCalls = 0;
        }

        public static void _glBindFramebuffer(int target, int fbo) {
            bindCalls++;
            if (target == ShaderGbufferBridge.GL_READ_FRAMEBUFFER
                    || target == ShaderGbufferBridge.GL_FRAMEBUFFER) {
                if (readFbo != fbo) {
                    FakeLwjgl3.glBindFramebuffer(ShaderGbufferBridge.GL_READ_FRAMEBUFFER, fbo);
                    readFbo = fbo;
                }
            }
            if (target == ShaderGbufferBridge.GL_DRAW_FRAMEBUFFER
                    || target == ShaderGbufferBridge.GL_FRAMEBUFFER) {
                if (writeFbo != fbo) {
                    FakeLwjgl3.glBindFramebuffer(ShaderGbufferBridge.GL_DRAW_FRAMEBUFFER, fbo);
                    writeFbo = fbo;
                }
            }
        }

        public static int getFrameBuffer(int target) {
            if (target == ShaderGbufferBridge.GL_READ_FRAMEBUFFER) {
                return readFbo;
            }
            if (target == ShaderGbufferBridge.GL_DRAW_FRAMEBUFFER) {
                return writeFbo;
            }
            return 0;
        }

        public static void _glUseProgram(int program) {
            useProgramCalls++;
            FakeLwjgl3.glUseProgram(program);
        }
    }

    /** Mirrors public interface {@code com.mojang.blaze3d.systems.GpuDeviceBackend}. */
    public interface FakeMc26GpuDeviceBackend {
        Object createCommandEncoder();
    }

    /** Mirrors public wrapper class {@code com.mojang.blaze3d.systems.GpuDevice}. */
    public static final class FakeMc26GpuDevice {
        private final FakeMc26GpuDeviceBackend backend;

        FakeMc26GpuDevice(FakeMc26GpuDeviceBackend backend) {
            this.backend = backend;
        }

        public Object createCommandEncoder() {
            throw new AssertionError("Should unwrap GpuDevice.backend instead of allocating wrapper CommandEncoder");
        }
    }

    public static final class FakeMc26RenderSystem {
        static FakeMc26GpuDevice device;
        public static FakeMc26GpuDevice tryGetDevice() {
            return device;
        }
    }

    public static final class FakeMc26RenderSystemDirect {
        static Object device;
        public static Object tryGetDevice() {
            return device;
        }
    }

    /** Non-public class mirroring package-private {@code com.mojang.blaze3d.opengl.GlDevice}. */
    private static final class FakeMc26GlDevice implements FakeMc26GpuDeviceBackend {
        private final Object encoder;
        FakeMc26GlDevice(Object encoder) {
            this.encoder = encoder;
        }
        @Override
        public Object createCommandEncoder() {
            return encoder;
        }
    }

    /** Non-public device without a public interface to exercise lookup.unreflect on non-public classes. */
    private static final class FakeMc26DirectGlDevice {
        private final Object encoder;
        FakeMc26DirectGlDevice(Object encoder) {
            this.encoder = encoder;
        }
        @SuppressWarnings("unused")
        public Object createCommandEncoder() {
            return encoder;
        }
    }

    /** Non-public class mirroring package-private {@code com.mojang.blaze3d.opengl.GlCommandEncoder}. */
    private static final class FakeMc26GlCommandEncoder {
        private Object lastProgram;
    }

    // -----------------------------------------------------------------------
    // Test doubles & assertions
    // -----------------------------------------------------------------------

    private static class FakeGl implements GlCallbacks {
        int boundFbo;
        int boundReadFbo = -1;
        int boundProgram;
        int viewportX;
        int viewportY;
        int viewportW = 1280;
        int viewportH = 720;
        int[] lastDrawBuffers;
        final Map<Integer, int[]> drawBuffersByFbo = new HashMap<Integer, int[]>();
        int blitCount;
        int blitFailuresRemaining;
        int lastBlitSrcFbo;
        int lastBlitDstFbo;
        int lastBlitSrcW;
        int lastBlitSrcH;
        int nextGenFbo = 80;
        int genFboCount;
        int attachCount;
        int lastAttachedPoint;
        int lastAttachedTex;
        final List<Integer> deletedFbos = new ArrayList<Integer>();
        int totalCalls;
        int throwOnUseProgram = -1;
        int throwOnBindFbo = -1;
        boolean throwOnDrawBuffers;
        boolean throwOnUniformMatrix4fv;
        Runnable onInternalGlCall;
        Runnable onGetBoundFramebuffer;
        volatile int glCallsFromOtherThread;
        volatile Thread expectedThread;
        final List<String> log = new ArrayList<String>();
        final Map<String, Integer> uniformLocations = new HashMap<String, Integer>();
        int uniformLookupCount;
        int mat4UploadCount;
        int lastMat4Loc = -1;
        int lastMat4Count;
        boolean lastMat4Transpose;
        float[] lastMat4Data;
        int lastIntLoc = -1;
        int lastIntVal;
        int lastFloatLoc = -1;
        float lastFloatVal;
        int lastVec3Loc = -1;
        final float[] lastVec3 = new float[3];
        int lastVec4Loc = -1;
        final float[] lastVec4 = new float[4];
        int vertexAttribCalls;
        int lastAttribIndex = -1;
        final float[] lastAttrib = new float[4];

        void setUniformLocation(int program, String name, int location) {
            uniformLocations.put(program + ":" + name, Integer.valueOf(location));
        }

        private void noteThread() {
            if (expectedThread != null && Thread.currentThread() != expectedThread) {
                glCallsFromOtherThread++;
            }
        }

        private void noteCall() {
            noteThread();
            if (onInternalGlCall != null) {
                onInternalGlCall.run();
            }
        }

        @Override
        public void bindFramebuffer(int target, int framebuffer) {
            totalCalls++;
            noteCall();
            log.add("bindFbo:" + target + ":" + framebuffer);
            if (framebuffer == throwOnBindFbo) {
                throw new RuntimeException("boom bindFramebuffer");
            }
            if (target == ShaderGbufferBridge.GL_READ_FRAMEBUFFER) {
                boundReadFbo = framebuffer;
            } else if (target == ShaderGbufferBridge.GL_DRAW_FRAMEBUFFER) {
                boundFbo = framebuffer;
            } else {
                boundFbo = framebuffer;
                if (boundReadFbo >= 0) {
                    boundReadFbo = framebuffer;
                }
            }
        }

        @Override
        public void drawBuffers(int[] buffers) {
            totalCalls++;
            noteCall();
            if (throwOnDrawBuffers) {
                throw new RuntimeException("boom drawBuffers");
            }
            lastDrawBuffers = buffers != null ? buffers.clone() : null;
            drawBuffersByFbo.put(Integer.valueOf(boundFbo), lastDrawBuffers);
        }

        @Override
        public void useProgram(int program) {
            totalCalls++;
            noteCall();
            log.add("useProg:" + program);
            if (program == throwOnUseProgram) {
                throw new RuntimeException("boom useProgram");
            }
            boundProgram = program;
        }

        @Override
        public void viewport(int x, int y, int width, int height) {
            totalCalls++;
            noteThread();
            viewportX = x;
            viewportY = y;
            viewportW = width;
            viewportH = height;
        }

        @Override
        public void activeTexture(int textureUnit) {
            totalCalls++;
        }

        @Override
        public void bindTexture2D(int texture) {
            totalCalls++;
        }

        @Override
        public void blitDepth(int srcFbo, int dstFbo, int srcWidth, int srcHeight, int dstWidth, int dstHeight) {
            totalCalls++;
            blitCount++;
            lastBlitSrcFbo = srcFbo;
            lastBlitDstFbo = dstFbo;
            lastBlitSrcW = srcWidth;
            lastBlitSrcH = srcHeight;
            if (blitFailuresRemaining > 0) {
                blitFailuresRemaining--;
                throw new RuntimeException("simulated blitDepth failure");
            }
        }

        @Override
        public int getBoundFramebuffer() {
            totalCalls++;
            noteThread();
            if (onGetBoundFramebuffer != null) {
                onGetBoundFramebuffer.run();
            }
            return boundFbo;
        }

        @Override
        public int getBoundReadFramebuffer() {
            totalCalls++;
            noteThread();
            return boundReadFbo >= 0 ? boundReadFbo : boundFbo;
        }

        @Override
        public int genFramebuffer() {
            totalCalls++;
            genFboCount++;
            if (nextGenFbo <= 0) {
                return 0;
            }
            return nextGenFbo++;
        }

        @Override
        public void deleteFramebuffer(int framebuffer) {
            totalCalls++;
            deletedFbos.add(Integer.valueOf(framebuffer));
        }

        @Override
        public void framebufferTexture2D(int target, int attachment, int textarget, int texture, int level) {
            totalCalls++;
            attachCount++;
            lastAttachedPoint = attachment;
            lastAttachedTex = texture;
        }

        @Override
        public int getBoundProgram() {
            totalCalls++;
            return boundProgram;
        }

        @Override
        public boolean getViewport(int[] out4) {
            totalCalls++;
            out4[0] = viewportX;
            out4[1] = viewportY;
            out4[2] = viewportW;
            out4[3] = viewportH;
            return true;
        }

        @Override
        public int getUniformLocation(int program, String name) {
            totalCalls++;
            uniformLookupCount++;
            Integer loc = uniformLocations.get(program + ":" + name);
            return loc != null ? loc.intValue() : -1;
        }

        @Override
        public void uniformMatrix4fv(int location, int count, boolean transpose, float[] matrices) {
            totalCalls++;
            noteCall();
            if (throwOnUniformMatrix4fv) {
                throw new RuntimeException("boom uniformMatrix4fv");
            }
            mat4UploadCount++;
            lastMat4Loc = location;
            lastMat4Count = count;
            lastMat4Transpose = transpose;
            lastMat4Data = matrices != null ? matrices.clone() : null;
        }

        @Override
        public void uniform1i(int location, int value) {
            totalCalls++;
            lastIntLoc = location;
            lastIntVal = value;
        }

        @Override
        public void uniform1f(int location, float value) {
            totalCalls++;
            lastFloatLoc = location;
            lastFloatVal = value;
        }

        @Override
        public void uniform3f(int location, float x, float y, float z) {
            totalCalls++;
            lastVec3Loc = location;
            lastVec3[0] = x;
            lastVec3[1] = y;
            lastVec3[2] = z;
        }

        @Override
        public void uniform4f(int location, float x, float y, float z, float w) {
            totalCalls++;
            lastVec4Loc = location;
            lastVec4[0] = x;
            lastVec4[1] = y;
            lastVec4[2] = z;
            lastVec4[3] = w;
        }

        @Override
        public void vertexAttrib4f(int index, float x, float y, float z, float w) {
            noteThread();
            totalCalls++;
            vertexAttribCalls++;
            lastAttribIndex = index;
            lastAttrib[0] = x;
            lastAttrib[1] = y;
            lastAttrib[2] = z;
            lastAttrib[3] = w;
        }
    }

    private static final class MinimalFakeGl implements GlCallbacks {
        int fbo;
        int prog;
        int vw;
        int vh;

        @Override public void bindFramebuffer(int target, int framebuffer) { fbo = framebuffer; }
        @Override public void drawBuffers(int[] buffers) { }
        @Override public void useProgram(int program) { prog = program; }
        @Override public void viewport(int x, int y, int width, int height) { vw = width; vh = height; }
        @Override public void activeTexture(int textureUnit) { }
        @Override public void bindTexture2D(int texture) { }
        @Override public void blitDepth(int s, int d, int sw, int sh, int dw, int dh) { }
        @Override public int getBoundFramebuffer() { return fbo; }
        @Override public int getBoundProgram() { return prog; }
    }

    /** Public static fake matching LWJGL 3 GL11/GL13/GL20/GL30 signatures. */
    public static final class FakeLwjgl3 {
        static int readFbo;
        static int drawFbo;
        static int prog;
        static int vx; static int vy; static int vw; static int vh;
        static int activeTex;
        static int boundTex2D;
        static int[] drawBufs;
        static int blits;
        static int lastMatLoc;
        static boolean lastMatTranspose;
        static int lastMatLen;
        static float lastMat12Slot1;
        static int last1i;
        static float last1f;
        static float last3fY;
        static float last4fW;

        static void reset() {
            readFbo = 0; drawFbo = 0; prog = 0;
            vx = 0; vy = 0; vw = 0; vh = 0;
            activeTex = 0; boundTex2D = 0; drawBufs = null; blits = 0;
            lastMatLoc = -1; lastMatTranspose = false; lastMatLen = 0; lastMat12Slot1 = 0.0f;
            last1i = 0; last1f = 0.0f; last3fY = 0.0f; last4fW = 0.0f;
        }

        public static void glBindFramebuffer(int target, int fbo) {
            if (target == ShaderGbufferBridge.GL_READ_FRAMEBUFFER) {
                readFbo = fbo;
            } else if (target == ShaderGbufferBridge.GL_DRAW_FRAMEBUFFER) {
                drawFbo = fbo;
            } else {
                readFbo = fbo;
                drawFbo = fbo;
            }
        }

        public static void glBlitFramebuffer(int sx0, int sy0, int sx1, int sy1,
                int dx0, int dy0, int dx1, int dy1, int mask, int filter) {
            blits++;
        }

        public static void glDrawBuffers(int[] bufs) { drawBufs = bufs.clone(); }
        public static void glUseProgram(int p) { prog = p; }
        public static void glViewport(int x, int y, int w, int h) { vx = x; vy = y; vw = w; vh = h; }
        public static void glActiveTexture(int unit) { activeTex = unit; }
        public static void glBindTexture(int target, int tex) { boundTex2D = tex; }

        public static int glGetInteger(int pname) {
            if (pname == ShaderGbufferBridge.GL_READ_FRAMEBUFFER_BINDING) { return readFbo; }
            if (pname == ShaderGbufferBridge.GL_FRAMEBUFFER_BINDING) { return drawFbo; }
            if (pname == ShaderGbufferBridge.GL_CURRENT_PROGRAM) { return prog; }
            return 0;
        }

        public static void glGetIntegerv(int pname, int[] out) {
            out[0] = vx; out[1] = vy; out[2] = vw; out[3] = vh;
        }

        public static int glGetUniformLocation(int program, CharSequence name) {
            return (program == 12 && "marrow_TextureMatrix".contentEquals(name)) ? 7 : -1;
        }

        public static void glUniformMatrix4fv(int location, boolean transpose, float[] value) {
            lastMatLoc = location;
            lastMatTranspose = transpose;
            lastMatLen = value.length;
            lastMat12Slot1 = value.length > 28 ? value[28] : 0.0f;
        }

        public static void glUniform1i(int location, int v0) { last1i = v0; }
        public static void glUniform1f(int location, float v0) { last1f = v0; }
        public static void glUniform3f(int location, float x, float y, float z) { last3fY = y; }
        public static void glUniform4f(int location, float x, float y, float z, float w) { last4fW = w; }
    }

    /** Public static fake matching LWJGL 2 GL11/GL13/GL20 signatures. */
    public static final class FakeLwjgl2 {
        static int readFbo;
        static int drawFbo;
        static int prog;
        static int vx; static int vy; static int vw; static int vh;
        static int boundTex2D;
        static int lastDrawBuf0;
        static boolean lastIntBufWasDirectAnd16;
        static int lastMatLoc;
        static boolean lastMatBufDirect;
        static int lastMatRemaining;
        static float lastMat12Slot1;
        static int last1i;
        static float last1f;
        static float last3fZ;
        static float last4fW;

        static void reset() {
            readFbo = 0; drawFbo = 0; prog = 0;
            vx = 0; vy = 0; vw = 0; vh = 0;
            boundTex2D = 0; lastDrawBuf0 = -1; lastIntBufWasDirectAnd16 = false;
            lastMatLoc = -1; lastMatBufDirect = false; lastMatRemaining = 0; lastMat12Slot1 = 0.0f;
            last1i = 0; last1f = 0.0f; last3fZ = 0.0f; last4fW = 0.0f;
        }

        public static void glDrawBuffers(IntBuffer bufs) { lastDrawBuf0 = bufs.get(bufs.position()); }
        public static void glUseProgram(int p) { prog = p; }
        public static void glViewport(int x, int y, int w, int h) { vx = x; vy = y; vw = w; vh = h; }
        public static void glActiveTexture(int unit) { }
        public static void glBindTexture(int target, int tex) { boundTex2D = tex; }

        public static int glGetInteger(int pname) {
            if (pname == ShaderGbufferBridge.GL_READ_FRAMEBUFFER_BINDING) { return readFbo; }
            if (pname == ShaderGbufferBridge.GL_FRAMEBUFFER_BINDING) { return drawFbo; }
            if (pname == ShaderGbufferBridge.GL_CURRENT_PROGRAM) { return prog; }
            return 0;
        }

        public static void glGetInteger(int pname, IntBuffer out) {
            lastIntBufWasDirectAnd16 = out.isDirect() && out.capacity() >= 16;
            out.put(0, vx); out.put(1, vy); out.put(2, vw); out.put(3, vh);
        }

        public static int glGetUniformLocation(int program, CharSequence name) {
            return (program == 14 && "marrow_TextureMatrix".contentEquals(name)) ? 9 : -1;
        }

        public static void glUniformMatrix4(int location, boolean transpose, FloatBuffer matrices) {
            lastMatLoc = location;
            lastMatBufDirect = matrices.isDirect();
            lastMatRemaining = matrices.remaining();
            lastMat12Slot1 = matrices.remaining() > 28 ? matrices.get(matrices.position() + 28) : 0.0f;
        }

        public static void glUniform1i(int location, int v0) { last1i = v0; }
        public static void glUniform1f(int location, float v0) { last1f = v0; }
        public static void glUniform3f(int location, float x, float y, float z) { last3fZ = z; }
        public static void glUniform4f(int location, float x, float y, float z, float w) { last4fW = w; }
    }

    /** Public static fake matching LWJGL 2 EXT framebuffer signatures. */
    public static final class FakeLwjgl2Ext {
        static int blits;

        public static void glBindFramebufferEXT(int target, int fbo) {
            if (target == ShaderGbufferBridge.GL_READ_FRAMEBUFFER) {
                FakeLwjgl2.readFbo = fbo;
            } else if (target == ShaderGbufferBridge.GL_DRAW_FRAMEBUFFER) {
                FakeLwjgl2.drawFbo = fbo;
            } else {
                FakeLwjgl2.readFbo = fbo;
                FakeLwjgl2.drawFbo = fbo;
            }
        }

        public static void glBlitFramebufferEXT(int sx0, int sy0, int sx1, int sy1,
                int dx0, int dy0, int dx1, int dy1, int mask, int filter) {
            blits++;
        }
    }

    private static float[] makePerspective(float fovDeg, float aspect, float near, float far) {
        float f = (float) (1.0 / Math.tan(Math.toRadians(fovDeg) * 0.5));
        float[] m = new float[16];
        m[0] = f / aspect;
        m[5] = f;
        m[10] = (far + near) / (near - far);
        m[11] = -1.0f;
        m[14] = (2.0f * far * near) / (near - far);
        return m;
    }

    private static float[] makeLookAt(float ex, float ey, float ez,
            float cx, float cy, float cz, float ux, float uy, float uz) {
        double fx = cx - ex; double fy = cy - ey; double fz = cz - ez;
        double fl = Math.sqrt(fx * fx + fy * fy + fz * fz);
        fx /= fl; fy /= fl; fz /= fl;
        double sx = fy * uz - fz * uy;
        double sy = fz * ux - fx * uz;
        double sz = fx * uy - fy * ux;
        double sl = Math.sqrt(sx * sx + sy * sy + sz * sz);
        sx /= sl; sy /= sl; sz /= sl;
        double vx = sy * fz - sz * fy;
        double vy = sz * fx - sx * fz;
        double vz = sx * fy - sy * fx;
        float[] m = new float[16];
        m[0] = (float) sx; m[4] = (float) sy; m[8] = (float) sz;
        m[1] = (float) vx; m[5] = (float) vy; m[9] = (float) vz;
        m[2] = (float) -fx; m[6] = (float) -fy; m[10] = (float) -fz;
        m[12] = (float) -(sx * ex + sy * ey + sz * ez);
        m[13] = (float) -(vx * ex + vy * ey + vz * ez);
        m[14] = (float) (fx * ex + fy * ey + fz * ez);
        m[15] = 1.0f;
        return m;
    }

    private static void assertAllFinite(float[] m, String msg) {
        for (int i = 0; i < m.length; i++) {
            if (!Float.isFinite(m[i])) {
                throw new AssertionError(msg + ": non-finite at [" + i + "] = " + m[i]);
            }
        }
        passed++;
    }

    private static void assertOrthonormalDetPlus1(float[] m, String msg) {
        double r0 = m[0]; double r1 = m[4]; double r2 = m[8];
        double u0 = m[1]; double u1 = m[5]; double u2 = m[9];
        double b0 = m[2]; double b1 = m[6]; double b2 = m[10];
        checkNear(1.0, r0 * r0 + r1 * r1 + r2 * r2, 1.0e-5, msg + " |r|^2");
        checkNear(1.0, u0 * u0 + u1 * u1 + u2 * u2, 1.0e-5, msg + " |u|^2");
        checkNear(1.0, b0 * b0 + b1 * b1 + b2 * b2, 1.0e-5, msg + " |b|^2");
        checkNear(0.0, r0 * u0 + r1 * u1 + r2 * u2, 1.0e-5, msg + " r.u");
        checkNear(0.0, r0 * b0 + r1 * b1 + r2 * b2, 1.0e-5, msg + " r.b");
        checkNear(0.0, u0 * b0 + u1 * b1 + u2 * b2, 1.0e-5, msg + " u.b");
        double det = r0 * (u1 * b2 - u2 * b1) - r1 * (u0 * b2 - u2 * b0) + r2 * (u0 * b1 - u1 * b0);
        checkNear(1.0, det, 1.0e-5, msg + " det");
    }

    private static void checkNearIdentity(float[] m, float tol, String msg) {
        for (int r = 0; r < 4; r++) {
            for (int c = 0; c < 4; c++) {
                float want = (r == c) ? 1.0f : 0.0f;
                float got = m[c * 4 + r];
                if (!Float.isFinite(got) || Math.abs(got - want) > tol) {
                    throw new AssertionError(msg + " [" + r + "," + c + "]: want " + want + ", got " + got);
                }
            }
        }
        passed++;
    }

    private static void expectIllegalArg(Runnable r, String msg) {
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            passed++;
            return;
        }
        throw new AssertionError(msg + ": expected IllegalArgumentException");
    }

    private static void testDrawScopedSwapAndUniformCapture() {
        FakeExtendedGl gl = new FakeExtendedGl();
        gl.boundFbo = 7;
        gl.boundProgram = 0;
        // Vanilla terrain program V=11 (rendertype_solid: Sampler0=0, Sampler2=1).
        gl.setUniformLocation(11, "Sampler0", 1);
        gl.setUniformLocation(11, "Sampler2", 2);
        gl.setUniformLocation(11, "ModelViewMat", 3);
        gl.setUniformLocation(11, "ProjMat", 4);
        gl.setUniformLocation(11, "TextureMat", 5);
        gl.setUniformLocation(11, "ChunkOffset", 6);
        gl.setUniformLocation(11, "ColorModulator", 7);
        // Pack terrain program P=104 with disjoint locations (old eager swap would throw GL_INVALID_OPERATION).
        gl.setUniformLocation(104, "marrow_TextureMatrix", 20);
        gl.setUniformLocation(104, "marrow_texture_mat0", 21);
        gl.setUniformLocation(104, "marrow_texture_mat1", 22);
        gl.setUniformLocation(104, "chunkOffset", 23);
        gl.setUniformLocation(104, "marrow_chunk_offset", 24);
        gl.setUniformLocation(104, "ChunkOffset", 25);
        gl.setUniformLocation(104, "marrow_ModelViewMatrix", 26);
        gl.setUniformLocation(104, "ModelViewMat", 27);
        gl.setUniformLocation(104, "marrow_ProjectionMatrix", 28);
        gl.setUniformLocation(104, "ProjMat", 29);
        gl.setUniformLocation(104, "marrow_mvp", 30);
        gl.setUniformLocation(104, "marrow_NormalMatrix", 31);
        gl.setUniformLocation(104, "gtexture", 32);
        gl.setUniformLocation(104, "lightmap", 33);
        gl.setUniformLocation(104, "overlay", 34);
        gl.setUniformLocation(104, "alphaTestRef", 35);
        gl.setUniformLocation(104, "ColorModulator", 36);
        gl.attachedColors.add(Integer.valueOf(0));
        gl.hasDepthAttachment = true;

        HostDiagRing diag = new HostDiagRing();
        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl, new ShaderFrameUniforms(), diag);
        bridge.setDrawScopedSwap(true);
        bridge.configureFramebuffers(10, 0, 20, 1024);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
        bridge.setEnabled(true);

        boolean prevDrawSwapped = MarrowBridge.gbufferDrawSwapped;
        boolean prevIntercept = MarrowBridge.gbufferInterceptActive;
        MarrowBridge.GbufferListener prevListener = MarrowBridge.gbufferListener;
        try {
            bridge.beginFrame();
            check(bridge.isGbufferClearedThisFrame(), "gbuffer cleared in beginFrame");
            check(!bridge.hasRenderedGbufferThisFrame(), "no draw yet -> hasRenderedGbufferThisFrame false");

            checkEq(104, bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "terrain stage resolved");
            // In draw-scoped mode, beginStage does NOT leave pack program 104 bound over vanilla.
            checkEq(0, gl.boundProgram, "pack program deferred until onBeforeDraw");

            // ShaderInstance.apply() binds V=11 -> must remain 11 so vanilla uploads never hit P=104.
            checkEq(11, bridge.interceptUseProgram(11), "interceptUseProgram preserves vanilla 11");
            gl.boundProgram = 11;
            check(!bridge.isGeometryDrawnThisFrame(), "useProgram alone does not mark geometry drawn");

            // Vanilla uploads samplers, matrices, and ChunkOffset onto V=11.
            bridge.onGlUniform1i(1, 0); // Sampler0 -> unit 0
            bridge.onGlUniform1i(2, 1); // Sampler2 -> unit 1 (rendertype_solid!)
            FloatBuffer mvBuf = FloatBuffer.allocate(16);
            float[] mv = new float[16];
            ShaderGbufferBridge.setIdentity4x4(mv);
            mv[0] = 2.0f; mv[5] = 4.0f; mv[10] = 0.5f; // non-uniform scale to verify normal matrix
            mv[12] = -3.0f; mv[13] = 5.0f; mv[14] = 7.0f;
            mvBuf.put(mv).flip();
            bridge.onGlUniformMatrix4fv(3, false, mvBuf);
            checkEq(0, mvBuf.position(), "mvBuf position untouched");

            FloatBuffer projBuf = FloatBuffer.allocate(16);
            float[] proj = makePerspective(70.0f, 16.0f / 9.0f, 0.05f, 192.0f);
            projBuf.put(proj).flip();
            bridge.onGlUniformMatrix4fv(4, false, projBuf);
            checkEq(0, projBuf.position(), "projBuf position untouched");

            FloatBuffer coBuf = FloatBuffer.allocate(5);
            coBuf.position(2);
            coBuf.put(16.0f).put(-32.0f).put(48.0f);
            coBuf.position(2);
            bridge.onGlUniform3f(6, coBuf);
            checkEq(2, coBuf.position(), "coBuf non-zero position untouched");

            FloatBuffer cmBuf = FloatBuffer.wrap(new float[] { 0.8f, 0.7f, 0.6f, 0.9f });
            bridge.onGlUniform4f(7, cmBuf);

            // Setters while V is bound must defer rather than writing P's locations onto V.
            int mat4BeforeSetters = gl.mat4UploadCount;
            bridge.setAlphaTestRef(0.25f);
            checkEq(mat4BeforeSetters, gl.mat4UploadCount, "no mat4 upload while V bound");
            check(!gl.floatUploads.containsKey(Integer.valueOf(35)), "alphaTestRef deferred while V bound");

            // Draw 1: swaps 11 -> 104, uploads cached uniforms (and lightmap slot 1 preserved!).
            bridge.onBeforeDraw();
            checkEq(104, gl.boundProgram, "onBeforeDraw swapped to pack program 104");
            check(MarrowBridge.gbufferDrawSwapped, "gbufferDrawSwapped set true");
            checkEq(1L, bridge.getDrawsInGbufferThisFrame(), "drawsInGbuffer == 1");
            check(bridge.hasRenderedGbufferThisFrame(), "hasRenderedGbufferThisFrame true after draw");
            checkEq(0, gl.intUploads.get(Integer.valueOf(32)).intValue(), "gtexture -> unit 0");
            checkEq(1, gl.intUploads.get(Integer.valueOf(33)).intValue(), "lightmap -> unit 1 (from Sampler2)");
            check(!gl.intUploads.containsKey(Integer.valueOf(34)), "overlay skipped when lightmap owns unit 1");
            checkNear(16.0f, gl.vec3Uploads.get(Integer.valueOf(23))[0], 0.0f, "chunkOffset x");
            checkNear(-32.0f, gl.vec3Uploads.get(Integer.valueOf(24))[1], 0.0f, "marrow_chunk_offset y");
            checkNear(48.0f, gl.vec3Uploads.get(Integer.valueOf(25))[2], 0.0f, "ChunkOffset z");
            checkNear(0.5f, gl.lastMat3[0], 1.0e-6f, "normal mat (0,0) = 1/2");
            checkNear(0.25f, gl.lastMat3[4], 1.0e-6f, "normal mat (1,1) = 1/4");
            checkNear(2.0f, gl.lastMat3[8], 1.0e-6f, "normal mat (2,2) = 1/0.5");
            checkNear(1.0f / 256.0f, gl.mat4Uploads.get(Integer.valueOf(22))[0], 0.0f, "marrow_texture_mat1 m00");
            checkNear(0.03125f, gl.mat4Uploads.get(Integer.valueOf(22))[12], 0.0f, "marrow_texture_mat1 m03");
            checkNear(0.25f, gl.floatUploads.get(Integer.valueOf(35)).floatValue(), 0.0f, "alphaTestRef uploaded");
            checkNear(0.8f, gl.vec4Uploads.get(Integer.valueOf(36))[0], 0.0f, "ColorModulator uploaded");
            float[] expectedMvp = new float[16];
            ShaderGbufferBridge.multiply4x4(proj, mv, expectedMvp);
            float[] gotMvp = gl.mat4Uploads.get(Integer.valueOf(30));
            for (int i = 0; i < 16; i++) {
                checkNear(expectedMvp[i], gotMvp[i], 1.0e-5f, "marrow_mvp[" + i + "]");
            }

            bridge.onAfterDraw();
            checkEq(11, gl.boundProgram, "onAfterDraw restored vanilla program 11");
            check(!MarrowBridge.gbufferDrawSwapped, "gbufferDrawSwapped cleared");

            // Draw 2: only ChunkOffset changes -> 0 extra uniform lookups, 0 extra mat4/mat3/sampler uploads!
            int lookups1 = gl.uniformLookupCount;
            int mat4s1 = gl.mat4UploadCount;
            int mat3s1 = gl.mat3UploadCount;
            int ints1 = gl.intUploadCount;
            bridge.onGlUniform3f(6, FloatBuffer.wrap(new float[] { 32.0f, 0.0f, -16.0f }));
            bridge.onBeforeDraw();
            checkEq(104, gl.boundProgram, "draw 2 swapped to 104");
            checkEq(lookups1, gl.uniformLookupCount, "draw 2 made 0 glGetUniformLocation calls");
            checkEq(mat4s1, gl.mat4UploadCount, "draw 2 skipped unchanged mat4 uploads");
            checkEq(mat3s1, gl.mat3UploadCount, "draw 2 skipped unchanged mat3 uploads");
            checkEq(ints1, gl.intUploadCount, "draw 2 skipped unchanged sampler uploads");
            checkNear(32.0f, gl.vec3Uploads.get(Integer.valueOf(23))[0], 0.0f, "draw 2 chunkOffset x");
            bridge.onAfterDraw();
            checkEq(11, gl.boundProgram, "draw 2 restored vanilla 11");

            // Unresolved stage (P == 0) leaves drawsInGbuffer unchanged on a fresh frame.
            bridge.endStage();
            bridge.endFrame();

            bridge.beginFrame();
            checkEq(0L, bridge.getDrawsInGbufferThisFrame(), "drawsInGbuffer reset on beginFrame");
            checkEq(0, bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC), "unresolved sky stage -> 0");
            bridge.interceptUseProgram(12);
            gl.boundProgram = 12;
            bridge.onBeforeDraw();
            checkEq(12, gl.boundProgram, "P==0 does not swap program");
            checkEq(0L, bridge.getDrawsInGbufferThisFrame(), "P==0 does not count draw");
            check(!bridge.hasRenderedGbufferThisFrame(), "P==0 keeps hasRenderedGbufferThisFrame false");
            check(!bridge.isGeometryDrawnThisFrame(), "P==0 keeps geometryDrawnThisFrame false");
            bridge.onAfterDraw();
            bridge.endStage();

            // Exception during onBeforeDraw uniform upload immediately restores vanilla program V.
            bridge.invalidateUniformLocationCache();
            bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            bridge.interceptUseProgram(11);
            gl.boundProgram = 11;
            gl.throwOnUniformMatrix4fv = true;
            boolean threw = false;
            try {
                bridge.onBeforeDraw();
            } catch (RuntimeException expected) {
                threw = true;
            } finally {
                gl.throwOnUniformMatrix4fv = false;
            }
            check(threw, "onBeforeDraw propagated uniform exception");
            checkEq(11, gl.boundProgram, "onBeforeDraw exception restored vanilla 11");
            check(!MarrowBridge.gbufferDrawSwapped, "gbufferDrawSwapped cleared on exception");
            bridge.endStage();
            bridge.endFrame();
        } finally {
            MarrowBridge.gbufferDrawSwapped = prevDrawSwapped;
            MarrowBridge.gbufferInterceptActive = prevIntercept;
            MarrowBridge.setGbufferListener(prevListener);
        }
    }

    private static void testBeginFrameGbufferClearAndAttachmentProbe() {
        FakeExtendedGl gl = new FakeExtendedGl();
        gl.boundFbo = 7;
        gl.viewportX = 11;
        gl.viewportY = 23;
        gl.viewportW = 1280;
        gl.viewportH = 720;
        gl.colorMask[0] = true; gl.colorMask[1] = false; gl.colorMask[2] = true; gl.colorMask[3] = false;
        gl.depthMask = false;
        gl.scissorEnabled = true;
        gl.rasterDiscardEnabled = true;
        gl.clearColor[0] = 0.2f; gl.clearColor[1] = 0.3f; gl.clearColor[2] = 0.4f; gl.clearColor[3] = 0.9f;
        gl.clearDepth = 0.25d;
        gl.attachedColors.add(Integer.valueOf(0));
        gl.attachedColors.add(Integer.valueOf(2)); // sparse gap at attachment 1
        gl.hasDepthAttachment = true;

        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.configureFramebuffers(10, 0, 20, 1024);
        bridge.setEnabled(true);
        bridge.beginFrame();

        check(bridge.isGbufferClearedThisFrame(), "gbuffer cleared");
        checkEq(1, gl.clearCount, "single glClear issued");
        checkEq(ShaderGbufferBridge.GL_COLOR_BUFFER_BIT | ShaderGbufferBridge.GL_DEPTH_BUFFER_BIT,
                gl.lastClearMask, "cleared color + depth");
        check(Arrays.equals(new int[] {
                ShaderGbufferBridge.GL_COLOR_ATTACHMENT0,
                ShaderGbufferBridge.GL_NONE,
                ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 + 2
        }, gl.clearDrawBuffers), "sparse attachments cleared with GL_NONE gap");
        check(Arrays.equals(new boolean[] { true, true, true, true }, gl.clearColorMaskAtClear), "colorMask true at clear");
        check(gl.clearDepthMaskAtClear, "depthMask true at clear");
        check(!gl.clearScissorAtClear, "scissor disabled at clear");
        check(!gl.clearRasterDiscardAtClear, "rasterizer discard disabled at clear");
        checkNear(0.0f, gl.clearColorAtClear[3], 0.0f, "clear color alpha 0");
        checkNear(1.0d, gl.clearDepthAtClear, 0.0d, "clear depth 1.0");
        checkEq(0, gl.clearVpX, "clear viewport x == 0");
        checkEq(0, gl.clearVpY, "clear viewport y == 0");

        // All prior GL state restored immediately after clear.
        check(!gl.colorMask[1] && !gl.colorMask[3], "colorMask restored");
        check(!gl.depthMask, "depthMask restored");
        check(gl.scissorEnabled, "scissor restored");
        check(gl.rasterDiscardEnabled, "rasterizer discard restored");
        checkNear(0.9f, gl.clearColor[3], 1.0e-6f, "clearColor restored");
        checkNear(0.25d, gl.clearDepth, 1.0e-9d, "clearDepth restored");
        checkEq(11, gl.viewportX, "viewportX restored after clear");
        checkEq(23, gl.viewportY, "viewportY restored after clear");
        check(bridge.getProbedGbufferDrawBuffers() != null, "probed draw buffers cached");
        bridge.endFrame();
    }

    private static final class FakeRenderTarget {
        @SuppressWarnings("unused")
        public final int customFbo;

        FakeRenderTarget(int fbo) {
            this.customFbo = fbo;
        }
    }

    private static void testStageFbosRenderLevelLockAndBindWriteSuppression() {
        String prevField = ShaderGbufferBridge.registerRenderTargetFboField("customFbo");
        boolean prevLock = MarrowBridge.gbufferFboLockActive;
        boolean prevPending = MarrowBridge.isGbufferRenderLevelPending();
        try {
            FakeGl gl = new FakeGl();
            // Simulate Minecraft 1.21.1 runTick HEAD where default swapchain FBO 0 is bound.
            gl.boundFbo = 0;
            ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
            bridge.setDrawScopedSwap(true);
            bridge.configureFramebuffers(10, 0, 20, 1024);
            bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
            bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, 113);
            bridge.setStageFbo(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, 15);
            bridge.setEnabled(true);

            checkEq(15, bridge.resolveStageFbo(ShaderGbufferBridge.STAGE_GBUFFERS_WATER), "water direct stageFbo 15");
            checkEq(15, bridge.resolveStageFbo(ShaderGbufferBridge.STAGE_GBUFFERS_HAND_WATER), "hand_water inherits water stageFbo 15");
            checkEq(10, bridge.resolveStageFbo(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "terrain falls back to gbufferFbo 10");
            checkEq(20, bridge.resolveStageFbo(ShaderGbufferBridge.STAGE_SHADOW_SOLID), "shadow falls back to shadowFbo 20");

            bridge.beginFrame();
            checkEq(0, gl.boundFbo, "draw-scoped beginFrame restored prior FBO 0 after clear");
            // Vanilla binds mainRenderTarget (FBO 1) before calling LevelRenderer.renderLevel.
            gl.boundFbo = 1;
            bridge.beginRenderLevel();
            check(!bridge.isRenderLevelFboLocked(), "renderLevel lock stays deferred across initial vanilla clear");
            checkEq(1, bridge.getCapturedMainFbo(), "capturedMainFbo updated to real mainRenderTarget 1");
            checkEq(1, gl.boundFbo, "beginRenderLevel leaves main FBO 1 bound until first stage");

            // First non-shadow stage activates the renderLevel FBO lock and binds gbufferFbo 10.
            bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
            check(bridge.isRenderLevelFboLocked(), "renderLevel FBO lock active once first stage begins");
            checkEq(10, gl.boundFbo, "first stage bound gbufferFbo 10");
            bridge.endStage();
            check(bridge.isRenderLevelFboLocked(), "renderLevel FBO lock stays active after endStage");
            checkEq(10, gl.boundFbo, "endStage kept gbufferFbo 10 bound");

            // Between stages (interceptActive == false), mainFbo 1 redirects to 10 and only vetoes while 10 is bound.
            check(!bridge.isInterceptActive(), "interceptActive false between stages");
            FakeRenderTarget mainRt = new FakeRenderTarget(1);
            FakeRenderTarget scratchRt = new FakeRenderTarget(99);
            gl.boundFbo = bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 1);
            checkEq(10, gl.boundFbo, "mainFbo 1 redirected to 10 while renderLevel locked");
            check(bridge.shouldSuppressBindWrite(mainRt), "suppress main RenderTarget._bindWrite while 10 is bound");
            check(!bridge.shouldSuppressBindWrite(scratchRt), "allow scratch RenderTarget._bindWrite");

            // Scratch round trip (1 -> 99 -> main._bindWrite(true)) must NOT veto; must restore FBO 10 and viewport.
            gl.viewportX = 0; gl.viewportY = 0; gl.viewportW = 320; gl.viewportH = 180;
            gl.boundFbo = bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 99);
            checkEq(99, gl.boundFbo, "unrelated scratch FBO 99 passes through");
            check(!bridge.shouldSuppressBindWrite(mainRt), "do not suppress main._bindWrite after scratch FBO 99");
            if (!bridge.shouldSuppressBindWrite(mainRt)) {
                gl.boundFbo = bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, mainRt.customFbo);
                gl.viewport(0, 0, 1280, 720);
            }
            checkEq(10, gl.boundFbo, "actual bound FBO after 1 -> 99 -> main._bindWrite(true) is 10");
            checkEq(1280, gl.viewportW, "main._bindWrite(true) restored viewport width");
            checkEq(720, gl.viewportH, "main._bindWrite(true) restored viewport height");
            check(bridge.shouldSuppressBindWrite(mainRt), "suppress main._bindWrite again once 10 is bound");

            // Auxiliary copyDepthFrom unbinding to FBO 0 (or direct GL30 bind to 0) must also allow main._bindWrite(false).
            gl.boundFbo = bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 0);
            checkEq(0, gl.boundFbo, "copyDepthFrom unbind to FBO 0 passes through");
            check(!bridge.shouldSuppressBindWrite(mainRt), "do not suppress main._bindWrite(false) after FBO 0 unbind");
            gl.boundFbo = bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, mainRt.customFbo);
            checkEq(10, gl.boundFbo, "main._bindWrite(false) restored FBO 10 after FBO 0 unbind");
            // Unhooked direct FBO mutation is also caught before vetoing.
            gl.boundFbo = 0;
            check(!bridge.shouldSuppressBindWrite(mainRt), "do not suppress main._bindWrite when actual GL FBO is 0");
            gl.boundFbo = bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, mainRt.customFbo);
            checkEq(10, gl.boundFbo, "main._bindWrite restored FBO 10 after unhooked FBO 0");

            // Entering water stage binds per-stage FBO 15 and redirects mainFbo 1 -> 15.
            bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
            checkEq(15, gl.boundFbo, "water stage bound stageFbo 15");
            checkEq(15, bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 1),
                    "mainFbo 1 redirected to water stageFbo 15");
            bridge.endStage();
            checkEq(10, gl.boundFbo, "endStage restored gbufferFbo 10 while renderLevel locked");

            // endRenderLevel releases lock and restores mainFbo 1 before onWorldPost.
            bridge.endRenderLevel();
            check(!bridge.isRenderLevelFboLocked(), "renderLevel FBO lock released");
            checkEq(1, gl.boundFbo, "endRenderLevel restored mainFbo 1");
            check(!bridge.shouldSuppressBindWrite(new FakeRenderTarget(1)), "bindWrite allowed after endRenderLevel");
            bridge.endFrame();
        } finally {
            ShaderGbufferBridge.registerRenderTargetFboField(prevField);
            MarrowBridge.setGbufferRenderLevelState(null, prevPending, prevLock);
        }
    }

    private static void testConcurrentDisableRaces() {
        // 1. Standalone beginStage disabled off-thread during onGetBoundFramebuffer snapshot.
        FakeGl gl = new FakeGl();
        gl.boundFbo = 7;
        gl.boundReadFbo = 19;
        gl.boundProgram = 3;
        gl.expectedThread = Thread.currentThread();
        final ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.configureFramebuffers(10, 0, 20, 1024);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_BASIC, 100);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setEnabled(true);

        gl.onGetBoundFramebuffer = new Runnable() {
            @Override public void run() {
                gl.onGetBoundFramebuffer = null;
                runAndJoinDisable(bridge);
            }
        };
        checkEq(0, bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_BASIC), "standalone beginStage aborted on disable");
        checkEq(0, gl.glCallsFromOtherThread, "zero off-thread GL calls");
        check(!bridge.isEnabled(), "disabled after snapshot race");
        check(!bridge.isInterceptActive(), "interceptActive false after snapshot race");
        checkEq(ShaderGbufferBridge.STAGE_NONE, bridge.getCurrentStage(), "stage NONE after snapshot race");
        checkEq(7, gl.boundFbo, "draw FBO 7 untouched");
        checkEq(19, gl.boundReadFbo, "read FBO 19 untouched");
        checkEq(3, gl.boundProgram, "program 3 untouched");
        bridge.endStage();
        checkEq(7, gl.boundFbo, "draw FBO 7 still 7 after endStage");
        checkEq(19, gl.boundReadFbo, "read FBO 19 still 19 after endStage");
        checkEq(3, gl.boundProgram, "program 3 still 3 after endStage");

        // 2. Standalone beginStage disabled off-thread during bindFramebuffer: interceptActive stays false, endStage restores.
        bridge.setEnabled(true);
        gl.onInternalGlCall = new Runnable() {
            @Override public void run() {
                gl.onInternalGlCall = null;
                runAndJoinDisable(bridge);
            }
        };
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_BASIC);
        checkEq(0, gl.glCallsFromOtherThread, "zero off-thread GL calls during bind race");
        check(!bridge.isEnabled(), "disabled after bind race");
        check(!bridge.isInterceptActive(), "interceptActive NOT reactivated after bind race");
        bridge.endStage();
        checkEq(7, gl.boundFbo, "endStage restored draw FBO 7 after deferred disable");
        checkEq(19, gl.boundReadFbo, "endStage restored read FBO 19 after deferred disable");
        checkEq(3, gl.boundProgram, "endStage restored program 3 after deferred disable");
        checkEq(ShaderGbufferBridge.STAGE_NONE, bridge.getCurrentStage(), "stage NONE after deferred endStage");

        // 3. beginShadowPass disabled off-thread during shadow FBO bind: interceptActive stays false, endShadowPass restores.
        bridge.setEnabled(true);
        gl.onInternalGlCall = new Runnable() {
            @Override public void run() {
                gl.onInternalGlCall = null;
                runAndJoinDisable(bridge);
            }
        };
        bridge.beginShadowPass();
        check(!bridge.isInterceptActive(), "shadow interceptActive NOT reactivated after bind race");
        bridge.endShadowPass();
        checkEq(7, gl.boundFbo, "endShadowPass restored draw FBO 7");
        checkEq(19, gl.boundReadFbo, "endShadowPass restored read FBO 19");
        checkEq(3, gl.boundProgram, "endShadowPass restored program 3");
        gl.expectedThread = null;
    }

    private static void runAndJoinDisable(final ShaderGbufferBridge bridge) {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                bridge.setEnabled(false);
            }
        }, "gbuf-disable-race");
        t.start();
        try {
            t.join(5000L);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted waiting for disable thread", ie);
        }
    }

    private static class FakeGuiScreen17 {
        public int screenW = 640;
    }

    private static final class FakeGuiContainer17 extends FakeGuiScreen17 {
    }

    private static void testTooltipClampingAnd17FieldHooks() {
        int prevExcl = MarrowBridge.rightExclusionX;
        try {
            MarrowBridge.rightExclusionX = 0;
            checkEq(640, MarrowBridge.clampTooltipScreenWidth(640), "disabled passthrough");
            MarrowBridge.rightExclusionX = 414;
            checkEq(408, MarrowBridge.clampTooltipScreenWidth(640), "clamps to excl - 6");
            checkEq(300, MarrowBridge.clampTooltipScreenWidth(300), "smaller screenWidth unchanged");
            MarrowBridge.rightExclusionX = 10;
            checkEq(640, MarrowBridge.clampTooltipScreenWidth(640), "lim == 4 ignored");

            MarrowBridge.registerTooltip17WidthField("screenW");
            FakeGuiContainer17 scr = new FakeGuiContainer17();
            MarrowBridge.rightExclusionX = 414;
            MarrowBridge.onTooltip17Head(scr);
            checkEq(408, scr.screenW, "1.7.10 tooltip head clamps subclass field");
            MarrowBridge.onTooltip17Head(scr); // reentrant depth 2
            checkEq(408, scr.screenW, "1.7.10 reentrant keeps clamped width");
            MarrowBridge.rightExclusionX = 0; // cleared mid-call; tail must still restore!
            MarrowBridge.onTooltip17Tail(scr);
            checkEq(408, scr.screenW, "1.7.10 inner tail keeps clamped width");
            MarrowBridge.onTooltip17Tail(scr);
            checkEq(640, scr.screenW, "1.7.10 outer tail restores saved width even when rightExclusionX cleared");
        } finally {
            MarrowBridge.rightExclusionX = prevExcl;
            MarrowBridge.registerTooltip17WidthField(null);
        }
    }

    private static void testUniformPopulatedFlagAndRenderDistance() {
        ShaderFrameUniforms u = new ShaderFrameUniforms();
        check(!u.isPopulated(), "fresh ShaderFrameUniforms is not populated");
        check(u.isModelViewIdentity(), "fresh MV is identity");
        check(u.isProjectionIdentity(), "fresh Proj is identity");
        checkNear(256.0f, u.far, 0.0f, "default far 256");

        float[] id = new float[16];
        ShaderGbufferBridge.setIdentity4x4(id);
        u.setGbufferModelView(id);
        u.setGbufferProjection(id);
        check(!u.hasPopulatedMatrices(), "identity projection still flagged unpopulated");

        u.setGbufferProjection(makePerspective(70.0f, 16.0f / 9.0f, 0.05f, 192.0f));
        check(u.hasPopulatedMatrices(), "non-identity projection + MV marks populated");
        check(u.isPopulated(), "isPopulated true");

        check(!u.setRenderDistanceBlocks(0.0f), "rejects 0 render distance");
        check(!u.setRenderDistanceBlocks(Float.NaN), "rejects NaN render distance");
        check(!u.setRenderDistanceBlocks(0.05f), "rejects render distance == near");
        check(u.setRenderDistanceBlocks(192.0f), "accepts 192.0 blocks");
        checkNear(192.0f, u.far, 0.0f, "far updated to 192.0");

        u.reset();
        check(!u.isPopulated(), "reset clears populated flag");

        // Verify frameView HF_RENDER_DISTANCE sync in beginFrame.
        ByteBuffer prevFv = MarrowBridge.frameView;
        try {
            ByteBuffer fv = ByteBuffer.allocateDirect((int) HostAbi.HF_RENDER_DISTANCE + 16).order(ByteOrder.LITTLE_ENDIAN);
            fv.putFloat((int) HostAbi.HF_RENDER_DISTANCE, 320.0f);
            MarrowBridge.frameView = fv;
            ShaderGbufferBridge bridge = new ShaderGbufferBridge(new FakeGl());
            bridge.setEnabled(true);
            bridge.beginFrame();
            checkNear(320.0f, bridge.getUniforms().far, 0.0f, "beginFrame synced far from frameView HF_RENDER_DISTANCE");
            bridge.endFrame();
        } finally {
            MarrowBridge.frameView = prevFv;
        }
    }

    private static void testMidDrawAndRenderLevelOffThreadDisableCleanup() {
        boolean prevDrawSwapped = MarrowBridge.gbufferDrawSwapped;
        boolean prevFboLock = MarrowBridge.gbufferFboLockActive;
        boolean prevRlPending = MarrowBridge.isGbufferRenderLevelPending();
        boolean prevIntercept = MarrowBridge.gbufferInterceptActive;
        MarrowBridge.GbufferListener prevListener = MarrowBridge.gbufferListener;
        MarrowBridge.GbufferListener prevDrawListener = MarrowBridge.gbufferDrawListener;
        try {
            // Case A: Off-thread setGbufferListener(null) mid-draw retains draw listener until onAfterDraw restores V.
            FakeGl gl = new FakeGl();
            gl.boundFbo = 1;
            gl.boundProgram = 11;
            gl.expectedThread = Thread.currentThread();
            final ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
            bridge.setDrawScopedSwap(true);
            bridge.configureFramebuffers(10, 0, 20, 1024);
            bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
            final MarrowBridge.GbufferListener adapter = new MarrowBridge.GbufferListener() {};
            MarrowBridge.setGbufferListener(adapter);
            bridge.setEnabled(true);
            check(MarrowBridge.gbufferDrawListener != null, "BridgeHook attached as gbufferDrawListener");

            bridge.beginFrame();
            bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            MarrowBridge.gbufferInterceptActive = true;
            checkEq(11, bridge.interceptUseProgram(11), "vanilla program 11 retained before draw");
            MarrowBridge.onBeforeDraw();
            checkEq(104, gl.boundProgram, "onBeforeDraw swapped to pack program 104");
            check(MarrowBridge.gbufferDrawSwapped, "gbufferDrawSwapped true mid-draw");

            runAndJoin(new Runnable() {
                @Override public void run() {
                    MarrowBridge.gbufferInterceptActive = false;
                    MarrowBridge.setGbufferListener(null);
                }
            }, "mid-draw-disable");

            checkEq(0, gl.glCallsFromOtherThread, "zero off-thread GL calls during mid-draw disable");
            check(!MarrowBridge.gbufferInterceptActive, "gbufferInterceptActive cleared immediately");
            check(MarrowBridge.gbufferListener == null, "gbufferListener cleared immediately");
            check(MarrowBridge.gbufferDrawSwapped, "gbufferDrawSwapped preserved until onAfterDraw");
            check(MarrowBridge.gbufferDrawListener != null, "gbufferDrawListener retained until onAfterDraw");
            check(MarrowBridge.isGbufferDrawDetachPending(), "detach pending flag set mid-draw");

            MarrowBridge.onAfterDraw();
            checkEq(11, gl.boundProgram, "onAfterDraw restored vanilla program 11 after off-thread disable");
            check(!MarrowBridge.gbufferDrawSwapped, "gbufferDrawSwapped cleared after onAfterDraw");
            check(MarrowBridge.gbufferDrawListener == null, "gbufferDrawListener detached automatically after onAfterDraw");
            check(!MarrowBridge.isGbufferDrawDetachPending(), "detach pending cleared after onAfterDraw");
            bridge.endStage();
            bridge.endFrame();

            // Case B: Combined draw swap + renderLevel FBO lock keeps draw listener until BOTH finish restoring.
            gl.boundFbo = 1;
            gl.boundProgram = 11;
            MarrowBridge.setGbufferListener(adapter);
            bridge.beginFrame();
            bridge.beginRenderLevel();
            bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            check(MarrowBridge.gbufferFboLockActive, "FBO lock active in stage");
            MarrowBridge.gbufferInterceptActive = true;
            bridge.interceptUseProgram(11);
            MarrowBridge.onBeforeDraw();
            checkEq(104, gl.boundProgram, "case B swapped to pack program 104");

            runAndJoin(new Runnable() {
                @Override public void run() {
                    bridge.setEnabled(false);
                    MarrowBridge.gbufferInterceptActive = false;
                    MarrowBridge.setGbufferListener(null);
                }
            }, "mid-draw-fbo-disable");

            checkEq(0, gl.glCallsFromOtherThread, "zero off-thread GL calls in case B");
            check(MarrowBridge.gbufferDrawListener != null, "case B draw listener retained");
            checkEq(1, MarrowBridge.onGlBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 1),
                    "no new FBO redirection while detach pending");
            check(!MarrowBridge.shouldSuppressBindWrite(new FakeRenderTarget(1)),
                    "no new bindWrite veto while detach pending");

            MarrowBridge.onAfterDraw();
            checkEq(11, gl.boundProgram, "case B onAfterDraw restored vanilla program 11");
            check(!MarrowBridge.gbufferDrawSwapped, "case B draw swap cleared");
            check(MarrowBridge.gbufferFboLockActive, "case B FBO lock still active until onRenderLevelEnd");
            check(MarrowBridge.gbufferDrawListener != null, "case B draw listener still retained for onRenderLevelEnd");

            MarrowBridge.onRenderLevelEnd();
            checkEq(1, gl.boundFbo, "case B onRenderLevelEnd restored main FBO 1");
            check(!MarrowBridge.gbufferFboLockActive, "case B FBO lock cleared");
            check(MarrowBridge.gbufferDrawListener == null, "case B draw listener detached after onRenderLevelEnd");
            check(!MarrowBridge.isGbufferDrawDetachPending(), "case B detach pending cleared");
            bridge.endStage();
            bridge.endFrame();

            // Case C: Re-attaching the same main listener cancels pending detach while still restoring vanilla program.
            gl.boundFbo = 1;
            gl.boundProgram = 11;
            MarrowBridge.setGbufferListener(adapter);
            bridge.setEnabled(true);
            MarrowBridge.GbufferListener hook = MarrowBridge.gbufferDrawListener;
            bridge.beginFrame();
            bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            MarrowBridge.gbufferInterceptActive = true;
            bridge.interceptUseProgram(11);
            MarrowBridge.onBeforeDraw();
            MarrowBridge.setGbufferListener(null);
            check(MarrowBridge.isGbufferDrawDetachPending(), "case C detach pending before re-attach");
            MarrowBridge.setGbufferListener(adapter);
            check(!MarrowBridge.isGbufferDrawDetachPending(), "case C same-owner re-attach canceled pending detach");
            MarrowBridge.onAfterDraw();
            checkEq(11, gl.boundProgram, "case C vanilla program 11 restored");
            check(MarrowBridge.gbufferDrawListener == hook, "case C draw listener stayed attached");
            bridge.endStage();
            bridge.endFrame();
            bridge.setEnabled(false);
            MarrowBridge.setGbufferListener(null);

            // Case D: Replacing draw listener mid-draw delivers onAfterDraw to old listener, then installs new listener.
            final int[] afterCounts = new int[] { 0, 0 };
            MarrowBridge.GbufferListener l1 = new MarrowBridge.GbufferListener() {
                @Override public void onAfterDraw() { afterCounts[0]++; }
            };
            MarrowBridge.GbufferListener l2 = new MarrowBridge.GbufferListener() {
                @Override public void onAfterDraw() { afterCounts[1]++; }
            };
            MarrowBridge.setGbufferDrawListener(l1);
            MarrowBridge.gbufferDrawSwapped = true;
            MarrowBridge.setGbufferDrawListener(l2);
            check(MarrowBridge.gbufferDrawListener == l1, "case D l1 retained until cleanup");
            MarrowBridge.onAfterDraw();
            checkEq(1, afterCounts[0], "case D l1 received onAfterDraw");
            checkEq(0, afterCounts[1], "case D l2 did not receive l1 onAfterDraw");
            check(MarrowBridge.gbufferDrawListener == l2, "case D l2 installed after l1 cleaned up");
            MarrowBridge.setGbufferDrawListener(null);

            // Case E: Main-only listener (no draw listener) still receives onAfterDraw after setGbufferListener(null).
            MarrowBridge.setGbufferListener(l1);
            MarrowBridge.gbufferDrawSwapped = true;
            MarrowBridge.setGbufferListener(null);
            check(MarrowBridge.gbufferListener == null, "case E main listener cleared");
            MarrowBridge.onAfterDraw();
            checkEq(2, afterCounts[0], "case E promoted main listener received onAfterDraw");
            check(MarrowBridge.gbufferDrawListener == null, "case E promoted listener detached");
            check(!MarrowBridge.isGbufferDrawDetachPending(), "case E detach pending cleared");

            // Case F: Main-only listener A pinned on draw entry; installing draw listener B mid-draw defers B until A cleans up.
            final int[] ownerCounts = new int[] { 0, 0, 0, 0 };
            MarrowBridge.GbufferListener mainA = new MarrowBridge.GbufferListener() {
                @Override public void onBeforeDraw() {
                    MarrowBridge.setGbufferDrawSwapped(true);
                }
                @Override public void onAfterDraw() {
                    ownerCounts[0]++;
                }
                @Override public void onRenderLevelBegin() {
                    MarrowBridge.setGbufferFboLockActive(true);
                }
                @Override public void onRenderLevelEnd() {
                    ownerCounts[2]++;
                }
            };
            MarrowBridge.GbufferListener drawB = new MarrowBridge.GbufferListener() {
                @Override public void onAfterDraw() {
                    ownerCounts[1]++;
                }
                @Override public void onRenderLevelEnd() {
                    ownerCounts[3]++;
                }
            };
            MarrowBridge.setGbufferListener(mainA);
            check(MarrowBridge.gbufferDrawListener == null, "case F starts with null draw listener");
            MarrowBridge.gbufferInterceptActive = true;
            MarrowBridge.onBeforeDraw();
            check(MarrowBridge.gbufferDrawSwapped, "case F mainA marked draw swapped");
            MarrowBridge.setGbufferDrawListener(drawB);
            check(MarrowBridge.gbufferDrawListener == mainA, "case F pinned mainA instead of installing drawB");
            check(MarrowBridge.isGbufferDrawDetachPending(), "case F deferred drawB while mainA owns swap");
            MarrowBridge.onAfterDraw();
            checkEq(1, ownerCounts[0], "case F mainA received onAfterDraw cleanup");
            checkEq(0, ownerCounts[1], "case F drawB did not steal mainA onAfterDraw");
            check(!MarrowBridge.gbufferDrawSwapped, "case F swap flag cleared after mainA cleanup");
            check(MarrowBridge.gbufferDrawListener == drawB, "case F drawB installed after mainA cleaned up");
            check(!MarrowBridge.isGbufferDrawDetachPending(), "case F detach pending cleared");
            MarrowBridge.setGbufferDrawListener(null);

            // Case F2: Same deferred handoff for renderLevel lock owned by main-only listener A, plus null clear safety.
            MarrowBridge.onRenderLevelBegin();
            check(MarrowBridge.gbufferFboLockActive, "case F2 mainA locked FBO");
            MarrowBridge.setGbufferDrawListener(null);
            check(MarrowBridge.gbufferFboLockActive, "case F2 null draw-listener clear preserves mainA FBO lock");
            MarrowBridge.setGbufferDrawListener(drawB);
            check(MarrowBridge.gbufferDrawListener == mainA, "case F2 pinned mainA for renderLevel cleanup");
            MarrowBridge.onRenderLevelEnd();
            checkEq(1, ownerCounts[2], "case F2 mainA received onRenderLevelEnd");
            checkEq(0, ownerCounts[3], "case F2 drawB did not steal mainA onRenderLevelEnd");
            check(MarrowBridge.gbufferDrawListener == drawB, "case F2 drawB installed after renderLevelEnd");
            MarrowBridge.gbufferInterceptActive = false;
            MarrowBridge.setGbufferDrawListener(null);

            // Case F3: Replacing main listener A with C while mainA owns a draw swap still delivers cleanup to A.
            final int[] mainCCount = new int[] { 0 };
            MarrowBridge.GbufferListener mainC = new MarrowBridge.GbufferListener() {
                @Override public void onAfterDraw() {
                    mainCCount[0]++;
                }
            };
            MarrowBridge.gbufferInterceptActive = true;
            MarrowBridge.onBeforeDraw();
            MarrowBridge.setGbufferListener(mainC);
            check(MarrowBridge.gbufferListener == mainC, "case F3 mainC installed");
            check(MarrowBridge.gbufferDrawListener == mainA, "case F3 mainA pinned until cleanup");
            MarrowBridge.onAfterDraw();
            checkEq(2, ownerCounts[0], "case F3 mainA received onAfterDraw");
            checkEq(0, mainCCount[0], "case F3 mainC did not steal mainA onAfterDraw");
            check(MarrowBridge.gbufferDrawListener == null, "case F3 promoted mainA detached");
            check(MarrowBridge.gbufferListener == mainC, "case F3 mainC remains active");
            MarrowBridge.gbufferInterceptActive = false;
            MarrowBridge.setGbufferListener(null);

            // Case G: Standalone beginRenderLevel (no beginFrame) rollback restores pre-stage draw/read FBOs 1/2
            // and preserves capturedMainFbo when rearming the pending lock.
            FakeGl rlGl = new FakeGl();
            rlGl.boundFbo = 1;
            rlGl.boundReadFbo = 2;
            rlGl.boundProgram = 11;
            ShaderGbufferBridge rlBridge = new ShaderGbufferBridge(rlGl);
            rlBridge.configureFramebuffers(10, 0, 20, 1024);
            rlBridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
            rlBridge.setStageDrawBuffers(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN,
                    new int[] { ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 });
            rlBridge.setEnabled(true);

            rlBridge.beginRenderLevel();
            check(!rlBridge.isRenderLevelFboLocked(), "case G lock deferred until first stage");
            rlGl.throwOnDrawBuffers = true;
            boolean rlThrew = false;
            try {
                rlBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            } catch (RuntimeException expected) {
                rlThrew = true;
            } finally {
                rlGl.throwOnDrawBuffers = false;
            }
            check(rlThrew, "case G drawBuffers exception propagated");
            checkEq(1, rlGl.boundFbo, "case G rollback restored pre-stage draw FBO 1");
            checkEq(2, rlGl.boundReadFbo, "case G rollback restored pre-stage read FBO 2");
            check(!rlBridge.isRenderLevelFboLocked(), "case G lock cleared back to pending");

            // Retrying beginStage activates the rearmed pending lock and still redirects capturedMainFbo 1 -> 10.
            rlBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            check(rlBridge.isRenderLevelFboLocked(), "case G retry activated lock");
            checkEq(10, rlBridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 1),
                    "case G capturedMainFbo 1 preserved across rollback");
            rlBridge.endStage();
            rlBridge.endRenderLevel();
            checkEq(1, rlGl.boundFbo, "case G endRenderLevel restored draw FBO 1");
            checkEq(2, rlGl.boundReadFbo, "case G endRenderLevel restored read FBO 2");

            // Calling endRenderLevel directly after rollback (without retry) also leaves draw/read at 1/2.
            rlBridge.beginRenderLevel();
            rlGl.throwOnDrawBuffers = true;
            boolean rlThrew2 = false;
            try {
                rlBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            } catch (RuntimeException expected) {
                rlThrew2 = true;
            } finally {
                rlGl.throwOnDrawBuffers = false;
            }
            check(rlThrew2, "case G2 drawBuffers exception propagated");
            rlBridge.endRenderLevel();
            checkEq(1, rlGl.boundFbo, "case G2 direct endRenderLevel leaves draw FBO 1");
            checkEq(2, rlGl.boundReadFbo, "case G2 direct endRenderLevel leaves read FBO 2");
            check(!rlBridge.isRenderLevelFboLocked(), "case G2 lock inactive after endRenderLevel");
            rlBridge.setEnabled(false);

            gl.expectedThread = null;
        } finally {
            MarrowBridge.gbufferDrawSwapped = false;
            MarrowBridge.setGbufferRenderLevelState(null, false, false);
            MarrowBridge.gbufferInterceptActive = false;
            MarrowBridge.setGbufferDrawListener(null);
            MarrowBridge.setGbufferListener(null);
            MarrowBridge.setGbufferListener(prevListener);
            MarrowBridge.setGbufferDrawListener(prevDrawListener);
            MarrowBridge.gbufferDrawSwapped = prevDrawSwapped;
            MarrowBridge.setGbufferRenderLevelState(null, prevRlPending, prevFboLock);
            MarrowBridge.gbufferInterceptActive = prevIntercept;
        }
    }

    private static void runAndJoin(Runnable task, String name) {
        Thread t = new Thread(task, name);
        t.start();
        try {
            t.join(5000L);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted waiting for " + name, ie);
        }
        if (t.isAlive()) {
            throw new AssertionError("Timed out waiting for " + name);
        }
    }

    private static void testVanillaFogClearAndStageDrawBuffersAndShadowChunkOffset() {
        // 1. Vanilla fog clear in LevelRenderer.renderLevel must not overwrite zero-cleared G-buffer FBO 10.
        final Map<Integer, float[]> clearColorByFbo = new HashMap<Integer, float[]>();
        final Map<Integer, Integer> clearCountByFbo = new HashMap<Integer, Integer>();
        FakeExtendedGl gl = new FakeExtendedGl() {
            @Override public void clear(int mask) {
                super.clear(mask);
                clearColorByFbo.put(Integer.valueOf(boundFbo), clearColor.clone());
                Integer prev = clearCountByFbo.get(Integer.valueOf(boundFbo));
                clearCountByFbo.put(Integer.valueOf(boundFbo), Integer.valueOf((prev != null ? prev.intValue() : 0) + 1));
            }
        };
        gl.attachedColors.add(Integer.valueOf(0));
        gl.attachedColors.add(Integer.valueOf(1));
        gl.hasDepthAttachment = true;
        gl.boundFbo = 0;
        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setDrawScopedSwap(true);
        bridge.configureFramebuffers(10, 0, 20, 1024);
        int[] defaultBufs = new int[] {
            ShaderGbufferBridge.GL_COLOR_ATTACHMENT0,
            ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 + 1
        };
        int[] singleBuf = new int[] { ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 };
        bridge.setDefaultDrawBuffers(defaultBufs);
        bridge.setStageFbo(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, 15);
        bridge.setStageDrawBuffers(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, singleBuf);
        bridge.setStageDrawBuffers(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, singleBuf);
        bridge.setEnabled(true);

        bridge.beginFrame();
        checkEq(0, gl.boundFbo, "draw-scoped beginFrame restored swapchain FBO 0");
        checkEq(1, clearCountByFbo.get(Integer.valueOf(10)).intValue(), "gbuffer 10 cleared once in beginFrame");
        checkNear(0.0f, clearColorByFbo.get(Integer.valueOf(10))[0], 0.0f, "gbuffer 10 cleared to 0");

        // Vanilla binds main FBO 1, enters renderLevel, and runs FogRenderer + RenderSystem.clear(16640).
        gl.boundFbo = 1;
        bridge.beginRenderLevel();
        checkEq(1, gl.boundFbo, "main FBO 1 stays bound across renderLevel initial clear");
        gl.clearColor(0.7f, 0.8f, 1.0f, 0.0f);
        gl.clear(ShaderGbufferBridge.GL_COLOR_BUFFER_BIT | ShaderGbufferBridge.GL_DEPTH_BUFFER_BIT);
        checkEq(1, clearCountByFbo.get(Integer.valueOf(1)).intValue(), "vanilla fog clear hit main FBO 1");
        checkEq(1, clearCountByFbo.get(Integer.valueOf(10)).intValue(), "gbuffer 10 was NOT cleared by vanilla fog clear");
        checkNear(0.0f, clearColorByFbo.get(Integer.valueOf(10))[0], 0.0f, "gbuffer 10 auxiliary clear stayed 0");

        // 2. Stage exit must NOT write gbuffer defaultDrawBuffers onto a separate stage FBO (15).
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
        checkEq(15, gl.boundFbo, "water stage bound FBO 15");
        check(Arrays.equals(singleBuf, gl.drawBuffersByFbo.get(Integer.valueOf(15))), "water FBO 15 has [COLOR0]");
        bridge.endStage();
        checkEq(10, gl.boundFbo, "endStage restored locked gbuffer 10");
        check(Arrays.equals(singleBuf, gl.drawBuffersByFbo.get(Integer.valueOf(15))),
                "water FBO 15 kept [COLOR0] after endStage");
        check(Arrays.equals(defaultBufs, gl.drawBuffersByFbo.get(Integer.valueOf(10))),
                "gbuffer 10 kept [COLOR0, COLOR1]");

        // Terrain on gbuffer 10 with custom [COLOR0] restores [COLOR0, COLOR1] onto 10 on endStage.
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        check(Arrays.equals(singleBuf, gl.drawBuffersByFbo.get(Integer.valueOf(10))), "terrain set [COLOR0] on 10");
        bridge.endStage();
        check(Arrays.equals(defaultBufs, gl.drawBuffersByFbo.get(Integer.valueOf(10))),
                "terrain endStage restored [COLOR0, COLOR1] on 10");

        // Direct switch terrain (10, [COLOR0]) -> water (15, [COLOR0]) -> endStage restores 10 without touching 15.
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
        bridge.endStage();
        check(Arrays.equals(singleBuf, gl.drawBuffersByFbo.get(Integer.valueOf(15))),
                "direct switch endStage kept [COLOR0] on FBO 15");
        check(Arrays.equals(defaultBufs, gl.drawBuffersByFbo.get(Integer.valueOf(10))),
                "direct switch endStage restored [COLOR0, COLOR1] on FBO 10");

        bridge.endRenderLevel();
        checkEq(1, gl.boundFbo, "endRenderLevel restored main FBO 1");
        bridge.endFrame();

        // Standalone beginRenderLevel (when gbufferClearedThisFrame is false) clears 10 and restores 1.
        ShaderGbufferBridge standalone = new ShaderGbufferBridge(gl);
        standalone.setDrawScopedSwap(true);
        standalone.configureFramebuffers(10, 0, 20, 1024);
        standalone.setEnabled(true);
        clearCountByFbo.clear();
        gl.boundFbo = 1;
        standalone.beginRenderLevel();
        Integer standaloneClears = clearCountByFbo.get(Integer.valueOf(10));
        checkEq(1, standaloneClears != null ? standaloneClears.intValue() : 0, "standalone beginRenderLevel cleared 10");
        checkEq(1, gl.boundFbo, "standalone beginRenderLevel restored main FBO 1");
        standalone.endRenderLevel();

        // 3. Shadow passes receive per-section chunkOffset and reset it to (0,0,0) on pass/stage boundaries.
        FakeGl sgl = new FakeGl();
        sgl.setUniformLocation(50, "chunkOffset", 7);
        sgl.setUniformLocation(50, "marrow_TextureMatrix", 8);
        sgl.setUniformLocation(51, "chunkOffset", 9);
        ShaderGbufferBridge sb = new ShaderGbufferBridge(sgl);
        sb.configureFramebuffers(10, 0, 20, 1024);
        sb.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        sb.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_SOLID, 51);
        sb.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_ENTITIES, 50);
        sb.setEnabled(true);
        sb.beginFrame();
        sb.setChunkOffset(16.0f, 32.0f, -48.0f);
        check(sb.beginShadowPass(), "beginShadowPass entered");
        checkEq(0, sgl.mat4UploadCount, "beginShadowPass does not upload marrow_TextureMatrix");
        checkEq(7, sgl.lastVec3Loc, "beginShadowPass uploaded chunkOffset to shadow root 50");
        checkNear(0.0f, sgl.lastVec3[0], 0.0f, "beginShadowPass reset chunkOffset x to 0");
        checkNear(0.0f, sgl.lastVec3[1], 0.0f, "beginShadowPass reset chunkOffset y to 0");
        checkNear(0.0f, sgl.lastVec3[2], 0.0f, "beginShadowPass reset chunkOffset z to 0");

        sb.beginStage(ShaderGbufferBridge.STAGE_SHADOW_SOLID);
        sb.setChunkOffset(64.0f, 16.0f, -32.0f);
        checkEq(9, sgl.lastVec3Loc, "setChunkOffset uploaded live to shadow_solid 51");
        checkNear(64.0f, sgl.lastVec3[0], 0.0f, "shadow_solid chunkOffset x");
        checkNear(16.0f, sgl.lastVec3[1], 0.0f, "shadow_solid chunkOffset y");
        checkNear(-32.0f, sgl.lastVec3[2], 0.0f, "shadow_solid chunkOffset z");

        sb.endStage();
        checkEq(7, sgl.lastVec3Loc, "shadow endStage reset chunkOffset on shadow root 50");
        checkNear(0.0f, sgl.lastVec3[0], 0.0f, "shadow endStage reset chunkOffset x to 0");
        checkNear(0.0f, sgl.lastVec3[1], 0.0f, "shadow endStage reset chunkOffset y to 0");
        checkNear(0.0f, sgl.lastVec3[2], 0.0f, "shadow endStage reset chunkOffset z to 0");

        sb.beginStage(ShaderGbufferBridge.STAGE_SHADOW_SOLID);
        sb.setChunkOffset(48.0f, 0.0f, 80.0f);
        sb.beginStage(ShaderGbufferBridge.STAGE_SHADOW_ENTITIES);
        checkEq(7, sgl.lastVec3Loc, "shadow_entities received reset chunkOffset on prog 50");
        checkNear(0.0f, sgl.lastVec3[0], 0.0f, "shadow_entities chunkOffset x is 0");
        checkNear(0.0f, sgl.lastVec3[2], 0.0f, "shadow_entities chunkOffset z is 0");
        checkEq(0, sgl.mat4UploadCount, "shadow stages never upload marrow_TextureMatrix");

        // Reapply after vanilla program switch inside shadow pass re-uploads chunkOffset without mat4.
        sb.beginStage(ShaderGbufferBridge.STAGE_SHADOW_SOLID);
        sb.setChunkOffset(8.0f, 4.0f, -12.0f);
        sgl.lastVec3Loc = -1;
        checkEq(0, sb.interceptUseProgram(0), "shadow useProgram 0 resets reapply guard");
        checkEq(51, sb.interceptUseProgram(99), "shadow useProgram 99 redirects to 51");
        checkEq(9, sgl.lastVec3Loc, "reapplyUniformsIfNeeded uploaded chunkOffset in shadow stage");
        checkNear(8.0f, sgl.lastVec3[0], 0.0f, "reapplied shadow chunkOffset x");
        checkEq(0, sgl.mat4UploadCount, "reapplyUniformsIfNeeded skips marrow_TextureMatrix in shadow stage");

        sb.endShadowPass();
        sb.endFrame();
    }

    private static void testRenderStageMappingOverrideAndDirtyUpload() {
        // 1. Canonical MC_RENDER_STAGE_* ordinals match glsl/compat.blood and pass_graph_rt.blood (0..23).
        int[] ordinals = new int[] {
            ShaderGbufferBridge.MC_RENDER_STAGE_NONE,
            ShaderGbufferBridge.MC_RENDER_STAGE_SKY,
            ShaderGbufferBridge.MC_RENDER_STAGE_SUNSET,
            ShaderGbufferBridge.MC_RENDER_STAGE_CUSTOM_SKY,
            ShaderGbufferBridge.MC_RENDER_STAGE_SUN,
            ShaderGbufferBridge.MC_RENDER_STAGE_MOON,
            ShaderGbufferBridge.MC_RENDER_STAGE_STARS,
            ShaderGbufferBridge.MC_RENDER_STAGE_VOID,
            ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_SOLID,
            ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_CUTOUT_MIPPED,
            ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_CUTOUT,
            ShaderGbufferBridge.MC_RENDER_STAGE_ENTITIES,
            ShaderGbufferBridge.MC_RENDER_STAGE_BLOCK_ENTITIES,
            ShaderGbufferBridge.MC_RENDER_STAGE_DESTROY,
            ShaderGbufferBridge.MC_RENDER_STAGE_OUTLINE,
            ShaderGbufferBridge.MC_RENDER_STAGE_DEBUG,
            ShaderGbufferBridge.MC_RENDER_STAGE_HAND_SOLID,
            ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_TRANSLUCENT,
            ShaderGbufferBridge.MC_RENDER_STAGE_TRIPWIRE,
            ShaderGbufferBridge.MC_RENDER_STAGE_PARTICLES,
            ShaderGbufferBridge.MC_RENDER_STAGE_CLOUDS,
            ShaderGbufferBridge.MC_RENDER_STAGE_RAIN_SNOW,
            ShaderGbufferBridge.MC_RENDER_STAGE_WORLD_BORDER,
            ShaderGbufferBridge.MC_RENDER_STAGE_HAND_TRANSLUCENT
        };
        for (int i = 0; i < ordinals.length; i++) {
            checkEq(i, ordinals[i], "MC_RENDER_STAGE ordinal " + i);
        }
        checkEq(23, ShaderGbufferBridge.MAX_MC_RENDER_STAGE, "MAX_MC_RENDER_STAGE");

        // 2. defaultRenderStageForGbufferStage covers all 23 canonical STAGE_* IDs plus invalid IDs.
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_NONE,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_NONE), "map NONE");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_NONE,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_SHADOW), "map SHADOW");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_SOLID,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_SHADOW_SOLID), "map SHADOW_SOLID");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_CUTOUT,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_SHADOW_CUTOUT), "map SHADOW_CUTOUT");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_TRANSLUCENT,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_SHADOW_WATER), "map SHADOW_WATER");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_ENTITIES,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_SHADOW_ENTITIES), "map SHADOW_ENTITIES");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_NONE,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_BASIC), "map BASIC");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_SKY,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC), "map SKYBASIC");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_CUSTOM_SKY,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYTEXTURED), "map SKYTEXTURED");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_CLOUDS,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_CLOUDS), "map CLOUDS");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_SOLID,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "map TERRAIN");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_DESTROY,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_DAMAGEDBLOCK), "map DAMAGEDBLOCK");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_BLOCK_ENTITIES,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_BLOCK), "map BLOCK");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_BLOCK_ENTITIES,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_BEACONBEAM), "map BEACONBEAM");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_ENTITIES,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_ITEM), "map ITEM");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_ENTITIES,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES), "map ENTITIES");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_ENTITIES,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_ARMOR_GLINT), "map ARMOR_GLINT");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_RAIN_SNOW,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_WEATHER), "map WEATHER");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_HAND_SOLID,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_HAND), "map HAND");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_TRANSLUCENT,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER), "map WATER");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_HAND_TRANSLUCENT,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_HAND_WATER), "map HAND_WATER");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_PARTICLES,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED), "map TEXTURED");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_PARTICLES,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED_LIT), "map TEXTURED_LIT");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_NONE,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(-1), "map -1");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_NONE,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(6), "map gap 6");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_NONE,
                ShaderGbufferBridge.defaultRenderStageForGbufferStage(99), "map 99");

        // 3. Additional cutout alphaTestRef helper names stay 0.1f (and cutout_mipped 0.5f).
        checkNear(0.1f, ShaderGbufferBridge.defaultAlphaTestRef("shadow_cutout"), 0.0f, "shadow_cutout alphaTestRef");
        checkNear(0.1f, ShaderGbufferBridge.defaultAlphaTestRef("entity_smooth_cutout"), 0.0f, "entity_smooth_cutout");
        checkNear(0.1f, ShaderGbufferBridge.defaultAlphaTestRef("armor_cutout_no_cull"), 0.0f, "armor_cutout_no_cull");
        checkNear(0.1f, ShaderGbufferBridge.defaultAlphaTestRef("entity_alpha"), 0.0f, "entity_alpha");
        checkNear(0.1f, ShaderGbufferBridge.defaultAlphaTestRef("entity_decal"), 0.0f, "entity_decal");

        final int[] floatUploadCount = new int[1];
        final int[] throwOnIntLoc = new int[] { -1 };
        FakeExtendedGl gl = new FakeExtendedGl() {
            @Override
            public void uniform1i(int location, int value) {
                if (location == throwOnIntLoc[0]) {
                    throwOnIntLoc[0] = -1;
                    throw new RuntimeException("boom uniform1i renderStage");
                }
                super.uniform1i(location, value);
            }

            @Override
            public void uniform1f(int location, float value) {
                floatUploadCount[0]++;
                super.uniform1f(location, value);
            }
        };
        gl.setUniformLocation(101, "renderStage", 41);
        gl.setUniformLocation(101, "alphaTestRef", 42);
        gl.setUniformLocation(102, "renderStage", 43);
        gl.setUniformLocation(104, "renderStage", 44);
        gl.setUniformLocation(104, "alphaTestRef", 45);
        gl.setUniformLocation(104, "entityId", 46);
        gl.setUniformLocation(50, "renderStage", 51);
        gl.setUniformLocation(50, "alphaTestRef", 52);
        // Program 109 intentionally omits renderStage; vanilla program 11 must never be touched.
        gl.setUniformLocation(11, "renderStage", 99);

        // 4. Eager mode: dirty-checked upload, live override, reset on endStage/beginFrame/endFrame, shadow pass.
        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setDrawScopedSwap(false);
        bridge.setShadowFbo(30);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, 101);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_SKYTEXTURED, 102);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_CLOUDS, 109);
        bridge.setStageDrawBuffers(ShaderGbufferBridge.STAGE_GBUFFERS_CLOUDS,
                new int[] { ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 });
        bridge.setEnabled(true);

        checkEq(-1, bridge.getRenderStageOverride(), "initial override -1");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_NONE, bridge.getEffectiveRenderStage(), "initial effective NONE");
        expectIllegalArg(() -> bridge.setRenderStageOverride(-2), "override -2 rejected");
        expectIllegalArg(() -> bridge.setRenderStageOverride(24), "override 24 rejected");

        // beginFrame clears any pre-frame override.
        bridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_STARS);
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_STARS, bridge.getRenderStageOverride(), "pre-frame override stored");
        checkEq(0, gl.intUploadCount, "no GL upload before stage");
        bridge.beginFrame();
        checkEq(-1, bridge.getRenderStageOverride(), "beginFrame clears override");

        // Enter SKYBASIC -> uploads MC_RENDER_STAGE_SKY (1).
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        int lookupsAfterSky = gl.uniformLookupCount;
        checkEq(1, gl.intUploadCount, "SKYBASIC uploaded renderStage once");
        checkEq(41, gl.lastIntLoc, "SKYBASIC renderStage loc");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_SKY, gl.lastIntVal, "SKYBASIC default SKY");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_SKY, bridge.getEffectiveRenderStage(), "effective SKY");

        // Live overrides are dirty-checked with zero extra uniform lookups.
        bridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_STARS);
        checkEq(2, gl.intUploadCount, "override STARS uploaded");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_STARS, gl.lastIntVal, "STARS value 6");
        bridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_STARS);
        checkEq(2, gl.intUploadCount, "duplicate STARS skipped");
        bridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_VOID);
        checkEq(3, gl.intUploadCount, "override VOID uploaded");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_VOID, gl.lastIntVal, "VOID value 7");
        bridge.clearRenderStageOverride();
        checkEq(-1, bridge.getRenderStageOverride(), "clearRenderStageOverride resets to -1");
        checkEq(4, gl.intUploadCount, "clear restored SKY");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_SKY, gl.lastIntVal, "restored SKY value 1");
        bridge.clearRenderStageOverride();
        checkEq(4, gl.intUploadCount, "duplicate clear skipped");
        checkEq(lookupsAfterSky, gl.uniformLookupCount, "0 extra lookups during live overrides");

        // Exception during uniform1i does not poison cachedLastRenderStage.
        throwOnIntLoc[0] = 41;
        boolean threwRs = false;
        try {
            bridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_SUNSET);
        } catch (RuntimeException expected) {
            threwRs = true;
        }
        check(threwRs, "uniform1i exception propagated");
        bridge.clearRenderStageOverride(); // returns to SKY (1 == 1, no upload)
        checkEq(4, gl.intUploadCount, "clear after failed SUNSET saw cached SKY");
        bridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_SUNSET);
        checkEq(5, gl.intUploadCount, "retry SUNSET uploaded after failed write");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_SUNSET, gl.lastIntVal, "SUNSET value 2");

        // endStage resets override to -1; re-enter SKYBASIC uploads 1, then second re-enter skips redundant write.
        bridge.endStage();
        checkEq(-1, bridge.getRenderStageOverride(), "endStage resets override");
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        checkEq(6, gl.intUploadCount, "re-enter SKYBASIC after SUNSET uploads SKY");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_SKY, gl.lastIntVal, "SKY value 1 after reset");
        bridge.endStage();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        checkEq(6, gl.intUploadCount, "re-enter SKYBASIC with unchanged SKY skipped");
        bridge.endStage();

        // Pre-stage override from STAGE_NONE is preserved on beginStage (e.g. SUN for SKYTEXTURED).
        bridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_SUN);
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYTEXTURED);
        checkEq(7, gl.intUploadCount, "pre-stage SUN uploaded");
        checkEq(43, gl.lastIntLoc, "SKYTEXTURED loc 43");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_SUN, gl.lastIntVal, "SUN value 4");

        // Direct transition to a different stage resets stale override; rollback on drawBuffers error preserves it.
        gl.throwOnDrawBuffers = true;
        boolean threwDb = false;
        try {
            bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_CLOUDS);
        } catch (RuntimeException expected) {
            threwDb = true;
        } finally {
            gl.throwOnDrawBuffers = false;
        }
        check(threwDb, "drawBuffers exception propagated");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_SUN, bridge.getRenderStageOverride(),
                "rollback restored pre-transition override");
        bridge.endStage();

        // Shared fallback program (104 for TERRAIN and BLOCK): distinct renderStage uploaded on transition.
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_SOLID,
                gl.intUploads.get(Integer.valueOf(44)).intValue(), "TERRAIN -> TERRAIN_SOLID");
        checkNear(0.1f, gl.floatUploads.get(Integer.valueOf(45)).floatValue(), 0.0f, "TERRAIN default alphaTestRef 0.1");
        bridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_CUTOUT);
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_CUTOUT,
                gl.intUploads.get(Integer.valueOf(44)).intValue(), "TERRAIN override CUTOUT");
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_BLOCK);
        checkEq(-1, bridge.getRenderStageOverride(), "direct stage switch cleared override");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_BLOCK_ENTITIES,
                gl.intUploads.get(Integer.valueOf(44)).intValue(), "BLOCK fallback -> BLOCK_ENTITIES");
        bridge.endStage();

        // Program without renderStage (109) does not call uniform1i.
        int intsBeforeClouds = gl.intUploadCount;
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_CLOUDS);
        bridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_WORLD_BORDER);
        checkEq(intsBeforeClouds, gl.intUploadCount, "absent renderStage performs 0 uniform1i calls");
        bridge.endStage();

        // Unresolved stage (WATER has no program if cleared) never writes onto vanilla program 11.
        ShaderGbufferBridge noProgBridge = new ShaderGbufferBridge(gl);
        noProgBridge.setDrawScopedSwap(false);
        noProgBridge.setEnabled(true);
        gl.boundProgram = 11;
        gl.intUploads.remove(Integer.valueOf(99));
        checkEq(0, noProgBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_BASIC), "unresolved BASIC -> 0");
        noProgBridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_OUTLINE);
        check(!gl.intUploads.containsKey(Integer.valueOf(99)), "vanilla prog 11 never received renderStage");
        noProgBridge.endStage();
        checkEq(-1, noProgBridge.getRenderStageOverride(), "endStage cleared override on unresolved stage");

        // Shadow pass: root NONE (0), sub-stage SHADOW_CUTOUT (10), override (9), live alphaTestRef, endStage restores NONE.
        bridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_STARS);
        check(bridge.beginShadowPass(), "shadow pass entered");
        checkEq(-1, bridge.getRenderStageOverride(), "beginShadowPass clears override");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_NONE,
                gl.intUploads.get(Integer.valueOf(51)).intValue(), "shadow root -> NONE");
        bridge.beginStage(ShaderGbufferBridge.STAGE_SHADOW_CUTOUT);
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_CUTOUT,
                gl.intUploads.get(Integer.valueOf(51)).intValue(), "SHADOW_CUTOUT -> TERRAIN_CUTOUT");
        bridge.setAlphaTestRef(0.5f);
        checkNear(0.5f, gl.floatUploads.get(Integer.valueOf(52)).floatValue(), 0.0f, "shadow live alphaTestRef 0.5");
        bridge.setAlphaTestRef(0.1f);
        bridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_CUTOUT_MIPPED);
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_CUTOUT_MIPPED,
                gl.intUploads.get(Integer.valueOf(51)).intValue(), "shadow override CUTOUT_MIPPED");
        bridge.endStage();
        checkEq(-1, bridge.getRenderStageOverride(), "shadow sub-stage endStage clears override");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_NONE,
                gl.intUploads.get(Integer.valueOf(51)).intValue(), "shadow endStage restored NONE on root");
        bridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_ENTITIES);
        bridge.endShadowPass();
        checkEq(-1, bridge.getRenderStageOverride(), "endShadowPass clears override");

        // endFrame clears override; next beginFrame resets per-frame cache so SKY uploads again.
        bridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_DEBUG);
        bridge.endFrame();
        checkEq(-1, bridge.getRenderStageOverride(), "endFrame clears override");
        int intsBeforeFrame2 = gl.intUploadCount;
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        checkEq(intsBeforeFrame2 + 1, gl.intUploadCount, "fresh frame re-uploads SKY");
        bridge.endStage();
        bridge.invalidateUniformLocationCache();
        int intsBeforeRequery = gl.intUploadCount;
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        checkEq(intsBeforeRequery + 1, gl.intUploadCount, "invalidate cache re-uploads SKY");
        bridge.endStage();
        bridge.endFrame();

        // 5. Draw-scoped mode: deferred upload until onBeforeDraw, independent dirty bit, zero redundant writes.
        bridge.setDrawScopedSwap(true);
        gl.boundProgram = 11;
        gl.intUploads.clear();
        gl.floatUploads.clear();
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        bridge.interceptUseProgram(11);
        bridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_MOON);
        check(!gl.intUploads.containsKey(Integer.valueOf(41)), "draw-scoped defers renderStage while V bound");

        int lookupsBeforeDraw1 = gl.uniformLookupCount;
        bridge.onBeforeDraw();
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_MOON,
                gl.intUploads.get(Integer.valueOf(41)).intValue(), "draw 1 uploaded MOON");
        bridge.onAfterDraw();

        // Draw 2: unchanged -> 0 int uploads, 0 lookups.
        int lookupsAfterDraw1 = gl.uniformLookupCount;
        int intsAfterDraw1 = gl.intUploadCount;
        int floatsAfterDraw1 = floatUploadCount[0];
        bridge.onBeforeDraw();
        checkEq(lookupsAfterDraw1, gl.uniformLookupCount, "draw 2 zero lookups");
        checkEq(intsAfterDraw1, gl.intUploadCount, "draw 2 skipped unchanged renderStage");
        checkEq(floatsAfterDraw1, floatUploadCount[0], "draw 2 skipped unchanged alphaTestRef");
        bridge.onAfterDraw();
        check(lookupsAfterDraw1 >= lookupsBeforeDraw1, "lookups monotonic");

        // Draw 3: only renderStage changes -> alphaTestRef and mat4 untouched.
        int mat4BeforeDraw3 = gl.mat4UploadCount;
        bridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_STARS);
        bridge.onBeforeDraw();
        checkEq(intsAfterDraw1 + 1, gl.intUploadCount, "draw 3 uploaded STARS only");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_STARS,
                gl.intUploads.get(Integer.valueOf(41)).intValue(), "draw 3 STARS value");
        checkEq(floatsAfterDraw1, floatUploadCount[0], "draw 3 did not re-upload alphaTestRef");
        checkEq(mat4BeforeDraw3, gl.mat4UploadCount, "draw 3 did not re-upload mat4");
        bridge.onAfterDraw();

        // Draw 4: only setStageAlphaTestRef changes -> renderStage untouched, alphaTestRef uploaded.
        int intsAfterDraw3 = gl.intUploadCount;
        bridge.setStageAlphaTestRef(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, 0.5f);
        bridge.onBeforeDraw();
        checkEq(intsAfterDraw3, gl.intUploadCount, "draw 4 did not re-upload renderStage on alphaTestRef change");
        checkNear(0.5f, gl.floatUploads.get(Integer.valueOf(42)).floatValue(), 0.0f, "draw 4 uploaded stage alphaTestRef");
        bridge.onAfterDraw();
        bridge.setStageAlphaTestRef(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, Float.NaN);

        // Draw 5: toggle override away and back to STARS before draw -> 0 int uploads.
        bridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_VOID);
        bridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_STARS);
        bridge.onBeforeDraw();
        checkEq(intsAfterDraw3, gl.intUploadCount, "draw 5 skipped net-unchanged renderStage");
        bridge.onAfterDraw();

        bridge.endStage();
        checkEq(-1, bridge.getRenderStageOverride(), "draw-scoped endStage reset override");
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        bridge.interceptUseProgram(11);
        bridge.onBeforeDraw();
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_SKY,
                gl.intUploads.get(Integer.valueOf(41)).intValue(), "next stage uploaded SKY after reset");
        bridge.onAfterDraw();
        bridge.endStage();
        bridge.endFrame();

        // 6. MarrowBridge.onRenderStage trampoline routes through BridgeHook and handles detach/errors safely.
        MarrowBridge.GbufferListener prevListener = MarrowBridge.gbufferListener;
        boolean prevDrawSwapped = MarrowBridge.gbufferDrawSwapped;
        boolean prevIntercept = MarrowBridge.gbufferInterceptActive;
        long prevErrors = MarrowBridge.errorCount();
        try {
            MarrowBridge.setGbufferListener(null);
            MarrowBridge.onRenderStage(ShaderGbufferBridge.MC_RENDER_STAGE_SUN); // no-op without listener
            checkEq(-1, bridge.getRenderStageOverride(), "no-op without listener");

            MarrowBridge.setGbufferListener(new MarrowBridge.GbufferListener() {});
            bridge.beginFrame();
            // Pre-stage trampoline call while BridgeHook is attached.
            MarrowBridge.onRenderStage(ShaderGbufferBridge.MC_RENDER_STAGE_SUN);
            checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_SUN, bridge.getRenderStageOverride(),
                    "trampoline set pre-stage override");
            MarrowBridge.onRenderStage(-1);
            checkEq(-1, bridge.getRenderStageOverride(), "trampoline -1 cleared override");
            // In-stage trampoline call.
            bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
            bridge.interceptUseProgram(11);
            MarrowBridge.onRenderStage(ShaderGbufferBridge.MC_RENDER_STAGE_VOID);
            bridge.onBeforeDraw();
            checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_VOID,
                    gl.intUploads.get(Integer.valueOf(41)).intValue(), "trampoline uploaded VOID on draw");
            bridge.onAfterDraw();
            // Out-of-range value reports error instead of throwing.
            MarrowBridge.onRenderStage(99);
            check(MarrowBridge.errorCount() > prevErrors, "out-of-range trampoline reported error");
            checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_VOID, bridge.getRenderStageOverride(),
                    "out-of-range trampoline left override intact");
            // Ignored while listener detach is pending.
            MarrowBridge.setGbufferDrawSwapped(true);
            MarrowBridge.setGbufferListener(null);
            check(MarrowBridge.isGbufferDrawDetachPending(), "detach pending");
            MarrowBridge.onRenderStage(ShaderGbufferBridge.MC_RENDER_STAGE_STARS);
            checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_VOID, bridge.getRenderStageOverride(),
                    "trampoline ignored while detach pending");
            MarrowBridge.setGbufferDrawSwapped(false);
            bridge.endStage();
            bridge.endFrame();
        } finally {
            MarrowBridge.setGbufferDrawSwapped(false);
            MarrowBridge.setGbufferRenderLevelState(null, false, false);
            MarrowBridge.gbufferInterceptActive = prevIntercept;
            MarrowBridge.setGbufferListener(prevListener);
            MarrowBridge.setGbufferDrawSwapped(prevDrawSwapped);
            MarrowBridge.resetErrorsForTest();
        }
    }

    private static void testPendingRenderLevelReplacementTempOwnerAndRollbackRegressions() {
        boolean prevDrawSwapped = MarrowBridge.gbufferDrawSwapped;
        boolean prevFboLock = MarrowBridge.gbufferFboLockActive;
        boolean prevRlPending = MarrowBridge.isGbufferRenderLevelPending();
        boolean prevIntercept = MarrowBridge.gbufferInterceptActive;
        MarrowBridge.GbufferListener prevListener = MarrowBridge.gbufferListener;
        MarrowBridge.GbufferListener prevDrawListener = MarrowBridge.gbufferDrawListener;
        try {
            MarrowBridge.setGbufferDrawSwapped(false);
            MarrowBridge.setGbufferRenderLevelState(null, false, false);
            MarrowBridge.gbufferInterceptActive = false;
            MarrowBridge.setGbufferDrawListener(null);
            MarrowBridge.setGbufferListener(null);

            // 1. Pending render-level lock retains draw hook A through activation, rollback, end, or abort
            //    without cancelling a queued replacement listener B.
            FakeGl gl1 = new FakeGl();
            gl1.boundFbo = 1;
            gl1.boundReadFbo = 2;
            gl1.boundProgram = 11;
            ShaderGbufferBridge bridgeA = new ShaderGbufferBridge(gl1);
            bridgeA.configureFramebuffers(10, 0, 20, 1024);
            bridgeA.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
            MarrowBridge.GbufferListener adapter = new MarrowBridge.GbufferListener() {};
            final int[] bEndCount = new int[1];
            MarrowBridge.GbufferListener drawB = new MarrowBridge.GbufferListener() {
                @Override
                public void onRenderLevelEnd() {
                    bEndCount[0]++;
                }
            };
            MarrowBridge.setGbufferListener(adapter);
            bridgeA.setEnabled(true);
            MarrowBridge.GbufferListener hookA = MarrowBridge.gbufferDrawListener;
            check(hookA != null, "1a hookA attached");

            MarrowBridge.onRenderLevelBegin();
            check(!MarrowBridge.gbufferFboLockActive, "1a pending lock does not activate FBO redirection yet");
            check(MarrowBridge.isGbufferRenderLevelPending(), "1a pending render-level flag armed");
            check(!bridgeA.isRenderLevelFboLocked(), "1a bridgeA lock still deferred");
            checkEq(1, MarrowBridge.onGlBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 1),
                    "1a no FBO redirection while pending");

            MarrowBridge.setGbufferDrawListener(drawB);
            check(MarrowBridge.gbufferDrawListener == hookA, "1a hookA retained while pending lock armed");
            check(MarrowBridge.isGbufferDrawDetachPending(), "1a drawB queued behind hookA");

            bridgeA.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            check(bridgeA.isRenderLevelFboLocked(), "1a bridgeA lock activated on first stage");
            check(MarrowBridge.gbufferFboLockActive, "1a active FBO lock set");
            check(!MarrowBridge.isGbufferRenderLevelPending(), "1a pending flag cleared on activation");
            check(MarrowBridge.gbufferDrawListener == hookA, "1a hookA stayed pinned across activation");
            check(MarrowBridge.isGbufferDrawDetachPending(),
                    "1a automatic reattachment did not cancel queued drawB");
            checkEq(10, gl1.boundFbo, "1a stage bound G-buffer draw FBO 10");
            checkEq(10, gl1.boundReadFbo, "1a stage bound G-buffer read FBO 10");

            bridgeA.endStage();
            checkEq(10, gl1.boundFbo, "1a endStage kept G-buffer 10 bound until renderLevelEnd");
            check(MarrowBridge.gbufferDrawListener == hookA, "1a hookA still pinned after endStage");
            check(MarrowBridge.isGbufferDrawDetachPending(), "1a drawB still queued after endStage");

            MarrowBridge.onRenderLevelEnd();
            checkEq(1, gl1.boundFbo, "1a onRenderLevelEnd restored draw FBO 1");
            checkEq(2, gl1.boundReadFbo, "1a onRenderLevelEnd restored read FBO 2");
            checkEq(0, bEndCount[0], "1a drawB did not receive hookA onRenderLevelEnd");
            check(!bridgeA.isRenderLevelFboLocked(), "1a bridgeA lock released");
            check(!MarrowBridge.gbufferFboLockActive, "1a active FBO lock cleared");
            check(!MarrowBridge.isGbufferRenderLevelPending(), "1a pending flag cleared");
            check(MarrowBridge.gbufferDrawListener == drawB, "1a drawB installed after hookA restored 1/2");
            check(!MarrowBridge.isGbufferDrawDetachPending(), "1a detach pending cleared");
            MarrowBridge.onRenderLevelEnd();
            checkEq(1, bEndCount[0], "1a subsequent onRenderLevelEnd reaches drawB");

            // 1b. Pending lock ending before any stage still retains hookA and hands off to drawB on end.
            bridgeA.setEnabled(false);
            bridgeA.setEnabled(true);
            check(MarrowBridge.gbufferDrawListener == hookA, "1b hookA re-attached");
            MarrowBridge.onRenderLevelBegin();
            MarrowBridge.setGbufferDrawListener(drawB);
            check(MarrowBridge.gbufferDrawListener == hookA, "1b hookA retained before empty end");
            MarrowBridge.onRenderLevelEnd();
            checkEq(1, bEndCount[0], "1b drawB did not receive empty renderLevelEnd");
            check(MarrowBridge.gbufferDrawListener == drawB, "1b drawB installed after empty renderLevelEnd");
            check(!MarrowBridge.isGbufferRenderLevelPending(), "1b pending flag cleared");
            checkEq(1, gl1.boundFbo, "1b draw FBO 1 intact");
            checkEq(2, gl1.boundReadFbo, "1b read FBO 2 intact");

            // 1c. Failed first stage rolls back to pending without releasing hookA or cancelling drawB.
            bridgeA.setEnabled(false);
            bridgeA.setStageDrawBuffers(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN,
                    new int[] { ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 });
            bridgeA.setEnabled(true);
            MarrowBridge.onRenderLevelBegin();
            MarrowBridge.setGbufferDrawListener(drawB);
            gl1.throwOnDrawBuffers = true;
            boolean threw1c = false;
            try {
                bridgeA.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            } catch (RuntimeException expected) {
                threw1c = true;
            } finally {
                gl1.throwOnDrawBuffers = false;
            }
            check(threw1c, "1c drawBuffers threw");
            checkEq(1, gl1.boundFbo, "1c rollback restored draw FBO 1");
            checkEq(2, gl1.boundReadFbo, "1c rollback restored read FBO 2");
            check(!MarrowBridge.gbufferFboLockActive, "1c active lock cleared on rollback");
            check(MarrowBridge.isGbufferRenderLevelPending(), "1c pending lock re-armed on rollback");
            check(MarrowBridge.gbufferDrawListener == hookA, "1c hookA retained across rollback");
            check(MarrowBridge.isGbufferDrawDetachPending(), "1c drawB still queued across rollback");
            bridgeA.setEnabled(true);
            check(MarrowBridge.isGbufferDrawDetachPending(), "1c explicit setEnabled(true) did not cancel drawB");
            MarrowBridge.onRenderLevelEnd();
            check(MarrowBridge.gbufferDrawListener == drawB, "1c drawB installed after rollback end");
            check(!MarrowBridge.isGbufferRenderLevelPending(), "1c pending flag cleared");

            // 1d. Aborting pending lock via setEnabled(false) hands off cleanly to drawB.
            bridgeA.setEnabled(false);
            bridgeA.setEnabled(true);
            MarrowBridge.onRenderLevelBegin();
            MarrowBridge.setGbufferDrawListener(drawB);
            bridgeA.setEnabled(false);
            check(MarrowBridge.gbufferDrawListener == drawB, "1d setEnabled(false) abort installed drawB");
            check(!MarrowBridge.isGbufferRenderLevelPending(), "1d pending flag cleared on abort");
            check(!MarrowBridge.isGbufferDrawDetachPending(), "1d detach pending cleared on abort");

            MarrowBridge.setGbufferDrawListener(null);
            MarrowBridge.setGbufferListener(null);

            // 2. Temporary main-listener promotion never adopts a replacement main as owner.
            final int[] mainCounts = new int[4]; // aBefore, aAfter, cBefore, cAfter
            final MarrowBridge.GbufferListener mainA = new MarrowBridge.GbufferListener() {
                @Override
                public void onBeforeDraw() {
                    mainCounts[0]++;
                    MarrowBridge.setGbufferDrawSwapped(true);
                }

                @Override
                public void onAfterDraw() {
                    mainCounts[1]++;
                }
            };
            final MarrowBridge.GbufferListener mainC = new MarrowBridge.GbufferListener() {
                @Override
                public void onBeforeDraw() {
                    mainCounts[2]++;
                }

                @Override
                public void onAfterDraw() {
                    mainCounts[3]++;
                }
            };
            MarrowBridge.setGbufferListener(mainA);
            MarrowBridge.gbufferInterceptActive = true;
            MarrowBridge.onBeforeDraw();
            checkEq(1, mainCounts[0], "2a mainA entered draw");
            MarrowBridge.setGbufferListener(mainC);
            check(MarrowBridge.gbufferDrawListener == mainA, "2a mainA temporarily promoted");
            check(MarrowBridge.isGbufferDrawDetachPending(), "2a detach pending after main swap");

            runAndJoin(new Runnable() {
                @Override
                public void run() {
                    MarrowBridge.setGbufferListener(null);
                    MarrowBridge.setGbufferListener(mainC);
                }
            }, "temp-promotion-reattach");

            check(MarrowBridge.isGbufferDrawDetachPending(), "2a null+reattach mainC did not cancel mainA detach");
            check(MarrowBridge.gbufferDrawListener == mainA, "2a mainA remains pinned until onAfterDraw");

            MarrowBridge.onAfterDraw();
            checkEq(1, mainCounts[1], "2a mainA cleaned up once");
            checkEq(0, mainCounts[3], "2a mainC did not receive mainA onAfterDraw");
            check(MarrowBridge.gbufferDrawListener == null, "2a temporary draw slot cleared");
            check(!MarrowBridge.isGbufferDrawDetachPending(), "2a detach pending cleared");

            MarrowBridge.gbufferInterceptActive = true;
            MarrowBridge.onBeforeDraw();
            checkEq(1, mainCounts[0], "2a mainA did not receive subsequent draw");
            checkEq(1, mainCounts[2], "2a mainC handled subsequent draw");

            // 2b. Re-attaching the same mainA after null clear still drops mainA from temporary draw slot.
            MarrowBridge.setGbufferListener(mainA);
            MarrowBridge.gbufferInterceptActive = true;
            MarrowBridge.onBeforeDraw();
            MarrowBridge.setGbufferListener(null);
            MarrowBridge.setGbufferListener(mainA);
            check(MarrowBridge.isGbufferDrawDetachPending(), "2b temporary slot still detaches on same mainA");
            MarrowBridge.onAfterDraw();
            check(MarrowBridge.gbufferDrawListener == null, "2b temporary slot cleared after same mainA cleanup");
            check(!MarrowBridge.isGbufferDrawDetachPending(), "2b detach pending cleared");

            // 2c. Genuine draw hook owned by mainC still cancels detach on null+reattach of mainC.
            MarrowBridge.GbufferListener genuineHook = new MarrowBridge.GbufferListener() {};
            MarrowBridge.setGbufferListener(mainC);
            MarrowBridge.setGbufferDrawListener(genuineHook);
            MarrowBridge.setGbufferDrawSwapped(true);
            MarrowBridge.setGbufferListener(null);
            check(MarrowBridge.isGbufferDrawDetachPending(), "2c genuine hook detach pending");
            MarrowBridge.setGbufferListener(mainC);
            check(!MarrowBridge.isGbufferDrawDetachPending(), "2c genuine hook detach cancelled on mainC reattach");
            MarrowBridge.onAfterDraw();
            check(MarrowBridge.gbufferDrawListener == genuineHook, "2c genuine hook remained installed");

            // 2d. Explicitly detached genuine draw hook is NOT re-armed by later null+reattach of mainC.
            MarrowBridge.setGbufferDrawSwapped(true);
            MarrowBridge.detachGbufferDrawListener(genuineHook);
            MarrowBridge.setGbufferListener(null);
            MarrowBridge.setGbufferListener(mainC);
            check(MarrowBridge.isGbufferDrawDetachPending(), "2d explicitly detached hook stays pending");
            MarrowBridge.onAfterDraw();
            check(MarrowBridge.gbufferDrawListener == null, "2d explicitly detached hook cleared");
            MarrowBridge.gbufferInterceptActive = false;
            MarrowBridge.setGbufferListener(null);

            // 3. Partial bindFramebufferInternal failure after GL binds still rolls back saved draw/read FBOs.
            FakeGl gl3 = new FakeGl();
            gl3.boundFbo = 1;
            gl3.boundReadFbo = 2;
            gl3.boundProgram = 11;
            final ShaderGbufferBridge bridge3 = new ShaderGbufferBridge(gl3);
            bridge3.configureFramebuffers(10, 0, 20, 1024);
            bridge3.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
            bridge3.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, 113);
            bridge3.setStageFbo(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, 15);
            final int[] syncThrowFbo = new int[] { -1 };
            bridge3.setManagedGlStateSync(new ManagedGlStateSync() {
                @Override
                public void bindFramebuffer(int target, int framebuffer) {
                    if (framebuffer == syncThrowFbo[0]) {
                        syncThrowFbo[0] = -1;
                        throw new RuntimeException("boom sync bindFramebuffer " + framebuffer);
                    }
                }

                @Override
                public void useProgram(int program) {
                }

                @Override
                public void clearCachedProgramIfNeeded(int previousProgram, int newProgram) {
                }
            });
            bridge3.setEnabled(true);

            // Site 1: standalone beginRenderLevel + first beginStage.
            bridge3.beginRenderLevel();
            syncThrowFbo[0] = 10;
            boolean threw3a = false;
            try {
                bridge3.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            } catch (RuntimeException expected) {
                threw3a = true;
            }
            check(threw3a, "3a sync bindFramebuffer exception propagated");
            checkEq(1, gl3.boundFbo, "3a partial standalone bind rolled back draw FBO 1");
            checkEq(2, gl3.boundReadFbo, "3a partial standalone bind rolled back read FBO 2");
            check(!bridge3.isRenderLevelFboLocked(), "3a renderLevel lock remained inactive");
            checkEq(ShaderGbufferBridge.STAGE_NONE, bridge3.getCurrentStage(), "3a stage rolled back to NONE");
            bridge3.endRenderLevel();
            checkEq(1, gl3.boundFbo, "3a endRenderLevel kept draw FBO 1");
            checkEq(2, gl3.boundReadFbo, "3a endRenderLevel kept read FBO 2");

            // Site 2: second stage FBO bind inside draw-scoped beginFrame.
            bridge3.setDrawScopedSwap(true);
            bridge3.beginFrame();
            checkEq(1, gl3.boundFbo, "3b draw-scoped beginFrame restored draw FBO 1");
            checkEq(2, gl3.boundReadFbo, "3b draw-scoped beginFrame restored read FBO 2");
            syncThrowFbo[0] = 15;
            boolean threw3b = false;
            try {
                bridge3.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
            } catch (RuntimeException expected) {
                threw3b = true;
            }
            check(threw3b, "3b sync stage FBO bind exception propagated");
            checkEq(1, gl3.boundFbo, "3b partial stage FBO bind rolled back draw FBO 1");
            checkEq(2, gl3.boundReadFbo, "3b partial stage FBO bind rolled back read FBO 2");
            bridge3.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
            checkEq(15, gl3.boundFbo, "3b retry bound stage FBO 15");
            bridge3.endStage();
            checkEq(1, gl3.boundFbo, "3b endStage restored draw FBO 1");
            checkEq(2, gl3.boundReadFbo, "3b endStage restored read FBO 2");
            bridge3.endFrame();

            // 4. Failed stage transition sharing the same bound GL program reapplies previous renderStage.
            final RuntimeException[] nextDrawBufErr = new RuntimeException[1];
            final Throwable[] nextUniformRestoreErr = new Throwable[1];
            final int[] uniformErrValue = new int[] { -1 };
            FakeExtendedGl gl4 = new FakeExtendedGl() {
                @Override
                public void drawBuffers(int[] buffers) {
                    if (nextDrawBufErr[0] != null) {
                        RuntimeException err = nextDrawBufErr[0];
                        nextDrawBufErr[0] = null;
                        throw err;
                    }
                    super.drawBuffers(buffers);
                }

                @Override
                public void uniform1i(int location, int value) {
                    if (location == 44 && value == uniformErrValue[0] && nextUniformRestoreErr[0] != null) {
                        Throwable err = nextUniformRestoreErr[0];
                        nextUniformRestoreErr[0] = null;
                        uniformErrValue[0] = -1;
                        if (err instanceof Error) {
                            throw (Error) err;
                        }
                        throw (RuntimeException) err;
                    }
                    super.uniform1i(location, value);
                }
            };
            gl4.setUniformLocation(104, "renderStage", 44);
            ShaderGbufferBridge bridge4 = new ShaderGbufferBridge(gl4);
            bridge4.setDrawScopedSwap(false);
            bridge4.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
            bridge4.setStageDrawBuffers(ShaderGbufferBridge.STAGE_GBUFFERS_BLOCK,
                    new int[] { ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 });
            bridge4.setEnabled(true);
            bridge4.beginFrame();

            // 4a. Override 10 restored to GL and slot cache when BLOCK (fallback 104) throws on drawBuffers.
            bridge4.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            bridge4.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_CUTOUT);
            checkEq(10, gl4.intUploads.get(Integer.valueOf(44)).intValue(), "4a TERRAIN override 10 uploaded");
            nextDrawBufErr[0] = new RuntimeException("boom block drawBuffers");
            boolean threw4a = false;
            try {
                bridge4.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_BLOCK);
            } catch (RuntimeException expected) {
                threw4a = true;
            }
            check(threw4a, "4a drawBuffers exception propagated");
            checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, bridge4.getCurrentStage(), "4a stage stayed TERRAIN");
            checkEq(10, bridge4.getRenderStageOverride(), "4a override stayed 10");
            checkEq(10, gl4.intUploads.get(Integer.valueOf(44)).intValue(),
                    "4a GL uniform restored to 10 before next program bind");
            int uploadsAfter4a = gl4.intUploadCount;
            bridge4.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_CUTOUT);
            checkEq(uploadsAfter4a, gl4.intUploadCount, "4a redundant override 10 skipped");
            bridge4.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_BLOCK);
            checkEq(12, gl4.intUploads.get(Integer.valueOf(44)).intValue(), "4a retry BLOCK uploaded 12");
            bridge4.endStage();

            // 4b. Distinct restoration failure attached as suppressed; primary exception preserved.
            bridge4.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            bridge4.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_CUTOUT);
            RuntimeException primary4b = new RuntimeException("4b primary");
            RuntimeException restore4b = new RuntimeException("4b restore");
            nextDrawBufErr[0] = primary4b;
            nextUniformRestoreErr[0] = restore4b;
            uniformErrValue[0] = 10;
            Throwable caught4b = null;
            try {
                bridge4.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_BLOCK);
            } catch (Throwable t) {
                caught4b = t;
            }
            check(caught4b == primary4b, "4b primary exception preserved");
            checkEq(1, caught4b.getSuppressed().length, "4b suppressed count 1");
            check(caught4b.getSuppressed()[0] == restore4b, "4b restore failure suppressed");
            bridge4.clearRenderStageOverride();
            checkEq(8, gl4.intUploads.get(Integer.valueOf(44)).intValue(), "4b cache stayed unpoisoned (8 uploaded)");
            bridge4.endStage();

            // 4c. Identical restoration exception instance is not self-suppressed.
            bridge4.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            bridge4.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_CUTOUT);
            RuntimeException same4c = new RuntimeException("4c same");
            nextDrawBufErr[0] = same4c;
            nextUniformRestoreErr[0] = same4c;
            uniformErrValue[0] = 10;
            Throwable caught4c = null;
            try {
                bridge4.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_BLOCK);
            } catch (Throwable t) {
                caught4c = t;
            }
            check(caught4c == same4c, "4c same primary exception preserved");
            checkEq(0, caught4c.getSuppressed().length, "4c identical exception not self-suppressed");
            bridge4.endStage();

            // 4d. VirtualMachineError from renderStage restoration is rethrown immediately.
            bridge4.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            bridge4.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_CUTOUT);
            VirtualMachineError vme4d = new VirtualMachineError("4d vme") {
                private static final long serialVersionUID = 1L;
            };
            nextDrawBufErr[0] = new RuntimeException("4d primary");
            nextUniformRestoreErr[0] = vme4d;
            uniformErrValue[0] = 10;
            Throwable caught4d = null;
            try {
                bridge4.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_BLOCK);
            } catch (Throwable t) {
                caught4d = t;
            }
            check(caught4d == vme4d, "4d VirtualMachineError rethrown");
            bridge4.endStage();
            bridge4.endFrame();

            // 4e. Shared-program rollback restores layerRenderStage (cutout_mipped 9).
            bridge4.beginFrame();
            bridge4.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN,
                    ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_CUTOUT_MIPPED);
            checkEq(9, gl4.intUploads.get(Integer.valueOf(44)).intValue(), "4e layer 9 uploaded");
            nextDrawBufErr[0] = new RuntimeException("4e block fail");
            boolean threw4e = false;
            try {
                bridge4.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_BLOCK,
                        ShaderGbufferBridge.MC_RENDER_STAGE_BLOCK_ENTITIES);
            } catch (RuntimeException expected) {
                threw4e = true;
            }
            check(threw4e, "4e drawBuffers exception propagated");
            checkEq(9, bridge4.getLayerRenderStage(), "4e layerRenderStage restored to 9");
            checkEq(9, gl4.intUploads.get(Integer.valueOf(44)).intValue(), "4e GL uniform restored to 9");
            bridge4.endStage();
            bridge4.endFrame();

            // 5. Bridge-side renderStageForRenderType, beginStage(stage, layerRenderStage),
            //    setLayerRenderStage, override precedence, exit clears, and onRenderType.
            checkEq(9, ShaderGbufferBridge.renderStageForRenderType(
                    "cutout_mipped", ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "5 cutout_mipped -> 9");
            checkEq(9, ShaderGbufferBridge.renderStageForRenderType(
                    "  minecraft:shaders/core/rendertype_cutout_mipped  ",
                    ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "5 full path cutout_mipped -> 9");
            checkEq(9, ShaderGbufferBridge.renderStageForRenderType(
                    "gbuffers_terrain_cutout_mip", ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN),
                    "5 gbuffers_terrain_cutout_mip -> 9");
            checkEq(10, ShaderGbufferBridge.renderStageForRenderType(
                    "cutout", ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "5 cutout -> 10");
            checkEq(10, ShaderGbufferBridge.renderStageForRenderType(
                    "RenderType[cutout:composite(foo)]", ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN),
                    "5 RenderType cutout -> 10");
            checkEq(10, ShaderGbufferBridge.renderStageForRenderType(
                    "cutout_terrain", ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "5 cutout_terrain -> 10");
            checkEq(10, ShaderGbufferBridge.renderStageForRenderType(
                    "shadow_cutout", ShaderGbufferBridge.STAGE_SHADOW_CUTOUT), "5 shadow_cutout -> 10");
            checkEq(18, ShaderGbufferBridge.renderStageForRenderType(
                    "tripwire", ShaderGbufferBridge.STAGE_GBUFFERS_WATER), "5 tripwire -> 18");
            checkEq(18, ShaderGbufferBridge.renderStageForRenderType(
                    "minecraft:pipeline/tripwire_terrain", ShaderGbufferBridge.STAGE_GBUFFERS_WATER),
                    "5 tripwire_terrain -> 18");
            checkEq(8, ShaderGbufferBridge.renderStageForRenderType(
                    "solid", ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "5 solid -> 8");
            checkEq(8, ShaderGbufferBridge.renderStageForRenderType(
                    "OPAQUE", ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "5 OPAQUE -> 8");
            checkEq(17, ShaderGbufferBridge.renderStageForRenderType(
                    "translucent", ShaderGbufferBridge.STAGE_GBUFFERS_WATER), "5 translucent -> 17");
            checkEq(13, ShaderGbufferBridge.renderStageForRenderType(
                    "crumbling", ShaderGbufferBridge.STAGE_GBUFFERS_DAMAGEDBLOCK), "5 crumbling -> 13");
            checkEq(6, ShaderGbufferBridge.renderStageForRenderType(
                    "stars", ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC), "5 stars -> 6");
            checkEq(2, ShaderGbufferBridge.renderStageForRenderType(
                    "sunrise_sunset", ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC), "5 sunrise_sunset -> 2");
            checkEq(7, ShaderGbufferBridge.renderStageForRenderType(
                    "dark_sky", ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC), "5 dark_sky -> 7");
            checkEq(4, ShaderGbufferBridge.renderStageForRenderType(
                    "sun", ShaderGbufferBridge.STAGE_GBUFFERS_SKYTEXTURED), "5 sun -> 4");
            checkEq(5, ShaderGbufferBridge.renderStageForRenderType(
                    "moon", ShaderGbufferBridge.STAGE_GBUFFERS_SKYTEXTURED), "5 moon -> 5");
            checkEq(22, ShaderGbufferBridge.renderStageForRenderType(
                    "world_border", ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED), "5 world_border -> 22");
            checkEq(14, ShaderGbufferBridge.renderStageForRenderType(
                    "outline", ShaderGbufferBridge.STAGE_GBUFFERS_BASIC), "5 outline -> 14");
            checkEq(15, ShaderGbufferBridge.renderStageForRenderType(
                    "debug_filled_box", ShaderGbufferBridge.STAGE_GBUFFERS_BASIC), "5 debug_filled_box -> 15");
            checkEq(16, ShaderGbufferBridge.renderStageForRenderType(
                    "hand", ShaderGbufferBridge.STAGE_GBUFFERS_HAND), "5 hand -> 16");
            checkEq(23, ShaderGbufferBridge.renderStageForRenderType(
                    "hand_water", ShaderGbufferBridge.STAGE_GBUFFERS_HAND_WATER), "5 hand_water -> 23");
            checkEq(11, ShaderGbufferBridge.renderStageForRenderType(
                    "entity_cutout", ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES),
                    "5 entity_cutout uses entity fallback 11");
            checkEq(12, ShaderGbufferBridge.renderStageForRenderType(
                    "unknown_layer", ShaderGbufferBridge.STAGE_GBUFFERS_BLOCK), "5 unknown uses fallback 12");
            checkEq(8, ShaderGbufferBridge.renderStageForRenderType(
                    null, ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "5 null uses fallback 8");
            checkEq(0, ShaderGbufferBridge.renderStageForRenderType(
                    "   ", ShaderGbufferBridge.STAGE_NONE), "5 blank + NONE -> 0");

            FakeExtendedGl gl5 = new FakeExtendedGl();
            gl5.setUniformLocation(104, "renderStage", 44);
            gl5.setUniformLocation(113, "renderStage", 47);
            final ShaderGbufferBridge bridge5 = new ShaderGbufferBridge(gl5);
            bridge5.setDrawScopedSwap(false);
            bridge5.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
            bridge5.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, 113);
            bridge5.setEnabled(true);

            expectIllegalArg(() -> bridge5.setLayerRenderStage(-2), "5 layer -2 rejected");
            expectIllegalArg(() -> bridge5.setLayerRenderStage(24), "5 layer 24 rejected");
            expectIllegalArg(() -> bridge5.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, -2),
                    "5 beginStage layer -2 rejected");
            expectIllegalArg(() -> bridge5.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 24),
                    "5 beginStage layer 24 rejected");

            // beginFrame clears pre-frame layerRenderStage.
            bridge5.setLayerRenderStage(9);
            checkEq(9, bridge5.getLayerRenderStage(), "5 pre-frame layer stored");
            bridge5.beginFrame();
            checkEq(-1, bridge5.getLayerRenderStage(), "5 beginFrame cleared layerRenderStage");

            // beginRenderType carries cutout_mipped=9, cutout=10, tripwire=18.
            bridge5.beginRenderType("cutout_mipped");
            checkEq(9, bridge5.getLayerRenderStage(), "5 beginRenderType cutout_mipped layer 9");
            checkEq(9, bridge5.getEffectiveRenderStage(), "5 beginRenderType cutout_mipped effective 9");
            checkEq(9, gl5.intUploads.get(Integer.valueOf(44)).intValue(), "5 uploaded 9");
            bridge5.endStage();
            checkEq(-1, bridge5.getLayerRenderStage(), "5 endStage cleared layerRenderStage");

            bridge5.beginRenderType("cutout");
            checkEq(10, gl5.intUploads.get(Integer.valueOf(44)).intValue(), "5 beginRenderType cutout uploaded 10");
            bridge5.beginRenderType("tripwire");
            checkEq(18, gl5.intUploads.get(Integer.valueOf(47)).intValue(), "5 beginRenderType tripwire uploaded 18");
            bridge5.endStage();

            // 1-arg beginStage after 2-arg beginStage resets stale layerRenderStage to default.
            bridge5.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 9);
            checkEq(9, gl5.intUploads.get(Integer.valueOf(44)).intValue(), "5 2-arg uploaded 9");
            bridge5.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            checkEq(-1, bridge5.getLayerRenderStage(), "5 1-arg cleared prior layerRenderStage");
            checkEq(8, gl5.intUploads.get(Integer.valueOf(44)).intValue(), "5 1-arg uploaded default 8");
            bridge5.endStage();

            // Explicit setRenderStageOverride takes precedence over layerRenderStage; clearing reverts to layer.
            bridge5.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_DESTROY);
            bridge5.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN,
                    ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_CUTOUT_MIPPED);
            checkEq(13, bridge5.getEffectiveRenderStage(), "5 pre-stage override beats layer");
            checkEq(13, gl5.intUploads.get(Integer.valueOf(44)).intValue(), "5 uploaded override 13");
            bridge5.setLayerRenderStage(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_CUTOUT);
            checkEq(13, bridge5.getEffectiveRenderStage(), "5 override still beats updated layer");
            bridge5.clearRenderStageOverride();
            checkEq(10, bridge5.getEffectiveRenderStage(), "5 clearing override reveals layer 10");
            checkEq(10, gl5.intUploads.get(Integer.valueOf(44)).intValue(), "5 uploaded revealed layer 10");

            // endFrame clears layerRenderStage (both in-frame and outside-frame).
            bridge5.endFrame();
            checkEq(-1, bridge5.getLayerRenderStage(), "5 endFrame cleared layerRenderStage");
            bridge5.setLayerRenderStage(18);
            bridge5.endFrame();
            checkEq(-1, bridge5.getLayerRenderStage(), "5 out-of-frame endFrame cleared layerRenderStage");

            // MarrowBridge.onRenderType routes through BridgeHook, ignores unknown names and pending detach.
            MarrowBridge.setGbufferListener(adapter);
            bridge5.beginFrame();
            MarrowBridge.onRenderType("cutout_mipped", true);
            checkEq(9, bridge5.getLayerRenderStage(), "5 onRenderType set pre-stage layer 9");
            bridge5.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            checkEq(9, gl5.intUploads.get(Integer.valueOf(44)).intValue(), "5 pre-stage onRenderType uploaded 9");
            MarrowBridge.onRenderType("gui", true);
            checkEq(9, bridge5.getLayerRenderStage(), "5 onRenderType ignored unknown/gui");
            MarrowBridge.onRenderType("cutout_mipped", false);
            checkEq(-1, bridge5.getLayerRenderStage(), "5 onRenderType exit cleared layer");
            checkEq(8, gl5.intUploads.get(Integer.valueOf(44)).intValue(), "5 onRenderType exit restored default 8");
            MarrowBridge.setGbufferDrawSwapped(true);
            MarrowBridge.setGbufferListener(null);
            MarrowBridge.onRenderType("cutout", true);
            checkEq(-1, bridge5.getLayerRenderStage(), "5 onRenderType ignored while detach pending");
            MarrowBridge.setGbufferDrawSwapped(false);
            bridge5.endStage();
            bridge5.endFrame();
            bridge5.setEnabled(false);
        } finally {
            MarrowBridge.gbufferDrawSwapped = false;
            MarrowBridge.setGbufferRenderLevelState(null, false, false);
            MarrowBridge.gbufferInterceptActive = false;
            MarrowBridge.setGbufferDrawListener(null);
            MarrowBridge.setGbufferListener(null);
            MarrowBridge.setGbufferListener(prevListener);
            MarrowBridge.setGbufferDrawListener(prevDrawListener);
            MarrowBridge.gbufferDrawSwapped = prevDrawSwapped;
            MarrowBridge.setGbufferRenderLevelState(null, prevRlPending, prevFboLock);
            MarrowBridge.gbufferInterceptActive = prevIntercept;
            MarrowBridge.resetErrorsForTest();
        }
    }

    private static void testFullyResolvedStageTableSkipsParentFallbackAndBindings() {
        int terrain = ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN;
        int block = ShaderGbufferBridge.STAGE_GBUFFERS_BLOCK;
        int texLit = ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED_LIT;
        int entities = ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES;
        int water = ShaderGbufferBridge.STAGE_GBUFFERS_WATER;
        int shadow = ShaderGbufferBridge.STAGE_SHADOW;
        int shadowEntities = ShaderGbufferBridge.STAGE_SHADOW_ENTITIES;

        FakeGl gl = new FakeGl();
        gl.boundFbo = 7;
        gl.boundReadFbo = 19;
        gl.boundProgram = 3;
        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        check(!bridge.isStageProgramsFullyResolved(), "fullyResolved defaults to false");

        bridge.configureFramebuffers(10, 11, 20, ShaderGbufferBridge.DEFAULT_SHADOW_RESOLUTION);
        bridge.setStageFbo(terrain, 15);
        bridge.setStageFbo(texLit, 16);
        bridge.setStageFbo(block, 17);
        bridge.setStageFbo(water, 18);

        int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
        progs[terrain] = 104;
        progs[texLit] = 106;
        progs[shadow] = 50;
        // block, entities, water, shadowEntities intentionally 0 (e.g. failed inherited variant).
        bridge.setStagePrograms(progs, true);
        bridge.setEnabled(true);
        check(bridge.isStageProgramsFullyResolved(), "setStagePrograms(progs, true) sets fullyResolved");

        // Negative program entry is rejected without mutating fullyResolved.
        int[] bad = progs.clone();
        bad[block] = -1;
        boolean threwBad = false;
        try {
            bridge.setStagePrograms(bad, false);
        } catch (IllegalArgumentException expected) {
            threwBad = true;
        }
        check(threwBad, "negative stage program rejected");
        check(bridge.isStageProgramsFullyResolved(), "rejected setStagePrograms preserves fullyResolved");

        // Direct entries resolve; 0-entries return STAGE_NONE / 0 without walking fallbackParent.
        checkEq(terrain, bridge.resolveStageId(terrain), "fullyResolved terrain stage");
        checkEq(104, bridge.getResolvedProgramId(terrain), "fullyResolved terrain prog");
        checkEq(15, bridge.resolveStageFbo(terrain), "fullyResolved terrain fbo");
        checkEq(texLit, bridge.resolveStageId(texLit), "fullyResolved texLit stage");
        checkEq(106, bridge.getResolvedProgramId(texLit), "fullyResolved texLit prog");
        checkEq(16, bridge.resolveStageFbo(texLit), "fullyResolved texLit fbo");

        checkEq(ShaderGbufferBridge.STAGE_NONE, bridge.resolveStageId(block), "fullyResolved block skips terrain");
        checkEq(0, bridge.getResolvedProgramId(block), "fullyResolved block prog 0");
        checkEq(0, bridge.resolveStageFbo(block), "fullyResolved block fbo 0");
        checkEq(ShaderGbufferBridge.STAGE_NONE, bridge.resolveStageId(entities),
                "fullyResolved entities skips textured_lit");
        checkEq(0, bridge.getResolvedProgramId(entities), "fullyResolved entities prog 0");
        checkEq(0, bridge.resolveStageFbo(entities), "fullyResolved entities fbo 0");
        checkEq(ShaderGbufferBridge.STAGE_NONE, bridge.resolveStageId(water), "fullyResolved water skips terrain");
        checkEq(0, bridge.resolveStageFbo(water), "fullyResolved water fbo 0");
        checkEq(ShaderGbufferBridge.STAGE_NONE, bridge.resolveStageId(shadowEntities),
                "fullyResolved shadowEntities skips shadow");
        checkEq(0, bridge.resolveStageFbo(shadowEntities), "fullyResolved shadowEntities fbo 0");
        checkEq(ShaderGbufferBridge.STAGE_NONE, bridge.resolveStageId(ShaderGbufferBridge.STAGE_NONE),
                "STAGE_NONE resolves to STAGE_NONE");

        // Static 2-arg helper remains sparse for compatibility; 3-arg honors fullyResolved.
        checkEq(terrain, ShaderGbufferBridge.resolveStageId(block, progs), "static 2-arg keeps parent fallback");
        checkEq(ShaderGbufferBridge.STAGE_NONE, ShaderGbufferBridge.resolveStageId(block, progs, true),
                "static 3-arg fullyResolved returns STAGE_NONE");

        // Populated stage without direct stageFbo falls back to gbufferFbo, not parent stageFbo.
        int[] withBlock = progs.clone();
        withBlock[block] = 105;
        bridge.setStageFbo(block, 0);
        bridge.setStagePrograms(withBlock, true);
        checkEq(10, bridge.resolveStageFbo(block), "fullyResolved populated block uses gbufferFbo not terrain fbo");
        bridge.setStageFbo(block, 17);
        bridge.setStagePrograms(progs, true);

        // Standalone beginStage on 0-entries performs zero GL calls (neither FBO nor program bound).
        gl.log.clear();
        gl.totalCalls = 0;
        checkEq(0, bridge.beginStage(block), "standalone fullyResolved block returns 0");
        checkEq(0, gl.totalCalls, "standalone fullyResolved block makes 0 GL calls");
        checkEq(7, gl.boundFbo, "standalone fullyResolved block keeps draw FBO 7");
        checkEq(3, gl.boundProgram, "standalone fullyResolved block keeps program 3");
        checkEq(0, bridge.getActiveStageFbo(), "standalone fullyResolved block activeStageFbo 0");
        checkEq(0, bridge.getActiveStageProgram(), "standalone fullyResolved block activeStageProgram 0");
        checkEq(ShaderGbufferBridge.STAGE_NONE, bridge.getCurrentStage(), "standalone skipped stage leaves NONE");
        check(!bridge.isInterceptActive(), "standalone skipped stage keeps intercept inactive");
        bridge.endStage();
        checkEq(0, gl.totalCalls, "endStage after skipped standalone stage is a no-op");

        checkEq(0, bridge.beginStage(entities), "standalone fullyResolved entities returns 0");
        checkEq(0, gl.totalCalls, "standalone fullyResolved entities makes 0 GL calls");
        bridge.endStage();

        // Inside beginFrame + beginRenderLevel (draw-scoped): skipped stages bind neither FBO nor program
        // and leave the renderLevel FBO lock deferred until a populated stage enters.
        bridge.setDrawScopedSwap(true);
        bridge.beginFrame();
        bridge.beginRenderLevel();
        gl.log.clear();
        checkEq(0, bridge.beginStage(block), "in-frame fullyResolved block returns 0");
        checkEq(0, gl.log.size(), "in-frame fullyResolved block emits no bind/useProgram");
        checkEq(7, gl.boundFbo, "in-frame fullyResolved block keeps FBO 7");
        checkEq(3, gl.boundProgram, "in-frame fullyResolved block keeps program 3");
        check(!bridge.isRenderLevelFboLocked(), "skipped block does not lock renderLevel FBO");
        bridge.endStage();

        gl.log.clear();
        checkEq(0, bridge.beginStage(entities), "in-frame fullyResolved entities returns 0");
        checkEq(0, gl.log.size(), "in-frame fullyResolved entities emits no bind/useProgram");
        checkEq(7, gl.boundFbo, "in-frame fullyResolved entities keeps FBO 7");
        checkEq(3, gl.boundProgram, "in-frame fullyResolved entities keeps program 3");
        bridge.endStage();

        // Populated terrain enters normally; direct transition to skipped water unwinds terrain's private FBO
        // without blitting depthtex1 or binding water's FBO/program.
        checkEq(104, bridge.beginStage(terrain), "in-frame fullyResolved terrain returns 104");
        check(bridge.isRenderLevelFboLocked(), "populated terrain activates renderLevel FBO lock");
        checkEq(15, gl.boundFbo, "terrain bound private FBO 15");
        gl.log.clear();
        int blitsBefore = gl.blitCount;
        checkEq(0, bridge.beginStage(water), "direct transition to skipped water returns 0");
        checkEq(blitsBefore, gl.blitCount, "skipped water does not blit depthtex1");
        checkEq(10, gl.boundFbo, "skipped water unwound private FBO 15 back to frame gbuffer FBO 10");
        checkEq(ShaderGbufferBridge.STAGE_NONE, bridge.getCurrentStage(), "skipped water leaves STAGE_NONE");
        checkEq(0, bridge.getActiveStageProgram(), "skipped water clears activeStageProgram");
        checkEq(0, bridge.getActiveStageFbo(), "skipped water clears activeStageFbo");
        check(!bridge.isInterceptActive(), "skipped water disables interceptActive");
        bridge.endStage();
        bridge.endRenderLevel();
        bridge.endFrame();

        // Shadow pass sub-stage with 0 entry does not fall back to STAGE_SHADOW program.
        check(bridge.beginShadowPass(), "beginShadowPass enters");
        checkEq(0, bridge.beginStage(shadowEntities), "fullyResolved shadowEntities returns 0");
        checkEq(0, bridge.getActiveStageProgram(), "fullyResolved shadowEntities activeStageProgram 0");
        checkEq(ShaderGbufferBridge.STAGE_NONE, bridge.getActiveStageResolved(),
                "fullyResolved shadowEntities activeStageResolved NONE");
        bridge.endStage();
        bridge.endShadowPass();

        // Sparse mode via setStageProgramsFullyResolved(false) and 1-arg setStagePrograms restores fallback.
        bridge.setStageProgramsFullyResolved(false);
        check(!bridge.isStageProgramsFullyResolved(), "setStageProgramsFullyResolved(false) clears flag");
        checkEq(terrain, bridge.resolveStageId(block), "sparse block falls back to terrain");
        checkEq(104, bridge.getResolvedProgramId(block), "sparse block prog 104");
        checkEq(17, bridge.resolveStageFbo(block), "sparse block uses direct stageFbo 17");
        bridge.setStageFbo(block, 0);
        checkEq(15, bridge.resolveStageFbo(block), "sparse block inherits terrain stageFbo 15");
        checkEq(texLit, bridge.resolveStageId(entities), "sparse entities falls back to textured_lit");
        checkEq(106, bridge.getResolvedProgramId(entities), "sparse entities prog 106");
        checkEq(16, bridge.resolveStageFbo(entities), "sparse entities inherits textured_lit stageFbo 16");

        bridge.setStagePrograms(progs, true);
        bridge.setStagePrograms(progs);
        check(!bridge.isStageProgramsFullyResolved(), "1-arg setStagePrograms resets fullyResolved to false");

        bridge.setStagePrograms(progs, true);
        bridge.clearStagePrograms();
        check(!bridge.isStageProgramsFullyResolved(), "clearStagePrograms resets fullyResolved to false");

        bridge.setStagePrograms(progs, true);
        bridge.setStagePrograms(null, true);
        check(!bridge.isStageProgramsFullyResolved(), "setStagePrograms(null, true) resets fullyResolved to false");
        bridge.setEnabled(false);
    }

    private static void testUniformCacheInvalidationOnProgramIdReuseAndCrossPackReset() {
        int terrain = ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN;
        int water = ShaderGbufferBridge.STAGE_GBUFFERS_WATER;
        final int[] floatUploadCount = new int[1];
        FakeExtendedGl gl = new FakeExtendedGl() {
            @Override
            public void uniform1f(int location, float value) {
                super.uniform1f(location, value);
                floatUploadCount[0]++;
            }
        };
        gl.attachedColors.add(Integer.valueOf(0));
        gl.hasDepthAttachment = true;
        gl.boundFbo = 7;
        gl.boundProgram = 3;

        // Pack A (first shaderpack) assigns GL program ID 42 to terrain and 43 to water.
        gl.setUniformLocation(42, "renderStage", 10);
        gl.setUniformLocation(42, "alphaTestRef", 11);
        gl.setUniformLocation(42, "entityId", 12);
        gl.setUniformLocation(42, "entityColor", 13);

        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setDrawScopedSwap(false);
        bridge.configureFramebuffers(10, 0, 20, ShaderGbufferBridge.DEFAULT_SHADOW_RESOLUTION);
        int[] packA = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
        packA[terrain] = 42;
        packA[water] = 43;
        bridge.setStagePrograms(packA);
        bridge.setEnabled(true);

        bridge.beginFrame();
        check(bridge.getProbedGbufferDrawBuffers() != null, "pack A probed gbuffer draw buffers");
        bridge.beginStage(terrain);
        bridge.endStage();
        int lookupsPackA = gl.uniformLookupCount;
        int intsPackA = gl.intUploadCount;
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_SOLID,
                gl.intUploads.get(Integer.valueOf(10)).intValue(), "pack A renderStage uploaded to loc 10");
        checkNear(0.1f, gl.floatUploads.get(Integer.valueOf(11)).floatValue(), 0.0f,
                "pack A alphaTestRef uploaded to loc 11");

        // Second bind hits cache: zero extra lookups and skipped duplicate renderStage upload.
        bridge.beginStage(terrain);
        checkEq(lookupsPackA, gl.uniformLookupCount, "pack A cache hit skips uniform lookups");
        checkEq(intsPackA + 1, gl.intUploadCount, "pack A skips redundant renderStage upload (only entityId uploaded)");
        bridge.endStage();

        // Populate cross-pack state on pack A before switching.
        bridge.setStageAlphaTestRef(terrain, 0.75f);
        bridge.setEntityId(777);
        bridge.setEntityColor(0.2f, 0.6f, 0.9f, 0.8f);
        bridge.setLayerRenderStage(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_CUTOUT);
        bridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_STARS);

        // Pack B reuses exact GL program ID 42 for terrain (with water=44 changing the table)
        // at completely different uniform locations.
        gl.setUniformLocation(42, "renderStage", 20);
        gl.setUniformLocation(42, "alphaTestRef", 21);
        gl.setUniformLocation(42, "entityId", 22);
        gl.setUniformLocation(42, "entityColor", 23);
        int[] packB = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
        packB[terrain] = 42;
        packB[water] = 44;
        bridge.setStagePrograms(packB);

        // Cross-pack state must be cleared immediately on pack switch.
        checkEq(-1, bridge.getEntityId(), "pack switch resets entityId");
        checkNear(0.0f, bridge.getUniforms().entityColor[0], 0.0f, "pack switch resets entityColor.r");
        checkNear(0.0f, bridge.getUniforms().entityColor[3], 0.0f, "pack switch resets entityColor.a");
        checkEq(-1, bridge.getRenderStageOverride(), "pack switch resets renderStageOverride");
        checkEq(-1, bridge.getLayerRenderStage(), "pack switch resets layerRenderStage");
        check(bridge.getProbedGbufferDrawBuffers() == null, "pack switch invalidates probed gbuffer attachments");
        checkEq(0, bridge.getActiveStageProgram(), "pack switch clears activeStageProgram");
        checkEq(0, bridge.getActiveStageFbo(), "pack switch clears activeStageFbo");

        // Re-bind terrain in the SAME frame: locations re-queried and values re-uploaded to new slots.
        gl.intUploads.clear();
        gl.floatUploads.clear();
        gl.vec4Uploads.clear();
        int lookupsBeforeB = gl.uniformLookupCount;
        int floatsBeforeB = floatUploadCount[0];
        bridge.beginStage(terrain);
        check(gl.uniformLookupCount > lookupsBeforeB, "pack switch re-queried uniform locations for reused ID 42");
        checkEq(floatsBeforeB + 1, floatUploadCount[0], "pack switch re-uploaded alphaTestRef");
        check(!gl.intUploads.containsKey(Integer.valueOf(10)), "pack B did not write stale renderStage loc 10");
        check(!gl.floatUploads.containsKey(Integer.valueOf(11)), "pack B did not write stale alphaTestRef loc 11");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_SOLID,
                gl.intUploads.get(Integer.valueOf(20)).intValue(), "pack B renderStage uploaded to new loc 20");
        checkNear(0.1f, gl.floatUploads.get(Integer.valueOf(21)).floatValue(), 0.0f,
                "pack B alphaTestRef uses default 0.1 (not stale stage override 0.75)");
        checkEq(-1, gl.intUploads.get(Integer.valueOf(22)).intValue(), "pack B entityId uploaded as -1");
        checkNear(0.0f, gl.vec4Uploads.get(Integer.valueOf(23))[3], 0.0f, "pack B entityColor uploaded as 0");
        bridge.endStage();
        bridge.endFrame();

        // Direct invalidateProgramUniformCache() forces re-query and re-upload even when table is identical,
        // including in draw-scoped mode with cached draw uniform dirty bits.
        bridge.setDrawScopedSwap(true);
        gl.boundProgram = 11;
        bridge.beginFrame();
        bridge.beginStage(terrain);
        bridge.interceptUseProgram(11);
        bridge.onBeforeDraw();
        bridge.onAfterDraw();
        gl.intUploads.clear();
        gl.floatUploads.clear();
        int lookupsBeforeManual = gl.uniformLookupCount;
        int floatsBeforeManual = floatUploadCount[0];
        gl.setUniformLocation(42, "renderStage", 30);
        gl.setUniformLocation(42, "alphaTestRef", 31);
        bridge.invalidateProgramUniformCache();
        bridge.onBeforeDraw();
        bridge.onAfterDraw();
        check(gl.uniformLookupCount > lookupsBeforeManual, "invalidateProgramUniformCache forces re-query");
        checkEq(floatsBeforeManual + 1, floatUploadCount[0], "invalidateProgramUniformCache re-uploads alphaTestRef");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_SOLID,
                gl.intUploads.get(Integer.valueOf(30)).intValue(), "manual invalidate uploaded renderStage to loc 30");
        checkNear(0.1f, gl.floatUploads.get(Integer.valueOf(31)).floatValue(), 0.0f,
                "manual invalidate uploaded alphaTestRef to loc 31");
        bridge.endStage();
        bridge.endFrame();

        // setEnabled(false) invalidates the uniform cache and clears cross-pack state even when the next
        // pack reuses the exact same program-ID array without changing any entry.
        bridge.setDrawScopedSwap(false);
        bridge.setEntityId(55);
        bridge.setEntityColor(1.0f, 0.0f, 0.0f, 1.0f);
        bridge.setStageAlphaTestRef(terrain, 0.9f);
        bridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_SUN);
        bridge.setEnabled(false);
        checkEq(-1, bridge.getEntityId(), "setEnabled(false) resets entityId");
        checkNear(0.0f, bridge.getUniforms().entityColor[0], 0.0f, "setEnabled(false) resets entityColor");
        checkEq(-1, bridge.getRenderStageOverride(), "setEnabled(false) resets renderStageOverride");
        check(bridge.getProbedGbufferDrawBuffers() == null, "setEnabled(false) clears probed draw buffers");
        gl.setUniformLocation(42, "renderStage", 40);
        gl.setUniformLocation(42, "alphaTestRef", 41);
        gl.intUploads.clear();
        gl.floatUploads.clear();
        int lookupsAfterDisable = gl.uniformLookupCount;
        bridge.setEnabled(true);
        bridge.setStagePrograms(packB);
        bridge.beginFrame();
        bridge.beginStage(terrain);
        check(gl.uniformLookupCount > lookupsAfterDisable, "setEnabled(false) invalidated uniform cache");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_SOLID,
                gl.intUploads.get(Integer.valueOf(40)).intValue(), "re-enable uploaded renderStage to loc 40");
        checkNear(0.1f, gl.floatUploads.get(Integer.valueOf(41)).floatValue(), 0.0f,
                "re-enable cleared stale stage alphaTestRef override");
        bridge.endStage();
        bridge.endFrame();

        // clearStagePrograms() invalidates uniform cache and resets cross-pack state.
        bridge.setEntityId(88);
        bridge.setStageAlphaTestRef(terrain, 0.4f);
        bridge.clearStagePrograms();
        checkEq(-1, bridge.getEntityId(), "clearStagePrograms resets entityId");
        gl.setUniformLocation(42, "renderStage", 50);
        gl.setUniformLocation(42, "alphaTestRef", 51);
        gl.intUploads.clear();
        gl.floatUploads.clear();
        int lookupsAfterClear = gl.uniformLookupCount;
        bridge.setStagePrograms(packB);
        bridge.beginFrame();
        bridge.beginStage(terrain);
        check(gl.uniformLookupCount > lookupsAfterClear, "clearStagePrograms invalidated uniform cache");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_SOLID,
                gl.intUploads.get(Integer.valueOf(50)).intValue(), "post-clear uploaded renderStage to loc 50");
        checkNear(0.1f, gl.floatUploads.get(Integer.valueOf(51)).floatValue(), 0.0f,
                "post-clear cleared stage alphaTestRef override");

        // setStageFbos with a changed table invalidates probed cache and clears activeStageFbo; unchanged is no-op.
        int[] fbos = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
        fbos[terrain] = 25;
        bridge.setStageFbos(fbos);
        checkEq(0, bridge.getActiveStageFbo(), "changed setStageFbos clears activeStageFbo");
        check(bridge.getProbedGbufferDrawBuffers() == null, "changed setStageFbos clears probed draw buffers");
        bridge.endStage();
        bridge.endFrame();

        // Unchanged setStageFbos keeps probed draw buffers intact.
        bridge.beginFrame();
        check(bridge.getProbedGbufferDrawBuffers() != null, "fresh frame re-probed draw buffers");
        bridge.setStageFbos(fbos.clone());
        check(bridge.getProbedGbufferDrawBuffers() != null, "unchanged setStageFbos keeps probed draw buffers");
        bridge.endFrame();

        // Off-thread setEnabled(false) mid-frame clears cache and cross-pack state once endFrame exits.
        bridge.setEntityId(99);
        bridge.beginFrame();
        bridge.beginStage(terrain);
        bridge.endStage();
        Thread disabler = new Thread(new Runnable() {
            @Override
            public void run() {
                bridge.setEnabled(false);
            }
        });
        disabler.start();
        try {
            disabler.join(5000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted waiting for off-thread disable", e);
        }
        bridge.endFrame();
        checkEq(-1, bridge.getEntityId(), "deferred off-thread disable cleared entityId on endFrame");
        gl.setUniformLocation(42, "renderStage", 60);
        gl.setUniformLocation(42, "alphaTestRef", 61);
        gl.intUploads.clear();
        gl.floatUploads.clear();
        int lookupsAfterDeferred = gl.uniformLookupCount;
        bridge.setEnabled(true);
        bridge.beginFrame();
        bridge.beginStage(terrain);
        check(gl.uniformLookupCount > lookupsAfterDeferred, "deferred off-thread disable invalidated cache");
        checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_SOLID,
                gl.intUploads.get(Integer.valueOf(60)).intValue(), "post-deferred uploaded renderStage to loc 60");
        checkNear(0.1f, gl.floatUploads.get(Integer.valueOf(61)).floatValue(), 0.0f,
                "post-deferred uploaded alphaTestRef to loc 61");
        bridge.endStage();
        bridge.endFrame();
        bridge.setEnabled(false);
    }

    private static void testShadowGeometryFlagSeparationAndRecycledFboAndUnwind() {
        int terrain = ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN;
        int water = ShaderGbufferBridge.STAGE_GBUFFERS_WATER;
        int shadow = ShaderGbufferBridge.STAGE_SHADOW;
        int shadowSolid = ShaderGbufferBridge.STAGE_SHADOW_SOLID;
        int shadowEntities = ShaderGbufferBridge.STAGE_SHADOW_ENTITIES;

        // 1. Shadow-only redirects/draws keep geometryDrawnThisFrame false in both swap modes.
        FakeExtendedGl gl = new FakeExtendedGl();
        gl.attachedColors.add(Integer.valueOf(0));
        gl.hasDepthAttachment = true;
        gl.boundFbo = 7;
        gl.boundProgram = 0;

        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setDrawScopedSwap(false);
        bridge.configureFramebuffers(10, 0, 20, ShaderGbufferBridge.DEFAULT_SHADOW_RESOLUTION);
        int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
        progs[shadow] = 50;
        progs[shadowSolid] = 51;
        progs[terrain] = 104;
        bridge.setStagePrograms(progs);
        bridge.setEnabled(true);

        bridge.beginFrame();
        check(bridge.isGbufferClearedThisFrame(), "gbuffer cleared on non-draw-scoped frame");
        check(bridge.beginShadowPass(), "beginShadowPass enters");
        checkEq(50, bridge.interceptUseProgram(31), "shadow root redirect");
        bridge.beginStage(shadowSolid);
        checkEq(51, bridge.interceptUseProgram(32), "shadow_solid redirect");
        bridge.endStage();
        bridge.endShadowPass();
        check(!bridge.isGeometryDrawnThisFrame(), "non-draw-scoped shadow-only frame leaves geometryDrawn false");
        check(bridge.isShadowDrawnThisFrame(), "non-draw-scoped shadow-only frame sets shadowDrawn true");
        check(!bridge.hasRenderedGbufferThisFrame(), "non-draw-scoped shadow-only frame hasRenderedGbuffer false");
        bridge.beginStage(terrain);
        checkEq(104, bridge.interceptUseProgram(33), "terrain redirect");
        bridge.endStage();
        check(bridge.isGeometryDrawnThisFrame(), "non-draw-scoped terrain redirect sets geometryDrawn true");
        bridge.endFrame();

        // Draw-scoped shadow-only frame keeps both geometryDrawn and hasRenderedGbuffer false.
        bridge.setDrawScopedSwap(true);
        bridge.beginFrame();
        check(!bridge.isGeometryDrawnThisFrame(), "beginFrame clears geometryDrawn");
        check(!bridge.isShadowDrawnThisFrame(), "beginFrame clears shadowDrawn");
        check(bridge.beginShadowPass(), "draw-scoped shadow pass enters");
        bridge.interceptUseProgram(41);
        gl.boundProgram = 41;
        bridge.onBeforeDraw();
        bridge.onAfterDraw();
        bridge.endShadowPass();
        check(!bridge.isGeometryDrawnThisFrame(), "draw-scoped shadow draw leaves geometryDrawn false");
        check(bridge.isShadowDrawnThisFrame(), "draw-scoped shadow draw sets shadowDrawn true");
        check(!bridge.hasRenderedGbufferThisFrame(), "draw-scoped shadow draw leaves hasRenderedGbuffer false");
        bridge.beginStage(terrain);
        bridge.interceptUseProgram(42);
        gl.boundProgram = 42;
        bridge.onBeforeDraw();
        bridge.onAfterDraw();
        bridge.endStage();
        check(bridge.isGeometryDrawnThisFrame(), "draw-scoped terrain draw sets geometryDrawn true");
        check(bridge.hasRenderedGbufferThisFrame(), "draw-scoped terrain draw sets hasRenderedGbuffer true");
        bridge.applyDisabled();
        check(!bridge.isGeometryDrawnThisFrame(), "applyDisabled clears geometryDrawn");
        check(!bridge.isShadowDrawnThisFrame(), "applyDisabled clears shadowDrawn");

        // 2. Recycled gbufferFbo integer ID re-probes updated attachments across pack switches.
        bridge.setDrawScopedSwap(false);
        bridge.configureFramebuffers(10, 0, 20, ShaderGbufferBridge.DEFAULT_SHADOW_RESOLUTION);
        bridge.setStagePrograms(progs);
        bridge.setEnabled(true);
        bridge.beginFrame();
        int[] probed1 = bridge.getProbedGbufferDrawBuffers();
        check(probed1 != null && probed1.length == 1
                && probed1[0] == ShaderGbufferBridge.GL_COLOR_ATTACHMENT0,
                "pack A probed single color attachment [CA0]");
        bridge.endFrame();

        // GL deletes the 1-attachment FBO 10 and reallocates a 4-attachment FBO with the same ID 10.
        gl.attachedColors.add(Integer.valueOf(1));
        gl.attachedColors.add(Integer.valueOf(2));
        gl.attachedColors.add(Integer.valueOf(3));
        bridge.configureFramebuffers(10, 0, 20, ShaderGbufferBridge.DEFAULT_SHADOW_RESOLUTION);
        check(bridge.getProbedGbufferDrawBuffers() == null,
                "configureFramebuffers with recycled same FBO ID invalidates attachment cache");
        bridge.setStagePrograms(progs);
        bridge.beginFrame();
        int[] probed4 = bridge.getProbedGbufferDrawBuffers();
        check(probed4 != null && probed4.length == 4
                && probed4[0] == ShaderGbufferBridge.GL_COLOR_ATTACHMENT0
                && probed4[1] == ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 + 1
                && probed4[2] == ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 + 2
                && probed4[3] == ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 + 3,
                "pack B re-probed all 4 color attachments on recycled FBO ID 10");
        bridge.beginStage(terrain);
        check(gl.lastDrawBuffers != null && gl.lastDrawBuffers.length == 4,
                "beginStage applied all 4 re-probed draw buffers on recycled FBO ID 10");
        bridge.endStage();
        bridge.endFrame();

        // Unchanged setStagePrograms, setGbufferFbo, and invalidateAllPackCaches all clear attachment cache.
        bridge.setStagePrograms(progs.clone());
        check(bridge.getProbedGbufferDrawBuffers() == null,
                "setStagePrograms with unchanged table invalidates attachment cache");
        bridge.beginFrame();
        check(bridge.getProbedGbufferDrawBuffers() != null, "re-probed after unchanged setStagePrograms");
        bridge.endFrame();
        bridge.setGbufferFbo(10);
        check(bridge.getProbedGbufferDrawBuffers() == null,
                "setGbufferFbo with recycled same FBO ID invalidates attachment cache");
        bridge.beginFrame();
        check(bridge.getProbedGbufferDrawBuffers() != null, "re-probed after setGbufferFbo");
        bridge.endFrame();
        bridge.invalidateAllPackCaches();
        check(bridge.getProbedGbufferDrawBuffers() == null,
                "invalidateAllPackCaches invalidates attachment cache");
        bridge.setEnabled(false);

        // 3. Direct transition to a resolved-zero stage unwinds prior stage's program and FBO without
        // applying the skipped stage's draw buffers (both in-frame and standalone).
        FakeGl glUnwind = new FakeGl();
        glUnwind.boundFbo = 7;
        glUnwind.boundReadFbo = 7;
        glUnwind.boundProgram = 0;
        ShaderGbufferBridge bUnwind = new ShaderGbufferBridge(glUnwind);
        bUnwind.setDrawScopedSwap(false);
        bUnwind.configureFramebuffers(10, 11, 20, ShaderGbufferBridge.DEFAULT_SHADOW_RESOLUTION);
        bUnwind.setStageFbo(terrain, 15);
        bUnwind.setStageDrawBuffers(water, new int[] {
                ShaderGbufferBridge.GL_COLOR_ATTACHMENT0,
                ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 + 1
        });
        int[] resolved = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
        resolved[terrain] = 104;
        resolved[shadow] = 50;
        resolved[water] = 0;
        resolved[shadowEntities] = 0;
        bUnwind.setStagePrograms(resolved, true);
        bUnwind.setEnabled(true);

        // In-frame direct transition terrain (prog 104, FBO 15) -> water (prog 0).
        bUnwind.beginFrame();
        checkEq(104, bUnwind.beginStage(terrain), "in-frame terrain binds 104");
        checkEq(104, glUnwind.boundProgram, "in-frame terrain GL program is 104");
        checkEq(15, glUnwind.boundFbo, "in-frame terrain GL FBO is 15");
        glUnwind.lastDrawBuffers = null;
        int blits = glUnwind.blitCount;
        checkEq(0, bUnwind.beginStage(water), "direct transition to resolved-zero water returns 0");
        checkEq(0, glUnwind.boundProgram, "direct transition to resolved-zero water restores saved program 0");
        checkEq(10, glUnwind.boundFbo, "direct transition to resolved-zero water restores frame FBO 10");
        check(glUnwind.lastDrawBuffers == null, "skipped water did not apply draw buffers");
        checkEq(blits, glUnwind.blitCount, "skipped water did not blit depthtex1");
        check(!bUnwind.isInterceptActive(), "skipped water leaves interceptActive false");
        checkEq(ShaderGbufferBridge.STAGE_NONE, bUnwind.getCurrentStage(), "skipped water leaves STAGE_NONE");
        bUnwind.endStage();
        bUnwind.endFrame();

        // Standalone direct transition terrain (prog 104, FBO 15) -> water (prog 0).
        glUnwind.boundFbo = 7;
        glUnwind.boundReadFbo = 7;
        glUnwind.boundProgram = 0;
        glUnwind.lastDrawBuffers = null;
        checkEq(104, bUnwind.beginStage(terrain), "standalone terrain binds 104");
        checkEq(104, glUnwind.boundProgram, "standalone terrain GL program is 104");
        checkEq(15, glUnwind.boundFbo, "standalone terrain GL FBO is 15");
        checkEq(0, bUnwind.beginStage(water), "standalone direct transition to water returns 0");
        checkEq(0, glUnwind.boundProgram, "standalone direct transition restores saved program 0");
        checkEq(7, glUnwind.boundFbo, "standalone direct transition restores saved FBO 7");
        check(glUnwind.lastDrawBuffers == null, "standalone skipped water did not apply draw buffers");
        checkEq(ShaderGbufferBridge.STAGE_NONE, bUnwind.getCurrentStage(), "standalone skipped water leaves STAGE_NONE");
        bUnwind.endStage();

        // Shadow pass direct transition to resolved-zero shadow sub-stage restores savedShadowProgram.
        glUnwind.boundProgram = 0;
        check(bUnwind.beginShadowPass(), "shadow pass enters");
        checkEq(50, glUnwind.boundProgram, "shadow pass binds 50");
        checkEq(0, bUnwind.beginStage(shadowEntities), "resolved-zero shadowEntities returns 0");
        checkEq(0, glUnwind.boundProgram, "resolved-zero shadowEntities restores savedShadowProgram 0");
        bUnwind.endStage();
        bUnwind.endShadowPass();

        // 4. clearStagePrograms() mid-stage (and after off-thread disable) marks bound program unknown
        // so endStage() still restores GL program 0 instead of skipping glUseProgram(0).
        FakeGl glReset = new FakeGl();
        glReset.boundFbo = 7;
        glReset.boundReadFbo = 7;
        glReset.boundProgram = 0;
        final ShaderGbufferBridge bReset = new ShaderGbufferBridge(glReset);
        bReset.setDrawScopedSwap(false);
        bReset.configureFramebuffers(10, 0, 20, ShaderGbufferBridge.DEFAULT_SHADOW_RESOLUTION);
        int[] resetProgs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
        resetProgs[terrain] = 42;
        bReset.setStagePrograms(resetProgs);
        bReset.setEnabled(true);

        checkEq(42, bReset.beginStage(terrain), "standalone terrain binds 42");
        checkEq(42, glReset.boundProgram, "GL program is 42 before clearStagePrograms");
        bReset.clearStagePrograms();
        bReset.endStage();
        checkEq(0, glReset.boundProgram, "endStage restores GL program 0 after clearStagePrograms");
        checkEq(7, glReset.boundFbo, "endStage restores GL FBO 7 after clearStagePrograms");

        // Off-thread setEnabled(false) followed by clearStagePrograms() before render thread endStage().
        bReset.setStagePrograms(resetProgs);
        bReset.setEnabled(true);
        glReset.boundProgram = 0;
        checkEq(42, bReset.beginStage(terrain), "standalone terrain binds 42 before off-thread disable");
        checkEq(42, glReset.boundProgram, "GL program is 42");
        Thread off = new Thread(new Runnable() {
            @Override
            public void run() {
                bReset.setEnabled(false);
            }
        });
        off.start();
        try {
            off.join(5000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted waiting for off-thread disable", e);
        }
        bReset.clearStagePrograms();
        bReset.endStage();
        checkEq(0, glReset.boundProgram,
                "endStage restores GL program 0 after off-thread disable and clearStagePrograms");
        checkEq(7, glReset.boundFbo,
                "endStage restores GL FBO 7 after off-thread disable and clearStagePrograms");
    }

    private static void testSkippedShadowStageVanillaProgramPassthrough() {
        int shadow = ShaderGbufferBridge.STAGE_SHADOW;
        int shadowSolid = ShaderGbufferBridge.STAGE_SHADOW_SOLID;
        int shadowCutout = ShaderGbufferBridge.STAGE_SHADOW_CUTOUT;

        // 1. Consecutive resolved-zero shadow stages after vanilla binds 77 restore saved program 0.
        FakeExtendedGl gl = new FakeExtendedGl();
        gl.boundProgram = 0;
        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setDrawScopedSwap(false);
        bridge.configureFramebuffers(10, 0, 20, ShaderGbufferBridge.DEFAULT_SHADOW_RESOLUTION);
        int[] resolved = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
        resolved[shadow] = 50;
        resolved[shadowSolid] = 0;
        resolved[shadowCutout] = 0;
        bridge.setStagePrograms(resolved, true);
        bridge.setEnabled(true);

        check(bridge.beginShadowPass(), "shadow pass enters");
        checkEq(50, gl.boundProgram, "shadow root binds 50");
        checkEq(0, bridge.beginStage(shadowSolid), "resolved-zero shadowSolid returns 0");
        checkEq(0, gl.boundProgram, "shadowSolid restores savedShadowProgram 0");
        check(bridge.isInterceptActive(), "interceptActive stays true for shadowFbo");
        checkEq(77, bridge.interceptUseProgram(77), "vanilla 77 passes through during skipped shadow stage");
        gl.boundProgram = 77;
        gl.vec3Uploads.clear();
        bridge.setChunkOffset(3.0f, 4.0f, 5.0f);
        check(gl.vec3Uploads.isEmpty(), "setChunkOffset does not upload uniforms to passed-through vanilla program");
        checkEq(0, bridge.beginStage(shadowCutout), "direct switch to resolved-zero shadowCutout returns 0");
        checkEq(0, gl.boundProgram, "shadowCutout restores savedShadowProgram 0 instead of keeping vanilla 77");
        checkEq(88, bridge.interceptUseProgram(88), "vanilla 88 passes through during shadowCutout");
        gl.boundProgram = 88;
        bridge.endStage();
        checkEq(50, gl.boundProgram, "endStage restores shadow root 50 after vanilla 88");
        bridge.endShadowPass();
        checkEq(0, gl.boundProgram, "endShadowPass restores savedShadowProgram 0");

        // 2. Non-zero savedShadowProgram (12) is restored across consecutive skipped stages.
        gl.boundProgram = 12;
        check(bridge.beginShadowPass(), "shadow pass enters with saved program 12");
        checkEq(50, gl.boundProgram, "shadow root binds 50 over saved 12");
        checkEq(0, bridge.beginStage(shadowSolid), "shadowSolid returns 0");
        checkEq(12, gl.boundProgram, "shadowSolid restores saved program 12");
        checkEq(77, bridge.interceptUseProgram(77), "vanilla 77 passes through");
        gl.boundProgram = 77;
        checkEq(0, bridge.beginStage(shadowCutout), "shadowCutout returns 0");
        checkEq(12, gl.boundProgram, "shadowCutout restores saved program 12 instead of keeping 77");
        bridge.endStage();
        checkEq(50, gl.boundProgram, "endStage restores shadow root 50");
        bridge.endShadowPass();
        checkEq(12, gl.boundProgram, "endShadowPass restores saved program 12");

        // 3. No shadow root (0) still restores savedShadowProgram (12) when ending a skipped stage.
        int[] noRoot = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
        bridge.setStagePrograms(noRoot, true);
        gl.boundProgram = 12;
        check(bridge.beginShadowPass(), "shadow pass enters without shadow root");
        checkEq(0, bridge.beginStage(shadowSolid), "shadowSolid returns 0 without shadow root");
        checkEq(77, bridge.interceptUseProgram(77), "vanilla 77 passes through without shadow root");
        gl.boundProgram = 77;
        bridge.endStage();
        checkEq(12, gl.boundProgram, "endStage restores saved program 12 without shadow root");
        bridge.endShadowPass();
        checkEq(12, gl.boundProgram, "endShadowPass preserves saved program 12");
    }

    private static class FakeExtendedGl extends FakeGl {
        final java.util.Set<Integer> attachedColors = new java.util.HashSet<Integer>();
        boolean hasDepthAttachment;
        final boolean[] colorMask = new boolean[] { true, true, true, true };
        boolean depthMask = true;
        boolean scissorEnabled;
        boolean rasterDiscardEnabled;
        final float[] clearColor = new float[4];
        double clearDepth = 1.0d;
        int clearCount;
        int lastClearMask;
        int[] clearDrawBuffers;
        boolean[] clearColorMaskAtClear;
        boolean clearDepthMaskAtClear;
        boolean clearScissorAtClear;
        boolean clearRasterDiscardAtClear;
        float[] clearColorAtClear;
        double clearDepthAtClear;
        int clearVpX;
        int clearVpY;
        final Map<Integer, float[]> mat4Uploads = new HashMap<Integer, float[]>();
        final Map<Integer, Integer> intUploads = new HashMap<Integer, Integer>();
        final Map<Integer, Float> floatUploads = new HashMap<Integer, Float>();
        final Map<Integer, float[]> vec3Uploads = new HashMap<Integer, float[]>();
        final Map<Integer, float[]> vec4Uploads = new HashMap<Integer, float[]>();
        int intUploadCount;
        int mat3UploadCount;
        final float[] lastMat3 = new float[9];

        @Override public boolean hasExtendedGlOps() { return true; }

        @Override
        public void uniformMatrix4fv(int location, int count, boolean transpose, float[] matrices) {
            super.uniformMatrix4fv(location, count, transpose, matrices);
            mat4Uploads.put(Integer.valueOf(location), matrices != null ? matrices.clone() : null);
        }

        @Override
        public void uniformMatrix3fv(int location, boolean transpose, float[] mat9) {
            totalCalls++;
            mat3UploadCount++;
            System.arraycopy(mat9, 0, lastMat3, 0, 9);
        }

        @Override
        public void uniform1i(int location, int value) {
            super.uniform1i(location, value);
            intUploadCount++;
            intUploads.put(Integer.valueOf(location), Integer.valueOf(value));
        }

        @Override
        public void uniform1f(int location, float value) {
            super.uniform1f(location, value);
            floatUploads.put(Integer.valueOf(location), Float.valueOf(value));
        }

        @Override
        public void uniform3f(int location, float x, float y, float z) {
            super.uniform3f(location, x, y, z);
            vec3Uploads.put(Integer.valueOf(location), new float[] { x, y, z });
        }

        @Override
        public void uniform4f(int location, float x, float y, float z, float w) {
            super.uniform4f(location, x, y, z, w);
            vec4Uploads.put(Integer.valueOf(location), new float[] { x, y, z, w });
        }

        @Override public void clearColor(float r, float g, float b, float a) { clearColor[0] = r; clearColor[1] = g; clearColor[2] = b; clearColor[3] = a; }
        @Override public void clearDepth(double depth) { clearDepth = depth; }

        @Override
        public void clear(int mask) {
            clearCount++;
            lastClearMask = mask;
            clearDrawBuffers = lastDrawBuffers != null ? lastDrawBuffers.clone() : null;
            clearColorMaskAtClear = colorMask.clone();
            clearDepthMaskAtClear = depthMask;
            clearScissorAtClear = scissorEnabled;
            clearRasterDiscardAtClear = rasterDiscardEnabled;
            clearColorAtClear = clearColor.clone();
            clearDepthAtClear = clearDepth;
            clearVpX = viewportX;
            clearVpY = viewportY;
        }

        @Override public void colorMask(boolean r, boolean g, boolean b, boolean a) { colorMask[0] = r; colorMask[1] = g; colorMask[2] = b; colorMask[3] = a; }
        @Override public void depthMask(boolean flag) { depthMask = flag; }

        @Override
        public void setGlCapEnabled(int cap, boolean enabled) {
            if (cap == ShaderGbufferBridge.GL_SCISSOR_TEST) {
                scissorEnabled = enabled;
            } else if (cap == ShaderGbufferBridge.GL_RASTERIZER_DISCARD) {
                rasterDiscardEnabled = enabled;
            }
        }

        @Override
        public boolean isGlCapEnabled(int cap) {
            if (cap == ShaderGbufferBridge.GL_SCISSOR_TEST) {
                return scissorEnabled;
            }
            if (cap == ShaderGbufferBridge.GL_RASTERIZER_DISCARD) {
                return rasterDiscardEnabled;
            }
            return false;
        }

        int clearStateQueries;
        int drawBufferQueries;
        int maxDrawBufferQueries;

        @Override
        public void getColorWriteMask(boolean[] out4) {
            clearStateQueries++;
            System.arraycopy(colorMask, 0, out4, 0, 4);
        }

        @Override public boolean getDepthWriteMask() { clearStateQueries++; return depthMask; }

        @Override
        public void getClearColor(float[] out4) {
            clearStateQueries++;
            System.arraycopy(clearColor, 0, out4, 0, 4);
        }

        @Override public double getClearDepth() { clearStateQueries++; return clearDepth; }

        @Override
        public int getGlInteger(int pname) {
            if (pname == ShaderGbufferBridge.GL_MAX_DRAW_BUFFERS) {
                maxDrawBufferQueries++;
                return 8;
            }
            if (pname >= ShaderGbufferBridge.GL_DRAW_BUFFER0 && pname < ShaderGbufferBridge.GL_DRAW_BUFFER0 + 8) {
                drawBufferQueries++;
                int idx = pname - ShaderGbufferBridge.GL_DRAW_BUFFER0;
                return (lastDrawBuffers != null && idx < lastDrawBuffers.length) ? lastDrawBuffers[idx] : ShaderGbufferBridge.GL_NONE;
            }
            return 0;
        }

        @Override
        public int getFramebufferAttachmentObjectType(int target, int attachment) {
            if (attachment == ShaderGbufferBridge.GL_DEPTH_ATTACHMENT) {
                return hasDepthAttachment ? 0x1702 : ShaderGbufferBridge.GL_NONE;
            }
            if (attachment >= ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 && attachment < ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 + 8) {
                int idx = attachment - ShaderGbufferBridge.GL_COLOR_ATTACHMENT0;
                return attachedColors.contains(Integer.valueOf(idx)) ? 0x1702 : ShaderGbufferBridge.GL_NONE;
            }
            return ShaderGbufferBridge.GL_NONE;
        }
    }

    private static class PbrAtlasSkyGl extends FakeExtendedGl {
        int activeTex = ShaderGbufferBridge.GL_TEXTURE0;
        final Map<Integer, Integer> boundTexByUnit = new HashMap<Integer, Integer>();
        final Map<Integer, byte[]> texPixels = new HashMap<Integer, byte[]>();
        final Map<Integer, int[]> texDims = new HashMap<Integer, int[]>();
        final Map<Integer, Map<Integer, Integer>> texParams = new HashMap<Integer, Map<Integer, Integer>>();
        final Map<Integer, int[]> ivec2Uploads = new HashMap<Integer, int[]>();
        final List<Integer> deletedTextures = new ArrayList<Integer>();
        final List<Integer> deletedVaos = new ArrayList<Integer>();
        final List<Integer> deletedVbos = new ArrayList<Integer>();
        boolean extendedEnabled = true;
        int nextTex = 500;
        int nextVao = 700;
        int nextVbo = 800;
        int genTexCalls;
        int genVaoCalls;
        int genVboCalls;
        int texLevelQueries;
        int ivec2UploadCount;
        int drawArraysCount;
        int lastDrawMode;
        int lastDrawCount;
        int drawProgram;
        int drawRenderStage = -1;
        boolean drawDepthMask;
        boolean drawCullFace;
        boolean drawBlend;
        int drawVao;
        int boundVao;
        int boundArrayBuf;
        boolean cullFaceEnabled;
        boolean blendEnabled;
        boolean lastTexImageDirect;
        int lastTexImageInternalFmt;
        boolean lastBufferDirect;
        byte[] lastVboBytes;
        int failGenTexOnCall = -1;
        int failTexImageOnCall = -1;
        int texImageCalls;
        int failGenVboOnCall = -1;
        int failPixelStoreRestoreOnCall = -1;
        int pixelStoreCalls;
        boolean failDrawArrays;
        int renderStageUniformLoc = -1;
        int boundUnpackBuf;
        boolean stickyUnpackBuf;
        int unpackRowLength;
        int unpackSkipRows;
        int unpackSkipPixels;
        int unpackAlignment = 4;
        int bindUnpackBufCalls;
        final List<int[]> observedUnpackOnTexImage = new ArrayList<int[]>();
        boolean indexedCapsSupported;
        int maxDrawBuffers;
        boolean[] indexedBlend = new boolean[0];
        boolean[] drawIndexedBlend;
        int scalarBlendToggleCalls;
        int indexedBlendToggleCalls;
        int indexedBlendQueryCalls;
        int failIndexedBlendQueryAt = -1;
        RuntimeException indexedBlendQueryFailure;
        int cullToggleCalls;
        volatile Thread expectedGlThread;
        volatile Thread wrongThreadGlCaller;

        private void recordGlThread() {
            Thread exp = expectedGlThread;
            if (exp != null && Thread.currentThread() != exp && wrongThreadGlCaller == null) {
                wrongThreadGlCaller = Thread.currentThread();
            }
        }

        void bindExternalTex(int unit, int texId, int w, int h) {
            boundTexByUnit.put(Integer.valueOf(unit), Integer.valueOf(texId));
            texDims.put(Integer.valueOf(texId), new int[] { w, h });
        }

        int boundTexAt(int unit) {
            Integer v = boundTexByUnit.get(Integer.valueOf(unit));
            return v != null ? v.intValue() : 0;
        }

        @Override
        public boolean hasExtendedGlOps() {
            return extendedEnabled;
        }

        @Override
        public void activeTexture(int textureUnit) {
            recordGlThread();
            super.activeTexture(textureUnit);
            activeTex = textureUnit;
        }

        @Override
        public void bindTexture2D(int texture) {
            super.bindTexture2D(texture);
            boundTexByUnit.put(Integer.valueOf(activeTex - ShaderGbufferBridge.GL_TEXTURE0), Integer.valueOf(texture));
        }

        @Override
        public int genTexture() {
            genTexCalls++;
            if (failGenTexOnCall == genTexCalls || nextTex <= 0) {
                return 0;
            }
            return nextTex++;
        }

        @Override
        public void deleteTexture(int texture) {
            deletedTextures.add(Integer.valueOf(texture));
        }

        @Override
        public void texImage2D(
                int target, int level, int internalFormat, int width, int height,
                int format, int type, ByteBuffer pixels) {
            recordGlThread();
            texImageCalls++;
            observedUnpackOnTexImage.add(new int[] {
                boundUnpackBuf, unpackRowLength, unpackSkipRows, unpackSkipPixels, unpackAlignment
            });
            if (failTexImageOnCall == texImageCalls) {
                throw new RuntimeException("simulated texImage2D failure");
            }
            lastTexImageDirect = pixels != null && pixels.isDirect();
            lastTexImageInternalFmt = internalFormat;
            int cur = boundTexAt(activeTex - ShaderGbufferBridge.GL_TEXTURE0);
            if (pixels != null) {
                byte[] copy = new byte[pixels.remaining()];
                ByteBuffer dup = pixels.duplicate();
                dup.get(copy);
                texPixels.put(Integer.valueOf(cur), copy);
            }
            texDims.put(Integer.valueOf(cur), new int[] { width, height });
        }

        @Override
        public void texParameteri(int target, int pname, int param) {
            int cur = boundTexAt(activeTex - ShaderGbufferBridge.GL_TEXTURE0);
            Map<Integer, Integer> map = texParams.get(Integer.valueOf(cur));
            if (map == null) {
                map = new HashMap<Integer, Integer>();
                texParams.put(Integer.valueOf(cur), map);
            }
            map.put(Integer.valueOf(pname), Integer.valueOf(param));
        }

        @Override
        public void pixelStorei(int pname, int param) {
            recordGlThread();
            pixelStoreCalls++;
            if (failPixelStoreRestoreOnCall == pixelStoreCalls) {
                throw new RuntimeException("simulated pixelStorei failure");
            }
            if (pname == ShaderGbufferBridge.GL_UNPACK_ROW_LENGTH) {
                unpackRowLength = param;
            } else if (pname == ShaderGbufferBridge.GL_UNPACK_SKIP_ROWS) {
                unpackSkipRows = param;
            } else if (pname == ShaderGbufferBridge.GL_UNPACK_SKIP_PIXELS) {
                unpackSkipPixels = param;
            } else if (pname == ShaderGbufferBridge.GL_UNPACK_ALIGNMENT) {
                unpackAlignment = param;
            }
        }

        @Override
        public int getTexLevelParameteri(int target, int level, int pname) {
            recordGlThread();
            texLevelQueries++;
            int cur = boundTexAt(activeTex - ShaderGbufferBridge.GL_TEXTURE0);
            int[] d = texDims.get(Integer.valueOf(cur));
            if (d == null) {
                return 0;
            }
            if (pname == ShaderGbufferBridge.GL_TEXTURE_WIDTH) {
                return d[0];
            }
            if (pname == ShaderGbufferBridge.GL_TEXTURE_HEIGHT) {
                return d[1];
            }
            return 0;
        }

        @Override
        public void uniform2i(int location, int v0, int v1) {
            ivec2UploadCount++;
            ivec2Uploads.put(Integer.valueOf(location), new int[] { v0, v1 });
        }

        @Override
        public void setGlCapEnabled(int cap, boolean enabled) {
            recordGlThread();
            if (cap == ShaderGbufferBridge.GL_CULL_FACE) {
                cullToggleCalls++;
                cullFaceEnabled = enabled;
            } else if (cap == ShaderGbufferBridge.GL_BLEND) {
                scalarBlendToggleCalls++;
                blendEnabled = enabled;
                Arrays.fill(indexedBlend, enabled);
            } else {
                super.setGlCapEnabled(cap, enabled);
            }
        }

        @Override
        public boolean isGlCapEnabled(int cap) {
            recordGlThread();
            if (cap == ShaderGbufferBridge.GL_CULL_FACE) {
                return cullFaceEnabled;
            }
            if (cap == ShaderGbufferBridge.GL_BLEND) {
                return indexedBlend.length > 0 ? indexedBlend[0] : blendEnabled;
            }
            return super.isGlCapEnabled(cap);
        }

        @Override
        public boolean supportsIndexedGlCaps() {
            return indexedCapsSupported;
        }

        @Override
        public boolean isGlCapEnabledIndexed(int cap, int index) {
            recordGlThread();
            if (!indexedCapsSupported) {
                throw new UnsupportedOperationException("indexed caps unsupported");
            }
            if (cap == ShaderGbufferBridge.GL_BLEND) {
                indexedBlendQueryCalls++;
                if (failIndexedBlendQueryAt >= 0 && index == failIndexedBlendQueryAt) {
                    throw indexedBlendQueryFailure != null
                            ? indexedBlendQueryFailure
                            : new IllegalStateException("glIsEnabledi failed at " + index);
                }
                return indexedBlend[index];
            }
            return false;
        }

        @Override
        public void setGlCapEnabledIndexed(int cap, int index, boolean enabled) {
            recordGlThread();
            if (!indexedCapsSupported) {
                throw new UnsupportedOperationException("indexed caps unsupported");
            }
            if (cap == ShaderGbufferBridge.GL_BLEND) {
                indexedBlendToggleCalls++;
                indexedBlend[index] = enabled;
                if (index == 0) {
                    blendEnabled = enabled;
                }
            }
        }

        @Override
        public int getGlInteger(int pname) {
            recordGlThread();
            if (pname == ShaderGbufferBridge.GL_ACTIVE_TEXTURE) {
                return activeTex;
            }
            if (pname == ShaderGbufferBridge.GL_TEXTURE_BINDING_2D) {
                return boundTexAt(activeTex - ShaderGbufferBridge.GL_TEXTURE0);
            }
            if (pname == ShaderGbufferBridge.GL_VERTEX_ARRAY_BINDING) {
                return boundVao;
            }
            if (pname == ShaderGbufferBridge.GL_ARRAY_BUFFER_BINDING) {
                return boundArrayBuf;
            }
            if (pname == ShaderGbufferBridge.GL_PIXEL_UNPACK_BUFFER_BINDING) {
                return boundUnpackBuf;
            }
            if (pname == ShaderGbufferBridge.GL_UNPACK_ROW_LENGTH) {
                return unpackRowLength;
            }
            if (pname == ShaderGbufferBridge.GL_UNPACK_SKIP_ROWS) {
                return unpackSkipRows;
            }
            if (pname == ShaderGbufferBridge.GL_UNPACK_SKIP_PIXELS) {
                return unpackSkipPixels;
            }
            if (pname == ShaderGbufferBridge.GL_UNPACK_ALIGNMENT) {
                return unpackAlignment;
            }
            if (pname == ShaderGbufferBridge.GL_MAX_DRAW_BUFFERS) {
                maxDrawBufferQueries++;
                return maxDrawBuffers;
            }
            return super.getGlInteger(pname);
        }

        @Override
        public int genVertexArray() {
            genVaoCalls++;
            if (nextVao <= 0) {
                return 0;
            }
            return nextVao++;
        }

        @Override
        public void deleteVertexArray(int vao) {
            deletedVaos.add(Integer.valueOf(vao));
        }

        @Override
        public void bindVertexArray(int vao) {
            boundVao = vao;
        }

        @Override
        public int genBuffer() {
            genVboCalls++;
            if (failGenVboOnCall == genVboCalls || nextVbo <= 0) {
                return 0;
            }
            return nextVbo++;
        }

        @Override
        public void deleteBuffer(int buffer) {
            deletedVbos.add(Integer.valueOf(buffer));
        }

        @Override
        public void bindBuffer(int target, int buffer) {
            recordGlThread();
            if (target == ShaderGbufferBridge.GL_ARRAY_BUFFER) {
                boundArrayBuf = buffer;
            } else if (target == ShaderGbufferBridge.GL_PIXEL_UNPACK_BUFFER) {
                bindUnpackBufCalls++;
                if (!stickyUnpackBuf) {
                    boundUnpackBuf = buffer;
                }
            }
        }

        @Override
        public void bufferData(int target, ByteBuffer data, int usage) {
            lastBufferDirect = data != null && data.isDirect();
            if (data != null) {
                byte[] copy = new byte[data.remaining()];
                data.duplicate().get(copy);
                lastVboBytes = copy;
            }
        }

        @Override
        public void drawArrays(int mode, int first, int count) {
            drawArraysCount++;
            lastDrawMode = mode;
            lastDrawCount = count;
            drawProgram = boundProgram;
            drawDepthMask = depthMask;
            drawCullFace = cullFaceEnabled;
            drawBlend = indexedBlend.length > 0 ? indexedBlend[0] : blendEnabled;
            drawIndexedBlend = indexedBlend.length > 0 ? indexedBlend.clone() : null;
            drawVao = boundVao;
            if (renderStageUniformLoc >= 0) {
                Integer rs = intUploads.get(Integer.valueOf(renderStageUniformLoc));
                drawRenderStage = rs != null ? rs.intValue() : -1;
            }
            if (failDrawArrays) {
                throw new RuntimeException("simulated drawArrays failure");
            }
        }
    }

    public static final class FakeLwjgl3Aux {
        static int activeTex = ShaderGbufferBridge.GL_TEXTURE0;
        static int nextTex = 30;
        static int nextVao = 40;
        static int nextBuf = 50;
        static int deletedTex;
        static int deletedVao;
        static int deletedBuf;
        static int lastUni2iLoc;
        static int lastUni2i0;
        static int lastUni2i1;
        static int lastTexImgW;
        static int lastTexImgFmt;
        static int lastTexParam;
        static int drawCalls;
        static boolean lastDepthMask = true;
        static int lastPixelStorePname;
        static int lastPixelStoreParam;
        static int lastBindBufTarget;
        static int lastBindBuf;
        static int lastAttrIdx = -1;
        static final float[] lastAttr = new float[4];
        static final boolean[] idxBlend = new boolean[4];

        static void reset() {
            activeTex = ShaderGbufferBridge.GL_TEXTURE0;
            nextTex = 30; nextVao = 40; nextBuf = 50;
            deletedTex = 0; deletedVao = 0; deletedBuf = 0;
            lastUni2iLoc = -1; lastUni2i0 = 0; lastUni2i1 = 0;
            lastTexImgW = 0; lastTexImgFmt = 0; lastTexParam = 0;
            drawCalls = 0; lastDepthMask = true;
            lastPixelStorePname = 0; lastPixelStoreParam = 0;
            lastBindBufTarget = 0; lastBindBuf = 0;
            lastAttrIdx = -1; Arrays.fill(lastAttr, 0.0f);
            Arrays.fill(idxBlend, false);
        }

        public static void glBindFramebuffer(int t, int f) { }
        public static void glBlitFramebuffer(int a, int b, int c, int d, int e, int f, int g, int h, int m, int fl) { }
        public static void glDrawBuffers(int[] b) { }
        public static void glUseProgram(int p) { }
        public static void glViewport(int x, int y, int w, int h) { }
        public static void glActiveTexture(int u) { activeTex = u; }
        public static void glBindTexture(int t, int tex) { }
        public static int glGetInteger(int p) { return p == ShaderGbufferBridge.GL_ACTIVE_TEXTURE ? activeTex : 0; }
        public static void glGetIntegerv(int p, int[] o) { }
        public static void glClear(int m) { }
        public static void glDepthMask(boolean f) { lastDepthMask = f; }
        public static boolean glGetBoolean(int p) { return lastDepthMask; }
        public static int glGenTextures() { return nextTex++; }
        public static void glDeleteTextures(int t) { deletedTex = t; }
        public static void glTexImage2D(int t, int l, int inf, int w, int h, int b, int f, int ty, ByteBuffer px) {
            lastTexImgW = w;
            lastTexImgFmt = inf;
        }
        public static void glTexParameteri(int t, int p, int v) { lastTexParam = v; }
        public static void glPixelStorei(int p, int v) { lastPixelStorePname = p; lastPixelStoreParam = v; }
        public static void glGetTexLevelParameteriv(int t, int l, int p, int[] out) {
            out[0] = (p == ShaderGbufferBridge.GL_TEXTURE_WIDTH) ? 1024 : 512;
        }
        public static void glUniform2i(int loc, int v0, int v1) {
            lastUni2iLoc = loc; lastUni2i0 = v0; lastUni2i1 = v1;
        }
        public static int glGenVertexArrays() { return nextVao++; }
        public static void glDeleteVertexArrays(int v) { deletedVao = v; }
        public static void glBindVertexArray(int v) { }
        public static int glGenBuffers() { return nextBuf++; }
        public static void glDeleteBuffers(int b) { deletedBuf = b; }
        public static void glBindBuffer(int t, int b) { lastBindBufTarget = t; lastBindBuf = b; }
        public static void glBufferData(int t, ByteBuffer d, int u) { }
        public static void glEnableVertexAttribArray(int i) { }
        public static void glVertexAttribPointer(int i, int s, int t, boolean n, int st, long o) { }
        public static void glVertexAttrib4f(int i, float x, float y, float z, float w) {
            lastAttrIdx = i; lastAttr[0] = x; lastAttr[1] = y; lastAttr[2] = z; lastAttr[3] = w;
        }
        public static void glDrawArrays(int m, int f, int c) { drawCalls++; }
        public static boolean glIsEnabledi(int cap, int idx) { return idxBlend[idx]; }
        public static void glEnablei(int cap, int idx) { idxBlend[idx] = true; }
        public static void glDisablei(int cap, int idx) { idxBlend[idx] = false; }
    }

    public static final class FakeAuxCaps {
        public boolean OpenGL30;
        public boolean GL_EXT_draw_buffers2;
        static FakeAuxCaps current;
        public static FakeAuxCaps getCapabilities() { return current; }
    }

    public static final class FakeLwjgl2Aux {
        static int activeTex = ShaderGbufferBridge.GL_TEXTURE0 + 1;
        static int nextTex = 60;
        static int deletedTex;
        static int lastUni2i0;
        static int lastUni2i1;
        static int lastPixelStorePname;
        static int lastPixelStoreParam;
        static int lastBindBufTarget;
        static int lastBindBuf;
        static int lastAttrIdx = -1;
        static final float[] lastAttr = new float[4];
        static final boolean[] extIdxBlend = new boolean[4];

        static void reset() {
            activeTex = ShaderGbufferBridge.GL_TEXTURE0 + 1;
            nextTex = 60; deletedTex = 0; lastUni2i0 = 0; lastUni2i1 = 0;
            lastPixelStorePname = 0; lastPixelStoreParam = 0;
            lastBindBufTarget = 0; lastBindBuf = 0;
            lastAttrIdx = -1; Arrays.fill(lastAttr, 0.0f);
            Arrays.fill(extIdxBlend, false);
        }

        public static void glDrawBuffers(IntBuffer b) { }
        public static void glUseProgram(int p) { }
        public static void glViewport(int x, int y, int w, int h) { }
        public static void glActiveTexture(int u) { activeTex = u; }
        public static void glBindTexture(int t, int tex) { }
        public static int glGetInteger(int p) { return p == ShaderGbufferBridge.GL_ACTIVE_TEXTURE ? activeTex : 0; }
        public static void glGetInteger(int p, IntBuffer o) { }
        public static int glGenTextures() { return nextTex++; }
        public static void glDeleteTextures(int t) { deletedTex = t; }
        public static void glTexImage2D(int t, int l, int inf, int w, int h, int b, int f, int ty, ByteBuffer px) { }
        public static void glTexParameteri(int t, int p, int v) { }
        public static int glGetTexLevelParameteri(int t, int l, int p) {
            return (p == ShaderGbufferBridge.GL_TEXTURE_WIDTH) ? 512 : 256;
        }
        public static void glUniform2i(int loc, int v0, int v1) { lastUni2i0 = v0; lastUni2i1 = v1; }
        public static void glPixelStorei(int p, int v) { lastPixelStorePname = p; lastPixelStoreParam = v; }
        public static void glBindBuffer(int t, int b) { lastBindBufTarget = t; lastBindBuf = b; }
        public static void glVertexAttrib4f(int i, float x, float y, float z, float w) {
            lastAttrIdx = i; lastAttr[0] = x; lastAttr[1] = y; lastAttr[2] = z; lastAttr[3] = w;
        }
        public static boolean glIsEnabledIndexedEXT(int cap, int idx) { return extIdxBlend[idx]; }
        public static void glEnableIndexedEXT(int cap, int idx) { extIdxBlend[idx] = true; }
        public static void glDisableIndexedEXT(int cap, int idx) { extIdxBlend[idx] = false; }
    }

    private static void testDefaultPbrFallbackTexturesAndActiveUnitRestore() {
        checkEq(3, ShaderGbufferBridge.DEFAULT_NORMAL_TEX_UNIT, "DEFAULT_NORMAL_TEX_UNIT is 3");
        checkEq(31, ShaderGbufferBridge.DEFAULT_SPECULAR_TEX_UNIT, "DEFAULT_SPECULAR_TEX_UNIT is 31");

        PbrAtlasSkyGl gl = new PbrAtlasSkyGl();
        gl.bindExternalTex(0, 77, 1024, 1024);
        gl.activeTex = ShaderGbufferBridge.GL_TEXTURE0 + 2;
        gl.setUniformLocation(104, "normals", 40);
        gl.setUniformLocation(104, "specular", 41);

        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setDrawScopedSwap(false);
        bridge.configureFramebuffers(10, 0, 0, 1024);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
        bridge.setEnabled(true);

        checkEq(0, bridge.getOwnedDefaultNormalTex(), "no default normal tex before first bind");
        checkEq(0, bridge.getOwnedDefaultSpecularTex(), "no default specular tex before first bind");

        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        checkEq(2, gl.genTexCalls, "two default PBR textures allocated lazily");
        int nTex = bridge.getOwnedDefaultNormalTex();
        int sTex = bridge.getOwnedDefaultSpecularTex();
        check(nTex == 500 && sTex == 501, "owned PBR texture IDs cached");
        check(gl.lastTexImageDirect, "texImage2D received direct ByteBuffer");
        checkEq(ShaderGbufferBridge.GL_RGBA8, gl.lastTexImageInternalFmt, "GL_RGBA8 internal format");
        byte[] nPx = gl.texPixels.get(Integer.valueOf(nTex));
        byte[] sPx = gl.texPixels.get(Integer.valueOf(sTex));
        checkEq((byte) 128, nPx[0], "default normal R=128");
        checkEq((byte) 128, nPx[1], "default normal G=128");
        checkEq((byte) 255, nPx[2], "default normal B=255");
        checkEq((byte) 255, nPx[3], "default normal A=255");
        checkEq((byte) 0, sPx[0], "default specular R=0");
        checkEq((byte) 0, sPx[1], "default specular G=0");
        checkEq((byte) 0, sPx[2], "default specular B=0");
        checkEq((byte) 0, sPx[3], "default specular A=0");
        checkEq(ShaderGbufferBridge.GL_NEAREST,
                gl.texParams.get(Integer.valueOf(nTex)).get(Integer.valueOf(ShaderGbufferBridge.GL_TEXTURE_MIN_FILTER)).intValue(),
                "default normal min filter NEAREST");
        checkEq(ShaderGbufferBridge.GL_CLAMP_TO_EDGE,
                gl.texParams.get(Integer.valueOf(nTex)).get(Integer.valueOf(ShaderGbufferBridge.GL_TEXTURE_WRAP_S)).intValue(),
                "default normal wrap S CLAMP_TO_EDGE");
        checkEq(0,
                gl.texParams.get(Integer.valueOf(nTex)).get(Integer.valueOf(ShaderGbufferBridge.GL_TEXTURE_MAX_LEVEL)).intValue(),
                "default normal max level 0");
        checkEq(nTex, gl.boundTexAt(ShaderGbufferBridge.DEFAULT_NORMAL_TEX_UNIT), "normal tex bound on unit 3");
        checkEq(sTex, gl.boundTexAt(ShaderGbufferBridge.DEFAULT_SPECULAR_TEX_UNIT), "specular tex bound on unit 31");
        checkEq(77, gl.boundTexAt(0), "unit 0 albedo untouched");
        checkEq(ShaderGbufferBridge.DEFAULT_NORMAL_TEX_UNIT, gl.intUploads.get(Integer.valueOf(40)).intValue(), "normals uniform -> 3");
        checkEq(ShaderGbufferBridge.DEFAULT_SPECULAR_TEX_UNIT, gl.intUploads.get(Integer.valueOf(41)).intValue(), "specular uniform -> 31");
        checkEq(ShaderGbufferBridge.GL_TEXTURE0 + 2, gl.activeTex, "GL_ACTIVE_TEXTURE restored after PBR bind");
        bridge.endStage();
        bridge.endFrame();

        // Draw-scoped mode reuses existing textures and restores GL_ACTIVE_TEXTURE.
        gl.intUploads.clear();
        gl.boundTexByUnit.put(Integer.valueOf(3), Integer.valueOf(0));
        gl.boundTexByUnit.put(Integer.valueOf(31), Integer.valueOf(0));
        gl.activeTex = ShaderGbufferBridge.GL_TEXTURE0 + 1;
        bridge.setDrawScopedSwap(true);
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        bridge.onBeforeDraw();
        checkEq(2, gl.genTexCalls, "PBR textures reused in draw-scoped mode");
        checkEq(nTex, gl.boundTexAt(3), "normal tex rebound on unit 3");
        checkEq(sTex, gl.boundTexAt(31), "specular tex rebound on unit 31");
        checkEq(3, gl.intUploads.get(Integer.valueOf(40)).intValue(), "draw-scoped normals -> 3");
        checkEq(31, gl.intUploads.get(Integer.valueOf(41)).intValue(), "draw-scoped specular -> 31");
        checkEq(ShaderGbufferBridge.GL_TEXTURE0 + 1, gl.activeTex, "GL_ACTIVE_TEXTURE restored in draw-scoped mode");
        bridge.onAfterDraw();
        bridge.endStage();
        bridge.endFrame();

        // releaseGlResources deletes both textures once and is idempotent.
        bridge.releaseGlResources();
        checkEq(0, bridge.getOwnedDefaultNormalTex(), "normal tex cleared after release");
        checkEq(0, bridge.getOwnedDefaultSpecularTex(), "specular tex cleared after release");
        checkEq(2, gl.deletedTextures.size(), "both PBR textures deleted");
        bridge.releaseGlResources();
        checkEq(2, gl.deletedTextures.size(), "second release is idempotent");

        // Unsupported genTexture() fails once without spamming or issuing uniform1i.
        PbrAtlasSkyGl noGen = new PbrAtlasSkyGl();
        noGen.nextTex = 0;
        noGen.setUniformLocation(104, "specular", 41);
        ShaderGbufferBridge noGenBridge = new ShaderGbufferBridge(noGen);
        noGenBridge.setDrawScopedSwap(false);
        noGenBridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
        noGenBridge.setEnabled(true);
        noGenBridge.beginFrame();
        noGenBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        noGenBridge.endStage();
        noGenBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        noGenBridge.endStage();
        noGenBridge.endFrame();
        checkEq(1, noGen.genTexCalls, "genTexture not spammed after returning 0");
        check(!noGen.intUploads.containsKey(Integer.valueOf(41)), "no specular uniform upload without texture");

        // Partial allocation failure cleans up the first texture and restores active unit.
        PbrAtlasSkyGl failSecond = new PbrAtlasSkyGl();
        failSecond.failTexImageOnCall = 2;
        failSecond.activeTex = ShaderGbufferBridge.GL_TEXTURE0 + 2;
        failSecond.setUniformLocation(104, "normals", 40);
        ShaderGbufferBridge failBridge = new ShaderGbufferBridge(failSecond);
        failBridge.setDrawScopedSwap(false);
        failBridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
        failBridge.setEnabled(true);
        failBridge.beginFrame();
        failBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        failBridge.endStage();
        failBridge.endFrame();
        checkEq(0, failBridge.getOwnedDefaultNormalTex(), "failed pair leaves normal tex 0");
        checkEq(0, failBridge.getOwnedDefaultSpecularTex(), "failed pair leaves specular tex 0");
        checkEq(2, failSecond.deletedTextures.size(), "both partial textures deleted on throw");
        checkEq(ShaderGbufferBridge.GL_TEXTURE0 + 2, failSecond.activeTex, "active unit restored on throw");
    }

    private static void testAtlasSizeUniformCachingAndEntityThreshold() {
        PbrAtlasSkyGl gl = new PbrAtlasSkyGl();
        gl.setUniformLocation(104, "atlasSize", 60);
        gl.setUniformLocation(105, "atlasSize", 61);
        gl.bindExternalTex(0, 11, 1024, 1024);
        gl.activeTex = ShaderGbufferBridge.GL_TEXTURE0 + 2;

        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setDrawScopedSwap(false);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES, 105);
        bridge.setEnabled(true);

        // Legacy mode: 1024x1024 block atlas -> (1024, 1024), active texture restored.
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        int[] got = gl.ivec2Uploads.get(Integer.valueOf(60));
        checkEq(1024, got[0], "legacy atlasSize.x=1024");
        checkEq(1024, got[1], "legacy atlasSize.y=1024");
        checkEq(2, gl.texLevelQueries, "queried width and height once");
        checkEq(ShaderGbufferBridge.GL_TEXTURE0 + 2, gl.activeTex, "active unit restored after atlas query");
        bridge.endStage();
        bridge.endFrame();

        // Draw-scoped mode: draw 1 uses cached 1024x1024 (0 new queries), draw 2 swaps only unit 0 to 64x64 mob skin.
        bridge.setDrawScopedSwap(true);
        gl.ivec2UploadCount = 0;
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES);
        bridge.onBeforeDraw();
        got = gl.ivec2Uploads.get(Integer.valueOf(61));
        checkEq(1024, got[0], "draw-scoped item atlasSize.x=1024");
        checkEq(2, gl.texLevelQueries, "1024x1024 served from texture dimension cache");
        checkEq(1, gl.ivec2UploadCount, "uploaded once for item");
        bridge.onAfterDraw();

        // Same texture, dirty == 0 -> skipped upload.
        bridge.onBeforeDraw();
        checkEq(1, gl.ivec2UploadCount, "unchanged atlas skips redundant uniform2i");
        bridge.onAfterDraw();

        // Swap to 64x64 mob skin with dirty == 0 -> (0, 0).
        gl.bindExternalTex(0, 12, 64, 64);
        bridge.onBeforeDraw();
        got = gl.ivec2Uploads.get(Integer.valueOf(61));
        checkEq(0, got[0], "64x64 mob skin atlasSize.x=0");
        checkEq(0, got[1], "64x64 mob skin atlasSize.y=0");
        checkEq(4, gl.texLevelQueries, "queried mob skin once");
        checkEq(2, gl.ivec2UploadCount, "uploaded (0, 0) on mob skin swap");
        bridge.onAfterDraw();

        // Threshold check: 255x256 -> (0, 0), 256x128 -> (256, 128).
        gl.bindExternalTex(0, 13, 255, 256);
        bridge.onBeforeDraw();
        checkEq(0, gl.ivec2Uploads.get(Integer.valueOf(61))[0], "255 width -> 0");
        bridge.onAfterDraw();
        gl.bindExternalTex(0, 14, 256, 128);
        bridge.onBeforeDraw();
        got = gl.ivec2Uploads.get(Integer.valueOf(61));
        checkEq(256, got[0], "256 width -> 256");
        checkEq(128, got[1], "256x128 height -> 128");
        bridge.onAfterDraw();

        // Swap back to cached 1024x1024 -> 0 new getTexLevelParameteri queries.
        int qBefore = gl.texLevelQueries;
        gl.bindExternalTex(0, 11, 1024, 1024);
        bridge.onBeforeDraw();
        checkEq(1024, gl.ivec2Uploads.get(Integer.valueOf(61))[0], "back to 1024 from cache");
        checkEq(qBefore, gl.texLevelQueries, "cache hit on swap back");
        bridge.onAfterDraw();
        bridge.endStage();
        bridge.endFrame();

        // invalidateAllPackCaches clears cached dimensions for recycled texture ID 11.
        bridge.invalidateAllPackCaches();
        gl.bindExternalTex(0, 11, 2048, 1024);
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        bridge.onBeforeDraw();
        got = gl.ivec2Uploads.get(Integer.valueOf(60));
        checkEq(2048, got[0], "recycled texture re-queried after invalidateAllPackCaches");
        checkEq(1024, got[1], "recycled texture height=1024");
        checkEq(qBefore + 2, gl.texLevelQueries, "re-queried width and height after invalidation");
        bridge.onAfterDraw();
        bridge.endStage();
        bridge.endFrame();
    }

    private static void testSkyVoidSkirtDrawOnceStateRestoreAndRelease() {
        PbrAtlasSkyGl gl = new PbrAtlasSkyGl();
        gl.setUniformLocation(11, "ModelViewMat", 1);
        gl.setUniformLocation(11, "ProjMat", 2);
        gl.setUniformLocation(101, "renderStage", 50);
        gl.renderStageUniformLoc = 50;
        gl.depthMask = true;
        gl.cullFaceEnabled = true;
        gl.blendEnabled = true;
        gl.boundVao = 99;
        gl.boundArrayBuf = 88;
        gl.boundProgram = 11;

        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setDrawScopedSwap(true);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, 101);
        bridge.setEnabled(true);

        boolean prevDrawSwapped = MarrowBridge.gbufferDrawSwapped;
        try {
            bridge.beginFrame();
            bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
            bridge.interceptUseProgram(11);
            float[] id = new float[16];
            ShaderGbufferBridge.setIdentity4x4(id);
            bridge.onGlUniformMatrix4fv(1, false, FloatBuffer.wrap(id));
            bridge.onGlUniformMatrix4fv(2, false, FloatBuffer.wrap(id));
            bridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_SKY);

            bridge.onBeforeDraw();
            checkEq(0, gl.drawArraysCount, "void skirt not drawn before sky disc completes");
            bridge.onAfterDraw();
            checkEq(1, gl.drawArraysCount, "void skirt drawn once on onAfterDraw");
            checkEq(ShaderGbufferBridge.GL_TRIANGLES, gl.lastDrawMode, "GL_TRIANGLES mode");
            checkEq(72, gl.lastDrawCount, "72 vertices (8 skirt quads + 8 cap tris)");
            checkEq(101, gl.drawProgram, "drawn with active gbuffers_skybasic program");
            checkEq(11, gl.boundProgram, "vanilla program restored after void skirt draw");
            checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_VOID, gl.drawRenderStage, "renderStage was VOID during draw");
            checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_SKY, gl.intUploads.get(Integer.valueOf(50)).intValue(), "renderStage restored to SKY");
            check(!gl.drawDepthMask, "depthMask was false during void skirt draw");
            check(!gl.drawCullFace, "GL_CULL_FACE was disabled during void skirt draw");
            check(!gl.drawBlend, "GL_BLEND was disabled during void skirt draw");
            check(gl.depthMask, "depthMask restored");
            check(gl.cullFaceEnabled, "GL_CULL_FACE restored");
            check(gl.blendEnabled, "GL_BLEND restored");
            checkEq(99, gl.boundVao, "previous VAO restored");
            checkEq(88, gl.boundArrayBuf, "previous ARRAY_BUFFER restored");
            checkEq(700, bridge.getOwnedSkyVoidVao(), "VAO cached");
            checkEq(800, bridge.getOwnedSkyVoidVbo(), "VBO cached");
            checkEq(700, gl.drawVao, "bound owned VAO during draw");
            check(gl.lastBufferDirect && gl.lastVboBytes.length == 72 * 7 * 4, "VBO is direct 2016-byte buffer");
            FloatBuffer fb = ByteBuffer.wrap(gl.lastVboBytes).order(ByteOrder.nativeOrder()).asFloatBuffer();
            for (int v = 0; v < 72; v++) {
                float x = fb.get(); float y = fb.get(); float z = fb.get();
                float r = fb.get(); float g = fb.get(); float b = fb.get(); float a = fb.get();
                check(Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z), "finite vertex pos");
                check(r == 0.0f && g == 0.0f && b == 0.0f && a == 1.0f, "vertex color (0,0,0,1)");
            }

            // Second sky draw in same frame skips duplicate void skirt.
            bridge.onBeforeDraw();
            bridge.onAfterDraw();
            checkEq(1, gl.drawArraysCount, "void skirt skipped on second draw in same frame");
            bridge.endStage();
            bridge.endFrame();

            // Next frame draws once reusing the cached VAO/VBO.
            bridge.beginFrame();
            bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
            bridge.interceptUseProgram(11);
            bridge.onGlUniformMatrix4fv(1, false, FloatBuffer.wrap(id));
            bridge.onGlUniformMatrix4fv(2, false, FloatBuffer.wrap(id));
            bridge.onBeforeDraw();
            bridge.onAfterDraw();
            checkEq(2, gl.drawArraysCount, "void skirt drawn once on frame 2");
            checkEq(1, gl.genVaoCalls, "VAO reused across frames");
            checkEq(1, gl.genVboCalls, "VBO reused across frames");
            bridge.endStage();
            bridge.endFrame();

            // Legacy mode draws on endStage before restoring vanilla program.
            bridge.setDrawScopedSwap(false);
            bridge.beginFrame();
            bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
            checkEq(2, gl.drawArraysCount, "legacy mode waits for endStage");
            bridge.endStage();
            checkEq(3, gl.drawArraysCount, "legacy mode draws void skirt in endStage");
            checkEq(101, gl.drawProgram, "legacy draw used gbuffers_skybasic");
            bridge.endFrame();

            // Release deletes VAO and VBO once and is idempotent.
            bridge.releaseGlResources();
            checkEq(0, bridge.getOwnedSkyVoidVao(), "VAO cleared on release");
            checkEq(0, bridge.getOwnedSkyVoidVbo(), "VBO cleared on release");
            checkEq(1, gl.deletedVaos.size(), "VAO deleted once");
            checkEq(1, gl.deletedVbos.size(), "VBO deleted once");
            bridge.releaseGlResources();
            checkEq(1, gl.deletedVaos.size(), "VAO release idempotent");
        } finally {
            MarrowBridge.setGbufferDrawSwapped(prevDrawSwapped);
        }

        // Without extended GL ops, void skirt does not allocate or draw (avoids writing depth without depthMask).
        PbrAtlasSkyGl noExt = new PbrAtlasSkyGl();
        noExt.extendedEnabled = false;
        ShaderGbufferBridge noExtBridge = new ShaderGbufferBridge(noExt);
        noExtBridge.setDrawScopedSwap(false);
        noExtBridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, 101);
        noExtBridge.setEnabled(true);
        noExtBridge.beginFrame();
        noExtBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        noExtBridge.endStage();
        noExtBridge.endFrame();
        checkEq(0, noExt.genVaoCalls, "no VAO without extended GL ops");
        checkEq(0, noExt.drawArraysCount, "no draw without extended GL ops");
    }

    private static void testStageAlphaTestRefLiveOverridePreservation() {
        PbrAtlasSkyGl gl = new PbrAtlasSkyGl();
        gl.setUniformLocation(115, "alphaTestRef", 70);
        gl.setUniformLocation(123, "alphaTestRef", 71);
        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setDrawScopedSwap(false);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_DAMAGEDBLOCK, 115);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, 123);
        bridge.setEnabled(true);

        float[] refs = new float[ShaderGbufferBridge.STAGE_TABLE_SIZE];
        Arrays.fill(refs, Float.NaN);
        refs[ShaderGbufferBridge.STAGE_GBUFFERS_DAMAGEDBLOCK] = 0.004f;
        refs[ShaderGbufferBridge.STAGE_GBUFFERS_WATER] = 0.0001f;
        bridge.setStageAlphaTestRefs(refs);
        checkNear(0.004f, bridge.getStageAlphaTestRef(ShaderGbufferBridge.STAGE_GBUFFERS_DAMAGEDBLOCK), 1.0e-6f, "getter damagedblock");

        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_DAMAGEDBLOCK);
        checkNear(0.004f, gl.floatUploads.get(Integer.valueOf(70)).floatValue(), 1.0e-6f, "damagedblock uses 0.004 override");

        // Live setAlphaTestRef(0.1f) must NOT overwrite active stage's explicit 0.004f override.
        bridge.setAlphaTestRef(0.1f);
        checkNear(0.1f, bridge.getAlphaTestRef(), 0.0f, "uniforms default updated to 0.1");
        checkNear(0.004f, gl.floatUploads.get(Integer.valueOf(70)).floatValue(), 1.0e-6f, "live override preserved over 0.1 default");

        // Updating active stage override uploads immediately in legacy mode.
        bridge.setStageAlphaTestRef(ShaderGbufferBridge.STAGE_GBUFFERS_DAMAGEDBLOCK, 0.2f);
        checkNear(0.2f, gl.floatUploads.get(Integer.valueOf(70)).floatValue(), 1.0e-6f, "live setStageAlphaTestRef uploaded");

        // Clearing overrides falls back to 0.1 default immediately.
        bridge.clearStageAlphaTestRefs();
        check(Float.isNaN(bridge.getStageAlphaTestRef(ShaderGbufferBridge.STAGE_GBUFFERS_DAMAGEDBLOCK)), "cleared override is NaN");
        checkNear(0.1f, gl.floatUploads.get(Integer.valueOf(70)).floatValue(), 1.0e-6f, "fallback to 0.1 after clear");
        bridge.endStage();
        bridge.endFrame();

        // Draw-scoped mode also preserves 0.0001 on water over setAlphaTestRef(0.0f).
        bridge.setDrawScopedSwap(true);
        bridge.setStageAlphaTestRefs(refs);
        bridge.setAlphaTestRef(0.0f);
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
        bridge.onBeforeDraw();
        checkNear(0.0001f, gl.floatUploads.get(Integer.valueOf(71)).floatValue(), 1.0e-7f, "draw-scoped water preserves 0.0001");
        bridge.onAfterDraw();
        bridge.endStage();
        bridge.endFrame();
    }

    private static void testLwjgl3AndLwjgl2AuxBindings() {
        HostDiagRing diag = new HostDiagRing();
        FakeLwjgl3Aux.reset();
        Lwjgl3GlCallbacks cb3 = Lwjgl3GlCallbacks.bindFromClasses(
                FakeLwjgl3Aux.class, FakeLwjgl3Aux.class, FakeLwjgl3Aux.class,
                FakeLwjgl3Aux.class, FakeLwjgl3Aux.class, null, diag);
        check(cb3 != null, "LWJGL3 aux bound");
        int t3 = cb3.genTexture();
        checkEq(30, t3, "LWJGL3 genTexture");
        ByteBuffer px = ByteBuffer.allocateDirect(4);
        cb3.texImage2D(ShaderGbufferBridge.GL_TEXTURE_2D, 0, ShaderGbufferBridge.GL_RGBA8, 1, 1,
                ShaderGbufferBridge.GL_RGBA, ShaderGbufferBridge.GL_UNSIGNED_BYTE, px);
        checkEq(1, FakeLwjgl3Aux.lastTexImgW, "LWJGL3 texImage2D width");
        checkEq(ShaderGbufferBridge.GL_RGBA8, FakeLwjgl3Aux.lastTexImgFmt, "LWJGL3 texImage2D format");
        cb3.texParameteri(ShaderGbufferBridge.GL_TEXTURE_2D, ShaderGbufferBridge.GL_TEXTURE_MIN_FILTER, ShaderGbufferBridge.GL_NEAREST);
        checkEq(ShaderGbufferBridge.GL_NEAREST, FakeLwjgl3Aux.lastTexParam, "LWJGL3 texParameteri");
        checkEq(1024, cb3.getTexLevelParameteri(ShaderGbufferBridge.GL_TEXTURE_2D, 0, ShaderGbufferBridge.GL_TEXTURE_WIDTH), "LWJGL3 getTexLevelParameteriv width fallback");
        checkEq(512, cb3.getTexLevelParameteri(ShaderGbufferBridge.GL_TEXTURE_2D, 0, ShaderGbufferBridge.GL_TEXTURE_HEIGHT), "LWJGL3 getTexLevelParameteriv height fallback");
        cb3.uniform2i(9, 1024, 512);
        checkEq(9, FakeLwjgl3Aux.lastUni2iLoc, "LWJGL3 uniform2i loc");
        checkEq(1024, FakeLwjgl3Aux.lastUni2i0, "LWJGL3 uniform2i v0");
        checkEq(512, FakeLwjgl3Aux.lastUni2i1, "LWJGL3 uniform2i v1");
        cb3.deleteTexture(t3);
        checkEq(30, FakeLwjgl3Aux.deletedTex, "LWJGL3 deleteTexture");
        int vao3 = cb3.genVertexArray();
        int vbo3 = cb3.genBuffer();
        checkEq(40, vao3, "LWJGL3 genVertexArray");
        checkEq(50, vbo3, "LWJGL3 genBuffer");
        cb3.bindVertexArray(vao3);
        cb3.bindBuffer(ShaderGbufferBridge.GL_ARRAY_BUFFER, vbo3);
        checkEq(ShaderGbufferBridge.GL_ARRAY_BUFFER, FakeLwjgl3Aux.lastBindBufTarget, "LWJGL3 bindBuffer target");
        checkEq(vbo3, FakeLwjgl3Aux.lastBindBuf, "LWJGL3 bindBuffer id");
        cb3.pixelStorei(ShaderGbufferBridge.GL_UNPACK_ROW_LENGTH, 128);
        checkEq(ShaderGbufferBridge.GL_UNPACK_ROW_LENGTH, FakeLwjgl3Aux.lastPixelStorePname, "LWJGL3 pixelStorei pname");
        checkEq(128, FakeLwjgl3Aux.lastPixelStoreParam, "LWJGL3 pixelStorei param");
        check(cb3.supportsIndexedGlCaps(), "LWJGL3 ungated indexed caps supported");
        cb3.setGlCapEnabledIndexed(ShaderGbufferBridge.GL_BLEND, 2, true);
        check(cb3.isGlCapEnabledIndexed(ShaderGbufferBridge.GL_BLEND, 2), "LWJGL3 enablei/isEnabledi");
        cb3.setGlCapEnabledIndexed(ShaderGbufferBridge.GL_BLEND, 2, false);
        check(!cb3.isGlCapEnabledIndexed(ShaderGbufferBridge.GL_BLEND, 2), "LWJGL3 disablei/isEnabledi");
        cb3.bufferData(ShaderGbufferBridge.GL_ARRAY_BUFFER, px, ShaderGbufferBridge.GL_STATIC_DRAW);
        cb3.enableVertexAttribArray(0);
        cb3.vertexAttribPointer(0, 3, ShaderGbufferBridge.GL_FLOAT, false, 28, 0L);
        cb3.vertexAttrib4f(ShaderGbufferBridge.ATTR_LOC_MC_ENTITY, 32000.0f, 0.0f, 0.0f, 0.0f);
        checkEq(ShaderGbufferBridge.ATTR_LOC_MC_ENTITY, FakeLwjgl3Aux.lastAttrIdx, "LWJGL3 vertexAttrib4f index");
        checkNear(32000.0f, FakeLwjgl3Aux.lastAttr[0], 0.0f, "LWJGL3 vertexAttrib4f x");
        cb3.drawArrays(ShaderGbufferBridge.GL_TRIANGLES, 0, 72);
        checkEq(1, FakeLwjgl3Aux.drawCalls, "LWJGL3 drawArrays");
        cb3.deleteVertexArray(vao3);
        cb3.deleteBuffer(vbo3);
        checkEq(40, FakeLwjgl3Aux.deletedVao, "LWJGL3 deleteVertexArray");
        checkEq(50, FakeLwjgl3Aux.deletedBuf, "LWJGL3 deleteBuffer");

        FakeAuxCaps.current = new FakeAuxCaps();
        Lwjgl3GlCallbacks cb3Gated = Lwjgl3GlCallbacks.bindFromClasses(
                FakeLwjgl3Aux.class, FakeLwjgl3Aux.class, FakeLwjgl3Aux.class,
                FakeLwjgl3Aux.class, FakeLwjgl3Aux.class, FakeAuxCaps.class, null, diag);
        try {
            check(cb3Gated != null && !cb3Gated.supportsIndexedGlCaps(), "LWJGL3 gated indexed caps off when OpenGL30 false");
            FakeAuxCaps.current.OpenGL30 = true;
            check(cb3Gated.supportsIndexedGlCaps(), "LWJGL3 gated indexed caps on when OpenGL30 true");
            FakeAuxCaps.current = null;
            check(!cb3Gated.supportsIndexedGlCaps(), "LWJGL3 gated indexed caps off when capabilities null");
        } finally {
            FakeAuxCaps.current = null;
        }

        FakeLwjgl2Aux.reset();
        Lwjgl2GlCallbacks cb2 = Lwjgl2GlCallbacks.bindFromClasses(
                FakeLwjgl2Aux.class, FakeLwjgl2Aux.class, FakeLwjgl2Aux.class,
                FakeLwjgl2Aux.class, null, FakeLwjgl2Ext.class, FakeLwjgl2Ext.class,
                FakeLwjgl2Aux.class, FakeAuxCaps.class, diag);
        try {
            check(cb2 != null, "LWJGL2 aux bound");
            checkEq(ShaderGbufferBridge.GL_TEXTURE0 + 1, cb2.getGlInteger(ShaderGbufferBridge.GL_ACTIVE_TEXTURE), "LWJGL2 getGlInteger");
            int t2 = cb2.genTexture();
            checkEq(60, t2, "LWJGL2 genTexture");
            checkEq(512, cb2.getTexLevelParameteri(ShaderGbufferBridge.GL_TEXTURE_2D, 0, ShaderGbufferBridge.GL_TEXTURE_WIDTH), "LWJGL2 getTexLevelParameteri width");
            cb2.pixelStorei(ShaderGbufferBridge.GL_UNPACK_SKIP_PIXELS, 6);
            checkEq(ShaderGbufferBridge.GL_UNPACK_SKIP_PIXELS, FakeLwjgl2Aux.lastPixelStorePname, "LWJGL2 pixelStorei pname");
            checkEq(6, FakeLwjgl2Aux.lastPixelStoreParam, "LWJGL2 pixelStorei param");
            cb2.bindBuffer(ShaderGbufferBridge.GL_PIXEL_UNPACK_BUFFER, 19);
            checkEq(ShaderGbufferBridge.GL_PIXEL_UNPACK_BUFFER, FakeLwjgl2Aux.lastBindBufTarget, "LWJGL2 bindBuffer target");
            checkEq(19, FakeLwjgl2Aux.lastBindBuf, "LWJGL2 bindBuffer id");
            FakeAuxCaps.current = new FakeAuxCaps();
            check(!cb2.supportsIndexedGlCaps(), "LWJGL2 EXT indexed caps off when flag false");
            FakeAuxCaps.current.GL_EXT_draw_buffers2 = true;
            check(cb2.supportsIndexedGlCaps(), "LWJGL2 EXT indexed caps on when flag true");
            cb2.setGlCapEnabledIndexed(ShaderGbufferBridge.GL_BLEND, 1, true);
            check(cb2.isGlCapEnabledIndexed(ShaderGbufferBridge.GL_BLEND, 1), "LWJGL2 EXT enablei/isEnabledi");
            cb2.setGlCapEnabledIndexed(ShaderGbufferBridge.GL_BLEND, 1, false);
            check(!cb2.isGlCapEnabledIndexed(ShaderGbufferBridge.GL_BLEND, 1), "LWJGL2 EXT disablei/isEnabledi");
            cb2.uniform2i(4, 512, 256);
            checkEq(512, FakeLwjgl2Aux.lastUni2i0, "LWJGL2 uniform2i v0");
            cb2.vertexAttrib4f(ShaderGbufferBridge.ATTR_LOC_MC_ENTITY, 40000.0f, 0.0f, 0.0f, 0.0f);
            checkEq(ShaderGbufferBridge.ATTR_LOC_MC_ENTITY, FakeLwjgl2Aux.lastAttrIdx, "LWJGL2 vertexAttrib4f index");
            checkNear(40000.0f, FakeLwjgl2Aux.lastAttr[0], 0.0f, "LWJGL2 vertexAttrib4f x");
            checkEq(256, FakeLwjgl2Aux.lastUni2i1, "LWJGL2 uniform2i v1");
            cb2.deleteTexture(t2);
            checkEq(60, FakeLwjgl2Aux.deletedTex, "LWJGL2 deleteTexture");
        } finally {
            FakeAuxCaps.current = null;
        }
    }

    private static void testDefaultPbrFallbackUnpackStateSaveResetAndRestore() {
        PbrAtlasSkyGl gl = new PbrAtlasSkyGl();
        gl.activeTex = ShaderGbufferBridge.GL_TEXTURE0 + 2;
        gl.boundUnpackBuf = 42;
        gl.unpackRowLength = 128;
        gl.unpackSkipRows = 4;
        gl.unpackSkipPixels = 8;
        gl.unpackAlignment = 8;
        gl.setUniformLocation(104, "normals", 40);
        gl.setUniformLocation(104, "specular", 41);

        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setDrawScopedSwap(false);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
        bridge.setEnabled(true);
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        bridge.endStage();
        bridge.endFrame();

        checkEq(2, gl.observedUnpackOnTexImage.size(), "both fallback uploads observed");
        for (int i = 0; i < 2; i++) {
            int[] obs = gl.observedUnpackOnTexImage.get(i);
            checkEq(0, obs[0], "upload " + i + " unbound GL_PIXEL_UNPACK_BUFFER");
            checkEq(0, obs[1], "upload " + i + " zeroed GL_UNPACK_ROW_LENGTH");
            checkEq(0, obs[2], "upload " + i + " zeroed GL_UNPACK_SKIP_ROWS");
            checkEq(0, obs[3], "upload " + i + " zeroed GL_UNPACK_SKIP_PIXELS");
            checkEq(1, obs[4], "upload " + i + " set GL_UNPACK_ALIGNMENT=1");
        }
        checkEq(42, gl.boundUnpackBuf, "GL_PIXEL_UNPACK_BUFFER restored");
        checkEq(128, gl.unpackRowLength, "GL_UNPACK_ROW_LENGTH restored");
        checkEq(4, gl.unpackSkipRows, "GL_UNPACK_SKIP_ROWS restored");
        checkEq(8, gl.unpackSkipPixels, "GL_UNPACK_SKIP_PIXELS restored");
        checkEq(8, gl.unpackAlignment, "GL_UNPACK_ALIGNMENT restored");
        checkEq(ShaderGbufferBridge.GL_TEXTURE0 + 2, gl.activeTex, "active texture restored after unpack restore");

        // Failure on second texImage2D still restores all unpack state and active unit.
        PbrAtlasSkyGl failGl = new PbrAtlasSkyGl();
        failGl.activeTex = ShaderGbufferBridge.GL_TEXTURE0 + 1;
        failGl.boundUnpackBuf = 55;
        failGl.unpackRowLength = 64;
        failGl.unpackSkipRows = 2;
        failGl.unpackSkipPixels = 3;
        failGl.unpackAlignment = 2;
        failGl.failTexImageOnCall = 2;
        failGl.setUniformLocation(104, "normals", 40);
        ShaderGbufferBridge failBridge = new ShaderGbufferBridge(failGl);
        failBridge.setDrawScopedSwap(false);
        failBridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
        failBridge.setEnabled(true);
        failBridge.beginFrame();
        failBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        failBridge.endStage();
        failBridge.endFrame();
        checkEq(0, failBridge.getOwnedDefaultNormalTex(), "failed upload clears normal tex");
        checkEq(2, failGl.deletedTextures.size(), "failed upload deletes both textures");
        checkEq(55, failGl.boundUnpackBuf, "PBO restored on texImage2D failure");
        checkEq(64, failGl.unpackRowLength, "row length restored on texImage2D failure");
        checkEq(2, failGl.unpackSkipRows, "skip rows restored on texImage2D failure");
        checkEq(3, failGl.unpackSkipPixels, "skip pixels restored on texImage2D failure");
        checkEq(2, failGl.unpackAlignment, "alignment restored on texImage2D failure");
        checkEq(ShaderGbufferBridge.GL_TEXTURE0 + 1, failGl.activeTex, "active unit restored on texImage2D failure");

        // Restore error on one pixelStorei call does not skip restoring remaining state.
        PbrAtlasSkyGl errRestoreGl = new PbrAtlasSkyGl();
        errRestoreGl.activeTex = ShaderGbufferBridge.GL_TEXTURE0 + 2;
        errRestoreGl.boundUnpackBuf = 66;
        errRestoreGl.unpackRowLength = 32;
        errRestoreGl.unpackSkipRows = 5;
        errRestoreGl.unpackSkipPixels = 7;
        errRestoreGl.unpackAlignment = 4;
        errRestoreGl.failPixelStoreRestoreOnCall = 5;
        errRestoreGl.setUniformLocation(104, "normals", 40);
        ShaderGbufferBridge errRestoreBridge = new ShaderGbufferBridge(errRestoreGl);
        errRestoreBridge.setDrawScopedSwap(false);
        errRestoreBridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
        errRestoreBridge.setEnabled(true);
        errRestoreBridge.beginFrame();
        errRestoreBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        errRestoreBridge.endStage();
        errRestoreBridge.endFrame();
        checkEq(32, errRestoreGl.unpackRowLength, "row length restored despite alignment restore failure");
        checkEq(5, errRestoreGl.unpackSkipRows, "skip rows restored despite alignment restore failure");
        checkEq(7, errRestoreGl.unpackSkipPixels, "skip pixels restored despite alignment restore failure");
        checkEq(66, errRestoreGl.boundUnpackBuf, "PBO restored despite alignment restore failure");
        checkEq(ShaderGbufferBridge.GL_TEXTURE0 + 2, errRestoreGl.activeTex, "active unit restored despite alignment restore failure");

        // Sticky non-zero PBO (unable to unbind) fails closed without calling texImage2D.
        PbrAtlasSkyGl stickyGl = new PbrAtlasSkyGl();
        stickyGl.boundUnpackBuf = 77;
        stickyGl.stickyUnpackBuf = true;
        stickyGl.setUniformLocation(104, "normals", 40);
        ShaderGbufferBridge stickyBridge = new ShaderGbufferBridge(stickyGl);
        stickyBridge.setDrawScopedSwap(false);
        stickyBridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
        stickyBridge.setEnabled(true);
        stickyBridge.beginFrame();
        stickyBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        stickyBridge.endStage();
        stickyBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        stickyBridge.endStage();
        stickyBridge.endFrame();
        checkEq(0, stickyGl.texImageCalls, "sticky PBO skips texImage2D");
        checkEq(1, stickyGl.deletedTextures.size(), "sticky PBO deletes normal tex");
        checkEq(1, stickyGl.genTexCalls, "sticky PBO latches failure without spamming");
        checkEq(77, stickyGl.boundUnpackBuf, "sticky PBO leaves binding intact");

        // Invalid/zero queried GL_UNPACK_ALIGNMENT restores default 4, never 0, and skips PBO bind when 0.
        PbrAtlasSkyGl zeroAlignGl = new PbrAtlasSkyGl();
        zeroAlignGl.boundUnpackBuf = 0;
        zeroAlignGl.unpackAlignment = 0;
        zeroAlignGl.setUniformLocation(104, "normals", 40);
        ShaderGbufferBridge zeroAlignBridge = new ShaderGbufferBridge(zeroAlignGl);
        zeroAlignBridge.setDrawScopedSwap(false);
        zeroAlignBridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
        zeroAlignBridge.setEnabled(true);
        zeroAlignBridge.beginFrame();
        zeroAlignBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        zeroAlignBridge.endStage();
        zeroAlignBridge.endFrame();
        checkEq(4, zeroAlignGl.unpackAlignment, "invalid alignment restores safe default 4");
        checkEq(0, zeroAlignGl.bindUnpackBufCalls, "zero PBO skips bindBuffer(GL_PIXEL_UNPACK_BUFFER)");
    }

    private static void testAtlasSizeInvalidateTextureDimensionCacheOffThread() {
        PbrAtlasSkyGl gl = new PbrAtlasSkyGl();
        gl.expectedGlThread = Thread.currentThread();
        gl.setUniformLocation(104, "atlasSize", 60);
        gl.bindExternalTex(0, 11, 1024, 1024);

        final ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setDrawScopedSwap(true);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 104);
        bridge.setEnabled(true);

        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        bridge.onBeforeDraw();
        bridge.onAfterDraw();
        checkEq(1024, gl.ivec2Uploads.get(Integer.valueOf(60))[0], "initial atlasSize.x=1024");
        checkEq(2, gl.texLevelQueries, "initial atlasSize queried once");

        // Same GL name resized while pack stays active: off-thread invalidation makes zero GL calls.
        gl.bindExternalTex(0, 11, 2048, 1024);
        final AtomicReference<Throwable> workerErr = new AtomicReference<Throwable>();
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    bridge.invalidateTextureDimensionCache();
                } catch (Throwable t) {
                    workerErr.set(t);
                }
            }
        }, "sgb-atlas-invalidate-test");
        worker.start();
        try {
            worker.join(5000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
        check(!worker.isAlive() && workerErr.get() == null, "off-thread invalidation completed cleanly");
        check(gl.wrongThreadGlCaller == null, "invalidateTextureDimensionCache made zero GL calls off-thread");
        checkEq(2, gl.texLevelQueries, "no GL query before next render-thread draw");

        // Next draw mid-frame (even with dirty == 0) clears cache and uploads 2048x1024.
        bridge.onBeforeDraw();
        bridge.onAfterDraw();
        checkEq(2048, gl.ivec2Uploads.get(Integer.valueOf(60))[0], "resized atlasSize.x=2048 mid-frame");
        checkEq(1024, gl.ivec2Uploads.get(Integer.valueOf(60))[1], "resized atlasSize.y=1024 mid-frame");
        checkEq(4, gl.texLevelQueries, "re-queried once after invalidation");

        // Subsequent draw hits refreshed cache.
        bridge.onBeforeDraw();
        bridge.onAfterDraw();
        checkEq(4, gl.texLevelQueries, "subsequent draw hits refreshed cache");
        bridge.endStage();
        bridge.endFrame();

        // Across frame boundary: beginFrame also flushes pending invalidation.
        gl.bindExternalTex(0, 11, 4096, 2048);
        bridge.invalidateTextureDimensionCache();
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        bridge.onBeforeDraw();
        bridge.onAfterDraw();
        checkEq(4096, gl.ivec2Uploads.get(Integer.valueOf(60))[0], "resized atlasSize.x=4096 next frame");
        checkEq(2048, gl.ivec2Uploads.get(Integer.valueOf(60))[1], "resized atlasSize.y=2048 next frame");
        checkEq(6, gl.texLevelQueries, "re-queried once on next frame");
        bridge.endStage();
        bridge.endFrame();
    }

    private static void testSkyVoidSkirtIndexedBlendSaveDisableRestoreAndFallback() {
        // 1. Indexed blend [true, false, true, false]: all disabled during draw, exact per-index restore.
        PbrAtlasSkyGl gl = new PbrAtlasSkyGl();
        gl.indexedCapsSupported = true;
        gl.maxDrawBuffers = 4;
        gl.indexedBlend = new boolean[] { true, false, true, false };
        gl.blendEnabled = true;
        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setDrawScopedSwap(false);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, 101);
        bridge.setEnabled(true);
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        bridge.endStage();
        bridge.endFrame();
        checkEq(1, gl.drawArraysCount, "indexed blend skirt drew once");
        check(Arrays.equals(new boolean[] { false, false, false, false }, gl.drawIndexedBlend),
                "all draw buffers had blend disabled during skirt draw");
        check(Arrays.equals(new boolean[] { true, false, true, false }, gl.indexedBlend),
                "indexed blend restored without enabling buffer 1 or 3");

        // 2. Buffer 0 disabled, buffer 1 enabled: still disables buffer 1 during draw and restores.
        gl.indexedBlend = new boolean[] { false, true, false, false };
        gl.blendEnabled = false;
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        bridge.endStage();
        bridge.endFrame();
        check(Arrays.equals(new boolean[] { false, false, false, false }, gl.drawIndexedBlend),
                "buffer 1 disabled even when buffer 0 started disabled");
        check(Arrays.equals(new boolean[] { false, true, false, false }, gl.indexedBlend),
                "buffer 0 stays disabled and buffer 1 stays enabled after restore");

        // 3. All disabled: zero blend toggles issued.
        gl.indexedBlend = new boolean[] { false, false, false, false };
        gl.scalarBlendToggleCalls = 0;
        gl.indexedBlendToggleCalls = 0;
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        bridge.endStage();
        bridge.endFrame();
        checkEq(0, gl.scalarBlendToggleCalls, "no scalar blend toggle when all buffers disabled");
        checkEq(0, gl.indexedBlendToggleCalls, "no indexed blend toggle when all buffers disabled");

        // 4. drawArrays failure still restores indexed blend in finally.
        gl.indexedBlend = new boolean[] { true, false, false, true };
        gl.failDrawArrays = true;
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        bridge.endStage();
        bridge.endFrame();
        check(Arrays.equals(new boolean[] { true, false, false, true }, gl.indexedBlend),
                "indexed blend restored after drawArrays failure");

        // 5. More than 64 draw buffers: uses indexed disable for 0..63 and leaves 64..65 untouched.
        PbrAtlasSkyGl wideGl = new PbrAtlasSkyGl();
        wideGl.indexedCapsSupported = true;
        wideGl.maxDrawBuffers = 66;
        wideGl.indexedBlend = new boolean[66];
        wideGl.indexedBlend[0] = true;
        wideGl.indexedBlend[63] = true;
        wideGl.indexedBlend[64] = true;
        wideGl.indexedBlend[65] = true;
        ShaderGbufferBridge wideBridge = new ShaderGbufferBridge(wideGl);
        wideBridge.setDrawScopedSwap(false);
        wideBridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, 101);
        wideBridge.setEnabled(true);
        wideBridge.beginFrame();
        wideBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        wideBridge.endStage();
        wideBridge.endFrame();
        checkEq(0, wideGl.scalarBlendToggleCalls, "wide MRT avoids global scalar disable past cap");
        check(!wideGl.drawIndexedBlend[0] && !wideGl.drawIndexedBlend[63], "wide MRT disables 0 and 63 during draw");
        check(wideGl.drawIndexedBlend[64] && wideGl.drawIndexedBlend[65], "wide MRT leaves 64 and 65 untouched");
        check(wideGl.indexedBlend[0] && !wideGl.indexedBlend[1] && wideGl.indexedBlend[63],
                "wide MRT restores 0..63 accurately");
        check(wideGl.indexedBlend[64] && wideGl.indexedBlend[65], "wide MRT preserves 64..65 after draw");

        // 6. Indexed caps reported supported but GL_MAX_DRAW_BUFFERS == 0 falls back to scalar blend.
        PbrAtlasSkyGl zeroMaxGl = new PbrAtlasSkyGl();
        zeroMaxGl.indexedCapsSupported = true;
        zeroMaxGl.maxDrawBuffers = 0;
        zeroMaxGl.blendEnabled = true;
        ShaderGbufferBridge zeroMaxBridge = new ShaderGbufferBridge(zeroMaxGl);
        zeroMaxBridge.setDrawScopedSwap(false);
        zeroMaxBridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, 101);
        zeroMaxBridge.setEnabled(true);
        zeroMaxBridge.beginFrame();
        zeroMaxBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        zeroMaxBridge.endStage();
        zeroMaxBridge.endFrame();
        check(!zeroMaxGl.drawBlend, "zero max draw buffers falls back to scalar disable");
        check(zeroMaxGl.blendEnabled, "zero max draw buffers restores scalar blend");
        checkEq(0, zeroMaxGl.indexedBlendQueryCalls, "zero max draw buffers skips isGlCapEnabledIndexed");

        // 7. Indexed caps unsupported uses scalar blend and never calls indexed query.
        PbrAtlasSkyGl scalarGl = new PbrAtlasSkyGl();
        scalarGl.indexedCapsSupported = false;
        scalarGl.maxDrawBuffers = 4;
        scalarGl.blendEnabled = true;
        ShaderGbufferBridge scalarBridge = new ShaderGbufferBridge(scalarGl);
        scalarBridge.setDrawScopedSwap(false);
        scalarBridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, 101);
        scalarBridge.setEnabled(true);
        scalarBridge.beginFrame();
        scalarBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        scalarBridge.endStage();
        scalarBridge.endFrame();
        check(!scalarGl.drawBlend, "unsupported indexed caps disables scalar blend");
        check(scalarGl.blendEnabled, "unsupported indexed caps restores scalar blend");
        checkEq(0, scalarGl.indexedBlendQueryCalls, "unsupported indexed caps skips isGlCapEnabledIndexed");

        // 8. Draw-scoped sky pass: IllegalStateException from glIsEnabledi skips the optional skirt
        //    without touching GL state and still restores the vanilla program.
        PbrAtlasSkyGl failGl = new PbrAtlasSkyGl();
        failGl.setUniformLocation(11, "ModelViewMat", 1);
        failGl.setUniformLocation(11, "ProjMat", 2);
        failGl.setUniformLocation(101, "renderStage", 50);
        failGl.renderStageUniformLoc = 50;
        failGl.depthMask = true;
        failGl.cullFaceEnabled = true;
        failGl.blendEnabled = true;
        failGl.boundVao = 99;
        failGl.boundProgram = 11;
        failGl.indexedCapsSupported = true;
        failGl.maxDrawBuffers = 4;
        failGl.indexedBlend = new boolean[] { true, false, true, false };
        failGl.failIndexedBlendQueryAt = 2;
        failGl.indexedBlendQueryFailure = new IllegalStateException("glIsEnabledi boom");
        ShaderGbufferBridge failBridge = new ShaderGbufferBridge(failGl);
        failBridge.setDrawScopedSwap(true);
        failBridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, 101);
        failBridge.setEnabled(true);
        boolean prevDrawSwapped = MarrowBridge.gbufferDrawSwapped;
        try {
            failBridge.beginFrame();
            failBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
            failBridge.interceptUseProgram(11);
            float[] id = new float[16];
            ShaderGbufferBridge.setIdentity4x4(id);
            failBridge.onGlUniformMatrix4fv(1, false, FloatBuffer.wrap(id));
            failBridge.onGlUniformMatrix4fv(2, false, FloatBuffer.wrap(id));
            failBridge.setRenderStageOverride(ShaderGbufferBridge.MC_RENDER_STAGE_SKY);
            failBridge.onBeforeDraw();
            checkEq(101, failGl.boundProgram, "draw-scoped sky pass swapped to sky shader");
            failGl.scalarBlendToggleCalls = 0;
            failGl.indexedBlendToggleCalls = 0;
            failGl.cullToggleCalls = 0;
            failGl.intUploads.clear();
            failBridge.onAfterDraw();
            checkEq(11, failGl.boundProgram, "vanilla program restored when glIsEnabledi fails");
            check(!MarrowBridge.gbufferDrawSwapped, "drawSwapped cleared after onAfterDraw");
            checkEq(0, failGl.drawArraysCount, "optional skirt skipped on indexed blend query failure");
            checkEq(0, failGl.scalarBlendToggleCalls, "no scalar blend toggle on indexed query failure");
            checkEq(0, failGl.indexedBlendToggleCalls, "no indexed blend toggle on indexed query failure");
            checkEq(0, failGl.cullToggleCalls, "no cull toggle on indexed query failure");
            check(failGl.depthMask, "depthMask untouched on indexed query failure");
            checkEq(99, failGl.boundVao, "bound VAO untouched on indexed query failure");
            check(!failGl.intUploads.containsKey(Integer.valueOf(50)), "renderStage untouched on indexed query failure");
            check(Arrays.equals(new boolean[] { true, false, true, false }, failGl.indexedBlend),
                    "indexed blend array untouched on indexed query failure");
            failBridge.endStage();
            failBridge.endFrame();
        } finally {
            MarrowBridge.setGbufferDrawSwapped(prevDrawSwapped);
            failBridge.releaseGlResources();
        }

        // 9. Wide MRT (>64 buffers): UnsupportedOperationException from glIsEnabledi skips the skirt
        //    instead of issuing a global scalar blend toggle on an incomplete snapshot.
        PbrAtlasSkyGl wideFailGl = new PbrAtlasSkyGl();
        wideFailGl.indexedCapsSupported = true;
        wideFailGl.maxDrawBuffers = 66;
        wideFailGl.indexedBlend = new boolean[66];
        wideFailGl.indexedBlend[0] = true;
        wideFailGl.indexedBlend[64] = true;
        wideFailGl.indexedBlend[65] = false;
        wideFailGl.blendEnabled = true;
        wideFailGl.boundProgram = 11;
        wideFailGl.failIndexedBlendQueryAt = 1;
        wideFailGl.indexedBlendQueryFailure = new UnsupportedOperationException("indexed query unavailable");
        ShaderGbufferBridge wideFailBridge = new ShaderGbufferBridge(wideFailGl);
        wideFailBridge.setDrawScopedSwap(false);
        wideFailBridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, 101);
        wideFailBridge.setEnabled(true);
        wideFailBridge.beginFrame();
        wideFailBridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        wideFailBridge.endStage();
        wideFailBridge.endFrame();
        checkEq(0, wideFailGl.drawArraysCount, "wide MRT skips skirt when indexed query throws");
        checkEq(0, wideFailGl.scalarBlendToggleCalls, "wide MRT avoids global blend toggle on failed capture");
        checkEq(0, wideFailGl.indexedBlendToggleCalls, "wide MRT avoids indexed blend toggle on failed capture");
        check(wideFailGl.indexedBlend[0] && wideFailGl.indexedBlend[64] && !wideFailGl.indexedBlend[65],
                "wide MRT blend state preserved when indexed query throws");
        checkEq(11, wideFailGl.boundProgram, "stage program restored when wide MRT indexed query throws");
    }
    private static void testPackWaterEntityAttribSetRestoreAndDisable() {
        FakeGl gl = new FakeGl();
        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.configureFramebuffers(10, 11, 12, 1024);
        int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
        progs[ShaderGbufferBridge.STAGE_SHADOW] = 101;
        progs[ShaderGbufferBridge.STAGE_SHADOW_WATER] = 102;
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 201;
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_WATER] = 202;
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_HAND_WATER] = 203;
        bridge.setStagePrograms(progs);
        bridge.setEnabled(true);

        // Default 0 emits nothing on water stage; negative clamps to 0.
        checkEq(0, bridge.getPackWaterEntityId(), "default packWaterEntityId is 0");
        bridge.setPackWaterEntityId(-7);
        checkEq(0, bridge.getPackWaterEntityId(), "negative packWaterEntityId clamps to 0");
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
        bridge.endStage();
        checkEq(0, gl.vertexAttribCalls, "water stage emits no vertexAttrib4f when packWaterEntityId is 0");

        // 32000 on gbuffers_water and restore to (0, 0, 0, 0) on endStage.
        bridge.setPackWaterEntityId(32000);
        checkEq(32000, bridge.getPackWaterEntityId(), "packWaterEntityId set to 32000");
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        checkEq(0, gl.vertexAttribCalls, "terrain stage emits no vertexAttrib4f");
        bridge.endStage();

        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
        checkEq(1, gl.vertexAttribCalls, "water stage calls vertexAttrib4f once");
        checkEq(ShaderGbufferBridge.ATTR_LOC_MC_ENTITY, gl.lastAttribIndex, "attrib index is 5");
        checkNear(32000.0f, gl.lastAttrib[0], 0.0f, "water attrib x is 32000");
        checkNear(0.0f, gl.lastAttrib[1], 0.0f, "water attrib y is 0");
        checkNear(0.0f, gl.lastAttrib[2], 0.0f, "water attrib z is 0");
        checkNear(0.0f, gl.lastAttrib[3], 0.0f, "water attrib w is 0");

        bridge.endStage();
        checkEq(2, gl.vertexAttribCalls, "endStage restores vertexAttrib4f");
        checkEq(ShaderGbufferBridge.ATTR_LOC_MC_ENTITY, gl.lastAttribIndex, "restore attrib index is 5");
        checkNear(0.0f, gl.lastAttrib[0], 0.0f, "restore attrib x is 0");
        checkNear(0.0f, gl.lastAttrib[1], 0.0f, "restore attrib y is 0");
        checkNear(0.0f, gl.lastAttrib[2], 0.0f, "restore attrib z is 0");
        checkNear(0.0f, gl.lastAttrib[3], 0.0f, "restore attrib w is 0");

        // Direct transition from water to non-water stage restores immediately.
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_HAND_WATER);
        checkEq(3, gl.vertexAttribCalls, "hand_water sets vertexAttrib4f");
        checkNear(32000.0f, gl.lastAttrib[0], 0.0f, "hand_water attrib x is 32000");
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        checkEq(4, gl.vertexAttribCalls, "direct water-to-terrain transition restores vertexAttrib4f");
        checkNear(0.0f, gl.lastAttrib[0], 0.0f, "direct transition restores x to 0");
        bridge.endStage();
        checkEq(4, gl.vertexAttribCalls, "endStage on terrain does not duplicate restore");

        // Unsigned 16-bit IDs > 32767 stay positive and never sign-extend.
        bridge.setPackWaterEntityId(40000);
        checkEq(40000, bridge.getPackWaterEntityId(), "packWaterEntityId preserves 40000");
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
        checkNear(40000.0f, gl.lastAttrib[0], 0.0f, "unsigned 40000 passed as positive float");
        // endFrame without endStage restores (0, 0, 0, 0).
        bridge.endFrame();
        checkNear(0.0f, gl.lastAttrib[0], 0.0f, "endFrame restores water attrib x to 0");
        int callsAfterFrame = gl.vertexAttribCalls;

        bridge.setPackWaterEntityId(0xFFFF);
        checkEq(65535, bridge.getPackWaterEntityId(), "packWaterEntityId preserves 65535");
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
        checkNear(65535.0f, gl.lastAttrib[0], 0.0f, "unsigned 65535 passed as positive float");
        bridge.endStage();
        checkNear(0.0f, gl.lastAttrib[0], 0.0f, "endStage restores 65535 to 0");
        bridge.endFrame();
        checkEq(callsAfterFrame + 2, gl.vertexAttribCalls, "set + restore is exactly 2 calls");

        // Shadow pass: endStage and endShadowPass both restore.
        bridge.setPackWaterEntityId(40000);
        check(bridge.beginShadowPass(), "beginShadowPass succeeds");
        bridge.beginStage(ShaderGbufferBridge.STAGE_SHADOW_WATER);
        checkNear(40000.0f, gl.lastAttrib[0], 0.0f, "shadow_water sets attrib x to 40000");
        bridge.endStage();
        checkNear(0.0f, gl.lastAttrib[0], 0.0f, "endStage inside shadow pass restores x to 0");
        bridge.beginStage(ShaderGbufferBridge.STAGE_SHADOW_WATER);
        checkNear(40000.0f, gl.lastAttrib[0], 0.0f, "shadow_water re-sets attrib x to 40000");
        bridge.endShadowPass();
        checkNear(0.0f, gl.lastAttrib[0], 0.0f, "endShadowPass without endStage restores x to 0");

        // Fully-resolved skipped water stage (program 0) emits nothing.
        int[] resolvedProgs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
        resolvedProgs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 201;
        bridge.setStagePrograms(resolvedProgs, true);
        bridge.setPackWaterEntityId(32000);
        int callsBeforeSkip = gl.vertexAttribCalls;
        bridge.beginFrame();
        checkEq(0, bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER), "skipped resolved water stage returns 0");
        checkEq(callsBeforeSkip, gl.vertexAttribCalls, "skipped resolved water stage emits no vertexAttrib4f");
        bridge.endFrame();

        // Rollback when drawBuffers throws leaves vertexAttrib4f untouched.
        bridge.setStagePrograms(progs, false);
        bridge.setStageDrawBuffers(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, new int[] { ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 });
        bridge.setPackWaterEntityId(32000);
        gl.throwOnDrawBuffers = true;
        int callsBeforeThrow = gl.vertexAttribCalls;
        boolean threw = false;
        try {
            bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
        } catch (RuntimeException expected) {
            threw = true;
        } finally {
            gl.throwOnDrawBuffers = false;
            bridge.setStageDrawBuffers(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, null);
        }
        check(threw, "drawBuffers exception propagated");
        checkEq(callsBeforeThrow, gl.vertexAttribCalls, "failed beginStage did not dirty vertexAttrib4f");

        // Disabling while inside water stage restores (0, 0, 0, 0) and clears packWaterEntityId.
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
        checkNear(32000.0f, gl.lastAttrib[0], 0.0f, "water stage active before disable");
        bridge.setEnabled(false);
        checkNear(0.0f, gl.lastAttrib[0], 0.0f, "setEnabled(false) restores water attrib x to 0");
        checkEq(0, bridge.getPackWaterEntityId(), "setEnabled(false) clears packWaterEntityId");
        int callsAfterDisable = gl.vertexAttribCalls;
        bridge.endStage();
        bridge.endFrame();
        checkEq(callsAfterDisable, gl.vertexAttribCalls, "post-disable end calls emit no extra restore");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
        passed++;
    }

    private static void checkEq(int want, int got, String msg) {
        if (want != got) {
            throw new AssertionError(msg + ": want " + want + ", got " + got);
        }
        passed++;
    }

    private static void checkEq(long want, long got, String msg) {
        if (want != got) {
            throw new AssertionError(msg + ": want " + want + ", got " + got);
        }
        passed++;
    }

    private static void checkEq(byte want, byte got, String msg) {
        if (want != got) {
            throw new AssertionError(msg + ": want " + (want & 0xFF) + ", got " + (got & 0xFF));
        }
        passed++;
    }

    private static void checkEq(String want, String got, String msg) {
        if (!want.equals(got)) {
            throw new AssertionError(msg + ": want '" + want + "', got '" + got + "'");
        }
        passed++;
    }

    private static void checkNear(float want, float got, float tol, String msg) {
        if (!Float.isFinite(got) || Math.abs(got - want) > tol) {
            throw new AssertionError(msg + ": want " + want + ", got " + got + " (tol " + tol + ")");
        }
        passed++;
    }

    private static void checkNear(double want, double got, double tol, String msg) {
        if (!Double.isFinite(got) || Math.abs(got - want) > tol) {
            throw new AssertionError(msg + ": want " + want + ", got " + got + " (tol " + tol + ")");
        }
        passed++;
    }

    private static void testWarmFrameSkipsRedundantGlQueries() {
        PbrAtlasSkyGl gl = new PbrAtlasSkyGl();
        gl.indexedCapsSupported = true;
        gl.maxDrawBuffers = 8;
        gl.boundFbo = 7;
        gl.viewportW = 1280;
        gl.viewportH = 720;
        gl.attachedColors.add(Integer.valueOf(0));
        gl.attachedColors.add(Integer.valueOf(1));
        gl.hasDepthAttachment = true;

        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setDrawScopedSwap(false);
        bridge.configureFramebuffers(10, 0, 20, 1024);
        bridge.setDefaultDrawBuffers(new int[] {
                ShaderGbufferBridge.GL_COLOR_ATTACHMENT0,
                ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 + 1
        });
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, 101);
        bridge.setEnabled(true);

        // Cold frame probes attachments and caches GL_MAX_DRAW_BUFFERS once; skips GL_DRAW_BUFFER0+i because defaultDrawBuffers is set.
        bridge.beginFrame();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        bridge.endStage();
        bridge.endFrame();
        checkEq(0, gl.drawBufferQueries, "cold frame skips GL_DRAW_BUFFER0+i when defaultDrawBuffers is configured");
        checkEq(1, gl.maxDrawBufferQueries, "cold frame queries GL_MAX_DRAW_BUFFERS once");

        // Warm frame in fast single-viewport mode skips clear-state queries, GL_MAX_DRAW_BUFFERS, and indexed blend loops.
        bridge.setFastHostStateRestore(true);
        gl.clearStateQueries = 0;
        gl.drawBufferQueries = 0;
        gl.maxDrawBufferQueries = 0;
        gl.indexedBlendQueryCalls = 0;
        bridge.beginFrame();
        checkEq(0, gl.clearStateQueries, "fast warm beginFrame: zero clear-state glGet calls");
        checkEq(0, gl.drawBufferQueries, "fast warm beginFrame: zero GL_DRAW_BUFFER0+i calls");
        checkEq(0, gl.maxDrawBufferQueries, "fast warm beginFrame: zero GL_MAX_DRAW_BUFFERS calls");
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        bridge.endStage();
        bridge.endFrame();
        checkEq(0, gl.indexedBlendQueryCalls, "fast warm sky void skirt: zero isGlCapEnabledIndexed calls");
        checkEq(0, gl.maxDrawBufferQueries, "fast warm sky void skirt: zero GL_MAX_DRAW_BUFFERS calls");
    }

    private static void testWarmFrameZeroGlQueriesAndResizeInvalidation() {
        final int[] queryCount = new int[1];
        final StringBuilder queryLog = new StringBuilder();
        PbrAtlasSkyGl base = new PbrAtlasSkyGl() {
            private void q(String name) {
                queryCount[0]++;
                if (queryLog.length() > 0) { queryLog.append(", "); }
                queryLog.append(name);
            }
            @Override public void blitDepth(int sf, int df, int sw, int sh, int dw, int dh) {
                if (!ShaderGbufferBridge.hasBlitRestoreHint()) {
                    q("blitDepth.queryFbo");
                    q("blitDepth.queryReadFbo");
                }
                super.blitDepth(sf, df, sw, sh, dw, dh);
            }
            @Override public int getBoundFramebuffer() { q("getBoundFramebuffer"); return super.getBoundFramebuffer(); }
            @Override public int getBoundReadFramebuffer() { q("getBoundReadFramebuffer"); return super.getBoundReadFramebuffer(); }
            @Override public int getBoundProgram() { q("getBoundProgram"); return super.getBoundProgram(); }
            @Override public boolean getViewport(int[] out4) { q("getViewport"); return super.getViewport(out4); }
            @Override public int getUniformLocation(int p, String n) { q("getUniformLocation(" + n + ")"); return super.getUniformLocation(p, n); }
            @Override public boolean isGlCapEnabled(int c) { q("isGlCapEnabled(0x" + Integer.toHexString(c) + ")"); return super.isGlCapEnabled(c); }
            @Override public boolean isGlCapEnabledIndexed(int c, int i) { q("isGlCapEnabledIndexed"); return super.isGlCapEnabledIndexed(c, i); }
            @Override public void getColorWriteMask(boolean[] o) { q("getColorWriteMask"); super.getColorWriteMask(o); }
            @Override public boolean getDepthWriteMask() { q("getDepthWriteMask"); return super.getDepthWriteMask(); }
            @Override public void getClearColor(float[] o) { q("getClearColor"); super.getClearColor(o); }
            @Override public double getClearDepth() { q("getClearDepth"); return super.getClearDepth(); }
            @Override public int getGlInteger(int p) { q("getGlInteger(0x" + Integer.toHexString(p) + ")"); return super.getGlInteger(p); }
            @Override public int getFramebufferAttachmentObjectType(int t, int a) { q("getFboAttach"); return super.getFramebufferAttachmentObjectType(t, a); }
            @Override public int getTexLevelParameteri(int t, int l, int p) { q("getTexLevelParameteri"); return super.getTexLevelParameteri(t, l, p); }
        };
        base.indexedCapsSupported = true;
        base.maxDrawBuffers = 8;
        base.boundFbo = 7;
        base.viewportW = 1280;
        base.viewportH = 720;
        base.attachedColors.add(Integer.valueOf(0));
        base.attachedColors.add(Integer.valueOf(1));
        base.hasDepthAttachment = true;

        ShaderGbufferBridge bridge = new ShaderGbufferBridge(base);
        bridge.setDrawScopedSwap(false);
        bridge.configureFramebuffers(10, 15, 20, 1024);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, 101);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 102);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, 103);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 104);
        bridge.setStageDrawBuffers(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN,
                new int[] { ShaderGbufferBridge.GL_COLOR_ATTACHMENT0, ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 + 1 });
        bridge.setDefaultDrawBuffers(new int[] {
                ShaderGbufferBridge.GL_COLOR_ATTACHMENT0, ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 + 1 });
        bridge.setEnabled(true);

        // Cold frame 1 (strict) primes caches.
        bridge.beginFrame();
        bridge.beginRenderLevel();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        bridge.endStage();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        check(bridge.shouldSuppressBindWrite(7), "shouldSuppressBindWrite suppresses main FBO");
        bridge.endStage();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
        bridge.endStage();
        bridge.endRenderLevel();
        bridge.endFrame();

        // Warm frame 2 (strict) establishes baseline warm query count.
        queryCount[0] = 0;
        queryLog.setLength(0);
        bridge.beginFrame();
        bridge.beginRenderLevel();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        bridge.endStage();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        check(bridge.shouldSuppressBindWrite(7), "strict warm shouldSuppressBindWrite");
        bridge.endStage();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
        bridge.endStage();
        bridge.endRenderLevel();
        bridge.endFrame();
        int strictWarmQueries = queryCount[0];
        check(strictWarmQueries >= 15, "strict warm frame runs full query path, got " + strictWarmQueries);

        // Warm frame 3 (fastHostStateRestore = true): ZERO glGet*/glIsEnabled* queries across full frame.
        bridge.setFastHostStateRestore(true);
        queryCount[0] = 0;
        queryLog.setLength(0);
        int blitsBefore = base.blitCount;
        bridge.beginFrame();
        bridge.beginRenderLevel();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
        bridge.endStage();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        check(bridge.shouldSuppressBindWrite(7), "fast warm shouldSuppressBindWrite");
        bridge.endStage();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
        bridge.endStage();
        bridge.endRenderLevel();
        bridge.endFrame();
        checkEq(blitsBefore + 1, base.blitCount, "depthtex1 blit still runs once before water");
        checkEq(0, queryCount[0], "fast warm full frame queries must be 0, got " + queryCount[0] + ": " + queryLog);
        checkEq(7, base.boundFbo, "fast warm endFrame restores main FBO 7");

        // Also test fast warm frame without defaultDrawBuffers configured (must still be 0 queries).
        bridge.setDefaultDrawBuffers(null);
        // Prime snapshot after config change (none invalidated, run one frame with null defaultDrawBuffers).
        queryCount[0] = 0;
        queryLog.setLength(0);
        bridge.beginFrame();
        bridge.beginRenderLevel();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        bridge.endStage();
        bridge.endRenderLevel();
        bridge.endFrame();
        checkEq(0, queryCount[0], "fast warm frame with null defaultDrawBuffers must be 0, got " + queryCount[0] + ": " + queryLog);

        // Resize via setViewportSize invalidates warm snapshot so the next frame picks up new main FBO & viewport.
        base.boundFbo = 9;
        base.viewportW = 1920;
        base.viewportH = 1080;
        bridge.setViewportSize(1920, 1080);
        bridge.beginFrame();
        bridge.endFrame();
        checkEq(9, base.boundFbo, "post-resize frame captures and restores new main FBO 9");
        queryCount[0] = 0;
        queryLog.setLength(0);
        bridge.beginFrame();
        bridge.endFrame();
        checkEq(0, queryCount[0], "warm frame after resize returns to 0 queries: " + queryLog);
        System.out.println("  [query-count] ShaderGbufferBridge warm frame: strict=" + strictWarmQueries + " -> fast=0");
    }
}
