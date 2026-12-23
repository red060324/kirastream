@file:OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)
package io.github.red060324.kirastream.ui.designsystem

import androidx.compose.animation.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import java.util.UUID
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.geometry.Offset
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Size
import io.github.red060324.kirastream.data.remote.CoverFallbackInterceptor
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

data class PosterSeed(val id: Long, val title: String, val url: String, val rating: Double, val key: String) : java.io.Serializable

// A card belongs to its own saveable entry and lazy item. Two tabs may
// display the same anime without ever sharing the same transition key.
internal fun posterKey(id: Long, card: String, scope: String = "") =
    if (scope.isBlank()) "poster:$id:$card" else "poster:$scope:$id:$card"

@Composable
internal fun rememberPosterKey(id: Long, scope: String = ""): String {
    val effectiveScope = scope.ifBlank { LocalPosterScope.current }
    val card = rememberSaveable(effectiveScope, id) { UUID.randomUUID().toString() }
    return posterKey(id, card, effectiveScope)
}

class PosterSession {
    var last: PosterSeed? = null

    fun take(id: Long): PosterSeed? {
        val pending = last
        last = null
        return pending?.takeIf { it.id == id }
    }
}

val LocalPosters = staticCompositionLocalOf { PosterSession() }
val LocalMotion = staticCompositionLocalOf<Pair<SharedTransitionScope, AnimatedVisibilityScope>?> { null }
val LocalDomainImageLoader = staticCompositionLocalOf<ImageLoader?> { null }
val LocalPosterScope = staticCompositionLocalOf { "" }

@Composable
fun previewUrl(raw: String) = CoverFallbackInterceptor.preview(raw, LocalConfiguration.current.screenWidthDp >= 600)

@Composable
fun Poster(raw: String, label: String?, key: String, modifier: Modifier) {
    val motion = LocalMotion.current
    val shape = RoundedCornerShape(12.dp)
    val animated = if (motion == null || key.isBlank() || raw.isBlank()) modifier else with(motion.first) {
        modifier.sharedElement(
            rememberSharedContentState(key),
            motion.second,
            clipInOverlayDuringTransition = OverlayClip(shape),
        )
    }
    val context = LocalContext.current
    val loader = LocalDomainImageLoader.current ?: context.imageLoader
    val url = previewUrl(raw)
    val request = remember(url, context) { ImageRequest.Builder(context).data(url).crossfade(false).build() }
    AsyncImage(request, label, loader, animated.clip(shape), contentScale = ContentScale.Crop)
}

@Composable
fun PosterZoom(url: String, dismiss: () -> Unit) {
    Dialog(dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var scale by remember { mutableFloatStateOf(1f) }
        var shift by remember { mutableStateOf(Offset.Zero) }
        Box(Modifier.fillMaxSize().background(Color.Black)
            .pointerInput(Unit) { detectTapGestures(onTap = { dismiss() }) }
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 5f)
                    val dx = size.width * (scale - 1) / 2
                    val dy = size.height * (scale - 1) / 2
                    shift = Offset((shift.x + pan.x).coerceIn(-dx, dx), (shift.y + pan.y).coerceIn(-dy, dy))
                }
            }) {
            val loader = LocalDomainImageLoader.current ?: LocalContext.current.imageLoader
            Box(Modifier.fillMaxSize().graphicsLayer(scaleX = scale, scaleY = scale, translationX = shift.x, translationY = shift.y)) {
                AsyncImage(previewUrl(url), null, loader, Modifier.fillMaxSize())
                AsyncImage(url, "原图", loader, Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
fun PreloadPosters(grid: LazyGridState, urls: List<String>) {
    val context = LocalContext.current
    val loader = LocalDomainImageLoader.current ?: context.imageLoader
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    LaunchedEffect(grid, urls, wide, loader) {
        snapshotFlow {
            val layout = grid.layoutInfo
            val last = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
            if (grid.isScrollInProgress || last < 0) emptyList()
            else urls.drop((last + 1 - (layout.totalItemsCount - urls.size).coerceAtLeast(0)).coerceAtLeast(0)).take(6)
        }.collectLatest { upcoming ->
            delay(350)
            for (raw in upcoming.distinct().filter { it.isNotBlank() }) {
                val url = CoverFallbackInterceptor.preview(raw, wide)
                loader.execute(ImageRequest.Builder(context).data(url).size(1, 1)
                    .memoryCachePolicy(coil3.request.CachePolicy.DISABLED).build())
            }
        }
    }
}
