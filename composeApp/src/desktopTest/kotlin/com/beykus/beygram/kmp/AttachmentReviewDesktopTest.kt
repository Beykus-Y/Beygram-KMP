package com.beykus.beygram.kmp

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Color as UiColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.*
import io.xbot.tdlib.api.FormattedText
import io.xbot.tdlib.api.TdJson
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
            val account = File(root, "account").apply { mkdir() }
            val files = runBlocking { DesktopAttachmentOutbox(account.toPath()).stage(listOf(one, two, three), photos = true) }
            assertTrue(files.all { File(it.path).canonicalPath.startsWith(account.canonicalPath + File.separator) })
            val calls = mutableListOf<Triple<String, Boolean, String>>()
            runDesktopComposeUiTest(1520, 850) {
                val session = MusicSession(SilentDeck(), CoroutineScope(Dispatchers.Unconfined))
                session.playQueue(listOf(QueueTrack("fixture", "Player fixture", "Synthetic", MusicMedia.Demo, durationMs = 10_000L)), 0)
                val chooser = object : DocumentChooser {
                    override val supportsPhotos = true
                    override suspend fun choose(): LocalDocument? = null
                    override suspend fun choosePhotos() = files
                }
                var flipTheme: (() -> Unit)? = null
                setContent {
                    // The same AppearanceHost as App (Dark/LiquidGlass by default).
                    AppearanceHost {
                        val toggle = LocalAppearanceNightToggle.current
                        SideEffect { flipTheme = toggle }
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
                    }
                }
                onNodeWithContentDescription("Прикрепить файл").performClick()
                onNodeWithTag("attachmentPickPhoto").performClick()
                onNodeWithTag("attachmentPhoto-0", useUnmergedTree = true).assertIsDisplayed()
                onNodeWithTag("attachmentPhoto-1", useUnmergedTree = true).assertIsDisplayed()
                onNodeWithTag("attachmentPhoto-2", useUnmergedTree = true).assertIsDisplayed()
                runOnIdle { assertTrue(calls.isEmpty()) }
                onNodeWithTag("attachmentRemove-2").performClick()
                onNodeWithTag("attachmentActions-1").performClick()
                onNodeWithTag("attachmentEarlier-1").performClick()
                onNodeWithTag("attachmentActions-1").performClick()
                onNodeWithTag("attachmentMode-1").performClick()
                onNodeWithTag("attachmentPhoto-0", useUnmergedTree = true).assertIsDisplayed()
                onNodeWithTag("attachmentPhoto-1", useUnmergedTree = true).assertDoesNotExist()
                onNodeWithText("first.png").assertIsDisplayed()
                val review = onNodeWithTag("attachmentReview").fetchSemanticsNode().boundsInRoot
                val timeline = onNodeWithTag("chatTimeline").fetchSemanticsNode().boundsInRoot
                val field = onNodeWithTag("composerField").fetchSemanticsNode().boundsInRoot
                val player = onNodeWithTag("desktopPlayerSidePanel").fetchSemanticsNode().boundsInRoot
                assertTrue(review.top >= timeline.bottom - 1f && review.bottom <= field.top + 1f)
                // Original tray is 80dp high, not a row stack of controls.
                val tile = onNodeWithTag("attachmentActions-0").fetchSemanticsNode().boundsInRoot
                assertTrue(review.height <= tile.height + 16f, "Review must stay a single compact horizontal tray")
                assertTrue(review.left >= timeline.left && review.right <= player.left + 1f)
                fun capture(name: String) {
                    val capture = File("build/reports/chat-media-frames/$name.png")
                    capture.parentFile.mkdirs()
                    org.jetbrains.skia.Image.makeFromBitmap(onAllNodes(isRoot()).onLast().captureToImage().asSkiaBitmap()).use { image ->
                        checkNotNull(image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)).use { capture.writeBytes(it.bytes) }
                    }
                }
                // Compare actual pixels, not theme constants or a mock of the tray.
                fun colors(tag: String): Pair<ImageBitmap, IntArray> =
                    onNodeWithTag(tag, useUnmergedTree = true).captureToImage().let { frame ->
                        frame to IntArray(frame.width * frame.height).also { frame.readPixels(it) }
                    }
                fun luminanceAt(frame: ImageBitmap, pixels: IntArray, x: Int, y: Int) =
                    UiColor(pixels[y * frame.width + x]).luminance()
                fun background(tag: String): Float {
                    val (frame, pixels) = colors(tag)
                    return luminanceAt(frame, pixels, frame.width * 9 / 10, frame.height / 2)
                }
                fun iconContrast(tag: String) {
                    val (frame, pixels) = colors(tag)
                    val bg = luminanceAt(frame, pixels, frame.width / 10, frame.height / 2)
                    var contrasting = 0
                    for (y in frame.height / 4 until frame.height * 3 / 4) {
                        for (x in frame.width / 4 until frame.width * 3 / 4) {
                            val fg = luminanceAt(frame, pixels, x, y)
                            val ratio = (maxOf(bg, fg) + 0.05f) / (minOf(bg, fg) + 0.05f)
                            if (ratio >= 3f) contrasting++
                        }
                    }
                    assertTrue(contrasting >= 5, "$tag must render a visible icon with >=3:1 contrast")
                }
                fun themePixels(dark: Boolean) {
                    for (tag in listOf("attachmentActions-1", "attachmentAddMore")) {
                        val lum = background(tag)
                        assertTrue(if (dark) lum < 0.25f else lum > 0.65f,
                            "$tag must use the active theme's secondary surface; dark=$dark luminance=$lum")
                    }
                    iconContrast("attachmentAddMore")
                    iconContrast("attachmentClearAll")
                }
                themePixels(dark = true)
                capture("attachment-review-wide")
                runOnIdle { checkNotNull(flipTheme).invoke() }
                onNodeWithTag("attachmentPhoto-0", useUnmergedTree = true).assertIsDisplayed()
                onNodeWithText("first.png").assertIsDisplayed()
                runOnIdle { assertTrue(calls.isEmpty()) }
                themePixels(dark = false)
                capture("attachment-review-wide-light")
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
                val original = file.readBytes()
                val invalid = File(root, "fake.png").apply { writeText("not an image") }
                val outbox = DesktopAttachmentOutbox(File(root, "account").apply { mkdir() }.toPath())
                assertFailsWith<DocumentSelectionException> { outbox.stage(listOf(invalid), photos = true) }
                val photoDocument = outbox.stage(listOf(file), photos = true).single()
                val fileDocument = outbox.stage(listOf(file), photos = true).single()
                val photoPath = checkNotNull(photoDocument.photo?.nativePath)
                assertTrue(photoDocument.path != file.absolutePath && photoPath != photoDocument.path)
                assertTrue(File(fileDocument.path).readBytes().contentEquals(original))
                // Changing the selected user file can no longer alter either native upload input.
                file.writeText("user edited original after staging")
                val epoch = gateway.authEpoch.value
                native.nextAttachmentSendResponse = JsonObject(tdPhotoMessageJson(71L, 42L) + ("is_outgoing" to JsonPrimitive(true)))
                gateway.sendAttachment(42L, photoDocument, true, epoch, caption = "Photo caption", replyTo = 19L) { true }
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
                gateway.sendAttachment(42L, fileDocument, false, epoch, replyTo = 19L) { true }
                val content = native.requestsOf("sendMessage").map { it.getValue("input_message_content").jsonObject }
                assertEquals(listOf("inputMessagePhoto", "inputMessageDocument"), content.map { it["@type"]!!.jsonPrimitive.content })
                assertEquals("Photo caption", content[0].getValue("caption").jsonObject.getValue("text").jsonPrimitive.content)
                // Pinned tdlib-kmp-client 1.8.71-1.0.0-alpha05 sources:
                // TdJson.encodeDefaults=false/explicitNulls=false, FormattedText.text=""
                // and InputMessageDocument.caption=null all describe a blank caption.
                val tailCaption = content[1]["caption"]
                val decodedTail = if (tailCaption == null || tailCaption == JsonNull) FormattedText()
                    else TdJson.decodeFromJsonElement(FormattedText.serializer(), tailCaption)
                assertEquals(FormattedText(), decodedTail)
                assertTrue(native.requestsOf("sendMessage").all { it.getValue("reply_to").jsonObject.getValue("message_id").jsonPrimitive.long == 19L })
                val photo = content[0].getValue("photo").jsonObject
                assertEquals(80, photo.getValue("width").jsonPrimitive.int)
                assertEquals(60, photo.getValue("height").jsonPrimitive.int)
                assertEquals("inputFileLocal", photo.getValue("photo").jsonObject.getValue("@type").jsonPrimitive.content)
                assertEquals(photoPath, photo.getValue("photo").jsonObject.getValue("path").jsonPrimitive.content)
                val fileInput = content[1].getValue("document").jsonObject
                assertTrue(fileInput.getValue("disable_content_type_detection").jsonPrimitive.boolean)
                assertEquals(fileDocument.path, fileInput.getValue("document").jsonObject.getValue("path").jsonPrimitive.content)
                assertFalse(File(photoPath).exists(), "Terminal accepted upload cleans only its private snapshot")
                assertFalse(File(fileDocument.path).exists())
                assertEquals("user edited original after staging", file.readText())
                png(file)
                val uncertain = outbox.stage(listOf(file), photos = true).single()
                assertFailsWith<DocumentNotQueuedException> { gateway.sendAttachment(42L, uncertain, true, epoch) { false } }
                // A valid but wrong-type native message may exist; it is uncertain, not acceptance.
                native.nextAttachmentSendResponse = tdMessageBase(73L, 42L, tdTextContent("wrong"), outgoing = true)
                assertFailsWith<IllegalStateException> { gateway.sendAttachment(42L, uncertain, true, epoch, caption = "keep draft") { true } }
                assertTrue(File(uncertain.path).exists(), "Attempted ambiguous upload must never be dropped")
                val stale = outbox.stage(listOf(file), photos = true).single()
                File(checkNotNull(stale.photo?.nativePath)).appendText("corrupted private staged input")
                assertFailsWith<DocumentNotQueuedException> { gateway.sendAttachment(42L, stale, true, epoch) { true } }
                stale.discardUnsubmittedCopy()
                assertEquals(3, native.requestsOf("sendMessage").size)
                assertTrue(file.exists())
            } finally { gateway.shutdown(); native.finish(); root.deleteRecursively() }
        }
    }
    @Test fun outboxNormalizesLargeAndPanoramicPhotoButRetainsExactFileAndUnknownLease() = runBlocking {
        val root = Files.createTempDirectory("photo-normalization-fixture").toFile()
        try {
            val account = File(root, "account").apply { mkdir() }
            val outbox = DesktopAttachmentOutbox(account.toPath())
            val source = File(root, "panorama.png")
            val wide = BufferedImage(3000, 80, BufferedImage.TYPE_INT_ARGB)
            wide.createGraphics().let { g ->
                try { g.color = Color(255, 0, 0, 150); g.fillRect(0, 0, 1500, 80) } finally { g.dispose() }
            }
            check(ImageIO.write(wide, "png", source))
            val original = source.readBytes()
            val document = outbox.stage(listOf(source), photos = true).single()
            val photo = checkNotNull(document.photo)
            assertEquals(2560, photo.width)
            assertEquals(128, photo.height)
            val photoPath = File(checkNotNull(photo.nativePath))
            assertEquals("png", photoPath.extension)
            assertTrue(ImageIO.read(photoPath).colorModel.hasAlpha())
            assertTrue(File(document.path).readBytes().contentEquals(original))
            assertTrue(validAttachmentPhoto(photo.width, photo.height, photo.sizeBytes!!))
            source.writeText("original changed")
            assertTrue(photo.stillValid())
            document.markSubmission()
            val folder = File(document.path).parentFile.parentFile
            assertTrue(File(folder, "attempted").isFile)
            // A second stage does not delete an ambiguous earlier submission.
            png(source)
            val newer = outbox.stage(listOf(source), photos = true).single()
            newer.discardUnsubmittedCopy()
            assertTrue(File(document.path).exists())
            assertTrue(photoPath.exists())
            assertTrue(source.exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun outboxRestoresOnlyExactOwnerReceiptAndNeverPrunesAttemptedOrForeignData() = runBlocking {
        withTimeout(15_000) {
            val root = Files.createTempDirectory("attachment-restore-fixture").toFile()
            val native = EngineTdFixture().apply {
                chatHistories[42L] = mutableListOf(tdMessageBase(77L, 42L, tdTextContent("terminal"), outgoing = true))
            }
            val gateway = TdGateway("fixture-outbox-restore", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                while (!gateway.notificationIdentityVerified.value) delay(10)
                val account = File(root, "account").apply { mkdir() }
                val outbox = DesktopAttachmentOutbox(account.toPath())
                val source = File(root, "original.txt").apply { writeText("original user content") }
                val confirmed = outbox.stage(listOf(source), photos = false).single()
                confirmed.markSubmission()
                confirmed.recordPending(99L, 42L, 77L)
                val unknown = outbox.stage(listOf(source), photos = false).single()
                unknown.markSubmission()
                val wrongOwner = outbox.stage(listOf(source), photos = false).single()
                wrongOwner.markSubmission()
                wrongOwner.recordPending(100L, 42L, 77L)
                val foreign = File(account, "kmp-outbox/foreign").apply { mkdir(); File(this, "user.txt").writeText("never remove") }
                DesktopAttachmentOutbox(account.toPath()).restore(gateway)
                while (File(confirmed.path).exists()) delay(10)
                assertFalse(File(confirmed.path).exists())
                assertTrue(File(unknown.path).exists())
                assertTrue(File(wrongOwner.path).exists())
                assertEquals("never remove", File(foreign, "user.txt").readText())
                assertEquals("original user content", source.readText())
            } finally { gateway.shutdown(); native.finish(); root.deleteRecursively() }
        }
    }

    @Test fun nativeVideoKeepsMetadataCaptionReplyAndStrictReceiptType() = runBlocking {
        withTimeout(15_000) {
            val native = EngineTdFixture()
            val gateway = TdGateway("fixture-attachment-video", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                while (!gateway.notificationIdentityVerified.value) delay(10)
                val epoch = gateway.authEpoch.value
                var started = 0
                var discarded = 0
                var reset = 0
                var unchanged = true
                // Shared protocol fixture only: actual MP4 inspection is tested on Android.
                fun video() = LocalDocument("/fixture/private/selected.mp4", "selected.mp4",
                    started = { started++ }, rejected = { reset++ }, discardCopy = { discarded++ },
                    sizeBytes = 900L, video = LocalVideo(64, 48, 1, true, 900L, null, "/fixture/private/selected.mp4") { unchanged })
                val media = video()
                unchanged = false
                assertFailsWith<DocumentNotQueuedException> { gateway.sendVideoAttachment(42L, media, epoch) { true } }
                unchanged = true
                assertFailsWith<DocumentNotQueuedException> { gateway.sendVideoAttachment(42L, media, epoch) { false } }
                assertEquals(0, started)
                assertTrue(native.requestsOf("sendMessage").isEmpty())
                native.nextAttachmentSendResponse = tdMessageBase(77L, 42L, buildJsonObject {
                    put("@type", "messageVideo")
                    put("caption", tdFormattedText("Clip caption"))
                    put("video", buildJsonObject {
                        put("@type", "video")
                        put("width", 64)
                        put("height", 48)
                        put("duration", 1)
                        put("file_name", "selected.mp4")
                        put("mime_type", "video/mp4")
                        put("supports_streaming", true)
                        put("video", tdFileJson(17))
                    })
                }, outgoing = true)
                gateway.sendVideoAttachment(42L, media, epoch, caption = "Clip caption", replyTo = 19L) { true }
                val accepted = native.requestsOf("sendMessage").single()
                val input = accepted.getValue("input_message_content").jsonObject
                assertEquals("inputMessageVideo", input.getValue("@type").jsonPrimitive.content)
                assertEquals("Clip caption", input.getValue("caption").jsonObject.getValue("text").jsonPrimitive.content)
                assertEquals(19L, accepted.getValue("reply_to").jsonObject.getValue("message_id").jsonPrimitive.long)
                val info = input.getValue("video").jsonObject
                assertEquals(64, info.getValue("width").jsonPrimitive.int)
                assertEquals(48, info.getValue("height").jsonPrimitive.int)
                assertEquals(1, info.getValue("duration").jsonPrimitive.int)
                assertTrue(info.getValue("supports_streaming").jsonPrimitive.boolean)
                assertEquals(media.path, info.getValue("video").jsonObject.getValue("path").jsonPrimitive.content)
                assertEquals(1, discarded)
                // A native Document reply after an actual video request is NOT
                // acceptance. Keep the uncertain attempted input and its caption.
                native.nextAttachmentSendResponse = tdMessageBase(78L, 42L, buildJsonObject {
                    put("@type", "messageDocument")
                    put("caption", tdFormattedText())
                    put("document", buildJsonObject {
                        put("@type", "document")
                        put("file_name", "selected.mp4")
                        put("mime_type", "video/mp4")
                        put("document", tdFileJson(18))
                    })
                }, outgoing = true)
                assertFailsWith<IllegalStateException> {
                    gateway.sendVideoAttachment(42L, video(), epoch, caption = "Keep caption") { true }
                }
                assertEquals(2, started)
                assertEquals(1, discarded)
                assertEquals(0, reset)
                // Explicit original fallback remains a document, even for known AVC.
                native.nextAttachmentSendResponse = tdMessageBase(79L, 42L, buildJsonObject {
                    put("@type", "messageDocument")
                    put("caption", tdFormattedText())
                    put("document", buildJsonObject {
                        put("@type", "document")
                        put("file_name", "selected.mp4")
                        put("mime_type", "video/mp4")
                        put("document", tdFileJson(19))
                    })
                }, outgoing = true)
                gateway.sendAttachment(42L, video(), false, epoch) { true }
                val fallback = native.requestsOf("sendMessage").last().getValue("input_message_content").jsonObject
                assertEquals("inputMessageDocument", fallback.getValue("@type").jsonPrimitive.content)
                assertTrue(fallback.getValue("document").jsonObject.getValue("disable_content_type_detection").jsonPrimitive.boolean)
                assertEquals(3, native.requestsOf("sendMessage").size)
                assertEquals(2, discarded)
            } finally { gateway.shutdown(); native.finish() }
        }
    }

}
