plugins {
    alias(libs.plugins.android.library)
    id("litebox.android.common")
    id("litebox.rust.hostTests")
}

android {
    namespace = "ai.id.vasperalabs.litebox.core.domain"
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:database"))
    implementation(project(":core:prefs"))
    implementation(project(":core:network"))
    implementation(project(":core:rustbridge"))
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.sqldelight.sqlite.driver)
    testRuntimeOnly(libs.jna.jvm) {
        artifact { type = "jar" }
    }
}
