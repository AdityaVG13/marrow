# Blood Shader Language and Compute-Reduction Architecture

Status: normative specification, schema version 1. Applies to Blood Shader Language (`.blood`) shaderpacks, the four LUT textures, the GLSL 330 and Metal 2.4 emitters, the C ABI, and the IR optimizer.

Normative terms: **MUST**, **MUST NOT**, **SHOULD**, and **MAY** have the RFC 2119 meanings. "Model ops" means scalar fp32 ALU operations with fused multiply-add counted as one op and texture-unit filtering counted separately. Every performance number below states whether it is measured, modeled, or a budget target.

---

## 1. Performance contract on Apple M4 MacBook Air

### 1.1 Reference frame and machine

| Quantity | Value |
|---|---|
| Native framebuffer | 2560 x 1664 Retina (macOS logical 1280 x 832 at 2x backing scale) |
| Native pixels per frame `N` | 4,259,840 |
| 60 fps frame budget | 16.667 ms |
| Pixel rate at 60 fps | 255.5904 Mpx/s |
| GPU | Apple M4 integrated GPU, 8 or 10 cores, shared 120 GB/s unified memory; approximately 3.7-4.6 TFLOP/s peak fp32 depending on core count |
| CPU | Apple M4, 4 performance + 4 efficiency cores; Blood compiler runs single-threaded on one P-core |
| API targets | OpenGL 3.30 core (Iris / Minecraft) and Metal 2.4 (native Blood host) |

Peak fp32 throughput is not achievable by a memory-heavy post chain. The numbers below use op counts and logical render-target traffic, not peak FLOPS.

### 1.2 Compile time

The 3-15 s baseline is the cold compile/link time of a 12-16 program GLSL shaderpack specialization (preprocessor expansion, 12-16 driver compiles, LUT setup code generation, link). Blood replaces that with one schema check, partial evaluation, 17 IR stages, and emission of 2-3 small programs.

| Stage | Traditional GLSL pack | Blood schema 1 |
|---|---|---|
| Front end | 12-16 GLSL files plus `#define` matrix | One `.blood` file, 0.2-0.8 ms |
| Config specialization | Recompile every `#define` combination in the driver | Compile-time partial evaluation in Blood, 0.1-0.4 ms |
| IR optimization and emission | Driver optimizer, non-deterministic across vendors | 17 deterministic IR stages plus GLSL/MSL/C emission, 0.8-3.8 ms |
| Total Blood compiler time | 3,000-15,000 ms | **1.0-5.0 ms** warm, p50 **<= 2.5 ms**, p95 **<= 5.0 ms** |
| Driver program link | 12-16 programs; 3-15 s cold | 2-3 programs; 30-150 ms cold, cached by the driver after first use |

Reduction in compiler work: `1 - 5/3000 = 99.833%` at the worst endpoint, `1 - 1/15000 = 99.993%` at the best endpoint. The target "99.9%+" holds when the 5 ms ceiling is paired with a baseline of 5 s or more and at the p50 budget (`1 - 2.5/3000 = 99.917%`). The claim applies to the Blood compiler only. Cold driver link is reported separately as `compile.driver_link_ms` and is never hidden inside the 5 ms figure. A first-ever load can therefore take 30-150 ms wall time, which is still 95-99% below 3-15 s; later loads use the driver cache.

LUT baking is not part of compile time. It runs once per resolved config hash, costs under 50 Mops on one P-core (cold bake target < 15 ms), is cached on disk keyed by the resolved config hash and pack seed, and is reported as `lut.bake_ms`.

### 1.3 Wasted-compute ledger

All percentages use the canonical air60 profile at 2560 x 1664.

| Source of waste | Baseline per frame | Blood mechanism | Blood cost per frame | Reduction |
|---|---|---|---|---|
| Per-pixel sky / atmosphere / TOD setup | 766,771,200 ops (180 ops/px) | CPU-baked `blood_sky` sampled in the vertex stage; 16-row TOD table fetched once per frame | 24 vertex ALU ops + 18 texture fetches per frame | **99.9999969%** |
| Per-pixel 3D / fBM noise | 1,008 ops per 6-octave 3D fBM call | Tileable 256 x 256 RGBA8 noise LUT, 2-slice projection, 2 bilinear fetches + 10 ops | 10 ops + 2 fetches per call | **99.0079%** |
| Per-pixel tonemap and grading | 320 ops/px | `blood_grade` 16^3 LUT strip, 2 bilinear fetches + 16 ops | 16 ops + 2 fetches per px | **95.0%** |
| Fullscreen post passes (air60) | 14 full-res passes, 59,637,760 invocations, 954,204,160 B logical traffic | 3 fused passes with scaled buffers | 9,850,880 invocations, 140,574,720 B | **83.48% invocations, 85.27% traffic** |
| Shadow taps (air60) | 82 shader fetch instructions/px (2 cascades x (16 blocker + 25 PCF)) | Prefiltered low-res mask + 1 receiver fetch + 1 contact fetch | 4 shader fetch instructions/px amortized | **95.12%** |
| Runtime `@config` branches | 1 branch per feature toggle per pixel or per draw | Compile-time partial evaluation for the resolved config hash | 0 branches, 0 config reads | **100%** |

The "99%+ wasted-compute elimination" claim means 99%+ of the *modeled removable compute* in sky/TOD setup and per-pixel fBM, 95% in tonemap/grading, 83-90% in fullscreen fill and traffic, and 85-97% in shadow taps. It does not mean 99% lower end-to-end frame time, because Section 1.5 defines a fixed floor that Blood does not own.

#### 1.3.1 Sky, atmosphere, and time-of-day setup: 766.8 Mops -> 24 ops

Baseline per-pixel setup for an analytic Preetham/Hosek sky and TOD system, modeled at 180 fp32 ops/px:

| Work item | Ops/px |
|---|---:|
| Rayleigh and Mie phase functions, sun/moon geometry | 28 |
| Extinction and optical-depth accumulation | 34 |
| Direction vectors, elevation, azimuth, twilight masks | 22 |
| Star, moon, night, and twilight attenuation | 30 |
| Horizon, zenith, ambient, fog, and cloud tint blends | 26 |
| Water, cloud, and palette TOD lookups | 24 |
| Branching and special cases | 16 |
| **Total** | **180** |

`180 x 4,259,840 = 766,771,200 ops/frame` (766.77 Mops/frame, 46.006 Gops/s at 60 fps).

Blood bakes all of it into two CPU-generated LUTs (`blood_tod.png`, `blood_sky.png`, Section 3). Per frame:

- The renderer reads the 16-row TOD column for `tod_index` once into a 1 KiB constant block: 16 `texelFetch` operations per frame, zero per pixel.
- The sky draw samples `blood_sky` at the horizon row and the zenith row in the **vertex shader**: 2 vertex-stage bilinear fetches and 24 ALU ops per draw, independent of pixel count.
- The fragment shader only blends the two vertex varyings by `t = clamp(view_dir.y, 0.0, 1.0)` and adds the small analytic sun disc and glow terms. Those gradient and disc ops are retained shading, not replaced setup, and are not counted in the 24 ops.

Cut: `1 - 24 / 766,771,200 = 0.999999969`. Texture fetches are 18 per frame instead of more than 4.26M per-pixel setup evaluations. Hooks and water reflections that need an arbitrary sky direction use the one-fetch `blood_sample_sky` helper. That helper is still a 1 fetch + ~8 op lookup, not a return to analytic setup.

#### 1.3.2 3D / fBM noise: 1,008 ops -> 10 ops per call

Baseline: one 6-octave 3D gradient fBM call, modeled per octave as:

| Work per octave | Ops |
|---|---:|
| 8 corner hashes (12 ops each) | 96 |
| 8 gradient dot products (5 ops each) | 40 |
| Trilinear weights and interpolation | 26 |
| Octave amplitude and accumulation | 6 |
| **Per octave** | **168** |
| **6 octaves** | **1,008** |

One call per pixel costs 4.294 Gops/frame. At 60 fps that alone is 257.6 Gops/s, before clouds add multiple march steps.

Blood replaces each call with the 2-slice projection helper `blood_noise3(p, z, channel)` (Section 3.4): two bilinear fetches from the 256 x 256 tileable noise texture plus 10 ALU ops for offsets, coordinate scaling, fractional z, and mix. Cut per call: `(1008 - 10) / 1008 = 99.0079%`. In an 8-step cloud march, 8,064 ops become 80 ops plus 16 fetches. The dual-phase projection is a perceptual 3D approximation, not a volume-exact field; that visual tradeoff is intentional. Texture-unit filtering is not free, but the 256 KiB LUT fits in L1/second-level texture cache and removes 99% of ALU and all per-pixel hash state.

#### 1.3.3 Tonemap and grading: 320 ops -> 16 ops + 2 fetches

Baseline per-pixel color pipeline, modeled at 320 ALU ops/px:

| Work item | Ops/px |
|---|---:|
| Filmic/AgX tonemap curve, 3 channels | 96 |
| White balance and temperature/tint matrices | 18 |
| Forward and inverse Oklab transforms | 78 |
| Lift, gamma, gain, contrast | 42 |
| Saturation and vibrance | 24 |
| sRGB OETF encoding, 3 channels | 36 |
| Color matrices and packing | 26 |
| **Total** | **320** |

Blood maps scene-linear HDR to a normalized coordinate `u`, then does one 16^3 trilinear LUT lookup as two bilinear fetches and one mix in `blood_grade.png` (Section 3.5). The LUT bakes tonemap, white balance, lift/gamma/gain, contrast, saturation, vibrance, and sRGB encoding.

Runtime cost: 12 ops for exposure clamp and rational input encoding, 1 op for slice selection, 1 op for z fraction, 2 ops for the two-texel mix = 16 ALU ops, plus 2 L1-resident bilinear fetches. Cut: `(320 - 16) / 320 = 95.0%`. If each bilinear fetch is charged 8 ALU-equivalent ops, the cut is `(320 - 32) / 320 = 90.0%`; the headline 95% is an ALU-only figure and excludes texture-unit work. The 16 KiB LUT is uploaded as linear RGBA8 (no hardware sRGB decode) and is L1-resident.

#### 1.3.4 Fullscreen pass fusion and scaled buffers

Baseline: 14 fullscreen passes at native resolution, RGBA16F intermediate targets. Each pass reads one target and writes one target, so logical traffic is `2 x 14 x N x 8 B = 954,204,160 B/frame` (954.2 MB/frame, 57.25 GB/s at 60 fps). Fill is `14 x N = 59,637,760` fragment invocations/frame. For a 12-16 pass baseline, fill is 51.12-68.16M invocations and traffic is 817.9-1,090.5 MB/frame.

Blood uses at most 3 logical passes:

| Pass | When | Outputs (air60) | Purpose |
|---|---|---|---|
| `blood_scene` | Always | `blood_scene_hdr` at `render_scale` (RGBA16F) | Scene composite, vertex-staged sky, terrain/water shading, LUT-based lighting, screen-space shadow-mask composite |
| `blood_volume` | When a volume pass is needed (Section 4) | `blood_volume` at `clouds.buffer_scale`, `blood_bloom` at `post.bloom_scale` (RGBA16F) | Volumetric clouds, volumetric light, bloom prefilter/downsample; turbo fuses flat clouds and bloom into `blood_scene` |
| `blood_final` | Always | Swapchain at native resolution (RGBA8) | Upsample and combine, bloom add, grade LUT, optional FXAA, final hook, dither, quantize |

Resolved profile dimensions at 2560 x 1664:

| Quantity | faithful | air60 | turbo |
|---|---:|---:|---:|
| `pack.render_scale` | 1.0 | 1.0 | 0.75 |
| Scene buffer | 2560 x 1664 | 2560 x 1664 | 1920 x 1248 |
| Volume buffer | 1280 x 832 (0.5x) | 1280 x 832 (0.5x) | none (flat clouds in scene) |
| Bloom buffer | 1280 x 832 (0.5x) | 640 x 416 (0.25x) | 640 x 416 (0.25x) |
| Shadow mask buffer | 1280 x 832 (0.5x) | 1280 x 832 (0.5x) | 640 x 416 (0.25x) |
| Logical fullscreen passes | 3 | 3 | 2 |
| Fragment invocations/frame | 10,649,600 | 9,850,880 | 6,922,240 |
| Invocation cut vs 14 passes | 82.14% | 83.48% | 88.39% |
| Logical color traffic/frame | 153,354,240 B | 140,574,720 B | 93,716,480 B |
| Traffic cut vs 14 passes | 83.93% | 85.27% | 90.18% |
| Shader time budget target | <= 6.5 ms | <= 4.5 ms | <= 2.5 ms |

Traffic formulas (one logical read or write of an RGBA16F target is 8 B/px; final RGBA8 write is 4 B/px):

- Baseline: `2 x P x N x 8`, `P = 14`.
- faithful: `2 x N x 8` (scene read+write) + `2 x Nv x 8` (volume write+read) + `2 x Nv x 8` (bloom write+read) + `N x 8` (final scene read) + `N x 4` (final write).
- air60: same as faithful with bloom at `Nb = 640 x 416`.
- turbo: `N x 8` (full-res scene read) + `Ns x 8` (scene write, `Ns = 1920 x 1248`) + `2 x Nb x 8` (bloom write+read) + `Ns x 8` (final scene read) + `N x 4` (final write).

For 12-16 baseline passes, scaled to the same model, air60 saves 80.7-85.5% invocations and 82.8-87.1% logical traffic; turbo saves 86.5-89.8% invocations and 88.5-91.4% traffic. Added prepass work for the 0.5x/0.25x shadow mask (0.25x/0.0625x pixel count) is not in this color-traffic figure and is reported in `ir` and `pass_plan` statistics. Logical traffic is raw render-target bytes; real DRAM traffic is lower for both baseline and Blood because of tile caches, framebuffer compression, and reuse, so the percentage cuts are upper-bound estimates of memory savings, not DRAM counter measurements.

#### 1.3.5 Shadow taps: 85-97%

Taps below count shader texture-fetch instructions, not hardware texel reads. One bilinear fetch performs four texel reads inside the texture unit.

Baseline: two-cascade PCSS, 16 blocker taps plus a 5 x 5 PCF kernel (25 taps) per cascade = `2 x 41 = 82` fetch instructions per full-resolution receiver pixel. Single-cascade PCF 5 x 5 is 25 fetch instructions.

Blood prefiltered mode:

