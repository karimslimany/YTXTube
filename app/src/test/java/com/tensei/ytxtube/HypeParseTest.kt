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

    // --- Send envelope (device 400 INVALID_ARGUMENT, 2027-01-01) ---

    private fun option(
        apiPath: String,
        body: String,
        endpointKey: String?,
        panel: Boolean = false,
    ) = HypeOption(
        label = "Hype", apiPath = apiPath, bodyJson = body,
        clickTracking = null, panel = panel, endpointKey = endpointKey,
    )

    @Test fun feedbackSendUsesFeedbackTokensArrayFirst() {
        val attempts = hypeSendAttempts(
            option("feedback", """{"feedbackToken":"tok123"}""", "feedbackEndpoint"),
        )
        assertEquals("feedbackTokens", attempts.first().first)
        assertEquals(
            "tok123",
            attempts.first().second.getJSONArray("feedbackTokens").getString(0),
        )
        // Verbatim stays available after an explicit 400 rejection.
        assertTrue(attempts.any { it.first == "verbatim" })
    }

    @Test fun performCommentActionSendUsesActionsArrayFirst() {
        val attempts = hypeSendAttempts(
            option(
                "comment/perform_comment_action",
                """{"action":"act123"}""",
                "performCommentActionEndpoint",
            ),
        )
        assertEquals("actions", attempts.first().first)
        assertEquals("act123", attempts.first().second.getJSONArray("actions").getString(0))
    }

    @Test fun likeSendRenamesStatusParamsAndDropsStatus() {
        val attempts = hypeSendAttempts(
            option(
                "like/like",
                """{"status":"LIKE","target":{"videoId":"abc12345678"},"likeParams":"lp"}""",
                "likeEndpoint",
            ),
        )
        val first = attempts.first().second
        assertEquals("lp", first.getString("params"))
        assertTrue(!first.has("status") && !first.has("likeParams"))
    }

    @Test fun browsePanelSendIsVerbatimFirst() {
        val attempts = hypeSendAttempts(
            option(
                "browse",
                """{"browseId":"FEhype_panel","params":"pp"}""",
                "browseEndpoint",
                panel = true,
            ),
        )
        assertEquals("verbatim", attempts.first().first)
        assertEquals("FEhype_panel", attempts.first().second.getString("browseId"))
    }

    @Test fun unknownEndpointTriesVerbatimStrippedThenWrapped() {
        val attempts = hypeSendAttempts(
            option(
                "hype/send",
                """{"params":"p","modal":{"x":1},"clickTrackingParams":"ct"}""",
                "hypeEndpoint",
            ),
        )
        assertEquals(listOf("verbatim", "stripped", "wrapped"), attempts.map { it.first })
        assertTrue(!attempts[1].second.has("modal"))
        assertTrue(attempts[2].second.has("hypeEndpoint"))
    }

    @Test fun modalSiblingNeverCapturedAsSendBody() {
        // A command carrying both browseEndpoint and a client-only
        // modalEndpoint must capture the browse body, not {modal:...}.
        val next = nextWithMenu(
            """{"items":[{"menuServiceItemRenderer":{
              "text":{"runs":[{"text":"Hype"}]},
              "icon":{"iconType":"HYPE"},
              "serviceEndpoint":{"clickTrackingParams":"ctHype",
                "commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/browse"}},
                "modalEndpoint":{"modal":{"modalWithTitleAndButtonRenderer":{}}},
                "browseEndpoint":{"browseId":"FEhype_panel","params":"pp"}}}
            }]}""",
        )
        val opt = parseHypeOffer(next)!!.options.single()
        assertEquals("browse", opt.apiPath)
        assertEquals("browseEndpoint", opt.endpointKey)
        assertEquals("FEhype_panel", JSONObject(opt.bodyJson).getString("browseId"))
    }

    // --- PDG buy flow (device diag 2027-01-01, 2.3.6.111) ---
    // Captured command: apiUrl pdg/get_pdg_buy_flow, body
    // {getPdgBuyFlowCommand:{params:...}}, verbatim -> 400.

    @Test fun pdgSendUnwrapsParamsFirstVerbatimLast() {
        val attempts = hypeSendAttempts(
            option(
                "pdg/get_pdg_buy_flow",
                """{"getPdgBuyFlowCommand":{"params":"pdgParams123"}}""",
                null,
            ),
        )
        assertEquals("pdgParams", attempts.first().first)
        assertEquals("pdgParams123", attempts.first().second.getString("params"))
        assertEquals(1, attempts.first().second.length())
        // pdgUnwrapped would be the identical {params} body here, so dedup
        // drops it: no shape is ever sent twice.
        assertEquals(2, attempts.size)
        assertEquals(attempts.size, attempts.map { it.second.toString() }.distinct().size)
        // The wrapper that already answered 400 stays only as last resort.
        assertEquals("verbatim", attempts.last().first)
        assertTrue(attempts.last().second.has("getPdgBuyFlowCommand"))
        // With extra inner fields the unwrapped shape is distinct and second.
        val wider = hypeSendAttempts(
            option(
                "pdg/get_pdg_buy_flow",
                """{"getPdgBuyFlowCommand":{"params":"pdgParams123","extra":1}}""",
                null,
            ),
        )
        assertEquals("pdgParams", wider.first().first)
        assertEquals("pdgUnwrapped", wider[1].first)
        assertEquals("verbatim", wider.last().first)
    }

    @Test fun pdgAwardMessageParsedFromBuyFlowResponse() {
        val resp = JSONObject(
            """{"actions":[{"openPopupAction":{"popup":{
              "hypeBuyFlowViewModel":{
                "title":{"content":"You hyped this video"},
                "subtitle":{"content":"+2,000 hype points"}},
              "hypeBuyFlowFooterViewModel":{
                "belowButtonText":{"content":"2 free hypes left this week"}}}}}]}""",
        )
        val msg = hypeAwardMessage(resp)!!
        assertTrue(msg.contains("+2,000 hype points"))
        assertTrue(msg.contains("2 free hypes left"))
        assertNull(hypeAwardMessage(JSONObject("""{"responseContext":{}}""")))
    }

    @Test fun paidPanelOptionsNeverBecomeSendCandidates() {
        // Paid-only panel: no send option at all (nothing is sent).
        val paidOnly = JSONObject(
            """{"contents":[
              {"buttonViewModel":{"title":"Buy 500 Jewels","onTap":{"innertubeCommand":{
                "commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/pdg/buy"}},
                "getPdgBuyFlowCommand":{"params":"paid"}}}}},
              {"buttonViewModel":{"title":"Hype with Jewels $4.99","onTap":{"innertubeCommand":{
                "commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/pdg/buy"}},
                "getPdgBuyFlowCommand":{"params":"paid2"}}}}}
            ]}""",
        )
        assertTrue(
            hypePanelOptions(paidOnly, "WEB", HypeAuthMode.Signed).isEmpty(),
        )
        assertTrue(hypeIsPaidLabel("Buy Jewels"))
        assertTrue(!hypeIsPaidLabel("Hype"))
        assertTrue(!hypeIsPaidLabel("Hype 2K points"))
    }

    @Test fun freePanelOptionKeptPaidIgnored() {
        val panel = JSONObject(
            """{"contents":[
              {"buttonViewModel":{"title":"Hype for free","onTap":{"innertubeCommand":{
                "commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/pdg/get_pdg_buy_flow"}},
                "getPdgBuyFlowCommand":{"params":"freeParams"}}}}},
              {"buttonViewModel":{"title":"Buy Jewels","onTap":{"innertubeCommand":{
                "commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/pdg/buy"}},
                "getPdgBuyFlowCommand":{"params":"paidParams"}}}}}
            ]}""",
        )
        val options = hypePanelOptions(panel, "WEB", HypeAuthMode.Signed)
        assertTrue(options.isNotEmpty())
        assertTrue(options.none { hypeIsPaidLabel(it.label) })
        assertTrue(options.any { it.bodyJson.contains("freeParams") })
    }

    @Test fun onlyExplicit400InvalidArgumentAllowsNextShape() {
        // Typed HTTP 400 + INVALID_ARGUMENT: the one advance signal.
        assertTrue(
            isHypeInvalidArgument(
                InnerTubeHttpException(
                    400,
                    "YouTube 400: 400: INVALID_ARGUMENT: Request contains an invalid argument.",
                ),
            ),
        )
        // Message text alone never advances: a 200 error payload or a
        // 500 body quoting "400 INVALID_ARGUMENT" is not a rejection
        // the server provably did not apply.
        assertTrue(
            !isHypeInvalidArgument(
                java.io.IOException("400: INVALID_ARGUMENT: Request contains an invalid argument."),
            ),
        )
        assertTrue(
            !isHypeInvalidArgument(
                InnerTubeHttpException(500, "YouTube 500: 400: INVALID_ARGUMENT"),
            ),
        )
        assertTrue(!isHypeInvalidArgument(InnerTubeHttpException(400, "YouTube returned 400")))
        assertTrue(!isHypeInvalidArgument(java.io.IOException("timeout")))
    }

    // --- Free-only guard: paid wording in ANY label field ---

    @Test fun paidSubtitleRejectsHypeTitleOption() {
        // Title says Hype, subtitle says paid: never a sendable option.
        val next = nextWithMenu(
            """{"items":[{"listItemViewModel":{
              "title":{"content":"Hype"},
              "subtitle":{"content":"Buy Jewels to hype this video"},
              "rendererContext":{"commandContext":{"onTap":{"innertubeCommand":{
                "commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/pdg/get_pdg_buy_flow"}},
                "getPdgBuyFlowCommand":{"params":"paidParams"}}}}}}
            }}]}""",
        )
        assertNull(parseHypeOffer(next))
    }

    @Test fun paidPriceInTooltipRejectsHypeOption() {
        val next = nextWithMenu(
            """{"items":[{"buttonViewModel":{
              "title":"Hype","tooltip":"Hype for $4.99",
              "onTap":{"innertubeCommand":{
                "commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/pdg/get_pdg_buy_flow"}},
                "getPdgBuyFlowCommand":{"params":"paidParams"}}}}
            }}]}""",
        )
        assertNull(parseHypeOffer(next))
    }

    @Test fun paidInnerButtonInsideHypeCardNotCaptured() {
        // The card is hype-labelled, so descendants were captured via
        // inHype: the paid inner button must still be rejected, while
        // the free one next to it is kept.
        val next = nextWithMenu(
            """{"items":[{"menuServiceItemRenderer":{
              "text":{"runs":[{"text":"Hype"}]},
              "serviceEndpoint":{"openPopupAction":{"popup":{"confirmDialogRenderer":{
                "confirmButton":{"buttonRenderer":{
                  "text":{"runs":[{"text":"Hype 2K points"}]},
                  "serviceEndpoint":{
                    "commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/hype/send"}},
                    "hypeEndpoint":{"params":"freeParams"}}}},
                "cancelButton":{"buttonRenderer":{
                  "text":{"runs":[{"text":"Buy Jewels"}]},
                  "serviceEndpoint":{
                    "commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/pdg/buy"}},
                    "getPdgBuyFlowCommand":{"params":"paidParams"}}}}
              }}}}
            }}]}""",
        )
        val offer = parseHypeOffer(next)!!
        assertEquals(1, offer.options.size)
        assertTrue(offer.options.single().bodyJson.contains("freeParams"))
        assertTrue(offer.options.none { hypeIsPaidLabel(it.label) })
    }

    @Test fun paidAncestorCardRejectsHypeButton() {
        val panel = JSONObject(
            """{"contents":[{"cardViewModel":{
              "title":"Super Thanks","subtitle":"Purchase to support the creator",
              "buttons":[{"buttonViewModel":{"title":"Hype for free","onTap":{"innertubeCommand":{
                "commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/pdg/get_pdg_buy_flow"}},
                "getPdgBuyFlowCommand":{"params":"nestedParams"}}}}}}]
            }}]}""",
        )
        assertTrue(hypePanelOptions(panel, "WEB", HypeAuthMode.Signed).isEmpty())
    }

    @Test fun panelPaidSubtitleButtonNotSendCandidate() {
        val panel = JSONObject(
            """{"contents":[
              {"listItemViewModel":{
                "title":{"content":"Hype"},
                "subtitle":{"content":"$4.99 via Jewels"},
                "rendererContext":{"commandContext":{"onTap":{"innertubeCommand":{
                  "commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/pdg/get_pdg_buy_flow"}},
                  "getPdgBuyFlowCommand":{"params":"paidParams"}}}}}}}}
            ]}""",
        )
        assertTrue(hypePanelOptions(panel, "WEB", HypeAuthMode.Signed).isEmpty())
    }

    @Test fun panelSingleGenericCandidateNotSent() {
        // Lone "Confirm" command: not provably the free hype.
        val panel = JSONObject(
            """{"contents":[
              {"buttonViewModel":{"title":"Confirm","onTap":{"innertubeCommand":{
                "commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/pdg/get_pdg_buy_flow"}},
                "getPdgBuyFlowCommand":{"params":"genericParams"}}}}}}
            ]}""",
        )
        assertTrue(hypePanelOptions(panel, "WEB", HypeAuthMode.Signed).isEmpty())
    }

    @Test fun panelSingleFreeCandidateKept() {
        val panel = JSONObject(
            """{"contents":[
              {"buttonViewModel":{"title":"Free","onTap":{"innertubeCommand":{
                "commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/pdg/get_pdg_buy_flow"}},
                "getPdgBuyFlowCommand":{"params":"freeParams"}}}}}}
            ]}""",
        )
        val options = hypePanelOptions(panel, "WEB", HypeAuthMode.Signed)
        assertEquals(1, options.size)
        assertTrue(options.single().bodyJson.contains("freeParams"))
    }

    @Test fun hypeApiPathAllowlist() {
        assertTrue(hypeApiPathAllowed("pdg/get_pdg_buy_flow"))
        assertTrue(hypeApiPathAllowed("browse"))
        assertTrue(hypeApiPathAllowed("comment/perform_comment_action"))
        assertTrue(!hypeApiPathAllowed("../account/delete"))
        assertTrue(!hypeApiPathAllowed("pdg/get-pdg"))
        assertTrue(!hypeApiPathAllowed("PDG/buy"))
        assertTrue(!hypeApiPathAllowed("pdg//buy"))
        assertTrue(!hypeApiPathAllowed("pdg/buy?x=1"))
        assertTrue(!hypeApiPathAllowed(""))
        assertTrue(!hypeApiPathAllowed("/pdg/buy"))
    }

    @Test fun nonAllowlistedApiUrlNotCaptured() {
        val next = nextWithMenu(
            """{"items":[{"menuServiceItemRenderer":{
              "text":{"runs":[{"text":"Hype"}]},
              "serviceEndpoint":{
                "commandMetadata":{"webCommandMetadata":{"sendPost":true,"apiUrl":"/youtubei/v1/pdg/get-pdg-buy-flow"}},
                "getPdgBuyFlowCommand":{"params":"p"}}}
            }}]}""",
        )
        assertNull(parseHypeOffer(next))
    }

    @Test fun confirmationNeedsAwardMarker() {
        // Generic toast: not a confirmation.
        assertNull(
            hypeConfirmationMessage(
                JSONObject(
                    """{"actions":[{"showToastAction":{"toast":{"toastRenderer":{
                      "text":{"runs":[{"text":"Done"}]}}}}}}]}""",
                ),
            ),
        )
        // Purchase thanks: not a free-hype confirmation either.
        assertNull(
            hypeConfirmationMessage(
                JSONObject(
                    """{"actions":[{"showToastAction":{"toast":{"toastRenderer":{
                      "text":{"runs":[{"text":"Thanks for your purchase"}]}}}}}}]}""",
                ),
            ),
        )
        // Award wording counts.
        val msg = hypeConfirmationMessage(
            JSONObject(
                """{"actions":[{"showToastAction":{"toast":{"toastRenderer":{
                  "text":{"runs":[{"text":"150 points were added to the video"}]}}}}}}]}""",
            ),
        )
        assertTrue(msg!!.contains("150 points"))
    }
}
