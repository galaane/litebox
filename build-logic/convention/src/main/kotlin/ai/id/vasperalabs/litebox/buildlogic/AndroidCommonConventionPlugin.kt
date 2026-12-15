package ai.id.vasperalabs.litebox.buildlogic

import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinBaseExtension

class AndroidCommonConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        target.withAndroidCommonExtension {
            compileSdk {
                version = release(37) {
                    minorApiLevel = 2
                }
            }
            defaultConfig.apply {
                minSdk = 32
            }
            compileOptions.apply {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }
            lint.apply {
                error += "MissingKeepAnnotation"
                fatal += "MissingKeepAnnotation"
            }
        }
        target.pluginManager.withPlugin("com.android.base") {
            target.extensions.findByType(KotlinBaseExtension::class.java)?.let { ext ->
                if (ext is KotlinAndroidProjectExtension) {
                    ext.compilerOptions {
                        jvmTarget.set(JvmTarget.JVM_17)
                    }
                }
            }
        }
    }
}
