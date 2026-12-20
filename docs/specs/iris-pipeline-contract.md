# Iris 1.8.12 Shaderpack Pipeline Contract (macOS Apple M4, OpenGL 4.1 Core, Sodium 0.6.13)

Status: verified against the bytecode of `iris-neoforge-1.8.12+mc1.21.1.jar` (NeoForge / MC 1.21.1) and read-only inspection of the properties/headers of the installed reference packs.
Scope: the exact contract a generated shaderpack must satisfy so Iris 1.8.12 loads it with zero errors and zero warnings on macOS Apple Silicon (OpenGL 4.1 Core Profile, GLSL 4.10 max, no compute/SSBO/image-store).

---

## 0. TL;DR gold standard (use this unless a rule says otherwise)

1. Every `.vsh`/`.fsh` starts on line 1 with `#version 330 core` (never omit the profile word).
2. Use modern core GLSL only: `in`/`out`, `texture()`, explicit `layout(location = N) out vec4 ...`, explicit uniforms. Do **not** mix legacy built-ins (`gl_Vertex`, `gl_MultiTexCoord0`, `gl_FragColor`, `gl_FragData`, `texture2D`, `ftransform`) into `#version 330 core` files.
3. Terrain-class programs (`gbuffers_terrain*`, `gbuffers_water`, `shadow*`) use Iris' Sodium attribute names: `vaPosition`, `vaColor`, `vaUV0`, `vaUV1`, `vaUV2`, `vaNormal`, `at_tangent`, `mc_Entity`, `mc_midTexCoord` and `modelViewMatrix` / `projectionMatrix` / `normalMatrix` / `modelViewMatrixInverse` / `projectionMatrixInverse`.
4. Non-terrain gbuffer programs (entities, block entities, hand, sky, clouds, weather, textured, basic) use the same `va*` names plus the vanilla matrices; Iris' `VanillaCoreTransformer` maps them to `iris_Position`, `iris_Color`, `iris_UV0`, `iris_UV1`, `iris_UV2`, `iris_Normal`, `iris_ModelViewMat`, `iris_ProjMat`, etc.
5. Composite-class programs (`deferred*`, `composite*`, `final`) declare `in vec3 vaPosition; in vec2 vaUV0;` and write `gl_Position = projectionMatrix * modelViewMatrix * vec4(vaPosition, 1.0);` (Iris replaces those matrices with the fullscreen-quad transform). `projectionMatrix`/`modelViewMatrix` are **not** camera matrices here; use `gbufferProjectionInverse` / `gbufferModelViewInverse` / `gbufferProjection` for camera math.
6. Fragment output mapping: either explicit `layout(location = N) out vec4 ...` **and** a `/* DRAWBUFFERS:digits */` or `/* RENDERTARGETS:a,b,c */` comment, or name outputs `outColor`, `outColor1`, `outColor2`, ... (Iris adds `layout(location = N)` automatically). Default when no comment is present: single target `colortex0` (drawBuffers = `[0]`).
7. Only use `colortex0`..`colortex7` as render targets on macOS (Apple GL 4.1 caps draw buffers/color attachments at 8). Never reference `colortex8`..`colortex15` as outputs.
8. Custom PNG textures: `texture.<stage>.<samplerName> = textures/<file>.png` in `shaders.properties`; declare `uniform sampler2D <samplerName>;` in the shader of that stage. Stage names are exactly: `setup`, `begin`, `shadowcomp`, `prepare`, `gbuffers`, `deferred`, `composite`.
9. Never use identifiers beginning with `iris_`, `irisMain`, or `moj_import` in any shader source (patch-time `IllegalArgumentException`).
10. Never use compute shaders (`.csh`), SSBOs (`bufferObject.*`), custom images (`image.*`), or `iris.features.required` for features that GL 4.1 lacks.

---

## 1. `#version` directive, GLSL dialect, and Iris' patch decision tree

`TransformPatcher` (class `net.irisshaders.iris.pipeline.transform.TransformPatcher`) rewrites every program before GL compilation. Verified rules from its bytecode:

- A missing `#version` statement in the preprocessed source throws `IllegalStateException("Missing the version statement!")`. Every program file needs one.
- The patcher reads the parsed `VersionStatement` and `Profile` and selects one of two branches:

```
isLines      = (Patch == VANILLA && VanillaParameters.isLines())
if (profile == CORE || (version.number >= 150 && profile == null) || isLines)  -> CORE branch
else                                                                            -> LEGACY branch
```

| Directive written | Branch | Output version emitted | Built-ins the pack must use |
|---|---|---|---|
| `#version 330 core` | CORE | `#version 330 core` | modern: `va*`, `in/out`, `texture()`, `layout(out)` / `outColor*` |
| `#version 410 core` | CORE | `#version 410 core` (parses; valid on Apple GL 4.1 = GLSL 4.10) | modern only; do not use 420+ syntax |
| `#version 150 core` | CORE | upgraded to `#version 330 core` | modern only |
| `#version 150` (no profile) | CORE (because version >= 150 && profile == null) | upgraded to `#version 330` | modern only; **legacy built-ins fail** |
| `#version 330` (no profile) | CORE (profile == null) | `#version 330` | modern only; **legacy built-ins fail** |
| `#version 120` | LEGACY | upgraded: version 330 + profile forced to CORE -> `#version 330 core` | legacy built-ins allowed: `gl_Vertex`, `gl_Color`, `gl_MultiTexCoord*`, `gl_Normal`, `gl_ModelViewMatrix`, `gl_ProjectionMatrix`, `gl_ModelViewProjectionMatrix`, `gl_NormalMatrix`, `gl_FragColor`, `gl_FragData[i]`, `gl_TexCoord`, `gl_Fog`, `texture2D*`, `ftransform()`, `attribute`/`varying` |
| `#version 330 compatibility` | LEGACY | version 330 + forced CORE -> `#version 330 core` | same legacy built-ins as above |
| `#version 420 core` or newer | CORE | emitted unchanged | parses in glsl-transformer (supports GLSL 1.10–4.60) but **fails to compile on Apple GL 4.1** — forbidden |

### 1.1 What each branch rewrites (verified from class bytecode)

**CORE branch, `Patch == SODIUM` (`SodiumCoreTransformer`)** — used for terrain-class programs with Sodium:
- Renames/rewrites: `alphaTestRef` -> `iris_currentAlphaTest`; `modelViewMatrix` -> `iris_ModelViewMatrix`; `modelViewMatrixInverse` -> `iris_ModelViewMatrixInverse`; `projectionMatrix` -> `iris_ProjectionMatrix`; `projectionMatrixInverse` -> `iris_ProjectionMatrixInverse`; `normalMatrix` -> `iris_NormalMatrix`; `chunkOffset` -> `u_RegionOffset`; `textureMatrix` -> `mat4(1.0)`.
- Vertex attribute references are replaced with Sodium chunk-vertex decoding: `vaPosition` -> `_vert_position + _get_draw_translation(_draw_id)`; `vaColor` -> `_vert_color`; `vaNormal` -> `irs_Normal` (oct-decoded); `at_tangent` -> `irs_Tangent`; `vaUV0` -> `_vert_tex_diffuse_coord`; `vaUV1` -> `ivec2(0, 10)`; `vaUV2` -> `a_LightAndData.xy`. It then injects vertex init code and rewrites `mc_Entity` into an `iris_Entity` vector of the matching dimension (x = block id, other components = material/mip flag and 0).
- **Does NOT call `CommonTransformer`**: in a `#version 330 core` terrain/shadow shader, `gl_FragColor`, `gl_FragData`, `texture2D`, `gl_Fog`, `varying`/`attribute` are **not** rewritten. Use pure core GLSL.

**CORE branch, `Patch == VANILLA` (`VanillaCoreTransformer`)** — entities, block entities, hand, sky, clouds, weather, textured, basic, lines:
- Calls `CommonTransformer.transform(...)` first (so legacy `gl_FragColor`, `gl_FragData[i]`, `gl_TexCoord`, `gl_Color`, `gl_Fog`, `texture2D`/Lod/Proj/Grad, `texelFetch2D`, `shadow2D` are still accepted and rewritten), then:
- `modelViewMatrix`/`gl_ModelViewMatrix` -> `iris_ModelViewMat`; `modelViewMatrixInverse`/`gl_ModelViewMatrixInverse` -> `iris_ModelViewMatInverse`; `projectionMatrix`/`gl_ProjectionMatrix` -> `iris_ProjMat`; `projectionMatrixInverse`/`gl_ProjectionMatrixInverse` -> `iris_ProjMatInverse`; `gl_NormalMatrix` -> `iris_NormalMat`; `textureMatrix`/`gl_TextureMatrix[0]` -> `iris_TextureMat`; `gl_TextureMatrix[1]`/`[2]` -> constant lightmap matrix.
- `vaPosition` -> `iris_Position`; `vaColor` -> `iris_Color * iris_ColorModulator`; `vaNormal` -> `iris_Normal`; `vaUV0` -> `iris_UV0`; `vaUV1` -> `iris_UV1` (overlay); `vaUV2` -> `iris_UV2` (lightmap; defaults to `(240,240)` when the vertex format has no light). Missing vertex inputs degrade gracefully (no crash).

**CORE branch, `Patch == COMPOSITE` (`CompositeCoreTransformer`, then for fragments `CompatibilityTransformer.transformFragmentCore`)** — `deferred*`, `composite*`, `final`, `prepare*`, `begin*`:
- Renames attributes: `vaPosition` -> `Position`, `vaUV0` -> `UV0`.
- Replaces expressions: `modelViewMatrix` -> `mat4(1.0)`; `projectionMatrix` -> `mat4(vec4(2,0,0,0), vec4(0,2,0,0), vec4(0), vec4(-1,-1,0,1))`; `modelViewMatrixInverse` -> `mat4(1.0)`; `projectionMatrixInverse` -> `inverse(<that matrix>)`; `textureMatrix` -> `mat4(1.0)`.
- Fragment: any `out` declaration whose name starts with `outColor` and has no layout qualifier gets `layout(location = N)` injected, where N is the numeric suffix (`outColor` = 0, `outColor1` = 1, `outColor2` = 2, ...). Explicit `layout(location = N)` declarations are left untouched. `transformFragmentCore` does **not** rewrite `gl_FragColor`; do not use it in core composite files.

