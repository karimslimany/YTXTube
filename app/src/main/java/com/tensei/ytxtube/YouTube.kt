package com.tensei.ytxtube

import android.content.Context
import android.media.MediaCodecList
import android.os.Build
import android.util.LruCache
import android.content.SharedPreferences
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.text.HtmlCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.kiosk.KioskInfo
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Description
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.SubtitlesStream
import org.schabi.newpipe.extractor.stream.VideoStream
import org.schabi.newpipe.extractor.localization.DateWrapper
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import kotlin.math.abs

@Immutable
data class VideoItem(
    val id: String,
    val title: String,
    val channel: String,
    val channelUrl: String?,
    val thumbnail: String?,
    val avatar: String?,
    val durationSec: Long,
    val views: Long,
    val uploaded: String?,

    val localUri: String? = null,
    val isLive: Boolean = false,
    /** True for Shorts (set by the Shorts parsers); Library splits history on it. */
    val isShort: Boolean = false,
    /** IPTV only: #EXTVLCOPT headers the stream expects, if any. */
    val iptvUserAgent: String? = null,
    val iptvReferrer: String? = null,
)

/** A Short for display purposes: flagged, or short enough to only be one. */
fun VideoItem.looksShort(): Boolean = isShort || durationSec in 1..61


fun VideoItem.channelId(): String? =
    channelUrl?.substringAfter("/channel/", "")?.substringBefore('?')?.takeIf { it.startsWith("UC") && it.length > 2 }

fun VideoItem.fromChannel(ref: ChannelRef): Boolean =
    channelId() == ref.id || channel.equals(ref.name, ignoreCase = true)


fun VideoItem.feedAvatar(): String? =
    avatar?.let(::normalizeChannelAvatarUrl)
        ?: channelId()?.let { ChannelAvatars.known[it] }

@Immutable
data class CommunityPost(
    val id: String,
    val author: String,
    val avatar: String?,
    val text: String,
    val image: String?,
    val published: String?,
    val likes: String?,
    val comments: String? = null,
    val detailId: String? = null,
    val detailParams: String? = null,
    /** Server-side vote state from the renderer (voteStatus / isToggled). */
    val voteStatus: LikeStatus = LikeStatus.None,
    /** Serialized likeEndpoint target from the renderer, when supplied. */
    val likeTarget: String? = null,
    val likeParams: String? = null,
    val dislikeParams: String? = null,
    val removeLikeParams: String? = null,
    /** Author channel id (UC…) from authorEndpoint, for opening the channel. */
    val channelId: String? = null,
    /** clickTrackingParams from each toggle's serviceEndpoint wrapper. */
    val likeClickTracking: String? = null,
    val dislikeClickTracking: String? = null,
    val removeClickTracking: String? = null,
    /** performCommentActionEndpoint action per vote, when the toggle
     *  carries that endpoint instead of / in addition to likeEndpoint. */
    val likeAction: String? = null,
    val dislikeAction: String? = null,
    val removeAction: String? = null,
    /** feedbackEndpoint token per vote, when the toggle carries one. */
    val likeFeedbackToken: String? = null,
    val dislikeFeedbackToken: String? = null,
    val removeFeedbackToken: String? = null,
    /** All real post images (backstage/multi), largest thumbnail each;
     *  empty for video/poll attachments, which are not openable photos. */
    val images: List<String> = emptyList(),
)

@Immutable
data class CommunityPage(
    val posts: List<CommunityPost>,
    val next: String?,
)

@Immutable
data class VideoDetails(
    val item: VideoItem,
    val description: String,
    val likes: Long,
    val dislikes: Long = -1L,
    val subscribers: Long,
    val related: List<VideoItem>,
    val playable: Boolean,

    val quality: String?,

    val qualities: List<Int>,

    val hdrQualities: List<Int> = emptyList(),

    val aspect: Float? = null,
)

@Immutable
data class ChannelDetails(
    val url: String,
    val id: String,
    val name: String,
    val avatar: String?,
    val banner: String?,
    val subscribers: Long,

    val videoCount: Long = -1,

    val handle: String? = null,
    val verified: Boolean = false,
    val description: String,
    val videosTab: ListLinkHandler?,
    val liveTab: ListLinkHandler? = null,
)

fun ChannelDetails.withHeader(header: ChannelHeaderMeta): ChannelDetails = copy(
    handle = header.handle ?: handle,
    subscribers = if (header.subscribers > 0) header.subscribers else subscribers,
    videoCount = if (header.videoCount > 0) header.videoCount else videoCount,
    verified = header.verified || verified,
)

@Immutable
data class Comment(
    val id: String,

    val author: String,

    val channelId: String?,

    val name: String? = null,
    val avatar: String?,
    val text: String,
    val likes: Int,
    val ago: String?,
    val pinned: Boolean,
    val hearted: Boolean,
    val replyCount: Int,

    val repliesToken: String?,

    val liked: Boolean = false,
)

@Immutable
data class CommentsPage(val comments: List<Comment>, val total: Int, val disabled: Boolean, val next: String?)



/** Feature toggles in YouTube's search-filter dialog, with the protobuf
 *  field number each occupies inside the `sp` filters message. Field
 *  numbers verified against YouTube's own single-filter codes
 *  (Live EgJAAQ==, 4K EgJwAQ==, HD EgIgAQ==, Subtitles EgIoAQ==,
 *  Creative Commons EgIwAQ==, 360 EgJ4AQ==, VR180 EgPQAQE=, 3D EgI4AQ==,
 *  HDR EgPIAQE=, Location EgO4AQE=, Purchased EgJIAQ==). */
enum class SearchFeature(val field: Int, val label: String) {
    Live(8, "Live"),
    FourK(14, "4K"),
    Hd(4, "HD"),
    Subtitles(5, "Subtitles/CC"),
    CreativeCommons(6, "Creative Commons"),
    ThreeSixty(15, "360\u00B0"),
    Vr180(26, "VR180"),
    ThreeD(7, "3D"),
    Hdr(25, "HDR"),
    Location(23, "Location"),
    Purchased(9, "Purchased"),
}

/** YouTube search filters, encoded into the Innertube `params` (`sp`)
 *  protobuf. Defaults are YouTube's unfiltered search. */
@Immutable
data class SearchFilters(
    val sort: Int = 0,       // 0 relevance, 1 rating, 2 upload date, 3 view count
    val uploadDate: Int = 0, // 0 any, 1 hour, 2 today, 3 week, 4 month, 5 year
    val type: Int = 0,       // 0 all, 1 video, 2 channel, 3 playlist
    val duration: Int = 0,   // 0 any, 1 under 4 min, 2 over 20 min, 3 4-20 min
    val features: Set<SearchFeature> = emptySet(),
) {
    val isDefault: Boolean get() = this == SearchFilters()

    /** Number of non-default choices, for the Filters button badge. */
    val activeCount: Int
        get() = (if (sort != 0) 1 else 0) + (if (uploadDate != 0) 1 else 0) +
            (if (type != 0) 1 else 0) + (if (duration != 0) 1 else 0) + features.size
}

/**
 * Builds the protobuf `sp` value YouTube expects for [filters], or ""
 * for the default (unfiltered) search so no `params` is sent at all.
 *
 * Wire format (verified by decoding YouTube's own codes, e.g.
 * sort-by-views+video CAMSAhAB, channel EgIQAg==, today+video EgQIAhAB,
 * under-4-min+video EgQQARgB):
 *   outer:   field 1 = sort, field 2 = filters message
 *   filters: field 1 = uploadDate, field 2 = type, field 3 = duration,
 *            feature booleans at their [SearchFeature.field] numbers.
 * Fields at their default value are omitted, per protobuf convention,
 * so any combination encodes the same way YouTube's dialog does.
 */
