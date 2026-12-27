@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package io.github.red060324.kirastream.desktop.shared

import androidx.compose.ui.test.*
import com.sun.net.httpserver.HttpServer
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.port.*
import io.github.red060324.kirastream.desktop.shared.ui.*
import io.github.red060324.kirastream.desktop.shared.ui.music.MAX_SCRIPT_BYTES
import io.github.red060324.kirastream.desktop.shared.ui.music.readScriptFile
import io.github.red060324.kirastream.desktop.shared.ui.music.desktopRepositoryUrl
import io.github.red060324.kirastream.music.domain.*
import io.github.red060324.kirastream.music.port.JsSandboxPort
import io.github.red060324.kirastream.music.port.LxScriptValidationResult
import io.github.red060324.kirastream.music.provider.MusicSourceCatalogParser
import io.github.red060324.kirastream.music.provider.RecommendedMusicSources
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

private class SourceFixture {
    val requests = CopyOnWriteArrayList<String>()
    val clients = CopyOnWriteArrayList<HttpClient>()
    @Volatile var version = 1
    @Volatile var outage = false
    @Volatile var damaged = false
    @Volatile var noHash = false
    private fun entry(name: String): String {
        val script = "valid $name:$version"
        val hash = MessageDigest.getInstance("SHA-256").digest(script.encodeToByteArray()).joinToString("") { "%02x".format(it) }
        val field = if (noHash) "" else ""","sha256":"$hash""""
        return """{"id":"$name","name":"$name","version":"$version","url":"$name.js"$field}"""
    }

    fun client(): HttpClient {
        val http = HttpClient(MockEngine { req ->
            val path = req.url.encodedPath
            requests += req.url.toString()
            when {
                outage -> respond("unavailable", HttpStatusCode.InternalServerError)
                path.endsWith("index.json") -> respond("[${entry("Alpha")},${entry("Beta")}]")
                damaged -> respond("invalid content")
                else -> respond("valid ${path.substringAfterLast('/').removeSuffix(".js")}:$version")
            }
        }) { install(HttpTimeout) }
        clients += http
        return http
    }
}

private class SourceSandbox(val backend: TestScripts = TestScripts("https://93.184.216.34")) : JsSandboxPort by backend {
    val evicted = CopyOnWriteArrayList<String>()
    val cleared = CopyOnWriteArrayList<String>()
    val slots = AtomicInteger()
    val probes = AtomicInteger()
    val peak = AtomicInteger()
    override suspend fun validateScript(rawScript: String): LxScriptValidationResult {
        require(rawScript.startsWith("valid "))
        val title = rawScript.removePrefix("valid ").substringBefore(':')
        return LxScriptValidationResult(
            LxScriptMetadata(title, version = rawScript.substringAfter(':')),
            listOf("wy", "kw", "kg").map { LxPlatformCapability(it, listOf(AudioQuality.Q128K, AudioQuality.Q320K)) },
        )
    }
    var holdEviction: CompletableDeferred<Unit>? = null
    override suspend fun evictScript(scriptId: String) {
        holdEviction?.await()
        evicted += scriptId
    }
    override fun clearCircuit(scriptId: String) { cleared += scriptId }
    override suspend fun withProbeSession(
        script: LxScriptRecord, timeoutMs: Long,
        consume: suspend (suspend (AudioTrack, AudioQuality) -> LxPlatformProbeResult) -> Unit,
    ) {
        slots.incrementAndGet()
        consume { track, _ ->
            peak.accumulateAndGet(probes.incrementAndGet(), ::maxOf)
            try {
                delay(30)
                LxPlatformProbeResult(track.key.sourceCode, track.key.sourceCode != "kw", 30)
            } finally {
                probes.decrementAndGet()
            }
        }
    }
}

class DesktopMusicSourceTest {
    @get:Rule val dir = TemporaryFolder()
    private val root get() = dir.root.toPath()
    private val fixture = SourceFixture()
    private val sandbox = SourceSandbox()
    private val repo = RecommendedMusicSources.DEFAULT_REPO_URL
    private val nav = DesktopShellNavigationState(DesktopTab.MUSIC).apply { push(DesktopPage.Sources) }

