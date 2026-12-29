package io.github.red060324.kirastream.desktop.macos

import io.github.red060324.kirastream.data.local.SettingsValidator
import io.github.red060324.kirastream.desktop.shared.port.DesktopPlatformPorts
import java.io.InputStream
import java.net.URI
import java.util.Properties

internal object DesktopBuildConfig {
    fun apiBaseUrl(
        resource: InputStream? = javaClass.getResourceAsStream("/kira-desktop-build.properties"),
    ): String = runCatching {
        val raw = resource?.use { input -> Properties().apply { load(input) }.getProperty("apiBaseUrl") }
            ?: return@runCatching null
        require(raw.none(Char::isISOControl))
        val uri = URI(raw)
        require(!uri.host.isNullOrBlank() && (uri.port == -1 || uri.port in 1..65535))
        require(uri.userInfo == null && uri.query == null && uri.fragment == null)
        SettingsValidator.normalizeBaseUrl(raw)
    }.getOrNull() ?: DesktopPlatformPorts.DEFAULT_DESKTOP_API_BASE_URL
}
