import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.serialization)
    id("litebox.android.common")
    id("litebox.android.compose")
    id("litebox.rust.hostTests")
}

android {
    namespace = "ai.id.vasperalabs.litebox"
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "ai.id.vasperalabs.litebox"
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
    }

    // AGP PerModuleBundleTask expects a single shrunk proto resource artifact when
    // isShrinkResources = true; disable APK ABI splits only when invoking a bundle task.
    // Supported ABIs remain enforced for both APKs and AABs via packaging.jniLibs.excludes.
    val isBuildingBundle = gradle.startParameter.taskNames.any { task ->
        task.substringAfterLast(':').startsWith("bundle", ignoreCase = true)
    }

    splits {
        abi {
            isEnable = !isBuildingBundle
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }
    bundle {
        abi {
            enableSplit = true
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    val keystoreProps = Properties().apply {
        val propsFile = rootProject.file("keystore.properties")
        if (propsFile.isFile) {
            propsFile.inputStream().use(::load)
        }
    }
    val releaseStorePath = System.getenv("LITEBOX_KEYSTORE_PATH")
        ?: keystoreProps.getProperty("storeFile")
    val releaseStorePassword = System.getenv("LITEBOX_KEYSTORE_PASSWORD")
        ?: keystoreProps.getProperty("storePassword")
    val releaseKeyAlias = System.getenv("LITEBOX_KEY_ALIAS")
        ?: keystoreProps.getProperty("keyAlias")
    val releaseKeyPassword = System.getenv("LITEBOX_KEY_PASSWORD")
        ?: keystoreProps.getProperty("keyPassword")
    val hasReleaseSigning = !releaseStorePath.isNullOrBlank() &&
        file(releaseStorePath).isFile &&
        !releaseStorePassword.isNullOrBlank() &&
        !releaseKeyAlias.isNullOrBlank() &&
        !releaseKeyPassword.isNullOrBlank()

    signingConfigs {
        create("release") {
            if (hasReleaseSigning) {
                storeFile = file(releaseStorePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        debug {
            isMinifyEnabled = false
        }
    }

    buildFeatures {
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
            excludes += setOf(
                "lib/armeabi/**",
                "lib/mips/**",
                "lib/mips64/**",
                "lib/x86/**",
                "lib/riscv64/**",
            )
        }
        resources {
            excludes += setOf(
                "META-INF/INDEX.LIST",
                "META-INF/{AL2.0,LGPL2.1}",
            )
        }
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:ui"))
    implementation(project(":core:database"))
    implementation(project(":core:prefs"))
    implementation(project(":core:network"))
    implementation(project(":core:rustbridge"))
    implementation(project(":core:domain"))
    implementation(project(":core:webview"))
    implementation(project(":feature:browser"))
    implementation(project(":feature:admin"))
    implementation(project(":feature:shortcuts"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.drawerlayout)
    implementation(libs.androidx.swiperefreshlayout)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)

    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.startup.runtime)
    implementation(libs.androidx.profileinstaller)

    implementation(libs.androidx.webkit)
    implementation(libs.androidx.window)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.coil3.compose)
    implementation(libs.coil3.network.okhttp)
    implementation(libs.sqldelight.android.driver)

    testImplementation(libs.junit)
    testImplementation(libs.sqldelight.sqlite.driver)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.jna.jvm) {
        artifact { type = "jar" }
    }
}
