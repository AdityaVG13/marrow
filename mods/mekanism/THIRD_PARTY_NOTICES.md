# Third-Party Notices - `marrow/mods/mekanism`

This package is an **unofficial, clean-room Marrow port** inspired by **Mekanism**
(`mekanism/Mekanism`). It is not affiliated with, sponsored by, or endorsed by Aidan C. Brady
or the Mekanism development team.

See `LICENSE` in this folder for the preserved upstream MIT license text alongside Marrow's
clean-room code notice (and `ATTRIBUTION.md` for the legacy attribution note).

## Upstream References

- Repository: `https://github.com/mekanism/Mekanism`
- Pinned commit SHA (in `import.bcfg`): `e5545c9cf056563590287e6e4f6e0ee1d2c10919`
- Audited `1.21.1` release JARs:
  - `Mekanism-1.21.1-10.7.19.85.jar` (`META-INF/neoforge.mods.toml`: `license="MIT"`,
    `modId="mekanism"`, `version="10.7.19"`)
  - `MekanismGenerators-1.21.1-10.7.19.85.jar` (`META-INF/neoforge.mods.toml`: `license="MIT"`,
    `modId="mekanismgenerators"`, `version="10.7.19"`)

## Provenance and Exclusions

- **Zero upstream Java source or bytecode imported:** All `.blood` files in this package are
  clean-room implementations authored for Marrow (licensed under the repository root `LICENSE`).
- **Excluded files:**
  - `assets/mekanism/shaders/core/*` (`9` `.vsh`/`.fsh`/`.json` files derived from vanilla shaders)
  - Brand marks (`logo.png`, `banner.png`, `icon.png`, `pride_icon.png`, `*logo*.png`)
  - `assets/mekanism/convert_uv.py`, `data/mekanism/scripts/*.zs` (`29` CraftTweaker scripts),
    `data/mekanism/computer_help/*` (`5` files), and `data/mekanism/pe_custom_conversions/*` (`1` file)
  - Third-party compat namespaces (`assets/emi/`, `assets/minecraft/atlases/`, `data/create/`,
    `data/framedblocks/`, `data/neoforge/`, `data/per-viam-invenire/`, `data/projecte/`)
  - `data/minecraft/` outside `data/minecraft/tags/`
  - `docs/`, `buildSrc/`, `META-INF/`, and `*.obj.mek` (unsupported `.mek` extension, skipped by importer)

## Upstream Credits

Thanks to **Aidan C. Brady** (`Aidancbrady`), `Thommy101`, `Thiakil`, `pupnewfster`, `dizzyd`,
and contributors (`unpairedbracket`, `CyanideX`, `Ridanisaurus`, `Cheapshot`, `Archadia`,
`micdoodle`, `Bluexin`, `JaSpr`, and many others) for creating and maintaining Mekanism under
the MIT License.

## Upstream MIT License (`LICENSE`)

```text
MIT License

Copyright (c) 2017-2025 Aidan C. Brady

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```
