package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ghost.GhostModeConfig
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.replies.ReplyPreviewFetch
import com.beykus.beygram.kmp.ui.TimelineTextSpan
import com.beykus.beygram.kmp.ui.TimelineTextStyle
import com.beykus.beygram.kmp.ui.interactions.UiReplyPreview
import io.xbot.tdlib.api.FormattedText
import io.xbot.tdlib.api.Message
import com.beykus.beygram.kmp.notifications.formatNotificationPreview
import com.beykus.beygram.kmp.notifications.triggerText
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

internal const val FORMATTING_FIXTURE_RAW = "🙂 Жирный код СЕКРЕТ"
internal const val FORMATTING_FIXTURE_MASKED = "🙂 Жирный код ••••••"
internal const val FORMATTING_FIXTURE_CAPTION = "Подпись ••••••"

internal fun formattingEntity(offset: Int, length: Int, type: String, url: String? = null): JsonObject = buildJsonObject {
    put("@type", "textEntity")
    put("offset", offset)
    put("length", length)
    put("type", buildJsonObject {
        put("@type", type)
        url?.let { put("url", it) }
    })
}

internal fun formattedFixture(text: String, entities: List<JsonObject>): JsonObject = JsonObject(
    tdFormattedText(text) + ("entities" to JsonArray(entities)),
)

internal fun formattingTextContent(text: String, entities: List<JsonObject>): JsonObject = JsonObject(
    tdTextContent(text) + ("text" to formattedFixture(text, entities)),
)

internal fun richFormattingFixture(): JsonObject = formattingTextContent(FORMATTING_FIXTURE_RAW, listOf(
    formattingEntity(3, 6, "textEntityTypeBold"),
    formattingEntity(5, 4, "textEntityTypeItalic"),
    formattingEntity(3, 6, "textEntityTypeUnderline"),
    formattingEntity(5, 4, "textEntityTypeStrikethrough"),
    formattingEntity(10, 3, "textEntityTypeCode"),
    formattingEntity(14, 6, "textEntityTypeSpoiler"),
    formattingEntity(14, 6, "textEntityTypeTextUrl", "https://hidden.invalid/SECRET"),
))

internal fun richCaptionFixture(id: Long = 101L): JsonObject {
    val message = tdPhotoMessageJson(id, 42, fileId = 888)
    val content = JsonObject(message.getValue("content").jsonObject + ("caption" to formattedFixture(
        "Подпись СЕКРЕТ", listOf(
            formattingEntity(0, 7, "textEntityTypeBold"),
            formattingEntity(8, 6, "textEntityTypeSpoiler"),
        ),
    )))
    // The formatting projection must not grant access to this protected photo.
    return JsonObject(message + ("content" to content) + ("can_be_saved" to JsonPrimitive(false)))
}

class NativeMessageTextTest {
    private val wire = Json {
        classDiscriminator = "@type"
        ignoreUnknownKeys = true
        explicitNulls = false
        coerceInputValues = true
    }

    private fun decode(text: String, entities: List<JsonObject>): FormattedText =
        wire.decodeFromJsonElement(FormattedText.serializer(), formattedFixture(text, entities))

