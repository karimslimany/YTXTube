package com.tensei.ytxtube

import android.content.ContentValues
import android.content.Context
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat as AndroidMediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.MediaFormat as StreamFormat
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

private const val TAG = "YTXTubeDl"

/** Task identity: HDR gets its own key so SDR+HDR of one video can both
 *  download; the SDR key keeps its legacy form for restored/timeout keys. */
internal fun downloadTaskKey(videoId: String, height: Int, hdr: Boolean): String =
    if (hdr) "$videoId@${height}hdr" else "$videoId@$height"

/**
 * Files "clear cache & downloads" may delete: exactly the known task
 * files, known-key work files and known thumbnails the caller passes in
 * — never a filename-pattern match. The download folder may be a shared
 * user folder, and a foreign file that merely looks like our work file
 * (`<id>_1080_video.part`, `thumbs/<id>.jpg`) is not ours to delete.
 * Orphaned work files whose task is no longer known therefore survive a
 * clear; that is the safe side of the trade-off.
 */
internal fun isOwnedDownloadFile(name: String, knownFiles: Set<String>): Boolean =
    name in knownFiles

internal fun isOwnedThumbFile(name: String, knownThumbs: Set<String>): Boolean =
    name in knownThumbs

/** True when internal cache can stage [stagedBytes] with 20% headroom. */
internal fun muxStagingFits(usableSpace: Long, stagedBytes: Long): Boolean =
    stagedBytes <= 0L || usableSpace >= stagedBytes + stagedBytes / 5

/** Restored entries become file paths: reject anything escaping the dir. */
internal fun restoredDownloadEntryValid(id: String, height: Int, name: String): Boolean =
    height in 0..4320 && name.isNotBlank() && '/' !in name && '\\' !in name &&
        name != "." && name != ".." && id.matches(Regex("[A-Za-z0-9_-]{11}"))

/** A download file name exactly as [Downloads.fileNameFor] writes it. */
internal data class ParsedDownloadFileName(
    val title: String,
    val height: Int,
    val hdr: Boolean,
    val videoId: String,
    val container: String,
)

private val DOWNLOAD_FILE_NAME =
    Regex("""(.+) \[(?:(\d{2,5})p( HDR)?|Audio)\] ([A-Za-z0-9_-]{11})\.(mp4|webm|m4a)""")

/**
 * Strict inverse of [Downloads.fileNameFor] for the restore scan: only
 * names this app could have written are adopted as completed downloads.
 * A loose "ends in .m4a / contains [1080p]" test adopted unrelated user
 * files (any song in a shared Music folder became a "download"), and it
 * missed `[720p HDR]` files entirely. Audio is `.m4a` at height 0; video
 * heights are `.mp4`/`.webm`.
 */
internal fun parseDownloadFileName(name: String): ParsedDownloadFileName? {
    val match = DOWNLOAD_FILE_NAME.matchEntire(name) ?: return null
    val (title, heightText, hdrText, id, ext) = match.destructured
    if (title.isBlank()) return null
    return if (heightText.isEmpty()) {
        if (ext != "m4a") null
        else ParsedDownloadFileName(title.trim(), 0, false, id, "mp4")
    } else {
        if (ext == "m4a") return null
        val height = heightText.toIntOrNull()?.takeIf { it > 0 } ?: return null
        ParsedDownloadFileName(title.trim(), height, hdrText.isNotEmpty(), id, ext)
    }
}

/** Parsed chunk-progress sidecar: fully fetched chunks + mid-chunk bytes. */
internal data class ChunkSidecarState(val done: Set<Int>, val partials: Map<Int, Long>)

private val SIDECAR_ENTRY = Regex("""(0|[1-9]\d*)(?::(0|[1-9]\d*))?""")

/**
 * Strict sidecar grammar, the inverse of [ChunkProgressSidecar.persist]:
 * `<chunkSize>,<entry>,...` where an entry is `<index>` (chunk complete)
 * or `<index>:<bytes>` (that many bytes of the chunk are on disk).
 * Anything the writer could never produce — a malformed entry, a zero /
 * full / oversize partial, a conflicting duplicate — leaves that chunk
 * pending (re-fetched and overwritten) instead of trusting it as done:
 * the old lenient parse treated `3:abc`, `3:0` and `3:999999999` as a
 * completed chunk, splicing unwritten bytes into the finished file.
 * Identical duplicates are deduplicated.
 */
internal fun parseChunkSidecar(
    content: String,
    chunkSize: Long,
    chunkCount: Int,
    chunkLength: (Int) -> Long,
): ChunkSidecarState {
    val empty = ChunkSidecarState(emptySet(), emptyMap())
    val tokens = content.split(',')
    if (tokens.firstOrNull()?.toLongOrNull() != chunkSize) return empty
    // The writer emits a trailing comma when nothing is recorded yet.
    val entries = tokens.drop(1).let { if (it.lastOrNull() == "") it.dropLast(1) else it }
    val done = HashSet<Int>()
    val partials = HashMap<Int, Long>()
    val conflicted = HashSet<Int>()
    for (entry in entries) {
        val match = SIDECAR_ENTRY.matchEntire(entry) ?: continue
        val index = match.groupValues[1].toIntOrNull() ?: continue
        if (index !in 0 until chunkCount || index in conflicted) continue
        val bytesText = match.groupValues[2]
        if (bytesText.isEmpty()) {
            // A plain entry conflicting with an earlier partial is ambiguous.
            if (partials.remove(index) != null) {
                conflicted += index
            } else {
                done += index
            }
        } else {
            val bytes = bytesText.toLongOrNull() ?: continue
            if (bytes <= 0L || bytes >= chunkLength(index)) {
                // Zero/full/oversize partial: not done, just pending.
                done -= index
                partials -= index
                conflicted += index
            } else if (index in done || (partials[index] != null && partials[index] != bytes)) {
                done -= index
                partials -= index
                conflicted += index
            } else {
                partials[index] = bytes
            }
        }
    }
    return ChunkSidecarState(done, partials)
}

/** A parsed `Content-Range: bytes <start>-<end>/<total>` header. */
internal data class ContentRange(val start: Long, val end: Long, val total: Long)

private val CONTENT_RANGE = Regex("""bytes (\d+)-(\d+)/(\d+)""")

/**
 * Strict Content-Range parse. `*` totals and malformed values return
 * null: range responses are only trusted when they state exactly which
 * bytes they carry, so a misbehaving server can never splice bytes at
 * the wrong offset into a download.
 */
internal fun parseContentRange(header: String?): ContentRange? {
    val match = header?.trim()?.let { CONTENT_RANGE.matchEntire(it) } ?: return null
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].toLongOrNull() ?: return null
    val total = match.groupValues[3].toLongOrNull() ?: return null
    if (start < 0L || end < start || total <= end) return null
    return ContentRange(start, end, total)
}

/**
 * Work dispenser for the bounded download lanes: each lane atomically
 * claims the next pending position, so every chunk is handed out exactly
 * once and lanes that finish early immediately take more work. Returns
 * null once all [itemCount] positions have been claimed.
 */
internal class ChunkLaneCursor(private val itemCount: Int) {
    private val next = AtomicInteger(0)

    fun nextPosition(): Int? = next.getAndIncrement().takeIf { it < itemCount }
}

/**
 * Chunk-progress sidecar writer. Chunk coroutines finish in parallel, so
 * snapshot+write is serialized on one lock and published via tmp+rename:
 * concurrent persists can neither interleave bytes nor overwrite a newer
 * snapshot with an older one.
 */
internal class ChunkProgressSidecar(private val file: File, private val chunkSize: Long) {
    private val lock = Any()

    fun persist(done: MutableSet<Int>, partials: MutableMap<Int, Long>) {
        synchronized(lock) {
            val entries = synchronized(done) {
                val list = ArrayList<String>()
                done.sorted().forEach { list.add(it.toString()) }
                synchronized(partials) {
                    partials.entries.sortedBy { it.key }
                        .forEach { (i, b) -> if (i !in done) list.add("$i:$b") }
                }
                list
            }
            val content = chunkSize.toString() + "," + entries.joinToString(",")
            runCatching {
                val tmp = File(file.path + ".tmp")
                tmp.writeText(content)
                if (!tmp.renameTo(file)) {
                    file.writeText(content)
                    tmp.delete()
                }
            }
        }
    }
}

enum class DownloadStatus { Queued, Downloading, Processing, Paused, Complete, Failed }





@Stable
class DownloadTask(
    val videoId: String,
    val title: String,
    val channel: String,
    val thumbnail: String?,
    val durationSec: Long,
    val height: Int,
    initialFileName: String,
    initialContainer: String = "mp4",
    val hdr: Boolean = false,
    downloaded: Long = 0L,
    total: Long = -1L,
    status: DownloadStatus = DownloadStatus.Queued,
) {
    val key: String get() = downloadTaskKey(videoId, height, hdr)

    // Mutable: a resumed download whose stream container changed
    // (mp4 <-> webm) renames its target instead of writing one
    // container's bytes into a file named for the other.
    var fileName by mutableStateOf(initialFileName)
        internal set
    var container by mutableStateOf(initialContainer)
        internal set

    var downloaded by mutableStateOf(downloaded)
        internal set
    var total by mutableStateOf(total)
        internal set
    var status by mutableStateOf(status)
        internal set
    var error by mutableStateOf<String?>(null)
        internal set
    /** Local copy of the thumbnail, saved with the download so it shows offline. */
    var thumbFile by mutableStateOf<String?>(null)
        internal set
    /** content:// URI of the published copy (MediaStore/SAF), if published. */
    var publishedUri by mutableStateOf<String?>(null)
        internal set

    val progress: Float
        get() = when {
            status == DownloadStatus.Complete || status == DownloadStatus.Processing -> 1f
            total > 0L -> (downloaded.toFloat() / total).coerceIn(0f, 1f)
            else -> 0f
        }

    val file: File get() = Downloads.fileFor(fileName)
    val localUri: String get() = publishedUri ?: Uri.fromFile(file).toString()
    val played: Boolean
        get() = status == DownloadStatus.Complete && (publishedUri != null || file.exists())
}


