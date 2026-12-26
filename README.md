# Nativra

[![Maven Central](https://img.shields.io/maven-central/v/io.github.nativra/nativra-core?label=Maven%20Central)](https://central.sonatype.com/namespace/io.github.nativra)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.4.20-7F52FF.svg)](https://kotlinlang.org)
[![Compose Multiplatform](https://img.shields.io/badge/Compose%20Multiplatform-1.12.0-4285F4.svg)](https://www.jetbrains.com/compose-multiplatform/)

An independent **Kotlin Multiplatform native component toolkit**, derived from
[Calf](https://github.com/MohamedRejeb/Calf). Imported Git history, authorship,
branches, tags and an extensive public GitHub metadata snapshot are preserved
here; [unavailable records and archive boundaries](docs/migration/metadata-coverage.md)
are documented explicitly.

**Status: `1.1.0` published on Maven Central under `io.github.nativra`.**
All 23 multiplatform modules (`android`, `desktop`, `js`, `wasmJs`, `iosArm64`, `iosSimulatorArm64`)
are published under **`io.github.nativra:nativra-*`** at version **`1.1.0`** from tag
[`v1.1.0`](https://github.com/Nativra/Nativra/tree/v1.1.0)
(see [CHANGELOG.md](CHANGELOG.md) for the full release history from `v1.0.0` to `v1.1.0`).
Binary compatibility across all 23 publishable modules is tracked via checked-in BCV `api/` dumps
and enforced in CI. Imported Calf tags retain their original history. GitHub Actions uses a selected
action allowlist, mandatory commit SHA pinning and read-only default workflow permissions.

## Installation

Add `mavenCentral()` to your repositories and declare the Nativra modules you need in
`commonMain.dependencies`:

```kotlin
repositories {
    mavenCentral()
    google()
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            val nativraVersion = "1.1.0"

            implementation("io.github.nativra:nativra-ui:$nativraVersion")
            implementation("io.github.nativra:nativra-file-picker:$nativraVersion")
            implementation("io.github.nativra:nativra-file-picker-coil:$nativraVersion")
            implementation("io.github.nativra:nativra-camera-picker:$nativraVersion")
            implementation("io.github.nativra:nativra-share:$nativraVersion")
            implementation("io.github.nativra:nativra-webview:$nativraVersion")
            implementation("io.github.nativra:nativra-io:$nativraVersion")
            implementation("io.github.nativra:nativra-core:$nativraVersion")
            implementation("io.github.nativra:nativra-cupertino-icons:$nativraVersion")
            implementation("io.github.nativra:nativra-navigation:$nativraVersion")
            implementation("io.github.nativra:nativra-geo:$nativraVersion")

            // Umbrella permissions module (or pick individual nativra-permissions-* feature modules)
            implementation("io.github.nativra:nativra-permissions:$nativraVersion")
        }
    }
}
```

Or with a Gradle version catalog (`gradle/libs.versions.toml`):

```toml
[versions]
nativra = "1.1.0"

[libraries]
nativra-ui = { module = "io.github.nativra:nativra-ui", version.ref = "nativra" }
nativra-file-picker = { module = "io.github.nativra:nativra-file-picker", version.ref = "nativra" }
nativra-permissions = { module = "io.github.nativra:nativra-permissions", version.ref = "nativra" }
nativra-webview = { module = "io.github.nativra:nativra-webview", version.ref = "nativra" }
```

> **Package imports:** Maven coordinates use group `io.github.nativra`, while Kotlin package
> imports use `io.github.nativra.*`.
> See [installation](docs/installation.md) for desktop WebView JavaFX setup, iOS framework export
> notes, and the full list of all 23 published modules in
> [current-identity.json](docs/migration/current-identity.json).

Historical audit baseline, verification runs, and contained development records are archived in
[docs/audit/README.md](docs/audit/README.md), [docs/testing/README.md](docs/testing/README.md), and
[docs/development/README.md](docs/development/README.md).

## Library identity

- Project and publication display name **Nativra**
- Kotlin namespace `io.github.nativra.*`
- Gradle project paths `:nativra-*`
- Maven group `io.github.nativra` with 23 published modules such as
  `nativra-ui` and `nativra-file-picker`
- Latest Maven Central release: **`1.1.0`** (see [CHANGELOG.md](CHANGELOG.md))

See [installation](docs/installation.md) and the
[current artifact map](docs/migration/current-identity.json).

## Components

| Source module(s) | Implementation / qualification |
| --- | --- |
| `nativra-core`, `nativra-io` | Platform context, files and streaming; target-specific URI / URL / browser Blob semantics |
| `nativra-ui` | Adaptive Compose / UIKit widgets, dates, dialogs, sheets, gestures, liquid glass |
| `nativra-file-picker`, `nativra-file-picker-coil` | Native pick/save dialogs, Rust/JNI desktop bridge, Coil integration |
| `nativra-camera-picker`, `nativra-share` | Mobile capture, platform-dependent sharing and desktop fallbacks |
| `nativra-webview` | Android WebView, iOS WKWebView, desktop JavaFX, browser iframe; not equivalent APIs |
| `nativra-permissions` and 11 subprojects | Per-feature Android/iOS permissions; desktop/web stubs are not permission checks |
| `nativra-cupertino-icons` | Bundled MIT-licensed Cupertino icon font; distinct from Apple's SF Symbols |
| `nativra-navigation`, `nativra-geo` | Adaptive navigation and location APIs with platform-specific support. Both are included in Maven staging |
| `nativra-maps`, `nativra-media`, `nativra-notifications` | Empty / excluded prototypes, **not working features** |

Android, iOS, desktop JVM, JavaScript and Wasm targets are not promises of full
feature parity. Read the [source-evidenced platform matrix](docs/platforms/README.md).

## Build from source

```sh
git clone https://github.com/Nativra/Nativra.git
cd Nativra
# All tracked paths on main/development are kept <=180 chars for out-of-the-box Windows cloning.
# If checking out older pre-2026-12-16 historical tags on Windows, pass `-c core.longpaths=true`.
# JDK 17, SDK package platforms;android-37.0, Rust and host dependencies.
# Linux picker: cargo on PATH, pkg-config and libwayland-dev.
./gradlew :nativra-io:desktopTest :nativra-file-picker:desktopTest
```

The imported toolchain uses Kotlin **2.4.20**, Compose **1.12.0**, AGP **9.4.0**
and Gradle **9.7.1**; library Android minSdk is 23 (sample 24). These are configured
versions, not a claim every target passes. See [verified commands and limitations](docs/testing/README.md)
before building. No build requires the Calf repository to remain online, but
standard public dependency registries are still required for an uncached build.
Do **not** run publication / release / deployment tasks without explicit owner
authorization. Neither publishing credentials nor a Maven namespace claim are
created by this migration.

## Maintainer knowledge base

- [Architecture and execution flows](docs/architecture/README.md)
- [Detailed module reviews](docs/modules/README.md) and [platforms](docs/platforms/README.md)
- [Findings, evidence and review coverage](docs/audit/README.md)
- [Tests and reproduction procedures](docs/testing/README.md)
- [Design decisions](docs/decisions/README.md) and [prioritized roadmap](docs/roadmap/README.md)
- [Migration, Git archive and original GitHub metadata](docs/migration/README.md)
- [Instructions for future agents](AGENTS.md)
- [Final migration / audit report](docs/audit/final-report.md)

Feature usage guides are preserved under `docs/`; their historical examples do
not establish correctness. The source audit takes precedence where they disagree.
Use this repository's [issues](https://github.com/Nativra/Nativra/issues)
for development. No Nativra demo/documentation site was intentionally
deployed. An [unintended legacy Pages deployment](docs/migration/pages-incident.md)
from the imported historical branch was discovered. The owner completed Unpublish;
the [verified closure of #171](docs/migration/pages-incident.md#verified-owner-resolution--2026-10-24-development-phase)
preserves that history. Pages redeployment remains prohibited.

## License and attribution

**Copyright 2023 Mohamed Rejeb.** Original copyrights and contributor history
are retained. Migration additions: copyright 2026 nativra contributors.
Licensed under [Apache-2.0](LICENSE), with [NOTICE](NOTICE) and
[third-party notices](THIRD_PARTY_NOTICES.md). Thanks to the original Calf authors,
[compose-cupertino](https://github.com/alexzhirkevich/compose-cupertino),
[AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass), Jodd and the
Cupertino icon font authors. This project is independently maintained and does
not imply their endorsement. The [unmodified original README](docs/migration/legacy/README.upstream.md)
and all historical documentation remain archived.
