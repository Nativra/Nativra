# Changelog

All notable changes to **Nativra** (`io.github.nativra:nativra-*`) are documented in this file.

## [1.1.0] - 2026-12-26

### Added
- **Native Form `AdaptiveAlertDialog` (`#189`):** Cross-platform text-field form overload supporting native iOS `UIAlertController` text fields and Material 3 form dialogs.
- **Native iOS `AdaptiveSearchBar` & `AdaptiveMenuButton` (`#198`):** Genuine native `UISearchBar` (`UISearchBarStyleMinimal`) with Dynamic Type sizing, IME composition handling, and RTL/theme parity; genuine native `UIButton(showsMenuAsPrimaryAction = true)` `AdaptiveMenuButton` with `UIMenu` generation guards and post-dismissal `CAMetalLayer` redraw kickstarts.
- **Live Two-Tier `LayerBackdrop` in `AdaptiveScaffold` (`#198`, `#207`):** Zero-recursion `surfaceBackdrop` and viewport-sized `contentBackdrop` so iOS 26+ Liquid Glass controls refract live content while preserving remembered state across Reduce Transparency toggles.
- **Binary Compatibility Validator Baselines (`#194`):** Checked in BCV `api/` dumps (69 files) across all 23 publishable modules × 6 targets (`android`, `desktop`, `iosArm64`, `iosSimulatorArm64`, `js`, `wasmJs`) with `checkKotlinAbi` enforced in CI.

### Fixed
- **iOS 26 UIKit & Liquid Glass Fidelity (`#184`, `#185`, `#186`, `#187`, `#190`, `#199`, `#202`, `#207`):**
  - Eliminated `AdaptiveDropDown` `UIMenu` dismissal `CAMetalLayer` presentation stalls and interop cutouts (`placedAsOverlay = true`), and skipped empty inline sections.
  - Preserved native iOS 26 white Liquid Glass thumbs on `AdaptiveSwitch` & `AdaptiveSlider` (zero dark outlines, properly dimmed disabled thumbs/borders, crisp discrete tick contrast, and legible `thumbContent` icon colors).
  - Removed sharp-cornered opaque gray `UIKitView` boxes on `AdaptiveCompactDatePicker` and aligned compact pills cleanly.
  - Fixed `LiquidGlassButton` Row spacing parity, reduced-transparency button contrast/disabled text attenuation, and `AdaptiveIconButton` rendering on colored banners.
  - Isolated `AdaptiveBottomSheet` modal `ComposeUIViewController`s from parent `LocalBackdrop`, broke Kotlin↔ObjC retain cycles in `AlertDialogManager` and date/time picker delegates, guarded `UISearchBar` against redundant UIKit field-editor mutations during `imePadding()` recompositions, fixed unfocused iOS Cancel visibility and CJK IME resets, fixed `AdaptiveMenuButton` & `AdaptiveSearchBar` Material parity, and snapped `AdaptiveTabRow` indicator on initial composition.
- **Permissions (`#23`, `#191`, `#197`, `#208`):**
  - Migrated iOS Wi-Fi/local-network probing from deprecated `NSNetService` to `Network.framework` (`nw_browser` + `nw_listener`) with `kDNSServiceErr_PolicyDenied = -65570` detection, UUID-suffixed probe names, preserved passive observation (zero Bonjour probes on passive reads), and clean `ON_RESUME` outcome invalidation in `CallbackPermissionState`.
  - Added fail-closed localized iOS `Info.plist` usage-description pre-checks across Camera, Microphone, Gallery, Contacts, Bluetooth, Location, and BackgroundLocation delegates, and aligned Calendar missing-key reporting to `ConfigurationError`.
  - Scoped Android `Permission.BluetoothLe` to `maxSdkVersion = 30`, moved Android Binder IPC (`PackageManager` / `LocationManager`) off the main thread onto a process-scoped cache without capturing `Activity` contexts, fixed concurrent forced-refresh race, and populated location diagnostics for custom permissions with location grants in `additionalPermissions`.
- **Web & Platform I/O (`#192`, `#196`, `#208`):**
  - Sliced browser `Blob`/`File` to `maxBytes + 1` via `Double` arithmetic in JS/WasmJS `KmpFile.readByteArray(maxBytes)` (eliminating 4× memory amplification and growing-file races) and routed Web `KmpFileFetcher` (Coil) through bounded reads.
  - Hardened iOS `WKWebView`, Desktop Rust/JNI file picker/share bridges, and camera picker lifecycle.
- **API & Publishing Hygiene (`#195`, `#205`, `#206`, `#209`, `#210`):**
  - Exposed transitive `api` dependencies for public ABI types (`kyant.backdrop` in `nativra-ui`, `kotlinx.browser` in `nativra-webview`, `coil` in `nativra-file-picker-coil`).
  - Reconciled CI workflows to strictly `0` `macos-*` runners on `ios-linux/darwinkit@v1.2.5` + `ui-test-actions@v5.9.0`, fixed Maven Central publish workflow SDK cleanup ordering, K/N Gradle flags, wave preflight, and tag-version validation, and fixed sample screen lifecycle races.

## [1.0.0] - 2026-12-19

- First stable Nativra `io.github.nativra:nativra-*` release across all 23 multiplatform modules (`android`, `desktop`, `js`, `wasmJs`, `iosArm64`, `iosSimulatorArm64`) on Maven Central.
