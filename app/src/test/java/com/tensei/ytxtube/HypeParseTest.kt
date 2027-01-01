package com.tensei.ytxtube

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hype is server-offered only: anonymous /next responses (probed live
 * 2027-01-01, WEB+ANDROID leaderboard videos) carry hype points/badges
 * but no button, so parsing must return null there and only surface a
 * button when the signed-in response carries a real innertubeCommand
 * (apiUrl + endpoint body, the shape the like button uses).
 */
class HypeParseTest {

    private fun nextWithMenu(menu: String, extra: String = "") = JSONObject(
        """
        {"contents":{"twoColumnWatchNextResults":{"results":{"results":{"contents":[
          {"videoPrimaryInfoRenderer":{"videoActions":{"menuRenderer":$menu}}}
        ]}}}}$extra}
        """.trimIndent(),
    )

    @Test fun anonymousShapeHasNoHype() {
        // Like/share/save only, plus a "#1 hyped" badge elsewhere.
        val next = nextWithMenu(
            """{"topLevelButtons":[
              {"buttonViewModel":{"iconName":"SHARE","title":"Share","onTap":{"innertubeCommand":{
                "commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/share/get_share_panel"}},
                "shareEndpoint":{"serializedShareEntity":"x"}}}}}
            ],"flexibleItems":[]}""",
            extra = ""","frameworkUpdates":{"entityBatchUpdate":{"mutations":[
              {"payload":{"hypePointsEntity":{"compactRollToNumber":{"text":"8.5M"}}}}]}}""",
        )
        assertNull(parseHypeOffer(next))
    }

    @Test fun directHypeButtonCapturedVerbatim() {
        val next = nextWithMenu(
            """{"topLevelButtons":[],"flexibleItems":[
              {"menuFlexibleItemRenderer":{"menuItem":{"buttonViewModel":{
                "iconName":"HYPE","title":"Hype",
                "onTap":{"serialCommand":{"commands":[
                  {"logGestureCommand":{"trackingParams":"log"}},
                  {"innertubeCommand":{
                    "clickTrackingParams":"ct123",
                    "commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/hype/send"}},
                    "hypeEndpoint":{"target":{"videoId":"abc12345678"},"params":"Cg0K"}}}
                ]}}}}}}
            ]}""",
            extra = ""","frameworkUpdates":{"entityBatchUpdate":{"mutations":[
              {"payload":{"hypePointsEntity":{"compactRollToNumber":{"text":"8.5M"}}}}]}}""",
        )
        val offer = parseHypeOffer(next)!!
        assertEquals("8.5M", offer.pointsLabel)
        assertEquals(1, offer.options.size)
        val opt = offer.options.single()
        assertEquals("Hype", opt.label)
        assertEquals("hype/send", opt.apiPath)
        assertEquals("ct123", opt.clickTracking)
        val body = JSONObject(opt.bodyJson)
        assertEquals("abc12345678", body.getJSONObject("target").getString("videoId"))
        assertEquals("Cg0K", body.getString("params"))
    }

    @Test fun popupCardOptionsCapturedWithLabels() {
        val next = nextWithMenu(
            """{"items":[
              {"menuServiceItemRenderer":{
                "text":{"runs":[{"text":"Hype"}]},
                "icon":{"iconType":"HYPE"},
                "serviceEndpoint":{"openPopupAction":{"popup":{"confirmDialogRenderer":{
                  "confirmButton":{"buttonRenderer":{
                    "text":{"runs":[{"text":"Hype 2K points"}]},
                    "serviceEndpoint":{
                      "clickTrackingParams":"ct9",
                      "commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/hype/send"}},
                      "hypeEndpoint":{"target":{"videoId":"abc12345678"},"params":"p9"}}}}
                }}}}}
              }
            ]}""",
        )
        val offer = parseHypeOffer(next)!!
        assertEquals(1, offer.options.size)
        assertEquals("Hype 2K points", offer.options.single().label)
        assertEquals("hype/send", offer.options.single().apiPath)
        assertTrue(JSONObject(offer.options.single().bodyJson).getString("params") == "p9")
    }

