import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.io.File
import java.net.URI
import java.security.MessageDigest

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    jvmToolchain(17)
}

// Ktor requests a newer patch. Keep this local to the resolved classpaths so
// downstream shells can still resolve their own platform test dependencies.
val desktopStdlib = "org.jetbrains.kotlin:kotlin-stdlib:${libs.versions.kotlin.get()}"
configurations.matching { it.name in setOf("compileClasspath", "runtimeClasspath", "testCompileClasspath", "testRuntimeClasspath") }
    .configureEach { resolutionStrategy.force(desktopStdlib) }

val libmpvVersion = "v0.7.3"
val libmpvAssetName = "libmpv-libs_v0.7.3_macos-arm64-video-full.tar.gz"
val libmpvDownloadUrl =
    "https://github.com/media-kit/libmpv-darwin-build/releases/download/$libmpvVersion/$libmpvAssetName"
val libmpvExpectedSha256 = "9bb168ec908b4801f4231f411e3278a0aea644a2b03ce375c880d2813ab7f949"

val nativeStagingDir = layout.buildDirectory.dir("macos-native-resources")
val nativeCommonResourcesDir = nativeStagingDir.map { it.dir("common") }
val nativeMacosResourcesDir = nativeStagingDir.map { it.dir("macos-arm64") }

// Lazily registered macOS-only native build tasks; zero host tool probing during configuration phase.
val prepareMacosLibmpv = tasks.register("prepareMacosLibmpv") {
    group = "macos-native"
    description = "Downloads/verifies pinned LGPL libmpv v0.7.3 arm64 dylibs, strips /nix/store RPATHs, adds @loader_path, and re-signs."

    val archiveOverride = providers.gradleProperty("kirastream.libmpvArchive").orNull
    val cacheDir = layout.buildDirectory.dir("libmpv-cache").get().asFile
    val outDir = nativeMacosResourcesDir.get().asFile.resolve("libmpv")
    outputs.dir(outDir)

    doLast {
        val osName = System.getProperty("os.name").orEmpty().lowercase()
        check(osName.contains("mac")) { "prepareMacosLibmpv can only execute on macOS hosts (current: $osName)" }

        cacheDir.mkdirs()
        val archiveFile = if (!archiveOverride.isNullOrBlank()) {
            File(archiveOverride).also {
                check(it.isFile) { "Configured kirastream.libmpvArchive not found: ${it.absolutePath}" }
            }
        } else {
            val cached = cacheDir.resolve(libmpvAssetName)
            if (!cached.isFile) {
                val tmp = cacheDir.resolve("$libmpvAssetName.part")
                val proc = ProcessBuilder("curl", "-fL", "--retry", "3", "-o", tmp.absolutePath, libmpvDownloadUrl)
                    .inheritIO()
                    .start()
                val exit = proc.waitFor()
                check(exit == 0) { "Failed to download $libmpvDownloadUrl (exit=$exit)" }
                check(tmp.renameTo(cached)) { "Failed to move downloaded archive into cache" }
            }
            cached
        }

        val digest = MessageDigest.getInstance("SHA-256")
        archiveFile.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
        check(actualSha256.equals(libmpvExpectedSha256, ignoreCase = true)) {
            "SHA-256 mismatch for $libmpvAssetName: expected=$libmpvExpectedSha256 actual=$actualSha256"
        }

        val extractDir = layout.buildDirectory.dir("libmpv-extract").get().asFile
        extractDir.deleteRecursively()
        extractDir.mkdirs()
        val tarProc = ProcessBuilder("tar", "-xzf", archiveFile.absolutePath, "-C", extractDir.absolutePath)
            .inheritIO()
            .start()
        check(tarProc.waitFor() == 0) { "Failed to extract $archiveFile" }

        val dylibs = extractDir.walkTopDown().filter { it.isFile && it.extension == "dylib" }.toList()
        check(dylibs.size == 18) { "Expected 18 LGPL libmpv dylibs, found ${dylibs.size}" }

        outDir.deleteRecursively()
        outDir.mkdirs()
        for (src in dylibs) {
            val dst = outDir.resolve(src.name)
            src.copyTo(dst, overwrite = true)
            dst.setWritable(true, true)

            val otoolOut = ProcessBuilder("otool", "-l", dst.absolutePath)
                .redirectErrorStream(true)
                .start()
                .let { p ->
                    val text = p.inputStream.bufferedReader().readText()
                    check(p.waitFor() == 0) { "otool -l failed for ${dst.name}" }
                    text
                }
            val rpaths = extractRpaths(otoolOut)
            for (rp in rpaths) {
                if (rp.startsWith("/nix/store") || rp.startsWith("/opt/homebrew") || rp.startsWith("/Users/")) {
                    runChecked("install_name_tool", "-delete_rpath", rp, dst.absolutePath)
                }
            }
            val hasLoaderPath = rpaths.any { it == "@loader_path" || it == "@loader_path/" }
            if (!hasLoaderPath) {
                runChecked("install_name_tool", "-add_rpath", "@loader_path", dst.absolutePath)
            }
            runChecked("codesign", "--force", "--sign", "-", dst.absolutePath)
        }
    }
}

