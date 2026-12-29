package io.github.red060324.kirastream.desktop.shared.ui.theme

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import io.github.red060324.kirastream.desktop.shared.ui.LocalNavigation

internal val colors: ColorScheme @Composable get() = MaterialTheme.colorScheme
internal fun Modifier.hand() = pointerHoverIcon(PointerIcon.Hand)
internal fun Modifier.action(onClick: () -> Unit) = hand().clickable(role = Role.Button, onClick = onClick)

@Composable
internal fun KiraIconButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = Color.Unspecified,
    size: Dp = 21.dp,
    onClick: () -> Unit,
) {
    IconButton(onClick, modifier = if (enabled) modifier.hand() else modifier, enabled = enabled) {
        Icon(icon, label, Modifier.size(size), tint = if (enabled && tint != Color.Unspecified) tint else LocalContentColor.current)
    }
}

@Composable
internal fun KiraAction(
    text: String,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Button(
        onClick, if (enabled) modifier.hand() else modifier, enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        colors = if (primary) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors(
            containerColor = colors.primaryContainer.copy(alpha = .60f), contentColor = colors.onPrimaryContainer,
        ),
        contentPadding = PaddingValues(horizontal = 15.dp, vertical = 10.dp),
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(18.dp))
            Spacer(Modifier.width(7.dp))
        }
        Text(text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun Choice(
    text: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.hand().semantics { selected = active }.heightIn(min = 40.dp),
        shape = RoundedCornerShape(12.dp),
        color = if (active) colors.primaryContainer else Color.Transparent,
        contentColor = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant,
    ) {
        Row(Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, null, Modifier.size(17.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text(text, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, fontSize = 14.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun PageHeader(
    title: String,
    back: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val nav = LocalNavigation.current
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (back) KiraIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "返回", Modifier.testTag("page_back")) { nav.back() }
        Text(title, Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = 34.sp,
            color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        actions()
    }
}

@Composable
internal fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 26.sp,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun Muted(text: String, modifier: Modifier = Modifier, lines: Int = 2) {
    Text(text, modifier, color = colors.onSurfaceVariant, fontSize = 13.sp, lineHeight = 19.sp,
        maxLines = lines, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().background(colors.surfaceContainerLow, RoundedCornerShape(18.dp)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

@Composable
internal fun Notice(text: String, modifier: Modifier = Modifier, error: Boolean = false, retry: (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().background(
        if (error) colors.errorContainer else colors.surfaceContainer, RoundedCornerShape(12.dp),
    ).padding(horizontal = 14.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val color = if (error) colors.onErrorContainer else colors.onSurface
        Icon(if (error) Icons.Rounded.ErrorOutline else Icons.Rounded.Info, null, Modifier.size(19.dp), color)
        Text(text, Modifier.weight(1f), color, fontSize = 14.sp, lineHeight = 21.sp)
        if (retry != null) TextButton(onClick = retry, modifier = Modifier.hand()) { Text("重试") }
    }
}

@Composable
internal fun EmptyState(message: String, modifier: Modifier = Modifier, icon: ImageVector = Icons.Rounded.LibraryMusic) {
    Column(modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, Modifier.size(38.dp), tint = colors.primary)
        Text(message, color = colors.onSurfaceVariant, fontSize = 15.sp)
    }
}

@Composable
internal fun PulsePlaceholder(modifier: Modifier = Modifier) {
    val pulse = rememberInfiniteTransition(label = "placeholder")
    val opacity by pulse.animateFloat(.32f, .78f, infiniteRepeatable(tween(850), RepeatMode.Reverse), label = "pulse")
    Box(modifier.background(colors.outlineVariant.copy(alpha = opacity), RoundedCornerShape(10.dp)))
}

@Composable
internal fun LoadingRows(modifier: Modifier = Modifier, count: Int = 3) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        repeat(count) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PulsePlaceholder(Modifier.size(54.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PulsePlaceholder(Modifier.fillMaxWidth(.52f).height(15.dp))
                    PulsePlaceholder(Modifier.fillMaxWidth(.32f).height(12.dp))
                }
            }
        }
    }
}

/** Each caller supplies its own domain loader. The outer box reserves the final aspect ratio. */
@Composable
internal fun DesktopCover(
    url: String?,
    loader: ImageLoader,
    label: String,
    modifier: Modifier,
    radius: Dp = 12.dp,
    fallback: ImageVector = Icons.Rounded.MusicNote,
) {
    var loading by remember(url) { mutableStateOf(!url.isNullOrBlank()) }
    var failed by remember(url) { mutableStateOf(url.isNullOrBlank()) }
    Box(modifier.clip(RoundedCornerShape(radius)).background(colors.surfaceContainerHigh),
        contentAlignment = Alignment.Center) {
        if (!url.isNullOrBlank()) {
            AsyncImage(
                model = url, imageLoader = loader, contentDescription = label,
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                onState = {
                    loading = it is AsyncImagePainter.State.Empty || it is AsyncImagePainter.State.Loading
                    failed = it is AsyncImagePainter.State.Error
                },
            )
        }
        if (loading) PulsePlaceholder(Modifier.matchParentSize())
        if (failed) Icon(fallback, label, Modifier.fillMaxSize(.42f), tint = colors.onSurfaceVariant)
    }
}

internal fun formatPlaybackTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0L) / 1000L
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