    @Test
    fun `V-12a first launch and shutdown leave QuickJS cold and closing repository calls cannot close either music client`() =
        runBlocking {
            val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            val cookies = CopyOnWriteArrayList<String>()
            server.createContext("/") { req ->
                req.use {
                    req.requestHeaders.getFirst("Cookie")?.let(cookies::add)
                    if (req.requestURI.path == "/redirect") {
                        req.responseHeaders.add("Location", "/target")
                        req.responseHeaders.add("Set-Cookie", "buvid=PRIVATE; Path=/")
                        req.sendResponseHeaders(302, -1)
                    } else {
                        req.sendResponseHeaders(200, 2)
                        req.responseBody.write("ok".encodeToByteArray())
                    }
                }
            }
            server.start()
            try {
                val url = "http://127.0.0.1:${server.address.port}"
                val app = DesktopAppContainer(
                    tempPorts(root), apiHttpClientFactory = ::noNetworkClient,
                    audioPlayerOverride = ControlledAudio(), videoPlayerOverride = ControlledVideo(),
                    lxImportHttpClientFactory = fixture::client,
                )
                app.use {
                    assertFalse(app.sandboxInitialized)
                    assertNotSame(app.musicCatalogHttpClient, app.musicCookieFreeClient)
                    assertEquals(2, app.lxScriptProvider.fetchSourceCatalog(repo).size)
                    assertEquals("ok", app.musicCatalogHttpClient.get("$url/redirect").bodyAsText())
                    cookies.clear()
                    assertEquals(302, app.musicCookieFreeClient.get("$url/redirect").status.value)
                    assertEquals("ok", app.musicCookieFreeClient.get("$url/target").bodyAsText())
                    assertTrue(cookies.isEmpty())
                    assertTrue(fixture.clients.none { it.isActive })
                    assertTrue(app.musicCookieFreeClient.isActive && app.musicCatalogHttpClient.isActive)
                }
                assertFalse(app.sandboxInitialized)
                assertFalse(app.musicCookieFreeClient.isActive || app.musicCatalogHttpClient.isActive)
            } finally {
                server.stop(0)
            }
        }

    @Test
    fun `V-12a V-13a source settings visit is offline and one click completes both checked installs and serial probes`() {
        val catalog = DesktopCatalogFixture()
        DesktopTestApp(root, catalog.client, sandbox, imports = fixture::client).use { f ->
            val app = f.app
            val prefs = app.musicPreferences
            val store = app.database.lxScriptStore
            fun scripts() = runBlocking { store.getScripts() }
            runDesktopComposeUiTest(width = 1280, height = 800) {
                setContent { DesktopShellApp(app, nav) }
                waitTag("music_one_click")
                onNodeWithTag("import_LOCAL_FILE").assertDoesNotExist()
                assertTrue(catalog.requests.isEmpty() && fixture.requests.isEmpty())
                click("default_quality_128k")
                assertEquals(AudioQuality.Q128K, prefs.getPreferredQuality())
                click("auto_fallback")
                assertFalse(prefs.isAutoFallbackEnabled())
                click("auto_fallback")
                click("music_one_click")
                awaitUI("both scripts installed") { prefs.getScriptPriorityOrder().size == 2 }
                val first = scripts().single { it.metadata.name == "Alpha" }
                val backup = scripts().single { it.metadata.name == "Beta" }
                assertTrue(first.isActive)
                assertFalse(backup.isActive)
                assertEquals(listOf(first.id, backup.id), prefs.getScriptPriorityOrder())
                assertEquals(repo, fixture.requests.first())
                assertEquals(3, fixture.clients.distinct().size)
                app.musicController.playFromQueue(listOf(song("active")), 0)
                awaitUI("primary") { f.audio.loads.size == 1 }
                assertEquals("wy:${first.id}:128k", sandbox.backend.attempts.last())
                onNodeWithTag("script_up_${backup.id}").performScrollTo().performClick()
                assertEquals(listOf(backup.id, first.id), prefs.getScriptPriorityOrder())
                onNodeWithTag("script_probe_${backup.id}").performScrollTo().performClick()
                for (platform in listOf("wy", "kw", "kg")) waitTag("probe_$platform")
                onNodeWithTag("probe_kw").assertTextContains("暂不可用", substring = true)
                onNodeWithTag("probe_wy").assertTextContains("可用", substring = true)
                assertEquals(1, sandbox.slots.get())
                assertEquals(1, sandbox.peak.get())
                assertFalse(first.id in sandbox.evicted || first.id in sandbox.cleared)
                assertEquals(DesktopPlaybackState.PLAYING, f.audio.state.value.state)
                fixture.version = 2
                onNodeWithTag("script_update_${backup.id}").performScrollTo().performClick()
                awaitUI("preserved inactive update") { scripts().any { it.id == backup.id && it.metadata.version == "2" } }
                assertTrue(scripts().single { it.isActive }.id == first.id)
                assertFalse(scripts().single { it.id == backup.id }.isActive)
                assertEquals(1, f.audio.loads.size)
                onNodeWithTag("repo_input").performScrollTo().performTextReplacement("http://example.test/index.json")
                val previous = fixture.requests.size
                onNodeWithTag("repo_check").performScrollTo().performClick()
                onNodeWithTag("repo_feedback").assertTextContains("HTTPS", substring = true)
                assertEquals(previous, fixture.requests.size)
                onNodeWithTag("repo_input").performTextReplacement("https://example.test/../index.json")
                onNodeWithTag("repo_check").performScrollTo().performClick()
                onNodeWithTag("repo_feedback").assertTextContains("HTTPS", substring = true)
                assertEquals(previous, fixture.requests.size)
                onNodeWithTag("repo_input").performTextReplacement("https://example.test/index.json")
                onNodeWithTag("repo_check").performScrollTo().performClick()
                waitTag("repo_entry_Alpha")
                assertEquals("https://example.test/index.json", prefs.getSourceRepoUrl())
                onNodeWithTag("repo_default").performScrollTo().performClick()
                onNodeWithTag("repo_entry_Alpha").assertDoesNotExist()
                assertEquals(repo, prefs.getSourceRepoUrl())
            }
        }
    }

