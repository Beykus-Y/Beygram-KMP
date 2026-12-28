package com.beykus.beygram.kmp

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import java.nio.file.Files
import kotlin.coroutines.CoroutineContext
import kotlin.test.*

class TelegramLocalPlaylistNativeTest {
    // A native Compose window has its own continuation dispatcher. Model a
    // retired window by holding all of its queued continuations until after
    // another live store has read the same atomic record.
    private class PausedCallerDispatcher : CoroutineDispatcher() {
        private var paused = false
        private val pending = ArrayList<Pair<CoroutineContext, Runnable>>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            val held = synchronized(this) {
                if (paused) { pending.add(context to block); true } else false
            }
            if (!held) Dispatchers.Default.dispatch(context, block)
        }
        fun pause() = synchronized(this) { paused = true }
        fun resume() {
            val queued = synchronized(this) {
                paused = false
                pending.toList().also { pending.clear() }
            }
            for ((context, block) in queued) Dispatchers.Default.dispatch(context, block)
        }
    }

    @Test fun retiredCallerDispatcherCannotStrandGlobalPlaylistDiskFence() = runBlocking {
        val dispatcher = PausedCallerDispatcher()
        val window = CoroutineScope(Job() + dispatcher)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val disk = object : TelegramRecentStorage {
            val records = mutableMapOf<Long, String>()
            val pending = mutableMapOf<Long, String>()
            override suspend fun read(owner: Long) = records[owner]
            override suspend fun write(owner: Long, value: String) {
                if (value.contains("Cancelled candidate")) {
                    entered.complete(Unit)
                    release.await()
                }
                records[owner] = value
            }
            override suspend fun clear(owner: Long) { records.remove(owner) }
            override suspend fun readJournal(owner: Long) = pending[owner]
            override suspend fun writeJournal(owner: Long, value: String) { pending[owner] = value }
            override suspend fun clearJournal(owner: Long) { pending.remove(owner) }
        }
        val store = TelegramLocalPlaylistStore(disk)
        val id = assertIs<TelegramPlaylistWrite.Applied>(store.create(99, "Committed") { true }).id
        val abandoned = window.launch { store.rename(99, id, "Cancelled candidate") { true } }
        try {
            withTimeout(5_000) { entered.await() }
            dispatcher.pause()
            abandoned.cancel()
            release.complete(Unit)
            // Do not drain the retired caller dispatcher. The guarded write must
            // roll back and release its process-wide lock on its own lifetime.
            withTimeout(5_000) {
                val reopened = TelegramLocalPlaylistStore(disk)
                assertEquals("Committed", assertNotNull(reopened.load(99) { true }).playlists.single().title)
                assertFalse(disk.pending.containsKey(99))
                assertFalse(disk.records.getValue(99).contains("Cancelled candidate"))
                assertIs<TelegramPlaylistWrite.Applied>(reopened.rename(99, id, "Recovered") { true })
                assertEquals("Recovered", assertNotNull(reopened.load(99) { true }).playlists.single().title)
            }
        } finally {
            release.complete(Unit)
            dispatcher.resume()
            window.cancel()
            withTimeout(5_000) { abandoned.join() }
        }
    }

    private fun audioMessage(id: Long, chat: Long, file: Int, title: String) =
        tdMessageBase(id, chat, buildJsonObject {
            put("@type", "messageAudio")
            put("audio", buildJsonObject {
                put("@type", "audio")
                put("duration", 4)
                put("title", title)
                put("performer", "Offline fixture")
                put("file_name", "fixture.wav")
                put("mime_type", "audio/wav")
                put("audio", tdFileJson(file, 100))
            })
            put("caption", tdFormattedText())
        })

    @Test fun realNativePlaylistOriginsReopenInOrderAndRetireOnDeleteTimerProtectionAndProbe() = runBlocking {
        val root = Files.createTempDirectory("beygram-local-playlist")
        val fixture = EngineTdFixture()
        val td = TdGateway(root.toString(), fixture)
        try {
            withTimeout(25_000) {
                loginEngineGatewayToReady(td)
                val gateway = td.telegramMusicGateway
                val id = assertNotNull(gateway.identity.first { it?.owner == 99L })
                fixture.emitConnectionState("connectionStateReady")
                gateway.connected.first { it }
                val deleted = audioMessage(301,42,27,"Deleted fixture")
                val timer = audioMessage(302,43,28,"Timer fixture")
                val protected = audioMessage(303,44,29,"Protected fixture")
                val safe = audioMessage(304,45,30,"Safe fixture")
                for ((chat, message) in listOf(42L to deleted, 43L to timer, 44L to protected, 45L to safe))
                    fixture.chatHistories[chat] = mutableListOf(message)
                fixture.musicSearchPages["playlist" to ""] =
                    EngineTdFixture.MusicSearchFixturePage(listOf(deleted, timer, protected, safe))
                val search = assertNotNull(gateway.openLibrarySearch("playlist", id))
                val rows = assertIs<TelegramMusicLibraryResult.Page>(search.loadNext()).rows
                assertEquals(listOf(301L,302L,303L,304L), rows.map { it.origin.message })
                fun current() = gateway.currentIdentity() == id
                val folder = root.resolve("private-playlists")
                val store = TelegramLocalPlaylistStore(DesktopTelegramRecentStorage(folder))
                val list = assertIs<TelegramPlaylistWrite.Applied>(store.create(id.owner, "Fixture playlist", ::current)).id
                for (row in rows.reversed()) assertIs<TelegramPlaylistWrite.Applied>(store.add(id, list, search, row, ::current))
                search.close()
                val reopened = TelegramLocalPlaylistStore(DesktopTelegramRecentStorage(folder))
                val saved = assertNotNull(reopened.load(id.owner, ::current)).playlists.single()
                assertEquals(rows.reversed().map { it.origin }, saved.origins)
                val reopenedSource = assertNotNull(gateway.openRecentLibrary(saved.origins, id))
                val rendered = assertIs<TelegramMusicLibraryResult.Page>(reopenedSource.loadNext()).rows
                assertEquals(saved.origins, rendered.map { it.origin })
                assertEquals(1, fixture.requestsOf("searchMessages").size, "Reopen should not search again")
                assertTrue(fixture.requestsOf("downloadFile").isEmpty())
                assertTrue(fixture.requestsOf("getFile").isEmpty())

                val receipts = assertNotNull(gateway.denialReceipts)
                fixture.emitDelete(42, listOf(301))
                reopenedSource.validity.first { !it }
                assertFalse(reopenedSource.validRow(rendered.last()))
                fixture.chatHistories[43] = mutableListOf(JsonObject(timer + ("auto_delete_in" to JsonPrimitive(5.0))))
                // Fresh metadata-only GetMessage denies this even without Update.
                val timerSource = assertNotNull(gateway.openRecentLibrary(listOf(saved.origins[2]), id))
                assertTrue(assertIs<TelegramMusicLibraryResult.Page>(timerSource.loadNext()).rows.isEmpty())
                timerSource.close()
                fixture.emitChatHasProtectedContent(44, true)
                val observed = receipts.first { h -> setOf(42L,43L,44L).all { chat -> h.events.any { it.identity == id && it.chat == chat } } }
                assertTrue(reopened.removeDenied(id, observed.events.toSet(), ::current))
                val final = assertNotNull(reopened.load(id.owner, ::current)).playlists.single()
                assertEquals(listOf(TelegramMusicOrigin(99,45,304)), final.origins)
                reopenedSource.close()

                val lastSource = assertNotNull(gateway.openRecentLibrary(final.origins, id))
                val lastRow = assertIs<TelegramMusicLibraryResult.Page>(lastSource.loadNext()).rows.single()
                fixture.deferNextGetMe = true
                fixture.emitAuth("authorizationStateReady")
                while (fixture.deferredGetMe == null) delay(10)
                assertFalse(lastSource.validRow(lastRow))
                assertEquals(TelegramPlaylistWrite.Refused.Unavailable, reopened.add(id, list, lastSource, lastRow, ::current))
                fixture.answerDeferredGetMe()
                val next = assertNotNull(gateway.identity.first { it?.owner == 99L && it != id })
                assertFalse(lastSource.validRow(lastRow))
                assertNull(gateway.openRecentLibrary(final.origins, next.copy(owner = 100L)))
                assertEquals(final, assertNotNull(reopened.load(next.owner) { gateway.currentIdentity() == next }).playlists.single())
                assertTrue(fixture.requestsOf("downloadFile").isEmpty())
                assertTrue(fixture.requestsOf("getFile").isEmpty())
                lastSource.close()
            }
        } finally {
            try { withContext(NonCancellable) { withTimeout(4_000) { td.shutdown() } } }
            finally { fixture.finish(); root.toFile().deleteRecursively() }
        }
    }
}
