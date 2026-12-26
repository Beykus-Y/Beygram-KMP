package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.folders.ChatListFilterTarget
import com.beykus.beygram.kmp.folders.ChatListProjection
import com.beykus.beygram.kmp.folders.FolderChatItem
import io.xbot.tdlib.TdLib
import io.xbot.tdlib.TdLibUnavailableException
import io.xbot.tdlib.TdLogMessageHandler
import io.xbot.tdlib.api.Error as TdApiError
import io.xbot.tdlib.client.TdException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration

@OptIn(ExperimentalCoroutinesApi::class)
class TdEngineParityTest {

    // -------------------------------------------------------------------------
    // 1. File Downloader: Fast/Bulk Lanes, Priority Ordering, Concurrency Limit
    // -------------------------------------------------------------------------

    @Test
    fun smallAssetsDoNotStallBehindSaturatedBulkDownloads() = runTest {
        val started = mutableListOf<Int>()
        val activeBulk = mutableSetOf<Int>()
        var maxBulkConcurrent = 0

        val media = ChatMediaDownloads(
            scope = backgroundScope,
            permitted = { true },
            request = { ref ->
                started += ref.fileId
                if (ref.kind == ChatMediaKind.Document) {
                    activeBulk += ref.fileId
                    if (activeBulk.size > maxBulkConcurrent) maxBulkConcurrent = activeBulk.size
                }
                ChatMediaFile(ref.fileId, ref.sizeBytes, 0L, active = true, complete = false, privatePath = "p-${ref.fileId}")
            },
            cancel = { id -> activeBulk.remove(id) },
            bytes = { ref, _ ->
                activeBulk.remove(ref.fileId)
                byteArrayOf(ref.fileId.toByte())
            },
            fastConcurrency = 2,
            bulkConcurrency = 1,
        )

        val doc1 = ChatMediaRef(1, 101, ChatMediaKind.Document, 5_000_000, canDownload = true)
        val doc2 = ChatMediaRef(1, 102, ChatMediaKind.Document, 5_000_000, canDownload = true)
        val avatar = ChatMediaRef(1, 201, ChatMediaKind.Avatar, 12_000, canDownload = true)
        val thumb = ChatMediaRef(1, 202, ChatMediaKind.Thumbnail, 18_000, canDownload = true)

        val d1Job = backgroundScope.launch { media.observe(doc1).collect {} }
        val d2Job = backgroundScope.launch { media.observe(doc2).collect {} }
        testScheduler.runCurrent()

        // Bulk concurrency is 1: only doc1 is active, doc2 is queued.
        assertEquals(listOf(101), started)
        assertEquals(1, maxBulkConcurrent)

        // Avatar and Thumbnail use the fast lane and start immediately while doc1 is still active!
        val avatarDone = async { media.observe(avatar).first { it is ChatMediaTransfer.Cached } }
        val thumbDone = async { media.observe(thumb).first { it is ChatMediaTransfer.Cached } }
        testScheduler.runCurrent()

        assertTrue(201 in started, "Avatar should not be blocked by active Document download")
        assertTrue(202 in started, "Thumbnail should not be blocked by active Document download")

        media.update(ChatMediaFile(201, 12_000, 12_000, active = false, complete = true, privatePath = "p-201"))
        media.update(ChatMediaFile(202, 18_000, 18_000, active = false, complete = true, privatePath = "p-202"))
        assertTrue(avatarDone.await() is ChatMediaTransfer.Cached)
        assertTrue(thumbDone.await() is ChatMediaTransfer.Cached)

        // Still only 1 bulk download active.
        assertEquals(1, maxBulkConcurrent)
        assertFalse(102 in started)

        // Complete doc1 -> doc2 now starts.
        media.update(ChatMediaFile(101, 5_000_000, 5_000_000, active = false, complete = true, privatePath = "p-101"))
        testScheduler.runCurrent()
        assertTrue(102 in started)

        d1Job.cancelAndJoin()
        d2Job.cancelAndJoin()
    }

