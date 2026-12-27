package com.beykus.beygram.kmp

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsProperties
import com.beykus.beygram.kmp.search.ChatSearchCriteria
import com.beykus.beygram.kmp.search.ChatSearchGateway
import com.beykus.beygram.kmp.search.ChatSearchHit
import com.beykus.beygram.kmp.search.ChatSearchPage
import com.beykus.beygram.kmp.search.ChatSearchSession
import com.beykus.beygram.kmp.search.ChatSearchWindow
import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ui.BeyGramTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class DesktopAppTest {
    @Test fun nativeAudioMiniPlayerSurvivesReturningToChat() {
        // Windows hosted images do not guarantee an audio endpoint. The audio CI job supplies an actual mixer.
        org.junit.Assume.assumeTrue("requires an audio mixer for native playback",System.getenv("BEYGRAM_MUSIC_SOUND_PROOF") == "1")
        runDesktopComposeUiTest(1120,720) {
            fun transport(label: String) = hasTestTag("miniPlayPause") and hasContentDescription(label) and isEnabled()
            fun canToggle(label: String) = onAllNodes(transport(label), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
            fun clock(): String? = onAllNodesWithTag("musicClock", useUnmergedTree = true)
                .fetchSemanticsNodes().singleOrNull()?.config?.get(SemanticsProperties.Text)?.singleOrNull()?.text

            setContent { App(DesktopFixture()) }
            onNodeWithContentDescription("Музыка").performClick()
            onNodeWithTag("musicPlayAfterglow").performClick()
            onNodeWithContentDescription("Назад к BeyGram").performClick()
            // The dock already exposes a disabled Pause while the native deck prepares. Wait for
            // an actionable transport AND actual positive decoded-playback progress, not the label.
            waitUntil(timeoutMillis=18_000) {
                canToggle("Пауза") && clock()?.substringBefore(" / ")?.let { it != "0:00" } == true
            }
            val evidence = System.getenv("BEYGRAM_MUSIC_EVIDENCE")
            if(evidence != null) {
                val bitmap = onRoot().captureToImage().asSkiaBitmap()
                org.jetbrains.skia.Image.makeFromBitmap(bitmap).use { image ->
                    image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)?.use { data ->
                        java.io.File(evidence).writeBytes(data.bytes)
                    }
                }
            }
            onNodeWithText("Saved Messages fixture").assertIsDisplayed()
            onNode(transport("Пауза"), useUnmergedTree = true).performClick()
            waitUntil(timeoutMillis=4_000) { canToggle("Воспроизвести") }
            onNode(transport("Воспроизвести"), useUnmergedTree = true).assertIsDisplayed()
            val paused = checkNotNull(clock())
            val pauseStart = System.nanoTime()
            // Observe for longer than the one-second clock granularity using real wall time.
            // Advancing only Compose's virtual clock would not exercise the native deck.
            waitUntil(timeoutMillis=4_000) {
                assertEquals(paused, clock())
                System.nanoTime() - pauseStart >= 1_200_000_000L
            }
            onNode(transport("Воспроизвести"), useUnmergedTree = true).performClick()
            waitUntil(timeoutMillis=10_000) { canToggle("Пауза") && clock()?.let { it != paused } == true }
            onNodeWithTag("miniClose", useUnmergedTree = true).performClick()
            onNodeWithTag("miniPlayer", useUnmergedTree=true).assertDoesNotExist()
        }
    }

    @Test fun musicDockExposesDisabledPauseUntilDeckPreparationCompletes() = runDesktopComposeUiTest(430,240) {
        val gate = CompletableDeferred<Unit>()
        var resumes = 0
        var pauses = 0
        val deck = object : MusicDeck {
            private var playing = false
            override val supportsCatalogStreams = false
            override suspend fun load(media: MusicMedia) { gate.await() }
            override fun resume() { resumes++; playing = true }
            override fun pause() { pauses++; playing = false }
            override fun snapshot() = DeckState(1_000, 12_000, playing)
            override fun clear() { playing = false }
        }
        setContent {
            val scope = rememberCoroutineScope()
            val session = remember { MusicSession(deck, scope) }
            LaunchedEffect(session) { session.play("Synthetic fixture", "", MusicMedia.Demo) }
            BeyGramTheme { ChatListMusicDock(session, panelOpen = false, onTogglePanel = {}) }
        }
        val pause = hasTestTag("miniPlayPause") and hasContentDescription("Пауза")
        waitUntil(timeoutMillis = 4_000) { onAllNodes(pause, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        onNode(pause, useUnmergedTree = true).assertIsNotEnabled()
        runOnIdle { assertEquals(0, resumes); assertEquals(0, pauses); gate.complete(Unit) }
        waitUntil(timeoutMillis = 4_000) {
            onAllNodes(pause and isEnabled(), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        onNode(pause and isEnabled(), useUnmergedTree = true).performClick()
        onNode(hasTestTag("miniPlayPause") and hasContentDescription("Воспроизвести"), useUnmergedTree = true)
            .assertIsEnabled()
        runOnIdle { assertEquals(1, resumes); assertEquals(1, pauses); assertTrue(gate.isCompleted) }
    }

    @Test fun selectingAFileCannotSendItUntilExplicitConfirmation() = runDesktopComposeUiTest(1120,720) {
        val gateway = DesktopFixture()
        val file = LocalDocument("/fixture/report.pdf","report.pdf")
        setContent { App(gateway, DocumentChooser { file }) }
        onNodeWithText("Inbox fixture").performClick()
        onNodeWithContentDescription("Прикрепить файл").performClick()
        onNodeWithText("report.pdf").assertIsDisplayed()
        val review = onNodeWithTag("attachmentReview").fetchSemanticsNode().boundsInRoot
        val timeline = onNodeWithTag("chatTimeline").fetchSemanticsNode().boundsInRoot
        val composer = onNodeWithTag("composerField").fetchSemanticsNode().boundsInRoot
        assertTrue(review.top >= timeline.bottom - 1f && review.bottom <= composer.top + 1f)
        assertTrue(review.left >= timeline.left && review.right <= timeline.right)
        // The chat back/switch must not silently discard the staged file.
        onNodeWithText("Saved Messages fixture").performClick()
        onNodeWithText("Удалить вложения?").assertIsDisplayed()
        onNodeWithText("Оставить").performClick()
        onNodeWithText("report.pdf").assertIsDisplayed()
        runOnIdle { assertEquals(emptyList(),gateway.documents) }
        onNodeWithTag("attachmentRemove-0").performClick()
        onNodeWithTag("attachmentSendBatch").assertDoesNotExist()
        runOnIdle { assertEquals(emptyList(),gateway.documents) }
        onNodeWithContentDescription("Прикрепить файл").performClick()
        onNodeWithTag("attachmentSendBatch").performClick()
        runOnIdle { assertEquals(listOf(22L to "report.pdf"),gateway.documents) }
        onNodeWithText("report.pdf").assertIsDisplayed()
    }

    @Test fun twoLocalFilesAreReviewedAndSentInSelectionOrderWithoutDeletingOriginals() =
        runDesktopComposeUiTest(1120,720) {
            val root = java.nio.file.Files.createTempDirectory("beygram-doc-fixture").toFile()
            try {
                val files = listOf("two.txt","one.txt").map { name ->
                    root.resolve(name).apply { writeText("Synthetic content: $name") }
                }
                val documents = validateDesktopDocuments(files)
                val gateway = DesktopFixture()
                val picker = object : DocumentChooser {
                    private var count = 0
                    override suspend fun choose(): LocalDocument? = null
                    override suspend fun chooseMany(): List<LocalDocument> =
                        if (++count == 1) emptyList() else documents
                }
                setContent { App(gateway,picker) }
                onNodeWithText("Inbox fixture").performClick()
                onNodeWithContentDescription("Прикрепить файл").performClick()
                onNodeWithTag("attachmentSendBatch").assertDoesNotExist()
                onNodeWithContentDescription("Прикрепить файл").performClick()
                onNodeWithText("two.txt").assertIsDisplayed()
                onNodeWithText("one.txt").assertIsDisplayed()
                runOnIdle { assertEquals(emptyList(),gateway.documents) }
                onNodeWithTag("attachmentRemove-0").performClick()
                onNodeWithText("two.txt").assertDoesNotExist()
                onNodeWithTag("attachmentRemove-0").performClick()
                runOnIdle { assertEquals(emptyList(),gateway.documents) }
                onNodeWithContentDescription("Прикрепить файл").performClick()
                onNodeWithTag("attachmentSendBatch").performClick()
                runOnIdle {
                    assertEquals(listOf(22L to "two.txt",22L to "one.txt"),gateway.documents)
                    files.forEach { assertTrue(it.exists()) }
                }
            } finally { root.deleteRecursively() }
        }

    @Test fun attachmentOrderControlsChangeActualSendOrderWithoutSendingEarly() =
        runDesktopComposeUiTest(1120,720) {
            val a = LocalDocument("/fixture/a.txt","first.txt")
            val b = LocalDocument("/fixture/b.txt","second.txt")
            val gateway = DesktopFixture()
            val picker = object : DocumentChooser {
                override suspend fun choose(): LocalDocument? = null
                override suspend fun chooseMany(): List<LocalDocument> = listOf(a,b)
            }
            setContent { App(gateway,picker) }
            onNodeWithText("Inbox fixture").performClick()
            onNodeWithContentDescription("Прикрепить файл").performClick()
            onNodeWithTag("attachmentActions-1").performClick()
            onNodeWithTag("attachmentLater-1").assertIsNotEnabled()
            onNodeWithTag("attachmentEarlier-1").assertIsEnabled().performClick()
            // The actual popover updates with each reordered item, including boundaries.
            onNodeWithTag("attachmentActions-0").performClick()
            onNodeWithTag("attachmentEarlier-0").assertIsNotEnabled()
            onNodeWithTag("attachmentLater-0").assertIsEnabled().performClick()
            onNodeWithTag("attachmentActions-1").performClick()
            onNodeWithTag("attachmentEarlier-1").assertIsEnabled().performClick()
            runOnIdle { assertEquals(emptyList(),gateway.documents) }
            onNodeWithTag("attachmentSendBatch").performClick()
            runOnIdle { assertEquals(listOf(22L to "second.txt",22L to "first.txt"),gateway.documents) }
            onNodeWithTag("attachmentSendBatch").assertDoesNotExist()
        }

    @Test fun reorderedDraftSurvivesActualHistoricalRouteAndRejectsDisabledTouchesUntilLatest() =
        runDesktopComposeUiTest(1120,820) {
            val a = LocalDocument("/fixture/a.txt","first.txt")
            val b = LocalDocument("/fixture/b.txt","second.txt")
            val base = DesktopFixture()
            val gateway = object : Telegram by base, ChatSearchGateway {
                override val chatSearchIdentityVerified = MutableStateFlow(true)
                override val chatSearchOwnerRevision = MutableStateFlow(7L)
                override suspend fun history(chat: Long): List<TextRow> =
                    listOf(TextRow(100,"Latest attachment fixture",false)) +
                        base.documents.mapIndexed { index, (_, title) -> TextRow(101L + index,title,true) }
                override suspend fun openChatSearch(chatId: Long): ChatSearchSession? {
                    if (chatId != 22L || !chatSearchIdentityVerified.value) return null
                    val chat = chatId
                    val revision = chatSearchOwnerRevision.value
                    val verified = chatSearchIdentityVerified
                    val revisions = chatSearchOwnerRevision
                    return object : ChatSearchSession {
                        override val chatId = chat
                        override val ownerRevision = revision
                        override fun isCurrent() = verified.value && revisions.value == revision
                        override suspend fun search(criteria: ChatSearchCriteria, fromMessageId: Long): ChatSearchPage =
                            if (criteria.active && fromMessageId == 0L)
                                ChatSearchPage(listOf(ChatSearchHit(chat,20,"Historical attachment target",1)),0,1)
                            else ChatSearchPage(emptyList(),0,0)
                        override suspend fun window(messageId: Long): ChatSearchWindow? =
                            if (isCurrent() && messageId == 20L)
                                ChatSearchWindow(chat,20,HistoryPage(listOf(TextRow(20,"Historical attachment target",false))))
                            else null
                    }
                }
            }
            val picker = object : DocumentChooser {
                override suspend fun choose(): LocalDocument? = null
                override suspend fun chooseMany(): List<LocalDocument> = listOf(a,b)
            }
            fun assertOrder() {
                val second = onNodeWithText("second.txt").fetchSemanticsNode().boundsInRoot.left
                val first = onNodeWithText("first.txt").fetchSemanticsNode().boundsInRoot.left
                assertTrue(second < first, "Review order must remain second, first")
            }
            setContent { App(gateway,picker,enableNotifications = false) }
            onNodeWithText("Inbox fixture").performClick()
            onNodeWithText("Latest attachment fixture").assertIsDisplayed()
            onNodeWithContentDescription("Прикрепить файл").performClick()
            onNodeWithTag("attachmentActions-1").performClick()
            onNodeWithTag("attachmentEarlier-1").performClick()
            assertOrder()
            runOnIdle { assertTrue(base.documents.isEmpty()) }

            onNodeWithContentDescription("Поиск по сообщениям").performClick()
            onNodeWithTag("chatSearchQuery").performTextInput("historical")
            waitUntil(timeoutMillis = 6_000) {
                onAllNodesWithTag("chatSearchResult-20",useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("chatSearchResult-20").performClick()
            waitUntil(timeoutMillis = 6_000) {
                onAllNodesWithTag("chatSearchLatest",useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Historical attachment target").assertIsDisplayed()
            // Actual touches on the currently displayed disabled controls, not a stale
            // Compose semantics action whose modifier node may already be detached.
            onNodeWithTag("attachmentActions-0").assertIsDisplayed().assertIsNotEnabled()
                .performTouchInput { click() }
            onNodeWithTag("attachmentActions-1").assertIsDisplayed().assertIsNotEnabled()
                .performTouchInput { click() }
            onNodeWithTag("attachmentEarlier-1").assertDoesNotExist()
            onNodeWithTag("attachmentSendBatch").assertIsDisplayed().assertIsNotEnabled()
                .performTouchInput { click() }
            runOnIdle { assertTrue(base.documents.isEmpty()) }
            assertOrder()

            onNodeWithTag("chatSearchLatest").performClick()
            waitUntil(timeoutMillis = 6_000) {
                onAllNodesWithText("Latest attachment fixture").fetchSemanticsNodes().isNotEmpty() &&
                    onAllNodes(hasTestTag("attachmentSendBatch") and isEnabled(),useUnmergedTree = true)
                        .fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("attachmentActions-1").assertIsEnabled()
            assertOrder()
            runOnIdle { assertTrue(base.documents.isEmpty()) }
            onNodeWithTag("attachmentSendBatch").performClick()
            runOnIdle { assertEquals(listOf(22L to "second.txt",22L to "first.txt"),base.documents) }
            onNodeWithTag("attachmentSendBatch").assertDoesNotExist()
        }

    @Test fun launchesWorkspaceWithGatewayAndDisplaysDelayedSendFailure() = runDesktopComposeUiTest(1120,720) {
        val gateway = DesktopFixture()
        setContent { App(gateway) }
        onNodeWithText("Inbox fixture").performClick()
        onNodeWithText("Saved Messages fixture").assertIsDisplayed()
        onNodeWithText("Gateway history fixture").assertIsDisplayed()
        onNode(hasSetTextAction()).performTextInput("  Exact text  ")
        onNodeWithContentDescription("Отправить").performClick()
        onNodeWithText("Отправляется…").assertIsDisplayed()
        runOnIdle {
            assertEquals(listOf(22L to "  Exact text  "), gateway.sends)
            gateway.delivery = TextStatus.Failed
            check(gateway.changedChats.tryEmit(22))
        }
        onNodeWithText("Не отправлено").assertIsDisplayed()
        onNodeWithText("  Exact text  ").assertIsDisplayed()
    }
}
private class DesktopFixture : Telegram {
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    val sends = mutableListOf<Pair<Long,String>>()
    val documents = mutableListOf<Pair<Long,String>>()
    var delivery = TextStatus.Pending
    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId: Int, apiHash: String) = error("Fixture cannot access Telegram")
    override suspend fun authenticate(step: LoginStep, value: String) = error("Fixture cannot access Telegram")
    override suspend fun chats() = listOf(ChatRow(22,"Inbox fixture"), ChatRow(33,"Saved Messages fixture"))
    override suspend fun open(chat: Long) { check(chat == 22L) }
    override suspend fun history(chat: Long) = buildList {
        add(TextRow(1,"Gateway history fixture",false))
        sends.forEach { add(TextRow(2,it.second,true,delivery)) }
        documents.forEach { add(TextRow(3,it.second,true,delivery)) }
    }
    override suspend fun leave(chat: Long) {}
    override suspend fun send(chat: Long,text: String) { sends.add(chat to text) }
    override suspend fun sendDocument(chat: Long, document: LocalDocument) { documents.add(chat to document.displayName) }
    override suspend fun shutdown() {}
    override fun close() {}
}
