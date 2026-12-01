plugins {
    id("hotaru.kotlin.jvm")
    id("hotaru.metro")
}

dependencies {
    implementation(projects.core.application)
    // named outright: the root coordinate resolves to the SDK's Android variant in the app, which demands a Context
    implementation(libs.jellyfin.core.jvm)
    implementation(libs.okhttp)
    testImplementation(projects.infra.testing)
    // The SDK logs through slf4j but ships no binding; hosts pick one, tests use the simple logger.
    testRuntimeOnly(libs.slf4j.simple)
}