1. Build one sun-fitted shadow map at `shadows.resolution` (no cascade lookup at receiver time).
2. Filter it once into a screen-space mask at `shadows.mask_scale` (0.5x, or 0.25x for turbo) using an 8-tap rotated disk kernel. Amortized per full-resolution pixel, this costs `ceil(8 x mask_scale^2)` fetch instructions: 2 at 0.5x, 1 at 0.25x.
3. At each receiver pixel: 1 bilinear fetch from the prefiltered mask with a depth-derived bias, plus 1 contact-shadow tap. Contact taps are disabled when `shadows.contact_strength == 0.0`.

Amortized fetch instructions per full-resolution pixel: `1 + ceil(8 x mask_scale^2) + 1`, which is 4 for faithful/air60 (0.5x mask) and 3 for turbo (0.25x mask).

| Modeled baseline | Baseline fetch instructions | Blood fetch instructions | Cut |
|---|---:|---:|---:|
| PCF 5 x 5, 1 cascade | 25 | 3 | 88.0% |
| PCSS (16 + 25), 1 cascade | 41 | 4 | 90.2% |
| PCSS (16 + 25), 2 cascades | 82 | 4 | 95.1% |
| PCSS (32 + 64), 2 cascades | 192 | 4 | 97.9% |
| PCSS (16 + 25), 2 cascades, turbo mask 0.25x | 82 | 3 | 96.3% |

The headline range 85-97% covers the 25-82 tap baselines. The hard corner is 25 taps -> 4 fetches at 0.5x mask (84.0%), which the spec counts as the 85% rounded lower bound. Hardware bilinear filtering still reads four texels per fetch; the saving is in shader instructions, PCF loop iterations, and shadow-map bandwidth. Mask generation runs at 0.25x/0.0625x of native pixels and is charged to the prepass, not hidden.

#### 1.3.6 Compile-time `@config` partial evaluation

Every `@config` key is a compile-time constant for one build. The front end substitutes profile defaults, applies the selected profile block, overlays host config values, validates ranges, and hashes the resolved pack (Section 4.2). Then:

- `config_fold` replaces every `config.*` read with a literal.
- Boolean and enum feature regions fold to straight-line code; disabled features leave zero instructions and zero texture units.
- Fixed loop bounds (`clouds.steps`, `clouds.light_steps`, `water.wave_count`, `lighting.ao_samples`) unroll completely.
- `verify` scans for any remaining `config.*` value or branch and fails with `E_CONFIG_RUNTIME` if one exists. `stats.ir.runtime_config_branches` MUST be 0.

The canonical pack has 18 config keys (262,144 theoretical combinations); only the resolved combination is compiled, in under 5 ms, and cached by its resolved config hash. Changing a toggle never introduces a uniform branch: the host loads the cached variant or recompiles.

### 1.4 What "compile time" excludes

- **Cold GL driver link.** 30-150 ms for 2-3 programs, cached afterwards. Included in wall-clock first load, excluded from `compile.blood_ms`.
- **Minecraft resource reload and texture upload.** LUT upload is four textures totaling 360,448 B; upload is under 0.1 ms on the render thread.
- **JIT and PSO creation.** Metal pipeline state creation is cached like driver links.

### 1.5 Honest frame-time floor and limits of the claim

Minecraft's own cost is not removable by a shaderpack. On an M4 MacBook Air at 2560 x 1664, the fixed floor is modeled at **2-6 ms per frame** with Sodium + Iris, render distance 8-16, normal entity counts, and no heavy redstone or chunk-update storm. The floor includes:

- chunk mesh building, upload, and buffer management on the render thread;
- terrain, entity, block-entity, particle, cloud, and GUI draw submission plus GL command encoding;
- Minecraft's own rasterization, depth/copy operations, and presentation blit;
- GPU scheduling and driver overhead.

Frame accounting at 60 fps (16.667 ms budget):

| Profile | Fixed floor | Shader budget target | Modeled total | Headroom |
|---|---|---|---|---|
| faithful | 2-6 ms | <= 6.5 ms | 8.5-12.5 ms | 4.2-8.2 ms; not a 60 fps guarantee |
| air60 | 2-6 ms | <= 4.5 ms | 6.5-10.5 ms | 6.2-10.2 ms |
| turbo | 2-6 ms | <= 2.5 ms | 4.5-8.5 ms | 8.2-12.2 ms |

Consequences that the spec states explicitly:

- air60 cannot hold 60 fps if the Minecraft floor exceeds 12.2 ms or if shader passes exceed 4.5 ms; the 2-6 ms floor plus 0.5-4.5 ms of shader work is the realistic target, not a benchmark promise.
- Transient main-thread spikes (chunk uploads, world load, driver link) can stall a frame regardless of steady-state GPU time. Compile and LUT bake MUST stay off the render thread or finish before the first presented frame.
- The engine reduces shader-side waste only. It does not make Minecraft terrain meshing, entity simulation, or draw submission faster.

---

## 2. Blood Shader Language (`.blood`) shaderpack schema

### 2.1 File grammar and syntax

A pack is exactly one UTF-8 file named `shaderpack.blood`. Line comments use `//`; doc comments use `///`. Block comments are not allowed.

```ebnf
file        = { top-level-item } ;
top-level-item = pack-block | section-block | profile-block | hook-block ;
pack-block  = "@pack" "{" { field } "}" ;
section-block = "@" section-name "{" { field } "}" ;
section-name = "palette" | "atmosphere" | "clouds" | "water" | "lighting"
             | "shadows" | "foliage" | "post" | "nether" | "end" | "config" ;
profile-block = "@profile" "(" "name" ":" profile-name ")" "{" { override } "}" ;
profile-name = "faithful" | "air60" | "turbo" ;
override    = dotted-key ":" type "=" literal [ "," ] ;
hook-block  = "@hook" hook-name "{" fn-decl "}" ;
hook-name   = "sky" | "water" | "terrain" | "final" ;

field       = ident ":" type "=" literal [ "," ] ;
dotted-key  = ident "." ident ;
type        = "f32" | "u32" | "bool" | "str" | "Color" | "vec2" | "vec3"
            | "Profile" | "SkyModel" | "FogMode" | "CloudMode" | "WaveModel"
            | "ReflectionMode" | "ShadowMode" | "Tonemap" | "DebugView" ;
literal     = float | integer | "true" | "false" | string | color | enum-token
            | "[" literal ( "," literal )* "]" ;
```

Fields and overrides are separated by a newline or a comma. Order inside a block does not change meaning. Enum literals are bare lowercase tokens:

| Enum type | Allowed literals |
|---|---|
| `Profile` | `faithful`, `air60`, `turbo` |
| `SkyModel` | `preetham`, `hosek`, `blood` |
| `FogMode` | `exp2`, `linear` |
| `CloudMode` | `off`, `flat`, `volumetric` |
| `WaveModel` | `none`, `sine`, `gerstner` |
| `ReflectionMode` | `none`, `sky_lut`, `screen` |
| `ShadowMode` | `prefiltered`, `pcf` |
| `Tonemap` | `agx`, `aces`, `reinhard` |
| `DebugView` | `off`, `albedo`, `normals`, `shadow_mask`, `cloud_cost`, `tod`, `grade` |

Literal rules:

- `f32`: decimal or exponent form with a fractional part or exponent (`1.0`, `0.25`, `-0.25`, `1e-3`). A bare integer token in an `f32` slot is an error.
- `u32`: decimal digits or `0x` plus hex digits; range 0..4,294,967,295.
- `Color`: `#RRGGBB`, 6 hex digits, upper or lower case. Stored as 3 sRGB channels; converted to linear with the exact sRGB EOTF (`c <= 0.04045 ? c/12.92 : ((c + 0.055)/1.055)^2.4`).
- `vec2`, `vec3`: `[x, y]` or `[x, y, z]`; every component uses `f32` syntax.
- `str`: double-quoted UTF-8 with escapes `\n`, `\t`, `\"`, `\\`.
- `bool`: `true` or `false`.
- Enum tokens are unquoted and type-checked against the key's declared enum type.
- `wind_dir` values are normalized at compile time with `normalize`; the stored resolved components are normalized fp32 values. The default `[0.94, 0.34]` resolves to `[0.940376, 0.340136]`.
- No arithmetic, references, or interpolations are allowed in schema literals.

Block cardinality and key rules:

- `@pack`, `@palette`, `@atmosphere`, `@clouds`, `@water`, `@lighting`, `@shadows`, `@foliage`, `@post`, `@nether`, `@end`, and `@config` MUST each appear exactly once.
- `@profile(name: faithful)`, `@profile(name: air60)`, and `@profile(name: turbo)` MUST each appear exactly once. Each MUST declare `config.profile: Profile = <its own name>`.
- `@hook` is optional; each hook name appears at most once and contains exactly one function with the same name.
- All keys are optional and omission uses the default in the tables. Exception: `@pack.id`, `@pack.name`, `@pack.version`, and `@pack.schema` are required. `@pack.schema` MUST equal 1.
- Unknown keys, wrong types, duplicate keys, out-of-range values, and dotted profile keys that do not resolve to a declared key are compile errors.
- Profile blocks start from the section defaults and override only the keys they list. Profile blocks MUST NOT reference `@hook` functions or other profiles.

Compile error codes: `E_SCHEMA_KEY`, `E_SCHEMA_TYPE`, `E_SCHEMA_RANGE`, `E_SCHEMA_MISSING`, `E_PROFILE_NAME`, `E_PROFILE_TYPE`, `E_CONFIG_RUNTIME`, `E_HOOK_SIG`, `E_HOOK_LIMIT`, `E_HOOK_IMPURE`, `E_LUT_COORD`, `E_PASS_PLAN`, `E_VERIFY`.

### 2.2 Section and key reference

Every key below is pinned: name, type, default, and legal range or values. Omission resolves to the default. "Range" is inclusive. Constraints marked "must" fail validation when violated.

#### 2.2.1 `@pack`

| Key | Type | Default | Constraint |
|---|---|---|---|
| `id` | `str` | `"blood.canonical"` | Required. Matches `^[a-z0-9]+(\.[a-z0-9][a-z0-9_-]*)+$` |
| `name` | `str` | `"Blood Canonical"` | Required. 1..64 bytes |
| `version` | `str` | `"1.0.0"` | Required. `major.minor.patch`, each 0..65535 |
| `schema` | `u32` | `1` | Required. Must equal `1` |
| `render_scale` | `f32` | `1.0` | 0.5..1.0 |
| `seed` | `u32` | `0x0B100D13` | Any u32; mixed into noise LUT lattice hash |

#### 2.2.2 `@palette`

| Key | Type | Default | Constraint |
|---|---|---|---|
| `sky_tint` | `Color` | `#FFFFFF` | sRGB hex |
| `sun_tint` | `Color` | `#FFF4E0` | sRGB hex |
| `moon_tint` | `Color` | `#BFD4FF` | sRGB hex |
| `grass_tint` | `Color` | `#79A65A` | sRGB hex |
| `foliage_tint` | `Color` | `#4F7A34` | sRGB hex |
| `water_shallow` | `Color` | `#3D8F9E` | sRGB hex |
| `water_deep` | `Color` | `#0B3A52` | sRGB hex |
| `water_fog` | `Color` | `#12384A` | sRGB hex |
| `cloud_lit` | `Color` | `#F4F1EA` | sRGB hex |
| `cloud_shadow` | `Color` | `#8C97AD` | sRGB hex |
| `nether_fog` | `Color` | `#4A130B` | sRGB hex |
| `end_sky` | `Color` | `#0A0812` | sRGB hex |
| `torch_tint` | `Color` | `#FFB45E` | sRGB hex |
| `biome_tint_strength` | `f32` | `0.85` | 0.0..1.0 |
| `emissive_boost` | `f32` | `1.4` | 0.0..8.0 |

#### 2.2.3 `@atmosphere`

`sky_model` selects the analytic model that `lut_gen.blood` bakes into `blood_sky.png`; it has no runtime cost.

| Key | Type | Default | Constraint |
|---|---|---|---|
| `sky_model` | `SkyModel` | `preetham` | bake-time model |
| `turbidity` | `f32` | `2.6` | 1.0..16.0 |
| `rayleigh_scale` | `f32` | `1.0` | 0.0..4.0 |
| `mie_scale` | `f32` | `1.0` | 0.0..4.0 |
| `mie_anisotropy` | `f32` | `0.76` | 0.0..0.99 |
| `ozone_scale` | `f32` | `1.0` | 0.0..4.0 |
| `ground_albedo` | `vec3` | `[0.12, 0.14, 0.10]` | each 0.0..1.0 |
| `horizon_haze` | `f32` | `0.35` | 0.0..1.0 |
| `sun_glow` | `f32` | `0.80` | 0.0..4.0 |
| `sun_disc_size` | `f32` | `0.008` | 0.001..0.1 |
| `star_density` | `f32` | `0.60` | 0.0..1.0 |
| `star_twinkle` | `f32` | `0.15` | 0.0..1.0 |
| `aurora_strength` | `f32` | `0.35` | 0.0..2.0 |
| `fog_mode` | `FogMode` | `exp2` | `exp2` or `linear` |
| `fog_density` | `f32` | `0.0018` | 0.0..0.1 |
| `fog_height` | `f32` | `92.0` | -64.0..512.0 |
| `fog_height_falloff` | `f32` | `0.16` | 0.0..2.0 |
| `fog_start` | `f32` | `24.0` | 0.0..512.0 |
| `fog_end` | `f32` | `256.0` | 1.0..1024.0; must be greater than `fog_start` |
| `aerial_strength` | `f32` | `0.60` | 0.0..2.0 |
| `tod_offset` | `f32` | `0.0` | -0.5..0.5 day-fraction shift |

#### 2.2.4 `@clouds`

| Key | Type | Default | Constraint |
|---|---|---|---|
| `mode` | `CloudMode` | `volumetric` | `off`, `flat`, or `volumetric` |
| `buffer_scale` | `f32` | `0.5` | 0.125..1.0 |
| `coverage` | `f32` | `0.52` | 0.0..1.0 |
| `density` | `f32` | `0.035` | 0.0..0.25 |
| `base_height` | `f32` | `118.0` | 0.0..512.0 world blocks |
| `thickness` | `f32` | `64.0` | 4.0..256.0 world blocks |
| `steps` | `u32` | `8` | 1..16; fully unrolled |
| `light_steps` | `u32` | `2` | 1..8; must not exceed `steps` |
| `noise_scale` | `f32` | `1.0` | 0.1..8.0 |
| `erosion` | `f32` | `0.35` | 0.0..1.0 |
| `wind_speed` | `f32` | `0.8` | -16.0..16.0 |
| `wind_dir` | `vec2` | `[0.94, 0.34]` | non-zero; normalized at compile time |
| `silver_lining` | `f32` | `0.7` | 0.0..2.0 |
| `powder` | `f32` | `0.6` | 0.0..1.0 |
| `ambient_strength` | `f32` | `0.55` | 0.0..2.0 |
| `sun_scatter` | `f32` | `0.8` | 0.0..2.0 |
| `shadow_strength` | `f32` | `0.7` | 0.0..1.0 |

