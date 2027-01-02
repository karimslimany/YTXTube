package com.tensei.ytxtube

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Subscriptions
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Subscriptions
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    companion object {
        const val ACTION_PIP_AUDIO_ONLY = "com.tensei.ytxtube.PIP_AUDIO_ONLY"
        const val ACTION_PIP_NEXT = "com.tensei.ytxtube.PIP_NEXT"
        const val ACTION_PIP_PREVIOUS = "com.tensei.ytxtube.PIP_PREVIOUS"
        val YOUTUBE_URL_REGEX = YouTubeUrlRegex
        val VIDEO_ID_REGEX = VideoIdRegex
    }
    internal var audioOnlyFromPip = false
    private val pipAudioReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            when (intent?.action) {
                ACTION_PIP_NEXT -> playerHolder?.skipNext()
                ACTION_PIP_PREVIOUS -> playerHolder?.togglePlay()
                else -> {
                    // ReVanced-style: headphone under PiP -> close PiP, keep audio only.
                    audioOnlyFromPip = true
                    playerHolder?.setAudioOnly(true)
                    playerHolder?.controller?.play()
                    moveTaskToBack(true)
                }
            }
        }
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    internal var playerHolder: PlayerState? = null
    internal var shortsPlayerHolder: androidx.media3.exoplayer.ExoPlayer? = null
    internal var pipController: PipController? = null
    internal var intentHandler: ((Intent) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Pin the system-bar icon colours to the APP theme from the start.
        // The default edge-to-edge style follows the PHONE's night mode, so
        // on a light-system phone running the app in dark mode the window
        // style fights the theme and the status icons flip dark (invisible)
        // after events like returning from landscape video.
        val darkBars = when (ThemeSettings.mode) {
            "dark", "amoled" -> true
            "light" -> false
            else -> (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        }
        val barStyle = if (darkBars) {
            androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        } else {
            androidx.activity.SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            )
        }
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        RefreshRate.attach(this)
        enableHdrOutput()

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            val prefs = getSharedPreferences("app_flags", MODE_PRIVATE)
            if (!prefs.getBoolean("notif_asked", false)) {
                prefs.edit().putBoolean("notif_asked", true).apply()
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        // ContextCompat: the 3-arg Context.registerReceiver needs API 33
        // and crashed launch on Android 7-12 (minSdk 24).
        ContextCompat.registerReceiver(
            this,
            pipAudioReceiver,
            android.content.IntentFilter().apply {
                addAction(ACTION_PIP_AUDIO_ONLY)
                addAction(ACTION_PIP_NEXT)
                addAction(ACTION_PIP_PREVIOUS)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        setContent { YtxTubeTheme { YtxTubeApp() } }
    }

    override fun onResume() {
        super.onResume()
        RefreshRate.onResume()
        Downloads.onAppForeground()
        if (audioOnlyFromPip) {
            audioOnlyFromPip = false
            playerHolder?.setAudioOnly(false)
        }
    }

    override fun onDestroy() {
        RefreshRate.detach(this)
        runCatching { unregisterReceiver(pipAudioReceiver) }
        super.onDestroy()
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        // Any touch means the user is interacting: restore the panel's
        // full refresh rate at once (the playback cap re-applies after
        // an idle stretch, see RefreshRate).
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN ||
            event.actionMasked == android.view.MotionEvent.ACTION_MOVE
        ) {
            RefreshRate.onUserInteraction()
        }
        return super.dispatchTouchEvent(event)
    }

    // Shorts keep playing audio-only in the background (no PiP).

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val sp = shortsPlayerHolder
        if (sp != null && sp.isPlaying) return // Shorts: audio-only background, as before
        if (!PipSettings.enabled) return
        val pip = pipController ?: return
        if (!pip.supported) return
        val p = playerHolder
        if (p != null && p.isPlaying && !p.isMusicMode) {
            pip.enter(p.videoAspect.takeIf { it > 0 } ?: (16f / 9f))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intentHandler?.invoke(intent)
    }

    /**
     * HDR video only reaches the panel when the window opts into the HDR color mode.
     * Without this the compositor tone-maps 10-bit BT.2020 frames back to SDR.
     */
    private fun enableHdrOutput() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        runCatching {
            @Suppress("DEPRECATION")
            val disp = display ?: return
            if (disp.hdrCapabilities?.supportedHdrTypes?.isNotEmpty() == true) {
                window.colorMode = android.content.pm.ActivityInfo.COLOR_MODE_HDR
            }
        }
    }
}

// Five tabs (user request 2027-01-02): Home, Shorts, Subscriptions in
// the center, IPTV, You. No Downloads tab/row (top icon only) and no
// YTX Music tab/feature entry at all.
enum class Tab(val defaultLabel: String, val icon: ImageVector, val selectedIcon: ImageVector) {
    Home("Home", Icons.Outlined.Home, Icons.Rounded.Home),
    Shorts("Shorts", Icons.Outlined.PlayCircle, Icons.Rounded.PlayCircle),
    Subscriptions("Subscriptions", Icons.Outlined.Subscriptions, Icons.Rounded.Subscriptions),
    Iptv("IPTV", Icons.Outlined.LiveTv, Icons.Rounded.LiveTv),
    You("You", Icons.Outlined.AccountCircle, Icons.Rounded.AccountCircle);

    val label: String
        get() = when (this) {
            Home -> I18n.t("tab_home", defaultLabel)
            Shorts -> I18n.t("tab_shorts", defaultLabel)
            Subscriptions -> I18n.t("subscriptions", defaultLabel)
            Iptv -> defaultLabel
            You -> I18n.t("tab_you", defaultLabel)
        }
}


internal val NavHeight = 68.dp
private val NavLift = 12.dp
private val MiniWidth = 368.dp
private val MiniGap = 8.dp

