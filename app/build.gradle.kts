plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.mateus.obdmeriva"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.mateus.obdmeriva"
        minSdk = 26
        targetSdk = 34
        versionCode = 16
        versionName = "0.5.2"
    }
    buildTypes { release { isMinifyEnabled = false } }
    testOptions { unitTests { isIncludeAndroidResources = true } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    // Mapa provisório sem chave de API: OpenStreetMap via osmdroid.
    // Troca futura para Google Maps SDK fica atrás da tela (MainActivity) sem tocar no backend.
    implementation("org.osmdroid:osmdroid-android:6.1.20")
    implementation("com.google.android.gms:play-services-auth:21.3.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.12.2")
}
