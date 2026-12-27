package com.beykus.beygram.kmp

import androidx.compose.material.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class AttachmentReviewDesktopTest {
    private fun png(file: File) {
        val image = BufferedImage(80, 60, BufferedImage.TYPE_INT_RGB)
        image.createGraphics().let { g ->
            try { g.color = Color.BLUE; g.fillRect(0, 0, 80, 60); g.color = Color.ORANGE; g.fillOval(20, 10, 40, 40) }
            finally { g.dispose() }
        }
        check(ImageIO.write(image, "png", file))
    }

    private class SilentDeck : MusicDeck {
        override val supportsCatalogStreams = false
        override suspend fun load(media: MusicMedia) {}
        override fun resume() {}
        override fun pause() {}
        override fun snapshot() = DeckState(0L, 10_000L, false)
        override fun clear() {}
    }

    @Test fun realWideComposerReviewWithSidePlayerUsesPhotoAndFileChoices() {
        val root = Files.createTempDirectory("attachment-review-fixture").toFile()
        try {
            val one = File(root, "first.png").also(::png)
            val two = File(root, "second.png").also(::png)
            val three = File(root, "third.png").also(::png)
            val files = validateDesktopDocuments(listOf(one, two, three), photos = true)
            val calls = mutableListOf<Triple<String, Boolean, String>>()
            runDesktopComposeUiTest(1520, 850) {
                val session = MusicSession(SilentDeck(), CoroutineScope(Dispatchers.Unconfined))
                session.playQueue(listOf(QueueTrack("fixture", "Player fixture", "Synthetic", MusicMedia.Demo, durationMs = 10_000L)), 0)
                val chooser = object : DocumentChooser {
                    override val supportsPhotos = true
                    override suspend fun choose(): LocalDocument? = null
                    override suspend fun choosePhotos() = files
                }
                setContent {
                    BeyGramTheme { MaterialTheme {
                        val binding = rememberAttachmentActions(42L, chooser) { row, caption, _, dispatch ->
                            check(dispatch())
                            calls += Triple(row.document.displayName, row.asPhoto, caption)
                        }
                        CompositionLocalProvider(LocalDesktopChrome provides DesktopChromeSlots(
                            rightPanel = { DesktopPlayerSidePanel(session, onExpandFocus = {}, onClose = {}) },
                        )) {
                            ChatWorkspace(
                                state = ChatWorkspaceState(listOf(UiChat(42L, "Fixture chat")), 42L,
                                    listOf(UiMessage(1L, "Synthetic message", false))),
                                actions = ChatWorkspaceActions(openChat = {}, closeChat = {}, sendMessage = { _, _ -> },
                                    attachDocument = binding.choose),
                                hooks = ChatWorkspaceHooks(attachmentReviewSlot = binding.review,
                                    attachmentComposer = UiAttachmentComposerBinding(binding.active, binding.canSend) { caption, guard, consume ->
                                        binding.submit(caption, null, guard, consume, {})
                                    }),
                            )
                        }
                    } }
                }
                onNodeWithContentDescription("Прикрепить файл").performClick()
                onNodeWithTag("attachmentPickPhoto").performClick()
                onNodeWithTag("attachmentPhoto-0").assertIsDisplayed()
                onNodeWithTag("attachmentPhoto-1").assertIsDisplayed()
                onNodeWithTag("attachmentPhoto-2").assertIsDisplayed()
                runOnIdle { assertTrue(calls.isEmpty()) }
                onNodeWithTag("attachmentRemove-2").performClick()
                onNodeWithTag("attachmentEarlier-1").performClick()
                onNodeWithTag("attachmentMode-1").performClick()
                onNodeWithTag("attachmentPhoto-0").assertIsDisplayed()
                onNodeWithTag("attachmentPhoto-1").assertDoesNotExist()
                onNodeWithText("first.png").assertIsDisplayed()
                val review = onNodeWithTag("attachmentReview").fetchSemanticsNode().boundsInRoot
                val timeline = onNodeWithTag("chatTimeline").fetchSemanticsNode().boundsInRoot
                val field = onNodeWithTag("composerField").fetchSemanticsNode().boundsInRoot
                val player = onNodeWithTag("desktopPlayerSidePanel").fetchSemanticsNode().boundsInRoot
                assertTrue(review.top >= timeline.bottom - 1f && review.bottom <= field.top + 1f)
                assertTrue(review.left >= timeline.left && review.right <= player.left + 1f)
                val capture = File("build/reports/chat-media-frames/attachment-review-wide.png")
                capture.parentFile.mkdirs()
                org.jetbrains.skia.Image.makeFromBitmap(onAllNodes(isRoot()).onLast().captureToImage().asSkiaBitmap()).use { image ->
                    checkNotNull(image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)).use { capture.writeBytes(it.bytes) }
                }
                onNodeWithTag("composerField").performTextInput("A caption")
                onNodeWithTag("attachmentSendBatch").performClick()
                runOnIdle { assertEquals(listOf(Triple("second.png", true, "A caption"), Triple("first.png", false, "")), calls) }
                assertEquals("", onNodeWithTag("composerField").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                onNodeWithTag("attachmentReview").assertDoesNotExist()
                onNodeWithTag("composerField").assertIsDisplayed()
                onNodeWithTag("desktopPlayerSidePanel").assertIsDisplayed()
                assertTrue(listOf(one, two, three).all(File::exists))
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun actualNativeGatewaySerializesPhotoVersusDocumentAndFailsBeforeDispatchForStalePhoto() = runBlocking {
        withTimeout(15_000) {
            val root = Files.createTempDirectory("native-photo-fixture").toFile()
            val native = EngineTdFixture()
            val gateway = TdGateway("fixture-attachment-media", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                while (!gateway.notificationIdentityVerified.value) delay(10)
                val file = File(root, "selected.png").also(::png)
                val invalid = File(root, "fake.png").apply { writeText("not an image") }
                assertFailsWith<DocumentSelectionException> { validateDesktopDocuments(listOf(invalid), photos = true) }
                val document = validateDesktopDocuments(listOf(file), photos = true).single()
                val epoch = gateway.authEpoch.value
                native.nextAttachmentSendResponse = JsonObject(tdPhotoMessageJson(71L, 42L) + ("is_outgoing" to JsonPrimitive(true)))
                gateway.sendAttachment(42L, document, true, epoch, caption = "Photo caption", replyTo = 19L) { true }
                native.nextAttachmentSendResponse = tdMessageBase(72L, 42L, buildJsonObject {
                    put("@type", "messageDocument")
                    put("caption", tdFormattedText())
                    put("document", buildJsonObject {
                        put("@type", "document")
                        put("file_name", "selected.png")
                        put("mime_type", "image/png")
                        put("document", tdFileJson(17))
                    })
                }, outgoing = true)
                gateway.sendAttachment(42L, document, false, epoch, replyTo = 19L) { true }
                val content = native.requestsOf("sendMessage").map { it.getValue("input_message_content").jsonObject }
                assertEquals(listOf("inputMessagePhoto", "inputMessageDocument"), content.map { it["@type"]!!.jsonPrimitive.content })
                assertEquals("Photo caption", content[0].getValue("caption").jsonObject.getValue("text").jsonPrimitive.content)
                assertEquals("", content[1].getValue("caption").jsonObject.getValue("text").jsonPrimitive.content)
                assertTrue(native.requestsOf("sendMessage").all { it.getValue("reply_to").jsonObject.getValue("message_id").jsonPrimitive.long == 19L })
                val photo = content[0].getValue("photo").jsonObject
                assertEquals(80, photo.getValue("width").jsonPrimitive.int)
                assertEquals(60, photo.getValue("height").jsonPrimitive.int)
                assertEquals("inputFileLocal", photo.getValue("photo").jsonObject.getValue("@type").jsonPrimitive.content)
                val fileInput = content[1].getValue("document").jsonObject
                assertTrue(fileInput.getValue("disable_content_type_detection").jsonPrimitive.boolean)
                assertFailsWith<DocumentNotQueuedException> { gateway.sendAttachment(42L, document, true, epoch) { false } }
                // A valid but wrong-type native message may exist; it is uncertain, not acceptance.
                native.nextAttachmentSendResponse = tdMessageBase(73L, 42L, tdTextContent("wrong"), outgoing = true)
                assertFailsWith<IllegalStateException> { gateway.sendAttachment(42L, document, true, epoch, caption = "keep draft") { true } }
                file.appendText("size changed since user selection")
                assertFailsWith<DocumentNotQueuedException> { gateway.sendAttachment(42L, document, true, epoch) { true } }
                assertEquals(3, native.requestsOf("sendMessage").size)
                assertTrue(file.exists())
            } finally { gateway.shutdown(); native.finish(); root.deleteRecursively() }
        }
    }
}
