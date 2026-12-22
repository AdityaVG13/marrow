# Third-Party Notices - `marrow/mods/jei`

This package is an **unofficial, clean-room Marrow port** inspired by **Just Enough Items (JEI)**
(`mezz/JustEnoughItems`). It is not affiliated with, sponsored by, or endorsed by `mezz`.

See `LICENSE` in this folder for the preserved upstream MIT license text alongside Marrow's
clean-room code notice (and `ATTRIBUTION.md` for the legacy attribution note).

## Upstream References

- Repository: `https://github.com/mezz/JustEnoughItems`
- Pinned commit SHA (in `import.bcfg`): `80ccd3ea0d95f27da234a6a7fc11299d97bb35e1`
- Audited `1.21.1` release JAR: `jei-1.21.1-neoforge-19.64.0.455.jar`
  (`META-INF/neoforge.mods.toml`: `license="The MIT License (MIT)"`, `modId="jei"`,
  `version="19.64.0.455"`)
- Nested JAR (not imported): `META-INF/jarjar/mezz_config-1.21.1-neoforge-0.6.6.jar`
  (`The MIT License (MIT)`, `Copyright (c) 2026 mezz`; bundles `META-INF/LICENSE-MezzConfig`,
  `META-INF/LICENSE-FileWatcher`, and `META-INF/LICENSE-DeduplicatingRunner`)

## Provenance and Exclusions

- **Zero upstream Java source or bytecode imported:** All `.blood` files in this package are
  clean-room implementations authored for Marrow (licensed under the repository root `LICENSE`).
- **Excluded / skipped files:** All `.class` files, `META-INF/` (including nested
  `mezz_config-1.21.1-neoforge-0.6.6.jar`), root `jei-icon.png`, and `pack.mcmeta`. Only
  runtime assets under `assets/jei/` are imported.

## Upstream Credits

Thanks to **mezz** and contributors for creating and maintaining Just Enough Items under the
MIT License.

## Upstream MIT License (`LICENSE.txt`)

```text
The MIT License (MIT)

Copyright (c) 2014-2015 mezz

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.
```
