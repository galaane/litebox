plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.sqldelight)
    id("litebox.android.common")
}

android {
    namespace = "com.galaane.litebox.core.database"
}

sqldelight {
    databases {
        create("LiteBoxDatabase") {
            packageName.set("com.galaane.litebox.core.database.litebox")
            srcDirs.setFrom("src/main/sqldelight/litebox")
        }
        create("PrefsDatabase") {
            packageName.set("com.galaane.litebox.core.database.prefs")
            srcDirs.setFrom("src/main/sqldelight/prefs")
        }
        create("ContentBlockerDatabase") {
            packageName.set("com.galaane.litebox.core.database.blocker")
            srcDirs.setFrom("src/main/sqldelight/blocker")
        }
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(libs.sqldelight.android.driver)
    implementation(libs.androidx.sqlite.framework)
    implementation(libs.sqldelight.coroutines)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
    testImplementation(libs.sqldelight.sqlite.driver)
    testImplementation(libs.kotlinx.coroutines.test)
}
