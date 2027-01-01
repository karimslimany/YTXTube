package com.tensei.ytxtube

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/**
 * Weekly free-Hype allowance: YouTube keeps offering the menu item
 * after the 3 free hypes are used (user report 2027-01-01), so the
 * remainder named in the grant response drives button visibility.
 */
class HypeAllowanceTest {

    @Test fun remainingParsedFromGrantMessage() {
        // Device-verified grant wording, 2027-01-01.
        assertEquals(
            2,
            hypeRemainingFromText(
                "150 points were added to the video " +
                    "You can hype 2 more times this week",
            ),
        )
        assertEquals(1, hypeRemainingFromText("You can hype 1 more time this week"))
        assertEquals(0, hypeRemainingFromText("You can hype 0 more times this week"))
        assertEquals(2, hypeRemainingFromText("2 free hypes left"))
        assertEquals(1, hypeRemainingFromText("1 hype remaining"))
    }

    @Test fun exhaustedWordingMeansZero() {
        assertEquals(0, hypeRemainingFromText("You've used all your free hypes"))
        assertEquals(0, hypeRemainingFromText("No more hype this week"))
        assertTrue(hypeIsExhaustedText("Hype limit reached, come back next week"))
    }

    @Test fun unrelatedTextStaysUnknown() {
        assertNull(hypeRemainingFromText("150 points were added to the video"))
        assertNull(hypeRemainingFromText("Hyped! Points sent."))
        assertFalse(hypeIsExhaustedText("You can hype 2 more times this week"))
    }

    @Test fun weekKeyIsMondayAndRollsOver() {
        val zone = ZoneId.of("Africa/Algiers")
        // 2027-01-01 is a Friday; its Monday is 2026-12-28.
        val friday = java.time.LocalDate.of(2027, 1, 1)
            .atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals("2026-12-28", hypeWeekKey(friday, zone))
        val sunday = java.time.LocalDate.of(2027, 1, 3)
            .atTime(23, 59).atZone(zone).toInstant().toEpochMilli()
        assertEquals("2026-12-28", hypeWeekKey(sunday, zone))
        val monday = java.time.LocalDate.of(2027, 1, 4)
            .atTime(0, 1).atZone(zone).toInstant().toEpochMilli()
        assertEquals("2027-01-04", hypeWeekKey(monday, zone))
    }

    @Test fun exhaustedOnlyWhenZeroThisWeek() {
        assertTrue(hypeAllowanceExhausted("2026-12-28", 0, "2026-12-28"))
        assertFalse(hypeAllowanceExhausted("2026-12-28", 1, "2026-12-28"))
        // New week: last week's 0 no longer hides the button.
        assertFalse(hypeAllowanceExhausted("2026-12-28", 0, "2027-01-04"))
        // Unknown remainder never hides on a guess.
        assertFalse(hypeAllowanceExhausted(null, null, "2026-12-28"))
        assertFalse(hypeAllowanceExhausted("2026-12-28", null, "2026-12-28"))
    }

    @Test fun exhaustedDetectedInResponseTexts() {
        val resp = JSONObject(
            """{"hypeBuyFlowViewModel":{"title":"Hype",
               "subtitle":"You've used all your free hypes this week"}}""",
        )
        assertTrue(hypeExhaustedInResponse(resp))
        val grant = JSONObject(
            """{"hypeBuyFlowViewModel":{"title":"150 points were added",
               "subtitle":"You can hype 2 more times this week"}}""",
        )
        assertFalse(hypeExhaustedInResponse(grant))
    }

    @Test fun shortsTimeLabel() {
        assertEquals("0:00", formatShortsTime(0))
        assertEquals("0:42", formatShortsTime(42_000))
        assertEquals("1:05", formatShortsTime(65_900))
        assertEquals("10:00", formatShortsTime(600_000))
        assertEquals("1:02:03", formatShortsTime(3_723_000))
        assertEquals("0:00", formatShortsTime(-5))
    }
}
