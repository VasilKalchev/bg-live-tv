plugins {
    id("com.android.application")
}

android {
    namespace = "io.github.vasilkalchev.bglivetv"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.vasilkalchev.bglivetv"
        minSdk = 24
        targetSdk = 36
        versionCode = 24
        versionName = "1.22"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // Personal sideloaded app: sign release with the local debug key.
            signingConfig = signingConfigs.getByName("debug")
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