**LEGACY branch (`#version 120` or `#version <n> compatibility`)**:
- Version is forced to 330, profile to CORE; then `SodiumTransformer` / `VanillaTransformer` / `CompositeTransformer` run for the matching patch, each calling `CommonTransformer.transform(...)`.
- `SodiumTransformer`: rewrites `gl_Vertex` -> `getVertexPosition()` (Sodium chunk decoder), `gl_MultiTexCoord0` -> `vec4(_vert_tex_diffuse_coord, 0.0, 1.0)`, `gl_MultiTexCoord1` -> `vec4(_vert_tex_light_coord, 0.0, 1.0)`, `gl_MultiTexCoord2` -> lightmap bias expression, `gl_Color` -> `_vert_color`, `gl_Normal` -> `irs_Normal`, `gl_NormalMatrix` -> `iris_NormalMatrix`, matrices -> `iris_*`, declares `in uint mc_Entity;`, `in vec2 mc_midTexCoord;`, `ftransform()`.
- `VanillaTransformer`: `gl_Vertex` -> `vec4(iris_Position + iris_vertex_offset, 1.0)`; `gl_Color` -> `iris_Color * iris_ColorModulator` (or glint variant); `gl_MultiTexCoord0` -> `iris_UV0` (or `(0.5,0.5,0,1)` if format has no UV); `gl_MultiTexCoord2` is renamed to `gl_MultiTexCoord1`; `gl_MultiTexCoord1` -> `vec4(iris_UV2,0,1)` / `iris_LightUV` / `(240,240,0,1)` depending on inputs; `gl_Normal` -> `iris_Normal` (or `(0,0,1)`); `gl_ModelViewMatrix` -> `(iris_ModelViewMat * _iris_internal_translate(iris_ChunkOffset))` (or `iris_VIEW_SCALE * iris_ModelViewMat`); `ftransform()` supplied. Handles line widening through `iris_LineWidth`/`iris_ScreenSize`.
- `CompositeTransformer`: `gl_Vertex` -> `vec4(Position, 1.0)`; `gl_MultiTexCoord0` -> `vec4(UV0, 0.0, 1.0)` and injects `in vec2 UV0;`; `gl_Color` -> `vec4(1.0)`; `gl_Normal` -> `vec3(0,0,1)`; `gl_NormalMatrix` -> `mat3(1.0)`; `gl_ModelViewMatrix` -> `mat4(1.0)`; `gl_ProjectionMatrix` -> the 2x-scaled ortho constant; `gl_ModelViewProjectionMatrix` -> product; `ftransform()` supplied; injects `in vec3 Position;`; handles `gl_TextureMatrix[index]`.
- `CommonTransformer` (both branches where called): upgrades `varying` -> `in`/`out`, `attribute` -> `in`; `gl_FragColor` -> `gl_FragData[0]`; converts every `gl_FragData[literal i]` into generated `layout(location = i) out vec4 iris_FragData<i>;` declarations and rewrites references; maps `gl_TexCoord` -> `in vec4 irs_texCoords[3]`; maps `gl_Color` (fragment) -> `in vec4 irs_Color`; provides `ftransform()`; renames `gl_Fog` -> `iris_Fog` (struct with color/density/start/end/scale); renames `gcolor` and `texture` samplers -> `gtexture`; provides legacy texture-function overloads and `gl_TextureMatrix[0..2]`; adds alpha-test support via `iris_currentAlphaTest`.

### 1.2 Forbidden identifiers / patterns at patch time
- Any identifier starting with `iris_`, `irisMain`, or `moj_import` -> `IllegalArgumentException` from `TransformPatcher` (`internalPrefixes = ["iris_", "irisMain", "moj_import"]`).
- Missing `#version` -> `IllegalStateException`.
- `#version 340+` (anything newer than 410 on Apple GL) -> driver compile failure. `#version 410 core` is the absolute ceiling on macOS; `#version 330 core` is the recommended default.
- `#version <n>` without `core` for n >= 150 -> CORE branch (legacy built-ins silently break). Always write the `core` keyword.
- `#version` or `#extension` inside `#include`d files: each program file has exactly one `#version` on line 1 (Jcpp preprocesses `#version`/`#extension` placeholders). Keep `#extension` out of `330 core` files (core GLSL already has `textureLod`, `texelFetch`, `textureGrad`).

### 1.3 Reference core templates (clean-room)

`gbuffers_terrain.vsh` / `shadow.vsh` (SODIUM Core):
```glsl
#version 330 core
in vec3 vaPosition;
in vec4 vaColor;
in vec2 vaUV0;
in ivec2 vaUV1;
in ivec2 vaUV2;
in vec3 vaNormal;
in vec4 at_tangent;
in vec2 mc_midTexCoord;
in vec4 mc_Entity;
uniform mat4 modelViewMatrix;
uniform mat4 projectionMatrix;
uniform mat4 modelViewMatrixInverse;
uniform mat4 projectionMatrixInverse;
uniform mat3 normalMatrix;
out vec2 texcoord;
out vec2 lmcoord;
out vec4 vcolor;
out vec3 vnormal;
void main() {
    gl_Position = projectionMatrix * modelViewMatrix * vec4(vaPosition + chunkOffset, 1.0);
    texcoord = vaUV0;
    lmcoord  = vec2(vaUV2) / 240.0;
    vcolor   = vaColor;
    vnormal  = normalize(normalMatrix * vaNormal);
}
```
(Only declare the `in` variables the shader actually reads. `chunkOffset` is optional; it is renamed to `u_RegionOffset` by the Sodium core patch.)

`gbuffers_terrain.fsh` (SODIUM Core):
```glsl
#version 330 core
/* DRAWBUFFERS:0 */
uniform sampler2D gtexture;
in vec2 texcoord;
layout(location = 0) out vec4 outColor;
void main() {
    vec4 albedo = texture(gtexture, texcoord);
    outColor = albedo;
}
```
(If the program writes several targets, list them in order in the comment, e.g. `/* DRAWBUFFERS:02 */` with `layout(location = 0)` and `layout(location = 1)` outputs. `/* RENDERTARGETS:0,4 */` is the comma form; **no spaces around commas**.)

`gbuffers_entities.vsh` (VANILLA Core):
```glsl
#version 330 core
in vec3 vaPosition;
in vec4 vaColor;
in vec3 vaNormal;
in vec2 vaUV0;
in ivec2 vaUV2;
uniform mat4 modelViewMatrix;
uniform mat4 projectionMatrix;
out vec2 texcoord;
out vec4 vcolor;
out vec2 lmcoord;
void main() {
    gl_Position = projectionMatrix * modelViewMatrix * vec4(vaPosition, 1.0);
    texcoord = vaUV0;
    vcolor = vaColor;
    lmcoord = vec2(vaUV2) / 240.0;
}
```

`composite.vsh` / `deferred.vsh` / `final.vsh` (COMPOSITE Core):
```glsl
#version 330 core
in vec3 vaPosition;
in vec2 vaUV0;
out vec2 texcoord;
void main() {
    gl_Position = projectionMatrix * modelViewMatrix * vec4(vaPosition, 1.0);
    texcoord = vaUV0;
}
```

`composite.fsh` / `final.fsh` (COMPOSITE Core):
```glsl
#version 330 core
/* DRAWBUFFERS:0 */
uniform sampler2D colortex0;
in vec2 texcoord;
layout(location = 0) out vec4 outColor;
void main() {
    outColor = texture(colortex0, texcoord);
}
```

Legacy-equivalent (`#version 120` or `#version 330 compatibility`) is also supported: `gl_Position = ftransform(); texcoord = gl_MultiTexCoord0.xy;` with `gl_FragColor` / `gl_FragData[i]`. Iris transforms those to core before compilation; it is slower to patch and easy to break with mixed syntax, so the core form above is the gold standard.

---

## 2. Programs: files, patch type, vertex attributes, uniforms, outputs

### 2.1 File naming and resolution
- Program files live in `shaders/` (or in a dimension folder, section 8): `<name>.vsh`, `<name>.fsh`, optional `.gsh`, `.tcs`, `.tes`, `.csh` (compute forbidden on macOS).
- Gbuffer/shadow program files (`ProgramId` source names): `shadow`, `shadow_solid`, `shadow_cutout`, `shadow_water`, `shadow_entities`, `shadow_lightning`, `shadow_block`, `basic`, `line`, `textured`, `textured_lit`, `skybasic`, `skytextured`, `clouds`, `terrain`, `terrain_solid`, `terrain_cutout`, `damagedblock`, `block`, `block_translucent`, `beaconbeam`, `item`, `entities`, `entities_translucent`, `lightning`, `particles`, `particles_translucent`, `entities_glowing`, `armor_glint`, `spidereyes`, `hand`, `weather`, `water`, `hand_water`, plus Distant Horizons `dh_terrain`, `dh_water`, `dh_generic`, `dh_shadow`.
- File prefixes used by packs: `gbuffers_<name>` for the Gbuffers group, `shadow`/`shadow_solid`/... for Shadow, composite arrays:
  - `setup`, `setup1`, ... (Setup, optional compute-like), `begin`, `begin1`, ... (Begin), `shadowcomp`, `shadowcomp1`, ... (ShadowComposite), `prepare`, `prepare1`, ... (Prepare), `deferred`, `deferred1`, ... (Deferred), `composite`, `composite1`, ... (Composite; numbered without separators), and the single `final` program.
- Fallback chain (`ProgramId` static data) when a file is absent:
  - `shadow_solid|cutout|water|entities|block` -> `shadow`; `shadow_lightning` -> `shadow_entities` -> `shadow`.
  - `line` -> `basic`; `textured` -> `basic`; `textured_lit` -> `textured`; `skybasic` -> `basic`; `skytextured`/`clouds`/`beaconbeam`/`armor_glint`/`spidereyes` -> `textured`; `terrain` -> `textured_lit`; `terrain_solid`/`terrain_cutout`/`damagedblock`/`block`/`water` -> `terrain`; `block_translucent` -> `block`; `item`/`entities`/`particles`/`hand`/`weather` -> `textured_lit`; `entities_translucent`/`lightning`/`entities_glowing` -> `entities`; `particles_translucent` -> `particles`; `hand_water` -> `hand`.
  - If nothing resolves, Iris synthesizes a fallback shader (works, but no pack visuals). Ship every program you reference.

### 2.2 Patch type per program (Iris 1.8.12 + Sodium 0.6.13)

