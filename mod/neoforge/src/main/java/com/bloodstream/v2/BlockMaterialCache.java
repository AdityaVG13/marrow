package com.bloodstream.v2;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.resources.ResourceLocation;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-chunk-compile-worker-thread material id state + thread-safe block -> 5-bit matId cache.
 * The native classifier runs once per block type and the result is cached forever.
 */
public final class BlockMaterialCache {
    private static final ThreadLocal<Integer> CURRENT = ThreadLocal.withInitial(() -> 0);
    private static final ConcurrentHashMap<Block, Integer> CACHE = new ConcurrentHashMap<>(512);

    private BlockMaterialCache() {}

    public static int get(Block b) {
        if (b == null) return 0;
        Integer cached = CACHE.get(b);
        if (cached != null) return cached;
        int id = 0;
        try {
            ResourceLocation key = BuiltInRegistries.BLOCK.getKey(b);
            String name = key == null ? "" : key.toString();
            String path = name.startsWith("minecraft:") ? name.substring(10) : name;
            int scenic = classifyScenic(path);
            id = scenic >= 0 ? scenic : (NativeBloodV2.get().classifyBlock(name) & 0x1F);
        } catch (Throwable ignored) {
            id = 0;
        }
        Integer prev = CACHE.putIfAbsent(b, id);
        return prev != null ? prev : id;
    }

    /**
     * Exact 5-bit matId overrides for MC 1.21.1 scenic emissives, snow, ice, coral/plants, and leaves.
     * Runs before NativeBloodV2 so prebuilt native libs stay aligned with shader material IDs.
     */
    private static int classifyScenic(String n) {
        if (n.isEmpty()) return 0;
        switch (n) {
            // 7: lava / magma
            case "lava":
            case "flowing_lava":
            case "magma_block":
                return 7;
            // 10: sea_lantern / soul / beacon / crying_obsidian / respawn_anchor / sea_pickle / conduit / glow_lichen
            // (checked before generic torch/lantern/campfire/fire and water-plant rules)
            case "sea_lantern":
            case "soul_lantern":
            case "soul_torch":
            case "soul_wall_torch":
            case "soul_campfire":
            case "soul_fire":
            case "beacon":
            case "crying_obsidian":
            case "respawn_anchor":
            case "sea_pickle":
            case "conduit":
            case "glow_lichen":
                return 10;
            // 26: redstone torches stay distinct from warm torch/lantern (8)
            case "redstone_torch":
            case "redstone_wall_torch":
                return 26;
            // 8: torch / lantern / campfire / fire / jack_o_lantern / candle
            case "torch":
            case "wall_torch":
            case "lantern":
            case "campfire":
            case "fire":
            case "jack_o_lantern":
            case "candle":
            case "candle_cake":
                return 8;
            // 9: glowstone / shroomlight / redstone_lamp / warm & verdant froglights
            case "glowstone":
            case "shroomlight":
            case "redstone_lamp":
            case "ochre_froglight":
            case "verdant_froglight":
                return 9;
            // 28: end_rod / pearlescent_froglight
            case "end_rod":
            case "pearlescent_froglight":
                return 28;
            // 18: snow (exact so powder_snow_cauldron stays metal 15)
            case "snow":
            case "snow_block":
            case "powder_snow":
                return 18;
            // 12: ice
            case "ice":
            case "packed_ice":
            case "blue_ice":
            case "frosted_ice":
                return 12;
            // 21: kelp / seagrass / coral
            case "kelp":
            case "kelp_plant":
            case "seagrass":
            case "tall_seagrass":
            case "tube_coral":
            case "brain_coral":
            case "bubble_coral":
            case "fire_coral":
            case "horn_coral":
                return 21;
            // 2: azalea bushes alongside *_leaves
            case "azalea":
            case "flowering_azalea":
                return 2;
            default:
                break;
        }
        if (n.endsWith("_leaves")) return 2;
        if (n.endsWith("_candle") || n.endsWith("_candle_cake")
                || n.endsWith("_torch") || n.endsWith("_lantern") || n.endsWith("_campfire")) {
            return 8;
        }
        // Keep solid full-cube coral blocks rigid (stone 20) so underwater waving only moves fans/plants (21).
        if (n.endsWith("_coral_block")) return 20;
        if (n.endsWith("_coral") || n.endsWith("_coral_fan") || n.endsWith("_coral_wall_fan")) return 21;
        return -1;
    }

    public static int getCurrent() {
        Integer v = CURRENT.get();
        return v == null ? 0 : v;
    }

    public static void setCurrent(int matId) {
        CURRENT.set(matId & 0x1F);
    }

    public static void reset() {
        CURRENT.set(0);
    }
}
