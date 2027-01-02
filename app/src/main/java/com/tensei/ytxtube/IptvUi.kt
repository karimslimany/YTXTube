package com.tensei.ytxtube

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

/**
 * IPTV screens, mpvRx-style: a Playlists list (saved M3U playlists plus
 * Favourite Channels) and a channel list per playlist with group chips,
 * search and A-Z sort. Playback goes through the normal player as a
 * live stream; [onPlay] receives the filtered list for channel zapping.
 */
@Composable
fun IptvScreen(
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onPlay: (channels: List<VideoItem>, index: Int) -> Unit,
) {
    LaunchedEffect(Unit) { IptvStore.load() }
    var openId by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = openId != null) { openId = null }

    val openPlaylist = IptvStore.playlists.firstOrNull { it.id == openId }
    when {
        openId == IptvStore.FAVOURITES_ID -> IptvChannelList(
            title = "Favourite Channels",
            channels = IptvStore.favourites,
            loading = false,
            error = null,
            contentPadding = contentPadding,
            onBack = { openId = null },
            onRefresh = null,
            onRetry = null,
            onPlay = onPlay,
        )
        openPlaylist != null -> IptvPlaylistDetail(
            playlist = openPlaylist,
            contentPadding = contentPadding,
            onBack = { openId = null },
            onPlay = onPlay,
        )
        else -> IptvPlaylistList(
            contentPadding = contentPadding,
            onBack = onBack,
            onOpen = { openId = it },
        )
    }
}

@Composable
private fun IptvHeader(
    title: String,
    subtitle: String?,
    onBack: () -> Unit,
    actions: @Composable () -> Unit = {},
) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = c.onSurface)
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                fontSize = 24.sp,
                fontWeight = FontWeight.ExtraBold,
                color = c.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(subtitle, fontSize = 12.sp, color = c.onSurfaceVariant, maxLines = 1)
            }
        }
        actions()
    }
}

