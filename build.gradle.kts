plugins {
    alias(libs.plugins.spotless)
    id("hotaru.repo.lint")
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.room) apply false
    alias(libs.plugins.licensee) apply false
}

subprojects {
    tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask<*>>().configureEach {
        compilerOptions.allWarningsAsErrors.set(true)
    }
    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        testLogging {
            events("failed", "skipped")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }
    fun com.android.build.api.dsl.Lint.strict() {
        warningsAsErrors = true
        informational += "ObsoleteLintCustomCheck"
    }
    listOf("com.android.application", "com.android.library").forEach { id ->
        pluginManager.withPlugin(id) {
            extensions.configure<com.android.build.api.dsl.CommonExtension> { lint.strict() }
        }
    }
    // KMP modules: the standalone lint plugin lints the jvm target, the android target reads its own block.
    pluginManager.withPlugin("com.android.lint") {
        extensions.configure<com.android.build.api.dsl.Lint> { strict() }
    }
    pluginManager.withPlugin("com.android.kotlin.multiplatform.library") {
        extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension> {
            targets.withType<com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget>().configureEach {
                lint.strict()
            }
        }
    }
}

spotless {
    kotlin {
        target("**/src/**/*.kt", "**/*.gradle.kts")
        targetExclude("**/build/**", "**/.gradle/**")
        ktfmt("0.64").kotlinlangStyle().configure {
            it.setMaxWidth(120)
        }
    }
}
