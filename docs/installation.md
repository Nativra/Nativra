<!-- Modified for Nativra migration (2026-10-24). -->
# Installation and source development

## Publication status

Nativra **`1.1.0`** is published on **Maven Central** under group
`io.github.nativra` across all 23 multiplatform modules (`android`, `desktop`, `js`, `wasmJs`,
`iosArm64`, `iosSimulatorArm64`). Branch snapshots remain unpublished.

```kotlin
// Maven Central coordinates (1.1.0):
implementation("io.github.nativra:nativra-ui:1.1.0")
implementation("io.github.nativra:nativra-file-picker:1.1.0")
implementation("io.github.nativra:nativra-permissions-camera:1.1.0")
implementation("io.github.nativra:nativra-navigation:1.1.0")
implementation("io.github.nativra:nativra-geo:1.1.0")
```

Historical Calf Maven coordinates and tags do **not** designate Nativra builds; their history is
[archived](migration/legacy/installation.upstream.md).

## Work with the checked-in source

Clone this independent repository and use its sample projects / Gradle project
dependencies (`projects.nativraUi`, `projects.nativraFilePicker`, etc.). This avoids any
runtime or source-fetch dependency on the original repository.

```sh
git clone https://github.com/Nativra/Nativra.git
cd Nativra
# All tracked paths on main/development are kept <=180 chars for Windows out-of-the-box clones.
# Pass `-c core.longpaths=true` on Windows only if checking out older historical tags.
./gradlew :nativra-io:desktopTest :nativra-file-picker:desktopTest
# These require an appropriate local graphical / Android / browser environment:
./gradlew :sample:desktop:run
./gradlew :sample:android:assembleDebug
./gradlew :sample:web-wasm:wasmJsBrowserDevelopmentRun
```

Required baseline: JDK 17; Kotlin 2.4.20; Compose 1.12.0; Gradle 9.7.1; Android
SDK 37 and AGP 9.4.0; library minSdk 23, sample minSdk 24. Desktop picker/share
builds need Rust on PATH and native host packages. A Debian/Ubuntu development
host needs `pkg-config`, `libgtk-3-dev` and `libwayland-dev`; headless desktop tests
also need Xvfb. The official SDK package is `platforms;android-37.0`, while the
source remains `compileSdk = 37`. Apple builds require macOS/Xcode and the iOS SDK. Do not assume a
sample compile or an isolated JVM probe verifies a native device flow. Exact
attempts, overrides, results and blocked checks are in [testing](testing/README.md).

## Desktop WebView and JavaFX

The source builds and desktop sample use OpenJFX `21.0.13` from Maven Central by
default. A published Nativra WebView uses JavaFX as `compileOnly`. Desktop
apps provide all six JavaFX modules (`base`, `graphics`, `controls`, `media`,
`web`, `swing`) at one group and version for their target. Choose `linux`,
`linux-aarch64`, `mac`, `mac-aarch64` or `win`. In the checked upstream 21u
versions, WebView Stop can cancel the JavaFX worker while its pending network
request remains open.

To opt into the private cancellation fallback, stage the exact reviewed
source-built JARs and their notices using the
[fallback staging instructions](../tests/dependency/javafx-http2-cancellation/README.md).
Select the resulting host-specific local Maven repository in the source build.

```bash
./gradlew :nativra-webview:desktopTest -PnativraJavaFxFallbackRepository=/path/to/private-javafx
./gradlew :sample:desktop:run -PnativraJavaFxFallbackRepository=/path/to/private-javafx
```

The Gradle helper checks the SHA-256 pins and required notice files before
configuring the fallback. The six coordinates use
`io.github.apdelrahman1911.nativecmpkit.openjfx:javafx-<module>:21.0.13.1-nativecmpkit.1:<classifier>`.
An independent app can run the same `fallback_repository.py verify` preflight
against its read-only stage, then add that file-backed Maven repository with
Gradle's `exclusiveContent` scoped to the fallback group, using POM metadata.
Declare all six classifier artifacts explicitly and keep `org.openjfx` off the
app's compile and runtime classpaths. Choose the app's target classifier when
cross-packaging.

Keep the GPLv2 with Classpath exception, `ADDITIONAL_LICENSE_INFO`,
`ASSEMBLY_EXCEPTION`, `NOTICE.md`, and module-specific notices with the private
runtime. External redistribution requires the complete matching Java and native
corresponding source, build and installation scripts, and applicable third-party
notices and terms. The fallback is unpublished and the retained CI provenance
has limits. See the
[adoption record](development/openjfx-fallback-adoption-20261203.md).

## Project names and imports

Use `io.github.nativra.*` imports and `:nativra-*`
Gradle paths. The [identity manifest](migration/current-identity.json) lists the
projects with Maven publication configuration.

iOS consumers of native UI must export `projects.nativraUi` from their
shared framework, as the sample does. The sample generates and imports the
`Nativra` framework.

The historical Calf API remains documented in the migration archive.
