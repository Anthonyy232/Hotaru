import dev.zacsweers.metro.gradle.MetroPluginExtension
import org.gradle.accessors.dm.LibrariesForLibs

// Applied imperatively: the Metro plugin needs the Kotlin plugin, which the accessor generation for a plugins block lacks.
apply(plugin = "dev.zacsweers.metro")

val libs = the<LibrariesForLibs>()

configure<MetroPluginExtension> {
    interop { includeJakarta() }
}

dependencies {
    add(if (plugins.hasPlugin("org.jetbrains.kotlin.multiplatform")) "commonMainImplementation" else "implementation", libs.jakarta.inject)
}
