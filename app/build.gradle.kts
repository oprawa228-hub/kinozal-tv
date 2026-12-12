plugins {
    alias(libs.plugins.android)
    alias(libs.plugins.kotlin)
    alias(libs.plugins.compose)
}

android {
    namespace = "ru.oprawa.kinozal"
    compileSdk = 36

    defaultConfig {
        applicationId = "ru.oprawa.kinozal"
        minSdk = 26
        targetSdk = 36
        versionCode = 8
        buildConfigField("boolean", "LOCAL_SAMPLES", "false")
        versionName = "0.4.0-preview.1"
    }
    val localKey = rootProject.file(".local/kinozal-debug.keystore")
    if (localKey.exists()) signingConfigs.getByName("debug") { storeFile = localKey }
    buildTypes {
        debug {
            buildConfigField("boolean", "LOCAL_SAMPLES", file("src/debug/res/raw/iceland.mp4").exists().toString())
        }
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (providers.gradleProperty("localPreview").orNull == "true") {
                check(localKey.exists()) { "Local preview signing identity missing" }
                signingConfig = signingConfigs.getByName("debug")
            }
        }
    }
    packaging.resources.excludes += setOf("META-INF/DEPENDENCIES", "META-INF/INDEX.LIST", "META-INF/versions/*/module-info.class")
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { jvmToolchain(17) }

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.compose.foundation:foundation:1.11.4")
    implementation("androidx.tv:tv-material:1.1.0")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation(libs.player.core)
    implementation(libs.hls)
    implementation(libs.player.ui)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
