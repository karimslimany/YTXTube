package com.tensei.ytxtube

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The content shown under the Home top bar. */
enum class HomeSection(private val key: String, private val fallback: String) {
    Home("tab_home", "Home"),
    Subs("section_subs", "Subs"),
    Music("tab_music", "Music"),
    Live("filter_live", "Live"),
    Podcasts("section_podcasts", "Podcasts");

    val label: String get() = I18n.t(key, fallback)
}

data class MoreAction(val label: String, val onClick: () -> Unit)

/** Brand row (logo, app name, alerts, search) plus the section chips. */
@Composable
fun HomeTopBar(
    selected: HomeSection,
    onSelect: (HomeSection) -> Unit,
    onBrand: () -> Unit,
    onNotifications: () -> Unit,
    onSearch: () -> Unit,
    onAdd: () -> Unit,
    more: List<MoreAction>,
) {
    val ink = MaterialTheme.colorScheme.onSurface
    Column(Modifier.fillMaxWidth()) {
        ScreenHeader(title = "Tubo", brandMark = true, onBrandClick = onBrand) {
            IconButton(onClick = onNotifications) {
                Icon(Icons.Rounded.Notifications, I18n.t("notifications", "Notifications"), tint = ink, modifier = Modifier.size(26.dp))
            }
            IconButton(onClick = onSearch) {
                Icon(Icons.Rounded.Search, I18n.t("search", "Search"), tint = ink, modifier = Modifier.size(28.dp))
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            IconButton(onClick = onAdd) {
                Icon(Icons.Rounded.Add, I18n.t("open_link", "Open a link"), tint = ink, modifier = Modifier.size(28.dp))
            }
            HomeSection.entries.forEach { section ->
                SectionChip(section.label, section == selected) { onSelect(section) }
            }
            Box {
                var open by remember { mutableStateOf(false) }
                SectionChip(I18n.t("more", "More"), selected = false) { open = true }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    more.forEach { action ->
                        DropdownMenuItem(
                            text = { Text(action.label) },
                            onClick = {
                                open = false
                                action.onClick()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(50)
    val glow = Color(0xFFE0243F)
    Box(
        Modifier
            .clip(shape)
            .then(
                if (selected) {
                    Modifier
                        .background(c.surfaceContainerHigh)
                        .background(Brush.linearGradient(0f to glow.copy(alpha = 0.34f), 0.65f to Color.Transparent))
                        .border(1.dp, glow.copy(alpha = 0.28f), shape)
                        .selectable(selected = true, role = Role.Tab, onClick = onClick)
                } else {
                    Modifier.clickable(role = Role.Tab, onClick = onClick)
                },
            )
            .heightIn(min = 44.dp)
            .widthIn(min = 48.dp)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = c.onSurface, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}
