package com.tensei.ytxtube

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch

/** "Not interested" videos and hidden channels, kept on-device. */
object HiddenStore {
    private const val MAX_HIDDEN = 2000
    private var prefs: SharedPreferences? = null
    var version by mutableStateOf(0)
        private set
    // Ordered so the cap evicts the oldest hides, not arbitrary ones.
    private val videos = LinkedHashSet<String>()
    private val channels = LinkedHashSet<String>()

    fun init(context: Context) {
        val p = context.getSharedPreferences("hidden", Context.MODE_PRIVATE).also { prefs = it }
        // runCatching: a type-poisoned value must not crash every launch;
        // cap on load so a crafted/huge set cannot bloat memory or prefs.
        videos += runCatching { p.getStringSet("videos", emptySet()) }.getOrNull()
            .orEmpty().filter { it.length <= 64 }.take(MAX_HIDDEN)
        channels += runCatching { p.getStringSet("channels", emptySet()) }.getOrNull()
            .orEmpty().filter { it.length <= 200 }.take(MAX_HIDDEN)
    }

    fun isHidden(video: VideoItem): Boolean =
        video.id in videos || video.channel.lowercase() in channels

    private fun addCapped(set: LinkedHashSet<String>, value: String) {
        if (value in set) return
        while (set.size >= MAX_HIDDEN) set.remove(set.first())
        set += value
    }

    fun hideVideo(id: String) {
        if (id.isBlank() || id.length > 64) return
        addCapped(videos, id)
        // Copy: the live set must not be handed to SharedPreferences.
        prefs?.edit()?.putStringSet("videos", HashSet(videos))?.apply()
        version++
    }

    fun hideChannel(channel: String) {
        if (channel.isBlank() || channel.length > 200) return
        addCapped(channels, channel.lowercase())
        prefs?.edit()?.putStringSet("channels", HashSet(channels))?.apply()
        version++
    }
}

/** Light periodic check for new videos from subscribed channels. */
object NewVideoAlerts {
    private var prefs: SharedPreferences? = null
    var enabled by mutableStateOf(true)
        private set

    fun init(context: Context, reschedule: Boolean = true) {
        prefs = context.getSharedPreferences("new_video_alerts", Context.MODE_PRIVATE)
        enabled = prefs?.getBoolean("enabled", true) != false
        // The receiver must never reschedule: setInexactRepeating with the
        // same PendingIntent replaces the alarm and resets its first fire
        // to +60s, so the 6-hour interval was never reached (check ran
        // about every minute).
        if (enabled && reschedule) schedule(context)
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
        val scheduled = android.app.PendingIntent.getBroadcast(
            context, 42, android.content.Intent(context, NewVideoReceiver::class.java),
            android.app.PendingIntent.FLAG_NO_CREATE or android.app.PendingIntent.FLAG_IMMUTABLE,
        )
        if (scheduled != null) return
        alarm.setInexactRepeating(
            android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP,
            android.os.SystemClock.elapsedRealtime() + 15 * 60_000L,
            6 * 60 * 60 * 1000L,
            pending(context),
        )
    }

    fun cancel(context: Context) {
        val intent = pending(context)
        context.getSystemService(android.app.AlarmManager::class.java)?.cancel(intent)
        intent.cancel()
    }

    /**
     * Ordered seen-set update: oldest first, pruned to the newest [cap].
     * A plain HashSet/StringSet has no order, so takeLast() pruned
     * arbitrary ids and already-notified videos could re-alert.
     */
    internal fun mergeSeen(seen: Collection<String>, newIds: List<String>, cap: Int = 300): List<String> {
        val merged = LinkedHashSet(seen)
        merged += newIds
        return merged.toList().takeLast(cap)
    }

