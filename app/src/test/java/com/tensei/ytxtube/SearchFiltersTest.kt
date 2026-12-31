package com.tensei.ytxtube

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Encoder vectors are YouTube's own single/combined filter codes
 * (the `sp` values its filter dialog produces), decoded and verified
 * against live Innertube search responses.
 */
class SearchFiltersTest {

    @Test fun defaultsEncodeToNoParams() {
        assertEquals("", searchParams(SearchFilters()))
        assertTrue(SearchFilters().isDefault)
        assertEquals(0, SearchFilters().activeCount)
    }

    @Test fun sortVectors() {
        // Sort + type=video, as YouTube's dialog emits them.
        assertEquals("EgIQAQ==", searchParams(SearchFilters(sort = 0, type = 1))) // relevance omitted
        assertEquals("CAESAhAB", searchParams(SearchFilters(sort = 1, type = 1))) // rating
        assertEquals("CAISAhAB", searchParams(SearchFilters(sort = 2, type = 1))) // upload date
        assertEquals("CAMSAhAB", searchParams(SearchFilters(sort = 3, type = 1))) // view count
        // Sort alone.
        assertEquals("CAE=", searchParams(SearchFilters(sort = 1)))
        assertEquals("CAI=", searchParams(SearchFilters(sort = 2)))
        assertEquals("CAM=", searchParams(SearchFilters(sort = 3)))
    }

    @Test fun typeVectors() {
        assertEquals("EgIQAQ==", searchParams(SearchFilters(type = 1))) // video
        assertEquals("EgIQAg==", searchParams(SearchFilters(type = 2))) // channel
        assertEquals("EgIQAw==", searchParams(SearchFilters(type = 3))) // playlist
    }

    @Test fun uploadDateVectors() {
        assertEquals("EgIIAQ==", searchParams(SearchFilters(uploadDate = 1))) // last hour
        assertEquals("EgIIAg==", searchParams(SearchFilters(uploadDate = 2))) // today
        assertEquals("EgIIAw==", searchParams(SearchFilters(uploadDate = 3))) // this week
        assertEquals("EgIIBA==", searchParams(SearchFilters(uploadDate = 4))) // this month
        assertEquals("EgIIBQ==", searchParams(SearchFilters(uploadDate = 5))) // this year
        // Combined with type=video, as the dialog emits it.
        assertEquals("EgQIAhAB", searchParams(SearchFilters(uploadDate = 2, type = 1)))
        assertEquals("EgQIAxAB", searchParams(SearchFilters(uploadDate = 3, type = 1)))
        assertEquals("EgQIBBAB", searchParams(SearchFilters(uploadDate = 4, type = 1)))
        assertEquals("EgQIBRAB", searchParams(SearchFilters(uploadDate = 5, type = 1)))
    }

    @Test fun durationVectors() {
        assertEquals("EgIYAQ==", searchParams(SearchFilters(duration = 1))) // under 4 min
        assertEquals("EgIYAg==", searchParams(SearchFilters(duration = 2))) // over 20 min
        assertEquals("EgIYAw==", searchParams(SearchFilters(duration = 3))) // 4-20 min
        assertEquals("EgQQARgB", searchParams(SearchFilters(duration = 1, type = 1)))
        assertEquals("EgQQARgC", searchParams(SearchFilters(duration = 2, type = 1)))
        assertEquals("EgQQARgD", searchParams(SearchFilters(duration = 3, type = 1)))
    }

    @Test fun featureVectors() {
        val expected = mapOf(
            SearchFeature.Live to "EgJAAQ==",
            SearchFeature.FourK to "EgJwAQ==",
            SearchFeature.Hd to "EgIgAQ==",
            SearchFeature.Subtitles to "EgIoAQ==",
            SearchFeature.CreativeCommons to "EgIwAQ==",
            SearchFeature.ThreeSixty to "EgJ4AQ==",
            SearchFeature.Vr180 to "EgPQAQE=",
            SearchFeature.ThreeD to "EgI4AQ==",
            SearchFeature.Hdr to "EgPIAQE=",
            SearchFeature.Location to "EgO4AQE=",
            SearchFeature.Purchased to "EgJIAQ==",
        )
        for ((feature, sp) in expected) {
            assertEquals(sp, searchParams(SearchFilters(features = setOf(feature))))
        }
    }

