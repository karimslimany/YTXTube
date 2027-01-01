package com.tensei.ytxtube

import org.junit.Assert.assertEquals
import org.junit.Test

class ExtrasSeenTest {

    @Test fun mergeSeenPrunesOldestFirst() {
        val seen = (1..300).map { "v$it" }
        val merged = NewVideoAlerts.mergeSeen(seen, listOf("new1", "new2"))
        assertEquals(300, merged.size)
        assertEquals("v3", merged.first())
        assertEquals(listOf("new1", "new2"), merged.takeLast(2))
    }

    @Test fun mergeSeenDedupesKeepingOriginalOrder() {
        assertEquals(
            listOf("a", "b", "c"),
            NewVideoAlerts.mergeSeen(listOf("a", "b"), listOf("b", "c", "a")),
        )
    }
}
