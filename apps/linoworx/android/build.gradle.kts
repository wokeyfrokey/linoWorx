plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val targetAbisProp = providers.gradleProperty("targetAbis").orElse("arm64-v8a").get()
val targetAbiList = targetAbisProp.split(",").map { it.trim() }.filter { it.isNotEmpty() }
val buildNumber = System.getenv("BUILD_NUMBER")?.toIntOrNull() ?: 1
val gitSha = System.getenv("GIT_SHA")?.take(7) ?: "local"

android {
    namespace = "com.worx.linoworx"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.worx.linoworx"
        minSdk = 28
        targetSdk = 35
        versionCode = buildNumber
        versionName = "0.1.0"

        ndk {
            abiFilters += targetAbiList
        }

        buildConfigField("int", "BUILD_NUMBER", "$buildNumber")
        buildConfigField("String", "GIT_SHA", "\"$gitSha\"")
    }

    val devKeystoreFile = rootProject.file("worx-suite-dev.keystore")
        .takeIf { it.exists() }
        ?: file("worx-suite-dev.keystore").takeIf { it.exists() }
    val keystorePasswordEnv = System.getenv("KEYSTORE_PASSWORD")
    val keyAliasEnv = System.getenv("KEY_ALIAS")
    val keyPasswordEnv = System.getenv("KEY_PASSWORD")

    signingConfigs {
        if (devKeystoreFile != null &&
            !keystorePasswordEnv.isNullOrBlank() &&
            !keyAliasEnv.isNullOrBlank() &&
            !keyPasswordEnv.isNullOrBlank()
        ) {
            create("release") {
                storeFile = devKeystoreFile
                storePassword = keystorePasswordEnv
                keyAlias = keyAliasEnv
                keyPassword = keyPasswordEnv
            }
        }
    }

    buildTypes {
        getByName("release") {
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }

    base {
        archivesName.set("linoworx")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.4")
    implementation(project(":platform:worx-contracts"))
    implementation(project(":platform:worx-render-android"))
    implementation(project(":platform:worx-input-android"))
    implementation(project(":platform:worx-ui-kit"))
    implementation(project(":platform:worx-code-editor"))
    implementation(project(":platform:worx-storage-android"))
    implementation(project(":platform:worx-opencode-android"))
    implementation(project(":platform:worx-onboarding"))
    implementation(project(":platform:worx-devtools"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.ktx)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coroutines.android)
    implementation(libs.core.ktx)
    implementation(libs.haze)
    implementation(libs.datastore.preferences)
    implementation(libs.jna) {
        artifact { type = "aar" }
    }

    testImplementation(libs.junit)
    testImplementation(libs.konsist)
}
