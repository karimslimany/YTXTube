package com.tensei.ytxtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerFallbackParseTest {

    @Test fun balancedEndFindsWholeNestedObject() {
        val text = """{"a":{"b":1},"c":[1,{"d":2}]};var x=1;"""
        assertEquals(text.indexOf(';'), balancedJsonObjectEnd(text, 0))
    }

    @Test fun balancedEndIgnoresBracesInStrings() {
        // The old non-greedy regex stopped at the first `});`, which occurs
        // inside this string value and inside the nested object.
        val text = """{"title":"a }); b { c","nested":{"x":1}};rest"""
        assertEquals(text.indexOf(";rest"), balancedJsonObjectEnd(text, 0))
    }

    @Test fun balancedEndHandlesEscapedQuotes() {
        val text = """{"title":"quote \" } still string","a":1}"""
        assertEquals(text.length, balancedJsonObjectEnd(text, 0))
    }

    @Test fun balancedEndRejectsNonObjectAndUnbalanced() {
        assertEquals(-1, balancedJsonObjectEnd("[]", 0))
        assertEquals(-1, balancedJsonObjectEnd("", 0))
        assertEquals(-1, balancedJsonObjectEnd("""{"a":{"b":1}""", 0))
        assertEquals(-1, balancedJsonObjectEnd("""{"a":"unterminated}""", 0))
    }

    @Test fun replaceSwapsWholeObjectAndKeepsRestOfPage() {
        val html = """<script>var ytInitialPlayerResponse = {"playabilityStatus":{"status":"LOGIN_REQUIRED"},"s":"});"};var ytInitialData = {"keep":true};</script>"""
        val replaced = replaceInitialPlayerResponse(html, """{"ok":1}""")
        assertEquals(
            """<script>var ytInitialPlayerResponse = {"ok":1};var ytInitialData = {"keep":true};</script>""",
            replaced,
        )
    }

    @Test fun replaceHandlesWindowAssignments() {
        assertEquals(
            """var ytInitialPlayerResponse = {"ok":1};tail""",
            replaceInitialPlayerResponse("""window["ytInitialPlayerResponse"] = {"a":{"b":2}};tail""", """{"ok":1}"""),
        )
        assertEquals(
            """var ytInitialPlayerResponse = {"ok":1};tail""",
            replaceInitialPlayerResponse("""window.ytInitialPlayerResponse = {"a":1};tail""", """{"ok":1}"""),
        )
    }

    @Test fun replaceReturnsNullWithoutAssignmentOrBalancedObject() {
        assertNull(replaceInitialPlayerResponse("<html>no player response</html>", "{}"))
        assertNull(replaceInitialPlayerResponse("""var ytInitialPlayerResponse = {"a":1;""", "{}"))
        assertNull(replaceInitialPlayerResponse("var ytInitialPlayerResponse = null;", "{}"))
    }
}
