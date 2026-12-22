# Wave 5 Rendering, Models, Animation, Particles & 3D Audio Specification

> **Status:** historical wave spec (superseded by `MARROW_ARCHITECTURE.md` and live code).
> **Original scope:** Wave 5 Architecture & Wave 6 Swarm Builder Spec
> **Scope:** Virtual `.clot` `PackResources`, baked `SECT_TEX_ATLAS` + `SECT_MODELS_PACK`, zero-BER static/CTM/facade chunk models, `HOOK_WORLD_RENDER_INSTANCED` (`#version 330 core` instanced 3D, skeletal rigs, beams/outlines), decoupled `bloodstream` PBR hints, GPU particle pool, `CmdRing` OpenAL 3D audio, and `Ui.item_slot` icon capture.
> **Targets:** Minecraft `1.7.10` (LWJGL3ify/SDL3 GL 3.3 Compat), `1.21.1` (GL 3.3/4.1 Core + optional Sodium `0.6.13`), `26.1.2` (`GlCommandEncoder` GL 3.3 Core), and macOS Apple Silicon (`GL 4.1 Core`).

---

## 1. Real `packages/engine/sys` & `packages/engine/gpu` Constraints & Required Extensions

Wave 6 builders MUST respect four hard invariants already present in `packages/engine/sys` (`gl_dispatch.c`) and `packages/engine/gpu` (`lib.blood`):

1. **Firewall Baseline (`msys_gl_save_state`):** Pushes up to `4` stack levels (`16` texture units + samplers, `8` indexed UBO ranges, VAO, `GL_ARRAY_BUFFER`, `GL_PIXEL_UNPACK_BUFFER`, program, draw/read FBOs, viewport, scissor, blend, depth, cull, color mask, `GL_FRAMEBUFFER_SRGB`, and Compat `GL_ALPHA_TEST`), then **disables** `GL_DEPTH_TEST`, `glDepthMask`, `GL_CULL_FACE`, `GL_BLEND`, `GL_SCISSOR_TEST`, and `GL_FRAMEBUFFER_SRGB`. Every 3D pass MUST explicitly enable depth/cull/blend after `msys_gl_save_state()`.
2. **Core VAO Ownership Hazard:** In OpenGL Core profiles, `GL_ELEMENT_ARRAY_BUFFER_BINDING` is stored inside the currently bound VAO. `packages/engine/sys` MUST bind a Marrow-owned VAO (or `0`) *before* binding `GL_ELEMENT_ARRAY_BUFFER` so Minecraft's active VAO is never mutated.
3. **macOS `GL 4.1 Core` Ceiling:** Every shader MUST compile as `#version 330 core`: **zero** `layout(binding = N)` qualifiers (`#version 420`), **zero** SSBOs/compute/indirect draws (`#version 430`), **zero** `glClipControl` (`#version 450`), and **zero** `glLineWidth(> 1.0f)` (`GL_INVALID_VALUE` in Core). Bind UBOs via `msys_gl_bind_ubo_block` (`BloodUbo` on slot `7` = `BLOOD_UBO_ALT_SLOT`; `BonePaletteUbo` on slot `6`, keeping MC `1.21.1`/`26.1.2` slots `0..5` untouched) and samplers once after link via `msys_gl_uniform1i`. Integer vertex attributes (`uvec4`) MUST use `glVertexAttribIPointer`.
4. **Minimal `SysC` Additions (`~55` LOC in `gl_dispatch.c`):** Load `glDrawElementsInstanced`, `glVertexAttribIPointer`, and `glGenerateMipmap`, and expose four `SysC` helpers:
   - `msys_gl_set_pass_state(depth_test: i32, depth_write: i32, cull_back: i32, blend_mode: i32)` (`blend_mode`: `0` off, `1` alpha, `2` additive, `3` premultiplied).
   - `msys_gl_create_mesh_vao(vbo: u32, ebo: u32, inst_vbo: u32) -> u32` and `msys_gl_draw_mesh_instanced(vao: u32, idx_count: i32, idx_byte_off: u64, inst_count: i32)`.
   - `msys_gl_upload_sub_tex2d(tex: u32, x: i32, y: i32, w: i32, h: i32, pixels: [u8])` (unpack-safe `glTexSubImage2D` for `.mcmeta` animations, `ItemIconAtlas` tiles, and fallback `16x16` lightmaps).

| MC Host | `main_fbo_id` | Depth Attachment | `HOOK_WORLD_RENDER_INSTANCED` Draw Target & Depth Strategy |
|---|---|---|---|
| **`1.7.10`** | `!= 0` | `GL_RENDERBUFFER` (`depth_is_rbo == 1`) | Bind `main_fbo_id` directly for hardware depth test/write before `ldc "hand"`. Blit `main_fbo_id -> gpu.depth_fbo` once before soft particles/beams sample `gpu.depth_tex`. |
| **`1.21.1` Vanilla / Tier A** | `!= 0` | `GL_TEXTURE_2D` (`depth_is_rbo == 0`) | Bind `main_fbo_id` before `HOOK_WORLD_POST`. For soft particles, blit depth to `gpu.depth_fbo` (never sample `main_depth_tex` while `main_fbo_id` is bound for writing). |
| **`1.21.1` + Sodium Tier B** | `!= 0` | `main_depth_tex` + `sodium_depthtex1` | Opaque/cutout meshes draw at tail of `HOOK_SODIUM_GBUFFER` into `sodium_gbuffer_fbo` (`colortex0..2` MRT) + optional `HOOK_SODIUM_SHADOW`; beams/particles draw after `HOOK_SODIUM_WATER`. |
| **`26.1.2` (`GlCommandEncoder`)** | `0` (`GlTexture`) | `GL_TEXTURE_2D` (`main_depth_tex`) | `gpu.ensure_targets` wraps `(main_color_tex, main_depth_tex)` in `gpu.wrap_fbo`; draw into `gpu.wrap_fbo` inside `msys_gl_save_state()` / `msys_gl_restore_state()`. |