internal fun searchParams(filters: SearchFilters): String {
    if (filters.isDefault) return ""
    val inner = mutableListOf<Byte>()
    fun varintField(bytes: MutableList<Byte>, num: Int, value: Int) {
        var tag = num shl 3
        while (true) {
            val b = tag and 0x7F
            tag = tag ushr 7
            if (tag == 0) { bytes.add(b.toByte()); break }
            bytes.add((b or 0x80).toByte())
        }
        var v = value
        while (true) {
            val b = v and 0x7F
            v = v ushr 7
            if (v == 0) { bytes.add(b.toByte()); break }
            bytes.add((b or 0x80).toByte())
        }
    }
    if (filters.uploadDate != 0) varintField(inner, 1, filters.uploadDate)
    if (filters.type != 0) varintField(inner, 2, filters.type)
    if (filters.duration != 0) varintField(inner, 3, filters.duration)
    filters.features.sortedBy { it.field }.forEach { varintField(inner, it.field, 1) }
    val out = mutableListOf<Byte>()
    if (filters.sort != 0) varintField(out, 1, filters.sort)
    if (inner.isNotEmpty()) {
        out.add(0x12)
        // Length prefix as varint (inner is far below 128 bytes today,
        // but encode it properly anyway).
        var len = inner.size
        while (true) {
            val b = len and 0x7F
            len = len ushr 7
            if (len == 0) { out.add(b.toByte()); break }
            out.add((b or 0x80).toByte())
        }
        out.addAll(inner)
    }
    return base64Encode(out.toByteArray())
}

/** Standard base64 with padding; pure Kotlin so the encoder is unit-testable. */
internal fun base64Encode(bytes: ByteArray): String {
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    val sb = StringBuilder((bytes.size + 2) / 3 * 4)
    var i = 0
    while (i < bytes.size) {
        val b0 = bytes[i].toInt() and 0xFF
        val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else 0
        val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else 0
        sb.append(alphabet[b0 ushr 2])
        sb.append(alphabet[((b0 and 0x3) shl 4) or (b1 ushr 4)])
        sb.append(if (i + 1 < bytes.size) alphabet[((b1 and 0xF) shl 2) or (b2 ushr 6)] else '=')
        sb.append(if (i + 2 < bytes.size) alphabet[b2 and 0x3F] else '=')
        i += 3
    }
    return sb.toString()
}

object YouTube {
    private val service get() = ServiceList.YouTube

    fun watchUrl(id: String) = "https://www.youtube.com/watch?v=$id"

    








    suspend fun trending(next: String? = null): FeedPage = withContext(Dispatchers.IO) {


        val extractor = service.kioskList.getExtractorById("Trending", null)
        val items: List<StreamInfoItem>
        val nextPage: String?
        if (next == null) {
            val info = KioskInfo.getInfo(service, extractor.url)
            items = info.relatedItems.filterIsInstance<StreamInfoItem>()
            nextPage = if (info.hasNextPage()) info.nextPage.url else null
        } else {
            val more = KioskInfo.getMoreItems(service, extractor.url, Page(next))
            items = more.items.filterIsInstance<StreamInfoItem>()
            nextPage = more.nextPage?.url
        }


        val videos = items.mapNotNull { it.toVideoItem() }.filter { !it.isLive }
        FeedPage(videos, nextPage)
    }

    /**
     * One page of search results (videos, channels, playlists) with
     * YouTube's own filters applied server-side via the `sp` params.
     * [continuation] is the opaque token from the previous page; it
     * already encodes the query + filters, so pagination keeps them.
     */
    suspend fun searchEntries(
        query: String,
        filters: SearchFilters = SearchFilters(),
        continuation: String? = null,
    ): SearchPage = withContext(Dispatchers.IO) {
        val body = org.json.JSONObject()
        if (continuation != null) {
            body.put("continuation", continuation)
        } else {
            body.put("query", query)
            searchParams(filters).takeIf { it.isNotEmpty() }?.let { body.put("params", it) }
        }
        InnerTube.parseSearch(InnerTube.postAny("search", body))
    }

    suspend fun search(query: String, filters: SearchFilters = SearchFilters()): List<VideoItem> =
        withContext(Dispatchers.IO) {
            val page = runCatchingCancellable { searchEntries(query, filters) }
            val videos = page.getOrNull()?.entries?.mapNotNull { it.video }.orEmpty()
            if (videos.isNotEmpty() || !filters.isDefault) {
                // Filtered searches never silently fall back to unfiltered
                // results: an empty page means "nothing matched", and a
                // failure surfaces as an error the user can retry.
                page.getOrThrow()
                return@withContext videos
            }
            // Unfiltered only: NewPipe fallback if Innertube came back
            // empty/failed (keeps Shorts-topic and music searches alive).
            val handler = service.searchQHFactory.fromQuery(query, listOf(YoutubeSearchQueryHandlerFactory.VIDEOS), "")
            SearchInfo.getInfo(service, handler).relatedItems
                .filterIsInstance<StreamInfoItem>()
                .mapNotNull { it.toVideoItem() }
        }

    suspend fun searchPage(query: String, pageUrl: String? = null, liveOnly: Boolean = false): FeedPage = withContext(Dispatchers.IO) {
        // pageUrl is now an Innertube continuation token (opaque to callers).
        val filters = if (liveOnly) SearchFilters(features = setOf(SearchFeature.Live)) else SearchFilters()
        val page = searchEntries(query, filters, continuation = pageUrl?.takeIf { it.isNotBlank() })
        val items = page.entries.mapNotNull { it.video }.filter { it.isLive == liveOnly }
        FeedPage(items, page.next)
    }

