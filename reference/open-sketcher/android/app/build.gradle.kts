import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Read private local Gemini API key strictly from gitignored local.properties or ../.env at build time
fun resolveLocalGeminiKey(): String {
    val localPropsFile = rootProject.file("local.properties")
    if (localPropsFile.exists()) {
        val props = Properties()
        localPropsFile.inputStream().use { props.load(it) }
        val fromLocal = props.getProperty("gemini.api.key")?.trim().orEmpty()
        if (fromLocal.isNotEmpty()) return fromLocal
    }
    val envFile = rootProject.file("../.env")
    if (envFile.exists()) {
        for (line in envFile.readLines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || "=" !in trimmed) continue
            val (k, v) = trimmed.split("=", limit = 2)
            if (k.trim() in setOf("GEMINI_API_KEY", "AI_SOLVER_API_KEY", "GOOGLE_API_KEY")) {
                val cleaned = v.trim().trim('"', '\'')
                if (cleaned.isNotEmpty()) return cleaned
            }
        }
    }
    return System.getenv("GEMINI_API_KEY")?.trim().orEmpty()
}

val defaultGeminiKey = resolveLocalGeminiKey().replace("\\", "\\\\").replace("\"", "\\\"")

android {
    namespace = "bg.smartsketcher.kids"
    compileSdk = 35

    defaultConfig {
        applicationId = "bg.smartsketcher.kids"
        minSdk = 26
        targetSdk = 35
        versionCode = 7
        versionName = "0.5.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "DEFAULT_GEMINI_API_KEY", "\"$defaultGeminiKey\"")
        buildConfigField("String", "GITHUB_REPO", "\"zhikom/open-sketcher\"")
    }

    signingConfigs {
        create("release") {
            val ksPath = System.getenv("ANDROID_KEYSTORE_PATH")?.trim().orEmpty()
            val ksPass = System.getenv("ANDROID_KEYSTORE_PASSWORD")?.trim().orEmpty()
            val keyAliasVal = System.getenv("ANDROID_KEY_ALIAS")?.trim().orEmpty()
            val keyPass = System.getenv("ANDROID_KEY_PASSWORD")?.trim().orEmpty()
            if (ksPath.isNotEmpty() && ksPass.isNotEmpty() && keyAliasVal.isNotEmpty() && keyPass.isNotEmpty()) {
                storeFile = file(ksPath)
                storePassword = ksPass
                keyAlias = keyAliasVal
                keyPassword = keyPass
                storeType = "PKCS12"
                // Enable v1 + v2 + v3 signing for maximum OEM / Android 8-15 installer compatibility
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            val relSigning = signingConfigs.getByName("release")
            if (relSigning.storeFile != null) {
                signingConfig = relSigning
            }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
