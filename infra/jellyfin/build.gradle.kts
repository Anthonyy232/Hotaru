plugins {
    id("hotaru.kmp.library")
    id("hotaru.metro")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.core.application)
            implementation(libs.jellyfin.core)
            implementation(libs.okhttp)
        }
        jvmTest.dependencies {
            implementation(projects.infra.testing)
            // The SDK logs through slf4j but ships no binding; hosts pick one, tests use the simple logger.
            runtimeOnly(libs.slf4j.simple)
        }
    }
}