    @Test
    fun `V-12a V-14a three import paths legacy origin failed update delete confirmation and cleanup`() {
        val file = root.resolve("source.js")
        val picks = AtomicInteger()
        val picker = DesktopFilePickerPort { _, extensions ->
            assertEquals(listOf("js"), extensions)
            if (picks.incrementAndGet() == 1) null else file
        }
        DesktopTestApp(root, scripts = sandbox, imports = fixture::client, ports = tempPorts(root).copy(filePicker = picker)).use { f ->
            val app = f.app
            val store = app.database.lxScriptStore
            val prefs = app.musicPreferences
            fun active() = runBlocking { store.getActiveScript() }
            runBlocking { app.install("legacy", primary = true) }
            runDesktopComposeUiTest(width = 1280, height = 800) {
                setContent { DesktopShellApp(app, nav) }
                waitTag("script_legacy")
                onNodeWithTag("script_origin_legacy").assertDoesNotExist()
                onNodeWithTag("script_update_legacy").assertDoesNotExist()
                click("import_LOCAL_FILE")
                click("music_script_import_button")
                awaitUI("file dialog canceled") { picks.get() == 1 }
                assertEquals("legacy", active()?.id)
                Files.write(file, ByteArray(MAX_SCRIPT_BYTES + 1))
                click("music_script_import_button")
                waitTag("music_script_feedback")
                assertEquals("legacy", active()?.id)
                Files.writeString(file, "valid local:1")
                click("music_script_import_button")
                awaitUI("local file") { active()?.metadata?.name == "local" }
                assertEquals(LxScriptImportKind.LOCAL_FILE, prefs.getScriptMeta(active()!!.id)?.importKind)
                click("import_TEXT_PASTE")
                onNodeWithTag("music_script_input").performTextReplacement("valid Alpha:1")
                click("music_script_import_button")
                awaitUI("paste") { active()?.metadata?.name == "Alpha" }
                val pasted = checkNotNull(active())
                assertEquals(LxScriptImportKind.TEXT_PASTE, prefs.getScriptMeta(pasted.id)?.importKind)
                onNodeWithTag("repo_check").performScrollTo().performClick()
                waitTag("repo_entry_Alpha")
                onNodeWithTag("repo_entry_Alpha").assertIsEnabled().performScrollTo().performClick()
                awaitUI("same name kept distinct") { runBlocking { store.getScripts().count { it.metadata.name == "Alpha" } } == 2 }
                assertEquals(pasted.id, active()?.id)
                onNodeWithTag("import_HTTPS_URL").performScrollTo().performClick()
                onNodeWithTag("music_script_input").performScrollTo().performTextReplacement("https://github.com/fixture/sample/blob/main/Delta.js")
                onNodeWithTag("music_script_import_button").performScrollTo().performClick()
                awaitUI("https import") { active()?.metadata?.name == "Delta" }
                assertEquals("https://raw.githubusercontent.com/fixture/sample/main/Delta.js", fixture.requests.last())
                val delta = checkNotNull(active())
                val id = delta.id
                app.musicController.playFromQueue(listOf(song("writing")), 0)
                awaitUI("playing") { f.audio.loads.size == 1 }
                for (isOutage in listOf(true, false)) {
                    fixture.outage = isOutage
                    fixture.damaged = !isOutage
                    val before = fixture.clients.size
                    onNodeWithTag("script_update_$id").performScrollTo().performClick()
                    awaitUI("failed update") {
                        fixture.clients.size > before && onAllNodesWithText("操作失败", substring = true).fetchSemanticsNodes().isNotEmpty()
                    }
                    assertEquals(delta, active())
                    assertEquals(DesktopPlaybackState.PLAYING, f.audio.state.value.state)
                }
                onNodeWithTag("script_delete_$id").performScrollTo().performClick()
                onNodeWithText("取消").performClick()
                assertEquals(delta, active())
                onNodeWithTag("script_delete_$id").performScrollTo().performClick()
                val release = CompletableDeferred<Unit>()
                sandbox.holdEviction = release
                try {
                    click("confirm_delete")
                    awaitUI("deleted row is disposed") { onAllNodesWithTag("script_$id").fetchSemanticsNodes().isEmpty() }
                    click("nav_tab_settings")
                } finally {
                    release.complete(Unit)
                }
                awaitUI("delete evicts") { id in sandbox.evicted && id in sandbox.cleared }
                assertNull(runBlocking { store.getScriptById(id) })
                assertNull(prefs.getScriptMeta(id))
                assertNotNull(active())
                assertEquals(active()?.id, prefs.getActiveScriptId())
                assertFalse(id in prefs.getScriptPriorityOrder())
            }
        }
    }

