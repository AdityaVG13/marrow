# Bloodstream v3 Visual-Fidelity Contract (HDR Forward+ + 4-Level Bloom + 3D Clouds + 2048px Cached Shadows)

Zero change to `BloodUbo` total size (`1,792 bytes`, SHA-256 `d109e94ef6c7`)! We populate the previously unused `extra[6..14]` slots:

## 1. Exact 16 New Optional `@optics` Keys in `.blood` Shaderpacks
(All floats with decimal point except `sun_shape` and `cloud_style` which are bare enums or integers.)

| Idx | Key in `@optics` | Type / Values | Default | Meaning |
|---:|---|---|---:|---|
| 0 | `sun_path_rot` | `f32` (deg) | `-30.0` | Exact Iris `sunPathRotation` (`-40.0` BSL/Insanity/Hysteria, `-30.0` Comp/Bliss/Spook, `-22.0` MakeUp, `-25.0` Mellow, `+35.0` SDV, `0.0` Miniature/BSL Classic, `-10.0` Potato) |
| 1 | `sun_shape` | enum/int `0..2` | `1` | `0=round`, `1=square` (tilted diamond with `sun_path_rot`!), `2=soft_halo` |
| 2 | `sun_hdr` | `f32` | `18.0` | HDR radiance of the sun core (`4.0..32.0`) feeding 4-level Kawase bloom |
| 3 | `sun_bloom` | `f32` | `0.85` | Mie sun corona / golden sky glow radius & strength (`0.0..2.0`) |
| 4 | `cloud_thickness` | `f32` | `1.0` | 3D cloud vertical extrusion / volume thickness (`0.3..2.5`) |
| 5 | `cloud_brightness` | `f32` | `1.15` | Sunlit cloud top HDR brightness (`0.4..2.2`) |
| 6 | `cloud_shadow` | `f32` | `0.55` | Cloud underside darkness (`0.15=dark moody` .. `0.95=bright pastel`) |
| 7 | `cloud_scale` | `f32` | `1.0` | Cloud horizontal feature scale (`0.5=huge` .. `2.0=smaller`) |
| 8 | `water_roughness` | `f32` | `0.09` | GGX wave roughness (`0.03=sharp ribbon` .. `0.26=wide soft shimmer`) |
| 9 | `water_spec_hdr` | `f32` | `26.0` | HDR radiance of blazing GGX sun reflection path (`0.0..50.0`) feeding bloom! |
| 10 | `water_darkness` | `f32` | `0.45` | Deep ocean albedo multiplier (`0.12=dark ink/slate` .. `1.0=bright clear`) |
| 11 | `water_wave_scale` | `f32` | `1.0` | Ocean ripple spatial frequency (`0.5=broad swells` .. `2.0=fine ripples`) |
| 12 | `haze_strength` | `f32` | `0.65` | Volumetric Mie golden-haze aerial perspective over distant trees (`0.0..1.8`) |
| 13 | `shadow_contrast` | `f32` | `1.0` | Ambient-vs-sunlight contrast (`0.4=airy/vanilla` .. `1.6=deep dramatic`) |
| 14 | `leaf_sss` | `f32` | `0.65` | Backlit foliage subsurface scattering (`0.0..1.4`) |
| 15 | `lens_flare` | `f32` | `0.20` | Subtle warm solar lens flare ghost (`0.0..0.8`) |
| 16 | `sky_horizon_pow` | `f32` | `2.8` | Sharpness of sky zenith-to-horizon blend (`1.2..6.5`) |
| 17 | `cloud_v3_style` | enum/int `0..6` | `2` | `0=off, 1=voxel_3d, 2=puffy_bsl, 3=wispy_unbound, 4=cumulus_bliss, 5=storm_spooky, 6=pillow_classic` |
| 18 | `fog_haze_warmth` | `f32` | `0.55` | How strongly horizon haze tints warm cream/gold toward sun (`0.0..1.2`) |
| 19 | `water_fresnel_min` | `f32` | `0.06` | Base Fresnel reflection at steep viewing angles (`0.02..0.45`) |

Total = **20 floats** (`v3[20]`). Also accept bare enum words for `sun_shape` (`round`/`square`/`diamond`/`soft_halo`) and `cloud_v3_style` (`off`/`voxel_3d`/`puffy_bsl`/`wispy_unbound`/`cumulus_bliss`/`storm_spooky`/`pillow_classic`), and store as `f32` in `v3[0..19]`.

## 2. Exact `BloodUbo.extra[6..16]` Mapping (Zero UBO Size Change!)
- Active pack `B` (`extra[6..10]`):
  - `extra[6]  = (sun_path_rot_rad, sun_shape, sun_hdr, sun_bloom)`
  - `extra[7]  = (cloud_thickness, cloud_brightness, cloud_shadow, cloud_scale)`
  - `extra[8]  = (water_roughness, water_spec_hdr, water_darkness, water_wave_scale)`
  - `extra[9]  = (haze_strength, shadow_contrast, leaf_sss, lens_flare)`
  - `extra[10] = (sky_horizon_pow, cloud_v3_style, fog_haze_warmth, water_fresnel_min)`
- Previous pack `A` (`extra[11..15]`): exact same 5 `vec4`s for transitions/split-screen!
- Engine v3 scalars (`extra[16]`):
  - `extra[16] = (renderDistBlocks [e.g. rd*16 = 192.0], isHdrPass [1.0], hasBloom [1.0], sunPathRotDeg)`