---

## 2. Virtual `.clot` `PackResources` & Baked `SECT_TEX_ATLAS` + `SECT_MODELS_PACK`

Zero loose `.png`, `.json`, or `.ogg` files touch disk at runtime. `.clot`'s fixed 16-entry section directory (`0x040..0x13F`, `HEADER_AND_DIR_BYTES = 320`) activates slots `10` and `11` with **zero header-size or offset break**:

- **`SECT_ASSET_VFS` (`4`, existing) + `SECT_ASSET_INDEX` (`11`, new):** `marrow fuse` packs every mod's `assets/<ns>/{textures,models,blockstates,sounds,lang,font}/*` into `SECT_DATA_ARENA`. `SECT_ASSET_VFS` serves `O(log N)` point lookups via `marrow_query(QUERY_ASSET_BYTES, xxh64("ns:path", 0), out)`. `SECT_ASSET_INDEX` stores NUL-delimited `"ns:path"` UTF-8 keys sorted lexicographically, exposed once at boot via `QUERY_ASSET_LIST = 7u64` (`0` new C ABI functions).
- **Single Virtual `PackResources` in `host`:**
  - **`1.7.10`:** Synthesizes one `IResourcePack` appended to `Minecraft.defaultResourcePacks`; `resourceExists` probes `marrow_query(..., NULL, 0) > 0`, `getInputStream` wraps `rt.queryBytes(QUERY_ASSET_BYTES, hash)` in `ByteArrayInputStream`, and `getResourceDomains` returns the cached namespace set.
  - **`1.21.1` & `26.1.2`:** Synthesizes one `alwaysActive` `PackResources` via `java.lang.classfile.ClassFile` injected into `PackRepository` (`PackType.CLIENT_RESOURCES`, dynamic `pack_format` `34` / `55+`). `listResources(type, ns, prefix, out)` binary-searches the in-memory `SECT_ASSET_INDEX` array in `< 5 us` with **zero filesystem `stat`/`ZipFile` scans**.
- **`SECT_TEX_ATLAS` (`7`) & `.mcmeta` Strip Ticker:** `marrow fuse` decodes all mod PNGs once via `image.decode_png_rgba8` and shelf-packs static sprites + frame-0 of animated sprites into a single `2048x2048` (or `4096x4096`) RGBA8 sheet in `SECT_DATA_ARENA` with 1px extruded bleed borders and `4` pre-filtered mip levels, uploaded in one `msys_gl_upload_tex2d` call at boot (`< 1.5 ms`). Animated `.png.mcmeta` strips emit `16 B` `AnimStripRec` entries (`atlas_xy: [u16; 2]`, `wh: [u16; 2]`, `frame_count: u16`, `frametime_ticks: u16`, `arena_strip_off: u32`, `flags: u32`). On `HOOK_CLIENT_TICK` (or per-frame when `INTERPOLATE` is set), `packages/engine/gpu` updates dirty rectangles via `msys_gl_upload_sub_tex2d`, while vanilla's terrain atlas animates identically from the `.mcmeta` bytes served by `PackResources`.
- **`SECT_MODELS_PACK` (`10`, new) -> Minecraft Chunk Builder Bridge:** Stores pre-flattened static block quad templates (`BakedQuad24`, `24 B`), 47-tile CTM descriptors, triangulated 3D `.obj`/JSON meshes (`MeshVertex`, `32 B` + `u16` indices), and `.bmesh` skeletal rigs + keyframe tracks. When vanilla (`BakedModel.getQuads` on `1.21.1`/`26.1.2`, `ISimpleBlockRenderingHandler` on `1.7.10`) or Sodium `0.6.13` (`BlockRenderer`) meshes a chunk section, `host` reads `BakedQuad24` templates via `QUERY_MODEL_QUADS = 8u64` and remaps normalized `[0..65535]` quad UVs into the stitched `TextureAtlasSprite` bounds (`u0..u1, v0..v1`) once per model reload.

---

## 3. Dynamic Block Models, Connected Textures (CTM) & Facades (`0` BER Cost)

Static and infrequently changing blocks NEVER run per-frame `BlockEntityRenderer` callbacks; they bake directly into Minecraft/Sodium's chunk section VBOs (`0.00 ms/frame` steady-state CPU):

