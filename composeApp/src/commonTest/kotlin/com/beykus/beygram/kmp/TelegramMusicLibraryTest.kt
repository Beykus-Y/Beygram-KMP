package com.beykus.beygram.kmp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class TelegramMusicLibraryTest {
    private val id = TelegramMusicIdentity(99,1,1)
    private fun origin(message: Long) = TelegramMusicOrigin(id.owner,42,message)
    private fun meta(file: Int) = TelegramMusicLibraryMetadata(file,"Fixture $file","",1000L)

    @Test fun retryPreservesCursorAndRowsCannotCrossSessions() = runTest {
        val current = MutableStateFlow(true)
        val offsets = mutableListOf<String>()
        val validated = mutableListOf<TelegramMusicOrigin>()
        var fail = true
        val search = OwnedTelegramMusicLibrarySearch(id,"tone",{ current.value },current,
            fetch = { offset,_ ->
                offsets += offset
                if (offset.isEmpty()) TelegramMusicLibraryRawPage(listOf(origin(1),origin(2),origin(1),origin(3).copy(owner=100)),"next")
                else TelegramMusicLibraryRawPage(listOf(origin(1),origin(4)),"next")
            },
            validate = { o,_ ->
                validated += o
                when {
                    o.message == 2L -> TelegramMusicLibraryValidation.Denied()
                    o.message == 4L && fail -> TelegramMusicLibraryValidation.Unavailable
                    else -> TelegramMusicLibraryValidation.Found(meta(o.message.toInt()))
                }
            })
        val first = assertIs<TelegramMusicLibraryResult.Page>(search.loadNext())
        assertEquals(listOf(origin(1)),first.rows.map { it.origin })
        assertTrue(first.hasMore)
        assertEquals(setOf(origin(1),origin(2)),validated.toSet())
        val issued = first.rows.single()
        assertTrue(search.validRow(issued))
        assertFalse(search.validRow(TelegramMusicLibraryRow(issued.origin,issued.metadata)))
        assertEquals(TelegramMusicLibraryResult.Unavailable,search.loadNext())
        fail = false
        val second = assertIs<TelegramMusicLibraryResult.Page>(search.loadNext())
        assertEquals(listOf(origin(4)),second.rows.map { it.origin })
        assertFalse(second.hasMore)
        assertEquals(listOf("","next","next"),offsets)
        assertTrue(search.validRow(issued))
        current.value = false
        assertFalse(search.validRow(issued))
        assertEquals(TelegramMusicLibraryResult.Invalidated,search.loadNext())
    }

    @Test fun lateVerificationCannotPublishAfterCloseOrIdentityChange() = runTest {
        val current = MutableStateFlow(true)
        val arrived = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val search = OwnedTelegramMusicLibrarySearch(id,"tone",{ current.value },current,
            fetch = { _,_ -> TelegramMusicLibraryRawPage(listOf(origin(1)),"") },
            validate = { _,_ -> arrived.complete(Unit); release.await(); TelegramMusicLibraryValidation.Found(meta(1)) })
        val pending = async { search.loadNext() }
        arrived.await()
        search.close()
        release.complete(Unit)
        assertEquals(TelegramMusicLibraryResult.Invalidated,pending.await())
        assertFalse(search.isCurrent())
    }
}
