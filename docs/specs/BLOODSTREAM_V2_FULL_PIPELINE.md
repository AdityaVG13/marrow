# Bloodstream v2 — Full-Pipeline Execution Architecture (Sodium 0.6.13 + MC 1.21.1)

Status: implementation spec for Wave 3B. Every class name, method descriptor, field name, GL format and
ABI signature below was verified against the actual
`sodium-neoforge-0.6.13+mc1.21.1.jar` and the MC 1.21.1 Mojang-mapped client used by this repo.
Companion contracts: `docs/specs/BLOODSTREAM_V2_UBO.md` (UBO, material IDs, sampler units) and
`docs/specs/BLOODSTREAM_CONTRACT.md` (loader + compiler contract).

---

## 1. File / Package Layout (Wave 3B)

Common Java sources (shared by Fabric/NeoForge/Forge sourceSets), new package
`com.bloodstream.v2` under `mod/common/src/main/java/com/bloodstream/v2/`:

| File | Role |
|---|---|
| `mixin/MixinBlockRenderer.java` | Sets `BlockMaterialCache` `ThreadLocal<Integer>` matId for block models |
| `mixin/MixinDefaultFluidRenderer.java` | Sets matId `1` water / `7` lava for fluid quads |
| `mixin/MixinChunkMeshBufferBuilder.java` | `@ModifyVariable` packs matId into Sodium material bits |
| `mixin/MixinDefaultChunkRenderer.java` | `getVisibleFaces` -> `ModelQuadFacing.ALL` during shadow pass |
| `mixin/MixinShaderChunkRenderer.java` | 3 cached Blood programs per `ChunkShaderOptions`, UBO block 0, 0-rebuild switching |
| `mixin/MixinLevelRenderer.java` | Orchestrates Phases 1–7, suppresses vanilla sky/clouds/terrain layers |
| `mixin/BloodstreamMixinPlugin.java` | `IMixinConfigPlugin`: enables all v2 mixins iff Sodium present AND Iris absent |
| `BlockMaterialCache.java` | `ThreadLocal<Integer> CURRENT` + `ConcurrentHashMap<Block,Integer>` cache -> `bshader_classify_block` |
| `BloodstreamV2State.java` | `ThreadLocal` frame/phase state (`GBUFFER`, `SHADOW`, `WATER`, `FULLSCREEN`), active predicate, frame context |
| `BloodstreamV2Pipeline.java` | Singleton: FBOs/textures/UBO/fullscreen VAO/fullscreen programs, Phase 0–7 frame executor |
| `BloodChunkShaderInterface.java` | `ChunkShaderInterface` impl for `sodium_gbuffer`, `sodium_shadow`, `sodium_water` |
| `NativeBloodV2.java` | LWJGL LibFFI reflection bridge for the 6 `bshader_*` v2 ABI symbols |

Resources (platform-shared, copied into every loader jar):
- `assets/bloodstream/shaders/fullscreen.vsh`, `deferred.fsh`, `composite.fsh`, `bloom_down.fsh`,
  `bloom_up.fsh`, `final.fsh`, `flash_final.fsh`
- `assets/bloodstream/shaders/sodium_gbuffer.vsh`, `sodium_gbuffer.fsh`, `sodium_shadow.vsh`,
  `sodium_shadow.fsh`, `sodium_water.vsh`, `sodium_water.fsh` (source: `shaders-v2/`)
- `assets/bloodstream/atlas/textures/blood_noise.png`, `blood_tod_atlas.png`, `blood_grade_atlas.png`
  (already copied by existing Gradle `processResources` from `compiler/build/atlas/`)