    suspend fun searchSuggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) emptyList()
        else service.suggestionExtractor.suggestionList(q)
    }

    suspend fun details(id: String): VideoDetails = withContext(Dispatchers.IO) {
        if (QualityPreference.hdrEnabled) HdrFormats.prefetch(id)
        val info = StreamCache.getOrLoad(id)
        if (QualityPreference.hdrEnabled) HdrFormats.install(id, info)
        val picked = StreamSelection.pick(info)
        val isLive = info.streamType == StreamType.LIVE_STREAM
        VideoDetails(
            item = VideoItem(
                id = id,
                title = info.name,
                channel = info.uploaderName.orEmpty(),
                channelUrl = info.uploaderUrl,
                thumbnail = sharpenFeedThumbnail(info.thumbnails.bestUrl(), id),
                avatar = info.uploaderAvatars.bestUrl(targetWidth = 96),
                durationSec = if (isLive) 0L else info.duration,
                views = info.viewCount,
                uploaded = if (isLive) "Live" else uploadedText(info.textualUploadDate, info.uploadDate),
                isLive = isLive,
            ),
            description = info.description?.let { d ->
                if (d.type == Description.Type.HTML) HtmlCompat.fromHtml(d.content, HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim()
                else d.content.trim()
            }.orEmpty(),
            likes = info.likeCount,
            subscribers = info.uploaderSubscriberCount,
            // Extractor related only: the /next fallback (up to 7 rounds)
            // used to block playback start. Callers merge fallbackRelated()
            // asynchronously when this list is thin (<80).
            related = mergeRelated(
                info.relatedItems.filterIsInstance<StreamInfoItem>().mapNotNull { it.toVideoItem() },
                emptyList(), id,
            ),
            playable = picked.isPlayable,
            quality = picked.playedHeight?.let { "${it}p${if (picked.hdr) " HDR" else ""}" }
                ?: if (isLive) "Live" else null,
            qualities = StreamSelection.heights(info),
            hdrQualities = StreamSelection.hdrHeights(info),
            aspect = (if (picked.usesSeparate) picked.video else picked.muxed)
                ?.takeIf { it.width > 0 && it.height > 0 }?.let { it.width.toFloat() / it.height },
        )
    }

    /** Related fallback via /next continuations; call off the playback path. */
    suspend fun fallbackRelated(id: String, title: String): List<VideoItem> =
        withContext(Dispatchers.IO) { fetchFallbackRelated(id, title) }

    private suspend fun fetchFallbackRelated(id: String, title: String): List<VideoItem> {
        val parsed = runCatching {
            val next = InnerTube.postAny("next", org.json.JSONObject().put("videoId", id))
            // Current WEB /next returns lockupViewModel items, not the old
            // compactVideoRenderer; parseFeed already understands both.
            val fromFeed = InnerTube.parseFeed(next, includeShorts = false).videos
                .filter { it.id != id }.toMutableList()
            // Follow the secondary-results continuation for a full list.
            var token: String? = null
            next.walk { key, obj ->
                if (token == null && key == "continuationCommand") {
                    token = obj.optString("token").ifBlank { null }
                }
            }
            var rounds = 0
            while (token != null && fromFeed.size < 80 && rounds < 6) {
                rounds++
                val more = runCatching {
                    InnerTube.postAny("next", org.json.JSONObject().put("continuation", token))
                }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull() ?: break
                fromFeed += InnerTube.parseFeed(more, includeShorts = false).videos
                    .filter { v -> v.id != id && fromFeed.none { it.id == v.id } }
                var nextToken: String? = null
                more.walk { key, obj ->
                    if (nextToken == null && key == "continuationCommand") {
                        nextToken = obj.optString("token").ifBlank { null }
                    }
                }
                token = nextToken?.takeIf { it != token }
            }
            if (fromFeed.isNotEmpty()) return@runCatching fromFeed
            val list = mutableListOf<VideoItem>()
            next.walk { key, obj ->
                if (key == "compactVideoRenderer" || key == "videoRenderer") {
                    val vid = obj.optString("videoId")
                    if (vid.isNotBlank() && vid != id && list.none { it.id == vid }) {
                        val videoTitle = obj.optJSONObject("title")?.let { t ->
                            t.optString("simpleText").ifBlank {
                                t.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                            }
                        }.orEmpty()
                        val channel = obj.optJSONObject("shortBylineText")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                            ?: obj.optJSONObject("longBylineText")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text").orEmpty()
                        val thumb = obj.optJSONObject("thumbnail")?.optJSONArray("thumbnails")?.let { arr ->
                            arr.optJSONObject(arr.length() - 1)?.optString("url")
                        }
                        if (videoTitle.isNotBlank()) {
                            list.add(
                                VideoItem(
                                    id = vid,
                                    title = videoTitle,
                                    channel = channel,
                                    channelUrl = null,
                                    thumbnail = thumb,
                                    avatar = null,
                                    views = -1,
                                    durationSec = 0,
                                    uploaded = null,
                                )
                            )
                        }
                    }
                }
            }
            list
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull()

        if (!parsed.isNullOrEmpty()) return parsed

        return runCatching {
            search(title).filter { it.id != id }
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrDefault(emptyList())
    }



    suspend fun channel(url: String): ChannelDetails = withContext(Dispatchers.IO) {
        val info = ChannelInfo.getInfo(service, url)
        val videosTab = info.tabs.firstOrNull { it.contentFilters.contains(ChannelTabs.VIDEOS) }
        val liveTab = info.tabs.firstOrNull { it.contentFilters.contains("streams") || it.contentFilters.contains("live") }
        ChannelDetails(
            url = url,
            id = info.id,
            name = info.name,
            avatar = info.avatars.bestUrl(targetWidth = 176),
            banner = info.banners.bestUrl(targetWidth = 1080),
            subscribers = info.subscriberCount,
            handle = handleFromChannelUrl(url),
            description = info.description.orEmpty(),
            videosTab = videosTab,
            liveTab = liveTab,
        )
    }

    private fun handleFromChannelUrl(url: String): String? {
        val path = url.substringAfter("youtube.com", url).trimStart('/')
        if (!path.startsWith("@")) return null
        return path.removePrefix("@").substringBefore('/').substringBefore('?').ifBlank { null }
    }

    



    suspend fun channelVideos(channel: ChannelDetails, token: String?): FeedPage {
        val page = InnerTube.channelVideos(channel.id, token)

        return page.copy(videos = page.videos.map {
            it.copy(channel = it.channel.ifBlank { channel.name }, avatar = it.avatar ?: channel.avatar, channelUrl = it.channelUrl ?: channel.url)
        })
    }

    suspend fun channelLive(channel: ChannelDetails, token: String?): FeedPage {
        val page = InnerTube.channelLive(channel.id, token)
        return page.copy(videos = page.videos.map {
            it.copy(channel = it.channel.ifBlank { channel.name }, avatar = it.avatar ?: channel.avatar, channelUrl = it.channelUrl ?: channel.url)
        })
    }

    suspend fun channelShorts(channel: ChannelDetails, token: String?): FeedPage {
        val page = InnerTube.channelShorts(channel.id, token)
        return page.copy(videos = page.videos.map {
            it.copy(channel = it.channel.ifBlank { channel.name }, avatar = it.avatar ?: channel.avatar, channelUrl = it.channelUrl ?: channel.url)
        })
    }

    suspend fun channelCommunity(channel: ChannelDetails, token: String?): CommunityPage {
        return InnerTube.channelCommunity(channel.id, token)
    }

    private fun StreamInfoItem.toVideoItem(): VideoItem? {
        if (streamType != StreamType.VIDEO_STREAM && streamType != StreamType.LIVE_STREAM) return null
        val id = runCatching { service.streamLHFactory.getId(url) }.getOrNull() ?: return null
        val live = streamType == StreamType.LIVE_STREAM
        return VideoItem(
            id = id,
            title = name,
            channel = uploaderName.orEmpty(),
            channelUrl = uploaderUrl,
            thumbnail = sharpenFeedThumbnail(thumbnails.bestUrl(), id),
            avatar = uploaderAvatars.bestUrl(targetWidth = 96),
            durationSec = if (live) 0L else duration,
            views = viewCount,
            uploaded = if (live) "Live" else uploadedText(textualUploadDate, uploadDate),
            isLive = live,
        )
    }


    private fun List<Image>.bestUrl(targetWidth: Int = 1080): String? =
        filter { it.width > 0 }.minByOrNull { abs(it.width - targetWidth) }?.url ?: firstOrNull()?.url

    



    fun uploadedText(textual: String?, date: DateWrapper?): String? {
        val then = date?.offsetDateTime()?.toInstant()
        if (then != null) return relativeTime(then)
        if (textual != null) {
            if (ISO_DATE.containsMatchIn(textual)) return textual.substringBefore('T')
            return I18n.translateTimeAgo(textual)
        }
        return null
    }

    private val ISO_DATE = Regex("^\\d{4}-\\d{2}-\\d{2}T")

    fun relativeTime(then: Instant, now: Instant = Instant.now()): String {
        val s = Duration.between(then, now).seconds.coerceAtLeast(0)
        return when {
            s < 60 -> I18n.t("just_now", "just now")
            s < 3_600 -> I18n.timeAgo(s / 60, "minute")
            s < 86_400 -> I18n.timeAgo(s / 3_600, "hour")
            s < 7 * 86_400 -> I18n.timeAgo(s / 86_400, "day")
            s < 30 * 86_400 -> I18n.timeAgo(s / (7 * 86_400), "week")
            s < 365 * 86_400 -> I18n.timeAgo(s / (30 * 86_400), "month")
            else -> I18n.timeAgo(s / (365 * 86_400), "year")
        }
    }


    fun friendlyError(t: Throwable): String = when (t) {
        is AgeRestrictedContentException -> "This video is age-restricted and needs a YouTube account to watch."
        is GeographicRestrictionException -> "This video isn't available in your country."
        is org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException ->


            "YouTube is blocking this video for a moment. Try again in a minute, or switch networks."
        is org.schabi.newpipe.extractor.exceptions.PrivateContentException -> "This video is private."


        is ContentNotAvailableException ->
            if (t.message.orEmpty().contains("member", ignoreCase = true) || t is org.schabi.newpipe.extractor.exceptions.PaidContentException)
                "This is a members-only video. Tubo can't play members-only videos yet."
            else "This video isn't available."
        is ReCaptchaException -> "YouTube is rate-limiting requests right now. Try again in a minute."
        is SessionRejectedException -> "YouTube rejected the session. Sign out and sign in again."
        is IOException -> "Couldn't reach YouTube. Check your connection."
        else -> "Something went wrong loading this. Try again."
    }
}






/** Related merge: existing order first, no duplicates, never the video itself. */
internal fun mergeRelated(existing: List<VideoItem>, extra: List<VideoItem>, selfId: String): List<VideoItem> =
    (existing + extra).distinctBy { it.id }.filter { it.id != selfId }

object StreamCache {
    private const val MAX_AGE_MS = 30 * 60 * 1000L // stream URLs are IP-bound and expire; 4h cache caused frequent 403s
    private class Entry(val info: StreamInfo, val loadedAt: Long)
    private val entries = LruCache<String, Entry>(if (DeviceMemory.isLowRam) 28 else 40)

    



    // Generation counters, guarded by cacheLock: a load captures the
    // generation at start and may only populate the cache if no
    // invalidate()/invalidateAll() landed while it was in flight.
    private val cacheLock = Any()
    private var generation = 0L
    private val idGenerations = HashMap<String, Long>()

    fun invalidate(id: String) {
        synchronized(cacheLock) {
            entries.remove(id)
            if (idGenerations.size > 512) idGenerations.clear()
            idGenerations[id] = (idGenerations[id] ?: 0L) + 1L
        }
        // Detach (do not cancel) any in-flight load: its waiters still
        // get the result, but it no longer re-caches state the caller
        // just invalidated (account switch, 403...).
        inflight.remove(id)
    }

    fun invalidateAll() {
        synchronized(cacheLock) {
            entries.evictAll()
            generation++
            idGenerations.clear()
        }
        inflight.clear()
    }

    fun get(id: String): StreamInfo? =
        entries.get(id)?.takeIf { System.currentTimeMillis() - it.loadedAt < MAX_AGE_MS }?.info

    



    private val inflight = ConcurrentHashMap<String, FutureTask<StreamInfo>>()

    fun getOrLoad(id: String): StreamInfo {
        get(id)?.let { return it }
        lateinit var mine: FutureTask<StreamInfo>
        val (genAtStart, idGenAtStart) = synchronized(cacheLock) {
            generation to (idGenerations[id] ?: 0L)
        }
        fun cacheIfCurrent(info: StreamInfo) {
            // Only the still-registered load from the current
            // generation may populate the cache: after invalidate()/
            // invalidateAll()/waiter-timeout this (stale) result must
            // not resurrect cleared state. Check-and-put is atomic
            // under cacheLock against invalidate's bump-and-remove.
            synchronized(cacheLock) {
                if (inflight[id] !== mine) return
                if (generation != genAtStart) return
                if ((idGenerations[id] ?: 0L) != idGenAtStart) return
                entries.put(id, Entry(info, System.currentTimeMillis()))
                CaptionTracks.put(id, CaptionTracks.fromStreamInfo(info))
                if (info.subtitles.isEmpty()) loadCaptionTracksAsync(id)
            }
        }
        mine = FutureTask {
            try {
                StreamInfo.getInfo(ServiceList.YouTube, YouTube.watchUrl(id)).also {
                    StreamSelection.pick(it).let { p ->
                        Net.noteMediaHost((p.video ?: p.muxed)?.content)
                        // Warm the exact segment hosts (video + audio
                        // may differ) while extraction results are
                        // fresh: first playback then skips cold
                        // DNS/TLS on its critical path. HEAD only,
                        // deduped per host in Net.
                        Net.prewarmMediaHosts(
                            listOf((p.video ?: p.muxed)?.content, p.audio?.content),
                        )
                    }
                    cacheIfCurrent(it)
                }
            } catch (t: Throwable) {
                if (t is org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException) {

                    entries.remove(id)
                    StreamInfo.getInfo(ServiceList.YouTube, YouTube.watchUrl(id)).also {
                        StreamSelection.pick(it).let { p ->
                        Net.noteMediaHost((p.video ?: p.muxed)?.content)
                        // Warm the exact segment hosts (video + audio
                        // may differ) while extraction results are
                        // fresh: first playback then skips cold
                        // DNS/TLS on its critical path. HEAD only,
                        // deduped per host in Net.
                        Net.prewarmMediaHosts(
                            listOf((p.video ?: p.muxed)?.content, p.audio?.content),
                        )
                    }
                        cacheIfCurrent(it)
                    }
                } else throw t
            }
        }
        val running = inflight.putIfAbsent(id, mine)
        val task = running ?: mine.also { it.run() }
        try {
            // Never wait forever on a wedged extraction (#49/#52/#43): a stuck
            // load must surface as a retryable error, not an endless spinner.
            return task.get(45, java.util.concurrent.TimeUnit.SECONDS)
        } catch (e: java.util.concurrent.TimeoutException) {
            // Owner or waiter alike: a wedged load must not stay
            // registered forever, or every later caller joins the same
            // stuck extraction. Cancel it and unregister so the next
            // caller starts fresh; other waiters surface the cancel.
            task.cancel(true)
            inflight.remove(id, task)
            throw java.io.IOException("Loading timed out. Check your connection and try again.", e)
        } catch (e: java.util.concurrent.CancellationException) {
            // Another waiter's timeout cancelled the shared load.
            throw java.io.IOException("Loading timed out. Check your connection and try again.", e)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } finally {
            if (running == null) inflight.remove(id, mine)
        }
    }


    private val captionLoadsInFlight = ConcurrentHashMap.newKeySet<String>()

    /**
     * Caption-track fallback is fire-and-forget: it runs after the stream
     * is cached and must not block getOrLoad waiters (playback start) on
     * an extra player-response fetch. The captions sheet also loads on
     * demand, so a still-running prefetch loses nothing.
     */
    private fun loadCaptionTracksAsync(id: String) {
        if (captionLoadsInFlight.size >= MAX_QUEUED_PREFETCH) return
        if (!captionLoadsInFlight.add(id)) return
        prefetcher.execute {
            try {
                runCatching { CaptionTracks.load(id) }
            } finally {
                captionLoadsInFlight.remove(id)
            }
        }
    }

    /**
     * Shorts and the next-up queue can resolve several videos at once; a single prefetch thread
     * used to make the tapped video wait behind an unrelated prefetch. Four lanes keep the
     * critical one moving without hammering YouTube.
     */
    private val prefetcher = Executors.newFixedThreadPool(if (DeviceMemory.isLowRam) 4 else 6)

    // Ids queued on the prefetcher but not yet loading: without this,
    // repeated prefetchAll calls for the same shelf queued duplicates
    // on the executor's unbounded queue faster than lanes drained it.
    private val queuedPrefetch = ConcurrentHashMap.newKeySet<String>()
    private const val MAX_QUEUED_PREFETCH = 32

    fun prefetch(id: String) {
        if (get(id) != null || inflight.containsKey(id)) return
        if (queuedPrefetch.size >= MAX_QUEUED_PREFETCH) return
        if (!queuedPrefetch.add(id)) return
        prefetcher.execute {
            try {
                runCatching { getOrLoad(id) }
            } finally {
                queuedPrefetch.remove(id)
            }
        }
    }

    fun prefetchAll(ids: Iterable<String>) {
        // First browse intent: warm PoToken in the background instead
        // of paying WebView setup at every cold start.
        YTXTubeApplication.prewarmPoToken()
        ids.forEach(::prefetch)
    }
}





enum class PlaybackQualityMode(val label: String, val subtitle: String) {
    AUTO("Auto (Recommended)", "Optimal quality based on your network speed"),
    HIGH("High Quality", "Play in highest available quality"),
    DATA_SAVER("Data Saver", "Play in lowest quality to save data"),
    SPECIFIC("Specific Quality", "Play in chosen fixed resolution");

    val displayLabel: String get() = when (this) {
        AUTO -> I18n.t("quality_auto", "Auto (Recommended)")
        HIGH -> I18n.t("quality_high", "High Quality")
        DATA_SAVER -> I18n.t("quality_data_saver", "Data Saver")
        SPECIFIC -> I18n.t("quality_specific", "Specific Quality")
    }

    val displaySubtitle: String get() = when (this) {
        AUTO -> I18n.t("quality_auto_sub", "Optimal quality based on your network speed")
        HIGH -> I18n.t("quality_high_sub", "Play in highest available quality")
        DATA_SAVER -> I18n.t("quality_data_saver_sub", "Play in lowest quality to save data")
        SPECIFIC -> I18n.t("quality_specific_sub", "Play in chosen fixed resolution")
    }

    companion object {
        fun fromKey(key: String?): PlaybackQualityMode = when (key?.uppercase()) {
            "HIGH" -> HIGH
            "DATA_SAVER" -> DATA_SAVER
            "SPECIFIC" -> SPECIFIC
            else -> AUTO
        }
    }
}

object QualityPreference {
    private const val KEY = "quality_height"
    private const val KEY_HDR = "quality_hdr"
    private const val KEY_HDR_ENABLED = "hdr_enabled"
    private const val KEY_VIDEO_MODE = "video_quality_mode"
    private const val KEY_SHORTS_MODE = "shorts_quality_mode"
    private const val KEY_SPECIFIC_VIDEO = "specific_video_height"
    private const val KEY_SPECIFIC_SHORTS = "specific_shorts_height"
    private var prefs: SharedPreferences? = null

    // Compose state so the dynamic quality pill redraws the moment the
    // viewer picks a different quality.
    var height by mutableStateOf<Int?>(null)
        private set

    /** Prefer HDR when the screen and a decoder both support it. */
    var hdr by mutableStateOf(false)
        private set

    /**
     * Master HDR switch (#42). Separate from the per-pick [hdr] flag so a user
     * can turn HDR off entirely — in Auto as well as for a fixed quality —
     * without pinning a resolution. Defaults on for HDR-capable devices.
     */
    var hdrEnabled by mutableStateOf(false)
        private set

    /** HDR is only ever used when the master switch, the pick and the device all allow it. */
    val effectiveHdr: Boolean get() = hdrEnabled && hdr && HdrSupport.isSupported

    fun applyHdrEnabled(enabled: Boolean) {
        hdrEnabled = enabled
        prefs?.edit()?.putBoolean(KEY_HDR_ENABLED, enabled)?.apply()
    }

    var mobileCapEnabled by mutableStateOf(true)
        private set

    fun setMobileCap(on: Boolean) {
        mobileCapEnabled = on
        prefs?.edit()?.putBoolean("mobile_cap_480", on)?.apply()
    }

    var videoQualityMode by mutableStateOf(PlaybackQualityMode.AUTO)
        private set

    var shortsQualityMode by mutableStateOf(PlaybackQualityMode.AUTO)
        private set

    /**
     * Effective Shorts mode: Auto behaves as High on Wi-Fi/Ethernet and
     * stays Auto on mobile data. An explicit High/Data Saver/Specific
     * choice is never overridden; only Auto gains the Wi-Fi behaviour,
     * so a saved setting is not silently flipped.
     */
    val effectiveShortsQualityMode: PlaybackQualityMode
        get() = if (shortsQualityMode == PlaybackQualityMode.AUTO &&
            !NetworkSpeed.isOnMobileData()
        ) PlaybackQualityMode.HIGH else shortsQualityMode

    var specificVideoHeight by mutableStateOf<Int?>(null)
        private set

    var specificShortsHeight by mutableStateOf<Int?>(null)
        private set

    val videoQualityDisplay: String
        get() = when (videoQualityMode) {
            PlaybackQualityMode.SPECIFIC -> specificVideoHeight?.let { "${it}p (${I18n.t("always", "Always")})" } ?: I18n.t("specific", "Specific")
            else -> videoQualityMode.displayLabel
        }

    val shortsQualityDisplay: String
        get() = when (shortsQualityMode) {
            PlaybackQualityMode.SPECIFIC -> specificShortsHeight?.let { "${it}p (${I18n.t("always", "Always")})" } ?: I18n.t("specific", "Specific")
            else -> shortsQualityMode.displayLabel
        }

    fun init(context: Context) {
        prefs = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
        mobileCapEnabled = prefs?.getBoolean("mobile_cap_480", true) != false
        height = prefs?.getInt(KEY, 0)?.takeIf { it > 0 }?.takeIf { it in QUALITY_LADDER }
        hdr = prefs?.getBoolean(KEY_HDR, HdrSupport.isSupported) ?: HdrSupport.isSupported
        hdrEnabled = prefs?.getBoolean(KEY_HDR_ENABLED, false) ?: false
        videoQualityMode = PlaybackQualityMode.fromKey(prefs?.getString(KEY_VIDEO_MODE, "AUTO"))
        shortsQualityMode = PlaybackQualityMode.fromKey(prefs?.getString(KEY_SHORTS_MODE, "AUTO"))
        specificVideoHeight = prefs?.getInt(KEY_SPECIFIC_VIDEO, 0)?.takeIf { it > 0 }
        specificShortsHeight = prefs?.getInt(KEY_SPECIFIC_SHORTS, 0)?.takeIf { it > 0 }
    }

    fun set(value: Int?, preferHdr: Boolean = hdr) {
        height = value
        hdr = preferHdr
        prefs?.edit()?.putInt(KEY, value ?: 0)?.putBoolean(KEY_HDR, preferHdr)?.apply()
    }

    fun updateVideoQualityMode(mode: PlaybackQualityMode) {
        videoQualityMode = mode
        prefs?.edit()?.putString(KEY_VIDEO_MODE, mode.name)?.apply()
    }

    fun updateShortsQualityMode(mode: PlaybackQualityMode) {
        shortsQualityMode = mode
        prefs?.edit()?.putString(KEY_SHORTS_MODE, mode.name)?.apply()
    }

    fun setSpecificVideoQuality(height: Int) {
        specificVideoHeight = height
        videoQualityMode = PlaybackQualityMode.SPECIFIC
        prefs?.edit()
            ?.putString(KEY_VIDEO_MODE, PlaybackQualityMode.SPECIFIC.name)
            ?.putInt(KEY_SPECIFIC_VIDEO, height)
            ?.apply()
    }

    fun setSpecificShortsQuality(height: Int) {
        specificShortsHeight = height
        shortsQualityMode = PlaybackQualityMode.SPECIFIC
        prefs?.edit()
            ?.putString(KEY_SHORTS_MODE, PlaybackQualityMode.SPECIFIC.name)
            ?.putInt(KEY_SPECIFIC_SHORTS, height)
            ?.apply()
    }
}


val QUALITY_LADDER = intArrayOf(144, 240, 360, 480, 720, 1080, 1440, 2160, 4320)





fun qualityTier(width: Int, height: Int): Int {
    if (height <= 0) return 0
    // Portrait video (Shorts) is sized by its short side: a 1080x1920 short is 1080p, not 2160p.
    val basis = when {
        width <= 0 -> height
        width < height -> width
        width.toFloat() / height > 16f / 9f + 0.02f -> width * 9 / 16
        else -> height
    }
    return QUALITY_LADDER.minByOrNull { kotlin.math.abs(it - basis) } ?: basis
}

private fun VideoStream.tier() = qualityTier(width, height)

/** Whether this rendition's real (or typical) bitrate fits the sustainable budget. */
private fun VideoStream.fitsKbps(budgetKbps: Int): Boolean {
    val bits = bitrate
    val needed = if (bits > 0) bits / 1000 else NetworkSpeed.typicalKbps(tier())
    return needed <= budgetKbps
}

private fun videoOrder(hdr: Boolean, formatRank: (MediaFormat?) -> Int): Comparator<VideoStream> =
    compareBy<VideoStream> { it.tier() }
        .thenBy { if (hdr && HdrSupport.isHdr(it)) 1 else 0 }
        .thenBy { it.fps }
        .thenBy { it.bitrate }
        .thenBy { -formatRank(it.format) }

private fun lowestFirst(formatRank: (MediaFormat?) -> Int): Comparator<VideoStream> =
    compareBy<VideoStream> { it.tier() }
        .thenBy { it.fps }
        .thenBy { it.bitrate }
        .thenBy { formatRank(it.format) }


object StreamSelection {

    private const val MAX_TIER = 2160

    // Hardware decoder presence decides codec preference: VP9/AV1 give the same
    // picture for far fewer bits than AVC, but only when decoded in hardware;
    // software decoding would trade bandwidth for heat and battery.
    private val hwDecoders: Set<String> by lazy {
        runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { !it.isEncoder }
                .filter {
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || it.isHardwareAccelerated
                }
                .flatMap { it.supportedTypes.asList() }
                .map { it.lowercase(Locale.US) }
                .toSet()
        }.getOrDefault(emptySet())
    }

    /** Higher is more bitrate-efficient on this device. */
    private fun codecRank(stream: VideoStream): Int {
        val codec = stream.codec?.lowercase(Locale.US).orEmpty()
        return when {
            codec.startsWith("vp9") || codec.startsWith("vp09") ->
                if ("video/x-vnd.on2.vp9" in hwDecoders) 3 else 0
            codec.startsWith("av01") ->
                if ("video/av01" in hwDecoders) 2 else 0
            codec.startsWith("avc") -> 1
            else -> 0
        }
    }

    data class Picked(val video: VideoStream?, val audio: AudioStream?, val muxed: VideoStream?, val hlsUrl: String? = null) {
        val isPlayable get() = (video != null && audio != null) || muxed != null || !hlsUrl.isNullOrBlank()

        val usesSeparate get() = video != null && audio != null

        val playedHeight: Int? get() = (if (usesSeparate) video?.tier() else muxed?.tier())?.takeIf { it > 0 }

        val hdr: Boolean get() = (if (usesSeparate) video else muxed)?.let(HdrSupport::isHdrCodec) == true
    }

    /**
     * HDR renditions are only used when the viewer asked for HDR and the device can show it.
     * If HDR is unavailable at the chosen height, the same height in SDR is the fallback.
     */
    private fun usableVideos(info: StreamInfo, allowHdr: Boolean): List<VideoStream> {
        val all = info.videoOnlyStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.height > 0 }
        if (allowHdr) return all
        val sdr = all.filterNot(HdrSupport::isHdrCodec)
        // When the user turned HDR off in Settings (#42), honour it strictly:
        // never silently fall back to HDR renditions. Callers fall back to the
        // SDR muxed/HLS streams instead. The ifEmpty fallback stays only for
        // the capability case (device cannot show HDR).
        if (!QualityPreference.hdrEnabled) return sdr
        return sdr.ifEmpty { all }
    }

    fun pick(info: StreamInfo): Picked {
        val hls = info.hlsUrl?.ifBlank { null }

        fun formatRank(format: MediaFormat?) = when (format) {
            // VP9/WebM first when hardware-decoded: same quality, fewer bits.
            MediaFormat.WEBM -> if ("video/x-vnd.on2.vp9" in hwDecoders) 0 else 1
            MediaFormat.MPEG_4 -> if ("video/x-vnd.on2.vp9" in hwDecoders) 1 else 0
            else -> 2
        }
        var chosen = QualityPreference.height

        // Auto uses the measured throughput, not the link speed: a Wi-Fi link can report
        // hundreds of megabits while the connection behind it cannot feed 4K. A manual
        // choice still wins and is honoured as the closest rendition at or below it.
        val hdr = QualityPreference.effectiveHdr
        val videoMode = QualityPreference.videoQualityMode
        chosen = chosen ?: if (
            QualityPreference.mobileCapEnabled && NetworkSpeed.isOnMobileData() &&
            videoMode != PlaybackQualityMode.SPECIFIC &&
            videoMode != PlaybackQualityMode.HIGH
        ) SmartQualitySettings.mobileMaxHeight else null
        val candidates = usableVideos(info, hdr)
        val video = when {
            chosen != null -> {
                candidates
                    .filter { it.tier() <= chosen }
                    .maxWithOrNull(videoOrder(hdr, ::formatRank))
                    ?: candidates.minWithOrNull(lowestFirst(::formatRank))
            }
            videoMode == PlaybackQualityMode.SPECIFIC -> {
                val target = QualityPreference.specificVideoHeight ?: 1080
                candidates
                    .filter { it.tier() <= target }
                    .maxWithOrNull(videoOrder(hdr, ::formatRank))
                    ?: candidates.maxWithOrNull(videoOrder(hdr, ::formatRank))
                    ?: candidates.minWithOrNull(lowestFirst(::formatRank))
            }
            videoMode == PlaybackQualityMode.HIGH -> {
                candidates.maxWithOrNull(videoOrder(hdr, ::formatRank))
                    ?: candidates.minWithOrNull(lowestFirst(::formatRank))
            }
            videoMode == PlaybackQualityMode.DATA_SAVER -> {
                candidates.minWithOrNull(lowestFirst(::formatRank))
                    ?: candidates.maxWithOrNull(videoOrder(hdr, ::formatRank))
            }
            else -> {
                val budget = NetworkSpeed.sustainableKbps()
                candidates
                    .filter { it.tier() <= NetworkSpeed.currentCapHeight() && it.fitsKbps(budget) }
                    .maxWithOrNull(videoOrder(hdr, ::formatRank))
                    ?: candidates.minWithOrNull(lowestFirst(::formatRank))
            }
        }



        val audio = selectAudio(info)
        val muxedCandidates = info.videoStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
        val muxed = when {
            chosen != null -> {
                muxedCandidates.filter { it.tier() <= chosen }
                    .maxWithOrNull(videoOrder(hdr, ::formatRank))
                    ?: muxedCandidates.minWithOrNull(lowestFirst(::formatRank))
            }
            videoMode == PlaybackQualityMode.SPECIFIC -> {
                val target = QualityPreference.specificVideoHeight ?: 1080
                muxedCandidates.filter { it.tier() <= target }
                    .maxWithOrNull(videoOrder(hdr, ::formatRank))
                    ?: muxedCandidates.maxWithOrNull(videoOrder(hdr, ::formatRank))
                    ?: muxedCandidates.minWithOrNull(lowestFirst(::formatRank))
            }
            videoMode == PlaybackQualityMode.HIGH -> {
                muxedCandidates.maxWithOrNull(videoOrder(hdr, ::formatRank))
                    ?: muxedCandidates.minWithOrNull(lowestFirst(::formatRank))
            }
            videoMode == PlaybackQualityMode.DATA_SAVER -> {
                muxedCandidates.minWithOrNull(lowestFirst(::formatRank))
                    ?: muxedCandidates.maxWithOrNull(videoOrder(hdr, ::formatRank))
            }
            else -> {
                val budget = NetworkSpeed.sustainableKbps()
                muxedCandidates.filter { it.tier() <= NetworkSpeed.currentCapHeight() && it.fitsKbps(budget) }
                    .maxWithOrNull(videoOrder(hdr, ::formatRank))
                    ?: muxedCandidates.minWithOrNull(lowestFirst(::formatRank))
            }
        }
        return Picked(video, audio, muxed, hls)
    }

    /**
     * Every logical audio track the extractor can actually serve, Original first. One row per
     * track (highest bitrate encoding), never one per itag; untagged entries are dropped once the
     * response names real tracks, because that bucket is the same default audio arriving twice.
     */
    fun audioTracks(info: StreamInfo): List<AudioTrackOption> {
        val usable = info.audioStreams.filter {
            it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP
        }
        if (usable.isEmpty()) return emptyList()
        val named = usable.any {
            !it.audioTrackId.isNullOrBlank() || !it.audioTrackName.isNullOrBlank() || it.audioLocale != null
        }
        val byKey = LinkedHashMap<String, AudioStream>()
        // Only drop untagged streams when a track is explicitly marked
        // ORIGINAL: otherwise the untagged bucket may BE the original audio
        // and dropping it would leave only dubs to choose from (#57).
        val hasExplicitOriginal = usable.any { it.audioTrackType == AudioTrackType.ORIGINAL }
        usable.sortedByDescending { maxOf(it.averageBitrate, it.bitrate) }.forEach { stream ->
            val key = audioTrackKey(stream)
            if (named && hasExplicitOriginal && key == "default") return@forEach
            byKey.putIfAbsent(key, stream)
        }
        return byKey.values
            .sortedWith(
                compareBy<AudioStream> { if (it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL) 0 else 1 }
                    .thenByDescending { maxOf(it.averageBitrate, it.bitrate) },
            )
            .map { stream ->
                val original = stream.audioTrackType == null || stream.audioTrackType == AudioTrackType.ORIGINAL
                AudioTrackOption(
                    key = audioTrackKey(stream),
                    label = audioTrackLabel(stream, original),
                    detail = audioTrackDetail(stream, original),
                    stream = stream,
                )
            }
    }

    /** The alternate languages shown in the sheet; Original is its own fixed first row. */
    fun audioOptions(info: StreamInfo): List<AudioTrackOption> =
        audioTracks(info).filterNot { it.isOriginal }

    /**
     * Audio selection. Original is the default on a fresh install and stays selected until the
     * viewer explicitly chooses another track; a stale preference falls back to Original rather
     * than leaving the video silent.
     */
    fun selectAudio(info: StreamInfo): AudioStream? =
        chooseAudioTrack(
            tracks = audioTracks(info),
            wanted = AudioTrackPreference.key,
            keyOf = { it.key },
            isOriginal = { it.isOriginal },
        )?.stream

    /**
     * Shorts use the original audio and the best rendition the measured connection can
     * sustain. A muxed stream is only the fallback when the video has no separable
     * adaptive pair; it is usually capped at 360p/720p.
     */
    fun pickShorts(info: StreamInfo): Picked {
        // Same 480p mobile-data cap as long videos (it was missing here,
        // so Shorts started on the heaviest rendition on mobile data).
        // The mobile cap lifts for Shorts when the measured estimate
        // proves a fast cellular link (see NetworkSpeed); weak or
        // unmeasured links keep 480p. Long videos are unaffected.
        val capLifted = NetworkSpeed.shortsMobileCapLifted()
        val chosen = QualityPreference.height ?: if (
            QualityPreference.mobileCapEnabled && NetworkSpeed.isOnMobileData() &&
            !capLifted &&
            QualityPreference.effectiveShortsQualityMode != PlaybackQualityMode.SPECIFIC &&
            QualityPreference.effectiveShortsQualityMode != PlaybackQualityMode.HIGH
        ) SmartQualitySettings.mobileMaxHeight else null
        val hdr = QualityPreference.effectiveHdr
        fun order(): Comparator<VideoStream> =
            compareBy<VideoStream> { it.tier() }
                .thenBy { if (hdr && HdrSupport.isHdr(it)) 1 else 0 }
                .thenBy { it.fps }
                .thenBy { codecRank(it) }
                .thenBy { it.bitrate }

        fun lowest(): Comparator<VideoStream> =
            compareBy<VideoStream> { it.tier() }
                .thenBy { it.fps }
                .thenBy { it.bitrate }

        fun muxedOrder(): Comparator<VideoStream> =
            compareBy<VideoStream> { it.tier() }
                .thenBy { if (hdr && HdrSupport.isHdr(it)) 1 else 0 }
                .thenBy { it.fps }
                .thenBy { it.bitrate }

        val candidates = usableVideos(info, hdr).filter { it.tier() <= 2160 }
        val shortsMode = QualityPreference.effectiveShortsQualityMode
        val video = when {
            chosen != null -> {
                candidates.filter { it.tier() <= chosen }.maxWithOrNull(order())
                    ?: candidates.minWithOrNull(lowest())
            }
            shortsMode == PlaybackQualityMode.SPECIFIC -> {
                val target = QualityPreference.specificShortsHeight ?: 1080
                candidates.filter { it.tier() <= target }.maxWithOrNull(order())
                    ?: candidates.maxWithOrNull(order())
                    ?: candidates.minWithOrNull(lowest())
            }
            shortsMode == PlaybackQualityMode.HIGH -> {
                candidates.maxWithOrNull(order())
                    ?: candidates.minWithOrNull(lowest())
            }
            shortsMode == PlaybackQualityMode.DATA_SAVER -> {
                candidates.minWithOrNull(lowest())
                    ?: candidates.maxWithOrNull(order())
            }
            else -> {
                // Auto: cap at 1080p. A phone screen gains nothing from
                // 1440p/2160p Shorts, but the first frame waits on it.
                val budget = NetworkSpeed.sustainableKbps()
                candidates.filter { it.tier() <= minOf(1080, if (capLifted) 1080 else NetworkSpeed.currentCapHeight()) && it.fitsKbps(budget) }.maxWithOrNull(order())
                    ?: candidates.minWithOrNull(lowest())
            }
        }
        // Shorts honour the same audio choice as long videos: the user's
        // explicitly picked track, otherwise the original audio (#57).
        val audio = selectAudio(info)
            ?: info.audioStreams.filter { it.isUrl }
                .maxByOrNull { kotlin.math.max(it.averageBitrate, it.bitrate) }
        if (video != null && audio != null) return Picked(video, audio, null)

        val muxedCandidates = info.videoStreams.filter { it.isUrl && it.height > 0 }
        val muxed = when {
            chosen != null -> {
                muxedCandidates.filter { it.tier() <= chosen }.maxWithOrNull(muxedOrder())
                    ?: muxedCandidates.minWithOrNull(lowest())
            }
            shortsMode == PlaybackQualityMode.SPECIFIC -> {
                val target = QualityPreference.specificShortsHeight ?: 1080
                muxedCandidates.filter { it.tier() <= target }.maxWithOrNull(muxedOrder())
                    ?: muxedCandidates.maxWithOrNull(muxedOrder())
                    ?: muxedCandidates.minWithOrNull(lowest())
            }
            shortsMode == PlaybackQualityMode.HIGH -> {
                muxedCandidates.maxWithOrNull(muxedOrder())
                    ?: muxedCandidates.minWithOrNull(lowest())
            }
            shortsMode == PlaybackQualityMode.DATA_SAVER -> {
                muxedCandidates.minWithOrNull(lowest())
                    ?: muxedCandidates.maxWithOrNull(muxedOrder())
            }
            else -> {
                val budget = NetworkSpeed.sustainableKbps()
                muxedCandidates.filter { it.tier() <= (if (capLifted) 1080 else NetworkSpeed.currentCapHeight()) && it.fitsKbps(budget) }.maxWithOrNull(muxedOrder())
                    ?: muxedCandidates.minWithOrNull(lowest())
            }
        }
        return Picked(null, null, muxed)
    }

    /** The best side-loadable caption track for the current caption language. */
    fun subtitleFor(info: StreamInfo): SubtitlesStream? {
        val usable = info.subtitles.filter {
            it.isUrl && it.content.isNotBlank() && subtitleMimeType(it) != null
        }
        if (usable.isEmpty()) return null
        val wanted = CaptionPreference.languageTag.lowercase(Locale.US)
        return usable.firstOrNull { it.languageTag.lowercase(Locale.US).startsWith(wanted) && !it.isAutoGenerated }
            ?: usable.firstOrNull { it.languageTag.lowercase(Locale.US).startsWith(wanted) }
            ?: usable.firstOrNull { !it.isAutoGenerated }
            ?: usable.first()
    }

    fun hasCaptions(info: StreamInfo): Boolean = info.subtitles.any {
        it.isUrl && it.content.isNotBlank() && subtitleMimeType(it) != null
    }

    





    fun autoLadder(info: StreamInfo, maxTier: Int = MAX_TIER): List<VideoStream> {
        val hdr = QualityPreference.effectiveHdr
        val usable = usableVideos(info, hdr).filter {
            it.tier() in 1..maxTier && it.itagItem != null
        }
        return usable.groupBy { it.tier() }
            .map { (_, sameTier) ->
                sameTier.maxWith(
                    compareBy<VideoStream> { if (hdr && HdrSupport.isHdr(it)) 2 else 0 }
                        .thenBy { codecRank(it) }
                        .thenBy { it.fps }
                        .thenBy { it.bitrate },
                )
            }
            .sortedBy { it.tier() }
    }

    fun hdrHeights(info: StreamInfo): List<Int> =
        if (QualityPreference.hdrEnabled) HdrFormats.hdrHeights(info) else emptyList()

    fun heights(info: StreamInfo): List<Int> {
        val allProgressive = info.videoOnlyStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.height > 0 }
        // HDR has its own rows; these are the SDR renditions at the same heights.
        val progressive = allProgressive.filterNot(HdrSupport::isHdrCodec).map { it.tier() }
            .ifEmpty { allProgressive.map { it.tier() } }
        if (progressive.isNotEmpty()) {
            return progressive.distinct().sortedDescending()
        }
        val muxed = info.videoStreams
            .filter { it.isUrl && it.height > 0 }
            .map { it.tier() }
        if (muxed.isNotEmpty()) {
            return muxed.distinct().sortedDescending()
        }
        if (info.streamType == StreamType.LIVE_STREAM || !info.hlsUrl.isNullOrBlank()) {
            return listOf(1080, 720, 480, 360, 240, 144)
        }
        return emptyList()
    }
}





