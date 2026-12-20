package com.bloodstream.v2.mixin;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Enables all 6 v2 mixins only when Sodium is present and Iris is absent.
 * Uses classloader resource probes (never Class.forName) to avoid premature classloading.
 */
public final class BloodstreamMixinPlugin implements IMixinConfigPlugin {
    private static final String SODIUM_PROBE = "net/caffeinemc/mods/sodium/client/render/SodiumWorldRenderer.class";
    private static final String IRIS_PROBE = "net/irisshaders/iris/Iris.class";
    private static final List<String> MIXINS = List.of(
            "MixinBlockRenderer",
            "MixinDefaultFluidRenderer",
            "MixinChunkMeshBufferBuilder",
            "MixinDefaultChunkRenderer",
            "MixinShaderChunkRenderer",
            "MixinLevelRenderer");
    private boolean enabled = false;

    @Override
    public void onLoad(String mixinPackage) {
        ClassLoader cl = BloodstreamMixinPlugin.class.getClassLoader();
        if (cl == null) cl = Thread.currentThread().getContextClassLoader();
        boolean sodium = cl != null && cl.getResource(SODIUM_PROBE) != null;
        boolean iris = cl != null && cl.getResource(IRIS_PROBE) != null;
        enabled = sodium && !iris;
        if (enabled && Boolean.getBoolean("bloodstream.v2.disableMixins")) enabled = false;
        System.out.println("[Bloodstream] v2 MixinPlugin: active=" + enabled);
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return enabled;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
        // no-op
    }

    @Override
    public List<String> getMixins() {
        return enabled ? MIXINS : null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        // no-op
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        // no-op
    }
}
