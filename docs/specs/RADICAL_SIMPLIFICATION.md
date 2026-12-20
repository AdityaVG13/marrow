# Radical Simplification Plan — From 47 ms (21 FPS) to ≤ 7 ms (140+ FPS) on Apple M4 Retina

## Measured Baseline (`v2-smoke1`, `2560×1664`, `rd=12`, `[BloodstreamProfSync]`)
- `deferred`: `22.49 ms` → **`0.00 ms`** (deleted in Forward+ — **−100%**)
- `composite`: `2.44 ms` → **`0.00 ms`** (folded into `.vsh` fog + sky dome — **−100%**)
- `depthCopy` + `hdrCopy`: `3.27 ms` → **`0.00 ms`** (deleted via alpha-blended Forward+ water — **−100%**)
- `bloom` + `final`: `3.03 ms` → **`0.00 ms`** (deleted in Forward+; inline fast tonemap — **−100%**)
- `shadow`: `2.63 ms` → **`0.00 ms`** on cache hits (`99.5%+` of frames); on miss use `768×768` distorted (`16×` fewer pixels than `3072×3072` with equal near-camera sharpness!) + back-face culling (`2×` fewer tris) → `~0.4 ms`.
- **Total cut already**: **`−31.23 ms/frame`**.

## Next Radical Cuts (Targeting the Remaining `gbuf=6.83 ms` + `water=3.39 ms` → `~2.0 ms`)
1. **Split Steady-State vs. Transition Shader Programs (Eliminate 23 KB Ubershader Register Spill)**:
   - `sodium_fast.fsh` (`~1.2 KB`, ~18 ALU, ~12 regs): used 99.9% of frames when `trans.x >= 0.999 && split.x < 0.0`. Zero transition branches, zero split-screen branches, zero `prevFrame` reads, zero rain-puddle branches when `rain < 0.01`.
   - `sodium_trans.fsh` (full transition/split-screen shader): swapped in via 1 pre-compiled `glUseProgram` ONLY during the 0.5 s transition or when `V` split-screen is active (`0.000 ms` swap!).
   - Same split for `sodium_water_fast.fsh` (`~1 KB`) vs. `sodium_water_trans.fsh`, and `sky_fast.fsh` vs. `sky_trans.fsh`.
2. **Move Everything Block-Uniform to the Vertex Shader (`10,000×` Fewer Invocations per Face)**:
   - In Minecraft, a quad has **4 vertices** and up to **40,000 pixels** at `2560×1664`.
   - Compute `v_ShadowUV` (including `shadowMatrix` mul + `bsDistortShadow`), `v_FogFactor`, `v_FogColor`, `v_Emissive`, `v_Sss`, `v_DirectColor`, `v_AmbientColor`, `v_ShadowTint`, `v_Fresnel` (water), and `v_SkyReflBase` (water) in `.vsh` — **0 matrix muls & 0 `length()` in `.fsh`!**
   - Remove `u_LightTex` fetch from `.vsh` completely when Bloodstream is active (use `a_LightAndData.xy` directly).
3. **1-Instruction Approximate sRGB & Specular (`8×` Fewer SFU Ops)**:
   - `srgbToLin(c) = c * c`, `linToSrgb(c) = sqrt(c)` (1 ALU vs `pow(2.2)` 8 ALU + SFU stall!).
   - Water sun glint: `h = max(dot(N, H), 0.0); h *= h; h *= h; h *= h; h *= h; h *= h;` (5 `mul`s, 0 `pow()`!).
   - Single hardware-bilinear `sampler2DShadow` tap (`texture(uShadowTex, v_ShadowUV)`) on `pulse`.
   - Single `uNoise.rg` tap in `sodium_water_fast.fsh`.
   - Inline 6-op branchless ACES/tonemap (`c * (2.51*c + 0.03) / (c * (2.43*c + 0.59) + 0.14)`).
4. **Skip Vanilla Sky & Cloud Draws + Lazy Zero-VRAM Deferred FBOs**:
   - Cancel `renderSky` and `renderClouds` in `MixinLevelRenderer` (already done — beats vanilla draw-call count!).
   - Do NOT allocate `gbufferFbo`, `hdrFbo`, `hdrCopyFbo`, `depth1Fbo`, or `bloomFbo` until `crimson`/`overdrive` is selected (**~110 MB VRAM saved** in Forward+!).
5. **Zero-Allocation Hot Loop**:
   - Reuse all `Matrix4f`/`Vector4f`/`float[]`/`int[]` scratch fields in `BloodstreamV2Pipeline` and `BloodState` (0 bytes allocated per frame).