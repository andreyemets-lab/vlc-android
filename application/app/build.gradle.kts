import com.android.build.gradle.internal.api.ApkVariantOutputImpl

plugins {
    id("vlc.android.application")
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

val appIdVal = rootProject.extra["appId"].toString()
val versionCodeVal = rootProject.extra["versionCode"] as Int
val versionNameVal = rootProject.extra["versionName"].toString()

// A single APK for the TVs: ./gradlew assembleRelease -PtvApk
// Their system is a 32-bit one, even on the 64-bit processors, and they have little storage: 8 GB for everything.
// The processors can be given for the other devices, such as the emulators: -PtvApk=x86 or -PtvApk=arm64-v8a
val tvApkAbis = providers.gradleProperty("tvApk").orNull?.let { it.ifBlank { "armeabi-v7a" }.split(',') }
val tvApk = tvApkAbis != null

if (tvApk) extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
    // The other languages take more place than the code of the player
    androidResources.localeFilters += listOf("uk", "en")
    // The libraries are unpacked by the installation, as in the releases of VLC: it suits the old versions of Android,
    // and the file to copy to the TV is smaller
    packaging.jniLibs.useLegacyPackaging = true
}

android {
    namespace = "org.videolan.mobile.app"

    packaging {
        jniLibs {
            pickFirsts += listOf(
                "lib/armeabi-v7a/libc++_shared.so",
                "lib/armeabi/libc++_shared.so",
                "lib/arm64-v8a/libc++_shared.so",
                "lib/x86/libc++_shared.so",
                "lib/x86_64/libc++_shared.so"
            )
        }
        resources {
            excludes += listOf("META-INF/INDEX*", "META-INF/io.netty*", "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
        }
    }

    dataBinding {
        enable = true
    }

    flavorDimensions += "abi"

    defaultConfig {
        applicationId = appIdVal
        versionCode = versionCodeVal
        versionName = versionNameVal
        vectorDrawables.useSupportLibrary = true
        multiDexEnabled = true

        if (tvApkAbis != null) ndk { abiFilters += tvApkAbis }

        testInstrumentationRunner = "org.videolan.vlc.MultidexTestRunner"
        testInstrumentationRunnerArguments["clearPackageData"] = "true"
    }

    signingConfigs {
        create("release") {
            if (providers.gradleProperty("keyStoreFile").isPresent) {
                storeFile = file(providers.gradleProperty("keyStoreFile").get())
                keyAlias = providers.gradleProperty("storealias").orNull
                val envPwd = System.getenv("PASSWORD_KEYSTORE")
                if (!envPwd.isNullOrEmpty()) {
                    storePassword = envPwd
                    keyPassword = envPwd
                } else {
                    storePassword = providers.gradleProperty("storepwd").orNull
                    keyPassword = providers.gradleProperty("storepwd").orNull
                }
            }
        }
    }

    androidComponents {
        beforeVariants(selector().withBuildType("vlcBundle")) { variantBuilder ->
            variantBuilder.minSdk = 30
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        getByName("signedRelease") {
            signingConfig = signingConfigs.getByName("release")
        }
        getByName("vlcBundle")
        getByName("vlcBundleAmazon")
        getByName("debug")
        getByName("dev")
    }

    sourceSets {
        getByName("release") {
            manifest.srcFile("flavors/release/AndroidManifest.xml")
        }
        getByName("signedRelease") {
            manifest.srcFile("flavors/release/AndroidManifest.xml")
        }
    }

    bundle {
        language {
            enableSplit = false
        }
    }

    splits {
        abi {
            val taskNames = gradle.startParameter.taskNames
            val isReleaseBuild = taskNames.any { it.lowercase().contains(Regex("assemble.*release")) }
            isEnable = isReleaseBuild && !tvApk
            reset()
            include("x86", "x86_64", "armeabi-v7a", "arm64-v8a")
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = !tvApk
        disable += listOf("MissingTranslation", "ExtraTranslation")
    }

    val abiCodes = mapOf("armeabi-v7a" to 5, "arm64-v8a" to 6, "x86" to 7, "x86_64" to 8)

    applicationVariants.all {
        val variant = this
        outputs.all {
            val outputImpl = this as? ApkVariantOutputImpl
            val abiName = outputImpl?.filters?.find { it.filterType == com.android.build.OutputFile.ABI }?.identifier ?: "all"
            var abiCode = abiCodes[abiName] ?: 0
            if (variant.buildType.name == "vlcBundle") {
                abiCode = 9
            }

            outputImpl?.versionCodeOverride = 10000000 + (variant.versionCode) + abiCode
            var outputName = "VLC-Android-"
            outputName += variant.versionName.replace(" ", "-")
            if (variant.buildType.name == "debug") outputName += "-debug"
            outputName += "-$abiName.apk"
            outputImpl?.outputFileName = outputName
        }
    }
}

// libVLC gives its own name in its old HTTP client, which takes over when the main one can't open an address, and in
// its RTSP one. There is no option for them, so it's replaced in the library: see tvfork.http.UserAgent
//
// It opens its video decoder with application/decoder too, which removes a deadlock
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("NativeLibs") }.configureEach {
    doLast {
        val userAgent = "Player/1.0"
        val systemDecoder = "\u0000libmediandk.so\u0000"
        val decoder = "\u0000libtvcodec.so\u0000"
        outputs.files.asFileTree.matching { include("**/libvlc.so") }.forEach { library ->
            val content = String(library.readBytes(), Charsets.ISO_8859_1)
            // The size can't change, and both names can share the same end in the library
            val renamed = Regex("VLC/\\d[\\w.-]* (?=LibVLC/)|LibVLC/\\d[\\w.-]*(?=\\x00)").replace(content) {
                check(it.value.length > userAgent.length) { "There is no room for the user agent in $library" }
                userAgent.padEnd(it.value.length, '\u0000')
            }
            // The first ones are the libraries needed by libVLC, the last one is the library opened by its decoder
            val position = renamed.lastIndexOf(systemDecoder)
            check(position >= 0 || decoder in renamed) { "The decoder isn't found in $library" }
            val result = if (position < 0) renamed else renamed.replaceRange(position, position + systemDecoder.length, decoder.padEnd(systemDecoder.length, '\u0000'))
            if (result != content) library.writeBytes(result.toByteArray(Charsets.ISO_8859_1))
        }
    }
}

// The texts of VLC give its name in every language. They get the one of this application, except those about VLC itself
// and those written for this application in src/main/res
abstract class RenameTexts : DefaultTask() {

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val texts: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val ownTexts: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun rename() {
        val text = Regex("<string\\b[^>]*\\bname=\"([^\"]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
        // "VLC for Android™" and its translations too, but not libVLC
        val vlc = Regex("(?<![A-Za-z])VLC(?:[\\p{L}-]*\\s\\p{L}+\\sAndroid)?™?")
        val aboutVlc = Regex("about_vlc_text|about_copyright|vlc_authors|donat.*|thank_you_desc|tip_jar|update_text|logs_warning|ml_database_warning|whats_new_.*|welcome_beta_.*")
        val own = ownTexts.files.flatMap { file -> text.findAll(file.readText()).map { Triple(file.parentFile.name, it.groupValues[1], it.groupValues[2]) } }
        val ownNames = own.map { it.first to it.second }.toSet()
        val appName = own.first { it.second == "app_name" }.third
        output.get().asFile.deleteRecursively()
        texts.files.forEach { file ->
            val content = file.readText()
            val language = file.parentFile.name
            val renamed = text.findAll(content).mapNotNull {
                val (name, value) = it.destructured
                if (!vlc.containsMatchIn(value) || aboutVlc.matches(name) || language to name in ownNames) null
                else it.value.removeSuffix("$value</string>") + value.replace(vlc) { appName } + "</string>"
            }.toList()
            if (renamed.isEmpty()) return@forEach
            val root = Regex("<resources[^>]*>").find(content)!!.value
            output.file("$language/strings.xml").get().asFile.apply { parentFile.mkdirs() }
                .writeText("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n$root\n${renamed.joinToString("\n")}\n</resources>\n")
        }
    }
}

androidComponents {
    onVariants { variant ->
        val renameTexts = tasks.register<RenameTexts>("rename${variant.name.replaceFirstChar(Char::uppercase)}Texts") {
            texts.from(fileTree("../resources/src/main/res") { include("values*/strings.xml") })
            ownTexts.from(fileTree("src/main/res") { include("values*/*.xml") })
        }
        variant.sources.res?.addGeneratedSourceDirectory(renameTexts, RenameTexts::output)
    }
}

dependencies {
    implementation(project(":application:decoder"))
    implementation(project(":application:vlc-android"))
    implementation(project(":application:television"))
    implementation(project(":application:remote-access-server"))
    testImplementation(project(":application:television"))
    testImplementation(project(":application:remote-access-server"))

    androidTestImplementation(libs.androidx.test.espresso.contrib)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.androidx.test.espresso.intents)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.room.testing)
    testImplementation(libs.androidx.arch.core.testing)
    androidTestImplementation(libs.androidx.arch.core.testing)
    androidTestImplementation(libs.androidx.test.ext.junit)
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    androidTestUtil(libs.androidx.test.orchestrator)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockito.core)
    testImplementation(libs.mockk)
    testImplementation(libs.powermock.api.mockito2)
    testImplementation(libs.powermock.module.junit4)
    testImplementation(libs.livedata.testing.ktx)
    testImplementation(libs.robolectric)
    androidTestImplementation("com.android.support:multidex:1.0.3")
    androidTestImplementation(libs.uiautomator)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.falcon)
    androidTestImplementation(libs.screengrab)

    // Hilt
    implementation(libs.hilt.android)
    ksp(libs.hilt.android.compiler)
}