| Program | Patch | Custom-texture stage | Notes |
|---|---|---|---|
| `shadow`, `shadow_solid`, `shadow_cutout`, `shadow_water` | SODIUM | `gbuffers` | Terrain/Sodium shadow passes (SHADOW, SHADOW_CUTOUT, SHADOW_TRANS). Default shadow blend override is OFF. |
| `gbuffers_terrain`, `gbuffers_terrain_solid`, `gbuffers_terrain_cutout` | SODIUM | `gbuffers` | Opaque + cutout terrain via Sodium chunk renderer. |
| `gbuffers_water` | SODIUM | `gbuffers` | Translucent/water terrain pass; blending enabled by default. |
| `gbuffers_entities`, `gbuffers_entities_translucent`, `gbuffers_entities_glowing`, `gbuffers_item`, `gbuffers_particles`, `gbuffers_particles_translucent` | VANILLA | `gbuffers` | Entity vertex format; `entityId`, `entityColor`, `blockEntityId`, `currentRenderedItemId` available. |
| `gbuffers_block` (`gbuffers_block_translucent`) | VANILLA | `gbuffers` | Block entities (chests, signs, banners, etc.). |
| `gbuffers_hand`, `gbuffers_hand_water` | VANILLA | `gbuffers` | First-person hand; `hand_water` is hand rendered while underwater. |
| `gbuffers_skybasic` | VANILLA | `gbuffers` | Sky disc/stars/void; position only (color optional depending on draw). |
| `gbuffers_skytextured` | VANILLA | `gbuffers` | Sun/moon textures (position + uv0 + color). |
| `gbuffers_clouds` | VANILLA | `gbuffers` | Clouds (position + uv0 + color; light absent). |
| `gbuffers_weather` | VANILLA | `gbuffers` | Rain/snow (position + color + uv0 + light vaUV2). |
| `gbuffers_textured` | VANILLA | `gbuffers` | Untextured/unlit textured quads (position + uv0 + color). |
| `gbuffers_basic` | VANILLA | `gbuffers` | Colored geometry, hitboxes, selection (position + color). |
| `deferred`, `deferred1`, ... | COMPOSITE | `deferred` | Fullscreen pass after gbuffers before translucency/after. |
| `composite`, `composite1`, ... | COMPOSITE | `composite` | Fullscreen passes (same stage as final). |
| `final` | COMPOSITE | `composite` | Writes to the screen; single output location 0. |
| `prepare`, `prepare1`, ... ; `begin`, `begin1`, ... | COMPOSITE | `prepare` / `begin` | Optional pre-passes (fullscreen). |
| `shadowcomp`, `shadowcomp1`, ... | COMPOSITE | `shadowcomp` | Optional shadow composites. |
| `setup`, `setup1`, ... | COMPUTE (forbidden) | `setup` | Do not ship on macOS. |

### 2.3 Vertex attributes — exact names

| Semantic | Legacy name (LEGACY / VANILLA-CORE compat) | Core attribute name (SODIUM Core & VANILLA Core) | Type in core | Notes |
|---|---|---|---|---|
| Position | `gl_Vertex` | `vaPosition` | `vec3` | SODIUM: chunk-local + draw translation; VANILLA: model-space vertex. |
| Color | `gl_Color` | `vaColor` | `vec4` | VANILLA multiplies by `iris_ColorModulator`. |
| Texture UV | `gl_MultiTexCoord0` | `vaUV0` | `vec2` | Missing -> `(0.5,0.5)` (vanilla legacy path) / undefined default. |
| Overlay UV | `gl_MultiTexCoord2` (renamed internally) | `vaUV1` | `ivec2` | Sodium terrain stub = `ivec2(0,10)`. |
| Lightmap UV | `gl_MultiTexCoord1` | `vaUV2` | `ivec2` | block<<4 / sky<<4, max 240; default `(240,240)` if absent. |
| Normal | `gl_Normal` | `vaNormal` | `vec3` | SODIUM decodes octahedral normal. |
| Tangent | `at_tangent` | `at_tangent` | `vec4` | Only Sodium/terrain; xyz tangent + w handedness. |
| Block ID | `mc_Entity` | `mc_Entity` (use `.x` as int id) | packed `uint` (Iris rewrites to `iris_Entity` vecN) | `mc_Entity.x` = id from `block.properties` (-1/0xFFFF when unmapped); `mc_Entity.y` = material/mip flag (do not rely on it). |
| Mid texture UV | `mc_midTexCoord` / `gl_MultiTexCoord3` | `mc_midTexCoord` | `vec2` | Terrain/water waving anchor. |
| Entity/block-entity/item IDs | (`mc_Entity` on entity formats) | `mc_Entity` | packed | In entity programs use uniforms `entityId`, `blockEntityId`, `currentRenderedItemId` instead when possible. |

Attribute availability per program (declare only what exists; missing core `in` reads the GL default `(0,0,0,1)` and is harmless, but keep declarations truthful):
- SODIUM terrain/shadow: position, color, uv0, uv1(overlay), uv2(light), normal, at_tangent, mc_Entity, mc_midTexCoord.
- VANILLA `gbuffers_entities*`: position, color, uv0, uv1(overlay), uv2(light), normal, mc_Entity (entity id); no at_tangent/mc_midTexCoord.
- VANILLA `gbuffers_block*`: position, color, uv0, uv2(light); `vaNormal` present on some block-entity formats.
- VANILLA `gbuffers_hand*`: position, color, uv0, uv2(light), normal (item-dependent: overlay usually absent).
- VANILLA `gbuffers_skybasic`: position (+ color on some draws); `gbuffers_skytextured`: position, uv0, color; `gbuffers_clouds`: position, uv0, color; `gbuffers_weather`: position, color, uv0, uv2(light); `gbuffers_textured`: position, uv0, color; `gbuffers_basic`: position, color.
- COMPOSITE (`deferred*`, `composite*`, `final`, `prepare*`, `begin*`): `vaPosition` (vec3, [0,1] quad), `vaUV0` (vec2, [0,1]). Declare `in vec3 vaPosition; in vec2 vaUV0;` or (for core composite only) directly `in vec3 Position; in vec2 UV0;` — both names resolve to the fullscreen quad attributes.

### 2.4 Uniforms available to every program (Iris binds by name; undeclared = ignored)

Matrices (mat4 unless noted; `inverse` and `Previous` variants exist):
- `gbufferModelView`, `gbufferModelViewInverse`, `gbufferPreviousModelView`
- `gbufferProjection`, `gbufferProjectionInverse`, `gbufferPreviousProjection`
- `dhModelView`, `dhModelViewInverse`, `dhPreviousModelView`, `dhProjection`, `dhProjectionInverse`, `dhPreviousProjection` (Distant Horizons only)
- `shadowModelView`, `shadowModelViewInverse`, `shadowProjection`, `shadowProjectionInverse`

Matrices in CORE programs: `modelViewMatrix`, `projectionMatrix`, `modelViewMatrixInverse`, `projectionMatrixInverse`, `normalMatrix` (mat3), `textureMatrix`, `chunkOffset` (vec3; vanilla core only) are Iris-internal aliases rewritten per patch (section 1.1). In SODIUM/VANILLA core programs they mean the real draw matrices; in COMPOSITE core programs `modelViewMatrix`/`projectionMatrix` are replaced by the fullscreen constants — use `gbufferProjectionInverse` etc. for camera math. Legacy equivalents: `gl_ModelViewMatrix`, `gl_ProjectionMatrix`, `gl_ModelViewProjectionMatrix`, `gl_NormalMatrix`, `gl_ModelViewMatrixInverse`, `gl_ProjectionMatrixInverse`, `gl_TextureMatrix[0..2]`.

Camera / viewport / time:
`near` (float), `far` (float), `cameraPosition` (vec3), `eyeAltitude` (double/float), `previousCameraPosition` (vec3), `cameraPositionInt` (ivec3), `cameraPositionFract` (vec3), `previousCameraPositionInt` (ivec3), `previousCameraPositionFract` (vec3), `viewWidth` (float), `viewHeight` (float), `aspectRatio` (float), `frameCounter` (int), `frameTime` (float), `frameTimeCounter` (float), `worldTime` (int, ticks 0..23999), `worldDay` (int), `moonPhase` (int), `currentDate` (ivec3), `currentTime` (ivec3), `currentYearTime` (ivec2).

Celestial / fog / world:
`sunAngle` (float), `sunPosition` (vec3), `moonPosition` (vec3), `shadowAngle` (float), `shadowLightPosition` (vec3), `upPosition` (vec3), `fogMode` (int), `fogShape` (int), `fogDensity` (float), `fogStart` (float), `fogEnd` (float), `fogColor` (vec3), `skyColor` (vec3), `rainStrength` (float), `wetness` (float), `thunderStrength` (float), `cloudTime` (float), `biome` (int), `biome_category` (int), `biome_precipitation` (int; 0 none, 1 rain, 2 snow), `rainfall` (float), `temperature` (float).

Player / state:
`isEyeInWater` (int; 0 air, 1 water, 2 lava, 3 powder snow), `blindness` (float), `darknessFactor` (float), `darknessLightFactor` (float), `nightVision` (float), `hideGUI` (bool/int), `isRightHanded` (bool), `is_sneaking`, `is_sprinting`, `is_hurt`, `is_invisible`, `is_burning`, `is_on_ground` (bool), `screenBrightness` (float), `eyeBrightness` (ivec2), `eyeBrightnessSmooth` (ivec2), `playerMood` (float), `constantMood` (float), `pi` (float), `renderStage` (int), `blendFunc` (int), `atlasSize` (ivec2), `gtextureSize` (ivec2), `entityColor` (vec4), `entityId` (int), `blockEntityId` (int), `currentRenderedItemId` (int), `heldItemId`, `heldItemId2`, `heldBlockLightValue`, `heldBlockLightValue2` (int), `heldBlockLightColor`, `heldBlockLightColor2` (vec3), `currentColorSpace` (int), `currentPlayerHealth`, `maxPlayerHealth`, `currentPlayerHunger`, `maxPlayerHunger`, `currentPlayerArmor`, `maxPlayerArmor`, `currentPlayerAir`, `maxPlayerAir` (float), `firstPersonCamera` (bool), `isSpectator` (bool), `currentSelectedBlockId` (int), `currentSelectedBlockPos` (ivec3), `eyePosition` (vec3), `relativeEyePosition` (vec3), `playerLookVector` (vec3), `playerBodyVector` (vec3), `lightningBoltPosition` (vec3).