    suspend fun check(context: Context) {
        if (!enabled || !Account.signedIn) return
        // Permission first: marking videos seen before this check meant
        // alerts were silently swallowed while permission was denied and
        // never fired once it was granted.
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.POST_NOTIFICATIONS,
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        val page = runCatching { InnerTube.subscriptionsFeed() }.getOrNull() ?: return
        // Ordered storage ("seen_ordered", comma-joined); the legacy
        // unordered StringSet is migrated on first read.
        val seen = prefs?.getString("seen_ordered", null)
            ?.split(',')?.filter { it.isNotEmpty() }
            ?: prefs?.getStringSet("seen", emptySet()).orEmpty().toList()
        val fresh = page.videos.filter { it.id !in seen }
        val firstRun = seen.isEmpty()
        prefs?.edit()
            ?.putString("seen_ordered", mergeSeen(seen, page.videos.map { it.id }).joinToString(","))
            ?.remove("seen")
            ?.apply()
        if (firstRun || fresh.isEmpty()) return
        val manager = context.getSystemService(android.app.NotificationManager::class.java) ?: return
        // NotificationChannel exists only on API 26+ (minSdk is 24).
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                android.app.NotificationChannel("new_videos", "New videos", android.app.NotificationManager.IMPORTANCE_DEFAULT),
            )
        }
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
                NewVideoAlerts.init(context, reschedule = false)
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
    // Account/secure/session hold credentials; new_video_alerts is device
    // state; playback_bandwidth is this device's measured estimate;
    // watch/search history are encrypted with a device Keystore key, so a
    // copy from another device can never be decrypted here.
    private val skip = setOf(
        "account", "secure", "new_video_alerts", "session",
        "playback_bandwidth", "watch_history", "search_history_prefs",
    )

    // Keys whose absolute path only makes sense on the exporting device.
    private val skipKeys = setOf("custom_download_dir")

    // Import allowlist: every prefs file the app is known to use, minus
    // [skip]. Enumerated from all getSharedPreferences/SecureStore call
    // sites; a crafted backup must not create arbitrary new prefs files
    // (which later code might read with a typed getter and crash-loop).
    // Add new prefs files here when they are introduced. Export still
    // enumerates the directory, so a backup made by a newer version keeps
    // files this version's allowlist does not know yet.
    internal val importableFiles = setOf(
        "appearance", "app_flags", "downloads", "hidden", "language_settings",
        "iptv", "local_playlists", "local_subscriptions", "play_queue", "playback",
        "recent_music", "resume", "seen_shorts_prefs", "shorts_resume_prefs",
        "sponsorblock",
    )

    /**
     * True when writing [decoded] cannot change the type of a key that
     * already exists on this device. A type change is what crash-loops:
     * the next typed getter (getBoolean/getFloat/...) throws
     * ClassCastException on every launch. Keys absent on this device
     * have no stored type to protect, so they are accepted as written.
     */
    internal fun importTypeMatches(existing: Any?, decoded: Any?): Boolean {
        if (existing == null || decoded == null) return decoded != null
        return when (existing) {
            is String -> decoded is String
            is Boolean -> decoded is Boolean
            is Int -> decoded is Int
            is Long -> decoded is Long
            is Float -> decoded is Float
            is Set<*> -> decoded is Set<*>
            else -> false
        }
    }

    fun export(context: Context): String {
        val files = mutableMapOf<String, Map<String, Any?>>()
        val dir = java.io.File(context.applicationInfo.dataDir, "shared_prefs")
        dir.listFiles()?.filter { it.extension == "xml" }?.forEach { file ->
            val name = file.nameWithoutExtension
            if (name in skip) return@forEach
            files[name] = context.getSharedPreferences(name, Context.MODE_PRIVATE).all
                .filterKeys { it !in skipKeys }
        }
        return encode(files)
    }

    fun import(context: Context, text: String): Boolean = runCatching {
        val root = org.json.JSONObject(text)
        root.keys().forEach { name ->
            // A crafted backup must not name a prefs file outside shared_prefs,
            // nor invent a prefs file the app does not use.
            if (name in skip || name !in importableFiles) return@forEach
            val obj = root.optJSONObject(name) ?: return@forEach
            val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            val edit = prefs.edit()
            obj.keys().forEach { key ->
                if (key in skipKeys) return@forEach
                // One bad entry must not abort (or poison) the whole import.
                runCatching {
                    val existing = prefs.all[key]
                    val decoded = decode(name, key, obj.get(key), existing)
                    // Never change the type of an existing key (see
                    // importTypeMatches): reject the entry instead.
                    if (!importTypeMatches(existing, decoded)) return@runCatching
                    when (val value = decoded) {
                        is String -> edit.putString(key, value)
                        is Boolean -> edit.putBoolean(key, value)
                        is Int -> edit.putInt(key, value)
                        is Long -> edit.putLong(key, value)
                        is Float -> edit.putFloat(key, value)
                        is Set<*> -> edit.putStringSet(key, value.map { it.toString() }.toSet())
                    }
                }
            }
            edit.apply()
        }
        true
    }.getOrDefault(false)

    /**
     * Typed encoding: every value is wrapped as {"t": type, "v": value},
     * with Long/Float as strings. Plain JSON numbers lose their type —
     * a small Long or a whole Float (speed 1.0) comes back as Integer and
     * the next getLong/getFloat throws ClassCastException on every launch.
     */
    internal fun encode(files: Map<String, Map<String, Any?>>): String {
        val root = org.json.JSONObject()
        files.forEach { (name, values) ->
            val obj = org.json.JSONObject()
            values.forEach { (key, value) ->
                val wrapped = when (value) {
                    is String -> org.json.JSONObject().put("t", "string").put("v", value)
                    is Boolean -> org.json.JSONObject().put("t", "boolean").put("v", value)
                    is Int -> org.json.JSONObject().put("t", "int").put("v", value)
                    is Long -> org.json.JSONObject().put("t", "long").put("v", value.toString())
                    is Float -> org.json.JSONObject().put("t", "float").put("v", value.toString())
                    is Set<*> -> org.json.JSONObject().put("t", "set")
                        .put("v", org.json.JSONArray(value.map { it.toString() }))
                    else -> null
                }
                if (wrapped != null) obj.put(key, wrapped)
            }
            root.put(name, obj)
        }
        return root.toString(2)
    }

    /** Inverse of [encode]; also accepts legacy untyped backups. */
    internal fun decode(file: String, key: String, raw: Any?, existing: Any?): Any? {
        if (raw is org.json.JSONObject) {
            val v = raw.opt("v") ?: return null
            return when (raw.optString("t")) {
                "string" -> v as? String
                "boolean" -> v as? Boolean
                "int" -> (v as? Number)?.toInt()
                "long" -> v.toString().toLongOrNull()
                "float" -> v.toString().toFloatOrNull()
                "set" -> (v as? org.json.JSONArray)?.let { arr ->
                    (0 until arr.length()).map { arr.optString(it) }.toSet()
                }
                else -> null
            }
        }
        // Legacy backup: a whole JSON number is ambiguous (Int, small Long
        // or whole Float). Resolve by the type already on this device,
        // then by the app's known Long/Float keys, then as written.
        if (raw is Number) {
            val target = when {
                existing is Long || existing is Float || existing is Int -> existing
                file == "playback_bandwidth" && key == "estimate_bps" -> 0L
                file == "playback" && (key == "speed_saved" || key.startsWith("channel_speed_")) -> 0f
                else -> null
            }
            return when (target) {
                is Long -> raw.toLong()
                is Float -> raw.toFloat()
                is Int -> raw.toInt()
                else -> if (raw is Double) raw.toFloat() else raw
            }
        }
        return when (raw) {
            is String, is Boolean -> raw
            is org.json.JSONArray -> (0 until raw.length()).map { raw.optString(it) }.toSet()
            else -> null
        }
    }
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

@Immutable
data class Chapter(val title: String, val startMs: Long)

/** Chapters from description timestamps; empty when the video has none. */
object Chapters {
    private val CHAPTER_REGEX = Regex("""(?m)^\s*(\d+:\d{2}(?::\d{2})?)\s*[-–—]?\s*(.+)$""")

    fun parse(description: String?): List<Chapter> {
        if (description.isNullOrBlank()) return emptyList()
        val regex = CHAPTER_REGEX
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
