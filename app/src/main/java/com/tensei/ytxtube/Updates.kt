package com.tensei.ytxtube

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.kyant.backdrop.Backdrop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File

@Immutable
data class UpdateInfo(
    val version: String,
    val tag: String,
    val notes: String,
    val apkUrl: String,
    val sizeBytes: Long,
    val sha256: String = "",
)


/**
 * Extracts the Tubo.apk SHA-256 from either GitHub's expanded_assets HTML
 * (digest shown as `sha256:<hex>` beside the asset) or the release-notes
 * line (`SHA-256 (Tubo.apk): `<hex>``). Returns "" when no valid 64-hex
 * digest is present, so callers stay fail-closed.
 */
internal fun extractUpdateSha256(text: String): String {
    val notes = Regex("SHA-256\\s*\\(Tubo\\.apk\\):\\s*`?([0-9a-fA-F]{64})")
        .find(text)?.groupValues?.get(1)
    if (notes != null) return notes.lowercase()
    // expanded_assets lists each asset followed by its digest; anchor on
    // the APK name so another asset's digest is never picked up.
    val apkAt = text.indexOf("Tubo.apk")
    if (apkAt < 0) return ""
    val window = text.substring(apkAt, minOf(text.length, apkAt + 4000))
    return Regex("sha256:([0-9a-fA-F]{64})").find(window)
        ?.groupValues?.get(1)?.lowercase().orEmpty()
}

/**
 * Early-reject decision for a declared Content-Length, before any byte is
 * written. Chunked responses (declared <= 0) pass here and are bounded by
 * the in-loop caps instead; a declared length that disagrees with the
 * published asset size means the wrong asset is being served.
 */
internal fun updateDeclaredLengthError(declared: Long, expectedSize: Long, maxBytes: Long): String? = when {
    declared > maxBytes -> "Update file is too large"
    declared > 0 && expectedSize > 0L && declared != expectedSize -> "Download size mismatch"
    else -> null
}

/** Streaming-digest verification: exact hex match, case-insensitive. */
internal fun updateChecksumMatches(actualSha256: String, expectedSha256: String): Boolean =
    actualSha256.isNotEmpty() && actualSha256.equals(expectedSha256, ignoreCase = true)

/** SHA-256 of a file, streamed; used to re-verify the APK at install. */
internal fun sha256Hex(file: File): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/**
 * The `rel="next"` URL from a GitHub API Link header, or null when there
 * is no next page. Only the project's own releases endpoint is ever
 * followed, so a hostile/mangled header cannot redirect the update
 * check (and its version decision) elsewhere.
 */
internal fun nextReleasesPageUrl(linkHeader: String?): String? {
    if (linkHeader.isNullOrBlank()) return null
    for (part in linkHeader.split(',')) {
        val match = Regex("""<([^>]+)>\s*;\s*rel="next"""").find(part.trim()) ?: continue
        val url = match.groupValues[1].trim()
        return url.takeIf {
            it.startsWith("https://api.github.com/repos/karimslimany/YTXTube/releases?")
        }
    }
    return null
}

/**
 * Process-wide update-download client, built once and reused. The shared
 * [Net.client] caps a whole call at 45 s and caches to disk: a multi-MB APK
 * on a slow link would die mid-download (the same trap Downloads avoids),
 * and APK bytes must not evict the HTTP metadata cache. Deriving via
 * newBuilder shares Net's dispatcher/connection pool/interceptors, so the
 * only differences are the removed call timeout and cache. OkHttpClient is
 * thread-safe; lazy initialization is synchronized by default.
 */
private val updateDownloadClient: okhttp3.OkHttpClient by lazy {
    Net.client.newBuilder()
        .callTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS)
        .cache(null)
        .build()
}

/**
 * Checks the GitHub releases feed, downloads the newest APK and hands it to the system installer.
 * No server, no account: the release page is the source of truth.
 */
