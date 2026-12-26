import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(17)
}

// Pinned Windows x64 MIT-compatible LGPL libmpv-2.dll build (zhongfly/mpv-winbuild -Dgpl=false)
val winLibmpvTag = "2026-12-25-af4a2cd749"
val winLibmpvAssetName = "mpv-dev-lgpl-x86_64-20261225-git-af4a2cd749.7z"
val winLibmpvDownloadUrl =
    "https://github.com/zhongfly/mpv-winbuild/releases/download/$winLibmpvTag/$winLibmpvAssetName"
val winLibmpvExpectedSha256 = "f50b754efb9a9dbb86e24c203e4a3bb3aee4fc60968061d75882cf8efdc9db79"

// Pinned Microsoft.Web.WebView2 NuGet SDK for static linking WebView2LoaderStatic.lib
val webView2SdkVersion = "1.0.2903.40"
val webView2NupkgName = "microsoft.web.webview2.$webView2SdkVersion.nupkg"
val webView2DownloadUrl =
    "https://api.nuget.org/v3-flatcontainer/microsoft.web.webview2/$webView2SdkVersion/$webView2NupkgName"
val webView2ExpectedSha256 = "ef128016dd1e51c59178c827ed5b8aa3322c57afa8675d930f8109505542ad74"

val winAppVersion: String = providers.gradleProperty("KIRASTREAM_VERSION_NAME")
    .orNull
    ?.trim()
    ?.takeIf { it.isNotBlank() }
    ?: "1.0.0"

val nativeStagingDir = layout.buildDirectory.dir("windows-native-resources")
val nativeCommonResourcesDir = nativeStagingDir.map { it.dir("common") }
val nativeWindowsResourcesDir = nativeStagingDir.map { it.dir("windows-x64") }
val webView2ExtractDir = layout.buildDirectory.dir("webview2-sdk")

// All Windows native tasks are strictly lazily registered; zero host tool probing during configuration phase.
val prepareWindowsLibmpv = tasks.register("prepareWindowsLibmpv") {
    group = "windows-native"
    description = "Downloads and SHA-256 verifies pinned Windows x64 LGPL libmpv-2.dll into loose native/ directory."

    val archiveOverride = providers.gradleProperty("kirastream.winLibmpvArchive").orNull
    val expectedShaOverride = providers.gradleProperty("kirastream.winLibmpvSha256").orNull
    val cacheDir = layout.buildDirectory.dir("libmpv-win-cache").get().asFile
    val outDir = nativeWindowsResourcesDir.get().asFile.resolve("native")
    outputs.file(outDir.resolve("libmpv-2.dll"))

    doLast {
        val osName = System.getProperty("os.name").orEmpty().lowercase()
        check(osName.contains("win")) { "prepareWindowsLibmpv can only execute on Windows hosts (current: $osName)" }

        cacheDir.mkdirs()
        val archiveFile = if (!archiveOverride.isNullOrBlank()) {
            File(archiveOverride).also {
                check(it.isFile) { "Configured kirastream.winLibmpvArchive not found: ${it.absolutePath}" }
            }
        } else {
            val cached = cacheDir.resolve(winLibmpvAssetName)
            if (!cached.isFile) {
                downloadToFile(winLibmpvDownloadUrl, cached)
            }
            cached
        }

        val expectedSha = expectedShaOverride?.trim()?.takeIf { it.isNotBlank() } ?: winLibmpvExpectedSha256
        verifySha256(archiveFile, expectedSha, winLibmpvAssetName)

        val extractDir = layout.buildDirectory.dir("libmpv-win-extract").get().asFile
        extractDir.deleteRecursively()
        extractDir.mkdirs()

        val sevenZip = findSevenZipExecutable()
        runChecked(sevenZip, "x", "-y", "-o${extractDir.absolutePath}", archiveFile.absolutePath)

        val dll = extractDir.walkTopDown()
            .firstOrNull { it.isFile && it.name.equals("libmpv-2.dll", ignoreCase = true) }
            ?: error("libmpv-2.dll not found inside extracted $winLibmpvAssetName")

        outDir.mkdirs()
        val dst = outDir.resolve("libmpv-2.dll")
        dll.copyTo(dst, overwrite = true)
        check(dst.isFile && dst.length() > 1024 * 1024) {
            "Extracted libmpv-2.dll looks invalid: ${dst.absolutePath} (${dst.length()} bytes)"
        }
    }
}

