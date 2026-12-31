import org.gradle.api.Project

object HotaruBuild {
    const val COMPILE_SDK = 37
    const val COMPILE_SDK_MINOR = 2
    const val MIN_SDK = 34
    const val JVM_TOOLCHAIN = 21
}

val Project.hotaruNamespace: String
    get() = "com.anthonyla.hotaru." + path.removePrefix(":").replace(':', '.')
