package ai.id.vasperalabs.litebox.buildlogic

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.testing.Test

class RustHostTestsConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        target.withAndroidCommonExtension {
            testOptions.unitTests.all { test ->
                val pslAssetFile = target.rootProject.file("app/src/main/assets/public_suffix_list.dat")
                val assetsDir = target.rootProject.file("app/src/main/assets")
                test.inputs.file(pslAssetFile).withPathSensitivity(PathSensitivity.NONE)
                test.inputs.dir(assetsDir).withPathSensitivity(PathSensitivity.RELATIVE)
                test.systemProperty("jna.library.path", target.rootProject.file("rust/target/debug").absolutePath)
                test.systemProperty("litebox.pslAssetPath", pslAssetFile.absolutePath)
                test.systemProperty("litebox.assetsDir", assetsDir.absolutePath)
            }
        }
        target.tasks.withType(Test::class.java).configureEach {
            it.dependsOn(":core:rustbridge:buildRustHostForBindgen")
        }
    }
}