val prepareWindowsWebView2Sdk = tasks.register("prepareWindowsWebView2Sdk") {
    group = "windows-native"
    description = "Downloads and SHA-256 verifies pinned Microsoft.Web.WebView2 NuGet SDK for static linking."

    val nupkgOverride = providers.gradleProperty("kirastream.webView2Nupkg").orNull
    val expectedShaOverride = providers.gradleProperty("kirastream.webView2Sha256").orNull
    val cacheDir = layout.buildDirectory.dir("webview2-cache").get().asFile
    val sdkOut = webView2ExtractDir.get().asFile
    outputs.dir(sdkOut)

    doLast {
        cacheDir.mkdirs()
        val nupkgFile = if (!nupkgOverride.isNullOrBlank()) {
            File(nupkgOverride).also {
                check(it.isFile) { "Configured kirastream.webView2Nupkg not found: ${it.absolutePath}" }
            }
        } else {
            val cached = cacheDir.resolve(webView2NupkgName)
            if (!cached.isFile) {
                downloadToFile(webView2DownloadUrl, cached)
            }
            cached
        }

        val expectedSha = expectedShaOverride?.trim()?.takeIf { it.isNotBlank() } ?: webView2ExpectedSha256
        verifySha256(nupkgFile, expectedSha, webView2NupkgName)

        sdkOut.deleteRecursively()
        sdkOut.mkdirs()
        ZipFile(nupkgFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val dest = sdkOut.resolve(entry.name).canonicalFile
                check(dest.path.startsWith(sdkOut.canonicalPath)) { "Zip Slip detected: ${entry.name}" }
                if (entry.isDirectory) {
                    dest.mkdirs()
                } else {
                    dest.parentFile?.mkdirs()
                    zip.getInputStream(entry).use { input ->
                        dest.outputStream().use { output -> input.copyTo(output) }
                    }
                }
            }
        }

        check(sdkOut.resolve("build/native/include/WebView2.h").isFile) { "WebView2.h missing in SDK" }
        check(sdkOut.resolve("build/native/x64/WebView2LoaderStatic.lib").isFile) { "WebView2LoaderStatic.lib missing in SDK" }
        check(sdkOut.resolve("LICENSE.txt").isFile) { "LICENSE.txt missing in WebView2 NuGet package" }
    }
}

val buildWindowsWebView2Sniffer = tasks.register("buildWindowsWebView2Sniffer") {
    group = "windows-native"
    description = "Compiles out-of-process kira-webview2-sniffer.exe with MSVC /MT static CRT and WebView2LoaderStatic.lib."
    dependsOn(prepareWindowsWebView2Sdk)

    val nativeSrcDir = layout.projectDirectory.dir("native/webview2-sniffer").asFile
    val cmakeBuildDir = layout.buildDirectory.dir("webview2-sniffer-build").get().asFile
    val sdkDir = webView2ExtractDir.get().asFile
    val outDir = nativeWindowsResourcesDir.get().asFile.resolve("native")
    inputs.dir(nativeSrcDir)
    outputs.file(outDir.resolve("kira-webview2-sniffer.exe"))

    doLast {
        val osName = System.getProperty("os.name").orEmpty().lowercase()
        check(osName.contains("win")) { "buildWindowsWebView2Sniffer can only execute on Windows hosts (current: $osName)" }

        cmakeBuildDir.mkdirs()
        runChecked(
            "cmake",
            "-S", nativeSrcDir.absolutePath,
            "-B", cmakeBuildDir.absolutePath,
            "-A", "x64",
            "-DWEBVIEW2_SDK_DIR=${sdkDir.absolutePath.replace('\\', '/')}",
        )
        runChecked(
            "cmake",
            "--build", cmakeBuildDir.absolutePath,
            "--config", "Release",
        )

        val builtExe = cmakeBuildDir.resolve("Release/kira-webview2-sniffer.exe")
        check(builtExe.isFile && builtExe.length() > 16 * 1024) {
            "Built kira-webview2-sniffer.exe not found at ${builtExe.absolutePath}"
        }

        outDir.mkdirs()
        val dst = outDir.resolve("kira-webview2-sniffer.exe")
        builtExe.copyTo(dst, overwrite = true)
    }
}

val copyWindowsLicenses = tasks.register<Copy>("copyWindowsLicenses") {
    group = "windows-native"
    description = "Copies LGPL-2.1.txt, THIRD_PARTY_NOTICES.txt, and WebView2-SDK-License.txt into packaged app resources."
    dependsOn(prepareWindowsWebView2Sdk)
    from(layout.projectDirectory.dir("licenses"))
    from(webView2ExtractDir.map { it.file("LICENSE.txt") }) {
        rename { "WebView2-SDK-License.txt" }
    }
    into(nativeCommonResourcesDir.map { it.dir("THIRD_PARTY_LICENSES") })
}

val prepareWindowsNativeResources = tasks.register("prepareWindowsNativeResources") {
    group = "windows-native"
    dependsOn(prepareWindowsLibmpv, buildWindowsWebView2Sniffer, copyWindowsLicenses)
}

val packageWindowsPortableZip = tasks.register<Zip>("packageWindowsPortableZip") {
    group = "compose desktop"
    description = "Packages createDistributable Windows x64 app-image as a portable ZIP archive."
    dependsOn("createDistributable")
    archiveBaseName.set("KiraStream")
    archiveVersion.set(winAppVersion)
    archiveClassifier.set("windows-x64-portable")
    destinationDirectory.set(layout.buildDirectory.dir("compose/binaries/main/portable"))
    from(layout.buildDirectory.dir("compose/binaries/main/app/KiraStream"))
}

