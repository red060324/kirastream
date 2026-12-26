package io.github.red060324.kirastream.diagnostics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavController
import io.github.red060324.kirastream.core.metrics.OperationResult

/** The last app-side draw call is observable on every supported API; it is not display scanout. */
internal fun Modifier.afterContentDraw(
    measurement: Measurement?,
    result: OperationResult? = OperationResult.SUCCESS,
): Modifier {
    if (measurement == null || result == null) return this
    return drawWithContent {
        drawContent()
        if (size.width > 0 && size.height > 0) measurement.finish(result)
    }
}

internal fun contentResult(loading: Boolean, hasRows: Boolean, failed: Boolean): OperationResult? = when {
    loading -> null
    failed -> OperationResult.FAILURE
    hasRows -> OperationResult.SUCCESS
    else -> OperationResult.EMPTY
}

/** Outgoing destinations can keep drawing during a navigation transition. */
@Composable
internal fun InterruptOnExit(key: Any, leave: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, key) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) leave()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            leave()
        }
    }
}

/** Synchronous navigation binds the pending click to the exact back stack entry, not its route. */
internal class PageTimings(private val timings: FeatureTimings?, firstOpen: Measurement?) {
    private var pending = firstOpen
    private class Target(val entry: Any, val measurement: Measurement)
    private var current by mutableStateOf<Target?>(null)

    fun forEntry(entry: Any, feature: Feature): Measurement? =
        current?.takeIf { it.entry === entry && it.measurement.feature == feature }?.measurement

    fun navigate(feature: Feature, navigate: () -> Unit) {
        pending?.interrupt()
        pending = timings?.begin(feature)
        try {
            navigate()
        } finally {
            // Navigation may be refused after state saving, or throw without changing the entry.
            pending?.interrupt()
            pending = null
        }
    }

    fun changed(entry: Any?) {
        if (entry != null && current?.entry === entry && pending == null) return
        current?.measurement?.interrupt()
        current = if (entry == null) null else pending?.let { Target(entry, it) }
        if (entry == null) pending?.interrupt()
        pending = null
    }
}

@Composable
internal fun rememberPageTimings(
    navController: NavController,
    timings: FeatureTimings?,
    firstOpen: Measurement?,
): PageTimings {
    val pages = remember(navController) { PageTimings(timings, firstOpen) }
    DisposableEffect(navController) {
        val listener = NavController.OnDestinationChangedListener { controller, _, _ ->
            pages.changed(controller.currentBackStackEntry)
        }
        navController.addOnDestinationChangedListener(listener)
        onDispose {
            navController.removeOnDestinationChangedListener(listener)
            pages.changed(null)
        }
    }
    return pages
}
