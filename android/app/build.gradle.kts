import java.util.Properties

plugins { id("com.android.application") }

// Sunucu adresi ve API anahtari: kam.properties (git'e girmez, ~/.openjarvis/secrets.env'den uretilir)
val kam = Properties().apply {
    val f = rootProject.file("kam.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.kam.asistan"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.kam.asistan"
        minSdk = 29
        targetSdk = 36
        versionCode = 36
        versionName = "0.36"
        ndk { abiFilters += listOf("arm64-v8a") }
        buildConfigField("String", "KAM_URL", "\"${kam.getProperty("KAM_URL", "http://kam-sunucu:8700")}\"")
        buildConfigField("String", "KAM_TOKEN", "\"${kam.getProperty("KAM_TOKEN", "")}\"")
    }
    buildFeatures { buildConfig = true }
    androidResources { noCompress += "onnx" }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    implementation("androidx.health.connect:connect-client:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
