package com.tensei.ytxtube

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class CommunityParseTest {
    @Test
    fun keepsEveryImageAndTheAspectRatio() {
        fun image(name: String) = """{"backstageImageRenderer":{"image":{"thumbnails":[
            {"url":"https://yt3.ggpht.com/$name","width":800,"height":400}]}}}"""
        val root = JSONObject(
            """{"backstagePostRenderer":{"postId":"p1","backstageAttachment":{
               "postMultiImageRenderer":{"images":[${image("a")},${image("b")}]}}}}""",
        )
        val post = InnerTube.parseCommunity(root).posts.single()
        assertEquals(2, post.images.size)
        assertEquals(2f, post.imageRatio, 0.001f)
    }
}
