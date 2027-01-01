package com.tensei.ytxtube

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import kotlin.math.abs

/**
 * Fullscreen viewer for community-post photos: swipe between the post's
 * images, pinch / double-tap to zoom, pan while zoomed, swipe down (or
 * X / back) to close. Images load at their largest useful size; the
 * list thumbnail stays untouched.
 */
@Composable
fun PostImageViewer(images: List<String>, initialIndex: Int, onDismiss: () -> Unit) {
    if (images.isEmpty()) return
    val pager = rememberPagerState(
        initialPage = initialIndex.coerceIn(0, images.lastIndex),
        pageCount = { images.size },
    )
    // Pager swipes only while the current photo is unzoomed; zoomed
    // pans belong to the photo.
    var currentZoomed by remember { mutableStateOf(false) }
    LaunchedEffect(pager.currentPage) { currentZoomed = false }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            HorizontalPager(
                state = pager,
                userScrollEnabled = !currentZoomed,
                beyondViewportPageCount = 1,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                ZoomablePostImage(
                    url = images[page],
                    isCurrent = page == pager.currentPage,
                    onZoomedChange = { if (page == pager.currentPage) currentZoomed = it },
                    onSwipeDownClose = onDismiss,
                )
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = "Close",
                    tint = Color.White,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable { onDismiss() }
                        .padding(8.dp),
                )
                Spacer(Modifier.weight(1f))
                if (images.size > 1) {
                    Text(
                        "${pager.currentPage + 1} / ${images.size}",
                        color = Color.White,
                        fontSize = 14.sp,
                    )
                    Spacer(Modifier.width(12.dp))
                }
            }

            if (images.size > 1) {
                Row(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 28.dp),
                ) {
                    images.indices.forEach { i ->
                        Box(
                            Modifier
                                .padding(horizontal = 3.dp)
                                .size(if (i == pager.currentPage) 8.dp else 6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (i == pager.currentPage) Color.White
                                    else Color.White.copy(alpha = 0.4f),
                                ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomablePostImage(
    url: String,
    isCurrent: Boolean,
    onZoomedChange: (Boolean) -> Unit,
    onSwipeDownClose: () -> Unit,
) {
    var scale by remember(url) { mutableFloatStateOf(1f) }
    var offset by remember(url) { mutableStateOf(Offset.Zero) }
    var dismissDrag by remember(url) { mutableFloatStateOf(0f) }

    // Leaving the page resets zoom so returning shows the whole photo.
    LaunchedEffect(isCurrent) {
        if (!isCurrent) {
            scale = 1f
            offset = Offset.Zero
            dismissDrag = 0f
        }
    }
    LaunchedEffect(scale > 1.01f) { onZoomedChange(scale > 1.01f) }

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(url) {
                detectTapGestures(
                    onDoubleTap = { tap ->
                        if (scale > 1.01f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                            // Keep the tapped point roughly under the finger.
                            val center = Offset(size.width / 2f, size.height / 2f)
                            offset = (center - tap) * (scale - 1f)
                        }
                    },
                )
            }
            .pointerInput(url) {
                // Custom transform handling: detectTransformGestures
                // consumes every move, so an unzoomed one-finger swipe
                // never reached the pager. Here moves are consumed only
                // for pinch (>= 2 pointers), pans while zoomed, and a
                // vertical swipe-down-to-close; an unzoomed horizontal
                // drag is left unconsumed for the pager.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    // 0 = undecided, 1 = pager owns it, 2 = dismiss drag,
                    // 3 = pinch / zoomed pan.
                    var mode = 0
                    var total = Offset.Zero
                    var prevCentroid = down.position
                    var prevSpan = 0f
                    var prevCount = 1
                    var closed = false
                    fun dismissBy(dy: Float) {
                        dismissDrag = (dismissDrag + dy).coerceAtLeast(0f)
                        if (dismissDrag > 220f && !closed) {
                            closed = true
                            onSwipeDownClose()
                        }
                    }
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        val centroid = pressed.fold(Offset.Zero) { acc, c -> acc + c.position } /
                            pressed.size.toFloat()
                        val span = if (pressed.size >= 2) {
                            pressed.fold(0f) { acc, c -> acc + (c.position - centroid).getDistance() } /
                                pressed.size * 2f
                        } else 0f
                        if (pressed.size != prevCount) {
                            // Finger added/removed: re-baseline so the
                            // centroid/span jump does not move the photo.
                            if (pressed.size >= 2) {
                                mode = 3
                                total = Offset.Zero
                                pressed.forEach { it.consume() }
                            }
                            prevCentroid = centroid
                            prevSpan = span
                            prevCount = pressed.size
                            continue
                        }
                        val pan = centroid - prevCentroid
                        when {
                            pressed.size >= 2 || scale > 1.01f -> {
                                mode = 3
                                total = Offset.Zero
                                pressed.forEach { it.consume() }
                                dismissDrag = 0f
                                val zoom = if (pressed.size >= 2 && prevSpan > 0f) span / prevSpan else 1f
                                scale = (scale * zoom).coerceIn(1f, 5f)
                                offset = if (scale <= 1.01f) {
                                    Offset.Zero
                                } else {
                                    // Clamp pan so the photo cannot be flung away.
                                    val maxX = size.width * (scale - 1f) / 2f
                                    val maxY = size.height * (scale - 1f) / 2f
                                    Offset(
                                        (offset.x + pan.x).coerceIn(-maxX, maxX),
                                        (offset.y + pan.y).coerceIn(-maxY, maxY),
                                    )
                                }
                            }
                            mode == 1 -> Unit // Pager owns this drag; never consume.
                            mode == 2 -> {
                                pressed.forEach { it.consume() }
                                dismissBy(pan.y)
                            }
                            else -> {
                                total += pan
                                if (total.getDistance() > viewConfiguration.touchSlop) {
                                    if (abs(total.x) >= abs(total.y)) {
                                        mode = 1
                                    } else {
                                        mode = 2
                                        pressed.forEach { it.consume() }
                                        dismissBy(total.y)
                                    }
                                }
                            }
                        }
                        prevCentroid = centroid
                        prevSpan = span
                    }
                    // Released below the close threshold: snap back.
                    if (!closed) dismissDrag = 0f
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = remember(url) { fullSizePostImageUrl(url) },
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y + dismissDrag
                    alpha = 1f - (dismissDrag / 600f).coerceIn(0f, 0.6f)
                },
        )
    }
}
