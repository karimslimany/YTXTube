package com.tensei.ytxtube

import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt

@Composable
internal fun QueueMessage(player: PlayerState, modifier: Modifier) {
    val message = player.actionMessage ?: return
    LaunchedEffect(message) {
        kotlinx.coroutines.delay(2_000L)
        player.actionMessage = null
    }
    val c = MaterialTheme.colorScheme
    Box(modifier.clip(RoundedCornerShape(50)).background(c.inverseSurface).padding(horizontal = 18.dp, vertical = 11.dp)) {
        Text(message, color = c.inverseOnSurface, fontWeight = FontWeight.Bold, fontSize = 13.sp)
    }
}






/**
 * Floating rounded bottom bar in the official style the user asked for
 * (2027-01-02 screenshot): dark pill surface with margins, the selected
 * tab filled red behind icon + label, unselected tabs gray. Five tabs: Home, Shorts, Subscriptions, IPTV, You (account avatar
 * when signed in). The red pill slides between tabs on a spring.
 */
@Composable
internal fun NavPill(selected: Tab, onSelect: (Tab) -> Unit, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    val view = LocalView.current
    val reduced = rememberReducedMotion()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val red = Color(0xFFFF0033)
    val tabs = Tab.entries.filter { it != Tab.Shorts || ShortsSuggestionSettings.enabled }
    val selectedIndex = tabs.indexOf(selected).coerceAtLeast(0)
    // One sliding indicator instead of per-tab color crossfades: the red
    // pill springs between tabs (offset read in the layer/offset lambda,
    // so frames do not recompose the bar). Reduced motion/PowerSaver
    // snaps it. No infinite animation: the frame clock stops at rest.
    val indicator by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = if (reduced) snap() else spring(dampingRatio = 0.82f, stiffness = 380f),
        label = "tabIndicator",
    )

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, bottom = navBottom + 10.dp)
            .height(NavHeight)
            .border(1.dp, c.outlineVariant.copy(alpha = 0.35f), RoundedCornerShape(34.dp)),
        shape = RoundedCornerShape(34.dp),
        // Translucent glass tint without a per-frame blur pass.
        color = c.surfaceContainerHigh.copy(alpha = if (reduced) 1f else 0.94f),
        tonalElevation = 0.dp,
        shadowElevation = 12.dp,
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 6.dp)) {
            val gap = 4.dp
            val tabWidth = (maxWidth - gap * (tabs.size - 1)) / tabs.size
            Box(
                Modifier
                    .offset { IntOffset(((tabWidth + gap).toPx() * indicator).roundToInt(), 0) }
                    .width(tabWidth)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(28.dp))
                    .background(red)
            )
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tabs.forEach { t ->
                    val active = t == selected
                    val contentColor by animateColorAsState(
                        if (active) Color.White else c.onSurfaceVariant,
                        animationSpec = if (reduced) snap() else tween(200),
                        label = "tabContentColor",
                    )
                    val iconScale by animateFloatAsState(
                        if (active) 1.08f else 1.0f,
                        animationSpec = if (reduced) snap() else spring(dampingRatio = 0.6f, stiffness = 450f),
                        label = "iconScale",
                    )
                    val interaction = remember(t) { MutableInteractionSource() }
                    val pressed by interaction.collectIsPressedAsState()
                    val pressScale by animateFloatAsState(
                        if (pressed && !reduced) 0.92f else 1.0f,
                        animationSpec = spring(dampingRatio = 0.7f, stiffness = 900f),
                        label = "tabPressScale",
                    )

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(28.dp))
                            .selectable(
                                selected = active,
                                role = Role.Tab,
                                interactionSource = interaction,
                                indication = null,
                            ) {
                                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                onSelect(t)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            modifier = Modifier.graphicsLayer {
                                scaleX = pressScale
                                scaleY = pressScale
                            },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            if (t == Tab.You && Account.profile != null) {
                                Box(
                                    Modifier
                                        .semantics { contentDescription = t.label }
                                        .graphicsLayer {
                                            scaleX = iconScale
                                            scaleY = iconScale
                                        }
                                ) {
                                    ChannelAvatar(Account.profile!!.avatar, Account.profile!!.name, size = 26)
                                }
                            } else Icon(
                                if (active) t.selectedIcon else t.icon,
                                contentDescription = t.label,
                                tint = contentColor,
                                modifier = Modifier
                                    .size(25.dp)
                                    .graphicsLayer {
                                        scaleX = iconScale
                                        scaleY = iconScale
                                    },
                            )
                            Text(
                                t.label,
                                fontSize = 10.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = contentColor,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}