data class DownloadOption(
    val height: Int,
    val muxed: VideoStream?,
    val video: VideoStream?,
    val audio: AudioStream?,
    val estimatedBytes: Long,
    val container: String = "mp4",
    val hdr: Boolean = false,
) {
    val needsMux: Boolean get() = muxed == null
    val label: String get() = "${height}p${if (hdr) " HDR" else ""}"
    val containerLabel: String get() = if (container == "webm") "WebM" else "MP4"
}









/** Next mux buffer capacity: at least [needed], doubling, capped 64 MB. */
internal fun muxBufferCapacity(current: Int, needed: Long): Int {
    if (needed <= current) return current
    var cap = maxOf(current, 64 * 1024).toLong()
    while (cap < needed && cap < 64L * 1024 * 1024) cap *= 2
    return cap.coerceAtMost(64L * 1024 * 1024).toInt()
}

/** Reorder window bound: frame count AND bytes (one sample always allowed). */
internal fun reorderWindowFull(count: Int, bytes: Long): Boolean =
    count > 24 || (count > 0 && bytes >= 32L * 1024 * 1024)

object Downloads {
    private const val MAX_ACTIVE = 2
    private const val PERSIST_KEY = "tasks"
    private const val TIMEOUT_KEY = "timeout_paused"
    /** Sanity cap for restored byte counts (1 TB). */
    private const val MAX_RESTORED_BYTES = 1_000_000_000_000L

    /** True after Android 15's dataSync timeout paused the downloads. */
    @Volatile
    var timedOut: Boolean = false
        private set

    @Volatile
    private var seenForeground: Boolean = false
    private const val PREFS = "downloads"

    val tasks: SnapshotStateList<DownloadTask> = mutableStateListOf()
    var initialized by mutableStateOf(false)
        private set

    val busy: Boolean
        get() = tasks.any {
            it.status == DownloadStatus.Downloading || it.status == DownloadStatus.Queued ||
                it.status == DownloadStatus.Processing
        }

    /** True while the foreground service should run: work exists and is
     *  not merely queued behind the Wi-Fi-only block. */
    val serviceActive: Boolean
        get() = tasks.any {
            it.status == DownloadStatus.Downloading || it.status == DownloadStatus.Processing ||
                (it.status == DownloadStatus.Queued &&
                    !(DownloadSettings.wifiOnly && NetworkSpeed.isOnMobileData()))
        }

    /** Keys paused by the Wi-Fi-only rule (never manual pauses). */
    private val wifiPausedKeys = ConcurrentHashMap.newKeySet<String>()


    val progress: Float
        get() {
            val active = tasks.filter {
                it.status == DownloadStatus.Downloading || it.status == DownloadStatus.Queued ||
                    it.status == DownloadStatus.Processing
            }
            return if (active.isEmpty()) 0f else active.map { it.progress }.average().toFloat()
        }

    private lateinit var dir: File
    private var appContext: Context? = null
    private lateinit var prefs: android.content.SharedPreferences

    /**
     * Downloads must NOT inherit the shared client's 45-second call timeout:
     * it killed every long download mid-stream, and the retry then wiped the
     * partial file — the "downloads crawl, then cancel and restart at ~5%"
     * bug. This client shares the pool but has no call timeout.
     */
    private val downloadClient: okhttp3.OkHttpClient by lazy {
        Net.client.newBuilder()
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            // Media bytes must never land in the shared 32 MB HTTP cache:
            // they would evict the metadata responses it exists for.
            .cache(null)
            // Downloads get their own dispatcher so the parallel chunk
            // lanes really run at once — the video server throttles per
            // connection, so lanes are what make downloads fast.
            .dispatcher(
                okhttp3.Dispatcher().apply {
                    maxRequests = 32
                    maxRequestsPerHost = 12
                },
            )
            .build()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, kotlinx.coroutines.Job>()
    private val pumpLock = Any()
    private val lastPersist = ConcurrentHashMap<String, Long>()
    private val lastReport = ConcurrentHashMap<String, Long>()

    private const val KEY_CUSTOM_DIR = "custom_download_dir"
    private const val KEY_CUSTOM_TREE = "custom_download_tree_uri"
    private const val KEY_PUBLISH_MUSIC = "publish_downloads_to_music"

    val currentDownloadDir: File get() = if (::dir.isInitialized) dir else defaultDownloadDir()

    /** Legacy public folder (pre-scoped-storage builds wrote here via File). */
    fun defaultDownloadDir(): File {
        val pubDownloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val dir = File(pubDownloads, "Tubo Downloads")
        val legacy = File(pubDownloads, "YTXTube Downloads")
        return if (dir.exists() || !legacy.exists()) dir else legacy
    }

    /**
     * Work/final staging lives in app-private storage: with scoped
     * storage (targetSdk 36, no WRITE_EXTERNAL_STORAGE) plain File
     * writes to public Downloads or a SAF-picked folder are not
     * guaranteed. Completed files are published via MediaStore/SAF
     * (see publishCompleted); the private copy is then removed.
     */
    private fun privateDownloadDir(context: Context): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(context.filesDir, "downloads")
        return File(base, "Tubo Downloads")
    }

    /** Human label of where completed downloads are published. */
    fun publishTargetLabel(): String {
        if (!::prefs.isInitialized) return "Downloads/Tubo Downloads"
        prefs.getString(KEY_CUSTOM_TREE, null)?.let { tree ->
            val docId = runCatching { DocumentsContract.getTreeDocumentId(Uri.parse(tree)) }.getOrNull()
            return docId?.substringAfter(':', docId)?.ifBlank { null } ?: "Selected folder"
        }
        return if (prefs.getBoolean(KEY_PUBLISH_MUSIC, false)) "Music/Tubo" else "Downloads/Tubo Downloads"
    }

    fun init(context: Context) {
        if (initialized) return
        appContext = context.applicationContext
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        dir = privateDownloadDir(context).apply { runCatching { mkdirs() } }
        migrateLegacyDownloads()
        val restored = restore()
        initialized = true
        if (restored) persist()
        if (seenForeground) onAppForeground()
    }

