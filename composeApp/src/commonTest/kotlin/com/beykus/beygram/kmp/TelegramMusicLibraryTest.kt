package com.beykus.beygram.kmp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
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

    @Test fun sharedDenialDuringPageSuppressesPositiveAndRepeatedHistoryCannotReviveIt() = runTest {
        val history = MutableStateFlow(TelegramMusicDenialHistory())
        val allowed = origin(2).copy(chat=43)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val search = OwnedTelegramMusicLibrarySearch(id,"tone",{ true },history.map { true },
            fetch = { _,_ -> TelegramMusicLibraryRawPage(listOf(origin(1),allowed),"") },
            validate = { o,_ ->
                if (o.message == 1L) { entered.complete(Unit); release.await() }
                TelegramMusicLibraryValidation.Found(meta(o.message.toInt()))
            },
            sharedDenialsNow = { history.value.since(0L,id) })
        val pending = async { search.loadNext() }
        entered.await()
        val denial = TelegramMusicDenial(id,42,null)
        history.value = history.value.append(denial)
        release.complete(Unit)
        val row = assertIs<TelegramMusicLibraryResult.Page>(pending.await()).rows.single()
        assertEquals(allowed,row.origin)
        assertTrue(search.validRow(row))
        history.value = history.value.append(denial)
        assertEquals(2L,history.value.sequence)
        assertTrue(search.validRow(row))
        history.value = history.value.append(TelegramMusicDenial(id,43,null))
        assertFalse(search.validRow(row))
        assertEquals(TelegramMusicLibraryResult.Invalidated,search.loadNext())
    }

    @Test fun sharedDenialAtFinalPublicationCannotIssueStaleRow() = runTest {
        val history = MutableStateFlow(TelegramMusicDenialHistory())
        val reachedPublication = CompletableDeferred<Unit>()
        val publishNow = CompletableDeferred<Unit>()
        val search = OwnedTelegramMusicLibrarySearch(id,"tone",{ true },history.map { true },
            fetch = { _,_ -> TelegramMusicLibraryRawPage(listOf(origin(1)),"") },
            validate = { _,_ -> TelegramMusicLibraryValidation.Found(meta(1)) },
            sharedDenialsNow = { history.value.since(0L,id) },
            publish = { action ->
                reachedPublication.complete(Unit)
                publishNow.await()
                action()
            })
        val pending = async { search.loadNext() }
        reachedPublication.await()
        history.value = history.value.append(TelegramMusicDenial(id,42,null))
        publishNow.complete(Unit)
        val page = assertIs<TelegramMusicLibraryResult.Page>(pending.await())
        assertTrue(page.rows.isEmpty())
        assertFalse(page.hasMore)
    }

    @Test fun overflowOfSharedHistoryOrPrivateRetryLedgerFailsClosed() = runTest {
        val denial = TelegramMusicDenial(id,42,null)
        var history = TelegramMusicDenialHistory()
        repeat(TELEGRAM_LIBRARY_DENIAL_LIMIT) { history = history.append(denial) }
        assertEquals(setOf(denial),history.since(0L,id))
        assertEquals(TELEGRAM_LIBRARY_DENIAL_LIMIT,history.events.size)
        history = history.append(denial)
        assertNull(history.since(0L,id))
        assertEquals(setOf(denial),history.since(1L,id))
        assertEquals(emptySet<TelegramMusicDenial>(),history.since(history.sequence,id))
        assertEquals(emptySet<TelegramMusicDenial>(),history.since(history.sequence-1L,id.copy(owner=100)))
        val retired = history.copy(events=emptyList())
        assertNull(retired.since(history.sequence-1L,id))
        assertEquals(emptySet<TelegramMusicDenial>(),retired.since(history.sequence,id))

        var attempt = 0L
        val search = OwnedTelegramMusicLibrarySearch(id,"tone",{ true },MutableStateFlow(true),
            fetch = { _,_ ->
                attempt++
                TelegramMusicLibraryRawPage(listOf(origin(attempt),origin(10_000)),"")
            },
            validate = { o,_ ->
                if (o.message == 10_000L) TelegramMusicLibraryValidation.Unavailable
                else TelegramMusicLibraryValidation.Denied()
            })
        repeat(TELEGRAM_LIBRARY_DENIAL_LIMIT) {
            assertEquals(TelegramMusicLibraryResult.Unavailable,search.loadNext())
            assertTrue(search.isCurrent())
        }
        assertEquals(TelegramMusicLibraryResult.Invalidated,search.loadNext())
        assertFalse(search.isCurrent())
    }
}
