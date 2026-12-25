package io.github.red060324.kirastream.ui.music

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.palette.graphics.Palette
import coil3.ImageLoader
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Size
import coil3.toBitmap
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.ui.designsystem.LocalDomainImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Dedicated cover artwork composable for all music surfaces.
 * Always binds explicitly to `app.musicImageLoader` (never SingletonImageLoader / animeImageLoader)
 * and passes raw URLs directly without Bangumi `CoverFallbackInterceptor.previewUrl`.
 */
@Composable
fun MusicCoverImage(
    url: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(10.dp),
    iconSize: Dp = 22.dp,
    imageLoaderOverride: ImageLoader? = null,
    showPlaceholder: Boolean = true,
) {
    val context = LocalContext.current
    val app = context.applicationContext as? KiraStreamApp
    val loader = imageLoaderOverride ?: app?.musicImageLoader ?: LocalDomainImageLoader.current
    val cleanUrl = url.trim()

    Box(
        modifier = modifier
            .clip(shape)
            .then(
                if (showPlaceholder) {
                    Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (showPlaceholder) {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.size(iconSize),
            )
        }
        if (cleanUrl.isNotEmpty() && loader != null) {
            val request = remember(cleanUrl, context) {
                ImageRequest.Builder(context)
                    .data(cleanUrl)
                    .build()
            }
            val painter = rememberAsyncImagePainter(
                model = request,
                imageLoader = loader,
            )
            Image(
                painter = painter,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

object MusicCoverPalette {
    val DEFAULT_SEED_COLOR: Color = Color(0xFF4F5D95)
    const val PALETTE_BITMAP_SIZE_PX: Int = 128

    fun buildPaletteImageRequest(context: Context, coverUrl: String): ImageRequest =
        ImageRequest.Builder(context)
            .data(coverUrl.trim())
            .allowHardware(false)
            .size(Size(PALETTE_BITMAP_SIZE_PX, PALETTE_BITMAP_SIZE_PX))
            .build()

    suspend fun extractSeedColor(
        context: Context,
        imageLoader: ImageLoader?,
        coverUrl: String,
    ): Color {
        val clean = coverUrl.trim()
        if (clean.isEmpty() || imageLoader == null) return DEFAULT_SEED_COLOR
        return withContext(Dispatchers.Default) {
            val result = runCatching {
                imageLoader.execute(buildPaletteImageRequest(context, clean))
            }.getOrNull()
            val bitmap: Bitmap? = (result as? SuccessResult)?.image?.let { img ->
                runCatching { img.toBitmap() }.getOrNull()
            }
            if (bitmap == null) {
                DEFAULT_SEED_COLOR
            } else {
                val palette = runCatching { Palette.from(bitmap).generate() }.getOrNull()
                val argb = palette?.getVibrantColor(0)?.takeIf { it != 0 }
                    ?: palette?.getMutedColor(0)?.takeIf { it != 0 }
                    ?: palette?.getDominantColor(0)?.takeIf { it != 0 }
                if (argb != null) Color(argb) else DEFAULT_SEED_COLOR
            }
        }
    }
}
