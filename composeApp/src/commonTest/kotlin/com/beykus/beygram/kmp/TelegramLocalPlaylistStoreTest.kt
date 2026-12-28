package com.beykus.beygram.kmp

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class TelegramLocalPlaylistStoreTest {
    private val id = TelegramMusicIdentity(99, 1, 2)
    private val origin = TelegramMusicOrigin(99, -42, 17)
    private class Disk : TelegramRecentStorage {
        val records = mutableMapOf<Long, String>()
        val pending = mutableMapOf<Long, String>()
        var failWrites = false
        var afterWrite: (() -> Unit)? = null
        override suspend fun read(owner: Long) = records[owner]
        override suspend fun write(owner: Long, value: String) {
            check(!failWrites)
            records[owner] = value
            afterWrite?.invoke()
        }
        override suspend fun clear(owner: Long) { records.remove(owner) }
        override suspend fun readJournal(owner: Long) = pending[owner]
        override suspend fun writeJournal(owner: Long, value: String) { pending[owner] = value }
        override suspend fun clearJournal(owner: Long) { pending.remove(owner) }
    }

    private fun search() = OwnedTelegramMusicLibrarySearch(
        id, "fixture", { true }, MutableStateFlow(true),
        fetch = { _, _ -> TelegramMusicLibraryRawPage(listOf(origin), "") },
        validate = { _, _ -> TelegramMusicLibraryValidation.Found(TelegramMusicLibraryMetadata(27, "Synthetic metadata", "Private performer", 4000L)) },
    )

    @Test fun exactIssuedRowCanBelongToTwoListsAndDeletingDoesNotReuseIdentity() = runTest {
        val disk = Disk()
        val store = TelegramLocalPlaylistStore(disk)
        assertEquals(TelegramPlaylistWrite.Refused.InvalidTitle, store.create(99, "  ") { true })
        val a = assertIs<TelegramPlaylistWrite.Applied>(store.create(99, "  A  ") { true }).id
        val b = assertIs<TelegramPlaylistWrite.Applied>(store.create(99, "B") { true }).id
        val search = search()
        val row = assertIs<TelegramMusicLibraryResult.Page>(search.loadNext()).rows.single()
        val forged = TelegramMusicLibraryRow(row.origin, row.metadata)
        assertEquals(TelegramPlaylistWrite.Refused.Unavailable, store.add(id, a, search, forged) { true })
        assertEquals(TelegramPlaylistWrite.Refused.Unavailable, store.add(id.copy(probe = 3), a, search, row) { true })
        repeat(2) { assertIs<TelegramPlaylistWrite.Applied>(store.add(id, a, search, row) { true }) }
        assertIs<TelegramPlaylistWrite.Applied>(store.add(id, b, search, row) { true })
        val reopen = TelegramLocalPlaylistStore(disk)
        assertEquals(listOf(TelegramLocalPlaylist(a, "A", listOf(origin)), TelegramLocalPlaylist(b, "B", listOf(origin))),
            assertNotNull(reopen.load(99) { true }).playlists)
        assertTrue(assertNotNull(reopen.load(100) { true }).playlists.isEmpty())
        assertNull(reopen.load(99) { false })
        assertFalse(disk.records.getValue(99).contains("Synthetic metadata"))
        assertFalse(disk.records.getValue(99).contains("Private performer"))
        assertFalse(disk.records.getValue(99).contains("file"))
        assertIs<TelegramPlaylistWrite.Applied>(reopen.remove(99, a, origin) { true })
        assertEquals(listOf(emptyList(), listOf(origin)), assertNotNull(reopen.load(99) { true }).playlists.map { it.origins })
        search.close()
        assertEquals(TelegramPlaylistWrite.Refused.Unavailable, reopen.add(id, a, search, row) { true })
        assertIs<TelegramPlaylistWrite.Applied>(reopen.rename(99, b, "Renamed") { true })
        assertIs<TelegramPlaylistWrite.Applied>(reopen.delete(99, a) { true })
        val c = assertIs<TelegramPlaylistWrite.Applied>(reopen.create(99, "Replacement") { true }).id
        assertTrue(c > b)
        assertEquals(TelegramPlaylistWrite.Refused.Unavailable, reopen.rename(99, a, "Stale edit") { true })
        assertEquals(listOf("Renamed", "Replacement"), assertNotNull(reopen.load(99) { true }).playlists.map { it.title })
    }

    @Test fun retiredOwnerCannotCommitAndUnrecoverablePendingCandidateIsNeverPublished() = runTest {
        val disk = Disk()
        val store = TelegramLocalPlaylistStore(disk)
        val a = assertIs<TelegramPlaylistWrite.Applied>(store.create(99, "Last committed") { true }).id
        var current = true
        disk.afterWrite = {
            current = false
            disk.failWrites = true
            disk.afterWrite = null
        }
        assertEquals(TelegramPlaylistWrite.Refused.Unavailable, store.rename(99, a, "Retired candidate") { current })
        assertTrue(disk.records.getValue(99).contains("Retired candidate"))
        assertTrue(disk.pending.containsKey(99))
        val reopen = TelegramLocalPlaylistStore(disk)
        assertNull(reopen.load(99) { true })
        assertEquals(TelegramPlaylistWrite.Refused.Unavailable, reopen.create(99, "Blocked") { true })
        assertTrue(assertNotNull(reopen.load(100) { true }).playlists.isEmpty())
        disk.failWrites = false
        assertEquals("Last committed", assertNotNull(reopen.load(99) { true }).playlists.single().title)
        assertFalse(disk.pending.containsKey(99))
        disk.records[100] = disk.records[99]!!
        assertNull(reopen.load(100) { true }, "Copied owner data must not be interpreted by a different account")
    }
    @Test fun createFromIssuedRowIsAtomicAtRevocationAndDoesNotRequireAnExistingList() = runTest {
        val disk = Disk()
        val store = TelegramLocalPlaylistStore(disk)
        val session = search()
        val row = assertIs<TelegramMusicLibraryResult.Page>(session.loadNext()).rows.single()
        assertTrue(assertNotNull(store.load(99) { true }).playlists.isEmpty())
        val first = assertIs<TelegramPlaylistWrite.Applied>(
            store.createFromRow(id, "First from search", session, row) { true }).id
        assertEquals(listOf(TelegramLocalPlaylist(first, "First from search", listOf(origin))),
            assertNotNull(store.load(99) { true }).playlists)
        val second = assertIs<TelegramPlaylistWrite.Applied>(
            store.createFromRow(id, "Second from same row", session, row) { true }).id
        assertEquals(listOf(first, second), assertNotNull(store.load(99) { true }).playlists.map { it.id })
        assertEquals(TelegramPlaylistWrite.Refused.Unavailable,
            store.createFromRow(id.copy(probe = id.probe + 1), "Stale", session, row) { true })
        assertEquals(TelegramPlaylistWrite.Refused.Unavailable,
            store.createFromRow(id, "Forged", session, TelegramMusicLibraryRow(row.origin, row.metadata)) { true })
        disk.afterWrite = {
            disk.afterWrite = null
            session.close()
        }
        assertEquals(TelegramPlaylistWrite.Refused.Unavailable,
            store.createFromRow(id, "Revoked before commit", session, row) { true })
        assertEquals(listOf(first, second), assertNotNull(TelegramLocalPlaylistStore(disk).load(99) { true }).playlists.map { it.id })
        assertFalse(disk.pending.containsKey(99))
        assertFalse(disk.records.getValue(99).contains("Revoked"))
    }

    @Test fun unicodeTitleLimitUsesCodePointsAndRejectsMalformedUtf16OnCreateRenameAndRead() = runTest {
        val disk = Disk()
        val store = TelegramLocalPlaylistStore(disk)
        val emoji = "😀"
        val boundary = "a".repeat(79) + emoji
        assertEquals(boundary, localPlaylistTitleInput(boundary + "b"))
        assertEquals(emoji.repeat(41), localPlaylistTitleInput(emoji.repeat(41)))
        val id = assertIs<TelegramPlaylistWrite.Applied>(store.create(99, boundary + "b") { true }).id
        assertEquals(boundary, assertNotNull(TelegramLocalPlaylistStore(disk).load(99) { true }).playlists.single().title)
        val many = emoji.repeat(80)
        assertIs<TelegramPlaylistWrite.Applied>(store.rename(99, id, many + emoji) { true })
        assertEquals(many, assertNotNull(TelegramLocalPlaylistStore(disk).load(99) { true }).playlists.single().title)
        val invalid = listOf(0xD800.toChar().toString(), "abc" + 0xDC00.toChar(), boundary + 0xD800.toChar())
        for (malformed in invalid) {
            assertNull(localPlaylistTitleInput(malformed))
            assertNull(localPlaylistTitle(malformed))
            assertEquals(TelegramPlaylistWrite.Refused.InvalidTitle, store.create(99, malformed) { true })
            assertEquals(TelegramPlaylistWrite.Refused.InvalidTitle, store.rename(99, id, malformed) { true })
        }
        assertEquals(many, assertNotNull(store.load(99) { true }).playlists.single().title)
        // The JSON reader must reject a well-formed record carrying an isolated
        // UTF-16 surrogate rather than normalizing it to a different title.
        disk.records[99] = """{"version":1,"owner":99,"next_id":2,"playlists":[{"id":1,"title":"\ud800","origins":[]}]}"""
        assertNull(TelegramLocalPlaylistStore(disk).load(99) { true })
    }

}