private val YT_VIDEO_ID_IN_THUMB = Regex("""i\.ytimg\.com/vi/([\w-]{11})/""")

// Thumbnail URL helpers run inside Compose remember on the main thread for
// every card/avatar: compile these once instead of per call.
private val THUMB_WIDTH_PARAM = Regex("=w(\\d+)")
private val AVATAR_EDGE_PARAM = Regex("=s(\\d+)")
private val AVATAR_EDGE_REPLACE = Regex("=s\\d+")
private val THUMB_SIZE_REPLACE = Regex("=w\\d+-h\\d+")

fun ytVideoIdFromThumbUrl(url: String): String? = YT_VIDEO_ID_IN_THUMB.find(url)?.groupValues?.getOrNull(1)

fun isLowRungYtimgUrl(url: String): Boolean {
    val path = url.substringBefore('?')
    return "/hqdefault" in path || "/mqdefault" in path || "/default.jpg" in path
}

fun ytimgThumbnailWidth(url: String): Int {
    THUMB_WIDTH_PARAM.find(url)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
    return when {
        "maxresdefault" in url -> 1280
        "sddefault" in url -> 640
        "hqdefault" in url -> 480
        "mqdefault" in url -> 320
        else -> 0
    }
}


fun feedThumbnailUrl(videoId: String): String = "https://i.ytimg.com/vi/$videoId/hq720.jpg"


