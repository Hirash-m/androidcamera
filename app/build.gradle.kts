plugins { id("com.android.application") }

android {
    namespace = "ir.motioncam"
    compileSdk = 35
    defaultConfig {
        applicationId = "ir.motioncam"
        minSdk = 23
        targetSdk = 35
        versionCode = 21
        versionName = "0.1.20"
    }
    val repoDebugKeystore = file("${rootDir}/debug.keystore")
    signingConfigs {
        if (repoDebugKeystore.exists()) {
            create("debugConfig") {
                storeFile = repoDebugKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }
    buildTypes {
        debug {
            if (repoDebugKeystore.exists()) {
                signingConfig = signingConfigs.getByName("debugConfig")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    implementation("com.journeyapps:zxing-android-embedded:4.3.0") { isTransitive = false }
    implementation("com.google.zxing:core:3.3.0")
    implementation("androidx.core:core:1.15.0")
    implementation("androidx.lifecycle:lifecycle-service:2.9.1")
    implementation("androidx.camera:camera-camera2:1.5.3")
    implementation("androidx.camera:camera-lifecycle:1.5.3")
    implementation("androidx.camera:camera-video:1.5.3")
    implementation("com.google.mlkit:face-detection:16.1.7")
    testImplementation("junit:junit:4.13.2")
}
