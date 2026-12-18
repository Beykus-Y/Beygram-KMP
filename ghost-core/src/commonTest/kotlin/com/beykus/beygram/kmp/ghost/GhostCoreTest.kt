package com.beykus.beygram.kmp.ghost

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GhostCoreTest {
    private val allEffects = GhostEffect.entries
    private val signalEffects = listOf(
        GhostEffect.READ_RECEIPTS, GhostEffect.TYPING, GhostEffect.OPEN_CONTENT, GhostEffect.STORY_VIEW,
    )

    private fun GhostModeConfig.switchAllows(effect: GhostEffect): Boolean = when (effect) {
        GhostEffect.TYPING -> !hideTyping
        GhostEffect.READ_RECEIPTS -> !hideReadReceipts
        GhostEffect.OPEN_CONTENT -> !hideOpenContent
        GhostEffect.STORY_VIEW -> !hideStoryViews
        GhostEffect.ONLINE -> !hideOnline
    }

    private fun snapshot(id: Long, body: String = "message-$id", outgoing: Boolean = false, status: GhostMessageStatus = GhostMessageStatus.Sent) =
        GhostMessageSnapshot(id, body, outgoing, status)

    @Test fun defaultConfigIsNormalAndAllowsEveryEffect() {
        val config = GhostModeConfig()
        assertEquals(GhostModeConfig.Normal, config)
        assertEquals(GhostPreset.Normal, config.preset)
        assertFalse(config.protectionActive)
        assertFalse(config.hideReadReceipts)
        assertFalse(config.hideTyping)
        assertFalse(config.hideOnline)
        assertFalse(config.hideOpenContent)
        assertFalse(config.hideStoryViews)
        assertFalse(config.preserveDeletedMessages)
        assertFalse(config.preserveEditedMessages)
        assertTrue(config.chats.isEmpty())
        assertFalse(config.failClosed)
        assertTrue(allEffects.all { GhostPolicy.allows(config, it, 7L) })
        assertTrue(allEffects.all { GhostPolicy.allows(config, it, null) })
        assertTrue(allEffects.all { config.allows(it, 7L) })
    }

    @Test fun presetsMatchStealthReferenceAndKeepExceptionsAndArchiveFlags() {
        val exceptions = mapOf(1L to GhostChatException.Allow, -100L to GhostChatException.Block)
        val base = GhostModeConfig.Normal.copy(
            preserveDeletedMessages = true, preserveEditedMessages = true, chats = exceptions,
        )

        val hidden = base.withPreset(GhostPreset.HiddenReading)
        assertTrue(hidden.hideReadReceipts)
        assertTrue(hidden.hideTyping)
        assertTrue(hidden.hideOpenContent)
        assertTrue(hidden.hideStoryViews)
        assertFalse(hidden.hideOnline)
        assertEquals(exceptions, hidden.chats)
        assertTrue(hidden.preserveDeletedMessages && hidden.preserveEditedMessages)
        assertEquals(GhostPreset.HiddenReading, hidden.preset)

        val maximum = base.withPreset(GhostPreset.Maximum)
        assertTrue(maximum.hideOnline)
        assertTrue(signalEffects.all { !maximum.allows(it, 99L) })
        assertEquals(exceptions, maximum.chats)
        assertTrue(maximum.preserveDeletedMessages && maximum.preserveEditedMessages)
        assertEquals(GhostPreset.Maximum, maximum.preset)
        assertEquals(hidden, base.withPreset(GhostPreset.Maximum).withPreset(GhostPreset.HiddenReading))

        val normal = maximum.withPreset(GhostPreset.Normal)
        assertTrue(signalEffects.none { norm -> !normal.allows(norm, 99L) } && normal.allows(GhostEffect.ONLINE))
        assertEquals(exceptions, normal.chats)
        assertTrue(normal.preserveDeletedMessages && normal.preserveEditedMessages)
        assertEquals(GhostPreset.Normal, normal.preset)

        assertEquals(maximum, maximum.withPreset(GhostPreset.Custom))
    }

    @Test fun matchingPresetIgnoresExceptionsArchiveFlagsAndFailClosed() {
        val custom = GhostModeConfig(hideTyping = true)
        assertEquals(GhostPreset.Custom, custom.preset)
        assertEquals(GhostPreset.Normal, GhostModeConfig(chats = mapOf(1L to GhostChatException.Block)).preset)
        assertEquals(GhostPreset.Normal, GhostModeConfig(preserveDeletedMessages = true).preset)
        assertEquals(GhostPreset.Maximum, GhostModeConfig.Maximum.copy(failClosed = true).preset)
        assertEquals(GhostPreset.Maximum, GhostModeConfig.FailClosed.preset)
        assertTrue(GhostModeConfig.FailClosed.failClosed)
    }

    @Test fun policyMatrixCombinesSwitchesWithChatExceptions() {
        val chatId = 42L
        for (mask in 0 until 32) {
            val global = GhostModeConfig(
                hideReadReceipts = (mask and 1) != 0,
                hideTyping = (mask and 2) != 0,
                hideOnline = (mask and 4) != 0,
                hideOpenContent = (mask and 8) != 0,
                hideStoryViews = (mask and 16) != 0,
            )
            for (exception in listOf<GhostChatException?>(null, GhostChatException.Inherit, GhostChatException.Allow, GhostChatException.Block)) {
                val config = global.copy(chats = if (exception == null) emptyMap() else mapOf(chatId to exception))
                for (effect in allEffects) {
                    val expectedInChat = when {
                        effect == GhostEffect.ONLINE -> !global.hideOnline
                        exception == GhostChatException.Allow -> true
                        exception == GhostChatException.Block -> false
                        else -> global.switchAllows(effect)
                    }
                    val label = "$effect, chat $exception, switches $mask"
                    assertEquals(expectedInChat, GhostPolicy.allows(config, effect, chatId), label)
                    assertEquals(global.switchAllows(effect), GhostPolicy.allows(config, effect, null), "$effect without chat, switches $mask")
                    assertEquals(expectedInChat, config.allows(effect, chatId))
                }
            }
        }
    }

    @Test fun failClosedRefusesEverythingIncludingChatAllowances() {
        val config = GhostModeConfig.FailClosed.copy(chats = mapOf(1L to GhostChatException.Allow))
        assertTrue(config.failClosed)
        assertTrue(allEffects.none { GhostPolicy.allows(config, it, 1L) || GhostPolicy.allows(config, it, null) })
        assertTrue(allEffects.none { GhostModeConfig.FailClosed.allows(it, 1L) })
    }

    @Test fun protectionActiveCountsBlocksAndSignalSwitchesButNotAllowOrArchive() {
        assertFalse(GhostModeConfig(preserveDeletedMessages = true, preserveEditedMessages = true).protectionActive)
        assertFalse(GhostModeConfig(chats = mapOf(1L to GhostChatException.Allow)).protectionActive)
        assertTrue(GhostModeConfig(chats = mapOf(1L to GhostChatException.Block)).protectionActive)
        assertTrue(GhostModeConfig(hideOnline = true).protectionActive)
        assertTrue(GhostModeConfig(hideStoryViews = true).protectionActive)
        assertTrue(GhostModeConfig.FailClosed.protectionActive)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun controllerExposesStateFlowAndToggleMethods() = runTest {
        val controller = GhostModeController()
        assertEquals(GhostModeConfig.Normal, controller.state.value)
        val seen = mutableListOf<GhostModeConfig>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.state.collect { seen += it } }
        assertEquals(listOf(GhostModeConfig.Normal), seen)

        controller.setPreset(GhostPreset.HiddenReading)
        assertEquals(GhostPreset.HiddenReading, controller.config.preset)
        assertTrue(controller.config.hideReadReceipts && !controller.config.hideOnline)

        controller.setEnabled(true)
        assertEquals(GhostPreset.Maximum, controller.state.value.preset)
        assertFalse(controller.allows(GhostEffect.TYPING, 5L))

        controller.setChatException(5L, GhostChatException.Allow)
        assertTrue(controller.allows(GhostEffect.TYPING, 5L))
        assertFalse(controller.allows(GhostEffect.ONLINE, 5L))
        controller.setChatException(5L, GhostChatException.Inherit)
        assertTrue(controller.config.chats.isEmpty())
        assertFalse(controller.allows(GhostEffect.TYPING, 5L))

        controller.setHideTyping(false)
        assertEquals(GhostPreset.Custom, controller.config.preset)
        assertTrue(controller.allows(GhostEffect.TYPING, 5L))

        controller.setEnabled(false)
        assertEquals(GhostPreset.Normal, controller.state.value.preset)
        assertEquals(GhostModeConfig.Normal, controller.config)

        controller.setPreserveDeletedMessages(true)
        controller.setPreserveEditedMessages(true)
        assertTrue(controller.config.preserveDeletedMessages && controller.config.preserveEditedMessages)
        controller.setHideOpenContent(true)
        controller.setHideStoryViews(true)
        controller.setHideOnline(true)
        assertTrue(controller.config.hideOpenContent && controller.config.hideStoryViews && controller.config.hideOnline)

        controller.markFailClosed()
        assertFalse(controller.allows(GhostEffect.TYPING, null))
        controller.clearFailClosed()
        assertTrue(controller.allows(GhostEffect.TYPING, null))

        controller.setChatException(8L, GhostChatException.Block)
        controller.setChatException(9L, GhostChatException.Allow)
        assertEquals(2, controller.config.chats.size)
        controller.clearChatException(8L)
        assertEquals(mapOf(9L to GhostChatException.Allow), controller.config.chats)
        controller.clearChatExceptions()
        assertTrue(controller.config.chats.isEmpty())

        val updated = controller.update { it.copy(hideTyping = true) }
        assertTrue(updated.hideTyping)
        assertTrue(seen.size >= 3)
        job.cancel()
    }

    @Test fun controllerSanitizesInheritOnConstructionAndUpdate() {
        val controller = GhostModeController(GhostModeConfig(chats = mapOf(1L to GhostChatException.Allow, 2L to GhostChatException.Inherit)))
        assertEquals(mapOf(1L to GhostChatException.Allow), controller.config.chats)
        controller.update { it.copy(chats = it.chats + (3L to GhostChatException.Inherit)) }
        assertEquals(mapOf(1L to GhostChatException.Allow), controller.config.chats)
    }

    @Test fun archiveDefaultVisibleReturnsCurrentRowsUnchanged() {
        val archive = GhostMessageArchive()
        val rows = listOf(snapshot(1, "old", status = GhostMessageStatus.Sent), snapshot(2, "mine", outgoing = true, status = GhostMessageStatus.Pending))
        archive.remember(7L, rows)
        archive.onDeleted(7L, listOf(1L), 100L)
        archive.onEdited(7L, 2L, "mine edited", 200L)

        val visible = archive.visible(7L, rows, GhostModeConfig.Normal)
        assertEquals(
            listOf(
                GhostArchivedMessage(7L, 1, "old", false, GhostMessageStatus.Sent),
                GhostArchivedMessage(7L, 2, "mine", true, GhostMessageStatus.Pending),
            ),
            visible,
        )
        assertTrue(visible.none { it.deleted || it.edited || it.originalBody != null })
    }

    @Test fun archivePreservesDeletedIncomingMessagesOnly() {
        val archive = GhostMessageArchive()
        archive.remember(7L, listOf(snapshot(1, "incoming"), snapshot(2, "mine", outgoing = true), snapshot(3, "other")))
        archive.onDeleted(7L, listOf(99L), 5L) // unknown: ignored
        archive.onDeleted(7L, listOf(2L), 5L) // outgoing: not preserved
        archive.onDeleted(7L, listOf(1L), 100L)
        archive.onDeleted(7L, listOf(1L), 500L) // first deletion time is kept

        val storedOne = archive.archived(7L).single { it.id == 1L }
        assertTrue(storedOne.deleted)
        assertEquals(100L, storedOne.deletedAtMillis)
        assertFalse(archive.archived(7L).single { it.id == 2L }.deleted)

        // A stale history snapshot without the deleted message must not lose it.
        archive.remember(7L, listOf(snapshot(2, "mine", outgoing = true), snapshot(3, "other")))
        val config = GhostModeConfig(preserveDeletedMessages = true)
        val visible = archive.visible(7L, listOf(snapshot(3, "other"), snapshot(4, "new")), config)
        assertEquals(listOf(1L, 3L, 4L), visible.map { it.id })
        val kept = visible.first()
        assertTrue(kept.deleted)
        assertEquals("incoming", kept.body)
        assertFalse(kept.outgoing)
        assertEquals(100L, kept.deletedAtMillis)
        assertFalse(visible.last().deleted)

        // With the flag off the deleted message is gone again.
        assertEquals(listOf(3L, 4L), archive.visible(7L, listOf(snapshot(3, "other"), snapshot(4, "new")), GhostModeConfig.Normal).map { it.id })

        // An empty current history still exposes the retained deleted message.
        assertEquals(listOf(1L), archive.visible(7L, emptyList(), config).map { it.id })
    }

    @Test fun archivePreservesEarlierTextsOfEditedMessages() {
        val archive = GhostMessageArchive()
        archive.remember(7L, listOf(snapshot(1, "v0")))
        archive.onEdited(7L, 1L, "v1", 100L)
        archive.onEdited(7L, 1L, "v2", 200L)
        archive.onEdited(7L, 1L, "v2", 300L) // identical text: no-op
        archive.onEdited(7L, 404L, "unknown", 300L) // unknown: not stored

        val stored = archive.archived(7L).single()
        assertEquals("v2", stored.body)
        assertTrue(stored.edited)
        assertEquals(listOf("v0", "v1"), stored.previousBodies)
        assertEquals("v0", stored.originalBody)
        assertEquals(200L, stored.editedAtMillis)
        assertEquals(1, archive.messageCount(7L))

        val config = GhostModeConfig(preserveEditedMessages = true)
        val visible = archive.visible(7L, listOf(snapshot(1, "v2")), config)
        assertEquals(listOf("v2"), visible.map { it.body })
        assertTrue(visible.single().edited)
        assertEquals("v0", visible.single().originalBody)
        assertEquals(listOf("v0", "v1"), visible.single().previousBodies)

        // Edits are hidden when the switch is off.
        val plain = archive.visible(7L, listOf(snapshot(1, "v2")), GhostModeConfig.Normal).single()
        assertFalse(plain.edited)
        assertNull(plain.originalBody)
        assertTrue(plain.previousBodies.isEmpty())

        // A history snapshot with a changed body records an edit too.
        archive.remember(7L, listOf(snapshot(1, "v3")))
        val afterRemember = archive.archived(7L).single()
        assertEquals("v3", afterRemember.body)
        assertEquals(listOf("v0", "v1", "v2"), afterRemember.previousBodies)

        // UpdateMessageEdited without new text only marks the message as edited.
        archive.onEdited(7L, 1L, 900L)
        assertEquals(900L, archive.archived(7L).single().editedAtMillis)
        assertEquals("v0", archive.archived(7L).single().originalBody)
    }

    @Test fun archiveKeepsDeletionTextAndIgnoresLaterEdits() {
        val archive = GhostMessageArchive()
        archive.remember(7L, listOf(snapshot(1, "final")))
        archive.onEdited(7L, 1L, "v1", 50L)
        archive.onDeleted(7L, listOf(1L), 100L)
        archive.onEdited(7L, 1L, "v2", 200L)
        archive.onEdited(7L, 1L, 300L)
        archive.remember(7L, listOf(snapshot(1, "v3")))

        val stored = archive.archived(7L).single()
        assertEquals("v1", stored.body)
        assertTrue(stored.deleted)
        assertEquals(100L, stored.deletedAtMillis)
        assertEquals("final", stored.originalBody)

        // Deleted preservation alone does not expose edit history.
        val visible = archive.visible(7L, emptyList(), GhostModeConfig(preserveDeletedMessages = true)).single()
        assertTrue(visible.deleted)
        assertFalse(visible.edited)
        assertNull(visible.originalBody)
        assertTrue(visible.previousBodies.isEmpty())

        val both = archive.visible(7L, emptyList(), GhostModeConfig(preserveDeletedMessages = true, preserveEditedMessages = true)).single()
        assertTrue(both.deleted && both.edited)
        assertEquals("final", both.originalBody)
    }

    @Test fun archiveBoundsMessagesChatsAndVersions() {
        val archive = GhostMessageArchive(maxMessagesPerChat = 3, maxChats = 2, maxPreviousBodies = 2)
        archive.remember(1L, listOf(snapshot(1), snapshot(2), snapshot(3)))
        archive.onDeleted(1L, listOf(1L), 10L)
        archive.remember(1L, listOf(snapshot(4)))
        // Non-deleted messages are evicted first (oldest id), the preserved deleted message stays.
        assertEquals(listOf(1L, 3L, 4L), archive.archived(1L).map { it.id })
        assertTrue(archive.archived(1L).first().deleted)

        archive.remember(2L, listOf(snapshot(10)))
        archive.remember(1L, listOf(snapshot(5))) // touch chat 1 -> chat 1 is most recent, chat 2 is LRU
        assertEquals(listOf(1L, 4L, 5L), archive.archived(1L).map { it.id })
        archive.remember(3L, listOf(snapshot(20)))
        assertTrue(archive.archived(2L).isEmpty())
        assertEquals(listOf(20L), archive.archived(3L).map { it.id })
        assertEquals(4, archive.totalMessages())

        archive.remember(9L, listOf(snapshot(100, "v0")))
        archive.onEdited(9L, 100L, "v1", 1L)
        archive.onEdited(9L, 100L, "v2", 2L)
        archive.onEdited(9L, 100L, "v3", 3L)
        val edited = archive.archived(9L).single()
        assertEquals("v3", edited.body)
        assertEquals(listOf("v0", "v1"), edited.previousBodies)
        assertEquals("v0", edited.originalBody)

        archive.clear(9L)
        assertTrue(archive.archived(9L).isEmpty())
        archive.clearAll()
        assertEquals(0, archive.totalMessages())
    }
}
