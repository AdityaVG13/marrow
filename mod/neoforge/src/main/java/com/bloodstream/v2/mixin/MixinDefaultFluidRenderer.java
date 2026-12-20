package com.bloodstream.v2.mixin;

import com.bloodstream.v2.BlockMaterialCache;
import net.caffeinemc.mods.sodium.client.model.color.ColorProvider;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.buffers.ChunkModelBuilder;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.DefaultFluidRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.material.Material;
import net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.TranslucentGeometryCollector;
import net.caffeinemc.mods.sodium.client.world.LevelSlice;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Tags fluid quads with material id 1 (water) or 7 (lava).
 */
@Mixin(value = DefaultFluidRenderer.class, remap = false)
public abstract class MixinDefaultFluidRenderer {
    @Inject(method = "render", at = @At("HEAD"))
    private void bloodstream$fluidMat(LevelSlice slice, BlockState blockState, FluidState fluidState, BlockPos pos, BlockPos origin,
                                      TranslucentGeometryCollector collector, ChunkModelBuilder builder, Material material,
                                      ColorProvider<FluidState> colorProvider, TextureAtlasSprite[] sprites, CallbackInfo ci) {
        if (fluidState.is(FluidTags.WATER)) BlockMaterialCache.setCurrent(1);
        else if (fluidState.is(FluidTags.LAVA)) BlockMaterialCache.setCurrent(7);
        else BlockMaterialCache.setCurrent(0);
    }

    @Inject(method = "render", at = @At("RETURN"))
    private void bloodstream$fluidClear(LevelSlice slice, BlockState blockState, FluidState fluidState, BlockPos pos, BlockPos origin,
                                        TranslucentGeometryCollector collector, ChunkModelBuilder builder, Material material,
                                        ColorProvider<FluidState> colorProvider, TextureAtlasSprite[] sprites, CallbackInfo ci) {
        BlockMaterialCache.reset();
    }
}
