plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
}

val debugMediaEnvFields = mapOf(
    "MEDIA_PROVIDER" to "DEFAULT_MEDIA_PROVIDER",
    "VERTEX_PROJECT_ID" to "DEFAULT_VERTEX_PROJECT_ID",
    "VERTEX_REGION" to "DEFAULT_VERTEX_REGION",
    "VERTEX_IMAGE_MODEL" to "DEFAULT_VERTEX_IMAGE_MODEL",
    "VERTEX_VIDEO_MODEL" to "DEFAULT_VERTEX_VIDEO_MODEL",
    "VERTEX_ACCESS_TOKEN" to "DEFAULT_VERTEX_ACCESS_TOKEN",
    "VERTEX_PROXY_URL" to "DEFAULT_VERTEX_PROXY_URL",
    "VERTEX_PROXY_ACCESS_TOKEN" to "DEFAULT_VERTEX_PROXY_ACCESS_TOKEN",
)

val headsetTest = providers.gradleProperty("headsetTest").orNull == "true"
val localDebugKeys = providers.gradleProperty("embedLocalDebugKeys").orNull == "true"

android {
    namespace = "com.lensstage.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.lensstage.app"
        minSdk = 35
        targetSdk = 35
        versionCode = 7
        versionName = "1.5.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters.add("arm64-v8a") }
        buildConfigField("String", "DEFAULT_LLM_KEY", "\"\"")
        buildConfigField("String", "DEFAULT_ARK_KEY", "\"\"")
        debugMediaEnvFields.values.forEach { buildConfigField("String", it, "\"\"") }
    }

    if (headsetTest) sourceSets.getByName("debug") {
        manifest.srcFile("src/headsetTest/AndroidManifest.xml")
        java.srcDir("src/headsetTest/java")
        res.srcDir("src/headsetTest/res")
    }
    buildTypes {
        debug {
            if (headsetTest) {
                applicationIdSuffix = ".device"
                versionNameSuffix = "-test.2"
            }
            if (headsetTest || !localDebugKeys) return@debug
            val envFile = rootProject.layout.projectDirectory.file(".env")
            val env = mutableMapOf<String, String>()
            providers.fileContents(envFile).asText.orElse("").get().lineSequence().forEach { line ->
                val trimmed = line.removePrefix("\uFEFF").trim()
                if (trimmed.isNotEmpty() && !trimmed.startsWith("#") && '=' in trimmed) {
                    val idx = trimmed.indexOf('=')
                    val k = trimmed.substring(0, idx).trim()
                    val v = trimmed.substring(idx + 1).trim().removeSurrounding("\"").removeSurrounding("'")
                    env[k] = v
                }
            }
            fun escapeBuildConfig(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
            buildConfigField("String", "DEFAULT_LLM_KEY", "\"${escapeBuildConfig(env["DEEPSEEK_API_KEY"].orEmpty())}\"")
            buildConfigField("String", "DEFAULT_ARK_KEY", "\"${escapeBuildConfig(env["ARK_API_KEY"].orEmpty())}\"")
            val mediaProvider = env["MEDIA_PROVIDER"].orEmpty().uppercase()
            require(mediaProvider in setOf("", "ARK", "VERTEX", "VERTEX_PROXY")) {
                ".env MEDIA_PROVIDER must be ARK, VERTEX, or VERTEX_PROXY"
            }
            debugMediaEnvFields.forEach { (envName, field) ->
                val value = if (envName == "MEDIA_PROVIDER") mediaProvider else env[envName].orEmpty()
                buildConfigField("String", field, "\"${escapeBuildConfig(value)}\"")
            }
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
