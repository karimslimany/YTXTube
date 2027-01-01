package com.tensei.ytxtube

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PostImageTest {
    @Test fun fullSizeScalesWhProportionally() {
        assertEquals(
            "https://yt3.ggpht.com/abc=w2048-h1536-c",
            fullSizePostImageUrl("https://yt3.ggpht.com/abc=w640-h480-c"),
        )
        assertEquals(
            "https://lh3.googleusercontent.com/abc=w1365-h2048",
            fullSizePostImageUrl("https://lh3.googleusercontent.com/abc=w480-h720"),
        )
    }

    @Test fun fullSizeScalesSquareAndLeavesOthersAlone() {
        assertEquals(
            "https://yt3.ggpht.com/abc=s2048-c",
            fullSizePostImageUrl("https://yt3.ggpht.com/abc=s640-c"),
        )
        // Already large, non-Google, and size-less URLs pass through.
        assertEquals(
            "https://yt3.ggpht.com/abc=w2560-h1440",
            fullSizePostImageUrl("https://yt3.ggpht.com/abc=w2560-h1440"),
        )
        assertEquals(
            "https://example.com/abc=w640-h480",
            fullSizePostImageUrl("https://example.com/abc=w640-h480"),
        )
        assertEquals(
            "https://yt3.ggpht.com/abc",
            fullSizePostImageUrl("https://yt3.ggpht.com/abc"),
        )
    }

    private fun postRoot(attachment: String): JSONObject = JSONObject(
        """
        {"contents":[{"backstagePostRenderer":{
          "postId":"UgkxTest",
          "authorText":{"runs":[{"text":"Chan"}]},
          "contentText":{"runs":[{"text":"hello"}]},
          "backstageAttachment":$attachment
        }}]}
        """.trimIndent(),
    )

    @Test fun parseMultiImagePostKeepsAllImages() {
        val root = postRoot(
            """
            {"postMultiImageRenderer":{"images":[
              {"backstageImageRenderer":{"image":{"thumbnails":[
                {"url":"https://yt3.ggpht.com/a=w320-h320"},
                {"url":"https://yt3.ggpht.com/a=w1080-h1080"}]}}},
              {"backstageImageRenderer":{"image":{"thumbnails":[
                {"url":"https://yt3.ggpht.com/b=w1080-h1350"}]}}},
              {"backstageImageRenderer":{"image":{"thumbnails":[
                {"url":"https://yt3.ggpht.com/c=w720-h720"}]}}}
            ]}}
            """.trimIndent(),
        )
        val post = InnerTube.parseCommunity(root).posts.single()
        assertEquals(
            listOf(
                "https://yt3.ggpht.com/a=w1080-h1080",
                "https://yt3.ggpht.com/b=w1080-h1350",
                "https://yt3.ggpht.com/c=w720-h720",
            ),
            post.images,
        )
        assertEquals(post.images.first(), post.image)
    }

    @Test fun parseSingleImageAndVideoAttachment() {
        val single = InnerTube.parseCommunity(
            postRoot(
                """{"backstageImageRenderer":{"image":{"thumbnails":[
                    {"url":"//yt3.ggpht.com/x=w640-h640"}]}}}""",
            ),
        ).posts.single()
        assertEquals(listOf("https://yt3.ggpht.com/x=w640-h640"), single.images)

        // Video attachments show a thumbnail but are not openable photos.
        val video = InnerTube.parseCommunity(
            postRoot(
                """{"videoRenderer":{"thumbnail":{"thumbnails":[
                    {"url":"https://i.ytimg.com/vi/abc/hqdefault.jpg"}]}}}""",
            ),
        ).posts.single()
        assertTrue(video.images.isEmpty())
        assertEquals("https://i.ytimg.com/vi/abc/hqdefault.jpg", video.image)
    }
}
