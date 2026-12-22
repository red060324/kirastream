package io.github.red060324.kirastream

import io.github.red060324.kirastream.core.createPlatformHttpClient
import io.github.red060324.kirastream.data.local.CatalogTtlCache
import io.ktor.client.HttpClient
import kotlinx.coroutines.isActive
import okio.FileSystem
import okio.Path.Companion.toPath
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class AppContainerTest {
    @Test
    fun appContainer_closeIsIdempotentAndClosesInitializedClient() {
        val dir = Files.createTempDirectory("kira_container_test").toFile()
        try {
            var createdClient: HttpClient? = null
            val container = AppContainer(
                apiBaseUrl = "https://api.example.com/",
                ttlCache = CatalogTtlCache(dir.absolutePath.toPath(), FileSystem.SYSTEM),
                deviceName = "UnitTestDevice",
                httpClientFactory = {
                    createPlatformHttpClient().also { createdClient = it }
                },
            )

            // Trigger lazy initialization of sharedHttpClient via repository
            container.catalogRepository
            val client = createdClient!!
            assertTrue(client.isActive)

            container.close()
            assertFalse(client.isActive)

            // Repeated close must be idempotent and never throw
            container.close()
        } finally {
            dir.deleteRecursively()
        }
    }
}
