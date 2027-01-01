package com.tensei.ytxtube

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsBackupTest {
    @Test
    fun roundTripPreservesEveryType() {
        val files = mapOf(
            "playback" to mapOf<String, Any?>(
                "speed_saved" to 1f,
                "channel_speed_x" to 2f,
                "wifi_max_height" to 720,
                "speed_remember" to true,
                "aspect_mode" to "FIT",
                "tags" to setOf("a", "b"),
            ),
            "playback_bandwidth" to mapOf<String, Any?>("estimate_bps" to 3_500_000L),
        )
        val root = JSONObject(SettingsBackup.encode(files))
        fun decoded(file: String, key: String): Any? =
            SettingsBackup.decode(file, key, root.getJSONObject(file).get(key), null)

        assertTrue(decoded("playback", "speed_saved") is Float)
        assertEquals(1f, decoded("playback", "speed_saved"))
        assertEquals(2f, decoded("playback", "channel_speed_x"))
        assertTrue(decoded("playback", "wifi_max_height") is Int)
        assertEquals(true, decoded("playback", "speed_remember"))
        assertEquals("FIT", decoded("playback", "aspect_mode"))
        assertEquals(setOf("a", "b"), decoded("playback", "tags"))
        assertTrue(decoded("playback_bandwidth", "estimate_bps") is Long)
        assertEquals(3_500_000L, decoded("playback_bandwidth", "estimate_bps"))
    }

    @Test
    fun legacyUntypedBackupResolvesKnownTypes() {
        // Old backups stored raw JSON numbers: whole values parse as Int.
        val root = JSONObject(
            """{"playback":{"speed_saved":1,"wifi_max_height":720},
                "playback_bandwidth":{"estimate_bps":3500000}}""",
        )
        val speed = SettingsBackup.decode(
            "playback", "speed_saved", root.getJSONObject("playback").get("speed_saved"), null,
        )
        val estimate = SettingsBackup.decode(
            "playback_bandwidth", "estimate_bps",
            root.getJSONObject("playback_bandwidth").get("estimate_bps"), null,
        )
        val height = SettingsBackup.decode(
            "playback", "wifi_max_height", root.getJSONObject("playback").get("wifi_max_height"), null,
        )
        assertTrue(speed is Float)
        assertTrue(estimate is Long)
        assertTrue(height is Int)
    }

    @Test
    fun importNeverChangesTypeOfExistingKey() {
        // Same type: accepted.
        assertTrue(SettingsBackup.importTypeMatches(true, false))
        assertTrue(SettingsBackup.importTypeMatches(720, 1080))
        assertTrue(SettingsBackup.importTypeMatches(1f, 2f))
        assertTrue(SettingsBackup.importTypeMatches(5L, 6L))
        assertTrue(SettingsBackup.importTypeMatches("a", "b"))
        assertTrue(SettingsBackup.importTypeMatches(setOf("a"), setOf("b")))
        // Type change: rejected (this is what crash-looped typed getters).
        assertFalse(SettingsBackup.importTypeMatches(true, "yes"))
        assertFalse(SettingsBackup.importTypeMatches(720, 720L))
        assertFalse(SettingsBackup.importTypeMatches(720L, 720))
        assertFalse(SettingsBackup.importTypeMatches(1f, 1))
        assertFalse(SettingsBackup.importTypeMatches(1f, "1.0"))
        assertFalse(SettingsBackup.importTypeMatches("FIT", true))
        assertFalse(SettingsBackup.importTypeMatches(setOf("a"), "a"))
        // Absent key: accepted as written; undecodable entry: rejected.
        assertTrue(SettingsBackup.importTypeMatches(null, true))
        assertFalse(SettingsBackup.importTypeMatches(true, null))
        assertFalse(SettingsBackup.importTypeMatches(null, null))
    }

    @Test
    fun importAllowlistExcludesCredentialsAndUnknownFiles() {
        assertTrue("playback" in SettingsBackup.importableFiles)
        assertTrue("local_subscriptions" in SettingsBackup.importableFiles)
        assertFalse("account" in SettingsBackup.importableFiles)
        assertFalse("session" in SettingsBackup.importableFiles)
        assertFalse("watch_history" in SettingsBackup.importableFiles)
        assertFalse("search_history_prefs" in SettingsBackup.importableFiles)
        assertFalse("some_invented_file" in SettingsBackup.importableFiles)
    }
}
