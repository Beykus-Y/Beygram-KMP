package com.beykus.beygram.kmp

import io.xbot.tdlib.api.Message
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ChatMediaSummaryTest {
    private val json = Json {
        classDiscriminator = "@type"
        ignoreUnknownKeys = true
        explicitNulls = false
        coerceInputValues = true
    }

    private fun decode(content: kotlinx.serialization.json.JsonObject): Message =
        json.decodeFromJsonElement(Message.serializer(), tdMessageBase(7, 42, content))

    private fun thumbnail(fileId: Int): kotlinx.serialization.json.JsonObject = buildJsonObject {
        put("@type", "thumbnail")
        put("format", buildJsonObject { put("@type", "thumbnailFormatJpeg") })
        put("width", 90)
        put("height", 90)
        put("file", tdFileJson(fileId, path = "thumb.jpg"))
    }

    @Test fun videoAnimationStickerAndVideoNoteMapToMediaSummary() {
        val video = decode(buildJsonObject {
            put("@type", "messageVideo")
            put("video", buildJsonObject {
                put("@type", "video")
                put("duration", 12)
                put("width", 640)
                put("height", 360)
                put("file_name", "clip.mp4")
                put("mime_type", "video/mp4")
                put("has_stickers", false)
                put("supports_streaming", true)
                put("thumbnail", thumbnail(501))
                put("video", tdFileJson(500, size = 5_000, path = "clip.mp4"))
            })
            put("caption", tdFormattedText("video caption"))
            put("has_spoiler", false)
            put("is_secret", false)
        })
        val videoSummary = assertNotNull(video.mediaSummary(allowed = true))
        assertEquals(ChatMediaKind.Document, videoSummary.kind)
        assertEquals("clip.mp4", videoSummary.name)
        assertEquals(12, videoSummary.durationSeconds)
        val videoFile = assertNotNull(videoSummary.file)
        assertTrue(videoFile.canDownload)
        assertEquals(500, videoFile.fileId)
        assertEquals(501, assertNotNull(videoSummary.thumbnail).fileId)
        assertTrue(video.isChatMedia())

        val animation = decode(buildJsonObject {
            put("@type", "messageAnimation")
            put("animation", buildJsonObject {
                put("@type", "animation")
                put("duration", 3)
                put("width", 320)
                put("height", 240)
                put("file_name", "loop.gif")
                put("mime_type", "image/gif")
                put("has_stickers", false)
                put("thumbnail", thumbnail(511))
                put("animation", tdFileJson(510, size = 4_000, path = "loop.gif"))
            })
            put("caption", tdFormattedText(""))
            put("has_spoiler", true)
            put("is_secret", false)
        })
        val animationSummary = assertNotNull(animation.mediaSummary(allowed = true))
        assertEquals(ChatMediaKind.Document, animationSummary.kind)
        assertEquals("loop.gif", animationSummary.name)
        assertEquals(3, animationSummary.durationSeconds)
        assertTrue(animationSummary.spoiler)
        assertEquals(511, assertNotNull(animationSummary.thumbnail).fileId)

        val sticker = decode(buildJsonObject {
            put("@type", "messageSticker")
            put("is_premium", false)
            put("sticker", buildJsonObject {
                put("@type", "sticker")
                put("id", 1L)
                put("set_id", 0L)
                put("width", 512)
                put("height", 512)
                put("emoji", "🔥")
                put("format", buildJsonObject { put("@type", "stickerFormatWebp") })
                put("full_type", buildJsonObject { put("@type", "stickerFullTypeRegular") })
                put("thumbnail", thumbnail(521))
                put("sticker", tdFileJson(520, size = 3_000, path = "sticker.webp"))
            })
        })
        val stickerSummary = assertNotNull(sticker.mediaSummary(allowed = true))
        assertEquals(ChatMediaKind.Document, stickerSummary.kind)
        assertTrue(assertNotNull(stickerSummary.file).canDownload)
        assertEquals(521, assertNotNull(stickerSummary.thumbnail).fileId)

        val webmSticker = decode(buildJsonObject {
            put("@type", "messageSticker")
            put("is_premium", false)
            put("sticker", buildJsonObject {
                put("@type", "sticker")
                put("id", 2L)
                put("set_id", 0L)
                put("width", 512)
                put("height", 512)
                put("emoji", "🎬")
                put("format", buildJsonObject { put("@type", "stickerFormatWebm") })
                put("full_type", buildJsonObject { put("@type", "stickerFullTypeRegular") })
                put("sticker", tdFileJson(522, size = 3_000, path = "sticker.webm"))
            })
        })
        assertFalse(assertNotNull(webmSticker.mediaSummary(allowed = true)?.file).canDownload)

        val videoNote = decode(buildJsonObject {
            put("@type", "messageVideoNote")
            put("is_viewed", false)
            put("is_secret", false)
            put("video_note", buildJsonObject {
                put("@type", "videoNote")
                put("duration", 14)
                put("waveform", "")
                put("length", 384)
                put("thumbnail", thumbnail(531))
                put("video", tdFileJson(530, size = 6_000, path = "note.mp4"))
            })
        })
        val noteSummary = assertNotNull(videoNote.mediaSummary(allowed = true))
        assertEquals(ChatMediaKind.Document, noteSummary.kind)
        assertEquals(14, noteSummary.durationSeconds)
        assertTrue(assertNotNull(noteSummary.file).canDownload)
        assertEquals(531, assertNotNull(noteSummary.thumbnail).fileId)
        assertTrue(videoNote.isChatMedia())
    }

    @Test fun notAllowedOrRestrictedContentHasNoDownloadableRefs() {
        val restricted = decode(buildJsonObject {
            put("@type", "messageVideo")
            put("video", buildJsonObject {
                put("@type", "video")
                put("duration", 12)
                put("width", 640)
                put("height", 360)
                put("file_name", "clip.mp4")
                put("mime_type", "video/mp4")
                put("has_stickers", false)
                put("supports_streaming", true)
                put("video", tdFileJson(500, size = 5_000, path = "clip.mp4"))
            })
            put("caption", tdFormattedText(""))
            put("is_secret", true)
        })
        val summary = assertNotNull(restricted.mediaSummary(allowed = true))
        assertFalse(assertNotNull(summary.file).canDownload)
        val denied = assertNotNull(restricted.mediaSummary(allowed = false))
        assertFalse(assertNotNull(denied.file).canDownload)
    }
}
