package com.beykus.beygram.kmp.android

import android.util.Base64
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.beykus.beygram.kmp.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class VideoAttachmentAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    // Synthetic silent 64x48, 1s red video, generated with local FFmpeg:
    // -f lavfi -i color=c=red:s=64x48:r=2:d=1 -an -c:v libx264
    // -profile:v baseline -pix_fmt yuv420p -threads 1
    // -bsf:v filter_units=remove_types=6 [-movflags +faststart] -f mp4
    // The negative codec is a distinct real -c:v mpeg4 encode.
    private val fast = "AAAAIGZ0eXBpc29tAAACAGlzb21pc28yYXZjMW1wNDEAAAMrbW9vdgAAAGxtdmhkAAAAAAAAAAAAAAAAAAAD6AAAA+gAAQAAAQAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAgAAAlZ0cmFrAAAAXHRraGQAAAADAAAAAAAAAAAAAAABAAAAAAAAA+gAAAAAAAAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAABAAAAAAEAAAAAwAAAAAAAkZWR0cwAAABxlbHN0AAAAAAAAAAEAAAPoAAAAAAABAAAAAAHObWRpYQAAACBtZGhkAAAAAAAAAAAAAAAAAABAAAAAQABVxAAAAAAALWhkbHIAAAAAAAAAAHZpZGUAAAAAAAAAAAAAAABWaWRlb0hhbmRsZXIAAAABeW1pbmYAAAAUdm1oZAAAAAEAAAAAAAAAAAAAACRkaW5mAAAAHGRyZWYAAAAAAAAAAQAAAAx1cmwgAAAAAQAAATlzdGJsAAAAuXN0c2QAAAAAAAAAAQAAAKlhdmMxAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAAAAEAAMABIAAAASAAAAAAAAAABFUxhdmM2MS4xOS4xMDEgbGlieDI2NAAAAAAAAAAAAAAAGP//AAAAL2F2Y0MBQsAK/+EAF2dCwArZBHsBEAAAAwAQAAADAEDxImSAAQAFaMuDyyAAAAAQcGFzcAAAAAEAAAABAAAAFGJ0cnQAAAAAAAABWAAAAAAAAAAYc3R0cwAAAAAAAAABAAAAAgAAIAAAAAAUc3RzcwAAAAAAAAABAAAAAQAAABxzdHNjAAAAAAAAAAEAAAABAAAAAgAAAAEAAAAcc3RzegAAAAAAAAAAAAAAAgAAACEAAAAKAAAAFHN0Y28AAAAAAAAAAQAAA1sAAABhdWR0YQAAAFltZXRhAAAAAAAAACFoZGxyAAAAAAAAAABtZGlyYXBwbAAAAAAAAAAAAAAAACxpbHN0AAAAJKl0b28AAAAcZGF0YQAAAAEAAAAATGF2ZjYxLjcuMTAzAAAACGZyZWUAAAAzbWRhdAAAAB1liIQFPEYoAAtKxwABNJjgADQFJycnXXXXXXXXgAAAAAZBmjgJeNg="
    private val tail = "AAAAIGZ0eXBpc29tAAACAGlzb21pc28yYXZjMW1wNDEAAAAIZnJlZQAAADNtZGF0AAAAHWWIhAU8RigAC0rHAAE0mOAANAUnJyddddddddeAAAAABkGaOAl42AAAAyttb292AAAAbG12aGQAAAAAAAAAAAAAAAAAAAPoAAAD6AABAAABAAAAAAAAAAAAAAAAAQAAAAAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACAAACVnRyYWsAAABcdGtoZAAAAAMAAAAAAAAAAAAAAAEAAAAAAAAD6AAAAAAAAAAAAAAAAAAAAAAAAQAAAAAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAEAAAAAAQAAAADAAAAAAACRlZHRzAAAAHGVsc3QAAAAAAAAAAQAAA+gAAAAAAAEAAAAAAc5tZGlhAAAAIG1kaGQAAAAAAAAAAAAAAAAAAEAAAABAAFXEAAAAAAAtaGRscgAAAAAAAAAAdmlkZQAAAAAAAAAAAAAAAFZpZGVvSGFuZGxlcgAAAAF5bWluZgAAABR2bWhkAAAAAQAAAAAAAAAAAAAAJGRpbmYAAAAcZHJlZgAAAAAAAAABAAAADHVybCAAAAABAAABOXN0YmwAAAC5c3RzZAAAAAAAAAABAAAAqWF2YzEAAAAAAAAAAQAAAAAAAAAAAAAAAAAAAAAAQAAwAEgAAABIAAAAAAAAAAEVTGF2YzYxLjE5LjEwMSBsaWJ4MjY0AAAAAAAAAAAAAAAY//8AAAAvYXZjQwFCwAr/4QAXZ0LACtkEewEQAAADABAAAAMAQPEiZIABAAVoy4PLIAAAABBwYXNwAAAAAQAAAAEAAAAUYnRydAAAAAAAAAFYAAAAAAAAABhzdHRzAAAAAAAAAAEAAAACAAAgAAAAABRzdHNzAAAAAAAAAAEAAAABAAAAHHN0c2MAAAAAAAAAAQAAAAEAAAACAAAAAQAAABxzdHN6AAAAAAAAAAAAAAACAAAAIQAAAAoAAAAUc3RjbwAAAAAAAAABAAAAMAAAAGF1ZHRhAAAAWW1ldGEAAAAAAAAAIWhkbHIAAAAAAAAAAG1kaXJhcHBsAAAAAAAAAAAAAAAALGlsc3QAAAAkqXRvbwAAABxkYXRhAAAAAQAAAABMYXZmNjEuNy4xMDM="
    private val otherCodec = "AAAAHGZ0eXBpc29tAAACAGlzb21pc28ybXA0MQAAA1xtb292AAAAbG12aGQAAAAAAAAAAAAAAAAAAAPoAAAD6AABAAABAAAAAAAAAAAAAAAAAQAAAAAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACAAACh3RyYWsAAABcdGtoZAAAAAMAAAAAAAAAAAAAAAEAAAAAAAAD6AAAAAAAAAAAAAAAAAAAAAAAAQAAAAAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAEAAAAAAQAAAADAAAAAAACRlZHRzAAAAHGVsc3QAAAAAAAAAAQAAA+gAAAAAAAEAAAAAAf9tZGlhAAAAIG1kaGQAAAAAAAAAAAAAAAAAAEAAAABAAFXEAAAAAAAtaGRscgAAAAAAAAAAdmlkZQAAAAAAAAAAAAAAAFZpZGVvSGFuZGxlcgAAAAGqbWluZgAAABR2bWhkAAAAAQAAAAAAAAAAAAAAJGRpbmYAAAAcZHJlZgAAAAAAAAABAAAADHVybCAAAAABAAABanN0YmwAAADqc3RzZAAAAAAAAAABAAAA2m1wNHYAAAAAAAAAAQAAAAAAAAAAAAAAAAAAAAAAQAAwAEgAAABIAAAAAAAAAAETTGF2YzYxLjE5LjEwMSBtcGVnNAAAAAAAAAAAAAAAAAAY//8AAABgZXNkcwAAAAADgICATwABAASAgIBBIBEAAAAAAw1AAAAB0AWAgIAvAAABsAEAAAG1iRMAAAEAAAABIADEjYgAFQIEBhRjAAABskxhdmM2MS4xOS4xMDEGgICAAQIAAAAQcGFzcAAAAAEAAAABAAAAFGJ0cnQAAAAAAAMNQAAAAdAAAAAYc3R0cwAAAAAAAAABAAAAAgAAIAAAAAAUc3RzcwAAAAAAAAABAAAAAQAAABxzdHNjAAAAAAAAAAEAAAABAAAAAgAAAAEAAAAcc3RzegAAAAAAAAAAAAAAAgAAADIAAAAIAAAAFHN0Y28AAAAAAAAAAQAAA4gAAABhdWR0YQAAAFltZXRhAAAAAAAAACFoZGxyAAAAAAAAAABtZGlyYXBwbAAAAAAAAAAAAAAAACxpbHN0AAAAJKl0b28AAAAcZGF0YQAAAAEAAAAATGF2ZjYxLjcuMTAzAAAACGZyZWUAAABCbWRhdAAAAbMAEAcAAAG2FgUYUG2CyB4Rtt/G238bbfxtt/G238bbfxtt/G238bbfxtt/G237AAABtl8CP/4="
    private fun stagedFile(root: File, name: String): File {
        val folder = File(root, "${name}.stage")
        check(folder.mkdir())
        val content = File(folder, "content")
        check(content.mkdir())
        return File(content, name)
    }
    private fun fixture(root: File, name: String, data: String): File =
        stagedFile(root, name).apply { writeBytes(Base64.decode(data, Base64.DEFAULT)) }

    private fun photoFixture(root: File, name: String): File = stagedFile(root, name).also { target ->
        val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(android.graphics.Color.BLUE)
            val format = if (name.endsWith(".jpg")) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG
            target.outputStream().use { check(bitmap.compress(format, 100, it)) }
        } finally { bitmap.recycle() }
    }

    private fun prepare(file: File, allowVideo: Boolean, photos: Boolean = true): LocalDocument =
        prepareAndroidAttachment(checkNotNull(file.parentFile?.parentFile), file, 10L * 1024 * 1024, photos, allowVideo)

    @Test fun actualAvcMetadataAndCompactVideoFileReview(): Unit = with(compose) {
        val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "video-proof-${UUID.randomUUID()}")
        check(root.mkdir())
        try {
            val fastFile = fixture(root, "fast.mp4", fast)
            val tailFile = fixture(root, "tail.mp4", tail)
            val nonAvc = fixture(root, "other.mp4", otherCodec)
            val fastDocument = prepare(fastFile, allowVideo = true)
            val tailDocument = prepare(tailFile, allowVideo = true)
            assertNull(fastDocument.photo)
            assertNull(tailDocument.photo)
            val first = requireNotNull(fastDocument.video)
            val second = requireNotNull(tailDocument.video)
            for (video in listOf(first, second)) {
                assertEquals(64, video.width)
                assertEquals(48, video.height)
                assertEquals(1, video.durationSeconds)
                val frame = requireNotNull(video.preview) { "Actual Android representative frame is expected for baseline AVC" }
                assertTrue(frame.width in 1..320 && frame.height in 1..320)
                val pixels = IntArray(frame.width * frame.height)
                frame.readPixels(pixels)
                val rgb = pixels[(frame.height / 2) * frame.width + frame.width / 2]
                val red = (rgb ushr 16) and 255
                val green = (rgb ushr 8) and 255
                val blue = rgb and 255
                assertTrue("Real decoded red frame", red > 150 && green < 80 && blue < 80)
            }
            assertTrue(first.supportsStreaming)
            assertFalse(second.supportsStreaming)

            // The same production preparation retains real JPEG/PNG in both the
            // old photo-only chooser and the new combined visual chooser.
            val photoCases = listOf("legacy-photo.png" to false, "combined-photo.png" to true,
                "legacy-photo.jpg" to false, "combined-photo.jpg" to true)
            for ((name, allowVideo) in photoCases) {
                val photo = prepare(photoFixture(root, name), allowVideo = allowVideo)
                assertNull(photo.video)
                val image = requireNotNull(photo.photo)
                assertEquals(64, image.width)
                assertEquals(48, image.height)
                val preview = image.preview
                val pixels = IntArray(preview.width * preview.height)
                preview.readPixels(pixels)
                val rgb = pixels[(preview.height / 2) * preview.width + preview.width / 2]
                assertTrue("Real JPEG/PNG remains photo", (rgb and 255) > 200 && ((rgb ushr 16) and 255) < 80)
            }
            val legacyVideo = fixture(root, "legacy-video.mp4", fast)
            val legacyFailure = runCatching { prepare(legacyVideo, allowVideo = false) }.exceptionOrNull()
            assertTrue(legacyFailure is DocumentSelectionException)
            assertEquals(DocumentError.UnsupportedPhoto, (legacyFailure as DocumentSelectionException).reason)
            val fileOnly = fixture(root, "file-only.mp4", fast)
            val document = prepare(fileOnly, allowVideo = true, photos = false)
            assertNull(document.video)
            assertNull(document.photo)
            assertTrue(fileOnly.isFile)
            assertEquals(fileOnly.length(), requireNotNull(document.sizeBytes))
            fun refused(file: File) {
                val failure = runCatching { prepareAndroidVideo(file) }.exceptionOrNull()
                assertTrue(failure is DocumentSelectionException)
                assertEquals(DocumentError.UnsupportedVideo, (failure as DocumentSelectionException).reason)
            }
            refused(nonAvc)
            val broken = File(root, "truncated.mp4").apply { writeBytes(fastFile.readBytes().dropLast(2).toByteArray()) }
            refused(broken)
            // Real dref entry, switch its self-contained flag off without changing
            // the rest of the MP4. The bounded container check rejects it.
            val modified = fastFile.readBytes()
            val url = modified.indices.first { i ->
                i + 8 <= modified.size && modified.copyOfRange(i, i + 4).contentEquals("url ".encodeToByteArray())
            }
            check(modified[url + 7] == 1.toByte())
            modified[url + 7] = 0.toByte()
            refused(File(root, "external.mp4").apply { writeBytes(modified) })

            // Production App/inline tray uses the actual prepared native metadata.
            // Simulate only the system pick and server, not a second composer.
            val documents = listOf(fastDocument, tailDocument)
            val chooser = object : DocumentChooser {
                override val supportsPhotos = true
                override val supportsVideos = true
                override suspend fun choose(): LocalDocument? = error("Expected visual picker")
                override suspend fun choosePhotos(): List<LocalDocument> = error("Expected photo/video picker")
                override suspend fun chooseVisualMedia() = documents
            }
            val gateway = VideoAttachmentWorkspaceFixture()
            setContent { App(gateway, documentChooser = chooser) }
            onNodeWithText("Video fixture").performClick()
            onNodeWithContentDescription("Прикрепить файл").performClick()
            onNodeWithText("Фото и видео").assertIsDisplayed()
            onNodeWithTag("attachmentPickPhoto").performClick()
            onNodeWithTag("attachmentVideo-0", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag("attachmentVideo-1", useUnmergedTree = true).assertIsDisplayed()
            runOnIdle { assertTrue(gateway.sends.isEmpty()) }
            onNodeWithTag("attachmentActions-1").performClick()
            onNodeWithText("Как файл").assertIsDisplayed()
            onNodeWithTag("attachmentMode-1").performClick()
            onNodeWithTag("attachmentVideo-0", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag("attachmentVideo-1", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("tail.mp4").assertIsDisplayed()
            val review = onNodeWithTag("attachmentReview").fetchSemanticsNode().boundsInRoot
            val composer = onNodeWithTag("composerField").fetchSemanticsNode().boundsInRoot
            assertTrue("Review is above the same chat composer", review.bottom <= composer.top + 1f)
            waitForIdle()
            val shot = onRoot(useUnmergedTree = true).captureToImage().asAndroidBitmap()
            try {
                File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "video-attachment-review.png").outputStream().use {
                    check(shot.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { shot.recycle() }
            onNodeWithTag("composerField").performTextInput("Видео с подписью")
            onNodeWithTag("attachmentSendBatch").performClick()
            runOnIdle {
                assertEquals(listOf(Triple("fast.mp4", "video", "Видео с подписью"), Triple("tail.mp4", "document", "")), gateway.sends)
            }
            onNodeWithTag("attachmentReview").assertDoesNotExist()
        } finally { root.deleteRecursively() }
    }
}

private class VideoAttachmentWorkspaceFixture : Telegram {
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    override val supportsPhotoAttachments = true
    override val supportsVideoAttachments = true
    val sends = mutableListOf<Triple<String, String, String>>()
    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId: Int, apiHash: String) = error("No real account")
    override suspend fun authenticate(step: LoginStep, value: String) = error("No real account")
    override suspend fun chats() = listOf(ChatRow(42L, "Video fixture"))
    override suspend fun open(chat: Long) {}
    override suspend fun history(chat: Long) = listOf(TextRow(1L, "Synthetic history", false))
    override suspend fun leave(chat: Long) {}
    override suspend fun send(chat: Long, text: String) = error("Expected attachment")
    override suspend fun sendAttachment(chat: Long, document: LocalDocument, asPhoto: Boolean, expectedAuthEpoch: Long?,
        caption: String, replyTo: Long?, canDispatch: () -> Boolean) {
        check(chat == 42L && canDispatch() && !asPhoto && document.video != null)
        sends += Triple(document.displayName, "document", caption)
    }
    override suspend fun sendVideoAttachment(chat: Long, document: LocalDocument, expectedAuthEpoch: Long?,
        caption: String, replyTo: Long?, canDispatch: () -> Boolean) {
        check(chat == 42L && canDispatch() && document.video != null)
        sends += Triple(document.displayName, "video", caption)
    }
    override suspend fun shutdown() {}
    override fun close() {}
}