val buildMacosSwiftBridge = tasks.register("buildMacosSwiftBridge") {
    group = "macos-native"
    description = "Compiles the slim Swift + JNI Now Playing / RemoteCommandCenter bridge for arm64 macOS 13.0+."

    val nativeSrcDir = layout.projectDirectory.dir("native/macos").asFile
    val outDir = nativeMacosResourcesDir.get().asFile.resolve("bridge")
    inputs.dir(nativeSrcDir)
    outputs.dir(outDir)

    doLast {
        val osName = System.getProperty("os.name").orEmpty().lowercase()
        check(osName.contains("mac")) { "buildMacosSwiftBridge can only execute on macOS hosts (current: $osName)" }

        val swiftSrc = nativeSrcDir.resolve("KiraNowPlayingBridge.swift")
        val jniSrc = nativeSrcDir.resolve("kira_jni_bridge.c")
        check(swiftSrc.isFile && jniSrc.isFile) { "Missing native bridge sources under ${nativeSrcDir.absolutePath}" }

        val javaHome = File(System.getProperty("java.home"))
        val jniInclude = javaHome.resolve("include")
        val jniDarwinInclude = jniInclude.resolve("darwin")
        check(jniInclude.resolve("jni.h").isFile) { "jni.h not found under ${javaHome.absolutePath}" }

        outDir.mkdirs()
        val swiftDylib = outDir.resolve("libkira_swift_core.dylib")
        val jniDylib = outDir.resolve("libkira_jni_bridge.dylib")

        runChecked(
            "swiftc",
            "-emit-library",
            "-O",
            "-target", "arm64-apple-macosx13.0",
            "-framework", "AppKit",
            "-framework", "MediaPlayer",
            "-Xlinker", "-install_name",
            "-Xlinker", "@rpath/libkira_swift_core.dylib",
            "-o", swiftDylib.absolutePath,
            swiftSrc.absolutePath,
        )
        runChecked(
            "clang",
            "-shared",
            "-O2",
            "-arch", "arm64",
            "-mmacosx-version-min=13.0",
            "-I${jniInclude.absolutePath}",
            "-I${jniDarwinInclude.absolutePath}",
            "-L${outDir.absolutePath}",
            "-lkira_swift_core",
            "-Wl,-rpath,@loader_path",
            "-install_name", "@rpath/libkira_jni_bridge.dylib",
            "-o", jniDylib.absolutePath,
            jniSrc.absolutePath,
        )
        runChecked("install_name_tool", "-add_rpath", "@loader_path", swiftDylib.absolutePath)
        runChecked("codesign", "--force", "--sign", "-", swiftDylib.absolutePath)
        runChecked("codesign", "--force", "--sign", "-", jniDylib.absolutePath)
    }
}

val copyMacosLicenses = tasks.register<Copy>("copyMacosLicenses") {
    group = "macos-native"
    description = "Copies LGPL-2.1.txt, LGPL-3.0.txt, and THIRD_PARTY_NOTICES.txt into packaged app resources."
    from(layout.projectDirectory.dir("licenses"))
    into(nativeCommonResourcesDir.map { it.dir("licenses") })
}

val prepareMacosNativeResources = tasks.register("prepareMacosNativeResources") {
    group = "macos-native"
    dependsOn(prepareMacosLibmpv, buildMacosSwiftBridge, copyMacosLicenses)
}

