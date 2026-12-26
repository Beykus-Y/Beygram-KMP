package com.beykus.beygram.kmp.ghost

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class GhostModeConfigCodecTest {
    @Test fun roundTripsPresetsArchiveFlagsAndChatExceptions() {
        val configs = listOf(
            GhostModeConfig.Normal,
            GhostModeConfig.HiddenReading,
            GhostModeConfig.Maximum,
            GhostModeConfig.FailClosed,
            GhostModeConfig(
                hideReadReceipts = true,
                hideTyping = false,
                hideOnline = true,
                hideOpenContent = true,
                hideStoryViews = false,
                preserveDeletedMessages = true,
                preserveEditedMessages = true,
                chats = mapOf(-1001234567890L to GhostChatException.Block, 42L to GhostChatException.Allow),
                failClosed = false,
            ),
        )
        for (config in configs) {
            val encoded = GhostModeConfigCodec.encode(config)
            assertEquals(config.sanitized(), GhostModeConfigCodec.decode(encoded), encoded)
        }
    }

    @Test fun encodingIsStableAndSortsChatIds() {
        val first = GhostModeConfig(
            hideTyping = true,
            chats = mapOf(9L to GhostChatException.Allow, -5L to GhostChatException.Block, 2L to GhostChatException.Allow),
        )
        val second = first.copy(chats = linkedMapOf(2L to GhostChatException.Allow, 9L to GhostChatException.Allow, -5L to GhostChatException.Block))
        val a = GhostModeConfigCodec.encode(first)
        val b = GhostModeConfigCodec.encode(second)
        assertEquals(a, b)
        assertTrue(a.startsWith(GhostModeConfigCodec.HEADER))
        assertTrue(a.indexOf("chat:-5=") < a.indexOf("chat:2="))
        assertTrue(a.indexOf("chat:2=") < a.indexOf("chat:9="))
    }

    @Test fun inheritExceptionsAreNeverPersisted() {
        val encoded = GhostModeConfigCodec.encode(
            GhostModeConfig(chats = mapOf(1L to GhostChatException.Inherit, 2L to GhostChatException.Block))
        )
        assertTrue("chat:1=" !in encoded)
        assertEquals(mapOf(2L to GhostChatException.Block), GhostModeConfigCodec.decode(encoded).chats)
    }

    @Test fun corruptOrUnknownDocumentsAreRejected() {
        val invalid = listOf(
            "",
            "not-a-header",
            GhostModeConfigCodec.HEADER + "\nunknown_key=true",
            GhostModeConfigCodec.HEADER + "\nhide_typing=yes",
            GhostModeConfigCodec.HEADER + "\nhide_typing=true\nhide_typing=false",
            GhostModeConfigCodec.HEADER + "\nchat:abc=Block",
            GhostModeConfigCodec.HEADER + "\nchat:1=Inherit",
            GhostModeConfigCodec.HEADER + "\nchat:1=Unknown",
            GhostModeConfigCodec.HEADER + "\nhide_typing",
            GhostModeConfigCodec.HEADER + "\n= true",
        )
        for (raw in invalid) {
            assertFailsWith<IllegalArgumentException>("Expected rejection for: $raw") {
                GhostModeConfigCodec.decode(raw)
            }
        }
    }
}