fun sharpenFeedThumbnail(apiUrl: String?, videoId: String): String {
    val api = apiUrl?.trim()?.ifBlank { null }

    if (api != null && isLowRungYtimgUrl(api)) return feedThumbnailUrl(videoId)
    if (api != null && ytimgThumbnailWidth(api) >= 720) return api
    if (api != null && ("googleusercontent.com" in api || "ggpht.com" in api)) {
        return upscaleGgphtThumbnail(api, 1280)
    }
    return feedThumbnailUrl(videoId)
}


fun channelAvatarEdgePx(url: String): Int =
    AVATAR_EDGE_PARAM.find(url)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0


fun normalizeChannelAvatarUrl(url: String): String {
    if ("/ytc/" !in url || "googleusercontent.com" in url) return url
    val id = url.substringAfter("/ytc/").substringBefore("=").substringBefore("?").ifBlank { return url }
    return "https://yt3.googleusercontent.com/ytc/$id=s88-c-k-c0x00ffffff-no-rj"
}


fun sharpenChannelAvatarUrl(url: String, minEdgePx: Int): String {
    val normalized = normalizeChannelAvatarUrl(url)
    val m = AVATAR_EDGE_PARAM.find(normalized) ?: return normalized
    val current = m.groupValues[1].toIntOrNull() ?: return normalized
    // ytc avatars are small sources: always serve the 96px variant,
    // never upscale beyond it (blur) nor leave a tiny =s6/=s88.
    if ("/ytc/" in normalized) {
        return normalized.replace(AVATAR_EDGE_REPLACE, "=s96")
    }
    if (current >= minEdgePx) return normalized

    val ceiling = if ("/ytc/" in normalized) 96 else 800
    val edge = minOf(minEdgePx, ceiling).coerceAtLeast(current)
    return normalized.replace(AVATAR_EDGE_REPLACE, "=s$edge")
}