    @Test fun overflowMenuItemOutsidePrimaryInfoCaptured() {
        // Official Android app shape (device-verified 2027-01-01): Hype
        // sits in the overflow (...) sheet with subtitle "Boost this
        // rising creator's videos", outside videoPrimaryInfoRenderer.
        val next = JSONObject(
            """
            {"contents":{"slimVideoMetadataRenderer":{"menu":{"menuRenderer":{"items":[
              {"menuServiceItemRenderer":{"text":{"runs":[{"text":"Download"}]},
                "serviceEndpoint":{"commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/offline/video_formats"}},
                  "offlineVideoEndpoint":{"videoId":"abc12345678"}}}},
              {"listItemViewModel":{"title":{"content":"Hype"},
                "subtitle":{"content":"Boost this rising creator's videos"},
                "rendererContext":{"commandContext":{"onTap":{"innertubeCommand":{
                  "clickTrackingParams":"ctMenu",
                  "commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/hype/send"}},
                  "hypeEndpoint":{"target":{"videoId":"abc12345678"},"params":"pm"}}}}}}}
            ]}}}}}
            """.trimIndent(),
        )
        val offer = parseHypeOffer(next, clientName = "ANDROID")!!
        assertEquals(1, offer.options.size)
        assertEquals("Hype", offer.options.single().label)
        assertEquals("hype/send", offer.options.single().apiPath)
        assertEquals("ANDROID", offer.options.single().clientName)
        assertEquals("ctMenu", offer.options.single().clickTracking)
    }

    @Test fun longTitleContainingHypeIsNotAButton() {
        val next = nextWithMenu(
            """{"items":[{"menuServiceItemRenderer":{
              "text":{"runs":[{"text":"This hype train video explains everything about hype"}]},
              "serviceEndpoint":{"commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/like/like"}},
                "likeEndpoint":{"target":{"videoId":"abc12345678"}}}}}]}""",
        )
        assertNull(parseHypeOffer(next))
    }

    @Test fun leaderboardBadgeIsNotAButton() {
        val next = nextWithMenu(
            """{"topLevelButtons":[
              {"buttonViewModel":{"title":"#1 hyped","onTap":{"innertubeCommand":{
                "commandMetadata":{"webCommandMetadata":{"apiUrl":"/youtubei/v1/browse"}},
                "browseEndpoint":{"browseId":"FEhype_leaderboard"}}}}}
            ]}""",
        )
        assertNull(parseHypeOffer(next))
    }

    @Test fun localizedTitleDoesNotHideHypeIcon() {
        // 2.3.6.106: first-label-only check hid iconName HYPE behind a
        // localized title.
        val next = nextWithMenu(
            """{"items":[{"listItemViewModel":{
              "title":{"content":"تعزيز"},
              "subtitle":{"content":"Boost this rising creator's videos"},
              "rendererContext":{"commandContext":{"onTap":{"innertubeCommand":{
                "commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/hype/send"}},
                "hypeEndpoint":{"target":{"videoId":"abc12345678"},"params":"pl"}}}}}
            }}]}""",
        )
        val offer = parseHypeOffer(next, clientName = "MWEB")!!
        assertEquals("hype/send", offer.options.single().apiPath)
        assertEquals("MWEB", offer.options.single().clientName)
    }

