plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.yusufalper.airtouch"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.yusufalper.airtouch"
        minSdk = 26
        targetSdk = 35
        versionCode = 12
        versionName = "1.8.0"
    }

    signingConfigs {
        create("release") {
            val ks = System.getenv("AIRTOUCH_KEYSTORE")
            if (ks != null && file(ks).exists()) {
                storeFile = file(ks)
                storeType = "pkcs12"
                storePassword = System.getenv("AIRTOUCH_KEYSTORE_PASS")
                keyAlias = System.getenv("AIRTOUCH_KEY_ALIAS")
                keyPassword = System.getenv("AIRTOUCH_KEY_PASS")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (System.getenv("AIRTOUCH_KEYSTORE") != null)
                signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    androidResources { noCompress += "task" }
    packaging { jniLibs { useLegacyPackaging = false } }
}

dependencies {
    val camerax = "1.4.1"
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("com.google.mediapipe:tasks-vision:0.10.33")
    implementation("androidx.annotation:annotation:1.9.1")
}

// El takip modelini derlemeden once assets'e indir
val fetchModel by tasks.registering {
    val out = file("src/main/assets/hand_landmarker.task")
    outputs.file(out)
    doLast {
        if (!out.exists() || out.length() < 1_000_000) {
            out.parentFile.mkdirs()
            uri("https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task")
                .toURL().openStream().use { input -> out.outputStream().use { input.copyTo(it) } }
        }
    }
}
val fetchFaceModel by tasks.registering {
    val out = file("src/main/assets/face_landmarker.task")
    outputs.file(out)
    doLast {
        if (!out.exists() || out.length() < 1_000_000) {
            out.parentFile.mkdirs()
            uri("https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task")
                .toURL().openStream().use { input -> out.outputStream().use { input.copyTo(it) } }
        }
    }
}
tasks.named("preBuild") { dependsOn(fetchModel, fetchFaceModel) }
