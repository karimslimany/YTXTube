package com.tensei.ytxtube

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch

/**
 * "Not interested" videos, blocked channels and blocked words, kept
 * on-device. Applied to feed, search and smart lists; history and
 * Continue watching are left alone because the viewer started those.
 */
object HiddenStore {
    private var prefs: SharedPreferences? = null
    var version by mutableStateOf(0)
        private set
    private val videos = HashSet<String>()
    private val channels = HashSet<String>()
    private val channelIds = HashSet<String>()
    private val channelIdNames = HashMap<String, String>()
    private val words = HashSet<String>()

    /** Observable copies for the block-manager UI. */
    var blockedWords by mutableStateOf<List<String>>(emptyList())
        private set
    var blockedChannels by mutableStateOf<List<String>>(emptyList())
        private set

    fun init(context: Context) {
        val p = context.getSharedPreferences("hidden", Context.MODE_PRIVATE).also { prefs = it }
        videos += p.getStringSet("videos", emptySet()).orEmpty()
        channels += p.getStringSet("channels", emptySet()).orEmpty()
        channelIds += p.getStringSet("channelIds", emptySet()).orEmpty()
        words += p.getStringSet("words", emptySet()).orEmpty()
        runCatching {
            val json = org.json.JSONObject(p.getString("channelIdNames", "{}") ?: "{}")
            json.keys().forEach { id -> channelIdNames[id] = json.optString(id) }
        }
        publish()
    }

    fun isHidden(video: VideoItem): Boolean {
        if (video.id in videos) return true
        if (video.channel.lowercase() in channels) return true
        video.channelId()?.let { if (it in channelIds) return true }
        if (words.isEmpty()) return false
        val text = (video.title + " " + video.channel).lowercase()
        return words.any { it in text }
    }

    fun hideVideo(id: String) {
        videos += id
        persist()
    }

    fun hideChannel(channel: String) {
        if (channel.isBlank()) return
        channels += channel.lowercase()
        persist()
    }

    /** Block by name and channel id together, so renames stay blocked. */
    fun hideChannel(video: VideoItem) {
        if (video.channel.isNotBlank()) channels += video.channel.lowercase()
        video.channelId()?.let { id ->
            channelIds += id
            channelIdNames[id] = video.channel.lowercase()
        }
        persist()
    }

    fun unhideChannel(name: String) {
        val key = name.lowercase()
        channels -= key
        val ids = channelIdNames.filterValues { it == key }.keys
        channelIds -= ids
        ids.forEach { channelIdNames.remove(it) }
        persist()
    }

    fun blockWord(word: String) {
        val w = word.trim().lowercase()
        if (w.length < 2) return
        words += w
        persist()
    }

    fun unblockWord(word: String) {
        words -= word.lowercase()
        persist()
    }

    private fun publish() {
        blockedWords = words.sorted()
        blockedChannels = channels.sorted()
    }

    private fun persist() {
        prefs?.edit()
            ?.putStringSet("videos", videos.toSet())
            ?.putStringSet("channels", channels.toSet())
            ?.putStringSet("channelIds", channelIds.toSet())
            ?.putStringSet("words", words.toSet())
            ?.putString(
                "channelIdNames",
                org.json.JSONObject().also { json ->
                    channelIdNames.forEach { (id, name) -> json.put(id, name) }
                }.toString(),
            )
            ?.apply()
        publish()
        version++
    }
}

/** Light periodic check for new videos from subscribed channels. */
object NewVideoAlerts {
    private var prefs: SharedPreferences? = null
    var enabled by mutableStateOf(true)
        private set

    fun init(context: Context) {
        prefs = context.getSharedPreferences("new_video_alerts", Context.MODE_PRIVATE)
        enabled = prefs?.getBoolean("enabled", true) != false
        if (enabled) schedule(context)
    }

    fun setEnabled(context: Context, on: Boolean) {
        enabled = on
        prefs?.edit()?.putBoolean("enabled", on)?.apply()
        if (on) schedule(context) else cancel(context)
    }

    private fun pending(context: Context): android.app.PendingIntent {
        val intent = android.content.Intent(context, NewVideoReceiver::class.java)
        return android.app.PendingIntent.getBroadcast(
            context, 42, intent,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun schedule(context: Context) {
        val alarm = context.getSystemService(android.app.AlarmManager::class.java) ?: return
        alarm.setInexactRepeating(
            android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP,
            android.os.SystemClock.elapsedRealtime() + 60_000,
            6 * 60 * 60 * 1000L,
            pending(context),
        )
    }

    fun cancel(context: Context) {
        context.getSystemService(android.app.AlarmManager::class.java)?.cancel(pending(context))
    }

    suspend fun check(context: Context) {
        if (!enabled || !Account.signedIn) return
        val page = runCatching { InnerTube.subscriptionsFeed() }.getOrNull() ?: return
        val seen = prefs?.getStringSet("seen", emptySet()).orEmpty().toMutableSet()
        val fresh = page.videos.filter { it.id !in seen }
        val firstRun = seen.isEmpty()
        seen += page.videos.map { it.id }
        prefs?.edit()?.putStringSet("seen", seen.toList().takeLast(300).toSet())?.apply()
        if (firstRun || fresh.isEmpty()) return
        val manager = context.getSystemService(android.app.NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            android.app.NotificationChannel("new_videos", "New videos", android.app.NotificationManager.IMPORTANCE_DEFAULT),
        )
        fresh.take(3).forEach { video ->
            val open = android.content.Intent(
                android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse("https://youtu.be/${video.id}"),
                context, MainActivity::class.java,
            )
            val notification = androidx.core.app.NotificationCompat.Builder(context, "new_videos")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(video.channel)
                .setContentText(video.title)
                .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(video.title))
                .setAutoCancel(true)
                .setContentIntent(
                    android.app.PendingIntent.getActivity(
                        context, video.id.hashCode(), open,
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
                .build()
            runCatching { manager.notify(video.id.hashCode(), notification) }
        }
    }
}

class NewVideoReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: android.content.Context, intent: android.content.Intent?) {
        val pending = goAsync()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            try {
                NewVideoAlerts.init(context)
                Account.init(context)
                NewVideoAlerts.check(context)
            } finally {
                pending.finish()
            }
        }
    }
}