@Composable
fun YtxTubeApp() {
    val c = MaterialTheme.colorScheme
    val player = rememberPlayerState()
    val scope = rememberCoroutineScope()
    val updateContext = androidx.compose.ui.platform.LocalContext.current
    val updateState = remember { UpdateState(scope) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(1400)
        updateState.check()
    }
    var updateFeedback by remember { mutableStateOf<String?>(null) }
    var updateFeedbackError by remember { mutableStateOf(false) }
    val search = remember { SearchState(scope) }
    val lib = remember { LibraryData(scope) }
    var signingIn by remember { mutableStateOf(false) }
    var openSettings by remember { mutableStateOf(false) }
    // Downloads is a screen opened from You (and download notices),
    // not a bottom-bar tab.
    var openDownloads by remember { mutableStateOf(false) }
    LaunchedEffect(updateState.message) {
        updateState.message?.let {
            // Manual check from Settings: result in its dialog, not a toast.
            if (openSettings) {
                updateFeedback = it
                updateFeedbackError = updateState.messageIsError
            } else {
                android.widget.Toast.makeText(updateContext, it, android.widget.Toast.LENGTH_LONG).show()
            }
            updateState.message = null
        }
    }
    var openPlaylist by remember { mutableStateOf<PlaylistRef?>(null) }
    var openChannel by remember { mutableStateOf<String?>(null) }
    var shortsEntry by remember { mutableStateOf<VideoItem?>(null) }
    var openAllSubscriptions by remember { mutableStateOf(false) }
    var openSearch by remember { mutableStateOf(false) }
    // Custom saver: the default rememberSaveable saver restored a saved
    // Tab.Shorts verbatim after process death, trapping the user back in
    // Shorts on reopen (the initializer guard never runs on restore).
    var tab by rememberSaveable(
        stateSaver = Saver<Tab, String>(save = { it.name }, restore = { restoredTab(it) }),
    ) {
        mutableStateOf(restoredTab(SessionStore.loadTab()))
    }
    var isShortsCommentsOpen by remember { mutableStateOf(false) }


    LaunchedEffect(tab) {
        SessionStore.saveTab(tab.name)
        if (tab == Tab.Shorts && player.isPlaying) player.togglePlay()
    }
    LaunchedEffect(ShortsSuggestionSettings.enabled) {
        if (!ShortsSuggestionSettings.enabled && tab == Tab.Shorts) tab = Tab.Home
    }
    LaunchedEffect(openSearch) { if (openSearch) search.reset() }

    var channelState by remember { mutableStateOf<ChannelState?>(null) }
    val playlistFeed = remember(openPlaylist?.id) { openPlaylist?.let { lib.playlistFeed(it.id) } }
    val appFlipRotation = remember { androidx.compose.animation.core.Animatable(0f) }
    val appContext = LocalContext.current

    // Warm the Shorts feed + the first few stream extractions in the
    // background so opening the Shorts tab is instant instead of waiting on
    // feed requests and per-Short extraction.
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(2_000)
        if (PowerSaver.active) return@LaunchedEffect
        runCatching {
            val page = InnerTube.shorts()
            if (page.videos.isNotEmpty()) {
                ShortsWarmCache.store(page)
                StreamCache.prefetchAll(page.videos.take(3).map { it.id })
            }
        }
    }
    // TV: a D-pad remote is dead until something holds focus, and focus is
    // lost whenever the focused screen leaves composition. Give the bottom
    // bar focus on every tab change so the remote always has a starting
    // point — from the bar, spatial navigation reaches search, cards, rows.
    val tvBarFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(tab) {
        if (TvMode.isTv) {
            kotlinx.coroutines.delay(80)
            runCatching { tvBarFocus.requestFocus() }
        }
    }
    val scrollToTop = remember { mutableStateMapOf<Tab, Int>() }
    val reduced = rememberReducedMotion()
    val morph = remember { PlayerMorph(scope) { expanded -> player.expanded = expanded } }
    var miniOffsetX by remember { mutableFloatStateOf(0f) }
    var miniOffsetY by remember { mutableFloatStateOf(0f) }
    var miniDragging by remember { mutableStateOf(false) }
    LaunchedEffect(player.current?.id) {
        miniOffsetX = 0f
        miniOffsetY = 0f
    }


    val pageBackdrop = rememberLayerBackdrop()
    val playerBackdrop = rememberLayerBackdrop()
    val glassBackdrop = rememberCombinedBackdrop(pageBackdrop, playerBackdrop)



    val rootView = LocalView.current
    DisposableEffect(player.isPlaying) {
        rootView.keepScreenOn = player.isPlaying
        onDispose { rootView.keepScreenOn = false }
    }




    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    LaunchedEffect(player.expanded) {
        if (player.expanded) {
            focusManager.clearFocus(force = true)
            keyboard?.hide()
        }
    }


    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    player.saveSession(force = true)
                    player.setBackground(true)
                }
                androidx.lifecycle.Lifecycle.Event.ON_START -> player.setBackground(false)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val stackBottom = navBottom.coerceAtLeast(8.dp) +
        if (WindowInsets.tappableElement.asPaddingValues().calculateBottomPadding() > 0.dp) 10.dp else 0.dp

    val navTop = stackBottom + NavLift + NavHeight
    var optionsFor by remember { mutableStateOf<VideoItem?>(null) }
    var downloadNotice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(downloadNotice) {
        if (downloadNotice != null) {
            kotlinx.coroutines.delay(4000)
            downloadNotice = null
        }
    }
    val hasMini = player.current != null

    val contentPadding = if (TvMode.isTv) {
        // TV navigates from a right-side rail instead of the bottom bar.
        PaddingValues(end = 92.dp, bottom = (if (hasMini) MiniHeight + MiniGap else 0.dp) + 24.dp)
    } else {
        PaddingValues(
            bottom = navTop + (if (hasMini) MiniHeight + MiniGap else 0.dp) + 16.dp,
        )
    }


    val activity = LocalContext.current as Activity
    val mainActivity = activity as? MainActivity
    val orientation = rememberOrientationController(activity)
    val playerOpen = player.current != null && player.expanded

    orientation.Bind(playerOpen && !AudioOnly.enabled && !player.isMusicMode)
    val pip = remember(activity) { PipController(activity as ComponentActivity) }

    SideEffect {
        mainActivity?.playerHolder = player
        mainActivity?.pipController = pip
    }

    val isVideoPlaying = player.isPlaying && !player.isMusicMode
    val isShortsPlaying = (tab == Tab.Shorts || shortsEntry != null) && mainActivity?.shortsPlayerHolder?.isPlaying == true

    LaunchedEffect(player.isPlaying) { pip.setPlaying(player.isPlaying) }
    LaunchedEffect(isVideoPlaying, isShortsPlaying, player.videoAspect) {
        if (isVideoPlaying && !isShortsPlaying) {
            pip.updateAutoPip(true, player.videoAspect.takeIf { it > 0 } ?: (16f / 9f))
        } else {
            pip.updateAutoPip(false)
        }
    }

    fun handleIntent(inIntent: Intent?) {
        val target = parseIncomingIntent(inIntent) ?: return
        // A deep link must win over whatever overlay is up: otherwise the
        // target opens behind Shorts/sign-in, or Shorts keep playing audio
        // underneath the linked video.
        signingIn = false
        openSettings = false
        openSearch = false
        if (target.playlistId != null) {
            shortsEntry = null
            player.expanded = false
            openPlaylist = PlaylistRef(target.playlistId, "Playlist", null, null)
            return
        }
        if (target.channelUrl != null) {
            shortsEntry = null
            player.expanded = false
            if (channelState?.url != target.channelUrl) channelState = ChannelState(target.channelUrl, scope)
            openChannel = target.channelUrl
            return
        }
        if (target.isShort) {
            // The Shorts entry renders under these overlays/sheets, so
            // they must go or the linked Short opens hidden behind them.
            openChannel = null
            openPlaylist = null
            openAllSubscriptions = false
            player.sheet = null
            optionsFor = null
            player.expanded = false
            shortsEntry = VideoItem(
                id = target.videoId,
                title = "",
                channel = "",
                channelUrl = null,
                thumbnail = "https://i.ytimg.com/vi/${target.videoId}/hqdefault.jpg",
                avatar = null,
                durationSec = 0L,
                views = 0L,
                uploaded = null,
            )
        } else {
            shortsEntry = null
            player.open(
                VideoItem(
                    id = target.videoId,
                    title = "",
                    channel = "",
                    channelUrl = null,
                    thumbnail = "https://i.ytimg.com/vi/${target.videoId}/hqdefault.jpg",
                    avatar = null,
                    durationSec = 0L,
                    views = 0L,
                    uploaded = null,
                )
            )
            player.expanded = true
        }
    }

    DisposableEffect(mainActivity) {
        mainActivity?.intentHandler = { handleIntent(it) }
        handleIntent(mainActivity?.intent)
        // Consume it: activity recreation / process-death restore must not
        // replay the original deep link and restart playback.
        mainActivity?.intent = Intent(Intent.ACTION_MAIN)
        onDispose { mainActivity?.intentHandler = null }
    }

    pip.Bind(onClosed = { if (mainActivity?.audioOnlyFromPip != true) player.controller?.pause() })
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val isTabletOrTv = TvMode.isTv || LocalConfiguration.current.smallestScreenWidthDp >= 600

    val fullscreenBeforePip = remember { mutableStateOf(false) }
    // Fixed-landscape devices (car head units, #50) cannot rotate to portrait,
    // so the automatic landscape fullscreen would instantly re-engage after
    // every exit and Minimize would look dead. Once the user leaves the
    // automatic fullscreen, suppress it until they ask for fullscreen again
    // or open another video.
    var autoFullscreenSuppressed by remember { mutableStateOf(false) }
    LaunchedEffect(player.current?.id) { autoFullscreenSuppressed = false }
    // TV: a video opens straight into the fullscreen player, like YouTube
    // TV. The inline expanded player never received D-pad focus on TV, so
    // opening a video from Home looked like nothing played.
    LaunchedEffect(player.current?.id, playerOpen) {
        if (TvMode.isTv && playerOpen && !player.isMusicMode) player.fullscreen = true
    }
    val showFullscreen = if (pip.active) fullscreenBeforePip.value
        else if (isTabletOrTv) (playerOpen && (player.fullscreen || player.portraitFullscreen) && !player.isMusicMode)
        else (playerOpen && ((landscape && !autoFullscreenSuppressed) || player.fullscreen || player.portraitFullscreen) && !player.isMusicMode)
    SideEffect { if (!pip.active) fullscreenBeforePip.value = showFullscreen }
    LaunchedEffect(showFullscreen) { player.fullscreen = showFullscreen }
    SystemBarsHidden(showFullscreen)

    fun exitFullscreen() {
        player.portraitFullscreen = false
        player.fullscreen = false
        // TV has no inline player page to fall back to — leaving the
        // fullscreen player closes it and returns to browsing.
        player.expanded = !TvMode.isTv
        if (landscape) autoFullscreenSuppressed = true
        orientation.exitFullscreen()
    }

    fun minimizeFromFullscreen() {
        // Minimize (#50): leave fullscreen AND collapse to the mini player so
        // the user can keep browsing while playback continues.
        player.portraitFullscreen = false
        player.fullscreen = false
        if (landscape) autoFullscreenSuppressed = true
        orientation.exitFullscreen()
        player.expanded = false
    }

    fun toggleFullscreen() {
        when {
            showFullscreen -> exitFullscreen()
            // A vertical video fills the portrait screen instead of being letterboxed in landscape.
            player.portraitVideo -> { autoFullscreenSuppressed = false; player.portraitFullscreen = true }
            isTabletOrTv -> { autoFullscreenSuppressed = false; player.fullscreen = true }
            else -> { autoFullscreenSuppressed = false; orientation.enterFullscreen() }
        }
    }

    BackHandler(enabled = showFullscreen) { exitFullscreen() }
    BackHandler(enabled = !showFullscreen && player.expanded) { player.expanded = false }
    BackHandler(enabled = !player.expanded && openSettings) { openSettings = false }
    BackHandler(enabled = !player.expanded && openDownloads) { openDownloads = false }
    BackHandler(enabled = !player.expanded && openAllSubscriptions && openChannel == null) { openAllSubscriptions = false }
    // Back from a tab goes Home — including Shorts. Entering PiP here
    // looked like exiting the app and reopening returned to the same
    // Short with no way out (user report 2027-01-01).
    BackHandler(enabled = !player.expanded && tab != Tab.Home && openPlaylist == null && openChannel == null && !openAllSubscriptions && !openSettings && !openDownloads && !openSearch && !signingIn && shortsEntry == null) {
        tab = Tab.Home
    }
    BackHandler(enabled = !player.expanded && openSearch) { openSearch = false }
    BackHandler(enabled = !player.expanded && openPlaylist != null) { openPlaylist = null }
    BackHandler(enabled = signingIn) { signingIn = false }
    BackHandler(enabled = !player.expanded && openChannel != null) { openChannel = null }

    BackHandler(enabled = shortsEntry != null && !signingIn) {
        mainActivity?.shortsPlayerHolder?.pause()
        shortsEntry = null
    }

    val canHandleRootBack = !player.expanded && !openSettings && !openDownloads && !openAllSubscriptions &&
        tab == Tab.Home && openPlaylist == null && openChannel == null &&
        !openSearch && !signingIn && !showFullscreen && shortsEntry == null
    BackHandler(enabled = canHandleRootBack) {
        if (isVideoPlaying && pip.supported) {
            val entered = pip.enter(player.videoAspect.takeIf { it > 0 } ?: (16f / 9f))
            if (!entered) {
                pip.updateAutoPip(false)
                activity.moveTaskToBack(true)
            }
        } else {
            pip.updateAutoPip(false)
            activity.moveTaskToBack(true)
        }
    }

    val density = LocalDensity.current



    LaunchedEffect(player.expanded, player.current?.id) {
        if (player.current == null) morph.progress.snapTo(0f) else morph.animateTo(player.expanded, reduced)
    }
    val showPlayer by remember {

        derivedStateOf { player.current != null && (player.expanded || morph.dragging || morph.progress.isRunning || morph.progress.value > 0f) }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(c.surface)) {

        val stageAspect = player.stageAspect
        val stageTopPx = with(density) {
            WindowInsets.statusBars.asPaddingValues().calculateTopPadding().toPx()
        }
        val isLiquidMini = player.isMusicMode || MiniPlayerSettings.useLiquidMiniPlayer
        val geometry = remember(constraints.maxWidth, constraints.maxHeight, stackBottom, density, stageAspect, stageTopPx, miniOffsetX, miniOffsetY, isLiquidMini) {
            with(density) {
                val w = constraints.maxWidth.toFloat()
                val h = constraints.maxHeight.toFloat()
                val miniBottom = h - (navTop + MiniGap).toPx()
                val side = StageSideGap.toPx()
                val stageTop = stageTopPx
                val stage = Rect(side, stageTop, w - side, stageTop + (w - 2 * side) / stageAspect)

                if (isLiquidMini) {
                    val miniW = minOf(w - 32.dp.toPx(), MiniWidth.toPx())
                    val miniLeft = (w - miniW) / 2f
                    val miniCard = Rect(miniLeft, miniBottom - MiniHeight.toPx(), miniLeft + miniW, miniBottom)
                    val thumb = Rect(
                        Offset(miniCard.left + MiniThumbStart.toPx(), miniCard.top + (MiniHeight - MiniThumbHeight).toPx() / 2f),
                        Size(MiniThumbWidth.toPx(), MiniThumbHeight.toPx()),
                    )
                    MorphGeometry(
                        screen = Size(w, h),
                        miniCard = miniCard,
                        miniThumb = thumb,
                        stage = stage,
                        miniRadius = MiniRadius.toPx(),
                        thumbRadius = MiniThumbRadius.toPx(),
                        stageRadius = StageRadius.toPx(),
                    )
                } else {
                    val cardWidth = 200.dp.toPx().coerceAtMost(w - 32.dp.toPx())
                    val cardHeight = cardWidth * 9f / 16f
                    val cardRight = w - 16.dp.toPx()
                    val baseCard = Rect(cardRight - cardWidth, miniBottom - cardHeight, cardRight, miniBottom)
                    val miniCard = baseCard.translate(miniOffsetX, miniOffsetY)
                    MorphGeometry(
                        screen = Size(w, h),
                        miniCard = miniCard,
                        miniThumb = miniCard,
                        stage = stage,
                        miniRadius = 12.dp.toPx(),
                        thumbRadius = 12.dp.toPx(),
                        stageRadius = StageRadius.toPx(),
                    )
                }
            }
        }
        SideEffect { morph.geometry = geometry }



        val sharedSurface = remember(player) {
            androidx.compose.runtime.movableContentOf { m: Modifier -> VideoSurface(player.controller, m) }
        }
        CompositionLocalProvider(
            LocalVideoSurface provides if (pip.active) NoVideoSurface else sharedSurface,
            LocalPictureInPicture provides pip,
            LocalVideoMenu provides { optionsFor = it },
            LocalOpenDownloads provides { openDownloads = true },
            LocalChannelOpener provides { url ->

                player.expanded = false
                if (channelState?.url != url) channelState = ChannelState(url, scope)
                openChannel = url
            },
        ) {
        var navHiddenByScroll by remember { mutableStateOf(false) }
        LaunchedEffect(tab, openSettings, openSearch, openChannel, openPlaylist, shortsEntry) {
            navHiddenByScroll = false
        }
        // Shorts is a full-screen vertical pager: its page swipes must
        // not hide the bottom nav (it stays visible over Shorts).
        val shortsActive by rememberUpdatedState(tab == Tab.Shorts || shortsEntry != null)
        val navScrollConnection = remember {
            object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
                override fun onPreScroll(
                    available: androidx.compose.ui.geometry.Offset,
                    source: androidx.compose.ui.input.nestedscroll.NestedScrollSource,
                ): androidx.compose.ui.geometry.Offset {
                    if (shortsActive) {
                        navHiddenByScroll = false
                        return androidx.compose.ui.geometry.Offset.Zero
                    }
                    if (available.y < -12f) navHiddenByScroll = true
                    else if (available.y > 12f) navHiddenByScroll = false
                    return androidx.compose.ui.geometry.Offset.Zero
                }
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .nestedScroll(navScrollConnection)
                .layerBackdrop(pageBackdrop)
                .background(c.surface)
                .graphicsLayer {
                    rotationY = appFlipRotation.value
                    cameraDistance = 16f
                }
        ) {
        AnimatedContent(
            targetState = tab,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = if (TvMode.isTv) 1280.dp else Dp.Unspecified)
                .fillMaxHeight(),
            transitionSpec = {
                // Shared-axis: content slides from the side of the tab
                // you came from (tab order direction), crossfading.
                // AnimatedContent keeps outgoing/incoming state alive
                // during the transition; feeds are not reloaded.
                val direction = if (targetState.ordinal >= initialState.ordinal) 1 else -1
                if (reduced) fadeIn(snap()) togetherWith fadeOut(snap())
                else (fadeIn(tween(Motion.PageEnterMs, easing = Motion.Emphasized)) +
                    slideInHorizontally(tween(Motion.PageRiseMs, easing = Motion.Emphasized)) { direction * (it / 14).coerceIn(24, 72) }) togetherWith
                    (fadeOut(tween(Motion.PageExitMs)) +
                        slideOutHorizontally(tween(Motion.PageRiseMs, easing = Motion.Emphasized)) { -direction * (it / 18).coerceIn(18, 56) })
            },
            label = "tabs",
        ) { t ->
            when (t) {
                Tab.Home -> HomeScreen(
                    lib, contentPadding, onOpen = player::open, onSearch = { openSearch = true },
                    onSignIn = { signingIn = true }, onAccount = { openSettings = true },
                    onOpenShorts = { item -> shortsEntry = item },
                    scrollToTop = scrollToTop[Tab.Home] ?: 0,
                    onOpenLibrary = { tab = Tab.You },
                    backEnabled = !player.expanded && !openSettings && !openSearch && !signingIn &&
                        !showFullscreen && !openAllSubscriptions && openChannel == null &&
                        openPlaylist == null && shortsEntry == null,
                )
                Tab.Shorts -> ShortsScreen(
                    onBack = { tab = Tab.Home },
                    onSignIn = { signingIn = true },
                    onSearch = { openSearch = true },
                    bottomInset = 0.dp,
                    active = openChannel == null && !openSearch && !openSettings && !player.expanded && !signingIn && shortsEntry == null,
                    onOpenChannel = { url ->
                        player.expanded = false
                        if (channelState?.url != url) channelState = ChannelState(url, scope)
                        openChannel = url
                    },
                    onCommentsOpenChange = { isShortsCommentsOpen = it },
                )
                Tab.Subscriptions -> SubscriptionsScreen(
                    lib, contentPadding, onOpen = player::open,
                    onSearch = { openSearch = true },
                    onSignIn = { signingIn = true }, onAccount = { openSettings = true },
                    scrollToTop = scrollToTop[Tab.Subscriptions] ?: 0,
                    onOpenAllSubscriptions = { openAllSubscriptions = true },
                )
                Tab.Iptv -> IptvScreen(
                    contentPadding,
                    onBack = { tab = Tab.Home },
                    onPlay = { channels, index -> player.openIptv(channels, index) },
                )
                Tab.You -> LibraryScreen(
                    lib, contentPadding, onOpen = player::open, onOpenPlaylist = { ref -> if (ref.id == "DL") openDownloads = true else openPlaylist = ref },
                    onOpenShorts = { shortsEntry = it },
                    onOpenChannel = { url ->
                        player.expanded = false
                        if (channelState?.url != url) channelState = ChannelState(url, scope)
                        openChannel = url
                    },
                    onOpenAllSubscriptions = { openAllSubscriptions = true },
                    onOpenDownloads = { openDownloads = true },
                    onSearch = { openSearch = true },
                    onSignIn = { signingIn = true }, onAccount = { openSettings = true },
                    scrollToTop = scrollToTop[Tab.You] ?: 0,
                )
            }
        }

        AnimatedVisibility(
            visible = openSearch,
            enter = if (reduced) fadeIn(snap()) else slideInHorizontally(tween(340, easing = Motion.Emphasized)) { it } + fadeIn(tween(120)),
            exit = if (reduced) fadeOut(snap()) else slideOutHorizontally(tween(300, easing = Motion.Emphasized)) { it } + fadeOut(tween(220)),
        ) {
            SearchScreen(
                search,
                contentPadding,
                onBack = { openSearch = false },
                onOpen = player::open,
                onOpenPlaylist = { ref -> openPlaylist = ref },
            )
        }


        AnimatedVisibility(
            visible = openPlaylist != null,
            enter = if (reduced) fadeIn(snap()) else slideInHorizontally(tween(340, easing = Motion.Emphasized)) { it } + fadeIn(tween(120)),
            exit = if (reduced) fadeOut(snap()) else slideOutHorizontally(tween(300, easing = Motion.Emphasized)) { it } + fadeOut(tween(220)),
        ) {
            val pl = openPlaylist
            val feed = playlistFeed
            if (pl != null && feed != null) {
                PlaylistScreen(
                    pl, feed, contentPadding,
                    onBack = { openPlaylist = null },
                    onOpen = { video ->
                        player.open(video)
                    },
                    channelAvatarSeed = lib.channels.associate { it.id to it.avatar },
                )
            }
        }


        AnimatedVisibility(
            visible = openAllSubscriptions,
            enter = if (reduced) fadeIn(snap()) else slideInHorizontally(tween(340, easing = Motion.Emphasized)) { it } + fadeIn(tween(120)),
            exit = if (reduced) fadeOut(snap()) else slideOutHorizontally(tween(300, easing = Motion.Emphasized)) { it } + fadeOut(tween(220)),
        ) {
            AllSubscriptionsScreen(
                channels = lib.channels,
                contentPadding = contentPadding,
                onBack = { openAllSubscriptions = false },
            )
        }


        AnimatedVisibility(
            visible = openChannel != null,
            enter = if (reduced) fadeIn(snap()) else slideInHorizontally(tween(340, easing = Motion.Emphasized)) { it } + fadeIn(tween(120)),
            exit = if (reduced) fadeOut(snap()) else slideOutHorizontally(tween(300, easing = Motion.Emphasized)) { it } + fadeOut(tween(220)),
        ) {
            channelState?.let { ch ->
                ChannelScreen(
                    ch,
                    contentPadding,
                    onBack = { openChannel = null },
                    onOpen = player::open,
                    onOpenShort = { video ->
                        player.expanded = false
                        shortsEntry = video
                    },
                    onMessage = { player.actionMessage = it },
                )
            }
        }


        AnimatedVisibility(
            visible = openSettings,
            enter = if (reduced) fadeIn(snap()) else slideInHorizontally(tween(340, easing = Motion.Emphasized)) { it } + fadeIn(tween(120)),
            exit = if (reduced) fadeOut(snap()) else slideOutHorizontally(tween(300, easing = Motion.Emphasized)) { it } + fadeOut(tween(220)),
        ) {
            SettingsScreen(
                onBack = { openSettings = false },
                onSignIn = { signingIn = true },
                onSignedOut = { lib.reset(); lib.home.refresh(); player.refreshAccountState() },
                onAccountSwitched = {
                    scope.launch {
                        appFlipRotation.animateTo(90f, tween(240, easing = androidx.compose.animation.core.FastOutLinearInEasing))
                        lib.reset()
                        lib.home.refresh()
                        player.refreshAccountState()
                        appFlipRotation.snapTo(-90f)
                        appFlipRotation.animateTo(0f, tween(300, easing = androidx.compose.animation.core.LinearOutSlowInEasing))
                    }
                },
                contentPadding = PaddingValues(bottom = navBottom),
                onCheckUpdate = { updateState.check(manual = true) },
                updateChecking = updateState.checking,
                updateFeedback = updateFeedback,
                updateFeedbackError = updateFeedbackError,
                onUpdateFeedbackDismiss = { updateFeedback = null },
            )
        }


        AnimatedVisibility(
            visible = openDownloads,
            enter = if (reduced) fadeIn(snap()) else slideInHorizontally(tween(340, easing = Motion.Emphasized)) { it } + fadeIn(tween(120)),
            exit = if (reduced) fadeOut(snap()) else slideOutHorizontally(tween(300, easing = Motion.Emphasized)) { it } + fadeOut(tween(220)),
        ) {
            Box(Modifier.fillMaxSize().background(c.surface).overlayTouchBlock()) {
                DownloadsScreen(
                    contentPadding,
                    onOpen = player::open,
                    onBrowse = { openDownloads = false; tab = Tab.Home },
                    onSearch = { openSearch = true },
                    onAccount = { openSettings = true },
                )
            }
        }


        BottomGestureGuard(Modifier.align(Alignment.BottomCenter))
        if (updateState.visible) UpdateOverlay(updateState, pageBackdrop)

        }

        if (hasMini && !openSettings && tab != Tab.Shorts && shortsEntry == null) {
            val dismiss = remember { androidx.compose.animation.core.Animatable(0f) }
            LaunchedEffect(player.current?.id) { dismiss.snapTo(0f) }
            val dismissDistance = with(density) { 56.dp.toPx() }

            if (player.isMusicMode || MiniPlayerSettings.useLiquidMiniPlayer) {
                LiquidMiniPlayer(
                    player,
                    onExpand = { player.expanded = true },
                    showVideo = !showPlayer && !showFullscreen,
                    backdrop = pageBackdrop,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 0.dp, end = 0.dp, bottom = navTop)
                        .widthIn(max = MiniWidth)
                        .graphicsLayer {
                            translationY = dismiss.value
                            alpha = (if (showPlayer) 0f else 1f) * (1f - (dismiss.value / (dismissDistance * 1.6f)).coerceIn(0f, 1f))
                        }
                        .draggable(
                            state = rememberDraggableState { delta ->
                                if (morph.progress.value <= 0f && (delta > 0f || dismiss.value > 0f)) {
                                    scope.launch { dismiss.snapTo((dismiss.value + delta).coerceAtLeast(0f)) }
                                } else {
                                    morph.dragBy(delta)
                                }
                            },
                            orientation = Orientation.Vertical,
                            onDragStopped = { velocity ->
                                if (dismiss.value > 0f) {
                                    if (dismiss.value > dismissDistance || velocity > 800f) {
                                        scope.launch {
                                            if (!reduced) dismiss.animateTo(dismissDistance * 2.2f, androidx.compose.animation.core.spring(dampingRatio = 0.9f, stiffness = 300f))
                                            player.close()
                                        }
                                    } else {
                                        scope.launch { dismiss.animateTo(0f, androidx.compose.animation.core.spring(dampingRatio = 0.85f, stiffness = 350f)) }
                                    }
                                } else {
                                    morph.settle(velocity, reduced)
                                }
                            },
                        ),
                )
            } else {
                val cardWidthPx = with(density) { 200.dp.toPx() }
                val screenW = constraints.maxWidth.toFloat()
                val screenH = constraints.maxHeight.toFloat()
                val floatX = remember { androidx.compose.animation.core.Animatable(0f) }
                val floatY = remember { androidx.compose.animation.core.Animatable(0f) }
                var floatDragging by remember { mutableStateOf(false) }
                MiniPlayer(
                    state = player,
                    onExpand = { player.expanded = true },
                    showVideo = !showPlayer && !showFullscreen,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        
                        .padding(start = 16.dp, end = 16.dp, bottom = navTop + MiniGap)
                        .widthIn(max = 200.dp)
                        .offset { IntOffset(if (floatDragging) 0 else floatX.value.roundToInt(), if (floatDragging) 0 else floatY.value.roundToInt()) }
                        .pointerInput(screenW, screenH) {
                            val tracker = androidx.compose.ui.input.pointer.util.VelocityTracker()
                            detectDragGestures(
                                onDragStart = { floatDragging = true; tracker.resetTracking() },
                                onDragEnd = {
                                    floatDragging = false
                                    val velocity = tracker.calculateVelocity()
                                    val minX = -(screenW - cardWidthPx - 32.dp.toPx())
                                    val targetX = if (floatX.value + velocity.x * 0.12f < minX / 2f) minX else 0f
                                    scope.launch {
                                        floatX.animateTo(targetX, androidx.compose.animation.core.spring(dampingRatio = 0.85f, stiffness = 260f), velocity.x)
                                    }
                                },
                                onDragCancel = { floatDragging = false },
                            ) { change, dragAmount ->
                                change.consume()
                                tracker.addPosition(change.uptimeMillis, change.position)
                                val minX = -(screenW - cardWidthPx - 32.dp.toPx())
                                val minY = -(screenH - 300.dp.toPx())
                                scope.launch {
                                    floatX.snapTo((floatX.value + dragAmount.x).coerceIn(minX, 0f))
                                    floatY.snapTo((floatY.value + dragAmount.y).coerceIn(minY, 0f))
                                }
                            }
                        }
                        .graphicsLayer {
                            translationX = if (floatDragging) floatX.value else 0f
                            translationY = (if (floatDragging) floatY.value else 0f) + dismiss.value
                            scaleX = if (floatDragging) 0.96f else 1f
                            scaleY = if (floatDragging) 0.96f else 1f
                            shadowElevation = if (floatDragging) 24f else 8f
                            alpha = (if (showPlayer) 0f else 1f) * (1f - (dismiss.value / (dismissDistance * 1.6f)).coerceIn(0f, 1f))
                        },
                )
            }
        }

        val selectTab: (Tab) -> Unit = { selected ->
            when {
                selected == tab && openSearch -> openSearch = false
                selected == tab && openChannel != null -> openChannel = null
                selected == tab && openPlaylist != null -> openPlaylist = null
                selected == tab && openAllSubscriptions -> openAllSubscriptions = false
                selected == tab -> scrollToTop[selected] = (scrollToTop[selected] ?: 0) + 1
                else -> {
                    openPlaylist = null
                    openChannel = null
                    openAllSubscriptions = false
                    openSearch = false
                    openDownloads = false
                    tab = selected
                }
            }
        }


        val isTablet = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 840
        // Shorts is immersive: the app bottom bar stays hidden there
        // (user report 2027-01-01 — it was always visible and covered
        // the seek bar). Back returns to Home; tablet/TV side rails
        // are not bottom bars and stay for navigation.
        val showNavRail = !openSettings && !openDownloads && shortsEntry == null && !pip.active && !navHiddenByScroll
        val showBottomBar = showNavRail && tab != Tab.Shorts
        // YouTube tablet layout: left navigation rail instead of bottom bar.
        if (isTablet && showNavRail) {
            val c = MaterialTheme.colorScheme
            Column(
                Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxHeight()
                    .width(76.dp)
                    .background(c.surface)
                    .padding(vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Tab.entries.filter { it != Tab.Shorts || ShortsSuggestionSettings.enabled }.forEach { t ->
                    val active = t == tab
                    val railColor by animateColorAsState(
                        if (active) Color(0xFFFF0033) else Color.Transparent,
                        animationSpec = if (reduced) snap() else tween(220),
                        label = "railTabColor",
                    )
                    Column(
                        Modifier
                            .width(64.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(railColor)
                            .selectable(selected = active, role = Role.Tab) { selectTab(t) }
                            .padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (t == Tab.You && Account.profile != null) {
                            ChannelAvatar(Account.profile!!.avatar, Account.profile!!.name, size = 26)
                        } else Icon(
                            if (active) t.selectedIcon else t.icon,
                            contentDescription = t.label,
                            tint = if (active) Color.White else c.onSurfaceVariant,
                            modifier = Modifier.size(26.dp),
                        )
                        Text(
                            t.label,
                            fontSize = 10.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            color = if (active) Color.White else c.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        // TV gets a YouTube-TV-style side rail (right edge) instead of the
        // bottom bar; phones/tablets keep the liquid bottom bar as-is.
        if (TvMode.isTv && showNavRail) {
            val railTabs = Tab.entries.filter { it != Tab.Shorts || ShortsSuggestionSettings.enabled }
            TvSideRail(
                tabs = railTabs,
                selected = tab,
                focusRequester = tvBarFocus,
                onSelect = { selectTab(it) },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 10.dp),
            )
        }
        AnimatedVisibility(
            visible = showBottomBar && !TvMode.isTv && !isTablet,
            enter = if (reduced) fadeIn(snap()) else slideInVertically(tween(260, easing = Motion.Emphasized)) { it } + fadeIn(tween(160)),
            exit = if (reduced) fadeOut(snap()) else slideOutVertically(tween(200, easing = Motion.Emphasized)) { it } + fadeOut(tween(140)),
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
        ) {
            NavPill(selected = tab, onSelect = { selectTab(it) }, modifier = Modifier.fillMaxWidth())
        }



        shortsEntry?.let { entry ->
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                ShortsScreen(
                    onBack = { shortsEntry = null },
                    onSignIn = { signingIn = true },
                    onSearch = { openSearch = true },
                    bottomInset = 0.dp,
                    startItem = entry,
                    active = openChannel == null && !openSearch && !player.expanded && !signingIn,
                    onOpenChannel = { url ->
                        shortsEntry = null
                        player.expanded = false
                        if (channelState?.url != url) channelState = ChannelState(url, scope)
                        openChannel = url
                    },
                )
            }
        }

        if (showFullscreen) {
            Box(Modifier.fillMaxSize().layerBackdrop(playerBackdrop)) {
                FullscreenPlayer(player, onExit = { exitFullscreen() }, onMinimize = { minimizeFromFullscreen() })
            }
        } else if (showPlayer) {
            Box(Modifier.fillMaxSize().layerBackdrop(playerBackdrop)) {
                PlayerScreen(
                    player, morph,
                    onOpen = player::open,
                    onCollapse = { player.expanded = false },
                    onFullscreen = { toggleFullscreen() },
                    onSignIn = { signingIn = true },
                )
            }
        }

        if (signingIn) {
            SignInScreen(
                onDone = {
                    signingIn = false
                    lib.reset()
                                        lib.home.refresh()
                    lib.loadChannels()
                    player.refreshAccountState()
                },
                onCancel = { signingIn = false },
            )
        }

        when (player.sheet) {
            PlayerSheet.Quality -> QualitySheet(player, onDismiss = { player.sheet = null })
            PlayerSheet.Subtitles -> SubtitlesSheet(player, onDismiss = { player.sheet = null })
            PlayerSheet.Settings -> Unit
            PlayerSheet.Comments -> Unit
            PlayerSheet.Queue -> QueueSheet(player, onDismiss = { player.sheet = null })
            PlayerSheet.Speed -> Unit
            PlayerSheet.Audio -> Unit
            null -> Unit
        }

        AnimatedVisibility(
            visible = player.sheet == PlayerSheet.Settings,
            enter = fadeIn(tween(180, easing = Motion.Emphasized)),
            exit = fadeOut(tween(150)),
        ) {
            PlayerSettingsSheet(player, glassBackdrop, onDismiss = { player.sheet = null })
        }

        AnimatedVisibility(
            visible = player.sheet == PlayerSheet.Speed,
            enter = fadeIn(tween(180, easing = Motion.Emphasized)),
            exit = fadeOut(tween(150)),
        ) {
            SpeedSheet(player, glassBackdrop, onDismiss = { player.sheet = null })
        }

        AnimatedVisibility(
            visible = player.sheet == PlayerSheet.Audio,
            enter = fadeIn(tween(180, easing = Motion.Emphasized)),
            exit = fadeOut(tween(150)),
        ) {
            AudioTrackSheet(player, glassBackdrop, onDismiss = { player.sheet = null })
        }



        player.downloadFor?.let { video ->
            DownloadQualitySheet(
                video = video,
                onDownloadStarted = { msg -> downloadNotice = msg },
                onDismiss = { player.downloadFor = null },
            )
        }

        AnimatedVisibility(
            visible = downloadNotice != null,
            enter = slideInVertically(tween(280, easing = Motion.Emphasized)) { it } + fadeIn(),
            exit = slideOutVertically(tween(200, easing = Motion.Emphasized)) { it } + fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = navTop + (if (hasMini) MiniHeight + MiniGap else 0.dp) + 12.dp)
                .padding(horizontal = 20.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = c.surfaceContainerHighest,
                tonalElevation = 6.dp,
                shadowElevation = 8.dp,
                modifier = Modifier.widthIn(max = 420.dp),
            ) {
                Row(
                    modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Rounded.Download,
                        contentDescription = null,
                        tint = c.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        downloadNotice.orEmpty(),
                        color = c.onSurface,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    TextButton(
                        onClick = {
                            openDownloads = true
                            downloadNotice = null
                            if (showPlayer) player.expanded = false
                        },
                    ) {
                        Text("VIEW", fontWeight = FontWeight.Bold, color = c.primary, fontSize = 13.sp)
                    }
                }
            }
        }
        optionsFor?.let { video -> VideoOptionsSheet(video, player, onDismiss = { optionsFor = null }) }

        if (!showPlayer) {
            QueueMessage(player, Modifier.align(Alignment.BottomCenter).padding(bottom = navTop + (if (hasMini) MiniHeight + MiniGap else 0.dp) + 12.dp))
        }


        if (pip.active) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                sharedSurface(Modifier.fillMaxSize().aspectFit(player.videoAspect))
            }
        }

        }
    }
}
