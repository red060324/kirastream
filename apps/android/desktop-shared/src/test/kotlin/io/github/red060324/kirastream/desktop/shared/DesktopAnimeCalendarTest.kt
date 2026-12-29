@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package io.github.red060324.kirastream.desktop.shared

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlaybackState
import io.github.red060324.kirastream.desktop.shared.ui.DesktopShellApp
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO

class DesktopAnimeCalendarTest {
    @get:Rule val dir = TemporaryFolder()
    private val requests = CopyOnWriteArrayList<Url>()
    private val poster by lazy {
        val file = dir.newFile("poster.png")
        ImageIO.write(BufferedImage(60, 80, BufferedImage.TYPE_INT_RGB), "png", file)
        file.toURI().toASCIIString()
    }

    private fun summary(day: Int) = """
        {"bgmId":$day,"title":"Show $day","titleCn":"节目 $day","coverUrl":"$poster",
        "airWeekday":$day,"airDate":"2026-12-21","rating":8.3,"ratingCount":50,"rank":${if (day == 1) 12 else 0}}
    """.trimIndent()

    private var timeoutCalendar = false

    private fun api() = HttpClient(MockEngine { req ->
        requests += req.url
        if (timeoutCalendar && req.url.encodedPath.endsWith("/calendar")) {
            throw java.net.SocketTimeoutException("https://api.invalid/?token=private-token")
        }
        val result = when (req.url.encodedPath.substringAfterLast('/')) {
            "calendar" -> {
                val days = (1..7).joinToString(",") {
                    """{"weekday":$it,"weekdayCn":"星期$it","items":[${summary(it)}]}"""
                }
                """{"days":[$days]}"""
            }
            "search" -> """{"items":[${summary(8)}]}"""
            else -> """{"anime":${summary(1)},"summary":"第一周","tags":["自然"],"episodes":[{"bgmEpId":11,
                "epNumber":1.0,"title":"Part","titleCn":"前篇","airDate":"2026-12-21","duration":"24m"}],
                "officialSites":[],"demoStreamUrl":""}"""
        }
        respond(result, headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
    }) {
        install(HttpTimeout)
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
    }

    @Test
    fun `V-4a calendar timeouts keep private addresses out of the card and retry succeeds once`() {
        timeoutCalendar = true
        DesktopTestApp(dir.root.toPath(), api = ::api).use { f ->
            runDesktopComposeUiTest(width = 1024, height = 740) {
                setContent { DesktopShellApp(f.app) }
                waitTag("anime_error_card")
                onNodeWithText("private-token", substring = true).assertDoesNotExist()
                assertEquals(1, requests.size)
                timeoutCalendar = false
                onNodeWithText("重试").performClick()
                waitTag("anime_item_${LocalDate.now().dayOfWeek.value}")
                onNodeWithTag("anime_error_card").assertDoesNotExist()
                assertEquals(2, requests.size)
            }
        }
    }

    @Test
    fun `V-1b seven days poster ratio rank keyword tag and two playback paths`() {
        DesktopTestApp(dir.root.toPath(), api = ::api).use { f ->
            runDesktopComposeUiTest(width = 1280, height = 800) {
                setContent { DesktopShellApp(f.app) }
                val today = LocalDate.now().dayOfWeek.value
                waitTag("anime_item_$today")
                onNodeWithTag("anime_day_$today").assertIsSelected()
                for (day in 1..7) {
                    click("anime_day_$day")
                    waitTag("anime_item_$day")
                    onNodeWithTag("anime_day_$day").assertIsSelected()
                    for (other in 1..7) if (other != day) onNodeWithTag("anime_item_$other").assertDoesNotExist()
                    onAllNodesWithText("排名 #12", substring = true).assertCountEquals(if (day == 1) 1 else 0)
                    onNodeWithText("排名 #0", substring = true).assertDoesNotExist()
                }
                click("anime_day_1")
                fun assertPoster(tag: String) {
                    val size = onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().size
                    assertTrue(size.width > 0)
                    assertEquals(size.width / .75f, size.height.toFloat(), 1f)
                }
                assertPoster("anime_poster_1")
                click("anime_item_1")
                waitTag("anime_episodes")
                assertPoster("anime_detail_poster")
                click("anime_episodes")
                onNodeWithText("前篇", substring = true).assertIsDisplayed()
                click("anime_detail_close")
                for ((query, parameter) in listOf("节目" to "q", "tag:自然" to "tag")) {
                    onNodeWithTag("anime_search_input").performTextReplacement(query)
                    click("anime_search_button")
                    waitTag("anime_item_8")
                    assertEquals(query.substringAfter(':'), requests.last().parameters[parameter])
                    click("anime_search_clear")
                    waitTag("anime_item_1")
                }
                click("anime_sources_open")
                onNodeWithTag("anime_direct_url_input").performTextReplacement("https://93.184.216.34/local.mp4")
                val rule = """{"name":"Fixture","baseURL":"https://93.184.216.34","useWebview":false,
                    "searchURL":"https://93.184.216.34/s?q=@keyword","searchList":"//div","searchName":"//a/text()",
                    "searchResult":"//a/@href","chapterRoads":"//ul","chapterResult":"//li/a/@href"}"""
                onNodeWithTag("anime_rule_json_input").performScrollTo().performTextReplacement(rule)
                onNodeWithTag("anime_rule_import_button").performScrollTo().performClick()
                waitTag("anime_rule_play_Fixture")
                for (entry in listOf("anime_play_direct_button", "anime_rule_play_Fixture")) {
                    onNodeWithTag(entry).performScrollTo().performClick()
                    waitTag("anime_video_player_screen")
                    awaitUI("local playback") { f.video.state.value.state == DesktopPlaybackState.PLAYING }
                    shortcut(Key.Escape)
                    awaitUI("exit playback") { f.video.state.value.state == DesktopPlaybackState.IDLE }
                }
            }
        }
    }
}
