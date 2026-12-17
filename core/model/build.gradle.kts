plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
}

android { namespace = "com.huangguo.drama.core.model" }

dependencies {
    implementation(libs.androidx.core.ktx)
    api(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
}
