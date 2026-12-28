package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ghost.GhostModeController
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

internal const val LINK_FIXTURE_SITE = "Пример источника"
internal const val LINK_FIXTURE_TITLE = "Как работает графика"
internal const val LINK_FIXTURE_DESCRIPTION = "Материал о кадре, пикселях и вершинах"
internal const val LINK_FIXTURE_ADDRESS = "https://www.example.invalid/hidden-route?token=not-for-ui"

internal fun linkFixtureContent(
    body: JsonObject = tdFormattedText("Смотри материал"),
    url: String = LINK_FIXTURE_ADDRESS,
    site: String = LINK_FIXTURE_SITE,
    title: String = LINK_FIXTURE_TITLE,
    description: JsonObject = tdFormattedText(LINK_FIXTURE_DESCRIPTION),
): JsonObject = buildJsonObject {
    put("@type", "messageText")
    put("text", body)
    put("link_preview", buildJsonObject {
        put("@type", "linkPreview")
        put("url", url)
        put("display_url", "must-not-render.invalid/display-url")
        put("site_name", site)
        put("title", title)
        put("description", description)
        put("type", buildJsonObject {
            put("@type", "linkPreviewTypeArticle")
            // A real native thumbnail exists but this slice must not lease it.
            put("photo", tdPhotoMessageJson(1, 42, fileId = 612)
                .getValue("content").jsonObject.getValue("photo"))
        })
    })
}

