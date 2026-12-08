plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.licensee)
    id("hotaru.dependency.lint")
    id("hotaru.metro")
}

android {
    namespace = "com.anthonyla.hotaru.quest"
    compileSdk = HotaruBuild.COMPILE_SDK
    defaultConfig {
        applicationId = "com.anthonyla.hotaru.quest"
        minSdk = HotaruBuild.MIN_SDK
        // The Horizon Store accepts no higher for an app with an immersive activity.
        //noinspection OldTargetApi
        targetSdk = 34
        versionCode = 4
        versionName = "0.1.2"
        //noinspection ChromeOsAbiSupport: the Spatial SDK ships arm64 only
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    signingConfigs {
        // The release key and its passwords stay out of the repo: set these in ~/.gradle/gradle.properties.
        create("release") {
            storeFile = providers.gradleProperty("hotaru.keystore").orNull?.let(::file)
            storePassword = providers.gradleProperty("hotaru.keystorePassword").orNull
            keyAlias = providers.gradleProperty("hotaru.keyAlias").orNull
            keyPassword = providers.gradleProperty("hotaru.keyPassword").orNull
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs["release"]
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    packaging {
        resources {
            excludes += "META-INF/INDEX.LIST"
            // AGP drops these by default; the licences want them shipped.
            excludes -= setOf("/META-INF/LICENSE", "/META-INF/LICENSE.txt", "/META-INF/NOTICE", "/META-INF/NOTICE.txt")
            merges += setOf("META-INF/LICENSE*", "META-INF/NOTICE*")
        }
    }
}

// MPL-2.0 app linking Meta's proprietary Spatial SDK: nothing copyleft beyond MPL may ship.
licensee {
    allow("Apache-2.0")
    allow("MIT")
    allowUrl("https://www.mit-license.org")
    allowUrl("https://www.gnu.org/licenses/lgpl-3.0.txt")
    allowUrl("https://developer.oculus.com/licenses/oculussdk/")
}

kotlin {
    jvmToolchain(HotaruBuild.JVM_TOOLCHAIN)
}

dependencies {
    implementation(projects.ui.screens)
    implementation(projects.infra.jellyfin)
    implementation(projects.infra.persistence)
    implementation(projects.platform.android)
    implementation(projects.platform.quest)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.coil.network.okhttp)
    runtimeOnly(libs.slf4j.android)     // the Jellyfin SDK's logging binding
    constraints {
        // material3 and Coil only ask for core 1.16; resolve the current release instead.
        implementation(libs.androidx.core.ktx)
    }
}
