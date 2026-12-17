import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "pk.nagare.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "pk.nagare.app"
        minSdk = 26
        targetSdk = 34
        versionCode = (project.findProperty("nagareVersionCode") as String?)?.toIntOrNull() ?: 2
        versionName = (project.findProperty("nagareVersionName") as String?)?.removePrefix("v") ?: "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    val localKeystoreProps = Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) {
            f.inputStream().use { load(it) }
        }
    }
    val envKsPath = System.getenv("NAGARE_KEYSTORE_PATH")
    val localKsPath = localKeystoreProps.getProperty("storeFile")
    val hasReleaseKeystore = !envKsPath.isNullOrBlank() || !localKsPath.isNullOrBlank()

    signingConfigs {
        create("releaseSigning") {
            if (!envKsPath.isNullOrBlank()) {
                storeFile = file(envKsPath)
                storePassword = System.getenv("NAGARE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("NAGARE_KEY_ALIAS")
                keyPassword = System.getenv("NAGARE_KEY_PASSWORD")
            } else if (!localKsPath.isNullOrBlank()) {
                storeFile = file(localKsPath)
                storePassword = localKeystoreProps.getProperty("storePassword")
                keyAlias = localKeystoreProps.getProperty("keyAlias")
                keyPassword = localKeystoreProps.getProperty("keyPassword")
            }
        }
    }

    flavorDimensions += "edition"
    productFlavors {
        create("standard") {
            dimension = "edition"
            buildConfigField("boolean", "AUTO_CAPTURE_ENABLED", "false")
        }
        create("autosms") {
            dimension = "edition"
            buildConfigField("boolean", "AUTO_CAPTURE_ENABLED", "true")
            proguardFile("proguard-autosms.pro")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName(if (hasReleaseKeystore) "releaseSigning" else "debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:ledger"))
    implementation(project(":core:sms"))
    implementation(project(":core:sync"))
    implementation(project(":core:voice"))
    implementation(project(":core:database"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.google.material)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.coordinatorlayout)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.livedata.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime.ktx)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