    @Test fun diagSummaryListsMenuAndHypeKeysWithoutParams() {
        val next = JSONObject(
            """{"contents":{"slimVideoMetadataRenderer":{"menu":{"menuRenderer":{"items":[
              {"menuServiceItemRenderer":{"text":{"runs":[{"text":"Save"}]},
                "serviceEndpoint":{"commandMetadata":{"webCommandMetadata":{"apiUrl":"/youtubei/v1/browse"}},
                  "browseEndpoint":{"browseId":"SECRETID"}}}},
              {"menuServiceItemRenderer":{"text":{"runs":[{"text":"Report"}]}}}
            ]}}}},
            "frameworkUpdates":{"entityBatchUpdate":{"mutations":[
              {"payload":{"hypePointsEntity":{"compactRollToNumber":{"text":"8.5M"}}}}]}}}""",
        )
        val diag = hypeDiagSummary("ANDROID", next)
        assertTrue(diag.startsWith("ANDROID:points,menu["))
        assertTrue(diag.contains("Save"))
        assertTrue(diag.contains("Report"))
        assertTrue(diag.contains("hypeKeys[-]"))
        assertTrue(!diag.contains("SECRETID"))
        assertTrue(!diag.contains("8.5M"))
    }

    @Test fun diagSummaryShowsRejectedHypeNodeKeys() {
        // Hype-labelled node whose command has no apiUrl: parser rejects
        // it, diagnostic must name its endpoint key for the screenshot.
        val next = nextWithMenu(
            """{"items":[{"menuServiceItemRenderer":{
              "text":{"runs":[{"text":"Hype"}]},
              "serviceEndpoint":{"hypeEndpoint":{"params":"SECRETPARAM"}}
            }}]}""",
        )
        assertNull(parseHypeOffer(next))
        val diag = hypeDiagSummary("WEB", next)
        assertTrue(diag.contains("hypeEndpoint"))
        assertTrue(!diag.contains("SECRETPARAM"))
    }

    @Test fun androidHeadersHaveNoWebCorsAndCarryApiFormat() {
        // Device diag 2.3.6.106: ANDROID/IOS signed-in answered 400 with
        // Origin/Referer + SAPISIDHASH; anonymous app shape answers 200.
        val signed = hypeClientHeaders(
            "ANDROID", "21.47.483", "3",
            "com.google.android.youtube/21.47.483 (Linux; U; Android 15) gzip",
            HypeAuthMode.Signed,
        )
        assertEquals("3", signed["X-Youtube-Client-Name"])
        assertEquals("21.47.483", signed["X-Youtube-Client-Version"])
        assertEquals("2", signed["X-Goog-Api-Format-Version"])
        assertNull(signed["Origin"])
        assertNull(signed["Referer"])
        assertNull(signed["X-Origin"])
        assertTrue(signed.containsKey("Authorization"))
        assertTrue(signed.containsKey("Cookie"))
    }

    @Test fun cookiesOnlyAndAnonymousDropAuthorization() {
        val nc = hypeClientHeaders("ANDROID", "21.47.483", "3", "ua", HypeAuthMode.CookiesOnly)
        assertNull(nc["Authorization"])
        assertTrue(nc.containsKey("Cookie"))
        val anon = hypeClientHeaders("IOS", "21.47.6", "5", "ua", HypeAuthMode.Anonymous)
        assertNull(anon["Authorization"])
        assertNull(anon["Cookie"])
        assertEquals("5", anon["X-Youtube-Client-Name"])
        assertNull(anon["Origin"])
    }

    @Test fun mwebKeepsWebHeaders() {
        val mweb = hypeClientHeaders("MWEB", null, "2", "ua", HypeAuthMode.Signed)
        assertEquals("https://www.youtube.com", mweb["Origin"])
        assertNull(mweb["X-Goog-Api-Format-Version"])
        assertTrue(mweb.containsKey("Authorization"))
    }

