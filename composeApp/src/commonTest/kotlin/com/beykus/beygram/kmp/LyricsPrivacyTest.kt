package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.music.CatalogVisibility
import com.beykus.beygram.kmp.music.Provider
import com.beykus.beygram.kmp.music.lyrics.ui.toLyricsTrack
import kotlin.test.*

class LyricsPrivacyTest {
    @Test fun onlyConfirmedProviderScopeAllowsLyricsLookup() {
        val local = QueueTrack(key = "yandex:123:0", title = "test", artist = "test", media = MusicMedia.Local("/fixture/privacy.wav"))
        assertNull(local.toLyricsTrack(local.title, local.artist, 12_000))
        val sc = local.copy(key = "soundcloud:123:0", media = null, catalogProvider = Provider.SOUNDCLOUD)
        assertNull(sc.toLyricsTrack(sc.title, sc.artist, 12_000))
        assertNull(sc.copy(catalogVisibility = CatalogVisibility.PRIVATE).toLyricsTrack(sc.title, sc.artist, 12_000))
        val public = assertNotNull(sc.copy(catalogVisibility = CatalogVisibility.PUBLIC).toLyricsTrack(sc.title, sc.artist, 12_000))
        assertEquals(Provider.SOUNDCLOUD, public.provider)
        assertTrue(public.externalLookupPublic)
        val yandex = assertNotNull(local.copy(media = null, catalogProvider = Provider.YANDEX).toLyricsTrack(local.title, local.artist, 12_000))
        assertEquals("123", yandex.providerId)
        assertFalse(yandex.externalLookupPublic)
    }
}
