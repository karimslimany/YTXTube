package com.tensei.ytxtube

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AuditFixesCTest {

    @Before fun setUp() = PostVotes.clearForTest()
    @After fun tearDown() = PostVotes.clearForTest()

    @Test fun authRetryOnlyForOptedInReads() {
        for (read in listOf("browse", "next", "search", "guide", "player", "account/account_menu", "live_chat/get_live_chat")) {
            assertTrue(read, isAuthRetryAllowed(read, optIn = true))
            assertFalse(read, isAuthRetryAllowed(read, optIn = false))
        }
        // Writes never retry, even if a caller mistakenly opts in: the
        // first attempt may have landed despite the 401/403.
        for (write in listOf(
            "comment/create_comment", "comment/create_comment_reply",
            "comment/perform_comment_action", "comment/update_comment",
            "live_chat/send_message", "like/like", "like/dislike", "like/removelike",
            "subscription/subscribe", "browse/edit_playlist", "feedback",
            "youtubei/v1/hype", "some/future_endpoint",
        )) {
            assertFalse(write, isAuthRetryAllowed(write, optIn = true))
            assertFalse(write, isAuthRetryAllowed(write, optIn = false))
        }
    }

    @Test fun refreshAttemptGuardAppliesEvenWhenStale() {
        val freshMs = 6 * 60 * 60 * 1000L
        val now = 100_000_000L
        val stale = now - freshMs - 1
        // Stale + attempted 5s ago (refresh keeps failing): no storm.
        assertFalse(shouldRefreshConfig(now, stale, now - 5_000, force = false, freshMs))
        assertFalse(shouldRefreshConfig(now, stale, now - 5_000, force = true, freshMs))
        // Stale + last attempt long ago: refresh.
        assertTrue(shouldRefreshConfig(now, stale, now - 60_000, force = false, freshMs))
        // Fresh config: only forced refresh, still attempt-guarded.
        assertFalse(shouldRefreshConfig(now, now, now - 60_000, force = false, freshMs))
        assertTrue(shouldRefreshConfig(now, now, now - 60_000, force = true, freshMs))
        assertFalse(shouldRefreshConfig(now, now, now - 1_000, force = true, freshMs))
        // Never attempted.
        assertTrue(shouldRefreshConfig(now, 0L, 0L, force = false, freshMs))
    }

    private fun video(id: String) = VideoItem(id, "t$id", "c", null, null, null, 60, 0, null)

    @Test fun mergeRelatedDedupesAndDropsSelf() {
        val merged = mergeRelated(
            listOf(video("a"), video("self"), video("b")),
            listOf(video("b"), video("c"), video("self")),
            selfId = "self",
        )
        assertEquals(listOf("a", "b", "c"), merged.map { it.id })
        assertTrue(mergeRelated(emptyList(), emptyList(), "x").isEmpty())
    }

    @Test fun paginationStopsOnRepeatedTokenWithNoNewItems() {
        assertNull(nextPageToken("tok", "tok", newItems = 0))
        assertEquals("tok", nextPageToken("tok", "tok", newItems = 3))
        assertEquals("next", nextPageToken("tok", "next", newItems = 0))
        assertNull(nextPageToken("tok", null, newItems = 0))
        assertEquals("next", nextPageToken(null, "next", newItems = 0))
    }

    @Test fun liveChatPollDelayHonoursAndClampsServerTimeout() {
        assertEquals(2_500L, liveChatPollDelayMs(null))
        assertEquals(5_000L, liveChatPollDelayMs(5_000L))
        assertEquals(500L, liveChatPollDelayMs(10L))
        assertEquals(30_000L, liveChatPollDelayMs(600_000L))
    }

    @Test fun jsonWalksAreDepthCapped() {
        // 200-deep nesting: walks must terminate at the cap, not overflow.
        var deep = JSONObject().put("x", "bottom")
        repeat(200) { deep = JSONObject().put("a", deep) }
        var walkVisits = 0
        deep.walk { _, _ -> walkVisits++ }
        assertTrue("walk visits $walkVisits", walkVisits in 1..(JSON_WALK_MAX_DEPTH + 2))
        var objectVisits = 0
        deep.forEachObject { objectVisits++ }
        assertTrue("forEachObject visits $objectVisits", objectVisits in 1..(JSON_WALK_MAX_DEPTH + 2))
        // The bottom value is beyond the cap; a shallow one is found.
        assertTrue(deep.collectStrings("x").isEmpty())
        assertEquals(listOf("top"), JSONObject().put("x", "top").collectStrings("x"))
        // Normal shallow structures still walk fully. walk visits
        // JSONObject values only: array/scalar values are descended
        // into but not themselves visited.
        val shallow = JSONObject("""{"a":{"b":{"c":1}},"d":[{"e":{}}]}""")
        val keys = mutableListOf<String>()
        shallow.walk { key, _ -> keys += key }
        assertEquals(setOf("a", "b", "e"), keys.toSet())
    }

    private fun post(id: String) = CommunityPost(
        id = id, author = "a", avatar = null, text = "t", image = null,
        published = null, likes = "3",
    )

    @Test fun postVotesSerializeAndCoalescePresses() {
        val sends = CopyOnWriteArrayList<LikeStatus>()
        val concurrent = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        PostVotes.sendVoteForTest = { _, status ->
            val now = concurrent.incrementAndGet()
            maxConcurrent.updateAndGet { maxOf(it, now) }
            sends += status
            if (sends.size == 1) {
                firstStarted.countDown()
                releaseFirst.await(10, TimeUnit.SECONDS)
            }
            concurrent.decrementAndGet()
        }
        val p = post("serialize-me")
        PostVotes.press(p, LikeStatus.Like) {}
        assertTrue(firstStarted.await(10, TimeUnit.SECONDS))
        // Pressed while the like saga is in flight: must queue/coalesce,
        // not run a second saga concurrently.
        PostVotes.press(p, LikeStatus.Dislike) {}
        assertEquals(LikeStatus.Dislike, PostVotes.stateFor(p).vote)
        releaseFirst.countDown()
        val deadline = System.currentTimeMillis() + 10_000
        while (sends.size < 2 && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(listOf(LikeStatus.Like, LikeStatus.Dislike), sends.toList())
        assertEquals(1, maxConcurrent.get())
        assertEquals(LikeStatus.Dislike, PostVotes.stateFor(p).vote)
    }

    @Test fun postVotesRollBackToConfirmedOnFailure() {
        val releaseSend = CountDownLatch(1)
        PostVotes.sendVoteForTest = { _, _ ->
            // Hold the saga in flight so the optimistic state is
            // observable before the failure rolls it back.
            releaseSend.await(10, TimeUnit.SECONDS)
            throw IOException("nope")
        }
        val p = post("rollback-me")
        val error = CountDownLatch(1)
        PostVotes.press(p, LikeStatus.Like) { error.countDown() }
        assertEquals(LikeStatus.Like, PostVotes.stateFor(p).vote)
        releaseSend.countDown()
        assertTrue(error.await(10, TimeUnit.SECONDS))
        assertEquals(LikeStatus.None, PostVotes.stateFor(p).vote)
        assertEquals("3", PostVotes.stateFor(p).likeCountText)
    }

    @Test fun liveChatUnchangedCursorIsStale() {
        assertTrue(liveChatCursorAdvanced("a", "b"))
        assertFalse(liveChatCursorAdvanced("a", "a"))
        assertFalse(liveChatCursorAdvanced("a", null))
        assertFalse(liveChatCursorAdvanced("a", ""))
        assertTrue(isLiveChatAuthFailure(SessionRejectedException("401")))
        assertTrue(isLiveChatAuthFailure(NotSignedInException()))
        assertFalse(isLiveChatAuthFailure(IOException("timeout")))
    }

    @Test fun postVotesClearDropsSessionState() {
        val p = post("clear-me")
        PostVotes.update(p.id, PostVoteState(LikeStatus.Like, "4"))
        assertEquals(LikeStatus.Like, PostVotes.stateFor(p).vote)
        PostVotes.clear()
        // Back to the server state carried by the post itself.
        assertEquals(LikeStatus.None, PostVotes.stateFor(p).vote)
        assertEquals("3", PostVotes.stateFor(p).likeCountText)
    }

    @Test fun runCatchingCancellableRethrowsCancellation() {
        var rethrown = false
        try {
            runCatchingCancellable {
                throw kotlinx.coroutines.CancellationException("cancelled")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            rethrown = true
        }
        assertTrue(rethrown)
        assertTrue(runCatchingCancellable { throw IOException("x") }.isFailure)
        assertEquals(1, runCatchingCancellable { 1 }.getOrNull())
    }

    @Test fun parseSearchDepthCapped() {
        // 200-deep nesting around a result: must terminate at the cap
        // (result beyond it is simply not reached), not overflow.
        var deep = JSONObject(
            """{"videoRenderer":{"videoId":"abc12345678","title":{"runs":[{"text":"Deep"}]}}}""",
        )
        repeat(200) { deep = JSONObject().put("a", deep) }
        assertTrue(InnerTube.parseSearch(deep).entries.isEmpty())
        val shallow = JSONObject(
            """{"contents":[{"videoRenderer":{"videoId":"abc12345678","title":{"runs":[{"text":"Top"}]}}}]}""",
        )
        assertEquals(1, InnerTube.parseSearch(shallow).entries.size)
    }
}
