// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
import java.time.Duration
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType.DEBUG
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeHostTest

plugins {
    id("compose.multiplatform")
    id("module.publication")
}

kotlin {
    sourceSets.commonMain.dependencies {
        implementation(projects.nativraCore)
        implementation(libs.compose.foundation)
        implementation(libs.compose.material3)
        implementation(libs.kotlinx.coroutines.core)
    }

    sourceSets.commonTest.dependencies {
        implementation(libs.kotlin.test)
        implementation(libs.kotlinx.coroutines.test)
    }

    // Shared library-level Material dialog scenarios, not sample application tests.
    sourceSets.named("materialTest").dependencies {
        implementation(libs.compose.ui.test)
        // UI's runtime-only navigation bridge is not a test compile dependency.
        // Exercise its public input/handler path without exporting a new library API.
        implementation(libs.jetbrains.navigationevent.compose)
    }

    sourceSets.named("androidHostTest").dependencies {
        implementation(libs.junit)
        implementation(libs.robolectric)
        implementation(libs.androidx.compose.ui.test.junit4)
        implementation(libs.androidx.compose.ui.test.manifest)
    }

    sourceSets.matching { it.name == "androidDeviceTest" }.configureEach {
        dependencies {
            implementation(libs.junit)
            implementation(libs.androidx.test.runner)
            implementation(libs.androidx.test.core)
            implementation(libs.androidx.test.junit)
            implementation(libs.androidx.compose.ui.test.junit4)
            implementation(libs.androidx.compose.ui.test.manifest)
        }
    }

    sourceSets.iosTest.dependencies {
        implementation(libs.compose.ui.test)
    }

    // Compile only the exact source-bound original input callbacks/descriptors in
    // library iosTest. Never depend on the sample module or execute a sample app.
    sourceSets.getByName("iosTest").kotlin.srcDir(rootProject.file("sample/common/src/commonMain/kotlin/io.github.nativra.sample/alertinput"))

    sourceSets.desktopTest.dependencies {
        implementation(libs.compose.ui.test)
        implementation(compose.desktop.currentOs)
    }

    sourceSets.androidMain.dependencies {
        implementation(libs.activity.compose)
        implementation(libs.kotlinx.coroutines.android)
    }

    sourceSets.desktopMain.dependencies {
        implementation(libs.kotlinx.coroutines.swing)
    }

    sourceSets.iosMain.dependencies {
        api(libs.kyant.backdrop)
        implementation(libs.kyant.shapes)
    }

    // Both test executables share the generated suites. Each selects the
    // tests its simulator process can host. Public binaries are unchanged.
    targets.withType<KotlinNativeTarget>().matching { it.name == "iosSimulatorArm64" }.configureEach {
        binaries.getTest(DEBUG).freeCompilerArgs += listOf(
            "-entry", "io.github.nativra.ui.internal.nativeSimulatorMain",
        )
        val imageMemoryMode = providers.gradleProperty("nativraImageMemoryDiagnostics").orNull
        require(imageMemoryMode == null || imageMemoryMode in setOf("true", "darwin-tools")) {
            "Select the finite strict-runtime or independent Darwin-tool verification mode"
        }
        binaries.test("application", listOf(DEBUG)) {
            freeCompilerArgs += listOf("-entry", "io.github.nativra.ui.internal.nativeApplicationMain")
            // Opt-in verification binary only; never alter public frameworks or their defaults.
            if (imageMemoryMode == "true") {
                binaryOption("runtimeAssertionsMode", "panic")
                binaryOption("checkStateAtExternalCalls", "true")
            }
            // Darwin-only is a separate supported-tool attempt, not disabling or
            // repairing the failed strict profile. Do not override binary defaults.
        }
        val application = binaries.getTest("application", DEBUG)
        tasks.register<KotlinNativeHostTest>("iosSimulatorArm64ApplicationTest") {
            group = "verification"
            description = "Fresh library tests in an owned genuine UIKit simulator application, with KGP's real JUnit parser."
            executable(rootProject.file("scripts/ci/ios_ui_application.py"))
            dependsOn(application.linkTaskProvider)
            args = listOf("--binary", application.outputFile.absolutePath) +
                if (imageMemoryMode == "darwin-tools") listOf("--image-diagnostics", "darwin-tools") else emptyList()
            targetName = "iosSimulatorArm64"
            ignoreFailures = false
            ignoreRunFailures = false
            binaryResultsDirectory.set(layout.buildDirectory.dir("test-results/$name/binary"))
            reports.html.outputLocation.set(layout.buildDirectory.dir("reports/tests/$name"))
            reports.junitXml.required.set(true)
            reports.junitXml.outputLocation.set(layout.buildDirectory.dir("test-results/$name"))
            timeout.set(Duration.ofSeconds(2400))
            outputs.upToDateWhen { false }
            outputs.doNotCacheIf("UIKit test application requires actual fresh execution") { true }
            onlyIf("UIKit simulator applications require macOS") { System.getProperty("os.name") == "Mac OS X" }
            doFirst {
                val identifier = providers.gradleProperty("nativraSimulatorDevice").orNull
                    ?: error("Select an actual booted simulator with nativraSimulatorDevice")
                check(Regex("[0-9A-Fa-f]{8}(-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}").matches(identifier)) {
                    "Use the task-recorded UDID, not a default device alias"
                }
                environment("NATIVRA_UIKIT_SIMULATOR", identifier)
                environment("NATIVRA_UIKIT_RESULT_ROOT",
                    providers.environmentVariable("NATIVRA_UIKIT_RESULT_ROOT").orNull
                        ?: "build/ci-verification/native-ui-application")
                logger.lifecycle("NATIVRA_TEST_SIMULATOR task=$path device=$identifier host=genuine-uikit-application")
            }
        }
        // Opt-in UI650 outcome isolation only. Reuse the same unchanged genuine
        // application binary/transport, but never share the nine/one XML task,
        // binary result tree, receipt root or timeout with the legacy ten task.
        val splitApplications = mapOf(
            "iosSimulatorArm64UiNineApplicationTest" to
                ("ui-native-related-nine-ios26plus" to "native-ui-nine-application"),
            "iosSimulatorArm64AdaptiveCustomizationApplicationTest" to
                ("ui-native-adaptive-customization-ios26plus" to "native-adaptive-customization-application"),
        )
        splitApplications.forEach { (taskName, binding) ->
            tasks.register<KotlinNativeHostTest>(taskName) {
                group = "verification"
                description = "Independent exact UI650 nine or customization-one outcomes in an owned genuine UIKit application."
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
                outputs.doNotCacheIf("Split UIKit outcomes require their independent actual fresh execution") { true }
                onlyIf("UIKit simulator applications require macOS") { System.getProperty("os.name") == "Mac OS X" }
                doFirst {
                    check(providers.gradleProperty("nativraUiSplitFocus").orNull == binding.first &&
                        imageMemoryMode == null) {
                        "Each split task requires only its exact UI650 focus, not another diagnostic fixture"
                    }
                    val identifier = providers.gradleProperty("nativraSimulatorDevice").orNull
                        ?: error("Select an actual booted simulator with nativraSimulatorDevice")
                    check(Regex("[0-9A-Fa-f]{8}(-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}").matches(identifier)) {
                        "Use the task-recorded UDID, not a default device alias"
                    }
                    environment("NATIVRA_UIKIT_SIMULATOR", identifier)
                    environment("NATIVRA_UIKIT_RESULT_ROOT",
                        providers.environmentVariable("NATIVRA_UIKIT_RESULT_ROOT").orNull
                            ?: "build/ci-verification/${binding.second}")
                    logger.lifecycle("NATIVRA_TEST_SIMULATOR task=$path device=$identifier host=genuine-uikit-application")
                }
            }
        }
    }
}
