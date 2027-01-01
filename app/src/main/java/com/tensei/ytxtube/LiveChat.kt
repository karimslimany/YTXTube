package com.tensei.ytxtube

import android.content.Context
import android.util.Base64
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.ByteArrayOutputStream
import java.util.UUID

@Immutable
data class LiveChatMessage(
    val id: String,
    val author: String,
    val text: String,
    val avatar: String? = null,
    val pending: Boolean = false,
)

internal data class LiveChatPage(
    val messages: List<LiveChatMessage>,
    val next: String?,
    val sendParams: String? = null,
    val timeoutMs: Long? = null,
)

/** Server-suggested poll delay, clamped so a bogus value can't spin or stall chat. */
internal fun liveChatPollDelayMs(timeoutMs: Long?): Long =
    timeoutMs?.coerceIn(500L, 30_000L) ?: 2_500L

/** A poll only made progress when the server handed back a *different*
 *  cursor: an unchanged cursor replays the same page forever and is
 *  stale, exactly like a missing one. */
internal fun liveChatCursorAdvanced(cursor: String, next: String?): Boolean =
    !next.isNullOrBlank() && next != cursor

/** Auth failures are not transient network blips: after a few in a row
 *  the session is dead and polling must stop instead of hammering. */
internal fun isLiveChatAuthFailure(t: Throwable): Boolean =
    t is SessionRejectedException || t is NotSignedInException

internal const val LIVE_CHAT_MAX_AUTH_FAILURES = 3
internal const val LIVE_CHAT_MAX_STALE_POLLS = 3

internal data class LiveChatStart(
    val continuation: String,
    val channelId: String?,
    val sendParams: String?,
)

@Stable
class LiveChatState(private val scope: CoroutineScope) {
    var messages by mutableStateOf<List<LiveChatMessage>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var live by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var draft by mutableStateOf("")
    var sending by mutableStateOf(false)
        private set
    var sendError by mutableStateOf<String?>(null)
        private set

    private var videoId: String? = null
    private var channelId: String? = null
    private var sendParams: String? = null
    private var job: Job? = null
    private var sendJob: Job? = null
    // Bumped on every start/stop: blocking IO fetches can return after a
    // switch, and their pages/sends must not land in the new video's chat.
    private var generation = 0

