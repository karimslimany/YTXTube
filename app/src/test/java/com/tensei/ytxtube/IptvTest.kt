package com.tensei.ytxtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IptvTest {

    private val sample = """
        #EXTM3U x-tvg-url="https://epg.example/guide.xml.gz"
        #EXTINF:-1 tvg-id="00sReplay.us@SD" tvg-logo="https://images.pluto.tv/logo.png" group-title="Movies",00s Replay
        https://jmp2.uk/plu-123.m3u8
        #EXTINF:-1 tvg-id="1HD.ru@HD" tvg-logo="https://i.imgur.com/4Ww7CsR.png" group-title="Music",1HD Music Television (1080p)
        http://176.118.197.101/1HD/index.m3u8
        #EXTINF:-1 group-title="Entertainment;Family;General",KZN TV
        https://cdn.example.com/kzn/playlist.m3u8
    """.trimIndent()

    @Test
    fun parsesAttrsGroupsAndLogos() {
        val channels = parseM3u(sample)
        assertEquals(3, channels.size)
        assertEquals("00s Replay", channels[0].name)
        assertEquals("00sReplay.us@SD", channels[0].tvgId)
        assertEquals("https://images.pluto.tv/logo.png", channels[0].logo)
        assertEquals("Movies", channels[0].group)
        assertEquals("jmp2.uk", channels[0].host)
        // http streams are kept (cleartext enabled for IPTV).
        assertEquals("http://176.118.197.101/1HD/index.m3u8", channels[1].url)
        // Multi-group: primary is the first segment, all are filterable.
        assertEquals("Entertainment", channels[2].group)
        assertEquals(listOf("Entertainment", "Family", "General"), channels[2].groups)
    }

    @Test
    fun nameWithCommaAndQuotedCommaAttr() {
        val text = """
            #EXTINF:-1 tvg-logo="https://x.example/a,b.png" group-title="News",Channel, With Comma
            https://x.example/live.m3u8
        """.trimIndent()
        val channels = parseM3u(text)
        assertEquals(1, channels.size)
        assertEquals("Channel, With Comma", channels[0].name)
        assertEquals("https://x.example/a,b.png", channels[0].logo)
    }

    @Test
    fun vlcOptHeadersAndExtGrp() {
        val text = """
            #EXTM3U
            #EXTINF:-1,Header Channel
            #EXTVLCOPT:http-user-agent=Mozilla/5.0 Custom
            #EXTVLCOPT:http-referrer=https://ref.example/
            https://x.example/live.m3u8
            #EXTGRP:Sports
            #EXTINF:-1,Grouped Channel
            https://y.example/live.m3u8
        """.trimIndent()
        val channels = parseM3u(text)
        assertEquals(2, channels.size)
        assertEquals("Mozilla/5.0 Custom", channels[0].userAgent)
        assertEquals("https://ref.example/", channels[0].referrer)
        assertEquals("Sports", channels[1].group)
    }

    @Test
    fun malformedDuplicatesAndNonHttpSkipped() {
        val text = """
            #EXTM3U
            #EXTINF:-1,Good
            https://x.example/live.m3u8
            #EXTINF:-1,Duplicate URL
            https://x.example/live.m3u8
            #EXTINF:-1,Rtmp
            rtmp://x.example/live
            #EXTINF:-1,No URL follows
            #EXTINF:-1,Also Good
            https://y.example/live.m3u8
            not a url at all
            https://bare.example/stream.m3u8
        """.trimIndent()
        val channels = parseM3u(text)
        assertEquals(listOf("Good", "Also Good", "bare.example"), channels.map { it.name })
    }

    @Test
    fun filterSearchGroupAndSort() {
        val channels = parseM3u(sample)
        assertEquals(listOf("Movies", "Music", "Entertainment", "Family", "General"), iptvGroups(channels))
        assertEquals(1, iptvFilter(channels, "kzn", null, false).size)
        assertEquals(1, iptvFilter(channels, "", "Family", false).size)
        assertEquals(0, iptvFilter(channels, "kzn", "Movies", false).size)
        val sorted = iptvFilter(channels, "", null, true).map { it.name }
        assertEquals(listOf("00s Replay", "1HD Music Television (1080p)", "KZN TV"), sorted)
    }

    @Test
    fun urlValidationAndChannelId() {
        assertTrue(iptvUrlValid("https://iptv-org.github.io/iptv/index.m3u"))
        assertTrue(iptvUrlValid("http://176.118.197.101/1HD/index.m3u8"))
        assertFalse(iptvUrlValid("ftp://x.example/list.m3u"))
        assertFalse(iptvUrlValid("example.com/list.m3u"))
        assertFalse(iptvUrlValid(""))
        val channel = parseM3u(sample)[0]
        val item = channel.toVideoItem()
        assertTrue(item.id.startsWith("iptv:"))
        assertEquals(channel.url, item.localUri)
        assertTrue(item.isLive)
        // Stable id across parses (zap/favourite identity).
        assertEquals(item.id, parseM3u(sample)[0].toVideoItem().id)
    }
}
