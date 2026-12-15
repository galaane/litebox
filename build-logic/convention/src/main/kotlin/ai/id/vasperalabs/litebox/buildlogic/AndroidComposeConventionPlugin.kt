package ai.id.vasperalabs.litebox.buildlogic

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.jetbrains.kotlin.compose.compiler.gradle.ComposeCompilerGradlePluginExtension

class AndroidComposeConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        target.pluginManager.apply("org.jetbrains.kotlin.plugin.compose")
        target.withAndroidCommonExtension {
            buildFeatures.apply {
                compose = true
            }
        }
        target.extensions.configure(ComposeCompilerGradlePluginExtension::class.java) { compose ->
            compose.stabilityConfigurationFiles.add(
                target.rootProject.layout.projectDirectory.file("compose_compiler_config.conf"),
            )
        }
    }
}
