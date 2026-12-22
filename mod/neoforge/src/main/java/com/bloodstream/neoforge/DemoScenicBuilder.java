package com.bloodstream.neoforge;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.datafixers.util.Pair;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.ChainBlock;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.GrowingPlantHeadBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.SeaPickleBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.TallSeagrassBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.levelgen.Heightmap;
import org.slf4j.Logger;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.function.Predicate;

/**
 * Self-contained scenic showcase world builder for recording live Minecraft 1.21.1
 * shader trailer clips and thumbnails on a dedicated {@code blood_scenic} world.
 *
 * <p>Builds 5 composed, deterministic 16:9 set-pieces (emitting 6 camera specs):
 * <ol>
 *   <li>{@code sunset_cove} + {@code dusk_bridge} — golden sunset cove with godray gap,
 *       weathered lantern-lit pier, silhouetted spruces/dark oaks, and distant cabin.</li>
 *   <li>{@code snowy_cabin} — handcrafted alpine A-frame spruce &amp; stone cabin at night
 *       with chimney smoke, glowing recessed windows, snow-draped pines, and icy pond.</li>
 *   <li>{@code moon_ruins} — twin ancient mossy stone-brick &amp; deepslate archways rising
 *       out of open mirror ocean with a luminous cyan shrine and warm amber lanterns under
 *       a low rising full moon.</li>
 *   <li>{@code coral_reef} — submerged terraced coral canyon with towering kelp, seagrass,
 *       glowing sea pickles, magma accents, and sunken prismarine/sea-lantern pillars.</li>
 *   <li>{@code nether_bridge} — gothic blackstone &amp; nether-brick arched bridge over a
 *       molten lava sea with crying obsidian trim, warm &amp; soul braziers, hanging chain
 *       chandeliers, and a crimson nylium foreground ledge.</li>
 * </ol>
 *
 * <p>Must be called strictly on the integrated server thread.
 */
public final class DemoScenicBuilder {
    private static final Logger LOG = LogUtils.getLogger();

    public static final String DEFAULT_WORLD = "blood_scenic";
    public static final String PROTECTED_WORLD = "blood_bench";
    public static final long SCENIC_SEED = 42424242L;
    private static final int SEA_Y = 62;
    private static final int LAVA_Y = 31;
    private static final int PLACE_FLAGS = 2; // UPDATE_CLIENTS: fast, no neighbor cascades

    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState LAVA = Blocks.LAVA.defaultBlockState();
    private static final BlockState SPRUCE_LEAVES = Blocks.SPRUCE_LEAVES.defaultBlockState()
            .setValue(LeavesBlock.PERSISTENT, true);
    private static final BlockState DARK_OAK_LEAVES = Blocks.DARK_OAK_LEAVES.defaultBlockState()
            .setValue(LeavesBlock.PERSISTENT, true);
    private static final BlockState LANTERN_STAND = Blocks.LANTERN.defaultBlockState()
            .setValue(LanternBlock.HANGING, false);
    private static final BlockState LANTERN_HANG = Blocks.LANTERN.defaultBlockState()
            .setValue(LanternBlock.HANGING, true);
    private static final BlockState SOUL_LANTERN_STAND = Blocks.SOUL_LANTERN.defaultBlockState()
            .setValue(LanternBlock.HANGING, false);
    private static final BlockState SOUL_LANTERN_HANG = Blocks.SOUL_LANTERN.defaultBlockState()
            .setValue(LanternBlock.HANGING, true);
    private static final BlockState CHAIN_Y = Blocks.CHAIN.defaultBlockState()
            .setValue(ChainBlock.AXIS, Direction.Axis.Y);

    private DemoScenicBuilder() {}

