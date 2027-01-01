package com.tensei.ytxtube

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import kotlin.random.Random

@Immutable
data class Profile(val name: String, val handle: String?, val avatar: String?)

/**
 * One YouTube identity (channel) belonging to a Google account (#36).
 * Brand channels share the account's cookies; YouTube tells them apart
 * through the delegated page id, sent as X-Goog-PageId / onBehalfOfUser.
 */
@Immutable
data class ChannelIdentity(val pageId: String, val name: String, val handle: String?, val avatar: String?, val selected: Boolean = false)

@Immutable
data class PlaylistRef(val id: String, val title: String, val thumbnail: String?, val subtitle: String?)

private val MUSIC_THUMB_SIZE = Regex("=w\\d+-h\\d+[^&?]*")
private val MUSIC_THUMB_EDGE = Regex("=s\\d+[^&?]*")

fun highResMusicThumbnail(url: String?): String? {
    if (url.isNullOrBlank()) return null
    var u = url
    if (u.contains("googleusercontent.com")) {
        u = u.replace(MUSIC_THUMB_SIZE, "=w800-h800-l90-rj")
             .replace(MUSIC_THUMB_EDGE, "=s800-c")
    } else if (u.contains("ytimg.com/vi/")) {
        u = u.replace("/default.jpg", "/maxresdefault.jpg")
             .replace("/mqdefault.jpg", "/maxresdefault.jpg")
             .replace("/hqdefault.jpg", "/maxresdefault.jpg")
             .replace("/sddefault.jpg", "/maxresdefault.jpg")
    }
    return u
}

@Immutable
data class MusicShelfItem(
    val title: String,
    val subtitle: String,
    val thumbnail: String?,
    val videoId: String?,
    val browseId: String?,
    val playlistId: String? = null,
) {
    fun toVideoItem(): VideoItem? = videoId?.let { vid ->
        VideoItem(
            id = vid,
            title = title,
            channel = subtitle,
            channelUrl = null,
            thumbnail = highResMusicThumbnail(thumbnail),
            avatar = null,
            durationSec = 0L,
            views = -1L,
            uploaded = "YouTube Music",
        )
    }
}

@Immutable
data class MusicShelf(
    val title: String,
    val subtitle: String? = null,
    val items: List<MusicShelfItem>,
)

@Immutable
data class ChannelRef(val id: String, val name: String, val avatar: String?) {
    val url: String get() = "https://www.youtube.com/channel/$id"
}


@Immutable
data class FeedPage(
    val videos: List<VideoItem>,
    val next: String?,
    val channelHeader: ChannelHeaderMeta? = null,
    /** Shorts pulled from the same response, for the Home shelf. */
    val shorts: List<VideoItem> = emptyList(),
    /** Channel community posts (text/images) carried by the same response. */
    val posts: List<CommunityPost> = emptyList(),
)


/** One search result: exactly one of [video]/[channel]/[playlist] is set. */
@Immutable
data class SearchEntry(
    val video: VideoItem? = null,
    val channel: ChannelRef? = null,
    val playlist: PlaylistRef? = null,
    /** Channel handle/subscribers or playlist owner/count line. */
    val subtitle: String? = null,
) {
    val key: String
        get() = when {
            video != null -> "v-" + video.id
            channel != null -> "c-" + channel.id
            else -> "p-" + (playlist?.id ?: "")
        }
}

@Immutable
data class SearchPage(val entries: List<SearchEntry>, val next: String?)

@Immutable
data class LyricLine(val timeMs: Long, val text: String)


@Immutable
data class LyricsDoc(val lines: List<LyricLine>) {
    val synced: Boolean get() = lines.any { it.timeMs >= 0 }
    val plain: String get() = lines.joinToString("\n") { it.text }
}

@Immutable
data class ChannelHeaderMeta(val handle: String?, val subscribers: Long, val videoCount: Long, val verified: Boolean = false)

enum class LikeStatus { Like, Dislike, None }

@Immutable
data class VideoAccountState(
    val like: LikeStatus,
    val subscribed: Boolean?,
    val channelId: String?,
    val hype: HypeOffer? = null,
)

/**
 * One server-offered Hype action, captured verbatim from the signed-in
 * /next response: the innertubeCommand's apiUrl plus its endpoint object
 * as the request body (the same shape the web client sends for like:
 * commandMetadata.webCommandMetadata.apiUrl + likeEndpoint{target,params}).
 * Hype is never guessed client-side — no renderer, no button.
 */
@Immutable
data class HypeOption(
    val label: String,
    val apiPath: String,
    val bodyJson: String,
    val clickTracking: String?,
    /** Client context the offer came from; the send reuses it verbatim. */
    val clientName: String = "WEB",
    /** How the offering request authenticated; the send reuses it. */
    val authMode: String = "Signed",
    /** True when the menu item only opens a panel (browse/modal): the
     *  real send command is captured from the panel response, never
     *  invented. Device diag 2027-01-01 (2.3.6.107): signed-in WEB
     *  menu DOES offer Hype, as a menuServiceItemRenderer whose
     *  serviceEndpoint the old apiUrl-only capture rejected. */
    val panel: Boolean = false,
    /** Renderer endpoint-object key the body came from (e.g.
     *  "feedbackEndpoint"), when known. InnerTube request bodies are
     *  NOT always the endpoint object verbatim — feedback sends
     *  {feedbackTokens:[...]}, performCommentAction {actions:[...]},
     *  like renames likeParams to params — so the send needs the kind
     *  to build the established envelope (device 400 INVALID_ARGUMENT
     *  on Hype send, 2027-01-01). */
    val endpointKey: String? = null,
)

/**
 * How a Hype hunt request presents the account. Device diagnostic
 * 2027-01-01 (2.3.6.106): WEB/MWEB signed-in menus carry no Hype and
 * ANDROID/IOS answered 400 with web headers + SAPISIDHASH, while the
 * same ANDROID/IOS shapes answer 200 anonymously (probed live). The
 * official apps authenticate with OAuth, not SAPISIDHASH, so the hunt
 * walks Signed -> CookiesOnly (cookies, no Authorization header) ->
 * Anonymous until a context answers with an offer.
 */
internal enum class HypeAuthMode { Signed, CookiesOnly, Anonymous }

/** Pure header plan for one hunt client (Cookie/Authorization values are
 *  added by the caller; their presence is what this decides). */
internal fun hypeClientHeaders(
    clientName: String,
    clientVersion: String?,
    idHeader: String,
    userAgent: String,
    authMode: HypeAuthMode,
): Map<String, String> {
    val appClient = clientName == "ANDROID" || clientName == "IOS"
    val h = linkedMapOf(
        "User-Agent" to userAgent,
        "X-Youtube-Client-Name" to idHeader,
    )
    clientVersion?.let { h["X-Youtube-Client-Version"] = it }
    if (appClient) {
        // App clients send no Origin/Referer/X-Origin (those are web
        // CORS headers) and do send the API format version.
        h["X-Goog-Api-Format-Version"] = "2"
    } else {
        h["Origin"] = Account.ORIGIN
        h["X-Origin"] = Account.ORIGIN
        h["Referer"] = Account.ORIGIN + "/"
    }
    if (authMode == HypeAuthMode.Signed) h["Authorization"] = "<sapisidhash>"
    if (authMode != HypeAuthMode.Anonymous) h["Cookie"] = "<account>"
    return h
}

@Immutable
data class HypeOffer(
    val options: List<HypeOption>,
    val pointsLabel: String?,
)

class NotSignedInException : IOException("Not signed in")

/** YouTube answered 401/403 — the stored session is stale or was rejected. */
class SessionRejectedException(message: String) : IOException(message)

/** Non-2xx InnerTube response, carrying the HTTP status as a type-level
 *  fact (not just message text) so callers can gate retries on it. */
class InnerTubeHttpException(val httpCode: Int, message: String) : IOException(message)

/** runCatching for suspend fallbacks: a cancelled caller must stay
 *  cancelled, not silently degrade to the fallback/empty result. */
internal inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }

/**
 * Endpoints that are pure reads: re-sending them after a config refresh
 * cannot duplicate a write. Everything else (comment create, live-chat
 * send, hype, post-like, like/subscribe/playlist edits, unknown future
 * endpoints) must never auto-retry after a 401/403 — the first request
 * may have landed even though the response was an auth error.
 */
internal val AUTH_RETRY_READ_ENDPOINTS = setOf(
    "browse", "next", "search", "guide", "player",
    "account/account_menu", "live_chat/get_live_chat",
)

internal fun isAuthRetryAllowed(endpoint: String, optIn: Boolean): Boolean =
    optIn && endpoint in AUTH_RETRY_READ_ENDPOINTS

/**
 * Config-refresh gate. The attempt timestamp guards even when the config
 * is stale: if refresh keeps failing, the freshness timestamp never
 * updates, and without this every caller would re-fetch the homepage.
 */
internal fun shouldRefreshConfig(
    nowMs: Long,
    lastFreshMs: Long,
    lastAttemptMs: Long,
    force: Boolean,
    freshMs: Long,
): Boolean {
    if (nowMs - lastAttemptMs in 0 until 10_000L) return false
    return force || nowMs - lastFreshMs > freshMs
}









@Immutable
data class AccountSummary(
    val id: String,
    val name: String,
    val handle: String?,
    val avatar: String?,
    val email: String? = null,
)

object Account {
    var profile by mutableStateOf<Profile?>(null)
        private set
    val signedIn get() = profile != null

    /** Every saved session, in the order the user added them. */
    var accounts by mutableStateOf<List<AccountSummary>>(emptyList())
        private set

    var activeAccountId by mutableStateOf<String?>(null)
        private set

    private data class StoredAccount(
        val id: String,
        val name: String,
        val handle: String?,
        val avatar: String?,
        val cookies: String,
        val clientVersion: String,
        val visitor: String?,
        val email: String? = null,
        val pageId: String? = null,
    )

    private var store: SecureStore? = null
    private val entries = mutableListOf<StoredAccount>()
    private val cookies = linkedMapOf<String, String>()
    private var clientVersion = FALLBACK_CLIENT_VERSION
    private var visitorData: String? = null
    private var signatureTimestamp: Int? = null

