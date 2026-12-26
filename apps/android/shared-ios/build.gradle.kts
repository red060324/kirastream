import org.gradle.util.GradleVersion
import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFramework

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    applyDefaultHierarchyTemplate()

    // Kotlin 2.1.0's native framework artifact registration references Gradle 8's
    // DefaultArtifactPublicationSet (removed in Gradle 9). CI pins Gradle 8.10.2
    // so XCFramework tasks are always registered in CI and Android Studio, while
    // developers running Homebrew Gradle 9.x can still compile all klibs and Android builds.
    val supportsKotlin21FrameworkArtifact =
        GradleVersion.current().baseVersion < GradleVersion.version("9.0")
    val xcf = if (supportsKotlin21FrameworkArtifact) XCFramework("KiraStreamKit") else null

    listOf(
        iosArm64(),
        iosSimulatorArm64(),
    ).forEach { target ->
        if (xcf != null) {
            target.binaries.framework {
                baseName = "KiraStreamKit"
                isStatic = true
                export(project(":core-common"))
                export(project(":core-anime"))
                export(project(":core-music"))
                xcf.add(this)
            }
        }
    }

    sourceSets {
        named("iosMain") {
            dependencies {
                api(project(":core-common"))
                api(project(":core-anime"))
                api(project(":core-music"))
            }
        }
    }
}