Iris internal uniforms (set by transformers, you normally do not declare them yourself):
`iris_currentAlphaTest` / `alphaTestRef` (float), `iris_FogColor` (vec4), `iris_FogStart`, `iris_FogEnd`, `iris_FogDensity` (float), `iris_ColorModulator` (vec4), `iris_GlintAlpha` (float), `iris_LightUV` (ivec2), `iris_LightmapTextureMatrix`, `iris_TextureMat`, `iris_ModelViewMat`, `iris_ModelViewMatInverse`, `iris_ProjMat`, `iris_ProjMatInverse`, `iris_NormalMat`, `iris_ChunkOffset`, `iris_ModelViewMatrix`, `iris_ProjectionMatrix`, `iris_NormalMatrix`, `u_RegionOffset`, `iris_ScreenSize`, `iris_LineWidth`, `iris_overlay` (sampler2D), `iris_FragData0..N`, `iris_entityInfo`.

Custom uniforms from `shaders.properties` (`uniform.<type>.<name> = <expr>` / `variable.<type>.<name> = <expr>`): expression language supports numeric/vector/matrix ops, `if(cond, a, b)`, `smooth(id, value, fadeIn, fadeOut)`, `fmod`, `in(biome, BIOME_*)`, `min/max/abs/clamp/atan/log`, `frameCounter`, `frameTime`, `worldTime`, `cameraPosition`, `previousCameraPosition`, `eyeBrightness`, `rainStrength`, `isEyeInWater`, `gbufferProjection`, `aspectRatio`, `viewWidth`, `viewHeight`, etc. (MU/BSL examples are safe to imitate structurally).

### 2.5 Per-program summary (requested programs)

| Program | Patch | Vertex declarations (core) | Fragment outputs | Typical samplers read |
|---|---|---|---|---|
| `shadow` (`shadow_solid`, `shadow_cutout`, `shadow_water`) | SODIUM | `vaPosition`, `vaColor`, `vaUV0`, `vaUV1`, `vaUV2`, `vaNormal`, `at_tangent`, `mc_Entity`, `mc_midTexCoord` | single target (shadow buffer), `layout(location=0) out vec4` or `/* DRAWBUFFERS:0 */` | `gtexture`, `lightmap`, `normals`, `specular` (optional); write depth only or custom shadow data into `shadowcolor0`/depth |
| `gbuffers_terrain` (`_solid`, `_cutout`) | SODIUM | same terrain set as shadow | `/* DRAWBUFFERS:... */` + `layout(location=N) out vec4`; default `[0]`; max target index 7 | `gtexture`, `lightmap`, `normals`, `specular`, `noisetex`, custom `texture.gbuffers.*` |
| `gbuffers_water` | SODIUM | same terrain set | same as terrain; blending on | same as terrain + `shadowtex0`/`shadowtex1` if shadow enabled |
| `gbuffers_entities` | VANILLA | `vaPosition`, `vaColor`, `vaUV0`, `vaUV1`, `vaUV2`, `vaNormal`, `mc_Entity` | DRAWBUFFERS/layout; default `[0]` | `gtexture`, `lightmap`, custom `texture.gbuffers.*`; `entityColor`, `entityId` |
| `gbuffers_block` | VANILLA | `vaPosition`, `vaColor`, `vaUV0`, `vaUV2` (+`vaNormal` when present) | DRAWBUFFERS/layout | `gtexture`, `lightmap`, `blockEntityId` |
| `gbuffers_hand` | VANILLA | `vaPosition`, `vaColor`, `vaUV0`, `vaUV2`, `vaNormal` | DRAWBUFFERS/layout | `gtexture`, `lightmap` |
| `gbuffers_hand_water` | VANILLA | same as hand | same | same |
| `gbuffers_skybasic` | VANILLA | `vaPosition` (+`vaColor` when present) | single out (default `[0]`) | none / custom `texture.gbuffers.*` |
| `gbuffers_skytextured` | VANILLA | `vaPosition`, `vaUV0`, `vaColor` | single out | `gtexture` |
| `gbuffers_clouds` | VANILLA | `vaPosition`, `vaUV0`, `vaColor` | single out (or DRAWBUFFERS) | `gtexture`, `noisetex` |
| `gbuffers_weather` | VANILLA | `vaPosition`, `vaColor`, `vaUV0`, `vaUV2` | single out | `gtexture`, `lightmap` |
| `gbuffers_textured` | VANILLA | `vaPosition`, `vaUV0`, `vaColor` | single out | `gtexture` |
| `gbuffers_basic` | VANILLA | `vaPosition`, `vaColor` | single out | none |
| `deferred`, `deferred1`, ... | COMPOSITE | `vaPosition`, `vaUV0` | DRAWBUFFERS/layout or `outColor*` | all `colortex0..7`, `depthtex0`, `depthtex1`, `depthtex2`, `noisetex`, `shadowtex0/1`, `shadowcolor*`, custom `texture.deferred.*` |
| `composite`, `composite1`, ... | COMPOSITE | `vaPosition`, `vaUV0` | DRAWBUFFERS/layout or `outColor*` | same plus custom `texture.composite.*` |
| `final` | COMPOSITE | `vaPosition`, `vaUV0` | one output, location 0 (`outColor`/`gl_FragColor` in legacy) | same as composite (`texture.composite.*` stage) |

### 2.6 Sampler names available in shaders (bound by Iris)

- `colortex0` .. `colortex7` (up to `colortex15` exist in Iris, but keep to 0..7 on macOS): G-buffer targets; also legacy aliases `gcolor` (=colortex0), `gdepth` (=colortex1), `gnormal` (=colortex2), `composite` (=colortex3), `gaux1..gaux4` (=colortex4..7). Legacy `gcolor` and `texture` are rewritten to `gtexture` by `CommonTransformer`; in core code always write `gtexture` / `colortexN` directly.
- `gtexture`, `texture`, `tex` (alias set for the block/entity texture atlas; in modern code use `gtexture`).
- `lightmap`, `iris_overlay`, `normals`, `specular`.
- `depthtex0`, `depthtex1`, `depthtex2`, `gdepthtex` (alias of depthtex0).
- `shadowtex0`, `shadowtex1`, `watershadow` (alias of shadowtex0), `shadow` (alias of shadowtex0 when hardware filtering), `shadowcolor0`/`shadowcolor1` (Iris supports up to 8 shadow color buffers, default format RGBA8), `shadowtex0HW`/`shadowtex1HW` (`sampler2DShadow`, only when hardware filtering enabled).
- `noisetex` (default 256x256 procedural noise; override with `texture.noise` or `const int noiseTextureResolution`).
- `dhDepthTex`, `dhDepthTex0`, `dhDepthTex1` (Distant Horizons only).
- Every custom texture sampler name from `texture.<stage>.*` / `customTexture.*` (section 4).
- Texture units: `IrisSamplers` reserves units 0 (albedo), 1 (overlay), 2 (lightmap) for world programs; composite reserves units 0..2 as well; Apple GL 4.1 exposes 16 fragment texture image units total. Keep total declared samplers well under 16 (e.g. <= 10 colortex/shadow/custom combined per program).

---

## 3. `shaders.properties` — verified exact directive syntax (Iris 1.8.12)

`shaders.properties` is preprocessed with the same macro preprocessor as GLSL (Jcpp + option defines), so `#if`, `#ifdef`, `#else`, `#endif`, `#define` work. Keys are case-sensitive. Boolean values must be `true`/`false` (the parser also accepts `1`/`0` via handleBooleanValue where documented; write `true`/`false`).

### 3.1 Custom PNG textures (the exact syntax)
Parsed by `ShaderProperties` handler registered for prefix `"texture."` (`handleTwoArgDirective` splits the key at the first `.` after the prefix):
```properties
texture.<stage>.<samplerName> = <path relative to shaders/>
```
- Example: `texture.composite.bloodTod = textures/blood_tod.png` (file at `shaders/textures/blood_tod.png`; declared in GLSL as `uniform sampler2D bloodTod;`).
- Valid `<stage>` tokens (exactly `TextureStage.parse` strings, lowercase):
  - `setup` -> SETUP (setup programs)
  - `begin` -> BEGIN
  - `shadowcomp` -> SHADOWCOMP
  - `prepare` -> PREPARE
  - `gbuffers` -> GBUFFERS_AND_SHADOW (all `gbuffers_*` and `shadow*` programs)
  - `deferred` -> DEFERRED (`deferred`, `deferred1`, ...)
  - `composite` -> COMPOSITE_AND_FINAL (`composite`, `composite1`, ..., **and `final`**)
  - Any other stage token logs a warning and is ignored. There is no `texture.final.*` or `texture.shadow.*` stage.
- The sampler is bound by name when the compiling program declares/uses `uniform sampler2D <samplerName>;`. Variants: `sampler2D`, `sampler2DShadow`, `sampler2DRect` etc. are matched by name through `ProgramSamplers.CustomTextureSamplerInterceptor`; if the uniform is not declared/active in that program it is silently unused (no error).
- Raw (array/data) form: if the value contains a space followed by 6/7/8 tokens, it defines a raw procedural texture (type, internal format, width, height, depth, pixel format, pixel type...) — do not use this form for PNGs.
- Global custom textures (any stage, any program): `customTexture.<samplerName> = <path.png>` (key prefix `customTexture.`).
- Noise override: `texture.noise = <path.png>` (binds to `noisetex`; must be 2D PNG; pair with matching `noiseTextureResolution` concept if needed).
- Paths are relative to the `shaders/` directory. Use forward slashes and lowercase ASCII; PNG must be RGBA/RGB 8-bit, power-of-two recommended (NPOT is allowed by GL 3.3+ but avoid mipmap/atlas edge issues).

### 3.2 All other `shaders.properties` keys (verified against `ShaderProperties` string table)

