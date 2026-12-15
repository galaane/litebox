plugins {
    alias(libs.plugins.android.library)
    id("litebox.android.common")
    id("litebox.android.compose")
    id("litebox.rust.hostTests")
}

android {
    namespace = "ai.id.vasperalabs.litebox.feature.shortcuts"
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:rustbridge"))
    implementation(project(":core:ui"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.coil3.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.jna.jvm) {
        artifact { type = "jar" }
    }
}
