package com.tensei.ytxtube

import android.util.Log
import androidx.compose.runtime.Immutable
import okhttp3.Request
import java.util.regex.Pattern

@Immutable
data class ParsedCue(val startMs: Long, val endMs: Long, val text: String)

object SubtitleParser {
    private const val TAG = "TuboSubtitles"
    private const val MAX_BODY_BYTES = 2 * 1024 * 1024L

    private val HTML_TAG_REGEX = Regex("<[^>]+>")
    private val BLANK_LINES_REGEX = Regex("\n{2,}")
    private val VTT_SPLIT_REGEX = Regex("\r?\n\r?\n+")
    private val TTML_MS_PATTERN = Pattern.compile("<p\\s+[^>]*t=\"(\\d+)\"[^>]*d=\"(\\d+)\"[^>]*>(.*?)</p>", Pattern.DOTALL)
    private val TTML_TIME_PATTERN = Pattern.compile("<p\\s+[^>]*begin=\"([^\"]+)\"[^>]*end=\"([^\"]+)\"[^>]*>(.*?)</p>", Pattern.DOTALL)
    private val XML_TEXT_PATTERN = Pattern.compile("<text\\s+[^>]*start=\"([\\d.]+)\"[^>]*dur=\"([\\d.]+)\"[^>]*>(.*?)</text>", Pattern.DOTALL)
    private val VTT_TIME_PATTERN = Pattern.compile("((?:\\d{1,2}:)?\\d{2}:\\d{2}[.,]\\d{3})\\s*-->\\s*((?:\\d{1,2}:)?\\d{2}:\\d{2}[.,]\\d{3})")

    fun fetchAndParse(url: String): List<ParsedCue> {
        if (!url.startsWith("https://")) return emptyList()
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", Net.USER_AGENT)
                .header("Origin", "https://www.youtube.com")
                .header("Referer", "https://www.youtube.com/")
                .build()
            val body = Net.client.newCall(req).execute().use { response ->
                if (!response.isSuccessful) {
                    if (BuildConfig.DEBUG) Log.w(TAG, "Subtitle fetch failed: HTTP ${response.code}")
                    return emptyList()
                }
                val source = response.body?.source() ?: return emptyList()
                source.request(MAX_BODY_BYTES + 1)
                if (source.buffer.size > MAX_BODY_BYTES) {
                    if (BuildConfig.DEBUG) Log.w(TAG, "Subtitle response too large")
                    return emptyList()
                }
                source.buffer.readString(Charsets.UTF_8)
            }
            parse(body)
        } catch (e: Exception) {
            if (BuildConfig.DEBUG) Log.w(TAG, "Failed to fetch subtitle cues", e)
            emptyList()
        }
    }

    fun parse(raw: String): List<ParsedCue> {
        if (raw.isBlank()) return emptyList()
        val trimmed = raw.trim()
        return when {
            trimmed.startsWith("WEBVTT") || trimmed.contains("-->") -> parseVtt(trimmed)
            trimmed.contains("<p ") || trimmed.contains("<p>") -> parseTtml(trimmed)
            trimmed.contains("<text ") -> parseXml(trimmed)
            else -> emptyList()
        }
    }

    private fun cleanText(text: String): String {
        return text
            .replace(HTML_TAG_REGEX, "")
            .replace("&amp;", "&")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&quot;", "\"")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&#10;", "\n")
            .replace(BLANK_LINES_REGEX, "\n")
            .trim()
    }

    private fun parseTtml(xml: String): List<ParsedCue> {
        val cues = mutableListOf<ParsedCue>()
        var m = TTML_MS_PATTERN.matcher(xml)
        while (m.find()) {
            val start = m.group(1)?.toLongOrNull() ?: continue
            val dur = m.group(2)?.toLongOrNull() ?: continue
            val text = cleanText(m.group(3).orEmpty())
            if (text.isNotBlank()) cues.add(ParsedCue(start, start + dur, text))
        }
        if (cues.isNotEmpty()) return cues

        m = TTML_TIME_PATTERN.matcher(xml)
        while (m.find()) {
            val start = parseTimestamp(m.group(1).orEmpty()) ?: continue
            val end = parseTimestamp(m.group(2).orEmpty()) ?: continue
            val text = cleanText(m.group(3).orEmpty())
            if (text.isNotBlank()) cues.add(ParsedCue(start, end, text))
        }
        return cues
    }

    private fun parseXml(xml: String): List<ParsedCue> {
        val cues = mutableListOf<ParsedCue>()
        val m = XML_TEXT_PATTERN.matcher(xml)
        while (m.find()) {
            val startSec = m.group(1)?.toFloatOrNull() ?: continue
            val durSec = m.group(2)?.toFloatOrNull() ?: continue
            val start = (startSec * 1000).toLong()
            val end = start + (durSec * 1000).toLong()
            val text = cleanText(m.group(3).orEmpty())
            if (text.isNotBlank()) cues.add(ParsedCue(start, end, text))
        }
        return cues
    }

    private fun parseVtt(vtt: String): List<ParsedCue> {
        val cues = mutableListOf<ParsedCue>()
        val blocks = vtt.split(VTT_SPLIT_REGEX)
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            var timeIndex = -1
            var startMs: Long? = null
            var endMs: Long? = null
            for (i in lines.indices) {
                val tm = VTT_TIME_PATTERN.matcher(lines[i])
                if (tm.find()) {
                    timeIndex = i
                    startMs = parseTimestamp(tm.group(1).orEmpty())
                    endMs = parseTimestamp(tm.group(2).orEmpty())
                    break
                }
            }
            if (timeIndex < 0 || startMs == null || endMs == null) continue
            val text = cleanText(lines.drop(timeIndex + 1).joinToString("\n"))
            if (text.isNotBlank()) {
                cues.add(ParsedCue(startMs, endMs, text))
            }
        }
        return cues
    }

    private fun parseTimestamp(raw: String): Long? {
        val cleaned = raw.trim().removeSuffix("s")
        val parts = cleaned.split(':')
        return try {
            when (parts.size) {
                1 -> (parts[0].toDouble() * 1000).toLong()
                2 -> {
                    val min = parts[0].toLong()
                    val sec = parts[1].replace(',', '.').toDouble()
                    (min * 60 * 1000) + (sec * 1000).toLong()
                }
                3 -> {
                    val hr = parts[0].toLong()
                    val min = parts[1].toLong()
                    val sec = parts[2].replace(',', '.').toDouble()
                    (hr * 3600 * 1000) + (min * 60 * 1000) + (sec * 1000).toLong()
                }
                else -> null
            }
        } catch (e: Exception) {
            null
        }
    }
}
