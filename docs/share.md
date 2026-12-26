---
render_macros: true
---
<!-- Modified for Nativra migration (2026-10-24): independent coordinates / project references; inherited APIs retained. -->
# Content Sharing

> **Maven Central (`io.github.nativra:nativra-share:{{ nativra_version }}`):** See [installation](installation.md) for setup across Android, iOS, Desktop, and Web.

`nativra-share` provides cross-platform content sharing using the platform's native share mechanism.

## Installation


```kotlin
// build.gradle.kts
commonMain.dependencies {
    implementation("io.github.nativra:nativra-share:{{ nativra_version }}")
}
```

## Quick Start

```kotlin
@OptIn(ExperimentalNativraApi::class)
@Composable
fun ShareButton() {
    val shareLauncher = rememberShareLauncher { result ->
        when (result) {
            ShareResult.Success -> println("Shared successfully")
            ShareResult.Dismissed -> println("User dismissed")
            ShareResult.Unavailable -> println("Sharing unavailable")
        }
    }

    Button(onClick = {
        shareLauncher.launch(ShareContent.Text(text = "Hello from Nativra!"))
    }) {
        Text("Share")
    }
}
```

## ShareContent Types

### Text

Share plain text with an optional email subject:

```kotlin
shareLauncher.launch(
    ShareContent.Text(
        text = "Check out this library!",
        subject = "Nativra Library",
    )
)
```

### URL

Share a URL. On iOS, this may show a rich link preview:

```kotlin
shareLauncher.launch(
    ShareContent.Url(
        url = "https://github.com/Nativra/Nativra",
    )
)
```

### File

Share a single file with its MIME type:

```kotlin
shareLauncher.launch(
    ShareContent.File(
        file = kmpFile,
        mimeType = "image/png",
    )
)
```

### Multiple Files

Share multiple files:

```kotlin
shareLauncher.launch(
    ShareContent.Files(
        files = listOf(file1, file2),
        mimeType = "image/*",
    )
)
```

## Platform Behavior

| Platform | Mechanism | Text/URL | Files |
|----------|-----------|----------|-------|
| Android  | `Intent.createChooser()` | Native share sheet | Via content URIs |
| iOS      | `UIActivityViewController` | Native share sheet | Via file URLs |
| Desktop (macOS) | `NSSharingServicePicker` | Native share sheet | Native share sheet |
| Desktop (Windows/Linux) | Clipboard / `Desktop.browse()` | Clipboard copy (URLs open in browser) | Opens with default app |
| Web      | `navigator.share()` API | Native share or clipboard fallback | Via Web Share API (if browser supports it) |

## ShareResult

The `onResult` callback receives one of:

| Result | Meaning |
|--------|---------|
| `ShareResult.Success` | Content was shared (or action completed on desktop) |
| `ShareResult.Dismissed` | User dismissed the share sheet without sharing |
| `ShareResult.Unavailable` | Sharing is not available; a fallback (e.g., clipboard) may have been used |

!!! note "iPad"
    On iPad, the share sheet is presented as a popover anchored to the center of the screen.
