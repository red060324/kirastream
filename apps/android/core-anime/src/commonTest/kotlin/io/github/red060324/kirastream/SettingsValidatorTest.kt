package io.github.red060324.kirastream

import io.github.red060324.kirastream.data.local.SettingsValidator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettingsValidatorTest {

    @Test
    fun generateProfileId_createsUniqueKsPrefixedIds() {
        val id1 = SettingsValidator.generateProfileId()
        val id2 = SettingsValidator.generateProfileId()

        assertTrue(id1.startsWith("ks_"))
        assertEquals(11, id1.length)
        assertNotEquals(id1, id2)
        assertNotNull(SettingsValidator.normalizeProfileId(id1))
    }

    @Test
    fun normalizeBaseUrl_appendsTrailingSlashAndAcceptsHttpOrHttps() {
        assertEquals(
            "https://api.kirastream.dev/",
            SettingsValidator.normalizeBaseUrl("  https://api.kirastream.dev  "),
        )
        assertEquals(
            "http://192.168.1.10:8080/",
            SettingsValidator.normalizeBaseUrl("http://192.168.1.10:8080/"),
        )
    }

    @Test
    fun normalizeBaseUrl_rejectsInvalidSchemesAndMalformedHosts() {
        assertNull(SettingsValidator.normalizeBaseUrl(""))
        assertNull(SettingsValidator.normalizeBaseUrl("ftp://example.com"))
        assertNull(SettingsValidator.normalizeBaseUrl("api.kirastream.dev"))
        assertNull(SettingsValidator.normalizeBaseUrl("https://"))
        assertNull(SettingsValidator.normalizeBaseUrl("https://bad host.com"))
    }

    @Test
    fun normalizeProfileId_validatesAllowedCharsetAndLength() {
        assertEquals("ks_ab12cd34", SettingsValidator.normalizeProfileId("  ks_ab12cd34 "))
        assertEquals("my-sync_01", SettingsValidator.normalizeProfileId("my-sync_01"))
        assertNull(SettingsValidator.normalizeProfileId("ab"))
        assertNull(SettingsValidator.normalizeProfileId("invalid space"))
        assertNull(SettingsValidator.normalizeProfileId("bad/slash"))
    }
}
