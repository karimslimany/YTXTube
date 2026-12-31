package com.tensei.ytxtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Arabic/Hebrew content must read RTL, English LTR, regardless of UI language. */
class ContentTextTest {

    @Test fun arabicIsRtl() {
        assertTrue(contentIsRtl("مرحبا بالعالم"))
        assertTrue(contentIsRtl("هذا فيديو رائع، شكرا لك!"))
    }

    @Test fun persianAndUrduAreRtl() {
        assertTrue(contentIsRtl("سلام دنیا"))
        assertTrue(contentIsRtl("یہ ایک اچھی ویڈیو ہے"))
    }

    @Test fun hebrewIsRtl() {
        assertTrue(contentIsRtl("שלום עולם"))
    }

    @Test fun englishIsLtr() {
        assertFalse(contentIsRtl("Hello world"))
        assertFalse(contentIsRtl("Great video, thanks!"))
    }

    @Test fun leadingNumberDoesNotDecide() {
        assertTrue(contentIsRtl("123 مرحبا"))
        assertFalse(contentIsRtl("123 hello"))
        assertTrue(contentIsRtl("0:00 المقدمة"))
    }

    @Test fun leadingUrlMentionHashtagDoNotDecide() {
        assertTrue(contentIsRtl("https://example.com شاهد هذا"))
        assertTrue(contentIsRtl("@someuser شكرا على الفيديو"))
        assertTrue(contentIsRtl("#trending فيديو جديد"))
        assertFalse(contentIsRtl("@someuser thanks for the video"))
    }

    @Test fun arabicHashtagDecides() {
        assertTrue(contentIsRtl("#عربي محتوى جديد"))
    }

    @Test fun leadingEmojiAndPunctuationDoNotDecide() {
        assertTrue(contentIsRtl("🔥🔥 رائع جدا"))
        assertFalse(contentIsRtl("🔥🔥 amazing"))
        assertTrue(contentIsRtl("... مرحبا"))
    }

    @Test fun mixedContentFollowsFirstStrong() {
        assertTrue(contentIsRtl("شاهدت فيديو عن Kotlin اليوم"))
        assertFalse(contentIsRtl("I watched a video about كوتلن today"))
    }

    @Test fun noStrongCharacterUsesFallback() {
        assertFalse(contentIsRtl("", fallbackRtl = false))
        assertTrue(contentIsRtl("", fallbackRtl = true))
        assertFalse(contentIsRtl("12345 !!!", fallbackRtl = false))
        assertTrue(contentIsRtl("🔥🔥🔥", fallbackRtl = true))
    }

    @Test fun paragraphsGetOwnDirections() {
        val text = "مرحبا بالعالم\n\nHello world\nشكرا لكم"
        val paragraphs = paragraphDirections(text)
        assertEquals(3, paragraphs.size)
        assertEquals(listOf(true, false, true), paragraphs.map { it.rtl })
        // Ranges are offsets into the original string.
        assertEquals("مرحبا بالعالم", text.substring(paragraphs[0].start, paragraphs[0].end))
        assertEquals("Hello world", text.substring(paragraphs[1].start, paragraphs[1].end))
        assertEquals("شكرا لكم", text.substring(paragraphs[2].start, paragraphs[2].end))
    }

    @Test fun uniformParagraphsNeedNoStyleOverrides() {
        // All-Arabic post: no ParagraphStyle at all, so paragraph and
        // blank-line spacing stays exactly as before per-paragraph bidi.
        val arabic = "الفقرة الأولى هنا\n\nالفقرة الثانية هنا\n\nالفقرة الثالثة"
        assertEquals(emptyList<ParagraphDirection>(), paragraphStyleOverrides(arabic, wholeRtl = true))
        val english = "First paragraph\n\nSecond paragraph"
        assertEquals(emptyList<ParagraphDirection>(), paragraphStyleOverrides(english, wholeRtl = false))
    }

    @Test fun onlyDifferingParagraphsGetStyleOverrides() {
        val text = "مرحبا بالعالم\n\nHello world\nشكرا لكم"
        val overrides = paragraphStyleOverrides(text, wholeRtl = true)
        assertEquals(1, overrides.size)
        assertFalse(overrides[0].rtl)
        assertEquals("Hello world", text.substring(overrides[0].start, overrides[0].end))
        // Mirror image: Arabic paragraph inside English content.
        val mirror = paragraphStyleOverrides("Hello world\nمرحبا بالعالم", wholeRtl = false)
        assertEquals(1, mirror.size)
        assertTrue(mirror[0].rtl)
    }

    @Test fun urlOnlyParagraphUsesFallback() {
        val paragraphs = paragraphDirections("وصف الفيديو\nhttps://example.com/watch", fallbackRtl = true)
        assertEquals(listOf(true, true), paragraphs.map { it.rtl })
    }
}
