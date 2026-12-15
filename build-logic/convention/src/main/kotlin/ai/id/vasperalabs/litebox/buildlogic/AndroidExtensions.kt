package ai.id.vasperalabs.litebox.buildlogic

import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.CommonExtension
import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.Project

internal fun Project.withAndroidCommonExtension(
    configure: CommonExtension.() -> Unit,
) {
    pluginManager.withPlugin("com.android.application") {
        extensions.configure(ApplicationExtension::class.java) { it.configure() }
    }
    pluginManager.withPlugin("com.android.library") {
        extensions.configure(LibraryExtension::class.java) { it.configure() }
    }
}
