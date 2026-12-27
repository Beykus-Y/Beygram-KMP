package com.beykus.beygram.kmp

import kotlin.test.*

internal fun id3Number(n: Int, syncsafe: Boolean): ByteArray =
    ByteArray(4) { i -> ((n ushr ((3 - i) * (if (syncsafe) 7 else 8))) and (if (syncsafe) 127 else 255)).toByte() }

internal fun id3ArtworkFrameHeader(name: String, size: Int, version: Int, flags: Int = 0): ByteArray =
    name.encodeToByteArray() + id3Number(size, version == 4) + byteArrayOf(0, flags.toByte())

internal fun id3ArtworkTagHeader(size: Int, version: Int, flags: Int = 0): ByteArray =
    "ID3".encodeToByteArray() + byteArrayOf(version.toByte(), 0, flags.toByte()) + id3Number(size, true)

internal fun id3ApicBody(image: ByteArray, mime: String = "image/png", encoding: Int = 0): ByteArray =
    byteArrayOf(encoding.toByte()) + mime.encodeToByteArray() + byteArrayOf(0, 3) +
        (if (encoding == 1 || encoding == 2) byteArrayOf(0, 0) else byteArrayOf(0)) + image

internal fun embeddedId3Fixture(image: ByteArray, version: Int = 3): ByteArray {
    val apic = id3ApicBody(image)
    val frame = id3ArtworkFrameHeader("APIC", apic.size, version) + apic
    return id3ArtworkTagHeader(frame.size, version) + frame
}

class EmbeddedTrackArtworkTest {
    // Parser-only sentinel; real PNG decode is covered by the Desktop source/UI test.
    private val png = byteArrayOf(-119,80,78,71,13,10,26,10) + ByteArray(16)
    private fun parse(file: ByteArray, read: ((Int) -> Unit)? = null): EmbeddedPicture? =
        readEmbeddedId3Picture(file.size.toLong()) { pos, dest ->
            read?.invoke(dest.size)
            if (pos < 0 || pos + dest.size > file.size) false
            else { file.copyInto(dest, 0, pos.toInt(), pos.toInt() + dest.size); true }
        }

    @Test fun v23AndV24ReturnExactPictureBytesIncludingUtf16Description() {
        for (version in 3..4) {
            for (encoding in 0..3) {
                val body = id3ApicBody(png, encoding = encoding)
                val frame = id3ArtworkFrameHeader("APIC", body.size, version) + body
                val result = assertNotNull(parse(id3ArtworkTagHeader(frame.size,version) + frame))
                assertEquals("image/png", result.mime)
                assertContentEquals(png, result.bytes)
            }
        }
        val jpeg = byteArrayOf(-1,-40,1,2,-1,-39)
        val body = id3ApicBody(jpeg, "image/jpeg")
        val frame = id3ArtworkFrameHeader("APIC", body.size,3) + body
        assertContentEquals(jpeg, assertNotNull(parse(id3ArtworkTagHeader(frame.size,3) + frame)).bytes)
    }

    @Test fun aLargeUnrelatedFrameIsSkippedNotRead() {
        val skip = 24 * 1024 * 1024
        val body = id3ApicBody(png)
        val first = id3ArtworkFrameHeader("GEOB",skip,4)
        val secondOffset = 20L + skip
        val second = id3ArtworkFrameHeader("APIC",body.size,4)
        val tag = id3ArtworkTagHeader(first.size + skip + second.size + body.size,4)
        val source = mapOf(0L to tag, 10L to first, secondOffset to second, (secondOffset + 10) to body)
        val reads = mutableListOf<Int>()
        val result = readEmbeddedId3Picture(secondOffset + 10 + body.size) { pos, dest ->
            reads += dest.size
            source[pos]?.takeIf { it.size == dest.size }?.copyInto(dest) != null
        }
        assertContentEquals(png,assertNotNull(result).bytes)
        assertEquals(listOf(10,10,10,body.size), reads)
        assertTrue(reads.sum() < 100) // skip 24 MiB by position, allocate only actual APIC body
    }

    @Test fun largerThanLimitsTruncatedFlagsAndExternalReferencesFailClosed() {
        val valid = embeddedId3Fixture(png)
        for (flag in listOf(0x10,0x20,0x40,0x80)) {
            assertNull(parse(valid.copyOf().apply { this[5] = flag.toByte() }))
        }
        assertNull(parse(valid.copyOf().apply { this[6] = 0x80.toByte() }))
        assertNull(parse(valid.copyOf(valid.size - 1)))
        assertNull(parse(valid.copyOf().apply { this[19] = 0x02 }))
        val badBodies = listOf(id3ApicBody(png,"-->"), id3ApicBody(png, "image/webp"),
            id3ApicBody(png,"image/jpeg"), id3ApicBody(png).apply { this[0] = 5 })
        for (body in badBodies) {
            val frame = id3ArtworkFrameHeader("APIC",body.size,4) + body
            assertNull(parse(id3ArtworkTagHeader(frame.size,4) + frame))
        }
        val huge = MAX_ID3_ARTWORK_FRAME_BYTES + 1
        val header = id3ArtworkTagHeader(huge + 10,4)
        var calls = 0
        assertNull(readEmbeddedId3Picture(huge + 20L) { pos,dest ->
            calls++
            when (pos) {
                0L -> header.copyInto(dest)
                10L -> id3ArtworkFrameHeader("APIC",huge,4).copyInto(dest)
                else -> error("Oversized APIC allocation/read")
            }
            true
        })
        assertEquals(2,calls)
        assertFalse(validEmbeddedArtworkSize(2049,10))
        assertFalse(validEmbeddedArtworkSize(100,0))
        assertTrue(validEmbeddedArtworkSize(2048,2048))
    }

    @Test fun frameCountIsHardBounded() {
        val size = (MAX_ID3_ARTWORK_FRAMES + 1) * 11
        var calls = 0
        assertNull(readEmbeddedId3Picture(size + 10L) { pos,dest ->
            calls++
            if (pos == 0L) id3ArtworkTagHeader(size,3).copyInto(dest)
            else id3ArtworkFrameHeader("GEOB",1,3).copyInto(dest)
            true
        })
        assertEquals(MAX_ID3_ARTWORK_FRAMES + 1,calls)
    }
}
