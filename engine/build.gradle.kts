plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.huangguo.drama.engine"
    buildFeatures.buildConfig = true
    defaultConfig {
        val dramaApplicationId: String by rootProject.extra
        val dramaVersionName: String by rootProject.extra
        val dramaVersionCode: Int by rootProject.extra
        buildConfigField("String", "APP_ID", "\"$dramaApplicationId\"")
        buildConfigField("String", "VERSION_NAME", "\"$dramaVersionName\"")
        buildConfigField("int", "VERSION_CODE", dramaVersionCode.toString())
    }
}

dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
    implementation(project(":core:model"))
    implementation(project(":core:database"))
    implementation(project(":core:domain"))
    implementation(project(":core:agent"))
    implementation(project(":core:comic"))
    api(project(":engine:network-ai"))
    api(project(":engine:storage"))
    api(project(":engine:comic-pipeline"))
    api(project(":engine:agent-runtime"))
    api(project(":engine:worker"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime.ktx)
    api(libs.coil.runtime)
    implementation(libs.okhttp)
    implementation(libs.okio)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
}
