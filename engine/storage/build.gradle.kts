plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.huangguo.drama.engine.storage"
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
    implementation(project(":core:domain"))
    implementation(project(":core:database"))
    implementation(project(":core:agent"))
    implementation(project(":core:comic"))
    api(project(":engine:network-ai"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.okhttp)
    implementation(libs.okio)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
}
