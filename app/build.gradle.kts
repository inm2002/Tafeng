plugins {
    id("com.android.application")
    kotlin("android")
}

// Internal playback benchmarks use a local native SDK and are independent of the public app.
val showcaseSdk = file("libs/sherpa-onnx-mobile-2.0.1-tafeng-r2.aar")
val hasShowcase = showcaseSdk.isFile && file("src/showcase").isDirectory

android {
    namespace = "cn.roadmeter"
    compileSdk = 35
    defaultConfig {
        applicationId = "cn.roadmeter"
        minSdk = 26
        targetSdk = 35
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        versionCode = 98
        versionName = "1.3.0"
    }
    buildTypes {
        // Side-by-side testing must never reuse the production app's database or signing key.
        create("preview") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".preview"
            matchingFallbacks += "debug"
            // New Android Studio imports should run the isolated app unless explicitly changed.
            isDefault = true
        }
        if (hasShowcase) create("optimized") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            isMinifyEnabled = false
            matchingFallbacks += "release"
        }
        if (hasShowcase) create("showcase") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".showcase"
            matchingFallbacks += "debug"
        }
    }
    sourceSets.getByName("test").java.srcDir("src/bleTest/kotlin")
    if (hasShowcase) sourceSets.getByName("showcase").java.srcDir("src/bleTest/kotlin")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf("-P", "plugin:androidx.compose.compiler.plugins.kotlin:strongSkipping=true")
        if (project.hasProperty("composeReports")) {
            freeCompilerArgs += listOf("-P", "plugin:androidx.compose.compiler.plugins.kotlin:reportsDestination=${layout.buildDirectory.dir("compose-reports").get().asFile.absolutePath}")
        }
    }
    buildFeatures { compose = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }
}

androidComponents.onVariants { variant ->
    if (variant.buildType != "showcase") variant.androidResources.ignoreAssetsPatterns.add("voice")
}

dependencies {
    implementation("io.noties.markwon:core:4.6.2")
    implementation("io.noties.markwon:ext-tables:4.6.2")
    implementation("io.noties.markwon:ext-strikethrough:4.6.2")
    implementation("org.mapsforge:mapsforge-map-android:0.25.0")
    implementation("org.mapsforge:mapsforge-map-reader:0.25.0")
    if (hasShowcase) add("showcaseImplementation", files(showcaseSdk))
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    constraints { implementation("androidx.tracing:tracing:1.2.0") }
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.foundation:foundation:1.7.6")
    implementation("androidx.compose.material3:material3:1.3.1")
    testImplementation("junit:junit:4.13.2")
}