@Composable
private fun IptvSearchField(value: String, onValueChange: (String) -> Unit, hint: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = { Text(hint) },
        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

@Composable
private fun IptvPlaylistList(
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var sortAz by remember { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<IptvPlaylist?>(null) }
    var deleteTarget by remember { mutableStateOf<IptvPlaylist?>(null) }
    var refreshMessage by remember { mutableStateOf<String?>(null) }

    val playlists = remember(IptvStore.playlists, query, sortAz) {
        val q = query.trim().lowercase()
        val filtered = IptvStore.playlists.filter {
            q.isEmpty() || it.name.lowercase().contains(q) || iptvHost(it.url).contains(q)
        }
        if (sortAz) filtered.sortedBy { it.name.lowercase() } else filtered
    }

    Column(Modifier.fillMaxSize()) {
        IptvHeader("Playlists", "Live TV · M3U", onBack = onBack) {
            IconButton(onClick = { sortAz = !sortAz }) {
                Icon(
                    Icons.AutoMirrored.Rounded.Sort,
                    contentDescription = "Sort A-Z",
                    tint = if (sortAz) c.primary else c.onSurfaceVariant,
                )
            }
        }
        IptvSearchField(query, { query = it }, "Search playlists")
        if (refreshMessage != null) {
            Text(
                refreshMessage!!,
                fontSize = 13.sp,
                color = c.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 96.dp),
        ) {
            item(key = "favourites") {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .pressable(onClick = { onOpen(IptvStore.FAVOURITES_ID) })
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(56.dp).clip(RoundedCornerShape(16.dp))
                            .background(c.surfaceContainerHighest),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Star, contentDescription = null, tint = c.primary, modifier = Modifier.size(28.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Favourite Channels", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = c.onSurface)
                        Text(
                            "${IptvStore.favourites.size} channels",
                            fontSize = 12.sp,
                            color = c.onSurfaceVariant,
                        )
                    }
                }
            }
            items(playlists, key = { it.id }) { playlist ->
                var menuOpen by remember(playlist.id) { mutableStateOf(false) }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .pressable(onClick = { onOpen(playlist.id) })
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(56.dp).clip(RoundedCornerShape(16.dp))
                            .background(c.surfaceContainerHighest),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.LiveTv, contentDescription = null, tint = c.onSurface, modifier = Modifier.size(28.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            playlist.name,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = c.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.clip(RoundedCornerShape(8.dp)).background(c.primaryContainer)
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text("M3U", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = c.onPrimaryContainer)
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                iptvHost(playlist.url),
                                fontSize = 12.sp,
                                color = c.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = "Playlist options", tint = c.onSurfaceVariant)
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Rename") },
                                leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                                onClick = { menuOpen = false; renameTarget = playlist },
                            )
                            DropdownMenuItem(
                                text = { Text("Refresh") },
                                leadingIcon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    refreshMessage = "Refreshing ${playlist.name}…"
                                    scope.launch {
                                        refreshMessage = runCatching {
                                            val channels = IptvStore.loadChannels(playlist, force = true)
                                            "${playlist.name}: ${channels.size} channels"
                                        }.getOrElse { it.message ?: "Refresh failed." }
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Delete") },
                                leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null) },
                                onClick = { menuOpen = false; deleteTarget = playlist },
                            )
                        }
                    }
                }
            }
            if (playlists.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        icon = Icons.Rounded.LiveTv,
                        title = "No playlists",
                        body = "Add an M3U playlist URL to watch live TV channels.",
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().padding(end = 20.dp, bottom = contentPadding.calculateBottomPadding() + 16.dp)) {
            Row(
                Modifier
                    .align(Alignment.CenterEnd)
                    .clip(RoundedCornerShape(20.dp))
                    .background(c.primary)
                    .pressable(onClick = { showAdd = true })
                    .padding(horizontal = 22.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, tint = c.onPrimary, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text("Add Playlist", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = c.onPrimary)
            }
        }
    }

    if (showAdd) {
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text("Add Playlist") },
            text = {
                Column {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Name (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it; error = null },
                        label = { Text("M3U URL") },
                        placeholder = { Text("https://…/playlist.m3u") },
                        singleLine = true,
                        isError = error != null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (error != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(error!!, fontSize = 13.sp, color = c.error)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val result = IptvStore.addPlaylist(name, url)
                    if (result == null) showAdd = false else error = result
                }) { Text("Add") }
            },
            dismissButton = {
                TextButton(onClick = { showAdd = false }) { Text("Cancel") }
            },
        )
    }

    renameTarget?.let { target ->
        var name by remember(target.id) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename Playlist") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    IptvStore.renamePlaylist(target.id, name)
                    renameTarget = null
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancel") }
            },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete Playlist") },
            text = { Text("Delete \"${target.name}\"? Favourite channels stay saved.") },
            confirmButton = {
                TextButton(onClick = {
                    IptvStore.deletePlaylist(target.id)
                    deleteTarget = null
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun IptvPlaylistDetail(
    playlist: IptvPlaylist,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onPlay: (channels: List<VideoItem>, index: Int) -> Unit,
) {
    var channels by remember(playlist.id) { mutableStateOf<List<IptvChannel>?>(null) }
    var error by remember(playlist.id) { mutableStateOf<String?>(null) }
    var reloadKey by remember(playlist.id) { mutableStateOf(0) }
    var forceNext by remember(playlist.id) { mutableStateOf(false) }

    LaunchedEffect(playlist.id, reloadKey) {
        error = null
        if (forceNext) channels = null
        try {
            channels = IptvStore.loadChannels(playlist, force = forceNext)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Couldn't load this playlist."
        }
        forceNext = false
    }

    IptvChannelList(
        title = playlist.name,
        channels = channels ?: emptyList(),
        loading = channels == null && error == null,
        error = error,
        contentPadding = contentPadding,
        onBack = onBack,
        onRefresh = { forceNext = true; reloadKey++ },
        onRetry = { forceNext = true; reloadKey++ },
        onPlay = onPlay,
    )
}

@Composable
private fun IptvChannelList(
    title: String,
    channels: List<IptvChannel>,
    loading: Boolean,
    error: String?,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onRefresh: (() -> Unit)?,
    onRetry: (() -> Unit)?,
    onPlay: (channels: List<VideoItem>, index: Int) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    var query by remember(title) { mutableStateOf("") }
    var sortAz by remember(title) { mutableStateOf(false) }
    var group by remember(title) { mutableStateOf<String?>(null) }

    val groups = remember(channels) { iptvGroups(channels) }
    val shown = remember(channels, query, group, sortAz) {
        iptvFilter(channels, query, group, sortAz)
    }

    Column(Modifier.fillMaxSize()) {
        IptvHeader(
            title = title,
            subtitle = if (loading) "Loading…" else "${shown.size} channels",
            onBack = onBack,
        ) {
            IconButton(onClick = { sortAz = !sortAz }) {
                Icon(
                    Icons.AutoMirrored.Rounded.Sort,
                    contentDescription = "Sort A-Z",
                    tint = if (sortAz) c.primary else c.onSurfaceVariant,
                )
            }
            if (onRefresh != null) {
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh playlist", tint = c.onSurfaceVariant)
                }
            }
        }
        IptvSearchField(query, { query = it }, "Search channels")
        if (groups.size > 1) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "all") {
                    IptvChip("All", selected = group == null) { group = null }
                }
                items(groups, key = { it }) { g ->
                    IptvChip(g, selected = group == g) { group = if (group == g) null else g }
                }
            }
        }
        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = c.primary)
            }
            error != null -> EmptyState(
                icon = Icons.Rounded.LiveTv,
                title = "Couldn't load playlist",
                body = error,
                action = if (onRetry != null) {
                    { PillButton("Retry", onClick = onRetry) }
                } else {
                    null
                },
            )
            shown.isEmpty() -> EmptyState(
                icon = Icons.Rounded.LiveTv,
                title = "No channels",
                body = if (channels.isEmpty()) {
                    "Star a channel in a playlist and it will appear here."
                } else {
                    "No channel matches your search or filter."
                },
            )
            else -> LazyColumn(
                Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp),
            ) {
                items(shown, key = { it.url + "|" + it.name }) { channel ->
                    IptvChannelRow(
                        channel = channel,
                        favourite = IptvStore.isFavourite(channel),
                        onToggleFavourite = { IptvStore.toggleFavourite(channel) },
                        onClick = {
                            val index = shown.indexOf(channel)
                            onPlay(shown.map { it.toVideoItem() }, index.coerceAtLeast(0))
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun IptvChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Box(
        Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) c.primary else c.surfaceContainerHighest)
            .pressable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(
            label,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) c.onPrimary else c.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun IptvChannelRow(
    channel: IptvChannel,
    favourite: Boolean,
    onToggleFavourite: () -> Unit,
    onClick: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .pressable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(width = 76.dp, height = 52.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(c.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            if (channel.logo != null) {
                AsyncImage(
                    model = channel.logo,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().padding(6.dp),
                )
            } else {
                Icon(Icons.Rounded.LiveTv, contentDescription = null, tint = c.onSurfaceVariant, modifier = Modifier.size(26.dp))
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                channel.name,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = c.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                channel.host,
                fontSize = 12.sp,
                color = c.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (channel.group.isNotBlank()) {
                Spacer(Modifier.height(5.dp))
                Box(
                    Modifier.clip(CircleShape).background(c.surfaceContainerHighest)
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                ) {
                    Text(channel.group, fontSize = 11.sp, color = c.onSurfaceVariant, maxLines = 1)
                }
            }
        }
        IconButton(onClick = onToggleFavourite) {
            Icon(
                if (favourite) Icons.Rounded.Star else Icons.Outlined.StarBorder,
                contentDescription = if (favourite) "Remove from favourites" else "Add to favourites",
                tint = if (favourite) c.primary else c.onSurfaceVariant,
            )
        }
    }
}