1. **State-Driven Machine Quads (Mekanism `lit`/`facing`/ports, Ender IO machines):** `marrow fuse` flattens JSON parent chains and face rotations into `SECT_MODELS_PACK` keyed by `(block_id, variant_u16)`. When server simulation or `HOOK_NET_S2C` flips machine state, Blood calls `Sim.mark_chunk_dirty(dim, x, y, z)`, enqueuing `CMD_DIRTY_CHUNK = 8u16` (`16 B` payload: `dim: i32, x: i32, y: i32, z: i32`) + `OUT_DIRTY_CHUNKS`. `host` routes this to `markBlockForUpdate` (`1.7.10`) or `LevelRenderer.setSectionDirtyWithNeighbors` (`1.21.1`/`26.1.2`).
2. **47-Tile CTM Solver (Ender IO Clear Glass / Fused Quartz, Mekanism Structural Glass / Casings):** Eliminates `700+` generated blockstate JSONs per block. During chunk meshing, for each visible face `f in 0..6`, `mesh.ctm_tile_index` samples the 8 coplanar neighbors `(N, NE, E, SE, S, SW, W, NW)` matching `connect_group_id`, clears corner bits unless both adjacent cardinals connect (`ne &= n & e`), and indexes a static `256 B` `CTM_LUT_256: [u8; 256]` -> tile `0..46` UV rect in `SECT_MODELS_PACK` (`@budget(max_heap_allocs: 0)`).
3. **Zero-`BlockEntity` Conduit Facades (`facade_skin_id: u16`):** When a conduit bundle carries a painted facade (`facade_skin_id != 0`) and the local player is **not** holding a wrench in `Facade X-Ray` mode, chunk meshing emits the mimicked block's baked quads directly into its native render layer (Solid, Cutout, or Translucent with exact vanilla AO) and culls the bundle from `HOOK_WORLD_RENDER_INSTANCED`. Switching the Yeta Wrench to `Facade X-Ray` marks chunk sections within a `16`-block radius dirty (or renders translucent ghost facade overlays) while unmasking the instanced conduits underneath.

---

## 4. Instanced 3D Mesh, Skeletal, Beam & Outline Pipeline (`HOOK_WORLD_RENDER_INSTANCED`)

`pub const HOOK_WORLD_RENDER_INSTANCED: u64 = 1u64 << 27u64` occupies slot `27` of `pack.HOOK_TABLE_COUNT = 64` in `.clot` `SECT_HOOK_TABLES` (canonical per `WAVE5_MASTER_ABI.md` Section 2.1 and `packages/core/manifest/caps.blood`; replaces obsolete pre-master-ABI draft `1u64 << 19u64` / `index 19` of `20`, as bit `19` is now `HOOK_REGISTER_CONTENT`).

### 4.1 Exact `32 B` `MeshVertex` (Divisor `0`) & `64 B` Cache-Line `MeshInstance` (Divisor `1`)

World positions subtract `HostFrame.cam_pos` in `f64` on CPU (`rel = world_pos - cam_pos`) before narrowing to `f32`, eliminating `f32` jitter at `> 100,000` blocks and matching `BloodUbo.gbufferModelView` (rotation-only camera-relative view matrix).

```blood
namespace mesh

/// 32-byte static or skeletal mesh vertex (`loc 0..4`, divisor 0).
@repr(C) @derive(Copy, Eq)
pub struct MeshVertex {
    /// Model-space position in block units (`loc 0`: `vec3`, `12 B`, offset `0`).
    pub pos: [f32; 3]
    /// Octahedral normal `(nx, ny)` + tangent `(tx, ty)` (`loc 1`: norm `i16x4`, `8 B`, offset `12`).
    pub oct_norm_tan: [i16; 4]
    /// Normalized `[0..65535]` local UV (`loc 2`: norm `u16x2`, `4 B`, offset `20`).
    pub uv: [u16; 2]
    /// Four bone palette indices (`loc 3`: `IPointer` `u8x4`, `4 B`, offset `24`; `0` for rigid).
    pub joints: [u8; 4]
    /// Four normalized bone weights summing to `255` (`loc 4`: norm `u8x4`, `4 B`, offset `28`).
    pub weights: [u8; 4]
}

/// Exact 64-byte (1 cache line) per-instance record (`loc 5..11`, divisor 1).
@repr(C) @derive(Copy)
pub struct MeshInstance {
    /// Camera-relative `(x, y, z)` in `f32` + `scale_x` (`loc 5`: `vec4`, `16 B`, offset `0`).
    pub rel_pos_sx: [f32; 4]
    /// Unit orientation quaternion `(qx, qy, qz, qw)` (`loc 6`: `vec4`, `16 B`, offset `16`).
    pub quat: [f32; 4]
    /// Non-uniform `(scale_y, scale_z)` (`loc 7`: `vec2`, `8 B`, offset `32`).
    pub scale_yz: [f32; 2]
    /// Atlas UV sub-rect `(u0, v0, u1, v1)` (`loc 8`: norm `u16x4`, `8 B`, offset `40`).
    pub uv_rect: [u16; 4]
    /// Packed LE `u8[4]` RGBA tint (`loc 9`: norm `u8x4`, `4 B`, offset `48`).
    pub rgba_le: u32
    /// `(block_light, sky_light, emissive, ao_or_rough)` (`loc 10`: norm `u8x4`, `4 B`, offset `52`).
    pub light_mat: [u8; 4]
    /// `(bone_base, mat_hint_id, flags, pad)` (`loc 11`: `IPointer` `u16x4`, `8 B`, offset `56`).
    pub meta: [u16; 4]
}
```

