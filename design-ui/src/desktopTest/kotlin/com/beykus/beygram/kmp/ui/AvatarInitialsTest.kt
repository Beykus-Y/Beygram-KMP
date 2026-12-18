package com.beykus.beygram.kmp.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class AvatarInitialsTest {
    @Test fun preservesEmojiAndCombinedGraphemes() {
        assertEquals("👩🏽‍🚀B", avatarInitials("👩🏽‍🚀 Beygram"))
        assertEquals("🇩🇪R", avatarInitials("🇩🇪 Room"))
        assertEquals("1️⃣", avatarInitials("1️⃣test"))
        assertEquals("E\u0301", avatarInitials("e\u0301mile"))
        assertEquals("?", avatarInitials("   "))
    }
}
