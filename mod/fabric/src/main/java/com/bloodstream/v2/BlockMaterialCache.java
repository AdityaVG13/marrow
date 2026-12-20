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
            id = NativeBloodV2.get().classifyBlock(name) & 0x1F;
        } catch (Throwable ignored) {
            id = 0;
        }
        Integer prev = CACHE.putIfAbsent(b, id);
        return prev != null ? prev : id;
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