Features and options / UI:
- `iris.features.required = <FLAG> ...` (whitespace list). If a required flag is unsupported -> pack is marked incompatible and disabled. Hardware-gated flags (verified `IrisRenderSystem`): `CUSTOM_IMAGES` = `GL_ARB_shader_image_load_store || OpenGL42` -> **false on Apple GL 4.1 (forbidden)**; `COMPUTE_SHADERS` = ARB compute || OpenGL43 -> **false (forbidden)**; `SSBO` = ARB SSBO || OpenGL43 -> **false (forbidden)**; `PER_BUFFER_BLENDING` = `GL_ARB_draw_buffers_blend || OpenGL40` -> true on Apple GL 4.1; `TESSELLATION_SHADERS` (alias `TESSELATION_SHADERS` accepted) = ARB tessellation || OpenGL40 -> true on Apple GL 4.1. Always available flags: `SEPARATE_HARDWARE_SAMPLERS`, `HIGHER_SHADOWCOLOR`, `ENTITY_TRANSLUCENT`, `REVERSED_CULLING`, `BLOCK_EMISSION_ATTRIBUTE`, `CAN_DISABLE_WEATHER`. A required flag that is hardware-false disables the pack ("Shaderpack incompatible!").
- `iris.features.optional = <FLAG> ...` (declares optional flags checked in source via `#ifdef IRIS_FEATURE_<FLAG>`; safe to list).
- `profile.<NAME> = <token> ...` (profile definition; tokens: option name toggles `OPT`, negations `!OPT`, assignments `OPT=value`, references to another profile name). Example: `profile.HIGH = SHADOWS AO shadowMapResolution=2048 shadowDistance=256.0`.
- `screen = <element> ...` main option screen; `screen.<NAME> = <element> ...` subscreen; `screen.columns = N`; `screen.<NAME>.columns = N`. Elements: option name, `<empty>`, `[SUBSCREEN]`, `<profile>` (profile selector button).
- `sliders = <option> ...` whitespace list of numeric options rendered as sliders.

Render pipeline booleans (defaults from `PackDirectives` in parentheses):
- `clouds = off | fast | fancy` (fancy), `dhClouds = off | on | fancy` (off/fancy accepted)
- `shadow.culling = distance | advanced | reversed` (advanced)
- `shadow.enabled = true|false` (true), `dhShadow.enabled = true|false`
- `shadowTerrain` (true), `shadowTranslucent` (true), `shadowEntities` (true), `shadowPlayer` (false), `shadowBlockEntities` (true), `shadowLightBlockEntities` (false)
- `oldLighting` (false), `oldHandLight` (false), `dynamicHandLight` (true), `separateAo` (false)
- `sun` (true), `moon` (true), `stars` (true), `sky` (true), `weather = <bool> [<bool>]` (true, true for particles), `rain.depth` (false), `beacon.beam.depth` (false)
- `vignette` (false), `underwaterOverlay` (false), `frustum.culling` (true), `occlusion.culling` (true), `backFace.solid`, `backFace.cutout`, `backFace.cutoutMipped`, `backFace.translucent` (false)
- `particles.ordering = mixed | before | after` (also `particles.before.deferred = true|false`)
- `voxelizeLightBlocks` (false), `separateEntityDraws` (false), `skipAllRendering` (false), `prepareBeforeShadow` (false), `allowConcurrentCompute` (false), `supportsColorCorrection` (false)
- `fallbackTex = <int>`