    @Test fun webMenuServiceEndpointPanelCapturedThanksReportIgnored() {
        // Device diag 2.3.6.107: signed-in WEB menu offers Hype as a
        // menuServiceItemRenderer with only serviceEndpoint; the old
        // capture rejected browse panel paths so no button appeared.
        val next = nextWithMenu(
            """{"items":[
              {"menuServiceItemRenderer":{"text":{"runs":[{"text":"Save"}]},
                "serviceEndpoint":{"commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/browse"}},
                  "browseEndpoint":{"browseId":"FEplaylist_aggregation"}}}},
              {"menuServiceItemRenderer":{"text":{"runs":[{"text":"Hype"}]},
                "icon":{"iconType":"HYPE"},
                "serviceEndpoint":{"clickTrackingParams":"ctHype",
                  "commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/browse"}},
                  "browseEndpoint":{"browseId":"FEhype_panel","params":"panelParams"}}}},
              {"menuServiceItemRenderer":{"text":{"runs":[{"text":"Thanks"}]},
                "serviceEndpoint":{"commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/browse"}},
                  "browseEndpoint":{"browseId":"FEthanks"}}}},
              {"menuServiceItemRenderer":{"text":{"runs":[{"text":"Report"}]},
                "serviceEndpoint":{"commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/feedback"}},
                  "feedbackEndpoint":{"feedbackToken":"tok"}}}}
            ]}""",
        )
        val offer = parseHypeOffer(next)!!
        assertEquals(1, offer.options.size)
        val opt = offer.options.single()
        assertEquals("Hype", opt.label)
        assertEquals("browse", opt.apiPath)
        assertTrue(opt.panel)
        assertEquals("ctHype", opt.clickTracking)
        assertEquals("FEhype_panel", JSONObject(opt.bodyJson).getString("browseId"))
    }

    @Test fun bareServiceEndpointFeedbackCapturedWithoutCommandMetadata() {
        val next = nextWithMenu(
            """{"items":[{"menuServiceItemRenderer":{
              "text":{"runs":[{"text":"Hype"}]},
              "serviceEndpoint":{"feedbackEndpoint":{"feedbackToken":"tok123"}}
            }}]}""",
        )
        val opt = parseHypeOffer(next)!!.options.single()
        assertEquals("feedback", opt.apiPath)
        assertTrue(!opt.panel)
        assertEquals("tok123", JSONObject(opt.bodyJson).getString("feedbackToken"))
    }

    @Test fun apiUrlWithNonEndpointBodyCapturedVerbatim() {
        val next = nextWithMenu(
            """{"items":[{"menuServiceItemRenderer":{
              "text":{"runs":[{"text":"Hype"}]},
              "serviceEndpoint":{
                "commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/hype/send"}},
                "params":"verbatimParams"}
            }}]}""",
        )
        val opt = parseHypeOffer(next)!!.options.single()
        assertEquals("hype/send", opt.apiPath)
        assertEquals("verbatimParams", JSONObject(opt.bodyJson).getString("params"))
    }

    @Test fun panelResponseSendOptionCapturedCancelIgnored() {
        val panel = JSONObject(
            """{"contents":{"panel":{"buttons":[
              {"buttonRenderer":{"text":{"runs":[{"text":"Cancel"}]},
                "serviceEndpoint":{"commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/feedback"}},
                  "feedbackEndpoint":{"feedbackToken":"cancelTok"}}}},
              {"buttonRenderer":{"text":{"runs":[{"text":"Hype 2K points"}]},
                "serviceEndpoint":{"commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/hype/send"}},
                  "hypeEndpoint":{"params":"sendParams"}}}}
            ]}}}""",
        )
        val options = hypePanelOptions(panel, "WEB", HypeAuthMode.Signed)
        assertEquals(1, options.size)
        assertEquals("hype/send", options.single().apiPath)
        assertEquals("sendParams", JSONObject(options.single().bodyJson).getString("params"))
    }

    @Test fun offerRemembersAuthModeForSend() {
        val next = nextWithMenu(
            """{"items":[{"menuServiceItemRenderer":{
              "text":{"runs":[{"text":"Hype"}]},
              "serviceEndpoint":{"commandMetadata":{"webCommandMetadata":{
                "sendPost":true,"apiUrl":"/youtubei/v1/hype/hype"}},
                "hypeEndpoint":{"params":"p"}}
            }}]}""",
        )
        val offer = parseHypeOffer(next, clientName = "ANDROID", authMode = HypeAuthMode.CookiesOnly)
        assertEquals("ANDROID", offer!!.options.single().clientName)
        assertEquals("CookiesOnly", offer.options.single().authMode)
    }
}