    /**
     * One-time move of downloads/work files written by older builds to
     * the public/custom folder into private staging, so existing tasks
     * keep playing/resuming. Only names this app writes are touched.
     */
    private fun migrateLegacyDownloads() {
        val candidates = listOfNotNull(
            prefs.getString(KEY_CUSTOM_DIR, null)?.takeIf { it.isNotBlank() }?.let { File(it) },
            defaultDownloadDir(),
        ).distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.path) }
        for (old in candidates) {
            if (!old.isDirectory) continue
            if (runCatching { old.canonicalPath == dir.canonicalPath }.getOrDefault(false)) continue
            runCatching {
                old.listFiles()?.forEach { f ->
                    if (!f.isFile) return@forEach
                    val owned = parseDownloadFileName(f.name) != null ||
                        f.name.endsWith(".part") || f.name.endsWith(".chunks") ||
                        f.name.endsWith(".chunks.tmp")
                    if (!owned) return@forEach
                    val dest = File(dir, f.name)
                    if (dest.exists()) return@forEach
                    if (!f.renameTo(dest)) {
                        runCatching { f.copyTo(dest); f.delete() }
                    }
                }
                val oldThumbs = File(old, "thumbs")
                if (oldThumbs.isDirectory) {
                    val newThumbs = File(dir, "thumbs").apply { mkdirs() }
                    oldThumbs.listFiles()?.forEach { f ->
                        if (f.isFile && f.name.endsWith(".jpg")) {
                            val dest = File(newThumbs, f.name)
                            if (!dest.exists() && !f.renameTo(dest)) {
                                runCatching { f.copyTo(dest); f.delete() }
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Android 15 capped the dataSync foreground service: pause the
     * Downloading/Queued/Processing tasks, remember their keys, and mark
     * them Paused before cancelling jobs so nothing restarts them in the
     * background. Processing is included: the mux runs under the same
     * job/service, and leaving it running past the timeout risks the
     * system killing the process mid-mux; its parts stay on disk, so the
     * resume re-checks the (complete) chunks and re-muxes. They resume
     * when the app next comes to the foreground.
     */
    @Synchronized
    fun pauseForTimeout() {
        if (!initialized) return
        timedOut = true
        val affected = tasks.filter {
            it.status == DownloadStatus.Downloading || it.status == DownloadStatus.Queued ||
                it.status == DownloadStatus.Processing
        }
        prefs.edit().putStringSet(TIMEOUT_KEY, affected.map { it.key }.toSet()).apply()
        affected.forEach { it.status = DownloadStatus.Paused }
        // Cancel but keep the job registered until execute()'s finally:
        // it may still be writing, and unregistering here would let a
        // resume start a second writer for the same key/files.
        affected.forEach { jobs[it.key]?.cancel() }
        persist()
        DownloadService.sync(appContext)
    }

    /** Resume only the tasks the timeout paused, once the app is foreground. */
    @Synchronized
    fun onAppForeground() {
        seenForeground = true
        if (!initialized) return
        timedOut = false
        val keys = prefs.getStringSet(TIMEOUT_KEY, emptySet()).orEmpty()
        if (keys.isNotEmpty()) {
            prefs.edit().remove(TIMEOUT_KEY).apply()
            tasks.filter { it.key in keys && it.status == DownloadStatus.Paused }
                .forEach { resume(it) }
        }
        onNetworkChanged()
        DownloadService.sync(appContext)
    }

    /**
     * Wi-Fi-only enforcement on network/toggle changes: pause running
     * transfers when traffic falls to mobile data, resume only those
     * (plus launch queued ones) when Wi-Fi is back. Manual pauses are
     * never in [wifiPausedKeys], so they stay paused. Processing (local
     * muxing) is left alone. Idempotent; safe to call on every callback.
     */
    fun onNetworkChanged() {
        if (!initialized) return
        if (DownloadSettings.wifiOnly && NetworkSpeed.isOnMobileData()) {
            val affected = tasks.filter { it.status == DownloadStatus.Downloading }
            if (affected.isNotEmpty()) {
                wifiPausedKeys += affected.map { it.key }
                affected.forEach { it.status = DownloadStatus.Paused }
                affected.forEach { jobs[it.key]?.cancel() }
                persist()
            }
            DownloadService.sync(appContext)
        } else if (!timedOut) {
            val keys = wifiPausedKeys.toSet()
            wifiPausedKeys.clear()
            tasks.filter { it.key in keys && it.status == DownloadStatus.Paused }
                .forEach { resume(it) }
            pump()
        }
    }

    /**
     * Publish completed downloads into the SAF tree the user picked.
     * Refused while tasks exist (their published copies live in the old
     * target); Settings surfaces why.
     */
    fun setCustomTreeUri(treeUri: String): Boolean {
        if (!initialized || tasks.isNotEmpty() || jobs.isNotEmpty()) return false
        val uri = runCatching { Uri.parse(treeUri) }.getOrNull() ?: return false
        if (uri.scheme != "content") return false
        prefs.edit()
            .putString(KEY_CUSTOM_TREE, treeUri)
            .remove(KEY_CUSTOM_DIR)
            .putBoolean(KEY_PUBLISH_MUSIC, false)
            .apply()
        return true
    }

    /** Publish completed downloads to Music/Tubo instead of Downloads. */
    fun setPublishToMusic(): Boolean {
        if (!initialized || tasks.isNotEmpty() || jobs.isNotEmpty()) return false
        prefs.edit()
            .remove(KEY_CUSTOM_TREE)
            .remove(KEY_CUSTOM_DIR)
            .putBoolean(KEY_PUBLISH_MUSIC, true)
            .apply()
        return true
    }

    fun resetToDefaultDownloadDir(): Boolean {
        if (!initialized || tasks.isNotEmpty() || jobs.isNotEmpty()) return false
        prefs.edit()
            .remove(KEY_CUSTOM_TREE)
            .remove(KEY_CUSTOM_DIR)
            .putBoolean(KEY_PUBLISH_MUSIC, false)
            .apply()
        return true
    }

    // A video id is only ever [A-Za-z0-9_-]; anything else (restored or
    // tampered state) must never reach a file path unsanitized.
    // internal (not private) so filename sanitization is unit-tested.
    internal fun safeId(id: String): String =
        id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64).ifBlank { "video" }

    /** Canonical-path guard: the resolved file must stay inside [dir]. */
    fun fileFor(name: String): File {
        val base = dir.canonicalFile
        val candidate = File(base, name).canonicalFile
        require(candidate.path.startsWith(base.path + File.separator)) { "Invalid download path" }
        return candidate
    }


    suspend fun options(id: String): List<DownloadOption> = withContext(Dispatchers.IO) {
        val info = StreamCache.getOrLoad(id)
        HdrFormats.install(id, info)
        optionsFor(info)
    }

    private fun optionsFor(info: StreamInfo): List<DownloadOption> {
        val audioMp4 = bestAudio(info, webm = false)
        val audioOpus = bestAudio(info, webm = true)
        val muxed = info.videoStreams.filter {
            it.isUrl && it.height > 0 && it.format == StreamFormat.MPEG_4 &&
                it.codec.orEmpty().startsWith("avc")
        }
        val videos = info.videoOnlyStreams.filter {
            it.isUrl && it.deliveryMethod == org.schabi.newpipe.extractor.stream.DeliveryMethod.PROGRESSIVE_HTTP &&
                it.height > 0
        }
        val heights = sortedSetOf<Int>()
        muxed.forEach { heights.add(qualityTier(it.width, it.height)) }
        videos.forEach { heights.add(qualityTier(it.width, it.height)) }

        return heights.sortedDescending().mapNotNull { height ->
            val atHeight = videos.filter { qualityTier(it.width, it.height) == height }
            val sdr = atHeight.filterNot(HdrSupport::isHdrCodec)
            val hdr = atHeight.filter(HdrSupport::isHdrCodec)

            val muxedAt = muxed.filter { qualityTier(it.width, it.height) == height }
                .maxByOrNull { it.bitrate }
            if (muxedAt != null) {
                return@mapNotNull option(height, muxedAt, null, null, info, "mp4", false)
            }

            // MP4/H.264 is the most compatible choice through 1080p.
            val avc = sdr.filter {
                it.format == StreamFormat.MPEG_4 && it.codec.orEmpty().startsWith("avc")
            }.maxByOrNull { it.bitrate }
            if (height <= 1080 && avc != null && audioMp4 != null) {
                return@mapNotNull option(height, null, avc, audioMp4, info, "mp4", false)
            }

            // 1440p/2160p: VP9 WebM + Opus, muxed by MediaMuxer on Android 10+.
            val vp9 = sdr.filter {
                it.format == StreamFormat.WEBM && it.codec.orEmpty().startsWith("vp9")
            }.maxByOrNull { it.bitrate }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && vp9 != null && audioOpus != null) {
                return@mapNotNull option(height, null, vp9, audioOpus, info, "webm", false)
            }

            val av1 = sdr.filter {
                it.format == StreamFormat.MPEG_4 && it.codec.orEmpty().startsWith("av01")
            }.maxByOrNull { it.bitrate }
            if (Build.VERSION.SDK_INT >= 34 && av1 != null && audioMp4 != null) {
                return@mapNotNull option(height, null, av1, audioMp4, info, "mp4", false)
            }

            // A video that only ships HDR at this height is still downloadable.
            val hdrVp9 = hdr.filter {
                it.format == StreamFormat.WEBM && it.codec.orEmpty().startsWith("vp9")
            }.maxByOrNull { it.bitrate }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hdrVp9 != null && audioOpus != null) {
                return@mapNotNull option(height, null, hdrVp9, audioOpus, info, "webm", true)
            }
            val hdrAv1 = hdr.filter {
                it.format == StreamFormat.MPEG_4 && it.codec.orEmpty().startsWith("av01")
            }.maxByOrNull { it.bitrate }
            if (Build.VERSION.SDK_INT >= 34 && hdrAv1 != null && audioMp4 != null) {
                return@mapNotNull option(height, null, hdrAv1, audioMp4, info, "mp4", true)
            }
            null
        }
    }

    private fun option(
        height: Int,
        muxed: VideoStream?,
        video: VideoStream?,
        audio: AudioStream?,
        info: StreamInfo,
        container: String,
        hdr: Boolean,
    ): DownloadOption {
        val bits = if (muxed != null) muxed.bitrate.toLong()
        else (video?.bitrate ?: 0).toLong() + (audio?.averageBitrate ?: 0)
        val estimate = if (bits > 0 && info.duration > 0) bits * info.duration / 8 else -1L
        return DownloadOption(height, muxed, video, audio, estimate, container, hdr)
    }

    private fun bestAudio(info: StreamInfo, webm: Boolean): AudioStream? = info.audioStreams
        .filter {
            if (webm) {
                it.format == StreamFormat.WEBMA_OPUS || it.format == StreamFormat.OPUS ||
                    (it.format == StreamFormat.WEBMA && it.codec.orEmpty().startsWith("opus"))
            } else {
                it.format == StreamFormat.M4A
            }
        }
        .maxByOrNull { max(it.averageBitrate, it.bitrate) }

    val musicDownloads: List<DownloadTask>
        get() = tasks.filter { (it.height == 0 || it.fileName.endsWith(".m4a")) && it.status == DownloadStatus.Complete }

    fun enqueueMusic(video: VideoItem): Boolean = enqueueAudio(video)

    fun enqueueAudio(video: VideoItem): Boolean {
        if (!initialized) return false
        val key = "${video.id}@0"
        if (tasks.any { it.key == key }) return false
        val name = fileNameFor(video, 0)
        val task = DownloadTask(
            videoId = video.id,
            title = video.title,
            channel = video.channel,
            thumbnail = video.thumbnail,
            durationSec = video.durationSec,
            height = 0,
            initialFileName = name,
            status = DownloadStatus.Queued,
        )
        tasks.add(0, task)
        persist()
        pump()
        return true
    }

    fun enqueue(video: VideoItem, option: DownloadOption): Boolean {
        if (!initialized) return false
        val key = downloadTaskKey(video.id, option.height, option.hdr)
        if (tasks.any { it.key == key }) return false
        val name = fileNameFor(video, option.height, option.container, option.hdr)
        val task = DownloadTask(
            videoId = video.id,
            title = video.title,
            channel = video.channel,
            thumbnail = video.thumbnail,
            durationSec = video.durationSec,
            height = option.height,
            initialFileName = name,
            initialContainer = option.container,
            hdr = option.hdr,
            status = DownloadStatus.Queued,
        )
        tasks.add(0, task)
        persist()
        pump()
        return true
    }

    fun pause(task: DownloadTask) {
        if (task.status != DownloadStatus.Downloading && task.status != DownloadStatus.Queued &&
            task.status != DownloadStatus.Processing
        ) return
        wifiPausedKeys.remove(task.key)
        task.status = DownloadStatus.Paused
        // Keep the cancelling job registered until execute()'s finally
        // unregisters it: the transfer may still be writing (blocking
        // IO only observes cancellation periodically), so a resume must
        // not start a second writer for the same key/files. pump()
        // skips keys with a registered job; the finally re-pumps.
        jobs[task.key]?.cancel()
        persist()
        pump()
    }

    fun resume(task: DownloadTask) {
        if (task.status != DownloadStatus.Paused && task.status != DownloadStatus.Failed) return
        wifiPausedKeys.remove(task.key)
        // Keep the partial files: the transfer resumes from the bytes on
        // disk instead of starting the whole download over.
        task.error = null
        task.status = DownloadStatus.Queued
        persist()
        pump()
    }

    /** Work-file names a task owns, for known-files-only deletion. */
    private fun workFileNames(task: DownloadTask): List<String> =
        listOf("video", "audio").flatMap { kind ->
            val base = workFile(task, kind).name
            listOf(base, "$base.chunks", "$base.chunks.tmp")
        }

    private fun knownFileNames(list: List<DownloadTask>): Set<String> =
        list.flatMapTo(HashSet()) { listOf(it.fileName) + workFileNames(it) }

    private fun knownThumbNames(list: List<DownloadTask>): Set<String> =
        list.flatMapTo(HashSet()) { task ->
            listOfNotNull(
                "${safeId(task.videoId)}.jpg",
                "${safeId(task.videoId)}.jpg.tmp",
                thumbTmpName(task),
                task.thumbFile?.let { File(it).name },
            )
        }

    private fun thumbTmpName(task: DownloadTask): String =
        "${safeId(task.videoId)}.jpg.${task.height}${if (task.hdr) "hdr" else ""}.tmp"

    private fun deleteTaskFiles(task: DownloadTask) {
        deleteWork(task)
        deletePublished(task)
        runCatching { task.file.delete() }
        // Thumbnail is named by video id and may be shared by another
        // height of the same video; only delete when unreferenced.
        task.thumbFile?.let { thumb ->
            if (tasks.none { it.thumbFile == thumb }) runCatching { File(thumb).delete() }
        }
    }

    /**
     * Delete a removed task's files only after its job has actually
     * stopped writing (join), and only if no newer task has claimed the
     * same key meanwhile — that task owns the same file/work names now,
     * so deleting would destroy its download. In that case the old
     * partials are simply reused/overwritten by the new task.
     */
    private fun deleteTaskFilesWhenIdle(task: DownloadTask) {
        val job = jobs[task.key]
        if (job == null) {
            if (tasks.none { it.key == task.key }) deleteTaskFiles(task)
        } else {
            scope.launch {
                job.join()
                if (tasks.none { it.key == task.key }) deleteTaskFiles(task)
            }
        }
    }

    fun remove(task: DownloadTask) {
        wifiPausedKeys.remove(task.key)
        tasks.remove(task)
        jobs[task.key]?.cancel()
        deleteTaskFilesWhenIdle(task)
        persist()
        pump()
    }


    fun clearAll() {
        if (!initialized) return
        val snapshot = tasks.toList()
        snapshot.forEach { deletePublished(it) }
        val knownFiles = knownFileNames(snapshot)
        val knownThumbs = knownThumbNames(snapshot)
        // Cancel every registered job, including jobs of tasks removed
        // earlier that are still unwinding; keep them registered until
        // their finally, and defer file deletion until they have joined
        // so no writer is still touching a file being deleted.
        val running = jobs.values.toList()
        running.forEach { it.cancel() }
        tasks.clear()
        lastPersist.clear()
        lastReport.clear()
        // No task may stay marked wifi-/timeout-paused: those keys would
        // otherwise linger and could auto-resume a future task that
        // happens to reuse the same key.
        wifiPausedKeys.clear()
        timedOut = false
        prefs.edit().putString(PERSIST_KEY, "[]").remove(TIMEOUT_KEY).apply()

        fun sweep() {
            // Known task/work/thumb names only (minus anything a task
            // added since the clear now owns) — never a pattern sweep
            // over a possibly shared folder.
            val currentFiles = knownFileNames(tasks.toList())
            val currentThumbs = knownThumbNames(tasks.toList())
            runCatching {
                dir.listFiles()?.forEach {
                    if (it.isFile && isOwnedDownloadFile(it.name, knownFiles - currentFiles)) it.delete()
                }
                File(dir, "thumbs").listFiles()?.forEach {
                    if (it.isFile && isOwnedThumbFile(it.name, knownThumbs - currentThumbs)) it.delete()
                }
            }
        }
        if (running.isEmpty()) sweep() else scope.launch {
            running.forEach { it.join() }
            sweep()
        }
        DownloadService.sync(appContext)
    }

    /**
     * Permanently deletes all downloaded video/music files and clears all
     * tasks. Only files this app owns are deleted (known task files,
     * known-key work files, known thumbnails): the download folder may
     * be a shared user folder (Download, DCIM) full of unrelated files.
     * Deletion of files a cancelling job may still write is deferred
     * until that job joins (see [clearAll]).
     */
    fun deleteAllDownloadsAndWork() {
        clearAll()
    }

    private fun pump() {
        synchronized(pumpLock) {
            val blocked = DownloadSettings.wifiOnly && NetworkSpeed.isOnMobileData()
            while (!blocked && jobs.size < MAX_ACTIVE) {
                // Never start a second writer for a key whose previous
                // job is still registered (cancelling/unwinding); its
                // finally unregisters and re-pumps.
                val next = tasks.firstOrNull {
                    it.status == DownloadStatus.Queued && !jobs.containsKey(it.key)
                } ?: break
                next.status = DownloadStatus.Downloading
                val job = scope.launch(start = CoroutineStart.LAZY) { execute(next) }
                jobs[next.key] = job
                job.start()
            }
        }
        // Keep the process alive in the background while anything is
        // transferring; stop the service when the queue drains.
        DownloadService.sync(appContext)
    }

    private suspend fun execute(task: DownloadTask) {
        var attempt = 0
        val self = currentCoroutineContext()[Job]
        try {
            while (true) {
                try {
                    runDownload(task)
                    fetchThumbnail(task)
                    return
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    if (attempt < 3) {
                        attempt++
                        StreamCache.invalidate(task.videoId)
                        // Deliberately keep the .part files — the retry
                        // resumes from them (fresh stream URLs, same bytes),
                        // it does not restart from zero.
                        kotlinx.coroutines.delay(1000L * attempt)
                        continue
                    }
                    throw t
                }
            }
        } catch (e: CancellationException) {
            // A stale job must not pause a task that a newer job now owns.
            val owner = jobs[task.key]
            if (owner != null && owner != self) return
            if (task.status == DownloadStatus.Downloading || task.status == DownloadStatus.Processing) {
                task.status = DownloadStatus.Paused
            }
        } catch (t: Throwable) {
            Log.w(TAG, "download ${task.key} failed", t)
            task.error = t.message ?: "Download failed"
            task.status = DownloadStatus.Failed
            // Partial files stay on disk so Resume continues where it stopped.
        } finally {
            if (self != null) jobs.remove(task.key, self)
            persist()
            pump()
        }
    }


    private fun mimeFor(task: DownloadTask): String = when {
        task.height == 0 -> "audio/mp4"
        task.container == "webm" -> "video/webm"
        else -> "video/mp4"
    }

    /** Integrity gate: completed file must expose readable tracks. */
    internal fun verifyDownloadTracks(file: File, expectVideo: Boolean): Boolean {
        if (!file.exists() || file.length() <= 0L) return false
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(file.absolutePath)
            var audio = false
            var video = false
            for (i in 0 until ex.trackCount) {
                val mime = ex.getTrackFormat(i).getString(AndroidMediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) audio = true
                if (mime.startsWith("video/")) video = true
            }
            audio && (!expectVideo || video)
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { ex.release() }
        }
    }

    /**
     * Publish a completed private file to the user's target:
     * SAF tree if picked, else MediaStore (API 29+), else the public
     * Downloads folder when writable (API < 29). On success the
     * private copy is removed and [DownloadTask.publishedUri] set.
     * Failure keeps the private copy: the download still plays.
     */
    private fun publishCompleted(task: DownloadTask) {
        val ctx = appContext ?: return
        val src = task.file
        if (!src.exists() || src.length() <= 0L) return
        if (!verifyDownloadTracks(src, expectVideo = task.height > 0)) {
            throw IOException("Downloaded file is unreadable")
        }
        val published = runCatching { publishCopy(ctx, task, src) }.getOrNull()
        if (published != null) {
            task.publishedUri = published
            runCatching { src.delete() }
        } else {
            Log.w(TAG, "publish failed for ${task.key}; keeping private copy")
        }
    }

    private fun publishCopy(ctx: Context, task: DownloadTask, src: File): String? {
        val resolver = ctx.contentResolver
        val tree = prefs.getString(KEY_CUSTOM_TREE, null)
        if (!tree.isNullOrBlank()) {
            val treeUri = Uri.parse(tree)
            val parentDoc = DocumentsContract.buildDocumentUriUsingTree(
                treeUri, DocumentsContract.getTreeDocumentId(treeUri),
            )
            val docUri = DocumentsContract.createDocument(
                resolver, parentDoc, mimeFor(task), task.fileName,
            ) ?: return null
            val ok = runCatching {
                resolver.openOutputStream(docUri)?.use { out ->
                    src.inputStream().buffered().use { it.copyTo(out) }
                } ?: error("no stream")
                true
            }.getOrDefault(false)
            if (!ok) {
                runCatching { DocumentsContract.deleteDocument(resolver, docUri) }
                return null
            }
            return docUri.toString()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val toMusic = prefs.getBoolean(KEY_PUBLISH_MUSIC, false)
            val collection = if (toMusic) {
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, task.fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeFor(task))
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    if (toMusic) Environment.DIRECTORY_MUSIC + "/Tubo"
                    else Environment.DIRECTORY_DOWNLOADS + "/Tubo Downloads",
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values) ?: return null
            val ok = runCatching {
                resolver.openOutputStream(uri)?.use { out ->
                    src.inputStream().buffered().use { it.copyTo(out) }
                } ?: error("no stream")
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                true
            }.getOrDefault(false)
            if (!ok) {
                runCatching { resolver.delete(uri, null, null) }
                return null
            }
            return uri.toString()
        }
        // API < 29: public folder copy when writable; private otherwise.
        val pub = if (prefs.getBoolean(KEY_PUBLISH_MUSIC, false)) {
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "Tubo")
        } else {
            defaultDownloadDir()
        }
        runCatching { pub.mkdirs() }
        if (!pub.isDirectory || !pub.canWrite()) return null
        val dest = File(pub, task.fileName)
        src.copyTo(dest, overwrite = true)
        return Uri.fromFile(dest).toString()
    }

    private fun deletePublished(task: DownloadTask) {
        val uri = task.publishedUri ?: return
        val ctx = appContext ?: return
        runCatching {
            val parsed = Uri.parse(uri)
            if (parsed.scheme == "content") {
                ctx.contentResolver.delete(parsed, null, null)
            } else if (parsed.scheme == "file") {
                parsed.path?.let { File(it).delete() }
            }
        }
        task.publishedUri = null
    }

    private suspend fun runDownload(task: DownloadTask) {
        task.status = DownloadStatus.Downloading
        StreamCache.invalidate(task.videoId)
        val info = StreamCache.getOrLoad(task.videoId)
        HdrFormats.install(task.videoId, info)

        if (task.height == 0) {
            val audio = bestAudio(info, webm = false) ?: throw IOException("Audio stream not available")
            val work = workFile(task, "audio")
            val remote = probe(audio.content)
            task.total = remote.total
            val aDone = AtomicLong(0)
            val received = transfer(audio.content, work, remote) { n -> report(task, aDone.addAndGet(n)) }
            if (received != remote.total || work.length() != remote.total) {
                throw IOException("Audio download incomplete (${work.length()} of ${remote.total} bytes)")
            }
            val target = task.file
            target.delete()
            if (!work.renameTo(target)) {
                work.copyTo(target, overwrite = true)
                work.delete()
            }
            File(work.path + ".chunks").delete()
            task.total = target.length()
            task.downloaded = task.total
            publishCompleted(task)
            task.status = DownloadStatus.Complete
            persist()
            return
        }

        // Match HDR as well as height: optionsFor offers one option per
        // height, so a resumed HDR task could otherwise silently fetch
        // the SDR stream (or vice versa) into a file named for the other.
        val option = optionsFor(info).firstOrNull { it.height == task.height && it.hdr == task.hdr }
            ?: throw IOException(
                if (task.hdr) "That HDR quality is no longer available"
                else "That quality is no longer available",
            )
        if (option.container != task.container) {
            // The stream's container changed since enqueue (mp4 <-> webm):
            // rename the target to match, or fail clearly — never write
            // one container's bytes into a file named for the other.
            val newName = task.fileName.replace(Regex("""\.(mp4|webm)$"""), ".${option.container}")
            if (newName == task.fileName ||
                tasks.any { it !== task && it.fileName == newName } ||
                runCatching { fileFor(newName).exists() }.getOrDefault(true)
            ) {
                throw IOException(
                    "That quality is now ${option.containerLabel}; remove this download and add it again",
                )
            }
            // The old-named target is this task's own partial/previous
            // file; remove it so it is not orphaned by the rename.
            runCatching { task.file.delete() }
            task.fileName = newName
            task.container = option.container
            persist()
        }
        val muxed = option.muxed

        if (muxed != null) {
            task.total = option.estimatedBytes
            val work = workFile(task, "video")
            val remote = probe(muxed.content)
            task.total = remote.total
            val mDone = AtomicLong(0)
            val received = transfer(muxed.content, work, remote) { n -> report(task, mDone.addAndGet(n)) }
            if (received != remote.total || work.length() != remote.total) {
                throw IOException("Download incomplete (${work.length()} of ${remote.total} bytes)")
            }
            val target = task.file
            target.delete()
            if (!work.renameTo(target)) {
                work.copyTo(target, overwrite = true)
                work.delete()
            }
            File(work.path + ".chunks").delete()
            task.total = target.length()
            task.downloaded = task.total
        } else {
            val video = option.video ?: throw IOException("No video stream")
            val audio = option.audio ?: throw IOException("No audio stream")
            task.total = option.estimatedBytes
            val vWork = workFile(task, "video")
            val aWork = workFile(task, "audio")
            // Existing .part files are resumed by the transfer, not wiped.

            val vRemote = probe(video.content)
            val aRemote = probe(audio.content)
            task.total = vRemote.total + aRemote.total
            val vDone = AtomicLong(0)
            val aDone = AtomicLong(0)
            coroutineScope {
                launch {
                    val n = transfer(video.content, vWork, vRemote) { n ->
                        report(task, vDone.addAndGet(n) + aDone.get())
                    }
                    if (n != vRemote.total || vWork.length() != vRemote.total) {
                        throw IOException("Video download incomplete (${vWork.length()} of ${vRemote.total} bytes)")
                    }
                }
                launch {
                    val n = transfer(audio.content, aWork, aRemote) { n ->
                        report(task, aDone.addAndGet(n) + vDone.get())
                    }
                    if (n != aRemote.total || aWork.length() != aRemote.total) {
                        throw IOException("Audio download incomplete (${aWork.length()} of ${aRemote.total} bytes)")
                    }
                }
            }
            task.downloaded = task.total
            task.status = DownloadStatus.Processing
            persist()

            val target = task.file
            target.delete()
            muxFast(vWork, aWork, target, option.container, currentCoroutineContext()[Job])
            // Verify the mux actually produced a file BEFORE deleting the
            // parts: on failure the retry re-muxes from the parts still on
            // disk instead of re-downloading both streams from zero.
            if (!target.exists() || target.length() <= 0L) {
                target.delete()
                throw IOException("Could not finish the download")
            }
            vWork.delete()
            aWork.delete()
            File(vWork.path + ".chunks").delete()
            File(aWork.path + ".chunks").delete()
            task.total = target.length()
            task.downloaded = task.total
        }

        // Pause/remove during processing cancels the job; never flip a
        // paused/removed task to Complete after the mux returns.
        currentCoroutineContext().ensureActive()
        publishCompleted(task)
        task.error = null
        task.status = DownloadStatus.Complete
        persist()
        Log.i(TAG, "download ${task.key} complete: ${task.total} bytes")
    }

    private fun report(task: DownloadTask, done: Long) {
        val now = SystemClock.elapsedRealtime()
        val last = lastReport[task.key] ?: 0L
        if (now - last >= 120L) {
            lastReport[task.key] = now
            task.downloaded = done.coerceAtMost(if (task.total > 0) task.total else done)
            val lastSaved = lastPersist[task.key] ?: 0L
            if (now - lastSaved >= 2_000L) {
                lastPersist[task.key] = now
                persist()
                // Refresh the foreground notification's percent too; sync()
                // is otherwise only called on queue changes, so the
                // notification froze at its starting percentage.
                DownloadService.sync(appContext)
            }
        }
    }



    private data class Remote(val total: Long, val ranges: Boolean)


    private fun probe(url: String): Remote {
        if (!url.startsWith("https://")) throw IOException("Only HTTPS downloads are allowed")
        fun makeProbeRequest(u: String, addRangeQuery: Boolean): Request {
            val finalUrl = if (addRangeQuery) withRange(u, 0L, 0L) else u
            return Request.Builder()
                .url(finalUrl)
                .header("Range", "bytes=0-0")
                .header("User-Agent", Net.MEDIA_USER_AGENT)
                .header("Referer", "https://www.youtube.com/")
                .build()
        }

        // Two request shapes (plain, then googlevideo's range query param).
        // A 206 is only trusted with a strict Content-Range starting at
        // 0: without one, the old fallback read the 1-byte
        // body's Content-Length as the whole video size. A 200 means the
        // server ignored the range; its Content-Length is the total and
        // the transfer goes sequential.
        var lastCode = -1
        for (addRangeQuery in listOf(false, true)) {
            val response = runCatching {
                downloadClient.newCall(makeProbeRequest(url, addRangeQuery)).execute()
            }.getOrNull() ?: continue
            response.use {
                lastCode = it.code
                if (it.code == 206) {
                    // Start and total must be stated exactly; the window
                    // end may be larger than the 1 byte asked for (the
                    // body is discarded either way).
                    val range = parseContentRange(it.header("Content-Range"))
                    if (range != null && range.start == 0L) {
                        return Remote(range.total, ranges = true)
                    }
                } else if (it.code == 200) {
                    val total = it.body?.contentLength()?.takeIf { len -> len > 0L }
                    if (total != null) return Remote(total, ranges = false)
                }
            }
        }
        if (lastCode > 0 && lastCode != 200 && lastCode != 206) throw HttpStatusException(lastCode)
        throw IOException("Could not determine the video size")
    }

    /**
     * Moves bytes for one stream into [file]. When the server honours range
     * requests (googlevideo does), the file is fetched as parallel chunks —
     * a single connection is throttled to a trickle, several together are
     * not — with each chunk resumable via a sidecar bitmap. Otherwise it
     * falls back to a single resumable stream. [onProgress] receives byte
     * deltas, starting with the already-on-disk baseline.
     */
    private suspend fun transfer(
        url: String,
        file: File,
        remote: Remote,
        onProgress: (Long) -> Unit,
    ): Long {
        val total = remote.total
        if (total > 0) {
            val have = if (file.exists()) file.length() else 0L
            val need = (total - have).coerceAtLeast(0L)
            val usable = runCatching { dir.usableSpace }.getOrDefault(Long.MAX_VALUE)
            // Generous margin: usableSpace via FUSE can be approximate.
            if (usable in 1 until need + 16L * 1024 * 1024) {
                throw IOException("Not enough storage space for this download")
            }
        }
        if (total > 0 && remote.ranges) return transferChunked(url, file, total, onProgress)
        return transferSequential(url, file, remote, onProgress)
    }

    private suspend fun transferSequential(
        url: String,
        file: File,
        remote: Remote,
        onProgress: (Long) -> Unit,
    ): Long {
        var downloaded = if (file.exists()) file.length() else 0L
        if (remote.total > 0 && downloaded == remote.total) return downloaded
        if (remote.total > 0 && downloaded > remote.total) {
            // Overshoot (corrupt splice): start clean instead of failing
            // the length check on every resume forever.
            runCatching { file.delete() }
            downloaded = 0L
        }
        if (downloaded > 0) onProgress(downloaded)

        var attempts = 0
        val maxAttempts = 5
        val buffer = ByteArray(128 * 1024)

        while (remote.total <= 0 || downloaded < remote.total) {
            try {
                val reqBuilder = Request.Builder()
                    .url(url)
                    .header("User-Agent", Net.MEDIA_USER_AGENT)
                    .header("Referer", "https://www.youtube.com/")

                if (downloaded > 0) {
                    reqBuilder.header("Range", "bytes=$downloaded-")
                }

                downloadClient.newCall(reqBuilder.build()).execute().use { response ->
                    if (response.code != 200 && response.code != 206) {
                        throw HttpStatusException(response.code)
                    }
                    val body = response.body ?: throw IOException("Empty response body")
                    // A 206 must carry a strict Content-Range starting
                    // exactly where we asked (and agreeing on the total);
                    // a 206 from offset 0 — or with no range stated at
                    // all — written at our offset would corrupt the file
                    // and wedge every later resume.
                    if (response.code == 206) {
                        val range = parseContentRange(response.header("Content-Range"))
                            ?: throw IOException("Server sent no valid Content-Range")
                        if (range.start != downloaded) {
                            throw IOException("Server resumed from wrong offset (${range.start} != $downloaded)")
                        }
                        if (remote.total > 0 && range.total != remote.total) {
                            throw IOException("Server size changed (${range.total} != ${remote.total})")
                        }
                    }
                    val isPartial = response.code == 206
                    val source = body.source()

                    RandomAccessFile(file, "rw").use { raf ->
                        if (isPartial && downloaded > 0) {
                            raf.seek(downloaded)
                        } else {
                            raf.seek(0)
                            raf.setLength(0)
                            if (downloaded > 0) {
                                // The server ignored the Range and restarted
                                // the body — the baseline bytes are being
                                // fetched again, so don't double-count them.
                                onProgress(-downloaded)
                                downloaded = 0L
                            }
                        }

                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = source.read(buffer)
                            if (read <= 0) break
                            // Never write past the probed total: a buggy or
                            // hostile stream must not fill the disk.
                            val allowed = if (remote.total > 0) {
                                minOf(read.toLong(), (remote.total - downloaded).coerceAtLeast(0L)).toInt()
                            } else read
                            if (allowed > 0) {
                                raf.write(buffer, 0, allowed)
                                downloaded += allowed
                                onProgress(allowed.toLong())
                            }
                            attempts = 0
                            if (remote.total > 0 && downloaded >= remote.total) break
                        }
                    }
                }

                if (remote.total <= 0 || downloaded >= remote.total) {
                    break
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                attempts++
                Log.w(TAG, "Download interrupted at $downloaded/${remote.total}, attempt $attempts of $maxAttempts", t)
                if (attempts >= maxAttempts) {
                    throw IOException("Download failed at $downloaded of ${remote.total} bytes: ${t.message}", t)
                }
                kotlinx.coroutines.delay(1000L * attempts)
            }
        }

        if (remote.total > 0 && downloaded < remote.total) {
            throw IOException("Incomplete download: received $downloaded of ${remote.total} bytes")
        }
        return downloaded
    }

    private fun chunkLength(index: Int, chunkSize: Long, total: Long): Long {
        val start = index * chunkSize
        return min(chunkSize, total - start).coerceAtLeast(0L)
    }

    private suspend fun transferChunked(
        url: String,
        file: File,
        total: Long,
        onProgress: (Long) -> Unit,
    ): Long {
        val chunkSize = CHUNK_BYTES
        val chunkCount = ((total + chunkSize - 1) / chunkSize).toInt()
        val sidecar = File(file.path + ".chunks")
        val done = java.util.Collections.synchronizedSet(HashSet<Int>())
        // Bytes already on disk inside a half-finished chunk (Flow-style
        // mid-block resume): a stopped chunk continues from these bytes
        // instead of restarting the whole 2 MB block.
        val partials = java.util.Collections.synchronizedMap(HashMap<Int, Long>())

        // Resume only from a partial file of exactly the right size whose
        // sidecar matches this chunking; anything else starts clean.
        val resumable = file.exists() && file.length() == total && sidecar.exists()
        if (resumable) {
            runCatching {
                // A genuine sidecar is a few bytes per chunk; anything far
                // larger is foreign/corrupt and must not be read whole.
                if (sidecar.length() <= chunkCount * 24L + 64L) {
                    val state = parseChunkSidecar(sidecar.readText(), chunkSize, chunkCount) { idx ->
                        chunkLength(idx, chunkSize, total)
                    }
                    done.addAll(state.done)
                    partials.putAll(state.partials)
                }
            }
        }
        if (!resumable) {
            RandomAccessFile(file, "rw").use { it.setLength(total) }
            sidecar.delete()
            done.clear()
            partials.clear()
        }

        val alreadyDone = synchronized(done) { done.sumOf { chunkLength(it, chunkSize, total) } } +
            synchronized(partials) { partials.values.sum() }
        if (alreadyDone > 0) onProgress(alreadyDone)
        val counter = AtomicLong(alreadyDone)

        val sidecarWriter = ChunkProgressSidecar(sidecar, chunkSize)
        fun persistChunks() = sidecarWriter.persist(done, partials)

        val pending = (0 until chunkCount).filter { it !in done }
        coroutineScope {
            // Bounded worker lanes, not one coroutine per chunk: a large
            // download has hundreds of 2 MB chunks, and launching all of
            // them at once (even behind a semaphore) allocated a coroutine
            // per chunk before any ran. Exactly MAX_CHUNK_LANES workers
            // pull the next pending chunk from an atomic cursor — eight
            // lanes keep the per-connection-throttled server saturated
            // (the dispatcher's per-host cap is 12) while a finished lane
            // immediately takes the next chunk, so no lane waits behind a
            // throttled batch-mate the way fixed grouping did. A failing
            // lane cancels the scope, so the first failure still fails the
            // whole transfer and stops its siblings.
            val cursor = ChunkLaneCursor(pending.size)
            val laneCount = min(MAX_CHUNK_LANES, pending.size)
            (0 until laneCount).map {
                async {
                    while (true) {
                        val index = pending[cursor.nextPosition() ?: break]
                        val startBytes = synchronized(partials) { partials[index] } ?: 0L
                        downloadChunk(url, file, index, chunkSize, total, initialBytes = startBytes,
                            onPartial = { b ->
                                synchronized(partials) { partials[index] = b }
                                persistChunks()
                            },
                        ) { n ->
                            counter.addAndGet(n)
                            onProgress(n)
                        }
                        synchronized(done) { done.add(index) }
                        synchronized(partials) { partials.remove(index) }
                        persistChunks()
                    }
                }
            }.awaitAll()
        }

        val got = counter.get()
        if (got != total) throw IOException("Incomplete download: received $got of $total bytes")
        // The sidecar stays: it is the record that this file is complete, so
        // a retry of a sibling stream (e.g. audio after video) doesn't
        // download this one again. deleteWork() removes it with the part.
        return got
    }

    private suspend fun downloadChunk(
        url: String,
        file: File,
        index: Int,
        chunkSize: Long,
        total: Long,
        initialBytes: Long = 0L,
        onPartial: (Long) -> Unit = {},
        onBytes: (Long) -> Unit,
    ) {
        val start = index * chunkSize
        val length = chunkLength(index, chunkSize, total)
        var fetched = initialBytes.coerceIn(0L, length)
        var attempts = 0
        var lastPartialReport = fetched
        val buffer = ByteArray(128 * 1024)
        while (fetched < length) {
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", Net.MEDIA_USER_AGENT)
                    .header("Referer", "https://www.youtube.com/")
                    .header("Range", "bytes=${start + fetched}-${start + length - 1}")
                    .build()
                downloadClient.newCall(request).execute().use { response ->
                    if (response.code != 206) throw HttpStatusException(response.code)
                    // The body is written at start+fetched sight unseen, so
                    // the response must state it carries exactly the bytes
                    // asked for — same start, end and total. Anything else
                    // (missing/malformed range, shifted window, a different
                    // file size) would splice wrong bytes into the chunk.
                    val range = parseContentRange(response.header("Content-Range"))
                    if (range == null || range.start != start + fetched ||
                        range.end != start + length - 1 || range.total != total
                    ) {
                        throw IOException("Server sent wrong Content-Range: ${response.header("Content-Range")}")
                    }
                    val body = response.body ?: throw IOException("Empty response body")
                    val source = body.source()
                    RandomAccessFile(file, "rw").use { raf ->
                        raf.seek(start + fetched)
                        while (fetched < length) {
                            currentCoroutineContext().ensureActive()
                            val want = min(buffer.size.toLong(), length - fetched).toInt()
                            val read = source.read(buffer, 0, want)
                            if (read <= 0) break
                            raf.write(buffer, 0, read)
                            fetched += read
                            onBytes(read.toLong())
                            // Record mid-block progress every ~512 KB so a
                            // stopped download resumes inside the block.
                            if (fetched - lastPartialReport >= 512L * 1024) {
                                lastPartialReport = fetched
                                onPartial(fetched)
                            }
                        }
                    }
                }
                if (fetched < length) throw IOException("Chunk ended early")
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                attempts++
                if (attempts >= 5) throw IOException("Download failed at ${start + fetched} of $total bytes: ${t.message}", t)
                kotlinx.coroutines.delay(600L * attempts)
            }
        }
    }

    private const val CHUNK_BYTES = 2L * 1024 * 1024

    /** Parallel chunk lanes per transfer; see transferChunked. */
    private const val MAX_CHUNK_LANES = 8

    private fun withRange(url: String, start: Long, end: Long): String {
        val parsed = url.toHttpUrlOrNull() ?: return url
        return parsed.newBuilder()
            .removeAllQueryParameters("range")
            .addQueryParameter("range", "$start-$end")
            .build()
            .toString()
    }



    /** One compressed video sample held in the muxer's reorder window. */
    private class MuxSample(val data: ByteArray, val pts: Long, val flags: Int)

    /**
     * Combine on the fast path: stage both parts and the output in the app's
     * private cache (native filesystem) and only stream the finished file to
     * the download folder once. Sample-by-sample extractor/muxer access
     * directly against the shared Downloads folder goes through the slow
     * FUSE layer and could take an hour for a few hundred MB; sequential
     * copies and internal-storage muxing finish in seconds-to-minutes.
     * Falls back to a direct mux if staging fails (e.g. low internal space).
     */
    private fun muxFast(video: File, audio: File, out: File, container: String, job: Job?) {
        val cache = appContext?.cacheDir
        // Staging holds both inputs plus the output (~2x their size); if
        // internal space cannot hold that with headroom, go straight to
        // the direct mux instead of failing mid-copy and retrying.
        val stagedBytes = 2L * (video.length() + audio.length())
        if (cache == null || !muxStagingFits(cache.usableSpace, stagedBytes)) {
            mux(video, audio, out, container, job)
            return
        }
        val tmpV = File(cache, "mux_in_v_${video.name}")
        val tmpA = File(cache, "mux_in_a_${audio.name}")
        val tmpOut = File(cache, "mux_out_${out.name}")
        try {
            copyFast(video, tmpV, job)
            copyFast(audio, tmpA, job)
            // MP4 downloads merge with Media3's Mp4Muxer (the Flow app's
            // approach): one sequential pass, samples interleaved in true
            // timestamp order, moov at the front (faststart) so the file
            // plays instantly. The platform muxer below stays as fallback.
            if (container == "mp4") {
                remuxMp4Flow(tmpV, tmpA, tmpOut, job)
            } else {
                mux(tmpV, tmpA, tmpOut, container, job)
            }
            // An empty staged output is a failed mux, not a finished
            // download: fall through to the direct mux below.
            if (!tmpOut.exists() || tmpOut.length() <= 0L) throw IOException("Mux produced no output")
            copyFast(tmpOut, out, job)
        } catch (t: Throwable) {
            if (t is CancellationException) {
                // A cancelled copy/mux must not leave a partial target
                // behind (the caller deleted any previous file before
                // muxing, so out is ours to remove).
                out.delete()
                throw t
            }
            out.delete()
            mux(video, audio, out, container, job)
        } finally {
            tmpV.delete()
            tmpA.delete()
            tmpOut.delete()
        }
    }

    private fun copyFast(from: File, to: File, job: Job?) {
        from.inputStream().buffered(1024 * 1024).use { input ->
            to.outputStream().buffered(1024 * 1024).use { output ->
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    if (job?.isActive == false) throw CancellationException("Download cancelled")
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                }
            }
        }
    }

    /**
     * Flow-style remux: Media3 Mp4Muxer over two MediaExtractor inputs.
     * Samples are written interleaved in presentation-timestamp order (the
     * smallest sampleTime across both inputs goes next — no timestamp
     * rewriting), and streamable output puts the moov index at the front of
     * the file so the result starts playing instantly anywhere. Accepts
     * H.264/HEVC/VP9/AV1 video and AAC audio only; anything else throws and
     * the caller falls back to the platform muxer.
     */
    @OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun remuxMp4Flow(video: File, audio: File, out: File, job: Job?) {
        val supportedVideo = setOf(
            androidx.media3.common.MimeTypes.VIDEO_H264,
            androidx.media3.common.MimeTypes.VIDEO_H265,
            androidx.media3.common.MimeTypes.VIDEO_VP9,
            androidx.media3.common.MimeTypes.VIDEO_AV1,
        )

        class Input(val extractor: MediaExtractor, val format: android.media.MediaFormat, val isVideo: Boolean) {
            var muxerTrack = -1
            var done = false
        }

        fun open(file: File, isVideo: Boolean): Input {
            if (!file.isFile || file.length() == 0L) throw IOException("Missing download part: ${file.name}")
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(file.path)
                val prefix = if (isVideo) "video/" else "audio/"
                val index = (0 until extractor.trackCount).firstOrNull {
                    extractor.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME)?.startsWith(prefix) == true
                } ?: throw IOException("No $prefix track in ${file.name}")
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(android.media.MediaFormat.KEY_MIME).orEmpty()
                if (isVideo && mime !in supportedVideo) throw IOException("Video codec $mime cannot go into MP4")
                if (!isVideo && mime != androidx.media3.common.MimeTypes.AUDIO_AAC) {
                    throw IOException("Audio codec $mime is not AAC")
                }
                extractor.selectTrack(index)
                extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                return Input(extractor, format, isVideo)
            } catch (t: Throwable) {
                extractor.release()
                throw t
            }
        }

        val inputs = mutableListOf<Input>()
        var completed = false
        try {
            inputs += open(video, isVideo = true)
            inputs += open(audio, isVideo = false)
            out.parentFile?.mkdirs()
            java.io.FileOutputStream(out).use { stream ->
                val muxer = androidx.media3.muxer.Mp4Muxer
                    .Builder(androidx.media3.muxer.SeekableMuxerOutput.of(stream))
                    .setAttemptStreamableOutputEnabled(true)
                    .build()
                var closed = false
                try {
                    inputs.forEach { input ->
                        input.muxerTrack = muxer.addTrack(
                            androidx.media3.common.util.MediaFormatUtil.createFormatFromMediaFormat(input.format),
                        )
                    }
                    var buffer = java.nio.ByteBuffer.allocateDirect(1 shl 20)
                    var samples = 0L
                    while (true) {
                        var next: Input? = null
                        var timeUs = Long.MAX_VALUE
                        for (input in inputs) {
                            if (input.done) continue
                            val sampleTimeUs = input.extractor.sampleTime
                            if (sampleTimeUs == -1L) {
                                input.done = true
                            } else if (next == null || sampleTimeUs < timeUs) {
                                next = input
                                timeUs = sampleTimeUs
                            }
                        }
                        if (next == null) break
                        val extractor = next.extractor
                        // getSampleSize() is API 28+; older devices fall back
                        // to the format's declared max input size.
                        val sampleSize: Long = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            extractor.sampleSize
                        } else {
                            runCatching { next.format.getInteger(android.media.MediaFormat.KEY_MAX_INPUT_SIZE) }
                                .getOrDefault(8 * 1024 * 1024).toLong()
                        }
                        if (sampleSize > buffer.capacity()) {
                            val grown = (sampleSize + sampleSize / 4).toInt()
                            buffer = java.nio.ByteBuffer.allocateDirect(grown)
                        }
                        buffer.clear()
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            next.done = true
                            continue
                        }
                        buffer.position(0).limit(size)
                        val flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                            androidx.media3.common.C.BUFFER_FLAG_KEY_FRAME
                        } else {
                            0
                        }
                        muxer.writeSampleData(
                            next.muxerTrack,
                            buffer,
                            androidx.media3.muxer.BufferInfo(timeUs, size, flags),
                        )
                        samples++
                        if (samples % 256L == 0L && job?.isActive == false) {
                            throw CancellationException("Muxing cancelled")
                        }
                        extractor.advance()
                    }
                    if (samples == 0L) throw IOException("No samples to write")
                    muxer.close()
                    closed = true
                } finally {
                    if (!closed) runCatching { muxer.close() }
                }
            }
            completed = true
        } finally {
            inputs.forEach { runCatching { it.extractor.release() } }
            if (!completed) out.delete()
        }
    }

    private fun mux(video: File, audio: File, out: File, container: String, job: Job?) {
        if (container == "webm" && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw IOException("WebM downloads need Android 10 or newer")
        }
        val videoEx = MediaExtractor()
        val audioEx = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            videoEx.setDataSource(video.absolutePath)
            audioEx.setDataSource(audio.absolutePath)
            val vTrack = findTrack(videoEx, "video/") ?: throw IOException("No video track")
            val aTrack = findTrack(audioEx, "audio/") ?: throw IOException("No audio track")
            videoEx.selectTrack(vTrack)
            audioEx.selectTrack(aTrack)

            val outputFormat = if (container == "webm") {
                MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
            } else {
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            }
            muxer = MediaMuxer(out.absolutePath, outputFormat)
            val m = muxer
            val vOut = m.addTrack(videoEx.getTrackFormat(vTrack))
            val aOut = m.addTrack(audioEx.getTrackFormat(aTrack))
            m.start()

            // Growable: 4K HDR keyframes can exceed any fixed buffer;
            // readSampleData truncates/throws when the sample is larger.
            var vBuffer = ByteBuffer.allocateDirect(1024 * 1024)
            var aBuffer = ByteBuffer.allocateDirect(256 * 1024)
            fun ensureVideoCapacity(needed: Long) {
                val cap = muxBufferCapacity(vBuffer.capacity(), needed)
                if (cap > vBuffer.capacity()) vBuffer = ByteBuffer.allocateDirect(cap)
            }
            fun ensureAudioCapacity(needed: Long) {
                val cap = muxBufferCapacity(aBuffer.capacity(), needed)
                if (cap > aBuffer.capacity()) aBuffer = ByteBuffer.allocateDirect(cap)
            }
            val info = MediaCodec.BufferInfo()

            // Video samples arrive in DECODE order. With B-frames their
            // presentation timestamps are not monotonic, and the old code
            // forced them monotonic (+1µs steps) — that wrecked the frame
            // timing, so downloads played back juddering like ~10 fps even
            // though the bytes were the original quality. Instead, hold a
            // small reorder window and emit video samples in true timestamp
            // order; the muxed file then keeps the original timing exactly.
            val reorder = java.util.PriorityQueue<MuxSample>(compareBy { it.pts })
            var reorderBytes = 0L
            var videoEof = false
            fun fillVideo() {
                // Byte-bounded window (not frame count alone): 24 huge
                // 4K samples must not pin unbounded RAM.
                while (!videoEof && !reorderWindowFull(reorder.size, reorderBytes)) {
                    ensureVideoCapacity(videoEx.sampleSize)
                    val size = videoEx.readSampleData(vBuffer, 0)
                    if (size < 0) {
                        videoEof = true
                        break
                    }
                    val data = ByteArray(size)
                    val dup = vBuffer.duplicate()
                    dup.position(0)
                    dup.limit(size)
                    dup.get(data)
                    reorder.add(MuxSample(data, videoEx.sampleTime, videoEx.sampleFlags))
                    reorderBytes += size
                    videoEx.advance()
                }
            }
            fillVideo()
            ensureAudioCapacity(audioEx.sampleSize)
            var aSize = audioEx.readSampleData(aBuffer, 0)
            val base = when {
                reorder.isNotEmpty() && aSize >= 0 -> min(reorder.peek()!!.pts, audioEx.sampleTime)
                reorder.isNotEmpty() -> reorder.peek()!!.pts
                aSize >= 0 -> audioEx.sampleTime
                else -> 0L
            }

            var lastATime = -1L
            var vCur: MuxSample? = reorder.poll()?.also { reorderBytes -= it.data.size }
            while (vCur != null || aSize >= 0) {
                if (job?.isActive == false) throw CancellationException("Muxing cancelled")
                val vTime = vCur?.pts ?: Long.MAX_VALUE
                val aTime = if (aSize >= 0) audioEx.sampleTime else Long.MAX_VALUE
                if (vTime <= aTime) {
                    val s = vCur!!
                    ensureVideoCapacity(s.data.size.toLong())
                    vBuffer.clear()
                    vBuffer.put(s.data)
                    info.set(0, s.data.size, (s.pts - base).coerceAtLeast(0L), s.flags)
                    m.writeSampleData(vOut, vBuffer, info)
                    fillVideo()
                    vCur = reorder.poll()?.also { reorderBytes -= it.data.size }
                } else {
                    val pts = (aTime - base).coerceAtLeast(lastATime + 1)
                    lastATime = pts
                    info.set(0, aSize, pts, audioEx.sampleFlags)
                    m.writeSampleData(aOut, aBuffer, info)
                    audioEx.advance()
                    ensureAudioCapacity(audioEx.sampleSize)
                    aSize = audioEx.readSampleData(aBuffer, 0)
                }
            }

            m.stop()
        } catch (t: Throwable) {
            out.delete()
            if (t is CancellationException) throw t
            throw IOException("Could not combine video and audio", t)
        } finally {
            runCatching { muxer?.release() }
            runCatching { videoEx.release() }
            runCatching { audioEx.release() }
        }
    }

    private fun findTrack(extractor: MediaExtractor, prefix: String): Int? {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(AndroidMediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith(prefix)) return i
        }
        return null
    }



    internal fun fileNameFor(video: VideoItem, height: Int, container: String = "mp4", hdr: Boolean = false): String {
        val safe = video.title
            .replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(64)
            .ifBlank { safeId(video.id) }
        if (height == 0) return "$safe [Audio] ${safeId(video.id)}.m4a"
        val hdrTag = if (hdr) " HDR" else ""
        val extension = if (container == "webm") "webm" else "mp4"
        return "$safe [${height}p$hdrTag] ${safeId(video.id)}.$extension"
    }

    private fun workFile(task: DownloadTask, kind: String): File =
        // HDR parts get their own files; SDR keeps the legacy name so
        // partials from before this change still resume.
        fileFor("${safeId(task.videoId)}_${task.height}${if (task.hdr) "hdr" else ""}_$kind.part")

    private fun deleteWork(task: DownloadTask) {
        workFile(task, "video").delete()
        workFile(task, "audio").delete()
        File(workFile(task, "video").path + ".chunks").delete()
        File(workFile(task, "audio").path + ".chunks").delete()
        File(workFile(task, "video").path + ".chunks.tmp").delete()
        File(workFile(task, "audio").path + ".chunks.tmp").delete()
    }

    private val persistLock = Any()

    private fun persist() {
        if (!initialized) return
        // Serialized: persist is called from main and IO threads; without
        // this an older snapshot could overwrite a newer one (resurrecting
        // removed tasks) or iterate the task list mid-mutation.
        synchronized(persistLock) {
        runCatching {
            val array = JSONArray()
            tasks.forEach { task ->
                array.put(
                    JSONObject()
                        .put("id", task.videoId)
                        .put("title", task.title)
                        .put("channel", task.channel)
                        .put("thumb", task.thumbnail)
                        .put("thumbFile", task.thumbFile ?: JSONObject.NULL)
                        .put("duration", task.durationSec)
                        .put("height", task.height)
                        .put("file", task.fileName)
                        .put("container", task.container)
                        .put("hdr", task.hdr)
                        .put("downloaded", task.downloaded)
                        .put("total", task.total)
                        .put("status", task.status.name)
                        .put("publishedUri", task.publishedUri ?: JSONObject.NULL),
                )
            }
            prefs.edit().putString(PERSIST_KEY, array.toString()).apply()
        }
        }
    }

    private fun restore(): Boolean {
        var ok = true
        val raw = prefs.getString(PERSIST_KEY, null)
        if (raw != null) runCatching {
            val array = JSONArray(raw)
            val seenKeys = HashSet<String>()
            val seenFiles = HashSet<String>()
            for (i in 0 until array.length()) {
                val json = array.optJSONObject(i) ?: continue
                val height = json.optInt("height")
                val name = json.optString("file")
                val id = json.optString("id")

                // Restored names/ids become file paths: reject anything that
                // could escape the download directory.
                if (!restoredDownloadEntryValid(id, height, name)) continue
                val status = runCatching {
                    DownloadStatus.valueOf(json.optString("status"))
                }.getOrDefault(DownloadStatus.Paused)
                val container = json.optString("container")
                    .takeIf { it == "mp4" || it == "webm" }
                    ?: if (name.endsWith(".webm")) "webm" else "mp4"
                val hdr = json.optBoolean("hdr", name.contains(" HDR]"))
                // One task per key/file: duplicates would collide in the
                // jobs map and double-delete the same file.
                if (!seenKeys.add(downloadTaskKey(id, height, hdr))) continue
                if (!seenFiles.add(name)) continue
                // Clamp every numeric/text field: restored state may be
                // stale or tampered, and absurd values (negative totals,
                // downloaded > total, megabyte titles) must not reach the
                // UI, progress math or file paths.
                val total = json.optLong("total", -1L).let {
                    if (it < 0L) -1L else it.coerceAtMost(MAX_RESTORED_BYTES)
                }
                val downloaded = json.optLong("downloaded").coerceIn(
                    0L, if (total > 0L) total else MAX_RESTORED_BYTES,
                )
                val task = DownloadTask(
                    videoId = id,
                    title = json.optString("title").take(500),
                    channel = json.optString("channel").take(200),
                    thumbnail = json.optString("thumb")
                        .takeIf { it.startsWith("https://") && it.length <= 2048 },
                    durationSec = json.optLong("duration").coerceIn(0L, 7L * 24 * 3600),
                    height = height,
                    initialFileName = name,
                    initialContainer = container,
                    hdr = hdr,
                    downloaded = downloaded,
                    total = total,
                    status = if (status == DownloadStatus.Complete) status else DownloadStatus.Paused,
                )
                task.publishedUri = json.optString("publishedUri")
                    .takeIf { it.startsWith("content://") || it.startsWith("file://") }
                task.thumbFile = json.optString("thumbFile")
                    .takeIf {
                        it.isNotBlank() && it != "null" && File(it).exists() &&
                            File(it).canonicalPath.startsWith(dir.canonicalPath + File.separator)
                    }
                if (status == DownloadStatus.Complete && !task.file.exists() && task.publishedUri == null) continue
                tasks.add(task)
            }
        }.onFailure {
            ok = false
            Log.w(TAG, "could not restore downloads", it)
            // Preserve the unreadable store before the next persist()
            // overwrites it, mirroring the other local stores. Capped so
            // a pathological value cannot bloat prefs forever.
            runCatching {
                prefs.edit().putString("$PERSIST_KEY.corrupt", raw.take(512 * 1024)).apply()
            }
        }



        runCatching {
            val existing = tasks.mapTo(HashSet()) { it.fileName }
            val existingKeys = tasks.mapTo(HashSet()) { it.key }
            dir.listFiles()?.forEach { f ->
                if (!f.isFile || f.length() <= 0L) return@forEach
                // Only names exactly as fileNameFor writes them (incl.
                // [720p HDR] and [Audio], 11-char id): unrelated media in
                // a shared folder must not be adopted as downloads.
                val parsed = parseDownloadFileName(f.name) ?: return@forEach
                if (!existing.add(f.name)) return@forEach
                if (!existingKeys.add(downloadTaskKey(parsed.videoId, parsed.height, parsed.hdr))) {
                    return@forEach
                }
                tasks.add(
                    DownloadTask(
                        videoId = parsed.videoId,
                        title = parsed.title.ifBlank { "Downloaded video" },
                        channel = "",
                        thumbnail = feedThumbnailUrl(parsed.videoId),
                        durationSec = 0L,
                        height = parsed.height,
                        initialFileName = f.name,
                        initialContainer = parsed.container,
                        hdr = parsed.hdr,
                        downloaded = f.length(),
                        total = f.length(),
                        status = DownloadStatus.Complete,
                    ),
                )
            }
        }.onFailure { Log.w(TAG, "could not scan downloads", it) }
        backfillThumbnails()
        return ok
    }

    fun clearFinished() {
        val finished = tasks.filter { it.status == DownloadStatus.Complete }
        finished.forEach { task ->
            tasks.remove(task)
            // A Complete task's job may still be fetching its thumbnail;
            // delete only once it has joined (and no newer task claimed
            // the key), like remove().
            deleteTaskFilesWhenIdle(task)
        }
        persist()
    }

    /**
     * Save the video's thumbnail next to the download so the Downloads list
     * shows artwork with no internet. Best-effort: any failure just leaves
     * the remote URL as the artwork source.
     */
    private suspend fun fetchThumbnail(task: DownloadTask) {
        val url = task.thumbnail?.takeIf { it.startsWith("https://") } ?: return
        if (task.thumbFile?.let { File(it).exists() } == true) return
        // Best-effort, but cancellation is not a failure to swallow: the
        // old runCatching ate CancellationException, so a paused/removed
        // task's job kept running (and could persist) after cancellation.
        var tmpFile: File? = null
        try {
            withContext(Dispatchers.IO) {
                val thumbsDir = File(dir, "thumbs").apply { mkdirs() }
                val out = File(thumbsDir, "${safeId(task.videoId)}.jpg")
                if (!out.exists() || out.length() == 0L) {
                    val request = Request.Builder().url(url).header("User-Agent", Net.MEDIA_USER_AGENT).build()
                    downloadClient.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) return@withContext
                        val body = response.body ?: return@withContext
                        // Bounded read into a temp file, then rename: a bad
                        // URL must not fill the disk, and a partial file
                        // must not be treated as a valid thumbnail forever.
                        // Unique per task: two heights of one video share
                        // the thumbnail name and must not share staging.
                        val tmp = File(thumbsDir, thumbTmpName(task)).also { tmpFile = it }
                        val source = body.source()
                        var total = 0L
                        tmp.outputStream().buffered().use { sink ->
                            val buffer = ByteArray(32 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = source.read(buffer)
                                if (read <= 0) break
                                total += read
                                if (total > 2L * 1024 * 1024) break
                                sink.write(buffer, 0, read)
                            }
                        }
                        if (total in 1..2L * 1024 * 1024) {
                            if (!tmp.renameTo(out)) { tmp.copyTo(out, overwrite = true); tmp.delete() }
                        } else {
                            tmp.delete()
                        }
                    }
                }
                if (out.exists() && out.length() > 0L) {
                    task.thumbFile = out.absolutePath
                    persist()
                }
            }
        } catch (e: CancellationException) {
            tmpFile?.delete()
            throw e
        } catch (_: Throwable) {
            tmpFile?.delete()
            // Best-effort artwork; the remote URL remains the fallback.
        }
    }

    /** Backfill local thumbnails for downloads finished before they existed. */
    private fun backfillThumbnails() {
        // Sequential, not one coroutine per task (each ending in a full
        // persist): bounded network/disk work on first launch.
        val missing = tasks.filter { it.status == DownloadStatus.Complete && it.thumbFile == null }
        if (missing.isEmpty()) return
        scope.launch { missing.forEach { fetchThumbnail(it) } }
    }

    private class HttpStatusException(val code: Int) : IOException("HTTP $code")
}
