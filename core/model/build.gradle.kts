plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    id("litebox.android.common")
}

android {
    namespace = "ai.id.vasperalabs.litebox.core.model"

    testOptions {
        unitTests.all {
            val assetsDir = rootProject.file("app/src/main/assets")
            it.inputs.dir(assetsDir).withPathSensitivity(PathSensitivity.RELATIVE)
            it.systemProperty("litebox.assetsDir", assetsDir.absolutePath)
        }
    }
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}
