# Pacman acceptance fixtures

The package fixtures are built with `makepkg 7.1.0` and `SOURCE_DATE_EPOCH` where a stable
SHA-256 is asserted by the acceptance scenarios.

| File | SHA-256 | Purpose |
|---|---|---|
| `magrathea-pacman-fixture-1.0.0-1-x86_64.pkg.tar.zst` | `fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857` | Canonical `x86_64` package and retained release candidate |
| `magrathea-pacman-fixture-1.0.0-1-any.pkg.tar.zst` | `d12c75dc4a90f646926961e09d2d50f9fcc6cdc4cade60cb53202dd507fcaa64` | Canonical `any` package |
| `magrathea-pacman-conflict-1.0.0-1-x86_64.pkg.tar.zst` | `12685cccd103dc21f850e84f80fb8b4313c70062172afe8abad4b72ebac8a9e0` | Same canonical `magrathea-pacman-fixture 1.0.0-1 x86_64` identity with different package bytes |
| `magrathea-pacman-invalid-1.0.0-1-x86_64.pkg.tar.zst` | `f0d585c2382ee2ce9cd76e2fa250c9d4d730877c298900b01eaf69a575de1f75` | Valid Zstandard archive without `.PKGINFO` |

The conflict fixture uses the same `pkgname`, `pkgver`, `pkgrel` and `arch` as the `x86_64`
fixture, but installs a different marker payload. Its filename intentionally differs from the
canonical filename derived from `.PKGINFO`; the Registry must ignore the submitted filename.

Additional malformed shapes used by the acceptance matrix are generated deterministically in
`PacmanHostedSteps`: a corrupt Zstd frame, a truncated archive, an oversized `.PKGINFO` entry and
an unsafe `.PKGINFO` identity field. They are not tracked as binaries because their purpose is to
exercise parser boundaries rather than to preserve a real `makepkg` output.
