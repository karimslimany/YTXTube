package com.tensei.ytxtube

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch










@Composable
fun CollapsingHeaderLayout(
    resetKey: Any? = null,
    header: @Composable () -> Unit,
    content: @Composable (top: Dp) -> Unit,
) {
    val density = LocalDensity.current
    val c = MaterialTheme.colorScheme
    val reduced = rememberReducedMotion()
    val scope = rememberCoroutineScope()
    var headerPx by remember { mutableIntStateOf(0) }

    // Synchronous offset state: onPostScroll runs on the main thread
    // during scroll dispatch, so writing the state directly (the way
    // TopAppBar scroll behaviors do) applies each delta in the same
    // frame. The old Animatable needed a launched coroutine per delta,
    // whose queued snapTo calls applied stale targets a frame late —
    // and could land after, and cancel, the fling settle animation.
    var offsetPx by remember { mutableFloatStateOf(0f) }
    val settleSpec = spring<Float>(dampingRatio = 0.9f, stiffness = 420f)
    val settleJob = remember { arrayOfNulls<Job>(1) }
    val reducedState = rememberUpdatedState(reduced)

    fun settleTo(target: Float): Job? {
        settleJob[0]?.cancel()
        settleJob[0] = null
        if (reducedState.value) {
            offsetPx = target
            return null
        }
        val job = scope.launch {
            animate(offsetPx, target, animationSpec = settleSpec) { value, _ -> offsetPx = value }
        }
        settleJob[0] = job
        return job
    }

    LaunchedEffect(resetKey) { settleTo(0f) }

    val connection = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                val h = headerPx.toFloat()
                if (h <= 0f || consumed.y == 0f) return Offset.Zero

                // A fresh scroll delta wins over any settle animation.
                settleJob[0]?.cancel()
                settleJob[0] = null
                offsetPx = (offsetPx + consumed.y).coerceIn(-h, 0f)
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                val h = headerPx.toFloat()
                val v = offsetPx
                if (h > 0f && v < 0f && v > -h) {
                    val target = if (v < -h / 2f) -h else 0f
                    // Keep the old suspend-until-settled contract, but
                    // stay cancellable by the next scroll delta above.
                    val job = settleTo(target)
                    try {
                        job?.join()
                    } catch (e: CancellationException) {
                        job?.cancel()
                        throw e
                    }
                }
                return Velocity.Zero
            }
        }
    }

    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Box(Modifier.fillMaxSize().nestedScroll(connection)) {
        // No layerBackdrop here: none of this layout's headers consume
        // LocalGlassBackdrop (the only consumer, AccountAction, lives in
        // the Music header which has its own backdrop), and the header is
        // opaque — recording the full scrolling content every frame was
        // pure overhead.
        Box(Modifier.fillMaxSize()) {
            content(with(density) { headerPx.toDp() })
        }

        val page = c.surface
        val vignette = remember(page) { vignetteBrush(page, opaqueAtTop = true) }
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height((statusTop + 72.dp) / 2)
                .graphicsLayer { alpha = if (headerPx > 0) (-offsetPx / headerPx).coerceIn(0f, 1f) else 0f }
                .drawBehind { drawRect(vignette) },
        )
        Box(
            Modifier
                .fillMaxWidth()
                .onSizeChanged { headerPx = it.height }
                .graphicsLayer {
                    translationY = offsetPx

                    alpha = if (headerPx > 0) 1f - 0.5f * (-offsetPx / headerPx).coerceIn(0f, 1f) else 1f
                }
                .background(c.surface),
        ) {
            header()
        }
    }
}


const val VignetteAlpha = 0.76f





fun vignetteBrush(color: Color, opaqueAtTop: Boolean): Brush {
    val stops = 12
    return Brush.verticalGradient(
        *Array(stops + 1) { i ->
            val t = i / stops.toFloat()
            val strength = if (opaqueAtTop) 1f - t else t
            t to color.copy(alpha = VignetteAlpha * strength * strength * (3f - 2f * strength))
        },
    )
}


fun PaddingValues.withTop(
    top: Dp,
    layoutDirection: androidx.compose.ui.unit.LayoutDirection = androidx.compose.ui.unit.LayoutDirection.Ltr,
) = PaddingValues(
    start = calculateStartPadding(layoutDirection),
    top = top,
    end = calculateEndPadding(layoutDirection),
    bottom = calculateBottomPadding(),
)
