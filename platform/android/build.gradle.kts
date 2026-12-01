plugins {
    id("hotaru.android.library")
    id("hotaru.metro")
}

dependencies {
    api(projects.core.application)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.effect)
    implementation(libs.media3.ui)
    implementation(libs.ass.media)
    implementation(libs.ass.kt)
    implementation(libs.okhttp)
    // Media3 finds HLS by reflection through DefaultMediaSourceFactory.
    runtimeOnly(libs.media3.exoplayer.hls)
}
