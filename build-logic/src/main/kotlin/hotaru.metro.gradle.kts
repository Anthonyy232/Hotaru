import dev.zacsweers.metro.gradle.MetroPluginExtension
import org.gradle.accessors.dm.LibrariesForLibs

// Metro needs the Kotlin plugin, which is unavailable during accessor generation.
apply(plugin = "dev.zacsweers.metro")

val libs = the<LibrariesForLibs>()

configure<MetroPluginExtension> {
    interop { includeJakarta() }
}

dependencies {
    add(
        if (plugins.hasPlugin("org.jetbrains.kotlin.multiplatform")) "commonMainImplementation" else "implementation",
        libs.jakarta.inject,
    )
}