@Stable
class UpdateState(private val scope: CoroutineScope) {

    var info by mutableStateOf<UpdateInfo?>(null)
        private set
    var visible by mutableStateOf(false)
        private set
    var checking by mutableStateOf(false)
        private set
    var downloading by mutableStateOf(false)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var downloaded by mutableStateOf<File?>(null)
        private set
    var message by mutableStateOf<String?>(null)
    var messageIsError by mutableStateOf(false)

    private var downloadJob: Job? = null
    private var installJob: Job? = null
    private var downloadedVersion: String? = null

    /** Serializes publishing a verified temp APK over Tubo.apk. */
    private val publishLock = Any()

    /**
     * Ownership token for the in-flight download. Cancelling bumps it,
     * so the cancelled job — which may still be unwinding on the IO
     * thread while a new download has already started — can no longer
     * mutate state, report progress, or delete the shared target file
     * out from under its successor. Only the owning generation acts.
     */
    @Volatile
    private var downloadGeneration = 0

    fun check(manual: Boolean = false) {
        if (checking) return
        checking = true
        scope.launch {
            val latest = withContext(Dispatchers.IO) { runCatching { fetchLatest() }.getOrNull() }
            checking = false
            if (latest == null) {
                if (manual) {
                    messageIsError = true
                    message = "Couldn't check for updates. Check your connection and try again."
                }
                return@launch
            }
            if (isNewer(latest.version, BuildConfig.VERSION_NAME)) {
                // A previously downloaded APK for an older version must not
                // install under this newer version's dialog.
                if (downloadedVersion != latest.version) {
                    downloaded = null
                    downloadedVersion = null
                }
                info = latest
                error = null
                visible = true
            } else if (manual) {
                messageIsError = false
                message = "You're on the latest version (${BuildConfig.VERSION_NAME})."
            }
        }
    }

    fun download(context: Context) {
        val update = info ?: return
        if (downloading) return
        downloading = true
        error = null
        progress = 0f
        val generation = ++downloadGeneration
        downloadJob = scope.launch {
            val file = withContext(Dispatchers.IO) {
                try {
                    downloadApk(
                        context,
                        update,
                        generation = generation,
                        ownsTarget = { generation == downloadGeneration },
                    ) { p -> if (generation == downloadGeneration) progress = p }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // downloadApk cleans up its own per-generation temp
                    // file; the shared Tubo.apk is never deleted here, so
                    // a failing/cancelled job cannot remove a successor's
                    // (or a previously verified) file.
                    null
                }
            }
            // A superseded job must not touch the successor's state.
            if (generation != downloadGeneration) return@launch
            downloading = false
            downloadJob = null
            if (file != null) {
                downloaded = file
                downloadedVersion = update.version
                install(context)
            } else {
                error = "Download failed. Check your connection and try again."
            }
        }
    }

    fun cancelDownload() {
        // Invalidate the job's ownership first: even if it is still
        // unwinding (or a new download starts immediately), it can no
        // longer mutate state or publish over Tubo.apk. It writes a
        // per-generation temp file, so a restart never shares a file
        // with the unwinding job.
        downloadGeneration++
        downloadJob?.cancel()
        downloadJob = null
        downloading = false
        progress = 0f
    }