private val POST_IMAGE_WH = Regex("=w(\\d+)-h(\\d+)")
private val POST_IMAGE_S = Regex("=s(\\d+)(?=[-?]|$)")

/**
 * Largest useful variant of a post photo URL for the fullscreen viewer.
 * Google image URLs carry the served size in the path (=w640-h480 / =s640);
 * scale both edges proportionally up to a 2048px long edge, preserving any
 * trailing crop/format params. Non-Google URLs are returned unchanged.
 */
fun fullSizePostImageUrl(url: String): String {
    if ("googleusercontent.com" !in url && "ggpht.com" !in url) return url
    POST_IMAGE_WH.find(url)?.let { m ->
        val w = m.groupValues[1].toIntOrNull() ?: return url
        val h = m.groupValues[2].toIntOrNull() ?: return url
        val longEdge = maxOf(w, h)
        if (longEdge <= 0 || longEdge >= 2048) return url
        val scale = 2048f / longEdge
        return url.replaceRange(m.range, "=w${(w * scale).toInt()}-h${(h * scale).toInt()}")
    }
    POST_IMAGE_S.find(url)?.let { m ->
        val edge = m.groupValues[1].toIntOrNull() ?: return url
        if (edge <= 0 || edge >= 2048) return url
        return url.replaceRange(m.range, "=s2048")
    }
    return url
}

