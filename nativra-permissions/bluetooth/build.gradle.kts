plugins {
    id("compose.multiplatform")
    id("module.publication")
}

kotlin {
    sourceSets.named("androidHostTest").dependencies {
        implementation(libs.activity.compose)
        implementation(libs.junit)
        implementation(libs.robolectric)
    }

    sourceSets.commonTest.dependencies {
        implementation(libs.kotlinx.coroutines.core)
    }

    sourceSets.commonMain.dependencies {
        api(projects.nativraPermissions.nativraPermissionsCore)
    }
}
