plugins {
    id("hotaru.android.compose")
}

dependencies {
    api(projects.core.presentation)
    api(libs.spatial.sdk.uiset)
    api(libs.androidx.compose.foundation)
    api(libs.androidx.compose.material3)
    api(libs.coil.compose)
    implementation(libs.coil.network.core)
    implementation(libs.androidx.window.core)
}