    @Test fun utf16OffsetsOverlapsAndConcealedBytesAreNativeDecoded() {
        val formatted = wire.decodeFromJsonElement(FormattedText.serializer(),
            richFormattingFixture().getValue("text"))
        val view = formatted.nativeMessageText()
        assertEquals(FORMATTING_FIXTURE_MASKED, view.text)
        assertTrue(view.concealed)
        assertEquals(listOf(
            TimelineTextSpan(3, 9, TimelineTextStyle.Bold),
            TimelineTextSpan(5, 9, TimelineTextStyle.Italic),
            TimelineTextSpan(3, 9, TimelineTextStyle.Underline),
            TimelineTextSpan(5, 9, TimelineTextStyle.Strike),
            TimelineTextSpan(10, 13, TimelineTextStyle.Code),
        ), view.styles)
        assertFalse(view.toString().contains("СЕКРЕТ"))
        assertFalse(view.toString().contains("hidden.invalid"))
        assertEquals(view.text, formatted.nativeMessageText(includeStyles = false).text)
        assertTrue(formatted.nativeMessageText(includeStyles = false).styles.isEmpty())
        val overlap = decode("abcdefgh", listOf(
            formattingEntity(1, 4, "textEntityTypeSpoiler"),
            formattingEntity(2, 1, "textEntityTypeSpoiler"),
            formattingEntity(4, 3, "textEntityTypeSpoiler"),
        )).nativeMessageText()
        assertEquals("a••••••h", overlap.text)
        // Newline remains a paragraph break; all hidden UTF-16 code units,
        // including both surrogate halves, are replaced before composition.
        val hidden = decode("🙂\nX", listOf(formattingEntity(0, 4, "textEntityTypeSpoiler"))).nativeMessageText()
        assertEquals("••\n•", hidden.text)
    }

    @Test fun malformedOrdinaryRangesAreDroppedButMalformedSpoilersAndBudgetsFailClosed() {
        val text = "🙂 visible"
        val invalid = listOf(
            formattingEntity(1, 1, "textEntityTypeBold"), // splits surrogate pair
            formattingEntity(Int.MAX_VALUE, Int.MAX_VALUE, "textEntityTypeItalic"),
            formattingEntity(-1, 2, "textEntityTypeUnderline"),
            formattingEntity(3, 0, "textEntityTypeStrikethrough"),
            formattingEntity(2, 100, "textEntityTypeCode"),
        )
        val plain = decode(text, invalid).nativeMessageText()
        assertEquals(text, plain.text)
        assertTrue(plain.styles.isEmpty())
        assertFalse(plain.concealed)
        for ((offset,length) in listOf(1 to 1, -1 to 2, 3 to 0, Int.MAX_VALUE to 9, 0 to Int.MAX_VALUE)) {
            val view = decode(text, invalid + formattingEntity(offset, length, "textEntityTypeSpoiler"))
                .nativeMessageText()
            assertEquals(CONCEALED_MESSAGE_TEXT, view.text)
            assertTrue(view.concealed && view.styles.isEmpty())
        }
        val flood = List(256) { formattingEntity(3, 1, "textEntityTypeBold") } +
            formattingEntity(3, 7, "textEntityTypeSpoiler")
        assertEquals(CONCEALED_MESSAGE_TEXT, decode(text, flood).nativeMessageText().text)
        assertEquals(CONCEALED_MESSAGE_TEXT, decode("x".repeat(16_385), emptyList()).nativeMessageText().text)
    }

    @Test fun allNativeTextPreviewsUseRedactedProjectionAndTriggerIsSuppressed() {
        val message = wire.decodeFromJsonElement(Message.serializer(), tdMessageBase(100, 42, richFormattingFixture()))
        val caption = wire.decodeFromJsonElement(Message.serializer(), richCaptionFixture())
        assertEquals(FORMATTING_FIXTURE_MASKED, message.chatBody())
        assertEquals(FORMATTING_FIXTURE_MASKED, message.previewText())
        assertEquals(FORMATTING_FIXTURE_MASKED, formatNotificationPreview(message))
        assertEquals(FORMATTING_FIXTURE_CAPTION, caption.previewText())
        assertEquals("Фото: $FORMATTING_FIXTURE_CAPTION", formatNotificationPreview(caption))
        assertNull(triggerText(message.content))
        assertNull(triggerText(caption.content))
        val plain = wire.decodeFromJsonElement(Message.serializer(), tdMessageBase(7, 42, tdTextContent("ordinary trigger")))
        assertEquals("ordinary trigger", triggerText(plain.content))
    }

    private suspend fun barrier(fixture: EngineTdFixture, gateway: TdGateway) {
        val next = if (gateway.connectionState.value == TdConnectionStatus.Ready)
            TdConnectionStatus.Connecting else TdConnectionStatus.Ready
        fixture.emitConnectionState(if (next == TdConnectionStatus.Ready) "connectionStateReady" else "connectionStateConnecting")
        withTimeout(3_000) { gateway.connectionState.first { it == next } }
    }