dependencies {
    implementation(project(":desktop-shared"))
    implementation(libs.quickjs.kt)
    implementation(libs.jna.platform)
    implementation(compose.desktop.currentOs)

    testImplementation(libs.junit)
    testImplementation(libs.jna)
    testImplementation(libs.jna.platform)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.client.mock)
    testImplementation(compose.desktop.uiTestJUnit4)
}

compose.desktop {
    application {
        mainClass = "io.github.red060324.kirastream.desktop.windows.MainKt"
        jvmArgs += listOf(
            "-Dfile.encoding=UTF-8",
            "-Djna.encoding=UTF-8",
            "-Dkira.app.version=$winAppVersion",
        )
        buildTypes.release.proguard {
            isEnabled.set(false)
        }
        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "KiraStream"
            packageVersion = winAppVersion
            vendor = "KiraStream"
            description = "KiraStream Windows x64 Desktop Client"
            modules(
                "java.desktop",
                "java.logging",
                "java.naming",
                "java.sql",
                "jdk.charsets",
                "jdk.crypto.ec",
                "jdk.unsupported",
            )
            appResourcesRootDir.set(nativeStagingDir)
            windows {
                // Fixed stable upgradeUuid so future MSI upgrades replace in-place without duplicate Uninstall entries
                upgradeUuid = "8B36F41A-9F2C-4E81-A72D-3D5C1B09A4E2"
                perUserInstall = true
                // Keep MSI program binaries under %LOCALAPPDATA%\KiraStreamApp\ (single clean folder name, avoiding
                // jpackage backslash stripping) so upgrades/uninstalls NEVER overlap user data in %LOCALAPPDATA%\KiraStream\{data,cache}\.
                installationPath = "KiraStreamApp"
                menu = true
                menuGroup = "KiraStream"
                shortcut = true
                dirChooser = true
            }
        }
    }
}

tasks.matching {
    it.name == "prepareAppResources" ||
        it.name == "createDistributable" ||
        it.name == "packageMsi" ||
        it.name == "run"
}.configureEach {
    if (System.getProperty("os.name").orEmpty().lowercase().contains("win") &&
        providers.gradleProperty("kirastream.skipNativePrep").orNull?.toBoolean() != true
    ) {
        dependsOn(prepareWindowsNativeResources)
    }
}

tasks.withType<Test>().configureEach {
    systemProperty("kira.app.version", winAppVersion)
    systemProperty("kirastream.windows.nativeResourcesDir", nativeWindowsResourcesDir.get().asFile.absolutePath)
    systemProperty("kirastream.windows.commonResourcesDir", nativeCommonResourcesDir.get().asFile.absolutePath)
    systemProperty("kira.runRealWebView2Test", System.getProperty("kira.runRealWebView2Test") ?: "false")
    System.getProperty("kira.webview2.sniffer.path")?.takeIf { it.isNotBlank() }?.let { snifferPath ->
        systemProperty("kira.webview2.sniffer.path", snifferPath)
    }
    testLogging {
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showCauses = true
        showExceptions = true
        showStackTraces = true
    }
}

fun downloadToFile(url: String, dest: File) {
    dest.parentFile?.mkdirs()
    val tmp = File(dest.parentFile, "${dest.name}.part")
    URI(url).toURL().openConnection().let { conn ->
        conn.setRequestProperty("User-Agent", "kirastream/kirastream-desktop/$winAppVersion")
        conn.getInputStream().use { input ->
            tmp.outputStream().use { output -> input.copyTo(output) }
        }
    }
    if (dest.exists()) dest.delete()
    check(tmp.renameTo(dest)) { "Failed to rename downloaded file ${tmp.absolutePath} -> ${dest.absolutePath}" }
}

fun verifySha256(file: File, expectedHex: String, label: String) {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            digest.update(buf, 0, read)
        }
    }
    val actual = digest.digest().joinToString("") { "%02x".format(it) }
    check(actual.equals(expectedHex, ignoreCase = true)) {
        "SHA-256 mismatch for $label: expected=$expectedHex actual=$actual"
    }
}

fun findSevenZipExecutable(): String {
    val candidates = listOf(
        "7z",
        "C:\\Program Files\\7-Zip\\7z.exe",
        "C:\\Program Files (x86)\\7-Zip\\7z.exe",
    )
    for (candidate in candidates) {
        if (candidate == "7z") {
            val ok = runCatching {
                ProcessBuilder("7z", "--help").redirectErrorStream(true).start().waitFor() == 0
            }.getOrDefault(false)
            if (ok) return "7z"
        } else if (Files.isRegularFile(File(candidate).toPath())) {
            return candidate
        }
    }
    error("7-Zip (7z.exe) not found on PATH or standard install locations")
}

fun runChecked(vararg cmd: String) {
    val proc = ProcessBuilder(*cmd).redirectErrorStream(true).start()
    val output = proc.inputStream.bufferedReader().readText()
    val exit = proc.waitFor()
    check(exit == 0) { "Command failed (exit=$exit): ${cmd.joinToString(" ")}\n$output" }
}
