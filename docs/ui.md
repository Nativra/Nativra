---
render_macros: true
---
<!-- Modified for nativra migration (2026-10-24): independent coordinates / project references; inherited APIs retained. -->
# Adaptive UI

> **nativra migration:** new coordinates are **unpublished**. See [installation](installation.md) and the [source audit](audit/README.md). Historical Nativra version claims are preserved, not certified as nativra releases.

## Installation


| Kotlin version | Compose version | Historical upstream Calf version |
|----------------|-----------------|--------------|
| 2.4.20         | 1.12.0          | 0.14.0       |
| 2.4.10         | 1.11.1          | 0.13.0       |
| 2.3.20         | 1.10.3          | 0.12.0       |
| 2.3.20         | 1.10.3          | 0.11.0       |
| 2.3.20         | 1.10.3          | 0.10.0       |
| 2.2.21         | 1.9.2           | 0.9.0        |
| 2.1.21         | 1.8.0           | 0.8.0        |
| 2.1.10         | 1.7.3           | 0.7.1        |
| 2.1.0          | 1.7.3           | 0.7.0        |
| 2.0.21         | 1.7.0           | 0.6.1        |
| 2.0.10         | 1.6.11          | 0.5.5        |
| 1.9.22         | 1.6.0           | 0.4.1        |
| 1.9.21         | 1.5.11          | 0.3.1        |
| 1.9.20         | 1.5.10          | 0.2.0        |
| 1.9.0          | 1.5.0           | 0.1.1        |

> **Android:** Nativra 0.14.0+ is built on Compose Multiplatform 1.12, whose Android artifacts require `compileSdk = 37` (Android Gradle Plugin 9.4 is the first release that supports it). Nativra's Android `minSdk` stays 23.

Add the following dependency to your module `build.gradle.kts` file:

```kotlin
api("io.github.nativra:nativra-ui:{{ nativra_version }}")
```

If you are using `nativra-ui` artifact, make sure to export it to binaries:

#### Regular Framework
```kotlin
kotlin {
    targets
        .filterIsInstance<KotlinNativeTarget>()
        .filter { it.konanTarget.family == Family.IOS }
        .forEach {
            it.binaries.framework {
                export("io.github.nativra:nativra-ui:{{ nativra_version }}")
            }
        }
}
```

#### CocoaPods
```kotlin
kotlin {
    cocoapods {
        framework {
            export("io.github.nativra:nativra-ui:{{ nativra_version }}")
        }
    }
}
```

> **Important:** Exporting `nativra-ui` to binaries is required to make it work on iOS.

## Components

Nativra UI provides a set of adaptive UI components that adapt to the platform they are running on. Here's a list of available components:

- [AdaptiveAlertDialog](ui/adaptive-alert-dialog.md) - A dialog that adapts to the platform it is running on (including cross-platform text-field form dialogs)
- [AdaptiveBottomSheet](ui/adaptive-bottom-sheet.md) - A bottom sheet that adapts to the platform it is running on
- [AdaptiveButton](ui/adaptive-button.md) - A button using Liquid Glass / Cupertino on iOS and Material3 elsewhere
- [AdaptiveCircularProgressIndicator](ui/adaptive-circular-progress-indicator.md) - A circular progress indicator that adapts to the platform it is running on
- [AdaptiveClickable](ui/adaptive-clickable.md) - A clickable modifier that replaces indication on iOS with scaling effect
- [AdaptiveDatePicker](ui/adaptive-date-picker.md) - Inline, compact, and range date pickers adapting to the platform
- [AdaptiveDropDown](ui/adaptive-drop-down.md) - Native iOS `UIMenu` pull-down menu and Material3 `DropdownMenu`
- [AdaptiveIconButton](ui/adaptive-icon-button.md) - Transparent native icon button on iOS and Material3 `IconButton` elsewhere
- [AdaptiveNavigationBar](ui/adaptive-navigation-bar.md) - Native iOS `UITabBar` and Material3 `NavigationBar`
- [AdaptiveSlider](ui/adaptive-slider.md) - Liquid Glass / Cupertino slider on iOS and Material3 `Slider` elsewhere
- [AdaptiveSwitch](ui/adaptive-switch.md) - Liquid Glass / Cupertino switch on iOS and Material3 `Switch` elsewhere
- [AdaptiveTimePicker](ui/adaptive-time-picker.md) - A time picker that adapts to the platform it is running on
- [AdaptiveToolbar](ui/adaptive-toolbar.md) - Native iOS toolbar and Material3 action bar
- [AdaptiveTopBar](ui/adaptive-top-bar.md) - Native iOS `UINavigationBar` and Material3 `TopAppBar`