- `bloodstream-v2.mixins.json` (in each platform's resources, or a shared resources dir)

> Build wiring note (do not edit here; Wave 3B owns mod/): add `shaders-v2/*.{vsh,fsh}` to the Gradle
> `processResources` copy target `assets/bloodstream/shaders` (same pattern v1 uses for `shaders-engine`),
> and register the mixin config in `fabric.mod.json` (`"mixins": ["bloodstream-v2.mixins.json"]`) and on
> NeoForge/Forge (MANIFEST `MixinConfigs` or mod-file mixin config entry). Add MixinExtras/Sponge Mixin as
> the loader already provides; this spec uses only standard Sponge annotations (`@Inject`, `@Redirect`,
> `@ModifyVariable`, `@Shadow`, `@Unique`) — no MixinExtras needed.

### 1.1 Mixin config (`bloodstream-v2.mixins.json`)

```json
{
  "package": "com.bloodstream.v2.mixin",
  "required": false,
  "compatibilityLevel": "JAVA_21",
  "plugin": "com.bloodstream.v2.mixin.BloodstreamMixinPlugin",
  "injectors": { "defaultRequire": 1 },
  "client": [
    "MixinBlockRenderer",
    "MixinDefaultFluidRenderer",
    "MixinChunkMeshBufferBuilder",
    "MixinDefaultChunkRenderer",
    "MixinShaderChunkRenderer",
    "MixinLevelRenderer"
  ]
}
```

Use `@Mixin(value = <Sodium class>, remap = false)` for the 5 Sodium-targeting mixins (Sodium class and
member names are stable/unobfuscated on both Fabric and NeoForge). Use `@Mixin(LevelRenderer.class)`
(default `remap = true`) for `MixinLevelRenderer`. Set pixel/priority default (1000); never use
`@Overwrite` so Sodium's own mixins keep working.

---

## 2. Exact Verified Sodium 0.6.13 / MC 1.21.1 Facts (do not deviate)

| Fact | Verified value |
|---|---|
| CompactChunkVertex stride | `20` bytes/vertex; attrs bound at `0=a_Position(uvec2 RG32_UINT)`, `1=a_Color(vec4 RGBA8_UNORM)`, `2=a_TexCoord(uvec2 RG16_UINT)`, `3=a_LightAndData(uvec4 RGBA8_UINT)` |
| `a_LightAndData` bytes | byte0..1 = light (lo/hi), byte2 = Sodium material bits (`(materialBits & 0xFF)`), byte3 = drawId |
| Vertex encode | `CompactChunkVertex.encoder` calls `packLightAndData(light, materialBits, drawId) = (light & 0xFFFF) | ((materialBits & 0xFF) << 16) | ((drawId & 0xFF) << 24)` |
| Sodium material bits | bits 0..2 only: bit0 = mip, bits1..2 = alpha cutoff (`(material >> 1) & 3`). Bits 3..7 of byte2 are free for the 5-bit matId -> **zero extra vertex bytes** |
| `ChunkMeshBufferBuilder.push` | two overloads: `push(Vertex[], Material)` -> `push(Vertex[], material.bits())`, and `push(Vertex[], int)` descriptor `([Lnet/caffeinemc/mods/sodium/client/render/chunk/vertex/format/ChunkVertexEncoder$Vertex;I)V` |
| `BlockRenderer.renderModel` | `(Lnet/minecraft/client/resources/model/BakedModel;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/BlockPos;)V` |
| `DefaultFluidRenderer.render` | `(Lnet/caffeinemc/mods/sodium/client/world/LevelSlice;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/BlockPos;Lnet/caffeinemc/mods/sodium/client/render/chunk/translucent_sorting/TranslucentGeometryCollector;Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/buffers/ChunkModelBuilder;Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/material/Material;Lnet/caffeinemc/mods/sodium/client/model/color/ColorProvider;Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;)V` |
| `DefaultChunkRenderer.getVisibleFaces` | `private static int getVisibleFaces(int,int,int,int,int,int)`, descriptor `(IIIIII)I`; `ModelQuadFacing.ALL` = `(1 << 7) - 1 = 127` |
| `ShaderChunkRenderer` | `private final Map<ChunkShaderOptions, GlProgram<ChunkShaderInterface>> programs`; `protected final ChunkVertexType vertexType`; `protected GlProgram<ChunkShaderInterface> activeProgram`; `protected GlProgram<ChunkShaderInterface> compileProgram(ChunkShaderOptions)`; `protected void begin(TerrainRenderPass)`; `protected void end(TerrainRenderPass)`; `public void delete(CommandList)` |
| `ShaderChunkRenderer.begin` order | `pass.startDrawing(); options = new ChunkShaderOptions(ChunkFogMode.SMOOTH, pass, vertexType); activeProgram = compileProgram(options); activeProgram.bind(); activeProgram.getInterface().setupState();` |
| `ChunkShaderOptions` | record `(ChunkFogMode fog, TerrainRenderPass pass, ChunkVertexType vertexType)`; use `pass.isTranslucent()` |
| `SodiumWorldRenderer.drawChunkLayer` | `drawChunkLayer(RenderType, ChunkRenderMatrices, double x, double y, double z)`; **only** `RenderType.solid()` (renders Sodium `SOLID` **and** `CUTOUT`) and `RenderType.translucent()` (renders `TRANSLUCENT`) draw; `cutout()`/`cutoutMipped()` are no-ops |
| `ChunkRenderMatrices` | record `(Matrix4fc projection, Matrix4fc modelView)` |
| `u_RegionOffset` convention | `setModelMatrixUniforms` sets `u_RegionOffset = regionOrigin - floor(camera) - frac(camera)`; the x,y,z passed to `drawChunkLayer` are **absolute world camera coordinates** (`camera.getPosition()`). The vertex shader reconstructs camera-relative world pos |
| `ShaderLoader` | `getShaderSource(ResourceLocation)` loads classpath `/assets/<ns>/shaders/<path>` (path includes extension!). `loadShader(ShaderType, ResourceLocation, ShaderConstants)` wraps `new GlShader(type, id, ShaderParser.parseShader(source, constants))` |
| `GlProgram.builder` | `builder(ResourceLocation)` -> `.attachShader(GlShader)...\.bindAttribute(name, index)\.bindFragmentData(name, index)\.link(Function<ShaderBindingContext,T>)`; `GlShader` must be `.delete()`d after link |
| `GlProgram.bindUniformBlock` | calls `glGetUniformBlockIndex(program, name)` (throws NPE if `-1`) then `glUniformBlockBinding(program, idx, bindingPoint)` and returns `GlUniformBlock(bindingPoint)` |
| `DefaultShaderInterface` danger | binds all 6 Sodium uniforms + `ChunkFogMode.SMOOTH` fog uniforms **non-optionally**; our `sodium_shadow` has no fog uniforms -> **do NOT use `DefaultShaderInterface`**; implement `BloodChunkShaderInterface` with `bindUniformOptional` |
| MC `LevelRenderer.renderLevel` | `(Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/GameRenderer;Lnet/minecraft/client/renderer/LightTexture;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V` (slots: 6 = modelView/modelMatrix, 7 = projectionMatrix). Camera pos locals are absolute `camera.getPosition()` |
| MC `LevelRenderer.renderSky` | `renderSky(Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;FLnet/minecraft/client/Camera;ZLjava/lang/Runnable;)V` |
| MC `LevelRenderer.renderClouds` | `renderClouds(Lcom/mojang/blaze3d/vertex/PoseStack;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;FDDD)V` |
| MC `renderSectionLayer` call sites in `renderLevel` | **7** INVOKE sites, ordinal 0..6: 0=`solid`, 1=`cutoutMipped`, 2=`cutout`, 3=`translucent` (non-Fabulous), 4=`tripwire` (non-Fabulous), 5=`translucent` (Fabulous), 6=`tripwire` (Fabulous). Target: `Lnet/minecraft/client/renderer/LevelRenderer;renderSectionLayer(Lnet/minecraft/client/renderer/RenderType;DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V` |
| MC `RenderTarget` | public `width`, `height`, `frameBufferId`; `Minecraft.getInstance().getMainRenderTarget()`; `getColorTextureId()`, `getDepthTextureId()`; main depth texture is unsized `GL_DEPTH_COMPONENT` (internal=format=6402, type=GL_FLOAT) |
| `FluidState` | `is(TagKey<Fluid>)`, `is(Fluid)`; use `FluidTags.WATER` / `FluidTags.LAVA` |
| `DeltaTracker` | `getGameTimeDeltaPartialTick(boolean)`, `getGameTimeDeltaTicks()`, `getRealtimeDeltaTicks()` |

---

## 3. Mixin 1 — `MixinBlockRenderer`

Target: `net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer`
(extends `...frapi.render.AbstractBlockRenderContext`).

```java
@Mixin(value = net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer.class, remap = false)
public abstract class MixinBlockRenderer {
    @Inject(method = "renderModel(Lnet/minecraft/client/resources/model/BakedModel;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/BlockPos;)V", at = @At("HEAD"))
    private void bloodstream$setMat(BakedModel model, BlockState state, BlockPos pos, BlockPos origin, CallbackInfo ci) {
        BlockMaterialCache.setCurrent(BlockMaterialCache.get(state.getBlock()));
    }

    @Inject(method = "renderModel(Lnet/minecraft/client/resources/model/BakedModel;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/BlockPos;)V", at = @At("RETURN"))
    private void bloodstream$clearMat(BakedModel model, BlockState state, BlockPos pos, BlockPos origin, CallbackInfo ci) {
        BlockMaterialCache.reset();
    }
}
```

Contract:
- `BlockMaterialCache` is per-chunk-compile-worker-thread (`ThreadLocal<Integer> CURRENT`, default `0`).
- `BlockMaterialCache.get(Block block)`: look up `BlockResourceLocation id = BuiltInRegistries.BLOCK.getKey(block)` ->
  `String name = id.toString()` (e.g. `minecraft:oak_leaves`) -> `NativeBloodV2.classifyBlock(name) & 0x1F`.
  Cache in `ConcurrentHashMap<Block, Integer>` (thread-safe across Sodium worker threads). If the loaded
  pack's `block.properties` (`bshader_parse_props` kind=1) defines an override for `name`, the override id
  `& 0x1F` wins over `bshader_classify_block`.
- `BlockMaterialCache.getCurrent()` returns `0` when unset. `setCurrent(int)` / `reset()` are used by
  both `MixinBlockRenderer` and `MixinDefaultFluidRenderer`.
- All quad emission inside `renderModel` (`processQuad -> bufferQuad -> ChunkModelBuilder.getVertexBuffer(facing).push(vertices, material.bits())`,
  including fallback consumers) happens between HEAD and RETURN on the same thread.

## 4. Mixin 2 — `MixinDefaultFluidRenderer`

Target: `net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.DefaultFluidRenderer`.

```java
@Mixin(value = net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.DefaultFluidRenderer.class, remap = false)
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
```

`render` is unique in this class (no descriptor needed in `method = "render"`). `MAT_WATER = 1`, `MAT_LAVA = 7`.

## 5. Mixin 3 — `MixinChunkMeshBufferBuilder` (zero extra vertex bytes)

Target: `net.caffeinemc.mods.sodium.client.render.chunk.vertex.builder.ChunkMeshBufferBuilder`.

```java
@Mixin(value = net.caffeinemc.mods.sodium.client.render.chunk.vertex.builder.ChunkMeshBufferBuilder.class, remap = false)
public abstract class MixinChunkMeshBufferBuilder {
    @ModifyVariable(
        method = "push([Lnet/caffeinemc/mods/sodium/client/render/chunk/vertex/format/ChunkVertexEncoder$Vertex;I)V",
        at = @At("HEAD"), argsOnly = true, ordinal = 0
    )
    private int bloodstream$packMatId(int materialBits) {
        int matId = BlockMaterialCache.getCurrent() & 0x1F;
        return (materialBits & 0x07) | (matId << 3);
    }
}
```

Exact bit contract (must match `BLOODSTREAM_V2_UBO.md` and the v2 Sodium shaders):
- Input `materialBits` = `Material.bits()`: bit0 = mip, bits1..2 = alpha cutoff.
- Output byte2 of `a_LightAndData` = `(materialBits & 0x07) | ((matId & 0x1F) << 3)`, masked to 8 bits by
  `CompactChunkVertex.packLightAndData` and read in GLSL as `(a_LightAndData[2] >> 3u) & 31u`.
- `matId == 0` leaves Sodium's material bits unchanged. No vertex layout/stride change (`STRIDE == 20`),
  no chunk rebuild when Bloodstream toggles on/off or between shadow/gbuffer/water programs.

## 6. Mixin 4 — `MixinDefaultChunkRenderer` (shadow face culling)

Target: `net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer`.

```java
@Mixin(value = net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer.class, remap = false)
public abstract class MixinDefaultChunkRenderer {
    @Inject(method = "getVisibleFaces(IIIIII)I", at = @At("HEAD"), cancellable = true)
    private static void bloodstream$allFacesInShadow(int camX, int camY, int camZ, int originX, int originY, int originZ,
                                                    CallbackInfoReturnable<Integer> cir) {
        if (BloodstreamV2State.isShadowPass()) cir.setReturnValue(ModelQuadFacing.ALL); // 127
    }
}
```

`getVisibleFaces` is only consulted when `useBlockFaceCulling` is enabled; returning `ModelQuadFacing.ALL`
(127) forces every face of every submitted section into the shadow program so back/side faces relative
to the main camera cast shadows into the viewport. `BloodstreamV2State.isShadowPass()` is true only inside
Phase 1 on the render thread.

> Shadow caster coverage note: Sodium's chunk render lists are built by `setupTerrain` for the main camera
> frustum; `getVisibleFaces -> ALL` removes per-section face culling, not list-level frustum culling. If
> off-frustum casters are required, MixinLevelRenderer may call
> `SodiumWorldRenderer.instance().setupTerrain(camera, shadowViewport, false, true)` before Phase 1 and
> restore the main view at the end of Phase 1 (no extra mixin needed). Baseline Wave 3B ships without the
> extra setupTerrain pass; add only if visual QA shows missing behind-camera casters.

## 7. Mixin 5 — `MixinShaderChunkRenderer` (3 cached programs per `ChunkShaderOptions`)

Target: `net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer`.

### 7.1 Program loading

For each `ChunkShaderOptions key` (record equality: fog + pass + vertexType), lazily build a
`BloodProgramSet` holding **3** `GlProgram<ChunkShaderInterface>`:
`gbuffer`, `shadow`, `water`, built from classpath resources under
`assets/bloodstream/shaders/` (namespace `bloodstream`, path includes extension):

| Kind | Vertex shader | Fragment shader | Fragment outputs bound | Sampler uniforms (unit) |
|---|---|---|---|---|
| `GBUFFER` | `sodium_gbuffer.vsh` | `sodium_gbuffer.fsh` | `gAlbedo`->0, `gNormalMat`->1, `gLight`->2 | `u_BlockTex`(0), `u_LightTex`(1) |
| `SHADOW` | `sodium_shadow.vsh` | `sodium_shadow.fsh` | none (depth only) | `u_BlockTex`(0), `u_LightTex`(1) |
| `WATER` | `sodium_water.vsh` | `sodium_water.fsh` | `fragColor`->0 | `u_BlockTex`(0), `u_LightTex`(1), `uDepth1`(4), `uHdrCopy`(5), `uShadowTex`(6), `uNoise`(7) |

Build helper (`bloodstream$build(ResourceLocation name, String vshFile, String fshFile, BloodProgramKind kind, ChunkShaderOptions options)`):

```java
ResourceLocation vshId = ResourceLocation.fromNamespaceAndPath("bloodstream", vshFile); // e.g. "sodium_gbuffer.vsh"
ResourceLocation fshId = ResourceLocation.fromNamespaceAndPath("bloodstream", fshFile);
ShaderConstants constants = ShaderConstants.builder().build(); // our v2 Sodium shaders are self-contained GLSL 330 core
GlShader vsh = ShaderLoader.loadShader(ShaderType.VERTEX, vshId, constants);
GlShader fsh = ShaderLoader.loadShader(ShaderType.FRAGMENT, fshId, constants);
try {
    GlProgram.Builder b = GlProgram.builder(name)                  // e.g. bloodstream:sodium_gbuffer
        .attachShader(vsh).attachShader(fsh)
        .bindAttribute("a_Position", 0)                            // ChunkShaderBindingPoints.ATTRIBUTE_POSITION
        .bindAttribute("a_Color", 1)
        .bindAttribute("a_TexCoord", 2)
        .bindAttribute("a_LightAndData", 3);                       // a_LightAndData is RGBA8_UINT -> 4 bytes
    if (kind == GBUFFER) {
        b.bindFragmentData("gAlbedo", 0).bindFragmentData("gNormalMat", 1).bindFragmentData("gLight", 2);
    } else if (kind == WATER) {
        b.bindFragmentData("fragColor", 0);
    }
    GlProgram<ChunkShaderInterface> prog = b.link(ctx -> new BloodChunkShaderInterface(ctx, options, kind));
    prog.bindUniformBlock("BloodUbo", 0); // glGetUniformBlockIndex + glUniformBlockBinding(prog, idx, 0)
    return prog;
} finally {
    vsh.delete();
    fsh.delete();
}
```

`BloodChunkShaderInterface implements ChunkShaderInterface`:
- Fields (all resolved with `ShaderBindingContext.bindUniformOptional`, safe when a uniform is optimized out):
  `u_ModelViewMatrix` (`GlUniformMatrix4f`), `u_ProjectionMatrix` (`GlUniformMatrix4f`),
  `u_RegionOffset` (`GlUniformFloat3v`), `u_TexCoordShrink` (`GlUniformFloat2v`),
  `u_BlockTex`/`u_LightTex` (`GlUniformInt`), fog `u_FogColor` (`GlUniformFloat4v`), `u_FogShape` (`GlUniformInt`),
  `u_FogStart`/`u_FogEnd` (`GlUniformFloat`), and for `WATER`: `uDepth1`/`uHdrCopy`/`uShadowTex`/`uNoise` (`GlUniformInt`).
  On construction set sampler units by name: `u_BlockTex=0, u_LightTex=1, uDepth1=4, uHdrCopy=5, uShadowTex=6, uNoise=7`.
- `setupState()`:
  - Bind block atlas on unit 0: `GlStateManager._activeTexture(GL13.GL_TEXTURE0); GlStateManager._bindTexture(TextureUtil.getBlockTextureId());`
  - Bind vanilla lightmap on unit 1: `GlStateManager._activeTexture(GL13.GL_TEXTURE0 + 1); GlStateManager._bindTexture(TextureUtil.getLightTextureId());`
  - Compute `u_TexCoordShrink`: cast `Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS)` to
    `net.caffeinemc.mods.sodium.mixin.core.render.texture.TextureAtlasAccessor` for `getWidth()/getHeight()`;
    `double S = 1.0 / 32768.0; double V = 1 << RenderDevice.INSTANCE.getSubTexelPrecisionBits();`
    `shrink.x = (float)(S - 1.0 / (width * V)); shrink.y = (float)(S - 1.0 / (height * V));` (exact Sodium DefaultShaderInterface math).
  - Set fog fallbacks from `RenderSystem.getShaderFogStart()`, `getShaderFogEnd()`, `getShaderFogColor()`,
    `getShaderFogShape() == FogShape.CYLINDER ? 1 : 0` (only used by `ctrl.w < 0.5` passthrough).
  - If `kind == WATER`: bind units 4..7 via `GlStateManager._activeTexture(GL13.GL_TEXTURE0 + unit); _bindTexture(texId)`:
    4 = `BloodstreamV2Textures.depthTex1()`, 5 = `BloodstreamV2Textures.hdrCopyTex()`, 6 = `BloodstreamV2Textures.shadowTex()`
    (sampler2DShadow, compare mode LEQUAL), 7 = `BloodstreamV2Textures.noiseTex()`.
  - Restore `GlStateManager._activeTexture(GL13.GL_TEXTURE0)`.
- `resetState()`: restore `GlStateManager._activeTexture(GL13.GL_TEXTURE0)` (Sodium's own default is a no-op).
- `setProjectionMatrix(Matrix4fc m)` -> `u_ProjectionMatrix.set(m)`; `setModelViewMatrix(Matrix4fc m)` ->
  `u_ModelViewMatrix.set(m)`; `setRegionOffset(float x,float y,float z)` -> `u_RegionOffset.set(x,y,z)`.
  (Called by `DefaultChunkRenderer.render` on `activeProgram.getInterface()`; our program overrides these uniforms
  for Sodium's built-in interface contract. `sodium_shadow.vsh` keeps `u_ModelViewMatrix`/`u_ProjectionMatrix` active
  but computes `gl_Position` from `shadowMatrix`; that is expected.)

### 7.2 Mixin injections on `ShaderChunkRenderer`

```java
@Mixin(value = net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer.class, remap = false)
public abstract class MixinShaderChunkRenderer {
    @Shadow protected ChunkVertexType vertexType;
    @Shadow protected GlProgram<ChunkShaderInterface> activeProgram;
    @Unique private final Map<ChunkShaderOptions, BloodProgramSet> bloodstream$sets = new HashMap<>();

    @Inject(method = "begin", at = @At("HEAD"), cancellable = true)
    private void bloodstream$begin(TerrainRenderPass pass, CallbackInfo ci) {
        if (!BloodstreamV2State.isActive()) return; // vanilla Sodium path untouched
        pass.startDrawing();
        ChunkShaderOptions options = new ChunkShaderOptions(ChunkFogMode.SMOOTH, pass, this.vertexType);
        GlProgram<ChunkShaderInterface> prog = bloodstream$select(options, pass);
        this.activeProgram = prog;
        prog.bind();
        prog.getInterface().setupState();
        ci.cancel();
    }

    @Inject(method = "compileProgram", at = @At("HEAD"), cancellable = true)
    private void bloodstream$compileProgram(ChunkShaderOptions options, CallbackInfoReturnable<GlProgram<ChunkShaderInterface>> cir) {
        if (!BloodstreamV2State.isActive()) return;
        cir.setReturnValue(bloodstream$select(options, options.pass()));
    }

    @Inject(method = "delete", at = @At("HEAD"))
    private void bloodstream$delete(CommandList commands, CallbackInfo ci) {
        for (BloodProgramSet set : bloodstream$sets.values()) {
            set.gbuffer.delete(); set.shadow.delete(); set.water.delete();
        }
        bloodstream$sets.clear();
    }
}
```

- **Translucent GL state**: after `pass.startDrawing()` when `pass.isTranslucent()`, call
  `GlStateManager._enableBlend(); GlStateManager._blendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE); GlStateManager._depthMask(false);`
  so RenderType state shards cannot undo the water pass blend/depth-mask contract.
- Selection (`bloodstream$select(options, pass)`):
- `BloodProgramKind kind = BloodstreamV2State.currentKind(pass.isTranslucent())`:
  - `Phase.SHADOW` -> `SHADOW`
  - else `pass.isTranslucent()` -> `WATER`
  - else -> `GBUFFER`
- `BloodProgramSet set = bloodstream$sets.computeIfAbsent(options, o -> bloodstream$buildSet(o));` where
  `buildSet(o)` eagerly links all 3 programs (`gbuffer`, `shadow`, `water`) so first use of any pass never
  links mid-frame. Return the program matching `kind`.
- Switching shadow -> gbuffer -> water -> vanilla is purely which cached `GlProgram` is bound; zero chunk
  rebuilds, zero vertex data changes. When `!BloodstreamV2State.isActive()`, both injections return early and
  Sodium's vanilla program path/cache is used unchanged.
- `end(TerrainRenderPass)` needs no mixin: vanilla calls `activeProgram.getInterface().resetState()`,
  `activeProgram.unbind()`, `activeProgram = null`, `pass.endDrawing()`, which is correct for our interface.

## 8. Mixin 6 — `MixinLevelRenderer` (Phase 0–7 orchestration + vanilla suppression)

Target: `net.minecraft.client.renderer.LevelRenderer`.

### 8.1 Frame context capture & redirect map

```java
@Mixin(LevelRenderer.class)
public abstract class MixinLevelRenderer {
    @Unique private static final ThreadLocal<BloodstreamV2State.FrameCtx> BLOOD$CTX = new ThreadLocal<>();

    @Inject(method = "renderLevel(Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/GameRenderer;Lnet/minecraft/client/renderer/LightTexture;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V",
            at = @At("HEAD"))
    private void bloodstream$capture(DeltaTracker delta, boolean renderOutline, Camera camera, GameRenderer gameRenderer,
                                     LightTexture lightTexture, Matrix4f modelMatrix, Matrix4f projectionMatrix, CallbackInfo ci) {
        if (BloodstreamV2Pipeline.isActive()) {
            BLOOD$CTX.set(new BloodstreamV2State.FrameCtx(delta, camera, modelMatrix, projectionMatrix));
        }
    }

    @Inject(method = "renderLevel(Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/GameRenderer;Lnet/minecraft/client/renderer/LightTexture;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V", at = @At("RETURN"))
    private void bloodstream$release(... same 7 args ..., CallbackInfo ci) {
        BLOOD$CTX.remove();
        BloodstreamV2State.clearFrame();
    }

    // ordinal 0 = solid -> run the full Bloodstream v2 frame once here (after setupRender/compileSections)
    @Redirect(method = "renderLevel(Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/GameRenderer;Lnet/minecraft/client/renderer/LightTexture;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V",
        at = @At(value = "INVOKE", ordinal = 0,
                 target = "Lnet/minecraft/client/renderer/LevelRenderer;renderSectionLayer(Lnet/minecraft/client/renderer/RenderType;DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V"))
    private void bloodstream$mainPass(LevelRenderer self, RenderType layer, double x, double y, double z,
                                      Matrix4f modelMatrix, Matrix4f projectionMatrix) {
        if (BloodstreamV2Pipeline.isActive()) {
            BloodstreamV2State.FrameCtx ctx = BLOOD$CTX.get();
            if (ctx != null) BloodstreamV2Pipeline.getInstance().renderFrame(self, ctx, x, y, z, modelMatrix, projectionMatrix);
            return; // vanilla solid/cutout layers fully replaced by Phases 1–7
        }
        this.renderSectionLayer(layer, x, y, z, modelMatrix, projectionMatrix); // @Shadow private original (Sodium @Overwrite)
    }

    // ordinals 1..6: cutoutMipped, cutout, translucent/tripwire (non-Fabulous), translucent/tripwire (Fabulous)
    // one handler per ordinal; each is:
    //   if (BloodstreamV2Pipeline.isActive()) return; else this.renderSectionLayer(layer, x, y, z, modelMatrix, projectionMatrix);

    @Redirect(method = "renderLevel(Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/GameRenderer;Lnet/minecraft/client/renderer/LightTexture;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;renderSky(Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;FLnet/minecraft/client/Camera;ZLjava/lang/Runnable;)V"))
    private void bloodstream$skipSky(LevelRenderer self, Matrix4f mv, Matrix4f proj, float partialTick, Camera cam, boolean thickFog, Runnable fogCb) {
        if (!BloodstreamV2Pipeline.isActive()) self.renderSky(mv, proj, partialTick, cam, thickFog, fogCb);
    }

    @Redirect(method = "renderLevel(Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/GameRenderer;Lnet/minecraft/client/renderer/LightTexture;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;renderClouds(Lcom/mojang/blaze3d/vertex/PoseStack;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;FDDD)V"))
    private void bloodstream$skipClouds(LevelRenderer self, PoseStack pose, Matrix4f mv, Matrix4f proj, float partialTick,
                                        double x, double y, double z) {
        if (!BloodstreamV2Pipeline.isActive()) self.renderClouds(pose, mv, proj, partialTick, x, y, z);
    }
}
```

Notes:
- Declare `@Shadow private void renderSectionLayer(RenderType, double, double, double, Matrix4f, Matrix4f);` to call
  Sodium's overwritten original when inactive. `@Redirect` ordinals count the 7 INVOKE sites in bytecode order listed in §2.
- When active, sky and clouds are drawn procedurally by `deferred/composite/final`; vanilla `renderSky`/`renderClouds`
  are no-ops. Vanilla entities/block entities/particles/hand rendered later in `renderLevel` draw onto `mainFbo`
  after our final pass (depth-tested against main depth which still holds opaque terrain depth).
- `renderFrame` runs inside a `try/catch (Throwable)`: on error log once, set pipeline unhealthy so
  `isActive()` becomes false (vanilla Sodium fallback next frame), and restore main FBO binding before rethrowing-free return.
- Dirty flag guard: skip when `mc.level == null || camera == null || main.width <= 0 || main.height <= 0`.

### 8.2 Phase 0 — Frame setup (inside `renderFrame`, before Phase 1)

Inputs: `FrameCtx ctx` (`deltaTracker, camera, modelMatrix, projectionMatrix`), `cameraPos = camera.getPosition()`
(absolute doubles), `w = main.width, h = main.height`.

1. Build/refresh `FramePlan plan` (64 bytes) via `NativeBloodV2.planFrame(profile, w, h, dim, shadowStrength, 0)`;
   parse the 16 little-endian words per §10.2. `profile = BloodstreamV2State.profile()` (0..4);
   `dim = level.dimension() == Level.NETHER ? -1 : level.dimension() == Level.END ? 1 : 0`;
   `shadowStrength = activePack.frame[3].w` (from v1 frame eval). If `shaders.properties.shadow_enabled == false`,
   force `plan.shadowEnabled = 0`.
2. Compute `float[16] frame = active pack B`, `float[16] prevFrame = previous pack A`, `float[4] style`, `float[4] prevStyle`
   from two `bshader_eval_frame` calls (320 bytes each: 64 floats `uFrame[16]` then 16 floats `uStyle[4]`).
   `bloomThreshold = frame[14*4 + 1]` (frame[14].y), `bloomIntensity = frame[14*4 + 2]`.
3. Compute shadow matrices via `NativeBloodV2.evalShadowMats(lightDir.x, lightDir.y, lightDir.z, 0.0f, shadowDist, shadowRes, camX, camY, camZ)`
   -> 256 bytes = 4 column-major mat4 f32: `[shadowModelView, shadowProjection, shadowMatrix, shadowMatrixInverse]`.
   `lightDir` = direction **toward** the sun by day / moon by night (same vector as UBO `shadowLightDirWorld.xyz`),
   `sunPathRotation` default `0.0f` unless pack config overrides; `shadowDist/shadowRes` from `plan` (swap in
   safe defaults 1024 / 128.0 when 0). Use the returned matrices both for the UBO and for Phase 1 `ChunkRenderMatrices`.
4. Assemble the exact 1792-byte `std140` UBO per `BLOODSTREAM_V2_UBO.md` §1 in a direct little-endian `ByteBuffer(1792)`:
   matrices 0..511 (gbufferModelView = `modelMatrix`, gbufferModelViewInverse = `modelMatrix.invert(new Matrix4f())`,
   gbufferProjection = `projectionMatrix`, gbufferProjectionInverse = inverse, shadowModelView/Projection/Matrix/Inverse as above);
   `cameraPos=(camX,camY,camZ,timeSec)`; `prevCameraPos`; `screenSize=(w,h,1/w,1/h)`; `clipPlanes=(near,far,w/(float)h,frameCounter++)`;
   `worldState=(worldTime01,rain,wetness,dim)`; `shadowParams=(plan.shadowRes,plan.shadowDist,plan.shadowPcfTaps,plan.shadowEnabled)`;
   `shadowParams2=(plan.shadowDistortion,plan.normalBias,plan.godraySteps,plan.ssaoTaps)`;
   `ctrl=(packIdx,prevPackIdx,profile,1.0f)` (bloodMode=1); `split=(-1,splitPack,plan.ssrSteps,plan.wavingEnabled)`;
   `trans=(1.0f,mode,maxRadius,rimWidth)`; `transRim=(rimR,rimG,rimB,rimGlow)`; `fx=(chroma,celOverride,tiltOverride,tonemapOverride)`;
   `frame[16]`, `prevFrame[16]`, `style[4]`, `prevStyle[4]`; `extra[0..5]` per §1 (extra[4]=(eyeBlockLight,eyeSkyLight,plan.sssEnabled,plan.fxaaEnabled)).
   Upload: `glBindBuffer(GL_UNIFORM_BUFFER, uboId); glBufferData(GL_UNIFORM_BUFFER, 1792, uboByteBuffer, GL_DYNAMIC_DRAW); glBindBufferBase(GL_UNIFORM_BUFFER, 0, uboId);`.
5. Ensure FBOs/textures exist for `(w,h,main.getDepthTextureId())` and `plan.shadowRes`; recreate all v2 FBOs
   when `w/h`, `main.getDepthTextureId()` or `shadowRes` changed (delete old textures/FBOs first; guard `w>0 && h>0`).
   Exact FBO/attachment spec:

| FBO (name / id) | Attachments | Format / setup |
|---|---|---|
| `gbufferFbo` | `COLOR_ATTACHMENT0`=`colortex0Tex`, `1`=`colortex1Tex`, `2`=`colortex2Tex`, `DEPTH_ATTACHMENT`=`main.getDepthTextureId()` (shared depthtex0!) | all 3 RGB `GL_RGBA8`, `GL_LINEAR`, `GL_CLAMP_TO_EDGE`, `GL_TEXTURE_BASE_LEVEL=0`; `glDrawBuffers({COLOR_ATTACHMENT0,COLOR_ATTACHMENT1,COLOR_ATTACHMENT2})` |
| `shadowFbo` | `DEPTH_ATTACHMENT`=`shadowTex` only, **no color attachment** | `GL_DEPTH_COMPONENT24`, MIN/MAG `GL_LINEAR`, wrap `GL_CLAMP_TO_BORDER`, border color `(1,1,1,1)`, `GL_TEXTURE_COMPARE_MODE=GL_COMPARE_REF_TO_TEXTURE`, `GL_TEXTURE_COMPARE_FUNC=GL_LEQUAL`; `glDrawBuffer(GL_NONE); glReadBuffer(GL_NONE);` |
| `depthTex1Fbo` | `DEPTH_ATTACHMENT`=`depthTex1Tex` | unsized `GL_DEPTH_COMPONENT` (same as MC main depth; format `GL_DEPTH_COMPONENT`, type `GL_FLOAT`), `GL_NEAREST`, `GL_CLAMP_TO_EDGE`, compare mode `GL_NONE` |
| `hdrFbo` | `COLOR_ATTACHMENT0`=`hdrTex` (RGBA16F, LINEAR, CLAMP) + `DEPTH_ATTACHMENT`=`hdrDepthTex` (unsized `GL_DEPTH_COMPONENT`, NEAREST, CLAMP) | `glDrawBuffers({COLOR_ATTACHMENT0})`; depth attachment exists only for Phase 5 water depth test |
| `hdrCopyFbo` | `COLOR_ATTACHMENT0`=`hdrCopyTex` (RGBA16F, LINEAR, CLAMP) | no depth |
| `bloomQuarterFbo` | `COLOR_ATTACHMENT0`=`bloomQuarterTex` | `GL_R11F_G11F_B10F`, `(max(1,w/4), max(1,h/4))`, LINEAR, CLAMP |
| `bloomEighthFbo` | `COLOR_ATTACHMENT0`=`bloomEighthTex` | `GL_R11F_G11F_B10F`, `(max(1,w/8), max(1,h/8))`, LINEAR, CLAMP |

Also persistent: `fullscreenVao` (empty VAO, draw `glDrawArrays(GL_TRIANGLES, 0, 3)` with `fullscreen.vsh`),
`noiseTex` (`bloodstream:atlas/textures/blood_noise.png`, 256x256, `GL_REPEAT`, LINEAR/LINEAR_MIPMAP_LINEAR optional),
`todAtlasTex` (`blood_noise` path sibling `blood_tod_atlas.png`, 256x512, `GL_CLAMP_TO_EDGE`, LINEAR),
`gradeAtlasTex` (`blood_grade_atlas.png`, 256x512, `GL_CLAMP_TO_EDGE`, LINEAR), and fallback `blackTex` 1x1 RGBA8 (0,0,0,0)
for disabled bloom. Fullscreen programs (raw GL programs, linked with `fullscreen.vsh` + fsh): `deferred`, `composite`,
`bloom_down`, `bloom_up`, `final` (and `flash_final` optional). For every program call
`glUniformBlockBinding(prog, glGetUniformBlockIndex(prog, "BloodUbo"), 0)` and hard-assign sampler units once after link
(§9 table) via `glUseProgram(prog); glUniform1i(glGetUniformLocation(prog, "<sampler>"), unit);` (ignore -1).
Source for fullscreen programs: load classpath `/assets/bloodstream/shaders/<file>`; when `NativeBloodV2` is available,
run through `bshader_preprocess_glsl` + `bshader_patch_glsl` (is_vertex for vsh, is_sodium=0, drawbuffers="0") before
`glShaderSource`; fall back to raw text when native is unavailable. For MRT programs ensure MRT draw buffers bound at draw time.

### 8.3 Phase 1 — Shadow pass (skipped when `plan.shadowEnabled == 0`)

1. `GlStateManager._glBindFramebuffer(GL_FRAMEBUFFER, shadowFbo); glViewport(0, 0, shadowRes, shadowRes);`
2. `glEnable(GL_DEPTH_TEST); glDepthFunc(GL_LEQUAL); glDepthMask(true); glDisable(GL_BLEND); glDisable(GL_SCISSOR_TEST);`
   `glColorMask(false,false,false,false);` `glEnable(GL_CULL_FACE); glCullFace(GL_FRONT);` (front-face culling; shadowFbo has
   `GL_NONE` draw buffer so color output is discarded regardless of RenderType color-mask state shards).
3. `glClearDepth(1.0); glClear(GL_DEPTH_BUFFER_BIT);`
4. `BloodstreamV2State.enterPhase(Phase.SHADOW);` (`isShadowPass() == true`, forces `getVisibleFaces -> ALL` and
   `MixinShaderChunkRenderer` selects the cached `SHADOW` program).
5. Call `SodiumWorldRenderer.instance().drawChunkLayer(RenderType.solid(), new ChunkRenderMatrices(shadowProjection, shadowModelView), camX, camY, camZ)`
   with absolute camera doubles `camX/Y/Z` (so `u_RegionOffset`/world-relative positions match the main pass; the shadow
   shader uses its own `shadowMatrix * vec4(pos,1)` + `bsDistortShadow` + `clip.z *= 0.25`; water matId=1 is pushed off-clip).
   This one call renders both Sodium `SOLID` and `CUTOUT` passes (alpha cutout foliage/grass casts dappled shadows).
6. `BloodstreamV2State.leavePhase();` restore `glColorMask(true,true,true,true); glCullFace(GL_BACK); glDisable(GL_CULL_FACE);`

### 8.4 Phase 2 — G-buffer MRT bind + clear + opaque pass

1. `GlStateManager._glBindFramebuffer(GL_FRAMEBUFFER, gbufferFbo); glViewport(0, 0, w, h);`
   `glDrawBuffers({GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT1, GL_COLOR_ATTACHMENT2});`
2. `glDisable(GL_BLEND); glEnable(GL_DEPTH_TEST); glDepthFunc(GL_LEQUAL); glDepthMask(true); glDisable(GL_SCISSOR_TEST);`
   `glColorMask(true,true,true,true);` Do **not** clear depth here (main depth cleared to 1.0 by MC's `RenderSystem.clear(16640)`
   at `renderLevel` start; gbufferFbo shares it).
3. Clear MRT colors to the contract values:
   `glClearBufferfv(GL_COLOR, 0, {0,0,0,0}); glClearBufferfv(GL_COLOR, 1, {0.5,1.0,0.5,0}); glClearBufferfv(GL_COLOR, 2, {0,1,1,0});`
4. `BloodstreamV2State.enterPhase(Phase.GBUFFER);` call
   `SodiumWorldRenderer.instance().drawChunkLayer(RenderType.solid(), new ChunkRenderMatrices(projectionMatrix, modelMatrix), camX, camY, camZ)`
   (covers `SOLID` + `CUTOUT`; `sodium_gbuffer` writes colortex0 albedo, colortex1 normal+matId, colortex2 light/AO).
   `BloodstreamV2State.leavePhase();`
5. Optional `glFinish` not needed; depth now lives in `depthtex0 == main.getDepthTextureId()`.

### 8.5 Phase 3 — `depthtex0 -> depthtex1` blit (before translucent)

```java
glBindFramebuffer(GL_READ_FRAMEBUFFER, main.frameBufferId); // depthtex0
glBindFramebuffer(GL_DRAW_FRAMEBUFFER, depthTex1Fbo);
glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL_DEPTH_BUFFER_BIT, GL_NEAREST);
glBindFramebuffer(GL_FRAMEBUFFER, 0);
```
`depthTex1Tex` now holds the opaque-only depth used by `sodium_water.fsh` (`uDepth1`, unit 4) and `composite.fsh`.
It stays valid after Phase 4 because deferred writes only to `hdrFbo`.

### 8.6 Phase 4 — Deferred pass -> `hdrFbo`

1. `GlStateManager._glBindFramebuffer(GL_FRAMEBUFFER, hdrFbo); glViewport(0, 0, w, h); glDrawBuffers({GL_COLOR_ATTACHMENT0});`
2. `glDisable(GL_DEPTH_TEST); glDepthMask(false); glDisable(GL_BLEND); glDisable(GL_CULL_FACE); glDisable(GL_SCISSOR_TEST);`
3. Bind texture units: 0=`colortex0Tex`, 1=`colortex1Tex`, 2=`colortex2Tex`, 3=`main.getDepthTextureId()` (compare mode NONE),
   6=`shadowTex` (sampler2DShadow), 7=`noiseTex`, 8=`todAtlasTex`. (Unit 5 unused here.)
4. Bind `deferred` program, bind UBO base 0, draw `fullscreenVao` 3 vertices.
   Output: `hdrTex.rgb` = linear HDR, `hdrTex.a` = raw depth.

### 8.7 Phase 5 — `hdrFbo -> hdrCopyFbo` blit + water translucent pass

1. Copy lit opaque HDR scene: `READ_FRAMEBUFFER = hdrFbo`, `DRAW_FRAMEBUFFER = hdrCopyFbo`,
   `glBlitFramebuffer(..., GL_COLOR_BUFFER_BIT, GL_NEAREST)`, then bind `GL_FRAMEBUFFER = 0`.
2. Populate water depth attachment: `READ_FRAMEBUFFER = main.frameBufferId`, `DRAW_FRAMEBUFFER = hdrFbo`,
   `glBlitFramebuffer(..., GL_DEPTH_BUFFER_BIT, GL_NEAREST)` (both unsized `GL_DEPTH_COMPONENT`).
3. Bind `hdrFbo` as draw framebuffer; `glViewport(0,0,w,h); glDrawBuffers({GL_COLOR_ATTACHMENT0});`
   `glEnable(GL_DEPTH_TEST); glDepthFunc(GL_LEQUAL); glDepthMask(false); glEnable(GL_BLEND);`
   `glBlendEquation(GL_FUNC_ADD); glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE); glDisable(GL_CULL_FACE);`
   Note: `begin` in `MixinShaderChunkRenderer` calls `pass.startDrawing()`, which invokes `RenderType.translucent().setupRenderState()`
   and may reset blend/depth-mask via GlStateManager; re-apply the translucent blend state inside
   `MixinShaderChunkRenderer.begin` **after** `pass.startDrawing()` when `pass.isTranslucent() && BloodstreamV2State.isActive()`
   (`GlStateManager._enableBlend(); _blendFuncSeparate(SRC_ALPHA, ONE_MINUS_SRC_ALPHA, ONE, ONE); _depthMask(false);`).
4. `BloodstreamV2State.enterPhase(Phase.WATER);` call
   `SodiumWorldRenderer.instance().drawChunkLayer(RenderType.translucent(), new ChunkRenderMatrices(projectionMatrix, modelMatrix), camX, camY, camZ)`.
   The cached `WATER` program binds units 0 (block atlas), 1 (lightmap), 4 (`depthTex1Tex`), 5 (`hdrCopyTex`), 6 (`shadowTex`),
   7 (`noiseTex`) in `BloodChunkShaderInterface.setupState()`; `sodium_water.fsh` outputs HDR with alpha=1 for water/ice/glass/
   slime/portal (already composited over refracted `uHdrCopy`) and straight alpha for other translucent materials.
   `BloodstreamV2State.leavePhase();`
5. Result: `hdrTex` = lit opaque + water. `hdrCopyFbo` is now free to serve as the Phase 6 post-FX ping-pong target
   (zero feedback loop: composite reads `hdrTex`, writes `hdrCopyTex`).

### 8.8 Phase 6 — Composite + Bloom

1. **Composite**: bind `hdrCopyFbo` (output), viewport `w,h`, depth test off, blend off, cull off;
   bind `composite` program; units 0=`hdrTex` (`uHdr`), 3=`main.getDepthTextureId()` (`uDepth0`), 6=`shadowTex` (`uShadowTex`),
   7=`noiseTex` (`uNoise`); draw fullscreen triangle. Result = `hdrCopyTex` (linear HDR + fog/godrays/underwater/nether/end,
   `.a = rawDepth`).
2. **Bloom** (controlled by `plan.bloomLevels`, skip when 0):
   - `bloomLevels >= 1`: bind `bloomQuarterFbo`; use `bloom_down`; unit 0 = `hdrCopyTex` (`uHdr`);
     `glUniform4f(uBloomParamsLoc, 1.0f/w, 1.0f/h, bloomThreshold, 1.0f)`; draw fullscreen triangle.
   - `bloomLevels >= 2`: bind `bloomEighthFbo`; `bloom_down`; unit 0 = `bloomQuarterTex`;
     `uBloomParams = (4.0f/w, 4.0f/h, 0.0f, 0.0f)`; draw. Then bind `bloomQuarterFbo`; `bloom_up`; unit 4 = `bloomEighthTex`
     (`uBloom`); `uBloomParams = (8.0f/w, 8.0f/h, 0.0f, 0.0f)`; draw. Bloom result = `bloomQuarterTex`.
   - If bloom is skipped, bind `blackTex` (or a cleared bloomQuarterTex) to unit 4 in Phase 7.
   - `bloomThreshold` comes from active pack `frame[14].y`; `bloomIntensity` from `frame[14].z` (shader reads UBO `frame`).

### 8.9 Phase 7 — Final -> `mainFbo`

1. `GlStateManager._glBindFramebuffer(GL_FRAMEBUFFER, main.frameBufferId); glViewport(0,0,w,h);`
   `glDisable(GL_DEPTH_TEST); glDepthMask(false); glDisable(GL_BLEND); glDisable(GL_CULL_FACE); glDisable(GL_SCISSOR_TEST);`
   `glColorMask(true,true,true,true);`
2. Bind `final` program; units 0=`hdrCopyTex` (`uHdr`, composite result), 4=`bloomQuarterTex` (or `blackTex`) (`uBloom`),
   7=`noiseTex`, 9=`gradeAtlasTex` (`uGradeAtlas`, declared for parity); draw fullscreen triangle.
   **NEVER bind main depth texture (depthtex0) while drawing into mainFbo** — final reads raw depth from `uHdr.a`.
3. Restore vanilla-expected state before returning to `renderLevel`:
   `GlStateManager._activeTexture(GL13.GL_TEXTURE0); GlStateManager._viewport(0,0,w,h);`
   `GlStateManager._enableDepthTest(); GlStateManager._depthMask(true); GlStateManager._disableBlend(); GlStateManager._disableCull();`
   `GlStateManager._glBindFramebuffer(GL_FRAMEBUFFER, main.frameBufferId);` (leave main target bound so entities/particles/hand
   drawn later by `renderLevel` land on `mainFbo`).
4. Clear per-thread phase state, release thread-local FrameCtx on `renderLevel` RETURN.

`renderFrame` must use `GlStateManager` for all state MC also caches (framebuffer, viewport, color/depth mask, blend,
cull, scissor, active texture, texture bind) to avoid GlStateManager cache desync after our raw-GL passes. Raw LWJGL GL
calls are fine for FBO attachment/texture creation/blits/uniform block setup, but always wrap bound-state transitions with
`GlStateManager` equivalents listed above.

---

## 9. Fixed Sampler Units & Fullscreen Program Matrix (bind once at link time)

| Program | Source files | Samplers (uniform -> unit) | Extra uniforms / outputs |
|---|---|---|---|
| `deferred` | `fullscreen.vsh` + `deferred.fsh` | `uColortex0`=0, `uColortex1`=1, `uColortex2`=2, `uDepth0`=3, `uShadowTex`=6, `uNoise`=7, `uTodAtlas`=8 | out0 `fragColor` -> `hdrFbo` (rgb HDR, a=rawDepth) |
| `composite` | `fullscreen.vsh` + `composite.fsh` | `uHdr`=0, `uDepth0`=3, `uShadowTex`=6, `uNoise`=7 | out0 -> `hdrCopyFbo` (rgb HDR, a=rawDepth) |
| `bloom_down` | `fullscreen.vsh` + `bloom_down.fsh` | `uHdr`=0 | `uBloomParams` vec4 (texelX, texelY, threshold, isFirstPass) |
| `bloom_up` | `fullscreen.vsh` + `bloom_up.fsh` | `uBloom`=4 | `uBloomParams` vec4 (source texel sizes) |
| `final` | `fullscreen.vsh` + `final.fsh` | `uHdr`=0, `uBloom`=4, `uNoise`=7, `uGradeAtlas`=9 | out0 -> `mainFbo` (sRGB display) |
| `flash_final` (optional profile 0) | `fullscreen.vsh` + `flash_final.fsh` | `uColor`=0, `uDepth0`=3, `uNoise`=7 | reserved forward path; baseline profile 0 uses phases 2,3,4,5,6(composite only),7 with `plan.shadowEnabled=0`, `plan.bloomLevels=0` |
| `sodium_gbuffer` | `GlProgram.builder` + `ShaderLoader` | `u_BlockTex`=0, `u_LightTex`=1 | loc0 `gAlbedo`, loc1 `gNormalMat`, loc2 `gLight` |
| `sodium_shadow` | `GlProgram.builder` + `ShaderLoader` | `u_BlockTex`=0, `u_LightTex`=1 | depth only (no color attachment) |
| `sodium_water` | `GlProgram.builder` + `ShaderLoader` | `u_BlockTex`=0, `u_LightTex`=1, `uDepth1`=4, `uHdrCopy`=5, `uShadowTex`=6, `uNoise`=7 | loc0 `fragColor` -> `hdrFbo` |

All 9 programs declare the exact `layout(std140) uniform BloodUbo` block and must be linked/bound with
uniform block index 0 via `glUniformBlockBinding(prog, glGetUniformBlockIndex(prog,"BloodUbo"), 0)`
(Sodium programs: `prog.bindUniformBlock("BloodUbo", 0)`). Note `layout(... binding=0)` is NOT used in GLSL
because `binding` in layout requires GLSL 420; strict OpenGL 4.1 Core compatibility requires the Java binding call.

---

## 10. Mixin Plugin (item 7) — `BloodstreamMixinPlugin`

```java
package com.bloodstream.v2.mixin;

public final class BloodstreamMixinPlugin implements IMixinConfigPlugin {
    private static final String SODIUM_PROBE = "net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer";
    private static final String IRIS_PROBE   = "net.irisshaders.iris.Iris";
    private static final List<String> MIXINS = List.of(
        "MixinBlockRenderer", "MixinDefaultFluidRenderer", "MixinChunkMeshBufferBuilder",
        "MixinDefaultChunkRenderer", "MixinShaderChunkRenderer", "MixinLevelRenderer");
    private boolean enabled;

    @Override public void onLoad(String mixinPackage) {
        enabled = isPresent(SODIUM_PROBE) && !isPresent(IRIS_PROBE);
        if (enabled && Boolean.getBoolean("bloodstream.v2.disableMixins")) enabled = false;
        System.out.println("[Bloodstream v2] mixins " + (enabled ? "ENABLED (Sodium " + "0.6.13" + ")" : "DISABLED") );
    }
    private static boolean isPresent(String name) {
        try { Class.forName(name, false, BloodstreamMixinPlugin.class.getClassLoader()); return true; }
        catch (Throwable t) { return false; }
    }
    @Override public String getRefMapperConfig() { return null; }
    @Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) { return enabled; }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return enabled ? MIXINS : null; }
    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
    @Override public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
```

Exact interface verified against Sponge Mixin 0.8.7 (Fabric) / NeoForge 1.21.1 bundle:
`onLoad(String)`, `getRefMapperConfig()`, `shouldApplyMixin(String,String)`, `acceptTargets(Set,Set)`,
`getMixins()`, `preApply(String, ClassNode, String, IMixinInfo)`, `postApply(String, ClassNode, String, IMixinInfo)`.
- **Iris present** -> `enabled = false` -> `getMixins()` returns `null` and `shouldApplyMixin` returns `false`:
  zero class transformation, zero Sodium hook conflicts, zero crash; Iris benchmark runs 100% untouched.
- **Sodium absent** -> `enabled = false` (no NoClassDefFoundError from mixins targeting Sodium classes).
- Both classes are checked with `Class.forName(name, false, loader)` (no static init). Optional system property
  `-Dbloodstream.v2.disableMixins=true` force-disables for A/B testing.
- `MODID` strings in log must never mention model IDs; plugin logs only Sodium/Iris presence.

---

## 11. Exact `bshader_*` v2 C ABI (item 8)

These 6 symbols are exported from `libbloodstream.dylib` / `.so` / `.dll` (added by Wave 2B ABI wrappers, e.g.
`compiler/v2/abi.blood`, using `@export("bshader_*")` over the pure `bshader_v2` core functions). All pointer
arguments use the v1 slice convention: `[u8]` -> `(const uint8_t *ptr, size_t len)`; mutable `mut out: [u8]` ->
`(uint8_t *out_ptr, size_t out_len)`. All outputs are UTF-8 / little-endian f32 per the layouts below. Java
(`NativeBloodV2`) calls them through the existing LWJGL 3.3.3 LibFFI reflection slot-pointer bridge pattern
(same as `NativeBloodBridge`), or direct JNI if preferred; no extra native deps.

### 11.1 Exact C header block (must match `bloodstream.h` generation)

```c
/* Bloodstream v2 ABI (appended to bloodstream.h by Wave 2B) */
#ifdef __cplusplus
extern "C" {
#endif

/* 1. Block name -> 5-bit material id (0..31, BLOODSTREAM_V2_UBO.md §3).
      name is UTF-8, namespaced ("minecraft:oak_leaves") or bare ("oak_leaves").
      Thread-safe, pure; returns 0 on null/empty/unknown. */
extern uint32_t bshader_classify_block(const uint8_t *name_ptr, size_t name_len);

/* 2. Per-frame schedule -> 64-byte little-endian FramePlan (16 u32 words, §11.2).
      Writes 64 bytes and returns 64, or writes nothing and returns 0 if out_len < 64.
      is_vanilla != 0 returns the all-zero bypass plan. */
extern int64_t bshader_plan_frame(uint32_t profile, uint32_t width, uint32_t height, int32_t dim,
                                  float shadow_strength, uint32_t is_vanilla,
                                  uint8_t *out_ptr, size_t out_len);

/* 3. Shadow matrices: 4 column-major mat4 f32 (m0..m15 each) in order
      [shadowModelView, shadowProjection, shadowMatrix, shadowMatrixInverse].
      cam_x/cam_y/cam_z are absolute world doubles (f64 texel snapping).
      Writes 256 bytes and returns 256, or writes nothing and returns 0 if out_len < 256. */
extern int64_t bshader_eval_shadow_mats(float sun_x, float sun_y, float sun_z, float sun_path_rot_deg,
                                        float shadow_dist, float shadow_res,
                                        double cam_x, double cam_y, double cam_z,
                                        uint8_t *out_ptr, size_t out_len);

/* 4. GLSL preprocessor. src = UTF-8 GLSL; defines/files = BVPack blobs (§11.3).
      out = full preprocessed GLSL UTF-8 (with #version line first).
      Returns total source byte length; copies min(out_len, total). Returns 0 on invalid BVPack or null src. */
extern int64_t bshader_preprocess_glsl(const uint8_t *src_ptr, size_t src_len,
                                       const uint8_t *defines_ptr, size_t defines_len,
                                       const uint8_t *files_ptr, size_t files_len,
                                       uint8_t *out_ptr, size_t out_len);

/* 5. Legacy/GLSL -> OpenGL 4.1 Core (GLSL 330 core when is_sodium != 0) patcher.
      is_vertex/is_sodium: 0 or 1. drawbuffers = ASCII digit string ("0", "02", "").
      Returns total patched byte length; copies min(out_len, total). */
extern int64_t bshader_patch_glsl(const uint8_t *src_ptr, size_t src_len,
                                  uint32_t is_vertex, uint32_t is_sodium,
                                  const uint8_t *drawbuffers_ptr, size_t drawbuffers_len,
                                  uint8_t *out_ptr, size_t out_len);

/* 6. .properties parser.
      kind == 0: shaders.properties -> props_to_json UTF-8 (fields below)
      kind == 1: block.properties   -> {"blocks":[{"block":"...","id":N},...]} UTF-8
      Returns total JSON byte length; copies min(out_len, total). Returns 0 on unknown kind / null src. */
extern int64_t bshader_parse_props(uint32_t kind, const uint8_t *src_ptr, size_t src_len,
                                   uint8_t *out_ptr, size_t out_len);

#ifdef __cplusplus
}
#endif
```

### 11.2 `FramePlan` 64-byte layout (verified from `compiler/v2/scheduler.blood::write_plan_le`)

Java parses these words into camelCase fields (`shadowRes`, `shadowDist`, `shadowEnabled`, `shadowPcfTaps`, `bloomLevels`, `ssrSteps`, ...); binary field order/offsets are the snake_case table below.

Offsets are byte offsets; all words little-endian; floats are IEEE-754 f32 bit patterns:

| Byte offset | Word | Field | Type |
|---|---|---|---|
| 0 | 0 | `profile` | u32 |
| 4 | 1 | `shadow_res` | u32 |
| 8 | 2 | `shadow_dist` | f32 |
| 12 | 3 | `shadow_enabled` | u32 (0/1) |
| 16 | 4 | `shadow_entities` | u32 |
| 20 | 5 | `shadow_pcf_taps` | u32 |
| 24 | 6 | `shadow_distortion` | f32 |
| 28 | 7 | `normal_bias` | f32 |
| 32 | 8 | `gbuffer_scale_pct` | u32 |
| 36 | 9 | `bloom_levels` | u32 |
| 40 | 10 | `ssao_taps` | u32 |
| 44 | 11 | `godray_steps` | u32 |
| 48 | 12 | `ssr_steps` | u32 |
| 52 | 13 | `waving_enabled` | u32 (0/1) |
| 56 | 14 | `sss_enabled` | u32 (0/1) |
| 60 | 15 | `fxaa_enabled` | u32 (0/1) |

Baseline Wave 3B renders G-buffer/deferred at full `w x h` (ignore `gbuffer_scale_pct` scaling initially; if later
applied, allocate colortex0..2 at `round(w*pct/100)` and keep normalized UV math; UBO `screenSize` stays main w/h).

### 11.3 `BVPack` blob format for `defines` and `files` arguments

```
u32_le count
repeat count times:
    u32_le key_len
    u32_le value_len
    key_len bytes   (UTF-8; #define name for defines, include path key for files)
    value_len bytes (UTF-8; #define value for defines, file contents for files)
```
An empty blob (len 0 or 8-byte count=0) means zero defines / zero include files. `files` keys use the same
normalized paths that `preproc.blood` resolves for `#include` (leading `/` or relative path; max include depth 16).

### 11.4 Output JSON schemas for `bshader_parse_props`

- `kind == 0` (`parse_shaders_properties` + `props_to_json`): exact fields emitted by `props_to_json`:
  `shadow_enabled` (bool), `shadow_entities` (bool), `shadow_block_entities` (bool), `clouds_mode` (string),
  `separate_ao` (bool), `old_lighting` (bool), `old_hand_light` (bool), `texture_count` (u32),
  `profile_count` (u32), `buffer_scales` (`[[name, sx, sy], ...]`), `custom_textures` (`[[stage, name, path], ...]`).
- `kind == 1` (`parse_block_properties`): output object `{"blocks":[{"block":"minecraft:stone","id":1}, ...]}`
  (Wave 2B adds a small serializer over `Vec<BlockMapping>`; names already predicate-stripped, later id definitions
  replace earlier per `parse_block_properties` semantics).

### 11.5 Blood `@export` wrapper sketch (Wave 2B)

```blood
namespace bshader_v2

@export("bshader_classify_block")
pub fn c_classify_block(name: [u8]) -> u32 {
    classify_block_name(std.text.from_utf8_lossy(name))
}

@export("bshader_plan_frame")
pub fn c_plan_frame(profile: u32, width: u32, height: u32, dim: i32, shadow_strength: f32,
                    is_vanilla: u32, mut out: [u8]) -> i64 {
    let p: FramePlan = plan_frame(profile, width, height, dim, shadow_strength, is_vanilla != 0u32)
    write_plan_le(p, mut out).to_i64()
}

@export("bshader_eval_shadow_mats")
pub fn c_eval_shadow_mats(sun_x: f32, sun_y: f32, sun_z: f32, rot_deg: f32, dist: f32, res: f32,
                          cam_x: f64, cam_y: f64, cam_z: f64, mut out: [u8]) -> i64 {
    if out.len < 256u64 { return 0i64 }
    let (mv, proj, mat, inv) = build_shadow_matrices(v3(sun_x, sun_y, sun_z), rot_deg, dist, res, cam_x, cam_y, cam_z)
    m4_write_le(mv, mut out, 0u64)
    m4_write_le(proj, mut out, 64u64)
    m4_write_le(mat, mut out, 128u64)
    m4_write_le(inv, mut out, 192u64)
    256i64
}
// bshader_preprocess_glsl / bshader_patch_glsl / bshader_parse_props: decode BVPack chunks,
// call preprocess_glsl / patch_glsl_to_core / parse_shaders_properties+props_to_json or
// parse_block_properties+serializer, write UTF-8 into out, return total length (clipped copy).
```

Java caller note: for string-output calls allocate a scratch direct `ByteBuffer` (e.g. 512 KiB GLSL / 64 KiB JSON);
if `rc > capacity`, resize and call again. Pass `drawbuffers` UTF-8 bytes (default `"0"`); pass
`is_vertex=1` for `.vsh`, `is_sodium=1` only if producing GLSL 330 core for Sodium's loader, else `0` (GLSL 410 core).
`bshader_classify_block` returns `0..31`; Java masks `& 0x1F` defensively.

---

## 12. BloodstreamV2State / Supporting Class Contracts

```java
public final class BloodstreamV2State {
    public enum Phase { NONE, SHADOW, GBUFFER, WATER, FULLSCREEN }
    // ThreadLocal<Phase> PHASE; ThreadLocal<FrameCtx> FRAME (render thread)
    // static volatile boolean healthy, enabled;
    // static boolean isActive() -> enabled && healthy && NativeBloodV2.available(); // plus mod-internal can be false
    // static boolean isShadowPass() -> PHASE.get() == Phase.SHADOW
    // static BloodProgramKind currentKind(boolean translucentPass) ->
    //     PHASE == SHADOW ? SHADOW : (translucentPass ? WATER : GBUFFER)
    // static void enterPhase(Phase p); leavePhase();
    public record FrameCtx(DeltaTracker delta, Camera camera, Matrix4f modelMatrix, Matrix4f projectionMatrix) {}
}
```
- `BloodstreamV2State.isActive()` must return `false` when: mod toggle off (`bloodMode=0`), pipeline unhealthy/not
  initialized, no GL context / `NativeBloodV2` unavailable (or pure fallback plan/matrix implementation active), or
  Iris detected (plugin normally already excluded mixins). When `false`, all mixins fall back to exact vanilla/Sodium behavior.
- `BlockMaterialCache`: static `get(Block)`, `getCurrent()`, `setCurrent(int)`, `reset()`; `CURRENT` ThreadLocal
  default 0; cache `ConcurrentHashMap<Block,Integer>`; optional `override(String blockName, int id)` seeded from
  `block.properties`; Java fallback classifier only when native absent (water/lava handled by fluid mixin).
- `BloodstreamV2Pipeline`: singleton initialized on first active frame (or client tick), owns all FBOs/textures/UBO/VAO;
  `renderFrame(LevelRenderer self, FrameCtx ctx, double camX, double camY, double camZ, Matrix4f modelView, Matrix4f proj)`
  implements Phases 0–7; exposes `width()/height()`, `shadowTex()`, `hdrCopyTex()`, `depthTex1()`, `noiseTex()`,
  `todAtlasTex()`, `gradeAtlasTex()` for the shader interface; `close()/resize()` on resource/window reload.
- `NativeBloodV2`: same LibFFI reflection pattern as `NativeBloodBridge`; resolves `libbloodstream.dylib`/`.so`/`.dll`
  (classpath `/natives/` fallback like v1); caches function pointers for the 6 symbols; `classifyBlock(String)`,
  `planFrame(...)`, `evalShadowMats(...)`, `preprocessGlsl(...)`, `patchGlsl(...)`, `parseProps(...)`;
  never throws into render code (returns 0/null and marks unavailable).

## 13. Wave 3B Acceptance Checklist (0-mismatch gate)

1. Mixin config registers exactly the 6 mixins + plugin; plugin disables everything when Iris present or Sodium absent.
2. `@ModifyVariable` on `ChunkMeshBufferBuilder.push(Vertex[], int)` packs `(bits & 7) | ((matId & 31) << 3)`;
   `CompactChunkVertex.STRIDE == 20` unchanged; `a_LightAndData[2] >> 3 & 31` yields matId in gbuffer/shadow/water shaders.
3. `BlockRenderer.renderModel` sets `currentMatId` from `BlockMaterialCache.get(Block)` (`bshader_classify_block`);
   `DefaultFluidRenderer.render` sets 1 (water) / 7 (lava); both reset to 0 on return.
4. `DefaultChunkRenderer.getVisibleFaces` returns `ModelQuadFacing.ALL` (127) only during `Phase.SHADOW`.
5. `ShaderChunkRenderer` loads `sodium_{gbuffer,shadow,water}.{vsh,fsh}` via `ShaderLoader`/`GlProgram.builder` with
   attribute bindings 0..3, fragment outputs bound, `bindUniformBlock("BloodUbo", 0)`, and a custom
   `BloodChunkShaderInterface` (no `DefaultShaderInterface`); `delete` frees all 3 cached programs.
6. `MixinLevelRenderer` redirects all 7 `renderSectionLayer` callsites (ordinals 0..6), `renderSky` and `renderClouds`;
   ordinal 0 runs Phase 1 shadow (if enabled), Phase 2 gbuffer MRT + clear + solid/cutout draw, Phase 3 depth blit,
   Phase 4 deferred -> hdrFbo, Phase 5 hdrFbo->hdrCopyFbo copy + depth copy + translucent water draw, Phase 6 composite
   (hdrFbo -> hdrCopyFbo) + bloom chain, Phase 7 final -> mainFbo; binds/restores `GlStateManager` state and main FBO.
7. All 6 ABI symbols exist in `libbloodstream.dylib` with the §11 prototypes and binary layouts; Java calls match.
8. Build + `blood check` / unit tests exit 0; no files outside `compiler/v2`, `shaders-v2`, `tools`, `docs/specs`
   were modified in the build wave that uses this spec; no internal model names appear in any code/log/doc.