    @Test
    fun higherPriorityPhotoPreemptsQueuedDocumentInBulkLane() = runTest {
        val started = mutableListOf<Int>()
        val media = ChatMediaDownloads(
            scope = backgroundScope,
            permitted = { true },
            request = { ref ->
                started += ref.fileId
                ChatMediaFile(ref.fileId, ref.sizeBytes, 0L, active = true, complete = false, privatePath = "p-${ref.fileId}")
            },
            cancel = {},
            bytes = { _, _ -> byteArrayOf(7) },
            fastConcurrency = 2,
            bulkConcurrency = 1,
        )

        val activeDoc = ChatMediaRef(1, 301, ChatMediaKind.Document, 2_000_000, canDownload = true)
        val queuedDoc = ChatMediaRef(1, 302, ChatMediaKind.Document, 2_000_000, canDownload = true)
        val queuedPhoto = ChatMediaRef(1, 303, ChatMediaKind.Photo, 500_000, canDownload = true)

        val j1 = backgroundScope.launch { media.observe(activeDoc).collect {} }
        testScheduler.runCurrent()
        assertEquals(listOf(301), started)

        // Queue low-priority document first, then higher-priority photo.
        val j2 = backgroundScope.launch { media.observe(queuedDoc).collect {} }
        testScheduler.runCurrent()
        val j3 = backgroundScope.launch { media.observe(queuedPhoto).collect {} }
        testScheduler.runCurrent()
        assertEquals(listOf(301), started)

        // Finish activeDoc -> photo (priority 24) must start before queuedDoc (priority 12).
        media.update(ChatMediaFile(301, 2_000_000, 2_000_000, active = false, complete = true, privatePath = "p-301"))
        testScheduler.runCurrent()
        assertEquals(listOf(301, 303), started)

        media.update(ChatMediaFile(303, 500_000, 500_000, active = false, complete = true, privatePath = "p-303"))
        testScheduler.runCurrent()
        assertEquals(listOf(301, 303, 302), started)

        j1.cancelAndJoin()
        j2.cancelAndJoin()
        j3.cancelAndJoin()
    }

    // -------------------------------------------------------------------------
    // 2. Deduplication, Cancellation, and Transient Retry
    // -------------------------------------------------------------------------

    @Test
    fun deduplicatesParallelRequestsForSameFileIdAndCancelsOnlyWhenAllLeave() = runTest {
        var nativeRequests = 0
        val cancelledIds = mutableListOf<Int>()
        val ref = ChatMediaRef(5, 555, ChatMediaKind.Photo, 1000, canDownload = true)

        val media = ChatMediaDownloads(
            scope = backgroundScope,
            permitted = { true },
            request = {
                nativeRequests++
                ChatMediaFile(it.fileId, 1000, 0, active = true, complete = false, privatePath = "p-555")
            },
            cancel = { cancelledIds += it },
            bytes = { _, _ -> byteArrayOf(1, 2, 3) },
        )

        val obs1 = backgroundScope.launch { media.observe(ref).collect {} }
        val obs2 = backgroundScope.launch { media.observe(ref).collect {} }
        testScheduler.runCurrent()

        assertEquals(1, nativeRequests)
        assertTrue(cancelledIds.isEmpty())

        obs1.cancelAndJoin()
        assertTrue(cancelledIds.isEmpty(), "Cancel must not fire while another observer is active")

        obs2.cancelAndJoin()
        assertEquals(listOf(555), cancelledIds)
    }