class TimelineLinkPreviewNativeTest {
    @Test fun onlyOrdinaryExactMessagesExposeBoundedReadOnlyMetadata() = runTest {
        withContext(Dispatchers.Default) { withTimeout(25_000) {
            val hidden = "Hidden text"
            val spoiler = formattingTextContent(hidden, listOf(formattingEntity(0, hidden.length, "textEntityTypeSpoiler")))
                .getValue("text").jsonObject
            val ordinary = tdMessageBase(100, 42, linkFixtureContent())
            val outgoing = tdMessageBase(101, 42, linkFixtureContent(site = "", title = "\u202e" + "Ж".repeat(220),
                description = tdFormattedText("д".repeat(530))), outgoing = true)
            val native = EngineTdFixture().apply {
                chatHistories[42] = mutableListOf(ordinary, outgoing,
                    tdMessageBase(102, 42, linkFixtureContent(body = spoiler)),
                    tdMessageBase(103, 42, linkFixtureContent(description = spoiler)),
                    tdMessageBase(104, 42, linkFixtureContent(url = "file:///private/album")),
                    JsonObject(tdMessageBase(105, 42, linkFixtureContent()) + ("can_be_saved" to JsonPrimitive(false))),
                    JsonObject(tdMessageBase(106, 42, linkFixtureContent()) + ("auto_delete_in" to JsonPrimitive(1.0))),
                    JsonObject(tdMessageBase(107, 42, linkFixtureContent()) + ("self_destruct_in" to JsonPrimitive(1.0))),
                    tdMessageBase(108, 42, tdTextContent("https://no-native-preview.invalid/")),
                    tdMessageBase(109, 43, linkFixtureContent()), // wrong native chat id in this page
                    tdMessageBase(110, 42, JsonObject(linkFixtureContent() + ("link_preview_options" to buildJsonObject {
                        put("@type", "linkPreviewOptions"); put("is_disabled", true)
                    }))),
                    JsonObject(tdMessageBase(111, 42, linkFixtureContent()) + ("receiver_id" to buildJsonObject {
                        put("@type", "messageSenderUser"); put("user_id", 99L)
                    })),
                )
                for (id in 43L..45L) chatHistories[id] = mutableListOf(tdMessageBase(100, id, linkFixtureContent()))
                chatProtected += 43L
                chatSecret += 44L
                chatAutoDelete[45] = 60
            }
            val gateway = TdGateway("fixture-link-preview-native", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                gateway.verifiedDocumentOwner.first { it == 99L }
                val rows = gateway.history(42).associateBy { it.id }
                val row = rows.getValue(100L)
                val approved = assertNotNull(gateway.visibleTimelineLinkPreview(42, row))
                assertEquals(LINK_FIXTURE_SITE, approved.site)
                assertEquals(LINK_FIXTURE_TITLE, approved.title)
                assertEquals(LINK_FIXTURE_DESCRIPTION, approved.description)
                assertNull(row.media)
                assertFalse(row.toString().contains(LINK_FIXTURE_ADDRESS))
                assertFalse(row.toString().contains(LINK_FIXTURE_DESCRIPTION))
                assertNull(gateway.visibleTimelineLinkPreview(43, row))
                assertNull(gateway.visibleTimelineLinkPreview(42, row.copy(id = 102)))
                val outgoingMetadata = assertNotNull(gateway.visibleTimelineLinkPreview(42, rows.getValue(101L)))
                assertTrue(rows.getValue(101L).outgoing)
                assertEquals("example.invalid", outgoingMetadata.site)
                assertEquals("Ж".repeat(200), outgoingMetadata.title)
                assertEquals("д".repeat(480), outgoingMetadata.description)
                for (id in 102L..111L) assertNull(rows.getValue(id).linkPreview, "Unexpected metadata for row $id")
                for (id in 43L..45L) assertNull(gateway.history(id).single().linkPreview, "Unexpected metadata for chat $id")
                assertEquals(row.linkPreview, gateway.timelineRow(42, 100)?.linkPreview,
                    "An equal fresh snapshot must not churn timeline state")

                val independentNative = EngineTdFixture().apply { chatHistories[42] = mutableListOf(ordinary) }
                val independent = TdGateway("fixture-link-preview-independent", independentNative, GhostModeController())
                try {
                    loginEngineGatewayToReady(independent)
                    independent.verifiedDocumentOwner.first { it == 99L }
                    assertNotNull(independent.visibleTimelineLinkPreview(42, independent.history(42).single()))
                    assertNull(independent.visibleTimelineLinkPreview(42, row), "Equal numeric IDs from a different gateway do not grant display")
                    val scoped = assertNotNull(independent.openChatSearch(42))
                    assertNull(assertNotNull(scoped.window(100)).page.rows.single().linkPreview)
                    val global = assertNotNull(independent.openGlobalMessageSearch(42, independent.chatSearchOwnerRevision.value))
                    try {
                        assertNull(assertNotNull(global.window(100)).page.rows.single().linkPreview)
                    } finally { global.closeGlobalContext() }
                    assertNoPreviewNativeSideEffects(independentNative)
                } finally { independent.shutdown(); independentNative.finish() }
                assertNoPreviewNativeSideEffects(native)
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun chatRevocationAndOwnerProbeRetireMountedAndInFlightSnapshots() = runTest {
        withContext(Dispatchers.Default) { withTimeout(25_000) {
            val native = EngineTdFixture().apply {
                chatHistories[42] = mutableListOf(tdMessageBase(100, 42, linkFixtureContent()))
                chatHistories[46] = mutableListOf(tdMessageBase(100, 46, linkFixtureContent()))
            }
            val gateway = TdGateway("fixture-link-preview-receipts", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                gateway.verifiedDocumentOwner.first { it == 99L }
                val old = gateway.history(42).single()
                val unrelated = gateway.history(46).single()
                assertNotNull(gateway.visibleTimelineLinkPreview(42, old))
                assertNotNull(gateway.visibleTimelineLinkPreview(46, unrelated))
                native.deferNextGetMessage = true
                val late = async { gateway.timelineRow(42, 100) }
                while (native.deferredGetMessage == null) delay(5)
                // No GetChat request while TTL is on: the native update alone
                // must invalidate cached authority and survive TTL-off.
                native.emitChatAutoDelete(42, 60)
                while (gateway.visibleTimelineLinkPreview(42, old) != null) delay(5)
                assertNotNull(gateway.visibleTimelineLinkPreview(46, unrelated))
                native.emitChatAutoDelete(42, 0)
                var fresh: TextRow
                do {
                    fresh = gateway.history(42).single()
                    if (fresh.linkPreview == null) delay(5)
                } while (fresh.linkPreview == null)
                assertNull(gateway.visibleTimelineLinkPreview(42, old))
                native.answerDeferredGetMessage()
                assertNull(late.await()?.linkPreview)
                assertNotNull(gateway.visibleTimelineLinkPreview(42, fresh))
                native.emitEdited(42, 100)
                while (gateway.visibleTimelineLinkPreview(42, fresh) != null) delay(5)
                assertNull(gateway.history(42).single().linkPreview, "Cached edited metadata must stay retired")
                assertNotNull(gateway.visibleTimelineLinkPreview(46, unrelated))

                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                while (native.deferredGetMe == null) delay(5)
                assertNull(gateway.visibleTimelineLinkPreview(46, unrelated))
                assertTrue(gateway.history(46).isEmpty())
                native.answerDeferredGetMe()
                gateway.verifiedDocumentOwner.first { it == 99L }
                assertNull(gateway.visibleTimelineLinkPreview(46, unrelated), "A new probe is not a grant for old cards")
                val newProbe = gateway.history(46).single()
                assertNotNull(gateway.visibleTimelineLinkPreview(46, newProbe))
                native.selfUserId = 555L
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                while (native.deferredGetMe == null) delay(5)
                native.answerDeferredGetMe()
                gateway.verifiedDocumentOwner.first { it == 555L }
                assertNull(gateway.visibleTimelineLinkPreview(46, newProbe), "Reused IDs do not authorize a previous owner")
                val replacement = gateway.history(46).single()
                assertNotNull(gateway.visibleTimelineLinkPreview(46, replacement))
                native.emitUpdate(buildJsonObject {
                    put("@type", "updateMessageEphemeralContent"); put("chat_id", 46); put("message_id", 100)
                })
                while (gateway.visibleTimelineLinkPreview(46, replacement) != null) delay(5)
                assertNull(gateway.history(46).single().linkPreview)
                assertNoPreviewNativeSideEffects(native)
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun exactNativeNegativeResponsesRetireEarlierCardsWithoutAnUpdate() = runTest {
        withContext(Dispatchers.Default) { withTimeout(25_000) {
            fun positive(id: Long, chat: Long = 42L) = tdMessageBase(id, chat, linkFixtureContent())
            fun denied(id: Long, chat: Long = 42L) =
                JsonObject(positive(id, chat) + ("can_be_saved" to JsonPrimitive(false)))
            val hidden = "Hidden preview description"
            val spoiler = formattingTextContent(hidden, listOf(formattingEntity(0, hidden.length, "textEntityTypeSpoiler")))
                .getValue("text").jsonObject
            val native = EngineTdFixture().apply {
                chatHistories[42] = mutableListOf(positive(100), positive(101), positive(102), positive(103))
                chatHistories[46] = mutableListOf(positive(100, 46))
            }
            val gateway = TdGateway("fixture-link-preview-negative-response", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                gateway.verifiedDocumentOwner.first { it == 99L }
                val original = gateway.history(42).associateBy { it.id }
                val unrelated = gateway.history(46).single()
                fun visible(id: Long) = gateway.visibleTimelineLinkPreview(42, original.getValue(id))
                assertTrue((100L..103L).all { visible(it) != null })

                // A wrong native chat in the requested history/read cannot
                // revoke the corresponding valid row from the actual chat.
                native.chatHistories[42] = mutableListOf(denied(100, 46), positive(101), positive(102), positive(103))
                gateway.history(42)
                assertNull(gateway.timelineRow(42, 100))
                assertNotNull(visible(100))
                assertNotNull(gateway.visibleTimelineLinkPreview(46, unrelated))
                native.chatHistories[42] = mutableListOf(positive(100), positive(101), positive(102), positive(103))
                native.deferNextGetMessage = true
                val wrongId = async { gateway.timelineRow(42, 100) }
                while (native.deferredGetMessage == null) delay(5)
                // This simulates a corrupt or wrongly correlated response.
                val mismatched = checkNotNull(native.deferredGetMessage)
                native.deferredGetMessage = mismatched.first to denied(103)
                native.answerDeferredGetMessage()
                assertNull(wrongId.await())
                assertNotNull(visible(100))
                assertNotNull(visible(103))

                // Ordinary history has already received the earlier positive
                // page, and is awaiting the existing GetChat metadata read.
                native.deferredGetChatIds += 42L
                val oldHistory = async { gateway.history(42) }
                native.awaitDeferredGetChat(42)
                native.deferNextGetMessage = true
                val oldSingle = async { gateway.timelineRow(42, 100) }
                while (native.deferredGetMessage == null) delay(5)

                // No Update is emitted. A fresh exact full Message answer
                // alone must retire the original card and both older reads.
                native.chatHistories[42] = mutableListOf(denied(100), positive(101), positive(102), positive(103))
                val retiredFrame = async(start = CoroutineStart.UNDISPATCHED) {
                    gateway.timelineLinkPreviewChanges.first { visible(100) == null }
                }
                assertNull(gateway.timelineRow(42, 100)?.linkPreview)
                retiredFrame.await()
                assertNull(visible(100))
                assertNotNull(visible(103))
                native.answerDeferredGetMessage()
                native.answerDeferredGetChat(42)
                assertNull(oldSingle.await()?.linkPreview)
                assertNull(oldHistory.await().single { it.id == 100L }.linkPreview)

                // A full history response independently conveys both a
                // timer and concealed preview description, also no Update.
                native.chatHistories[42] = mutableListOf(positive(100),
                    JsonObject(positive(101) + ("auto_delete_in" to JsonPrimitive(1.0))),
                    tdMessageBase(102, 42, linkFixtureContent(description = spoiler)), positive(103))
                val latest = gateway.history(42).associateBy { it.id }
                for (id in 100L..102L) {
                    assertNull(visible(id))
                    assertNull(latest.getValue(id).linkPreview)
                }
                assertNotNull(visible(103))
                assertNotNull(gateway.visibleTimelineLinkPreview(46, unrelated))
                assertNoPreviewNativeSideEffects(native)
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun previewAuthorityDoesNotTreatCredentialsOrNonWebSchemesAsHosts() {
        assertEquals("example.invalid", timelinePreviewHost("HTTPS://WWW.example.invalid:443/a?opaque=1"))
        for (invalid in listOf("https://user@example.invalid", "https://site.invalid:0", "https://site.invalid:65536",
            "https://-bad.invalid", "https://site.invalid\\path", "https://site.invalid/a b",
            "javascript:alert(1)", "tg://resolve?domain=chat", "https:///no-host", "https://a..invalid"))
            assertNull(timelinePreviewHost(invalid), invalid)
    }
}

internal fun assertNoPreviewNativeSideEffects(native: EngineTdFixture) {
    for (rpc in listOf("getLinkPreview", "getWebPageInstantView", "getFile", "downloadFile",
        "openMessageContent", "viewMessages", "sendMessage", "setChatDraftMessage")) {
        assertTrue(native.requestsOf(rpc).isEmpty(), "Unexpected read-only preview RPC: $rpc")
    }
}