    fun start(id: String, channelHint: String? = null) {
        if (videoId == id && job?.isActive == true) return
        stop()
        val gen = ++generation
        videoId = id
        channelId = channelHint
        sendParams = null
        messages = emptyList()
        loading = true
        live = false
        error = null
        sendError = null
        job = scope.launch {
            try {
                val start: LiveChatStart = withContext(Dispatchers.IO) { LiveChatFeed.start(id) }
                    ?: run {
                        if (gen == generation) {
                            error = "Live chat isn't available for this stream."
                            loading = false
                        }
                        return@launch
                    }
                if (gen != generation || videoId != id) return@launch
                if (channelId == null) channelId = start.channelId
                if (sendParams == null) sendParams = start.sendParams
                var cursor = start.continuation
                var stalePolls = 0
                var failures = 0
                var authFailures = 0
                while (isActive) {
                    val page = try {
                        withContext(Dispatchers.IO) { LiveChatFeed.page(cursor) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (t: Throwable) {
                        if (gen != generation || videoId != id) return@launch
                        if (isLiveChatAuthFailure(t) &&
                            ++authFailures >= LIVE_CHAT_MAX_AUTH_FAILURES
                        ) {
                            // Dead session: stop polling for good.
                            error = YouTube.friendlyError(t)
                            loading = false
                            live = false
                            break
                        }
                        // Transient failures must not kill chat permanently:
                        // retry with capped backoff.
                        failures++
                        if (failures >= 3) error = YouTube.friendlyError(t)
                        delay(minOf(30_000L, 2_500L shl minOf(failures, 4)))
                        continue
                    }
                    if (gen != generation || videoId != id) return@launch
                    failures = 0
                    authFailures = 0
                    error = null
                    if (page.messages.isNotEmpty()) {
                        val seen = messages.mapTo(HashSet()) { it.id }
                        messages = (messages + page.messages.filter { seen.add(it.id) }).takeLast(220)
                    }
                    if (sendParams == null) sendParams = page.sendParams
                    val nextCursor = page.next?.takeIf { it.isNotBlank() }
                    if (liveChatCursorAdvanced(cursor, nextCursor)) {
                        cursor = nextCursor!!
                        stalePolls = 0
                    } else if (++stalePolls >= LIVE_CHAT_MAX_STALE_POLLS) {
                        // Missing *or unchanged* cursor: the stream/chat
                        // is over or wedged; stop instead of replaying.
                        live = false
                        loading = false
                        break
                    }
                    live = true
                    loading = false
                    delay(liveChatPollDelayMs(page.timeoutMs))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                if (gen == generation && videoId == id) {
                    error = YouTube.friendlyError(t)
                    loading = false
                }
            }
        }
    }

    fun stop() {
        generation++
        job?.cancel()
        job = null
        sendJob?.cancel()
        sendJob = null
        // Forget the target entirely: a send tapped after stop/switch
        // must not post into the previous video's chat.
        videoId = null
        channelId = null
        sendParams = null
        loading = false
        live = false
        sending = false
    }

    fun send() {
        val id = videoId ?: return
        val gen = generation
        val channel = channelId
        val params = sendParams
        val text = draft.trim()
        if (text.isEmpty() || sending) return
        if (!Account.signedIn) {
            sendError = "Sign in to chat."
            return
        }
        sending = true
        sendError = null
        sendJob?.cancel()
        sendJob = scope.launch {
            try {
                val sent = withContext(Dispatchers.IO) {
                    LiveChatFeed.send(id, channel, params, text)
                }
                // Switched/stopped while sending: the message went to the
                // old video; don't append it (or clear the draft) here.
                if (gen != generation || videoId != id) return@launch
                if (sent.isEmpty()) {
                    val profile = Account.profile
                    val local = LiveChatMessage(
                        id = "local-${UUID.randomUUID()}",
                        author = profile?.name ?: "You",
                        text = text,
                        avatar = profile?.avatar,
                    )
                    messages = (messages + local).takeLast(220)
                } else {
                    val seen = messages.mapTo(HashSet()) { it.id }
                    messages = (messages + sent.filter { seen.add(it.id) }).takeLast(220)
                }
                draft = ""
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                if (gen == generation && videoId == id) sendError = YouTube.friendlyError(t)
            } finally {
                // An old send job must not re-enable the button for a newer one.
                if (gen == generation && sendJob == coroutineContext[Job]) sending = false
            }
        }
    }
}

object LiveChatFeed {

    internal fun start(videoId: String): LiveChatStart? {
        val root = InnerTube.postAny("next", JSONObject().put("videoId", videoId))
        var token: String? = null
        var channelId: String? = null
        var ownerId: String? = null
        var sendParams: String? = null
        root.walk { key, obj ->
            when (key) {
                "liveChatRenderer" -> {
                    if (token == null) token = firstContinuation(obj.optJSONArray("continuations"))?.first
                }

                "videoOwnerRenderer" -> {
                    if (ownerId == null) {
                        ownerId = obj.optJSONObject("navigationEndpoint")
                            ?.optJSONObject("browseEndpoint")
                            ?.optString("browseId")
                            ?.takeIf { it.startsWith("UC") }
                    }
                }

                "sendLiveChatMessageEndpoint",
                "liveChatSendMessageEndpoint",
                "liveChatSendMessageCommand" -> {
                    if (sendParams == null) {
                        sendParams = obj.optString("params").ifBlank { null }
                    }
                }

                "liveChatMessageInputRenderer" -> {
                    if (sendParams == null) {
                        val endpoint = obj.optJSONObject("sendButton")
                            ?.optJSONObject("buttonRenderer")
                            ?.optJSONObject("serviceEndpoint")
                            ?.let {
                                it.optJSONObject("sendLiveChatMessageEndpoint")
                                    ?: it.optJSONObject("liveChatSendMessageEndpoint")
                            }
                        sendParams = endpoint?.optString("params")?.ifBlank { null }
                    }
                }

                "browseEndpoint" -> {
                    if (channelId == null) {
                        channelId = obj.optString("browseId").takeIf { it.startsWith("UC") }
                    }
                }
            }
        }
        val continuation = token ?: return null
        return LiveChatStart(
            continuation = continuation,
            channelId = ownerId ?: channelId,
            sendParams = sendParams,
        )
    }

    internal fun page(cursor: String): LiveChatPage {
        val root = InnerTube.postAny("live_chat/get_live_chat", JSONObject().put("continuation", cursor))
        val out = ArrayList<LiveChatMessage>()
        var next: String? = null
        var sendParams: String? = null
        var timeoutMs: Long? = null
        root.walk { key, obj ->
            when (key) {
                "liveChatTextMessageRenderer",
                "liveChatPaidMessageRenderer",
                "liveChatMembershipItemRenderer",
                -> parseMessage(obj)?.let(out::add)

                "liveChatContinuation" -> {
                    firstContinuation(obj.optJSONArray("continuations"))?.let { (token, timeout) ->
                        next = token
                        if (timeout != null) timeoutMs = timeout
                    }
                }

                "sendLiveChatMessageEndpoint",
                "liveChatSendMessageEndpoint",
                "liveChatSendMessageCommand" -> {
                    if (sendParams == null) {
                        sendParams = obj.optString("params").ifBlank { null }
                    }
                }

                "liveChatMessageInputRenderer" -> {
                    if (sendParams == null) {
                        val endpoint = obj.optJSONObject("sendButton")
                            ?.optJSONObject("buttonRenderer")
                            ?.optJSONObject("serviceEndpoint")
                            ?.let {
                                it.optJSONObject("sendLiveChatMessageEndpoint")
                                    ?: it.optJSONObject("liveChatSendMessageEndpoint")
                            }
                        sendParams = endpoint?.optString("params")?.ifBlank { null }
                    }
                }
            }
        }
        return LiveChatPage(out.distinctBy { it.id }, next, sendParams, timeoutMs)
    }

    /**
     * Posts a chat message to YouTube's live chat endpoint.
     */
    internal fun send(
        videoId: String,
        channelId: String?,
        pageParams: String?,
        text: String,
    ): List<LiveChatMessage> {
        Account.refreshConfigIfStale()
        val params = pageParams ?: channelId?.let { liveMessageParams(it, videoId) }
            ?: throw IOException("Chat isn't ready yet. Try again in a moment.")
        val body = JSONObject()
            .put("params", params)
            .put("clientMessageId", UUID.randomUUID().toString())
            .put(
                "richMessage",
                JSONObject().put(
                    "textSegments",
                    JSONArray().put(JSONObject().put("text", text)),
                ),
            )
        val root = InnerTube.post("live_chat/send_message", body, allowAuthRetry = false)
        if (root.has("error")) {
            val err = root.optJSONObject("error")
            val msg = err?.optString("message") ?: "YouTube could not send your message"
            throw IOException(msg)
        }
        var errorMsg: String? = null
        val out = ArrayList<LiveChatMessage>()
        root.walk { key, obj ->
            if (key == "liveChatTextMessageRenderer" ||
                key == "liveChatPaidMessageRenderer" ||
                key == "liveChatMembershipItemRenderer"
            ) {
                parseMessage(obj)?.let(out::add)
            } else if (key == "liveChatActionErrorRenderer" || key == "showLiveChatActionErrorAction") {
                errorMsg = obj.text("errorText") ?: obj.optString("errorText").ifBlank { null }
            }
        }
        if (errorMsg != null) {
            throw IOException(errorMsg)
        }
        return out.distinctBy { it.id }
    }

    internal fun liveMessageParams(channelId: String, videoId: String): String {
        val ids = ByteArrayOutputStream().apply {
            write(protoString(1, channelId))
            write(protoString(2, videoId))
        }.toByteArray()
        val params = protoBytes(5, ids)
        val root = ByteArrayOutputStream().apply {
            write(protoBytes(1, params))
            write(protoVarintField(2, 1L))
            write(protoVarintField(3, 4L))
        }.toByteArray()
        return Base64.encodeToString(root, Base64.NO_WRAP)
    }

    private fun protoVarint(value: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var v = value
        while (true) {
            val bits = (v and 0x7f).toInt()
            v = v ushr 7
            if (v == 0L) {
                out.write(bits)
                return out.toByteArray()
            }
            out.write(bits or 0x80)
        }
    }

    private fun protoTag(field: Int, wire: Int): ByteArray =
        protoVarint(((field shl 3) or wire).toLong())

    private fun protoBytes(field: Int, bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(protoTag(field, 2))
        out.write(protoVarint(bytes.size.toLong()))
        out.write(bytes)
        return out.toByteArray()
    }

    private fun protoVarintField(field: Int, value: Long): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(protoTag(field, 0))
        out.write(protoVarint(value))
        return out.toByteArray()
    }

    private fun protoString(field: Int, value: String): ByteArray =
        protoBytes(field, value.toByteArray(Charsets.UTF_8))

    /** Continuation token plus the server's suggested poll timeout, if any. */
    private fun firstContinuation(continuations: JSONArray?): Pair<String, Long?>? {
        if (continuations == null) return null
        for (i in 0 until continuations.length()) {
            val entry = continuations.optJSONObject(i) ?: continue
            continuationFrom(entry)?.let { return it }
        }
        return null
    }

    private fun continuationFrom(entry: JSONObject): Pair<String, Long?>? {
        for (key in listOf(
            "reloadContinuationData",
            "realtimeChatRealtimeContinuationData",
            "invalidationContinuationData",
            "timedContinuationData",
        )) {
            val data = entry.optJSONObject(key) ?: continue
            val token = data.optString("continuation").takeIf { it.isNotBlank() } ?: continue
            val timeout = data.optLong("timeoutMs", 0L).takeIf { it > 0 }
            return token to timeout
        }
        return null
    }

    private fun parseMessage(obj: JSONObject): LiveChatMessage? {
        val author = obj.text("authorName").orEmpty().trim()
        val text = obj.text("message").orEmpty().trim()
        if (author.isBlank() || text.isBlank()) return null
        val avatar = obj.optJSONObject("authorPhoto")?.thumbnails()?.lastOrNull()
        val id = obj.optString("id").ifBlank { obj.optString("messageId") }
            .ifBlank { "${author}_${text}_${obj.optString("timestampUsec")}" }
        return LiveChatMessage(id = id, author = author, text = text, avatar = avatar)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveChatPanel(
    state: LiveChatState,
    onSignIn: () -> Unit,
    onClose: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val list = rememberLazyListState()
    LaunchedEffect(state.messages.size) {
        if (state.messages.isNotEmpty()) runCatching { list.animateScrollToItem(state.messages.lastIndex) }
    }
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surfaceContainerLow,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 320.dp, max = 560.dp)
                .imePadding()
                .padding(bottom = 10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (state.live) c.error else c.onSurfaceVariant),
                )
                Spacer(Modifier.width(8.dp))
                Text("Live chat", fontWeight = FontWeight.ExtraBold, fontSize = 20.sp)
                Spacer(Modifier.weight(1f))
                Box(
                    Modifier.size(42.dp).pressable(onClick = onClose),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.Close,
                        "Close live chat",
                        tint = c.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                when {
                    state.error != null && state.messages.isEmpty() -> Text(
                        state.error.orEmpty(),
                        color = c.onSurfaceVariant,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp),
                    )

                    state.loading && state.messages.isEmpty() -> Box(
                        Modifier.fillMaxWidth().padding(vertical = 34.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
                    }

                    state.messages.isEmpty() -> Text(
                        "Waiting for messages…",
                        color = c.onSurfaceVariant,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp),
                    )

                    else -> LazyColumn(
                        state = list,
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        items(state.messages, key = { it.id }) { message ->
                            LiveChatRow(message)
                        }
                    }
                }
            }
            state.sendError?.let { message ->
                Text(
                    message,
                    color = c.error,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
            if (Account.signedIn) {
                LiveChatComposer(state)
            } else {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(c.surfaceContainer)
                        .pressable { onSignIn() }
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Sign in to chat",
                        color = c.primary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.weight(1f))
                    Icon(
                        Icons.AutoMirrored.Rounded.Send,
                        contentDescription = null,
                        tint = c.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveChatComposer(state: LiveChatState) {
    val c = MaterialTheme.colorScheme
    val context = LocalContext.current
    val view = LocalView.current
    val focus = LocalFocusManager.current
    val canSend = state.draft.isNotBlank() && !state.sending

    fun send() {
        if (!canSend) return
        focus.clearFocus(force = true)
        context.getSystemService(Context.INPUT_METHOD_SERVICE)
            ?.let { it as? InputMethodManager }
            ?.hideSoftInputFromWindow(view.windowToken, 0)
        state.send()
    }

    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(c.surfaceContainer)
            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) {
            if (state.draft.isEmpty()) {
                Text("Chat…", color = c.onSurfaceVariant, fontSize = 14.sp)
            }
            BasicTextField(
                value = state.draft,
                onValueChange = { state.draft = it },
                textStyle = TextStyle(color = c.onSurface, fontSize = 14.sp),
                cursorBrush = SolidColor(c.primary),
                maxLines = 4,
                keyboardOptions = KeyboardOptions(
                    imeAction = ImeAction.Send,
                    capitalization = KeyboardCapitalization.Sentences,
                ),
                keyboardActions = KeyboardActions(onSend = { send() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.width(6.dp))
        Box(
            Modifier
                .size(38.dp)
                .pressable(enabled = canSend) { send() }
                .clip(CircleShape)
                .background(if (canSend) c.primary else c.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            if (state.sending) {
                CircularProgressIndicator(
                    color = c.onPrimary,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(16.dp),
                )
            } else {
                Icon(
                    Icons.AutoMirrored.Rounded.Send,
                    "Send message",
                    tint = if (canSend) c.onPrimary else c.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun LiveChatRow(message: LiveChatMessage) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        ChannelAvatar(message.avatar, message.author, size = 26)
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            ContentText(
                message.author,
                alignToContent = false,
                color = c.onSurfaceVariant,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            ContentText(message.text, color = c.onSurface, fontSize = 13.5.sp, lineHeight = 18.sp)
        }
    }
}
