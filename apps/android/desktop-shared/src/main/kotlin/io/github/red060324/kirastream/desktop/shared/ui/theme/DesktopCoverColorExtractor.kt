package io.github.red060324.kirastream.desktop.shared.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.compositeOver
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.decode.DataSource
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Precision
import coil3.size.Scale
import com.materialkolor.ktx.themeColorOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import kotlin.math.roundToInt

internal class DesktopCoverColorExtractor(
    private val loader: ImageLoader,
    private val quantize: (ImageBitmap) -> Color? = { it.themeColorOrNull() },
) {
    private val cache = object : LinkedHashMap<String, Color>(32, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Color>?) = size > 32
    }

    suspend fun extract(url: String): Color? = withContext(Dispatchers.Default) {
        if (url.isBlank()) return@withContext null
        synchronized(cache) { cache[url] }?.let { return@withContext it }
        try {
            val request = ImageRequest.Builder(PlatformContext.INSTANCE)
                .data(url).size(128, 128).scale(Scale.FIT).precision(Precision.EXACT)
                .memoryCachePolicy(CachePolicy.DISABLED)
                .diskCachePolicy(CachePolicy.ENABLED)
                .build()
            val result = loader.execute(request) as? SuccessResult ?: return@withContext null
            val bitmap = (result.image as? BitmapImage)?.bitmap ?: return@withContext null
            try {
                ensureActive()
                val color = sample(bitmap)
                ensureActive()
                if (color != null) synchronized(cache) { cache[url] = color }
                color
            } finally {
                // Never dispose a shared Skia bitmap. This loader has no other owners for fresh disk/network decodes.
                if (result.dataSource == DataSource.NETWORK || result.dataSource == DataSource.DISK) bitmap.close()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    internal fun sample(bitmap: Bitmap): Color? {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return null
        if (maxOf(width, height) <= 128) return quantize(bitmap.asComposeImageBitmap())
        // Some custom decoders return the original image despite an exact size request.
        val scale = 128f / maxOf(width, height)
        return Bitmap().use { small ->
            small.allocN32Pixels((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
            Canvas(small).use {
                it.scale(scale, scale)
                org.jetbrains.skia.Image.makeFromBitmap(bitmap).use { image -> it.drawImage(image, 0f, 0f) }
            }
            quantize(small.asComposeImageBitmap())
        }
    }
}

/** Even a white seed stays dark enough for the white and secondary lyric lines. */
internal fun lyricBackdrop(seed: Color): Color = Color.Black.copy(alpha = .72f).compositeOver(seed.copy(alpha = 1f))
