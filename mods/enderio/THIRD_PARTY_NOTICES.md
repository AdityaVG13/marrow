# Third-Party Notices - `marrow/mods/enderio`

This package is an **unofficial, clean-room Marrow port** inspired by **Ender IO**
(`Team-EnderIO/EnderIO`, legacy `CrazyPants/EnderIO` and `SleepyTrousers/EnderIO-1.5-1.12`).
It is not affiliated with, sponsored by, or endorsed by Team Ender IO.

See `LICENSE` in this folder for the preserved upstream public-domain dedication alongside
Marrow's clean-room code notice.

## Upstream References

- Repository: `https://github.com/Team-EnderIO/EnderIO`
- Pinned commit SHA (in `import.bcfg`): `f13c8fb2a3e1b0fe7208c3cb4ec535b566376429`
- Audited `1.21.1` release JARs (all declaring `license="CC0"` in `META-INF/neoforge.mods.toml`):
  - `enderio-8.2.12-beta.jar` (`modId="enderio"`, `version="8.2.12-beta"`, core monolithic JAR)
  - `com.enderio.enderio-modded-conduits-8.2.12-beta.jar` (`modId="enderio_modded_conduits"`,
    `version="8.2.12-beta"`; distributed both as a standalone companion JAR and nested at
    `META-INF/jarjar/com.enderio.enderio-modded-conduits-8.2.12-beta.jar`)
  - `com.enderio.endercore-8.2.12-beta.jar` (`modId="endercore"`, `version="8.2.12-beta"`;
    nested at `META-INF/jarjar/com.enderio.endercore-8.2.12-beta.jar`)
- Nested JAR (excluded, never imported): `META-INF/jarjar/GraphLib3-3.0.5.jar`
  (`dev.gigaherz.graph:GraphLib3:3.0.5`, vendor `gigaherz`). Contains only `META-INF/MANIFEST.MF`
  and `9` `.class` files under `dev/gigaherz/graph3/` with no bundled license file and no
  runtime assets or data; zero entries are read or imported by Marrow.

## Provenance and Exclusions

- **Zero upstream Java/Kotlin source lines copied:** All Blood source files in this
  package are clean-room implementations authored from scratch for Marrow (licensed under
  the repository root `LICENSE`).
- **Companion and nested archive handling:** `import.bcfg` imports permitted `enderio` and
  `endercore` assets/data (and `minecraft` / `c` tags) from `enderio-8.2.12-beta.jar`,
  `com.enderio.endercore-8.2.12-beta.jar`, and `com.enderio.enderio-modded-conduits-8.2.12-beta.jar`
  only. `META-INF/jarjar/GraphLib3-3.0.5.jar` and all `.class` files across every archive are
  excluded.
- **Zero upstream `.ogg` audio files included:** Upstream's 5 Freesound-derived `.ogg`
  files (`tumble`, `slice`, `grind`, `burn`, `gurgle`) and `sounds.json` are excluded due to
  ambiguous `CC BY-NC 3.0` licensing and replaced with clean-room procedural WAV clips generated
  via `marrow/audio` (`sounds.blood`).
- **Zero third-party non-CC0 files included:** No non-`en_us` Crowdin translations,
  `athena/` CTM JSONs, Patchouli code, or promotional banners are included.

## Upstream Credits

Thanks to `CrazyPants`, `tterrag`, `HenryLoenwind`, `MatthiasM`, `CyanideX`, `EpicSquid`,
`Rover656`, `HypherionSA`, `liliandev`, `Ferri_Arnus`, `dphaldes`, `NeepNoop`, `DTFuel`,
and all Team Ender IO contributors.

## Upstream Public-Domain Dedication (The Unlicense / CC0 1.0)

Upstream `Team-EnderIO/EnderIO` original code and assets are dedicated to the public
domain under **The Unlicense** (`LICENSE.txt`) and **CC0 1.0 Universal**:

> This is free and unencumbered software released into the public domain.
>
> Anyone is free to copy, modify, publish, use, compile, sell, or
> distribute this software, either in source code form or as a compiled
> binary, for any purpose, commercial or non-commercial, and by any
> means.
>
> THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
> EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
> MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT.
> IN NO EVENT SHALL THE AUTHORS BE LIABLE FOR ANY CLAIM, DAMAGES OR
> OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE,
> ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR
> OTHER DEALINGS IN THE SOFTWARE.