    @Test
    fun `V-13a missing or tampered index checksums fail before save without trying another mirror`() = runBlocking {
        DesktopTestApp(root, scripts = sandbox, imports = fixture::client).use { f ->
            val provider = f.app.lxScriptProvider
            for (url in listOf("http://example.test/index.json", "https://example.test/../index.json",
                "https://example.test/a/%2e%2e/index.json", "https://example.test/a%2Fb/index.json")) {
                assertTrue(runCatching { provider.fetchSourceCatalog(desktopRepositoryUrl(url)) }.isFailure)
            }
            assertTrue(fixture.requests.isEmpty())
            assertTrue(runCatching {
                MusicSourceCatalogParser.parseIndex("""[{"id":"a","name":"A","url":"../a.js","version":"1"}]""", repo)
            }.isFailure)
            for (mirror in listOf(true, false)) for (missing in listOf(true, false)) {
                fixture.noHash = missing
                fixture.damaged = !missing
                val item = provider.fetchSourceCatalog(repo, mirror).first()
                val base = fixture.requests.size
                val bad = runCatching { provider.installFromCatalogItem(item, repo, mirror) }.exceptionOrNull()
                assertTrue((bad as? MusicDomainException)?.error is MusicError.SecurityViolation)
                assertEquals(if (missing) 0 else 1, fixture.requests.size - base)
                if (mirror && !missing) assertTrue(fixture.requests.last().startsWith(RecommendedMusicSources.MIRROR_PREFIXES.first()))
                assertTrue(f.app.database.lxScriptStore.getScripts().isEmpty())
                assertTrue(f.app.musicPreferences.getAllScriptMeta().isEmpty())
            }
            val local = root.resolve("boundary.js")
            Files.write(local, ByteArray(MAX_SCRIPT_BYTES) { 65 })
            assertEquals(MAX_SCRIPT_BYTES, readScriptFile(local).length)
            Files.write(local, ByteArray(MAX_SCRIPT_BYTES + 1))
            assertTrue(runCatching { readScriptFile(local) }.isFailure)
        }
    }
}
