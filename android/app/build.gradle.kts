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
        versionCode = 21
        versionName = "1.14.0"
        // Sadece ARM telefonlar: APK kuculur (emulator icin x86_64 gerekirse ekle)
        ndk { abiFilters += (System.getenv("AIRTOUCH_ABIS") ?: "arm64-v8a,armeabi-v7a").split(",") }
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
    androidResources { noCompress += listOf("task", "tflite") }
    packaging { jniLibs { useLegacyPackaging = false } }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    val camerax = "1.4.1"
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("com.google.mediapipe:tasks-vision:0.10.33")
    implementation("androidx.annotation:annotation:1.9.1")
    implementation("org.tensorflow:tensorflow-lite:2.16.1")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
    implementation("androidx.camera:camera-view:$camerax")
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
// Radar modelleri: insan algilama, yuz algilama, yas + cinsiyet
val radarModels = mapOf(
    "efficientdet_lite2.tflite" to "https://storage.googleapis.com/mediapipe-models/object_detector/efficientdet_lite2/float16/1/efficientdet_lite2.tflite",
    "genderage.onnx" to "https://huggingface.co/public-data/insightface/resolve/main/models/buffalo_l/genderage.onnx",
    "efficientdet_lite0.tflite" to "https://storage.googleapis.com/mediapipe-models/object_detector/efficientdet_lite0/float16/1/efficientdet_lite0.tflite",
    "blaze_face_short_range.tflite" to "https://storage.googleapis.com/mediapipe-models/face_detector/blaze_face_short_range/float16/1/blaze_face_short_range.tflite",
    "age_model.tflite" to "https://raw.githubusercontent.com/shubham0204/Age-Gender_Estimation_TF-Android/master/app/src/main/assets/model_age_nonq.tflite",
    "gender_model.tflite" to "https://raw.githubusercontent.com/shubham0204/Age-Gender_Estimation_TF-Android/master/app/src/main/assets/model_gender_nonq.tflite",
)
val fetchRadarModels by tasks.registering {
    val dir = file("src/main/assets")
    outputs.files(radarModels.keys.map { File(dir, it) })
    doLast {
        radarModels.forEach { (name, url) ->
            val out = File(dir, name)
            if (!out.exists() || out.length() < 100_000) {
                dir.mkdirs()
                uri(url).toURL().openStream().use { input -> out.outputStream().use { input.copyTo(it) } }
            }
        }
    }
}
tasks.named("preBuild") { dependsOn(fetchModel, fetchFaceModel, fetchRadarModels) }