    @Test fun combinationVectors() {
        // View count + channels (verified live: returns channel results).
        assertEquals("CAMSAhAC", searchParams(SearchFilters(sort = 3, type = 2)))
        // Today + video + under 4 min + live.
        assertEquals(
            "EggIAhABGAFAAQ==",
            searchParams(
                SearchFilters(
                    uploadDate = 2, type = 1, duration = 1,
                    features = setOf(SearchFeature.Live),
                ),
            ),
        )
        // Feature order in the set must not change the encoding.
        assertEquals(
            searchParams(SearchFilters(features = setOf(SearchFeature.Live, SearchFeature.FourK))),
            searchParams(SearchFilters(features = setOf(SearchFeature.FourK, SearchFeature.Live))),
        )
        assertEquals(
            5,
            SearchFilters(sort = 3, type = 2, uploadDate = 2, duration = 1,
                features = setOf(SearchFeature.Live)).activeCount,
        )
    }

    @Test fun parseSearchEntries() {
        val root = JSONObject(
            """
            {"contents":{"twoColumnSearchResultsRenderer":{"primaryContents":{
              "sectionListRenderer":{"contents":[
                {"itemSectionRenderer":{"contents":[
                  {"videoRenderer":{"videoId":"abc123","title":{"runs":[{"text":"A video"}]},
                    "ownerText":{"runs":[{"text":"Chan","navigationEndpoint":
                      {"browseEndpoint":{"browseId":"UCxxxxxxxxxxxxxxxxxxxxxx"}}}]},
                    "lengthText":{"simpleText":"3:32"},
                    "viewCountText":{"simpleText":"1,234 views"},
                    "publishedTimeText":{"simpleText":"2 days ago"}}},
                  {"channelRenderer":{"channelId":"UCyyyyyyyyyyyyyyyyyyyyyy",
                    "title":{"simpleText":"A channel"},
                    "subscriberCountText":{"simpleText":"@achannel"},
                    "videoCountText":{"simpleText":"10K subscribers"},
                    "thumbnail":{"thumbnails":[{"url":"//yt3.ggpht.com/a=s176"}]}}},
                  {"lockupViewModel":{"contentId":"PL123","contentType":"LOCKUP_CONTENT_TYPE_PLAYLIST",
                    "contentImage":{"collectionThumbnailViewModel":{"primaryThumbnail":
                      {"thumbnailViewModel":{"image":{"sources":[{"url":"https://i.ytimg.com/vi/x/hq.jpg"}]},
                        "overlays":[{"thumbnailOverlayBadgeViewModel":{"thumbnailBadges":[
                          {"thumbnailBadgeViewModel":{"text":"42 videos"}}]}}]}}}},
                    "metadata":{"lockupMetadataViewModel":{"title":{"content":"A playlist"},
                      "metadata":{"contentMetadataViewModel":{"metadataRows":[
                        {"metadataParts":[{"text":{"content":"Owner"}}]}]}}}}}},
                  {"gridShelfViewModel":{"contents":[
                    {"videoRenderer":{"videoId":"shelf1","title":{"runs":[{"text":"Shelf video"}]}}}]}}
                ]}},
                {"continuationItemRenderer":{"continuationEndpoint":
                  {"continuationCommand":{"token":"TOKEN123"}}}}
              ]}}}}}
            """,
        )
        val page = InnerTube.parseSearch(root)
        assertEquals(3, page.entries.size)
        assertEquals("abc123", page.entries[0].video?.id)
        assertEquals("UCyyyyyyyyyyyyyyyyyyyyyy", page.entries[1].channel?.id)
        assertEquals("@achannel · 10K subscribers", page.entries[1].subtitle)
        assertEquals("PL123", page.entries[2].playlist?.id)
        assertEquals("A playlist", page.entries[2].playlist?.title)
        assertTrue(page.entries[2].subtitle!!.contains("42 videos"))
        assertEquals("TOKEN123", page.next)
    }

    @Test fun parseSearchEmpty() {
        val page = InnerTube.parseSearch(JSONObject("""{"contents":{}}"""))
        assertTrue(page.entries.isEmpty())
        assertNull(page.next)
    }
}
