package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import java.io.File
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import kotlin.test.*

/** Actual App workspace + native JSON response, not a separately injected test card. */
@OptIn(ExperimentalTestApi::class)
class TimelineLinkPreviewAppTest {
    @Test fun compactCardIsInertAndEphemeralUpdateRemovesCachedMetadata(): Unit = exercise(360, 780, true)
    @Test fun wideCardIsInertAndChatProtectionRemovesCachedMetadata(): Unit = exercise(1520, 850, false)

    private fun exercise(width: Int, height: Int, compact: Boolean): Unit = runDesktopComposeUiTest(width, height) {
        val body = "Посмотри эту статью"
        val forbidden = "Невидимая карточка спойлера"
        val hidden = "скрытая часть"
        val spoiler = formattingTextContent(hidden, listOf(formattingEntity(0, hidden.length, "textEntityTypeSpoiler")))
            .getValue("text").jsonObject
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += 42L
            chatTitles[42] = "Превью ссылок"
            chatHistories[42] = mutableListOf(
                tdMessageBase(100, 42, linkFixtureContent(body = tdFormattedText(body))),
                tdMessageBase(101, 42, linkFixtureContent(body = spoiler, title = forbidden), outgoing = true),
            )
        }
        val gateway = TdGateway("fixture-link-preview-ui", native, GhostModeController())
        val mounted = mutableStateOf(true)
        val appearance = object : AppearanceStore {
            override fun read() = "1:Dark:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun absent(value: String) = onAllNodesWithText(value, substring = true, useUnmergedTree = true)
            .fetchSemanticsNodes().isEmpty() && onAllNodesWithContentDescription(value, substring = true, useUnmergedTree = true)
            .fetchSemanticsNodes().isEmpty()
        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            waitUntil(timeoutMillis = 12_000) { exists("chatListRow-42") && gateway.verifiedDocumentOwner.value == 99L }
            onNodeWithTag("chatListRow-42").performClick()
            waitUntil(timeoutMillis = 12_000) { exists("timelineLinkPreview-100") }
            val card = onNodeWithTag("timelineLinkPreview-100", useUnmergedTree = true)
            val bounds = card.assertIsDisplayed()
                .assert(hasAnyDescendant(hasText(LINK_FIXTURE_SITE)))
                .assert(hasAnyDescendant(hasText(LINK_FIXTURE_TITLE)))
                .assert(hasAnyDescendant(hasText(LINK_FIXTURE_DESCRIPTION))).fetchSemanticsNode().boundsInRoot
            assertFalse(card.fetchSemanticsNode().config.contains(SemanticsActions.OnClick))
            val bodyBounds = onNodeWithTag("messageText-100", useUnmergedTree = true)
                .assertIsDisplayed().assertTextEquals(body).fetchSemanticsNode().boundsInRoot
            assertTrue(bounds.top >= bodyBounds.bottom - 1f && bounds.width > 100f && bounds.width < width)
            assertFalse(exists("timelineLinkPreview-101"))
            assertTrue(absent(forbidden) && absent(hidden) && absent(LINK_FIXTURE_ADDRESS) && absent("must-not-render.invalid"))
            assertNoPreviewNativeSideEffects(native)
            waitForIdle()
            val mode = if (compact) "compact" else "wide"
            val imageFile = File("build/reports/chat-media-frames/timeline-link-preview-$mode.png")
            imageFile.parentFile.mkdirs()
            Image.makeFromBitmap(onRoot(useUnmergedTree = true).captureToImage().asSkiaBitmap()).use { image ->
                imageFile.writeBytes(checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).bytes)
            }

            // Keep the cached native message unchanged. Even if the next real
            // GetChat is pending, the receipt itself must retire the card.
            native.deferredGetChatIds += 42L
            if (compact) native.emitUpdate(kotlinx.serialization.json.buildJsonObject {
                put("@type", kotlinx.serialization.json.JsonPrimitive("updateMessageEphemeralContent"))
                put("chat_id", kotlinx.serialization.json.JsonPrimitive(42L))
                put("message_id", kotlinx.serialization.json.JsonPrimitive(100L))
            }) else native.emitChatHasProtectedContent(42, true)
            waitUntil(timeoutMillis = 12_000) { !exists("timelineLinkPreview-100") && !absent(body) }
            assertTrue(listOf(LINK_FIXTURE_SITE, LINK_FIXTURE_TITLE, LINK_FIXTURE_DESCRIPTION).all(::absent))
            assertNoPreviewNativeSideEffects(native)
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish() }
            }
        }
    }
}
