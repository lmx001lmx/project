plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.detekt) apply false
}

val detektVersion = libs.versions.detekt.get()

// APK metadata and engine diagnostics must agree for every CI build.
val ciRunNumber = providers.environmentVariable("GITHUB_RUN_NUMBER").orNull?.toIntOrNull() ?: 1
extra["dramaApplicationId"] = "com.huangguo.drama"
extra["dramaVersionName"] = "1.1.$ciRunNumber"
extra["dramaVersionCode"] = 100 + ciRunNumber

// Keep all library bytecode compatible with the app and its Android 8 minimum.
subprojects {
    pluginManager.withPlugin("com.android.library") {
        extensions.configure<com.android.build.api.dsl.LibraryExtension> {
            compileSdk = 35
            defaultConfig.minSdk = 26
            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }
            lint {
                abortOnError = true
                checkReleaseBuilds = true
                disable += setOf("GradleDependency", "NewerVersionAvailable", "ObsoleteLintCustomCheck")
            }
        }
    }
    pluginManager.withPlugin("org.jetbrains.kotlin.android") {
        extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension> {
            compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
        pluginManager.apply("io.gitlab.arturbosch.detekt")
        extensions.configure<io.gitlab.arturbosch.detekt.extensions.DetektExtension> {
            toolVersion = detektVersion
            buildUponDefaultConfig = true
            parallel = true
            config.setFrom(rootProject.files("config/detekt/detekt.yml"))
            baseline = file("detekt-baseline.xml")
        }
        tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach {
            jvmTarget = "17"
            exclude("**/build/**", "**/generated/**")
            reports {
                html.required.set(true)
                xml.required.set(true)
                sarif.required.set(true)
                txt.required.set(false)
                md.required.set(false)
            }
        }
    }
}
