plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "com.lensstage.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.lensstage.app"
        minSdk = 35
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters.add("arm64-v8a") }
        buildConfigField("String", "DEFAULT_LLM_KEY", "\"\"")
        buildConfigField("String", "DEFAULT_ARK_KEY", "\"\"")
    }

    buildTypes {
        debug {
            val envFile = rootProject.file(".env")
            val env = mutableMapOf<String, String>()
            if (envFile.isFile) {
                envFile.readLines().forEach { line ->
                    val trimmed = line.trim()
                    if (trimmed.isNotEmpty() && !trimmed.startsWith("#") && '=' in trimmed) {
                        val idx = trimmed.indexOf('=')
                        val k = trimmed.substring(0, idx).trim()
                        val v = trimmed.substring(idx + 1).trim().removeSurrounding("\"").removeSurrounding("'")
                        env[k] = v
                    }
                }
            }
            fun escapeBuildConfig(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
            buildConfigField("String", "DEFAULT_LLM_KEY", "\"${escapeBuildConfig(env["DEEPSEEK_API_KEY"].orEmpty())}\"")
            buildConfigField("String", "DEFAULT_ARK_KEY", "\"${escapeBuildConfig(env["ARK_API_KEY"].orEmpty())}\"")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(platform(libs.spatial.bom))
    implementation(libs.spatial.core)
    implementation(libs.spatial.ui.platform)
    implementation(libs.spatial.ui.foundation)
    implementation(libs.spatial.ui.design)
    implementation(libs.spatial.ui.sense)
    implementation(libs.spatial.ui.tracking)
    implementation(libs.androidx.ui.tooling)
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.appcompat)
    testImplementation(libs.junit)
    testImplementation("org.json:json:20240303")
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    debugImplementation(libs.androidx.ui.tooling.preview)
}

configurations.all {
    resolutionStrategy {
        exclude("androidx.compose.ui", "ui")
        exclude("androidx.compose.ui", "ui-graphics")
        exclude("androidx.compose.ui", "ui-text")
        exclude("androidx.compose.foundation", "foundation")
    }
}
