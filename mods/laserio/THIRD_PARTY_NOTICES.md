# Third-Party Notices: `marrow/mods/laserio`

This package is an **unofficial, clean-room Marrow port** inspired by **LaserIO**
(`Direwolf20-MC/LaserIO`). It is not endorsed by or affiliated with Direwolf20,
ErrorMikey, or Direwolf20-MC.

See `LICENSE` in this folder for the preserved upstream MIT license text alongside
Marrow's clean-room code notice (repository root `LICENSE`).

## Upstream Pinned References

- Repository: `https://github.com/Direwolf20-MC/LaserIO`
- Audited `1.21.1` release JAR: `laserio-1.9.11.jar` (`META-INF/neoforge.mods.toml`:
  `license="MIT (https://github.com/Direwolf20-MC/LaserIO/blob/main/LICENSE.txt)"`,
  `modId="laserio"`, `version="1.9.11"`)
- Branch `main`: commit `4d278a6351a434d343fbf70d942baeeaf2607536` (`v1.9.11`,
  `2024-09-16`, Minecraft `1.21.1`)
- Branch `26.1`: commit `3ec81b9e2ee88ba779144fa45ea249b7d54aeb70` (`v1.10.2`,
  `2026-05-03`, Minecraft `26.1.2`)
- Upstream license file: `LICENSE.txt` (`1,082` bytes, git blob SHA
  `6983354739bc96efb785d489f4f802cfeaf83473`)

## Provenance and Exclusions

- **Zero upstream Java source copied:** All `.blood` files in this package are
  original clean-room implementations authored for Marrow.
- **Hard-excluded upstream files (never bundled in Marrow):**
  - All `src/main/java/**/*.java` NeoForge source files
  - `CREDITS.txt` (legacy Forge MDK template text containing a non-transitive
    MCP redistribution notice)
  - `textures/gui/*.png` container background sheets (derived from vanilla
    Mojang container chrome; replaced by procedural Marrow panels)
  - `textures/book/entries/*.png` and `patchouli_books/**` guidebook assets,
    plus `my_book_recipe_shapeless.json`
  - Community translations (`pt_br.json`, `zh_cn.json`) without verified
    contributor license chains
  - Legacy draft and avatar textures (`dire.png`, `laser_node_orig.png`,
    `allowlistfalse_old.png`, `allowlisttrueold.png`, `*.old*`)
  - `data/c/**` NeoForge loader tags, `pack.mcmeta`, `.cache/*`, and Gradle
    wrapper/build metadata

## Upstream Credits

Credit and thanks to **Direwolf20** and **ErrorMikey** (`Direwolf20-MC`) for
creating and maintaining LaserIO under the MIT License.

## Upstream MIT License (`LICENSE.txt`)

```text
MIT License

Copyright (c) 2022 Direwolf20-MC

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