    public record SceneSpec(
            String name,
            String dimension,
            long time,
            double x0, double y0, double z0, float yaw0, float pitch0,
            double x1, double y1, double z1, float yaw1, float pitch1
    ) {
        JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("name", name);
            o.addProperty("dimension", dimension);
            o.addProperty("time", time);
            o.addProperty("x0", round2(x0));
            o.addProperty("y0", round2(y0));
            o.addProperty("z0", round2(z0));
            o.addProperty("yaw0", round2(yaw0));
            o.addProperty("pitch0", round2(pitch0));
            o.addProperty("x1", round2(x1));
            o.addProperty("y1", round2(y1));
            o.addProperty("z1", round2(z1));
            o.addProperty("yaw1", round2(yaw1));
            o.addProperty("pitch1", round2(pitch1));
            return o;
        }
    }

    /**
     * Builds all scenic showcase set-pieces on the server thread unless {@code outScenesJson}
     * already exists and {@code force} is false. Refuses to mutate {@value #PROTECTED_WORLD}.
     *
     * @return {@code true} if scenes were freshly built, {@code false} if skipped.
     */
    public static boolean buildAll(MinecraftServer server, Path outScenesJson, boolean force) {
        if (server == null) {
            LOG.warn("[DemoScenic] server is null; skipping");
            return false;
        }
        String levelName = server.getWorldData() != null ? server.getWorldData().getLevelName() : "";
        if (PROTECTED_WORLD.equalsIgnoreCase(levelName)) {
            LOG.error("[DemoScenic] REFUSING to build scenic set-pieces inside protected world '{}'", levelName);
            return false;
        }
        if (!force && outScenesJson != null && Files.isRegularFile(outScenesJson)) {
            LOG.info("[DemoScenic] marker '{}' already exists (use buildScenic=force to rebuild); skipping", outScenesJson);
            return false;
        }
        ServerLevel overworld = server.getLevel(Level.OVERWORLD);
        if (overworld == null) {
            LOG.error("[DemoScenic] Overworld is null; aborting");
            return false;
        }

        long t0 = System.nanoTime();
        LOG.info("[DemoScenic] building scenic showcase in world '{}' -> {} (force={})", levelName, outScenesJson, force);
        configureGameRules(server, overworld);

        List<SceneSpec> scenes = new ArrayList<>();

        // 1. Sunset cove (+ dusk_bridge camera for the live B-drawer demo)
        int[] coveOrigin = findSunsetCoveOrigin(overworld);
        LOG.info("[DemoScenic] [1/5] sunset_cove at ({}, {}, {})", coveOrigin[0], SEA_Y, coveOrigin[1]);
        List<SceneSpec> coveSpecs = buildSunsetCove(overworld, coveOrigin[0], coveOrigin[1], new SplittableRandom(SCENIC_SEED ^ 0x1111L));
        scenes.addAll(coveSpecs);

        // 2. Moonlit ocean archway ruins (placed ~250 blocks south of sunset_cove)
        int[] ruinsOrigin = findMoonRuinsOrigin(overworld, coveOrigin[0], coveOrigin[1]);
        LOG.info("[DemoScenic] [2/5] moon_ruins at ({}, {}, {})", ruinsOrigin[0], SEA_Y, ruinsOrigin[1]);
        scenes.add(buildMoonRuins(overworld, ruinsOrigin[0], ruinsOrigin[1], new SplittableRandom(SCENIC_SEED ^ 0x2222L)));

        // 3. Underwater coral & kelp reef (~270 blocks southwest of sunset_cove)
        int[] reefOrigin = findCoralReefOrigin(overworld, coveOrigin[0], coveOrigin[1], ruinsOrigin[0], ruinsOrigin[1]);
        LOG.info("[DemoScenic] [3/5] coral_reef at ({}, {}, {})", reefOrigin[0], SEA_Y, reefOrigin[1]);
        scenes.add(buildCoralReef(overworld, reefOrigin[0], reefOrigin[1], new SplittableRandom(SCENIC_SEED ^ 0x3333L)));

        // 4. Snowy alpine A-frame cabin at night
        int[] cabinOrigin = findSnowyCabinOrigin(overworld, coveOrigin[0], coveOrigin[1], ruinsOrigin[0], ruinsOrigin[1], reefOrigin[0], reefOrigin[1]);
        LOG.info("[DemoScenic] [4/5] snowy_cabin at ({}, {}, {})", cabinOrigin[0], cabinOrigin[1], cabinOrigin[2]);
        scenes.add(buildSnowyCabin(overworld, cabinOrigin[0], cabinOrigin[1], cabinOrigin[2], new SplittableRandom(SCENIC_SEED ^ 0x4444L)));

        // 5. Molten Nether gothic bridge
        ServerLevel nether = server.getLevel(Level.NETHER);
        if (nether != null) {
            int[] netherOrigin = findNetherBridgeOrigin(nether);
            LOG.info("[DemoScenic] [5/5] nether_bridge at ({}, {}, {})", netherOrigin[0], LAVA_Y, netherOrigin[1]);
            scenes.add(buildNetherBridge(nether, netherOrigin[0], netherOrigin[1], new SplittableRandom(SCENIC_SEED ^ 0x5555L)));
        } else {
            LOG.warn("[DemoScenic] Level.NETHER is null; skipping nether_bridge");
        }

        // Persist modified chunks and light maps cleanly
        try {
            overworld.getChunkSource().getLightEngine().runLightUpdates();
            if (nether != null) nether.getChunkSource().getLightEngine().runLightUpdates();
            server.saveEverything(true, true, true);
        } catch (Throwable t) {
            LOG.warn("[DemoScenic] saveEverything warning: {}", t.toString());
        }

        writeScenesJson(outScenesJson, levelName.isBlank() ? DEFAULT_WORLD : levelName, scenes);
        double sec = (System.nanoTime() - t0) * 1e-9;
        LOG.info("[DemoScenic] COMPLETE: built {} scene specs in {} s -> {}", scenes.size(), String.format("%.2f", sec), outScenesJson);
        return true;
    }

    private static void configureGameRules(MinecraftServer server, ServerLevel overworld) {
        GameRules rules = overworld.getGameRules();
        rules.getRule(GameRules.RULE_DAYLIGHT).set(false, server);
        rules.getRule(GameRules.RULE_WEATHER_CYCLE).set(false, server);
        rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        rules.getRule(GameRules.RULE_DOFIRETICK).set(false, server);
        rules.getRule(GameRules.RULE_DO_VINES_SPREAD).set(false, server);
        overworld.setWeatherParameters(100_000, 0, false, false);
    }

    // ------------------------------------------------------------------
    // Mutable placement batch (flag 2 bulk + crisp post-connect pass)
    // ------------------------------------------------------------------

    private static final class Canvas {
        final ServerLevel sl;
        final BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        final List<BlockPos> connect = new ArrayList<>(512);
        final Set<ChunkPos> forced = new HashSet<>();
        final int minY;
        final int maxY;

        Canvas(ServerLevel sl) {
            this.sl = sl;
            this.minY = sl.getMinBuildHeight();
            this.maxY = sl.getMaxBuildHeight() - 1;
        }

        void preload(int minX, int minZ, int maxX, int maxZ) {
            int c0x = (minX >> 4) - 1;
            int c1x = (maxX >> 4) + 1;
            int c0z = (minZ >> 4) - 1;
            int c1z = (maxZ >> 4) + 1;
            for (int cx = c0x; cx <= c1x; cx++) {
                for (int cz = c0z; cz <= c1z; cz++) {
                    ChunkPos cp = new ChunkPos(cx, cz);
                    sl.getChunk(cx, cz);
                    sl.getChunkSource().updateChunkForced(cp, true);
                    forced.add(cp);
                }
            }
        }

        void set(int x, int y, int z, BlockState st) {
            if (y < minY || y > maxY) return;
            sl.setBlock(m.set(x, y, z), st, PLACE_FLAGS);
            Block b = st.getBlock();
            if (b instanceof CrossCollisionBlock || b instanceof WallBlock || b instanceof StairBlock) {
                connect.add(new BlockPos(x, y, z));
            }
        }

        void set(int x, int y, int z, Block b) {
            set(x, y, z, b.defaultBlockState());
        }

        void fill(int x0, int y0, int z0, int x1, int y1, int z1, BlockState st) {
            int xa = Math.min(x0, x1), xb = Math.max(x0, x1);
            int ya = Math.max(minY, Math.min(y0, y1)), yb = Math.min(maxY, Math.max(y0, y1));
            int za = Math.min(z0, z1), zb = Math.max(z0, z1);
            for (int x = xa; x <= xb; x++) {
                for (int z = za; z <= zb; z++) {
                    for (int y = ya; y <= yb; y++) {
                        set(x, y, z, st);
                    }
                }
            }
        }

        void fillFast(int x0, int y0, int z0, int x1, int y1, int z1, BlockState st) {
            int xa = Math.min(x0, x1), xb = Math.max(x0, x1);
            int ya = Math.max(minY, Math.min(y0, y1)), yb = Math.min(maxY, Math.max(y0, y1));
            int za = Math.min(z0, z1), zb = Math.max(z0, z1);
            for (int x = xa; x <= xb; x++) {
                for (int z = za; z <= zb; z++) {
                    for (int y = ya; y <= yb; y++) {
                        sl.setBlock(m.set(x, y, z), st, PLACE_FLAGS);
                    }
                }
            }
        }

        BlockState get(int x, int y, int z) {
            if (y < minY || y > maxY) return AIR;
            return sl.getBlockState(m.set(x, y, z));
        }

        void finish() {
            // Recompute neighbor shapes only for fences/walls/panes/bars/stairs.
            for (BlockPos p : connect) {
                BlockState cur = sl.getBlockState(p);
                Block b = cur.getBlock();
                if (b instanceof CrossCollisionBlock || b instanceof WallBlock || b instanceof StairBlock) {
                    BlockState updated = Block.updateFromNeighbourShapes(cur, sl, p);
                    if (!updated.isAir() && updated != cur) {
                        sl.setBlock(p, updated, PLACE_FLAGS);
                    }
                }
            }
            connect.clear();
            try {
                sl.getChunkSource().getLightEngine().runLightUpdates();
            } catch (Throwable ignored) {
                // server ticks finish any remaining light work
            }
            for (ChunkPos cp : forced) {
                sl.getChunkSource().updateChunkForced(cp, false);
            }
            forced.clear();
        }
    }

    // ------------------------------------------------------------------
    // BlockState & noise helpers
    // ------------------------------------------------------------------

    private static BlockState stair(Block b, Direction facing, Half half) {
        return b.defaultBlockState().setValue(StairBlock.FACING, facing).setValue(StairBlock.HALF, half);
    }

    private static BlockState stair(Block b, Direction facing) {
        return stair(b, facing, Half.BOTTOM);
    }

    private static BlockState stairWater(Block b, Direction facing, Half half) {
        return stair(b, facing, half).setValue(StairBlock.WATERLOGGED, true);
    }

    private static BlockState slab(Block b, SlabType type) {
        return b.defaultBlockState().setValue(SlabBlock.TYPE, type);
    }

    private static BlockState slabWater(Block b, SlabType type) {
        return slab(b, type).setValue(SlabBlock.WATERLOGGED, true);
    }

    private static BlockState log(Block b, Direction.Axis axis) {
        return b.defaultBlockState().setValue(RotatedPillarBlock.AXIS, axis);
    }

    private static BlockState shutter(Block trapdoor, Direction outwardFacing) {
        return trapdoor.defaultBlockState()
                .setValue(HorizontalDirectionalBlock.FACING, outwardFacing)
                .setValue(TrapDoorBlock.OPEN, true)
                .setValue(TrapDoorBlock.HALF, Half.BOTTOM);
    }

    private static BlockState trapTop(Block trapdoor, Direction facing) {
        return trapdoor.defaultBlockState()
                .setValue(HorizontalDirectionalBlock.FACING, facing)
                .setValue(TrapDoorBlock.OPEN, false)
                .setValue(TrapDoorBlock.HALF, Half.TOP);
    }

    private static BlockState waterlog(Block b) {
        BlockState st = b.defaultBlockState();
        return st.hasProperty(BlockStateProperties.WATERLOGGED)
                ? st.setValue(BlockStateProperties.WATERLOGGED, true) : st;
    }

    private static BlockState snowLayer(int layers) {
        return Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, Math.max(1, Math.min(8, layers)));
    }

    private static BlockState vine(Direction towardSolid) {
        return Blocks.VINE.defaultBlockState().setValue(VineBlock.getPropertyForFace(towardSolid), true);
    }

    private static BlockState glowLichen(Direction towardSolid, boolean waterlogged) {
        return Blocks.GLOW_LICHEN.defaultBlockState()
                .setValue(MultifaceBlock.getFaceProperty(towardSolid), true)
                .setValue(BlockStateProperties.WATERLOGGED, waterlogged);
    }

    private static BlockState campfire(boolean soul, boolean signal) {
        Block b = soul ? Blocks.SOUL_CAMPFIRE : Blocks.CAMPFIRE;
        return b.defaultBlockState()
                .setValue(CampfireBlock.LIT, true)
                .setValue(CampfireBlock.SIGNAL_FIRE, signal);
    }

    private static void placeDoor(Canvas c, int x, int y, int z, Block door, Direction facing) {
        BlockState base = door.defaultBlockState().setValue(DoorBlock.FACING, facing);
        c.set(x, y, z, base.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
        c.set(x, y + 1, z, base.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
    }

    private static void placeDoublePlant(Canvas c, int x, int y, int z, Block plant) {
        BlockState base = plant.defaultBlockState();
        c.set(x, y, z, base.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.LOWER));
        c.set(x, y + 1, z, base.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER));
    }

    private static void placeTallSeagrass(Canvas c, int x, int y, int z) {
        BlockState base = Blocks.TALL_SEAGRASS.defaultBlockState();
        c.set(x, y, z, base.setValue(TallSeagrassBlock.HALF, DoubleBlockHalf.LOWER));
        c.set(x, y + 1, z, base.setValue(TallSeagrassBlock.HALF, DoubleBlockHalf.UPPER));
    }

    private static BlockState pickStoneBrick(SplittableRandom rng, double mossyChance, double crackedChance) {
        double r = rng.nextDouble();
        if (r < mossyChance) return Blocks.MOSSY_STONE_BRICKS.defaultBlockState();
        if (r < mossyChance + crackedChance) return Blocks.CRACKED_STONE_BRICKS.defaultBlockState();
        return Blocks.STONE_BRICKS.defaultBlockState();
    }

    private static BlockState pickDeepslate(SplittableRandom rng) {
        double r = rng.nextDouble();
        if (r < 0.25) return Blocks.CRACKED_DEEPSLATE_BRICKS.defaultBlockState();
        if (r < 0.45) return Blocks.DEEPSLATE_TILES.defaultBlockState();
        if (r < 0.60) return Blocks.COBBLED_DEEPSLATE.defaultBlockState();
        return Blocks.DEEPSLATE_BRICKS.defaultBlockState();
    }

    private static BlockState pickBlackstone(SplittableRandom rng) {
        double r = rng.nextDouble();
        if (r < 0.05) return Blocks.GILDED_BLACKSTONE.defaultBlockState();
        if (r < 0.25) return Blocks.CRACKED_POLISHED_BLACKSTONE_BRICKS.defaultBlockState();
        if (r < 0.36) return Blocks.BLACKSTONE.defaultBlockState();
        return Blocks.POLISHED_BLACKSTONE_BRICKS.defaultBlockState();
    }

    private static double wave2(double x, double z, double seed) {
        double a = Math.sin(x * 0.13 + seed) * Math.cos(z * 0.11 - seed * 0.7);
        double b = Math.sin((x + z) * 0.07 + seed * 1.9) * 0.5;
        double c = Math.cos((x * 0.23 - z * 0.19) + seed * 0.4) * 0.25;
        return (a + b + c) / 1.75; // roughly -1..+1
    }

    private static double clamp01(double v) {
        return v <= 0.0 ? 0.0 : (v >= 1.0 ? 1.0 : v);
    }

    private static double smoothstep(double e0, double e1, double x) {
        double t = clamp01((x - e0) / (e1 - e0));
        return t * t * (3.0 - 2.0 * t);
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static double dist2(int ax, int az, int bx, int bz) {
        double dx = ax - bx, dz = az - bz;
        return dx * dx + dz * dz;
    }

    private static boolean isOpenWaterBiome(Holder<Biome> h) {
        return h.is(Biomes.OCEAN) || h.is(Biomes.DEEP_OCEAN)
                || h.is(Biomes.LUKEWARM_OCEAN) || h.is(Biomes.DEEP_LUKEWARM_OCEAN)
                || h.is(Biomes.WARM_OCEAN) || h.is(Biomes.COLD_OCEAN)
                || h.is(Biomes.DEEP_COLD_OCEAN) || h.is(Biomes.RIVER) || h.is(Biomes.BEACH);
    }

    private static boolean isSnowyBiome(Holder<Biome> h) {
        return h.is(Biomes.SNOWY_TAIGA) || h.is(Biomes.SNOWY_PLAINS) || h.is(Biomes.GROVE);
    }

    private static BlockPos findBiome(ServerLevel sl, int sx, int sy, int sz, int radius, int step, Predicate<Holder<Biome>> pred) {
        try {
            Pair<BlockPos, Holder<Biome>> hit = sl.findClosestBiome3d(pred, new BlockPos(sx, sy, sz), radius, step, step);
            return hit != null ? hit.getFirst() : null;
        } catch (Throwable t) {
            LOG.warn("[DemoScenic] findClosestBiome3d failed at ({}, {}, {}): {}", sx, sy, sz, t.toString());
            return null;
        }
    }

    private static int surfaceY(ServerLevel sl, int x, int z) {
        sl.getChunk(x >> 4, z >> 4);
        return sl.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
    }

    // ------------------------------------------------------------------
    // Procedural trees (spruce, dark oak, crimson fungus)
    // ------------------------------------------------------------------

    /** Tall tapered conifer with tiered whorls and optional snow dusting. */
    private static void buildSpruceTree(Canvas c, SplittableRandom rng, int tx, int baseY, int tz, int height, boolean snowy) {
        if (baseY <= c.minY + 2 || baseY + height + 2 >= c.maxY) return;
        // Anchor trunk a couple blocks into slope
        for (int dy = -2; dy < height - 1; dy++) {
            c.set(tx, baseY + dy, tz, Blocks.SPRUCE_LOG);
        }
        // Subtle buttress roots for tall pines
        if (height >= 16) {
            for (Direction d : Direction.Plane.HORIZONTAL) {
                if (rng.nextDouble() < 0.7) {
                    int rx = tx + d.getStepX(), rz = tz + d.getStepZ();
                    c.set(rx, baseY - 1, rz, Blocks.SPRUCE_LOG);
                    if (rng.nextDouble() < 0.65) c.set(rx, baseY, rz, Blocks.SPRUCE_LOG);
                    if (height >= 20 && rng.nextDouble() < 0.5) c.set(rx, baseY + 1, rz, Blocks.SPRUCE_LOG);
                }
            }
        }
        int crownStart = Math.max(3, height / 4 + rng.nextInt(2));
        int crownSpan = Math.max(4, height - crownStart);
        double maxRad = Math.min(4.8, 1.9 + height * 0.14);

        for (int dy = crownStart; dy <= height + 1; dy++) {
            double u = (double) (dy - crownStart) / crownSpan; // 0 at bottom, 1+ at tip
            int y = baseY + dy;
            if (u >= 0.94) {
                c.set(tx, y, tz, SPRUCE_LEAVES);
                if (snowy && dy == height + 1) c.set(tx, y + 1, tz, snowLayer(1));
                continue;
            }
            // Tiered conical silhouette (sawtooth pinch every 2-3 blocks)
            int tier = (dy - crownStart) % 3;
            double tierMul = (tier == 0) ? 1.0 : (tier == 1 ? 0.68 : 0.42);
            double r = Math.max(0.9, maxRad * (1.0 - u * 0.86) * tierMul + 0.55);
            int ri = (int) Math.ceil(r);
            for (int dx = -ri; dx <= ri; dx++) {
                for (int dz = -ri; dz <= ri; dz++) {
                    if (dx == 0 && dz == 0 && dy < height - 1) continue;
                    double d = Math.hypot(dx, dz);
                    double jitter = (rng.nextDouble() - 0.5) * 0.55;
                    if (d <= r + jitter) {
                        c.set(tx + dx, y, tz + dz, SPRUCE_LEAVES);
                    }
                }
            }
        }
        // Spire top
        c.set(tx, baseY + height + 1, tz, SPRUCE_LEAVES);
        if (snowy) {
            int ri = (int) Math.ceil(maxRad) + 1;
            for (int dx = -ri; dx <= ri; dx++) {
                for (int dz = -ri; dz <= ri; dz++) {
                    for (int dy = height + 1; dy >= crownStart; dy--) {
                        int y = baseY + dy;
                        if (c.get(tx + dx, y, tz + dz).is(Blocks.SPRUCE_LEAVES) && c.get(tx + dx, y + 1, tz + dz).isAir()) {
                            if (rng.nextDouble() < 0.78) {
                                c.set(tx + dx, y + 1, tz + dz, snowLayer(1 + (rng.nextDouble() < 0.35 ? 1 : 0)));
                            }
                            break;
                        }
                    }
                }
            }
        }
    }

    /** Broad gnarled dark oak for lush silhouette contrast alongside spruces. */
    private static void buildDarkOakTree(Canvas c, SplittableRandom rng, int tx, int baseY, int tz, int height) {
        if (baseY <= c.minY + 2 || baseY + height + 3 >= c.maxY) return;
        int trunkH = Math.max(5, height - 5);
        for (int dx = 0; dx <= 1; dx++) {
            for (int dz = 0; dz <= 1; dz++) {
                for (int dy = -2; dy < trunkH; dy++) {
                    c.set(tx + dx, baseY + dy, tz + dz, Blocks.DARK_OAK_LOG);
                }
            }
        }
        // Spreading crown lobes
        double cx = tx + 0.5, cz = tz + 0.5;
        int topY = baseY + height;
        int lobes = 5 + rng.nextInt(3);
        for (int i = 0; i < lobes; i++) {
            double ang = (Math.PI * 2.0 * i) / lobes + rng.nextDouble() * 0.5;
            double dist = 1.8 + rng.nextDouble() * 2.4;
            int lx = (int) Math.round(cx + Math.cos(ang) * dist);
            int lz = (int) Math.round(cz + Math.sin(ang) * dist);
            int ly = baseY + trunkH - 1 + rng.nextInt(3);
            // Branch stub
            int mx = (int) Math.round(cx + Math.cos(ang) * (dist * 0.55));
            int mz = (int) Math.round(cz + Math.sin(ang) * (dist * 0.55));
            c.set(mx, ly - 1, mz, Blocks.DARK_OAK_LOG);
            c.set(lx, ly, lz, Blocks.DARK_OAK_LOG);
            placeLeafBlob(c, rng, lx, ly + 1, lz, 2.8, 2.1, DARK_OAK_LEAVES);
        }
        placeLeafBlob(c, rng, (int) Math.round(cx), topY - 1, (int) Math.round(cz), 3.6, 2.4, DARK_OAK_LEAVES);
    }

    private static void placeLeafBlob(Canvas c, SplittableRandom rng, int cx, int cy, int cz, double rx, double ry, BlockState leaf) {
        int rxi = (int) Math.ceil(rx), ryi = (int) Math.ceil(ry);
        for (int dx = -rxi; dx <= rxi; dx++) {
            for (int dy = -ryi; dy <= ryi; dy++) {
                for (int dz = -rxi; dz <= rxi; dz++) {
                    double n = (dx * dx) / (rx * rx) + (dy * dy) / (ry * ry) + (dz * dz) / (rx * rx);
                    if (n <= 0.92 + rng.nextDouble() * 0.25) {
                        BlockState cur = c.get(cx + dx, cy + dy, cz + dz);
                        if (cur.isAir() || cur.is(Blocks.SNOW)) {
                            c.set(cx + dx, cy + dy, cz + dz, leaf);
                        }
                    }
                }
            }
        }
    }

    /** Twisted crimson fungus tree with glowing shroomlights and weeping vines. */
    private static void buildCrimsonTree(Canvas c, SplittableRandom rng, int tx, int baseY, int tz, int height) {
        int x = tx, z = tz;
        for (int dy = 0; dy < height; dy++) {
            if (dy == height / 2 && rng.nextBoolean()) {
                x += rng.nextBoolean() ? 1 : -1;
            }
            c.set(x, baseY + dy, z, Blocks.CRIMSON_STEM);
        }
        int capY = baseY + height - 2;
        int r = height >= 7 ? 3 : 2;
        for (int dy = 0; dy <= 2; dy++) {
            int rr = (dy == 2) ? Math.max(1, r - 1) : r;
            for (int dx = -rr; dx <= rr; dx++) {
                for (int dz = -rr; dz <= rr; dz++) {
                    if (Math.abs(dx) == rr && Math.abs(dz) == rr && (dy == 2 || rng.nextBoolean())) continue;
                    if (dy == 0 && Math.abs(dx) < rr && Math.abs(dz) < rr) continue;
                    int px = x + dx, py = capY + dy, pz = z + dz;
                    BlockState st = (dy == 1 && rng.nextDouble() < 0.22)
                            ? Blocks.SHROOMLIGHT.defaultBlockState()
                            : Blocks.NETHER_WART_BLOCK.defaultBlockState();
                    c.set(px, py, pz, st);
                    if (dy == 0 && rng.nextDouble() < 0.24) {
                        int vLen = 1 + rng.nextInt(4);
                        hangWeepingVine(c, px, py - 1, pz, vLen);
                    }
                }
            }
        }
        c.set(x, capY + 1, z, Blocks.SHROOMLIGHT);
    }

    private static void hangWeepingVine(Canvas c, int x, int startY, int z, int len) {
        for (int i = 0; i < len; i++) {
            int y = startY - i;
            if (!c.get(x, y, z).isAir()) break;
            boolean tip = (i == len - 1) || !c.get(x, y - 1, z).isAir();
            if (tip) {
                c.set(x, y, z, Blocks.WEEPING_VINES.defaultBlockState().setValue(GrowingPlantHeadBlock.AGE, 25));
                break;
            }
            c.set(x, y, z, Blocks.WEEPING_VINES_PLANT);
        }
    }

    private static void placeLanternPost(Canvas c, int x, int baseY, int z, int height, Direction armDir, boolean soul) {
        c.set(x, baseY, z, Blocks.STONE_BRICK_WALL);
        for (int dy = 1; dy <= height; dy++) {
            c.set(x, baseY + dy, z, Blocks.SPRUCE_FENCE);
        }
        int ax = x + armDir.getStepX();
        int az = z + armDir.getStepZ();
        c.set(ax, baseY + height, az, Blocks.SPRUCE_FENCE);
        c.set(x, baseY + height + 1, z, trapTop(Blocks.SPRUCE_TRAPDOOR, armDir));
        c.set(ax, baseY + height - 1, az, soul ? SOUL_LANTERN_HANG : LANTERN_HANG);
    }

    // ------------------------------------------------------------------
    // 1. SUNSET COVE (+ DUSK BRIDGE)
    // ------------------------------------------------------------------

    private static int[] findSunsetCoveOrigin(ServerLevel sl) {
        BlockPos hit = findBiome(sl, 180, SEA_Y, 0, 1200, 64, DemoScenicBuilder::isOpenWaterBiome);
        if (hit == null) return new int[]{200, 0};
        // Prefer keeping open water stretching due WEST (-X)
        int bx = hit.getX(), bz = hit.getZ();
        for (int shift = 0; shift <= 128; shift += 32) {
            int tx = bx + shift;
            int westH = surfaceY(sl, tx - 120, bz);
            int westH2 = surfaceY(sl, tx - 150, bz);
            if (westH <= SEA_Y + 2 && westH2 <= SEA_Y + 4) {
                return new int[]{tx, bz};
            }
        }
        return new int[]{bx, bz};
    }

    private static List<SceneSpec> buildSunsetCove(ServerLevel sl, int cx, int cz, SplittableRandom rng) {
        Canvas c = new Canvas(sl);
        int minX = cx - 110, maxX = cx + 26;
        int minZ = cz - 46, maxZ = cz + 46;
        c.preload(minX, minZ, maxX, maxZ);
        try {
            // 1. Sculpt mirror cove basin (open west channel for setting sun & godrays)
            // Note: facing WEST (yaw=+90), LEFT = SOUTH (+Z), RIGHT = NORTH (-Z).
            for (int x = minX; x <= maxX; x++) {
                double dx = x - cx;
                for (int z = minZ; z <= maxZ; z++) {
                    double dz = z - cz;
                    double n = wave2(x, z, 1.3);
                    double blend = 1.0 - Math.max(
                            smoothstep(96, 110, -dx),
                            Math.max(smoothstep(14, 26, dx), smoothstep(34, 46, Math.abs(dz)))
                    );
                    if (blend <= 0.0) continue;

                    // Elliptical cove opening wide toward -X, pushed slightly calmer/wider on right (-Z)
                    double zHalf = (dz < 0)
                            ? 22.0 + 7.5 * smoothstep(0, 45, -dx) + 3.2 * n
                            : 14.5 + 8.5 * smoothstep(0, 52, -dx) + 3.0 * n;
                    double eastEdge = 7.0 + 3.0 * n;
                    boolean inWestCorridor = dx < -6 && Math.abs(dz) < 16.5;

                    double edgeDistZ = zHalf - Math.abs(dz);
                    double edgeDistX = eastEdge - dx;
                    double shoreDist = Math.min(edgeDistZ, edgeDistX);
                    if (inWestCorridor && dx < -36) shoreDist = Math.max(shoreDist, 10.0);

                    // Sculpt two scenic rocky pine islets flanking the far west sunset gap
                    double islL = Math.hypot((dx + 56.0) / 5.5, (dz - 17.5) / 4.2) + n * 0.16;
                    double islR = Math.hypot((dx + 64.0) / 6.0, (dz + 21.0) / 4.8) + n * 0.16;
                    boolean onIslet = islL < 1.0 || islR < 1.0;

                    int natH = surfaceY(sl, x, z);
                    int clearTop = Math.max(natH + 14, SEA_Y + 34);

                    if (shoreDist > 0.0 && !onIslet) {
                        // Underwater basin
                        double depth = 1.5 + 6.5 * smoothstep(0.0, 11.0, shoreDist) + n * 1.1;
                        int bedY = Math.max(SEA_Y - 8, (int) Math.round(SEA_Y - depth));
                        c.set(x, bedY - 2, z, Blocks.STONE);
                        c.set(x, bedY - 1, z, Blocks.SANDSTONE);
                        BlockState bed = (depth < 3.0 || rng.nextDouble() < 0.72)
                                ? Blocks.SAND.defaultBlockState()
                                : (rng.nextDouble() < 0.65 ? Blocks.GRAVEL.defaultBlockState() : Blocks.CLAY.defaultBlockState());
                        c.set(x, bedY, z, bed);
                        c.fillFast(x, bedY + 1, z, x, SEA_Y, z, WATER);
                        c.fillFast(x, SEA_Y + 1, z, x, clearTop, z, AIR);
                    } else {
                        // Sculpted lush bank / pine ridge / islet
                        double targetH;
                        if (onIslet) {
                            double id = Math.min(islL, islR);
                            targetH = SEA_Y + 1.2 + (1.0 - id) * 3.8;
                        } else if (dz > 0) {
                            // Left (+Z) dramatic mossy pine ridge framing the cove
                            targetH = SEA_Y + 1.0 + 10.5 * smoothstep(0.0, 22.0, -shoreDist) + n * 2.2;
                        } else {
                            // Right (-Z) calmer low grassy headland (keeps right 28% open for B drawer)
                            targetH = SEA_Y + 1.0 + 5.5 * smoothstep(0.0, 20.0, -shoreDist) + n * 1.6;
                            // Flatten cabin terrace around (cx - 42, cz - 28)
                            double cabD = Math.hypot((dx + 42.0) / 7.5, (dz + 28.0) / 6.0);
                            if (cabD < 1.2) {
                                double f = smoothstep(1.2, 0.75, cabD);
                                targetH = targetH * (1.0 - f) + (SEA_Y + 2.0) * f;
                            }
                        }
                        // Ensure eastern camera shore stays gentle behind camera
                        if (dx > 0 && Math.abs(dz) < 12) {
                            targetH = Math.min(targetH, SEA_Y + 2.5 + 0.25 * dx);
                        }
                        // Keep far west horizon channel completely clear
                        if (dx < -78 && Math.abs(dz) < 22) {
                            targetH = SEA_Y - 4;
                        }
                        int h = (int) Math.round(natH * (1.0 - blend) + targetH * blend);
                        if (h <= SEA_Y) {
                            c.set(x, h - 1, z, Blocks.SANDSTONE);
                            c.set(x, h, z, Blocks.SAND);
                            c.fillFast(x, h + 1, z, x, SEA_Y, z, WATER);
                            c.fillFast(x, SEA_Y + 1, z, x, clearTop, z, AIR);
                        } else {
                            int fillFrom = Math.min(natH - 1, h - 4);
                            c.fillFast(x, Math.max(SEA_Y - 6, fillFrom), z, x, h - 3, z, Blocks.STONE.defaultBlockState());
                            c.fillFast(x, h - 2, z, x, h - 1, z, Blocks.DIRT.defaultBlockState());
                            BlockState top;
                            if (h == SEA_Y + 1 && shoreDist > -2.2 && !onIslet && rng.nextDouble() < 0.65) {
                                top = Blocks.SAND.defaultBlockState();
                            } else if (onIslet && rng.nextDouble() < 0.35) {
                                top = Blocks.MOSSY_COBBLESTONE.defaultBlockState();
                            } else if (n > 0.38 || (h > SEA_Y + 5 && rng.nextDouble() < 0.35)) {
                                top = Blocks.PODZOL.defaultBlockState();
                            } else if (rng.nextDouble() < 0.24) {
                                top = Blocks.MOSS_BLOCK.defaultBlockState();
                            } else {
                                top = Blocks.GRASS_BLOCK.defaultBlockState();
                            }
                            c.set(x, h, z, top);
                            c.fillFast(x, h + 1, z, x, clearTop, z, AIR);
                        }
                    }
                }
            }

            // 2. Underwater aquatic details (seagrass, kelp, glowing sea pickles, lily pads)
            for (int x = cx - 76; x <= cx + 6; x++) {
                for (int z = cz - 30; z <= cz + 26; z++) {
                    if (!c.get(x, SEA_Y, z).is(Blocks.WATER)) continue;
                    int bedY = SEA_Y - 1;
                    while (bedY > SEA_Y - 10 && c.get(x, bedY, z).is(Blocks.WATER)) bedY--;
                    int depth = SEA_Y - bedY;
                    if (depth < 2) continue;
                    double r = rng.nextDouble();
                    if (depth >= 4 && r < 0.022 && (Math.abs(z - cz) > 6 || x < cx - 32)) {
                        int kLen = Math.min(depth - 1, 2 + rng.nextInt(4));
                        for (int k = 1; k < kLen; k++) c.set(x, bedY + k, z, Blocks.KELP_PLANT);
                        c.set(x, bedY + kLen, z, Blocks.KELP.defaultBlockState().setValue(GrowingPlantHeadBlock.AGE, 25));
                    } else if (r < 0.14) {
                        if (depth >= 3 && rng.nextDouble() < 0.35) placeTallSeagrass(c, x, bedY + 1, z);
                        else c.set(x, bedY + 1, z, Blocks.SEAGRASS);
                    } else if (depth <= 5 && r < 0.148 && Math.abs(z - cz) > 5) {
                        int cnt = 2 + rng.nextInt(3);
                        c.set(x, bedY + 1, z, Blocks.SEA_PICKLE.defaultBlockState()
                                .setValue(SeaPickleBlock.PICKLES, cnt)
                                .setValue(SeaPickleBlock.WATERLOGGED, true));
                    }
                    // Floating lily pads tucked near the quiet south shore (keep center mirror clean)
                    if (z > cz + 10 && x > cx - 36 && x < cx - 2 && depth <= 3 && rng.nextDouble() < 0.05) {
                        c.set(x, SEA_Y + 1, z, Blocks.LILY_PAD);
                    }
                }
            }

            // 3. Weathered spruce & stone-brick lakeside pier (left foreground, +Z)
            int deckY = SEA_Y + 1;
            // Stone-brick abutment anchoring into the south-east shore
            for (int x = cx - 4; x <= cx - 1; x++) {
                for (int z = cz + 12; z <= cz + 16; z++) {
                    c.fill(x, SEA_Y - 3, z, x, deckY, z, pickStoneBrick(rng, 0.35, 0.25));
                    c.fillFast(x, deckY + 1, z, x, deckY + 6, z, AIR);
                }
            }
            c.set(cx - 2, deckY, cz + 12, stair(Blocks.MOSSY_STONE_BRICK_STAIRS, Direction.SOUTH));
            c.set(cx - 3, deckY, cz + 12, stair(Blocks.STONE_BRICK_STAIRS, Direction.SOUTH));

            // Approach boardwalk stretching from shore (+Z) north-west out to z = cz + 7
            for (int z = cz + 7; z <= cz + 12; z++) {
                for (int x = cx - 7; x <= cx - 4; x++) {
                    placePierPlank(c, rng, x, deckY, z);
                }
            }
            // Main pier walkway extending west along z = cz + 5..cz + 8 out to x = cx - 21
            for (int x = cx - 21; x <= cx - 6; x++) {
                for (int z = cz + 5; z <= cz + 8; z++) {
                    placePierPlank(c, rng, x, deckY, z);
                }
            }
            // T-head lookout deck at x = cx - 22..cx - 17, z = cz + 2..cz + 9
            for (int x = cx - 23; x <= cx - 17; x++) {
                for (int z = cz + 2; z <= cz + 9; z++) {
                    placePierPlank(c, rng, x, deckY, z);
                }
            }
            // Dark spruce pilings driven down into the seabed
            int[][] pilings = {
                    {cx - 7, cz + 12}, {cx - 4, cz + 12},
                    {cx - 7, cz + 8}, {cx - 4, cz + 8},
                    {cx - 12, cz + 8}, {cx - 12, cz + 5},
                    {cx - 17, cz + 9}, {cx - 17, cz + 5},
                    {cx - 23, cz + 9}, {cx - 23, cz + 5}, {cx - 23, cz + 2},
                    {cx - 17, cz + 2},
            };
            for (int[] p : pilings) {
                for (int y = SEA_Y - 7; y <= deckY + 1; y++) {
                    c.set(p[0], y, p[1], Blocks.SPRUCE_LOG);
                }
            }
            // Weathered low fence railing segments along the south/outer edges
            for (int x = cx - 16; x <= cx - 13; x++) c.set(x, deckY + 1, cz + 8, Blocks.SPRUCE_FENCE);
            for (int x = cx - 22; x <= cx - 18; x++) c.set(x, deckY + 1, cz + 9, Blocks.SPRUCE_FENCE);
            for (int z = cz + 9; z <= cz + 11; z++) c.set(cx - 4, deckY + 1, z, Blocks.SPRUCE_FENCE);
            c.set(cx - 12, deckY + 1, cz + 5, Blocks.OAK_FENCE);
            c.set(cx - 11, deckY + 1, cz + 5, Blocks.OAK_FENCE);

            // Tall hanging-lantern posts on the pier casting glowing water reflections
            placePierLanternPost(c, cx - 7, deckY, cz + 8, 3, Direction.NORTH);
            placePierLanternPost(c, cx - 12, deckY, cz + 5, 3, Direction.NORTH);
            placePierLanternPost(c, cx - 17, deckY, cz + 2, 3, Direction.NORTH);
            placePierLanternPost(c, cx - 23, deckY, cz + 2, 4, Direction.WEST);
            c.set(cx - 23, deckY + 2, cz + 9, LANTERN_STAND);
            c.set(cx - 4, deckY + 2, cz + 12, LANTERN_STAND);

            // Cozy crackling campfire hearth, bench, barrel, and flower pots on T-head
            c.set(cx - 20, deckY, cz + 6, Blocks.STONE_BRICKS);
            c.set(cx - 20, deckY + 1, cz + 6, campfire(false, false));
            c.set(cx - 19, deckY + 1, cz + 7, stair(Blocks.SPRUCE_STAIRS, Direction.NORTH));
            c.set(cx - 20, deckY + 1, cz + 7, stair(Blocks.SPRUCE_STAIRS, Direction.NORTH));
            c.set(cx - 21, deckY + 1, cz + 8, Blocks.BARREL);
            c.set(cx - 22, deckY + 1, cz + 8, Blocks.POTTED_FERN);
            c.set(cx - 18, deckY + 1, cz + 8, Blocks.POTTED_POPPY);
            c.set(cx - 17, deckY + 2, cz + 9, Blocks.POTTED_SPRUCE_SAPLING);

            // 4. Distant glowing lantern-lit wooden cabin silhouette on the far right (-Z) shore
            buildDistantCabin(c, cx - 42, SEA_Y + 2, cz - 28);

            // 5. Tall dramatic silhouetted spruce & dark-oak trees (framing open central west gap!)
            int[][] leftTrees = {
                    {cx - 56, cz + 17, 19, 0}, {cx - 54, cz + 19, 13, 0},
                    {cx - 66, cz + 22, 23, 0}, {cx - 60, cz + 26, 17, 1},
                    {cx - 49, cz + 22, 21, 0}, {cx - 42, cz + 20, 15, 0},
                    {cx - 45, cz + 28, 24, 0}, {cx - 35, cz + 24, 18, 1},
                    {cx - 29, cz + 20, 16, 0}, {cx - 31, cz + 30, 22, 0},
                    {cx - 22, cz + 23, 19, 0}, {cx - 16, cz + 19, 14, 0},
                    {cx - 17, cz + 28, 23, 0}, {cx - 9, cz + 22, 17, 1},
                    {cx - 11, cz + 31, 21, 0}, {cx - 2, cz + 24, 18, 0},
                    {cx + 5, cz + 20, 20, 0}, {cx - 72, cz + 28, 22, 0},
            };
            for (int[] t : leftTrees) {
                int gy = findSolidGroundY(c, t[0], t[1], SEA_Y + 1, SEA_Y + 22);
                if (gy < 0) continue;
                if (t[3] == 1) buildDarkOakTree(c, rng, t[0], gy + 1, t[1], t[2]);
                else buildSpruceTree(c, rng, t[0], gy + 1, t[1], t[2], false);
            }
            // Right-side (-Z) framing pines — pushed further back to keep right 28% calm for B drawer
            int[][] rightTrees = {
                    {cx - 64, cz - 21, 20, 0}, {cx - 67, cz - 24, 14, 0},
                    {cx - 74, cz - 27, 23, 0}, {cx - 56, cz - 30, 18, 0},
                    {cx - 51, cz - 34, 22, 0}, {cx - 35, cz - 34, 17, 1},
                    {cx - 29, cz - 31, 15, 0}, {cx - 22, cz - 33, 20, 0},
                    {cx - 14, cz - 30, 16, 0}, {cx - 8, cz - 34, 19, 0},
            };
            for (int[] t : rightTrees) {
                int gy = findSolidGroundY(c, t[0], t[1], SEA_Y + 1, SEA_Y + 22);
                if (gy < 0) continue;
                if (t[3] == 1) buildDarkOakTree(c, rng, t[0], gy + 1, t[1], t[2]);
                else buildSpruceTree(c, rng, t[0], gy + 1, t[1], t[2], false);
            }

            // 6. Bank foliage: ferns, short grass, moss carpet, flowers, and shoreline sugar cane
            Block[] flowers = {Blocks.POPPY, Blocks.DANDELION, Blocks.OXEYE_DAISY, Blocks.CORNFLOWER};
            for (int x = cx - 70; x <= cx + 12; x++) {
                for (int z = cz - 36; z <= cz + 34; z++) {
                    // Skip pier abutment & distant cabin footprint
                    if (x >= cx - 5 && x <= cx && z >= cz + 11 && z <= cz + 17) continue;
                    if (x >= cx - 47 && x <= cx - 37 && z >= cz - 32 && z <= cz - 24) continue;
                    int gy = findSolidGroundY(c, x, z, SEA_Y + 1, SEA_Y + 20);
                    if (gy < 0 || !c.get(x, gy + 1, z).isAir()) continue;
                    BlockState ground = c.get(x, gy, z);
                    boolean nextWater = gy == SEA_Y + 1 && (
                            c.get(x + 1, SEA_Y, z).is(Blocks.WATER) || c.get(x - 1, SEA_Y, z).is(Blocks.WATER)
                                    || c.get(x, SEA_Y, z + 1).is(Blocks.WATER) || c.get(x, SEA_Y, z - 1).is(Blocks.WATER));
                    if (nextWater && (ground.is(Blocks.SAND) || ground.is(Blocks.GRASS_BLOCK) || ground.is(Blocks.DIRT))
                            && rng.nextDouble() < 0.22) {
                        int ch = 2 + rng.nextInt(3);
                        for (int k = 1; k <= ch; k++) {
                            if (c.get(x, gy + k, z).isAir()) c.set(x, gy + k, z, Blocks.SUGAR_CANE);
                        }
                        continue;
                    }
                    if (!ground.is(Blocks.GRASS_BLOCK) && !ground.is(Blocks.PODZOL) && !ground.is(Blocks.MOSS_BLOCK)) continue;
                    double r = rng.nextDouble();
                    if (r < 0.14) c.set(x, gy + 1, z, Blocks.FERN);
                    else if (r < 0.24) c.set(x, gy + 1, z, Blocks.SHORT_GRASS);
                    else if (r < 0.28 && c.get(x, gy + 2, z).isAir()) placeDoublePlant(c, x, gy + 1, z, Blocks.LARGE_FERN);
                    else if (r < 0.32 && ground.is(Blocks.GRASS_BLOCK)) c.set(x, gy + 1, z, flowers[rng.nextInt(flowers.length)]);
                    else if (r < 0.345) c.set(x, gy + 1, z, Blocks.MOSS_CARPET);
                    else if (r < 0.355 && ground.is(Blocks.GRASS_BLOCK)) {
                        c.set(x, gy + 1, z, Blocks.SWEET_BERRY_BUSH.defaultBlockState().setValue(SweetBerryBushBlock.AGE, 3));
                    }
                }
            }
        } finally {
            c.finish();
        }

        // Low over-water camera looking due WEST (+90 deg) through the pine godray gap.
        SceneSpec sunset = new SceneSpec(
                "sunset_cove", "overworld", 12250L,
                cx + 2.5, 65.0, cz + 1.5, 86.5f, -2.2f,
                cx - 4.5, 65.6, cz - 1.0, 91.5f, -0.8f
        );
        // Closer golden-dusk pier framing with calm open water on the right 28% for the B drawer.
        SceneSpec dusk = new SceneSpec(
                "dusk_bridge", "overworld", 12650L,
                cx - 3.5, 64.9, cz + 0.5, 91.0f, -1.2f,
                cx - 9.0, 65.4, cz - 1.5, 95.5f, -0.2f
        );
        return List.of(sunset, dusk);
    }

    private static void placePierPlank(Canvas c, SplittableRandom rng, int x, int y, int z) {
        double r = rng.nextDouble();
        BlockState st = (r < 0.60) ? Blocks.SPRUCE_PLANKS.defaultBlockState()
                : (r < 0.85 ? slab(Blocks.SPRUCE_SLAB, SlabType.TOP) : slab(Blocks.OAK_SLAB, SlabType.TOP));
        c.set(x, y, z, st);
        c.fillFast(x, y + 1, z, x, y + 6, z, AIR);
    }

    private static void placePierLanternPost(Canvas c, int x, int deckY, int z, int h, Direction arm) {
        c.set(x, deckY + 1, z, Blocks.SPRUCE_LOG);
        for (int dy = 2; dy <= h; dy++) c.set(x, deckY + dy, z, Blocks.SPRUCE_FENCE);
        c.set(x + arm.getStepX(), deckY + h, z + arm.getStepZ(), Blocks.SPRUCE_FENCE);
        c.set(x, deckY + h + 1, z, trapTop(Blocks.SPRUCE_TRAPDOOR, arm));
        c.set(x + arm.getStepX(), deckY + h - 1, z + arm.getStepZ(), LANTERN_HANG);
    }

    /** Small cozy lantern-lit wooden cabin silhouette on the far northern shore. */
    private static void buildDistantCabin(Canvas c, int cx, int baseY, int cz) {
        int x0 = cx - 3, x1 = cx + 3, z0 = cz - 2, z1 = cz + 2;
        c.fillFast(x0 - 1, baseY + 1, z0 - 1, x1 + 1, baseY + 9, z1 + 1, AIR);
        c.fill(x0, baseY - 2, z0, x1, baseY, z1, Blocks.COBBLED_DEEPSLATE.defaultBlockState());
        for (int y = baseY + 1; y <= baseY + 3; y++) {
            for (int x = x0; x <= x1; x++) {
                for (int z = z0; z <= z1; z++) {
                    boolean edgeX = (x == x0 || x == x1);
                    boolean edgeZ = (z == z0 || z == z1);
                    if (!edgeX && !edgeZ) continue;
                    if (edgeX && edgeZ) c.set(x, y, z, Blocks.DARK_OAK_LOG);
                    else c.set(x, y, z, Blocks.SPRUCE_PLANKS);
                }
            }
        }
        // Warm recessed glowing windows facing the cove (+Z)
        for (int wx : new int[]{cx - 2, cx, cx + 2}) {
            c.set(wx, baseY + 2, z1 - 1, Blocks.GLOWSTONE);
            c.set(wx, baseY + 2, z1, Blocks.SPRUCE_FENCE);
        }
        c.set(x1 - 1, baseY + 2, cz, Blocks.GLOWSTONE);
        c.set(x1, baseY + 2, cz, Blocks.SPRUCE_FENCE);
        // Pitched gable roof (ridge along X)
        for (int step = 0; step <= 3; step++) {
            int ry = baseY + 4 + step;
            for (int x = x0 - 1; x <= x1 + 1; x++) {
                int zn = z0 - 1 + step;
                int zs = z1 + 1 - step;
                if (zn < zs) {
                    c.set(x, ry, zn, stair(Blocks.DARK_OAK_STAIRS, Direction.SOUTH));
                    c.set(x, ry, zs, stair(Blocks.DARK_OAK_STAIRS, Direction.NORTH));
                } else if (zn == zs) {
                    c.set(x, ry, zn, slab(Blocks.DARK_OAK_SLAB, SlabType.BOTTOM));
                }
            }
            for (int z = z0 + step; z <= z1 - step; z++) {
                c.set(x0, ry, z, Blocks.SPRUCE_PLANKS);
                c.set(x1, ry, z, Blocks.SPRUCE_PLANKS);
            }
        }
        // Chimney with rising campfire smoke
        c.fill(x0 + 1, baseY + 1, z0, x0 + 1, baseY + 8, z0, Blocks.COBBLESTONE.defaultBlockState());
        c.set(x0 + 1, baseY + 8, z0, Blocks.HAY_BLOCK);
        c.set(x0 + 1, baseY + 9, z0, campfire(false, true));
        // Tiny warm lantern dock on the cove edge
        for (int z = z1 + 1; z <= z1 + 6; z++) {
            c.set(cx, SEA_Y + 1, z, Blocks.SPRUCE_PLANKS);
        }
        for (int y = SEA_Y - 3; y <= SEA_Y + 3; y++) c.set(cx + 1, y, z1 + 6, Blocks.SPRUCE_FENCE);
        c.set(cx, SEA_Y + 3, z1 + 6, Blocks.SPRUCE_FENCE);
        c.set(cx, SEA_Y + 2, z1 + 6, LANTERN_HANG);
        c.set(cx - 2, baseY + 1, z1 + 1, LANTERN_STAND);
    }

    // ------------------------------------------------------------------
    // 2. MOONLIT OCEAN ARCHWAY RUINS
    // ------------------------------------------------------------------

    private static int[] findMoonRuinsOrigin(ServerLevel sl, int coveX, int coveZ) {
        BlockPos hit = findBiome(sl, coveX + 40, SEA_Y, coveZ + 250, 900, 64, DemoScenicBuilder::isOpenWaterBiome);
        if (hit != null && dist2(hit.getX(), hit.getZ(), coveX, coveZ) >= 220 * 220) {
            return new int[]{hit.getX(), hit.getZ()};
        }
        return new int[]{coveX + 40, coveZ + 250};
    }

    private static SceneSpec buildMoonRuins(ServerLevel sl, int cx, int cz, SplittableRandom rng) {
        Canvas c = new Canvas(sl);
        int minX = cx - 44, maxX = cx + 96;
        int minZ = cz - 46, maxZ = cz + 46;
        c.preload(minX, minZ, maxX, maxZ);
        try {
            // 1. Open mirror ocean basin with completely unobstructed EAST horizon for the rising full moon
            for (int x = minX; x <= maxX; x++) {
                double dx = x - cx;
                for (int z = minZ; z <= maxZ; z++) {
                    double dz = z - cz;
                    double n = wave2(x, z, 2.7);
                    double blend = 1.0 - Math.max(
                            Math.max(smoothstep(32, 44, -dx), smoothstep(82, 96, dx)),
                            smoothstep(34, 46, Math.abs(dz))
                    );
                    if (blend <= 0.0) continue;
                    int natH = surfaceY(sl, x, z);
                    int clearTop = Math.max(natH + 14, SEA_Y + 34);
                    int bedY = SEA_Y - 7 + (int) Math.round(n * 1.5);
                    if (blend < 0.99) {
                        bedY = (int) Math.round(natH * (1.0 - blend) + bedY * blend);
                    }
                    if (bedY < SEA_Y) {
                        c.set(x, bedY - 1, z, Blocks.STONE);
                        c.set(x, bedY, z, rng.nextDouble() < 0.65 ? Blocks.GRAVEL : Blocks.SAND);
                        c.fillFast(x, bedY + 1, z, x, SEA_Y, z, WATER);
                        c.fillFast(x, SEA_Y + 1, z, x, clearTop, z, AIR);
                    }
                }
            }

            // 2. Tiny weathered mossy island plinth & sunken western stone steps
            for (int dx = -12; dx <= 12; dx++) {
                for (int dz = -13; dz <= 13; dz++) {
                    double n = wave2(cx + dx, cz + dz, 3.1) * 0.18;
                    double d = Math.hypot(dx / 9.5, dz / 11.5) + n;
                    if (d > 1.0) continue;
                    int x = cx + dx, z = cz + dz;
                    int topY = (d < 0.55) ? SEA_Y + 2 : (d < 0.80 ? SEA_Y + 1 : SEA_Y);
                    for (int y = SEA_Y - 7; y <= topY - 1; y++) {
                        c.set(x, y, z, rng.nextDouble() < 0.45 ? Blocks.MOSSY_COBBLESTONE : Blocks.COBBLESTONE);
                    }
                    BlockState top;
                    if (topY == SEA_Y + 2) {
                        top = rng.nextDouble() < 0.7 ? pickStoneBrick(rng, 0.5, 0.25) : Blocks.MOSS_BLOCK.defaultBlockState();
                    } else if (topY == SEA_Y + 1) {
                        top = rng.nextDouble() < 0.5 ? Blocks.MOSS_BLOCK.defaultBlockState()
                                : pickStoneBrick(rng, 0.55, 0.2);
                    } else {
                        top = pickStoneBrick(rng, 0.65, 0.15);
                    }
                    c.set(x, topY, z, top);
                    c.fillFast(x, topY + 1, z, x, SEA_Y + 22, z, AIR);
                }
            }
            // Sunken mossy approach steps on the west side (-X)
            for (int dz = -2; dz <= 2; dz++) {
                c.set(cx - 5, SEA_Y + 2, cz + dz, stair(Blocks.MOSSY_STONE_BRICK_STAIRS, Direction.EAST));
                c.set(cx - 7, SEA_Y + 1, cz + dz, stair(Blocks.STONE_BRICK_STAIRS, Direction.EAST));
                c.set(cx - 9, SEA_Y, cz + dz, stairWater(Blocks.MOSSY_STONE_BRICK_STAIRS, Direction.EAST, Half.BOTTOM));
                c.set(cx - 6, SEA_Y + 1, cz + dz, pickStoneBrick(rng, 0.5, 0.2));
                c.set(cx - 8, SEA_Y, cz + dz, pickStoneBrick(rng, 0.6, 0.2));
            }
            // Sunken luminous prismarine/sea-lantern rune accents beneath clear water
            for (int dz : new int[]{-4, 0, 4}) {
                c.set(cx - 11, SEA_Y - 2, cz + dz, Blocks.DARK_PRISMARINE);
                c.set(cx - 10, SEA_Y - 2, cz + dz, Blocks.SEA_LANTERN);
            }
            c.set(cx - 14, SEA_Y - 2, cz, Blocks.SEA_LANTERN);
            c.set(cx - 15, SEA_Y - 2, cz, Blocks.PRISMARINE_BRICKS);

            // 3. Main grand ancient stone-brick & deepslate archway (x = cx + 2, spanning z = cz - 7..cz + 7)
            buildRuinedArch(c, rng, cx + 2, SEA_Y + 2, cz, 7, 15, true);

            // 4. Secondary weathered flanking archway (x = cx + 16, slightly offset south-east)
            buildRuinedArch(c, rng, cx + 16, SEA_Y + 1, cz + 5, 5, 11, false);

            // 5. Mossy ancient monolith pillars rising straight out of the dark mirror ocean
            int[][] monoliths = {
                    {cx - 11, cz - 10, 8},
                    {cx - 9, cz + 12, 6},
                    {cx + 9, cz - 15, 10},
                    {cx + 23, cz + 14, 9},
                    {cx + 28, cz - 11, 11},
                    {cx + 38, cz + 2, 7},
            };
            for (int[] mp : monoliths) {
                buildRuinedPillar(c, rng, mp[0], mp[1], mp[2]);
            }

            // 6. Luminous cyan SEA_LANTERN & SOUL_LANTERN central shrine (Solas-inspired focal point)
            int sx = cx + 2, sy = SEA_Y + 2, sz = cz;
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (Math.abs(dx) == 2 && Math.abs(dz) == 2) continue;
                    c.set(sx + dx, sy, sz + dz, Blocks.DEEPSLATE_TILES);
                }
            }
            c.set(sx, sy + 1, sz, Blocks.CHISELED_STONE_BRICKS);
            c.set(sx, sy + 2, sz, Blocks.SEA_LANTERN);
            c.set(sx, sy + 3, sz, Blocks.SEA_LANTERN);
            c.set(sx, sy + 4, sz, Blocks.DARK_PRISMARINE);
            c.set(sx, sy + 5, sz, SOUL_LANTERN_STAND);
            for (Direction d : Direction.Plane.HORIZONTAL) {
                int px = sx + d.getStepX(), pz = sz + d.getStepZ();
                c.set(px, sy + 1, pz, stair(Blocks.DEEPSLATE_BRICK_STAIRS, d.getOpposite()));
                c.set(px + d.getClockWise().getStepX(), sy + 1, pz + d.getClockWise().getStepZ(), Blocks.DEEPSLATE_BRICK_WALL);
                c.set(px + d.getClockWise().getStepX(), sy + 2, pz + d.getClockWise().getStepZ(), Blocks.DEEPSLATE_BRICK_WALL);
            }
            // Flanking cyan soul-lantern & soul-campfire altar braziers
            for (int dz : new int[]{-3, 3}) {
                c.set(sx - 1, sy, sz + dz, Blocks.DEEPSLATE_BRICKS);
                c.set(sx - 1, sy + 1, sz + dz, Blocks.SOUL_SOIL);
                c.set(sx - 1, sy + 2, sz + dz, campfire(true, false));
                c.set(sx - 2, sy + 1, sz + dz, stair(Blocks.DEEPSLATE_BRICK_STAIRS, Direction.EAST, Half.TOP));
            }
            c.set(sx + 1, sy + 1, sz - 2, SOUL_LANTERN_STAND);
            c.set(sx + 1, sy + 1, sz + 2, SOUL_LANTERN_STAND);
            // Hanging chained soul lantern dangling beneath the main arch crown
            for (int y = sy + 10; y <= sy + 13; y++) {
                if (c.get(sx, y, sz).isAir()) c.set(sx, y, sz, CHAIN_Y);
            }
            c.set(sx, sy + 9, sz, SOUL_LANTERN_HANG);

            // 7. Contrasting warm amber lanterns on the low sunken steps & foreground ruins
            c.set(cx - 5, SEA_Y + 3, cz - 3, Blocks.MOSSY_STONE_BRICK_WALL);
            c.set(cx - 5, SEA_Y + 4, cz - 3, LANTERN_STAND);
            c.set(cx - 5, SEA_Y + 3, cz + 3, Blocks.MOSSY_STONE_BRICK_WALL);
            c.set(cx - 5, SEA_Y + 4, cz + 3, LANTERN_STAND);
            c.set(cx - 8, SEA_Y + 1, cz - 3, LANTERN_STAND);
            c.set(cx - 8, SEA_Y + 1, cz + 3, LANTERN_STAND);
            c.set(cx - 9, SEA_Y + 6, cz + 11, Blocks.SPRUCE_FENCE);
            c.set(cx - 9, SEA_Y + 5, cz + 11, LANTERN_HANG);

            // 8. Ferns, moss carpet, & subtle glow lichen across the plinth
            for (int dx = -10; dx <= 10; dx++) {
                for (int dz = -11; dz <= 11; dz++) {
                    if (Math.abs(dx - 2) <= 2 && Math.abs(dz) <= 2) continue;
                    int x = cx + dx, z = cz + dz;
                    int gy = findSolidGroundY(c, x, z, SEA_Y + 1, SEA_Y + 4);
                    if (gy < 0 || !c.get(x, gy + 1, z).isAir()) continue;
                    BlockState g = c.get(x, gy, z);
                    if (g.is(Blocks.MOSS_BLOCK)) {
                        double r = rng.nextDouble();
                        if (r < 0.25) c.set(x, gy + 1, z, Blocks.FERN);
                        else if (r < 0.34 && c.get(x, gy + 2, z).isAir()) placeDoublePlant(c, x, gy + 1, z, Blocks.LARGE_FERN);
                        else if (r < 0.42) c.set(x, gy + 1, z, Blocks.MOSS_CARPET);
                        else if (r < 0.46) c.set(x, gy + 1, z, Blocks.BLUE_ORCHID);
                    } else if ((g.is(Blocks.MOSSY_STONE_BRICKS) || g.is(Blocks.STONE_BRICKS)) && rng.nextDouble() < 0.14) {
                        c.set(x, gy + 1, z, glowLichen(Direction.DOWN, false));
                    }
                }
            }
        } finally {
            c.finish();
        }

        // At time=13900 (day 0 = full moon), moon rises low in the EAST (+X, elev ~14..18 deg).
        return new SceneSpec(
                "moon_ruins", "overworld", 13900L,
                cx - 25.0, 65.2, cz - 3.5, -81.0f, -8.0f,
                cx - 21.5, 65.9, cz + 2.5, -88.0f, -6.0f
        );
    }

    private static void buildRuinedArch(Canvas c, SplittableRandom rng, int ax, int baseY, int az, int halfSpan, int height, boolean grand) {
        int thick = grand ? 1 : 0;
        // Two stepped piers (north = -halfSpan, south = +halfSpan)
        for (int side : new int[]{-1, 1}) {
            int pz = az + side * halfSpan;
            for (int dx = -thick; dx <= thick; dx++) {
                for (int dz = -thick; dz <= thick; dz++) {
                    boolean corner = (thick > 0 && Math.abs(dx) == 1 && Math.abs(dz) == 1);
                    int pTop = baseY + height - 4 + (side == -1 ? 1 : -1) - (corner ? 1 : 0);
                    for (int y = SEA_Y - 7; y <= pTop; y++) {
                        if (corner && y > baseY + 1 && y < pTop - 1) {
                            if (y % 2 == 0) c.set(ax + dx, y, pz + dz, Blocks.MOSSY_STONE_BRICK_WALL);
                            continue;
                        }
                        BlockState st = (y <= baseY + 1 || y == pTop)
                                ? pickDeepslate(rng)
                                : pickStoneBrick(rng, 0.42, 0.25);
                        c.set(ax + dx, y, pz + dz, st);
                    }
                }
            }
            // Moulded base stairs around each pier
            if (grand) {
                for (Direction d : Direction.Plane.HORIZONTAL) {
                    c.set(ax + d.getStepX() * 2, baseY, pz + d.getStepZ() * 2,
                            stair(Blocks.DEEPSLATE_BRICK_STAIRS, d.getOpposite()));
                }
            }
        }
        // Semicircular/pointed arch ring spanning between piers with jagged ancient broken top
        int springY = baseY + height - halfSpan - 1;
        for (int dz = -halfSpan; dz <= halfSpan; dz++) {
            double u = (double) dz / halfSpan;
            double innerH = Math.sqrt(Math.max(0.0, 1.0 - u * u)) * (halfSpan - 0.3);
            int yIn = springY + (int) Math.round(innerH);
            // Jagged ruined crown (slightly higher on north shoulder, subtle ancient notch on secondary arch)
            int crownExtra = grand ? (2 + (dz < 0 ? 1 : 0) - (Math.abs(dz) == 3 ? 1 : 0)) : 2;
            if (!grand && dz >= -1 && dz <= 1) continue; // broken open crown on secondary arch
            int yOut = yIn + crownExtra + (rng.nextDouble() < 0.35 ? 1 : 0);
            for (int dx = -thick; dx <= thick; dx++) {
                boolean outer = Math.abs(dx) == 1;
                for (int y = yIn; y <= yOut - (outer ? 1 : 0); y++) {
                    BlockState st = (y == yIn) ? pickDeepslate(rng) : pickStoneBrick(rng, 0.40, 0.28);
                    c.set(ax + dx, y, az + dz, st);
                }
                if (outer && rng.nextDouble() < 0.5) {
                    c.set(ax + dx, yOut - 1, az + dz, Blocks.STONE_BRICK_WALL);
                }
            }
            // Hanging vines draping from the arch ring
            if (Math.abs(dz) >= 2 && rng.nextDouble() < 0.55) {
                int vSide = rng.nextBoolean() ? (thick + 1) : -(thick + 1);
                Direction toward = vSide > 0 ? Direction.WEST : Direction.EAST;
                int vLen = 2 + rng.nextInt(grand ? 6 : 4);
                for (int i = 0; i < vLen; i++) {
                    if (c.get(ax + vSide, yIn - i, az + dz).isAir()) {
                        c.set(ax + vSide, yIn - i, az + dz, vine(toward));
                    }
                }
            }
        }
        // Extra vines & glow lichen along the pier shafts
        for (int side : new int[]{-1, 1}) {
            int pz = az + side * halfSpan;
            for (int i = 0; i < 4; i++) {
                Direction out = Direction.Plane.HORIZONTAL.getRandomDirection(net.minecraft.util.RandomSource.create(rng.nextLong()));
                int vx = ax + out.getStepX() * (thick + 1);
                int vz = pz + out.getStepZ() * (thick + 1);
                int top = baseY + 5 + rng.nextInt(Math.max(2, height - 6));
                int len = 2 + rng.nextInt(5);
                for (int k = 0; k < len; k++) {
                    if (c.get(vx, top - k, vz).isAir()) c.set(vx, top - k, vz, vine(out.getOpposite()));
                }
            }
        }
    }

    private static void buildRuinedPillar(Canvas c, SplittableRandom rng, int px, int pz, int heightAboveSea) {
        int topY = SEA_Y + heightAboveSea;
        for (int dx = 0; dx <= 1; dx++) {
            for (int dz = 0; dz <= 1; dz++) {
                int colTop = topY - (dx + dz == 2 ? 2 : (dx ^ dz));
                for (int y = SEA_Y - 7; y <= colTop; y++) {
                    BlockState st = (y <= SEA_Y + 1)
                            ? pickDeepslate(rng)
                            : pickStoneBrick(rng, 0.5, 0.25);
                    c.set(px + dx, y, pz + dz, st);
                }
                if (rng.nextDouble() < 0.6) {
                    c.set(px + dx, colTop + 1, pz + dz,
                            rng.nextBoolean() ? Blocks.MOSSY_STONE_BRICK_SLAB : Blocks.MOSSY_STONE_BRICK_WALL);
                }
            }
        }
        // Small vine & glow lichen detail
        for (int k = 0; k < 4; k++) {
            if (c.get(px - 1, topY - 2 - k, pz).isAir()) c.set(px - 1, topY - 2 - k, pz, vine(Direction.EAST));
        }
        if (c.get(px - 1, SEA_Y + 1, pz + 1).isAir()) c.set(px - 1, SEA_Y + 1, pz + 1, glowLichen(Direction.EAST, false));
    }

    // ------------------------------------------------------------------
    // 3. CRYSTAL UNDERWATER CORAL & KELP REEF
    // ------------------------------------------------------------------

    private static int[] findCoralReefOrigin(ServerLevel sl, int coveX, int coveZ, int ruinsX, int ruinsZ) {
        BlockPos hit = findBiome(sl, coveX - 240, SEA_Y, coveZ + 220, 900, 64,
                h -> h.is(Biomes.WARM_OCEAN) || h.is(Biomes.LUKEWARM_OCEAN) || h.is(Biomes.OCEAN) || h.is(Biomes.DEEP_OCEAN));
        if (hit != null
                && dist2(hit.getX(), hit.getZ(), coveX, coveZ) >= 220 * 220
                && dist2(hit.getX(), hit.getZ(), ruinsX, ruinsZ) >= 220 * 220) {
            return new int[]{hit.getX(), hit.getZ()};
        }
        return new int[]{coveX - 240, coveZ + 220};
    }

    private static SceneSpec buildCoralReef(ServerLevel sl, int cx, int cz, SplittableRandom rng) {
        Canvas c = new Canvas(sl);
        int minX = cx - 32, maxX = cx + 48;
        int minZ = cz - 32, maxZ = cz + 32;
        c.preload(minX, minZ, maxX, maxZ);
        try {
            int[][] floorY = new int[maxX - minX + 1][maxZ - minZ + 1];
            // 1. Carve bright sandy sunlit ocean canyon (y = 44..62 water, clear sky above)
            for (int x = minX; x <= maxX; x++) {
                double dx = x - cx;
                for (int z = minZ; z <= maxZ; z++) {
                    double dz = z - cz;
                    double n = wave2(x, z, 4.9);
                    // Gentle canyon walls rising toward z = +-22, deep sandy channel along center
                    double canyonRise = 4.0 * smoothstep(7.0, 22.0, Math.abs(dz));
                    double backRise = 3.0 * smoothstep(26.0, 42.0, dx);
                    int fy = Math.min(54, Math.max(44, (int) Math.round(45.5 + canyonRise + backRise + n * 1.6)));
                    floorY[x - minX][z - minZ] = fy;

                    int natH = surfaceY(sl, x, z);
                    int clearTop = Math.max(natH + 10, SEA_Y + 20);
                    c.set(x, fy - 2, z, Blocks.STONE);
                    c.set(x, fy - 1, z, Blocks.SANDSTONE);
                    BlockState sand = (rng.nextDouble() < 0.78) ? Blocks.SAND.defaultBlockState()
                            : (rng.nextDouble() < 0.6 ? Blocks.GRAVEL.defaultBlockState() : Blocks.SANDSTONE.defaultBlockState());
                    c.set(x, fy, z, sand);
                    c.fillFast(x, fy + 1, z, x, SEA_Y, z, WATER);
                    c.fillFast(x, SEA_Y + 1, z, x, clearTop, z, AIR);
                }
            }

            Block[] coralBlocks = {
                    Blocks.TUBE_CORAL_BLOCK, Blocks.BRAIN_CORAL_BLOCK, Blocks.BUBBLE_CORAL_BLOCK,
                    Blocks.FIRE_CORAL_BLOCK, Blocks.HORN_CORAL_BLOCK
            };
            Block[] coralPlants = {
                    Blocks.TUBE_CORAL, Blocks.BRAIN_CORAL, Blocks.BUBBLE_CORAL,
                    Blocks.FIRE_CORAL, Blocks.HORN_CORAL,
                    Blocks.TUBE_CORAL_FAN, Blocks.BRAIN_CORAL_FAN, Blocks.BUBBLE_CORAL_FAN,
                    Blocks.FIRE_CORAL_FAN, Blocks.HORN_CORAL_FAN
            };

            // 2. Vibrant terraced coral mounds (hollow-shell over sandstone so every coral block touches water!)
            int[][] mounds = {
                    // Foreground framing (left & right)
                    {cx - 4, cz - 7, 4, 4, 4, 0}, {cx - 2, cz + 8, 5, 5, 4, 1},
                    {cx + 2, cz - 10, 5, 6, 5, 3}, {cx + 4, cz + 6, 4, 4, 4, 4},
                    {cx + 6, cz - 5, 3, 3, 3, 2}, {cx + 1, cz + 12, 6, 6, 5, 0},
                    // Midground canyon ridges
                    {cx + 10, cz + 9, 5, 6, 5, 3}, {cx + 11, cz - 12, 6, 7, 5, 4},
                    {cx + 15, cz - 5, 4, 4, 4, 1}, {cx + 16, cz + 12, 5, 7, 5, 2},
                    {cx + 20, cz - 10, 6, 7, 5, 0}, {cx + 22, cz + 5, 4, 5, 4, 3},
                    {cx + 24, cz - 4, 4, 4, 4, 4}, {cx + 21, cz + 14, 5, 6, 5, 1},
                    // Background reef amphitheater
                    {cx + 30, cz - 9, 6, 8, 6, 2}, {cx + 32, cz + 8, 6, 8, 6, 0},
                    {cx + 35, cz - 2, 5, 6, 6, 3}, {cx + 34, cz - 16, 6, 7, 5, 4},
                    {cx + 36, cz + 15, 6, 7, 5, 1},
                    // Low central stepping blooms (keep sightline wide open!)
                    {cx + 8, cz + 1, 2, 2, 2, 1}, {cx + 14, cz + 2, 3, 2, 2, 0},
                    {cx + 20, cz - 1, 3, 2, 3, 2},
            };
            for (int[] md : mounds) {
                int mx = md[0], mz = md[1];
                int fy = floorY[mx - minX][mz - minZ];
                buildCoralMound(c, rng, mx, fy, mz, md[2], md[3], md[4], coralBlocks[md[5]], coralPlants);
            }

            // 3. Sunken ancient prismarine & sea-lantern ruins pillars
            buildPrismarinePillar(c, cx + 12, floorY[12 + 32][32 - 7], cz - 7, 10);
            buildPrismarinePillar(c, cx + 18, floorY[18 + 32][32 + 8], cz + 8, 11);
            buildPrismarinePillar(c, cx + 29, floorY[29 + 32][32 - 1], cz - 1, 9);

            // 4. Magma block hydrothermal accents on the sandy floor
            int[][] vents = {{cx + 5, cz - 2}, {cx + 13, cz - 1}, {cx + 17, cz + 4}, {cx + 25, cz + 2}};
            for (int[] v : vents) {
                int fy = floorY[v[0] - minX][v[1] - minZ];
                c.set(v[0], fy, v[1], Blocks.MAGMA_BLOCK);
                c.set(v[0] + 1, fy, v[1], Blocks.MAGMA_BLOCK);
                c.set(v[0], fy, v[1] + 1, Blocks.DARK_PRISMARINE);
            }

            // 5. Towering kelp, lush seagrass, and glowing sea pickle clusters
            for (int x = cx - 20; x <= cx + 38; x++) {
                for (int z = cz - 22; z <= cz + 22; z++) {
                    int fy = floorY[x - minX][z - minZ];
                    if (!c.get(x, fy + 1, z).is(Blocks.WATER)) continue;
                    // Keep immediate camera glide lane unobstructed
                    if (x >= cx - 15 && x <= cx - 1 && Math.abs(z - cz) <= 3) continue;
                    BlockState ground = c.get(x, fy, z);
                    if (!ground.is(Blocks.SAND) && !ground.is(Blocks.GRAVEL) && !ground.is(Blocks.SANDSTONE)) continue;
                    double r = rng.nextDouble();
                    boolean flank = Math.abs(z - cz) >= 5 || x >= cx + 24;
                    if (flank && r < 0.045) {
                        int maxK = Math.min(SEA_Y - fy - 2, 13);
                        if (maxK >= 4) {
                            int kh = 4 + rng.nextInt(maxK - 3);
                            boolean clear = true;
                            for (int k = 1; k <= kh; k++) {
                                if (!c.get(x, fy + k, z).is(Blocks.WATER)) { clear = false; break; }
                            }
                            if (clear) {
                                for (int k = 1; k < kh; k++) c.set(x, fy + k, z, Blocks.KELP_PLANT);
                                c.set(x, fy + kh, z, Blocks.KELP.defaultBlockState().setValue(GrowingPlantHeadBlock.AGE, 25));
                            }
                        }
                    } else if (r < 0.24) {
                        if (c.get(x, fy + 2, z).is(Blocks.WATER) && rng.nextDouble() < 0.42) {
                            placeTallSeagrass(c, x, fy + 1, z);
                        } else {
                            c.set(x, fy + 1, z, Blocks.SEAGRASS);
                        }
                    } else if (r < 0.262) {
                        c.set(x, fy + 1, z, Blocks.SEA_PICKLE.defaultBlockState()
                                .setValue(SeaPickleBlock.PICKLES, 3 + (rng.nextBoolean() ? 1 : 0))
                                .setValue(SeaPickleBlock.WATERLOGGED, true));
                    }
                }
            }
        } finally {
            c.finish();
        }

        // Submerged camera looking gently upward toward the bright midday sun & shimmering surface.
        return new SceneSpec(
                "coral_reef", "overworld", 3800L,
                cx - 12.0, 52.3, cz + 1.5, -87.0f, -14.0f,
                cx - 4.0, 52.9, cz - 1.0, -79.0f, -11.5f
        );
    }

    private static void buildCoralMound(Canvas c, SplittableRandom rng, int cx, int baseY, int cz,
                                        int rx, int ry, int rz, Block coralBlock, Block[] coralPlants) {
        int maxTop = SEA_Y - 3;
        List<int[]> surface = new ArrayList<>();
        for (int dx = -rx; dx <= rx; dx++) {
            for (int dz = -rz; dz <= rz; dz++) {
                for (int dy = 0; dy <= ry; dy++) {
                    int y = baseY + dy;
                    if (y > maxTop) continue;
                    double nx = dx / (double) Math.max(1, rx);
                    double ny = dy / (double) Math.max(1, ry);
                    double nz = dz / (double) Math.max(1, rz);
                    // Terraced dome bulge
                    double terrace = 1.0 - 0.14 * Math.sin(dy * 1.9);
                    double d = (nx * nx + nz * nz) * terrace + ny * ny;
                    if (d <= 0.96 + (rng.nextDouble() - 0.5) * 0.22) {
                        boolean shell = d > 0.58 || dy == ry;
                        c.set(cx + dx, y, cz + dz, shell ? coralBlock : Blocks.SANDSTONE);
                        if (shell) surface.add(new int[]{cx + dx, y, cz + dz});
                    }
                }
            }
        }
        // Decorate shell tops with waterlogged coral fans/plants & glowing sea pickles
        for (int[] p : surface) {
            int x = p[0], y = p[1], z = p[2];
            if (y + 1 <= maxTop && c.get(x, y + 1, z).is(Blocks.WATER)) {
                double r = rng.nextDouble();
                if (r < 0.28) {
                    c.set(x, y + 1, z, waterlog(coralPlants[rng.nextInt(coralPlants.length)]));
                } else if (r < 0.35) {
                    c.set(x, y + 1, z, Blocks.SEA_PICKLE.defaultBlockState()
                            .setValue(SeaPickleBlock.PICKLES, 2 + rng.nextInt(3))
                            .setValue(SeaPickleBlock.WATERLOGGED, true));
                }
            }
        }
    }

    private static void buildPrismarinePillar(Canvas c, int px, int baseY, int pz, int height) {
        int top = Math.min(SEA_Y - 2, baseY + height);
        for (int dx = 0; dx <= 1; dx++) {
            for (int dz = 0; dz <= 1; dz++) {
                c.set(px + dx, baseY, pz + dz, Blocks.DARK_PRISMARINE);
                for (int y = baseY + 1; y <= top - 1; y++) {
                    Block b = (y == baseY + 3 || y == top - 3)
                            ? Blocks.SEA_LANTERN
                            : ((y % 2 == 0) ? Blocks.PRISMARINE_BRICKS : Blocks.PRISMARINE);
                    c.set(px + dx, y, pz + dz, b);
                }
                c.set(px + dx, top, pz + dz, slabWater(Blocks.PRISMARINE_BRICK_SLAB, SlabType.BOTTOM));
            }
        }
        // Decorative waterlogged stair base
        c.set(px - 1, baseY, pz, stairWater(Blocks.PRISMARINE_BRICK_STAIRS, Direction.EAST, Half.BOTTOM));
        c.set(px + 2, baseY, pz + 1, stairWater(Blocks.PRISMARINE_BRICK_STAIRS, Direction.WEST, Half.BOTTOM));
        c.set(px, baseY, pz - 1, stairWater(Blocks.PRISMARINE_BRICK_STAIRS, Direction.SOUTH, Half.BOTTOM));
        c.set(px + 1, baseY, pz + 2, stairWater(Blocks.PRISMARINE_BRICK_STAIRS, Direction.NORTH, Half.BOTTOM));
        if (top + 1 <= SEA_Y - 1 && c.get(px, top + 1, pz).is(Blocks.WATER)) {
            c.set(px, top + 1, pz, Blocks.SEA_PICKLE.defaultBlockState()
                    .setValue(SeaPickleBlock.PICKLES, 4)
                    .setValue(SeaPickleBlock.WATERLOGGED, true));
        }
    }

    // ------------------------------------------------------------------
    // 4. SNOWY ALPINE A-FRAME CABIN AT NIGHT
    // ------------------------------------------------------------------

    private static int[] findSnowyCabinOrigin(ServerLevel sl, int coveX, int coveZ, int ruinsX, int ruinsZ, int reefX, int reefZ) {
        BlockPos hit = findBiome(sl, 0, 80, -340, 3000, 64, h -> isSnowyBiome(h));
        int x, z;
        if (hit != null
                && dist2(hit.getX(), hit.getZ(), coveX, coveZ) >= 250 * 250
                && dist2(hit.getX(), hit.getZ(), ruinsX, ruinsZ) >= 250 * 250
                && dist2(hit.getX(), hit.getZ(), reefX, reefZ) >= 250 * 250) {
            x = hit.getX();
            z = hit.getZ();
        } else {
            x = coveX;
            z = coveZ - 320;
        }
        int gy = surfaceY(sl, x, z);
        int baseY = Math.max(66, Math.min(96, gy));
        return new int[]{x, baseY, z};
    }

    private static SceneSpec buildSnowyCabin(ServerLevel sl, int cx, int baseY, int cz, SplittableRandom rng) {
        Canvas c = new Canvas(sl);
        int minX = cx - 38, maxX = cx + 38;
        int minZ = cz - 38, maxZ = cz + 38;
        c.preload(minX, minZ, maxX, maxZ);
        try {
            // 1. Sculpt snow-blanketed alpine clearing with rolling background hills
            for (int x = minX; x <= maxX; x++) {
                double dx = x - cx;
                for (int z = minZ; z <= maxZ; z++) {
                    double dz = z - cz;
                    double r = Math.hypot(dx, dz);
                    double blend = 1.0 - smoothstep(28.0, 38.0, r);
                    if (blend <= 0.0) continue;
                    double n = wave2(x, z, 6.2);
                    double hill = 9.0 * smoothstep(17.0, 30.0, r) + n * 2.2;
                    // Higher alpine backdrop behind the cabin (-Z / +X)
                    if (dz < -8) hill += 3.5 * smoothstep(-8.0, -28.0, dz);
                    // Keep foreground & camera corridor gently sloping
                    if (dz > 12 && dx < 6) hill *= 0.25;
                    int natH = surfaceY(sl, x, z);
                    double targetH = baseY + (r <= 16.5 ? 0.0 : hill);
                    int h = (int) Math.round(natH * (1.0 - blend) + targetH * blend);

                    int clearTop = Math.max(natH + 14, baseY + 34);
                    int fillBot = Math.min(natH - 1, h - 5);
                    c.fillFast(x, Math.max(baseY - 12, fillBot), z, x, h - 3, z, Blocks.STONE.defaultBlockState());
                    c.fillFast(x, h - 2, z, x, h - 1, z, Blocks.DIRT.defaultBlockState());
                    BlockState top;
                    if (r > 19.0 && n > 0.55) top = Blocks.POWDER_SNOW.defaultBlockState();
                    else if (r > 20.0 && n < -0.62) top = Blocks.ANDESITE.defaultBlockState();
                    else top = Blocks.SNOW_BLOCK.defaultBlockState(); // never melts near warm lanterns
                    c.set(x, h, z, top);
                    c.fillFast(x, h + 1, z, x, clearTop, z, AIR);
                }
            }

            // 2. Small unfrozen reflective icy pond in the foreground (around cx + 4, cz + 12)
            int px = cx + 4, pz = cz + 12;
            for (int dx = -7; dx <= 7; dx++) {
                for (int dz = -5; dz <= 5; dz++) {
                    double n = wave2(px + dx, pz + dz, 7.4) * 0.16;
                    double d = Math.hypot(dx / 5.5, dz / 3.6) + n;
                    int x = px + dx, z = pz + dz;
                    if (d < 0.92) {
                        c.set(x, baseY - 4, z, Blocks.STONE);
                        boolean lamp = (Math.abs(dx) <= 2 && Math.abs(dz) <= 1 && ((dx + dz) & 1) == 0);
                        c.set(x, baseY - 3, z, lamp ? Blocks.SEA_LANTERN : (rng.nextBoolean() ? Blocks.GRAVEL : Blocks.CLAY));
                        c.set(x, baseY - 2, z, WATER);
                        c.set(x, baseY - 1, z, WATER);
                        c.fillFast(x, baseY, z, x, baseY + 6, z, AIR);
                    } else if (d < 1.18) {
                        BlockState rim = (rng.nextDouble() < 0.45) ? Blocks.PACKED_ICE.defaultBlockState()
                                : (rng.nextDouble() < 0.55 ? Blocks.ICE.defaultBlockState() : Blocks.ANDESITE.defaultBlockState());
                        c.set(x, baseY, z, rim);
                    }
                }
            }
            // Pond-edge warm lantern boulders (prevent freezing & create shimmering reflection)
            c.set(px - 5, baseY + 1, pz - 1, Blocks.ANDESITE);
            c.set(px - 5, baseY + 2, pz - 1, LANTERN_STAND);
            c.set(px + 5, baseY + 1, pz + 1, Blocks.COBBLESTONE);
            c.set(px + 5, baseY + 2, pz + 1, LANTERN_STAND);

            // 3. Handcrafted A-frame spruce & deepslate/stone-brick cabin (facing SOUTH +Z)
            int hx0 = cx - 3, hx1 = cx + 7, hMidX = cx + 2;
            int hz0 = cz - 7, hz1 = cz + 1;
            int floorY = baseY + 1;
            // Raised stone-brick & cobbled-deepslate foundation
            for (int x = hx0; x <= hx1; x++) {
                for (int z = hz0; z <= hz1 + 3; z++) { // includes front porch z = hz1+1..hz1+3
                    c.fill(x, baseY - 3, z, x, baseY, z,
                            ((x + z) % 3 == 0) ? Blocks.COBBLED_DEEPSLATE.defaultBlockState() : pickStoneBrick(rng, 0.15, 0.15));
                    c.set(x, floorY, z, (z <= hz1) ? Blocks.SPRUCE_PLANKS.defaultBlockState() : slab(Blocks.SPRUCE_SLAB, SlabType.TOP));
                }
            }
            // Porch stone-brick entry steps
            for (int x = hMidX - 1; x <= hMidX + 1; x++) {
                c.set(x, floorY, hz1 + 4, stair(Blocks.STONE_BRICK_STAIRS, Direction.NORTH));
                c.set(x, baseY, hz1 + 4, Blocks.STONE_BRICKS);
            }
            // Main spruce walls (y = floorY + 1 .. floorY + 4) + dark spruce log corner posts & cross-beams
            int wallTop = floorY + 4;
            for (int y = floorY + 1; y <= wallTop; y++) {
                for (int x = hx0; x <= hx1; x++) {
                    for (int z = hz0; z <= hz1; z++) {
                        boolean ex = (x == hx0 || x == hx1);
                        boolean ez = (z == hz0 || z == hz1);
                        if (!ex && !ez) {
                            c.set(x, y, z, AIR);
                            continue;
                        }
                        if (ex && ez) c.set(x, y, z, Blocks.SPRUCE_LOG);
                        else if (y == floorY + 1 && ((x + z) & 1) == 0) c.set(x, y, z, Blocks.COBBLED_DEEPSLATE);
                        else if (y == wallTop) c.set(x, y, z, log(Blocks.SPRUCE_LOG, ex ? Direction.Axis.Z : Direction.Axis.X));
                        else c.set(x, y, z, (y % 2 == 0) ? Blocks.SPRUCE_PLANKS : Blocks.STRIPPED_SPRUCE_LOG);
                    }
                }
            }
            // Cozy glowing interior floor/ceiling ambient light so windows radiate warm amber
            c.set(hMidX, floorY + 3, cz - 3, Blocks.OCHRE_FROGLIGHT);
            c.set(hMidX, floorY + 7, cz - 3, Blocks.GLOWSTONE);

            // Front door & glowing recessed ground-floor windows (+Z facade)
            placeDoor(c, hMidX, floorY + 1, hz1, Blocks.SPRUCE_DOOR, Direction.NORTH);
            c.set(hMidX - 1, floorY + 1, hz1, Blocks.SPRUCE_LOG);
            c.set(hMidX - 1, floorY + 2, hz1, Blocks.SPRUCE_LOG);
            c.set(hMidX + 1, floorY + 1, hz1, Blocks.SPRUCE_LOG);
            c.set(hMidX + 1, floorY + 2, hz1, Blocks.SPRUCE_LOG);
            for (int wx : new int[]{hx0 + 2, hx1 - 2}) {
                // Warm recessed glowstone/froglight behind fence mullion
                c.set(wx, floorY + 2, hz1 - 1, Blocks.OCHRE_FROGLIGHT);
                c.set(wx, floorY + 3, hz1 - 1, Blocks.GLOWSTONE);
                c.set(wx, floorY + 2, hz1, Blocks.SPRUCE_FENCE);
                c.set(wx, floorY + 3, hz1, Blocks.SPRUCE_FENCE);
                // Open oak trapdoor shutters & inverted stair sill
                c.set(wx - 1, floorY + 2, hz1 + 1, shutter(Blocks.OAK_TRAPDOOR, Direction.SOUTH));
                c.set(wx + 1, floorY + 2, hz1 + 1, shutter(Blocks.OAK_TRAPDOOR, Direction.SOUTH));
                c.set(wx, floorY + 1, hz1 + 1, stair(Blocks.SPRUCE_STAIRS, Direction.NORTH, Half.TOP));
                c.set(wx, floorY + 3, hz1 + 1, LANTERN_HANG);
            }
            // West side wall glowing recessed windows (prominently visible in 3/4 establishing shot!)
            for (int wz : new int[]{cz - 5, cz - 2}) {
                c.set(hx0 + 1, floorY + 2, wz, Blocks.OCHRE_FROGLIGHT);
                c.set(hx0 + 1, floorY + 3, wz, Blocks.GLOWSTONE);
                c.set(hx0 + 1, floorY + 2, wz + 1, Blocks.GLOWSTONE);
                c.set(hx0 + 1, floorY + 3, wz + 1, Blocks.OCHRE_FROGLIGHT);
                c.set(hx0, floorY + 2, wz, Blocks.SPRUCE_FENCE);
                c.set(hx0, floorY + 3, wz, Blocks.SPRUCE_FENCE);
                c.set(hx0, floorY + 2, wz + 1, Blocks.SPRUCE_FENCE);
                c.set(hx0, floorY + 3, wz + 1, Blocks.SPRUCE_FENCE);
                c.set(hx0 - 1, floorY + 2, wz - 1, shutter(Blocks.OAK_TRAPDOOR, Direction.WEST));
                c.set(hx0 - 1, floorY + 2, wz + 2, shutter(Blocks.OAK_TRAPDOOR, Direction.WEST));
                c.set(hx0 - 1, floorY + 1, wz, stair(Blocks.SPRUCE_STAIRS, Direction.EAST, Half.TOP));
                c.set(hx0 - 1, floorY + 1, wz + 1, stair(Blocks.SPRUCE_STAIRS, Direction.EAST, Half.TOP));
                c.set(hx0 - 1, floorY + 2, wz, Blocks.POTTED_FERN);
            }
            // East side glowing window
            c.set(hx1 - 1, floorY + 2, cz - 2, Blocks.OCHRE_FROGLIGHT);
            c.set(hx1, floorY + 2, cz - 2, Blocks.SPRUCE_FENCE);

            // Steeply pitched A-frame gable roof (ridge along Z at x = hMidX) with 1-block overhang
            int roofBase = wallTop;
            int halfW = (hx1 - hx0) / 2; // 5
            for (int step = 0; step <= halfW + 1; step++) {
                int ry = roofBase + step;
                int xw = hx0 - 1 + step;
                int xe = hx1 + 1 - step;
                for (int z = hz0 - 1; z <= hz1 + 1; z++) {
                    boolean trim = (z == hz0 - 1 || z == hz1 + 1);
                    Block stBlock = trim ? Blocks.DEEPSLATE_TILE_STAIRS : Blocks.SPRUCE_STAIRS;
                    if (xw < xe) {
                        c.set(xw, ry, z, stair(stBlock, Direction.EAST));
                        c.set(xe, ry, z, stair(stBlock, Direction.WEST));
                        if (trim) {
                            c.set(xw, ry - 1, z, stair(Blocks.SPRUCE_STAIRS, Direction.WEST, Half.TOP));
                            c.set(xe, ry - 1, z, stair(Blocks.SPRUCE_STAIRS, Direction.EAST, Half.TOP));
                        }
                        // Snow blanket along upper roof slopes (kept away from lower eaves lanterns)
                        if (!trim && step >= 2) {
                            c.set(xw, ry + 1, z, snowLayer(step >= 4 ? 2 : 1));
                            c.set(xe, ry + 1, z, snowLayer(step >= 4 ? 2 : 1));
                        }
                    } else if (xw == xe) {
                        c.set(xw, ry, z, trim ? Blocks.DEEPSLATE_TILES : Blocks.SPRUCE_PLANKS);
                        c.set(xw, ry + 1, z, trim ? slab(Blocks.DEEPSLATE_TILE_SLAB, SlabType.BOTTOM) : snowLayer(2));
                    }
                }
                // Fill front & back triangular gable ends
                if (xw + 1 <= xe - 1) {
                    for (int x = xw + 1; x <= xe - 1; x++) {
                        c.set(x, ry, hz0, Blocks.SPRUCE_PLANKS);
                        c.set(x, ry, hz1, Blocks.SPRUCE_PLANKS);
                    }
                }
            }
            // Dramatic glowing triangular upper A-frame loft window (+Z facade)
            for (int dy = 1; dy <= 3; dy++) {
                int span = (dy == 3) ? 0 : 1;
                for (int dx = -span; dx <= span; dx++) {
                    c.set(hMidX + dx, wallTop + dy, hz1 - 1, Blocks.OCHRE_FROGLIGHT);
                    c.set(hMidX + dx, wallTop + dy, hz1, (dx == 0 && dy == 2) ? Blocks.SPRUCE_FENCE : Blocks.ORANGE_STAINED_GLASS_PANE);
                }
            }
            // Hanging lantern beneath the front gable apex
            c.set(hMidX, roofBase + halfW, hz1 + 1, CHAIN_Y);
            c.set(hMidX, roofBase + halfW - 1, hz1 + 1, LANTERN_HANG);

            // Covered front porch posts, awning, railing, firewood stack & warm lanterns
            for (int pxp : new int[]{hx0, hMidX - 2, hMidX + 2, hx1}) {
                c.set(pxp, floorY + 1, hz1 + 3, Blocks.SPRUCE_LOG);
                c.set(pxp, floorY + 2, hz1 + 3, Blocks.SPRUCE_FENCE);
                c.set(pxp, floorY + 3, hz1 + 3, Blocks.SPRUCE_FENCE);
            }
            for (int x = hx0; x <= hx1; x++) {
                if (Math.abs(x - hMidX) > 1) c.set(x, floorY + 1, hz1 + 3, Blocks.SPRUCE_FENCE);
                c.set(x, floorY + 4, hz1 + 1, slab(Blocks.SPRUCE_SLAB, SlabType.TOP));
                c.set(x, floorY + 4, hz1 + 2, slab(Blocks.SPRUCE_SLAB, SlabType.BOTTOM));
                c.set(x, floorY + 4, hz1 + 3, slab(Blocks.DEEPSLATE_TILE_SLAB, SlabType.BOTTOM));
                if (Math.abs(x - hMidX) >= 2) c.set(x, floorY + 5, hz1 + 1, snowLayer(1));
            }
            c.set(hMidX - 2, floorY + 3, hz1 + 2, LANTERN_HANG);
            c.set(hMidX + 2, floorY + 3, hz1 + 2, LANTERN_HANG);
            c.set(hx0 + 1, floorY + 3, hz1 + 2, LANTERN_HANG);
            c.set(hx1 - 1, floorY + 3, hz1 + 2, LANTERN_HANG);
            // West overhang eave lantern
            c.set(hx0 - 1, wallTop - 1, cz - 3, LANTERN_HANG);
            // Porch firewood pile & barrel
            c.set(hx1 - 1, floorY + 1, hz1 + 1, log(Blocks.SPRUCE_LOG, Direction.Axis.X));
            c.set(hx1 - 1, floorY + 2, hz1 + 1, log(Blocks.SPRUCE_LOG, Direction.Axis.X));
            c.set(hx0 + 1, floorY + 1, hz1 + 1, Blocks.BARREL);
            c.set(hx0 + 1, floorY + 2, hz1 + 1, Blocks.POTTED_SPRUCE_SAPLING);

            // Tall cobblestone & stone-brick chimney with real rising signal-fire smoke plume!
            int chX = hx1 - 1, chZ = hz0 + 1;
            int chTop = baseY + 14;
            for (int y = baseY; y <= chTop; y++) {
                boolean upper = y >= baseY + 11;
                c.set(chX, y, chZ, upper ? Blocks.COBBLESTONE : Blocks.STONE_BRICKS);
                if (!upper) {
                    c.set(chX + 1, y, chZ, Blocks.COBBLESTONE);
                    c.set(chX, y, chZ + 1, Blocks.MOSSY_COBBLESTONE);
                }
            }
            c.set(chX + 1, baseY + 11, chZ, stair(Blocks.COBBLESTONE_STAIRS, Direction.WEST));
            c.set(chX, baseY + 11, chZ + 1, stair(Blocks.COBBLESTONE_STAIRS, Direction.NORTH));
            c.set(chX, chTop, chZ, Blocks.HAY_BLOCK);
            c.set(chX, chTop + 1, chZ, campfire(false, true));

            // 4. Cozy stone patio & crackling campfire beside the west front of the cabin
            int fx = cx - 6, fz = cz + 4;
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (dx * dx + dz * dz <= 5) {
                        c.set(fx + dx, baseY, fz + dz,
                                rng.nextBoolean() ? Blocks.COBBLESTONE : Blocks.ANDESITE);
                    }
                }
            }
            c.set(fx, baseY + 1, fz, campfire(false, false));
            c.set(fx - 2, baseY + 1, fz, log(Blocks.SPRUCE_LOG, Direction.Axis.Z));
            c.set(fx - 2, baseY + 1, fz + 1, log(Blocks.SPRUCE_LOG, Direction.Axis.Z));
            c.set(fx, baseY + 1, fz + 2, log(Blocks.SPRUCE_LOG, Direction.Axis.X));
            c.set(fx + 1, baseY + 1, fz + 2, log(Blocks.SPRUCE_LOG, Direction.Axis.X));
            placeLanternPost(c, fx - 2, baseY + 1, fz - 2, 3, Direction.EAST, false);

            // 5. Curving stone/snow lantern-lit footpath from porch steps toward foreground-left
            for (int i = 0; i <= 24; i++) {
                double u = i / 24.0;
                double wx = (hMidX) - 11.5 * u - Math.sin(u * Math.PI) * 2.5;
                double wz = (hz1 + 5) + 11.0 * u;
                int ix = (int) Math.round(wx), iz = (int) Math.round(wz);
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (Math.abs(dx) == 1 && Math.abs(dz) == 1 && rng.nextBoolean()) continue;
                        int tx = ix + dx, tz = iz + dz;
                        if (Math.hypot((tx - px) / 5.5, (tz - pz) / 3.6) < 1.1) continue;
                        double r = rng.nextDouble();
                        BlockState st = (r < 0.35) ? Blocks.GRAVEL.defaultBlockState()
                                : (r < 0.65 ? Blocks.COBBLESTONE.defaultBlockState()
                                : (r < 0.85 ? Blocks.ANDESITE.defaultBlockState() : Blocks.DIRT_PATH.defaultBlockState()));
                        c.set(tx, baseY, tz, st);
                    }
                }
            }
            // Charming curving lantern posts along the footpath
            placeLanternPost(c, hMidX - 3, baseY + 1, hz1 + 6, 3, Direction.EAST, false);
            placeLanternPost(c, cx - 4, baseY + 1, cz + 11, 3, Direction.SOUTH, false);
            placeLanternPost(c, cx - 8, baseY + 1, cz + 14, 3, Direction.EAST, false);

            // 6. 28 snow-draped spruce trees framing the alpine clearing & backdrop
            int[][] pines = {
                    // Backdrop (behind cabin -Z)
                    {cx - 12, cz - 14, 19}, {cx - 6, cz - 16, 22}, {cx + 1, cz - 17, 20},
                    {cx + 7, cz - 15, 23}, {cx + 13, cz - 13, 18}, {cx + 17, cz - 18, 21},
                    {cx - 16, cz - 19, 17}, {cx - 2, cz - 23, 22}, {cx + 10, cz - 22, 19},
                    {cx - 10, cz - 22, 20},
                    // Right flank (+X)
                    {cx + 14, cz - 6, 17}, {cx + 16, cz + 1, 20}, {cx + 13, cz + 8, 16},
                    {cx + 19, cz + 7, 21}, {cx + 15, cz + 16, 15}, {cx + 22, cz - 2, 18},
                    {cx + 20, cz - 10, 22}, {cx + 22, cz + 14, 17},
                    // Left flank (-X)
                    {cx - 13, cz - 6, 18}, {cx - 15, cz + 1, 21}, {cx - 12, cz + 8, 16},
                    {cx - 18, cz + 7, 20}, {cx - 20, cz - 2, 17}, {cx - 19, cz - 11, 22},
                    {cx - 16, cz + 14, 15},
                    // Foreground framing pines (just outside the camera sightline cone!)
                    {cx - 15, cz + 21, 13}, {cx + 10, cz + 22, 14}, {cx + 1, cz + 25, 16},
            };
            for (int[] p : pines) {
                int gy = findSolidGroundY(c, p[0], p[1], baseY - 2, baseY + 18);
                if (gy >= 0) buildSpruceTree(c, rng, p[0], gy + 1, p[1], p[2], true);
            }

            // 7. Gentle layered snow drifts on outer clearing (kept clear of cabin, pond, path, and lights)
            int[][] lights = {
                    {px - 5, pz - 1}, {px + 5, pz + 1}, {fx, fz}, {fx - 2, fz - 2},
                    {hMidX - 3, hz1 + 6}, {cx - 4, cz + 11}, {cx - 8, cz + 14},
            };
            for (int x = cx - 28; x <= cx + 28; x++) {
                for (int z = cz - 28; z <= cz + 28; z++) {
                    if (x >= hx0 - 2 && x <= hx1 + 2 && z >= hz0 - 2 && z <= hz1 + 5) continue;
                    boolean nearLight = false;
                    for (int[] l : lights) {
                        if (dist2(x, z, l[0], l[1]) < 25) { nearLight = true; break; }
                    }
                    if (nearLight) continue;
                    int gy = findSolidGroundY(c, x, z, baseY - 1, baseY + 18);
                    if (gy < 0 || !c.get(x, gy + 1, z).isAir()) continue;
                    if (!c.get(x, gy, z).is(Blocks.SNOW_BLOCK)) continue;
                    double n = wave2(x, z, 8.8);
                    if (n > 0.15) {
                        int layers = (n > 0.65) ? 3 : (n > 0.40 ? 2 : 1);
                        c.set(x, gy + 1, z, snowLayer(layers));
                    }
                }
            }
        } finally {
            c.finish();
        }

        // Elevated 3/4 establishing angle gliding gently past snow-laden pine branches toward the cabin & pond.
        return new SceneSpec(
                "snowy_cabin", "overworld", 17400L,
                cx - 10.5, baseY + 4.6, cz + 19.5, -148.5f, -3.2f,
                cx - 6.0, baseY + 5.3, cz + 18.0, -156.5f, -1.8f
        );
    }

    // ------------------------------------------------------------------
    // 5. MOLTEN NETHER GOTHIC BRIDGE
    // ------------------------------------------------------------------

    private static int[] findNetherBridgeOrigin(ServerLevel nether) {
        int bestX = 0, bestZ = 0, bestScore = -1;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int r = 0; r <= 256; r += 32) {
            for (int dx = -r; dx <= r; dx += 32) {
                for (int dz = -r; dz <= r; dz += 32) {
                    if (r > 0 && Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    nether.getChunk(dx >> 4, dz >> 4);
                    int score = 0;
                    for (int sx = -8; sx <= 8; sx += 8) {
                        for (int sz = -8; sz <= 8; sz += 8) {
                            if (nether.getBlockState(m.set(dx + sx, LAVA_Y, dz + sz)).getFluidState().is(FluidTags.LAVA)) {
                                score += 2;
                            }
                            boolean open = true;
                            for (int y = 36; y <= 68; y += 4) {
                                if (!nether.getBlockState(m.set(dx + sx, y, dz + sz)).isAir()) {
                                    open = false;
                                    break;
                                }
                            }
                            if (open) score += 3;
                        }
                    }
                    if (score > bestScore) {
                        bestScore = score;
                        bestX = dx;
                        bestZ = dz;
                    }
                    if (bestScore >= 40) return new int[]{bestX, bestZ};
                }
            }
        }
        return new int[]{bestX, bestZ};
    }

    private static SceneSpec buildNetherBridge(ServerLevel nether, int cx, int cz, SplittableRandom rng) {
        Canvas c = new Canvas(nether);
        int minX = cx - 44, maxX = cx + 44;
        int minZ = cz - 44, maxZ = cz + 44;
        c.preload(minX, minZ, maxX, maxZ);
        try {
            // 1. Carve grand vaulted cathedral cavern above a glowing molten lava sea (y = 31)
            for (int x = minX; x <= maxX; x++) {
                double dx = x - cx;
                for (int z = minZ; z <= maxZ; z++) {
                    double dz = z - cz;
                    double nr = Math.hypot(dx / 42.0, dz / 40.0);
                    double n = wave2(x, z, 9.1);
                    if (nr > 1.05 + n * 0.06) continue;
                    // Vaulted dome ceiling peaking around y = 76
                    int ceilY = (int) Math.round(76.0 - 24.0 * nr * nr + n * 4.5);
                    ceilY = Math.max(LAVA_Y + 2, Math.min(82, ceilY));

                    // Solid blackstone/netherrack basin beneath molten lava
                    c.set(x, LAVA_Y - 3, z, Blocks.NETHERRACK);
                    c.set(x, LAVA_Y - 2, z, Blocks.BLACKSTONE);
                    c.set(x, LAVA_Y - 1, z, LAVA);
                    c.set(x, LAVA_Y, z, LAVA);
                    if (ceilY > LAVA_Y) {
                        c.fillFast(x, LAVA_Y + 1, z, x, ceilY - 1, z, AIR);
                    }
                    // Rough gothic cavern ceiling crust
                    for (int y = ceilY; y <= Math.min(86, ceilY + 2); y++) {
                        Block b = (rng.nextDouble() < 0.25) ? Blocks.BLACKSTONE
                                : (rng.nextDouble() < 0.18 ? Blocks.BASALT : Blocks.NETHERRACK);
                        c.set(x, y, z, b);
                    }
                }
            }

            // 2. Dramatic volcanic basalt spire columns & glowing lava falls in the background
            int[][] spires = {
                    {cx + 28, cz - 24, 3}, {cx + 12, cz - 30, 2}, {cx - 10, cz - 28, 3},
                    {cx + 34, cz + 14, 3}, {cx + 32, cz - 6, 2},
            };
            for (int[] sp : spires) {
                int sx = sp[0], sz = sp[1], sr = sp[2];
                for (int y = LAVA_Y - 1; y <= 72; y++) {
                    double taper = 1.0 - 0.35 * Math.sin(((y - LAVA_Y) / 42.0) * Math.PI);
                    int rr = Math.max(1, (int) Math.round(sr * taper));
                    for (int dx = -rr; dx <= rr; dx++) {
                        for (int dz = -rr; dz <= rr; dz++) {
                            if (dx * dx + dz * dz <= rr * rr + 1) {
                                Block b = rng.nextDouble() < 0.55 ? Blocks.BASALT
                                        : (rng.nextDouble() < 0.5 ? Blocks.BLACKSTONE : Blocks.SMOOTH_BASALT);
                                c.set(sx + dx, y, sz + dz, b);
                            }
                        }
                    }
                }
            }
            // Two glowing vertical lava cascades far across the cavern
            c.fillFast(cx + 22, LAVA_Y + 1, cz - 27, cx + 22, 66, cz - 27, LAVA);
            c.fillFast(cx + 35, LAVA_Y + 1, cz - 14, cx + 35, 62, cz - 14, LAVA);

            // 3. Dramatic gothic arched blackstone & nether-brick bridge (x = cx - 28..cx + 28, z = cz)
            int halfLen = 28;
            for (int dx = -halfLen; dx <= halfLen; dx++) {
                int x = cx + dx;
                double u = dx / (double) halfLen;
                int deckY = 38 + (int) Math.round(3.0 * (1.0 - u * u)); // arches gracefully 38 -> 41 -> 38

                // 3-span under-arch clearance between piers at dx = -24, -12, 0, +12, +24
                int local = Math.floorMod(dx + 6, 12) - 6; // -6..+5
                boolean isPier = (Math.abs(dx) == 0 || Math.abs(dx) == 12 || Math.abs(dx) == 24);
                int archBottom = deckY - 1 - (local * local) / 6; // parabolic underside

                for (int dz = -3; dz <= 3; dz++) {
                    int z = cz + dz;
                    int adz = Math.abs(dz);
                    if (adz <= 2) {
                        // Deck paving: red nether-brick central runner + blackstone/nether-brick margins
                        BlockState deck;
                        if (adz == 0) {
                            deck = (dx % 4 == 0) ? Blocks.CHISELED_POLISHED_BLACKSTONE.defaultBlockState()
                                    : Blocks.RED_NETHER_BRICKS.defaultBlockState();
                        } else if (adz == 1) {
                            deck = (rng.nextDouble() < 0.7) ? Blocks.NETHER_BRICKS.defaultBlockState()
                                    : Blocks.CRACKED_NETHER_BRICKS.defaultBlockState();
                        } else {
                            deck = pickBlackstone(rng);
                        }
                        c.set(x, deckY, z, deck);
                        // Support arch soffit
                        int bot = isPier ? LAVA_Y - 2 : Math.max(LAVA_Y - 2, archBottom);
                        for (int y = bot; y < deckY; y++) {
                            if (adz == 2 && y == archBottom && Math.abs(local) == 3) {
                                c.set(x, y, z, Blocks.CRYING_OBSIDIAN);
                            } else if (isPier || y >= archBottom) {
                                c.set(x, y, z, (adz == 2) ? pickBlackstone(rng) : Blocks.NETHER_BRICKS.defaultBlockState());
                            }
                        }
                    } else {
                        // Outer buttress ledge & gothic parapet at dz = +-3
                        c.set(x, deckY, z, pickBlackstone(rng));
                        if (isPier || Math.abs(dx) % 6 == 0) {
                            c.set(x, deckY + 1, z, pickBlackstone(rng));
                            c.set(x, deckY + 2, z, Blocks.POLISHED_BLACKSTONE_BRICK_WALL);
                        } else if (Math.abs(dx) % 2 == 0) {
                            c.set(x, deckY + 1, z, Blocks.POLISHED_BLACKSTONE_BRICK_WALL);
                        } else {
                            c.set(x, deckY + 1, z, Blocks.NETHER_BRICK_FENCE);
                        }
                    }
                }
                // Stepped pier footing plunging into the molten lava
                if (isPier) {
                    for (int px = x - 1; px <= x + 1; px++) {
                        for (int pz = cz - 3; pz <= cz + 3; pz++) {
                            for (int y = LAVA_Y - 2; y <= deckY - 1; y++) {
                                if (Math.abs(pz - cz) == 3 && Math.abs(px - x) == 1 && y > LAVA_Y + 3) continue;
                                boolean trim = (y == LAVA_Y + 2 || y == LAVA_Y + 6) && px == x && Math.abs(pz - cz) == 3;
                                c.set(px, y, pz, trim ? Blocks.CRYING_OBSIDIAN.defaultBlockState() : pickBlackstone(rng));
                            }
                        }
                    }
                }
            }

            // 4. Grand central gothic gateway arch (x = cx) + 2 flanking end portal arches (x = cx +- 24)
            buildGothicBridgeArch(c, rng, cx, 41, cz, 12, true);
            buildGothicBridgeArch(c, rng, cx - 24, 39, cz, 8, false);
            buildGothicBridgeArch(c, rng, cx + 24, 39, cz, 8, false);

            // 5. Glowing braziers lining the bridge (alternating warm shroomlight/lantern & cyan soul flame)
            int[] brazierX = {-18, -12, -6, 6, 12, 18};
            for (int i = 0; i < brazierX.length; i++) {
                int bx = cx + brazierX[i];
                double u = brazierX[i] / (double) halfLen;
                int deckY = 38 + (int) Math.round(3.0 * (1.0 - u * u));
                boolean soul = (i % 2 == 1);
                for (int side : new int[]{-3, 3}) {
                    int bz = cz + side;
                    c.set(bx, deckY + 1, bz, Blocks.POLISHED_BLACKSTONE_BRICKS);
                    c.set(bx, deckY + 2, bz, Blocks.CHISELED_POLISHED_BLACKSTONE);
                    if (soul) {
                        int outZ = bz + (side > 0 ? 1 : -1);
                        c.set(bx, deckY + 3, bz, Blocks.SOUL_SOIL);
                        c.set(bx, deckY + 4, bz, campfire(true, false));
                        c.set(bx, deckY + 3, outZ, Blocks.NETHER_BRICK_FENCE);
                        c.set(bx, deckY + 2, outZ, SOUL_LANTERN_HANG);
                    } else {
                        c.set(bx, deckY + 3, bz, Blocks.SHROOMLIGHT);
                        c.set(bx, deckY + 4, bz, LANTERN_STAND);
                        c.set(bx, deckY + 2, bz + (side > 0 ? 1 : -1), Blocks.CRYING_OBSIDIAN);
                    }
                }
            }

            // 6. Hanging chain chandeliers suspended from the vaulted cavern ceiling
            int[][] chandeliers = {
                    {cx - 10, 58, cz - 10}, {cx, 62, cz - 12}, {cx + 12, 57, cz - 10},
                    {cx - 8, 59, cz + 11}, {cx + 10, 56, cz + 10}, {cx + 22, 59, cz - 4},
                    {cx - 16, 61, cz}, {cx + 18, 60, cz + 12},
            };
            for (int i = 0; i < chandeliers.length; i++) {
                int lx = chandeliers[i][0], ly = chandeliers[i][1], lz = chandeliers[i][2];
                for (int y = ly + 1; y <= 78; y++) {
                    if (!c.get(lx, y, lz).isAir()) break;
                    c.set(lx, y, lz, CHAIN_Y);
                }
                c.set(lx, ly, lz, Blocks.POLISHED_BLACKSTONE_BRICKS);
                c.set(lx, ly - 1, lz, (i % 3 == 0) ? Blocks.SHROOMLIGHT : Blocks.GLOWSTONE);
                for (Direction d : Direction.Plane.HORIZONTAL) {
                    c.set(lx + d.getStepX(), ly, lz + d.getStepZ(), Blocks.IRON_BARS);
                    c.set(lx + d.getStepX(), ly - 1, lz + d.getStepZ(), (i % 2 == 0) ? LANTERN_HANG : SOUL_LANTERN_HANG);
                }
            }

            // 7. Crimson nylium foreground ledge (South-West, framing the left/bottom of the shot)
            for (int dx = -24; dx <= -7; dx++) {
                for (int dz = 7; dz <= 19; dz++) {
                    double n = wave2(cx + dx, cz + dz, 10.5) * 0.18;
                    double d = Math.hypot((dx + 15.5) / 8.5, (dz - 13.0) / 6.0) + n;
                    if (d > 1.0) continue;
                    int x = cx + dx, z = cz + dz;
                    int topY = 38 + (d < 0.55 ? 1 : 0);
                    int botY = Math.max(LAVA_Y - 1, (int) Math.round(topY - 3.0 - (1.0 - d) * 6.0));
                    for (int y = botY; y < topY; y++) {
                        c.set(x, y, z, rng.nextDouble() < 0.25 ? Blocks.BLACKSTONE : Blocks.NETHERRACK);
                    }
                    c.set(x, topY, z, rng.nextDouble() < 0.85 ? Blocks.CRIMSON_NYLIUM : Blocks.NETHERRACK);
                    // Weeping vines draping over the ledge lip toward the glowing lava
                    if (d > 0.78 && botY > LAVA_Y + 1 && rng.nextDouble() < 0.35) {
                        hangWeepingVine(c, x, botY - 1, z, 2 + rng.nextInt(5));
                    }
                    // Crimson fungus & roots (keep camera spot around cx-21..cx-13, cz+8..cz+11 clear)
                    if (dx >= -22 && dx <= -12 && dz >= 7 && dz <= 12) continue;
                    double r = rng.nextDouble();
                    if (r < 0.18) c.set(x, topY + 1, z, Blocks.CRIMSON_ROOTS);
                    else if (r < 0.26) c.set(x, topY + 1, z, Blocks.CRIMSON_FUNGUS);
                }
            }
            // Two twisted crimson fungus trees framing the outer left of the ledge
            buildCrimsonTree(c, rng, cx - 10, 40, cz + 15, 7);
            buildCrimsonTree(c, rng, cx - 19, 39, cz + 16, 6);

            // Subtle distant warped nylium island far north-east for depth & cool-vs-warm contrast
            for (int dx = 18; dx <= 28; dx++) {
                for (int dz = -19; dz <= -11; dz++) {
                    double d = Math.hypot((dx - 23.0) / 5.0, (dz + 15.0) / 4.0);
                    if (d > 1.0) continue;
                    int x = cx + dx, z = cz + dz;
                    c.fillFast(x, LAVA_Y - 1, z, x, 34, z, Blocks.BASALT.defaultBlockState());
                    c.set(x, 35, z, Blocks.WARPED_NYLIUM);
                    if (rng.nextDouble() < 0.2) c.set(x, 36, z, Blocks.WARPED_ROOTS);
                    else if (rng.nextDouble() < 0.08) c.set(x, 36, z, Blocks.WARPED_FUNGUS);
                }
            }

            // 8. Ceiling weeping vines & glowstone clusters
            for (int i = 0; i < 36; i++) {
                int vx = cx - 28 + rng.nextInt(57);
                int vz = cz - 26 + rng.nextInt(53);
                for (int y = 72; y >= 56; y--) {
                    if (!c.get(vx, y, vz).isAir() && c.get(vx, y - 1, vz).isAir()) {
                        if (rng.nextDouble() < 0.35) {
                            c.set(vx, y - 1, vz, Blocks.GLOWSTONE);
                            c.set(vx, y - 2, vz, Blocks.GLOWSTONE);
                        } else {
                            hangWeepingVine(c, vx, y - 1, vz, 3 + rng.nextInt(7));
                        }
                        break;
                    }
                }
            }
        } finally {
            c.finish();
        }

        // Dramatic low 3/4 view gliding slowly along the glowing bridge over the molten lava sea.
        return new SceneSpec(
                "nether_bridge", "nether", 18000L,
                cx - 21.0, 41.2, cz + 10.5, -113.0f, -2.0f,
                cx - 13.5, 42.0, cz + 8.5, -121.0f, -1.2f
        );
    }

    private static void buildGothicBridgeArch(Canvas c, SplittableRandom rng, int ax, int deckY, int az, int height, boolean grand) {
        int topY = deckY + height;
        int thick = grand ? 1 : 0;
        for (int side : new int[]{-1, 1}) {
            int pz = az + side * 3;
            for (int dx = -thick; dx <= thick; dx++) {
                for (int y = deckY + 1; y <= topY - 3; y++) {
                    BlockState st = (y == deckY + 4 || y == deckY + 8)
                            ? Blocks.CRYING_OBSIDIAN.defaultBlockState()
                            : pickBlackstone(rng);
                    c.set(ax + dx, y, pz, st);
                }
            }
            // Pointed gothic turret finial
            c.set(ax, topY - 2, pz, Blocks.POLISHED_BLACKSTONE_BRICKS);
            c.set(ax, topY - 1, pz, Blocks.POLISHED_BLACKSTONE_BRICK_WALL);
            c.set(ax, topY, pz, grand ? Blocks.SOUL_LANTERN.defaultBlockState() : Blocks.LANTERN.defaultBlockState());
        }
        // Pointed arch crown spanning z = az - 2..az + 2
        for (int dz = -2; dz <= 2; dz++) {
            int adz = Math.abs(dz);
            int yIn = topY - 2 - adz * 2;
            int yOut = topY - adz;
            for (int y = yIn; y <= yOut; y++) {
                c.set(ax, y, az + dz, (y == yIn) ? Blocks.CRYING_OBSIDIAN.defaultBlockState() : pickBlackstone(rng));
                if (grand) {
                    c.set(ax - 1, y, az + dz, Blocks.NETHER_BRICKS);
                    c.set(ax + 1, y, az + dz, Blocks.NETHER_BRICKS);
                }
            }
            if (adz == 2) {
                Direction face = dz < 0 ? Direction.NORTH : Direction.SOUTH;
                c.set(ax, yIn - 1, az + dz, stair(Blocks.POLISHED_BLACKSTONE_BRICK_STAIRS, face, Half.TOP));
            }
        }
        // Spire pinnacle & hanging central glowing pendant
        c.set(ax, topY + 1, az, Blocks.POLISHED_BLACKSTONE_BRICKS);
        c.set(ax, topY + 2, az, Blocks.POLISHED_BLACKSTONE_BRICK_WALL);
        if (grand) {
            c.set(ax, topY + 3, az, Blocks.POLISHED_BLACKSTONE_BRICK_WALL);
            c.set(ax, topY - 3, az, CHAIN_Y);
            c.set(ax, topY - 4, az, CHAIN_Y);
            c.set(ax, topY - 5, az, Blocks.SHROOMLIGHT);
            c.set(ax, topY - 6, az, SOUL_LANTERN_HANG);
        } else {
            c.set(ax, topY - 3, az, CHAIN_Y);
            c.set(ax, topY - 4, az, LANTERN_HANG);
        }
    }

    // ------------------------------------------------------------------
    // Misc helpers & JSON writer
    // ------------------------------------------------------------------

    private static int findSolidGroundY(Canvas c, int x, int z, int minY, int maxY) {
        for (int y = maxY; y >= minY; y--) {
            BlockState st = c.get(x, y, z);
            if (!st.isAir() && !st.is(Blocks.WATER) && !st.is(Blocks.SNOW)
                    && !(st.getBlock() instanceof LeavesBlock)) {
                return y;
            }
        }
        return -1;
    }

    private static void writeScenesJson(Path outScenesJson, String worldName, List<SceneSpec> scenes) {
        if (outScenesJson == null) return;
        try {
            Path parent = outScenesJson.toAbsolutePath().normalize().getParent();
            if (parent != null) Files.createDirectories(parent);
            JsonObject root = new JsonObject();
            root.addProperty("world", worldName);
            root.addProperty("seed", SCENIC_SEED);
            JsonArray arr = new JsonArray();
            for (SceneSpec s : scenes) arr.add(s.toJson());
            root.add("scenes", arr);
            String json = new GsonBuilder().setPrettyPrinting().create().toJson(root) + "\n";
            Files.writeString(outScenesJson, json, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            LOG.error("[DemoScenic] failed writing {}", outScenesJson, t);
        }
    }
}