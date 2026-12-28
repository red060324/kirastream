plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

val robolectricSdk34 = configurations.create("robolectricSdk34") {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}

val robolectricSdk35 = configurations.create("robolectricSdk35") {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}

val robolectricSdkDir = layout.buildDirectory.dir("robolectric-sdks")

val syncRobolectricSdks = tasks.register<Sync>("syncRobolectricSdks") {
    from(robolectricSdk34, robolectricSdk35)
    into(robolectricSdkDir)
}

android {
    namespace = "io.github.red060324.kirastream"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.red060324.kirastream"
        minSdk = 26
        targetSdk = 35
        // Local builds can use the migration baseline. Releases always inject both values.
        val releaseName = providers.gradleProperty("KIRASTREAM_VERSION_NAME").orNull
        val releaseCode = providers.gradleProperty("KIRASTREAM_VERSION_CODE").orNull
        require((releaseName == null) == (releaseCode == null))
        versionCode = releaseCode?.toInt() ?: 161
        versionName = releaseName ?: "1.5.11"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Default points emulator traffic to local Go server; override via -PKIRASTREAM_API_URL=https://...
        val rawApiUrl = (project.findProperty("KIRASTREAM_API_URL") as? String)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "http://10.0.2.2:8080/"
        val normalizedApiUrl = if (rawApiUrl.endsWith("/")) rawApiUrl else "$rawApiUrl/"
        buildConfigField("String", "API_BASE_URL", "\"$normalizedApiUrl\"")
    }

    val keystorePath = System.getenv("KIRASTREAM_KEYSTORE_PATH")?.trim().orEmpty()
    val hasReleaseKeystore = keystorePath.isNotEmpty() && file(keystorePath).exists()

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KIRASTREAM_STORE_PASSWORD").orEmpty()
                keyAlias = System.getenv("KIRASTREAM_KEY_ALIAS").orEmpty()
                keyPassword = System.getenv("KIRASTREAM_KEY_PASSWORD").orEmpty()
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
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

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.dependsOn(syncRobolectricSdks)
                it.systemProperty("robolectric.offline", "true")
                it.systemProperty("robolectric.dependency.dir", robolectricSdkDir.get().asFile.absolutePath)
            }
        }
    }
}

dependencies {
    implementation(project(":core-anime"))
    implementation(project(":core-music"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.datasource.okhttp)
    implementation(libs.androidx.media3.database)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.session)
    implementation(libs.material.kolor)
    implementation(libs.androidx.palette)

    implementation(libs.okhttp.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.jsoup)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.robolectric)
    add(robolectricSdk34.name, "org.robolectric:android-all-instrumented:14-robolectric-10818077-i7")
    add(robolectricSdk35.name, "org.robolectric:android-all-instrumented:15-robolectric-12650502-i7")
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)

    androidTestImplementation(libs.junit)
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:${libs.versions.okhttp.get()}")
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}
