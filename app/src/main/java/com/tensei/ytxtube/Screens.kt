package com.tensei.ytxtube

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.key
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.rounded.WatchLater
import androidx.compose.material3.contentColorFor
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.text.style.TextOverflow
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Subscriptions
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import android.view.inputmethod.InputMethodManager
import coil.compose.AsyncImage
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.clickable
import kotlinx.coroutines.launch
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.window.Dialog







@Composable
private fun AnonHomeBanner(onSignIn: () -> Unit, onSearch: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(c.surfaceContainerLow)
            .clickable(onClick = onSignIn)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Rounded.AccountCircle, contentDescription = null, tint = c.onSurfaceVariant, modifier = Modifier.size(32.dp))
        Column(Modifier.weight(1f)) {
            Text("Sign in for recommendations", fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Text("Showing popular videos · Tap to personalise", color = c.onSurfaceVariant, fontSize = 12.sp)
        }
    }
}

@Composable
fun HomeScreen(
    lib: LibraryData,
    contentPadding: PaddingValues,
    onOpen: (VideoItem) -> Unit,
    onSearch: () -> Unit,
    onSignIn: () -> Unit,
    onAccount: () -> Unit,
    onOpenShorts: (VideoItem) -> Unit = {},
    scrollToTop: Int = 0,
    onOpenLibrary: () -> Unit = {},
    backEnabled: Boolean = true,
) {
    val signedIn = Account.signedIn
    // Name-based saver: the removed Music section migrates to Home
    // instead of resurrecting or crashing on an old saved ordinal.
    var section by rememberSaveable(
        stateSaver = Saver<HomeSection, String>(
            save = { it.name },
            restore = { name -> HomeSection.entries.firstOrNull { it.name == name } ?: HomeSection.Home },
        ),
    ) { mutableStateOf(HomeSection.Home) }
    var todayOnly by rememberSaveable { mutableStateOf(false) }
    var reselected by remember { mutableStateOf(0) }
    var showNotifications by remember { mutableStateOf(false) }
    var showOpenLink by remember { mutableStateOf(false) }
    val openDownloads = LocalOpenDownloads.current
    val feed = when (section) {
        HomeSection.Home -> lib.home
        HomeSection.Subs -> lib.subscriptions
        HomeSection.Live -> lib.live
        HomeSection.Podcasts -> lib.podcasts
    }
    // Each section loads only when it is first opened.
    LaunchedEffect(section, signedIn) { feed.ensureLoaded() }
    LaunchedEffect(signedIn) {
        if (signedIn && lib.channels.isEmpty()) lib.loadChannels()
    }
    BackHandler(enabled = backEnabled && (section != HomeSection.Home || todayOnly)) {
        section = HomeSection.Home
        todayOnly = false
    }
    val today = section == HomeSection.Home && todayOnly
    val todayVideos = remember(lib.home.videos, today) {
        if (!today) null else lib.home.videos.filter {
            val up = it.uploaded?.lowercase().orEmpty()
            up.contains("hour") || up.contains("minute") || up.contains("second") ||
                up.contains("just now") || up.startsWith("1 day ") || up == "1 day ago" || up == "today"
        }
    }
    CollapsingHeaderLayout(
        resetKey = listOf(section, todayOnly, scrollToTop, reselected, feed.generation),
        header = {
            HomeTopBar(
                selected = section,
                onSelect = {
                    todayOnly = false
                    if (it == section) {
                        reselected++
                        feed.refresh()
                    } else {
                        section = it
                    }
                },
                onBrand = {
                    section = HomeSection.Home
                    todayOnly = false
                    reselected++
                    lib.home.refresh()
                },
                onNotifications = { showNotifications = true },
                onSearch = onSearch,
                more = listOf(
                    MoreAction(I18n.t("filter_today", "Today")) {
                        section = HomeSection.Home
                        todayOnly = true
                    },
                    MoreAction(I18n.t("open_link", "Open a link")) { showOpenLink = true },
                    MoreAction(I18n.t("tab_library", "Library"), onOpenLibrary),
                    MoreAction(I18n.t("tab_downloads", "Downloads"), openDownloads),
                    MoreAction(I18n.t("settings", "Settings"), onAccount),
                ),
            )
        },
    ) { top ->
        key(section, todayOnly) {
            FeedList(
                feed = feed,
                contentPadding = contentPadding.withTop(top),
                onOpen = onOpen,
                scrollToTop = scrollToTop + reselected,
                indicatorTop = top,
                videos = todayVideos,
                shortsShelf = if (section == HomeSection.Home && !todayOnly) lib.home.shorts else emptyList(),
                onOpenShort = onOpenShorts,
                header = {
                    if (!signedIn && section == HomeSection.Home) {
                        item(key = "anon_banner", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                            AnonHomeBanner(onSignIn = onSignIn, onSearch = onSearch)
                        }
                    }
                },
            )
        }
    }
    if (showNotifications) {
        NotificationsSheet(lib.subscriptions, onDismiss = { showNotifications = false }, onOpen = onOpen)
    }
    if (showOpenLink) {
        OpenLinkDialog(onDismiss = { showOpenLink = false }) { video, isShort ->
            if (isShort) onOpenShorts(video) else onOpen(video)
        }
    }
}

enum class SubFilter(val label: String) {
    Videos("Videos"),
    Live("Live"),
    Community("Community"),
}

@Composable
fun SubFilterChips(
    selected: SubFilter,
    onSelect: (SubFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDark = isDarkTheme()
    val isAmoled = ThemeSettings.mode == "amoled"
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SubFilter.entries.forEach { filter ->
            val isSelected = filter == selected
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        when {
                            isSelected -> if (isDark || isAmoled) Color.White else Color.Black
                            isAmoled -> Color(0xFF161616)
                            isDark -> Color(0xFF272727)
                            else -> Color(0xFFE5E5E5)
                        }
                    )
                    .pressable(pressedScale = 0.94f) { onSelect(filter) }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // Post icon = Shorts icon (PlayCircle), per user request.
                    if (filter == SubFilter.Community) {
                        Icon(
                            if (isSelected) Icons.Rounded.PlayCircle else Icons.Outlined.PlayCircle,
                            contentDescription = null,
                            tint = when {
                                isSelected -> if (isDark || isAmoled) Color.Black else Color.White
                                isDark || isAmoled -> Color.White
                                else -> Color(0xFF0F0F0F)
                            },
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        filter.label,
                    color = when {
                        isSelected -> if (isDark || isAmoled) Color.Black else Color.White
                        isDark || isAmoled -> Color.White
                        else -> Color(0xFF0F0F0F)
                    },
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                    )
                }
            }
        }
    }
}

