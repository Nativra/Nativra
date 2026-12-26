// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType.DEBUG
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeHostTest
import org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest
import java.time.Duration
import org.gradle.api.tasks.testing.Test

plugins {
    id("compose.multiplatform")
    id("module.publication")
}

val desktopJavaFx = project.javaFxDependencies()

kotlin {
    sourceSets.matching { it.name == "androidDeviceTest" }.configureEach {
        dependencies {
            implementation(libs.junit)
            implementation(libs.androidx.test.runner)
            implementation(libs.androidx.test.core)
            implementation(libs.androidx.test.junit)
            implementation(libs.androidx.core)
            implementation(libs.androidx.compose.ui.test.junit4)
            implementation(libs.androidx.compose.ui.test.manifest)
        }
    }

    sourceSets.named("androidHostTest").dependencies {
        implementation(libs.junit)
        implementation(libs.robolectric)
        implementation(libs.androidx.compose.ui.test.junit4)
        implementation(libs.androidx.compose.ui.test.manifest)
    }

    sourceSets.commonTest.dependencies {
        implementation(libs.kotlinx.coroutines.test)
    }

    targets.withType<KotlinNativeTarget>()
        .matching { it.konanTarget.family.isAppleFamily }
        .configureEach {
            compilations.getByName("main") {
                cinterops.create("nskeyvalueobserving") {
                    definitionFile = file("src/iosMain/cinterop/nskeyvalueobserving.def")
                }
            }
        }
    // Test-only genuine UIKit host: WebKit/interop lifecycle requires UIApplicationMain,
    // not a command-line KLIB/Skiko scene or the sample app. Public binaries stay unchanged.
    targets.withType<KotlinNativeTarget>().matching { it.name == "iosSimulatorArm64" }.configureEach {
        binaries.test("application", listOf(DEBUG)) {
            freeCompilerArgs += listOf("-entry", "io.github.nativra.ui.web.internal.nativeApplicationMain")
        }
        val application = binaries.getTest("application", DEBUG)
        tasks.register<KotlinNativeHostTest>("iosSimulatorArm64ApplicationTest") {
            group = "verification"
            description = "Actual library WKWebView tests in an owned UIKit application with KGP's real JUnit parser."
            executable(rootProject.file("scripts/ci/ios_ui_application.py"))
            dependsOn(application.linkTaskProvider)
            args = listOf("--binary", application.outputFile.absolutePath)
            targetName = "iosSimulatorArm64"
            ignoreFailures = false
            ignoreRunFailures = false
            binaryResultsDirectory.set(layout.buildDirectory.dir("test-results/$name/binary"))
            reports.html.outputLocation.set(layout.buildDirectory.dir("reports/tests/$name"))
            reports.junitXml.required.set(true)
            reports.junitXml.outputLocation.set(layout.buildDirectory.dir("test-results/$name"))
            timeout.set(Duration.ofSeconds(2400))
            outputs.upToDateWhen { false }
            outputs.doNotCacheIf("WebView application requires actual fresh native execution") { true }
            onlyIf("UIKit simulator applications require macOS") { System.getProperty("os.name") == "Mac OS X" }
            doFirst {
                val identifier = providers.gradleProperty("nativraSimulatorDevice").orNull
                    ?: error("Select an actual booted simulator with nativraSimulatorDevice")
                check(Regex("[0-9A-Fa-f]{8}(-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}").matches(identifier))
                environment("NATIVRA_UIKIT_SIMULATOR", identifier)
                environment("NATIVRA_UIKIT_RESULT_ROOT",
                    providers.environmentVariable("NATIVRA_UIKIT_RESULT_ROOT").orNull
                        ?: "build/ci-verification/native-webview-application")
                logger.lifecycle("NATIVRA_TEST_SIMULATOR task=$path device=$identifier host=genuine-uikit-application")
            }
        }
    }
    sourceSets.commonMain.dependencies {
        implementation(libs.compose.foundation)
        implementation(libs.compose.material3)
        implementation(libs.kotlinx.coroutines.core)
    }

    sourceSets.androidMain.dependencies {
        implementation(libs.activity.compose)
        implementation(libs.kotlinx.coroutines.android)
    }

    sourceSets.desktopMain.dependencies {
        // Do not encode the publisher's OS in the published POM/module metadata.
        // Applications supply all six adopted Nativra OpenJFX modules for their own host.
        // The explicitly labeled stock-prepublication mode is source-build compatibility only.
        desktopJavaFx.forEach { compileOnly(it) }
        implementation(libs.kotlinx.coroutines.swing)
    }

    sourceSets.desktopTest.dependencies {
        desktopJavaFx.forEach { implementation(it) }
        implementation(compose.desktop.currentOs)
    }

    sourceSets.webMain.dependencies {
        api(libs.kotlinx.browser)
    }
}