    @Test
    fun transientDownloadErrorRetriesAndSucceedsWhilePermanentErrorFailsImmediately() = runTest {
        var transientAttempts = 0
        var permanentAttempts = 0
        val refOk = ChatMediaRef(5, 601, ChatMediaKind.Avatar, 500, canDownload = true)
        val refDenied = ChatMediaRef(5, 602, ChatMediaKind.Avatar, 500, canDownload = true)

        val media = ChatMediaDownloads(
            scope = backgroundScope,
            permitted = { true },
            request = { ref ->
                when (ref.fileId) {
                    601 -> {
                        transientAttempts++
                        if (transientAttempts == 1) throw TdException(TdApiError(503, "Temporary unavailable"))
                        ChatMediaFile(601, 500, 500, active = false, complete = true, privatePath = "p-601")
                    }
                    else -> {
                        permanentAttempts++
                        throw TdException(TdApiError(403, "Forbidden"))
                    }
                }
            },
            cancel = {},
            bytes = { _, _ -> byteArrayOf(9, 9) },
            maxRetries = 2,
            retryBaseDelayMs = 10L,
        )

        val okResult = media.observe(refOk).first { it is ChatMediaTransfer.Cached }
        assertTrue(okResult is ChatMediaTransfer.Cached)
        assertEquals(2, transientAttempts)

        val deniedResult = media.observe(refDenied).first { it == ChatMediaTransfer.Failed }
        assertEquals(ChatMediaTransfer.Failed, deniedResult)
        assertEquals(1, permanentAttempts, "Permanent 403 error must not retry")
    }

    // -------------------------------------------------------------------------
    // 3. Chat List Pagination to 404, Throttling & Stable Sorting
    // -------------------------------------------------------------------------

    @Test
    fun chatListProjectionPreservesReferenceIdentityForUntouchedLists() {
        val projection = ChatListProjection()
        val c1 = FolderChatItem(id = 1, title = "A", order = 100, isPinned = false)
        val c2 = FolderChatItem(id = 2, title = "B", order = 200, isPinned = true)
        val initial = projection.update(mapOf(1L to c1, 2L to c2), folderIds = emptyList())
        assertEquals(listOf(2L, 1L), initial.main.map { it.id })

        // Re-running with equal items keeps the exact list instance.
        val unchanged = projection.update(mapOf(1L to c1.copy(), 2L to c2.copy()), folderIds = emptyList(), changedChatIds = setOf(1L))
        assertSame(initial.main, unchanged.main)
    }

    @Test
    fun chatListProjectionSplicesSortedNegativeAndExtremeIdsWithoutDuplicates() {
        val projection = ChatListProjection()
        val low = FolderChatItem(id = Long.MIN_VALUE, title = "low", order = 100L)
        val middle = FolderChatItem(id = -5L, title = "middle", order = 200L)
        val high = FolderChatItem(id = Long.MAX_VALUE, title = "high", order = 300L)
        val initial = projection.update(mapOf(low.id to low, middle.id to middle, high.id to high), emptyList())
        assertEquals(listOf(high.id, middle.id, low.id), initial.main.map { it.id })

        // Update both ends of the sorted changed-id array, retaining the middle.
        val changedLow = low.copy(order = 500L)
        val changedHigh = high.copy(order = 400L)
        val changed = projection.update(
            mapOf(low.id to changedLow, middle.id to middle, high.id to changedHigh), emptyList(),
            changedChatIds = setOf(high.id, low.id),
        )
        assertEquals(listOf(low.id, high.id, middle.id), changed.main.map { it.id })
        assertSame(middle, changed.main.last())
        val removed = projection.update(mapOf(middle.id to middle, high.id to changedHigh), emptyList())
        assertEquals(listOf(high.id, middle.id), removed.main.map { it.id })
    }

