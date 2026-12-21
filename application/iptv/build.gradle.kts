plugins {
    id("vlc.android.library")
}

android {
    namespace = "tvfork.iptv"
}

dependencies {
    implementation(project(":application:tools"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
}