/** Export/import settings + local subscriptions/playlists as one JSON file.
 *  Account cookies are never included. */
object SettingsBackup {
    private val skip = setOf("account", "secure", "new_video_alerts")

    fun export(context: Context): String {
        val root = org.json.JSONObject()
        val dir = java.io.File(context.applicationInfo.dataDir, "shared_prefs")
        dir.listFiles()?.filter { it.extension == "xml" }?.forEach { file ->
            val name = file.nameWithoutExtension
            if (name in skip) return@forEach
            val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            val obj = org.json.JSONObject()
            prefs.all.forEach { (key, value) ->
                when (value) {
                    is String, is Boolean, is Int, is Long, is Float -> obj.put(key, value)
                    is Set<*> -> obj.put(key, org.json.JSONArray(value.map { it.toString() }))
                }
            }
            root.put(name, obj)
        }
        return root.toString(2)
    }

    fun import(context: Context, text: String): Boolean = runCatching {
        val root = org.json.JSONObject(text)
        root.keys().forEach { name ->
            if (name in skip) return@forEach
            val obj = root.optJSONObject(name) ?: return@forEach
            val edit = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
            obj.keys().forEach { key ->
                when (val value = obj.get(key)) {
                    is String -> edit.putString(key, value)
                    is Boolean -> edit.putBoolean(key, value)
                    is Int -> edit.putInt(key, value)
                    is Long -> edit.putLong(key, value)
                    is Double -> edit.putFloat(key, value.toFloat())
                    is org.json.JSONArray -> edit.putStringSet(
                        key,
                        (0 until value.length()).map { value.optString(it) }.toSet(),
                    )
                }
            }
            edit.apply()
        }
        true
    }.getOrDefault(false)
}

/** Persisted Play Next queue, restored after exit/restart. */
object QueueStore {
    private var prefs: android.content.SharedPreferences? = null

    fun init(context: android.content.Context) {
        prefs = context.getSharedPreferences("play_queue", android.content.Context.MODE_PRIVATE)
    }

    fun save(items: List<VideoItem>) {
        val arr = org.json.JSONArray()
        items.take(100).forEach { v ->
            arr.put(
                org.json.JSONObject()
                    .put("id", v.id).put("title", v.title).put("channel", v.channel)
                    .put("thumb", v.thumbnail ?: ""),
            )
        }
        prefs?.edit()?.putString("queue", arr.toString())?.apply()
    }

    fun load(): List<VideoItem> {
        val raw = prefs?.getString("queue", null) ?: return emptyList()
        val arr = runCatching { org.json.JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").ifBlank { return@mapNotNull null }
            VideoItem(
                id = id,
                title = o.optString("title"),
                channel = o.optString("channel"),
                channelUrl = null,
                thumbnail = o.optString("thumb").ifBlank { null },
                avatar = null,
                durationSec = 0,
                views = -1,
                uploaded = null,
            )
        }
    }
}

data class Chapter(val title: String, val startMs: Long)

/** Chapters from description timestamps; empty when the video has none. */
object Chapters {
    fun parse(description: String?): List<Chapter> {
        if (description.isNullOrBlank()) return emptyList()
        val regex = Regex("""(?m)^\s*(\d+:\d{2}(?::\d{2})?)\s*[-–—]?\s*(.+)$""")
        val list = description.lineSequence().mapNotNull { line ->
            val m = regex.find(line) ?: return@mapNotNull null
            val parts = m.groupValues[1].split(':').mapNotNull { it.toLongOrNull() }
            if (parts.size !in 2..3) return@mapNotNull null
            val ms = parts.fold(0L) { acc, v -> acc * 60 + v } * 1000
            val title = m.groupValues[2].trim().takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Chapter(title, ms)
        }.toList().sortedBy { it.startMs }
        return if (list.size >= 3 && list.first().startMs <= 10_000) list else emptyList()
    }

    fun at(chapters: List<Chapter>, positionMs: Long): Chapter? =
        chapters.lastOrNull { it.startMs <= positionMs }
}
