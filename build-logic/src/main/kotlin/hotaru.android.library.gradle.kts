import org.gradle.accessors.dm.LibrariesForLibs

plugins {
    id("com.android.library")
    id("hotaru.dependency.lint")
}

val libs = the<LibrariesForLibs>()

android {
    namespace = project.hotaruNamespace
    compileSdk = HotaruBuild.COMPILE_SDK
    defaultConfig {
        minSdk = HotaruBuild.MIN_SDK
    }
}

kotlin {
    jvmToolchain(HotaruBuild.JVM_TOOLCHAIN)
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
}
