plugins {
    id("vlc.android.library")
}

android {
    namespace = "tvfork.decoder"

    // The NDK found by buildsystem/compile.sh, as in the other modules
    ndkVersion = rootProject.extra["toolchainNdkVersion"].toString()
    (rootProject.extra["tooclchainNdkPath"] as String?)?.takeIf { it.isNotEmpty() }?.let { ndkPath = it }

    externalNativeBuild {
        ndkBuild {
            path = file("src/main/jni/Android.mk")
        }
    }
}
