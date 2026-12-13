plugins {
    id("hotaru.kmp.library")
    id("hotaru.metro")
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.core.application)
            api(libs.room.runtime)
            implementation(libs.kotlinx.serialization.json)
        }
        jvmTest.dependencies {
            implementation(libs.room.testing)
            implementation(libs.sqlite.bundled)
            implementation(projects.infra.testing)
        }
    }
}

lint {
    lintConfig = file("lint.xml")
}

room3 {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    add("kspJvm", libs.room.compiler)
    add("kspAndroid", libs.room.compiler)
}