val desktopSecurityClass = "io.github.nativra.ui.web.DesktopWebViewTlsRenderingAcceptanceTest"
val desktopSecurityMethod = "trustedHttpsPaintsTwoAuthoredDocumentsAndUntrustedCertificateFailsBeforeHttpOnTheSameOwner"
val desktopCookieSelector = "io.github.nativra.ui.web.JavaFxCookieIntegrationTest.realNativeLoginSurvivesLibraryCookieReadsAndHttpOnlyNeverLeaksIntoDocumentCookie"
val desktopPolicySelector = "io.github.nativra.ui.web.DesktopWebViewIdentityAcceptanceTest.actualFxTypedValuesOffMainAndThrowingOrDetachedCallbacksAreExactlyOnce"
val desktopMediaSelector = "io.github.nativra.ui.web.DesktopWebViewLifetimeTest.disposingARealWindowClosesItsSlowConnectionAndStopsTheLiveMediaDocument"
val desktopSecurityFocus = providers.gradleProperty("nativraDesktopSecurityFocus").orNull
val desktopSecuritySelectors = when (desktopSecurityFocus) {
    null -> emptyList()
    "tls-rendering" -> listOf("$desktopSecurityClass.$desktopSecurityMethod")
    "tls-rendering-cookies-policy" -> listOf("$desktopSecurityClass.$desktopSecurityMethod", desktopCookieSelector, desktopPolicySelector)
    "tls-rendering-cookies-policy-media" -> listOf("$desktopSecurityClass.$desktopSecurityMethod", desktopCookieSelector, desktopPolicySelector, desktopMediaSelector)
    "policy-macos-recovery" -> listOf(desktopPolicySelector)
    "tls-windows-recovery" -> listOf("$desktopSecurityClass.$desktopSecurityMethod")
    else -> error("Unknown finite Desktop security focus; no arbitrary class or whole-suite fallback")
}

tasks.withType<Test>().matching { it.name == "desktopTest" }.configureEach {
    if (desktopSecurityFocus == null) {
        // Never auto-enable a process-global test trust lease in an ordinary worker.
        filter { excludeTestsMatching(desktopSecurityClass) }
    } else {
        // Each selected class has exactly one selected method; no second class can
        // reuse HTTP2Loader's static fixture-trusted HttpClient or a cookie handler.
        maxParallelForks = 1
        forkEvery = 1L
        systemProperty("nativra.desktop.security.worker", "one-selected-class")
        filter {
            setIncludePatterns(*desktopSecuritySelectors.toTypedArray())
            isFailOnNoMatchingTests = true
        }
    }
}

// Missing-only cookie scope. Environment-dependent wire bodies stay parked in
// every ordinary profile until genuine DNS/TLS/engine ownership is qualified.
val cookieCommonJdkFocus = providers.gradleProperty("nativraCookieCommonJdkFocus").orNull
check(cookieCommonJdkFocus == null || cookieCommonJdkFocus == "common-jdk4") {
    "Unknown finite cookie focus; no native, engine or whole-suite fallback"
}
val cookieCommonJdkSelectors = listOf(
    "io.github.nativra.ui.web.CookieHeaderMultiplicityTest.requestCookieParsingRetainsDuplicateNamesAndEqualValues",
    "io.github.nativra.ui.web.CookieHeaderMultiplicityTest.nestedPathAndDomainScopeStillApplyToDuplicateCookieIdentities",
    "io.github.nativra.ui.web.DesktopCookieRequestParityTest.realJdkRequestHeadersAndLibraryResultsKeepDuplicateNamesAcrossPathAndDomainScopes",
    "io.github.nativra.ui.web.DesktopCookieRequestParityTest.anOwnedJdkHandlerSelectingOneEqualValueOccurrenceDoesNotInventTwoResults",
)
tasks.withType<Test>().matching { it.name == "desktopTest" }.configureEach {
    filter { excludeTestsMatching("io.github.nativra.ui.web.DesktopCookieWireAcceptanceTest.*") }
    if (cookieCommonJdkFocus != null) {
        check(desktopSecurityFocus == null) { "Cookie common/JDK4 cannot borrow a native security worker" }
        maxParallelForks = 1
        filter {
            setIncludePatterns(*cookieCommonJdkSelectors.toTypedArray())
            isFailOnNoMatchingTests = true
        }
    }
}
// Exact classes only: retain normal source-set inheritance and every other
// native/browser test. No Ignore, forced skip or process/trust activation.
val cookieWireAcceptance = providers.gradleProperty("nativraCookieWireAcceptance").orNull == "true"
tasks.withType<KotlinNativeTest>().configureEach {
    if (!cookieWireAcceptance) {
        filter.excludeTestsMatching("io.github.nativra.ui.web.IosCookieWireAcceptanceTest.*")
    }
}
tasks.withType<KotlinJsTest>().configureEach {
    filter.excludeTestsMatching("io.github.nativra.ui.web.BrowserCookieWireAcceptanceTest.*")
}
