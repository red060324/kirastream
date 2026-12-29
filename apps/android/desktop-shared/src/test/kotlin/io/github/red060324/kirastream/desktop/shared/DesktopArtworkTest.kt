package io.github.red060324.kirastream.desktop.shared

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import coil3.BitmapImage
import coil3.PlatformContext
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.materialkolor.ktx.themeColorOrNull
import com.sun.net.httpserver.HttpServer
import io.github.red060324.kirastream.core.domain.model.StorageTier
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.ui.theme.DesktopCoverColorExtractor
import io.github.red060324.kirastream.desktop.shared.ui.theme.lyricBackdrop
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.music.domain.LyricsDocument
import io.github.red060324.kirastream.music.domain.MusicDomainId
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.jetbrains.skia.Bitmap
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO
import javax.swing.SwingUtilities

internal fun samplePng(rgb: Int, size: Int = 64): ByteArray {
    val image = BufferedImage(size, size, BufferedImage.TYPE_INT_RGB)
    val graphics = image.createGraphics()
    try {
        graphics.color = java.awt.Color(rgb)
        graphics.fillRect(0, 0, size, size)
    } finally {
        graphics.dispose()
    }
    return ByteArrayOutputStream().use {
        ImageIO.write(image, "PNG", it)
        it.toByteArray()
    }
}

class DesktopArtworkTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun `V-10a independent bounded quantization never closes the shared image and meets lyric contrast`() = runBlocking {
        val png = mapOf("red" to samplePng(0xFF0000, 1024), "blue" to samplePng(0x0000FF, 1024),
            "white" to samplePng(0xFFFFFF), "yellow" to samplePng(0xFFFF00), "bad" to byteArrayOf(0, 1))
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.use {
                val body = png[it.requestURI.path.drop(1)] ?: png.getValue("red")
                it.responseHeaders.add("Content-Type", "image/png")
                it.sendResponseHeaders(200, body.size.toLong())
                it.responseBody.write(body)
            }
        }
        server.start()
        try {
            DesktopAppContainer(tempPorts(temp.root.toPath())).use { app ->
                val base = "http://127.0.0.1:${server.address.port}"
                val request = ImageRequest.Builder(PlatformContext.INSTANCE).data("$base/red").size(256, 256).build()
                val shown = app.musicImageLoader.execute(request) as SuccessResult
                val original = (shown.image as BitmapImage).bitmap
                val memoryKeys = app.sharedImageMemoryCache.keys.toSet()
                assertTrue(memoryKeys.isNotEmpty())
                val caller = Thread.currentThread()
                val sizes = CopyOnWriteArrayList<Int>()
                val extractor = DesktopCoverColorExtractor(app.musicImageLoader) { bitmap ->
                    assertFalse(SwingUtilities.isEventDispatchThread())
                    assertNotSame(caller, Thread.currentThread())
                    sizes += maxOf(bitmap.width, bitmap.height)
                    bitmap.themeColorOrNull()
                }
                val start = System.nanoTime()
                val red = checkNotNull(extractor.extract("$base/red"))
                val blue = checkNotNull(extractor.extract("$base/blue"))
                assertTrue("RB reversal: $red", red.red > .8f && red.blue < .2f)
                assertTrue("RB reversal: $blue", blue.blue > .8f && blue.red < .2f)
                for ((name, seed) in mapOf("white" to Color.White, "yellow" to Color.Yellow)) {
                    val back = lyricBackdrop(extractor.extract("$base/$name") ?: seed)
                    for (bg in listOf(back, lyricBackdrop(seed))) {
                        val fg = Color.White.copy(alpha = .74f).compositeOver(bg)
                        assertTrue((fg.luminance() + .05f) / (bg.luminance() + .05f) >= 4.5f)
                    }
                }
                assertNull(extractor.extract("$base/bad"))
                assertNull(extractor.extract(""))
                Bitmap().use { assertNull(extractor.sample(it)) }
                repeat(50) { assertNotNull(extractor.extract("$base/large$it")) }
                val before = sizes.size
                assertEquals(red, extractor.extract("$base/large49"))
                assertEquals(before, sizes.size)
                assertEquals(red, extractor.extract("$base/large17"))
                assertEquals(before + 1, sizes.size)
                assertTrue(sizes.all { it in 1..128 })
                assertEquals(memoryKeys, app.sharedImageMemoryCache.keys)
                assertFalse(original.isClosed)
                assertEquals(0xFFFF0000.toInt(), original.getColor(20, 20))
                println("COVER_BENCH samples=${sizes.size} max_edge=${sizes.max()} elapsed_ms=${(System.nanoTime()-start)/1_000_000}")
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `V-15a live cover route reload falls back on 500 then both caches survive music clear`() = runBlocking {
        val image = samplePng(0x4488CC)
        val hits = CopyOnWriteArrayList<String>()
        val servers = List(2) { idx ->
            HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                createContext("/") { exchange ->
                    exchange.use {
                        hits += "$idx ${it.requestURI.path} ${it.requestHeaders.getFirst("User-Agent")}"
                        it.responseHeaders.add("Content-Type", "image/png")
                        it.sendResponseHeaders(200, image.size.toLong())
                        it.responseBody.write(image)
                    }
                }
                start()
            }
        }
        fun base(i: Int) = "http://127.0.0.1:${servers[i].address.port}/"
        try {
            DesktopAppContainer(tempPorts(temp.root.toPath()).copy(defaultApiBaseUrl = base(0))).use { app ->
                suspend fun load(url: String, anime: Boolean = true) {
                    val loader = if (anime) app.animeImageLoader else app.musicImageLoader
                    assertTrue(loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(url).build()) is SuccessResult)
                }
                load("https://lain.bgm.tv/pic/cover/l/a.png")
                assertTrue(app.reloadContainer(base(1)).isSuccess)
                load("https://proxy.redverse.top/img/pic/cover/l/b.png")
                assertTrue(hits.first().startsWith("0 /api/v1/img/pic/cover/l/a.png kirastream/kirastream-desktop/"))
                assertTrue(hits.last().startsWith("1 /api/v1/img/pic/cover/l/b.png kirastream/kirastream-desktop/"))
                val seen = mutableListOf<Request>()
                val fallback = app.coilOkHttpClient.newBuilder().addInterceptor { chain ->
                    val request = chain.request()
                    seen += request
                    Response.Builder().protocol(Protocol.HTTP_1_1).message("fixture").request(request)
                        .code(if (seen.size == 1) 500 else 200).body(image.toResponseBody("image/png".toMediaType())).build()
                }.build()
                fallback.newCall(Request.Builder().url("https://lain.bgm.tv/pic/cover/l/c.png")
                    .header("Cookie", "private").header("Authorization", "private").build()).execute().use {
                    assertEquals(200, it.code)
                }
                assertEquals(listOf("127.0.0.1", "lain.bgm.tv"), seen.map { it.url.host })
                assertNull(seen.first().header("Authorization"))
                assertNull(seen.first().header("Cookie"))
                load(base(1) + "music.png", false)
                val doc = LyricsDocument(plainText = "local fixture")
                app.lyricsCache.write("key", doc)
                val ttl = app.paths.catalogTtlDir(MusicDomainId).resolve("entry")
                Files.createDirectories(ttl.parent)
                Files.write(ttl, byteArrayOf(1))
                val animeDir = app.paths.coversCacheDir(AnimeDomainId)
                val animeFiles = Files.list(animeDir).use { it.toList().toSet() }
                assertTrue(animeFiles.size > 1)
                app.storageManager.clearTemporaryCache(MusicDomainId, StorageTier.META_COVER_CACHE)
                assertNull(app.lyricsCache.read("key"))
                assertFalse(Files.exists(ttl))
                assertTrue(Files.exists(app.paths.coversCacheDir(MusicDomainId).resolve("journal")))
                assertEquals(animeFiles, Files.list(animeDir).use { it.toList().toSet() })
                app.lyricsCache.write("key", doc)
                assertEquals(doc, app.lyricsCache.read("key"))
                load(base(1) + "new.png", false)
                assertTrue(hits.last().contains("new.png"))
                assertEquals(base(0), app.resetApiBaseUrl().getOrThrow())
            }
        } finally {
            servers.forEach { it.stop(0) }
        }
    }
}