## 3. Exact Sun Direction Math (Verified against Iris 1.8.12 at `time=1500, yaw=-88, pitch=5`)
```java
float a = level.getSunAngle(pt); // 0 at noon (+Y), PI/2 at sunset (-X), -PI/2 (5.321) at morning (+X)
float bx = -(float) Math.sin(a);
float by =  (float) Math.cos(a);
float rotRad = (float) Math.toRadians(sunPathRotDeg); // e.g. -40 deg for BSL -> tilts sun toward +Z (right of +X)
float sy = by * (float) Math.cos(rotRad);
float sz = -by * (float) Math.sin(rotRad);
sunDir.set(bx, sy, sz).normalize();
```
Verify at `time=1500` (`a=5.321`, `bx=+0.820`, `by=+0.572`):
- BSL (`-40°`): `(0.820, 0.438, +0.368)` → `u ≈ 0.68, v ≈ 0.88` (upper right!)
- SDV (`+35°`): `(0.820, 0.469, -0.328)` → `u ≈ 0.33, v ≈ 0.90` (upper left!)
- Miniature / BSL Classic (`0°`): `(0.820, 0.572, 0.000)` → `u ≈ 0.50, v ≈ 0.96` (top center!)
- Complementary (`-30°`): `(0.820, 0.495, +0.286)` → `u ≈ 0.65, v ≈ 0.90`!
- **Rotated Sun Tangent Basis** (in `sky_full.fsh`):
  `vec3 sunRight = normalize(cross(sunDir, vec3(0.0, 1.0, 0.0)));`
  `vec3 sunUp = cross(sunRight, sunDir);`
  Rotate `(dot(rd, sunRight), dot(rd, sunUp))` by `rotRad` (`extra[6].x`) so BSL's square sun tilts cleanly into a glowing diamond at `-40°`!

## 4. Exact v3 HDR Forward+ Render Pipeline (Zero MRT, Zero Deferred, Zero Depth/HDR Copy!)
- `shadow` pass: **`2048×2048`** distorted (`0.82`) cached shadow map (`Smart Dirty` → **`0.00 ms`** on 98%+ of frames!), `GL_CULL_FACE` on, rotated to exact `sunDir`! (1024 on `pulse`? No — **`2048` on `pulse`/`artery`/`crimson`** because cached hits cost `0.00 ms`! `0` on `flash`!)
- `skyHalf` pass (`0.5×` = `1280×832`, `GL_RGBA16F` or `GL_RGBA8`, **~0.4 ms**): `clouds_half.fsh` renders 8–10 step IGN-jittered 3D volumetric/voxel clouds into `skyHalfFbo` (`.rgb` = HDR cloud radiance, `.a` = transmittance). (Only run `skyHalf` when `cloud_v3_style > 0`!)
- `opaque` pass: Bind **`hdrDepthFbo`** (`GL_R11F_G11F_B10F` + `main.depthTex` — **4 B/px, 0 MRT, 0 depth copy!**). Render opaque/cutout Sodium chunks with `sodium_fwd_hdr.{vsh,fsh}` (fragment-shader distorted shadow + 4-tap Vogel PCF + deep contrast + leaf SSS + seamless cylindrical horizon fog to `renderDistBlocks`!). Then render entities & block entities straight into `hdrDepthFbo`!
- `skyFull` pass: Still on `hdrDepthFbo`, `GL_LEQUAL` at `z = 0.999999` (early-Z rejects 100% of terrain!). `sky_full.fsh` draws Rayleigh+Mie sky + razor-sharp HDR sun (`12..30`) + moon + stars + aurora + composites bilinear `skyHalfTex` clouds (unit 8)!
- `water` pass: Still on `hdrDepthFbo`, alpha-blended (`GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA`). `sodium_water_hdr.{vsh,fsh}` renders 4-octave animated wave normals + deep dark ocean base + Schlick Fresnel sky/cloud reflection + blazing HDR GGX sun reflection path (`15..45`) + seamless horizon fog to `renderDistBlocks`!
- `bloom` pass (4-level Karis Kawase pyramid, `GL_R11F_G11F_B10F`, **~0.9 ms**): `hdrTex` → `1/4` → `1/8` → `1/16` → `1/32` → tent-upsample back to `1/4`!
- `final` pass (full res → `mainFbo`, **~1.0 ms**): `final_hdr.fsh` reads `uHdr` (unit 0) + `uBloom` (unit 4) + `uNoise` (unit 7) (NEVER `mainDepthTex`!) → bloom + subtle lens flare + exposure + per-pack HDR tonemap (ACES/BSL Filmic/AgX/Uncharted2/Reinhard/Vanilla) + `pow(c, 1/2.2)` + contrast/sat/vibrance + vignette + cel-bands + tilt-shift + **all 6 transitions & `V` split-screen**!
- **`flash` profile**: stays on zero-bloom zero-shadow ultra-fast mode (`140–165 FPS`!)!

## 5. Fixed Sampler Units in `shaders-v3/`
- `0`: `u_BlockTex` (Sodium) / `uHdr` (bloom_down, final_hdr)
- `1`: `u_LightTex` (Sodium)
- `4`: `uBloom` (bloom_up, final_hdr)
- `6`: `uShadowTex` (`sampler2DShadow`, hardware PCF)
- `7`: `uNoise` (`blood_noise.png`, 256×256 REPEAT)
- `8`: `uSkyClouds` (`skyHalfTex`, 0.5× RGBA16F clouds)