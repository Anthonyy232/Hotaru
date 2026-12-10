import org.gradle.accessors.dm.LibrariesForLibs

plugins {
    id("com.android.library")
    id("hotaru.dependency.lint")
}

val libs = the<LibrariesForLibs>()

android {
    namespace = project.hotaruNamespace
    compileSdk {
        version = release(HotaruBuild.COMPILE_SDK) { minorApiLevel = HotaruBuild.COMPILE_SDK_MINOR }
    }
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