    private val bgScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + Dispatchers.IO,
    )

    fun init(context: Context) {
        val s = SecureStore(context, "account")
        store = s
        entries.clear()
        var accountsSanitized = false
        parseAccounts(s.get(KEY_ACCOUNTS)).let { list ->
            entries.addAll(list.map { entry ->
                val nameClean = isCleanAccountName(entry.name)
                val handleClean = isCleanAccountName(entry.handle)
                if (!nameClean || !handleClean) {
                    accountsSanitized = true
                    val cleanHandle = entry.handle?.takeIf { isCleanAccountName(it) }
                    val cleanName = when {
                        nameClean -> entry.name
                        !entry.email.isNullOrBlank() -> entry.email
                        cleanHandle != null -> cleanHandle
                        else -> "Google Account"
                    }
                    entry.copy(name = cleanName, handle = cleanHandle ?: entry.email)
                } else entry
            })
        }
        if (accountsSanitized) {
            persistAccounts()
        }

        // Migrate the single-session format used before multi-account support.
        if (entries.isEmpty()) {
            val legacy = s.get(KEY_COOKIES)
            val name = s.get(KEY_NAME)
            if (legacy != null && name != null && looksSignedIn(legacy)) {
                entries += StoredAccount(
                    id = accountId(legacy),
                    name = name,
                    handle = s.get(KEY_HANDLE),
                    avatar = s.get(KEY_AVATAR),
                    cookies = legacy,
                    clientVersion = s.get(KEY_CLIENT_VERSION) ?: FALLBACK_CLIENT_VERSION,
                    visitor = s.get(KEY_VISITOR),
                )
            }
        }

        val wanted = s.get(KEY_ACTIVE) ?: entries.firstOrNull()?.id
        val active = entries.firstOrNull { it.id == wanted } ?: entries.firstOrNull()
        if (active != null) {
            load(active)
            activeAccountId = active.id
            profile = Profile(active.name, active.handle, active.avatar)
        } else {
            activeAccountId = null
            profile = null
        }
        publish()

        // Keep the web session warm: refresh the client config in the
        // background when it has aged, so feeds and posting don't rot.
        if (signedIn) {
            bgScope.launch { refreshConfigIfStale() }
        }

        val snapshot = synchronized(entries) { entries.toList() }
        if (snapshot.isNotEmpty()) {
            bgScope.launch {
                val emailRegex = Regex("""[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}""")
                snapshot.forEachIndexed { i, e ->
                    if (!isCleanAccountName(e.name) || e.email.isNullOrBlank()) {
                        runCatching {
                            val req = Request.Builder().url("https://www.youtube.com/?hl=en")
                                .header("User-Agent", Net.USER_AGENT)
                                .header("Cookie", e.cookies)
                                .build()
                            Net.client.newCall(req).execute().use { r ->
                                val html = Account.readBodyCapped(r.body, 4L * 1024 * 1024)
                                val emailMatch = emailRegex.find(html)?.value
                                val nameMatch = Regex(""""accountName":\{"simpleText":"([^"]+)"""").find(html)?.groupValues?.get(1)
                                val handleMatch = Regex(""""channelHandle":\{"simpleText":"([^"]+)"""").find(html)?.groupValues?.get(1)
                                val cleanName = nameMatch?.takeIf { isCleanAccountName(it) } ?: emailMatch ?: handleMatch?.takeIf { isCleanAccountName(it) }
                                if (cleanName != null || emailMatch != null) {
                                    withContext(Dispatchers.Main) {
                                        synchronized(entries) {
                                            val cur = entries.getOrNull(i)
                                            if (cur != null && cur.id == e.id) {
                                                entries[i] = cur.copy(
                                                    name = cleanName ?: cur.name,
                                                    handle = handleMatch?.takeIf { isCleanAccountName(it) } ?: cur.handle ?: emailMatch,
                                                    email = emailMatch ?: cur.email,
                                                )
                                                if (activeAccountId == cur.id) {
                                                    profile = Profile(entries[i].name, entries[i].handle, entries[i].avatar)
                                                }
                                                persistAccounts()
                                                publish()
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

    /** Channels/identities of the active Google account (#36). */
    var identities by mutableStateOf<List<ChannelIdentity>>(emptyList())
        private set

    /** Delegated page id of the chosen identity, or null for the default one. */
    val activePageId: String?
        // Legacy builds stored the channel browse id (UC…) here and sent it
        // as onBehalfOfUser/X-Goog-PageId. A UC id is NOT a delegated page
        // id — writes (post like, comment posting) were rejected/no-oped
        // under it. Ignore such values; only server-issued datasync/page
        // tokens (see parseIdentities) are valid delegation.
        get() = entries.firstOrNull { it.id == activeAccountId }?.pageId
            ?.takeUnless { it.startsWith("UC") }

    suspend fun refreshIdentities() = withContext(Dispatchers.IO) {
        if (!signedIn) { identities = emptyList(); return@withContext }
        val found = runCatchingCancellable { parseIdentities(InnerTube.post("account/account_menu", JSONObject())) }
            .getOrDefault(emptyList())
        withContext(Dispatchers.Main) { identities = found }
    }

    internal fun parseIdentities(menu: JSONObject): List<ChannelIdentity> {
        val out = LinkedHashMap<String, ChannelIdentity>()
        menu.walk { key, obj ->
            if (key != "accountItem") return@walk
            val name = obj.text("accountName") ?: return@walk
            // Delegation token only: datasyncIdToken (preferred, full
            // "<pageId>||<manager>" form) or pageIdToken.pageId from the
            // supportedTokens of selectActiveIdentityEndpoint. Never derive
            // it from the UC… browse id — that is a channel id, and sending
            // it as onBehalfOfUser breaks authenticated writes.
            var pageId: String? = null
            obj.walk { k, o ->
                when (k) {
                    "datasyncIdToken" -> o.optString("datasyncIdToken").ifBlank { null }
                        ?.let { pageId = it }
                    "pageIdToken" -> if (pageId == null) {
                        o.optString("pageId").ifBlank { null }?.let { pageId = it }
                    }
                }
            }
            val pid = pageId ?: return@walk
            out.putIfAbsent(
                pid,
                ChannelIdentity(
                    pageId = pid,
                    name = name,
                    handle = obj.text("channelHandle"),
                    avatar = obj.optJSONObject("accountPhoto")?.thumbnails()?.lastOrNull(),
                    selected = obj.optBoolean("isSelected"),
                ),
            )
        }
        return out.values.toList()
    }

    /** Drop state bound to the previous account/identity: the channel
     *  identity list (account change only — an identity switch keeps the
     *  same account's list), session post votes, and rescued player
     *  responses (which may carry the old account's entitlements). */
    private fun clearAccountScopedCaches(clearIdentities: Boolean) {
        if (clearIdentities) identities = emptyList()
        PostVotes.clear()
        PlayerFallback.clear()
        HypeAllowance.clear()
    }

    /** Switch the active identity (channel) of the current Google account. */
    fun switchIdentity(pageId: String?) {
        val index = entries.indexOfFirst { it.id == activeAccountId }
        if (index < 0) return
        val old = entries[index]
        if (old.pageId == pageId) return
        entries[index] = old.copy(pageId = pageId)
        val identity = identities.firstOrNull { it.pageId == pageId }
        profile = if (identity != null) Profile(identity.name, identity.handle ?: old.handle, identity.avatar ?: old.avatar)
            else Profile(old.name, old.handle, old.avatar)
        persistAccounts()
        publish()
        StreamCache.invalidateAll()
        CaptionTracks.invalidateAll()
        CommentPosting.forgetAll()
        clearAccountScopedCaches(clearIdentities = false)
    }

    fun looksSignedIn(cookieHeader: String?): Boolean {
        val names = cookieHeader.orEmpty().split(';').map { it.substringBefore('=').trim() }.toSet()
        return "SAPISID" in names || "__Secure-3PAPISID" in names || "SID" in names
    }

    // While a sign-in is in flight the live cookie map already holds the
    // NEW account's cookies but activeAccountId still points at the old
    // entry; persistCookies must not write the new session into the old
    // account's stored entry (that silently turned account A into B).
    @Volatile private var suppressEntryPersist = false

    suspend fun completeSignIn(cookieHeader: String, explicitEmail: String? = null) = withContext(Dispatchers.IO) {
        suppressEntryPersist = true
        try {
        saveActive()
        synchronized(cookies) {
            cookies.clear()
            parseCookieHeader(cookieHeader, cookies)
        }
        persistCookies()
        refreshClientConfig()
        val rawP = fetchProfileFromNetwork()
        val emailRegex = Regex("""[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}""")
        val detectedEmail = explicitEmail
            ?: emailRegex.find(rawP?.handle.orEmpty())?.value
            ?: emailRegex.find(rawP?.name.orEmpty())?.value
            ?: emailRegex.find(cookieHeader)?.value
        val displayName = when {
            rawP != null && isCleanAccountName(rawP.name) -> rawP.name
            !detectedEmail.isNullOrBlank() -> detectedEmail
            !rawP?.handle.isNullOrBlank() && isCleanAccountName(rawP.handle) -> rawP.handle
            else -> "Google Account"
        }
        val p = Profile(displayName, rawP?.handle ?: detectedEmail, rawP?.avatar)
        val id = accountId(cookieHeader)
        withContext(Dispatchers.Main) {
            val entry = StoredAccount(
                id = id,
                name = p.name,
                handle = p.handle,
                avatar = p.avatar,
                cookies = cookieHeader(),
                clientVersion = clientVersion,
                visitor = visitorData,
                email = detectedEmail,
            )
            val index = entries.indexOfFirst { it.id == id || sameSession(it.cookies, cookieHeader) }
            if (index >= 0) entries[index] = entry else entries += entry
            activeAccountId = id
            profile = p
            store?.apply {
                put(KEY_NAME, p.name); put(KEY_HANDLE, p.handle); put(KEY_AVATAR, p.avatar)
            }
            persistAccounts()
            publish()
            // Posting params are bound to the previous account/identity.
            CommentPosting.forgetAll()
            clearAccountScopedCaches(clearIdentities = true)
        }
        } finally {
            suppressEntryPersist = false
        }
    }

            private val BLACKLISTED_ACCOUNT_NAMES = setOf(
        "your data in youtube",
        "your channel",
        "youtube studio",
        "switch account",
        "sign out",
        "purchases and memberships",
        "settings",
        "help",
        "send feedback",
        "feedback",
        "appearance",
        "location",
        "language",
        "restricted mode",
        "keyboard shortcuts",
        "time watched",
        "youtube account",
        "google account",
        "dark theme",
        "light theme",
        "device theme",
        "theme",
        "dark",
        "light"
    )

    fun isCleanAccountName(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val s = raw.trim().lowercase()
        if (s in BLACKLISTED_ACCOUNT_NAMES) return false
        if (BLACKLISTED_ACCOUNT_NAMES.any { s.contains(it) }) return false
        return true
    }

        private fun fetchProfileFromNetwork(): Profile? {
        val emailRegex = Regex("""[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}""")
        var found: Profile? = null

        runCatching {
            val menu = InnerTube.post("account/account_menu", JSONObject())
            val menuStr = menu.toString()
            val emailFromPayload = emailRegex.find(menuStr)?.value

            var headerFound: Profile? = null
            menu.walk { key, obj ->
                if (headerFound == null && (key.contains("AccountHeader", ignoreCase = true) || obj.has("accountPhoto") || obj.has("email") || obj.has("channelHandle") || obj.has("accountName"))) {
                    val rawName = obj.text("accountName")
                        ?: obj.text("channelName")
                        ?: obj.optString("accountName").ifBlank { null }
                    val email = obj.text("email")
                        ?: obj.optString("email").ifBlank { null }
                        ?: emailFromPayload
                    val handle = obj.text("channelHandle")
                        ?: obj.optString("channelHandle").ifBlank { null }
                    val avatar = obj.optJSONObject("accountPhoto")?.thumbnails()?.lastOrNull()
                        ?: obj.optJSONObject("avatar")?.thumbnails()?.lastOrNull()
                        ?: obj.thumbnails()?.lastOrNull()

                    val cleanName = if (isCleanAccountName(rawName)) rawName else null
                    val cleanHandle = if (isCleanAccountName(handle)) handle else null
                    val displayName = cleanName ?: email ?: cleanHandle
                    if (!displayName.isNullOrBlank()) {
                        headerFound = Profile(name = displayName, handle = cleanHandle ?: email, avatar = avatar)
                    }
                }
            }
            if (headerFound != null) found = headerFound

            if (found == null && !emailFromPayload.isNullOrBlank()) {
                found = Profile(name = emailFromPayload, handle = emailFromPayload, avatar = null)
            }
        }
        if (found != null) return found

        runCatching {
            val guide = InnerTube.post("guide", JSONObject())
            val guideStr = guide.toString()
            val emailFromGuide = emailRegex.find(guideStr)?.value

            guide.walk { key, obj ->
                if (found == null && (key.contains("AccountHeader", ignoreCase = true) || key.contains("accountPhoto") || obj.has("channelHandle") || obj.has("accountName"))) {
                    val rawName = obj.text("accountName") ?: obj.text("title")
                    val handle = obj.text("channelHandle") ?: obj.text("subtitle") ?: emailFromGuide
                    val avatar = obj.optJSONObject("thumbnail")?.thumbnails()?.lastOrNull()
                        ?: obj.thumbnails()?.lastOrNull()
                    val cleanName = if (isCleanAccountName(rawName)) rawName else null
                    val cleanHandle = if (isCleanAccountName(handle)) handle else null
                    val displayName = cleanName ?: emailFromGuide ?: cleanHandle
                    if (!displayName.isNullOrBlank()) {
                        found = Profile(name = displayName, handle = cleanHandle ?: emailFromGuide, avatar = avatar)
                    }
                }
            }
            if (found == null && !emailFromGuide.isNullOrBlank()) {
                found = Profile(name = emailFromGuide, handle = emailFromGuide, avatar = null)
            }
        }
        if (found != null) return found

        runCatching {
            val req = Request.Builder().url("https://www.youtube.com/?hl=en")
                .header("User-Agent", Net.USER_AGENT)
                .header("Cookie", cookieHeader())
                .build()
            Net.client.newCall(req).execute().use { r ->
                val html = Account.readBodyCapped(r.body, 4L * 1024 * 1024)
                val emailMatch = emailRegex.find(html)?.value
                val nameMatch = Regex(""""accountName":\{"simpleText":"([^"]+)"""").find(html)
                val handleMatch = Regex(""""channelHandle":\{"simpleText":"([^"]+)"""").find(html)
                val avatarMatch = Regex(""""accountPhoto":\{"thumbnails":\[\{"url":"([^"]+)"""").find(html)
                    ?: Regex(""""avatar":\{"thumbnails":\[\{"url":"([^"]+)"""").find(html)
                val rawName = nameMatch?.groupValues?.get(1)
                val handle = handleMatch?.groupValues?.get(1) ?: emailMatch
                val avatar = avatarMatch?.groupValues?.get(1)?.replace("&amp;", "&")
                val cleanName = if (isCleanAccountName(rawName)) rawName else null
                val cleanHandle = if (isCleanAccountName(handle)) handle else null
                val displayName = cleanName ?: emailMatch ?: cleanHandle
                if (!displayName.isNullOrBlank()) {
                    found = Profile(name = displayName, handle = cleanHandle ?: emailMatch, avatar = avatar)
                }
            }
        }
        return found
    }

    /** Switches the active session. Returns false when the account was already active. */
    fun switchTo(id: String): Boolean {
        if (id == activeAccountId) return false
        val target = entries.firstOrNull { it.id == id } ?: return false
        saveActive()
        load(target)
        activeAccountId = id
        profile = Profile(target.name, target.handle, target.avatar)
        persistAccounts()
        publish()
        StreamCache.invalidateAll()
        CaptionTracks.invalidateAll()
        CommentPosting.forgetAll()
        clearAccountScopedCaches(clearIdentities = true)
        runCatching {
            android.webkit.CookieManager.getInstance().apply {
                removeAllCookies(null)
                target.cookies.split(';').forEach { c ->
                    val pair = c.trim()
                    if (pair.isNotEmpty()) {
                        setCookie("https://www.youtube.com", pair)
                        setCookie("https://m.youtube.com", pair)
                        setCookie("https://youtube.com", pair)
                    }
                }
                flush()
            }
        }
        return true
    }

    fun signOut() {
        saveActive()
        val id = activeAccountId
        entries.removeAll { it.id == id }
        synchronized(cookies) { cookies.clear() }
        if (entries.isNotEmpty()) {
            val next = entries.first()
            load(next)
            activeAccountId = next.id
            profile = Profile(next.name, next.handle, next.avatar)
        } else {
            activeAccountId = null
            profile = null
            clientVersion = FALLBACK_CLIENT_VERSION
            visitorData = null
        }
        // commit(): killing the process right after sign-out must not
        // resurrect the encrypted session on next launch.
        store?.apply {
            put(KEY_COOKIES, null, commit = true); put(KEY_CLIENT_VERSION, null, commit = true)
            put(KEY_VISITOR, null, commit = true); put(KEY_NAME, null, commit = true)
            put(KEY_HANDLE, null, commit = true); put(KEY_AVATAR, null, commit = true)
        }
        persistAccounts(commit = true)
        publish()
        StreamCache.invalidateAll()
        CaptionTracks.invalidateAll()
        CommentPosting.forgetAll()
        clearAccountScopedCaches(clearIdentities = true)
        android.webkit.CookieManager.getInstance().apply { removeAllCookies(null); flush() }
    }

    /** Removes a saved account without touching the active session. */
    fun removeAccount(id: String) {
        if (id == activeAccountId) {
            signOut()
            return
        }
        entries.removeAll { it.id == id }
        // commit: a killed process must not resurrect the removed
        // account (and its session) on next launch.
        persistAccounts(commit = true)
        publish()
    }

    private fun saveActive() {
        val id = activeAccountId ?: return
        val index = entries.indexOfFirst { it.id == id }
        if (index < 0) return
        val old = entries[index]
        entries[index] = old.copy(
            name = profile?.name ?: old.name,
            handle = profile?.handle ?: old.handle,
            avatar = profile?.avatar ?: old.avatar,
            cookies = cookieHeader(),
            clientVersion = clientVersion,
            visitor = visitorData,
        )
    }

    private fun load(entry: StoredAccount) {
        synchronized(cookies) {
            cookies.clear()
            parseCookieHeader(entry.cookies, cookies)
        }
        clientVersion = entry.clientVersion.ifBlank { FALLBACK_CLIENT_VERSION }
        visitorData = entry.visitor
    }

        private fun publish() {
        accounts = entries.map {
            val cleanName = if (isCleanAccountName(it.name)) it.name else (it.email ?: it.handle ?: "Google Account")
            AccountSummary(it.id, cleanName, it.handle ?: it.email, it.avatar, it.email)
        }
    }

    private fun parseAccounts(raw: String?): List<StoredAccount> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                    val cookieHeader = obj.optString("cookies").takeIf { it.isNotBlank() } ?: continue
                    if (!looksSignedIn(cookieHeader)) continue
                    val rawName = obj.optString("name")
                    val rawHandle = obj.optString("handle").takeIf { it.isNotBlank() }
                    val rawEmail = obj.optString("email").takeIf { it.isNotBlank() }
                        ?: Regex("""[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}""").find(rawHandle.orEmpty())?.value
                        ?: Regex("""[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}""").find(rawName)?.value
                    val cleanName = if (isCleanAccountName(rawName)) rawName else (rawEmail ?: rawHandle?.takeIf { isCleanAccountName(it) } ?: "Google Account")
                    add(
                        StoredAccount(
                            id = id,
                            name = cleanName,
                            handle = rawHandle?.takeIf { isCleanAccountName(it) } ?: rawEmail,
                            avatar = obj.optString("avatar").takeIf { it.isNotBlank() },
                            cookies = cookieHeader,
                            clientVersion = obj.optString("clientVersion").ifBlank { FALLBACK_CLIENT_VERSION },
                            visitor = obj.optString("visitor").takeIf { it.isNotBlank() },
                            email = rawEmail,
                            pageId = obj.optString("pageId").takeIf { it.isNotBlank() },
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun persistAccounts(commit: Boolean = false) {
        val array = JSONArray()
        synchronized(entries) {
            entries.forEach { entry ->
                array.put(
                    JSONObject()
                        .put("id", entry.id)
                        .put("name", entry.name)
                        .put("handle", entry.handle ?: "")
                        .put("avatar", entry.avatar ?: "")
                        .put("cookies", entry.cookies)
                        .put("clientVersion", entry.clientVersion)
                        .put("visitor", entry.visitor ?: "")
                        .put("email", entry.email ?: "")
                        .put("pageId", entry.pageId ?: ""),
                )
            }
        }
        store?.put(KEY_ACCOUNTS, array.toString(), commit = commit)
        store?.put(KEY_ACTIVE, activeAccountId, commit = commit)
    }

    private fun accountId(cookieHeader: String): String {
        val identity = identityCookie(cookieHeader) ?: cookieHeader
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
        return "acct-" + digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun sameSession(a: String, b: String): Boolean {
        val left = identityCookie(a) ?: return false
        return left == identityCookie(b)
    }

    private fun identityCookie(header: String): String? {
        val map = linkedMapOf<String, String>()
        parseCookieHeader(header, map)
        return map["SAPISID"] ?: map["__Secure-3PAPISID"] ?: map["SID"]
    }

    private val refreshLock = Any()
    @Volatile private var lastRefreshAttemptAt = 0L

    private fun refreshClientConfig() {
        var refreshedOk = false
        runCatching {
            val request = Request.Builder().url("https://www.youtube.com/?hl=en")
                .header("User-Agent", Net.USER_AGENT)
                .header("Cookie", cookieHeader())
                .build()
            Net.client.newCall(request).execute().use { r ->
                absorbSetCookies(r.headers("Set-Cookie"))
                if (!r.isSuccessful) return@use
                refreshedOk = true
                val html = readBodyCapped(r.body, 4L * 1024 * 1024)
                Regex("\"INNERTUBE_CLIENT_VERSION\":\"([^\"]+)\"").find(html)?.groupValues?.get(1)?.let { clientVersion = it }
                Regex("\"VISITOR_DATA\":\"([^\"]+)\"").find(html)?.groupValues?.get(1)?.let { visitorData = it }
                // Homepage ytcfg carries STS (e.g. 20802001); the /player
                // signatureTimestamp is its leading part (20802). Without it
                // WEB /player answers UNPLAYABLE with no playbackTracking,
                // so watch history never binds to the account (#54).
                Regex("\"STS\":(\\d+)").find(html)?.groupValues?.get(1)?.toLongOrNull()?.let { sts ->
                    signatureTimestamp = if (sts >= 1_000_000L) (sts / 1000L).toInt() else sts.toInt()
                }
            }
            store?.put(KEY_CLIENT_VERSION, clientVersion)
            store?.put(KEY_VISITOR, visitorData)
            signatureTimestamp?.let { store?.put(KEY_STS, it.toString()) }
            // Only a successful homepage load marks the config fresh; an
            // error/consent page must not suppress refresh for 6 hours.
            if (refreshedOk) store?.put(KEY_CONFIG_AT, System.currentTimeMillis().toString())
        }
    }

    /**
     * The web session rots in days, not months: YouTube rotates the session
     * cookies, retires old client versions and ages out visitor data. This
     * used to be refreshed only once, at sign-in — after a few days the
     * personalised feed started failing (and Home silently fell back to
     * random anonymous content) and comment/chat posting was rejected with
     * 401/403, which the UI showed as "Couldn't reach YouTube". Refreshing
     * the homepage config picks up the rotated cookies, a current client
     * version and fresh visitor data. Blocking — call from an IO thread.
     */
    internal fun refreshConfigIfStale(force: Boolean = false) {
        if (cookieHeader().isBlank()) return
        // Singleflight: parallel loads hitting 401/403 together must not
        // each fetch the full homepage and retry. Callers queue on the
        // lock, then re-check freshness / recent attempt and skip.
        synchronized(refreshLock) {
            val now = System.currentTimeMillis()
            val last = store?.get(KEY_CONFIG_AT)?.toLongOrNull() ?: 0L
            if (!shouldRefreshConfig(now, last, lastRefreshAttemptAt, force, CONFIG_FRESH_MS)) return
            lastRefreshAttemptAt = now
            refreshClientConfig()
        }
    }

    private const val CONFIG_FRESH_MS = 6 * 60 * 60 * 1000L

    /** Reads a response body with a hard size cap (chunked bodies included). */
    internal fun readBodyCapped(body: okhttp3.ResponseBody?, capBytes: Long): String {
        if (body == null) return ""
        val source = body.source()
        source.request(capBytes + 1)
        if (source.buffer.size > capBytes) throw IOException("Response too large")
        return source.buffer.readUtf8()
    }

    internal fun clientVersion() = clientVersion
    internal fun visitorData() = visitorData

    /** Player signature timestamp for WEB /player; refreshes config if unknown. */
    internal fun playerSignatureTimestamp(): Int? {
        if (signatureTimestamp == null) {
            signatureTimestamp = store?.get(KEY_STS)?.toIntOrNull()
        }
        if (signatureTimestamp == null) refreshClientConfig()
        return signatureTimestamp
    }

    /** True when the live session can actually sign requests: SID alone
     *  cannot produce a SAPISIDHASH, so such a session is not signed in
     *  for InnerTube purposes (reads fall back to anonymous). */
    internal fun hasSapisid(): Boolean = synchronized(cookies) {
        !cookies["SAPISID"].isNullOrBlank() || !cookies["__Secure-3PAPISID"].isNullOrBlank()
    }

    internal fun cookieHeader(): String = synchronized(cookies) { cookies.entries.joinToString("; ") { "${it.key}=${it.value}" } }


    internal fun authorization(origin: String = ORIGIN): String? {
        val ts = System.currentTimeMillis() / 1000
        fun hash(secret: String): String {
            val digest = MessageDigest.getInstance("SHA-1").digest("$ts $secret $origin".toByteArray())
            return "${ts}_" + digest.joinToString("") { "%02x".format(it) }
        }
        val (sapisid, p1, p3) = synchronized(cookies) {
            Triple(cookies["SAPISID"] ?: cookies["__Secure-3PAPISID"], cookies["__Secure-1PAPISID"], cookies["__Secure-3PAPISID"])
        }
        sapisid ?: return null
        return buildString {
            append("SAPISIDHASH ").append(hash(sapisid))
            p1?.let { append(" SAPISID1PHASH ").append(hash(it)) }
            p3?.let { append(" SAPISID3PHASH ").append(hash(it)) }
        }
    }


    internal fun absorbSetCookies(setCookies: List<String>) {
        if (setCookies.isEmpty()) return
        var changed = false
        synchronized(cookies) {
            setCookies.forEach { header ->
                val parts = header.split(';')
                val pair = parts.firstOrNull() ?: return@forEach
                val name = pair.substringBefore('=').trim()
                val value = pair.substringAfter('=', "").trim()
                if (name.isEmpty()) return@forEach
                val expired = parts.drop(1).any {
                    it.trim().equals("max-age=0", ignoreCase = true)
                }
                if (expired) {
                    if (cookies.remove(name) != null) changed = true
                } else if (cookies[name] != value) {
                    cookies[name] = value
                    changed = true
                }
            }
        }
        if (changed) persistCookies()
    }

    private fun persistCookies() {
        val header = cookieHeader()
        store?.put(KEY_COOKIES, header)
        if (suppressEntryPersist) return
        val activeId = activeAccountId ?: return
        synchronized(entries) {
            val idx = entries.indexOfFirst { it.id == activeId }
            if (idx >= 0 && entries[idx].cookies != header) {
                entries[idx] = entries[idx].copy(cookies = header)
                persistAccounts()
            }
        }
    }

    private fun parseCookieHeader(header: String, into: MutableMap<String, String>) {
        header.split(';').forEach { part ->
            val name = part.substringBefore('=').trim()
            if (name.isNotEmpty()) into[name] = part.substringAfter('=', "").trim()
        }
    }

    const val ORIGIN = "https://www.youtube.com"
    private const val FALLBACK_CLIENT_VERSION = "2.20260901.00.00"
    private const val KEY_COOKIES = "cookies"
    private const val KEY_CLIENT_VERSION = "client_version"
    private const val KEY_VISITOR = "visitor"
    private const val KEY_STS = "signature_timestamp"
    private const val KEY_CONFIG_AT = "config_refreshed_at"
    private const val KEY_NAME = "name"
    private const val KEY_HANDLE = "handle"
    private const val KEY_AVATAR = "avatar"
    private const val KEY_ACCOUNTS = "accounts"
    private const val KEY_ACTIVE = "active_account"
}






/** How delegated brand-channel identity is presented on a request. */
internal enum class PostIdentityMode {
    /** onBehalfOfUser = full datasync token, X-Goog-PageId = page half. */
    Active,
    /** No delegation at all: act as the Google account's default identity. */
    None,
    /** onBehalfOfUser = page half only. */
    PageHalf,
    /** X-Goog-PageId = full datasync token. */
    FullHeader,
}

private val HYPE_WORD = Regex("(?i)\\bhype\\b")

/** Own label fields of a button/menu object (not its children's). */
private fun hypeLabelOf(obj: JSONObject): String? {
    for (key in listOf("title", "tooltip", "accessibilityText", "text", "label", "subtitle", "description")) {
        val v = obj.opt(key) ?: continue
        val s = when (v) {
            is String -> v
            is JSONObject -> v.optString("content").ifBlank { null }
                ?: v.optString("simpleText").ifBlank { null }
                ?: v.optJSONArray("runs")?.let { runs ->
                    buildString {
                        for (i in 0 until runs.length()) {
                            append(runs.optJSONObject(i)?.optString("text").orEmpty())
                        }
                    }.ifBlank { null }
                }
            else -> null
        }
        if (!s.isNullOrBlank()) return s.trim()
    }
    obj.optString("iconName").ifBlank { null }?.let { return it }
    obj.optJSONObject("icon")?.optString("iconType")?.ifBlank { null }?.let { return it }
    return null
}

/** Every own label field (title, subtitle, icon, ...), not just the
 *  first: a localized title must not hide an iconName of "HYPE" or the
 *  "Boost this rising creator" subtitle. */
private fun hypeLabelsOf(obj: JSONObject): List<String> {
    val out = mutableListOf<String>()
    for (key in listOf("title", "tooltip", "accessibilityText", "text", "label", "subtitle", "description")) {
        val v = obj.opt(key) ?: continue
        val str = when (v) {
            is String -> v
            is JSONObject -> v.optString("content").ifBlank { null }
                ?: v.optString("simpleText").ifBlank { null }
                ?: v.optJSONArray("runs")?.let { runs ->
                    buildString {
                        for (i in 0 until runs.length()) {
                            append(runs.optJSONObject(i)?.optString("text").orEmpty())
                        }
                    }.ifBlank { null }
                }
            else -> null
        }
        if (!str.isNullOrBlank()) out += str.trim()
    }
    obj.optString("iconName").ifBlank { null }?.let { out += it }
    obj.optJSONObject("icon")?.optString("iconType")?.ifBlank { null }?.let { out += it }
    return out
}

private val HYPE_POPUP_KEYS = setOf(
    "openPopupAction", "showSheetCommand", "modalEndpoint", "popup",
    "sheetViewModel", "confirmDialogRenderer", "dialogViewModel",
)

/** Server-supplied Hype paths are only ever plain lowercase youtubei
 *  segments (pdg/get_pdg_buy_flow, like/like, browse, ...). Anything
 *  else — traversal, query smuggling, uppercase, dots, hyphens — is
 *  not a path we will POST account credentials to. */
internal val HYPE_API_PATH_REGEX = Regex("^[a-z0-9_]+(/[a-z0-9_]+)*$")

internal fun hypeApiPathAllowed(path: String): Boolean =
    HYPE_API_PATH_REGEX.matches(path)

/** Normalize a server apiUrl to a youtubei path, or null if unusable. */
private fun hypeApiPath(apiUrl: String): String? {
    var path = apiUrl.trim()
    for (prefix in listOf(
        "https://www.youtube.com/youtubei/v1/", "https://youtube.com/youtubei/v1/",
        "/youtubei/v1/", "youtubei/v1/",
    )) {
        if (path.startsWith(prefix)) { path = path.removePrefix(prefix); break }
    }
    path = path.substringBefore('?').trim('/')
    if (!hypeApiPathAllowed(path) || path.contains("sign_in")) return null
    return path
}

/** Paths that open a panel/page rather than performing the action. */
private fun hypeIsPanelPath(path: String): Boolean =
    path == "browse" || path.startsWith("browse/") || path == "search" ||
        path.startsWith("share/") || path.contains("panel")

/** apiUrl from any commandMetadata flavour (web/android/...) or direct. */
private fun hypeCommandApiUrl(o: JSONObject): Pair<String, Boolean>? {
    o.optString("apiUrl").ifBlank { null }?.let { return it to true }
    val meta = o.optJSONObject("commandMetadata") ?: return null
    meta.optString("apiUrl").ifBlank { null }?.let { return it to true }
    val keys = meta.keys()
    while (keys.hasNext()) {
        val sub = meta.optJSONObject(keys.next()) ?: continue
        val url = sub.optString("apiUrl").ifBlank { null } ?: continue
        return url to sub.optBoolean("sendPost", true)
    }
    return null
}

/**
 * The direct innertubeCommand of a button object: apiUrl + endpoint body,
 * without descending into popup/sheet content (those inner buttons are
 * separate options, e.g. the points card).
 *
 * Device diag 2027-01-01 (2.3.6.107): the signed-in WEB overflow menu
 * offers Hype as a menuServiceItemRenderer with only a serviceEndpoint
 * key — the old capture (commandMetadata.webCommandMetadata.apiUrl +
 * sibling *Endpoint, browse/share paths rejected) refused it, so no
 * button appeared even though YouTube offered Hype. Capture now also
 * accepts: any commandMetadata flavour, apiUrl with a non-Endpoint
 * body, panel paths (browse/...) when [allowPanel] (exact Hype menu
 * item only, so a "#1 hyped" leaderboard badge never becomes a
 * button), and a bare serviceEndpoint carrying a known endpoint
 * object (feedback/browse/like/performCommentAction) whose path is
 * an established InnerTube convention. Unknown endpoint objects are
 * never given an invented path.
 */
private fun hypeDirectCommand(obj: JSONObject, allowPanel: Boolean = false): HypeOption? {
    var found: HypeOption? = null
    fun capture(
        path: String,
        body: JSONObject,
        clickTracking: String?,
        endpointKey: String? = null,
    ) {
        if (found != null) return
        val panel = hypeIsPanelPath(path)
        if (panel && !allowPanel) return
        found = HypeOption(
            label = hypeLabelOf(obj) ?: "Hype",
            apiPath = path,
            bodyJson = body.toString(),
            clickTracking = clickTracking,
            panel = panel,
            endpointKey = endpointKey,
        )
    }
    fun search(o: JSONObject, depth: Int) {
        if (found != null || depth > 8) return
        val ct = o.optString("clickTrackingParams").ifBlank { null }
        hypeCommandApiUrl(o)?.let { (apiUrl, sendPost) ->
            val path = hypeApiPath(apiUrl)
            if (path != null && (sendPost || hypeIsPanelPath(path))) {
                // Pick the endpoint sibling that belongs to this apiUrl,
                // never a client-only modalEndpoint (sending its
                // {modal:{...}} body is a 400) and never sign-in.
                val siblings = mutableListOf<String>()
                val keys = o.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k.endsWith("Endpoint") && k != "signInEndpoint" &&
                        k != "modalEndpoint" && o.optJSONObject(k) != null
                    ) siblings += k
                }
                siblings.sortByDescending { hypeEndpointScore(it, path) }
                for (k in siblings) {
                    o.optJSONObject(k)?.let { capture(path, it, ct, k) }
                    if (found != null) break
                }
                if (found == null) {
                    // apiUrl with no *Endpoint sibling: the rest of the
                    // command object is the body, verbatim.
                    val body = JSONObject()
                    val bk = o.keys()
                    while (bk.hasNext()) {
                        val k = bk.next()
                        if (k != "commandMetadata" && k != "clickTrackingParams" && k != "apiUrl") {
                            body.put(k, o.opt(k))
                        }
                    }
                    if (body.length() > 0) capture(path, body, ct)
                }
                if (found != null) return
            }
        }
        // Bare serviceEndpoint-style wrapper with no commandMetadata:
        // only endpoint objects with an established path convention.
        val known = listOf(
            "feedbackEndpoint" to "feedback",
            "browseEndpoint" to "browse",
            "performCommentActionEndpoint" to "comment/perform_comment_action",
        )
        for ((key, path) in known) {
            o.optJSONObject(key)?.let { capture(path, it, ct, key) }
            if (found != null) return
        }
        o.optJSONObject("likeEndpoint")?.let { ep ->
            val path = when (ep.optString("status")) {
                "DISLIKE" -> "like/dislike"
                "INDIFFERENT" -> "like/removelike"
                else -> "like/like"
            }
            capture(path, ep, ct, "likeEndpoint")
            if (found != null) return
        }
        val keys = o.keys()
        while (keys.hasNext() && found == null) {
            val k = keys.next()
            if (k in HYPE_POPUP_KEYS) continue
            when (val v = o.opt(k)) {
                is JSONObject -> search(v, depth + 1)
                is JSONArray -> for (i in 0 until v.length()) {
                    v.optJSONObject(i)?.let { search(it, depth + 1) }
                    if (found != null) break
                }
            }
        }
    }
    // Only the object's own command carriers, not arbitrary children.
    // The official app's overflow-menu Hype item (verified on device
    // 2027-01-01) may carry its command under any of these, or the
    // visited node may itself be the innertubeCommand.
    for (key in listOf(
        "onTap", "onTapCommand", "tapCommand", "serviceEndpoint", "command",
        "innertubeCommand", "navigationEndpoint", "endpoint", "action",
        "commandContext", "rendererContext",
    )) {
        obj.optJSONObject(key)?.let { search(it, 0) }
        if (found != null) break
    }
    if (found == null && obj.has("commandMetadata")) search(obj, 0)
    return found
}

/** How well an endpoint-object key matches an apiUrl path, for picking
 *  the right sibling when a command carries several *Endpoint objects. */
private fun hypeEndpointScore(key: String, path: String): Int {
    val k = key.removeSuffix("Endpoint").lowercase()
    val segments = path.split('/').filter { it.isNotBlank() }
    var score = 0
    for (seg in segments) {
        val token = seg.replace("_", "").lowercase()
        if (k == token) score += 4
        else if (k.contains(token) || token.contains(k)) score += 2
    }
    if (key in setOf(
            "feedbackEndpoint", "browseEndpoint", "likeEndpoint",
            "performCommentActionEndpoint", "getPanelEndpoint",
            "shareEndpoint", "subscribeEndpoint",
        )
    ) score += 1
    return score
}

private val HYPE_CLIENT_ONLY_KEYS = setOf(
    "modal", "popup", "openPopupAction", "showSheetCommand",
    "confirmDialogRenderer", "dialogViewModel", "sheetViewModel",
    "clickTrackingParams", "trackingParams", "commandMetadata",
)

/**
 * Ordered request-body candidates for one captured Hype command.
 *
 * Device evidence 2027-01-01: the button appears (signed-in WEB menu
 * serviceEndpoint captured) but tapping it answered
 * "400: INVALID_ARGUMENT" — the envelope was malformed. Renderer
 * endpoint objects are not universally request bodies verbatim:
 * feedbackEndpoint{feedbackToken} must send {feedbackTokens:[token]}
 * and performCommentActionEndpoint{action} must send {actions:[...]}
 * (both shapes already used by post-vote in this file), likeEndpoint
 * renames its status params to "params" and drops "status". So try
 * the established kind transform first when the kind is known, then
 * verbatim, then verbatim minus client-only fields, then the wrapped
 * {endpointKey: body} form. Callers advance to the next candidate
 * ONLY on an explicit 400 INVALID_ARGUMENT — a rejection the server
 * did not apply — never after a timeout or a 200, so a free hype can
 * never be spent twice by this list.
 */
internal fun hypeSendAttempts(option: HypeOption): List<Pair<String, JSONObject>> {
    val body = runCatching { JSONObject(option.bodyJson) }.getOrNull() ?: JSONObject()
    val out = LinkedHashMap<String, Pair<String, JSONObject>>()
    fun add(label: String, candidate: JSONObject) {
        if (candidate.length() == 0) return
        out.putIfAbsent(candidate.toString(), label to candidate)
    }
    fun copyWithout(vararg drop: String): JSONObject {
        val copy = JSONObject()
        val keys = body.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k !in drop) copy.put(k, body.opt(k))
        }
        return copy
    }
    // PDG buy flow (device diag 2027-01-01, 2.3.6.111): the signed-in
    // WEB menu Hype command is apiUrl pdg/get_pdg_buy_flow with body
    // {getPdgBuyFlowCommand:{params:...}}; sending that wrapper verbatim
    // answered 400 INVALID_ARGUMENT. GetPdgBuyFlowCommand's only field
    // is params (proto/schema references), and open-source clients send
    // {context, params} to pdg/get_pdg_buy_flow, whose response IS the
    // free-hype award result (hypeBuyFlowViewModel) — no second send.
    // So unwrap: {params} first, then the inner command fields, with
    // the known-bad verbatim wrapper only as a last resort.
    val pdgInner = body.optJSONObject("getPdgBuyFlowCommand")
        ?: body.keys().asSequence()
            .singleOrNull { it.endsWith("Command") }
            ?.let { body.optJSONObject(it) }
    if (pdgInner != null &&
        (option.apiPath.startsWith("pdg/") || body.has("getPdgBuyFlowCommand"))
    ) {
        pdgInner.optString("params").ifBlank { null }?.let { params ->
            add("pdgParams", JSONObject().put("params", params))
        }
        add("pdgUnwrapped", JSONObject(pdgInner.toString()))
    }
    when (option.endpointKey) {
        "feedbackEndpoint" -> body.optString("feedbackToken").ifBlank { null }?.let { token ->
            val transformed = copyWithout("feedbackToken")
            transformed.put("feedbackTokens", JSONArray().put(token))
            add("feedbackTokens", transformed)
        }
        "performCommentActionEndpoint" -> body.optString("action").ifBlank { null }?.let { action ->
            val transformed = copyWithout("action")
            transformed.put("actions", JSONArray().put(action))
            add("actions", transformed)
        }
        "likeEndpoint" -> {
            val params = when (body.optString("status")) {
                "DISLIKE" -> body.optString("dislikeParams")
                "INDIFFERENT" -> body.optString("removeLikeParams")
                else -> body.optString("likeParams")
            }.ifBlank { body.optString("params") }
            val transformed = copyWithout(
                "status", "likeParams", "dislikeParams", "removeLikeParams", "params",
            )
            if (params.isNotBlank()) transformed.put("params", params)
            add("likeParams", transformed)
        }
    }
    add("verbatim", JSONObject(body.toString()))
    val stripped = copyWithout(*HYPE_CLIENT_ONLY_KEYS.toTypedArray())
    add("stripped", stripped)
    if (body.has("status")) add("noStatus", copyWithout("status"))
    if (option.endpointKey == "signalServiceEndpoint" && body.has("actions")) {
        add("signalActions", JSONObject().put("actions", body.opt("actions")))
    }
    // A browse/panel body carrying only params may be a continuation.
    if (option.panel && body.length() == 1 && body.has("params")) {
        add("continuation", JSONObject().put("continuation", body.opt("params")))
    }
    option.endpointKey?.let { key ->
        add("wrapped", JSONObject().put(key, JSONObject(body.toString())))
    }
    return out.values.toList()
}

/** True only for an explicit HTTP-400 server rejection that was NOT
 *  applied: the one failure after which another envelope shape may be
 *  tried. The status must come from the typed HTTP error — message
 *  text alone (a 200 error payload, a 500 body quoting 400, a timeout
 *  string) never advances the shape list. */
internal fun isHypeInvalidArgument(error: Throwable): Boolean =
    error is InnerTubeHttpException && error.httpCode == 400 &&
        error.message.orEmpty().contains("INVALID_ARGUMENT")

/** Paid-flow labels that must NEVER be auto-sent: free hype only, no
 *  Jewels/purchase/payment command is ever triggered from a panel or
 *  buy-flow response. */
internal fun hypeIsPaidLabel(label: String): Boolean {
    val l = label.lowercase()
    return listOf(
        "jewel", "buy", "purchase", "pay", "paid", "price", "checkout",
        "super chat", "super thanks", "$", "€", "£", "¥",
    ).any { l.contains(it) }
}

/**
 * Server confirmation text from a pdg/get_pdg_buy_flow award response
 * (hypeBuyFlowViewModel title/subtitle, footer remaining-hypes text,
 * points entity), or null when the response carries no award marker —
 * the caller then surfaces a structural diagnostic instead of guessing.
 */
internal fun hypeAwardMessage(resp: JSONObject): String? {
    var title: String? = null
    var subtitle: String? = null
    var footer: String? = null
    var points: String? = null
    resp.walk { key, obj ->
        when (key) {
            "hypeBuyFlowViewModel" -> {
                if (title == null) title = obj.text("title")
                if (subtitle == null) subtitle = obj.text("subtitle")
                    ?: obj.text("description")
            }
            "hypeBuyFlowFooterViewModel" ->
                if (footer == null) footer = obj.text("belowButtonText")
            "hypePointsEntity" ->
                if (points == null) {
                    points = obj.optJSONObject("compactRollToNumber")
                        ?.optString("text")?.ifBlank { null }
                }
            "notificationActionRenderer", "alertRenderer" ->
                // A generic notification is not an award: only a
                // hype/points-bearing text counts as confirmation.
                if (subtitle == null) {
                    subtitle = (obj.text("responseText") ?: obj.text("text"))
                        ?.takeIf { hypeHasAwardMarker(it) }
                }
        }
    }
    val parts = listOfNotNull(subtitle, title, footer).distinct()
    if (parts.isNotEmpty()) return parts.joinToString(" ")
    return points?.let { "Hyped! $it hype points." }
}

/** Award wording: the confirmation must actually say hype/points were
 *  granted — any other toast ("Done", a purchase thanks) proves nothing
 *  about a free hype landing. */
internal fun hypeHasAwardMarker(text: String): Boolean {
    val l = text.lowercase()
    return "hype" in l || "point" in l
}

/** Confirmation text for a Hype send response, or null when the
 *  response carries no award marker (caller must not claim success
 *  wording from an arbitrary toast). */
internal fun hypeConfirmationMessage(resp: JSONObject): String? {
    var toast: String? = null
    resp.walk { key, obj ->
        if (toast == null && (key == "toastRenderer" || key == "notificationTextRenderer")) {
            toast = (obj.text("text") ?: obj.text("responseText"))
                ?.takeIf { hypeHasAwardMarker(it) && !hypeIsPaidLabel(it) }
        }
    }
    return toast ?: hypeAwardMessage(resp)
}

/** True when any text in a send response says the free weekly hypes
 *  are used up (the menu item stays offered, so this response is how
 *  exhaustion is learned when no remainder was recorded). */
internal fun hypeExhaustedInResponse(resp: JSONObject): Boolean {
    var found = false
    resp.forEachObject { obj ->
        if (!found) {
            for (key in listOf("title", "subtitle", "description", "text", "responseText", "belowButtonText", "message")) {
                val value = obj.text(key) ?: continue
                if (hypeIsExhaustedText(value)) { found = true; break }
            }
        }
    }
    return found
}

internal const val HYPE_EXHAUSTED_MESSAGE =
    "You've used all 3 free hypes this week. They reset on Monday."

/**
 * Extract the server-offered Hype action from a signed-in /next response.
 * Anonymous responses carry hype points/badges but no button (verified by
 * probe 2027-01-01: WEB+ANDROID, leaderboard videos, gl US/EG/DZ), so a
 * null here means YouTube did not offer Hype for this viewer/video.
 */
internal fun parseHypeOffer(
    next: JSONObject,
    clientName: String = "WEB",
    authMode: HypeAuthMode = HypeAuthMode.Signed,
): HypeOffer? {
    // Search the WHOLE response, not only videoPrimaryInfoRenderer's
    // menu: on the official Android app Hype lives in the overflow
    // (...) bottom sheet (Ask/Save/Download/Hype/Thanks/Report,
    // verified on device 2027-01-01), whose menu items can sit under
    // slim metadata / engagement structures the WEB primary-info menu
    // does not have. A hype-labelled node with a real POST command is
    // required either way, so points/badges alone never make a button.
    val options = mutableListOf<HypeOption>()
    fun visit(o: JSONObject, inHype: Boolean, inPaid: Boolean = false, depth: Int = 0) {
        if (depth > JSON_WALK_MAX_DEPTH) return
        val labels = hypeLabelsOf(o)
        // Free only, checked against EVERY label field of this node and
        // its ancestors: a "Hype" title with a "$4.99" / "Buy Jewels"
        // subtitle (or a paid card wrapping a hype-labelled button) is
        // a paid offer and must never become a sendable option.
        val paid = inPaid || labels.any { hypeIsPaidLabel(it) }
        // Short labels only: a long title/description merely containing
        // the word "hype" must never turn its command into the button.
        // Check EVERY label field: a localized title must not hide an
        // iconName of "HYPE" or the boost subtitle (2.3.6.106).
        val isHype = labels.any { l ->
            l.length <= 48 && !l.contains("leaderboard", ignoreCase = true) &&
                (HYPE_WORD.containsMatchIn(l) ||
                    l.contains("Boost this rising creator", ignoreCase = true))
        }
        if (!paid && (isHype || inHype)) {
            // Panel (browse) capture only for the exact Hype menu item
            // or its boost subtitle — never for a "#1 hyped" badge.
            val allowPanel = labels.any { l ->
                l.trim().equals("hype", ignoreCase = true) ||
                    l.contains("Boost this rising creator", ignoreCase = true)
            }
            hypeDirectCommand(o, allowPanel)?.let { opt ->
                // Keep the server's own hype label when it has one
                // ("Hype 2K points" on the points card); a bare icon
                // name or the boost subtitle becomes plain "Hype".
                val hypeLabel = labels
                    .filter { it.length <= 48 && HYPE_WORD.containsMatchIn(it) }
                    .maxByOrNull { it.length }
                    ?.takeUnless { it.equals("HYPE", ignoreCase = true) }
                val named = opt.copy(label = hypeLabel ?: "Hype", clientName = clientName, authMode = authMode.name)
                if (options.none { it.apiPath == named.apiPath && it.bodyJson == named.bodyJson }) {
                    options += named
                }
            }
        }
        val keys = o.keys()
        while (keys.hasNext()) {
            when (val v = o.opt(keys.next())) {
                is JSONObject -> visit(v, inHype || isHype, paid, depth + 1)
                is JSONArray -> for (i in 0 until v.length()) {
                    v.optJSONObject(i)?.let { visit(it, inHype || isHype, paid, depth + 1) }
                }
            }
        }
    }
    visit(next, false)
    if (options.isEmpty()) return null
    var points: String? = null
    next.walk { key, obj ->
        if (key == "hypePointsEntity" && points == null) {
            points = obj.optJSONObject("compactRollToNumber")?.optString("text")?.ifBlank { null }
                ?: obj.optJSONObject("compactRollFromNumber")?.optString("text")?.ifBlank { null }
        }
    }
    return HypeOffer(options, points)
}

/**
 * Send options inside a Hype panel response (the menu item only opened
 * the panel). Prefer hype/points-labelled direct commands; fall back to
 * a single non-cancel direct command. Cancel/close/dismiss and panel
 * paths are never send options.
 */
internal fun hypePanelOptions(
    panel: JSONObject,
    clientName: String,
    authMode: HypeAuthMode,
): List<HypeOption> {
    // Free hype only: a paid (Jewels/purchase) option is never a send
    // candidate, even when it is the only command in the response.
    parseHypeOffer(panel, clientName, authMode)?.options
        ?.filter { !it.panel && !hypeIsPaidLabel(it.label) }
        ?.takeIf { it.isNotEmpty() }?.let { return it }
    val candidates = mutableListOf<HypeOption>()
    fun visit(o: JSONObject, inPaid: Boolean = false, depth: Int = 0) {
        if (depth > JSON_WALK_MAX_DEPTH) return
        val labels = hypeLabelsOf(o)
        val label = labels.firstOrNull { it.length in 2..48 }
        // Paid wording in any label field (subtitle included) or on an
        // ancestor card poisons the whole subtree: free hype only.
        val paid = inPaid || labels.any { hypeIsPaidLabel(it) }
        val dismiss = paid || labels.any {
            it.trim().lowercase() in setOf("cancel", "close", "dismiss", "no thanks", "not now")
        }
        if (!dismiss && label != null) {
            hypeDirectCommand(o)?.takeIf { !it.panel }?.let { opt ->
                val named = opt.copy(label = label, clientName = clientName, authMode = authMode.name)
                if (candidates.none { it.apiPath == named.apiPath && it.bodyJson == named.bodyJson }) {
                    candidates += named
                }
            }
        }
        val keys = o.keys()
        while (keys.hasNext()) {
            when (val v = o.opt(keys.next())) {
                is JSONObject -> visit(v, paid, depth + 1)
                is JSONArray -> for (i in 0 until v.length()) v.optJSONObject(i)?.let { visit(it, paid, depth + 1) }
            }
        }
    }
    visit(panel)
    // No single-candidate fallback for a generic label ("Confirm",
    // "Send", "Thanks"): the lone command in a panel is only sendable
    // when its own label says hype/points/free. Anything else is not
    // provably the free hype, so nothing is sent.
    return candidates.filter {
        HYPE_WORD.containsMatchIn(it.label) || it.label.contains("point", ignoreCase = true) ||
            it.label.contains("free", ignoreCase = true) ||
            it.label.contains("Boost this rising creator", ignoreCase = true)
    }
}

object InnerTube {
    private const val BASE = "https://www.youtube.com/youtubei/v1/"
    private val JSON_TYPE = "application/json".toMediaType()


    internal fun postAny(
        endpoint: String,
        body: JSONObject,
        identityMode: PostIdentityMode = PostIdentityMode.Active,
        allowAuthRetry: Boolean = endpoint in AUTH_RETRY_READ_ENDPOINTS,
    ): JSONObject =
        // SID-only session (profile restored, no SAPISID): it cannot
        // sign requests, so reads go anonymous instead of dying with
        // NotSignedInException on every feed/comment load.
        if (Account.signedIn && Account.hasSapisid()) {
            post(endpoint, body, identityMode = identityMode, allowAuthRetry = allowAuthRetry)
        } else {
            post(endpoint, body, anonymous = true, allowAuthRetry = allowAuthRetry)
        }

    




    internal fun playerResponse(videoId: String): JSONObject = postAny(
        "player",
        JSONObject()
            .put("videoId", videoId)
            .put("contentCheckOk", true)
            .put("racyCheckOk", true),
    )

    internal fun post(
        endpoint: String,
        body: JSONObject,
        anonymous: Boolean = false,
        clickTrackingParams: String? = null,
        identityMode: PostIdentityMode = PostIdentityMode.Active,
        clientName: String = "WEB",
        clientVersionOverride: String? = null,
        clientIdHeader: String = "1",
        userAgent: String = Net.USER_AGENT,
        sendAuthorization: Boolean = true,
        webHeaders: Boolean = true,
        apiFormatVersion: Boolean = false,
        // Opt-in auth-refresh retry, defaulting on ONLY for known read
        // endpoints. Writes pass false explicitly; even a mistaken true
        // cannot retry a non-read endpoint (isAuthRetryAllowed gates it).
        allowAuthRetry: Boolean = endpoint in AUTH_RETRY_READ_ENDPOINTS,
    ): JSONObject {
        // A 401/403 usually means the stored session rotted (rotated cookies,
        // retired client version, aged visitor data). For idempotent reads,
        // refresh the web config once and retry before giving up — this
        // self-heals the "personalised feed went random" failure that used
        // to appear a few days after signing in. Writes never retry: the
        // first attempt may have landed despite the auth error.
        var refreshed = false
        while (true) {
            val auth = if (anonymous) null else Account.authorization() ?: throw NotSignedInException()
            val effectiveClientVersion = clientVersionOverride ?: Account.clientVersion()
            val pageId = if (anonymous) null else Account.activePageId
            val onBehalf = when (identityMode) {
                PostIdentityMode.None -> null
                PostIdentityMode.PageHalf -> pageId?.substringBefore("||")
                else -> pageId
            }
            val headerPageId = when (identityMode) {
                PostIdentityMode.None -> null
                PostIdentityMode.FullHeader -> pageId
                else -> pageId?.substringBefore("||")
            }
            body.put(
                "context",
                JSONObject().put(
                    "client",
                    JSONObject()
                        .put("clientName", clientName)
                        .put("clientVersion", effectiveClientVersion)
                        .put("hl", LanguageSettings.effectiveLanguageCode())
                        .put("gl", LanguageSettings.effectiveCountryCode())
                        .apply {
                            if (clientName == "ANDROID") {
                                put("androidSdkVersion", 35)
                                put("osName", "Android")
                                put("osVersion", "15")
                                put("platform", "MOBILE")
                            } else if (clientName == "IOS") {
                                put("deviceMake", "Apple")
                                put("deviceModel", "iPhone16,2")
                                put("osName", "iPhone")
                                put("osVersion", "18.3.1.22D72")
                                put("platform", "MOBILE")
                            } else if (clientName == "MWEB") {
                                put("platform", "MOBILE")
                                Account.visitorData()?.let { put("visitorData", it) }
                            } else {
                                Account.visitorData()?.let { put("visitorData", it) }
                            }
                        },
                ).apply {
                    // Brand-channel identity (#36): act on behalf of the channel
                    // the user picked for this Google account.
                    onBehalf?.let { put("user", JSONObject().put("onBehalfOfUser", it)) }
                    clickTrackingParams?.takeIf { it.isNotBlank() }?.let {
                        put("clickTracking", JSONObject().put("clickTrackingParams", it))
                    }
                },
            )
            val langCode = LanguageSettings.effectiveLanguageCode()
            val countryCode = LanguageSettings.effectiveCountryCode()
            val prefCookie = "PREF=hl=" + langCode + "&gl=" + countryCode
            val cookieVal = if (auth != null) "${Account.cookieHeader()}; $prefCookie" else prefCookie
            val request = Request.Builder()
                .url("$BASE$endpoint?prettyPrint=false&hl=$langCode&gl=$countryCode")
                .post(body.toString().toRequestBody(JSON_TYPE))
                .header("User-Agent", userAgent)
                .header("Accept-Language", "$langCode-$countryCode,$langCode;q=0.9,en-US;q=0.8,en;q=0.7")
                .header("Cookie", cookieVal)
                .apply { if (auth != null && sendAuthorization) header("Authorization", auth) }
                .apply {
                    // App clients never send web CORS headers and always
                    // send the API format version, whoever the caller is.
                    val appClient = clientName == "ANDROID" || clientName == "IOS"
                    if (webHeaders && !appClient) {
                        header("Origin", Account.ORIGIN)
                        header("X-Origin", Account.ORIGIN)
                        header("Referer", Account.ORIGIN + "/")
                    }
                    if (apiFormatVersion || appClient) header("X-Goog-Api-Format-Version", "2")
                }
                .header("X-Goog-AuthUser", "0")
                .header("X-Youtube-Client-Name", clientIdHeader)
                .header("X-Youtube-Client-Version", effectiveClientVersion)
                .apply {
                    if (clientName != "ANDROID" && clientName != "IOS") {
                        Account.visitorData()?.let { header("X-Goog-Visitor-Id", it) }
                    }
                }
                .apply {
                    // X-Goog-PageId is normally the page-id half of the
                    // datasync token ("<pageId>||<manager>"); onBehalfOfUser
                    // above carries the full token. PostIdentityMode varies
                    // this for the post-vote identity attempts.
                    if (auth != null) headerPageId?.let { header("X-Goog-PageId", it) }
                }
                .build()
            val result = Net.client.newCall(request).execute().use { r ->
                if (auth != null) Account.absorbSetCookies(r.headers("Set-Cookie"))
                val text = Account.readBodyCapped(r.body, 16L * 1024 * 1024)
                when {
                    r.code == 401 || r.code == 403 -> {
                        if (!anonymous && !refreshed && isAuthRetryAllowed(endpoint, allowAuthRetry)) null
                        else throw SessionRejectedException(
                            "YouTube rejected the session (${r.code}). " +
                                (innertubeHttpError(r.code, text) ?: "Try signing in again."),
                        )
                    }
                    // Keep the server's own error message/status: discarding
                    // the body turned every write failure into an opaque
                    // "YouTube returned 400" with no diagnosable reason.
                    r.code == 429 -> throw IOException("YouTube is rate-limiting requests. Wait a bit and try again.")
                    !r.isSuccessful -> throw InnerTubeHttpException(
                        r.code,
                        innertubeHttpError(r.code, text) ?: "YouTube returned ${r.code}",
                    )
                    // A 200 with an empty/HTML body (consent page) is a
                    // network-shaped failure, not a JSON crash for callers.
                    else -> runCatching { JSONObject(text) }
                        .getOrElse { throw IOException("Unexpected response from YouTube") }
                }
            }
            if (result != null) return result
            refreshed = true
            Account.refreshConfigIfStale(force = true)
        }
    }

    private const val MUSIC_BASE = "https://music.youtube.com/youtubei/v1/"
    private const val MUSIC_ORIGIN = "https://music.youtube.com"
    private const val WEB_REMIX_CLIENT_NAME = "67"
    private const val WEB_REMIX_CLIENT_VERSION = "1.20250101.01.00"

    internal fun postMusic(endpoint: String, body: JSONObject = JSONObject(), anonymous: Boolean = false): JSONObject {
        val auth = if (anonymous || !Account.signedIn) null else Account.authorization(MUSIC_ORIGIN)
        val clientContext = JSONObject()
            .put("clientName", "WEB_REMIX")
            .put("clientVersion", WEB_REMIX_CLIENT_VERSION)
            .put("hl", LanguageSettings.effectiveLanguageCode())
            .put("gl", LanguageSettings.effectiveCountryCode())
        Account.visitorData()?.let { clientContext.put("visitorData", it) }

        body.put(
            "context",
            JSONObject()
                .put("client", clientContext)
                .put("user", JSONObject().put("lockedSafetyMode", false))
        )

        val mlangCode = LanguageSettings.effectiveLanguageCode()
        val mcountryCode = LanguageSettings.effectiveCountryCode()
        val mprefCookie = "PREF=hl=" + mlangCode + "&gl=" + mcountryCode
        val mcookieVal = if (auth != null) "${Account.cookieHeader()}; $mprefCookie" else mprefCookie
        val reqBuilder = Request.Builder()
            .url("$MUSIC_BASE$endpoint?prettyPrint=false&hl=$mlangCode&gl=$mcountryCode")
            .post(body.toString().toRequestBody(JSON_TYPE))
            .header("User-Agent", Net.USER_AGENT)
            .header("Accept-Language", "$mlangCode-$mcountryCode,$mlangCode;q=0.9,en-US;q=0.8,en;q=0.7")
            .header("Origin", MUSIC_ORIGIN)
            .header("X-Origin", MUSIC_ORIGIN)
            .header("Referer", "$MUSIC_ORIGIN/")
            .header("X-YouTube-Client-Name", WEB_REMIX_CLIENT_NAME)
            .header("X-YouTube-Client-Version", WEB_REMIX_CLIENT_VERSION)
            .header("X-Goog-AuthUser", "0")
            .header("Cookie", mcookieVal)

        Account.visitorData()?.let { reqBuilder.header("X-Goog-Visitor-Id", it) }
        if (auth != null) {
            val merged = listOf(mprefCookie, Account.cookieHeader()).filter { it.isNotBlank() }.joinToString("; ")
            reqBuilder.header("Cookie", merged)
            reqBuilder.header("Authorization", auth)
        }

        Net.client.newCall(reqBuilder.build()).execute().use { r ->
            if (auth != null) Account.absorbSetCookies(r.headers("Set-Cookie"))
            val text = Account.readBodyCapped(r.body, 16L * 1024 * 1024)
            if (!r.isSuccessful) throw InnerTubeHttpException(r.code, "YouTube Music returned ${r.code}")
            return JSONObject(text)
        }
    }


    suspend fun musicHome(): List<MusicShelf> = withContext(Dispatchers.IO) {
        val root = postMusic("browse", JSONObject().put("browseId", "FEmusic_home"))
        parseMusicShelves(root)
    }


    suspend fun musicHistory(): List<VideoItem> = withContext(Dispatchers.IO) {
        if (!Account.signedIn) return@withContext emptyList()
        val root = runCatchingCancellable { postMusic("browse", JSONObject().put("browseId", "FEmusic_history")) }.getOrNull()
            ?: return@withContext emptyList()
        collectMusicSongs(root).distinctBy { it.id }
    }


    suspend fun musicLiked(): List<VideoItem> = withContext(Dispatchers.IO) {
        if (!Account.signedIn) return@withContext emptyList()
        val list = runCatchingCancellable { playlist("LM").videos.take(50) }
            .getOrElse {
                runCatchingCancellable { playlist("LL").videos.filter { isMusicTrack(it) }.take(50) }
                    .getOrDefault(emptyList())
            }
        list.map { it.copy(thumbnail = highResMusicThumbnail(it.thumbnail)) }
    }

    




    suspend fun musicLyrics(
        videoId: String,
        title: String,
        artist: String,
        durationSec: Long = 0L,
    ): LyricsDoc? = withContext(Dispatchers.IO) {
        val cleanTitle = title.replace(Regex("(?i)\\(official.*?\\)|\\[official.*?\\]|\\(audio\\)|\\[audio\\]|\\(video\\)|\\[video\\]|\\(lyric.*?\\)"), "")
            .replace(Regex("(?i)ft\\..*|feat\\..*"), "")
            .trim()
        val cleanArtist = artist.split(",", "·", "&", "feat.", "ft.", " - ").firstOrNull()?.trim() ?: artist.trim()


        var plainFallback: LyricsDoc? = null
        runCatchingCancellable {
            val encT = java.net.URLEncoder.encode(cleanTitle, "UTF-8")
            val encA = java.net.URLEncoder.encode(cleanArtist, "UTF-8")
            val url = "https://lrclib.net/api/get?track_name=$encT&artist_name=$encA"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "YTXTube/1.1 (https://github.com/Koustubh12345/YTXTube)")
                .build()
            Net.client.newCall(req).execute().use { r ->
                if (r.isSuccessful) {
                    val json = JSONObject(Account.readBodyCapped(r.body, 2L * 1024 * 1024))
                    json.optString("syncedLyrics").takeIf { it.isNotBlank() }?.let { lrc ->
                        val doc = parseLyrics(lrc)
                        if (doc.synced) return@withContext doc
                    }
                    json.optString("plainLyrics").takeIf { it.isNotBlank() }?.let { plain ->
                        plainFallback = parseLyrics(plain)
                    }
                }
            }
        }


        runCatchingCancellable {
            val nextBody = JSONObject().put("videoId", videoId)
            val nextResp = postMusic("next", nextBody)
            val tabs = nextResp.optJSONObject("contents")
                ?.optJSONObject("singleColumnMusicWatchNextResultsRenderer")
                ?.optJSONObject("tabbedRenderer")
                ?.optJSONObject("watchNextTabbedResultsRenderer")
                ?.optJSONArray("tabs")
            var lyricsBrowseId: String? = null
            if (tabs != null) {
                for (i in 0 until tabs.length()) {
                    val tab = tabs.optJSONObject(i)?.optJSONObject("tabRenderer") ?: continue
                    val endpoint = tab.optJSONObject("endpoint")?.optJSONObject("browseEndpoint")
                    val bId = endpoint?.optString("browseId")
                    val tName = tab.optString("title")
                    if (bId != null && (bId.startsWith("MPLYt") || tName.equals("Lyrics", ignoreCase = true))) {
                        lyricsBrowseId = bId
                        break
                    }
                }
            }
            if (lyricsBrowseId != null) {
                val browseResp = postMusic("browse", JSONObject().put("browseId", lyricsBrowseId))
                val sectionList = browseResp.optJSONObject("contents")
                    ?.optJSONObject("sectionListRenderer")
                    ?.optJSONArray("contents")
                val shelf = sectionList?.optJSONObject(0)?.optJSONObject("musicDescriptionShelfRenderer")
                val runs = shelf?.optJSONObject("description")?.optJSONArray("runs")
                if (runs != null && runs.length() > 0) {
                    val sb = java.lang.StringBuilder()
                    for (k in 0 until runs.length()) {
                        sb.append(runs.optJSONObject(k)?.optString("text").orEmpty())
                    }
                    val ytLyrics = sb.toString().trim()
                    if (ytLyrics.isNotBlank() && !ytLyrics.startsWith("Provided to YouTube by")) {
                        val doc = parseLyrics(ytLyrics)
                        if (doc.synced) return@withContext doc
                        if (plainFallback == null) plainFallback = doc
                    }
                }
            }
        }

        // One more chance at a synced match. This runs even when YouTube Music gave us plain
        // lyrics: a synced lrclib result is what drives the karaoke highlight.
        var foundSynced: LyricsDoc? = null
        runCatchingCancellable {
            val searchUrl = "https://lrclib.net/api/search?q=" +
                java.net.URLEncoder.encode("$cleanTitle $cleanArtist", "UTF-8")
            val searchReq = Request.Builder()
                .url(searchUrl)
                .header("User-Agent", "YTXTube/1.1 (https://github.com/Koustubh12345/YTXTube)")
                .build()
            Net.client.newCall(searchReq).execute().use { r ->
                if (!r.isSuccessful) return@runCatchingCancellable
                val text = Account.readBodyCapped(r.body, 8L * 1024 * 1024)
                if (!text.startsWith("[")) return@runCatchingCancellable
                val arr = JSONArray(text)
                var bestSynced: LyricsDoc? = null
                var bestDelta = Long.MAX_VALUE
                var plain: LyricsDoc? = null
                for (i in 0 until arr.length()) {
                    val entry = arr.optJSONObject(i) ?: continue
                    val doc = entry.optString("syncedLyrics").takeIf { it.isNotBlank() }?.let(::parseLyrics)
                    if (doc != null && doc.synced) {
                        val itemDuration = entry.optLong("duration", -1L)
                        val delta = if (durationSec > 0 && itemDuration > 0) {
                            kotlin.math.abs(itemDuration - durationSec)
                        } else {
                            0L
                        }
                        if (delta < bestDelta) {
                            bestDelta = delta
                            bestSynced = doc
                        }
                    }
                    if (plain == null) {
                        plain = entry.optString("plainLyrics").takeIf { it.isNotBlank() }?.let(::parseLyrics)
                    }
                }
                if (bestSynced != null) {
                    foundSynced = bestSynced
                } else if (plainFallback == null) {
                    plainFallback = plain
                }
            }
        }

        foundSynced?.let { return@withContext it }
        plainFallback?.let { return@withContext it }
        return@withContext null
    }

    



    private fun parseLyrics(raw: String): LyricsDoc {
        val timeTag = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?\\]")
        val timed = mutableListOf<LyricLine>()
        val plain = mutableListOf<String>()
        raw.lineSequence().forEach { row ->
            val matches = timeTag.findAll(row).toList()
            val text = row.replace(timeTag, "").trim()
            if (matches.isNotEmpty()) {
                if (text.isBlank()) return@forEach
                matches.forEach { m ->
                    val min = m.groupValues[1].toLongOrNull() ?: return@forEach
                    val sec = m.groupValues[2].toLongOrNull() ?: return@forEach
                    val fracRaw = m.groupValues[3]
                    val frac = when (fracRaw.length) {
                        0 -> 0L
                        1 -> fracRaw.toLong() * 100
                        2 -> fracRaw.toLong() * 10
                        else -> fracRaw.take(3).toLong()
                    }
                    timed += LyricLine(min * 60_000 + sec * 1000 + frac, text)
                }
            } else {

                if (text.isBlank() || row.trim().matches(Regex("^\\[[a-zA-Z#]+:.*]$"))) return@forEach
                plain += text
            }
        }
        return if (timed.isNotEmpty()) {
            LyricsDoc(timed.sortedBy { it.timeMs })
        } else {
            LyricsDoc(plain.map { LyricLine(-1, it) })
        }
    }

    







        private val SHORTS_TOPICS = listOf(
        "#shorts",
        "Trending shorts",
        "Viral shorts",
        "Funny shorts",
        "Gaming shorts",
        "Music shorts",
        "Entertainment shorts",
        "Tech shorts",
        "Shorts",
    )

    private suspend fun loadInfiniteShortsFallback(next: String?, sessionSeen: Set<String>): FeedPage {
        if (next == null) {
            val trending = runCatchingCancellable {
                YouTube.trending().videos.filter { it.durationSec in 1..180 && it.id !in sessionSeen }
            }.getOrNull()
            if (!trending.isNullOrEmpty()) {
                return FeedPage(trending, "anon_shorts:0:start")
            }
            val search = runCatchingCancellable {
                YouTube.search(SHORTS_TOPICS[0]).filter { it.durationSec in 1..180 && it.id !in sessionSeen }
            }.getOrDefault(emptyList())
            return FeedPage(search, "anon_shorts:1:start")
        }

        val parts = next.removePrefix("anon_shorts:").split(":", limit = 2)
        val idx = parts.getOrNull(0)?.toIntOrNull() ?: 0
        for (i in 0..3) {
            val topicIdx = (idx + i) % SHORTS_TOPICS.size
            val query = SHORTS_TOPICS[topicIdx]
            val items = runCatchingCancellable {
                YouTube.search(query).filter { it.durationSec in 1..180 && it.id !in sessionSeen }
            }.getOrNull()
            if (!items.isNullOrEmpty()) {
                val nextToken = "anon_shorts:${(topicIdx + 1) % SHORTS_TOPICS.size}:start"
                return FeedPage(items, nextToken)
            }
        }
        val randomFallback = runCatchingCancellable {
            YouTube.search(SHORTS_TOPICS.random()).filter { it.durationSec in 1..180 }
        }.getOrDefault(emptyList())
        return FeedPage(randomFallback, "anon_shorts:${(idx + 1) % SHORTS_TOPICS.size}:start")
    }

    suspend fun shorts(next: String? = null, sessionSeen: Set<String> = emptySet()): FeedPage = withContext(Dispatchers.IO) {
        val allSeen = SeenShorts.allSeen() + sessionSeen
        val result = LinkedHashMap<String, VideoItem>()
        var continuationToken: String? = null

        if (Account.signedIn) {
            val shelves = listOf("FEshorts", "FEwhat_to_watch", "FEsubscriptions", "FEhistory")
            if (next != null) {
                if (next.startsWith("shelf:")) {
                    val parts = next.removePrefix("shelf:").split(":", limit = 2)
                    var idx = parts.getOrNull(0)?.toIntOrNull() ?: 0
                    var token = parts.getOrNull(1)

                    var attempts = 0
                    while (result.size < 15 && attempts < 8) {
                        attempts++
                        if (!token.isNullOrBlank() && token != "start") {
                            val page = runCatchingCancellable {
                                parseShorts(post("browse", JSONObject().put("continuation", token)))
                            }.getOrNull()
                            if (page != null) {
                                val fresh = page.videos.filter { it.id !in allSeen }
                                fresh.forEach { result.putIfAbsent(it.id, it) }
                                token = page.next
                            } else {
                                token = null
                            }
                        } else {
                            idx = (idx + 1) % shelves.size
                            val shelf = shelves[idx]
                            val page = runCatchingCancellable {
                                parseShorts(post("browse", JSONObject().put("browseId", shelf)))
                            }.getOrNull()
                            if (page != null) {
                                val fresh = page.videos.filter { it.id !in allSeen }
                                fresh.forEach { result.putIfAbsent(it.id, it) }
                                token = page.next
                            }
                        }
                    }
                    continuationToken = if (!token.isNullOrBlank()) "shelf:$idx:$token" else "shelf:${(idx + 1) % shelves.size}:start"
                } else if (!next.startsWith("anon_shorts:")) {
                    val page = runCatchingCancellable {
                        parseShorts(post("browse", JSONObject().put("continuation", next)))
                    }.getOrNull()
                    if (page != null) {
                        val fresh = page.videos.filter { it.id !in allSeen }
                        fresh.forEach { result.putIfAbsent(it.id, it) }
                        continuationToken = page.next
                    }
                }
            } else {
                val pages = shelves.map { browseId ->
                    async(Dispatchers.IO) {
                        runCatchingCancellable {
                            parseShorts(post("browse", JSONObject().put("browseId", browseId)))
                        }.getOrNull()
                    }
                }.awaitAll().filterNotNull()

                pages.forEachIndexed { idx, p ->
                    val fresh = p.videos.filter { it.id !in allSeen }
                    fresh.forEach { result.putIfAbsent(it.id, it) }
                    if (continuationToken == null && !p.next.isNullOrBlank()) {
                        continuationToken = "shelf:$idx:${p.next}"
                    }
                }

                var currentToken = continuationToken
                var walkAttempts = 0
                // First page speed: don't hold the whole Shorts screen hostage
                // while walking shelves for a full 15 — a handful is enough to
                // start swiping; loadMore tops the feed up.
                while (result.size < 9 && walkAttempts < 3) {
                    walkAttempts++
                    if (currentToken != null && currentToken.startsWith("shelf:")) {
                        val parts = currentToken.removePrefix("shelf:").split(":", limit = 2)
                        val sIdx = parts.getOrNull(0)?.toIntOrNull() ?: 0
                        val sTok = parts.getOrNull(1)
                        if (!sTok.isNullOrBlank() && sTok != "start") {
                            val morePage = runCatchingCancellable {
                                parseShorts(post("browse", JSONObject().put("continuation", sTok)))
                            }.getOrNull()
                            if (morePage != null) {
                                val fresh = morePage.videos.filter { it.id !in allSeen }
                                fresh.forEach { result.putIfAbsent(it.id, it) }
                                currentToken = if (!morePage.next.isNullOrBlank()) "shelf:$sIdx:${morePage.next}" else "shelf:${(sIdx + 1) % shelves.size}:start"
                            } else {
                                currentToken = "shelf:${(sIdx + 1) % shelves.size}:start"
                            }
                        } else {
                            val shelf = shelves[(sIdx + 1) % shelves.size]
                            val morePage = runCatchingCancellable {
                                parseShorts(post("browse", JSONObject().put("browseId", shelf)))
                            }.getOrNull()
                            if (morePage != null) {
                                val fresh = morePage.videos.filter { it.id !in allSeen }
                                fresh.forEach { result.putIfAbsent(it.id, it) }
                                currentToken = if (!morePage.next.isNullOrBlank()) "shelf:${(sIdx + 1) % shelves.size}:${morePage.next}" else "shelf:${(sIdx + 2) % shelves.size}:start"
                            }
                        }
                    } else break
                }
                continuationToken = currentToken
            }

            if (result.isNotEmpty()) {
                return@withContext FeedPage(result.values.toList(), continuationToken ?: "shelf:0:start")
            }
        }

        val fallback = loadInfiniteShortsFallback(next, allSeen)
        fallback.videos.forEach { result.putIfAbsent(it.id, it) }
        FeedPage(result.values.toList(), fallback.next)
    }

    suspend fun newShorts(sessionSeen: Set<String>, token: String? = null): FeedPage = withContext(Dispatchers.IO) {
        val allSeen = SeenShorts.allSeen() + sessionSeen
        val result = LinkedHashMap<String, VideoItem>()
        var continuationToken: String? = null

        if (Account.signedIn) {
            val shelves = listOf("FEshorts", "FEwhat_to_watch", "FEsubscriptions", "FEhistory").shuffled()
            // Shelves are independent — fetch them concurrently instead of
            // one slow browse after another.
            val pages = shelves.map { browseId ->
                async(Dispatchers.IO) {
                    runCatchingCancellable {
                        parseShorts(post("browse", JSONObject().put("browseId", browseId)))
                    }.getOrNull()
                }
            }.awaitAll()
            for (page in pages) {
                if (page != null) {
                    val fresh = page.videos.filter { it.id !in allSeen }
                    fresh.forEach { result.putIfAbsent(it.id, it) }
                    if (continuationToken == null) continuationToken = page.next
                }
            }
        }
        if (result.size < 15) {
            val fallback = loadInfiniteShortsFallback(token, allSeen)
            fallback.videos.forEach { result.putIfAbsent(it.id, it) }
            if (continuationToken == null) continuationToken = fallback.next
        }
        FeedPage(result.values.toList(), continuationToken ?: "shelf:0:start")
    }

    internal fun parseShorts(root: JSONObject): FeedPage {
        var next: String? = root.optJSONObject("continuationEndpoint")
            ?.optJSONObject("continuationCommand")?.optString("token")?.ifBlank { null }
            ?: root.optJSONObject("continuationEndpoint")
                ?.optJSONObject("reelWatchSequenceEndpoint")?.optString("sequenceParams")?.ifBlank { null }
            ?: root.optString("continuation").takeIf { it.isNotBlank() }
        root.walk { key, obj ->
            if (key == "continuationItemRenderer" || key == "continuationItemViewModel") {
                obj.collectStrings("token").firstOrNull()?.let { next = it }
            }
        }
        return FeedPage(parseShortsItems(root), next)
    }

    /** Only the Shorts entries of a response (Shorts shelves, playlists, Watch Later…). */
    internal fun parseShortsItems(root: JSONObject): List<VideoItem> {
        val out = LinkedHashMap<String, VideoItem>()
        root.walk { key, obj ->
            when (key) {
                "reelItemRenderer" -> {
                    val id = obj.optString("videoId").ifBlank { return@walk }
                    val title = obj.text("headline") ?: obj.text("title") ?: "Short"
                    out.getOrPut(id) {
                        VideoItem(
                            id = id,
                            title = title,
                            channel = obj.text("shortBylineText")?.substringBefore(" • ").orEmpty(),
                            channelUrl = obj.collectStrings("browseId").firstOrNull { it.startsWith("UC") }
                                ?.let { "https://www.youtube.com/channel/$it" },
                            thumbnail = obj.bestThumbnailUrl() ?: feedThumbnailUrl(id),
                            avatar = null,
                            durationSec = obj.text("lengthText")?.let(::parseDuration) ?: 0L,
                            views = parseViews(obj.text("viewCountText")),
                            uploaded = null,
                        )
                    }
                }
                "shortsLockupViewModel" -> {
                    val endpoint = obj.optJSONObject("onTap")?.optJSONObject("innertubeCommand")
                    val entity = obj.optString("entityId")
                    val id = endpoint?.optJSONObject("reelWatchEndpoint")?.optString("videoId")
                        ?: endpoint?.optJSONObject("watchEndpoint")?.optString("videoId")
                        ?: obj.collectStrings("videoId").firstOrNull { it.length == 11 }
                        ?: entity.substringAfter("shorts-shelf-item-", entity).takeIf { it.length == 11 }
                        ?: return@walk
                    val meta = obj.optJSONObject("overlayMetadata")
                    val title = meta?.optJSONObject("primaryText")?.optString("content")?.ifBlank { null } ?: "Short"
                    val viewsText = meta?.optJSONObject("secondaryText")?.optString("content")
                    out.getOrPut(id) {
                        VideoItem(
                            id = id,
                            title = title,
                            channel = "",
                            channelUrl = null,
                            thumbnail = obj.bestThumbnailUrl() ?: feedThumbnailUrl(id),
                            avatar = null,
                            durationSec = 0L,
                            views = parseViews(viewsText),
                            uploaded = null,
                        )
                    }
                }

                "lockupViewModel" -> {
                    val command = obj.optJSONObject("rendererContext")?.optJSONObject("commandContext")
                        ?.optJSONObject("onTap")?.optJSONObject("innertubeCommand")
                        ?: obj.optJSONObject("onTap")?.optJSONObject("innertubeCommand")
                    val reel = command?.optJSONObject("reelWatchEndpoint")
                    val url = command?.optJSONObject("commandMetadata")
                        ?.optJSONObject("webCommandMetadata")?.optString("url").orEmpty()
                    val sources = obj.optJSONObject("contentImage")
                        ?.optJSONObject("thumbnailViewModel")
                        ?.optJSONObject("image")?.optJSONArray("sources")
                    val sample = sources?.optJSONObject((sources.length() - 1).coerceAtLeast(0))
                    val thumbWidth = sample?.optInt("width") ?: 0
                    val thumbHeight = sample?.optInt("height") ?: 0
                    val contentType = obj.optString("contentType")
                    val portrait = thumbWidth > 0 && thumbHeight > thumbWidth * 6 / 5
                    val isShort = reel != null || contentType.contains("SHORT", ignoreCase = true) ||
                        url.contains("/shorts/") || portrait
                    if (!isShort) return@walk
                    val id = reel?.optString("videoId")?.ifBlank { null }
                        ?: command?.optJSONObject("watchEndpoint")?.optString("videoId")?.ifBlank { null }
                        ?: obj.optString("contentId").takeIf { it.length == 11 }
                        ?: return@walk
                    val meta = obj.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
                    val title = meta?.optJSONObject("title")?.optString("content")?.ifBlank { null } ?: "Short"
                    val parts = mutableListOf<String>()
                    meta?.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")
                        ?.optJSONArray("metadataRows")?.let { rows ->
                            for (r in 0 until rows.length()) {
                                val ps = rows.optJSONObject(r)?.optJSONArray("metadataParts") ?: continue
                                for (p in 0 until ps.length()) {
                                    ps.optJSONObject(p)?.optJSONObject("text")
                                        ?.optString("content")?.ifBlank { null }?.let(parts::add)
                                }
                            }
                        }
                    val channel = parts.firstOrNull {
                        !it.contains("view") && !it.contains("ago") && !it.contains("watching")
                    }.orEmpty()
                    out.getOrPut(id) {
                        VideoItem(
                            id = id,
                            title = title,
                            channel = channel,
                            channelUrl = obj.collectStrings("browseId")
                                .firstOrNull { it.startsWith("UC") }
                                ?.let { "https://www.youtube.com/channel/$it" },
                            thumbnail = sources?.widestSourceUrl() ?: feedThumbnailUrl(id),
                            avatar = null,
                            durationSec = 0L,
                            views = parseViews(parts.firstOrNull { it.contains("view") }),
                            uploaded = null,
                        )
                    }
                }
                "videoRenderer" -> {
                    val id = obj.optString("videoId").ifBlank { return@walk }
                    val url = obj.optJSONObject("navigationEndpoint")
                        ?.optJSONObject("commandMetadata")
                        ?.optJSONObject("webCommandMetadata")?.optString("url").orEmpty()
                    val thumbs = obj.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                    val sample = thumbs?.optJSONObject((thumbs.length() - 1).coerceAtLeast(0))
                    val tw = sample?.optInt("width") ?: 0
                    val th = sample?.optInt("height") ?: 0
                    val portrait = tw > 0 && th > tw * 6 / 5
                    val shortStyle = obj.collectStrings("style").any { it == "SHORTS" } ||
                        url.contains("/shorts/") || portrait
                    if (!shortStyle) return@walk
                    out.getOrPut(id) {
                        VideoItem(
                            id = id,
                            title = obj.text("title") ?: "Short",
                            channel = obj.text("ownerText")?.substringBefore(" • ").orEmpty(),
                            channelUrl = obj.collectStrings("browseId").firstOrNull { it.startsWith("UC") }
                                ?.let { "https://www.youtube.com/channel/$it" },
                            thumbnail = obj.bestThumbnailUrl() ?: feedThumbnailUrl(id),
                            avatar = null,
                            durationSec = obj.text("lengthText")?.let(::parseDuration) ?: 0L,
                            views = parseViews(obj.text("viewCountText")),
                            uploaded = null,
                        )
                    }
                }
                "reelPlayerOverlayRenderer", "reelWatchEndpoint" -> {
                    val id = obj.optString("videoId").ifBlank {
                        obj.optJSONObject("reelWatchEndpoint")?.optString("videoId").orEmpty()
                    }
                    if (id.isNotBlank()) out.getOrPut(id) {
                        VideoItem(
                            id = id,
                            title = obj.text("headline") ?: "Short",
                            channel = "",
                            channelUrl = null,
                            thumbnail = obj.bestThumbnailUrl() ?: feedThumbnailUrl(id),
                            avatar = null,
                            durationSec = 0L,
                            views = -1,
                            uploaded = null,
                        )
                    }
                }
            }
        }
        return out.values.map { it.copy(isShort = true) }
    }

    internal fun collectMusicSongs(root: JSONObject): List<VideoItem> {
        val out = mutableListOf<VideoItem>()
        root.walk { key, obj ->
            if (key == "musicResponsiveListItemRenderer") {
                val vid = obj.optJSONObject("playlistItemData")?.optString("videoId")
                    ?: obj.optJSONObject("overlay")
                        ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                        ?.optJSONObject("content")
                        ?.optJSONObject("musicPlayButtonRenderer")
                        ?.optJSONObject("playNavigationEndpoint")
                        ?.optJSONObject("watchEndpoint")?.optString("videoId")
                if (!vid.isNullOrEmpty()) {
                    val flexCols = obj.optJSONArray("flexColumns")
                    val col0 = flexCols?.optJSONObject(0)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                    val col1 = flexCols?.optJSONObject(1)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                    val title = col0?.text("text") ?: "Track"
                    val artist = col1?.text("text") ?: "Unknown"
                    val thumb = highResMusicThumbnail(
                        obj.optJSONObject("thumbnail")
                            ?.optJSONObject("musicThumbnailRenderer")
                            ?.optJSONObject("thumbnail")?.thumbnails()?.lastOrNull()
                    )
                    out.add(
                        VideoItem(
                            id = vid,
                            title = title,
                            channel = artist,
                            channelUrl = null,
                            thumbnail = thumb,
                            avatar = null,
                            durationSec = 0L,
                            views = -1L,
                            uploaded = "YouTube Music",
                        )
                    )
                }
            } else if (key == "musicTwoRowItemRenderer") {
                val ep = obj.optJSONObject("navigationEndpoint")
                val vid = ep?.optJSONObject("watchEndpoint")?.optString("videoId")
                    ?.takeIf { it.isNotEmpty() }
                    ?: ep?.optJSONObject("browseEndpoint")?.optString("browseId")
                        ?.takeIf { it.startsWith("MPED") }?.removePrefix("MPED")
                if (!vid.isNullOrEmpty()) {
                    val title = obj.text("title") ?: "Track"
                    val subtitle = obj.text("subtitle") ?: ""
                    val thumb = highResMusicThumbnail(
                        obj.optJSONObject("thumbnailRenderer")
                            ?.optJSONObject("musicThumbnailRenderer")
                            ?.optJSONObject("thumbnail")?.thumbnails()?.lastOrNull()
                    )
                    out.add(
                        VideoItem(
                            id = vid,
                            title = title,
                            channel = subtitle,
                            channelUrl = null,
                            thumbnail = thumb,
                            avatar = null,
                            durationSec = 0L,
                            views = -1L,
                            uploaded = "YouTube Music",
                        )
                    )
                }
            } else if (key == "playlistPanelVideoRenderer") {
                val vid = obj.optString("videoId").takeIf { it.isNotEmpty() }
                if (!vid.isNullOrEmpty()) {
                    val title = obj.text("title") ?: "Track"
                    val artist = obj.text("longBylineText") ?: obj.text("shortBylineText") ?: ""
                    val thumb = highResMusicThumbnail(
                        obj.optJSONObject("thumbnail")?.thumbnails()?.lastOrNull()
                    )
                    out.add(
                        VideoItem(
                            id = vid,
                            title = title,
                            channel = artist,
                            channelUrl = null,
                            thumbnail = thumb,
                            avatar = null,
                            durationSec = 0L,
                            views = -1L,
                            uploaded = "YouTube Music",
                        )
                    )
                }
            }
        }
        return out
    }

    suspend fun resolveMusicItem(item: MusicShelfItem): VideoItem? = withContext(Dispatchers.IO) {
        if (!item.videoId.isNullOrEmpty()) {
            return@withContext item.toVideoItem()
        }
        val pid = item.playlistId
        if (!pid.isNullOrEmpty()) {
            runCatchingCancellable {
                val nextResp = postMusic("next", JSONObject().put("playlistId", pid))
                val songs = collectMusicSongs(nextResp)
                if (songs.isNotEmpty()) return@withContext songs.first()
            }
            runCatchingCancellable {
                val browseResp = postMusic("browse", JSONObject().put("browseId", if (pid.startsWith("VL")) pid else "VL$pid"))
                val songs = collectMusicSongs(browseResp)
                if (songs.isNotEmpty()) return@withContext songs.first()
            }
        }
        val bid = item.browseId
        if (!bid.isNullOrEmpty()) {
            runCatchingCancellable {
                val browseResp = postMusic("browse", JSONObject().put("browseId", bid))
                val songs = collectMusicSongs(browseResp)
                if (songs.isNotEmpty()) return@withContext songs.first()
            }
        }

        runCatchingCancellable {
            val q = "${item.title} ${item.subtitle}".trim()
            val results = YouTube.searchMusic(q)
            if (results.isNotEmpty()) return@withContext results.first()
        }
        null
    }

    



    suspend fun musicItemSongs(item: MusicShelfItem): List<VideoItem> = withContext(Dispatchers.IO) {
        val out = LinkedHashMap<String, VideoItem>()
        fun addAll(list: List<VideoItem>) {
            list.forEach { if (it.id.length == 11) out.putIfAbsent(it.id, it) }
        }

        val pid = item.playlistId
        val bid = item.browseId
        if (!pid.isNullOrEmpty()) {
            runCatchingCancellable { addAll(collectMusicSongs(postMusic("next", JSONObject().put("playlistId", pid)))) }
            if (out.isEmpty()) {
                runCatchingCancellable {
                    addAll(
                        collectMusicSongs(
                            postMusic("browse", JSONObject().put("browseId", if (pid.startsWith("VL")) pid else "VL$pid")),
                        ),
                    )
                }
            }
        }
        if (out.isEmpty() && !bid.isNullOrEmpty()) {
            runCatchingCancellable { addAll(collectMusicSongs(postMusic("browse", JSONObject().put("browseId", bid)))) }

            if (out.isEmpty() && bid.startsWith("UC")) {
                runCatchingCancellable {
                    val body = JSONObject().put("browseId", bid).put("params", "ggMGKgQIARAA")
                    addAll(collectMusicSongs(postMusic("browse", body)))
                }
            }
        }

        if (out.isEmpty() && !item.videoId.isNullOrEmpty()) {
            runCatchingCancellable {
                val body = JSONObject()
                    .put("videoId", item.videoId)
                    .put("playlistId", "RDAMVM${item.videoId}")
                addAll(collectMusicSongs(postMusic("next", body)))
            }
        }
        if (out.isEmpty()) {
            runCatchingCancellable {
                addAll(YouTube.searchMusic("${item.title} ${item.subtitle}".trim()).take(30))
            }
        }
        out.values.toList()
    }

    internal fun parseMusicShelves(root: JSONObject): List<MusicShelf> {
        val out = mutableListOf<MusicShelf>()
        val tabs = root.optJSONObject("contents")
            ?.optJSONObject("singleColumnBrowseResultsRenderer")
            ?.optJSONArray("tabs")
            ?: return out
        val sectionList = tabs.optJSONObject(0)
            ?.optJSONObject("tabRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("sectionListRenderer")
            ?.optJSONArray("contents")
            ?: return out

        for (i in 0 until sectionList.length()) {
            val section = sectionList.optJSONObject(i) ?: continue
            val carousel = section.optJSONObject("musicCarouselShelfRenderer")
            val plain = section.optJSONObject("musicShelfRenderer")
            val shelfObj = carousel ?: plain ?: continue

            val headerObj = shelfObj.optJSONObject("header")?.optJSONObject("musicCarouselShelfBasicHeaderRenderer")
                ?: shelfObj.optJSONObject("title")
            val title = headerObj?.text("title") ?: shelfObj.text("title") ?: continue
            val strapline = headerObj?.text("strapline")

            val contentsArr = shelfObj.optJSONArray("contents") ?: continue
            val items = mutableListOf<MusicShelfItem>()
            for (j in 0 until contentsArr.length()) {
                val itemObj = contentsArr.optJSONObject(j) ?: continue
                val twoRow = itemObj.optJSONObject("musicTwoRowItemRenderer")
                val responsive = itemObj.optJSONObject("musicResponsiveListItemRenderer")

                if (twoRow != null) {
                    val itemTitle = twoRow.text("title") ?: continue
                    val itemSub = twoRow.text("subtitle") ?: ""
                    val ep = twoRow.optJSONObject("navigationEndpoint")
                    val playEp = twoRow.optJSONObject("thumbnailOverlay")
                        ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                        ?.optJSONObject("content")
                        ?.optJSONObject("musicPlayButtonRenderer")
                        ?.optJSONObject("playNavigationEndpoint")
                    val watchEp = playEp?.optJSONObject("watchEndpoint") ?: ep?.optJSONObject("watchEndpoint")
                    val watchPlaylistEp = playEp?.optJSONObject("watchPlaylistEndpoint") ?: ep?.optJSONObject("watchPlaylistEndpoint")

                    val vid = watchEp?.optString("videoId")?.takeIf { it.isNotEmpty() }
                        ?: ep?.optJSONObject("browseEndpoint")?.optString("browseId")?.takeIf { it.startsWith("MPED") }?.removePrefix("MPED")
                    val playlistId = watchPlaylistEp?.optString("playlistId")?.takeIf { it.isNotEmpty() }
                        ?: watchEp?.optString("playlistId")?.takeIf { it.isNotEmpty() }
                        ?: ep?.optJSONObject("browseEndpoint")?.optString("browseId")?.takeIf { it.startsWith("VL") }?.removePrefix("VL")
                    val browseId = ep?.optJSONObject("browseEndpoint")?.optString("browseId")
                        ?.takeUnless { it.startsWith("MPED") }
                    val thumb = highResMusicThumbnail(
                        twoRow.optJSONObject("thumbnailRenderer")
                            ?.optJSONObject("musicThumbnailRenderer")
                            ?.optJSONObject("thumbnail")?.thumbnails()?.lastOrNull()
                    )
                    items.add(MusicShelfItem(itemTitle, itemSub, thumb, vid, browseId, playlistId))
                } else if (responsive != null) {
                    val playEp = responsive.optJSONObject("overlay")
                        ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                        ?.optJSONObject("content")
                        ?.optJSONObject("musicPlayButtonRenderer")
                        ?.optJSONObject("playNavigationEndpoint")
                    val vid = responsive.optJSONObject("playlistItemData")?.optString("videoId")
                        ?: playEp?.optJSONObject("watchEndpoint")?.optString("videoId")
                    val playlistId = responsive.optJSONObject("playlistItemData")?.optString("playlistId")
                        ?: playEp?.optJSONObject("watchEndpoint")?.optString("playlistId")
                        ?: playEp?.optJSONObject("watchPlaylistEndpoint")?.optString("playlistId")
                    val flexCols = responsive.optJSONArray("flexColumns")
                    val col0 = flexCols?.optJSONObject(0)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                    val col1 = flexCols?.optJSONObject(1)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                    val itemTitle = col0?.text("text") ?: continue
                    val itemSub = col1?.text("text") ?: ""
                    val thumb = highResMusicThumbnail(
                        responsive.optJSONObject("thumbnail")
                            ?.optJSONObject("musicThumbnailRenderer")
                            ?.optJSONObject("thumbnail")?.thumbnails()?.lastOrNull()
                    )
                    items.add(MusicShelfItem(itemTitle, itemSub, thumb, vid, null, playlistId))
                }
            }
            if (items.isNotEmpty()) {
                out.add(MusicShelf(title, strapline, items))
            }
        }
        return out
    }



    suspend fun browse(browseId: String, continuation: String? = null): FeedPage = withContext(Dispatchers.IO) {
        val body = if (continuation != null) JSONObject().put("continuation", continuation) else JSONObject().put("browseId", browseId)
        parseFeed(post("browse", body))
    }

    suspend fun home(next: String? = null) = browse("FEwhat_to_watch", next)

    





    private val POPULAR_TOPICS = listOf(
        "Trending",
        "Viral videos",
        "Must watch",
        "Popular videos",
        "Mind blowing discoveries",
        "Top music hits",
        "Tech & AI innovations",
        "Cinema & movie trailers",
        "Epic nature & wildlife",
        "Gaming highlights",
        "Amazing talents & skills",
        "Science & space exploration",
        "Stand-up comedy clips",
        "Documentary deep dives",
        "Greatest sports moments",
        "Creative animation",
        "Automotive & supercars",
        "World wonders & travel",
        "Top podcasts & interviews",
        "Interesting facts",
        "Live music performances",
        "Gadget reviews & setups",
    )

    private val anonSeenVideoIds = LinkedHashSet<String>()

    suspend fun homeFeed(next: String? = null): FeedPage = withContext(Dispatchers.IO) {
        // Signed in: stay strictly on the personalised FEwhat_to_watch feed.
        if (Account.signedIn) {
            val body = if (next != null && !next.startsWith("anon_feed:")) {
                JSONObject().put("continuation", next)
            } else {
                JSONObject().put("browseId", "FEwhat_to_watch")
            }
            val root = post("browse", body)
            val page = parseFeed(root, includeShorts = false)
            return@withContext FeedPage(
                page.videos,
                page.next,
                shorts = parseShortsItems(root).take(8),
                posts = page.posts,
            )
        }

        // Signed out only: load unlimited infinite feed
        loadAnonymousInfiniteHomeFeed(next)
    }

    private suspend fun loadAnonymousInfiniteHomeFeed(next: String?): FeedPage = kotlinx.coroutines.coroutineScope {
        // Initial page: deliver a dynamic, diverse, and unique mix each time
        if (next == null) {
            val randomTopics = POPULAR_TOPICS.shuffled().take(3)
            val trendingDeferred = async { runCatchingCancellable { YouTube.trending(null) }.getOrNull() }
            val shortsDeferred = async { runCatchingCancellable { shorts(null, emptySet()) }.getOrNull() }
            val topic1Deferred = async { runCatchingCancellable { YouTube.search(randomTopics[0]) }.getOrDefault(emptyList()) }
            val topic2Deferred = async { runCatchingCancellable { YouTube.search(randomTopics[1]) }.getOrDefault(emptyList()) }
            val topic3Deferred = async { runCatchingCancellable { YouTube.search(randomTopics[2]) }.getOrDefault(emptyList()) }

            val trendingVideos = trendingDeferred.await()?.videos.orEmpty()
            val list1 = topic1Deferred.await()
            val list2 = topic2Deferred.await()
            val list3 = topic3Deferred.await()

            val combined = ArrayList<VideoItem>()
            val maxLen = maxOf(trendingVideos.size, list1.size, list2.size, list3.size)
            for (i in 0 until maxLen) {
                if (i < trendingVideos.size) combined.add(trendingVideos[i])
                if (i < list1.size) combined.add(list1[i])
                if (i < list2.size) combined.add(list2[i])
                if (i < list3.size) combined.add(list3[i])
            }

            val unique = combined.distinctBy { it.id }
            val fresh = synchronized(anonSeenVideoIds) {
                unique.filter { it.id !in anonSeenVideoIds }
            }
            val result = if (fresh.size >= 12) fresh else unique

            synchronized(anonSeenVideoIds) {
                result.forEach { anonSeenVideoIds.add(it.id) }
                if (anonSeenVideoIds.size > 800) {
                    val excess = anonSeenVideoIds.size - 500
                    val iter = anonSeenVideoIds.iterator()
                    repeat(excess) { if (iter.hasNext()) { iter.next(); iter.remove() } }
                }
            }

            val nextIdx = (0 until POPULAR_TOPICS.size).random()
            val shelf = shortsDeferred.await()?.videos?.take(8).orEmpty()
            return@coroutineScope FeedPage(result, "anon_feed:$nextIdx:start", shorts = shelf)
        }

        // Continuing pagination token: "anon_feed:<topicIndexOrTrend>:<pageUrlOrMarker>"
        val parts = next.removePrefix("anon_feed:").split(":", limit = 2)
        val categoryOrIdx = parts.getOrNull(0) ?: "0"
        val cursor = parts.getOrNull(1)

        if (categoryOrIdx == "trend" && !cursor.isNullOrBlank() && cursor != "start") {
            val moreTrending = runCatchingCancellable { YouTube.trending(cursor) }.getOrNull()
            if (moreTrending != null && moreTrending.videos.isNotEmpty()) {
                val nextToken = if (!moreTrending.next.isNullOrBlank()) "anon_feed:trend:${moreTrending.next}" else "anon_feed:0:start"
                return@coroutineScope FeedPage(moreTrending.videos, nextToken)
            }
        }

        val topicIdx = categoryOrIdx.toIntOrNull() ?: 0
        val pageUrl = if (cursor == "start") null else cursor

        // Try consecutive topics to guarantee fresh results even if a query returns empty
        for (attempt in 0..3) {
            val currentIdx = (topicIdx + attempt) % POPULAR_TOPICS.size
            val query = POPULAR_TOPICS[currentIdx]
            val pageToFetch = if (attempt == 0) pageUrl else null

            val result = runCatchingCancellable { YouTube.searchPage(query, pageToFetch) }.getOrNull()
            if (result != null && result.videos.isNotEmpty()) {
                val filtered = synchronized(anonSeenVideoIds) {
                    result.videos.filter { it.id !in anonSeenVideoIds }
                }.ifEmpty { result.videos }

                synchronized(anonSeenVideoIds) {
                    filtered.forEach { anonSeenVideoIds.add(it.id) }
                }

                val nextToken = if (!result.next.isNullOrBlank()) {
                    "anon_feed:$currentIdx:${result.next}"
                } else {
                    val nextIdx = (currentIdx + 1) % POPULAR_TOPICS.size
                    "anon_feed:$nextIdx:start"
                }
                return@coroutineScope FeedPage(filtered, nextToken)
            }
        }

        // Infinite fallback: query a random topic so scrolling never terminates
        val randomTopic = POPULAR_TOPICS.random()
        val fallbackVideos = runCatchingCancellable { YouTube.search(randomTopic) }.getOrDefault(emptyList())
        val nextIdx = (topicIdx + 1) % POPULAR_TOPICS.size
        return@coroutineScope FeedPage(fallbackVideos, "anon_feed:$nextIdx:start")
    }

    suspend fun channelVideos(channelId: String, continuation: String? = null): FeedPage = withContext(Dispatchers.IO) {
        val body = if (continuation != null) JSONObject().put("continuation", continuation)
        else JSONObject().put("browseId", channelId).put("params", CHANNEL_VIDEOS_TAB)
        val root = postAny("browse", body)
        val page = parseFeed(root)
        val header = if (continuation == null) parseChannelHeader(root) else null
        FeedPage(page.videos, page.next, header)
    }

    suspend fun channelLive(channelId: String, continuation: String? = null): FeedPage = withContext(Dispatchers.IO) {
        val body = if (continuation != null) JSONObject().put("continuation", continuation)
        else JSONObject().put("browseId", channelId).put("params", CHANNEL_LIVE_TAB)
        val root = postAny("browse", body)
        val page = parseFeed(root)
        FeedPage(page.videos, page.next)
    }

    internal suspend fun channelCommunity(
        channelId: String,
        continuation: String? = null,
        identityMode: PostIdentityMode = PostIdentityMode.Active,
    ): CommunityPage = withContext(Dispatchers.IO) {
        if (continuation != null) {
            val root = postAny("browse", JSONObject().put("continuation", continuation), identityMode)
            return@withContext parseCommunity(root)
        }
        // 1) Try legacy "community" tab param first.
        val direct = runCatching {
            val root = postAny("browse", JSONObject().put("browseId", channelId).put("params", CHANNEL_COMMUNITY_TAB), identityMode)
            parseCommunity(root)
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull()
        if (direct != null && direct.posts.isNotEmpty()) return@withContext direct

        // 2) Fallback: read the channel's real "Posts" / "Community" tab params from its main page.
        val channelRoot = postAny("browse", JSONObject().put("browseId", channelId), identityMode)
        val inline = parseCommunity(channelRoot)
        if (inline.posts.isNotEmpty()) return@withContext inline

        var tabParams: String? = null
        channelRoot.walk { key, obj ->
            if (tabParams == null && key == "tabRenderer") {
                val title = obj.optString("title").lowercase()
                val url = obj.optJSONObject("endpoint")
                    ?.optJSONObject("commandMetadata")
                    ?.optJSONObject("webCommandMetadata")
                    ?.optString("url")
                    .orEmpty()
                    .lowercase()
                if (title.contains("post") || title.contains("communit") ||
                    title.contains("منشور") || title.contains("منتد") ||
                    url.endsWith("/posts") || url.endsWith("/community")
                ) {
                    tabParams = obj.optJSONObject("endpoint")
                        ?.optJSONObject("browseEndpoint")
                        ?.optString("params")
                        ?.takeIf { it.isNotBlank() }
                }
            }
        }
        val params = tabParams ?: return@withContext direct ?: CommunityPage(emptyList(), null)
        val tabRoot = postAny("browse", JSONObject().put("browseId", channelId).put("params", params), identityMode)
        parseCommunity(tabRoot)
    }

    suspend fun channelShorts(channelId: String, continuation: String? = null): FeedPage = withContext(Dispatchers.IO) {
        val body = if (continuation != null) JSONObject().put("continuation", continuation)
        else JSONObject().put("browseId", channelId).put("params", CHANNEL_SHORTS_TAB)
        parseShorts(postAny("browse", body))
    }


    private const val CHANNEL_VIDEOS_TAB = "EgZ2aWRlb3PyBgQKAjoA"
    private const val CHANNEL_SHORTS_TAB = "EgZzaG9ydHPyBgUKA5oBAA%3D%3D"
    private const val CHANNEL_LIVE_TAB = "EgZzdHJlYW1z8gYECgJ6AA%3D%3D"
    private const val CHANNEL_COMMUNITY_TAB = "Egljb21tdW5pdHnyBgQKAkoA"
    suspend fun subscriptionsFeed(next: String? = null) = browse("FEsubscriptions", next)
    suspend fun history(next: String? = null) = browse("FEhistory", next)
    suspend fun playlist(id: String, next: String? = null) = browse("VL$id", next)


    suspend fun channelAvatarUrl(channelId: String): String? = withContext(Dispatchers.IO) {
        val root = postAny("browse", JSONObject().put("browseId", channelId))
        parseChannelAvatar(root.optJSONObject("header"))
    }

    internal fun parseChannelAvatar(header: JSONObject?): String? {
        if (header == null) return null
        var url: String? = null
        header.walk { key, obj ->
            if (url != null) return@walk
            if (key == "avatarViewModel" || key == "decoratedAvatarViewModel") {
                obj.optJSONObject("image")?.optJSONArray("sources")?.widestSourceUrl()?.let { url = it }
            }
        }
        return url?.let { normalizeChannelAvatarUrl(absoluteUrl(it)) }
    }

    suspend fun channels(): List<ChannelRef> = withContext(Dispatchers.IO) {
        val out = LinkedHashMap<String, ChannelRef>()
        post("browse", JSONObject().put("browseId", "FEchannels")).walk { key, obj ->
            if (key == "channelRenderer" || key == "gridChannelRenderer") {
                val id = obj.optString("channelId").ifBlank { return@walk }
                out.getOrPut(id) {
                    ChannelRef(id, obj.text("title") ?: "", obj.thumbnails()?.lastOrNull()?.let(::absoluteUrl))
                }
            }
        }
        out.values.toList()
    }

    suspend fun playlists(): List<PlaylistRef> = withContext(Dispatchers.IO) {
        val out = LinkedHashMap<String, PlaylistRef>()

        fun collect(root: JSONObject) {
            root.walk { key, obj ->
                when (key) {
                    "gridPlaylistRenderer", "playlistRenderer" -> {
                        val id = obj.optString("playlistId").ifBlank { return@walk }
                        out.getOrPut(id) {
                            PlaylistRef(id, obj.text("title") ?: "", obj.thumbnails()?.lastOrNull()?.let(::absoluteUrl), obj.text("videoCountText") ?: obj.text("videoCountShortText"))
                        }
                    }
                    "lockupViewModel" -> {
                        val id = obj.optString("contentId")
                        // Playlist lockups: typed ones, plus untyped ones
                        // whose id is playlist-shaped (video ids are 11
                        // chars; playlist ids are longer PL/VL/UU/OLAK ids).
                        // The aggregation page alone returned only one of
                        // the user's playlists — sections arrive untyped.
                        val playlistShaped = id.length > 12 &&
                            (id.startsWith("PL") || id.startsWith("VL") || id.startsWith("UU") || id.startsWith("OL"))
                        if (obj.optString("contentType") == "LOCKUP_CONTENT_TYPE_PLAYLIST" || playlistShaped) {
                            if (id.isBlank()) return@walk
                            val meta = obj.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
                            out.getOrPut(id) {
                                PlaylistRef(
                                    id = id,
                                    title = meta?.optJSONObject("title")?.optString("content").orEmpty(),
                                    thumbnail = obj.firstImageSource(),
                                    subtitle = obj.collectStrings("text").firstOrNull { it.contains("video", ignoreCase = true) },
                                )
                            }
                        }
                    }
                }
            }
        }

        // The aggregation page alone can come back thin (a single section),
        // so merge the library page too — both embed the account's created
        // and saved playlists — and follow one shelf continuation.
        val seenContinuations = HashSet<String>()
        for (browseId in listOf("FEplaylist_aggregation", "FElibrary")) {
            val first = runCatchingCancellable { post("browse", JSONObject().put("browseId", browseId)) }.getOrNull() ?: continue
            collect(first)
            var token: String? = null
            first.walk { key, obj ->
                if (token == null && (key == "continuationCommand" || key == "nextContinuationData")) {
                    token = obj.optString("token").ifBlank { obj.optString("continuation") }.ifBlank { null }
                }
            }
            val t = token
            if (t != null && seenContinuations.add(t)) {
                runCatchingCancellable {
                    post("browse", JSONObject().put("browseId", browseId).put("continuation", t))
                }.getOrNull()?.let(::collect)
            }
        }
        out.values.filterNot { it.id == "WL" || it.id == "LL" }
    }


    /** Client contexts that plausibly carry the overflow-menu Hype item,
     *  in hunt order. The offer is captured verbatim and the send reuses
     *  the originating context. */
    private data class HypeClient(
        val name: String, val version: String?, val idHeader: String, val ua: String,
        val authMode: HypeAuthMode = HypeAuthMode.Signed,
        val label: String = name,
    ) {
        val appClient get() = name == "ANDROID" || name == "IOS"
    }

    // Current official-app versions (Dec 2026 builds); the retired
    // 20.10.x contexts answered 400 signed-in on device (2.3.6.106 diag).
    private val androidHype = HypeClient("ANDROID", "21.47.483", "3",
        "com.google.android.youtube/21.47.483 (Linux; U; Android 15) gzip")
    private val iosHype = HypeClient("IOS", "21.47.6", "5",
        "com.google.ios.youtube/21.47.6 (iPhone16,2; U; CPU iOS 18_3_1 like Mac OS X;)")
    private val hypeClients = listOf(
        androidHype,
        androidHype.copy(authMode = HypeAuthMode.CookiesOnly, label = "ANDROID-nc"),
        androidHype.copy(authMode = HypeAuthMode.Anonymous, label = "ANDROID-anon"),
        HypeClient("MWEB", null, "2",
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"),
        iosHype,
        iosHype.copy(authMode = HypeAuthMode.CookiesOnly, label = "IOS-nc"),
    )

    private fun postHypeClient(
        endpoint: String,
        body: JSONObject,
        client: HypeClient,
        identityMode: PostIdentityMode = PostIdentityMode.Active,
        clickTrackingParams: String? = null,
    ): JSONObject = post(
        endpoint, body,
        anonymous = client.authMode == HypeAuthMode.Anonymous,
        clickTrackingParams = clickTrackingParams,
        identityMode = identityMode,
        clientName = client.name,
        clientVersionOverride = client.version,
        clientIdHeader = client.idHeader,
        userAgent = client.ua,
        sendAuthorization = client.authMode == HypeAuthMode.Signed,
        webHeaders = !client.appClient,
        apiFormatVersion = client.appClient,
        allowAuthRetry = false,
    )

    private fun hypeNextBody(videoId: String) = JSONObject()
        .put("videoId", videoId)
        .put("contentCheckOk", true)
        .put("racyCheckOk", true)

    suspend fun videoState(videoId: String): VideoAccountState = withContext(Dispatchers.IO) {
        val next = post("next", hypeNextBody(videoId))
        var like = LikeStatus.None
        var subscribed: Boolean? = null
        var channelId: String? = null
        next.walk { key, obj ->
            when (key) {
                "likeStatusEntity" -> like = when (obj.optString("likeStatus")) {
                    "LIKE" -> LikeStatus.Like
                    "DISLIKE" -> LikeStatus.Dislike
                    else -> like
                }
                "subscribeButtonRenderer" -> {
                    // First one is this video's channel; later ones belong
                    // to related videos and overwrote it with false.
                    if (subscribed == null && obj.has("subscribed")) subscribed = obj.optBoolean("subscribed")
                    if (channelId == null) obj.optString("channelId").ifBlank { null }?.let { channelId = it }
                }
                "subscriptionStateEntity" -> if (subscribed == null && obj.has("subscribed")) subscribed = obj.optBoolean("subscribed")
                "videoOwnerRenderer" -> obj.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
                    ?.optString("browseId")?.takeIf { it.startsWith("UC") }?.let { if (channelId == null) channelId = it }
            }
        }
        // Hype is offered in the signed-in WEB /next overflow menu
        // (device-verified 2027-01-01, 2.3.6.108: button appears and
        // works on eligible videos). The temporary diagnostic hunt
        // across ANDROID/MWEB/IOS contexts never found an offer there
        // and cost up to seven extra /next requests on every
        // ineligible video, so it was removed with the diagnostic
        // toast (2.3.6.109): parse the WEB response already fetched
        // above, no extra requests. No offer in the menu = no button.
        // YouTube still offers the item after the 3 free weekly hypes
        // are used (user report 2027-01-01), so a recorded remainder
        // of 0 for this week suppresses the offer too.
        val hype = if (HypeAllowance.exhausted()) null else parseHypeOffer(next)
        VideoAccountState(like, subscribed, channelId, hype = hype)
    }

    /**
     * Send one free Hype exactly as the server offered it (apiUrl +
     * endpoint body verbatim). Returns YouTube's own confirmation text
     * when the response carries one. Hype cannot be undone and counts
     * against the viewer's 3 free hypes/week, so callers confirm first
     * and never retry blindly.
     */
    suspend fun sendHype(option: HypeOption): String? = withContext(Dispatchers.IO) {
        // Re-check at send time, not only at capture: free hype only,
        // and only to an allowlisted youtubei path. Applies to the
        // entry option and again to any panel-chosen follow-up.
        fun checkSendable(opt: HypeOption) {
            if (hypeIsPaidLabel(opt.label)) {
                throw IOException("Hype option is paid; nothing was sent.")
            }
            if (!hypeApiPathAllowed(opt.apiPath)) {
                throw IOException("Hype option path is not allowed; nothing was sent.")
            }
        }
        checkSendable(option)
        val client = hypeClients.firstOrNull {
            it.name == option.clientName && it.authMode.name == option.authMode
        } ?: hypeClients.firstOrNull { it.name == option.clientName }
        fun postBody(opt: HypeOption, body: JSONObject): JSONObject = if (client != null) {
            postHypeClient(
                opt.apiPath,
                body,
                client,
                clickTrackingParams = opt.clickTracking,
            )
        } else {
            post(
                opt.apiPath,
                body,
                clickTrackingParams = opt.clickTracking,
                allowAuthRetry = false,
            )
        }
        fun throwIfError(resp: JSONObject) {
            resp.optJSONObject("error")?.let { err ->
                val message = err.optString("message").ifBlank { null }
                    ?: err.optString("status").ifBlank { null }
                    ?: "YouTube refused the hype."
                if (hypeIsExhaustedText(message)) {
                    HypeAllowance.record(0)
                    throw IOException(HYPE_EXHAUSTED_MESSAGE)
                }
                throw IOException(message)
            }
        }
        // Try envelope shapes in order, advancing ONLY on an explicit
        // 400 INVALID_ARGUMENT (server rejected it, hype not spent).
        // Any other failure — timeout, auth, 200-with-error — stops
        // immediately so a free hype can never be sent twice.
        fun postOption(opt: HypeOption): JSONObject {
            checkSendable(opt)
            val attempts = hypeSendAttempts(opt)
            val tried = mutableListOf<String>()
            var lastError: IOException? = null
            for ((label, body) in attempts) {
                tried += label
                try {
                    val resp = postBody(opt, body)
                    throwIfError(resp)
                    return resp
                } catch (e: IOException) {
                    if (hypeIsExhaustedText(e.message.orEmpty())) {
                        HypeAllowance.record(0)
                        throw IOException(HYPE_EXHAUSTED_MESSAGE)
                    }
                    if (!isHypeInvalidArgument(e)) throw e
                    lastError = e
                }
            }
            val bodyKeys = runCatching {
                JSONObject(opt.bodyJson).keys().asSequence().take(8).joinToString(",")
            }.getOrDefault("-")
            throw IOException(
                "${lastError?.message ?: "YouTube refused the hype."} " +
                    "[hype ${opt.apiPath} ep=${opt.endpointKey ?: "-"} " +
                    "keys=$bodyKeys tried=${tried.joinToString(",")}]",
            )
        }
        var sentOption = option
        var resp = postOption(option)
        if (option.panel || option.apiPath.contains("panel")) {
            // The menu item only opened the Hype panel: capture the
            // real send command from its response and send exactly
            // once (prefer a free/default option when several).
            val authMode = HypeAuthMode.entries.firstOrNull { it.name == option.authMode }
                ?: HypeAuthMode.Signed
            val inner = hypePanelOptions(resp, option.clientName, authMode)
                .filter { !it.panel }
            if (inner.isEmpty()) {
                if (hypeExhaustedInResponse(resp)) {
                    HypeAllowance.record(0)
                    throw IOException(HYPE_EXHAUSTED_MESSAGE)
                }
                hypeConfirmationMessage(resp)?.let {
                    HypeAllowance.recordFromMessage(it)
                    return@withContext it
                }
                val respKeys = resp.keys().asSequence().take(8).joinToString(",")
                throw IOException(
                    "Hype panel opened but no send command was offered. " +
                        "[hype ${option.apiPath} ep=${option.endpointKey ?: "-"} resp=$respKeys]",
                )
            }
            // Free only: hypePanelOptions already drops paid-labelled
            // commands; prefer an explicitly free option when several.
            val chosen = inner.firstOrNull { it.label.contains("free", ignoreCase = true) }
                ?: inner.firstOrNull { !hypeIsPaidLabel(it.label) }
                ?: throw IOException(
                    "Hype panel offered only paid options; nothing was sent.",
                )
            sentOption = chosen
            resp = postOption(chosen)
        }
        // pdg/get_pdg_buy_flow IS the award: its response carries the
        // result, and no follow-up command from it is ever sent (a
        // buy-flow response may also carry paid Jewels options).
        // Only an award-marked confirmation counts; a generic toast
        // does not prove the free hype landed.
        val confirmation = hypeConfirmationMessage(resp)
        if (confirmation != null) {
            // The grant names the remainder ("You can hype 2 more
            // times this week"); recording 0 hides the button even
            // though YouTube keeps offering the menu item.
            HypeAllowance.recordFromMessage(confirmation)
            confirmation
        } else if (hypeExhaustedInResponse(resp)) {
            HypeAllowance.record(0)
            throw IOException(HYPE_EXHAUSTED_MESSAGE)
        } else {
            if (sentOption.apiPath.startsWith("pdg/")) {
                val respKeys = resp.keys().asSequence().take(10).joinToString(",")
                throw IOException(
                    "Hype response not recognized — check before retrying. " +
                        "[hype ${sentOption.apiPath} resp=$respKeys]",
                )
            }
            null
        }
    }

    suspend fun channelSubscribed(channelId: String): Boolean? = withContext(Dispatchers.IO) {
        var subscribed: Boolean? = null
        post("browse", JSONObject().put("browseId", channelId)).walk { key, obj ->
            if ((key == "subscribeButtonRenderer" || key == "subscriptionStateEntity") && obj.has("subscribed") && subscribed == null) {
                subscribed = obj.optBoolean("subscribed")
            }
        }
        subscribed
    }



    suspend fun setLike(videoId: String, status: LikeStatus) = withContext(Dispatchers.IO) {
        val endpoint = when (status) {
            LikeStatus.Like -> "like/like"
            LikeStatus.Dislike -> "like/dislike"
            LikeStatus.None -> "like/removelike"
        }
        post(endpoint, JSONObject().put("target", JSONObject().put("videoId", videoId)), allowAuthRetry = false)
        Unit
    }

    /**
     * Rate a community post on the server. The renderer supplies a
     * likeEndpoint (status + target + likeParams) on its toggle buttons
     * when signed in; reuse that exact target/params, falling back to a
     * postId target when the surface didn't carry endpoints.
     */
    suspend fun setPostLike(post: CommunityPost, status: LikeStatus) = withContext(Dispatchers.IO) {
        // Third attempt at this bug: a 200 (even without an error payload)
        // does not prove the vote landed — the home surface silently
        // no-ops some body shapes, so the like vanished on app restart
        // while the session store masked it in-session. Verify after
        // writing by re-reading the post's server voteStatus, and retry
        // with alternative body shapes (set-state, so idempotent) before
        // giving up and letting the UI roll back with a real error.
        // Re-read the post first so target/params/clickTracking are bound
        // to the current session and surface, not a stale feed copy.
        val fresh = runCatchingCancellable { fetchFreshPost(post) }.getOrNull()
        val effective = if (fresh != null && (fresh.likeTarget != null || fresh.likeParams != null)) {
            post.copy(
                likeTarget = fresh.likeTarget ?: post.likeTarget,
                likeParams = fresh.likeParams ?: post.likeParams,
                dislikeParams = fresh.dislikeParams ?: post.dislikeParams,
                removeLikeParams = fresh.removeLikeParams ?: post.removeLikeParams,
                likeClickTracking = fresh.likeClickTracking ?: post.likeClickTracking,
                dislikeClickTracking = fresh.dislikeClickTracking ?: post.dislikeClickTracking,
                removeClickTracking = fresh.removeClickTracking ?: post.removeClickTracking,
                detailId = fresh.detailId ?: post.detailId,
                detailParams = fresh.detailParams ?: post.detailParams,
                channelId = fresh.channelId ?: post.channelId,
                likeAction = fresh.likeAction ?: post.likeAction,
                dislikeAction = fresh.dislikeAction ?: post.dislikeAction,
                removeAction = fresh.removeAction ?: post.removeAction,
                likeFeedbackToken = fresh.likeFeedbackToken ?: post.likeFeedbackToken,
                dislikeFeedbackToken = fresh.dislikeFeedbackToken ?: post.dislikeFeedbackToken,
                removeFeedbackToken = fresh.removeFeedbackToken ?: post.removeFeedbackToken,
            )
        } else post
        val clickTracking = when (status) {
            LikeStatus.Like -> effective.likeClickTracking
            LikeStatus.Dislike -> effective.dislikeClickTracking
            LikeStatus.None -> effective.removeClickTracking
        }
        // Silent no-op evidence (2.3.6.99 screenshot): every WEB body
        // shape returned 200 with no error payload, yet voteStatus never
        // changed. So vary more than the body: endpoint kind
        // (like/feedback/performCommentAction when the renderer carries
        // them), delegated identity presentation, and client context
        // (ANDROID), verifying after each write under the SAME identity
        // the write used. All are set-state, so retries are idempotent.
        val delegation = Account.activePageId
        val attempts = postLikeAttempts(
            effective, status,
            hasDelegation = delegation != null,
            delegationHasSeparator = delegation?.contains("||") == true,
        )
        val tried = mutableListOf<String>()
        var lastError: Throwable? = null
        var lastResponseKeys: String? = null
        for (attempt in attempts) {
            tried.add(attempt.label)
            try {
                val response = post(
                    attempt.endpoint, attempt.body,
                    clickTrackingParams = if (attempt.clientName == "WEB") clickTracking else null,
                    identityMode = attempt.identityMode,
                    clientName = attempt.clientName,
                    clientVersionOverride = attempt.clientVersion,
                    clientIdHeader = attempt.clientIdHeader,
                    userAgent = attempt.userAgent ?: Net.USER_AGENT,
                    allowAuthRetry = false,
                )
                // InnerTube can answer 200 with an error payload; that is
                // a refusal, not a success.
                innertubeErrorMessage(response)?.let { throw IOException(it) }
                lastResponseKeys = response.keys().asSequence().take(6).joinToString(",")
            } catch (e: SessionRejectedException) {
                // Dead session: every remaining attempt would fail the
                // same way (and each is a write). Abort the saga.
                throw e
            } catch (e: IOException) {
                lastError = e
                continue
            }
            kotlinx.coroutines.delay(500)
            val verified = runCatchingCancellable {
                fetchPostVoteStatus(effective, attempt.identityMode)
            }.getOrNull()
            // Null = post not re-readable (not on the channel's first
            // community page and no detail endpoint): inconclusive, so
            // accept the write rather than rolling back a good like.
            if (verified == null || verified == status) return@withContext
        }
        // One last re-read: browse responses can lag the write briefly.
        kotlinx.coroutines.delay(1200)
        if (runCatchingCancellable { fetchPostVoteStatus(effective) }.getOrNull() == status) return@withContext
        // Diagnostic toast: which variants were tried and what the last
        // 200 actually contained, so a screenshot pinpoints the failure.
        val detail = buildString {
            append("Vote not saved [tried: ").append(tried.joinToString(",")).append("]")
            lastResponseKeys?.let { append(" resp:").append(it) }
            lastError?.message?.let { append(" err:").append(it.take(60)) }
        }
        throw IOException(detail)
    }

    /** Fresh copy of [post] from channel surface first, then detail page.
     *  [identityMode] must match the write being verified: voteStatus is
     *  per-identity, so reading under a different delegation than the
     *  write would report the other identity's (unchanged) vote. */
    private suspend fun fetchFreshPost(
        post: CommunityPost,
        identityMode: PostIdentityMode = PostIdentityMode.Active,
    ): CommunityPost? {
        post.channelId?.let { channelId ->
            val found = runCatchingCancellable { channelCommunity(channelId, identityMode = identityMode).posts }
                .getOrNull()?.firstOrNull { it.id == post.id }
            if (found != null) return found
        }
        post.detailId?.let { detailId ->
            val body = JSONObject().put("browseId", detailId)
            post.detailParams?.let { body.put("params", it) }
            val found = runCatchingCancellable {
                parseCommunity(post("browse", body, identityMode = identityMode)).posts
            }.getOrNull()?.firstOrNull { it.id == post.id }
            if (found != null) return found
        }
        return null
    }

    /** Server voteStatus for [post], channel surface first (same surface
     *  the user pressed on), detail page as fallback. */
    private suspend fun fetchPostVoteStatus(
        post: CommunityPost,
        identityMode: PostIdentityMode = PostIdentityMode.Active,
    ): LikeStatus? = fetchFreshPost(post, identityMode)?.voteStatus

    suspend fun setSubscribed(channelId: String, subscribed: Boolean) = withContext(Dispatchers.IO) {
        post(
            if (subscribed) "subscription/subscribe" else "subscription/unsubscribe",
            JSONObject().put("channelIds", JSONArray().put(channelId)),
            allowAuthRetry = false,
        )
        Unit
    }

    suspend fun setInWatchLater(videoId: String, add: Boolean) = withContext(Dispatchers.IO) {
        val action = if (add) JSONObject().put("action", "ACTION_ADD_VIDEO").put("addedVideoId", videoId)
        else JSONObject().put("action", "ACTION_REMOVE_VIDEO_BY_VIDEO_ID").put("removedVideoId", videoId)
        post("browse/edit_playlist", JSONObject().put("playlistId", "WL").put("actions", JSONArray().put(action)), allowAuthRetry = false)
        Unit
    }


    class WatchSession(
        val videoId: String,
        val watchtimeUrl: String,
        val cpn: String,
        val clientName: String = "WEB",
        val clientVersion: String = Account.clientVersion(),
        val clientId: String = "1",
        val flushIntervalMs: Long = 40_000L,
    )

    private data class TrackingFetch(
        val tracking: JSONObject,
        val clientName: String,
        val clientVersion: String,
        val clientId: String,
    )

    private fun fetchTrackingWithClient(
        videoId: String,
        clientName: String,
        clientVersion: String,
        clientId: String,
        userAgent: String,
        clientExtra: JSONObject = JSONObject(),
    ): TrackingFetch? {
        val lang = LanguageSettings.effectiveLanguageCode()
        val country = LanguageSettings.effectiveCountryCode()
        val prefCookie = "PREF=hl=$lang&gl=$country"
        val cookies = Account.cookieHeader()
        val cookieVal = when {
            cookies.isBlank() -> prefCookie
            cookies.contains("PREF=") -> cookies
            else -> "$cookies; $prefCookie"
        }
        val clientObj = JSONObject()
            .put("clientName", clientName)
            .put("clientVersion", clientVersion)
            .put("hl", lang)
            .put("gl", country)
            .apply {
                Account.visitorData()?.let { put("visitorData", it) }
                clientExtra.keys().forEach { k -> put(k, clientExtra.get(k)) }
            }
        val contextObj = JSONObject().put("client", clientObj).apply {
            Account.activePageId?.let { put("user", JSONObject().put("onBehalfOfUser", it)) }
        }
        val body = JSONObject()
            .put("videoId", videoId)
            .put("context", contextObj)
            .put("contentCheckOk", true)
            .put("racyCheckOk", true)
        val auth = Account.authorization()
        val request = Request.Builder()
            .url("${BASE}player?prettyPrint=false&hl=$lang&gl=$country")
            .post(body.toString().toRequestBody(JSON_TYPE))
            .header("User-Agent", userAgent)
            .header("Accept-Language", "$lang-$country,$lang;q=0.9,en-US;q=0.8,en;q=0.7")
            .header("Cookie", cookieVal)
            .header("Origin", Account.ORIGIN)
            .header("X-Origin", Account.ORIGIN)
            .header("Referer", "${Account.ORIGIN}/watch?v=$videoId")
            .header("X-Goog-AuthUser", "0")
            .header("X-Youtube-Client-Name", clientId)
            .header("X-Youtube-Client-Version", clientVersion)
            .apply {
                auth?.let { header("Authorization", it) }
                Account.visitorData()?.let { header("X-Goog-Visitor-Id", it) }
                if (auth != null) Account.activePageId?.let { header("X-Goog-PageId", it) }
            }
            .build()
        return runCatching {
            Net.client.newCall(request).execute().use { r ->
                Account.absorbSetCookies(r.headers("Set-Cookie"))
                if (!r.isSuccessful) {
                    Log.w("YTXTube", "watch tracking $clientName HTTP ${r.code} for $videoId")
                    return@use null
                }
                val json = JSONObject(Account.readBodyCapped(r.body, 16L * 1024 * 1024))
                val tracking = json.optJSONObject("playbackTracking")
                if (tracking == null || !tracking.has("videostatsWatchtimeUrl")) {
                    val status = json.optJSONObject("playabilityStatus")?.optString("status").orEmpty()
                    Log.w("YTXTube", "watch tracking $clientName missing playbackTracking (status=$status) for $videoId")
                    return@use null
                }
                TrackingFetch(tracking, clientName, clientVersion, clientId)
            }
        }.onFailure {
            Log.w("YTXTube", "watch tracking $clientName failed for $videoId", it)
        }.getOrNull()
    }

    private fun fetchPlaybackTracking(videoId: String): TrackingFetch? {
        // WEB /player returns UNPLAYABLE with no playbackTracking unless the
        // request carries a current signatureTimestamp (sts). That was the
        // #54 root cause: tracking fell back to ANDROID/IOS sessions whose
        // pings are not bound to the signed-in account, so history stayed
        // local-only. Prefer WEB (account-bound); refresh sts once if stale.
        fun webTracking(): JSONObject? {
            val webBody = JSONObject()
                .put("videoId", videoId)
                .put(
                    "playbackContext",
                    JSONObject().put(
                        "contentPlaybackContext",
                        JSONObject()
                            .put("html5Preference", "HTML5_PREF_WANTS")
                            .apply { Account.playerSignatureTimestamp()?.let { put("signatureTimestamp", it) } },
                    ),
                )
                .put("contentCheckOk", true)
                .put("racyCheckOk", true)
            return runCatching { post("player", webBody).optJSONObject("playbackTracking") }
                .onFailure { Log.w("YTXTube", "watch tracking WEB failed for $videoId", it) }
                .getOrNull()
        }
        var tracking = webTracking()
        if (tracking == null || !tracking.has("videostatsWatchtimeUrl")) {
            Account.refreshConfigIfStale(force = true)
            tracking = webTracking()
        }
        if (tracking != null && tracking.has("videostatsWatchtimeUrl")) {
            return TrackingFetch(tracking, "WEB", Account.clientVersion(), "1")
        }
        Log.i("YTXTube", "WEB playbackTracking unavailable for $videoId; falling back to ANDROID")
        fetchTrackingWithClient(
            videoId = videoId,
            clientName = "ANDROID",
            clientVersion = "21.47.483",
            clientId = "3",
            userAgent = "com.google.android.youtube/21.47.483 (Linux; U; Android 15) gzip",
            clientExtra = JSONObject().put("androidSdkVersion", 35),
        )?.let { return it }

        Log.i("YTXTube", "ANDROID playbackTracking unavailable for $videoId; falling back to IOS")
        return fetchTrackingWithClient(
            videoId = videoId,
            clientName = "IOS",
            clientVersion = "21.47.6",
            clientId = "5",
            userAgent = "com.google.ios.youtube/21.47.6 (iPhone16,2; U; CPU iOS 18_3_1 like Mac OS X;)",
            clientExtra = JSONObject()
                .put("deviceMake", "Apple")
                .put("deviceModel", "iPhone16,2")
                .put("osName", "iPhone")
                .put("osVersion", "18.3.1.22D72"),
        )
    }

    fun startWatch(videoId: String, startSec: Double = 0.0): WatchSession? {
        if (Account.authorization() == null) {
            Log.w("YTXTubeHistory", "no SAPISID auth; cannot write online history for $videoId")
            return null
        }
        val fetched = fetchPlaybackTracking(videoId) ?: return null
        val tracking = fetched.tracking
        val cpn = (1..16).map { CPN_ALPHABET[Random.nextInt(CPN_ALPHABET.length)] }.joinToString("")
        val lang = LanguageSettings.effectiveLanguageCode()
        val country = LanguageSettings.effectiveCountryCode()
        tracking.optJSONObject("videostatsPlaybackUrl")?.optString("baseUrl")?.ifBlank { null }?.let { base ->
            val cmt = String.format(java.util.Locale.US, "%.3f", startSec)
            val q = "ver=2&cpn=$cpn&cmt=$cmt&rt=0.000&rtn=0.000&state=playing&final=0" +
                "&volume=100&muted=0&fs=0&c=${fetched.clientName}&cver=${fetched.clientVersion}&hl=$lang&cr=$country"
            runCatching { ping(base, q, videoId, fetched.clientId, fetched.clientVersion) }
                .onFailure { Log.w("YTXTube", "playback ping failed for $videoId", it) }
        }
        val watchtime = tracking.optJSONObject("videostatsWatchtimeUrl")?.optString("baseUrl")?.ifBlank { null } ?: return null
        val serverFlushSec = tracking.optLong("videostatsDefaultFlushIntervalSeconds", 40L)
        val flushMs = (serverFlushSec * 1000L).coerceIn(10_000L, 40_000L)
        Log.i("YTXTube", "watch session started for $videoId via ${fetched.clientName}")
        return WatchSession(
            videoId = videoId,
            watchtimeUrl = watchtime,
            cpn = cpn,
            clientName = fetched.clientName,
            clientVersion = fetched.clientVersion,
            clientId = fetched.clientId,
            flushIntervalMs = flushMs,
        )
    }

    fun pingWatchtime(
        session: WatchSession,
        positionSec: Double,
        starts: List<Double>,
        ends: List<Double>,
        state: String,
        elapsedSec: Double,
        final: Boolean,
        durationSec: Double = 0.0,
    ) {
        fun f(x: Double) = String.format(java.util.Locale.US, "%.3f", x)
        val rt = f(elapsedSec)
        val lang = LanguageSettings.effectiveLanguageCode()
        val country = LanguageSettings.effectiveCountryCode()
        val hasLen = "len=" in session.watchtimeUrl
        val query = buildString {
            append("ver=2&cpn=").append(session.cpn)
            append("&cmt=").append(f(positionSec))
            if (starts.isNotEmpty() && starts.size == ends.size) {
                append("&st=").append(starts.joinToString(",") { f(it) })
                append("&et=").append(ends.joinToString(",") { f(it) })
            }
            if (durationSec > 0.0 && !hasLen) append("&len=").append(f(durationSec))
            append("&state=").append(state)
            append("&rt=").append(rt).append("&rtn=").append(rt).append("&rti=").append(elapsedSec.toInt())
            append("&lact=").append(Random.nextInt(800, 4000))
            append("&volume=100&muted=0&fs=0&hl=").append(lang).append("&cr=").append(country)
            append("&c=").append(session.clientName).append("&cver=").append(session.clientVersion)
            if (final) append("&final=1")
        }
        ping(session.watchtimeUrl, query, session.videoId, session.clientId, session.clientVersion)
    }

    private fun ping(
        base: String,
        query: String,
        videoId: String? = null,
        clientId: String = "1",
        clientVersion: String = Account.clientVersion(),
    ) {
        // The playback/watchtime pings are what WRITE history server-side (#54).
        // Swap s.youtube.com -> www.youtube.com so SAPISIDHASH (bound to
        // https://www.youtube.com) and first-party cookies are sent same-origin,
        // with a fallback to the original URL if needed.
        val auth = Account.authorization()
            ?: throw IOException("no SAPISID auth for stats ping")
        val lang = LanguageSettings.effectiveLanguageCode()
        val country = LanguageSettings.effectiveCountryCode()
        val prefCookie = "PREF=hl=$lang&gl=$country"
        val referer = if (!videoId.isNullOrBlank()) "${Account.ORIGIN}/watch?v=$videoId" else "${Account.ORIGIN}/"
        val swapped = base.replace("https://s.youtube.com/", "${Account.ORIGIN}/")
        // The ping target comes from the InnerTube response and carries account
        // cookies + SAPISID auth, so only ever send it to a YouTube host.
        val targets = (if (swapped != base) listOf(swapped, base) else listOf(base)).filter { target ->
            val host = target.toHttpUrlOrNull()?.host.orEmpty()
            host == "youtube.com" || host.endsWith(".youtube.com")
        }
        if (targets.isEmpty()) throw IOException("stats ping target is not a YouTube host")
        var lastError: IOException? = null
        for (target in targets) {
            var refreshed = false
            while (true) {
                val cookies = Account.cookieHeader()
                val cookieVal = when {
                    cookies.isBlank() -> prefCookie
                    cookies.contains("PREF=") -> cookies
                    else -> "$cookies; $prefCookie"
                }
                val request = Request.Builder().url(target + (if ('?' in target) "&" else "?") + query)
                    .header("User-Agent", Net.USER_AGENT)
                    .header("Accept-Language", "$lang-$country,$lang;q=0.9,en-US;q=0.8,en;q=0.7")
                    .header("Cookie", cookieVal)
                    .header("Origin", Account.ORIGIN)
                    .header("X-Origin", Account.ORIGIN)
                    .header("Referer", referer)
                    .header("X-Youtube-Client-Name", clientId)
                    .header("X-Youtube-Client-Version", clientVersion)
                    .apply {
                        header("Authorization", auth)
                        header("X-Goog-AuthUser", "0")
                        Account.activePageId?.let { header("X-Goog-PageId", it) }
                        Account.visitorData()?.let { header("X-Goog-Visitor-Id", it) }
                    }
                    .build()
                val status = Net.client.newCall(request).execute().use { r ->
                    Account.absorbSetCookies(r.headers("Set-Cookie"))
                    r.code
                }
                when {
                    status in 200..299 -> {
                        Log.i("YTXTubeHistory", "stats ping ok ($status) for $videoId")
                        return
                    }
                    (status == 401 || status == 403) && !refreshed -> {
                        refreshed = true
                        Account.refreshConfigIfStale(force = true)
                    }
                    else -> {
                        lastError = IOException("stats ping HTTP $status")
                        Log.w("YTXTube", "stats ping $status for $videoId")
                        break
                    }
                }
            }
        }
        lastError?.let { throw it }
    }

    private const val CPN_ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_"



    



    internal fun parseFeed(root: JSONObject, includeShorts: Boolean = true): FeedPage {
        val videos = LinkedHashMap<String, VideoItem>()
        var next: String? = null
        root.walk { key, obj ->
            when (key) {


                "videoRenderer", "gridVideoRenderer", "compactVideoRenderer", "playlistVideoRenderer" ->
                    if (!isMembersOnly(obj) && !isMovie(obj)) parseVideoRenderer(obj)?.let { videos.putIfAbsent(it.id, it) }
                "lockupViewModel" -> if (obj.optString("contentType") == "LOCKUP_CONTENT_TYPE_VIDEO" && !isMembersOnly(obj) && !isMovie(obj)) {
                    parseLockup(obj)?.let { videos.putIfAbsent(it.id, it) }
                }


                "continuationItemRenderer", "continuationItemViewModel" ->
                    obj.collectStrings("token").firstOrNull()?.let { next = it }
            }
        }
        // Shorts saved into a playlist or Watch Later arrive as Shorts
        // renderers, not video renderers — without this merge they were
        // silently dropped and saved Shorts never showed up. Home opts out
        // and shows its Shorts in a dedicated shelf instead.
        if (includeShorts) parseShortsItems(root).forEach { videos.putIfAbsent(it.id, it) }
        return FeedPage(videos.values.toList(), next, posts = parseCommunity(root).posts)
    }


    /**
     * Parses an Innertube /search response (first page or continuation)
     * into ordered entries. Shelf/card subtrees are skipped so only the
     * primary result list shows, in YouTube's order; the continuation
     * token already encodes query + filters, keeping them across pages.
     */
    internal fun parseSearch(root: JSONObject): SearchPage {
        val entries = LinkedHashMap<String, SearchEntry>()
        var next: String? = null
        fun add(entry: SearchEntry?) {
            if (entry != null) entries.putIfAbsent(entry.key, entry)
        }
        fun visit(node: Any?, depth: Int = 0) {
            if (depth > JSON_WALK_MAX_DEPTH) return
            when (node) {
                is JSONObject -> {
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val value = node.opt(key)
                        when (key) {
                            // Shelves, filter menu, promos: not results.
                            "shelfRenderer", "reelShelfRenderer", "richShelfRenderer",
                            "gridShelfViewModel", "searchFilterGroupRenderer",
                            "chipCloudRenderer", "relatedChipCloudRenderer",
                            "backgroundPromoRenderer", "horizontalCardListRenderer",
                            "searchPyvRenderer", "promotedSparklesWebRenderer" -> Unit
                            "videoRenderer", "gridVideoRenderer", "compactVideoRenderer" ->
                                (value as? JSONObject)?.let { obj ->
                                    if (!isMembersOnly(obj) && !isMovie(obj)) {
                                        add(parseVideoRenderer(obj)?.let { SearchEntry(video = it) })
                                    }
                                }
                            "channelRenderer" -> (value as? JSONObject)?.let { add(parseChannelRenderer(it)) }
                            "playlistRenderer" -> (value as? JSONObject)?.let { add(parsePlaylistRenderer(it)) }
                            "lockupViewModel" -> (value as? JSONObject)?.let { obj ->
                                when (obj.optString("contentType")) {
                                    "LOCKUP_CONTENT_TYPE_VIDEO" ->
                                        if (!isMembersOnly(obj) && !isMovie(obj)) {
                                            add(parseLockup(obj)?.let { SearchEntry(video = it) })
                                        }
                                    "LOCKUP_CONTENT_TYPE_PLAYLIST" -> add(parsePlaylistLockup(obj))
                                    else -> Unit
                                }
                            }
                            "continuationItemRenderer", "continuationItemViewModel" ->
                                (value as? JSONObject)?.collectStrings("token")?.firstOrNull()?.let { next = it }
                            else -> visit(value, depth + 1)
                        }
                    }
                }
                is JSONArray -> for (i in 0 until node.length()) visit(node.opt(i), depth + 1)
                else -> Unit
            }
        }
        visit(root)
        return SearchPage(entries.values.toList(), next)
    }

    private fun parseChannelRenderer(o: JSONObject): SearchEntry? {
        val id = o.optString("channelId").ifBlank { return null }
        val name = o.text("title") ?: return null
        val avatar = o.thumbnails()?.lastOrNull()
            ?.let { sharpenChannelAvatarUrl(absoluteUrl(it), 176) }
        val subtitle = listOfNotNull(
            o.text("subscriberCountText"),
            o.text("videoCountText"),
        ).distinct().joinToString(" \u00B7 ").ifBlank { null }
        return SearchEntry(channel = ChannelRef(id, name, avatar), subtitle = subtitle)
    }

    private fun parsePlaylistRenderer(o: JSONObject): SearchEntry? {
        val id = o.optString("playlistId").ifBlank { return null }
        val title = o.text("title") ?: return null
        val subtitle = listOfNotNull(
            o.text("shortBylineText") ?: o.text("longBylineText"),
            o.text("videoCountText")?.let { "$it videos" },
        ).joinToString(" \u00B7 ").ifBlank { null }
        return SearchEntry(
            playlist = PlaylistRef(id, title, o.thumbnails()?.lastOrNull()?.let(::absoluteUrl), subtitle),
            subtitle = subtitle,
        )
    }

    private fun parsePlaylistLockup(o: JSONObject): SearchEntry? {
        val id = o.optString("contentId").ifBlank { return null }
        val meta = o.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel") ?: return null
        val title = meta.optJSONObject("title")?.optString("content")?.ifBlank { null } ?: return null
        val parts = mutableListOf<String>()
        meta.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")
            ?.optJSONArray("metadataRows")?.let { rows ->
                for (r in 0 until rows.length()) {
                    val ps = rows.optJSONObject(r)?.optJSONArray("metadataParts") ?: continue
                    for (i in 0 until ps.length()) {
                        ps.optJSONObject(i)?.optJSONObject("text")?.optString("content")
                            ?.ifBlank { null }?.let(parts::add)
                    }
                }
            }
        val count = o.optJSONObject("contentImage")?.collectStrings("text")
            ?.firstOrNull { it.contains("video", ignoreCase = true) }
        val subtitle = (parts + listOfNotNull(count)).distinct()
            .joinToString(" \u00B7 ").ifBlank { null }
        val thumb = o.optJSONObject("contentImage")?.collectStrings("url")
            ?.lastOrNull { it.contains("ytimg") }?.let(::absoluteUrl)
        return SearchEntry(
            playlist = PlaylistRef(id, title, thumb, subtitle),
            subtitle = subtitle,
        )
    }

    internal fun isMembersOnly(o: JSONObject): Boolean =
        o.collectStrings("badgeStyle").any { it.contains("MEMBERS_ONLY") } ||
            o.collectStrings("style").any { it == "BADGE_STYLE_TYPE_MEMBERS_ONLY" }

    






    internal fun isMovie(o: JSONObject): Boolean {
        if (o.collectStrings("style").any { it == "BADGE_STYLE_TYPE_YPC" || it == "BADGE_STYLE_TYPE_MEDIA" }) return true
        var movie = false
        o.walk { key, badge ->
            if (key != "badgeViewModel") return@walk
            val text = badge.optString("badgeText")
            if (CONTENT_RATING.matches(text) ||
                (badge.optString("badgeStyle") == "BADGE_COMMERCE" && !text.equals("Fundraiser", ignoreCase = true))
            ) movie = true
        }
        return movie
    }

    private val CONTENT_RATING = Regex("^(G|PG|PG-13|R|NC-17|NR|TV-(Y|Y7|G|PG|14|MA))$")

    private fun parseVideoRenderer(o: JSONObject): VideoItem? {
        val id = o.optString("videoId").ifBlank { return null }
        val byline = o.optJSONObject("ownerText") ?: o.optJSONObject("shortBylineText") ?: o.optJSONObject("longBylineText")
        val channelRun = byline?.optJSONArray("runs")?.optJSONObject(0)
        val channelId = channelRun?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")
        val duration = o.text("lengthText")
            ?: o.optString("lengthSeconds").toLongOrNull()?.let { formatDuration(it * 1000) }
            ?: o.optJSONArray("thumbnailOverlays")?.let { arr ->
                (0 until arr.length()).firstNotNullOfOrNull { arr.optJSONObject(it)?.optJSONObject("thumbnailOverlayTimeStatusRenderer")?.let { r -> r.text("text") } }
            }

        val infoRuns = o.optJSONObject("videoInfo")?.optJSONArray("runs")?.let { runs ->
            (0 until runs.length()).map { runs.optJSONObject(it).optString("text") }.filter { it.isNotBlank() && it.trim() != "•" }
        }.orEmpty()
        val isLive = o.collectStrings("style").any { it.contains("LIVE", ignoreCase = true) } ||
            o.collectStrings("badgeText").any { it.equals("LIVE", ignoreCase = true) } ||
            o.collectStrings("text").any { it.equals("LIVE", ignoreCase = true) } ||
            (o.text("viewCountText") ?: "").contains("watching", ignoreCase = true)
        val avatar = pickChannelAvatarUrl(o)
        return VideoItem(
            id = id,
            title = o.text("title") ?: return null,
            channel = channelRun?.optString("text").orEmpty(),
            channelUrl = channelId?.takeIf { it.startsWith("UC") }?.let { "https://www.youtube.com/channel/$it" },
            thumbnail = videoThumbnailUrl(o, id),
            avatar = avatar?.let { sharpenChannelAvatarUrl(absoluteUrl(it), 96) },
            durationSec = if (isLive) 0L else parseDuration(duration),
            views = parseViews(o.text("viewCountText") ?: o.text("shortViewCountText") ?: infoRuns.firstOrNull { it.contains("view") || it.contains("watching") }),
            uploaded = if (isLive) I18n.t("live_now", "Live") else (o.text("publishedTimeText") ?: infoRuns.firstOrNull { it.contains("ago") || it.contains("पहले") || it.contains("hace") || it.contains("назад") } ?: infoRuns.lastOrNull())?.let { I18n.translateTimeAgo(it) },
            isLive = isLive,
        )
    }

    private fun parseLockup(o: JSONObject): VideoItem? {
        val id = o.optString("contentId").ifBlank { return null }
        val meta = o.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel") ?: return null
        val title = meta.optJSONObject("title")?.optString("content")?.ifBlank { null } ?: return null

        val parts = mutableListOf<String>()
        meta.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")?.optJSONArray("metadataRows")?.let { rows ->
            for (r in 0 until rows.length()) {
                val ps = rows.optJSONObject(r)?.optJSONArray("metadataParts") ?: continue
                for (p in 0 until ps.length()) ps.optJSONObject(p)?.optJSONObject("text")?.optString("content")?.ifBlank { null }?.let(parts::add)
            }
        }
        val isLive = o.collectStrings("badgeText").any { it.equals("LIVE", ignoreCase = true) } ||
            o.collectStrings("text").any { it.equals("LIVE", ignoreCase = true) } ||
            parts.any { it.contains("watching", ignoreCase = true) }
        val avatar = meta.bestChannelAvatarUrl()
        val duration = o.optJSONObject("contentImage")?.collectStrings("text")?.firstOrNull { DURATION.matches(it) }
        return VideoItem(
            id = id,
            title = title,
            channel = parts.firstOrNull { !it.contains("view") && !it.contains("ago") && !it.contains("watching") }.orEmpty(),
            channelUrl = o.collectStrings("browseId").firstOrNull { it.startsWith("UC") }?.let { "https://www.youtube.com/channel/$it" },
            thumbnail = videoThumbnailUrl(o, id),
            avatar = avatar?.let { sharpenChannelAvatarUrl(absoluteUrl(it), 96) },
            durationSec = if (isLive) 0L else parseDuration(duration),
            views = parseViews(parts.firstOrNull { it.contains("view") || it.contains("watching") }),
            uploaded = if (isLive) I18n.t("live_now", "Live") else (parts.firstOrNull { it.contains("ago") || it.contains("पहले") || it.contains("hace") || it.contains("назад") } ?: parts.getOrNull(2))?.let { I18n.translateTimeAgo(it) },
            isLive = isLive,
        )
    }

    internal fun parseCommunity(root: JSONObject): CommunityPage {
        val posts = mutableListOf<CommunityPost>()
        val seenIds = HashSet<String>()
        var next: String? = null
        root.walk { key, obj ->
            when (key) {
                "backstagePostRenderer", "sharedPostRenderer", "postRenderer" -> {
                    val id = obj.optString("postId")
                        .ifBlank { obj.optString("id") }
                        .ifBlank { obj.optString("trackingParams").take(24) }
                    val text = obj.text("contentText")
                        ?: obj.text("bodyText")
                        ?: obj.text("content")
                        ?: obj.optJSONObject("contentText")?.optJSONArray("runs")?.let { runs ->
                            (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() }
                        }
                        .orEmpty()
                    val published = obj.text("publishedTimeText")
                    val original = obj.optJSONObject("originalPost")
                        ?.optJSONObject("backstagePostRenderer")
                    val author = obj.text("authorText") ?: original?.text("authorText")
                    val authorChannelId = listOfNotNull(obj, original).firstNotNullOfOrNull { o ->
                        o.optJSONObject("authorEndpoint")?.optJSONObject("browseEndpoint")
                            ?.optString("browseId")?.takeIf { it.startsWith("UC") }
                    }
                    val avatar = (obj.optJSONObject("authorThumbnail")?.thumbnails()?.lastOrNull()
                        ?: obj.optJSONObject("authorThumbnail")?.optJSONArray("thumbnails")?.let { arr ->
                            if (arr.length() > 0) arr.optJSONObject(arr.length() - 1)?.optString("url") else null
                        }
                        ?: pickChannelAvatarUrl(obj))
                        ?.takeIf { it.isNotBlank() }
                        ?.let { sharpenChannelAvatarUrl(absoluteUrl(it), 96) }
                    val att = obj.optJSONObject("backstageAttachment")
                        ?: obj.optJSONObject("originalPost")?.optJSONObject("backstagePostRenderer")?.optJSONObject("backstageAttachment")
                    // Real post photos: single backstage image, or every
                    // image of a multi-image post (largest thumbnail each)
                    // so the fullscreen viewer can page through all of them.
                    val postImages = buildList {
                        att?.optJSONObject("backstageImageRenderer")?.optJSONObject("image")
                            ?.thumbnails()?.lastOrNull()?.let { add(absoluteUrl(it)) }
                        val multi = att?.optJSONObject("postMultiImageRenderer")?.optJSONArray("images")
                        if (multi != null) {
                            for (i in 0 until multi.length()) {
                                multi.optJSONObject(i)?.optJSONObject("backstageImageRenderer")
                                    ?.optJSONObject("image")?.thumbnails()?.lastOrNull()
                                    ?.let { add(absoluteUrl(it)) }
                            }
                        }
                    }.filter { it.isNotBlank() }.distinct()
                    val rawImage = postImages.firstOrNull()
                        ?: att?.optJSONObject("videoRenderer")?.optJSONObject("thumbnail")?.thumbnails()?.lastOrNull()
                            ?.let(::absoluteUrl)
                        ?: att?.optJSONObject("pollRenderer")?.optJSONArray("choices")
                            ?.optJSONObject(0)?.optJSONObject("image")?.thumbnails()?.lastOrNull()
                            ?.let(::absoluteUrl)
                    val image = rawImage
                    val likes = obj.text("voteCount") ?: obj.text("likeCount")
                    // Vote state + endpoints: outer renderer, or the
                    // original post inside a sharedPostRenderer.
                    val voteObj = if (obj.has("actionButtons") || obj.has("voteStatus")) obj
                        else original ?: obj
                    // Surfaces differ: channel posts wrap the buttons in
                    // commentActionButtonsRenderer, others carry them
                    // directly under actionButtons. Accept both, and fall
                    // back to the original post inside a shared renderer.
                    fun actionButtonsOf(o: JSONObject?): JSONObject? {
                        val ab = o?.optJSONObject("actionButtons") ?: return null
                        return ab.optJSONObject("commentActionButtonsRenderer") ?: ab
                    }
                    val actionButtons = actionButtonsOf(voteObj) ?: actionButtonsOf(original)
                        ?: actionButtonsOf(obj)
                    val likeToggle = actionButtons?.optJSONObject("likeButton")
                        ?.optJSONObject("toggleButtonRenderer")
                    val dislikeToggle = actionButtons?.optJSONObject("dislikeButton")
                        ?.optJSONObject("toggleButtonRenderer")
                    val voteStatus = parsePostVoteStatus(
                        voteObj.optString("voteStatus").ifBlank { original?.optString("voteStatus").orEmpty() },
                        likeToggle?.optBoolean("isToggled") == true,
                        dislikeToggle?.optBoolean("isToggled") == true,
                    )
                    // Signed-in renderers carry likeEndpoint objects on the
                    // toggle buttons (default = apply, toggled = remove);
                    // anonymous ones carry signInEndpoint instead.
                    var likeTarget: String? = null
                    var likeParams: String? = null
                    var dislikeParams: String? = null
                    var removeLikeParams: String? = null
                    // Search the whole renderer (and shared original), not
                    // just the two toggles: some surfaces nest the
                    // likeEndpoint elsewhere, and missing it meant a
                    // params-less fallback write the server ignored.
                    var likeClickTracking: String? = null
                    var dislikeClickTracking: String? = null
                    var removeClickTracking: String? = null
                    // Recursive scan keeping the serviceEndpoint wrapper, so
                    // its clickTrackingParams (sent as context.clickTracking
                    // by the web client) are not lost.
                    fun scanEndpoints(node: Any?, depth: Int = 0) {
                        if (depth > JSON_WALK_MAX_DEPTH) return
                        when (node) {
                            is JSONObject -> {
                                val endpoint = node.optJSONObject("likeEndpoint")
                                if (endpoint != null) {
                                    val ct = node.optString("clickTrackingParams").ifBlank { null }
                                    when (endpoint.optString("status")) {
                                        "LIKE" -> if (ct != null) likeClickTracking = ct
                                        "DISLIKE" -> if (ct != null) dislikeClickTracking = ct
                                        "INDIFFERENT" -> if (ct != null) removeClickTracking = ct
                                    }
                                    endpoint.optJSONObject("target")?.let { likeTarget = it.toString() }
                                // One likeEndpoint can carry all three
                                // params fields (like/dislike/remove), but
                                // toggle endpoints also reuse the
                                // likeParams field for their own status
                                // (e.g. INDIFFERENT remove params). Merge
                                // so this endpoint's status slot is
                                // authoritative and other named fields
                                // only fill empty slots — otherwise a
                                // remove endpoint overwrites likeParams.
                                    val merged = mergeLikeEndpointParams(
                                        likeParams, dislikeParams, removeLikeParams, endpoint,
                                    )
                                    likeParams = merged.first
                                    dislikeParams = merged.second
                                    removeLikeParams = merged.third
                                }
                                val keys = node.keys()
                                while (keys.hasNext()) scanEndpoints(node.opt(keys.next()), depth + 1)
                            }
                            is JSONArray -> for (i in 0 until node.length()) scanEndpoints(node.opt(i), depth + 1)
                        }
                    }
                    scanEndpoints(obj)
                    if (original != null) scanEndpoints(original)
                    // Some surfaces put feedbackEndpoint /
                    // performCommentActionEndpoint on the toggles instead
                    // of (or beside) likeEndpoint. Capture per vote:
                    // defaultServiceEndpoint applies the toggle's vote,
                    // toggledServiceEndpoint removes it.
                    var likeAction: String? = null
                    var dislikeAction: String? = null
                    var removeAction: String? = null
                    var likeFeedback: String? = null
                    var dislikeFeedback: String? = null
                    var removeFeedback: String? = null
                    fun captureToggle(toggle: JSONObject?, apply: LikeStatus) {
                        if (toggle == null) return
                        for ((key, status) in listOf(
                            "defaultServiceEndpoint" to apply,
                            "toggledServiceEndpoint" to LikeStatus.None,
                        )) {
                            val wrapper = toggle.optJSONObject(key) ?: continue
                            val action = wrapper.optJSONObject("performCommentActionEndpoint")
                                ?.optString("action")?.ifBlank { null }
                            val feedback = wrapper.optJSONObject("feedbackEndpoint")
                                ?.optString("feedbackToken")?.ifBlank { null }
                            when (status) {
                                LikeStatus.Like -> {
                                    if (action != null) likeAction = action
                                    if (feedback != null) likeFeedback = feedback
                                }
                                LikeStatus.Dislike -> {
                                    if (action != null) dislikeAction = action
                                    if (feedback != null) dislikeFeedback = feedback
                                }
                                LikeStatus.None -> {
                                    if (action != null && removeAction == null) removeAction = action
                                    if (feedback != null && removeFeedback == null) removeFeedback = feedback
                                }
                            }
                        }
                    }
                    captureToggle(likeToggle, LikeStatus.Like)
                    captureToggle(dislikeToggle, LikeStatus.Dislike)
                    // If the renderer had no postId, the like target's
                    // postId is the real id (the trackingParams fallback
                    // above is not a valid like target / post URL).
                    val targetPostId = likeTarget?.let { runCatching { JSONObject(it).optString("postId") }.getOrNull() }
                        ?.ifBlank { null }
                    val postId = targetPostId ?: id
                    val replyButton = actionButtons
                        ?.optJSONObject("replyButton")?.optJSONObject("buttonRenderer")
                    val comments = replyButton?.text("text")
                    val detail = replyButton?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
                    if (postId.isNotBlank() && seenIds.add(postId) && (text.isNotBlank() || image != null)) {
                        posts.add(
                            CommunityPost(
                                postId, author.orEmpty(), avatar, text, image, published, likes,
                                comments,
                                detail?.optString("browseId")?.ifBlank { null },
                                detail?.optString("params")?.ifBlank { null },
                                voteStatus, likeTarget, likeParams, dislikeParams, removeLikeParams,
                                authorChannelId, likeClickTracking, dislikeClickTracking, removeClickTracking,
                                likeAction, dislikeAction, removeAction,
                                likeFeedback, dislikeFeedback, removeFeedback,
                                postImages,
                            ),
                        )
                    }
                }
                "continuationItemRenderer", "continuationItemViewModel" ->
                    obj.collectStrings("token").firstOrNull()?.let { next = it }
            }
        }
        return CommunityPage(posts, next)
    }

    private fun pickChannelAvatarUrl(o: JSONObject): String? {
        o.optJSONObject("channelThumbnailSupportedRenderers")
            ?.optJSONObject("channelThumbnailWithLinkRenderer")?.let { r ->
                r.thumbnails()?.lastOrNull()?.let { return it }
                r.optJSONObject("thumbnail")?.thumbnails()?.lastOrNull()?.let { return it }
            }
        o.optJSONObject("channelThumbnail")?.thumbnails()?.lastOrNull()?.let { return it }
        o.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")?.bestChannelAvatarUrl()?.let { return it }
        o.bestChannelAvatarUrl()?.let { return it }
        var found: String? = null
        o.forEachObject { obj ->
            if (found != null) return@forEachObject
            obj.optJSONArray("sources")?.widestSourceUrl()?.takeIf { isChannelAvatarUrl(it) }?.let { found = it }
        }
        return found
    }

    private fun isChannelAvatarUrl(url: String): Boolean = when {
        "ytimg.com/vi/" in url -> false
        "/ytc/" in url -> true
        "googleusercontent.com" in url && "-c-k-c0x00ffffff-no-rj" in url -> true
        "ggpht.com" in url && "=s" in url && "=w" !in url -> true
        else -> false
    }

    private fun JSONObject.bestChannelAvatarUrl(): String? =
        optJSONObject("image")
            ?.optJSONObject("decoratedAvatarViewModel")
            ?.optJSONObject("avatar")
            ?.optJSONObject("avatarViewModel")
            ?.optJSONObject("image")
            ?.optJSONArray("sources")
            ?.widestSourceUrl()
            ?: optJSONObject("image")?.collectStrings("url")
                ?.filter { "ggpht.com" in it || "googleusercontent.com" in it }
                ?.maxByOrNull { channelAvatarEdgePx(it) }

    internal fun pickBestThumbnailUrl(renderer: JSONObject): String? {
        renderer.bestThumbnailUrl()?.let { return it }
        renderer.optJSONObject("contentImage")?.bestThumbnailUrl()?.let { return it }
        renderer.optJSONObject("contentImage")
            ?.optJSONObject("thumbnailViewModel")
            ?.optJSONObject("image")
            ?.optJSONArray("sources")
            ?.let { pickWidestSourceUrl(it) }
            ?.let { return it }
        return renderer.optJSONObject("contentImage")?.collectStrings("url")
            ?.filter { "ytimg.com/vi/" in it || "googleusercontent.com" in it || "ggpht.com" in it }
            ?.maxWithOrNull(compareBy({ ytimgThumbnailWidth(it) }, { it.length }))
    }

    private fun pickWidestSourceUrl(arr: JSONArray): String? = arr.widestSourceUrl()

    private fun videoThumbnailUrl(renderer: JSONObject, videoId: String): String =
        sharpenFeedThumbnail(pickBestThumbnailUrl(renderer)?.let(::absoluteUrl), videoId)

    private val DURATION = Regex("^\\d{1,2}(:\\d{2}){1,2}$")

    private fun parseDuration(text: String?): Long {
        val t = text?.trim() ?: return 0
        if (!DURATION.matches(t)) return 0
        return t.split(':').fold(0L) { acc, part -> acc * 60 + (part.toLongOrNull() ?: 0) }
    }


    private val CR_REGEX = Regex("\\bcr\\b")
    private val NUMBER_REGEX = Regex("([\\d.]+)")
    private val VIEWS_REGEX = Regex("([\\d.]+)\\s*([kmb]?)")

    internal fun parseViews(text: String?): Long {
        val t = text?.lowercase()?.replace(",", "")?.trim() ?: return -1
        if (t.startsWith("no ") || t.startsWith("कोई ") || t.startsWith("sin ")) return 0
        if ("करोड़" in t || CR_REGEX.containsMatchIn(t)) {
            val num = NUMBER_REGEX.find(t)?.groupValues?.get(1)?.toDoubleOrNull() ?: return -1
            return (num * 10_000_000).toLong()
        }
        if ("लाख" in t || "lakh" in t) {
            val num = NUMBER_REGEX.find(t)?.groupValues?.get(1)?.toDoubleOrNull() ?: return -1
            return (num * 100_000).toLong()
        }
        if ("हज़ार" in t) {
            val num = NUMBER_REGEX.find(t)?.groupValues?.get(1)?.toDoubleOrNull() ?: return -1
            return (num * 1_000).toLong()
        }
        val m = VIEWS_REGEX.find(t) ?: return -1
        val n = m.groupValues[1].toDoubleOrNull() ?: return -1
        val mult = when (m.groupValues[2]) { "k" -> 1e3; "m" -> 1e6; "b" -> 1e9; else -> 1.0 }
        return (n * mult).toLong()
    }

    private fun absoluteUrl(url: String) = if (url.startsWith("//")) "https:$url" else url

    internal fun parseChannelHeader(root: JSONObject): ChannelHeaderMeta? {
        var handle: String? = null
        var subsText: String? = null
        var videosText: String? = null
        fun noteLine(line: String?) {
            val t = line?.trim()?.ifBlank { null } ?: return
            val lower = t.lowercase()
            if (subsText == null && "subscriber" in lower) subsText = t
            if (videosText == null) {
                VIDEO_COUNT_IN_LINE.find(lower)?.value?.let { videosText = it }
            }
        }
        fun scanMetadataParts(arr: JSONArray?) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                noteLine(arr.optJSONObject(i)?.optJSONObject("text")?.optString("content"))
            }
        }
        root.walk { _, obj ->
            noteLine(obj.text("subscriberCountText"))
            noteLine(obj.text("videoCountText"))
            noteLine(obj.optJSONObject("text")?.optString("content"))
            scanMetadataParts(obj.optJSONArray("metadataParts"))
            obj.optJSONArray("metadataRows")?.let { rows ->
                for (r in 0 until rows.length()) {
                    scanMetadataParts(rows.optJSONObject(r)?.optJSONArray("metadataParts"))
                }
            }
            obj.optString("vanityChannelUrl").takeIf { "@" in it }?.let { url ->
                handle = handle ?: url.substringAfter("@").substringBefore("?").substringBefore("/").ifBlank { null }
            }
            obj.optString("canonicalBaseUrl").takeIf { it.startsWith("/@") }?.let { path ->
                handle = handle ?: path.removePrefix("/@").substringBefore("/").ifBlank { null }
            }
        }
        if (subsText == null || videosText == null) {
            for (line in root.collectStrings("content") + root.collectStrings("simpleText")) {
                noteLine(line)
            }
        }
        val subscribers = parseViews(subsText)
        val videoCount = parseViews(videosText)
        val verified = root.optJSONObject("header")?.let { parseChannelVerified(it) } ?: false
        if (handle == null && subscribers < 0 && videoCount < 0 && !verified) return null
        return ChannelHeaderMeta(handle, subscribers.coerceAtLeast(0), videoCount.coerceAtLeast(-1), verified)
    }


    internal fun parseChannelVerified(headerRoot: JSONObject): Boolean {
        headerRoot.optJSONObject("pageHeaderRenderer")?.optJSONObject("content")
            ?.optJSONObject("pageHeaderViewModel")?.optJSONObject("title")
            ?.optJSONObject("dynamicTextViewModel")?.optJSONObject("rendererContext")
            ?.optJSONObject("accessibilityContext")?.optString("label")?.let { label ->
                if (VERIFIED_CHANNEL_LABEL.containsMatchIn(label)) return true
            }
        var found = false
        headerRoot.walk { key, obj ->
            if (found) return@walk
            if (key == "metadataBadgeRenderer" && isVerifiedChannelBadge(obj.optString("style"))) found = true
        }
        return found
    }

    private fun isVerifiedChannelBadge(style: String): Boolean =
        style == "BADGE_STYLE_TYPE_VERIFIED" || style == "BADGE_STYLE_TYPE_VERIFIED_ARTIST"

    private val VERIFIED_CHANNEL_LABEL = Regex("verified|official artist", RegexOption.IGNORE_CASE)
    private val VIDEO_COUNT_IN_LINE = Regex("""[\d,.]+[kmb]?\s+videos\b""", RegexOption.IGNORE_CASE)
}




/** Server vote state of a community post from its renderer fields. */
internal fun parsePostVoteStatus(voteStatus: String?, likeToggled: Boolean, dislikeToggled: Boolean): LikeStatus =
    when (voteStatus) {
        "LIKE" -> LikeStatus.Like
        "DISLIKE" -> LikeStatus.Dislike
        "INDIFFERENT" -> LikeStatus.None
        else -> when {
            likeToggled -> LikeStatus.Like
            dislikeToggled -> LikeStatus.Dislike
            else -> LikeStatus.None
        }
    }

internal fun postLikeEndpoint(status: LikeStatus): String = when (status) {
    LikeStatus.Like -> "like/like"
    LikeStatus.Dislike -> "like/dislike"
    LikeStatus.None -> "like/removelike"
}

/** Pressing the active vote clears it; pressing the other switches. */
internal fun postVoteTransition(current: LikeStatus, pressed: LikeStatus): LikeStatus =
    if (current == pressed) LikeStatus.None else pressed

/**
 * Optimistically adjusted like count. Formatted counts ("1.2K") are
 * returned unchanged rather than corrupted by +/-1; "" means hide the
 * count (adjusted to zero), null means there was no count to show.
 */
internal fun adjustedPostLikeCount(text: String?, delta: Int): String? {
    val raw = text?.trim()?.takeIf { it.isNotBlank() } ?: return if (delta > 0) "1" else null
    val digits = raw.replace(",", "").replace("٬", "")
        .map { ch -> if (ch in '٠'..'٩') '0' + (ch - '٠') else ch }.joinToString("")
    val n = digits.toLongOrNull() ?: return raw
    val adjusted = n + delta
    return if (adjusted > 0) adjusted.toString() else ""
}

/**
 * Merge one likeEndpoint's params into the (like, dislike, remove) slots.
 * Named fields fill empty slots; the slot matching this endpoint's status
 * is authoritative, taking its named field or, on toggle endpoints that
 * reuse the field name, likeParams.
 */
internal fun mergeLikeEndpointParams(
    like: String?,
    dislike: String?,
    remove: String?,
    endpoint: JSONObject,
): Triple<String?, String?, String?> {
    var l = like
    var d = dislike
    var r = remove
    // On DISLIKE/INDIFFERENT toggle endpoints likeParams holds that
    // status's own params, never the like slot.
    if (endpoint.optString("status") !in setOf("DISLIKE", "INDIFFERENT")) {
        endpoint.optString("likeParams").ifBlank { null }?.let { if (l == null) l = it }
    }
    endpoint.optString("dislikeParams").ifBlank { null }?.let { if (d == null) d = it }
    endpoint.optString("removeLikeParams").ifBlank { null }?.let { if (r == null) r = it }
    val own = when (endpoint.optString("status")) {
        "LIKE" -> endpoint.optString("likeParams")
        "DISLIKE" -> endpoint.optString("dislikeParams").ifBlank { endpoint.optString("likeParams") }
        "INDIFFERENT" -> endpoint.optString("removeLikeParams").ifBlank { endpoint.optString("likeParams") }
        else -> ""
    }.ifBlank { null }
    when (endpoint.optString("status")) {
        "LIKE" -> own?.let { l = it }
        "DISLIKE" -> own?.let { d = it }
        "INDIFFERENT" -> own?.let { r = it }
    }
    return Triple(l, d, r)
}

/** One post-vote write attempt: endpoint + body + identity/client shape. */
internal data class PostLikeAttempt(
    val label: String,
    val endpoint: String,
    val body: JSONObject,
    val identityMode: PostIdentityMode = PostIdentityMode.Active,
    val clientName: String = "WEB",
    val clientVersion: String? = null,
    val clientIdHeader: String = "1",
    val userAgent: String? = null,
)

/**
 * Ordered, de-duplicated post-vote attempts. Evidence: WEB like/like with
 * renderer target+params (YouTube.js LikeEndpoint shape), postId target,
 * and params-less variants all returned 200 with no error payload yet
 * never changed voteStatus — a silent no-op. So after the reference
 * shape, vary the endpoint kind the renderer itself offered
 * (performCommentAction / feedback), the delegated-identity presentation
 * (none / page-half / full header — reads may fall back to the default
 * identity while writes under a bad delegation no-op), the client
 * context (ANDROID, as the official app sends), and params placement
 * (status field, status-named key). Never another status's params:
 * dislike/remove params on the like endpoint can encode that other vote.
 * Verify-after-write decides which landed; all are set-state.
 */
internal fun postLikeAttempts(
    post: CommunityPost,
    status: LikeStatus,
    hasDelegation: Boolean = false,
    delegationHasSeparator: Boolean = false,
): List<PostLikeAttempt> {
    val rendererTarget = post.likeTarget?.let { runCatching { JSONObject(it) }.getOrNull() }
    val params = when (status) {
        LikeStatus.Like -> post.likeParams
        LikeStatus.Dislike -> post.dislikeParams
        LikeStatus.None -> post.removeLikeParams
    }?.takeIf { it.isNotBlank() }
    val statusName = when (status) {
        LikeStatus.Like -> "LIKE"
        LikeStatus.Dislike -> "DISLIKE"
        LikeStatus.None -> "INDIFFERENT"
    }
    val paramsKey = when (status) {
        LikeStatus.Like -> "likeParams"
        LikeStatus.Dislike -> "dislikeParams"
        LikeStatus.None -> "removeLikeParams"
    }
    fun target() = rendererTarget?.let { JSONObject(it.toString()) }
        ?: JSONObject().put("postId", post.id)
    fun likeBody(p: String?, extra: (JSONObject) -> Unit = {}): JSONObject {
        val body = JSONObject().put("target", target())
        p?.let { body.put("params", it) }
        extra(body)
        return body
    }
    val attempts = LinkedHashMap<String, PostLikeAttempt>()
    fun add(attempt: PostLikeAttempt) {
        val key = listOf(
            attempt.endpoint, attempt.body.toString(),
            attempt.identityMode.name, attempt.clientName,
        ).joinToString("|")
        attempts.putIfAbsent(key, attempt)
    }
    val likeEndpoint = postLikeEndpoint(status)
    // 1) Reference shape: renderer target + status params, WEB, active identity.
    add(PostLikeAttempt("web", likeEndpoint, likeBody(params)))
    // 2) Endpoint kinds the renderer itself offered on the toggle.
    val action = when (status) {
        LikeStatus.Like -> post.likeAction
        LikeStatus.Dislike -> post.dislikeAction
        LikeStatus.None -> post.removeAction
    }?.takeIf { it.isNotBlank() }
    if (action != null) {
        add(PostLikeAttempt(
            "pca", "comment/perform_comment_action",
            JSONObject().put("actions", JSONArray().put(action)),
        ))
    }
    val feedback = when (status) {
        LikeStatus.Like -> post.likeFeedbackToken
        LikeStatus.Dislike -> post.dislikeFeedbackToken
        LikeStatus.None -> post.removeFeedbackToken
    }?.takeIf { it.isNotBlank() }
    if (feedback != null) {
        add(PostLikeAttempt(
            "fb", "feedback",
            JSONObject().put("feedbackTokens", JSONArray().put(feedback)),
        ))
    }
    // 3) Identity presentation variants (only meaningful with delegation).
    if (hasDelegation) {
        add(PostLikeAttempt(
            "web-noid", likeEndpoint, likeBody(params),
            identityMode = PostIdentityMode.None,
        ))
        if (delegationHasSeparator) {
            add(PostLikeAttempt(
                "web-half", likeEndpoint, likeBody(params),
                identityMode = PostIdentityMode.PageHalf,
            ))
            add(PostLikeAttempt(
                "web-fullhdr", likeEndpoint, likeBody(params),
                identityMode = PostIdentityMode.FullHeader,
            ))
        }
    }
    // 4) ANDROID client context, as the official app sends the vote.
    val androidUa = "com.google.android.youtube/21.47.483 (Linux; U; Android 15) gzip"
    add(PostLikeAttempt(
        "android", likeEndpoint, likeBody(params),
        clientName = "ANDROID", clientVersion = "21.47.483",
        clientIdHeader = "3", userAgent = androidUa,
    ))
    add(PostLikeAttempt(
        "android-nop", likeEndpoint,
        JSONObject().put("target", JSONObject().put("postId", post.id)),
        clientName = "ANDROID", clientVersion = "21.47.483",
        clientIdHeader = "3", userAgent = androidUa,
    ))
    // 5) Params placement variants.
    if (params != null) {
        add(PostLikeAttempt(
            "web-status", likeEndpoint,
            likeBody(params) { it.put("status", statusName) },
        ))
        add(PostLikeAttempt(
            "web-pkey", likeEndpoint,
            JSONObject().put("target", target()).put(paramsKey, params),
        ))
        // Plain postId target (when renderer target differs).
        add(PostLikeAttempt(
            "web-postid", likeEndpoint,
            JSONObject().put("target", JSONObject().put("postId", post.id))
                .put("params", params),
        ))
    }
    // 6) Params-less fallbacks.
    add(PostLikeAttempt("web-nop", likeEndpoint, likeBody(null)))
    add(PostLikeAttempt(
        "web-postid-nop", likeEndpoint,
        JSONObject().put("target", JSONObject().put("postId", post.id)),
    ))
    return attempts.values.toList()
}

internal fun postLikeRequestBody(post: CommunityPost, status: LikeStatus): JSONObject {
    val target = post.likeTarget?.let { runCatching { JSONObject(it) }.getOrNull() }
        ?: JSONObject().put("postId", post.id)
    val body = JSONObject().put("target", target)
    val params = when (status) {
        LikeStatus.Like -> post.likeParams
        LikeStatus.Dislike -> post.dislikeParams
        LikeStatus.None -> post.removeLikeParams
    }
    params?.takeIf { it.isNotBlank() }?.let { body.put("params", it) }
    return body
}

/** Error message from an InnerTube 200-with-error payload, if present. */
internal fun innertubeErrorMessage(root: JSONObject): String? {
    val error = root.optJSONObject("error") ?: return null
    val message = error.optString("message").ifBlank { null }
    val status = error.optString("status").ifBlank { null }
    val code = error.optInt("code", 0).takeIf { it != 0 }
    if (message == null && status == null && code == null) return null
    return listOfNotNull("YouTube error", code?.toString(), status, message).joinToString(": ")
}

/** Server error detail from a non-2xx InnerTube body, with HTTP code. */
internal fun innertubeHttpError(code: Int, body: String): String? {
    val parsed = runCatching { JSONObject(body) }.getOrNull()
        ?.let { innertubeErrorMessage(it) }
    return parsed?.let { "YouTube $code: ${it.removePrefix("YouTube error: ")}" }
}

@Immutable
data class PostVoteState(val vote: LikeStatus, val likeCountText: String?)

/**
 * Session-level post vote state. Lazy lists dispose off-screen cards, so
 * vote state kept in `remember` reverted to the stale renderer voteStatus
 * when scrolling back; this store survives disposal, tab switches and
 * re-entering a channel. After an app restart the server voteStatus in
 * the freshly parsed post is the source of truth again.
 */
object PostVotes {
    private val entries = mutableStateMapOf<String, PostVoteState>()
    // Own scope: a card-scoped coroutine is cancelled when the card leaves
    // composition, which could abort the request itself on scroll-away.
    private val scope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + Dispatchers.IO,
    )

    /** Stored session state if present, else the server state on the post. */
    fun stateFor(post: CommunityPost): PostVoteState =
        entries[post.id] ?: PostVoteState(post.voteStatus, post.likes)

    internal fun update(postId: String, state: PostVoteState) {
        if (entries.size >= 500 && postId !in entries) entries.keys.firstOrNull()?.let { entries.remove(it) }
        entries[postId] = state
    }

    /** Roll back only if no newer press has replaced [expected]. */
    internal fun rollbackIfCurrent(postId: String, expected: PostVoteState, before: PostVoteState): Boolean {
        if (entries[postId] != expected) return false
        entries[postId] = before
        return true
    }

    /** Account/identity changed: session votes belong to the previous
     *  account. In-flight sagas keep their running marker so the drain
     *  loop settles and exits without resurrecting cleared state. */
    fun clear() {
        synchronized(pressLock) {
            entries.clear(); desired.clear(); confirmed.clear()
        }
    }

    internal fun clearForTest() {
        synchronized(pressLock) {
            entries.clear(); desired.clear(); confirmed.clear(); running.clear()
        }
        sendVoteForTest = null
    }

    // Presses for one post are serialized: setPostLike is a multi-attempt
    // verify-after-write saga, and two sagas for the same post racing
    // could verify against each other's writes and roll back wrongly.
    // A press during an in-flight saga only replaces the desired state;
    // the drain loop sends the latest desired vote once the current saga
    // settles (coalescing rapid like->dislike->like taps).
    private class Desired(
        val post: CommunityPost,
        val status: LikeStatus,
        val optimistic: PostVoteState,
        val onError: (Throwable) -> Unit,
    )

    private val pressLock = Any()
    private val desired = HashMap<String, Desired>()
    private val confirmed = HashMap<String, PostVoteState>()
    private val running = HashSet<String>()

    /** Test seam: replaces the server saga. */
    internal var sendVoteForTest: (suspend (CommunityPost, LikeStatus) -> Unit)? = null

    /** Optimistic press; rolls the store back and reports on failure. */
    fun press(post: CommunityPost, pressed: LikeStatus, onError: (Throwable) -> Unit) {
        val startLoop = synchronized(pressLock) {
            val before = stateFor(post)
            if (post.id !in running) confirmed[post.id] = before
            val next = postVoteTransition(before.vote, pressed)
            val delta = (if (next == LikeStatus.Like) 1 else 0) - (if (before.vote == LikeStatus.Like) 1 else 0)
            val optimistic = PostVoteState(
                next,
                if (delta != 0) adjustedPostLikeCount(before.likeCountText, delta)?.ifBlank { null }
                else before.likeCountText,
            )
            update(post.id, optimistic)
            desired[post.id] = Desired(post, next, optimistic, onError)
            running.add(post.id)
        }
        if (startLoop) scope.launch { drain(post.id) }
    }

    private suspend fun drain(postId: String) {
        while (true) {
            val want = synchronized(pressLock) { desired[postId] } ?: run {
                synchronized(pressLock) {
                    running.remove(postId); confirmed.remove(postId)
                }
                return
            }
            try {
                sendVoteForTest?.invoke(want.post, want.status)
                    ?: InnerTube.setPostLike(want.post, want.status)
            } catch (e: kotlinx.coroutines.CancellationException) {
                synchronized(pressLock) { running.remove(postId) }
                throw e
            } catch (e: Throwable) {
                val giveUp = synchronized(pressLock) {
                    if (desired[postId] === want) {
                        desired.remove(postId)
                        running.remove(postId)
                        // Roll back to the last server-confirmed state,
                        // not to a superseded optimistic one.
                        confirmed.remove(postId)?.let { entries[postId] = it }
                        true
                    } else {
                        false // a newer press superseded this one; send that
                    }
                }
                if (giveUp) {
                    want.onError(e)
                    return
                }
                continue
            }
            val settled = synchronized(pressLock) {
                confirmed[postId] = want.optimistic
                if (desired[postId] === want) {
                    desired.remove(postId)
                    running.remove(postId)
                    confirmed.remove(postId)
                    true
                } else {
                    false
                }
            }
            if (settled) return
        }
    }
}

// Server JSON is untrusted-shaped: cap recursion so a pathological
// nesting depth cannot stack-overflow the parser walks. Real InnerTube
// responses nest a few dozen levels at most.
internal const val JSON_WALK_MAX_DEPTH = 100

internal fun JSONObject.walk(visit: (key: String, obj: JSONObject) -> Unit) = walk(0, visit)

private fun JSONObject.walk(depth: Int, visit: (key: String, obj: JSONObject) -> Unit) {
    if (depth > JSON_WALK_MAX_DEPTH) return
    val keys = keys()
    while (keys.hasNext()) {
        val k = keys.next()
        when (val v = opt(k)) {
            is JSONObject -> { visit(k, v); v.walk(depth + 1, visit) }
            is JSONArray -> v.walkArray(depth + 1, visit)
        }
    }
}

private fun JSONArray.walkArray(depth: Int, visit: (key: String, obj: JSONObject) -> Unit) {
    if (depth > JSON_WALK_MAX_DEPTH) return
    for (i in 0 until length()) {
        when (val v = opt(i)) {
            is JSONObject -> v.walk(depth + 1, visit)
            is JSONArray -> v.walkArray(depth + 1, visit)
        }
    }
}


internal fun JSONObject.forEachObject(visit: (JSONObject) -> Unit) = forEachObject(0, visit)

private fun JSONObject.forEachObject(depth: Int, visit: (JSONObject) -> Unit) {
    if (depth > JSON_WALK_MAX_DEPTH) return
    visit(this)
    val keys = keys()
    while (keys.hasNext()) {
        when (val v = opt(keys.next())) {
            is JSONObject -> v.forEachObject(depth + 1, visit)
            is JSONArray -> v.forEachObjectInArray(depth + 1, visit)
        }
    }
}

private fun JSONArray.forEachObjectInArray(depth: Int, visit: (JSONObject) -> Unit) {
    if (depth > JSON_WALK_MAX_DEPTH) return
    for (i in 0 until length()) {
        when (val v = opt(i)) {
            is JSONObject -> v.forEachObject(depth + 1, visit)
            is JSONArray -> v.forEachObjectInArray(depth + 1, visit)
        }
    }
}


internal fun JSONObject.text(key: String): String? {
    val o = optJSONObject(key) ?: return optString(key).ifBlank { null }
    o.optString("simpleText").ifBlank { null }?.let { return it }
    o.optString("content").ifBlank { null }?.let { return it }
    val runs = o.optJSONArray("runs") ?: return null
    return (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() }.ifBlank { null }
}


internal fun JSONObject.thumbnails(): List<String>? {
    val arr = optJSONObject("thumbnail")?.optJSONArray("thumbnails") ?: optJSONArray("thumbnails") ?: return null
    return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("url")?.ifBlank { null } }
}

internal fun JSONArray.widestSourceUrl(): String? {
    var best: String? = null
    var bestW = -1
    for (i in 0 until length()) {
        val entry = optJSONObject(i) ?: continue
        val url = entry.optString("url").ifBlank { continue }
        val w = entry.optInt("width", channelAvatarEdgePx(url).takeIf { it > 0 } ?: ytimgThumbnailWidth(url))
        if (w > bestW) {
            bestW = w
            best = url
        }
    }
    return best ?: optJSONObject(length() - 1)?.optString("url")?.ifBlank { null }
}


internal fun JSONObject.bestThumbnailUrl(): String? {
    val arr = optJSONObject("thumbnail")?.optJSONArray("thumbnails") ?: optJSONArray("thumbnails") ?: return null
    var best: String? = null
    var bestW = -1
    for (i in 0 until arr.length()) {
        val entry = arr.optJSONObject(i) ?: continue
        val url = entry.optString("url").ifBlank { continue }
        val w = entry.optInt("width", 0)
        if (w > bestW) {
            bestW = w
            best = url
        }
    }
    return best ?: arr.optJSONObject(arr.length() - 1)?.optString("url")?.ifBlank { null }
}

private fun JSONObject.firstImageSource(): String? = collectStrings("url").firstOrNull { it.contains("ytimg") || it.contains("ggpht") }


internal fun JSONObject.collectStrings(field: String): List<String> {
    val out = mutableListOf<String>()
    fun visitObj(o: JSONObject, depth: Int) {
        if (depth > JSON_WALK_MAX_DEPTH) return
        val keys = o.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            when (val v = o.opt(k)) {
                is String -> if (k == field && v.isNotBlank()) out += v
                is JSONObject -> visitObj(v, depth + 1)
                is JSONArray -> for (i in 0 until v.length()) (v.opt(i) as? JSONObject)?.let { visitObj(it, depth + 1) }
            }
        }
    }
    visitObj(this, 0)
    return out
}
