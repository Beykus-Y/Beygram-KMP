package com.beykus.beygram.kmp.accounts

import kotlin.test.*

class AndroidTelegramMusicPreferenceFileTest {
    @Test fun legacyAndSecondaryStoresNeverShareTheSameOwnerRecordOrJournalNamespace() {
        val first = "a-01234567-89ab-cdef-0123-456789abcdef"
        val second = "a-abcdef01-2345-6789-abcd-ef0123456789"
        assertEquals("telegram_music_resume_v1",androidTelegramMusicPreferenceFile(LEGACY_ACCOUNT_ID,false))
        assertEquals("telegram_music_recent_v1",androidTelegramMusicPreferenceFile(LEGACY_ACCOUNT_ID,true))
        assertEquals("telegram_music_resume_v1_$first",androidTelegramMusicPreferenceFile(first,false))
        assertEquals("telegram_music_recent_v1_$first",androidTelegramMusicPreferenceFile(first,true))
        assertEquals("telegram_music_playlists_v1",androidTelegramPlaylistPreferenceFile(LEGACY_ACCOUNT_ID))
        assertEquals("telegram_music_playlists_v1_$first",androidTelegramPlaylistPreferenceFile(first))
        val files = listOf(LEGACY_ACCOUNT_ID,first,second).flatMap { slot ->
            listOf(androidTelegramMusicPreferenceFile(slot,false),androidTelegramMusicPreferenceFile(slot,true),
                androidTelegramPlaylistPreferenceFile(slot))
        }
        // Identical numeric Telegram owner keys and pending:owner keys in
        // different slots or store kinds still address different private files.
        assertEquals(files.size,files.toSet().size)
        for (invalid in listOf("", "legacy/other", "$first/../legacy", "unknown", first.uppercase())) {
            assertFailsWith<IllegalArgumentException> { androidTelegramMusicPreferenceFile(invalid,true) }
            assertFailsWith<IllegalArgumentException> { androidTelegramMusicPreferenceFile(invalid,false) }
            assertFailsWith<IllegalArgumentException> { androidTelegramPlaylistPreferenceFile(invalid) }
        }
    }
}
