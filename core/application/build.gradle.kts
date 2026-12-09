plugins {
    id("hotaru.kotlin.jvm")
    id("hotaru.metro")
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(projects.core.domain)
    api(libs.kotlinx.serialization.core)
    testImplementation(projects.infra.testing)
    testImplementation(libs.kotlinx.serialization.json)
}
