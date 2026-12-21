import java.time.Duration

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.huangguo.drama.feature.director"
    buildFeatures.compose = true
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
            all {
                val sdkRepository = if (System.getenv("GITHUB_ACTIONS") == "true") {
                    "https://maven-central.storage-download.googleapis.com/maven2"
                } else "https://repo.maven.apache.org/maven2"
                it.systemProperty("robolectric.dependency.repo.url", sdkRepository)
                it.maxHeapSize = "2048m"
                it.timeout.set(Duration.ofMinutes(8))
            }
        }
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:domain"))
    implementation(project(":core:database"))
    implementation(project(":core:agent"))
    implementation(project(":core:comic"))
    implementation(project(":core:design"))
    implementation(project(":engine"))
    implementation(project(":feature:comic"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.coil.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.test.manifest)
}