Per-program overrides (keys use the program's source name, e.g. `gbuffers_water`, `gbuffers_terrain`, `composite1`, `deferred`, `final`, `shadow`, and may be prefixed with `world0/`, `world-1/`, `world1/` for a dimension override):
- `program.<program>.enabled = <bool | expression>` (e.g. `program.composite7.enabled = false`, `program.shadow.enabled = SHADOW_CASTING`; expressions are evaluated against option defines).
- `alphaTest.<program> = <FUNC> <ref>` or `off`/`false`. FUNC in `NEVER LESS EQUAL LEQUAL GREATER NOTEQUAL GEQUAL ALWAYS` (also accepts `<`, `==`, `<=`, `>`, `!=`, `>=`). Example: `alphaTest.gbuffers_water = GREATER 0.0001`.
- `blend.<program> = <srcRGB> <dstRGB> <srcAlpha> <dstAlpha>` or `off`. Each token is one of `ZERO ONE SRC_COLOR ONE_MINUS_SRC_COLOR DST_COLOR ONE_MINUS_DST_COLOR SRC_ALPHA ONE_MINUS_SRC_ALPHA DST_ALPHA ONE_MINUS_DST_ALPHA SRC_ALPHA_SATURATE`. Exactly 4 tokens required.
- `blend.<program>.<colortexN|gcolor|gdepth|gnormal|composite|gaux1..gaux4> = <4 blend tokens> | off` — **per-buffer blending**. Iris checks `IrisRenderSystem.supportsBufferBlending()` (`GL_ARB_draw_buffers_blend || OpenGL40` = true on Apple GL 4.1); on unsupported platforms this throws `RuntimeException("Buffer blending is not supported on this platform, however it was attempted to be used!")`. Permitted here, but keep target indices 0..7 and use only when genuinely needed.
- `scale.<program> = <x> [<y> <z>]` (floats; viewport scale override).
- `size.buffer.<colortexName> = <width> <height>` — buffer resolution override. Each token is either an int (absolute pixels, e.g. `1024`) or a float containing `.` (relative to the main render size, e.g. `0.5`). Example: `size.buffer.colortex1 = 0.5 0.5` halves colortex1. Applies to `colortex0..15` and the legacy aliases `gcolor gdepth gnormal composite gaux1 gaux2 gaux3 gaux4`.
- `flip.<program>.<colortexN> = true|false` (flip buffer between passes).
- `indirect.<program> = <location> <offset> ...` (indirect pointer; advanced).
- `bufferObject.<index> = <size> [<relative> <scaleX> <scaleY>]` — SSBO; **forbidden on macOS GL 4.1** (also requires `SSBO` feature flag; indices > 8 fatal).
- `image.<name> = <format> <internalFormat> <pixelType> <clear> <relative> <w> <h> ...` — custom images; **forbidden on macOS GL 4.1** (requires `CUSTOM_IMAGES`; constructor throws `IllegalStateException` if used without the flag).
- `uniform.<type>.<name> = <expr>` and `variable.<type>.<name> = <expr>` (`type` one of `float`, `int`, `bool`, `vec2`, `vec3`, `vec4`, `ivec2`, `ivec3`, `ivec4`, `mat2/3/4`? — Iris parses `<type>.<name>` by splitting on `.` into exactly 2 parts after prefix). `uniform` is recomputed per frame; `variable` is an internal cached expression.
- `iris.features.*` unknown feature names map to `UNKNOWN` (invalid) -> never list typos.

---

## 4. Source comments and `const` directives (program files)

### 4.1 Render-target comments (fragment shaders only; parsed before patching)
- `/* DRAWBUFFERS:012 */` — digits only (one char per output, each 0–7 on macOS; no commas, no spaces inside the digits). Output location `i` (the i-th `out` declaration / `gl_FragData[i]`) writes to `colortex<digit>`.
- `/* RENDERTARGETS:0,1,2 */` (or `/* RENDERTARGETS:0,4 */`) — comma-separated integers parsed with `Integer.parseInt` per token: **no whitespace around commas**; a single space after the colon is allowed because the directive is trimmed (it is matched as `/* RENDERTARGETS:` ... `*/`, with the prefix between `/*` and `RENDERTARGETS:` ending in `/*` after `trim()`).
- Both are found via `lastIndexOf("DRAWBUFFERS:")` / `lastIndexOf("RENDERTARGETS:")`; if both appear, the one occurring **later** in the fragment source wins. The text between the opening `/*` and the keyword must be blank (only whitespace): `/* DRAWBUFFERS:01 */` and `/*DRAWBUFFERS:01*/` are both valid.
- Missing directive -> `drawBuffers = [0]` (single target colortex0) and `unknownDrawBuffers = true` (legacy mode).
- `const bool colortex<N>MipmapEnabled = true;` (or legacy alias like `gaux1MipmapEnabled = true`) in the program source enables mipmapping for that buffer. Also `const bool <programName>MipmapEnabled = true;` form exists.

### 4.2 Const directives (any program source, including inside comments; per-line, line must start with optional whitespace then `const`)
Recognized types: `int`, `float`, `bool`, `vec2`, `ivec3`, `vec4`. Syntax must be one line: `const <type> <name> = <value>;` (float values can be bare ints? write floats with decimal point: `const float shadowDistance = 192.0;`).

Buffer directives (parsed by `PackRenderTargetDirectives`, for names `colortex0..colortex15` and legacy `gcolor gdepth gnormal composite gaux1 gaux2 gaux3 gaux4`):
- `const int colortex<N>Format = <InternalTextureFormat>;` (default `RGBA` = RGBA8). Valid names: `RGBA R8 RG8 RGB8 RGBA8 R8_SNORM RG8_SNORM RGB8_SNORM RGBA8_SNORM R16 RG16 RGB16 RGBA16 R16_SNORM RG16_SNORM RGB16_SNORM RGBA16_SNORM R16F RG16F RGB16F RGBA16F R32F RG32F RGB32F RGBA32F R8I..RGBA8I R8UI..RGBA8UI R16I..RGBA16I R16UI..RGBA16UI R32I..RGBA32I R32UI..RGBA32UI RGBA2 RGBA4 R3_G3_B2 RGB5_A1 RGB565 RGB10_A2 RGB10_A2UI R11F_G11F_B10F RGB9_E5`. Recommended: `RGBA8`/`RGBA16F`/`RGBA32F`/`R11F_G11F_B10F`/`R16F`/`RG8`.
- `const bool colortex<N>Clear = <bool>;` (default true; enables clearing that target at frame start).
- `const vec4 colortex<N>ClearColor = r, g, b, a;` (4 floats).
- `const int shadowcolor<N>Format = ...;` (default RGBA8), `const bool shadowcolor<N>Clear = ...;`, `const vec4 shadowcolor<N>ClearColor = ...;` (N = 0..7 Iris; keep 0..1 safe).

Shadow directives (parsed by `PackShadowDirectives`; defaults from its constructor):
- `const int shadowMapResolution = 1024;` (default 1024; use powers of two 1024–4096).
- `const float shadowDistance = 160.0;` (default 160.0).
- `const float shadowNearPlane = -100.05;` (default -100.05), `const float shadowFarPlane = 156.0;` (default 156.0).
- `const float shadowMapFov = <deg>` (comment directive `/* SHADOWFOV:.. */` too), `const float shadowIntervalSize = 2.0;` (default 2.0; must be even), `const float voxelDistance = 0.0;`, `const float shadowDistanceRenderMul = -1.0;` (default -1 = disabled), `const float entityShadowDistanceMul = 1.0;`.
- `const bool shadowHardwareFiltering = false;` (enables `shadowtex0HW`/`shadowtex1HW`; keep false or use plain `shadowtex0` on macOS), `const bool shadowtex0Nearest = false;`, `const bool shadowtex1Nearest = false;`, `const bool generateShadowMipmap = false;`, `const bool shadowtex0MipmapEnabled = false;`, `const bool shadowtex1MipmapEnabled = false;`, `const bool generateShadowColorMipmap = false;`, `const bool shadowcolor0MipmapEnabled = false;`, comment form `/* SHADOWRES:1024 */`, `/* SHADOWFOV:90.0 */`, `/* SHADOWHPL:100.0 */`.

Pack directives (`PackDirectives`):
- `const int noiseTextureResolution = 256;` (default 256).
- `const float sunPathRotation = 0.0;` (default 0.0; degrees, -40..40 typical).
- `const float ambientOcclusionLevel = 1.0;` (default 1.0; 0 disables vanilla AO).
- `const float wetnessHalflife = 600.0;` (default 600.0), `const float drynessHalflife = 200.0;` (default 200.0), `const float eyeBrightnessHalflife = 10.0;` (default 10.0), `const float centerDepthHalflife = 1.0;` (default 1.0).
- Legacy comment forms still parsed: `/* gdepth:0 */` alias? (uniform directive `gdepth` is accepted), `/* GAUX4FORMAT:RGBA32F */` (only RGBA32F/RGB32F/RGB16 accepted; prefer the const form).

Option defines (`OptionAnnotatedSource`; used to build the Iris options UI):
- Boolean toggle: `#define OPTION` / `//#define OPTION` inside source, or default `#define OPTION` in `shaders.properties` profile lines.
- Value option: `const int|float|bool NAME = <value>; // [v1 v2 v3 ...]` (allowed-values list in trailing comment; booleans need no list). `#define` value options require an allowed-values comment. These options are collected into `ShaderPackOptions` and shown via `screen`/`sliders`/`profile`.

---

## 5. Block / item / entity / dimension properties (MC 1.21.1)

### 5.1 Syntax (verified from `IdMap` + `BlockEntry.parse` + `BlockMaterialMapping`)
`shaders/block.properties` (Java `.properties` file, whitespace-separated lists; use trailing `\\` line continuation for long lines):
- `block.<id> = <entry> <entry> ...` where `<id>` is any integer (choose disjoint high ids, e.g. 10000+). **Each `block.<id>` key must appear once**: a second line with the same id overwrites the first (both block entries and tag entries are stored per id).
- `<entry>` forms:
  - `<name>` or `minecraft:<name>` (namespace optional, defaults to `minecraft`) — matches all block states.
  - `<name>:<prop>=<value>[:<prop2>=<value2>...]` — state predicates, e.g. `minecraft:campfire:lit=true`, `minecraft:tall_grass:half=upper`, `minecraft:redstone_lamp:lit=false`. Unknown predicates just don't match.
  - `%<tag>` or `%<namespace>:<tag>` — block tag entry (e.g. `%minecraft:leaves`, `%flowers`). Note the tag sigil is `%`, not `#` (`#` starts a properties comment).
- At runtime `mc_Entity.x` (terrain programs) receives `<id>` for listed blocks, or a sentinel (`-1` as int / `0xFFFF` unsigned) for blocks with no mapping. `mc_Entity.y` is a material/mip bit in the Sodium path (do not rely on it).
- Color/light ids (e.g. `block.20000`...): emissive blocks are usually given dedicated ids so the shader can branch on `mc_Entity.x`.
- `entity.properties`: `entity.<id> = <namespace:path> ...` (IDs map to `entityId` uniform). `item.properties`: `item.<id> = <namespace:path> ...` (IDs map to `heldItemId`, `currentRenderedItemId`).

### 5.2 Curated MC 1.21.1 vanilla IDs (clean-room, no 1.21.2+ blocks)
Important 1.21.1 naming facts: the old `grass` block is **`minecraft:short_grass`**; `tall_grass` has `half=lower|upper`; `pale_oak_*`, `leaf_litter`, `bush`, `firefly_bush`, `short_dry_grass`, `tall_dry_grass`, `cactus_flower`, `closed_eyeblossom`, `open_eyeblossom`, `wildflowers` are **not** in 1.21.1 (1.21.4/1.21.5). `copper_bulb`/`crafter`/`trial_spawner`/`vault`/`heavy_core` are in 1.21.1.

```properties
# --- Water / fluids ---
block.100 = minecraft:water minecraft:bubble_column
block.101 = minecraft:lava
# --- Leaves (1.21.1: 10 types; no pale_oak_leaves) ---
block.200 = minecraft:oak_leaves minecraft:spruce_leaves minecraft:birch_leaves minecraft:jungle_leaves minecraft:acacia_leaves minecraft:dark_oak_leaves minecraft:mangrove_leaves minecraft:cherry_leaves minecraft:azalea_leaves minecraft:flowering_azalea_leaves
# --- Short grass / cross plants / flowers / saplings / crops ---
block.300 = minecraft:short_grass minecraft:fern minecraft:dead_bush minecraft:seagrass minecraft:sugar_cane minecraft:kelp minecraft:kelp_plant minecraft:vine minecraft:lily_pad minecraft:small_dripleaf minecraft:big_dripleaf minecraft:big_dripleaf_stem minecraft:spore_blossom minecraft:azalea minecraft:flowering_azalea minecraft:hanging_roots minecraft:pink_petals minecraft:sculk_vein minecraft:moss_carpet minecraft:bamboo minecraft:bamboo_sapling minecraft:chorus_flower minecraft:sweet_berry_bush minecraft:cave_vines minecraft:cave_vines_plant minecraft:weeping_vines minecraft:weeping_vines_plant minecraft:twisting_vines minecraft:twisting_vines_plant minecraft:nether_sprouts minecraft:crimson_roots minecraft:warped_roots minecraft:crimson_fungus minecraft:warped_fungus minecraft:brown_mushroom minecraft:red_mushroom
block.301 = minecraft:dandelion minecraft:poppy minecraft:blue_orchid minecraft:allium minecraft:azure_bluet minecraft:red_tulip minecraft:orange_tulip minecraft:white_tulip minecraft:pink_tulip minecraft:oxeye_daisy minecraft:cornflower minecraft:lily_of_the_valley minecraft:wither_rose minecraft:torchflower minecraft:pitcher_plant
block.302 = minecraft:oak_sapling minecraft:spruce_sapling minecraft:birch_sapling minecraft:jungle_sapling minecraft:acacia_sapling minecraft:dark_oak_sapling minecraft:cherry_sapling minecraft:mangrove_propagule
block.303 = minecraft:wheat minecraft:carrots minecraft:potatoes minecraft:beetroots minecraft:pumpkin_stem minecraft:attached_pumpkin_stem minecraft:melon_stem minecraft:attached_melon_stem minecraft:torchflower_crop minecraft:pitcher_crop minecraft:nether_wart minecraft:cocoa
block.310 = minecraft:tall_grass:half=lower minecraft:large_fern:half=lower minecraft:sunflower:half=lower minecraft:lilac:half=lower minecraft:rose_bush:half=lower minecraft:peony:half=lower minecraft:tall_seagrass:half=lower
block.311 = minecraft:tall_grass:half=upper minecraft:large_fern:half=upper minecraft:sunflower:half=upper minecraft:lilac:half=upper minecraft:rose_bush:half=upper minecraft:peony:half=upper minecraft:tall_seagrass:half=upper
# --- Light sources / emissive ---
block.400 = minecraft:torch minecraft:wall_torch minecraft:soul_torch minecraft:soul_wall_torch minecraft:lantern minecraft:soul_lantern minecraft:end_rod minecraft:glowstone minecraft:sea_lantern minecraft:shroomlight minecraft:jack_o_lantern minecraft:beacon minecraft:ochre_froglight minecraft:verdant_froglight minecraft:pearlescent_froglight minecraft:magma_block minecraft:crying_obsidian minecraft:glow_lichen minecraft:sea_pickle minecraft:respawn_anchor minecraft:enchanting_table minecraft:end_portal_frame minecraft:sculk_catalyst
block.401 = minecraft:campfire:lit=true minecraft:soul_campfire:lit=true
block.402 = minecraft:redstone_lamp:lit=true
block.403 = minecraft:redstone_lamp:lit=false minecraft:campfire:lit=false minecraft:soul_campfire:lit=false
block.404 = minecraft:copper_bulb:lit=true minecraft:exposed_copper_bulb:lit=true minecraft:weathered_copper_bulb:lit=true minecraft:oxidized_copper_bulb:lit=true minecraft:waxed_copper_bulb:lit=true minecraft:waxed_exposed_copper_bulb:lit=true minecraft:waxed_weathered_copper_bulb:lit=true minecraft:waxed_oxidized_copper_bulb:lit=true
block.405 = minecraft:candle:lit=true minecraft:white_candle:lit=true minecraft:orange_candle:lit=true minecraft:magenta_candle:lit=true minecraft:light_blue_candle:lit=true minecraft:yellow_candle:lit=true minecraft:lime_candle:lit=true minecraft:pink_candle:lit=true minecraft:gray_candle:lit=true minecraft:light_gray_candle:lit=true minecraft:cyan_candle:lit=true minecraft:purple_candle:lit=true minecraft:blue_candle:lit=true minecraft:brown_candle:lit=true minecraft:green_candle:lit=true minecraft:red_candle:lit=true minecraft:black_candle:lit=true
block.406 = minecraft:candle_cake:lit=true minecraft:white_candle_cake:lit=true minecraft:orange_candle_cake:lit=true minecraft:magenta_candle_cake:lit=true minecraft:light_blue_candle_cake:lit=true minecraft:yellow_candle_cake:lit=true minecraft:lime_candle_cake:lit=true minecraft:pink_candle_cake:lit=true minecraft:gray_candle_cake:lit=true minecraft:light_gray_candle_cake:lit=true minecraft:cyan_candle_cake:lit=true minecraft:purple_candle_cake:lit=true minecraft:blue_candle_cake:lit=true minecraft:brown_candle_cake:lit=true minecraft:green_candle_cake:lit=true minecraft:red_candle_cake:lit=true minecraft:black_candle_cake:lit=true
# --- Ores (1.21.1: deepslate variants + nether) ---
block.500 = minecraft:coal_ore minecraft:deepslate_coal_ore minecraft:iron_ore minecraft:deepslate_iron_ore minecraft:copper_ore minecraft:deepslate_copper_ore minecraft:gold_ore minecraft:deepslate_gold_ore minecraft:redstone_ore minecraft:deepslate_redstone_ore minecraft:emerald_ore minecraft:deepslate_emerald_ore minecraft:lapis_ore minecraft:deepslate_lapis_ore minecraft:diamond_ore minecraft:deepslate_diamond_ore minecraft:nether_gold_ore minecraft:nether_quartz_ore minecraft:ancient_debris
# --- Ice / snow-ish transparents ---
block.600 = minecraft:ice minecraft:packed_ice minecraft:blue_ice minecraft:frosted_ice
# --- Glass / stained glass ---
block.700 = minecraft:glass minecraft:tinted_glass minecraft:white_stained_glass minecraft:orange_stained_glass minecraft:magenta_stained_glass minecraft:light_blue_stained_glass minecraft:yellow_stained_glass minecraft:lime_stained_glass minecraft:pink_stained_glass minecraft:gray_stained_glass minecraft:light_gray_stained_glass minecraft:cyan_stained_glass minecraft:purple_stained_glass minecraft:blue_stained_glass minecraft:brown_stained_glass minecraft:green_stained_glass minecraft:red_stained_glass minecraft:black_stained_glass
block.701 = minecraft:glass_pane minecraft:white_stained_glass_pane minecraft:orange_stained_glass_pane minecraft:magenta_stained_glass_pane minecraft:light_blue_stained_glass_pane minecraft:yellow_stained_glass_pane minecraft:lime_stained_glass_pane minecraft:pink_stained_glass_pane minecraft:gray_stained_glass_pane minecraft:light_gray_stained_glass_pane minecraft:cyan_stained_glass_pane minecraft:purple_stained_glass_pane minecraft:blue_stained_glass_pane minecraft:brown_stained_glass_pane minecraft:green_stained_glass_pane minecraft:red_stained_glass_pane minecraft:black_stained_glass_pane
# --- Portals ---
block.800 = minecraft:nether_portal minecraft:end_portal minecraft:end_gateway
```
(Notes: unknown block ids in `block.properties` never match and do not fail the load. Keep each block in exactly one id to avoid ambiguous lookups. `glow_lichen` is intentionally only in the emissive id 400, not in 300. Add modded names (namespace:path) the same way.)

---

## 6. Dimensions: `world0`, `world-1`, `world1`, `dimension.properties`

Verified from `ShaderPack` constructor bytecode:
- Dimension override folders live directly under `shaders/`: `shaders/world0/` (Overworld), `shaders/world-1/` (Nether, note the hyphen-minus), `shaders/world1/` (End, no separator).
- If `shaders/world0/` exists, it is mapped to `minecraft:overworld` **and** to wildcard `*:*` (all other/unknown dimensions fall back to it). If `shaders/world0/` does not exist, the base `shaders/` programs are used for the Overworld and for unknown dimensions.
- `shaders/world-1/` maps to `minecraft:the_nether`; `shaders/world1/` maps to `minecraft:the_end`. Folder contents override same-named base files; missing files fall back to `shaders/` and then the ProgramId fallback chain (section 2.1).
- `shaders/dimension.properties` (optional) customizes the mapping, key prefix `dimension.`:
```properties
dimension.world0 = minecraft:overworld *
dimension.world-1 = minecraft:the_nether
dimension.world1 = minecraft:the_end
```
  Values are whitespace-separated dimension IDs (`namespace:path`), `*` is the wildcard. A dimension override folder may contain any program file (`shaders/world-1/composite.fsh`, `shaders/world-1/deferred.vsh`, `shaders/world-1/gbuffers_terrain.fsh`, ...), `shaders.properties` is always the single base file (though `program.world-1/<name>.enabled` keys can toggle programs per dimension; and `#define NETHER` / `#define END` is the conventional way to specialize includes).
- Unknown/custom dimensions (modded biomes like the ATMons pack) also need `shaders/world0/` (or base files) to be complete; `world0` wildcard-maps them so they never render empty.
- Nether/End override folders in real packs exist to change fog/sky/lighting math only; they still need valid `#version` + full program pairs (both `.vsh` and `.fsh`) for every pass they override.

---

## 7. macOS Apple Silicon (OpenGL 4.1 Core) footguns — FORBIDDEN list

Hardware/API limits that Iris checks:
- **No compute shaders**: Apple GL 4.1 has no `glDispatchCompute`; `IrisRenderSystem.supportsCompute()` is false -> `COMPUTE_SHADERS` feature unusable. Never ship `.csh` files, `setup*` programs as compute, `layout(local_size_x=...)`, `gl_GlobalInvocationID`, `shared` memory, `barrier()`, `imageStore`, `imageLoad`. `allowConcurrentCompute` is irrelevant; disable `program.<x>.enabled` for compute passes by not shipping them at all.
- **No SSBOs**: no `buffer` blocks, `std430`/`std140` SSBOs, `shaderStorageBufferObject`; `IrisRenderSystem.supportsSSBO()` false -> `bufferObject.*` keys and `SSBO` feature forbidden (`SSBO` required -> pack disabled).
- **No custom images / image load-store**: `image.*` keys, `layout(rgba16f) uniform image2D`, `imageLoad`/`imageStore`, `CUSTOM_IMAGES` feature forbidden (`supportsImageLoadStore()` false; `IllegalStateException` if images are declared without flag; required flag disables pack).
- **Per-buffer blending is available but optional**: `supportsBufferBlending()` = `GL_ARB_draw_buffers_blend || OpenGL40` -> true on Apple GL 4.1 (GL 4.0 core). Whole-program `blend.<program>` is still the safer default; if you use `blend.<program>.<colortexN>`, restrict targets to `colortex0`..`colortex7`.
- **Draw buffer ceiling**: cap outputs at `colortex0`..`colortex7` (<= 8 attachments / draw buffers). Never reference `colortex8`..`colortex15` in `DRAWBUFFERS`/`RENDERTARGETS`/shader targets.
- **GLSL version ceiling**: max `#version 410 core`; prefer `#version 330 core`. Never 420/430/440/450/460, never GLSL ES.
- **No tessellation unless declared**: tessellation shaders (`.tcs`/`.tes`) need `#extension GL_ARB_tessellation_shader` + `iris.features.required = TESSELLATION_SHADERS`; simplest is to avoid them entirely.
- **Texture units**: 16 fragment texture units; 3 are reserved for world programs (albedo/overlay/lightmap) and composite reserved set exists. Keep total active samplers per program <= 12, and never bind more than 13 custom textures at once.

Apple GLSL compiler / driver strictness (all cause compile/link errors or hangs):
- Core profile requires explicit conversions: `float x = 1;` is an error in 330 core (use `1.0`); no implicit int->float->double conversions; `uint` mixed with `int` needs explicit casts.
- Integer vertex/fragment interface variables (`in ivec2`, `out ivec2`, `in int`, `uint`) MUST be qualified `flat` in both vertex out and fragment in (or `smooth`/`noperspective` for floats only). Unqualified integer interpolation is a compile error.
- No legacy keywords/identifiers: `attribute`, `varying`, `texture2D`, `texture2DLod`, `texture3D`, `gl_FragColor`, `gl_FragData`, `gl_Vertex`, `gl_MultiTexCoord0`, `gl_Color`, `gl_Normal`, `gl_ModelViewMatrix`, `gl_ProjectionMatrix`, `gl_ModelViewProjectionMatrix`, `gl_NormalMatrix`, `gl_TexCoord`, `gl_Fog`, `ftransform()` inside `#version 330 core` / `410 core` files — especially in SODIUM-patch (terrain/shadow) and COMPOSITE-patch programs where Iris does NOT run the legacy rewriter in the CORE branch.
- No `layout(binding = N)` on samplers/images (GLSL 420+); sampler binding is by uniform name only. No `layout(location)` on vertex inputs in the gold style (Iris matches attributes by name `Position`,`UV0`,`a_Position`...); never assign your own attribute locations for `vaPosition`/`vaUV0` in core mode (renaming to Position/UV0 happens by identifier name).
- No reserved/illegal identifiers: anything starting `iris_`, `irisMain`, `moj_import` (patch-time exception); GLSL reserved words (`input output filter common partition active patch resource sample subroutine class union enum typedef template this packed goto inline noinline volatile public static extern external interface long short double half fixed unsigned superp sizeof cast namespace using`) as variable names.
- Do not declare `uniform mat4 projectionMatrix;` expecting camera projection in composite/final core programs (it is replaced by the fullscreen constant). Use `gbufferProjectionInverse` etc.
- Do not write to `gl_FragDepth` conditionally in a way that disables early-z for the whole pack unless intended; and remember `depthtex0` (post-translucent) vs `depthtex1` (no translucent) vs `depthtex2` (no hand) semantics.
- Avoid dynamic indexing into sampler arrays (`sampler2D s[N]` indexed by a non-constant) and very large constant arrays / unrolled loops > ~256 iterations — Apple's GLSL compiler is slow and can fail or hang. Prefer loops with constant small bounds; avoid `while(true)` without constant break.
- Every `#version` must be the first non-comment token of the program source file, exactly once; do not put `#version`/`#extension` in included files. `#extension` directives must appear before any non-preprocessor code.
- Preprocessor: `#include "/path"` is relative to `shaders/`; `#include "rel"` is relative to the current file. `#if`/`#ifdef`/`#elif`/`#else`/`#endif` supported. Macros available: `IS_IRIS`, `IRIS_VERSION`, `MC_VERSION`, `MC_GL_VERSION`, `MC_GLSL_VERSION`, `MC_OS_MAC`, `MC_OS_WINDOWS`, `MC_OS_LINUX`, `MC_GL_VENDOR_APPLE`, `MC_GL_RENDERER_APPLE`, `IRIS_HAS_CONNECTED_TEXTURES`, `DISTANT_HORIZONS` (if DH installed), plus `IRIS_FEATURE_<FLAG>` for declared features. Use `#ifdef MC_OS_MAC` to disable heavy/compat-sensitive code paths on macOS (the reference Complementary pack does this for colored lighting).
- Do not attempt to use OpenGL debug/KHR_debug features (`Iris.setDebug` logs that OpenGL debugging is unsupported on NeoForge / Apple).
- PNG custom textures: power-of-two, RGBA8/RGB8, <= 4096 px; avoid 1x1 textures with mipmapping.

---

## 8. Java reflection contract (verified from the JAR, matches docs/ref/iris/*.txt)

All classes are in `iris-neoforge-1.8.12+mc1.21.1.jar` (NeoForge 1.21.1, Mojmap names; `net.minecraft.client.Minecraft`, `net.minecraft.resources.ResourceLocation`). Use `Class.forName(...)` + `getMethod/getDeclaredMethod` as needed.

### 8.1 `net.irisshaders.iris.Iris` (public class, all members below verified)
Fields (public): `public static final String MODID = "iris"`; `public static final String MODNAME = "Iris"`; `public static final IrisLogging logger`; `public static NamespacedId lastDimension`; `public static boolean testing`.
Private static state (reflection-readable if needed): `shaderPackOptionQueue : Map<String,String>`, `backupVersionNumber = "1.21"`, `shaderpacksDirectory : Path`, `shaderpacksDirectoryManager`, `currentPack : ShaderPack`, `currentPackName : String`, `storedError : Optional<Exception>`, `initialized : boolean`, `pipelineManager : PipelineManager`, `irisConfig : IrisConfig`, `zipFileSystem`, `resetShaderPackOptions : boolean`, `IRIS_VERSION : String`, `updateChecker`, `fallback : boolean`, `loadShaderPackWhenPossible : boolean`.

Public methods (exact descriptors):
```
public static void onRenderSystemInit()
public static void duringRenderSystemInit()
public static void onLoadingComplete()
public static void handleKeybinds(net.minecraft.client.Minecraft)
public static boolean shouldActivateWireframe()
public static void toggleShaders(net.minecraft.client.Minecraft, boolean) throws java.io.IOException
public static void loadShaderpack()
public static void setDebug(boolean)
public static boolean isValidToShowPack(java.nio.file.Path)
public static boolean isValidShaderpack(java.nio.file.Path)
public static java.util.Map<java.lang.String,java.lang.String> getShaderPackOptionQueue()
public static void queueShaderPackOptionsFromProfile(net.irisshaders.iris.shaderpack.option.Profile)
public static void queueShaderPackOptionsFromProperties(java.util.Properties)
public static void queueDefaultShaderPackOptionValues()
public static void clearShaderPackOptionQueue()
public static void resetShaderPackOptionsOnNextReload()
public static boolean shouldResetShaderPackOptionsOnNextReload()
public static void reload() throws java.io.IOException
public static net.irisshaders.iris.shaderpack.materialmap.NamespacedId getCurrentDimension()
public static net.irisshaders.iris.pipeline.PipelineManager getPipelineManager()
public static java.util.Optional<java.lang.Exception> getStoredError()
public static java.util.Optional<net.irisshaders.iris.shaderpack.ShaderPack> getCurrentPack()
public static java.lang.String getCurrentPackName()
public static net.irisshaders.iris.config.IrisConfig getIrisConfig()
public static net.irisshaders.iris.UpdateChecker getUpdateChecker()
public static boolean isFallback()
public static java.lang.String getVersion()
public static java.lang.String getFormattedVersion()
public static java.lang.String getReleaseTarget()
public static java.lang.String getBackupVersionNumber()
public static java.nio.file.Path getShaderpacksDirectory()
public static net.irisshaders.iris.shaderpack.discovery.ShaderpackDirectoryManager getShaderpacksDirectoryManager()
public static boolean loadedIncompatiblePack()
public static boolean isPackInUseQuick()
public static void loadShaderpackWhenPossible()
public void onEarlyInitialize()
```
Useful reflective call patterns: `Iris.reload()` (re-reads iris.properties + reloads current pack; throws IOException), `Iris.loadShaderpack()` (loads pack named by `IrisConfig.getShaderPackName()`), `Iris.getStoredError()` (last load/pipeline exception), `Iris.getCurrentPack()` (present iff pack loaded), `Iris.isPackInUseQuick()` (fast "shaders active" probe), `Iris.toggleShaders(Minecraft, boolean)`.

### 8.2 `net.irisshaders.iris.config.IrisConfig` (public class)
Constructor: `public IrisConfig(java.nio.file.Path, java.nio.file.Path)` (path to `iris.properties`, path to excluded shaders file).
```
public void initialize() throws java.io.IOException
public boolean isInternal()
public java.util.Optional<java.lang.String> getShaderPackName()
public void setShaderPackName(java.lang.String)
public boolean areShadersEnabled()
public boolean areDebugOptionsEnabled()
public boolean shouldDisableUpdateMessage()
public void setDebugEnabled(boolean)
public void setShadersEnabled(boolean)
public void load() throws java.io.IOException
public void save() throws java.io.IOException
public boolean shouldAllowUnknownShaders()
public boolean shouldSkip(net.minecraft.resources.ResourceLocation)
public void setUnknown(boolean) throws java.io.IOException
```
Private fields: `propertiesPath : Path`, `excludedPath : Path`, `shaderPackName : String`, `enableShaders : boolean`, `allowUnknownShaders : boolean`, `enableDebugOptions : boolean`, `shadersToSkip : List<ResourceLocation>`, `disableUpdateMessage : boolean`, `static Gson GSON`. `getShaderPackName()` returns `Optional.empty()` for the internal/null pack; `setShadersEnabled(true/false)` only mutates in-memory state (caller persists with `save()`); `getIrisConfig()` is non-null only after Iris initializes.

### 8.3 `net.irisshaders.iris.api.v0.IrisApi` (public interface) and impls
```
public static net.irisshaders.iris.api.v0.IrisApi getInstance()
public abstract int getMinorApiRevision()
public abstract boolean isShaderPackInUse()
public abstract boolean isRenderingShadowPass()
public abstract java.lang.Object openMainIrisScreenObj(java.lang.Object /* Minecraft */)
public abstract java.lang.String getMainScreenLanguageKey()
public abstract net.irisshaders.iris.api.v0.IrisApiConfig getConfig()
public abstract net.irisshaders.iris.api.v0.IrisTextVertexSink createTextVertexSink(int, java.util.function.IntFunction<java.nio.ByteBuffer>)
public abstract float getSunPathRotation()
```
- Impl class: `net.irisshaders.iris.apiimpl.IrisApiV0Impl` with `public static final IrisApiV0Impl INSTANCE` and `private static final IrisApiV0ConfigImpl CONFIG`; `getInstance()` on the interface returns that singleton.
- Config interface `net.irisshaders.iris.api.v0.IrisApiConfig`:
```
public abstract boolean areShadersEnabled()
public abstract void setShadersEnabledAndApply(boolean)
```
- Config impl class: `net.irisshaders.iris.apiimpl.IrisApiV0ConfigImpl` (public no-arg constructor; `setShadersEnabledAndApply(true/false)` applies immediately, equivalent to toggling shaders).
- `IrisApi.getSunPathRotation()` returns the active pack's `sunPathRotation` float (0.0 when no pack).

---

## 9. Zero-error preflight checklist for generated packs

1. [ ] Every `.vsh`/`.fsh` line 1 = `#version 330 core` (or valid `#version 120` legacy with legacy built-ins only). No missing version, no `#version` in includes.
2. [ ] No identifier starts with `iris_`, `irisMain`, `moj_import`.
3. [ ] Core terrain/water/shadow use `va*` + `modelViewMatrix`/`projectionMatrix` + `texture()` + `out` + `layout(location)`; no legacy built-ins in SODIUM or COMPOSITE programs.
4. [ ] Core composite/deferred/final declare `in vec3 vaPosition; in vec2 vaUV0;` and do not treat `projectionMatrix`/`modelViewMatrix` as camera matrices.
5. [ ] Every fragment program that writes N>1 targets has `/* DRAWBUFFERS:012... */` (digits only, all in 0..7) or `/* RENDERTARGETS:0,1,... */` (no spaces around commas) matching its `layout(location = 0..N-1)` outputs (or `outColor/outColor1/...` names).
6. [ ] No target index > 7; no `colortex8..15` in code.
7. [ ] Fragment `in`/`out` integers are `flat`; float literals have decimal points; no implicit int->float.
8. [ ] No `.csh`, no `setup` compute, no `bufferObject.*`, no `image.*`; `iris.features.required` never lists `SSBO`, `CUSTOM_IMAGES`, or `COMPUTE_SHADERS` (hardware-false on GL 4.1). Per-buffer `blend.<prog>.<colortexN>` is legal on GL 4.1 but only used intentionally on colortex0..7.
9. [ ] Every custom texture line matches `texture.(setup|begin|shadowcomp|prepare|gbuffers|deferred|composite).<samplerName> = textures/<file>.png`, the file exists under `shaders/textures/`, is RGBA8/RGB8 PNG, and `uniform sampler2D <samplerName>;` is declared in the programs of that stage (including `final` for `composite` stage).
10. [ ] `size.buffer.*` values are `<int|float-with-dot> <int|float-with-dot>`; `scale.*` is 1–3 floats; `blend.*` has exactly 4 modes or `off`; `alphaTest.*` is `<FUNC> <float>` or `off`.
11. [ ] Const directives are single-line `const <type> <name> = <value>;` with supported type (int/float/bool/vec2/ivec3/vec4); format names come from `InternalTextureFormat` list; shadow constants sane (power-of-two resolution, shadowIntervalSize multiple of 2).
12. [ ] `block.properties` uses unique `block.<id>` keys (one line per id, `\\` continuation), vanilla 1.21.1 names only (short_grass, no pale_oak/wildflowers/leaf_litter/bush), `%tag` for tags, state predicates `name:prop=value`.
13. [ ] `world0/`, `world-1/`, `world1/` overrides contain complete `.vsh`+`.fsh` pairs; `dimension.properties` lines start with `dimension.`.
14. [ ] Total samplers per program <= ~12; no dynamic sampler array indexing; loops bounded by small constants.
15. [ ] Pack extracted folder name = `<name>` under `shaderpacks/` or zip `<name>.zip` containing `shaders/` at zip root; `shaders.properties` optional, `shaders/lang/en_US.lang` optional (option labels fall back to option names).