dependencies {
    implementation(project(":desktop-shared"))
    implementation(libs.quickjs.kt)
    implementation(compose.desktop.currentOs)

    testImplementation(libs.junit)
    testImplementation(libs.jna)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.client.mock)
    testImplementation(compose.desktop.uiTestJUnit4)
}

compose.desktop {
    application {
        mainClass = "io.github.red060324.kirastream.desktop.macos.MainKt"
        jvmArgs += listOf(
            "-Dfile.encoding=UTF-8",
            "-Djna.encoding=UTF-8",
        )
        nativeDistributions {
            targetFormats(TargetFormat.Dmg)
            packageName = "KiraStream"
            packageVersion = providers.gradleProperty("KIRASTREAM_VERSION_NAME").orNull?.trim()?.takeIf { it.isNotBlank() } ?: "1.8.0"
            vendor = "KiraStream"
            description = "KiraStream macOS Desktop Client"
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
            macOS {
                bundleID = "io.github.red060324.kirastream.macos"
                minimumSystemVersion = "13.0"
            }
        }
    }
}

tasks.matching {
    it.name == "prepareAppResources" ||
        it.name == "createDistributable" ||
        it.name == "packageDmg" ||
        it.name == "run" ||
        it.name == "test"
}.configureEach {
    if (System.getProperty("os.name").orEmpty().lowercase().contains("mac") &&
        providers.gradleProperty("kirastream.skipNativePrep").orNull?.toBoolean() != true
    ) {
        dependsOn(prepareMacosNativeResources)
    }
}

tasks.withType<Test>().configureEach {
    systemProperty("kirastream.macos.nativeResourcesDir", nativeMacosResourcesDir.get().asFile.absolutePath)
    systemProperty("kirastream.macos.commonResourcesDir", nativeCommonResourcesDir.get().asFile.absolutePath)
}

fun extractRpaths(otoolOutput: String): List<String> {
    val lines = otoolOutput.lines()
    val result = mutableListOf<String>()
    var inRpath = false
    for (line in lines) {
        val trimmed = line.trim()
        if (trimmed == "cmd LC_RPATH") {
            inRpath = true
            continue
        }
        if (inRpath && trimmed.startsWith("path ")) {
            val path = trimmed.removePrefix("path ").substringBefore(" (offset").trim()
            if (path.isNotEmpty()) result += path
            inRpath = false
        }
    }
    return result
}

fun runChecked(vararg cmd: String) {
    val proc = ProcessBuilder(*cmd).redirectErrorStream(true).start()
    val output = proc.inputStream.bufferedReader().readText()
    val exit = proc.waitFor()
    check(exit == 0) { "Command failed (exit=$exit): ${cmd.joinToString(" ")}\n$output" }
}

// A reproducible generated resource. A property change must invalidate an incremental package build.
val rawApiUrl = providers.gradleProperty("KIRASTREAM_API_URL").orElse("")
val generatedConfig = layout.buildDirectory.dir("generated/desktop-config")
val generateDesktopBuildConfig = tasks.register("generateDesktopBuildConfig") {
    inputs.property("apiBaseUrl", rawApiUrl)
    outputs.dir(generatedConfig)
    doLast {
        val raw = rawApiUrl.get().ifEmpty { "http://127.0.0.1:8080/" }
        val uri = runCatching { URI(raw) }.getOrNull()
        require(
            uri != null && uri.scheme?.lowercase() in listOf("http", "https") && !uri.host.isNullOrBlank() &&
                (uri.port == -1 || uri.port in 1..65535) && uri.userInfo == null &&
                uri.fragment == null && uri.query == null && raw.none(Char::isISOControl),
        ) { "KIRASTREAM_API_URL must be an absolute HTTP(S) base URL without credentials, a query or a fragment" }
        val normalized = uri.toASCIIString().trimEnd('/') + "/"
        val output = generatedConfig.get().file("kira-desktop-build.properties").asFile
        output.parentFile.mkdirs()
        output.writeText("apiBaseUrl=$normalized\n", Charsets.US_ASCII)
    }
}
sourceSets["main"].resources.srcDir(generateDesktopBuildConfig)