    @Test fun actualGatewayMasksCopyReplyCaptionAndRevokesOnlyConcealedGhostVersions() = runTest {
        withContext(Dispatchers.Default) { withTimeout(25_000) {
            val native = EngineTdFixture().apply {
                chatTitles[42] = "Formatting fixture"
                chatIds += 42L
                contactUsers[5] = Triple("Анна", "", "")
                val plainTargetReply = localReplyFixture(106, 42, 103, quote = "ordinary retained", position = 0)
                val reply = plainTargetReply.getValue("reply_to").jsonObject
                val quote = reply.getValue("quote").jsonObject
                val concealedQuote = JsonObject(quote + ("text" to formattedFixture("ordinary retained",
                    listOf(formattingEntity(0, 8, "textEntityTypeSpoiler")))))
                val quoteReply = JsonObject(plainTargetReply + ("reply_to" to
                    JsonObject(reply + ("quote" to concealedQuote))))
                chatHistories[42] = mutableListOf(
                    tdMessageBase(100, 42, richFormattingFixture()),
                    richCaptionFixture(),
                    tdMessageBase(102, 42, tdTextContent("later hidden")),
                    tdMessageBase(103, 42, tdTextContent("ordinary retained")),
                    tdMessageBase(104, 42, richFormattingFixture(), outgoing = true),
                    localReplyFixture(105, 42, 100, quote = "СЕКРЕТ", position = 14),
                    quoteReply,
                )
            }
            val config = GhostModeConfig(preserveDeletedMessages = true, preserveEditedMessages = true)
            val gateway = TdGateway("fixture-incoming-formatting", native, GhostModeController(config))
            try {
                loginEngineGatewayToReady(gateway)
                gateway.replyOwner.first { it == 99L }
                val rows = gateway.history(42).associateBy { it.id }
                val rich = rows.getValue(100)
                assertEquals(FORMATTING_FIXTURE_MASKED, rich.body)
                assertEquals(5, rich.textStyles.size)
                assertTrue(rich.hasConcealedText)
                val caption = rows.getValue(101)
                assertEquals(FORMATTING_FIXTURE_CAPTION, caption.body)
                assertEquals(listOf(TimelineTextSpan(0, 7, TimelineTextStyle.Bold)), caption.textStyles)
                assertFalse(assertNotNull(caption.media?.file).canDownload)
                val fresh = assertNotNull(gateway.timelineRow(42, 100))
                assertEquals(rich.textStyles, fresh.textStyles)
                assertEquals(rich.body, fresh.body)

                val interactions = gateway.messageInteractions()
                assertEquals(FORMATTING_FIXTURE_MASKED, interactions.copyText(42, 100))
                assertEquals(FORMATTING_FIXTURE_CAPTION, interactions.replyPreview(42, 101)?.text)
                assertFailsWith<IllegalArgumentException> {
                    interactions.editMessage(42, 104, FORMATTING_FIXTURE_MASKED)
                }
                assertTrue(native.requestsOf("editMessageText").isEmpty())
                assertTrue(native.requestsOf("editMessageCaption").isEmpty())

                // A captured edit binding is not an ordinary draft sender.
                val session = WorkspaceEditSession(103, UiReplyPreview("Редактирование", "ordinary retained", true), "ordinary retained")
                val activeEdit = MutableStateFlow<WorkspaceEditSession?>(session)
                val heldBinding = assertNotNull(buildWorkspaceMessageEditBinding(42, interactions, session,
                    { true }, { activeEdit.value }, {}))
                native.deferNextGetMessage = true
                val pendingEdit = async { runCatching { heldBinding.submit("ordinary retained") } }
                withTimeout(3_000) { while (native.deferredGetMessage == null) delay(10) }
                activeEdit.value = null
                native.answerDeferredGetMessage()
                assertTrue(pendingEdit.await().isFailure)
                assertFalse(heldBinding.isCurrent())
                assertFailsWith<IllegalStateException> { heldBinding.submit("ordinary retained") }
                assertTrue(native.requestsOf("editMessageText").isEmpty())

                // The early receipt can precede the timeline/editor cancellation.
                // Keep the edit session itself active and prove its live preview
                // gate still rejects the old native response before dispatch.
                val awaiting = WorkspaceEditSession(103, UiReplyPreview("Редактирование", "ordinary retained", true), "ordinary retained")
                val receipts = MutableStateFlow(emptyPreviewConcealment)
                val guarded = assertNotNull(buildWorkspaceMessageEditBinding(42, interactions, awaiting,
                    { true }, { awaiting }, {}, previewStillVisible = {
                        !receipts.value.masks(42, it.messageId, it.previewVersion)
                    }))
                native.deferNextGetMessage = true
                val pendingReceiptEdit = async { runCatching { guarded.submit("ordinary retained") } }
                withTimeout(3_000) { while (native.deferredGetMessage == null) delay(10) }
                receipts.value = receipts.value.record(42, 103, true)
                native.answerDeferredGetMessage()
                assertTrue(pendingReceiptEdit.await().isFailure)
                assertFalse(guarded.isCurrent())
                assertTrue(native.requestsOf("editMessageText").isEmpty())

                val replies = assertNotNull(gateway.openTimelineReplies(42, gateway.replyProbe.value))
                try {
                    assertEquals(ReplyPreviewFetch.Omit, replies.preview(105, 100))
                    assertEquals(ReplyPreviewFetch.Omit, replies.preview(106, 103))
                } finally { replies.close() }

                // A previously visible incoming body becomes concealed. The
                // actual serialized native content receipt revokes that copy
                // (not the whole chat or another ordinary remembered message).
                val nextContent = formattingTextContent("later hidden", listOf(
                    formattingEntity(0, "later hidden".length, "textEntityTypeSpoiler"),
                ))
                native.chatHistories[42] = native.chatHistories.getValue(42).map {
                    if (it["id"]?.jsonPrimitive?.long == 102L) tdMessageBase(102, 42, nextContent) else it
                }.toMutableList()
                native.emitUpdate(buildJsonObject {
                    put("@type", "updateMessageContent")
                    put("chat_id", 42L)
                    put("message_id", 102L)
                    put("new_content", nextContent)
                })
                barrier(native, gateway)
                val edited = gateway.history(42).single { it.id == 102L }
                assertEquals(CONCEALED_MESSAGE_TEXT, edited.body)
                assertNull(edited.originalBody)
                assertTrue(edited.hasConcealedText)

                // Even a NEW history request made after the conceal receipt
                // can receive a stale, once-plain native message. It must not
                // publish or rearchive the old raw bytes.
                native.chatHistories[42] = native.chatHistories.getValue(42).map {
                    if (it["id"]?.jsonPrimitive?.long == 102L) tdMessageBase(102, 42, tdTextContent("later hidden")) else it
                }.toMutableList()
                val stale = gateway.history(42).single { it.id == 102L }
                assertEquals(CONCEALED_MESSAGE_TEXT, stale.body)
                assertNull(stale.originalBody)
                assertTrue(stale.hasConcealedText)
                assertEquals(CONCEALED_MESSAGE_TEXT, assertNotNull(gateway.timelineRow(42, 102)).body)

                for (id in listOf(100L, 102L, 103L)) native.removeHistoryMessage(42, id)
                native.emitDelete(42, listOf(100L, 102L, 103L))
                barrier(native, gateway)
                val after = gateway.history(42)
                assertTrue(after.none { it.id == 100L || it.id == 102L })
                val ordinary = after.single { it.id == 103L }
                assertTrue(ordinary.deleted)
                assertEquals("ordinary retained", ordinary.body)
                for (type in listOf("sendMessage", "downloadFile", "viewMessages", "openMessageContent")) {
                    assertTrue(native.requestsOf(type).isEmpty(), "Unexpected display RPC: $type")
                }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }
}