    @Test
    fun chatListLoadsTo404AndCoalescesBurstUpdatesWithStableOrder() = runTest {
        withContext(Dispatchers.Default) {
            withTimeout(15_000) {
                val fixture = ParityEngineTdFixture(chatCount = 5, historyCount = 0)
                val gateway = TdGateway("fixture-parity-chats", fixture)
                try {
                    gateway.start()
                    gateway.login.first { it == LoginStep.Ready }

                    // Page 1 (2 chats), Page 2 (2 chats), Page 3 (1 chat), Page 4 (404 -> hasMore=false)
                    gateway.loadMoreMainChats(2).getOrThrow()
                    assertEquals(listOf(1L, 2L), gateway.activeChats.value.map { it.id })
                    assertTrue(gateway.mainLoadState.value.hasMore)

                    gateway.loadMoreMainChats(2).getOrThrow()
                    assertEquals(listOf(1L, 2L, 3L, 4L), gateway.activeChats.value.map { it.id })

                    gateway.loadMoreMainChats(2).getOrThrow()
                    assertEquals(listOf(1L, 2L, 3L, 4L, 5L), gateway.activeChats.value.map { it.id })

                    gateway.loadMoreMainChats(2).getOrThrow()
                    assertFalse(gateway.mainLoadState.value.hasMore)

                    // Collect emissions during a rapid burst of 15 position updates.
                    val emissions = mutableListOf<List<Long>>()
                    val collector = launch {
                        gateway.activeChats.collect { list ->
                            emissions += list.map { it.id }
                        }
                    }
                    delay(50)
                    emissions.clear()

                    for (step in 1..15) {
                        fixture.emitChatPosition(chatId = 5L, order = 500L + step * 10L, pinned = step == 15)
                    }
                    // Wait for final state where chat 5 is pinned at top.
                    gateway.activeChats.first { it.firstOrNull()?.id == 5L && it.first().isPinned }
                    collector.cancelAndJoin()

                    // Burst of 15 updates should coalesce into significantly fewer emissions.
                    assertTrue(emissions.size < 10, "Expected burst coalescing, got ${emissions.size} emissions")
                    assertEquals(listOf(5L, 1L, 2L, 3L, 4L), gateway.activeChats.value.map { it.id })
                } finally {
                    gateway.shutdown()
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // 4. History Pagination, Short-Batch Multi-Fetch & Deduplication
    // -------------------------------------------------------------------------

    @Test
    fun historyMultiPageFillDeduplicatesAndPaginatesCleanly() = runTest {
        withContext(Dispatchers.Default) {
            withTimeout(15_000) {
                // Fixture returns at most 2 messages per GetChatHistory call (simulating short local-cache pages)
                val fixture = ParityEngineTdFixture(chatCount = 1, historyCount = 10, maxHistoryPerRpc = 2)
                val gateway = TdGateway("fixture-parity-history", fixture)
                try {
                    gateway.start()
                    gateway.login.first { it == LoginStep.Ready }

                    // Initial history(1) should multi-fetch up to 3 pages (6 messages: 5..10), deduplicated and chronological.
                    val latest = gateway.history(1L)
                    assertEquals(listOf(5L, 6L, 7L, 8L, 9L, 10L), latest.map { it.id })

                    val timeline = ChatTimeline()
                    timeline.refresh(latest)
                    assertEquals(5L, timeline.olderAnchor())

                    // Older page before 5 fetches remaining messages (1..4) across short batches.
                    val older = gateway.olderHistoryPage(1L, 5L)
                    assertEquals(listOf(1L, 2L, 3L, 4L), older.rows.map { it.id })
                    assertTrue(timeline.prepend(5L, older))
                    assertEquals((1L..10L).toList(), timeline.rows.map { it.id })

                    // Next older page before 1 returns empty -> reachedStart = true.
                    val endPage = gateway.olderHistoryPage(1L, 1L)
                    assertTrue(endPage.rows.isEmpty())
                    assertTrue(timeline.prepend(1L, endPage))
                    assertTrue(timeline.reachedStart)
                    assertEquals(null, timeline.olderAnchor())
                } finally {
                    gateway.shutdown()
                }
            }
        }
    }

    @Test
    fun timelineRetiresTempIdAndMergesLiveMessageWithoutDuplicatesOrGaps() {
        val timeline = ChatTimeline()
        timeline.refresh(
            listOf(
                TextRow(10L, "old", outgoing = false),
                TextRow(20L, "mid", outgoing = false),
                TextRow(999L, "sending...", outgoing = true, status = TextStatus.Pending),
            )
        )
        // Server confirms temp id 999 -> server id 30
        timeline.replaceMessageId(999L, TextRow(30L, "sending...", outgoing = true, status = TextStatus.Sent))
        assertEquals(listOf(10L, 20L, 30L), timeline.rows.map { it.id })

        // Live incoming message 31 arrives
        timeline.applyLiveMessage(TextRow(31L, "hi", outgoing = false))
        assertEquals(listOf(10L, 20L, 30L, 31L), timeline.rows.map { it.id })

        // Duplicate delivery of message 31 with older/equal revision does not duplicate
        timeline.applyLiveMessage(TextRow(31L, "hi", outgoing = false))
        assertEquals(listOf(10L, 20L, 30L, 31L), timeline.rows.map { it.id })
    }

    // -------------------------------------------------------------------------
    // 5. TDLib Parameters & Connection State
    // -------------------------------------------------------------------------

    @Test
    fun configureSetsDatabaseFlagsAndTracksConnectionState() = runTest {
        withContext(Dispatchers.Default) {
            withTimeout(15_000) {
                val fixture = ParityEngineTdFixture(chatCount = 0, historyCount = 0, startAtAppKeys = true)
                val gateway = TdGateway("fixture-parity-params", fixture)
                try {
                    gateway.start()
                    gateway.login.first { it == LoginStep.AppKeys }
                    gateway.configure(12345, "0123456789abcdef0123456789abcdef")

                    val params = fixture.requests.first { it["@type"]?.jsonPrimitive?.content == "setTdlibParameters" }
                    assertEquals(true, params["use_file_database"]?.jsonPrimitive?.content?.toBoolean())
                    assertEquals(true, params["use_chat_info_database"]?.jsonPrimitive?.content?.toBoolean())
                    assertEquals(true, params["use_message_database"]?.jsonPrimitive?.content?.toBoolean())

                    val optimizer = fixture.requests.firstOrNull {
                        it["@type"]?.jsonPrimitive?.content == "setOption" &&
                            it["name"]?.jsonPrimitive?.content == "use_storage_optimizer"
                    }
                    assertTrue(optimizer != null, "Expected use_storage_optimizer option to be set")

                    fixture.emitConnectionState("connectionStateConnecting")
                    gateway.connectionState.first { it == TdConnectionStatus.Connecting }
                    fixture.emitConnectionState("connectionStateReady")
                    gateway.connectionState.first { it == TdConnectionStatus.Ready }
                } finally {
                    gateway.shutdown()
                }
            }
        }
    }
}

private class ParityEngineTdFixture(
    chatCount: Int,
    private val historyCount: Int,
    private val maxHistoryPerRpc: Int = 50,
    private val startAtAppKeys: Boolean = false,
) : TdLib {
    private data class ChatEntry(val id: Long, var order: Long, var pinned: Boolean)

    val requests = mutableListOf<JsonObject>()
    private val events = Channel<String>(Channel.UNLIMITED)
    private val chats = linkedMapOf<Long, ChatEntry>()
    private val loadedMain = mutableSetOf<Long>()

    init {
        for (i in 1..chatCount) {
            val id = i.toLong()
            chats[id] = ChatEntry(id, order = (chatCount - i + 1) * 100L, pinned = false)
        }
    }

    private fun emitAuth(type: String) {
        events.trySend("""{"@type":"updateAuthorizationState","@client_id":1,"authorization_state":{"@type":"$type"}}""")
    }

    fun emitConnectionState(type: String) {
        events.trySend("""{"@type":"updateConnectionState","@client_id":1,"state":{"@type":"$type"}}""")
    }

    fun emitChatPosition(chatId: Long, order: Long, pinned: Boolean) {
        val entry = chats.getValue(chatId)
        entry.order = order
        entry.pinned = pinned
        val event = buildJsonObject {
            put("@client_id", 1)
            put("@type", "updateChatPosition")
            put("chat_id", chatId)
            put("position", buildJsonObject {
                put("@type", "chatPosition")
                put("list", buildJsonObject { put("@type", "chatListMain") })
                put("order", order)
                put("is_pinned", pinned)
            })
        }
        events.trySend(event.toString())
    }

    private fun sortedMainIds(): List<Long> = chats.values
        .filter { it.order > 0L }
        .sortedWith(compareByDescending<ChatEntry> { it.pinned }.thenByDescending { it.order }.thenByDescending { it.id })
        .map { it.id }

    private fun chatJson(entry: ChatEntry): JsonObject = buildJsonObject {
        put("@type", "chat")
        put("id", entry.id)
        put("title", "Chat ${entry.id}")
        put("type", buildJsonObject { put("@type", "chatTypePrivate"); put("user_id", entry.id) })
        put("positions", buildJsonArray {
            add(buildJsonObject {
                put("@type", "chatPosition")
                put("list", buildJsonObject { put("@type", "chatListMain") })
                put("order", entry.order)
                put("is_pinned", entry.pinned)
            })
        })
        for ((key, type) in listOf(
            "permissions" to "chatPermissions",
            "notification_settings" to "chatNotificationSettings",
            "available_reactions" to "chatAvailableReactionsAll",
            "video_chat" to "videoChat",
        )) put(key, buildJsonObject { put("@type", type) })
    }

    private fun messageJson(chatId: Long, id: Long): JsonObject = buildJsonObject {
        put("@type", "message")
        put("id", id)
        put("chat_id", chatId)
        put("is_outgoing", false)
        put("date", (1700000000L + id).toInt())
        put("sender_id", buildJsonObject { put("@type", "messageSenderUser"); put("user_id", 5L) })
        put("receiver_id", buildJsonObject { put("@type", "messageSenderUser"); put("user_id", 9L) })
        put("content", buildJsonObject {
            put("@type", "messageText")
            put("text", buildJsonObject { put("@type", "formattedText"); put("text", "msg $id") })
        })
    }

    override fun createClientId(): Int = 1

    override fun send(clientId: Int, request: String) {
        val json = Json.parseToJsonElement(request).jsonObject
        requests += json
        val kind = json.getValue("@type").jsonPrimitive.content
        val answer = buildJsonObject {
            put("@client_id", clientId)
            json["@extra"]?.let { put("@extra", it) }
            when (kind) {
                "getOption" -> {
                    put("@type", "optionValueString"); put("value", "1.8.71")
                }
                "loadChats" -> {
                    val limit = json["limit"]?.jsonPrimitive?.int ?: 50
                    val next = sortedMainIds().filterNot { it in loadedMain }.take(limit)
                    if (next.isEmpty()) {
                        put("@type", "error"); put("code", 404); put("message", "No more chats")
                    } else {
                        loadedMain += next
                        put("@type", "ok")
                    }
                }
                "getChats" -> {
                    val limit = json["limit"]?.jsonPrimitive?.int ?: 50
                    val ids = sortedMainIds().filter { it in loadedMain }.take(limit)
                    put("@type", "chats")
                    put("total_count", ids.size)
                    put("chat_ids", buildJsonArray { ids.forEach { add(JsonPrimitive(it)) } })
                }
                "getChat" -> {
                    val id = json.getValue("chat_id").jsonPrimitive.long
                    val entry = chats[id] ?: ChatEntry(id, 100L, false)
                    chatJson(entry).forEach { (k, v) -> put(k, v) }
                }
                "getChatHistory" -> {
                    val chatId = json.getValue("chat_id").jsonPrimitive.long
                    val fromId = json["from_message_id"]?.jsonPrimitive?.long ?: 0L
                    val reqLimit = (json["limit"]?.jsonPrimitive?.int ?: 50).coerceAtMost(maxHistoryPerRpc)
                    val allIds = (historyCount downTo 1).map { it.toLong() }
                    val pageIds = if (fromId == 0L) allIds.take(reqLimit) else allIds.filter { it < fromId }.take(reqLimit)
                    put("@type", "messages")
                    put("total_count", pageIds.size)
                    put("messages", buildJsonArray {
                        pageIds.forEach { add(messageJson(chatId, it)) }
                    })
                }
                else -> put("@type", "ok")
            }
        }
        events.trySend(answer.toString())
        when (kind) {
            "getOption" -> emitAuth(if (startAtAppKeys) "authorizationStateWaitTdlibParameters" else "authorizationStateReady")
            "setTdlibParameters" -> emitAuth("authorizationStateWaitPhoneNumber")
            "close" -> {
                emitAuth("authorizationStateClosed")
                events.close()
            }
        }
    }

    override suspend fun receive(timeout: Duration): String =
        events.receiveCatching().getOrNull() ?: throw TdLibUnavailableException("Fixture closed")

    override suspend fun execute(request: String): String = """{"@type":"ok"}"""
    override fun setLogMessageHandler(maxVerbosityLevel: Int, handler: TdLogMessageHandler?) {}
}