internal fun upscaleGgphtThumbnail(url: String, targetWidth: Int): String {
    val current = ytimgThumbnailWidth(url)
    if (current >= targetWidth) return url
    val height = targetWidth * 9 / 16
    return if ("=w" in url) {
        url.replace(THUMB_SIZE_REPLACE, "=w$targetWidth-h$height")
    } else {
        "$url=w$targetWidth-h$height"
    }
}







fun fetchDislikeCount(videoId: String): Long {
    return runCatching {
        val req = okhttp3.Request.Builder()
            .url("https://returnyoutubedislikeapi.com/votes?videoId=$videoId")
            .header("User-Agent", Net.USER_AGENT)
            .build()
        Net.client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return@runCatching -1L
            org.json.JSONObject(Account.readBodyCapped(r.body, 256L * 1024)).optLong("dislikes", -1L)
        }
    }.getOrElse { -1L }
}

object SeenShorts {
    private const val PREFS_NAME = "seen_shorts_prefs"
    private const val KEY_SEEN = "seen_ids"
    private const val MAX_SEEN = 5000
    private val memorySeen = LinkedHashSet<String>()
    private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        runCatching {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val saved = prefs.getString(KEY_SEEN, "") ?: ""
            if (saved.isNotEmpty()) {
                saved.split(",").filter { it.isNotBlank() }.forEach { memorySeen.add(it) }
            }
        }
    }

    private var marksSincePersist = 0
    private var lastPersistAt = 0L

    fun markSeen(context: Context, videoId: String) {
        if (videoId.isBlank()) return
        init(context)
        synchronized(memorySeen) {
            memorySeen.remove(videoId)
            memorySeen.add(videoId)
            while (memorySeen.size > MAX_SEEN) {
                val oldest = memorySeen.firstOrNull() ?: break
                memorySeen.remove(oldest)
            }
            // Debounced: joining up to 5000 ids + a prefs write on the main
            // thread for every Short was pure write amplification; the
            // in-memory set is authoritative for this session.
            marksSincePersist++
            val now = android.os.SystemClock.elapsedRealtime()
            if (marksSincePersist >= 20 || now - lastPersistAt >= 30_000L) {
                marksSincePersist = 0
                lastPersistAt = now
                runCatching {
                    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    prefs.edit().putString(KEY_SEEN, memorySeen.joinToString(",")).apply()
                }
            }
        }
    }

    fun isSeen(videoId: String): Boolean {
        synchronized(memorySeen) {
            return memorySeen.contains(videoId)
        }
    }

    fun allSeen(): Set<String> {
        synchronized(memorySeen) {
            return memorySeen.toSet()
        }
    }

    fun filterUnseen(videos: List<VideoItem>): List<VideoItem> {
        synchronized(memorySeen) {
            if (memorySeen.isEmpty()) return videos
            return videos.filter { it.id !in memorySeen }
        }
    }
}
