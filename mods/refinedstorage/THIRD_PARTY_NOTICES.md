# Third-Party Notices - `marrow/mods/refinedstorage`

This package is an **unofficial, clean-room Marrow port** inspired by **Refined Storage**
(`refinedmods/refinedstorage2`). It is not affiliated with, sponsored by, or endorsed by
Refined Mods or RaoulVDberge.

See `LICENSE` in this folder for the preserved upstream MIT license text alongside Marrow's
clean-room code notice (and `ATTRIBUTION.md` for the legacy attribution note).

## Upstream References

- Repository: `https://github.com/refinedmods/refinedstorage2`
- Pinned `develop` commit SHA (in `import.bcfg`): `2cc9de770b9bdfce58c0260efd5a474f5b675fe9`
- Audited `1.21.1` release JAR: `refinedstorage-neoforge-2.0.9.jar`
  (`META-INF/neoforge.mods.toml`: `license = "MIT"`, `modId = "refinedstorage"`,
  `version = "2.0.9"`; bundles `LICENSE.md`)

## Provenance and Exclusions

- **Zero upstream Java source or bytecode imported:** All `.blood` files in this package are
  clean-room implementations authored for Marrow (licensed under the repository root `LICENSE`).
- **Excluded third-party files:** Nested `BSD-3-Clause` `abego/treelayout` (`19` `.class` files
  under `com/refinedmods/refinedstorage/common/repackage/org/abego/treelayout/`), documentation
  and fan-art directories (`docs/`, `images/`), IDE/agent directories (`.idea/`, `.agents/`),
  `META-INF/`, and `data/minecraft/` outside `data/minecraft/tags/`.

## Upstream Credits

Thanks to **Refined Mods** (RaoulVDberge and contributors) for creating and maintaining
Refined Storage under the MIT License.

## Upstream MIT License (`LICENSE.md`)

Note: `refinedstorage-neoforge-2.0.9.jar` carries `Copyright © 2020 - 2025 Refined Mods`;
the pinned `develop` commit carries `Copyright (c) 2020 - 2026 Refined Mods`.

```text
The MIT License (MIT)

Copyright © 2020 - 2025 Refined Mods

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated
documentation files (the "Software"), to deal in the Software without restriction, including without limitation the
rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit
persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be
included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES
OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT
HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR
OTHER DEALINGS IN THE SOFTWARE.
```
