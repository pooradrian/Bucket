import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

// `-PinPlace`: build the debug variant as plain com.bucket, signed with the key the
// installed RN app uses (local.properties `inPlace.*`), to test updating it in place.
val inPlace = providers.gradleProperty("inPlace").isPresent
val nextApp = providers.gradleProperty("nextApp").isPresent
val arm64Only = providers.gradleProperty("arm64").isPresent
val testerSign = providers.gradleProperty("testerSign").isPresent
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
val keystoreProps = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
val hasKeystore = keystoreProps.containsKey("storeFile")

android {
    namespace = "com.bucket"
    compileSdk = 37
    ndkVersion = "27.0.12077973"

    defaultConfig {
        // Must stay com.bucket: updates 1.x in place.
        applicationId = "com.bucket"
        minSdk = 24
        targetSdk = 37
        versionCode = providers.gradleProperty("versionCode").orNull?.toInt() ?: 20006
        versionName = "2.0.6"
        if (arm64Only) {
            ndk {
                abiFilters += "arm64-v8a"
            }
            androidResources {
                localeFilters += listOf("en")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    signingConfigs {
        if (inPlace) {
            create("inPlace") {
                storeFile = file(localProps.getProperty("inPlace.storeFile") ?: error("inPlace.storeFile missing in local.properties"))
                storePassword = localProps.getProperty("inPlace.storePassword")
                keyAlias = localProps.getProperty("inPlace.keyAlias")
                keyPassword = localProps.getProperty("inPlace.keyPassword")
            }
        }
        if (hasKeystore) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        } else if (testerSign) {
            error("keystore.properties missing")
        }
    }

    buildTypes {
        debug {
            if (inPlace) {
                signingConfig = signingConfigs.getByName("inPlace")
            } else {
                // Side-by-side with the RN app on the same phone.
                applicationIdSuffix = ".next"
                resValue("string", "app_name", "Bucket Next")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (nextApp) {
                applicationIdSuffix = ".next"
                resValue("string", "app_name", "Bucket Next")
            }
            signingConfig = if (hasKeystore) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    splits {
        abi {
            isEnable = !arm64Only
            reset()
            include("armeabi-v7a", "arm64-v8a")
            isUniversalApk = false
        }
    }

    buildFeatures {
        compose = true
        resValues = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += listOf(
                "DebugProbesKt.bin",
                "kotlin-tooling-metadata.json",
                "META-INF/*.version",
                "META-INF/CHANGES",
                "META-INF/README*",
                "META-INF/{AL2.0,LGPL2.1}",
            )
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.coil.compose)
    implementation(libs.biometric)

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
}