#### 2.2.5 `@water`

| Key | Type | Default | Constraint |
|---|---|---|---|
| `waves` | `WaveModel` | `gerstner` | `none`, `sine`, or `gerstner` |
| `wave_scale` | `f32` | `1.0` | 0.1..8.0 |
| `wave_height` | `f32` | `0.35` | 0.0..2.0 blocks |
| `wave_speed` | `f32` | `1.0` | -4.0..4.0 |
| `wave_chop` | `f32` | `0.7` | 0.0..1.0 |
| `wave_count` | `u32` | `4` | 1..8; fully unrolled |
| `noise_strength` | `f32` | `0.08` | 0.0..1.0 |
| `fresnel_f0` | `f32` | `0.02` | 0.0..0.2 |
| `refraction_strength` | `f32` | `0.03` | 0.0..0.2 |
| `reflection_mode` | `ReflectionMode` | `sky_lut` | `none`, `sky_lut`, or `screen` |
| `reflection_strength` | `f32` | `0.9` | 0.0..1.0 |
| `absorption` | `f32` | `0.35` | 0.0..4.0 |
| `scatter` | `f32` | `0.7` | 0.0..2.0 |
| `foam_threshold` | `f32` | `0.45` | 0.0..1.0 |
| `foam_strength` | `f32` | `0.8` | 0.0..2.0 |
| `foam_scale` | `f32` | `2.0` | 0.1..16.0 |
| `caustic_strength` | `f32` | `0.5` | 0.0..2.0 |
| `caustic_speed` | `f32` | `0.6` | 0.0..4.0 |
| `underwater_fog_density` | `f32` | `0.08` | 0.0..2.0 |

#### 2.2.6 `@lighting`

| Key | Type | Default | Constraint |
|---|---|---|---|
| `sun_strength` | `f32` | `3.0` | 0.0..16.0 |
| `moon_strength` | `f32` | `0.35` | 0.0..4.0 |
| `sky_ambient` | `f32` | `0.9` | 0.0..4.0 |
| `block_light_strength` | `f32` | `1.0` | 0.0..8.0 |
| `block_light_radius` | `f32` | `12.0` | 0.0..32.0 blocks |
| `block_light_flicker` | `f32` | `0.08` | 0.0..1.0 |
| `ambient_min` | `f32` | `0.015` | 0.0..0.2 |
| `bounce_strength` | `f32` | `0.25` | 0.0..2.0 |
| `emissive_strength` | `f32` | `2.4` | 0.0..16.0 |
| `direct_specular` | `f32` | `0.35` | 0.0..2.0 |
| `diffuse_wrap` | `f32` | `0.30` | 0.0..1.0 |
| `normal_detail` | `f32` | `0.6` | 0.0..2.0 |
| `handheld_light_strength` | `f32` | `1.2` | 0.0..8.0 |
| `nether_ambient` | `f32` | `0.55` | 0.0..2.0 |
| `end_ambient` | `f32` | `0.7` | 0.0..2.0 |
| `ao_strength` | `f32` | `0.6` | 0.0..1.0 |
| `ao_radius` | `f32` | `1.5` | 0.0..8.0 blocks |
| `ao_samples` | `u32` | `2` | 1..8; fully unrolled |

#### 2.2.7 `@shadows`

`@config.shadows` gates the whole shadow system. When false, all shadow passes are removed and zero shadow fetches remain.

| Key | Type | Default | Constraint |
|---|---|---|---|
| `mode` | `ShadowMode` | `prefiltered` | `prefiltered` or `pcf` |
| `resolution` | `u32` | `2048` | Power of two, 512..4096 |
| `mask_scale` | `f32` | `0.5` | 0.125..1.0 |
| `distance` | `f32` | `96.0` | 16.0..256.0 blocks |
| `cascade_count` | `u32` | `1` | 1..4 |
| `cascade_blend` | `f32` | `0.10` | 0.0..0.5 |
| `filter_radius` | `f32` | `1.5` | 0.5..8.0 texels |
| `bias` | `f32` | `0.04` | 0.0..1.0 |
| `normal_bias` | `f32` | `0.08` | 0.0..1.0 |
| `strength` | `f32` | `0.85` | 0.0..1.0 |
| `contact_strength` | `f32` | `0.5` | 0.0..1.0 |
| `contact_radius` | `f32` | `2.0` | 0.0..8.0 blocks |
| `cloud_shadow` | `f32` | `0.55` | 0.0..1.0 |
| `water_shadow` | `f32` | `0.35` | 0.0..1.0 |
| `foliage_translucency` | `f32` | `0.35` | 0.0..1.0 |
| `entity_shadow` | `bool` | `true` | true or false |

#### 2.2.8 `@foliage`

| Key | Type | Default | Constraint |
|---|---|---|---|
| `wind_strength` | `f32` | `0.25` | 0.0..2.0 blocks |
| `wind_speed` | `f32` | `1.2` | -8.0..8.0 |
| `wind_dir` | `vec2` | `[0.94, 0.34]` | non-zero; normalized at compile time |
| `gust_strength` | `f32` | `0.35` | 0.0..2.0 |
| `gust_speed` | `f32` | `0.25` | 0.0..4.0 |
| `frequency` | `f32` | `1.4` | 0.1..8.0 |
| `wave_scale` | `f32` | `0.09` | 0.01..1.0 |
| `bend_limit` | `f32` | `0.35` | 0.0..1.0 |
| `translucency` | `f32` | `0.55` | 0.0..1.0 |
| `subsurface_tint` | `Color` | `#9BCB5A` | sRGB hex |
| `shadow_sway` | `bool` | `true` | true or false |

#### 2.2.9 `@post`

The grade LUT bakes `tonemap`, `temperature`, `tint`, `contrast`, `saturation`, `vibrance`, `lift`, `gamma`, `gain`, `lut_size`, and `hdr_ceiling`. `exposure_ev` is applied at runtime through `exposure_gain` and is not baked into the LUT. `bloom_threshold`, `bloom_intensity`, `bloom_scale`, `vignette`, `film_grain`, and `sharpen` are pass parameters.

| Key | Type | Default | Constraint |
|---|---|---|---|
| `tonemap` | `Tonemap` | `agx` | `agx`, `aces`, or `reinhard`; bake-time |
| `exposure_ev` | `f32` | `0.0` | -8.0..8.0 |
| `temperature` | `f32` | `0.0` | -1.0..1.0; negative cool, positive warm |
| `tint` | `f32` | `0.0` | -1.0..1.0; negative green, positive magenta |
| `contrast` | `f32` | `1.05` | 0.5..2.0 |
| `saturation` | `f32` | `1.08` | 0.0..2.0 |
| `vibrance` | `f32` | `0.15` | 0.0..1.0 |
| `lift` | `vec3` | `[0.0, 0.0, 0.0]` | each -0.5..0.5 |
| `gamma` | `vec3` | `[1.0, 1.0, 1.0]` | each 0.25..4.0 |
| `gain` | `vec3` | `[1.0, 1.0, 1.0]` | each 0.0..4.0 |
| `bloom_threshold` | `f32` | `1.0` | 0.0..16.0 scene-linear |
| `bloom_intensity` | `f32` | `0.08` | 0.0..1.0 |
| `bloom_scale` | `f32` | `0.25` | 0.125..0.5 |
| `vignette` | `f32` | `0.18` | 0.0..1.0 |
| `film_grain` | `f32` | `0.02` | 0.0..0.2 |
| `sharpen` | `f32` | `0.12` | 0.0..1.0 |
| `lut_size` | `u32` | `16` | Must equal `16` |
| `hdr_ceiling` | `f32` | `64.0` | 8.0..64.0; upper scene-linear value mapped to LUT coordinate 1.0 |

#### 2.2.10 `@nether`

These values apply only when `dimension == 1` and `@config.nether == true`. When false, the Overworld path is used.

| Key | Type | Default | Constraint |
|---|---|---|---|
| `fog_density` | `f32` | `0.045` | 0.0..0.5 |
| `fog_height` | `f32` | `64.0` | -64.0..512.0 |
| `fog_height_falloff` | `f32` | `0.08` | 0.0..2.0 |
| `ambient` | `f32` | `0.55` | 0.0..2.0 |
| `lava_glow` | `f32` | `1.6` | 0.0..8.0 |
| `lava_radius` | `f32` | `10.0` | 0.0..32.0 blocks |
| `ceiling_fog` | `f32` | `0.6` | 0.0..1.0 |
| `ember_strength` | `f32` | `0.35` | 0.0..2.0 |
| `exposure_ev` | `f32` | `-0.25` | -8.0..8.0 |
| `bloom_intensity` | `f32` | `0.12` | 0.0..1.0 |

#### 2.2.11 `@end`

These values apply only when `dimension == 2` and `@config.end == true`. When false, the Overworld path is used.

| Key | Type | Default | Constraint |
|---|---|---|---|
| `fog_density` | `f32` | `0.012` | 0.0..0.5 |
| `fog_height` | `f32` | `128.0` | -64.0..512.0 |
| `fog_height_falloff` | `f32` | `0.04` | 0.0..2.0 |
| `ambient` | `f32` | `0.7` | 0.0..2.0 |
| `void_stars` | `f32` | `0.8` | 0.0..1.0 |
| `nebula_strength` | `f32` | `0.45` | 0.0..2.0 |
| `portal_glow` | `f32` | `1.2` | 0.0..8.0 |
| `exposure_ev` | `f32` | `0.1` | -8.0..8.0 |
| `bloom_intensity` | `f32` | `0.10` | 0.0..1.0 |

#### 2.2.12 `@config`

Every key here is a compile-time constant after profile resolution and host overrides. A resolved build MUST contain zero runtime reads of these keys.

| Key | Type | Default | Constraint |
|---|---|---|---|
| `profile` | `Profile` | `air60` | Active profile. Overridden by host profile selection; each profile block MUST set it to its own name |
| `clouds` | `bool` | `true` | Enables cloud shading and cloud shadows |
| `water` | `bool` | `true` | Enables water shading |
| `shadows` | `bool` | `true` | Enables shadow map, mask, and receiver taps |
| `foliage` | `bool` | `true` | Enables foliage sway and translucency |
| `fog` | `bool` | `true` | Enables atmospheric fog |
| `bloom` | `bool` | `true` | Enables bloom downsample and combine |
| `fxaa` | `bool` | `true` | Enables FXAA in the final pass |
| `dither` | `bool` | `true` | Enables noise-A dither before 8-bit quantization |
| `stars` | `bool` | `true` | Enables star field contribution |
| `aurora` | `bool` | `true` | Enables aurora contribution |
| `volumetric_lighting` | `bool` | `true` | Enables volumetric light in the volume pass |
| `reflections` | `bool` | `true` | Enables water reflection fetch; `false` uses Fresnel times flat sky color |
| `caustics` | `bool` | `true` | Enables water caustic projection |
| `nether` | `bool` | `true` | Enables `@nether` overrides in dimension 1 |
| `end` | `bool` | `true` | Enables `@end` overrides in dimension 2 |
| `ev_bias` | `f32` | `0.0` | -8.0..8.0 EV; added after profile and dimension EV |
| `debug_view` | `DebugView` | `off` | `off`, `albedo`, `normals`, `shadow_mask`, `cloud_cost`, `tod`, or `grade` |

### 2.3 Canonical `shaderpack.blood`

This file is complete and normative. It spells every key in every section with its exact type and default. Omitted keys in other packs resolve to the same values.

