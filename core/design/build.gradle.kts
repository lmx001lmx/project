plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.huangguo.drama.core.design"
    buildFeatures.compose = true
}

dependencies {
    implementation(project(":core:model"))
    api(platform(libs.androidx.compose.bom))
    api(libs.androidx.ui)
    api(libs.androidx.material3)
    api(libs.androidx.material.icons.core)
    implementation(libs.coil.compose)
    implementation(libs.kotlinx.coroutines.android)
}