### 4.2 `#version 330 core` Instanced + Skeletal + Lightmap Shader (macOS `4.1` Safe)

Samplers bind once at link time: `uAtlas = 0` (`SECT_TEX_ATLAS`), `uMatLut = 1` (`MaterialHint` LUT), `uLightmap = 2` (host `16x16` `HF_LIGHTMAP_TEX_ID` at `HostFrame` `0x0A8`, or `packages/engine/gpu`'s synthesized `16x16` fallback when `0`). UBOs bind via `glUniformBlockBinding`: `BloodUbo` -> slot `7`, `BonePaletteUbo` -> slot `6` (`256` affine `mat3x4` bones = `768 x vec4` = `12,288 B <= 16,384 B` guaranteed GL 3.3 Core UBO minimum).

```glsl
#version 330 core
layout(location = 0)  in vec3  aPos;
layout(location = 1)  in vec4  aOctNormTan;
layout(location = 2)  in vec2  aUv;
layout(location = 3)  in uvec4 aJoints;
layout(location = 4)  in vec4  aWeights;
layout(location = 5)  in vec4  aRelPosSx;
layout(location = 6)  in vec4  aQuat;
layout(location = 7)  in vec2  aScaleYz;
layout(location = 8)  in vec4  aUvRect;
layout(location = 9)  in vec4  aColor;
layout(location = 10) in vec4  aLightMat;
layout(location = 11) in uvec4 aMeta;

layout(std140) uniform BloodUbo {
    mat4 gbufferModelView; mat4 gbufferModelViewInverse;
    mat4 gbufferProjection; mat4 gbufferProjectionInverse;
    mat4 shadowMatrices[4];
    vec4 cameraPos; vec4 prevCameraPos; vec4 screenSize; vec4 clipPlanes;
    vec4 sunDirWorld; vec4 shadowLightDirWorld; vec4 sunScreen;
    vec4 worldState; vec4 playerState; vec4 shadowParams; vec4 shadowParams2;
    vec4 ctrl; vec4 split; vec4 trans; vec4 transRim; vec4 fx;
    vec4 frame[16]; vec4 prevFrame[16]; vec4 style[4]; vec4 prevStyle[4]; vec4 extra[24];
};
layout(std140) uniform BonePaletteUbo { vec4 uBones[768]; };

out vec2 vUv; out vec3 vWorldNorm; out vec4 vColor; out vec4 vLightMat; flat out uint vMatHint;

vec3 octDecode(vec2 e) {
    vec3 v = vec3(e.xy, 1.0 - abs(e.x) - abs(e.y));
    if (v.z < 0.0) v.xy = (1.0 - abs(v.yx)) * vec2(v.x >= 0.0 ? 1.0 : -1.0, v.y >= 0.0 ? 1.0 : -1.0);
    return normalize(v);
}
vec3 qrot(vec4 q, vec3 v) { return v + 2.0 * cross(q.xyz, cross(q.xyz, v) + q.w * v); }
void skinBone(uint idx, vec4 wPos, vec3 nrm, float w, inout vec3 accP, inout vec3 accN) {
    uint r = idx * 3u;
    accP += w * vec3(dot(uBones[r], wPos), dot(uBones[r + 1u], wPos), dot(uBones[r + 2u], wPos));
    accN += w * vec3(dot(uBones[r].xyz, nrm), dot(uBones[r + 1u].xyz, nrm), dot(uBones[r + 2u].xyz, nrm));
}
void main() {
    vec3 localP = aPos;
    vec3 localN = octDecode(aOctNormTan.xy);
    if ((aMeta.z & 1u) != 0u) {
        vec3 sp = vec3(0.0), sn = vec3(0.0);
        uint base = aMeta.x;
        vec4 hp = vec4(localP, 1.0);
        if (aWeights.x > 0.0) skinBone(base + aJoints.x, hp, localN, aWeights.x, sp, sn);
        if (aWeights.y > 0.0) skinBone(base + aJoints.y, hp, localN, aWeights.y, sp, sn);
        if (aWeights.z > 0.0) skinBone(base + aJoints.z, hp, localN, aWeights.z, sp, sn);
        if (aWeights.w > 0.0) skinBone(base + aJoints.w, hp, localN, aWeights.w, sp, sn);
        localP = sp; localN = normalize(sn);
    }
    vec3 scale = vec3(aRelPosSx.w, aScaleYz);
    vec3 scaledP = localP * scale;
    vec3 worldRel;
    if ((aMeta.z & 6u) != 0u) {
        vec3 camRight = gbufferModelViewInverse[0].xyz;
        vec3 camUp = ((aMeta.z & 4u) != 0u) ? vec3(0.0, 1.0, 0.0) : gbufferModelViewInverse[1].xyz;
        worldRel = aRelPosSx.xyz + camRight * scaledP.x + camUp * scaledP.y;
        vWorldNorm = normalize(-gbufferModelViewInverse[2].xyz);
    } else {
        worldRel = aRelPosSx.xyz + qrot(aQuat, scaledP);
        vWorldNorm = normalize(qrot(aQuat, localN / max(scale, vec3(1e-4))));
    }
    vUv = mix(aUvRect.xy, aUvRect.zw, aUv);
    vColor = aColor; vLightMat = aLightMat; vMatHint = aMeta.y;
    gl_Position = gbufferProjection * (gbufferModelView * vec4(worldRel, 1.0));
}
```

In the fragment stage:
- **Standard / Tier A Forward (`FSH_MESH_FORWARD`):** Samples `albedo = texture(uAtlas, vUv) * vColor` (`discard` if `albedo.a < 0.1` on cutout flag), computes `vec2 lmUv = clamp(vLightMat.xy, vec2(0.5/16.0), vec2(15.5/16.0))`, samples `vec3 irr = max(texture(uLightmap, lmUv).rgb, vec3(vLightMat.z))`, applies subtle directional Minecraft face shade (`0.6 / 0.8 / 1.0` from `vWorldNorm`), and outputs `vec4(albedo.rgb * irr * mix(1.0, vLightMat.w, 0.5), albedo.a)`.
- **Tier B Sodium G-Buffer (`FSH_MESH_SODIUM_MRT`):** Writes unlit `albedo` to `colortex0`, `vec4(vWorldNorm * 0.5 + 0.5, float(mat5) / 31.0)` to `colortex1`, and `vec4(vLightMat.xy, vLightMat.w, 1.0)` to `colortex2` so `bloodstream`'s deferred pass shades conduits, turbines, and skeletal rigs identically to Sodium terrain.

### 4.3 Skeletal Animation, 3D Beams & Core-Safe Wireframe Outlines

- **Skeletal Pose Solver (`packages/engine/mesh`):** GeckoLib `.geo.json` + `.animation.json` convert at `marrow fuse` into `.bmesh` blobs (`<= 64` bones/rig, topological `parent_idx < i`). `mesh.eval_pose` evaluates TRS keyframes + shortest-arc `slerp` in one linear pass (`@budget(max_heap_allocs: 0)`), writing `3 x vec4` affine rows per bone into a staging slice streamed to `BonePaletteUbo` (`glBindBufferRange` aligned to `256 B`). Powers Mekanism **Robit**, **Wind/Industrial Turbines**, **Jetpack/MekaSuit**, and Tinkers' animated tools/pours.
- **3D Beams, Trails & Wireframes (`BeamSegment`, `48 B`, 4-vertex `GL_TRIANGLE_STRIP`):** Because Core GL forbids wide `GL_LINES`, `Gpu.draw_beams` expands camera-facing screen-aligned quads in `VSH_BEAM` from `(rel_start: [f32; 3], width: f32, rel_end: [f32; 3], glow_or_dash: f32, rgba_start: u32, rgba_end: u32, uv_flags: [u16; 4])`.
  - `BEAM_WORLD_WIDTH` (`flag 0`): world-unit thickness + additive HDR core falloff for Mekanism Lasers, Tractor Beams, Fusion plasma, and Travel Anchor rays.
  - `BEAM_PIXEL_WIDTH` (`flag 1`): exact `1.5 px` analytical-SDF anti-aliased lines in screen space for Ender IO sub-conduit hitboxes, Yeta Wrench selection cages, Digital Miner bounds, and chunk borders (with optional `BEAM_XRAY_DASH` depth-fail stipple when occluded).

### 4.4 Public `namespace marrow` SDK Extensions (`packages/sdk`, Tier 1)

```blood
// Additions to existing orthogonal services in `packages/sdk/lib.blood` (`caps: []`):
//
// `Gpu` service additions (meshes, billboards, skeletal poses, beams/outlines, particles, PBR):
/// Registers a baked `.clot` or runtime mesh blob by `asset_hash` and returns a dense `u32` mesh handle.
fn mesh_register(asset_hash: u64) -> u32
/// Uploads affine `mat3x4` (`12 x f32`) bone matrices into `BonePaletteUbo` and returns `bone_base`.
fn upload_bones(bones_3x4: [f32]) -> u16
/// Queues `instances` (`64 B` `MeshInstance` records; `meta[2]` bits `1..2` = spherical/Y-locked billboard).
fn mesh_draw_instanced(mesh_id: u32, instances: [u8], count: u32)
/// Queues `48 B` `BeamSegment` records for world-width lasers, trails, and `1.5 px` AA wireframe boxes.
fn draw_beams(segments: [u8], count: u32, additive: bool)
/// Spawns `count` GPU particles from compact `48 B` `ParticleBurst` descriptor `burst` (`0` Java objects).
fn spawn_particles(burst: [u8], count: u32)
/// Registers a `16 B` `MaterialHint` for `target_hash` and returns its `u16` `mat_hint_id`.
fn register_material(target_hash: u64, hint_16b: [u8]) -> u16

// `Sim` service addition (zero-BER static chunk re-bake):
/// Marks the chunk section containing `(x, y, z)` in `dim` dirty for async static VBO rebuild.
fn mark_chunk_dirty(dim: i32, x: i32, y: i32, z: i32)

// `Host` service additions (3D OpenAL one-shot & looping audio from `.clot` `.ogg`):
/// Plays or modulates (`voice_id != 0`) a 3D or 2D sound (`flags`: `SOUND_LOOP`, `SOUND_UPDATE`, `SOUND_UI_2D`).
fn play_sound(sound_hash: u64, voice_id: u64, pos: Vec3d, vol: f32, pitch: f32, flags: u16)
/// Stops an active looping or tracked OpenAL voice identified by `voice_id`.
fn stop_sound(voice_id: u64)

// `Ui` service addition (single-draw-call `ItemIconAtlas` slot + semantic `/tree` `ItemSlot` node):
/// Draws a recessed `oc-2` item slot with a cached `32x32` isometric 3D icon, count, and bar; returns `true` on click.
fn item_slot(id: str, item_id: str, count: u32, bar01: f32, r: Rect) -> bool
```

---

## 5. Inter-Mod Shader & PBR / Emissive Contract (Zero Hard Coupling)

Tier 4 content mods NEVER depend on `bloodstream` (`Tier(dep) < Tier(pkg)`). Instead, mods register `16 B` `MaterialHint` records (`Gpu.register_material` or static `materials:` in `marrow.blood` baked into `SECT_BIN_TABLES`) mapped by `xxh64("ns:sprite_or_block", 0)` to a dense `u16` `mat_hint_id` (`0..4095`) and uploaded into a `256x16` `GL_RGBA8` texture `uMatLut` (`16 KiB`):

| Offset | Field | Encoding & Role |
|---|---|---|
| `0..4` | `emissive_rgba: [u8; 4]` | Linear emissive tint RGB + `Q3.5` HDR intensity (`0.0..7.97x`). |
| `4..8` | `pbr_params: [u8; 4]` | `[roughness, metallic, porosity_or_sss, flags_mat5]` (`flags_mat5 & 31` = fallback 5-bit `Bloodstream` `matId` from `BLOODSTREAM_V2_UBO.md` §3; bit 5 = `REFRACT`, bit 6 = `WAVING`, bit 7 = `FULLBRIGHT`). |
| `8..12` | `normal_uv_delta: [i16; 2]` | Signed texel offset in `SECT_TEX_ATLAS` to optional `_n` tangent normal sprite (`(0, 0)` = geometric normal). |
| `12..16` | `light_color_f0: [u8; 4]` | Colored block-light RGB tint + dielectric `F0` override (`0x00` = default `0.04`). |

- **`bloodstream` absent / disabled:** `FSH_MESH_FORWARD` still reads `emissive` so Mekanism Universal Cables, Fission coolant, and Vibrant Conduits glow cleanly in caves; GGX/normal/bloom hints cost `0` cycles.
- **`bloodstream` Tier A active (`1.7.10` / `1.21.1` / `26.1.2`):** `FSH_COMPOSITE` boosts pixels carrying emissive/HDR hints before the 6-level Karis Kawase bloom pyramid, giving glowing cables, lasers, and molten metals crisp HDR bloom on every MC version.
- **`bloodstream` Tier B active (`1.21.1` + Sodium `0.6.13`):** Terrain & instanced G-buffer passes unpack `uMatLut[mat_hint_id]` + `_n` normal sprites into `colortex1..2`, driving full GGX metallic specular, rain wetness, SSR, and colored emissive bounce.

---

## 6. Batched GPU Particles & `CmdRing` 3D Positional Audio

### 6.1 `131,072`-Slot SoA GPU Particle Pool (`~0.1 ms`, `0` Java `Particle` Objects)

`packages/engine/gpu` maintains a pre-allocated `131,072`-particle SoA ring (`pos_world: [f64/f32]`, `vel: [f32; 3]`, `age_inv_life: [f32; 2]`, `style_seed: u32`) stepped via `@budget(max_heap_allocs: 0)` branchless loops (`vel.y -= gravity * dt; vel *= drag; pos += vel * dt`) and compacted into a `32 B` `ParticleInstance` streaming VBO:
- `0..16` (`loc 0` `vec4`): `(cam_rel_x, cam_rel_y, cam_rel_z, packed_size_rot_f32)`
- `16..24` (`loc 1` norm `u16x4`): `(u0, v0, u1, v1)` flipbook frame in `SECT_TEX_ATLAS`
- `24..28` (`loc 2` norm `u8x4` LE): `rgba` color-over-life
- `28..32` (`loc 3` norm `u8x4`): `(block_light, sky_light, emissive, softness)`

Rendered in **2 instanced `GL_TRIANGLE_STRIP` draw calls** (Pass 1 premultiplied alpha for steam/smoke/drips; Pass 2 additive for radiation/sparks/flame/ender) with `GL_DEPTH_TEST` (`GL_LEQUAL`), `glDepthMask(GL_FALSE)`, and soft depth intersection fade `clamp((sceneZ - partZ) * invSoftness, 0.0, 1.0)` against `sample_depth`.

### 6.2 3D Positional & Looping Audio (`CMD_SOUND = 3` -> OpenAL + `.clot` `.ogg`)

Reuses existing `wire.CMD_SOUND` (`opcode = 3`) in `CmdRing` with an exact `32 B` `@repr(C)` payload:
- `CmdHeader.flags`: `0x0000` one-shot, `0x0001` `SOUND_LOOP`, `0x0002` `SOUND_UPDATE` (live RPM pitch/gain modulation), `0x0004` `SOUND_STOP`, `0x0008` `SOUND_UI_2D`, `0x00F0` category nibble (`Blocks`/`Ambient`/`Players`/`Master`).
- Payload (`32 B`): `0..8` `sound_hash: u64` (`xxh64("ns:event_or_ogg", 0)`), `8..16` `voice_id: u64` (`(slot << 48) | node_id`, `0` for one-shots), `16..28` `pos: [f32; 3]`, `28..30` `vol_q8: u16` (`256 == 1.0`), `30..32` `pitch_q8: u16` (`256 == 1.0`).
- `Host.play_sound` / `Host.stop_sound` pre-culls starts beyond `(16.0 * max(1.0, vol))^2` from `HostFrame.cam_pos` so distant megabase machines push `0` bytes. `host` maintains a 64-voice bounded OpenAL loop table (`AbstractTickableSoundInstance` on `1.21.1`/`26.1.2`; `ITickableSound` on `1.7.10`), streaming `.ogg` bytes from the virtual `.clot` `PackResources` and auto-stopping voices on chunk unload, mod reload, or world exit.

---

## 7. `Ui.item_slot` Isometric 3D Icon Capture (`packages/engine/ui` + `packages/engine/gpu`)

### 7.1 Design Trade-Off Gate (`anomaly-design` Step 3)

| Option | Single Draw Call | Modded + Vanilla | Resource-Pack Aware | Zero GL State Leak | Verdict |
|---|:---:|:---:|:---:|:---:|:---:|
| A. Per-slot live Java `renderGuiItem` interleave | ❌ | ❌ | ✅ | ❌ | Rejected (`N` FFM/JNI breaks + state thrash) |
| B. Build-time `.clot` PNG thumbnails only | ✅ | ❌ (misses vanilla packs) | ❌ | ✅ | Rejected (stale on vanilla resource packs) |
| **C. Lazy `1024x1024` `ItemIconAtlas` (`1,024` `32x32` tiles)** | ✅ | ✅ | ✅ | ✅ | **Selected** |

### 7.2 Execution & `oc-2` Visual Craft

- **Zero `UiInstance` Stride Change (`32 B` preserved):** Add `pub const FLAG_ICON: u8 = 4u8` (bit 2 of `UiInstance.flags`) and bind `ItemIconAtlas` (`1024x1024` `GL_RGBA8`, `4 MiB`) to unit `1` (`uItemAtlas`). `UI_FSH` branches on `(vFlags & 4u) != 0u` in 3 lines of GLSL, keeping slot background (`COLOR_SURF1` `#242424`, never `#000`, `RADIUS_1 = 4px`, `1px` `COLOR_BORDER`), `32x32` icon quad, right-aligned tabular count (`COLOR_TEXT` `#FAFAFA`, `1.2k` compact format `>= 1000`), and `2px` bottom durability/charge bar inside `packages/engine/ui`'s **single instanced draw call**.
- **Cache-Miss Rasterization (`0.00 ms` steady state after first seen):**
  1. **Marrow Modded Items/Blocks (100% Native Blood):** `packages/engine/gpu` binds `item_icon_fbo` (`ItemIconAtlas` + shared `32x32` depth RBO), scissors to `(tile_x * 32, tile_y * 32, 32, 32)`, clears to `(0,0,0,0)`, and draws the item's `SECT_MODELS_PACK` mesh (or extruded 2D sprite) with isometric `ortho * rotX(30 deg) * rotY(225 deg) * scale(0.625)` and standard GUI two-light rig.
  2. **Vanilla / Foreign Items (`1.7.10` / `1.21.1` / `26.1.2`):** Enqueues a one-time `CMD_CAPTURE_ITEM_ICON = 9u16` (`16 B`: `item_hash: u64`, `tile_idx: u32`, `meta: u32`); `host` renders the `ItemStack` once into a `32x32` scratch FBO via `GuiGraphics.renderItem` / `RenderItem` and blits it into `ItemIconAtlas`. Resource-pack reload (`F3+T`) bumps the atlas epoch in `O(1)`.
- **Agent Observability:** `Ui.item_slot(id, item_id, count, durability01, r)` emits `UiNode { role: .ItemSlot, label: item_id, value: count.to_f32(), checked: clicked, bounds: r }` into `QUERY_UI_TREE_JSON` so `tests/e2e` inspects and clicks inventory slots directly via `/tree`.

---

## 8. Wave 6 Parallel Builder Split, Acceptance Gates & Blood Wishlist

### 8.1 Disjoint Wave 6 Tracks (`Tier(dep) < Tier(pkg)`, Private `--db` per Builder)

| Track | Exclusive File Ownership | Deliverables |
|---|---|---|
| **W6-A (`mesh`, Tier 0)** | `packages/engine/mesh/**`, `workspace.blood` | JSON/OBJ/`.bmesh` parser & baker, `CTM_LUT_256` 47-tile solver, `@budget(max_heap_allocs: 0)` `eval_pose` skeletal solver, `MeshVertex`/`MeshInstance` codecs + property tests. |
| **W6-B (`wire` + `pack` + `cli`)** | `packages/core/wire/**`, `packages/core/pack/**`, `cli/**` | `HOOK_WORLD_RENDER_INSTANCED` (`1<<27` canonical per `WAVE5_MASTER_ABI.md` & `caps.blood`; obsolete draft `1<<19` is `HOOK_REGISTER_CONTENT`), `CMD_DIRTY_CHUNK` (`8`), `CMD_CAPTURE_ITEM_ICON` (`9`), `CMD_SOUND` `32 B` codec, `QUERY_ASSET_LIST` (`7`), `QUERY_MODEL_QUADS` (`8`), `HF_LIGHTMAP_TEX_ID` (`0x0A8`), `SECT_MODELS_PACK` (`10`), `SECT_ASSET_INDEX` (`11`), `MaterialHint` (`16 B`) + `marrow fuse` atlas/model bake. |
| **W6-C (`sys` + `gpu`, Tier 1/2)** | `packages/engine/sys/**`, `packages/engine/gpu/**` | `glDrawElementsInstanced` + `glVertexAttribIPointer` + `msys_gl_set_pass_state` + `msys_gl_create_mesh_vao` + `msys_gl_upload_sub_tex2d`, `#version 330 core` mesh/skeletal/beam/particle/icon passes, `BonePaletteUbo` (slot `6`), `131k` SoA particle pool, `.mcmeta` ticker, `ItemIconAtlas`. |
| **W6-D (`sdk` + `ui`, Tier 1/2)** | `packages/sdk/**`, `packages/engine/ui/**` | `Gpu.{mesh_register, upload_bones, mesh_draw_instanced, draw_beams, spawn_particles, register_material}`, `Sim.mark_chunk_dirty`, `Host.{play_sound, stop_sound}`, `Ui.item_slot` (`FLAG_ICON` + `UiRole.ItemSlot`), `SimHost` deterministic recording + `///` docs. |
| **W6-E (`host`, Tier 3 Java)** | `host/**` | Virtual `.clot` `PackResources` / `IResourcePack`, `HOOK_WORLD_RENDER_INSTANCED` + Sodium Tier B G-buffer dispatch, `HF_LIGHTMAP_TEX_ID`, `CMD_DIRTY_CHUNK`, 64-voice OpenAL loop table, `32x32` vanilla `CMD_CAPTURE_ITEM_ICON` blitter. |
| **W6-F (`bloodstream` + `e2e`)** | `mods/bloodstream/**`, `tests/e2e/**` | `uMatLut` + HDR emissive bloom (Tier A) & Sodium MRT PBR/normal consumption (Tier B), headless E2E golden snapshots (`/screenshot`, `/tree`) across `1.7.10`, `1.21.1` (Vanilla + Sodium), `26.1.2`, and macOS `arm64`. |

### 8.2 Acceptance Criteria

1. **Zero Disk Assets:** `pack.clot` serves `100%` of mod textures, models, `.mcmeta` animations, lang, and `.ogg` audio in memory (`0` extracted asset files under `--gameDir`).
2. **Throughput & Zero-Alloc Hot Paths:** `10,000` instanced conduits + `64`-bone animated rigs + `100,000` active particles render in `< 0.5 ms` GPU / `< 0.25 ms` CPU on RTX 5070 Ti (and `< 1.2 ms` on M4 Air `GL 4.1 Core`) with `@budget(max_heap_allocs: 0)` verified in `blood test`.
3. **Cross-Version Visual Parity & Decoupling:** Golden `/screenshot` keyframes pass (`5x` diff inspected) across `1.7.10`, `1.21.1` (Vanilla + Sodium `0.6.13`), and `26.1.2` in both daylight and `0`-sky-light caves, with `bloodstream` enabled **and** disabled (`0` GL errors, `0` VAO corruption).
4. **Audio & UI Tree Determinism:** Looping machine sounds modulate pitch and stop cleanly on unload/quarantine; `/tree` exposes `ItemSlot` bounds/counts matching crisp `32x32` isometric icons in `Ui.item_slot`.

### 8.3 Blood Language & Stdlib Wishlist (Append to `site/docs/ledgers/BLOOD_FEEDBACK.md` as Hit)

- **IEEE-754 `f16` pack/unpack intrinsics (`std.f32.to_f16_bits` / `from_f16_bits`):** Eliminates manual bit-twiddling when packing `MeshInstance` / `ParticleInstance` half-float attributes.
- **`@std140` & `@gl_vertex` compile-time layout check (extends `BLD-014`):** Statically verifies `@repr(C)` byte offsets and `16 B` `std140` array-stride rules against GLSL uniform blocks.
- **Portable `f32x4` SIMD lanes (extends `BLD-014`):** Vectorizes the `131,072`-particle SoA integrator and `mat3x4` skeletal palette skinning `4x` without C shims.
- **Compile-time `std.meta.embed_bytes` (extends `BLD-013`):** Embeds `#version 330 core` `.glsl` files directly with build-time `#version` / forbidden-qualifier lint checks.