@Composable
fun SubscriptionsScreen(
    lib: LibraryData,
    contentPadding: PaddingValues,
    onOpen: (VideoItem) -> Unit,
    onSearch: () -> Unit,
    onSignIn: () -> Unit,
    onAccount: () -> Unit,
    scrollToTop: Int = 0,
    onOpenAllSubscriptions: () -> Unit = {},
) {
    val signedIn = Account.signedIn
    val c = MaterialTheme.colorScheme
    var selectedChannelId by remember { mutableStateOf<String?>(null) }
    var activeSubFilter by remember { mutableStateOf(SubFilter.Videos) }
    var channelCommunityPosts by remember { mutableStateOf<List<CommunityPost>>(emptyList()) }
    var loadingCommunity by remember { mutableStateOf(false) }
    var importNote by remember { mutableStateOf<String?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    // Import a YouTube Takeout subscriptions.csv (#45) for use without sign-in.
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val text = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            val buf = ByteArray(2 * 1024 * 1024)
                            var total = 0
                            while (true) {
                                val n = input.read(buf, total, buf.size - total)
                                if (n < 0) break
                                total += n
                                if (total >= buf.size) break
                            }
                            String(buf, 0, total, Charsets.UTF_8)
                        }
                    }.getOrNull()
                }
                if (text == null) {
                    importNote = "Couldn't read that file."
                } else {
                    val added = withContext(Dispatchers.IO) { LocalSubscriptions.importCsv(text) }
                    importNote = if (LocalSubscriptions.channels.isEmpty()) "No channels found in that file. Pick the subscriptions.csv from a YouTube Takeout."
                        else "Imported ${LocalSubscriptions.channels.size} channels ($added new)."
                    lib.subscriptions.refresh()
                }
            }
        }
    }
    val effectiveChannels = if (signedIn) lib.channels else LocalSubscriptions.channels

    LaunchedEffect(signedIn) {
        if (signedIn) {
            lib.subscriptions.ensureLoaded()
            if (lib.channels.isEmpty()) lib.loadChannels()
        } else {
            LocalSubscriptions.load()
            selectedChannelId = null
            if (LocalSubscriptions.channels.isNotEmpty()) lib.subscriptions.ensureLoaded()
        }
    }
    LaunchedEffect(scrollToTop) { selectedChannelId = null }
    LaunchedEffect(selectedChannelId) {
        activeSubFilter = SubFilter.Videos
        channelCommunityPosts = emptyList()
    }
    val selectedChannel = remember(selectedChannelId, effectiveChannels) {
        selectedChannelId?.let { id -> effectiveChannels.find { it.id == id } }
    }
    LaunchedEffect(activeSubFilter, selectedChannelId) {
        if (activeSubFilter == SubFilter.Community && selectedChannel != null && channelCommunityPosts.isEmpty()) {
            loadingCommunity = true
            channelCommunityPosts = runCatching { InnerTube.channelCommunity(selectedChannel.id).posts }.getOrDefault(emptyList())
            loadingCommunity = false
        }
    }
    val channelFiltered = remember(lib.subscriptions.videos, selectedChannel) {
        val ch = selectedChannel ?: return@remember null
        lib.subscriptions.videos.filter { it.fromChannel(ch) }
    }
    val filteredVideos = remember(channelFiltered, lib.subscriptions.videos, activeSubFilter) {
        val base = channelFiltered ?: lib.subscriptions.videos
        when (activeSubFilter) {
            SubFilter.Videos -> if (channelFiltered != null) channelFiltered else null
            SubFilter.Live -> base.filter { it.isLive }
            SubFilter.Community -> null
        }
    }

    CollapsingHeaderLayout(
        resetKey = scrollToTop to listOf(lib.subscriptions.generation, selectedChannelId, effectiveChannels.size, activeSubFilter),
        header = {
            Column(Modifier.fillMaxWidth()) {
                ScreenHeader(title = I18n.t("subscriptions", "Subscriptions")) { HeaderActions(onSearch, onAccount) }
                if (effectiveChannels.isNotEmpty()) {
                    SubscriptionsChannelStrip(
                        channels = effectiveChannels,
                        selectedId = selectedChannelId,
                        onSelect = { id -> selectedChannelId = id },
                        onAll = onOpenAllSubscriptions,
                    )
                    SubFilterChips(
                        selected = activeSubFilter,
                        onSelect = { activeSubFilter = it },
                    )
                }
            }
        },
    ) { top ->
            if (signedIn) {
                when {
                    activeSubFilter == SubFilter.Community -> {
                        when {
                            selectedChannel == null -> {
                                Box(Modifier.fillMaxSize().padding(contentPadding.withTop(top))) {
                                    EmptyState(
                                        icon = Icons.Rounded.Subscriptions,
                                        title = "Community posts",
                                        body = "Select a channel above to read its community posts and updates.",
                                    )
                                }
                            }
                            loadingCommunity -> {
                                Box(Modifier.fillMaxWidth().padding(top = top + 60.dp), Alignment.Center) {
                                    CircularProgressIndicator(color = c.primary, strokeWidth = 4.dp, modifier = Modifier.size(36.dp))
                                }
                            }
                            channelCommunityPosts.isEmpty() -> {
                                Box(Modifier.fillMaxSize().padding(contentPadding.withTop(top))) {
                                    EmptyState(
                                        icon = Icons.Rounded.CloudOff,
                                        title = "No community posts",
                                        body = "No community posts found for ${selectedChannel.name}.",
                                    )
                                }
                            }
                            else -> {
                                LazyColumn(contentPadding = contentPadding.withTop(top)) {
                                    items(channelCommunityPosts, key = { it.id }) { post ->
                                        CommunityCard(post)
                                    }
                                }
                            }
                        }
                    }
                    activeSubFilter == SubFilter.Live && filteredVideos.isNullOrEmpty() && !lib.subscriptions.loading -> {
                        Box(Modifier.fillMaxSize().padding(contentPadding.withTop(top))) {
                            EmptyState(
                                icon = Icons.Rounded.Subscriptions,
                                title = "No live streams",
                                body = if (selectedChannel != null) "${selectedChannel.name} isn't live right now."
                                else "None of your subscribed channels are live right now.",
                            )
                        }
                    }
                    selectedChannel != null && filteredVideos.isNullOrEmpty() && !lib.subscriptions.loading -> {
                        Box(Modifier.fillMaxSize().padding(contentPadding.withTop(top))) {
                            EmptyState(
                                icon = Icons.Rounded.Subscriptions,
                                title = "Nothing recent",
                                body = "No new uploads from ${selectedChannel.name} in this feed yet.",
                            )
                        }
                    }
                    else -> FeedList(
                        lib.subscriptions,
                        contentPadding.withTop(top),
                        onOpen,
                        scrollToTop = scrollToTop,
                        indicatorTop = top,
                        videos = filteredVideos,
                        filterScrollKey = selectedChannelId to activeSubFilter,
                    )
                }
            } else if (LocalSubscriptions.channels.isNotEmpty()) {
                FeedList(
                    lib.subscriptions,
                    contentPadding.withTop(top),
                    onOpen,
                    scrollToTop = scrollToTop,
                    indicatorTop = top,
                    videos = filteredVideos,
                    filterScrollKey = selectedChannelId to activeSubFilter,
                )
            } else {
                LazyColumn(contentPadding = contentPadding.withTop(top)) {
                    item {
                        EmptyState(
                            icon = Icons.Rounded.Subscriptions,
                            title = "Your subscriptions",
                            body = (importNote ?: "Sign in with Google to see new videos from the channels you follow — or import your subscriptions from a YouTube Takeout CSV and use them without signing in."),
                            action = {
                                androidx.compose.foundation.layout.Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    PillButton("Import subscriptions CSV", onClick = { importLauncher.launch(arrayOf("text/*", "text/csv", "application/octet-stream")) })
                                    Spacer(Modifier.height(10.dp))
                                    PillButton("Sign in with Google", onSignIn)
                                }
                            },
                        )
                    }
                }
            }
        }
}