    fun install(context: Context) {
        val file = downloaded ?: return
        val update = info
        if (!file.exists() || file.length() <= 0L || update == null ||
            downloadedVersion != update.version
        ) {
            downloaded = null
            downloadedVersion = null
            error = "Download the update again."
            return
        }
        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
            error = "Allow installs from Tubo, then tap Install again."
            runCatching {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}"),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            return
        }
        if (installJob?.isActive == true) return
        error = null
        // Re-verify size + SHA-256 at install time, on IO: the file was
        // verified when downloaded, but it sits in cache until the user
        // taps Install, and only the bytes on disk now are what the
        // installer will run.
        installJob = scope.launch {
            val verified = withContext(Dispatchers.IO) {
                runCatching {
                    (update.sizeBytes <= 0L || file.length() == update.sizeBytes) &&
                        update.sha256.matches(Regex("[0-9a-fA-F]{64}")) &&
                        updateChecksumMatches(sha256Hex(file), update.sha256)
                }.getOrDefault(false)
            }
            // State may have moved on while hashing (new check/download).
            if (downloaded !== file || info?.version != update.version) return@launch
            if (!verified) {
                downloaded = null
                downloadedVersion = null
                withContext(Dispatchers.IO) { runCatching { file.delete() } }
                error = "Download the update again."
                return@launch
            }
            runCatching {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }.onFailure {
                error = "Couldn't open the installer. Try again."
            }
        }
    }

    fun dismiss() {
        if (!downloading) visible = false
    }

    private fun fetchLatest(): UpdateInfo? {
        // The releases list is ordered by creation date, and every release
        // here shares an old created_at (the workflow reuses release
        // objects), so the newest version can sit far down the list: the
        // first page alone showed 2.3.6.7 while 2.3.6.14 was published,
        // making the check falsely report "up to date". Fetch the full
        // list and pick the highest version below. Cache-busting avoids
        // GitHub's edge cache serving a pre-publish list.
        val bust = System.currentTimeMillis()
        // Follow Link rel="next" up to 5 pages (500 releases): with
        // per_page=100 alone, the highest version eventually falls off
        // page one and the check would falsely report "up to date".
        // Drafts and prereleases are never offered as updates.
        var best: UpdateInfo? = null
        var pageUrl: String? =
            "https://api.github.com/repos/karimslimany/YTXTube/releases?per_page=100&_=$bust"
        var pages = 0
        while (pageUrl != null && pages < 5) {
            pages++
            val request = Request.Builder()
                .url(pageUrl)
                .header("Accept", "application/vnd.github+json")
                .header("Cache-Control", "no-cache")
                .header("User-Agent", "Tubo/${BuildConfig.VERSION_NAME}")
                .build()
            var nextUrl: String? = null
            val pageOk = runCatching {
                Net.client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use false
                    nextUrl = nextReleasesPageUrl(response.header("Link"))
                    val releases = org.json.JSONArray(response.body?.string().orEmpty())
                    // Pick the highest version that actually has an
                    // installable APK, not blindly the first entry: list
                    // order/cache can lag, and a release whose asset
                    // upload is still pending must not hide an
                    // older-but-newer-than-installed update.
                    for (r in 0 until releases.length()) {
                        val json = releases.optJSONObject(r) ?: continue
                        if (json.optBoolean("draft") || json.optBoolean("prerelease")) continue
                        val tag = json.optString("tag_name").ifBlank { continue }
                        val version = tag.removePrefix("v").removePrefix("V").trim()
                        if (version.isBlank()) continue
                        val currentBest = best
                        if (currentBest != null && !isNewer(version, currentBest.version)) continue
                        val assets = json.optJSONArray("assets") ?: continue
                        var apkUrl: String? = null
                        var size = 0L
                        var digest = ""
                        for (i in 0 until assets.length()) {
                            val asset = assets.optJSONObject(i) ?: continue
                            val name = asset.optString("name")
                            if (!name.endsWith(".apk", ignoreCase = true)) continue
                            val candidate = asset.optString("browser_download_url")
                            // Only ever install APKs from the project's own GitHub releases.
                            if (!candidate.startsWith("https://github.com/karimslimany/YTXTube/releases/download/")) continue
                            val preferred = name.equals("Tubo.apk", ignoreCase = true) ||
                                name.equals("YTXTube.apk", ignoreCase = true) ||
                                name.equals("Premium.apk", ignoreCase = true)
                            if (apkUrl == null || preferred) {
                                apkUrl = candidate
                                size = asset.optLong("size")
                                // GitHub publishes the asset digest as "sha256:<hex>".
                                digest = asset.optString("digest")
                                    .removePrefix("sha256:").trim().lowercase()
                                    .takeIf { it.matches(Regex("[0-9a-f]{64}")) }.orEmpty()
                            }
                            if (name.equals("Tubo.apk", ignoreCase = true)) break
                        }
                        val url = apkUrl ?: continue
                        // The release body is the changelog (generated from
                        // the commits in that release by the workflow).
                        // Older releases carry a fixed generic body; treat
                        // that as no notes so the commit-subject fallback
                        // below fills real changes.
                        val bodyNotes = json.optString("body").trim()
                            .takeUnless { it.contains("Fixed Shorts — plays instantly") }
                            .orEmpty()
                        best = UpdateInfo(
                            version = version,
                            tag = tag,
                            notes = bodyNotes,
                            apkUrl = url,
                            sizeBytes = size,
                            sha256 = digest,
                        )
                    }
                    true
                }
            }.getOrDefault(false)
            // A failed later page keeps the best found so far; a failed
            // first page falls through to the Atom fallback below.
            if (!pageOk) break
            pageUrl = nextUrl
        }
        val fromApi = best?.let { found ->
            if (isNewer(found.version, BuildConfig.VERSION_NAME) && found.notes.isBlank()) {
                found.copy(notes = latestChanges())
            } else {
                found
            }
        }
        // Unauthenticated GitHub API is rate-limited per IP (60/hour), and
        // mobile carrier NAT can exhaust that: fall back to the public
        // releases Atom feed, which has no such limit.
        return fromApi ?: fetchLatestFromAtom()
    }

    private fun fetchLatestFromAtom(): UpdateInfo? {
        val request = Request.Builder()
            .url("https://github.com/karimslimany/YTXTube/releases.atom")
            .header("Cache-Control", "no-cache")
            .header("User-Agent", "Tubo/${BuildConfig.VERSION_NAME}")
            .build()
        return runCatching {
            Net.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val xml = response.body?.string().orEmpty()
                var best: UpdateInfo? = null
                // The negative lookahead keeps a prerelease tag such as
                // v2.3.7-beta from being read as the stable v2.3.7: the
                // Atom feed has no prerelease flag, so the tag shape is
                // the only signal.
                val tagPattern = Regex("/(v\\d+(?:\\.\\d+)+)(?![\\w.-])")
                // Each Atom entry carries the release body in <content>;
                // keep it as the changelog so this fallback path shows
                // What's New too, not just the version.
                for (entry in xml.split("<entry>").drop(1)) {
                    val tag = tagPattern.find(entry)?.groupValues?.get(1) ?: continue
                    val version = tag.removePrefix("v").trim()
                    val currentBest = best
                    if (currentBest != null && !isNewer(version, currentBest.version)) continue
                    val rawContent = Regex("(?s)<content[^>]*>(.*?)</content>")
                        .find(entry)?.groupValues?.get(1).orEmpty()
                    val notes = rawContent
                        .replace("&lt;", "<").replace("&gt;", ">")
                        .replace("&quot;", "\"").replace("&#39;", "'")
                        .replace("&amp;", "&")
                        .replace(Regex("(?i)<br\\s*/?>|</p>|</li>"), "\n")
                        .replace(Regex("<[^>]+>"), "")
                        .lineSequence().map { it.trim() }.filter { it.isNotBlank() }
                        .joinToString("\n")
                        .takeUnless { it.contains("Fixed Shorts — plays instantly") }
                        .orEmpty()
                    val atomDigest = extractUpdateSha256(notes)
                    best = UpdateInfo(
                        version = version,
                        tag = tag,
                        notes = notes,
                        apkUrl = "https://github.com/karimslimany/YTXTube/releases/download/$tag/Tubo.apk",
                        sizeBytes = 0L,
                        sha256 = atomDigest,
                    )
                }
                var found = best
                // Notes wording is fragile: if it carried no digest, read
                // GitHub's own asset digest from expanded_assets instead.
                // Still fail-closed in downloadApk if neither yields one.
                if (found != null && found.sha256.isBlank()) {
                    val digest = fetchExpandedAssetsSha256(found.tag)
                    if (digest.isNotBlank()) found = found.copy(sha256 = digest)
                }
                if (found != null && isNewer(found.version, BuildConfig.VERSION_NAME) && found.notes.isBlank()) {
                    found.copy(notes = latestChanges())
                } else {
                    found
                }
            }
        }.getOrNull()
    }


    private fun fetchExpandedAssetsSha256(tag: String): String {
        if (!tag.matches(Regex("v\\d+(?:\\.\\d+)+"))) return ""
        val request = Request.Builder()
            .url("https://github.com/karimslimany/YTXTube/releases/expanded_assets/$tag")
            .header("Cache-Control", "no-cache")
            .header("User-Agent", "Tubo/${BuildConfig.VERSION_NAME}")
            .build()
        return runCatching {
            Net.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) "" else extractUpdateSha256(response.body?.string().orEmpty())
            }
        }.getOrDefault("")
    }

    private fun latestChanges(): String {
        val bust = System.currentTimeMillis()
        val request = Request.Builder()
            .url("https://api.github.com/repos/karimslimany/YTXTube/commits?sha=main&per_page=8&_=$bust")
            .header("Accept", "application/vnd.github+json")
            .header("Cache-Control", "no-cache")
            .header("User-Agent", "Tubo/${BuildConfig.VERSION_NAME}")
            .build()
        val fromApi = runCatching {
            Net.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use ""
                val arr = org.json.JSONArray(response.body?.string().orEmpty())
                (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.optJSONObject("commit")?.optString("message")
                        ?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotBlank() }
                }.joinToString("\n") { "• $it" }
            }
        }.getOrDefault("")
        if (fromApi.isNotBlank()) return fromApi
        // The unauthenticated API is rate-limited per IP and carrier NAT
        // can exhaust it, which is how the dialog ended up with no
        // changelog at all: fall back to the branch commits Atom feed,
        // which has no such limit.
        val atomRequest = Request.Builder()
            .url("https://github.com/karimslimany/YTXTube/commits/main.atom")
            .header("Cache-Control", "no-cache")
            .header("User-Agent", "Tubo/${BuildConfig.VERSION_NAME}")
            .build()
        return runCatching {
            Net.client.newCall(atomRequest).execute().use { response ->
                if (!response.isSuccessful) return@use ""
                val xml = response.body?.string().orEmpty()
                Regex("(?s)<entry>.*?<title>(.*?)</title>")
                    .findAll(xml)
                    .map { it.groupValues[1].trim() }
                    .filter { it.isNotBlank() }
                    .take(8)
                    .joinToString("\n") { "• $it" }
            }
        }.getOrDefault("")
    }

    private suspend fun downloadApk(
        context: Context,
        update: UpdateInfo,
        generation: Int,
        ownsTarget: () -> Boolean,
        onProgress: (Float) -> Unit,
    ): File {
        if (!update.apkUrl.startsWith("https://github.com/karimslimany/YTXTube/releases/download/")) {
            error("Untrusted update URL")
        }
        // Fail closed: never install an APK that cannot be verified.
        if (!update.sha256.matches(Regex("[0-9a-fA-F]{64}"))) {
            error("Update has no published SHA-256 checksum")
        }
        val maxBytes = 150L * 1024 * 1024
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, "Tubo.apk")
        // Per-generation temp file: a cancelled job still unwinding and
        // its restarted successor never write the same file (their
        // interleaved writes used to corrupt Tubo.apk while each job's
        // network-side hash still verified). The temp is renamed over
        // Tubo.apk only after size+checksum verification, and only by
        // the generation that still owns the download.
        val temp = File(dir, "Tubo-$generation.apk.part")
        if (temp.exists()) temp.delete()
        fun requestFor(url: String) = Request.Builder()
            .url(url)
            .header("User-Agent", "Tubo/${BuildConfig.VERSION_NAME}")
            .build()
        val downloadClient = updateDownloadClient
        var actualSha256 = ""
        try {
            var response = downloadClient.newCall(requestFor(update.apkUrl)).execute()
            if (!response.isSuccessful) {
                // Asset renamed YTXTube.apk -> Tubo.apk: Atom fallback guesses
                // the old name, so retry the other name on failure.
                val alt = when {
                    update.apkUrl.endsWith("/YTXTube.apk") ->
                        update.apkUrl.removeSuffix("YTXTube.apk") + "Tubo.apk"
                    update.apkUrl.endsWith("/Tubo.apk") ->
                        update.apkUrl.removeSuffix("Tubo.apk") + "YTXTube.apk"
                    else -> null
                }
                if (alt != null) {
                    response.close()
                    response = downloadClient.newCall(requestFor(alt)).execute()
                }
            }
            response.use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                val body = response.body ?: error("Empty download")
                // Reject a wrong/oversize asset from its declared length
                // before writing a byte; chunked responses (length -1)
                // still get the in-loop caps below.
                val declared = body.contentLength()
                updateDeclaredLengthError(declared, update.sizeBytes, maxBytes)?.let { error(it) }
                val total = declared.takeIf { it > 0 } ?: update.sizeBytes
                // Hash while downloading instead of re-reading the whole
                // APK from disk afterwards just to verify it.
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                body.byteStream().use { input ->
                    temp.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var read: Int
                        var done = 0L
                        var lastTick = 0L
                        while (input.read(buffer).also { read = it } > 0) {
                            // Cancel must work even when total is unknown
                            // (no progress ticks to surface it).
                            kotlinx.coroutines.currentCoroutineContext()
                                .ensureActive()
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            done += read
                            if (done > maxBytes) error("Update file is too large")
                            if (total > 0) {
                                val p = (done.toFloat() / total).coerceIn(0f, 1f)
                                val now = System.currentTimeMillis()
                                if (now - lastTick > 80 || p >= 1f) {
                                    lastTick = now
                                    withContext(Dispatchers.Main) { onProgress(p) }
                                }
                            }
                        }
                    }
                }
                actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
            }
            if (temp.length() <= 0L) error("Empty download")
            if (update.sizeBytes > 0L && temp.length() != update.sizeBytes) {
                error("Download size mismatch")
            }
            // Verify SHA-256 against the published digest before the APK
            // ever reaches the installer (hashed during the download above).
            if (!updateChecksumMatches(actualSha256, update.sha256)) {
                error("Download checksum mismatch")
            }
            // Publish only if this generation still owns the download;
            // check + rename are atomic under publishLock so a successor
            // cannot publish first and then be overwritten by this job.
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            synchronized(publishLock) {
                if (!ownsTarget()) error("Download superseded")
                if (target.exists()) target.delete()
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
            }
        } catch (t: Throwable) {
            // Only this generation's temp file is removed; Tubo.apk (a
            // successor's or a previously verified file) is untouched.
            temp.delete()
            throw t
        }
        return target
    }
}