```blood
// shaderpack.blood - Blood Shader Language schema 1 canonical pack.

@pack {
    id: str = "blood.canonical"
    name: str = "Blood Canonical"
    version: str = "1.0.0"
    schema: u32 = 1
    render_scale: f32 = 1.0
    seed: u32 = 0x0B100D13
}

@palette {
    sky_tint: Color = #FFFFFF
    sun_tint: Color = #FFF4E0
    moon_tint: Color = #BFD4FF
    grass_tint: Color = #79A65A
    foliage_tint: Color = #4F7A34
    water_shallow: Color = #3D8F9E
    water_deep: Color = #0B3A52
    water_fog: Color = #12384A
    cloud_lit: Color = #F4F1EA
    cloud_shadow: Color = #8C97AD
    nether_fog: Color = #4A130B
    end_sky: Color = #0A0812
    torch_tint: Color = #FFB45E
    biome_tint_strength: f32 = 0.85
    emissive_boost: f32 = 1.4
}

@atmosphere {
    sky_model: SkyModel = preetham
    turbidity: f32 = 2.6
    rayleigh_scale: f32 = 1.0
    mie_scale: f32 = 1.0
    mie_anisotropy: f32 = 0.76
    ozone_scale: f32 = 1.0
    ground_albedo: vec3 = [0.12, 0.14, 0.10]
    horizon_haze: f32 = 0.35
    sun_glow: f32 = 0.80
    sun_disc_size: f32 = 0.008
    star_density: f32 = 0.60
    star_twinkle: f32 = 0.15
    aurora_strength: f32 = 0.35
    fog_mode: FogMode = exp2
    fog_density: f32 = 0.0018
    fog_height: f32 = 92.0
    fog_height_falloff: f32 = 0.16
    fog_start: f32 = 24.0
    fog_end: f32 = 256.0
    aerial_strength: f32 = 0.60
    tod_offset: f32 = 0.0
}

@clouds {
    mode: CloudMode = volumetric
    buffer_scale: f32 = 0.5
    coverage: f32 = 0.52
    density: f32 = 0.035
    base_height: f32 = 118.0
    thickness: f32 = 64.0
    steps: u32 = 8
    light_steps: u32 = 2
    noise_scale: f32 = 1.0
    erosion: f32 = 0.35
    wind_speed: f32 = 0.8
    wind_dir: vec2 = [0.94, 0.34]
    silver_lining: f32 = 0.7
    powder: f32 = 0.6
    ambient_strength: f32 = 0.55
    sun_scatter: f32 = 0.8
    shadow_strength: f32 = 0.7
}

@water {
    waves: WaveModel = gerstner
    wave_scale: f32 = 1.0
    wave_height: f32 = 0.35
    wave_speed: f32 = 1.0
    wave_chop: f32 = 0.7
    wave_count: u32 = 4
    noise_strength: f32 = 0.08
    fresnel_f0: f32 = 0.02
    refraction_strength: f32 = 0.03
    reflection_mode: ReflectionMode = sky_lut
    reflection_strength: f32 = 0.9
    absorption: f32 = 0.35
    scatter: f32 = 0.7
    foam_threshold: f32 = 0.45
    foam_strength: f32 = 0.8
    foam_scale: f32 = 2.0
    caustic_strength: f32 = 0.5
    caustic_speed: f32 = 0.6
    underwater_fog_density: f32 = 0.08
}

@lighting {
    sun_strength: f32 = 3.0
    moon_strength: f32 = 0.35
    sky_ambient: f32 = 0.9
    block_light_strength: f32 = 1.0
    block_light_radius: f32 = 12.0
    block_light_flicker: f32 = 0.08
    ambient_min: f32 = 0.015
    bounce_strength: f32 = 0.25
    emissive_strength: f32 = 2.4
    direct_specular: f32 = 0.35
    diffuse_wrap: f32 = 0.30
    normal_detail: f32 = 0.6
    handheld_light_strength: f32 = 1.2
    nether_ambient: f32 = 0.55
    end_ambient: f32 = 0.7
    ao_strength: f32 = 0.6
    ao_radius: f32 = 1.5
    ao_samples: u32 = 2
}

@shadows {
    mode: ShadowMode = prefiltered
    resolution: u32 = 2048
    mask_scale: f32 = 0.5
    distance: f32 = 96.0
    cascade_count: u32 = 1
    cascade_blend: f32 = 0.10
    filter_radius: f32 = 1.5
    bias: f32 = 0.04
    normal_bias: f32 = 0.08
    strength: f32 = 0.85
    contact_strength: f32 = 0.5
    contact_radius: f32 = 2.0
    cloud_shadow: f32 = 0.55
    water_shadow: f32 = 0.35
    foliage_translucency: f32 = 0.35
    entity_shadow: bool = true
}

@foliage {
    wind_strength: f32 = 0.25
    wind_speed: f32 = 1.2
    wind_dir: vec2 = [0.94, 0.34]
    gust_strength: f32 = 0.35
    gust_speed: f32 = 0.25
    frequency: f32 = 1.4
    wave_scale: f32 = 0.09
    bend_limit: f32 = 0.35
    translucency: f32 = 0.55
    subsurface_tint: Color = #9BCB5A
    shadow_sway: bool = true
}

@post {
    tonemap: Tonemap = agx
    exposure_ev: f32 = 0.0
    temperature: f32 = 0.0
    tint: f32 = 0.0
    contrast: f32 = 1.05
    saturation: f32 = 1.08
    vibrance: f32 = 0.15
    lift: vec3 = [0.0, 0.0, 0.0]
    gamma: vec3 = [1.0, 1.0, 1.0]
    gain: vec3 = [1.0, 1.0, 1.0]
    bloom_threshold: f32 = 1.0
    bloom_intensity: f32 = 0.08
    bloom_scale: f32 = 0.25
    vignette: f32 = 0.18
    film_grain: f32 = 0.02
    sharpen: f32 = 0.12
    lut_size: u32 = 16
    hdr_ceiling: f32 = 64.0
}

@nether {
    fog_density: f32 = 0.045
    fog_height: f32 = 64.0
    fog_height_falloff: f32 = 0.08
    ambient: f32 = 0.55
    lava_glow: f32 = 1.6
    lava_radius: f32 = 10.0
    ceiling_fog: f32 = 0.6
    ember_strength: f32 = 0.35
    exposure_ev: f32 = -0.25
    bloom_intensity: f32 = 0.12
}

@end {
    fog_density: f32 = 0.012
    fog_height: f32 = 128.0
    fog_height_falloff: f32 = 0.04
    ambient: f32 = 0.7
    void_stars: f32 = 0.8
    nebula_strength: f32 = 0.45
    portal_glow: f32 = 1.2
    exposure_ev: f32 = 0.1
    bloom_intensity: f32 = 0.10
}

@config {
    profile: Profile = air60
    clouds: bool = true
    water: bool = true
    shadows: bool = true
    foliage: bool = true
    fog: bool = true
    bloom: bool = true
    fxaa: bool = true
    dither: bool = true
    stars: bool = true
    aurora: bool = true
    volumetric_lighting: bool = true
    reflections: bool = true
    caustics: bool = true
    nether: bool = true
    end: bool = true
    ev_bias: f32 = 0.0
    debug_view: DebugView = off
}

@profile(name: faithful) {
    config.profile: Profile = faithful
    clouds.steps: u32 = 16
    clouds.light_steps: u32 = 4
    water.wave_count: u32 = 6
    shadows.resolution: u32 = 2048
    shadows.cascade_count: u32 = 2
    shadows.distance: f32 = 128.0
    shadows.filter_radius: f32 = 2.0
    lighting.ao_samples: u32 = 4
    post.bloom_scale: f32 = 0.5
    post.sharpen: f32 = 0.10
}

@profile(name: air60) {
    config.profile: Profile = air60
}

@profile(name: turbo) {
    config.profile: Profile = turbo
    pack.render_scale: f32 = 0.75
    config.fxaa: bool = false
    config.stars: bool = false
    config.aurora: bool = false
    config.volumetric_lighting: bool = false
    config.reflections: bool = false
    config.caustics: bool = false
    clouds.mode: CloudMode = flat
    clouds.buffer_scale: f32 = 0.25
    clouds.steps: u32 = 1
    clouds.light_steps: u32 = 1
    water.wave_count: u32 = 2
    shadows.resolution: u32 = 1024
    shadows.mask_scale: f32 = 0.25
    shadows.distance: f32 = 64.0
    shadows.filter_radius: f32 = 1.0
    lighting.ao_samples: u32 = 1
    post.film_grain: f32 = 0.0
    post.sharpen: f32 = 0.20
}

@hook sky {
    fn sky(dir: vec3, tod: f32, base: vec3, time: f32) -> vec3 {
        base
    }
}

@hook water {
    fn water(pos: vec3, normal: vec3, color: vec3, time: f32) -> vec3 {
        color
    }
}

@hook terrain {
    fn terrain(pos: vec3, normal: vec3, albedo: vec3, light: vec3) -> vec3 {
        albedo * light
    }
}

@hook final {
    fn final(color: vec3, uv: vec2, time: f32) -> vec3 {
        color
    }
}
```

### 2.4 Optional hooks

A hook replaces a fixed stage endpoint. Omitting a hook is exactly equivalent to the identity body shown in the canonical pack. Hooks are inlined by `inline_hooks` and then subjected to all later passes, so constant folding and dead code elimination remove unused arguments and operations.

| Hook | Exact signature | Called at | Input and output |
|---|---|---|---|
| `sky` | `fn sky(dir: vec3, tod: f32, base: vec3, time: f32) -> vec3` | After LUT sky gradient, stars, aurora, and sun disc are combined, before the sky is written | `dir`: world-space unit view ray; `tod`: [0,1) day fraction; `base`: linear HDR sky radiance; returns linear HDR radiance |
| `water` | `fn water(pos: vec3, normal: vec3, color: vec3, time: f32) -> vec3` | After all water shading and reflection/refraction, before fog is applied | `pos`: world-space position in blocks; `normal`: world-space unit normal after waves; `color`: linear HDR water radiance; returns linear HDR radiance |
| `terrain` | `fn terrain(pos: vec3, normal: vec3, albedo: vec3, light: vec3) -> vec3` | After material albedo, palette, and lighting are computed, before fog is applied | `pos`: world-space position; `normal`: world-space unit normal; `albedo`: linear albedo; `light`: linear irradiance excluding albedo; returns linear HDR radiance (`albedo * light` is identity) |
| `final` | `fn final(color: vec3, uv: vec2, time: f32) -> vec3` | After the grade LUT, before dither and 8-bit quantization | `color`: display-referred sRGB in [0,1]; `uv`: pixel-center normalized coordinates, origin top-left, y down; returns display-referred sRGB, clamped to [0,1] before dither |

`time` is `mod(frame.time_seconds, 3600.0)` for every hook, so fp32 precision stays usable in long sessions.

Hook language: a pure, typed subset of Blood.

