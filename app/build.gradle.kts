import org.gradle.api.GradleException
import java.time.Duration

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.huangguo.drama"
    compileSdk = 35

    val dramaApplicationId: String by rootProject.extra
    val dramaVersionName: String by rootProject.extra
    val dramaVersionCode: Int by rootProject.extra
    val ciStrictRelease = System.getenv("CI_STRICT_RELEASE")?.trim() == "true"

    val releaseStoreFilePath = System.getenv("RELEASE_STORE_FILE")?.trim().orEmpty()
    val releaseStorePassword = System.getenv("RELEASE_STORE_PASSWORD")?.trim().orEmpty()
    val releaseKeyAlias = System.getenv("RELEASE_KEY_ALIAS")?.trim().orEmpty()
    val releaseKeyPassword = System.getenv("RELEASE_KEY_PASSWORD")?.trim().orEmpty()
    val releaseStoreFile = releaseStoreFilePath
        .takeIf { it.isNotEmpty() }
        ?.let { path -> file(path).takeIf { it.isFile } }
    val hasReleaseSigning = releaseStoreFile != null &&
        releaseStorePassword.isNotEmpty() &&
        releaseKeyAlias.isNotEmpty() &&
        releaseKeyPassword.isNotEmpty()

    if (ciStrictRelease && !hasReleaseSigning) {
        throw GradleException(
            "CI_STRICT_RELEASE=true requires valid RELEASE_STORE_FILE, RELEASE_STORE_PASSWORD, " +
                "RELEASE_KEY_ALIAS, and RELEASE_KEY_PASSWORD; silent fallback to debug.keystore is forbidden."
        )
    }

    defaultConfig {
        applicationId = dramaApplicationId
        minSdk = 26
        targetSdk = 35
        versionCode = dramaVersionCode
        versionName = dramaVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        create("release") {
            if (hasReleaseSigning) {
                storeFile = releaseStoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            } else if (ciStrictRelease) {
                throw GradleException(
                    "CI_STRICT_RELEASE=true: missing Release signing credentials, refusing debug.keystore fallback."
                )
            } else {
                storeFile = file("debug.keystore")
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
        checkDependencies = true
        warningsAsErrors = false
        htmlReport = true
        xmlReport = true
        disable += setOf(
            "GradleDependency",
            "NewerVersionAvailable",
            "ObsoleteLintCustomCheck"
        )
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
            all {
                // Avoid Maven Central rate limits on shared GitHub runners. Robolectric still
                // verifies the SDK JAR and POM checksums from the mirror.
                val sdkRepository = if (System.getenv("GITHUB_ACTIONS") == "true") {
                    "https://maven-central.storage-download.googleapis.com/maven2"
                } else "https://repo.maven.apache.org/maven2"
                it.systemProperty("robolectric.dependency.repo.url", sdkRepository)
                it.maxHeapSize = "2048m"
                it.timeout.set(Duration.ofMinutes(8))
                it.testLogging {
                    events("started", "passed", "failed", "skipped")
                    // Keep the idle-resource diagnosis and thread location even if a task timeout
                    // prevents Gradle from finishing the HTML report.
                    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                }
            }
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:domain"))
    implementation(project(":core:database"))
    implementation(project(":core:media"))
    implementation(project(":core:design"))
    implementation(project(":core:agent"))
    implementation(project(":core:comic"))
    implementation(project(":engine"))
    implementation(project(":feature:comic"))
    implementation(project(":feature:playback"))
    implementation(project(":feature:queue"))
    implementation(project(":feature:director"))
    implementation(project(":feature:studio"))
    implementation(project(":feature:settings"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.core)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.effect)
    implementation(libs.androidx.media3.common)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime.ktx)

    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.androidx.exifinterface)

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.androidx.work.testing)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.ui.test.junit4)

    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
}
