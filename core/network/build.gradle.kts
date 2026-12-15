plugins {
    alias(libs.plugins.android.library)
    id("litebox.android.common")
    id("litebox.rust.hostTests")
}

android {
    namespace = "ai.id.vasperalabs.litebox.core.network"
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:rustbridge"))
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
    testImplementation(libs.okio)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.jna.jvm) {
        artifact { type = "jar" }
    }
}