- Types: `f32`, `u32`, `bool`, `vec2`, `vec3`, `vec4`. No implicit numeric conversions.
- Declarations: `let name: Type = expr`, `name = expr`, and compound assignments `+=`, `-=`, `*=`, `/=`.
- Control flow: `if cond { ... } else if cond { ... } else { ... }`, `return expr`, and `for i in 0..N { ... }` where `N` is a u32 literal 1..16. `while`, `loop`, recursion, early `?`, `fails`, `needs`, closures, `str`, structs, and heap types are forbidden. The final expression is the return value; explicit `return` is also allowed.
- Expressions: `+ - * /` on matching numeric types with broadcast of an `f32` scalar to vectors, unary `-`, comparisons, `&&`, `||`, `!`, constructors `vec2(x, y)`, `vec3(x, y, z)` or `vec3(v2, z)`, `vec4(v3, w)`, swizzles `.x .y .z .w .xy .xyz .rgb .rgba`, compile-time vector indexing, parentheses, and `f32(...)` conversions from `u32`.
- Pure builtins: `abs floor ceil fract clamp mix min max saturate step smoothstep dot length normalize cross pow exp log exp2 log2 sqrt sin cos select`.
- LUT builtins: `sample_noise(uv: vec2, channel: u32) -> f32` (channel 0=R, 1=G, 2=B, 3=A; Section 3.4), `sample_tod(tod: f32, row: u32) -> vec4` (row 0..15; returns decoded RGB in xyz and decoded alpha in w for that row's encoding contract), and `sample_sky(tod: f32, elevation: f32) -> vec3` (elevation in degrees, clamped -90..90; returns linear `lin4` RGB). For `sample_tod` on rows whose channels use different encodings, xyz follow the RGB encoding and w follows the A encoding listed in Section 3.2.
- Limits: at most 96 tokens, 32 statements, 16 total unrolled loop iterations, and 2 LUT builtin calls per hook. Exceeding a limit fails with `E_HOOK_LIMIT`. Parameters are immutable values and can be read freely. Hooks are pure: no global state, no writes outside locals, no texture access other than the three LUT builtins.
- Hooks cannot change the pass count, shadow mode, or LUT layout. A hook that calls `sample_noise` adds one fetch to the stage that calls it and is charged in `stats.ir.texture_fetches_per_px`.

### 2.5 Profile resolution

Profile application is deterministic and happens before IR construction:

1. Start from the section defaults in Section 2.2.
2. Select the profile: a host runtime selection named `faithful`, `air60`, or `turbo`; if the host selects none, use `@config.profile`.
3. Apply every override in the matching `@profile(name: ...)` block in file order; duplicate paths in one block are an error. The block's `config.profile` value MUST equal the block name.
4. Apply host overrides, restricted to keys in `@config` other than `profile`. Host `--profile` is handled in step 2, not as a separate config override.
5. Validate all ranges and cross-key constraints after every layer; `clouds.light_steps <= clouds.steps` and `atmosphere.fog_end > atmosphere.fog_start` are checked on the resolved values.
6. Normalize the resolved values listed in Section 2.1 (wind directions) and compute the resolved config hash.

Unaffected keys keep their section defaults. For the canonical pack, omitted keys in a profile block are the profile values in the base tables; for example, `post.bloom_scale` is 0.5 for faithful, 0.25 for air60, and 0.25 for turbo, while `shadows.mask_scale` is 0.5 for faithful and air60 and 0.25 for turbo.

---

## 3. Four-LUT pixel layout contract

### 3.1 Common rules

Textures are decoded PNG images, 8-bit RGBA, non-interlaced, no `gAMA`, `sRGB`, `iCCP`, or `cHRM` chunks; color management MUST NOT alter bytes. Row 0 is the first decoded row and maps to texture coordinate row index 0 (`v` center `(0 + 0.5) / height`). The same bytes are uploaded to GL and Metal with no flip. GL internal format is `GL_RGBA8` (not `GL_SRGB8_ALPHA8`), format `GL_RGBA`, type `GL_UNSIGNED_BYTE`. Metal pixel format is `MTLPixelFormatRGBA8Unorm`. Mipmaps are disabled. Anisotropy is off.

| ID | File | Width x Height | Decoded bytes | Wrap | Filter |
|---|---|---|---:|---|---|
| 0 | `textures/blood_tod.png` | 256 x 16 | 16,384 | clamp-to-edge | linear; exact rows use `texelFetch` |
| 1 | `textures/blood_sky.png` | 256 x 64 | 65,536 | clamp-to-edge | linear |
| 2 | `textures/blood_noise.png` | 256 x 256 | 262,144 | repeat (RGB); repeat nearest (A) | linear for RGB; nearest for A |
| 3 | `textures/blood_grade.png` | 256 x 16 | 16,384 | clamp-to-edge | linear |

Total resident LUT footprint: 360,448 bytes. GLSL uses `textureLod(tex, uv, 0.0)` (or `texelFetch` where specified); MSL uses `sample(linearSampler, uv, level(0.0))` (or `read(uint2)`). GLSL v=0 selects the first uploaded row; MSL origin top-left selects the same first row.

Quantization rule for all generated channels: `q = floor(clamp(v, 0.0, 1.0) * 255.0 + 0.5)` as an integer 0..255. Decode rule: `c / 255.0`. Floats in generator formulas are IEEE-754 binary32 unless stated; final quantization is the only rounding step.

Named channel encodings used by `blood_tod` and `blood_sky`:

| Code | Range | Decode from `u = c / 255.0` | Encode from `v` |
|---|---|---|---|
| `unit` | 0..1 | `u` | `round(255 * clamp(v, 0, 1))` |
| `dir` | -1..1 | `u * 2.0 - 1.0` (equivalently `c / 127.5 - 1.0`) | `round(127.5 * (clamp(v, -1, 1) + 1.0))` |
| `lin1` | 0..1 | `u * u` | `round(255 * sqrt(clamp(v, 0, 1)))` |
| `lin4` | 0..4 | `4.0 * u * u` | `round(255 * sqrt(clamp(v / 4.0, 0, 1)))` |
| `scale2` | 0..2 | `2.0 * u` | `round(127.5 * clamp(v, 0, 2))` |
| `bias` | -0.5..0.5 | `u - 0.5` | `round(255 * clamp(v + 0.5, 0, 1))` |
| `ev` | -4..4 | `u * 8.0 - 4.0` | `round(255 * (clamp(v, -4, 4) + 4.0) / 8.0)` |
| `raw` | constant | `1.0` | literal `255` |

`round(x)` in encode formulas is `floor(x + 0.5)`.

### 3.2 `textures/blood_tod.png` - 256 x 16 RGBA8

Column `x` in 0..255 represents the day-fraction bin centered at `tod = (x + 0.5) / 256.0`. Day fractions: 0.0 midnight, 0.25 sunrise, 0.5 noon, 0.75 sunset. `TOD_IX(tod) = min(255, max(0, floor(tod * 256.0)))` for `tod` in [0,1). The generator evaluates the pack's analytic TOD model at each bin center and writes one texel per (x,row). Rows are pinned:

| Row | R | G | B | A |
|---:|---|---|---|---|
| 0 | `sun_dir.x` (`dir`) | `sun_dir.y` (`dir`) | `sun_dir.z` (`dir`) | `sun_visible` (`unit`) |
| 1 | `moon_dir.x` (`dir`) | `moon_dir.y` (`dir`) | `moon_dir.z` (`dir`) | `moon_visible` (`unit`) |
| 2 | `sun_radiance.r` (`lin4`) | `sun_radiance.g` (`lin4`) | `sun_radiance.b` (`lin4`) | `sun_disc` (`unit`) |
| 3 | `moon_radiance.r` (`lin1`) | `moon_radiance.g` (`lin1`) | `moon_radiance.b` (`lin1`) | `moon_weight` (`unit`) |
| 4 | `sky_zenith.r` (`lin4`) | `sky_zenith.g` (`lin4`) | `sky_zenith.b` (`lin4`) | `star_visibility` (`unit`) |
| 5 | `sky_horizon.r` (`lin4`) | `sky_horizon.g` (`lin4`) | `sky_horizon.b` (`lin4`) | `horizon_glow` (`unit`) |
| 6 | `ambient_ground.r` (`lin1`) | `ambient_ground.g` (`lin1`) | `ambient_ground.b` (`lin1`) | `fog_density_scale` (`scale2`) |
| 7 | `fog_inscatter.r` (`lin1`) | `fog_inscatter.g` (`lin1`) | `fog_inscatter.b` (`lin1`) | `fog_falloff_scale` (`scale2`) |
| 8 | `cloud_ambient.r` (`lin1`) | `cloud_ambient.g` (`lin1`) | `cloud_ambient.b` (`lin1`) | `cloud_coverage_bias` (`bias`) |
| 9 | `cloud_sun_color.r` (`lin4`) | `cloud_sun_color.g` (`lin4`) | `cloud_sun_color.b` (`lin4`) | `cloud_shadow_scale` (`unit`) |
| 10 | `water_scatter.r` (`lin1`) | `water_scatter.g` (`lin1`) | `water_scatter.b` (`lin1`) | `water_absorption_scale` (`scale2`) |
| 11 | `water_foam_color.r` (`lin1`) | `water_foam_color.g` (`lin1`) | `water_foam_color.b` (`lin1`) | `water_foam_visibility` (`unit`) |
| 12 | `aurora_color.r` (`lin1`) | `aurora_color.g` (`lin1`) | `aurora_color.b` (`lin1`) | `aurora_visibility` (`unit`) |
| 13 | `star_color.r` (`lin1`) | `star_color.g` (`lin1`) | `star_color.b` (`lin1`) | `night_factor` (`unit`) |
| 14 | `exposure_ev` (`ev`) | `grade_mix` (`unit`) | `cloud_lighting_boost` (`scale2`) | `handheld_scale` (`scale2`) |
| 15 | `twilight_factor` (`unit`) | `golden_hour_factor` (`unit`) | `blue_hour_factor` (`unit`) | `raw` 255 |

TOD lookup contract:

- Row fetch: `Texel4(row) = texelFetch(blood_tod, ivec2(TOD_IX(tod), row), 0)`. GLSL uses normalized RGBA8 `texelFetch`; MSL uses `read(uint2(TOD_IX, row))`.
- All 16 rows are fetched once per frame into a 1 KiB frame-constant block (16 x vec4) by the host/renderer and shared by all draws. No shader may fetch a TOD row per pixel.
- Filtered lookup along TOD, when the sky vertex stage or another filtered lookup asks for interpolation between bins, uses coordinate `u = fract(tod)` (column centers are at `(x + 0.5) / 256`), with linear filter and clamp-to-edge. `sample_tod(tod, row)` in hooks uses the exact bin fetch `TOD_IX(tod)` and decodes xyz by the row's RGB encoding and w by the row's A encoding.
- Rows 4/5 (`sky_zenith`, `sky_horizon`) are ambient proxies for fog, water, and cloud tints. The visible sky uses `blood_sky.png`, which is the authoritative radiance field.
- `sun_visible` is `smoothstep(-0.04, 0.04, sun_dir.y)` before quantization. `moon_visible` is `smoothstep(-0.04, 0.04, moon_dir.y) * moon_phase_illumination`. `sun_disc` is the normalized disc radiance weight in 0..1. `night_factor` is 1 at deep night and 0 at day. `twilight_factor`, `golden_hour_factor`, and `blue_hour_factor` are 0..1 masks defined by the generator for dark-to-twilight, low-sun warm, and blue-hour ranges.

### 3.3 `textures/blood_sky.png` - 256 x 64 RGBA8

Visually this is the sky radiance LUT at 256 TOD bins by 64 elevation rows. RGB are azimuth-averaged radiance; azimuth-dependent sun glow and the sun disc stay analytic in the shader so that one elevation-only LUT is sufficient.

| Axis / channel | Definition |
|---|---|
| X, columns 0..255 | TOD bin center `(x + 0.5) / 256.0`; filtered lookup uses `u = fract(tod)` |
| Y, rows 0..63 | Row 0 = horizon (0 degrees elevation); row 63 = zenith (90 degrees elevation); row `y` = elevation `y * 90.0 / 63.0` degrees (exact rational; 63/90 of a degree per row) |
| R, G, B | Linear scene radiance, `lin4` encoding: decode `4 * (c / 255)^2`, range 0..4 |
| A | Normalized atmospheric haze / in-scatter weight in [0,1], `unit` encoding; 0 = clear, 1 = full horizon haze |

Exact lookups:

- Filtered per-pixel lookup helper `blood_sample_sky(tod, elevation_deg)`:
  - `v = (clamp(elevation_deg, 0.0, 90.0) * (63.0 / 90.0) + 0.5) / 64.0`
  - `t = textureLod(blood_sky, vec2(fract(tod), v), 0.0)`
  - return RGB `4.0 * t.rgb * t.rgb`; alpha haze is `t.a`.
- Vertex-stage sky protocol (the primary path, Section 1.3.1):
  - At each of the 3 fullscreen-triangle vertices, sample horizon `H = textureLod(blood_sky, vec2(fract(tod), 0.5 / 64.0), 0.0)` and zenith `Z = textureLod(blood_sky, vec2(fract(tod), 63.5 / 64.0), 0.0)`. Vertical coordinates are exact row centers, so linear filtering never blends rows. Pass decoded RGB and haze as four varyings: `v_horizon` (`lin4` RGB), `v_zenith` (`lin4` RGB), `v_haze_h` (`H.a`), `v_haze_z` (`Z.a`).
  - Fragment stage: `t = clamp(normalize(view_dir).y, 0.0, 1.0)`; `sky = mix(v_horizon, v_zenith, t)`; `haze = mix(v_haze_h, v_haze_z, t)`. Then add the analytic sun disc/glow and star-field terms. The final sky radiance is linear HDR.
  - Cost: exactly 2 vertex texture fetches per sky draw, independent of pixel count. If the sky is merged into `blood_scene` as a vertex-staged draw, it still counts as 2 vertex fetches per frame, not per pixel.
- Sampling state: clamp-to-edge on both axes, linear filtering, no mipmaps. `blood_sky.png` is generated from the `sky_model` selected in `@atmosphere`, with `turbidity`, `rayleigh_scale`, `mie_scale`, `mie_anisotropy`, `ozone_scale`, `ground_albedo`, `horizon_haze`, and `sun_glow` applied by `lut_gen.blood`.

### 3.4 `textures/blood_noise.png` - 256 x 256 RGBA8 tileable 4-channel

For texel `(x, y)`, `x, y` in 0..255, let `u = (x + 0.5) / 256.0` and `v = (y + 0.5) / 256.0`. The generator is normative in `lut_gen.blood`; this section pins its exact algorithm and byte semantics.

**Lattice hash `H2(ix, iy)`** with `pack.seed` as u32:

1. `z = (ix as u64 & 0xFFFF_FFFF) | ((iy as u64 & 0xFFFF_FFFF) << 32)`.
2. `z = z ^ ((0x9E37_79B9_7F4A_7C15 + pack.seed as u64) & 0xFFFF_FFFF_FFFF_FFFF)` (wrapping add, then XOR).
3. `z = (z ^ (z >> 30)) * 0xBF58_476D_1CE4_E5B9` (wrapping 64-bit multiply).
4. `z = (z ^ (z >> 27)) * 0x94D0_49BB_1331_11EB` (wrapping 64-bit multiply).
5. `z = z ^ (z >> 31)`.
6. Return `(z >> 40) as f32 * (1.0 / 16_777_216.0)`. The top 24 bits form a uniform value in [0,1).

**`value_noise(f, x, y)`** for cell frequency `f` (cycles per 256-texel tile):

1. `px = u * f`, `py = v * f`.
2. `ix = floor(px)`, `iy = floor(py)`, `fx = px - ix`, `fy = py - iy`.
3. Wrap lattice indices: `x0 = ix mod f`, `x1 = (ix + 1) mod f`, `y0 = iy mod f`, `y1 = (iy + 1) mod f` (non-negative modulo).
4. `sx = smootherstep(fx)`, `sy = smootherstep(fy)`, where `smootherstep(t) = t*t*t*(t*(t*6.0 - 15.0) + 10.0)`.
5. `a = mix(H2(x0, y0), H2(x1, y0), sx)`, `b = mix(H2(x0, y1), H2(x1, y1), sx)`, return `mix(a, b, sy)`. `mix(a, b, t) = a * (1 - t) + b * t`.

**`fbm4(x, y, f0, f1, f2, f3)`**: `S = 0.0`; for `i` in 0..3: `S += amp[i] * value_noise(f[i], x, y)` with `amp = [1.0, 0.5, 0.25, 0.125]`; return `S * (8.0 / 15.0)`.

Channels:

| Channel | Formula | Sampling |
|---|---|---|
| R | `fbm4(x, y, 8, 16, 32, 64)` (4-octave value fBm) | bilinear, repeat |
| G | `fbm4_ridged`: same octaves `8, 16, 32, 64`, amplitudes `1, 0.5, 0.25, 0.125`, each term `1.0 - abs(2.0 * value_noise(f, x, y) - 1.0)`, times `8.0 / 15.0` | bilinear, repeat |
| B | `fbm4(x, y, 16, 32, 64, 128)` (fine detail fBm) | bilinear, repeat |
| A | `H2(x + 4096, y + 8192)` directly at each texel; uniform 0..1 hash, not interpolated | nearest, repeat (`texelFetch` with wrapped integer coordinates) |

Quantize R, G, B, A with the common quantization rule and write RGBA8. Cycles per tile are exact because all frequencies divide 256; wrap indices make the tile seamless across edges.

Shader helpers (emitted from one common layout AST, identical formulas in GLSL and MSL):

- `blood_noise2(uv, channel)` for `channel` 0..2: `textureLod(blood_noise, uv, 0.0)[channel]`; repeat wrap, bilinear. Channel 3 uses `texelFetch(blood_noise, ivec2(wrap(floor(uv * 256.0))), 0).a` where `wrap(n) = ((n % 256) + 256) % 256`.
- 3D dual-phase projection `blood_noise3(p, z, channel)`, `channel` 0..2 and `p` in tile units:
  - `za = z * 0.61803398875`, `zb = z * 0.75487766625`.
  - `n0 = textureLod(blood_noise, p + vec2(za, 0.0), 0.0)[channel]`.
  - `n1 = textureLod(blood_noise, p.yx * 1.37 + vec2(0.37, 0.11 + zb), 0.0)[channel]`.
  - return `mix(n0, n1, fract(zb))`.
  - Cost: 2 bilinear fetches + 10 ALU ops, the basis for the 99.0079% noise cut.
- Dither: when `@config.dither` is true, `d = blood_noise_A(frag_coord / 256.0) - 0.5`; final RGB8 quantization adds `d / 255.0` before rounding. Dither uses only the A channel and one nearest fetch.

### 3.5 `textures/blood_grade.png` - 256 x 16 RGBA8, 16 x 16 x 16 3D LUT strip

This is a 3D LUT packed as 16 blue slices of 16 x 16 texels, laid out horizontally in one 256 x 16 strip:

- Texel coordinate: `x = 16 * b + r`, `y = g`, for `r, g, b` in 0..15.
- `r` is the red input index (moves along local x inside a 16-texel slice), `g` is the green input index (row y), and `b` is the blue input index (slice 0 at x 0..15 through slice 15 at x 240..255).
- R, G, B store display-referred sRGB values in [0,1] after tonemap and grade, already OETF-encoded. They are stored as sRGB-encoded bytes and uploaded as linear RGBA8; consumers interpolate the encoded values directly. A is always 255.

Input coordinate mapping. Let `H = resolved post.hdr_ceiling` (default 64.0), `c = scene_linear` after exposure, and `c' = clamp(c * exposure_gain, 0.0, H)` per channel. The runtime encoding is:

```
u = c' * (H + 1.0) / (H * (1.0 + c'))
```

`u = 0` maps to `c' = 0`; `u = 1` maps exactly to `c' = H`. This rational map spends LUT resolution on shadows and midtones while still reaching the HDR ceiling. For `H = 64`, `u = 65 * c' / (64 * (1 + c'))`.

Generator bake: for each `r, g, b` in 0..15, `u = (r / 15.0, g / 15.0, b / 15.0)`, and each channel is inverted by:

```
c' = H * u / (H + 1.0 - H * u)
```

So the grid samples scene-linear values `c'_i = H * (i/15) / (H + 1 - H*i/15)` for `i = 0..15`, with `c'_15 = H`. For `H = 64` the grid values are `[0.0, 0.0703, 0.1511, 0.2452, 0.3561, 0.4885, 0.6497, 0.8501, 1.1058, 1.4436, 1.9104, 2.5978, 3.7101, 5.8182, 11.3418, 64.0]` (rounded here for explanation; the generator uses fp32 arithmetic). The generator applies the resolved `@post` color chain, in this exact order, to the scene-linear color `(c'_r, c'_g, c'_b)`:

1. White balance using `temperature` and `tint`.
2. Tonemap selected by `tonemap` (`agx`, `aces`, or `reinhard`) to linear display Rec.709 in [0,1].
3. Convert to Oklab, apply `lift`, `gamma`, `gain`, `contrast`, `saturation`, `vibrance`, and convert back to linear Rec.709.
4. Clamp to [0,1] and apply the sRGB OETF (`c <= 0.0031308 ? 12.92*c : 1.055*c^(1/2.4) - 0.055`).
5. Quantize R, G, B with the common rule; write A = 255.

The exact tonemap fits and Oklab matrix coefficients live once in `lut_gen.blood`; GLSL, MSL, and FFI never re-implement them. On CPU, `ffi.blood` exposes the same chain through `blood_grade_ref(c_scene_linear: vec3, resolved_post: Post) -> vec3` for tests. The LUT is independent of exposure EV because `exposure_gain` is applied before the input mapping.

Runtime sampling (the only normative lookup formula):

```
u  = encode_grade_input(clamp(scene_linear * exposure_gain, 0.0, H), H)
z  = u.b * 15.0
z0 = floor(z)
z1 = min(z0 + 1.0, 15.0)
f  = z - z0
tx0 = (z0 * 16.0 + u.r * 15.0 + 0.5) / 256.0
tx1 = (z1 * 16.0 + u.r * 15.0 + 0.5) / 256.0
ty  = (u.g * 15.0 + 0.5) / 16.0
c0 = textureLod(blood_grade, vec2(tx0, ty), 0.0).rgb
c1 = textureLod(blood_grade, vec2(tx1, ty), 0.0).rgb
display_srgb = mix(c0, c1, f)
```

For `u.b = 1.0`, `z = 15`, `z0 = 15`, `z1 = 15`, `f = 0`, and `tx0 = 255.5 / 256.0`, the exact center of the last texel. For every `z0` in 0..14, `tx0` spans `[z0*16 + 0.5, z0*16 + 15.5] / 256`, strictly inside slice `z0`; bilinear filtering never crosses a slice boundary. `ty` spans `[0.5, 15.5] / 16`, strictly inside rows 0..15. Filtering is linear on both axes with clamp-to-edge; no 3D texture or texture array is required. This two-fetch strip lookup is the implementation for both GLSL and MSL.

### 3.6 Ownership and bit-exactness across modules

| Module | Sole responsibility | Must consume |
|---|---|---|
| `lut_gen.blood` | Sole writer of the four decoded RGBA8 byte arrays and their PNG files; defines every encoding, row, channel, hash, and bake chain | Resolved pack, profile, and config hash |
| `emit_glsl.blood` | Emits GLSL 330 helpers `blood_tod_fetch`, `blood_sample_sky`, `blood_sky_vertex`, `blood_noise2`, `blood_noise3`, `blood_noise_A`, `blood_grade_sample` and upload state | `LutLayout` records from `lut_gen.blood`; no copied numeric constants |
| `emit_msl.blood` | Emits Metal 2.4 helpers with the same names and formulas: `read()` for `texelFetch`, `sample(linearSampler, uv, level(0.0))` for `textureLod`, same coordinate math | The same `LutLayout` records |
| `ffi.blood` | Exports `BloodLutDesc` descriptors, `blood_lut_descriptor(id)`, `blood_lut_path(id)`, `blood_grade_ref(c_scene_linear, resolved_post)`, and frame packing; validates uploaded bytes by CRC32/SHA-256 | The same layout constants, hashes, and decoded bytes |

`BloodLutDesc` layout (32 bytes, 8 x u32, no padding or pointers): `u32 id`, `u32 width`, `u32 height`, `u32 channels` (always 4), `u32 wrap` (0 clamp, 1 repeat), `u32 filter` (0 nearest, 1 linear), `u32 encoding` (0 raw, 1 tod, 2 sky, 3 noise, 4 grade), `u32 reserved` (must be 0). `const char* blood_lut_path(u32 id)` returns the fixed path for that id.

Bit-exactness obligations:

1. The four PNG files produced by `lut_gen.blood` are byte-for-byte identical across build hosts for the same resolved config hash and seed. PNG filter choices MAY differ only if decoded RGBA8 bytes are identical; `crc32` and `sha256` in `stats.json` are computed over decoded RGBA8 bytes, not the compressed PNG file.
2. Consuming modules MUST NOT independently quantize or regenerate LUT values. They decode only with the tables in Sections 3.2-3.5.
3. Integer decisions (`TOD_IX`, `floor`, slice index `z0`, `z1`, texel row/column, A wrap) MUST be identical between GLSL, MSL, and the CPU reference. Float outputs after decode and filtering MUST agree within 1 ulp of binary32 between CPU reference and either GPU backend; the GPU's bilinear filter implementation is allowed its own rounding for filtered samples.
4. Static layout tests in `ffi.blood` check: all four `blood_lut_descriptor(id)` values equal this table; `sizeof(BloodFrameIn) == sizeof(BloodFrameOut) == 256`; every struct offset equals `4 * index`; and golden helper vectors for all four sampling formulas produce identical indices and values within 1 ulp.

---

## 4. Profiles and the 256-byte FFI ABI

### 4.1 Exact profile defaults

Base values are the section defaults in Section 2.2. These are the only keys that differ across canonical profiles; all other keys are identical in all three profiles.

| Key | faithful | air60 | turbo |
|---|---:|---:|---:|
| `config.profile` | `faithful` | `air60` | `turbo` |
| `pack.render_scale` | 1.0 | 1.0 | 0.75 |
| `config.fxaa` | true | true | false |
| `config.stars` | true | true | false |
| `config.aurora` | true | true | false |
| `config.volumetric_lighting` | true | true | false |
| `config.reflections` | true | true | false |
| `config.caustics` | true | true | false |
| `clouds.mode` | volumetric | volumetric | flat |
| `clouds.buffer_scale` | 0.5 | 0.5 | 0.25 |
| `clouds.steps` | 16 | 8 | 1 |
| `clouds.light_steps` | 4 | 2 | 1 |
| `water.wave_count` | 6 | 4 | 2 |
| `shadows.resolution` | 2048 | 2048 | 1024 |
| `shadows.mask_scale` | 0.5 | 0.5 | 0.25 |
| `shadows.cascade_count` | 2 | 1 | 1 |
| `shadows.distance` | 128.0 | 96.0 | 64.0 |
| `shadows.filter_radius` | 2.0 | 1.5 | 1.0 |
| `lighting.ao_samples` | 4 | 2 | 1 |
| `post.bloom_scale` | 0.5 | 0.25 | 0.25 |
| `post.film_grain` | 0.02 | 0.02 | 0.0 |
| `post.sharpen` | 0.10 | 0.12 | 0.20 |
| Derived: fullscreen passes | 3 | 3 | 2 |
| Derived: shader time target | <= 6.5 ms | <= 4.5 ms | <= 2.5 ms |

Derived pass rule: `volume_pass_needed = (config.clouds && clouds.mode == volumetric) || config.volumetric_lighting || (config.bloom && config.profile != turbo)`. `pass_count = 3` if `volume_pass_needed`, else `2`. For canonical air60 and faithful it is 3; for turbo it is 2 because clouds are flat, volumetric lighting is off, and bloom is fused into `blood_scene`.

Resolved pixel dimensions use `round_half_up(x) = floor(x + 0.5)`:

- `render_width = max(1, round_half_up(native_width * pack.render_scale))`
- `render_height = max(1, round_half_up(native_height * pack.render_scale))`
- `volume_width = max(1, round_half_up(render_width * clouds.buffer_scale))` when a volume pass exists, else 0; same for height.
- `bloom_width = max(1, round_half_up(native_width * post.bloom_scale))` when `config.bloom` and a bloom buffer exists, else 0; same for height. Bloom resolution is relative to the native swapchain, so turbo keeps a 640 x 416 bloom buffer while its scene runs at 0.75x.
- `shadow_mask_width = max(1, round_half_up(native_width * shadows.mask_scale))` when `config.shadows` and `shadows.mode == prefiltered`, else 0; same for height. Mask resolution is relative to the native swapchain, so turbo uses a 640 x 416 mask.

### 4.2 Resolved config hash

`config_hash` is a 16-digit lowercase hex FNV-1a 64-bit hash over the canonical serialized resolved pack. The canonical serialization is:

1. Sort all resolved key paths (from every section plus `config.*`, using dotted names) in ascending ASCII byte order.
2. Write one line per key: `path=value\n`.
3. Value format: `f32` as `0x` plus 8 lowercase hex digits of its IEEE-754 binary32 bit pattern; each `vec2`/`vec3` component as that same `0x` form separated by commas without spaces; `u32` in decimal; `bool` as `true`/`false`; `str` as JSON string with quotes; `Color` as lowercase `#rrggbb`; enum as its bare token. Normalized `wind_dir` values are hashed after normalization.
4. Hash the UTF-8 bytes with FNV-1a 64: offset basis `0xCBF29CE484222325`, prime `0x100000001B3`, masking to 64 bits after each multiply. Output 16 lowercase hex digits with no prefix.

`source_sha256` is the SHA-256 of the raw `shaderpack.blood` bytes, lowercase hex. Neither hash includes absolute paths, timestamps, or host names.

### 4.3 `BloodFrameIn` - 64 x f32, 256 bytes

Layout: C struct of 64 `float` fields, natural alignment 4, no padding, size 256. Each field at byte offset `4 * index`. All values MUST be finite; NaN and Infinity are rejected by `blood_frame_in_valid`. Matrices are column-major: column `c`, row `r` is at index `4*c + r`, and `clip.x = m[0]*x + m[4]*y + m[8]*z + m[12]*w` for `clip = view_proj * vec4(world, 1)`.

| Index | Offset | Field | Type | Semantics |
|---:|---:|---|---|---|
| 0..15 | 0 | `view_proj[16]` | f32 mat4 | World-to-clip matrix, column-major |
| 16..31 | 64 | `inv_view_proj[16]` | f32 mat4 | Exact inverse of `view_proj`, column-major |
| 32..34 | 128 | `camera_pos[3]` | f32 vec3 | World-space camera position in blocks, relative to the render origin |
| 35..37 | 140 | `camera_dir[3]` | f32 vec3 | Normalized world-space camera forward direction |
| 38 | 152 | `near_plane` | f32 | Near plane in blocks, > 0 |
| 39 | 156 | `far_plane` | f32 | Far plane in blocks, > `near_plane` |
| 40 | 160 | `fov_y_rad` | f32 | Vertical field of view in radians, (0, pi) |
| 41 | 164 | `time_seconds` | f32 | Accumulated world seconds, >= 0, monotonic, not wrapped |
| 42 | 168 | `tod` | f32 | Day fraction in [0,1): `fract(day_fraction + atmosphere.tod_offset)` |
| 43 | 172 | `frame_time` | f32 | Frame delta seconds, clamped 0..0.25; 0 on first frame |
| 44 | 176 | `render_width` | f32 | Internal scene target width, integer-valued `render_width` from Section 4.1 |
| 45 | 180 | `render_height` | f32 | Internal scene target height, integer-valued |
| 46 | 184 | `native_width` | f32 | Swapchain width in pixels |
| 47 | 188 | `native_height` | f32 | Swapchain height in pixels |
| 48..50 | 192 | `sun_dir[3]` | f32 vec3 | Unit vector toward the sun, from decoded TOD row 0 RGB, renormalized |
| 51 | 204 | `sun_visible` | f32 | Decoded TOD row 0 A, 0..1 |
| 52..54 | 208 | `moon_dir[3]` | f32 vec3 | Unit vector toward the moon, from decoded TOD row 1 RGB, renormalized |
| 55 | 220 | `moon_visible` | f32 | Decoded TOD row 1 A, 0..1 |
| 56 | 224 | `dimension` | f32 | Integer-valued: 0 Overworld, 1 Nether, 2 End |
| 57 | 228 | `flags` | f32 | Integer-valued bitmask: bit 0 underwater (eye in water), bit 1 spectator, bits 2..31 MUST be 0 |
| 58 | 232 | `exposure_gain` | f32 | Linear exposure gain, exact formula below |
| 59 | 236 | `hdr_ceiling` | f32 | Resolved `post.hdr_ceiling` |
| 60 | 240 | `cloud_time` | f32 | `mod(time_seconds * clouds.wind_speed, 4096.0)` |
| 61 | 244 | `sway_time` | f32 | `mod(time_seconds * foliage.wind_speed, 4096.0)` |
| 62 | 248 | `player_light` | f32 | Held-light intensity in [0,1]; 0 when none |
| 63 | 252 | `reserved0` | f32 | MUST be 0.0 |

`exposure_gain` exact formula:

- `ev_dim = nether.exposure_ev` when `dimension == 1` and `config.nether == true`;
- `ev_dim = end.exposure_ev` when `dimension == 2` and `config.end == true`;
- otherwise `ev_dim = post.exposure_ev`.
- `export_exposure_ev = ev_dim + config.ev_bias + decode_ev(TOD[row=14].R)`.
- `exposure_gain = exp2(export_exposure_ev)`. This is the gain used in Section 3.5.

`tod` MUST be consistent with the TOD column selected by `TOD_IX(tod)` and with `sun_dir`, `moon_dir`, `sun_visible`, and `moon_visible`; `ffi.blood` computes all of them from the same `tod` and bucket.

### 4.4 `BloodFrameOut` - 64 x f32, 256 bytes

Layout: C struct of 64 `float` fields, alignment 4, no padding, size 256, field at byte offset `4 * index`. `ffi.blood` writes it after profile/config resolution and TOD row fetch. All fields are finite. Integer-valued f32 fields are exact integers in the stated range.

| Index | Offset | Field | Type | Exact value / semantics |
|---:|---:|---|---|---|
| 0..2 | 0 | `sky_zenith[3]` | f32 vec3 | `lin4(TOD row 4 RGB) * linear(palette.sky_tint)` |
| 3..5 | 12 | `sky_horizon[3]` | f32 vec3 | `lin4(TOD row 5 RGB) * linear(palette.sky_tint)` |
| 6..8 | 24 | `sun_color[3]` | f32 vec3 | `lin4(TOD row 2 RGB) * linear(palette.sun_tint) * lighting.sun_strength * sun_visible` |
| 9..11 | 36 | `moon_color[3]` | f32 vec3 | `lin1(TOD row 3 RGB) * linear(palette.moon_tint) * lighting.moon_strength * moon_visible` |
| 12..14 | 48 | `ambient_color[3]` | f32 vec3 | `lin1(TOD row 6 RGB) * lighting.sky_ambient` |
| 15 | 60 | `fog_density` | f32 | `atmosphere.fog_density * scale2(TOD row 6 A)` if `config.fog`, else 0.0 |
| 16..18 | 64 | `fog_color[3]` | f32 vec3 | `lin1(TOD row 7 RGB) * linear(palette.sky_tint)` |
| 19..21 | 76 | `water_scatter[3]` | f32 vec3 | `lin1(TOD row 10 RGB) * linear(palette.water_shallow)` |
| 22 | 88 | `water_absorption` | f32 | `water.absorption * scale2(TOD row 10 A)` |
| 23..25 | 92 | `cloud_ambient[3]` | f32 vec3 | `lin1(TOD row 8 RGB) * linear(palette.cloud_lit)` |
| 26 | 104 | `cloud_coverage` | f32 | `clamp01(clouds.coverage + bias(TOD row 8 A))` |
| 27..29 | 108 | `cloud_sun_color[3]` | f32 vec3 | `lin4(TOD row 9 RGB) * linear(palette.cloud_lit) * sun_visible` |
| 30 | 120 | `exposure_gain` | f32 | Same value as `BloodFrameIn.exposure_gain` (Section 4.3) |
| 31 | 124 | `grade_mix` | f32 | `unit(TOD row 14 G)`; informational only, already reflected in the grade bake when relevant |
| 32 | 128 | `render_width` | f32 | Integer-valued internal scene width from Section 4.1 |
| 33 | 132 | `render_height` | f32 | Integer-valued internal scene height |
| 34 | 136 | `volume_width` | f32 | Integer-valued volume target width if a volume pass exists, else 0 |
| 35 | 140 | `volume_height` | f32 | Integer-valued volume target height if a volume pass exists, else 0 |
| 36 | 144 | `shadow_mask_width` | f32 | Integer-valued prefiltered mask width if enabled, else 0 |
| 37 | 148 | `shadow_mask_height` | f32 | Integer-valued prefiltered mask height if enabled, else 0 |
| 38 | 152 | `pass_count` | f32 | Integer 2 or 3 from the Section 4.1 rule |
| 39 | 156 | `flags` | f32 | Integer bitmask, bits defined below |
| 40 | 160 | `tod_index` | f32 | Integer `TOD_IX(tod)` in 0..255 |
| 41 | 164 | `cloud_buffer_scale` | f32 | Resolved `clouds.buffer_scale` |
| 42 | 168 | `shadow_mask_scale` | f32 | Resolved `shadows.mask_scale` |
| 43 | 172 | `ao_samples` | f32 | Integer resolved `lighting.ao_samples` |
| 44 | 176 | `bloom_intensity` | f32 | 0.0 if `config.bloom == false`; else `nether.bloom_intensity` if `dimension == 1 && config.nether`; else `end.bloom_intensity` if `dimension == 2 && config.end`; else `post.bloom_intensity` |
| 45 | 180 | `bloom_threshold` | f32 | Resolved `post.bloom_threshold` |
| 46 | 184 | `grade_lut_hash` | f32 | Integer low 24 bits of IEEE CRC32 over decoded `blood_grade.png` bytes |
| 47 | 188 | `lut_bundle_hash` | f32 | Integer low 24 bits of IEEE CRC32 over decoded `blood_tod.png` bytes followed by `blood_sky.png` then `blood_noise.png` bytes |
| 48..63 | 192 | `reserved[16]` | f32[16] | All 16 values MUST be 0.0 |

`flags` in `BloodFrameOut` (bit value `1 << bit`; bits 24..31 MUST be 0, so the integer is exact in f32):

| Bit | Name | True when |
|---:|---|---|
| 0 | `clouds_active` | `config.clouds && clouds.mode != off` |
| 1 | `water_active` | `config.water` |
| 2 | `shadows_active` | `config.shadows` |
| 3 | `fog_active` | `config.fog` |
| 4 | `bloom_active` | `config.bloom` |
| 5 | `fxaa_active` | `config.fxaa` |
| 6 | `dither_active` | `config.dither` |
| 7 | `volumetric_lighting_active` | `config.volumetric_lighting` |
| 8 | `reflections_active` | `config.reflections && config.water && water.reflection_mode != none` |
| 9 | `caustics_active` | `config.caustics && config.water` |
| 10 | `stars_active` | `config.stars` |
| 11 | `aurora_active` | `config.aurora` |
| 12 | `foliage_active` | `config.foliage` |
| 13 | `clouds_volumetric` | `clouds_active && clouds.mode == volumetric` |
| 14 | `clouds_flat` | `clouds_active && clouds.mode == flat` |
| 15 | `underwater` | `BloodFrameIn.flags` bit 0 is set |
| 16 | `debug_view_active` | `config.debug_view != off` |
| 17..31 | reserved | MUST be 0 |

C declarations:

```c
typedef struct {
    float view_proj[16];        /*   0..15  */
    float inv_view_proj[16];    /*  16..31  */
    float camera_pos[3];        /*  32..34  */
    float camera_dir[3];        /*  35..37  */
    float near_plane;           /*  38      */
    float far_plane;            /*  39      */
    float fov_y_rad;            /*  40      */
    float time_seconds;         /*  41      */
    float tod;                  /*  42      */
    float frame_time;           /*  43      */
    float render_width;         /*  44      */
    float render_height;        /*  45      */
    float native_width;         /*  46      */
    float native_height;        /*  47      */
    float sun_dir[3];           /*  48..50  */
    float sun_visible;          /*  51      */
    float moon_dir[3];          /*  52..54  */
    float moon_visible;         /*  55      */
    float dimension;            /*  56      */
    float flags;                /*  57      */
    float exposure_gain;        /*  58      */
    float hdr_ceiling;          /*  59      */
    float cloud_time;           /*  60      */
    float sway_time;            /*  61      */
    float player_light;         /*  62      */
    float reserved0;            /*  63      */
} BloodFrameIn;

typedef struct {
    float sky_zenith[3];        /*   0..2   */
    float sky_horizon[3];       /*   3..5   */
    float sun_color[3];         /*   6..8   */
    float moon_color[3];        /*   9..11  */
    float ambient_color[3];     /*  12..14  */
    float fog_density;          /*  15      */
    float fog_color[3];         /*  16..18  */
    float water_scatter[3];     /*  19..21  */
    float water_absorption;     /*  22      */
    float cloud_ambient[3];     /*  23..25  */
    float cloud_coverage;       /*  26      */
    float cloud_sun_color[3];   /*  27..29  */
    float exposure_gain;        /*  30      */
    float grade_mix;            /*  31      */
    float render_width;         /*  32      */
    float render_height;        /*  33      */
    float volume_width;         /*  34      */
    float volume_height;        /*  35      */
    float shadow_mask_width;    /*  36      */
    float shadow_mask_height;   /*  37      */
    float pass_count;           /*  38      */
    float flags;                /*  39      */
    float tod_index;            /*  40      */
    float cloud_buffer_scale;   /*  41      */
    float shadow_mask_scale;    /*  42      */
    float ao_samples;           /*  43      */
    float bloom_intensity;      /*  44      */
    float bloom_threshold;      /*  45      */
    float grade_lut_hash;       /*  46      */
    float lut_bundle_hash;      /*  47      */
    float reserved[16];         /*  48..63  */
} BloodFrameOut;

_Static_assert(sizeof(BloodFrameIn) == 256, "BloodFrameIn must be 256 bytes");
_Static_assert(sizeof(BloodFrameOut) == 256, "BloodFrameOut must be 256 bytes");
_Static_assert(offsetof(BloodFrameIn, sun_dir) == 192, "BloodFrameIn layout");
_Static_assert(offsetof(BloodFrameOut, reserved) == 192, "BloodFrameOut layout");
```

FFI ABI rules: in-process structs are native-endian IEEE-754 binary32 with no serialization step. Any on-disk frame capture (`.bframe`) is little-endian 256 bytes of the same field order. Readers ignore reserved fields. Writers MUST write zero to every reserved field. Adding a field requires schema version 2; version 1 offsets never move.

---

## 5. IR optimizer and `stats.json`

### 5.1 IR model

The IR is a typed SSA dataflow graph plus structured control flow. Types: `f32`, `u32`, `bool`, `vec2`, `vec3`, `vec4`. Value nodes carry an explicit stage tag (`uniform`, `vertex`, `fragment`). Pure nodes: constants, vector constructors, swizzles, arithmetic, comparisons, selects, pure builtin calls, LUT helper intrinsics, texture ops, and stage outputs. Control nodes: `if`, `for` with a compile-time trip count, `return`. There are no side effects, no memory, and no pointers.

The 17 stage names, their order, and pass indices are fixed. `stats.json` MUST list all 17 in this order. Rewrites run in this order; `peephole` iterates to a fixed point with a hard cap of 4 iterations.

| # | Pass name | Kind | Rewrite / proof obligation |
|---:|---|---|---|
| 0 | `schema_resolve` | front-end | Parse blocks, validate schema version and keys, apply the selected profile block, apply host `@config` overrides, validate ranges and cross-key constraints, normalize `wind_dir`, compute `config_hash`. No IR rewrite; `nodes_before == nodes_after`. |
| 1 | `config_fold` | rewrite | Replace every `config.*` read with a literal. Fold `if` conditions that depend only on config constants; remove untaken feature regions. After this pass no `config.*` node may remain. |
| 2 | `inline_hooks` | rewrite | Inline each present `@hook` function at its single stage call site. Omitted hooks insert identity expressions. Reject recursion, wrong signature, impure use, token/statement/loop limits, and more than 2 LUT builtin calls per hook. |
| 3 | `const_fold` | rewrite | Fold constant arithmetic, builtins on constants, `select` with constant condition, vector construct/extract pairs, and compile-time divisions. Reject non-finite results and literal division by zero with `E_VERIFY`. |
| 4 | `dce` | rewrite | Remove pure nodes with no path to a stage output, unused stage outputs, unused varyings, unused texture fetches, and unused helper declarations. |
| 5 | `cse` | rewrite | Global value numbering over pure nodes; merge structurally identical expressions, repeated LUT coordinate math, and repeated constant vector pieces. |
| 6 | `licm` | rewrite | Hoist uniform and loop-invariant nodes out of unrolled loop bodies and toward the vertex/uniform stage when all operands are stage-invariant. Does not change node count, only placement; `changed` reports placement change. |
| 7 | `loop_unroll` | rewrite | Fully unroll every `for` with a constant trip count from `clouds.steps` (1..16), `clouds.light_steps` (1..8), `water.wave_count` (1..8), `lighting.ao_samples` (1..8), and hook loops (each <= 16, total <= 16). The IR after this pass contains no loops. |
| 8 | `lut_lower` | rewrite | Lower `sample_tod`, `sample_sky`, `sample_noise`, `blood_noise3`, `blood_grade_sample`, and generator intrinsics to texture nodes plus the exact decode sequences from Section 3. Assign sampler states: clamp/linear for tod, sky, grade; repeat/linear for noise RGB; repeat/nearest for noise A; LOD 0; no mips; no sRGB decode. Reject coordinates outside the helper contract with `E_LUT_COORD`. |
| 9 | `vertex_hoist` | rewrite | Partition nodes by stage. Hoist TOD column fetch and sky horizon/zenith samples into the vertex or uniform stage; materialize varyings only for values that differ per vertex or are consumed by the fragment stage. Sky LUT sampling MUST end in the vertex stage. |
| 10 | `pass_fuse` | rewrite | Fuse stage outputs into the 2-3 pass plan from Section 4.1. Fold flat clouds and turbo bloom into `blood_scene`; fuse clouds, volumetric lighting, and bloom prefilter into `blood_volume`; delete identity copies, unused render targets, and unused passes. Reject plans with more than 3 passes, mismatched target sizes, or missing final output with `E_PASS_PLAN`. |
| 11 | `vectorize` | rewrite | Combine scalar trees into native `vec2`/`vec3`/`vec4` constructors, swizzles, and component-wise ops; pack independent texture coordinate computations. Must not change floating-point association where it could alter decoded LUT indices. |
| 12 | `strength_reduce` | rewrite | Replace exact-equivalent patterns: `pow(x, 2)` -> `x*x`, `pow(x, 4)` -> `(x*x)*(x*x)`, `pow(x, 5)` -> `(x*x)*(x*x)*x`, `pow(x, 0.5)` -> `sqrt(x)` when `x >= 0` is proven, multiply/divide by power-of-two constants with exponent adjustment or multiply by reciprocal, and `select(c, a, b)` with constant condition. Do not apply approximate reciprocals. |
| 13 | `cfg_simplify` | rewrite | Simplify the structured control flow after unrolling: merge straight-line blocks, remove empty `if` arms, hoist common tails, and eliminate constant `return` paths. |
| 14 | `peephole` | rewrite | Local algebraic cleanup: `x + 0`, `x * 1`, `x * 0`, `x - x`, double negation, redundant `f32` conversions, swizzle-of-construct, dead swizzle components, and repeated `fract`/`clamp`. Iterate to fixed point, at most 4 iterations. |
| 15 | `verify` | verify | No rewrites. Run all checks in Section 5.2; on failure set `verification.ok = false`, append errors, and stop before emit. |
| 16 | `emit` | emit | Emit GLSL 330 core and/or MSL 2.4 programs from the pass plan, plus the C ABI header from the FFI structs. Record final IR counts and texture fetch counts. Never modifies IR nodes. |

Pass failure behavior: any parse, schema, hook, lowering, or verification error aborts compilation with a non-zero exit code. `stats.json` is still written for debugging with `verification.ok = false` and at least one error string; emitted shader files are not published. `passes` keeps all 17 entries; stages after a failing stage are recorded as skipped placeholders with `changed: false`, `nodes_before == nodes_after` equal to the last valid count, and `ms: 0.000`.

### 5.2 Verification invariants (`verify`)

`verify` fails with `E_VERIFY` (or the specific code listed) unless all of these hold:

1. Every IR node is well typed; every stage output has the exact signature in Section 2.4 or the pass plan.
2. `runtime_config_branches == 0`: no `config.*` node and no branch or select condition that reads a runtime config value remains.
3. No loop nodes remain; `unrolled_iterations` equals the sum of unrolled trip counts.
4. Every texture node uses a sanctioned LUT helper, a legal sampler state, and `LOD 0`; no mipmaps; no sRGB upload.
5. TOD row fetches exist only in the uniform stage (16 per frame max in emitted code); sky vertex sampling occurs only in the vertex stage.
6. The pass plan has 2 or 3 passes, unique indices starting at 0, names in the order `blood_scene`, optional `blood_volume`, `blood_final`, and target dimensions matching Section 4.1.
7. `fragment_alu_ops_per_px`, `vertex_alu_ops_per_vertex`, and `texture_fetches_per_px` are computed statically from the final IR program paths, counting the unrolled steps.
8. All compile-time constants are finite; no division by literal zero; `hdr_ceiling` in range; `lut_size == 16`.
9. Hooks satisfy Section 2.4 limits and are fully inlined (no call nodes remain).
10. A pack with `config.shadows == false` emits zero shadow texture nodes; `config.clouds == false` and `clouds.mode == off` emit zero cloud nodes; `config.water == false` emits zero water nodes. Dead variants must leave no instructions.

### 5.3 `stats.json` schema

`stats.json` is written next to the emitted artifacts as UTF-8 JSON with no NaN/Infinity, no comments, and no trailing commas. Every object forbids extra keys. Field order SHOULD match this list. Numbers ending in `_ms` are milliseconds and rounded to 3 decimals; cut ratios are 0..1 rounded to 9 decimals with half-up rounding; hashes are lowercase hex; counts are integer JSON numbers. The pass array always has exactly 17 entries in the pass order above. `driver_link_ms` and `measured_gpu_ms` are the only nullable fields.

Top-level object fields:

| Field | JSON type | Exact meaning |
|---|---|---|
| `schema` | integer | Must be `1` |
| `pack` | object | `{ id: string, version: string, profile: "faithful"\|"air60"\|"turbo", config_hash: 16-hex string, source_sha256: 64-hex string }` |
| `target` | object | `{ emit: "both"\|"glsl330"\|"msl24", native_width: integer, native_height: integer, render_scale: number, render_width: integer, render_height: integer, pixels: integer }`; `pixels = native_width * native_height` |
| `compile` | object | `{ blood_ms: number, driver_link_ms: number\|null, cached: boolean }`; `blood_ms` excludes LUT bake and driver link |
| `passes` | array of 17 objects | Each `{ index: integer 0..16, name: pass-name string, changed: boolean, nodes_before: integer, nodes_after: integer, ms: number }` |
| `ir` | object | `{ nodes_input: integer, nodes_final: integer, fragment_alu_ops_per_px: integer, vertex_alu_ops_per_vertex: integer, texture_fetches_per_px: integer, unrolled_iterations: integer, runtime_config_branches: integer, fullscreen_passes: integer, varyings: integer }`; `runtime_config_branches` must be 0 |
| `pass_plan` | array of 2 or 3 objects | Each `{ index: integer, name: "blood_scene"\|"blood_volume"\|"blood_final", reads: string[], writes: RenderTarget[] }`; `RenderTarget = { name: string, width: integer, height: integer, format: "RGBA16F"\|"RGBA8" }` |
| `lut` | object | `{ bake_ms: number, files: { tod: LutStat, sky: LutStat, noise: LutStat, grade: LutStat } }`; `LutStat = { file: string, width: integer, height: integer, bytes: integer, crc32: "0x" + 8-hex string, sha256: 64-hex string }`; `file` is exactly `textures/blood_tod.png`, `textures/blood_sky.png`, `textures/blood_noise.png`, or `textures/blood_grade.png`; hashes cover decoded RGBA8 bytes; `bytes` is decoded bytes (16,384 / 65,536 / 262,144 / 16,384) |
| `wasted_compute` | object | Model ledger, fields below |
| `budget` | object | `{ profile: "faithful"\|"air60"\|"turbo", fullscreen_passes: integer, fullscreen_invocations: integer, logical_color_traffic_bytes: integer, fixed_floor_ms_min: number, fixed_floor_ms_max: number, shader_target_ms: number, measured_gpu_ms: number\|null }`; floor constants are `2.0` and `6.0`; targets are `6.5`, `4.5`, `2.5` for faithful, air60, turbo; `measured_gpu_ms` is null when no GPU timer was captured. `logical_color_traffic_bytes` is 153354240 (faithful), 140574720 (air60), 93716480 (turbo) |
| `verification` | object | `{ ok: boolean, errors: string[], warnings: string[] }`; `ok` is true only when `verify` passed and all emission outputs were written |

`wasted_compute` object fields:

| Field | JSON type | Exact meaning |
|---|---|---|
| `model` | string | `"m4-air-2560x1664-v1"` |
| `pixels` | integer | 4,259,840 |
| `sky_setup_ops_before` | integer | `pixels * 180` = 766,771,200 |
| `sky_setup_ops_after` | integer | 24 (vertex ALU ops per frame; texture fetches counted separately) |
| `sky_setup_cut` | number | `1 - 24 / 766771200` rounded 9 decimals = 0.999999969 |
| `noise_ops_before` | integer | 1008 (6-octave 3D gradient fBM call) |
| `noise_ops_after` | integer | 10 (`blood_noise3` ALU ops; 2 fetches excluded) |
| `noise_cut` | number | `(1008 - 10) / 1008` rounded 9 decimals = 0.990079365 |
| `grade_ops_before` | integer | 320 (full tonemap + Oklab grade stack) |
| `grade_ops_after` | integer | 16 (input encoding + slice math + mix; 2 fetches excluded) |
| `grade_cut` | number | `(320 - 16) / 320` = 0.95 rounded 9 decimals = 0.950000000 |
| `fullscreen_passes_before` | integer | 14 |
| `fullscreen_passes_after` | integer | Resolved `fullscreen_passes` (2 or 3) |
| `fullscreen_invocations_before` | integer | `14 * pixels` = 59,637,760 |
| `fullscreen_invocations_after` | integer | `render_pixels + (volume_pass_needed ? V + B : B) + N`, where `render_pixels = render_width * render_height`, `V = volume_width * volume_height`, `B = bloom_width * bloom_height`, and `N = native_width * native_height` (air60 = 4,259,840 + 1,064,960 + 266,240 + 4,259,840 = 9,850,880; faithful = 10,649,600; turbo = 2,396,160 + 266,240 + 4,259,840 = 6,922,240) |
| `fullscreen_invocations_cut` | number | `1 - after / before`, rounded 9 decimals (air60 = 0.834821429) |
| `shadow_taps_before` | integer | 82 (fixed two-cascade PCSS baseline; does not change with profile) |
| `shadow_taps_after` | integer | `0` if shadows disabled; `1 + ceil(8 * mask_scale^2) + (contact_strength > 0 ? 1 : 0)` for prefiltered mode; for pcf mode `25 * cascade_count`, which is not claimed as optimized |
| `shadow_cut` | number | `shadows disabled ? 1.000000000 : 1 - shadow_taps_after / 82`, rounded 9 decimals; air60 = 0.951219512, turbo = 0.963414634 |
| `runtime_config_branches` | integer | Must equal `ir.runtime_config_branches` (0 for a valid build) |

Pass name enum, exact strings: `schema_resolve`, `config_fold`, `inline_hooks`, `const_fold`, `dce`, `cse`, `licm`, `loop_unroll`, `lut_lower`, `vertex_hoist`, `pass_fuse`, `vectorize`, `strength_reduce`, `cfg_simplify`, `peephole`, `verify`, `emit`.

### 5.4 Shape example for canonical air60

This example shows the exact key structure. Counts, timing, and hash strings are illustrative; all modeled `wasted_compute` and dimension values are the exact air60 values from this spec.

```json
{
  "schema": 1,
  "pack": {
    "id": "blood.canonical",
    "version": "1.0.0",
    "profile": "air60",
    "config_hash": "0000000000000000",
    "source_sha256": "0000000000000000000000000000000000000000000000000000000000000000"
  },
  "target": {
    "emit": "both",
    "native_width": 2560,
    "native_height": 1664,
    "render_scale": 1.0,
    "render_width": 2560,
    "render_height": 1664,
    "pixels": 4259840
  },
  "compile": {
    "blood_ms": 2.35,
    "driver_link_ms": null,
    "cached": true
  },
  "passes": [
    { "index": 0, "name": "schema_resolve", "changed": false, "nodes_before": 3120, "nodes_after": 3120, "ms": 0.04 },
    { "index": 1, "name": "config_fold", "changed": true, "nodes_before": 3120, "nodes_after": 2680, "ms": 0.08 },
    { "index": 2, "name": "inline_hooks", "changed": true, "nodes_before": 2680, "nodes_after": 2712, "ms": 0.06 },
    { "index": 3, "name": "const_fold", "changed": true, "nodes_before": 2712, "nodes_after": 2140, "ms": 0.12 },
    { "index": 4, "name": "dce", "changed": true, "nodes_before": 2140, "nodes_after": 1890, "ms": 0.05 },
    { "index": 5, "name": "cse", "changed": true, "nodes_before": 1890, "nodes_after": 1706, "ms": 0.06 },
    { "index": 6, "name": "licm", "changed": true, "nodes_before": 1706, "nodes_after": 1706, "ms": 0.04 },
    { "index": 7, "name": "loop_unroll", "changed": true, "nodes_before": 1706, "nodes_after": 3290, "ms": 0.15 },
    { "index": 8, "name": "lut_lower", "changed": true, "nodes_before": 3290, "nodes_after": 3610, "ms": 0.10 },
    { "index": 9, "name": "vertex_hoist", "changed": true, "nodes_before": 3610, "nodes_after": 3610, "ms": 0.07 },
    { "index": 10, "name": "pass_fuse", "changed": true, "nodes_before": 3610, "nodes_after": 3520, "ms": 0.06 },
    { "index": 11, "name": "vectorize", "changed": true, "nodes_before": 3520, "nodes_after": 2108, "ms": 0.09 },
    { "index": 12, "name": "strength_reduce", "changed": true, "nodes_before": 2108, "nodes_after": 1980, "ms": 0.05 },
    { "index": 13, "name": "cfg_simplify", "changed": true, "nodes_before": 1980, "nodes_after": 1760, "ms": 0.05 },
    { "index": 14, "name": "peephole", "changed": true, "nodes_before": 1760, "nodes_after": 1518, "ms": 0.06 },
    { "index": 15, "name": "verify", "changed": false, "nodes_before": 1518, "nodes_after": 1518, "ms": 0.02 },
    { "index": 16, "name": "emit", "changed": false, "nodes_before": 1518, "nodes_after": 1518, "ms": 0.38 }
  ],
  "ir": {
    "nodes_input": 3120,
    "nodes_final": 1518,
    "fragment_alu_ops_per_px": 118,
    "vertex_alu_ops_per_vertex": 42,
    "texture_fetches_per_px": 9,
    "unrolled_iterations": 48,
    "runtime_config_branches": 0,
    "fullscreen_passes": 3,
    "varyings": 12
  },
  "pass_plan": [
    {
      "index": 0,
      "name": "blood_scene",
      "reads": ["mc.opaque_color", "mc.depth", "mc.normal", "mc.material"],
      "writes": [
        { "name": "blood_scene_hdr", "width": 2560, "height": 1664, "format": "RGBA16F" }
      ]
    },
    {
      "index": 1,
      "name": "blood_volume",
      "reads": ["blood_scene_hdr", "mc.depth"],
      "writes": [
        { "name": "blood_volume", "width": 1280, "height": 832, "format": "RGBA16F" },
        { "name": "blood_bloom", "width": 640, "height": 416, "format": "RGBA16F" }
      ]
    },
    {
      "index": 2,
      "name": "blood_final",
      "reads": ["blood_scene_hdr", "blood_volume", "blood_bloom", "textures/blood_grade.png", "textures/blood_tod.png"],
      "writes": [
        { "name": "swapchain", "width": 2560, "height": 1664, "format": "RGBA8" }
      ]
    }
  ],
  "lut": {
    "bake_ms": 8.4,
    "files": {
      "tod": { "file": "textures/blood_tod.png", "width": 256, "height": 16, "bytes": 16384, "crc32": "0x00000000", "sha256": "0000000000000000000000000000000000000000000000000000000000000000" },
      "sky": { "file": "textures/blood_sky.png", "width": 256, "height": 64, "bytes": 65536, "crc32": "0x00000000", "sha256": "0000000000000000000000000000000000000000000000000000000000000000" },
      "noise": { "file": "textures/blood_noise.png", "width": 256, "height": 256, "bytes": 262144, "crc32": "0x00000000", "sha256": "0000000000000000000000000000000000000000000000000000000000000000" },
      "grade": { "file": "textures/blood_grade.png", "width": 256, "height": 16, "bytes": 16384, "crc32": "0x00000000", "sha256": "0000000000000000000000000000000000000000000000000000000000000000" }
    }
  },
  "wasted_compute": {
    "model": "m4-air-2560x1664-v1",
    "pixels": 4259840,
    "sky_setup_ops_before": 766771200,
    "sky_setup_ops_after": 24,
    "sky_setup_cut": 0.999999969,
    "noise_ops_before": 1008,
    "noise_ops_after": 10,
    "noise_cut": 0.990079365,
    "grade_ops_before": 320,
    "grade_ops_after": 16,
    "grade_cut": 0.950000000,
    "fullscreen_passes_before": 14,
    "fullscreen_passes_after": 3,
    "fullscreen_invocations_before": 59637760,
    "fullscreen_invocations_after": 9850880,
    "fullscreen_invocations_cut": 0.834821429,
    "shadow_taps_before": 82,
    "shadow_taps_after": 4,
    "shadow_cut": 0.951219512,
    "runtime_config_branches": 0
  },
  "budget": {
    "profile": "air60",
    "fullscreen_passes": 3,
    "fullscreen_invocations": 9850880,
    "logical_color_traffic_bytes": 140574720,
    "fixed_floor_ms_min": 2.0,
    "fixed_floor_ms_max": 6.0,
    "shader_target_ms": 4.5,
    "measured_gpu_ms": null
  },
  "verification": {
    "ok": true,
    "errors": [],
    "warnings": []
  }
}
```

### 5.5 Conformance tests

A conforming implementation MUST pass these checks:

1. **Canonical schema test.** Parse the `shaderpack.blood` in Section 2.3 with no host overrides; every key, type, and default matches Sections 2.2 and 4.1; all four hooks pass the hook subset and inline to identity; `runtime_config_branches == 0`.
2. **LUT descriptor test.** `blood_lut_descriptor(0..3)` returns exactly the dimensions, byte sizes, wrap, filter, and encoding in Sections 3.1-3.5; `sizeof(BloodFrameIn) == sizeof(BloodFrameOut) == 256`; offsets match Section 4.
3. **LUT sampling vectors.** For a fixed resolved pack, test `TOD_IX`, `blood_sample_sky` row centers, `blood_noise3` at fixed `(p, z, channel)`, and the grade strip coordinates at `u.b = 0`, `7.5/15`, and `1.0`; GLSL, MSL, and the CPU reference agree on indices exactly and on values within 1 ulp.
4. **Wasted-compute ledger.** With the canonical air60 pack at 2560 x 1664, `stats.wasted_compute` equals the values in Section 5.4 exactly (modeled fields), and `stats.budget` equals the air60 values in Section 1.3.4.
5. **Profile deltas.** Switching the profile produces exactly the overrides in Sections 2.3 and 4.1 and no other value changes. Turbo emits 2 passes and zero cloud-march, volumetric-lighting, FXAA, caustic, reflection, star, or aurora nodes.
6. **Config pruning.** Toggling each `@config` key removes its feature nodes and never adds a runtime config branch. `config.shadows = false` leaves zero shadow texture nodes. `config.bloom = false` removes the bloom target and pass.
7. **Floor honesty.** The final report and docs MUST NOT claim 99% end-to-end frame-time reduction. They state the compile, LUT, pass, and tap reductions separately from Minecraft's 2-6 ms fixed floor.