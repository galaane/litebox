import org.gradle.api.JavaVersion
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    `java-gradle-plugin`
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    compileOnly(libs.android.gradle.plugin)
    compileOnly(libs.kotlin.gradle.plugin)
    compileOnly(libs.kotlin.compose.gradle.plugin)
}

gradlePlugin {
    plugins {
        register("androidCommon") {
            id = "litebox.android.common"
            implementationClass = "ai.id.vasperalabs.litebox.buildlogic.AndroidCommonConventionPlugin"
        }
        register("androidCompose") {
            id = "litebox.android.compose"
            implementationClass = "ai.id.vasperalabs.litebox.buildlogic.AndroidComposeConventionPlugin"
        }
        register("rustHostTests") {
            id = "litebox.rust.hostTests"
            implementationClass = "ai.id.vasperalabs.litebox.buildlogic.RustHostTestsConventionPlugin"
        }
    }
}
