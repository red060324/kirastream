plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(17)
}

// Ktor requests a newer patch. Keep this local to the resolved classpaths so
// downstream shells can still resolve their own platform test dependencies.
val desktopStdlib = "org.jetbrains.kotlin:kotlin-stdlib:${libs.versions.kotlin.get()}"
configurations.matching { it.name in setOf("compileClasspath", "runtimeClasspath", "testCompileClasspath", "testRuntimeClasspath") }
    .configureEach { resolutionStrategy.force(desktopStdlib) }

dependencies {
    api(project(":core-common"))
    api(project(":core-anime"))
    api(project(":core-music"))

    api(compose.desktop.common)
    api(compose.material3)
    api(compose.materialIconsExtended)

    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.coroutines.swing)
    api(libs.kotlinx.serialization.json)
    api(libs.ktor.client.core)
    api(libs.ktor.client.okhttp)
    api(libs.okhttp.core)
    api(libs.okio)
    api(libs.coil.compose)
    api(libs.coil.network.okhttp)
    api(libs.material.kolor)
    api(libs.sqlite.jdbc)
    api(libs.jna)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.client.mock)
    testImplementation(compose.desktop.uiTestJUnit4)
    testImplementation(compose.desktop.currentOs)
}
