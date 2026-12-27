import java.util.Properties

plugins {
    id("com.android.application")
}

// The release key, kept out of git. Without this file, release builds are signed with the local debug key.
val keystoreFile = rootProject.file("keystore.properties")
val keystore = Properties().apply {
    if (keystoreFile.exists()) keystoreFile.inputStream().use { load(it) }
}

base {
    archivesName = "bg-live-tv"
}

android {
    namespace = "io.github.vasilkalchev.bglivetv"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.vasilkalchev.bglivetv"
        minSdk = 24
        targetSdk = 36
        versionCode = 27
        versionName = "1.25"
    }

    signingConfigs {
        if (keystoreFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystore.getProperty("storeFile"))
                storePassword = keystore.getProperty("storePassword")
                keyAlias = keystore.getProperty("keyAlias")
                keyPassword = keystore.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true // required by the IMA SDK
    }
}

dependencies {
    val media3 = "1.11.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-inspector:$media3") // measures the channels' video format
    // bTV's live stream is a Google DAI (Cloud Video Stitcher) session with ads stitched in.
    implementation("com.google.ads.interactivemedia.v3:interactivemedia:3.40.0")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    testImplementation("junit:junit:4.13.2")
}
