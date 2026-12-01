plugins {
    id("hotaru.kmp.library")
    id("hotaru.metro")
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

description = "Room 3 (KMP) stores for servers, accounts and settings (JSON blob in a preference table)."

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.core.application)
            api(libs.room.runtime)
            implementation(libs.sqlite.bundled)
            implementation(libs.kotlinx.serialization.json)
        }
        jvmTest.dependencies {
            implementation(libs.room.testing)
        }
    }
}

lint {
    // jvm lint doesn't see Room's KSP output as generated; the android target still checks common code
    disable += "RestrictedApi"
}

room3 {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    add("kspJvm", libs.room.compiler)
    add("kspAndroid", libs.room.compiler)
}