fun isNewerVersion(remote: String, current: String): Boolean {
    fun parts(value: String) = value.trim()
        .removePrefix("v")
        .removePrefix("V")
        .substringBefore('-')
        .split('.')
        .map { it.toIntOrNull() ?: 0 }
    val r = parts(remote)
    val c = parts(current)
    for (i in 0 until maxOf(r.size, c.size)) {
        val a = r.getOrElse(i) { 0 }
        val b = c.getOrElse(i) { 0 }
        if (a != b) return a > b
    }
    return false
}

private fun isNewer(remote: String, current: String) = isNewerVersion(remote, current)

private fun formatUpdateSize(bytes: Long): String = when {
    bytes <= 0L -> ""
    bytes >= 1024L * 1024L -> String.format("%.1f MB", bytes / (1024f * 1024f))
    bytes >= 1024L -> "${bytes / 1024L} KB"
    else -> "$bytes B"
}

@Composable
fun UpdateOverlay(state: UpdateState, backdrop: Backdrop) {
    val context = LocalContext.current
    val update = state.info
    val c = MaterialTheme.colorScheme

    AnimatedVisibility(
        visible = state.visible && update != null,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(150)),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.38f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { state.dismiss() },
            contentAlignment = Alignment.Center,
        ) {
            AnimatedVisibility(
                visible = state.visible,
                enter = scaleIn(
                    animationSpec = spring(dampingRatio = 0.78f, stiffness = 380f),
                    initialScale = 0.86f,
                ) + fadeIn(tween(220)),
                exit = scaleOut(tween(140), targetScale = 0.94f) + fadeOut(tween(140)),
            ) {
                Column(
                    modifier = Modifier
                        .padding(22.dp)
                        .widthIn(max = 410.dp)
                        .clip(RoundedCornerShape(30.dp))
                        .background(c.surfaceContainerHigh)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { }
                        .padding(22.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(46.dp)
                                .clip(CircleShape)
                                .background(c.primary.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Rounded.SystemUpdate,
                                contentDescription = null,
                                tint = c.primary,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                        Spacer(Modifier.width(13.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Update available",
                                color = c.onSurface,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                "Tubo ${update?.version.orEmpty()}" +
                                    formatUpdateSize(update?.sizeBytes ?: 0L).let { if (it.isBlank()) "" else " · $it" },
                                color = c.onSurfaceVariant,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        Box(
                            Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .pressable(onClick = { state.dismiss() }),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = "Close update dialog",
                                tint = c.onSurfaceVariant,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }

                    if (update != null && update.notes.isBlank()) {
                        Spacer(Modifier.height(16.dp))
                        Text(
                            "Release notes couldn't be loaded. Check your connection and try again.",
                            color = c.onSurfaceVariant,
                            fontSize = 13.5.sp,
                            lineHeight = 20.sp,
                        )
                    }

                    if (!update?.notes.isNullOrBlank()) {
                        Spacer(Modifier.height(16.dp))
                        Text("What's new", color = c.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            update!!.notes,
                            color = c.onSurface.copy(alpha = 0.92f),
                            fontSize = 13.5.sp,
                            lineHeight = 20.sp,
                            modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
                        )
                    }

                    state.error?.let { message ->
                        Spacer(Modifier.height(12.dp))
                        Text(
                            message,
                            color = c.error,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }

                    if (state.downloading) {
                        Spacer(Modifier.height(16.dp))
                        LinearProgressIndicator(
                            progress = { state.progress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(CircleShape),
                            color = c.primary,
                            trackColor = c.onSurface.copy(alpha = 0.12f),
                        )
                        Spacer(Modifier.height(7.dp))
                        Text(
                            "${(state.progress * 100).toInt()}% · downloading Tubo.apk",
                            color = c.onSurfaceVariant,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }

                    Spacer(Modifier.height(18.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = {
                                if (state.downloading) state.cancelDownload() else state.dismiss()
                            },
                        ) {
                            Text(
                                "Cancel",
                                color = c.onSurfaceVariant,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Button(
                            onClick = {
                                if (state.downloaded != null) state.install(context) else state.download(context)
                            },
                            enabled = !state.downloading,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = c.primary,
                                contentColor = c.onPrimary,
                            ),
                        ) {
                            if (state.checking) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = c.onPrimary,
                                )
                            } else {
                                Text(
                                    "Install",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "Downloaded from GitHub Releases · ${update?.tag.orEmpty()}",
                        color = c.onSurfaceVariant.copy(alpha = 0.7f),
                        fontSize = 10.5.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
