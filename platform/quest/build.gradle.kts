plugins {
    id("hotaru.android.compose")
}

dependencies {
    api(projects.core.presentation)
    implementation(libs.spatial.sdk)
    implementation(libs.spatial.sdk.vr)
    // QuestSceneHost extends AppSystemActivity, so subclasses compile against the toolkit (which exposes the core SDK).
    api(libs.spatial.sdk.toolkit)
    implementation(libs.spatial.sdk.compose)
    implementation(libs.spatial.sdk.isdk)
    implementation(libs.androidx.compose.ui)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

android {
    testOptions { unitTests.all { it.useJUnitPlatform() } }
}