@Composable
private fun SubscriptionsChannelStrip(
    channels: List<ChannelRef>,
    selectedId: String?,
    onSelect: (String?) -> Unit,
    onAll: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 10.dp),
    ) {
        items(channels, key = { it.id }) { ch ->
            val selected = ch.id == selectedId
            Column(
                Modifier
                    .width(68.dp)
                    .pressable { onSelect(if (selected) null else ch.id) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ChannelAvatar(ch.avatar, ch.name, size = 56, selected = selected, ringSlot = true)
                Spacer(Modifier.height(6.dp))
                Text(
                    ch.name,
                    fontSize = 12.sp,
                    color = c.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        item(key = "all_channels_action") {
            Column(
                Modifier
                    .width(68.dp)
                    .pressable(onClick = onAll),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(c.surfaceContainerHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.Subscriptions,
                        contentDescription = "All channels",
                        tint = c.onSurface,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "All",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = c.onSurface,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
fun AllSubscriptionsScreen(
    channels: List<ChannelRef>,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val openChannel = LocalChannelOpener.current
    Box(Modifier.fillMaxSize().background(c.surface).overlayTouchBlock()) {
        Column(Modifier.fillMaxSize()) {
            BackScreenHeader(onBack = onBack) {
                Text(
                    "All subscriptions",
                    modifier = Modifier.weight(1f),
                    fontFamily = RoundedHeavy,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 24.sp,
                    letterSpacing = (-0.8).sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            LazyColumn(contentPadding = contentPadding) {
                items(channels, key = { it.id }) { ch ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .pressable(onClick = { openChannel(ch.url) })
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ChannelAvatar(ch.avatar, ch.name, size = 48)
                        Spacer(Modifier.width(14.dp))
                        Text(
                            ch.name,
                            modifier = Modifier.weight(1f),
                            fontWeight = FontWeight.Medium,
                            fontSize = 16.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun LibraryScreen(
    lib: LibraryData,
    contentPadding: PaddingValues,
    onOpen: (VideoItem) -> Unit,
    onOpenPlaylist: (PlaylistRef) -> Unit,
    onOpenChannel: (String) -> Unit = {},
    onOpenAllSubscriptions: () -> Unit = {},
    onOpenDownloads: () -> Unit = {},
    onOpenIptv: () -> Unit = {},
    onSearch: () -> Unit,
    onSignIn: () -> Unit,
    onAccount: () -> Unit,
    scrollToTop: Int = 0,
    onOpenShorts: (VideoItem) -> Unit = {},
) {
    val signedIn = Account.signedIn
    var showFullHistory by remember { mutableStateOf(false) }
    LaunchedEffect(signedIn) {
        WatchHistory.load()
        LocalPlaylists.load()
        if (signedIn) {
            lib.history.refreshIfStale(60_000)
            if (lib.playlists.isEmpty()) lib.loadPlaylists()
            if (lib.channels.isEmpty()) lib.loadChannels()
        }
    }
    CollapsingHeaderLayout(
        resetKey = scrollToTop to lib.history.generation,
        header = { ScreenHeader(title = I18n.t("tab_you", "You")) { HeaderActions(onSearch, onAccount) } },
    ) { top ->
        PullToRefresh(
            enabled = signedIn,
            refreshing = lib.history.refreshing,
            onRefresh = { lib.history.refresh(); lib.loadPlaylists(); lib.loadChannels() },
            topPadding = top,
        ) {
        LazyColumn(state = rememberScrollToTop(scrollToTop), contentPadding = contentPadding.withTop(top)) {
            item(key = "downloadsEntry") {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .pressable(onClick = onOpenDownloads)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(26.dp))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(I18n.t("downloads", "Downloads"), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                        Text(
                            if (Downloads.busy) "Downloading…" else "Videos and audio saved on this device",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text("›", fontSize = 22.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item(key = "iptvEntry") {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .pressable(onClick = onOpenIptv)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.LiveTv, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(26.dp))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("IPTV", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                        Text(
                            "Live TV playlists (M3U)",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text("›", fontSize = 22.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (signedIn && Account.profile != null) {
                item(key = "profileHeader") {
                    val profile = Account.profile!!
                    val handle = profile.handle ?: ("@" + profile.name.replace(" ", "").lowercase())
                    val channelUrl = "https://www.youtube.com/" + if (handle.startsWith("@")) handle else "@$handle"
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ChannelAvatar(profile.avatar, profile.name, size = 84)
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    profile.name,
                                    fontSize = 24.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    handle,
                                    fontSize = 14.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                Modifier.weight(1f)
                                    .clip(RoundedCornerShape(50))
                                    .background(MaterialTheme.colorScheme.onSurface)
                                    .pressable { onOpenChannel(channelUrl) }
                                    .padding(vertical = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("View channel", color = MaterialTheme.colorScheme.surface, fontWeight = FontWeight.SemiBold)
                            }
                            Box(
                                Modifier.weight(1f)
                                    .clip(RoundedCornerShape(50))
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                                    .pressable { onAccount() }
                                    .padding(vertical = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("Settings", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
            if (!signedIn) {
                // Local on-device history (#54): videos played while signed out
                // are recorded by WatchHistory and shown here.
                if (WatchHistory.videos.isNotEmpty()) {
                    item(key = "localHistoryTitle") {
                        HistorySectionHeader(I18n.t("history", "History")) { showFullHistory = true }
                    }
                    item(key = "localHistory") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(WatchHistory.videos.take(20), key = { "lh-" + it.id }) { video -> HistoryCard(video) { onOpen(video) } }
                        }
                    }
                }
                if (LocalPlaylists.refs().isNotEmpty()) {
                    item(key = "localPlaylistsTitle") { SectionTitle("Playlists") }
                    items(LocalPlaylists.refs().chunked(2), key = { row -> row.joinToString { it.id } }) { row ->
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            row.forEach { pl -> PlaylistTile(pl, Modifier.weight(1f)) { onOpenPlaylist(pl) } }
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
                item {
                    EmptyState(
                        icon = Icons.Rounded.VideoLibrary,
                        title = "Your library",
                        body = "Sign in with Google for your history, Watch later, liked videos and playlists.",
                        action = { PillButton("Sign in with Google", onSignIn) },
                    )
                }
                return@LazyColumn
            }
            // History comes from the YouTube account feed (FEhistory),
            // videos and Shorts together as YouTube shows them, and it is
            // NOT capped: the row pages in older history via the feed's
            // continuation as it nears the end, so old entries show too.
            // On-device plays merge in front (instant, always current).
            val mergedHistory = (WatchHistory.videos + lib.history.videos).distinctBy { it.id }
            item(key = "historyTitle") {
                HistorySectionHeader(I18n.t("history", "History")) { showFullHistory = true }
            }
            item(key = "history") {
                when {
                    mergedHistory.isNotEmpty() -> LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(mergedHistory, key = { "h-" + it.id }) { video ->
                            if (video.looksShort()) {
                                SavedShortCard(video) { onOpenShorts(video) }
                            } else {
                                HistoryCard(video) { onOpen(video) }
                            }
                        }
                        if (lib.history.hasMore) {
                            item(key = "historyMore") {
                                LaunchedEffect(mergedHistory.size) {
                                    lib.history.loadMore()
                                }
                                Box(Modifier.size(72.dp), Alignment.Center) {
                                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary, strokeWidth = 4.dp, modifier = Modifier.size(28.dp))
                                }
                            }
                        }
                    }
                    lib.history.loading -> Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary, strokeWidth = 4.dp, modifier = Modifier.size(28.dp))
                    }
                    else -> Text(
                        lib.history.error ?: "Nothing watched yet.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }
            }

            if (lib.channels.isNotEmpty()) {
                item(key = "subscriptionsTitle") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        SectionTitle(I18n.t("subscriptions", "Subscriptions"), modifier = Modifier.padding(0.dp))
                        Text(
                            "All",
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onOpenAllSubscriptions() }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
                item(key = "subscriptions") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        items(lib.channels, key = { "sub-" + it.id }) { ch ->
                            Column(
                                modifier = Modifier
                                    .width(68.dp)
                                    .clickable { ch.url?.let(onOpenChannel) },
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                ChannelAvatar(ch.avatar, ch.name, size = 56)
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    ch.name,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            item(key = "playlistsTitle") { SectionTitle("Playlists") }
            // Playlists sit right under History so the cards are always
            // visible without scrolling past Subscriptions. The old pinned
            // "YTX Music Downloads" entry stays gone; local on-device
            // playlists join the account ones, deduped by id.
            val pinned = listOf(
                PlaylistRef("WL", "Watch later", null, null),
                PlaylistRef("LL", "Liked videos", null, null),
            ) + LocalPlaylists.refs()
            items((pinned + lib.playlists).distinctBy { it.id }.chunked(2), key = { row -> "pl-" + row.joinToString { it.id } }) { row ->
                Row(Modifier.padding(horizontal = 16.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { pl -> PlaylistTile(pl, Modifier.weight(1f)) { onOpenPlaylist(pl) } }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }

        }
        }
    }
    if (showFullHistory) {
        val fullHistory = if (signedIn) {
            (WatchHistory.videos + lib.history.videos).distinctBy { it.id }
        } else {
            WatchHistory.videos
        }
        FullHistoryOverlay(
            videos = fullHistory,
            hasMore = signedIn && lib.history.hasMore,
            bottomPadding = contentPadding.calculateBottomPadding(),
            onLoadMore = { if (signedIn) lib.history.loadMore() },
            onOpen = { video ->
                showFullHistory = false
                if (video.looksShort()) onOpenShorts(video) else onOpen(video)
            },
            onDismiss = { showFullHistory = false },
        )
    }
}

@Composable
private fun SavedShortCard(video: VideoItem, onClick: () -> Unit) {
    Column(Modifier.width(108.dp).pressable(pressedScale = 0.97f, onClick = onClick)) {
        Thumbnail(
            video.thumbnail,
            Modifier.fillMaxWidth().aspectRatio(9f / 16f),
            radius = 12,
            videoId = video.id,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            video.title,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 15.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (video.views >= 0) {
            Text(
                "${formatCount(video.views)} views",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun HistoryCard(video: VideoItem, onClick: () -> Unit) {
    val menu = LocalVideoMenu.current
    Column(Modifier.width(168.dp).prefetchOnPress(video.id).pressable(pressedScale = 0.97f, onLongClick = { menu(video) }, onClick = onClick)) {
        Box {
            Thumbnail(video.thumbnail, Modifier.fillMaxWidth().aspectRatio(16f / 9f), radius = 12)
            DurationPill(video.durationSec, Modifier.align(Alignment.BottomEnd).padding(6.dp), small = true)
        }
        Spacer(Modifier.height(7.dp))
        Text(video.title, fontSize = 13.sp, fontWeight = FontWeight.Bold, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PlaylistTile(playlist: PlaylistRef, modifier: Modifier, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(26.dp)
    val (icon, tone) = when (playlist.id) {
        "WL" -> Icons.Rounded.WatchLater to c.primaryContainer
        "LL" -> Icons.Rounded.ThumbUp to c.secondaryContainer
        "DL" -> Icons.Rounded.Download to c.secondaryContainer
        else -> Icons.AutoMirrored.Rounded.PlaylistPlay to c.secondaryContainer
    }
    Column(
        modifier = modifier
            .height(132.dp)
            .pressable(pressedScale = 0.97f, onClick = onClick)
            .clip(shape)
            .background(c.surfaceContainerLow)
            .padding(14.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        if (playlist.thumbnail != null) {
            Thumbnail(playlist.thumbnail, Modifier.size(width = 72.dp, height = 44.dp), radius = 12)
        } else {
            Box(Modifier.size(52.dp).clip(CookieShape).background(tone), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = contentColorFor(tone))
            }
        }
        Column {
            Text(playlist.title, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            playlist.subtitle?.let { Text(it, color = c.onSurfaceVariant, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
        }
    }
}


@Composable
fun PlaylistScreen(
    playlist: PlaylistRef,
    feed: FeedState,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onOpen: (VideoItem) -> Unit,
    channelAvatarSeed: Map<String, String?> = emptyMap(),
) {
    LaunchedEffect(playlist.id) { feed.ensureLoaded() }
    val avatarSeed = remember(channelAvatarSeed) { channelAvatarSeed }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).overlayTouchBlock()) {
    CollapsingHeaderLayout(
        resetKey = feed.generation,
        header = {
        BackScreenHeader(onBack = onBack) {
            Text(
                playlist.title,
                modifier = Modifier.weight(1f),
                fontFamily = RoundedHeavy, fontWeight = FontWeight.ExtraBold, fontSize = 24.sp, letterSpacing = (-0.8).sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        },
    ) { top ->
        if (feed.videos.isEmpty() && !feed.loading && feed.error == null && !feed.hasMore) {
            val icon = if (playlist.id == "DL") Icons.Rounded.Download else Icons.Rounded.VideoLibrary
            val title = if (playlist.id == "DL") "No downloads yet" else "Nothing here yet"
            val body = if (playlist.id == "DL") "Downloaded videos will appear here." else "Videos you add to this playlist will show up here."
            Box(Modifier.padding(top = top)) { EmptyState(icon, title, body) }
        } else {
            FeedList(feed, contentPadding.withTop(top), onOpen, indicatorTop = top, channelAvatarSeed = avatarSeed)
        }
    }
    }
}





@Stable
class SearchState(private val scope: CoroutineScope) {
    var query by mutableStateOf("")
        private set
    var submitted by mutableStateOf("")
        private set
    var results by mutableStateOf<List<SearchEntry>>(emptyList())
        private set
    var nextPage by mutableStateOf<String?>(null)
        private set
    var loadingMore by mutableStateOf(false)
        private set
    var suggestions by mutableStateOf<List<String>>(emptyList())
        private set
    var suggestionsLoading by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var generation by mutableStateOf(0)
        private set
    var filters by mutableStateOf(SearchFilters())
        private set

    /** Applies dialog filters and re-runs the current query with them.
     *  Filters stay applied for later queries, like YouTube. */
    fun applyFilters(newFilters: SearchFilters) {
        if (newFilters == filters) return
        filters = newFilters
        if (submitted.isNotEmpty()) submit()
    }

    fun loadMore() {
        val token = nextPage ?: return
        if (loading || loadingMore) return
        loadingMore = true
        val q = submitted
        val f = filters
        loadMoreJob = scope.launch {
            try {
                val page = YouTube.searchEntries(q, f, continuation = token)
                // Ignore stale pages if the query/filters changed.
                if (submitted == q && filters == f) {
                    val seen = results.mapTo(HashSet()) { it.key }
                    results = results + page.entries.filter { it.key !in seen }
                    nextPage = page.next
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (submitted == q && filters == f) nextPage = null
            } finally {
                if (loadMoreJob == coroutineContext[Job]) loadingMore = false
            }
        }
    }

    private var job: Job? = null
    private var suggestJob: Job? = null
    private var loadMoreJob: Job? = null

    fun reset() {
        job?.cancel()
        suggestJob?.cancel()
        loadMoreJob?.cancel()
        loadingMore = false
        query = ""
        submitted = ""
        results = emptyList()
        nextPage = null
        suggestions = emptyList()
        suggestionsLoading = false
        loading = false
        error = null
    }

    fun updateQuery(text: String) {
        query = text
        suggestJob?.cancel()
        if (text.isBlank()) {
            suggestions = emptyList()
            suggestionsLoading = false
            if (submitted.isNotEmpty() || results.isNotEmpty() || error != null || loading) {
                submitted = ""
                results = emptyList()
                nextPage = null
                error = null
                loading = false
                job?.cancel()
            }
            return
        }
        suggestJob = scope.launch {
            delay(220)
            suggestionsLoading = true
            try {
                // distinct(): duplicates crash the keyed suggestion list.
                val found = YouTube.searchSuggestions(text).distinct()
                if (query == text) suggestions = found
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                suggestions = emptyList()
            } finally {
                if (suggestJob == coroutineContext[Job]) suggestionsLoading = false
            }
        }
    }

    fun submit() {
        val q = query.trim()
        if (q.isEmpty()) return
        SearchHistory.add(q)
        suggestJob?.cancel()
        suggestions = emptyList()
        suggestionsLoading = false
        submitted = q
        // Clear the previous query's results/token up front: on error
        // they otherwise stayed on screen (and load-more kept paging
        // the old query) under the new submitted text.
        results = emptyList()
        nextPage = null
        loading = true
        error = null
        job?.cancel()
        loadMoreJob?.cancel()
        loadingMore = false
        job = scope.launch {
            try {
                val page = YouTube.searchEntries(q, filters)
                results = page.entries.distinctBy { it.key }; nextPage = page.next; generation++
            } catch (e: kotlinx.coroutines.CancellationException) {
                // A cancelled search must not stamp an error / clear the
                // loading flag of the search that replaced it.
                throw e
            } catch (t: Throwable) {
                error = YouTube.friendlyError(t)
            } finally {
                if (job == coroutineContext[Job]) loading = false
            }
        }
    }
}

@Composable
fun SearchScreen(
    state: SearchState,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onOpen: (VideoItem) -> Unit,
    scrollToTop: Int = 0,
    onOpenPlaylist: (PlaylistRef) -> Unit = {},
) {
    val c = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val view = LocalView.current
    val searchFocus = remember { FocusRequester() }
    // TV: after a search is submitted, D-pad focus must land somewhere —
    // it used to be cleared, leaving the remote dead on the results page.
    val resultsFocus = remember { FocusRequester() }
    var fieldFocused by remember { mutableStateOf(false) }
    var showFilters by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(Unit) { SearchHistory.init(context) }
    fun showSearchKeyboard() {
        scope.launch {
            delay(80)
            runCatching { searchFocus.requestFocus() }
            keyboard?.show()
            // TV IMEs can attach slowly; without a second nudge the remote
            // keyboard sometimes never appears even though the field is up.
            if (TvMode.isTv) {
                delay(350)
                runCatching { searchFocus.requestFocus() }
                keyboard?.show()
            }
        }
    }
    LaunchedEffect(Unit) { showSearchKeyboard() }



    fun submit() {
        focus.clearFocus(force = true)
        keyboard?.hide()
        view.postDelayed({
            view.context.getSystemService(InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(view.windowToken, 0)
        }, 120)
        state.submit()
        if (TvMode.isTv) {
            // Hand the remote to the results/suggestions so videos can be
            // selected right after searching; Up from the first row returns
            // to the search field to re-edit the query.
            scope.launch {
                delay(150)
                runCatching { resultsFocus.requestFocus() }
                delay(650)
                runCatching { resultsFocus.requestFocus() }
            }
        }
    }
    Box(Modifier.fillMaxSize().background(c.surface).overlayTouchBlock()) {
    if (showFilters) {
        SearchFiltersDialog(
            applied = state.filters,
            onDismiss = { showFilters = false },
            onApply = { state.applyFilters(it); showFilters = false },
        )
    }

    CollapsingHeaderLayout(
        resetKey = scrollToTop to state.generation,
        header = {
            BackScreenHeader(onBack = onBack) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(CircleShape)
                        .background(c.surfaceContainerHigh)
                        .padding(start = 16.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Search, null, tint = c.onSurfaceVariant, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.weight(1f)) {
                        if (state.query.isEmpty()) {
                            Text(
                                "Search YouTube",
                                color = c.onSurfaceVariant,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        BasicTextField(
                            value = state.query,
                            onValueChange = state::updateQuery,
                            singleLine = true,
                            textStyle = TextStyle(color = c.onSurface, fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
                            cursorBrush = SolidColor(c.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { submit() }, onDone = { submit() }),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(searchFocus)
                                .onFocusChanged { fieldFocused = it.isFocused }
                                .onPreviewKeyEvent { e ->
                                    // TV: Down leaves the field for the
                                    // suggestions/results (the remote had no
                                    // way out of the text field before).
                                    if (TvMode.isTv && e.type == KeyEventType.KeyDown) {
                                        when (e.key) {
                                            Key.DirectionDown -> { focus.moveFocus(FocusDirection.Down); return@onPreviewKeyEvent true }
                                            Key.DirectionUp -> { focus.moveFocus(FocusDirection.Up); return@onPreviewKeyEvent true }
                                            else -> Unit
                                        }
                                    }
                                    if (e.key == Key.Enter || e.key == Key.NumPadEnter) {
                                        if (e.type == KeyEventType.KeyDown) submit()
                                        true
                                    } else false
                                },
                        )
                    }
                    if (state.query.isNotEmpty()) {
                        Box(
                            modifier = Modifier.size(40.dp).pressable {
                                state.updateQuery("")
                                showSearchKeyboard()
                            },
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Rounded.Close, "Clear", tint = c.onSurfaceVariant, modifier = Modifier.size(20.dp)) }
                    }
                }
            }
        },
    ) { top ->
        val draft = state.query.isNotBlank() &&
            (state.submitted.isEmpty() || state.query.trim() != state.submitted.trim())
        Box(
            Modifier
                .fillMaxSize()
                .focusRequester(resultsFocus)
                .focusGroup(),
        ) {
        Box(Modifier.padding(top = if (!draft && state.results.isNotEmpty() && state.error == null) 0.dp else top)) {
        when {
            draft -> {
                val matchingHistory = SearchHistory.queries.filter {
                    it.contains(state.query.trim(), ignoreCase = true)
                }
                val nonHistorySuggestions = state.suggestions.filterNot { s ->
                    matchingHistory.any { it.equals(s, ignoreCase = true) }
                }

                if (state.suggestionsLoading && state.suggestions.isEmpty() && matchingHistory.isEmpty()) {
                    Box(Modifier.fillMaxWidth().padding(top = 32.dp), Alignment.Center) {
                        CircularProgressIndicator(color = c.primary, strokeWidth = 4.dp, modifier = Modifier.size(32.dp))
                    }
                } else if (state.suggestions.isEmpty() && matchingHistory.isEmpty()) {
                    EmptyState(
                        icon = Icons.Rounded.Search,
                        title = "Keep typing",
                        body = "Suggestions appear as you enter a search.",
                    )
                } else {
                    LazyColumn(contentPadding = contentPadding) {
                        items(matchingHistory, key = { "hist-$it" }) { query ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .pressable {
                                        state.updateQuery(query)
                                        submit()
                                    }
                                    .padding(start = 20.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Rounded.History,
                                    "Recent search",
                                    tint = c.primary,
                                    modifier = Modifier.size(22.dp),
                                )
                                Spacer(Modifier.width(16.dp))
                                Text(
                                    query,
                                    fontSize = 15.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .pressable { SearchHistory.remove(query) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Rounded.Close, "Remove", tint = c.onSurfaceVariant.copy(alpha = 0.7f), modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                        items(nonHistorySuggestions, key = { "sug-$it" }) { suggestion ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .pressable {
                                        state.updateQuery(suggestion)
                                        submit()
                                    }
                                    .padding(horizontal = 20.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Rounded.Search,
                                    null,
                                    tint = c.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp),
                                )
                                Spacer(Modifier.width(16.dp))
                                Text(
                                    suggestion,
                                    fontSize = 15.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
            state.loading && state.results.isEmpty() -> Box(Modifier.fillMaxWidth().padding(top = 48.dp), Alignment.Center) {
                CircularProgressIndicator(color = c.primary, strokeWidth = 4.dp, modifier = Modifier.size(36.dp))
            }
            state.error != null -> EmptyState(
                icon = Icons.Rounded.CloudOff,
                title = "Search didn't load",
                body = state.error.orEmpty(),
                action = { PillButton("Try again", { state.submit() }) },
            )
            state.submitted.isEmpty() -> {
                val history = SearchHistory.queries
                if (history.isNotEmpty()) {
                    LazyColumn(contentPadding = contentPadding) {
                        item(key = "historyHeader") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 20.dp, end = 16.dp, top = 12.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "Recent searches",
                                    fontFamily = RoundedHeavy,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp,
                                    color = c.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                                Box(
                                    modifier = Modifier
                                        .pressable { SearchHistory.clear() }
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        "Clear all",
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.5.sp,
                                        color = c.primary,
                                    )
                                }
                            }
                        }
                        items(history, key = { "hist-$it" }) { query ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .pressable {
                                        state.updateQuery(query)
                                        submit()
                                    }
                                    .padding(start = 20.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Rounded.History,
                                    null,
                                    tint = c.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp),
                                )
                                Spacer(Modifier.width(16.dp))
                                Text(
                                    query,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .pressable { SearchHistory.remove(query) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Rounded.Close, "Remove", tint = c.onSurfaceVariant.copy(alpha = 0.6f), modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                } else {
                    EmptyState(
                        icon = Icons.Rounded.TravelExplore,
                        title = "Search YouTube",
                        body = "Results play straight away, with no ads and no sign-in.",
                    )
                }
            }
            state.results.isEmpty() -> Column(Modifier.padding(top = top)) {
                SearchFilterBar(state.filters, onOpenFilters = { showFilters = true },
                    onClear = { state.applyFilters(SearchFilters()) })
                EmptyState(
                    icon = Icons.Rounded.History,
                    title = "Nothing found",
                    body = if (state.filters.isDefault) "No results matched \u201C${state.submitted}\u201D."
                    else "No results matched \u201C${state.submitted}\u201D with these filters. Try clearing them.",
                )
            }
            else -> {
                val list = rememberScrollToTop(scrollToTop)
                val openChannel = LocalChannelOpener.current
                LaunchedEffect(state.generation) { list.scrollToItem(0) }
                LazyColumn(state = list, contentPadding = contentPadding.withTop(top)) {
                item(key = "searchFilters") {
                    SearchFilterBar(state.filters, onOpenFilters = { showFilters = true },
                        onClear = { state.applyFilters(SearchFilters()) })
                }
                items(state.results, key = { it.key }) { entry ->
                    when {
                        entry.video != null -> VideoCard(entry.video, onClick = {
                            val currentQuery = state.submitted.trim().ifEmpty { state.query.trim() }
                            if (currentQuery.isNotEmpty()) {
                                SearchHistory.add(currentQuery)
                            }
                            onOpen(entry.video)
                        })
                        entry.channel != null -> ChannelResultRow(entry.channel, entry.subtitle) {
                            openChannel(entry.channel.url)
                        }
                        entry.playlist != null -> PlaylistResultRow(entry.playlist, entry.subtitle) {
                            onOpenPlaylist(entry.playlist)
                        }
                    }
                }
                if (state.nextPage != null) {
                    item(key = "searchMore") {
                        LaunchedEffect(state.results.size, state.nextPage) { state.loadMore() }
                        Box(Modifier.fillMaxWidth().padding(16.dp), Alignment.Center) {
                            CircularProgressIndicator(color = c.primary, strokeWidth = 3.dp, modifier = Modifier.size(26.dp))
                        }
                    }
                }
            }
            }
        }
        }
        }
    }
    }
}

private fun searchTypeLabel(type: Int) = when (type) {
    1 -> "Video"; 2 -> "Channel"; 3 -> "Playlist"; else -> "All"
}

private fun searchDurationLabel(duration: Int) = when (duration) {
    1 -> "Under 4 minutes"; 3 -> "4\u201320 minutes"; 2 -> "Over 20 minutes"; else -> "Any"
}

private fun searchUploadLabel(uploadDate: Int) = when (uploadDate) {
    1 -> "Last hour"; 2 -> "Today"; 3 -> "This week"; 4 -> "This month"; 5 -> "This year"; else -> "Anytime"
}

private fun searchSortLabel(sort: Int) = when (sort) {
    2 -> "Upload date"; 3 -> "View count"; 1 -> "Rating"; else -> "Relevance"
}

private fun activeFilterLabels(filters: SearchFilters): List<String> = buildList {
    if (filters.type != 0) add(searchTypeLabel(filters.type))
    if (filters.duration != 0) add(searchDurationLabel(filters.duration))
    if (filters.uploadDate != 0) add(searchUploadLabel(filters.uploadDate))
    if (filters.sort != 0) add(searchSortLabel(filters.sort))
    filters.features.forEach { add(it.label) }
}

@Composable
private fun SearchFilterBar(filters: SearchFilters, onOpenFilters: () -> Unit, onClear: () -> Unit) {
    val c = MaterialTheme.colorScheme
    LazyRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (filters.isDefault) c.surfaceContainerHigh else c.primary)
                    .pressable(onClick = onOpenFilters)
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Rounded.Tune, "Search filters",
                    tint = if (filters.isDefault) c.onSurface else c.onPrimary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    if (filters.isDefault) "Filters" else "Filters (${filters.activeCount})",
                    color = if (filters.isDefault) c.onSurface else c.onPrimary,
                    fontWeight = FontWeight.Bold, fontSize = 13.5.sp,
                )
            }
        }
        items(activeFilterLabels(filters)) { label ->
            Box(
                Modifier.clip(CircleShape).background(c.surfaceContainerHigh)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
            ) {
                Text(label, color = c.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
        if (!filters.isDefault) {
            item {
                Row(
                    modifier = Modifier.clip(CircleShape).pressable(onClick = onClear)
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Close, "Clear filters", tint = c.primary, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Clear", color = c.primary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun ChannelResultRow(channel: ChannelRef, subtitle: String?, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().pressable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = channel.avatar,
            contentDescription = channel.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(72.dp).clip(CircleShape).background(c.surfaceContainerHigh),
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(channel.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = c.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(subtitle, fontSize = 13.sp, color = c.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(3.dp))
            Text("Channel", fontSize = 12.sp, color = c.onSurfaceVariant)
        }
    }
}

@Composable
private fun PlaylistResultRow(playlist: PlaylistRef, subtitle: String?, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth().pressable(onClick = onClick).padding(bottom = 16.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(c.surfaceContainerHigh)) {
            AsyncImage(
                model = playlist.thumbnail,
                contentDescription = playlist.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Row(
                modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
                    .clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.75f))
                    .padding(horizontal = 7.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.PlaylistPlay, null,
                    tint = Color.White, modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text("Playlist", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text(playlist.title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = c.onSurface,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(subtitle, fontSize = 13.sp, color = c.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun FilterDropdownRow(
    label: String,
    options: List<Pair<Int, String>>,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = c.onSurfaceVariant, fontSize = 15.sp, modifier = Modifier.weight(0.42f))
        Box(Modifier.weight(0.58f)) {
            Row(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                    .pressable { expanded = true }
                    .padding(horizontal = 8.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    options.firstOrNull { it.first == selected }?.second.orEmpty(),
                    color = c.onSurface, fontSize = 16.sp, modifier = Modifier.weight(1f),
                )
                Icon(Icons.Rounded.KeyboardArrowDown, null, tint = c.onSurfaceVariant, modifier = Modifier.size(22.dp))
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { (value, text) ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text,
                                fontWeight = if (value == selected) FontWeight.Bold else FontWeight.Normal,
                                color = if (value == selected) c.primary else c.onSurface,
                            )
                        },
                        onClick = { onSelect(value); expanded = false },
                    )
                }
            }
        }
    }
}

/** YouTube's search-filter dialog: dropdowns + feature chips, with
 *  Cancel discarding edits and Apply re-running the search. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchFiltersDialog(
    applied: SearchFilters,
    onDismiss: () -> Unit,
    onApply: (SearchFilters) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    var draft by remember(applied) { mutableStateOf(applied) }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(c.surfaceContainerHigh)
                .padding(horizontal = 24.dp, vertical = 20.dp),
        ) {
            Text("Search filters", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = c.onSurface)
            Spacer(Modifier.height(12.dp))
            Column(
                Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
            ) {
                FilterDropdownRow(
                    "Type",
                    listOf(0 to "All", 1 to "Video", 2 to "Channel", 3 to "Playlist"),
                    draft.type,
                ) { draft = draft.copy(type = it) }
                FilterDropdownRow(
                    "Duration",
                    listOf(0 to "Any", 1 to "Under 4 minutes", 3 to "4\u201320 minutes", 2 to "Over 20 minutes"),
                    draft.duration,
                ) { draft = draft.copy(duration = it) }
                FilterDropdownRow(
                    "Upload date",
                    listOf(
                        0 to "Anytime", 1 to "Last hour", 2 to "Today",
                        3 to "This week", 4 to "This month", 5 to "This year",
                    ),
                    draft.uploadDate,
                ) { draft = draft.copy(uploadDate = it) }
                FilterDropdownRow(
                    "Prioritize",
                    listOf(0 to "Relevance", 2 to "Upload date", 3 to "View count", 1 to "Rating"),
                    draft.sort,
                ) { draft = draft.copy(sort = it) }
                Spacer(Modifier.height(14.dp))
                Text("Features", color = c.onSurfaceVariant, fontSize = 15.sp)
                Spacer(Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SearchFeature.entries.forEach { feature ->
                        val selected = feature in draft.features
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (selected) c.primary else Color.Transparent)
                                .border(
                                    1.dp,
                                    if (selected) c.primary else c.outline,
                                    CircleShape,
                                )
                                .pressable {
                                    draft = draft.copy(
                                        features = if (selected) draft.features - feature
                                        else draft.features + feature,
                                    )
                                }
                                .padding(horizontal = 16.dp, vertical = 9.dp),
                        ) {
                            Text(
                                feature.label,
                                color = if (selected) c.onPrimary else c.onSurface,
                                fontSize = 14.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineVariant.copy(alpha = 0.4f)))
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!draft.isDefault) {
                    Text(
                        "Clear all",
                        color = c.primary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).pressable { draft = SearchFilters() }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                    Spacer(Modifier.weight(1f))
                }
                Text(
                    "Cancel",
                    color = c.primary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).pressable(onClick = onDismiss)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                )
                Text(
                    "Apply",
                    color = c.primary, fontWeight = FontWeight.Bold, fontSize = 15.sp,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).pressable { onApply(draft) }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun HistorySectionHeader(title: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.width(4.dp))
        Icon(
            Icons.Rounded.ChevronRight,
            contentDescription = "Open full history",
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun FullHistoryOverlay(
    videos: List<VideoItem>,
    hasMore: Boolean,
    bottomPadding: androidx.compose.ui.unit.Dp = 96.dp,
    onLoadMore: () -> Unit,
    onOpen: (VideoItem) -> Unit,
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(0) } // 0 = All, 1 = Videos, 2 = Shorts
    val filters = listOf("All", "Videos", "Shorts")

    val filtered = remember(videos, query, filter) {
        val q = query.trim()
        videos.filter { video ->
            val matchType = when (filter) {
                1 -> !video.looksShort()
                2 -> video.looksShort()
                else -> true
            }
            val matchQuery = q.isEmpty() ||
                video.title.contains(q, ignoreCase = true) ||
                video.channel.contains(q, ignoreCase = true)
            matchType && matchQuery
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .overlayTouchBlock()
            .statusBarsPadding(),
    ) {
        // Top bar (no delete button)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onDismiss) {
                Icon(
                    Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        // Large YouTube-style "History" title
        Text(
            I18n.t("history", "History"),
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )

        // Search watch history box
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(
                        "Search watch history",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 15.sp,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 15.sp,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = "Clear search",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(18.dp)
                        .clickable { query = "" },
                )
            }
        }

        // Filter chips: All / Videos / Shorts
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(filters.size) { index ->
                val selected = filter == index
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (selected) MaterialTheme.colorScheme.onSurface
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        )
                        .clickable { filter = index }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Text(
                        filters[index],
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (selected) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }

        // Compact YouTube-style list
        if (filtered.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    if (query.isBlank()) "Nothing watched yet." else "No matching videos.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp,
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 8.dp,
                    bottom = bottomPadding + 20.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(filtered, key = { "fh-" + it.id }) { video ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpen(video) },
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(width = 152.dp, height = 86.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                        ) {
                            AsyncImage(
                                model = video.thumbnail,
                                contentDescription = video.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            if (video.durationSec > 0) {
                                val mins = video.durationSec / 60
                                val secs = video.durationSec % 60
                                val label = if (mins >= 60) {
                                    "${mins / 60}:${(mins % 60).toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}"
                                } else {
                                    "$mins:${secs.toString().padStart(2, '0')}"
                                }
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(5.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.78f))
                                        .padding(horizontal = 5.dp, vertical = 1.dp),
                                ) {
                                    Text(
                                        label,
                                        color = androidx.compose.ui.graphics.Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                video.title,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (video.channel.isNotBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    video.channel,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                if (hasMore && query.isBlank()) {
                    item(key = "fh-more") {
                        LaunchedEffect(videos.size) { onLoadMore() }
                        Box(
                            Modifier.fillMaxWidth().padding(16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.primary,
                                strokeWidth = 3.dp,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
