plugins {
    id("hotaru.kotlin.jvm")
    id("hotaru.metro")
}

dependencies {
    api(projects.core.application)
    testImplementation(projects.infra.testing)
}
